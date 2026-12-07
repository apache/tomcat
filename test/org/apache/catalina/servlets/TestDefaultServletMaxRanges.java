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
package org.apache.catalina.servlets;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.Wrapper;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.tomcat.util.buf.ByteChunk;

/*
 * Tests the limit on the number of ranges that will be processed for a single request.
 */
public class TestDefaultServletMaxRanges extends TomcatBaseTest {

    @Test
    public void testDefaultLimitAllowsLimit() throws Exception {
        doTest(null, 32, 206);
    }


    @Test
    public void testDefaultLimitRejectsOverLimit() throws Exception {
        doTest(null, 33, 416);
    }


    @Test
    public void testConfiguredLimitAllowsLimit() throws Exception {
        doTest("2", 2, 206);
    }


    @Test
    public void testConfiguredLimitRejectsOverLimit() throws Exception {
        doTest("2", 3, 416);
    }


    @Test
    public void testSingleRangeAllowedWithLimitOfOne() throws Exception {
        doTest("1", 1, 206);
    }


    @Test
    public void testNegativeLimitIsUnlimited() throws Exception {
        doTest("-1", 400, 206);
    }


    /*
     * The Range header of the request that triggered an include applies to the including resource. It must not cause the
     * included content to be omitted.
     */
    @Test
    public void testIncludeIgnoresRangeHeader() throws Exception {
        Tomcat tomcat = getTomcatInstance();

        File appDir = new File("test/webapp");
        Context ctxt = tomcat.addContext("", appDir.getAbsolutePath());

        Tomcat.addServlet(ctxt, "include", new IncludingServlet());
        ctxt.addServletMapping("/include", "include");
        Tomcat.addServlet(ctxt, "default", DefaultServlet.class.getName());
        ctxt.addServletMapping("/", "default");

        tomcat.start();

        Map<String,List<String>> requestHeaders = new HashMap<>();
        List<String> values = new ArrayList<>();
        values.add(buildRange(40));
        requestHeaders.put("Range", values);

        ByteChunk responseBody = new ByteChunk();
        int rc = getUrl("http://localhost:" + getPort() + "/include", responseBody, requestHeaders, null);

        Assert.assertEquals(200, rc);
        String body = responseBody.toString();
        Assert.assertTrue(body.startsWith("BEFORE"));
        Assert.assertTrue(body.endsWith("AFTER"));
        // Must contain the complete included file
        Assert.assertEquals(new File(appDir, "index.html").length() + "BEFORE".length() + "AFTER".length(),
                responseBody.getLength());
    }


    /*
     * A precompressed resource sets Content-Encoding. That must not be present on the (uncompressed) error response.
     */
    @Test
    public void testPrecompressedErrorResponseHasNoContentEncoding() throws Exception {
        Tomcat tomcat = getTomcatInstance();

        File appDir = new File("test/webapp");
        Context ctxt = tomcat.addContext("", appDir.getAbsolutePath());

        Wrapper w = Tomcat.addServlet(ctxt, "default", DefaultServlet.class.getName());
        w.addInitParameter("precompressed", "gzip=.gz");
        ctxt.addServletMapping("/", "default");
        ctxt.addMimeMapping("html", "text/html");

        tomcat.start();

        Map<String,List<String>> requestHeaders = new HashMap<>();
        List<String> values = new ArrayList<>();
        values.add(buildRange(40));
        requestHeaders.put("Range", values);
        values = new ArrayList<>();
        values.add("gzip");
        requestHeaders.put("Accept-Encoding", values);

        ByteChunk responseBody = new ByteChunk();
        Map<String,List<String>> responseHeaders = new HashMap<>();
        int rc = getUrl("http://localhost:" + getPort() + "/index.html", responseBody, requestHeaders,
                responseHeaders);

        Assert.assertEquals(416, rc);
        Assert.assertNull(responseHeaders.get("Content-Encoding"));
    }


    private static String buildRange(int rangeCount) {
        // Distinct, ascending, non-overlapping single byte ranges (test target is a little over 900 bytes long)
        StringBuilder range = new StringBuilder("bytes=");
        for (int i = 0; i < rangeCount; i++) {
            if (i > 0) {
                range.append(',');
            }
            range.append(i * 2).append('-').append(i * 2);
        }
        return range.toString();
    }


    private static class IncludingServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            resp.setContentType("text/plain");
            resp.getWriter().print("BEFORE");
            resp.getWriter().flush();
            req.getRequestDispatcher("/index.html").include(req, resp);
            resp.getWriter().print("AFTER");
        }
    }


    private void doTest(String maxRanges, int rangeCount, int expectedStatus) throws Exception {
        Tomcat tomcat = getTomcatInstance();

        File appDir = new File("test/webapp");
        Context ctxt = tomcat.addContext("", appDir.getAbsolutePath());

        Wrapper w = Tomcat.addServlet(ctxt, "default", DefaultServlet.class.getName());
        if (maxRanges != null) {
            w.addInitParameter("maxRanges", maxRanges);
        }
        ctxt.addServletMapping("/", "default");

        tomcat.start();

        String range = buildRange(rangeCount);
        Map<String,List<String>> requestHeaders = new HashMap<>();
        List<String> values = new ArrayList<>();
        values.add(range);
        requestHeaders.put("Range", values);

        ByteChunk responseBody = new ByteChunk();
        Map<String,List<String>> responseHeaders = new HashMap<>();
        int rc = getUrl("http://localhost:" + getPort() + "/index.html", responseBody, requestHeaders,
                responseHeaders);

        Assert.assertEquals(expectedStatus, rc);
        if (expectedStatus == 416) {
            Assert.assertNotNull(responseHeaders.get("Content-Range"));
        }
    }
}
