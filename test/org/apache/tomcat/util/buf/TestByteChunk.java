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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.UnsupportedEncodingException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import org.junit.Assert;
import org.junit.Test;

/**
 * Test cases for {@link ByteChunk}.
 */
public class TestByteChunk {

    @Test
    public void testConvertToBytes() throws UnsupportedEncodingException {
        String string = "HTTP/1.1 100 \r\n\r\n";
        byte[] bytes = ByteChunk.convertToBytes(string);
        byte[] expected = string.getBytes("ISO-8859-1");
        Assert.assertTrue(Arrays.equals(bytes, expected));
    }


    /*
     * Test for {@code findByte} vs. {@code indexOf} methods difference.
     *
     * <p>
     * As discussed in the "Re: r944918" thread on dev@, {@code
     * ByteChunk.indexOf()} works for 0-127 ASCII chars only, and cannot find
     * any chars outside of the range. {@code ByteChunk.findByte()} works for
     * any ISO-8859-1 chars.
     */
    @Test
    public void testFindByte() throws UnsupportedEncodingException {
        // 0xa0 = 160 = &nbsp; character
        byte[] bytes = "Hello\u00a0world".getBytes("ISO-8859-1");
        final int len = bytes.length;

        // indexOf() does not work outside of 0-127
        Assert.assertEquals(5, ByteChunk.findByte(bytes, 0, len, (byte) '\u00a0'));
        Assert.assertEquals(-1, ByteChunk.indexOf(bytes, 0, len, '\u00a0'));

        Assert.assertEquals(0, ByteChunk.findByte(bytes, 0, len, (byte) 'H'));
        Assert.assertEquals(0, ByteChunk.indexOf(bytes, 0, len, 'H'));

        Assert.assertEquals(len - 1, ByteChunk.findByte(bytes, 0, len, (byte) 'd'));
        Assert.assertEquals(len - 1, ByteChunk.indexOf(bytes, 0, len, 'd'));

        Assert.assertEquals(-1, ByteChunk.findByte(bytes, 0, len, (byte) 'x'));
        Assert.assertEquals(-1, ByteChunk.indexOf(bytes, 0, len, 'x'));

        Assert.assertEquals(7, ByteChunk.findByte(bytes, 5, len, (byte) 'o'));
        Assert.assertEquals(7, ByteChunk.indexOf(bytes, 5, len, 'o'));

        Assert.assertEquals(-1, ByteChunk.findByte(bytes, 2, 5, (byte) 'w'));
        Assert.assertEquals(-1, ByteChunk.indexOf(bytes, 5, 5, 'w'));
    }


    @Test
    public void testIndexOf_Char() throws UnsupportedEncodingException {
        byte[] bytes = "Hello\u00a0world".getBytes("ISO-8859-1");
        final int len = bytes.length;

        ByteChunk bc = new ByteChunk();
        bc.setBytes(bytes, 0, len);

        Assert.assertEquals(0, bc.indexOf('H', 0));
        Assert.assertEquals(6, bc.indexOf('w', 0));

        // Does not work outside of 0-127
        Assert.assertEquals(-1, bc.indexOf('\u00a0', 0));

        bc.setBytes(bytes, 6, 5);
        Assert.assertEquals(1, bc.indexOf('o', 0));

        bc.setBytes(bytes, 6, 2);
        Assert.assertEquals(0, bc.indexOf('w', 0));
        Assert.assertEquals(-1, bc.indexOf('d', 0));
    }


    @Test
    public void testIndexOf_String() throws UnsupportedEncodingException {
        byte[] bytes = "Hello\u00a0world".getBytes("ISO-8859-1");
        final int len = bytes.length;

        ByteChunk bc = new ByteChunk();
        bc.setBytes(bytes, 0, len);

        Assert.assertEquals(0, bc.indexOf("Hello", 0, "Hello".length(), 0));
        Assert.assertEquals(2, bc.indexOf("ll", 0, 2, 0));
        Assert.assertEquals(2, bc.indexOf("Hello", 2, 2, 0));

        Assert.assertEquals(7, bc.indexOf("o", 0, 1, 5));

        // Does not work outside of 0-127
        Assert.assertEquals(-1, bc.indexOf("\u00a0", 0, 1, 0));

        bc.setBytes(bytes, 6, 5);
        Assert.assertEquals(1, bc.indexOf("o", 0, 1, 0));

        bc.setBytes(bytes, 6, 2);
        Assert.assertEquals(0, bc.indexOf("wo", 0, 1, 0));
        Assert.assertEquals(-1, bc.indexOf("d", 0, 1, 0));
    }


    @Test
    public void testFindBytes() throws UnsupportedEncodingException {
        byte[] bytes = "Hello\u00a0world".getBytes("ISO-8859-1");
        final int len = bytes.length;

        Assert.assertEquals(0, ByteChunk.findBytes(bytes, 0, len, new byte[] { 'H' }));
        Assert.assertEquals(5, ByteChunk.findBytes(bytes, 0, len, new byte[] {
                (byte) '\u00a0', 'x' }));
        Assert.assertEquals(5, ByteChunk.findBytes(bytes, 0, len - 4, new byte[] {
                'x', (byte) '\u00a0' }));
        Assert.assertEquals(len - 1, ByteChunk.findBytes(bytes, 2, len, new byte[] {
                'x', 'd' }));
        Assert.assertEquals(1, ByteChunk.findBytes(bytes, 0, len, new byte[] { 'o',
                'e' }));
        Assert.assertEquals(-1, ByteChunk.findBytes(bytes, 2, 5, new byte[] { 'w' }));
    }


