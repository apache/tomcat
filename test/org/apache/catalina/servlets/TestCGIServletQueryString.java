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
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.Wrapper;
import org.apache.catalina.ssi.SSIServlet;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.tomcat.util.buf.ByteChunk;
import org.apache.tomcat.util.compat.JrePlatform;

/*
 * RFC 3875, section 4.1.7: QUERY_STRING is the query component of the request for the script.
 */
public class TestCGIServletQueryString extends TomcatBaseTest {

    @Test
    public void testDirect() throws Exception {
        doTest("/cgi-bin/env.sh?a=b", "QUERY_STRING=[a=b]");
    }


    @Test
    public void testInclude() throws Exception {
        doTest("/include?outer=1", "QUERY_STRING=[inner=2]");
    }


    @Test
    public void testIncludeNoQueryString() throws Exception {
        doTest("/includeplain?outer=1", "QUERY_STRING=[outer=1]");
    }


    @Test
    public void testSsiExecCgi() throws Exception {
        doTest("/page.shtml?a=b", "QUERY_STRING=[a=b]", "<!--#exec cgi=\"/cgi-bin/env.sh\" -->");
    }


    @Test
    public void testSsiIncludeVirtualWithQueryString() throws Exception {
        doTest("/page.shtml?a=b", "QUERY_STRING=[inner=2]", "<!--#include virtual=\"/cgi-bin/env.sh?inner=2\" -->");
    }


    @Test
    public void testSsiIncludeVirtualNoQueryString() throws Exception {
        doTest("/page.shtml?a=b", "QUERY_STRING=[a=b]", "<!--#include virtual=\"/cgi-bin/env.sh\" -->");
    }


    private void doTest(String uri, String expected) throws Exception {
        doTest(uri, expected, null);
    }


    private void doTest(String uri, String expected, String ssi) throws Exception {
        Assume.assumeFalse("The test uses a shell script", JrePlatform.IS_WINDOWS);

        File docBase = new File(getTemporaryDirectory(), "cgi-query-string");
        addDeleteOnTearDown(docBase);
        File script = new File(docBase, "WEB-INF/cgi/env.sh");
        Assert.assertTrue(script.getParentFile().mkdirs());
        try (Writer writer = new OutputStreamWriter(new FileOutputStream(script), StandardCharsets.ISO_8859_1)) {
            writer.write("#!/bin/sh\nprintf 'Content-Type: text/plain\\r\\n\\r\\nQUERY_STRING=[%s]' \"$QUERY_STRING\"\n");
        }
        Assert.assertTrue(script.setExecutable(true));
        if (ssi != null) {
            try (Writer writer = new OutputStreamWriter(new FileOutputStream(new File(docBase, "page.shtml")),
                    StandardCharsets.ISO_8859_1)) {
                writer.write(ssi);
            }
        }

        Tomcat tomcat = getTomcatInstance();
        Context ctx = tomcat.addContext("/test", docBase.getAbsolutePath());
        ctx.setPrivileged(true);
        Wrapper w = Tomcat.addServlet(ctx, "cgi", new CGIServlet());
        // Run the script directly
        w.addInitParameter("executable", "");
        w.addInitParameter("cgiPathPrefix", "WEB-INF/cgi");
        ctx.addServletMapping("/cgi-bin/*", "cgi");
        Tomcat.addServlet(ctx, "include", new IncludeServlet("/cgi-bin/env.sh?inner=2"));
        ctx.addServletMapping("/include", "include");
        Tomcat.addServlet(ctx, "includeplain", new IncludeServlet("/cgi-bin/env.sh"));
        ctx.addServletMapping("/includeplain", "includeplain");

        Wrapper ssiWrapper = Tomcat.addServlet(ctx, "ssi", new SSIServlet());
        ssiWrapper.addInitParameter("isVirtualWebappRelative", "true");
        ssiWrapper.addInitParameter("allowExec", "true");
        ctx.addServletMapping("*.shtml", "ssi");

        tomcat.start();

        ByteChunk out = new ByteChunk();
        int rc = getUrl("http://localhost:" + getPort() + "/test" + uri, out, null);

        Assert.assertEquals(HttpServletResponse.SC_OK, rc);
        Assert.assertEquals(expected, out.toString());
    }


    private static class IncludeServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        private final String target;

        IncludeServlet(String target) {
            this.target = target;
        }

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            resp.setContentType("text/plain");
            req.getRequestDispatcher(target).include(req, resp);
        }
    }
}
