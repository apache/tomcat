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
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.UnaryOperator;

import org.apache.catalina.Server;
import org.apache.tomcat.util.json.JSONParser;
import org.apache.tomcat.util.json.ParseException;

/**
 * What was changed in the running server and is not in its files yet.
 * <p>
 * This has to be remembered for as long as the change is in memory only, which can be longer than this web application
 * lives: a restart of the host, the engine or the service restarts this web application too, with a new class loader,
 * and a restart is what makes many changes take effect before they are saved. A field, even a static one, would be gone
 * with it. A system property lasts as long as the JVM, which is exactly as long as an unsaved change does.
 * <p>
 * A component is remembered by its identity and not by its name: one that was read from its file again is a new object
 * without a change.
 * <p>
 * The changes themselves are remembered too, for whoever wants to know what a save would write. System properties can
 * be read in more places than this web application, so a value is only among them when it cannot be a secret.
 */
final class Unsaved {

    /**
     * The servers with a change that a save has not written yet.
     */
    private static final String SERVERS = "org.apache.tomcat.manager2.unsavedServers";

    /**
     * The changes of a server, as a JSON list. The key of the server is the end of the name.
     */
    private static final String CHANGES = "org.apache.tomcat.manager2.unsavedChanges.";

    // What a change has: what was done, the marks of the components from the server down to the one it was done to, and
    // for a setting its name with the value before the first change and the one after the last, where they can be told.
    static final String ACTION = "action";
    static final String PATH = "path";
    static final String SETTING = "setting";
    static final String FROM = "from";
    static final String TO = "to";

    static final String ADDED = "added";
    static final String REMOVED = "removed";
    static final String CHANGED = "changed";


    private Unsaved() {
        // Static methods only
    }


    static void mark(Server server) {
        add(SERVERS, server);
    }


    static boolean isMarked(Server server) {
        return isListed(SERVERS, server) || System.getProperties().containsKey(CHANGES + key(server));
    }


    /**
     * Forget the changes of a server.
     *
     * @return the changes, for {@link #restore}
     */
    static List<Map<String, Object>> clear(Server server) {
        unmark(server);
        return parse(System.getProperties().remove(CHANGES + key(server)));
    }


    private static void unmark(Server server) {
        System.getProperties().computeIfPresent(SERVERS, (name, current) -> {
            List<String> keys = new ArrayList<>(Arrays.asList(String.valueOf(current).split(",")));
            keys.remove(key(server));
            return keys.isEmpty() ? null : String.join(",", keys);
        });
    }


    /**
     * Take back a {@link #clear}, after a save that has failed.
     */
    static void restore(Server server, List<Map<String, Object>> changes) {
        mark(server);
        update(server, newer -> {
            List<Map<String, Object>> all = new ArrayList<>(changes);
            all.addAll(newer);
            return all;
        });
    }


    /**
     * The changes of a server, the oldest one first.
     */
    static List<Map<String, Object>> changes(Server server) {
        return parse(System.getProperties().get(CHANGES + key(server)));
    }


    /**
     * Remember that a component was added. The parts of a component that was added are a part of the addition, and an
     * alias of a host that is there again was not changed.
     *
     * @param path  the marks of the components from the server down to this one
     * @param facts what else is known of the change
     */
    static void added(Server server, List<String> path, Map<String, Object> facts) {
        mark(server);
        unmarkWhenEmpty(server, update(server, changes -> {
            boolean isBack = changes
                    .removeIf(change -> REMOVED.equals(change.get(ACTION)) && path.equals(pathOf(change)));
            if (!isBack && !isNew(changes, path)) {
                changes.add(change(ADDED, path, facts));
            }
            return changes;
        }));
    }


    /**
     * Remember that a component was removed. What was changed in it before does not matter any more, and one that was
     * added after the last save leaves nothing behind.
     *
     * @param path  the marks of the components from the server down to this one
     * @param facts what else is known of the change
     */
    static void removed(Server server, List<String> path, Map<String, Object> facts) {
        mark(server);
        String component = path.get(path.size() - 1);
        unmarkWhenEmpty(server, update(server, changes -> {
            boolean isNew = isNew(changes, path);
            changes.removeIf(change -> pathOf(change).contains(component));
            if (!isNew) {
                changes.add(change(REMOVED, path, facts));
            }
            return changes;
        }));
    }