    @Test
    public void testSerialization() throws Exception {
        String data = "Hello world!";
        byte[] bytes = data.getBytes(StandardCharsets.UTF_8);

        ByteChunk bcIn = new ByteChunk();
        bcIn.setBytes(bytes, 0, bytes.length);
        bcIn.setCharset(StandardCharsets.UTF_8);

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ObjectOutputStream oos = new ObjectOutputStream(baos);
        oos.writeObject(bcIn);
        oos.close();

        ByteArrayInputStream bais = new ByteArrayInputStream(baos.toByteArray());
        ObjectInputStream ois = new ObjectInputStream(bais);
        ByteChunk bcOut = (ByteChunk) ois.readObject();

        Assert.assertArrayEquals(bytes, bcOut.getBytes());
        Assert.assertEquals(bcIn.getCharset(), bcOut.getCharset());
    }


    @Test
    public void testToString() {
        ByteChunk bc = new ByteChunk();
        Assert.assertNull(bc.toString());
        byte[] data = new byte[8];
        bc.setBytes(data, 0, data.length);
        Assert.assertNotNull(bc.toString());
        bc.recycle();
        // toString() should behave consistently for new ByteChunk and
        // immediately after a call to recycle().
        Assert.assertNull(bc.toString());
    }


    @Test
    public void testEqualsIgnoreCase() {
        byte[] bytes = "Hello".getBytes();
        ByteChunk bc = new ByteChunk();
        bc.setBytes(bytes, 0, bytes.length);
        Assert.assertTrue(bc.equalsIgnoreCase("heLLo"));
        Assert.assertFalse(bc.equalsIgnoreCase("\u8a48\u8a65\u8a6c\u8a6c\u8a6f"));
    }


    /*
     * Appending to a chunk whose buffer has been read up to its limit used to fail (single byte) or never return
     * (arrays and ByteBuffers) because flushing the empty chunk did not make any space available.
     */
    @Test(timeout = 10000)
    public void testAppendByteAfterReadingEverything() throws IOException {
        Sink sink = new Sink();
        ByteChunk bc = createReadChunk(sink);

        bc.append((byte) 'e');

        Assert.assertEquals("e", bc.toString());
        bc.flushBuffer();
        Assert.assertEquals("e", sink.toString());
    }


    @Test(timeout = 10000)
    public void testAppendArrayAfterReadingEverything() throws IOException {
        Sink sink = new Sink();
        ByteChunk bc = createReadChunk(sink);

        bc.append(bytes("efghij"), 0, 6);

        Assert.assertEquals("efgh", sink.toString());
        Assert.assertEquals("ij", bc.toString());
        bc.flushBuffer();
        Assert.assertEquals("efghij", sink.toString());
    }


    @Test(timeout = 10000)
    public void testAppendByteBufferAfterReadingEverything() throws IOException {
        Sink sink = new Sink();
        ByteChunk bc = createReadChunk(sink);

        bc.append(ByteBuffer.wrap(bytes("efghij")));

        Assert.assertEquals("efgh", sink.toString());
        Assert.assertEquals("ij", bc.toString());
        bc.flushBuffer();
        Assert.assertEquals("efghij", sink.toString());
    }


    /*
     * Appending to a chunk that has been partly read writes the unread data and then has the whole buffer available.
     */
    @Test(timeout = 10000)
    public void testAppendByteAfterReadingPart() throws IOException {
        Sink sink = new Sink();
        ByteChunk bc = createReadChunk(sink, 3);

        bc.append((byte) 'e');

        Assert.assertEquals("d", sink.toString());
        Assert.assertEquals("e", bc.toString());
        Assert.assertEquals(0, bc.getStart());
        bc.flushBuffer();
        Assert.assertEquals("de", sink.toString());
    }


    @Test(timeout = 10000)
    public void testAppendArrayAfterReadingPart() throws IOException {
        // The data fits in the buffer once the unread data has been written
        Sink sink = new Sink();
        ByteChunk bc = createReadChunk(sink, 3);

        bc.append(bytes("efg"), 0, 3);

        Assert.assertEquals("d", sink.toString());
        Assert.assertEquals("efg", bc.toString());
        Assert.assertEquals(0, bc.getStart());

        // The data is larger than the buffer
        sink = new Sink();
        bc = createReadChunk(sink, 3);

        bc.append(bytes("efghij"), 0, 6);

        Assert.assertEquals("defgh", sink.toString());
        Assert.assertEquals("ij", bc.toString());
        bc.flushBuffer();
        Assert.assertEquals("defghij", sink.toString());
    }


