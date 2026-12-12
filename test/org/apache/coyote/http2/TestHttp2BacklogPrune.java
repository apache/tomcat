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
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.LifecycleException;
import org.apache.catalina.startup.Tomcat;
import org.apache.coyote.Adapter;
import org.apache.coyote.Request;
import org.apache.coyote.http11.upgrade.InternalHttpUpgradeHandler;
import org.apache.tomcat.util.net.SocketWrapperBase;

/*
 * A stream that is waiting in the backlog for connection flow control window and is then reset must be removed from the
 * backlog (and its request removed from the backlog size) even if the closed stream has already been pruned from the
 * stream map when the stream is replaced. Otherwise the stream, and everything it references, is retained until the
 * connection closes.
 *
 * The stream is replaced by the thread processing the stream once it has noticed the reset whereas pruning is triggered
 * by the connection thread when new streams are created. Which happens first depends on thread scheduling. The test
 * handlers hold the processing thread back until the streams have been pruned so that the order is deterministic.
 *
 * The test uses the default overhead settings and the default limit on concurrent streams. Valid requests reduce the
 * overhead count so the overhead protection does not prevent a client doing this.
 */
public class TestHttp2BacklogPrune extends Http2TestBase {

    private static final int MAX_CONCURRENT_STREAMS = 100;
    private static final int BODY_SIZE = 1024;
    // Streams 5 to 19 (odd) wait on the backlog and are then reset
    private static final int FIRST_BACKLOG_STREAM = 5;
    private static final int LAST_BACKLOG_STREAM = 19;
    private static final int BACKLOG_STREAMS = 8;
    /*
     * Pruning only removes streams once there are more than 5 * MAX_CONCURRENT_STREAMS and only runs when every tenth
     * stream is created. Streams 3 and 5 to 19 are 9 streams so, with this many requests before the final one, the final
     * request is the 520th stream and triggers the prune.
     */
    private static final int EMPTY_REQUESTS = 510;

    private static volatile Http2UpgradeHandler handler;
    private static volatile CountDownLatch release;
    private static volatile CountDownLatch replaced;


    @Test
    public void testResetBacklogStreamsPrunedBeforeReplaced() throws Exception {
        handler = null;
        // Streams 5 to 19 are held back when they are replaced
        release = new CountDownLatch(1);
        replaced = new CountDownLatch(BACKLOG_STREAMS);

        enableHttp2(MAX_CONCURRENT_STREAMS);
        configureAndStartWebApplication();
        openClientConnection();
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse(MAX_CONCURRENT_STREAMS);

        // Stream 3 uses the whole connection window
        sendBodyRequest(3, (int) handler.getWindowSize());
        while (!output.getTrace().contains("3-EndOfStream")) {
            parser.readFrame();
        }
        Assert.assertEquals(0, handler.getWindowSize());

        // The other streams have to wait in the backlog for an allocation
        for (int i = FIRST_BACKLOG_STREAM; i <= LAST_BACKLOG_STREAM; i += 2) {
            sendBodyRequest(i, BODY_SIZE);
        }
        waitFor("streams in the backlog", () -> {
            for (int i = FIRST_BACKLOG_STREAM; i <= LAST_BACKLOG_STREAM; i += 2) {
                if (!isInBacklog(i)) {
                    return false;
                }
            }
            return true;
        });
        Assert.assertEquals(BACKLOG_STREAMS, getBackLogStreams().size());
        Assert.assertEquals((long) BACKLOG_STREAMS * BODY_SIZE, getBackLogSize());

        // Open enough streams for the next stream to trigger pruning
        for (int i = 0; i < EMPTY_REQUESTS; i++) {
            int streamId = LAST_BACKLOG_STREAM + 2 + i * 2;
            sendGetRequest(streamId, "/empty");
            output.clearTrace();
            while (!output.getTrace().contains(streamId + "-EndOfStream")) {
                parser.readFrame();
            }
        }

        // Reset the streams on the backlog and, straight afterwards, create the stream that triggers pruning
        for (int i = FIRST_BACKLOG_STREAM; i <= LAST_BACKLOG_STREAM; i += 2) {
            sendRst(i, Http2Error.CANCEL.getCode());
        }
        sendGetRequest(LAST_BACKLOG_STREAM + 2 + EMPTY_REQUESTS * 2, "/empty");

        // Make sure the test is testing what it is meant to test. The reset streams must have been pruned.
        waitFor("reset streams pruned", () -> {
            for (int i = FIRST_BACKLOG_STREAM; i <= LAST_BACKLOG_STREAM; i += 2) {
                if (handler.getStream(i) != null) {
                    return false;
                }
            }
            return true;
        });

        // Allow the processing threads to replace the streams (which have already been pruned)
        release.countDown();
        Assert.assertTrue("Reset streams were not replaced", replaced.await(10, TimeUnit.SECONDS));

        Assert.assertEquals("Reset streams remain on the backlog", 0, getBackLogStreams().size());
        Assert.assertEquals("Reset streams still have a request in the backlog size", 0, getBackLogSize());
    }


