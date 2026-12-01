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
package org.apache.tomcat.jdbc.pool;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import org.apache.tomcat.jdbc.JdbcPoolBaseTest;

/**
 * Bugzilla 60522: an abandoned connection is closed without terminating its
 * transaction. Drivers such as Oracle commit on close, so work the application
 * did not commit can become durable. The pool must be able to roll back the
 * session before it closes it, independently of rollbackOnReturn (which only
 * covers a connection returned to the pool).
 *
 * <p>The tests use a driver wrapper that counts rollback() and close() calls
 * on the physical connections, so the assertion is about what the pool asked
 * the driver to do, not about H2's own close behaviour.
 */
abstract class RollbackOnAbandonBase extends JdbcPoolBaseTest {

    /**
     * H2 driver whose physical connections count rollback() and close()
     * calls. The pool obtains connections through it, so the counters prove
     * whether the abandonment path terminated the transaction before closing
     * the session.
     */
    public static class RollbackRecordingDriver extends org.h2.Driver {

        static final AtomicInteger ROLLBACKS = new AtomicInteger();
        static final AtomicInteger CLOSES = new AtomicInteger();
        static final AtomicBoolean FAIL_ROLLBACK = new AtomicBoolean();

        static void reset() {
            ROLLBACKS.set(0);
            CLOSES.set(0);
            FAIL_ROLLBACK.set(false);
        }

