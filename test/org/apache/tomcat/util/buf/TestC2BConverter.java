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
package org.apache.tomcat.util.buf;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CoderResult;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.unittest.TesterLogValidationFilter;

public class TestC2BConverter {

    // U+1F600 as a surrogate pair, and a high surrogate that does not start a pair in the tests that use it
    private static final char HIGH = (char) 0xD83D;
    private static final char LOW = (char) 0xDE00;
    private static final char LONE_HIGH = (char) 0xD800;
    private static final String PAIR_UTF8 = "f09f9880";

    @Test
    public void testSlicedBuffers() throws Exception {
        C2BConverter conv = new C2BConverter(StandardCharsets.UTF_8);
        char[] chars = "xxabcd".toCharArray();
        byte[] bytes = new byte[8];
        // The output starts at index 4 of the array and holds no bytes yet
        ByteBuffer out = ByteBuffer.wrap(bytes, 4, 4).slice();
        out.limit(0);

        CharBuffer in = CharBuffer.wrap(chars, 2, 2).slice();
        conv.convert(in, out);
        Assert.assertEquals(2, in.position());
        Assert.assertEquals("6162", hex(out));

        // The same arrays again, so the converter reuses its own buffers
        in = CharBuffer.wrap(chars, 4, 2).slice();
        conv.convert(in, out);
        Assert.assertEquals(2, in.position());
        Assert.assertEquals("61626364", hex(out));
        Assert.assertArrayEquals(new byte[] { 0, 0, 0, 0, 'a', 'b', 'c', 'd' }, bytes);
    }


    /*
     * The output slice fills before all of the input slice has been converted.
     */
    @Test
    public void testSlicedBuffersOverflow() throws Exception {
        C2BConverter conv = new C2BConverter(StandardCharsets.UTF_8);
        byte[] bytes = new byte[10];
        ByteBuffer out = slicedOutput(bytes, 4, 4);

        CharBuffer in = slicedInput(2, 'a', 'b', 'c', 'd', 'e', 'f');
        conv.convert(in, out);
        Assert.assertEquals(4, in.position());
        Assert.assertEquals("61626364", hex(out));

        // The rest is converted once there is room in the output
        out.limit(0);
        conv.convert(in, out);
        Assert.assertEquals(6, in.position());
        Assert.assertEquals("6566", hex(out));
        Assert.assertArrayEquals(new byte[] { 0, 0, 0, 0, 'e', 'f', 'c', 'd', 0, 0 }, bytes);
    }


    /*
     * A surrogate pair split across input slices that start at different offsets in their arrays.
     */
    @Test
    public void testSlicedBuffersSplitSurrogatePair() throws Exception {
        C2BConverter conv = new C2BConverter(StandardCharsets.UTF_8);
        byte[] bytes = new byte[14];
        ByteBuffer out = slicedOutput(bytes, 4, 8);

        CharBuffer in = slicedInput(2, 'a', HIGH);
        conv.convert(in, out);
        Assert.assertEquals(2, in.position());
        Assert.assertTrue(conv.isUnderflow());
        Assert.assertEquals("61", hex(out));

        // No input to complete the pair, so the output is unchanged
        conv.convert(slicedInput(3), out);
        Assert.assertTrue(conv.isUnderflow());
        Assert.assertEquals("61", hex(out));

        in = slicedInput(3, LOW, 'b');
        conv.convert(in, out);
        Assert.assertEquals(2, in.position());
        Assert.assertFalse(conv.isUnderflow());
        Assert.assertEquals("61" + PAIR_UTF8 + "62", hex(out));
        // The slice is indexes 4 to 11 of the array. Nothing is written outside it.
        Assert.assertArrayEquals(new byte[] { 0, 0, 0, 0, 'a', (byte) 0xF0, (byte) 0x9F, (byte) 0x98, (byte) 0x80, 'b',
                0, 0, 0, 0 }, bytes);
    }


