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

import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Function;

import org.junit.Assert;
import org.junit.Test;

public class TestMessageBytes {

    @Test
    public void testToStringFromNull() {
        MessageBytes mb = MessageBytes.newInstance();
        mb.toString();
    }


    @Test
    public void testToBytesFromNull() {
        MessageBytes mb = MessageBytes.newInstance();
        mb.toBytes();
    }


    @Test
    public void testToCharsFromNull() {
        MessageBytes mb = MessageBytes.newInstance();
        mb.toChars();
    }


    @Test
    public void testToStringAfterRecycle() {
        MessageBytes mb = MessageBytes.newInstance();
        mb.setString("foo");
        mb.recycle();
        mb.toString();
    }


    @Test
    public void testToBytesAfterRecycle() {
        MessageBytes mb = MessageBytes.newInstance();
        mb.setString("foo");
        mb.recycle();
        mb.toBytes();
    }


    @Test
    public void testToCharsAfterRecycle() {
        MessageBytes mb = MessageBytes.newInstance();
        mb.setString("foo");
        mb.recycle();
        mb.toChars();
    }


    @Test
    public void testEqualsNullNull() {
        MessageBytes mb1 = MessageBytes.newInstance();
        MessageBytes mb2 = MessageBytes.newInstance();

        Assert.assertTrue(mb1.equals(mb2));
    }


    @Test
    public void testSetLong() {
        doTestSetLong(0);
        doTestSetLong(-1);
        doTestSetLong(1);
        doTestSetLong(-12345);
        doTestSetLong(12345);
        doTestSetLong(Long.MIN_VALUE);
        doTestSetLong(Long.MAX_VALUE);
    }


    private void doTestSetLong(long l) {
        MessageBytes mb = MessageBytes.newInstance();
        mb.setLong(l);
        // The value is cached as well as written to the bytes
        Assert.assertEquals(l, mb.getLong());
        Assert.assertEquals(MessageBytes.T_BYTES, mb.getType());
        Assert.assertEquals(Long.toString(l), mb.toStringType());
    }


    @Test
    public void testDuplicateBytesClearsCachedValues() throws Exception {
        MessageBytes src = MessageBytes.newInstance();
        src.setBytes(new byte[] { '2' }, 0, 1);
        doTestDuplicateClearsCachedValues(src);
    }


    @Test
    public void testDuplicateCharsClearsCachedValues() throws Exception {
        MessageBytes src = MessageBytes.newInstance();
        src.setChars(new char[] { '2' }, 0, 1);
        doTestDuplicateClearsCachedValues(src);
    }


    private void doTestDuplicateClearsCachedValues(MessageBytes src) throws Exception {
        MessageBytes mb = MessageBytes.newInstance();
        mb.setString("1");
        // Fill the caches
        Assert.assertEquals(1, mb.getLong());
        int oldHashCode = mb.hashCode();

        mb.duplicate(src);

        Assert.assertEquals("2", mb.toString());
        Assert.assertEquals(2, mb.getLong());
        Assert.assertEquals(src.hashCode(), mb.hashCode());
        Assert.assertNotEquals(oldHashCode, mb.hashCode());
    }


    @Test
    public void testSetBytesClearsCachedValues() {
        MessageBytes mb = createWithCachedValues();
        mb.setBytes(new byte[] { '2' }, 0, 1);
        assertNewValues(mb);
    }


    @Test
    public void testSetCharsClearsCachedValues() {
        MessageBytes mb = createWithCachedValues();
        mb.setChars(new char[] { '2' }, 0, 1);
        assertNewValues(mb);
    }


    @Test
    public void testSetStringClearsCachedValues() {
        MessageBytes mb = createWithCachedValues();
        mb.setString("2");
        assertNewValues(mb);
    }


    @Test
    public void testSetLongClearsCachedValues() {
        MessageBytes mb = createWithCachedValues();
        mb.setLong(2);
        assertNewValues(mb);
    }


    @Test
    public void testRecycleClearsCachedValues() {
        MessageBytes mb = createWithCachedValues();
        mb.recycle();
        Assert.assertEquals(0, mb.hashCode());
        // There is no value to convert so the conversion fails rather than returning the previous value
        Assert.assertThrows(NumberFormatException.class, mb::getLong);
    }


