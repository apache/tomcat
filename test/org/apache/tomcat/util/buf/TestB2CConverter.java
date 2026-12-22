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
package org.apache.tomcat.util.buf;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnmappableCharacterException;
import java.util.Arrays;
import java.util.Locale;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.connector.InputBuffer;

public class TestB2CConverter {

    private static final byte[] UTF16_MESSAGE =
            new byte[] {-2, -1, 0, 65, 0, 66, 0, 67};

    private static final byte[] UTF8_INVALID = new byte[] {-8, -69, -73, -77};

    private static final byte[] UTF8_PARTIAL = new byte[] {-50};

    @Test
    public void testSingleMessage() throws Exception {
        testMessages(1);
    }

    @Test
    public void testTwoMessage() throws Exception {
        testMessages(2);
    }

    @Test
    public void testManyMessage() throws Exception {
        testMessages(10);
    }

    private void testMessages(int msgCount) throws Exception {
        B2CConverter conv = new B2CConverter(StandardCharsets.UTF_16);

        ByteChunk bc = new ByteChunk();
        CharChunk cc = new CharChunk(32);


        for (int i = 0; i < msgCount; i++) {
            bc.append(UTF16_MESSAGE, 0, UTF16_MESSAGE.length);
            conv.convert(bc, cc, true);
            Assert.assertEquals("ABC", cc.toString());
            bc.recycle();
            cc.recycle();
            conv.recycle();
        }

        System.out.println(cc);
    }

    @Test
    public void testLeftoverSize() {
        float maxLeftover = 0;
        String charsetName = "UNSET";
        for (Charset charset : Charset.availableCharsets().values()) {
            float leftover;
            if (charset.name().toLowerCase(Locale.ENGLISH).startsWith("x-")) {
                // Non-standard charset that browsers won't be using
                // Likely something used internally by the JRE
                continue;
            }
            try {
                leftover = charset.newEncoder().maxBytesPerChar();
            } catch (UnsupportedOperationException uoe) {
                // Skip it
                continue;
            }
            if (leftover > maxLeftover) {
                maxLeftover = leftover;
                charsetName = charset.name();
            }
        }
        Assert.assertTrue("Limit needs to be at least " + maxLeftover +
                " (used in charset '" + charsetName + "')",
                maxLeftover <= B2CConverter.LEFTOVER_SIZE);
    }

    @Test(expected=MalformedInputException.class)
    public void testBug54602a() throws Exception {
        // Check invalid input is rejected straight away
        B2CConverter conv = new B2CConverter(StandardCharsets.UTF_8);
        ByteChunk bc = new ByteChunk();
        CharChunk cc = new CharChunk();

        bc.append(UTF8_INVALID, 0, UTF8_INVALID.length);
        cc.allocate(bc.getLength(), -1);

        conv.convert(bc, cc, false);
    }

    @Test(expected=MalformedInputException.class)
    public void testBug54602b() throws Exception {
        // Check partial input is rejected
        B2CConverter conv = new B2CConverter(StandardCharsets.UTF_8);
        ByteChunk bc = new ByteChunk();
        CharChunk cc = new CharChunk();

        bc.append(UTF8_PARTIAL, 0, UTF8_PARTIAL.length);
        cc.allocate(bc.getLength(), -1);

        conv.convert(bc, cc, true);
    }

    @Test
    public void testBug54602c() throws Exception {
        // Check partial input is rejected once it is known to be all available
        B2CConverter conv = new B2CConverter(StandardCharsets.UTF_8);
        ByteChunk bc = new ByteChunk();
        CharChunk cc = new CharChunk();

        bc.append(UTF8_PARTIAL, 0, UTF8_PARTIAL.length);
        cc.allocate(bc.getLength(), -1);

        conv.convert(bc, cc, false);

        MalformedInputException e = null;
        try {
            conv.convert(bc, cc, true);
        } catch (MalformedInputException mie) {
            e = mie;
        }
        Assert.assertNotNull(e);
        // The length reported is that of the bytes that were held back
        Assert.assertEquals(UTF8_PARTIAL.length, e.getInputLength());
    }


