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
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.io.Writer;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.channels.CompletionHandler;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.SocketFactory;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpUpgradeHandler;
import jakarta.servlet.http.WebConnection;

import org.junit.Assert;
import org.junit.Test;

import static org.apache.catalina.startup.SimpleHttpClient.CRLF;
import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.tomcat.util.net.AbstractEndpoint.Handler.SocketState;
import org.apache.tomcat.util.net.SSLSupport;
import org.apache.tomcat.util.net.SocketEvent;
import org.apache.tomcat.util.net.SocketWrapperBase;
import org.apache.tomcat.util.net.SocketWrapperBase.BlockingMode;
import org.apache.tomcat.util.net.SocketWrapperBase.CompletionState;

public class TestUpgradeInternalHandler extends TomcatBaseTest {

    private static final String MESSAGE = "This is a test.";

    @Test
    public void testUpgradeInternal() throws Exception {
        UpgradeConnection uc = doUpgrade(EchoAsync.class);
        PrintWriter pw = new PrintWriter(uc.getWriter());
        BufferedReader reader = uc.getReader();

        // Add extra sleep to avoid completing inline
        Thread.sleep(500);
        pw.println(MESSAGE);
        pw.flush();
        Thread.sleep(500);
        uc.shutdownOutput();

        // Note: BufferedReader.readLine() strips new lines
        //       ServletInputStream.readLine() does not strip new lines
        String response = reader.readLine();
        Assert.assertEquals(MESSAGE, response);

        uc.shutdownInput();
        pw.close();
    }

    // A blocking read whose completion handler throws must still return. Each of these tests prints the stack trace
    // of the expected exception from the container thread that ran the handler.
    @Test
    public void testBlockingReadCompletedThrowsBeforeTimeout() throws Exception {
        // The handler throws while the caller is still in its timed wait
        doBlockingReadHandlerThrows(BlockingReadThrowingHandler.Mode.COMPLETED_THROWS, 2000, 0, false,
                CompletionState.DONE);
    }

    @Test
    public void testBlockingReadCompletedThrowsAfterTimeout() throws Exception {
        // The read times out while the handler (claimed by the completion thread) is still running, so the caller
        // waits for the handler to finish; the handler then throws
        doBlockingReadHandlerThrows(BlockingReadThrowingHandler.Mode.COMPLETED_THROWS, 200, 1000, false,
                CompletionState.ERROR);
    }

    @Test
    public void testBlockingReadFailedThrows() throws Exception {
        // End of stream: the completion thread calls failed(), which throws
        doBlockingReadHandlerThrows(BlockingReadThrowingHandler.Mode.FAILED_THROWS, 2000, 0, true,
                CompletionState.DONE);
    }

    private void doBlockingReadHandlerThrows(BlockingReadThrowingHandler.Mode mode, long readTimeoutMillis,
            long handlerDelayMillis, boolean endOfStream, CompletionState expected) throws Exception {
        BlockingReadThrowingHandler.reset(mode, readTimeoutMillis, handlerDelayMillis);
        UpgradeConnection uc = doUpgrade(BlockingReadThrowingHandler.class);
        try {
            Assert.assertTrue(BlockingReadThrowingHandler.readStarting.await(10, TimeUnit.SECONDS));
            // Give the read time to register with the poller so that it does not complete inline
            Thread.sleep(100);
            if (endOfStream) {
                uc.shutdownOutput();
            } else {
                uc.getWriter().write('x');
                uc.getWriter().flush();
            }

            Assert.assertTrue("Blocking read did not return after the completion handler threw",
                    BlockingReadThrowingHandler.readReturned.await(10, TimeUnit.SECONDS));
            Assert.assertTrue("The completion handler was not called",
                    BlockingReadThrowingHandler.handlerCalled.get());
            Assert.assertEquals(expected, BlockingReadThrowingHandler.readState.get());
        } finally {
            uc.close();
        }
    }

