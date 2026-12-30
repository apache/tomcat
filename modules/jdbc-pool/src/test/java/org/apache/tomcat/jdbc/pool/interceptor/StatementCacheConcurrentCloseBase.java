/* Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.tomcat.jdbc.pool.interceptor;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import org.apache.tomcat.jdbc.JdbcPoolBaseTest;
import org.apache.tomcat.jdbc.pool.DataSource;

/**
 * Regression coverage for two closes of one logical cached statement.
 */
abstract class StatementCacheConcurrentCloseBase extends JdbcPoolBaseTest {

    /**
     * Pauses the first park so the test can return the connection and borrow
     * it again before allowing the delayed close to finish.
     */
    public static class PausingStatementCache extends StatementCache {
        private final AtomicBoolean pauseNext = new AtomicBoolean();
        private volatile CountDownLatch entered;
        private volatile CountDownLatch resume;

        void pauseNextPark(CountDownLatch entered, CountDownLatch resume) {
            this.entered = entered;
            this.resume = resume;
            pauseNext.set(true);
        }

        @Override
        public boolean cacheStatement(CachedStatement proxy) {
            if (pauseNext.compareAndSet(true, false)) {
                CountDownLatch enteredLatch = entered;
                CountDownLatch resumeLatch = resume;
                if (enteredLatch != null) {
                    enteredLatch.countDown();
                }
                if (resumeLatch != null) {
                    try {
                        if (!resumeLatch.await(AWAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                            throw new IllegalStateException("timed out waiting to resume statement close");
                        }
                    } catch (InterruptedException x) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(x);
                    }
                }
            }
            return super.cacheStatement(proxy);
        }
    }

    @Test
    void concurrentCloseDoesNotLeaseOnePhysicalStatementToTwoHandles() throws Exception {
        DataSource ds = newDataSource();
        ds.getPoolProperties().setJdbcInterceptors(StatementFinalizer.class.getName() + ";"
                + PausingStatementCache.class.getName() + "(prepared=true,max=5)");
        ds.getPoolProperties().setMaxActive(1);
        ds.getPoolProperties().setTimeBetweenEvictionRunsMillis(60000);
        String table = uniqueTable();
        ds.createPool();
        try (Connection admin = adminConnection(); Statement st = admin.createStatement()) {
            st.execute("CREATE TABLE " + table + " (id INT PRIMARY KEY, marker VARCHAR(20))");
            st.execute("INSERT INTO " + table + " VALUES (1, 'owner-one'), (2, 'owner-two')");
        }

        String sql = "SELECT marker FROM " + table + " WHERE id=?";
        Connection first = ds.getConnection();
        PreparedStatement closing = first.prepareStatement(sql);
        PausingStatementCache cache = interceptorOf(first, PausingStatementCache.class);
        Assertions.assertNotNull(cache, "the test cache must be installed");
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        cache.pauseNextPark(entered, resume);
        AtomicReference<Throwable> closeFailure = new AtomicReference<>();
        Thread closer = new Thread(() -> {
            try {
                closing.close();
            } catch (Throwable x) {
                closeFailure.set(x);
            }
        }, "statement-cache-concurrent-close");
        closer.start();
        try {
            Assertions.assertTrue(entered.await(AWAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS),
                    "the first close must reach the cache park");

            // The finalizer closes the same logical handle while the first
            // close is paused. The connection can then be borrowed again.
            first.close();
            try (Connection second = ds.getConnection();
                    PreparedStatement a = second.prepareStatement(sql)) {
                a.setInt(1, 1);

                // Let the delayed close offer its proxy. With the bug, this
                // offers a second proxy for the very statement leased to A.
                resume.countDown();
                closer.join(AWAIT_TIMEOUT_MS);
                Assertions.assertFalse(closer.isAlive(), "the delayed close must finish");
                Assertions.assertNull(closeFailure.get(), "the delayed close must not fail: " + closeFailure.get());

                try (PreparedStatement b = second.prepareStatement(sql)) {
                    b.setInt(1, 2);
                    Assertions.assertNotSame(driverStatement(a), driverStatement(b),
                            "two live logical handles must not share a physical statement");
                    try (ResultSet rs = a.executeQuery()) {
                        Assertions.assertTrue(rs.next(), "A must still find its authorized row");
                        Assertions.assertEquals("owner-one", rs.getString(1),
                                "B's parameter binding must not change A's statement");
                        Assertions.assertFalse(rs.next(), "the query must return exactly one row");
                    }
                }
            }
        } finally {
            resume.countDown();
            closer.join(AWAIT_TIMEOUT_MS);
            first.close();
        }
    }
}
