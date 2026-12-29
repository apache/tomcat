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
import java.io.PrintWriter;
import java.io.Serial;
import java.io.StringWriter;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.servlet.http.Part;

import org.apache.catalina.Context;
import org.apache.catalina.Session;
import org.apache.catalina.manager.HTMLManagerServlet;
import org.apache.catalina.manager.util.SessionUtils;
import org.apache.catalina.util.ContextName;
import org.apache.tomcat.util.http.InvalidParameterException;
import org.apache.tomcat.util.http.fileupload.impl.SizeException;
import org.apache.tomcat.util.res.StringManager;


/**
 * The Manager2 web application API. Delegates the actual operations to the inherited implementation from
 * {@link HTMLManagerServlet} and {@link org.apache.catalina.manager.ManagerServlet}, and exposes them as a JSON API.
 */
public class AppsApiServlet extends HTMLManagerServlet {


    @Serial
    private static final long serialVersionUID = 1L;

    private transient StartFailures startFailures;


    @Override
    public void init() throws ServletException {
        super.init();
        startFailures = new StartFailures(host);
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
        try {
            doGetInternal(request, response);
        } catch (IllegalArgumentException e) {
            badRequest(response, e);
        }
    }


    private void doGetInternal(HttpServletRequest request, HttpServletResponse response) throws IOException {

        String path = path(request);

        if (path.equals("/api/apps")) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("apps", apps());
            Api.json(response, payload);
        } else if (path.matches("/api/apps/.+/sessions")) {
            handleSessionsList(request, response, contextName(request));
        } else if (path.matches("/api/apps/.+/sessions/[^/]+")) {
            handleSessionDetail(request, response, contextName(request));
        } else if (path.equals("/api/ssl/ciphers")) {
            Api.json(response, TlsConnectors.describe(host, TlsConnectors.Part.CIPHERS, legacySm(request)));
        } else if (path.equals("/api/ssl/certs")) {
            Api.json(response, TlsConnectors.describe(host, TlsConnectors.Part.CERTIFICATES, legacySm(request)));
        } else if (path.equals("/api/ssl/trusted")) {
            Api.json(response, TlsConnectors.describe(host, TlsConnectors.Part.TRUSTED, legacySm(request)));
        } else if (path.equals("/api/leaks")) {
            // Looking for leaks runs a full garbage collection: it is asked for with a POST, as in the classic
            // manager, and so with the token of the session.
            Api.errorOfStatus(response, HttpServletResponse.SC_METHOD_NOT_ALLOWED, request.getMethod());
        } else if (path.equals("/api/resources")) {
            StringWriter writer = new StringWriter();
            try (PrintWriter pw = new PrintWriter(writer)) {
                super.resources(pw, request.getParameter("type"), legacySm(request));
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            // The legacy resources() method writes a human readable status
            // message as its first line (for example "OK - Listed global
            // resources of all types") before the resource entries. That
            // line is a presentation artifact of the classic manager's HTML
            // page, not a resource, so it is dropped from the payload.
            payload.put("resources", dropFirstLine(writer.toString()));
            Api.json(response, payload);
        } else if (path.equals("/api/diagnostics/vminfo")) {
            StringWriter writer = new StringWriter();
            try (PrintWriter pw = new PrintWriter(writer)) {
                super.vmInfo(pw, legacySm(request), request.getLocales());
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("info", writer.toString());
            Api.json(response, payload);
        } else if (path.equals("/api/diagnostics/threaddump")) {
            StringWriter writer = new StringWriter();
            try (PrintWriter pw = new PrintWriter(writer)) {
                super.threadDump(pw, legacySm(request), request.getLocales());
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("dump", writer.toString());
            Api.json(response, payload);
        } else {
            Api.notFound(response);
        }
    }


    @Override
    public void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
        try {
            doPostInternal(request, response);
        } catch (IllegalArgumentException e) {
            badRequest(response, e);
        }
    }


    private void doPostInternal(HttpServletRequest request, HttpServletResponse response) throws IOException {

        String path = path(request);

        if (path.equals("/api/apps/deploy")) {
            handleDeploy(request, response);
        } else if (path.equals("/api/apps/upload")) {
            handleUpload(request, response);
        } else if (path.matches("/api/apps/.+/start")) {
            handleLifecycle(request, response, contextName(request), "start");
        } else if (path.matches("/api/apps/.+/stop")) {
            handleLifecycle(request, response, contextName(request), "stop");
        } else if (path.matches("/api/apps/.+/reload")) {
            handleLifecycle(request, response, contextName(request), "reload");
        } else if (path.matches("/api/apps/.+/expire")) {
            handleExpire(request, response, contextName(request));
        } else if (path.matches("/api/apps/.+/sessions/invalidate")) {
            handleInvalidate(request, response, contextName(request));
        } else if (path.matches("/api/apps/.+/sessions/attributes/remove")) {
            handleRemoveAttribute(request, response, contextName(request));
        } else if (path.equals("/api/ssl/reload")) {
            handleSslReload(request, response);
        } else if (path.equals("/api/leaks")) {
            StringWriter writer = new StringWriter();
            try (PrintWriter pw = new PrintWriter(writer)) {
                super.findleaks(false, pw, legacySm(request));
            }
            List<String> leaks = new ArrayList<>();
            for (String line : writer.toString().split("\\R")) {
                if (!line.isEmpty()) {
                    leaks.add(line);
                }
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("leaks", leaks);
            Api.json(response, payload);
        } else {
            Api.notFound(response);
        }
    }


    /**
     * The classic manager, which this servlet is built on, takes an application as the body of a PUT request (for
     * its Ant tasks). This API has its own two ways to deploy. Left as inherited, a PUT would store a body of any
     * size as an application and deploy it, and answer in plain text with the status 200 whatever happened.
     */
    @Override
    public void doPut(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setHeader("Allow", "GET, POST, DELETE");
        Api.error(response, HttpServletResponse.SC_METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED",
                Strings.sm().getString("manager2.methodNotAllowed", "PUT"));
    }


    @Override
    public void doDelete(HttpServletRequest request, HttpServletResponse response) throws IOException {
        try {
            doDeleteInternal(request, response);
        } catch (IllegalArgumentException e) {
            badRequest(response, e);
        }
    }


    private void doDeleteInternal(HttpServletRequest request, HttpServletResponse response) throws IOException {

        String path = path(request);

        // Undeploy is the only DELETE operation. A request that carries free text (such as the name of a session
        // attribute) in its path can be turned into this one by URL normalization, so such text is sent in the
        // request body instead.
        if (isApplication(path, request.getParameter("path"))) {
            handleUndeploy(request, response, contextName(request));
        } else {
            Api.notFound(response);
        }
    }


    /**
     * Whether the request path names an application and nothing else. Undeploy stops the application and deletes its
     * files, so only such a path may trigger it. Any other path is not an undeploy request, however it came to have
     * that form.
     *
     * @param path        the request path
     * @param contextPath the value of the {@code path} request parameter, may be {@code null}
     *
     * @return {@code true} if the path is a single segment below {@code /api/apps/} or, for a context path with
     *             several segments on a connector that decodes {@code %2F}, exactly that context path
     */
    private static boolean isApplication(String path, String contextPath) {
        if (path.matches("/api/apps/[^/]+")) {
            return true;
        }
        return contextPath != null && contextPath.matches("(/[^/]+){2,}") && path.equals("/api/apps" + contextPath);
    }


    // -------------------------------------------------------------- Actions


    private List<Map<String, Object>> apps() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Context context : StatusSnapshot.applications(host)) {
            Map<String, Object> app = StatusSnapshot.nameOf(host, context);
            app.put("docBase", context.getDocBase());
            app.put("available", Boolean.valueOf(context.getState().isAvailable()));
            app.put("state", startFailures.stateOf(context));
            if (startFailures.isFailed(context)) {
                app.put("log", StartFailures.log(host, context));
            }
            org.apache.catalina.Manager manager = context.getManager();
            if (manager != null) {
                app.put("sessions", Integer.valueOf(manager.getActiveSessions()));
                app.put("sessionTimeout", Integer.valueOf(context.getSessionTimeout()));
            } else {
                app.put("sessions", 0);
                app.put("sessionTimeout", null);
            }
            try {
                app.put("deployed", Boolean.valueOf(isDeployed(context.getName())));
            } catch (Exception e) {
                app.put("deployed", Boolean.FALSE);
            }
            app.put("self", Boolean.valueOf(context.getName().equals(this.context.getName())));
            result.add(app);
        }
        return result;
    }