    @Test(timeout = 10000)
    public void testAppendByteBufferAfterReadingPart() throws IOException {
        // The data fits in the buffer once the unread data has been written
        Sink sink = new Sink();
        ByteChunk bc = createReadChunk(sink, 3);

        bc.append(ByteBuffer.wrap(bytes("efg")));

        Assert.assertEquals("d", sink.toString());
        Assert.assertEquals("efg", bc.toString());
        Assert.assertEquals(0, bc.getStart());

        // The data is larger than the buffer
        sink = new Sink();
        bc = createReadChunk(sink, 3);

        bc.append(ByteBuffer.wrap(bytes("efghij")));

        Assert.assertEquals("defgh", sink.toString());
        Assert.assertEquals("ij", bc.toString());
        bc.flushBuffer();
        Assert.assertEquals("defghij", sink.toString());
    }


    /*
     * A chunk without an output channel that has been read to the end is empty, so it has room for data up to its
     * limit wherever reading left the start of the chunk.
     */
    @Test
    public void testAppendAfterReadingEverythingWithoutOutputChannel() throws IOException {
        ByteChunk bc = createReadChunk(null, 4);
        bc.append((byte) 'e');
        Assert.assertEquals("e", bc.toString());
        Assert.assertEquals(0, bc.getStart());

        bc = createReadChunk(null, 4);
        bc.append(bytes("efgh"), 0, 4);
        Assert.assertEquals("efgh", bc.toString());
        Assert.assertEquals(0, bc.getStart());

        bc = createReadChunk(null, 4);
        bc.append(ByteBuffer.wrap(bytes("efgh")));
        Assert.assertEquals("efgh", bc.toString());
        Assert.assertEquals(0, bc.getStart());

        // More data than the limit allows is still an overflow
        ByteChunk full = createReadChunk(null, 4);
        Assert.assertThrows(ByteChunk.BufferOverflowException.class, () -> full.append(bytes("efghi"), 0, 5));
    }


    /*
     * The start of an empty chunk is only moved when the data would not otherwise fit.
     */
    @Test
    public void testAppendToEmptyChunkWithSpaceKeepsStart() throws IOException {
        ByteChunk bc = new ByteChunk();
        bc.allocate(8, 8);
        bc.append(bytes("ab"), 0, 2);
        Assert.assertEquals(2, bc.subtract(new byte[2], 0, 2));
        Assert.assertEquals(2, bc.getStart());
        Assert.assertEquals(0, bc.getLength());

        bc.append(bytes("cd"), 0, 2);

        Assert.assertEquals("cd", bc.toString());
        Assert.assertEquals(2, bc.getStart());
    }


    @Test
    public void testCreate() {
        ByteChunk bc = new ByteChunk(16);
        Assert.assertEquals(16, bc.getBuffer().length);
        Assert.assertEquals(-1, bc.getLimit());
        Assert.assertEquals(0, bc.getLength());
        Assert.assertSame(ByteChunk.DEFAULT_CHARSET, bc.getCharset());
    }


    @Test
    public void testAllocate() throws IOException {
        ByteChunk bc = new ByteChunk();
        bc.allocate(8, 16);
        byte[] buffer = bc.getBuffer();
        Assert.assertEquals(8, buffer.length);
        Assert.assertEquals(16, bc.getLimit());

        // A buffer that is large enough is kept
        bc.allocate(4, -1);
        Assert.assertSame(buffer, bc.getBuffer());

        // A buffer that is too small is replaced
        bc.allocate(32, -1);
        Assert.assertEquals(32, bc.getBuffer().length);

        // The content is discarded along with the cached hash code
        bc.append(bytes("abc"), 0, 3);
        Assert.assertEquals('a', bc.subtract());
        Assert.assertNotEquals(0, bc.hashCode());
        bc.allocate(4, -1);
        Assert.assertEquals(0, bc.getStart());
        Assert.assertEquals(0, bc.getEnd());
        Assert.assertEquals(0, bc.hashCode());
    }


    @Test
    public void testClone() throws Exception {
        Assert.assertNull(new ByteChunk().clone().getBuffer());

        ByteChunk bc = new ByteChunk();
        bc.allocate(4, 4);
        bc.setByteOutputChannel(new Sink());
        bc.setByteInputChannel(new Source(bc, "def"));
        bc.append(bytes("abc"), 0, 3);

        ByteChunk clone = bc.clone();
        bc.getBuffer()[0] = 'x';
        Assert.assertEquals("abc", clone.toString());

        // The clone does not share the channels
        Assert.assertThrows(ByteChunk.BufferOverflowException.class, () -> clone.flushBuffer());
        Assert.assertEquals(3, clone.subtract(new byte[3], 0, 3));
        Assert.assertEquals(-1, clone.subtract());
    }


    @Test
    public void testAppendByte() throws IOException {
        Sink sink = new Sink();
        ByteChunk bc = new ByteChunk();
        bc.allocate(2, 2);
        bc.setByteOutputChannel(sink);

        bc.append((byte) 'a');
        bc.append((byte) 'b');
        Assert.assertEquals("", sink.toString());
        // The buffer is full so it is written out
        bc.append((byte) 'c');
        Assert.assertEquals("ab", sink.toString());
        Assert.assertEquals("c", bc.toString());
    }