    /*
     * The output slice does not have room for a surrogate pair that was split across two input slices.
     */
    @Test
    public void testSlicedBuffersSplitSurrogatePairOutputFull() throws Exception {
        C2BConverter conv = new C2BConverter(StandardCharsets.UTF_8);
        byte[] bytes = new byte[10];
        ByteBuffer out = slicedOutput(bytes, 4, 4);

        conv.convert(slicedInput(2, 'a', HIGH), out);
        CharBuffer in = slicedInput(3, LOW, 'b');
        // Three bytes of room are not enough for the pair
        conv.convert(in, out);
        Assert.assertEquals("61", hex(out));
        Assert.assertEquals(1, in.position());
        Assert.assertTrue(conv.isUnderflow());

        out.limit(0);
        conv.convert(in, out);
        Assert.assertEquals(PAIR_UTF8, hex(out));
        Assert.assertEquals(1, in.position());
        Assert.assertFalse(conv.isUnderflow());

        out.limit(0);
        conv.convert(in, out);
        Assert.assertEquals("62", hex(out));
        Assert.assertEquals(2, in.position());
        // The slice is indexes 4 to 7 of the array. Nothing is written outside it.
        Assert.assertArrayEquals(new byte[] { 0, 0, 0, 0, 'b', (byte) 0x9F, (byte) 0x98, (byte) 0x80, 0, 0 }, bytes);
    }



    @Test
    public void testLeftoverKeptOverEmptyInputBuffer() throws Exception {
        C2BConverter conv = new C2BConverter(StandardCharsets.UTF_8);
        ByteBuffer out = emptyOutput(8);
        conv.convert(CharBuffer.wrap(new char[] { HIGH }), out);
        conv.convert(CharBuffer.wrap(new char[0]), out);
        Assert.assertTrue(conv.isUnderflow());
        conv.convert(CharBuffer.wrap(new char[] { LOW }), out);
        Assert.assertEquals(PAIR_UTF8, hex(out));
        Assert.assertFalse(conv.isUnderflow());
    }


    @Test
    public void testLeftoverKeptOverEmptyInputChunk() throws Exception {
        C2BConverter conv = new C2BConverter(StandardCharsets.UTF_8);
        ByteChunk out = new ByteChunk(8);
        conv.convert(chars(HIGH), out);
        conv.convert(chars(), out);
        Assert.assertTrue(conv.isUnderflow());
        conv.convert(chars(LOW), out);
        Assert.assertEquals(PAIR_UTF8, hex(out));
        Assert.assertFalse(conv.isUnderflow());
    }


    @Test
    public void testLeftoverCompletedFromInputChannel() throws Exception {
        C2BConverter conv = new C2BConverter(StandardCharsets.UTF_8);
        ByteChunk out = new ByteChunk(8);
        CharChunk in = chars(HIGH);
        conv.convert(in, out);
        Assert.assertTrue(conv.isUnderflow());
        // The input is empty so the converter has to read more from the
        // channel. The channel replaces the array behind the chunk.
        int[] reads = new int[1];
        in.setCharInputChannel(() -> {
            if (reads[0]++ > 0) {
                return -1;
            }
            in.setChars(new char[] { LOW, 'a' }, 0, 2);
            return 2;
        });
        conv.convert(in, out);
        Assert.assertEquals(1, reads[0]);
        Assert.assertEquals(PAIR_UTF8 + "61", hex(out));
        Assert.assertEquals(0, in.getLength());
        Assert.assertFalse(conv.isUnderflow());
    }


    @Test
    public void testLeftoverKeptWhenInputChannelFails() throws Exception {
        C2BConverter conv = new C2BConverter(StandardCharsets.UTF_8);
        ByteChunk out = new ByteChunk(8);
        CharChunk in = chars(HIGH);
        conv.convert(in, out);
        in.setCharInputChannel(() -> {
            throw new IOException();
        });
        try {
            conv.convert(in, out);
            Assert.fail();
        } catch (IOException expected) {
            // Expected
        }
        Assert.assertTrue(conv.isUnderflow());
        // A later call can still complete the held back character
        in.setCharInputChannel(null);
        in.setChars(new char[] { LOW }, 0, 1);
        conv.convert(in, out);
        Assert.assertEquals(PAIR_UTF8, hex(out));
        Assert.assertFalse(conv.isUnderflow());
    }


    @Test
    public void testOutputKeptWhenInputChannelFails() throws Exception {
        C2BConverter conv = new C2BConverter(StandardCharsets.UTF_8);
        ByteChunk out = new ByteChunk(8);
        CharChunk in = chars(HIGH);
        conv.convert(in, out);
        // The second high surrogate replaces the first, held back, one with
        // '?' and is then held back itself while more input is read
        in.setChars(new char[] { HIGH }, 0, 1);
        in.setCharInputChannel(() -> {
            throw new IOException();
        });
        try {
            conv.convert(in, out);
            Assert.fail();
        } catch (IOException expected) {
            // Expected
        }
        Assert.assertEquals("3f", hex(out));
        in.setCharInputChannel(null);
        in.setChars(new char[] { LOW }, 0, 1);
        conv.convert(in, out);
        Assert.assertEquals("3f" + PAIR_UTF8, hex(out));
        Assert.assertFalse(conv.isUnderflow());
    }


