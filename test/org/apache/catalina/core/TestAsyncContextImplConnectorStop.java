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
package org.apache.catalina.core;

import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;

import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.Wrapper;
import org.apache.catalina.connector.Connector;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.coyote.AbstractProtocol;
import org.apache.tomcat.util.threads.ThreadPoolExecutor;

/**
 * Stopping a connector times out the asynchronous requests that are still waiting. Stopping waits, for no longer than
 * executorTerminationTimeoutMillis, for those timeouts to be picked up by a container thread so that the application is
 * notified even when the container threads are busy.
 */
public class TestAsyncContextImplConnectorStop extends TomcatBaseTest {

    /*
     * Upper limit for stopping the connector in the tests that set executorTerminationTimeoutMillis to 1000ms. Stopping
     * may wait for that long twice: for the timeouts to be picked up and for the executor to terminate.
     */
    private static final long STOP_LIMIT_MILLIS = 5000;

    @Test
    public void testTimeoutOnConnectorStopWithBusyExecutor() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Connector connector = tomcat.getConnector();
        // A single container thread so that the timeout cannot be processed while that thread is busy
        Assert.assertTrue(connector.setProperty("maxThreads", "1"));
        Assert.assertTrue(connector.setProperty("minSpareThreads", "1"));
        Assert.assertTrue(connector.setProperty("executorTerminationTimeoutMillis", "5000"));

        Context ctx = getProgrammaticRootContext();
        AsyncServlet asyncServlet = new AsyncServlet(null);
        BusyServlet busyServlet = new BusyServlet();
        addServlets(ctx, asyncServlet, busyServlet);

        tomcat.start();

        startRequest("/async");
        Assert.assertTrue(asyncServlet.started.await(10, TimeUnit.SECONDS));
        // The busy request can only start once the async request has released the single container thread
        startRequest("/busy");
        Assert.assertTrue(busyServlet.started.await(10, TimeUnit.SECONDS));

        // The container thread becomes free while the connector is stopping
        Thread releaser = new Thread(() -> {
            try {
                Thread.sleep(500);
            } catch (InterruptedException ie) {
                // Ignore
            } finally {
                busyServlet.release.countDown();
            }
        });
        releaser.setDaemon(true);
        releaser.start();
        try {
            connector.stop();
        } finally {
            busyServlet.release.countDown();
        }

