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

import org.junit.Assert;
import org.junit.Test;

/**
 * Unit tests for Section 6.9 of <a href="https://tools.ietf.org/html/rfc7540">RFC 7540</a>. <br>
 * The order of tests in this class is aligned with the order of the requirements in the RFC.
 */
public class TestHttp2Section_6_9 extends Http2TestBase {

    @Test
    public void testZeroWindowUpdateConnection() throws Exception {
        http2Connect();

        sendWindowUpdate(0, 0);

        handleGoAwayResponse(1);
    }


    @Test
    public void testZeroWindowUpdateStream() throws Exception {
        http2Connect();

        sendSimplePostRequest(3, null, false);
        sendWindowUpdate(3, 0);

        parser.readFrame();

        Assert.assertEquals("3-RST-[" + Http2Error.PROTOCOL_ERROR.getCode() + "]\n", output.getTrace());
    }


    @Test
    public void testWindowUpdateOnClosedStream() throws Exception {
        http2Connect();

        // Should not be an error so should be nothing to read
        sendWindowUpdate(1, 200);

        // So the next request should process normally
        sendSimpleGetRequest(3);
        readSimpleGetResponse();
        Assert.assertEquals(getSimpleResponseTrace(3), output.getTrace());
    }


    // TODO: Test always accounting for changes in flow control windows even if
    // the frame is in error.


    @Test
    public void testWindowUpdateWrongLength() throws Exception {
        http2Connect();

        byte[] zeroLengthWindowFrame = new byte[9];
        // Length zero
        setOneBytes(zeroLengthWindowFrame, 3, FrameType.WINDOW_UPDATE.getIdByte());
        // No flags
        // Stream 1
        ByteUtil.set31Bits(zeroLengthWindowFrame, 5, 1);

        os.write(zeroLengthWindowFrame);
        os.flush();

        handleGoAwayResponse(1, Http2Error.FRAME_SIZE_ERROR);
    }


    @Test
    public void testEmptyDataFrameWithNoAvailableFlowControl() throws Exception {
        http2Connect();

        // Default connection window size is 64k - 1. Initial request will have
        // used 8k (56k -1).

        // Use up the remaining connection window. These requests require 48k.
        for (int i = 3; i < 15; i += 2) {
            sendSimpleGetRequest(i);
            readSimpleGetResponse();
            Assert.assertEquals(getSimpleResponseTrace(i), output.getTrace());
            output.clearTrace();
        }
        // This request requires 8k but there is only 8k-1 available
        sendSimpleGetRequest(15);
        readSimpleGetResponse();
        String expected = getResponseBodyFrameTrace(15, 200, "application/octet-stream", null, "8191", "8192");
        // No end of stream
        expected = expected.substring(0, expected.length() - "15-EndOfStream\n".length());
        Assert.assertEquals(expected, output.getTrace());
        output.clearTrace();

        // It should be possible to send a request that generates an empty
        // response at this point
        sendEmptyGetRequest(17);
        // Headers
        parser.readFrame();
        // Body
        parser.readFrame();

        // Release Stream 15 which is waiting for a single byte.
        sendWindowUpdate(0, 1024);

        Assert.assertEquals(getEmptyResponseTrace(17), output.getTrace());
    }


    @Test
    public void testWindowSizeTooLargeStream() throws Exception {
        http2Connect();

        // Set up stream 3
        sendSimplePostRequest(3, null, false);

        // Super size the flow control window.
        sendWindowUpdate(3, (1 << 31) - 1);

        parser.readFrame();

        Assert.assertEquals("3-RST-[" + Http2Error.FLOW_CONTROL_ERROR.getCode() + "]\n", output.getTrace());
    }


    @Test
    public void testWindowSizeTooLargeConnection() throws Exception {
        http2Connect();

        // Super size the flow control window.
        sendWindowUpdate(0, (1 << 31) - 1);

        handleGoAwayResponse(1, Http2Error.FLOW_CONTROL_ERROR);
    }


