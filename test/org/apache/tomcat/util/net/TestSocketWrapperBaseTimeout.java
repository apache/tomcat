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
package org.apache.tomcat.util.net;

import java.util.concurrent.TimeUnit;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.util.net.NioEndpoint.NioSocketWrapper;

public class TestSocketWrapperBaseTimeout {

    private static final long[] CLOCK_VALUES =
            new long[] { Long.MIN_VALUE, -TimeUnit.HOURS.toNanos(1), -1, 0, 1, TimeUnit.HOURS.toNanos(1),
                    Long.MAX_VALUE - TimeUnit.SECONDS.toNanos(1), Long.MAX_VALUE };


    @Test
    public void testRemainingNanos() {
        long timeout = TimeUnit.SECONDS.toNanos(5);
        for (long start : CLOCK_VALUES) {
            Assert.assertEquals(timeout, SocketWrapperBase.getRemainingNanos(timeout, start, start));
            Assert.assertEquals(1, SocketWrapperBase.getRemainingNanos(timeout, start, start + timeout - 1));
            Assert.assertEquals(0, SocketWrapperBase.getRemainingNanos(timeout, start, start + timeout));
            Assert.assertTrue(SocketWrapperBase.getRemainingNanos(timeout, start, start + timeout + 1) < 0);
        }
    }


    @Test
    public void testRemainingNanosUnlimitedTimeout() {
        // An unlimited timeout is converted to Long.MAX_VALUE
        for (long start : CLOCK_VALUES) {
            Assert.assertEquals(Long.MAX_VALUE, SocketWrapperBase.getRemainingNanos(Long.MAX_VALUE, start, start));
            Assert.assertTrue(SocketWrapperBase.getRemainingNanos(Long.MAX_VALUE, start,
                    start + TimeUnit.DAYS.toNanos(365)) > TimeUnit.DAYS.toNanos(365));
        }
    }


    /*
     * A timeout that is zero or negative has already expired. An extreme negative timeout must not wrap around to a
     * long wait once the clock has advanced.
     */
    @Test
    public void testRemainingNanosNonPositiveTimeout() {
        long[] timeouts = new long[] { 0, -1, -TimeUnit.SECONDS.toNanos(5), TimeUnit.MILLISECONDS.toNanos(Long.MIN_VALUE),
                Long.MIN_VALUE };
        for (long timeout : timeouts) {
            for (long start : CLOCK_VALUES) {
                for (long elapsed : new long[] { 0, 1, TimeUnit.SECONDS.toNanos(1) }) {
                    Assert.assertTrue("timeout [" + timeout + "], start [" + start + "], elapsed [" + elapsed + "]",
                            SocketWrapperBase.getRemainingNanos(timeout, start, start + elapsed) <= 0);
                }
            }
        }
    }


    /*
     * The last read and last write times are public. They have always been in milliseconds since the epoch so callers
     * may compare them to System.currentTimeMillis().
     */
    @Test
    public void testNioLastReadAndWriteTimesAreWallClock() throws Exception {
        long before = System.currentTimeMillis();
        long beforeNanos = System.nanoTime();
        NioSocketWrapper wrapper = new NioSocketWrapper(new NioChannel(SocketBufferHandler.EMPTY), new NioEndpoint());
        doTestLastTimes(wrapper, before, beforeNanos);

        Thread.sleep(20);

        before = System.currentTimeMillis();
        beforeNanos = System.nanoTime();
        wrapper.updateLastRead();
        wrapper.updateLastWrite();
        doTestLastTimes(wrapper, before, beforeNanos);
    }


    private void doTestLastTimes(NioSocketWrapper wrapper, long before, long beforeNanos) {
        long lastRead = wrapper.getLastRead();
        long lastWrite = wrapper.getLastWrite();
        long lastReadNanos = wrapper.getLastReadNanos();
        long lastWriteNanos = wrapper.getLastWriteNanos();
        long after = System.currentTimeMillis();
        long afterNanos = System.nanoTime();

        /*
         * The getters read both clocks. A pause between those reads makes the result earlier by the length of the
         * pause, which cannot be longer than the time this check took. Allow a further millisecond either side for the
         * conversion between the two clocks.
         */
        long window = TimeUnit.NANOSECONDS.toMillis(afterNanos - beforeNanos) + 1;
        Assert.assertTrue("Last read [" + lastRead + "] not in [" + before + "] to [" + after + "] allowing [" +
                window + "] ms", lastRead >= before - window - 1 && lastRead <= after + 1);
        Assert.assertTrue("Last write [" + lastWrite + "] not in [" + before + "] to [" + after + "] allowing [" +
                window + "] ms", lastWrite >= before - window - 1 && lastWrite <= after + 1);

        Assert.assertTrue(lastReadNanos - beforeNanos >= 0 && afterNanos - lastReadNanos >= 0);
        Assert.assertTrue(lastWriteNanos - beforeNanos >= 0 && afterNanos - lastWriteNanos >= 0);
    }
}