        Assert.assertTrue("onTimeout() was not called", asyncServlet.timeout.await(10, TimeUnit.SECONDS));
        Assert.assertTrue("onComplete() was not called", asyncServlet.complete.await(10, TimeUnit.SECONDS));
    }


    @Test
    public void testConnectorStopWhenOnTimeoutBlocks() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Connector connector = tomcat.getConnector();
        Assert.assertTrue(connector.setProperty("executorTerminationTimeoutMillis", "1000"));

        Context ctx = getProgrammaticRootContext();
        CountDownLatch releaseOnTimeout = new CountDownLatch(1);
        AsyncServlet asyncServlet = new AsyncServlet(releaseOnTimeout);
        addServlets(ctx, asyncServlet, new BusyServlet());

        tomcat.start();

        startRequest("/async");
        Assert.assertTrue(asyncServlet.started.await(10, TimeUnit.SECONDS));

        try {
            long stopMillis = stopConnector(connector);
            Assert.assertTrue("onTimeout() was not called", asyncServlet.timeout.await(10, TimeUnit.SECONDS));
            Assert.assertTrue("Stopping took [" + stopMillis + "] ms", stopMillis < STOP_LIMIT_MILLIS);
        } finally {
            releaseOnTimeout.countDown();
        }
    }


    @Test
    public void testConnectorStopWhenExecutorStaysBusy() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Connector connector = tomcat.getConnector();
        Assert.assertTrue(connector.setProperty("maxThreads", "1"));
        Assert.assertTrue(connector.setProperty("minSpareThreads", "1"));
        Assert.assertTrue(connector.setProperty("executorTerminationTimeoutMillis", "1000"));

        Context ctx = getProgrammaticRootContext();
        AsyncServlet asyncServlet = new AsyncServlet(null);
        BusyServlet busyServlet = new BusyServlet();
        addServlets(ctx, asyncServlet, busyServlet);

        tomcat.start();

        startRequest("/async");
        Assert.assertTrue(asyncServlet.started.await(10, TimeUnit.SECONDS));
        startRequest("/busy");
        Assert.assertTrue(busyServlet.started.await(10, TimeUnit.SECONDS));

        try {
            long stopMillis = stopConnector(connector);
            Assert.assertTrue("Stopping took [" + stopMillis + "] ms", stopMillis < STOP_LIMIT_MILLIS);
        } finally {
            busyServlet.release.countDown();
        }
    }


    @Test
    public void testConnectorPausedWhileWaitingForTimeouts() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Connector connector = tomcat.getConnector();
        Assert.assertTrue(connector.setProperty("maxThreads", "1"));
        Assert.assertTrue(connector.setProperty("minSpareThreads", "1"));
        Assert.assertTrue(connector.setProperty("executorTerminationTimeoutMillis", "5000"));

        Context ctx = getProgrammaticRootContext();
        AsyncServlet asyncServlet = new AsyncServlet(null);
        BusyServlet busyServlet = new BusyServlet();
        addServlets(ctx, asyncServlet, busyServlet);

        tomcat.start();

        startRequest("/async");
        Assert.assertTrue(asyncServlet.started.await(10, TimeUnit.SECONDS));
        startRequest("/busy");
        Assert.assertTrue(busyServlet.started.await(10, TimeUnit.SECONDS));

        // Stop the connector directly, as JMX or an embedded application does, so that its service does not pause it
        AbstractProtocol<?> protocol = (AbstractProtocol<?>) connector.getProtocolHandler();
        AtomicLong stopStart = new AtomicLong();
        ExecutorService stopper = Executors.newSingleThreadExecutor();
        try {
            Future<?> stop = stopper.submit(() -> {
                stopStart.set(System.nanoTime());
                connector.stop();
                return null;
            });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!protocol.isPaused() && System.nanoTime() < deadline) {
                Thread.sleep(50);
            }
            long pauseMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - stopStart.get());
            // Without the pause, the endpoint is only paused once the wait of 5000ms is over
            Assert.assertTrue("The connector was paused [" + pauseMillis + "] ms after stopping started",
                    protocol.isPaused() && pauseMillis < 2500);

            busyServlet.release.countDown();
            stop.get(10, TimeUnit.SECONDS);
        } finally {
            busyServlet.release.countDown();
            stopper.shutdownNow();
        }
    }


    @Test
    public void testConnectorStaysPausedIfResumedWhileWaiting() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Connector connector = tomcat.getConnector();
        Assert.assertTrue(connector.setProperty("maxThreads", "1"));
        Assert.assertTrue(connector.setProperty("minSpareThreads", "1"));
        Assert.assertTrue(connector.setProperty("executorTerminationTimeoutMillis", "5000"));

        Context ctx = getProgrammaticRootContext();
        AsyncServlet asyncServlet = new AsyncServlet(null);
        BusyServlet busyServlet = new BusyServlet();
        addServlets(ctx, asyncServlet, busyServlet);

        tomcat.start();

        startRequest("/async");
        Assert.assertTrue(asyncServlet.started.await(10, TimeUnit.SECONDS));
        startRequest("/busy");
        Assert.assertTrue(busyServlet.started.await(10, TimeUnit.SECONDS));

        AbstractProtocol<?> protocol = (AbstractProtocol<?>) connector.getProtocolHandler();
        ExecutorService stopper = Executors.newSingleThreadExecutor();
        try {
            Future<?> stop = stopper.submit(() -> {
                connector.stop();
                return null;
            });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!protocol.isPaused() && System.nanoTime() < deadline) {
                Thread.sleep(50);
            }
            Assert.assertTrue(protocol.isPaused());

            // Another thread resumes the connector while stopping waits for the timeouts
            connector.resume();
            deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (!protocol.isPaused() && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            Assert.assertFalse("The connector stopped without waiting", stop.isDone());
            Assert.assertTrue("The connector accepts new connections while waiting", protocol.isPaused());

            busyServlet.release.countDown();
            stop.get(10, TimeUnit.SECONDS);
        } finally {
            busyServlet.release.countDown();
            stopper.shutdownNow();
        }
    }


    @Test
    public void testTimeoutOnConnectorStopQueuedBehindRead() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Connector connector = tomcat.getConnector();
        Assert.assertTrue(connector.setProperty("maxThreads", "1"));
        Assert.assertTrue(connector.setProperty("minSpareThreads", "1"));
        Assert.assertTrue(connector.setProperty("executorTerminationTimeoutMillis", "5000"));

        Context ctx = getProgrammaticRootContext();
        ReadServlet readServlet = new ReadServlet();
        Wrapper readWrapper = Tomcat.addServlet(ctx, "read", readServlet);
        readWrapper.setAsyncSupported(true);
        ctx.addServletMapping("/read", "read");
        BusyServlet busyServlet = new BusyServlet();
        addServlets(ctx, new AsyncServlet(null), busyServlet);

        tomcat.start();

        try (Socket socket = new Socket("localhost", getPort())) {
            OutputStream os = socket.getOutputStream();
            os.write(("POST /read HTTP/1.1\r\nHost: localhost\r\nContent-Length: 10\r\n\r\n").getBytes(
                    StandardCharsets.ISO_8859_1));
            os.flush();
            Assert.assertTrue(readServlet.started.await(10, TimeUnit.SECONDS));

            startRequest("/busy");
            Assert.assertTrue(busyServlet.started.await(10, TimeUnit.SECONDS));

            // The read event is queued behind the busy request, and the timeout forced by stopping behind the read
            ThreadPoolExecutor executor = (ThreadPoolExecutor) connector.getProtocolHandler().getExecutor();
            os.write("0123456789".getBytes(StandardCharsets.ISO_8859_1));
            os.flush();
            awaitQueueSize(executor, 1);

            ExecutorService stopper = Executors.newSingleThreadExecutor();
            try {
                Future<?> stop = stopper.submit(() -> {
                    connector.stop();
                    return null;
                });
                awaitQueueSize(executor, 2);
                busyServlet.release.countDown();

                Assert.assertTrue("onDataAvailable() was not called",
                        readServlet.dataAvailable.await(10, TimeUnit.SECONDS));
                Assert.assertTrue("onTimeout() was not called", readServlet.timeout.await(10, TimeUnit.SECONDS));
                stop.get(10, TimeUnit.SECONDS);
            } finally {
                busyServlet.release.countDown();
                stopper.shutdownNow();
            }
        }
    }


    @Test
    public void testTimeoutsOnConnectorStopWithMultipleRequests() throws Exception {
        final int requestCount = 4;

        Tomcat tomcat = getTomcatInstance();
        Connector connector = tomcat.getConnector();
        // A single container thread so that the timeouts are processed one after the other
        Assert.assertTrue(connector.setProperty("maxThreads", "1"));
        Assert.assertTrue(connector.setProperty("minSpareThreads", "1"));
        Assert.assertTrue(connector.setProperty("executorTerminationTimeoutMillis", "10000"));

        Context ctx = getProgrammaticRootContext();
        MultipleAsyncServlet servlet = new MultipleAsyncServlet(requestCount);
        Wrapper wrapper = Tomcat.addServlet(ctx, "multiple", servlet);
        wrapper.setAsyncSupported(true);
        ctx.addServletMapping("/multiple", "multiple");

        tomcat.start();

        ExecutorService stopper = Executors.newSingleThreadExecutor();
        try {
            for (int i = 0; i < requestCount; i++) {
                startRequest("/multiple");
            }
            AbstractProtocol<?> protocol = (AbstractProtocol<?>) connector.getProtocolHandler();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (protocol.getWaitingProcessorCount() < requestCount && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            Assert.assertEquals(requestCount, protocol.getWaitingProcessorCount());

            Future<?> stop = stopper.submit(() -> {
                connector.stop();
                return null;
            });
            for (int i = 0; i < requestCount; i++) {
                Assert.assertTrue("Only [" + i + "] timeouts were processed",
                        servlet.timeoutStarted.tryAcquire(10, TimeUnit.SECONDS));
                // Block the container thread for long enough that the timeouts still queued are discarded if stopping
                // does not wait for all of them
                Thread.sleep(500);
                servlet.timeoutRelease.release();
            }
            stop.get(20, TimeUnit.SECONDS);
        } finally {
            servlet.timeoutRelease.release(requestCount);
            stopper.shutdownNow();
        }

        for (int i = 0; i < requestCount; i++) {
            Assert.assertEquals("onTimeout() calls for request [" + i + "]", 1, servlet.timeouts.get(i));
            Assert.assertEquals("onComplete() calls for request [" + i + "]", 1, servlet.completes.get(i));
        }
    }


    @Test
    public void testConnectorStopWithoutWaitingProcessors() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Connector connector = tomcat.getConnector();
        Assert.assertTrue(connector.setProperty("executorTerminationTimeoutMillis", "5000"));

        Context ctx = getProgrammaticRootContext();
        addServlets(ctx, new AsyncServlet(null), new BusyServlet());

        tomcat.start();

        long stopMillis = stopConnector(connector);
        Assert.assertTrue("Stopping took [" + stopMillis + "] ms", stopMillis < 2500);
    }


    private static long stopConnector(Connector connector) throws Exception {
        ExecutorService stopper = Executors.newSingleThreadExecutor();
        try {
            long start = System.nanoTime();
            Future<?> stop = stopper.submit(() -> {
                connector.stop();
                return null;
            });
            stop.get(10, TimeUnit.SECONDS);
            return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        } finally {
            stopper.shutdownNow();
        }
    }


    private static void addServlets(Context ctx, AsyncServlet asyncServlet, BusyServlet busyServlet) {
        Wrapper asyncWrapper = Tomcat.addServlet(ctx, "async", asyncServlet);
        asyncWrapper.setAsyncSupported(true);
        ctx.addServletMapping("/async", "async");
        Tomcat.addServlet(ctx, "busy", busyServlet);
        ctx.addServletMapping("/busy", "busy");
    }


    private void startRequest(String path) {
        Thread client = new Thread(() -> {
            try {
                getUrl("http://localhost:" + getPort() + path);
            } catch (IOException ioe) {
                // Expected. The connection is closed when the connector stops.
            }
        });
        client.setDaemon(true);
        client.start();
    }


    private static void awaitQueueSize(ThreadPoolExecutor executor, int size) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (executor.getQueue().size() < size && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        Assert.assertTrue("Queued tasks [" + executor.getQueue().size() + "]", executor.getQueue().size() >= size);
    }


    private static void awaitIgnoringInterrupts(CountDownLatch latch) {
        boolean released = false;
        while (!released) {
            try {
                released = latch.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException ie) {
                // Ignore. Model application code that does not respond to interrupts.
            }
        }
    }


    private static class AsyncServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        private final transient CountDownLatch started = new CountDownLatch(1);
        private final transient CountDownLatch timeout = new CountDownLatch(1);
        private final transient CountDownLatch complete = new CountDownLatch(1);
        private final transient CountDownLatch blockOnTimeoutUntil;

        AsyncServlet(CountDownLatch blockOnTimeoutUntil) {
            this.blockOnTimeoutUntil = blockOnTimeoutUntil;
        }

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
            AsyncContext asyncContext = req.startAsync();
            asyncContext.setTimeout(TimeUnit.MINUTES.toMillis(1));
            asyncContext.addListener(new AsyncListener() {

                @Override
                public void onTimeout(AsyncEvent event) throws IOException {
                    timeout.countDown();
                    if (blockOnTimeoutUntil != null) {
                        awaitIgnoringInterrupts(blockOnTimeoutUntil);
                    }
                    event.getAsyncContext().complete();
                }

                @Override
                public void onComplete(AsyncEvent event) throws IOException {
                    complete.countDown();
                }

                @Override
                public void onError(AsyncEvent event) throws IOException {
                    // NO-OP
                }

                @Override
                public void onStartAsync(AsyncEvent event) throws IOException {
                    // NO-OP
                }
            });
            resp.setContentType("text/plain");
            resp.getWriter().write("OK");
            resp.flushBuffer();
            started.countDown();
        }
    }


    private static class MultipleAsyncServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        private final transient AtomicInteger requests = new AtomicInteger();
        private final transient AtomicIntegerArray timeouts;
        private final transient AtomicIntegerArray completes;
        private final transient Semaphore timeoutStarted = new Semaphore(0);
        private final transient Semaphore timeoutRelease = new Semaphore(0);

        MultipleAsyncServlet(int requestCount) {
            timeouts = new AtomicIntegerArray(requestCount);
            completes = new AtomicIntegerArray(requestCount);
        }

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
            int index = requests.getAndIncrement();
            AsyncContext asyncContext = req.startAsync();
            asyncContext.setTimeout(TimeUnit.MINUTES.toMillis(1));
            asyncContext.addListener(new AsyncListener() {

                @Override
                public void onTimeout(AsyncEvent event) throws IOException {
                    timeouts.incrementAndGet(index);
                    timeoutStarted.release();
                    timeoutRelease.acquireUninterruptibly();
                    event.getAsyncContext().complete();
                }

                @Override
                public void onComplete(AsyncEvent event) throws IOException {
                    completes.incrementAndGet(index);
                }

                @Override
                public void onError(AsyncEvent event) throws IOException {
                    // NO-OP
                }

                @Override
                public void onStartAsync(AsyncEvent event) throws IOException {
                    // NO-OP
                }
            });
        }
    }


    private static class BusyServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        private final transient CountDownLatch started = new CountDownLatch(1);
        private final transient CountDownLatch release = new CountDownLatch(1);

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
            started.countDown();
            // Keep the container thread busy, ignoring the interrupt sent when the executor is shut down
            awaitIgnoringInterrupts(release);
            resp.setContentType("text/plain");
            resp.getWriter().write("OK");
        }
    }

    private static class ReadServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        private final transient CountDownLatch started = new CountDownLatch(1);
        private final transient CountDownLatch dataAvailable = new CountDownLatch(1);
        private final transient CountDownLatch timeout = new CountDownLatch(1);

        @Override
        protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
            AsyncContext asyncContext = req.startAsync();
            asyncContext.setTimeout(TimeUnit.MINUTES.toMillis(1));
            asyncContext.addListener(new AsyncListener() {

                @Override
                public void onTimeout(AsyncEvent event) throws IOException {
                    timeout.countDown();
                    event.getAsyncContext().complete();
                }

                @Override
                public void onStartAsync(AsyncEvent event) throws IOException {
                    // NO-OP
                }

                @Override
                public void onError(AsyncEvent event) throws IOException {
                    // NO-OP
                }

                @Override
                public void onComplete(AsyncEvent event) throws IOException {
                    // NO-OP
                }
            });
            ServletInputStream input = req.getInputStream();
            input.setReadListener(new ReadListener() {

                @Override
                public void onDataAvailable() throws IOException {
                    byte[] buffer = new byte[16];
                    while (input.isReady() && input.read(buffer) > 0) {
                        // Discard the data
                    }
                    dataAvailable.countDown();
                    try {
                        // Keep processing the read event while stopping checks whether the timeout has started
                        Thread.sleep(1000);
                    } catch (InterruptedException ie) {
                        // Stopping has given up waiting and shut the executor down
                    }
                }

                @Override
                public void onAllDataRead() throws IOException {
                    // NO-OP. Wait for the timeout.
                }

                @Override
                public void onError(Throwable throwable) {
                    // NO-OP
                }
            });
            started.countDown();
        }
    }
}
