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
import java.io.Serial;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import javax.management.MBeanServer;
import javax.management.MBeanServerNotification;
import javax.management.Notification;
import javax.management.NotificationListener;
import javax.management.ObjectInstance;
import javax.management.ObjectName;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.catalina.ContainerServlet;
import org.apache.catalina.Context;
import org.apache.catalina.Host;
import org.apache.catalina.Wrapper;
import org.apache.catalina.util.ContextName;
import org.apache.catalina.util.ServerInfo;
import org.apache.tomcat.util.modeler.Registry;


/**
 * The Manager2 status API. Serves the compact live snapshot, the instant CPU and memory snapshot, the live worker
 * table and the detailed per-application state. The MBean queries mirror
 * {@link org.apache.catalina.manager.StatusManagerServlet}.
 */
public class StatusApiServlet extends HttpServlet implements ContainerServlet, NotificationListener {


    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * The most samples that the status history keeps, whatever window and period are configured.
     */
    private static final long MAX_SAMPLES = 3600;


    private transient MBeanServer mBeanServer = null;

    private final List<ObjectName> threadPools = Collections.synchronizedList(new ArrayList<>());

    private final List<ObjectName> globalRequestProcessors = Collections.synchronizedList(new ArrayList<>());

    private final List<ObjectName> requestProcessors = Collections.synchronizedList(new ArrayList<>());

    private transient Wrapper wrapper = null;

    private transient Context context = null;

    private transient Host host = null;

    private transient StatusHistory history = null;

    private transient StartFailures startFailures = null;

    private transient ScheduledFuture<?> historyTask = null;

    private transient ScheduledExecutorService ownExecutor = null;


    // ------------------------------------------------ ContainerServlet API


    @Override
    public Wrapper getWrapper() {
        return wrapper;
    }


    @Override
    public void setWrapper(Wrapper wrapper) {
        this.wrapper = wrapper;
        if (wrapper == null) {
            context = null;
            host = null;
        } else {
            context = (Context) wrapper.getParent();
            host = (Host) context.getParent();
        }
    }


    // -------------------------------------------------------- Lifecycle API


    @Override
    public void init() throws ServletException {

        // Said once, when the web application starts: two of its pages will not work on this server.
        List<String> missing = Api.missingLibraries();
        if (!missing.isEmpty()) {
            log(Strings.sm().getString("manager2.librariesMissing", String.join(", ", missing)));
        }

        startFailures = new StartFailures(host);
        startFailures.watch();

        mBeanServer = Registry.getRegistry(null).getMBeanServer();

        try {
            threadPools.addAll(queryNames(mBeanServer, "*:type=ThreadPool,*"));
            globalRequestProcessors.addAll(queryNames(mBeanServer, "*:type=GlobalRequestProcessor,*"));
            requestProcessors.addAll(queryNames(mBeanServer, "*:type=RequestProcessor,*"));

            mBeanServer.addNotificationListener(new ObjectName("JMImplementation:type=MBeanServerDelegate"), this, null,
                    null);
        } catch (Exception e) {
            log(Strings.sm().getString("manager2.error.jmx"), e);
        }

        // Start the background collection of status samples for
        // /api/status/history. The collection period and the window of
        // history are configurable through the "tickMs" and "windowMs"
        // init parameters.
        long tickMs = getLongInitParameter("tickMs", StatusHistory.DEFAULT_TICK_MS, 500);
        long windowMs = getLongInitParameter("windowMs", StatusHistory.DEFAULT_WINDOW_MS, tickMs);
        // The window is as many samples as the server keeps and as a page gets when it is opened: a limit on their
        // number keeps a window of a week at a period of half a second from being both.
        if (windowMs / tickMs > MAX_SAMPLES) {
            windowMs = tickMs * MAX_SAMPLES;
            log(Strings.sm().getString("manager2.statusWindowLimited", Long.valueOf(MAX_SAMPLES),
                    Long.valueOf(windowMs)));
        }
        history = new StatusHistory(tickMs, windowMs);
        // The server wide utility executor is exposed as a ServletContext
        // attribute (see StandardContext.configStart). Only if it is not
        // available (should not happen) a private executor is created and
        // shut down again on destroy.
        ScheduledExecutorService executor = (ScheduledExecutorService) getServletConfig().getServletContext()
                .getAttribute(org.apache.tomcat.util.threads.ScheduledThreadPoolExecutor.class.getName());
        if (executor == null) {
            ownExecutor = new ScheduledThreadPoolExecutor(1);
            executor = ownExecutor;
        }
        // One collection, then the period, then the next: at a fixed rate, a pause of the JVM was followed by all
        // the collections it had missed, one after the other.
        historyTask = executor.scheduleWithFixedDelay(this::recordHistory, 0, tickMs, TimeUnit.MILLISECONDS);
    }


