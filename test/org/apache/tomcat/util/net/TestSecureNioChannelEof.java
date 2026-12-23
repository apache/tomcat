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
import java.util.Arrays;
import java.util.Collection;

import javax.net.ssl.SSLEngineResult.Status;

import org.junit.After;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameter;

import org.apache.tomcat.util.res.StringManager;

/**
 * Tests {@link SecureNioChannel#read(ByteBuffer)} and the vectored read when the client has sent a close_notify or has
 * closed the connection with TLS records still in {@code netInBuffer}. A client may send its request and then
 * half-close, RFC 8446 section 6.1.
 * <p>
 * Each test writes its TLS records straight into the channel's {@code netInBuffer} and any close of the socket happens
 * before the read, so the tests do not depend on timing.
 * <p>
 * The tests are run with the JSSE engine, which processes one record for each unwrap, and with that engine wrapped so
 * that it consumes and processes its input the way the OpenSSL based engines do.
 */
@RunWith(Parameterized.class)
public class TestSecureNioChannelEof {

    private static final StringManager sm = StringManager.getManager(SecureNioChannel.class);

    private static final long TIMEOUT_MS = 10000;

    @Parameterized.Parameters(name = "vectored [{0}], buffering engine [{1}]")
    public static Collection<Object[]> parameters() {
        return Arrays.asList(new Object[] { Boolean.FALSE, Boolean.FALSE }, new Object[] { Boolean.TRUE, Boolean.FALSE },
                new Object[] { Boolean.FALSE, Boolean.TRUE }, new Object[] { Boolean.TRUE, Boolean.TRUE });
    }

    @Parameter(0)
    public boolean vectored;

    @Parameter(1)
    public boolean bufferingEngine;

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
        SecureNioChannel ch = newChannelAtEof();

