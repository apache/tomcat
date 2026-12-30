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
package org.apache.catalina.tribes.transport.nio;

import java.lang.reflect.Field;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.channels.DatagramChannel;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.util.Map;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.tribes.Channel;
import org.apache.catalina.tribes.io.ChannelData;
import org.apache.catalina.tribes.membership.MemberImpl;

public class TestNioSender {

    /*
     * A timeout too large for the int SO_TIMEOUT must be capped rather than overflow to a negative value that the
     * socket rejects.
     */
    @Test
    public void testConnectWithTimeoutAboveIntegerMax() throws Exception {
        try (DatagramSocket target = new DatagramSocket(0, InetAddress.getLoopbackAddress());
                Selector selector = Selector.open()) {
            MemberImpl member = new MemberImpl("127.0.0.1", 4000, 0);
            member.setUdpPort(target.getLocalPort());

            NioSender sender = new NioSender();
            sender.setDestination(member);
            sender.setUdpBased(true);
            sender.setSelector(selector);
            sender.setTimeout(Long.MAX_VALUE);
            try {
                sender.connect();
                Assert.assertTrue(sender.isConnected());
            } finally {
                sender.disconnect();
            }
        }
    }


    /*
     * ParallelNioSender reuses one NioSender per member and may switch it between UDP and TCP from one message to the
     * next. A connection kept open for one transport must not be used for the other.
     */
    @Test
    public void testSwitchBetweenUdpAndTcp() throws Exception {
        try (ServerSocketChannel tcp = ServerSocketChannel.open();
                DatagramSocket udp = new DatagramSocket(0, InetAddress.getLoopbackAddress());
                Selector selector = Selector.open()) {
            tcp.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
            MemberImpl member = new MemberImpl("127.0.0.1", tcp.socket().getLocalPort(), 0);
            member.setUdpPort(udp.getLocalPort());

            NioSender sender = new NioSender();
            try {
                for (boolean udpBased : new boolean[] { true, false, true }) {
                    // Same sequence as ParallelNioSender.setupForSend()
                    sender.reset();
                    sender.setDestination(member);
                    sender.setSelector(selector);
                    sender.setUdpBased(udpBased);
                    sender.connect();
                    sender.setMessage(new byte[16]);
                    Assert.assertEquals(Boolean.valueOf(udpBased), Boolean.valueOf(sender.dataChannel != null));
                    Assert.assertEquals(Boolean.valueOf(!udpBased), Boolean.valueOf(sender.socketChannel != null));
                }
            } finally {
                sender.disconnect();
            }
        }
    }


    /*
     * ParallelNioSender keeps its UDP channel between messages, so successive messages to the same member are sent
     * with the same channel and from the same socket.
     */
    @Test
    public void testParallelSenderReusesUdpChannel() throws Exception {
        try (DatagramSocket target = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            target.setSoTimeout(5000);
            MemberImpl member = new MemberImpl("127.0.0.1", 4000, 0);
            member.setUdpPort(target.getLocalPort());

            ParallelNioSender sender = new ParallelNioSender();
            try {
                DatagramChannel firstChannel = null;
                int firstPort = -1;
                for (int i = 1; i <= 3; i++) {
                    ChannelData msg = new ChannelData(true);
                    msg.setAddress(member);
                    msg.setOptions(Channel.SEND_OPTIONS_UDP);
                    sender.sendMessage(new MemberImpl[] { member }, msg);

                    DatagramPacket packet = new DatagramPacket(new byte[1024], 1024);
                    target.receive(packet);

                    Assert.assertFalse("Message " + i + ": keepalive() closed the UDP channel", sender.keepalive());
                    DatagramChannel channel = getNioSender(sender, member).dataChannel;
                    Assert.assertNotNull(channel);
                    Assert.assertTrue(channel.isOpen());
                    if (i == 1) {
                        firstChannel = channel;
                        firstPort = packet.getPort();
                    } else {
                        Assert.assertSame("Message " + i + " used a new channel", firstChannel, channel);
                        Assert.assertEquals("Message " + i + " used a new socket", firstPort, packet.getPort());
                    }
                }
            } finally {
                sender.disconnect();
            }
        }
    }


    private static NioSender getNioSender(ParallelNioSender sender, MemberImpl member) throws Exception {
        Field stateField = ParallelNioSender.class.getDeclaredField("state");
        stateField.setAccessible(true);
        Object state = stateField.get(sender);
        Field nioSendersField = state.getClass().getDeclaredField("nioSenders");
        nioSendersField.setAccessible(true);
        return (NioSender) ((Map<?,?>) nioSendersField.get(state)).get(member);
    }


    /*
     * ParallelNioSender keeps a UDP channel open between messages. Closing a DatagramChannel that is registered with a
     * selector does not release its socket until the key is removed from the selector, so disconnecting must do that.
     */
    @Test
    public void testParallelSenderReleasesUdpSocketOnDisconnect() throws Exception {
        try (DatagramSocket target = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            target.setSoTimeout(5000);
            MemberImpl member = new MemberImpl("127.0.0.1", 4000, 0);
            member.setUdpPort(target.getLocalPort());

            int localPort;
            ParallelNioSender sender = new ParallelNioSender();
            try {
                ChannelData msg = new ChannelData(true);
                msg.setAddress(member);
                msg.setOptions(Channel.SEND_OPTIONS_UDP);
                sender.sendMessage(new MemberImpl[] { member }, msg);

                DatagramPacket packet = new DatagramPacket(new byte[1024], 1024);
                target.receive(packet);
                localPort = packet.getPort();
            } finally {
                sender.disconnect();
            }

            // The sender's port can only be bound again once its socket has been released
            try (DatagramSocket rebound = new DatagramSocket(localPort, InetAddress.getLoopbackAddress())) {
                Assert.assertEquals(localPort, rebound.getLocalPort());
            }
        }
    }
}