        @Override
        public Connection connect(String url, Properties info) throws SQLException {
            Connection delegate = super.connect(url, info);
            if (delegate == null) {
                return null;
            }
            InvocationHandler handler = new InvocationHandler() {
                @Override
                public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                    if ("rollback".equals(method.getName())) {
                        if (FAIL_ROLLBACK.get()) {
                            throw new SQLException("rollback refused by test driver");
                        }
                        ROLLBACKS.incrementAndGet();
                    } else if ("close".equals(method.getName())) {
                        CLOSES.incrementAndGet();
                    }
                    try {
                        return method.invoke(delegate, args);
                    } catch (InvocationTargetException x) {
                        throw x.getCause();
                    }
                }
            };
            return (Connection) Proxy.newProxyInstance(RollbackRecordingDriver.class.getClassLoader(),
                    new Class<?>[] { Connection.class }, handler);
        }
    }

    private String createTable() throws SQLException {
        String table = uniqueTable();
        try (Connection admin = adminConnection(); Statement st = admin.createStatement()) {
            st.execute("CREATE TABLE " + table + " (v INT)");
        }
        return table;
    }

    private DataSource poolForAbandonment(boolean rollbackOnAbandon) {
        DataSource ds = newDataSource();
        ds.setDriverClassName(RollbackRecordingDriver.class.getName());
        ds.getPoolProperties().setInitialSize(1);
        ds.getPoolProperties().setMinIdle(0);
        ds.getPoolProperties().setMaxActive(1);
        ds.getPoolProperties().setMaxIdle(1);
        ds.getPoolProperties().setRemoveAbandoned(true);
        ds.getPoolProperties().setRemoveAbandonedTimeout(1); // seconds
        ds.getPoolProperties().setAbandonWhenPercentageFull(0);
        ds.getPoolProperties().setTimeBetweenEvictionRunsMillis(200);
        if (rollbackOnAbandon) {
            ds.getPoolProperties().setRollbackOnAbandon(true);
        }
        return ds;
    }

    private Connection borrowAndOpenTransaction(DataSource ds, String table) throws SQLException {
        Connection connection = ds.getConnection();
        connection.setAutoCommit(false);
        try (Statement st = connection.createStatement()) {
            st.executeUpdate("INSERT INTO " + table + " VALUES (1)");
        }
        return connection;
    }

    private void awaitAbandoned(DataSource ds) {
        ConnectionPool pool = ds.getPool();
        awaitUntil(() -> pool.getRemoveAbandonedCount() >= 1);
        awaitUntil(() -> RollbackRecordingDriver.CLOSES.get() >= 1);
    }

    @Test
    void rollbackOnAbandonIsPartOfTheConfigurationSurface() throws Exception {
        Assertions.assertFalse(new PoolProperties().getRollbackOnAbandon(),
                "rollbackOnAbandon must default to false");

        Properties attributes = new Properties();
        attributes.setProperty("rollbackOnAbandon", "true");
        PoolConfiguration configured = DataSourceFactory.parsePoolProperties(attributes);
        Assertions.assertTrue(configured.getRollbackOnAbandon(),
                "the factory must parse rollbackOnAbandon");

        DataSource ds = new DataSource();
        try {
            ds.setRollbackOnAbandon(true);
            Assertions.assertTrue(ds.getRollbackOnAbandon(),
                    "the data source must delegate rollbackOnAbandon to its configuration");
        } finally {
            ds.close();
        }
    }

    @Test
    void rollbackOnAbandonCanBeChangedOnALivePool() throws Exception {
        DataSource ds = newDataSource();
        ds.createPool();
        try {
            ds.setRollbackOnAbandon(true);
            Assertions.assertTrue(ds.getPoolProperties().getRollbackOnAbandon(),
                    "the live configuration must accept rollbackOnAbandon");
            ds.setRollbackOnAbandon(false);
            Assertions.assertFalse(ds.getPoolProperties().getRollbackOnAbandon(),
                    "the live configuration must accept disabling rollbackOnAbandon");
        } finally {
            ds.close();
        }
    }

    @Test
    void rollbackOnAbandonRollsBackBeforeClosingTheAbandonedSession() throws Exception {
        RollbackRecordingDriver.reset();
        String table = createTable();
        DataSource ds = poolForAbandonment(true);
        ds.createPool();
        try {
            Connection held = borrowAndOpenTransaction(ds, table);
            try {
                awaitAbandoned(ds);
                Assertions.assertEquals(1, RollbackRecordingDriver.ROLLBACKS.get(),
                        "the abandoned connection's transaction must be rolled back");
                Assertions.assertEquals(1, RollbackRecordingDriver.CLOSES.get(),
                        "the abandoned connection must still be closed");
                Assertions.assertEquals(0, adminRowCount(table),
                        "the aborted insert must not survive the abandonment");
                awaitUntil(() -> ds.getPool().getSize() == 0);
                Assertions.assertEquals(0, ds.getPool().getSize(),
                        "the abandoned session must be taken out of the pool");
            } finally {
                held.close();
            }
        } finally {
            ds.close();
        }
    }

    @Test
    void rollbackOnAbandonIsOptIn() throws Exception {
        RollbackRecordingDriver.reset();
        String table = createTable();
        DataSource ds = poolForAbandonment(false);
        ds.createPool();
        try {
            Assertions.assertFalse(ds.getPoolProperties().getRollbackOnAbandon(),
                    "rollbackOnAbandon must default to false");
            Connection held = borrowAndOpenTransaction(ds, table);
            try {
                awaitAbandoned(ds);
                Assertions.assertEquals(0, RollbackRecordingDriver.ROLLBACKS.get(),
                        "without the option the pool must not call rollback()");
                Assertions.assertEquals(1, RollbackRecordingDriver.CLOSES.get(),
                        "the abandoned connection must still be closed");
            } finally {
                held.close();
            }
        } finally {
            ds.close();
        }
    }

    @Test
    void aFailedAbandonRollbackStillRetiresTheConnection() throws Exception {
        RollbackRecordingDriver.reset();
        RollbackRecordingDriver.FAIL_ROLLBACK.set(true);
        String table = createTable();
        DataSource ds = poolForAbandonment(true);
        ds.createPool();
        try {
            Connection held = borrowAndOpenTransaction(ds, table);
            try {
                awaitAbandoned(ds);
                Assertions.assertEquals(0, RollbackRecordingDriver.ROLLBACKS.get(),
                        "the driver refused the rollback, so no successful call is counted");
                Assertions.assertEquals(1, RollbackRecordingDriver.CLOSES.get(),
                        "a failed rollback must not keep the connection from being closed");
                Assertions.assertEquals(0, adminRowCount(table),
                        "the refused insert must not survive the abandonment");
                awaitUntil(() -> ds.getPool().getSize() == 0);
                // The pool must remain usable after the failed rollback.
                try (Connection replacement = ds.getConnection();
                        Statement st = replacement.createStatement();
                        ResultSet rs = st.executeQuery("SELECT 1")) {
                    Assertions.assertTrue(rs.next(),
                            "the replacement connection must serve a query");
                }
            } finally {
                held.close();
            }
        } finally {
            RollbackRecordingDriver.FAIL_ROLLBACK.set(false);
            ds.close();
        }
    }

    @Test
    void rollbackOnAbandonDoesNotTouchAnAutoCommitSession() throws Exception {
        RollbackRecordingDriver.reset();
        String table = createTable();
        DataSource ds = poolForAbandonment(true);
        ds.createPool();
        try {
            Connection held = ds.getConnection();
            try (Statement st = held.createStatement()) {
                st.executeUpdate("INSERT INTO " + table + " VALUES (2)");
            }
            try {
                awaitAbandoned(ds);
                Assertions.assertEquals(0, RollbackRecordingDriver.ROLLBACKS.get(),
                        "an auto-commit session has no transaction to roll back");
                Assertions.assertEquals(1, RollbackRecordingDriver.CLOSES.get(),
                        "the abandoned connection must still be closed");
                Assertions.assertEquals(1, adminRowCount(table),
                        "the auto-committed insert must remain durable");
            } finally {
                held.close();
            }
        } finally {
            ds.close();
        }
    }
}
