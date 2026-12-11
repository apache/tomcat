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
package org.apache.tomcat.websocket;

import java.io.IOException;
import java.io.Writer;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import jakarta.websocket.CloseReason;
import jakarta.websocket.Extension;
import jakarta.websocket.SendHandler;
import jakarta.websocket.SendResult;

import org.junit.Assert;
import org.junit.Test;

import org.easymock.EasyMock;

/**
 * Tests for {@link WsRemoteEndpointImplBase}. The state machine must be restored when a send
 * fails, e.g. because the text cannot be encoded, so that the endpoint remains usable.
 */
public class TestWsRemoteEndpointImplBase {

    /**
     * A lone high surrogate. It cannot be encoded as UTF-8.
     */
    private static final String MALFORMED = "\uD800";

    @Test
    public void testBlockingSendEncoderErrorRecovers() throws Exception {
        TestEndpoint endpoint = newEndpoint();
        Assert.assertThrows(IllegalArgumentException.class, () -> endpoint.sendString(MALFORMED));
        Assert.assertTrue(endpoint.written.isEmpty());
        // The endpoint must be usable again
        endpoint.sendString("ok");
        Assert.assertEquals(1, endpoint.written.size());
        Assert.assertArrayEquals("ok".getBytes(StandardCharsets.UTF_8), endpoint.written.get(0));
    }

    @Test
    public void testBlockingPartialSendEncoderErrorRecovers() throws Exception {
        TestEndpoint endpoint = newEndpoint();
        Assert.assertThrows(IllegalArgumentException.class, () -> endpoint.sendPartialString(MALFORMED, true));
        Assert.assertTrue(endpoint.written.isEmpty());
        // The endpoint must be usable again
        endpoint.sendPartialString("ok", true);
        Assert.assertEquals(1, endpoint.written.size());
    }

    @Test
    public void testAsyncSendEncoderErrorNotifiesHandlerAndRecovers() throws Exception {
        TestEndpoint endpoint = newEndpoint();
        RecordingHandler handler = new RecordingHandler();
        // Before the fix the IllegalArgumentException propagated to the caller and the handler
        // was never notified
        endpoint.sendStringByCompletion(MALFORMED, handler);
        Assert.assertEquals(1, handler.results.size());
        Assert.assertFalse(handler.results.get(0).isOK());
        Assert.assertTrue(handler.results.get(0).getException() instanceof IllegalArgumentException);
        // The endpoint must be usable again
        endpoint.sendString("ok");
        Assert.assertEquals(1, endpoint.written.size());
    }

    @Test
    public void testAsyncSendFailureRecovers() throws Exception {
        TestEndpoint endpoint = newEndpoint();
        endpoint.failWrites = true;
        RecordingHandler handler = new RecordingHandler();
        // Before the fix the state machine remained in BINARY_FULL_WRITING and the next send
        // failed with an IllegalStateException
        endpoint.sendBytesByCompletion(ByteBuffer.wrap(new byte[] { 1 }), handler);
        Assert.assertEquals(1, handler.results.size());
        Assert.assertFalse(handler.results.get(0).isOK());
        endpoint.sendBytesByCompletion(ByteBuffer.wrap(new byte[] { 2 }), handler);
        Assert.assertEquals(2, handler.results.size());
        Assert.assertFalse(handler.results.get(1).isOK());
        Assert.assertEquals(2, endpoint.written.size());
    }

    @Test
    public void testAsyncMultiChunkSendFailureClosesSession() throws Exception {
        TestEndpoint endpoint = newEndpoint(newSessionExpectingClose());
        endpoint.failWrites = true;
        char[] big = new char[16 * 1024];
        Arrays.fill(big, 'a');
        RecordingHandler handler = new RecordingHandler();
        // The first chunk is written before the write fails, so part of a message that can never
        // be completed is on the wire. The session must be closed rather than restoring the
        // state machine, which would frame the next message as a continuation of the abandoned
        // one. The endpoint is deliberately left unusable; the session is closing.
        endpoint.sendStringByCompletion(new String(big), handler);
        Assert.assertEquals(1, handler.results.size());
        Assert.assertFalse(handler.results.get(0).isOK());
        EasyMock.verify(endpoint.getSession());
        Assert.assertThrows(IllegalStateException.class, () -> endpoint.sendString("ok"));
    }

