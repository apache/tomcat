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
package org.apache.catalina.valves;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import jakarta.servlet.ServletException;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.session.StandardSession;
import org.apache.tomcat.unittest.TesterRequest;
import org.apache.tomcat.unittest.TesterResponse;

public class TestPersistentValve {

    @Test
    public void testSemaphore() throws Exception {
        // Create the test objects
        PersistentValve pv = new PersistentValve();
        Request request = new TesterRequest();
        Response response = new TesterResponse();
        TesterValve testerValve = new TesterValve();

        // Configure the test objects
        request.setRequestedSessionId("1234");
        // The default is not to wait for the semaphore. Wait so the concurrency limit is tested for all the requests.
        pv.setSemaphoreAcquireTime(-1);

        // Plumb the test objects together
        pv.setContainer(request.getContext());
        pv.setNext(testerValve);

        // Call the necessary lifecycle methods
        pv.init();

        // Run the test
        Thread[] threads = new Thread[5];

        for (int i = 0; i < threads.length; i++) {
            threads[i] = new Thread(() -> {
                try {
                    pv.invoke(request, response);
                } catch (IOException | ServletException e) {
                    throw new RuntimeException(e);
                }
            });
        }

        for (Thread thread : threads) {
            thread.start();
        }

        for (Thread thread : threads) {
            thread.join();
        }

        Assert.assertEquals(1, testerValve.getMaximumConcurrency());
    }


    @Test
    public void testFilterMatchBypassesSession() throws Exception {
        PersistentValve pv = new PersistentValve();
        Request request = new TesterRequest();
        Response response = new TesterResponse();
        TesterValve testerValve = new TesterValve();

        pv.setFilter(".*\\.html");
        request.setRequestedSessionId("1234");

        pv.setContainer(request.getContext());
        pv.setNext(testerValve);
        pv.init();

        Thread[] threads = new Thread[2];

        for (int i = 0; i < threads.length; i++) {
            threads[i] = new Thread(() -> {
                try {
                    pv.invoke(request, response);
                } catch (IOException | ServletException e) {
                    throw new RuntimeException(e);
                }
            });
        }

        for (Thread thread : threads) {
            thread.start();
        }

        for (Thread thread : threads) {
            thread.join();
        }

        Assert.assertEquals(2, testerValve.getMaximumConcurrency());
    }


    @Test
    public void testFilterNoMatchProcessesSession() throws Exception {
        PersistentValve pv = new PersistentValve();
        Request request = new TesterRequest();
        Response response = new TesterResponse();
        TesterValve testerValve = new TesterValve();

        // The filter defines which requests don't need sessions (e.g. static resources).
        pv.setFilter(".*\\css");
        request.setRequestedSessionId("1234");

        pv.setContainer(request.getContext());
        pv.setNext(testerValve);
        pv.init();

        Thread[] threads = new Thread[2];

        for (int i = 0; i < threads.length; i++) {
            threads[i] = new Thread(() -> {
                try {
                    pv.invoke(request, response);
                } catch (IOException | ServletException e) {
                    throw new RuntimeException(e);
                }
            });
        }

        for (Thread thread : threads) {
            thread.start();
        }

        for (Thread thread : threads) {
            thread.join();
        }

        Assert.assertEquals(1, testerValve.getMaximumConcurrency());
    }

    @Test
    public void testIsSessionStale() {
        PersistentValve pv = new PersistentValve();
        StandardSession session = new StandardSession(null);
        session.setId("test-stale", false);
        session.setValid(true);

        session.setMaxInactiveInterval(1);
        session.setCreationTime(System.currentTimeMillis() - 60 * 1000);
        Assert.assertTrue(pv.isSessionStale(session, System.currentTimeMillis()));

        session.setMaxInactiveInterval(3600);
        session.setCreationTime(System.currentTimeMillis());
        Assert.assertFalse(pv.isSessionStale(session, System.currentTimeMillis()));

        session.setMaxInactiveInterval(-1);
        Assert.assertFalse(pv.isSessionStale(session, System.currentTimeMillis()));

        Assert.assertFalse(pv.isSessionStale(null, System.currentTimeMillis()));
    }

