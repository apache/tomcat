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
package org.apache.tomcat.websocket.server;

import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import javax.websocket.CloseReason;
import javax.websocket.CloseReason.CloseCode;
import javax.websocket.CloseReason.CloseCodes;
import javax.websocket.OnClose;
import javax.websocket.OnError;
import javax.websocket.OnMessage;
import javax.websocket.OnOpen;
import javax.websocket.Session;
import javax.websocket.server.ServerEndpointConfig;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import org.apache.catalina.startup.Tomcat;
import org.apache.coyote.AbstractProtocol;
import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;
import org.apache.tomcat.websocket.WebSocketBaseTest;

/**
 * Test the behavior of closing websockets under various conditions.
 */
public class TestClose extends WebSocketBaseTest {

    private static final Log log = LogFactory.getLog(TestClose.class);

    // Unmasked Close frame with an empty payload
    private static final byte[] EMPTY_CLOSE_FRAME = new byte[] { (byte) 0x88, 0 };
    // Unmasked Close frame with the status code 1000 (normal closure) and no reason
    private static final byte[] NORMAL_CLOSE_FRAME = new byte[] { (byte) 0x88, 2, 0x03, (byte) 0xE8 };
    // Unmasked Close frame with the status code 1002 (protocol error) and no reason
    private static final byte[] PROTOCOL_ERROR_CLOSE_FRAME = new byte[] { (byte) 0x88, 2, 0x03, (byte) 0xEA };

    // These are static because it is simpler than trying to inject them into
    // the endpoint
    private static volatile Events events;


    public static class Events {
        // Used to block in the @OnMessage
        public final CountDownLatch onMessageWait = new CountDownLatch(1);

        // Used to check which methods of a server endpoint were called
        public final CountDownLatch onErrorCalled = new CountDownLatch(1);
        public final CountDownLatch onMessageCalled = new CountDownLatch(1);
        public final CountDownLatch onCloseCalled = new CountDownLatch(1);

        // Parameter of an @OnClose call
        public volatile CloseReason closeReason = null;
        // Parameter of an @OnError call
        public volatile Throwable onErrorThrowable = null;

        // This is set to true for tests where the @OnMessage should send a message
        public volatile boolean onMessageSends = false;

        // When set, the @OnMessage closes the session with this reason
        public volatile CloseReason onMessageClose = null;

        // The session passed to the @OnOpen
        public volatile Session session = null;

        // When set, the @OnClose waits for this latch and then uses the session
        public volatile CountDownLatch onCloseWait = null;
        public final CountDownLatch onCloseComplete = new CountDownLatch(1);
        // Thrown when the @OnClose used the session, or set if the @OnClose stopped waiting before it was triggered
        public volatile Throwable onCloseThrowable = null;
    }


    private static void awaitLatch(CountDownLatch latch, String failMessage) {
        try {
            if (!latch.await(5000, TimeUnit.MILLISECONDS)) {
                Assert.fail(failMessage);
            }
        } catch (InterruptedException e) {
            // Won't happen
            throw new RuntimeException(e);
        }
    }


    public static void awaitOnClose(CloseCode... codes) {
        Set<CloseCode> set = new HashSet<>(Arrays.asList(codes));
        awaitOnClose(set);
    }


    public static void awaitOnClose(Set<CloseCode> codes) {
        awaitLatch(events.onCloseCalled, "onClose not called");
        CloseCode received = events.closeReason.getCloseCode();
        Assert.assertTrue("Rx: " + received, codes.contains(received));
    }


    public static void awaitOnError(Class<? extends Throwable> exceptionClazz) {
        awaitLatch(events.onErrorCalled, "onError not called");
        Assert.assertTrue(events.onErrorThrowable.getClass().getName(),
                exceptionClazz.isAssignableFrom(events.onErrorThrowable.getClass()));
    }


    @Override
    @Before
    public void setUp() throws Exception {
        super.setUp();
        events = new Events();
    }


    @Test
    public void testTcpClose() throws Exception {
        startServer(TestEndpointConfig.class);

        TesterWsClient client = new TesterWsClient("localhost", getPort());
        client.httpUpgrade(BaseEndpointConfig.PATH);
        client.closeSocket();

        awaitOnClose(CloseCodes.CLOSED_ABNORMALLY);
    }


