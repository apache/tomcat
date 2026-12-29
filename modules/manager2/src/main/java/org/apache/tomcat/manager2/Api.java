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
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.catalina.Container;
import org.apache.catalina.Context;
import org.apache.catalina.Host;
import org.apache.tomcat.util.descriptor.web.SecurityCollection;
import org.apache.tomcat.util.descriptor.web.SecurityConstraint;
import org.apache.tomcat.util.json.JSONParser;
import org.apache.tomcat.util.json.TokenMgrError;


/**
 * Shared helpers for writing the JSON responses of the Manager2 API.
 */
public final class Api {


    /**
     * The jars of Tomcat that the Configuration page and the Cluster page need and that a Tomcat can be without, each
     * with a class that it has: clustering and the writer of the configuration are optional parts of a server.
     */
    private static final String[][] OPTIONAL_LIBRARIES =
            { { "org.apache.catalina.ha.CatalinaCluster", "catalina-ha.jar" },
                    { "org.apache.catalina.tribes.Channel", "catalina-tribes.jar" },
                    { "org.apache.catalina.storeconfig.StoreConfig", "catalina-storeconfig.jar" } };


    /**
     * The jars of {@link #OPTIONAL_LIBRARIES} that this server is without.
     *
     * @return their file names, none when all are there
     */
    static List<String> missingLibraries() {
        List<String> missing = new ArrayList<>();
        for (String[] library : OPTIONAL_LIBRARIES) {
            try {
                Class.forName(library[0], false, Api.class.getClassLoader());
            } catch (ClassNotFoundException | LinkageError e) {
                missing.add(library[1]);
            }
        }
        return missing;
    }


    /**
     * Answer that a jar is missing, when one is: what needs it cannot be done on this server, and the answer says
     * which jars to put back. Without it the answer was "not found" for the configuration, whose servlet the server
     * cannot load then, and an error of the server for the cluster.
     *
     * @param response the response
     *
     * @return {@code true} if the request was answered
     *
     * @throws IOException if the answer cannot be written
     */
    static boolean libraryMissing(HttpServletResponse response) throws IOException {
        List<String> missing = missingLibraries();
        if (missing.isEmpty()) {
            return false;
        }
        error(response, HttpServletResponse.SC_NOT_IMPLEMENTED, "LIBRARY_MISSING",
                Strings.sm().getString("manager2.librariesMissing", String.join(", ", missing)));
        return true;
    }


    /**
     * The host of an engine that a name leads to: the host with that name, or the host that has it as an alias. A
     * name leads to one host. Tomcat keeps the names of hosts and their aliases in lower case and maps each of them
     * once: a name that is taken is skipped without an error when it is given to a second host, so that host would
     * show the name without ever being reached under it.
     *
     * @param engine the engine of the hosts
     * @param name   the name, in any case
     *
     * @return the host that has the name, or {@code null} when the name is free
     */
    static Host hostWithName(Container engine, String name) {
        String wanted = name.toLowerCase(Locale.ENGLISH);
        for (Container child : engine.findChildren()) {
            if (child instanceof Host host) {
                if (wanted.equals(host.getName().toLowerCase(Locale.ENGLISH))) {
                    return host;
                }
                for (String alias : host.findAliases()) {
                    if (wanted.equals(alias.toLowerCase(Locale.ENGLISH))) {
                        return host;
                    }
                }
            }
        }
        return null;
    }


