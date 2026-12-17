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
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

import jakarta.servlet.ServletConnection;

import org.junit.Assert;
import org.junit.Test;

import org.apache.coyote.ActionCode;
import org.apache.tomcat.util.buf.ByteChunk;
import org.apache.tomcat.util.net.ApplicationBufferHandler;
import org.apache.tomcat.util.net.SocketWrapperBase;
import org.easymock.EasyMock;

public class TestStreamInputBuffer {

    /*
     * The buffer check and the end-of-input check in isRequestBodyFullyRead() must not combine an old "buffer empty"
     * observation with a newer "input finished" observation. Otherwise a body that still has unread data can be
     * reported as fully read.
     */
    @Test
    public void testRequestBodyFullyReadRace() throws Exception {
        SocketWrapperBase<?> socket = EasyMock.createNiceMock(SocketWrapperBase.class);
        ServletConnection connection = EasyMock.createNiceMock(ServletConnection.class);
        EasyMock.expect(socket.getServletConnection("h2c", "")).andStubReturn(connection);
        EasyMock.expect(connection.getConnectionId()).andStubReturn("0");
        EasyMock.replay(socket, connection);

        Http2UpgradeHandler handler = new Http2UpgradeHandler(new Http2Protocol(), null, null, socket);

        for (int i = 0; i < 20; i++) {
            Stream stream = new Stream(Integer.valueOf(3), handler);
            stream.state.receivedStartOfHeaders();
            stream.getCoyoteRequest().setContentLength(1);
            ByteBuffer data = stream.getInputByteBuffer(true);
            Assert.assertFalse(stream.getInputBuffer().isRequestBodyFullyRead());

            AtomicReference<Boolean> result = new AtomicReference<>();
            Thread consumer =
                    new Thread(() -> result.set(Boolean.valueOf(stream.getInputBuffer().isRequestBodyFullyRead())));

            // Hold the state monitor so that the consumer blocks part way through the check
            synchronized (stream.state) {
                consumer.start();
                long timeout = System.nanoTime() + 5_000_000_000L;
                while (consumer.getState() != Thread.State.BLOCKED) {
                    Assert.assertTrue("Consumer did not block", System.nanoTime() < timeout);
                    Thread.sleep(1);
                }
                // Producer: one byte of body followed by end of stream
                synchronized (data) {
                    stream.receivedData(1);
                    data.put((byte) 'A');
                    // As Stream.receivedEndOfStream() but the consumer is notified once the state lock is released
                    stream.state.receivedEndOfStream();
                }
            }
            stream.getInputBuffer().notifyEof();
            consumer.join(5000);
            Assert.assertFalse(consumer.isAlive());

            Assert.assertEquals(1, data.position());
            Assert.assertEquals("Body reported as fully read with unread data", Boolean.FALSE, result.get());
            Assert.assertFalse(stream.getInputBuffer().isRequestBodyFullyRead());
        }
    }

    /*
     * If data arrives between the initial available() check and the completion check in isReadyForRead(), the method
     * should report that data is available rather than registering read interest (which would trigger an unnecessary
     * dispatch).
     */
    @Test
    public void testIsReadyForReadDataArrivesDuringCheck() throws Exception {
        SocketWrapperBase<?> socket = EasyMock.createNiceMock(SocketWrapperBase.class);
        ServletConnection connection = EasyMock.createNiceMock(ServletConnection.class);
        EasyMock.expect(socket.getServletConnection("h2c", "")).andStubReturn(connection);
        EasyMock.expect(connection.getConnectionId()).andStubReturn("0");
        EasyMock.replay(socket, connection);

        Http2UpgradeHandler handler = new Http2UpgradeHandler(new Http2Protocol(), null, null, socket);

        Stream stream = new Stream(Integer.valueOf(3), handler);
        stream.state.receivedStartOfHeaders();
        stream.getCoyoteRequest().setContentLength(1);
        ByteBuffer data = stream.getInputByteBuffer(true);

        AtomicReference<Boolean> result = new AtomicReference<>();
        Thread consumer = new Thread(() -> result.set(Boolean.valueOf(stream.getInputBuffer().isReadyForRead())));

        synchronized (stream.state) {
            consumer.start();
            long timeout = System.nanoTime() + 5_000_000_000L;
            while (consumer.getState() != Thread.State.BLOCKED) {
                Assert.assertTrue("Consumer did not block", System.nanoTime() < timeout);
                Thread.sleep(1);
            }
            synchronized (data) {
                stream.receivedData(1);
                data.put((byte) 'A');
                // As Stream.receivedEndOfStream() but the consumer is notified once the state lock is released
                stream.state.receivedEndOfStream();
            }
        }
        stream.getInputBuffer().notifyEof();
        consumer.join(5000);
        Assert.assertFalse(consumer.isAlive());

        Assert.assertEquals("Data arrived during the check so the stream should be ready for read", Boolean.TRUE,
                result.get());
    }


