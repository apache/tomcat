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
package org.apache.coyote.http2;

import java.io.IOException;
import java.nio.channels.CompletionHandler;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

import jakarta.servlet.ServletConnection;
import jakarta.servlet.http.WebConnection;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.util.net.SocketWrapperBase;
import org.apache.tomcat.util.net.SocketWrapperBase.CompletionCheck;
import org.easymock.EasyMock;

public class TestHttp2UpgradeHandlerDrain {

    private static final long RTT = TimeUnit.MILLISECONDS.toNanos(10);
    private static final long DRAIN = TimeUnit.SECONDS.toNanos(2);


    @Test
    public void testPauseTimeNotRecorded() {
        // The state is set to pausing before the time is recorded. The drain can never be complete at that point,
        // whatever value System.nanoTime() returns.
        for (long now : new long[] { Long.MIN_VALUE, -1000, 0, 1000, Long.MAX_VALUE }) {
            Assert.assertFalse("now [" + now + "]", Http2UpgradeHandler.isDrainComplete(null, now, RTT, DRAIN));
            Assert.assertFalse("now [" + now + "]", Http2UpgradeHandler.isDrainComplete(null, now, 0, 0));
        }
    }


    @Test
    public void testDrainPeriod() {
        for (long paused : new long[] { -TimeUnit.HOURS.toNanos(1), 0, TimeUnit.HOURS.toNanos(1),
                Long.MAX_VALUE - RTT, Long.MIN_VALUE }) {
            Long pausedNanoTime = Long.valueOf(paused);
            Assert.assertFalse(Http2UpgradeHandler.isDrainComplete(pausedNanoTime, paused, RTT, DRAIN));
            Assert.assertFalse(Http2UpgradeHandler.isDrainComplete(pausedNanoTime, paused + RTT + DRAIN, RTT, DRAIN));
            Assert.assertTrue(
                    Http2UpgradeHandler.isDrainComplete(pausedNanoTime, paused + RTT + DRAIN + 1, RTT, DRAIN));
        }
    }


    @Test
    public void testExtremeDrainTimeout() {
        long paused = System.nanoTime();
        Long pausedNanoTime = Long.valueOf(paused);
        Assert.assertFalse(Http2UpgradeHandler.isDrainComplete(pausedNanoTime, paused + TimeUnit.HOURS.toNanos(1),
                RTT, Long.MAX_VALUE));
    }


    /*
     * The final GOAWAY frame must not be written before the initial one, else the last stream identifier increases.
     * With the default drain timeout and no round trip time the drain period is over almost at once, so a check made
     * while the initial frame is waiting to be written must not complete the drain.
     */
    @Test
    public void testFinalGoAwayNotBeforeInitialGoAway() throws Exception {
        doTestGoAwayOrder(false);
    }


    @Test
    public void testFinalGoAwayAfterInitialGoAwayFails() throws Exception {
        doTestGoAwayOrder(true);
    }


    private void doTestGoAwayOrder(boolean failInitialWrite) throws Exception {
        SocketWrapperBase<?> socket = EasyMock.createNiceMock(SocketWrapperBase.class);
        ServletConnection connection = EasyMock.createNiceMock(ServletConnection.class);
        EasyMock.expect(socket.getServletConnection("h2c", "")).andStubReturn(connection);
        EasyMock.expect(connection.getConnectionId()).andStubReturn("0");
        EasyMock.replay(socket, connection);

        List<Integer> lastStreamIds = new ArrayList<>();
        Http2UpgradeHandler handler = new Http2UpgradeHandler(new Http2Protocol(), null, null, socket) {
            @Override
            protected void writeSettings() {
                // NO-OP. There is no client.
            }

            @Override
            protected Http2Parser getParser(String connectionId) {
                return new Http2Parser(connectionId, this, this) {
                    @Override
                    void readConnectionPreface(WebConnection webConnection, Stream stream) {
                        // NO-OP. There is no client.
                    }
                };
            }

            @Override
            protected void processConnection(WebConnection webConnection, Stream stream) {
                // NO-OP. There is no client.
            }

            @Override
            protected void writeGoAwayFrame(int maxStreamId, long errorCode, byte[] debugMsg) throws IOException {
                if (maxStreamId == Integer.MAX_VALUE) {
                    // Simulate the connection thread checking the pause state while this write waits for the socket
                    waitForClockToAdvance();
                    checkPauseState();
                }
                lastStreamIds.add(Integer.valueOf(maxStreamId));
                if (failInitialWrite && maxStreamId == Integer.MAX_VALUE) {
                    throw new IOException("Simulated write failure");
                }
            }
        };

        // Not connected yet so there is nothing to pause
        handler.pause();
        Assert.assertTrue(lastStreamIds.isEmpty());

        handler.init(null);
        handler.pause();
        Assert.assertEquals(Arrays.asList(Integer.valueOf(Integer.MAX_VALUE)), lastStreamIds);

        // The drain period is now running and, with the defaults, complete as soon as the clock advances
        waitForClockToAdvance();
        handler.checkPauseState();
        Assert.assertEquals(Arrays.asList(Integer.valueOf(Integer.MAX_VALUE), Integer.valueOf(0)), lastStreamIds);

        // The final frame is only sent once
        handler.checkPauseState();
        Assert.assertEquals(2, lastStreamIds.size());
    }


