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

import java.io.CharArrayWriter;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runners.Parameterized.Parameters;

import org.apache.catalina.Context;
import org.apache.catalina.Globals;
import org.apache.catalina.Wrapper;
import org.apache.catalina.servlets.DefaultServlet;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.valves.AbstractAccessLogValve;
import org.apache.tomcat.util.http.Method;
import org.apache.tomcat.util.net.SocketEvent;

/**
 * Tests for failures during HTTP/2 sendfile writes. Sendfile is only used with asynchronous IO so the tests only run
 * with asynchronous IO enabled.
 */
public class TestHttp2Sendfile extends Http2TestBase {

    // Large enough that it can't be buffered by the OS socket buffers (loopback)
    private static final long FILE_SIZE = 64L * 1024 * 1024;

    // Only used by the test that relies on the write timeout firing
    private static final long WRITE_TIMEOUT = 2000;
    // Used by every other test so that the write timeout can't fire while the test waits for a condition
    private static final long LONG_WRITE_TIMEOUT = 30000;
    // The maximum time to wait for any condition
    private static final long WAIT_LIMIT = 10000;
    // The number of consecutive 10ms samples for which there must be no progress for a write to be considered stalled
    private static final int STALL_SAMPLES = 20;
    private static final long KEEP_ALIVE_TIMEOUT = 30000;

    /*
     * Sendfile is only used with asynchronous IO so only generate the parameter sets that use it. This hides
     * Http2TestBase.data().
     */
    @Parameters(name = "{index}: loop [{0}], useAsyncIO[{1}]")
    public static Collection<Object[]> data() {
        List<Object[]> result = new ArrayList<>();
        for (Object[] base : Http2TestBase.data()) {
            if (((Boolean) base[1]).booleanValue()) {
                result.add(base);
            }
        }
        return result;
    }

    private File file;
    private String sendfilePath = "/sendfile";
    private volatile Http2UpgradeHandler handler;


    @Before
    public void createFile() throws IOException {
        file = File.createTempFile("tomcat-http2-sendfile", ".bin", getTemporaryDirectory());
        file.deleteOnExit();
        try (RandomAccessFile raf = new RandomAccessFile(file, "rw")) {
            raf.setLength(FILE_SIZE);
        }
    }


    @After
    public void deleteFile() {
        if (file != null && !file.delete()) {
            file.deleteOnExit();
        }
    }


    @Override
    protected Http2Protocol createHttp2Protocol() {
        return new UpgradableHttp2Protocol() {
            @Override
            public org.apache.coyote.http11.upgrade.InternalHttpUpgradeHandler getInternalUpgradeHandler(
                    org.apache.tomcat.util.net.SocketWrapperBase<?> socketWrapper, org.apache.coyote.Adapter adapter,
                    org.apache.coyote.Request coyoteRequest) {
                org.apache.coyote.http11.upgrade.InternalHttpUpgradeHandler result =
                        super.getInternalUpgradeHandler(socketWrapper, adapter, coyoteRequest);
                handler = (Http2UpgradeHandler) result;
                return result;
            }
        };
    }


    /*
     * A response written with sendfile must be cleaned up (the processor, request and response recycled) once it has
     * been written, the same as any other response.
     */
    @Test
    public void testSendfileResponseCleanedUp() throws Exception {
        doCleanUpTest("/sendfile", 20);
    }


    /*
     * As above but the response is completed, and sendfile used, as part of an asynchronous dispatch rather than in
     * service().
     */
    @Test
    public void testAsyncSendfileResponseCleanedUp() throws Exception {
        doCleanUpTest("/asyncsendfile", 20);
    }


    /*
     * As above but the response is completed, and sendfile used, while processing an asynchronous timeout event.
     */
    @Test
    public void testAsyncTimeoutSendfileResponseCleanedUp() throws Exception {
        doCleanUpTest("/asynctimeoutsendfile", 5);
    }


    /*
     * Control for the test above. A response that does not use sendfile.
     */
    @Test
    public void testNonSendfileResponseCleanedUp() throws Exception {
        doCleanUpTest("/simple", 20);
    }


