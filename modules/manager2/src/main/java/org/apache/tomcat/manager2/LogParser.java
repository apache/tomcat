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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.tomcat.util.json.JSONParser;
import org.apache.tomcat.util.json.TokenMgrError;


/**
 * Parsers for the two log families displayed by manager2.
 * <p>
 * <strong>Server logs</strong> are JULI files: one record per line, either in the plain one-line format
 * ({@code org.apache.juli.OneLineFormatter}: {@code 13-Sep-2026 14:53:07.449 INFO [main] org.apache... Message}) or the
 * JSON format ({@code org.apache.juli.JsonFormatter}:
 * {@code {"time":"...","level":"INFO","thread":"main","class":"...","method":"...","message":"..."}}). In the plain
 * format, the stack trace of a record continues on the following lines.
 * <p>
 * <strong>Access logs</strong> are written by {@code org.apache.catalina.valves.AccessLogValve} (pattern based) or
 * {@code org.apache.catalina.valves.JsonAccessLogValve} (one JSON object per line, one attribute per pattern element).
 * For the pattern based format the valve's pattern is converted to a regular expression, so the fields that are
 * available (and therefore filterable) depend on the configured pattern.
 */
public final class LogParser {


    /**
     * A compiled access log pattern: the regular expression, the field names of the capture groups and the ordered list
     * of all field names a record can have (including the fields derived from the request line).
     */
    public static final class AccessParser {

        private final Pattern regex;

        private final List<String> groupFields;

        private final List<String> fields;

        AccessParser(Pattern regex, List<String> groupFields, List<String> fields) {
            this.regex = regex;
            this.groupFields = groupFields;
            this.fields = fields;
        }


        /**
         * The ordered list of field names a record of this format can have.
         *
         * @return the ordered list of field names
         */
        public List<String> getFields() {
            return fields;
        }


        /**
         * Parse one access log line.
         *
         * @param line the line to parse
         *
         * @return the parsed record (field names as keys) or {@code null} if the line does not match the pattern, or
         *             would take too long to match (see {@link BoundedLine})
         */
        public Map<String, Object> parse(String line) {
            Matcher m = regex.matcher(new BoundedLine(line));
            try {
                if (!m.matches()) {
                    return null;
                }
            } catch (BoundedLine.GivenUp | StackOverflowError e) {
                // Too many ways to read the line, or (for a value with thousands of escaped characters) too deep
                // for the matcher: not a line that is read.
                return null;
            }
            Map<String, Object> record = new LinkedHashMap<>();
            for (int i = 0; i < groupFields.size(); i++) {
                String value = m.group(i + 1);
                if (value != null) {
                    record.put(groupFields.get(i), value);
                }
            }
            AccessLogSupport.normalize(record);
            AccessLogSupport.deriveFromRequest(record);
            return record;
        }
    }


    /**
     * A line of the access log as the matcher of an {@link AccessParser} reads it: with a limit on how often the line
     * may be read.
     * <p>
     * The pattern of the access log becomes one regular expression. Where two values without quotes stand next to each
     * other (two request headers, the path and the query string), a line can be split between them in many ways, and
     * for a line that does not match in the end the matcher tries them all. That takes ten seconds for a line of three
     * kilobytes and more than a minute for one of seven. Anyone who sends a request writes such a line (a quote in a
     * header is enough to make it not match), and every line of the file is parsed for every request of the page.
     * <p>
     * A line that matches, or does not, without that search is read a few times per character. The matcher gets many
     * times that, and a line that needs more is given up: it is treated like a line that does not match.
     */
    private static final class BoundedLine implements CharSequence {

        private static final long READS = 20000;
        private static final long READS_PER_CHARACTER = 64;

        private final String line;
        private long left;

        BoundedLine(String line) {
            this.line = line;
            this.left = READS + READS_PER_CHARACTER * line.length();
        }

        @Override
        public char charAt(int index) {
            if (--left < 0) {
                throw GivenUp.INSTANCE;
            }
            return line.charAt(index);
        }

        @Override
        public int length() {
            return line.length();
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return line.subSequence(start, end);
        }

        @Override
        public String toString() {
            return line;
        }


        /**
         * Thrown through the matcher to end a match that takes too long. It carries nothing and is thrown often, so
         * one instance without a stack trace serves.
         */
        private static final class GivenUp extends RuntimeException {

            private static final long serialVersionUID = 1L;

            private static final GivenUp INSTANCE = new GivenUp();

            private GivenUp() {
                super(null, null, false, false);
            }
        }
    }


