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
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CoderResult;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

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


    /*
     * Compare the results with the JDK's UTF-8 encoder for every input of up to three characters made of one, two,
     * three and four byte characters and malformed surrogates, for every output size, with and without arrays. The
     * characters include the first and the last character of each encoded length, the first and the last high and low
     * surrogate and the characters either side of the surrogates.
     */
    @Test
    public void testSameAsJdk() {
        char[] pool = new char[] { '\u0000', 'a', '\u007f', '\u0080', '\u00e9', '\u07ff', '\u0800', '\ud7ff',
                '\ud800', '\udbff', '\udc00', '\udfff', '\ue000', '\uffff' };
        List<String> inputs = new ArrayList<>();
        inputs.add("");
        for (int length = 1; length <= 3; length++) {
            List<String> longer = new ArrayList<>();
            for (String input : inputs) {
                if (input.length() == length - 1) {
                    for (char c : pool) {
                        longer.add(input + c);
                    }
                }
            }
            inputs.addAll(longer);
        }

        for (String input : inputs) {
            for (int outSize = 0; outSize <= 12; outSize++) {
                for (boolean inArray : new boolean[] { true, false }) {
                    for (boolean outArray : new boolean[] { true, false }) {
                        String tomcat = encode(new Utf8Encoder(), input, outSize, inArray, outArray);
                        String jdk = encode(StandardCharsets.UTF_8.newEncoder(), input, outSize, inArray, outArray);
                        if (tomcat.startsWith("OVERFLOW") && jdk.startsWith("MALFORMED[1]") &&
                                freeBytes(tomcat, outSize) < 4) {
                            /*
                             * When the output does not have space for a surrogate pair and the next input is
                             * malformed, Tomcat reports the overflow first and the JDK the malformed input. Both stop
                             * at the same place and a caller that makes space in the output then sees the malformed
                             * input. With space for a surrogate pair, the malformed input has to be reported.
                             */
                            jdk = "OVERFLOW" + jdk.substring("MALFORMED[1]".length());
                        }
                        Assert.assertEquals(dump(input) + " into " + outSize + " bytes, input array " + inArray +
                                ", output array " + outArray, jdk, tomcat);
                    }
                }
            }
        }
    }


    @Test
    public void testEncodeLoopArray() {
        doTestEncodeLoop(true);
    }


    @Test
    public void testEncodeLoopNoArray() {
        doTestEncodeLoop(false);
    }


    private void doTestEncodeLoop(boolean array) {
        // A complete input
        Assert.assertEquals("UNDERFLOW 4 c3a9e0a080f0908080", encodeLoop("\u00e9\u0800\ud800\udc00", 12, array));
        // A high surrogate at the end of the input needs more input
        Assert.assertEquals("UNDERFLOW 1 61", encodeLoop("a\ud800", 12, array));
        // A low surrogate without a high surrogate
        Assert.assertEquals("MALFORMED[1] 1 61", encodeLoop("a\udc00b", 12, array));
        // Not enough space for each length of character
        Assert.assertEquals("OVERFLOW 1 61", encodeLoop("ab", 1, array));
        Assert.assertEquals("OVERFLOW 1 61", encodeLoop("a\u00e9", 2, array));
        Assert.assertEquals("OVERFLOW 1 61", encodeLoop("a\u0800", 3, array));
        Assert.assertEquals("OVERFLOW 1 61", encodeLoop("a\ud800\udc00", 4, array));
        // The output is full exactly at the end of the input
        Assert.assertEquals("UNDERFLOW 2 61c3a9", encodeLoop("a\u00e9", 3, array));
        // Nothing to encode
        Assert.assertEquals("UNDERFLOW 0 ", encodeLoop("", 3, array));
    }


    private static String encodeLoop(String input, int outSize, boolean array) {
        CharBuffer in = array ? CharBuffer.wrap(input.toCharArray()) : CharBuffer.wrap(input);
        ByteBuffer out = array ? ByteBuffer.allocate(outSize) : ByteBuffer.allocateDirect(outSize);
        CoderResult result = new Utf8Encoder().encodeLoop(in, out);
        return result + " " + in.position() + " " + bytes(out);
    }


    private static String encode(CharsetEncoder encoder, String input, int outSize, boolean inArray,
            boolean outArray) {
        CharBuffer in = inArray ? CharBuffer.wrap(input.toCharArray()) : CharBuffer.wrap(input);
        ByteBuffer out = outArray ? ByteBuffer.allocate(outSize) : ByteBuffer.allocateDirect(outSize);
        CoderResult result = encoder.encode(in, out, true);
        return result + " " + in.position() + " " + bytes(out);
    }


    /*
     * The space left in the output, given a result that ends with the bytes written in hex.
     */
    private static int freeBytes(String result, int outSize) {
        String hex = result.substring(result.lastIndexOf(' ') + 1);
        return outSize - hex.length() / 2;
    }


    private static String bytes(ByteBuffer out) {
        out.flip();
        byte[] result = new byte[out.remaining()];
        out.get(result);
        return HexFormat.of().formatHex(result);
    }


    private static String dump(String input) {
        StringBuilder result = new StringBuilder();
        for (char c : input.toCharArray()) {
            result.append(String.format("U+%04X ", Integer.valueOf(c)));
        }
        return result.toString().trim();
    }
}