    /*
     * Creates a MessageBytes with the value "1" that has cached both its hash code and its long value.
     */
    private static MessageBytes createWithCachedValues() {
        MessageBytes mb = string("1");
        Assert.assertEquals(1, mb.getLong());
        Assert.assertEquals('1', mb.hashCode());
        return mb;
    }


    /*
     * Checks that the MessageBytes has the value "2" and that neither the hash code nor the long value is the one
     * cached for a previous value.
     */
    private static void assertNewValues(MessageBytes mb) {
        Assert.assertEquals("2", mb.toString());
        Assert.assertEquals(2, mb.getLong());
        Assert.assertEquals('2', mb.hashCode());
    }


    @Test
    public void testClone() throws Exception {
        MessageBytes mb = bytes("abc");
        MessageBytes clone = (MessageBytes) mb.clone();
        Assert.assertNotSame(mb, clone);
        Assert.assertTrue(clone.equals(mb));
        // A shallow clone
        Assert.assertSame(mb.getByteChunk(), clone.getByteChunk());
    }


    @Test
    public void testType() {
        Assert.assertEquals(MessageBytes.T_NULL, MessageBytes.newInstance().getType());
        Assert.assertEquals(MessageBytes.T_STR, string("abc").getType());
        Assert.assertEquals(MessageBytes.T_BYTES, bytes("abc").getType());
        Assert.assertEquals(MessageBytes.T_CHARS, chars("abc").getType());

        MessageBytes mb = string("abc");
        Assert.assertFalse(mb.isNull());
        mb.setString(null);
        Assert.assertTrue(mb.isNull());
        Assert.assertEquals(MessageBytes.T_NULL, mb.getType());
    }


    @Test
    public void testToString() {
        Assert.assertNull(MessageBytes.newInstance().toString());
        Assert.assertEquals("abc", string("abc").toString());
        Assert.assertEquals("abc", bytes("abc").toString());
        Assert.assertEquals("abc", chars("abc").toString());
    }


    @Test
    public void testToStringType() {
        MessageBytes mb = MessageBytes.newInstance();
        Assert.assertNull(mb.toStringType());
        Assert.assertEquals(MessageBytes.T_NULL, mb.getType());

        mb = string("abc");
        Assert.assertEquals("abc", mb.toStringType());
        Assert.assertEquals(MessageBytes.T_STR, mb.getType());

        mb = bytes("abc");
        Assert.assertEquals("abc", mb.toStringType());
        Assert.assertEquals(MessageBytes.T_STR, mb.getType());
        Assert.assertEquals("abc", mb.getString());

        mb = chars("abc");
        Assert.assertEquals("abc", mb.toStringType());
        Assert.assertEquals(MessageBytes.T_STR, mb.getType());
        Assert.assertEquals("abc", mb.getString());
    }


    @Test
    public void testCharset() {
        MessageBytes mb = MessageBytes.newInstance();
        mb.setCharset(StandardCharsets.UTF_16BE);
        Assert.assertEquals(StandardCharsets.UTF_16BE, mb.getCharset());
        Assert.assertEquals(StandardCharsets.UTF_16BE, mb.getByteChunk().getCharset());
    }


    @Test
    public void testToBytes() {
        // Already bytes so the original buffer is kept
        MessageBytes mb = bytes("abc");
        byte[] buffer = mb.getByteChunk().getBuffer();
        mb.toBytes();
        Assert.assertSame(buffer, mb.getByteChunk().getBuffer());

        mb = string("\u00e9");
        mb.setCharset(StandardCharsets.UTF_8);
        mb.toBytes();
        Assert.assertEquals(MessageBytes.T_STR, mb.getType());
        Assert.assertEquals(2, mb.getByteChunk().getLength());
        Assert.assertEquals((byte) 0xC3, mb.getByteChunk().getBuffer()[mb.getByteChunk().getStart()]);

        mb = chars("\u00e9");
        mb.setCharset(StandardCharsets.ISO_8859_1);
        mb.toBytes();
        Assert.assertEquals(MessageBytes.T_CHARS, mb.getType());
        Assert.assertEquals(1, mb.getByteChunk().getLength());
        Assert.assertEquals((byte) 0xE9, mb.getByteChunk().getBuffer()[mb.getByteChunk().getStart()]);
    }


