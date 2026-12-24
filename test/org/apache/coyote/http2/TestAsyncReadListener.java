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

package org.apache.coyote.http2;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.LifecycleException;
import org.apache.catalina.ThreadBindingListener;
import org.apache.catalina.Wrapper;
import org.apache.catalina.core.StandardThreadExecutor;
import org.apache.catalina.startup.Tomcat;

public class TestAsyncReadListener extends Http2TestBase {

    private AsyncServlet asyncServlet;
    private CountingServlet countingServlet;
    private CountingExecutor executor;

    @Before
    public void before() {
        asyncServlet = new AsyncServlet();
        countingServlet = new CountingServlet();
        executor = new CountingExecutor();
        executor.setName("countingExecutor");
    }


    @Test
    public void testEmptyWindowDefaultReadTimeout() throws Exception {
        doTestEmptyWindowMaximumTimeout(false);
    }


    @Test
    public void testEmptyWindowMaximumReadTimeout() throws Exception {
        doTestEmptyWindowMaximumTimeout(true);
    }


    public void doTestEmptyWindowMaximumTimeout(boolean useMaxReadTimeout) throws Exception {
        http2Connect();

        if (useMaxReadTimeout) {
            http2Protocol.setStreamReadTimeout(Integer.MAX_VALUE);
            http2Protocol.setReadTimeout(Integer.MAX_VALUE);
        }

        byte[] headersFrameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);
        byte[] dataFrameHeader = new byte[9];
        ByteBuffer dataPayload = ByteBuffer.allocate(256);
        byte[] trailerFrameHeader = new byte[9];
        ByteBuffer trailerPayload = ByteBuffer.allocate(256);


        buildPostRequest(headersFrameHeader, headersPayload, false, null, -1, "/async", dataFrameHeader, dataPayload,
                null, true, 3);
        buildTrailerHeaders(trailerFrameHeader, trailerPayload, 3);

