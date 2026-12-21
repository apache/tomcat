/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.catalina.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.naming.NamingException;

import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.catalina.AsyncDispatcher;
import org.apache.catalina.Context;
import org.apache.catalina.Globals;
import org.apache.catalina.Host;
import org.apache.catalina.Valve;
import org.apache.catalina.connector.Connector;
import org.apache.catalina.connector.Request;
import org.apache.catalina.util.RequestUtil;
import org.apache.coyote.ActionCode;
import org.apache.coyote.AsyncContextCallback;
import org.apache.coyote.RequestInfo;
import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;
import org.apache.tomcat.util.ExceptionUtils;
import org.apache.tomcat.util.buf.EncodedSolidusHandling;
import org.apache.tomcat.util.res.StringManager;

/**
 * Implementation of {@link AsyncContext} that manages the lifecycle of an asynchronous request processing operation.
 * Each instance is associated with a single request object. If an asynchronous request starts multiple cycles of
 * asynchronous processing, the AsyncContextImpl is re-used for all cycles. Once complete is called or an async dispatch
 * does not trigger a new asynchronous request the AsyncContextImpl is recycled and discarded. It is not re-used.
 * <p>
 * There is a concurrency risk that comes from applications retaining references to an AsyncContext in non-container
 * threads and trying to use those references beyond the point the references are valid. This has most frequently been
 * observed at shutdown but shutdown is an instance of the more general case of the async request timing out, Tomcat
 * cleaning it up but the application continuing to process on a non-container thread. Other application bugs can have
 * similar results.
 * <p>
 * To mitigate against concurrency issues:
 * <ul>
 * <li>AsyncContext methods that can be called by an application take local copies of any instance variables used,
 *     validate the instance is in a valid state and then execute the method.</li>
 * <li>AsyncContext methods that can only be called by Tomcat internal methods don't check state on the basis that
 *     Tomcat manages state and only calls those methods when the state is valid.</li>
 * <li>To avoid concurrency issues with the state of the local variables, a dedicated atomic flag
 *     {@code hasBeenRecycled} tracks whether recycled has been called.</li>
 * </ul>
 */
public class AsyncContextImpl implements AsyncContext, AsyncContextCallback {

    private static final Log log = LogFactory.getLog(AsyncContextImpl.class);

    /**
     * String manager for localized log messages.
     */
    protected static final StringManager sm = StringManager.getManager(AsyncContextImpl.class);

    /*
     * When a request uses a sequence of multiple start(); dispatch() with non-container threads it is possible for a
     * previous dispatch() to interfere with a following start(). This lock prevents that from happening. It is a
     * dedicated object as user code may lock on the AsyncContext so if container code also locks on that object
     * deadlocks may occur.
     */
    private final Object asyncContextLock = new Object();

    /*
     * Used to provide a thread-safe way to check the recycled status and, by implication, the validity of any local
     * copies taken before the check was made.
     */
    private final AtomicBoolean hasBeenRecycled = new AtomicBoolean(false);

    /*
     * The request object with which this instance is associated.
     */
    private volatile Request request;

    /*
     * The asynchronous request information used to start the most recent asynchronous processing.
     */
    private volatile Context context = null;
    private volatile ServletRequest servletRequest = null;
    private volatile ServletResponse servletResponse = null;

    /*
     * Per asynchronous cycle fields.
     */
    private final List<AsyncListenerWrapper> listeners = new CopyOnWriteArrayList<>();
    private volatile Runnable dispatch = null;
    // Set to the connector's async timeout when async processing starts
    private long timeout = -1;

    /*
     * Basis for async events that are passed to listeners
     */
    private volatile AsyncEvent event = null;

    /*
     * Internal flags.
     */
    private volatile boolean hasOriginalRequestAndResponse = true;
    private final AtomicBoolean hasErrorProcessingStarted = new AtomicBoolean(false);
    private final AtomicBoolean hasOnErrorReturned = new AtomicBoolean(false);

    /*
     * ThreadLocal for passing over-ridden URL encoding state when dispatching.
     */
    static ThreadLocal<Boolean> uriEncoded = ThreadLocal.withInitial(() -> Boolean.FALSE);

