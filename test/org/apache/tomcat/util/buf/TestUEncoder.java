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

import org.apache.tomcat.util.buf.UEncoder.SafeCharsSet;

/**
 * Test cases for {@link UEncoder}.
 */
public class TestUEncoder {

    @Test
    public void testEncodeURLWithSlashInit() throws IOException {
        UEncoder urlEncoder = new UEncoder(SafeCharsSet.WITH_SLASH);

        String s = "a+b/c/d+e.class";
        Assert.assertTrue(urlEncoder.encodeURL(s, 0, s.length()).equals(
                "a%2bb/c/d%2be.class"));
        Assert.assertTrue(urlEncoder.encodeURL(s, 2, s.length() - 2).equals(
                "b/c/d%2be.cla"));

        s = new String(new char[] { 0xD801, 0xDC01 });
        Assert.assertTrue(urlEncoder.encodeURL(s, 0, s.length())
                .equals("%f0%90%90%81"));
    }


    @Test
    public void testEncodeURLUnpairedSurrogateDoesNotLeak() throws IOException {
        UEncoder urlEncoder = new UEncoder(SafeCharsSet.DEFAULT);

        // A string ending with an unpaired high surrogate. The surrogate
        // cannot be encoded. It must not be retained by the encoder and
        // combined with the start of a later, unrelated string.
        String loneHigh = "ab" + '\uD800';
        urlEncoder.encodeURL(loneHigh, 0, loneHigh.length());

        String low = '\uDC00' + "cd";
        String result = urlEncoder.encodeURL(low, 0, low.length()).toString();

        // The result must match that of a fresh encoder, i.e. the unpaired
        // low surrogate must be replaced, not paired with the leftover high
        // surrogate from the previous call
        UEncoder fresh = new UEncoder(SafeCharsSet.DEFAULT);
        Assert.assertEquals(fresh.encodeURL(low, 0, low.length()).toString(),
                result);
    }


    @Test
    public void testEncodeURLUnpairedHighSurrogate() throws IOException {
        char high = (char) 0xD800;
        // Encoded in place, as the JDK's URLEncoder does
        doTestEncodeURL(high + "x ", "%3fx%20");
        doTestEncodeURL(high + "x", "%3fx");
        doTestEncodeURL("a" + high, "a%3f");
        doTestEncodeURL(high + "" + (char) 0xE000, "%3f%ee%80%80");
        // An unpaired low surrogate is replaced by the encoder
        doTestEncodeURL((char) 0xDC00 + "x", "%3fx");
    }


    @Test
    public void testEncodeURLSurrogateRangeEnds() throws IOException {
        // The first and the last surrogates of each range, as pairs
        doTestEncodeURL("\uD800\uDC00", "%f0%90%80%80");
        doTestEncodeURL("\uDBFF\uDFFF", "%f4%8f%bf%bf");
        // The last surrogate of each range, unpaired
        doTestEncodeURL((char) 0xDBFF + "x", "%3fx");
        doTestEncodeURL((char) 0xDFFF + "x", "%3fx");
    }


    @Test
    public void testEncodeURLAfterFailedCall() throws IOException {
        UEncoder urlEncoder = new UEncoder(SafeCharsSet.DEFAULT);
        String loneHigh = "a\uD800";
        // The end is after the end of the string so the call fails once the high surrogate has been read
        Assert.assertThrows(StringIndexOutOfBoundsException.class,
                () -> urlEncoder.encodeURL(loneHigh, 0, loneHigh.length() + 1));
        // The high surrogate from the failed call must not be combined with this low surrogate
        String low = "\uDC00";
        Assert.assertEquals("%3f", urlEncoder.encodeURL(low, 0, low.length()).toString());
    }


    @Test
    public void testEncodeURLSurrogatePairSplitByEnd() throws IOException {
        UEncoder urlEncoder = new UEncoder(SafeCharsSet.DEFAULT);
        String s = "a\uD801\uDC01";
        // The range to encode ends between the surrogates so the high surrogate is unpaired
        Assert.assertEquals("a%3f", urlEncoder.encodeURL(s, 0, 2).toString());
    }


    private void doTestEncodeURL(String s, String expected) throws IOException {
        UEncoder urlEncoder = new UEncoder(SafeCharsSet.DEFAULT);
        Assert.assertEquals(expected, urlEncoder.encodeURL(s, 0, s.length()).toString());
        // The same encoder again
        Assert.assertEquals(expected, urlEncoder.encodeURL(s, 0, s.length()).toString());
    }
}
