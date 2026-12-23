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

import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.AsynchronousServerSocketChannel;
import java.nio.channels.AsynchronousSocketChannel;
import java.nio.channels.CompletionHandler;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.After;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameter;

/**
 * Tests the reads of {@link SecureNio2Channel} when the client has sent a close_notify. A client may send its request
 * and then half-close, RFC 8446 section 6.1.
 * <p>
 * Each test writes its TLS records straight into the channel's {@code netInBuffer}. The tests are run with the JSSE
 * engine, which processes one record for each unwrap, and with that engine wrapped so that it consumes and processes
 * its input the way the OpenSSL based engines do.
 */
@RunWith(Parameterized.class)
public class TestSecureNio2ChannelEof {

    private static final long TIMEOUT_SECONDS = 10;

    private enum ReadType {
        FUTURE,
        HANDLER,
        VECTORED
    }

    @Parameterized.Parameters(name = "{0}, buffering engine [{1}]")
    public static Collection<Object[]> parameters() {
        List<Object[]> parameterSets = new ArrayList<>();
        for (ReadType readType : ReadType.values()) {
            parameterSets.add(new Object[] { readType, Boolean.FALSE });
            parameterSets.add(new Object[] { readType, Boolean.TRUE });
        }
        return parameterSets;
    }

    @Parameter(0)
    public ReadType readType;

    @Parameter(1)
    public boolean bufferingEngine;

    private TesterSslEnginePair engines;
    private AsynchronousServerSocketChannel listener;
    private AsynchronousSocketChannel clientSock;
    private AsynchronousSocketChannel serverSock;


    @Before
    public void setUp() throws Exception {
        engines = new TesterSslEnginePair();
        listener = AsynchronousServerSocketChannel.open();
        listener.bind(new InetSocketAddress("127.0.0.1", 0));
        clientSock = AsynchronousSocketChannel.open();
        clientSock.connect(listener.getLocalAddress()).get();
        serverSock = listener.accept().get();
    }


    @After
    public void tearDown() throws IOException {
        clientSock.close();
        serverSock.close();
        listener.close();
    }


    /*
     * A close_notify without data is reported as EOF.
     */
    @Test
    public void testCloseNotify() throws Exception {
        SecureNio2Channel ch = newChannel();
        engines.wrapCloseNotify(ch.netInBuffer);

        Assert.assertEquals(-1, read(ch, ch.getBufHandler().getReadBuffer()));
    }


    /*
     * The data sent before the close_notify is read. A buffering engine reports the close with the data. The EOF is
     * reported by the next read although the connection is still open.
     */
    @Test
    public void testRecordAndCloseNotify() throws Exception {
        SecureNio2Channel ch = newChannel();
        byte[] payload = engines.wrapRecord(1000, ch.netInBuffer);
        engines.wrapCloseNotify(ch.netInBuffer);

        ByteBuffer dst = ch.getBufHandler().getReadBuffer();
        Assert.assertEquals(payload.length, read(ch, dst));
        TesterSslEnginePair.assertContent(payload, dst);
        dst.clear();
        Assert.assertEquals(-1, read(ch, dst));
    }


    /*
     * As testRecordAndCloseNotify() but the client has also closed the connection. The EOF is reported once the data
     * has been read.
     */
    @Test
    public void testRecordAndCloseNotifyBeforeEof() throws Exception {
        clientSock.close();
        SecureNio2Channel ch = newChannel();
        byte[] payload = engines.wrapRecord(1000, ch.netInBuffer);
        engines.wrapCloseNotify(ch.netInBuffer);

        ByteBuffer dst = ch.getBufHandler().getReadBuffer();
        Assert.assertEquals(payload.length, read(ch, dst));
        TesterSslEnginePair.assertContent(payload, dst);
        dst.clear();
        Assert.assertEquals(-1, read(ch, dst));
    }


    /*
     * The destination has no room so the vectored read places the record in the socket read buffer. The caller reads
     * the record from there so the EOF must not be reported until the next read.
     */
    @Test
    public void testRecordSpilledAndCloseNotify() throws Exception {
        Assume.assumeTrue(readType == ReadType.VECTORED);

        SecureNio2Channel ch = newChannel();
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
    @Test
    public void testRecordPartlySpilledAndCloseNotify() throws Exception {
        Assume.assumeTrue(readType == ReadType.VECTORED);

        SecureNio2Channel ch = newChannel();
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
     * Returns the number of bytes read or -1 for EOF, however the type of read being tested reports it.
     */
    private long read(SecureNio2Channel ch, ByteBuffer dst) throws Exception {
        if (readType == ReadType.FUTURE) {
            return ch.read(dst).get(TIMEOUT_SECONDS, TimeUnit.SECONDS).longValue();
        }

        final CountDownLatch done = new CountDownLatch(1);
        final AtomicLong read = new AtomicLong();
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        if (readType == ReadType.HANDLER) {
            ch.read(dst, TIMEOUT_SECONDS, TimeUnit.SECONDS, null, new CompletionHandler<Integer,Object>() {
                @Override
                public void completed(Integer result, Object attachment) {
                    read.set(result.longValue());
                    done.countDown();
                }

                @Override
                public void failed(Throwable exc, Object attachment) {
                    failure.set(exc);
                    done.countDown();
                }
            });
        } else {
            ch.read(new ByteBuffer[] { dst }, 0, 1, TIMEOUT_SECONDS, TimeUnit.SECONDS, null,
                    new CompletionHandler<Long,Object>() {
                        @Override
                        public void completed(Long result, Object attachment) {
                            read.set(result.longValue());
                            done.countDown();
                        }

                        @Override
                        public void failed(Throwable exc, Object attachment) {
                            failure.set(exc);
                            done.countDown();
                        }
                    });
        }
        Assert.assertTrue(done.await(TIMEOUT_SECONDS * 2, TimeUnit.SECONDS));
        Throwable t = failure.get();
        if (t instanceof EOFException) {
            return -1;
        }
        Assert.assertNull(String.valueOf(t), t);
        return read.get();
    }


    private SecureNio2Channel newChannel() throws Exception {
        int appSize = engines.getApplicationBufferSize();
        SecureNio2Channel ch = engines.newServerChannel(new SocketBufferHandler(appSize, appSize, false), serverSock);
        if (bufferingEngine) {
            ch.sslEngine = new TesterBufferingSslEngine(ch.sslEngine);
        }
        return ch;
    }
}