    @Test
    public void testLeftoverChunk() throws Exception {
        // E2 8C A8 is the "keyboard" character
        B2CConverter conv = new B2CConverter(StandardCharsets.UTF_8);
        ByteChunk bc = new ByteChunk();
        CharChunk cc = new CharChunk();
        cc.allocate(1, -1);

        bc.append((byte) 0x41);

        bc.append((byte) 0xE2);
        conv.convert(bc, cc, false);
        Assert.assertEquals(1, cc.getLength());

        bc.append((byte) 0x8C);
        conv.convert(bc, cc, false);
        Assert.assertEquals(1, cc.getLength());

        bc.append((byte) 0xA8);
        conv.convert(bc, cc, true);
        // Expect overflow so while all 3 bytes are present, they aren't converted
        Assert.assertEquals(1, cc.getLength());

        cc.setLimit(2);
        cc.makeSpace(2);
        conv.convert(bc, cc, true);
        Assert.assertEquals("A\u2328", cc.toString());
    }


    @Test
    public void testLeftoverBuffer() throws Exception {
        // E2 8C A8 is the "keyboard" character
        // Note: UTF-8 decoder behaviour in 9.0.x is different to 10.1.x onwards
        B2CConverter conv = new B2CConverter(StandardCharsets.UTF_8);
        ByteBuffer bb = ByteBuffer.allocate(8);
        CharBuffer cb = newCharBuffer(1);
        TesterInputBuffer ib = new TesterInputBuffer(bb);

        bb.put((byte) 0x41);
        bb.flip();

        conv.convert(bb, cb, ib, false);
        assertCharBufferEquals("A", cb);

        // Triggers overflow since cb is full
        bb.clear();
        bb.put((byte) 0xE2);
        bb.flip();
        conv.convert(bb, cb, ib, false);
        assertCharBufferEquals("A", cb);

        // NO-OP (still overflow)
        conv.convert(bb, cb, ib, false);
        assertCharBufferEquals("A", cb);

        // Further decodes will be NO-OPs until cb is expanded.

        // Provide 2nd byte of 3 byte character. Not read as decoder still returns overflow.
        ib.setNextRealBytes(new byte[] { (byte) 0x8C });
        conv.convert(bb, cb, ib, false);
        assertCharBufferEquals("A", cb);

        // Provide final byte of 3 byte character. Still not read as decoder still returns overflow.
        ib.setNextRealBytes(new byte[] { (byte) 0x8C, (byte) 0xA8 });
        conv.convert(bb, cb, ib, false);
        assertCharBufferEquals("A", cb);

        cb = newCharBuffer(2);
        cb.limit(cb.capacity());
        cb.put('A');
        cb.limit(1);
        conv.convert(bb, cb, ib, false);
        assertCharBufferEquals("A\u2328", cb);
    }


    @Test
    public void testOverflowWithLargeReadBuffer() throws Exception {
        // Test range of input sizes from default (8kB) to 12kB.
        for (int i = 0; i < 4096; i++) {
            B2CConverter conv = new B2CConverter(StandardCharsets.UTF_8);
            byte[] bytes = new byte[InputBuffer.DEFAULT_BUFFER_SIZE + i];
            Arrays.fill(bytes, (byte) '0');
            ByteBuffer bb = ByteBuffer.wrap(bytes);
            CharBuffer cb = newCharBuffer(InputBuffer.DEFAULT_BUFFER_SIZE);
            TesterInputBuffer ib = new TesterInputBuffer(bb);

            conv.convert(bb, cb, ib, false);

            Assert.assertEquals(InputBuffer.DEFAULT_BUFFER_SIZE, cb.remaining());
            Assert.assertEquals(InputBuffer.DEFAULT_BUFFER_SIZE, bb.position());
            Assert.assertEquals(bytes.length - InputBuffer.DEFAULT_BUFFER_SIZE, bb.remaining());
        }
    }


    /*
     * The bytes of a complete character that does not fit in the output must be left for the caller to convert once
     * there is more space.
     */
    @Test
    public void testOverflowWithCompleteCharacter() throws Exception {
        for (String character : new String[] { "b", "\u2328", "\uD83D\uDE00" }) {
            B2CConverter conv = new B2CConverter(StandardCharsets.UTF_8);
            byte[] bytes = character.getBytes(StandardCharsets.UTF_8);
            ByteBuffer bb = ByteBuffer.wrap(bytes);
            CharBuffer cb = newCharBuffer(character.length() - 1);
            TesterInputBuffer ib = new TesterInputBuffer(bb);

            conv.convert(bb, cb, ib, false);
            assertCharBufferEquals("", cb);
            Assert.assertEquals(bytes.length, bb.remaining());

            cb = newCharBuffer(character.length());
            conv.convert(bb, cb, ib, true);
            assertCharBufferEquals(character, cb);
            Assert.assertEquals(0, bb.remaining());
        }
    }