    private void doCleanUpTest(String path, int requests) throws Exception {
        // Small file. Sendfile is used for any file the servlet chooses to send this way.
        try (RandomAccessFile raf = new RandomAccessFile(file, "rw")) {
            raf.setLength(100 * 1024);
        }
        enableHttp2(200, false, 30000, 30000, KEEP_ALIVE_TIMEOUT, 30000, 30000);

        Tomcat tomcat = getTomcatInstance();
        Context ctxt = getProgrammaticRootContext();
        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");
        Tomcat.addServlet(ctxt, "sendfile", new SendfileServlet(file));
        ctxt.addServletMapping("/sendfile", "sendfile");
        Wrapper asyncWrapper =
                Tomcat.addServlet(ctxt, "asyncsendfile", new AsyncSendfileServlet(file));
        asyncWrapper.setAsyncSupported(true);
        ctxt.addServletMapping("/asyncsendfile", "asyncsendfile");
        Wrapper asyncTimeoutWrapper =
                Tomcat.addServlet(ctxt, "asynctimeoutsendfile", new AsyncTimeoutSendfileServlet(file));
        asyncTimeoutWrapper.setAsyncSupported(true);
        ctxt.addServletMapping("/asynctimeoutsendfile", "asynctimeoutsendfile");
        /*
         * The access log is written once the adapter has finished with the request and response. If the request was
         * recycled before then, the URI is empty.
         */
        CharArrayWriter accessLog = new CharArrayWriter();
        AbstractAccessLogValve valve = new AbstractAccessLogValve() {
            @Override
            public void log(CharArrayWriter message) {
                synchronized (accessLog) {
                    accessLog.append(message.toString());
                }
            }
        };
        valve.setPattern("%U|");
        tomcat.getHost().getPipeline().addValve(valve);
        tomcat.start();

        openClientConnection();
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse();
        // Plenty of window for every response
        sendWindowUpdate(0, 10 * 1024 * 1024);
        output.setTraceBody(false);

        List<Stream> streams = new ArrayList<>();
        for (int i = 0; i < requests; i++) {
            int streamId = 3 + 2 * i;
            byte[] frameHeader = new byte[9];
            ByteBuffer headersPayload = ByteBuffer.allocate(128);
            buildGetRequest(frameHeader, headersPayload, null, streamId, path);
            writeFrame(frameHeader, headersPayload);
            // Stream window is the default (65535) so the 100KiB file needs stream window updates
            long end = System.currentTimeMillis() + 15000;
            Stream stream = null;
            while (!output.getTrace().contains(streamId + "-EndOfStream") && System.currentTimeMillis() < end) {
                parser.readFrame();
                if (stream == null) {
                    // Keep a reference. The handler stops returning the stream once it has been closed.
                    stream = handler.getStream(streamId);
                }
                if (output.getTrace().contains(streamId + "-Body-")) {
                    sendWindowUpdate(streamId, 1024 * 1024);
                }
            }
            Assert.assertTrue(output.getTrace(), output.getTrace().contains(streamId + "-EndOfStream"));
            if (stream == null) {
                // A small response that does not use sendfile can complete, and the stream be closed, before it is
                // possible to obtain the stream. The control is only meaningful for the streams that are obtained.
                Assert.assertFalse("Sendfile stream not found", "/sendfile".equals(path));
            } else {
                streams.add(stream);
            }
        }

        Assert.assertEquals("Streams that were not recycled", 0, countNotRecycled(streams));

        // Includes the two entries for the upgrade request and its response, which are for /simple
        String expectedEntry = path + "|";
        waitFor("Not all of the requests were logged", () -> {
            synchronized (accessLog) {
                return accessLog.toString().split("\\|", -1).length - 1 >= requests + 2;
            }
        });
        String logged;
        synchronized (accessLog) {
            logged = accessLog.toString();
        }
        Assert.assertEquals(logged, requests + 2, logged.split("\\|", -1).length - 1);
        Assert.assertFalse(logged, logged.startsWith("|") || logged.contains("||"));
        Assert.assertTrue(logged, logged.contains(expectedEntry));
    }


    /*
     * A completed sendfile response must perform the same stream clean-up as a response written through the normal
     * path. Small range requests of a large file still use sendfile, so the stream must be closed once the response
     * completes.
     */
    @Test
    public void testCompletedRangeSendfileRecyclesStreams() throws Exception {
        enableHttp2(200, false, 60000, 60000, 60000, 60000, 60000);

        Tomcat tomcat = getTomcatInstance();
        Context ctxt = tomcat.addContext("", file.getParentFile().getAbsolutePath());
        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");
        Tomcat.addServlet(ctxt, "default", new DefaultServlet());
        ctxt.addServletMapping("/*", "default");
        tomcat.start();

        openClientConnection();
        s.setSoTimeout(60000);
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse();

        for (int i = 0; i < 100; i++) {
            int streamId = 3 + i * 2;
            byte[] frameHeader = new byte[9];
            ByteBuffer headersPayload = ByteBuffer.allocate(256);
            List<Header> headers = new ArrayList<>(5);
            headers.add(new Header(":method", Method.GET));
            headers.add(new Header(":scheme", "http"));
            headers.add(new Header(":path", "/" + file.getName()));
            headers.add(new Header(":authority", "localhost:" + getPort()));
            headers.add(new Header("range", "bytes=0-49"));
            buildGetRequest(frameHeader, headersPayload, null, headers, streamId);
            output.clearTrace();
            output.setTraceBody(false);
            writeFrame(frameHeader, headersPayload);

            boolean ended = false;
            int frames = 0;
            StringBuilder trace = new StringBuilder();
            while (!ended && frames++ < 100) {
                output.clearTrace();
                parser.readFrame();
                trace.append(output.getTrace());
                ended = output.getTrace().contains(streamId + "-EndOfStream") ||
                        output.getTrace().contains(streamId + "-RST");
            }
            Assert.assertTrue(trace.toString(), trace.toString().contains(streamId + "-EndOfStream"));
        }

        Assert.assertNotNull(handler);

        // Allow any asynchronous completion callbacks to finish. The handler only returns streams that have not been
        // closed.
        waitFor("Completed sendfile responses are not recycled: 100 range requests completed (END_STREAM received) " +
                "but some of their Streams are still held in the connection's stream map", () -> {
                    for (int i = 0; i < 100; i++) {
                        if (handler.getStream(3 + i * 2) != null) {
                            return false;
                        }
                    }
                    return true;
                });
    }