    @Test
    public void testAsyncMultiChunkLastChunkFailureClosesSession() throws Exception {
        TestEndpoint endpoint = newEndpoint(newSessionExpectingClose());
        // Fail the write of the second (last) chunk of a chunked send. The first chunk is
        // already on the wire, so the message can never be completed and the session must be
        // closed rather than restoring the state machine, which would frame the next message
        // as a continuation of the abandoned one.
        endpoint.failWriteNumber = 2;
        char[] big = new char[16 * 1024];
        Arrays.fill(big, 'a');
        RecordingHandler handler = new RecordingHandler();
        endpoint.sendStringByCompletion(new String(big), handler);
        Assert.assertEquals(1, handler.results.size());
        Assert.assertFalse(handler.results.get(0).isOK());
        EasyMock.verify(endpoint.getSession());
        Assert.assertThrows(IllegalStateException.class, () -> endpoint.sendString("ok"));
    }

    @Test
    public void testAsyncSingleChunkSendFailureRecovers() throws Exception {
        TestEndpoint endpoint = newEndpoint();
        endpoint.failWriteNumber = 1;
        RecordingHandler handler = new RecordingHandler();
        endpoint.sendStringByCompletion("hello", handler);
        Assert.assertEquals(1, handler.results.size());
        Assert.assertFalse(handler.results.get(0).isOK());
        // Nothing of the message reached the wire, so the endpoint must be usable again
        endpoint.sendString("ok");
        Assert.assertEquals(2, endpoint.written.size());
    }

    @Test
    public void testBlockingMultiChunkSendEncoderErrorClosesSession() throws Exception {
        TestEndpoint endpoint = newEndpoint(newSessionExpectingClose());
        char[] big = new char[16 * 1024];
        Arrays.fill(big, 'a');
        // A lone high surrogate in the second chunk: the first chunk is written before the
        // encoding of the second fails
        big[12000] = '\uD800';
        Assert.assertThrows(IllegalArgumentException.class, () -> endpoint.sendString(new String(big)));
        EasyMock.verify(endpoint.getSession());
        Assert.assertThrows(IllegalStateException.class, () -> endpoint.sendString("ok"));
    }

    @Test
    public void testAsyncMultiChunkEncodeFailureNotifiesHandlerAndClosesSession() throws Exception {
        TestEndpoint endpoint = newEndpoint(newSessionExpectingClose());
        // Complete each write on a separate thread so that the completion chain, including the
        // encoding of the next chunk, runs off the calling thread, as the server does
        endpoint.asyncCompletion = true;
        char[] big = new char[16 * 1024];
        Arrays.fill(big, 'a');
        big[12000] = '\uD800';
        LatchingHandler handler = new LatchingHandler();
        endpoint.sendStringByCompletion(new String(big), handler);
        Assert.assertTrue("Timed out waiting for the send result", handler.latch.await(10, TimeUnit.SECONDS));
        Assert.assertFalse(handler.result.isOK());
        Assert.assertTrue(handler.result.getException() instanceof IllegalArgumentException);
        EasyMock.verify(endpoint.getSession());
    }

    @Test
    public void testAsyncSendThrowingHandlerExceptionNotMasked() throws Exception {
        TestEndpoint endpoint = newEndpoint();
        RuntimeException userException = new IllegalStateException("User handler exception");
        SendHandler throwingHandler = result -> {
            throw userException;
        };
        // The send completes synchronously inside the send call and the application's
        // SendHandler throws. The application's exception must not be replaced by a state
        // machine error.
        try {
            endpoint.sendStringByCompletion("hello", throwingHandler);
            Assert.fail("Expected the handler's exception");
        } catch (RuntimeException re) {
            Assert.assertSame(userException, re);
        }
        // The endpoint is still usable
        endpoint.sendString("ok");
        Assert.assertEquals(2, endpoint.written.size());
        Assert.assertArrayEquals("ok".getBytes(StandardCharsets.UTF_8), endpoint.written.get(1));
    }

    @Test
    public void testAsyncSendThrowingHandlerOnFailureNotNotifiedTwice() throws Exception {
        TestEndpoint endpoint = newEndpoint(newSessionExpectingClose());
        // Fail the write of the second (last) chunk of a chunked send
        endpoint.failWriteNumber = 2;
        char[] big = new char[16 * 1024];
        Arrays.fill(big, 'a');
        CountingThrowingHandler handler = new CountingThrowingHandler();
        try {
            endpoint.sendStringByCompletion(new String(big), handler);
            Assert.fail("Expected the handler's exception");
        } catch (RuntimeException re) {
            Assert.assertSame(handler.exception, re);
        }
        // The failure was reported to the handler exactly once; the session close happened
        Assert.assertEquals(1, handler.count);
        EasyMock.verify(endpoint.getSession());
    }

