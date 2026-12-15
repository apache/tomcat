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
        Assert.assertEquals(mb.toStringType(), Long.toString(l));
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
}
