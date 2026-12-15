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

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.util.http.parser.Priority;

/**
 * Tests for {@link Http2Parser}.
 */
public class TestHttp2Parser {

    private static final byte FRAME_TYPE_HEADERS = 0x01;
    private static final byte FRAME_TYPE_CONTINUATION = 0x09;
    private static final int FLAG_END_HEADERS = 0x04;

    /**
     * An HPACK field truncated at the end of a header block is a decoding error that RFC 9113, section 4.3 requires to
     * be treated as a connection error of type COMPRESSION_ERROR. That has to take priority over a stream error
     * recorded while the block was decoded (e.g. a header limit), otherwise the connection, whose HPACK state can no
     * longer be trusted, remains in use and the undecoded bytes are decoded as part of the next header block.
     */
    @Test
    public void testTruncatedFieldIsConnectionErrorDespiteStreamError() throws Exception {
        byte[] block1 = concat(
                literal(":method", "POST"),
                literal(":scheme", "http"),
                literal(":path", "/three"),
                literal(":authority", "localhost"),
                truncatedField());

        StubOutput output = new StubOutput();
        Http2Parser parser = new Http2Parser("-1", new StubInput(
                frame(3, FRAME_TYPE_HEADERS, FLAG_END_HEADERS, block1)), output);

        // The block would also fail validation after its decoded part has been emitted
        output.emitter.setHeaderException(
                new StreamException("Simulated header error", Http2Error.ENHANCE_YOUR_CALM, 3));
        assertCompressionError(parser);
        // The failed block must not have been completed
        Assert.assertTrue(output.headersEndCalls.isEmpty());
    }

    /**
     * As {@link #testTruncatedFieldIsConnectionErrorDespiteStreamError()}, but the block ends with a CONTINUATION
     * frame.
     */
    @Test
    public void testTruncatedFieldIsConnectionErrorDespiteStreamErrorWithContinuation() throws Exception {
        byte[] block1Part1 = concat(
                literal(":method", "POST"),
                literal(":scheme", "http"),
                literal(":path", "/three"),
                literal(":authority", "localhost"));
        byte[] block1Part2 = truncatedField();

        StubOutput output = new StubOutput();
        Http2Parser parser = new Http2Parser("-1", new StubInput(concat(
                frame(3, FRAME_TYPE_HEADERS, 0x00, block1Part1),
                frame(3, FRAME_TYPE_CONTINUATION, FLAG_END_HEADERS, block1Part2))), output);

        output.emitter.setHeaderException(
                new StreamException("Simulated header error", Http2Error.ENHANCE_YOUR_CALM, 3));
        // The HEADERS frame without END_HEADERS is processed without validation
        Assert.assertTrue(parser.readFrame());
        // The CONTINUATION frame with END_HEADERS is a decoding error
        assertCompressionError(parser);
        Assert.assertTrue(output.headersEndCalls.isEmpty());
    }

    /**
     * A truncated field without any recorded stream error is a connection error too.
     */
    @Test
    public void testTruncatedFieldIsConnectionError() throws Exception {
        byte[] block1 = concat(
                literal(":method", "POST"),
                literal(":scheme", "http"),
                literal(":path", "/three"),
                literal(":authority", "localhost"),
                truncatedField());

        StubOutput output = new StubOutput();
        Http2Parser parser = new Http2Parser("-1", new StubInput(
                frame(3, FRAME_TYPE_HEADERS, FLAG_END_HEADERS, block1)), output);

        assertCompressionError(parser);
        Assert.assertTrue(output.headersEndCalls.isEmpty());
    }

    /**
     * A stream error for a completely decoded block abandons that block only. The next block on the connection is
     * decoded on its own and the abandoned stream's emitter is released.
     */
    @Test
    public void testStreamErrorDoesNotAffectNextHeaderBlock() throws Exception {
        byte[] block1 = concat(
                literal(":method", "POST"),
                literal(":scheme", "http"),
                literal(":path", "/three"),
                literal(":authority", "localhost"));
        byte[] block2 = validBlock();

        StubOutput output = new StubOutput();
        Http2Parser parser = new Http2Parser("-1", new StubInput(concat(
                frame(3, FRAME_TYPE_HEADERS, FLAG_END_HEADERS, block1),
                frame(5, FRAME_TYPE_HEADERS, FLAG_END_HEADERS, block2))), output);

        output.emitter.setHeaderException(
                new StreamException("Simulated header error", Http2Error.ENHANCE_YOUR_CALM, 3));
        try {
            parser.readFrame();
            Assert.fail("Expected a StreamException for the first header block");
        } catch (StreamException expected) {
            // expected
        }
        Assert.assertTrue(output.headersEndCalls.isEmpty());
        Assert.assertNull(output.hpackDecoder.getHeaderEmitter());

        output.emitter.emitted.clear();
        Assert.assertTrue(parser.readFrame());
        Assert.assertEquals(Arrays.asList(Integer.valueOf(5)), output.headersEndCalls);
        Assert.assertEquals(validBlockHeaders(), output.emitter.emitted);
    }

    private static void assertCompressionError(Http2Parser parser) throws Exception {
        try {
            parser.readFrame();
            Assert.fail("Expected a ConnectionException");
        } catch (ConnectionException ce) {
            Assert.assertEquals(Http2Error.COMPRESSION_ERROR, ce.getError());
        }
    }

    private static byte[] validBlock() {
        return concat(
                literal(":method", "POST"),
                literal(":scheme", "http"),
                literal(":path", "/two"),
                literal(":authority", "localhost"));
    }