    @Test
    public void testLeftoverChunkWithTrailingBytes() throws Exception {
        B2CConverter conv = new B2CConverter(StandardCharsets.UTF_8);
        ByteChunk bc = new ByteChunk();
        CharChunk cc = new CharChunk();
        cc.allocate(4, -1);

        bc.append((byte) 0x41);
        bc.append((byte) 0xE2);
        conv.convert(bc, cc, false);

        bc.append((byte) 0x8C);
        conv.convert(bc, cc, false);

        bc.append((byte) 0xA8);
        bc.append((byte) 0x42);
        conv.convert(bc, cc, true);

        Assert.assertEquals("A\u2328B", cc.toString());
    }


    @Test
    public void testLeftoverChunkMalformed() throws Exception {
        B2CConverter conv = new B2CConverter(StandardCharsets.UTF_8, true);
        ByteChunk bc = new ByteChunk();
        CharChunk cc = new CharChunk();
        cc.allocate(4, -1);

        bc.append((byte) 0x41);
        bc.append((byte) 0xE2);
        conv.convert(bc, cc, false);

        bc.append((byte) 0x42);
        conv.convert(bc, cc, true);

        Assert.assertEquals("A\ufffdB", cc.toString());
    }


    @Test
    public void testLeftoverChunkMalformedAtEnd() throws Exception {
        B2CConverter conv = new B2CConverter(StandardCharsets.UTF_8, true);
        ByteChunk bc = new ByteChunk();
        CharChunk cc = new CharChunk();
        cc.allocate(4, -1);

        bc.append((byte) 0x41);
        bc.append((byte) 0xE2);
        conv.convert(bc, cc, true);

        Assert.assertEquals("A\ufffd", cc.toString());
    }


    @Test
    public void testBug54602d() throws Exception {
        B2CConverter conv = new B2CConverter(StandardCharsets.UTF_8);
        ByteBuffer bb = ByteBuffer.allocate(4);
        CharBuffer cb = newCharBuffer(4);
        TesterInputBuffer ib = new TesterInputBuffer(bb);

        bb.put(UTF8_PARTIAL);
        bb.flip();
        conv.convert(bb, cb, ib, false);
        assertCharBufferEquals("", cb);

        conv.convert(bb, cb, ib, false);
        assertCharBufferEquals("", cb);

        MalformedInputException e = null;
        try {
            conv.convert(bb, cb, ib, true);
        } catch (MalformedInputException mie) {
            e = mie;
        }
        Assert.assertNotNull(e);
        // The length reported is that of the bytes that were held back
        Assert.assertEquals(UTF8_PARTIAL.length, e.getInputLength());
    }


    @Test(timeout = 1000)
    public void testLeftoverBufferWithBufferedContinuationBytes() throws Exception {
        B2CConverter conv = new B2CConverter(StandardCharsets.UTF_8);
        ByteBuffer bb = ByteBuffer.wrap(new byte[] { (byte) 0xE2 });
        CharBuffer cb = newCharBuffer(4);
        TesterInputBuffer ib = new TesterInputBuffer(bb);

        conv.convert(bb, cb, ib, false);

        bb = ByteBuffer.wrap(new byte[] { (byte) 0x8C, (byte) 0xA8, (byte) 0x42 });
        ib.setByteBuffer(bb);
        conv.convert(bb, cb, ib, true);

        assertCharBufferEquals("\u2328B", cb);
    }


    @Test
    public void testLeftoverBufferRefillWithTrailingBytes() throws Exception {
        B2CConverter conv = new B2CConverter(StandardCharsets.UTF_8);
        ByteBuffer bb = ByteBuffer.allocate(8);
        CharBuffer cb = newCharBuffer(4);
        TesterInputBuffer ib = new TesterInputBuffer(bb);

        bb.put((byte) 0xE2);
        bb.flip();
        conv.convert(bb, cb, ib, false);

        ib.setNextRealBytes(new byte[] { (byte) 0x8C, (byte) 0xA8, (byte) 0x42 });
        conv.convert(bb, cb, ib, true);

        assertCharBufferEquals("\u2328B", cb);
    }


