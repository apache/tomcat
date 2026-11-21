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

import java.util.Map;

import org.junit.Assert;
import org.junit.Test;

/**
 * The access log line parser: what it reads from a line, and how long it takes over a line that it cannot read.
 */
public class TestLogParser {

    private static final String START = "127.0.0.1 - alice [01/Jan/2026:10:00:00 +0000] \"GET /some/path?x=1 HTTP/1.1\" 200 512";

    // Three request headers at the end, without quotes around them.
    private static final String THREE_HEADERS =
            "%h %l %u %t \"%r\" %s %b %{X-Request-Id}i %{X-B3-TraceId}i %{X-B3-SpanId}i";

    // The path and the query string next to each other, and a quoted header.
    private static final String PATH_AND_QUERY = "%h %l %u %t \"%m %U%q %H\" %s %b \"%{User-Agent}i\"";


    @Test
    public void testOrdinaryLines() {
        Map<String, Object> record = LogParser.compile(THREE_HEADERS).parse(START + " abc-123 def-456 ghi-789");
        Assert.assertNotNull(record);
        Assert.assertEquals("127.0.0.1", record.get("host"));
        Assert.assertEquals("alice", record.get("user"));
        Assert.assertEquals("abc-123", record.get("header-X-Request-Id"));
        Assert.assertEquals("def-456", record.get("header-X-B3-TraceId"));
        Assert.assertEquals("ghi-789", record.get("header-X-B3-SpanId"));

        // A value with spaces in it, where the line can be read in more than one way: the first header takes them.
        record = LogParser.compile(THREE_HEADERS).parse(START + " " + "word ".repeat(400) + "end def-456 ghi-789");
        Assert.assertNotNull(record);
        Assert.assertEquals("def-456", record.get("header-X-B3-TraceId"));
        Assert.assertEquals("ghi-789", record.get("header-X-B3-SpanId"));

        record = LogParser.compile(PATH_AND_QUERY)
                .parse("127.0.0.1 - - [01/Jan/2026:10:00:00 +0000] \"GET /some/path?x=1 HTTP/1.1\" 200 512 \"agent\"");
        Assert.assertNotNull(record);
        Assert.assertEquals("GET", record.get("method"));
        Assert.assertEquals("agent", record.get("header-User-Agent"));

        // A line of another shape is not a record.
        Assert.assertNull(LogParser.compile(THREE_HEADERS).parse("something else"));
    }


    /*
     * The valve writes a quote in a value as a backslash and a quote, a backslash as two, and what is not a printable
     * ASCII character as a backslash, "u" and four hexadecimal digits. Read as "anything but a quote", a value with a
     * quote in it ended early and its line matched nothing: a request with a quote in its User-Agent was in no count
     * and behind no filter, whatever it had done. A user name with a space in it, and the dash that is written for
     * an answer that was never begun, had the same effect.
     */
    @Test
    public void testWhatTheValveEscapes() {
        LogParser.AccessParser combined =
                LogParser.compile("%h %l %u %t \"%r\" %s %b \"%{Referer}i\" \"%{User-Agent}i\"");
        String start = "203.0.113.9 - - [01/Jan/2026:10:00:00 +0000] \"POST /login HTTP/1.1\" 500 87 ";

        Map<String, Object> record = combined.parse(start + "\"-\" \"evil \\\"agent\\\"\"");
        Assert.assertNotNull(record);
        Assert.assertEquals(Integer.valueOf(500), record.get("statusCode"));
        Assert.assertEquals("POST", record.get("method"));
        Assert.assertEquals("evil \"agent\"", record.get("header-User-Agent"));
        Assert.assertNull(record.get("header-Referer"));

        // A backslash, a character that is not ASCII, and a backslash that starts no escape (a file written by a
        // server that does not escape).
        record = combined.parse(start + "\"C:\\\\dir\\\\page\" \"caf\\u00e9 \\x \\u12\"");
        Assert.assertNotNull(record);
        Assert.assertEquals("C:\\dir\\page", record.get("header-Referer"));
        Assert.assertEquals("caf\u00e9 \\x \\u12", record.get("header-User-Agent"));

        // A quote in the request line itself.
        record = combined.parse("203.0.113.9 - - [01/Jan/2026:10:00:00 +0000] \"GET /a?q=\\\"x\\\" HTTP/1.1\" 404 5 \"-\" \"-\"");
        Assert.assertNotNull(record);
        Assert.assertEquals("/a", record.get("path"));
        Assert.assertEquals("q=\"x\"", record.get("query"));

        // A user name with spaces, as the subject of a client certificate is.
        record = combined.parse("203.0.113.9 - CN=John Smith, OU=People [01/Jan/2026:10:00:00 +0000] " +
                "\"GET / HTTP/1.1\" 200 5 \"-\" \"agent\"");
        Assert.assertNotNull(record);
        Assert.assertEquals("CN=John Smith, OU=People", record.get("user"));
        Assert.assertEquals("203.0.113.9", record.get("host"));

        // The dash for the time of the first byte of an answer that was never begun.
        record = LogParser.compile("%h %l %u %t \"%r\" %s %b %D %F")
                .parse("203.0.113.9 - - [01/Jan/2026:10:00:00 +0000] \"-\" 400 - 12 -");
        Assert.assertNotNull(record);
        Assert.assertEquals(Integer.valueOf(400), record.get("statusCode"));
        Assert.assertNull(record.get("firstByteTime"));

        // A value with thousands of escaped characters is read, or given up, and does not end in an error.
        combined.parse(start + "\"-\" \"" + "\\\"".repeat(20000) + "\"");
    }


    /*
     * The pattern of the access log is turned into one regular expression. Where two values without quotes stand next
     * to each other, a line can be split between them in many ways, and for a line that does not match in the end the
     * matcher tries them all: ten seconds for one line of three kilobytes, more than a minute for seven. Every line
     * of the file is parsed each time the page asks, and a file can have lines that do not match: written with
     * another pattern, cut short, or by a server that does not escape a quote. The parser gives a line up in time
     * instead.
     */
    @Test
    public void testLineThatCanBeSplitInManyWaysIsGivenUpInTime() {
        LogParser.AccessParser threeHeaders = LogParser.compile(THREE_HEADERS);
        // Many short words in the first header, and a bare quote in the last one.
        assertGivenUp(threeHeaders, START + " " + "a ".repeat(1650) + "- b\"");
        assertGivenUp(threeHeaders, START + " " + "a ".repeat(3400) + "- b\"");

        LogParser.AccessParser pathAndQuery = LogParser.compile(PATH_AND_QUERY);
        // A long path, and a bare quote in the header.
        assertGivenUp(pathAndQuery, "127.0.0.1 - - [01/Jan/2026:10:00:00 +0000] \"GET /" + "p".repeat(7000) +
                " HTTP/1.1\" 200 512 \"age\"nt\"");

        // The parser reads the next line as before.
        Assert.assertNotNull(threeHeaders.parse(START + " abc-123 def-456 ghi-789"));
    }


    private static void assertGivenUp(LogParser.AccessParser parser, String line) {
        long start = System.nanoTime();
        Map<String, Object> record = parser.parse(line);
        long millis = (System.nanoTime() - start) / 1000000;
        Assert.assertNull(record);
        Assert.assertTrue("A line of " + line.length() + " characters took " + millis + " ms", millis < 1000);
    }
}
