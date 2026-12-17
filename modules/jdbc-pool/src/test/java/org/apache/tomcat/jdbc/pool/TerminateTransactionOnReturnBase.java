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
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import org.apache.tomcat.jdbc.JdbcPoolBaseTest;

/**
 * rollbackOnReturn/commitOnReturn must terminate the transaction of a
 * connection that was left in a transaction by its borrower, regardless of
 * the pool-level defaultAutoCommit property - the documented semantics key
 * off the connection's actual state, and the property must not act as a
 * silent kill switch for the feature.
 */
abstract class TerminateTransactionOnReturnBase extends JdbcPoolBaseTest {

    private String createTable(DataSource ds) throws Exception {
        String t = uniqueTable();
        try (Connection c = ds.getConnection();
                Statement st = c.createStatement()) {
            st.execute("CREATE TABLE " + t + " (v INT)");
        }
        return t;
    }

    private int rowCount(Connection c, String table) throws Exception {
        try (Statement st = c.createStatement();
                ResultSet rs = st.executeQuery(
                        "SELECT COUNT(*) FROM " + table)) {
            rs.next();
            return rs.getInt(1);
        }
    }

    @Test
    void rollbackOnReturnIsNotGatedOnDefaultAutoCommitFalse() throws Exception {
        DataSource ds = newDataSource();
        ds.getPoolProperties().setRollbackOnReturn(true);
        // defaultAutoCommit is deliberately left at its default (null)
        String t = createTable(ds);

        Connection c1 = ds.getConnection();
        c1.setAutoCommit(false);
        try (Statement st = c1.createStatement()) {
            st.executeUpdate("INSERT INTO " + t + " VALUES (1)");
        }
        c1.close(); // returned mid-transaction -> must be rolled back

        Assertions.assertEquals(0, adminRowCount(t),
                "uncommitted work must not survive the return");
        // The pool reuses the same idle session; a still-open transaction
        // would make the previous borrower's work visible right here.
        try (Connection c2 = ds.getConnection()) {
            Assertions.assertEquals(0, rowCount(c2, t),
                    "the next borrower must not observe the previous "
                            + "borrower's uncommitted work");
        }
    }

    @Test
    void commitOnReturnIsNotGatedOnDefaultAutoCommitFalse() throws Exception {
        DataSource ds = newDataSource();
        ds.getPoolProperties().setCommitOnReturn(true);
        // defaultAutoCommit is deliberately left at its default (null)
        String t = createTable(ds);

        Connection c1 = ds.getConnection();
        c1.setAutoCommit(false);
        try (Statement st = c1.createStatement()) {
            st.executeUpdate("INSERT INTO " + t + " VALUES (1)");
        }
        c1.close(); // returned mid-transaction -> must be committed

        Assertions.assertEquals(1, adminRowCount(t),
                "commitOnReturn must persist the work on return, even "
                        + "without defaultAutoCommit=false");
    }

    @Test
    void withoutEitherFlagTheTransactionSurvivesTheReturn() throws Exception {
        DataSource ds = newDataSource();
        // neither rollbackOnReturn nor commitOnReturn is set
        String t = createTable(ds);

        Connection c1 = ds.getConnection();
        c1.setAutoCommit(false);
        try (Statement st = c1.createStatement()) {
            st.executeUpdate("INSERT INTO " + t + " VALUES (1)");
        }
        c1.close(); // returned mid-transaction -> pool must not touch it

        try (Connection c2 = ds.getConnection()) {
            Assertions.assertEquals(1, rowCount(c2, t),
                    "without either flag the pool must leave the "
                            + "transaction untouched");
        }
    }

    @Test
    void rollbackWinsWhenBothFlagsAreSet() throws Exception {
        DataSource ds = newDataSource();
        ds.getPoolProperties().setRollbackOnReturn(true);
        ds.getPoolProperties().setCommitOnReturn(true);
        String t = createTable(ds);

        Connection c1 = ds.getConnection();
        c1.setAutoCommit(false);
        try (Statement st = c1.createStatement()) {
            st.executeUpdate("INSERT INTO " + t + " VALUES (1)");
        }
        c1.close(); // rollback takes precedence over commit

        Assertions.assertEquals(0, adminRowCount(t),
                "when both flags are set, rollbackOnReturn takes "
                        + "precedence");
    }

    /*
     * With testOnReturn enabled, shouldClose() runs the validation and the
     * transaction termination on the same return. The validation ends any
     * open transaction with a rollback, so the configured termination has
     * to run first: otherwise the validation would silently override both
     * flags - committing when rollbackOnReturn is set, and discarding work
     * when commitOnReturn is set.
     */
    private DataSource validatingOnReturn() {
        DataSource ds = newDataSource();
        ds.getPoolProperties().setTestOnReturn(true);
        ds.getPoolProperties().setValidationQuery("SELECT 1");
        ds.getPoolProperties().setValidationInterval(0);
        return ds;
    }

