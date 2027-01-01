/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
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
package org.apache.tomcat.manager2;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.management.Attribute;
import javax.management.AttributeList;
import javax.management.AttributeNotFoundException;
import javax.management.DynamicMBean;
import javax.management.MBeanInfo;
import javax.management.MBeanServer;
import javax.management.MBeanServerFactory;
import javax.management.ObjectName;

import org.junit.Assert;
import org.junit.Test;

import org.apache.coyote.RequestGroupInfo;
import org.apache.tomcat.util.modeler.Registry;

/**
 * The status snapshot while the things it reports come and go.
 */
public class TestStatusSnapshot {

    /*
     * A request processor as the workers table reads it: by the attribute names that Tomcat registers it with.
     */
    private static final class BusyProcessor implements DynamicMBean {

        private static final Map<String, Object> VALUES = Map.of("stage",
                Integer.valueOf(org.apache.coyote.Constants.STAGE_SERVICE), "requestProcessingTime", Long.valueOf(12),
                "requestBytesSent", Long.valueOf(0), "requestBytesReceived", Long.valueOf(0), "remoteAddrForwarded",
                "203.0.113.9", "remoteAddr", "203.0.113.9", "virtualHost", "localhost", "method", "GET", "currentUri",
                "/slow", "protocol", "HTTP/1.1");

        @Override
        public Object getAttribute(String attribute) throws AttributeNotFoundException {
            if ("currentQueryString".equals(attribute)) {
                return null;
            }
            Object value = VALUES.get(attribute);
            if (value == null) {
                throw new AttributeNotFoundException(attribute);
            }
            return value;
        }

        @Override
        public void setAttribute(Attribute attribute) throws AttributeNotFoundException {
            throw new AttributeNotFoundException(attribute.getName());
        }

        @Override
        public AttributeList getAttributes(String[] attributes) {
            return new AttributeList();
        }

        @Override
        public AttributeList setAttributes(AttributeList attributes) {
            return new AttributeList();
        }

        @Override
        public Object invoke(String actionName, Object[] params, String[] signature) {
            return null;
        }

        @Override
        public MBeanInfo getMBeanInfo() {
            return new MBeanInfo(BusyProcessor.class.getName(), "A request processor of the test", null, null, null,
                    null);
        }
    }


    /*
     * The memory of the machine comes from two places: the JVM (total and free) and, for the memory that is really
     * available, the file /proc/meminfo. Under a memory limit, as in a container, the JVM reports the limit and the
     * file still reports the machine: 48 GiB available of a total of 2 GiB, which the page showed as a negative
     * amount of memory in use.
     */
    @Test
    public void testAvailableMemoryIsOfTheSameMemoryAsTheTotal() {
        long gib = 1024L * 1024 * 1024;
        List<String> machine = List.of("MemTotal:       67108864 kB", "MemFree:         1048576 kB",
                "MemAvailable:   50331648 kB", "Buffers:           10240 kB");

        // No limit: the JVM and the file speak of the same memory.
        Assert.assertEquals(Long.valueOf(48 * gib), StatusSnapshot.memAvailable(machine, 64 * gib));
        // A limit of 2 GiB: the figure of the machine is not the one of the container.
        Assert.assertNull(StatusSnapshot.memAvailable(machine, 2 * gib));
        // A file that is made to fit the container (lxcfs) is taken again.
        Assert.assertEquals(Long.valueOf(gib), StatusSnapshot.memAvailable(
                List.of("MemTotal:        2097152 kB", "MemAvailable:    1048576 kB"), 2 * gib));

        // A file without the figure (an old kernel), or with something else in its place.
        Assert.assertNull(StatusSnapshot.memAvailable(List.of("MemTotal:       67108864 kB"), 64 * gib));
        Assert.assertNull(StatusSnapshot.memAvailable(List.of("MemTotal: 67108864 kB", "MemAvailable: lots"), 64 * gib));
        Assert.assertNull(StatusSnapshot.memAvailable(List.of(), 64 * gib));
    }