    @Test
    public void testLeftoverBufferRefillWithReplacementBuffer() throws Exception {
        B2CConverter conv = new B2CConverter(StandardCharsets.UTF_8);
        ByteBuffer bb = ByteBuffer.allocate(8);
        CharBuffer cb = newCharBuffer(4);
        TesterInputBuffer ib = new TesterInputBuffer(bb);

        bb.put((byte) 0xE2);
        bb.flip();
        conv.convert(bb, cb, ib, false);

        ib.replaceNextByteBuffer(new byte[] { (byte) 0x8C, (byte) 0xA8, (byte) 0x42 });
        conv.convert(bb, cb, ib, true);

        assertCharBufferEquals("\u2328B", cb);
    }


    @Test
    public void testSlicedBuffers() throws Exception {
        B2CConverter conv = new B2CConverter(StandardCharsets.UTF_8);
        // "a", then U+00E9 (C3 A9) split over two calls, then "b"
        byte[] bytes = new byte[] { 'x', 'x', 'a', (byte) 0xC3, (byte) 0xA9, 'b' };
        char[] chars = new char[8];
        // The output starts at index 4 of the array and holds no chars yet
        CharBuffer cb = CharBuffer.wrap(chars, 4, 4).slice();
        cb.limit(0);

        ByteBuffer bb = ByteBuffer.wrap(bytes, 2, 2).slice();
        TesterInputBuffer ib = new TesterInputBuffer(bb);
        conv.convert(bb, cb, ib, false);
        Assert.assertEquals(0, bb.remaining());
        assertCharBufferEquals("a", cb);

        // The same arrays again, so the converter reuses its own buffers. It completes the held back character first.
        bb = ByteBuffer.wrap(bytes, 4, 2).slice();
        conv.convert(bb, cb, ib, false);
        Assert.assertEquals(0, bb.remaining());
        assertCharBufferEquals("a" + (char) 0xE9 + "b", cb);
        Assert.assertArrayEquals(new char[] { 0, 0, 0, 0, 'a', (char) 0xE9, 'b', 0 }, chars);
    }


    @Test
    public void testSlicedBuffersNoLeftovers() throws Exception {
        B2CConverter conv = new B2CConverter(StandardCharsets.UTF_8);
        byte[] bytes = new byte[] { 'x', 'x', 'a', 'b', 'c', 'd' };
        char[] chars = new char[8];
        // The output starts at index 4 of the array and holds no chars yet
        CharBuffer cb = CharBuffer.wrap(chars, 4, 4).slice();
        cb.limit(0);

        ByteBuffer bb = ByteBuffer.wrap(bytes, 2, 2).slice();
        TesterInputBuffer ib = new TesterInputBuffer(bb);
        conv.convert(bb, cb, ib, false);
        Assert.assertEquals(0, bb.remaining());
        assertCharBufferEquals("ab", cb);

        // The same arrays again, so the converter reuses its own buffers. There is no held back character.
        bb = ByteBuffer.wrap(bytes, 4, 2).slice();
        conv.convert(bb, cb, ib, false);
        Assert.assertEquals(0, bb.remaining());
        assertCharBufferEquals("abcd", cb);
        Assert.assertArrayEquals(new char[] { 0, 0, 0, 0, 'a', 'b', 'c', 'd' }, chars);
    }


    @Test
    public void testSlicedBuffersOverflow() throws Exception {
        B2CConverter conv = new B2CConverter(StandardCharsets.UTF_8);
        byte[] bytes = new byte[] { 'x', 'x', 'a', 'b' };
        char[] chars = new char[4];
        // The output starts at index 2 of the array and has room for one of the two chars
        CharBuffer cb = CharBuffer.wrap(chars, 2, 1).slice();
        cb.limit(0);

        ByteBuffer bb = ByteBuffer.wrap(bytes, 2, 2).slice();
        conv.convert(bb, cb, new TesterInputBuffer(bb), false);
        // The input position and the output limit are relative to the slices
        Assert.assertEquals(1, bb.position());
        Assert.assertEquals(1, bb.remaining());
        Assert.assertEquals(1, cb.limit());
        assertCharBufferEquals("a", cb);
        Assert.assertArrayEquals(new char[] { 0, 0, 'a', 0 }, chars);
    }


