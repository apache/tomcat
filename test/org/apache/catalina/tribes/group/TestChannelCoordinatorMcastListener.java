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
package org.apache.catalina.tribes.group;

import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.tribes.Channel;
import org.apache.catalina.tribes.ChannelMessage;
import org.apache.catalina.tribes.TesterUtil;
import org.apache.catalina.tribes.io.ChannelData;
import org.apache.catalina.tribes.membership.McastService;
import org.apache.catalina.tribes.membership.MemberImpl;

public class TestChannelCoordinatorMcastListener {

    /*
     * Data broadcasts received over multicast are unauthenticated clear text datagrams. A secure channel can't send
     * them so it must not accept them.
     */
    @Test
    public void testSecureChannelIgnoresMulticastDataBroadcast() throws Exception {
        Assert.assertEquals(0, deliveredBroadcasts(true));
    }


    /*
     * Check the test itself. Without TLS the broadcast must be delivered, else the secure case proves nothing.
     */
    @Test
    public void testInsecureChannelAcceptsMulticastDataBroadcast() throws Exception {
        Assert.assertEquals(1, deliveredBroadcasts(false));
    }


    private int deliveredBroadcasts(boolean secure) throws Exception {
        AtomicInteger delivered = new AtomicInteger();

        GroupChannel channel = new GroupChannel();
        channel.setName("TestChannelCoordinatorMcastListener-" + System.nanoTime());
        channel.setSecure(secure);

        ChannelCoordinator coordinator = new ChannelCoordinator();
        coordinator.setChannel(channel);
        coordinator.setPrevious(new ChannelInterceptorBase() {
            @Override
            public void messageReceived(ChannelMessage msg) {
                delivered.incrementAndGet();
            }
        });

        McastService service = new McastService();
        coordinator.setMembershipService(service);

        Properties props = new Properties();
        props.setProperty("mcastAddress", "228.0.0.4");
        props.setProperty("mcastPort", String.valueOf(TesterUtil.getFreeUdpPort()));
        props.setProperty("tcpListenHost", "127.0.0.1");
        props.setProperty("tcpListenPort", "0");
        props.setProperty("tcpSecurePort", "0");
        props.setProperty("udpListenPort", "0");
        props.setProperty("mcastFrequency", "100");
        props.setProperty("memberDropTime", "3000");
        service.setProperties(props);
        coordinator.start(Channel.MBR_RX_SEQ);

        try {
            // Deliver a data broadcast as McastServiceImpl does when it receives one from the network
            ChannelData data = new ChannelData(true);
            data.setAddress(new MemberImpl("127.0.0.1", 4001, 100));
            service.messageReceived(data);
        } finally {
            coordinator.stop(Channel.MBR_RX_SEQ);
        }
        return delivered.get();
    }
}