    @Test
    public void testAppendByteWithoutOutputChannel() throws IOException {
        ByteChunk bc = new ByteChunk();
        bc.allocate(2, 2);
        bc.append((byte) 'a');
        bc.append((byte) 'b');
        Assert.assertThrows(ByteChunk.BufferOverflowException.class, () -> bc.append((byte) 'c'));
    }


    @Test
    public void testAppendByteChunk() throws IOException {
        ByteChunk src = chunk("xxabc", 2);
        ByteChunk bc = new ByteChunk();
        bc.append(src);
        Assert.assertEquals("abc", bc.toString());
    }


    @Test
    public void testAppendArrayWrittenDirectly() throws IOException {
        Sink sink = new Sink();
        ByteChunk bc = new ByteChunk();
        bc.allocate(4, 4);
        bc.setByteOutputChannel(sink);

        // An empty chunk passes data of exactly the limit straight to the channel
        bc.append(bytes("abcd"), 0, 4);
        Assert.assertEquals("abcd", sink.toString());
        Assert.assertEquals(0, bc.getLength());

        // Without a channel the data is kept
        ByteChunk noChannel = new ByteChunk();
        noChannel.allocate(4, 4);
        noChannel.append(bytes("abcd"), 0, 4);
        Assert.assertEquals("abcd", noChannel.toString());
    }


    @Test
    public void testAppendArrayOverflow() throws IOException {
        Sink sink = new Sink();
        ByteChunk bc = new ByteChunk();
        bc.allocate(4, 4);
        bc.setByteOutputChannel(sink);

        // Data of the limit does not go straight to the channel if the chunk is not empty
        bc.append(bytes("a"), 0, 1);
        bc.append(bytes("bcde"), 0, 4);
        Assert.assertEquals("abcd", sink.toString());
        Assert.assertEquals("e", bc.toString());

        // More than the limit: whole slices are written directly
        bc.append(bytes("fghijklm"), 0, 8);
        Assert.assertEquals("abcdefghijkl", sink.toString());
        Assert.assertEquals("m", bc.toString());
    }


    @Test
    public void testAppendByteBufferWrittenDirectly() throws IOException {
        Sink sink = new Sink();
        ByteChunk bc = new ByteChunk();
        bc.allocate(4, 4);
        bc.setByteOutputChannel(sink);

        ByteBuffer from = ByteBuffer.wrap(bytes("abcd"));
        bc.append(from);
        Assert.assertEquals("abcd", sink.toString());
        Assert.assertEquals(0, bc.getLength());
        Assert.assertFalse(from.hasRemaining());

        ByteChunk noChannel = new ByteChunk();
        noChannel.allocate(4, 4);
        noChannel.append(ByteBuffer.wrap(bytes("abcd")));
        Assert.assertEquals("abcd", noChannel.toString());
    }


    @Test
    public void testAppendByteBufferOverflow() throws IOException {
        Sink sink = new Sink();
        ByteChunk bc = new ByteChunk();
        bc.allocate(4, 4);
        bc.setByteOutputChannel(sink);

        bc.append(ByteBuffer.wrap(bytes("a")));
        bc.append(ByteBuffer.wrap(bytes("bcde")));
        Assert.assertEquals("abcd", sink.toString());
        Assert.assertEquals("e", bc.toString());

        ByteBuffer from = ByteBuffer.wrap(bytes("fghijklm"));
        bc.append(from);
        Assert.assertEquals("abcdefghijkl", sink.toString());
        Assert.assertEquals("m", bc.toString());
        Assert.assertFalse(from.hasRemaining());

        // What is left after the slices fills the buffer exactly
        bc.append(ByteBuffer.wrap(bytes("nopqrst")));
        Assert.assertEquals("abcdefghijklmnopqrst", sink.toString());
        Assert.assertEquals(0, bc.getLength());
    }


    @Test
    public void testMakeSpace() throws IOException {
        // A new buffer is at least 256 bytes
        ByteChunk bc = new ByteChunk();
        bc.append(bytes("abc"), 0, 3);
        Assert.assertEquals(256, bc.getBuffer().length);

        bc = new ByteChunk();
        bc.makeSpace(300);
        Assert.assertEquals(300, bc.getBuffer().length);

        // Growing doubles the buffer if that is enough
        bc = new ByteChunk(8);
        bc.append(bytes("abcdefghij"), 0, 10);
        Assert.assertEquals(16, bc.getBuffer().length);
        Assert.assertEquals("abcdefghij", bc.toString());

        // and otherwise adds the requested space as well
        bc = new ByteChunk(8);
        bc.append(new byte[20], 0, 20);
        Assert.assertEquals(36, bc.getBuffer().length);

        // but never grows beyond the limit
        bc = new ByteChunk();
        bc.allocate(8, 12);
        bc.append(bytes("abcdefghij"), 0, 10);
        Assert.assertEquals(12, bc.getBuffer().length);

        // Growing moves the content to the start of the new buffer
        bc = new ByteChunk(8);
        bc.append(bytes("abcdefgh"), 0, 8);
        Assert.assertEquals('a', bc.subtract());
        bc.append(bytes("ij"), 0, 2);
        Assert.assertEquals(0, bc.getStart());
        Assert.assertEquals("bcdefghij", bc.toString());
    }


