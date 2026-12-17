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
package org.apache.tomcat.websocket;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import org.junit.Assert;
import org.junit.Test;

public class TestWsSession {

    @Test
    public void testAppendCloseReasonWithTruncation01() {
        doTestAppendCloseReasonWithTruncation(100);
    }


    @Test
    public void testAppendCloseReasonWithTruncation02() {
        doTestAppendCloseReasonWithTruncation(119);
    }


    @Test
    public void testAppendCloseReasonWithTruncation03() {
        doTestAppendCloseReasonWithTruncation(120);
    }


    @Test
    public void testAppendCloseReasonWithTruncation04() {
        doTestAppendCloseReasonWithTruncation(121);
    }


    @Test
    public void testAppendCloseReasonWithTruncation05() {
        doTestAppendCloseReasonWithTruncation(122);
    }


    @Test
    public void testAppendCloseReasonWithTruncation06() {
        doTestAppendCloseReasonWithTruncation(123);
    }


    @Test
    public void testAppendCloseReasonWithTruncation07() {
        doTestAppendCloseReasonWithTruncation(124);
    }


    @Test
    public void testAppendCloseReasonWithTruncation08() {
        doTestAppendCloseReasonWithTruncation(125);
    }


    @Test
    public void testAppendCloseReasonWithTruncation09() {
        doTestAppendCloseReasonWithTruncation(150);
    }


    @Test
    public void testAppendCloseReasonWithTruncationSurrogatePairs() {
        StringBuilder reason = new StringBuilder();
        // 4 bytes each in UTF-8, 124 bytes in total
        for (int i = 0; i < 31; i++) {
            reason.appendCodePoint(0x1F600);
        }

        ByteBuffer buf = ByteBuffer.allocate(256);
        WsSession.appendCloseReasonWithTruncation(buf, reason.toString());

        // 30 emoji (120 bytes) and the 3 byte ellipsis
        Assert.assertEquals(123, buf.position());
        String result = new String(buf.array(), 0, buf.position(), StandardCharsets.UTF_8);
        Assert.assertEquals(-1, result.indexOf('\uFFFD'));
        Assert.assertEquals(-1, result.indexOf('?'));
        Assert.assertEquals(30, result.codePointCount(0, result.length() - 1));
    }


    @Test
    public void testAppendCloseReasonWithTruncationSurrogatePairFirst() {
        StringBuilder reason = new StringBuilder();
        reason.appendCodePoint(0x1F600);
        for (int i = 0; i < 130; i++) {
            reason.append('a');
        }

        ByteBuffer buf = ByteBuffer.allocate(256);
        WsSession.appendCloseReasonWithTruncation(buf, reason.toString());

        Assert.assertEquals(123, buf.position());
        // Emoji U+1F600 in UTF-8
        Assert.assertEquals(0xF0, buf.get(0) & 0xFF);
        Assert.assertEquals(0x9F, buf.get(1) & 0xFF);
        Assert.assertEquals(0x98, buf.get(2) & 0xFF);
        Assert.assertEquals(0x80, buf.get(3) & 0xFF);
        Assert.assertEquals('a', buf.get(4));
    }


    private void doTestAppendCloseReasonWithTruncation(int reasonLength) {
        StringBuilder reason = new StringBuilder(reasonLength);
        for (int i = 0; i < reasonLength; i++) {
            reason.append('a');
        }

        ByteBuffer buf = ByteBuffer.allocate(256);

        WsSession.appendCloseReasonWithTruncation(buf, reason.toString());

        // Check the position and contents
        if (reasonLength <= 123) {
            Assert.assertEquals(reasonLength, buf.position());
            for (int i = 0; i < reasonLength; i++) {
                Assert.assertEquals('a', buf.get(i));
            }
        } else {
            // Must have been truncated
            Assert.assertEquals(123, buf.position());
            for (int i = 0; i < 120; i++) {
                Assert.assertEquals('a', buf.get(i));
            }
            Assert.assertEquals(0xE2, buf.get(120) & 0xFF);
            Assert.assertEquals(0x80, buf.get(121) & 0xFF);
            Assert.assertEquals(0xA6, buf.get(122) & 0xFF);
        }
    }
}