    @Test
    public void testLeftoverKeptWhenOutputFullBuffer() throws Exception {
        C2BConverter conv = new C2BConverter(StandardCharsets.UTF_8);
        ByteBuffer out = emptyOutput(4);
        conv.convert(CharBuffer.wrap(new char[] { 'a', HIGH }), out);
        CharBuffer in = CharBuffer.wrap(new char[] { LOW, 'b' });
        // Three bytes of room are not enough for the pair
        conv.convert(in, out);
        Assert.assertEquals("61", hex(out));
        Assert.assertEquals(1, in.remaining());
        Assert.assertTrue(conv.isUnderflow());

        out.clear().limit(0);
        conv.convert(in, out);
        Assert.assertEquals(PAIR_UTF8, hex(out));
        Assert.assertEquals(1, in.remaining());
        Assert.assertFalse(conv.isUnderflow());

        out.clear().limit(0);
        conv.convert(in, out);
        Assert.assertEquals("62", hex(out));
        Assert.assertEquals(0, in.remaining());
    }


    @Test
    public void testLeftoverKeptWhenOutputFullChunk() throws Exception {
        C2BConverter conv = new C2BConverter(StandardCharsets.UTF_8);
        ByteChunk out = new ByteChunk(4);
        conv.convert(chars('a', HIGH), out);
        CharChunk in = chars(LOW, 'b');
        // Three bytes of room are not enough for the pair
        conv.convert(in, out);
        Assert.assertEquals("61", hex(out));
        Assert.assertEquals(1, in.getLength());
        Assert.assertTrue(conv.isUnderflow());

        out.recycle();
        conv.convert(in, out);
        Assert.assertEquals(PAIR_UTF8, hex(out));
        Assert.assertEquals(1, in.getLength());
        Assert.assertFalse(conv.isUnderflow());

        out.recycle();
        conv.convert(in, out);
        Assert.assertEquals("62", hex(out));
        Assert.assertEquals(0, in.getLength());
    }


    @Test
    public void testMalformedLeftoverBeforePairBuffer() throws Exception {
        C2BConverter conv = new C2BConverter(StandardCharsets.UTF_8);
        ByteBuffer out = emptyOutput(8);
        conv.convert(CharBuffer.wrap(new char[] { 'a', LONE_HIGH }), out);
        conv.convert(CharBuffer.wrap(new char[] { HIGH, LOW }), out);
        Assert.assertEquals(jdk('a', LONE_HIGH, HIGH, LOW), hex(out));
        Assert.assertFalse(conv.isUnderflow());
    }


    @Test
    public void testMalformedLeftoverBeforePairChunk() throws Exception {
        C2BConverter conv = new C2BConverter(StandardCharsets.UTF_8);
        ByteChunk out = new ByteChunk(8);
        conv.convert(chars('a', LONE_HIGH), out);
        conv.convert(chars(HIGH, LOW), out);
        Assert.assertEquals(jdk('a', LONE_HIGH, HIGH, LOW), hex(out));
        Assert.assertFalse(conv.isUnderflow());
    }



    /*
     * A held back high surrogate is followed by another high surrogate. The first is not part of a pair so it is
     * replaced, and the second is held back in turn. The byte written for the first one has to be kept.
     */
    @Test
    public void testOutputKeptWhenLeftoverReplacedBuffer() throws Exception {
        C2BConverter conv = new C2BConverter(StandardCharsets.UTF_8);
        ByteBuffer out = emptyOutput(8);
        conv.convert(CharBuffer.wrap(new char[] { 'a', LONE_HIGH }), out);
        CharBuffer in = CharBuffer.wrap(new char[] { HIGH });
        conv.convert(in, out);
        Assert.assertEquals("613f", hex(out));
        Assert.assertEquals(0, in.remaining());
        Assert.assertTrue(conv.isUnderflow());

        conv.convert(CharBuffer.wrap(new char[] { LOW }), out);
        Assert.assertEquals("613f" + PAIR_UTF8, hex(out));
        Assert.assertFalse(conv.isUnderflow());
    }


