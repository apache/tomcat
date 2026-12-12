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
package org.apache.coyote.http2;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.WebConnection;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.apache.coyote.Adapter;
import org.apache.coyote.Request;
import org.apache.coyote.http11.upgrade.InternalHttpUpgradeHandler;
import org.apache.tomcat.util.net.SocketWrapperBase;

/*
 * https://bz.apache.org/bugzilla/show_bug.cgi?id=70405
 */
public class TestHttp2ConnectionStartReader extends Http2TestBase {

    private static final int FRAME = 16384;

    private final CountDownLatch firstDataFrame = new CountDownLatch(1);


    @Override
    protected Http2Protocol createHttp2Protocol() {
        return new DelayingHttp2Protocol();
    }


    @Test
    public void testRequestBodyOrderOnDirectConnection() throws Exception {
        Assume.assumeTrue("The race needs async IO", useAsyncIO);

        enableHttp2();
        Context ctxt = getProgrammaticRootContext();
        Tomcat.addServlet(ctxt, "order", new BodyOrderServlet());
        ctxt.addServletMapping("/order", "order");
        getTomcatInstance().start();

        openClientConnection(false);
        s.setSoTimeout(10000);
        output.setTraceBody(true);

        // Direct connection
        sendClientPreface();

        byte[] headersFrameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);
        byte[] lastFrameHeader = new byte[9];
        ByteBuffer lastPayload = ByteBuffer.allocate(FRAME);
        buildPostRequest(headersFrameHeader, headersPayload, null, null, 2 * FRAME, "/order", lastFrameHeader,
                lastPayload, null, false, 1);
        Arrays.fill(lastPayload.array(), (byte) 'b');

        byte[] firstFrameHeader = Arrays.copyOf(lastFrameHeader, 9);
        // No END_STREAM on the first DATA frame
        firstFrameHeader[4] = 0x00;
        ByteBuffer firstPayload = ByteBuffer.allocate(FRAME);
        Arrays.fill(firstPayload.array(), (byte) 'a');

        writeFrame(headersFrameHeader, headersPayload);
        Thread.sleep(200);
        writeFrame(firstFrameHeader, firstPayload);
        // Sent while the first DATA frame is still being processed
        Thread.sleep(300);
        writeFrame(lastFrameHeader, lastPayload);

        while (!output.getTrace().contains("1-EndOfStream") && !output.getTrace().contains("Goaway") &&
                !output.getTrace().contains("RST")) {
            parser.readFrame();
        }

        Assert.assertTrue(output.getTrace(), output.getTrace().contains("1-Body-ab\n"));
    }


    private class DelayingHttp2Protocol extends UpgradableHttp2Protocol {

        @Override
        public InternalHttpUpgradeHandler getInternalUpgradeHandler(SocketWrapperBase<?> socketWrapper,
                Adapter adapter, Request coyoteRequest) {
            if (!socketWrapper.hasAsyncIO()) {
                return super.getInternalUpgradeHandler(socketWrapper, adapter, coyoteRequest);
            }
            return new Http2AsyncUpgradeHandler(this, adapter, coyoteRequest) {

                private final AtomicBoolean first = new AtomicBoolean(true);

                @Override
                public void init(WebConnection webConnection) {
                    boolean initialising = first.compareAndSet(true, false);
                    super.init(webConnection);
                    if (initialising) {
                        // Hold the thread that started the connection until frames are being read elsewhere
                        await(firstDataFrame, 5);
                    }
                }

                @Override
                public ByteBuffer startRequestBodyFrame(int streamId, int dataLength, boolean endOfStream)
                        throws Http2Exception {
                    if (firstDataFrame.getCount() > 0) {
                        firstDataFrame.countDown();
                        // Give any second reader time to process the next frame first
                        await(new CountDownLatch(1), 1);
                    }
                    return super.startRequestBodyFrame(streamId, dataLength, endOfStream);
                }
            };
        }
    }


    private static void await(CountDownLatch latch, int seconds) {
        try {
            latch.await(seconds, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }


    private static class BodyOrderServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            try (InputStream is = req.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0) {
                    baos.write(buf, 0, n);
                }
            }
            byte[] body = baos.toByteArray();
            resp.setContentType("text/plain");
            if (body.length == 2 * FRAME) {
                resp.getWriter().print((char) body[0] + "" + (char) body[FRAME]);
            } else {
                resp.getWriter().print(body.length);
            }
        }
    }
}
