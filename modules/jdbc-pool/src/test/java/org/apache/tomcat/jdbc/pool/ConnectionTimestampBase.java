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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import org.apache.tomcat.jdbc.JdbcPoolBaseTest;

/**
 * The pool measures how long a connection has been busy or idle with the monotonic clock while the public timestamp
 * and the times passed to the overridable idle release check stay in milliseconds.
 */
abstract class ConnectionTimestampBase extends JdbcPoolBaseTest {

    // Allowance for the conversion between the two clocks and the time taken by the test
    private static final long MARGIN_MS = 2000;

    @Test
    void timestampNowReadsBothClocksDirectly() throws Exception {
        DataSource ds = newDataSource();
        try (Connection borrowed = ds.getConnection()) {
            PooledConnection con = internalOf(borrowed);
            con.setTimestamp(System.currentTimeMillis() - 60000);
            con.setSuspect(true);

            long beforeMillis = System.currentTimeMillis();
            long beforeNanos = System.nanoTime();
            con.setTimestampNow();
            long afterNanos = System.nanoTime();
            long afterMillis = System.currentTimeMillis();

            // Read directly so it is within the window whatever the system clock does
            Assertions.assertTrue(con.getTimestampNanos() - beforeNanos >= 0);
            Assertions.assertTrue(afterNanos - con.getTimestampNanos() >= 0);
            Assertions.assertTrue(con.getTimestamp() >= beforeMillis && con.getTimestamp() <= afterMillis);
            Assertions.assertFalse(con.isSuspect());
        }
    }

    @Test
    void suppliedTimestampKeepsItsAge() throws Exception {
        DataSource ds = newDataSource();
        try (Connection borrowed = ds.getConnection()) {
            PooledConnection con = internalOf(borrowed);
            long tenSecondsAgo = System.currentTimeMillis() - 10000;

            con.setTimestamp(tenSecondsAgo);

            Assertions.assertEquals(tenSecondsAgo, con.getTimestamp());
            long ageMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - con.getTimestampNanos());
            Assertions.assertTrue(Math.abs(ageMillis - 10000) <= MARGIN_MS, "Age [" + ageMillis + "]");
        }
    }

    /*
     * A sub-class may override setTimestamp(long). The pool sets the timestamp when a connection is borrowed and
     * again when it is returned, and both must reach the override.
     */
    @Test
    void poolActivityReachesSetTimestampOverride() throws Exception {
        DataSource ds = newDataSource();
        ds.getPoolProperties().setTimeBetweenEvictionRunsMillis(0);

        AtomicInteger calls = new AtomicInteger();
        ConnectionPool pool = new ConnectionPool(ds.getPoolProperties()) {
            @Override
            protected PooledConnection create(boolean incrementCounter) {
                // Let the pool do its own accounting for the connection it would have created
                super.create(incrementCounter);
                PooledConnection con = new PooledConnection(getPoolProperties(), this) {
                    @Override
                    public void setTimestamp(long timestamp) {
                        calls.incrementAndGet();
                        super.setTimestamp(timestamp);
                    }
                };
                return con;
            }
        };
        try {
            // Creating the pool fills it, which borrows and returns connections
            int callsBefore = calls.get();
            Connection borrowed = pool.getConnection();
            PooledConnection con = internalOf(borrowed);
            Assertions.assertEquals(callsBefore + 1, calls.get());
            long beforeNanos = System.nanoTime();
            borrowed.close();
            long afterNanos = System.nanoTime();
            Assertions.assertEquals(callsBefore + 2, calls.get());

            // The monotonic time is still read directly
            Assertions.assertTrue(con.getTimestampNanos() - beforeNanos >= 0);
            Assertions.assertTrue(afterNanos - con.getTimestampNanos() >= 0);
        } finally {
            pool.close(true);
        }
    }

    /*
     * A sub-class that overrides setTimestamp(long) may adjust the time. The age the pool measures must follow the
     * adjusted time.
     */
    @Test
    void timestampAdjustedByOverrideIsHonoured() throws Exception {
        DataSource ds = newDataSource();
        ds.getPoolProperties().setTimeBetweenEvictionRunsMillis(0);

        ConnectionPool pool = new ConnectionPool(ds.getPoolProperties()) {
            @Override
            protected PooledConnection create(boolean incrementCounter) {
                // Let the pool do its own accounting for the connection it would have created
                super.create(incrementCounter);
                return new PooledConnection(getPoolProperties(), this) {
                    @Override
                    public void setTimestamp(long timestamp) {
                        super.setTimestamp(timestamp - 60000);
                    }
                };
            }
        };
        try {
            long beforeMillis = System.currentTimeMillis();
            try (Connection borrowed = pool.getConnection()) {
                PooledConnection con = internalOf(borrowed);
                long ageMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - con.getTimestampNanos());
                Assertions.assertTrue(Math.abs(ageMillis - 60000) <= MARGIN_MS, "Age [" + ageMillis + "]");
                Assertions.assertTrue(Math.abs(con.getTimestamp() - (beforeMillis - 60000)) <= MARGIN_MS);
            }
        } finally {
            pool.close(true);
        }
    }

    /*
     * A sub-class may override the idle release check and compare the times it is given with a threshold in
     * milliseconds.
     */
    @Test
    void idleReleaseCheckIsGivenMilliseconds() throws Exception {
        DataSource ds = newDataSource();
        // No sweeper so the only idle check is the one made by this test
        ds.getPoolProperties().setTimeBetweenEvictionRunsMillis(0);

        AtomicLong nowSeen = new AtomicLong(Long.MIN_VALUE);
        AtomicLong timeSeen = new AtomicLong(Long.MIN_VALUE);
        ConnectionPool pool = new ConnectionPool(ds.getPoolProperties()) {
            @Override
            protected boolean shouldReleaseIdle(long now, PooledConnection con, long time, boolean ignoreMinSize) {
                nowSeen.set(now);
                timeSeen.set(time);
                return false;
            }
        };
        try {
            pool.getConnection().close();
            long idleSince = System.nanoTime();
            sleep(100);

            long beforeMillis = System.currentTimeMillis();
            pool.checkIdle();
            long afterMillis = System.currentTimeMillis();
            long idleMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - idleSince);

            Assertions.assertTrue(nowSeen.get() >= beforeMillis && nowSeen.get() <= afterMillis,
                    "Now [" + nowSeen.get() + "] not in [" + beforeMillis + "] to [" + afterMillis + "]");
            long idleSeen = nowSeen.get() - timeSeen.get();
            Assertions.assertTrue(idleSeen >= 100 && idleSeen <= idleMillis + MARGIN_MS,
                    "Idle time [" + idleSeen + "] not in [100] to [" + (idleMillis + MARGIN_MS) + "]");
        } finally {
            pool.close(true);
        }
    }
}