        synchronized (asyncServlet) {
            // Write the headers
            writeFrame(headersFrameHeader, headersPayload);
            asyncServlet.wait(4000);
            s.close();
            asyncServlet.wait(4000);
        }
        Assert.assertNotNull(asyncServlet.t);
    }

    /*
     * An empty DATA frame leaves nothing to read so it must not trigger a call to ReadListener.onDataAvailable().
     */
    @Test
    public void testEmptyDataFrame() throws Exception {
        http2Connect();
        s.setSoTimeout(5000);

        byte[] headersFrameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);
        byte[] dataFrameHeader = new byte[9];
        ByteBuffer dataPayload = ByteBuffer.allocate(128);

        buildPostRequest(headersFrameHeader, headersPayload, false, null, -1, "/count", dataFrameHeader, dataPayload,
                null, false, 3);
        writeFrame(headersFrameHeader, headersPayload);
        awaitListenerWaiting();
        int streamExecutions = executor.streamExecutions.get();

        // An empty DATA frame without END_STREAM is valid
        sendData(3, new byte[0]);
        /*
         * Frames are processed in order and a dispatch is passed to the executor while the frame that triggers it is
         * processed. The response to a ping therefore shows that any dispatch for the empty frame has reached the
         * executor. Checking the executor rather than the listener means a dispatch is seen even if it has not run
         * yet. One that runs after the body arrives would read the body and look like the call made for the body.
         */
        sendPing();
        while (!output.getTrace().contains("0-Ping-Ack")) {
            parser.readFrame();
        }
        Assert.assertEquals("Read dispatched for an empty DATA frame", streamExecutions,
                executor.streamExecutions.get());
        Assert.assertEquals("onDataAvailable() called for an empty DATA frame", 0, countingServlet.calls.get());

        writeFrame(dataFrameHeader, dataPayload);

        while (!output.getTrace().contains("3-EndOfStream") && !output.getTrace().contains("3-RST")) {
            parser.readFrame();
        }

        String trace = output.getTrace();
        Assert.assertTrue(trace, trace.contains("3-Header-[:status]-[200]"));
        Assert.assertEquals("onDataAvailable() called with nothing to read", 0, countingServlet.notReadyCalls.get());
        Assert.assertEquals(128, countingServlet.bytesRead.get());
    }


    /*
     * Request trailers end the stream without a DATA frame. A ReadListener that is waiting for data must be notified
     * that all the data has been read.
     */
    @Test
    public void testTrailersEndStream() throws Exception {
        doTestTrailersEndStream(false);
    }


    @Test
    public void testTrailersEndStreamAfterEmptyDataFrame() throws Exception {
        doTestTrailersEndStream(true);
    }


    private void doTestTrailersEndStream(boolean emptyDataFrame) throws Exception {
        http2Connect();
        s.setSoTimeout(10000);

        byte[] headersFrameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);
        byte[] dataFrameHeader = new byte[9];
        ByteBuffer dataPayload = ByteBuffer.allocate(128);
        byte[] trailerFrameHeader = new byte[9];
        ByteBuffer trailerPayload = ByteBuffer.allocate(256);

        buildPostRequest(headersFrameHeader, headersPayload, false, null, -1, "/count", dataFrameHeader, dataPayload,
                null, true, 3);
        buildTrailerHeaders(trailerFrameHeader, trailerPayload, 3);

        writeFrame(headersFrameHeader, headersPayload);
        awaitListenerWaiting();
        writeFrame(dataFrameHeader, dataPayload);
        /*
         * The listener must have read the body and the dispatch that called it must have ended before the trailers
         * are sent. If not, that dispatch can see the end of the stream, either in the listener or in the check the
         * container makes when the listener returns, and the test does not depend on a read being dispatched for the
         * trailers.
         */
        awaitListenerWaiting();
        Assert.assertEquals(128, countingServlet.bytesRead.get());
        if (emptyDataFrame) {
            sendData(3, new byte[0]);
        }
        writeFrame(trailerFrameHeader, trailerPayload);

        while (!output.getTrace().contains("3-EndOfStream") && !output.getTrace().contains("3-RST")) {
            parser.readFrame();
        }

        String trace = output.getTrace();
        Assert.assertFalse(trace, trace.contains("3-RST"));
        Assert.assertTrue(trace, trace.contains("3-Header-[:status]-[200]"));
        Assert.assertEquals(128, countingServlet.bytesRead.get());
    }


    /*
     * A ReadListener set on a non-container thread after service() has returned must be notified that all the data
     * has been read when the request has no body.
     */
    @Test
    public void testListenerSetOnNonContainerThreadNoBody() throws Exception {
        doTestListenerSetOnNonContainerThreadNoBody("/start");
    }


    @Test
    public void testListenerSetOnNonContainerThreadNoBodyNoPause() throws Exception {
        doTestListenerSetOnNonContainerThreadNoBody("/startnopause");
    }


    private void doTestListenerSetOnNonContainerThreadNoBody(String path) throws Exception {
        http2Connect();
        s.setSoTimeout(10000);

        byte[] frameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);
        buildGetRequest(frameHeader, headersPayload, null, 3, path);
        writeFrame(frameHeader, headersPayload);

        while (!output.getTrace().contains("3-EndOfStream") && !output.getTrace().contains("3-RST")) {
            parser.readFrame();
        }

        String trace = output.getTrace();
        Assert.assertTrue(trace, trace.contains("3-Header-[:status]-[204]"));
    }


    private void awaitListenerWaiting() throws InterruptedException {
        Assert.assertTrue("The listener is not waiting for data",
                countingServlet.waiting.tryAcquire(10, TimeUnit.SECONDS));
    }


    @Override
    protected void configureAndStartWebApplication() throws LifecycleException {
        Tomcat tomcat = getTomcatInstance();

        Context ctxt = getProgrammaticRootContext();
        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");
        Wrapper w = Tomcat.addServlet(ctxt, "async", asyncServlet);
        w.setAsyncSupported(true);
        ctxt.addServletMapping("/async", "async");
        w = Tomcat.addServlet(ctxt, "count", countingServlet);
        w.setAsyncSupported(true);
        ctxt.addServletMapping("/count", "count");
        ctxt.setThreadBindingListener(countingServlet);
        w = Tomcat.addServlet(ctxt, "start", new ListenerOnStartServlet(true));
        w.setAsyncSupported(true);
        ctxt.addServletMapping("/start", "start");
        w = Tomcat.addServlet(ctxt, "startnopause", new ListenerOnStartServlet(false));
        w.setAsyncSupported(true);
        ctxt.addServletMapping("/startnopause", "startnopause");
        tomcat.getService().addExecutor(executor);
        tomcat.getConnector().getProtocolHandler().setExecutor(executor);
        tomcat.start();
    }

    public static class AsyncServlet extends HttpServlet {
        private static final long serialVersionUID = 1L;
        private volatile Throwable t;
        @Override
        protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            final AsyncContext asyncContext = req.startAsync();
            asyncContext.getRequest().getInputStream().setReadListener(new ReadListener() {
                @Override
                public void onDataAvailable() throws IOException {
                    System.out.println("RL-onDataAvailable");
                    synchronized (AsyncServlet.this) {
                        AsyncServlet.this.notifyAll();
                    }
                }

                @Override
                public void onAllDataRead() throws IOException {
                    System.out.println("RL-onAllDataRead");
                }

                @Override
                public void onError(Throwable throwable) {
                    System.out.println("RL-onError ");
                    System.out.println(throwable);
                    synchronized (AsyncServlet.this) {
                        t = throwable;
                        AsyncServlet.this.notifyAll();
                        asyncContext.complete();
                    }
                }
            });
            System.out.println("setReadListener");
            asyncContext.addListener(new AsyncListener() {

                @Override
                public void onComplete(AsyncEvent event) throws IOException {
                    System.out.println("AL-onComplete");
                }

                @Override
                public void onTimeout(AsyncEvent event) throws IOException {
                    System.out.println("AL-onTimeout");
                }

                @Override
                public void onError(AsyncEvent event) throws IOException {
                    System.out.println("AL-onError");
                }

                @Override
                public void onStartAsync(AsyncEvent event) throws IOException {
                    System.out.println("AL-onStartAsync");
                }
            });
            System.out.println("setAsyncListener");
        }
    }


    /*
     * Sets the ReadListener on a non-container thread, optionally once service() has returned.
     */
    public static class ListenerOnStartServlet extends HttpServlet {
        private static final long serialVersionUID = 1L;

        private final boolean pause;

        public ListenerOnStartServlet(boolean pause) {
            this.pause = pause;
        }

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            final AsyncContext asyncContext = req.startAsync();
            // Fail fast with an error response if onAllDataRead() is not called
            asyncContext.setTimeout(5000);
            final ServletInputStream in = req.getInputStream();
            asyncContext.start(() -> {
                if (pause) {
                    try {
                        Thread.sleep(500);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                in.setReadListener(new ReadListener() {
                    @Override
                    public void onDataAvailable() throws IOException {
                        // NO-OP
                    }

                    @Override
                    public void onAllDataRead() throws IOException {
                        resp.setStatus(HttpServletResponse.SC_NO_CONTENT);
                        asyncContext.complete();
                    }

                    @Override
                    public void onError(Throwable throwable) {
                        asyncContext.complete();
                    }
                });
            });
        }
    }


    /*
     * Counts the stream processing passed to the executor: the initial processing of each stream and every dispatch
     * that follows.
     */
    private static class CountingExecutor extends StandardThreadExecutor {
        private final AtomicInteger streamExecutions = new AtomicInteger();

        @Override
        public void execute(Runnable command) {
            if (command instanceof StreamRunnable) {
                streamExecutions.incrementAndGet();
            }
            super.execute(command);
        }
    }


    /*
     * Reads the request body with a ReadListener and counts the calls to onDataAvailable(), those made with nothing
     * to read and the bytes read. A permit is released each time the listener is left waiting for data: isReady() has
     * returned false so the container has to call the listener again.
     *
     * When the listener is left waiting by a call to onDataAvailable(), the permit is not released until the container
     * has finished with that call. The container checks for the end of the request body after the listener returns
     * and unbinds the thread from the web application after that check, so the permit is released by unbind().
     */
    public static class CountingServlet extends HttpServlet implements ThreadBindingListener {
        private static final long serialVersionUID = 1L;
        private final AtomicInteger calls = new AtomicInteger();
        private final AtomicInteger notReadyCalls = new AtomicInteger();
        private final AtomicInteger bytesRead = new AtomicInteger();
        private final Semaphore waiting = new Semaphore(0);
        private volatile Thread waitingAfterDispatch;

        @Override
        protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            final AsyncContext asyncContext = req.startAsync();
            final ServletInputStream in = req.getInputStream();
            in.setReadListener(new ReadListener() {
                @Override
                public void onDataAvailable() throws IOException {
                    calls.incrementAndGet();
                    if (!in.isReady()) {
                        notReadyCalls.incrementAndGet();
                        waitingAfterDispatch = Thread.currentThread();
                        return;
                    }
                    byte[] buf = new byte[1024];
                    do {
                        int read = in.read(buf);
                        if (read < 0) {
                            return;
                        }
                        bytesRead.addAndGet(read);
                    } while (in.isReady());
                    waitingAfterDispatch = Thread.currentThread();
                }

                @Override
                public void onAllDataRead() throws IOException {
                    resp.setStatus(HttpServletResponse.SC_OK);
                    asyncContext.complete();
                }

                @Override
                public void onError(Throwable throwable) {
                    asyncContext.complete();
                }
            });
            // The request has no body yet so setting the listener leaves it waiting
            waiting.release();
        }

        @Override
        public void bind() {
            // NO-OP
        }

        @Override
        public void unbind() {
            if (waitingAfterDispatch == Thread.currentThread()) {
                waitingAfterDispatch = null;
                waiting.release();
            }
        }
    }
}