    @Test
    public void testRequestWithoutSessionNoFilter() {
        PersistentValve pv = new PersistentValve();
        Assert.assertFalse(pv.isRequestWithoutSession("/index.html"));
    }


    @Test
    public void testRequestWithoutSessionWithFilter() {
        PersistentValve pv = new PersistentValve();
        pv.setContainer(new TesterRequest().getContext());

        pv.setFilter(".*\\.(css|js|png)");

        Assert.assertTrue(pv.isRequestWithoutSession("/style.css"));
        Assert.assertTrue(pv.isRequestWithoutSession("/app.js"));
        Assert.assertTrue(pv.isRequestWithoutSession("/logo.png"));
        Assert.assertFalse(pv.isRequestWithoutSession("/index.html"));
        Assert.assertFalse(pv.isRequestWithoutSession("/api/data"));
    }

    @Test
    public void testSemaphoreAcquireTimeDefault() {
        PersistentValve pv = new PersistentValve();
        Assert.assertEquals(0, pv.getSemaphoreAcquireTime());
    }


    @Test
    public void testSemaphoreAcquireTimeNegativeMeansNoLimit() {
        PersistentValve pv = new PersistentValve();
        pv.setSemaphoreAcquireTime(-5);
        Assert.assertEquals(-1, pv.getSemaphoreAcquireTime());
    }


    @SuppressWarnings("deprecation")
    @Test
    public void testBlockOnAcquireMapsToAcquireTime() {
        PersistentValve pv = new PersistentValve();
        pv.setSemaphoreBlockOnAcquire(true);
        Assert.assertEquals(-1, pv.getSemaphoreAcquireTime());
        Assert.assertTrue(pv.isSemaphoreBlockOnAcquire());

        pv = new PersistentValve();
        pv.setSemaphoreBlockOnAcquire(false);
        Assert.assertEquals(0, pv.getSemaphoreAcquireTime());
        Assert.assertFalse(pv.isSemaphoreBlockOnAcquire());
    }


    @SuppressWarnings("deprecation")
    @Test
    public void testAcquireTimeTakesPrecedenceOverBlockOnAcquire() {
        // The result must not depend on the order in which the attributes are set
        PersistentValve pv = new PersistentValve();
        pv.setSemaphoreBlockOnAcquire(true);
        pv.setSemaphoreAcquireTime(0);
        Assert.assertEquals(0, pv.getSemaphoreAcquireTime());

        pv = new PersistentValve();
        pv.setSemaphoreAcquireTime(500);
        pv.setSemaphoreBlockOnAcquire(true);
        Assert.assertEquals(500, pv.getSemaphoreAcquireTime());

        pv = new PersistentValve();
        pv.setSemaphoreAcquireTime(-1);
        pv.setSemaphoreBlockOnAcquire(false);
        Assert.assertEquals(-1, pv.getSemaphoreAcquireTime());
    }


    @Test
    public void testDefaultDoesNotWait() throws Exception {
        ConcurrentRequests result = doTestConcurrentRequests(null, 1000);
        Assert.assertEquals(1, result.processed);
        Assert.assertEquals(1, result.rejected);
        Assert.assertTrue("Waited " + result.rejectedAfterMillis + "ms", result.rejectedAfterMillis < 500);
    }


    @Test
    public void testAcquireTimeZeroDoesNotWait() throws Exception {
        ConcurrentRequests result = doTestConcurrentRequests(Long.valueOf(0), 1000);
        Assert.assertEquals(1, result.processed);
        Assert.assertEquals(1, result.rejected);
        Assert.assertTrue("Waited " + result.rejectedAfterMillis + "ms", result.rejectedAfterMillis < 500);
    }


