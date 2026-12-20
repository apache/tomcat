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

import java.net.URI;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import jakarta.servlet.ServletContextEvent;
import jakarta.websocket.ClientEndpointConfig;
import jakarta.websocket.CloseReason;
import jakarta.websocket.ContainerProvider;
import jakarta.websocket.DeploymentException;
import jakarta.websocket.Endpoint;
import jakarta.websocket.EndpointConfig;
import jakarta.websocket.Session;
import jakarta.websocket.WebSocketContainer;
import jakarta.websocket.server.ServerContainer;
import jakarta.websocket.server.ServerEndpointConfig;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import org.apache.tomcat.websocket.server.Constants;
import org.apache.tomcat.websocket.server.WsContextListener;
import org.apache.tomcat.websocket.server.WsServerContainer;

/*
 * Session.getOpenSessions() must include the session it is called on, including when it is called from onOpen.
 */
public class TestWsOpenSessionsInOnOpen extends WebSocketBaseTest {

    private static final int IDLE_TIMEOUT_MS = 100;
    // Long enough for the background process, which runs once a second, to check the session at least twice
    private static final int SLOW_OPEN_MS = 2500;
    private static final long CLOSE_TIMEOUT_MS = 100;

    private static volatile CountDownLatch serverLatch;
    private static final AtomicBoolean SERVER_CONTAINS_SELF = new AtomicBoolean();

    private static volatile CountDownLatch slowOpenComplete;
    private static volatile CountDownLatch slowOpenClosed;
    private static final AtomicBoolean SLOW_OPEN_CLOSED_DURING_OPEN = new AtomicBoolean();
    private static final AtomicBoolean SLOW_OPEN_SESSION_OPEN_AFTER_OPEN = new AtomicBoolean();

    private static volatile WsServerContainer serverContainer;
    private static volatile CountDownLatch blockedOpening;
    private static volatile CountDownLatch blockedRelease;
    private static volatile CountDownLatch blockedOpenComplete;
    private static volatile CountDownLatch blockedClosed;
    private static final AtomicBoolean BLOCKED_CLOSED_DURING_OPEN = new AtomicBoolean();
    private static volatile WsSession blockedSession;
    private static final AtomicReference<Throwable> BLOCKED_ON_CLOSE_FAILURE = new AtomicReference<>();
    private static volatile boolean blockedOpenFails;
    private static volatile boolean blockedCloseAndErrorFail;

    private static final List<Session> VISIBLE_SESSIONS = new CopyOnWriteArrayList<>();
    private static volatile CountDownLatch visibleFirstOpened;
    private static volatile CountDownLatch visibleSecondOpening;
    private static volatile CountDownLatch visibleRelease;


    @Before
    public void resetState() {
        serverLatch = new CountDownLatch(1);
        SERVER_CONTAINS_SELF.set(false);
        slowOpenComplete = new CountDownLatch(1);
        slowOpenClosed = new CountDownLatch(1);
        SLOW_OPEN_CLOSED_DURING_OPEN.set(false);
        SLOW_OPEN_SESSION_OPEN_AFTER_OPEN.set(false);
        blockedOpening = new CountDownLatch(1);
        blockedRelease = new CountDownLatch(1);
        blockedOpenComplete = new CountDownLatch(1);
        blockedClosed = new CountDownLatch(1);
        BLOCKED_CLOSED_DURING_OPEN.set(false);
        blockedSession = null;
        BLOCKED_ON_CLOSE_FAILURE.set(null);
        blockedOpenFails = false;
        blockedCloseAndErrorFail = false;
        VISIBLE_SESSIONS.clear();
        visibleFirstOpened = new CountDownLatch(1);
        visibleSecondOpening = new CountDownLatch(1);
        visibleRelease = new CountDownLatch(1);
    }


    @Test
    public void testServerOnOpen() throws Exception {
        startServer(Config.class);

        WebSocketContainer wsContainer = ContainerProvider.getWebSocketContainer();
        Session session = wsContainer.connectToServer(new NoOpEndpoint(), ClientEndpointConfig.Builder.create().build(),
                new URI("ws://localhost:" + getPort() + "/test"));

        Assert.assertTrue(serverLatch.await(10, TimeUnit.SECONDS));
        Assert.assertTrue(SERVER_CONTAINS_SELF.get());

        session.close();
    }


