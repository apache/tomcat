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

import java.io.IOException;
import java.nio.ByteBuffer;

import jakarta.servlet.http.WebConnection;

import org.apache.coyote.ProtocolException;
import org.apache.coyote.http2.Http2TestBase.TestOutput;

/**
 * Blocking HTTP/2 frame parser for use in tests. Also exposes the parser outside of this package for use in other
 * tests.
 * <p>
 * The frame header is read using blocking IO (non-blocking for the initial read of a frame from {@link #readFrame()}),
 * then the entire frame payload is read using blocking IO. The payload is then processed by the frame parsing code
 * inherited from {@link Http2Parser}.
 */
public class TesterHttp2Parser extends Http2Parser {

    private final byte[] frameHeaderBuffer = new byte[9];

    TesterHttp2Parser(String connectionId, Input input, TestOutput output) {
        super(connectionId, input, output);
    }


    /**
     * {@inheritDoc}
     * <p>
     * <b>Note:</b> The test implementation always uses blocking IO for both the initial read and the remainder.
     */
    @Override
    public boolean readFrame() throws Http2Exception, IOException {
        return super.readFrame();
    }


    @Override
    protected boolean readFrame(boolean block, FrameType expected) throws IOException, Http2Exception {

        if (!input.fill(block, frameHeaderBuffer)) {
            return false;
        }

        int payloadSize = ByteUtil.getThreeBytes(frameHeaderBuffer, 0);
        int frameTypeId = ByteUtil.getOneByte(frameHeaderBuffer, 3);
        FrameType frameType = FrameType.valueOf(frameTypeId);
        int flags = ByteUtil.getOneByte(frameHeaderBuffer, 4);
        int streamId = ByteUtil.get31Bits(frameHeaderBuffer, 5);

        StreamException streamException = null;
        try {
            validateFrame(expected, frameType, streamId, flags, payloadSize);
        } catch (StreamException se) {
            streamException = se;
        }

        // Read the entire payload (blocking) so the inherited frame parsing can process it from a buffer
        byte[] payloadBytes = new byte[payloadSize];
        input.fill(true, payloadBytes);
        ByteBuffer payload = ByteBuffer.wrap(payloadBytes);

        if (streamException != null) {
            swallowPayload(streamId, frameTypeId, payloadSize, false, payload);
            throw streamException;
        }

        switch (frameType) {
            case DATA:
                readDataFrame(streamId, flags, payloadSize, payload);
                break;
            case HEADERS:
                readHeadersFrame(streamId, flags, payloadSize, payload);
                break;
            case PRIORITY:
                readPriorityFrame(streamId, payload);
                break;
            case RST:
                readRstFrame(streamId, payload);
                break;
            case SETTINGS:
                readSettingsFrame(flags, payloadSize, payload);
                break;
            case PUSH_PROMISE:
                readPushPromiseFrame(streamId, flags, payloadSize, payload);
                break;
            case PING:
                readPingFrame(flags, payload);
                break;
            case GOAWAY:
                readGoawayFrame(payloadSize, payload);
                break;
            case WINDOW_UPDATE:
                readWindowUpdateFrame(streamId, payload);
                break;
            case CONTINUATION:
                readContinuationFrame(streamId, flags, payloadSize, payload);
                break;
            case PRIORITY_UPDATE:
                readPriorityUpdateFrame(payloadSize, payload);
                break;
            case UNKNOWN:
                readUnknownFrame(streamId, frameTypeId, flags, payloadSize, payload);
        }

        return true;
    }


    @Override
    void readConnectionPreface(WebConnection webConnection, Stream stream) throws Http2Exception {
        byte[] data = new byte[CLIENT_PREFACE_START.length];
        try {
            input.fill(true, data);

            for (int i = 0; i < CLIENT_PREFACE_START.length; i++) {
                if (CLIENT_PREFACE_START[i] != data[i]) {
                    throw new ProtocolException(sm.getString("http2Parser.preface.invalid"));
                }
            }

            // Must always be followed by a settings frame
            readFrame(true, FrameType.SETTINGS);
        } catch (IOException ioe) {
            throw new ProtocolException(sm.getString("http2Parser.preface.io"), ioe);
        }
    }
}
