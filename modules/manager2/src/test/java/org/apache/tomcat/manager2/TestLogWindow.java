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
        return new LogsApiServlet.Lines(text.getBytes(StandardCharsets.UTF_8), from, 0);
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
        LogsApiServlet.Window window = new LogsApiServlet.Window(3, null, null,
                record -> "odd".equals(record.get("kind")));
        for (int i = 1; i <= 100000; i++) {
            Map<String, Object> record = new LinkedHashMap<>();
            record.put("number", Integer.valueOf(i));
            record.put("kind", i % 2 == 0 ? "even" : "odd");
            window.add(record);
            Assert.assertTrue(window.newestFirst().size() <= 3 || i % 10000 != 0);
        }
        Assert.assertEquals(100000, window.total());
        Assert.assertEquals(50000, window.matched());
        Assert.assertEquals(49997, window.older());
        List<Object> numbers = new ArrayList<>();
        for (Map<String, Object> record : window.newestFirst()) {
            numbers.add(record.get("number"));
        }
        Assert.assertEquals(List.of(Integer.valueOf(99999), Integer.valueOf(99997), Integer.valueOf(99995)), numbers);

        // Fewer than asked for are all there
        LogsApiServlet.Window few = new LogsApiServlet.Window(500, null, null, record -> true);
        few.add(Map.of("number", Integer.valueOf(1)));
        few.add(Map.of("number", Integer.valueOf(2)));
        Assert.assertEquals(2, few.newestFirst().size());
        Assert.assertEquals(Integer.valueOf(2), few.newestFirst().get(0).get("number"));
        Assert.assertEquals(0, few.older());
    }


    /*
     * Each line has its place in the file, whatever part of the file is read: that is how a record is found again
     * when the file has grown.
     */
    @Test
    public void testLinesHaveTheirPlaceInTheFile() {
        LogsApiServlet.Lines.Cursor cursor = lines("one\r\n\r\ntwo\n\nthree", 0).iterator();
        List<Long> places = new ArrayList<>();
        while (cursor.hasNext()) {
            cursor.next();
            places.add(Long.valueOf(cursor.position()));
        }
        Assert.assertEquals(List.of(Long.valueOf(0), Long.valueOf(7), Long.valueOf(12)), places);

        // The end of the same file, read from the middle of its first line
        cursor = new LogsApiServlet.Lines("e\r\n\r\ntwo\n\nthree".getBytes(StandardCharsets.UTF_8), 3, 2).iterator();
        Assert.assertEquals("two", cursor.next());
        Assert.assertEquals(7, cursor.position());
        Assert.assertEquals("three", cursor.next());
        Assert.assertEquals(12, cursor.position());
    }


    private static List<Object> window(int limit, Long before, Long around, boolean onlyTens) {
        LogsApiServlet.Window window = new LogsApiServlet.Window(limit, before, around,
                record -> !onlyTens || ((Long) record.get("position")).longValue() % 10 == 0);
        for (long place = 1; place <= 100; place++) {
            window.add(new LinkedHashMap<>(Map.of("position", Long.valueOf(place))));
        }
        Assert.assertEquals(100, window.total());
        Assert.assertEquals(onlyTens ? 10 : 100, window.matched());
        List<Object> result = new ArrayList<>();
        window.newestFirst().forEach(record -> result.add(record.get("position")));
        result.add("older: " + window.older());
        return result;
    }


    /*
     * The records before a place are the next ones for who has seen the most recent ones, and those around a place are
     * what happened before and after it. The counts are those of the whole file.
     */
    @Test
    public void testWindowInTheMiddleOfAFile() {
        Assert.assertEquals("[90, 80, 70, older: 6]", window(3, Long.valueOf(100), null, true).toString());
        Assert.assertEquals("[60, 50, 40, older: 3]", window(3, Long.valueOf(70), null, true).toString());
        Assert.assertEquals("[20, 10, older: 0]", window(3, Long.valueOf(30), null, true).toString());
        Assert.assertEquals("[older: 0]", window(3, Long.valueOf(10), null, true).toString());

        Assert.assertEquals("[52, 51, 50, 49, 48, older: 47]", window(5, null, Long.valueOf(50), false).toString());
        // At the ends there is less to see on one side
        Assert.assertEquals("[4, 3, 2, 1, older: 0]", window(5, null, Long.valueOf(2), false).toString());
        Assert.assertEquals("[100, 99, 98, 97, 96, older: 95]", window(5, null, Long.valueOf(99), false).toString());
        // A place that no record begins at: the most recent ones
        Assert.assertEquals("[100, 99, 98, older: 97]", window(3, null, Long.valueOf(1000), false).toString());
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
