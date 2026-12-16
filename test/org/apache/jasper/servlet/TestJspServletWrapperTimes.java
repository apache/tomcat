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
package org.apache.jasper.servlet;

import java.util.concurrent.TimeUnit;

import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletContext;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import org.apache.jasper.Options;
import org.easymock.EasyMock;

/*
 * The last modification test and last usage times are public. They have always been in milliseconds since the epoch so
 * callers, such as custom compilers, may use them with System.currentTimeMillis().
 */
public class TestJspServletWrapperTimes {

    // Allowance for the conversion between the two clocks and the time taken by the test
    private static final long MARGIN_MS = 1000;

    private JspServletWrapper jsw;


    @Before
    public void setUp() {
        Options options = EasyMock.createNiceMock(Options.class);
        ServletContext context = EasyMock.createNiceMock(ServletContext.class);
        ServletConfig config = EasyMock.createNiceMock(ServletConfig.class);
        EasyMock.expect(config.getServletContext()).andReturn(context).anyTimes();
        EasyMock.replay(options, context, config);

        jsw = new JspServletWrapper(config, options, "/test.jsp", null);
    }


    @Test
    public void testNoModificationTest() {
        Assert.assertEquals(0, jsw.getLastModificationTest());
        Assert.assertNull(jsw.getLastModificationTestNanos());
    }


    @Test
    public void testSetLastModificationTestWithWallClock() {
        long now = System.currentTimeMillis();
        jsw.setLastModificationTest(now);

        assertWithinMargin(now, jsw.getLastModificationTest());
        Long nanos = jsw.getLastModificationTestNanos();
        Assert.assertNotNull(nanos);
        assertWithinMargin(0, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - nanos.longValue()));
    }


    @Test
    public void testSetLastModificationTestInThePast() {
        long tenSecondsAgo = System.currentTimeMillis() - 10000;
        jsw.setLastModificationTest(tenSecondsAgo);

        assertWithinMargin(tenSecondsAgo, jsw.getLastModificationTest());
        Long nanos = jsw.getLastModificationTestNanos();
        Assert.assertNotNull(nanos);
        assertWithinMargin(10000, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - nanos.longValue()));
    }


    /*
     * A time of zero or less has always forced the next modification test.
     */
    @Test
    public void testSetLastModificationTestForcesTest() {
        for (long force : new long[] { 0, -1, Long.MIN_VALUE }) {
            jsw.setLastModificationTest(System.currentTimeMillis());
            Assert.assertNotNull(jsw.getLastModificationTestNanos());

            jsw.setLastModificationTest(force);
            Assert.assertNull(jsw.getLastModificationTestNanos());
            Assert.assertEquals(0, jsw.getLastModificationTest());
        }
    }


    @Test
    public void testSetLastModificationTestNanos() {
        long tenSecondsAgo = System.nanoTime() - TimeUnit.SECONDS.toNanos(10);
        jsw.setLastModificationTestNanos(Long.valueOf(tenSecondsAgo));

        Assert.assertEquals(Long.valueOf(tenSecondsAgo), jsw.getLastModificationTestNanos());
        assertWithinMargin(System.currentTimeMillis() - 10000, jsw.getLastModificationTest());

        jsw.setLastModificationTestNanos(null);
        Assert.assertNull(jsw.getLastModificationTestNanos());
        Assert.assertEquals(0, jsw.getLastModificationTest());
    }


    @Test
    public void testLastUsageTime() {
        assertWithinMargin(System.currentTimeMillis(), jsw.getLastUsageTime());
        assertWithinMargin(0, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - jsw.getLastUsageTimeNanos()));
    }


    private static void assertWithinMargin(long expected, long actual) {
        Assert.assertTrue("Expected [" + expected + "], actual [" + actual + "]",
                Math.abs(actual - expected) <= MARGIN_MS);
    }
}
