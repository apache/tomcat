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

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryUsage;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Executor;

import javax.management.AttributeNotFoundException;
import javax.management.InstanceNotFoundException;
import javax.management.JMException;
import javax.management.MBeanServer;
import javax.management.ObjectName;

import org.apache.catalina.Container;
import org.apache.catalina.Context;
import org.apache.catalina.Engine;
import org.apache.catalina.Host;
import org.apache.catalina.JmxEnabled;
import org.apache.catalina.Manager;
import org.apache.catalina.Service;
import org.apache.catalina.Wrapper;
import org.apache.catalina.connector.Connector;
import org.apache.tomcat.util.threads.ResizableExecutor;


/**
 * Collects runtime statistics from the platform and JMX MBeans and turns them into {@code Map}/{@code List} structures
 * that are JSON-serialized by {@link Json}. The MBean queries mirror the ones used by
 * {@link org.apache.catalina.manager.StatusTransformer}.
 */
public final class StatusSnapshot {


    /*
     * The CPU loads, the physical memory and the swap of the machine are only
     * exposed by the HotSpot specific MBean
     * com.sun.management.OperatingSystemMXBean (jdk.management module). It is
     * accessed reflectively rather than directly, for two reasons:
     * <ul>
     * <li>JVMs without the module (embedded JVMs, stripped runtime images)
     * are handled without any linkage error: the metrics are simply reported
     * as unavailable;</li>
     * <li>the same code backports cleanly to older Tomcat branches running on
     * older Java releases: each accessor names the methods newest first, with
     * the names of older releases as fallbacks (the getters for the total /
     * free physical memory and the swap space have existed since Java 6,
     * getProcessCpuLoad since Java 10, getCpuLoad since Java 14 where it
     * replaced getSystemCpuLoad).</li>
     * </ul>
     * A resolved method is null when neither name exists on the running JVM,
     * which the callers report as an unavailable metric.
     */

    private static final Class<?> SUN_OS_MXBEAN = findSunOsMxBean();

    private static final Method SUN_CPU_LOAD = sunMethod("getCpuLoad", "getSystemCpuLoad");
    private static final Method SUN_PROCESS_CPU_LOAD = sunMethod("getProcessCpuLoad");
    private static final Method SUN_PHYSICAL_TOTAL = sunMethod("getTotalMemorySize",
            "getTotalPhysicalMemorySize");
    private static final Method SUN_PHYSICAL_FREE = sunMethod("getFreeMemorySize", "getFreePhysicalMemorySize");
    private static final Method SUN_SWAP_TOTAL = sunMethod("getTotalSwapSpaceSize");
    private static final Method SUN_SWAP_FREE = sunMethod("getFreeSwapSpaceSize");


    /**
     * Build the compact live snapshot served by {@code GET /api/status}.
     *
     * @param mBeanServer   the MBean server
     * @param threadPools   ObjectNames of the connector thread pools
     * @param requestGroups ObjectNames of the request counters of the connectors (the caller keeps both lists up to
     *                          date as connectors come and go, so that a snapshot asks the MBean server for
     *                          attributes only: it searched the whole of it for the counters of each connector, at
     *                          every collection and every request)
     * @param host          the Host the API is installed in (may be null, in which case the application summary is
     *                          empty)
     * @param failures      knows which applications did not start
     *
     * @return the snapshot
     */
    public static Map<String, Object> snapshot(MBeanServer mBeanServer, List<ObjectName> threadPools,
            List<ObjectName> requestGroups, Host host, StartFailures failures) throws Exception {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ts", Long.valueOf(System.currentTimeMillis()));
        result.put("jvm", jvm());
        result.put("connectors", connectors(mBeanServer, threadPools, copyOf(requestGroups), listening(host)));
        result.put("apps", apps(host, failures));
        return result;
    }


