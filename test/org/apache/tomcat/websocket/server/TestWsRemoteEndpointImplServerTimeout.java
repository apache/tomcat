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
package org.apache.tomcat.websocket.server;

import java.nio.ByteBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import jakarta.websocket.OnMessage;
import jakarta.websocket.RemoteEndpoint;
import jakarta.websocket.Session;
import jakarta.websocket.server.ServerEndpoint;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.servlets.DefaultServlet;
import org.apache.catalina.startup.Tomcat;
import org.apache.tomcat.websocket.WebSocketBaseTest;

public class TestWsRemoteEndpointImplServerTimeout extends WebSocketBaseTest {

    private static final String PATH = "/timeout";
    private static final long FIRST_SEND_TIMEOUT_MS = 200;
    // Longer than the first timeout plus the interval between the checks for socket timeouts
    private static final long CLIENT_PAUSE_MS = 3000;
    // Large enough that the write can not complete until the client starts reading
    private static final int PAYLOAD_SIZE = 16 * 1024 * 1024;

    private static volatile CountDownLatch secondSendStarted;
    private static volatile Future<Void> secondSend;
    private static volatile CountDownLatch sendComplete;
    private static volatile Throwable sendFailure;


    /*
     * A send with no timeout must not use the timeout of an earlier send.
     */
    @Test
    public void testSendWithoutTimeoutAfterSendWithTimeout() throws Exception {
        secondSendStarted = new CountDownLatch(1);
        secondSend = null;
        sendComplete = new CountDownLatch(1);
        sendFailure = null;

        Tomcat tomcat = getTomcatInstance();
        Context ctx = getProgrammaticRootContext();
        ctx.addApplicationListener(Config.class.getName());
        Tomcat.addServlet(ctx, "default", new DefaultServlet());
        ctx.addServletMapping("/", "default");
        tomcat.start();

        TesterWsClient client = new TesterWsClient("localhost", getPort());
        try {
            client.httpUpgrade(PATH);
            client.sendTextMessage("start");

            /*
             * Do not read so that the second send from the server has to wait. The pause must not start until that
             * send is waiting, else the client could start reading before the send had waited long enough to be timed
             * out.
             */
            Assert.assertTrue("Second send did not start", secondSendStarted.await(10, TimeUnit.SECONDS));
            Assert.assertNull("Send failed before the second send: " + sendFailure, sendFailure);
            Assert.assertFalse("Second send is not waiting for the client", secondSend.isDone());
            Thread.sleep(CLIENT_PAUSE_MS);

            byte[] buffer = new byte[64 * 1024];
            long total = 0;
            while (total < PAYLOAD_SIZE) {
                int read = client.read(buffer);
                if (read < 0) {
                    break;
                }
                total += read;
            }

            Assert.assertTrue("Send did not complete", sendComplete.await(20, TimeUnit.SECONDS));
            Assert.assertNull("Send without a timeout failed: " + sendFailure, sendFailure);
            Assert.assertTrue("Only read [" + total + "] bytes", total >= PAYLOAD_SIZE);
        } finally {
            client.forceCloseSocket();
        }
    }


    public static class Config extends TesterEndpointConfig {
        @Override
        protected Class<?> getEndpointClass() {
            return TimeoutEndpoint.class;
        }
    }


    @ServerEndpoint(PATH)
    public static class TimeoutEndpoint {

        @OnMessage
        public void onMessage(Session session, @SuppressWarnings("unused") String message) {
            // Send from another thread so that this thread is free to process the socket
            new Thread(() -> send(session)).start();
        }

        private void send(Session session) {
            RemoteEndpoint.Async remote = session.getAsyncRemote();
            try {
                // A send with a timeout that completes at once
                remote.setSendTimeout(FIRST_SEND_TIMEOUT_MS);
                remote.sendText("first").get(10, TimeUnit.SECONDS);

                // A send with no timeout that has to wait for the client
                remote.setSendTimeout(-1);
                Future<Void> result = remote.sendBinary(ByteBuffer.allocate(PAYLOAD_SIZE));
                secondSend = result;
                secondSendStarted.countDown();
                result.get(20, TimeUnit.SECONDS);
            } catch (Throwable t) {
                sendFailure = t;
            } finally {
                // Release the test if the second send was never started
                secondSendStarted.countDown();
                sendComplete.countDown();
            }
        }
    }
}
