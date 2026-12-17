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
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import org.apache.tomcat.jdbc.pool.DataSource;
import org.apache.tomcat.jdbc.pool.PoolProperties;

/**
 * A statement recycled by the StatementCache must have the query timeout, max rows, fetch size, max field size and
 * fetch direction the driver gave it when it was prepared, not the JDBC defaults.
 */
class TestStatementCacheInitialProperties {

    private static final int FETCH_SIZE = 100;
    private static final int QUERY_TIMEOUT = 30;
    private static final int MAX_ROWS = 7;
    private static final int MAX_FIELD_SIZE = 64;
    private static final int FETCH_DIRECTION = ResultSet.FETCH_REVERSE;

    @Test
    void recycledStatementKeepsDriverInitialProperties() throws Exception {
        AtomicInteger prepares = new AtomicInteger();
        PoolProperties p = new PoolProperties();
        p.setDataSource(stubDriver(prepares));
        p.setMaxActive(1);
        p.setJdbcInterceptors("StatementCache");
        DataSource ds = new DataSource(p);
        ds.createPool();
        try (Connection con = ds.getConnection()) {
            for (int i = 0; i < 3; i++) {
                try (PreparedStatement ps = con.prepareStatement("select 1")) {
                    Assertions.assertEquals(FETCH_SIZE, ps.getFetchSize(), "fetch size, use " + i);
                    Assertions.assertEquals(QUERY_TIMEOUT, ps.getQueryTimeout(), "query timeout, use " + i);
                    Assertions.assertEquals(MAX_ROWS, ps.getMaxRows(), "max rows, use " + i);
                    Assertions.assertEquals(MAX_FIELD_SIZE, ps.getMaxFieldSize(), "max field size, use " + i);
                    Assertions.assertEquals(FETCH_DIRECTION, ps.getFetchDirection(), "fetch direction, use " + i);
                }
            }
            Assertions.assertEquals(1, prepares.get(), "statement was not served from the cache");
        } finally {
            ds.close(true);
        }
    }

    @Test
    void applicationChangesDoNotLeakToTheNextUse() throws Exception {
        PoolProperties p = new PoolProperties();
        p.setDataSource(stubDriver(new AtomicInteger()));
        p.setMaxActive(1);
        p.setJdbcInterceptors("StatementCache");
        DataSource ds = new DataSource(p);
        ds.createPool();
        try (Connection con = ds.getConnection()) {
            try (PreparedStatement ps = con.prepareStatement("select 1")) {
                ps.setFetchSize(5);
                ps.setQueryTimeout(2);
                ps.setMaxRows(1);
                ps.setMaxFieldSize(3);
                ps.setFetchDirection(ResultSet.FETCH_FORWARD);
            }
            try (PreparedStatement ps = con.prepareStatement("select 1")) {
                Assertions.assertEquals(FETCH_SIZE, ps.getFetchSize());
                Assertions.assertEquals(QUERY_TIMEOUT, ps.getQueryTimeout());
                Assertions.assertEquals(MAX_ROWS, ps.getMaxRows());
                Assertions.assertEquals(MAX_FIELD_SIZE, ps.getMaxFieldSize());
                Assertions.assertEquals(FETCH_DIRECTION, ps.getFetchDirection());
            }
        } finally {
            ds.close(true);
        }
    }

    private static DataSource cachedPool(AtomicInteger prepares, Map<String, Throwable> getterFailures) throws Exception {
        PoolProperties p = new PoolProperties();
        p.setDataSource(stubDriver(prepares, getterFailures));
        p.setMaxActive(1);
        p.setJdbcInterceptors("StatementCache");
        DataSource ds = new DataSource(p);
        ds.createPool();
        return ds;
    }

