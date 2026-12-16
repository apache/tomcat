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
package org.apache.catalina.tribes.transport;

import org.junit.After;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

import org.apache.catalina.tribes.membership.MemberImpl;
import org.apache.catalina.tribes.transport.nio.NioSender;
import org.apache.catalina.tribes.transport.nio.PooledParallelSender;

public class TestAbstractSender {

    private TribesSslContext sslContext;

    /*
     * Only the tests that transfer the properties of a sender need a TLS context. Those tests are skipped if one can
     * not be created.
     */
    private void createSslContext() {
        try {
            sslContext = new TribesSslContext("tribes-test",
                    "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f", "SHA256", "TLSv1.3");
        } catch (Exception e) {
            Assume.assumeNoException(e);
        }
    }

    @After
    public void tearDown() throws Exception {
        if (sslContext != null) {
            sslContext.close();
        }
    }

    @Test
    public void testTransferProperties() throws Exception {
        createSslContext();
        AbstractSender source = new NioSender();
        setValues(source);
        AbstractSender target = new NioSender();
        AbstractSender.transferProperties(source, target);
        assertTransferred(source, target);
    }

    /*
     * A pooled sender hands its own configuration over to every sender it creates, so a configured value has to survive
     * that hand-over. The UDP buffer sizes are only used once a sender connects, which makes them easy to overlook. The
     * new sender is never connected and its selector is released by the cleaner registered by ParallelNioSender.
     */
    @Test
    public void testTransferPropertiesForPooledSender() throws Exception {
        createSslContext();
        PooledParallelSender pool = new PooledParallelSender();
        setValues(pool);
        assertTransferred(pool, (AbstractSender) pool.getNewDataSender());
    }

    @Test
    public void testKeepAliveTimeNeverConnected() {
        TesterSender sender = new TesterSender();
        sender.setKeepAliveTime(60000);
        Assert.assertTrue(sender.keepalive());
        Assert.assertEquals(1, sender.disconnectCount);
    }

    @Test
    public void testKeepAliveTimeRecordConnectTime() throws Exception {
        TesterSender sender = new TesterSender();
        sender.setKeepAliveTime(500);

        long before = System.currentTimeMillis();
        sender.recordConnectTime();
        long after = System.currentTimeMillis();
        Assert.assertTrue(sender.getConnectTime() >= before && sender.getConnectTime() <= after);

        // The connection is new
        Assert.assertFalse(sender.keepalive());
        Assert.assertEquals(0, sender.disconnectCount);

        Thread.sleep(600);
        Assert.assertTrue(sender.keepalive());
        Assert.assertEquals(1, sender.disconnectCount);
    }

    @Test
    public void testKeepAliveTimeSetConnectTime() {
        TesterSender sender = new TesterSender();
        sender.setKeepAliveTime(60000);

        long now = System.currentTimeMillis();
        sender.setConnectTime(now);
        Assert.assertEquals(now, sender.getConnectTime());
        Assert.assertFalse(sender.keepalive());

        // The age of the provided time is retained
        sender.setConnectTime(now - 30000);
        Assert.assertEquals(now - 30000, sender.getConnectTime());
        Assert.assertFalse(sender.keepalive());

        sender.setConnectTime(now - 120000);
        Assert.assertTrue(sender.keepalive());
        Assert.assertEquals(1, sender.disconnectCount);
    }

    private static class TesterSender extends AbstractSender {

        private int disconnectCount = 0;

        @Override
        public void connect() {
            // NO-OP
        }

        @Override
        public void disconnect() {
            disconnectCount++;
        }
    }

    private void setValues(AbstractSender sender) throws Exception {
        sender.setDestination(new MemberImpl("localhost", 4444, 4000));
        sender.setRxBufSize(11111);
        sender.setTxBufSize(22222);
        sender.setUdpRxBufSize(33333);
        sender.setUdpTxBufSize(44444);
        sender.setDirectBuffer(true);
        sender.setKeepAliveCount(55);
        sender.setKeepAliveTime(66666);
        sender.setTimeout(77777);
        sender.setMaxRetryAttempts(3);
        sender.setTcpNoDelay(false);
        sender.setSoKeepAlive(true);
        sender.setOoBInline(false);
        sender.setSoReuseAddress(false);
        sender.setSoLingerOn(true);
        sender.setSoLingerTime(9);
        sender.setSoTrafficClass(0x10);
        sender.setThrowOnFailedAck(false);
        sender.setUdpBased(true);
        sender.setUdpPort(5000);
        sender.setSslContext(sslContext);
    }

    private void assertTransferred(AbstractSender expected, AbstractSender actual) {
        Assert.assertEquals("destination", expected.getDestination(), actual.getDestination());
        Assert.assertEquals("address", expected.getAddress(), actual.getAddress());
        Assert.assertEquals("port", expected.getPort(), actual.getPort());
        Assert.assertEquals("udpPort", expected.getUdpPort(), actual.getUdpPort());
        Assert.assertEquals("rxBufSize", expected.getRxBufSize(), actual.getRxBufSize());
        Assert.assertEquals("txBufSize", expected.getTxBufSize(), actual.getTxBufSize());
        Assert.assertEquals("udpRxBufSize", expected.getUdpRxBufSize(), actual.getUdpRxBufSize());
        Assert.assertEquals("udpTxBufSize", expected.getUdpTxBufSize(), actual.getUdpTxBufSize());
        Assert.assertEquals("directBuffer", Boolean.valueOf(expected.getDirectBuffer()),
                Boolean.valueOf(actual.getDirectBuffer()));
        Assert.assertEquals("keepAliveCount", expected.getKeepAliveCount(), actual.getKeepAliveCount());
        Assert.assertEquals("keepAliveTime", expected.getKeepAliveTime(), actual.getKeepAliveTime());
        Assert.assertEquals("timeout", expected.getTimeout(), actual.getTimeout());
        Assert.assertEquals("maxRetryAttempts", expected.getMaxRetryAttempts(), actual.getMaxRetryAttempts());
        Assert.assertEquals("tcpNoDelay", Boolean.valueOf(expected.getTcpNoDelay()),
                Boolean.valueOf(actual.getTcpNoDelay()));
        Assert.assertEquals("soKeepAlive", Boolean.valueOf(expected.getSoKeepAlive()),
                Boolean.valueOf(actual.getSoKeepAlive()));
        Assert.assertEquals("ooBInline", Boolean.valueOf(expected.getOoBInline()),
                Boolean.valueOf(actual.getOoBInline()));
        Assert.assertEquals("soReuseAddress", Boolean.valueOf(expected.getSoReuseAddress()),
                Boolean.valueOf(actual.getSoReuseAddress()));
        Assert.assertEquals("soLingerOn", Boolean.valueOf(expected.getSoLingerOn()),
                Boolean.valueOf(actual.getSoLingerOn()));
        Assert.assertEquals("soLingerTime", expected.getSoLingerTime(), actual.getSoLingerTime());
        Assert.assertEquals("soTrafficClass", expected.getSoTrafficClass(), actual.getSoTrafficClass());
        Assert.assertEquals("throwOnFailedAck", Boolean.valueOf(expected.getThrowOnFailedAck()),
                Boolean.valueOf(actual.getThrowOnFailedAck()));
        Assert.assertEquals("udpBased", Boolean.valueOf(expected.isUdpBased()), Boolean.valueOf(actual.isUdpBased()));
        Assert.assertEquals("sslContext", expected.getSslContext(), actual.getSslContext());
    }
}