    /**
     * Remember that a setting of a component was changed. A setting that has the value again that it had before its
     * first change is not changed, and the settings of a component that was added are a part of the addition.
     *
     * @param path    the marks of the components from the server down to this one
     * @param setting the name of the setting
     * @param from    the value before this change
     * @param to      the value after it
     * @param secret  whether the values could be secrets, which are not remembered
     * @param facts   what else is known of the change
     */
    static void changed(Server server, List<String> path, String setting, Object from, Object to, boolean secret,
            Map<String, Object> facts) {
        mark(server);
        if (Objects.equals(text(from), text(to))) {
            unmarkWhenEmpty(server, changes(server));
            return;
        }
        String component = path.get(path.size() - 1);
        unmarkWhenEmpty(server, update(server, changes -> {
            if (isNew(changes, path)) {
                return changes;
            }
            Map<String, Object> change = change(CHANGED, path, facts);
            change.put(SETTING, setting);
            if (!secret) {
                change.put(FROM, from);
                change.put(TO, to);
            }
            for (Map<String, Object> earlier : List.copyOf(changes)) {
                List<String> where = pathOf(earlier);
                if (setting.equals(earlier.get(SETTING)) && component.equals(where.get(where.size() - 1))) {
                    changes.remove(earlier);
                    if (!earlier.containsKey(FROM)) {
                        // The value that is saved is not known, and this is not the change from it.
                        change.remove(FROM);
                        change.remove(TO);
                    } else if (!secret) {
                        if (Objects.equals(text(earlier.get(FROM)), text(to))) {
                            return changes;
                        }
                        change.put(FROM, earlier.get(FROM));
                    }
                }
            }
            changes.add(change);
            return changes;
        }));
    }


    /**
     * The marks of the components from the server down to the one that was changed.
     */
    static List<String> pathOf(Map<String, Object> change) {
        List<String> path = new ArrayList<>();
        if (change.get(PATH) instanceof Collection<?> marks) {
            marks.forEach(mark -> path.add(String.valueOf(mark)));
        }
        return path;
    }


    private static Map<String, Object> change(String action, List<String> path, Map<String, Object> facts) {
        Map<String, Object> change = new LinkedHashMap<>();
        change.put(ACTION, action);
        change.put(PATH, path);
        change.putAll(facts);
        return change;
    }


    /**
     * Whether a component, or one that it is a part of, was added after the last save.
     */
    private static boolean isNew(List<Map<String, Object>> changes, List<String> path) {
        for (Map<String, Object> change : changes) {
            List<String> added = pathOf(change);
            if (ADDED.equals(change.get(ACTION)) && path.contains(added.get(added.size() - 1))) {
                return true;
            }
        }
        return false;
    }


    /**
     * When every change was taken back, the server is as its file has it.
     */
    private static void unmarkWhenEmpty(Server server, List<Map<String, Object>> changes) {
        if (changes.isEmpty()) {
            unmark(server);
        }
    }


    private static List<Map<String, Object>> update(Server server, UnaryOperator<List<Map<String, Object>>> how) {
        Object now = System.getProperties().compute(CHANGES + key(server), (name, current) -> {
            List<Map<String, Object>> changes = how.apply(parse(current));
            return changes.isEmpty() ? null : Json.write(changes);
        });
        return parse(now);
    }


    private static List<Map<String, Object>> parse(Object text) {
        List<Map<String, Object>> changes = new ArrayList<>();
        if (text != null) {
            try {
                for (Object entry : new JSONParser(String.valueOf(text)).parseArray()) {
                    if (entry instanceof Map<?, ?> change) {
                        Map<String, Object> copy = new LinkedHashMap<>();
                        change.forEach((key, value) -> copy.put(String.valueOf(key), value));
                        changes.add(copy);
                    }
                }
            } catch (ParseException e) {
                // Written by nobody but this class. Without the list it is still known that there are changes.
                changes.clear();
            }
        }
        return changes;
    }


    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }


    static String key(Object component) {
        return Integer.toString(System.identityHashCode(component));
    }


    /**
     * A mark that tells a component from every other one, for a path. It says nothing about the component.
     */
    static String markOf(Object component) {
        return Integer.toHexString(System.identityHashCode(component));
    }


    /**
     * What is remembered of a change besides the change itself: which component it was, where, and who did it when.
     *
     * @param parent the component that it is a part of, or {@code null}
     */
    static Map<String, Object> facts(Map<String, Object> component, Map<String, Object> parent, String user) {
        Map<String, Object> facts = new LinkedHashMap<>(component);
        if (parent != null) {
            facts.put("parent", parent);
        }
        facts.put("user", user);
        facts.put("time", Long.valueOf(System.currentTimeMillis()));
        return facts;
    }


    static Map<String, Object> component(Object type, Object name) {
        Map<String, Object> component = new LinkedHashMap<>();
        component.put("type", type);
        component.put("name", name == null ? "" : name);
        return component;
    }


    /**
     * Add a component to one of the lists.
     *
     * @param list      the system property that has the list
     * @param component the component
     */
    static void add(String list, Object component) {
        String key = key(component);
        System.getProperties().merge(list, key,
                (current, added) -> contains(current, key) ? current : current + "," + added);
    }


    static boolean isListed(String list, Object component) {
        return contains(System.getProperty(list), key(component));
    }


    private static boolean contains(Object list, String key) {
        return list != null && ("," + list + ",").contains("," + key + ",");
    }
}
