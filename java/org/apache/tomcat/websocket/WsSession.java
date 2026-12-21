/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.tomcat.websocket;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import javax.naming.NamingException;
import javax.websocket.ClientEndpointConfig;
import javax.websocket.CloseReason;
import javax.websocket.CloseReason.CloseCodes;
import javax.websocket.DeploymentException;
import javax.websocket.Endpoint;
import javax.websocket.EndpointConfig;
import javax.websocket.Extension;
import javax.websocket.MessageHandler;
import javax.websocket.MessageHandler.Partial;
import javax.websocket.MessageHandler.Whole;
import javax.websocket.PongMessage;
import javax.websocket.RemoteEndpoint;
import javax.websocket.SendResult;
import javax.websocket.Session;
import javax.websocket.WebSocketContainer;
import javax.websocket.server.ServerEndpointConfig;
import javax.websocket.server.ServerEndpointConfig.Configurator;

import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;
import org.apache.tomcat.InstanceManager;
import org.apache.tomcat.util.ExceptionUtils;
import org.apache.tomcat.util.res.StringManager;
import org.apache.tomcat.websocket.pojo.PojoEndpointBase;
import org.apache.tomcat.websocket.pojo.PojoEndpointServer;
import org.apache.tomcat.websocket.server.DefaultServerEndpointConfigurator;

/**
 * Implementation of a WebSocket session.
 */
public class WsSession implements Session {

    private final Log log = LogFactory.getLog(WsSession.class); // must not be static
    private static final StringManager sm = StringManager.getManager(WsSession.class);

    // An ellipsis is a single character that looks like three periods in a row
    // and is used to indicate a continuation.
    private static final byte[] ELLIPSIS_BYTES = "\u2026".getBytes(StandardCharsets.UTF_8);
    // An ellipsis is three bytes in UTF-8
    private static final int ELLIPSIS_BYTES_LEN = ELLIPSIS_BYTES.length;

    private static final boolean SEC_CONFIGURATOR_USES_IMPL_DEFAULT;

    private static final AtomicLong ids = new AtomicLong(0);

    static {
        // Use fake end point and path. They are never used, they just need to
        // be sufficient to pass the validation tests.
        ServerEndpointConfig.Builder builder = ServerEndpointConfig.Builder.create(Object.class, "/");
        ServerEndpointConfig sec = builder.build();
        SEC_CONFIGURATOR_USES_IMPL_DEFAULT =
                sec.getConfigurator().getClass().equals(DefaultServerEndpointConfigurator.class);
    }

    private final Endpoint localEndpoint;
    private final WsRemoteEndpointImplBase wsRemoteEndpoint;
    private final AtomicBoolean connectionClosed = new AtomicBoolean();
    private final RemoteEndpoint.Async remoteEndpointAsync;
    private final RemoteEndpoint.Basic remoteEndpointBasic;
    private final ClassLoader applicationClassLoader;
    private final WsWebSocketContainer webSocketContainer;
    private final URI requestUri;
    private final Map<String,List<String>> requestParameterMap;
    private final String queryString;
    private final Principal userPrincipal;
    private final EndpointConfig endpointConfig;

    private final List<Extension> negotiatedExtensions;
    private final String subProtocol;
    private final Map<String,String> pathParameters;
    private final boolean secure;
    private final String httpSessionId;
    private final String id;

    // Expected to handle message types of <String> only
    private volatile MessageHandler textMessageHandler = null;
    // Expected to handle message types of <ByteBuffer> only
    private volatile MessageHandler binaryMessageHandler = null;
    private volatile MessageHandler.Whole<PongMessage> pongMessageHandler = null;
    private final AtomicReference<State> state = new AtomicReference<>(State.OPEN);
    private final Map<String,Object> userProperties = new ConcurrentHashMap<>();
    private volatile int maxBinaryMessageBufferSize = Constants.DEFAULT_BUFFER_SIZE;
    private volatile int maxTextMessageBufferSize = Constants.DEFAULT_BUFFER_SIZE;
    private volatile long maxIdleTimeout = 0;
    private volatile long lastActiveReadNanos = System.nanoTime();
    private volatile long lastActiveWriteNanos = System.nanoTime();
    private final Map<FutureToSendHandler,FutureToSendHandler> futures = new ConcurrentHashMap<>();
    private volatile Long sessionCloseTimeoutExpiry;
    /*
     * The end point's onClose method must not be called until the call to its onOpen method has ended. A session is
     * registered with the container before onOpen is called, so that it is included in getOpenSessions(), which means
     * that another thread, for example one that is shutting down the container, may close the session while onOpen is
     * running.
     */
    private final Object openLock = new Object();
    // The thread that is calling the end point's onOpen method, null if that call has not started or has ended
    private Thread openThread = null;
    /*
     * The close reason for a call to the end point's onClose method that has been deferred until onOpen has ended. It
     * is set, with openLock held, from the point the call is deferred until that call has ended. The close of the
     * session may be completed in that time, for example because the session close timeout expires, but the session
     * has to remain usable, as it is for a call to onClose that is not deferred, since the session data must be
     * preserved until onClose has completed. It is volatile as the check of the session state reads it without the
     * lock.
     */
    private volatile CloseReason deferredOnClose = null;


