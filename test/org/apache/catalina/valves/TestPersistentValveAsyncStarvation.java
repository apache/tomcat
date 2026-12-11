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

import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReference;

import javax.servlet.AsyncContext;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Wrapper;
import org.apache.catalina.core.StandardContext;
import org.apache.catalina.session.FileStore;
import org.apache.catalina.session.PersistentManager;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.tomcat.util.buf.ByteChunk;

/*
 * The per session permit is held for the duration of an async request and is released by a container thread when the
 * request completes. Requests for the same session must therefore not be able to consume all of the container threads
 * while waiting for that permit.
 */
public class TestPersistentValveAsyncStarvation extends TomcatBaseTest {

    private static final int MAX_THREADS = 4;
    private static final long ASYNC_DELAY = 3000;

    @Test
    public void testDefaultDoesNotExhaustThreads() throws Exception {
        doTest(null);
    }


    @Test
    public void testBoundedWaitDoesNotExhaustThreads() throws Exception {
        doTest(Long.valueOf(500));
    }


    /*
     * A request that is rejected because another request is using the session must not store or recycle the session
     * that the other request is still using.
     */
    @Test
    public void testRejectedRequestDoesNotRecycleActiveSession() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        StandardContext context = (StandardContext) getProgrammaticRootContext();
        context.setDistributable(true);

        CountDownLatch asyncStarted = new CountDownLatch(1);
        CountDownLatch rejectedDone = new CountDownLatch(1);
        AtomicReference<String> asyncOutcome = new AtomicReference<>();

