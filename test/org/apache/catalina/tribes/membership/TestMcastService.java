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
package org.apache.catalina.tribes.membership;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.net.BindException;
import java.net.InetAddress;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.tribes.Channel;
import org.apache.catalina.tribes.ChannelException;
import org.apache.catalina.tribes.TesterUtil;
import org.apache.catalina.tribes.group.GroupChannel;
import org.apache.catalina.tribes.io.ChannelData;
import org.apache.catalina.tribes.io.XByteBuffer;

public class TestMcastService {

    private static final int MAX_START_ATTEMPTS = 5;

    /*
     * The multicast port has to be known in advance so it cannot be left to the operating system. That leaves a window
     * between finding a free port and the service binding it in which something else may take it. If that happens,
     * pick another port and try again.
     */
    @SuppressWarnings("null")
    private static McastService startService(Properties props) throws Exception {
        BindException lastFailure = null;
        for (int attempt = 0; attempt < MAX_START_ATTEMPTS; attempt++) {
            props.setProperty("mcastPort", String.valueOf(TesterUtil.getFreeUdpPort()));

            GroupChannel channel = new GroupChannel();
            channel.setName("TestMcastService-" + System.nanoTime());

            McastService service = new McastService();
            service.setChannel(channel);
            service.setProperties(props);
            try {
                service.start(Channel.MBR_TX_SEQ);
                return service;
            } catch (BindException e) {
                lastFailure = e;
            }
        }
        throw lastFailure;
    }


    /*
     * The shutdown message that stop() broadcasts routinely fails when the network device is down or the socket is
     * already broken. That must not skip leaving the multicast group and closing the socket, nor prevent the service
     * facade from releasing its implementation.
     */
    @Test(timeout = 60000)
    public void testStopWithFailingShutdownSendCompletes() throws Exception {
        StringBuilder properties = new StringBuilder();
        properties.append("mcastAddress=228.0.0.4\n");
        properties.append("tcpListenHost=127.0.0.1\n");
        properties.append("tcpListenPort=").append(0).append("\n");
        properties.append("tcpSecurePort=0\n");
        properties.append("udpListenPort=0\n");
        properties.append("mcastFrequency=100\n");
        properties.append("memberDropTime=3000\n");
        properties.append("recoveryEnabled=false\n");
        properties.append("recoveryCounter=10\n");
        properties.append("recoverySleepTime=3000\n");

        Properties props = new Properties();
        props.load(new ByteArrayInputStream(properties.toString().getBytes("UTF-8")));
        McastService service = startService(props);

        McastServiceImpl impl = service.impl;
        Assert.assertNotNull(impl);

        // Break the socket so that the shutdown message cannot be sent
        impl.socket.close();

        // Stop must complete and release the implementation despite the failing shutdown send
        service.stop(Channel.MBR_TX_SEQ);

        Assert.assertNull("the membership implementation must be released on stop", service.impl);
    }

