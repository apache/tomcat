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


    /*
     * Creates a chunk with a limit of 4 chars that has been filled and then read to the end, so that the start and the
     * end of the chunk are both at the limit.
     */
    private static CharChunk createReadChunk(StringBuilder sink) throws IOException {
        CharChunk cc = new CharChunk();
        cc.allocate(4, 4);
        cc.setCharOutputChannel((buf, off, len) -> sink.append(buf, off, len));
        cc.append("ab".toCharArray(), 0, 2);
        cc.append("cd".toCharArray(), 0, 2);
        char[] dest = new char[4];
        Assert.assertEquals(4, cc.subtract(dest, 0, 4));
        Assert.assertEquals("abcd", new String(dest));
        Assert.assertEquals(4, cc.getStart());
        Assert.assertEquals(4, cc.getEnd());
        return cc;
    }
}
