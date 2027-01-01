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
import java.io.FileInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLHandshakeException;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

import org.apache.catalina.tribes.transport.TribesSslContext;
import org.apache.tomcat.util.net.TesterSupport;

public class TestTlsChannel {

    @Test
    public void testPskRoundTrip() throws Exception {
        doTestPskRoundTrip(createContext("SHA256", "TLSv1.3"), "TLSv1.3");
    }

    @Test
    public void testPskRoundTripTls13Sha384() throws Exception {
        doTestPskRoundTrip(createContext("SHA384", "TLSv1.3"), "TLSv1.3");
    }

    @Test
    public void testPskRoundTripTls12() throws Exception {
        doTestPskRoundTrip(createContext("SHA256", "TLSv1.2"), "TLSv1.2");
    }

    private static void doTestPskRoundTrip(TribesSslContext context, String protocol) throws Exception {
        try (context;
                ServerSocketChannel server = ServerSocketChannel.open()) {
            server.bind(new InetSocketAddress("localhost", 0));
            FutureTask<Void> serverTask = new FutureTask<>(() -> {
                SSLEngine engine = context.createServerEngine();
                try (SocketChannel socket = server.accept(); TlsChannel tls = new TlsChannel(socket.socket(), engine)) {
                    Assert.assertTrue(engine.getSession().getProtocol().startsWith(protocol));
                    Assert.assertEquals("request", read(tls));
                    tls.write(ByteBuffer.wrap("response".getBytes(StandardCharsets.UTF_8)));
                }
                return null;
            });
            Thread serverThread = new Thread(serverTask);
            serverThread.start();
            SSLEngine engine = context.createClientEngine();
            try {
                try (SocketChannel socket = SocketChannel.open(server.getLocalAddress());
                        TlsChannel tls = new TlsChannel(socket.socket(), engine)) {
                    Assert.assertTrue(engine.getSession().getProtocol().startsWith(protocol));
                    tls.write(ByteBuffer.wrap("request".getBytes(StandardCharsets.UTF_8)));
                    Assert.assertEquals("response", read(tls));
                }
                serverTask.get();
            } catch (Exception e) {
                try {
                    serverTask.get(5, TimeUnit.SECONDS);
                } catch (Exception serverException) {
                    e.addSuppressed(serverException);
                }
                throw e;
            }
        }
    }

