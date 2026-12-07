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
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.io.Serial;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.catalina.Container;
import org.apache.catalina.ContainerServlet;
import org.apache.catalina.Context;
import org.apache.catalina.Host;
import org.apache.catalina.Valve;
import org.apache.catalina.Wrapper;
import org.apache.catalina.valves.AbstractAccessLogValve;


/**
 * The Manager2 log API. Serves the list of server log files (JULI) and of access log files, a filtered tail of one
 * file, and the full raw file for download. Only the most recent part of a file is read for the tail (everything older
 * is discarded), and the records of a response are ordered from most recent to least recent.
 * <p>
 * Both log families are handled in their plain text <em>and</em> their JSON format (the JSON format is used when a log
 * handler or the access log valve is configured with the JSON formatter/valve). For the access log the pattern based
 * format is parsed with the pattern of the configured {@code AccessLogValve} (falling back to the common and combined
 * patterns), so the available fields - and therefore the available filters - depend on the configured pattern.
 * <p>
 * Like the rest of the API that is not part of the read-only status endpoints, this API requires the
 * {@code manager-gui} role.
 */
public class LogsApiServlet extends HttpServlet implements ContainerServlet {


    @Serial
    private static final long serialVersionUID = 1L;


    /**
     * The maximum number of records returned by one request.
     */
    private static final int MAX_LINES = 5000;

    /**
     * The default number of records returned by one request.
     */
    private static final int DEFAULT_LINES = 500;

    /**
     * The maximum number of bytes read from the end of one file.
     */
    private static final long READ_CAP = 16L * 1024 * 1024;

    /**
     * The number of bytes read from the start of a file to detect its format.
     */
    private static final int FORMAT_CAP = 64 * 1024;

    /**
     * Server log file names: the JULI log files of the default {@code logging.properties} (including the console
     * output).
     */
    private static final Pattern SERVER_LOG_NAME = Pattern
            .compile("^(catalina|localhost|manager|host-manager)(\\.\\d{4}-\\d{2}-\\d{2})?\\.(log|out|err)$");

    /**
     * A file name that may be used in the {@code name} request parameter.
     */
    private static final Pattern SAFE_NAME = Pattern.compile("[A-Za-z0-9._-]+");

    /**
     * What the status filter of the access log takes: a status ({@code 404}) or the hundred it is in ({@code 4xx}).
     */
    private static final Pattern STATUS_FILTER = Pattern.compile("[1-5][0-9][0-9]|[1-5][xX][xX]");

    /**
     * The canonical order of the log levels in the level counts.
     */
    private static final String[] LEVEL_ORDER = { "SEVERE", "WARNING", "INFO", "CONFIG", "FINE", "FINER", "FINEST" };


    private transient Wrapper wrapper = null;

    private transient Context context = null;

    private transient Host host = null;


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


    // ------------------------------------------------------------ Request API


    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {

        String path = request.getServletPath();
        String info = request.getPathInfo();
        if (info != null && !info.isEmpty()) {
            path = path + info;
        }

        try {
            if ("/api/logs".equals(path)) {
                list(response, false);
            } else if ("/api/logs/file".equals(path)) {
                read(response, false, request);
            } else if ("/api/logs/download".equals(path)) {
                download(response, false, request);
            } else if ("/api/access-log".equals(path)) {
                list(response, true);
            } else if ("/api/access-log/file".equals(path)) {
                read(response, true, request);
            } else if ("/api/access-log/download".equals(path)) {
                download(response, true, request);
            } else {
                Api.notFound(response);
            }
        } catch (Exception e) {
            log(Strings.sm().getString("manager2.error.logs"), e);
            throw new ServletException(e);
        }
    }