    @Test
    public void testGetCharsetByName() throws Exception {
        Assert.assertEquals(StandardCharsets.UTF_8, B2CConverter.getCharset("UTF-8"));
        Assert.assertEquals(StandardCharsets.ISO_8859_1, new B2CConverter(StandardCharsets.ISO_8859_1).getCharset());
    }


    @Test(expected = UnsupportedEncodingException.class)
    public void testGetCharsetByNameUnknown() throws Exception {
        B2CConverter.getCharset("x-does-not-exist");
    }


    @Test
    public void testChunkOtherInputArray() throws Exception {
        B2CConverter conv = new B2CConverter(StandardCharsets.UTF_8);
        CharChunk cc = new CharChunk(8);
        conv.convert(bytes('a'), cc, false);
        conv.convert(bytes('b'), cc, false);
        Assert.assertEquals("ab", cc.toString());
    }


    @Test
    public void testChunkOverflow() throws Exception {
        B2CConverter conv = new B2CConverter(StandardCharsets.UTF_8);
        CharChunk cc = new CharChunk(1);
        ByteChunk bc = bytes('a', 'b');
        conv.convert(bc, cc, false);
        Assert.assertEquals("a", cc.toString());
        Assert.assertEquals(1, bc.getLength());
    }


    @Test(expected = MalformedInputException.class)
    public void testChunkMalformed() throws Exception {
        new B2CConverter(StandardCharsets.UTF_8).convert(bytes('a', 0xFF), new CharChunk(8), false);
    }


    @Test(expected = UnmappableCharacterException.class)
    public void testChunkUnmappable() throws Exception {
        // 0x81 is not assigned to a character in windows-1252
        new B2CConverter(Charset.forName("windows-1252")).convert(bytes('a', 0x81), new CharChunk(8), false);
    }


    @Test(expected = MalformedInputException.class)
    public void testChunkLeftoverMalformed() throws Exception {
        B2CConverter conv = new B2CConverter(StandardCharsets.UTF_8);
        CharChunk cc = new CharChunk(8);
        conv.convert(bytes(0xC3), cc, false);
        conv.convert(bytes('a'), cc, false);
    }


    @Test(expected = MalformedInputException.class)
    public void testBufferMalformed() throws Exception {
        ByteBuffer bb = ByteBuffer.wrap(new byte[] { 'a', (byte) 0xFF });
        new B2CConverter(StandardCharsets.UTF_8).convert(bb, newCharBuffer(8), new TesterInputBuffer(bb), false);
    }


    @Test(expected = UnmappableCharacterException.class)
    public void testBufferUnmappable() throws Exception {
        // 0x81 is not assigned to a character in windows-1252
        ByteBuffer bb = ByteBuffer.wrap(new byte[] { 'a', (byte) 0x81 });
        new B2CConverter(Charset.forName("windows-1252")).convert(bb, newCharBuffer(8), new TesterInputBuffer(bb),
                false);
    }


    @Test(expected = MalformedInputException.class)
    public void testBufferLeftoverMalformed() throws Exception {
        B2CConverter conv = new B2CConverter(StandardCharsets.UTF_8);
        CharBuffer cb = newCharBuffer(8);
        ByteBuffer bb = ByteBuffer.wrap(new byte[] { (byte) 0xC3 });
        TesterInputBuffer ib = new TesterInputBuffer(bb);
        conv.convert(bb, cb, ib, false);
        bb = ByteBuffer.wrap(new byte[] { 'a' });
        conv.convert(bb, cb, ib, false);
    }


    @Test
    public void testBufferLeftoverNoBytesRead() throws Exception {
        B2CConverter conv = new B2CConverter(StandardCharsets.UTF_8);
        CharBuffer cb = newCharBuffer(8);
        ByteBuffer bb = ByteBuffer.allocate(8);
        bb.put((byte) 0xC3).flip();
        TesterInputBuffer ib = new TesterInputBuffer(bb);
        conv.convert(bb, cb, ib, false);
        // No bytes are available yet, so the held back byte is kept
        ib.setNextRealBytes(new byte[0]);
        conv.convert(bb, cb, ib, false);
        ib.setNextRealBytes(new byte[] { (byte) 0xA9 });
        conv.convert(bb, cb, ib, true);
        assertCharBufferEquals(String.valueOf((char) 0xE9), cb);
    }


