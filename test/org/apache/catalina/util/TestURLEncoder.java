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
package org.apache.catalina.util;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.util.buf.UDecoder;

public class TestURLEncoder {

    private static final String SPACE = " ";
    private static final String DOLLAR = "$";
    private static final String AMPERSAND = "&";
    private static final String AMPERSAND_ENCODED = "%26";

    @Test
    public void testClone() {
        URLEncoder original = new URLEncoder();
        URLEncoder clone = (URLEncoder) original.clone();

        // Ensure encode as space is not shared
        original.setEncodeSpaceAsPlus(true);
        Assert.assertNotEquals(original.encode(SPACE, StandardCharsets.UTF_8),
                clone.encode(SPACE, StandardCharsets.UTF_8));

        // Ensure safe characters is not shared
        original.addSafeCharacter('$');
        Assert.assertNotEquals(original.encode(DOLLAR, StandardCharsets.UTF_8),
                clone.encode(DOLLAR, StandardCharsets.UTF_8));
    }


    @Test
    public void testRemoveSafeCharacter() {
        URLEncoder xml = (URLEncoder) URLEncoder.DEFAULT.clone();
        // This should not encode '&'
        Assert.assertEquals(AMPERSAND, xml.encode(AMPERSAND, StandardCharsets.UTF_8));
        xml.removeSafeCharacter('&');
        Assert.assertEquals(AMPERSAND_ENCODED, xml.encode(AMPERSAND, StandardCharsets.UTF_8));
    }


    @Test(expected = IllegalArgumentException.class)
    public void testOssFuzz01() {
        /*
         * Round-trip URL encoding with ASCII only works for valid ASCII characters.
         */
        testRoundTrip("\uFFFD", StandardCharsets.US_ASCII);
    }


    @Test
    public void testOssFuzz02() {
        testRoundTrip("\uFFFD", StandardCharsets.UTF_8);
    }


    @Test
    public void testSurrogatePair() {
        Assert.assertEquals("a%F0%90%90%81b",
                URLEncoder.DEFAULT.encode("a\uD801\uDC01b", StandardCharsets.UTF_8));
        // The first and the last surrogates of each range
        Assert.assertEquals("%F0%90%80%80", URLEncoder.DEFAULT.encode("\uD800\uDC00", StandardCharsets.UTF_8));
        Assert.assertEquals("%F4%8F%BF%BF", URLEncoder.DEFAULT.encode("\uDBFF\uDFFF", StandardCharsets.UTF_8));
    }


    @Test
    public void testUnpairedHighSurrogate() {
        // Followed by safe characters only
        doTestUnpairedSurrogate("\uD801abc");
        // At the end of the input
        doTestUnpairedSurrogate("abc\uD801");
        // Followed by safe characters and then a low surrogate
        doTestUnpairedSurrogate("\uD801abc\uDC01");
        // Followed by a character that is encoded
        doTestUnpairedSurrogate("\uD801 ");
        // The last high surrogate
        doTestUnpairedSurrogate("\uDBFFabc");
    }


    @Test
    public void testUnpairedLowSurrogate() {
        doTestUnpairedSurrogate("\uDC01abc");
        doTestUnpairedSurrogate("abc\uDFFF");
    }


    @Test
    public void testUnpairedSurrogateSafeCharacter() {
        // Safe characters are passed through without being checked
        URLEncoder encoder = (URLEncoder) URLEncoder.DEFAULT.clone();
        encoder.addSafeCharacter('\uD801');
        Assert.assertEquals("\uD801abc", encoder.encode("\uD801abc", StandardCharsets.UTF_8));
    }


    private void doTestUnpairedSurrogate(String input) {
        Assert.assertThrows(IllegalArgumentException.class,
                () -> URLEncoder.DEFAULT.encode(input, StandardCharsets.UTF_8));
    }


    private void testRoundTrip(String input, Charset charset) {
        URLEncoder encoder = new URLEncoder();

        String encoded = encoder.encode(input, charset);
        String decoded = UDecoder.URLDecode(encoded, charset);

        Assert.assertEquals(input, decoded);
    }
}