    @Test
    void returnValidationDoesNotOverrideRollbackOnReturn() throws Exception {
        DataSource ds = validatingOnReturn();
        ds.getPoolProperties().setRollbackOnReturn(true);
        String t = createTable(ds);

        Connection c1 = ds.getConnection();
        c1.setAutoCommit(false);
        try (Statement st = c1.createStatement()) {
            st.executeUpdate("INSERT INTO " + t + " VALUES (1)");
        }
        c1.close(); // terminate first, then validate

        Assertions.assertEquals(0, adminRowCount(t),
                "the return validation must not turn a configured rollback "
                        + "into a commit");
    }

    @Test
    void returnValidationDoesNotOverrideCommitOnReturn() throws Exception {
        DataSource ds = validatingOnReturn();
        ds.getPoolProperties().setCommitOnReturn(true);
        String t = createTable(ds);

        Connection c1 = ds.getConnection();
        c1.setAutoCommit(false);
        try (Statement st = c1.createStatement()) {
            st.executeUpdate("INSERT INTO " + t + " VALUES (1)");
        }
        c1.close(); // terminate first, then validate

        Assertions.assertEquals(1, adminRowCount(t),
                "the return validation must not discard the work a "
                        + "configured commitOnReturn promised to commit");
    }

    private void insert(Connection c, String table, int value) throws Exception {
        try (Statement st = c.createStatement()) {
            st.executeUpdate("INSERT INTO " + table + " VALUES (" + value + ")");
        }
    }

    /*
     * A one-slot pool on a driver wrapper that records the transaction
     * termination calls the pool makes before closing a session, so the
     * assertions observe what the pool asked the driver to do rather than
     * H2's own close behaviour.
     */
    private DataSource poolWithRecordingDriver() throws Exception {
        DataSource ds = newDataSource();
        ds.setDriverClassName(TransactionRecordingDriver.class.getName());
        ds.getPoolProperties().setInitialSize(0);
        ds.getPoolProperties().setMinIdle(0);
        ds.getPoolProperties().setMaxActive(1);
        ds.getPoolProperties().setMaxIdle(1);
        ds.getPoolProperties().setTimeBetweenEvictionRunsMillis(0);
        ds.createPool();
        return ds;
    }

    @Test
    void rollbackOnReturnTerminatesTransactionBeforeClosingPurgeStaleConnection() throws Exception {
        TransactionRecordingDriver.reset();
        DataSource ds = poolWithRecordingDriver();
        ds.getPoolProperties().setRollbackOnReturn(true);
        String t = createTable(ds);
        TransactionRecordingDriver.reset();

        Connection c1 = ds.getConnection();
        c1.setAutoCommit(false);
        insert(c1, t, 1);
        ds.getPool().purgeOnReturn();
        c1.close();

        Assertions.assertEquals(1, TransactionRecordingDriver.ROLLBACKS.get(),
                "rollbackOnReturn must roll back before a purge-stale connection is closed");
        Assertions.assertEquals(1, TransactionRecordingDriver.CLOSES.get(),
                "the purge-stale connection must still be closed");
        Assertions.assertEquals(0, adminRowCount(t),
                "uncommitted work must not survive the return");
        awaitUntil(() -> ds.getSize() == 0);
        Assertions.assertEquals(0, ds.getSize(),
                "the purge-stale connection must be taken out of the pool");
    }

    @Test
    void commitOnReturnTerminatesTransactionBeforeClosingPurgeStaleConnection() throws Exception {
        TransactionRecordingDriver.reset();
        DataSource ds = poolWithRecordingDriver();
        ds.getPoolProperties().setCommitOnReturn(true);
        String t = createTable(ds);
        TransactionRecordingDriver.reset();

        Connection c1 = ds.getConnection();
        c1.setAutoCommit(false);
        insert(c1, t, 1);
        ds.getPool().purgeOnReturn();
        c1.close();

        Assertions.assertEquals(1, TransactionRecordingDriver.COMMITS.get(),
                "commitOnReturn must commit before a purge-stale connection is closed");
        Assertions.assertEquals(1, TransactionRecordingDriver.CLOSES.get(),
                "the purge-stale connection must still be closed");
        Assertions.assertEquals(1, adminRowCount(t),
                "commitOnReturn must persist the work before the session is closed");
        awaitUntil(() -> ds.getSize() == 0);
        Assertions.assertEquals(0, ds.getSize(),
                "the purge-stale connection must be taken out of the pool");
    }

