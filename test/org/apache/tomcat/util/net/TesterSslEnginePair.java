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

import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.channels.AsynchronousSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.Arrays;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLEngineResult;
import javax.net.ssl.SSLEngineResult.HandshakeStatus;
import javax.net.ssl.SSLEngineResult.Status;

import org.junit.Assert;

/**
 * A client and a server {@link SSLEngine} that have completed a handshake in
 * memory. Tests use the client to encrypt records that the server side reads.
 */
public class TesterSslEnginePair {

    private final SSLEngine client;
    private final SSLEngine server;


    public TesterSslEnginePair() throws Exception {
        this(null);
    }


    /**
     * Creates a pair of engines that have completed a handshake.
     *
     * @param protocol The TLS protocol to use, or {@code null} to use the default
     *
     * @throws Exception if the handshake fails
     */
    public TesterSslEnginePair(String protocol) throws Exception {
        SSLContext serverCtx = SSLContext.getInstance("TLS");
        serverCtx.init(TesterSupport.getUserKeyManagers(TesterSupport.LOCALHOST_RSA_JKS), null, null);
        SSLContext clientCtx = SSLContext.getInstance("TLS");
        clientCtx.init(null, TesterSupport.getTrustManagers(), null);

        server = serverCtx.createSSLEngine();
        server.setUseClientMode(false);
        client = clientCtx.createSSLEngine("localhost", 443);
        client.setUseClientMode(true);
        if (protocol != null) {
            server.setEnabledProtocols(new String[] { protocol });
            client.setEnabledProtocols(new String[] { protocol });
        }
        handshake();
    }


    public int getApplicationBufferSize() {
        return server.getSession().getApplicationBufferSize();
    }


    /**
     * Creates a channel for the server end of a connection that uses the server engine, as if the handshake had just
     * completed.
     *
     * @param bufferHandler The socket buffers for the channel
     * @param socket        The server end of the connection
     *
     * @return the channel
     */
    public SecureNioChannel newServerChannel(SocketBufferHandler bufferHandler, SocketChannel socket) {
        SecureNioChannel channel = new SecureNioChannel(bufferHandler, new NioEndpoint());
        initServerChannel(channel, socket);
        return channel;
    }


    /**
     * Configures a channel as the server end of a connection that uses the server engine, as if the handshake had just
     * completed.
     *
     * @param channel The channel to configure
     * @param socket  The server end of the connection
     */
    public void initServerChannel(SecureNioChannel channel, SocketChannel socket) {
        channel.sc = socket;
        channel.sslEngine = server;
        channel.sniComplete = true;
        channel.handshakeComplete = true;
    }


    /**
     * Creates an NIO2 channel for the server end of a connection that uses the server engine, as if the handshake had
     * just completed.
     *
     * @param bufferHandler The socket buffers for the channel
     * @param socket        The server end of the connection
     *
     * @return the channel
     *
     * @throws Exception if the channel cannot be marked as having completed the handshake
     */
    public SecureNio2Channel newServerChannel(SocketBufferHandler bufferHandler, AsynchronousSocketChannel socket)
            throws Exception {
        SecureNio2Channel channel = new SecureNio2Channel(bufferHandler, new Nio2Endpoint());
        channel.sc = socket;
        channel.sslEngine = server;
        // The field is private. Setting it avoids performing a real handshake.
        Field handshakeComplete = SecureNio2Channel.class.getDeclaredField("handshakeComplete");
        handshakeComplete.setAccessible(true);
        handshakeComplete.setBoolean(channel, true);
        return channel;
    }


    /**
     * Encrypts one TLS record of up to {@code size} plaintext bytes into
     * {@code netIn}.
     *
     * @param size   The number of plaintext bytes to try to send
     * @param netIn  The buffer to write the encrypted record to
     *
     * @return the plaintext that the record holds, which may be shorter than
     *         {@code size}
     *
     * @throws Exception if the record cannot be encrypted
     */
    public byte[] wrapRecord(int size, ByteBuffer netIn) throws Exception {
        byte[] payload = new byte[size];
        Arrays.fill(payload, (byte) 'a');
        // The engine needs a full packet of room, netIn may hold a record already
        ByteBuffer record = ByteBuffer.allocate(client.getSession().getPacketBufferSize());
        SSLEngineResult result = client.wrap(ByteBuffer.wrap(payload), record);
        Assert.assertEquals(Status.OK, result.getStatus());
        record.flip();
        netIn.put(record);
        return Arrays.copyOf(payload, result.bytesConsumed());
    }


    /**
     * Encrypts a close_notify alert from the client into {@code netIn}.
     *
     * @param netIn  The buffer to write the alert to
     *
     * @throws Exception if the alert cannot be encrypted
     */
    public void wrapCloseNotify(ByteBuffer netIn) throws Exception {
        client.closeOutbound();
        // The engine needs a full packet of room, netIn may hold a record already
        ByteBuffer alert = ByteBuffer.allocate(client.getSession().getPacketBufferSize());
        SSLEngineResult result = client.wrap(ByteBuffer.allocate(0), alert);
        Assert.assertEquals(Status.CLOSED, result.getStatus());
        alert.flip();
        netIn.put(alert);
    }


    /**
     * Asserts that a read buffer, still in write mode, holds exactly
     * {@code expected}.
     *
     * @param expected The plaintext that was sent
     * @param dst      The buffer the channel read into
     */
    public static void assertContent(byte[] expected, ByteBuffer dst) {
        dst.flip();
        byte[] actual = new byte[dst.remaining()];
        dst.get(actual);
        Assert.assertArrayEquals(expected, actual);
    }


    private void handshake() throws Exception {
        int pkt = Math.max(client.getSession().getPacketBufferSize(), server.getSession().getPacketBufferSize());
        int app = Math.max(client.getSession().getApplicationBufferSize(),
                server.getSession().getApplicationBufferSize());
        ByteBuffer c2s = ByteBuffer.allocate(pkt * 4);
        ByteBuffer s2c = ByteBuffer.allocate(pkt * 4);
        ByteBuffer clientApp = ByteBuffer.allocate(app);
        ByteBuffer serverApp = ByteBuffer.allocate(app);
        client.beginHandshake();
        server.beginHandshake();
        for (int i = 0; i < 1000; i++) {
            boolean clientDone = step(client, c2s, s2c, clientApp);
            boolean serverDone = step(server, s2c, c2s, serverApp);
            if (clientDone && serverDone && c2s.position() == 0 && s2c.position() == 0) {
                return;
            }
        }
        Assert.fail("Handshake did not complete");
    }


    private static boolean step(SSLEngine engine, ByteBuffer out, ByteBuffer in, ByteBuffer app) throws Exception {
        switch (engine.getHandshakeStatus()) {
            case NEED_WRAP:
                engine.wrap(ByteBuffer.allocate(0), out);
                return false;
            case NEED_UNWRAP:
                unwrap(engine, in, app);
                return false;
            case NEED_TASK:
                Runnable task;
                while ((task = engine.getDelegatedTask()) != null) {
                    task.run();
                }
                return false;
            default:
                // Finished or not handshaking. Consume any final message,
                // such as a TLS 1.3 session ticket.
                if (in.position() > 0) {
                    unwrap(engine, in, app);
                }
                return engine.getHandshakeStatus() == HandshakeStatus.NOT_HANDSHAKING;
        }
    }


    private static void unwrap(SSLEngine engine, ByteBuffer in, ByteBuffer app) throws Exception {
        in.flip();
        engine.unwrap(in, app);
        in.compact();
        app.clear();
    }
}