    @Test
    public void testTcpReset() throws Exception {
        startServer(TestEndpointConfig.class);

        TesterWsClient client = new TesterWsClient("localhost", getPort());
        client.httpUpgrade(BaseEndpointConfig.PATH);
        client.forceCloseSocket();

        // A TCP reset causes an IOException when the server reads from
        // the connection. Per WSC-5.2.2-2, errors arising during the
        // functioning of the endpoint must be reported via onError.
        awaitOnError(IOException.class);
        awaitOnClose(CloseCodes.CLOSED_ABNORMALLY);
    }


    @Test
    public void testWsCloseThenTcpClose() throws Exception {
        startServer(TestEndpointConfig.class);

        TesterWsClient client = new TesterWsClient("localhost", getPort());
        client.httpUpgrade(BaseEndpointConfig.PATH);
        client.sendCloseFrame(CloseCodes.GOING_AWAY);
        client.closeSocket();

        awaitOnClose(CloseCodes.GOING_AWAY);
    }


    @Test
    public void testWsCloseThenTcpReset() throws Exception {
        startServer(TestEndpointConfig.class);

        TesterWsClient client = new TesterWsClient("localhost", getPort());
        client.httpUpgrade(BaseEndpointConfig.PATH);
        client.sendCloseFrame(CloseCodes.GOING_AWAY);
        client.forceCloseSocket();

        // WebSocket 1.1, section 2.1.5 requires this to be CLOSED_ABNORMALLY if
        // the container initiates the close and the close code from the client
        // if the client initiates it. When the client resets the TCP connection
        // after sending the close, different operating systems react different
        // ways. Some present the close message then drop the connection, some
        // just drop the connection. Therefore, this test has to handle both
        // close codes.
        awaitOnClose(CloseCodes.CLOSED_ABNORMALLY, CloseCodes.GOING_AWAY);
    }


    @Test
    public void testTcpCloseInOnMessage() throws Exception {
        startServer(TestEndpointConfig.class);

        TesterWsClient client = new TesterWsClient("localhost", getPort());
        client.httpUpgrade(BaseEndpointConfig.PATH);
        client.sendTextMessage("Test");
        awaitLatch(events.onMessageCalled, "onMessage not called");

        client.closeSocket();
        events.onMessageWait.countDown();

        awaitOnClose(CloseCodes.CLOSED_ABNORMALLY);
    }

    @Test
    public void testCustomCloseCode() throws Exception {
        startServer(TestEndpointConfig.class);

        TesterWsClient client = new TesterWsClient("localhost", getPort());
        client.httpUpgrade(BaseEndpointConfig.PATH);
        client.sendCloseFrame(CloseCodes.getCloseCode(3500));
        client.closeSocket();

        awaitLatch(events.onCloseCalled, "onClose not called");
        Assert.assertEquals(3500, events.closeReason.getCloseCode().getCode());
    }


    @Test
    public void testTcpResetInOnMessage() throws Exception {
        startServer(TestEndpointConfig.class);

        TesterWsClient client = new TesterWsClient("localhost", getPort());
        client.httpUpgrade(BaseEndpointConfig.PATH);
        client.sendTextMessage("Test");
        awaitLatch(events.onMessageCalled, "onMessage not called");

        client.forceCloseSocket();
        events.onMessageWait.countDown();

        awaitOnError(IOException.class);
        awaitOnClose(CloseCodes.CLOSED_ABNORMALLY);
    }


    @Test
    public void testTcpCloseWhenOnMessageSends() throws Exception {
        events.onMessageSends = true;
        testTcpCloseInOnMessage();
    }


    @Test
    public void testTcpResetWhenOnMessageSends() throws Exception {
        events.onMessageSends = true;
        testTcpResetInOnMessage();
    }