    /**
     * Constructs an AsyncContextImpl for the given request.
     *
     * @param request The request associated with this async context
     */
    public AsyncContextImpl(Request request) {
        this.request = request;
        if (log.isTraceEnabled()) {
            logDebug("Constructor");
        }
    }

    @Override
    public void complete() {
        if (log.isTraceEnabled()) {
            logDebug("complete   ");
        }
        Request request = this.request;
        check();
        request.getCoyoteRequest().action(ActionCode.ASYNC_COMPLETE, null);
    }

    @Override
    public void fireOnComplete() {
        if (log.isTraceEnabled()) {
            log.trace(sm.getString("asyncContextImpl.fireOnComplete"));
        }
        /*
         * Tomcat internal method. Not exposed to applications. Only called when valid to do so. No need to protect
         * against invalid internal state.
         */

        ClassLoader oldCL = context.bind(Globals.IS_SECURITY_ENABLED, null);
        try {
            for (AsyncListenerWrapper listener : listeners) {
                try {
                    listener.fireOnComplete(event);
                } catch (Throwable t) {
                    ExceptionUtils.handleThrowable(t);
                    log.warn(sm.getString("asyncContextImpl.onCompleteError", listener.getClass().getName()), t);
                }
            }
        } finally {
            context.fireRequestDestroyEvent(request.getRequest());
            clearServletRequestResponse();
            context.unbind(Globals.IS_SECURITY_ENABLED, oldCL);
        }
    }


    /**
     * Fires the timeout event for this async context.
     *
     * @return {@code true} if the timeout was handled successfully
     */
    public boolean timeout() {
        /*
         * Tomcat internal method. Not exposed to applications. Only called when valid to do so. No need to protect
         * against invalid internal state.
         */
        AtomicBoolean result = new AtomicBoolean();
        request.getCoyoteRequest().action(ActionCode.ASYNC_TIMEOUT, result);

        if (result.get()) {
            if (log.isTraceEnabled()) {
                log.trace(sm.getString("asyncContextImpl.fireOnTimeout"));
            }
            ClassLoader oldCL = context.bind(false, null);
            try {
                for (AsyncListenerWrapper listener : listeners) {
                    try {
                        listener.fireOnTimeout(event);
                    } catch (Throwable t) {
                        ExceptionUtils.handleThrowable(t);
                        log.warn(sm.getString("asyncContextImpl.onTimeoutError", listener.getClass().getName()), t);
                    }
                }
                request.getCoyoteRequest().action(ActionCode.ASYNC_IS_TIMINGOUT, result);
            } finally {
                context.unbind(false, oldCL);
            }
        }
        return !result.get();
    }

    @Override
    public void dispatch() {
        String path;
        String cpath;
        Request request = this.request;
        // Calls check() so local copies are validated
        ServletRequest servletRequest = getRequest();
        try {
            if (servletRequest instanceof HttpServletRequest) {
                HttpServletRequest sr = (HttpServletRequest) servletRequest;
                path = sr.getRequestURI();
                cpath = sr.getContextPath();
            } else {
                path = request.getRequestURI();
                cpath = request.getContextPath();
            }
        } catch (IllegalStateException ise) {
            // The context path could not be derived from the request URI
            failDispatch(ise);
            throw ise;
        }
        int pos = 0;
        if (!context.getAllowMultipleLeadingForwardSlashInPath()) {
            do {
                pos++;
            } while (pos < path.length() && path.charAt(pos) == '/');
            pos--;
            path = path.substring(pos);

        }
        if (cpath.length() > 1) {
            path = path.substring(cpath.length());
        }
        /*
         * This is a dispatch of the original request path. That path (obtained request.getRequestURI()) will always be
         * URL-encoded. Therefore, ignore context.getDispatchersUseEncodedPaths() here and mark as always encoded so it
         * is handled correctly in ServletContext.getRequestDispatcher().
         */
        try {
            uriEncoded.set(Boolean.TRUE);
            checkEncodedSeparators(request, path);
            dispatch(path);
        } catch (UnsupportedOperationException | IllegalArgumentException e) {
            failDispatch(e);
            throw e;
        } finally {
            uriEncoded.set(Boolean.FALSE);
        }
    }