        Assert.assertEquals(-1, read(ch, ch.getBufHandler().getReadBuffer()));
    }


    @Test(timeout = TIMEOUT_MS)
    public void testRecordBeforeEof() throws Exception {
        SecureNioChannel ch = newChannelAtEof();
        byte[] payload = engines.wrapRecord(1000, ch.netInBuffer);

        ByteBuffer dst = ch.getBufHandler().getReadBuffer();
        Assert.assertEquals(payload.length, read(ch, dst));
        TesterSslEnginePair.assertContent(payload, dst);
        dst.clear();
        // The EOF is reported once the record has been read
        Assert.assertEquals(-1, read(ch, dst));
    }


    /*
     * Regression guard: passes with and without the fix. An incomplete record can never be completed, the EOF must be
     * reported and not 0, which would make the caller wait for more data forever.
     */
    @Test(timeout = TIMEOUT_MS)
    public void testIncompleteRecordAtEof() throws Exception {
        SecureNioChannel ch = newChannelAtEof();
        engines.wrapRecord(1000, ch.netInBuffer);
        ch.netInBuffer.position(ch.netInBuffer.position() - 5);

        ByteBuffer dst = ch.getBufHandler().getReadBuffer();
        Assert.assertEquals(-1, read(ch, dst));
        Assert.assertEquals(0, dst.position());
    }


    /*
     * A close_notify without data is reported as EOF.
     */
    @Test(timeout = TIMEOUT_MS)
    public void testCloseNotifyAtEof() throws Exception {
        SecureNioChannel ch = newChannelAtEof();
        engines.wrapCloseNotify(ch.netInBuffer);

        Assert.assertEquals(-1, read(ch, ch.getBufHandler().getReadBuffer()));
    }


    @Test(timeout = TIMEOUT_MS)
    public void testRecordAndCloseNotifyBeforeEof() throws Exception {
        SecureNioChannel ch = newChannelAtEof();
        byte[] payload = engines.wrapRecord(1000, ch.netInBuffer);
        engines.wrapCloseNotify(ch.netInBuffer);

        ByteBuffer dst = ch.getBufHandler().getReadBuffer();
        Assert.assertEquals(payload.length, read(ch, dst));
        TesterSslEnginePair.assertContent(payload, dst);
        dst.clear();
        Assert.assertEquals(-1, read(ch, dst));
    }


    /*
     * The destination only has room for one of the two records, the second is read by the next call. A buffering
     * engine holds the second record, so that call finds the EOF and nothing in netInBuffer.
     */
    @Test(timeout = TIMEOUT_MS)
    public void testTwoRecordsBeforeEof() throws Exception {
        SecureNioChannel ch = newChannelAtEof();
        byte[] payload = engines.wrapRecord(1000, ch.netInBuffer);
        engines.wrapRecord(1000, ch.netInBuffer);

        ByteBuffer dst = ByteBuffer.allocate(1500);
        Assert.assertEquals(payload.length, read(ch, dst));
        TesterSslEnginePair.assertContent(payload, dst);
        dst.clear();
        Assert.assertEquals(payload.length, read(ch, dst));
        TesterSslEnginePair.assertContent(payload, dst);
        dst.clear();
        Assert.assertEquals(-1, read(ch, dst));
    }


    /*
     * The destination has no room so the vectored read places the record in the socket read buffer. The caller reads
     * the record from there so the EOF must not be reported yet.
     */
    @Test(timeout = TIMEOUT_MS)
    public void testRecordSpilledBeforeEof() throws Exception {
        Assume.assumeTrue(vectored);

        SecureNioChannel ch = newChannelAtEof();
        byte[] payload = engines.wrapRecord(1000, ch.netInBuffer);

        Assert.assertEquals(0, read(ch, ByteBuffer.allocate(0)));
        TesterSslEnginePair.assertContent(payload, ch.getBufHandler().getReadBuffer());
        Assert.assertEquals(-1, read(ch, ByteBuffer.allocate(0)));
    }


    /*
     * The client sends its data and a close_notify but the connection is still open. The EOF is reported once the data
     * has been read.
     */
    @Test(timeout = TIMEOUT_MS)
    public void testRecordAndCloseNotify() throws Exception {
        SecureNioChannel ch = newOpenChannel();
        byte[] payload = engines.wrapRecord(1000, ch.netInBuffer);
        engines.wrapCloseNotify(ch.netInBuffer);

        ByteBuffer dst = ch.getBufHandler().getReadBuffer();
        Assert.assertEquals(payload.length, read(ch, dst));
        TesterSslEnginePair.assertContent(payload, dst);
        dst.clear();
        Assert.assertEquals(-1, read(ch, dst));
    }


    /*
     * As testRecordSpilledBeforeEof() but the record is followed by a close_notify and the connection is still open. A
     * buffering engine reports the close with the record.
     */
    @Test(timeout = TIMEOUT_MS)
    public void testRecordSpilledAndCloseNotify() throws Exception {
        Assume.assumeTrue(vectored);

        SecureNioChannel ch = newOpenChannel();
        byte[] payload = engines.wrapRecord(1000, ch.netInBuffer);
        engines.wrapCloseNotify(ch.netInBuffer);

        Assert.assertEquals(0, read(ch, ByteBuffer.allocate(0)));
        ByteBuffer readBuffer = ch.getBufHandler().getReadBuffer();
        TesterSslEnginePair.assertContent(payload, readBuffer);
        // The caller reads the record from the socket read buffer before it reads from the channel again
        readBuffer.clear();
        // Without room for a full record, the JSSE engine reports an overflow before it reads the close_notify
        Assert.assertEquals(-1, read(ch, ByteBuffer.allocate(10)));
    }


    /*
     * The destination has room for part of the record so the vectored read places the rest in the socket read buffer.
     * Only the part placed in the destination is counted.
     */
    @Test(timeout = TIMEOUT_MS)
    public void testRecordPartlySpilledAndCloseNotify() throws Exception {
        Assume.assumeTrue(vectored);

        SecureNioChannel ch = newOpenChannel();
        byte[] payload = engines.wrapRecord(1000, ch.netInBuffer);
        engines.wrapCloseNotify(ch.netInBuffer);

        ByteBuffer dst = ByteBuffer.allocate(10);
        Assert.assertEquals(10, read(ch, dst));
        TesterSslEnginePair.assertContent(Arrays.copyOf(payload, 10), dst);
        ByteBuffer readBuffer = ch.getBufHandler().getReadBuffer();
        TesterSslEnginePair.assertContent(Arrays.copyOfRange(payload, 10, payload.length), readBuffer);
        // The caller reads the rest from the socket read buffer before it reads from the channel again
        readBuffer.clear();
        // Without room for a full record, the JSSE engine reports an overflow before it reads the close_notify
        Assert.assertEquals(-1, read(ch, ByteBuffer.allocate(10)));
    }


    /*
     * A close_notify without data is reported as EOF while the connection is still open.
     */
    @Test(timeout = TIMEOUT_MS)
    public void testCloseNotify() throws Exception {
        SecureNioChannel ch = newOpenChannel();
        engines.wrapCloseNotify(ch.netInBuffer);

        ByteBuffer dst = ch.getBufHandler().getReadBuffer();
        Assert.assertEquals(-1, read(ch, dst));
        Assert.assertEquals(-1, read(ch, dst));
    }


    /*
     * The socket read buffer is only checked for spilled data when the read has used it. A caller that has read all of
     * the data from that buffer leaves it with a position that is not zero.
     */
    @Test(timeout = TIMEOUT_MS)
    public void testCloseNotifyAfterReadBufferUsed() throws Exception {
        SecureNioChannel ch = newOpenChannel();
        engines.wrapCloseNotify(ch.netInBuffer);
        ByteBuffer readBuffer = ch.getBufHandler().getReadBuffer();
        readBuffer.put((byte) 'a');
        ch.getBufHandler().configureReadBufferForRead();
        readBuffer.get();

        Assert.assertEquals(-1, read(ch, ByteBuffer.allocate(engines.getApplicationBufferSize())));
    }


    /*
     * Regression guard: passes with and without the fix. Anything received after a close_notify is not read. It is
     * reported as a failure. A buffering engine consumes the trailing data so the channel never sees it.
     */
    @Test(timeout = TIMEOUT_MS)
    public void testDataAfterCloseNotify() throws Exception {
        Assume.assumeFalse(bufferingEngine);

        SecureNioChannel ch = newOpenChannel();
        engines.wrapCloseNotify(ch.netInBuffer);
        ch.netInBuffer.put(new byte[5]);

        try {
            read(ch, ch.getBufHandler().getReadBuffer());
            Assert.fail("Expected IOException");
        } catch (IOException ioe) {
            // The expected message is looked up so the check does not depend on the locale
            Assert.assertEquals(sm.getString("channel.nio.ssl.unwrapFail", Status.CLOSED), ioe.getMessage());
        }
    }


    private int read(SecureNioChannel ch, ByteBuffer dst) throws IOException {
        if (vectored) {
            return (int) ch.read(new ByteBuffer[] { dst }, 0, 1);
        }
        return ch.read(dst);
    }


    private SecureNioChannel newChannelAtEof() throws IOException {
        // Blocking, so that a read after the close reports the EOF without polling
        serverSock.configureBlocking(true);
        clientSock.close();
        return newChannel();
    }


    private SecureNioChannel newOpenChannel() throws IOException {
        // Nothing is sent or closed, so a read of the socket returns 0
        serverSock.configureBlocking(false);
        return newChannel();
    }


    private SecureNioChannel newChannel() {
        int appSize = engines.getApplicationBufferSize();
        SecureNioChannel ch = engines.newServerChannel(new SocketBufferHandler(appSize, appSize, false), serverSock);
        if (bufferingEngine) {
            ch.sslEngine = new TesterBufferingSslEngine(ch.sslEngine);
        }
        return ch;
    }
}