    @Test
    public void testWsCloseThenTcpCloseWhenOnMessageSends() throws Exception {
        events.onMessageSends = true;

        startServer(TestEndpointConfig.class);

        TesterWsClient client = new TesterWsClient("localhost", getPort());
        client.httpUpgrade(BaseEndpointConfig.PATH);
        client.sendTextMessage("Test");
        awaitLatch(events.onMessageCalled, "onMessage not called");

        client.sendCloseFrame(CloseCodes.NORMAL_CLOSURE);
        client.closeSocket();
        events.onMessageWait.countDown();

        awaitOnClose(CloseCodes.CLOSED_ABNORMALLY);
    }


    @Test
    public void testWsCloseThenTcpResetWhenOnMessageSends() throws Exception {
        events.onMessageSends = true;

        startServer(TestEndpointConfig.class);

        TesterWsClient client = new TesterWsClient("localhost", getPort());
        client.httpUpgrade(BaseEndpointConfig.PATH);
        client.sendTextMessage("Test");
        awaitLatch(events.onMessageCalled, "onMessage not called");

        client.sendCloseFrame(CloseCodes.NORMAL_CLOSURE);
        client.forceCloseSocket();
        events.onMessageWait.countDown();

        awaitOnClose(CloseCodes.CLOSED_ABNORMALLY);
    }


    @Test
    public void testNoStatusCodeNotSentOnWire() throws Exception {
        // RFC 6455, section 7.4.1: 1005 must not be set in a Close frame
        doTestCloseFrameSent(new CloseReason(CloseCodes.NO_STATUS_CODE, "Test"), EMPTY_CLOSE_FRAME);
    }


    @Test
    public void testCustomNoStatusCodeNotSentOnWire() throws Exception {
        // As above, for a CloseCode that is not one of the CloseCodes
        doTestCloseFrameSent(new CloseReason(() -> 1005, "Test"), EMPTY_CLOSE_FRAME);
    }


    @Test
    public void testTlsHandshakeFailureNotSentOnWire() throws Exception {
        // RFC 6455, section 7.4.1: 1015 must not be set in a Close frame
        doTestCloseFrameSent(new CloseReason(CloseCodes.TLS_HANDSHAKE_FAILURE, ""), PROTOCOL_ERROR_CLOSE_FRAME);
    }


    @Test
    public void testCustomTlsHandshakeFailureNotSentOnWire() throws Exception {
        // As above, for a CloseCode that is not one of the CloseCodes
        doTestCloseFrameSent(new CloseReason(() -> 1015, ""), PROTOCOL_ERROR_CLOSE_FRAME);
    }


    @Test
    public void testCustomClosedAbnormallyNotSentOnWire() throws Exception {
        // RFC 6455, section 7.4.1: 1006 must not be set in a Close frame
        doTestCloseFrameSent(new CloseReason(() -> 1006, ""), PROTOCOL_ERROR_CLOSE_FRAME);
    }


    private void doTestCloseFrameSent(CloseReason closeReason, byte[] expectedFrame) throws Exception {
        events.onMessageClose = closeReason;
        events.onMessageWait.countDown();

        startServer(TestEndpointConfig.class);

        TesterWsClient client = new TesterWsClient("localhost", getPort());
        try {
            client.httpUpgrade(BaseEndpointConfig.PATH);
            client.sendTextMessage("Test");

            assertFrameReceived(client, expectedFrame);

            // The end point is told the close code that the application used
            awaitLatch(events.onCloseCalled, "onClose not called");
            Assert.assertEquals(closeReason.getCloseCode().getCode(), events.closeReason.getCloseCode().getCode());
        } finally {
            // Otherwise the session waits for the client's close frame until the session close timeout expires
            client.closeSocket();
        }
    }


    @Test
    public void testEmptyCloseFrame() throws Exception {
        startServer(TestEndpointConfig.class);

        TesterWsClient client = new TesterWsClient("localhost", getPort());
        try {
            client.httpUpgrade(BaseEndpointConfig.PATH);
            client.sendCloseFrame();

            // RFC 6455, section 7.1.5: a Close frame without a status code is reported as 1005
            awaitOnClose(CloseCodes.NO_STATUS_CODE);

            // There is no status code to echo in the response
            assertFrameReceived(client, EMPTY_CLOSE_FRAME);
        } finally {
            client.closeSocket();
        }
    }