    /**
     * The path for a dispatch of the original request path is derived from the request URI. The request was mapped (and
     * the security constraints applied) using the Connector's handling of encoded solidus and reverse solidus. The
     * dispatch is mapped using the Context's handling. If the Connector passed an encoded separator through unchanged
     * but the Context would decode it, the dispatch would be to a different resource from the one the request was
     * mapped to and for which the security constraints were checked. Do not allow that.
     *
     * @param request The request being dispatched
     * @param path    The path that will be used for the dispatch
     *
     * @throws IllegalArgumentException if the configuration of the Connector and the Context would result in the
     *                                      dispatch path being interpreted differently
     */
    private void checkEncodedSeparators(Request request, String path) {
        Context context = request.getContext();
        // Path parameters are removed before the path is decoded so any encoded separators in them are not decoded
        String candidate = RequestUtil.stripPathParams(path, null).toLowerCase(Locale.ROOT);
        Connector connector = request.getConnector();
        if (connector.getEncodedSolidusHandlingInternal() == EncodedSolidusHandling.PASS_THROUGH &&
                context.getEncodedSolidusHandlingEnum() == EncodedSolidusHandling.DECODE &&
                candidate.contains("%2f")) {
            throw new IllegalArgumentException(
                    sm.getString("asyncContextImpl.encodedSeparatorMismatch", path, "%2f", "encodedSolidusHandling"));
        }
        if (connector.getEncodedReverseSolidusHandlingInternal() == EncodedSolidusHandling.PASS_THROUGH &&
                context.getEncodedReverseSolidusHandlingEnum() == EncodedSolidusHandling.DECODE &&
                candidate.contains("%5c")) {
            throw new IllegalArgumentException(sm.getString("asyncContextImpl.encodedSeparatorMismatch", path, "%5c",
                    "encodedReverseSolidusHandling"));
        }
    }


    /**
     * Called when {@link #dispatch()} fails because the dispatch path, that was derived by the container, could not be
     * used. The application can't be expected to recover from this.
     * <p>
     * If the caller is the container thread that is processing the request, the exception propagates out of the
     * application and is handled by the container. In any other case nothing would handle the exception on behalf of
     * the container and the request would remain in the asynchronous state until the asynchronous timeout expired
     * (which might be never). Dispatch to a container thread, as for a normal dispatch, but rather than dispatching
     * the request, throw the exception so that it is handled in the same way as any other failure of an asynchronous
     * dispatch.
     *
     * @param t The reason the dispatch failed
     */
    private void failDispatch(RuntimeException t) {
        if (request.getCoyoteRequest().isRequestThread()) {
            return;
        }
        synchronized (asyncContextLock) {
            if (dispatch != null) {
                // A dispatch has already been requested
                return;
            }
            // Runs on a container thread where the failure is handled like any other failure of an async dispatch
            dispatch = () -> {
                // As for a normal dispatch, the dispatch is now being processed
                request.getCoyoteRequest().action(ActionCode.ASYNC_DISPATCHED, null);
                throw t;
            };
            request.getCoyoteRequest().action(ActionCode.ASYNC_DISPATCH, null);
        }
    }

    @Override
    public void dispatch(String path) {
        dispatch(getRequest().getServletContext(), path);
    }

    @Override
    public void dispatch(ServletContext servletContext, String path) {
        synchronized (asyncContextLock) {
            if (log.isTraceEnabled()) {
                logDebug("dispatch   ");
            }
            Request request = this.request;
            check();
            if (dispatch != null) {
                throw new IllegalStateException(sm.getString("asyncContextImpl.dispatchingStarted"));
            }
            final RequestDispatcher requestDispatcher = servletContext.getRequestDispatcher(path);
            if (!(requestDispatcher instanceof AsyncDispatcher)) {
                // Fail before changing the state of the request so the caller can recover (e.g. complete() or
                // dispatch to a different path)
                throw new UnsupportedOperationException(sm.getString("asyncContextImpl.noAsyncDispatcher"));
            }
            final AsyncDispatcher applicationDispatcher = (AsyncDispatcher) requestDispatcher;
            if (request.getAttribute(ASYNC_REQUEST_URI) == null) {
                request.setAttribute(ASYNC_REQUEST_URI, request.getRequestURI());
                request.setAttribute(ASYNC_CONTEXT_PATH, request.getContextPath());
                request.setAttribute(ASYNC_SERVLET_PATH, request.getServletPath());
                request.setAttribute(ASYNC_PATH_INFO, request.getPathInfo());
                request.setAttribute(ASYNC_QUERY_STRING, request.getQueryString());
                request.setAttribute(ASYNC_MAPPING, request.getHttpServletMapping());
            }
            final ServletRequest servletRequest = getRequest();
            final ServletResponse servletResponse = getResponse();
            this.dispatch = new AsyncRunnable(request, applicationDispatcher, servletRequest, servletResponse);
            request.getCoyoteRequest().action(ActionCode.ASYNC_DISPATCH, null);
            clearServletRequestResponse();
        }
    }

