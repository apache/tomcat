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

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.apache.catalina.Container;
import org.apache.catalina.Context;
import org.apache.catalina.Engine;
import org.apache.catalina.Host;
import org.apache.catalina.LifecycleState;
import org.apache.catalina.Server;
import org.apache.catalina.Service;
import org.apache.catalina.connector.Connector;


/**
 * What is wrong with the server right now, for the first line of the Dashboard: applications that did not start,
 * connectors that do not run, certificates that have expired or expire soon, a memory that stays full and connectors
 * without a free thread. Each problem says what it is ({@code type}) and what the page needs to put it into words and
 * to link to the place where more is known.
 */
final class Health {


    /**
     * How much of the heap can be in use after a garbage collection before it counts as almost full.
     */
    private static final double MEMORY_LIMIT = 0.9;


    private Health() {
        // Utility class, do not instantiate
    }


    /**
     * The problems of the server.
     *
     * @param host      the host whose applications are looked at
     * @param failures  knows which applications did not start
     * @param busyPools the thread pools that have had no free thread for a while (see {@link StatusHistory#busyPools})
     *
     * @return the problems, an empty list when there are none
     */
    static List<Map<String, Object>> problems(Host host, StartFailures failures, List<Map<String, Object>> busyPools) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Container application : StatusSnapshot.applications(host)) {
            if (failures.isFailed(application)) {
                Map<String, Object> problem = problem("application");
                problem.putAll(StatusSnapshot.nameOf(host, (Context) application));
                problem.put("log", StartFailures.log(host, (Context) application));
                result.add(problem);
            }
        }
        result.addAll(connectors(host));
        // One that expires soon is no problem yet: it comes last
        List<Map<String, Object>> soon = new ArrayList<>();
        for (Map<String, Object> certificate : TlsConnectors.outOfTime(host)) {
            Map<String, Object> problem = problem("certificate");
            problem.putAll(certificate);
            (TlsConnectors.Validity.ENDS_SOON.name().equals(certificate.get("validity")) ? soon : result).add(problem);
        }
        for (Map<String, Object> pool : busyPools) {
            Map<String, Object> problem = problem("threads");
            problem.putAll(pool);
            result.add(problem);
        }
        MemoryUsage heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        Map<String, Object> memory = memory(usedAfterCollection(), heap.getMax());
        if (memory != null) {
            result.add(memory);
        }
        result.addAll(soon);
        return result;
    }


    /**
     * The connectors that do not run: those that did not start, because their port was taken for example, and those
     * that were stopped. While the server is starting or stopping that is nothing to report.
     */
    private static List<Map<String, Object>> connectors(Host host) {
        List<Map<String, Object>> result = new ArrayList<>();
        Server server = host != null && host.getParent() instanceof Engine engine && engine.getService() != null
                ? engine.getService().getServer()
                : null;
        if (server == null || !LifecycleState.STARTED.equals(server.getState())) {
            return result;
        }
        for (Service service : server.findServices()) {
            for (Connector connector : service.findConnectors()) {
                LifecycleState state = connector.getState();
                if (!state.isAvailable()) {
                    boolean failed = LifecycleState.FAILED.equals(state);
                    Map<String, Object> problem = problem("connector");
                    problem.put("name", StatusSnapshot.connectorLabel(connector));
                    problem.put("state", failed ? "failed" : "stopped");
                    if (failed) {
                        problem.put("log", LogsApiServlet.newestLog("catalina."));
                    }
                    result.add(problem);
                }
            }
        }
        return result;
    }


    /**
     * How much of the heap was in use after the last garbage collection of each of its pools. What is in use at any
     * other moment says little: the JVM lets the heap fill up before it cleans it.
     */
    static long usedAfterCollection() {
        long used = 0;
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            MemoryUsage usage = MemoryType.HEAP.equals(pool.getType()) ? pool.getCollectionUsage() : null;
            if (usage != null) {
                used += usage.getUsed();
            }
        }
        return used;
    }


    /**
     * The problem of a heap that is almost full.
     *
     * @param used how much is in use after a garbage collection
     * @param max  the size the heap can have, or -1 when it has no limit
     *
     * @return the problem, or {@code null} when there is none
     */
    static Map<String, Object> memory(long used, long max) {
        if (max <= 0 || used < max * MEMORY_LIMIT) {
            return null;
        }
        Map<String, Object> problem = problem("memory");
        problem.put("used", Long.valueOf(used));
        problem.put("max", Long.valueOf(max));
        return problem;
    }


    private static Map<String, Object> problem(String type) {
        Map<String, Object> problem = new LinkedHashMap<>();
        problem.put("type", type);
        return problem;
    }
}
