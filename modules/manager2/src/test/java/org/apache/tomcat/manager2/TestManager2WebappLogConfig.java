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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogManager;
import java.util.logging.Logger;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.startup.SimpleHttpClient;
import org.apache.juli.ClassLoaderLogManager;
import org.apache.tomcat.util.json.JSONParser;

/**
 * The log configuration API of the manager2 webapp: saving (with backup) and applying {@code conf/logging.properties}
 * and setting logger levels. These tests mutate JVM-global state (the system property that names the file of the log
 * manager, the JULI loggers), so they live in their own class: the JUnit task runs them sequentially within a single
 * thread while the other test classes of the suite run in parallel.
 * <p>
 * A test that saves the file has to say where it is, with a file of its own named by
 * {@code java.util.logging.config.file} (see {@link #useLoggingFile(File)}). The editor writes the file that the log
 * manager was started with, and the JVM of a test is started with {@code conf/logging.properties} of the Tomcat
 * build it runs from.
 */
public class TestManager2WebappLogConfig extends Manager2WebappTestBase {

    @Test
    public void testLogConfigSaveBackupAndApply() throws Exception {
        setup(false);

        // A file of its own for the test, in place of the one that the JVM
        // was started with. It is kept under the per-test-class temporary
        // directory so that test classes running in parallel never share
        // (and delete) the same path.
        File base = new File(getTemporaryDirectory(), "manager2-logconfig");
        deleteRecursive(base);
        File conf = new File(base, "conf");
        Assert.assertTrue(conf.mkdirs());
        addDeleteOnTearDown(base);
        File file = new File(conf, "logging.properties");
        writeLogFile(file, "# original\nhandlers = java.util.logging.ConsoleHandler\n");
        String started = useLoggingFile(file);
        try {
            SimpleHttpClient client = new TestClient();
            client.setPort(getPort());
            client.connect();
            String token = loginAndGetToken(client, "manager1");

            // The saved text is served back. The handler property is kept so
            // that a (hypothetical) apply on a JULI that supports it does not
            // strip the JVM's logging.
            request(client, "POST", MANAGER2 + "/api/logs/config/file", token,
                    "{\"text\":\"# edited\\nhandlers = java.util.logging.ConsoleHandler\\n\"}", 200);
            String body = client.getResponseBody();
            Assert.assertTrue(body.contains("\"backup\":\"logging.properties."));
            Assert.assertEquals("# edited\nhandlers = java.util.logging.ConsoleHandler\n", readFile(file));

            // A backup of the previous file was kept next to it.
            File[] backups = conf.listFiles((dir, name) -> name.startsWith("logging.properties."));
            Assert.assertNotNull(backups);
            Assert.assertEquals(1, backups.length);
            Assert.assertTrue(readFile(backups[0]).contains("# original"));

            // Apply: supported only with a JULI that provides the reconfigure
            // methods; the test JVM normally runs the default LogManager, in
            // which case the API must report it cleanly instead of failing.
            request(client, "GET", MANAGER2 + "/api/logs/config", null, null, 200);
            body = client.getResponseBody();
            Assert.assertTrue(body.contains("# edited"));
            Assert.assertTrue(body.contains("\"exists\":true"));
            if (body.contains("\"liveApply\":true")) {
                request(client, "POST", MANAGER2 + "/api/logs/config/apply", token, "{}", 200);
            } else {
                request(client, "POST", MANAGER2 + "/api/logs/config/apply", token, "{}", 501);
                Assert.assertTrue(client.getResponseBody().contains("LIVE_UNSUPPORTED"));
            }

            // A missing body field is rejected.
            request(client, "POST", MANAGER2 + "/api/logs/config/file", token, "{}", 400);
            // A body that is not valid JSON is the fault of the request, also where the parser reports it with an
            // Error (here: a body that ends inside a string).
            request(client, "POST", MANAGER2 + "/api/logs/config/file", token, "{\"text\":\"handlers = ", 400);
            Assert.assertTrue(client.getResponseBody().contains("\"error\":\"INVALID_JSON\""));
            request(client, "POST", MANAGER2 + "/api/logs/config/apply", null, "{}", 403);

            client.disconnect();
        } finally {
            restoreLoggingFile(started);
        }
    }


