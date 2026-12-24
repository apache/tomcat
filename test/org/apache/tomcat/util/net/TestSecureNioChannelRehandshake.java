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
import java.io.InterruptedIOException;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/*
 * The server requests a renegotiation and the client never responds, so the server waits for the client until the
 * wait is ended by a timeout or by an interrupt.
 */
public class TestSecureNioChannelRehandshake {

    private static final long TEST_TIMEOUT_MS = 30000;

    private static final long HANDSHAKE_TIMEOUT_MS = 200;

    private TesterSslEnginePair engines;
    private ServerSocketChannel listener;
    private SocketChannel clientSock;
    private SocketChannel serverSock;


    @Before
    public void setUp() throws Exception {
        // TLS 1.3 does not support renegotiation
        engines = new TesterSslEnginePair(Constants.SSL_PROTO_TLSv1_2);
        listener = ServerSocketChannel.open();
        listener.bind(new InetSocketAddress("127.0.0.1", 0));
        clientSock = SocketChannel.open(listener.getLocalAddress());
        serverSock = listener.accept();
        serverSock.configureBlocking(false);
    }


    @After
    public void tearDown() throws IOException {
        // Closing the client also ends a renegotiation that is still waiting for it
        clientSock.close();
        serverSock.close();
        listener.close();
    }


    @Test(timeout = TEST_TIMEOUT_MS)
    public void testTimeout() throws Exception {
        WaitingChannel ch = newChannel();

        long start = System.nanoTime();
        try {
            ch.rehandshake(HANDSHAKE_TIMEOUT_MS);
            Assert.fail("The renegotiation completed without a response from the client");
        } catch (SocketTimeoutException ste) {
            // Expected
        }
        long elapsed = System.nanoTime() - start;

        Assert.assertTrue("Timed out after [" + TimeUnit.NANOSECONDS.toMillis(elapsed) + "] ms",
                elapsed >= TimeUnit.MILLISECONDS.toNanos(HANDSHAKE_TIMEOUT_MS));
        Assert.assertFalse(serverSock.isOpen());
    }


    @Test(timeout = TEST_TIMEOUT_MS)
    public void testInterruptWithTimeout() throws Exception {
        // Longer than the test so the wait is not ended by the timeout
        doTestInterrupt(2 * TEST_TIMEOUT_MS);
    }


    @Test(timeout = TEST_TIMEOUT_MS)
    public void testInterruptWithZeroTimeout() throws Exception {
        doTestInterrupt(0);
    }


    @Test(timeout = TEST_TIMEOUT_MS)
    public void testInterruptWithoutTimeout() throws Exception {
        doTestInterrupt(-1);
    }


    /*
     * Once a thread has been interrupted, Selector.select() returns at once every time it is called. The renegotiation
     * must fail rather than call it again.
     */
    private void doTestInterrupt(long timeout) throws Exception {
        WaitingChannel ch = newChannel();

        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicBoolean interruptStatus = new AtomicBoolean();
        Thread handshaker = new Thread(() -> {
            try {
                ch.rehandshake(timeout);
            } catch (Throwable t) {
                failure.set(t);
            }
            interruptStatus.set(Thread.currentThread().isInterrupted());
        });
        handshaker.start();

        // The request to renegotiate has been sent. The next thing the thread does is wait for the client.
        Assert.assertTrue(ch.waiting.await(10, TimeUnit.SECONDS));
        handshaker.interrupt();
        handshaker.join(5000);

        Assert.assertFalse("The renegotiation continued after the thread was interrupted", handshaker.isAlive());
        Assert.assertNotNull("The renegotiation completed without a response from the client", failure.get());
        Assert.assertEquals(InterruptedIOException.class, failure.get().getClass());
        Assert.assertTrue("The interrupt status of the thread was cleared", interruptStatus.get());
        Assert.assertEquals("The handshake was retried after the thread was interrupted", 1, ch.handshakeCalls.get());
        Assert.assertFalse(serverSock.isOpen());
    }


    private WaitingChannel newChannel() {
        int appSize = engines.getApplicationBufferSize();
        WaitingChannel ch = new WaitingChannel(new SocketBufferHandler(appSize, appSize, false));
        engines.initServerChannel(ch, serverSock);
        return ch;
    }


    /*
     * Records the attempts to progress the handshake. Each attempt that does not complete the handshake is followed
     * by a wait for the client.
     */
    private static class WaitingChannel extends SecureNioChannel {

        private final AtomicInteger handshakeCalls = new AtomicInteger();
        private final CountDownLatch waiting = new CountDownLatch(1);

        WaitingChannel(SocketBufferHandler bufferHandler) {
            super(bufferHandler, new NioEndpoint());
        }

        @Override
        public int handshake(boolean read, boolean write) throws IOException {
            try {
                return super.handshake(read, write);
            } finally {
                handshakeCalls.incrementAndGet();
                waiting.countDown();
            }
        }
    }
}
