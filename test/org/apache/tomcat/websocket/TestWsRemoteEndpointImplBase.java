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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.Writer;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

import javax.websocket.ClientEndpointConfig;
import javax.websocket.CloseReason;
import javax.websocket.Encoder;
import javax.websocket.Endpoint;
import javax.websocket.EndpointConfig;
import javax.websocket.Extension;
import javax.websocket.SendHandler;
import javax.websocket.SendResult;
import javax.websocket.Session;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.InstanceManager;
import org.apache.tomcat.SimpleInstanceManager;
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

    // The size of the buffer used by the writer. It can be configured with a system property.
    private static final int WRITER_BUFFER_SIZE = Constants.DEFAULT_BUFFER_SIZE;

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
    public void testAsyncSendFailureClosesSession() throws Exception {
        TestEndpoint endpoint = newEndpoint(newSessionExpectingClose());
        endpoint.failWrites = true;
        RecordingHandler handler = new RecordingHandler();
        // Part of a frame may have reached the wire when a write fails so the next message could be framed after an
        // incomplete frame. The session must be closed rather than the endpoint being made usable again.
        endpoint.sendBytesByCompletion(ByteBuffer.wrap(new byte[] { 1 }), handler);
        Assert.assertEquals(1, handler.results.size());
        Assert.assertFalse(handler.results.get(0).isOK());
        EasyMock.verify(endpoint.getSession());
        Assert.assertThrows(IllegalStateException.class,
                () -> endpoint.sendBytesByCompletion(ByteBuffer.wrap(new byte[] { 2 }), handler));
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
        Assert.assertThrows(IllegalStateException.class, () -> endpoint.sendString("ok"));
    }

    @Test
    public void testAsyncSingleChunkSendFailureClosesSession() throws Exception {
        TestEndpoint endpoint = newEndpoint(newSessionExpectingClose());
        endpoint.failWriteNumber = 1;
        RecordingHandler handler = new RecordingHandler();
        endpoint.sendStringByCompletion("hello", handler);
        Assert.assertEquals(1, handler.results.size());
        Assert.assertFalse(handler.results.get(0).isOK());
        EasyMock.verify(endpoint.getSession());
        Assert.assertThrows(IllegalStateException.class, () -> endpoint.sendString("ok"));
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
        Assert.assertThrows(IllegalStateException.class, () -> endpoint.sendString("ok"));
    }

    @Test
    public void testAsyncMultiChunkEncodeFailureNotifiesHandlerAndClosesSession() throws Exception {
        CountDownLatch closed = new CountDownLatch(1);
        TestEndpoint endpoint = newEndpoint(newSessionExpectingClose(closed));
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
        // The handler is notified before the session is closed
        Assert.assertTrue("Timed out waiting for the session to be closed", closed.await(10, TimeUnit.SECONDS));
        EasyMock.verify(endpoint.getSession());
    }

    @Test
    public void testWriterSurrogatePairSplitAcrossBuffers() throws Exception {
        TestEndpoint endpoint = newEndpoint();
        // The writer's buffer ends between the high and the low surrogate
        char[] prefix = new char[WRITER_BUFFER_SIZE - 1];
        Arrays.fill(prefix, 'a');
        String message = new String(prefix) + "\uD83D\uDE00" + "end";
        try (Writer writer = endpoint.getSendWriter()) {
            writer.write(message.substring(0, WRITER_BUFFER_SIZE));
            writer.write(message.substring(WRITER_BUFFER_SIZE));
        }
        Assert.assertEquals(message, writtenText(endpoint));
    }

    @Test
    public void testWriterSurrogatePairSplitByFlush() throws Exception {
        TestEndpoint endpoint = newEndpoint();
        try (Writer writer = endpoint.getSendWriter()) {
            writer.write("a\uD83D");
            writer.flush();
            writer.write("\uDE00b");
        }
        Assert.assertEquals("a\uD83D\uDE00b", writtenText(endpoint));
    }

    @Test
    public void testWriterUnpairedSurrogateAcrossBuffersFails() throws Exception {
        TestEndpoint endpoint = newEndpoint(newSessionExpectingClose());
        Writer writer = endpoint.getSendWriter();
        char[] prefix = new char[WRITER_BUFFER_SIZE - 1];
        Arrays.fill(prefix, 'a');
        Assert.assertThrows(IllegalArgumentException.class, () -> {
            writer.write(new String(prefix) + "\uD83D");
            writer.write("b");
            writer.close();
        });
        EasyMock.verify(endpoint.getSession());
    }

    @Test
    public void testWriterTrailingHighSurrogateFails() throws Exception {
        TestEndpoint endpoint = newEndpoint();
        Writer writer = endpoint.getSendWriter();
        writer.write("a\uD83D");
        Assert.assertThrows(IllegalArgumentException.class, writer::close);
    }

    /*
     * Nothing is sent, not even an empty frame, if all that the writer has is a high surrogate that is waiting for its
     * low surrogate.
     */
    @Test
    public void testWriterLoneHighSurrogateFlushSendsNothing() throws Exception {
        TestEndpoint endpoint = newEndpoint();
        try (Writer writer = endpoint.getSendWriter()) {
            writer.write("\uD83D");
            writer.flush();
            writer.flush();
            Assert.assertEquals(0, endpoint.written.size());
            writer.write("\uDE00");
        }
        Assert.assertEquals(1, endpoint.written.size());
        Assert.assertEquals("\uD83D\uDE00", writtenText(endpoint));
    }

    /*
     * The send timeout applies from the first write to the connection. A flush that only holds a high surrogate back
     * writes nothing so it must not start the timeout.
     */
    @Test
    public void testWriterLoneHighSurrogateFlushDoesNotStartTimeout() throws Exception {
        TestEndpoint endpoint = newEndpoint();
        long earliestSend;
        try (Writer writer = endpoint.getSendWriter()) {
            writer.write("\uD83D");
            writer.flush();
            // Ensure the clock has moved on
            Thread.sleep(10);
            earliestSend = System.nanoTime();
            writer.write("\uDE00");
        }
        Assert.assertEquals(1, endpoint.written.size());
        long timeout = TimeUnit.MILLISECONDS.toNanos(Constants.DEFAULT_BLOCKING_SEND_TIMEOUT);
        Assert.assertTrue(endpoint.writeTimeoutExpiry - earliestSend - timeout >= 0);
    }

    /*
     * If a write fails before anything has been sent, closing the writer must not send what the writer was able to
     * encode as if that was the complete message.
     */
    @Test
    public void testWriterCloseAfterFailedFlushSendsNothing() throws Exception {
        TestEndpoint endpoint = newEndpoint();
        Writer writer = endpoint.getSendWriter();
        writer.write("ab" + MALFORMED + "cd");
        Assert.assertThrows(IllegalArgumentException.class, writer::flush);
        // The message can't be completed
        Assert.assertThrows(IOException.class, () -> writer.write("ef"));
        Assert.assertThrows(IOException.class, writer::flush);
        writer.close();
        Assert.assertEquals(0, endpoint.written.size());
        // The endpoint must be usable again
        endpoint.sendString("ok");
        Assert.assertEquals(1, endpoint.written.size());
    }

    /*
     * As above, but the write fails when the writer's buffer is full and the writer is closed by try-with-resources.
     */
    @Test
    public void testWriterCloseAfterFailedWriteSendsNothing() throws Exception {
        TestEndpoint endpoint = newEndpoint();
        // More than fits in the writer's buffer
        char[] text = new char[WRITER_BUFFER_SIZE + 1];
        Arrays.fill(text, 'a');
        text[10] = MALFORMED.charAt(0);
        Assert.assertThrows(IllegalArgumentException.class, () -> {
            try (Writer writer = endpoint.getSendWriter()) {
                writer.write(text);
            }
        });
        Assert.assertEquals(0, endpoint.written.size());
        // The endpoint must be usable again
        endpoint.sendString("ok");
        Assert.assertEquals(1, endpoint.written.size());
    }

    /*
     * If a write fails after part of the message has been sent, the session is closed and the end point's close
     * handling is called before the write returns. An end point that closes its writer there must not trigger a
     * further attempt to send.
     */
    @Test
    public void testWriterClosedInOnCloseAfterFailedWrite() throws Exception {
        WireEndpoint endpoint = new WireEndpoint();
        endpoint.setTransformation(new PassthroughTransformation());
        AtomicReference<Writer> writerRef = new AtomicReference<>();
        AtomicReference<Throwable> writerCloseFailure = new AtomicReference<>();
        RecordingLocalEndpoint local = new RecordingLocalEndpoint() {
            @Override
            public void onClose(Session session, CloseReason closeReason) {
                super.onClose(session, closeReason);
                try {
                    writerRef.get().close();
                } catch (Throwable t) {
                    writerCloseFailure.set(t);
                }
            }
        };
        WsSession session = newRealSession(endpoint, local);

        Writer writer = endpoint.getSendWriter();
        writerRef.set(writer);
        char[] prefix = new char[WRITER_BUFFER_SIZE - 1];
        Arrays.fill(prefix, 'a');
        // Fills the writer's buffer. The high surrogate is held back when the buffer is flushed by the next write.
        writer.write(new String(prefix) + "\uD83D");
        writer.write("b");
        int sent = endpoint.wire.size();
        Assert.assertTrue(sent > WRITER_BUFFER_SIZE - 1);
        // The surrogate is not followed by a low surrogate
        Assert.assertThrows(IllegalArgumentException.class, writer::flush);

        Assert.assertFalse(session.isOpen());
        Assert.assertEquals(1, local.closeCount);
        Assert.assertNull(writerCloseFailure.get());
        Assert.assertEquals(0, local.errorCount);
        // Closing the writer again is a NO-OP
        writer.close();
        // Only the close frame follows what had been sent of the message
        byte[] wire = endpoint.wire.toByteArray();
        Assert.assertEquals((byte) 0x88, wire[sent]);
        Assert.assertEquals(wire.length - sent - 2, wire[sent + 1]);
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

    @Test
    public void testFailedFirstPartialFragmentRestoresEndpoint() throws Exception {
        TestEndpoint endpoint = newEndpoint();
        // Nothing of the message was started so an ordinary send must be possible afterwards
        Assert.assertThrows(IllegalArgumentException.class, () -> endpoint.sendPartialString(MALFORMED, false));
        Assert.assertTrue(endpoint.written.isEmpty());
        endpoint.sendString("ok");
        Assert.assertEquals(1, endpoint.written.size());
    }

    @Test
    public void testFailedLaterPartialFragmentClosesSession() throws Exception {
        TestEndpoint endpoint = newEndpoint(newSessionExpectingClose());
        endpoint.sendPartialString("first", false);
        Assert.assertThrows(IllegalArgumentException.class, () -> endpoint.sendPartialString(MALFORMED, false));
        EasyMock.verify(endpoint.getSession());
    }

    @Test
    public void testBlockingDeflateBufferedChunkFailureClosesSession() throws Exception {
        TestEndpoint endpoint = newEndpoint(newSessionExpectingClose());
        endpoint.setTransformation(newDeflate());
        char[] big = new char[16 * 1024];
        Arrays.fill(big, 'a');
        big[12000] = '\uD800';
        // PerMessageDeflate buffers the first chunk without writing a frame, so nothing is on the wire but the
        // compression state holds the chunk. Restoring the endpoint would prepend it to the next message.
        Assert.assertThrows(IllegalArgumentException.class, () -> endpoint.sendString(new String(big)));
        Assert.assertTrue(endpoint.written.isEmpty());
        EasyMock.verify(endpoint.getSession());
        Assert.assertThrows(IllegalStateException.class, () -> endpoint.sendString("ok"));
    }

    @Test
    public void testAsyncDeflateBufferedChunkFailureClosesSession() throws Exception {
        TestEndpoint endpoint = newEndpoint(newSessionExpectingClose());
        endpoint.setTransformation(newDeflate());
        char[] big = new char[16 * 1024];
        Arrays.fill(big, 'a');
        big[12000] = '\uD800';
        RecordingHandler handler = new RecordingHandler();
        endpoint.sendStringByCompletion(new String(big), handler);
        Assert.assertEquals(1, handler.results.size());
        Assert.assertFalse(handler.results.get(0).isOK());
        Assert.assertTrue(endpoint.written.isEmpty());
        EasyMock.verify(endpoint.getSession());
        Assert.assertThrows(IllegalStateException.class, () -> endpoint.sendString("ok"));
    }

    @Test
    public void testSendBytesTransformationFailureClosesSession() throws Exception {
        TestEndpoint endpoint = newEndpoint(newSessionExpectingClose());
        endpoint.setTransformation(new FailingTransformation());
        // Before the fix the state machine remained in BINARY_FULL_WRITING
        Assert.assertThrows(IllegalStateException.class,
                () -> endpoint.sendBytes(ByteBuffer.wrap(new byte[] { 1 })));
        EasyMock.verify(endpoint.getSession());
    }

    @Test
    public void testSendPartialBytesTransformationFailureClosesSession() throws Exception {
        TestEndpoint endpoint = newEndpoint(newSessionExpectingClose());
        endpoint.setTransformation(new FailingTransformation());
        Assert.assertThrows(IllegalStateException.class,
                () -> endpoint.sendPartialBytes(ByteBuffer.wrap(new byte[] { 1 }), false));
        EasyMock.verify(endpoint.getSession());
    }

    @Test
    public void testSendObjectThrowingHandlerNotNotifiedTwice() throws Exception {
        TestEndpoint endpoint = newEndpoint();
        endpoint.setEncoders(ClientEndpointConfig.Builder.create()
                .encoders(Collections.singletonList(MalformedTextEncoder.class)).build());
        CountingThrowingHandler handler = new CountingThrowingHandler();
        // The encoder produces text that cannot be encoded as UTF-8. The failure is reported to the handler, which
        // throws. The handler must not be called again with the exception it threw.
        try {
            endpoint.sendObjectByCompletion(new MalformedTextObject(), handler);
            Assert.fail("Expected the handler's exception");
        } catch (RuntimeException re) {
            Assert.assertSame(handler.exception, re);
        }
        Assert.assertEquals(1, handler.count);
        // The endpoint is still usable
        endpoint.sendString("ok");
        Assert.assertEquals(1, endpoint.written.size());
    }

    @Test
    public void testAsyncSendBytesTransformationFailureNotifiesHandler() throws Exception {
        TestEndpoint endpoint = newEndpoint(newSessionExpectingClose());
        endpoint.setTransformation(new FailingTransformation());
        RecordingHandler handler = new RecordingHandler();
        // The failure must be reported through the handler, once, and not thrown at the caller
        endpoint.sendBytesByCompletion(ByteBuffer.wrap(new byte[] { 1 }), handler);
        Assert.assertEquals(1, handler.results.size());
        Assert.assertTrue(handler.results.get(0).getException() instanceof IllegalStateException);
        EasyMock.verify(endpoint.getSession());
    }

    @Test
    public void testSendObjectBinaryEncoderTransformationFailureNotifiesHandlerOnce() throws Exception {
        TestEndpoint endpoint = newEndpoint(newSessionExpectingClose());
        endpoint.setTransformation(new FailingTransformation());
        endpoint.setEncoders(ClientEndpointConfig.Builder.create()
                .encoders(Collections.singletonList(BinaryObjectEncoder.class)).build());
        RecordingHandler handler = new RecordingHandler();
        endpoint.sendObjectByCompletion(new BinaryObject(), handler);
        Assert.assertEquals(1, handler.results.size());
        Assert.assertFalse(handler.results.get(0).isOK());
        EasyMock.verify(endpoint.getSession());
    }

    @Test
    public void testAsyncIntermediateFrameFailureIsReported() throws Exception {
        // Incompressible data so that the compressed message is split across several frames
        byte[] data = new byte[20000];
        new Random(1).nextBytes(data);

        // Check the message is split across several frames when nothing fails
        TestEndpoint reference = newEndpoint();
        reference.setTransformation(newDeflate());
        reference.sendBytesByCompletion(ByteBuffer.wrap(data.clone()), new RecordingHandler());
        Assert.assertTrue("The message was not split across frames", reference.written.size() > 1);

        TestEndpoint endpoint = newEndpoint(newSessionExpectingClose());
        endpoint.setTransformation(newDeflate());
        // The first frame of the compressed message fails
        endpoint.failWriteNumber = 1;
        RecordingHandler handler = new RecordingHandler();
        endpoint.sendBytesByCompletion(ByteBuffer.wrap(data), handler);
        // The failure must be reported at once, without writing the remaining frames. Reporting it must not depend on
        // those writes completing and a successful final frame must not turn it into a success.
        Assert.assertEquals(1, endpoint.written.size());
        Assert.assertEquals(1, handler.results.size());
        Assert.assertFalse(handler.results.get(0).isOK());
        EasyMock.verify(endpoint.getSession());
    }

    @Test
    public void testSendObjectOnBusyEndpointNotifiesHandlerOnce() throws Exception {
        TestEndpoint endpoint = newEndpoint();
        endpoint.setEncoders(ClientEndpointConfig.Builder.create()
                .encoders(Collections.singletonList(BinaryObjectEncoder.class)).build());
        // A partial message is in progress so another message can't be started
        endpoint.sendPartialString("first", false);
        RecordingHandler handler = new RecordingHandler();
        // The failure to start the send must be reported through the handler and not thrown at the caller
        endpoint.sendObjectByCompletion(new BinaryObject(), handler);
        Assert.assertEquals(1, handler.results.size());
        Assert.assertTrue(handler.results.get(0).getException() instanceof IllegalStateException);
        // The partial message is not affected
        endpoint.sendPartialString("last", true);
    }

    @Test
    public void testFailedBatchedWriteNotResentOnClose() throws Exception {
        WireEndpoint endpoint = new WireEndpoint();
        endpoint.setTransformation(new PassthroughTransformation());
        RecordingLocalEndpoint local = new RecordingLocalEndpoint();
        WsSession session = newRealSession(endpoint, local);
        endpoint.setSession(session);

        endpoint.setBatchingAllowed(true);
        RecordingHandler handler = new RecordingHandler();
        // A seven byte frame that is batched rather than written
        endpoint.sendBytesByCompletion(ByteBuffer.wrap(new byte[] { 1, 2, 3, 4, 5 }), handler);
        Assert.assertEquals(1, handler.results.size());
        Assert.assertTrue(handler.results.get(0).isOK());
        Assert.assertEquals(0, endpoint.wire.size());

        // The next message fills the buffer. The write of the buffer fails after the first frame has been written.
        endpoint.failWriteNumber = 1;
        endpoint.failAfterBytes = 7;
        endpoint.sendBytesByCompletion(ByteBuffer.wrap(new byte[9000]), handler);
        Assert.assertEquals(2, handler.results.size());
        Assert.assertFalse(handler.results.get(1).isOK());
        assertClosedOnce(session, local, endpoint);

        // The first frame must not have been written a second time when the session was closed
        Assert.assertArrayEquals(new byte[] { (byte) 0x82, 5, 1, 2, 3, 4, 5 }, endpoint.wire.toByteArray());
    }

    /*
     * A control frame is not held back by batching. It is written at once, after any batched messages.
     */
    @Test
    public void testBatchingDoesNotDelayPong() throws Exception {
        doTestBatchingDoesNotDelayControlFrame(false, false);
    }

    @Test
    public void testBatchingDoesNotDelayPing() throws Exception {
        doTestBatchingDoesNotDelayControlFrame(true, false);
    }

    @Test
    public void testBatchingDoesNotDelayPongMasked() throws Exception {
        doTestBatchingDoesNotDelayControlFrame(false, true);
    }

    @Test
    public void testBatchingDoesNotDelayPingMasked() throws Exception {
        doTestBatchingDoesNotDelayControlFrame(true, true);
    }

    private void doTestBatchingDoesNotDelayControlFrame(boolean ping, boolean masked) throws Exception {
        WireEndpoint endpoint = new WireEndpoint();
        endpoint.masked = masked;
        endpoint.setTransformation(new PassthroughTransformation());
        endpoint.setSession(newSession());
        endpoint.setBatchingAllowed(true);

        // With nothing batched
        sendControl(endpoint, ping);
        Assert.assertArrayEquals(new byte[] { (byte) (ping ? 0x89 : 0x8A), 2, 'h', 'i' }, unmask(endpoint, masked));

        // With a batched message, which has to be written first
        endpoint.wire.reset();
        endpoint.sendBytes(ByteBuffer.wrap(new byte[] { 1, 2, 3 }));
        Assert.assertEquals(0, endpoint.wire.size());
        sendControl(endpoint, ping);
        Assert.assertArrayEquals(new byte[] { (byte) 0x82, 3, 1, 2, 3, (byte) (ping ? 0x89 : 0x8A), 2, 'h', 'i' },
                unmask(endpoint, masked));

        // Data messages are still batched and nothing is written twice
        endpoint.wire.reset();
        endpoint.sendBytes(ByteBuffer.wrap(new byte[] { 4, 5 }));
        Assert.assertEquals(0, endpoint.wire.size());
        endpoint.flushBatch();
        Assert.assertArrayEquals(new byte[] { (byte) 0x82, 2, 4, 5 }, unmask(endpoint, masked));
    }

    private static void sendControl(WireEndpoint endpoint, boolean ping) throws IOException {
        ByteBuffer data = ByteBuffer.wrap(new byte[] { 'h', 'i' });
        if (ping) {
            endpoint.sendPing(data);
        } else {
            endpoint.sendPong(data);
        }
    }

    /*
     * Returns the frames written with the mask bit, the masking key and the masking removed. Only for frames with a
     * payload of less than 126 bytes.
     */
    private static byte[] unmask(WireEndpoint endpoint, boolean masked) {
        byte[] wire = endpoint.wire.toByteArray();
        if (!masked) {
            return wire;
        }
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        int pos = 0;
        while (pos < wire.length) {
            Assert.assertEquals(0x80, wire[pos + 1] & 0x80);
            int length = wire[pos + 1] & 0x7F;
            result.write(wire[pos]);
            result.write(length);
            for (int i = 0; i < length; i++) {
                result.write(wire[pos + 6 + i] ^ wire[pos + 2 + i % 4]);
            }
            pos += 6 + length;
        }
        return result.toByteArray();
    }

    /*
     * A write that fails part way through a frame must not be followed by a close frame. The remote endpoint would read
     * the start of the close frame as the rest of the incomplete frame.
     */
    @Test
    public void testAsyncFailedPartialFrameNotFollowedByCloseFrame() throws Exception {
        doTestFailedPartialFrameNotFollowedByCloseFrame(true);
    }

    @Test
    public void testBlockingFailedPartialFrameNotFollowedByCloseFrame() throws Exception {
        doTestFailedPartialFrameNotFollowedByCloseFrame(false);
    }

    private void doTestFailedPartialFrameNotFollowedByCloseFrame(boolean async) throws Exception {
        WireEndpoint endpoint = new WireEndpoint();
        endpoint.setTransformation(new PassthroughTransformation());
        RecordingLocalEndpoint local = new RecordingLocalEndpoint();
        WsSession session = newRealSession(endpoint, local);
        endpoint.setSession(session);

        // The write fails after the two byte header and four of the eight payload bytes
        endpoint.failWriteNumber = 1;
        endpoint.failAfterBytes = 6;
        ByteBuffer data = ByteBuffer.wrap(new byte[] { 1, 2, 3, 4, 5, 6, 7, 8 });
        if (async) {
            RecordingHandler handler = new RecordingHandler();
            endpoint.sendBytesByCompletion(data, handler);
            Assert.assertEquals(1, handler.results.size());
            Assert.assertFalse(handler.results.get(0).isOK());
        } else {
            try {
                endpoint.sendBytes(data);
                Assert.fail("The send should have failed");
            } catch (IOException ioe) {
                // Expected
            }
        }
        assertClosedOnce(session, local, endpoint);

        Assert.assertArrayEquals(new byte[] { (byte) 0x82, 8, 1, 2, 3, 4 }, endpoint.wire.toByteArray());
    }

    /*
     * The close of the session after a failed write has to be completed even if the end point's error handling throws
     * an exception.
     */
    @Test
    public void testFailedWriteClosesSessionWhenOnErrorThrows() throws Exception {
        WireEndpoint endpoint = new WireEndpoint();
        endpoint.setTransformation(new PassthroughTransformation());
        RecordingLocalEndpoint local = new RecordingLocalEndpoint();
        local.throwOnError = true;
        WsSession session = newRealSession(endpoint, local);

        endpoint.failWriteNumber = 1;
        endpoint.failAfterBytes = 6;
        RecordingHandler handler = new RecordingHandler();
        try {
            endpoint.sendBytesByCompletion(ByteBuffer.wrap(new byte[] { 1, 2, 3, 4, 5, 6, 7, 8 }), handler);
            Assert.fail("The exception thrown by the error handling should have been thrown");
        } catch (IllegalStateException ise) {
            // Expected
        }
        Assert.assertEquals(1, handler.results.size());
        Assert.assertFalse(handler.results.get(0).isOK());
        assertClosedOnce(session, local, endpoint);
        Assert.assertArrayEquals(new byte[] { (byte) 0x82, 8, 1, 2, 3, 4 }, endpoint.wire.toByteArray());
    }

    /*
     * As above, but the remote end point closes the session before the failed write closes it.
     */
    @Test
    public void testPeerCloseAfterFailedWriteWhenOnErrorThrows() throws Exception {
        WireEndpoint endpoint = new WireEndpoint();
        endpoint.setTransformation(new PassthroughTransformation());
        RecordingLocalEndpoint local = new RecordingLocalEndpoint();
        local.throwOnError = true;
        WsSession session = newRealSession(endpoint, local);

        endpoint.failWriteNumber = 1;
        endpoint.failAfterBytes = 6;
        try {
            endpoint.sendBytesByCompletion(ByteBuffer.wrap(new byte[] { 1, 2, 3, 4, 5, 6, 7, 8 }),
                    result -> session.onClose(new CloseReason(CloseReason.CloseCodes.NORMAL_CLOSURE, "")));
            Assert.fail("The exception thrown by the error handling should have been thrown");
        } catch (IllegalStateException ise) {
            // Expected
        }
        assertClosedOnce(session, local, endpoint);
        Assert.assertArrayEquals(new byte[] { (byte) 0x82, 8, 1, 2, 3, 4 }, endpoint.wire.toByteArray());
    }

    /*
     * A write that fails while the batched messages are flushed as the session is closed must be reported once and must
     * not be followed by a close frame. There is then no closing handshake to wait for.
     */
    @Test
    public void testFailedFlushOnCloseNotFollowedByCloseFrame() throws Exception {
        doTestFailedFlushOnCloseNotFollowedByCloseFrame(false);
    }

    @Test
    public void testFailedFlushOnCloseWhenOnErrorThrows() throws Exception {
        doTestFailedFlushOnCloseNotFollowedByCloseFrame(true);
    }

    private void doTestFailedFlushOnCloseNotFollowedByCloseFrame(boolean throwOnError) throws Exception {
        WireEndpoint endpoint = new WireEndpoint();
        endpoint.setTransformation(new PassthroughTransformation());
        RecordingLocalEndpoint local = new RecordingLocalEndpoint();
        local.throwOnError = throwOnError;
        WsSession session = newRealSession(endpoint, local);

        endpoint.setBatchingAllowed(true);
        RecordingHandler handler = new RecordingHandler();
        endpoint.sendBytesByCompletion(ByteBuffer.wrap(new byte[] { 1, 2, 3, 4, 5 }), handler);
        Assert.assertTrue(handler.results.get(0).isOK());
        Assert.assertEquals(0, endpoint.wire.size());

        // The flush fails after three of the seven bytes of the batched frame
        endpoint.failWriteNumber = 1;
        endpoint.failAfterBytes = 3;
        try {
            session.close();
            Assert.assertFalse(throwOnError);
        } catch (IllegalStateException ise) {
            Assert.assertTrue(throwOnError);
        }
        assertClosedOnce(session, local, endpoint);
        Assert.assertArrayEquals(new byte[] { (byte) 0x82, 5, 1 }, endpoint.wire.toByteArray());
    }

    /*
     * If the close frame can't be written, the connection is closed once.
     */
    @Test
    public void testFailedCloseFrameLocalClose() throws Exception {
        doTestFailedCloseFrameClosesConnectionOnce(true, false);
    }

    @Test
    public void testFailedCloseFrameLocalCloseWhenOnErrorThrows() throws Exception {
        doTestFailedCloseFrameClosesConnectionOnce(true, true);
    }

    @Test
    public void testFailedCloseFrameRemoteClose() throws Exception {
        doTestFailedCloseFrameClosesConnectionOnce(false, false);
    }

    @Test
    public void testFailedCloseFrameRemoteCloseWhenOnErrorThrows() throws Exception {
        doTestFailedCloseFrameClosesConnectionOnce(false, true);
    }

    private void doTestFailedCloseFrameClosesConnectionOnce(boolean local, boolean throwOnError) throws Exception {
        WireEndpoint endpoint = new WireEndpoint();
        endpoint.setTransformation(new PassthroughTransformation());
        RecordingLocalEndpoint localEndpoint = new RecordingLocalEndpoint();
        localEndpoint.throwOnError = throwOnError;
        WsSession session = newRealSession(endpoint, localEndpoint);

        // The write of the close frame fails
        endpoint.failWriteNumber = 1;
        try {
            if (local) {
                session.close();
            } else {
                session.onClose(new CloseReason(CloseReason.CloseCodes.NORMAL_CLOSURE, ""));
            }
            Assert.assertFalse(throwOnError);
        } catch (IllegalStateException ise) {
            Assert.assertTrue(throwOnError);
        }
        assertClosedOnce(session, localEndpoint, endpoint);
    }

    /*
     * A failure to write the close frame is not reported to the end point's error handling when the session is closed
     * abnormally. That depends on the value of the close code as an application may use its own CloseCode
     * implementation.
     */
    @Test
    public void testFailedCloseFrameClosedAbnormally() throws Exception {
        doTestFailedCloseFrameClosedAbnormally(CloseReason.CloseCodes.CLOSED_ABNORMALLY);
    }

    @Test
    public void testFailedCloseFrameCustomClosedAbnormally() throws Exception {
        doTestFailedCloseFrameClosedAbnormally(() -> 1006);
    }

    private void doTestFailedCloseFrameClosedAbnormally(CloseReason.CloseCode closeCode) throws Exception {
        WireEndpoint endpoint = new WireEndpoint();
        endpoint.setTransformation(new PassthroughTransformation());
        RecordingLocalEndpoint localEndpoint = new RecordingLocalEndpoint();
        WsSession session = newRealSession(endpoint, localEndpoint);

        // The write of the close frame fails
        endpoint.failWriteNumber = 1;
        session.close(new CloseReason(closeCode, ""));

        assertClosedWithoutError(session, localEndpoint, endpoint);
    }

    /*
     * As above, but a write has already failed when the session is closed so there is no attempt to write the close
     * frame.
     */
    @Test
    public void testCloseAfterFailedWriteClosedAbnormally() throws Exception {
        doTestCloseAfterFailedWriteClosedAbnormally(CloseReason.CloseCodes.CLOSED_ABNORMALLY);
    }

    @Test
    public void testCloseAfterFailedWriteCustomClosedAbnormally() throws Exception {
        doTestCloseAfterFailedWriteClosedAbnormally(() -> 1006);
    }

    private void doTestCloseAfterFailedWriteClosedAbnormally(CloseReason.CloseCode closeCode) throws Exception {
        WireEndpoint endpoint = new WireEndpoint();
        endpoint.setTransformation(new PassthroughTransformation());
        RecordingLocalEndpoint localEndpoint = new RecordingLocalEndpoint();
        WsSession session = newRealSession(endpoint, localEndpoint);

        // The application closes the session when it is told that the write failed
        endpoint.failWriteNumber = 1;
        endpoint.failAfterBytes = 6;
        endpoint.sendBytesByCompletion(ByteBuffer.wrap(new byte[] { 1, 2, 3, 4, 5, 6, 7, 8 }), result -> {
            try {
                session.close(new CloseReason(closeCode, ""));
            } catch (IOException ioe) {
                throw new IllegalStateException(ioe);
            }
        });

        assertClosedWithoutError(session, localEndpoint, endpoint);
        // No close frame after the incomplete frame
        Assert.assertArrayEquals(new byte[] { (byte) 0x82, 8, 1, 2, 3, 4 }, endpoint.wire.toByteArray());
    }

    private static void assertClosedWithoutError(WsSession session, RecordingLocalEndpoint local,
            TestEndpoint endpoint) {
        Assert.assertFalse(session.isOpen());
        Assert.assertEquals(0, local.errorCount);
        Assert.assertEquals(1, local.closeCount);
        Assert.assertEquals(1, endpoint.closeCount);
    }

    /*
     * On the server a failed write closes the end point directly while the session is closed, on another thread, when
     * the failure is reported. The encoders must only be destroyed once.
     */
    @Test
    public void testConcurrentCloseDestroysEncodersOnce() throws Exception {
        BlockingDestroyEncoder.destroyCount.set(0);
        BlockingDestroyEncoder.destroyStarted = new CountDownLatch(1);
        BlockingDestroyEncoder.destroyRelease = new CountDownLatch(1);

        WireEndpoint endpoint = new WireEndpoint();
        endpoint.setTransformation(new PassthroughTransformation());
        newRealSession(endpoint, new RecordingLocalEndpoint(), new WsWebSocketContainer(),
                BlockingDestroyEncoder.class);

        Thread t = new Thread(endpoint::close);
        t.start();
        Assert.assertTrue(BlockingDestroyEncoder.destroyStarted.await(10, TimeUnit.SECONDS));
        // The other thread is part way through destroying the encoders
        endpoint.close();
        BlockingDestroyEncoder.destroyRelease.countDown();
        t.join(10000);

        Assert.assertEquals(1, BlockingDestroyEncoder.destroyCount.get());
        Assert.assertEquals(1, endpoint.closeCount);
    }

    /*
     * An encoder that fails to clean up must not prevent the connection being closed or the session unregistered.
     */
    @Test
    public void testThrowingEncoderDestroyDoesNotPreventClose() throws Exception {
        WireEndpoint endpoint = new WireEndpoint();
        endpoint.setTransformation(new PassthroughTransformation());
        RecordingLocalEndpoint local = new RecordingLocalEndpoint();
        CountingContainer container = new CountingContainer();
        WsSession session = newRealSession(endpoint, local, container, ThrowingDestroyEncoder.class);

        // The write of the close frame fails
        endpoint.failWriteNumber = 1;
        session.close();

        assertClosedOnce(session, local, endpoint);
        Assert.assertEquals(1, container.unregisterCount);
    }

    /*
     * An instance manager that fails to destroy one encoder must not prevent the clean-up of the remaining encoders.
     */
    @Test
    public void testThrowingInstanceManagerDoesNotPreventEncoderCleanup() throws Exception {
        RecordingEncoder.destroyed.clear();
        List<Object> destroyedInstances = new ArrayList<>();
        InstanceManager instanceManager = new SimpleInstanceManager() {
            @Override
            public void destroyInstance(Object o) {
                destroyedInstances.add(o);
                if (o instanceof Encoder) {
                    throw new IllegalStateException("Instance manager failure");
                }
            }
        };
        WsWebSocketContainer container = new WsWebSocketContainer();
        container.setInstanceManager(instanceManager);

        WireEndpoint endpoint = new WireEndpoint();
        endpoint.setTransformation(new PassthroughTransformation());
        RecordingLocalEndpoint local = new RecordingLocalEndpoint();
        WsSession session = newRealSession(endpoint, local, container,
                Arrays.asList(RecordingEncoder.First.class, RecordingEncoder.Second.class));

        // Close the connection without waiting for the closing handshake
        CloseReason cr = new CloseReason(CloseReason.CloseCodes.GOING_AWAY, "");
        session.doClose(cr, cr, true);

        // Both encoders are destroyed and both are passed to the instance manager, as is the end point
        Assert.assertEquals(Arrays.asList(RecordingEncoder.First.class, RecordingEncoder.Second.class),
                RecordingEncoder.destroyed);
        Assert.assertEquals(3, destroyedInstances.size());
        Assert.assertEquals(1, endpoint.closeCount);
    }

    /*
     * The close has to be completed even if both the end point's close handling and its error handling throw.
     */
    @Test
    public void testCloseCompletedWhenOnCloseAndOnErrorThrow() throws Exception {
        WireEndpoint endpoint = new WireEndpoint();
        endpoint.setTransformation(new PassthroughTransformation());
        RecordingLocalEndpoint local = new RecordingLocalEndpoint();
        local.throwOnClose = true;
        local.throwOnError = true;
        WsSession session = newRealSession(endpoint, local);

        CloseReason cr = new CloseReason(CloseReason.CloseCodes.GOING_AWAY, "");
        try {
            session.doClose(cr, cr, true);
            Assert.fail("The exception thrown by the error handling should have been thrown");
        } catch (IllegalStateException ise) {
            // Expected
        }
        assertClosedOnce(session, local, endpoint);
    }

    /*
     * A write that times out may still be outstanding and still be using the buffer it was given. Closing the session
     * must not change that buffer.
     */
    @Test
    public void testFailedWriteBufferNotReusedOnClose() throws Exception {
        WireEndpoint endpoint = new WireEndpoint();
        // Masked frames are written via the output buffer
        endpoint.masked = true;
        endpoint.setTransformation(new PassthroughTransformation());
        RecordingLocalEndpoint local = new RecordingLocalEndpoint();
        WsSession session = newRealSession(endpoint, local);
        endpoint.setSession(session);

        // The write fails without any of the two byte header, four byte mask and eight byte payload being written
        endpoint.failWriteNumber = 1;
        endpoint.failAfterBytes = 0;
        RecordingHandler handler = new RecordingHandler();
        endpoint.sendBytesByCompletion(ByteBuffer.wrap(new byte[] { 1, 2, 3, 4, 5, 6, 7, 8 }), handler);
        Assert.assertEquals(1, handler.results.size());
        Assert.assertFalse(handler.results.get(0).isOK());
        assertClosedOnce(session, local, endpoint);

        Assert.assertEquals(1, endpoint.writeCount);
        Assert.assertEquals(0, endpoint.failedBuffer.position());
        Assert.assertEquals(14, endpoint.failedBuffer.remaining());
        Assert.assertEquals(0, endpoint.wire.size());
    }

    private static String writtenText(TestEndpoint endpoint) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] bytes : endpoint.written) {
            out.write(bytes, 0, bytes.length);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    @Test
    public void testAsyncSendBytesWithDeflateConsumesBuffer() throws Exception {
        TestEndpoint endpoint = newDeflateEndpoint();
        RecordingHandler handler = new RecordingHandler();
        ByteBuffer data = newPayload();
        endpoint.sendBytesByCompletion(data, handler);
        Assert.assertTrue(handler.results.get(0).isOK());
        Assert.assertEquals(4, data.limit());
        Assert.assertEquals(4, data.position());
    }

    @Test
    public void testAsyncSendConsumedBufferWithDeflate() throws Exception {
        TestEndpoint endpoint = newDeflateEndpoint();
        RecordingHandler handler = new RecordingHandler();
        endpoint.sendBytesByCompletion(newPayload(), handler);
        ByteBuffer data = newPayload();
        data.position(data.limit());
        endpoint.sendBytesByCompletion(data, handler);
        Assert.assertTrue(handler.results.get(1).isOK());
        // Nothing remains to be sent so an empty message is expected
        Assert.assertEquals(2, endpoint.written.size());
        Assert.assertEquals(0, endpoint.written.get(1).length);
    }

    @Test
    public void testAsyncResendBytesWithDeflate() throws Exception {
        TestEndpoint endpoint = newDeflateEndpoint();
        RecordingHandler handler = new RecordingHandler();
        ByteBuffer data = newPayload();
        endpoint.sendBytesByCompletion(data, handler);
        endpoint.sendBytesByCompletion(data, handler);
        Assert.assertTrue(handler.results.get(1).isOK());
        // The first send consumed the buffer so the second send is empty
        Assert.assertEquals(2, endpoint.written.size());
        Assert.assertEquals(0, endpoint.written.get(1).length);
    }

    /*
     * Once a send has completed successfully, the limit of the buffer passed to the send is unchanged and its position
     * is equal to its limit. The WebSocket API implemented by this version of Tomcat does not define the state of the
     * buffer but later versions of the API require this. The blocking sends used to reset the buffer so that its
     * position was zero and its limit was its capacity.
     */
    @Test
    public void testSendBytesConsumesBuffer() throws Exception {
        doTestSendBytesConsumesBuffer(newEndpoint());
    }

    @Test
    public void testSendBytesWithDeflateConsumesBuffer() throws Exception {
        doTestSendBytesConsumesBuffer(newDeflateEndpoint());
    }

    private void doTestSendBytesConsumesBuffer(TestEndpoint endpoint) throws Exception {
        ByteBuffer data = newPayload();
        endpoint.sendBytes(data);
        assertConsumed(data);
    }

    @Test
    public void testSendPartialBytesConsumesBuffer() throws Exception {
        doTestSendPartialBytesConsumesBuffer(newEndpoint());
    }

    /*
     * With permessage-deflate, a part that is not the last part of the message may be held by the compressor rather
     * than written.
     */
    @Test
    public void testSendPartialBytesWithDeflateConsumesBuffer() throws Exception {
        doTestSendPartialBytesConsumesBuffer(newDeflateEndpoint());
    }

    private void doTestSendPartialBytesConsumesBuffer(TestEndpoint endpoint) throws Exception {
        ByteBuffer first = newPayload();
        endpoint.sendPartialBytes(first, false);
        assertConsumed(first);
        ByteBuffer last = newPayload();
        endpoint.sendPartialBytes(last, true);
        assertConsumed(last);
    }

    @Test
    public void testSendPingConsumesBuffer() throws Exception {
        ByteBuffer data = newPayload();
        newEndpoint().sendPing(data);
        assertConsumed(data);
    }

    @Test
    public void testSendPongConsumesBuffer() throws Exception {
        ByteBuffer data = newPayload();
        newEndpoint().sendPong(data);
        assertConsumed(data);
    }

    /*
     * Control messages are not compressed.
     */
    @Test
    public void testSendPingWithDeflateConsumesBuffer() throws Exception {
        ByteBuffer data = newPayload();
        newDeflateEndpoint().sendPing(data);
        assertConsumed(data);
    }

    @Test
    public void testSendBytesFromOffsetConsumesBuffer() throws Exception {
        TestEndpoint endpoint = newEndpoint();
        byte[] bytes = new byte[32];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) i;
        }
        // A buffer with an array offset of 3, a position of 2 and a limit that is less than the capacity
        ByteBuffer data = ByteBuffer.wrap(bytes, 3, 20).slice();
        data.position(2).limit(6);
        endpoint.sendBytes(data);
        Assert.assertEquals(6, data.limit());
        Assert.assertEquals(6, data.position());
        Assert.assertEquals(20, data.capacity());
        Assert.assertArrayEquals(new byte[] { 5, 6, 7, 8 }, endpoint.written.get(0));
    }

    /*
     * The first send consumes the buffer so sending it again sends an empty message. It used to send every byte up to
     * the capacity of the buffer, including those after the original limit.
     */
    @Test
    public void testResendBytes() throws Exception {
        doTestResendBytes(newEndpoint());
    }

    @Test
    public void testResendBytesWithDeflate() throws Exception {
        doTestResendBytes(newDeflateEndpoint());
    }

    private void doTestResendBytes(TestEndpoint endpoint) throws Exception {
        ByteBuffer data = newPayload();
        endpoint.sendBytes(data);
        endpoint.sendBytes(data);
        Assert.assertEquals(2, endpoint.written.size());
        Assert.assertEquals(0, endpoint.written.get(1).length);
        assertConsumed(data);
    }

    private static void assertConsumed(ByteBuffer data) {
        Assert.assertEquals(4, data.limit());
        Assert.assertEquals(4, data.position());
    }

    private static ByteBuffer newPayload() {
        ByteBuffer data = ByteBuffer.allocate(16);
        data.put(new byte[] { 1, 2, 3, 4 });
        data.flip();
        return data;
    }

    private static TestEndpoint newDeflateEndpoint() {
        TestEndpoint endpoint = newEndpoint();
        endpoint.setTransformation(newDeflate());
        return endpoint;
    }

    private static TestEndpoint newEndpoint() {
        return newEndpoint(newSession());
    }

    /*
     * A real session, so that the tests cover what closing the session does to the connection.
     */
    private static WsSession newRealSession(WsRemoteEndpointImplBase endpoint, Endpoint local) throws Exception {
        return newRealSession(endpoint, local, new WsWebSocketContainer(), Collections.emptyList());
    }

    private static WsSession newRealSession(WsRemoteEndpointImplBase endpoint, Endpoint local,
            WsWebSocketContainer container, Class<? extends Encoder> encoder) throws Exception {
        return newRealSession(endpoint, local, container,
                encoder == null ? Collections.emptyList() : Collections.singletonList(encoder));
    }

    private static WsSession newRealSession(WsRemoteEndpointImplBase endpoint, Endpoint local,
            WsWebSocketContainer container, List<Class<? extends Encoder>> encoders) throws Exception {
        ClientEndpointConfig.Builder builder = ClientEndpointConfig.Builder.create();
        builder.encoders(encoders);
        return new WsSession(new EndpointHolder(local), endpoint, container, Collections.emptyList(), null,
                Collections.emptyMap(), false, builder.build());
    }

    /*
     * The session must be closed, and the connection with it, exactly once. The end point's error handling is told
     * once that the connection failed.
     */
    private static void assertClosedOnce(WsSession session, RecordingLocalEndpoint local, TestEndpoint endpoint) {
        Assert.assertFalse(session.isOpen());
        Assert.assertEquals(1, local.errorCount);
        Assert.assertEquals(1, local.closeCount);
        Assert.assertEquals(1, endpoint.closeCount);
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
        return newSessionExpectingClose(null);
    }

    /*
     * @param closed Counted down when the session is closed. Needed when the send completes on another thread, where
     *                   the handler is notified before the session is closed.
     */
    private static WsSession newSessionExpectingClose(CountDownLatch closed) {
        WsSession session = EasyMock.createNiceMock(WsSession.class);
        EasyMock.expect(session.getUserProperties()).andStubReturn(new HashMap<>());
        session.doClose(EasyMock.anyObject(CloseReason.class), EasyMock.anyObject(CloseReason.class),
                EasyMock.anyBoolean());
        EasyMock.expectLastCall().andAnswer(() -> {
            if (closed != null) {
                closed.countDown();
            }
            return null;
        });
        EasyMock.replay(session);
        return session;
    }

    private static class TestEndpoint extends WsRemoteEndpointImplBase {
        private final List<byte[]> written = new ArrayList<>();
        private final ReentrantLock lock = new ReentrantLock();
        private volatile boolean failWrites = false;
        volatile int failWriteNumber = -1;
        volatile int closeCount = 0;
        private volatile WsSession session;

        @Override
        protected void setSession(WsSession wsSession) {
            super.setSession(wsSession);
            session = wsSession;
        }

        // The base class does not provide access to the session in this version
        WsSession getSession() {
            return session;
        }
        private volatile boolean asyncCompletion = false;
        // The timeout expiry passed to the last write
        volatile long writeTimeoutExpiry;

        @Override
        protected void doWrite(SendHandler handler, boolean blocking, long writeTimeoutExpiry, ByteBuffer... data) {
            // data[0] is the frame header and data[1] the payload (no masking and no batching)
            this.writeTimeoutExpiry = writeTimeoutExpiry;
            // Consume the payload, as the write to the socket does
            ByteBuffer payload = data[1];
            byte[] bytes = new byte[payload.remaining()];
            payload.get(bytes);
            written.add(bytes);
            boolean fail = failWrites || written.size() == failWriteNumber;
            SendResult result = fail
                    ? new SendResult(new IOException("Simulated write failure"))
                    : new SendResult();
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
            closeCount++;
        }

        @Override
        protected ReentrantLock getLock() {
            return lock;
        }
    }

    private static Transformation newDeflate() {
        return PerMessageDeflate.BUILDER.build(Collections.singletonList(Collections.emptyList()), false);
    }

    public static class MalformedTextObject {
    }

    public static class BinaryObject {
    }

    public static class BinaryObjectEncoder implements Encoder.Binary<BinaryObject> {
        @Override
        public ByteBuffer encode(BinaryObject object) {
            return ByteBuffer.wrap(new byte[] { 1 });
        }

        @Override
        public void init(EndpointConfig endpointConfig) {
        }

        @Override
        public void destroy() {
        }
    }

    public static class MalformedTextEncoder implements Encoder.Text<MalformedTextObject> {
        @Override
        public String encode(MalformedTextObject object) {
            return MALFORMED;
        }

        @Override
        public void init(EndpointConfig endpointConfig) {
        }

        @Override
        public void destroy() {
        }
    }

    public static class BlockingDestroyEncoder extends MalformedTextEncoder {
        private static final AtomicInteger destroyCount = new AtomicInteger();
        private static volatile CountDownLatch destroyStarted;
        private static volatile CountDownLatch destroyRelease;

        @Override
        public void destroy() {
            // Only the first call blocks
            if (destroyCount.incrementAndGet() == 1) {
                destroyStarted.countDown();
                try {
                    destroyRelease.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    // Ignore
                }
            }
        }
    }

    public static class RecordingEncoder extends MalformedTextEncoder {
        private static final List<Class<?>> destroyed = new ArrayList<>();

        @Override
        public void destroy() {
            destroyed.add(getClass());
        }

        public static class First extends RecordingEncoder {
        }

        public static class Second extends RecordingEncoder {
        }
    }

    public static class ThrowingDestroyEncoder extends MalformedTextEncoder {
        @Override
        public void destroy() {
            throw new IllegalStateException("Encoder destroy failure");
        }
    }

    private static class CountingContainer extends WsWebSocketContainer {
        private volatile int unregisterCount = 0;

        @Override
        protected void unregisterSession(Object key, WsSession wsSession) {
            unregisterCount++;
            super.unregisterSession(key, wsSession);
        }
    }

    private static class FailingTransformation extends PassthroughTransformation {
        @Override
        public List<MessagePart> sendMessagePart(List<MessagePart> messageParts) {
            throw new IllegalStateException("Simulated transformation failure");
        }
    }

    /*
     * Consumes the buffers it is asked to write, as a real endpoint does, recording the bytes written. Can fail a write
     * after part of it has been written.
     */
    private static class WireEndpoint extends TestEndpoint {
        private final ByteArrayOutputStream wire = new ByteArrayOutputStream();
        private volatile int failAfterBytes = 0;
        private volatile boolean masked = false;
        private int writeCount = 0;
        // The last buffer of the write that failed
        private ByteBuffer failedBuffer;

        @Override
        protected boolean isMasked() {
            return masked;
        }

        @Override
        protected void doWrite(SendHandler handler, boolean blocking, long writeTimeoutExpiry, ByteBuffer... data) {
            writeCount++;
            boolean fail = writeCount == failWriteNumber;
            int limit = fail ? failAfterBytes : Integer.MAX_VALUE;
            for (ByteBuffer buffer : data) {
                while (buffer.hasRemaining() && limit > 0) {
                    wire.write(buffer.get());
                    limit--;
                }
            }
            if (fail) {
                failedBuffer = data[data.length - 1];
            }
            handler.onResult(fail ? new SendResult(new IOException("Simulated write failure")) :
                    new SendResult());
        }
    }

    private static class RecordingLocalEndpoint extends Endpoint {
        private volatile int closeCount = 0;
        private volatile int errorCount = 0;
        private volatile boolean throwOnError = false;
        private volatile boolean throwOnClose = false;

        @Override
        public void onOpen(Session session, EndpointConfig config) {
        }

        @Override
        public void onClose(Session session, CloseReason closeReason) {
            closeCount++;
            if (throwOnClose) {
                throw new IllegalStateException("Close callback failure");
            }
        }

        @Override
        public void onError(Session session, Throwable throwable) {
            errorCount++;
            if (throwOnError) {
                throw new IllegalStateException("Error callback failure");
            }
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