    /*
     * The Dashboard shows the busy threads of the server of its maximum, summed over the connectors. Two connectors
     * that are given the same pool each reported the threads of that pool, so they were counted twice, with a
     * maximum of minus two; a connector on virtual threads, which has no pool to count, was counted as zero of 200.
     */
    @Test
    public void testThreadsOfASharedPoolAreCountedOnce() {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("ts", Long.valueOf(1000));
        snapshot.put("connectors", List.of(connector("a", "pool-1", 37, 5), connector("b", "pool-1", 37, 5),
                connector("c", "pool-2", 200, 1), connector("virtual", "pool-3", null, null),
                connector("stopped", null, null, null)));
        StatusHistory history = new StatusHistory(1000, 60000);
        history.record(snapshot);
        Map<String, Object> sample = lastSample(history);
        Assert.assertEquals(Long.valueOf(6), sample.get("threadsBusy"));
        Assert.assertEquals(Long.valueOf(237), sample.get("threadsMax"));

        // When no connector can count its threads, there is no figure, which is not the same as none busy.
        snapshot.put("ts", Long.valueOf(2000));
        snapshot.put("connectors", List.of(connector("virtual", "pool-3", null, null)));
        history.record(snapshot);
        sample = lastSample(history);
        Assert.assertNull(sample.get("threadsBusy"));
        Assert.assertNull(sample.get("threadsMax"));
    }


    /*
     * A rate is what happened between two samples over the time between them. After a pause of the JVM the
     * collection catches up, and two samples are a millisecond or two apart: twenty requests that ended in between
     * were shown as ten thousand a second, one point that flattened the chart for the ten minutes it stayed in the
     * window. And with a collection period of half a minute or more no rate was computed at all.
     */
    @Test
    public void testRatesOfSamplesThatAreTooCloseOrFarApart() {
        StatusHistory history = new StatusHistory(1000, 60000);
        history.record(requests(10000, 100));
        history.record(requests(11000, 150));
        Assert.assertEquals(Double.valueOf(50), lastSample(history).get("rps"));

        // Two milliseconds later: no rate for that
        history.record(requests(11002, 170));
        Assert.assertNull(lastSample(history).get("rps"));
        // The next regular sample has what happened since the last regular one: 30 requests in a second
        history.record(requests(12000, 180));
        Assert.assertEquals(Double.valueOf(30), lastSample(history).get("rps"));

        // A page that has the samples up to one of them is given the ones after it
        Assert.assertEquals(4, ((List<?>) history.payload().get("samples")).size());
        Assert.assertEquals(4, ((List<?>) history.payload(0).get("samples")).size());
        Assert.assertEquals(2, ((List<?>) history.payload(11000).get("samples")).size());
        Assert.assertEquals(0, ((List<?>) history.payload(12000).get("samples")).size());
        Assert.assertEquals(Long.valueOf(60000), history.payload(12000).get("windowMs"));

        // A collection once a minute
        StatusHistory slow = new StatusHistory(60000, 3600000);
        slow.record(requests(60000, 0));
        slow.record(requests(120000, 600));
        Assert.assertEquals(Double.valueOf(10), lastSample(slow).get("rps"));
        // Samples that are not next to each other (the collection stood still for ten minutes) give no rate
        slow.record(requests(720000, 6600));
        Assert.assertNull(lastSample(slow).get("rps"));
    }


    /*
     * All threads of a connector busy at one moment is a moment with many requests. For ten seconds it is a problem:
     * new requests have to wait.
     */
    @Test
    public void testPoolsWithoutAFreeThread() {
        StatusHistory history = new StatusHistory(1000, 60000);
        Assert.assertEquals(List.of(), history.busyPools());
        history.record(threads(1000, connector("a", "pool-1", 5, 5), connector("b", "pool-1", 5, 5),
                connector("free", "pool-2", 200, 199), connector("virtual", null, null, null)));
        Assert.assertEquals(List.of(), history.busyPools());
        history.record(threads(10999, connector("a", "pool-1", 5, 5), connector("b", "pool-1", 5, 5)));
        Assert.assertEquals(List.of(), history.busyPools());
        // The two connectors that share the pool are one problem
        history.record(threads(11000, connector("a", "pool-1", 5, 5), connector("b", "pool-1", 5, 5)));
        Assert.assertEquals(List.of(Map.of("connectors", List.of("a", "b"), "max", Long.valueOf(5))),
                history.busyPools());

        // One free thread, and the time begins again
        history.record(threads(12000, connector("a", "pool-1", 5, 4), connector("b", "pool-1", 5, 4)));
        Assert.assertEquals(List.of(), history.busyPools());
        history.record(threads(13000, connector("a", "pool-1", 5, 5)));
        history.record(threads(22999, connector("a", "pool-1", 5, 5)));
        Assert.assertEquals(List.of(), history.busyPools());
        // A connector that is not said to have a pool stands for its own
        history.record(threads(30000, connector("own", null, 3, 3)));
        history.record(threads(40000, connector("own", null, 3, 3)));
        Assert.assertEquals(List.of(Map.of("connectors", List.of("own"), "max", Long.valueOf(3))),
                history.busyPools());
    }


