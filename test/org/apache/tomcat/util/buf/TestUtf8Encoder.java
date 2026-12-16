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

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CoderResult;

import org.junit.Assert;
import org.junit.Test;

public class TestUtf8Encoder {

    /*
     * A high surrogate followed by a character from U+E000 to U+FFFF is not a surrogate pair. It used to be encoded as
     * if it were one, giving the wrong character or bytes that are not valid UTF-8.
     */
    @Test
    public void testHighSurrogateNotFollowedByLowSurrogateArray() {
        doTestHighSurrogateNotFollowedByLowSurrogate(true);
    }


    @Test
    public void testHighSurrogateNotFollowedByLowSurrogateNoArray() {
        doTestHighSurrogateNotFollowedByLowSurrogate(false);
    }


    private void doTestHighSurrogateNotFollowedByLowSurrogate(boolean array) {
        for (String value : new String[] { "a\uD800\uE000", "a\uDBFF\uFFFF" }) {
            CharBuffer in = array ? CharBuffer.wrap(value.toCharArray()) : CharBuffer.wrap(value);
            ByteBuffer out = ByteBuffer.allocate(10);

            CoderResult result = new Utf8Encoder().encode(in, out, true);

            Assert.assertTrue(result.isMalformed());
            Assert.assertEquals(1, result.length());
            // The malformed input starts at the high surrogate
            Assert.assertEquals(1, in.position());
            Assert.assertEquals(1, out.position());
        }
    }


    /*
     * Buffers that share an array with other buffers, such as slices, start at an offset in the array. The offset used
     * to be ignored so the wrong characters were encoded and the bytes were written over the start of the array.
     */
    @Test
    public void testSlicedBuffers() {
        CharBuffer in = CharBuffer.wrap("xx\u00E9b".toCharArray());
        in.position(2);
        in = in.slice();
        ByteBuffer array = ByteBuffer.allocate(8);
        array.position(3);
        ByteBuffer out = array.slice();

        CoderResult result = new Utf8Encoder().encode(in, out, true);

        Assert.assertTrue(result.isUnderflow());
        Assert.assertEquals(2, in.position());
        Assert.assertEquals(3, out.position());
        Assert.assertArrayEquals(new byte[] { 0, 0, 0, (byte) 0xC3, (byte) 0xA9, 'b', 0, 0 }, array.array());
    }
}