    private void list(HttpServletResponse response, boolean access) throws IOException {

        File dir = logsDirectory();
        if (dir == null) {
            Api.error(response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "LOGS_DIR_MISSING",
                    Strings.sm().getString("manager2.logsDirMissing"));
            return;
        }

        List<Map<String, Object>> files = new ArrayList<>();
        File[] children = dir.listFiles();
        if (children != null) {
            for (File file : children) {
                String name = file.getName();
                // What is listed is what can be read, and the other way round (see resolveRequestFile).
                if (!isLogName(name, access) || resolveLogFile(dir, name) == null) {
                    continue;
                }
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("name", name);
                entry.put("size", Long.valueOf(file.length()));
                entry.put("modified", Long.valueOf(file.lastModified()));
                String format = detectFormat(file);
                entry.put("format", format);
                if (access) {
                    String pattern = findPattern(file, format);
                    entry.put("pattern", pattern);
                    entry.put("fields", findFields(file, format, pattern));
                }
                files.add(entry);
            }
        }
        // The most recent first, and by name where the time is the same. (Two files of the same time were each
        // "before" the other, which the sorting does not put up with: with enough such files, as a log rotation
        // that touches them all leaves behind, it gives up with an exception.)
        files.sort((a, b) -> {
            int byModified =
                    Long.compare(((Number) b.get("modified")).longValue(), ((Number) a.get("modified")).longValue());
            if (byModified != 0) {
                return byModified;
            }
            return String.valueOf(a.get("name")).compareTo(String.valueOf(b.get("name")));
        });

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("logs", files);
        Api.json(response, payload);
    }


    private void read(HttpServletResponse response, boolean access, HttpServletRequest request) throws IOException {

        File file = resolveRequestFile(response, access, request);
        if (file == null) {
            return;
        }

        // A status filter that is none is said to be none. It matched no record, and the answer was an empty list:
        // "4XX" or "40" looked like a log without such requests.
        String status = param(request, "status");
        if (access && status != null && !STATUS_FILTER.matcher(status).matches()) {
            Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "INVALID_FILTER",
                    Strings.sm().getString("manager2.logsStatusFilter", status));
            return;
        }

        int lines;
        try {
            lines = Integer.parseInt(request.getParameter("lines"));
        } catch (Exception e) {
            lines = DEFAULT_LINES;
        }
        lines = Math.max(1, Math.min(MAX_LINES, lines));

        // The part of the file that is read is held once, as its bytes. A line becomes text when it is its turn, and
        // of the records only the most recent ones that were asked for are kept (see Lines and Window).
        Lines rawLines = readTail(file);
        boolean truncated = file.length() > rawLines.byteCount();