    /**
     * Creates a new WebSocket session for communication between the provided client and remote end points. The result
     * of {@link Thread#getContextClassLoader()} at the time this constructor is called will be used when calling
     * {@link Endpoint#onClose(Session, CloseReason)}.
     *
     * @param clientEndpointHolder The end point managed by this code
     * @param wsRemoteEndpoint     The other / remote end point
     * @param wsWebSocketContainer The container that created this session
     * @param negotiatedExtensions The agreed extensions to use for this session
     * @param subProtocol          The agreed sub-protocol to use for this session
     * @param pathParameters       The path parameters associated with the request that initiated this session or
     *                                 <code>null</code> if this is a client session
     * @param secure               Was this session initiated over a secure connection?
     * @param clientEndpointConfig The configuration information for the client end point
     *
     * @throws DeploymentException if an invalid encoder is specified
     */
    public WsSession(ClientEndpointHolder clientEndpointHolder, WsRemoteEndpointImplBase wsRemoteEndpoint,
            WsWebSocketContainer wsWebSocketContainer, List<Extension> negotiatedExtensions, String subProtocol,
            Map<String,String> pathParameters, boolean secure, ClientEndpointConfig clientEndpointConfig)
            throws DeploymentException {
        this.wsRemoteEndpoint = wsRemoteEndpoint;
        this.wsRemoteEndpoint.setSession(this);
        this.remoteEndpointAsync = new WsRemoteEndpointAsync(wsRemoteEndpoint);
        this.remoteEndpointBasic = new WsRemoteEndpointBasic(wsRemoteEndpoint);
        this.webSocketContainer = wsWebSocketContainer;
        applicationClassLoader = Thread.currentThread().getContextClassLoader();
        wsRemoteEndpoint.setSendTimeout(wsWebSocketContainer.getDefaultAsyncSendTimeout());
        this.maxBinaryMessageBufferSize = webSocketContainer.getDefaultMaxBinaryMessageBufferSize();
        this.maxTextMessageBufferSize = webSocketContainer.getDefaultMaxTextMessageBufferSize();
        this.maxIdleTimeout = webSocketContainer.getDefaultMaxSessionIdleTimeout();
        this.requestUri = null;
        this.requestParameterMap = Collections.emptyMap();
        this.queryString = null;
        this.userPrincipal = null;
        this.httpSessionId = null;
        this.negotiatedExtensions = negotiatedExtensions;
        if (subProtocol == null) {
            this.subProtocol = "";
        } else {
            this.subProtocol = subProtocol;
        }
        this.pathParameters = pathParameters;
        this.secure = secure;
        this.wsRemoteEndpoint.setEncoders(clientEndpointConfig);
        this.endpointConfig = clientEndpointConfig;

        this.userProperties.putAll(endpointConfig.getUserProperties());
        this.id = Long.toHexString(ids.getAndIncrement());

        try {
            this.localEndpoint = clientEndpointHolder.getInstance(getInstanceManager());
        } catch (RuntimeException e) {
            destroyEncodersOnFailure();
            throw e;
        }

        if (log.isTraceEnabled()) {
            log.trace(sm.getString("wsSession.created", id));
        }
    }


    /**
     * Creates a new WebSocket session for communication between the provided server and remote end points. The result
     * of {@link Thread#getContextClassLoader()} at the time this constructor is called will be used when calling
     * {@link Endpoint#onClose(Session, CloseReason)}.
     *
     * @param wsRemoteEndpoint     The other / remote end point
     * @param wsWebSocketContainer The container that created this session
     * @param requestUri           The URI used to connect to this end point or <code>null</code> if this is a client
     *                                 session
     * @param requestParameterMap  The parameters associated with the request that initiated this session or
     *                                 <code>null</code> if this is a client session
     * @param queryString          The query string associated with the request that initiated this session or
     *                                 <code>null</code> if this is a client session
     * @param userPrincipal        The principal associated with the request that initiated this session or
     *                                 <code>null</code> if this is a client session
     * @param httpSessionId        The HTTP session ID associated with the request that initiated this session or
     *                                 <code>null</code> if this is a client session
     * @param negotiatedExtensions The agreed extensions to use for this session
     * @param subProtocol          The agreed sub-protocol to use for this session
     * @param pathParameters       The path parameters associated with the request that initiated this session or
     *                                 <code>null</code> if this is a client session
     * @param secure               Was this session initiated over a secure connection?
     * @param serverEndpointConfig The configuration information for the server end point
     *
     * @throws DeploymentException if an invalid encoder is specified
     */
    public WsSession(WsRemoteEndpointImplBase wsRemoteEndpoint, WsWebSocketContainer wsWebSocketContainer,
            URI requestUri, Map<String,List<String>> requestParameterMap, String queryString, Principal userPrincipal,
            String httpSessionId, List<Extension> negotiatedExtensions, String subProtocol,
            Map<String,String> pathParameters, boolean secure, ServerEndpointConfig serverEndpointConfig)
            throws DeploymentException {

        this.wsRemoteEndpoint = wsRemoteEndpoint;
        this.wsRemoteEndpoint.setSession(this);
        this.remoteEndpointAsync = new WsRemoteEndpointAsync(wsRemoteEndpoint);
        this.remoteEndpointBasic = new WsRemoteEndpointBasic(wsRemoteEndpoint);
        this.webSocketContainer = wsWebSocketContainer;
        applicationClassLoader = Thread.currentThread().getContextClassLoader();
        wsRemoteEndpoint.setSendTimeout(wsWebSocketContainer.getDefaultAsyncSendTimeout());
        this.maxBinaryMessageBufferSize = webSocketContainer.getDefaultMaxBinaryMessageBufferSize();
        this.maxTextMessageBufferSize = webSocketContainer.getDefaultMaxTextMessageBufferSize();
        this.maxIdleTimeout = webSocketContainer.getDefaultMaxSessionIdleTimeout();
        this.requestUri = requestUri;
        if (requestParameterMap == null) {
            this.requestParameterMap = Collections.emptyMap();
        } else {
            this.requestParameterMap = requestParameterMap;
        }
        this.queryString = queryString;
        this.userPrincipal = userPrincipal;
        this.httpSessionId = httpSessionId;
        this.negotiatedExtensions = negotiatedExtensions;
        if (subProtocol == null) {
            this.subProtocol = "";
        } else {
            this.subProtocol = subProtocol;
        }
        this.pathParameters = pathParameters;
        this.secure = secure;
        this.wsRemoteEndpoint.setEncoders(serverEndpointConfig);
        this.endpointConfig = serverEndpointConfig;

        this.userProperties.putAll(endpointConfig.getUserProperties());
        this.id = Long.toHexString(ids.getAndIncrement());

        InstanceManager instanceManager = getInstanceManager();
        Configurator configurator = serverEndpointConfig.getConfigurator();
        Class<?> clazz = serverEndpointConfig.getEndpointClass();

        Object endpointInstance;
        try {
            if (instanceManager == null || !isDefaultConfigurator(configurator)) {
                endpointInstance = configurator.getEndpointInstance(clazz);
                if (instanceManager != null) {
                    try {
                        instanceManager.newInstance(endpointInstance);
                    } catch (ReflectiveOperationException | NamingException e) {
                        throw new DeploymentException(sm.getString("wsSession.instanceNew"), e);
                    }
                }
            } else {
                endpointInstance = instanceManager.newInstance(clazz);
            }
        } catch (ReflectiveOperationException | NamingException e) {
            destroyEncodersOnFailure();
            throw new DeploymentException(sm.getString("wsSession.instanceCreateFailed"), e);
        } catch (RuntimeException e) {
            destroyEncodersOnFailure();
            throw e;
        }

        if (endpointInstance instanceof Endpoint) {
            this.localEndpoint = (Endpoint) endpointInstance;
        } else {
            this.localEndpoint = new PojoEndpointServer(pathParameters, endpointInstance);
        }

        if (log.isTraceEnabled()) {
            log.trace(sm.getString("wsSession.created", id));
        }
    }


