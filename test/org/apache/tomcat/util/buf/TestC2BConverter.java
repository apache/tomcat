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
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import org.junit.Assert;
import org.junit.Test;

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


    private static ByteBuffer emptyOutput(int capacity) {
        ByteBuffer bb = ByteBuffer.allocate(capacity);
        bb.limit(0);
        return bb;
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