    /**
     * Build the live per-socket (RequestProcessor) table served by {@code GET /api/status/workers}. The request that
     * asks for it is in it as well: without it the table of a server with nothing to do was empty, and looked broken.
     *
     * @param mBeanServer       the MBean server
     * @param requestProcessors ObjectNames of the request processors
     *
     * @return the worker table
     */
    public static List<Map<String, Object>> workers(MBeanServer mBeanServer, List<ObjectName> requestProcessors)
            throws Exception {
        List<Map<String, Object>> result = new ArrayList<>();
        for (ObjectName oname : copyOf(requestProcessors)) {
            Map<String, Object> worker = new LinkedHashMap<>();
            Integer stageValue;
            try {
                stageValue = (Integer) mBeanServer.getAttribute(oname, "stage");
            } catch (Exception e) {
                // Processor went away while we were reading it
                continue;
            }
            int stage = stageValue.intValue();
            String stageStr;
            boolean fullStatus = true;
            boolean showRequest = true;
            switch (stage) {
                case org.apache.coyote.Constants.STAGE_PARSE:
                case org.apache.coyote.Constants.STAGE_PREPARE:
                    stageStr = "P";
                    fullStatus = false;
                    break;
                case org.apache.coyote.Constants.STAGE_SERVICE:
                    stageStr = "S";
                    break;
                case org.apache.coyote.Constants.STAGE_ENDINPUT:
                case org.apache.coyote.Constants.STAGE_ENDOUTPUT:
                    stageStr = "F";
                    break;
                case org.apache.coyote.Constants.STAGE_ENDED:
                case org.apache.coyote.Constants.STAGE_NEW:
                    stageStr = "R";
                    fullStatus = false;
                    break;
                case org.apache.coyote.Constants.STAGE_KEEPALIVE:
                    stageStr = "K";
                    showRequest = false;
                    break;
                default:
                    stageStr = "?";
                    fullStatus = false;
            }
            worker.put("stage", stageStr);
            if (fullStatus && !details(mBeanServer, oname, showRequest, worker)) {
                // The processor went away while it was read: no row for it.
                continue;
            }
            result.add(worker);
        }
        return result;
    }


    /**
     * Read the details of one processor into its row.
     *
     * @return {@code false} if the processor went away on the way
     */
    private static boolean details(MBeanServer mBeanServer, ObjectName oname, boolean showRequest,
            Map<String, Object> worker) throws Exception {
        try {
            worker.put("time", number(mBeanServer.getAttribute(oname, "requestProcessingTime")));
            worker.put("bytesSent", showRequest ? number(mBeanServer.getAttribute(oname, "requestBytesSent")) : null);
            worker.put("bytesReceived",
                    showRequest ? number(mBeanServer.getAttribute(oname, "requestBytesReceived")) : null);
            worker.put("remoteAddrForwarded", string(mBeanServer.getAttribute(oname, "remoteAddrForwarded")));
            worker.put("remoteAddr", string(mBeanServer.getAttribute(oname, "remoteAddr")));
            worker.put("virtualHost", string(mBeanServer.getAttribute(oname, "virtualHost")));
            if (showRequest) {
                worker.put("method", string(mBeanServer.getAttribute(oname, "method")));
                worker.put("uri", string(mBeanServer.getAttribute(oname, "currentUri")));
                worker.put("queryString", string(mBeanServer.getAttribute(oname, "currentQueryString")));
                worker.put("protocol", string(mBeanServer.getAttribute(oname, "protocol")));
            }
            return true;
        } catch (InstanceNotFoundException e) {
            return false;
        }
    }


    /**
     * The names of a list as they are now. The lists of MBean names of the status servlet are changed by other
     * threads while a request reads them: JMX tells about a new and about a removed MBean on the thread that
     * registers it, and a busy connector registers and removes processors all the time. They are synchronized lists,
     * which have to be locked for a walk: without the lock the walk ends in an error as soon as the list changes
     * under it, and the workers table of the page stops being updated just when the server is busy.
     */
    private static List<ObjectName> copyOf(List<ObjectName> names) {
        synchronized (names) {
            return new ArrayList<>(names);
        }
    }


