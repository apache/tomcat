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
package org.apache.coyote.http11.upgrade;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javax.servlet.ServletException;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpUpgradeHandler;
import javax.servlet.http.WebConnection;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;

/*
 * A blocking read or write by an application thread of an upgraded connection must end when the connection is closed.
 * Upgraded connections have no read or write timeout by default.
 */
public class TestUpgradeBlockedIoOnClose extends TomcatBaseTest {

    @Test
    public void testBlockedReadReleasedByWebConnectionClose() throws Exception {
        doTest(true, false);
    }


    @Test
    public void testBlockedReadReleasedByConnectorStop() throws Exception {
        doTest(true, true);
    }


    @Test
    public void testBlockedWriteReleasedByConnectorStop() throws Exception {
        doTest(false, true);
    }


    private void doTest(boolean read, boolean stopConnector) throws Exception {
        Tomcat tomcat = getTomcatInstance();
        // A blocked APR read waits in native code so the thread state check below cannot be used
        Assume.assumeFalse(tomcat.getConnector().getProtocolHandlerClassName().contains("Apr"));
        Context context = getProgrammaticRootContext();
        AtomicReference<BlockingHandler> handlerRef = new AtomicReference<>();
        Tomcat.addServlet(context, "upgrade", new HttpServlet() {
            private static final long serialVersionUID = 1L;

            @Override
            protected void doGet(HttpServletRequest request, HttpServletResponse response)
                    throws ServletException, IOException {
                response.setHeader("Upgrade", "test");
                BlockingHandler handler = request.upgrade(BlockingHandler.class);
                handler.read = read;
                handlerRef.set(handler);
            }
        });
        context.addServletMapping("/", "upgrade");
        tomcat.start();

        try (Socket socket = new Socket("localhost", getPort())) {
            socket.setSoTimeout(5000);
            OutputStream os = socket.getOutputStream();
            os.write("GET / HTTP/1.1\r\nHost: localhost\r\nUpgrade: test\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            os.flush();
            BufferedReader reader =
                    new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
            String line = reader.readLine();
            Assert.assertNotNull(line);
            Assert.assertTrue(line.contains("101"));
            while ((line = reader.readLine()) != null && !line.isEmpty()) {
                // Skip response headers
            }

            BlockingHandler handler = handlerRef.get();
            Assert.assertNotNull(handler);
            // The client sends nothing and reads nothing more so the application thread blocks
            Assert.assertTrue(handler.started.await(10, TimeUnit.SECONDS));
            // Wait for the read to block, or for the write to fill the socket buffers and block
            int count = 0;
            while (handler.thread.getState() != Thread.State.WAITING && count < 100) {
                Thread.sleep(100);
                count++;
            }
            Assert.assertEquals(Thread.State.WAITING, handler.thread.getState());

            if (stopConnector) {
                tomcat.getConnector().stop();
            } else {
                handler.connection.close();
            }

            Assert.assertTrue("Blocked " + (read ? "read" : "write") + " was not released",
                    handler.done.await(10, TimeUnit.SECONDS));
            // The application sees the closure as an error, not as the end of the input
            Assert.assertNotNull(handler.ioe.get());
            Assert.assertNotEquals("EOF", handler.ioe.get().getMessage());
        }
    }


    public static class BlockingHandler implements HttpUpgradeHandler {

        private final CountDownLatch started = new CountDownLatch(1);
        private final CountDownLatch done = new CountDownLatch(1);
        private final AtomicReference<IOException> ioe = new AtomicReference<>();
        private volatile Thread thread;
        private volatile boolean read;
        private volatile WebConnection connection;

        @Override
        public void init(WebConnection connection) {
            this.connection = connection;
            thread = new Thread(() -> {
                started.countDown();
                try {
                    if (read) {
                        if (connection.getInputStream().read() == -1) {
                            ioe.set(new IOException("EOF"));
                        }
                    } else {
                        byte[] data = new byte[8192];
                        while (true) {
                            connection.getOutputStream().write(data);
                            connection.getOutputStream().flush();
                        }
                    }
                } catch (IOException e) {
                    ioe.set(e);
                } finally {
                    done.countDown();
                }
            });
            thread.setDaemon(true);
            thread.start();
        }

        @Override
        public void destroy() {
            // NO-OP
        }
    }
}