    /*
     * A TLS 1.3 server is free to ignore the offered PSK and authenticate with a certificate. The client must not
     * complete the handshake (and therefore must not send any data) in that case.
     */
    @Test
    public void testServerIgnoresPskTls13() throws Exception {
        KeyStore keyStore = KeyStore.getInstance("JKS");
        try (FileInputStream fis = new FileInputStream(TesterSupport.LOCALHOST_RSA_JKS)) {
            keyStore.load(fis, TesterSupport.JKS_PASS.toCharArray());
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(keyStore, TesterSupport.JKS_PASS.toCharArray());
        SSLContext serverContext = SSLContext.getInstance("TLSv1.3");
        serverContext.init(kmf.getKeyManagers(), null, null);

        try (TribesSslContext context = createContext("SHA256", "TLSv1.3");
                ServerSocketChannel server = ServerSocketChannel.open()) {
            server.bind(new InetSocketAddress("localhost", 0));
            // The JSSE server knows nothing of the PSK so will present its certificate
            FutureTask<String> serverTask = new FutureTask<>(() -> {
                SSLEngine engine = serverContext.createSSLEngine();
                engine.setUseClientMode(false);
                try (SocketChannel socket = server.accept()) {
                    socket.socket().setSoTimeout(5000);
                    try (TlsChannel tls = new TlsChannel(socket.socket(), engine)) {
                        // Only reached if the client wrongly proceeded
                        return read(tls);
                    } catch (Exception | AssertionError e) {
                        // Expected. The client aborts the connection so the server sees an alert or EOF.
                        // (read() reports EOF via an AssertionError)
                        return null;
                    }
                }
            });
            new Thread(serverTask).start();

            try (SocketChannel socket = SocketChannel.open(server.getLocalAddress())) {
                socket.socket().setSoTimeout(5000);
                try (TlsChannel tls = new TlsChannel(socket.socket(), context.createClientEngine())) {
                    tls.write(ByteBuffer.wrap("secret".getBytes(StandardCharsets.UTF_8)));
                    Assert.fail("Handshake with a server that ignored the PSK should have been rejected");
                } catch (SSLHandshakeException expected) {
                    // Expected
                }
            }
            Assert.assertNull("The server must not receive any data", serverTask.get(10, TimeUnit.SECONDS));
        }
    }

    @Test
    public void testMultipleRecords() throws Exception {
        byte[] payload = new byte[128 * 1024];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) i;
        }
        try (TribesSslContext context = createContext();
                ServerSocketChannel server = ServerSocketChannel.open()) {
            server.bind(new InetSocketAddress("localhost", 0));
            FutureTask<Void> serverTask = new FutureTask<>(() -> {
                try (SocketChannel socket = server.accept()) {
                    socket.socket().setSoTimeout(5000);
                    try (TlsChannel tls = new TlsChannel(socket.socket(), context.createServerEngine())) {
                        Assert.assertArrayEquals(payload, read(tls, payload.length));
                        tls.write(ByteBuffer.wrap(payload));
                    }
                }
                return null;
            });
            new Thread(serverTask).start();
            try (SocketChannel socket = SocketChannel.open(server.getLocalAddress())) {
                socket.socket().setSoTimeout(5000);
                try (TlsChannel tls = new TlsChannel(socket.socket(), context.createClientEngine())) {
                    tls.write(ByteBuffer.wrap(payload));
                    Assert.assertArrayEquals(payload, read(tls, payload.length));
                }
            }
            serverTask.get();
        }
    }

    /*
     * The OpenSSL based engines do not throw an exception when a handshake fails, the connection is closed. A peer that
     * was trying to handshake must see a handshake failure rather than a connection that has been closed so that it is
     * clear that TLS has failed.
     */
    @Test
    public void testHandshakeFailureWrongKey() throws Exception {
        try (TribesSslContext server = createContext();
                TribesSslContext client = createContext("tribes-test", WRONG_KEY, "SHA256", "TLSv1.3")) {
            doTestHandshakeFailure(server, client, SSLHandshakeException.class, SSLHandshakeException.class);
        }
    }

    @Test
    public void testHandshakeFailureUnknownIdentity() throws Exception {
        try (TribesSslContext server = createContext();
                TribesSslContext client = createContext("other-identity", KEY, "SHA256", "TLSv1.3")) {
            doTestHandshakeFailure(server, client, SSLHandshakeException.class, SSLHandshakeException.class);
        }
    }

    @Test
    public void testHandshakeFailureDigestMismatch() throws Exception {
        try (TribesSslContext server = createContext("SHA256", "TLSv1.3");
                TribesSslContext client = createContext("SHA384", "TLSv1.3")) {
            doTestHandshakeFailure(server, client, SSLHandshakeException.class, SSLHandshakeException.class);
        }
    }

    @Test
    public void testHandshakeFailureProtocolMismatchServerNewer() throws Exception {
        try (TribesSslContext server = createContext("SHA256", "TLSv1.3");
                TribesSslContext client = createContext("SHA256", "TLSv1.2")) {
            doTestHandshakeFailure(server, client, SSLHandshakeException.class, SSLHandshakeException.class);
        }
    }

    @Test
    public void testHandshakeFailureProtocolMismatchClientNewer() throws Exception {
        try (TribesSslContext server = createContext("SHA256", "TLSv1.2");
                TribesSslContext client = createContext("SHA256", "TLSv1.3")) {
            doTestHandshakeFailure(server, client, SSLHandshakeException.class, SSLHandshakeException.class);
        }
    }

    @Test
    public void testHandshakeFailurePlainTextClient() throws Exception {
        try (TribesSslContext server = createContext()) {
            doTestHandshakeFailure(server, null, SSLHandshakeException.class, null);
        }
    }

    /*
     * A peer that connects and closes the connection, for example a port scan or a health check, has not tried to
     * handshake so this is not a TLS failure.
     */
    @Test
    public void testPeerClosesWithoutHandshake() throws Exception {
        try (TribesSslContext server = createContext()) {
            doTestHandshakeFailure(server, null, EOFException.class, null, false);
        }
    }

    /*
     * A peer that connects and then stalls mid-handshake - it never sends the bytes the handshake needs and does
     * not close the connection - must not block the receiving thread for as long as it keeps the socket open. The
     * receiver sets a socket timeout before the handshake, so the read fails with a SocketTimeoutException and the
     * connection (and its slot in the receiver) is released. This complements testPeerClosesWithoutHandshake, where
     * the peer closes the connection rather than holding it open.
     */
    @Test
    public void testPeerStallsDuringHandshake() throws Exception {
        try (TribesSslContext server = createContext();
                ServerSocketChannel ssc = ServerSocketChannel.open()) {
            ssc.bind(new InetSocketAddress("localhost", 0));
            FutureTask<IOException> serverTask = new FutureTask<>(() -> {
                try (SocketChannel socket = ssc.accept()) {
                    socket.socket().setSoTimeout(1000);
                    try (TlsChannel tls = new TlsChannel(socket.socket(), server.createServerEngine())) {
                        return null;
                    } catch (IOException e) {
                        return e;
                    }
                }
            });
            new Thread(serverTask).start();
            // Connect but never send anything. The connection is held open until the server has timed out.
            try (SocketChannel socket = SocketChannel.open(ssc.getLocalAddress())) {
                IOException serverException = serverTask.get(10, TimeUnit.SECONDS);
                Assert.assertNotNull("A stalled handshake must fail rather than block the receiver", serverException);
                Assert.assertEquals(serverException.toString(), SocketTimeoutException.class,
                        serverException.getClass());
            }
        }
    }

    private static void doTestHandshakeFailure(TribesSslContext serverContext, TribesSslContext clientContext,
            Class<? extends IOException> expectedServer, Class<? extends IOException> expectedClient)
            throws Exception {
        doTestHandshakeFailure(serverContext, clientContext, expectedServer, expectedClient, true);
    }

    /*
     * A null client context means that the client sends plain text, or nothing if sendData is false.
     */
    private static void doTestHandshakeFailure(TribesSslContext serverContext, TribesSslContext clientContext,
            Class<? extends IOException> expectedServer, Class<? extends IOException> expectedClient,
            boolean sendData) throws Exception {
        try (ServerSocketChannel server = ServerSocketChannel.open()) {
            server.bind(new InetSocketAddress("localhost", 0));
            FutureTask<IOException> serverTask = new FutureTask<>(() -> {
                try (SocketChannel socket = server.accept()) {
                    socket.socket().setSoTimeout(5000);
                    try (@SuppressWarnings("unused")
                            TlsChannel tls = new TlsChannel(socket.socket(), serverContext.createServerEngine())) {
                        return null;
                    } catch (IOException e) {
                        return e;
                    }
                }
            });
            new Thread(serverTask).start();

            IOException clientException = null;
            try (SocketChannel socket = SocketChannel.open(server.getLocalAddress())) {
                Socket s = socket.socket();
                s.setSoTimeout(5000);
                if (clientContext == null) {
                    if (sendData) {
                        s.getOutputStream().write("GET / HTTP/1.1\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                        s.getOutputStream().flush();
                    }
                } else {
                    try (@SuppressWarnings("unused")
                            TlsChannel tls = new TlsChannel(s, clientContext.createClientEngine())) {
                        Assert.fail("The handshake should have failed");
                    } catch (IOException e) {
                        clientException = e;
                    }
                }
            }

            IOException serverException = serverTask.get(10, TimeUnit.SECONDS);
            Assert.assertNotNull("The handshake should have failed on the server", serverException);
            Assert.assertEquals(serverException.toString(), expectedServer, serverException.getClass());
            if (expectedClient != null) {
                Assert.assertNotNull("The handshake should have failed on the client", clientException);
                Assert.assertEquals(clientException.toString(), expectedClient, clientException.getClass());
            }
        }
    }

    private static final String KEY = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f";
    private static final String WRONG_KEY = "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff";

    private static TribesSslContext createContext(String identity, String key, String digest, String protocol) {
        try {
            return new TribesSslContext(identity, key, digest, protocol);
        } catch (Exception e) {
            Assume.assumeNoException(e);
            return null;
        }
    }

    private static TribesSslContext createContext() {
        return createContext("SHA256", "TLSv1.3");
    }

    private static TribesSslContext createContext(String digest, String protocol) {
        return createContext("tribes-test", KEY, digest, protocol);
    }

    private static String read(TlsChannel channel) throws Exception {
        ByteBuffer buffer = ByteBuffer.allocate(32);
        while (buffer.position() == 0) {
            Assert.assertTrue(channel.read(buffer) >= 0);
        }
        buffer.flip();
        return StandardCharsets.UTF_8.decode(buffer).toString();
    }

    private static byte[] read(TlsChannel channel, int length) throws Exception {
        ByteBuffer buffer = ByteBuffer.allocate(length);
        while (buffer.hasRemaining()) {
            Assert.assertTrue(channel.read(buffer) >= 0);
        }
        return buffer.array();
    }
}
