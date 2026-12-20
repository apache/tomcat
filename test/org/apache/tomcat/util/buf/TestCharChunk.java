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

import org.junit.Assert;
import org.junit.Test;

/**
 * Test cases for {@link CharChunk}.
 */
public class TestCharChunk {

    @Test
    public void testEndsWith() {
        CharChunk cc = new CharChunk();
        Assert.assertFalse(cc.endsWith("test"));
        cc.setChars("xxtestxx".toCharArray(), 2, 4);
        Assert.assertTrue(cc.endsWith(""));
        Assert.assertTrue(cc.endsWith("t"));
        Assert.assertTrue(cc.endsWith("st"));
        Assert.assertTrue(cc.endsWith("test"));
        Assert.assertFalse(cc.endsWith("x"));
        Assert.assertFalse(cc.endsWith("xxtest"));
    }


    @Test
    public void testIndexOf_String() {
        char[] chars = "Hello\u00a0world".toCharArray();
        final int len = chars.length;

        CharChunk cc = new CharChunk();
        cc.setChars(chars, 0, len);

        Assert.assertEquals(0, cc.indexOf("Hello", 0, "Hello".length(), 0));
        Assert.assertEquals(2, cc.indexOf("ll", 0, 2, 0));
        Assert.assertEquals(2, cc.indexOf("Hello", 2, 2, 0));

        Assert.assertEquals(7, cc.indexOf("o", 0, 1, 5));

        // Does work outside of 0-127 (unlike ByteChunk)
        Assert.assertEquals(5, cc.indexOf("\u00a0", 0, 1, 0));

        cc.setChars(chars, 6, 5);
        Assert.assertEquals(1, cc.indexOf("o", 0, 1, 0));

        cc.setChars(chars, 6, 2);
        Assert.assertEquals(0, cc.indexOf("wo", 0, 1, 0));
        Assert.assertEquals(-1, cc.indexOf("d", 0, 1, 0));
    }


    @Test
    public void testIndexOf_Char() {
        char[] chars = "xx=yy=zz".toCharArray();

        CharChunk cc = new CharChunk();
        cc.setChars(chars, 0, chars.length);
        Assert.assertEquals(2, cc.indexOf('='));
        Assert.assertEquals(5, cc.indexOf('=', 3));

        // Chunk that does not start at the beginning of the buffer
        cc.setChars(chars, 3, 5);
        Assert.assertEquals(2, cc.indexOf('='));
        Assert.assertEquals(2, cc.indexOf('=', 0));
        Assert.assertEquals(0, cc.indexOf('y'));
        Assert.assertEquals(-1, cc.indexOf('x'));
    }


    @Test
    public void testToString() {
        CharChunk cc = new CharChunk();
        Assert.assertNull(cc.toString());
        char[] data = new char[8];
        cc.setChars(data, 0, data.length);
        Assert.assertNotNull(cc.toString());
        cc.recycle();
        // toString() should behave consistently for new ByteChunk and
        // immediately after a call to recycle().
        Assert.assertNull(cc.toString());
    }


    /*
     * Appending to a chunk whose buffer has been read up to its limit used to fail because flushing the empty chunk
     * did not make any space available.
     */
    @Test
    public void testAppendCharAfterReadingEverything() throws IOException {
        StringBuilder sink = new StringBuilder();
        CharChunk cc = createReadChunk(sink);

        cc.append('e');

        Assert.assertEquals("e", cc.toString());
        cc.flushBuffer();
        Assert.assertEquals("e", sink.toString());
    }


    @Test
    public void testAppendArrayAfterReadingEverything() throws IOException {
        StringBuilder sink = new StringBuilder();
        CharChunk cc = createReadChunk(sink);

        cc.append("ef".toCharArray(), 0, 2);

        Assert.assertEquals("ef", cc.toString());
        cc.flushBuffer();
        Assert.assertEquals("ef", sink.toString());
    }


