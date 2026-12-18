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
package org.apache.catalina.valves;

import java.io.CharArrayWriter;
import java.text.SimpleDateFormat;
import java.time.Instant;
import java.util.Date;
import java.util.Locale;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.AbstractAccessLogValve.DateAndTimeElement;

public class TestAbstractAccessLogValveDateAndTime {

    private static final int[] MILLIS_SAMPLES = { 0, 1, 7, 10, 45, 99, 100, 123, 999 };

    private static final class StubAccessLogValve extends AbstractAccessLogValve {

        StubAccessLogValve() {
            setLocale(Locale.US.toString());
        }

        @Override
        public void log(CharArrayWriter message) {
            // Not used
        }
    }

    @Test
    public void testMillisecondPatternLengths() {
        String[] patterns = {
            "ss.S",
            "ss.SS",
            "ss.SSS",
            "ss.SSSS",
            "ss.SSSSS",
            "ss.SSSSSS",
            "yyyy-MM-dd'T'HH:mm:ss.SS",
            "yyyy-MM-dd'T'HH:mm:ss.SSS",
            "yyyy-MM-dd'T'HH:mm:ss.SSSS",
            "yyyy-MM-dd'T'HH:mm:ss.SSSSSS"
        };

        for (String pattern : patterns) {
            assertMatchesSimpleDateFormat(pattern);
        }
    }

    @Test
    public void testMultipleMillisecondRunsInSinglePattern() {
        String[] patterns = {
            "SSS-SS-S",
            "S-SS-SSS-SSSS",
            "SSSSSS'_'SS'_'S",
            "SS'S'SSSS"
        };

        for (String pattern : patterns) {
            assertMatchesSimpleDateFormat(pattern);
        }
    }

    @Test
    public void testQuotedMillisecondLiteralsAndEscapedQuotes() {
        String[] patterns = {
            "ss.'SSSS'",
            "ss.''SSS",
            "ss.''SS",
            "ss.'a''b'SS",
            "ss.'a''b'SSSS"
        };

        for (String pattern : patterns) {
            assertMatchesSimpleDateFormat(pattern);
        }
    }

    @Test
    public void testBeginPrefixWithMillisecondPatterns() {
        StubAccessLogValve valve = new StubAccessLogValve();
        String[] patterns = { "ss.SS", "ss.SSSS", "yyyy-MM-dd'T'HH:mm:ss.SSSSSS" };

        org.apache.coyote.Request coyoteRequest = new org.apache.coyote.Request();
        coyoteRequest.markStartTime();
        Instant startInstant = coyoteRequest.getStartInstant();
        Request request = new Request(null, coyoteRequest);
        Response response = new Response(null);

        for (String pattern : patterns) {
            DateAndTimeElement element = valve.new DateAndTimeElement("begin:" + pattern);
            SimpleDateFormat sdf = new SimpleDateFormat(pattern, Locale.US);
            CharArrayWriter buf = new CharArrayWriter();
            element.addElement(buf, request, response, 500_000_000L);
            String expected = sdf.format(new Date(startInstant.toEpochMilli()));
            Assert.assertEquals("Pattern [" + pattern + "] with begin prefix", expected, buf.toString());
        }
    }

    private void assertMatchesSimpleDateFormat(String pattern) {
        StubAccessLogValve valve = new StubAccessLogValve();
        DateAndTimeElement element = valve.new DateAndTimeElement(pattern);
        SimpleDateFormat sdf = new SimpleDateFormat(pattern, Locale.US);

        org.apache.coyote.Request coyoteRequest = new org.apache.coyote.Request();
        coyoteRequest.markStartTime();
        Instant startInstant = coyoteRequest.getStartInstant();
        Request request = new Request(null, coyoteRequest);
        Response response = new Response(null);

        long baseSubSecNanos = startInstant.getNano();
        for (int targetMs : MILLIS_SAMPLES) {
            long targetNanos = targetMs * 1_000_000L;
            long elapsedNanos = targetNanos - baseSubSecNanos;
            if (elapsedNanos < 0) {
                elapsedNanos += 1_000_000_000L;
            }
            Instant expectedInstant = startInstant.plusNanos(elapsedNanos);
            Assert.assertEquals(targetMs, expectedInstant.toEpochMilli() % 1000);

            CharArrayWriter buf = new CharArrayWriter();
            element.addElement(buf, request, response, elapsedNanos);
            String expected = sdf.format(new Date(expectedInstant.toEpochMilli()));
            Assert.assertEquals("Pattern [" + pattern + "] at " + targetMs + "ms", expected, buf.toString());
        }
    }
}