    @Test
    void rollbackOnReturnTerminatesTransactionOnGracefulPoolClose() throws Exception {
        TransactionRecordingDriver.reset();
        DataSource ds = poolWithRecordingDriver();
        ds.getPoolProperties().setRollbackOnReturn(true);
        String t = createTable(ds);
        TransactionRecordingDriver.reset();

        ConnectionPool pool = ds.getPool();
        Connection c1 = ds.getConnection();
        c1.setAutoCommit(false);
        insert(c1, t, 1);
        ds.close(false);
        c1.close();

        Assertions.assertEquals(1, TransactionRecordingDriver.ROLLBACKS.get(),
                "rollbackOnReturn must roll back before a connection is released on pool close");
        Assertions.assertEquals(1, TransactionRecordingDriver.CLOSES.get(),
                "the connection must still be closed after a graceful pool close");
        Assertions.assertEquals(0, adminRowCount(t),
                "uncommitted work must not survive the return");
        awaitUntil(() -> pool.getSize() == 0);
        Assertions.assertEquals(0, pool.getSize(),
                "the released connection must leave the pool");
    }

    @Test
    void commitOnReturnTerminatesTransactionOnGracefulPoolClose() throws Exception {
        TransactionRecordingDriver.reset();
        DataSource ds = poolWithRecordingDriver();
        ds.getPoolProperties().setCommitOnReturn(true);
        String t = createTable(ds);
        TransactionRecordingDriver.reset();

        ConnectionPool pool = ds.getPool();
        Connection c1 = ds.getConnection();
        c1.setAutoCommit(false);
        insert(c1, t, 1);
        ds.close(false);
        c1.close();

        Assertions.assertEquals(1, TransactionRecordingDriver.COMMITS.get(),
                "commitOnReturn must commit before a connection is released on pool close");
        Assertions.assertEquals(1, TransactionRecordingDriver.CLOSES.get(),
                "the connection must still be closed after a graceful pool close");
        Assertions.assertEquals(1, adminRowCount(t),
                "commitOnReturn must persist the work before the session is closed");
        awaitUntil(() -> pool.getSize() == 0);
        Assertions.assertEquals(0, pool.getSize(),
                "the released connection must leave the pool");
    }

    @Test
    void rollbackOnReturnTerminatesTransactionBeforeDiscardedConnectionRelease() throws Exception {
        TransactionRecordingDriver.reset();
        DataSource ds = poolWithRecordingDriver();
        ds.getPoolProperties().setJdbcInterceptors(DiscardMarkingInterceptor.class.getName());
        ds.getPoolProperties().setRollbackOnReturn(true);
        String t = createTable(ds);
        TransactionRecordingDriver.reset();

        Connection c1 = ds.getConnection();
        c1.setAutoCommit(false);
        insert(c1, t, 1);
        Assertions.assertTrue(c1.isValid(1),
                "precondition: the probe marks the pooled connection discarded");
        c1.close();

        Assertions.assertEquals(1, TransactionRecordingDriver.ROLLBACKS.get(),
                "rollbackOnReturn must roll back before a discarded connection is released");
        Assertions.assertEquals(1, TransactionRecordingDriver.CLOSES.get(),
                "the discarded connection must still be closed");
        Assertions.assertEquals(0, adminRowCount(t),
                "uncommitted work must not survive the return");
        awaitUntil(() -> ds.getSize() == 0);
        Assertions.assertEquals(0, ds.getSize(),
                "the discarded connection must be taken out of the pool");
    }

    /**
     * H2 driver whose physical connections count commit(), rollback() and
     * close() calls. Configured through driverClassName, so it must stay a
     * public static class with a no-arg constructor.
     */
    public static class TransactionRecordingDriver extends org.h2.Driver {

        static final AtomicInteger COMMITS = new AtomicInteger();
        static final AtomicInteger ROLLBACKS = new AtomicInteger();
        static final AtomicInteger CLOSES = new AtomicInteger();

        static void reset() {
            COMMITS.set(0);
            ROLLBACKS.set(0);
            CLOSES.set(0);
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
                    String name = method.getName();
                    if ("commit".equals(name)) {
                        COMMITS.incrementAndGet();
                    } else if ("rollback".equals(name)) {
                        ROLLBACKS.incrementAndGet();
                    } else if ("close".equals(name)) {
                        CLOSES.incrementAndGet();
                    }
                    try {
                        return method.invoke(delegate, args);
                    } catch (InvocationTargetException x) {
                        throw x.getCause();
                    }
                }
            };
            return (Connection) Proxy.newProxyInstance(TransactionRecordingDriver.class.getClassLoader(),
                    new Class<?>[] { Connection.class }, handler);
        }
    }
}