    @Test
    void aFailedGetterDoesNotDiscardTheOtherInitialProperties() throws Exception {
        Map<String, Throwable> failures = new HashMap<>();
        failures.put("getQueryTimeout", new SQLException("cannot report query timeout"));
        AtomicInteger prepares = new AtomicInteger();
        DataSource ds = cachedPool(prepares, failures);
        try (Connection con = ds.getConnection()) {
            try (PreparedStatement ps = con.prepareStatement("select 1")) {
                ps.setQueryTimeout(9);
                ps.setMaxRows(999);
                ps.setFetchSize(777);
                ps.setMaxFieldSize(3);
                ps.setFetchDirection(ResultSet.FETCH_FORWARD);
            }
            failures.remove("getQueryTimeout");
            try (PreparedStatement ps = con.prepareStatement("select 1")) {
                Assertions.assertEquals(1, prepares.get(), "the statement was not served from the cache");
                Assertions.assertEquals(0, ps.getQueryTimeout(),
                        "a property whose getter failed falls back to its JDBC default rather than leaking");
                Assertions.assertEquals(MAX_ROWS, ps.getMaxRows(),
                        "a failure in one getter must not discard another captured property");
                Assertions.assertEquals(FETCH_SIZE, ps.getFetchSize(),
                        "a failure in one getter must not discard fetch size");
                Assertions.assertEquals(MAX_FIELD_SIZE, ps.getMaxFieldSize(),
                        "a failure in one getter must not discard max field size");
                Assertions.assertEquals(FETCH_DIRECTION, ps.getFetchDirection(),
                        "a failure in one getter must not discard fetch direction");
            }
        } finally {
            ds.close(true);
        }
    }

    @Test
    void unsupportedGetterExceptionsDoNotEscapeOrDiscardOtherProperties() throws Exception {
        Object[][] cases = {
                { "getQueryTimeout", new SQLFeatureNotSupportedException("unsupported") },
                { "getMaxRows", new UnsupportedOperationException("unsupported") },
                { "getFetchSize", new AbstractMethodError("unsupported") },
                { "getFetchDirection", new AbstractMethodError("unsupported") } };
        for (Object[] testCase : cases) {
            String getter = (String) testCase[0];
            Map<String, Throwable> failures = new HashMap<>();
            failures.put(getter, (Throwable) testCase[1]);
            AtomicInteger prepares = new AtomicInteger();
            DataSource ds = cachedPool(prepares, failures);
            try (Connection con = ds.getConnection()) {
                try (PreparedStatement ps = con.prepareStatement("select 1")) {
                    if (!"getQueryTimeout".equals(getter)) {
                        ps.setQueryTimeout(2);
                    }
                    if (!"getMaxRows".equals(getter)) {
                        ps.setMaxRows(999);
                    }
                    if (!"getFetchSize".equals(getter)) {
                        ps.setFetchSize(777);
                    }
                    if (!"getMaxFieldSize".equals(getter)) {
                        ps.setMaxFieldSize(3);
                    }
                    if (!"getFetchDirection".equals(getter)) {
                        ps.setFetchDirection(ResultSet.FETCH_FORWARD);
                    }
                }
                failures.remove(getter);
                try (PreparedStatement ps = con.prepareStatement("select 1")) {
                    Assertions.assertEquals(1, prepares.get(),
                            getter + ": the statement must still be cached");
                    Assertions.assertEquals(QUERY_TIMEOUT, ps.getQueryTimeout(),
                            getter + ": query timeout must be restored");
                    Assertions.assertEquals(MAX_ROWS, ps.getMaxRows(),
                            getter + ": max rows must be restored");
                    Assertions.assertEquals(FETCH_SIZE, ps.getFetchSize(),
                            getter + ": fetch size must be restored");
                    Assertions.assertEquals(MAX_FIELD_SIZE, ps.getMaxFieldSize(),
                            getter + ": max field size must be restored");
                    Assertions.assertEquals(FETCH_DIRECTION, ps.getFetchDirection(),
                            getter + ": fetch direction must be restored");
                }
            } finally {
                ds.close(true);
            }
        }
    }

    @Test
    void aGetConnectionErrorDoesNotEscapeProxyCreation() throws Exception {
        Map<String, Throwable> failures = new HashMap<>();
        failures.put("getConnection", new AbstractMethodError("unsupported"));
        AtomicInteger prepares = new AtomicInteger();
        DataSource ds = cachedPool(prepares, failures);
        try (Connection con = ds.getConnection()) {
            PreparedStatement ps = Assertions.assertDoesNotThrow(
                    () -> con.prepareStatement("select 1"),
                    "a non-fatal error from statement.getConnection() must not escape proxy creation");
            Assertions.assertNotNull(ps);
            ps.close();
            failures.remove("getConnection");
            try (PreparedStatement reused = con.prepareStatement("select 1")) {
                Assertions.assertEquals(1, prepares.get(),
                        "the statement whose connection binding degraded must still be cached");
                Assertions.assertEquals(MAX_ROWS, reused.getMaxRows());
                Assertions.assertEquals(FETCH_SIZE, reused.getFetchSize());
            }
        } finally {
            ds.close(true);
        }
    }