    private static List<List<String>> validBlockHeaders() {
        return Arrays.asList(
                Arrays.asList(":method", "POST"),
                Arrays.asList(":scheme", "http"),
                Arrays.asList(":path", "/two"),
                Arrays.asList(":authority", "localhost"));
    }

    /**
     * An HPACK literal header field that is truncated at the end of a header block: the name
     * length says 5 bytes but only 2 follow, so the field cannot be decoded and the bytes are
     * left in the parser's header read buffer.
     */
    private static byte[] truncatedField() {
        return new byte[] { 0x40, 0x05, 'a', 'b' };
    }

    /**
     * HEADERS or CONTINUATION frame with the given flags and no padding or priority data.
     */
    private static byte[] frame(int streamId, byte frameType, int flags, byte[] payload) {
        ByteBuffer frameHeader = ByteBuffer.allocate(9);
        frameHeader.put((byte) ((payload.length >>> 16) & 0xFF));
        frameHeader.put((byte) ((payload.length >>> 8) & 0xFF));
        frameHeader.put((byte) (payload.length & 0xFF));
        frameHeader.put(frameType);
        frameHeader.put((byte) flags);
        frameHeader.putInt(streamId);
        return concat(frameHeader.array(), payload);
    }

    /**
     * HPACK literal header field, never indexed, new name, no Huffman coding.
     */
    private static byte[] literal(String name, String value) {
        byte[] nameBytes = name.getBytes(StandardCharsets.ISO_8859_1);
        byte[] valueBytes = value.getBytes(StandardCharsets.ISO_8859_1);
        ByteBuffer buffer = ByteBuffer.allocate(3 + nameBytes.length + valueBytes.length);
        buffer.put((byte) 0x00);
        buffer.put((byte) nameBytes.length);
        buffer.put(nameBytes);
        buffer.put((byte) valueBytes.length);
        buffer.put(valueBytes);
        return buffer.array();
    }

    private static byte[] concat(byte[]... parts) {
        int length = 0;
        for (byte[] part : parts) {
            length += part.length;
        }
        ByteArrayOutputStream result = new ByteArrayOutputStream(length);
        for (byte[] part : parts) {
            result.write(part, 0, part.length);
        }
        return result.toByteArray();
    }

    private static class StubInput implements Http2Parser.Input {
        private final byte[] data;
        private int position;

        StubInput(byte[] data) {
            this.data = data;
        }

        @Override
        public boolean fill(boolean block, byte[] target, int offset, int length) {
            int available = data.length - position;
            if (available <= 0) {
                return false;
            }
            int toCopy = Math.min(length, available);
            System.arraycopy(data, position, target, offset, toCopy);
            position += toCopy;
            return true;
        }

        @Override
        public int getMaxFrameSize() {
            return 16384;
        }
    }

    private static class StubOutput implements Http2Parser.Output {
        private final HpackDecoder hpackDecoder = new HpackDecoder();
        private final StubHeaderEmitter emitter = new StubHeaderEmitter();
        private final List<Integer> headersEndCalls = new ArrayList<>();

        StubOutput() {
            hpackDecoder.setHeaderEmitter(emitter);
        }

        @Override
        public HpackDecoder getHpackDecoder() {
            return hpackDecoder;
        }

        @Override
        public ByteBuffer startRequestBodyFrame(int streamId, int dataLength, boolean endOfStream) {
            return null;
        }

        @Override
        public void endRequestBodyFrame(int streamId, int dataLength) {
        }

        @Override
        public void receivedEndOfStream(int streamId) {
        }

        @Override
        public void onSwallowedDataFramePayload(int streamId, int swallowedDataBytesCount) {
        }

        @Override
        public void headersStart(int streamId, boolean headersEndStream) {
            // Each new header block binds the emitter, as Http2UpgradeHandler.headersStart() does
            hpackDecoder.setHeaderEmitter(emitter);
        }

        @Override
        public void headersContinue(int payloadSize, boolean endOfHeaders) {
        }

        @Override
        public void headersEnd(int streamId, boolean endOfStream) {
            headersEndCalls.add(Integer.valueOf(streamId));
        }

        @Override
        public void reset(int streamId, long errorCode) {
        }

        @Override
        public void setting(Setting setting, long value) {
        }

        @Override
        public void settingsEnd(boolean ack) {
        }

        @Override
        public void pingReceive(byte[] payload, boolean ack) {
        }

        @Override
        public void goaway(int lastStreamId, long errorCode, String debugData) {
        }

        @Override
        public void incrementWindowSize(int streamId, int increment) {
        }

        @Override
        public void priorityUpdate(int prioritizedStreamID, Priority p) {
        }

        @Override
        public void onSwallowedUnknownFrame(int streamId, int frameTypeId, int flags, int size) {
        }

        @Override
        public void increaseOverheadCount(FrameType frameType) {
        }
    }

    private static class StubHeaderEmitter implements HpackDecoder.HeaderEmitter {
        private final List<List<String>> emitted = new ArrayList<>();
        private StreamException headerException;

        @Override
        public void emitHeader(String name, String value) {
            emitted.add(Arrays.asList(name, value));
        }

        @Override
        public void setHeaderException(StreamException streamException) {
            headerException = streamException;
        }

        @Override
        public void validateHeaders() throws StreamException {
            StreamException exception = headerException;
            headerException = null;
            if (exception != null) {
                throw exception;
            }
        }
    }
}