    /*
     * A sendfile write for a file much larger than the socket buffers can't complete in-line. The completion is
     * processed by a different thread to the one that processed the request and that thread must clean up the stream.
     */
    @Test
    public void testSendfileCompletedByOtherThreadCleanedUp() throws Exception {
        doCompletedByOtherThreadTest("/sendfile", true);
    }


    /*
     * As above but the response is completed, and sendfile used, while processing an asynchronous dispatch.
     */
    @Test
    public void testAsyncSendfileCompletedByOtherThreadCleanedUp() throws Exception {
        doCompletedByOtherThreadTest("/asyncsendfile", true);
    }


    /*
     * As above but the response is completed, and sendfile used, while processing an asynchronous timeout. The request
     * and response must not be returned to the pool for re-use after a timeout, since application code may still hold
     * them. That must still be the case when the clean-up is deferred until the sendfile write has finished.
     */
    @Test
    public void testAsyncTimeoutSendfileCompletedByOtherThreadNotPooled() throws Exception {
        doCompletedByOtherThreadTest("/asynctimeoutsendfile", false);
    }


    private void doCompletedByOtherThreadTest(String path, boolean expectPooled) throws Exception {
        sendfilePath = path;
        // Allow the entire file to be sent without any further window updates from the client
        startAndSendSendfileRequest(Integer.MAX_VALUE - 65535, 30000);
        output.setTraceBody(false);

        // Don't read anything until the write is pending. The file is much larger than the socket buffers so it can't
        // be completed in-line. The write is then completed by a different thread to the one that processed the
        // request.
        Stream stream = awaitStream(3);
        awaitSendfilePending(stream);

        int frames = 0;
        boolean ended = false;
        while (!ended && frames++ < 10000) {
            output.clearTrace();
            parser.readFrame();
            ended = output.getTrace().contains("3-EndOfStream");
        }
        Assert.assertTrue("Response not completed", ended);
        Assert.assertEquals("Stream that was not recycled", 0, countNotRecycled(Collections.singletonList(stream)));

        // The pool is last in, first out so the request and response, if they were returned, are next out
        if (expectPooled) {
            Assert.assertSame("The request was not returned to the pool", stream.getCoyoteRequest(),
                    http2Protocol.popRequestAndResponse());
        } else {
            Assert.assertNotSame("The request was returned to the pool", stream.getCoyoteRequest(),
                    http2Protocol.popRequestAndResponse());
        }

        // Stream 1 (the upgrade request) and stream 3. Each must be counted exactly once.
        Assert.assertEquals("Each request must be counted once", 2, http2Protocol.getGlobal().getRequestCount());
    }


    /*
     * The client resets the stream while an asynchronous sendfile write is pending (the client has stopped reading so
     * the write can't complete). The pending write still uses the request and response so the stream must not be
     * recycled, and the request and response must not be returned to the pool for re-use by another stream, until the
     * write has finished.
     */
    @Test
    public void testSendfileResetDefersRecycleUntilWriteFinishes() throws Exception {
        startAndSendSendfileRequest(Integer.MAX_VALUE - 65535, 30000);

        // Read the headers and a few data frames so we know sendfile is under way
        for (int i = 0; i < 5; i++) {
            output.clearTrace();
            parser.readFrame();
        }
        Stream stream = awaitStream(3);

        // Stop reading. The sendfile write is pending (the file is much larger than the socket buffers) and, once the
        // buffers are full, stalled. Then reset the stream.
        StreamProcessor processor = awaitSendfileStalled(stream);
        sendRst(3, Http2Error.CANCEL.getCode());

        /*
         * The reset is processed in one of two orders, both of which are valid. Usually the event for the reset is
         * processed while the write is still pending and the clean-up is deferred until the write finishes. If the
         * write that is in progress completes first it finds that the stream has been reset, abandons the operation and
         * performs the clean-up itself. In that case there is nothing left to defer.
         */
        waitFor("The reset was not processed", () -> processor.isSendfileCleanupDeferred() || stream.isRecycled());
        if (processor.isSendfileCleanupDeferred()) {
            assertNotRecycledWhileWritePending(stream, processor);
        }

        // Read again so that the pending write finishes
        readUntil("The write did not finish", stream::isRecycleComplete);
        Assert.assertNull("The stream was recycled but not closed", handler.getStream(3));
        // Control for testSendfileWriteTimeoutClosesConnection(). A write that was cancelled, not failed, is returned to
        // the pool. The pool is last in, first out.
        Assert.assertSame("The request was not returned to the pool", stream.getCoyoteRequest(),
                http2Protocol.popRequestAndResponse());
    }


