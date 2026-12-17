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
package org.apache.tomcat.jdbc.pool.interceptor;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import org.apache.tomcat.jdbc.JdbcPoolBaseTest;
import org.apache.tomcat.jdbc.pool.DataSource;

/**
 * Expected functionality of session state across borrowers: a borrower
 * may change the session it was given, but the next one must find the
 * session in the state the pool was configured for - a session must never
 * carry one borrower's auto commit, isolation or read-only setting into
 * another borrower's work.
 *
 * <p>Scenario harvested from the retired legacy
 * {@code TestConnectionState}, with the database itself deciding whether
 * the state really was restored: a write that stays invisible to an admin
 * connection proves the physical session is in manual commit mode.</p>
 */
abstract class SessionStateBase extends JdbcPoolBaseTest {

    private DataSource configuredPool() {
        DataSource ds = newDataSource();
        ds.getPoolProperties().setJdbcInterceptors(ConnectionState.class.getSimpleName());
        ds.getPoolProperties().setDefaultAutoCommit(Boolean.FALSE);
        ds.getPoolProperties()
                .setDefaultTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
        ds.getPoolProperties().setDefaultReadOnly(Boolean.FALSE);
        return ds;
    }

    @Test
    void aBorrowerSeesTheConfiguredDefaults() throws Exception {
        DataSource ds = configuredPool();
        ds.createPool();

        try (Connection c = ds.getConnection()) {
            Assertions.assertFalse(c.getAutoCommit(), "the configured auto commit must apply");
            Assertions.assertEquals(Connection.TRANSACTION_SERIALIZABLE,
                    c.getTransactionIsolation(),
                    "the configured isolation level must apply");
            Assertions.assertFalse(c.isReadOnly(), "the configured read-only state must apply");
        }
    }

    @Test
    void theDefaultsAreRestoredForTheNextBorrower() throws Exception {
        DataSource ds = configuredPool();
        ds.createPool();

        try (Connection first = ds.getConnection()) {
            setSessionMarker(first, 21);
            first.setAutoCommit(true);
            first.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            first.setReadOnly(true);
            Assertions.assertTrue(first.getAutoCommit());
            Assertions.assertTrue(first.isReadOnly());
        }

        try (Connection second = ds.getConnection()) {
            Assertions.assertEquals(Integer.valueOf(21), sessionMarker(second),
                    "the same physical session must have been reused");
            Assertions.assertFalse(second.getAutoCommit(),
                    "auto commit must be back at the pool default for the next borrower");
            Assertions.assertEquals(Connection.TRANSACTION_SERIALIZABLE,
                    second.getTransactionIsolation(),
                    "the isolation level must be back at the pool default");
            Assertions.assertFalse(second.isReadOnly(),
                    "the read-only flag must be back at the pool default");

            // database-side proof that the physical session really is not in
            // auto commit any more: the row stays invisible until committed
            String table = uniqueTable();
            try (Connection admin = adminConnection();
                    Statement st = admin.createStatement()) {
                st.execute("CREATE TABLE " + table + " (v INT)");
            }
            try (Statement st = second.createStatement()) {
                st.executeUpdate("INSERT INTO " + table + " VALUES (1)");
            }
            Assertions.assertEquals(0, adminRowCount(table),
                    "an uncommitted write must not be visible on a session in manual commit mode");
            second.rollback();
        }
        Assertions.assertEquals(1, poolSessions(),
                "the session must have survived the state changes");
    }