    @Override
    public void destroy() {
        if (historyTask != null) {
            historyTask.cancel(false);
            historyTask = null;
        }
        if (ownExecutor != null) {
            ownExecutor.shutdown();
            ownExecutor = null;
        }
        if (startFailures != null) {
            // Kept: a collection that has begun still asks it
            startFailures.unwatch();
        }
        try {
            mBeanServer.removeNotificationListener(new ObjectName("JMImplementation:type=MBeanServerDelegate"), this,
                    null, null);
        } catch (Exception e) {
            log(Strings.sm().getString("manager2.error.jmx"), e);
        }
    }


    // ------------------------------------------------------------ Request API


    @Override
    public void doGet(HttpServletRequest request, HttpServletResponse response) throws ServletException, IOException {

        String path = request.getServletPath();
        String info = request.getPathInfo();
        if (info != null && !info.isEmpty()) {
            path = path + info;
        }

        try {
            if (path.equals("/api/info")) {
                Api.json(response, info(request));
            } else if (path.equals("/api/csrf")) {
                String token = (String) request.getSession(false).getAttribute(Constants.CSRF_TOKEN_SESSION_KEY);
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("token", token);
                Api.json(response, payload);
            } else if (path.startsWith("/api/status/apps/")) {
                // The context path is taken from the "path" query parameter
                // when present (consistent with the rest of the API, where
                // an empty value means the ROOT context), otherwise from
                // the path segment.
                String contextParam = request.getParameter("path");
                String hostParam = request.getParameter("host");
                String contextPath;
                String hostName;
                if (contextParam != null) {
                    contextPath = contextParam;
                    hostName = hostParam != null ? hostParam : host.getName();
                } else {
                    String rest = path.substring("/api/status/apps/".length());
                    int slash = rest.lastIndexOf('/');
                    String segment = slash >= 0 ? rest.substring(0, slash) : rest;
                    hostName = slash >= 0 ? rest.substring(slash + 1) : host.getName();
                    contextPath = segment.equals("root") ? "" : segment;
                    if (!contextPath.isEmpty() && !contextPath.startsWith("/")) {
                        contextPath = "/" + contextPath;
                    }
                }
                if (!hostName.equals(host.getName())) {
                    Api.notFound(response);
                    return;
                }
                // The application is looked up among those of the host, by its name: the path and, for one of
                // several versions of an application, the version. Nothing of the request goes into a search for
                // MBeans by pattern, where a star or a comma in a path would mean something else.
                ContextName cn = new ContextName(contextPath, request.getParameter("version"));
                Map<String, Object> detail = host.findChild(cn.getName()) instanceof Context application
                        ? StatusSnapshot.application(mBeanServer, application)
                        : null;
                if (detail == null) {
                    Api.notFound(response);
                } else {
                    Api.json(response, detail);
                }
            } else if (path.equals("/api/status/workers")) {
                Api.json(response, StatusSnapshot.workers(mBeanServer, requestProcessors));
            } else if (path.equals("/api/status/history")) {
                if (history == null) {
                    Api.error(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "NOT_AVAILABLE",
                            Strings.sm().getString("manager2.historyNotAvailable"));
                } else {
                    Map<String, Object> payload = history.payload(since(request));
                    payload.put("apps", StatusSnapshot.apps(host, startFailures));
                    payload.put("problems", Health.problems(host, startFailures, history.busyPools()));
                    Api.json(response, payload);
                }
            } else if (path.equals("/api/status/system")) {
                Api.json(response, StatusSnapshot.system());
            } else if (path.equals("/api/status/cluster")) {
                if (!Api.libraryMissing(response)) {
                    Api.json(response, ClusterSnapshot.snapshot(host));
                }
            } else if (path.equals("/api/status")) {
                // The address itself: whatever began with it used to be answered with the status as well, so that a
                // misspelled address looked like a working one.
                Api.json(response,
                        StatusSnapshot.snapshot(mBeanServer, threadPools, globalRequestProcessors, host,
                                startFailures));
            } else {
                Api.notFound(response);
            }
        } catch (Exception e) {
            log(Strings.sm().getString("manager2.error.status"), e);
            throw new ServletException(e);
        }
    }


