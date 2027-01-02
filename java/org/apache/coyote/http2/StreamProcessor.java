/*
 *  Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements.  See the NOTICE file distributed with
 *  this work for additional information regarding copyright ownership.
 *  The ASF licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.apache.coyote.http2;

import java.io.File;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.ServletConnection;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.coyote.AbstractProcessor;
import org.apache.coyote.ActionCode;
import org.apache.coyote.Adapter;
import org.apache.coyote.ContinueResponseTiming;
import org.apache.coyote.ErrorState;
import org.apache.coyote.NonPipeliningProcessor;
import org.apache.coyote.Request;
import org.apache.coyote.RequestGroupInfo;
import org.apache.coyote.Response;
import org.apache.coyote.http11.filters.GzipOutputFilter;
import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;
import org.apache.tomcat.util.buf.ByteChunk;
import org.apache.tomcat.util.http.FastHttpDateFormat;
import org.apache.tomcat.util.http.MimeHeaders;
import org.apache.tomcat.util.http.parser.HttpParser;
import org.apache.tomcat.util.net.AbstractEndpoint.Handler.SocketState;
import org.apache.tomcat.util.net.DispatchType;
import org.apache.tomcat.util.net.SendfileState;
import org.apache.tomcat.util.net.SocketEvent;
import org.apache.tomcat.util.net.SocketWrapperBase;
import org.apache.tomcat.util.res.StringManager;

class StreamProcessor extends AbstractProcessor implements NonPipeliningProcessor {

    private static final Log log = LogFactory.getLog(StreamProcessor.class);
    private static final StringManager sm = StringManager.getManager(StreamProcessor.class);

    private static final Set<String> H2_PSEUDO_HEADERS_REQUEST = new HashSet<>();

    private final Lock processLock = new ReentrantLock();
    private final Http2UpgradeHandler handler;
    private final Stream stream;
    // True while this processor is registered as a waiting processor. Only modified while holding processLock.
    private volatile boolean waiting = false;
    /*
     * True while the superclass is processing an event (service(), dispatch(), asyncDispatch() etc.), during which the
     * adapter is using the request and response. Used to detect a sendfile write that completes in-line.
     */
    private volatile boolean processing = false;
    /*
     * True once the clean-up of the stream has been deferred until an asynchronous sendfile write finishes. Volatile as
     * it is read, without holding processLock, when the connection is closed.
     */
    private volatile boolean sendfileCleanupDeferred = false;
    /*
     * Set if an event has decided that the request and response must not be returned to the pool for re-use but the
     * clean-up, which includes recycling, has been deferred until a sendfile write finishes. Only accessed while
     * holding processLock.
     */
    private boolean sendfileReuseDisallowed = false;
    /*
     * True if service() returned SocketState.SENDFILE, which means that nothing has updated the request statistics. In
     * all other cases the statistics are updated before the clean-up is started (by service() or by the code that
     * processes an asynchronous dispatch). Only accessed while holding processLock.
     */
    private boolean sendfileStatisticsPending = false;
    private SendfileData sendfileData = null;
    private SendfileState sendfileState = null;
    private boolean responseFinished = false;
    private boolean swallowResponse = false;

    static {
        H2_PSEUDO_HEADERS_REQUEST.add(":method");
        H2_PSEUDO_HEADERS_REQUEST.add(":scheme");
        H2_PSEUDO_HEADERS_REQUEST.add(":authority");
        H2_PSEUDO_HEADERS_REQUEST.add(":path");
    }

    StreamProcessor(Http2UpgradeHandler handler, Stream stream, Adapter adapter, SocketWrapperBase<?> socketWrapper) {
        super(adapter, stream.getCoyoteRequest(), stream.getCoyoteResponse());
        this.handler = handler;
        this.stream = stream;
        stream.setStreamProcessor(this);
        setSocketWrapper(socketWrapper);
    }


    final void process(SocketEvent event) {
        try {
            // Note: The regular processor uses the socketWrapper lock, but using that here triggers a deadlock
            processLock.lock();
            // HTTP/2 equivalent of AbstractConnectionHandler#process() without the socket <-> processor mapping
            try {
                /*
                 * In some scenarios, error handling may trigger multiple ERROR events for the same stream. The first
                 * ERROR event processed will close the stream, replace it and recycle it. Once the stream has been
                 * replaced it should not be used for processing any further events. When it is known that processing is
                 * going to be a NO-OP, exit early.
                 */
                /*
                 * The exception is a processor that is registered as a waiting processor (asynchronous processing).
                 * The connection thread replaces the stream when it raises a stream error. A waiting processor can only
                 * complete its clean-up (remove itself from the waiting processors and recycle itself) by processing
                 * an event so it must not ignore events just because the stream has been replaced.
                 */
                if (!waiting && !stream.equals(handler.getStream(stream.getIdAsInt()))) {
                    return;
                }
                // Avoid duplicate timeout events
                if (event == SocketEvent.TIMEOUT && !checkAsyncTimeoutGeneration()) {
                    return;
                }
                SocketState state = SocketState.CLOSED;
                boolean reuseRequestAndResponse = false;
                boolean cleanupDeferred = false;
                try {
                    if (event == SocketEvent.ERROR) {
                        /*
                         * If the connection thread raised a stream error while the request was being processed, make
                         * the error visible to the application. It is set here, on the thread that owns the request,
                         * and not by the connection thread, since the attributes of the request are not thread-safe.
                         */
                        StreamException streamError = stream.getStreamError();
                        if (streamError != null && request.getAttribute(RequestDispatcher.ERROR_EXCEPTION) == null) {
                            request.setAttribute(RequestDispatcher.ERROR_EXCEPTION, streamError);
                        }
                    }
                    processing = true;
                    try {
                        state = process(socketWrapper, event);
                    } finally {
                        processing = false;
                    }
                    /*
                     * The request and response may only be returned to the pool for re-use if the stream ended cleanly.
                     * If the stream ended with either a timeout or an error that prevents further I/O (e.g. an
                     * asynchronous timeout or error while an application thread was blocked in a write), a
                     * non-container thread may still be using the request and/or response. Re-using them in that case
                     * could result in the remaining data being written to a different stream, possibly on a different
                     * connection.
                     */
                    if (SocketEvent.TIMEOUT != event) {
                        reuseRequestAndResponse = getErrorState().isIoAllowed();
                    }
                    /*
                     * If an asynchronous sendfile write is still in progress, the response has not been written and the
                     * write still uses the request, the response and the stream. They can't be closed (that could send a
                     * reset before the response has been written) or recycled (that could return the request and
                     * response to the pool for re-use) until the write has finished. The clean-up is performed then.
                     * See sendfileComplete(). Decide once, here, as the write may finish while this method is running.
                     */
                    if (state == SocketState.CLOSED && isSendfileInProgress()) {
                        /*
                         * Record the deferral first, then check if the connection has been closed. Closing the
                         * connection sets its state first, then looks for deferred clean-ups. At least one of the two
                         * sees the other. If the connection is closed, the write won't be notified so there is nothing
                         * to wait for.
                         */
                        sendfileCleanupDeferred = true;
                        cleanupDeferred = !handler.isConnectionClosed();
                        if (!cleanupDeferred) {
                            /*
                             * The connection has been closed so the clean-up can't wait for the write. A callback for
                             * the write may already be running, and still using the request and response, so don't
                             * allow another stream, possibly on another connection, to obtain them.
                             */
                            reuseRequestAndResponse = false;
                        }
                    }
                    if (sendfileData != null && sendfileData.failed) {
                        // A failed write may not have released everything it used
                        reuseRequestAndResponse = false;
                    }
                    if (cleanupDeferred && !reuseRequestAndResponse) {
                        // Remember the decision (e.g. after a timeout) for when the clean-up is performed
                        sendfileReuseDisallowed = true;
                    }

                    if (state == SocketState.LONG) {
                        waiting = true;
                        handler.getProtocol().getHttp11Protocol().addWaitingProcessor(this);
                        // The connection thread may have raised a stream error before the request became async
                        stream.notifyProcessorOfStreamError(this);
                    } else if (state == SocketState.CLOSED) {
                        waiting = false;
                        handler.getProtocol().getHttp11Protocol().removeWaitingProcessor(this);
                        if (!cleanupDeferred) {
                            closeStream();
                        }
                    }
                } catch (Exception e) {
                    String msg = sm.getString("streamProcessor.error.connection", stream.getConnectionId(),
                            stream.getIdAsString());
                    if (log.isDebugEnabled()) {
                        log.debug(msg, e);
                    }
                    ConnectionException ce = new ConnectionException(msg, Http2Error.INTERNAL_ERROR, e);
                    stream.close(ce);
                    state = SocketState.CLOSED;
                    reuseRequestAndResponse = false;
                } finally {
                    if (state == SocketState.CLOSED && !cleanupDeferred) {
                        if (sendfileStatisticsPending) {
                            // service() returned SENDFILE and the sendfile operation has not been cleaned up (e.g.
                            // the connection was closed) so nothing has updated the statistics
                            sendfileStatisticsPending = false;
                            request.updateCounters();
                        }
                        /*
                         * Recycle this processor before the stream is recycled as recycling the stream will add the
                         * request and the response to the pool for re-use (if re-use is enabled) and the request
                         * statistics updating in StreamProcessor.recycle() needs to happen before the request and
                         * response are added to the pool to avoid concurrency issues corrupting the statistics.
                         */
                        recycle();
                        stream.recycle(reuseRequestAndResponse);
                    }
                }
            } finally {
                processLock.unlock();
            }
        } finally {
            handler.executeQueuedStream();
        }
    }


    @Override
    protected final void prepareResponse() throws IOException {
        response.setCommitted(true);
        if (handler.hasAsyncIO() && handler.getProtocol().getUseSendfile()) {
            prepareSendfile();
        }
        prepareHeaders(request, response, sendfileData == null, handler.getProtocol(), stream);
        stream.writeHeaders();
    }


    private void prepareSendfile() {
        String fileName =
                (String) stream.getCoyoteRequest().getAttribute(org.apache.coyote.Constants.SENDFILE_FILENAME_ATTR);
        if (fileName != null) {
            sendfileData = new SendfileData();
            sendfileData.path = new File(fileName).toPath();
            sendfileData.pos = ((Long) stream.getCoyoteRequest()
                    .getAttribute(org.apache.coyote.Constants.SENDFILE_FILE_START_ATTR)).longValue();
            sendfileData.end =
                    ((Long) stream.getCoyoteRequest().getAttribute(org.apache.coyote.Constants.SENDFILE_FILE_END_ATTR))
                            .longValue();
            sendfileData.left = sendfileData.end - sendfileData.pos;
            sendfileData.stream = stream;
            sendfileData.processor = this;
        }
    }


    /*
     * Connection-specific header fields are not allowed in HTTP/2 (RFC 9113, section 8.2.2). Static so it can be used
     * by Stream when writing early hints.
     */
    static void removeConnectionSpecificHeaders(MimeHeaders headers) {
        for (String name : Constants.CONNECTION_SPECIFIC_HEADERS) {
            headers.removeHeader(name);
        }
    }


    // Static so it can be used by Stream to build the MimeHeaders required for
    // an ACK. For that use case coyoteRequest, protocol and stream will be null.
    static void prepareHeaders(Request coyoteRequest, Response coyoteResponse, boolean noSendfile,
            Http2Protocol protocol, Stream stream) {
        MimeHeaders headers = coyoteResponse.getMimeHeaders();
        int statusCode = coyoteResponse.getStatus();

        // Add the pseudo header for status
        headers.addValue(":status").setString(Integer.toString(statusCode));

        removeConnectionSpecificHeaders(headers);

        // Check to see if a response body is permitted
        boolean entityBody = !(statusCode < 200 || statusCode == 204 || statusCode == 205 || statusCode == 304);

        // Compression can't be used with sendfile or when there is no response body
        // Need to check for compression (and set headers appropriately) before
        // adding headers below
        if (entityBody && noSendfile && protocol != null && protocol.useCompression(coyoteRequest, coyoteResponse)) {
            // Enable compression. Headers will have been set. Need to configure
            // output filter at this point.
            stream.addOutputFilter(new GzipOutputFilter());
        }

        // A SC_NO_CONTENT response may include entity headers
        if (entityBody || statusCode == HttpServletResponse.SC_NO_CONTENT) {
            String contentType = coyoteResponse.getContentType();
            if (contentType != null) {
                headers.setValue("content-type").setString(contentType);
            }
            String contentLanguage = coyoteResponse.getContentLanguage();
            if (contentLanguage != null) {
                headers.setValue("content-language").setString(contentLanguage);
            }
        }

        if (entityBody) {
            // Add a content-length header if a content length has been set unless
            // the application has already added one
            long contentLength = coyoteResponse.getContentLengthLong();
            if (contentLength != -1 && headers.getValue("content-length") == null) {
                headers.addValue("content-length").setLong(contentLength);
            }
        } else {
            // Disable response body
            if (stream != null) {
                stream.configureVoidOutputFilter();
            }
            if (statusCode == 205) {
                // RFC 7231 requires the server to explicitly signal an empty
                // response in this case
                coyoteResponse.setContentLength(0);
            } else {
                coyoteResponse.setContentLength(-1);
            }
        }

        // Add date header unless it is an informational response or the
        // application has already set one
        if (statusCode >= 200 && headers.getValue("date") == null) {
            headers.addValue("date").setString(FastHttpDateFormat.getCurrentDate());
        }

        // Server header
        if (protocol != null) {
            String server = protocol.getHttp11Protocol().getServer();
            if (server == null) {
                if (protocol.getHttp11Protocol().getServerRemoveAppProvidedValues()) {
                    headers.removeHeader("server");
                }
            } else {
                // server always overrides anything the app might set
                headers.setValue("Server").setString(server);
            }

            // Announce the configured alternative service so clients can
            // discover it without any pre-configuration. The alternative
            // service is assumed to listen on the same port as this
            // request. An Alt-Svc header set by the application takes
            // precedence.
            String altService = protocol.getHttp11Protocol().getAltService();
            if (altService != null &&
                    headers.getValue(org.apache.coyote.http11.Constants.ALT_SVC_HEADER_NAME) == null) {
                headers.addValue(org.apache.coyote.http11.Constants.ALT_SVC_HEADER_NAME)
                        .setString(altService + "=\":" + coyoteRequest.getServerPort() + "\"");
            }
        }
    }


    @Override
    protected final void finishResponse() throws IOException {
        // As for HTTP/1.1 and AJP, do not try again if the first attempt failed
        if (responseFinished) {
            return;
        }
        responseFinished = true;
        if (swallowResponse) {
            // Do not end the stream normally so that it is reset when it is closed
            return;
        }
        sendfileState = handler.processSendfile(sendfileData);
        if (!(sendfileState == SendfileState.PENDING)) {
            stream.getOutputBuffer().end();
        }
    }


    @Override
    protected final void ack(ContinueResponseTiming continueResponseTiming) {
        // Only try and send the ACK for ALWAYS or if the timing of the request
        // to send the ACK matches the current configuration.
        if (continueResponseTiming == ContinueResponseTiming.ALWAYS ||
                continueResponseTiming == handler.getProtocol().getContinueResponseTimingInternal()) {
            if (!response.isCommitted() && request.hasExpectation()) {
                try {
                    stream.writeAck();
                } catch (IOException ioe) {
                    setErrorState(ErrorState.CLOSE_CONNECTION_NOW, ioe);
                }
            }
        }
    }


    @Override
    protected void earlyHints() throws IOException {
        stream.writeEarlyHints();
    }


    @Override
    protected final void flush() throws IOException {
        stream.getOutputBuffer().flush();
    }


    @Override
    protected final int available(boolean doRead) {
        return stream.getInputBuffer().available();
    }


    @Override
    protected final void setRequestBody(ByteChunk body) {
        stream.getInputBuffer().insertReplayedBody(body);
        // The request that triggered the replay (e.g. a redirect) may have had a different content length
        request.setContentLength(body.getLength());
        try {
            stream.receivedEndOfStream();
        } catch (Http2Exception ignore) {
            // Exception will not be thrown in this case
        }
    }


    @Override
    protected final void setSwallowResponse() {
        swallowResponse = true;
    }


    @Override
    protected final void disableSwallowRequest() {
        // NO-OP
        // HTTP/2 has to swallow any input received to ensure that the flow
        // control windows are correctly tracked.
    }


    @Override
    protected void processSocketEvent(SocketEvent event, boolean dispatch) {
        if (dispatch) {
            handler.processStreamOnContainerThread(this, event);
        } else {
            this.process(event);
        }
    }


    @Override
    protected final boolean isReadyForRead() {
        return stream.getInputBuffer().isReadyForRead();
    }


    @Override
    protected final boolean isRequestBodyFullyRead() {
        return stream.getInputBuffer().isRequestBodyFullyRead();
    }


    @Override
    protected final void registerReadInterest() {
        // Should never be called for StreamProcessor as isReadyForRead() is
        // overridden
        throw new UnsupportedOperationException();
    }


    @Override
    protected final boolean isReadyForWrite() {
        return stream.isReadyForWrite();
    }


    @Override
    protected final void executeDispatches() {
        Iterator<DispatchType> dispatches = getIteratorAndClearDispatches();
        /*
         * Compare with superclass that uses SocketWrapper A sync is not necessary here as the window sizes are updated
         * with syncs before the dispatches are executed and it is the window size updates that need to be complete
         * before the dispatch executes.
         */
        while (dispatches != null && dispatches.hasNext()) {
            DispatchType dispatchType = dispatches.next();
            /*
             * Dispatch on new thread. Firstly, this avoids a deadlock on the SocketWrapper as Streams being processed
             * by container threads lock the SocketProcessor before they lock the SocketWrapper which is the opposite
             * order to container threads processing via Http2UpgradeHandler. Secondly, this code executes after a
             * Window update has released one or more Streams. By dispatching each Stream to a dedicated thread, those
             * Streams may progress concurrently.
             */
            processSocketEvent(dispatchType.getSocketStatus(), true);
        }
    }


    @Override
    protected boolean isTrailerFieldsReady() {
        return stream.isTrailerFieldsReady();
    }


    @Override
    protected boolean isTrailerFieldsSupported() {
        return stream.isTrailerFieldsSupported();
    }


    @Override
    protected String getProtocolRequestId() {
        return stream.getIdAsString();
    }


    Stream getStream() {
        return stream;
    }


    /*
     * Closes the stream once the request has been processed and the response written. This sends any reset that is
     * required and performs the stream clean-up. The caller must hold processLock and is responsible for recycling the
     * processor and the stream afterwards.
     */
    private void closeStream() {
        if (!stream.isInputFinished() && getErrorState().isIoAllowed() && stream.canReset()) {
            // The request has been processed but the request body has not been
            // fully read. This typically occurs when Tomcat rejects an upload
            // of some form (e.g. PUT or POST). Need to tell the client not to
            // send any more data on this stream (reset). If the stream can no
            // longer be reset (e.g. a reset has already been sent) there is
            // nothing to send. The final else block performs the clean-up.
            StreamException se =
                    new StreamException(sm.getString("streamProcessor.cancel", stream.getConnectionId(),
                            stream.getIdAsString()), Http2Error.NO_ERROR, stream.getIdAsInt());
            stream.close(se);
        } else if (!getErrorState().isConnectionIoAllowed()) {
            ConnectionException ce = new ConnectionException(
                    sm.getString("streamProcessor.error.connection", stream.getConnectionId(),
                            stream.getIdAsString()),
                    Http2Error.INTERNAL_ERROR);
            stream.close(ce);
        } else if (!getErrorState().isIoAllowed()) {
            StreamException se = stream.getResetException();
            if (se == null && stream.canReset()) {
                se = new StreamException(
                        sm.getString("streamProcessor.error.stream", stream.getConnectionId(),
                                stream.getIdAsString()),
                        Http2Error.INTERNAL_ERROR, stream.getIdAsInt());
            }
            /*
             * If the stream is already closed (e.g. the client has already reset it), se will be null
             * and there is no need to send a reset in response. Still need to call close to perform the necessary clean-up.
             */
            stream.close(se);
        } else {
            if (!stream.isActive()) {
                /*
                 * Still need to call close to perform the necessary clean-up but no need to send reset
                 * since the stream is not active so pass null.
                 */
                stream.close(null);
            }
        }
    }


    /*
     * True if an asynchronous sendfile write has been started and has not yet finished. While this is true the write
     * uses the request, the response and the stream.
     */
    private boolean isSendfileInProgress() {
        return sendfileState == SendfileState.PENDING && sendfileData != null && !sendfileData.complete;
    }


    /*
     * Package private only so that tests can wait for this state rather than sleep and hope that it has been reached.
     * Not used by production code.
     *
     * Returns true if an asynchronous sendfile write has been started, has not finished and processing of the event
     * that started it has finished. In that state the write is pending with the poller (or on the thread that is
     * completing it). The lock is only tried, not waited for: if it is held, an event is being processed and this
     * state has not been reached (or is about to change).
     */
    boolean isSendfilePending() {
        if (!processLock.tryLock()) {
            return false;
        }
        try {
            return isSendfileInProgress();
        } finally {
            processLock.unlock();
        }
    }


    /*
     * Package private only so that tests can wait for this state rather than sleep and hope that it has been reached.
     * Not used by production code.
     *
     * Returns true if the clean-up of the stream has been deferred until a pending asynchronous sendfile write
     * finishes.
     */
    boolean isSendfileCleanupDeferred() {
        return sendfileCleanupDeferred;
    }


    /*
     * Called once the connection has been closed. Closing the socket cancels its registration with the poller so a
     * sendfile write that is pending is never notified. If the clean-up of this stream was deferred until it finished,
     * trigger it now. This is an event, processed on a container thread, since this method may be called while the
     * connection holds locks that a thread processing a stream may need.
     */
    final void connectionClosed() {
        if (sendfileCleanupDeferred && !stream.isRecycled()) {
            processSocketEvent(SocketEvent.ERROR, true);
        }
    }


    /*
     * Called when an asynchronous sendfile operation has finished, either because the last write has completed and
     * END_STREAM has been written or because the operation was abandoned (the stream was reset or a write failed).
     * Nothing will use the request, response or stream for the operation after this call.
     *
     * When sendfile is pending service() returns SocketState.SENDFILE, which means the clean-up that follows
     * SocketState.CLOSED is not performed. It is performed here instead. The same applies if an event closed the stream
     * while the operation was in progress since that clean-up is deferred until now.
     */
    final void sendfileComplete() {
        processLock.lock();
        try {
            if (processing) {
                // The operation finished in-line. process() will perform the clean-up once the event has been
                // processed.
                return;
            }
            if (stream.isRecycled()) {
                // Already cleaned up
                return;
            }
            handler.getProtocol().getHttp11Protocol().removeWaitingProcessor(this);
            if (sendfileStatisticsPending) {
                sendfileStatisticsPending = false;
                request.updateCounters();
            }
            if (stream.equals(handler.getStream(stream.getIdAsInt()))) {
                // Not closed yet. If it has already been closed (and replaced) only the recycling is left to do.
                closeStream();
            }
            recycle();
            /*
             * A failed write may not have released everything it used so don't re-use the request and response. Also
             * respect any earlier decision not to re-use them. If the connection has been closed, don't re-use them
             * whichever thread performs the clean-up. Whether the write finishes first, or the connection being closed
             * triggers the clean-up first, depends on the connector and on timing. Not re-using them makes the outcome
             * the same in both cases.
             */
            stream.recycle(getErrorState().isIoAllowed() && !sendfileReuseDisallowed &&
                    !(sendfileData != null && sendfileData.failed) && !handler.isConnectionClosed());
        } finally {
            processLock.unlock();
        }
    }


    @Override
    public final void recycle() {
        // StreamProcessor instances are not re-used.

        // Calling removeRequestProcessor even though the RequestProcessor was
        // never added will add the values from the RequestProcessor to the
        // running total for the GlobalRequestProcessor
        RequestGroupInfo global = handler.getProtocol().getGlobal();
        if (global != null) {
            global.removeRequestProcessor(request.getRequestProcessor());
        }

        /*
         * Clear the statistics ready for re-use of the request. If we don't clear the statistics, the statistics for
         * the current request will be included in the statistics for all future requests.
         */
        request.getRequestProcessor().recycleStatistcs();

        /*
         * If the response was abandoned, the output filters will not have been asked to end the response. Release any
         * resources they hold. This is a NO-OP for filters that ended the response normally.
         */
        stream.recycleOutputFilters();

        // Clear fields that can be cleared to aid GC and trigger NPEs if this
        // is reused
        setSocketWrapper(null);
    }


    @Override
    protected final Log getLog() {
        return log;
    }


    @Override
    protected ServletConnection getServletConnection() {
        return handler.getServletConnection();
    }


    @Override
    public final void pause() {
        // NO-OP. Handled by the Http2UpgradeHandler
    }


    @Override
    public final SocketState service(SocketWrapperBase<?> socket) throws IOException {
        try {
            if (validateRequest()) {
                adapter.service(request, response);
            } else {
                response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
                adapter.log(request, response, 0);
                setErrorState(ErrorState.CLOSE_CLEAN, null);
            }
        } catch (Exception e) {
            if (log.isDebugEnabled()) {
                log.debug(sm.getString("streamProcessor.service.error"), e);
            }
            response.setStatus(500);
            if (response.isCommitted()) {
                /*
                 * The client has been sent part of a response. Do not end the stream normally so that it is reset
                 * when it is closed and the client can see that the response is incomplete. If the response has not
                 * been committed, the client is sent a complete error response.
                 */
                setSwallowResponse();
            }
            setErrorState(ErrorState.CLOSE_NOW, e);
        }

        if (sendfileState == SendfileState.PENDING) {
            if (sendfileData != null && sendfileData.complete) {
                // The sendfile completed in-line. The stream needs the normal CLOSED clean-up.
                request.updateCounters();
                return SocketState.CLOSED;
            }
            // The statistics are updated when the sendfile operation finishes
            sendfileStatisticsPending = true;
            return SocketState.SENDFILE;
        } else if (isAsync() && getErrorState().isIoAllowed()) {
            /*
             * The error state (e.g. CLOSE_CLEAN after an aborted upload) still permits I/O and the application has
             * started asynchronous processing so it still owns the request and response. Closing the stream now would
             * recycle them, and return them to the pool for re-use, while the application is still using them. Remain
             * in asynchronous mode. The stream is closed, with the unread request body cancelled, once asynchronous
             * processing ends.
             */
            return SocketState.LONG;
        } else if (getErrorState().isError()) {
            action(ActionCode.CLOSE, null);
            // A pending async error is counted when it is processed
            if (!isAsyncErrorPending()) {
                request.updateCounters();
            }
            return SocketState.CLOSED;
        } else if (isAsync()) {
            return SocketState.LONG;
        } else {
            action(ActionCode.CLOSE, null);
            request.updateCounters();
            return SocketState.CLOSED;
        }
    }


    /*
     * In HTTP/1.1 some aspects of the request are validated as the request is parsed and the request rejected
     * immediately with a 400 response. These checks are performed in Http11InputBuffer. Because, in Tomcat's HTTP/2
     * implementation, incoming frames are processed on one thread while the corresponding request/response is processed
     * on a separate thread, rejecting invalid requests is more involved.
     *
     * One approach would be to validate the request during parsing, note any validation errors and then generate a 400
     * response once processing moves to the separate request/response thread. This would require refactoring to track
     * the validation errors.
     *
     * A second approach, and the one currently adopted, is to perform the validation shortly after processing of the
     * received request passes to the separate thread and to generate a 400 response if validation fails.
     *
     * The checks performed below are based on the checks in Http11InputBuffer.
     */
    private boolean validateRequest() {
        // Check for issues during header processing. Include:
        // - invalid (incorrectly formatted) :authority header
        // - invalid (incorrectly formatted) host header
        if (request.getNote(Request.NOTE_BAD_REQUEST) != null) {
            return false;
        }

        // Method name must be a token
        if (!HttpParser.isToken(request.getMethod())) {
            return false;
        }

        // Scheme must adhere to RFC 3986 - null scheme possible with CONNECT
        String scheme = request.scheme().toString();
        if (scheme != null && !HttpParser.isScheme(scheme)) {
            return false;
        }

        HttpParser httpParser = handler.getProtocol().getHttp11Protocol().getHttpParser();

        // Invalid character in request target
        // (other checks such as valid %nn happen later)
        ByteChunk bc = request.requestURI().getByteChunk();
        for (int i = bc.getStart(); i < bc.getEnd(); i++) {
            if (httpParser.isNotRequestTargetRelaxed(bc.getBuffer()[i])) {
                return false;
            }
        }

        // Ensure the query string doesn't contain invalid characters.
        // (other checks such as valid %nn happen later)
        String qs = request.queryString().toString();
        if (qs != null) {
            for (char c : qs.toCharArray()) {
                if (!httpParser.isQueryRelaxed(c)) {
                    return false;
                }
            }
        }

        // HTTP header names must be tokens.
        // Stream#emitHeader() checks that all the pseudo headers appear first.
        MimeHeaders headers = request.getMimeHeaders();
        Enumeration<String> names = headers.names();
        while (names.hasMoreElements()) {
            String name = names.nextElement();
            if (!H2_PSEUDO_HEADERS_REQUEST.contains(name) && !HttpParser.isToken(name)) {
                return false;
            }
        }

        return true;
    }


    @Override
    protected final boolean flushBufferedWrite() throws IOException {
        if (log.isTraceEnabled()) {
            log.trace(sm.getString("streamProcessor.flushBufferedWrite.entry", stream.getConnectionId(),
                    stream.getIdAsString()));
        }
        if (stream.flush(false)) {
            // The buffer wasn't fully flushed so re-register the
            // stream for write. Note this does not go via the
            // Response since the write registration state at
            // that level should remain unchanged. Once the buffer
            // has been emptied then the code below will call
            // dispatch() which will enable the
            // Response to respond to this event.
            if (stream.isReadyForWrite()) {
                // Unexpected
                throw new IllegalStateException();
            }
            return true;
        }
        return false;
    }


    @Override
    protected final SocketState dispatchEndRequest() throws IOException {
        return SocketState.CLOSED;
    }


    /**
     * {@inheritDoc}
     * <p>
     * First checks for a stream read timeout and processes it if detected. If no stream read timeout is detected then
     * the superclass is called to check for an asynchronous processing timeout.
     */
    @Override
    public void timeoutAsync(long now) {
        if (now != Long.MIN_VALUE && stream.getInputBuffer().timeoutRead(now)) {
            stream.getCoyoteRequest().setAttribute(RequestDispatcher.ERROR_EXCEPTION,
                    new SocketTimeoutException(sm.getString("streamProcessor.streamReadTimeout")));
            processSocketEvent(SocketEvent.ERROR, true);
        } else {
            super.timeoutAsync(now);
        }
    }
}
