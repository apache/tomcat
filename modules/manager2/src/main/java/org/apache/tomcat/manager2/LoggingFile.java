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

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.function.Predicate;

/**
 * The text of a {@code logging.properties} file: what it sets, read the way the log manager reads it, and the same
 * text with other values for some of its settings.
 */
final class LoggingFile {


    private static final String LEVEL = ".level";


    private LoggingFile() {
    }


    /**
     * What a text sets.
     *
     * @param text the text
     *
     * @return the settings
     *
     * @throws IllegalArgumentException when the text has an escape that is none, which is the one thing that stops
     *                                      the reader of a properties file
     */
    static Properties parse(String text) {
        Properties properties = new Properties();
        try {
            properties.load(new StringReader(text));
        } catch (IOException e) {
            // A text in memory
            throw new IllegalArgumentException(e);
        }
        return properties;
    }


    /**
     * The names of a list of handlers: separated by commas, without the space around them.
     *
     * @param list the list, or {@code null}
     *
     * @return the names
     */
    static List<String> names(String list) {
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
     * The class of a handler. Its name may start with a prefix that tells several handlers of one class apart: a
     * digit, and what follows up to the first dot.
     *
     * @param handler the name of the handler
     *
     * @return the name of the class
     */
    static String className(String handler) {
        if (!handler.isEmpty() && Character.isDigit(handler.charAt(0)) && handler.indexOf('.') >= 0) {
            return handler.substring(handler.indexOf('.') + 1);
        }
        return handler;
    }


    /**
     * A setting of a handler: its own, or else the one for all handlers of its class.
     *
     * @param properties what the file sets
     * @param handler    the name of the handler
     * @param name       the name of the setting, such as {@code maxDays}
     *
     * @return the value, or {@code null} when the file does not set it
     */
    static String setting(Properties properties, String handler, String name) {
        String value = properties.getProperty(handler + "." + name);
        return value != null ? value : properties.getProperty(className(handler) + "." + name);
    }


    /**
     * The levels that a file gives to loggers. The level of a handler is written the same way and is none of them.
     *
     * @param properties     what the file sets
     * @param isHandlerClass whether a name is the name of a handler class
     *
     * @return the levels as they are written in the file, by the name of the logger. The root logger has the empty
     *             name
     */
    static Map<String,String> loggerLevels(Properties properties, Predicate<String> isHandlerClass) {
        List<String> handlers = names(properties.getProperty("handlers"));
        Map<String,String> levels = new TreeMap<>();
        for (String key : properties.stringPropertyNames()) {
            if (key.endsWith(LEVEL)) {
                String name = key.substring(0, key.length() - LEVEL.length());
                if (!handlers.contains(name) && !isHandlerClass.test(className(name))) {
                    levels.put(name, properties.getProperty(key));
                }
            }
        }
        return levels;
    }


    /**
     * The key of the level of a logger.
     *
     * @param logger the name of the logger, empty for the root logger
     *
     * @return the key
     */
    static String levelKey(String logger) {
        return logger + LEVEL;
    }


    /**
     * A text with other values for some settings. Every line that is not about one of these stays as it is, comments
     * and empty lines included. A setting that the text does not have yet is added after the last one about the same
     * thing (the other settings of a handler), or else at the end.
     *
     * @param text     the text
     * @param settings the values by their keys; {@code null} takes a setting out of the text
     *
     * @return the new text
     *
     * @throws IllegalArgumentException when the text cannot be read (see {@link #parse(String)})
     */
    static String with(String text, Map<String,String> settings) {
        List<String> lines = lines(text);
        List<String> keys = new ArrayList<>();
        for (String line : lines) {
            Properties properties = parse(line);
            keys.add(properties.isEmpty() ? null : properties.stringPropertyNames().iterator().next());
        }
        for (Map.Entry<String,String> setting : settings.entrySet()) {
            String key = setting.getKey();
            if (setting.getValue() == null) {
                for (int i = lines.size() - 1; i >= 0; i--) {
                    if (key.equals(keys.get(i))) {
                        lines.remove(i);
                        keys.remove(i);
                    }
                }
                continue;
            }
            String line = escape(key, true) + " = " + escape(setting.getValue(), false);
            // Of several lines with one key, the last one counts.
            int at = keys.lastIndexOf(key);
            if (at >= 0) {
                lines.set(at, line + lineEnd(lines.get(at)));
                continue;
            }
            at = lines.size();
            for (int i = lines.size() - 1; i >= 0; i--) {
                if (keys.get(i) != null && subject(key).equals(subject(keys.get(i)))) {
                    at = i + 1;
                    break;
                }
            }
            if (at > 0 && lineEnd(lines.get(at - 1)).isEmpty()) {
                lines.set(at - 1, lines.get(at - 1) + "\n");
            }
            lines.add(at, line + "\n");
            keys.add(at, key);
        }
        return String.join("", lines);
    }


    /**
     * What a setting is about: its key without the last part.
     */
    private static String subject(String key) {
        return key.substring(0, key.lastIndexOf('.') + 1);
    }


    /**
     * The lines of a text, each with its line end. A line that ends in a backslash goes on in the next one, and the
     * two are one line here. A comment does not go on.
     */
    private static List<String> lines(String text) {
        List<String> lines = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        int from = 0;
        while (from < text.length()) {
            int to = from;
            while (to < text.length() && text.charAt(to) != '\n' && text.charAt(to) != '\r') {
                to++;
            }
            String content = text.substring(from, to);
            if (to < text.length()) {
                to += text.startsWith("\r\n", to) ? 2 : 1;
            }
            boolean begins = line.isEmpty();
            line.append(text, from, to);
            from = to;
            if (begins && isNoSetting(content) || !goesOn(content)) {
                lines.add(line.toString());
                line.setLength(0);
            }
        }
        if (!line.isEmpty()) {
            lines.add(line.toString());
        }
        return lines;
    }


    private static boolean isNoSetting(String line) {
        String content = line.strip();
        return content.isEmpty() || content.charAt(0) == '#' || content.charAt(0) == '!';
    }


    /**
     * Whether a line ends in a backslash that is not the second one of an escaped backslash.
     */
    private static boolean goesOn(String line) {
        int backslashes = 0;
        while (backslashes < line.length() && line.charAt(line.length() - 1 - backslashes) == '\\') {
            backslashes++;
        }
        return backslashes % 2 == 1;
    }


    private static String lineEnd(String line) {
        return line.endsWith("\r\n") ? "\r\n" : line.endsWith("\n") ? "\n" : line.endsWith("\r") ? "\r" : "";
    }


    /**
     * A key or a value as a properties file writes it.
     */
    private static String escape(String text, boolean key) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean special = switch (c) {
                case '\\' -> true;
                case ' ' -> key || i == 0;
                case '=', ':' -> key;
                case '#', '!' -> key && i == 0;
                default -> false;
            };
            if (special) {
                out.append('\\');
            }
            out.append(c);
        }
        return out.toString();
    }
}