    /*
     * An event ends the processing of a request while the sendfile write is still pending and the stream is still
     * active (the client has not reset it and the response has not been written). The stream must not be closed, and
     * in particular no reset may be sent, before the response has been written. Once it has, the stream must be closed
     * as well as recycled, so the connection doesn't continue to hold a recycled stream.
     */
    @Test
    public void testEventWhileSendfilePendingClosesStreamAfterResponse() throws Exception {
        startAndSendSendfileRequest(Integer.MAX_VALUE - 65535, 30000);
        output.setTraceBody(false);

        // Read the headers and a few data frames so we know sendfile is under way
        for (int i = 0; i < 5; i++) {
            output.clearTrace();
            parser.readFrame();
        }
        Stream stream = awaitStream(3);

        // Stop reading. The sendfile write is pending.
        StreamProcessor processor = awaitSendfilePending(stream);
        Assert.assertTrue(stream.isActive());

        // Process an event that ends the processing of the request. This is a white box test. There is no event that
        // can be triggered from the client that does this while the stream is still active.
        processor.process(SocketEvent.ERROR);

        // The write is still pending so the stream must still be open, active and not recycled
        Assert.assertTrue(stream.isActive());
        Assert.assertTrue(processor.isSendfileCleanupDeferred());
        assertNotRecycledWhileWritePending(stream, processor);
        Assert.assertSame("The stream was closed while a sendfile write was pending", stream, handler.getStream(3));

        // Read the whole response. The stream must not be reset before it has been written.
        boolean ended = false;
        int frames = 0;
        while (!ended && frames++ < 10000) {
            output.clearTrace();
            parser.readFrame();
            Assert.assertFalse(output.getTrace(), output.getTrace().contains("3-RST"));
            ended = output.getTrace().contains("3-EndOfStream");
        }
        Assert.assertTrue("Response not completed", ended);

        // Once the response has been written the stream must be recycled and closed (replaced)
        Assert.assertEquals("Stream that was not recycled", 0, countNotRecycled(Collections.singletonList(stream)));
        Assert.assertNull("The stream was recycled but not closed", handler.getStream(3));
    }


    /*
     * The connection is closed while a sendfile write is pending (here by the client closing its end of the
     * connection). The pending write may never complete, or fail, because the socket has been closed so the clean-up
     * that is deferred until the write finishes must still be performed.
     */
    @Test
    public void testConnectionClosedWhileSendfilePendingCleansUp() throws Exception {
        startAndSendSendfileRequest(Integer.MAX_VALUE - 65535, 30000);

        // Read the headers and a few data frames so we know sendfile is under way
        for (int i = 0; i < 5; i++) {
            output.clearTrace();
            parser.readFrame();
        }
        Stream stream = awaitStream(3);

        // Stop reading. The sendfile write is pending.
        awaitSendfilePending(stream);

        // Close the connection from the client side
        s.close();

        Assert.assertEquals("Stream that was not recycled", 0, countNotRecycled(Collections.singletonList(stream)));
        Assert.assertEquals("Each request must be counted once", 2, http2Protocol.getGlobal().getRequestCount());
    }


    /*
     * As above but the server closes the connection (e.g. due to a connection error or a timeout). This cancels the
     * socket's registration with the poller so the pending write is never notified.
     */
    @Test
    public void testServerClosesConnectionWhileSendfilePendingCleansUp() throws Exception {
        startAndSendSendfileRequest(Integer.MAX_VALUE - 65535, 30000);

        // Read the headers and a few data frames so we know sendfile is under way
        for (int i = 0; i < 5; i++) {
            output.clearTrace();
            parser.readFrame();
        }
        Stream stream = awaitStream(3);

        // Stop reading. The sendfile write is pending.
        awaitSendfilePending(stream);

        handler.close();

        Assert.assertEquals("Stream that was not recycled", 0, countNotRecycled(Collections.singletonList(stream)));
        /*
         * Closing the connection resets the stream. If the write that is in progress completes, and finds that the stream
         * has been reset, before the clean-up is performed, it has finished with the request and response so they may
         * be returned to the pool. Otherwise a callback for the write may still be running so the request and response
         * must not be available for re-use by another stream, possibly on another connection. Either is valid but they
         * must not be returned to the pool more than once.
         */
        org.apache.coyote.Request request = stream.getCoyoteRequest();
        if (request == http2Protocol.popRequestAndResponse()) {
            Assert.assertNotSame("The request was returned to the pool more than once", request,
                    http2Protocol.popRequestAndResponse());
        }
        // Stream 1 (the upgrade request) and stream 3. The request must be counted even though the clean-up was
        // triggered by the connection being closed and not by the write finishing.
        Assert.assertEquals("Each request must be counted once", 2, http2Protocol.getGlobal().getRequestCount());
    }


    /*
     * The client resets the stream while a sendfile write is pending. The clean-up is deferred until the write
     * finishes. The server then closes the connection before it does. That cancels the socket's registration with the
     * poller so the write is never notified. The connection closing must trigger the deferred clean-up even though the
     * stream has already been reset (so the reset does not trigger another notification).
     */
    @Test
    public void testServerClosesConnectionAfterResetWhileSendfilePendingCleansUp() throws Exception {
        startAndSendSendfileRequest(Integer.MAX_VALUE - 65535, 30000);

        // Read the headers and a few data frames so we know sendfile is under way
        for (int i = 0; i < 5; i++) {
            output.clearTrace();
            parser.readFrame();
        }
        Stream stream = awaitStream(3);

        // Stop reading. The sendfile write stalls. Then reset the stream.
        StreamProcessor processor = awaitSendfileStalled(stream);
        sendRst(3, Http2Error.CANCEL.getCode());

        /*
         * The reset is processed in one of two orders, both of which are valid. Usually the event for the reset is
         * processed while the write is still pending and the clean-up is deferred until the write finishes. If the
         * write that is in progress completes first it finds that the stream has been reset, abandons the operation and
         * performs the clean-up itself.
         */
        waitFor("The reset was not processed", () -> processor.isSendfileCleanupDeferred() || stream.isRecycled());
        if (processor.isSendfileCleanupDeferred()) {
            assertNotRecycledWhileWritePending(stream, processor);
        }

        closeConnectionAndCheckCleanUp(stream);
    }