    @Test
    void withoutConfiguredDefaultsTheStateDoesNotLeakToTheNextBorrower() throws Exception {
        // Caching-only configuration: no default is configured, so the
        // interceptor has nothing of the pool's own to restore - but it must
        // still not hand one borrower's session state to the next through its
        // cache, nor leave the physical session in the previous borrower's
        // state. Each state the pool did not configure is restored to the
        // state the physical session was established with.
        DataSource ds = newDataSource();
        ds.getPoolProperties().setJdbcInterceptors(ConnectionState.class.getSimpleName());
        ds.createPool();

        int initialIsolation;
        String initialCatalog;
        try (Connection first = ds.getConnection()) {
            initialIsolation = first.getTransactionIsolation();
            initialCatalog = first.getCatalog();
            setSessionMarker(first, 22);
            first.setAutoCommit(false);
            first.setReadOnly(true);
            first.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
            Assertions.assertFalse(first.getAutoCommit(),
                    "the borrower's own change must be visible to it");
            Assertions.assertTrue(first.isReadOnly(),
                    "the borrower's own change must be visible to it");
            Assertions.assertEquals(Connection.TRANSACTION_SERIALIZABLE,
                    first.getTransactionIsolation(),
                    "the borrower's own change must be visible to it");
        }

        try (Connection second = ds.getConnection()) {
            Assertions.assertEquals(Integer.valueOf(22), sessionMarker(second),
                    "the same physical session must have been reused");
            Assertions.assertTrue(second.getAutoCommit(),
                    "a caching-only pool must not hand the previous borrower's auto-commit state "
                            + "to the next borrower");
            Assertions.assertFalse(second.isReadOnly(),
                    "a caching-only pool must not hand the previous borrower's read-only state "
                            + "to the next borrower");
            Assertions.assertEquals(initialIsolation, second.getTransactionIsolation(),
                    "a caching-only pool must restore the session's initial isolation level "
                            + "for the next borrower");
            Assertions.assertEquals(initialCatalog, second.getCatalog(),
                    "a caching-only pool must restore the session's initial catalog "
                            + "for the next borrower");

            // The same answers straight from the driver's session: the cached
            // reads must not be the only place the state was repaired.
            Connection raw = second.unwrap(Connection.class);
            Assertions.assertTrue(raw.getAutoCommit(),
                    "the physical session must be back in auto-commit mode");
            Assertions.assertFalse(raw.isReadOnly(),
                    "the physical session must no longer be read-only");
            Assertions.assertEquals(initialIsolation, raw.getTransactionIsolation(),
                    "the physical session must be back at its initial isolation level");
            Assertions.assertEquals(initialCatalog, raw.getCatalog(),
                    "the physical session must be back at its initial catalog");
        }
    }

    @Test
    void theReadOnlyFlagDoesNotOutliveTheBorrower() throws Exception {
        DataSource ds = configuredPool();
        String table = uniqueTable();
        ds.createPool();
        try (Connection admin = adminConnection(); Statement st = admin.createStatement()) {
            st.execute("CREATE TABLE " + table + " (v INT)");
        }

        try (Connection reader = ds.getConnection()) {
            reader.setReadOnly(true);
            Assertions.assertTrue(reader.isReadOnly(),
                    "the borrower's own change must be visible to it");
        }

        try (Connection writer = ds.getConnection()) {
            Assertions.assertFalse(writer.isReadOnly(),
                    "the read-only flag must not leak to the next borrower");
            Assertions.assertEquals(1, writer.createStatement()
                    .executeUpdate("INSERT INTO " + table + " VALUES (2)"),
                    "the next borrower must be able to write again");
            writer.commit();
        }
        Assertions.assertEquals(1, adminRowCount(table));
    }

    private DataSource nullCatalogPool(boolean rejectNullCatalog) throws Exception {
        NullCatalogDriver.reset();
        NullCatalogDriver.REJECT_NULL_CATALOG.set(rejectNullCatalog);
        DataSource ds = newDataSource();
        ds.setDriverClassName(NullCatalogDriver.class.getName());
        ds.getPoolProperties().setJdbcInterceptors(ConnectionState.class.getSimpleName());
        ds.getPoolProperties().setInitialSize(0);
        ds.getPoolProperties().setMinIdle(0);
        ds.getPoolProperties().setMaxActive(1);
        ds.getPoolProperties().setMaxIdle(1);
        ds.getPoolProperties().setTimeBetweenEvictionRunsMillis(-1);
        ds.createPool();
        return ds;
    }

    @Test
    void aDriverReportingANullCatalogDoesNotFailOnSetCatalogNull() throws Exception {
        DataSource ds = nullCatalogPool(true);
        try (Connection first = ds.getConnection()) {
            Assertions.assertNull(first.getCatalog(), "the driver reports no catalog");
        }
        Assertions.assertEquals(0, NullCatalogDriver.SET_CATALOG.get(),
                "a known null initial catalog must not be restored with setCatalog(null)");
        Assertions.assertEquals(1, NullCatalogDriver.GET_CATALOG.get(),
                "initial state capture must be the only driver catalog read");

        try (Connection second = ds.getConnection()) {
            Assertions.assertNull(second.getCatalog(), "cached null catalog read must answer");
            Assertions.assertNull(second.getCatalog(), "repeated cached null catalog read must answer");
        }
        Assertions.assertEquals(0, NullCatalogDriver.SET_CATALOG.get(),
                "later borrows must not retry setCatalog(null)");
        Assertions.assertEquals(1, NullCatalogDriver.GET_CATALOG.get(),
                "cached null catalog reads must not fall through to the driver");
        Assertions.assertEquals(1, ds.getSize(), "the session must survive reuse");
        Assertions.assertEquals(1, poolSessions());
    }

