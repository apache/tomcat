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
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.ResourceBundle;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.startup.LoggingBaseTest;

/**
 * The texts of the pages are in the message file, and the scripts and the page templates ask for them by key. A key
 * that is asked for and is not in the file is shown as the key itself, and nothing else notices: a text that was
 * renamed in the file and not in the script that uses it, for example. This test compares the two.
 */
public class TestManager2PageTexts {

    /** A key as a script names it: a text of its own, in quotes. */
    private static final Pattern IN_SCRIPT = Pattern.compile("(['\"])(manager2\\.ui\\.[A-Za-z0-9_.-]+)\\1");

    /** A key as a page template names it: {@code #{key}}. */
    private static final Pattern IN_TEMPLATE = Pattern.compile("#\\{(manager2\\.ui\\.[A-Za-z0-9_.-]+)\\}");


    @Test
    public void testEveryTextAPageAsksForIsInTheMessageFile() throws IOException {
        Set<String> messages = ResourceBundle
                .getBundle(Constants.Package + ".LocalStrings", Locale.ROOT, getClass().getClassLoader()).keySet();
        File webapp = Manager2WebappTestBase.webappUnderTest(LoggingBaseTest.getBuildDirectory());

        Set<String> asked = new TreeSet<>();
        List<String> missing = new ArrayList<>();
        if (webapp.isDirectory()) {
            check(webapp.toPath(), messages, asked, missing);
        } else {
            try (FileSystem war = FileSystems.newFileSystem(webapp.toPath(), (ClassLoader) null)) {
                check(war.getPath("/"), messages, asked, missing);
            }
        }

        // A search that finds next to nothing has looked in the wrong place, and would pass whatever the pages do.
        Assert.assertTrue("Only " + asked.size() + " texts were found in the pages of " + webapp, asked.size() > 300);
        Assert.assertTrue("Texts that a page asks for and the message file does not have: " + missing,
                missing.isEmpty());
    }


    private static void check(Path root, Set<String> messages, Set<String> asked, List<String> missing)
            throws IOException {
        List<Path> files;
        try (Stream<Path> all = Files.walk(root)) {
            files = all.filter(Files::isRegularFile).filter(TestManager2PageTexts::isPageFile).toList();
        }
        for (Path file : files) {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            Set<String> keys = new TreeSet<>();
            Matcher script = IN_SCRIPT.matcher(text);
            while (script.find()) {
                keys.add(script.group(2));
            }
            Matcher template = IN_TEMPLATE.matcher(text);
            while (template.find()) {
                keys.add(template.group(1));
            }
            for (String key : keys) {
                asked.add(key);
                if (!known(key, messages)) {
                    missing.add(root.relativize(file) + ": " + key);
                }
            }
        }
    }


    private static boolean isPageFile(Path file) {
        String name = file.getFileName().toString();
        return name.endsWith(".js") || name.endsWith(".html");
    }


    /**
     * A key that ends with a dot is the start of a key that a script completes with a value (the type of a
     * component, for example): the message file has to have texts that begin with it.
     */
    private static boolean known(String key, Set<String> messages) {
        if (!key.endsWith(".")) {
            return messages.contains(key);
        }
        for (String message : messages) {
            if (message.startsWith(key)) {
                return true;
            }
        }
        return false;
    }
}