    /*
     * The file is saved the way the log manager reads it: every byte a character. It was read and written as UTF-8,
     * so that an accented letter in it came back from a save as three other bytes, and one that was typed was read
     * by the log manager as two characters. The save also made a plain file of a link, turned the line ends of
     * Windows into line feeds, and kept a copy of the file at every save, also when nothing had changed.
     */
    @Test
    public void testSaveKeepsTheFileAsTheLogManagerReadsIt() throws Exception {
        setup(false);

        File base = new File(getTemporaryDirectory(), "manager2-logconfig-bytes");
        deleteRecursive(base);
        File conf = new File(base, "conf");
        Assert.assertTrue(conf.mkdirs());
        addDeleteOnTearDown(base);
        // The file is somewhere else, and conf/logging.properties is a link to it
        File real = new File(base, "the-real-logging.properties");
        String handlers = "handlers = java.util.logging.ConsoleHandler";
        byte[] original = ("# caf\u00e9\r\n" + handlers + "\r\n").getBytes(StandardCharsets.ISO_8859_1);
        Files.write(real.toPath(), original);
        Assert.assertTrue(real.setLastModified(System.currentTimeMillis() - 60000));
        File file = new File(conf, "logging.properties");
        try {
            Files.createSymbolicLink(file.toPath(), real.toPath());
        } catch (UnsupportedOperationException | IOException e) {
            Assume.assumeNoException("Links cannot be made here", e);
        }
        String started = useLoggingFile(file);
        try {
            SimpleHttpClient client = new TestClient();
            client.setPort(getPort());
            client.connect();
            String token = loginAndGetToken(client, "manager1");

            request(client, "GET", MANAGER2 + "/api/logs/config", null, null, 200);
            // The client reads the answer as ISO-8859-1, and it is UTF-8
            String answer = new String(client.getResponseBody().getBytes(StandardCharsets.ISO_8859_1),
                    StandardCharsets.UTF_8);
            Map<?,?> loaded = (Map<?,?>) new JSONParser(answer).parseObject().get("file");
            Assert.assertEquals("# caf\u00e9\r\n" + handlers + "\r\n", loaded.get("text"));
            String modified = ",\"modified\":" + loaded.get("modified") + "}";

            // Saved as it is, with the line feeds that a browser makes of the line ends: nothing is written and no
            // copy is kept.
            request(client, "POST", MANAGER2 + "/api/logs/config/file", token,
                    "{\"text\":\"# caf\\u00e9\\n" + handlers + "\\n\"" + modified, 200);
            Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"backup\":null"));
            Assert.assertArrayEquals(original, Files.readAllBytes(real.toPath()));
            Assert.assertEquals(0, conf.listFiles((dir, name) -> name.startsWith("logging.properties.")).length);

            // Changed: the letter stays one byte, a character that the encoding does not have is written as its
            // escape, the line ends stay, and so does the link.
            request(client, "POST", MANAGER2 + "/api/logs/config/file", token,
                    "{\"text\":\"# caf\\u00e9 for 5 \\u20ac\\n" + handlers + "\\n\"" + modified, 200);
            byte[] expected =
                    ("# caf\u00e9 for 5 \\u20AC\r\n" + handlers + "\r\n").getBytes(StandardCharsets.ISO_8859_1);
            Assert.assertArrayEquals(expected, Files.readAllBytes(real.toPath()));
            Assert.assertTrue(Files.isSymbolicLink(file.toPath()));
            File[] copies = conf.listFiles((dir, name) -> name.startsWith("logging.properties."));
            Assert.assertEquals(1, copies.length);
            Assert.assertArrayEquals(original, Files.readAllBytes(copies[0].toPath()));
            byte[] saved = Files.readAllBytes(real.toPath());

            // A save that still has the time of the file as it was first loaded: the file has changed since, and
            // nothing is written over it.
            request(client, "POST", MANAGER2 + "/api/logs/config/file", token,
                    "{\"text\":\"" + handlers + "\\n\"" + modified, 409);
            Assert.assertTrue(client.getResponseBody(),
                    client.getResponseBody().contains("\"error\":\"FILE_CHANGED\""));
            Assert.assertArrayEquals(saved, Files.readAllBytes(real.toPath()));

