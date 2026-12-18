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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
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
        ExecutorService stopper = Executors.newSingleThreadExecutor();
        try {
            Future<?> stop = stopper.submit(() -> {
                connector.stop();
                return null;
            });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (!protocol.isPaused() && System.nanoTime() < deadline) {
                Thread.sleep(50);
            }
            Assert.assertFalse("The connector stopped without waiting", stop.isDone());
            Assert.assertTrue("The connector accepts new connections while waiting",
                    protocol.isPaused());

            busyServlet.release.countDown();
            stop.get(10, TimeUnit.SECONDS);
        } finally {
            busyServlet.release.countDown();
            stopper.shutdownNow();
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
}
