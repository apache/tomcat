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
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;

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
}