    @Test
    public void testClientOnOpen() throws Exception {
        startServer(Config.class);

        ClientEndpoint client = new ClientEndpoint();
        WebSocketContainer wsContainer = ContainerProvider.getWebSocketContainer();
        Session session = wsContainer.connectToServer(client, ClientEndpointConfig.Builder.create().build(),
                new URI("ws://localhost:" + getPort() + "/test"));

        Assert.assertTrue(client.containsSelf);

        session.close();
    }


    @Test
    public void testServerOnOpenFailure() throws Exception {
        startServer(Config.class);

        WebSocketContainer wsContainer = ContainerProvider.getWebSocketContainer();
        URI uri = new URI("ws://localhost:" + getPort() + "/fail");

        // The connection fails in onOpen
        CountDownLatch closed = new CountDownLatch(1);
        Session failed = wsContainer.connectToServer(new Endpoint() {
            @Override
            public void onOpen(Session session, EndpointConfig config) {
                // NO-OP
            }

            @Override
            public void onClose(Session session, CloseReason closeReason) {
                closed.countDown();
            }
        }, ClientEndpointConfig.Builder.create().build(), uri);
        Assert.assertTrue(closed.await(10, TimeUnit.SECONDS));
        // The session may still be closing when onClose is called
        int count = 0;
        while (failed.isOpen() && count < 50) {
            Thread.sleep(100);
            count++;
        }
        Assert.assertFalse(failed.isOpen());

        // Neither container may still hold the session that failed
        count = 0;
        while (BackgroundProcessManager.getInstance().getProcessCount() != 0 && count < 50) {
            Thread.sleep(100);
            count++;
        }
        Assert.assertEquals(0, BackgroundProcessManager.getInstance().getProcessCount());
    }


    /*
     * A session is visible to the getOpenSessions() of the other sessions of the end point while its onOpen is running.
     */
    @Test
    public void testServerOnOpenVisibleToOtherSessions() throws Exception {
        startServer(Config.class);

        WebSocketContainer wsContainer = ContainerProvider.getWebSocketContainer();
        URI uri = new URI("ws://localhost:" + getPort() + "/visible");

        Session first = wsContainer.connectToServer(new NoOpEndpoint(), ClientEndpointConfig.Builder.create().build(),
                uri);
        Assert.assertTrue(visibleFirstOpened.await(10, TimeUnit.SECONDS));

        // The onOpen of the second server session does not return until it is released
        Session second = wsContainer.connectToServer(new NoOpEndpoint(), ClientEndpointConfig.Builder.create().build(),
                uri);
        try {
            Assert.assertTrue(visibleSecondOpening.await(10, TimeUnit.SECONDS));
            Assert.assertTrue(VISIBLE_SESSIONS.get(0).getOpenSessions().contains(VISIBLE_SESSIONS.get(1)));
        } finally {
            visibleRelease.countDown();
        }

        first.close();
        second.close();
    }


    /*
     * The end point's onClose must not be called until its onOpen has completed. A session that is idle for longer
     * than its idle timeout while onOpen is running is not expired, and so remains open, until onOpen has returned.
     */
    @Test
    public void testClientIdleTimeoutDuringOnOpen() throws Exception {
        startServer(Config.class);

        WebSocketContainer wsContainer = ContainerProvider.getWebSocketContainer();
        wsContainer.setDefaultMaxSessionIdleTimeout(IDLE_TIMEOUT_MS);
        // Check for idle sessions every time the background process runs
        ((WsWebSocketContainer) wsContainer).setProcessPeriod(1);

        wsContainer.connectToServer(new SlowOpenEndpoint(), ClientEndpointConfig.Builder.create().build(),
                new URI("ws://localhost:" + getPort() + "/test"));

        // onOpen has returned
        Assert.assertFalse(SLOW_OPEN_CLOSED_DURING_OPEN.get());
        Assert.assertTrue(SLOW_OPEN_SESSION_OPEN_AFTER_OPEN.get());
        // The session is still idle so it is expired now
        Assert.assertTrue(slowOpenClosed.await(10, TimeUnit.SECONDS));
    }


    @Test
    public void testServerIdleTimeoutDuringOnOpen() throws Exception {
        startServer(IdleConfig.class);

        WebSocketContainer wsContainer = ContainerProvider.getWebSocketContainer();
        wsContainer.connectToServer(new NoOpEndpoint(), ClientEndpointConfig.Builder.create().build(),
                new URI("ws://localhost:" + getPort() + "/slow"));

        // The session is idle so it is expired but not until onOpen has returned
        Assert.assertTrue(slowOpenComplete.await(10, TimeUnit.SECONDS));
        Assert.assertFalse(SLOW_OPEN_CLOSED_DURING_OPEN.get());
        Assert.assertTrue(SLOW_OPEN_SESSION_OPEN_AFTER_OPEN.get());
        Assert.assertTrue(slowOpenClosed.await(10, TimeUnit.SECONDS));
    }


