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

import java.math.BigInteger;
import java.util.Arrays;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.util.res.StringManager;

/**
 * Test cases for {@link Asn1Parser}.
 */
public class TestAsn1Parser {

    private static final StringManager sm = StringManager.getManager(Asn1Parser.class);

    private static final int MAX_LENGTH_OCTETS = 126;


    /*
     * Note: parseLength() reads the length field directly, so the source arrays below start with the length identifier
     * octet rather than with a tag. The values used where a message is checked are kept below 1000 because the
     * MessageFormat used by StringManager applies locale specific grouping separators to numbers.
     */

    @Test
    public void testShortFormLength() {
        assertLength(new byte[] { 0x05, 1, 2, 3, 4, 5 }, 5);
    }


    @Test
    public void testShortFormMaxLength() {
        // The short form covers lengths up to 127
        byte[] source = new byte[1 + 127];
        source[0] = 0x7F;
        assertLength(source, 127);
    }


    @Test
    public void testLongFormLength() {
        assertLength(new byte[] { (byte) 0x81, 0x05, 1, 2, 3, 4, 5 }, 5);
    }


    @Test
    public void testLongFormZeroLength() {
        // A non-minimal zero length is accepted: BER permits more octets than needed
        assertLength(new byte[] { (byte) 0x82, 0x00, 0x00 }, 0);
    }


    @Test
    public void testNonMinimalLengthMoreThanFourOctets() {
        // 0x85 with a five octet length for the value 10. The limit of four length
        // octets that this parser previously enforced rejected this encoding, but it
        // is valid BER.
        assertLength(new byte[] { (byte) 0x85, 0x00, 0x00, 0x00, 0x00, 0x0A, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10 }, 10);
    }


    @Test
    public void testMaxPermittedLengthOctets() {
        // 0xFE requests 126 subsequent octets, the maximum X.690 8.1.3.5 c) permits
        byte[] source = new byte[1 + MAX_LENGTH_OCTETS];
        source[0] = (byte) 0xFE;
        assertLength(source, 0);
    }


    @Test
    public void testReservedLengthOctetCount() {
        // X.690 8.1.3.5 c) prohibits the identifier value 0xFF, which would request
        // 127 subsequent octets
        byte[] source = new byte[1 + 127];
        source[0] = (byte) 0xFF;
        assertLengthRejected(source, "asn1Parser.lengthOctetsInvalid", Integer.valueOf(127),
                Integer.valueOf(MAX_LENGTH_OCTETS));
    }


    @Test
    public void testIndefiniteLengthRejected() {
        // X.690 8.1.3.6.1 defines 0x80 as the indefinite length form, which DER does
        // not permit. Treating it as a length of zero, as this parser previously did,
        // silently consumes the identifier and desynchronises the parse.
        assertLengthRejected(new byte[] { (byte) 0x80 }, "asn1Parser.indefiniteLength");
    }


    @Test
    public void testShortFormExceedsRemainingData() {
        // The decoded length, not a placeholder, must be reported
        assertLengthRejected(new byte[] { 0x0A, 1, 2, 3 }, "asn1Parser.lengthInvalid", Integer.valueOf(10),
                Integer.valueOf(3));
    }


    @Test
    public void testLongFormExceedsRemainingData() {
        assertLengthRejected(new byte[] { (byte) 0x82, 0x00, (byte) 0xC8, 1, 2, 3 }, "asn1Parser.lengthInvalid",
                Integer.valueOf(200), Integer.valueOf(3));
    }


    @Test
    public void testLengthExactlyMaximumValue() {
        // Integer.MAX_VALUE is representable, so this fails on the remaining data
        // rather than as an unsupported length
        byte[] source = new byte[] { (byte) 0x84, 0x7F, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF };
        assertLengthRejected(source, "asn1Parser.lengthInvalid", Integer.valueOf(Integer.MAX_VALUE),
                Integer.valueOf(0));
    }


    @Test
    public void testLengthExceedingMaximumValue() {
        byte[] source = new byte[] { (byte) 0x84, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF };
        assertLengthRejected(source, "asn1Parser.lengthUnsupported", new BigInteger("4294967295"),
                Integer.valueOf(Integer.MAX_VALUE));
    }


    @Test
    public void testLengthOctetsTruncated() {
        // The length identifier requests four octets but the input provides one. The
        // input is truncated rather than the length invalid.
        assertLengthRejected(new byte[] { (byte) 0x84, 0x00 }, "asn1Parser.truncatedData", Integer.valueOf(1),
                Integer.valueOf(0));
    }


    @Test
    public void testFullLengthReportsActualLength() {
        byte[] source = new byte[] { 0x0A, 1, 2, 3 };
        try {
            new Asn1Parser(source).parseFullLength();
            Assert.fail("Expected an IllegalArgumentException for " + Arrays.toString(source));
        } catch (IllegalArgumentException e) {
            Assert.assertEquals(sm.getString("asn1Parser.lengthInvalid", Integer.valueOf(10), Integer.valueOf(3)),
                    e.getMessage());
        }
    }


    @Test
    public void testFullLength() {
        Asn1Parser parser = new Asn1Parser(new byte[] { 0x03, 1, 2, 3 });
        parser.parseFullLength();
        Assert.assertFalse(parser.eof());
    }


    @Test
    public void testFullLengthShorterThanData() {
        byte[] source = new byte[] { 0x02, 1, 2, 3 };
        try {
            new Asn1Parser(source).parseFullLength();
            Assert.fail("Expected an IllegalArgumentException for " + Arrays.toString(source));
        } catch (IllegalArgumentException e) {
            Assert.assertEquals(sm.getString("asn1Parser.lengthInvalid", Integer.valueOf(2), Integer.valueOf(3)),
                    e.getMessage());
        }
    }