    private static boolean isInBacklog(int streamId) {
        Stream stream = handler.getStream(streamId);
        return stream != null && stream.getConnectionAllocationRequested() > 0;
    }


    private static Set<?> getBackLogStreams() throws Exception {
        Field field = Http2UpgradeHandler.class.getDeclaredField("backLogStreams");
        field.setAccessible(true);
        handler.windowAllocationLock.lock();
        try {
            // Copy so the set is not used without the lock
            return Set.copyOf((Set<?>) field.get(handler));
        } finally {
            handler.windowAllocationLock.unlock();
        }
    }


    private static long getBackLogSize() throws Exception {
        Field field = Http2UpgradeHandler.class.getDeclaredField("backLogSize");
        field.setAccessible(true);
        handler.windowAllocationLock.lock();
        try {
            return field.getLong(handler);
        } finally {
            handler.windowAllocationLock.unlock();
        }
    }


    private interface Condition {
        boolean check() throws Exception;
    }


    private static void waitFor(String description, Condition condition) throws Exception {
        long end = System.nanoTime() + 10_000_000_000L;
        while (System.nanoTime() < end) {
            if (condition.check()) {
                return;
            }
            Thread.sleep(50);
        }
        Assert.fail("Timed out waiting for " + description);
    }


    private void sendBodyRequest(int streamId, int size) throws IOException {
        sendGetRequest(streamId, "/body?size=" + size);
    }


    private void sendGetRequest(int streamId, String path) throws IOException {
        byte[] frameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);
        buildGetRequest(frameHeader, headersPayload, null, streamId, path);
        writeFrame(frameHeader, headersPayload);
    }


    @Override
    protected Http2Protocol createHttp2Protocol() {
        return new HoldReplaceProtocol();
    }


    @Override
    protected void configureAndStartWebApplication() throws LifecycleException {
        Context ctxt = getProgrammaticRootContext();
        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");
        Tomcat.addServlet(ctxt, "body", new BodyServlet());
        ctxt.addServletMapping("/body", "body");
        // The new streams don't need any connection window
        Tomcat.addServlet(ctxt, "empty", new NoContentServlet());
        ctxt.addServletMapping("/empty", "empty");
        getTomcatInstance().start();
    }


    private static class BodyServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            resp.setContentType("application/octet-stream");
            OutputStream os = resp.getOutputStream();
            os.write(new byte[Integer.parseInt(req.getParameter("size"))]);
            os.flush();
        }
    }


    private static class HoldReplaceProtocol extends UpgradableHttp2Protocol {

        @Override
        public InternalHttpUpgradeHandler getInternalUpgradeHandler(SocketWrapperBase<?> socketWrapper,
                Adapter adapter, Request coyoteRequest) {
            Http2UpgradeHandler result = socketWrapper.hasAsyncIO() ?
                    new HoldReplaceAsyncHandler(this, adapter, coyoteRequest, socketWrapper) :
                    new HoldReplaceHandler(this, adapter, coyoteRequest, socketWrapper);
            handler = result;
            return result;
        }
    }


    private static boolean isBacklogStream(int id) {
        return id >= FIRST_BACKLOG_STREAM && id <= LAST_BACKLOG_STREAM;
    }


    private static void holdReplace(AbstractNonZeroStream original) {
        if (isBacklogStream(original.getIdAsInt())) {
            try {
                Assert.assertTrue("Reset streams were not pruned", release.await(10, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }


    private static void afterReplace(AbstractNonZeroStream original) {
        if (isBacklogStream(original.getIdAsInt())) {
            replaced.countDown();
        }
    }


    private static class HoldReplaceHandler extends Http2UpgradeHandler {

        HoldReplaceHandler(Http2Protocol protocol, Adapter adapter, Request coyoteRequest,
                SocketWrapperBase<?> socketWrapper) {
            super(protocol, adapter, coyoteRequest, socketWrapper);
        }

        @Override
        void replaceStream(AbstractNonZeroStream original, AbstractNonZeroStream replacement) {
            holdReplace(original);
            super.replaceStream(original, replacement);
            afterReplace(original);
        }
    }


    private static class HoldReplaceAsyncHandler extends Http2AsyncUpgradeHandler {

        HoldReplaceAsyncHandler(Http2Protocol protocol, Adapter adapter, Request coyoteRequest,
                SocketWrapperBase<?> socketWrapper) {
            super(protocol, adapter, coyoteRequest, socketWrapper);
        }

        @Override
        void replaceStream(AbstractNonZeroStream original, AbstractNonZeroStream replacement) {
            holdReplace(original);
            super.replaceStream(original, replacement);
            afterReplace(original);
        }
    }
}
