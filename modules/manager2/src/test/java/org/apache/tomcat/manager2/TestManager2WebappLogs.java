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
import java.util.Locale;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.startup.SimpleHttpClient;
import org.apache.catalina.valves.AccessLogValve;

/**
 * The log browsing API of the manager2 webapp: the catalina/host logs and the access logs, with their parsing,
 * filtering and download endpoints.
 */
public class TestManager2WebappLogs extends Manager2WebappTestBase {

    @Test
    public void testLogFilesListAndSeverityFilter() throws Exception {
        setup(false);

        File logsDir = new File(getTemporaryDirectory(), "logs");
        Assert.assertTrue(logsDir.isDirectory() || logsDir.mkdirs());
        writeLogFile(new File(logsDir, "catalina.2026-01-01.log"),
                "01-Jan-2026 10:00:00.001 INFO [main] org.apache.test.A.start Server starting\n" +
                        "01-Jan-2026 10:00:01.002 WARNING [http] org.apache.test.B.warn Something fishy\n" +
                        "01-Jan-2026 10:00:02.003 SEVERE [http] org.apache.test.C.fail It broke\n" +
                        "\tat org.apache.test.C.fail(C.java:10)\n" +
                        "01-Jan-2026 10:00:03.004 INFO [main] org.apache.test.D.done Server done\n");
        writeLogFile(new File(logsDir, "localhost.2026-01-02.log"),
                "{\"time\": \"2026-01-02T10:00:00.001Z\", \"level\": \"INFO\", \"thread\": \"main\"," +
                        " \"class\": \"org.apache.test.A\", \"method\": \"start\", \"message\": \"boot\"}\n" +
                        "{\"time\": \"2026-01-02T10:00:01.002Z\", \"level\": \"SEVERE\", \"thread\": \"http\"," +
                        " \"class\": \"org.apache.test.C\", \"method\": \"fail\", \"message\": \"boom\"," +
                        " \"throwable\": [\"java.lang.IllegalStateException: boom\"," +
                        " \" at org.apache.test.C.fail(C.java:10)\"]}\n");

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");

        // The list contains both files with their detected formats and not
        // the access log files.
        request(client, "GET", MANAGER2 + "/api/logs", null, null, 200);
        String list = client.getResponseBody();
        Assert.assertTrue(list.contains("\"name\":\"catalina.2026-01-01.log\""));
        Assert.assertTrue(list.contains("\"name\":\"localhost.2026-01-02.log\""));
        Assert.assertFalse(list.contains("access_log"));

        // The plain text log: all four records, the level counts and the
        // stack trace attached to the SEVERE record.
        request(client, "GET", MANAGER2 + "/api/logs/file?name=catalina.2026-01-01.log", null, null, 200);
        String body = client.getResponseBody();
        Assert.assertTrue(body.contains("\"format\":\"text\""));
        Assert.assertTrue(body.contains("\"total\":4"));
        Assert.assertTrue(body, body.contains("\"levels\":[" +
                "{\"name\":\"SEVERE\",\"count\":1,\"value\":1000,\"atLeast\":1}," +
                "{\"name\":\"WARNING\",\"count\":1,\"value\":900,\"atLeast\":2}," +
                "{\"name\":\"INFO\",\"count\":2,\"value\":800,\"atLeast\":4}]"));
        Assert.assertTrue(body.contains("at org.apache.test.C.fail"));
        // The records are ordered from most recent to least recent.
        Assert.assertTrue(body.indexOf("Server done") < body.indexOf("Server starting"));

        // The severity filter keeps only the SEVERE record.
        request(client, "GET", MANAGER2 + "/api/logs/file?name=catalina.2026-01-01.log&level=SEVERE", null, null, 200);
        body = client.getResponseBody();
        Assert.assertTrue(body.contains("\"matched\":1"));
        Assert.assertTrue(body.contains("It broke"));
        Assert.assertFalse(body.contains("Server done"));

        // A level stands for the more severe ones as well.
        request(client, "GET", MANAGER2 + "/api/logs/file?name=catalina.2026-01-01.log&level=warning", null, null, 200);
        body = client.getResponseBody();
        Assert.assertTrue(body, body.contains("\"matched\":2"));
        Assert.assertTrue(body, body.contains("Something fishy") && body.contains("It broke"));

        // The JSON log is parsed as well and can be filtered by level.
        request(client, "GET", MANAGER2 + "/api/logs/file?name=localhost.2026-01-02.log&level=SEVERE", null, null, 200);
        body = client.getResponseBody();
        Assert.assertTrue(body.contains("\"format\":\"json\""));
        Assert.assertTrue(body.contains("\"matched\":1"));
        Assert.assertTrue(body.contains("boom"));

        // A free text search works across the fields.
        request(client, "GET", MANAGER2 + "/api/logs/file?name=catalina.2026-01-01.log&search=fishy", null, null, 200);
        body = client.getResponseBody();
        Assert.assertTrue(body.contains("\"matched\":1"));
        Assert.assertTrue(body.contains("Something fishy"));

        // Invalid file names are rejected.
        request(client, "GET", MANAGER2 + "/api/logs/file?name=..%2Fweb.xml", null, null, 400);

        // The full raw file can be downloaded, unfiltered and without a line
        // limit.
        request(client, "GET", MANAGER2 + "/api/logs/download?name=catalina.2026-01-01.log", null, null, 200);
        body = client.getResponseBody();
        Assert.assertTrue(body.contains("Server starting"));
        Assert.assertTrue(body.contains("Server done"));
        // Invalid file names are rejected for downloads as well.
        request(client, "GET", MANAGER2 + "/api/logs/download?name=..%2Fweb.xml", null, null, 400);

        client.disconnect();
    }