    private boolean isDefaultConfigurator(Configurator configurator) {
        if (configurator.getClass().equals(DefaultServerEndpointConfigurator.class)) {
            return true;
        }
        return SEC_CONFIGURATOR_USES_IMPL_DEFAULT && configurator.getClass().equals(Configurator.class);
    }


    /*
     * Releases the encoders the remote endpoint created for this session when the session could not be created. Since
     * the session does not exist, close() is never called for the remote endpoint and nothing else releases those
     * encoders - including any clean-up the instance manager performs when it destroys an instance it registered.
     * Failures during the clean-up are logged rather than propagated since they must not replace the exception that
     * caused the session creation to fail.
     */
    private void destroyEncodersOnFailure() {
        try {
            wsRemoteEndpoint.destroyEncoders();
        } catch (Throwable t) {
            ExceptionUtils.handleThrowable(t);
            log.warn(sm.getString("wsSession.destroyEncodersFailed"), t);
        }
    }


    /**
     * Creates a new WebSocket session for communication between the two provided end points. The result of
     * {@link Thread#getContextClassLoader()} at the time this constructor is called will be used when calling
     * {@link Endpoint#onClose(Session, CloseReason)}.
     *
     * @param localEndpoint        The end point managed by this code
     * @param wsRemoteEndpoint     The other / remote endpoint
     * @param wsWebSocketContainer The container that created this session
     * @param requestUri           The URI used to connect to this endpoint or <code>null</code> is this is a client
     *                                 session
     * @param requestParameterMap  The parameters associated with the request that initiated this session or
     *                                 <code>null</code> if this is a client session
     * @param queryString          The query string associated with the request that initiated this session or
     *                                 <code>null</code> if this is a client session
     * @param userPrincipal        The principal associated with the request that initiated this session or
     *                                 <code>null</code> if this is a client session
     * @param httpSessionId        The HTTP session ID associated with the request that initiated this session or
     *                                 <code>null</code> if this is a client session
     * @param negotiatedExtensions The agreed extensions to use for this session
     * @param subProtocol          The agreed subprotocol to use for this session
     * @param pathParameters       The path parameters associated with the request that initiated this session or
     *                                 <code>null</code> if this is a client session
     * @param secure               Was this session initiated over a secure connection?
     * @param endpointConfig       The configuration information for the endpoint
     *
     * @throws DeploymentException if an invalid encode is specified
     *
     * @deprecated Unused. This will be removed in Tomcat 10.1
     */
    @Deprecated
    public WsSession(Endpoint localEndpoint, WsRemoteEndpointImplBase wsRemoteEndpoint,
            WsWebSocketContainer wsWebSocketContainer, URI requestUri, Map<String,List<String>> requestParameterMap,
            String queryString, Principal userPrincipal, String httpSessionId, List<Extension> negotiatedExtensions,
            String subProtocol, Map<String,String> pathParameters, boolean secure, EndpointConfig endpointConfig)
            throws DeploymentException {
        this.localEndpoint = localEndpoint;
        this.wsRemoteEndpoint = wsRemoteEndpoint;
        this.wsRemoteEndpoint.setSession(this);
        this.remoteEndpointAsync = new WsRemoteEndpointAsync(wsRemoteEndpoint);
        this.remoteEndpointBasic = new WsRemoteEndpointBasic(wsRemoteEndpoint);
        this.webSocketContainer = wsWebSocketContainer;
        applicationClassLoader = Thread.currentThread().getContextClassLoader();
        wsRemoteEndpoint.setSendTimeout(wsWebSocketContainer.getDefaultAsyncSendTimeout());
        this.maxBinaryMessageBufferSize = webSocketContainer.getDefaultMaxBinaryMessageBufferSize();
        this.maxTextMessageBufferSize = webSocketContainer.getDefaultMaxTextMessageBufferSize();
        this.maxIdleTimeout = webSocketContainer.getDefaultMaxSessionIdleTimeout();
        this.requestUri = requestUri;
        if (requestParameterMap == null) {
            this.requestParameterMap = Collections.emptyMap();
        } else {
            this.requestParameterMap = requestParameterMap;
        }
        this.queryString = queryString;
        this.userPrincipal = userPrincipal;
        this.httpSessionId = httpSessionId;
        this.negotiatedExtensions = negotiatedExtensions;
        if (subProtocol == null) {
            this.subProtocol = "";
        } else {
            this.subProtocol = subProtocol;
        }
        this.pathParameters = pathParameters;
        this.secure = secure;
        this.wsRemoteEndpoint.setEncoders(endpointConfig);
        this.endpointConfig = endpointConfig;

        this.userProperties.putAll(endpointConfig.getUserProperties());
        this.id = Long.toHexString(ids.getAndIncrement());

        InstanceManager instanceManager = getInstanceManager();
        if (instanceManager != null) {
            try {
                instanceManager.newInstance(localEndpoint);
            } catch (Exception e) {
                throw new DeploymentException(sm.getString("wsSession.instanceNew"), e);
            }
        }

        if (log.isDebugEnabled()) {
            log.debug(sm.getString("wsSession.created", id));
        }
    }


    /**
     * Returns the instance manager for this session.
     *
     * @return the instance manager
     */
    public InstanceManager getInstanceManager() {
        return webSocketContainer.getInstanceManager(applicationClassLoader);
    }


    @Override
    public WebSocketContainer getContainer() {
        checkState();
        return webSocketContainer;
    }


    @Override
    public void addMessageHandler(MessageHandler listener) {
        Class<?> target = Util.getMessageType(listener);
        doAddMessageHandler(target, listener);
    }


    @Override
    public <T> void addMessageHandler(Class<T> clazz, Partial<T> handler) throws IllegalStateException {
        doAddMessageHandler(clazz, handler);
    }


    @Override
    public <T> void addMessageHandler(Class<T> clazz, Whole<T> handler) throws IllegalStateException {
        doAddMessageHandler(clazz, handler);
    }


