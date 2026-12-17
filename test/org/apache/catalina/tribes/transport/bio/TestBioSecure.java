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
package org.apache.catalina.tribes.transport.bio;

import java.io.IOException;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.tribes.Channel;
import org.apache.catalina.tribes.ChannelException;
import org.apache.catalina.tribes.Member;
import org.apache.catalina.tribes.group.GroupChannel;
import org.apache.catalina.tribes.io.ChannelData;
import org.apache.catalina.tribes.io.XByteBuffer;
import org.apache.catalina.tribes.membership.MemberImpl;
import org.apache.catalina.tribes.transport.ReplicationTransmitter;

/*
 * The blocking IO transport does not support TLS. It must fail rather than use clear text when the channel is secure.
 */
@SuppressWarnings("deprecation")
public class TestBioSecure {

    @Test
    public void testReceiverSecureChannel() throws Exception {
        GroupChannel channel = new GroupChannel();
        channel.setSecure(true);

        BioReceiver receiver = new BioReceiver();
        receiver.setHost("localhost");
        receiver.setPort(0);
        receiver.setSecurePort(0);
        receiver.setChannel(channel);

        try {
            Assert.assertThrows(IOException.class, receiver::start);
            Assert.assertEquals("The clear text TCP port was bound", -1, receiver.getBoundPort());
        } finally {
            receiver.stop();
        }
    }


    @Test
    public void testReceiverNonSecureChannel() throws Exception {
        BioReceiver receiver = new BioReceiver();
        receiver.setHost("localhost");
        receiver.setPort(0);
        receiver.setChannel(new GroupChannel());

        try {
            receiver.start();
            Assert.assertTrue("The clear text TCP port was not bound", receiver.getBoundPort() > 0);
        } finally {
            receiver.stop();
        }
    }


    @Test
    public void testSenderSecureMessage() throws Exception {
        MultipointBioSender sender = new MultipointBioSender();
        ChannelData msg = createMessage();
        msg.setOptions(Channel.SEND_OPTIONS_SECURE);

        Assert.assertThrows(ChannelException.class, () -> sender.sendMessage(new Member[0], msg));
    }


    @Test
    public void testSenderSecureChannel() throws Exception {
        GroupChannel channel = new GroupChannel();
        channel.setSecure(true);

        ReplicationTransmitter transmitter = new ReplicationTransmitter();
        transmitter.setTransport(new PooledMultiSender());
        transmitter.setChannel(channel);

        // Nothing listens on the destination. The send must fail before any attempt is made to connect.
        Member destination = new MemberImpl("localhost", 1, 100);
        ChannelData msg = createMessage();

        transmitter.start();
        try {
            ChannelException ce = Assert.assertThrows(ChannelException.class,
                    () -> transmitter.sendMessage(msg, new Member[] { destination }));
            Assert.assertEquals("A connection was attempted", 0, ce.getFaultyMembers().length);
        } finally {
            transmitter.stop();
        }
    }


    private static ChannelData createMessage() {
        ChannelData msg = new ChannelData(true);
        msg.setMessage(new XByteBuffer(new byte[] { 1 }, false));
        return msg;
    }
}
