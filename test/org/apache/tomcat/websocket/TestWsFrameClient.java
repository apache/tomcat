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
package org.apache.tomcat.websocket;

import java.io.IOException;
import java.io.InputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import jakarta.websocket.ClientEndpointConfig;
import jakarta.websocket.CloseReason;
import jakarta.websocket.CloseReason.CloseCode;
import jakarta.websocket.CloseReason.CloseCodes;
import jakarta.websocket.ContainerProvider;
import jakarta.websocket.Endpoint;
import jakarta.websocket.EndpointConfig;
import jakarta.websocket.Session;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.startup.LoggingBaseTest;

/**
 * Tests for the client's processing of the data received from the server. A minimal server is used so that behaviour
 * a compliant server would not exhibit can be tested.
 */
public class TestWsFrameClient extends LoggingBaseTest {

    private static final int TIMEOUT_MS = TestWsClientHandshakeResponse.TIMEOUT_MS;


    // An unmasked close frame with a one byte payload, which is not valid
    private static final byte[] INVALID_CLOSE_FRAME = new byte[] { (byte) 0x88, 1, 0 };


    /*
     * A session that has sent a close frame waits for the server's close frame. If the server closes the connection
     * instead, that frame is never going to arrive. The close has to be completed then rather than when the session
     * close timeout expires.
     */
    @Test
    public void testConnectionClosedAfterCloseFrameSent() throws Exception {
        doTestCloseCompleted(true, null);
    }


    /*
     * As above, but the server sends a frame that is not valid. The client stops reading from the connection so it is
     * never going to process the server's close frame.
     */
    @Test
    public void testProtocolErrorAfterCloseFrameSent() throws Exception {
        // An unmasked frame with a reserved opcode
        doTestCloseCompleted(true, new byte[] { (byte) 0x83, 0 });
    }


    /*
     * As above, but the frame that is not valid is the server's close frame.
     */
    @Test
    public void testInvalidCloseFrameAfterCloseFrameSent() throws Exception {
        doTestCloseCompleted(true, INVALID_CLOSE_FRAME);
    }


    /*
     * A close frame that is not valid is a protocol error, as it is for any other frame. The client has to close the
     * session.
     */
    @Test
    public void testInvalidCloseFrame() throws Exception {
        doTestCloseCompleted(false, INVALID_CLOSE_FRAME);
    }


    /*
     * @param closeSession Does the client close the session? If it does, the server waits for the client's close frame
     *                         before it responds. If not, the server responds as soon as the connection is
     *                         established and the client is expected to close the session because of the response.
     * @param response     Sent by the server. If null, the server closes the connection. If not, the server waits for
     *                         the client to close the connection.
     */
    private void doTestCloseCompleted(boolean closeSession, byte[] response) throws Exception {
        BackgroundProcessManager backgroundProcessManager = BackgroundProcessManager.getInstance();
        AtomicReference<Throwable> serverFailure = new AtomicReference<>();
        CountDownLatch clientConnected = new CountDownLatch(1);

        try (ServerSocket serverSocket = new ServerSocket(0)) {
            serverSocket.setSoTimeout(TIMEOUT_MS);
            Thread server = new Thread(() -> {
                try (Socket socket = serverSocket.accept()) {
                    socket.setSoTimeout(TIMEOUT_MS);
                    TestWsClientHandshakeResponse.handshake(socket, TestWsClientHandshakeResponse.UPGRADE +
                            TestWsClientHandshakeResponse.CONNECTION + "%ACCEPT%");
                    InputStream is = socket.getInputStream();
                    if (closeSession) {
                        // The client's close frame: 2 byte header, 4 byte mask and 2 byte status code
                        readFully(is, 8);
                    } else {
                        // Allow the test to check that the session was registered
                        Assert.assertTrue(clientConnected.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));
                    }
                    if (response != null) {
                        socket.getOutputStream().write(response);
                        socket.getOutputStream().flush();
                        // The client may send a close frame. It must then close the connection.
                        while (is.read() != -1) {
                            // Ignore the data
                        }
                    }
                    // The connection is closed without a close frame being sent
                } catch (Throwable t) {
                    serverFailure.set(t);
                }
            });
            server.start();

            WsWebSocketContainer container = (WsWebSocketContainer) ContainerProvider.getWebSocketContainer();
            Session session = null;
            try {
                URI uri = new URI("ws://localhost:" + serverSocket.getLocalPort() + "/test");
                AtomicReference<CloseReason> closeReason = new AtomicReference<>();
                session = container.connectToServer(new Endpoint() {
                    @Override
                    public void onOpen(Session session, EndpointConfig config) {
                        // NO-OP
                    }

                    @Override
                    public void onClose(Session session, CloseReason reason) {
                        closeReason.set(reason);
                    }
                }, ClientEndpointConfig.Builder.create().build(), uri);
                // A container only has a background process while it has sessions
                Assert.assertEquals(1, backgroundProcessManager.getProcessCount());
                clientConnected.countDown();

                if (closeSession) {
                    session.close();
                }

                server.join(2 * TIMEOUT_MS);
                Assert.assertFalse("The server thread did not terminate", server.isAlive());
                Assert.assertNull("The server failed", serverFailure.get());

                // Well short of the session close timeout
                int count = 0;
                while (backgroundProcessManager.getProcessCount() > 0 && count < 50) {
                    Thread.sleep(100);
                    count++;
                }
                Assert.assertEquals(0, backgroundProcessManager.getProcessCount());

                CloseCode expected = closeSession ? CloseCodes.NORMAL_CLOSURE : CloseCodes.PROTOCOL_ERROR;
                Assert.assertEquals(expected, closeReason.get().getCloseCode());
            } finally {
                clientConnected.countDown();
                /*
                 * Ensure the next test is not affected. If this test failed, the session may still be waiting for the
                 * server's close frame. The container does not close such a session and the shared group for
                 * asynchronous I/O, which the container registered with, does not terminate while a connection is open.
                 */
                if (session != null) {
                    ((WsSession) session).closeImmediately(new CloseReason(CloseCodes.GOING_AWAY, ""));
                }
                container.destroy();
                backgroundProcessManager.shutdown();
            }
        }
    }


    private static void readFully(InputStream is, int length) throws IOException {
        byte[] buffer = new byte[length];
        int total = 0;
        while (total < length) {
            int read = is.read(buffer, total, length - total);
            if (read == -1) {
                throw new IOException("The client closed the connection before it sent the close frame");
            }
            total += read;
        }
    }
}
