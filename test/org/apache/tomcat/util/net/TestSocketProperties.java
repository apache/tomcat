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
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketException;
import java.net.SocketOption;
import java.nio.ByteBuffer;
import java.nio.channels.AsynchronousServerSocketChannel;
import java.nio.channels.AsynchronousSocketChannel;
import java.nio.channels.CompletionHandler;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.management.ObjectName;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.unittest.TesterLogValidationFilter;
import org.apache.tomcat.util.res.StringManager;

public class TestSocketProperties {

    private static final List<BooleanProperty> BOOLEAN_PROPERTIES = new ArrayList<>();

    static {
        BOOLEAN_PROPERTIES.add(new BooleanProperty("directBuffer", false, SocketProperties::setDirectBuffer,
                SocketProperties::getDirectBuffer));
        BOOLEAN_PROPERTIES.add(new BooleanProperty("directSslBuffer", false, SocketProperties::setDirectSslBuffer,
                SocketProperties::getDirectSslBuffer));
        BOOLEAN_PROPERTIES.add(new BooleanProperty("tcpNoDelay", true, SocketProperties::setTcpNoDelay,
                SocketProperties::getTcpNoDelay));
        BOOLEAN_PROPERTIES.add(new BooleanProperty("soKeepAlive", false, SocketProperties::setSoKeepAlive,
                SocketProperties::getSoKeepAlive));
        BOOLEAN_PROPERTIES.add(new BooleanProperty("ooBInline", false, SocketProperties::setOoBInline,
                SocketProperties::getOoBInline));
        BOOLEAN_PROPERTIES.add(new BooleanProperty("soReuseAddress", false, SocketProperties::setSoReuseAddress,
                SocketProperties::getSoReuseAddress));
        BOOLEAN_PROPERTIES.add(new BooleanProperty("soLingerOn", false, SocketProperties::setSoLingerOn,
                SocketProperties::getSoLingerOn));
    }


    @Test
    public void testDefaults() {
        SocketProperties props = new SocketProperties();

        Assert.assertEquals(0, props.getProcessorCache());
        Assert.assertEquals(0, props.getEventCache());
        Assert.assertEquals(8192, props.getAppReadBufSize());
        Assert.assertEquals(8192, props.getAppWriteBufSize());
        Assert.assertEquals(-2, props.getBufferPool());
        Assert.assertEquals(-2, props.getDirectBufferPool());
        Assert.assertEquals(-2, props.getBufferPoolSize());
        Assert.assertEquals(20000, props.getSoTimeout());
        Assert.assertEquals(1000, props.getTimeoutInterval());
        Assert.assertEquals(250, props.getUnlockTimeout());
        Assert.assertNull(props.getObjectName());

        // The JVM defaults are used for these, so there is no value to report
        Assert.assertEquals(0, props.getRxBufSize());
        Assert.assertEquals(0, props.getTxBufSize());
        Assert.assertEquals(0, props.getSoLingerTime());

        for (BooleanProperty property : BOOLEAN_PROPERTIES) {
            Assert.assertEquals(property.name, Boolean.valueOf(property.defaultValue), property.getter.apply(props));
        }
    }


    /*
     * Each property is set on its own so that a value that is stored in, or read from, the wrong field is noticed.
     */
    @Test
    public void testBooleanProperties() {
        for (BooleanProperty changed : BOOLEAN_PROPERTIES) {
            for (boolean value : new boolean[] { true, false }) {
                SocketProperties props = new SocketProperties();
                changed.setter.accept(props, Boolean.valueOf(value));
                for (BooleanProperty property : BOOLEAN_PROPERTIES) {
                    boolean expected = property == changed ? value : property.defaultValue;
                    Assert.assertEquals(changed.name + " set to " + value + ", " + property.name,
                            Boolean.valueOf(expected), property.getter.apply(props));
                }
            }
        }
    }


