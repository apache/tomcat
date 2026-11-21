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
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;


/**
 * Shared helpers for access log records, independent of the format that produced them. The field names are the
 * attribute names of {@code org.apache.catalina.valves.JsonAccessLogValve}, so that the pattern based and the JSON
 * access log format expose the same fields.
 */
final class AccessLogSupport {


    /**
     * A value that the valve writes escaped: a quote as {@code \"}, a backslash as {@code \\}, and what is not a
     * printable ASCII character as {@code \}{@code uXXXX}. Such a value ends at the first quote that is not escaped.
     * Read as "anything but a quote", a value with a quote in it (a {@code User-Agent} is enough) ended early, and
     * its line matched nothing: the request was in no count and behind no filter.
     * <p>
     * The expression takes the runs of plain characters in one piece and loops once per escape, so that the matcher
     * does not go one level deeper for every character of a line.
     */
    static final String ESCAPED = "([^\"\\\\]*(?:\\\\.[^\"\\\\]*)*)";


    /**
     * The directive to regular expression and field name mapping. The regular expressions are capturing groups; the
     * character values that the valve writes for "not available" ({@code -}) are accepted by the numeric ones.
     */
    private static final Map<Character, String[]> DIRECTIVES;
    static {
        Map<Character, String[]> map = new HashMap<>();
        map.put('a', new String[] { "(\\S+)", "remoteAddr" });
        map.put('A', new String[] { "(\\S+)", "localAddr" });
        map.put('b', new String[] { "(-?\\d+|-)", "size" });
        map.put('B', new String[] { "(-?\\d+|-)", "byteSentNC" });
        map.put('D', new String[] { "(\\d+)", "elapsedTime" });
        // A dash for an answer that was never begun, which is how a request that was refused early ends.
        map.put('F', new String[] { "(\\d+|-)", "firstByteTime" });
        map.put('h', new String[] { "(\\S+)", "host" });
        map.put('H', new String[] { "(\\S+)", "protocol" });
        map.put('I', new String[] { "(\\S+)", "threadName" });
        map.put('l', new String[] { "(\\S+)", "logicalUserName" });
        map.put('m', new String[] { "(\\S+)", "method" });
        map.put('p', new String[] { "(\\d+)", "port" });
        map.put('q', new String[] { "(\\S*)", "query" });
        map.put('r', new String[] { ESCAPED, "request" });
        map.put('s', new String[] { "(\\d{3}|-)", "statusCode" });
        map.put('S', new String[] { "(\\S+)", "sessionId" });
        map.put('t', new String[] { "(\\[[^\\]]*\\])", "time" });
        map.put('T', new String[] { "(\\d+(?:\\.\\d+)?)", "elapsedTimeS" });
        // A user name is written without quotes and can have spaces in it (the subject of a client certificate,
        // "CN=John Smith, OU=People"): words with single spaces between them, as few as the rest of the line allows.
        map.put('u', new String[] { "(\\S+(?: \\S+)*?)", "user" });
        // A path ends where a query begins: with the query written right after it (%U%q) the path took the query
        // as well.
        map.put('U', new String[] { "([^\\s?]+)", "path" });
        map.put('v', new String[] { "(\\S+)", "localServerName" });
        map.put('X', new String[] { "(\\S+)", "connectionStatus" });
        DIRECTIVES = Collections.unmodifiableMap(map);
    }


    /**
     * The field name prefix of the keyed directives ({@code %{name}x}).
     */
    private static final Map<Character, String> KEYED_PREFIXES;
    static {
        Map<Character, String> map = new HashMap<>();
        map.put('a', "remoteAddr");
        map.put('c', "cookie");
        map.put('i', "header");
        map.put('L', "identifier");
        map.put('o', "responseHeader");
        map.put('p', "port");
        map.put('r', "requestAttribute");
        map.put('s', "sessionAttribute");
        map.put('t', "time");
        // The time taken in a unit of choice: %{ms}T, %{us}T, %{ns}T, %{s}T, %{fracsec}T.
        map.put('T', "elapsedTime");
        KEYED_PREFIXES = Collections.unmodifiableMap(map);
    }


    private AccessLogSupport() {
        // Utility class, do not instantiate
    }


    static Map<Character, String[]> directives() {
        return DIRECTIVES;
    }


    /**
     * The field name of a keyed directive or {@code null} if the directive is not supported.
     */
    static String keyedField(char directive, String key) {
        String prefix = KEYED_PREFIXES.get(directive);
        if (prefix == null) {
            return null;
        }
        return prefix + "-" + key;
    }


    /**
     * The ordered list of all field names a record can have: the fields of the capture groups plus, when the request
     * line is logged but not the method, path, query or protocol individually, the fields derived from it (inserted
     * directly after the request).
     */
    static List<String> displayFields(List<String> groupFields) {
        List<String> fields = new ArrayList<>(groupFields);
        if (fields.contains("request")) {
            boolean missing = !fields.contains("method") || !fields.contains("path") || !fields.contains("query") ||
                    !fields.contains("protocol");
            if (missing) {
                int at = fields.indexOf("request") + 1;
                List<String> derived = new ArrayList<>();
                for (String name : new String[] { "method", "path", "query", "protocol" }) {
                    if (!fields.contains(name)) {
                        derived.add(name);
                    }
                }
                fields.addAll(at, derived);
            }
        }
        return fields;
    }


    /**
     * Normalize a parsed record: convert the common {@code -} marker to {@code null}, remove the square brackets of the
     * time and convert the numeric fields to numbers.
     */
    static void normalize(Map<String, Object> record) {
        normalize(record, true);
    }


