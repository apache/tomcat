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

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;

import javax.management.openmbean.CompositeData;
import javax.management.openmbean.CompositeType;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import org.apache.tomcat.jdbc.JdbcPoolBaseTest;
import org.apache.tomcat.jdbc.pool.DataSource;
import org.apache.tomcat.jdbc.pool.interceptor.SlowQueryReport.QueryStats;

/**
 * Eviction from the pool-wide query statistics map. The map is shared by
 * every connection of a pool, so an eviction races with the inserts and
 * removals of the other borrower threads: the map can still be over
 * capacity once the eviction has worked through its own snapshot. Running
 * past the end of the snapshot used to throw an
 * {@code IndexOutOfBoundsException} into the reporting code, which reached
 * the application through the report call site of the statement proxy - for
 * a query that had already been executed successfully. Those call sites are
 * now guarded as a second line of defense, so what these tests pin is the
 * first line: that the eviction itself never throws.
 */
abstract class SlowQueryEvictionBase extends JdbcPoolBaseTest {

    /*
     * Stands in for the other borrower threads: every entry the eviction
     * removes is replaced by a freshly inserted one, so the map is still
     * over capacity once the snapshot the eviction works through has been
     * exhausted.
     */
    private static final class GrowingMap extends ConcurrentHashMap<String, QueryStats> {
        private static final long serialVersionUID = 1L;
        private final AtomicInteger inserts = new AtomicInteger();
        private final int limit;

        GrowingMap(int inserts) {
            this.limit = inserts;
        }

        @Override
        public QueryStats computeIfPresent(String key,
                BiFunction<? super String, ? super QueryStats, ? extends QueryStats> remappingFunction) {
            QueryStats remaining = super.computeIfPresent(key, remappingFunction);
            if (remaining != null) {
                return remaining;
            }
            int inserted = inserts.getAndIncrement();
            if (inserted < limit) {
                String sql = "raced-" + inserted;
                QueryStats stats = new QueryStats(sql);
                stats.add(1, 10000 + inserted);
                put(sql, stats);
            }
            return null;
        }
    }

    @Test
    void evictionGivesUpOnceItsSnapshotIsWorkedThrough() {
        SlowQueryReport report = new SlowQueryReport();
        report.setMaxQueries(4);
        GrowingMap stats = new GrowingMap(10);
        for (int i = 0; i < 5; i++) {
            QueryStats entry = new QueryStats("sql-" + i);
            entry.add(1, 1000 + i);
            stats.put("sql-" + i, entry);
        }

        Assertions.assertDoesNotThrow(() -> report.removeOldest(stats),
                "an eviction that cannot catch up must not fail the caller");
        Assertions.assertEquals(5, stats.inserts.get(), "one insertion per snapshot entry");
        Assertions.assertEquals(5, stats.size(), "the map is still over capacity");
        for (int i = 0; i < 5; i++) {
            Assertions.assertTrue(stats.containsKey("raced-" + i));
        }
    }

    @Test
    void evictionDoesNotRemoveReplacementStatistics() {
        SlowQueryReport report = new SlowQueryReport();
        report.setMaxQueries(1);
        QueryStats original = new QueryStats("old");
        original.add(1, 100);
        QueryStats recent = new QueryStats("recent");
        recent.add(1, 200);
        QueryStats replacement = new QueryStats("old");
        replacement.add(1, 300);

        ConcurrentHashMap<String, QueryStats> stats = new ConcurrentHashMap<String, QueryStats>() {
            private static final long serialVersionUID = 1L;

            @Override
            public Collection<QueryStats> values() {
                // Eviction sees the old entries, but another borrower has
                // replaced the oldest one by the time removal starts.
                Collection<QueryStats> entries = new ArrayList<>(super.values());
                Assertions.assertSame(original, remove("old"));
                Assertions.assertNull(putIfAbsent("old", replacement));
                return entries;
            }
        };
        stats.put("old", original);
        stats.put("recent", recent);

        report.removeOldest(stats);

        Assertions.assertSame(replacement, stats.get("old"));
        Assertions.assertFalse(stats.containsKey("recent"));
        Assertions.assertEquals(1, stats.size());
    }

    @Test
    void evictionRemovesTheLeastRecentlyInvokedQueries() {
        SlowQueryReport report = new SlowQueryReport();
        report.setMaxQueries(2);
        ConcurrentHashMap<String, QueryStats> stats = new ConcurrentHashMap<>();
        QueryStats oldStats = new QueryStats("old");
        oldStats.add(1, 1000);
        QueryStats recentStats = new QueryStats("recent");
        recentStats.add(1, 2000);
        QueryStats neverUsed = new QueryStats("never-used");
        stats.put("old", oldStats);
        stats.put("recent", recentStats);
        stats.put("never-used", neverUsed);

        report.removeOldest(stats);

        Assertions.assertEquals(2, stats.size(), "down to the configured maximum");
        Assertions.assertTrue(stats.containsKey("never-used"),
                "a query that was never invoked counts as the newest of all");
        Assertions.assertTrue(stats.containsKey("recent"), "the more recent one survives");
        Assertions.assertFalse(stats.containsKey("old"), "the least recent one is evicted");
    }