    /*
     * Every property is given a different value so that a value that is stored in, or read from, the wrong field is
     * noticed.
     */
    @Test
    public void testNumericProperties() {
        SocketProperties props = new SocketProperties();
        long timeoutInterval = Integer.MAX_VALUE + 11L;

        props.setProcessorCache(101);
        props.setEventCache(102);
        props.setRxBufSize(103);
        props.setTxBufSize(104);
        props.setAppReadBufSize(105);
        props.setAppWriteBufSize(106);
        props.setBufferPool(107);
        props.setBufferPoolSize(108);
        props.setSoLingerTime(109);
        props.setSoTimeout(110);
        props.setTimeoutInterval(timeoutInterval);
        props.setUnlockTimeout(111);

        Assert.assertEquals(101, props.getProcessorCache());
        Assert.assertEquals(102, props.getEventCache());
        Assert.assertEquals(103, props.getRxBufSize());
        Assert.assertEquals(104, props.getTxBufSize());
        Assert.assertEquals(105, props.getAppReadBufSize());
        Assert.assertEquals(106, props.getAppWriteBufSize());
        Assert.assertEquals(107, props.getBufferPool());
        Assert.assertEquals(108, props.getBufferPoolSize());
        Assert.assertEquals(109, props.getSoLingerTime());
        Assert.assertEquals(110, props.getSoTimeout());
        Assert.assertEquals(timeoutInterval, props.getTimeoutInterval());
        Assert.assertEquals(111, props.getUnlockTimeout());
    }


    /*
     * directBufferPool is a second name for bufferPool.
     */
    @Test
    public void testDirectBufferPool() {
        SocketProperties props = new SocketProperties();

        props.setDirectBufferPool(31);
        Assert.assertEquals(31, props.getBufferPool());
        Assert.assertEquals(31, props.getDirectBufferPool());

        props.setBufferPool(32);
        Assert.assertEquals(32, props.getBufferPool());
        Assert.assertEquals(32, props.getDirectBufferPool());
    }


    @Test
    public void testUnlockTimeoutNotPositive() {
        SocketProperties props = new SocketProperties();
        String loggerName = SocketProperties.class.getName();
        Logger logger = Logger.getLogger(loggerName);
        TesterLogValidationFilter filter = TesterLogValidationFilter.add(Level.WARNING,
                StringManager.getManager(SocketProperties.class).getString("socketProperties.negativeUnlockTimeout"),
                null, loggerName);
        try {
            // The smallest value that is accepted
            props.setUnlockTimeout(1);
            Assert.assertEquals(1, props.getUnlockTimeout());
            Assert.assertEquals(0, filter.getMessageCount());

            props.setUnlockTimeout(0);
            Assert.assertEquals(1, props.getUnlockTimeout());
            Assert.assertEquals(1, filter.getMessageCount());

            props.setUnlockTimeout(-1);
            Assert.assertEquals(1, props.getUnlockTimeout());
            Assert.assertEquals(2, filter.getMessageCount());
        } finally {
            logger.setFilter(null);
        }
    }


    @Test
    public void testObjectName() throws Exception {
        SocketProperties props = new SocketProperties();
        ObjectName oname = new ObjectName("Tomcat:type=SocketProperties,name=test");

        props.setObjectName(oname);

        Assert.assertSame(oname, props.getObjectName());
    }


    /*
     * An explicit bufferPool is used as it is. The size based settings are ignored.
     */
    @Test
    public void testActualBufferPoolExplicit() {
        for (int bufferPool : new int[] { -1, 0, 1, 500 }) {
            for (int bufferPoolSize : new int[] { -2, -1, 0, 1024 * 1024 }) {
                SocketProperties props = new SocketProperties();
                props.setBufferPool(bufferPool);
                props.setBufferPoolSize(bufferPoolSize);
                Assert.assertEquals("bufferPool " + bufferPool + ", bufferPoolSize " + bufferPoolSize, bufferPool,
                        props.getActualBufferPool(16384));
            }
        }
    }


    @Test
    public void testActualBufferPoolUnlimited() {
        SocketProperties props = new SocketProperties();
        props.setBufferPoolSize(-1);
        Assert.assertEquals(-1, props.getActualBufferPool(0));
    }


    @Test
    public void testActualBufferPoolDisabled() {
        SocketProperties props = new SocketProperties();
        props.setBufferPoolSize(0);
        Assert.assertEquals(0, props.getActualBufferPool(0));
    }


