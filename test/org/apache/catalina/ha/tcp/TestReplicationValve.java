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
package org.apache.catalina.ha.tcp;

import java.util.concurrent.TimeUnit;

import org.junit.Assert;
import org.junit.Test;

public class TestReplicationValve {

    @Test
    public void testStatisticsUnits() {
        ReplicationValve valve = new ReplicationValve();

        long now = System.nanoTime();
        valve.updateStats(now - TimeUnit.SECONDS.toNanos(5), now - TimeUnit.SECONDS.toNanos(2), false);

        // The start times are nanoTime values and the totals are reported in milliseconds
        long requestTime = valve.getTotalRequestTime();
        long sendTime = valve.getTotalSendTime();
        Assert.assertTrue("Request time [" + requestTime + "]", requestTime >= 5000 && requestTime < 65000);
        Assert.assertTrue("Send time [" + sendTime + "]", sendTime >= 2000 && sendTime < 62000);
        Assert.assertEquals(1, valve.getNrOfRequests());

        valve.resetStatistics();
        Assert.assertEquals(0, valve.getTotalRequestTime());
        Assert.assertEquals(0, valve.getTotalSendTime());
    }


    @Test
    public void testStatisticsDoNotOverflow() {
        ReplicationValve valve = new ReplicationValve();

        // Each update adds about 100 years. A total held in nanoseconds would overflow on the third update.
        long duration = TimeUnit.DAYS.toNanos(100 * 365);
        for (int i = 0; i < 10; i++) {
            long now = System.nanoTime();
            valve.updateStats(now - duration, now - duration, false);
        }

        long expected = 10 * TimeUnit.NANOSECONDS.toMillis(duration);
        long requestTime = valve.getTotalRequestTime();
        long sendTime = valve.getTotalSendTime();
        Assert.assertTrue("Request time [" + requestTime + "]",
                requestTime >= expected && requestTime < expected + 60000);
        Assert.assertTrue("Send time [" + sendTime + "]", sendTime >= expected && sendTime < expected + 60000);
    }
}