    @Test
    public void testToBytesUnmappable() {
        MessageBytes mb = string("\u0100");
        mb.setCharset(StandardCharsets.ISO_8859_1);
        try {
            mb.toBytes();
            Assert.fail("Expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getCause() instanceof CharacterCodingException);
        }
    }


    @Test
    public void testToChars() {
        // Already chars so the original buffer is kept
        MessageBytes mb = chars("abc");
        char[] buffer = mb.getCharChunk().getBuffer();
        mb.toChars();
        Assert.assertSame(buffer, mb.getCharChunk().getBuffer());

        mb = string("abc");
        mb.toChars();
        Assert.assertEquals(MessageBytes.T_STR, mb.getType());
        Assert.assertEquals("abc", mb.getCharChunk().toString());

        mb = bytes("abc");
        mb.toChars();
        Assert.assertEquals(MessageBytes.T_BYTES, mb.getType());
        Assert.assertEquals("abc", mb.getCharChunk().toString());
    }


    @Test
    public void testGetLength() {
        Assert.assertEquals(0, MessageBytes.newInstance().getLength());
        Assert.assertEquals(3, string("abc").getLength());
        Assert.assertEquals(3, chars("abc").getLength());
        // The length in bytes, not in characters
        byte[] utf8 = "\u00e9".getBytes(StandardCharsets.UTF_8);
        MessageBytes mb = MessageBytes.newInstance();
        mb.setBytes(utf8, 0, utf8.length);
        Assert.assertEquals(2, mb.getLength());
    }


    @Test
    public void testEqualsString() {
        Assert.assertFalse(MessageBytes.newInstance().equals("abc"));
        Assert.assertFalse(MessageBytes.newInstance().equals((String) null));
        for (Function<String,MessageBytes> factory : FACTORIES) {
            MessageBytes mb = factory.apply("abc");
            Assert.assertTrue(mb.equals("abc"));
            Assert.assertFalse(mb.equals("ABC"));
            Assert.assertFalse(mb.equals("abcd"));
        }
    }


    @Test
    public void testEqualsIgnoreCase() {
        Assert.assertFalse(MessageBytes.newInstance().equalsIgnoreCase("abc"));
        for (Function<String,MessageBytes> factory : FACTORIES) {
            MessageBytes mb = factory.apply("abc");
            Assert.assertTrue(mb.equalsIgnoreCase("abc"));
            Assert.assertTrue(mb.equalsIgnoreCase("ABC"));
            Assert.assertFalse(mb.equalsIgnoreCase("abd"));
        }
    }


    @Test
    public void testEqualsObject() {
        MessageBytes mb = string("abc");
        Assert.assertTrue(mb.equals((Object) bytes("abc")));
        Assert.assertFalse(mb.equals((Object) bytes("abd")));
        // Only another MessageBytes can be equal, not a String
        Assert.assertFalse(mb.equals((Object) "abc"));
    }


    @Test
    public void testEqualsMessageBytes() {
        // Every combination of the four types
        for (Function<String,MessageBytes> first : FACTORIES_AND_NULL) {
            for (Function<String,MessageBytes> second : FACTORIES_AND_NULL) {
                MessageBytes mb1 = first.apply("abc");
                MessageBytes mb2 = second.apply("abc");
                String message = mb1.getType() + " / " + mb2.getType();
                boolean bothNull = mb1.isNull() && mb2.isNull();
                boolean oneNull = mb1.isNull() != mb2.isNull();
                Assert.assertEquals(message, Boolean.valueOf(!oneNull), Boolean.valueOf(mb1.equals(mb2)));
                if (!bothNull && !oneNull) {
                    Assert.assertFalse(message, mb1.equals(second.apply("abd")));
                }
            }
        }
    }


    @Test
    public void testStartsWithIgnoreCase() {
        Assert.assertFalse(MessageBytes.newInstance().startsWithIgnoreCase("a", 0));
        for (Function<String,MessageBytes> factory : FACTORIES) {
            MessageBytes mb = factory.apply("Hello World");
            Assert.assertTrue(mb.startsWithIgnoreCase("WORLD", 6));
            Assert.assertTrue(mb.startsWithIgnoreCase("hello", 0));
            Assert.assertFalse(mb.startsWithIgnoreCase("WORLDS", 6));
            Assert.assertFalse(mb.startsWithIgnoreCase("WORD", 6));
        }

        // Characters above 0xFF in the String use the full case mapping
        MessageBytes mb = string("x\u0100y");
        Assert.assertTrue(mb.startsWithIgnoreCase("\u0101Y", 1));
        Assert.assertFalse(mb.startsWithIgnoreCase("\u0102", 1));
        Assert.assertFalse(mb.startsWithIgnoreCase("x", 1));
        Assert.assertFalse(mb.startsWithIgnoreCase("\u0100", 0));
    }


    @Test
    public void testHashCode() {
        Assert.assertEquals(0, MessageBytes.newInstance().hashCode());
        MessageBytes mb = string("abc");
        int hashCode = mb.hashCode();
        // The second call uses the cached value
        Assert.assertEquals(hashCode, mb.hashCode());
        // The same hash function whatever the type
        Assert.assertEquals(hashCode, bytes("abc").hashCode());
        Assert.assertEquals(hashCode, chars("abc").hashCode());
        Assert.assertNotEquals(hashCode, string("abd").hashCode());
    }


    @Test
    public void testIndexOf() {
        MessageBytes mb = bytes("abcABC");
        Assert.assertEquals(1, mb.indexOf("bc"));
        Assert.assertEquals(-1, mb.indexOf("bc", 2));
        Assert.assertEquals(-1, mb.indexOf("x"));
        Assert.assertEquals(1, mb.indexOfIgnoreCase("BC", 0));
        Assert.assertEquals(4, mb.indexOfIgnoreCase("bc", 2));
    }


    @Test
    public void testDuplicate() throws Exception {
        for (Function<String,MessageBytes> factory : FACTORIES) {
            MessageBytes src = factory.apply("abc");
            // Not the default so that the test fails if the charset is not copied
            src.setCharset(StandardCharsets.UTF_8);
            MessageBytes mb = string("old");
            Assert.assertNotEquals(StandardCharsets.UTF_8, mb.getCharset());
            mb.duplicate(src);
            Assert.assertEquals(src.getType(), mb.getType());
            Assert.assertEquals("abc", mb.toString());
            Assert.assertEquals(StandardCharsets.UTF_8, mb.getCharset());
        }

        MessageBytes mb = string("old");
        mb.duplicate(MessageBytes.newInstance());
        Assert.assertTrue(mb.isNull());
        Assert.assertNull(mb.toString());
    }


    @Test
    public void testGetLong() {
        MessageBytes mb = string("123");
        Assert.assertEquals(123, mb.getLong());
        // The second call uses the cached value
        Assert.assertEquals(123, mb.getLong());
        Assert.assertEquals(-45, chars("-45").getLong());
        Assert.assertEquals(678, bytes("678").getLong());
    }


    private static final List<Function<String,MessageBytes>> FACTORIES =
            List.of(TestMessageBytes::string, TestMessageBytes::bytes, TestMessageBytes::chars);

    private static final List<Function<String,MessageBytes>> FACTORIES_AND_NULL = List.of(TestMessageBytes::string,
            TestMessageBytes::bytes, TestMessageBytes::chars, value -> MessageBytes.newInstance());


    private static MessageBytes string(String value) {
        MessageBytes mb = MessageBytes.newInstance();
        mb.setString(value);
        return mb;
    }


    private static MessageBytes bytes(String value) {
        // Use an offset to check that it is respected
        byte[] b = ("x" + value).getBytes(StandardCharsets.ISO_8859_1);
        MessageBytes mb = MessageBytes.newInstance();
        mb.setBytes(b, 1, b.length - 1);
        return mb;
    }


    private static MessageBytes chars(String value) {
        // Use an offset to check that it is respected
        char[] c = ("x" + value).toCharArray();
        MessageBytes mb = MessageBytes.newInstance();
        mb.setChars(c, 1, c.length - 1);
        return mb;
    }
}
