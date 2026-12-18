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
package org.apache.tomcat.websocket;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import javax.servlet.ServletContextEvent;
import javax.websocket.ClientEndpointConfig;
import javax.websocket.ContainerProvider;
import javax.websocket.DeploymentException;
import javax.websocket.Endpoint;
import javax.websocket.EndpointConfig;
import javax.websocket.OnMessage;
import javax.websocket.RemoteEndpoint;
import javax.websocket.Session;
import javax.websocket.WebSocketContainer;
import javax.websocket.server.ServerContainer;
import javax.websocket.server.ServerEndpoint;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.websocket.server.Constants;
import org.apache.tomcat.websocket.server.WsContextListener;

/*
 * Once a send has completed successfully, the limit of the buffer passed to the send is unchanged and its position is
 * equal to its limit. The WebSocket API implemented by this version of Tomcat does not define the state of the buffer
 * but later versions of the API require this. The client and the server write the payload in different ways (the
 * client masks it, the server writes it directly to the socket) so both are tested, with and without
 * permessage-deflate.
 */
public class TestWsRemoteEndpointBufferState extends WebSocketBaseTest {

    private static final String PATH = "/bufferState";

    private static final String HEAP = "heap";
    private static final String DIRECT = "direct";

    // Each entry is the position and the limit of the buffer after the send
    private static final String EXPECTED = "binary=4/4,partial=4/4,last=4/4,ping=4/4,pong=4/4,async=4/4";


    @Test
    public void testClientHeapBuffer() throws Exception {
        doTestBufferState(false, false, false);
    }


    @Test
    public void testClientDirectBuffer() throws Exception {
        doTestBufferState(false, true, false);
    }


    @Test
    public void testClientHeapBufferWithDeflate() throws Exception {
        doTestBufferState(false, false, true);
    }


    @Test
    public void testClientDirectBufferWithDeflate() throws Exception {
        doTestBufferState(false, true, true);
    }


    @Test
    public void testServerHeapBuffer() throws Exception {
        doTestBufferState(true, false, false);
    }


    @Test
    public void testServerDirectBuffer() throws Exception {
        doTestBufferState(true, true, false);
    }


    @Test
    public void testServerHeapBufferWithDeflate() throws Exception {
        doTestBufferState(true, false, true);
    }


    @Test
    public void testServerDirectBufferWithDeflate() throws Exception {
        doTestBufferState(true, true, true);
    }


    private void doTestBufferState(boolean server, boolean direct, boolean deflate) throws Exception {
        startServer(Config.class);

        ClientEndpointConfig.Builder builder = ClientEndpointConfig.Builder.create();
        if (deflate) {
            builder.extensions(Collections.singletonList(new WsExtension("permessage-deflate")));
        }
        WebSocketContainer wsContainer = ContainerProvider.getWebSocketContainer();
        Client client = new Client();
        Session session =
                wsContainer.connectToServer(client, builder.build(), new URI("ws://localhost:" + getPort() + PATH));
        try {
            Assert.assertEquals(Boolean.valueOf(deflate),
                    Boolean.valueOf(!session.getNegotiatedExtensions().isEmpty()));

            if (server) {
                // The server sends the messages and then reports the state of its buffers in a text message
                session.getBasicRemote().sendText(direct ? DIRECT : HEAP);
                Assert.assertTrue(client.latch.await(10, TimeUnit.SECONDS));
                Assert.assertEquals(EXPECTED, client.serverStates);
            } else {
                StringBuilder states = new StringBuilder();
                sendBlocking(session.getBasicRemote(), direct, states);
                ByteBuffer data = newPayload(direct);
                session.getAsyncRemote().sendBinary(data).get(10, TimeUnit.SECONDS);
                appendState(states, "async", data);
                Assert.assertEquals(EXPECTED, states.toString());
            }
        } finally {
            session.close();
        }
    }


    private static void sendBlocking(RemoteEndpoint.Basic basic, boolean direct, StringBuilder states)
            throws IOException {
        ByteBuffer data = newPayload(direct);
        basic.sendBinary(data);
        appendState(states, "binary", data);

        data = newPayload(direct);
        basic.sendBinary(data, false);
        appendState(states, "partial", data);

        data = newPayload(direct);
        basic.sendBinary(data, true);
        appendState(states, "last", data);

        data = newPayload(direct);
        basic.sendPing(data);
        appendState(states, "ping", data);

        data = newPayload(direct);
        basic.sendPong(data);
        appendState(states, "pong", data);
    }


    /*
     * The limit is less than the capacity so that a buffer that has been reset can be told apart from one that has
     * been consumed.
     */
    private static ByteBuffer newPayload(boolean direct) {
        ByteBuffer data = direct ? ByteBuffer.allocateDirect(16) : ByteBuffer.allocate(16);
        data.put(new byte[] { 1, 2, 3, 4 });
        data.flip();
        return data;
    }


    private static void appendState(StringBuilder states, String name, ByteBuffer data) {
        if (states.length() > 0) {
            states.append(',');
        }
        states.append(name).append('=').append(data.position()).append('/').append(data.limit());
    }


    public static class Client extends Endpoint {

        private final CountDownLatch latch = new CountDownLatch(1);
        private volatile String serverStates;

        @Override
        public void onOpen(Session session, EndpointConfig config) {
            session.addMessageHandler(String.class, message -> {
                serverStates = message;
                latch.countDown();
            });
        }
    }


    public static class Config extends WsContextListener {

        @Override
        public void contextInitialized(ServletContextEvent sce) {
            super.contextInitialized(sce);
            ServerContainer sc = (ServerContainer) sce.getServletContext()
                    .getAttribute(Constants.SERVER_CONTAINER_SERVLET_CONTEXT_ATTRIBUTE);
            try {
                sc.addEndpoint(Server.class);
            } catch (DeploymentException e) {
                throw new IllegalStateException(e);
            }
        }
    }


    @ServerEndpoint(PATH)
    public static class Server {

        @OnMessage
        public void onMessage(Session session, String message) throws IOException {
            boolean direct = DIRECT.equals(message);
            StringBuilder states = new StringBuilder();
            sendBlocking(session.getBasicRemote(), direct, states);

            // The container thread must not wait for the asynchronous send, so report from the handler
            ByteBuffer data = newPayload(direct);
            session.getAsyncRemote().sendBinary(data, result -> {
                if (result.isOK()) {
                    appendState(states, "async", data);
                } else {
                    states.append(",async=failed");
                }
                session.getAsyncRemote().sendText(states.toString());
            });
        }
    }
}
