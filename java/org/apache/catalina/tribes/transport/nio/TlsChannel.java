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
package org.apache.catalina.tribes.transport.nio;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.channels.ByteChannel;
import java.security.cert.Certificate;

import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLEngineResult;
import javax.net.ssl.SSLEngineResult.HandshakeStatus;
import javax.net.ssl.SSLEngineResult.Status;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLPeerUnverifiedException;

import org.apache.catalina.tribes.util.StringManager;

final class TlsChannel implements ByteChannel {

    private static final StringManager sm = StringManager.getManager(TlsChannel.class);

    private static final ByteBuffer EMPTY = ByteBuffer.allocate(0);

    private final Socket socket;
    private final InputStream input;
    private final OutputStream output;
    private final SSLEngine engine;
    private ByteBuffer networkInput;
    private ByteBuffer networkOutput;
    private ByteBuffer applicationInput;
    // Has any data been received from the peer? Used to distinguish a failed handshake from a peer that did nothing.
    private boolean dataReceived;

    TlsChannel(Socket socket, SSLEngine engine) throws IOException {
        this.socket = socket;
        input = socket.getInputStream();
        output = socket.getOutputStream();
        this.engine = engine;
        int packetSize = engine.getSession().getPacketBufferSize();
        networkInput = ByteBuffer.allocate(packetSize);
        networkOutput = ByteBuffer.allocate(packetSize);
        applicationInput = ByteBuffer.allocate(engine.getSession().getApplicationBufferSize());
        applicationInput.flip();
        engine.beginHandshake();
        handshake();
        verifyPskAuthentication();
    }

    /*
     * Tribes authenticates peers solely through the pre-shared key. In TLS 1.3 the PSK is only offered and the peer is
     * free to ignore it and fall back to a certificate based handshake. Certificate verification is not configured
     * so such a peer would be accepted. A handshake authenticated with a PSK never includes a peer certificate so
     * treat the presence of one as evidence that the PSK was not used and reject the connection.
     */
    private void verifyPskAuthentication() throws IOException {
        Certificate[] peerCertificates;
        try {
            peerCertificates = engine.getSession().getPeerCertificates();
        } catch (SSLPeerUnverifiedException e) {
            // No peer certificate. Expected when the PSK was used.
            return;
        }
        if (peerCertificates != null && peerCertificates.length > 0) {
            try {
                engine.closeOutbound();
                engine.closeInbound();
            } catch (IOException ignore) {
                // Closing anyway
            }
            throw new SSLHandshakeException(sm.getString("tlsChannel.pskNotUsed"));
        }
    }

    private void handshake() throws IOException {
        HandshakeStatus status = engine.getHandshakeStatus();
        while (status != HandshakeStatus.FINISHED && status != HandshakeStatus.NOT_HANDSHAKING) {
            switch (status) {
                case NEED_TASK: {
                    Runnable task;
                    while ((task = engine.getDelegatedTask()) != null) {
                        task.run();
                    }
                    break;
                }
                case NEED_WRAP: {
                    networkOutput.clear();
                    SSLEngineResult result = engine.wrap(EMPTY, networkOutput);
                    if (result.getStatus() == Status.BUFFER_OVERFLOW) {
                        networkOutput = expand(networkOutput, engine.getSession().getPacketBufferSize());
                        continue;
                    }
                    networkOutput.flip();
                    writeFully(networkOutput);
                    if (result.getStatus() == Status.CLOSED) {
                        throw handshakeClosed();
                    }
                    status = result.getHandshakeStatus();
                    continue;
                }
                case NEED_UNWRAP:
                case NEED_UNWRAP_AGAIN: {
                    status = unwrapHandshake();
                    continue;
                }
                default: {
                    // FINISHED and NOT_HANDSHAKING are handled by the loop condition.
                }
            }
            status = engine.getHandshakeStatus();
        }
        applicationInput.clear();
        applicationInput.flip();
    }

    @Override
    public int read(ByteBuffer destination) throws IOException {
        if (applicationInput.hasRemaining()) {
            return transfer(applicationInput, destination);
        }
        applicationInput.clear();
        while (true) {
            networkInput.flip();
            SSLEngineResult result = engine.unwrap(networkInput, applicationInput);
            networkInput.compact();
            if (result.getStatus() == Status.BUFFER_OVERFLOW) {
                applicationInput = expand(applicationInput, engine.getSession().getApplicationBufferSize());
                continue;
            }
            if (result.getStatus() == Status.BUFFER_UNDERFLOW) {
                if (applicationInput.position() > 0) {
                    applicationInput.flip();
                    return transfer(applicationInput, destination);
                }
                if (!networkInput.hasRemaining()) {
                    networkInput = expand(networkInput, engine.getSession().getPacketBufferSize());
                }
                if (readEncrypted() < 0) {
                    return -1;
                }
                continue;
            }
            applicationInput.flip();
            if (result.getStatus() == Status.CLOSED) {
                return -1;
            }
            if (applicationInput.hasRemaining()) {
                return transfer(applicationInput, destination);
            }
            /*
             * The engine may already have buffered enough ciphertext internally to produce more
             * plaintext without any new bytes from the socket (this happens routinely with the
             * OpenSSL-backed engine, whose internal BIO can accept - and hold - more bytes than a
             * single unwrap() call decodes). Only block for more network input once networkInput
             * is empty; unwrap() is tried again unconditionally at the top of the loop first.
             */
            if (networkInput.position() == 0 && readEncrypted() < 0) {
                return -1;
            }
        }
    }

