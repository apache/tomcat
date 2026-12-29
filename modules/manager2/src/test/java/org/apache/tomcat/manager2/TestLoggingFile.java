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

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import org.junit.Assert;
import org.junit.Test;

/**
 * Changes to single settings of a {@code logging.properties} file: the setting has its new value, and everything else
 * in the file is as it was.
 */
public class TestLoggingFile {

    private static final String HANDLER = "1catalina.org.apache.juli.AsyncFileHandler";

    private static final String TEXT = "# The log files\n" +
            "handlers = " + HANDLER + ", \\\n" +
            "    java.util.logging.ConsoleHandler\n" +
            "\n" +
            HANDLER + ".level = ALL\n" +
            HANDLER + ".maxDays=90\n" +
            "java.util.logging.ConsoleHandler.level: ALL\n" +
            "\n" +
            "# Debugging, on the next line \\\n" +
            "#org.apache.catalina.level = FINE\n" +
            "org.apache.catalina.core.ContainerBase.[Catalina].[localhost].level = INFO\n" +
            "org.apache.catalina.core.ContainerBase.[Catalina].[localhost].handlers = " + HANDLER + "\n" +
            "\n" +
            "# The end\n";


    @Test
    public void testValueIsReplacedWhereItIs() {
        String changed = change(TEXT, HANDLER + ".maxDays", "30");
        Assert.assertEquals(TEXT.replace(".maxDays=90", ".maxDays = 30"), changed);

        changed = change(TEXT, "org.apache.catalina.core.ContainerBase.[Catalina].[localhost].level", "FINE");
        Assert.assertEquals(TEXT.replace("[localhost].level = INFO", "[localhost].level = FINE"), changed);

        // The value that goes on in the next line is replaced as a whole.
        changed = change(TEXT, "handlers", "java.util.logging.ConsoleHandler");
        Assert.assertEquals(TEXT.replace(HANDLER + ", \\\n    java.util", "java.util"), changed);
    }


    @Test
    public void testNewSettingIsPutToItsKind() {
        // After the other settings of the handler
        String changed = change(TEXT, HANDLER + ".formatter", "org.apache.juli.JsonFormatter");
        Assert.assertEquals(TEXT.replace(".maxDays=90\n",
                ".maxDays=90\n" + HANDLER + ".formatter = org.apache.juli.JsonFormatter\n"), changed);
        // At the end, and not in place of the comment that looks like it
        changed = change(TEXT, "org.apache.catalina.level", "FINE");
        Assert.assertEquals(TEXT + "org.apache.catalina.level = FINE\n", changed);
        // A text without a line end at its end, and one that is empty
        Assert.assertEquals("a.b = c\nd.level = FINE\n", change("a.b = c", "d.level", "FINE"));
        Assert.assertEquals(".level = FINE\n", change("", ".level", "FINE"));
    }


    @Test
    public void testSettingIsTakenOut() {
        String changed = change(TEXT, HANDLER + ".maxDays", null);
        Assert.assertEquals(TEXT.replace(HANDLER + ".maxDays=90\n", ""), changed);
        Assert.assertEquals(TEXT, change(TEXT, "no.such.level", null));
        // Every line with the key: the one before the last would count otherwise.
        Assert.assertEquals("b = 3\n", change("a = 1\na = 2\nb = 3\n", "a", null));
    }


    @Test
    public void testLastOfSeveralLinesCounts() {
        Assert.assertEquals("a = 1\nb = 3\na = 4\n", change("a = 1\nb = 3\na = 2\n", "a", "4"));
    }


    @Test
    public void testLineEndsAndEscapes() {
        Assert.assertEquals("a = 1\r\nb = 3\r\n", change("a = 1\r\nb = 2\r\n", "b", "3"));
        for (String key : List.of("with space.level", "a:b=c.level", "#start.level", "!start.level",
                "back\\slash.level", "[/shop##2].level")) {
            String changed = change(TEXT, key, "FINE");
            Assert.assertEquals(key, TEXT, change(changed, key, null));
        }
        change(TEXT, "a.directory", " C:\\logs #1");
        // A comment does not go on, whatever it ends in.
        Assert.assertEquals("# In C:\\logs\\\na = 2\n", change("# In C:\\logs\\\na = 1\n", "a", "2"));
        // A backslash that is escaped does not make a line go on.
        Assert.assertEquals("a = x\\\\\nb = 2\n", change("a = x\\\\\nb = 1\n", "b", "2"));
    }


    @Test
    public void testLevelsOfLoggersAreToldFromThoseOfHandlers() {
        Properties properties = LoggingFile.parse(TEXT + ".level = WARNING\n" +
                "5unused.org.apache.juli.FileHandler.level = FINE\ncom.example.level = 800\n");
        Map<String,String> levels =
                LoggingFile.loggerLevels(properties, "org.apache.juli.FileHandler"::equals);
        Assert.assertEquals(Map.of("", "WARNING", "com.example", "800",
                "org.apache.catalina.core.ContainerBase.[Catalina].[localhost]", "INFO"), levels);
    }


    @Test
    public void testSettingOfAHandler() {
        Properties properties = LoggingFile.parse(TEXT + "org.apache.juli.AsyncFileHandler.maxDays = 5\n" +
                "org.apache.juli.AsyncFileHandler.suffix = .txt\n");
        Assert.assertEquals("90", LoggingFile.setting(properties, HANDLER, "maxDays"));
        Assert.assertEquals(".txt", LoggingFile.setting(properties, HANDLER, "suffix"));
        Assert.assertNull(LoggingFile.setting(properties, HANDLER, "formatter"));
    }


    /*
     * Change one setting, and check that the log manager would read the new value for it and the old one for every
     * other setting.
     */
    private static String change(String text, String key, String value) {
        Map<String,String> settings = new LinkedHashMap<>();
        settings.put(key, value);
        String changed = LoggingFile.with(text, settings);
        Properties expected = LoggingFile.parse(text);
        if (value == null) {
            expected.remove(key);
        } else {
            expected.setProperty(key, value);
        }
        Assert.assertEquals(expected, LoggingFile.parse(changed));
        Assert.assertEquals(changed, LoggingFile.with(changed, Collections.emptyMap()));
        return changed;
    }
}