    /*
     * Appending to a chunk that has been partly read writes the unread data and then has the whole buffer available.
     */
    @Test
    public void testAppendCharAfterReadingPart() throws IOException {
        StringBuilder sink = new StringBuilder();
        CharChunk cc = createReadChunk(sink, 3);

        cc.append('e');

        Assert.assertEquals("d", sink.toString());
        Assert.assertEquals("e", cc.toString());
        Assert.assertEquals(0, cc.getStart());
        cc.flushBuffer();
        Assert.assertEquals("de", sink.toString());
    }


    @Test
    public void testAppendArrayAfterReadingPart() throws IOException {
        // The data fits in the buffer once the unread data has been written
        StringBuilder sink = new StringBuilder();
        CharChunk cc = createReadChunk(sink, 3);

        cc.append("efg".toCharArray(), 0, 3);

        Assert.assertEquals("d", sink.toString());
        Assert.assertEquals("efg", cc.toString());
        Assert.assertEquals(0, cc.getStart());

        // The data is larger than the buffer so it is written directly
        sink = new StringBuilder();
        cc = createReadChunk(sink, 3);

        cc.append("efghijklm".toCharArray(), 0, 9);

        Assert.assertEquals("defghijklm", sink.toString());
        Assert.assertEquals("", cc.toString());
    }


    @Test(timeout = 10000)
    public void testAppendStringAfterReadingPart() throws IOException {
        StringBuilder sink = new StringBuilder();
        CharChunk cc = createReadChunk(sink, 3);

        cc.append("efghij");

        Assert.assertEquals("defgh", sink.toString());
        Assert.assertEquals("ij", cc.toString());
        cc.flushBuffer();
        Assert.assertEquals("defghij", sink.toString());
    }


    /*
     * A chunk without an output channel that has been read to the end is empty, so it has room for data up to its
     * limit wherever reading left the start of the chunk.
     */
    @Test(timeout = 10000)
    public void testAppendAfterReadingEverythingWithoutOutputChannel() throws IOException {
        CharChunk cc = createReadChunk(null, 4);
        cc.append('e');
        Assert.assertEquals("e", cc.toString());
        Assert.assertEquals(0, cc.getStart());

        cc = createReadChunk(null, 4);
        cc.append("efgh".toCharArray(), 0, 4);
        Assert.assertEquals("efgh", cc.toString());
        Assert.assertEquals(0, cc.getStart());

        cc = createReadChunk(null, 4);
        cc.append("efgh");
        Assert.assertEquals("efgh", cc.toString());
        Assert.assertEquals(0, cc.getStart());

        // More data than the limit allows is still an overflow
        CharChunk full = createReadChunk(null, 4);
        Assert.assertThrows(IOException.class, () -> full.append("efghi".toCharArray(), 0, 5));
        CharChunk fullString = createReadChunk(null, 4);
        Assert.assertThrows(IOException.class, () -> fullString.append("efghi"));
    }


    /*
     * A chunk without an output channel can be filled up to its limit. It is only an overflow if there is more data.
     */
    @Test(timeout = 10000)
    public void testAppendStringToLimitWithoutOutputChannel() throws IOException {
        CharChunk cc = new CharChunk();
        cc.allocate(4, 4);

        cc.append("ab");
        cc.append("xcdx", 1, 2);
        Assert.assertEquals("abcd", cc.toString());

        // Adding nothing to a full chunk is not an overflow
        cc.append("");
        Assert.assertEquals("abcd", cc.toString());

        Assert.assertThrows(IOException.class, () -> cc.append("e"));
        Assert.assertEquals("abcd", cc.toString());
    }


    /*
     * The start of an empty chunk is only moved when the data would not otherwise fit.
     */
    @Test
    public void testAppendToEmptyChunkWithSpaceKeepsStart() throws IOException {
        CharChunk cc = new CharChunk();
        cc.allocate(8, 8);
        cc.append("ab".toCharArray(), 0, 2);
        Assert.assertEquals(2, cc.subtract(new char[2], 0, 2));
        Assert.assertEquals(2, cc.getStart());
        Assert.assertEquals(0, cc.getLength());

        cc.append("cd".toCharArray(), 0, 2);

        Assert.assertEquals("cd", cc.toString());
        Assert.assertEquals(2, cc.getStart());
    }