    @Override
    public ServletRequest getRequest() {
        check();
        if (servletRequest == null) {
            throw new IllegalStateException(sm.getString("asyncContextImpl.request.ise"));
        }
        return servletRequest;
    }

    @Override
    public ServletResponse getResponse() {
        check();
        if (servletResponse == null) {
            throw new IllegalStateException(sm.getString("asyncContextImpl.response.ise"));
        }
        return servletResponse;
    }

    @Override
    public void start(final Runnable run) {
        if (log.isTraceEnabled()) {
            logDebug("start      ");
        }
        // Local copy in case of concurrent recycling
        Context context = this.context;
        // Ensures local copy is valid
        check();
        Runnable wrapper = new RunnableWrapper(run, context, this.request.getCoyoteRequest());
        this.request.getCoyoteRequest().action(ActionCode.ASYNC_RUN, wrapper);
    }

    @Override
    public void addListener(AsyncListener listener) {
        check();
        AsyncListenerWrapper wrapper = new AsyncListenerWrapper();
        wrapper.setListener(listener);
        listeners.add(wrapper);
    }

    @Override
    public void addListener(AsyncListener listener, ServletRequest servletRequest, ServletResponse servletResponse) {
        check();
        AsyncListenerWrapper wrapper = new AsyncListenerWrapper();
        wrapper.setListener(listener);
        wrapper.setServletRequest(servletRequest);
        wrapper.setServletResponse(servletResponse);
        listeners.add(wrapper);
    }

    @SuppressWarnings("unchecked")
    @Override
    public <T extends AsyncListener> T createListener(Class<T> clazz) throws ServletException {
        // Local copy in case of concurrent recycling
        Context context = this.context;
        // Ensures local copy is valid
        check();
        T listener;
        try {
            listener = (T) context.getInstanceManager().newInstance(clazz.getName(), clazz.getClassLoader());
        } catch (ReflectiveOperationException | NamingException e) {
            throw new ServletException(e);
        } catch (Exception e) {
            ExceptionUtils.handleThrowable(e.getCause());
            throw new ServletException(e);
        }
        return listener;
    }

    /**
     * Recycles this async context, resetting all internal state for reuse.
     */
    public void recycle() {
        if (log.isTraceEnabled()) {
            logDebug("recycle    ");
        }
        // hasBeenRecycled MUST be set to true before any fields are recycled to avoid race conditions.
        hasBeenRecycled.set(true);
        request = null;
        context = null;
        dispatch = null;
        event = null;
        hasOriginalRequestAndResponse = true;
        listeners.clear();
        clearServletRequestResponse();
        timeout = -1;
        hasErrorProcessingStarted.set(false);
        hasOnErrorReturned.set(false);
    }

    private void clearServletRequestResponse() {
        servletRequest = null;
        servletResponse = null;
    }

    /**
     * Checks whether async processing has been started for this context.
     *
     * @return {@code true} if async processing has started
     */
    public boolean isStarted() {
        Request request = this.request;
        check();
        AtomicBoolean result = new AtomicBoolean(false);
        request.getCoyoteRequest().action(ActionCode.ASYNC_IS_STARTED, result);
        return result.get();
    }

