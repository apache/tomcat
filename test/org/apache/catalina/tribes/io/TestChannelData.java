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
package org.apache.catalina.tribes.io;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.tribes.membership.MemberImpl;
import org.apache.catalina.tribes.util.UUIDGenerator;

public class TestChannelData {

    private static final byte[] PAYLOAD = new byte[] { 1, 2, 3, 4 };

    // options (4 bytes) and timestamp (8 bytes) precede the unique ID length
    private static final int UNIQUE_ID_LENGTH_OFFSET = 12;

    @Test
    public void testClone() {
        ChannelData original = new ChannelData();
        byte[] payload = new byte[] { 1, 2, 3, 4 };
        XByteBuffer message = new XByteBuffer(1024, false);
        message.append(payload, 0, payload.length);
        original.setMessage(message);

        ChannelData clone = original.clone();

        Assert.assertFalse(original == clone);
        Assert.assertTrue(original.getClass() == clone.getClass());
        Assert.assertTrue(original.equals(clone));
        Assert.assertNotSame(message, clone.getMessage());
        Assert.assertArrayEquals(payload, clone.getMessage().getBytes());
        Assert.assertEquals(payload.length, clone.getMessage().getCapacity());

        message.getBytesDirect()[0] = 99;
        Assert.assertEquals(1, clone.getMessage().getBytesDirect()[0]);
    }

    @Test
    public void testGetDataFromPackage() throws Exception {
        ChannelData original = createChannelData();
        byte[] data = original.getDataPackage();

        for (ChannelData copy : new ChannelData[] { ChannelData.getDataFromPackage(data),
                ChannelData.getDataFromPackage(new XByteBuffer(data, false)) }) {
            Assert.assertArrayEquals(original.getUniqueId(), copy.getUniqueId());
            Assert.assertEquals(original.getAddress(), copy.getAddress());
            Assert.assertArrayEquals(PAYLOAD, copy.getMessage().getBytes());
        }
    }

    @Test
    public void testInvalidUniqueIdLength() throws Exception {
        doTestInvalidLength(createChannelData().getDataPackage(), UNIQUE_ID_LENGTH_OFFSET);
    }

    @Test
    public void testInvalidAddressLength() throws Exception {
        ChannelData channelData = createChannelData();
        doTestInvalidLength(channelData.getDataPackage(),
                UNIQUE_ID_LENGTH_OFFSET + 4 + channelData.getUniqueId().length);
    }

    @Test
    public void testInvalidMessageLength() throws Exception {
        byte[] data = createChannelData().getDataPackage();
        doTestInvalidLength(data, data.length - PAYLOAD.length - 4);
    }

    @Test
    public void testTruncatedPackage() throws Exception {
        byte[] data = createChannelData().getDataPackage();
        XByteBuffer buffer = new XByteBuffer(data, false);
        // The rest of the package is still in the buffer but is not part of the data
        buffer.setLength(data.length - 1);
        Assert.assertThrows(ArrayIndexOutOfBoundsException.class, () -> ChannelData.getDataFromPackage(buffer));
    }

    private static ChannelData createChannelData() throws Exception {
        MemberImpl member = new MemberImpl("localhost", 4000, 100);
        member.setUniqueId(UUIDGenerator.randomUUID(false));
        XByteBuffer message = new XByteBuffer(PAYLOAD, false);
        ChannelData result = new ChannelData(true);
        result.setAddress(member);
        result.setMessage(message);
        return result;
    }

    private static void doTestInvalidLength(byte[] data, int offset) {
        // Largest length that fits in the package
        int available = data.length - offset - 4;
        for (int length : new int[] { Integer.MIN_VALUE, -1, available + 1, Integer.MAX_VALUE }) {
            XByteBuffer.toBytes(length, data, offset);
            Assert.assertThrows("Length " + length, ArrayIndexOutOfBoundsException.class,
                    () -> ChannelData.getDataFromPackage(data));
            // This buffer has a larger capacity than the package
            Assert.assertThrows("Length " + length, ArrayIndexOutOfBoundsException.class,
                    () -> ChannelData.getDataFromPackage(new XByteBuffer(data, false)));
        }
    }
}
