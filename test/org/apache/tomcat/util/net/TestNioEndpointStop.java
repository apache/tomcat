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
package org.apache.tomcat.util.net;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;

import javax.servlet.ServletException;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.Globals;
import org.apache.catalina.connector.Connector;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.coyote.http11.Http11NioProtocol;
import org.apache.tomcat.unittest.TesterLogValidationFilter;

public class TestNioEndpointStop extends TomcatBaseTest {

    /*
     * If the Connector is stopped while a request is being processed, the thread processing the request has to close
     * the connection once the request completes.
     *
     * With Java 8 only, that thread first has to look up the SelectionKey for the connection. The look up must not
     * depend on the Poller of the endpoint as that is removed when the Connector stops.
     *
     * The Poller closes every connection when the Connector stops which would hide a failure to close the connection.
     * Therefore, the Poller is blocked once it has passed the connection to the Executor.
     */
    @Test
    public void testStopWithRequestInProgress() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Connector connector = tomcat.getConnector();

        Assume.assumeTrue("This test is specific to the NIO connector",
                connector.getProtocolHandler() instanceof Http11NioProtocol);

        BlockingExecutor executor = new BlockingExecutor();
        connector.getProtocolHandler().setExecutor(executor);

        BlockingServlet servlet = new BlockingServlet();
        Context ctx = getProgrammaticRootContext();
        Tomcat.addServlet(ctx, "blocking", servlet);
        ctx.addServletMappingDecoded("/", "blocking");

        tomcat.start();

        try (Socket socket = new Socket("localhost", getPort())) {
            socket.setSoTimeout(10000);

            executor.blockAfterNext();
            socket.getOutputStream().write(
                    "GET / HTTP/1.1\r\nHost: localhost\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
            socket.getOutputStream().flush();

            Assert.assertTrue("Request processing did not start", servlet.awaitStarted());
            Assert.assertTrue("Poller is not blocked", executor.awaitBlocked());

            connector.stop();

            servlet.release();

            String response = readUntilClosed(socket.getInputStream());
            Assert.assertTrue(response, response.startsWith("HTTP/1.1 200"));
        } finally {
            // Always release the threads this test blocks so that a failed test does not prevent the JVM from exiting
            servlet.release();
            executor.shutdown();
        }
    }


    /*
     * If the Connector is stopped while the Poller is completing a sendfile, the Poller may have to close the
     * connection. That must not depend on the Poller of the endpoint as that is removed when the Connector stops.
     *
     * The Poller passes a pipelined request to the Executor once the sendfile is complete. It is blocked at that point
     * until the Connector has stopped. The Executor then rejects the request so the Poller closes the connection.
     */
    @Test
    public void testStopWithSendfileInProgress() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Connector connector = tomcat.getConnector();

        Assume.assumeTrue("This test is specific to the NIO connector",
                connector.getProtocolHandler() instanceof Http11NioProtocol);

        BlockingExecutor executor = new BlockingExecutor();
        connector.getProtocolHandler().setExecutor(executor);

        // The file has to be larger than the socket buffers so that the Poller has to complete the sendfile
        int bufferSize = 64 * 1024;
        int fileSize = 4 * 1024 * 1024;
        Assert.assertTrue(connector.setProperty("socket.txBufSize", Integer.toString(bufferSize)));

        File file = new File(getTemporaryDirectory(), "testStopWithSendfileInProgress.bin");
        addDeleteOnTearDown(file);
        Files.write(file.toPath(), new byte[fileSize]);

        Context ctx = getProgrammaticRootContext();
        Tomcat.addServlet(ctx, "sendfile", new SendfileServlet(file));
        ctx.addServletMappingDecoded("/", "sendfile");

        tomcat.start();

        TesterLogValidationFilter filter = TesterLogValidationFilter.add(Level.SEVERE, null,
                "java.lang.NullPointerException", "org.apache.tomcat.util.net.NioEndpoint");

