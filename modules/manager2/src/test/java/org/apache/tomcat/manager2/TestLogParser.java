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
     * A JSON access log keeps the headers, the cookies and the attributes of a request in objects of their own. Left
     * as objects they were a cell of the table that said "[object Object]", they had no filter, and the search did
     * not look into them. They get the names that the same values have in a text log.
     */
    @Test
    public void testJsonLineHasTheFieldsOfATextLine() {
        Map<String, Object> record = LogParser.parseJsonAccessLine("{\"host\":\"127.0.0.1\",\"statusCode\":\"200\"," +
                "\"requestHeaders\":{\"User-Agent\":\"needle-agent\",\"Referer\":\"-\"}," +
                "\"cookies\":{\"theme\":\"dark\"},\"responseHeaders\":{\"Content-Type\":\"text/html\"}," +
                "\"sessionAttributes\":{\"cart\":\"3\"},\"requestAttributes\":{\"trace\":\"abc\"}}");
        Assert.assertNotNull(record);
        Assert.assertEquals("needle-agent", record.get("header-User-Agent"));
        Assert.assertTrue(record.containsKey("header-Referer"));
        Assert.assertNull(record.get("header-Referer"));
        Assert.assertEquals("dark", record.get("cookie-theme"));
        Assert.assertEquals("text/html", record.get("responseHeader-Content-Type"));
        Assert.assertEquals("3", record.get("sessionAttribute-cart"));
        Assert.assertEquals("abc", record.get("requestAttribute-trace"));
        Assert.assertEquals(Integer.valueOf(200), record.get("statusCode"));
        Assert.assertFalse(record.containsKey("requestHeaders"));
        // In the order of the line
        Assert.assertEquals("[host, statusCode, header-User-Agent, header-Referer, cookie-theme, " +
                "responseHeader-Content-Type, sessionAttribute-cart, requestAttribute-trace]", record.keySet().toString());
    }


    /*
     * A value of a JSON log is decoded once, by the reading of the JSON. It was decoded again, as if it came from a
     * text log: a header that had a backslash followed by "u00e9" in it was shown as an accented letter.
     */
    @Test
    public void testJsonValueIsDecodedOnce() {
        Map<String, Object> record =
                LogParser.parseJsonAccessLine("{\"requestHeaders\":{\"X-Path\":\"C:\\\\u00e9 \\\\\\\\ \\\"x\\\"\"}}");
        Assert.assertNotNull(record);
        Assert.assertEquals("C:\\u00e9 \\\\ \"x\"", record.get("header-X-Path"));
    }


    /*
     * The query is written with its question mark and right after the path ("%U%q"). The path took the query as
     * well, and where the query was found it kept its question mark, which the query of a request line does not
     * have.
     */
    @Test
    public void testPathAndQueryNextToEachOther() {
        Map<String, Object> record = LogParser.compile("%h %U%q %s").parse("127.0.0.1 /a/b?x=1&y=2 200");
        Assert.assertNotNull(record);
        Assert.assertEquals("/a/b", record.get("path"));
        Assert.assertEquals("x=1&y=2", record.get("query"));

        record = LogParser.compile("%h %U%q %s").parse("127.0.0.1 /a/b 200");
        Assert.assertNotNull(record);
        Assert.assertEquals("/a/b", record.get("path"));
        Assert.assertNull(record.get("query"));

        record = LogParser.compile("%h \"%r\" %s").parse("127.0.0.1 \"GET /a/b?x=1&y=2 HTTP/1.1\" 200");
        Assert.assertNotNull(record);
        Assert.assertEquals("/a/b", record.get("path"));
        Assert.assertEquals("x=1&y=2", record.get("query"));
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