    /*
     * Once the write has finished the stream may be recycled at any time, so a stream that is seen to be recycled is
     * only a failure if the write is still pending afterwards. The write can only go from pending to finished so, if it
     * is pending after the stream was seen to be recycled, it was pending when the stream was recycled.
     */
    private void assertNotRecycledWhileWritePending(Stream stream, StreamProcessor processor) {
        if (stream.isRecycled()) {
            Assert.assertFalse("The stream was recycled while a sendfile write was pending",
                    processor.isSendfilePending());
        }
    }


    /*
     * Closes the connection once the reset has been processed and checks that the stream was cleaned up once. What
     * happens to the request and response depends on which of the two orders occurred.
     */
    private void closeConnectionAndCheckCleanUp(Stream stream) throws Exception {
        // Decide which order occurred before closing the connection. Once the stream is recycled, it can't change.
        boolean writeFinishedFirst = stream.isRecycled();
        if (writeFinishedFirst) {
            waitFor("The clean-up did not complete", stream::isRecycleComplete);
        }

        // Closing the connection must not clean up the stream again
        handler.close();

        Assert.assertEquals("Stream that was not recycled", 0, countNotRecycled(Collections.singletonList(stream)));
        org.apache.coyote.Request request = stream.getCoyoteRequest();
        if (writeFinishedFirst) {
            // The write finished first and the connection was still open so the request and response were re-used...
            Assert.assertSame("The request was not returned to the pool", request,
                    http2Protocol.popRequestAndResponse());
            // ...but only once
            Assert.assertNotSame("The request was returned to the pool more than once", request,
                    http2Protocol.popRequestAndResponse());
            Assert.assertEquals("Each request must be counted once", 2, http2Protocol.getGlobal().getRequestCount());
        } else {
            /*
             * The connection was closed while the write was pending. A callback for the write may still be running and
             * using the request and response so they must not be re-used.
             */
            Assert.assertNotSame("The request was returned to the pool", request,
                    http2Protocol.popRequestAndResponse());
        }
    }


    /*
     * Completing the response with sendfile writes the trailer fields. If the application's code that provides them
     * throws an exception, it must not leave the stream, and its request and response, waiting for a write that has
     * finished.
     */
    @Test
    public void testTrailerSupplierFailureAfterSendfileCleansUp() throws Exception {
        sendfilePath = "/trailersendfile";
        startAndSendSendfileRequest(Integer.MAX_VALUE - 65535, 30000);
        output.setTraceBody(false);
        // The client must be told, one way or another, that the response has failed rather than waiting
        s.setSoTimeout(10000);

        Stream stream = null;
        int frames = 0;
        boolean ended = false;
        try {
            while (!ended && frames++ < 10000) {
                output.clearTrace();
                parser.readFrame();
                if (stream == null) {
                    stream = handler.getStream(3);
                }
                ended = output.getTrace().contains("3-EndOfStream") || output.getTrace().contains("3-RST");
            }
        } catch (SocketTimeoutException e) {
            Assert.fail("The client was left waiting for the rest of the response");
        } catch (IOException e) {
            // The connection has been closed. That is acceptable.
        }
        Assert.assertNotNull(stream);

        Assert.assertEquals("Stream that was not recycled", 0, countNotRecycled(Collections.singletonList(stream)));
    }


    /*
     * The client requests a file that is far larger than the TCP buffers, grants enough flow control window for the
     * whole file and then stops reading. The sendfile write times out. The server must close the connection rather than
     * leave it open (with the stream counted as active so the connection timeout is disabled and the socket no longer
     * registered with the poller).
     */
    @Test
    public void testSendfileWriteTimeoutClosesConnection() throws Exception {
        startAndSendSendfileRequest();

        // Keep a reference. The handler stops returning the stream once it has been closed.
        Stream stream = awaitStream(3);

        // Do not read anything. Wait for the write timeout to trigger and the connection to be closed.
        waitFor("The connection was not closed after the write timed out", handler::isConnectionClosed);

        // Now start reading again. All the buffered data should be received followed by the connection being closed.
        assertServerClosesConnection();

        // The failed write must not leave the stream, and its request and response, unrecycled
        Assert.assertEquals("Stream that was not recycled", 0, countNotRecycled(Collections.singletonList(stream)));
        // The write failed. It may not have released everything it used so the request and response must not be
        // available for re-use. The pool is last in, first out so, if it had been returned, it would be next out.
        Assert.assertNotSame("The request was returned to the pool after a failed write", stream.getCoyoteRequest(),
                http2Protocol.popRequestAndResponse());
    }