    private Map<String, Object> info(HttpServletRequest request) {

        Map<String, Object> result = new LinkedHashMap<>();

        Map<String, Object> server = new LinkedHashMap<>();
        server.put("info", ServerInfo.getServerInfo());
        server.put("javaRuntimeVersion", System.getProperty("java.runtime.version"));
        server.put("javaVmVendor", System.getProperty("java.vm.vendor"));
        result.put("server", server);

        Map<String, Object> os = new LinkedHashMap<>();
        os.put("name", System.getProperty("os.name"));
        os.put("version", System.getProperty("os.version"));
        os.put("arch", System.getProperty("os.arch"));
        result.put("os", os);

        Map<String, Object> runtime = new LinkedHashMap<>();
        long startTime = java.lang.management.ManagementFactory.getRuntimeMXBean().getStartTime();
        runtime.put("startTime", Long.valueOf(startTime));
        runtime.put("uptimeMs", Long.valueOf(System.currentTimeMillis() - startTime));
        runtime.put("availableProcessors", Integer.valueOf(Runtime.getRuntime().availableProcessors()));
        result.put("runtime", runtime);

        Map<String, Object> hostInfo = new LinkedHashMap<>();
        hostInfo.put("name", host != null ? host.getName() : null);
        try {
            java.net.InetAddress address = java.net.InetAddress.getLocalHost();
            hostInfo.put("hostName", address.getHostName());
            hostInfo.put("ipAddress", address.getHostAddress());
        } catch (java.net.UnknownHostException e) {
            hostInfo.put("hostName", "-");
            hostInfo.put("ipAddress", "-");
        }
        result.put("host", hostInfo);

        // Whether the account can do more than look at the status: the pages leave out what it can never use.
        result.put("manage", Boolean.valueOf(Api.mayCall(context, "/api/apps", "GET", request::isUserInRole)));

        return result;
    }


    /**
     * The time of the last sample that the client has, from the {@code since} parameter: 0, which is all samples,
     * when there is none or it is not a number.
     */
    private static long since(HttpServletRequest request) {
        String since = request.getParameter("since");
        if (since != null) {
            try {
                return Math.max(0, Long.parseLong(since.strip()));
            } catch (NumberFormatException e) {
                // All of it
            }
        }
        return 0;
    }


    /**
     * One tick of the background collection: take a snapshot of the current runtime state and add it to the history. A
     * failure must never escape: with {@code scheduleAtFixedRate} an exception in one execution would suppress all
     * following ones.
     */
    private void recordHistory() {
        Throwable failure = history.collect(
                () -> StatusSnapshot.snapshot(mBeanServer, threadPools, globalRequestProcessors, host, startFailures));
        if (failure != null) {
            log(Strings.sm().getString("manager2.error.status"), failure);
        }
    }


    /**
     * Read a positive {@code long} init parameter, falling back to the given default (with a warning) when the
     * parameter is missing, not a number or below the given minimum.
     *
     * @param name         the init parameter name
     * @param defaultValue the value to use when the parameter is absent or invalid
     * @param minimum      the smallest acceptable value (inclusive)
     *
     * @return the effective value
     */
    private long getLongInitParameter(String name, long defaultValue, long minimum) {
        String value = getServletConfig().getInitParameter(name);
        if (value != null && !value.isEmpty()) {
            try {
                long parsed = Long.parseLong(value.strip());
                if (parsed >= minimum) {
                    return parsed;
                }
            } catch (NumberFormatException e) {
                // Fall through to the default
            }
            log(Strings.sm().getString("manager2.history.invalidParameter", name, value));
        }
        return defaultValue;
    }


    // -------------------------------------------- NotificationListener API


    @Override
    public void handleNotification(Notification notification, Object handback) {

        if (notification instanceof MBeanServerNotification) {
            ObjectName objectName = ((MBeanServerNotification) notification).getMBeanName();
            String type = objectName.getKeyProperty("type");
            if (type == null) {
                return;
            }
            if (MBeanServerNotification.REGISTRATION_NOTIFICATION.equals(notification.getType())) {
                switch (type) {
                    case "ThreadPool" -> threadPools.add(objectName);
                    case "GlobalRequestProcessor" -> globalRequestProcessors.add(objectName);
                    case "RequestProcessor" -> requestProcessors.add(objectName);
                    default -> {
                    }
                }
            } else if (MBeanServerNotification.UNREGISTRATION_NOTIFICATION.equals(notification.getType())) {
                switch (type) {
                    case "ThreadPool" -> threadPools.remove(objectName);
                    case "GlobalRequestProcessor" -> globalRequestProcessors.remove(objectName);
                    case "RequestProcessor" -> requestProcessors.remove(objectName);
                    default -> {
                    }
                }
            }
        }
    }


    private static List<ObjectName> queryNames(MBeanServer mBeanServer, String query) throws Exception {
        List<ObjectName> result = new ArrayList<>();
        Set<ObjectInstance> instances = mBeanServer.queryMBeans(new ObjectName(query), null);
        for (ObjectInstance instance : instances) {
            result.add(instance.getObjectName());
        }
        return result;
    }


    @Override
    public String getServletInfo() {
        return "Manager2 Status API";
    }
}