    /*
     * An input channel may have no data available yet. Reading a single char cannot report that so it must fail
     * rather than read beyond the end of the chunk.
     */
    @Test
    public void testSubtractWhenInputChannelHasNoData() throws IOException {
        CharChunk cc = new CharChunk();
        String[] values = new String[] { "", "", "a" };
        int[] next = new int[1];
        cc.setCharInputChannel(() -> {
            if (next[0] == values.length) {
                return -1;
            }
            char[] chars = values[next[0]++].toCharArray();
            cc.setChars(chars, 0, chars.length);
            return chars.length;
        });

        Assert.assertEquals(0, cc.subtract(new char[1], 0, 1));
        Assert.assertThrows(IOException.class, () -> cc.subtract());
        Assert.assertEquals(0, cc.getLength());

        Assert.assertEquals('a', cc.subtract());
        Assert.assertEquals(-1, cc.subtract());
    }


    @Test(timeout = 10000)
    public void testAppendStringAfterReadingEverything() throws IOException {
        StringBuilder sink = new StringBuilder();
        CharChunk cc = createReadChunk(sink);

        cc.append("ef");

        Assert.assertEquals("ef", cc.toString());
        cc.flushBuffer();
        Assert.assertEquals("ef", sink.toString());
    }


    @Test
    public void testCreate() {
        CharChunk cc = new CharChunk(16);
        Assert.assertEquals(16, cc.getBuffer().length);
        Assert.assertSame(cc.getBuffer(), cc.getChars());
        Assert.assertEquals(-1, cc.getLimit());
        Assert.assertEquals(0, cc.getLength());
        Assert.assertFalse(cc.isNull());
    }


    @Test
    public void testAllocate() throws IOException {
        CharChunk cc = new CharChunk();
        cc.allocate(8, 16);
        char[] buffer = cc.getBuffer();
        Assert.assertEquals(8, buffer.length);
        Assert.assertEquals(16, cc.getLimit());

        // A buffer that is large enough is kept
        cc.allocate(4, -1);
        Assert.assertSame(buffer, cc.getBuffer());

        // A buffer that is too small is replaced
        cc.allocate(32, -1);
        Assert.assertEquals(32, cc.getBuffer().length);

        // The content is discarded along with the cached hash code
        cc.append("abc");
        Assert.assertEquals('a', cc.subtract());
        Assert.assertNotEquals(0, cc.hashCode());
        cc.allocate(4, -1);
        Assert.assertEquals(0, cc.getStart());
        Assert.assertEquals(0, cc.getEnd());
        Assert.assertEquals(0, cc.hashCode());
    }


    @Test
    public void testSetCharsEmpty() {
        CharChunk cc = new CharChunk();
        Assert.assertTrue(cc.isNull());
        Assert.assertNull(cc.toString());

        // An empty range is a value, unlike a chunk that has not been set
        cc.setChars(new char[4], 0, 0);
        Assert.assertFalse(cc.isNull());
        Assert.assertEquals("", cc.toString());
    }


    @Test
    public void testClone() throws Exception {
        Assert.assertNull(new CharChunk().clone().getBuffer());

        CharChunk cc = new CharChunk();
        cc.allocate(4, 4);
        cc.setCharOutputChannel((buf, off, len) -> Assert.fail());
        cc.setCharInputChannel(() -> {
            Assert.fail();
            return -1;
        });
        cc.append("abc");

        CharChunk clone = cc.clone();
        cc.getBuffer()[0] = 'x';
        Assert.assertEquals("abc", clone.toString());

        // The clone does not share the channels
        Assert.assertThrows(IOException.class, () -> clone.flushBuffer());
        Assert.assertEquals(3, clone.subtract(new char[3], 0, 3));
        Assert.assertEquals(-1, clone.subtract());
    }


    @Test
    public void testAppendChar() throws IOException {
        StringBuilder sink = new StringBuilder();
        CharChunk cc = new CharChunk();
        cc.allocate(2, 2);
        cc.setCharOutputChannel((buf, off, len) -> sink.append(buf, off, len));

        cc.append('a');
        cc.append('b');
        Assert.assertEquals("", sink.toString());
        // The buffer is full so it is written out
        cc.append('c');
        Assert.assertEquals("ab", sink.toString());
        Assert.assertEquals("c", cc.toString());
    }


