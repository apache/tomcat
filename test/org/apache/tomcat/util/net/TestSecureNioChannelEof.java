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

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/**
 * Tests {@link SecureNioChannel#read(ByteBuffer)} and the vectored read when the peer has closed the connection with
 * TLS records still in {@code netInBuffer}. A client may send its request and then half-close, RFC 8446 section 6.1.
 * <p>
 * The peer closes the socket before the read, so the tests do not depend on timing.
 */
public class TestSecureNioChannelEof {

    private static final long TIMEOUT_MS = 10000;

    private TesterSslEnginePair engines;
    private ServerSocketChannel listener;
    private SocketChannel clientSock;
    private SocketChannel serverSock;


    @Before
    public void setUp() throws Exception {
        engines = new TesterSslEnginePair();
        listener = ServerSocketChannel.open();
        listener.bind(new InetSocketAddress("127.0.0.1", 0));
        clientSock = SocketChannel.open(listener.getLocalAddress());
        serverSock = listener.accept();
    }


    @After
    public void tearDown() throws IOException {
        clientSock.close();
        serverSock.close();
        listener.close();
    }


    /*
     * Regression guard: passes with and without the fix.
     */
    @Test(timeout = TIMEOUT_MS)
    public void testEofWithoutData() throws Exception {
        SecureNioChannel ch = newChannel();
        Assert.assertEquals(-1, ch.read(ch.getBufHandler().getReadBuffer()));
        Assert.assertEquals(-1, ch.read(new ByteBuffer[] { ch.getBufHandler().getReadBuffer() }, 0, 1));
    }


    @Test(timeout = TIMEOUT_MS)
    public void testRecordBeforeEof() throws Exception {
        SecureNioChannel ch = newChannel();
        byte[] payload = engines.wrapRecord(1000, ch.netInBuffer);

        ByteBuffer dst = ch.getBufHandler().getReadBuffer();
        Assert.assertEquals(payload.length, ch.read(dst));
        TesterSslEnginePair.assertContent(payload, dst);
        // The EOF is reported once the record has been read
        Assert.assertEquals(-1, ch.read(ch.getBufHandler().getReadBuffer()));
    }


    @Test(timeout = TIMEOUT_MS)
    public void testVectoredRecordBeforeEof() throws Exception {
        SecureNioChannel ch = newChannel();
        byte[] payload = engines.wrapRecord(1000, ch.netInBuffer);

        ByteBuffer dst = ch.getBufHandler().getReadBuffer();
        Assert.assertEquals(payload.length, ch.read(new ByteBuffer[] { dst }, 0, 1));
        TesterSslEnginePair.assertContent(payload, dst);
        Assert.assertEquals(-1, ch.read(new ByteBuffer[] { ch.getBufHandler().getReadBuffer() }, 0, 1));
    }


    /*
     * Regression guard: passes with and without the fix. An incomplete record can never be completed, the EOF must be
     * reported and not 0, which would make the caller wait for more data forever.
     */
    @Test(timeout = TIMEOUT_MS)
    public void testIncompleteRecordAtEof() throws Exception {
        SecureNioChannel ch = newChannel();
        engines.wrapRecord(1000, ch.netInBuffer);
        ch.netInBuffer.position(ch.netInBuffer.position() - 5);

        Assert.assertEquals(-1, ch.read(ch.getBufHandler().getReadBuffer()));
        Assert.assertEquals(-1, ch.read(new ByteBuffer[] { ch.getBufHandler().getReadBuffer() }, 0, 1));
    }


    /*
     * Regression guard: passes with and without the fix. A close_notify without data is reported as EOF.
     */
    @Test(timeout = TIMEOUT_MS)
    public void testCloseNotifyAtEof() throws Exception {
        SecureNioChannel ch = newChannel();
        engines.wrapCloseNotify(ch.netInBuffer);

        Assert.assertEquals(-1, ch.read(ch.getBufHandler().getReadBuffer()));
    }


    @Test(timeout = TIMEOUT_MS)
    public void testVectoredCloseNotifyAtEof() throws Exception {
        SecureNioChannel ch = newChannel();
        engines.wrapCloseNotify(ch.netInBuffer);

        Assert.assertEquals(-1, ch.read(new ByteBuffer[] { ch.getBufHandler().getReadBuffer() }, 0, 1));
    }


