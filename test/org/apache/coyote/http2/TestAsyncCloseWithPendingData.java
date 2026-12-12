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

import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;

import jakarta.servlet.AsyncContext;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.LifecycleException;
import org.apache.catalina.Wrapper;
import org.apache.catalina.startup.Tomcat;

/**
 * An asynchronous servlet that writes its response using a WriteListener calls close() while data is still waiting
 * for the flow control window. The rest of the data must be written once the client increases the window.
 */
public class TestAsyncCloseWithPendingData extends Http2TestBase {

    private static final int RESPONSE_SIZE = 200000;


    @Test
    public void testCloseWithPendingData() throws Exception {
        http2Connect();
        s.setSoTimeout(5000);

        final int streamId = 3;
        byte[] frameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);
        buildGetRequest(frameHeader, headersPayload, null, streamId, "/write");
        writeFrame(frameHeader, headersPayload);

        DataInputStream in = new DataInputStream(s.getInputStream());
        int received = 0;
        int unacknowledged = 0;
        boolean endOfStream = false;
        while (!endOfStream) {
            byte[] header = new byte[9];
            in.readFully(header);
            int length = ((header[0] & 0xFF) << 16) | ((header[1] & 0xFF) << 8) | (header[2] & 0xFF);
            int type = header[3] & 0xFF;
            int flags = header[4] & 0xFF;
            int id = ((header[5] & 0x7F) << 24) | ((header[6] & 0xFF) << 16) | ((header[7] & 0xFF) << 8) |
                    (header[8] & 0xFF);
            in.readFully(new byte[length]);
            if (type == FrameType.GOAWAY.getId()) {
                Assert.fail("Connection closed after [" + received + "] of [" + RESPONSE_SIZE + "] bytes");
            }
            if (id != streamId) {
                continue;
            }
            if (type == FrameType.DATA.getId()) {
                received += length;
                endOfStream = (flags & 0x01) != 0;
                unacknowledged += length;
                if (!endOfStream && unacknowledged >= 32768) {
                    // A slow client so that close() is called while data is waiting for the window
                    Thread.sleep(50);
                    sendWindowUpdate(0, unacknowledged);
                    sendWindowUpdate(streamId, unacknowledged);
                    unacknowledged = 0;
                }
            } else if (type == FrameType.HEADERS.getId()) {
                endOfStream = (flags & 0x01) != 0;
            } else if (type == FrameType.RST.getId()) {
                Assert.fail("Stream reset after [" + received + "] of [" + RESPONSE_SIZE + "] bytes");
            }
        }

        Assert.assertEquals(RESPONSE_SIZE, received);
    }


    @Override
    protected void configureAndStartWebApplication() throws LifecycleException {
        Tomcat tomcat = getTomcatInstance();

        Context ctxt = getProgrammaticRootContext();
        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");
        Wrapper w = Tomcat.addServlet(ctxt, "write", new WriteServlet());
        w.setAsyncSupported(true);
        ctxt.addServletMapping("/write", "write");
        tomcat.start();
    }


    public static class WriteServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
            final AsyncContext asyncContext = req.startAsync();
            final ServletOutputStream out = resp.getOutputStream();
            out.setWriteListener(new WriteListener() {

                private boolean done;

                @Override
                public void onWritePossible() throws IOException {
                    if (!done && out.isReady()) {
                        done = true;
                        out.write(new byte[RESPONSE_SIZE]);
                        out.close();
                        asyncContext.complete();
                    }
                }

                @Override
                public void onError(Throwable t) {
                    asyncContext.complete();
                }
            });
        }
    }
}
