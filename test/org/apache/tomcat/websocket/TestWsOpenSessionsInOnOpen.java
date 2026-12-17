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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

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

/*
 * Session.getOpenSessions() must include the session it is called on, including when it is called from onOpen.
 */
public class TestWsOpenSessionsInOnOpen extends WebSocketBaseTest {

    private static volatile CountDownLatch serverLatch;
    private static final AtomicBoolean SERVER_CONTAINS_SELF = new AtomicBoolean();


    @Before
    public void resetState() {
        serverLatch = new CountDownLatch(1);
        SERVER_CONTAINS_SELF.set(false);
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


    public static class Config extends WsContextListener {

        @Override
        public void contextInitialized(ServletContextEvent sce) {
            super.contextInitialized(sce);
            ServerContainer sc = (ServerContainer) sce.getServletContext()
                    .getAttribute(Constants.SERVER_CONTAINER_SERVLET_CONTEXT_ATTRIBUTE);
            try {
                sc.addEndpoint(ServerEndpointConfig.Builder.create(ServerEndpoint.class, "/test").build());
                sc.addEndpoint(ServerEndpointConfig.Builder.create(FailingServerEndpoint.class, "/fail").build());
            } catch (DeploymentException e) {
                throw new IllegalStateException(e);
            }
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


    public static class NoOpEndpoint extends Endpoint {

        @Override
        public void onOpen(Session session, EndpointConfig config) {
            // NO-OP
        }
    }
}
