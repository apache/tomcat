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
package org.apache.catalina.tribes.membership.cloud;

import java.lang.reflect.Field;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import org.apache.catalina.tribes.Member;
import org.apache.catalina.tribes.MembershipListener;
import org.apache.catalina.tribes.membership.MemberImpl;
import org.apache.catalina.tribes.membership.Membership;

/*
 * A member that sends a message before DNS lists it is added by accept(). When the next DNS lookup returns the same
 * member, fetchMembers() must give it the same unique id, or the membership holds it twice and later reports the
 * first copy as gone.
 */
public class TestDNSMembershipProvider extends DNSMembershipProvider {

    private static final int PORT = 4000;

    @Before
    public void setUp() throws Exception {
        port = PORT;
        membership = new Membership(new MemberImpl("10.244.1.5", PORT, 0));
        executor = Executors.newSingleThreadScheduledExecutor();
        membershipListener = new MembershipListener() {
            @Override
            public void memberAdded(Member member) {
            }

            @Override
            public void memberDisappeared(Member member) {
            }
        };
    }

    @After
    public void tearDown() {
        executor.shutdownNow();
    }

    @Test
    public void testAcceptIPv4() throws Exception {
        doTestAcceptThenDnsLookup("10.244.1.6");
    }

    @Test
    public void testAcceptIPv6() throws Exception {
        doTestAcceptThenDnsLookup("fd00:10:244:1::6");
    }

    private void doTestAcceptThenDnsLookup(String address) throws Exception {
        // The id fetchMembers() gives a member it finds in DNS
        String ip = InetAddress.getByName(address).getHostAddress();
        byte[] dnsId = digest(ip.getBytes(StandardCharsets.US_ASCII));

        // A message arrives from a member that DNS does not list yet
        Assert.assertFalse(accept(null, new MemberImpl(address, PORT, 0)));
        Member[] members = membership.getMembers();
        Assert.assertEquals(1, members.length);
        Assert.assertArrayEquals(dnsId, members[0].getUniqueId());

        // The next DNS lookup returns the same member
        MemberImpl fromDns = new MemberImpl(ip, PORT, -1);
        fromDns.setUniqueId(dnsId);
        updateMember(fromDns, true);
        Assert.assertEquals(1, membership.getMembers().length);
    }

    /*
     * The lifecycle through heartbeat(): a member first seen through a message stays a single member when DNS
     * returns it, is not reported as gone while DNS still lists it, and is reported as gone once when it leaves DNS.
     * The DNS service name is an address literal, so the lookup in fetchMembers() does not need a DNS server.
     */
    @Test
    public void testIPv6MemberLifecycle() throws Exception {
        AtomicInteger added = new AtomicInteger();
        AtomicInteger disappeared = new AtomicInteger();
        membershipListener = new MembershipListener() {
            @Override
            public void memberAdded(Member member) {
                added.incrementAndGet();
            }

            @Override
            public void memberDisappeared(Member member) {
                disappeared.incrementAndGet();
            }
        };
        CloudMembershipService cloudService = new CloudMembershipService();
        cloudService.setLocalMemberProperties("fd00:10:244:1::5", PORT, -1, -1);
        service = cloudService;
        localIp = InetAddress.getByName("fd00:10:244:1::5").getHostAddress();
        expirationTime = 200;

        // A message arrives from the remote member before DNS lists it
        setDnsServiceName("fd00:10:244:1::6");
        accept(null, new MemberImpl("fd00:10:244:1::6", PORT, 0));
        drainEvents();
        Assert.assertEquals(1, added.get());

        // DNS now lists it; the entry is older than expirationTime, so only a refresh keeps it
        Thread.sleep(2 * expirationTime);
        heartbeat();
        drainEvents();
        Assert.assertEquals(1, membership.getMembers().length);
        Assert.assertEquals(1, added.get());
        Assert.assertEquals(0, disappeared.get());

        // The member leaves DNS (only the local address is returned)
        setDnsServiceName("fd00:10:244:1::5");
        Thread.sleep(2 * expirationTime);
        heartbeat();
        drainEvents();
        Assert.assertEquals(0, membership.getMembers().length);
        Assert.assertEquals(1, disappeared.get());

        heartbeat();
        drainEvents();
        Assert.assertEquals(1, disappeared.get());
    }

    private void setDnsServiceName(String name) throws Exception {
        Field field = DNSMembershipProvider.class.getDeclaredField("dnsServiceName");
        field.setAccessible(true);
        field.set(this, name);
    }

    private void drainEvents() throws Exception {
        executor.submit(() -> {
        }).get();
    }
}