    @Test
    void aNonfatalDecoratorErrorDegradesToTheDriverStatement() throws Exception {
        AtomicInteger prepares = new AtomicInteger();
        PoolProperties p = new PoolProperties();
        p.setDataSource(stubDriver(prepares));
        p.setMaxActive(1);
        p.setJdbcInterceptors(ErrorDecorator.class.getName());
        DataSource ds = new DataSource(p);
        ds.createPool();
        try (Connection con = ds.getConnection()) {
            PreparedStatement ps = Assertions.assertDoesNotThrow(
                    () -> con.prepareStatement("select 1"),
                    "a non-fatal Error from a statement decorator must not escape prepareStatement");
            Assertions.assertNotNull(ps);
            ps.close();
        } finally {
            ds.close(true);
        }
    }

    public static class ErrorDecorator extends StatementDecoratorInterceptor {

        @Override
        protected Object createDecorator(Object proxy, Method method, Object[] args, Object statement,
                java.lang.reflect.Constructor<?> constructor, String sql)
                throws InstantiationException, IllegalAccessException, java.lang.reflect.InvocationTargetException {
            throw new LinkageError("injected decorator failure");
        }
    }

    /*
     * A DataSource whose statements start with the properties above, as a driver configured through URL
     * properties would, and which keeps what the setters store.
     */
    private static javax.sql.DataSource stubDriver(AtomicInteger prepares) {
        return stubDriver(prepares, new HashMap<>());
    }

    private static javax.sql.DataSource stubDriver(AtomicInteger prepares, Map<String, Throwable> getterFailures) {
        ClassLoader cl = TestStatementCacheInitialProperties.class.getClassLoader();
        InvocationHandler driver = new InvocationHandler() {
            private int fetchSize = FETCH_SIZE;
            private int queryTimeout = QUERY_TIMEOUT;
            private int maxRows = MAX_ROWS;
            private int maxFieldSize = MAX_FIELD_SIZE;
            private int fetchDirection = FETCH_DIRECTION;
            private Object connection;

            @Override
            public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                String name = method.getName();
                Throwable failure = getterFailures.get(name);
                if (failure != null && proxy instanceof PreparedStatement) {
                    throw failure;
                }
                switch (name) {
                case "getConnection":
                    if (proxy instanceof PreparedStatement) {
                        return connection;
                    }
                    connection = Proxy.newProxyInstance(cl, new Class<?>[] { Connection.class }, this);
                    return connection;
                case "prepareStatement":
                    prepares.incrementAndGet();
                    fetchSize = FETCH_SIZE;
                    queryTimeout = QUERY_TIMEOUT;
                    maxRows = MAX_ROWS;
                    maxFieldSize = MAX_FIELD_SIZE;
                    fetchDirection = FETCH_DIRECTION;
                    return Proxy.newProxyInstance(cl, new Class<?>[] { PreparedStatement.class }, this);
                case "getFetchSize":
                    return Integer.valueOf(fetchSize);
                case "getQueryTimeout":
                    return Integer.valueOf(queryTimeout);
                case "getMaxRows":
                    return Integer.valueOf(maxRows);
                case "getMaxFieldSize":
                    return Integer.valueOf(maxFieldSize);
                case "getFetchDirection":
                    return Integer.valueOf(fetchDirection);
                case "getLargeMaxRows":
                    return Long.valueOf(maxRows);
                case "setLargeMaxRows":
                    // Shares the property with setMaxRows, as in most drivers
                    maxRows = (int) ((Long) args[0]).longValue();
                    return null;
                case "setMaxFieldSize":
                    maxFieldSize = ((Integer) args[0]).intValue();
                    return null;
                case "setFetchDirection":
                    fetchDirection = ((Integer) args[0]).intValue();
                    return null;
                case "setFetchSize":
                    fetchSize = ((Integer) args[0]).intValue();
                    return null;
                case "setQueryTimeout":
                    queryTimeout = ((Integer) args[0]).intValue();
                    return null;
                case "setMaxRows":
                    maxRows = ((Integer) args[0]).intValue();
                    return null;
                case "isPoolable":
                    return Boolean.TRUE;
                default:
                    Class<?> type = method.getReturnType();
                    if (!type.isPrimitive()) {
                        return null;
                    }
                    if (type == boolean.class) {
                        return Boolean.FALSE;
                    }
                    return type == long.class ? Long.valueOf(0) : Integer.valueOf(0);
                }
            }
        };
        return (javax.sql.DataSource) Proxy.newProxyInstance(cl,
                new Class<?>[] { javax.sql.DataSource.class }, driver);
    }
}