    @Test
    public void testOutputKeptWhenLeftoverReplacedChunk() throws Exception {
        C2BConverter conv = new C2BConverter(StandardCharsets.UTF_8);
        ByteChunk out = new ByteChunk(8);
        conv.convert(chars('a', LONE_HIGH), out);
        CharChunk in = chars(HIGH);
        conv.convert(in, out);
        Assert.assertEquals("613f", hex(out));
        Assert.assertEquals(0, in.getLength());
        Assert.assertTrue(conv.isUnderflow());

        conv.convert(chars(LOW), out);
        Assert.assertEquals("613f" + PAIR_UTF8, hex(out));
        Assert.assertFalse(conv.isUnderflow());
    }


    /*
     * A held back high surrogate is followed by a two byte character when the output has one byte of room. The high
     * surrogate is replaced, which fills the output, and the character is held back. The byte written for the high
     * surrogate has to be kept.
     */
    @Test
    public void testOutputKeptWhenLeftoverReplacedAndOutputFullBuffer() throws Exception {
        C2BConverter conv = new C2BConverter(StandardCharsets.UTF_8);
        ByteBuffer out = emptyOutput(2);
        conv.convert(CharBuffer.wrap(new char[] { 'a', LONE_HIGH }), out);
        CharBuffer in = CharBuffer.wrap(new char[] { '\u00e9', 'b' });
        conv.convert(in, out);
        Assert.assertEquals("613f", hex(out));
        Assert.assertEquals(1, in.remaining());
        Assert.assertTrue(conv.isUnderflow());

        out.clear().limit(0);
        conv.convert(in, out);
        Assert.assertEquals("c3a9", hex(out));
        Assert.assertEquals(1, in.remaining());
        Assert.assertFalse(conv.isUnderflow());

        out.clear().limit(0);
        conv.convert(in, out);
        Assert.assertEquals("62", hex(out));
        Assert.assertEquals(0, in.remaining());
    }


    @Test
    public void testOutputKeptWhenLeftoverReplacedAndOutputFullChunk() throws Exception {
        C2BConverter conv = new C2BConverter(StandardCharsets.UTF_8);
        ByteChunk out = new ByteChunk(2);
        conv.convert(chars('a', LONE_HIGH), out);
        CharChunk in = chars('\u00e9', 'b');
        conv.convert(in, out);
        Assert.assertEquals("613f", hex(out));
        Assert.assertEquals(1, in.getLength());
        Assert.assertTrue(conv.isUnderflow());

        out.recycle();
        conv.convert(in, out);
        Assert.assertEquals("c3a9", hex(out));
        Assert.assertEquals(1, in.getLength());
        Assert.assertFalse(conv.isUnderflow());

        out.recycle();
        conv.convert(in, out);
        Assert.assertEquals("62", hex(out));
        Assert.assertEquals(0, in.getLength());
    }


    @Test
    public void testGetCharset() {
        Assert.assertEquals(StandardCharsets.ISO_8859_1, new C2BConverter(StandardCharsets.ISO_8859_1).getCharset());
    }


    @Test
    public void testHeldBackCharacterBuffer() throws Exception {
        C2BConverter conv = new C2BConverter(StandardCharsets.UTF_8);
        ByteBuffer out = emptyOutput(8);
        CharBuffer in = CharBuffer.wrap(new char[] { 'a', HIGH });
        conv.convert(in, out);
        Assert.assertEquals("61", hex(out));
        Assert.assertEquals(0, in.remaining());
        Assert.assertTrue(conv.isUnderflow());
        // The pair is completed in a different output array
        ByteBuffer other = emptyOutput(8);
        conv.convert(CharBuffer.wrap(new char[] { LOW, 'b' }), other);
        Assert.assertEquals(PAIR_UTF8 + "62", hex(other));
        Assert.assertFalse(conv.isUnderflow());
    }


    @Test
    public void testHeldBackCharacterChunk() throws Exception {
        C2BConverter conv = new C2BConverter(StandardCharsets.UTF_8);
        ByteChunk out = new ByteChunk(8);
        CharChunk in = chars('a', HIGH);
        conv.convert(in, out);
        Assert.assertEquals("61", hex(out));
        Assert.assertEquals(0, in.getLength());
        Assert.assertTrue(conv.isUnderflow());
        // The pair is completed in a different output array
        ByteChunk other = new ByteChunk(8);
        conv.convert(chars(LOW, 'b'), other);
        Assert.assertEquals(PAIR_UTF8 + "62", hex(other));
        Assert.assertFalse(conv.isUnderflow());
    }