    /**
     * Initializes this async context with the given parameters and fires onStartAsync events.
     *
     * @param context The context for this async operation
     * @param request The servlet request
     * @param response The servlet response
     * @param originalRequestResponse {@code true} if the request/response are the original ones
     */
    public void setStarted(Context context, ServletRequest request, ServletResponse response,
            boolean originalRequestResponse) {

        synchronized (asyncContextLock) {
            this.request.getCoyoteRequest().action(ActionCode.ASYNC_START, this);

            this.context = context;
            context.incrementInProgressAsyncCount();
            this.servletRequest = request;
            this.servletResponse = response;
            this.hasOriginalRequestAndResponse = originalRequestResponse;
            this.event = new AsyncEvent(this, request, response);

            List<AsyncListenerWrapper> listenersCopy = new ArrayList<>(listeners);
            listeners.clear();
            if (log.isTraceEnabled()) {
                log.trace(sm.getString("asyncContextImpl.fireOnStartAsync"));
            }
            for (AsyncListenerWrapper listener : listenersCopy) {
                try {
                    listener.fireOnStartAsync(event);
                } catch (Throwable t) {
                    ExceptionUtils.handleThrowable(t);
                    log.warn(sm.getString("asyncContextImpl.onStartAsyncError", listener.getClass().getName()), t);
                }
            }
        }
    }

    @Override
    public boolean hasOriginalRequestAndResponse() {
        check();
        return hasOriginalRequestAndResponse;
    }

    /**
     * Performs the internal dispatch for the pending async dispatch operation.
     *
     * @throws ServletException if a servlet error occurs
     * @throws IOException if an I/O error occurs
     */
    protected void doInternalDispatch() throws ServletException, IOException {
        if (log.isTraceEnabled()) {
            logDebug("intDispatch");
        }
        /*
         * Tomcat internal method. Not exposed to applications. Only called when valid to do so. No need to protect
         * against invalid internal state.
         */
        try {
            Runnable runnable = dispatch;
            dispatch = null;
            runnable.run();
            if (!request.isAsync()) {
                fireOnComplete();
            }
        } catch (RuntimeException x) {
            AtomicBoolean result = new AtomicBoolean();
            request.getCoyoteRequest().action(ActionCode.IS_IO_ALLOWED, result);
            /*
             * If IO is allowed then onComplete() will be called from AbstractProcessorLight.process() when
             * AbstractProcessorLight.postProcess() is called. If IO is not allowed then that call will not happen so
             * call onComplete() here. This can't be handled in AbstractProcessorLight.process() as it does not have the
             * information required to determine that onComplete() needs to be called.
             */
            if (!result.get()) {
                fireOnComplete();
            }
            if (x.getCause() instanceof ServletException) {
                throw (ServletException) x.getCause();
            }
            if (x.getCause() instanceof IOException) {
                throw (IOException) x.getCause();
            }
            throw new ServletException(x);
        }
    }


    @Override
    public long getTimeout() {
        check();
        return timeout;
    }


    @Override
    public void setTimeout(long timeout) {
        check();
        this.timeout = timeout;
        request.getCoyoteRequest().action(ActionCode.ASYNC_SETTIMEOUT, Long.valueOf(timeout));
    }


    @Override
    public boolean isAvailable() {
        Context context = this.context;
        if (context == null) {
            return false;
        }
        return context.getState().isAvailable();
    }