    /*
     * The eviction path as the borrowers actually use it: the statistics
     * collector of a running pool, hammered with distinct SQL from several
     * threads at a tiny capacity so that evictions overlap constantly. The
     * statistics are the pool's own, taken from the interceptor chain of a
     * borrowed connection.
     */
    @Test
    void concurrentEvictionNeverThrowsOutOfTheStatisticsCollector()
            throws Exception {
        DataSource ds = newDataSource();
        ds.getPoolProperties().setJdbcInterceptors(
                "org.apache.tomcat.jdbc.pool.interceptor.SlowQueryReport"
                        + "(maxQueries=16)");
        ds.createPool();
        String poolName = ds.getPoolProperties().getPoolName();

        int threads = 48;
        int perThread = 1000;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CopyOnWriteArrayList<Throwable> failures = new CopyOnWriteArrayList<>();
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        SlowQueryReport report;
        try (Connection c = ds.getConnection()) {
            report = interceptorOf(c, SlowQueryReport.class);
            Assertions.assertNotNull(report, "the interceptor must be in the chain");
            for (int t = 0; t < threads; t++) {
                int id = t;
                pool.execute(() -> {
                    ready.countDown();
                    try {
                        start.await();
                        for (int i = 0; i < perThread; i++) {
                            report.getQueryStats("SELECT 1 /* " + id + '-' + i
                                    + " */");
                        }
                    } catch (Throwable e) {
                        failures.add(e);
                    }
                });
            }
            ready.await();
            start.countDown();
            pool.shutdown();
            Assertions.assertTrue(pool.awaitTermination(AWAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS),
                    "the borrowers must not wedge each other");
        } finally {
            pool.shutdownNow();
        }

        if (!failures.isEmpty()) {
            Throwable first = failures.get(0);
            throw new AssertionError("collecting query statistics must never "
                    + "fail the caller, " + failures.size() + " thread(s) "
                    + "failed, first: " + first, first);
        }
        int size = SlowQueryReport.getPoolStats(poolName).size();
        // Eviction can only do as much work as its own snapshot allows, so a
        // burst of concurrent inserts may leave the map over capacity, and two
        // evictions that both see one entry too many may take it below. What
        // has to hold is that the map neither runs away nor is drained; the
        // margins below are comfortably wide rather than derived limits.
        Assertions.assertTrue(size <= 16 + threads,
                "the map must stay near its configured capacity, was " + size);
        Assertions.assertTrue(size > 0, "the map must still hold statistics, was " + size);
    }

    /*
     * Prepared-but-never-executed statements are ordinary users of a
     * statistics slot: the statement cache throws them out un-executed and
     * applications prepare literals and discard them. They must therefore
     * age like any other entry. Because preparation used to leave
     * lastInvocation at zero - which the comparator treats as the newest
     * possible invocation - it was picked for eviction last, so a churn of
     * distinct prepared SQL pushed the real, executed queries out of the
     * report instead of itself.
     */
    @Test
    void prepareOnlyChurnDoesNotEvictTheExecutedQueries() throws Exception {
        DataSource ds = newDataSource();
        ds.getPoolProperties().setJdbcInterceptors(
                "org.apache.tomcat.jdbc.pool.interceptor.SlowQueryReport"
                        + "(maxQueries=5)");
        ds.createPool();
        String poolName = ds.getPoolProperties().getPoolName();

        int prepared = 20;
        int executed = 5;
        try (Connection c = ds.getConnection()) {
            for (int i = 0; i < prepared; i++) {
                try (@SuppressWarnings("unused") PreparedStatement ps = c.prepareStatement(
                        "SELECT 1 /* prepare-only " + i + " */")) {
                    // never executed, the statement is simply discarded
                }
            }
            ConcurrentHashMap<String,QueryStats> stats =
                    SlowQueryReport.getPoolStats(poolName);
            Assertions.assertTrue(stats.keySet().stream()
                            .anyMatch(sql -> sql.contains("prepare-only")),
                    "the prepared statements must have been registered");

            // The two phases are ordered by real time, and the timestamps
            // are millisecond-resolution, so the executed queries must start
            // measurably after the last preparation for the eviction order
            // below to be strict rather than decided by a comparator tie.
            // Wait for the clock to pass the deadline rather than trusting a
            // fixed sleep: every preparation timestamp was taken before it.
            long prepareDeadline = System.currentTimeMillis();
            while (System.currentTimeMillis() <= prepareDeadline) {
                Thread.sleep(1);
            }

            for (int i = 0; i < executed; i++) {
                try (Statement st = c.createStatement()) {
                    st.execute("SELECT 1 /* executed " + i + " */");
                }
            }
        }

        ConcurrentHashMap<String,QueryStats> stats =
                SlowQueryReport.getPoolStats(poolName);
        for (int i = 0; i < executed; i++) {
            Assertions.assertTrue(
                    stats.containsKey("SELECT 1 /* executed " + i + " */"),
                    "an executed query must outlive a churn of prepared-only "
                            + "statements, but SELECT 1 /* executed " + i
                            + " */ was evicted; the map held " + stats.keySet());
        }
        Assertions.assertTrue(
                stats.keySet().stream().noneMatch(sql -> sql.contains("prepare-only")),
                "prepared-only entries are the oldest activity in the map and "
                        + "must be evicted first, but the map held "
                        + stats.keySet());
    }