    /*
     * The pool holds as many channels as fit in bufferPoolSize bytes. The buffers of a channel are the application
     * read buffer, the application write buffer and the overhead. The three sizes are different so that each of them
     * changes the result.
     */
    @Test
    public void testActualBufferPoolFromSize() {
        SocketProperties props = new SocketProperties();
        props.setAppReadBufSize(1000);
        props.setAppWriteBufSize(2000);

        props.setBufferPoolSize(8000000);
        Assert.assertEquals(1000, props.getActualBufferPool(5000));
        Assert.assertEquals(2666, props.getActualBufferPool(0));

        // Only complete channels count
        props.setBufferPoolSize(7999999);
        Assert.assertEquals(999, props.getActualBufferPool(5000));
        props.setBufferPoolSize(7999);
        Assert.assertEquals(0, props.getActualBufferPool(5000));

        // The largest size that can be configured
        props.setBufferPoolSize(Integer.MAX_VALUE);
        Assert.assertEquals(268435, props.getActualBufferPool(5000));
    }


    @Test
    public void testActualBufferPoolFromSizeDefaultBuffers() {
        SocketProperties props = new SocketProperties();
        props.setBufferPoolSize(1024 * 1024);
        // Two buffers of 8192 bytes
        Assert.assertEquals(64, props.getActualBufferPool(0));
    }


    @Test
    public void testActualBufferPoolNoBuffers() {
        SocketProperties props = new SocketProperties();
        props.setAppReadBufSize(0);
        props.setAppWriteBufSize(0);
        props.setBufferPoolSize(1024 * 1024);
        Assert.assertEquals(0, props.getActualBufferPool(0));
    }


    /*
     * By default, one thirty-second of the maximum memory is used for the pool when the maximum memory is more than
     * Integer.MAX_VALUE bytes. No pool is used for a smaller maximum memory. The maximum memory is that of the JVM that
     * runs the test, so which of the two is tested depends on that JVM.
     */
    @Test
    public void testActualBufferPoolFromMaxMemory() {
        // Default buffers, with and without the additional buffers that TLS needs
        doTestActualBufferPoolFromMaxMemory(8192, 8192, 0);
        doTestActualBufferPoolFromMaxMemory(8192, 8192, 16384);
        // The smallest buffers possible, as that gives the largest pool
        doTestActualBufferPoolFromMaxMemory(1, 0, 0);
    }


    private void doTestActualBufferPoolFromMaxMemory(int appReadBufSize, int appWriteBufSize, int bufferOverhead) {
        SocketProperties props = new SocketProperties();
        props.setAppReadBufSize(appReadBufSize);
        props.setAppWriteBufSize(appWriteBufSize);

        // Some garbage collectors change the maximum memory while the JVM runs
        long maxMemory;
        int actualBufferPool;
        do {
            maxMemory = Runtime.getRuntime().maxMemory();
            actualBufferPool = props.getActualBufferPool(bufferOverhead);
        } while (maxMemory != Runtime.getRuntime().maxMemory());

        long expected = 0;
        if (maxMemory > Integer.MAX_VALUE) {
            int bufSize = appReadBufSize + appWriteBufSize + bufferOverhead;
            expected = Math.min(maxMemory / 32 / bufSize, Integer.MAX_VALUE);
        }
        Assert.assertEquals("Maximum memory " + maxMemory, expected, actualBufferPool);
    }


    @Test
    public void testSocketDefaults() throws IOException {
        Assert.assertEquals(setOf("soTimeout=20000", "tcpNoDelay=true"), apply(new SocketProperties()));
    }


    /*
     * Every combination of the boolean options is tested so that an option that is given the value of another option
     * is noticed.
     */
    @Test
    public void testSocketAllSet() throws IOException {
        for (int combination = 0; combination < 32; combination++) {
            boolean ooBInline = (combination & 1) != 0;
            boolean soKeepAlive = (combination & 2) != 0;
            boolean soReuseAddress = (combination & 4) != 0;
            boolean soLingerOn = (combination & 8) != 0;
            boolean tcpNoDelay = (combination & 16) != 0;

            SocketProperties props = new SocketProperties();
            props.setRxBufSize(1111);
            props.setTxBufSize(2222);
            props.setOoBInline(ooBInline);
            props.setSoKeepAlive(soKeepAlive);
            props.setSoReuseAddress(soReuseAddress);
            props.setSoLingerOn(soLingerOn);
            props.setSoLingerTime(7);
            props.setSoTimeout(3333);
            props.setTcpNoDelay(tcpNoDelay);

            Assert.assertEquals(
                    setOf("receiveBufferSize=1111", "sendBufferSize=2222", "oobInline=" + ooBInline,
                            "keepAlive=" + soKeepAlive, "reuseAddress=" + soReuseAddress,
                            "soLinger=" + soLingerOn + ",7", "soTimeout=3333", "tcpNoDelay=" + tcpNoDelay),
                    apply(props));
        }
    }