    private HandshakeStatus unwrapHandshake() throws IOException {
        while (true) {
            HandshakeStatus handshakeStatus = engine.getHandshakeStatus();
            if (networkInput.position() == 0 && handshakeStatus != HandshakeStatus.NEED_UNWRAP_AGAIN &&
                    readEncrypted() < 0) {
                throw handshakeClosed();
            }
            networkInput.flip();
            applicationInput.clear();
            SSLEngineResult result = engine.unwrap(networkInput, applicationInput);
            networkInput.compact();
            if (result.getStatus() == Status.CLOSED) {
                throw handshakeClosed();
            }
            if (result.getStatus() == Status.BUFFER_OVERFLOW) {
                applicationInput = expand(applicationInput, engine.getSession().getApplicationBufferSize());
                continue;
            }
            if (result.getStatus() == Status.BUFFER_UNDERFLOW) {
                if (!networkInput.hasRemaining()) {
                    networkInput = expand(networkInput, engine.getSession().getPacketBufferSize());
                }
                if (readEncrypted() < 0) {
                    throw handshakeClosed();
                }
                continue;
            }
            return result.getHandshakeStatus();
        }
    }

    @Override
    public int write(ByteBuffer source) throws IOException {
        int start = source.remaining();
        while (source.hasRemaining()) {
            networkOutput.clear();
            SSLEngineResult result = engine.wrap(source, networkOutput);
            if (result.getStatus() == Status.CLOSED) {
                throw new EOFException();
            }
            networkOutput.flip();
            writeFully(networkOutput);
        }
        return start;
    }

    private void writeFully(ByteBuffer buffer) throws IOException {
        byte[] bytes = new byte[buffer.remaining()];
        buffer.get(bytes);
        output.write(bytes);
        output.flush();
    }

    private int readEncrypted() throws IOException {
        byte[] bytes = new byte[networkInput.remaining()];
        int read = input.read(bytes);
        if (read > 0) {
            dataReceived = true;
            networkInput.put(bytes, 0, read);
        }
        return read;
    }


    /*
     * The handshake ended before it was completed. The OpenSSL based engines report a failed handshake (for example a
     * different pre-shared key, identity, digest or protocol) by closing rather than by throwing an exception and
     * the peer reports it by closing the connection, so the reason for the failure is not available. If the peer has
     * sent data then it was trying to handshake, so report a failed handshake. Otherwise the peer connected and went
     * away, for example a port scan or health check, which is not a TLS error.
     */
    private IOException handshakeClosed() {
        if (dataReceived) {
            return new SSLHandshakeException(sm.getString("tlsChannel.handshakeClosed"));
        }
        return new EOFException();
    }

    private static ByteBuffer expand(ByteBuffer input, int minimumCapacity) {
        int capacity = Math.max(input.capacity() * 2, minimumCapacity);
        ByteBuffer result = ByteBuffer.allocate(capacity);
        input.flip();
        result.put(input);
        return result;
    }

    private static int transfer(ByteBuffer source, ByteBuffer destination) {
        int length = Math.min(source.remaining(), destination.remaining());
        int limit = source.limit();
        source.limit(source.position() + length);
        destination.put(source);
        source.limit(limit);
        return length;
    }

    @Override
    public boolean isOpen() {
        return !socket.isClosed();
    }

    @Override
    public void close() throws IOException {
        try {
            engine.closeOutbound();
            /*
             * closeOutbound() only marks the engine's intent to close; the resulting close_notify
             * still has to be wrapped and sent, exactly like any other outbound TLS record.
             */
            while (!engine.isOutboundDone()) {
                networkOutput.clear();
                SSLEngineResult result = engine.wrap(EMPTY, networkOutput);
                if (result.getStatus() == Status.BUFFER_OVERFLOW) {
                    networkOutput = expand(networkOutput, engine.getSession().getPacketBufferSize());
                    continue;
                }
                if (networkOutput.position() > 0) {
                    networkOutput.flip();
                    writeFully(networkOutput);
                }
                if (result.getStatus() == Status.CLOSED) {
                    break;
                }
            }
            try {
                /*
                 * Forces immediate release of any native resources held by the engine rather than
                 * relying on garbage collection. closeInbound() throws if the peer's close_notify
                 * has not been received, which is expected here since this is not a negotiated
                 * shutdown; the exception can be ignored once the send above has completed.
                 */
                engine.closeInbound();
            } catch (IOException expected) {
                // Peer's close_notify was not received - see above.
            }
        } finally {
            socket.close();
        }
    }
}