    @Test
    public void testReplayedBodyIsReadable() throws Exception {
        byte[] saved = "replayed body".getBytes(StandardCharsets.UTF_8);
        readReplayedBody(saved, 0);
    }


    @Test
    public void testReplayedBodyWithOffsetIsReadable() throws Exception {
        byte[] saved = "xxreplayed body".getBytes(StandardCharsets.UTF_8);
        readReplayedBody(saved, 2);
    }


    @Test
    public void testReplayedBodyContentLength() throws Exception {
        byte[] saved = "xxreplayed body".getBytes(StandardCharsets.UTF_8);
        int start = 2;

        SocketWrapperBase<?> socket = EasyMock.createNiceMock(SocketWrapperBase.class);
        ServletConnection connection = EasyMock.createNiceMock(ServletConnection.class);
        EasyMock.expect(socket.getServletConnection("h2c", "")).andStubReturn(connection);
        EasyMock.expect(connection.getConnectionId()).andStubReturn("0");
        EasyMock.expect(socket.getLock()).andStubReturn(new ReentrantLock());
        EasyMock.replay(socket, connection);

        Http2UpgradeHandler handler = new Http2UpgradeHandler(new Http2Protocol(), null, null, socket);
        Stream stream = new Stream(Integer.valueOf(3), handler);
        stream.state.receivedStartOfHeaders();
        StreamProcessor processor = new StreamProcessor(handler, stream, null, socket);

        // The request that was redirected to the login page had no body
        stream.getCoyoteRequest().setContentLength(0);

        ByteChunk body = new ByteChunk();
        body.append(saved, 0, saved.length);
        body.setStart(start);
        processor.action(ActionCode.REQ_SET_BODY_REPLAY, body);

        Assert.assertEquals(saved.length - start, stream.getCoyoteRequest().getContentLengthLong());
    }


    private static void readReplayedBody(byte[] saved, int start) throws Exception {
        SocketWrapperBase<?> socket = EasyMock.createNiceMock(SocketWrapperBase.class);
        ServletConnection connection = EasyMock.createNiceMock(ServletConnection.class);
        EasyMock.expect(socket.getServletConnection("h2c", "")).andStubReturn(connection);
        EasyMock.expect(connection.getConnectionId()).andStubReturn("0");
        // Window updates are written while holding the socket lock so count the lock acquisitions
        AtomicInteger lockCount = new AtomicInteger();
        EasyMock.expect(socket.getLock()).andStubReturn(new ReentrantLock() {
            private static final long serialVersionUID = 1L;

            @Override
            public void lock() {
                lockCount.incrementAndGet();
                super.lock();
            }
        });
        EasyMock.replay(socket, connection);

        Http2UpgradeHandler handler = new Http2UpgradeHandler(new Http2Protocol(), null, null, socket);
        Stream stream = new Stream(Integer.valueOf(3), handler);
        stream.state.receivedStartOfHeaders();

        int expectedLength = saved.length - start;
        stream.getCoyoteRequest().setContentLength(expectedLength);
        stream.receivedData(expectedLength);

        ByteChunk body = new ByteChunk();
        body.append(saved, 0, saved.length);
        body.setStart(start);
        stream.getInputBuffer().insertReplayedBody(body);
        stream.receivedEndOfStream();

        AtomicReference<ByteBuffer> result = new AtomicReference<>();
        ApplicationBufferHandler holder = new ApplicationBufferHandler() {
            @Override
            public void expand(int newSize) {
                // NO-OP
            }

            @Override
            public void setByteBuffer(ByteBuffer buffer) {
                result.set(buffer);
            }

            @Override
            public ByteBuffer getByteBuffer() {
                return result.get();
            }
        };
        lockCount.set(0);
        int read = stream.getInputBuffer().doRead(holder);
        Assert.assertEquals(expectedLength, read);
        // The client was credited for these bytes when they were first read. No window update should be sent.
        Assert.assertEquals("Window update sent for replayed body", 0, lockCount.get());
        ByteBuffer resultBuffer = result.get();
        Assert.assertNotNull(resultBuffer);
        byte[] actual = new byte[read];
        resultBuffer.get(actual);
        Assert.assertArrayEquals(Arrays.copyOfRange(saved, start, saved.length), actual);
        Assert.assertTrue(stream.getInputBuffer().isRequestBodyFullyRead());
    }
}