    @Test
    public void testServerSocketDefaults() throws IOException {
        Assert.assertEquals(setOf("soTimeout=20000"), applyToServerSocket(new SocketProperties()));
    }


    @Test
    public void testServerSocketAllSet() throws IOException {
        for (boolean soReuseAddress : new boolean[] { true, false }) {
            SocketProperties props = new SocketProperties();
            props.setRxBufSize(1111);
            props.setSoReuseAddress(soReuseAddress);
            props.setSoTimeout(3333);
            // These do not apply to a server socket
            props.setTxBufSize(2222);
            props.setOoBInline(true);
            props.setSoKeepAlive(true);
            props.setSoLingerOn(true);
            props.setSoLingerTime(7);

            Assert.assertEquals(setOf("receiveBufferSize=1111", "reuseAddress=" + soReuseAddress, "soTimeout=3333"),
                    applyToServerSocket(props));
        }
    }


    /*
     * SO_LINGER is only set when both soLingerOn and soLingerTime are set.
     */
    @Test
    public void testSocketLingerIncomplete() throws IOException {
        SocketProperties props = new SocketProperties();
        props.setSoLingerOn(true);
        Assert.assertEquals(setOf("soTimeout=20000", "tcpNoDelay=true"), apply(props));

        props = new SocketProperties();
        props.setSoLingerTime(7);
        Assert.assertEquals(setOf("soTimeout=20000", "tcpNoDelay=true"), apply(props));
    }


    /*
     * A timeout of zero is an infinite timeout and is set.
     */
    @Test
    public void testTimeoutZero() throws IOException {
        SocketProperties props = new SocketProperties();
        props.setSoTimeout(0);

        Assert.assertEquals(setOf("soTimeout=0", "tcpNoDelay=true"), apply(props));
        Assert.assertEquals(setOf("soTimeout=0"), applyToServerSocket(props));
    }


    /*
     * A negative timeout is not valid for a socket and is not set.
     */
    @Test
    public void testTimeoutNegative() throws IOException {
        SocketProperties props = new SocketProperties();
        props.setSoTimeout(-1);

        Assert.assertEquals(setOf("tcpNoDelay=true"), apply(props));
        Assert.assertEquals(setOf(), applyToServerSocket(props));
    }


    /*
     * Some types of socket do not support TCP_NODELAY, which is set by default. That must not fail the connection.
     */
    @Test
    public void testSocketTcpNoDelayNotSupported() throws IOException {
        try (RecordingSocket socket = new RecordingSocket("tcpNoDelay")) {
            new SocketProperties().setProperties(socket);
            Assert.assertEquals(setOf("soTimeout=20000"), socket.options);
        }
    }


    /*
     * Only a failure to set TCP_NODELAY is ignored.
     */
    @Test
    public void testSocketOtherOptionNotSupported() throws IOException {
        SocketProperties props = new SocketProperties();
        props.setRxBufSize(1111);
        props.setTxBufSize(2222);
        props.setOoBInline(true);
        props.setSoKeepAlive(true);
        props.setSoReuseAddress(true);
        props.setSoLingerOn(true);
        props.setSoLingerTime(7);

        for (String option : new String[] { "receiveBufferSize", "sendBufferSize", "oobInline", "keepAlive",
                "reuseAddress", "soLinger", "soTimeout" }) {
            try (RecordingSocket socket = new RecordingSocket(option)) {
                SocketException e =
                        Assert.assertThrows(option, SocketException.class, () -> props.setProperties(socket));
                Assert.assertEquals(option, e.getMessage());
            }
        }
    }