    private UpgradeConnection doUpgrade(
            Class<? extends HttpUpgradeHandler> upgradeHandlerClass) throws Exception {
        // Setup Tomcat instance
        Tomcat tomcat = getTomcatInstance();
        Assert.assertTrue(tomcat.getConnector().setProperty("useAsyncIO", "true"));

        // No file system docBase required
        Context ctx = getProgrammaticRootContext();

        UpgradeServlet servlet = new UpgradeServlet(upgradeHandlerClass);
        Tomcat.addServlet(ctx, "servlet", servlet);
        ctx.addServletMapping("/", "servlet");

        tomcat.start();

        // Use raw socket so the necessary control is available after the HTTP
        // upgrade
        Socket socket =
                SocketFactory.getDefault().createSocket("localhost", getPort());

        socket.setSoTimeout(5000);

        UpgradeConnection uc = new UpgradeConnection(socket);

        uc.getWriter().write("GET / HTTP/1.1" + CRLF);
        uc.getWriter().write("Host: whatever" + CRLF);
        uc.getWriter().write(CRLF);
        uc.getWriter().flush();

        String status = uc.getReader().readLine();

        Assert.assertNotNull(status);
        Assert.assertEquals("101", getStatusCode(status));

        // Skip the remaining response headers
        String line = uc.getReader().readLine();
        while (line != null && line.length() > 0) {
            // Skip
            line = uc.getReader().readLine();
        }

        return uc;
    }

    private static class UpgradeServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        private final Class<? extends HttpUpgradeHandler> upgradeHandlerClass;