    /**
     * Sets the error state and optionally fires onError events to all registered listeners.
     *
     * @param t The throwable that caused the error, or {@code null}
     * @param fireOnError {@code true} if onError should be fired to listeners
     */
    public void setErrorState(Throwable t, boolean fireOnError) {
        /*
         * Tomcat internal method. Not exposed to applications. Only called when valid to do so. No need to protect
         * against invalid internal state.
         */
        if (!hasErrorProcessingStarted.compareAndSet(false, true)) {
            // Skip duplicate error processing
            return;
        }
        if (t != null) {
            request.setAttribute(RequestDispatcher.ERROR_EXCEPTION, t);
        }
        request.getCoyoteRequest().action(ActionCode.ASYNC_ERROR, null);

        if (fireOnError) {
            if (log.isTraceEnabled()) {
                log.trace(sm.getString("asyncContextImpl.fireOnError"));
            }
            AsyncEvent errorEvent =
                    new AsyncEvent(event.getAsyncContext(), event.getSuppliedRequest(), event.getSuppliedResponse(), t);
            List<AsyncListenerWrapper> listenersCopy = new ArrayList<>(listeners);
            // The listeners are application code so need the application's context. Not all callers have bound it.
            Context context = this.context;
            ClassLoader oldCL = context == null ? null : context.bind(Globals.IS_SECURITY_ENABLED, null);
            try {
                for (AsyncListenerWrapper listener : listenersCopy) {
                    try {
                        listener.fireOnError(errorEvent);
                    } catch (Throwable t2) {
                        ExceptionUtils.handleThrowable(t2);
                        log.warn(sm.getString("asyncContextImpl.onErrorError", listener.getClass().getName()), t2);
                    } finally {
                        hasOnErrorReturned.set(true);
                    }
                }
            } finally {
                if (context != null) {
                    context.unbind(Globals.IS_SECURITY_ENABLED, oldCL);
                }
            }
        }

        AtomicBoolean result = new AtomicBoolean();
        request.getCoyoteRequest().action(ActionCode.ASYNC_IS_ERROR, result);
        if (result.get()) {
            // No listener called dispatch() or complete(). This is an error.
            // SRV.2.3.3.3 (search for "error dispatch")
            // Take a local copy to avoid threading issues if another thread
            // clears this (can happen during error handling with non-container
            // threads)
            ServletResponse servletResponse = this.servletResponse;
            if (servletResponse instanceof HttpServletResponse) {
                ((HttpServletResponse) servletResponse).setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
            }

            Context context = this.context;
            if (context != null) {
                Host host = (Host) context.getParent();
                Valve stdHostValve = host.getPipeline().getBasic();
                if (stdHostValve instanceof StandardHostValve) {
                    ((StandardHostValve) stdHostValve).throwable(request, request.getResponse(), t);
                }
            }

            request.getCoyoteRequest().action(ActionCode.ASYNC_IS_ERROR, result);
            if (result.get()) {
                // Still in the error state. The error page did not call
                // complete() or dispatch(). Complete the async processing.
                try {
                    complete();
                } catch (IllegalStateException ise) {
                    /*
                     * The application (or another container thread) may have called complete() or dispatch() after the
                     * check above. That is not an error and the processing that call triggered will clean up. Only
                     * propagate the exception if the request is still in the error state.
                     */
                    request.getCoyoteRequest().action(ActionCode.ASYNC_IS_ERROR, result);
                    if (result.get()) {
                        throw ise;
                    }
                    if (request.isAsyncDispatching()) {
                        /*
                         * The application called dispatch(). As above, clear the error state on the response else
                         * the dispatch will trigger error page handling.
                         */
                        request.getResponse().resetError();
                    }
                }
            }
        } else if (request.isAsyncDispatching()) {
            /*
             * AsyncListener.onError() called dispatch. Clear the error state on the response else the dispatch will
             * trigger error page handling.
             */
            request.getResponse().resetError();
        }
    }


    @Override
    public void incrementInProgressAsyncCount() {
        /*
         * Tomcat internal method. Not exposed to applications. Only called when valid to do so. No need to protect
         * against invalid internal state.
         */
        context.incrementInProgressAsyncCount();
    }


    @Override
    public void decrementInProgressAsyncCount() {
        /*
         * Tomcat internal method. Not exposed to applications. Only called when valid to do so. No need to protect
         * against invalid internal state.
         */
        context.decrementInProgressAsyncCount();
    }