    /*
     * A session that has sent a close frame waits for the client's close frame. If the connector closes the connection
     * first, that frame is never going to arrive. The close has to be completed then rather than when the session close
     * timeout expires.
     */
    @Test
    public void testConnectorStopCompletesClose() throws Exception {
        events.onMessageClose = new CloseReason(CloseCodes.NORMAL_CLOSURE, "");
        events.onMessageWait.countDown();

        startServer(TestEndpointConfig.class);

        TesterWsClient client = new TesterWsClient("localhost", getPort());
        try {
            client.httpUpgrade(BaseEndpointConfig.PATH);
            client.sendTextMessage("Test");

            assertFrameReceived(client, NORMAL_CLOSE_FRAME);
            awaitOnClose(CloseCodes.NORMAL_CLOSURE);
            Assert.assertEquals(1, getBackgroundProcessCount());

            // The client has not replied and has not closed the connection
            getTomcatInstance().stop();

            // Well short of the session close timeout
            int count = 0;
            while (getBackgroundProcessCount() > 0 && count < 50) {
                Thread.sleep(100);
                count++;
            }
            Assert.assertEquals(0, getBackgroundProcessCount());
        } finally {
            client.closeSocket();
        }
    }


    /*
     * As above, but the connector closes the connection while the end point's close handling is still running. The
     * session has to remain usable until that returns. Note: the session is closed by an application thread. A
     * container thread processing the connection would delay the notification that the connection has been closed
     * until it had finished.
     */
    @Test
    public void testConnectorStopDuringOnClose() throws Exception {
        events.onMessageWait.countDown();
        events.onCloseWait = new CountDownLatch(1);

        startServer(TestEndpointConfig.class);

        TesterWsClient client = new TesterWsClient("localhost", getPort());
        try {
            client.httpUpgrade(BaseEndpointConfig.PATH);
            client.sendTextMessage("Test");
            awaitLatch(events.onMessageCalled, "onMessage not called");

            Thread close = new Thread(() -> {
                try {
                    events.session.close();
                } catch (IOException e) {
                    log.error("Close failed", e);
                }
            });
            close.start();

            assertFrameReceived(client, NORMAL_CLOSE_FRAME);
            // The end point's close handling is now waiting
            awaitOnClose(CloseCodes.NORMAL_CLOSURE);

            getTomcatInstance().stop();

            /*
             * The connector may close the connection on another thread, after the stop has returned. The session is
             * told that the connection has been closed before the socket is closed, so that has happened by the time
             * the client sees the end of the stream.
             */
            Assert.assertEquals(-1, client.read(new byte[1]));

            events.onCloseWait.countDown();
            awaitLatch(events.onCloseComplete, "onClose did not complete");
            Assert.assertNull(events.onCloseThrowable);

            // The thread that called the end point's close handling completes the close
            close.join(10000);
            Assert.assertFalse(close.isAlive());
            Assert.assertEquals(0, getBackgroundProcessCount());
        } finally {
            events.onCloseWait.countDown();
            client.closeSocket();
        }
    }


    /*
     * A session that is open and idle is not processing anything when the connector closes its connection, so there is
     * no failed read to tell it that the connection has gone. The session has to be closed at that point rather than
     * remaining open, without a connection, until the web application is stopped.
     */
    @Test
    public void testConnectorStopClosesOpenSession() throws Exception {
        Tomcat tomcat = startServer(TestEndpointConfig.class);
        AbstractProtocol<?> protocol = (AbstractProtocol<?>) tomcat.getConnector().getProtocolHandler();

        TesterWsClient client = new TesterWsClient("localhost", getPort());
        try {
            client.httpUpgrade(BaseEndpointConfig.PATH);

            // The connection is idle once the end point has been opened and no thread is processing the connection
            int count = 0;
            while (protocol.getWaitingProcessorCount() == 0 && count < 50) {
                Thread.sleep(100);
                count++;
            }
            Assert.assertEquals(1, protocol.getWaitingProcessorCount());
            Session session = events.session;
            Assert.assertTrue(session.isOpen());
            Assert.assertEquals(1, getBackgroundProcessCount());

            // Only the connector is stopped. Stopping the web application closes the sessions that are open.
            tomcat.getConnector().stop();

            // No close frame was received and none could be sent
            awaitOnClose(CloseCodes.CLOSED_ABNORMALLY);

            // The session is closed after the end point's onClose method returns
            count = 0;
            while (session.isOpen() && count < 50) {
                Thread.sleep(100);
                count++;
            }
            Assert.assertFalse(session.isOpen());

            count = 0;
            while (getBackgroundProcessCount() > 0 && count < 50) {
                Thread.sleep(100);
                count++;
            }
            Assert.assertEquals(0, getBackgroundProcessCount());
        } finally {
            client.closeSocket();
        }
    }