        Map<String, Object> payload;
        if (access) {
            payload = readAccessLog(file, rawLines, lines, truncated, param(request, "method"), status,
                    param(request, "user"), param(request, "session"), param(request, "search"));
        } else {
            payload = readServerLog(file, rawLines, lines, truncated, param(request, "level"),
                    param(request, "search"));
        }
        Api.json(response, payload);
    }


    /**
     * Stream the full, unfiltered raw file so that it can be saved.
     */
    private void download(HttpServletResponse response, boolean access, HttpServletRequest request)
            throws IOException {

        File file = resolveRequestFile(response, access, request);
        if (file == null) {
            return;
        }
        response.setContentType("text/plain; charset=utf-8");
        // The length that is announced is the length that is sent. A log that is being written to grows while it is
        // copied, and what was copied was all of it: more than the answer had said it would be, which a client
        // takes as a broken answer (over HTTP/2 the download fails).
        long length = file.length();
        response.setContentLengthLong(length);
        response.setHeader("Content-Disposition", "attachment; filename=\"" + file.getName() + "\"");
        try (InputStream in = Files.newInputStream(file.toPath())) {
            copy(in, response.getOutputStream(), length);
        }
        response.flushBuffer();
    }


    // --------------------------------------------------------- Server logs


    /**
     * The most text of the lines that follow a record that is kept at its beginning, and at its end.
     */
    private static final int CONTINUATION_PART = 32 * 1024;

    /**
     * The most that is kept of one line that follows a record.
     */
    private static final int CONTINUATION_LINE = 8 * 1024;


    /**
     * The lines that follow a log record and belong to it: a stack trace, or text that is no record at all, like what
     * an application prints to the console. There can be a great many of them in a row, and a client that is not
     * signed in can have them written (a login name with line breaks in it is logged as it is).
     * <p>
     * The lines are collected and joined once, when the record is complete. Appending each line to the text of the
     * record copies all the text before it, so that the time grows with the square of the number of lines: minutes for
     * a few megabytes. One record does not get more than a fixed amount of them either: its beginning and its end are
     * kept, and the number of the lines between them is given in their place. The whole file can be downloaded.
     */
    private static final class Continuation {

        private final Map<String, Object> record;
        private final String field;
        private final StringBuilder beginning = new StringBuilder();
        private final ArrayDeque<String> end = new ArrayDeque<>();
        private int endLength = 0;
        private long omitted = 0;

        Continuation(Map<String, Object> record, String field) {
            this.record = record;
            this.field = field;
            if (record.get(field) instanceof String text) {
                beginning.append(text);
            }
        }

        void add(String line) {
            String kept = line.length() > CONTINUATION_LINE ? line.substring(0, CONTINUATION_LINE) : line;
            if (end.isEmpty() && beginning.length() + kept.length() < CONTINUATION_PART) {
                if (beginning.length() > 0) {
                    beginning.append('\n');
                }
                beginning.append(kept);
                return;
            }
            end.addLast(kept);
            endLength += kept.length() + 1;
            while (endLength > CONTINUATION_PART && end.size() > 1) {
                endLength -= end.removeFirst().length() + 1;
                omitted++;
            }
        }

        void finish() {
            StringBuilder text = new StringBuilder(beginning);
            if (omitted > 0) {
                text.append('\n').append(Strings.sm().getString("manager2.logLinesOmitted", Long.valueOf(omitted)));
            }
            for (String line : end) {
                text.append('\n').append(line);
            }
            record.put(field, text.toString());
        }
    }


    /**
     * Copy a number of bytes, and no more than that when there are more.
     *
     * @param in     where the bytes come from
     * @param out    where they go
     * @param length how many of them
     *
     * @return the number of bytes that were copied, which is less than asked for when there were fewer
     *
     * @throws IOException if reading or writing fails
     */
    static long copy(InputStream in, OutputStream out, long length) throws IOException {
        byte[] buffer = new byte[8192];
        long left = length;
        while (left > 0) {
            int read = in.read(buffer, 0, (int) Math.min(buffer.length, left));
            if (read < 0) {
                break;
            }
            out.write(buffer, 0, read);
            left -= read;
        }
        return length - left;
    }


    private Map<String, Object> readServerLog(File file, Lines rawLines, int lines, boolean truncated, String level,
            String search) {

        String format = detectFormat(file);
        // A record goes to the window when the next one begins: until then, lines can still be added to it.
        Window window = new Window(lines, record -> matches(record, level, search));
        Map<String, Integer> levels = new LinkedHashMap<>();
        Map<String, Object> previous = null;
        Continuation continuation = null;
        for (String line : rawLines) {
            Map<String, Object> record = LogParser.parseLogLine(line, "json".equals(format));
            if (record == null) {
                // Continuation line of a stack trace (plain format) or an
                // unparsable line. It belongs to the record before it, or
                // starts a record of its own that only has this text: when
                // there is no record before it, and when it begins like a
                // record (joined to the one before, it would not be seen).
                if (previous == null || LogParser.startsLikeARecord(line)) {
                    if (continuation != null) {
                        continuation.finish();
                        continuation = null;
                    }
                    if (previous != null) {
                        window.add(previous);
                    }
                    record = new LinkedHashMap<>();
                    record.put("raw", line);
                    previous = record;
                    continue;
                }
                if (continuation == null) {
                    continuation = new Continuation(previous, previous.containsKey("raw") ? "raw" : "throwable");
                }
                continuation.add(line);
                continue;
            }
            if (continuation != null) {
                continuation.finish();
                continuation = null;
            }
            String recordLevel = String.valueOf(record.get("level"));
            if (!"null".equals(recordLevel)) {
                levels.merge(recordLevel, 1, Integer::sum);
            }
            if (previous != null) {
                window.add(previous);
            }
            previous = record;
        }
        if (continuation != null) {
            continuation.finish();
        }
        if (previous != null) {
            window.add(previous);
        }

        for (String levelName : LEVEL_ORDER) {
            Integer count = levels.remove(levelName);
            if (count != null) {
                levels.put(levelName, count);
            }
        }


        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("name", file.getName());
        payload.put("format", format);
        payload.put("fields", List.of("time", "level", "thread", "source", "message"));
        payload.put("levels", levels);
        payload.put("total", Long.valueOf(window.total()));
        payload.put("matched", Long.valueOf(window.matched()));
        payload.put("readBytes", Long.valueOf(rawLines.byteCount()));
        payload.put("totalBytes", Long.valueOf(file.length()));
        payload.put("truncated", Boolean.valueOf(truncated));
        payload.put("records", window.newestFirst());
        return payload;
    }


    // ---------------------------------------------------------- Access logs


    private Map<String, Object> readAccessLog(File file, Lines rawLines, int lines, boolean truncated, String method,
            String status, String user, String session, String search) {

        String format = detectFormat(file);
        LogParser.AccessParser parser = null;
        String pattern = null;
        // Why the lines of the file are not read, when they are not: said in the answer, because without columns
        // and counts the page has nothing else to go by.
        String problem = null;
        // The other patterns the file may have lines of: a file that was begun with one pattern can go on with
        // another, when the pattern of the valve was changed on the way.
        List<LogParser.AccessParser> others = new ArrayList<>();
        // The patterns are made ready for a JSON log as well: a line of it that is not JSON is read with them.
        // The newest line says which pattern the file is written with now.
        pattern = choosePattern(rawLines.last());
        List<String> candidates = patternCandidates();
        if (pattern != null && !candidates.contains(pattern)) {
            candidates.add(0, pattern);
        }
        for (String candidate : candidates) {
            try {
                LogParser.AccessParser compiled = LogParser.compile(candidate);
                if (candidate.equals(pattern)) {
                    parser = compiled;
                } else {
                    others.add(compiled);
                }
            } catch (IllegalArgumentException e) {
                if (candidate.equals(pattern)) {
                    problem = e.getMessage();
                }
            }
        }

        Window window = new Window(lines, record -> matches(record, method, status, user, session, search));
        Map<String, Integer> statusClasses = new LinkedHashMap<>();
        for (String bucket : new String[] { "1xx", "2xx", "3xx", "4xx", "5xx", "other" }) {
            statusClasses.put(bucket, 0);
        }
        Map<String, Integer> methodCounts = new LinkedHashMap<>();
        long unparsed = 0;
        for (String line : rawLines) {
            // A line is JSON when it can be read as JSON, whatever the other lines of the file are, and any other
            // line is read with the pattern.
            Map<String, Object> record = LogParser.parseJsonAccessLine(line);
            if (record == null && parser != null) {
                record = parser.parse(line);
            }
            for (int i = 0; record == null && i < others.size(); i++) {
                record = others.get(i).parse(line);
            }
            if (record == null) {
                // A line that the pattern does not read is kept with its text. It is in no count and behind no
                // filter but the search, so the answer says how many there are.
                record = new LinkedHashMap<>();
                record.put("raw", line);
                unparsed++;
            }
            Object statusCode = record.get("statusCode");
            if (statusCode instanceof Number n) {
                int value = n.intValue();
                if (value >= 100 && value <= 599) {
                    statusClasses.merge((value / 100) + "xx", 1, Integer::sum);
                } else {
                    statusClasses.merge("other", 1, Integer::sum);
                }
            }
            if (record.get("method") instanceof String m) {
                methodCounts.merge(m, 1, Integer::sum);
            }
            window.add(record);
        }
        if ("json".equals(format)) {
            // The pattern is not what such a file is written with
            pattern = null;
            problem = null;
        }
        if (problem == null && pattern != null && unparsed > 0 && unparsed == window.total()) {
            problem = Strings.sm().getString("manager2.accessPatternMismatch", pattern);
        }


        List<Map<String, Object>> methods = new ArrayList<>();
        methodCounts.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(20).forEach(entry -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", entry.getKey());
            item.put("count", entry.getValue());
            methods.add(item);
        });

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("name", file.getName());
        payload.put("format", format);
        payload.put("pattern", pattern);
        payload.put("patternProblem", problem);
        payload.put("fields", findFields(file, format, pattern));
        payload.put("statusClasses", statusClasses);
        payload.put("methods", methods);
        payload.put("total", Long.valueOf(window.total()));
        payload.put("unparsed", Long.valueOf(unparsed));
        payload.put("matched", Long.valueOf(window.matched()));
        payload.put("readBytes", Long.valueOf(rawLines.byteCount()));
        payload.put("totalBytes", Long.valueOf(file.length()));
        payload.put("truncated", Boolean.valueOf(truncated));
        payload.put("records", window.newestFirst());
        return payload;
    }


    // -------------------------------------------------------------- Filters


    private static boolean matches(Map<String, Object> record, String level, String search) {
        if (level != null && !level.isEmpty()) {
            Object recordLevel = record.get("level");
            if (!(recordLevel instanceof String l) || !l.equalsIgnoreCase(level)) {
                return false;
            }
        }
        return search == null || search.isEmpty() || containsSearch(record, search);
    }


    private static boolean matches(Map<String, Object> record, String method, String status, String user,
            String session, String search) {
        if (method != null && !method.isEmpty()) {
            Object recordMethod = record.get("method");
            if (!(recordMethod instanceof String m) || !m.equalsIgnoreCase(method)) {
                return false;
            }
        }
        if (status != null && !status.isEmpty() && !statusMatches(record, status)) {
            return false;
        }
        if (user != null && !user.isEmpty() && !fieldMatches(record, new String[] { "user", "logicalUserName" }, user)) {
            return false;
        }
        if (session != null && !session.isEmpty() && !fieldMatches(record, new String[] { "sessionId" }, session)) {
            return false;
        }
        return search == null || search.isEmpty() || containsSearch(record, search);
    }


    private static boolean statusMatches(Map<String, Object> record, String wanted) {
        Object statusCode = record.get("statusCode");
        if (!(statusCode instanceof Number n)) {
            return false;
        }
        int status = n.intValue();
        if (!STATUS_FILTER.matcher(wanted).matches()) {
            return false;
        }
        if (Character.toLowerCase(wanted.charAt(2)) == 'x') {
            return status / 100 == wanted.charAt(0) - '0';
        }
        return status == Integer.parseInt(wanted);
    }


    /**
     * Case-insensitive "contains" match of the wanted text in one of the given fields.
     */
    private static boolean fieldMatches(Map<String, Object> record, String[] keys, String wanted) {
        String needle = wanted.toLowerCase(Locale.ROOT);
        for (String key : keys) {
            Object value = record.get(key);
            if (value instanceof String s && s.toLowerCase(Locale.ROOT).contains(needle)) {
                return true;
            }
        }
        return false;
    }


    /**
     * Case-insensitive "contains" match of the wanted text in the printable values of a record.
     */
    private static boolean containsSearch(Map<String, Object> record, String wanted) {
        String needle = wanted.toLowerCase(Locale.ROOT);
        for (Map.Entry<String, Object> entry : record.entrySet()) {
            Object value = entry.getValue();
            if (value instanceof String s) {
                if (s.toLowerCase(Locale.ROOT).contains(needle)) {
                    return true;
                }
            } else if (value instanceof Number) {
                if (String.valueOf(value).contains(needle)) {
                    return true;
                }
            } else if (value instanceof List<?> list) {
                for (Object item : list) {
                    if (item instanceof String s && s.toLowerCase(Locale.ROOT).contains(needle)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }


    // ------------------------------------------------------------- Helpers


    /**
     * The logs directory of this Tomcat instance.
     *
     * @return the directory or {@code null} when it cannot be determined or does not exist
     */
    private static File logsDirectory() {
        String base = System.getProperty("catalina.base");
        if (base == null) {
            return null;
        }
        File dir = new File(base, "logs");
        return dir.isDirectory() ? dir : null;
    }


    /**
     * Whether a file name is the name of a log file of the kind that is asked for: the logs of the server, or the
     * access logs.
     */
    private static boolean isLogName(String name, boolean access) {
        return access ? isAccessLogName(name) : SERVER_LOG_NAME.matcher(name).matches();
    }


    /**
     * Whether a file name is one that the access log valve writes ({@code [host]_access_log.date.suffix} by default).
     * The name is looked at with plain text checks: the regular expression they replace ({@code .*access_log.*} and
     * a suffix) took time that grew with the square of the length of a name that repeats "access_log".
     */
    private static boolean isAccessLogName(String name) {
        return name.contains("access_log") && (name.endsWith(".txt") || name.endsWith(".log"));
    }


    /**
     * The file that a request names, when it is one that the list of its kind shows. The directory of the logs has
     * other files as well (a heap dump that the JVM wrote there, the logs of applications, archives), and the
     * requests for a file used to take any of them, and a log of the server as an access log.
     *
     * @return the file, or {@code null} when the request has been answered with an error
     */
    private static File resolveRequestFile(HttpServletResponse response, boolean access, HttpServletRequest request)
            throws IOException {
        File dir = logsDirectory();
        if (dir == null) {
            Api.error(response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "LOGS_DIR_MISSING",
                    Strings.sm().getString("manager2.logsDirMissing"));
            return null;
        }
        String name = request.getParameter("name");
        if (name == null || !SAFE_NAME.matcher(name).matches()) {
            Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "INVALID_NAME",
                    Strings.sm().getString("manager2.invalidLogName"));
            return null;
        }
        File file = isLogName(name, access) ? resolveLogFile(dir, name) : null;
        if (file == null) {
            Api.notFound(response);
            return null;
        }
        return file;
    }


    /**
     * A file inside the given directory, or {@code null} when the name escapes the directory or does not exist.
     */
    private static File resolveLogFile(File dir, String name) {
        File file = new File(dir, name);
        try {
            if (!file.getCanonicalFile().toPath().startsWith(dir.getCanonicalFile().toPath()) || !file.isFile()) {
                return null;
            }
        } catch (IOException e) {
            return null;
        }
        return file;
    }


    /**
     * Read the last {@link #READ_CAP} bytes of a file, starting on a line boundary.
     */
    private static Lines readTail(File file) throws IOException {
        long length = file.length();
        long offset = Math.max(0, length - READ_CAP);
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            raf.seek(offset);
            byte[] buffer = new byte[(int) (length - offset)];
            if (buffer.length > 0) {
                raf.readFully(buffer);
            }
            if (offset == 0) {
                return new Lines(buffer, 0);
            }
            // The part begins in the middle of a line: the lines begin after it.
            int i = 0;
            while (i < buffer.length && buffer[i] != '\n') {
                i++;
            }
            return new Lines(buffer, Math.min(buffer.length, i + 1));
        }
    }


    /**
     * The lines of the part of a file that is read, without the empty ones. The part is held once, as the bytes that
     * were read, and a line becomes text when it is its turn: holding the part as one text, cut into a list of lines,
     * took several times its size for every request, which is every change of a filter of the page.
     */
    static final class Lines implements Iterable<String> {

        private final byte[] data;
        private final int from;

        Lines(byte[] data, int from) {
            this.data = data;
            this.from = from;
        }

        /**
         * @return the number of bytes that the lines are read from
         */
        long byteCount() {
            return data.length - from;
        }

        /**
         * @return the last line that is not empty, or {@code null} when there is none
         */
        String last() {
            int end = data.length;
            while (end > from) {
                int start = end;
                while (start > from && data[start - 1] != '\n') {
                    start--;
                }
                String line = text(start, end);
                if (line != null) {
                    return line;
                }
                end = start - 1;
            }
            return null;
        }

        /*
         * The text between two positions without the carriage return of its line end, or null when that is empty.
         */
        private String text(int start, int end) {
            int last = end > start && data[end - 1] == '\r' ? end - 1 : end;
            return last > start ? new String(data, start, last - start, StandardCharsets.UTF_8) : null;
        }

        @Override
        public Iterator<String> iterator() {
            return new Iterator<>() {

                private int position = from;
                private String next = advance();

                private String advance() {
                    while (position < data.length) {
                        int start = position;
                        int end = start;
                        while (end < data.length && data[end] != '\n') {
                            end++;
                        }
                        position = end + 1;
                        String line = text(start, end);
                        if (line != null) {
                            return line;
                        }
                    }
                    return null;
                }

                @Override
                public boolean hasNext() {
                    return next != null;
                }

                @Override
                public String next() {
                    if (next == null) {
                        throw new NoSuchElementException();
                    }
                    String line = next;
                    next = advance();
                    return line;
                }
            };
        }
    }


    /**
     * What a request wants of the records of a file: how many there are, how many of them it asked for, and the most
     * recent of those. A record that is not among them is let go as soon as it is counted, so that a request holds
     * as many records as it shows and not as many as the file has.
     */
    static final class Window {

        private final int limit;
        private final Predicate<Map<String, Object>> wanted;
        private final ArrayDeque<Map<String, Object>> kept = new ArrayDeque<>();
        private long total = 0;
        private long matched = 0;

        Window(int limit, Predicate<Map<String, Object>> wanted) {
            this.limit = limit;
            this.wanted = wanted;
        }

        /**
         * Count a record, which is complete, and keep it when it is one of the most recent that were asked for.
         *
         * @param record the next record of the file
         */
        void add(Map<String, Object> record) {
            total++;
            if (!wanted.test(record)) {
                return;
            }
            matched++;
            kept.addLast(record);
            if (kept.size() > limit) {
                kept.removeFirst();
            }
        }

        long total() {
            return total;
        }

        long matched() {
            return matched;
        }

        /**
         * @return the records that are kept, from the most recent to the least recent (they are added in the order
         *             of the file, from the oldest to the most recent)
         */
        List<Map<String, Object>> newestFirst() {
            List<Map<String, Object>> result = new ArrayList<>(kept);
            Collections.reverse(result);
            return result;
        }
    }


    /**
     * Detect the format of a log file from its first non-empty line: a line that starts with
     * {@code &#123;} is JSON, anything else is plain text.
     */
    private static String detectFormat(File file) {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            int toRead = (int) Math.min(FORMAT_CAP, file.length());
            byte[] buffer = new byte[toRead];
            if (toRead > 0) {
                raf.readFully(buffer);
            }
            String content = new String(buffer, StandardCharsets.UTF_8);
            for (String line : content.split("\\r?\\n", -1)) {
                if (line.isEmpty()) {
                    continue;
                }
                // A JSON log, when its first line is JSON: a brace alone does not make it one, and the first field
                // of an access log line can be something that the client sent.
                return LogParser.isJsonObject(line) ? "json" : "text";
            }
        } catch (IOException e) {
            return "text";
        }
        return "text";
    }


    /**
     * The access log pattern that applies to a file: the pattern of the configured access log valve (when present) or,
     * for plain text files, one of the standard patterns that matches the first line.
     */
    private String findPattern(File file, String format) {
        if ("json".equals(format)) {
            return findValvePattern();
        }
        return choosePattern(firstNonEmptyLine(file));
    }


    /**
     * The patterns a text access log may be written with, the likeliest first: the pattern of the valve of this
     * host, then the two standard ones. A file can be of another valve (of an application, of another host), of a
     * valve whose pattern was changed since, or of a valve whose pattern is a list of fields of another kind
     * (ExtendedAccessLogValve): then one of the standard patterns may still read it.
     */
    private List<String> patternCandidates() {
        List<String> candidates = new ArrayList<>();
        String valvePattern = findValvePattern();
        if (valvePattern != null) {
            candidates.add(valvePattern);
        }
        for (String standard : new String[] { org.apache.catalina.valves.Constants.AccessLog.COMBINED_PATTERN,
                org.apache.catalina.valves.Constants.AccessLog.COMMON_PATTERN }) {
            if (!candidates.contains(standard)) {
                candidates.add(standard);
            }
        }
        return candidates;
    }


    /**
     * The pattern that reads the given line of a file: the first of the candidates that does. When none does, the
     * pattern of the valve, which the answer then names as the one that does not fit.
     */
    private String choosePattern(String line) {
        if (line != null) {
            for (String candidate : patternCandidates()) {
                try {
                    if (LogParser.compile(candidate).parse(line) != null) {
                        return candidate;
                    }
                } catch (IllegalArgumentException e) {
                    // Try the next candidate.
                }
            }
        }
        return findValvePattern();
    }


    /**
     * The ordered list of fields a record of this file can have.
     */
    private List<String> findFields(File file, String format, String pattern) {
        if ("json".equals(format)) {
            String firstLine = firstNonEmptyLine(file);
            if (firstLine == null) {
                return null;
            }
            Map<String, Object> record = LogParser.parseJsonAccessLine(firstLine);
            if (record == null) {
                return null;
            }
            return new ArrayList<>(record.keySet());
        }
        if (pattern != null) {
            try {
                return LogParser.compile(pattern).getFields();
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
        return null;
    }


    private static String firstNonEmptyLine(File file) {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            int toRead = (int) Math.min(FORMAT_CAP, file.length());
            byte[] buffer = new byte[toRead];
            if (toRead > 0) {
                raf.readFully(buffer);
            }
            String content = new String(buffer, StandardCharsets.UTF_8);
            for (String line : content.split("\\r?\\n", -1)) {
                if (!line.isEmpty()) {
                    return line;
                }
            }
        } catch (IOException e) {
            return null;
        }
        return null;
    }


    /**
     * The pattern of the access log valve installed on this host or its engine, or {@code null} when no access log
     * valve is configured.
     */
    private String findValvePattern() {
        if (host == null) {
            return null;
        }
        String pattern = firstValvePattern(host);
        if (pattern != null) {
            return pattern;
        }
        Container engine = host.getParent();
        return engine == null ? null : firstValvePattern(engine);
    }


    private static String firstValvePattern(Container container) {
        for (Valve valve : container.getPipeline().getValves()) {
            if (valve instanceof AbstractAccessLogValve accessLogValve) {
                String pattern = accessLogValve.getPattern();
                if (pattern != null && !pattern.isEmpty()) {
                    return pattern;
                }
            }
        }
        return null;
    }


    private static String param(HttpServletRequest request, String name) {
        String value = request.getParameter(name);
        return (value == null || value.isEmpty()) ? null : value;
    }


    @Override
    public String getServletInfo() {
        return "Manager2 Logs API";
    }
}
