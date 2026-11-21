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

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Serial;
import java.io.StringReader;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogManager;
import java.util.logging.Logger;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.catalina.Container;
import org.apache.catalina.ContainerServlet;
import org.apache.catalina.Context;
import org.apache.catalina.Engine;
import org.apache.catalina.Host;
import org.apache.catalina.Loader;
import org.apache.catalina.Server;
import org.apache.catalina.Service;
import org.apache.catalina.Wrapper;
import org.apache.catalina.startup.Bootstrap;
import org.apache.catalina.startup.Catalina;
import org.apache.juli.ClassLoaderLogManager;


/**
 * The Manager2 logging configuration API. Exposes the JULI logging configuration of the server: the raw text of
 * {@code conf/logging.properties} and the live state of the loggers of the server class loaders (the system class
 * loader, which owns the configuration when the server is started with the standard launcher, and the container class
 * loader, which holds the loggers that the container classes reference statically).
 * <p>
 * <b>Endpoints.</b> {@code GET /api/logs/config} returns the file and the live logger state. {@code POST
 * /api/logs/config/file} saves the file (a timestamped backup of the previous file is kept next to it). {@code POST
 * /api/logs/config/apply} makes the saved file take effect on the running server. {@code POST /api/logs/config/level}
 * changes the level of one logger without touching the file (a quick, in-memory change that a restart or a later
 * {@code apply} discards).
 * <p>
 * <b>Live application.</b> Applying replaces the properties, closes the handlers of the old configuration, creates the
 * handlers of the new one and re-applies the levels and handler lists to the loggers that exist already, so the change
 * is visible to the container classes that hold a static reference to a logger (a {@code LogManager.reset()} would
 * leave those references wired to unconfigured loggers). Applying does not restart anything; the loggers of web
 * application class loaders keep their own per-webapp wiring (their levels and handlers resolve to this configuration
 * through the class loader fallback as long as a web application does not define its own {@code logging.properties}).
 * Applying requires a {@code ClassLoaderLogManager} that provides the {@code reconfigure} and {@code refreshLoggers}
 * methods; without them the API still reads and saves the file, and the change takes effect on restart.
 * <p>
 * <b>Levels.</b> The valid level names are the {@code java.util.logging} names ({@code SEVERE}, {@code WARNING},
 * {@code INFO}, {@code CONFIG}, {@code FINE}, {@code FINER}, {@code FINEST}, {@code ALL}, {@code OFF}) plus
 * {@code INHERIT}, which clears the level of a logger so it inherits from its parent again. Note that a record is only
 * written when both the logger and the handler are enabled for its level.
 * <p>
 * <b>Privilege.</b> The configuration can name handler classes, which are instantiated (at startup and on apply) by
 * the server: this API therefore requires the same {@code manager-gui} role that can deploy applications (which
 * executes arbitrary code), a valid CSRF token, and every save, apply and level change is written to the manager log
 * as an audit entry.
 */
public class LogConfigApiServlet extends HttpServlet implements ContainerServlet {


    @Serial
    private static final long serialVersionUID = 1L;

    private transient Wrapper wrapper = null;


    @Override
    public Wrapper getWrapper() {
        return wrapper;
    }


    @Override
    public void setWrapper(Wrapper wrapper) {
        this.wrapper = wrapper;
    }


    /**
     * The class loader contexts this API can address. {@code system} is the system class loader (the standard launcher
     * loads {@code conf/logging.properties} into its context through {@code java.util.logging.config.file}),
     * {@code container} is the class loader of the Catalina classes (whose statics hold the container loggers).
     */
    private static final String CONTEXT_SYSTEM = "system";

    private static final String CONTEXT_CONTAINER = "container";

    /**
     * The level names accepted by the level endpoint, plus {@code INHERIT} which clears the level.
     */
    private static final Map<String, Level> LEVELS = Map.of("SEVERE", Level.SEVERE, "WARNING", Level.WARNING,
            "INFO", Level.INFO, "CONFIG", Level.CONFIG, "FINE", Level.FINE, "FINER", Level.FINER, "FINEST",
            Level.FINEST, "ALL", Level.ALL, "OFF", Level.OFF);