    @Test
    public void testOverflowBuffer() throws Exception {
        C2BConverter conv = new C2BConverter(StandardCharsets.UTF_8);
        ByteBuffer out = emptyOutput(2);
        CharBuffer in = CharBuffer.wrap("abc".toCharArray());
        conv.convert(in, out);
        Assert.assertEquals("6162", hex(out));
        Assert.assertEquals(1, in.remaining());
        Assert.assertFalse(conv.isUnderflow());
    }


    @Test
    public void testOverflowChunk() throws Exception {
        C2BConverter conv = new C2BConverter(StandardCharsets.UTF_8);
        ByteChunk out = new ByteChunk(2);
        CharChunk in = chars('a', 'b', 'c');
        conv.convert(in, out);
        Assert.assertEquals("6162", hex(out));
        Assert.assertEquals(1, in.getLength());
        Assert.assertFalse(conv.isUnderflow());
    }


    @Test
    public void testReusedInputArrayBuffer() throws Exception {
        C2BConverter conv = new C2BConverter(StandardCharsets.UTF_8);
        ByteBuffer out = emptyOutput(16);
        char[] array = "abcdef".toCharArray();
        conv.convert(CharBuffer.wrap(array, 2, 2), out);
        Assert.assertEquals("6364", hex(out));
        // The same array, starting before and ending after the previous input
        CharBuffer in = CharBuffer.wrap(array);
        conv.convert(in, out);
        Assert.assertEquals("6364" + "616263646566", hex(out));
        Assert.assertEquals(0, in.remaining());
        // The same array, starting and ending before the end of the previous input
        in = CharBuffer.wrap(array, 1, 2);
        conv.convert(in, out);
        Assert.assertEquals("6364" + "616263646566" + "6263", hex(out));
        Assert.assertEquals(0, in.remaining());
        Assert.assertFalse(conv.isUnderflow());
    }


    @Test
    public void testReusedInputArrayChunk() throws Exception {
        C2BConverter conv = new C2BConverter(StandardCharsets.UTF_8);
        ByteChunk out = new ByteChunk(16);
        char[] array = "abcdef".toCharArray();
        CharChunk in = new CharChunk();
        in.setChars(array, 2, 2);
        conv.convert(in, out);
        Assert.assertEquals("6364", hex(out));
        // The same array, starting before and ending after the previous input
        in.setChars(array, 0, 6);
        conv.convert(in, out);
        Assert.assertEquals("6364" + "616263646566", hex(out));
        Assert.assertEquals(0, in.getLength());
        // The same array, starting and ending before the end of the previous input
        in.setChars(array, 1, 2);
        conv.convert(in, out);
        Assert.assertEquals("6364" + "616263646566" + "6263", hex(out));
        Assert.assertEquals(0, in.getLength());
        Assert.assertFalse(conv.isUnderflow());
    }


    @Test
    public void testUnmappableReplacedBuffer() throws Exception {
        C2BConverter conv = new C2BConverter(StandardCharsets.ISO_8859_1);
        ByteBuffer out = emptyOutput(8);
        // Neither the euro sign nor U+1F600 can be encoded and each is replaced with one question mark
        CharBuffer in = CharBuffer.wrap(new char[] { 'a', '\u20ac', 'b', HIGH, LOW, 'c' });
        conv.convert(in, out);
        Assert.assertEquals("613f623f63", hex(out));
        Assert.assertEquals(0, in.remaining());
        Assert.assertFalse(conv.isUnderflow());
    }


    @Test
    public void testUnmappableReplacedChunk() throws Exception {
        C2BConverter conv = new C2BConverter(StandardCharsets.ISO_8859_1);
        ByteChunk out = new ByteChunk(8);
        // Neither the euro sign nor U+1F600 can be encoded and each is replaced with one question mark
        CharChunk in = chars('a', '\u20ac', 'b', HIGH, LOW, 'c');
        conv.convert(in, out);
        Assert.assertEquals("613f623f63", hex(out));
        Assert.assertEquals(0, in.getLength());
        Assert.assertFalse(conv.isUnderflow());
    }


