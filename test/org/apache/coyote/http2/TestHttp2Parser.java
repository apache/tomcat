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

    /*
     * Undecoded bytes left behind by an abandoned header block must not leak into the next
     * header block on the same connection. An HPACK field truncated at the end of a header
     * block, combined with a header validation error, is entirely under client control. If
     * the stale bytes are not cleared, the next block is decoded as a continuation of the
     * abandoned one and the headers of the subsequent requests on the connection are
     * corrupted.
     */
    @Test
    public void testStaleBytesDoNotLeakIntoNextHeaderBlock() throws Exception {
        byte[] block1 = concat(
                literal(":method", "POST"),
                literal(":scheme", "http"),
                literal(":path", "/three"),
                literal(":authority", "localhost"),
                truncatedField());
        byte[] block2 = validBlock();

        StubOutput output = new StubOutput();
        Http2Parser parser = new Http2Parser("-1", new StubInput(concat(
                frame(3, FRAME_TYPE_HEADERS, FLAG_END_HEADERS, block1),
                frame(5, FRAME_TYPE_HEADERS, FLAG_END_HEADERS, block2))), output);

        // The first block fails validation after its decoded part has been emitted
        output.emitter.setHeaderException(
                new StreamException("Simulated header error", Http2Error.ENHANCE_YOUR_CALM, 3));
        try {
            parser.readFrame();
            Assert.fail("Expected a StreamException for the first header block");
        } catch (StreamException expected) {
            // expected
        }
        // The failed block must not have been completed
        Assert.assertTrue(output.headersEndCalls.isEmpty());

        // The second block must be decoded on its own. Without the clean up after the failed
        // block, the bytes of the truncated field are prepended to it.
        output.emitter.emitted.clear();
        Assert.assertTrue(parser.readFrame());
        List<Integer> list = new ArrayList<>();
        list.add(Integer.valueOf(5));
        Assert.assertEquals(list, output.headersEndCalls);
        Assert.assertEquals(validBlockHeaders(), output.emitter.emitted);
    }

    /*
     * As {@link #testStaleBytesDoNotLeakIntoNextHeaderBlock()}, but the abandoned block ends
     * with a CONTINUATION frame.
     */
    @Test
    public void testStaleBytesDoNotLeakIntoNextHeaderBlockWithContinuation() throws Exception {
        byte[] block1Part1 = concat(
                literal(":method", "POST"),
                literal(":scheme", "http"),
                literal(":path", "/three"),
                literal(":authority", "localhost"));
        byte[] block1Part2 = truncatedField();
        byte[] block2 = validBlock();

        StubOutput output = new StubOutput();
        Http2Parser parser = new Http2Parser("-1", new StubInput(concat(
                frame(3, FRAME_TYPE_HEADERS, 0x00, block1Part1),
                frame(3, FRAME_TYPE_CONTINUATION, FLAG_END_HEADERS, block1Part2),
                frame(5, FRAME_TYPE_HEADERS, FLAG_END_HEADERS, block2))), output);

        output.emitter.setHeaderException(
                new StreamException("Simulated header error", Http2Error.ENHANCE_YOUR_CALM, 3));
        // The HEADERS frame without END_HEADERS is processed without validation
        Assert.assertTrue(parser.readFrame());
        // The CONTINUATION frame with END_HEADERS fails validation
        try {
            parser.readFrame();
            Assert.fail("Expected a StreamException for the CONTINUATION frame");
        } catch (StreamException expected) {
            // expected
        }
        Assert.assertTrue(output.headersEndCalls.isEmpty());

        output.emitter.emitted.clear();
        Assert.assertTrue(parser.readFrame());
        List<Integer> list = new ArrayList<>();
        list.add(Integer.valueOf(5));
        Assert.assertEquals(list, output.headersEndCalls);
        Assert.assertEquals(validBlockHeaders(), output.emitter.emitted);
    }

    private static byte[] validBlock() {
        return concat(
                literal(":method", "POST"),
                literal(":scheme", "http"),
                literal(":path", "/two"),
                literal(":authority", "localhost"));
    }

    private static List<List<String>> validBlockHeaders() {
        List<List<String>> list = new ArrayList<>();
        list.add(Arrays.asList(":method", "POST"));
        list.add(Arrays.asList(":scheme", "http"));
        list.add(Arrays.asList(":path", "/two"));
        list.add(Arrays.asList(":authority", "localhost"));
        return list;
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