    private void handleLifecycle(HttpServletRequest request, HttpServletResponse response, ContextName cn,
            String action) throws IOException {
        try {
            Context application = applicationOf(cn, response);
            if (application == null) {
                return;
            }
            // An application that is not running cannot be reloaded. Asked to, the inherited operation answers with
            // the exception it ran into, class name and all.
            if ("reload".equals(action) && !application.getState().isAvailable()) {
                Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "NOT_RUNNING",
                        Strings.sm().getString("manager2.appNotRunning", cn.getDisplayName()));
                return;
            }
            String message = invoke(pw -> {
                switch (action) {
                    case "start" -> super.start(pw, cn, resultSm());
                    case "stop" -> super.stop(pw, cn, resultSm());
                    case "reload" -> super.reload(pw, cn, resultSm());
                    default -> {
                    }
                }
            });
            // The inherited reload reports a success whether or not the application is running again afterwards.
            if (!"stop".equals(action) && startFailures.isFailed(application)) {
                Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "NOT_STARTED",
                        Strings.sm().getString("manager2.appNotStarted", cn.getDisplayName()));
                return;
            }
            sendResult(response, message);
        } catch (IllegalArgumentException e) {
            badRequest(response, e);
        }
    }


    private void handleUndeploy(HttpServletRequest request, HttpServletResponse response, ContextName cn)
            throws IOException {
        try {
            if (applicationOf(cn, response) == null) {
                return;
            }
            String message = invoke(pw -> super.undeploy(pw, cn, resultSm()));
            sendResult(response, message);
        } catch (IllegalArgumentException e) {
            badRequest(response, e);
        }
    }


    private void handleExpire(HttpServletRequest request, HttpServletResponse response, ContextName cn)
            throws IOException {
        try {
            if (applicationOf(cn, response) == null) {
                return;
            }
            Map<String, Object> body = Api.readJson(request);
            int idle = -1;
            Object idleValue = body.get("idle");
            Audit.detail("idle", idleValue);
            if (idleValue != null) {
                // Whole minutes. A number that is cut down to fit ends more than was asked for: half a minute, and
                // a number too large to hold, would become zero, and zero minutes ends every session.
                Integer minutes = wholeNumber(idleValue);
                if (minutes == null) {
                    Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "INVALID_VALUE",
                            Strings.sm().getString("manager2.idleInvalid"));
                    return;
                }
                idle = minutes.intValue();
            }
            int idleFinal = idle;
            String message = invoke(pw -> super.sessions(pw, cn, idleFinal, resultSm()));
            sendResult(response, message);
        } catch (IllegalArgumentException e) {
            badRequest(response, e);
        }
    }


    private void handleDeploy(HttpServletRequest request, HttpServletResponse response) throws IOException {
        try {
            Map<String, Object> body = Api.readJson(request);

            String config = string(body.get("config"));
            String war = string(body.get("war"));
            boolean replace = booleanValue(body.get("replace"), false);

            ContextName cn;
            String pathValue = string(body.get("path"));
            if (pathValue != null && !pathValue.isEmpty()) {
                cn = new ContextName(pathValue, string(body.get("version")));
            } else if (config != null && !config.isEmpty()) {
                cn = ContextName.extractFromPath(config);
            } else if (war != null && !war.isEmpty()) {
                cn = ContextName.extractFromPath(war);
            } else {
                Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "INVALID_PATH",
                        Strings.sm().getString("manager2.missingPath"));
                return;
            }

            Audit.detail("application", cn.getDisplayName());
            if (isNoPath(cn, response) || isSelf(cn, response)) {
                return;
            }
            String message = invoke(pw -> super.deploy(pw, config, cn, war, replace, resultSm()));
            sendResult(response, message);
        } catch (IllegalArgumentException e) {
            badRequest(response, e);
        }
    }


    /**
     * The application that a request is for, when the host has it. The request is answered here when it names no
     * application (400) and when it names one that is not there (404): left to the classic manager, which does the
     * work, the second was a line of text that begins with FAIL and so a 400 like every other failure.
     *
     * @return the application, or {@code null} when the request has been answered
     */
    private Context applicationOf(ContextName cn, HttpServletResponse response) throws IOException {
        if (cn == null) {
            Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "INVALID_PATH",
                    Strings.sm().getString("manager2.missingPath"));
            return null;
        }
        if (host.findChild(cn.getName()) instanceof Context found) {
            return found;
        }
        Api.error(response, HttpServletResponse.SC_NOT_FOUND, "APP_NOT_FOUND",
                Strings.sm().getString("manager2.appNotFound", cn.getDisplayName()));
        return null;
    }


    /**
     * The answer to a request that cannot be read: by its kind, a body that is not JSON or something else, which is
     * an address that does not name one application.
     */
    private static void badRequest(HttpServletResponse response, IllegalArgumentException e) throws IOException {
        Api.error(response, HttpServletResponse.SC_BAD_REQUEST,
                e instanceof Api.InvalidJson ? "INVALID_JSON" : "INVALID_PATH", e.getMessage());
    }


    /**
     * Refuse a deployment to something that is not the path of an application (a path with {@code ..} in it, for
     * example), in the words of this API. The classic manager, which does the deployment, refuses it as well, in
     * text that is made for an HTML page.
     *
     * @return {@code true} when the request was refused and answered
     */
    private boolean isNoPath(ContextName cn, HttpServletResponse response) throws IOException {
        if (cn.isPathValid()) {
            return false;
        }
        Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "INVALID_PATH",
                Strings.sm().getString("manager2.pathInvalid", cn.getPath()));
        return true;
    }


    /**
     * Refuse a deployment to the path of this web application. The manager does not stop, reload or undeploy itself,
     * and it is not replaced through itself either: the new archive would be written over the application that is
     * handling the request, and with one that does not start the manager is gone, and with it the way to put it
     * back. It is replaced from outside, by its files on the server.
     *
     * @return {@code true} when the request was refused and answered
     */
    private boolean isSelf(ContextName cn, HttpServletResponse response) throws IOException {
        if (!cn.getName().equals(context.getName())) {
            return false;
        }
        Api.error(response, HttpServletResponse.SC_FORBIDDEN, "SELF_COMPONENT",
                Strings.sm().getString("manager2.deploySelf", cn.getDisplayName()));
        return true;
    }


    private void handleUpload(HttpServletRequest request, HttpServletResponse response) throws IOException {
        try {
            String type = request.getContentType();
            if (type == null || !type.toLowerCase(Locale.ENGLISH).startsWith("multipart/form-data")) {
                Api.error(response, HttpServletResponse.SC_UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE",
                        Strings.sm().getString("manager2.uploadNotMultipart"));
                return;
            }
            Part warPart;
            try {
                warPart = request.getPart("war");
            } catch (InvalidParameterException e) {
                // The server did not take the request, and says with which status it would have answered it. For a
                // file or a request over the limits of this servlet (multipart-config in web.xml) that is 413.
                if (e.getErrorCode() != HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE) {
                    throw e;
                }
                String message = e.getCause() instanceof SizeException size ?
                        Strings.sm().getString("manager2.uploadTooLarge", sizeText(size.getPermittedSize())) :
                        Strings.sm().getString("manager2.uploadNotTaken");
                Api.error(response, HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE, "UPLOAD_TOO_LARGE", message);
                return;
            }
            if (warPart == null) {
                Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "UPLOAD_NO_FILE",
                        Strings.sm().getString("manager2.uploadNoFile"));
                return;
            }
            String filename = warPart.getSubmittedFileName();
            if (filename == null || !filename.toLowerCase(Locale.ENGLISH).endsWith(".war")) {
                Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "UPLOAD_NOT_WAR",
                        Strings.sm().getString("manager2.uploadNotWar", filename));
                return;
            }
            int slash = Math.max(filename.lastIndexOf('/'), filename.lastIndexOf('\\'));
            if (slash >= 0) {
                filename = filename.substring(slash + 1);
            }

            String pathParam = request.getParameter("path");
            ContextName cn;
            if (pathParam != null && !pathParam.isEmpty()) {
                cn = new ContextName(pathParam, request.getParameter("version"));
            } else {
                cn = new ContextName(filename, true);
            }

            String name = cn.getName();
            Audit.detail("application", cn.getDisplayName());
            if (isNoPath(cn, response) || isSelf(cn, response)) {
                return;
            }
            boolean replace = "true".equals(request.getParameter("replace"));
            Context existing = (Context) host.findChild(name);
            if (existing != null && !replace) {
                Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "ALREADY_DEPLOYED",
                        Strings.sm().getString("manager2.alreadyDeployed", cn.getDisplayName()));
                return;
            }

            File appBase = host.getAppBaseFile();
            File deployedWar = new File(appBase, cn.getBaseName() + ".war");
            if (!pathCheck(deployedWar, appBase, response)) {
                return;
            }
            File target = replace ? new File(deployedWar.getAbsolutePath() + ".tmp") : deployedWar;
            if (!replace && target.exists()) {
                Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "WAR_EXISTS",
                        Strings.sm().getString("manager2.uploadWarExists", deployedWar.getName()));
                return;
            }

            if (tryAddServiced(name)) {
                try {
                    warPart.write(target.getAbsolutePath());
                    if (replace) {
                        if (deployedWar.exists() && !deployedWar.delete()) {
                            Api.error(response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "DELETE_FAILED",
                                    Strings.sm().getString("manager2.uploadDeleteFailed", deployedWar));
                            return;
                        }
                        if (!target.renameTo(deployedWar)) {
                            Api.error(response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "RENAME_FAILED",
                                    Strings.sm().getString("manager2.uploadRenameFailed", target, deployedWar));
                            return;
                        }
                    }
                } finally {
                    removeServiced(name);
                }
                check(name);
            } else {
                Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "IN_SERVICE",
                        Strings.sm().getString("manager2.contextInService", cn.getDisplayName()));
                return;
            }

            // An upload is done when the application runs. When it does not, the answer is an error that says so:
            // answered as a success, the page would show the failure as good news, and a script that looks at the
            // status would take the deployment for done.
            Context deployed = (Context) host.findChild(name);
            if (deployed != null && deployed.getConfigured() && deployed.getState().isAvailable()) {
                Api.ok(response, Strings.sm().getString("manager2.deployed", cn.getDisplayName()));
            } else if (deployed != null) {
                Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "NOT_STARTED",
                        Strings.sm().getString("manager2.deployedNotStarted", cn.getDisplayName()));
            } else {
                Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "DEPLOY_FAILED",
                        Strings.sm().getString("manager2.deployFailed", cn.getDisplayName()));
            }
        } catch (IllegalArgumentException e) {
            badRequest(response, e);
        } catch (Exception e) {
            log(Strings.sm().getString("manager2.error.upload"), e);
            Api.error(response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "UPLOAD_FAILED",
                    Strings.sm().getString("manager2.uploadFailed", e.getMessage()));
        }
    }


    /**
     * A size as a person writes it: in MiB when it is a whole number of them, as the limits of a server usually are.
     */
    private static String sizeText(long bytes) {
        long mebibyte = 1024L * 1024L;
        return bytes > 0 && bytes % mebibyte == 0 ? (bytes / mebibyte) + " MiB" : bytes + " bytes";
    }


    private void handleSessionsList(HttpServletRequest request, HttpServletResponse response, ContextName cn)
            throws IOException {
        try {
            if (applicationOf(cn, response) == null) {
                return;
            }
            // An application can have more sessions than a page can show: with a limit only the first ones are sent.
            int limit = number(request.getParameter("limit"), Integer.MAX_VALUE);
            if (limit < 1) {
                Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "INVALID_VALUE",
                        Strings.sm().getString("manager2.limitInvalid"));
                return;
            }
            int idle = number(request.getParameter("idle"), 0);
            if (idle < 0) {
                Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "INVALID_VALUE",
                        Strings.sm().getString("manager2.idleInvalid"));
                return;
            }
            StringManager smClient = legacySm(request);
            List<Session> sessions = getSessionsForName(cn, smClient);
            int all = sessions.size();
            String find = request.getParameter("find");
            if (find != null && !find.isBlank()) {
                // The user, as the list shows it, or a part of the id
                String wanted = find.strip().toLowerCase(Locale.ENGLISH);
                sessions.removeIf(session -> !hasText(session, wanted));
            }
            if (idle > 0) {
                // The sessions that handleExpire() ends for the same number of minutes, so that a client can say
                // how many these are before it asks for that. The time is taken as ManagerServlet.sessions() does.
                sessions.removeIf(session -> session.getIdleTimeInternal() / 1000L < idle * 60L);
            }

            String sortBy = request.getParameter("sort");
            String orderBy = null;
            if (sortBy != null && !sortBy.strip().isEmpty()) {
                Comparator<Session> comparator = getComparator(sortBy);
                if (comparator != null) {
                    boolean asc = !"DESC".equalsIgnoreCase(request.getParameter("order"));
                    if (!asc) {
                        comparator = Collections.reverseOrder(comparator);
                    }
                    try {
                        sessions.sort(comparator);
                    } catch (IllegalStateException ise) {
                        // At least one session was invalidated while sorting
                    }
                    orderBy = asc ? "ASC" : "DESC";
                }
            }

            List<Map<String, Object>> result = new ArrayList<>();
            for (Session session : sessions) {
                if (result.size() == limit) {
                    break;
                }
                try {
                    result.add(sessionToJson(session));
                } catch (IllegalStateException e) {
                    // The session ended after the list was taken: it no longer says when it was created or used,
                    // and it is no session to list any more.
                }
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("path", cn.getPath());
            payload.put("sort", sortBy);
            payload.put("order", orderBy);
            payload.put("all", Integer.valueOf(all));
            payload.put("total", Integer.valueOf(sessions.size()));
            payload.put("sessions", result);
            Api.json(response, payload);
        } catch (IllegalArgumentException e) {
            badRequest(response, e);
        }
    }


    private void handleSessionDetail(HttpServletRequest request, HttpServletResponse response, ContextName cn)
            throws IOException {
        try {
            if (applicationOf(cn, response) == null) {
                return;
            }
            String path = path(request);
            int index = path.lastIndexOf("/sessions/");
            if (index < 0) {
                Api.notFound(response);
                return;
            }
            String sessionId = path.substring(index + "/sessions/".length());

            Session session = getSessionForNameAndId(cn, sessionId, legacySm(request));
            if (session == null) {
                Api.error(response, HttpServletResponse.SC_NOT_FOUND, "SESSION_NOT_FOUND",
                        Strings.sm().getString("manager2.sessionNotFound", sessionId));
                return;
            }
            Map<String, Object> payload;
            try {
                payload = sessionToJson(session);
                payload.put("attributes", attributesToJson(session));
            } catch (IllegalStateException e) {
                // The session ended since it was looked up.
                Api.error(response, HttpServletResponse.SC_NOT_FOUND, "SESSION_NOT_FOUND",
                        Strings.sm().getString("manager2.sessionNotFound", sessionId));
                return;
            }
            Api.json(response, payload);
        } catch (IllegalArgumentException e) {
            badRequest(response, e);
        }
    }


    private void handleInvalidate(HttpServletRequest request, HttpServletResponse response, ContextName cn)
            throws IOException {
        try {
            if (applicationOf(cn, response) == null) {
                return;
            }
            Map<String, Object> body = Api.readJson(request);
            List<String> ids = new ArrayList<>();
            if (body.get("ids") instanceof List<?> list) {
                for (Object item : list) {
                    ids.add(String.valueOf(item));
                }
            }
            // How many, not which: the id of a session is what gives access to it.
            Audit.detail("sessions", Integer.valueOf(ids.size()));
            int count = invalidateSessions(cn, ids.toArray(new String[0]), legacySm(request));
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("ok", Boolean.TRUE);
            payload.put("count", Integer.valueOf(count));
            payload.put("message", Strings.sm().getString("manager2.sessionsInvalidated", Integer.valueOf(count)));
            Api.json(response, payload);
        } catch (IllegalArgumentException e) {
            badRequest(response, e);
        }
    }


    private void handleRemoveAttribute(HttpServletRequest request, HttpServletResponse response, ContextName cn)
            throws IOException {
        try {
            if (applicationOf(cn, response) == null) {
                return;
            }
            // The session id and the attribute name are free text. An attribute can be named "", ".." or "a/b", none
            // of which survives as a segment of the request path, so both are read from the request body.
            Map<String, Object> body;
            try {
                body = Api.readJson(request);
            } catch (IllegalArgumentException e) {
                badRequest(response, e);
                return;
            }
            if (!(body.get("id") instanceof String sessionId) || !(body.get("name") instanceof String attributeName)) {
                Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "MISSING_FIELD",
                        Strings.sm().getString("manager2.attributeMissing"));
                return;
            }
            Audit.detail("attribute", attributeName);

            boolean removed;
            try {
                removed = removeSessionAttribute(cn, sessionId, attributeName, legacySm(request));
            } catch (IllegalStateException e) {
                // The session ended since it was listed: it has no attributes to ask for any more.
                Api.error(response, HttpServletResponse.SC_NOT_FOUND, "SESSION_NOT_FOUND",
                        Strings.sm().getString("manager2.sessionNotFound", sessionId));
                return;
            }
            if (removed) {
                Api.ok(response, Strings.sm().getString("manager2.attributeRemoved", attributeName));
            } else {
                Api.error(response, HttpServletResponse.SC_NOT_FOUND, "ATTRIBUTE_NOT_FOUND",
                        Strings.sm().getString("manager2.attributeNotFound", attributeName));
            }
        } catch (IllegalArgumentException e) {
            badRequest(response, e);
        }
    }


    private void handleSslReload(HttpServletRequest request, HttpServletResponse response) throws IOException {
        try {
            Map<String, Object> body = Api.readJson(request);
            String tlsHostName = string(body.get("tlsHostName"));
            if (tlsHostName != null && tlsHostName.isBlank()) {
                tlsHostName = null;
            }
            if (!TlsConnectors.isUsed(host)) {
                Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "NO_TLS",
                        Strings.sm().getString("manager2.tlsNone"));
                return;
            }
            TlsConnectors.Reload reload = TlsConnectors.reload(host, tlsHostName);
            if (reload.read().isEmpty() && reload.failed().isEmpty()) {
                Api.error(response, HttpServletResponse.SC_NOT_FOUND, "TLS_HOST_NOT_FOUND",
                        Strings.sm().getString("manager2.tlsHostNotFound", tlsHostName));
                return;
            }
            List<String> problems = new ArrayList<>();
            reload.failed().forEach(
                    (name, reason) -> problems.add(
                            Strings.sm().getString("manager2.tlsNotRead", tlsHost(name), reason)));
            if (!problems.isEmpty()) {
                String message = String.join(" ", problems);
                log(message);
                Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "OPERATION_FAILED", message);
            } else if (tlsHostName == null) {
                Api.ok(response, Strings.sm().getString("manager2.tlsReadAll"));
            } else {
                Api.ok(response, Strings.sm().getString("manager2.tlsRead", tlsHost(tlsHostName)));
            }
        } catch (IllegalArgumentException e) {
            badRequest(response, e);
        }
    }


    /**
     * A TLS host name as the page has it: the settings for no name of their own have one that nobody gave them.
     */
    private static String tlsHost(String name) {
        return TlsConnectors.ANY_HOST.equalsIgnoreCase(name) ?
                Strings.sm().getString("manager2.tlsAnyHost") : name;
    }


    // ------------------------------------------------------------- Helpers


    /**
     * The value of a JSON number that is a whole number an {@code int} can hold, or {@code null} for any other value.
     * The parser hands out numbers of any size and with fractions.
     */
    private static Integer wholeNumber(Object value) {
        if (!(value instanceof Number number)) {
            return null;
        }
        try {
            return Integer.valueOf(new BigDecimal(number.toString()).intValueExact());
        } catch (ArithmeticException | NumberFormatException e) {
            return null;
        }
    }


    /**
     * The number that a parameter of a request gives, another one when the request does not have the parameter, and -1
     * when what it says is no number.
     */
    private static int number(String value, int without) {
        if (value == null) {
            return without;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return -1;
        }
    }


    private Map<String, Object> sessionToJson(Session session) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", session.getId());
        result.put("creationTime", Long.valueOf(session.getCreationTime()));
        result.put("lastAccessedTime", Long.valueOf(session.getLastAccessedTime()));
        result.put("maxInactiveInterval", Integer.valueOf(session.getMaxInactiveInterval()));
        HttpSession httpSession = session.getSession();
        result.put("active", Boolean.valueOf(httpSession != null));
        result.put("isNew", Boolean.valueOf(httpSession != null && httpSession.isNew()));
        // Guessed as the classic manager guesses them, and taken before its helper for HTML pages (JspHelper)
        // escapes them: a client of this API shows a text as it is.
        result.put("locale", text(SessionUtils.guessLocaleFromSession(session)));
        result.put("user", text(SessionUtils.guessUserFromSession(session)));
        return result;
    }


    private static boolean hasText(Session session, String wanted) {
        return session.getIdInternal().toLowerCase(Locale.ENGLISH).contains(wanted) ||
                text(SessionUtils.guessUserFromSession(session)).toLowerCase(Locale.ENGLISH).contains(wanted);
    }


    /**
     * The text of a value, and no text for none and for a value that fails at giving its text.
     */
    private static String text(Object value) {
        try {
            return value == null ? "" : String.valueOf(value);
        } catch (RuntimeException e) {
            return "";
        }
    }


    private List<Map<String, Object>> attributesToJson(Session session) {
        List<Map<String, Object>> result = new ArrayList<>();
        HttpSession httpSession = session.getSession();
        if (httpSession == null) {
            return result;
        }
        for (String name : Collections.list(httpSession.getAttributeNames())) {
            Object value = httpSession.getAttribute(name);
            Map<String, Object> attribute = new LinkedHashMap<>();
            attribute.put("name", name);
            attribute.put("class", value != null ? value.getClass().getName() : null);
            String text;
            boolean unreadable = false;
            try {
                text = value == null ? null : String.valueOf(value);
            } catch (Exception e) {
                // The value fails to say what it is (an object of a persistence layer that has lost its connection
                // is the usual case). The other attributes of the session are shown, and this one says so in the
                // place of its value: it can still be removed.
                text = Strings.sm().getString("manager2.attributeUnreadable", e.getClass().getName());
                unreadable = true;
            }
            if (text != null && text.length() > 500) {
                text = text.substring(0, 500) + "...";
            }
            attribute.put("value", text);
            if (unreadable) {
                attribute.put("unreadable", Boolean.TRUE);
            }
            result.add(attribute);
        }
        result.sort((a, b) -> String.valueOf(a.get("name")).compareTo(String.valueOf(b.get("name"))));
        return result;
    }


    private static String path(HttpServletRequest request) {
        String path = request.getServletPath();
        String info = request.getPathInfo();
        if (info != null && !info.isEmpty()) {
            path = path + info;
        }
        return path;
    }


    /**
     * The application that a request is for. It is named in the address, by the name that its files have (the base
     * name: {@code ROOT}, {@code shop#admin}, {@code shop##2}), and it can be named by the {@code path} and
     * {@code version} parameters as well, which is how the pages name it. Named twice, it has to be the same
     * application: the parameters used to win without a word, so that a request whose address named one
     * application acted on another.
     * <p>
     * Nothing is decoded here. The server has decoded the address and the parameters, and decoding them a second
     * time made a space of a plus sign in a context path.
     *
     * @return the application, or {@code null} when the request names none
     *
     * @throws IllegalArgumentException when the address and the parameters name different applications
     */
    private ContextName contextName(HttpServletRequest request) {
        String version = request.getParameter("version");
        String path = path(request);
        String prefix = "/api/apps/";
        String named = null;
        if (path.startsWith(prefix)) {
            String rest = path.substring(prefix.length());
            int slash = rest.indexOf('/');
            named = slash >= 0 ? rest.substring(0, slash) : rest;
            if (named.isEmpty()) {
                named = null;
            }
        }
        // getParameter() returns "" when the parameter is there without a value, which is the application at the
        // root of the host, and null when it is absent.
        String pathParam = request.getParameter("path");
        if (pathParam == null) {
            if (named == null) {
                return null;
            }
            ContextName byName = new ContextName(named, false);
            return version == null || version.isEmpty() ? byName : new ContextName(byName.getPath(), version);
        }
        ContextName byParameter = new ContextName(pathParam, version);
        if (named != null && !names(path, named, byParameter)) {
            throw new IllegalArgumentException(
                    Strings.sm().getString("manager2.pathMismatch", named, byParameter.getDisplayName()));
        }
        return byParameter;
    }


    /**
     * Whether the address of a request names the application that its parameters name.
     */
    private static boolean names(String address, String named, ContextName application) {
        ContextName byName = new ContextName(named, false);
        if (byName.getPath().equals(application.getPath()) &&
                (byName.getVersion().isEmpty() || byName.getVersion().equals(application.getVersion()))) {
            return true;
        }
        // Where the server hands an encoded solidus on as a solidus, the address has the context path as it is.
        String rest = address.substring("/api/apps".length());
        if (!application.getPath().isEmpty() &&
                (rest.equals(application.getPath()) || rest.startsWith(application.getPath() + "/"))) {
            return true;
        }
        // What the pages of earlier versions send for the application at the root of the host.
        return application.getPath().isEmpty() && named.equals("root");
    }


    /**
     * Everything after the first line of the given text (or an empty string when the text has at most one line).
     */
    private static String dropFirstLine(String text) {
        int index = text.indexOf('\n');
        return index < 0 ? "" : text.substring(index + 1);
    }


    private static String string(Object value) {
        return value == null ? null : String.valueOf(value);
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


    private String invoke(Operation operation) {
        StringWriter stringWriter = new StringWriter();
        try (PrintWriter writer = new PrintWriter(stringWriter)) {
            operation.run(writer);
        }
        return Api.plainText(stringWriter.toString().strip());
    }


    /**
     * A StringManager for the legacy manager message bundle in the language of the client. The inherited operations
     * report using the {@code org.apache.catalina.manager} strings, so that bundle has to be used for localized
     * output. Only for text that is displayed: see {@link #resultSm()} for a result that decides between success and
     * failure.
     */
    private static StringManager legacySm(HttpServletRequest request) {
        return StringManager.getManager("org.apache.catalina.manager", request.getLocales());
    }


    /**
     * The StringManager for the inherited operations whose result is passed to
     * {@link #sendResult(HttpServletResponse, String)}. The result text is the only indication of success or failure
     * and the translations cannot be relied on for that (they translate the prefix of a failure, each in its own
     * way), so the English bundle is always used, whatever the locales of the request are.
     */
    private static StringManager resultSm() {
        return StringManager.getManager("org.apache.catalina.manager", Locale.ENGLISH);
    }


    /**
     * Ensure the file is contained in the expected directory (canonical path containment, same check as the legacy
     * manager servlets).
     */
    private static boolean pathCheck(File input, File expected, HttpServletResponse response) throws IOException {
        try {
            if (!input.getCanonicalFile().toPath().startsWith(expected.getCanonicalFile().toPath())) {
                Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "PATH_CHECK_FAILED",
                        Strings.sm().getString("manager2.pathCheckFail", input, expected));
                return false;
            }
        } catch (IOException ioe) {
            Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "PATH_CHECK_ERROR",
                    Strings.sm().getString("manager2.pathCheckError", input, expected, ioe.getMessage()));
            return false;
        }
        return true;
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


    @FunctionalInterface
    private interface Operation {
        void run(PrintWriter writer);
    }
}