    /*
     * A line that is not read as a record is joined to the record before it. Records that were not read: one of a
     * thread with brackets in its name (the thread of the connection pool that reports abandoned connections is
     * one), one with a level whose name is two words (the names are in the language of the JVM), and every record
     * after the formatter was changed to JSON. They vanished from the table, from the counts and from the filter
     * by level: a SEVERE record of such a thread ended up in the stack trace of the INFO record before it.
     */
    @Test
    public void testRecordsThatWereTakenForContinuationLines() throws Exception {
        setup(false);

        File logsDir = new File(getTemporaryDirectory(), "logs");
        Assert.assertTrue(logsDir.isDirectory() || logsDir.mkdirs());
        writeLogFile(new File(logsDir, "catalina.2026-01-09.log"),
                "09-Jan-2026 10:00:00.000 INFO [main] org.apache.test.A.start Server starting\n" +
                        "09-Jan-2026 10:00:01.001 SEVERE [Tomcat JDBC Pool Cleaner[1:2]] org.apache.test.B.run " +
                        "Connection abandoned [by] someone\n" + "\tat org.apache.test.B.run(B.java:10)\n" +
                        "09-Jan-2026 10:00:02.002 AM FEINSTEN [main] org.apache.test.C.trace a detail\n" +
                        "{\"time\": \"2026-01-09T10:00:03.003Z\", \"level\": \"WARNING\", \"thread\": \"main\"," +
                        " \"class\": \"org.apache.test.D\", \"method\": \"warn\", \"message\": \"json from here\"}\n" +
                        "{\"an\": \"object\", \"that\": \"an application printed\"}\n" +
                        "09-Jan-2026 10:00:04.004 begins like a record and is none\n");

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");

        String file = MANAGER2 + "/api/logs/file?name=catalina.2026-01-09.log";
        request(client, "GET", file, null, null, 200);
        String body = client.getResponseBody();
        Assert.assertTrue(body, body.contains("\"total\":5"));
        Assert.assertTrue(body, body.contains("\"name\":\"INFO\",\"count\":1") &&
                body.contains("\"name\":\"SEVERE\",\"count\":1") &&
                body.contains("\"name\":\"WARNING\",\"count\":1") &&
                body.contains("\"name\":\"AM FEINSTEN\",\"count\":1"));
        Assert.assertTrue(body, body.contains("\"thread\":\"Tomcat JDBC Pool Cleaner[1:2]\""));
        Assert.assertTrue(body, body.contains("\"message\":\"Connection abandoned [by] someone\""));
        Assert.assertTrue(body, body.contains(
                "\"raw\":\"09-Jan-2026 10:00:04.004 begins like a record and is none\",\"position\":514}"));
        // What an application printed is no record: it stays with the record before it.
        Assert.assertTrue(body, body.contains("an application printed"));

        request(client, "GET", file + "&level=SEVERE", null, null, 200);
        body = client.getResponseBody();
        Assert.assertTrue(body, body.contains("\"matched\":1"));
        Assert.assertTrue(body, body.contains("at org.apache.test.B.run"));
        Assert.assertFalse(body, body.contains("Server starting"));
        request(client, "GET", file + "&level=WARNING", null, null, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"matched\":2"));
        Assert.assertTrue(client.getResponseBody().contains("json from here"));

