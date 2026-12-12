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

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import org.junit.Assert;

import org.apache.tomcat.util.http.MimeHeaders;

/**
 * Sends the requests of {@link RequestConsistencyTestBase} over HTTP/2. A stream reset and a 400 response are both
 * counted as rejected.
 */
public class TestRequestConsistencyHttp2 extends RequestConsistencyTestBase {

    private static final int STREAM_ID = 3;


    @Override
    protected String send(TestRequest request) throws Exception {
        http2Connect(isCommonTls());
        output.setTraceBody(true);

        boolean hasBody = request.body != null;
        boolean hasTrailers = !request.trailers.isEmpty();

        MimeHeaders headers = new MimeHeaders();
        headers.addValue(":method").setString(request.method);
        headers.addValue(":scheme").setString(getScheme());
        headers.addValue(":path").setString(request.target);
        headers.addValue(":authority").setString(request.host == null ? "localhost:" + getPort() : request.host);
        for (String[] header : request.headers) {
            headers.addValue(header[0]).setString(header[1]);
        }
        // Each cookie in its own field (RFC 9113, section 8.2.3)
        for (String cookie : request.cookies) {
            headers.addValue("cookie").setString(cookie);
        }
        if (request.sendContentLength()) {
            headers.addValue("content-length").setLong(request.body.length());
        }
        writeHeaders(headers, !hasBody && !hasTrailers);

        if (hasBody) {
            byte[] data = request.body.getBytes(StandardCharsets.ISO_8859_1);
            // Two small non-final DATA frames would trigger the overhead protection
            int split = hasTrailers ? 0 : data.length / 2;
            if (split > 0) {
                writeData(data, 0, split, false);
            }
            writeData(data, split, data.length - split, !hasTrailers);
        }
        if (hasTrailers) {
            MimeHeaders trailers = new MimeHeaders();
            for (String[] trailer : request.trailers) {
                trailers.addValue(trailer[0]).setString(trailer[1]);
            }
            writeHeaders(trailers, true);
        }

        String endOfStream = STREAM_ID + "-EndOfStream\n";
        String reset = STREAM_ID + "-RST-";
        String goaway = "0-Goaway-";
        String trace = output.getTrace();
        int frames = 0;
        while (!trace.contains(endOfStream) && !trace.contains(reset) && !trace.contains(goaway)) {
            parser.readFrame();
            trace = output.getTrace();
            if (++frames > 50) {
                Assert.fail(trace);
            }
        }

        if (trace.contains(goaway)) {
            // Include the trace as there is no response to explain the error
            return CONNECTION_ERROR + "\n" + trace;
        }
        assertNoFurtherFrames(trace);
        if (trace.contains(reset)) {
            return REJECTED;
        }
        String statusPrefix = STREAM_ID + "-Header-[:status]-[";
        int statusStart = trace.lastIndexOf(statusPrefix);
        if (statusStart == -1) {
            Assert.fail(trace);
        }
        // The last :status is the final response, any earlier ones are 1xx
        String status = trace.substring(statusStart + statusPrefix.length(), statusStart + statusPrefix.length() + 3);
        if ("400".equals(status)) {
            return REJECTED;
        }
        if (!"200".equals(status)) {
            return "status=" + status;
        }
        boolean interim100 = trace.contains(statusPrefix + "100]");

        // Body frames are traced as "<id>-Body-<data>\n" and the data contains new lines
        String bodyPrefix = STREAM_ID + "-Body-";
        int start = trace.indexOf(bodyPrefix);
        int end = trace.indexOf(END, start);
        if (start == -1 || end == -1) {
            Assert.fail(trace);
        }
        String body = trace.substring(start + bodyPrefix.length(), end + END.length()).replace("\n" + bodyPrefix, "");
        // The trace casts each byte to a char (with sign extension) so rebuild the bytes and decode as UTF-8
        byte[] bytes = new byte[body.length()];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) body.charAt(i);
        }
        return (interim100 ? CONTINUE + "\n" : "") + new String(bytes, StandardCharsets.UTF_8);
    }


    /*
     * Frames the server sends for the stream after its final frame, such as a second RST_STREAM, would be missed
     * otherwise. Anything the server has written for the stream before it answers the PING is seen.
     */
    private void assertNoFurtherFrames(String traceBefore) throws Exception {
        String pingAck = "0-Ping-Ack-[1,2,3,4,5,6,7,8]\n";
        sendPing(0, false, new byte[] { 1, 2, 3, 4, 5, 6, 7, 8 });
        String trace = output.getTrace();
        int frames = 0;
        while (!trace.contains(pingAck)) {
            parser.readFrame();
            trace = output.getTrace();
            if (++frames > 50) {
                Assert.fail(trace);
            }
        }
        String further = trace.substring(traceBefore.length());
        Assert.assertFalse("Frame received for the stream after its final frame: " + further,
                further.startsWith(STREAM_ID + "-") || further.contains("\n" + STREAM_ID + "-"));
    }


    private void writeHeaders(MimeHeaders headers, boolean endOfStream) throws Exception {
        ByteBuffer payload = ByteBuffer.allocate(4096);
        hpackEncoder.encode(headers, payload);
        payload.flip();
        byte[] frameHeader = new byte[9];
        ByteUtil.setThreeBytes(frameHeader, 0, payload.limit());
        frameHeader[3] = FrameType.HEADERS.getIdByte();
        // End of headers and, optionally, end of stream
        frameHeader[4] = (byte) (endOfStream ? 0x05 : 0x04);
        ByteUtil.set31Bits(frameHeader, 5, STREAM_ID);
        writeFrame(frameHeader, payload);
    }


    private void writeData(byte[] data, int offset, int length, boolean endOfStream) throws Exception {
        byte[] frameHeader = new byte[9];
        ByteUtil.setThreeBytes(frameHeader, 0, length);
        frameHeader[3] = FrameType.DATA.getIdByte();
        frameHeader[4] = (byte) (endOfStream ? 0x01 : 0x00);
        ByteUtil.set31Bits(frameHeader, 5, STREAM_ID);
        writeFrame(frameHeader, ByteBuffer.wrap(data), offset, length);
    }
}
