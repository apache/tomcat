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

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLEngineResult;
import javax.net.ssl.SSLEngineResult.HandshakeStatus;
import javax.net.ssl.SSLEngineResult.Status;

import org.junit.After;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameter;

import org.apache.catalina.Lifecycle;
import org.apache.catalina.LifecycleEvent;
import org.apache.catalina.LifecycleListener;
import org.apache.catalina.core.AprLifecycleListener;
import org.apache.catalina.core.OpenSSLLifecycleListener;
import org.apache.catalina.core.StandardServer;
import org.apache.tomcat.util.net.SSLHostConfigCertificate.Type;
import org.apache.tomcat.util.net.openssl.OpenSSLImplementation;

/**
 * Tests what the server's engine reports for reads and writes once one side has closed the TLS connection. A read
 * reports the close once the client's close_notify has been processed. With TLS 1.3 the client may send a close_notify
 * and continue to read, RFC 8446 section 6.1. With earlier versions the server must discard any pending writes, RFC
 * 5246 section 7.2.1.
 */
@RunWith(Parameterized.class)
public class TestSslEngineCloseNotify {

    @Parameterized.Parameters(name = "{0}")
    public static Collection<Object[]> parameters() {
        List<Object[]> parameterSets = new ArrayList<>();
        parameterSets.add(new Object[] {
                "JSSE", Boolean.FALSE, "org.apache.tomcat.util.net.jsse.JSSEImplementation"});
        parameterSets.add(new Object[] {
                "OpenSSL", Boolean.TRUE, "org.apache.tomcat.util.net.openssl.OpenSSLImplementation"});
        parameterSets.add(new Object[] {
                "OpenSSL-FFM", Boolean.TRUE, "org.apache.tomcat.util.net.openssl.panama.OpenSSLImplementation"});

        return parameterSets;
    }

    @Parameter(0)
    public String connectorName;

    @Parameter(1)
    public boolean useOpenSSL;

    @Parameter(2)
    public String sslImplementationName;

    private final StandardServer nativeLibraryOwner = new StandardServer();
    private LifecycleListener nativeLibraryListener;
    private SSLContext serverContext;
    private SSLEngine client;
    private SSLEngine server;
    private ByteBuffer clientToServer;
    private ByteBuffer serverToClient;
    private ByteBuffer plainText;


    @After
    public void tearDown() {
        if (serverContext != null) {
            serverContext.destroy();
        }
        if (nativeLibraryListener != null) {
            nativeLibraryListener.lifecycleEvent(
                    new LifecycleEvent(nativeLibraryOwner, Lifecycle.AFTER_DESTROY_EVENT, null));
        }
    }


    @Test
    public void testReadAfterCloseNotifyTls13() throws Exception {
        doTestReadAfterCloseNotify(Constants.SSL_PROTO_TLSv1_3);
    }


    @Test
    public void testReadAfterCloseNotifyTls12() throws Exception {
        doTestReadAfterCloseNotify(Constants.SSL_PROTO_TLSv1_2);
    }


    private void doTestReadAfterCloseNotify(String protocol) throws Exception {
        handshake(protocol);
        receiveCloseNotify();

        // The close continues to be reported, there is no more data to wait for
        plainText.clear();
        SSLEngineResult result = server.unwrap(ByteBuffer.allocate(0), plainText);
        Assert.assertEquals(Status.CLOSED, result.getStatus());
        Assert.assertEquals(0, result.bytesProduced());
    }


    /*
     * The engine may report the close with the data or with a later read. No data may be lost either way.
     */
    @Test
    public void testReadDataFollowedByCloseNotify() throws Exception {
        handshake(Constants.SSL_PROTO_TLSv1_3);
        byte[] data = "request".getBytes(StandardCharsets.ISO_8859_1);
        SSLEngineResult result = client.wrap(ByteBuffer.wrap(data), clientToServer);
        Assert.assertEquals(Status.OK, result.getStatus());
        client.closeOutbound();
        result = client.wrap(ByteBuffer.allocate(0), clientToServer);
        Assert.assertEquals(Status.CLOSED, result.getStatus());

        clientToServer.flip();
        plainText.clear();
        result = server.unwrap(clientToServer, plainText);
        if (result.getStatus() == Status.OK) {
            result = server.unwrap(clientToServer, plainText);
        }
        Assert.assertEquals(Status.CLOSED, result.getStatus());
        Assert.assertFalse(clientToServer.hasRemaining());
        plainText.flip();
        byte[] received = new byte[plainText.remaining()];
        plainText.get(received);
        Assert.assertArrayEquals(data, received);

        plainText.clear();
        result = server.unwrap(ByteBuffer.allocate(0), plainText);
        Assert.assertEquals(Status.CLOSED, result.getStatus());
        Assert.assertEquals(0, result.bytesProduced());
    }


    @Test
    public void testWriteAfterCloseNotifyTls13() throws Exception {
        handshake(Constants.SSL_PROTO_TLSv1_3);
        receiveCloseNotify();

        byte[] data = "response".getBytes(StandardCharsets.ISO_8859_1);
        SSLEngineResult result = server.wrap(ByteBuffer.wrap(data), serverToClient);
        Assert.assertEquals(Status.OK, result.getStatus());
        Assert.assertEquals(data.length, result.bytesConsumed());

        // The client has only closed its own output so it reads the data
        serverToClient.flip();
        plainText.clear();
        result = client.unwrap(serverToClient, plainText);
        Assert.assertEquals(Status.OK, result.getStatus());
        plainText.flip();
        byte[] received = new byte[plainText.remaining()];
        plainText.get(received);
        Assert.assertArrayEquals(data, received);
    }