    @Test
    public void testAppendCharWithoutOutputChannel() throws IOException {
        CharChunk cc = new CharChunk();
        cc.allocate(2, 2);
        cc.append('a');
        cc.append('b');
        Assert.assertThrows(IOException.class, () -> cc.append('c'));
    }


    @Test
    public void testAppendCharChunk() throws IOException {
        CharChunk cc = new CharChunk();
        cc.append(chunk("xxabc", 2));
        Assert.assertEquals("abc", cc.toString());
    }


    @Test
    public void testAppendArrayWrittenDirectly() throws IOException {
        StringBuilder sink = new StringBuilder();
        CharChunk cc = new CharChunk();
        cc.allocate(4, 4);
        cc.setCharOutputChannel((buf, off, len) -> sink.append(buf, off, len));

        // An empty chunk passes data of exactly the limit straight to the channel
        cc.append("abcd".toCharArray(), 0, 4);
        Assert.assertEquals("abcd", sink.toString());
        Assert.assertEquals(0, cc.getLength());

        // Without a channel the data is kept
        CharChunk noChannel = new CharChunk();
        noChannel.allocate(4, 4);
        noChannel.append("abcd".toCharArray(), 0, 4);
        Assert.assertEquals("abcd", noChannel.toString());
    }


    @Test
    public void testAppendArrayOverflow() throws IOException {
        StringBuilder sink = new StringBuilder();
        CharChunk cc = new CharChunk();
        cc.allocate(4, 4);
        cc.setCharOutputChannel((buf, off, len) -> sink.append(buf, off, len));

        // Data that fits once the buffer is written out is copied in two parts
        cc.append('a');
        cc.append("bcde".toCharArray(), 0, 4);
        Assert.assertEquals("abcd", sink.toString());
        Assert.assertEquals("e", cc.toString());

        // Larger data is written directly after the buffer
        cc.append("fghijklm".toCharArray(), 0, 8);
        Assert.assertEquals("abcdefghijklm", sink.toString());
        Assert.assertEquals(0, cc.getLength());
    }


    @Test
    public void testAppendString() throws IOException {
        StringBuilder sink = new StringBuilder();
        CharChunk cc = new CharChunk();
        cc.allocate(4, 4);
        cc.setCharOutputChannel((buf, off, len) -> sink.append(buf, off, len));

        // The buffer is written out each time it is full
        cc.append("abcdefghij");
        Assert.assertEquals("abcdefgh", sink.toString());
        Assert.assertEquals("ij", cc.toString());

        cc.append("xxklxx", 2, 2);
        Assert.assertEquals("abcdefghijkl", sink.toString());
        Assert.assertEquals(0, cc.getLength());

        // null is ignored
        cc.append((String) null, 0, 1);
        Assert.assertEquals(0, cc.getLength());

        // Without a limit the buffer grows
        cc = new CharChunk();
        cc.append("abcdefghij");
        Assert.assertEquals("abcdefghij", cc.toString());
    }


    @Test
    public void testMakeSpace() throws IOException {
        // A new buffer is at least 256 chars
        CharChunk cc = new CharChunk();
        cc.append('a');
        Assert.assertEquals(256, cc.getBuffer().length);

        cc = new CharChunk();
        cc.makeSpace(300);
        Assert.assertEquals(300, cc.getBuffer().length);

        // Growing doubles the buffer if that is enough
        cc = new CharChunk(8);
        cc.append("abcdefghij".toCharArray(), 0, 10);
        Assert.assertEquals(16, cc.getBuffer().length);
        Assert.assertEquals("abcdefghij", cc.toString());

        // and otherwise adds the requested space as well
        cc = new CharChunk(8);
        cc.append(new char[20], 0, 20);
        Assert.assertEquals(36, cc.getBuffer().length);

        // but never grows beyond the limit
        cc = new CharChunk();
        cc.allocate(8, 12);
        cc.append("abcdefghij".toCharArray(), 0, 10);
        Assert.assertEquals(12, cc.getBuffer().length);

        // Growing keeps the content where it is
        cc = new CharChunk(8);
        cc.append("abcdefgh".toCharArray(), 0, 8);
        Assert.assertEquals('a', cc.subtract());
        cc.append("ij".toCharArray(), 0, 2);
        Assert.assertEquals(1, cc.getStart());
        Assert.assertEquals("bcdefghij", cc.toString());
    }