    /*
     * The client resets the stream part way through a sendfile response. Sendfile reserves the connection flow control
     * window for the whole file before it starts writing. The part of that reservation that is not used because the
     * stream was reset must be returned to the connection window.
     *
     * The connection window is sized so that, if the unused reservation is returned, a second response of
     * SimpleServlet.CONTENT_LENGTH bytes fits. If the unused reservation is lost, the window is exactly one byte too
     * small and the second response can't be completed.
     */
    @Test
    public void testSendfileResetReturnsConnectionWindow() throws Exception {
        doSendfileResetTest(SimpleServlet.CONTENT_LENGTH - 1);
    }


    /*
     * Control for the test above. The window is large enough for the second response even if the unused part of the
     * sendfile reservation is lost. This must pass whether or not the reservation is returned and confirms that the
     * failure of the test above is caused by the window size and not by the test setup.
     */
    @Test
    public void testSendfileResetConnectionWindowControl() throws Exception {
        doSendfileResetTest(SimpleServlet.CONTENT_LENGTH);
    }


    /*
     * The connection window is smaller than the file so sendfile only obtains a partial reservation and the stream is
     * added to the connection's backlog for the remainder. Once the partial reservation has been sent, sendfile waits
     * in the backlog for more window. The client resets the stream while it is waiting. The stream must not remain in
     * the backlog since, if it does, window the client grants later is allocated to the dead stream and is not
     * available to other streams.
     */
    @Test
    public void testSendfileResetWhileInBacklog() throws Exception {
        // Connection window remaining after the response to the initial upgrade request
        long remaining = 65535 - SimpleServlet.CONTENT_LENGTH;
        // Smaller than the file but more than one frame
        int partialReservation = 100000;
        startAndSendSendfileRequest((int) (partialReservation - remaining), 5000);
        output.setTraceBody(false);

        // Read the data for the partial reservation. The server then waits in the backlog for more window. Clearing the
        // trace resets the count of bytes read so don't clear it.
        output.clearTrace();
        while (output.getBytesRead() < partialReservation) {
            parser.readFrame();
        }
        Stream stream = awaitStream(3);
        waitFor("The stream is not waiting in the backlog", () -> stream.getConnectionAllocationRequested() > 0);

        sendRst(3, Http2Error.CANCEL.getCode());

        // Wait for the server to process the reset
        readUntil("The reset was not processed", stream::isRecycleComplete);

        // Give the connection just enough window for the response to a new request.
        sendSimpleGetRequest(5);
        sendWindowUpdate(0, SimpleServlet.CONTENT_LENGTH);

        long readEnd = System.currentTimeMillis() + WAIT_LIMIT;
        boolean ended = false;
        StringBuilder trace = new StringBuilder();
        while (!ended && System.currentTimeMillis() < readEnd) {
            output.clearTrace();
            try {
                parser.readFrame();
            } catch (IOException ioe) {
                Assert.fail("Connection closed before the response was complete. Trace so far: " + trace + " " + ioe);
            }
            trace.append(output.getTrace());
            ended = output.getTrace().contains("5-EndOfStream") || output.getTrace().contains("5-RST");
        }
        Assert.assertTrue(trace.toString(), trace.toString().contains("5-EndOfStream"));
        Assert.assertFalse(trace.toString(), trace.toString().contains("5-RST"));
    }


    /*
     * @param windowAfterReservation The connection window left once sendfile has reserved FILE_SIZE bytes
     */
    private void doSendfileResetTest(long windowAfterReservation) throws Exception {
        // Connection window remaining after the response to the initial upgrade request
        long remaining = 65535 - SimpleServlet.CONTENT_LENGTH;
        long target = FILE_SIZE + windowAfterReservation;
        startAndSendSendfileRequest((int) (target - remaining), 5000);

        // Read the headers and a few data frames so we know sendfile is under way
        for (int i = 0; i < 5; i++) {
            output.clearTrace();
            parser.readFrame();
        }

        Stream stream = awaitStream(3);
        output.setTraceBody(false);

        // Cancel the stream. Do not return any window to the server for the data received.
        sendRst(3, Http2Error.CANCEL.getCode());

        // Drain anything already in flight until the stream has been cleaned up. This also allows any pending write to
        // complete.
        readUntil("The stream was not cleaned up", stream::isRecycleComplete);

        // The stream was cancelled while sendfile was pending. It must still be cleaned up.
        Assert.assertEquals("Stream that was not recycled", 0, countNotRecycled(Collections.singletonList(stream)));

        // Request a small response on a new stream. It needs all of the connection window that is left. Frames for the
        // cancelled stream that were already in flight may be read first.
        output.clearTrace();
        sendSimpleGetRequest(5);

        long readEnd = System.currentTimeMillis() + WAIT_LIMIT;
        boolean ended = false;
        StringBuilder trace = new StringBuilder();
        while (!ended && System.currentTimeMillis() < readEnd) {
            output.clearTrace();
            try {
                parser.readFrame();
            } catch (IOException ioe) {
                Assert.fail("Connection closed before the response was complete. Trace so far: " + trace + " " + ioe);
            }
            trace.append(output.getTrace());
            ended = output.getTrace().contains("5-EndOfStream") || output.getTrace().contains("5-RST");
        }
        Assert.assertTrue(trace.toString(), trace.toString().contains("5-EndOfStream"));
        Assert.assertFalse(trace.toString(), trace.toString().contains("5-RST"));
    }