    @SuppressWarnings("unchecked")
    private void doAddMessageHandler(Class<?> target, MessageHandler listener) {
        checkState();

        // Message handlers that require decoders may map to text messages,
        // binary messages, both or neither.

        // The frame processing code expects binary message handlers to
        // accept ByteBuffer

        // Use the POJO message handler wrappers as they are designed to wrap
        // arbitrary objects with MessageHandlers and can wrap MessageHandlers
        // just as easily.

        Set<MessageHandlerResult> mhResults = Util.getMessageHandlers(target, listener, endpointConfig, this);

        for (MessageHandlerResult mhResult : mhResults) {
            switch (mhResult.getType()) {
                case TEXT: {
                    if (textMessageHandler != null) {
                        throw new IllegalStateException(sm.getString("wsSession.duplicateHandlerText"));
                    }
                    textMessageHandler = mhResult.getHandler();
                    break;
                }
                case BINARY: {
                    if (binaryMessageHandler != null) {
                        throw new IllegalStateException(sm.getString("wsSession.duplicateHandlerBinary"));
                    }
                    binaryMessageHandler = mhResult.getHandler();
                    break;
                }
                case PONG: {
                    if (pongMessageHandler != null) {
                        throw new IllegalStateException(sm.getString("wsSession.duplicateHandlerPong"));
                    }
                    MessageHandler handler = mhResult.getHandler();
                    if (handler instanceof MessageHandler.Whole<?>) {
                        pongMessageHandler = (MessageHandler.Whole<PongMessage>) handler;
                    } else {
                        throw new IllegalStateException(sm.getString("wsSession.invalidHandlerTypePong"));
                    }

                    break;
                }
                default: {
                    throw new IllegalArgumentException(
                            sm.getString("wsSession.unknownHandlerType", listener, mhResult.getType()));
                }
            }
        }
    }


    @Override
    public Set<MessageHandler> getMessageHandlers() {
        checkState();
        Set<MessageHandler> result = new HashSet<>();
        if (binaryMessageHandler != null) {
            result.add(binaryMessageHandler);
        }
        if (textMessageHandler != null) {
            result.add(textMessageHandler);
        }
        if (pongMessageHandler != null) {
            result.add(pongMessageHandler);
        }
        return result;
    }


    @Override
    public void removeMessageHandler(MessageHandler listener) {
        checkState();
        if (listener == null) {
            return;
        }

        MessageHandler wrapped = null;

        if (listener instanceof WrappedMessageHandler) {
            wrapped = ((WrappedMessageHandler) listener).getWrappedHandler();
        }

        if (wrapped == null) {
            wrapped = listener;
        }

        boolean removed = false;
        if (wrapped.equals(textMessageHandler) || listener.equals(textMessageHandler)) {
            textMessageHandler = null;
            removed = true;
        }

        if (wrapped.equals(binaryMessageHandler) || listener.equals(binaryMessageHandler)) {
            binaryMessageHandler = null;
            removed = true;
        }

        if (wrapped.equals(pongMessageHandler) || listener.equals(pongMessageHandler)) {
            pongMessageHandler = null;
            removed = true;
        }

        if (!removed) {
            // ISE for now. Could swallow this silently / log this if the ISE
            // becomes a problem
            throw new IllegalStateException(sm.getString("wsSession.removeHandlerFailed", listener));
        }
    }


    @Override
    public String getProtocolVersion() {
        checkState();
        return Constants.WS_VERSION_HEADER_VALUE;
    }


    @Override
    public String getNegotiatedSubprotocol() {
        checkState();
        return subProtocol;
    }


    @Override
    public List<Extension> getNegotiatedExtensions() {
        checkState();
        return negotiatedExtensions;
    }


    @Override
    public boolean isSecure() {
        checkState();
        return secure;
    }


    @Override
    public boolean isOpen() {
        return state.get() == State.OPEN || state.get() == State.OUTPUT_CLOSING || state.get() == State.CLOSING;
    }


    /**
     * Checks if the session close process has started.
     *
     * @return true if the session is closing or closed
     */
    boolean isClosing() {
        return state.get() != State.OPEN;
    }


    /**
     * Checks if the session is closed.
     *
     * @return true if the session is closed
     */
    public boolean isClosed() {
        return state.get() == State.CLOSED;
    }


    @Override
    public long getMaxIdleTimeout() {
        checkState();
        return maxIdleTimeout;
    }


    @Override
    public void setMaxIdleTimeout(long timeout) {
        checkState();
        this.maxIdleTimeout = timeout;
    }


    @Override
    public void setMaxBinaryMessageBufferSize(int max) {
        checkState();
        if (max < 1) {
            throw new IllegalArgumentException(sm.getString("wsSession.illegalBufferSize", Integer.valueOf(max)));
        }
        this.maxBinaryMessageBufferSize = max;
    }


    @Override
    public int getMaxBinaryMessageBufferSize() {
        checkState();
        return maxBinaryMessageBufferSize;
    }


    @Override
    public void setMaxTextMessageBufferSize(int max) {
        checkState();
        if (max < 1) {
            throw new IllegalArgumentException(sm.getString("wsSession.illegalBufferSize", Integer.valueOf(max)));
        }
        this.maxTextMessageBufferSize = max;
    }


    @Override
    public int getMaxTextMessageBufferSize() {
        checkState();
        return maxTextMessageBufferSize;
    }


    @Override
    public Set<Session> getOpenSessions() {
        checkState();
        return webSocketContainer.getOpenSessions(getSessionMapKey());
    }


    @Override
    public RemoteEndpoint.Async getAsyncRemote() {
        checkState();
        return remoteEndpointAsync;
    }


    @Override
    public RemoteEndpoint.Basic getBasicRemote() {
        checkState();
        return remoteEndpointBasic;
    }


    @Override
    public void close() throws IOException {
        close(new CloseReason(CloseCodes.NORMAL_CLOSURE, ""));
    }


    @Override
    public void close(CloseReason closeReason) throws IOException {
        doClose(closeReason, closeReason);
    }


    /**
     * RFC 6455, sections 5.5.1 and 7.4.2. Need internal close method as spec requires that the local endpoint
     * receives a 1006 on timeout.
     *
     * @param closeReasonMessage The close reason to pass to the remote endpoint
     * @param closeReasonLocal   The close reason to pass to the local endpoint
     */
    public void doClose(CloseReason closeReasonMessage, CloseReason closeReasonLocal) {
        doClose(closeReasonMessage, closeReasonLocal, false);
    }


    /**
     * RFC 6455, sections 5.5.1 and 7.4.2. Need internal close method as spec requires that the local endpoint
     * receives a 1006 on timeout.
     *
     * @param closeReasonMessage The close reason to pass to the remote endpoint
     * @param closeReasonLocal   The close reason to pass to the local endpoint
     * @param closeSocket        Should the socket be closed immediately rather than waiting for the server to respond
     */
    public void doClose(CloseReason closeReasonMessage, CloseReason closeReasonLocal, boolean closeSocket) {

        if (!state.compareAndSet(State.OPEN, State.OUTPUT_CLOSING)) {
            // Close process has already been started. Don't start it again.
            return;
        }

        if (log.isTraceEnabled()) {
            log.trace(sm.getString("wsSession.doClose", id));
        }

        try {
            sendCloseMessageIfPossible(closeReasonMessage);
        } finally {
            /*
             * The end point's error handling may throw an exception. The close still has to be completed.
             *
             * If a write to the connection has failed, before or during the above, an incomplete frame may have been
             * written. No close message has been sent, so there is no closing handshake to wait for.
             */
            completeClose(closeReasonLocal, closeSocket || wsRemoteEndpoint.getWriteFailure() != null);
        }
    }