    @Test
    public void testSubtract() throws IOException {
        CharChunk cc = new CharChunk();
        cc.setChars(new char[] { 'a', '\uFFFF' }, 0, 2);
        Assert.assertEquals('a', cc.subtract());
        // A char of 0xFFFF is not mistaken for the end of the data
        Assert.assertEquals(0xFFFF, cc.subtract());
        Assert.assertEquals(-1, cc.subtract());
        Assert.assertEquals(-1, cc.subtract(new char[1], 0, 1));
    }


    @Test
    public void testSubtractArray() throws IOException {
        CharChunk cc = chunk("abcdef", 0);
        char[] dest = new char[6];
        Assert.assertEquals(4, cc.subtract(dest, 1, 4));
        Assert.assertEquals("abcd", new String(dest, 1, 4));
        Assert.assertEquals(2, cc.subtract(dest, 0, 6));
        Assert.assertEquals("ef", new String(dest, 0, 2));
    }


    @Test
    public void testSubtractFromInputChannel() throws IOException {
        CharChunk cc = new CharChunk();
        String[] values = new String[] { "ab", "c" };
        int[] next = new int[1];
        cc.setCharInputChannel(() -> {
            if (next[0] == values.length) {
                return -1;
            }
            char[] chars = values[next[0]++].toCharArray();
            cc.setChars(chars, 0, chars.length);
            return chars.length;
        });

        Assert.assertEquals('a', cc.subtract());
        Assert.assertEquals('b', cc.subtract());
        char[] dest = new char[2];
        Assert.assertEquals(1, cc.subtract(dest, 0, 2));
        Assert.assertEquals('c', dest[0]);
        Assert.assertEquals(-1, cc.subtract());
    }


    @Test
    public void testFlushBufferWithoutOutputChannel() {
        CharChunk cc = new CharChunk(4);
        Assert.assertThrows(IOException.class, () -> cc.flushBuffer());
    }


    @Test
    public void testToStringInternal() {
        Assert.assertEquals("abc", chunk("xabc", 1).toStringInternal());
        Assert.assertEquals("", new CharChunk(4).toString());
    }


    @Test
    public void testEqualsObject() {
        CharChunk cc = chunk("abc", 0);
        Assert.assertTrue(cc.equals((Object) chunk("xxabc", 2)));
        Assert.assertFalse(cc.equals((Object) chunk("abd", 0)));
        Assert.assertFalse(cc.equals((Object) "abc"));
    }


    @Test
    public void testEqualsString() {
        Assert.assertFalse(new CharChunk().equals("abc"));
        CharChunk cc = chunk("xabc", 1);
        Assert.assertTrue(cc.equals("abc"));
        Assert.assertFalse(cc.equals("ab"));
        Assert.assertFalse(cc.equals("abcd"));
        Assert.assertFalse(cc.equals("abd"));
        // Does work outside of 0-127 (unlike ByteChunk)
        Assert.assertTrue(chunk("\u00e9\u0100", 0).equals("\u00e9\u0100"));
    }


