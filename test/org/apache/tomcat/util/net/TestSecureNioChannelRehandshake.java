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
import java.net.SocketTimeoutException;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

/*
 * The server requests a renegotiation and the client never responds, so the server waits for the client until the
 * wait is ended by a timeout.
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
        SecureNioChannel ch = newChannel();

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


    private SecureNioChannel newChannel() {
        int appSize = engines.getApplicationBufferSize();
        return engines.newServerChannel(new SocketBufferHandler(appSize, appSize, false), serverSock);
    }
}
