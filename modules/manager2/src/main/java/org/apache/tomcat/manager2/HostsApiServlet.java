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

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.Serial;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.StringTokenizer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.catalina.Container;
import org.apache.catalina.Context;
import org.apache.catalina.Host;
import org.apache.catalina.LifecycleListener;
import org.apache.catalina.LifecycleState;
import org.apache.catalina.Manager;
import org.apache.catalina.Server;
import org.apache.catalina.manager.host.HostManagerServlet;
import org.apache.catalina.startup.HostConfig;
import org.apache.catalina.util.ContextName;
import org.apache.tomcat.util.res.StringManager;
import org.apache.tomcat.util.security.Escape;


/**
 * The Manager2 virtual host API. Delegates the actual operations to the protected methods of
 * {@link HostManagerServlet}.
 */
public class HostsApiServlet extends HostManagerServlet {


    @Serial
    private static final long serialVersionUID = 1L;

    /** The start of the root element of a context file, where the attributes of the application begin. */
    private static final Pattern CONTEXT_ELEMENT = Pattern.compile("<Context(?=[\\s/>])");

    private transient EngineStartFailures startFailures;


    @Override
    public void init() throws ServletException {
        super.init();
        startFailures = new EngineStartFailures(engine);
        startFailures.watch();
    }


    @Override
    public void destroy() {
        if (startFailures != null) {
            startFailures.unwatch();
            startFailures = null;
        }
        super.destroy();
    }


