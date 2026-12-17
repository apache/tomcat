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
package org.apache.catalina.session;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import jakarta.servlet.http.HttpSessionEvent;
import jakarta.servlet.http.HttpSessionListener;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.session.ManagerBase.SessionTiming;
import org.apache.tomcat.unittest.TesterContext;

public class TestManagerBase {

    /*
     * Timing entries more than 2^31 milliseconds old must produce a sensible
     * rate rather than the result of an overflowing cast to int, which could
     * be negative or lead to a division by zero.
     */
    @Test
    public void testSessionRateWithSpanOverIntMax() {
        StandardManager manager = new StandardManager();

        long now = System.nanoTime();

        manager.sessionCreationTiming.clear();
        manager.sessionCreationTiming.add(new SessionTiming(now - TimeUnit.MILLISECONDS.toNanos(1L << 32), 100));

        // Before the fix the delta was cast to int, yielding zero (division by
        // zero) or a small garbage value for spans that are a multiple of
        // 2^32
        Assert.assertEquals(0, manager.getSessionCreateRate());
    }

    @Test
    public void testSessionRateWithSpanOverflowingToNegative() {
        StandardManager manager = new StandardManager();

        long now = System.nanoTime();

        // A span of about 52 days whose low 32 bits are 2^30 under 2^32, so it casts to a negative int, and still
        // does with the time that passes before the rate is calculated added to it
        long span = (1L << 52) - (1L << 30);

        manager.sessionCreationTiming.clear();
        for (int i = 0; i < 100; i++) {
            manager.sessionCreationTiming.add(new SessionTiming(now - span, 100));
        }

        // Before the fix this returned a negative rate
        Assert.assertEquals(0, manager.getSessionCreateRate());
    }


    /*
     * The time taken by session listeners is part of the time since the session was created.
     */
    @Test
    public void testSessionCreateRateIncludesListenerTime() {
        HttpSessionListener listener = new HttpSessionListener() {
            @Override
            public void sessionCreated(HttpSessionEvent se) {
                try {
                    Thread.sleep(500);
                } catch (InterruptedException e) {
                    // Ignore
                }
            }
        };
        StandardManager manager = new StandardManager();
        manager.setContext(new TesterContext() {
            @Override
            public Object[] getApplicationLifecycleListeners() {
                return new Object[] { listener };
            }
        });
        manager.sessionCreationTiming.clear();
        // Each new entry displaces the oldest
        manager.sessionCreationTiming.add(null);

        manager.createSession("test");

        // One session in at least 500ms
        int rate = manager.getSessionCreateRate();
        Assert.assertTrue("Rate [" + rate + "]", rate > 0 && rate <= 120);
    }


    /*
     * System.nanoTime() values may wrap so the oldest entry has to be found by comparing elapsed times.
     */
    @Test
    public void testSessionRateAcrossNanoTimeWrap() {
        long minute = TimeUnit.MINUTES.toNanos(1);
        // Just after the wrap
        long now = Long.MIN_VALUE + minute;

        List<SessionTiming> timings = new ArrayList<>();
        timings.add(null);
        // Two minutes ago, before the wrap
        timings.add(new SessionTiming(now - 2 * minute, 0));
        // Thirty seconds ago, after the wrap
        timings.add(new SessionTiming(now - minute / 2, 0));

        // Two sessions in two minutes
        Assert.assertEquals(1, ManagerBase.calculateRate(timings, now));

        // All entries before the wrap
        timings.clear();
        timings.add(new SessionTiming(now - 2 * minute, 0));
        timings.add(new SessionTiming(now - 4 * minute, 0));

        // Two sessions in four minutes rounds down to zero, four sessions in four minutes is one per minute
        Assert.assertEquals(0, ManagerBase.calculateRate(timings, now));
        timings.add(new SessionTiming(now - 3 * minute, 0));
        timings.add(new SessionTiming(now - 3 * minute, 0));
        Assert.assertEquals(1, ManagerBase.calculateRate(timings, now));
    }
}
