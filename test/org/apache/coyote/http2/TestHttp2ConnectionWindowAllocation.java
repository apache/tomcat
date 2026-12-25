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
package org.apache.coyote.http2;

import java.nio.ByteBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

import jakarta.servlet.ServletConnection;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.util.net.SocketWrapperBase;
import org.easymock.EasyMock;

/*
 * Deterministic tests for the interaction between a thread writing for a stream that is waiting for an allocation from
 * the connection window and the thread processing connection window updates, and for the checks that limit the effect
 * of an incorrect allocation. The tests drive Http2UpgradeHandler directly (no network) and, where more than one
 * thread is involved, use the allocation locks to fix the order in which the threads execute.
 */
public class TestHttp2ConnectionWindowAllocation {

    private static final int INITIAL = 65535;
    private static final long TIMEOUT_SECONDS = 10;

    /*
     * The notification for an allocation is issued after the allocation has been made. A stream that is in the backlog
     * but is not waiting can use that allocation, and start to wait for the next one, before the notification is
     * delivered. That notification is not a write timeout.
     */
    @Test
    public void testLateNotificationIsNotWriteTimeout() throws Exception {
        Http2UpgradeHandler handler = createHandler();
        Stream s1 = createOpenStream(handler, 1);
        Stream s3 = createOpenStream(handler, 3);
        ReentrantLock streamLock = (ReentrantLock) s3.windowAllocationLock;

        // Leave 1024 bytes in the connection window
        Assert.assertEquals(INITIAL - 1024, handler.reserveWindowSize(s1, INITIAL - 1024, false));
        // Stream 3 uses what is left and is added to the backlog for the remaining 7168 bytes without waiting
        Assert.assertEquals(1024, handler.reserveWindowSize(s3, 8192, true));

        CountDownLatch streamLockHeld = new CountDownLatch(1);
        AtomicInteger first = new AtomicInteger(-1);
        AtomicInteger second = new AtomicInteger(-1);
        AtomicReference<Throwable> writerFailure = new AtomicReference<>();

        Thread writer = new Thread(() -> {
            streamLock.lock();
            try {
                streamLockHeld.countDown();
                // Wait until the allocation has been made and the notification for it is waiting for the stream lock
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
                while (!streamLock.hasQueuedThreads()) {
                    if (System.nanoTime() > deadline) {
                        throw new IllegalStateException("No notification pending");
                    }
                    Thread.onSpinWait();
                }
                // Uses the allocation the pending notification is for
                first.set(handler.reserveWindowSize(s3, 7168, true));
                // Waits for the next allocation. Waiting releases the stream lock so the notification is delivered.
                second.set(handler.reserveWindowSize(s3, 6168, true));
            } catch (Throwable t) {
                writerFailure.set(t);
            } finally {
                streamLock.unlock();
            }
        });
        writer.start();
        Assert.assertTrue(streamLockHeld.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

        // Allocates 1000 bytes to stream 3 and then blocks, until the writer waits, trying to notify stream 3
        handler.incrementWindowSize(1000);

        /*
         * The late notification has been delivered. The writer either fails (the notification was treated as a
         * timeout) or waits again.
         */
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        while (writer.isAlive() && !s3.isWaitingForConnectionAllocation()) {
            Assert.assertTrue(System.nanoTime() < deadline);
            Thread.onSpinWait();
        }
        Assert.assertNull("Late notification ended the wait: " + writerFailure.get(), writerFailure.get());
        Assert.assertTrue(writer.isAlive());

        // Clears the backlog
        handler.incrementWindowSize(20000);
        writer.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
        Assert.assertFalse(writer.isAlive());
        Assert.assertNull(String.valueOf(writerFailure.get()), writerFailure.get());
        Assert.assertEquals(1000, first.get());
        Assert.assertEquals(6168, second.get());
        Assert.assertEquals(20000 - 6168, handler.getWindowSize());
    }


    /*
     * Allocations are made by the thread processing window updates while it holds the connection allocation lock but
     * not the stream lock. A stream that has been notified must not read, or use, its allocation unless it holds the
     * connection allocation lock else an allocation made at the same time can be lost or used twice.
     */
    @Test
    public void testAllocationUsedHoldingConnectionAllocationLock() throws Exception {
        Http2UpgradeHandler handler = createHandler();
        Stream s1 = createOpenStream(handler, 1);
        Stream s3 = createOpenStream(handler, 3);
        ReentrantLock connectionLock = (ReentrantLock) handler.windowAllocationLock;

        Assert.assertEquals(INITIAL, handler.reserveWindowSize(s1, INITIAL, false));

        AtomicInteger allocation = new AtomicInteger(-1);
        AtomicReference<Throwable> writerFailure = new AtomicReference<>();
        Thread writer = new Thread(() -> {
            try {
                allocation.set(handler.reserveWindowSize(s3, 8192, true));
            } catch (Throwable t) {
                writerFailure.set(t);
            }
        });
        writer.start();

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        while (!s3.isWaitingForConnectionAllocation()) {
            Assert.assertTrue(System.nanoTime() < deadline);
            Thread.onSpinWait();
        }

        // Take the position of a thread that is part way through processing a further connection window update
        connectionLock.lock();
        try {
            // Allocates 1024 bytes to stream 3 and notifies it
            handler.incrementWindowSize(1024);
            // The writer must wait for the connection allocation lock rather than use the allocation
            deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
            while (writer.isAlive() && !connectionLock.hasQueuedThread(writer)) {
                Assert.assertTrue(System.nanoTime() < deadline);
                Thread.onSpinWait();
            }
            Assert.assertTrue("Allocation used without holding the connection allocation lock", writer.isAlive());
            Assert.assertEquals(1024, s3.getConnectionAllocationMade());
        } finally {
            connectionLock.unlock();
        }

        writer.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
        Assert.assertFalse(writer.isAlive());
        Assert.assertNull(String.valueOf(writerFailure.get()), writerFailure.get());
        Assert.assertEquals(1024, allocation.get());
        Assert.assertEquals(0, s3.getConnectionAllocationMade());
    }


    /*
     * The data to write is framed using the allocation so a stream must never be given more than it asked for. An
     * allocation that is larger than the reservation remains allocated to the stream.
     */
    @Test
    public void testAllocationUsedNeverExceedsReservation() throws Exception {
        Http2UpgradeHandler handler = createHandler();
        Stream s1 = createOpenStream(handler, 1);
        Stream s3 = createOpenStream(handler, 3);

        Assert.assertEquals(INITIAL, handler.reserveWindowSize(s1, INITIAL, false));
        Assert.assertEquals(0, handler.reserveWindowSize(s3, 8192, false));

        // Clears the backlog. Stream 3 is allocated the 8192 bytes it requested.
        handler.incrementWindowSize(20000);
        Assert.assertEquals(8192, s3.getConnectionAllocationMade());

        Assert.assertEquals(1000, handler.reserveWindowSize(s3, 1000, false));
        Assert.assertEquals(7192, s3.getConnectionAllocationMade());
        Assert.assertEquals(7192, handler.reserveWindowSize(s3, 8192, false));
        Assert.assertEquals(0, s3.getConnectionAllocationMade());
        Assert.assertEquals(20000 - 8192, handler.getWindowSize());
    }


    @Test
    public void testWriteBodyLengthLongerThanData() throws Exception {
        SocketWrapperBase<?> socket = createSocketWrapper(false);
        doTestWriteBodyLengthLongerThanData(new Http2UpgradeHandler(new Http2Protocol(), null, null, socket));
    }


    @Test
    public void testWriteBodyLengthLongerThanDataAsyncIO() throws Exception {
        SocketWrapperBase<?> socket = createSocketWrapper(false);
        doTestWriteBodyLengthLongerThanData(new Http2AsyncUpgradeHandler(new Http2Protocol(), null, null, socket));
    }


    /*
     * The frame header gives the length of the data that follows it. A request to write more data than is available
     * must fail before the stream state is changed and before anything is written. The socket wrapper is a strict mock
     * that fails the test if anything is written.
     */
    private void doTestWriteBodyLengthLongerThanData(Http2UpgradeHandler handler) throws Exception {
        Stream stream = createOpenStream(handler, 1);

        ByteBuffer data = ByteBuffer.allocate(8192);
        data.put(new byte[100]);
        data.flip();

        // Longer than the data but within the capacity of the buffer, longer than the buffer and not valid
        for (int len : new int[] { 101, 200, 8192, 8193, -1 }) {
            try {
                handler.writeBody(stream, data, len, true);
                Assert.fail("Wrote [" + len + "] bytes of body when [100] were available");
            } catch (IllegalArgumentException iae) {
                // Expected
            }
            Assert.assertTrue(stream.canWrite());
            Assert.assertEquals(0, data.position());
            Assert.assertEquals(100, data.limit());
        }
    }


    private static Http2UpgradeHandler createHandler() {
        return new Http2UpgradeHandler(new Http2Protocol(), null, null, createSocketWrapper(true));
    }


    private static SocketWrapperBase<?> createSocketWrapper(boolean nice) {
        SocketWrapperBase<?> socket;
        if (nice) {
            socket = EasyMock.createNiceMock(SocketWrapperBase.class);
        } else {
            socket = EasyMock.createMock(SocketWrapperBase.class);
            EasyMock.expect(socket.getSslSupport()).andStubReturn(null);
            EasyMock.expect(socket.getLock()).andStubReturn(new ReentrantLock());
        }
        ServletConnection connection = EasyMock.createNiceMock(ServletConnection.class);
        EasyMock.expect(socket.getServletConnection("h2c", "")).andStubReturn(connection);
        EasyMock.expect(connection.getConnectionId()).andStubReturn("0");
        EasyMock.replay(socket, connection);
        return socket;
    }


    private static Stream createOpenStream(Http2UpgradeHandler handler, int id) {
        Stream s = new Stream(Integer.valueOf(id), handler);
        // IDLE -> OPEN so that the stream may write
        s.state.receivedStartOfHeaders();
        return s;
    }
}
