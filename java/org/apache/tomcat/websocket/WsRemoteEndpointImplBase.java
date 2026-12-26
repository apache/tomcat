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
package org.apache.tomcat.websocket;

import java.io.IOException;
import java.io.OutputStream;
import java.io.Writer;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CoderResult;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Lock;

import javax.naming.NamingException;

import jakarta.websocket.CloseReason;
import jakarta.websocket.CloseReason.CloseCodes;
import jakarta.websocket.DeploymentException;
import jakarta.websocket.EncodeException;
import jakarta.websocket.Encoder;
import jakarta.websocket.EndpointConfig;
import jakarta.websocket.RemoteEndpoint;
import jakarta.websocket.SendHandler;
import jakarta.websocket.SendResult;

import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;
import org.apache.tomcat.InstanceManager;
import org.apache.tomcat.util.ExceptionUtils;
import org.apache.tomcat.util.buf.Utf8Encoder;
import org.apache.tomcat.util.res.StringManager;

/**
 * Base implementation of a WebSocket remote endpoint.
 */
public abstract class WsRemoteEndpointImplBase implements RemoteEndpoint {

    /**
     * String manager for this class.
     */
    protected static final StringManager sm = StringManager.getManager(WsRemoteEndpointImplBase.class);

    protected static final SendResult SENDRESULT_OK = new SendResult();

    /**
     * Default constructor.
     */
    public WsRemoteEndpointImplBase() {
    }

    private final Log log = LogFactory.getLog(WsRemoteEndpointImplBase.class); // must not be static

    private final StateMachine stateMachine = new StateMachine();

    private final IntermediateMessageHandler intermediateMessageHandler = new IntermediateMessageHandler(this);

    private Transformation transformation = null;
    /**
     * Semaphore to ensure only one message part is being processed at a time.
     */
    protected final Semaphore messagePartInProgress = new Semaphore(1);
    private final Queue<MessagePart> messagePartQueue = new ArrayDeque<>();
    private final Object messagePartLock = new Object();

    // State
    private volatile boolean closed = false;
    private boolean fragmented = false;
    /*
     * Set when a part of a data message has been passed to the transformations and the final part of that message has
     * not yet been sent. A transformation may buffer a part without writing anything (PerMessageDeflate does) so
     * fragmented, which tracks the wire, is not updated in that case. This is what determines whether a failed send
     * can be recovered from.
     */
    private volatile boolean messageInProgress = false;
    private final AtomicBoolean endpointClosed = new AtomicBoolean();
    // Set when a write to the connection has failed, after which nothing more can be written to it
    private volatile Throwable writeFailure = null;
    private boolean nextFragmented = false;
    private boolean text = false;
    private boolean nextText = false;

    // Max size of WebSocket header is 14 bytes
    private final ByteBuffer headerBuffer = ByteBuffer.allocate(14);
    private final ByteBuffer outputBuffer = ByteBuffer.allocate(Constants.DEFAULT_BUFFER_SIZE);
    private final CharsetEncoder encoder = new Utf8Encoder();
    private final ByteBuffer encoderBuffer = ByteBuffer.allocate(Constants.DEFAULT_BUFFER_SIZE);
    private final AtomicBoolean batchingAllowed = new AtomicBoolean(false);
    private volatile long sendTimeout = -1;
    private WsSession wsSession;
    private final List<EncoderEntry> encoderEntries = new ArrayList<>();


    /**
     * Sets the transformation for this endpoint.
     * @param transformation the transformation to use
     */
    protected void setTransformation(Transformation transformation) {
        this.transformation = transformation;
    }


    /**
     * Returns the send timeout in milliseconds.
     * @return the send timeout
     */
    public long getSendTimeout() {
        return sendTimeout;
    }


    /**
     * Sets the send timeout in milliseconds.
     * @param timeout the send timeout
     */
    public void setSendTimeout(long timeout) {
        this.sendTimeout = timeout;
    }


    @Override
    public void setBatchingAllowed(boolean batchingAllowed) throws IOException {
        boolean oldValue = this.batchingAllowed.getAndSet(batchingAllowed);

        if (oldValue && !batchingAllowed) {
            flushBatch();
        }
    }


    @Override
    public boolean getBatchingAllowed() {
        return batchingAllowed.get();
    }


    @Override
    public void flushBatch() throws IOException {
        sendMessageBlock(Constants.INTERNAL_OPCODE_FLUSH, null, true);
    }


    /**
     * Sends binary data to the remote endpoint.
     * @param data the binary data
     * @throws IOException if a send error occurs
     */
    public void sendBytes(ByteBuffer data) throws IOException {
        if (data == null) {
            throw new IllegalArgumentException(sm.getString("wsRemoteEndpoint.nullData"));
        }
        stateMachine.binaryStart();
        try {
            sendMessageBlock(Constants.OPCODE_BINARY, data, true);
        } catch (IOException | RuntimeException e) {
            handleSendFailure(true, e.getMessage());
            throw e;
        }
        stateMachine.complete(true);
    }


    /**
     * Sends binary data asynchronously, returning a Future for completion tracking.
     * @param data the binary data
     * @return a Future that completes when the send is done
     */
    public Future<Void> sendBytesByFuture(ByteBuffer data) {
        FutureToSendHandler f2sh = new FutureToSendHandler(wsSession);
        sendBytesByCompletion(data, f2sh);
        return f2sh;
    }


    /**
     * Sends binary data asynchronously with a completion handler.
     * @param data the binary data
     * @param handler the completion handler
     */
    public void sendBytesByCompletion(ByteBuffer data, SendHandler handler) {
        if (data == null) {
            throw new IllegalArgumentException(sm.getString("wsRemoteEndpoint.nullData"));
        }
        if (handler == null) {
            throw new IllegalArgumentException(sm.getString("wsRemoteEndpoint.nullHandler"));
        }
        StateUpdateSendHandler sush = new StateUpdateSendHandler(handler, this);
        stateMachine.binaryStart();
        try {
            startMessage(Constants.OPCODE_BINARY, data, true, sush);
        } catch (RuntimeException re) {
            if (sush.notified) {
                // The send was processed and the handler has already been notified, so re is the handler's own
                // exception. Don't notify the handler a second time and don't touch the state machine.
                throw re;
            }
            // The message could not be sent, e.g. a transformation failed. Report the failure through the handler as
            // required by the asynchronous contract and clean up the endpoint state.
            reportSendFailure(handler, re);
        }
    }


    /**
     * Sends a partial binary message fragment.
     * @param partialByte the binary data fragment
     * @param last whether this is the last fragment
     * @throws IOException if a send error occurs
     */
    public void sendPartialBytes(ByteBuffer partialByte, boolean last) throws IOException {
        if (partialByte == null) {
            throw new IllegalArgumentException(sm.getString("wsRemoteEndpoint.nullData"));
        }
        stateMachine.binaryPartialStart();
        try {
            sendMessageBlock(Constants.OPCODE_BINARY, partialByte, last);
        } catch (IOException | RuntimeException e) {
            handleSendFailure(last, e.getMessage());
            throw e;
        }
        stateMachine.complete(last);
    }


    @Override
    public void sendPing(ByteBuffer applicationData) throws IOException, IllegalArgumentException {
        if (applicationData.remaining() > 125) {
            throw new IllegalArgumentException(sm.getString("wsRemoteEndpoint.tooMuchData"));
        }
        sendMessageBlock(Constants.OPCODE_PING, applicationData, true);
    }


    @Override
    public void sendPong(ByteBuffer applicationData) throws IOException, IllegalArgumentException {
        if (applicationData.remaining() > 125) {
            throw new IllegalArgumentException(sm.getString("wsRemoteEndpoint.tooMuchData"));
        }
        sendMessageBlock(Constants.OPCODE_PONG, applicationData, true);
    }