    @Test
    public void testRecycle() throws Exception {
        B2CConverter conv = new B2CConverter(StandardCharsets.UTF_8);
        CharChunk cc = new CharChunk(8);
        conv.convert(bytes(0xC3), cc, false);
        conv.recycle();
        // The held back byte was dropped so this is a complete character
        conv.convert(bytes('a'), cc, false);
        Assert.assertEquals("a", cc.toString());
    }


    /*
     * Recycled converters are pooled so must not retain references to the (possibly very large) buffers used for the
     * previous conversion.
     */
    @Test
    public void testRecycleReleasesBuffers() throws Exception {
        B2CConverter conv = new B2CConverter(StandardCharsets.UTF_8);
        conv.convert(bytes('a'), new CharChunk(8), false);
        conv.recycle();
        Assert.assertNull(getField(conv, "bb"));
        Assert.assertNull(getField(conv, "cb"));
    }


    /*
     * URI conversion resets the converter on every request so must not create new wrappers for unchanged buffers.
     */
    @Test
    public void testResetRetainsBuffers() throws Exception {
        B2CConverter conv = new B2CConverter(StandardCharsets.UTF_8);
        ByteChunk bc = bytes('a', 0xC3);
        CharChunk cc = new CharChunk(8);
        conv.convert(bc, cc, false);
        Object bb = getField(conv, "bb");
        Object cb = getField(conv, "cb");

        conv.reset();
        bc.setStart(0);
        bc.setEnd(1);
        conv.convert(bc, cc, false);

        // The held back byte was dropped
        Assert.assertEquals("aa", cc.toString());
        Assert.assertSame(bb, getField(conv, "bb"));
        Assert.assertSame(cb, getField(conv, "cb"));
    }


    private static Object getField(B2CConverter conv, String name) throws Exception {
        Field field = B2CConverter.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(conv);
    }


    @Test
    public void testRecycleDecoderResetFails() throws Exception {
        B2CConverter conv = new B2CConverter(new TesterResetFailsCharset());
        CharChunk cc = new CharChunk(8);
        conv.convert(bytes('a', 0xC3), cc, false);

        TesterResetFailsCharset.assertResetFailureLogged(B2CConverter.class, conv::recycle);
        // The held back byte is dropped even though the decoder could not be reset
        conv.convert(bytes('b'), cc, false);
        Assert.assertEquals("ab", cc.toString());
    }


    private static ByteChunk bytes(int... values) {
        byte[] b = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            b[i] = (byte) values[i];
        }
        ByteChunk bc = new ByteChunk();
        bc.setBytes(b, 0, b.length);
        return bc;
    }


    private static class TesterInputBuffer extends InputBuffer {

        private byte[] nextRealBytes = null;
        private boolean replaceByteBuffer = false;

        TesterInputBuffer(ByteBuffer byteBuffer) {
            super();
            setByteBuffer(byteBuffer);
        }

        @Override
        public int realReadBytes() throws IOException {
            if (nextRealBytes == null) {
                return -1;
            } else {
                ByteBuffer byteBuffer;
                if (replaceByteBuffer) {
                    byteBuffer = ByteBuffer.allocate(Math.max(getByteBuffer().capacity(), nextRealBytes.length));
                    setByteBuffer(byteBuffer);
                } else {
                    byteBuffer = getByteBuffer();
                }
                byteBuffer.clear();
                byteBuffer.put(nextRealBytes);
                byteBuffer.flip();
                int result = nextRealBytes.length;
                nextRealBytes = null;
                replaceByteBuffer = false;
                return result;
            }
        }

        public void setNextRealBytes(byte[] nextRealBytes) {
            this.nextRealBytes = nextRealBytes;
        }

        public void replaceNextByteBuffer(byte[] nextRealBytes) {
            this.nextRealBytes = nextRealBytes;
            replaceByteBuffer = true;
        }
    }


    private static CharBuffer newCharBuffer(int capacity) {
        CharBuffer charBuffer = CharBuffer.allocate(capacity);
        charBuffer.limit(0);
        return charBuffer;
    }


    private static void assertCharBufferEquals(String expected, CharBuffer actual) {
        CharBuffer actualCopy = actual.asReadOnlyBuffer();
        actualCopy.position(0);
        Assert.assertEquals(expected, actualCopy.toString());
    }
}
