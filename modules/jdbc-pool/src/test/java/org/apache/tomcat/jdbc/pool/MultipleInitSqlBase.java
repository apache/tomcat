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

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import org.apache.tomcat.jdbc.JdbcPoolBaseTest;

/**
 * Bugzilla 56779: a connection can need more than one initialization statement,
 * and a single {@code initSQL} string cannot express them without relying on a
 * vendor-specific multi-statement block. The collection form must run the
 * statements in order, on every session the pool establishes, under the same
 * transaction rules as the single-statement form.
 */
abstract class MultipleInitSqlBase extends JdbcPoolBaseTest {

    private String createTable() throws SQLException {
        String table = uniqueTable();
        try (Connection admin = adminConnection(); Statement st = admin.createStatement()) {
            st.execute("CREATE TABLE " + table + " (v INT)");
        }
        return table;
    }

    private static int rowCount(Connection connection, String table) throws SQLException {
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + table)) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private static Integer userVariable(Connection connection, String name) throws SQLException {
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("SELECT @" + name)) {
            rs.next();
            Object value = rs.getObject(1);
            return value == null ? null : Integer.valueOf(((Number) value).intValue());
        }
    }

    private DataSource poolWithStatements(Collection<String> statements) {
        DataSource ds = newDataSource();
        ds.getPoolProperties().setInitSQLs(statements);
        return ds;
    }

    @Test
    void initSQLsAreOrderedFilteredAndCopied() {
        PoolProperties properties = new PoolProperties();
        List<String> input = new ArrayList<>(Arrays.asList("SET @A = 1", " ", null, "SET @A = @A + 1"));
        properties.setInitSQLs(input);

        Assertions.assertEquals(Arrays.asList("SET @A = 1", "SET @A = @A + 1"),
                new ArrayList<>(properties.getInitSQLs()),
                "blank entries must be omitted and order preserved");
        input.set(0, "SET @A = 99");
        Assertions.assertEquals("SET @A = 1", properties.getInitSQLs().iterator().next(),
                "the configured collection must be copied, not retained");

        Assertions.assertThrows(UnsupportedOperationException.class,
                () -> properties.getInitSQLs().clear(),
                "the exposed collection must not be mutable");

        properties.setInitSQLs(Collections.emptyList());
        Assertions.assertTrue(properties.getInitSQLs().isEmpty(),
                "an empty collection clears the multi-statement configuration");
    }

    @Test
    void theConfigurationDumpReportsInitSQLsWithoutPrintingTheStatement() {
        PoolProperties properties = new PoolProperties();
        properties.setInitSQLs(Arrays.asList(
                "SET @SECRET = 'credential-shaped-text'",
                "SET @OTHER = 2"));
        String dump = properties.toString();
        Assertions.assertTrue(dump.contains("initSQLs=<sql>"),
                "the dump must report the configured statements, was: " + dump);
        Assertions.assertFalse(dump.contains("credential-shaped-text"),
                "the dump must not print initialization SQL text");
    }

    @Test
    void statementsRunInOrder() throws Exception {
        DataSource ds = poolWithStatements(Arrays.asList(
                "SET @INIT_ORDER = 1",
                "SET @INIT_ORDER = @INIT_ORDER * 10 + 2"));
        ds.createPool();
        try (Connection c = ds.getConnection()) {
            Assertions.assertEquals(Integer.valueOf(12), userVariable(c, "INIT_ORDER"),
                    "the second statement must observe the first statement's work");
        }
    }

    @Test
    void everyPhysicalConnectionRunsAllStatements() throws Exception {
        DataSource ds = poolWithStatements(Collections.singletonList("SET @MULTI = 7"));
        ds.getPoolProperties().setInitialSize(1);
        ds.getPoolProperties().setMaxActive(2);
        ds.createPool();
        try (Connection first = ds.getConnection(); Connection second = ds.getConnection()) {
            Assertions.assertEquals(Integer.valueOf(7), userVariable(first, "MULTI"));
            Assertions.assertEquals(Integer.valueOf(7), userVariable(second, "MULTI"));
        }
    }

    @Test
    void allStatementsShareOneCommitWhenAutoCommitIsOff() throws Exception {
        String table = createTable();
        DataSource ds = poolWithStatements(Arrays.asList(
                "INSERT INTO " + table + " VALUES (1)",
                "INSERT INTO " + table + " VALUES (2)"));
        ds.getPoolProperties().setDefaultAutoCommit(Boolean.FALSE);
        ds.createPool();
        try (Connection c = ds.getConnection()) {
            Assertions.assertEquals(2, rowCount(c, table));
        }
        Assertions.assertEquals(2, adminRowCount(table),
                "both initialization statements must be committed before the first borrow");
    }

    @Test
    void aFailureInALaterStatementRollsBackTheEarlierOnes() throws Exception {
        String table = createTable();
        DataSource ds = poolWithStatements(Arrays.asList(
                "INSERT INTO " + table + " VALUES (1)",
                "INSERT INTO NO_SUCH_TABLE VALUES (2)"));
        ds.getPoolProperties().setDefaultAutoCommit(Boolean.FALSE);
        Assertions.assertThrows(SQLException.class, ds::createPool,
                "a failed initialisation statement must fail the pool start");
        Assertions.assertEquals(0, adminRowCount(table),
                "the earlier statement must be rolled back with the failed one");
        awaitSessions(0);
    }

    @Test
    void connectionStateDoesNotBreakTheInitSqlTransaction() throws Exception {
        String table = createTable();
        DataSource ds = poolWithStatements(Arrays.asList(
                "INSERT INTO " + table + " VALUES (1)",
                "INSERT INTO NO_SUCH_TABLE VALUES (2)"));
        ds.getPoolProperties().setDefaultAutoCommit(Boolean.FALSE);
        ds.getPoolProperties().setJdbcInterceptors("ConnectionState");
        Assertions.assertThrows(SQLException.class, ds::createPool,
                "a failed initialisation statement must fail the pool start");
        Assertions.assertEquals(0, adminRowCount(table),
                "the earlier statement must be rolled back with the failed one");
        awaitSessions(0);
    }

    @Test
    void initSQLsReplaceTheValidationQueryAtConnect() throws Exception {
        DataSource ds = poolWithStatements(Collections.singletonList("SET @MULTI = 9"));
        ds.getPoolProperties().setTestOnConnect(true);
        ds.getPoolProperties().setValidationQuery("SELECT * FROM NO_SUCH_VALIDATION_TABLE");
        ds.createPool();
        try (Connection c = ds.getConnection()) {
            Assertions.assertEquals(Integer.valueOf(9), userVariable(c, "MULTI"));
        }
    }

    @Test
    void aSingleInitSQLRemainsTheFallbackAndTheListTakesPrecedence() throws Exception {
        DataSource ds = newDataSource();
        ds.getPoolProperties().setInitSQL("SET @MULTI = 1");
        ds.getPoolProperties().setInitSQLs(Collections.singletonList("SET @MULTI = 2"));
        ds.createPool();
        try (Connection c = ds.getConnection()) {
            Assertions.assertEquals(Integer.valueOf(2), userVariable(c, "MULTI"),
                    "a non-empty initSQLs collection must take precedence over initSQL");
        }

        DataSource fallback = newDataSource();
        fallback.getPoolProperties().setInitSQL("SET @MULTI = 3");
        fallback.getPoolProperties().setInitSQLs(Collections.emptyList());
        fallback.createPool();
        try (Connection c = fallback.getConnection()) {
            Assertions.assertEquals(Integer.valueOf(3), userVariable(c, "MULTI"),
                    "an empty initSQLs collection must leave initSQL in effect");
        }
    }

    @Test
    void initSQLsCanBeChangedOnALivePool() throws Exception {
        DataSource ds = newDataSource();
        ds.getPoolProperties().setInitialSize(0);
        ds.createPool();
        ds.setInitSQLs(Arrays.asList("SET @MULTI = 11", "SET @MULTI = @MULTI + 1"));
        try (Connection c = ds.getConnection()) {
            Assertions.assertEquals(Integer.valueOf(12), userVariable(c, "MULTI"),
                    "a live initSQLs change must apply to connections established afterwards");
        }
    }
}