    @Test
    public void testEqualsIgnoreCaseString() {
        Assert.assertFalse(new CharChunk().equalsIgnoreCase("abc"));
        CharChunk cc = chunk("xAbC", 1);
        Assert.assertTrue(cc.equalsIgnoreCase("aBc"));
        Assert.assertFalse(cc.equalsIgnoreCase("ab"));
        Assert.assertFalse(cc.equalsIgnoreCase("abd"));

        // Latin-1 characters use the ASCII short-cut so only ASCII letters ignore case
        Assert.assertTrue(chunk("\u00e9", 0).equalsIgnoreCase("\u00e9"));
        Assert.assertFalse(chunk("\u00e9", 0).equalsIgnoreCase("\u00c9"));
        // Characters above 0xFF use the full case mapping
        Assert.assertTrue(chunk("\u0100", 0).equalsIgnoreCase("\u0101"));
        Assert.assertTrue(chunk("a", 0).equalsIgnoreCase("A"));
        Assert.assertFalse(chunk("\u0100", 0).equalsIgnoreCase("\u0102"));
        Assert.assertFalse(chunk("a", 0).equalsIgnoreCase("\u0101"));
        // A character above 0xFF is not reduced to its low byte: 0x0161 is not 'a' (0x61)
        Assert.assertFalse(chunk("a", 0).equalsIgnoreCase("\u0161"));
        Assert.assertFalse(chunk("\u0161", 0).equalsIgnoreCase("a"));
    }


    @Test
    public void testEqualsChars() {
        Assert.assertTrue(new CharChunk().equals(null, 0, 0));
        Assert.assertTrue(new CharChunk().equals(new CharChunk()));
        Assert.assertFalse(new CharChunk().equals("abc".toCharArray(), 0, 0));

        CharChunk cc = chunk("xabc", 1);
        Assert.assertTrue(cc.equals("yyabc".toCharArray(), 2, 3));
        Assert.assertTrue(cc.equals(chunk("abc", 0)));
        Assert.assertFalse(cc.equals("abc".toCharArray(), 0, 2));
        Assert.assertFalse(cc.equals(null, 0, 3));
        Assert.assertFalse(cc.equals("abd".toCharArray(), 0, 3));
    }


    @Test
    public void testStartsWith() {
        Assert.assertFalse(new CharChunk().startsWith("a"));
        CharChunk cc = chunk("xabc", 1);
        Assert.assertTrue(cc.startsWith(""));
        Assert.assertTrue(cc.startsWith("ab"));
        Assert.assertTrue(cc.startsWith("abc"));
        Assert.assertFalse(cc.startsWith("abcd"));
        Assert.assertFalse(cc.startsWith("ac"));
    }


    @Test
    public void testStartsWithIgnoreCase() {
        Assert.assertFalse(new CharChunk().startsWithIgnoreCase("a", 0));
        CharChunk cc = chunk("xHello W\u0100rld", 1);
        Assert.assertTrue(cc.startsWithIgnoreCase("hELLO", 0));
        Assert.assertTrue(cc.startsWithIgnoreCase("W\u0101RLD", 6));
        Assert.assertFalse(cc.startsWithIgnoreCase("W\u0102RLD", 6));
        Assert.assertFalse(cc.startsWithIgnoreCase("WORLD", 6));
        Assert.assertFalse(cc.startsWithIgnoreCase("hELP", 0));
        Assert.assertFalse(cc.startsWithIgnoreCase("\u0101", 0));
        Assert.assertFalse(cc.startsWithIgnoreCase("rlds", 8));
        // A character above 0xFF is not reduced to its low byte: 0x0161 is not 'a' (0x61)
        Assert.assertFalse(chunk("abc", 0).startsWithIgnoreCase("\u0161", 0));
        Assert.assertFalse(chunk("\u0161bc", 0).startsWithIgnoreCase("a", 0));
    }


    @Test
    public void testIndexOfInArray() {
        char[] chars = "abcabc".toCharArray();
        Assert.assertEquals(2, CharChunk.indexOf(chars, 0, 6, 'c'));
        Assert.assertEquals(5, CharChunk.indexOf(chars, 3, 6, 'c'));
        Assert.assertEquals(-1, CharChunk.indexOf(chars, 0, 2, 'c'));
    }


    @Test
    public void testIndexOfPartialMatch() {
        // The first char matches more than once before the whole string does
        CharChunk cc = chunk("xababc", 1);
        Assert.assertEquals(2, cc.indexOf("abc", 0, 3, 0));
        Assert.assertEquals(-1, cc.indexOf("abd", 0, 3, 0));
    }