    /*
     * tcpNoDelay and soTimeout have defaults and the setters do not accept null. The fields are protected, so a
     * sub-class can remove the defaults.
     */
    @Test
    public void testDefaultsRemovedBySubClass() throws IOException {
        SocketProperties props = new SocketProperties() {
            {
                tcpNoDelay = null;
                soTimeout = null;
            }
        };

        Assert.assertFalse(props.getTcpNoDelay());
        Assert.assertEquals(0, props.getSoTimeout());
        Assert.assertEquals(setOf(), apply(props));
        Assert.assertEquals(setOf(), applyToServerSocket(props));
        Assert.assertEquals(setOf(), applyToAsynchronousSocketChannel(props));
    }


    /*
     * The performance preferences are deprecated. The values are kept but they are not passed to a socket.
     */
    @SuppressWarnings("deprecation")
    @Test
    public void testPerformancePreferences() throws IOException {
        SocketProperties props = new SocketProperties();
        Assert.assertEquals(0, props.getPerformanceConnectionTime());
        Assert.assertEquals(0, props.getPerformanceLatency());
        Assert.assertEquals(0, props.getPerformanceBandwidth());

        props.setPerformanceConnectionTime(121);
        props.setPerformanceLatency(122);
        props.setPerformanceBandwidth(123);

        Assert.assertEquals(121, props.getPerformanceConnectionTime());
        Assert.assertEquals(122, props.getPerformanceLatency());
        Assert.assertEquals(123, props.getPerformanceBandwidth());
        Assert.assertEquals(setOf("soTimeout=20000", "tcpNoDelay=true"), apply(props));
        Assert.assertEquals(setOf("soTimeout=20000"), applyToServerSocket(props));
    }


    @Test
    public void testAsynchronousSocketChannelDefaults() throws IOException {
        Assert.assertEquals(setOf("TCP_NODELAY=true"), applyToAsynchronousSocketChannel(new SocketProperties()));
    }


    /*
     * Every combination of the boolean options is tested so that an option that is given the value of another option
     * is noticed.
     */
    @Test
    public void testAsynchronousSocketChannelAllSet() throws IOException {
        for (int combination = 0; combination < 16; combination++) {
            boolean soKeepAlive = (combination & 1) != 0;
            boolean soReuseAddress = (combination & 2) != 0;
            boolean soLingerOn = (combination & 4) != 0;
            boolean tcpNoDelay = (combination & 8) != 0;

            SocketProperties props = new SocketProperties();
            props.setRxBufSize(1111);
            props.setTxBufSize(2222);
            props.setSoKeepAlive(soKeepAlive);
            props.setSoReuseAddress(soReuseAddress);
            props.setSoLingerOn(soLingerOn);
            props.setSoLingerTime(7);
            props.setTcpNoDelay(tcpNoDelay);
            // These do not apply to an asynchronous channel
            props.setOoBInline(true);
            props.setSoTimeout(3333);

            Set<String> expected = setOf("SO_RCVBUF=1111", "SO_SNDBUF=2222", "SO_KEEPALIVE=" + soKeepAlive,
                    "SO_REUSEADDR=" + soReuseAddress, "TCP_NODELAY=" + tcpNoDelay);
            // SO_LINGER is not set when soLingerOn is false
            if (soLingerOn) {
                expected.add("SO_LINGER=7");
            }
            Assert.assertEquals(expected, applyToAsynchronousSocketChannel(props));
        }
    }


    /*
     * SO_LINGER is only set when both soLingerOn and soLingerTime are set.
     */
    @Test
    public void testAsynchronousSocketChannelLingerIncomplete() throws IOException {
        SocketProperties props = new SocketProperties();
        props.setSoLingerOn(true);
        Assert.assertEquals(setOf("TCP_NODELAY=true"), applyToAsynchronousSocketChannel(props));

        props = new SocketProperties();
        props.setSoLingerTime(7);
        Assert.assertEquals(setOf("TCP_NODELAY=true"), applyToAsynchronousSocketChannel(props));
    }


    @Test
    public void testAsynchronousServerSocketChannelDefaults() throws IOException {
        Assert.assertEquals(setOf(), applyToAsynchronousServerSocketChannel(new SocketProperties()));
    }


