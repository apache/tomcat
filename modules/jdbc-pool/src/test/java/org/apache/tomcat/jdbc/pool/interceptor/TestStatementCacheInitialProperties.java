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

    /*
     * A DataSource whose statements start with the properties above, as a driver configured through URL
     * properties would, and which keeps what the setters store.
     */
    private static javax.sql.DataSource stubDriver(AtomicInteger prepares) {
        ClassLoader cl = TestStatementCacheInitialProperties.class.getClassLoader();
        InvocationHandler driver = new InvocationHandler() {
            private int fetchSize = FETCH_SIZE;
            private int queryTimeout = QUERY_TIMEOUT;
            private int maxRows = MAX_ROWS;
            private int maxFieldSize = MAX_FIELD_SIZE;
            private int fetchDirection = FETCH_DIRECTION;
            private Object connection;

            @Override
            public Object invoke(Object proxy, Method method, Object[] args) {
                switch (method.getName()) {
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