    @Test
    public void testAcquireTimeMinusOneWaits() throws Exception {
        ConcurrentRequests result = doTestConcurrentRequests(Long.valueOf(-1), 500);
        Assert.assertEquals(2, result.processed);
        Assert.assertEquals(0, result.rejected);
    }


    @Test
    public void testAcquireTimeExpires() throws Exception {
        ConcurrentRequests result = doTestConcurrentRequests(Long.valueOf(250), 1500);
        Assert.assertEquals(1, result.processed);
        Assert.assertEquals(1, result.rejected);
        // Allow for timer granularity but the request must have waited and must not have waited for the holder
        Assert.assertTrue("Waited " + result.rejectedAfterMillis + "ms", result.rejectedAfterMillis >= 200);
        Assert.assertTrue("Waited " + result.rejectedAfterMillis + "ms", result.rejectedAfterMillis < 1200);
    }


    @Test
    public void testAcquireTimeLongEnough() throws Exception {
        ConcurrentRequests result = doTestConcurrentRequests(Long.valueOf(10000), 500);
        Assert.assertEquals(2, result.processed);
        Assert.assertEquals(0, result.rejected);
    }


    /*
     * Two requests for the same session. The first holds the semaphore for holdMillis. The second starts once the first
     * is holding the semaphore.
     */
    private ConcurrentRequests doTestConcurrentRequests(Long acquireTime, long holdMillis) throws Exception {
        CountingPersistentValve pv = new CountingPersistentValve();
        if (acquireTime != null) {
            pv.setSemaphoreAcquireTime(acquireTime.longValue());
        }
        Request request = new TesterRequest();
        Response response = new TesterResponse();
        HoldingValve holdingValve = new HoldingValve(holdMillis);

        request.setRequestedSessionId("1234");
        pv.setContainer(request.getContext());
        pv.setNext(holdingValve);
        pv.init();

        Thread first = new Thread(() -> invoke(pv, request, response));
        first.start();
        Assert.assertTrue(holdingValve.holding.await(5, TimeUnit.SECONDS));

        long start = System.nanoTime();
        Thread second = new Thread(() -> invoke(pv, request, response));
        second.start();
        second.join();
        long secondFinished = (System.nanoTime() - start) / 1_000_000;
        first.join();

        ConcurrentRequests result = new ConcurrentRequests();
        result.processed = holdingValve.processed.get();
        result.rejected = pv.rejected.get();
        result.rejectedAfterMillis = secondFinished;
        return result;
    }


    private static void invoke(PersistentValve pv, Request request, Response response) {
        try {
            pv.invoke(request, response);
        } catch (IOException | ServletException e) {
            throw new RuntimeException(e);
        }
    }


    private static class ConcurrentRequests {
        int processed;
        int rejected;
        long rejectedAfterMillis;
    }


    private static class CountingPersistentValve extends PersistentValve {

        private final AtomicInteger rejected = new AtomicInteger();

        @Override
        protected void onSemaphoreNotAcquired(Request request, Response response) {
            rejected.incrementAndGet();
        }
    }


    private static class HoldingValve extends ValveBase {

        private final long holdMillis;
        private final CountDownLatch holding = new CountDownLatch(1);
        private final AtomicInteger processed = new AtomicInteger();

        HoldingValve(long holdMillis) {
            this.holdMillis = holdMillis;
        }

        @Override
        public void invoke(Request request, Response response) {
            processed.incrementAndGet();
            holding.countDown();
            try {
                Thread.sleep(holdMillis);
            } catch (InterruptedException e) {
                // Ignore
            }
        }
    }


    private static class TesterValve extends ValveBase {

        private static final AtomicInteger maximumConcurrency = new AtomicInteger();
        private static final AtomicInteger concurrency = new AtomicInteger();

        @Override
        public void invoke(Request request, Response response) {
            int c = concurrency.incrementAndGet();
            maximumConcurrency.getAndUpdate(v -> Math.max(c, v));
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                // Ignore
            }
            concurrency.decrementAndGet();
        }

        public int getMaximumConcurrency() {
            return maximumConcurrency.get();
        }
    }
}