    /*
     * The end point's close and error handling may throw an exception. The state still has to be updated, the
     * connection closed if required and the uncompleted messages failed.
     */
    private void completeClose(CloseReason closeReasonLocal, boolean closeSocket) {
        try {
            fireEndpointOnClose(closeReasonLocal);
        } finally {
            try {
                completeCloseState(closeSocket);
            } finally {
                failUncompletedMessages();
            }
        }
    }


    private void completeCloseState(boolean closeSocket) {
        if (!state.compareAndSet(State.OUTPUT_CLOSING, State.OUTPUT_CLOSED) || closeSocket) {
            /*
             * A close message was received in another thread, this is handling an error condition or no close message
             * could be sent. In all cases, no further close message is expected to be received. Mark the session as
             * fully closed...
             */
            state.set(State.CLOSED);
            // ... and close the network connection.
            closeConnection();
        } else {
            /*
             * Set close timeout. If the client fails to send a close message response within the timeout, the session
             * and the connection will be closed when the timeout expires.
             */
            sessionCloseTimeoutExpiry =
                    Long.valueOf(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(getSessionCloseTimeout()));
        }
    }


    private void failUncompletedMessages() {
        IOException ioe = new IOException(sm.getString("wsSession.messageFailed"));
        SendResult sr = new SendResult(ioe);
        for (FutureToSendHandler f2sh : futures.keySet()) {
            f2sh.onResult(sr);
        }
    }


    /**
     * Closes the session without waiting for the remote endpoint to complete the closing handshake. This is used when
     * the connection could not be established, for example because the end point's onOpen method threw an exception.
     * Unlike other sessions that are waiting for the closing handshake to complete, such a session is not left for the
     * container's session close timeout processing. A session that was not yet registered with the container, for
     * example because the frame used to process the WebSocket protocol could not be created, would never be seen by
     * that processing. The close process has to be completed here, otherwise the resources associated with the session
     * are never released - notably the end point instance and the encoders held by the instance manager.
     * <p>
     * If the close process has already been started, for example because the end point closed the session from its
     * onOpen method, the close reason provided here is ignored and the close process that was started is completed.
     *
     * @param closeReason The close reason to use if the close process has not yet been started
     */
    public void closeImmediately(CloseReason closeReason) {
        try {
            // Start the close process if it has not already been started. Note: the socket is closed rather than
            // waiting for the remote endpoint to respond to the close message that is sent.
            doClose(closeReason, closeReason, true);
        } catch (RuntimeException e) {
            /*
             * The close message could not be sent. This happens if the connection was never fully established, for
             * example if the frame used to process the WebSocket protocol could not be created. Complete the close
             * here without sending the close message. The resources associated with the session still need to be
             * released - notably the end point instance and the encoders held by the instance manager.
             */
            if (log.isWarnEnabled()) {
                log.warn(sm.getString("wsSession.sendCloseFail", id), e);
            }
            if (state.compareAndSet(State.OPEN, State.CLOSED) ||
                    state.compareAndSet(State.OUTPUT_CLOSING, State.CLOSED)) {
                fireEndpointOnClose(closeReason);
                closeConnection();
            }
        }

        // If the close process was started elsewhere, the call above is ignored since the close process only runs once.
        // Complete that process here. Note: the CLOSING state is not handled below since that state is only reached
        // once a close message has been received from the remote endpoint which, for a session that was never fully
        // established, can not have happened.
        if (state.compareAndSet(State.OUTPUT_CLOSING, State.CLOSED) ||
                state.compareAndSet(State.OUTPUT_CLOSED, State.CLOSED)) {
            if (log.isTraceEnabled()) {
                log.trace(sm.getString("wsSession.closeImmediately", id));
            }
            closeConnection();
        }
    }


    /**
     * Called when nothing more is going to be received from the remote endpoint because the network connection has
     * been closed by something other than this session, for example because the connector has been stopped, or
     * because reading from the connection has failed. If the session has sent a close message and is waiting for the
     * remote endpoint to respond, that response is never going to arrive. The close is completed rather than left for
     * the container's session close timeout processing, which would keep the session, and the resources associated
     * with it, until that timeout expired. If the close process has not been started, the session is closed without a
     * close message being sent since there is no longer a connection to send it on.
     */
    public void onConnectionClosed() {
        if (state.compareAndSet(State.OUTPUT_CLOSING, State.CLOSING)) {
            /*
             * The local close is still being processed in another thread, which may be calling the end point's close
             * handling. The session has to remain usable until that returns. Update the state so the local close
             * process will also close the network connection once it has finished, as it does when a close message is
             * received from the remote endpoint at this point.
             */
        } else if (state.compareAndSet(State.OUTPUT_CLOSED, State.CLOSED)) {
            if (log.isTraceEnabled()) {
                log.trace(sm.getString("wsSession.closeImmediately", id));
            }
            closeConnection();
        } else if (state.compareAndSet(State.OPEN, State.OUTPUT_CLOSING)) {
            /*
             * Nothing else is going to close this session. A session that is reading from the connection is closed
             * when the read fails but an idle session is not reading. Without this, the session remains open and
             * registered with the container, along with the container's background process, although it no longer
             * has a connection. This is the close process started by doClose() without the close message. No close
             * message was received either, which is an abnormal closure for the local endpoint (RFC 6455, section
             * 7.1.5).
             */
            if (log.isTraceEnabled()) {
                log.trace(sm.getString("wsSession.closeImmediately", id));
            }
            completeClose(new CloseReason(CloseCodes.CLOSED_ABNORMALLY, sm.getString("wsSession.connectionClosed")),
                    true);
        }
        // CLOSING and CLOSED are NO-OPs
    }