    private static void assertFrameReceived(TesterWsClient client, byte[] expectedFrame) throws IOException {
        byte[] frame = new byte[125];
        int read = readFrame(client, frame, expectedFrame.length);

        Assert.assertEquals(expectedFrame.length, read);
        Assert.assertArrayEquals(expectedFrame, Arrays.copyOf(frame, read));
    }


    private static int readFrame(TesterWsClient client, byte[] frame, int expected) throws IOException {
        byte[] chunk = new byte[frame.length];
        int total = 0;
        // A frame may arrive in more than one TCP read
        while (total < expected) {
            int read = client.read(chunk);
            if (read < 0) {
                break;
            }
            System.arraycopy(chunk, 0, frame, total, Math.min(read, frame.length - total));
            total += read;
        }
        return total;
    }


    public static class TestEndpoint {

        @OnOpen
        public void onOpen(Session session) {
            log.info("Session opened");
            events.session = session;
        }

        @OnMessage
        public void onMessage(Session session, String message) {
            log.info("Message received: " + message);
            events.onMessageCalled.countDown();
            awaitLatch(events.onMessageWait, "onMessageWait not triggered");

            if (events.onMessageClose != null) {
                try {
                    session.close(events.onMessageClose);
                } catch (IOException e) {
                    log.info("close failed", e);
                }
                return;
            }

            if (events.onMessageSends) {
                try {
                    int count = 0;
                    // The latches above are meant to ensure the correct
                    // sequence of events but in some cases, particularly with
                    // APR, there is a short delay between the client closing /
                    // resetting the connection and the server recognising that
                    // fact. This loop tries to ensure that it lasts much longer
                    // than that delay so any close / reset from the client
                    // triggers an error here.
                    while (count < 10) {
                        count++;
                        session.getBasicRemote().sendText("Test reply");
                        Thread.sleep(500);
                    }
                } catch (IOException | InterruptedException e) {
                    // Expected to fail
                }
            }
        }

        @OnError
        public void onError(Throwable t) {
            log.info("onError", t);
            events.onErrorThrowable = t;
            events.onErrorCalled.countDown();
        }

        @OnClose
        public void onClose(Session session, CloseReason cr) {
            log.info("onClose: " + cr);
            events.closeReason = cr;
            events.onCloseCalled.countDown();

            CountDownLatch onCloseWait = events.onCloseWait;
            if (onCloseWait != null) {
                try {
                    if (onCloseWait.await(10, TimeUnit.SECONDS)) {
                        session.getUserProperties();
                    } else {
                        // The session must not be used before the test triggers it. That would not be the test intended.
                        events.onCloseThrowable = new TimeoutException("onCloseWait not triggered");
                    }
                } catch (Throwable t) {
                    // Includes an interrupt while waiting
                    events.onCloseThrowable = t;
                }
                events.onCloseComplete.countDown();
            }
        }
    }


    public static class TestEndpointConfig extends BaseEndpointConfig {

        @Override
        protected Class<?> getEndpointClass() {
            return TestEndpoint.class;
        }

    }


    public abstract static class BaseEndpointConfig extends TesterEndpointConfig {

        public static final String PATH = "/test";

        @Override
        protected ServerEndpointConfig getServerEndpointConfig() {
            return ServerEndpointConfig.Builder.create(getEndpointClass(), PATH).build();
        }
    }
}
