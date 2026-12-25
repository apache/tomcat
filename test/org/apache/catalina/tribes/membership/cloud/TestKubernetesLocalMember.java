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

import java.io.StringReader;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.tribes.membership.MemberImpl;

/*
 * The Kubernetes API returns IPv6 pod addresses in their compressed form, while the local IP of the provider comes
 * from InetAddress.getHostAddress(), which does not compress them. The pod of the local node must still be recognised,
 * or the node adds itself to the membership as another member.
 */
public class TestKubernetesLocalMember extends KubernetesMembershipProvider {

    private static String pod(String name, String uid, String podIP) {
        return "{\"metadata\": {\"name\": \"" + name + "\", \"uid\": \"" + uid +
                "\", \"creationTimestamp\": \"2026-12-24T10:00:00Z\"}, \"status\": {\"phase\": \"Running\", " +
                "\"podIP\": \"" + podIP + "\"}}";
    }

    @Test
    public void testIsLocalAddressIPv6() throws Exception {
        localIp = InetAddress.getByName("fd00:10:244:1::5").getHostAddress();
        // The form InetAddress uses for the local IP
        Assert.assertEquals("fd00:10:244:1:0:0:0:5", localIp);
        Assert.assertTrue(isLocalAddress("fd00:10:244:1::5"));
        Assert.assertTrue(isLocalAddress("fd00:10:244:1:0:0:0:5"));
        Assert.assertFalse(isLocalAddress("fd00:10:244:1::6"));
    }

    @Test
    public void testIsLocalAddressIPv4() {
        localIp = "10.244.1.5";
        Assert.assertTrue(isLocalAddress("10.244.1.5"));
        Assert.assertFalse(isLocalAddress("10.244.1.6"));
        Assert.assertFalse(isLocalAddress("fd00:10:244:1::5"));
        // IPv4-mapped IPv6 form of the local address
        Assert.assertTrue(isLocalAddress("::ffff:10.244.1.5"));
        Assert.assertFalse(isLocalAddress("::ffff:10.244.1.6"));
    }

    @Test
    public void testOwnIPv6PodIsNotAMember() throws Exception {
        String localPodUid = "1a1a1a1a-0000-0000-0000-000000000001";
        startTime = Instant.now();
        CloudMembershipService cloudService = new CloudMembershipService();
        cloudService.setLocalMemberProperties("fd00:10:244:1::5", 4000, -1, -1);
        service = cloudService;
        localIp = InetAddress.getByName("fd00:10:244:1::5").getHostAddress();
        Assert.assertSame(CloudMembershipService.INITIAL_ID, service.getLocalMember(false).getUniqueId());

        String json = "{\"kind\": \"PodList\", \"items\": [" +
                pod("tomcat-0", localPodUid, "fd00:10:244:1::5") + ", " +
                pod("tomcat-1", "1a1a1a1a-0000-0000-0000-000000000002", "fd00:10:244:1::6") + "]}";

        List<MemberImpl> members = new ArrayList<>();
        Assert.assertTrue(parsePods(new StringReader(json), members));

        // The local pod is not a member
        Assert.assertEquals(1, members.size());
        Assert.assertEquals(InetAddress.getByName("fd00:10:244:1::6"),
                InetAddress.getByAddress(members.get(0).getHost()));
        // and the local member now has the unique id the other nodes derive from its pod UID
        Assert.assertArrayEquals(digest(localPodUid.getBytes(StandardCharsets.US_ASCII)),
                service.getLocalMember(false).getUniqueId());
    }
}