    /**
     * How a record of the JULI one line log formatter begins: {@code dd-MMM-yyyy HH:mm:ss.SSS}, a space.
     */
    private static final String TIMESTAMP = "\\d{2}-[A-Za-z]{3}-\\d{4} \\d{2}:\\d{2}:\\d{2}\\.\\d{3}";

    private static final Pattern RECORD_START = Pattern.compile("^" + TIMESTAMP + " ");

    /**
     * The single line format of the JULI one line log formatter:
     * {@code dd-MMM-yyyy HH:mm:ss.SSS LEVEL [thread] source.message}
     * <p>
     * The level is everything up to the first bracket: the formatter writes the name of the level in the language of
     * the JVM, and some of those names are two words ("AM FEINSTEN" for FINEST in German). The name of the thread
     * ends at the first closing bracket that is followed by a space, a source and another space: thread names have
     * brackets of their own ("Tomcat JDBC Pool Cleaner[1:2]", which is the thread that reports abandoned
     * connections). Read as one word and as "anything but a bracket", such a line was no record: it was joined to
     * the record before it, and vanished from the table, from the counts and from the filter by level.
     */
    private static final Pattern TEXT_LOG_LINE =
            Pattern.compile("^(" + TIMESTAMP + ") ([^\\[]*[^\\[ ]) \\[(.*?)\\] (\\S+) (.*)$");


    /**
     * Parse one line of a log file whose first line is of the given format. A file can change its format on the way
     * (the formatter was changed while the server ran, which the logging configuration of this application invites),
     * so a line that is not of that format is tried as the other one.
     *
     * @param line the line to parse
     * @param json whether the file starts as a JSON log
     *
     * @return the record, or {@code null} if the line is not a record of either format
     */
    public static Map<String, Object> parseLogLine(String line, boolean json) {
        Map<String, Object> record = json ? parseJsonLogLine(line) : parseTextLogLine(line);
        if (record == null) {
            record = json ? parseTextLogLine(line) : parseJsonLogLine(line);
            // Any JSON object on a line of its own is read as a record. In a text log it only is one when it has
            // what the formatter writes: an application may print JSON of its own.
            if (record != null && !json && (record.get("time") == null || record.get("level") == null)) {
                record = null;
            }
        }
        return record;
    }


    /**
     * Whether the line begins the way a record of the one line formatter begins. A line that does and is not read as
     * a record is no continuation of the record before it.
     *
     * @param line the line
     *
     * @return {@code true} if the line begins with a time stamp
     */
    public static boolean startsLikeARecord(String line) {
        return RECORD_START.matcher(line).lookingAt();
    }


    /**
     * Parse one line of a plain text JULI log file.
     *
     * @param line the line to parse
     *
     * @return a record with the fields {@code time}, {@code level}, {@code thread}, {@code source} and {@code message}
     *             or {@code null} if the line is not a record (for example a continuation line of a stack trace)
     */
    public static Map<String, Object> parseTextLogLine(String line) {
        Matcher m = TEXT_LOG_LINE.matcher(line);
        if (!m.matches()) {
            return null;
        }
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("time", m.group(1));
        record.put("level", m.group(2));
        record.put("thread", m.group(3));
        record.put("source", m.group(4));
        record.put("message", m.group(5));
        return record;
    }


    /**
     * Parse one line of a JSON JULI log file ({@code org.apache.juli.JsonFormatter} output).
     *
     * @param line the line to parse
     *
     * @return a record with the fields {@code time}, {@code level}, {@code thread}, {@code source}, {@code message}
     *             and, when the record has an exception, {@code throwable} (a list of strings); or {@code null} if the
     *             line is not a JSON object
     */
    public static Map<String, Object> parseJsonLogLine(String line) {
        if (line.isEmpty() || line.charAt(0) != '{') {
            return null;
        }
        try {
            Object parsed = new JSONParser(line).parseObject();
            if (!(parsed instanceof Map<?, ?> obj)) {
                return null;
            }
            Map<String, Object> record = new LinkedHashMap<>();
            record.put("time", stringOf(obj.get("time")));
            record.put("level", stringOf(obj.get("level")));
            record.put("thread", stringOf(obj.get("thread")));
            String className = stringOf(obj.get("class"));
            String methodName = stringOf(obj.get("method"));
            if (className != null || methodName != null) {
                StringBuilder source = new StringBuilder();
                if (className != null) {
                    source.append(className);
                }
                if (className != null && methodName != null) {
                    source.append('.');
                }
                if (methodName != null) {
                    source.append(methodName);
                }
                record.put("source", source.toString());
            }
            record.put("message", stringOf(obj.get("message")));
            if (obj.get("throwable") instanceof List<?> thrown && !thrown.isEmpty()) {
                record.put("throwable", thrown);
            }
            return record;
        } catch (Exception | TokenMgrError e) {
            // A line that begins like JSON and is not: the reader of JSON refuses part of what it cannot read with an
            // Error, which ended the whole request where one line was to be passed over.
            return null;
        }
    }


