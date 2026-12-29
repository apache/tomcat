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
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.logging.ConsoleHandler;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogManager;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;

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
import org.apache.catalina.startup.Catalina;
import org.apache.juli.ClassLoaderLogManager;
import org.apache.juli.FileHandler;
import org.apache.juli.JsonFormatter;
import org.apache.juli.OneLineFormatter;


/**
 * The Manager2 logging configuration API: the settings of {@code conf/logging.properties}, its text, and the levels of
 * the loggers of the running server.
 * <p>
 * <b>Endpoints.</b> {@code GET /api/logs/config} returns the file, the loggers and the log files. {@code POST
 * /api/logs/config/level} changes the level of one logger on the running server, without touching the file: a restart
 * or an {@code apply} discards the change. {@code POST /api/logs/config/levels} writes the levels of the running
 * server to the file. {@code POST /api/logs/config/logs} changes the settings of the log files. {@code POST
 * /api/logs/config/file} saves the text of the file. {@code POST /api/logs/config/apply} makes the running server use
 * what the file says. Whatever writes the file keeps a timestamped backup of the previous one next to it.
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
 * <b>Loggers.</b> The log manager keeps the loggers of each class loader apart: those of the system class loader (which
 * owns the configuration when the server is started with the standard launcher), those of the container class loader
 * (which the container classes reference statically) and those of every web application. A level in the file counts for
 * the loggers of that name in all of them, and so does a level that is set here. A web application with a
 * {@code logging.properties} of its own does not use the file, and is left alone.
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
     * The formats a log file can be given here.
     */
    private static final List<String> FORMATTERS =
            List.of(OneLineFormatter.class.getName(), JsonFormatter.class.getName());

    /**
     * Held while the file is saved and applied: the copy that is kept, the file that is written, its move into place
     * and what the running server is told belong together.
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
            } else if ("/api/logs/config/logs".equals(path)) {
                saveLogs(response, body);
            } else if ("/api/logs/config/levels".equals(path)) {
                saveLevels(response, body);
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
     * The configuration file, the loggers of the running server and the log files.
     */
    private Map<String, Object> config() throws Exception {

        Map<String, Object> payload = new LinkedHashMap<>();

        File file = configFile();
        String text = text(file);
        Map<String, Object> fileEntry = new LinkedHashMap<>();
        fileEntry.put("path", shownPath(file));
        fileEntry.put("exists", Boolean.valueOf(file.isFile()));
        fileEntry.put("modified", Long.valueOf(file.lastModified()));
        fileEntry.put("text", text);
        payload.put("file", fileEntry);

        payload.put("liveApply", Boolean.valueOf(isLiveApplySupported()));
        if (!isLiveApplySupported()) {
            payload.put("note", Strings.sm().getString("manager2.logConfigUnsupported"));
        }

        Properties properties;
        try {
            properties = LoggingFile.parse(text);
        } catch (IllegalArgumentException e) {
            // Somebody has written a text that cannot be read. It is shown, to be put right.
            properties = new Properties();
        }
        payload.put("loggers", new ArrayList<>(loggers(properties).values()));
        payload.put("logs", logs(properties));
        return payload;
    }


    /**
     * The text of the file, in the encoding the log manager reads it in (see {@link #fileBytes}). A file that is not
     * there has none.
     */
    private static String text(File file) throws IOException {
        return file.isFile() ? new String(Files.readAllBytes(file.toPath()), StandardCharsets.ISO_8859_1) : "";
    }


    /**
     * The loggers of the running server and those that the file gives a level, by name; the root logger, whose name is
     * empty, is the first. Of each: its {@code level}, or {@code null} when it has none of its own; the level it
     * {@code inherited}, which it has in that case; whether it is {@code used}, or only named in the file; and whether
     * its level is another one than the file gives it ({@code unsaved}).
     */
    private Map<String, Map<String, Object>> loggers(Properties properties) throws Exception {
        Map<String,String> saved = LoggingFile.loggerLevels(properties, LogConfigApiServlet::isHandlerClass);
        // The log manager gives this one to a root logger that is given none.
        saved.putIfAbsent("", Level.INFO.getName());

        Map<String, Map<String, Object>> loggers = new TreeMap<>();
        for (ClassLoader classLoader : configuredByFile()) {
            withClassLoader(classLoader, () -> {
                LogManager manager = LogManager.getLogManager();
                for (String name : Collections.list(manager.getLoggerNames())) {
                    Logger logger = manager.getLogger(name);
                    if (logger == null) {
                        continue;
                    }
                    Level level = logger.getLevel();
                    Map<String, Object> entry = loggers.get(name);
                    if (entry == null) {
                        entry = new LinkedHashMap<>();
                        entry.put("name", name);
                        entry.put("level", level == null ? null : level.getName());
                        entry.put("inherited", name.isEmpty() ? null : effectiveLevel(logger.getParent()));
                        entry.put("used", Boolean.TRUE);
                        loggers.put(name, entry);
                    } else if (level != null && entry.get("level") == null) {
                        entry.put("level", level.getName());
                    }
                }
                return null;
            });
        }
        // A logger that is not there yet will be given the level that the log manager has read, whatever the file says
        // by now.
        for (String name : saved.keySet()) {
            if (!loggers.containsKey(name)) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("name", name);
                entry.put("level", levelName(withClassLoader(ClassLoader.getSystemClassLoader(),
                        () -> LogManager.getLogManager().getProperty(LoggingFile.levelKey(name)))));
                entry.put("inherited", null);
                entry.put("used", Boolean.FALSE);
                loggers.put(name, entry);
            }
        }
        for (Map<String, Object> entry : loggers.values()) {
            entry.put("unsaved",
                    Boolean.valueOf(!Objects.equals(entry.get("level"), levelName(saved.get(entry.get("name"))))));
        }
        return loggers;
    }


    /**
     * The levels of the running server that are not in the file: the level, or {@code null} for none, by the name of
     * the logger.
     */
    private Map<String,String> unsavedLevels(Properties properties) throws Exception {
        Map<String,String> levels = new TreeMap<>();
        for (Map<String, Object> entry : loggers(properties).values()) {
            if (Boolean.TRUE.equals(entry.get("unsaved")) && Boolean.TRUE.equals(entry.get("used"))) {
                levels.put((String) entry.get("name"), (String) entry.get("level"));
            }
        }
        return levels;
    }


    /**
     * The log files, which are the handlers of the configuration, with the settings that can be changed here. What the
     * file does not set has the value that the handler takes by itself.
     */
    private static List<Map<String, Object>> logs(Properties properties) {
        List<Map<String, Object>> logs = new ArrayList<>();
        for (String handler : LoggingFile.names(properties.getProperty("handlers"))) {
            Map<String, Object> log = new LinkedHashMap<>();
            log.put("id", handler);
            Class<?> clazz = handlerClass(LoggingFile.className(handler));
            boolean file = clazz != null && FileHandler.class.isAssignableFrom(clazz);
            if (file) {
                String prefix = LoggingFile.setting(properties, handler, "prefix");
                String rotatable = LoggingFile.setting(properties, handler, "rotatable");
                log.put("type", "file");
                log.put("name", prefix == null ? "juli." : prefix);
                // Only the files that have their date in their name are deleted after some days.
                log.put("dated", Boolean.valueOf(rotatable == null || Boolean.parseBoolean(rotatable.strip())));
                log.put("days", days(LoggingFile.setting(properties, handler, "maxDays")));
            } else {
                log.put("type", clazz != null && ConsoleHandler.class.isAssignableFrom(clazz) ? "console" : "other");
                log.put("name", LoggingFile.className(handler));
            }
            String level = levelName(LoggingFile.setting(properties, handler, "level"));
            log.put("level", level != null ? level : (file ? Level.ALL : Level.INFO).getName());
            String formatter = LoggingFile.setting(properties, handler, "formatter");
            log.put("format", formatter != null ? formatter.strip()
                    : (file ? OneLineFormatter.class : SimpleFormatter.class).getName());
            logs.add(log);
        }
        return logs;
    }


    /**
     * For how many days a log file is kept, or {@code null} for as long as nobody deletes it: that is what the handler
     * makes of no number, of one below 1 and of something else.
     */
    private static Integer days(String value) {
        try {
            int days = value == null ? 0 : Integer.parseInt(value.strip());
            return days > 0 ? Integer.valueOf(days) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }


    /**
     * The name of a level as the file has it, which can also be a number. What is no level is left as it is.
     */
    private static String levelName(String value) {
        if (value == null) {
            return null;
        }
        String level = withProperties(value).strip();
        try {
            return Level.parse(level).getName();
        } catch (IllegalArgumentException e) {
            return level;
        }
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
        List<String> defined = LoggingFile.names(properties.getProperty("handlers"));
        for (String name : defined) {
            String className = LoggingFile.className(name);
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
                for (String name : LoggingFile.names(value)) {
                    if (!defined.contains(name)) {
                        problems.add(Strings.sm().getString("manager2.logConfigProblemHandlerName", key, name));
                    }
                }
            }
        }
        return problems;
    }


    /**
     * Whether the log manager can create a handler of this class.
     */
    private static boolean isHandlerClass(String className) {
        return handlerClass(className) != null;
    }


    /**
     * The class of a handler that the log manager can create, or {@code null} when it is none. The log manager loads
     * the handlers of the configuration of the server with the class loader the server was started with.
     */
    private static Class<?> handlerClass(String className) {
        try {
            Class<?> clazz = Class.forName(className, false, ClassLoader.getSystemClassLoader());
            return Handler.class.isAssignableFrom(clazz) && !Modifier.isAbstract(clazz.getModifiers()) ? clazz : null;
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }


    /**
     * Save the text of the file. What it says is put to work when the request asks for that ({@code apply}), by a later
     * apply, or at the next start.
     */
    private void saveFile(HttpServletResponse response, Map<String, Object> body) throws Exception {

        Object value = body.get("text");
        if (!(value instanceof String text)) {
            throw new LogConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_BODY",
                    Strings.sm().getString("manager2.logConfigInvalidBody"));
        }
        synchronized (SAVE_LOCK) {
            Api.json(response, save(text, body.get("modified"), Boolean.TRUE.equals(body.get("apply"))));
        }
    }


    /**
     * Write the levels of the running server to the file, those that are not in it.
     */
    private void saveLevels(HttpServletResponse response, Map<String, Object> body) throws Exception {
        synchronized (SAVE_LOCK) {
            String text = text(configFile());
            Map<String,String> unsaved = unsavedLevels(parse(text));
            Audit.detail("loggers", unsaved.keySet());
            Map<String,String> settings = new LinkedHashMap<>();
            unsaved.forEach((logger, level) -> settings.put(LoggingFile.levelKey(logger), level));
            Api.json(response, save(LoggingFile.with(text, settings), body.get("modified"), true));
        }
    }


    /**
     * Change the settings of log files: from which level on they are written, for how many days they are kept, and
     * their format. What a log file is not given in the request stays as it is.
     */
    private void saveLogs(HttpServletResponse response, Map<String, Object> body) throws Exception {
        if (!(body.get("logs") instanceof List<?> changes)) {
            throw new LogConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_BODY",
                    Strings.sm().getString("manager2.logConfigInvalidLogs"));
        }
        synchronized (SAVE_LOCK) {
            String text = text(configFile());
            Map<String, Map<String, Object>> logs = new LinkedHashMap<>();
            for (Map<String, Object> log : logs(parse(text))) {
                logs.put((String) log.get("id"), log);
            }
            Map<String,String> settings = new LinkedHashMap<>();
            List<String> changed = new ArrayList<>();
            for (Object item : changes) {
                Map<?,?> change = item instanceof Map<?,?> map ? map : Map.of();
                Map<String, Object> log = logs.get(stringValue(change.get("id")));
                if (log == null) {
                    throw new LogConfigException(HttpServletResponse.SC_NOT_FOUND, "LOG_NOT_FOUND",
                            Strings.sm().getString("manager2.logConfigLogNotFound", change.get("id")));
                }
                String id = (String) log.get("id");
                changed.add(id);
                if (change.containsKey("level")) {
                    String level = stringValue(change.get("level"));
                    if (level == null || !LEVELS.containsKey(level) && !level.equals(log.get("level"))) {
                        throw invalidValue("manager2.logConfigBadLevel");
                    }
                    if (!level.equals(log.get("level"))) {
                        settings.put(id + ".level", level);
                    }
                }
                if (change.containsKey("format")) {
                    String format = stringValue(change.get("format"));
                    if (format == null || !FORMATTERS.contains(format) && !format.equals(log.get("format"))) {
                        throw invalidValue("manager2.logConfigBadFormat");
                    }
                    if (!format.equals(log.get("format"))) {
                        settings.put(id + ".formatter", format);
                    }
                }
                if (change.containsKey("days")) {
                    Object value = change.get("days");
                    // Cut down to fit, half a day would become none, which is for ever, and a year too many could
                    // become a few days, after which the log files are deleted.
                    Integer days = value == null ? null : days(String.valueOf(value));
                    if (value != null && (days == null || !"file".equals(log.get("type")))) {
                        throw invalidValue("manager2.logConfigBadDays");
                    }
                    if (!Objects.equals(days, log.get("days"))) {
                        settings.put(id + ".maxDays", days == null ? "-1" : days.toString());
                    }
                }
            }
            Audit.detail("logs", changed);
            Api.json(response, save(LoggingFile.with(text, settings), body.get("modified"), true));
        }
    }


    private static LogConfigException invalidValue(String key) {
        return new LogConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_VALUE", Strings.sm().getString(key));
    }


    /**
     * What a text sets, or an error for the client when it cannot be read.
     */
    private static Properties parse(String text) throws LogConfigException {
        try {
            return LoggingFile.parse(text);
        } catch (IllegalArgumentException e) {
            throw new LogConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_PROPERTIES",
                    Strings.sm().getString("manager2.logConfigInvalidProperties", String.valueOf(e.getMessage())));
        }
    }


    /**
     * Save a text as the file, and make the running server use it if that is asked for.
     * <p>
     * To apply the file gives every logger the level that the file has for it. A level that was set on the running
     * server and not saved would be gone because somebody has changed, say, for how many days the log files are kept.
     * So these are set again, except where the new text has another level for the logger than the file had: then that
     * is what was asked for.
     */
    private Map<String, Object> save(String text, Object modified, boolean apply) throws Exception {
        if (text.length() > MAX_TEXT_LENGTH) {
            throw new LogConfigException(HttpServletResponse.SC_BAD_REQUEST, "TOO_LONG",
                    Strings.sm().getString("manager2.logConfigTooLong"));
        }
        Properties properties = parse(text);
        List<String> problems = problems(properties);
        if (!problems.isEmpty()) {
            throw new LogConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_PROPERTIES",
                    Strings.sm().getString("manager2.logConfigInvalid", String.join(" ", problems)));
        }

        Properties before;
        try {
            before = LoggingFile.parse(text(configFile()));
        } catch (IllegalArgumentException e) {
            before = new Properties();
        }
        Map<String, Object> payload = write(text, modified);
        if (!apply) {
            return payload;
        }
        if (!isLiveApplySupported()) {
            payload.put("message", Strings.sm().getString("manager2.logConfigSavedForRestart"));
            return payload;
        }
        Map<String,String> unsaved = unsavedLevels(before);
        applyFile();
        for (Map.Entry<String,String> level : unsaved.entrySet()) {
            String key = LoggingFile.levelKey(level.getKey());
            if (Objects.equals(levelName(before.getProperty(key)), levelName(properties.getProperty(key)))) {
                setLevel(level.getKey(), level.getValue() == null ? null : Level.parse(level.getValue()));
            }
        }
        payload.put("message", Strings.sm().getString("manager2.logConfigSavedAndApplied"));
        return payload;
    }


    /**
     * Write a text to the file, keeping a timestamped backup of the previous one.
     */
    private Map<String, Object> write(String text, Object modified) throws Exception {

        File file = configFile();
        File directory = file.getParentFile();
        if (directory == null || !directory.isDirectory()) {
            throw new LogConfigException(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "CONF_DIR_MISSING",
                    Strings.sm().getString("manager2.logConfigConfMissing"));
        }

        String backup = null;
        Path temporary = null;
        try {
            synchronized (SAVE_LOCK) {
                // The file that holds the text: where conf/logging.properties is a link, the file it leads to. A new
                // file moved into the place of the link left that file as it was, and no link.
                Path target = file.toPath();
                if (Files.isSymbolicLink(target)) {
                    target = target.toRealPath();
                }
                // Who sends the time of the file as it was loaded saves over that file and no other
                if (modified instanceof Number loaded && loaded.longValue() != file.lastModified()) {
                    throw new LogConfigException(HttpServletResponse.SC_CONFLICT, "FILE_CHANGED",
                            Strings.sm().getString("manager2.fileChanged"));
                }
                byte[] current = Files.isRegularFile(target) ? Files.readAllBytes(target) : null;
                byte[] bytes = fileBytes(text, current);
                if (current != null && Arrays.equals(current, bytes)) {
                    // Nothing to write, and nothing to keep a copy of: every save left one behind
                    Map<String, Object> payload = new LinkedHashMap<>();
                    payload.put("ok", Boolean.TRUE);
                    payload.put("message",
                            Strings.sm().getString("manager2.fileUnchanged", shownPath(file)));
                    payload.put("file", shownPath(file));
                    payload.put("backup", null);
                    payload.put("modified", Long.valueOf(file.lastModified()));
                    return payload;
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
        return payload;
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
     * Make the running server use what the file says. The levels that were set and not saved are gone afterwards.
     */
    private void apply(HttpServletResponse response) throws Exception {
        synchronized (SAVE_LOCK) {
            applyFile();
        }
        Api.ok(response, Strings.sm().getString("manager2.logConfigApplied"));
    }


    /**
     * Make the saved file take effect on the running server. The class loader context that owns the configuration is
     * reconfigured (its handlers are replaced by new ones built from the new properties) and every other context, the
     * one of the container classes and the one of each web application, gets its loggers rewired against it (see
     * {@link #rewire}). Never call {@code reset()} or {@code readConfiguration()} here: the container classes hold
     * static references to logger instances that a reset would leave without handlers.
     */
    private void applyFile() throws Exception {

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
        ClassLoader container = containerClassLoader();
        ClassLoader owner = owner();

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
    }


    /**
     * The class loader that owns the configuration. With a non-standard launcher it is the container class loader:
     * reconfiguring the unused system context would create a second set of handlers.
     */
    private static ClassLoader owner() throws Exception {
        ClassLoader system = ClassLoader.getSystemClassLoader();
        ClassLoader container = containerClassLoader();
        return container != system && contextIsEmpty(system) ? container : system;
    }


    /**
     * The class loaders whose loggers are configured by the file, its owner first: all but the web applications that
     * come with a {@code logging.properties} of their own.
     */
    private List<ClassLoader> configuredByFile() throws Exception {
        ClassLoader owner = owner();
        List<ClassLoader> result = new ArrayList<>();
        result.add(owner);
        for (ClassLoader other : otherContexts(owner, containerClassLoader())) {
            // Where the log manager looks for it
            if (!(other instanceof URLClassLoader loader) || loader.findResource("logging.properties") == null) {
                result.add(other);
            }
        }
        return result;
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
            // It was given the level of the file when it was created. Without one of its own it has the one that the
            // root logger of the owner has now. The root logger of a web application with a configuration of its own has
            // no parent, and keeps its level.
            if (root.getParent() != null) {
                root.setLevel(null);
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
     * Set the level of a logger of the running server. The file is not written: the level is gone after a restart, and
     * for a web application after its reload, unless it is saved.
     */
    private void setLevel(HttpServletResponse response, Map<String, Object> body) throws Exception {

        String name = stringValue(body.get("name"));
        Audit.detail("logger", name == null || !name.isEmpty() ? name : "(root)");
        Audit.detail("level", body.get("level"));
        if (name == null || name.length() > 200 || name.chars().anyMatch(c -> c < 0x20)) {
            throw new LogConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_NAME",
                    Strings.sm().getString("manager2.logConfigBadName"));
        }
        String levelName = stringValue(body.get("level"));
        boolean inherit = "INHERIT".equalsIgnoreCase(levelName);
        Level level = levelName == null || inherit ? null : LEVELS.get(levelName.toUpperCase(Locale.ROOT));
        // The root logger has nobody to take a level from.
        if (level == null && (!inherit || name.isEmpty())) {
            throw new LogConfigException(HttpServletResponse.SC_BAD_REQUEST, "INVALID_LEVEL",
                    Strings.sm().getString("manager2.logConfigBadLevel"));
        }

        synchronized (SAVE_LOCK) {
            setLevel(name, level);
        }

        String shown = level == null ? "INHERIT" : level.getName();
        log(Strings.sm().getString("manager2.logConfigAuditLevel", name, shown));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ok", Boolean.TRUE);
        payload.put("message", Strings.sm().getString("manager2.logConfigLevelSet", name, shown));
        payload.put("level", level == null ? null : level.getName());
        Api.json(response, payload);
    }


    /**
     * Give a logger a level, or none with {@code null}, in every class loader that the file configures. A logger that
     * is not there yet is created: it has the level when the first class asks for it.
     */
    private void setLevel(String name, Level level) throws Exception {
        for (ClassLoader classLoader : configuredByFile()) {
            withClassLoader(classLoader, () -> {
                LogManager manager = LogManager.getLogManager();
                Logger logger = manager.getLogger(name);
                if (logger == null && level != null) {
                    logger = Logger.getLogger(name);
                }
                if (logger != null) {
                    // The root logger of the owner is the one that the others take their level from.
                    logger.setLevel(name.isEmpty() && logger.getParent() != null ? null : level);
                }
                return null;
            });
        }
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
     */
    private File configFile() {
        String named = System.getProperty("java.util.logging.config.file");
        if (named != null && !named.isEmpty()) {
            return new File(withProperties(named));
        }
        return usualFile();
    }


    /**
     * {@code conf/logging.properties} of the server that this web application runs in.
     */
    private File usualFile() {
        return new File(new File(((Context) wrapper.getParent()).getCatalinaBase(), "conf"), "logging.properties");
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
    private String shownPath(File file) {
        return sameFile(usualFile(), file) ? "conf/logging.properties" : file.getAbsolutePath();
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