    @Test
    public void testWindowSizeAndSettingsFrame() throws Exception {
        http2Connect();

        // Disable overhead protection for window update as it breaks the test
        http2Protocol.setOverheadWindowUpdateThreshold(0);

        // Set up a POST request that echoes the body back
        byte[] headersFrameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);
        byte[] dataFrameHeader = new byte[9];
        ByteBuffer dataPayload = ByteBuffer.allocate(8 * 1024);

        buildPostRequest(headersFrameHeader, headersPayload, false, dataFrameHeader, dataPayload, null, 3);

        // Write the headers
        writeFrame(headersFrameHeader, headersPayload);

        // Now use a settings frame to reduce the size of the flow control
        // window.
        sendSettings(0, false, new SettingValue(4, 4 * 1024));
        // Ack
        parser.readFrame();
        Assert.assertEquals("0-Settings-Ack\n", output.getTrace());
        output.clearTrace();

        // Write the body
        writeFrame(dataFrameHeader, dataPayload);

        // Window size updates after reading POST body
        parser.readFrame();
        parser.readFrame();
        Assert.assertEquals("0-WindowSize-[8192]\n" + "3-WindowSize-[8192]\n", output.getTrace());
        output.clearTrace();

        // Read stream 3 headers and first part of body
        parser.readFrame();
        parser.readFrame();
        Assert.assertEquals(
                "3-HeadersStart\n" + "3-Header-[:status]-[200]\n" + "3-Header-[content-length]-[8192]\n" +
                        "3-Header-[date]-[" + DEFAULT_DATE + "]\n" + "3-HeadersEnd\n" + "3-Body-4096\n",
                output.getTrace());
        output.clearTrace();

        // Now use a settings frame to further reduce the size of the flow
        // control window. This should make the stream 3 window negative
        sendSettings(0, false, new SettingValue(4, 2 * 1024));
        // Ack
        parser.readFrame();
        Assert.assertEquals("0-Settings-Ack\n", output.getTrace());
        output.clearTrace();

        // Now use a settings frame to increase the size of the flow control
        // window. The stream 3 window should still be negative
        sendSettings(0, false, new SettingValue(4, 3 * 1024));
        // Ack
        parser.readFrame();
        Assert.assertEquals("0-Settings-Ack\n", output.getTrace());
        output.clearTrace();

        // Do a POST that won't be affected by the above limit
        sendSimplePostRequest(5, null);
        // Window size updates after reading POST body
        parser.readFrame();
        parser.readFrame();
        Assert.assertEquals("0-WindowSize-[128]\n" + "5-WindowSize-[128]\n", output.getTrace());
        output.clearTrace();
        // Headers + body
        parser.readFrame();
        parser.readFrame();
        Assert.assertEquals("5-HeadersStart\n" + "5-Header-[:status]-[200]\n" + "5-Header-[content-length]-[128]\n" +
                "5-Header-[date]-[Wed, 11 Nov 2015 19:18:42 GMT]\n" + "5-HeadersEnd\n" + "5-Body-128\n" +
                "5-EndOfStream\n", output.getTrace());
        output.clearTrace();

        // Now use a settings frame to restore the size of the flow control
        // window.
        sendSettings(0, false, new SettingValue(4, 64 * 1024 - 1));

        // Settings ack and stream 3 body are written from different threads.
        // Order depends on server side timing. Handle both possibilities.
        parser.readFrame();
        String trace = output.getTrace();
        String settingsAck = "0-Settings-Ack\n";
        String endOfStreamThree = "3-Body-4096\n3-EndOfStream\n";

