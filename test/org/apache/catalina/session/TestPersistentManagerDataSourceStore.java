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
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.LifecycleException;
import org.apache.catalina.Session;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.tomcat.unittest.TesterContext;
import org.apache.tomcat.unittest.TesterServletContext;
import org.apache.tomcat.util.compat.JreCompat;
import org.easymock.EasyMock;

public class TestPersistentManagerDataSourceStore extends TomcatBaseTest {

    public static final String SIMPLE_SCHEMA =
            "create table tomcatsessions (\n"
            + "  id                varchar(32) not null primary key,\n"
            + "  app               varchar(32) not null,\n"
            + "  data              blob(2048) not null,\n"
            + "  valid             varchar(1) not null,\n"
            + "  maxinactive       int not null,\n"
            + "  lastaccess        bigint not null\n"
            + ")";

    // In seconds
    private static final int THIRTY_DAYS = 30 * 24 * 60 * 60;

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
    public void testDSStore() throws Exception {
        Assume.assumeTrue(JreCompat.isJre16Available());

        // Setup Tomcat instance
        Tomcat tomcat = getTomcatInstance();

        // No file system docBase required
        Context ctx = getProgrammaticRootContext();
        ctx.setDistributable(true);

        Tomcat.addServlet(ctx, "DummyServlet", new DummyServlet());
        ctx.addServletMapping("/dummy", "DummyServlet");

        PersistentManager manager = new PersistentManager();
        DerbyDataSourceStore store = new DerbyDataSourceStore("basictest");
        store.setSessionTable("tomcatsessions");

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
    public void testExpiredKeysNeverExpiringSessions() throws Exception {
        // A session that must never expire and one with a 1 second max inactive interval, both idle for 60 seconds
        doTestExpiredKeys("expiredkeys", new String[] { "expiring" }, new StoredSession("never-expiring", -1, 60000),
                new StoredSession("expiring", 1, 60000));
    }

    @Test
    public void testExpiredKeysLongMaxInactiveInterval() throws Exception {
        // 30 days is more than Integer.MAX_VALUE milliseconds
        doTestExpiredKeys("expiredkeyslong", new String[] { "expiring" },
                new StoredSession("long-lived", THIRTY_DAYS, 60000), new StoredSession("expiring", 1, 60000));
    }

    /*
     * The max inactive interval is in seconds and the last accessed time is in milliseconds. Sessions either side of
     * the time they have been idle for, and a session with a long max inactive interval that has been idle for longer
     * than that, check that the two are compared correctly.
     */
    @Test
    public void testExpiredKeysIdleTimeComparedToInterval() throws Exception {
        doTestExpiredKeys("expiredkeysidle", new String[] { "expired", "long-expired" },
                new StoredSession("expired", 30, 60000), new StoredSession("not-expired", 120, 60000),
                new StoredSession("long-expired", THIRTY_DAYS, THIRTY_DAYS * 1000L + 60000));
    }

    /*
     * Saves the sessions, makes each one idle for the given time and checks which sessions the store reports as
     * expired.
     */
    private void doTestExpiredKeys(String storeName, String[] expectedExpiredKeys, StoredSession... storedSessions)
            throws Exception {
        Assume.assumeTrue(JreCompat.isJre16Available());

        StandardManager manager = new StandardManager();
        TesterContext testerContext = new TesterContext();
        testerContext.setServletContext(new TesterServletContext());
        manager.setContext(testerContext);

        DerbyDataSourceStore store = new DerbyDataSourceStore(storeName);
        store.setSessionTable("tomcatsessions");
        store.setManager(manager);
        store.start();
        try {
            for (StoredSession storedSession : storedSessions) {
                StandardSession session = (StandardSession) manager.createSession(storedSession.id);
                session.setManager(manager);
                session.setMaxInactiveInterval(storedSession.maxInactiveInterval);
                store.save(session);
            }

            String dbUrl = "jdbc:derby:" + getTemporaryDirectory().getAbsolutePath() + "/store-" + storeName;
            try (Connection conn = DriverManager.getConnection(dbUrl);
                    PreparedStatement statement = conn.prepareStatement(
                            "update tomcatsessions set lastaccess = lastaccess - ? where id = ?")) {
                for (StoredSession storedSession : storedSessions) {
                    statement.setLong(1, storedSession.idleMillis);
                    statement.setString(2, storedSession.id);
                    Assert.assertEquals(1, statement.executeUpdate());
                }
            }

            String[] expiredKeys = store.expiredKeys();
            Arrays.sort(expiredKeys);
            Assert.assertArrayEquals(expectedExpiredKeys, expiredKeys);
        } finally {
            store.clear();
            store.stop();
        }
    }

    private static class StoredSession {
        private final String id;
        private final int maxInactiveInterval;
        private final long idleMillis;

        StoredSession(String id, int maxInactiveInterval, long idleMillis) {
            this.id = id;
            this.maxInactiveInterval = maxInactiveInterval;
            this.idleMillis = idleMillis;
        }
    }

    @Test
    public void testUnavailableDatabase() throws Exception {
        StandardManager manager = new StandardManager();
        TesterContext testerContext = new TesterContext();
        testerContext.setServletContext(new TesterServletContext());
        manager.setContext(testerContext);

        UnavailableDataSourceStore store = new UnavailableDataSourceStore();
        store.setManager(manager);
        store.start();
        try {
            StandardSession session = (StandardSession) manager.createSession("unavailable-db");
            session.setManager(manager);

            // All operations must fail with an IOException rather than
            // silently reporting success or an empty store
            Assert.assertThrows(IOException.class, () -> store.save(session));
            Assert.assertThrows(IOException.class, () -> store.load(session.getId()));
            Assert.assertThrows(IOException.class, () -> store.keys());
            Assert.assertThrows(IOException.class, () -> store.expiredKeys());
            Assert.assertThrows(IOException.class, () -> store.getSize());
            Assert.assertThrows(IOException.class, () -> store.remove(session.getId()));
            Assert.assertThrows(IOException.class, () -> store.clear());
        } finally {
            store.stop();
        }
    }

    @Test
    public void testConnectionReleasedWhenValidationFails() throws Exception {
        doTestConnectionReleasedWhenValidationFails(false);
    }

    @Test
    public void testReopenedConnectionReleasedWhenValidationFails() throws Exception {
        doTestConnectionReleasedWhenValidationFails(true);
    }

    private void doTestConnectionReleasedWhenValidationFails(boolean reopen) throws Exception {
        StandardManager manager = new StandardManager();
        TesterContext testerContext = new TesterContext();
        testerContext.setServletContext(new TesterServletContext());
        manager.setContext(testerContext);

        SQLException failure = new SQLException("Test connection validation failure");
        Connection connection = EasyMock.createMock(Connection.class);
        EasyMock.expect(Boolean.valueOf(connection.isClosed())).andThrow(failure);
        EasyMock.expect(Boolean.valueOf(connection.getAutoCommit())).andReturn(Boolean.TRUE);
        connection.close();
        EasyMock.replay(connection);

        DataSource dataSource = EasyMock.createMock(DataSource.class);
        Connection closedConnection = null;
        if (reopen) {
            closedConnection = EasyMock.createMock(Connection.class);
            EasyMock.expect(Boolean.valueOf(closedConnection.isClosed())).andReturn(Boolean.TRUE);
            EasyMock.replay(closedConnection);
            EasyMock.expect(dataSource.getConnection()).andReturn(closedConnection);
        }
        EasyMock.expect(dataSource.getConnection()).andReturn(connection);
        EasyMock.replay(dataSource);

        DataSourceStore store = new DataSourceStore();
        store.dataSource = dataSource;
        store.setManager(manager);
        store.start();
        try {
            IOException ioe = Assert.assertThrows(IOException.class, store::clear);
            Assert.assertSame(failure, ioe.getCause());
            EasyMock.verify(dataSource, connection);
            if (closedConnection != null) {
                EasyMock.verify(closedConnection);
            }
        } finally {
            store.stop();
        }
    }

    private static class UnavailableDataSourceStore extends DataSourceStore {
        @Override
        protected Connection open() throws SQLException {
            throw new SQLException("Test database unavailable");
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

    protected class DerbyDataSourceStore extends DataSourceStore {
        protected final String name;
        protected Connection connection = null;
        public DerbyDataSourceStore(String name) {
            this.name = "/store-" + name;
        }
        @Override
        protected Connection open() {
            // Replace DataSource use and JNDI access with direct Derby
            // connection
            if (connection == null) {
                try {
                    Class.forName("org.apache.derby.jdbc.EmbeddedDriver");
                    connection = DriverManager.getConnection("jdbc:derby:" + getTemporaryDirectory().getAbsolutePath()
                            + name + ";create=true");
                    try (Statement statement = connection.createStatement()) {
                        statement.execute(SIMPLE_SCHEMA);
                    }
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
            return connection;
        }
        @Override
        protected void close(Connection dbConnection) {
            // Only one connection so don't close it here
        }
        @Override
        public void stopInternal() throws LifecycleException {
            super.stopInternal();
            if (connection != null) {
                super.close(connection);
            }
        }
    }
}
