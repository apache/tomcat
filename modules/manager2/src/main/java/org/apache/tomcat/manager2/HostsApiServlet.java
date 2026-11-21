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
import java.io.PrintWriter;
import java.io.Serial;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.StringTokenizer;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.catalina.Container;
import org.apache.catalina.Host;
import org.apache.catalina.manager.host.HostManagerServlet;
import org.apache.tomcat.util.res.StringManager;


/**
 * The Manager2 virtual host API. Delegates the actual operations to the protected methods of
 * {@link HostManagerServlet}.
 */
public class HostsApiServlet extends HostManagerServlet {


    @Serial
    private static final long serialVersionUID = 1L;


    @Override
    public void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {

        String path = path(request);

        if (path.equals("/api/hosts")) {
            Api.json(response, hosts());
        } else {
            Api.notFound(response);
        }
    }


    @Override
    public void doPost(HttpServletRequest request, HttpServletResponse response)
            throws IOException, ServletException {

        String path = path(request);

        if (path.equals("/api/hosts")) {
            try {
                handleAdd(request, response);
            } catch (IllegalArgumentException e) {
                Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "INVALID_JSON", e.getMessage());
            }
        } else if (path.equals("/api/hosts/persist")) {
            // The save of the Configuration page, and not the one of the host manager: that one hands the work to a
            // component which a server only has when its server.xml configures it, and the default one does not, so
            // that this answered "please enable StoreConfig". It was also a second way to write server.xml, without
            // what the first one takes care of (one save at a time, a file that is whole or not there, the
            // applications that were changed and no others).
            request.getRequestDispatcher("/api/config/store").forward(request, response);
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
            sendResult(response, invoke(pw -> super.remove(pw, name, resultSm())));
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
        boolean autoDeploy = booleanValue(body.get("autoDeploy"), true);
        boolean deployOnStartup = booleanValue(body.get("deployOnStartup"), true);
        boolean deployXML = booleanValue(body.get("deployXML"), true);
        boolean unpackWARs = booleanValue(body.get("unpackWARs"), true);
        boolean copyXML = booleanValue(body.get("copyXML"), false);

        // A name leads to one host (see Api.hostWithName). The inherited operation only looks for a host that has
        // the name of the new one, and answers for that case. A new host whose name is an alias of a host, or with
        // an alias that a host has as its name or alias, would be created and never be reached under that name.
        if (name != null && !name.isEmpty() && engine.findChild(name.toLowerCase(Locale.ENGLISH)) == null) {
            List<String> names = new ArrayList<>(List.of(name));
            if (aliases != null) {
                // The same separators as the inherited operation.
                StringTokenizer tokens = new StringTokenizer(aliases, ", ");
                while (tokens.hasMoreTokens()) {
                    names.add(tokens.nextToken());
                }
            }
            for (String candidate : names) {
                Host owner = Api.hostWithName(engine, candidate);
                if (owner != null) {
                    Api.error(response, HttpServletResponse.SC_CONFLICT, "DUPLICATE", Strings.sm().getString(
                            "manager2.hostNameTaken", candidate.toLowerCase(Locale.ENGLISH), owner.getName()));
                    return;
                }
            }
        }

        sendResult(response, invoke(pw -> super.add(pw, name, aliases, appBase, manager, autoDeploy, deployOnStartup,
                deployXML, unpackWARs, copyXML, resultSm())));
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
            entry.put("state", h.getState().toString());
            // Whether the host is up and accepting applications: the same
            // test the classic host manager uses for start/stop.
            entry.put("started", h.getState().isAvailable());
            entry.put("self", Boolean.valueOf(h == installedHost));
            result.add(entry);
        }
        result.sort((a, b) -> String.valueOf(a.get("name")).compareTo(String.valueOf(b.get("name"))));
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