    @Test
    public void testCharSequence() {
        CharChunk cc = chunk("xabcdef", 1);
        Assert.assertEquals(6, cc.length());
        Assert.assertEquals('a', cc.charAt(0));
        Assert.assertEquals('f', cc.charAt(5));

        CharSequence sub = cc.subSequence(1, 3);
        Assert.assertEquals("bc", sub.toString());
        Assert.assertEquals(2, sub.length());
        // The sub-sequence does not share the buffer
        cc.getBuffer()[2] = 'x';
        Assert.assertEquals("bc", sub.toString());
        Assert.assertEquals("axcdef", cc.toString());
    }


    @Test
    public void testStartAndEnd() {
        CharChunk cc = chunk("abcdef", 0);
        cc.setEnd(4);
        Assert.assertEquals("abcd", cc.toString());
        cc.setStart(1);
        Assert.assertEquals("bcd", cc.toString());
        // Moving the start beyond the end moves the end as well
        cc.setStart(5);
        Assert.assertEquals(5, cc.getEnd());
        Assert.assertEquals(0, cc.getLength());
    }


    @Test
    public void testHashCode() {
        Assert.assertEquals(0, new CharChunk().hashCode());
        CharChunk cc = chunk("xabc", 1);
        int hashCode = cc.hashCode();
        Assert.assertEquals(('a' * 37 + 'b') * 37 + 'c', hashCode);
        // The second call uses the cached value
        Assert.assertEquals(hashCode, cc.hashCode());
        Assert.assertEquals(hashCode, chunk("abc", 0).hashCode());
        // Replacing the content clears the cached value
        cc.setChars("abd".toCharArray(), 0, 3);
        assertContentAndHashCode("abd", cc);
    }


    @Test
    public void testHashCodeAfterAppend() throws IOException {
        CharChunk cc = new CharChunk();
        cc.allocate(16, 16);
        assertContentAndHashCode("", cc);

        cc.append('a');
        assertContentAndHashCode("a", cc);

        cc.append("bc".toCharArray(), 0, 2);
        assertContentAndHashCode("abc", cc);

        cc.append("de");
        assertContentAndHashCode("abcde", cc);

        cc.append(chunk("fg", 0));
        assertContentAndHashCode("abcdefg", cc);
    }


    @Test
    public void testHashCodeAfterSubtract() throws IOException {
        CharChunk cc = chunk("abcdef", 0);
        assertContentAndHashCode("abcdef", cc);

        Assert.assertEquals('a', cc.subtract());
        assertContentAndHashCode("bcdef", cc);

        Assert.assertEquals(2, cc.subtract(new char[2], 0, 2));
        assertContentAndHashCode("def", cc);
    }


    @Test
    public void testHashCodeAfterSetStartAndEnd() {
        CharChunk cc = chunk("abcdef", 0);
        assertContentAndHashCode("abcdef", cc);

        cc.setEnd(4);
        assertContentAndHashCode("abcd", cc);

        cc.setStart(1);
        assertContentAndHashCode("bcd", cc);
    }


    @Test
    public void testHashCodeAfterFlush() throws IOException {
        StringBuilder sink = new StringBuilder();
        CharChunk cc = new CharChunk();
        cc.allocate(4, 4);
        cc.setCharOutputChannel((buf, off, len) -> sink.append(buf, off, len));
        cc.append("abc".toCharArray(), 0, 3);
        assertContentAndHashCode("abc", cc);

        cc.flushBuffer();
        Assert.assertEquals("abc", sink.toString());
        assertContentAndHashCode("", cc);

        // The buffer is flushed part of the way through the append
        cc.append("de".toCharArray(), 0, 2);
        assertContentAndHashCode("de", cc);
        cc.append("fgh".toCharArray(), 0, 3);
        Assert.assertEquals("abcdefg", sink.toString());
        assertContentAndHashCode("h", cc);

        cc.append("ijkl");
        Assert.assertEquals("abcdefghijk", sink.toString());
        assertContentAndHashCode("l", cc);
    }