    @Test
    public void testSubtract() throws IOException {
        ByteChunk bc = new ByteChunk();
        bc.setBytes(new byte[] { 'a', (byte) 0xFF }, 0, 2);
        Assert.assertEquals('a', bc.subtract());
        // A byte of 0xFF is not mistaken for the end of the data
        Assert.assertEquals(0xFF, bc.subtract());
        Assert.assertEquals(-1, bc.subtract());
        Assert.assertEquals(-1, bc.subtract(new byte[1], 0, 1));
        Assert.assertEquals(-1, bc.subtract(ByteBuffer.allocate(1)));
    }


    @Test
    public void testSubtractArray() throws IOException {
        ByteChunk bc = chunk("abcdef");
        byte[] dest = new byte[6];
        Assert.assertEquals(4, bc.subtract(dest, 1, 4));
        Assert.assertEquals("abcd", new String(dest, 1, 4, StandardCharsets.ISO_8859_1));
        Assert.assertEquals(2, bc.subtract(dest, 0, 6));
        Assert.assertEquals("ef", new String(dest, 0, 2, StandardCharsets.ISO_8859_1));
    }


    @Test
    public void testSubtractByteBuffer() throws IOException {
        ByteChunk bc = chunk("abcdef");
        ByteBuffer to = ByteBuffer.allocate(4);

        Assert.assertEquals(4, bc.subtract(to));
        // The buffer is ready to be read from its original position
        Assert.assertEquals(0, to.position());
        Assert.assertEquals(4, to.limit());
        Assert.assertEquals("abcd", StandardCharsets.ISO_8859_1.decode(to).toString());

        to.clear();
        to.position(1);
        Assert.assertEquals(2, bc.subtract(to));
        Assert.assertEquals(1, to.position());
        Assert.assertEquals(3, to.limit());
        Assert.assertEquals("ef", StandardCharsets.ISO_8859_1.decode(to).toString());
    }


    @Test
    public void testSubtractFromInputChannel() throws IOException {
        ByteChunk bc = new ByteChunk();
        bc.setByteInputChannel(new Source(bc, "ab", "c"));

        Assert.assertEquals('a', bc.subtract());
        Assert.assertEquals('b', bc.subtract());
        byte[] dest = new byte[2];
        Assert.assertEquals(1, bc.subtract(dest, 0, 2));
        Assert.assertEquals('c', dest[0]);
        Assert.assertEquals(-1, bc.subtract());
    }


    /*
     * An input channel may have no data available yet. Reading a single byte cannot report that so it must fail
     * rather than read beyond the end of the chunk.
     */
    @Test
    public void testSubtractWhenInputChannelHasNoData() throws IOException {
        ByteChunk bc = new ByteChunk();
        bc.setByteInputChannel(new Source(bc, "", "", "", "a"));

        Assert.assertEquals(0, bc.subtract(new byte[1], 0, 1));
        Assert.assertEquals(0, bc.subtract(ByteBuffer.allocate(1)));
        Assert.assertThrows(IOException.class, () -> bc.subtract());
        Assert.assertEquals(0, bc.getLength());

        Assert.assertEquals('a', bc.subtract());
        Assert.assertEquals(-1, bc.subtract());
    }


    /*
     * The deprecated method that reads a single byte fails in the same way.
     */
    @SuppressWarnings("deprecation")
    @Test
    public void testSubtractBWhenInputChannelHasNoData() throws IOException {
        ByteChunk bc = new ByteChunk();
        bc.setByteInputChannel(new Source(bc, "", "a"));

        Assert.assertThrows(IOException.class, () -> bc.subtractB());
        Assert.assertEquals(0, bc.getLength());

        Assert.assertEquals('a', bc.subtractB());
        Assert.assertEquals(-1, bc.subtractB());
    }


    @Test
    public void testToStringInternal() throws CharacterCodingException {
        ByteChunk bc = chunk("abc");
        Assert.assertEquals("abc", bc.toStringInternal(CodingErrorAction.REPORT, CodingErrorAction.REPORT));
        Assert.assertSame(ByteChunk.DEFAULT_CHARSET, bc.getCharset());

        ByteChunk empty = new ByteChunk();
        empty.setBytes(new byte[0], 0, 0);
        Assert.assertEquals("", empty.toString());
        Assert.assertEquals("", empty.toString(CodingErrorAction.REPORT, CodingErrorAction.REPORT));

        ByteChunk invalid = new ByteChunk();
        invalid.setBytes(new byte[] { 'a', (byte) 0xFF }, 0, 2);
        invalid.setCharset(StandardCharsets.UTF_8);
        Assert.assertThrows(CharacterCodingException.class,
                () -> invalid.toStringInternal(CodingErrorAction.REPORT, CodingErrorAction.REPORT));
        Assert.assertEquals("a\ufffd", invalid.toStringInternal(CodingErrorAction.REPLACE, CodingErrorAction.REPLACE));
        Assert.assertEquals("a\ufffd", invalid.toStringInternal(CodingErrorAction.REPLACE, CodingErrorAction.REPORT));
    }


    @Test
    public void testGetLong() {
        Assert.assertEquals(12345, chunk("12345").getLong());
    }