        client.disconnect();
    }


    /*
     * The formatters write the names of the levels in the language of the JVM. A level that java.util.logging does not
     * know (of another logging library that writes in the same format) is found by its name only: nobody can tell what
     * is more severe.
     */
    @Test
    public void testLevelsInAnotherLanguageAndUnknownOnes() throws Exception {
        Locale before = Locale.getDefault();
        Locale.setDefault(Locale.GERMAN);
        try {
            setup(false);
            String warning = Level.WARNING.getLocalizedName().toUpperCase(Locale.ROOT);
            Assert.assertNotEquals("WARNING", warning);
            File logsDir = new File(getTemporaryDirectory(), "logs");
            Assert.assertTrue(logsDir.isDirectory() || logsDir.mkdirs());
            writeLogFile(new File(logsDir, "catalina.2026-01-20.log"),
                    "20-Jan-2026 10:00:00.001 TRACE [main] org.apache.test.A.a one\n" +
                            "20-Jan-2026 10:00:01.001 INFO [main] org.apache.test.A.a two\n" +
                            "20-Jan-2026 10:00:02.001 SEVERE [main] org.apache.test.A.a three\n" +
                            "20-Jan-2026 10:00:03.001 " + warning + " [main] org.apache.test.A.a four\n");

            SimpleHttpClient client = new TestClient();
            client.setPort(getPort());
            client.connect();
            login(client, "manager1");
            String file = MANAGER2 + "/api/logs/file?name=catalina.2026-01-20.log";
            request(client, "GET", file, null, null, 200);
            String body = client.getResponseBody();
            Assert.assertTrue(body, body.contains("\"levels\":[" +
                    "{\"name\":\"SEVERE\",\"count\":1,\"value\":1000,\"atLeast\":1}," +
                    "{\"name\":\"" + warning + "\",\"count\":1,\"value\":900,\"atLeast\":2}," +
                    "{\"name\":\"INFO\",\"count\":1,\"value\":800,\"atLeast\":3}," +
                    "{\"name\":\"TRACE\",\"count\":1}]"));
            request(client, "GET", file + "&level=TRACE", null, null, 200);
            Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"matched\":1"));
            request(client, "GET", file + "&level=WARNING", null, null, 200);
            Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"matched\":2"));

            client.disconnect();
        } finally {
            Locale.setDefault(before);
        }
    }


    /*
     * Older records are asked for by the place of the last one that is shown, and what happened around a record by its
     * own place. Both stay right when the log has grown in the meantime.
     */
    @Test
    public void testOlderRecordsAndTheOnesAround() throws Exception {
        setup(false);
        File logsDir = new File(getTemporaryDirectory(), "logs");
        Assert.assertTrue(logsDir.isDirectory() || logsDir.mkdirs());
        File log = new File(logsDir, "catalina.2026-01-21.log");
        StringBuilder text = new StringBuilder();
        for (int i = 100; i < 200; i++) {
            text.append("21-Jan-2026 10:00:00.").append(i).append(i % 10 == 0 ? " SEVERE" : " INFO")
                    .append(" [main] org.apache.test.A.a message ").append(i).append('\n');
            if (i == 150) {
                text.append("java.lang.IllegalStateException: of 150\n\tat org.apache.test.A.a(A.java:1)\n");
            }
        }
        writeLogFile(log, text.toString());

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");
        String file = MANAGER2 + "/api/logs/file?name=catalina.2026-01-21.log";

        request(client, "GET", file + "&level=SEVERE&lines=5", null, null, 200);
        String body = client.getResponseBody();
        Assert.assertEquals("190 180 170 160 150", messages(body));
        Assert.assertTrue(body, body.contains("\"older\":5"));
        String last = value(body.substring(body.indexOf("message 150")), "position");

        text.append("21-Jan-2026 10:00:01.000 SEVERE [main] org.apache.test.A.a message 200\n");
        writeLogFile(log, text.toString());
        request(client, "GET", file + "&level=SEVERE&lines=3&before=" + last, null, null, 200);
        body = client.getResponseBody();
        Assert.assertEquals("140 130 120", messages(body));
        Assert.assertTrue(body, body.contains("\"older\":2"));
        Assert.assertTrue(body, body.contains("\"matched\":11"));

        request(client, "GET", file + "&lines=5&around=" + last, null, null, 200);
        body = client.getResponseBody();
        Assert.assertEquals("152 151 150 149 148", messages(body));
        Assert.assertTrue(body, body.contains("of 150"));

        // The place of a record is nothing that is in the log
        request(client, "GET", file + "&search=" + last, null, null, 200);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"matched\":0"));

        client.disconnect();
    }


    private static String messages(String body) {
        return Pattern.compile("\"message\":\"message (\\d+)\"").matcher(body).results().map(m -> m.group(1))
                .collect(Collectors.joining(" "));
    }


    private static String value(String body, String name) {
        Matcher matcher = Pattern.compile("\"" + name + "\":(\\d+)").matcher(body);
        Assert.assertTrue(body, matcher.find());
        return matcher.group(1);
    }


    /*
     * What went wrong, without having to know that there are two hundreds for it, and without the requests of the pages
     * of this web application, which ask the server every few seconds.
     */
    @Test
    public void testAccessLogErrorsAndOwnRequests() throws Exception {
        setup(false);
        File logsDir = new File(getTemporaryDirectory(), "logs");
        Assert.assertTrue(logsDir.isDirectory() || logsDir.mkdirs());
        String start = "127.0.0.1 - - [01/Jan/2026:10:00:00 +0000] ";
        writeLogFile(new File(logsDir, "localhost_access_log.2026-01-22.txt"),
                start + "\"GET /ok HTTP/1.1\" 200 1\n" + start + "\"GET /missing HTTP/1.1\" 404 2\n" +
                        start + "\"GET /broken HTTP/1.1\" 500 3\n" + start + "\"GET /manager2 HTTP/1.1\" 302 -\n" +
                        start + "\"GET /manager2/api/status/history?since=1 HTTP/1.1\" 200 4\n" +
                        start + "\"GET /manager2/nothing HTTP/1.1\" 404 5\n" +
                        start + "\"GET /manager25 HTTP/1.1\" 200 6\n" + "no request at all\n");

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");
        String file = MANAGER2 + "/api/access-log/file?name=localhost_access_log.2026-01-22.txt";

        request(client, "GET", file + "&status=errors", null, null, 200);
        String body = client.getResponseBody();
        Assert.assertTrue(body, body.contains("\"matched\":3"));
        Assert.assertTrue(body, body.contains("/missing") && body.contains("/broken") &&
                body.contains("/manager2/nothing"));
        Assert.assertTrue(body, body.contains("\"total\":8"));
        Assert.assertTrue(body, body.contains("\"own\":3"));

        // Left out everywhere, also in the counts
        request(client, "GET", file + "&own=false", null, null, 200);
        body = client.getResponseBody();
        Assert.assertTrue(body, body.contains("\"total\":5") && body.contains("\"matched\":5"));
        Assert.assertTrue(body, body.contains("\"own\":3"));
        Assert.assertTrue(body, body.contains("\"2xx\":2,\"3xx\":0,\"4xx\":1,\"5xx\":1"));
        Assert.assertTrue(body, body.contains("/manager25") && body.contains("no request at all"));
        Assert.assertFalse(body, body.contains("/manager2\"") || body.contains("/manager2/"));
        request(client, "GET", file + "&own=false&status=errors", null, null, 200);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"matched\":2"));

        // A file in which nothing can be read says so. One in which only the requests that are left out can be read
        // is not such a file.
        writeLogFile(new File(logsDir, "localhost_access_log.2026-01-23.txt"),
                start + "\"GET /manager2/api/info HTTP/1.1\" 200 4\n" + "no request at all\n");
        writeLogFile(new File(logsDir, "localhost_access_log.2026-01-24.txt"), "no request at all\n");
        file = MANAGER2 + "/api/access-log/file?name=localhost_access_log.2026-01-2";
        request(client, "GET", file + "3.txt&own=false", null, null, 200);
        body = client.getResponseBody();
        Assert.assertTrue(body, body.contains("\"total\":1") && body.contains("\"unparsed\":1"));
        Assert.assertTrue(body, body.contains("\"patternProblem\":null"));
        request(client, "GET", file + "4.txt", null, null, 200);
        body = client.getResponseBody();
        Assert.assertTrue(body, body.contains("in a format that is known for access logs"));

        client.disconnect();
    }


    /*
     * A line that is no log record belongs to the record before it: the lines of a stack trace, and whatever an
     * application prints to the console. There can be a great many of them in a row, and a client that is not signed
     * in can have them written (a login name with line breaks in it is logged as it is). Joining them to the record
     * one by one copies everything that was joined before: the time grows with the square of their number, to minutes
     * for a few megabytes, on a thread that cannot be stopped.
     */
    @Test
    public void testLongRunOfLinesThatAreNoRecords() throws Exception {
        setup(false);

        File logsDir = new File(getTemporaryDirectory(), "logs");
        Assert.assertTrue(logsDir.isDirectory() || logsDir.mkdirs());
        int count = 80000;
        StringBuilder content = new StringBuilder(9 * 1024 * 1024);
        content.append("01-Jan-2026 10:00:00.001 INFO [main] org.apache.test.A.start Server starting\n");
        content.append("01-Jan-2026 10:00:01.002 SEVERE [http] org.apache.test.C.fail It broke\n");
        for (int i = 0; i < count; i++) {
            content.append("console output, line ").append(i).append(' ').append("x".repeat(70)).append('\n');
        }
        content.append("01-Jan-2026 10:00:02.003 INFO [main] org.apache.test.D.done Server done\n");
        writeLogFile(new File(logsDir, "catalina.2026-01-03.log"), content.toString());
        // A record with a short stack trace, which is kept as it is.
        writeLogFile(new File(logsDir, "catalina.2026-01-04.log"),
                "01-Jan-2026 10:00:02.003 SEVERE [http] org.apache.test.C.fail It broke\n" + "\tat one\n" + "\tat two\n" +
                        "\tat three\n" + "01-Jan-2026 10:00:03.004 INFO [main] org.apache.test.D.done Server done\n");

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");

        long start = System.nanoTime();
        request(client, "GET", MANAGER2 + "/api/logs/file?name=catalina.2026-01-03.log", null, null, 200);
        long millis = (System.nanoTime() - start) / 1000000;
        String body = client.getResponseBody();
        Assert.assertTrue("Reading " + count + " lines that are no records took " + millis + " ms", millis < 10000);

        // The three records are there. The lines are with the record they follow: its beginning and its end, and
        // between them the number of the lines that are left out.
        Assert.assertTrue(body.contains("\"total\":3"));
        Assert.assertTrue(body.contains("console output, line 0 "));
        Assert.assertTrue(body.contains("console output, line " + (count - 1) + " "));
        Assert.assertFalse(body.contains("console output, line " + (count / 2) + " "));
        Assert.assertTrue(body.contains(" lines of this record are not shown"));
        Assert.assertTrue("The answer has " + body.length() + " characters", body.length() < 200000);

        request(client, "GET", MANAGER2 + "/api/logs/file?name=catalina.2026-01-04.log", null, null, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"throwable\":\"\\tat one\\n\\tat two\\n\\tat three\""));

        client.disconnect();
    }


    @Test
    public void testAccessLogTextPatternAndFilters() throws Exception {
        setup(false);

        File logsDir = new File(getTemporaryDirectory(), "logs");
        Assert.assertTrue(logsDir.isDirectory() || logsDir.mkdirs());
        writeLogFile(new File(logsDir, "localhost_access_log.2026-01-01.txt"),
                "127.0.0.1 - - [01/Jan/2026:10:00:00 +0000] \"GET /ok HTTP/1.1\" 200 100 ABCDEF\n" +
                        "127.0.0.1 - - [01/Jan/2026:10:00:01 +0000] \"GET /missing HTTP/1.1\" 404 55 -\n" +
                        "127.0.0.1 - manager1 [01/Jan/2026:10:00:02 +0000] \"POST /submit HTTP/1.1\" 500 10 GHIJKL\n");

        // Configure an access log valve with a pattern that also logs the
        // session ID: the available fields (and filters) must follow the
        // configured pattern.
        AccessLogValve valve = new AccessLogValve();
        valve.setDirectory(new File(getTemporaryDirectory(), "valve-logs").getAbsolutePath());
        valve.setPrefix("valve");
        valve.setPattern("%h %l %u %t \"%r\" %s %b %S");
        getTomcatInstance().getHost().getPipeline().addValve(valve);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");

        // The list reports the file, the pattern and the derived fields.
        request(client, "GET", MANAGER2 + "/api/access-log", null, null, 200);
        String list = client.getResponseBody();
        Assert.assertTrue(list.contains("\"name\":\"localhost_access_log.2026-01-01.txt\""));
        Assert.assertTrue(list.contains("%S"));
        Assert.assertTrue(list.contains("sessionId"));

        // All three records are parsed; the method, path and protocol are
        // derived from the request line and the status is a number.
        request(client, "GET", MANAGER2 + "/api/access-log/file?name=localhost_access_log.2026-01-01.txt", null, null,
                200);
        String body = client.getResponseBody();
        Assert.assertTrue(body.contains("\"format\":\"text\""));
        Assert.assertTrue(body.contains("\"total\":3"));
        Assert.assertTrue(body.contains("\"2xx\":1"));
        Assert.assertTrue(body.contains("\"4xx\":1"));
        Assert.assertTrue(body.contains("\"5xx\":1"));
        Assert.assertTrue(body.contains("\"method\":\"GET\""));
        Assert.assertTrue(body.contains("\"path\":\"/missing\""));
        Assert.assertTrue(body.contains("\"protocol\":\"HTTP/1.1\""));
        Assert.assertTrue(body.contains("\"statusCode\":404"));
        Assert.assertTrue(body.contains("\"sessionId\":\"ABCDEF\""));
        Assert.assertTrue(body.contains("\"user\":\"manager1\""));
        // The records are ordered from most recent to least recent.
        Assert.assertTrue(body.indexOf("/submit") < body.indexOf("/ok"));

        // Filter by status class.
        request(client, "GET", MANAGER2 + "/api/access-log/file?name=localhost_access_log.2026-01-01.txt&status=4xx",
                null, null, 200);
        body = client.getResponseBody();
        Assert.assertTrue(body.contains("\"matched\":1"));
        Assert.assertTrue(body.contains("/missing"));
        // In capitals it is the same filter, and what is no status is said to be none: it used to match nothing,
        // which looked like a log without such requests.
        request(client, "GET", MANAGER2 + "/api/access-log/file?name=localhost_access_log.2026-01-01.txt&status=4XX",
                null, null, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"matched\":1"));
        for (String status : new String[] { "40", "4ax", "banana", "6xx", "099", "4040" }) {
            request(client, "GET",
                    MANAGER2 + "/api/access-log/file?name=localhost_access_log.2026-01-01.txt&status=" + status, null,
                    null, 400);
            Assert.assertTrue(status + ": " + client.getResponseBody(),
                    client.getResponseBody().contains("\"error\":\"INVALID_FILTER\""));
        }

        // Filter by method.
        request(client, "GET", MANAGER2 + "/api/access-log/file?name=localhost_access_log.2026-01-01.txt&method=POST",
                null, null, 200);
        body = client.getResponseBody();
        Assert.assertTrue(body.contains("\"matched\":1"));
        Assert.assertTrue(body.contains("manager1"));

        // Filter by user.
        request(client, "GET", MANAGER2 + "/api/access-log/file?name=localhost_access_log.2026-01-01.txt&user=manager1",
                null, null, 200);
        body = client.getResponseBody();
        Assert.assertTrue(body.contains("\"matched\":1"));

        // Filter by session ID.
        request(client, "GET",
                MANAGER2 + "/api/access-log/file?name=localhost_access_log.2026-01-01.txt&session=GHIJKL", null, null,
                200);
        body = client.getResponseBody();
        Assert.assertTrue(body.contains("\"matched\":1"));
        Assert.assertTrue(body.contains("/submit"));

        // The full raw file can be downloaded.
        request(client, "GET", MANAGER2 + "/api/access-log/download?name=localhost_access_log.2026-01-01.txt",
                null, null, 200);
        body = client.getResponseBody();
        Assert.assertTrue(body.contains("GET /ok HTTP/1.1"));
        Assert.assertTrue(body.contains("POST /submit HTTP/1.1"));

        // A name that leads out of the directory of the logs is refused, for reading and for the download.
        request(client, "GET", MANAGER2 + "/api/access-log/file?name=..%2Fweb.xml", null, null, 400);
        Assert.assertFalse(client.getResponseBody(), client.getResponseBody().contains("\"lines\""));
        request(client, "GET", MANAGER2 + "/api/access-log/download?name=..%2F..%2Fconf%2Flogging.properties", null,
                null, 400);
        Assert.assertFalse(client.getResponseBody(), client.getResponseBody().contains("handlers"));

        client.disconnect();
    }


    /*
     * A request with a quote in its User-Agent is written with the quote escaped. Its line was not read, so the
     * request was in no count and behind no filter: a failed request of such a client could not be found by its
     * status. A line that really is of another shape is kept with its text, and the answer says how many there are.
     */
    @Test
    public void testAccessLogLineWithAQuoteIsCounted() throws Exception {
        setup(false);

        File logsDir = new File(getTemporaryDirectory(), "logs");
        Assert.assertTrue(logsDir.isDirectory() || logsDir.mkdirs());
        writeLogFile(new File(logsDir, "localhost_access_log.2026-01-05.txt"),
                "127.0.0.1 - - [05/Jan/2026:10:00:00 +0000] \"GET /ok HTTP/1.1\" 200 100 \"-\" \"agent\"\n" +
                        "203.0.113.9 - - [05/Jan/2026:10:00:01 +0000] \"POST /login HTTP/1.1\" 500 87 \"-\" " +
                        "\"evil \\\"agent\\\"\"\n" +
                        "203.0.113.9 - - [05/Jan/2026:10:00:02 +0000] \"DELETE /admin HTTP/1.1\" 403 12 \"-\" " +
                        "\"evil \\\"agent\\\"\"\n" + "a line of another shape\n");
        AccessLogValve valve = new AccessLogValve();
        valve.setDirectory(new File(getTemporaryDirectory(), "valve-logs").getAbsolutePath());
        valve.setPrefix("valve");
        valve.setPattern("combined");
        getTomcatInstance().getHost().getPipeline().addValve(valve);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");

        String file = MANAGER2 + "/api/access-log/file?name=localhost_access_log.2026-01-05.txt";
        request(client, "GET", file, null, null, 200);
        String body = client.getResponseBody();
        Assert.assertTrue(body, body.contains("\"total\":4"));
        Assert.assertTrue(body, body.contains("\"unparsed\":1"));
        Assert.assertTrue(body, body.contains("\"2xx\":1") && body.contains("\"4xx\":1") && body.contains("\"5xx\":1"));
        Assert.assertTrue(body, body.contains("\"name\":\"DELETE\""));
        Assert.assertTrue(body, body.contains("\"header-User-Agent\":\"evil \\\"agent\\\"\""));
        Assert.assertTrue(body, body.contains("\"raw\":\"a line of another shape\""));

        request(client, "GET", file + "&status=5xx", null, null, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"matched\":1"));
        Assert.assertTrue(client.getResponseBody().contains("/login"));
        request(client, "GET", file + "&method=DELETE", null, null, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"matched\":1"));

        client.disconnect();
    }


    /*
     * The page reads a file with the pattern of the access log valve of its host. A pattern with a time in a unit
     * (%{ms}T) could not be used at all, and a file that was written with another pattern (by another valve, or
     * before the pattern was changed) was not read: in both cases the answer had no fields and no counts, and
     * nothing said why.
     */
    @Test
    public void testAccessLogPatternThatDoesNotFit() throws Exception {
        setup(false);

        File logsDir = new File(getTemporaryDirectory(), "logs");
        Assert.assertTrue(logsDir.isDirectory() || logsDir.mkdirs());
        String start = "127.0.0.1 - - [06/Jan/2026:10:00:00 +0000] \"GET /ok HTTP/1.1\" 200 100";
        writeLogFile(new File(logsDir, "localhost_access_log.2026-01-06.txt"), start + " 12\n" + start + " 3400\n");
        writeLogFile(new File(logsDir, "localhost_access_log.2026-01-07.txt"), start + "\n" + start + "\n");
        writeLogFile(new File(logsDir, "localhost_access_log.2026-01-08.txt"), "date time cs-method\nsome line\n");
        // A file that was begun with one pattern and goes on with another: the pattern was changed on the way.
        writeLogFile(new File(logsDir, "localhost_access_log.2026-01-09.txt"),
                start + "\n" + start + "\n" + start + " 12\n" + start + " 3400\n");
        AccessLogValve valve = new AccessLogValve();
        valve.setDirectory(new File(getTemporaryDirectory(), "valve-logs").getAbsolutePath());
        valve.setPrefix("valve");
        valve.setPattern("%h %l %u %t \"%r\" %s %b %{ms}T");
        getTomcatInstance().getHost().getPipeline().addValve(valve);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");
        String file = MANAGER2 + "/api/access-log/file?name=localhost_access_log.2026-01-0";

        // The pattern of the valve, with the time in milliseconds.
        request(client, "GET", file + "6.txt", null, null, 200);
        String body = client.getResponseBody();
        Assert.assertTrue(body, body.contains("\"unparsed\":0"));
        Assert.assertTrue(body, body.contains("\"patternProblem\":null"));
        Assert.assertTrue(body, body.contains("\"elapsedTime-ms\":\"3400\""));
        Assert.assertTrue(body, body.contains("\"2xx\":2"));

        // A file that was written with one of the standard patterns is read with that one.
        request(client, "GET", file + "7.txt", null, null, 200);
        body = client.getResponseBody();
        Assert.assertTrue(body, body.contains("\"unparsed\":0"));
        Assert.assertTrue(body, body.contains("\"patternProblem\":null"));
        Assert.assertTrue(body, body.contains("\"2xx\":2"));
        Assert.assertFalse(body, body.contains("%{ms}T"));

        // In a file that changes its pattern on the way every line is read, each with the pattern that fits it,
        // and the columns are those of the newest lines.
        request(client, "GET", file + "9.txt", null, null, 200);
        body = client.getResponseBody();
        Assert.assertTrue(body, body.contains("\"unparsed\":0"));
        Assert.assertTrue(body, body.contains("\"2xx\":4"));
        Assert.assertTrue(body, body.contains("%{ms}T"));
        Assert.assertTrue(body, body.contains("\"elapsedTime-ms\":\"3400\""));
        Assert.assertTrue(body, body.contains("\"patternProblem\":null"));

        // A file that no pattern reads: the answer says so, and names the pattern that was tried.
        request(client, "GET", file + "8.txt", null, null, 200);
        body = client.getResponseBody();
        Assert.assertTrue(body, body.contains("\"unparsed\":2"));
        Assert.assertTrue(body, body.contains("\"patternProblem\":\"None of the lines"));
        Assert.assertTrue(body, body.contains("\"raw\":\"some line\""));

        client.disconnect();
    }


    @Test
    public void testAccessLogJsonAndSessionFilter() throws Exception {
        setup(false);

        File logsDir = new File(getTemporaryDirectory(), "logs");
        Assert.assertTrue(logsDir.isDirectory() || logsDir.mkdirs());
        writeLogFile(new File(logsDir, "localhost_access_log.2026-01-02.txt"),
                "{\"host\": \"127.0.0.1\", \"user\": \"manager1\"," +
                        " \"time\": \"[02/Jan/2026:10:00:00 +0000]\", \"method\": \"GET\"," +
                        " \"path\": \"/\", \"protocol\": \"HTTP/1.1\"," +
                        " \"statusCode\": \"200\", \"size\": \"10\", \"sessionId\": \"AAAA-1111\"}\n" +
                        "{\"host\": \"127.0.0.1\", \"user\": \"-\"," +
                        " \"time\": \"[02/Jan/2026:10:00:01 +0000]\", \"method\": \"GET\"," +
                        " \"path\": \"/forbidden\", \"protocol\": \"HTTP/1.1\"," +
                        " \"statusCode\": \"403\", \"size\": \"5\", \"sessionId\": \"CCCC-2222\"}\n");

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");

        // The JSON access log is detected and parsed; the status is
        // converted to a number and the "-" marker to null.
        request(client, "GET", MANAGER2 + "/api/access-log/file?name=localhost_access_log.2026-01-02.txt", null, null,
                200);
        String body = client.getResponseBody();
        Assert.assertTrue(body.contains("\"format\":\"json\""));
        Assert.assertTrue(body.contains("\"total\":2"));
        Assert.assertTrue(body.contains("\"sessionId\""));
        Assert.assertTrue(body.contains("\"statusCode\":403"));
        Assert.assertTrue(body.contains("\"user\":null"));

        // Filter by session ID.
        request(client, "GET", MANAGER2 + "/api/access-log/file?name=localhost_access_log.2026-01-02.txt&session=AAAA",
                null, null, 200);
        body = client.getResponseBody();
        Assert.assertTrue(body.contains("\"matched\":1"));
        Assert.assertTrue(body.contains("\"user\":\"manager1\""));

        // Filter by status class.
        request(client, "GET", MANAGER2 + "/api/access-log/file?name=localhost_access_log.2026-01-02.txt&status=4xx",
                null, null, 200);
        body = client.getResponseBody();
        Assert.assertTrue(body.contains("\"matched\":1"));
        Assert.assertTrue(body.contains("/forbidden"));

        // The full raw file can be downloaded.
        request(client, "GET", MANAGER2 + "/api/access-log/download?name=localhost_access_log.2026-01-02.txt",
                null, null, 200);
        body = client.getResponseBody();
        Assert.assertTrue(body.contains("AAAA-1111"));
        Assert.assertTrue(body.contains("/forbidden"));

        client.disconnect();
    }


    /*
     * The list of the log files is sorted by time, the most recent first, and by name where the time is the same.
     * Two files of the same time were each put before the other: their order was by chance, and with many such files
     * (a rotation or a restore gives all files of a directory the same time) the sorting can fail altogether, which
     * was a server error in the place of the list.
     */
    @Test
    public void testLogFilesOfTheSameTimeAreListedByName() throws Exception {
        setup(false);

        File logsDir = new File(getTemporaryDirectory(), "logs");
        Assert.assertTrue(logsDir.isDirectory() || logsDir.mkdirs());
        java.util.List<String> names = new java.util.ArrayList<>();
        for (int i = 0; i < 64; i++) {
            // Written in an order that is neither the one of the names nor its reverse
            names.add(String.format("catalina.2026-02-%02d.log", Integer.valueOf((i * 37) % 64 + 1)));
        }
        for (String name : names) {
            File file = new File(logsDir, name);
            writeLogFile(file, "01-Feb-2026 10:00:00.001 INFO [main] org.apache.test.A.start Server starting\n");
            Assert.assertTrue(file.setLastModified(1770000000000L));
        }
        File newest = new File(logsDir, "catalina.2026-03-01.log");
        writeLogFile(newest, "01-Mar-2026 10:00:00.001 INFO [main] org.apache.test.A.start Server starting\n");
        Assert.assertTrue(newest.setLastModified(1780000000000L));

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");

        request(client, "GET", MANAGER2 + "/api/logs", null, null, 200);
        java.util.List<String> listed = new java.util.ArrayList<>();
        java.util.regex.Matcher matcher =
                java.util.regex.Pattern.compile("\"name\":\"(catalina\\.2026-0[23]-\\d\\d\\.log)\"").matcher(client.getResponseBody());
        while (matcher.find()) {
            listed.add(matcher.group(1));
        }
        java.util.List<String> expected = new java.util.ArrayList<>(names);
        java.util.Collections.sort(expected);
        expected.add(0, "catalina.2026-03-01.log");
        Assert.assertEquals(expected, listed);

        client.disconnect();
    }

    /*
     * A log file can be read and downloaded when the list of its kind shows it. The directory of the logs has other
     * files too: a heap dump that the JVM wrote there, the logs of applications, archives. The requests for a file
     * took the name of any of them, and read a log of the server as an access log. The other way round, a log that
     * is a link to a file outside the directory was listed, and then "not found".
     */
    @Test
    public void testOnlyListedLogFilesAreRead() throws Exception {
        setup(false);

        File logsDir = new File(getTemporaryDirectory(), "logs");
        Assert.assertTrue(logsDir.isDirectory() || logsDir.mkdirs());
        String line = "01-Jan-2026 10:00:00.001 INFO [main] org.apache.test.A.start Server starting\n";
        writeLogFile(new File(logsDir, "catalina.2026-01-01.log"), line);
        writeLogFile(new File(logsDir, "localhost_access_log.2026-01-01.txt"),
                "127.0.0.1 - - [01/Jan/2026:10:00:00 +0000] \"GET /ok HTTP/1.1\" 200 12\n");
        for (String other : new String[] { "java_pid4242.hprof", "myapp.log", "catalina.out.1.gz" }) {
            writeLogFile(new File(logsDir, other), "what is in " + other + "\n");
        }
        File outside = new File(getTemporaryDirectory(), "outside-the-logs.txt");
        writeLogFile(outside, "a file that is somewhere else\n");
        addDeleteOnTearDown(outside);
        boolean linked;
        try {
            java.nio.file.Files.createSymbolicLink(new File(logsDir, "catalina.out").toPath(), outside.toPath());
            linked = true;
        } catch (UnsupportedOperationException | java.io.IOException e) {
            linked = false;
        }

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");

        for (String other : new String[] { "java_pid4242.hprof", "myapp.log", "catalina.out.1.gz" }) {
            for (String address : new String[] { "/api/logs/file", "/api/logs/download", "/api/access-log/file",
                    "/api/access-log/download" }) {
                request(client, "GET", MANAGER2 + address + "?name=" + other, null, null, 404);
                Assert.assertFalse(other, client.getResponseBody().contains("what is in"));
            }
        }
        // A log of one kind is not read as a log of the other kind
        request(client, "GET", MANAGER2 + "/api/access-log/file?name=catalina.2026-01-01.log", null, null, 404);
        request(client, "GET", MANAGER2 + "/api/access-log/download?name=catalina.2026-01-01.log", null, null, 404);
        request(client, "GET", MANAGER2 + "/api/logs/file?name=localhost_access_log.2026-01-01.txt", null, null, 404);
        // As what they are, they are read
        request(client, "GET", MANAGER2 + "/api/logs/download?name=catalina.2026-01-01.log", null, null, 200);
        Assert.assertTrue(client.getResponseBody().contains("Server starting"));
        request(client, "GET", MANAGER2 + "/api/access-log/file?name=localhost_access_log.2026-01-01.txt", null, null,
                200);

        // What is listed can be read: a link that leads out of the directory is neither
        request(client, "GET", MANAGER2 + "/api/logs", null, null, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"name\":\"catalina.2026-01-01.log\""));
        if (linked) {
            Assert.assertFalse(client.getResponseBody(), client.getResponseBody().contains("\"name\":\"catalina.out\""));
            request(client, "GET", MANAGER2 + "/api/logs/download?name=catalina.out", null, null, 404);
        }

        client.disconnect();
    }

    /*
     * Whether a file is read as JSON was decided by its first character. An access log pattern can begin with
     * something that the client sends (a forwarded address, as it is usual behind a proxy), and one request with
     * a brace there, the first of the day, made the whole file of that day unreadable: taken for JSON, no line of
     * it was read. A line is JSON when it can be read as JSON; any other line is read with the pattern.
     */
    @Test
    public void testOneLineDoesNotDecideHowAFileIsRead() throws Exception {
        setup(false);

        File logsDir = new File(getTemporaryDirectory(), "logs");
        Assert.assertTrue(logsDir.isDirectory() || logsDir.mkdirs());
        writeLogFile(new File(logsDir, "localhost_access_log.2026-01-03.txt"),
                "{x - - [03/Jan/2026:00:00:01 +0000] \"GET /first HTTP/1.1\" 200 1\n" +
                        "127.0.0.1 - - [03/Jan/2026:10:00:00 +0000] \"GET /ok HTTP/1.1\" 200 12\n" +
                        "127.0.0.1 - - [03/Jan/2026:10:00:01 +0000] \"POST /submit HTTP/1.1\" 404 0\n");
        // A file of JSON lines with a line in it that is not JSON
        writeLogFile(new File(logsDir, "localhost_access_log.2026-01-04.txt"),
                "{\"host\":\"127.0.0.1\",\"method\":\"GET\",\"path\":\"/json\",\"statusCode\":\"200\"}\n" +
                        "127.0.0.1 - - [04/Jan/2026:10:00:00 +0000] \"GET /text HTTP/1.1\" 500 12\n");
        // A log of the server with a line that begins like JSON and is none, which is what an application prints
        writeLogFile(new File(logsDir, "catalina.2026-01-05.log"),
                "05-Jan-2026 10:00:00.001 INFO [main] org.apache.test.A.start Server starting\n" +
                        "{this is - not JSON at all\n" +
                        "05-Jan-2026 10:00:01.001 INFO [main] org.apache.test.A.done Server done\n");

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");

        request(client, "GET", MANAGER2 + "/api/access-log/file?name=localhost_access_log.2026-01-03.txt", null, null,
                200);
        String body = client.getResponseBody();
        Assert.assertTrue(body, body.contains("\"format\":\"text\""));
        Assert.assertTrue(body, body.contains("\"total\":3"));
        Assert.assertTrue(body, body.contains("\"unparsed\":0"));
        Assert.assertTrue(body, body.contains("\"path\":\"/submit\""));
        Assert.assertTrue(body, body.contains("\"host\":\"{x\""));
        request(client, "GET", MANAGER2 + "/api/access-log", null, null, 200);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains(
                "\"name\":\"localhost_access_log.2026-01-03.txt\""));

        request(client, "GET", MANAGER2 + "/api/access-log/file?name=localhost_access_log.2026-01-04.txt", null, null,
                200);
        body = client.getResponseBody();
        Assert.assertTrue(body, body.contains("\"format\":\"json\""));
        Assert.assertTrue(body, body.contains("\"total\":2"));
        Assert.assertTrue(body, body.contains("\"unparsed\":0"));
        Assert.assertTrue(body, body.contains("\"path\":\"/text\""));
        Assert.assertTrue(body, body.contains("\"path\":\"/json\""));

        request(client, "GET", MANAGER2 + "/api/logs/file?name=catalina.2026-01-05.log", null, null, 200);
        body = client.getResponseBody();
        Assert.assertTrue(body, body.contains("Server done"));
        Assert.assertTrue(body, body.contains("{this is - not JSON at all"));

        client.disconnect();
    }
}