    /*
     * A receiver or sender thread that reaches the recovery threshold after a full stop has
     * detached the channel must not break recovery: the recovery thread name is built from
     * the channel, and a failure after the running flag has been claimed would otherwise
     * leave the flag set for the lifetime of the JVM, permanently disabling recovery for
     * every cluster.
     */
    @Test(timeout = 60000)
    public void testRecoveryAfterFullStopDoesNotDisableRecovery() throws Exception {
        StringBuilder properties = new StringBuilder();
        properties.append("mcastAddress=228.0.0.4\n");
        properties.append("tcpListenHost=127.0.0.1\n");
        properties.append("tcpListenPort=").append(0).append("\n");
        properties.append("tcpSecurePort=0\n");
        properties.append("udpListenPort=0\n");
        properties.append("mcastFrequency=100\n");
        properties.append("memberDropTime=3000\n");
        properties.append("recoveryEnabled=true\n");
        properties.append("recoveryCounter=10\n");
        properties.append("recoverySleepTime=3000\n");

        Properties props = new Properties();
        props.load(new ByteArrayInputStream(properties.toString().getBytes("UTF-8")));
        McastService service = startService(props);
        McastServiceImpl impl = service.impl;
        Assert.assertNotNull(impl);

        // A full stop detaches the channel while the old threads may still be alive
        service.stop(Channel.MBR_RX_SEQ | Channel.MBR_TX_SEQ);
        Assert.assertNull("The channel must be detached by a full stop", impl.getChannel());

        // Recovery must still be schedulable: no exception, and the running flag must be
        // reset once the recovery thread has finished
        McastServiceImpl.RecoveryThread.recover(impl);

        AtomicBoolean running = getRecoveryRunning();
        long deadline = System.currentTimeMillis() + 30000;
        while (running.get() && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        Assert.assertFalse("The running flag must be reset after the recovery attempt", running.get());
    }

    /*
     * Failing to start the recovery thread, most likely because the JVM cannot create another thread, is reported as
     * an Error rather than an exception. The flag that limits recovery to one attempt at a time must still be
     * released or no further recovery is attempted for any cluster in the JVM.
     */
    @Test
    public void testRecoveryScheduleErrorDoesNotDisableRecovery() throws Exception {
        TesterMcastServiceImpl impl = new TesterMcastServiceImpl();
        impl.failThreadName = true;

        try {
            McastServiceImpl.RecoveryThread.recover(impl);
            Assert.fail("The failure to schedule the recovery must be reported");
        } catch (OutOfMemoryError expected) {
            // Expected
        }

        Assert.assertFalse("The running flag must be reset after a failed schedule", getRecoveryRunning().get());
    }


    /*
     * The receiver thread sleeps after an error before deciding whether recovery is required. If the receiver is
     * stopped during that sleep, recovery must not be requested.
     */
    @Test(timeout = 60000)
    public void testReceiverStoppedDuringErrorSleepDoesNotRecover() throws Exception {
        TesterMcastServiceImpl impl = new TesterMcastServiceImpl();
        impl.setRecoveryCounter(1);
        impl.doRunReceiver = true;

        Thread receiver = impl.new ReceiverThread();
        receiver.setDaemon(true);
        receiver.start();

        // Hold the receiver in the pause that follows the first failure until it has been stopped
        Assert.assertTrue(impl.backoffStarted.await(30, TimeUnit.SECONDS));
        impl.doRunReceiver = false;
        impl.backoffRelease.countDown();
        receiver.join(30000);

        Assert.assertFalse(receiver.isAlive());
        Assert.assertEquals("Recovery must not be requested for a stopped receiver", 0, impl.recoveryRequests.get());
    }


    private static AtomicBoolean getRecoveryRunning() throws Exception {
        Field runningField = McastServiceImpl.RecoveryThread.class.getDeclaredField("running");
        runningField.setAccessible(true);
        return (AtomicBoolean) runningField.get(null);
    }


    /*
     * Does not open a socket. Fails every receive, holds the receiver in the pause that follows until released, counts
     * recovery requests rather than acting on them and can fail the scheduling of a recovery in the way a failure to
     * create a thread would.
     */
    private static class TesterMcastServiceImpl extends McastServiceImpl {

        private final CountDownLatch backoffStarted = new CountDownLatch(1);
        private final CountDownLatch backoffRelease = new CountDownLatch(1);
        private final AtomicInteger recoveryRequests = new AtomicInteger();
        private volatile boolean failThreadName = false;

        TesterMcastServiceImpl() throws Exception {
            super(new MemberImpl("127.0.0.1", 4000, 100), 100, 3000, 45564, null, InetAddress.getByName("228.0.0.4"),
                    -1, -1, null, null, false);
        }

        @Override
        protected void setupSocket() {
            // NO-OP
        }

        @Override
        public void receive() throws IOException {
            throw new IOException("Simulated receive failure");
        }

        @Override
        void receiveErrorBackoff() throws InterruptedException {
            backoffStarted.countDown();
            backoffRelease.await();
        }

        @Override
        public boolean isRecoveryEnabled() {
            if (failThreadName) {
                return true;
            }
            recoveryRequests.incrementAndGet();
            return false;
        }

        @Override
        String getChannelNameSuffix() {
            if (failThreadName) {
                throw new OutOfMemoryError("Simulated failure to create a thread");
            }
            return super.getChannelNameSuffix();
        }
    }


    /*
     * The soTimeout and ttl reported through MBean must reflect the configuration, whether it is supplied through the
     * properties file or through the setters. Previously the getters read private fields that only the setters wrote,
     * so a property-based configuration that the socket did apply was reported as the default 0.
     */
    @Test
    public void testSoTimeoutAndTtlReflectProperties() throws Exception {
        Properties properties = new Properties();
        properties.setProperty("mcastAddress", "228.0.0.4");
        properties.setProperty("mcastPort", "45564");
        properties.setProperty("memberDropTime", "3000");
        properties.setProperty("mcastFrequency", "500");
        properties.setProperty("tcpListenHost", "127.0.0.1");
        properties.setProperty("tcpListenPort", "4000");
        properties.setProperty("mcastSoTimeout", "1234");
        properties.setProperty("mcastTTL", "5");

        McastService service = new McastService();
        service.setProperties(properties);

        Assert.assertEquals(1234, service.getSoTimeout());
        Assert.assertEquals(5, service.getTtl());

        // The setters keep overriding, with the setter value taking precedence
        service.setSoTimeout(7);
        service.setTtl(9);
        Assert.assertEquals(7, service.getSoTimeout());
        Assert.assertEquals(9, service.getTtl());

        // A later setProperties replaces the whole configuration, and with it the setter values,
        // as that is what a subsequent start() would apply
        properties.remove("mcastSoTimeout");
        properties.remove("mcastTTL");
        service.setProperties(properties);
        Assert.assertEquals(0, service.getSoTimeout());
        Assert.assertEquals(0, service.getTtl());
    }

    /*
     * When neither the properties nor a setter provides a value, the reported soTimeout and ttl default to 0, as they
     * did before.
     */
    @Test
    public void testSoTimeoutAndTtlDefaultToZero() throws Exception {
        McastService service = new McastService();
        Assert.assertEquals(0, service.getSoTimeout());
        Assert.assertEquals(0, service.getTtl());
    }

    /*
     * A non-positive send frequency makes the sender spin sending pings without a pause, and a non-positive drop time
     * expires every member on every cycle. Such configuration must be rejected when the service starts, before any
     * socket or thread is created.
     */
    @Test
    public void testStartRejectsNonPositiveTimingProperties() throws Exception {
        String[] invalid = { "mcastFrequency=0", "mcastFrequency=-1", "memberDropTime=0", "memberDropTime=-5",
                "recoverySleepTime=0", "recoverySleepTime=-1" };
        for (String entry : invalid) {
            String[] property = entry.split("=");
            Properties props = new Properties();
            props.setProperty("mcastAddress", "228.0.0.4");
            props.setProperty("mcastPort", "45564");
            props.setProperty("tcpListenHost", "127.0.0.1");
            props.setProperty("tcpListenPort", "4000");
            props.setProperty("tcpSecurePort", "0");
            props.setProperty("udpListenPort", "0");
            props.setProperty("mcastFrequency", "500");
            props.setProperty("memberDropTime", "3000");
            props.setProperty(property[0], property[1]);

            GroupChannel channel = new GroupChannel();
            channel.setName("TestMcastService-" + System.nanoTime());

            McastService service = new McastService();
            service.setChannel(channel);
            service.setProperties(props);
            try {
                service.start(Channel.MBR_TX_SEQ);
                Assert.fail("start() must reject a non-positive " + property[0]);
            } catch (IllegalArgumentException expected) {
                // The configuration must be rejected before anything is started
            }
            Assert.assertNull(service.impl);
        }
    }

    /*
     * The 65535 byte protocol limit of an IP packet includes the IP and UDP headers, so a broadcast that fits within it
     * can still exceed what the socket is able to send. Such a broadcast must be rejected by the size check rather than
     * fail later in the send.
     */
    @Test(timeout = 60000)
    public void testBroadcastRejectsPacketsTheSocketCannotCarry() throws Exception {
        Properties props = new Properties();
        props.setProperty("mcastAddress", "228.0.0.4");
        props.setProperty("tcpListenHost", "127.0.0.1");
        props.setProperty("tcpListenPort", "0");
        props.setProperty("tcpSecurePort", "0");
        props.setProperty("udpListenPort", "0");
        props.setProperty("mcastFrequency", "100");
        props.setProperty("memberDropTime", "3000");
        props.setProperty("recoveryEnabled", "false");
        props.setProperty("recoveryCounter", "10");
        props.setProperty("recoverySleepTime", "3000");

        McastService service = startService(props);
        try {
            // Build a packet just above the sendable size but still within the 65535 byte packet
            // limit the old check used, and small enough for this platform to actually send
            ChannelData probe = new ChannelData();
            probe.setMessage(new XByteBuffer(new byte[0], false));
            int overhead = XByteBuffer.createDataPackage(probe).length;
            Assert.assertTrue(overhead > 0 && overhead < 128);
            byte[] messageBytes = new byte[McastServiceImpl.MAX_SEND_SIZE + 8 - overhead];
            Assert.assertEquals(McastServiceImpl.MAX_SEND_SIZE + 8, XByteBuffer.createDataPackage(
                    new ChannelData(probe.getUniqueId(), new XByteBuffer(messageBytes, false), 0)).length);

            ChannelData message = new ChannelData();
            message.setMessage(new XByteBuffer(messageBytes, false));
            message.setTimestamp(System.currentTimeMillis());
            try {
                service.broadcast(message);
                Assert.fail("A broadcast above the sendable size must be rejected");
            } catch (ChannelException expected) {
                // The size check must reject it
            }
        } finally {
            service.stop(Channel.MBR_TX_SEQ);
        }
    }
}