    /**
     * Whether a request can ask for a host by this name. The parser is the one that Tomcat reads the name in a request
     * with: a host whose name it does not read ({@code http://example.com}, {@code my host}), or reads as a name and
     * a port, is never reached.
     *
     * @param name the name, may be {@code null}
     *
     * @return {@code true} if the name can be the name of a host
     */
    static boolean isHostName(String name) {
        try {
            return name != null && org.apache.tomcat.util.http.parser.Host.parse(name) == -1;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }


    /**
     * Whether a name can be an alias of a host. Unlike the name of a host, an alias can stand for all the names of a
     * domain ({@code *.example.com}).
     *
     * @param alias the alias, may be {@code null}
     *
     * @return {@code true} if the name can be an alias
     */
    static boolean isHostAlias(String alias) {
        return isHostName(alias != null && alias.startsWith("*.") ? alias.substring(2) : alias);
    }


    /**
     * Whether a user may make a request to this web application, as far as the roles go. The security constraints of
     * the web application are read the way the container reads them: only the constraints of the URL pattern that
     * matches the request best apply (the exact path, else the longest path prefix, else an extension, else the
     * default pattern), and the user needs one of the roles they ask for. The roles are taken from the constraints
     * and not from their names.
     *
     * @param context   the context of this web application
     * @param path      the path of the request inside the web application, e.g. {@code /api/info}
     * @param method    the HTTP method of the request
     * @param holdsRole whether the user holds the role of the given name
     *
     * @return {@code true} if the constraints that apply to the request do not keep the user out
     */
    public static boolean mayCall(Context context, String path, String method, Predicate<String> holdsRole) {
        int best = -1;
        List<SecurityConstraint> applicable = new ArrayList<>();
        for (SecurityConstraint constraint : context.findConstraints()) {
            int quality = matchQuality(constraint, path, method);
            if (quality > best) {
                best = quality;
                applicable.clear();
            }
            if (quality >= 0 && quality == best) {
                applicable.add(constraint);
            }
        }
        boolean held = applicable.isEmpty();
        for (SecurityConstraint constraint : applicable) {
            if (!constraint.getAuthConstraint()) {
                // No roles are asked for: the request is open.
                held = true;
            } else if (constraint.findAuthRoles().length == 0) {
                // An empty list of roles keeps everybody out, whatever the other constraints say.
                return false;
            }
            for (String role : constraint.findAuthRoles()) {
                // "*" and "**" stand for the roles of the web application and for any signed-in user.
                held = held || "*".equals(role) || "**".equals(role) || holdsRole.test(role);
            }
        }
        return held;
    }


    /**
     * How well the URL patterns of a security constraint match a request: -1 for no match, and a higher number for a
     * better one, in the order of the Servlet specification.
     */
    private static int matchQuality(SecurityConstraint constraint, String path, String method) {
        int best = -1;
        for (SecurityCollection collection : constraint.findCollections()) {
            if (!collection.findMethod(method)) {
                continue;
            }
            for (String pattern : collection.findPatterns()) {
                int quality = -1;
                if (pattern.equals(path)) {
                    quality = Integer.MAX_VALUE;
                } else if (pattern.endsWith("/*")) {
                    String prefix = pattern.substring(0, pattern.length() - 2);
                    if (path.equals(prefix) || path.startsWith(prefix + "/")) {
                        quality = pattern.length();
                    }
                } else if (pattern.startsWith("*.")) {
                    if (path.substring(path.lastIndexOf('/') + 1).endsWith(pattern.substring(1))) {
                        quality = 1;
                    }
                } else if ("/".equals(pattern)) {
                    quality = 0;
                }
                best = Math.max(best, quality);
            }
        }
        return best;
    }


    /**
     * Read the JSON object of a request body. An empty body is an empty object.
     * <p>
     * A body that is not valid JSON is reported with a message of its own, never with the message of the parser: that
     * message quotes the text the parser has read so far, and a request body holds passwords (of a user, a keystore,
     * a database), so the text would end up in the answer and, where the failure is logged, in the log. The parser
     * also reports part of what it finds with an {@code Error} (an unknown escape, a raw tab or line break in a
     * string, a body that ends inside a string), which a handler for exceptions does not catch: the request would end
     * in the error page of the container, with that text on it and in the log.
     *
     * @param request the servlet request
     *
     * @return the parsed object
     *
     * @throws IOException              if the body cannot be read
     * @throws IllegalArgumentException if the body is not a JSON object
     */
    public static Map<String, Object> readJson(HttpServletRequest request) throws IOException {
        String body = new String(request.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (body.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return new JSONParser(body).parseObject();
        } catch (Exception | TokenMgrError e) {
            throw new InvalidJson(Strings.sm().getString("manager2.invalidJsonBody"));
        }
    }


    /**
     * Write an arbitrary JSON payload (a {@code Map} produced by the API layer).
     *
     * @param response the servlet response
     * @param payload  the JSON payload
     *
     * @throws IOException if a write error occurs
     */
    public static void json(HttpServletResponse response, Object payload) throws IOException {
        response.setStatus(HttpServletResponse.SC_OK);
        headers(response);
        String body = Json.write(payload);
        // Set the content length so that the response is never sent with
        // chunked transfer encoding, which breaks simple HTTP clients.
        response.setContentLength(body.getBytes(StandardCharsets.UTF_8).length);
        response.getWriter().print(body);
    }


    /**
     * Write a successful mutation result envelope.
     *
     * @param response the servlet response
     * @param message  the (localized) result message
     *
     * @throws IOException if a write error occurs
     */
    public static void ok(HttpServletResponse response, String message) throws IOException {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ok", Boolean.TRUE);
        payload.put("message", message);
        json(response, payload);
    }


    /**
     * Write an error envelope.
     *
     * @param response the servlet response
     * @param status   the HTTP status code
     * @param code     the machine readable error code
     * @param message  the (localized) error message
     *
     * @throws IOException if a write error occurs
     */
    public static void error(HttpServletResponse response, int status, String code, String message) throws IOException {
        error(response, status, code, message, Map.of());
    }


    /**
     * Write an error envelope that says more than its message.
     *
     * @param response the servlet response
     * @param status   the HTTP status code
     * @param code     the machine readable error code
     * @param message  the (localized) error message
     * @param details  the other fields of the answer
     *
     * @throws IOException if a write error occurs
     */
    static void error(HttpServletResponse response, int status, String code, String message,
            Map<String, Object> details) throws IOException {
        Audit.error(code);
        response.setStatus(status);
        headers(response);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ok", Boolean.FALSE);
        payload.put("error", code);
        payload.put("message", message);
        payload.putAll(details);
        String body = Json.write(payload);
        response.setContentLength(body.getBytes(StandardCharsets.UTF_8).length);
        response.getWriter().print(body);
    }


    /**
     * The answer of the API for a status that the server, and no servlet of the API, has decided on: the same
     * envelope as every other error, with a code and a message for the status.
     *
     * @param response the servlet response
     * @param status   the HTTP status
     * @param method   the method of the request
     *
     * @throws IOException if writing the response fails
     */
    static void errorOfStatus(HttpServletResponse response, int status, String method) throws IOException {
        if (status == HttpServletResponse.SC_FORBIDDEN) {
            error(response, status, "FORBIDDEN", Strings.sm().getString("manager2.forbidden"));
        } else if (status == HttpServletResponse.SC_NOT_FOUND) {
            notFound(response);
        } else if (status == HttpServletResponse.SC_METHOD_NOT_ALLOWED) {
            error(response, status, "METHOD_NOT_ALLOWED", Strings.sm().getString("manager2.methodNotAllowed", method));
        } else if (status >= HttpServletResponse.SC_INTERNAL_SERVER_ERROR) {
            error(response, status, "INTERNAL_ERROR", Strings.sm().getString("manager2.internalError"));
        } else {
            error(response, status, "REQUEST_REFUSED",
                    Strings.sm().getString("manager2.requestRefused", Integer.valueOf(status)));
        }
    }


    /**
     * A request body that is not JSON. It is an {@link IllegalArgumentException} like the other things that can be
     * wrong with what a request sends, and a kind of its own so that the answer can say which it was.
     */
    static final class InvalidJson extends IllegalArgumentException {

        @Serial
        private static final long serialVersionUID = 1L;

        InvalidJson(String message) {
            super(message);
        }
    }


    /**
     * The text of a result as the classic manager servlet wrote it, without what it did to it for an HTML page: in
     * the messages about an application that is not there it escapes the path that the request named, and a solidus
     * is one of the characters it escapes. This API hands out plain text, which a client shows as it is.
     *
     * @param escaped the text, or {@code null}
     *
     * @return the plain text
     */
    static String plainText(String escaped) {
        if (escaped == null || escaped.indexOf('&') < 0) {
            return escaped;
        }
        // The ampersand last: an escaped "&lt;" is "&amp;lt;" and is to end as "&lt;".
        return escaped.replace("&lt;", "<").replace("&gt;", ">").replace("&#39;", "'").replace("&quot;", "\"")
                .replace("&#47;", "/").replace("&amp;", "&");
    }


    /**
     * Write a 404 error envelope.
     *
     * @param response the servlet response
     *
     * @throws IOException if a write error occurs
     */
    public static void notFound(HttpServletResponse response) throws IOException {
        error(response, HttpServletResponse.SC_NOT_FOUND, "NOT_FOUND",
                Strings.sm().getString("manager2.notFound"));
    }


    private static void headers(HttpServletResponse response) {
        response.setContentType("application/json; charset=" + Constants.CHARSET);
        response.setCharacterEncoding(Constants.CHARSET);
        response.setHeader("Cache-Control", "no-store");
    }


    private Api() {
        // Utility class, do not instantiate
    }
}