    /**
     * Sends a text message to the remote endpoint.
     * @param text the text data
     * @throws IOException if a send error occurs
     */
    public void sendString(String text) throws IOException {
        if (text == null) {
            throw new IllegalArgumentException(sm.getString("wsRemoteEndpoint.nullData"));
        }
        stateMachine.textStart();
        sendMessageBlock(CharBuffer.wrap(text), true);
    }


    /**
     * Sends a text message asynchronously, returning a Future for completion tracking.
     * @param text the text data
     * @return a Future that completes when the send is done
     */
    public Future<Void> sendStringByFuture(String text) {
        FutureToSendHandler f2sh = new FutureToSendHandler(wsSession);
        sendStringByCompletion(text, f2sh);
        return f2sh;
    }


    /**
     * Sends a text message asynchronously with a completion handler.
     * @param text the text data
     * @param handler the completion handler
     */
    public void sendStringByCompletion(String text, SendHandler handler) {
        if (text == null) {
            throw new IllegalArgumentException(sm.getString("wsRemoteEndpoint.nullData"));
        }
        if (handler == null) {
            throw new IllegalArgumentException(sm.getString("wsRemoteEndpoint.nullHandler"));
        }
        stateMachine.textStart();
        TextMessageSendHandler tmsh = new TextMessageSendHandler(handler, CharBuffer.wrap(text), true, encoder,
                encoderBuffer, this, getAsyncSendTimeoutExpiry());
        try {
            tmsh.write();
        } catch (RuntimeException re) {
            if (tmsh.notified) {
                // The send was processed and the handler has already been notified, so re is
                // the handler's own exception. Don't notify the handler a second time and
                // don't touch the state machine.
                throw re;
            }
            // The text could not be encoded. Report the failure through the handler as required
            // by the asynchronous contract and clean up the endpoint state.
            reportSendFailure(handler, re);
            return;
        }
        // TextMessageSendHandler will update stateMachine when it completes
    }


    /**
     * Sends a partial text message fragment.
     * @param fragment the text fragment
     * @param isLast whether this is the last fragment
     * @throws IOException if a send error occurs
     */
    public void sendPartialString(String fragment, boolean isLast) throws IOException {
        if (fragment == null) {
            throw new IllegalArgumentException(sm.getString("wsRemoteEndpoint.nullData"));
        }
        stateMachine.textPartialStart();
        sendMessageBlock(CharBuffer.wrap(fragment), isLast);
    }


    /**
     * Returns an OutputStream for sending binary data.
     * @return the output stream
     */
    public OutputStream getSendStream() {
        stateMachine.streamStart();
        return new WsOutputStream(this);
    }


    /**
     * Returns a Writer for sending text data.
     * @return the writer
     */
    public Writer getSendWriter() {
        stateMachine.writeStart();
        return new WsWriter(this);
    }


    void sendMessageBlock(CharBuffer part, boolean last) throws IOException {
        sendMessageBlock(part, last, getTimeoutExpiry(getBlockingSendTimeout()));
    }


    private void sendMessageBlock(CharBuffer part, boolean last, long timeoutExpiry) throws IOException {
        boolean isDone = false;
        try {
            while (!isDone) {
                encoderBuffer.clear();
                CoderResult cr = encoder.encode(part, encoderBuffer, true);
                if (cr.isError()) {
                    throw new IllegalArgumentException(sm.getString("wsRemoteEndpoint.encoderError", cr));
                }
                isDone = !cr.isOverflow();
                encoderBuffer.flip();
                sendMessageBlockInternal(Constants.OPCODE_TEXT, encoderBuffer, last && isDone, timeoutExpiry);
            }
        } catch (IOException | RuntimeException e) {
            handleSendFailure(last, e.getMessage());
            throw e;
        }
        stateMachine.complete(last);
    }


    /**
     * Handle a failed send. If any part of the message has been passed to the transformations (which may buffer it, as
     * PerMessageDeflate does, without writing anything) or written to the wire, the message can never be completed and
     * the transformations and the wire are in a state that would corrupt the next message, so the session is closed, as
     * the other send failures do. Otherwise nothing of the message has been started, so the state machine is restored
     * so that the endpoint can be used again.
     *
     * @param last    whether the failed send was the last fragment of its message
     * @param message the failure message to use when closing the session
     */
    private void handleSendFailure(boolean last, String message) {
        if (messageInProgress || fragmented) {
            closeSession(message);
        } else {
            stateMachine.failed(last);
        }
    }


    /**
     * Report a send that failed before the write, such as a message that could not be encoded, to the handler and
     * handle the failure. If the endpoint can be used again, it is restored first so that the handler may send again.
     * If the session has to be closed, the handler is notified first because closing the session fails any pending
     * Future with a more generic exception than the one the send failed with.
     *
     * @param handler the handler to notify
     * @param cause   the reason the send failed
     */
    private void reportSendFailure(SendHandler handler, Throwable cause) {
        SendResult result = new SendResult(cause);
        if (messageInProgress || fragmented) {
            try {
                handler.onResult(result);
            } finally {
                closeSession(cause.getMessage());
            }
        } else {
            stateMachine.failed(true);
            handler.onResult(result);
        }
    }


    /**
     * Close the session, as the send failures that leave the connection in an unusable state do.
     *
     * @param message the close reason message
     */
    private void closeSession(String message) {
        wsSession.doClose(new CloseReason(CloseCodes.GOING_AWAY, message),
                new CloseReason(CloseCodes.CLOSED_ABNORMALLY, message), true);
    }


    void sendMessageBlock(byte opCode, ByteBuffer payload, boolean last) throws IOException {
        sendMessageBlock(opCode, payload, last, getBlockingSendTimeout());
    }


    void sendMessageBlock(byte opCode, ByteBuffer payload, boolean last, long timeout) throws IOException {
        /*
         * Get the timeout before we send the message. The message may trigger a session close and depending on timing
         * the client session may close before we can read the timeout.
         */
        sendMessageBlockInternal(opCode, payload, last, getTimeoutExpiry(timeout));
    }


    private long getTimeoutExpiry(long timeout) {
        if (timeout < 0) {
            return Long.MAX_VALUE;
        } else {
            return calculateTimeoutExpiry(timeout);
        }
    }