    private static Map<String, Object> threads(long ts, Object... connectors) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("ts", Long.valueOf(ts));
        snapshot.put("connectors", List.of(connectors));
        return snapshot;
    }


    /*
     * A heap is almost full when nine tenths of it are still in use after a garbage collection.
     */
    @Test
    public void testMemoryThatIsAlmostFull() {
        Assert.assertNull(Health.memory(899, 1000));
        Map<String, Object> problem = Health.memory(900, 1000);
        Assert.assertEquals(Map.of("type", "memory", "used", Long.valueOf(900), "max", Long.valueOf(1000)), problem);
        // A heap without a limit
        Assert.assertNull(Health.memory(900, -1));
        Assert.assertNull(Health.memory(0, 0));
    }


    /*
     * A certificate ends soon in its last 30 days, and one that is for a short time in the last quarter of it.
     */
    @Test
    public void testValidityOfACertificate() {
        long day = 24 * 60 * 60 * 1000L;
        Assert.assertEquals(TlsConnectors.Validity.VALID, TlsConnectors.validity(0, 365 * day, 335 * day));
        Assert.assertEquals(TlsConnectors.Validity.ENDS_SOON, TlsConnectors.validity(0, 365 * day, 335 * day + 1));
        Assert.assertEquals(TlsConnectors.Validity.VALID, TlsConnectors.validity(0, 40 * day, 30 * day));
        Assert.assertEquals(TlsConnectors.Validity.ENDS_SOON, TlsConnectors.validity(0, 40 * day, 30 * day + 1));
        Assert.assertEquals(TlsConnectors.Validity.ENDS_SOON, TlsConnectors.validity(0, 40 * day, 40 * day));
        Assert.assertEquals(TlsConnectors.Validity.EXPIRED, TlsConnectors.validity(0, 40 * day, 40 * day + 1));
        Assert.assertEquals(TlsConnectors.Validity.NOT_YET, TlsConnectors.validity(day, 40 * day, day - 1));
    }


    private static Map<String, Object> requests(long ts, long count) {
        Map<String, Object> requests = new LinkedHashMap<>();
        requests.put("count", Long.valueOf(count));
        requests.put("errors", Long.valueOf(0));
        requests.put("bytesSent", Long.valueOf(0));
        requests.put("bytesReceived", Long.valueOf(0));
        Map<String, Object> connector = new LinkedHashMap<>();
        connector.put("name", "one");
        connector.put("requests", requests);
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("ts", Long.valueOf(ts));
        snapshot.put("connectors", List.of(connector));
        return snapshot;
    }


    private static Map<String, Object> connector(String name, String pool, Integer max, Integer busy) {
        Map<String, Object> threads = new LinkedHashMap<>();
        threads.put("max", max);
        threads.put("current", busy);
        threads.put("busy", busy);
        threads.put("pool", pool);
        Map<String, Object> connector = new LinkedHashMap<>();
        connector.put("name", name);
        connector.put("threads", threads);
        return connector;
    }


    @SuppressWarnings("unchecked")
    private static Map<String, Object> lastSample(StatusHistory history) {
        List<Map<String, Object>> samples = (List<Map<String, Object>>) history.payload().get("samples");
        return samples.get(samples.size() - 1);
    }


    /*
     * A busy connector registers and removes request processors all the time, on the threads that serve the
     * requests, and JMX tells the status servlet about each of them on that thread. The servlet keeps their names in
     * a list that it walked without locking it, and read ten attributes of each processor after it had found it
     * alive. A list that changed under the walk, or a processor that went away between two attributes, ended the
     * request with a server error: the workers table of the page stopped being updated just when the server was
     * busy.
     */
    @Test
    public void testWorkersWhileProcessorsComeAndGo() throws Exception {
        MBeanServer server = MBeanServerFactory.newMBeanServer();
        List<ObjectName> processors = Collections.synchronizedList(new ArrayList<>());
        ObjectName[] names = new ObjectName[300];
        for (int i = 0; i < names.length; i++) {
            names[i] = new ObjectName("Test:type=RequestProcessor,worker=\"test\",name=HttpRequest" + i);
            server.registerMBean(new BusyProcessor(), names[i]);
            processors.add(names[i]);
        }

        AtomicBoolean stop = new AtomicBoolean();
        List<Throwable> churnFailure = Collections.synchronizedList(new ArrayList<>());
        Thread churn = new Thread(() -> {
            try {
                for (int i = 0; !stop.get(); i++) {
                    ObjectName name = names[i % names.length];
                    processors.remove(name);
                    server.unregisterMBean(name);
                    server.registerMBean(new BusyProcessor(), name);
                    processors.add(name);
                }
            } catch (Throwable t) {
                churnFailure.add(t);
            }
        });
        churn.start();
        int rows = 0;
        try {
            long end = System.nanoTime() + 3_000_000_000L;
            while (System.nanoTime() < end) {
                List<Map<String, Object>> workers = StatusSnapshot.workers(server, processors);
                Assert.assertTrue(workers.size() <= names.length);
                for (Map<String, Object> worker : workers) {
                    // A row is whole or it is not there.
                    Assert.assertEquals("GET", worker.get("method"));
                    Assert.assertEquals("/slow", worker.get("uri"));
                }
                rows += workers.size();
            }
        } finally {
            stop.set(true);
            churn.join(10000);
        }
        Assert.assertEquals(List.of(), churnFailure);
        Assert.assertTrue(rows > 0);
    }


    /*
     * The samples of the charts are collected by a task that the server runs every two seconds, and a task like that
     * is not run again once a run has ended with something thrown. Exceptions were caught; an error (a class that
     * cannot be loaded, a stack that is used up) was not: the collection ended without a word, and the charts went
     * on showing the last ten minutes that had been collected.
     */
    @Test
    public void testCollectionGoesOnAfterAnError() {
        StatusHistory history = new StatusHistory(1000, 60000);
        Throwable failure = history.collect(() -> {
            throw new StackOverflowError("deep");
        });
        Assert.assertTrue(String.valueOf(failure), failure instanceof StackOverflowError);
        failure = history.collect(() -> {
            throw new NoClassDefFoundError("gone");
        });
        Assert.assertTrue(String.valueOf(failure), failure instanceof NoClassDefFoundError);
        failure = history.collect(() -> {
            throw new IllegalStateException("wrong");
        });
        Assert.assertTrue(String.valueOf(failure), failure instanceof IllegalStateException);
        Assert.assertEquals(0, ((List<?>) history.payload().get("samples")).size());

        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("ts", Long.valueOf(1000));
        snapshot.put("connectors", List.of());
        Assert.assertNull(history.collect(() -> snapshot));
        Assert.assertEquals(1, ((List<?>) history.payload().get("samples")).size());
    }


    /*
     * The requests of HTTP/2 are counted with the connector they came in on. They have counters of their own next
     * to those of the connector (the group "Upgrade=h2"), which were left out, as on the status page of the classic
     * manager: where browsers use HTTP/2, which is nearly every request of such a connector, the rates of the
     * Dashboard stayed near zero while the server was busy.
     */
    @Test
    public void testRequestsOfHttp2AreCounted() throws Exception {
        Registry registry = Registry.getRegistry(null);
        ObjectName http1 = new ObjectName("Manager2Test:type=GlobalRequestProcessor,name=\"http-test-1\"");
        ObjectName http2 = new ObjectName("Manager2Test:type=GlobalRequestProcessor,name=\"http-test-1\",Upgrade=h2");
        ObjectName other = new ObjectName("Manager2Test:type=GlobalRequestProcessor,name=\"http-test-2\"");
        List<ObjectName> names = List.of(http1, http2, other);
        try {
            registry.registerComponent(counters(10, 1, 1000, 2000, 300, 40), http1, null);
            registry.registerComponent(counters(250, 5, 7000, 90000, 4000, 15), http2, null);
            registry.registerComponent(counters(3, 0, 30, 30, 30, 30), other, null);

            Map<String, Object> requests =
                    StatusSnapshot.requestsOf(registry.getMBeanServer(), names, "\"http-test-1\"");
            Assert.assertEquals("{maxTime=40, processingTime=4300, count=260, errors=6, bytesReceived=8000, " +
                    "bytesSent=92000, http2=250}", String.valueOf(requests));

            // A connector without counters has none, and a group that has gone since it was listed adds nothing
            Assert.assertNull(StatusSnapshot.requestsOf(registry.getMBeanServer(), names, "\"http-test-3\""));
            registry.unregisterComponent(http2);
            requests = StatusSnapshot.requestsOf(registry.getMBeanServer(), names, "\"http-test-1\"");
            Assert.assertEquals(Long.valueOf(10), requests.get("count"));
            Assert.assertEquals(Long.valueOf(0), requests.get("http2"));
        } finally {
            for (ObjectName name : names) {
                registry.unregisterComponent(name);
            }
        }
    }


    private static RequestGroupInfo counters(int count, int errors, long received, long sent, long time, long max) {
        RequestGroupInfo group = new RequestGroupInfo();
        group.setRequestCount(count);
        group.setErrorCount(errors);
        group.setBytesReceived(received);
        group.setBytesSent(sent);
        group.setProcessingTime(time);
        group.setMaxTime(max);
        return group;
    }
}