    /*
     * Preparation is activity on the entry, so it must be what the entry is
     * aged by: the last invocation time the eviction orders on has to
     * reflect it, and the statistics the reporting MBean publishes have to
     * show it.
     */
    @Test
    void preparingAQueryUpdatesItsLastInvocationTime() throws Exception {
        QueryStats stats = new QueryStats("SELECT 1 /* prepared only */");
        long before = System.currentTimeMillis();
        stats.prepare(3);
        long after = System.currentTimeMillis();

        CompositeType type = new CompositeType("QueryStats", "QueryStats",
                QueryStats.getFieldNames(), QueryStats.getFieldDescriptions(),
                QueryStats.getFieldTypes());
        CompositeData data = stats.getCompositeData(type);
        long lastInvocation = ((Number) data.get("lastInvocation")).longValue();

        Assertions.assertTrue(lastInvocation >= before && lastInvocation <= after,
                "preparing a query must record when it happened, was "
                        + lastInvocation);
    }

    /*
     * A statement prepared and never executed holds a live statistics
     * entry whose execution timings were never booked, so they are still
     * at their initial sentinels. The published views must not hand those
     * sentinels out as measurements.
     */
    @Test
    void aPreparedButNeverExecutedQueryPublishesNoSentinelTimings() throws Exception {
        QueryStats stats = new QueryStats("SELECT 1 /* prepared, never executed */");
        stats.prepare(3);

        CompositeType type = new CompositeType("QueryStats", "QueryStats",
                QueryStats.getFieldNames(), QueryStats.getFieldDescriptions(),
                QueryStats.getFieldTypes());
        CompositeData data = stats.getCompositeData(type);
        Assertions.assertEquals(0L, ((Number) data.get("maxInvocationTime")).longValue(),
                "the published maximum duration of an entry without executions must read as none, "
                        + "not as the sentinel of the running maximum");
        Assertions.assertEquals(0L, ((Number) data.get("minInvocationTime")).longValue(),
                "the published minimum duration of an entry without executions must read as none, "
                        + "not as the sentinel of the running minimum");

        String rendered = stats.toString();
        Assertions.assertFalse(rendered.contains("NaN"),
                "the rendered statistics of an entry without executions must not divide by zero: " + rendered);
        Assertions.assertFalse(rendered.contains(String.valueOf(Long.MIN_VALUE)),
                "the rendered statistics must not carry the sentinel maximum as a duration: " + rendered);
        Assertions.assertFalse(rendered.contains(String.valueOf(Long.MAX_VALUE)),
                "the rendered statistics must not carry the sentinel minimum as a duration: " + rendered);

        // The first execution replaces the zero reading with the booking
        stats.add(42, System.currentTimeMillis());
        data = stats.getCompositeData(type);
        Assertions.assertEquals(42L, ((Number) data.get("maxInvocationTime")).longValue(),
                "the first execution must publish the booked time");
        Assertions.assertEquals(42L, ((Number) data.get("minInvocationTime")).longValue(),
                "the first execution must publish the booked time");
    }

    @Test
    void theCompositeSchemaAccessorsReturnCopies() {
        String[] names = SlowQueryReport.QueryStats.getFieldNames();
        names[0] = "mutated";
        Assertions.assertNotEquals("mutated", SlowQueryReport.QueryStats.getFieldNames()[0],
                "mutating the returned field names must not change the JMX schema");

        String[] descriptions = SlowQueryReport.QueryStats.getFieldDescriptions();
        descriptions[0] = "mutated";
        Assertions.assertNotEquals("mutated", SlowQueryReport.QueryStats.getFieldDescriptions()[0],
                "mutating the returned field descriptions must not change the JMX schema");

        javax.management.openmbean.OpenType<?>[] types = SlowQueryReport.QueryStats.getFieldTypes();
        types[0] = null;
        Assertions.assertNotNull(SlowQueryReport.QueryStats.getFieldTypes()[0],
                "mutating the returned field types must not change the JMX schema");
    }
}