    /*
     * With asynchronous I/O the initial GOAWAY frame may still be waiting to be written when the write call returns.
     * The drain period must not start until that write has finished.
     */
    @Test
    public void testAsyncDrainStartsWhenInitialGoAwayWritten() throws Exception {
        doTestAsyncDrainStart(false);
    }


    @Test
    public void testAsyncDrainStartsWhenInitialGoAwayFails() throws Exception {
        doTestAsyncDrainStart(true);
    }


    private void doTestAsyncDrainStart(boolean failInitialWrite) throws Exception {
        SocketWrapperBase<?> socket = EasyMock.createNiceMock(SocketWrapperBase.class);
        ServletConnection connection = EasyMock.createNiceMock(ServletConnection.class);
        EasyMock.expect(socket.getServletConnection("h2c", "")).andStubReturn(connection);
        EasyMock.expect(connection.getConnectionId()).andStubReturn("0");
        EasyMock.replay(socket, connection);

        List<Integer> lastStreamIds = new ArrayList<>();
        List<CompletionHandler<Long,Void>> completions = new ArrayList<>();
        Http2AsyncUpgradeHandler handler = new Http2AsyncUpgradeHandler(new Http2Protocol(), null, null, socket) {
            @Override
            protected void writeSettings() {
                // NO-OP. There is no client.
            }

            @Override
            protected Http2Parser getParser(String connectionId) {
                return new Http2Parser(connectionId, this, this) {
                    @Override
                    void readConnectionPreface(WebConnection webConnection, Stream stream) {
                        // NO-OP. There is no client.
                    }
                };
            }

            @Override
            protected void processConnection(WebConnection webConnection, Stream stream) {
                // NO-OP. There is no client.
            }

            @Override
            void writeGoAwayFrame(int maxStreamId, long errorCode, byte[] debugMsg, CompletionCheck check,
                    CompletionHandler<Long,Void> completion) throws IOException {
                // The write is started but does not finish until the test completes it
                if (maxStreamId == Integer.MAX_VALUE) {
                    // The drain period only starts if the handler is called, including for an inline completion
                    Assert.assertSame(SocketWrapperBase.COMPLETE_WRITE_WITH_COMPLETION, check);
                }
                lastStreamIds.add(Integer.valueOf(maxStreamId));
                completions.add(completion);
            }
        };

        handler.init(null);
        handler.pause();
        Assert.assertEquals(Arrays.asList(Integer.valueOf(Integer.MAX_VALUE)), lastStreamIds);

        // The initial frame has not been written so the drain period has not started
        waitForClockToAdvance();
        handler.checkPauseState();
        Assert.assertEquals(1, lastStreamIds.size());

        if (failInitialWrite) {
            completions.get(0).failed(new IOException("Simulated write failure"), null);
        } else {
            completions.get(0).completed(Long.valueOf(17), null);
        }

        waitForClockToAdvance();
        handler.checkPauseState();
        Assert.assertEquals(Arrays.asList(Integer.valueOf(Integer.MAX_VALUE), Integer.valueOf(0)), lastStreamIds);
    }


    private static void waitForClockToAdvance() {
        long start = System.nanoTime();
        while (System.nanoTime() - start <= 0) {
            // Spin. The wait is at most one tick of the clock.
        }
    }
}
