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
package org.apache.catalina.session;

import java.io.IOException;
import java.io.ObjectOutputStream;
import java.io.OutputStream;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.LogManager;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.servlet.http.HttpSessionBindingEvent;
import jakarta.servlet.http.HttpSessionBindingListener;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.Session;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.catalina.valves.PersistentValve;
import org.apache.tomcat.unittest.TesterLogValidationFilter;

public class TestPersistentManagerFileStore extends TomcatBaseTest {

    /**
     * Wait enough for the system clock to update its value. On some systems
     * (e.g. old Windows) the clock granularity is tens of milliseconds.
     */
    private void waitForClockUpdate() throws InterruptedException {
        long startTime = System.currentTimeMillis();
        int waitTime = 1;
        do {
            Thread.sleep(waitTime);
            waitTime *= 10;
        } while (System.currentTimeMillis() == startTime);
    }

    /**
     * Wait while session access counter has a positive value.
     */
    private void waitWhileSessionIsActive(StandardSession session)
            throws InterruptedException {
        long maxWaitTime = System.currentTimeMillis() + 60000;
        AtomicInteger accessCount = session.accessCount;
        while (accessCount.get() > 0) {
            // Wait until o.a.c.connector.Request.recycle() completes,
            // as it updates lastAccessedTime.
            Assert.assertTrue(System.currentTimeMillis() < maxWaitTime);
            Thread.sleep(200);
        }
    }

    @Test
    public void testFileStore() throws Exception {
        // Setup Tomcat instance
        Tomcat tomcat = getTomcatInstance();

        // No file system docBase required
        Context ctx = getProgrammaticRootContext();
        ctx.setDistributable(true);

        Tomcat.addServlet(ctx, "DummyServlet", new DummyServlet());
        ctx.addServletMapping("/dummy", "DummyServlet");

        PersistentManager manager = new PersistentManager();
        FileStore store = new FileStore();
        store.setDirectory(getTemporaryDirectory().getAbsolutePath() + "/storedirectory");

        manager.setStore(store);
        manager.setMaxIdleBackup(0);
        manager.setSessionActivityCheck(true);
        ctx.setManager(manager);
        tomcat.start();
        String sessionId = getUrl("http://localhost:" + getPort() + "/dummy")
                .toString();

        // Note: PersistenceManager.findSession() silently updates
        // session.lastAccessedTime, so call it only once before other work.
        Session session = manager.findSession(sessionId);

        // Wait until request processing ends, as Request.recycle() updates
        // session.lastAccessedTime via session.endAccess().
        waitWhileSessionIsActive((StandardSession) session);

        long lastAccessedTime = session.getLastAccessedTimeInternal();

        // Session should be idle at least for 0 second (maxIdleBackup)
        // to be eligible for persistence, thus no need to wait.

        // Waiting a bit, to catch changes in last accessed time of a session
        waitForClockUpdate();

        manager.processPersistenceChecks();
        Assert.assertTrue(store.getSize() == 1);
        Assert.assertEquals(sessionId, store.keys()[0]);
        Assert.assertEquals(lastAccessedTime, session.getLastAccessedTimeInternal());

        // session was not accessed, so no save will be performed
        waitForClockUpdate();
        manager.processPersistenceChecks();
        Assert.assertEquals(sessionId, store.keys()[0]);
        Assert.assertEquals(lastAccessedTime, session.getLastAccessedTimeInternal());

        // access session
        session.access();
        session.endAccess();

        // session was accessed, so it will be saved once again
        manager.processPersistenceChecks();
        Assert.assertEquals(sessionId, store.keys()[0]);

        Session session2 = store.load(sessionId);
        Assert.assertEquals(sessionId, session2.getId());

        session.expire();
        Assert.assertTrue(store.getSize() == 0);
        store.clear();
    }

    @Test
    public void testBackupKeepsAttributesNotSerialized() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        // Not distributable so attributes do not have to be Serializable
        Context ctx = getProgrammaticRootContext();

        PersistentManager manager = new PersistentManager();
        FileStore store = new FileStore();
        store.setDirectory(getTemporaryDirectory().getAbsolutePath() + "/storedirectory-backup");
        manager.setStore(store);
        manager.setMaxIdleBackup(0);
        ctx.setManager(manager);
        tomcat.start();

        StandardSession session = (StandardSession) manager.createSession(null);
        UnboundCounter notSerializable = new UnboundCounter();
        session.setAttribute("notSerializable", notSerializable);
        session.setAttribute("serializable", "value");
        waitForClockUpdate();

        // Backup only: the session stays in memory, unchanged
        manager.processPersistenceChecks();
        Assert.assertEquals(1, store.getSize());
        Assert.assertSame(notSerializable, session.getAttribute("notSerializable"));
        Assert.assertEquals(0, notSerializable.unbound.get());