        if (settingsAck.equals(trace)) {
            // Ack the end of stream 3
            output.clearTrace();
            parser.readFrame();
            Assert.assertEquals(endOfStreamThree, output.getTrace());
        } else {
            // End of stream 3 thenack
            Assert.assertEquals(endOfStreamThree, output.getTrace());
            output.clearTrace();
            parser.readFrame();
            Assert.assertEquals(settingsAck, output.getTrace());
        }
        output.clearTrace();
    }


    /*
     * A stream that is blocked waiting for stream flow control window (rather than connection flow control window)
     * has no connection allocation requested. Small WINDOW_UPDATE frames for such a stream must still count towards
     * the overhead limit.
     */
    @Test
    public void testSmallStreamWindowUpdatesWhenStreamBlocked() throws Exception {
        http2Connect();

        // Stream flow control window of zero for new streams. Connection window is unaffected.
        sendSettings(0, false, new SettingValue(4, 0));
        parser.readFrame();
        Assert.assertEquals("0-Settings-Ack\n", output.getTrace());
        output.clearTrace();

        // The response body is blocked waiting for stream window
        sendSimpleGetRequest(3);

        // Release a single byte of stream window. This is below the overhead threshold. The overhead check uses an
        // average over two frames and the initial value of that average is above the threshold so the first update is
        // not counted.
        sendWindowUpdate(3, 1);

        // Wait for the single byte to be written so the stream is blocked again before the next update
        do {
            output.clearTrace();
            parser.readFrame();
        } while (!output.getTrace().contains("3-Body-1\n"));

        // This update is counted
        sendWindowUpdate(3, 1);

        // Skip any headers / body frames until the connection is closed due to overhead
        boolean goaway = false;
        for (int i = 0; i < 10 && !goaway; i++) {
            output.clearTrace();
            parser.readFrame();
            goaway = output.getTrace().startsWith("0-Goaway-");
        }
        Assert.assertTrue(output.getTrace(), goaway);
        Assert.assertTrue(output.getTrace(), output.getTrace().startsWith(
                "0-Goaway-[3]-[" + Http2Error.ENHANCE_YOUR_CALM.getCode() + "]-["));
    }


    @Test
    public void testWindowSizeTooLargeViaSettings() throws Exception {
        http2Connect();

        // Set up stream 3
        sendSimplePostRequest(3, null, false);

        // Increase the flow control window but keep it under the limit
        sendWindowUpdate(3, 1 << 30);

        // Now increase beyond the limit via a settings frame.
        // Per RFC 9113 section 6.9.2 this must be treated as a connection error
        // of type FLOW_CONTROL_ERROR, not a stream error.
        sendSettings(0, false, new SettingValue(4, 1 << 30));
        handleGoAwayResponse(3, Http2Error.FLOW_CONTROL_ERROR);
    }


    @Test
    public void testDataFrameExceedsFlowControlWindow() throws Exception {
        // Configure the server with a small initial flow-control window so it
        // is easy to exceed from a test.
        enableHttp2();
        http2Protocol.setInitialWindowSize(1024);
        configureAndStartWebApplication();
        openClientConnection();
        doHttpUpgrade();
        sendClientPreface();

        // Read initial server frames. The exact count varies (SETTINGS, SETTINGS-ACK,
        // PING, response HEADERS and DATA for the upgrade request on stream 1).
        parser.readFrame();
        parser.readFrame();
        parser.readFrame();
        parser.readFrame();
        parser.readFrame();

        // Confirm the expected SETTINGS frame is present
        String trace = output.getTrace();
        Assert.assertTrue(trace, trace.contains("0-Settings-[4]-[1024]"));
        output.clearTrace();

        // Open a stream so the server expects request body data.
        sendSimplePostRequest(3, null, false);
        output.clearTrace();

        // Send 2 kB of data, exceeding the advertised 1 kB stream window.
        // Expect the stream to be reset with FLOW_CONTROL_ERROR; the connection
        // must remain open because this is a stream-level window violation.
        sendData(3, new byte[2048]);

        // A connection-level WINDOW_UPDATE may precede the RST_STREAM as a
        // side-effect of consuming the excess payload.
        while (!output.getTrace().contains("3-RST-")) {
            parser.readFrame();
        }
        Assert.assertTrue(output.getTrace(),
                output.getTrace().contains("3-RST-[" + Http2Error.FLOW_CONTROL_ERROR.getCode() + "]"));
        output.clearTrace();

        // The connection must still be open and usable for other streams.
        sendSimpleGetRequest(5);
        // The response to the upgrade request on stream 1 may still be pending so
        // keep reading until the end of the response on stream 5 has been seen.
        while (!output.getTrace().contains("5-EndOfStream")) {
            parser.readFrame();
        }
        Assert.assertTrue(output.getTrace(), output.getTrace().contains(getSimpleResponseTrace(5)));
    }
}