    /**
     * Called when a close message is received. Should only ever happen once. Also called after a protocol error when
     * the ProtocolHandler needs to force the closing of the connection.
     *
     * @param closeReason The reason contained within the received close message.
     */
    public void onClose(CloseReason closeReason) {
        if (log.isTraceEnabled()) {
            log.trace(sm.getString("wsSession.onClose.entry", closeReason, getId(), state));
        }
        if (state.compareAndSet(State.OPEN, State.CLOSING)) {
            // Standard close.

            // Send the close message response to the remote endpoint, unless a failed write means that nothing more
            // can be written to the connection.
            // The end point's close and error handling may throw an exception. The close still has to be completed.
            try {
                sendCloseMessageIfPossible(closeReason);
            } finally {
                try {
                    fireEndpointOnClose(closeReason);
                } finally {
                    // Mark the session as fully closed.
                    state.set(State.CLOSED);

                    // Close the network connection.
                    closeConnection();
                }
            }
        } else if (state.compareAndSet(State.OUTPUT_CLOSING, State.CLOSING)) {
            /*
             * The local endpoint sent a close message at the same time as the remote endpoint. The local close is still
             * being processed. Update the state so the local close process will also close the network connection once
             * it has finished sending a close message.
             */
        } else if (state.compareAndSet(State.OUTPUT_CLOSED, State.CLOSED)) {
            /*
             * The local endpoint sent the first close message. The remote endpoint has now responded with its own close
             * message so mark the session as fully closed and close the network connection.
             */
            closeConnection();
        }
        // CLOSING and CLOSED are NO-OPs
    }


    private void closeConnection() {
        /*
         * There are several routes to this method and more than one may be taken while a session is closed, for example
         * when the close message can't be sent. The connection is only closed once.
         */
        if (!connectionClosed.compareAndSet(false, true)) {
            return;
        }
        try {
            /*
             * Close the network connection.
             */
            wsRemoteEndpoint.close();
        } finally {
            /*
             * Don't unregister the session until the connection is fully closed since webSocketContainer is responsible
             * for tracking the session close timeout.
             */
            webSocketContainer.unregisterSession(getSessionMapKey(), this);
        }
    }


    /**
     * Returns the session close timeout in milliseconds.
     *
     * @return the session close timeout
     */
    protected long getSessionCloseTimeout() {
        long result = 0;
        Object obj = userProperties.get(Constants.SESSION_CLOSE_TIMEOUT_PROPERTY);
        if (obj instanceof Long) {
            result = ((Long) obj).longValue();
        }
        if (result <= 0) {
            result = Constants.DEFAULT_SESSION_CLOSE_TIMEOUT;
        }
        return result;
    }


    /*
     * Returns the session close timeout in milliseconds
     */
    private long getAbnormalSessionCloseSendTimeout() {
        long result = 0;
        Object obj = userProperties.get(Constants.ABNORMAL_SESSION_CLOSE_SEND_TIMEOUT_PROPERTY);
        if (obj instanceof Long) {
            result = ((Long) obj).longValue();
        }
        if (result <= 0) {
            result = Constants.DEFAULT_ABNORMAL_SESSION_CLOSE_SEND_TIMEOUT;
        }
        return result;
    }


    /**
     * Checks if the session close timeout has expired and closes the connection if so.
     */
    protected void checkCloseTimeout() {
        // Skip the check if no session close timeout has been set.
        if (sessionCloseTimeoutExpiry != null) {
            // Check if the timeout has expired.
            if (System.nanoTime() - sessionCloseTimeoutExpiry.longValue() > 0) {
                // Check if the session has been closed in another thread while the timeout was being processed.
                if (state.compareAndSet(State.OUTPUT_CLOSED, State.CLOSED)) {
                    closeConnection();
                }
            }
        }
    }


    private void fireEndpointOnClose(CloseReason closeReason) {
        synchronized (openLock) {
            if (openThread != null && openThread != Thread.currentThread()) {
                // onOpen is running in another thread. onClose is called once it has ended.
                deferredOnClose = closeReason;
                return;
            }
        }
        doFireEndpointOnClose(closeReason);
    }


    private void doFireEndpointOnClose(CloseReason closeReason) {

        // Fire the onClose event
        Throwable throwable = null;
        InstanceManager instanceManager = getInstanceManager();
        Thread t = Thread.currentThread();
        ClassLoader cl = t.getContextClassLoader();
        t.setContextClassLoader(applicationClassLoader);
        try {
            localEndpoint.onClose(this, closeReason);
        } catch (Throwable t1) {
            ExceptionUtils.handleThrowable(t1);
            throwable = t1;
        } finally {
            if (instanceManager != null) {
                try {
                    instanceManager.destroyInstance(getManagedEndpointInstance());
                } catch (Throwable t2) {
                    ExceptionUtils.handleThrowable(t2);
                    if (throwable == null) {
                        throwable = t2;
                    }
                }
            }
            t.setContextClassLoader(cl);
        }

        if (throwable != null) {
            fireEndpointOnError(throwable);
        }
    }


    /*
     * The instance the instance manager registered is the one it created or, for an endpoint instance the application
     * provides itself (via a configurator on the server or when connecting a client), the one passed to
     * InstanceManager.newInstance(Object). Annotated POJO endpoints are wrapped by a PojoEndpointBase implementation
     * before use, so the wrapper is not an instance the instance manager knows about and passing it to
     * destroyInstance(Object) would by-pass the clean-up the instance manager performs when it destroys an instance it
     * registered. Return the registered instance, which is the wrapper for a standard Endpoint and the POJO for a POJO
     * endpoint.
     */
    private Object getManagedEndpointInstance() {
        if (localEndpoint instanceof PojoEndpointBase) {
            Object pojo = ((PojoEndpointBase) localEndpoint).getPojo();
            if (pojo != null) {
                return pojo;
            }
        }
        return localEndpoint;
    }


    private void fireEndpointOnError(Throwable throwable) {

        // Fire the onError event
        Thread t = Thread.currentThread();
        ClassLoader cl = t.getContextClassLoader();
        t.setContextClassLoader(applicationClassLoader);
        try {
            localEndpoint.onError(this, throwable);
        } finally {
            t.setContextClassLoader(cl);
        }
    }


    /*
     * Flushes any batched messages and sends the close message unless a write to the connection has already failed. In
     * that case nothing is written. The failure is passed to the end point's error handling under the same conditions
     * as a failure to send the close message is.
     */
    private void sendCloseMessageIfPossible(CloseReason closeReason) {
        Throwable writeFailure = wsRemoteEndpoint.getWriteFailure();
        if (writeFailure == null) {
            flushAndSendCloseMessage(closeReason);
        } else if (closeReason.getCloseCode().getCode() != CloseCodes.CLOSED_ABNORMALLY.getCode()) {
            fireEndpointOnError(writeFailure);
        }
    }