    @Test
    public void testWriteAfterCloseNotifyTls12() throws Exception {
        handshake(Constants.SSL_PROTO_TLSv1_2);
        receiveCloseNotify();

        SSLEngineResult result = server.wrap(ByteBuffer.wrap(new byte[8]), serverToClient);
        Assert.assertEquals(Status.CLOSED, result.getStatus());
    }


    @Test
    public void testWriteAfterCloseOutboundTls13() throws Exception {
        handshake(Constants.SSL_PROTO_TLSv1_3);
        server.closeOutbound();

        SSLEngineResult result = server.wrap(ByteBuffer.wrap(new byte[8]), serverToClient);
        Assert.assertEquals(Status.CLOSED, result.getStatus());
        Assert.assertEquals(0, result.bytesConsumed());
    }


    private void receiveCloseNotify() throws Exception {
        client.closeOutbound();
        SSLEngineResult result = client.wrap(ByteBuffer.allocate(0), clientToServer);
        Assert.assertEquals(Status.CLOSED, result.getStatus());
        clientToServer.flip();
        plainText.clear();
        result = server.unwrap(clientToServer, plainText);
        clientToServer.compact();
        Assert.assertEquals(Status.CLOSED, result.getStatus());
        Assert.assertEquals(0, result.bytesProduced());
        Assert.assertEquals(0, clientToServer.position());
        Assert.assertTrue(server.isInboundDone());
        Assert.assertFalse(server.isOutboundDone());
    }


    private void handshake(String protocol) throws Exception {
        if (useOpenSSL) {
            if (OpenSSLImplementation.class.getName().equals(sslImplementationName)) {
                nativeLibraryListener = new AprLifecycleListener();
                Assume.assumeTrue(AprLifecycleListener.isAprAvailable());
            } else {
                nativeLibraryListener = new OpenSSLLifecycleListener();
                Assume.assumeTrue(OpenSSLLifecycleListener.isAvailable());
            }
            nativeLibraryListener.lifecycleEvent(
                    new LifecycleEvent(nativeLibraryOwner, Lifecycle.BEFORE_INIT_EVENT, null));
        }

        SSLHostConfig sslHostConfig = new SSLHostConfig();
        sslHostConfig.setProtocols(protocol);
        SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(sslHostConfig, Type.UNDEFINED);
        certificate.setCertificateKeystoreFile(new File(TesterSupport.LOCALHOST_RSA_JKS).getAbsolutePath());
        certificate.setCertificateKeystorePassword(TesterSupport.JKS_PASS);
        sslHostConfig.addCertificate(certificate);
        SSLUtil sslUtil = SSLImplementation.getInstance(sslImplementationName).getSSLUtil(certificate);
        sslHostConfig.setEnabledProtocols(sslUtil.getEnabledProtocols());
        sslHostConfig.setEnabledCiphers(sslUtil.getEnabledCiphers());
        serverContext = sslUtil.createSSLContext(Collections.<String>emptyList());
        serverContext.init(sslUtil.getKeyManagers(), sslUtil.getTrustManagers(), null);
        server = serverContext.createSSLEngine();
        server.setUseClientMode(false);

        javax.net.ssl.SSLContext clientContext = javax.net.ssl.SSLContext.getInstance("TLS");
        clientContext.init(null, TesterSupport.getTrustManagers(), null);
        client = clientContext.createSSLEngine("localhost", 443);
        client.setUseClientMode(true);
        client.setEnabledProtocols(new String[] { protocol });

        int packetSize = Math.max(client.getSession().getPacketBufferSize(), 32 * 1024);
        clientToServer = ByteBuffer.allocate(packetSize * 4);
        serverToClient = ByteBuffer.allocate(packetSize * 4);
        plainText = ByteBuffer.allocate(packetSize);

        client.beginHandshake();
        server.beginHandshake();
        for (int i = 0; i < 1000; i++) {
            boolean clientDone = step(client, clientToServer, serverToClient);
            boolean serverDone = step(server, serverToClient, clientToServer);
            if (clientDone && serverDone && clientToServer.position() == 0 && serverToClient.position() == 0) {
                Assert.assertEquals(protocol, client.getSession().getProtocol());
                return;
            }
        }
        Assert.fail("Handshake did not complete");
    }


    private boolean step(SSLEngine engine, ByteBuffer out, ByteBuffer in) throws Exception {
        switch (engine.getHandshakeStatus()) {
            case NEED_WRAP:
                engine.wrap(ByteBuffer.allocate(0), out);
                return false;
            case NEED_UNWRAP:
                unwrap(engine, in);
                return false;
            case NEED_TASK:
                Runnable task;
                while ((task = engine.getDelegatedTask()) != null) {
                    task.run();
                }
                return false;
            default:
                // Finished or not handshaking. Consume any final message, such as a TLS 1.3 session ticket.
                if (in.position() > 0) {
                    unwrap(engine, in);
                }
                return engine.getHandshakeStatus() == HandshakeStatus.NOT_HANDSHAKING;
        }
    }


    private void unwrap(SSLEngine engine, ByteBuffer in) throws Exception {
        in.flip();
        plainText.clear();
        engine.unwrap(in, plainText);
        in.compact();
    }
}