    @Test
    void aNullInitialCatalogIsNotReappliedOnEveryBorrow() throws Exception {
        DataSource ds = nullCatalogPool(false);
        try (Connection first = ds.getConnection()) {
            Assertions.assertNull(first.getCatalog());
        }
        try (Connection second = ds.getConnection()) {
            Assertions.assertNull(second.getCatalog());
            Assertions.assertNull(second.getCatalog());
        }
        Assertions.assertEquals(0, NullCatalogDriver.SET_CATALOG.get(),
                "a known null catalog must not be re-applied on every borrow");
        Assertions.assertEquals(1, NullCatalogDriver.GET_CATALOG.get(),
                "cached null catalog reads must not repeat driver roundtrips");
        Assertions.assertEquals(1, ds.getSize(), "the session must survive reuse");
        Assertions.assertEquals(1, poolSessions());
    }

    @Test
    void aBorrowerChangedCatalogIsRestoredToTheInitialNullCatalog() throws Exception {
        DataSource ds = nullCatalogPool(false);
        try (Connection first = ds.getConnection()) {
            Assertions.assertNull(first.getCatalog());
            first.setCatalog("tenant");
            Assertions.assertEquals("tenant", first.getCatalog(),
                    "the borrower's own catalog change must be visible to it");
        }
        Assertions.assertEquals(1, NullCatalogDriver.SET_CATALOG.get(),
                "precondition: the borrower changed the catalog");
        Assertions.assertEquals(1, NullCatalogDriver.GET_CATALOG.get(),
                "the initial capture is the only driver catalog read");

        try (Connection second = ds.getConnection()) {
            Assertions.assertNull(second.getCatalog(),
                    "the session must be restored to its initial null catalog");
        }
        Assertions.assertEquals(2, NullCatalogDriver.SET_CATALOG.get(),
                "the restore must call setCatalog(null) exactly once");
        Assertions.assertEquals(1, NullCatalogDriver.GET_CATALOG.get(),
                "the restored null catalog must be cached");

        try (Connection third = ds.getConnection()) {
            Assertions.assertNull(third.getCatalog());
        }
        Assertions.assertEquals(2, NullCatalogDriver.SET_CATALOG.get(),
                "a known restored null catalog must not be re-applied on later borrows");
        Assertions.assertEquals(1, NullCatalogDriver.GET_CATALOG.get(),
                "cached null catalog reads must stay cache hits");
        Assertions.assertEquals(1, ds.getSize(), "the session must survive reuse");
        Assertions.assertEquals(1, poolSessions());
    }

    /**
     * H2 driver whose connections report a null catalog until setCatalog()
     * changes it, with optional refusal of setCatalog(null), counting catalog
     * getter and setter calls. Configured through driverClassName, so it must
     * stay a public static class with a no-arg constructor.
     */
    public static class NullCatalogDriver extends org.h2.Driver {

        static final AtomicInteger GET_CATALOG = new AtomicInteger();
        static final AtomicInteger SET_CATALOG = new AtomicInteger();
        static final AtomicBoolean REJECT_NULL_CATALOG = new AtomicBoolean();

        static void reset() {
            GET_CATALOG.set(0);
            SET_CATALOG.set(0);
            REJECT_NULL_CATALOG.set(false);
        }

        @Override
        public Connection connect(String url, Properties info) throws SQLException {
            Connection delegate = super.connect(url, info);
            if (delegate == null) {
                return null;
            }
            final AtomicReference<String> currentCatalog = new AtomicReference<>();
            InvocationHandler handler = new InvocationHandler() {
                @Override
                public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                    String name = method.getName();
                    if ("getCatalog".equals(name)) {
                        GET_CATALOG.incrementAndGet();
                        return currentCatalog.get();
                    }
                    if ("setCatalog".equals(name)) {
                        SET_CATALOG.incrementAndGet();
                        String value = args != null && args.length > 0 ? (String) args[0] : null;
                        if (value == null && REJECT_NULL_CATALOG.get()) {
                            throw new SQLException("null catalog refused by test driver");
                        }
                        currentCatalog.set(value);
                        return null;
                    }
                    try {
                        return method.invoke(delegate, args);
                    } catch (InvocationTargetException x) {
                        throw x.getCause();
                    }
                }
            };
            return (Connection) Proxy.newProxyInstance(NullCatalogDriver.class.getClassLoader(),
                    new Class<?>[] { Connection.class }, handler);
        }
    }
}
