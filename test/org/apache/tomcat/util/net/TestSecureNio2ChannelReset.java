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
package org.apache.tomcat.util.net;

import java.nio.ByteBuffer;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.util.buf.ByteBufferUtils;

/*
 * A channel is reset when the connection is closed so it can be used again for another connection.
 */
public class TestSecureNio2ChannelReset {

    @Test
    public void testExpandedHeapBuffer() throws Exception {
        doTestExpandedBuffer(false);
    }


    @Test
    public void testExpandedDirectBuffer() throws Exception {
        doTestExpandedBuffer(true);
    }


    private void doTestExpandedBuffer(boolean direct) throws Exception {
        SecureNio2Channel channel = newChannel(direct);
        int originalSize = channel.netInBuffer.capacity();

        // As for a large client hello
        channel.netInBuffer = ByteBufferUtils.expand(channel.netInBuffer, 65536);
        channel.netInBuffer.put(new byte[originalSize * 2]);

        channel.reset(null, null);

        Assert.assertEquals(originalSize, channel.netInBuffer.capacity());
        Assert.assertEquals(originalSize, channel.netInBuffer.remaining());
        Assert.assertEquals(Boolean.valueOf(direct), Boolean.valueOf(channel.netInBuffer.isDirect()));
    }


    /*
     * Both buffers are expanded if the packet size for the TLS implementation is larger than the default size. There is
     * no benefit in replacing the buffer for every connection in that case.
     */
    @Test
    public void testLargerPacketSize() throws Exception {
        SecureNio2Channel channel = newChannel(false);
        int packetSize = channel.netInBuffer.capacity() + 1024;
        channel.netInBuffer = ByteBufferUtils.expand(channel.netInBuffer, packetSize);
        channel.netOutBuffer = ByteBufferUtils.expand(channel.netOutBuffer, packetSize);
        ByteBuffer netInBuffer = channel.netInBuffer;

        channel.reset(null, null);

        Assert.assertSame(netInBuffer, channel.netInBuffer);
    }


    private static SecureNio2Channel newChannel(boolean direct) {
        Nio2Endpoint endpoint = new Nio2Endpoint();
        endpoint.getSocketProperties().setDirectSslBuffer(direct);
        return new SecureNio2Channel(new SocketBufferHandler(8192, 8192, false), endpoint);
    }
}