    @Test
    public void testWriterEncoderErrorRecovers() throws Exception {
        TestEndpoint endpoint = newEndpoint();
        Writer writer = endpoint.getSendWriter();
        writer.write(MALFORMED);
        // The malformed text is only encoded when the writer is closed
        Assert.assertThrows(IllegalArgumentException.class, writer::close);
        // The endpoint must be usable again
        endpoint.sendString("ok");
        Assert.assertEquals(1, endpoint.written.size());
    }

    private static TestEndpoint newEndpoint() {
        return newEndpoint(newSession());
    }

    private static TestEndpoint newEndpoint(WsSession session) {
        TestEndpoint endpoint = new TestEndpoint();
        endpoint.setTransformation(new PassthroughTransformation());
        endpoint.setSession(session);
        return endpoint;
    }

    private static WsSession newSession() {
        WsSession session = EasyMock.createNiceMock(WsSession.class);
        EasyMock.expect(session.getUserProperties()).andStubReturn(new HashMap<>());
        EasyMock.replay(session);
        return session;
    }

    private static WsSession newSessionExpectingClose() {
        WsSession session = EasyMock.createNiceMock(WsSession.class);
        EasyMock.expect(session.getUserProperties()).andStubReturn(new HashMap<>());
        session.doClose(EasyMock.anyObject(CloseReason.class), EasyMock.anyObject(CloseReason.class),
                EasyMock.anyBoolean());
        EasyMock.expectLastCall();
        EasyMock.replay(session);
        return session;
    }

    private static class TestEndpoint extends WsRemoteEndpointImplBase {
        private final List<byte[]> written = new ArrayList<>();
        private final ReentrantLock lock = new ReentrantLock();
        private volatile boolean failWrites = false;
        private volatile int failWriteNumber = -1;
        private volatile boolean asyncCompletion = false;

        @Override
        protected void doWrite(SendHandler handler, boolean blocking, long writeTimeoutExpiry, ByteBuffer... data) {
            // data[0] is the frame header and data[1] the payload (no masking and no batching)
            ByteBuffer payload = data[1].duplicate();
            byte[] bytes = new byte[payload.remaining()];
            payload.get(bytes);
            written.add(bytes);
            boolean fail = failWrites || written.size() == failWriteNumber;
            SendResult result = fail
                    ? new SendResult(getSession(), new IOException("Simulated write failure"))
                    : new SendResult(getSession());
            if (asyncCompletion) {
                // Complete the write on a separate thread, as the server does, so that the
                // completion chain runs off the calling thread
                new Thread(() -> handler.onResult(result)).start();
            } else {
                handler.onResult(result);
            }
        }

        @Override
        protected boolean isMasked() {
            return false;
        }

        @Override
        protected void doClose() {
        }

        @Override
        protected ReentrantLock getLock() {
            return lock;
        }
    }

    private static class RecordingHandler implements SendHandler {
        private final List<SendResult> results = new ArrayList<>();

        @Override
        public void onResult(SendResult result) {
            results.add(result);
        }
    }

    private static class LatchingHandler implements SendHandler {
        private final CountDownLatch latch = new CountDownLatch(1);
        private volatile SendResult result;

        @Override
        public void onResult(SendResult result) {
            this.result = result;
            latch.countDown();
        }
    }

    private static class CountingThrowingHandler implements SendHandler {
        private final RuntimeException exception = new IllegalStateException("User handler exception");
        private int count = 0;

        @Override
        public void onResult(SendResult result) {
            count++;
            throw exception;
        }
    }

    private static class PassthroughTransformation implements Transformation {
        @Override
        public void setNext(Transformation t) {
        }

        @Override
        public boolean validateRsvBits(int i) {
            return true;
        }

        @Override
        public Extension getExtensionResponse() {
            return null;
        }

        @Override
        public TransformationResult getMoreData(byte opCode, boolean fin, int rsv, ByteBuffer dest) {
            return null;
        }

        @Override
        public boolean validateRsv(int rsv, byte opCode) {
            return true;
        }

        @Override
        public List<MessagePart> sendMessagePart(List<MessagePart> messageParts) {
            return messageParts;
        }

        @Override
        public void close() {
        }
    }
}