        try (Socket socket = new Socket()) {
            socket.setReceiveBufferSize(bufferSize);
            socket.setSoTimeout(10000);
            socket.connect(new InetSocketAddress("localhost", getPort()));

            String request = "GET / HTTP/1.1\r\nHost: localhost\r\n\r\n";
            socket.getOutputStream().write((request + request).getBytes(StandardCharsets.ISO_8859_1));
            socket.getOutputStream().flush();

            // The response isn't being read so, once this completes, the Poller is responsible for the sendfile
            Assert.assertTrue("First request was not processed", executor.awaitFirstTask());

            executor.blockBeforeNext();
            // The headers mean that this is less than the whole response but what is left fits in the socket buffers
            readFully(socket.getInputStream(), fileSize);
            Assert.assertTrue("Poller is not blocked", executor.awaitBlocked());

            connector.stop();

            executor.shutdown();

            readUntilClosed(socket.getInputStream());
            Assert.assertEquals("NullPointerException logged", 0, filter.getMessageCount());
        } finally {
            // Always release the threads this test blocks so that a failed test does not prevent the JVM from exiting
            executor.shutdown();
        }
    }


    private static void readFully(InputStream is, int len) throws IOException {
        byte[] buf = new byte[8192];
        int remaining = len;
        while (remaining > 0) {
            int read = is.read(buf, 0, Math.min(buf.length, remaining));
            Assert.assertNotEquals("Connection closed with [" + remaining + "] bytes left to read", -1, read);
            remaining -= read;
        }
    }


    private static String readUntilClosed(InputStream is) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        try {
            int read = is.read(buf);
            while (read != -1) {
                baos.write(buf, 0, read);
                read = is.read(buf);
            }
        } catch (SocketTimeoutException ste) {
            Assert.fail("The connection was not closed after [" + baos.toString("ISO-8859-1") + "]");
        }
        return baos.toString("ISO-8859-1");
    }


    private static final class BlockingServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        private final transient CountDownLatch started = new CountDownLatch(1);
        private final transient CountDownLatch release = new CountDownLatch(1);

        boolean awaitStarted() throws InterruptedException {
            return started.await(10, TimeUnit.SECONDS);
        }

        void release() {
            release.countDown();
        }

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            started.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                throw new ServletException(e);
            }
            resp.setContentType("text/plain");
            resp.getWriter().print("OK");
        }
    }


    private static final class SendfileServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        private final File file;

        SendfileServlet(File file) {
            this.file = file;
        }

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            resp.setContentType("application/octet-stream");
            resp.setContentLengthLong(file.length());
            req.setAttribute(Globals.SENDFILE_FILENAME_ATTR, file.getAbsolutePath());
            req.setAttribute(Globals.SENDFILE_FILE_START_ATTR, Long.valueOf(0));
            req.setAttribute(Globals.SENDFILE_FILE_END_ATTR, Long.valueOf(file.length()));
        }
    }


    /*
     * Passes each task to a thread pool. On request, the thread that passes the next task is blocked until this
     * Executor is shut down. It is blocked either after the task has been passed to the thread pool or before, in which
     * case the thread pool then rejects the task.
     */
    private static final class BlockingExecutor implements Executor {

        private final ExecutorService delegate = Executors.newCachedThreadPool();
        private final CountDownLatch firstTask = new CountDownLatch(1);
        private final CountDownLatch blocked = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicBoolean blockBeforeNext = new AtomicBoolean(false);
        private final AtomicBoolean blockAfterNext = new AtomicBoolean(false);

        void blockBeforeNext() {
            blockBeforeNext.set(true);
        }

        void blockAfterNext() {
            blockAfterNext.set(true);
        }

        boolean awaitFirstTask() throws InterruptedException {
            return firstTask.await(10, TimeUnit.SECONDS);
        }

        boolean awaitBlocked() throws InterruptedException {
            return blocked.await(10, TimeUnit.SECONDS);
        }

        void shutdown() {
            delegate.shutdown();
            release.countDown();
        }

        @Override
        public void execute(Runnable command) {
            if (blockBeforeNext.compareAndSet(true, false)) {
                block();
            }
            delegate.execute(() -> {
                try {
                    command.run();
                } finally {
                    firstTask.countDown();
                }
            });
            if (blockAfterNext.compareAndSet(true, false)) {
                block();
            }
        }

        private void block() {
            blocked.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