    /**
     * The maximum accepted length of the configuration file text.
     */
    private static final int MAX_TEXT_LENGTH = 64 * 1024;

    /**
     * Held while the file is saved: the copy that is kept, the file that is written and its move into place belong
     * together.
     */
    private static final Object SAVE_LOCK = new Object();

    /**
     * The reconfigure and refreshLoggers methods of a {@code ClassLoaderLogManager} that supports live reconfiguration,
     * or {@code null} when the running JULI does not provide them. Looked up reflectively so that this class links
     * against any tomcat-juli version.
     */
    private static final Method RECONFIGURE = findLiveMethod("reconfigure", InputStream.class, ClassLoader.class);

    private static final Method REFRESH_LOGGERS = findLiveMethod("refreshLoggers", ClassLoader.class);


    // ------------------------------------------------------------ Request API


    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {

        try {
            if ("/api/logs/config".equals(path(request))) {
                Api.json(response, config());
            } else {
                Api.notFound(response);
            }
        } catch (LogConfigException e) {
            Api.error(response, e.status, e.code, e.getMessage());
        } catch (Exception e) {
            log(Strings.sm().getString("manager2.error.logconfig"), e);
            throw new ServletException(e);
        }
    }


    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {

        String path = path(request);

        try {
            Map<String, Object> body = Api.readJson(request);
            if ("/api/logs/config/file".equals(path)) {
                saveFile(response, body);
            } else if ("/api/logs/config/apply".equals(path)) {
                apply(response);
            } else if ("/api/logs/config/level".equals(path)) {
                setLevel(response, body);
            } else {
                Api.notFound(response);
            }
        } catch (LogConfigException e) {
            Api.error(response, e.status, e.code, e.getMessage());
        } catch (IllegalArgumentException e) {
            Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "INVALID_JSON", e.getMessage());
        } catch (Exception e) {
            log(Strings.sm().getString("manager2.error.logconfig"), e);
            throw new ServletException(e);
        }
    }


    // ------------------------------------------------------------------ State


    /**
     * The configuration file and the live loggers of the server class loader contexts.
     */
    private Map<String, Object> config() throws Exception {

        Map<String, Object> payload = new LinkedHashMap<>();

        File file = configFile();
        Map<String, Object> fileEntry = new LinkedHashMap<>();
        fileEntry.put("path", shownPath(file));
        fileEntry.put("exists", Boolean.valueOf(file.isFile()));
        fileEntry.put("modified", Long.valueOf(file.lastModified()));
        // In the encoding the log manager reads it in (see fileBytes)
        fileEntry.put("text",
                file.isFile() ? new String(Files.readAllBytes(file.toPath()), StandardCharsets.ISO_8859_1) : "");
        payload.put("file", fileEntry);

        payload.put("liveApply", Boolean.valueOf(isLiveApplySupported()));
        if (!isLiveApplySupported()) {
            payload.put("note", Strings.sm().getString("manager2.logConfigUnsupported"));
        }

        List<Map<String, Object>> contexts = new ArrayList<>();
        ClassLoader container = containerClassLoader();
        contexts.add(contextState(CONTEXT_SYSTEM, ClassLoader.getSystemClassLoader()));
        if (container != ClassLoader.getSystemClassLoader()) {
            contexts.add(contextState(CONTEXT_CONTAINER, container));
        }
        payload.put("contexts", contexts);
        return payload;
    }


    private static Map<String, Object> contextState(String id, ClassLoader classLoader) throws Exception {

        return withClassLoader(classLoader, () -> {
            LogManager manager = LogManager.getLogManager();
            List<Map<String, Object>> loggers = new ArrayList<>();
            Enumeration<String> names = manager.getLoggerNames();
            while (names.hasMoreElements()) {
                String name = names.nextElement();
                Logger logger = manager.getLogger(name);
                if (logger == null) {
                    continue;
                }
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("name", name);
                entry.put("level", logger.getLevel() == null ? null : logger.getLevel().getName());
                entry.put("effectiveLevel", effectiveLevel(logger));
                entry.put("useParentHandlers", Boolean.valueOf(logger.getUseParentHandlers()));
                List<Map<String, Object>> handlers = new ArrayList<>();
                for (Handler handler : logger.getHandlers()) {
                    Map<String, Object> handlerEntry = new LinkedHashMap<>();
                    handlerEntry.put("class", handler.getClass().getName());
                    handlerEntry.put("level", handler.getLevel() == null ? null : handler.getLevel().getName());
                    handlers.add(handlerEntry);
                }
                entry.put("handlers", handlers);
                loggers.add(entry);
            }
            loggers.sort((a, b) -> {
                String an = String.valueOf(a.get("name"));
                String bn = String.valueOf(b.get("name"));
                // The root logger (the empty name) first.
                if (an.isEmpty() != bn.isEmpty()) {
                    return an.isEmpty() ? -1 : 1;
                }
                return an.compareTo(bn);
            });

            Map<String, Object> context = new LinkedHashMap<>();
            context.put("id", id);
            context.put("classLoader", classLoader == null ? "bootstrap" : classLoader.toString());
            context.put("loggers", loggers);
            return context;
        });
    }


    /**
     * The effective level of a logger: the first level configured on the logger or one of its parents. The JULI root
     * loggers always carry a level (the manager defaults them to {@code INFO}), so the walk normally finds one; as a
     * final fallback (a logger detached from its root) {@code INFO} is reported, the level the root would default to.
     */
    private static String effectiveLevel(Logger logger) {
        try {
            for (Logger node = logger; node != null; node = node.getParent()) {
                Level level = node.getLevel();
                if (level != null) {
                    return level.getName();
                }
            }
            return Level.INFO.getName();
        } catch (RuntimeException e) {
            return null;
        }
    }


    // --------------------------------------------------------------- Mutations


    /**
     * What in a logging configuration would break logging. Almost any text is a properties file, and the log manager
     * finds out what it cannot use only when it reads the file: when the configuration is applied, after the handlers
     * in use were closed, and at the next start of Tomcat.
     * <ul>
     * <li>A level that is none ({@code org.apache.catalina.level = DEBUG}) stops that start: the first logger that is
     * asked for fails.</li>
     * <li>A handler whose class cannot be loaded is dropped with a line on the console, and with it the file it
     * wrote.</li>
     * <li>A logger that names a handler which is not in the list of handlers gets none.</li>
     * <li>Without a handler nothing is logged anywhere.</li>
     * </ul>
     * The names and the lists are read the way the log manager reads them.
     */
    private static List<String> problems(Properties properties) {
        List<String> problems = new ArrayList<>();
        List<String> defined = names(properties.getProperty("handlers"));
        for (String name : defined) {
            // The name of a handler may start with a prefix that tells several handlers of one class apart: a
            // digit, and what follows up to the first dot.
            String className = name;
            if (Character.isDigit(className.charAt(0)) && className.indexOf('.') >= 0) {
                className = className.substring(className.indexOf('.') + 1);
            }
            if (!isHandlerClass(className)) {
                problems.add(Strings.sm().getString("manager2.logConfigProblemHandlerClass", name, className));
            }
        }
        if (defined.isEmpty()) {
            problems.add(Strings.sm().getString("manager2.logConfigProblemNoHandler"));
        }
        List<String> keys = new ArrayList<>(properties.stringPropertyNames());
        keys.sort(null);
        for (String key : keys) {
            String value = properties.getProperty(key).trim();
            if (key.endsWith(".level")) {
                try {
                    Level.parse(value);
                } catch (IllegalArgumentException e) {
                    problems.add(Strings.sm().getString("manager2.logConfigProblemLevel", key, value));
                }
            } else if (key.endsWith(".handlers")) {
                for (String name : names(value)) {
                    if (!defined.contains(name)) {
                        problems.add(Strings.sm().getString("manager2.logConfigProblemHandlerName", key, name));
                    }
                }
            }
        }
        return problems;
    }


    /**
     * The names of a list of handlers: separated by commas, without the space around them.
     */
    private static List<String> names(String list) {
        List<String> names = new ArrayList<>();
        if (list != null) {
            for (String name : list.split(",")) {
                if (!name.isBlank()) {
                    names.add(name.strip());
                }
            }
        }
        return names;
    }


    /**
     * Whether the log manager can create a handler of this class. It loads the handlers of the configuration of the
     * server with the class loader the server was started with.
     */
    private static boolean isHandlerClass(String className) {
        try {
            Class<?> clazz = Class.forName(className, false, ClassLoader.getSystemClassLoader());
            return Handler.class.isAssignableFrom(clazz) && !Modifier.isAbstract(clazz.getModifiers());
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }


    /**
     * Save the configuration file, keeping a timestamped backup of the previous file. The text has to be a
     * properties file that the log manager can use (see {@link #problems}); what it says is only put to work by a
     * later apply, or at the next start.
     */
    private void saveFile(HttpServletResponse response, Map<String, Object> body) throws Exception {

        Object value = body.get("text");
        if (!(value instanceof String text)) {
            throw new LogConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_BODY",
                    Strings.sm().getString("manager2.logConfigInvalidBody"));
        }
        if (text.length() > MAX_TEXT_LENGTH) {
            throw new LogConfigException(HttpServletResponse.SC_BAD_REQUEST, "TOO_LONG",
                    Strings.sm().getString("manager2.logConfigTooLong"));
        }
        Properties properties = new Properties();
        try {
            properties.load(new StringReader(text));
        } catch (IOException | IllegalArgumentException e) {
            // What stops the reader of a properties file is an escape that is none.
            throw new LogConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_PROPERTIES",
                    Strings.sm().getString("manager2.logConfigInvalidProperties", String.valueOf(e.getMessage())));
        }
        List<String> problems = problems(properties);
        if (!problems.isEmpty()) {
            throw new LogConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_PROPERTIES",
                    Strings.sm().getString("manager2.logConfigInvalid", String.join(" ", problems)));
        }

        File file = configFile();
        File directory = file.getParentFile();
        if (directory == null || !directory.isDirectory()) {
            throw new LogConfigException(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "CONF_DIR_MISSING",
                    Strings.sm().getString("manager2.logConfigConfMissing"));
        }

        String backup = null;
        Path temporary = null;
        try {
            // One save at a time. With one name for the file that is being written, two saves took each other's
            // file away, and both failed.
            synchronized (SAVE_LOCK) {
                // The file that holds the text: where conf/logging.properties is a link, the file it leads to. A new
                // file moved into the place of the link left that file as it was, and no link.
                Path target = file.toPath();
                if (Files.isSymbolicLink(target)) {
                    target = target.toRealPath();
                }
                // Who sends the time of the file as it was loaded saves over that file and no other
                if (body.get("modified") instanceof Number loaded && loaded.longValue() != file.lastModified()) {
                    throw new LogConfigException(HttpServletResponse.SC_CONFLICT, "FILE_CHANGED",
                            Strings.sm().getString("manager2.logConfigFileChanged"));
                }
                byte[] current = Files.isRegularFile(target) ? Files.readAllBytes(target) : null;
                byte[] bytes = fileBytes(text, current);
                if (current != null && Arrays.equals(current, bytes)) {
                    // Nothing to write, and nothing to keep a copy of: every save left one behind
                    Map<String, Object> payload = new LinkedHashMap<>();
                    payload.put("ok", Boolean.TRUE);
                    payload.put("message",
                            Strings.sm().getString("manager2.logConfigUnchanged", shownPath(file)));
                    payload.put("file", shownPath(file));
                    payload.put("backup", null);
                    payload.put("modified", Long.valueOf(file.lastModified()));
                    Api.json(response, payload);
                    return;
                }
                if (current != null) {
                    long stamp = System.currentTimeMillis();
                    Path copy = directory.toPath().resolve(file.getName() + "." + stamp);
                    while (Files.exists(copy)) {
                        copy = directory.toPath().resolve(file.getName() + "." + ++stamp);
                    }
                    Files.write(copy, current, StandardOpenOption.CREATE_NEW);
                    backup = copy.getFileName().toString();
                }
                temporary = target.resolveSibling(target.getFileName() + "." + UUID.randomUUID() + ".writing");
                Files.write(temporary, bytes, StandardOpenOption.CREATE_NEW);
                try {
                    Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        } catch (IOException e) {
            log(Strings.sm().getString("manager2.error.logconfig"), e);
            // The message of such an error is often a path and nothing else
            String reason = e.getMessage() == null ? e.getClass().getSimpleName()
                    : e.getClass().getSimpleName() + ": " + e.getMessage();
            throw new LogConfigException(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "SAVE_FAILED",
                    Strings.sm().getString("manager2.logConfigSaveFailed", reason));
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException e) {
                    log(Strings.sm().getString("manager2.logConfigTempDelete", temporary), e);
                }
            }
        }

        log(Strings.sm().getString("manager2.logConfigAuditSave", backup == null ? "-" : backup));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ok", Boolean.TRUE);
        payload.put("message", Strings.sm().getString("manager2.logConfigSaved", shownPath(file),
                backup == null ? "-" : backup));
        payload.put("file", shownPath(file));
        payload.put("backup", backup);
        payload.put("modified", Long.valueOf(file.lastModified()));
        Api.json(response, payload);
    }


    /**
     * The bytes that are written for a text.
     * <p>
     * The log manager reads the file as a properties file is read from a stream of bytes: every byte is a character
     * (ISO-8859-1). So it is read and written like that here, and a character that this encoding does not have is
     * written the way a properties file writes it: a backslash, the letter u and the four hexadecimal digits of the
     * character. Read and written as UTF-8, an "e" with an accent that was in the file came back from a save as
     * three other bytes, and one that was typed was read by the log manager as two characters.
     * <p>
     * The file keeps the line ends it has: a browser sends a text with plain line feeds, whatever was loaded.
     *
     * @param text    the text
     * @param current the bytes of the file as it is, or {@code null} when there is none
     *
     * @return the bytes for the file
     */
    static byte[] fileBytes(String text, byte[] current) {
        String lines = text;
        if (current != null && new String(current, StandardCharsets.ISO_8859_1).contains("\r\n")) {
            lines = text.replace("\r\n", "\n").replace("\n", "\r\n");
        }
        StringBuilder out = new StringBuilder(lines.length() + 16);
        for (int i = 0; i < lines.length(); i++) {
            char c = lines.charAt(i);
            if (c <= 0xFF) {
                out.append(c);
                continue;
            }
            // A backslash in front of the character is the escape of that character, and means the character: it
            // must not become the escape of the backslash that begins the new escape.
            int backslashes = 0;
            while (backslashes < out.length() && out.charAt(out.length() - 1 - backslashes) == '\\') {
                backslashes++;
            }
            if (backslashes % 2 == 1) {
                out.setLength(out.length() - 1);
            }
            out.append("\\u").append(String.format("%04X", Integer.valueOf(c)));
        }
        return out.toString().getBytes(StandardCharsets.ISO_8859_1);
    }


    /**
     * Make the saved file take effect on the running server. The class loader context that owns the configuration is
     * reconfigured (its handlers are replaced by new ones built from the new properties) and every other context, the
     * one of the container classes and the one of each web application, gets its loggers rewired against it (see
     * {@link #rewire}). Never call {@code reset()} or {@code readConfiguration()} here: the container classes hold
     * static references to logger instances that a reset would leave without handlers.
     */
    private void apply(HttpServletResponse response) throws Exception {

        File file = configFile();
        if (!file.isFile()) {
            throw new LogConfigException(HttpServletResponse.SC_NOT_FOUND, "FILE_MISSING",
                    Strings.sm().getString("manager2.logConfigFileMissing"));
        }
        if (!isLiveApplySupported()) {
            throw new LogConfigException(HttpServletResponse.SC_NOT_IMPLEMENTED, "LIVE_UNSUPPORTED",
                    Strings.sm().getString("manager2.logConfigUnsupported"));
        }

        ClassLoaderLogManager manager = (ClassLoaderLogManager) LogManager.getLogManager();
        ClassLoader system = ClassLoader.getSystemClassLoader();
        ClassLoader container = containerClassLoader();
        // The class loader that owns the configuration. With a non-standard launcher it is the container class
        // loader: reconfiguring the unused system context would create a second set of handlers.
        ClassLoader owner = container != system && contextIsEmpty(system) ? container : system;

        try {
            List<Handler> replaced = rootHandlers(owner);
            reconfigure(manager, file, owner);
            List<Handler> current = rootHandlers(owner);
            for (ClassLoader other : otherContexts(owner, container)) {
                rewire(manager, other, replaced, current);
            }
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            log(Strings.sm().getString("manager2.error.logconfig"), cause);
            throw new LogConfigException(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "APPLY_FAILED",
                    Strings.sm().getString("manager2.logConfigApplyFailed", String.valueOf(cause.getMessage())));
        }

        log(Strings.sm().getString("manager2.logConfigAuditApply"));
        Api.ok(response, Strings.sm().getString("manager2.logConfigApplied"));
    }


    /**
     * The class loaders, other than the owner of the configuration, that have loggers of their own: the class loader
     * of the Catalina classes and the class loader of every web application that is running.
     */
    private List<ClassLoader> otherContexts(ClassLoader owner, ClassLoader container) {
        List<ClassLoader> result = new ArrayList<>();
        if (container != owner) {
            result.add(container);
        }
        Server server = server();
        if (server == null) {
            return result;
        }
        for (Service service : server.findServices()) {
            if (service.getContainer() == null) {
                continue;
            }
            for (Container host : service.getContainer().findChildren()) {
                for (Container child : host.findChildren()) {
                    Loader loader = child instanceof Context context ? context.getLoader() : null;
                    ClassLoader classLoader = loader == null ? null : loader.getClassLoader();
                    if (classLoader != null && classLoader != owner && !result.contains(classLoader)) {
                        result.add(classLoader);
                    }
                }
            }
        }
        return result;
    }


    private static List<Handler> rootHandlers(ClassLoader classLoader) throws Exception {
        return withClassLoader(classLoader, () -> {
            Logger root = LogManager.getLogManager().getLogger("");
            return root == null ? List.<Handler>of() : List.of(root.getHandlers());
        });
    }


    /**
     * Make the loggers of a class loader that does not own the configuration use the handlers of the new
     * configuration.
     * <p>
     * Reconfiguring the owner closes its handlers and creates new ones. The loggers of the other class loaders hold
     * the closed ones: a closed handler drops what it is given, without an error, so the container and every web
     * application would write to no log file until the server is restarted. The log manager rewires the loggers below
     * the root logger of a class loader ({@code refreshLoggers}), but leaves its root logger as it is, and with the
     * configuration of a server ({@code .handlers} names the handlers of the root logger) the root logger of a class
     * loader without a configuration of its own is given the handlers of the owner when it is created. Those are
     * replaced here, by the handlers that the root logger of the owner has now. A root logger that holds none of them
     * has a configuration of its own, or passes its records on, and is left alone.
     */
    private static void rewire(ClassLoaderLogManager manager, ClassLoader classLoader, List<Handler> replaced,
            List<Handler> current) throws Exception {
        withClassLoader(classLoader, () -> {
            invoke(REFRESH_LOGGERS, manager, classLoader);
            Logger root = LogManager.getLogManager().getLogger("");
            if (root == null) {
                return null;
            }
            boolean held = false;
            for (Handler handler : root.getHandlers()) {
                if (replaced.contains(handler)) {
                    root.removeHandler(handler);
                    held = true;
                }
            }
            if (held) {
                for (Handler handler : current) {
                    if (!List.of(root.getHandlers()).contains(handler)) {
                        root.addHandler(handler);
                    }
                }
            }
            return null;
        });
    }


    /**
     * The server this web application runs in, or {@code null} when it cannot be reached.
     */
    private Server server() {
        if (wrapper != null && wrapper.getParent() instanceof Context context &&
                context.getParent() instanceof Host host && host.getParent() instanceof Engine engine &&
                engine.getService() != null) {
            return engine.getService().getServer();
        }
        return null;
    }


    /**
     * The quick level change: sets the level of one logger of one context, in memory only (the file is not written and
     * a restart or a later apply discards it).
     */
    private void setLevel(HttpServletResponse response, Map<String, Object> body) throws Exception {

        String contextId = stringValue(body.get("context"));
        if (!CONTEXT_SYSTEM.equals(contextId) && !CONTEXT_CONTAINER.equals(contextId)) {
            throw new LogConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_CONTEXT",
                    Strings.sm().getString("manager2.logConfigBadContext"));
        }
        String name = stringValue(body.get("name"));
        Audit.detail("logger", name);
        Audit.detail("level", body.get("level"));
        if (name == null || name.isEmpty() || name.length() > 200 || name.chars().anyMatch(c -> c < 0x20)) {
            throw new LogConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_NAME",
                    Strings.sm().getString("manager2.logConfigBadName"));
        }
        String levelName = stringValue(body.get("level"));
        Level level = "INHERIT".equalsIgnoreCase(levelName) ? null
                : (levelName == null ? null : LEVELS.get(levelName.toUpperCase(Locale.ROOT)));
        if (levelName == null || (!"INHERIT".equalsIgnoreCase(levelName) && level == null)) {
            throw new LogConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_LEVEL",
                    Strings.sm().getString("manager2.logConfigBadLevel"));
        }

        ClassLoader classLoader = CONTEXT_CONTAINER.equals(contextId) ? containerClassLoader()
                : ClassLoader.getSystemClassLoader();
        Level applied = level;
        Logger logger = withClassLoader(classLoader,
                () -> LogManager.getLogManager().getLogger(name));
        if (logger == null) {
            throw new LogConfigException(HttpServletResponse.SC_NOT_FOUND, "LOGGER_NOT_FOUND",
                    Strings.sm().getString("manager2.logConfigLoggerNotFound", name, contextId));
        }
        logger.setLevel(applied);

        log(Strings.sm().getString("manager2.logConfigAuditLevel", contextId, name,
                levelName.toUpperCase(Locale.ROOT)));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ok", Boolean.TRUE);
        payload.put("message", Strings.sm().getString("manager2.logConfigLevelSet", name,
                applied == null ? "INHERIT" : applied.getName()));
        payload.put("level", applied == null ? null : applied.getName());
        payload.put("effectiveLevel", effectiveLevel(logger));
        Api.json(response, payload);
    }


    // ----------------------------------------------------------------- Helpers


    /**
     * The servlet path plus the path info, so the mapping can be either a path mapping or an exact mapping.
     */
    private static String path(HttpServletRequest request) {
        String path = request.getServletPath();
        String info = request.getPathInfo();
        if (info != null && !info.isEmpty()) {
            path = path + info;
        }
        return path;
    }


    /**
     * The file that the log manager was started with. The scripts of Tomcat name it with the system property
     * {@code java.util.logging.config.file}, which they take from {@code CATALINA_LOGGING_CONFIG}: it is
     * {@code conf/logging.properties} of this server unless somebody chose another file. Without the property it is
     * that file. (It was always that file: with another one in use the editor showed and wrote a file that the log
     * manager had not read, and applying it made that file the configuration.)
     * <p>
     * The {@code manager2.store.base} system property overrides the base directory (the same override the
     * configuration store uses; the integration tests use it to redirect the write to a throw-away directory).
     */
    private static File configFile() {
        String base = System.getProperty("manager2.store.base");
        if (base == null || base.isEmpty()) {
            String named = System.getProperty("java.util.logging.config.file");
            if (named != null && !named.isEmpty()) {
                return new File(withProperties(named));
            }
            base = Bootstrap.getCatalinaBase();
        }
        return new File(new File(base, "conf"), "logging.properties");
    }


    /**
     * A text with the system properties it names put in, as the log manager does for the name of its file:
     * <code>${catalina.base}</code> is the value of that property. A name that is no property is left as it is.
     */
    private static String withProperties(String text) {
        StringBuilder out = new StringBuilder();
        int from = 0;
        int start;
        while ((start = text.indexOf("${", from)) >= 0) {
            int end = text.indexOf('}', start);
            if (end < 0) {
                break;
            }
            String value = System.getProperty(text.substring(start + 2, end));
            out.append(text, from, start).append(value == null ? text.substring(start, end + 1) : value);
            from = end + 1;
        }
        return out.append(text.substring(from)).toString();
    }


    /**
     * How the file is named to the user: {@code conf/logging.properties} when it is that file of this server, and
     * its whole path when it is another one.
     */
    private static String shownPath(File file) {
        String base = System.getProperty("manager2.store.base");
        if (base == null || base.isEmpty()) {
            base = Bootstrap.getCatalinaBase();
        }
        File usual = new File(new File(base, "conf"), "logging.properties");
        return sameFile(usual, file) ? "conf/logging.properties" : file.getAbsolutePath();
    }


    /**
     * Whether two paths lead to the same file. The folder of a server is often reached through a link, or named
     * with a detour in it, and the scripts hand on the path as it was given: compared letter by letter, the usual
     * file was taken for another one.
     */
    private static boolean sameFile(File one, File other) {
        try {
            return one.getCanonicalFile().equals(other.getCanonicalFile());
        } catch (IOException e) {
            return one.getAbsoluteFile().equals(other.getAbsoluteFile());
        }
    }


    /**
     * The class loader of the Catalina classes (the container class loader, see {@code Bootstrap.initClassLoaders()}
     * and {@code Bootstrap.init()}): the JULI context that holds the loggers the container classes reference
     * statically. Note that {@code Bootstrap} itself lives on the system class path, so it cannot be used to locate
     * this class loader.
     */
    private static ClassLoader containerClassLoader() {
        return Catalina.class.getClassLoader();
    }


    private static boolean isLiveApplySupported() {
        return LogManager.getLogManager() instanceof ClassLoaderLogManager && RECONFIGURE != null
                && REFRESH_LOGGERS != null;
    }


    private static Method findLiveMethod(String name, Class<?>... parameters) {
        try {
            return ClassLoaderLogManager.class.getMethod(name, parameters);
        } catch (NoSuchMethodException e) {
            return null;
        }
    }


    private static void reconfigure(ClassLoaderLogManager manager, File file, ClassLoader classLoader)
            throws Exception {
        withClassLoader(classLoader, () -> {
            try (InputStream is = new FileInputStream(file)) {
                invoke(RECONFIGURE, manager, is, classLoader);
            }
            return null;
        });
    }


    /**
     * Whether the class loader context has nothing configured beyond an empty (lazily created) root: such a context
     * does not own the server configuration.
     */
    private static boolean contextIsEmpty(ClassLoader classLoader) throws Exception {
        return withClassLoader(classLoader, () -> {
            LogManager manager = LogManager.getLogManager();
            int count = 0;
            Enumeration<String> names = manager.getLoggerNames();
            while (names.hasMoreElements()) {
                names.nextElement();
                count++;
            }
            if (count > 1) {
                return Boolean.FALSE;
            }
            Logger root = manager.getLogger("");
            return Boolean.valueOf(root == null || root.getHandlers().length == 0);
        });
    }


    private static Object invoke(Method method, Object target, Object... arguments) throws Exception {
        try {
            return method.invoke(target, arguments);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception exception) {
                throw exception;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw e;
        }
    }


    /**
     * Run an action with the thread context class loader set to the given class loader: JULI associates its logger
     * contexts and its property lookups with the thread context class loader.
     */
    private static <T> T withClassLoader(ClassLoader classLoader, Callable<T> action) throws Exception {
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        thread.setContextClassLoader(classLoader);
        try {
            return action.call();
        } finally {
            thread.setContextClassLoader(previous);
        }
    }


    private static String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }


    /**
     * A controlled API error, already carrying the status and the localized message.
     */
    private static final class LogConfigException extends Exception {

        @Serial
        private static final long serialVersionUID = 1L;

        private final int status;

        private final String code;

        LogConfigException(int status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }
    }


    @Override
    public String getServletInfo() {
        return "Manager2 Logging Configuration API";
    }
}