    @Test
    public void testAsynchronousServerSocketChannelAllSet() throws IOException {
        for (boolean soReuseAddress : new boolean[] { true, false }) {
            SocketProperties props = new SocketProperties();
            props.setRxBufSize(1111);
            props.setSoReuseAddress(soReuseAddress);
            // These do not apply to an asynchronous server channel
            props.setTxBufSize(2222);
            props.setSoKeepAlive(true);
            props.setSoLingerOn(true);
            props.setSoLingerTime(7);

            Assert.assertEquals(setOf("SO_RCVBUF=1111", "SO_REUSEADDR=" + soReuseAddress),
                    applyToAsynchronousServerSocketChannel(props));
        }
    }


    private static Set<String> setOf(String... values) {
        return new TreeSet<>(Arrays.asList(values));
    }


    private static Set<String> apply(SocketProperties props) throws IOException {
        try (RecordingSocket socket = new RecordingSocket(null)) {
            props.setProperties(socket);
            return socket.options;
        }
    }


    private static Set<String> applyToServerSocket(SocketProperties props) throws IOException {
        try (RecordingServerSocket socket = new RecordingServerSocket()) {
            props.setProperties(socket);
            return socket.options;
        }
    }


    private static Set<String> applyToAsynchronousSocketChannel(SocketProperties props) throws IOException {
        try (RecordingAsynchronousSocketChannel channel = new RecordingAsynchronousSocketChannel()) {
            props.setProperties(channel);
            return channel.options;
        }
    }


    private static Set<String> applyToAsynchronousServerSocketChannel(SocketProperties props) throws IOException {
        try (RecordingAsynchronousServerSocketChannel channel = new RecordingAsynchronousServerSocketChannel()) {
            props.setProperties(channel);
            return channel.options;
        }
    }


    private static class BooleanProperty {

        private final String name;
        private final boolean defaultValue;
        private final BiConsumer<SocketProperties,Boolean> setter;
        private final Function<SocketProperties,Boolean> getter;

        BooleanProperty(String name, boolean defaultValue, BiConsumer<SocketProperties,Boolean> setter,
                Function<SocketProperties,Boolean> getter) {
            this.name = name;
            this.defaultValue = defaultValue;
            this.setter = setter;
            this.getter = getter;
        }
    }


    /*
     * Records the options that are set rather than passing them to the operating system, which may adjust the values.
     * The socket is never connected.
     */
    private static class RecordingSocket extends Socket {

        private final Set<String> options = new TreeSet<>();
        private final String unsupportedOption;

        RecordingSocket(String unsupportedOption) {
            this.unsupportedOption = unsupportedOption;
        }

        private void record(String option, String value) throws SocketException {
            if (option.equals(unsupportedOption)) {
                throw new SocketException(option);
            }
            options.add(option + "=" + value);
        }

        @Override
        public void setReceiveBufferSize(int size) throws SocketException {
            record("receiveBufferSize", Integer.toString(size));
        }

        @Override
        public void setSendBufferSize(int size) throws SocketException {
            record("sendBufferSize", Integer.toString(size));
        }

        @Override
        public void setOOBInline(boolean on) throws SocketException {
            record("oobInline", Boolean.toString(on));
        }

        @Override
        public void setKeepAlive(boolean on) throws SocketException {
            record("keepAlive", Boolean.toString(on));
        }

        @SuppressWarnings("removal")
        @Override
        public void setPerformancePreferences(int connectionTime, int latency, int bandwidth) {
            options.add("performancePreferences=" + connectionTime + "," + latency + "," + bandwidth);
        }

        @Override
        public void setReuseAddress(boolean on) throws SocketException {
            record("reuseAddress", Boolean.toString(on));
        }

        @Override
        public void setSoLinger(boolean on, int linger) throws SocketException {
            record("soLinger", on + "," + linger);
        }

        @Override
        public void setSoTimeout(int timeout) throws SocketException {
            record("soTimeout", Integer.toString(timeout));
        }

        @Override
        public void setTcpNoDelay(boolean on) throws SocketException {
            record("tcpNoDelay", Boolean.toString(on));
        }
    }


    /*
     * Records the options that are set rather than passing them to the operating system, which may adjust the values.
     * The socket is never bound.
     */
    private static class RecordingServerSocket extends ServerSocket {

        private final Set<String> options = new TreeSet<>();