    /*
     * Shutting down the container closes its sessions, including one for which onOpen is running. The end point's
     * onClose must not be called until that onOpen has completed. The close of the session may have been completed
     * by then, in these tests because the session close timeout has expired, but the user properties must remain
     * available until onClose has completed.
     */
    @Test
    public void testClientShutdownDuringOnOpen() throws Exception {
        startServer(Config.class);

        WsWebSocketContainer wsContainer = (WsWebSocketContainer) ContainerProvider.getWebSocketContainer();
        // Check for sessions that have reached the session close timeout every time the background process runs
        wsContainer.setProcessPeriod(1);
        // connectToServer() does not return until onOpen has, so the container is shut down from another thread
        Thread shutdown = new Thread(() -> {
            try {
                if (blockedOpening.await(10, TimeUnit.SECONDS)) {
                    wsContainer.destroy();
                    waitForBlockedSessionToClose();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                blockedRelease.countDown();
            }
        });
        shutdown.start();

        Session session = wsContainer.connectToServer(new BlockedOpenEndpoint(),
                ClientEndpointConfig.Builder.create().build(), new URI("ws://localhost:" + getPort() + "/test"));

        shutdown.join(10000);
        Assert.assertFalse(shutdown.isAlive());
        // The session was closed while onOpen was running ...
        Assert.assertFalse(session.isOpen());
        Assert.assertFalse(BLOCKED_CLOSED_DURING_OPEN.get());
        // ... and onClose was called once onOpen had returned
        Assert.assertEquals(0, blockedClosed.getCount());
        Assert.assertTrue(blockedSession.isClosed());
        Assert.assertNull(BLOCKED_ON_CLOSE_FAILURE.get());
    }


    /*
     * The call to onClose that is made once onOpen has returned is made by the thread that called onOpen rather than
     * by the thread that closed the session. If onClose fails and the end point's error handling then fails too, that
     * must not stop the client from reading the response of the server to the close message.
     */
    @Test
    public void testClientShutdownDuringOnOpenCloseAndErrorFail() throws Exception {
        blockedCloseAndErrorFail = true;
        startServer(Config.class);

        WsWebSocketContainer wsContainer = (WsWebSocketContainer) ContainerProvider.getWebSocketContainer();
        Thread shutdown = startShutdownDuringOnOpen(wsContainer);

        // The session is still waiting for the closing handshake to complete when onOpen returns
        Session session = wsContainer.connectToServer(new BlockedOpenEndpoint(),
                ClientEndpointConfig.Builder.create().build(), new URI("ws://localhost:" + getPort() + "/test"));

        shutdown.join(10000);
        Assert.assertFalse(shutdown.isAlive());
        Assert.assertEquals(0, blockedClosed.getCount());
        Assert.assertFalse(session.isOpen());
        // The close is completed without waiting for the session close timeout
        int count = 0;
        while (!blockedSession.isClosed() && count < 50) {
            Thread.sleep(100);
            count++;
        }
        Assert.assertTrue(blockedSession.isClosed());
    }


    /*
     * As above but onOpen fails. The failure of onOpen is the one that is reported.
     */
    @Test
    public void testClientShutdownDuringOnOpenAllFail() throws Exception {
        blockedOpenFails = true;
        blockedCloseAndErrorFail = true;
        startServer(Config.class);

        WsWebSocketContainer wsContainer = (WsWebSocketContainer) ContainerProvider.getWebSocketContainer();
        Thread shutdown = startShutdownDuringOnOpen(wsContainer);

        Throwable failure = null;
        try {
            wsContainer.connectToServer(new BlockedOpenEndpoint(), ClientEndpointConfig.Builder.create().build(),
                    new URI("ws://localhost:" + getPort() + "/test"));
        } catch (Exception e) {
            failure = e;
        }

        shutdown.join(10000);
        Assert.assertFalse(shutdown.isAlive());
        Assert.assertNotNull(failure);
        Assert.assertNotNull(failure.getCause());
        Assert.assertEquals("onOpen", failure.getCause().getMessage());
        Assert.assertEquals(0, blockedClosed.getCount());
        Assert.assertTrue(blockedSession.isClosed());
    }


    /*
     * connectToServer() does not return until onOpen has, so the container is shut down from another thread. The
     * session is left waiting for the closing handshake to complete.
     */
    private static Thread startShutdownDuringOnOpen(WsWebSocketContainer wsContainer) {
        Thread shutdown = new Thread(() -> {
            try {
                if (blockedOpening.await(10, TimeUnit.SECONDS)) {
                    wsContainer.destroy();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                blockedRelease.countDown();
            }
        });
        shutdown.start();
        return shutdown;
    }


    @Test
    public void testServerShutdownDuringOnOpen() throws Exception {
        startServer(Config.class);
        // Check for sessions that have reached the session close timeout every time the background process runs
        serverContainer.setProcessPeriod(1);

        WebSocketContainer wsContainer = ContainerProvider.getWebSocketContainer();
        wsContainer.connectToServer(new NoOpEndpoint(), ClientEndpointConfig.Builder.create().build(),
                new URI("ws://localhost:" + getPort() + "/blocked"));
        Assert.assertTrue(blockedOpening.await(10, TimeUnit.SECONDS));

        try {
            serverContainer.destroy();
            waitForBlockedSessionToClose();
            // The session has been closed but onOpen has not returned so onClose has not been called
            Assert.assertTrue(blockedSession.isClosed());
            Assert.assertEquals(1, blockedClosed.getCount());
        } finally {
            blockedRelease.countDown();
        }

        Assert.assertTrue(blockedOpenComplete.await(10, TimeUnit.SECONDS));
        Assert.assertFalse(BLOCKED_CLOSED_DURING_OPEN.get());
        Assert.assertTrue(blockedClosed.await(10, TimeUnit.SECONDS));
        Assert.assertNull(BLOCKED_ON_CLOSE_FAILURE.get());
    }


    /*
     * The session is waiting for the closing handshake to complete. Reading from the connection does not start until
     * onOpen has returned, so the close completes when the session close timeout expires.
     */
    private static void waitForBlockedSessionToClose() throws InterruptedException {
        int count = 0;
        while (!blockedSession.isClosed() && count < 100) {
            Thread.sleep(100);
            count++;
        }
    }


    /*
     * The client does not start to read from the connection if onOpen fails, so it can not wait for the server to
     * complete the closing handshake.
     */
    @Test
    public void testClientOnOpenFailure() throws Exception {
        doTestClientOnOpenFailure(false);
    }


    @Test
    public void testClientOnOpenFailureAndOnErrorFailure() throws Exception {
        doTestClientOnOpenFailure(true);
    }


    private void doTestClientOnOpenFailure(boolean onErrorFails) throws Exception {
        startServer(Config.class);

        WebSocketContainer wsContainer = ContainerProvider.getWebSocketContainer();
        AtomicReference<Session> failed = new AtomicReference<>();
        boolean connected = false;
        try {
            wsContainer.connectToServer(new Endpoint() {
                @Override
                public void onOpen(Session session, EndpointConfig config) {
                    failed.set(session);
                    throw new IllegalStateException();
                }

                @Override
                public void onError(Session session, Throwable throwable) {
                    if (onErrorFails) {
                        throw new IllegalStateException();
                    }
                }
            }, ClientEndpointConfig.Builder.create().build(), new URI("ws://localhost:" + getPort() + "/test"));
            connected = true;
        } catch (Exception e) {
            // Expected
        }
        Assert.assertFalse(connected);
        Assert.assertNotNull(failed.get());
        Assert.assertFalse(failed.get().isOpen());

        // Neither container may still hold the session that failed
        int count = 0;
        while (BackgroundProcessManager.getInstance().getProcessCount() != 0 && count < 50) {
            Thread.sleep(100);
            count++;
        }
        Assert.assertEquals(0, BackgroundProcessManager.getInstance().getProcessCount());
    }


    public static class Config extends WsContextListener {

        @Override
        public void contextInitialized(ServletContextEvent sce) {
            super.contextInitialized(sce);
            ServerContainer sc = (ServerContainer) sce.getServletContext()
                    .getAttribute(Constants.SERVER_CONTAINER_SERVLET_CONTEXT_ATTRIBUTE);
            serverContainer = (WsServerContainer) sc;
            try {
                sc.addEndpoint(ServerEndpointConfig.Builder.create(ServerEndpoint.class, "/test").build());
                sc.addEndpoint(ServerEndpointConfig.Builder.create(FailingServerEndpoint.class, "/fail").build());
                sc.addEndpoint(ServerEndpointConfig.Builder.create(SlowOpenEndpoint.class, "/slow").build());
                sc.addEndpoint(ServerEndpointConfig.Builder.create(BlockedOpenEndpoint.class, "/blocked").build());
                sc.addEndpoint(ServerEndpointConfig.Builder.create(VisibleServerEndpoint.class, "/visible").build());
            } catch (DeploymentException e) {
                throw new IllegalStateException(e);
            }
        }
    }


    public static class IdleConfig extends Config {

        @Override
        public void contextInitialized(ServletContextEvent sce) {
            super.contextInitialized(sce);
            WsServerContainer sc = (WsServerContainer) sce.getServletContext()
                    .getAttribute(Constants.SERVER_CONTAINER_SERVLET_CONTEXT_ATTRIBUTE);
            sc.setDefaultMaxSessionIdleTimeout(IDLE_TIMEOUT_MS);
            // Check for idle sessions every time the background process runs
            sc.setProcessPeriod(1);
        }
    }


    public static class ServerEndpoint extends Endpoint {

        @Override
        public void onOpen(Session session, EndpointConfig config) {
            SERVER_CONTAINS_SELF.set(session.getOpenSessions().contains(session));
            serverLatch.countDown();
        }
    }


    public static class FailingServerEndpoint extends Endpoint {

        @Override
        public void onOpen(Session session, EndpointConfig config) {
            throw new IllegalStateException();
        }
    }


    public static class ClientEndpoint extends Endpoint {

        private volatile boolean containsSelf;

        @Override
        public void onOpen(Session session, EndpointConfig config) {
            containsSelf = session.getOpenSessions().contains(session);
        }
    }


    /*
     * Used for the client and for the server.
     */
    public static class SlowOpenEndpoint extends Endpoint {

        @Override
        public void onOpen(Session session, EndpointConfig config) {
            try {
                Thread.sleep(SLOW_OPEN_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            SLOW_OPEN_CLOSED_DURING_OPEN.set(slowOpenClosed.getCount() == 0);
            SLOW_OPEN_SESSION_OPEN_AFTER_OPEN.set(session.isOpen());
            slowOpenComplete.countDown();
        }

        @Override
        public void onClose(Session session, CloseReason closeReason) {
            slowOpenClosed.countDown();
        }
    }


    /*
     * Used for the client and for the server. onOpen does not return until it is released.
     */
    public static class BlockedOpenEndpoint extends Endpoint {

        @Override
        public void onOpen(Session session, EndpointConfig config) {
            if (!blockedCloseAndErrorFail) {
                // Otherwise the default of 30 seconds is used
                session.getUserProperties().put(org.apache.tomcat.websocket.Constants.SESSION_CLOSE_TIMEOUT_PROPERTY,
                        Long.valueOf(CLOSE_TIMEOUT_MS));
            }
            blockedSession = (WsSession) session;
            blockedOpening.countDown();
            try {
                blockedRelease.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            BLOCKED_CLOSED_DURING_OPEN.set(blockedClosed.getCount() == 0);
            blockedOpenComplete.countDown();
            if (blockedOpenFails) {
                throw new IllegalStateException("onOpen");
            }
        }

        @Override
        public void onError(Session session, Throwable throwable) {
            if (blockedCloseAndErrorFail) {
                throw new IllegalStateException("onError");
            }
        }

        @Override
        public void onClose(Session session, CloseReason closeReason) {
            try {
                // The user properties must be available until onClose has completed
                session.getUserProperties().get(org.apache.tomcat.websocket.Constants.SESSION_CLOSE_TIMEOUT_PROPERTY);
            } catch (Throwable t) {
                BLOCKED_ON_CLOSE_FAILURE.set(t);
            }
            blockedClosed.countDown();
            if (blockedCloseAndErrorFail) {
                throw new IllegalStateException("onClose");
            }
        }
    }


    public static class VisibleServerEndpoint extends Endpoint {

        @Override
        public void onOpen(Session session, EndpointConfig config) {
            boolean first;
            synchronized (VISIBLE_SESSIONS) {
                first = VISIBLE_SESSIONS.isEmpty();
                VISIBLE_SESSIONS.add(session);
            }
            if (first) {
                visibleFirstOpened.countDown();
            } else {
                visibleSecondOpening.countDown();
                try {
                    visibleRelease.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }


    public static class NoOpEndpoint extends Endpoint {

        @Override
        public void onOpen(Session session, EndpointConfig config) {
            // NO-OP
        }
    }
}