    @Override
    public void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {

        String path = path(request);

        if (path.equals("/api/hosts")) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("hosts", hosts());
            result.put("unsaved", Boolean.valueOf(Unsaved.isMarked(server())));
            Api.json(response, result);
        } else {
            Api.notFound(response);
        }
    }


    @Override
    public void doPost(HttpServletRequest request, HttpServletResponse response)
            throws IOException {

        String path = path(request);

        if (path.equals("/api/hosts")) {
            try {
                handleAdd(request, response);
            } catch (IllegalArgumentException e) {
                Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "INVALID_JSON", e.getMessage());
            }
        } else if (path.matches("/api/hosts/[^/]+/start")) {
            sendResult(response, invoke(pw -> super.start(pw, nameOf(path), resultSm())));
        } else if (path.matches("/api/hosts/[^/]+/stop")) {
            sendResult(response, invoke(pw -> super.stop(pw, nameOf(path), resultSm())));
        } else {
            Api.notFound(response);
        }
    }


    @Override
    public void doDelete(HttpServletRequest request, HttpServletResponse response) throws IOException {

        String path = path(request);

        if (path.matches("/api/hosts/[^/]+")) {
            String name = nameOf(path);
            Container host = engine.findChild(name);
            String message = invoke(pw -> super.remove(pw, name, resultSm()));
            if (host != null && message.startsWith("OK -")) {
                Unsaved.removed(server(), pathTo(host), factsOf(host, request));
            }
            sendResult(response, message);
        } else {
            Api.notFound(response);
        }
    }


    private void handleAdd(HttpServletRequest request, HttpServletResponse response) throws IOException {
        Map<String, Object> body = Api.readJson(request);

        String name = string(body.get("name"));
        String aliases = aliasesOf(body.get("aliases"));
        Audit.detail("host", name);
        Audit.detail("aliases", aliases);
        String appBase = string(body.get("appBase"));
        boolean manager = booleanValue(body.get("manager"), false);
        Audit.detail("manager", manager ? Boolean.TRUE : null);
        boolean autoDeploy = booleanValue(body.get("autoDeploy"), true);
        boolean deployOnStartup = booleanValue(body.get("deployOnStartup"), true);
        boolean deployXML = booleanValue(body.get("deployXML"), true);
        boolean unpackWARs = booleanValue(body.get("unpackWARs"), true);
        boolean copyXML = booleanValue(body.get("copyXML"), false);

        // The inherited operation takes any text as a name and only looks for a host that has the name of the new one.
        // A host with a name that no request can ask for, or with a name or an alias that leads to another host (see
        // Api.hostWithName), would be created and never be reached under that name.
        if (!isFree(response, name, Api.isHostName(name), "name")) {
            return;
        }
        if (aliases != null) {
            // The same separators as the inherited operation.
            StringTokenizer tokens = new StringTokenizer(aliases, ", ");
            while (tokens.hasMoreTokens()) {
                String alias = tokens.nextToken();
                if (!isFree(response, alias, Api.isHostAlias(alias), "aliases")) {
                    return;
                }
            }
        }
        if (appBase != null && !new File(appBase).isAbsolute()) {
            // Refused by the inherited operation as well, which does not say what can be done about it.
            File base = engine.getCatalinaBase().getCanonicalFile();
            if (!new File(base, appBase).getCanonicalFile().toPath().startsWith(base.toPath())) {
                Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "INVALID_PATH",
                        Strings.sm().getString("manager2.hostAppBaseOutside", appBase, base.getPath()),
                        Map.of("field", "appBase"));
                return;
            }
        }

        // The manager of the new host is this web application. The inherited operation takes it from a file of the
        // host manager (WEB-INF/manager.xml, which names the classic manager) and fails without it, so it is asked
        // for a host without a manager, and the manager is deployed to the host afterwards.
        String descriptor = null;
        if (manager) {
            descriptor = managerDescriptor();
            if (descriptor == null) {
                Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "MANAGER_UNAVAILABLE",
                        Strings.sm().getString("manager2.hostManagerUnavailable"));
                return;
            }
        }

        String message = invoke(pw -> super.add(pw, name, aliases, appBase, false, autoDeploy, deployOnStartup,
                deployXML, unpackWARs, copyXML, resultSm()));
        Host added = message.startsWith("OK -") ? Api.hostWithName(engine, name) : null;
        if (added != null) {
            Unsaved.added(server(), pathTo(added), factsOf(added, request));
        }
        if (descriptor != null && message.startsWith("OK -")) {
            if (added == null || !deployManager(added, descriptor)) {
                // The host is there. To take it away again would need what a removal needs; the answer says what
                // was done and what was not.
                Api.error(response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "MANAGER_NOT_DEPLOYED",
                        Strings.sm().getString("manager2.hostManagerNotDeployed", name));
                return;
            }
            message = Strings.sm().getString("manager2.hostManagerDeployed", message, context.getPath());
        }
        sendResult(response, message);
    }


    /**
     * Check a name for a new host, and answer the request when it cannot have it.
     *
     * @param response the servlet response
     * @param name     the name or alias
     * @param valid    whether it is a name at all
     * @param field    the field of the request that has it, for the page to show the reason there
     *
     * @return {@code true} if the new host can have the name
     */
    private boolean isFree(HttpServletResponse response, String name, boolean valid, String field)
            throws IOException {
        if (!valid) {
            Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "INVALID_NAME",
                    Strings.sm().getString("manager2.hostNameInvalid", name == null ? "" : name),
                    Map.of("field", field));
            return false;
        }
        Host owner = Api.hostWithName(engine, name);
        if (owner != null) {
            Api.error(response, HttpServletResponse.SC_CONFLICT, "DUPLICATE", Strings.sm().getString(
                    "manager2.hostNameTaken", name.toLowerCase(Locale.ENGLISH), owner.getName()),
                    Map.of("field", field));
            return false;
        }
        return true;
    }


    /**
     * The context file for a copy of this web application in another host: the settings that the web application
     * comes with ({@code META-INF/context.xml}: it may reach the server, and only local addresses may reach it),
     * with the place of its files. It is what {@code WEB-INF/manager.xml} of the host manager is for the classic
     * manager, whose place is known beforehand.
     *
     * @return the text of the file, or {@code null} when the files or the settings of this web application are not
     *             found
     *
     * @throws IOException if the settings cannot be read
     */
    private String managerDescriptor() throws IOException {
        File docBase = new File(context.getDocBase());
        if (!docBase.isAbsolute()) {
            docBase = new File(installedHost.getAppBaseFile(), docBase.getPath());
        }
        if (!docBase.exists()) {
            return null;
        }
        String settings;
        try (InputStream in = getServletContext().getResourceAsStream("/META-INF/context.xml")) {
            if (in == null) {
                return null;
            }
            // Without its comments, and the lines that they leave empty: a comment could hold the start of an
            // element.
            settings = new String(in.readAllBytes(), StandardCharsets.UTF_8).replaceAll("(?s)<!--.*?-->", "")
                    .replaceAll("(?m)^[ \\t]*\\R", "");
        }
        Matcher element = CONTEXT_ELEMENT.matcher(settings);
        if (!element.find() || settings.substring(element.end(), settings.indexOf('>', element.end()))
                .contains("docBase")) {
            return null;
        }
        return settings.substring(0, element.end()) + " docBase=\"" + Escape.xml(docBase.getCanonicalPath()) + "\"" +
                settings.substring(element.end());
    }


    /**
     * Deploy this web application to a host that was just added, at the path that it has here.
     *
     * @param host       the host
     * @param descriptor the context file, see {@link #managerDescriptor()}
     *
     * @return {@code true} if the web application runs in the host now
     */
    private boolean deployManager(Host host, String descriptor) {
        ContextName name = new ContextName(context.getPath(), "");
        try {
            File configBase = host.getConfigBaseFile();
            if (!configBase.isDirectory() && !configBase.mkdirs()) {
                throw new IOException(configBase.getPath());
            }
            Files.writeString(new File(configBase, name.getBaseName() + ".xml").toPath(), descriptor,
                    StandardCharsets.UTF_8);
            // The deployer of the host looks at the file now, whether the host deploys by itself or not.
            for (LifecycleListener listener : host.findLifecycleListeners()) {
                if (listener instanceof HostConfig deployer) {
                    deployer.check(name.getName());
                }
            }
        } catch (IOException | RuntimeException e) {
            log(Strings.sm().getString("manager2.hostManagerNotDeployed", host.getName()), e);
            return false;
        }
        Container copy = host.findChild(name.getName());
        return copy != null && copy.getState().isAvailable();
    }


    private List<Map<String, Object>> hosts() {
        List<Map<String, Object>> result = new ArrayList<>();
        Container[] children = engine.findChildren();
        for (Container child : children) {
            Host h = (Host) child;
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", h.getName());
            entry.put("aliases", List.of(h.findAliases()));
            entry.put("appBase", h.getAppBaseFile() != null ? h.getAppBaseFile().getPath() : null);
            entry.put("state", stateOf(h));
            entry.put("self", Boolean.valueOf(h == installedHost));
            // Requests for a name that no host has are answered by this one.
            entry.put("default", Boolean.valueOf(h.getName().equalsIgnoreCase(engine.getDefaultHost())));
            entry.put("applications", applications(h));
            result.add(entry);
        }
        result.sort((a, b) -> String.valueOf(a.get("name")).compareTo(String.valueOf(b.get("name"))));
        return result;
    }


    /**
     * The state of a host in the words that the API has for an application: {@code running} (the test that the
     * classic host manager uses), {@code starting}, {@code failed} (it did not start) or {@code stopped}.
     */
    private static String stateOf(Host host) {
        LifecycleState state = host.getState();
        if (state.isAvailable()) {
            return "running";
        }
        if (LifecycleState.FAILED.equals(state)) {
            return "failed";
        }
        return LifecycleState.STARTING_PREP.equals(state) ? "starting" : "stopped";
    }


    /**
     * How many applications a host has, how many of them are running and how many sessions these have; which ones did
     * not start, with the log that can say why, and which ones were stopped. A host starts, and says so, whether its
     * applications do or not.
     */
    private Map<String, Object> applications(Host host) {
        List<Map<String, Object>> failed = new ArrayList<>();
        List<Map<String, Object>> stopped = new ArrayList<>();
        String log = null;
        int running = 0;
        long sessions = 0;
        List<Context> applications = StatusSnapshot.applications(host);
        for (Context application : applications) {
            if (application.getState().isAvailable()) {
                running++;
                Manager manager = application.getManager();
                sessions += manager != null ? manager.getActiveSessions() : 0;
            } else if (startFailures.isFailed(host, application)) {
                failed.add(StatusSnapshot.nameOf(host, application));
                log = log == null ? StartFailures.log(host, application) : log;
            } else if (!LifecycleState.STARTING_PREP.equals(application.getState())) {
                stopped.add(StatusSnapshot.nameOf(host, application));
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", Integer.valueOf(applications.size()));
        result.put("running", Integer.valueOf(running));
        result.put("sessions", Long.valueOf(sessions));
        result.put("failed", failed);
        result.put("stopped", stopped);
        result.put("log", log);
        return result;
    }


    /**
     * The servlet path plus the path info, so the mapping can be either a path mapping ({@code /api/hosts/*}) or an
     * exact mapping.
     */
    private static String path(HttpServletRequest request) {
        String path = request.getServletPath();
        String info = request.getPathInfo();
        if (info != null && !info.isEmpty()) {
            path = path + info;
        }
        if (path == null || path.isEmpty()) {
            path = "/api/hosts";
        }
        return path;
    }


    /**
     * The host that an address names. The address is {@code /api/hosts/{name}} or
     * {@code /api/hosts/{name}/{action}}, so the name is always in the same place. (Taken to be the part before a
     * last part "start" or "stop", the name was wrong for a host that is called "start" or "stop".)
     */
    private static String nameOf(String path) {
        return path.split("/")[3];
    }


    private static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }


    /**
     * Convert the {@code aliases} JSON value (array or comma separated string) to the comma separated string expected
     * by {@link HostManagerServlet#add}.
     */
    private static String aliasesOf(Object value) {
        if (value instanceof List<?> list) {
            List<String> parts = new ArrayList<>();
            for (Object item : list) {
                parts.add(String.valueOf(item));
            }
            return String.join(",", parts);
        }
        if (value instanceof String s && !s.isEmpty()) {
            return s;
        }
        return null;
    }


    private static boolean booleanValue(Object value, boolean defaultValue) {
        if (value instanceof Boolean b) {
            return b;
        }
        if (value instanceof String s) {
            return Boolean.parseBoolean(s);
        }
        return defaultValue;
    }


    /**
     * Run one of the inherited text-based operations, capturing the result message.
     */
    private String invoke(Operation operation) {
        StringWriter stringWriter = new StringWriter();
        try (PrintWriter writer = new PrintWriter(stringWriter)) {
            operation.run(writer);
        }
        return stringWriter.toString().strip();
    }


    /**
     * The StringManager for the legacy host-manager message bundle, used by the inherited operations whose result is
     * passed to {@link #sendResult(HttpServletResponse, String)}. The result text is the only indication of success
     * or failure and the translations cannot be relied on for that (they translate the prefix of a failure, each in
     * its own way), so the English bundle is always used, whatever the locales of the request are.
     */
    private static StringManager resultSm() {
        return StringManager.getManager("org.apache.catalina.manager.host", Locale.ENGLISH);
    }


    @FunctionalInterface
    private interface Operation {
        void run(PrintWriter writer);
    }


    private Server server() {
        return engine.getService().getServer();
    }


    // A host that is added or removed is not in server.xml until it is saved (see Unsaved).
    private List<String> pathTo(Container host) {
        List<String> path = new ArrayList<>();
        for (Object component : new Object[] { server(), engine.getService(), engine, host }) {
            path.add(Unsaved.markOf(component));
        }
        return path;
    }


    private Map<String, Object> factsOf(Container host, HttpServletRequest request) {
        return Unsaved.facts(Unsaved.component("host", host.getName()),
                Unsaved.component("engine", engine.getName()), request.getRemoteUser());
    }


    /**
     * Send the result of an inherited operation. As for the Ant tasks of the legacy manager, the operation succeeded
     * if its result text, which is always English (see {@link #resultSm()}), starts with {@code OK -}.
     */
    private void sendResult(HttpServletResponse response, String message) throws IOException {
        if (message.startsWith("OK -")) {
            Api.ok(response, message);
        } else {
            Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "OPERATION_FAILED", message);
        }
    }
}
