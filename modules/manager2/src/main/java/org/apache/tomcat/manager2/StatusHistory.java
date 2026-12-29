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
package org.apache.tomcat.manager2;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;

import org.apache.tomcat.util.ExceptionUtils;


/**
 * A rolling, in-memory history of status samples, collected at a fixed tick interval by a background task and served by
 * {@code GET /api/status/history}. The history holds the samples of the last {@code windowMs} milliseconds (the default
 * of 10 minutes at a 2 second tick is 300 samples) and drives the charts of the Dashboard, which therefore always show
 * the last {@code windowMs} of server activity regardless of when the page was opened.
 * <p>
 * Each sample aggregates the values the Dashboard displays: JVM heap usage, busy threads and cumulative
 * request/error/byte counters summed over all connectors, plus the active session count of all deployed applications.
 * The per-second rates (requests/s, errors/s, bytes/s) are derived from the difference to the previous sample at
 * collection time, so consumers do not need to keep their own baseline. The rates of the very first sample are
 * {@code null} because there is no baseline yet.
 * <p>
 * Samples are immutable once recorded. The recording thread is the scheduled collection task; readers are the API
 * servlet threads. Synchronizing the two operations is sufficient for safe publication.
 */
public final class StatusHistory {


    /**
     * The default collection period in milliseconds (2 seconds).
     */
    public static final long DEFAULT_TICK_MS = 2000;


    /**
     * The default collection window in milliseconds (10 minutes).
     */
    public static final long DEFAULT_WINDOW_MS = 10 * 60 * 1000;


    /**
     * For how long a pool has to be without a free thread, in milliseconds, before that is a problem and not only a
     * moment with many requests.
     */
    private static final long BUSY_MS = 10000;


    private final long tickMs;

    private final long windowMs;

    private final Deque<Sample> samples = new ArrayDeque<>();

    /**
     * The thread pools without a free thread in the last sample, by the pool.
     */
    private Map<Object, BusyPool> busyPools = Map.of();

    private long previousTs = -1;

    private long previousCount;

    private long previousErrors;

    private long previousBytesSent;

    private long previousBytesReceived;


    /**
     * Create a new history.
     *
     * @param tickMs   the collection period in milliseconds
     * @param windowMs the window of history to keep in milliseconds (must be at least one tick)
     */
    public StatusHistory(long tickMs, long windowMs) {
        this.tickMs = tickMs;
        this.windowMs = windowMs;
    }


    /**
     * One collection: take a snapshot and record it. Whatever goes wrong on the way stays here, an {@code Error} as
     * much as an exception: the collection is a task that is run again and again, and one run that ends with
     * anything thrown is the last one. The samples then stop, and what was collected until then is served as if it
     * were the present.
     *
     * @param snapshot gives the snapshot to record
     *
     * @return what went wrong, to be logged, or {@code null} when the sample was recorded
     */
    Throwable collect(Callable<Map<String, Object>> snapshot) {
        try {
            record(snapshot.call());
            return null;
        } catch (Throwable t) {
            // What no program can go on after is handed on
            ExceptionUtils.handleThrowable(t);
            return t;
        }
    }