        // Swap out: the copy in memory is discarded and the attribute is unbound
        String id = session.getIdInternal();
        manager.swapOut(session);
        Assert.assertEquals(1, notSerializable.unbound.get());
        Session loaded = store.load(id);
        Assert.assertEquals("value", ((StandardSession) loaded).getAttribute("serializable"));
        Assert.assertNull(((StandardSession) loaded).getAttribute("notSerializable"));
        store.clear();
    }


    @Test
    public void testBackupKeepsExcludedAttributes() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Context ctx = getProgrammaticRootContext();

        PersistentManager manager = new PersistentManager();
        FileStore store = new FileStore();
        store.setDirectory(getTemporaryDirectory().getAbsolutePath() + "/storedirectory-excluded");
        manager.setStore(store);
        manager.setMaxIdleBackup(0);
        manager.setSessionAttributeNameFilter("included");
        ctx.setManager(manager);
        tomcat.start();

        StandardSession session = (StandardSession) manager.createSession(null);
        session.setAttribute("included", "a");
        session.setAttribute("excluded", "b");
        waitForClockUpdate();

        manager.processPersistenceChecks();
        Assert.assertEquals("b", session.getAttribute("excluded"));
        StandardSession loaded = (StandardSession) store.load(session.getIdInternal());
        Assert.assertEquals("a", loaded.getAttribute("included"));
        Assert.assertNull(loaded.getAttribute("excluded"));
        store.clear();
    }


    @Test
    public void testSwapOutWarnsOncePerExcludedAttribute() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Context ctx = getProgrammaticRootContext();

        PersistentManager manager = new PersistentManager();
        FileStore store = new FileStore();
        store.setDirectory(getTemporaryDirectory().getAbsolutePath() + "/storedirectory-warn");
        manager.setStore(store);
        manager.setSessionAttributeNameFilter("included");
        manager.setWarnOnSessionAttributeFilterFailure(true);
        ctx.setManager(manager);
        tomcat.start();

        StandardSession session = (StandardSession) manager.createSession(null);
        session.setAttribute("included", "a");
        session.setAttribute("excluded", "b");

        String loggerName = ManagerBase.class.getName();
        TesterLogValidationFilter f = TesterLogValidationFilter.add(Level.WARNING, "[excluded]", null, loggerName);
        try {
            manager.swapOut(session);
        } finally {
            LogManager.getLogManager().getLogger(loggerName).setFilter(null);
        }
        Assert.assertEquals(1, f.getMessageCount());
        store.clear();
    }


    @Test
    public void testSwapOutFailureKeepsAttributes() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Context ctx = getProgrammaticRootContext();

        PersistentManager manager = new PersistentManager();
        manager.setStore(new FailingStore());
        ctx.setManager(manager);
        tomcat.start();

        StandardSession session = (StandardSession) manager.createSession(null);
        UnboundCounter notSerializable = new UnboundCounter();
        session.setAttribute("notSerializable", notSerializable);
        try {
            manager.swapOut(session);
            Assert.fail();
        } catch (IOException expected) {
            // The session stays in memory
        }
        Assert.assertSame(notSerializable, session.getAttribute("notSerializable"));
        Assert.assertEquals(0, notSerializable.unbound.get());
    }


    @Test
    public void testPersistentValveUnbindsAttributesNotSerialized() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Context ctx = getProgrammaticRootContext();

        UnboundCounter notSerializable = new UnboundCounter();
        Tomcat.addServlet(ctx, "set", new HttpServlet() {
            private static final long serialVersionUID = 1L;

            @Override
            protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
                req.getSession().setAttribute("notSerializable", notSerializable);
                resp.getWriter().print("OK");
            }
        });
        ctx.addServletMapping("/set", "set");

        PersistentManager manager = new PersistentManager();
        FileStore store = new FileStore();
        store.setDirectory(getTemporaryDirectory().getAbsolutePath() + "/storedirectory-valve");
        manager.setStore(store);
        ctx.setManager(manager);
        ctx.getPipeline().addValve(new PersistentValve());
        tomcat.start();

        Assert.assertEquals("OK", getUrl("http://localhost:" + getPort() + "/set").toString());

        // The valve stores the session once the request has been processed
        long timeout = System.currentTimeMillis() + 10000;
        while (store.getSize() == 0 && System.currentTimeMillis() < timeout) {
            Thread.sleep(100);
        }
        Assert.assertEquals(1, store.getSize());
        Assert.assertEquals(1, notSerializable.unbound.get());
        store.clear();
    }


    private static class FailingStore extends StoreBase {

        @Override
        public int getSize() {
            return 0;
        }

        @Override
        public String[] keys() {
            return new String[0];
        }

        @Override
        public Session load(String id) {
            return null;
        }

        @Override
        public void remove(String id) {
            // NO-OP
        }

        @Override
        public void clear() {
            // NO-OP
        }

        @Override
        public void save(Session session) throws IOException {
            // Fail after serializing, as a full disk would
            try (ObjectOutputStream oos = new ObjectOutputStream(OutputStream.nullOutputStream())) {
                ((StandardSession) session).writeObjectData(oos);
            }
            throw new IOException("Test");
        }
    }


    private static class UnboundCounter implements HttpSessionBindingListener {

        private final AtomicInteger unbound = new AtomicInteger();

        @Override
        public void valueUnbound(HttpSessionBindingEvent event) {
            unbound.incrementAndGet();
        }
    }


    private static class DummyServlet extends HttpServlet {

        private static final long serialVersionUID = -3696433049266123995L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp)
                throws ServletException, IOException {
            boolean createSession = !Boolean.parseBoolean(req
                            .getParameter("no_create_session"));
            HttpSession session = req.getSession(createSession);
            if (session == null) {
                resp.getWriter().print("NO_SESSION");
            } else {
                String id = session.getId();
                resp.getWriter().print(id);
            }
        }

    }

}