    private interface Condition {
        boolean isMet() throws Exception;
    }


    /*
     * Waits for the condition to be met. This polls so that the test continues as soon as the condition is met and
     * there are no fixed delays that have to be long enough on the slowest system. Fails the test if the condition is not
     * met within WAIT_LIMIT.
     */
    private void waitFor(String failureMessage, Condition condition) throws Exception {
        long end = System.currentTimeMillis() + WAIT_LIMIT;
        while (!condition.isMet()) {
            if (System.currentTimeMillis() > end) {
                Assert.fail(failureMessage);
            }
            Thread.sleep(10);
        }
    }


    /*
     * Reads frames until the condition is met. For use when the server only makes progress, so the condition can only
     * become true, if the client reads. If there is nothing to read the condition is checked again.
     */
    private void readUntil(String failureMessage, Condition condition) throws Exception {
        long end = System.currentTimeMillis() + WAIT_LIMIT;
        s.setSoTimeout(250);
        try {
            while (!condition.isMet()) {
                if (System.currentTimeMillis() > end) {
                    Assert.fail(failureMessage);
                }
                try {
                    output.clearTrace();
                    parser.readFrame();
                } catch (SocketTimeoutException e) {
                    // Nothing to read at the moment. Check the condition again.
                }
            }
        } finally {
            s.setSoTimeout(60000);
        }
    }


    /*
     * The handler stops returning a stream once it has been closed so tests need to obtain, and keep a reference to,
     * the Stream while it is open.
     */
    private Stream awaitStream(int streamId) throws Exception {
        waitFor("Stream " + streamId + " was not created", () -> handler.getStream(streamId) != null);
        return handler.getStream(streamId);
    }


    /*
     * Waits until an asynchronous sendfile write has been started and the thread that started it has returned. The
     * write is then pending until the client reads enough data (or the stream is cancelled, the connection is closed
     * or the write fails). The test must not read, or the write might complete.
     */
    private StreamProcessor awaitSendfilePending(Stream stream) throws Exception {
        waitFor("The sendfile write was not pending", () -> {
            StreamProcessor processor = stream.getStreamProcessor();
            return processor != null && processor.isSendfilePending();
        });
        return stream.getStreamProcessor();
    }


    /*
     * Waits until an asynchronous sendfile write is pending (see awaitSendfilePending()) and has stopped making
     * progress because the client is not reading and the socket buffers are full.
     *
     * A write is pending as soon as the thread that started it returns but the writes that complete it can carry on,
     * on other threads, until the buffers are full. If the stream is reset during that time the write is cancelled
     * rather than being left pending so tests that need the write to stay pending need to wait for it to stall. There
     * is nothing on the server that says that the buffers are full so this waits for the number of bytes available to
     * the client to stop changing. This is the one place that a (short) period of no change is waited for.
     */
    private StreamProcessor awaitSendfileStalled(Stream stream) throws Exception {
        StreamProcessor processor = awaitSendfilePending(stream);
        InputStream is = s.getInputStream();
        long end = System.currentTimeMillis() + WAIT_LIMIT;
        int previous = -1;
        int stable = 0;
        while (stable < STALL_SAMPLES) {
            if (System.currentTimeMillis() > end) {
                Assert.fail("The sendfile write did not stall");
            }
            Thread.sleep(10);
            int available = is.available();
            if (available == previous && processor.isSendfilePending()) {
                stable++;
            } else {
                stable = 0;
            }
            previous = available;
        }
        return processor;
    }


    /*
     * Returns the number of the given streams that have not been recycled, allowing time for the clean-up, which is
     * performed asynchronously, to complete. The Stream objects are required, rather than the stream IDs, since once a
     * stream has been closed the handler no longer returns it, whether or not it was recycled.
     */
    private int countNotRecycled(Collection<Stream> streams) throws Exception {
        long end = System.currentTimeMillis() + WAIT_LIMIT;
        int notRecycled;
        while ((notRecycled = (int) streams.stream().filter(stream -> !stream.isRecycleComplete()).count()) > 0 &&
                System.currentTimeMillis() < end) {
            Thread.sleep(10);
        }
        return notRecycled;
    }


    /*
     * Used by the test that relies on the write timeout firing.
     */
    private void startAndSendSendfileRequest() throws Exception {
        startAndSendSendfileRequest(Integer.MAX_VALUE - 65535, 30000, WRITE_TIMEOUT);
    }


    private void startAndSendSendfileRequest(int connectionWindowIncrement, long streamWriteTimeout) throws Exception {
        startAndSendSendfileRequest(connectionWindowIncrement, streamWriteTimeout, LONG_WRITE_TIMEOUT);
    }