            client.disconnect();
        } finally {
            restoreLoggingFile(started);
        }
    }


    /*
     * The file that is edited is the one the log manager was started with. The scripts of Tomcat name it with a
     * system property, and it is conf/logging.properties unless another file was chosen (CATALINA_LOGGING_CONFIG).
     * With another file in use the editor showed and wrote conf/logging.properties all the same: a file that the
     * log manager had not read, and that "Apply" then made the configuration.
     */
    @Test
    public void testFileOfTheLogManagerIsTheOneThatIsEdited() throws Exception {
        setup(false);

        File directory = new File(getTemporaryDirectory(), "manager2-logconfig-elsewhere");
        deleteRecursive(directory);
        Assert.assertTrue(directory.mkdirs());
        addDeleteOnTearDown(directory);
        File elsewhere = new File(directory, "chosen-logging.properties");
        String handlers = "handlers = java.util.logging.ConsoleHandler\n";
        writeLogFile(elsewhere, "# chosen\n" + handlers);
        String before = System.getProperty("java.util.logging.config.file");
        System.setProperty("java.util.logging.config.file", elsewhere.getAbsolutePath());
        try {
            SimpleHttpClient client = new TestClient();
            client.setPort(getPort());
            client.connect();
            String token = loginAndGetToken(client, "manager1");

            request(client, "GET", MANAGER2 + "/api/logs/config", null, null, 200);
            Map<?,?> loaded = (Map<?,?>) new JSONParser(client.getResponseBody()).parseObject().get("file");
            Assert.assertEquals("# chosen\n" + handlers, loaded.get("text"));
            Assert.assertEquals(elsewhere.getAbsolutePath(), loaded.get("path"));

            request(client, "POST", MANAGER2 + "/api/logs/config/file", token,
                    "{\"text\":\"# chosen and edited\\n" + handlers.replace("\n", "\\n") + "\"}", 200);
            Assert.assertEquals("# chosen and edited\n" + handlers, readFile(elsewhere));

            // The usual file of the server, named with a detour as a start script may name it, is the usual file
            File conf = new File(System.getProperty("catalina.base"), "conf");
            File usual = new File(conf, "logging.properties");
            boolean made = !usual.exists();
            if (made) {
                Assert.assertTrue(conf.isDirectory() || conf.mkdirs());
                writeLogFile(usual, "# usual\n" + handlers);
            }
            try {
                System.setProperty("java.util.logging.config.file",
                        new File(conf, "../conf/logging.properties").getAbsolutePath());
                request(client, "GET", MANAGER2 + "/api/logs/config", null, null, 200);
                loaded = (Map<?,?>) new JSONParser(client.getResponseBody()).parseObject().get("file");
                Assert.assertEquals("conf/logging.properties", loaded.get("path"));
            } finally {
                if (made) {
                    Assert.assertTrue(usual.delete());
                }
            }

            client.disconnect();
        } finally {
            if (before == null) {
                System.clearProperty("java.util.logging.config.file");
            } else {
                System.setProperty("java.util.logging.config.file", before);
            }
        }
    }


    /*
     * The file was saved whatever was in it. A level that is none, as in "org.apache.catalina.level = DEBUG", is found
     * out at the worst moments: when the configuration is applied, after the handlers in use were closed, and at the
     * next start of Tomcat, which then does not start. A handler whose class has a typo is dropped without a word,
     * and with it the log file it wrote.
     */
    @Test
    public void testSaveRefusesWhatWouldBreakLogging() throws Exception {
        setup(false);

        File base = new File(getTemporaryDirectory(), "manager2-logconfig-checked");
        deleteRecursive(base);
        File conf = new File(base, "conf");
        Assert.assertTrue(conf.mkdirs());
        addDeleteOnTearDown(base);
        File file = new File(conf, "logging.properties");
        String original = "# original\nhandlers = java.util.logging.ConsoleHandler\n";
        writeLogFile(file, original);
        String started = useLoggingFile(file);
        try {
            SimpleHttpClient client = new TestClient();
            client.setPort(getPort());
            client.connect();
            String token = loginAndGetToken(client, "manager1");

            String console = "handlers = java.util.logging.ConsoleHandler\n";
            // The text, and what the answer has to name.
            String[][] refused = {
                    { console + "org.apache.catalina.level = DEBUG\n", "org.apache.catalina.level", "DEBUG" },
                    { console + ".level = verbose\n", ".level", "verbose" },
                    { "handlers = 1c.java.util.logging.ConsoleHandler\n" +
                            "1c.java.util.logging.ConsoleHandler.level = TRACE\n", "TRACE" },
                    { "handlers = java.util.logging.ConsolHandler\n", "java.util.logging.ConsolHandler" },
                    { "handlers = java.lang.String\n", "java.lang.String" },
                    { console + "org.apache.catalina.handlers = 2file.org.apache.juli.FileHandler\n",
                            "org.apache.catalina.handlers", "2file.org.apache.juli.FileHandler" },
                    { "", "handlers" }, { "# only a comment\n", "handlers" },
                    { "this is <not> a ::: properties === file\n", "handlers" } };
            for (String[] text : refused) {
                request(client, "POST", MANAGER2 + "/api/logs/config/file", token, "{\"text\":" + quoted(text[0]) + "}",
                        400);
                String body = client.getResponseBody();
                Assert.assertTrue(body, body.contains("\"error\":\"INVALID_PROPERTIES\""));
                for (int i = 1; i < text.length; i++) {
                    Assert.assertTrue(body, body.contains(text[i]));
                }
                Assert.assertEquals(original, readFile(file));
            }
            // Every problem of a file is named in one answer.
            request(client, "POST", MANAGER2 + "/api/logs/config/file", token,
                    "{\"text\":" + quoted("handlers = no.such.Handler\n.level = LOUD\n") + "}", 400);
            Assert.assertTrue(client.getResponseBody().contains("no.such.Handler"));
            Assert.assertTrue(client.getResponseBody().contains("LOUD"));
            Assert.assertEquals(1, conf.list().length);

            // What the log manager takes is saved: handlers with a prefix, levels by name and by number.
            String taken = "handlers = 1catalina.org.apache.juli.AsyncFileHandler, java.util.logging.ConsoleHandler\n" +
                    ".handlers = 1catalina.org.apache.juli.AsyncFileHandler\n" +
                    "1catalina.org.apache.juli.AsyncFileHandler.level = FINE\n" +
                    "org.apache.catalina.level = 800\norg.apache.coyote.level = OFF\n";
            request(client, "POST", MANAGER2 + "/api/logs/config/file", token, "{\"text\":" + quoted(taken) + "}",
                    200);
            Assert.assertEquals(taken, readFile(file));
            // And so is the file that Tomcat ships with, which is the one this JVM logs with.
            String shipped = readFile(new File(started));
            Assert.assertTrue(shipped.contains("AsyncFileHandler"));
            request(client, "POST", MANAGER2 + "/api/logs/config/file", token, "{\"text\":" + quoted(shipped) + "}",
                    200);

            client.disconnect();
        } finally {
            restoreLoggingFile(started);
        }
    }


    /*
     * Make a file the one that the log manager was started with, which is the file that the editor shows and writes.
     * The JVM of a test is started with the file of the Tomcat build, and that one is not to be written.
     */
    private static String useLoggingFile(File file) {
        String started = System.getProperty("java.util.logging.config.file");
        System.setProperty("java.util.logging.config.file", file.getAbsolutePath());
        return started;
    }


    private static void restoreLoggingFile(String started) {
        if (started == null) {
            System.clearProperty("java.util.logging.config.file");
        } else {
            System.setProperty("java.util.logging.config.file", started);
        }
    }


    /*
     * A text as a JSON string.
     */
    private static String quoted(String text) {
        return '"' + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r")
                .replace("\t", "\\t") + '"';
    }


    @Test
    public void testLogConfigLevelRoundTrip() throws Exception {
        setup(false);

        // A logger that certainly exists once the server has started.
        String name = "org.apache.catalina.core.StandardContext";
        Logger logger = Logger.getLogger(name);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        try {
            request(client, "POST", MANAGER2 + "/api/logs/config/level", token,
                    "{\"name\":\"" + name + "\",\"level\":\"FINE\"}", 200);
            String body = client.getResponseBody();
            Assert.assertTrue(body.contains("\"level\":\"FINE\""));
            Assert.assertEquals(Level.FINE, logger.getLevel());

            // INHERIT clears the level again.
            request(client, "POST", MANAGER2 + "/api/logs/config/level", token,
                    "{\"name\":\"" + name + "\",\"level\":\"INHERIT\"}", 200);
            Assert.assertNull(logger.getLevel());
        } finally {
            logger.setLevel(null);
        }

        client.disconnect();
    }


    /*
     * The log manager keeps the loggers of each class loader apart, and a level in the file counts for all of them. A
     * level that was set on the running server counted for the loggers of one class loader only: the one of an
     * application, which is what an administrator looks for, could not be set at all.
     */
    @Test
    public void testLevelCountsForTheWholeServerUntilItIsSavedOrUndone() throws Exception {
        File file = startWithOwnFile("manager2-loglevels", ".level = INFO\ncom.example.saved.level = WARNING\n");
        Context own = (Context) getTomcatInstance().getHost().findChild(MANAGER2);
        String original = readFile(file);
        String name = "com.example.shop.Orders";
        // A logger of a class of the web application, below the one whose level is set, and one that nobody has used
        Logger used = loggerOf(own, name);
        Assert.assertNotSame(used, Logger.getLogger(name));
        Assert.assertFalse(used.isLoggable(Level.FINE));

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        String level = MANAGER2 + "/api/logs/config/level";

        Assert.assertEquals("WARNING", logger(client, "com.example.saved").get("level"));
        Assert.assertEquals(Boolean.FALSE, logger(client, "com.example.saved").get("used"));
        Assert.assertEquals(Boolean.FALSE, logger(client, "com.example.saved").get("unsaved"));
        Assert.assertNull(logger(client, "com.example.shop").get("level"));
        Assert.assertEquals("INFO", logger(client, "com.example.shop").get("inherited"));

        request(client, "POST", level, token, "{\"name\":\"com.example.shop\",\"level\":\"FINE\"}", 200);
        Assert.assertTrue(used.isLoggable(Level.FINE));
        Assert.assertTrue(Logger.getLogger(name).isLoggable(Level.FINE));
        Assert.assertEquals("FINE", logger(client, "com.example.shop").get("level"));
        Assert.assertEquals(Boolean.TRUE, logger(client, "com.example.shop").get("unsaved"));
        Assert.assertEquals("FINE", logger(client, name).get("inherited"));
        // One that no class has asked for yet has the level when one does.
        request(client, "POST", level, token, "{\"name\":\"com.example.later\",\"level\":\"FINER\"}", 200);
        Assert.assertEquals(Level.FINER, loggerOf(own, "com.example.later").getLevel());
        // The root logger
        request(client, "POST", level, token, "{\"name\":\"\",\"level\":\"SEVERE\"}", 200);
        Assert.assertFalse(loggerOf(own, "org.example.Other").isLoggable(Level.WARNING));
        Assert.assertEquals(Boolean.TRUE, logger(client, "").get("unsaved"));
        Assert.assertEquals(original, readFile(file));

        // Undone: the server is told what the file says.
        request(client, "POST", MANAGER2 + "/api/logs/config/apply", token, "{}", 200);
        Assert.assertFalse(used.isLoggable(Level.FINE));
        Assert.assertNull(loggerOf(own, "com.example.later").getLevel());
        Assert.assertTrue(loggerOf(own, "org.example.Other").isLoggable(Level.INFO));
        Assert.assertEquals(Boolean.FALSE, logger(client, "").get("unsaved"));

        // Saved: the file has them, and an apply changes nothing any more.
        request(client, "POST", level, token, "{\"name\":\"com.example.shop\",\"level\":\"FINE\"}", 200);
        request(client, "POST", level, token, "{\"name\":\"com.example.saved\",\"level\":\"INFO\"}", 200);
        request(client, "POST", level, token, "{\"name\":\"\",\"level\":\"WARNING\"}", 200);
        request(client, "POST", MANAGER2 + "/api/logs/config/levels", token, "{}", 200);
        Assert.assertEquals(original.replace("\n.level = INFO", "\n.level = WARNING").replace("saved.level = WARNING",
                "saved.level = INFO") + "com.example.shop.level = FINE\n", readFile(file));
        Assert.assertEquals(Boolean.FALSE, logger(client, "com.example.shop").get("unsaved"));
        request(client, "POST", MANAGER2 + "/api/logs/config/apply", token, "{}", 200);
        Assert.assertTrue(used.isLoggable(Level.FINE));
        Assert.assertFalse(loggerOf(own, "org.example.Other").isLoggable(Level.INFO));

        // Taken away again, from the file as well
        request(client, "POST", level, token, "{\"name\":\"com.example.shop\",\"level\":\"INHERIT\"}", 200);
        Assert.assertEquals(Boolean.TRUE, logger(client, "com.example.shop").get("unsaved"));
        request(client, "POST", MANAGER2 + "/api/logs/config/levels", token, "{}", 200);
        Assert.assertFalse(readFile(file).contains("com.example.shop"));
        Assert.assertFalse(used.isLoggable(Level.FINE));

        client.disconnect();
    }


    /*
     * The settings of the log files. They are used at once, and the configuration is applied for that: a level that was
     * set on the running server a moment before, and not saved, must not be gone because of it.
     */
    @Test
    public void testSettingsOfTheLogFiles() throws Exception {
        File file = startWithOwnFile("manager2-logfiles", ".level = INFO\norg.apache.juli.FileHandler.maxDays = 7\n");
        Context own = (Context) getTomcatInstance().getHost().findChild(MANAGER2);
        Assert.assertTrue(loggerOf(own, "org.example.Other").isLoggable(Level.INFO));
        String original = readFile(file);
        String id = "1own.org.apache.juli.FileHandler";
        String logs = MANAGER2 + "/api/logs/config/logs";

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        Map<?,?> log = log(client, id);
        Assert.assertEquals("file", log.get("type"));
        Assert.assertEquals("own.", log.get("name"));
        Assert.assertEquals("ALL", log.get("level"));
        // The one for all handlers of the class, since this handler has none of its own
        Assert.assertEquals("7", String.valueOf(log.get("days")));
        Assert.assertEquals("org.apache.juli.OneLineFormatter", log.get("format"));
        Assert.assertEquals("console", log(client, "java.util.logging.ConsoleHandler").get("type"));

        // What is no level, no number of days, no format and no log file
        for (String wrong : new String[] { "\"level\":\"LOUD\"", "\"level\":null", "\"days\":0", "\"days\":-1",
                "\"days\":0.5", "\"days\":4294967297", "\"days\":\"x\"", "\"format\":\"java.lang.String\"",
                "\"format\":null" }) {
            request(client, "POST", logs, token, "{\"logs\":[{\"id\":\"" + id + "\"," + wrong + "}]}", 400);
            Assert.assertTrue(wrong, client.getResponseBody().contains("\"error\":\"INVALID_VALUE\""));
        }
        request(client, "POST", logs, token,
                "{\"logs\":[{\"id\":\"java.util.logging.ConsoleHandler\",\"days\":3}]}", 400);
        request(client, "POST", logs, token, "{\"logs\":[{\"id\":\"no.such.Handler\",\"days\":3}]}", 404);
        request(client, "POST", logs, token, "{}", 400);
        // A file that somebody has changed since the page has read it
        request(client, "POST", logs, token,
                "{\"modified\":1,\"logs\":[{\"id\":\"" + id + "\",\"level\":\"FINE\"}]}", 409);
        Assert.assertEquals(original, readFile(file));

        // What it is already is not written.
        request(client, "POST", logs, token, "{\"logs\":[{\"id\":\"" + id +
                "\",\"level\":\"ALL\",\"days\":7,\"format\":\"org.apache.juli.OneLineFormatter\"}]}", 200);
        Assert.assertEquals(original, readFile(file));

        // A level that is not saved, for a logger that has none in the file and for one that has
        for (String name : new String[] { "com.example.unsaved", "com.example.infile" }) {
            request(client, "POST", MANAGER2 + "/api/logs/config/level", token,
                    "{\"name\":\"" + name + "\",\"level\":\"FINE\"}", 200);
        }
        request(client, "POST", logs, token, "{\"logs\":[{\"id\":\"" + id +
                "\",\"level\":\"INFO\",\"days\":null,\"format\":\"org.apache.juli.JsonFormatter\"}]}", 200);
        Assert.assertEquals(
                original.replace(id + ".prefix = own.\n", id + ".prefix = own.\n" + id + ".level = INFO\n" + id +
                        ".formatter = org.apache.juli.JsonFormatter\n" + id + ".maxDays = -1\n"),
                readFile(file));
        log = log(client, id);
        Assert.assertEquals("INFO", log.get("level"));
        Assert.assertNull(log.get("days"));
        // In use at once
        Handler handler = Logger.getLogger("").getHandlers()[0];
        Assert.assertEquals(Level.INFO, handler.getLevel());
        Assert.assertEquals("org.apache.juli.JsonFormatter", handler.getFormatter().getClass().getName());
        // The levels are still what they were set to, and still not saved.
        for (String name : new String[] { "com.example.unsaved", "com.example.infile" }) {
            Assert.assertEquals(name, "FINE", logger(client, name).get("level"));
            Assert.assertEquals(name, Boolean.TRUE, logger(client, name).get("unsaved"));
        }

        // The text of the file, saved and used in one request: a level that it changes is the one that counts.
        request(client, "POST", MANAGER2 + "/api/logs/config/file", token, "{\"apply\":true,\"text\":" +
                quoted(original.replace("infile.level = SEVERE", "infile.level = WARNING")) + "}", 200);
        Assert.assertEquals("WARNING", logger(client, "com.example.infile").get("level"));
        Assert.assertEquals("FINE", logger(client, "com.example.unsaved").get("level"));
        Assert.assertEquals(Level.ALL, Logger.getLogger("").getHandlers()[0].getLevel());

        // The level of the root logger counts for a web application that has been logging for a while as well.
        request(client, "POST", MANAGER2 + "/api/logs/config/file", token,
                "{\"apply\":true,\"text\":" + quoted(original.replace("\n.level = INFO", "\n.level = WARNING")) + "}",
                200);
        Assert.assertFalse(loggerOf(own, "org.example.Other").isLoggable(Level.INFO));

        client.disconnect();
    }


    /*
     * A web application with a logging.properties of its own does not use the file of the server: neither a level that is
     * set for the server nor an apply changes the levels it has given its loggers.
     */
    @Test
    public void testWebApplicationWithItsOwnConfigurationKeepsItsLevels() throws Exception {
        startWithOwnFile("manager2-owncfg", ".level = INFO\n");
        File docBase = new File(getTemporaryDirectory(), "manager2-owncfg-app");
        deleteRecursive(docBase);
        File classes = new File(docBase, "WEB-INF/classes");
        Assert.assertTrue(classes.mkdirs());
        addDeleteOnTearDown(docBase);
        writeLogFile(new File(classes, "logging.properties"), ".level = SEVERE\ncom.example.app.level = FINER\n");
        Context app = getTomcatInstance().addContext("/own-logging", docBase.getAbsolutePath());
        Assert.assertEquals(Level.SEVERE, rootLoggerOf(app).getLevel());
        Assert.assertEquals(Level.FINER, loggerOf(app, "com.example.app").getLevel());

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        for (String name : new String[] { "", "com.example.app" }) {
            request(client, "POST", MANAGER2 + "/api/logs/config/level", token,
                    "{\"name\":\"" + name + "\",\"level\":\"WARNING\"}", 200);
        }
        Assert.assertEquals(Level.WARNING, Logger.getLogger("com.example.app").getLevel());
        Assert.assertEquals(Level.SEVERE, rootLoggerOf(app).getLevel());
        Assert.assertEquals(Level.FINER, loggerOf(app, "com.example.app").getLevel());

        request(client, "POST", MANAGER2 + "/api/logs/config/apply", token, "{}", 200);
        Assert.assertEquals(Level.SEVERE, rootLoggerOf(app).getLevel());
        Assert.assertEquals(Level.FINER, loggerOf(app, "com.example.app").getLevel());

        client.disconnect();
    }


    private String startedWith = null;


    /*
     * Start Tomcat with a logging configuration of the shape that a server has, in a file for this test: a log file
     * and the console, and one logger with a level. What the test does to the log manager is undone by tearDown().
     */
    private File startWithOwnFile(String directory, String more) throws Exception {
        File base = new File(getTemporaryDirectory(), directory);
        deleteRecursive(base);
        Assert.assertTrue(base.mkdirs());
        addDeleteOnTearDown(base);
        File file = new File(base, "logging.properties");
        String id = "1own.org.apache.juli.FileHandler";
        String handlers = id + ", java.util.logging.ConsoleHandler\n";
        writeLogFile(file, "# The log files\nhandlers = " + handlers + ".handlers = " + handlers + id +
                ".directory = " + base.getAbsolutePath().replace('\\', '/') + "\n" + id + ".prefix = own.\n\n# The levels\n" +
                "com.example.infile.level = SEVERE\n" + more);
        startedWith = useLoggingFile(file);
        reconfigure(file);
        setup(false);
        return file;
    }


    @Override
    public void tearDown() throws Exception {
        try {
            super.tearDown();
        } finally {
            if (startedWith != null) {
                restoreLoggingFile(startedWith);
                reconfigure(new File(startedWith));
                startedWith = null;
            }
        }
    }


    private static void reconfigure(File file) throws IOException {
        try (InputStream is = new FileInputStream(file)) {
            ((ClassLoaderLogManager) LogManager.getLogManager()).reconfigure(is, ClassLoader.getSystemClassLoader());
        }
    }


    private Map<?,?> logger(SimpleHttpClient client, String name) throws Exception {
        return entry(client, "loggers", "name", name);
    }


    private Map<?,?> log(SimpleHttpClient client, String id) throws Exception {
        return entry(client, "logs", "id", id);
    }


    private Map<?,?> entry(SimpleHttpClient client, String list, String key, String value) throws Exception {
        request(client, "GET", MANAGER2 + "/api/logs/config", null, null, 200);
        for (Object item : (List<?>) new JSONParser(client.getResponseBody()).parseObject().get(list)) {
            if (value.equals(((Map<?,?>) item).get(key))) {
                return (Map<?,?>) item;
            }
        }
        throw new AssertionError("No [" + value + "] in " + client.getResponseBody());
    }


    /*
     * A web application without a logging configuration of its own logs through the handlers of the server: its root
     * logger holds them, the very objects that the root logger of the server holds. Applying the configuration closes
     * these handlers and gives the server new ones. A logger that still holds the old ones writes nowhere from then
     * on, without an error: the applications, and with them the log of this web application, go silent until the
     * server is restarted.
     */
    @Test
    public void testApplyKeepsWebApplicationsLogging() throws Exception {
        // The configuration that a server starts with names the handlers of the root logger. Another test of this
        // class may have applied another one to this JVM, so it is put in place before the web application starts:
        // that is when the root logger of the web application is given its handlers.
        File stock = new File(System.getProperty("java.util.logging.config.file"));
        reconfigure(stock);
        setup(false);

        File base = new File(getTemporaryDirectory(), "manager2-logapply");
        deleteRecursive(base);
        File conf = new File(base, "conf");
        Assert.assertTrue(conf.mkdirs());
        File written = new File(base, "written");
        Assert.assertTrue(written.mkdirs());
        addDeleteOnTearDown(base);
        File file = new File(conf, "logging.properties");
        // Another configuration of the same shape.
        String handlers = "1applied.org.apache.juli.FileHandler, java.util.logging.ConsoleHandler";
        writeLogFile(file, "handlers = " + handlers + "\n" + ".handlers = " + handlers + "\n" +
                "1applied.org.apache.juli.FileHandler.level = FINE\n" + "1applied.org.apache.juli.FileHandler.directory = " +
                written.getAbsolutePath().replace('\\', '/') + "\n" + "1applied.org.apache.juli.FileHandler.prefix = applied.\n" +
                "java.util.logging.ConsoleHandler.level = FINE\n" +
                "java.util.logging.ConsoleHandler.formatter = org.apache.juli.OneLineFormatter\n");

        Context own = (Context) getTomcatInstance().getHost().findChild(MANAGER2);
        Logger serverRoot = Logger.getLogger("");
        Logger ownRoot = rootLoggerOf(own);
        Assert.assertNotSame(serverRoot, ownRoot);
        Assert.assertTrue(serverRoot.getHandlers().length > 0);
        Assert.assertArrayEquals("Expected this web application to log through the handlers of the server",
                serverRoot.getHandlers(), ownRoot.getHandlers());
        Handler[] before = serverRoot.getHandlers();

        String started = useLoggingFile(file);
        try {
            SimpleHttpClient client = new TestClient();
            client.setPort(getPort());
            client.connect();
            String token = loginAndGetToken(client, "manager1");

            request(client, "POST", MANAGER2 + "/api/logs/config/apply", token, "{}", 200);

            // The server has new handlers, and the web application logs through the same ones.
            Handler[] after = serverRoot.getHandlers();
            Assert.assertEquals(2, after.length);
            for (Handler handler : after) {
                Assert.assertFalse(List.of(before).contains(handler));
            }
            Assert.assertArrayEquals("The web application still logs through the handlers that were closed", after,
                    ownRoot.getHandlers());

            // What a servlet of the web application logs from here on is written where the configuration says.
            own.getLogger().info("written after the apply");
            File[] files = written.listFiles((dir, name) -> name.startsWith("applied."));
            Assert.assertNotNull(files);
            Assert.assertEquals(1, files.length);
            Assert.assertTrue(readFile(files[0]).contains("written after the apply"));

            client.disconnect();
        } finally {
            try {
                writeLogFile(file, readFile(stock));
                SimpleHttpClient client = new TestClient();
                client.setPort(getPort());
                client.connect();
                request(client, "POST", MANAGER2 + "/api/logs/config/apply", loginAndGetToken(client, "manager1"), "{}",
                        200);
                client.disconnect();
            } finally {
                restoreLoggingFile(started);
            }
        }
    }


    /*
     * The root logger of a web application. The log manager keeps the loggers of each class loader apart, so it is
     * asked as the web application would ask.
     */
    private static Logger rootLoggerOf(Context context) {
        return loggerOf(context, "");
    }


    private static Logger loggerOf(Context context, String name) {
        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        thread.setContextClassLoader(context.getLoader().getClassLoader());
        try {
            return Logger.getLogger(name);
        } finally {
            thread.setContextClassLoader(original);
        }
    }
}