    /**
     * The same for a record whose values may be decoded already: those of a JSON log are, by the reading of the
     * JSON, and decoded a second time a value that has a backslash of its own came out as another value.
     *
     * @param record  the record
     * @param escaped whether the values are as the valve wrote them into a text log
     */
    static void normalize(Map<String, Object> record, boolean escaped) {
        Object time = record.get("time");
        if (time instanceof String t && t.startsWith("[") && t.endsWith("]")) {
            record.put("time", t.substring(1, t.length() - 1));
        }
        // The query is written with its question mark (%q) and is taken from the request line without it: without
        // it in both cases. One that is empty is none.
        if (record.get("query") instanceof String query) {
            String text = query.startsWith("?") ? query.substring(1) : query;
            record.put("query", text.isEmpty() ? "-" : text);
        }
        for (Map.Entry<String, Object> entry : record.entrySet()) {
            if (entry.getValue() instanceof String s) {
                if ("-".equals(s)) {
                    entry.setValue(null);
                } else {
                    entry.setValue(numberOf(entry.getKey(), escaped ? unescape(s) : s));
                }
            }
        }
    }


    /**
     * The objects in which a JSON access log keeps the values that have a name of their own, each with the letter of
     * its directive ({@code %{name}i} and so on), as {@code org.apache.catalina.valves.JsonAccessLogValve} names
     * them.
     */
    private static final Map<String, Character> JSON_OBJECTS = Map.of("cookies", Character.valueOf('c'),
            "requestHeaders", Character.valueOf('i'), "responseHeaders", Character.valueOf('o'), "requestAttributes",
            Character.valueOf('r'), "sessionAttributes", Character.valueOf('s'));


    /**
     * Give the values that a JSON access log keeps in objects of their own (the request headers, for example) the
     * names they have in a text log: {@code header-User-Agent}. Left as objects, they were a cell that said
     * "[object Object]", they had no filter, and the search did not look into them.
     *
     * @param record the record as it was read from the JSON
     *
     * @return the record with a field for each such value, in the place of the object
     */
    static Map<String, Object> flatten(Map<String, Object> record) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : record.entrySet()) {
            Character directive = JSON_OBJECTS.get(entry.getKey());
            if (directive != null && entry.getValue() instanceof Map<?, ?> values) {
                for (Map.Entry<?, ?> value : values.entrySet()) {
                    result.put(keyedField(directive.charValue(), String.valueOf(value.getKey())), value.getValue());
                }
            } else {
                result.put(entry.getKey(), entry.getValue());
            }
        }
        return result;
    }


    /**
     * Take back what the valve escaped (see {@link #ESCAPED}), so that a value is shown, and searched, as it was
     * sent. A backslash that starts none of the three escapes is left as it is: a file written by a server that
     * does not escape has them.
     */
    static String unescape(String value) {
        int backslash = value.indexOf('\\');
        if (backslash < 0) {
            return value;
        }
        StringBuilder result = new StringBuilder(value.length());
        int from = 0;
        while (backslash >= 0 && backslash + 1 < value.length()) {
            char next = value.charAt(backslash + 1);
            int length = 0;
            char decoded = 0;
            if (next == '\\' || next == '"') {
                length = 2;
                decoded = next;
            } else if (next == 'u' && backslash + 6 <= value.length()) {
                try {
                    decoded = (char) Integer.parseInt(value.substring(backslash + 2, backslash + 6), 16);
                    length = 6;
                } catch (NumberFormatException e) {
                    // Not an escape.
                }
            }
            if (length > 0) {
                result.append(value, from, backslash).append(decoded);
                from = backslash + length;
                backslash = value.indexOf('\\', from);
            } else {
                backslash = value.indexOf('\\', backslash + 1);
            }
        }
        return result.append(value, from, value.length()).toString();
    }


    /**
     * Split the request line of a record into method, path, query and protocol when those fields are not present
     * individually.
     */
    static void deriveFromRequest(Map<String, Object> record) {
        if (!(record.get("request") instanceof String request) || record.containsKey("method")) {
            return;
        }
        int i1 = request.indexOf(' ');
        if (i1 <= 0) {
            return;
        }
        String method = request.substring(0, i1);
        int i2 = request.indexOf(' ', i1 + 1);
        String target = i2 >= 0 ? request.substring(i1 + 1, i2) : request.substring(i1 + 1);
        String protocol = i2 >= 0 && i2 + 1 < request.length() ? request.substring(i2 + 1) : null;
        record.putIfAbsent("method", method);
        int q = target.indexOf('?');
        if (q >= 0) {
            record.putIfAbsent("path", target.substring(0, q));
            record.putIfAbsent("query", target.substring(q + 1));
        } else {
            record.putIfAbsent("path", target);
        }
        if (protocol != null) {
            record.putIfAbsent("protocol", protocol);
        }
    }


    private static Object numberOf(String key, String value) {
        switch (key) {
            case "statusCode": {
                try {
                    return Integer.valueOf(value);
                } catch (NumberFormatException e) {
                    return value;
                }
            }
            case "port":
            case "elapsedTime":
            case "firstByteTime": {
                try {
                    return Long.valueOf(value);
                } catch (NumberFormatException e) {
                    return value;
                }
            }
            case "size":
            case "byteSentNC": {
                try {
                    return Long.valueOf(value);
                } catch (NumberFormatException e) {
                    return value;
                }
            }
            case "elapsedTimeS": {
                try {
                    return Double.valueOf(value);
                } catch (NumberFormatException e) {
                    return value;
                }
            }
            default:
                return value;
        }
    }
}