    @Test
    public void testHashCodeWhenOutputChannelUsesHashCode() throws IOException {
        // The output channel calculates the hash code, and so caches it, each time it is called
        StringBuilder sink = new StringBuilder();
        CharChunk cc = new CharChunk();
        cc.allocate(4, 4);
        cc.setCharOutputChannel((buf, off, len) -> {
            // The hash code has to be the one for the content of the chunk at the time of the call
            Assert.assertEquals(cc.hash(), cc.hashCode());
            sink.append(buf, off, len);
        });

        cc.append("abc".toCharArray(), 0, 3);
        cc.flushBuffer();
        assertContentAndHashCode("", cc);

        // The buffer is full so it is flushed before the char is added
        cc.append("ab".toCharArray(), 0, 2);
        cc.append("cd".toCharArray(), 0, 2);
        cc.append('e');
        assertContentAndHashCode("e", cc);

        // The buffer is filled, flushed and then the remaining data is added
        cc.append("fghij".toCharArray(), 0, 5);
        assertContentAndHashCode("ij", cc);

        cc.append("klmnopq");
        assertContentAndHashCode("q", cc);

        Assert.assertEquals("abcabcdefghijklmnop", sink.toString());
    }


    @Test
    public void testHashCodeWhenInputChannelUsesHashCode() throws IOException {
        // The input channel calculates the hash code, and so caches it, each time it adds data
        CharChunk cc = new CharChunk();
        String[] values = new String[] { "ab", "cde" };
        int[] next = new int[1];
        cc.setCharInputChannel(() -> {
            if (next[0] == values.length) {
                return -1;
            }
            char[] chars = values[next[0]++].toCharArray();
            cc.setChars(chars, 0, chars.length);
            Assert.assertEquals(cc.hash(), cc.hashCode());
            return chars.length;
        });

        Assert.assertEquals('a', cc.subtract());
        assertContentAndHashCode("b", cc);
        Assert.assertEquals('b', cc.subtract());

        Assert.assertEquals(2, cc.subtract(new char[2], 0, 2));
        assertContentAndHashCode("e", cc);
    }


    @Test
    public void testHashCodeAfterRecycle() {
        CharChunk cc = chunk("abc", 0);
        assertContentAndHashCode("abc", cc);

        cc.recycle();
        Assert.assertEquals(0, cc.hashCode());
    }


    /*
     * Checks the content of the chunk and that the hash code is the one for that content rather than a value cached
     * before the content changed. The call leaves the hash code cached.
     */
    private static void assertContentAndHashCode(String expected, CharChunk cc) {
        Assert.assertEquals(expected, cc.toString());
        Assert.assertEquals(cc.hash(), cc.hashCode());
        CharChunk other = chunk(expected, 0);
        Assert.assertTrue(cc.equals(other));
        Assert.assertEquals(other.hashCode(), cc.hashCode());
    }


    private static CharChunk chunk(String value, int offset) {
        char[] chars = value.toCharArray();
        CharChunk cc = new CharChunk();
        cc.setChars(chars, offset, chars.length - offset);
        return cc;
    }


    /*
     * Creates a chunk with a limit of 4 chars that has been filled and then read to the end, so that the start and the
     * end of the chunk are both at the limit.
     */
    private static CharChunk createReadChunk(StringBuilder sink) throws IOException {
        return createReadChunk(sink, 4);
    }


    /*
     * Creates a chunk with a limit of 4 chars that has been filled with "abcd" and has then had the given number of
     * chars read from it. The chunk has no output channel if the sink is null.
     */
    private static CharChunk createReadChunk(StringBuilder sink, int read) throws IOException {
        CharChunk cc = new CharChunk();
        cc.allocate(4, 4);
        if (sink != null) {
            cc.setCharOutputChannel((buf, off, len) -> sink.append(buf, off, len));
        }
        cc.append("ab".toCharArray(), 0, 2);
        cc.append("cd".toCharArray(), 0, 2);
        char[] dest = new char[read];
        Assert.assertEquals(read, cc.subtract(dest, 0, read));
        Assert.assertEquals("abcd".substring(0, read), new String(dest));
        Assert.assertEquals(read, cc.getStart());
        Assert.assertEquals(4, cc.getEnd());
        return cc;
    }
}