    /**
     * Whether a line is a JSON object, which is how a JSON log writes a record.
     *
     * @param line a line of a log file
     *
     * @return {@code true} when the line can be read as a JSON object
     */
    public static boolean isJsonObject(String line) {
        if (line.isEmpty() || line.charAt(0) != '{') {
            return false;
        }
        try {
            return new JSONParser(line).parseObject() != null;
        } catch (Exception | TokenMgrError e) {
            return false;
        }
    }


    /**
     * Parse one line of a JSON access log ({@code org.apache.catalina.valves.JsonAccessLogValve} output).
     *
     * @param line the line to parse
     *
     * @return the parsed record (the attribute names of the JSON object as keys) or {@code null} if the line is not a
     *             JSON object
     */
    public static Map<String, Object> parseJsonAccessLine(String line) {
        if (line.isEmpty() || line.charAt(0) != '{') {
            return null;
        }
        try {
            Object parsed = new JSONParser(line).parseObject();
            if (!(parsed instanceof Map<?, ?> obj)) {
                return null;
            }
            Map<String, Object> read = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : obj.entrySet()) {
                read.put(String.valueOf(entry.getKey()), entry.getValue());
            }
            Map<String, Object> record = AccessLogSupport.flatten(read);
            AccessLogSupport.normalize(record, false);
            AccessLogSupport.deriveFromRequest(record);
            return record;
        } catch (Exception | TokenMgrError e) {
            // A line that begins like JSON and is not: the reader of JSON refuses part of what it cannot read with an
            // Error, which ended the whole request where one line was to be passed over.
            return null;
        }
    }


    private static String stringOf(Object value) {
        if (value == null) {
            return null;
        }
        return value instanceof String s ? s : String.valueOf(value);
    }


    /**
     * Compile an access log pattern into a line parser. The directive to field name mapping is the one of
     * {@code org.apache.catalina.valves.JsonAccessLogValve}, so that both access log formats expose the same field
     * names.
     *
     * @param pattern the access log pattern (for example {@code %h %l %u %t "%r" %s %b})
     *
     * @return the compiled parser
     *
     * @throws IllegalArgumentException if the pattern uses an unsupported directive or produces a regular expression
     *                                      with more than the maximum number of capture groups
     */
    public static AccessParser compile(String pattern) {
        StringBuilder regex = new StringBuilder(pattern.length() * 2);
        List<String> groupFields = new ArrayList<>();
        StringBuilder literal = new StringBuilder();
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (c != '%') {
                literal.append(c);
                continue;
            }
            if (literal.length() > 0) {
                regex.append(Pattern.quote(literal.toString()));
                literal.setLength(0);
            }
            if (i + 1 >= pattern.length()) {
                throw new IllegalArgumentException(
                        Strings.sm().getString("manager2.accessPatternDangling", pattern));
            }
            char next = pattern.charAt(++i);
            if (next == '%') {
                literal.append('%');
                continue;
            }
            if (next == '{') {
                int close = pattern.indexOf('}', i + 1);
                if (close < 0 || close + 1 >= pattern.length()) {
                    throw new IllegalArgumentException(
                            Strings.sm().getString("manager2.accessPatternMalformed", pattern));
                }
                String key = pattern.substring(i + 1, close);
                char directive = pattern.charAt(close + 1);
                String field = AccessLogSupport.keyedField(directive, key);
                if (field == null) {
                    throw new IllegalArgumentException(
                            Strings.sm().getString("manager2.accessPatternUnsupported", "%{" + key + "}%" + directive));
                }
                regex.append(AccessLogSupport.ESCAPED);
                groupFields.add(field);
                i = close + 1;
                continue;
            }
            String[] directive = AccessLogSupport.directives().get(next);
            if (directive == null) {
                throw new IllegalArgumentException(
                        Strings.sm().getString("manager2.accessPatternUnsupported", "%" + next));
            }
            regex.append(directive[0]);
            groupFields.add(directive[1]);
        }
        if (literal.length() > 0) {
            regex.append(Pattern.quote(literal.toString()));
        }

        Pattern regexPattern;
        try {
            regexPattern = Pattern.compile(regex.toString());
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(Strings.sm().getString("manager2.accessPatternInvalid", pattern), e);
        }

        return new AccessParser(regexPattern, groupFields, AccessLogSupport.displayFields(groupFields));
    }


    private LogParser() {
        // Utility class, do not instantiate
    }
}