    @Test(timeout = TIMEOUT_MS)
    public void testRecordAndCloseNotifyBeforeEof() throws Exception {
        SecureNioChannel ch = newChannel();
        byte[] payload = engines.wrapRecord(1000, ch.netInBuffer);
        engines.wrapCloseNotify(ch.netInBuffer);

        ByteBuffer dst = ch.getBufHandler().getReadBuffer();
        Assert.assertEquals(payload.length, ch.read(dst));
        TesterSslEnginePair.assertContent(payload, dst);
        Assert.assertEquals(-1, ch.read(ch.getBufHandler().getReadBuffer()));
    }


    @Test(timeout = TIMEOUT_MS)
    public void testVectoredRecordAndCloseNotifyBeforeEof() throws Exception {
        SecureNioChannel ch = newChannel();
        byte[] payload = engines.wrapRecord(1000, ch.netInBuffer);
        engines.wrapCloseNotify(ch.netInBuffer);

        ByteBuffer dst = ch.getBufHandler().getReadBuffer();
        Assert.assertEquals(payload.length, ch.read(new ByteBuffer[] { dst }, 0, 1));
        TesterSslEnginePair.assertContent(payload, dst);
        Assert.assertEquals(-1, ch.read(new ByteBuffer[] { ch.getBufHandler().getReadBuffer() }, 0, 1));
    }


    /*
     * The destination only has room for one of the two records, the second is read by the next call.
     */
    @Test(timeout = TIMEOUT_MS)
    public void testTwoRecordsBeforeEof() throws Exception {
        SecureNioChannel ch = newChannel();
        byte[] payload = engines.wrapRecord(1000, ch.netInBuffer);
        engines.wrapRecord(1000, ch.netInBuffer);

        ByteBuffer dst = ByteBuffer.allocate(1500);
        Assert.assertEquals(payload.length, ch.read(dst));
        TesterSslEnginePair.assertContent(payload, dst);
        dst.clear();
        Assert.assertEquals(payload.length, ch.read(dst));
        TesterSslEnginePair.assertContent(payload, dst);
        dst.clear();
        Assert.assertEquals(-1, ch.read(dst));
    }


    @Test(timeout = TIMEOUT_MS)
    public void testVectoredTwoRecordsBeforeEof() throws Exception {
        SecureNioChannel ch = newChannel();
        byte[] payload = engines.wrapRecord(1000, ch.netInBuffer);
        engines.wrapRecord(1000, ch.netInBuffer);

        ByteBuffer dst = ByteBuffer.allocate(1500);
        Assert.assertEquals(payload.length, ch.read(new ByteBuffer[] { dst }, 0, 1));
        TesterSslEnginePair.assertContent(payload, dst);
        dst.clear();
        Assert.assertEquals(payload.length, ch.read(new ByteBuffer[] { dst }, 0, 1));
        TesterSslEnginePair.assertContent(payload, dst);
        dst.clear();
        Assert.assertEquals(-1, ch.read(new ByteBuffer[] { dst }, 0, 1));
    }


    /*
     * The client sends close_notify but the connection is still open.
     */
    @Test(timeout = TIMEOUT_MS)
    public void testVectoredRecordAndCloseNotify() throws Exception {
        SecureNioChannel ch = newChannelNoEof();
        byte[] payload = engines.wrapRecord(1000, ch.netInBuffer);
        engines.wrapCloseNotify(ch.netInBuffer);

        ByteBuffer dst = ch.getBufHandler().getReadBuffer();
        Assert.assertEquals(payload.length, ch.read(new ByteBuffer[] { dst }, 0, 1));
        TesterSslEnginePair.assertContent(payload, dst);
    }


    private SecureNioChannel newChannel() throws IOException {
        // Blocking, so that a read after the close reports the EOF without polling
        serverSock.configureBlocking(true);
        clientSock.close();
        return newChannel(null);
    }


    private SecureNioChannel newChannelNoEof() throws IOException {
        // Nothing is sent or closed, so a read of the socket returns 0
        serverSock.configureBlocking(false);
        return newChannel(null);
    }


    private SecureNioChannel newChannel(Void unused) {
        int appSize = engines.getApplicationBufferSize();
        SecureNioChannel ch = new SecureNioChannel(new SocketBufferHandler(appSize, appSize, false), new NioEndpoint());
        ch.sc = serverSock;
        ch.sslEngine = engines.getServer();
        ch.handshakeComplete = true;
        return ch;
    }
}