    private void flushAndSendCloseMessage(CloseReason closeReason) {
        // Flush any batched messages not yet sent.
        try {
            wsRemoteEndpoint.setBatchingAllowed(false);
        } catch (Throwable t) {
            ExceptionUtils.handleThrowable(t);
            log.warn(sm.getString("wsSession.flushFailOnClose"), t);
            fireEndpointOnError(t);
        }

        if (wsRemoteEndpoint.getWriteFailure() != null) {
            // The flush failed part way through a write. The failure has been reported above and a close message can't
            // be sent after what may be an incomplete frame.
            return;
        }

        // Send the close message to the remote endpoint.
        sendCloseMessage(closeReason);
    }


    private void sendCloseMessage(CloseReason closeReason) {
        // 125 is maximum size for the payload of a control message
        ByteBuffer msg = ByteBuffer.allocate(125);
        /*
         * The handling of the close depends on the numeric value of the close code rather than the instance as an
         * application may use its own CloseCode implementation.
         */
        int code = closeReason.getCloseCode().getCode();
        // NO_STATUS_CODE must not be put on the wire, send an empty close frame body instead
        if (code != CloseCodes.NO_STATUS_CODE.getCode()) {
            // CLOSED_ABNORMALLY and TLS_HANDSHAKE_FAILURE should not be put on the wire
            if (code == CloseCodes.CLOSED_ABNORMALLY.getCode() || code == CloseCodes.TLS_HANDSHAKE_FAILURE.getCode()) {
                // PROTOCOL_ERROR is probably better than GOING_AWAY here
                msg.putShort((short) CloseCodes.PROTOCOL_ERROR.getCode());
            } else {
                msg.putShort((short) code);
            }

            String reason = closeReason.getReasonPhrase();
            if (reason != null && !reason.isEmpty()) {
                appendCloseReasonWithTruncation(msg, reason);
            }
        }
        msg.flip();
        try {
            if (code == CloseCodes.NORMAL_CLOSURE.getCode() || code == CloseCodes.NO_STATUS_CODE.getCode()) {
                wsRemoteEndpoint.sendMessageBlock(Constants.OPCODE_CLOSE, msg, true);
            } else {
                wsRemoteEndpoint.sendMessageBlock(Constants.OPCODE_CLOSE, msg, true,
                        getAbnormalSessionCloseSendTimeout());
            }
        } catch (IOException | IllegalStateException e) {
            // Failed to send close message. Close the socket and let the caller
            // deal with the Exception
            if (log.isDebugEnabled()) {
                log.debug(sm.getString("wsSession.sendCloseFail", id), e);
            }
            closeConnection();
            // Failure to send a close message is not unexpected in the case of
            // an abnormal closure (usually triggered by a failure to read/write
            // from/to the client). In this case do not trigger the endpoint's
            // error handling
            if (code != CloseCodes.CLOSED_ABNORMALLY.getCode()) {
                localEndpoint.onError(this, e);
            }
        }
    }


    private Object getSessionMapKey() {
        if (endpointConfig instanceof ServerEndpointConfig) {
            // Server
            return ((ServerEndpointConfig) endpointConfig).getPath();
        } else {
            // Client
            return localEndpoint;
        }
    }

    /**
     * Use protected so unit tests can access this method directly.
     *
     * @param msg    The message
     * @param reason The reason
     */
    protected static void appendCloseReasonWithTruncation(ByteBuffer msg, String reason) {
        // Once the close code has been added there are a maximum of 123 bytes
        // left for the reason phrase. If it is truncated then care needs to be
        // taken to ensure the bytes are not truncated in the middle of a
        // multibyte UTF-8 character.
        byte[] reasonBytes = reason.getBytes(StandardCharsets.UTF_8);

        if (reasonBytes.length <= 123) {
            // No need to truncate
            msg.put(reasonBytes);
        } else {
            // Need to truncate
            int remaining = 123 - ELLIPSIS_BYTES_LEN;
            int pos = 0;
            // Work in code points so that surrogate pairs are not split
            int codePoint = reason.codePointAt(pos);
            byte[] bytesNext = new String(Character.toChars(codePoint)).getBytes(StandardCharsets.UTF_8);
            while (remaining >= bytesNext.length) {
                msg.put(bytesNext);
                remaining -= bytesNext.length;
                pos += Character.charCount(codePoint);
                codePoint = reason.codePointAt(pos);
                bytesNext = new String(Character.toChars(codePoint)).getBytes(StandardCharsets.UTF_8);
            }
            msg.put(ELLIPSIS_BYTES);
        }
    }


    /**
     * Make the session aware of a {@link FutureToSendHandler} that will need to be forcibly closed if the session
     * closes before the {@link FutureToSendHandler} completes.
     *
     * @param f2sh The handler
     */
    void registerFuture(FutureToSendHandler f2sh) {
        // Ideally, this code should sync on stateLock so that the correct
        // action is taken based on the current state of the connection.
        // However, a sync on stateLock can't be used here as it will create the
        // possibility of a deadlock. See BZ 61183.
        // Therefore, a slightly less efficient approach is used.

        // Always register the future.
        futures.put(f2sh, f2sh);

        if (isOpen()) {
            // The session is open. The future has been registered with the open
            // session. Normal processing continues.
            return;
        }

        // The session is closing / closed. The future may or may not have been registered
        // in time for it to be processed during session closure.

        if (f2sh.isDone()) {
            // The future has completed. It is not known if the future was
            // completed normally by the I/O layer or in error by doClose(). It
            // doesn't matter which. There is nothing more to do here.
            return;
        }

        // The session is closing / closed. The Future had not completed when last checked.
        // There is a small timing window that means the Future may have been
        // completed since the last check. There is also the possibility that
        // the Future was not registered in time to be cleaned up during session
        // close.
        // Attempt to complete the Future with an error result as this ensures
        // that the Future completes and any client code waiting on it does not
        // hang. It is slightly inefficient since the Future may have been
        // completed in another thread or another thread may be about to
        // complete the Future but knowing if this is the case requires the sync
        // on stateLock (see above).
        // Note: If multiple attempts are made to complete the Future, the
        // second and subsequent attempts are ignored.

        IOException ioe = new IOException(sm.getString("wsSession.messageFailed"));
        SendResult sr = new SendResult(ioe);
        f2sh.onResult(sr);
    }


    /**
     * Remove a {@link FutureToSendHandler} from the set of tracked instances.
     *
     * @param f2sh The handler
     */
    void unregisterFuture(FutureToSendHandler f2sh) {
        futures.remove(f2sh);
    }


    @Override
    public URI getRequestURI() {
        checkState();
        return requestUri;
    }


    @Override
    public Map<String,List<String>> getRequestParameterMap() {
        checkState();
        return requestParameterMap;
    }


    @Override
    public String getQueryString() {
        checkState();
        return queryString;
    }


