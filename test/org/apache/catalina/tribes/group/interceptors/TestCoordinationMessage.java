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
package org.apache.catalina.tribes.group.interceptors;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import org.apache.catalina.tribes.Member;
import org.apache.catalina.tribes.UniqueId;
import org.apache.catalina.tribes.group.interceptors.NonBlockingCoordinator.CoordinationMessage;
import org.apache.catalina.tribes.io.XByteBuffer;
import org.apache.catalina.tribes.membership.MemberImpl;
import org.apache.catalina.tribes.util.UUIDGenerator;

public class TestCoordinationMessage {

    private Member leader;
    private Member source;
    private byte[] data;

    @Before
    public void setUp() throws Exception {
        leader = createMember(4000);
        source = createMember(4001);
        data = new CoordinationMessage(leader, source, new Member[] { leader, source },
                new UniqueId(UUIDGenerator.randomUUID(false)), NonBlockingCoordinator.COORD_REQUEST).getBuffer()
                .getBytes();
    }

    @Test
    public void testParse() {
        CoordinationMessage message = new CoordinationMessage(new XByteBuffer(data, false));
        Assert.assertEquals(leader, message.getLeader());
        Assert.assertEquals(source, message.getSource());
        Assert.assertArrayEquals(new Member[] { leader, source }, message.getMembers());
        Assert.assertArrayEquals(NonBlockingCoordinator.COORD_REQUEST, message.getType());
    }

    @Test
    public void testInvalidLengths() {
        int leaderLengthOffset = NonBlockingCoordinator.COORD_HEADER.length;
        int sourceLengthOffset = leaderLengthOffset + 4 + leader.getData(false, false).length;
        int viewLengthOffset = sourceLengthOffset + 4 + source.getData(false, false).length;
        int memberLengthOffset = viewLengthOffset + 4;

        for (int offset : new int[] { leaderLengthOffset, sourceLengthOffset, viewLengthOffset, memberLengthOffset }) {
            // Largest length that fits in the message
            int available = data.length - offset - 4;
            for (int length : new int[] { Integer.MIN_VALUE, -1, available + 1, Integer.MAX_VALUE }) {
                byte[] invalid = data.clone();
                XByteBuffer.toBytes(length, invalid, offset);
                Assert.assertThrows("Length " + length + " at offset " + offset, ArrayIndexOutOfBoundsException.class,
                        () -> new CoordinationMessage(new XByteBuffer(invalid, false)));
            }
        }
    }

    @Test
    public void testTruncatedMessage() {
        XByteBuffer buffer = new XByteBuffer(data, false);
        // The rest of the message is still in the buffer but is not part of the data
        buffer.setLength(data.length - 1);
        Assert.assertThrows(ArrayIndexOutOfBoundsException.class, () -> new CoordinationMessage(buffer));
    }

    private static Member createMember(int port) throws Exception {
        MemberImpl member = new MemberImpl("localhost", port, 100);
        member.setUniqueId(UUIDGenerator.randomUUID(false));
        return member;
    }
}