    /**
     * Record a new sample from the given snapshot (the result of {@link StatusSnapshot#snapshot}). This method is
     * called by the scheduled collection task and must not be called concurrently with itself.
     *
     * @param snap the snapshot of the current runtime state
     */
    public synchronized void record(Map<String, Object> snap) {

        long ts = asLong(snap.get("ts"));

        long heapUsed = 0;
        long heapCommitted = 0;
        long heapMax = 0;
        if (snap.get("jvm") instanceof Map<?, ?> jvm && jvm.get("memory") instanceof Map<?, ?> memory) {
            heapUsed = asLong(memory.get("used"));
            heapCommitted = asLong(memory.get("committed"));
            heapMax = asLong(memory.get("max"));
        }

        // The threads of the connectors, as far as they can be counted: a pool that several connectors share is
        // counted once, and a connector that cannot give a figure (virtual threads, a stopped connector) adds none.
        long threadsBusy = 0;
        long threadsMax = 0;
        boolean threadsCounted = false;
        Set<Object> pools = new HashSet<>();
        Map<Object, BusyPool> busy = new LinkedHashMap<>();
        long count = 0;
        long errors = 0;
        long bytesSent = 0;
        long bytesReceived = 0;
        if (snap.get("connectors") instanceof List<?> connectors) {
            for (Object connectorObj : connectors) {
                Map<String, Object> connector = asMap(connectorObj);
                if (connector == null) {
                    continue;
                }
                if (connector.get("threads") instanceof Map<?, ?> threads) {
                    if (threads.get("pool") == null || pools.add(threads.get("pool"))) {
                        threadsMax += asLong(threads.get("max"));
                        threadsBusy += asLong(threads.get("busy"));
                        threadsCounted = threadsCounted || threads.get("busy") != null;
                    }
                    long max = asLong(threads.get("max"));
                    if (max > 0 && asLong(threads.get("busy")) >= max) {
                        Object pool = threads.get("pool") != null ? threads.get("pool") : connector.get("name");
                        BusyPool before = busyPools.get(pool);
                        busy.computeIfAbsent(pool, p -> new BusyPool(max, before != null ? before.since : ts,
                                new ArrayList<>())).connectors.add(String.valueOf(connector.get("name")));
                    }
                }
                if (connector.get("requests") instanceof Map<?, ?> requests) {
                    count += asLong(requests.get("count"));
                    errors += asLong(requests.get("errors"));
                    bytesSent += asLong(requests.get("bytesSent"));
                    bytesReceived += asLong(requests.get("bytesReceived"));
                }
            }
        }

        busyPools = busy;

        long sessions = 0;
        if (snap.get("apps") instanceof List<?> appList) {
            for (Object app : appList) {
                Map<String, Object> appMap = asMap(app);
                if (appMap != null) {
                    sessions += asLong(appMap.get("activeSessions"));
                }
            }
        }

        Double rps = null;
        Double eps = null;
        Double bpsSent = null;
        Double bpsRecv = null;
        // A rate is what happened between two samples over the time between them, and that time has to be about
        // what the collection takes. Two samples a millisecond or two apart (the collection catching up after the
        // JVM stood still) put what happened in between over almost no time: twenty requests were ten thousand a
        // second, one point that flattened a chart for as long as it was in the window. Such a sample gets no rate,
        // and the one after it is measured from the last regular one, so that nothing is left out. Samples that
        // are much further apart than the collection period are not next to each other, and give no rate either.
        boolean tooClose = false;
        if (previousTs > 0) {
            double dt = (ts - previousTs) / 1000.0;
            double tick = tickMs / 1000.0;
            tooClose = dt < tick / 4;
            if (!tooClose && dt <= Math.max(30, 3 * tick)) {
                rps = Math.max(0, (count - previousCount) / dt);
                eps = Math.max(0, (errors - previousErrors) / dt);
                bpsSent = Math.max(0, (bytesSent - previousBytesSent) / dt);
                bpsRecv = Math.max(0, (bytesReceived - previousBytesReceived) / dt);
            }
        }

        Map<String, Object> json = new LinkedHashMap<>();
        json.put("ts", Long.valueOf(ts));
        json.put("heapUsed", Long.valueOf(heapUsed));
        json.put("heapCommitted", Long.valueOf(heapCommitted));
        json.put("heapMax", Long.valueOf(heapMax));
        json.put("threadsBusy", threadsCounted ? Long.valueOf(threadsBusy) : null);
        json.put("threadsMax", threadsCounted ? Long.valueOf(threadsMax) : null);
        json.put("sessions", Long.valueOf(sessions));
        json.put("rps", rps);
        json.put("eps", eps);
        json.put("bpsSent", bpsSent);
        json.put("bpsRecv", bpsRecv);

        samples.addLast(new Sample(ts, json));
        long cutoff = ts - windowMs;
        while (!samples.isEmpty() && samples.peekFirst().ts < cutoff) {
            samples.removeFirst();
        }

        if (!tooClose) {
            previousTs = ts;
            previousCount = count;
            previousErrors = errors;
            previousBytesSent = bytesSent;
            previousBytesReceived = bytesReceived;
        }
    }


    /**
     * The pools of threads that have had no free thread for at least ten seconds: new requests have to wait.
     *
     * @return for each of them the names of its {@code connectors} and how many threads it can have ({@code max})
     */
    synchronized List<Map<String, Object>> busyPools() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (BusyPool pool : busyPools.values()) {
            if (samples.peekLast().ts - pool.since >= BUSY_MS) {
                Map<String, Object> json = new LinkedHashMap<>();
                json.put("connectors", List.copyOf(pool.connectors));
                json.put("max", Long.valueOf(pool.max));
                result.add(json);
            }
        }
        return result;
    }


    /**
     * Build the JSON of the samples for {@code GET /api/status/history}: the configuration ({@code windowMs},
     * {@code tickMs}) and the samples of the current window (oldest first).
     *
     * @return the payload
     */
    public Map<String, Object> payload() {
        return payload(0);
    }


    /**
     * The history for a client that has part of it: the samples that are newer than the last one it has. A page that
     * is open asks every collection period, and was sent the whole window every time (some sixty kilobytes every two
     * seconds, to show one sample more).
     *
     * @param since the time of the last sample that the client has, or 0 for all samples of the window
     *
     * @return the settings of the history and the samples
     */
    public synchronized Map<String, Object> payload(long since) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("windowMs", Long.valueOf(windowMs));
        result.put("tickMs", Long.valueOf(tickMs));
        List<Map<String, Object>> json = new ArrayList<>();
        for (Sample sample : samples) {
            if (sample.ts > since) {
                json.add(sample.json);
            }
        }
        result.put("samples", json);
        return result;
    }


    /**
     * A pool of threads that has no free thread.
     *
     * @param max        how many threads it can have
     * @param since      the time of the first sample in a row that found it so
     * @param connectors the names of the connectors that use it
     */
    private record BusyPool(long max, long since, List<String> connectors) {
    }


    /**
     * A single recorded sample.
     */
    private static final class Sample {

        private final long ts;

        private final Map<String, Object> json;

        private Sample(long ts, Map<String, Object> json) {
            this.ts = ts;
            this.json = json;
        }
    }


    private static long asLong(Object value) {
        if (value instanceof Number n) {
            return n.longValue();
        }
        return 0;
    }


    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        return null;
    }
}