    @Override
    public Principal getUserPrincipal() {
        checkState();
        return getUserPrincipalInternal();
    }


    /**
     * Returns the user principal for this session.
     *
     * @return the user principal
     */
    public Principal getUserPrincipalInternal() {
        return userPrincipal;
    }


    @Override
    public Map<String,String> getPathParameters() {
        checkState();
        return pathParameters;
    }


    @Override
    public String getId() {
        return id;
    }


    @Override
    public Map<String,Object> getUserProperties() {
        checkState();
        return userProperties;
    }


    /**
     * Returns the local endpoint for this session.
     *
     * @return the local endpoint
     */
    public Endpoint getLocal() {
        return localEndpoint;
    }


    /**
     * Returns the HTTP session ID associated with this WebSocket session at the time the WebSocket session was created.
     *
     * @return the HTTP session ID, or null if not associated
     *
     * @deprecated Unused. Will be removed from Tomcat 12 onwards
     */
    @Deprecated
    public String getHttpSessionId() {
        return httpSessionId;
    }


    /**
     * Returns the text message handler for this session.
     *
     * @return the text message handler
     */
    protected MessageHandler getTextMessageHandler() {
        return textMessageHandler;
    }


    /**
     * Returns the binary message handler for this session.
     *
     * @return the binary message handler
     */
    protected MessageHandler getBinaryMessageHandler() {
        return binaryMessageHandler;
    }


    /**
     * Returns the pong message handler for this session.
     *
     * @return the pong message handler
     */
    protected MessageHandler.Whole<PongMessage> getPongMessageHandler() {
        return pongMessageHandler;
    }


    /**
     * Updates the last active read timestamp to the current time.
     */
    protected void updateLastActiveRead() {
        lastActiveReadNanos = System.nanoTime();
    }


    /**
     * Updates the last active write timestamp to the current time.
     */
    protected void updateLastActiveWrite() {
        lastActiveWriteNanos = System.nanoTime();
    }


    /**
     * Called by the container, from the thread that is about to call the end point's onOpen method, before the session
     * is registered with the container. The session is registered before onOpen is called so that it is included in
     * {@link #getOpenSessions()}. From this point until {@link #onOpenComplete()} is called, the session is not expired
     * for being idle and, if another thread closes the session, the call to the end point's onClose method is deferred
     * since onClose must not be called until onOpen has completed. A session that is closed from onOpen itself is not
     * affected.
     */
    public void onOpenStart() {
        synchronized (openLock) {
            openThread = Thread.currentThread();
        }
    }


    /**
     * Called by the container, from the thread that called the end point's onOpen method, once that call has ended,
     * whether it returned or threw an exception. If the session was closed by another thread while onOpen was running,
     * the end point's onClose method is called now.
     */
    public void onOpenComplete() {
        CloseReason closeReason;
        synchronized (openLock) {
            // No call to onClose is deferred from this point so deferredOnClose is not set again
            openThread = null;
            closeReason = deferredOnClose;
        }
        if (closeReason != null) {
            try {
                doFireEndpointOnClose(closeReason);
            } catch (Throwable t) {
                /*
                 * The end point's onClose method failed and its error handling then failed too. When the call to
                 * onClose is not deferred, that exception is seen by the thread that closed the session. This is the
                 * thread that called onOpen and it has to be able to complete the opening of the session, or to
                 * report why onOpen failed, so the exception is logged.
                 */
                ExceptionUtils.handleThrowable(t);
                log.warn(sm.getString("wsSession.deferredOnCloseFail", id), t);
            } finally {
                deferredOnClose = null;
            }
        }
    }


    /**
     * Checks if this session has expired based on idle timeout settings.
     */
    protected void checkExpiration() {
        synchronized (openLock) {
            if (openThread != null) {
                // Expiring the session closes it. Leave that until onOpen has ended.
                return;
            }
        }
        // Local copies to ensure consistent behaviour during method execution
        long timeout = maxIdleTimeout;
        long timeoutRead = getMaxIdleTimeoutRead();
        long timeoutWrite = getMaxIdleTimeoutWrite();

        long currentTime = System.nanoTime();
        String key = null;

        if (timeoutRead > 0 && (currentTime - lastActiveReadNanos) > TimeUnit.MILLISECONDS.toNanos(timeoutRead)) {
            key = "wsSession.timeoutRead";
        } else if (timeoutWrite > 0 &&
                (currentTime - lastActiveWriteNanos) > TimeUnit.MILLISECONDS.toNanos(timeoutWrite)) {
            key = "wsSession.timeoutWrite";
        } else if (timeout > 0 && (currentTime - lastActiveReadNanos) > TimeUnit.MILLISECONDS.toNanos(timeout) &&
                (currentTime - lastActiveWriteNanos) > TimeUnit.MILLISECONDS.toNanos(timeout)) {
            key = "wsSession.timeout";
        }

        if (key != null) {
            String msg = sm.getString(key, getId());
            if (log.isDebugEnabled()) {
                log.debug(msg);
            }
            doClose(new CloseReason(CloseCodes.GOING_AWAY, msg), new CloseReason(CloseCodes.CLOSED_ABNORMALLY, msg));
        }
    }


    private long getMaxIdleTimeoutRead() {
        Object timeout = userProperties.get(Constants.READ_IDLE_TIMEOUT_MS);
        if (timeout instanceof Long) {
            return ((Long) timeout).longValue();
        }
        return 0;
    }


    private long getMaxIdleTimeoutWrite() {
        Object timeout = userProperties.get(Constants.WRITE_IDLE_TIMEOUT_MS);
        if (timeout instanceof Long) {
            return ((Long) timeout).longValue();
        }
        return 0;
    }


    private void checkState() {
        // A session that has been closed remains usable until a deferred call to the end point's onClose has ended
        if (isClosed() && deferredOnClose == null) {
            /*
             * As per RFC 6455, a WebSocket connection is considered to be closed once a peer has sent and received a
             * WebSocket close frame.
             */
            throw new IllegalStateException(sm.getString("wsSession.closed", id));
        }
    }

    private enum State {
        OPEN,
        OUTPUT_CLOSING,
        OUTPUT_CLOSED,
        CLOSING,
        CLOSED
    }


    private WsFrameBase wsFrame;

    void setWsFrame(WsFrameBase wsFrame) {
        this.wsFrame = wsFrame;
    }


    /**
     * Suspends the reading of the incoming messages.
     */
    public void suspend() {
        wsFrame.suspend();
    }


    /**
     * Resumes the reading of the incoming messages.
     */
    public void resume() {
        wsFrame.resume();
    }
}