    @Test
    public void testRecycleDropsHeldBackCharacter() throws Exception {
        C2BConverter conv = new C2BConverter(StandardCharsets.UTF_8);
        ByteBuffer out = emptyOutput(8);
        conv.convert(CharBuffer.wrap(new char[] { HIGH }), out);
        Assert.assertTrue(conv.isUnderflow());
        conv.recycle();
        Assert.assertFalse(conv.isUnderflow());
        // Without the high surrogate, the low surrogate is malformed and is replaced
        conv.convert(CharBuffer.wrap(new char[] { LOW }), out);
        Assert.assertEquals("3f", hex(out));
    }


    @Test
    public void testRecycleEncoderResetFails() throws Exception {
        C2BConverter conv = new C2BConverter(new ResetFailsCharset());
        ByteBuffer out = emptyOutput(8);
        conv.convert(CharBuffer.wrap(new char[] { HIGH }), out);
        Assert.assertTrue(conv.isUnderflow());

        // Hold a reference so the filter is not lost when the logger is garbage collected
        String loggerName = C2BConverter.class.getName();
        Logger logger = Logger.getLogger(loggerName);
        try {
            // The log message is localized so only look for the name of the character set in it
            TesterLogValidationFilter filter = TesterLogValidationFilter.add(Level.WARNING, "x-test-reset-fails",
                    "IllegalStateException", loggerName);
            conv.recycle();
            Assert.assertEquals(1, filter.getMessageCount());
        } finally {
            logger.setFilter(null);
        }
        // The held back character is dropped even though the encoder could not be reset
        Assert.assertFalse(conv.isUnderflow());
    }


    /*
     * Encodes each char as its low byte, holds back a high surrogate until more input arrives, and fails when it is
     * reset.
     */
    private static class ResetFailsCharset extends Charset {

        ResetFailsCharset() {
            super("x-test-reset-fails", null);
        }

        @Override
        public boolean contains(Charset cs) {
            return false;
        }

        @Override
        public CharsetDecoder newDecoder() {
            return StandardCharsets.ISO_8859_1.newDecoder();
        }

        @Override
        public CharsetEncoder newEncoder() {
            return new CharsetEncoder(this, 1, 1) {

                @Override
                protected CoderResult encodeLoop(CharBuffer in, ByteBuffer out) {
                    while (in.hasRemaining()) {
                        if (Character.isHighSurrogate(in.get(in.position())) && in.remaining() == 1) {
                            return CoderResult.UNDERFLOW;
                        }
                        if (!out.hasRemaining()) {
                            return CoderResult.OVERFLOW;
                        }
                        out.put((byte) in.get());
                    }
                    return CoderResult.UNDERFLOW;
                }

                @Override
                protected void implReset() {
                    throw new IllegalStateException();
                }
            };
        }
    }


    private static ByteBuffer emptyOutput(int capacity) {
        ByteBuffer bb = ByteBuffer.allocate(capacity);
        bb.limit(0);
        return bb;
    }


    /*
     * An output buffer that holds no bytes yet and that is a slice of the given array, starting at the given offset.
     */
    private static ByteBuffer slicedOutput(byte[] array, int offset, int capacity) {
        ByteBuffer bb = ByteBuffer.wrap(array, offset, capacity).slice();
        bb.limit(0);
        return bb;
    }


    /*
     * An input buffer of the given chars that is a slice of a larger array, starting at the given offset.
     */
    private static CharBuffer slicedInput(int offset, char... chars) {
        char[] array = new char[offset + chars.length + 1];
        Arrays.fill(array, 'x');
        System.arraycopy(chars, 0, array, offset, chars.length);
        return CharBuffer.wrap(array, offset, chars.length).slice();
    }


    private static CharChunk chars(char... chars) {
        CharChunk cc = new CharChunk(chars.length);
        cc.setChars(chars, 0, chars.length);
        return cc;
    }


    private static String jdk(char... chars) {
        return HexUtils.toHexString(new String(chars).getBytes(StandardCharsets.UTF_8));
    }


    private static String hex(ByteChunk bc) {
        return HexUtils.toHexString(Arrays.copyOfRange(bc.getBuffer(), bc.getStart(), bc.getEnd()));
    }


    private static String hex(ByteBuffer bb) {
        return HexUtils.toHexString(Arrays.copyOfRange(bb.array(), bb.arrayOffset() + bb.position(),
                bb.arrayOffset() + bb.limit()));
    }
}
