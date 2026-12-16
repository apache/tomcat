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
package org.apache.catalina.ha.session;

import java.lang.reflect.Proxy;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.ha.CatalinaCluster;
import org.apache.catalina.tribes.Member;
import org.apache.catalina.tribes.membership.MemberImpl;

/**
 * Tests for {@link DeltaManager#waitForSendAllSessions(long, Member)}.
 */
public class TestDeltaManagerStateTransfer {

    /*
     * A cluster whose only member is present for the first calls to getMembers() and then leaves, as a pod does
     * when a rolling update stops it after it was asked for the session state.
     */
    private static CatalinaCluster clusterWhereMemberLeaves(Member member, int callsBeforeLeaving) {
        AtomicInteger calls = new AtomicInteger();
        return (CatalinaCluster) Proxy.newProxyInstance(CatalinaCluster.class.getClassLoader(),
                new Class<?>[] { CatalinaCluster.class }, (proxy, method, args) -> {
                    if ("getMembers".equals(method.getName())) {
                        if (calls.incrementAndGet() <= callsBeforeLeaving) {
                            return new Member[] { member };
                        }
                        return new Member[0];
                    }
                    Class<?> type = method.getReturnType();
                    if (type == boolean.class) {
                        return Boolean.FALSE;
                    }
                    if (type == int.class) {
                        return Integer.valueOf(0);
                    }
                    if (type == long.class) {
                        return Long.valueOf(0);
                    }
                    return null;
                });
    }

    private static DeltaManager createManager(CatalinaCluster cluster, int stateTransferTimeout) {
        DeltaManager manager = new DeltaManager();
        manager.setCluster(cluster);
        manager.setStateTransferTimeout(stateTransferTimeout);
        manager.setStateTransferred(false);
        return manager;
    }

    @Test
    public void testWaitEndsWhenMemberLeaves() throws Exception {
        Member member = new MemberImpl("127.0.0.1", 4000, 0);
        DeltaManager manager = createManager(clusterWhereMemberLeaves(member, 3), 60);

        long start = System.nanoTime();
        manager.waitForSendAllSessions(start, member);
        long waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        // Without the membership check this waits for the full 60 second state transfer timeout
        Assert.assertTrue("Waited " + waited + " ms", waited < 10000);
        Assert.assertFalse(manager.getStateTransferred());
    }

    @Test(timeout = 10000)
    public void testWaitWithoutTimeoutEndsWhenMemberLeaves() throws Exception {
        Member member = new MemberImpl("127.0.0.1", 4000, 0);
        // A state transfer timeout of -1 waits for the state forever, so it must also end when the member leaves
        DeltaManager manager = createManager(clusterWhereMemberLeaves(member, 3), -1);

        manager.waitForSendAllSessions(System.nanoTime(), member);

        Assert.assertFalse(manager.getStateTransferred());
    }

    @Test
    public void testWaitEndsWhenStateTransferredWhileMemberStays() throws Exception {
        Member member = new MemberImpl("127.0.0.1", 4000, 0);
        DeltaManager manager = createManager(clusterWhereMemberLeaves(member, Integer.MAX_VALUE), 60);

        Thread transfer = new Thread(() -> {
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                // Ignore
            }
            manager.setStateTransferred(true);
        });
        transfer.start();

        long start = System.nanoTime();
        manager.waitForSendAllSessions(start, member);
        long waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        transfer.join();

        Assert.assertTrue(manager.getStateTransferred());
        Assert.assertTrue("Waited " + waited + " ms", waited < 10000);
    }

    @Test
    public void testWaitWithoutMemberIgnoresMembership() throws Exception {
        Member member = new MemberImpl("127.0.0.1", 4000, 0);
        // The member leaves at once, but no member is given, so the membership is not checked
        DeltaManager manager = createManager(clusterWhereMemberLeaves(member, 0), 1);

        long start = System.nanoTime();
        manager.waitForSendAllSessions(start, null);
        long waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        // Ends with the one second timeout
        Assert.assertTrue("Waited " + waited + " ms", waited >= 1000);
        Assert.assertFalse(manager.getStateTransferred());
    }

    @Test
    public void testNoWarningWhenStateArrivesAsMemberLeaves() throws Exception {
        Member member = new MemberImpl("127.0.0.1", 4000, 0);
        DeltaManager manager = new DeltaManager();
        // The state arrives while the membership is checked, and the member is gone from that check on
        manager.setCluster((CatalinaCluster) Proxy.newProxyInstance(CatalinaCluster.class.getClassLoader(),
                new Class<?>[] { CatalinaCluster.class }, (proxy, method, args) -> {
                    if ("getMembers".equals(method.getName())) {
                        manager.setStateTransferred(true);
                        return new Member[0];
                    }
                    return method.getReturnType() == boolean.class ? Boolean.FALSE : null;
                }));
        manager.setStateTransferTimeout(60);
        manager.setStateTransferred(false);

        manager.waitForSendAllSessions(System.nanoTime(), member);

        Assert.assertTrue(manager.getStateTransferred());
        Assert.assertEquals(0, manager.getCounterNoStateTransferred());
    }
}