        UpgradeServlet(Class<? extends HttpUpgradeHandler> upgradeHandlerClass) {
            this.upgradeHandlerClass = upgradeHandlerClass;
        }

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp)
                throws ServletException, IOException {

            // No request Upgrade header is sent in these tests so set a fixed value on the response
            resp.setHeader("upgrade", "test");
            req.upgrade(upgradeHandlerClass);
        }
    }

    private static class UpgradeConnection {
        private final Socket socket;
        private final Writer writer;
        private final BufferedReader reader;

        UpgradeConnection(Socket socket) {
            this.socket = socket;
            InputStream is;
            OutputStream os;
            try {
                is = socket.getInputStream();
                os = socket.getOutputStream();
            } catch (IOException ioe) {
                throw new IllegalArgumentException(ioe);
            }

            BufferedReader reader =
                    new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
            Writer writer = new OutputStreamWriter(os, StandardCharsets.UTF_8);

            this.writer = writer;
            this.reader = reader;
        }

        public Writer getWriter() {
            return writer;
        }

        public BufferedReader getReader() {
            return reader;
        }

        public void shutdownOutput() throws IOException {
            writer.flush();
            socket.shutdownOutput();
        }

        public void shutdownInput() throws IOException {
            socket.shutdownInput();
        }

        public void close() throws IOException {
            socket.close();
        }
    }


    public static class EchoAsync implements InternalHttpUpgradeHandler {
        private SocketWrapperBase<?> wrapper;
        @Override
        public void init(WebConnection connection) {
            System.out.println("Init: " + connection);
            // Arbitrarily located in the init, could be in the initial read event, asynchronous, etc.
            // Note: the completion check used will not call the completion handler if the IO completed inline and without error.
            // Using a completion check that always calls complete would be easier here since the action is the same even with inline completion.
            final ByteBuffer buffer = ByteBuffer.allocate(1024);
            CompletionState state = wrapper.read(BlockingMode.NON_BLOCK, 10, TimeUnit.SECONDS, null, SocketWrapperBase.READ_DATA, new CompletionHandler<Long, Void>() {
                @Override
                public void completed(Long result, Void attachment) {
                    System.out.println("Read: " + result.longValue());
                    write(buffer);
                }
                @Override
                public void failed(Throwable exc, Void attachment) {
                    exc.printStackTrace();
                }
            }, buffer);
            System.out.println("CompletionState: " + state);
            if (state == CompletionState.INLINE) {
                write(buffer);
            }
        }

        private void write(ByteBuffer buffer) {
            buffer.flip();
            CompletionState state = wrapper.write(BlockingMode.BLOCK, 10, TimeUnit.SECONDS, null, SocketWrapperBase.COMPLETE_WRITE, new CompletionHandler<Long, Void>() {
                @Override
                public void completed(Long result, Void attachment) {
                    System.out.println("Write: " + result.longValue());
                }
                @Override
                public void failed(Throwable exc, Void attachment) {
                    exc.printStackTrace();
                }
            }, buffer);
            System.out.println("CompletionState: " + state);
            // Test zero length write used by websockets
            wrapper.write(BlockingMode.BLOCK, 10, TimeUnit.SECONDS, null, SocketWrapperBase.COMPLETE_WRITE_WITH_COMPLETION, new CompletionHandler<Long, Void>() {
                @Override
                public void completed(Long result, Void attachment) {
                    System.out.println("Write: " + result.longValue());
                }
                @Override
                public void failed(Throwable exc, Void attachment) {
                    exc.printStackTrace();
                }
            }, buffer);
        }

        @Override
        public void pause() {
            // NO-OP
        }

        @Override
        public void destroy() {
            // NO-OP
        }

        @Override
        public SocketState upgradeDispatch(SocketEvent status) {
            System.out.println("Processing: " + status);
            switch (status) {
                case OPEN_READ:
                    // Note: there's always an initial read event at the moment (reading should be skipped since it ends up in the internal buffer)
                    break;
                case OPEN_WRITE:
                    break;
                case STOP:
                case DISCONNECT:
                case ERROR:
                case TIMEOUT:
                case CONNECT_FAIL:
                    return SocketState.CLOSED;
            }
            return SocketState.UPGRADED;
        }

        @Override
        public void timeoutAsync(long now) {
            // NO-OP
        }

        @Override
        public void setSocketWrapper(SocketWrapperBase<?> wrapper) {
            this.wrapper = wrapper;
        }

        @Override
        public void setSslSupport(SSLSupport sslSupport) {
            // NO-OP
        }
    }


    public static class BlockingReadThrowingHandler implements InternalHttpUpgradeHandler {

        enum Mode {
            COMPLETED_THROWS,
            FAILED_THROWS
        }

        private static volatile Mode mode;
        private static volatile long readTimeoutMillis;
        private static volatile long handlerDelayMillis;
        private static volatile CountDownLatch readStarting;
        private static volatile CountDownLatch readReturned;
        private static final AtomicBoolean handlerCalled = new AtomicBoolean();
        private static final AtomicReference<CompletionState> readState = new AtomicReference<>();

        private SocketWrapperBase<?> wrapper;

        static void reset(Mode mode, long readTimeoutMillis, long handlerDelayMillis) {
            BlockingReadThrowingHandler.mode = mode;
            BlockingReadThrowingHandler.readTimeoutMillis = readTimeoutMillis;
            BlockingReadThrowingHandler.handlerDelayMillis = handlerDelayMillis;
            readStarting = new CountDownLatch(1);
            readReturned = new CountDownLatch(1);
            handlerCalled.set(false);
            readState.set(null);
        }

        @Override
        public void init(WebConnection connection) {
            final ByteBuffer buffer = ByteBuffer.allocate(1024);
            try {
                readStarting.countDown();
                readState.set(wrapper.read(BlockingMode.BLOCK, readTimeoutMillis, TimeUnit.MILLISECONDS, null, null,
                        new CompletionHandler<Long,Void>() {
                            @Override
                            public void completed(Long result, Void attachment) {
                                if (mode == Mode.COMPLETED_THROWS) {
                                    throwExpectedFailure();
                                }
                            }

                            @Override
                            public void failed(Throwable exc, Void attachment) {
                                if (mode == Mode.FAILED_THROWS) {
                                    throwExpectedFailure();
                                }
                            }
                        }, buffer));
            } finally {
                readReturned.countDown();
            }
        }

        private static void throwExpectedFailure() {
            handlerCalled.set(true);
            if (handlerDelayMillis > 0) {
                try {
                    Thread.sleep(handlerDelayMillis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            throw new IllegalStateException("Expected failure in the completion handler");
        }

        @Override
        public void pause() {
            // NO-OP
        }

        @Override
        public void destroy() {
            // NO-OP
        }

        @Override
        public SocketState upgradeDispatch(SocketEvent status) {
            switch (status) {
                case OPEN_READ:
                case OPEN_WRITE:
                    break;
                case STOP:
                case DISCONNECT:
                case ERROR:
                case TIMEOUT:
                case CONNECT_FAIL:
                    return SocketState.CLOSED;
            }
            return SocketState.UPGRADED;
        }

        @Override
        public void timeoutAsync(long now) {
            // NO-OP
        }

        @Override
        public void setSocketWrapper(SocketWrapperBase<?> wrapper) {
            this.wrapper = wrapper;
        }

        @Override
        public void setSslSupport(SSLSupport sslSupport) {
            // NO-OP
        }
    }
}