        RecordingServerSocket() throws IOException {
            super();
        }

        @Override
        public void setReceiveBufferSize(int size) {
            options.add("receiveBufferSize=" + size);
        }

        @SuppressWarnings("removal")
        @Override
        public void setPerformancePreferences(int connectionTime, int latency, int bandwidth) {
            options.add("performancePreferences=" + connectionTime + "," + latency + "," + bandwidth);
        }

        @Override
        public void setReuseAddress(boolean on) {
            options.add("reuseAddress=" + on);
        }

        @Override
        public void setSoTimeout(int timeout) {
            options.add("soTimeout=" + timeout);
        }
    }


    /*
     * Records the options that are set rather than passing them to the operating system, which may adjust the values.
     * Nothing else is supported.
     */
    private static class RecordingAsynchronousSocketChannel extends AsynchronousSocketChannel {

        private final Set<String> options = new TreeSet<>();

        RecordingAsynchronousSocketChannel() {
            super(null);
        }

        @Override
        public <T> AsynchronousSocketChannel setOption(SocketOption<T> name, T value) {
            options.add(name.name() + "=" + value);
            return this;
        }

        @Override
        public boolean isOpen() {
            return true;
        }

        @Override
        public void close() {
            // NO-OP
        }

        @Override
        public <T> T getOption(SocketOption<T> name) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Set<SocketOption<?>> supportedOptions() {
            throw new UnsupportedOperationException();
        }

        @Override
        public AsynchronousSocketChannel bind(SocketAddress local) {
            throw new UnsupportedOperationException();
        }

        @Override
        public AsynchronousSocketChannel shutdownInput() {
            throw new UnsupportedOperationException();
        }

        @Override
        public AsynchronousSocketChannel shutdownOutput() {
            throw new UnsupportedOperationException();
        }

        @Override
        public SocketAddress getRemoteAddress() {
            throw new UnsupportedOperationException();
        }

        @Override
        public SocketAddress getLocalAddress() {
            throw new UnsupportedOperationException();
        }

        @Override
        public <A> void connect(SocketAddress remote, A attachment, CompletionHandler<Void,? super A> handler) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Future<Void> connect(SocketAddress remote) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <A> void read(ByteBuffer dst, long timeout, TimeUnit unit, A attachment,
                CompletionHandler<Integer,? super A> handler) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Future<Integer> read(ByteBuffer dst) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <A> void read(ByteBuffer[] dsts, int offset, int length, long timeout, TimeUnit unit, A attachment,
                CompletionHandler<Long,? super A> handler) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <A> void write(ByteBuffer src, long timeout, TimeUnit unit, A attachment,
                CompletionHandler<Integer,? super A> handler) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Future<Integer> write(ByteBuffer src) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <A> void write(ByteBuffer[] srcs, int offset, int length, long timeout, TimeUnit unit, A attachment,
                CompletionHandler<Long,? super A> handler) {
            throw new UnsupportedOperationException();
        }
    }


    /*
     * Records the options that are set rather than passing them to the operating system, which may adjust the values.
     * Nothing else is supported.
     */
    private static class RecordingAsynchronousServerSocketChannel extends AsynchronousServerSocketChannel {

        private final Set<String> options = new TreeSet<>();

        RecordingAsynchronousServerSocketChannel() {
            super(null);
        }

        @Override
        public <T> AsynchronousServerSocketChannel setOption(SocketOption<T> name, T value) {
            options.add(name.name() + "=" + value);
            return this;
        }

        @Override
        public boolean isOpen() {
            return true;
        }

        @Override
        public void close() {
            // NO-OP
        }

        @Override
        public <T> T getOption(SocketOption<T> name) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Set<SocketOption<?>> supportedOptions() {
            throw new UnsupportedOperationException();
        }

        @Override
        public AsynchronousServerSocketChannel bind(SocketAddress local, int backlog) {
            throw new UnsupportedOperationException();
        }

        @Override
        public SocketAddress getLocalAddress() {
            throw new UnsupportedOperationException();
        }

        @Override
        public <A> void accept(A attachment, CompletionHandler<AsynchronousSocketChannel,? super A> handler) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Future<AsynchronousSocketChannel> accept() {
            throw new UnsupportedOperationException();
        }
    }
}
