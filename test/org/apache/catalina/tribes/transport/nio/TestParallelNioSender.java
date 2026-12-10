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
package org.apache.catalina.tribes.transport.nio;

import java.io.IOException;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.channels.SelectableChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.spi.AbstractSelectableChannel;
import java.nio.channels.spi.AbstractSelectionKey;
import java.nio.channels.spi.AbstractSelector;
import java.nio.channels.spi.SelectorProvider;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import org.junit.After;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

import org.apache.catalina.tribes.Channel;
import org.apache.catalina.tribes.ChannelException;
import org.apache.catalina.tribes.io.ChannelData;
import org.apache.catalina.tribes.membership.MemberImpl;
import org.apache.catalina.tribes.transport.TribesSslContext;

public class TestParallelNioSender {

    private TribesSslContext sslContext;
    private ServerSocket serverSocket;
    private Thread acceptThread;
    private final List<Socket> acceptedSockets = new ArrayList<>();
    private volatile boolean running = true;

    @Before
    public void setUp() throws Exception {
        try {
            sslContext = new TribesSslContext("tribes-test",
                    "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f", "SHA256", "TLSv1.3");
        } catch (Exception e) {
            Assume.assumeNoException(e);
        }

        serverSocket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        acceptThread = new Thread(() -> {
            while (running) {
                try {
                    Socket socket = serverSocket.accept();
                    synchronized (acceptedSockets) {
                        acceptedSockets.add(socket);
                    }
                } catch (IOException e) {
                    // Server socket closed
                }
            }
        });
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    @After
    public void tearDown() throws Exception {
        running = false;
        if (serverSocket != null) {
            serverSocket.close();
        }
        if (acceptThread != null) {
            acceptThread.join(5000);
        }
        synchronized (acceptedSockets) {
            for (Socket socket : acceptedSockets) {
                socket.close();
            }
        }
        if (sslContext != null) {
            sslContext.close();
        }
    }

    /*
     * A secure send submits one task per destination before waiting for any of them. Each task blocks on network I/O,
     * so all tasks are usually still running while the remaining submissions are made. The executor must be able to
     * accept a task for every destination rather than rejecting submissions once a fixed number of threads are in use.
     */
    @Test
    public void testSecureSendMoreDestinationsThanProcessors() throws Exception {
        ParallelNioSender sender = new ParallelNioSender();
        try {
            sender.setSslContext(sslContext);
            sender.setTimeout(1000);
            sender.setMaxRetryAttempts(0);

            int count = Runtime.getRuntime().availableProcessors() + 2;
            MemberImpl[] members = new MemberImpl[count];
            for (int i = 0; i < count; i++) {
                MemberImpl member = new MemberImpl("127.0.0.1", 40000 + i, 0);
                member.setSecurePort(serverSocket.getLocalPort());
                members[i] = member;
            }

            ChannelData msg = new ChannelData(true);
            msg.setOptions(Channel.SEND_OPTIONS_SECURE);

            try {
                sender.sendMessage(members, msg);
                Assert.fail("Expected the secure send to report a failure");
            } catch (ChannelException ce) {
                Assert.assertEquals("All destinations should be reported as faulty", count,
                        ce.getFaultyMembers().length);
            }
        } finally {
            sender.disconnect();
        }
    }

    /*
     * When selecting fails, the exception created for the failure is also the exception that holds the faulty members.
     * It must not also be the cause of those members since formatting its message would then never complete.
     */
    @Test
    public void testSelectFailureMessage() throws Exception {
        ParallelNioSender sender = new ParallelNioSender();
        try {
            sender.setTimeout(5000);
            sender.setMaxRetryAttempts(0);
            replaceSelector(sender, new FailingSelector());

            MemberImpl member = new MemberImpl("127.0.0.1", serverSocket.getLocalPort(), 0);
            ChannelData msg = new ChannelData(true);

            try {
                sender.sendMessage(new MemberImpl[] { member }, msg);
                Assert.fail("Expected the send to report a failure");
            } catch (ChannelException ce) {
                Assert.assertEquals(1, ce.getFaultyMembers().length);
                Assert.assertNotSame(ce, ce.getFaultyMembers()[0].getCause());
                String message = ce.getMessage();
                Assert.assertTrue(message, message.contains("injected select failure"));
                Assert.assertNotNull(ce.toString());
            }
        } finally {
            sender.disconnect();
        }
    }


    private static void replaceSelector(ParallelNioSender sender, Selector selector) throws Exception {
        Field stateField = ParallelNioSender.class.getDeclaredField("state");
        stateField.setAccessible(true);
        Object state = stateField.get(sender);
        Field selectorField = state.getClass().getDeclaredField("selector");
        selectorField.setAccessible(true);
        ((Selector) selectorField.get(state)).close();
        selectorField.set(state, selector);
    }


    /*
     * Accepts registrations but fails when selecting.
     */
    private static class FailingSelector extends AbstractSelector {

        FailingSelector() {
            super(SelectorProvider.provider());
        }

        @Override
        protected void implCloseSelector() {
            // NO-OP
        }

        @Override
        protected SelectionKey register(AbstractSelectableChannel ch, int ops, Object att) {
            SelectionKey key = new StubSelectionKey(ch, this);
            key.interestOps(ops);
            key.attach(att);
            return key;
        }

        @Override
        public Set<SelectionKey> keys() {
            return Collections.emptySet();
        }

        @Override
        public Set<SelectionKey> selectedKeys() {
            return Collections.emptySet();
        }

        @Override
        public int selectNow() {
            return 0;
        }

        @Override
        public int select(long timeout) throws IOException {
            throw new IOException("injected select failure");
        }

        @Override
        public int select() throws IOException {
            throw new IOException("injected select failure");
        }

        @Override
        public Selector wakeup() {
            return this;
        }
    }


    private static class StubSelectionKey extends AbstractSelectionKey {

        private final SelectableChannel channel;
        private final Selector selector;
        private volatile int interestOps;

        StubSelectionKey(SelectableChannel channel, Selector selector) {
            this.channel = channel;
            this.selector = selector;
        }

        @Override
        public SelectableChannel channel() {
            return channel;
        }

        @Override
        public Selector selector() {
            return selector;
        }

        @Override
        public int interestOps() {
            return interestOps;
        }

        @Override
        public SelectionKey interestOps(int ops) {
            interestOps = ops;
            return this;
        }

        @Override
        public int readyOps() {
            return 0;
        }
    }
}