    @Test
    public void testPeekTag() {
        Asn1Parser parser = new Asn1Parser(new byte[] { (byte) 0xA1, 0x00 });
        Assert.assertEquals(0xA1, parser.peekTag());
        // Peeking does not consume the tag
        Assert.assertEquals(0xA1, parser.peekTag());
        Assert.assertEquals(0, parser.parseAttributeAsBytes(1).length);
        Assert.assertTrue(parser.eof());
    }


    @Test
    public void testPeekTagNoData() {
        Asn1Parser parser = new Asn1Parser(new byte[0]);
        Assert.assertTrue(parser.eof());
        try {
            parser.peekTag();
            Assert.fail();
        } catch (IllegalArgumentException e) {
            Assert.assertEquals(sm.getString("asn1Parser.truncatedData", Integer.valueOf(1), Integer.valueOf(0)),
                    e.getMessage());
        }
    }


    @Test
    public void testTagMismatch() {
        try {
            new Asn1Parser(new byte[] { Asn1Parser.TAG_NULL, 0x00 }).parseInt();
            Assert.fail();
        } catch (IllegalArgumentException e) {
            Assert.assertEquals(sm.getString("asn1Parser.tagMismatch", Integer.valueOf(Asn1Parser.TAG_INTEGER),
                    Integer.valueOf(Asn1Parser.TAG_NULL)), e.getMessage());
        }
    }


    @Test
    public void testParseValues() {
        byte[] source = new byte[] {
                Asn1Parser.TAG_INTEGER, 0x02, (byte) 0xFF, 0x00,
                Asn1Parser.TAG_OCTET_STRING, 0x02, 0x01, 0x02,
                Asn1Parser.TAG_NULL, 0x00,
                Asn1Parser.TAG_OID, 0x03, 0x2A, (byte) 0x86, 0x48,
                Asn1Parser.TAG_UTF8STRING, 0x02, 'h', 'i',
                (byte) (Asn1Parser.TAG_ATTRIBUTE_BASE + 3), 0x01, 0x07,
                0x05, 0x06 };
        Asn1Parser parser = new Asn1Parser(source);
        Assert.assertEquals(BigInteger.valueOf(-256), parser.parseInt());
        Assert.assertArrayEquals(new byte[] { 0x01, 0x02 }, parser.parseOctetString());
        parser.parseNull();
        Assert.assertArrayEquals(new byte[] { 0x2A, (byte) 0x86, 0x48 }, parser.parseOIDAsBytes());
        Assert.assertEquals("hi", parser.parseUTF8String());
        Assert.assertArrayEquals(new byte[] { 0x07 }, parser.parseAttributeAsBytes(3));
        byte[] dest = new byte[2];
        parser.parseBytes(dest);
        Assert.assertArrayEquals(new byte[] { 0x05, 0x06 }, dest);
        Assert.assertTrue(parser.eof());
    }


    @Test
    public void testParseBytesTruncated() {
        Asn1Parser parser = new Asn1Parser(new byte[] { 0x01, 0x02 });
        try {
            parser.parseBytes(new byte[3]);
            Assert.fail();
        } catch (IllegalArgumentException e) {
            Assert.assertEquals(sm.getString("asn1Parser.truncatedData", Integer.valueOf(3), Integer.valueOf(2)),
                    e.getMessage());
        }
    }


    @Test
    public void testNestedSequences() {
        // SEQUENCE { INTEGER 1, SEQUENCE { NULL } } followed by an empty SEQUENCE
        byte[] source = new byte[] { 0x30, 0x07, 0x02, 0x01, 0x01, 0x30, 0x02, 0x05, 0x00, 0x30, 0x00 };
        Asn1Parser parser = new Asn1Parser(source);
        Assert.assertFalse(parser.isAtEndOfSequence());
        Assert.assertEquals(0, parser.getNestedSequenceLevel());

        parser.parseTagSequence();
        Assert.assertEquals(7, parser.parseLength());
        Assert.assertFalse(parser.isAtEndOfSequence());
        Assert.assertEquals(BigInteger.ONE, parser.parseInt());
        Assert.assertFalse(parser.isAtEndOfSequence());

        parser.parseTagSequence();
        Assert.assertEquals(2, parser.getNestedSequenceLevel());
        Assert.assertEquals(2, parser.parseLength());
        parser.parseNull();
        // Both sequences end here
        Assert.assertTrue(parser.isAtEndOfSequence());
        Assert.assertEquals(2, parser.getNestedSequenceLevel());

        // Starting a new sequence discards the sequences that have ended
        parser.parseTagSequence();
        Assert.assertEquals(1, parser.getNestedSequenceLevel());
        Assert.assertEquals(0, parser.parseLength());
        Assert.assertTrue(parser.isAtEndOfSequence());
        Assert.assertTrue(parser.eof());
    }


    private static void assertLength(byte[] source, int expected) {
        Assert.assertEquals("Unexpected length for " + Arrays.toString(source), expected,
                new Asn1Parser(source).parseLength());
    }


    private static void assertLengthRejected(byte[] source, String key, Object... args) {
        try {
            new Asn1Parser(source).parseLength();
            Assert.fail("Expected an IllegalArgumentException for " + Arrays.toString(source));
        } catch (IllegalArgumentException e) {
            Assert.assertEquals("Unexpected message for " + Arrays.toString(source), sm.getString(key, args),
                    e.getMessage());
        }
    }
}