    private void startAndSendSendfileRequest(int connectionWindowIncrement, long streamWriteTimeout,
            long writeTimeout) throws Exception {
        enableHttp2(200, false, 30000, writeTimeout, KEEP_ALIVE_TIMEOUT, 30000, streamWriteTimeout);

        Tomcat tomcat = getTomcatInstance();
        Context ctxt = getProgrammaticRootContext();
        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");
        Tomcat.addServlet(ctxt, "sendfile", new SendfileServlet(file));
        ctxt.addServletMapping("/sendfile", "sendfile");
        Wrapper asyncSendfile = Tomcat.addServlet(ctxt, "asyncsendfile", new AsyncSendfileServlet(file));
        asyncSendfile.setAsyncSupported(true);
        ctxt.addServletMapping("/asyncsendfile", "asyncsendfile");
        Wrapper asyncTimeoutSendfile =
                Tomcat.addServlet(ctxt, "asynctimeoutsendfile", new AsyncTimeoutSendfileServlet(file));
        asyncTimeoutSendfile.setAsyncSupported(true);
        ctxt.addServletMapping("/asynctimeoutsendfile", "asynctimeoutsendfile");
        Tomcat.addServlet(ctxt, "trailersendfile", new TrailerSendfileServlet(file));
        ctxt.addServletMapping("/trailersendfile", "trailersendfile");
        tomcat.start();

        openClientConnection();
        // Reading must be able to block for much longer than any of the server side timeouts
        s.setSoTimeout(60000);
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse();

        // Allow the entire file to be sent without any further window updates from the client (unless the caller has
        // asked for something smaller). The connection window is already partly used by the initial response. The
        // stream window is set before the stream is created.
        sendSettings(0, false, new SettingValue(Setting.INITIAL_WINDOW_SIZE.getId(), Integer.MAX_VALUE));
        sendWindowUpdate(0, connectionWindowIncrement);

        byte[] frameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);
        buildGetRequest(frameHeader, headersPayload, null, 3, sendfilePath);
        writeFrame(frameHeader, headersPayload);
    }


    private void assertServerClosesConnection() throws IOException {
        InputStream is = s.getInputStream();
        byte[] buffer = new byte[64 * 1024];
        try {
            while (is.read(buffer) != -1) {
                // Discard buffered data until the server closes the connection
            }
        } catch (SocketTimeoutException e) {
            Assert.fail("The server did not close the connection after the sendfile write timed out");
        } catch (SocketException e) {
            // Connection reset. That is also the server closing the connection.
        }
    }


    private static class AsyncSendfileServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        private final File file;

        AsyncSendfileServlet(File file) {
            this.file = file;
        }

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            AsyncContext ac = req.startAsync();
            ac.start(() -> {
                try {
                    req.setAttribute(Globals.SENDFILE_FILENAME_ATTR, file.getCanonicalPath());
                    req.setAttribute(Globals.SENDFILE_FILE_START_ATTR, Long.valueOf(0));
                    req.setAttribute(Globals.SENDFILE_FILE_END_ATTR, Long.valueOf(file.length()));
                    resp.setContentType("application/octet-stream");
                    resp.setContentLengthLong(file.length());
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
                // Completing the request commits the response and uses sendfile during the asynchronous dispatch
                ac.complete();
            });
        }
    }


    private static class AsyncTimeoutSendfileServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        private final File file;

        AsyncTimeoutSendfileServlet(File file) {
            this.file = file;
        }

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            AsyncContext ac = req.startAsync();
            ac.setTimeout(200);
            ac.addListener(new AsyncListener() {
                @Override
                public void onTimeout(AsyncEvent event) throws IOException {
                    req.setAttribute(Globals.SENDFILE_FILENAME_ATTR, file.getCanonicalPath());
                    req.setAttribute(Globals.SENDFILE_FILE_START_ATTR, Long.valueOf(0));
                    req.setAttribute(Globals.SENDFILE_FILE_END_ATTR, Long.valueOf(file.length()));
                    resp.setContentType("application/octet-stream");
                    resp.setContentLengthLong(file.length());
                    // Completing the request commits the response and uses sendfile while processing the timeout
                    ac.complete();
                }

                @Override
                public void onComplete(AsyncEvent event) {
                }

                @Override
                public void onError(AsyncEvent event) {
                }

                @Override
                public void onStartAsync(AsyncEvent event) {
                }
            });
        }
    }


    private static class TrailerSendfileServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        private final File file;

        TrailerSendfileServlet(File file) {
            this.file = file;
        }

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            req.setAttribute(Globals.SENDFILE_FILENAME_ATTR, file.getCanonicalPath());
            req.setAttribute(Globals.SENDFILE_FILE_START_ATTR, Long.valueOf(0));
            req.setAttribute(Globals.SENDFILE_FILE_END_ATTR, Long.valueOf(file.length()));
            resp.setContentType("application/octet-stream");
            resp.setContentLengthLong(file.length());
            resp.setTrailerFields(() -> {
                throw new IllegalStateException("Test trailer supplier failure");
            });
        }
    }


    private static class SendfileServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        private final File file;

        SendfileServlet(File file) {
            this.file = file;
        }

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            Assert.assertEquals(Boolean.TRUE, req.getAttribute(Globals.SENDFILE_SUPPORTED_ATTR));
            req.setAttribute(Globals.SENDFILE_FILENAME_ATTR, file.getCanonicalPath());
            req.setAttribute(Globals.SENDFILE_FILE_START_ATTR, Long.valueOf(0));
            req.setAttribute(Globals.SENDFILE_FILE_END_ATTR, Long.valueOf(file.length()));
            resp.setContentType("application/octet-stream");
            resp.setContentLengthLong(file.length());
        }
    }
}
