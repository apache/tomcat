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

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.Assert;
import org.junit.Test;

/**
 * How the log viewers go through the part of a file that they read: line by line, keeping the records that a request
 * shows and no others.
 */
public class TestLogWindow {

    private static LogsApiServlet.Lines lines(String text, int from) {
        return new LogsApiServlet.Lines(text.getBytes(StandardCharsets.UTF_8), from);
    }


    private static List<String> list(LogsApiServlet.Lines lines) {
        List<String> result = new ArrayList<>();
        for (String line : lines) {
            result.add(line);
        }
        return result;
    }


    /*
     * The lines are those that the text has when it is cut at its line ends, of either kind, without the empty
     * ones; the last line needs no line end.
     */
    @Test
    public void testLinesOfTheBytes() {
        Assert.assertEquals(List.of("one", "two", "three"), list(lines("one\r\n\r\ntwo\n\nthree", 0)));
        Assert.assertEquals("three", lines("one\r\n\r\ntwo\n\nthree", 0).last());
        Assert.assertEquals(List.of("one", "two"), list(lines("one\ntwo\r\n\r\n\n", 0)));
        Assert.assertEquals("two", lines("one\ntwo\r\n\r\n\n", 0).last());

        // Nothing, and nothing but line ends
        Assert.assertEquals(List.of(), list(lines("", 0)));
        Assert.assertNull(lines("", 0).last());
        Assert.assertEquals(List.of(), list(lines("\n\r\n\n", 0)));
        Assert.assertNull(lines("\n\r\n\n", 0).last());

        // A part that begins in the middle of a line begins after that line
        LogsApiServlet.Lines part = lines("the end of a line\nfirst\nlast\n", "the end of a line\n".length());
        Assert.assertEquals(List.of("first", "last"), list(part));
        Assert.assertEquals("last", part.last());
        Assert.assertEquals("first\nlast\n".length(), part.byteCount());
        Assert.assertEquals(List.of(), list(lines("no line end at all", "no line end at all".length())));

        // Characters of more than one byte are whole in their line
        String text = new String(new byte[] { 'a', (byte) 0xC3, (byte) 0x84, '\n', (byte) 0xE2, (byte) 0x82, (byte) 0xAC,
                'b' }, StandardCharsets.UTF_8);
        List<String> two = list(lines(text, 0));
        Assert.assertEquals(2, two.size());
        Assert.assertEquals(text, two.get(0) + "\n" + two.get(1));
        Assert.assertEquals(2, two.get(0).length());
        Assert.assertEquals(2, two.get(1).length());
    }


    /*
     * Of the records of a file, a request holds the most recent ones that it asked for and not one more, however
     * many the file has: they are all counted, and what is not shown is let go.
     */
    @Test
    public void testWindowKeepsWhatIsShown() {
        LogsApiServlet.Window window = new LogsApiServlet.Window(3, record -> "odd".equals(record.get("kind")));
        for (int i = 1; i <= 100000; i++) {
            Map<String, Object> record = new LinkedHashMap<>();
            record.put("number", Integer.valueOf(i));
            record.put("kind", i % 2 == 0 ? "even" : "odd");
            window.add(record);
            Assert.assertTrue(window.newestFirst().size() <= 3 || i % 10000 != 0);
        }
        Assert.assertEquals(100000, window.total());
        Assert.assertEquals(50000, window.matched());
        List<Object> numbers = new ArrayList<>();
        for (Map<String, Object> record : window.newestFirst()) {
            numbers.add(record.get("number"));
        }
        Assert.assertEquals(List.of(Integer.valueOf(99999), Integer.valueOf(99997), Integer.valueOf(99995)), numbers);

        // Fewer than asked for are all there
        LogsApiServlet.Window few = new LogsApiServlet.Window(500, record -> true);
        few.add(Map.of("number", Integer.valueOf(1)));
        few.add(Map.of("number", Integer.valueOf(2)));
        Assert.assertEquals(2, few.newestFirst().size());
        Assert.assertEquals(Integer.valueOf(2), few.newestFirst().get(0).get("number"));
    }


    /*
     * A download sends as many bytes as it has said it would, also of a file that has grown since: the log of
     * today is written to while it is downloaded.
     */
    @Test
    public void testDownloadSendsTheLengthItAnnounced() throws Exception {
        byte[] grown = new byte[20000];
        java.util.Arrays.fill(grown, (byte) 'x');
        java.io.ByteArrayOutputStream sent = new java.io.ByteArrayOutputStream();
        Assert.assertEquals(12345, LogsApiServlet.copy(new java.io.ByteArrayInputStream(grown), sent, 12345));
        Assert.assertEquals(12345, sent.size());

        // A file that has become shorter gives what it has
        sent.reset();
        Assert.assertEquals(20000, LogsApiServlet.copy(new java.io.ByteArrayInputStream(grown), sent, 30000));
        Assert.assertEquals(20000, sent.size());
        sent.reset();
        Assert.assertEquals(0, LogsApiServlet.copy(new java.io.ByteArrayInputStream(grown), sent, 0));
        Assert.assertEquals(0, sent.size());
    }
}