        Tomcat.addServlet(context, "create", new HttpServlet() {
            private static final long serialVersionUID = 1L;

            @Override
            protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
                req.getSession().setAttribute("key", "value");
                resp.getWriter().print(req.getSession().getId());
            }
        });
        context.addServletMapping("/create", "create");
        Wrapper w = Tomcat.addServlet(context, "async", new HttpServlet() {
            private static final long serialVersionUID = 1L;

            @Override
            protected void doGet(HttpServletRequest req, HttpServletResponse resp) {
                HttpSession session = req.getSession(false);
                AsyncContext ac = req.startAsync();
                asyncStarted.countDown();
                Thread t = new Thread(() -> {
                    try {
                        Assert.assertTrue(rejectedDone.await(10, TimeUnit.SECONDS));
                        asyncOutcome.set(String.valueOf(session.getAttribute("key")));
                    } catch (Exception e) {
                        asyncOutcome.set(e.toString());
                    }
                    ac.complete();
                });
                t.setDaemon(true);
                t.start();
            }
        });
        w.setAsyncSupported(true);
        context.addServletMapping("/async", "async");

        File dir = new File(getTemporaryDirectory(), "pvstore2");
        Assert.assertTrue(dir.isDirectory() || dir.mkdirs());
        FileStore store = new FileStore();
        store.setDirectory(dir.getAbsolutePath());
        PersistentManager manager = new PersistentManager();
        manager.setStore(store);
        manager.setMaxIdleBackup(0);
        context.setManager(manager);
        context.addValve(new PersistentValve());
        tomcat.start();

        String base = "http://localhost:" + getPort();

        ByteChunk bc = new ByteChunk();
        Assert.assertEquals(200, getUrl(base + "/create", bc, null));
        Map<String,List<String>> cookie = Collections.singletonMap("Cookie",
                Collections.singletonList("JSESSIONID=" + bc.toString()));

        Thread holder = new Thread(() -> {
            try {
                getUrl(base + "/async", new ByteChunk(), 30000, cookie, null);
            } catch (IOException e) {
                // Ignore. The test will fail.
            }
        });
        holder.setDaemon(true);
        holder.start();
        Assert.assertTrue(asyncStarted.await(5, TimeUnit.SECONDS));

        Assert.assertEquals(429, getUrl(base + "/create", new ByteChunk(), 10000, cookie, null));
        rejectedDone.countDown();

        holder.join(15000);
        Assert.assertEquals("value", asyncOutcome.get());
    }


    private void doTest(Long acquireTime) throws Exception {
        Tomcat tomcat = getTomcatInstance();
        tomcat.getConnector().setProperty("maxThreads", Integer.toString(MAX_THREADS));
        StandardContext context = (StandardContext) getProgrammaticRootContext();
        context.setDistributable(true);

        CountDownLatch asyncStarted = new CountDownLatch(1);

        Wrapper w = Tomcat.addServlet(context, "async", new HttpServlet() {
            private static final long serialVersionUID = 1L;

            @Override
            protected void doGet(HttpServletRequest req, HttpServletResponse resp) {
                AsyncContext ac = req.startAsync();
                asyncStarted.countDown();
                Thread t = new Thread(() -> {
                    try {
                        Thread.sleep(ASYNC_DELAY);
                        resp.getWriter().print("ASYNC-DONE");
                    } catch (IOException | InterruptedException e) {
                        // Ignore. The test will fail.
                    }
                    ac.complete();
                });
                t.setDaemon(true);
                t.start();
            }
        });
        w.setAsyncSupported(true);
        context.addServletMapping("/async", "async");
        Tomcat.addServlet(context, "plain", new HttpServlet() {
            private static final long serialVersionUID = 1L;

            @Override
            protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
                resp.getWriter().print("PLAIN");
            }
        });
        context.addServletMapping("/plain", "plain");

        File dir = new File(getTemporaryDirectory(), "pvstore");
        Assert.assertTrue(dir.isDirectory() || dir.mkdirs());
        FileStore store = new FileStore();
        store.setDirectory(dir.getAbsolutePath());
        PersistentManager manager = new PersistentManager();
        manager.setStore(store);
        manager.setMaxIdleBackup(0);
        context.setManager(manager);
        PersistentValve valve = new PersistentValve();
        if (acquireTime != null) {
            valve.setSemaphoreAcquireTime(acquireTime.longValue());
        }
        context.addValve(valve);
        tomcat.start();

        String base = "http://localhost:" + getPort();
        Map<String,List<String>> cookie =
                Collections.singletonMap("Cookie", Collections.singletonList("JSESSIONID=INVENTED-ID"));

        // Hold the permit for the session via an async request
        ByteChunk asyncResult = new ByteChunk();
        int[] asyncStatus = new int[1];
        Thread holder = new Thread(() -> {
            try {
                asyncStatus[0] = getUrl(base + "/async", asyncResult, 30000, cookie, null);
            } catch (IOException e) {
                asyncStatus[0] = -1;
            }
        });
        holder.setDaemon(true);
        holder.start();
        Assert.assertTrue(asyncStarted.await(5, TimeUnit.SECONDS));

        // Send as many same session requests as there are container threads
        AtomicIntegerArray statuses = new AtomicIntegerArray(MAX_THREADS);
        Thread[] threads = new Thread[MAX_THREADS];
        for (int i = 0; i < MAX_THREADS; i++) {
            int n = i;
            threads[i] = new Thread(() -> {
                try {
                    statuses.set(n, getUrl(base + "/plain", new ByteChunk(), 30000, cookie, null));
                } catch (IOException e) {
                    statuses.set(n, -1);
                }
            });
            threads[i].setDaemon(true);
            threads[i].start();
        }

        // A request for a different session must still be processed while the async request is in progress
        int rc = getUrl(base + "/plain", new ByteChunk(), 2000, null, null);
        Assert.assertEquals(200, rc);

        for (Thread t : threads) {
            t.join(10000);
        }
        for (int i = 0; i < MAX_THREADS; i++) {
            Assert.assertEquals(429, statuses.get(i));
        }

        // The async request must complete and release the permit
        holder.join(15000);
        Assert.assertEquals(200, asyncStatus[0]);
        Assert.assertEquals("ASYNC-DONE", asyncResult.toString());
        rc = getUrl(base + "/plain", new ByteChunk(), 5000, cookie, null);
        Assert.assertEquals(200, rc);
    }
}
