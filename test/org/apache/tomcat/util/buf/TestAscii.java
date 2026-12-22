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

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;

import org.junit.Assert;
import org.junit.Test;

public class TestAscii {

    @Test
    public void testParseLong1() {
        String value = "9223372036854775807"; // Long.MAX_VALUE
        byte[] bytes = value.getBytes(StandardCharsets.US_ASCII);
        long result = Ascii.parseLong(bytes, 0, bytes.length);
        Assert.assertEquals(value, String.valueOf(result));
    }

    @Test(expected = NumberFormatException.class)
    public void testParseLong2() {
        byte[] bytes = "9223372036854775808".getBytes(StandardCharsets.US_ASCII); // Long.MAX_VALUE + 1
        long result = Ascii.parseLong(bytes, 0, bytes.length);
        Assert.fail("NumberFormatException expected, got: " + result);
    }

    @Test(expected = NumberFormatException.class)
    public void testParseLong3() {
        byte[] bytes = "9223372036854775810".getBytes(StandardCharsets.US_ASCII); // Long.MAX_VALUE + 3
        long result = Ascii.parseLong(bytes, 0, bytes.length);
        Assert.fail("NumberFormatException expected, got: " + result);
    }

    @Test(expected = NumberFormatException.class)
    public void testParseLong4() {
        BigInteger x = BigInteger.valueOf(5000000000L).shiftLeft(32);
        byte[] bytes = String.valueOf(x).getBytes(StandardCharsets.US_ASCII);
        long result = Ascii.parseLong(bytes, 0, bytes.length);
        Assert.fail("NumberFormatException expected, got: " + result);
    }

    @Test
    public void testParseLong5() {
        String value = "9223372036854775806"; // Long.MAX_VALUE - 1
        byte[] bytes = value.getBytes(StandardCharsets.US_ASCII);
        long result = Ascii.parseLong(bytes, 0, bytes.length);
        Assert.assertEquals(value, String.valueOf(result));
    }

    @Test
    public void testParseLongOffset() {
        byte[] bytes = "x123x".getBytes(StandardCharsets.US_ASCII);
        Assert.assertEquals(12, Ascii.parseLong(bytes, 1, 2));
    }

    @Test
    public void testParseLongInvalid() {
        byte[] bytes = "1a".getBytes(StandardCharsets.US_ASCII);
        Assert.assertThrows(NumberFormatException.class, () -> Ascii.parseLong(null, 0, 1));
        Assert.assertThrows(NumberFormatException.class, () -> Ascii.parseLong(bytes, 0, 0));
        Assert.assertThrows(NumberFormatException.class, () -> Ascii.parseLong(bytes, 0, -1));
        // Not a digit at the start, or later
        Assert.assertThrows(NumberFormatException.class, () -> Ascii.parseLong(bytes, 1, 1));
        Assert.assertThrows(NumberFormatException.class, () -> Ascii.parseLong(bytes, 0, 2));
        // The characters either side of the digits, at the start and later
        for (String value : new String[] { "/", ":", "1/", "1:" }) {
            byte[] notDigits = value.getBytes(StandardCharsets.US_ASCII);
            Assert.assertThrows(value, NumberFormatException.class,
                    () -> Ascii.parseLong(notDigits, 0, notDigits.length));
        }
        // A byte that would be a digit if its high bit were ignored
        Assert.assertThrows(NumberFormatException.class,
                () -> Ascii.parseLong(new byte[] { (byte) ('1' | 0x80) }, 0, 1));
    }

    @Test
    public void testToLower() {
        Assert.assertEquals('a', Ascii.toLower('A'));
        Assert.assertEquals('z', Ascii.toLower('Z'));
        Assert.assertEquals('a', Ascii.toLower('a'));
        Assert.assertEquals('@', Ascii.toLower('@'));
        Assert.assertEquals('[', Ascii.toLower('['));
        // Only ASCII letters change, including when a byte with the high bit set is passed
        Assert.assertEquals(0xC0, Ascii.toLower(0xC0));
        Assert.assertEquals(0xC1, Ascii.toLower((byte) 0xC1));
    }
}