    @Test
    public void testEqualsObject() {
        ByteChunk bc = chunk("abc");
        Assert.assertTrue(bc.equals((Object) chunk("abc")));
        Assert.assertFalse(bc.equals((Object) chunk("abd")));
        Assert.assertFalse(bc.equals((Object) Integer.valueOf(1)));
    }


    @Test
    public void testHashCode() {
        Assert.assertEquals(0, new ByteChunk().hashCode());
        ByteChunk bc = chunk("xabc", 1);
        int hashCode = bc.hashCode();
        Assert.assertEquals(('a' * 37 + 'b') * 37 + 'c', hashCode);
        // The second call uses the cached value
        Assert.assertEquals(hashCode, bc.hashCode());
        Assert.assertEquals(hashCode, chunk("abc").hashCode());
        // Replacing the content clears the cached value
        bc.setBytes(bytes("abd"), 0, 3);
        assertContentAndHashCode("abd", bc);
    }


    @Test
    public void testHashCodeAfterAppend() throws IOException {
        ByteChunk bc = new ByteChunk();
        bc.allocate(16, 16);
        assertContentAndHashCode("", bc);

        bc.append((byte) 'a');
        assertContentAndHashCode("a", bc);

        bc.append(bytes("bc"), 0, 2);
        assertContentAndHashCode("abc", bc);

        bc.append(ByteBuffer.wrap(bytes("de")));
        assertContentAndHashCode("abcde", bc);

        bc.append(chunk("fg"));
        assertContentAndHashCode("abcdefg", bc);
    }


    @Test
    public void testHashCodeAfterSubtract() throws IOException {
        ByteChunk bc = chunk("abcdefg");
        assertContentAndHashCode("abcdefg", bc);

        Assert.assertEquals('a', bc.subtract());
        assertContentAndHashCode("bcdefg", bc);

        Assert.assertEquals(2, bc.subtract(new byte[2], 0, 2));
        assertContentAndHashCode("defg", bc);

        Assert.assertEquals(2, bc.subtract(ByteBuffer.allocate(2)));
        assertContentAndHashCode("fg", bc);
    }


    @SuppressWarnings("deprecation")
    @Test
    public void testHashCodeAfterSubtractB() throws IOException {
        ByteChunk bc = chunk("abc");
        assertContentAndHashCode("abc", bc);

        Assert.assertEquals('a', bc.subtractB());
        assertContentAndHashCode("bc", bc);

        // The input channel calculates the hash code, and so caches it, when it adds data
        ByteChunk fromChannel = new ByteChunk();
        fromChannel.setByteInputChannel(new HashingSource(fromChannel, "de"));
        Assert.assertEquals('d', fromChannel.subtractB());
        assertContentAndHashCode("e", fromChannel);
    }


    @Test
    public void testHashCodeAfterSetStartAndEnd() {
        ByteChunk bc = chunk("abcdef");
        assertContentAndHashCode("abcdef", bc);

        bc.setEnd(4);
        assertContentAndHashCode("abcd", bc);

        bc.setStart(1);
        assertContentAndHashCode("bcd", bc);
    }


    @Test
    public void testHashCodeAfterFlush() throws IOException {
        Sink sink = new Sink();
        ByteChunk bc = new ByteChunk();
        bc.allocate(4, 4);
        bc.setByteOutputChannel(sink);
        bc.append(bytes("abc"), 0, 3);
        assertContentAndHashCode("abc", bc);

        bc.flushBuffer();
        Assert.assertEquals("abc", sink.toString());
        assertContentAndHashCode("", bc);

        // The buffer is flushed part of the way through the append
        bc.append(bytes("de"), 0, 2);
        assertContentAndHashCode("de", bc);
        bc.append(bytes("fgh"), 0, 3);
        Assert.assertEquals("abcdefg", sink.toString());
        assertContentAndHashCode("h", bc);
    }


    @Test
    public void testHashCodeWhenOutputChannelUsesHashCode() throws IOException {
        // The output channel calculates the hash code, and so caches it, each time it is called
        HashingSink sink = new HashingSink();
        ByteChunk bc = new ByteChunk();
        bc.allocate(4, 4);
        bc.setByteOutputChannel(sink);
        sink.bc = bc;

        bc.append(bytes("abc"), 0, 3);
        bc.flushBuffer();
        assertContentAndHashCode("", bc);

        // The buffer is full so it is flushed before the byte is added
        bc.append(bytes("ab"), 0, 2);
        bc.append(bytes("cd"), 0, 2);
        bc.append((byte) 'e');
        assertContentAndHashCode("e", bc);

        // The buffer is filled, flushed and then the remaining data is added
        bc.append(bytes("fghij"), 0, 5);
        assertContentAndHashCode("ij", bc);

        // As above but part of the data is written directly while the buffer is empty
        bc.append(bytes("klmnopqrst"), 0, 10);
        assertContentAndHashCode("qrst", bc);

        bc.append(ByteBuffer.wrap(bytes("uv")));
        assertContentAndHashCode("uv", bc);

        bc.append(ByteBuffer.wrap(bytes("wxyzABCDE")));
        assertContentAndHashCode("CDE", bc);

        Assert.assertEquals("abcabcdefghijklmnopqrstuvwxyzAB", sink.toString());
    }


