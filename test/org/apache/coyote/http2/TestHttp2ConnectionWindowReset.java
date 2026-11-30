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
import java.nio.ByteBuffer;
import java.util.concurrent.ConcurrentHashMap;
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
 * A stream that is reset after it has been allocated connection flow control window, but before it writes the data,
 * must return that window to the connection. Otherwise the connection window is permanently smaller than the client
 * believes it to be (RFC 9113, section 6.9.1).
 *
 * The test handlers reset the stream (as if the client's RST_STREAM had been processed) as soon as
 * reserveWindowSize() has allocated window to it, i.e. just before the stream writes the data.
 */
public class TestHttp2ConnectionWindowReset extends Http2TestBase {

    private static final int BODY_SIZE = 1024;

    private static volatile Http2UpgradeHandler handler;
    private static volatile int resetStreamId;
    private static final ConcurrentHashMap<String,CountDownLatch> bodyWritten = new ConcurrentHashMap<>();


    @Test
    public void testResetAfterConnectionWindowReserved() throws Exception {
        reset(3);
        http2Connect();

        long windowBefore = handler.getWindowSize();
        sendBodyRequest(3, BODY_SIZE);
        awaitBodyWritten(3);

        // The reservation was taken directly from the connection window
        Assert.assertEquals("Connection window reserved by the reset stream was not returned", windowBefore,
                handler.getWindowSize());
    }


    @Test
    public void testResetAfterConnectionWindowAllocatedFromBacklog() throws Exception {
        reset(5);
        http2Connect();

        // Stream 3 uses the whole connection window
        sendBodyRequest(3, (int) handler.getWindowSize());
        while (!output.getTrace().contains("3-EndOfStream")) {
            parser.readFrame();
        }
        awaitBodyWritten(3);
        Assert.assertEquals(0, handler.getWindowSize());

        // Stream 5 has to wait in the backlog for an allocation
        sendBodyRequest(5, BODY_SIZE);
        int count = 0;
        while (!isInBacklog(5) && count < 100) {
            Thread.sleep(100);
            count++;
        }
        Assert.assertTrue(isInBacklog(5));

        // The window update is allocated to stream 5, which is then reset before it writes
        sendWindowUpdate(0, BODY_SIZE);
        awaitBodyWritten(5);

        Assert.assertEquals("Connection window allocated to the reset stream was not returned", BODY_SIZE,
                handler.getWindowSize());
    }


    private static boolean isInBacklog(int streamId) {
        Stream stream = handler.getStream(streamId);
        return stream != null && stream.getConnectionAllocationRequested() > 0;
    }


    private static void reset(int streamId) {
        handler = null;
        resetStreamId = streamId;
        bodyWritten.clear();
    }


    private void sendBodyRequest(int streamId, int size) throws IOException {
        bodyWritten.put(Integer.toString(streamId), new CountDownLatch(1));
        byte[] frameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);
        buildGetRequest(frameHeader, headersPayload, null, streamId, "/body?size=" + size + "&id=" + streamId);
        writeFrame(frameHeader, headersPayload);
    }


    private static void awaitBodyWritten(int streamId) throws InterruptedException {
        Assert.assertTrue(bodyWritten.get(Integer.toString(streamId)).await(10, TimeUnit.SECONDS));
    }


    @Override
    protected Http2Protocol createHttp2Protocol() {
        return new ResetAfterReservationProtocol();
    }


    @Override
    protected void configureAndStartWebApplication() throws LifecycleException {
        Context ctxt = getProgrammaticRootContext();
        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");
        Tomcat.addServlet(ctxt, "body", new BodyServlet());
        ctxt.addServletMapping("/body", "body");
        getTomcatInstance().start();
    }


    private static class BodyServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            try {
                resp.setContentType("application/octet-stream");
                OutputStream os = resp.getOutputStream();
                os.write(new byte[Integer.parseInt(req.getParameter("size"))]);
                os.flush();
            } finally {
                bodyWritten.get(req.getParameter("id")).countDown();
            }
        }
    }


    private static class ResetAfterReservationProtocol extends UpgradableHttp2Protocol {

        @Override
        public InternalHttpUpgradeHandler getInternalUpgradeHandler(SocketWrapperBase<?> socketWrapper,
                Adapter adapter, Request coyoteRequest) {
            Http2UpgradeHandler result = socketWrapper.hasAsyncIO() ?
                    new ResetAfterReservationAsyncHandler(this, adapter, coyoteRequest, socketWrapper) :
                    new ResetAfterReservationHandler(this, adapter, coyoteRequest, socketWrapper);
            handler = result;
            return result;
        }
    }


    private static int afterReservation(Stream stream, int allocation) {
        if (allocation > 0 && stream.getIdAsInt() == resetStreamId) {
            stream.receiveReset(Http2Error.CANCEL.getCode());
        }
        return allocation;
    }


    private static class ResetAfterReservationHandler extends Http2UpgradeHandler {

        ResetAfterReservationHandler(Http2Protocol protocol, Adapter adapter, Request coyoteRequest,
                SocketWrapperBase<?> socketWrapper) {
            super(protocol, adapter, coyoteRequest, socketWrapper);
        }

        @Override
        int reserveWindowSize(Stream stream, int reservation, boolean block) throws IOException {
            return afterReservation(stream, super.reserveWindowSize(stream, reservation, block));
        }
    }


    private static class ResetAfterReservationAsyncHandler extends Http2AsyncUpgradeHandler {

        ResetAfterReservationAsyncHandler(Http2Protocol protocol, Adapter adapter, Request coyoteRequest,
                SocketWrapperBase<?> socketWrapper) {
            super(protocol, adapter, coyoteRequest, socketWrapper);
        }

        @Override
        int reserveWindowSize(Stream stream, int reservation, boolean block) throws IOException {
            return afterReservation(stream, super.reserveWindowSize(stream, reservation, block));
        }
    }
}