    private void logDebug(String method) {
        String rHashCode;
        String crHashCode;
        String rpHashCode;
        String stage;
        StringBuilder uri = new StringBuilder();
        Request request = this.request;
        if (request == null) {
            rHashCode = "null";
            crHashCode = "null";
            rpHashCode = "null";
            stage = "-";
            uri.append("N/A");
        } else {
            rHashCode = Integer.toHexString(request.hashCode());
            org.apache.coyote.Request coyoteRequest = request.getCoyoteRequest();
            if (coyoteRequest == null) {
                crHashCode = "null";
                rpHashCode = "null";
                stage = "-";
            } else {
                crHashCode = Integer.toHexString(coyoteRequest.hashCode());
                RequestInfo rp = coyoteRequest.getRequestProcessor();
                if (rp == null) {
                    rpHashCode = "null";
                    stage = "-";
                } else {
                    rpHashCode = Integer.toHexString(rp.hashCode());
                    stage = Integer.toString(rp.getStage());
                }
            }
            uri.append(request.getRequestURI());
            if (request.getQueryString() != null) {
                uri.append('?');
                uri.append(request.getQueryString());
            }
        }
        String threadName = Thread.currentThread().getName();
        int len = threadName.length();
        if (len > 20) {
            threadName = threadName.substring(len - 20, len);
        }
        String msg = String.format(
                "Req: %1$8s  CReq: %2$8s  RP: %3$8s  Stage: %4$s  " +
                        "Thread: %5$20s  State: %6$20s  Method: %7$11s  URI: %8$s",
                rHashCode, crHashCode, rpHashCode, stage, threadName, "N/A", method, uri);
        if (log.isTraceEnabled()) {
            log.trace(msg, new DebugException());
        } else {
            log.debug(msg);
        }
    }

    private void check() {
        Request request = this.request;
        if (hasBeenRecycled.get() || request == null) {
            // AsyncContext has been recycled and should not be being used
            throw new IllegalStateException(sm.getString("asyncContextImpl.requestEnded"));
        }
        // Local copy of request (and any other local copies taken before the check above) must be valid.
        if (hasOnErrorReturned.get() && !request.getCoyoteRequest().isRequestThread()) {
            /*
             * Non-container thread is trying to use the AsyncContext after an error has occurred and the call to
             * AsyncListener.onError() has returned. At this point, the non-container thread should not be trying to use
             * the AsyncContext due to possible race conditions.
             */
            throw new IllegalStateException(sm.getString("asyncContextImpl.afterOnError"));
        }
    }

    private static class DebugException extends Exception {
        private static final long serialVersionUID = 1L;
    }

    private static class RunnableWrapper implements Runnable {

        private final Runnable wrapped;
        private final Context context;
        private final org.apache.coyote.Request coyoteRequest;

        RunnableWrapper(Runnable wrapped, Context ctxt, org.apache.coyote.Request coyoteRequest) {
            this.wrapped = wrapped;
            this.context = ctxt;
            this.coyoteRequest = coyoteRequest;
        }

        @SuppressWarnings("deprecation")
        @Override
        public void run() {
            ClassLoader oldCL = context.bind(Globals.IS_SECURITY_ENABLED, null);
            try {
                wrapped.run();
            } catch (Throwable t) {
                ExceptionUtils.handleThrowable(t);
                context.getLogger().error(sm.getString("asyncContextImpl.asyncRunnableError"), t);
                coyoteRequest.setAttribute(RequestDispatcher.ERROR_EXCEPTION, t);
                org.apache.coyote.Response coyoteResponse = coyoteRequest.getResponse();
                coyoteResponse.setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
                coyoteResponse.setError();
            } finally {
                context.unbind(Globals.IS_SECURITY_ENABLED, oldCL);
            }

            // Since this runnable is not executing as a result of a socket
            // event, we need to ensure that any registered dispatches are
            // executed.
            coyoteRequest.action(ActionCode.DISPATCH_EXECUTE, null);
        }
    }


    private static class AsyncRunnable implements Runnable {

        private final AsyncDispatcher applicationDispatcher;
        private final Request request;
        private final ServletRequest servletRequest;
        private final ServletResponse servletResponse;

        AsyncRunnable(Request request, AsyncDispatcher applicationDispatcher, ServletRequest servletRequest,
                ServletResponse servletResponse) {
            this.request = request;
            this.applicationDispatcher = applicationDispatcher;
            this.servletRequest = servletRequest;
            this.servletResponse = servletResponse;
        }

        @Override
        public void run() {
            request.getCoyoteRequest().action(ActionCode.ASYNC_DISPATCHED, null);
            try {
                applicationDispatcher.dispatch(servletRequest, servletResponse);
            } catch (Exception e) {
                throw new RuntimeException(sm.getString("asyncContextImpl.asyncDispatchError"), e);
            }
        }
    }
}