    /**
     * Build the instant CPU and memory snapshot served by {@code GET /api/status/system}. Unlike the compact live
     * snapshot this is not collected into the history; it is computed on demand, so the values reflect the moment of
     * the request.
     *
     * @return the snapshot
     */
    public static Map<String, Object> system() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ts", Long.valueOf(System.currentTimeMillis()));
        result.put("cpu", cpu());
        result.put("memory", memory());
        return result;
    }


    private static Map<String, Object> cpu() {
        Map<String, Object> result = new LinkedHashMap<>();

        java.lang.management.OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();
        result.put("availableProcessors", Integer.valueOf(os.getAvailableProcessors()));

        // The load average is not available on all platforms (negative = not available).
        double loadAverage = os.getSystemLoadAverage();
        result.put("loadAverage", loadAverage >= 0 ? Double.valueOf(loadAverage) : null);

        // The CPU loads are only exposed by the HotSpot specific MBean. They
        // are negative before the first monitoring interval completes.
        Number systemLoad = sunInvoke(SUN_CPU_LOAD, os);
        result.put("systemLoad", systemLoad != null && systemLoad.doubleValue() >= 0
                ? Double.valueOf(systemLoad.doubleValue()) : null);
        Number processLoad = sunInvoke(SUN_PROCESS_CPU_LOAD, os);
        result.put("processLoad", processLoad != null && processLoad.doubleValue() >= 0
                ? Double.valueOf(processLoad.doubleValue()) : null);

        java.lang.management.ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        result.put("threads", Integer.valueOf(threads.getThreadCount()));
        result.put("daemonThreads", Integer.valueOf(threads.getDaemonThreadCount()));
        result.put("peakThreads", Integer.valueOf(threads.getPeakThreadCount()));

        return result;
    }


    private static Map<String, Object> memory() {
        Map<String, Object> result = new LinkedHashMap<>();

        MemoryUsage heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        Map<String, Object> heapMap = new LinkedHashMap<>();
        heapMap.put("used", Long.valueOf(heap.getUsed()));
        heapMap.put("committed", Long.valueOf(heap.getCommitted()));
        heapMap.put("max", Long.valueOf(heap.getMax()));
        long afterCollection = Health.usedAfterCollection();
        heapMap.put("afterCollection", afterCollection > 0 ? Long.valueOf(afterCollection) : null);
        result.put("heap", heapMap);

        MemoryUsage nonHeap = ManagementFactory.getMemoryMXBean().getNonHeapMemoryUsage();
        Map<String, Object> nonHeapMap = new LinkedHashMap<>();
        nonHeapMap.put("used", Long.valueOf(nonHeap.getUsed()));
        nonHeapMap.put("committed", Long.valueOf(nonHeap.getCommitted()));
        result.put("nonHeap", nonHeapMap);

        // The physical memory and swap of the machine are only exposed by the
        // HotSpot specific MBean; the total and free physical memory are
        // completed with the MemAvailable figure of /proc/meminfo where that
        // file exists (see memAvailable()).
        java.lang.management.OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();
        Number physicalTotal = sunInvoke(SUN_PHYSICAL_TOTAL, os);
        Number physicalFree = sunInvoke(SUN_PHYSICAL_FREE, os);
        if (physicalTotal != null && physicalFree != null) {
            Map<String, Object> physical = new LinkedHashMap<>();
            physical.put("total", Long.valueOf(physicalTotal.longValue()));
            physical.put("free", Long.valueOf(physicalFree.longValue()));
            Long available = memAvailable(physicalTotal.longValue());
            if (available != null) {
                physical.put("available", available);
            }
            result.put("physical", physical);
        } else {
            result.put("physical", null);
        }

        Number swapTotal = sunInvoke(SUN_SWAP_TOTAL, os);
        Number swapFree = sunInvoke(SUN_SWAP_FREE, os);
        if (swapTotal != null && swapFree != null) {
            Map<String, Object> swap = new LinkedHashMap<>();
            swap.put("total", Long.valueOf(swapTotal.longValue()));
            swap.put("free", Long.valueOf(swapFree.longValue()));
            result.put("swap", swap);
        } else {
            result.put("swap", null);
        }

        result.put("pools", memoryPools());
        return result;
    }


    /*
     * The free memory of the MXBean is the "free" figure of the operating
     * system: on Linux it excludes the reclaimable page cache and the
     * reclaimable slab, so total minus free overstates what the machine
     * actually uses. The Linux kernel (since 3.14) exposes the better
     * estimate as MemAvailable in /proc/meminfo: the memory that new
     * applications can get without swapping, free plus the reclaimable part
     * of the caches. Where that file exists (and has that line), its figure
     * is reported as the "available" key of the physical memory; the
     * consumers can then show total minus available as the used figure.
     *
     * The two sources do not always speak of the same memory. Under a memory
     * limit (a container, a systemd unit) the MXBean reports the limit as the
     * total and the limit minus the usage as free, while the file still shows
     * the machine unless it is virtualised: a limit of 2 GiB on a machine with
     * 48 GiB available would give "available" 48 GiB of a total of 2 GiB, and a
     * negative "used". So the figure of the file is only taken when the file
     * speaks of the same total as the MXBean; otherwise the consumers fall
     * back to "free".
     */
    private static final Path MEMINFO_PATH = Path.of("/proc/meminfo");

    private static final String MEM_TOTAL_PREFIX = "MemTotal:";

    private static final String MEM_AVAILABLE_PREFIX = "MemAvailable:";

    private static Long memAvailable(long total) {
        try {
            return memAvailable(Files.readAllLines(MEMINFO_PATH, StandardCharsets.UTF_8), total);
        } catch (IOException | SecurityException e) {
            // No usable figure: report the metric as unavailable.
            return null;
        }
    }


    /**
     * The memory that is available according to the lines of {@code /proc/meminfo}, when they speak of the memory
     * that has the given total.
     *
     * @param meminfo the lines of the file
     * @param total   the total physical memory the MXBean reports, in bytes
     *
     * @return the available memory in bytes, or {@code null} when the file has no such figure or speaks of another
     *             memory
     */
    static Long memAvailable(List<String> meminfo, long total) {
        Long fileTotal = null;
        Long available = null;
        for (String line : meminfo) {
            if (line.startsWith(MEM_TOTAL_PREFIX)) {
                fileTotal = kiloBytes(line.substring(MEM_TOTAL_PREFIX.length()));
            } else if (line.startsWith(MEM_AVAILABLE_PREFIX)) {
                available = kiloBytes(line.substring(MEM_AVAILABLE_PREFIX.length()));
            }
        }
        if (fileTotal == null || available == null || available.longValue() > fileTotal.longValue()) {
            return null;
        }
        // The same memory: the totals agree, but for what a kernel may round.
        if (Math.abs(fileTotal.longValue() - total) > total / 64) {
            return null;
        }
        return available;
    }


    /**
     * The value of a line of {@code /proc/meminfo}, which the kernel writes in kB: {@code "   <n> kB"}.
     */
    private static Long kiloBytes(String value) {
        try {
            return Long.valueOf(Long.parseLong(value.strip().split("\\s+")[0]) * 1024L);
        } catch (IndexOutOfBoundsException | NumberFormatException e) {
            return null;
        }
    }


    /**
     * Build the detailed per-application state served by {@code GET /api/status/apps/{path}}.
     * <p>
     * Everything is read from the application itself and from what it holds: its own MBean, the MBean of its session
     * manager, and its servlets. Looked up by a name that is put together from the path, the session manager of the
     * root application was not found (its path is empty, its MBean says "/"), and an application that is one of
     * several versions was not found at all (its MBeans carry the version).
     *
     * @param mBeanServer the MBean server
     * @param context     the application
     *
     * @return the state, or {@code null} when the application is not registered with JMX
     */
    public static Map<String, Object> application(MBeanServer mBeanServer, Context context) throws Exception {
        ObjectName contextOn = context instanceof JmxEnabled registered ? registered.getObjectName() : null;
        if (contextOn == null) {
            return null;
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("name", context.getParent().getName() + context.getName());
        result.put("state", context.getStateName());
        try {
            result.put("startTime", mBeanServer.getAttribute(contextOn, "startTime"));
            result.put("startupTime", number(mBeanServer.getAttribute(contextOn, "startupTime")));
            result.put("tldScanTime", number(mBeanServer.getAttribute(contextOn, "tldScanTime")));
        } catch (JMException e) {
            // What stands in for an application that could not be deployed has a name and a state, and no times.
        }

        ObjectName managerOn = context.getManager() instanceof JmxEnabled registered ? registered.getObjectName() : null;
        if (managerOn != null) {
            Map<String, Object> manager = new LinkedHashMap<>();
            manager.put("activeSessions", number(mBeanServer.getAttribute(managerOn, "activeSessions")));
            manager.put("sessionCounter", number(mBeanServer.getAttribute(managerOn, "sessionCounter")));
            manager.put("maxActive", number(mBeanServer.getAttribute(managerOn, "maxActive")));
            manager.put("rejectedSessions", number(mBeanServer.getAttribute(managerOn, "rejectedSessions")));
            manager.put("expiredSessions", number(mBeanServer.getAttribute(managerOn, "expiredSessions")));
            manager.put("sessionMaxAliveTime", number(mBeanServer.getAttribute(managerOn, "sessionMaxAliveTime")));
            manager.put("sessionAverageAliveTime",
                    number(mBeanServer.getAttribute(managerOn, "sessionAverageAliveTime")));
            manager.put("processingTime", number(mBeanServer.getAttribute(managerOn, "processingTime")));
            result.put("manager", manager);
        }

        // The JSP monitors are registered under the name of the application as its own MBean has it, which is a
        // name the server made and not one of the request.
        Set<ObjectName> jspMonitorOns = mBeanServer.queryNames(new ObjectName(
                contextOn.getDomain() + ":type=JspMonitor,WebModule=" + contextOn.getKeyProperty("name") + ",*"), null);
        long jspCount = 0;
        long jspReloadCount = 0;
        for (ObjectName jspMonitorOn : jspMonitorOns) {
            jspCount += ((Integer) mBeanServer.getAttribute(jspMonitorOn, "jspCount")).intValue();
            jspReloadCount += ((Integer) mBeanServer.getAttribute(jspMonitorOn, "jspReloadCount")).intValue();
        }
        if (jspMonitorOns.size() > 0) {
            Map<String, Object> jsp = new LinkedHashMap<>();
            jsp.put("jspCount", Long.valueOf(jspCount));
            jsp.put("jspReloadCount", Long.valueOf(jspReloadCount));
            result.put("jsp", jsp);
        }

        List<Map<String, Object>> wrappers = new ArrayList<>();
        for (Container child : context.findChildren()) {
            ObjectName wrapperOn = child instanceof JmxEnabled registered ? registered.getObjectName() : null;
            if (!(child instanceof Wrapper servlet) || wrapperOn == null) {
                continue;
            }
            Map<String, Object> wrapper = new LinkedHashMap<>();
            wrapper.put("name", servlet.getName());
            String[] mappings = servlet.findMappings();
            if (mappings != null && mappings.length > 0) {
                wrapper.put("mappings", List.of(mappings));
            }
            try {
                wrapper.put("processingTime", number(mBeanServer.getAttribute(wrapperOn, "processingTime")));
                wrapper.put("maxTime", number(mBeanServer.getAttribute(wrapperOn, "maxTime")));
                wrapper.put("requestCount", number(mBeanServer.getAttribute(wrapperOn, "requestCount")));
                wrapper.put("errorCount", number(mBeanServer.getAttribute(wrapperOn, "errorCount")));
                wrapper.put("loadTime", number(mBeanServer.getAttribute(wrapperOn, "loadTime")));
                wrapper.put("classLoadTime", number(mBeanServer.getAttribute(wrapperOn, "classLoadTime")));
            } catch (InstanceNotFoundException e) {
                // The servlet was removed while it was read.
                continue;
            }
            wrappers.add(wrapper);
        }
        wrappers.sort((x, y) -> String.valueOf(x.get("name")).compareTo(String.valueOf(y.get("name"))));
        result.put("wrappers", wrappers);

        return result;
    }


    private static Map<String, Object> jvm() {
        Map<String, Object> result = new LinkedHashMap<>();

        MemoryUsage heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        Map<String, Object> memory = new LinkedHashMap<>();
        memory.put("used", Long.valueOf(heap.getUsed()));
        memory.put("committed", Long.valueOf(heap.getCommitted()));
        memory.put("max", Long.valueOf(heap.getMax()));
        result.put("memory", memory);
        result.put("nonHeapUsed", Long.valueOf(ManagementFactory.getMemoryMXBean().getNonHeapMemoryUsage().getUsed()));

        result.put("pools", memoryPools());
        return result;
    }


    private static List<Map<String, Object>> memoryPools() {
        Map<String, MemoryPoolMXBean> pools = new TreeMap<>();
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            pools.put(pool.getType().toString() + ":" + pool.getName(), pool);
        }
        List<Map<String, Object>> poolList = new ArrayList<>();
        for (MemoryPoolMXBean pool : pools.values()) {
            MemoryUsage usage = pool.getUsage();
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", pool.getName());
            entry.put("type", pool.getType().toString());
            entry.put("init", Long.valueOf(usage.getInit()));
            entry.put("committed", Long.valueOf(usage.getCommitted()));
            entry.put("max", Long.valueOf(usage.getMax()));
            entry.put("used", Long.valueOf(usage.getUsed()));
            poolList.add(entry);
        }
        return poolList;
    }


    private static List<Map<String, Object>> connectors(MBeanServer mBeanServer, List<ObjectName> threadPools,
            List<ObjectName> requestGroups, Map<Integer, Connector> listening) throws Exception {
        List<Map<String, Object>> result = new ArrayList<>();
        for (ObjectName pool : copyOf(threadPools)) {
            try {
                Connector connector = null;
                try {
                    int port = number(mBeanServer.getAttribute(pool, "localPort")).intValue();
                    connector = listening.get(Integer.valueOf(port));
                } catch (AttributeNotFoundException e) {
                    // Not an endpoint that says where it listens: its threads are taken as its own.
                }
                result.add(connector(mBeanServer, pool, requestGroups, connector));
            } catch (InstanceNotFoundException e) {
                // The connector was removed while it was read: it is not listed.
            }
        }
        return result;
    }


    /**
     * The connectors of the server that have a port, by that port, which a stopped one keeps. The port is what a
     * connector and its thread pool MBean both know for certain: the name of the MBean is fixed when the connector
     * is initialised, and the name the connector gives itself changes once it knows its port.
     */
    private static Map<Integer, Connector> listening(Host host) {
        Map<Integer, Connector> result = new HashMap<>();
        if (host == null || !(host.getParent() instanceof Engine engine) || engine.getService() == null ||
                engine.getService().getServer() == null) {
            return result;
        }
        for (Service service : engine.getService().getServer().findServices()) {
            for (Connector connector : service.findConnectors()) {
                if (connector.getLocalPort() > 0) {
                    result.put(Integer.valueOf(connector.getLocalPort()), connector);
                }
            }
        }
        return result;
    }


    /**
     * A figure of a thread pool, or {@code null} when the connector cannot give it. An endpoint answers -1 for what it
     * cannot tell (the maximum, when the pool is not its own; the counts, when its executor is no pool, as with
     * virtual threads) and -2 when it has no executor at all (a stopped connector). Those are not numbers of threads.
     */
    private static Long threadFigure(Object value) {
        long figure = number(value).longValue();
        return figure < 0 ? null : Long.valueOf(figure);
    }


    private static Map<String, Object> connector(MBeanServer mBeanServer, ObjectName pool,
            List<ObjectName> requestGroups, Connector source) throws Exception {
        String name = pool.getKeyProperty("name");
        Executor executor = source != null ? source.getProtocolHandler().getExecutor() : null;

        Map<String, Object> connector = new LinkedHashMap<>();
        // In quotes when it is a part of the name of an MBean, which is not how a person writes it
        connector.put("name", name.startsWith("\"") ? ObjectName.unquote(name) : name);
        // Unknown when the server does not have the connector any more
        connector.put("running", source != null ? Boolean.valueOf(source.getState().isAvailable()) : null);

        Map<String, Object> threads = new LinkedHashMap<>();
        Long max = threadFigure(mBeanServer.getAttribute(pool, "maxThreads"));
        Long current = threadFigure(mBeanServer.getAttribute(pool, "currentThreadCount"));
        if (max == null && executor instanceof ResizableExecutor shared) {
            // The pool is one that the connector was given (an <Executor> of the service): its maximum is its own.
            max = Long.valueOf(shared.getMaxThreads());
        }
        if (current == null) {
            // No pool to count: the maximum of the connector's own setting says nothing then.
            max = null;
        }
        threads.put("max", max);
        threads.put("current", current);
        threads.put("busy", threadFigure(mBeanServer.getAttribute(pool, "currentThreadsBusy")));
        threads.put("keepAlive", number(mBeanServer.getAttribute(pool, "keepAliveCount")));
        if (executor != null) {
            // Which pool the threads are of. Connectors that share a pool report the same threads, and name the
            // same pool here, so that the threads can be counted once.
            threads.put("pool", Integer.toHexString(System.identityHashCode(executor)));
        }
        connector.put("threads", threads);

        Map<String, Object> requests = requestsOf(mBeanServer, requestGroups, name);
        if (requests != null) {
            connector.put("requests", requests);
        }
        return connector;
    }


    /**
     * A human readable name for a connector: the configured protocol when known, otherwise the simple name of the
     * protocol handler class.
     *
     * @param connector the connector
     *
     * @return the name, e.g. {@code HTTP/1.1 (port 8080)}
     */
    static String connectorLabel(Connector connector) {
        String protocol = connector.getProtocol();
        if (protocol == null || protocol.isEmpty()) {
            String handler = connector.getProtocolHandlerClassName();
            int separator = handler != null ? handler.lastIndexOf('.') : -1;
            protocol = (separator >= 0) ? handler.substring(separator + 1) : "connector";
        }
        // The port the connector listens on, when it does. The setting can be another one: a connector opens its
        // port when Tomcat starts and keeps it.
        int port = connector.getLocalPort();
        return protocol + " (port " + (port > 0 ? port : connector.getPortWithOffset()) + ")";
    }


    /**
     * The applications of a host, by path, and the versions of an application by version: an order that does not change
     * from one request to the next.
     *
     * @param host the host, may be {@code null}
     *
     * @return the applications
     */
    static List<Context> applications(Host host) {
        List<Context> result = new ArrayList<>();
        if (host != null) {
            for (Container child : host.findChildren()) {
                result.add((Context) child);
            }
        }
        result.sort(Comparator.comparing((Context application) -> String.valueOf(application.getPath()))
                .thenComparing(application -> String.valueOf(application.getWebappVersion())));
        return result;
    }


    /**
     * What tells an application from the others, and what it calls itself.
     *
     * @param host        the host of the application
     * @param application the application
     *
     * @return its host, path, version and display name
     */
    static Map<String, Object> nameOf(Host host, Context application) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("host", host.getName());
        result.put("path", application.getPath());
        // The versions of an application share its path.
        result.put("version", application.getWebappVersion());
        result.put("displayName", application.getDisplayName());
        return result;
    }


    /**
     * The applications of a host with their state and their sessions.
     *
     * @param host     the host, may be {@code null}
     * @param failures knows which applications did not start
     *
     * @return the applications
     */
    static List<Map<String, Object>> apps(Host host, StartFailures failures) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Context context : applications(host)) {
            Map<String, Object> app = nameOf(host, context);
            app.put("state", failures.stateOf(context));
            Manager manager = context.getManager();
            app.put("activeSessions", manager != null ? Long.valueOf(manager.getActiveSessions()) : 0L);
            result.add(app);
        }
        return result;
    }


    /**
     * The request counters of a connector: those of its HTTP/1.1 or AJP requests and, added to them, those of every
     * upgraded protocol that keeps such counters of its own, which is HTTP/2 (the group named {@code Upgrade=h2}).
     * <p>
     * The requests of HTTP/2 were left out, as they are on the status page of the classic manager. On a connector
     * that browsers use with HTTP/2 that is nearly every request: the rates of the Dashboard stayed near zero while
     * the server was busy.
     *
     * @param mBeanServer   the MBean server
     * @param requestGroups the names of the request counters of all connectors
     * @param connectorName the name of the connector, as its MBeans have it
     *
     * @return the counters, or {@code null} when the connector has none
     *
     * @throws Exception when a counter cannot be read
     */
    static Map<String, Object> requestsOf(MBeanServer mBeanServer, List<ObjectName> requestGroups, String connectorName)
            throws Exception {
        boolean found = false;
        long maxTime = 0;
        long processingTime = 0;
        long count = 0;
        long errors = 0;
        long bytesReceived = 0;
        long bytesSent = 0;
        long http2 = 0;
        for (ObjectName group : requestGroups) {
            if (!connectorName.equals(group.getKeyProperty("name"))) {
                continue;
            }
            long[] figures = new long[6];
            try {
                String[] names = { "maxTime", "processingTime", "requestCount", "errorCount", "bytesReceived",
                        "bytesSent" };
                for (int i = 0; i < names.length; i++) {
                    figures[i] = number(mBeanServer.getAttribute(group, names[i])).longValue();
                }
            } catch (AttributeNotFoundException | InstanceNotFoundException e) {
                // Not a group of such counters, or gone since it was listed: it adds nothing. A group is added
                // whole or not at all.
                continue;
            }
            found = true;
            maxTime = Math.max(maxTime, figures[0]);
            processingTime += figures[1];
            count += figures[2];
            errors += figures[3];
            bytesReceived += figures[4];
            bytesSent += figures[5];
            if (group.getKeyProperty("Upgrade") != null) {
                http2 += figures[2];
            }
        }
        if (!found) {
            return null;
        }
        Map<String, Object> requests = new LinkedHashMap<>();
        requests.put("maxTime", Long.valueOf(maxTime));
        requests.put("processingTime", Long.valueOf(processingTime));
        requests.put("count", Long.valueOf(count));
        requests.put("errors", Long.valueOf(errors));
        requests.put("bytesReceived", Long.valueOf(bytesReceived));
        requests.put("bytesSent", Long.valueOf(bytesSent));
        // How many of them came over HTTP/2: those are never in the table of the workers
        requests.put("http2", Long.valueOf(http2));
        return requests;
    }


    private static Class<?> findSunOsMxBean() {
        try {
            return Class.forName("com.sun.management.OperatingSystemMXBean");
        } catch (ClassNotFoundException | LinkageError e) {
            // No HotSpot management MBean on this JVM
            return null;
        }
    }


    private static Method sunMethod(String... names) {
        if (SUN_OS_MXBEAN == null) {
            return null;
        }
        for (String name : names) {
            try {
                return SUN_OS_MXBEAN.getMethod(name);
            } catch (ReflectiveOperationException | LinkageError e) {
                // Not in this Java release; try the next (older) name
            }
        }
        return null;
    }


    private static Number sunInvoke(Method method, Object target) {
        if (method == null || target == null || !SUN_OS_MXBEAN.isInstance(target)) {
            return null;
        }
        try {
            return (Number) method.invoke(target);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            return null;
        }
    }


    private static Long number(Object value) {
        if (value instanceof Number n) {
            return Long.valueOf(n.longValue());
        }
        return 0L;
    }


    private static String string(Object value) {
        return value == null ? null : value.toString();
    }


    private StatusSnapshot() {
        // Utility class, do not instantiate
    }
}