    @Test
    public void testHashCodeWhenInputChannelUsesHashCode() throws IOException {
        // The input channel calculates the hash code, and so caches it, each time it adds data
        ByteChunk bc = new ByteChunk();
        bc.setByteInputChannel(new HashingSource(bc, "ab", "cde", "fgh"));

        Assert.assertEquals('a', bc.subtract());
        assertContentAndHashCode("b", bc);
        Assert.assertEquals('b', bc.subtract());

        Assert.assertEquals(2, bc.subtract(new byte[2], 0, 2));
        assertContentAndHashCode("e", bc);
        Assert.assertEquals('e', bc.subtract());

        Assert.assertEquals(2, bc.subtract(ByteBuffer.allocate(2)));
        assertContentAndHashCode("h", bc);
    }


    @Test
    public void testHashCodeAfterRecycle() {
        ByteChunk bc = chunk("abc");
        assertContentAndHashCode("abc", bc);

        bc.recycle();
        Assert.assertEquals(0, bc.hashCode());
    }


    @Test
    public void testEqualsString() {
        ByteChunk bc = chunk("xxabc", 2);
        Assert.assertTrue(bc.equals("abc"));
        Assert.assertFalse(bc.equals("abd"));
        Assert.assertFalse(bc.equals("ab"));
        Assert.assertFalse(bc.equals("abcd"));
        Assert.assertFalse(new ByteChunk().equals("abc"));
        // Only works for characters in the range 0-127
        Assert.assertFalse(chunk("\u00e9").equals("\u00e9"));
    }


    @Test
    public void testEqualsIgnoreCaseString() {
        ByteChunk bc = chunk("xxAbC", 2);
        Assert.assertTrue(bc.equalsIgnoreCase("aBc"));
        Assert.assertFalse(bc.equalsIgnoreCase("aBd"));
        Assert.assertFalse(bc.equalsIgnoreCase("ab"));
        Assert.assertFalse(bc.equalsIgnoreCase("ab\u0100"));
        Assert.assertFalse(new ByteChunk().equalsIgnoreCase("abc"));
        // Works for characters in the range 0-255
        Assert.assertTrue(chunk("\u00e9").equalsIgnoreCase("\u00e9"));
    }


    @Test
    public void testEqualsBytes() {
        ByteChunk bc = chunk("xxabc", 2);
        Assert.assertTrue(bc.equals(chunk("abc")));
        Assert.assertTrue(bc.equals(bytes("yabc"), 1, 3));
        Assert.assertFalse(bc.equals(bytes("abd"), 0, 3));
        Assert.assertFalse(bc.equals(bytes("ab"), 0, 2));
        Assert.assertFalse(bc.equals((byte[]) null, 0, 3));
        Assert.assertFalse(new ByteChunk().equals(bytes("abc"), 0, 3));
        Assert.assertFalse(new ByteChunk().equals(bytes("abc"), 0, 0));
        Assert.assertTrue(new ByteChunk().equals(new ByteChunk()));
    }


    @Test
    public void testEqualsIgnoreCaseBytes() {
        ByteChunk bc = chunk("xxAbC", 2);
        Assert.assertTrue(bc.equalsIgnoreCase(bytes("yaBc"), 1, 3));
        Assert.assertFalse(bc.equalsIgnoreCase(bytes("aBd"), 0, 3));
        Assert.assertFalse(bc.equalsIgnoreCase(bytes("ab"), 0, 2));
        Assert.assertFalse(bc.equalsIgnoreCase(null, 0, 3));
        Assert.assertFalse(new ByteChunk().equalsIgnoreCase(bytes("abc"), 0, 3));
        Assert.assertFalse(new ByteChunk().equalsIgnoreCase(bytes("abc"), 0, 0));
        Assert.assertTrue(new ByteChunk().equalsIgnoreCase(null, 0, 0));
    }


    @Test
    public void testEqualsChars() {
        ByteChunk bc = chunk("xxabc", 2);
        CharChunk cc = new CharChunk();
        cc.setChars("yabc".toCharArray(), 1, 3);
        Assert.assertTrue(bc.equals(cc));
        Assert.assertFalse(bc.equals("abd".toCharArray(), 0, 3));
        Assert.assertFalse(bc.equals("ab".toCharArray(), 0, 2));
        Assert.assertFalse(bc.equals((char[]) null, 0, 3));
        Assert.assertFalse(new ByteChunk().equals("abc".toCharArray(), 0, 3));
        Assert.assertTrue(new ByteChunk().equals((char[]) null, 0, 0));
        // Only works for characters in the range 0-127
        Assert.assertFalse(chunk("\u00e9").equals("\u00e9".toCharArray(), 0, 1));
    }


    @Test
    public void testStartsWith() {
        ByteChunk bc = chunk("xxabcd", 2);
        Assert.assertTrue(bc.startsWith("ab", 0));
        Assert.assertTrue(bc.startsWith("cd", 2));
        Assert.assertFalse(bc.startsWith("ac", 0));
        Assert.assertFalse(bc.startsWith("cde", 2));
        Assert.assertFalse(new ByteChunk().startsWith("ab", 0));
    }