    /*
     * Long.MAX_VALUE is used to indicate that there is no timeout but it is also a valid System.nanoTime() value. If
     * the calculated expiry time happens to be that value, expire 1ns early rather than never.
     */
    private static long calculateTimeoutExpiry(long timeout) {
        long timeoutExpiry = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout);
        return timeoutExpiry == Long.MAX_VALUE ? Long.MAX_VALUE - 1 : timeoutExpiry;
    }


    private void sendMessageBlockInternal(byte opCode, ByteBuffer payload, boolean last, long timeoutExpiry)
            throws IOException {
        wsSession.updateLastActiveWrite();

        BlockingSendHandler bsh = new BlockingSendHandler();
        boolean dataPart = isDataPart(opCode);
        if (dataPart) {
            messageInProgress = true;
        }

        List<MessagePart> messageParts = new ArrayList<>();
        messageParts.add(new MessagePart(last, 0, opCode, payload, bsh, bsh, true, timeoutExpiry));

        messageParts = transformation.sendMessagePart(messageParts);

        // Some extensions/transformations may buffer messages so it is possible
        // that no message parts will be returned. If this is the case simply
        // return.
        if (messageParts.isEmpty()) {
            if (dataPart && last) {
                messageInProgress = false;
            }
            return;
        }

        try {
            if (!acquireMessagePartInProgressSemaphore(opCode, timeoutExpiry)) {
                String msg = sm.getString("wsRemoteEndpoint.acquireTimeout");
                wsSession.doClose(new CloseReason(CloseCodes.GOING_AWAY, msg),
                        new CloseReason(CloseCodes.CLOSED_ABNORMALLY, msg), true);
                throw new SocketTimeoutException(msg);
            }
        } catch (InterruptedException e) {
            String msg = sm.getString("wsRemoteEndpoint.sendInterrupt");
            wsSession.doClose(new CloseReason(CloseCodes.GOING_AWAY, msg),
                    new CloseReason(CloseCodes.CLOSED_ABNORMALLY, msg), true);
            throw new IOException(msg, e);
        }

        for (MessagePart mp : messageParts) {
            try {
                writeMessagePart(mp);
            } catch (Throwable t) {
                ExceptionUtils.handleThrowable(t);
                messagePartInProgress.release();
                wsSession.doClose(new CloseReason(CloseCodes.GOING_AWAY, t.getMessage()),
                        new CloseReason(CloseCodes.CLOSED_ABNORMALLY, t.getMessage()), true);
                throw t;
            }
            if (!bsh.getSendResult().isOK()) {
                messagePartInProgress.release();
                Throwable t = bsh.getSendResult().getException();
                wsSession.doClose(new CloseReason(CloseCodes.GOING_AWAY, t.getMessage()),
                        new CloseReason(CloseCodes.CLOSED_ABNORMALLY, t.getMessage()), true);
                throw new IOException(t);
            }
            // The BlockingSendHandler doesn't call end message so update the
            // flags.
            fragmented = nextFragmented;
            text = nextText;
        }

        /*
         * The payload is not reset here. The write has consumed it, so a buffer provided by the application is left
         * with its limit unchanged and its position equal to its limit, as the Jakarta WebSocket API requires. The
         * internal callers reset their own buffers.
         */

        if (dataPart && last) {
            messageInProgress = false;
        }

        endMessage(null, null);
    }


    private static boolean isDataPart(byte opCode) {
        return !Util.isControl(opCode) && opCode != Constants.INTERNAL_OPCODE_FLUSH;
    }


    /**
     * Acquire the semaphore that allows a message part to be written.
     *
     * @param opCode        The OPCODE for the message to be written
     * @param timeoutExpiry The time when the attempt to acquire the semaphore should expire, as returned by
     *                          {@link System#nanoTime()}, or {@link Long#MAX_VALUE} for no timeout
     *
     * @return {@code true} if the semaphore is obtained, otherwise {@code false}.
     *
     * @throws InterruptedException If the wait for the semaphore is interrupted
     */
    protected boolean acquireMessagePartInProgressSemaphore(byte opCode, long timeoutExpiry)
            throws InterruptedException {
        long timeout;
        if (timeoutExpiry == Long.MAX_VALUE) {
            timeout = Long.MAX_VALUE;
        } else {
            timeout = timeoutExpiry - System.nanoTime();
        }
        return messagePartInProgress.tryAcquire(timeout, TimeUnit.NANOSECONDS);
    }


    void startMessage(byte opCode, ByteBuffer payload, boolean last, SendHandler handler) {
        startMessage(opCode, payload, last, handler, getAsyncSendTimeoutExpiry());
    }


    void startMessage(byte opCode, ByteBuffer payload, boolean last, SendHandler handler, long timeoutExpiry) {

        wsSession.updateLastActiveWrite();

        if (isDataPart(opCode)) {
            messageInProgress = true;
        }

        List<MessagePart> messageParts = new ArrayList<>();
        messageParts.add(new MessagePart(last, 0, opCode, payload, intermediateMessageHandler,
                new EndMessageHandler(this, handler), false, timeoutExpiry));

        try {
            messageParts = transformation.sendMessagePart(messageParts);
        } catch (IOException ioe) {
            if (handler != null) {
                handler.onResult(new SendResult(ioe));
            }
            return;
        }

        // Some extensions/transformations may buffer messages so it is possible
        // that no message parts will be returned. If this is the case the
        // trigger the supplied SendHandler
        if (messageParts.size() == 0) {
            if (handler != null) {
                handler.onResult(new SendResult());
            }
            return;
        }

        MessagePart mp = messageParts.remove(0);

        boolean doWrite = false;
        synchronized (messagePartLock) {
            if (Constants.OPCODE_CLOSE == mp.getOpCode() && getBatchingAllowed()) {
                // Should not happen. Too late to send batched messages now since
                // the session has been closed. Complain loudly.
                log.warn(sm.getString("wsRemoteEndpoint.flushOnCloseFailed"));
            }
            if (messagePartInProgress.tryAcquire()) {
                doWrite = true;
            } else {
                // When a control message is sent while another message is being
                // sent, the control message is queued. Chances are the
                // subsequent data message part will end up queued while the
                // control message is sent. The logic in this class (state
                // machine, EndMessageHandler, TextMessageSendHandler) ensures
                // that there will only ever be one data message part in the
                // queue. There could be multiple control messages in the queue.

                // Add it to the queue
                messagePartQueue.add(mp);
            }
            // Add any remaining messages to the queue
            messagePartQueue.addAll(messageParts);
        }
        if (doWrite) {
            // Actual write has to be outside sync block to avoid possible
            // deadlock between messagePartLock and writeLock in
            // o.a.coyote.http11.upgrade.AbstractServletOutputStream
            writeMessagePart(mp);
        }
    }


    /*
     * Removes the queued parts of the data message currently being written. There is only ever one data message in the
     * queue. Any control messages are left in the queue.
     *
     * @return the final part removed, which holds the end handler for the message, or null if no part was queued
     */
    private MessagePart discardQueuedDataParts() {
        MessagePart finalPart = null;
        synchronized (messagePartLock) {
            Iterator<MessagePart> iter = messagePartQueue.iterator();
            while (iter.hasNext()) {
                MessagePart mp = iter.next();
                if (isDataPart(mp.getOpCode())) {
                    finalPart = mp;
                    iter.remove();
                }
            }
        }
        return finalPart;
    }


    void endMessage(SendHandler handler, SendResult result) {
        boolean doWrite = false;
        MessagePart mpNext;
        synchronized (messagePartLock) {

            fragmented = nextFragmented;
            text = nextText;

            mpNext = messagePartQueue.poll();
            if (mpNext == null || closed) {
                // Session may have been closed unexpectedly in the middle of
                // sending a fragmented message closing the endpoint. If this
                // happens, clearly there is no point trying to send the rest of
                // the message. Release the semaphore so that an attempt to send
                // a close message fails at once rather than waiting for it.
                messagePartInProgress.release();
            } else {
                doWrite = true;
            }
        }
        if (doWrite) {
            // Actual write has to be outside sync block to avoid possible
            // deadlock between messagePartLock and writeLock in
            // o.a.coyote.http11.upgrade.AbstractServletOutputStream
            writeMessagePart(mpNext);
        }

        wsSession.updateLastActiveWrite();

        // Some handlers, such as the IntermediateMessageHandler, do not have a
        // nested handler so handler may be null.
        if (handler != null) {
            handler.onResult(result);
        }
    }


    void writeMessagePart(MessagePart mp) {
        if (closed) {
            throw new IllegalStateException(sm.getString("wsRemoteEndpoint.closed"));
        }

        if (Constants.INTERNAL_OPCODE_FLUSH == mp.getOpCode()) {
            nextFragmented = fragmented;
            nextText = text;
            outputBuffer.flip();
            SendHandler flushHandler =
                    new OutputBufferFlushSendHandler(outputBuffer, new WriteResultHandler(this, mp.getEndHandler()));
            doWrite(flushHandler, mp.isBlocking(), mp.getWriteTimeoutExpiry(), outputBuffer);
            return;
        }

        // Control messages may be sent in the middle of fragmented message
        // so they have no effect on the fragmented or text flags
        boolean first;
        if (Util.isControl(mp.getOpCode())) {
            nextFragmented = fragmented;
            nextText = text;
            if (mp.getOpCode() == Constants.OPCODE_CLOSE) {
                closed = true;
            }
            first = true;
        } else {
            boolean isText = Util.isText(mp.getOpCode());

            if (fragmented) {
                // Currently fragmented
                if (text != isText) {
                    throw new IllegalStateException(sm.getString("wsRemoteEndpoint.changeType"));
                }
                nextText = text;
                nextFragmented = !mp.isFin();
                first = false;
            } else {
                // Wasn't fragmented. Might be now
                if (mp.isFin()) {
                    nextFragmented = false;
                } else {
                    nextFragmented = true;
                    nextText = isText;
                }
                first = true;
            }
        }

        byte[] mask;

        if (isMasked()) {
            mask = Util.generateRandomBytes(4);
        } else {
            mask = null;
        }

        int payloadSize = mp.getPayload().remaining();
        headerBuffer.clear();
        writeHeader(headerBuffer, mp.isFin(), mp.getRsv(), mp.getOpCode(), isMasked(), mp.getPayload(), mask, first);
        headerBuffer.flip();

        SendHandler writeHandler = new WriteResultHandler(this, mp.getEndHandler());
        boolean batchingAllowed = getBatchingAllowed();
        if (batchingAllowed || isMasked()) {
            // Need to write via output buffer. Ping and pong frames are never held back in the batch.
            boolean flushRequired = !batchingAllowed || mp.getOpCode() == Constants.OPCODE_PING ||
                    mp.getOpCode() == Constants.OPCODE_PONG;
            OutputBufferSendHandler obsh =
                    new OutputBufferSendHandler(writeHandler, mp.isBlocking(), mp.getWriteTimeoutExpiry(),
                            headerBuffer, mp.getPayload(), mask, outputBuffer, flushRequired, this);
            obsh.write();
        } else {
            // Can write directly
            doWrite(writeHandler, mp.isBlocking(), mp.getWriteTimeoutExpiry(), headerBuffer, mp.getPayload());
        }

        updateStats(payloadSize);
    }


    /**
     * Hook for updating server side statistics. Called on every frame written (including when batching is enabled and
     * the frames are buffered locally until the buffer is full or is flushed).
     *
     * @param payloadLength Size of message payload
     */
    protected void updateStats(long payloadLength) {
        // NO-OP by default
    }


    private long getBlockingSendTimeout() {
        Object obj = wsSession.getUserProperties().get(Constants.BLOCKING_SEND_TIMEOUT_PROPERTY);
        Long userTimeout = null;
        if (obj instanceof Long) {
            userTimeout = (Long) obj;
        }
        if (userTimeout == null) {
            return Constants.DEFAULT_BLOCKING_SEND_TIMEOUT;
        } else {
            return userTimeout.longValue();
        }
    }


    private long getAsyncSendTimeoutExpiry() {
        long timeout = getSendTimeout();
        if (timeout <= 0) {
            return Long.MAX_VALUE;
        }
        return calculateTimeoutExpiry(timeout);
    }


    /*
     * A write to the connection failed. Part of a frame may have been written and, if the write timed out, the write
     * may still be outstanding and using the buffer it was given. Any further frame, including a close frame, would be
     * read by the remote endpoint as the rest of the incomplete frame, and reusing the output buffer would change data
     * the outstanding write still owns. Nothing more can be written to this connection: stop any further write,
     * including the flush of any batched messages. The session is closed without a close frame.
     */
    private void writeFailed(Throwable cause) {
        if (writeFailure == null) {
            writeFailure = cause;
        }
        batchingAllowed.set(false);
        closed = true;
    }


    /**
     * Has a write to the connection failed? If it has, nothing more can be written to the connection, not even a close
     * frame, and the session has to be closed without one.
     *
     * @return the reason the first write to fail failed or {@code null} if no write has failed
     */
    Throwable getWriteFailure() {
        return writeFailure;
    }


    /**
     * Wraps the handler for a write to the connection so that the end point is notified if the write fails.
     */
    private static class WriteResultHandler implements SendHandler {

        private final WsRemoteEndpointImplBase endpoint;
        private final SendHandler handler;

        WriteResultHandler(WsRemoteEndpointImplBase endpoint, SendHandler handler) {
            this.endpoint = endpoint;
            this.handler = handler;
        }

        @Override
        public void onResult(SendResult result) {
            if (!result.isOK()) {
                endpoint.writeFailed(result.getException());
            }
            handler.onResult(result);
        }
    }


    /**
     * Wraps the user provided handler so that the end point is notified when the message is complete.
     */
    private static class EndMessageHandler implements SendHandler {

        private final WsRemoteEndpointImplBase endpoint;
        private final SendHandler handler;

        EndMessageHandler(WsRemoteEndpointImplBase endpoint, SendHandler handler) {
            this.endpoint = endpoint;
            this.handler = handler;
        }


        @Override
        public void onResult(SendResult result) {
            endpoint.endMessage(handler, result);
        }
    }


    /**
     * If a transformation needs to split a {@link MessagePart} into multiple {@link MessagePart}s, it uses this handler
     * as the end handler for each of the additional {@link MessagePart}s. This handler notifies this class that the
     * {@link MessagePart} has been processed and that the next {@link MessagePart} in the queue should be started. The
     * final {@link MessagePart} will use the {@link EndMessageHandler} provided with the original {@link MessagePart}.
     */
    private static class IntermediateMessageHandler implements SendHandler {

        private final WsRemoteEndpointImplBase endpoint;

        IntermediateMessageHandler(WsRemoteEndpointImplBase endpoint) {
            this.endpoint = endpoint;
        }


        @Override
        public void onResult(SendResult result) {
            if (!result.isOK()) {
                /*
                 * The message can't be completed. Don't write the rest of it, since the failure would then only be
                 * reported once those writes had completed (and not at all if the final one succeeded). Discard the
                 * remaining parts and report the failure through the end handler of the final part.
                 */
                MessagePart finalPart = endpoint.discardQueuedDataParts();
                if (finalPart != null) {
                    finalPart.getEndHandler().onResult(result);
                    return;
                }
            }
            endpoint.endMessage(null, result);
        }
    }


    /**
     * Sends an object to the remote endpoint using the appropriate encoder.
     * @param obj the object to send
     * @throws IOException if a send error occurs
     * @throws EncodeException if encoding fails
     */
    @SuppressWarnings({ "unchecked", "rawtypes" })
    public void sendObject(Object obj) throws IOException, EncodeException {
        if (obj == null) {
            throw new IllegalArgumentException(sm.getString("wsRemoteEndpoint.nullData"));
        }
        /*
         * Note that the implementation will convert primitives and their object equivalents by default but that users
         * are free to specify their own encoders and decoders for this if they wish.
         */
        Encoder encoder = findEncoder(obj);
        if (encoder == null && Util.isPrimitive(obj.getClass())) {
            String msg = obj.toString();
            sendString(msg);
            return;
        }
        if (encoder == null && byte[].class.isAssignableFrom(obj.getClass())) {
            ByteBuffer msg = ByteBuffer.wrap((byte[]) obj);
            sendBytes(msg);
            return;
        }

        if (encoder instanceof Encoder.Text) {
            String msg = ((Encoder.Text) encoder).encode(obj);
            sendString(msg);
        } else if (encoder instanceof Encoder.TextStream) {
            try (Writer w = getSendWriter()) {
                ((Encoder.TextStream) encoder).encode(obj, w);
            }
        } else if (encoder instanceof Encoder.Binary) {
            ByteBuffer msg = ((Encoder.Binary) encoder).encode(obj);
            sendBytes(msg);
        } else if (encoder instanceof Encoder.BinaryStream) {
            try (OutputStream os = getSendStream()) {
                ((Encoder.BinaryStream) encoder).encode(obj, os);
            }
        } else {
            throw new EncodeException(obj, sm.getString("wsRemoteEndpoint.noEncoder", obj.getClass()));
        }
    }


    /**
     * Sends an object asynchronously, returning a Future for completion tracking.
     * @param obj the object to send
     * @return a Future that completes when the send is done
     */
    public Future<Void> sendObjectByFuture(Object obj) {
        FutureToSendHandler f2sh = new FutureToSendHandler(wsSession);
        sendObjectByCompletion(obj, f2sh);
        return f2sh;
    }


    /**
     * Sends an object asynchronously with a completion handler.
     * @param obj the object to send
     * @param completion the completion handler
     */
    @SuppressWarnings({ "unchecked", "rawtypes" })
    public void sendObjectByCompletion(Object obj, SendHandler completion) {

        if (obj == null) {
            throw new IllegalArgumentException(sm.getString("wsRemoteEndpoint.nullData"));
        }
        if (completion == null) {
            throw new IllegalArgumentException(sm.getString("wsRemoteEndpoint.nullHandler"));
        }

        /*
         * Note that the implementation will convert primitives and their object equivalents by default but that users
         * are free to specify their own encoders and decoders for this if they wish.
         */
        Encoder encoder = findEncoder(obj);
        if (encoder == null && Util.isPrimitive(obj.getClass())) {
            String msg = obj.toString();
            sendStringByCompletion(msg, completion);
            return;
        }
        if (encoder == null && byte[].class.isAssignableFrom(obj.getClass())) {
            ByteBuffer msg = ByteBuffer.wrap((byte[]) obj);
            sendBytesByCompletion(msg, completion);
            return;
        }

        /*
         * Only the encoding is protected by the try block. The completion handler must not be called from within it
         * since the send methods notify the handler themselves and, if the handler throws, it would be notified a
         * second time with the exception it threw.
         */
        String textMessage = null;
        ByteBuffer binaryMessage = null;
        try {
            if (encoder instanceof Encoder.Text) {
                textMessage = ((Encoder.Text) encoder).encode(obj);
                if (textMessage == null) {
                    throw new IllegalArgumentException(sm.getString("wsRemoteEndpoint.nullData"));
                }
            } else if (encoder instanceof Encoder.TextStream) {
                try (Writer w = getSendWriter()) {
                    ((Encoder.TextStream) encoder).encode(obj, w);
                }
            } else if (encoder instanceof Encoder.Binary) {
                binaryMessage = ((Encoder.Binary) encoder).encode(obj);
                if (binaryMessage == null) {
                    throw new IllegalArgumentException(sm.getString("wsRemoteEndpoint.nullData"));
                }
            } else if (encoder instanceof Encoder.BinaryStream) {
                try (OutputStream os = getSendStream()) {
                    ((Encoder.BinaryStream) encoder).encode(obj, os);
                }
            } else {
                throw new EncodeException(obj, sm.getString("wsRemoteEndpoint.noEncoder", obj.getClass()));
            }
        } catch (Exception e) {
            completion.onResult(new SendResult(e));
            return;
        }

        /*
         * A failure to start the send (e.g. another message is in progress) is reported through the handler too, but
         * only if the handler hasn't been notified. If it has, the exception is the handler's own.
         */
        NotificationTrackingSendHandler tracked = new NotificationTrackingSendHandler(completion);
        try {
            if (textMessage != null) {
                sendStringByCompletion(textMessage, tracked);
            } else if (binaryMessage != null) {
                sendBytesByCompletion(binaryMessage, tracked);
            } else {
                // The stream encoders have written the message
                tracked.onResult(new SendResult());
            }
        } catch (RuntimeException re) {
            if (tracked.notified) {
                throw re;
            }
            completion.onResult(new SendResult(re));
        }
    }


    /*
     * Records that the wrapped handler has been, or is about to be, notified so that an exception thrown by the handler
     * can be distinguished from a failure to send.
     */
    private static final class NotificationTrackingSendHandler implements SendHandler {

        private final SendHandler handler;
        private volatile boolean notified = false;

        NotificationTrackingSendHandler(SendHandler handler) {
            this.handler = handler;
        }

        @Override
        public void onResult(SendResult result) {
            notified = true;
            handler.onResult(result);
        }
    }


    /**
     * Sets the WebSocket session for this endpoint.
     * @param wsSession the session
     */
    protected void setSession(WsSession wsSession) {
        this.wsSession = wsSession;
    }


    /**
     * Initializes the encoders for this endpoint from the given endpoint configuration.
     * @param endpointConfig the endpoint configuration
     * @throws DeploymentException if an encoder cannot be initialized
     */
    protected void setEncoders(EndpointConfig endpointConfig) throws DeploymentException {
        encoderEntries.clear();
        try {
            for (Class<? extends Encoder> encoderClazz : endpointConfig.getEncoders()) {
                Encoder instance;
                InstanceManager instanceManager = wsSession.getInstanceManager();
                try {
                    if (instanceManager == null) {
                        instance = encoderClazz.getConstructor().newInstance();
                    } else {
                        instance = (Encoder) instanceManager.newInstance(encoderClazz);
                    }
                    // Add the entry before initialising the encoder below so that the encoder is released by the
                    // clean-up below if the initialisation fails.
                    encoderEntries.add(new EncoderEntry(Util.getEncoderType(encoderClazz), instance));
                    instance.init(endpointConfig);
                } catch (ReflectiveOperationException | NamingException e) {
                    throw new DeploymentException(
                            sm.getString("wsRemoteEndpoint.invalidEncoder", encoderClazz.getName()), e);
                }
            }
        } catch (RuntimeException e) {
            // This endpoint is not going to be used, so close() below will never be called for it. Release the encoders
            // created so far, since nothing else will.
            destroyEncoders();
            throw e;
        }
    }


    private Encoder findEncoder(Object obj) {
        for (EncoderEntry entry : encoderEntries) {
            if (entry.getClazz().isAssignableFrom(obj.getClass())) {
                return entry.getEncoder();
            }
        }
        return null;
    }


    /**
     * Destroys the encoders associated with this endpoint, including any clean-up the instance manager performs when an
     * instance it created is destroyed. The encoders are only destroyed once, no matter how many times this method is
     * called.
     */
    void destroyEncoders() {
        /*
         * The entries are removed before the encoders are destroyed, so that neither a repeated call nor a concurrent
         * one (the end point may be closed by the thread that detects a failed write and by the thread that reports
         * it) destroys the encoders a second time.
         */
        List<EncoderEntry> entries;
        synchronized (encoderEntries) {
            entries = new ArrayList<>(encoderEntries);
            encoderEntries.clear();
        }
        InstanceManager instanceManager = wsSession.getInstanceManager();
        for (EncoderEntry entry : entries) {
            // An encoder that fails to clean up must not prevent the remaining encoders from being destroyed, nor the
            // connection from being closed.
            try {
                entry.getEncoder().destroy();
            } catch (Throwable t) {
                ExceptionUtils.handleThrowable(t);
                log.warn(sm.getString("wsRemoteEndpoint.encoderDestroyFailed", entry.getClazz()), t);
            }
            if (instanceManager != null) {
                try {
                    instanceManager.destroyInstance(entry.getEncoder());
                } catch (Throwable t) {
                    ExceptionUtils.handleThrowable(t);
                    log.warn(sm.getString("wsRemoteEndpoint.encoderDestroyFailed", entry.getClazz()), t);
                }
            }
        }
    }


    /**
     * Closes all encoders associated with this endpoint.
     */
    public final void close() {
        /*
         * There are several routes to this method. On the server, for example, a failed write closes the end point
         * directly and the session is closed, on another thread, when that failure is reported. The end point is only
         * closed once.
         */
        if (!endpointClosed.compareAndSet(false, true)) {
            return;
        }
        try {
            destroyEncoders();
        } finally {
            try {
                // The transformation handles both input and output. It only needs to be
                // closed once so it is closed here on the output side.
                if (transformation != null) {
                    // The transformation is set once the connection is fully established. It is not set if the
                    // connection could not be established, in which case there is nothing to close here.
                    transformation.close();
                }
            } finally {
                doClose();
            }
        }
    }


    /**
     * Writes data to the underlying connection.
     * @param handler            the send handler
     * @param blocking           whether the write is blocking
     * @param writeTimeoutExpiry the timeout expiry time, as returned by {@link System#nanoTime()}, or
     *                               {@link Long#MAX_VALUE} for no timeout
     * @param data               the data buffers to write
     */
    protected abstract void doWrite(SendHandler handler, boolean blocking, long writeTimeoutExpiry, ByteBuffer... data);

    /**
     * Checks if frames should be masked.
     * @return true if masking is required
     */
    protected abstract boolean isMasked();

    /**
     * Performs the actual close operation on the underlying connection.
     */
    protected abstract void doClose();

    /**
     * Returns the lock used for thread-safe operations.
     * @return the reentrant lock
     */
    protected abstract Lock getLock();


    private static void writeHeader(ByteBuffer headerBuffer, boolean fin, int rsv, byte opCode, boolean masked,
            ByteBuffer payload, byte[] mask, boolean first) {

        byte b = 0;

        if (fin) {
            // Set the fin bit
            b -= (byte) 128;
        }

        b += (byte) (rsv << 4);

        if (first) {
            // This is the first fragment of this message
            b += opCode;
        }
        // If not the first fragment, it is a continuation with opCode of zero

        headerBuffer.put(b);

        if (masked) {
            b = (byte) 0x80;
        } else {
            b = 0;
        }

        // Next write the mask && length
        if (payload.remaining() < 126) {
            headerBuffer.put((byte) (payload.remaining() | b));
        } else if (payload.remaining() < 65536) {
            headerBuffer.put((byte) (126 | b));
            headerBuffer.put((byte) (payload.remaining() >>> 8));
            headerBuffer.put((byte) (payload.remaining() & 0xFF));
        } else {
            // Will never be more than 2^31-1
            headerBuffer.put((byte) (127 | b));
            headerBuffer.put((byte) 0);
            headerBuffer.put((byte) 0);
            headerBuffer.put((byte) 0);
            headerBuffer.put((byte) 0);
            headerBuffer.put((byte) (payload.remaining() >>> 24));
            headerBuffer.put((byte) (payload.remaining() >>> 16));
            headerBuffer.put((byte) (payload.remaining() >>> 8));
            headerBuffer.put((byte) (payload.remaining() & 0xFF));
        }
        if (masked) {
            headerBuffer.put(mask[0]);
            headerBuffer.put(mask[1]);
            headerBuffer.put(mask[2]);
            headerBuffer.put(mask[3]);
        }
    }


    private class TextMessageSendHandler implements SendHandler {

        private final SendHandler handler;
        private final long writeTimeoutExpiry;
        private final CharBuffer message;
        private final boolean isLast;
        private final CharsetEncoder encoder;
        private final ByteBuffer buffer;
        private final WsRemoteEndpointImplBase endpoint;
        private volatile boolean isDone = false;
        // Set when the user's handler is about to be notified, so that a failure of the
        // notification itself can be distinguished from a failure of the send
        private volatile boolean notified = false;

        TextMessageSendHandler(SendHandler handler, CharBuffer message, boolean isLast, CharsetEncoder encoder,
                ByteBuffer encoderBuffer, WsRemoteEndpointImplBase endpoint, long writeTimeoutExpiry) {
            this.handler = handler;
            this.writeTimeoutExpiry = writeTimeoutExpiry;
            this.message = message;
            this.isLast = isLast;
            this.encoder = encoder.reset();
            this.buffer = encoderBuffer;
            this.endpoint = endpoint;
        }

        public void write() {
            buffer.clear();
            CoderResult cr = encoder.encode(message, buffer, true);
            if (cr.isError()) {
                throw new IllegalArgumentException(cr.toString());
            }
            isDone = !cr.isOverflow();
            buffer.flip();
            endpoint.startMessage(Constants.OPCODE_TEXT, buffer, isDone && isLast, this, writeTimeoutExpiry);
        }

        /*
         * The write failed. Part of a frame may have reached the wire and the message can't be completed, so the
         * endpoint can't be used for another message. Close the session rather than leave it able to frame the next
         * message after an incomplete frame. The handler is notified first because closing the session fails any
         * pending Future with a more generic exception than the one the write failed with.
         */
        private void notifyFailureAndClose(SendResult result) {
            notified = true;
            try {
                handler.onResult(result);
            } finally {
                endpoint.closeSession(result.getException().getMessage());
            }
        }

        @Override
        public void onResult(SendResult result) {
            if (isDone) {
                if (result.isOK()) {
                    if (isLast) {
                        // Clear the flag before the state machine is reopened. Once it is reopened another thread may
                        // start the next message, which sets the flag, and that must not be cleared here.
                        endpoint.messageInProgress = false;
                    }
                    endpoint.stateMachine.complete(isLast);
                    notified = true;
                    handler.onResult(result);
                } else {
                    notifyFailureAndClose(result);
                }
            } else if (!result.isOK()) {
                notifyFailureAndClose(result);
            } else if (closed) {
                SendResult sr = new SendResult(new IOException(sm.getString("wsRemoteEndpoint.closedDuringMessage")));
                endpoint.handleSendFailure(true, sr.getException().getMessage());
                notified = true;
                handler.onResult(sr);
            } else {
                try {
                    write();
                } catch (RuntimeException re) {
                    if (notified) {
                        // The send was processed and the handler has already been notified, so
                        // re is the handler's own exception. Don't notify the handler a second
                        // time and don't touch the state machine.
                        throw re;
                    }
                    // The next chunk could not be encoded. The write completion runs on a
                    // container thread, so the failure has to be handled here: report it
                    // through the handler and clean up the endpoint state.
                    notified = true;
                    endpoint.reportSendFailure(handler, re);
                }
            }
        }
    }


    /**
     * Used to write data to the output buffer, flushing the buffer if it fills up.
     */
    private static class OutputBufferSendHandler implements SendHandler {

        private final SendHandler handler;
        private final boolean blocking;
        private final long writeTimeoutExpiry;
        private final ByteBuffer headerBuffer;
        private final ByteBuffer payload;
        private final byte[] mask;
        private final ByteBuffer outputBuffer;
        private final boolean flushRequired;
        private final WsRemoteEndpointImplBase endpoint;
        private volatile int maskIndex = 0;
        private volatile SendResult pendingResult;
        private final AtomicInteger pendingResults = new AtomicInteger();

        OutputBufferSendHandler(SendHandler completion, boolean blocking, long writeTimeoutExpiry,
                ByteBuffer headerBuffer, ByteBuffer payload, byte[] mask, ByteBuffer outputBuffer, boolean flushRequired,
                WsRemoteEndpointImplBase endpoint) {
            this.blocking = blocking;
            this.writeTimeoutExpiry = writeTimeoutExpiry;
            this.handler = completion;
            this.headerBuffer = headerBuffer;
            this.payload = payload;
            this.mask = mask;
            this.outputBuffer = outputBuffer;
            this.flushRequired = flushRequired;
            this.endpoint = endpoint;
        }

        public void write() {
            // Write the header
            while (headerBuffer.hasRemaining() && outputBuffer.hasRemaining()) {
                outputBuffer.put(headerBuffer.get());
            }
            if (headerBuffer.hasRemaining()) {
                // Still more headers to write, need to flush
                outputBuffer.flip();
                endpoint.doWrite(this, blocking, writeTimeoutExpiry, outputBuffer);
                return;
            }

            // Write the payload
            int payloadLeft = payload.remaining();
            int payloadLimit = payload.limit();
            int outputSpace = outputBuffer.remaining();
            int toWrite = payloadLeft;

            if (payloadLeft > outputSpace) {
                toWrite = outputSpace;
                // Temporarily reduce the limit
                payload.limit(payload.position() + toWrite);
            }

            if (mask == null) {
                // Use a bulk copy
                outputBuffer.put(payload);
            } else {
                for (int i = 0; i < toWrite; i++) {
                    outputBuffer.put((byte) (payload.get() ^ (mask[maskIndex++] & 0xFF)));
                    if (maskIndex > 3) {
                        maskIndex = 0;
                    }
                }
            }

            if (payloadLeft > outputSpace) {
                // Restore the original limit
                payload.limit(payloadLimit);
                // Still more data to write, need to flush
                outputBuffer.flip();
                endpoint.doWrite(this, blocking, writeTimeoutExpiry, outputBuffer);
                return;
            }

            if (flushRequired) {
                outputBuffer.flip();
                if (outputBuffer.remaining() == 0) {
                    handler.onResult(SENDRESULT_OK);
                } else {
                    endpoint.doWrite(this, blocking, writeTimeoutExpiry, outputBuffer);
                }
            } else {
                handler.onResult(SENDRESULT_OK);
            }
        }

        // ------------------------------------------------- SendHandler methods
        @Override
        public void onResult(SendResult result) {
            /*
             * If a write completes inline, this method is called from within the call that started that write, which
             * was itself started from this method. Handling each result by recursing would use stack proportional to
             * the size of the message. Instead, the result is recorded and handled by the loop below, which is
             * running further up the stack (possibly on another thread). Only one write is ever outstanding so there
             * is at most one result waiting to be handled.
             */
            pendingResult = result;
            if (pendingResults.getAndIncrement() != 0) {
                return;
            }
            do {
                try {
                    handleResult(pendingResult);
                } catch (Throwable t) {
                    pendingResults.set(0);
                    throw t;
                }
            } while (pendingResults.decrementAndGet() > 0);
        }


        private void handleResult(SendResult result) {
            if (result.isOK()) {
                if (outputBuffer.hasRemaining()) {
                    endpoint.doWrite(this, blocking, writeTimeoutExpiry, outputBuffer);
                } else {
                    outputBuffer.clear();
                    write();
                }
            } else {
                handler.onResult(result);
            }
        }
    }


    /**
     * Ensures that the output buffer is cleared after it has been flushed.
     */
    private static class OutputBufferFlushSendHandler implements SendHandler {

        private final ByteBuffer outputBuffer;
        private final SendHandler handler;

        OutputBufferFlushSendHandler(ByteBuffer outputBuffer, SendHandler handler) {
            this.outputBuffer = outputBuffer;
            this.handler = handler;
        }

        @Override
        public void onResult(SendResult result) {
            if (result.isOK()) {
                outputBuffer.clear();
            }
            handler.onResult(result);
        }
    }


    private static class WsOutputStream extends OutputStream {

        private final WsRemoteEndpointImplBase endpoint;
        private final ByteBuffer buffer = ByteBuffer.allocate(Constants.DEFAULT_BUFFER_SIZE);
        private final Object closeLock = new Object();
        private volatile boolean closed = false;
        private volatile boolean used = false;
        // null until the first write
        private Long timeoutExpiry = null;

        WsOutputStream(WsRemoteEndpointImplBase endpoint) {
            this.endpoint = endpoint;
        }

        @Override
        public void write(int b) throws IOException {
            checkOpen();

            used = true;
            if (buffer.remaining() == 0) {
                flush();
            }
            buffer.put((byte) b);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            checkOpen();
            if ((off < 0) || (off > b.length) || (len < 0) || ((off + len) > b.length) || ((off + len) < 0)) {
                throw new IndexOutOfBoundsException();
            }

            used = true;

            if (len == 0) {
                return;
            }

            if (buffer.remaining() == 0) {
                flush();
            }
            int remaining = buffer.remaining();
            int written = 0;

            while (remaining < len - written) {
                buffer.put(b, off + written, remaining);
                written += remaining;
                flush();
                remaining = buffer.remaining();
            }
            buffer.put(b, off + written, len - written);
        }

        @Override
        public void flush() throws IOException {
            checkOpen();

            // Optimisation. If there is no data to flush then do not send an
            // empty message.
            if (buffer.position() > 0) {
                doWrite(false);
            }
        }

        @Override
        public void close() throws IOException {
            synchronized (closeLock) {
                if (closed) {
                    return;
                }
                closed = true;
            }

            doWrite(true);
        }

        private void checkOpen() throws IOException {
            if (closed) {
                throw new IOException(sm.getString("wsRemoteEndpoint.closedOutputStream"));
            }
        }

        private void doWrite(boolean last) throws IOException {
            if (used) {
                if (timeoutExpiry == null) {
                    timeoutExpiry = Long.valueOf(endpoint.getTimeoutExpiry(endpoint.getBlockingSendTimeout()));
                }
                buffer.flip();
                try {
                    endpoint.sendMessageBlockInternal(Constants.OPCODE_BINARY, buffer, last,
                            timeoutExpiry.longValue());
                } catch (IOException | RuntimeException e) {
                    endpoint.handleSendFailure(last, e.getMessage());
                    throw e;
                }
            }
            endpoint.stateMachine.complete(last);
            buffer.clear();
        }
    }


    private static class WsWriter extends Writer {

        private final WsRemoteEndpointImplBase endpoint;
        private final CharBuffer buffer = CharBuffer.allocate(Constants.DEFAULT_BUFFER_SIZE);
        private final Object closeLock = new Object();
        private volatile boolean closed = false;
        private volatile boolean used = false;
        // Set when a write to the endpoint fails. The message can't be completed after that.
        private volatile boolean failed = false;
        // Set while a write to the endpoint is in progress
        private volatile boolean writing = false;
        // null until the first write
        private Long timeoutExpiry = null;

        WsWriter(WsRemoteEndpointImplBase endpoint) {
            this.endpoint = endpoint;
        }

        @Override
        public void write(char[] cbuf, int off, int len) throws IOException {
            checkOpen();
            if ((off < 0) || (off > cbuf.length) || (len < 0) || ((off + len) > cbuf.length) || ((off + len) < 0)) {
                throw new IndexOutOfBoundsException();
            }

            used = true;

            if (len == 0) {
                return;
            }

            if (buffer.remaining() == 0) {
                flush();
            }
            int remaining = buffer.remaining();
            int written = 0;

            while (remaining < len - written) {
                buffer.put(cbuf, off + written, remaining);
                written += remaining;
                flush();
                remaining = buffer.remaining();
            }
            buffer.put(cbuf, off + written, len - written);
        }

        @Override
        public void flush() throws IOException {
            checkOpen();

            if (buffer.position() > 0) {
                doWrite(false);
            }
        }

        @Override
        public void close() throws IOException {
            synchronized (closeLock) {
                if (closed) {
                    return;
                }
                closed = true;
            }

            doWrite(true);
        }

        private void checkOpen() throws IOException {
            if (closed) {
                throw new IOException(sm.getString("wsRemoteEndpoint.closedWriter"));
            }
            if (failed) {
                throw new IOException(sm.getString("wsRemoteEndpoint.failedWriter"));
            }
        }

        private void doWrite(boolean last) throws IOException {
            if (failed) {
                /*
                 * Only reached when the writer is closed after an earlier write failed. Whatever the writer still
                 * holds must not be sent as if it was the rest of the message. If the earlier failure left the
                 * endpoint usable, nothing of the message has been sent and the endpoint only needs to be told that
                 * the writer has finished. If it did not, the session has been closed.
                 */
                endpoint.stateMachine.failed(last);
                return;
            }
            if (last && writing) {
                /*
                 * The writer is being closed while a write is in progress. A write that fails after part of the
                 * message has been sent closes the session, and calls the end point's close handling, before it
                 * returns and the failure is recorded. An end point that closes its writer there must not trigger
                 * another attempt to send. The write that is in progress is left to complete.
                 */
                return;
            }
            if (used) {
                buffer.flip();
                // A high surrogate at the end of a partial chunk is sent with the low surrogate that follows it
                char held = 0;
                if (!last && buffer.hasRemaining()) {
                    char lastChar = buffer.get(buffer.limit() - 1);
                    if (Character.isHighSurrogate(lastChar)) {
                        held = lastChar;
                        buffer.limit(buffer.limit() - 1);
                    }
                }
                if (buffer.hasRemaining() || last) {
                    // The timeout starts with the first write to the endpoint, not with a flush that only held a high
                    // surrogate back
                    if (timeoutExpiry == null) {
                        timeoutExpiry = Long.valueOf(endpoint.getTimeoutExpiry(endpoint.getBlockingSendTimeout()));
                    }
                    writing = true;
                    try {
                        endpoint.sendMessageBlock(buffer, last, timeoutExpiry.longValue());
                    } catch (IOException | RuntimeException e) {
                        failed = true;
                        throw e;
                    } finally {
                        writing = false;
                    }
                }
                buffer.clear();
                if (held != 0) {
                    buffer.put(held);
                }
            } else {
                endpoint.stateMachine.complete(last);
            }
        }
    }


    private static class EncoderEntry {

        private final Class<?> clazz;
        private final Encoder encoder;

        EncoderEntry(Class<?> clazz, Encoder encoder) {
            this.clazz = clazz;
            this.encoder = encoder;
        }

        public Class<?> getClazz() {
            return clazz;
        }

        public Encoder getEncoder() {
            return encoder;
        }
    }


    private enum State {
        OPEN,
        STREAM_WRITING,
        WRITER_WRITING,
        BINARY_PARTIAL_WRITING,
        BINARY_PARTIAL_READY,
        BINARY_FULL_WRITING,
        TEXT_PARTIAL_WRITING,
        TEXT_PARTIAL_READY,
        TEXT_FULL_WRITING
    }


    private static class StateMachine {
        private State state = State.OPEN;

        public synchronized void streamStart() {
            checkState(State.OPEN);
            state = State.STREAM_WRITING;
        }

        public synchronized void writeStart() {
            checkState(State.OPEN);
            state = State.WRITER_WRITING;
        }

        public synchronized void binaryPartialStart() {
            checkState(State.OPEN, State.BINARY_PARTIAL_READY);
            state = State.BINARY_PARTIAL_WRITING;
        }

        public synchronized void binaryStart() {
            checkState(State.OPEN);
            state = State.BINARY_FULL_WRITING;
        }

        public synchronized void textPartialStart() {
            checkState(State.OPEN, State.TEXT_PARTIAL_READY);
            state = State.TEXT_PARTIAL_WRITING;
        }

        public synchronized void textStart() {
            checkState(State.OPEN);
            state = State.TEXT_FULL_WRITING;
        }

        public synchronized void complete(boolean last) {
            if (last) {
                checkState(State.TEXT_PARTIAL_WRITING, State.TEXT_FULL_WRITING, State.BINARY_PARTIAL_WRITING,
                        State.BINARY_FULL_WRITING, State.STREAM_WRITING, State.WRITER_WRITING);
                state = State.OPEN;
            } else {
                checkState(State.TEXT_PARTIAL_WRITING, State.BINARY_PARTIAL_WRITING, State.STREAM_WRITING,
                        State.WRITER_WRITING);
                if (state == State.TEXT_PARTIAL_WRITING) {
                    state = State.TEXT_PARTIAL_READY;
                } else if (state == State.BINARY_PARTIAL_WRITING) {
                    state = State.BINARY_PARTIAL_READY;
                } else if (state == State.WRITER_WRITING) {
                    // NO-OP. Leave state as is.
                } else if (state == State.STREAM_WRITING) {
                    // NO-OP. Leave state as is.
                }
            }
        }

        /**
         * Restore the state after a send failed before anything of the message was passed to the transformations or
         * written to the wire, so the endpoint can be used again.
         *
         * @param last whether the failed send was the last fragment of its message
         */
        public synchronized void failed(boolean last) {
            if (last) {
                complete(true);
            } else if (state == State.TEXT_PARTIAL_WRITING || state == State.BINARY_PARTIAL_WRITING) {
                // The first fragment of a partial message failed so no message was started
                state = State.OPEN;
            }
            // else: the writer or the stream is still open and the caller may close it
        }

        private void checkState(State... required) {
            for (State state : required) {
                if (this.state == state) {
                    return;
                }
            }
            throw new IllegalStateException(sm.getString("wsRemoteEndpoint.wrongState", this.state));
        }
    }


    private static final class StateUpdateSendHandler implements SendHandler {

        private final SendHandler handler;
        private final WsRemoteEndpointImplBase endpoint;
        // Set when the user's handler is about to be notified, so that a failure of the notification itself can be
        // distinguished from a failure of the send
        private volatile boolean notified = false;

        StateUpdateSendHandler(SendHandler handler, WsRemoteEndpointImplBase endpoint) {
            this.handler = handler;
            this.endpoint = endpoint;
        }

        @Override
        public void onResult(SendResult result) {
            notified = true;
            if (result.isOK()) {
                // Clear the flag before the state machine is reopened. Once it is reopened another thread may start the
                // next message, which sets the flag, and that must not be cleared here.
                endpoint.messageInProgress = false;
                endpoint.stateMachine.complete(true);
                handler.onResult(result);
            } else {
                // The write failed. Part of a frame may have reached the wire and the transformations may be in an
                // undefined state, so the endpoint can't be used for another message. Close the session rather than
                // leave it able to frame the next message after an incomplete frame. The handler is notified first
                // because closing the session fails any pending Future with a more generic exception than the one
                // the write failed with.
                try {
                    handler.onResult(result);
                } finally {
                    endpoint.closeSession(result.getException().getMessage());
                }
            }
        }
    }


    private static class BlockingSendHandler implements SendHandler {

        private volatile SendResult sendResult = null;

        @Override
        public void onResult(SendResult result) {
            sendResult = result;
        }

        public SendResult getSendResult() {
            return sendResult;
        }
    }
}