    @Test
    public void testStartsWithIgnoreCase() {
        ByteChunk bc = chunk("xxAbCd", 2);
        Assert.assertTrue(bc.startsWithIgnoreCase("aB", 0));
        Assert.assertTrue(bc.startsWithIgnoreCase("cD", 2));
        Assert.assertFalse(bc.startsWithIgnoreCase("ac", 0));
        Assert.assertFalse(bc.startsWithIgnoreCase("a\u0100", 0));
        Assert.assertFalse(bc.startsWithIgnoreCase("cde", 2));
        Assert.assertFalse(new ByteChunk().startsWithIgnoreCase("ab", 0));
    }


    private static ByteChunk chunk(String value) {
        return chunk(value, 0);
    }


    /*
     * The chunk starts at the given offset in its buffer.
     */
    private static ByteChunk chunk(String value, int offset) {
        byte[] bytes = bytes(value);
        ByteChunk bc = new ByteChunk();
        bc.setBytes(bytes, offset, bytes.length - offset);
        return bc;
    }


    /*
     * Creates a chunk with a limit of 4 bytes that has been filled and then read to the end, so that the start and the
     * end of the chunk are both at the limit.
     */
    private static ByteChunk createReadChunk(Sink sink) throws IOException {
        return createReadChunk(sink, 4);
    }


    /*
     * Creates a chunk with a limit of 4 bytes that has been filled with "abcd" and has then had the given number of
     * bytes read from it. The chunk has no output channel if the sink is null.
     */
    private static ByteChunk createReadChunk(Sink sink, int read) throws IOException {
        ByteChunk bc = new ByteChunk();
        bc.allocate(4, 4);
        if (sink != null) {
            bc.setByteOutputChannel(sink);
        }
        bc.append(bytes("ab"), 0, 2);
        bc.append(bytes("cd"), 0, 2);
        byte[] dest = new byte[read];
        Assert.assertEquals(read, bc.subtract(dest, 0, read));
        Assert.assertEquals("abcd".substring(0, read), new String(dest, StandardCharsets.ISO_8859_1));
        Assert.assertEquals(read, bc.getStart());
        Assert.assertEquals(4, bc.getEnd());
        return bc;
    }


    /*
     * Checks the content of the chunk and that the hash code is the one for that content rather than a value cached
     * before the content changed. The call leaves the hash code cached.
     */
    private static void assertContentAndHashCode(String expected, ByteChunk bc) {
        Assert.assertEquals(expected, bc.toString());
        Assert.assertEquals(bc.hash(), bc.hashCode());
        ByteChunk other = chunk(expected);
        Assert.assertTrue(bc.equals(other));
        Assert.assertEquals(other.hashCode(), bc.hashCode());
    }


    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.ISO_8859_1);
    }


    /*
     * Fills the chunk with each of the given values in turn and then reports the end of the data.
     */
    private static class Source implements ByteChunk.ByteInputChannel {

        private final ByteChunk bc;
        private final String[] values;
        private int next = 0;

        Source(ByteChunk bc, String... values) {
            this.bc = bc;
            this.values = values;
        }

        @Override
        public int realReadBytes() {
            if (next == values.length) {
                return -1;
            }
            byte[] bytes = bytes(values[next++]);
            bc.setBytes(bytes, 0, bytes.length);
            return bytes.length;
        }

        @Override
        public ByteBuffer getByteBuffer() {
            return null;
        }
    }


    /*
     * Calculates the hash code of the chunk, which caches it, after adding data.
     */
    private static class HashingSource extends Source {

        private final ByteChunk bc;

        HashingSource(ByteChunk bc, String... values) {
            super(bc, values);
            this.bc = bc;
        }

        @Override
        public int realReadBytes() {
            int result = super.realReadBytes();
            Assert.assertEquals(bc.hash(), bc.hashCode());
            return result;
        }
    }


    private static class Sink implements ByteChunk.ByteOutputChannel {

        private final ByteArrayOutputStream data = new ByteArrayOutputStream();

        @Override
        public void realWriteBytes(byte[] buf, int off, int len) {
            data.write(buf, off, len);
        }

        @Override
        public void realWriteBytes(ByteBuffer from) {
            byte[] bytes = new byte[from.remaining()];
            from.get(bytes);
            data.write(bytes, 0, bytes.length);
        }

        @Override
        public String toString() {
            return new String(data.toByteArray(), StandardCharsets.ISO_8859_1);
        }
    }


    /*
     * Calculates the hash code of the chunk, which caches it, before writing the data. The hash code has to be the
     * one for the content of the chunk at the time of the call.
     */
    private static class HashingSink extends Sink {

        private ByteChunk bc;

        @Override
        public void realWriteBytes(byte[] buf, int off, int len) {
            Assert.assertEquals(bc.hash(), bc.hashCode());
            super.realWriteBytes(buf, off, len);
        }

        @Override
        public void realWriteBytes(ByteBuffer from) {
            Assert.assertEquals(bc.hash(), bc.hashCode());
            super.realWriteBytes(from);
        }
    }
}
