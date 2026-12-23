/*
 *  Licensed to the Apache Software Foundation (ASF) under one or more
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
package org.apache.catalina.servlets;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.Wrapper;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.tomcat.util.buf.ByteChunk;
import org.apache.tomcat.util.compat.JrePlatform;
import org.apache.tomcat.util.http.Method;

/*
 * RFC 3875, section 6.2.3: a client redirect response without a Status header field is sent as 302 Found.
 */
public class TestCGIServletLocation extends TomcatBaseTest {

    private static final String TARGET = "http://localhost/target";


    @Test
    public void testLocationWithoutStatus() throws Exception {
        doTest("Location: " + TARGET, HttpServletResponse.SC_FOUND);
    }


    @Test
    public void testLocationWithStatus() throws Exception {
        doTest("Status: 301 Moved Permanently\\r\\nLocation: " + TARGET, HttpServletResponse.SC_MOVED_PERMANENTLY);
    }


    @Test
    public void testLocationBeforeStatus() throws Exception {
        doTest("Location: " + TARGET + "\\r\\nStatus: 303 See Other", HttpServletResponse.SC_SEE_OTHER);
    }


    private void doTest(String headers, int expectedStatus) throws Exception {
        Assume.assumeFalse("The test uses a shell script", JrePlatform.IS_WINDOWS);

        File docBase = new File(getTemporaryDirectory(), "cgi-location");
        File cgiDir = new File(docBase, "WEB-INF/cgi");
        Assert.assertTrue(cgiDir.mkdirs());
        addDeleteOnTearDown(docBase);
        File script = new File(cgiDir, "redirect.sh");
        try (Writer writer = new OutputStreamWriter(new FileOutputStream(script), StandardCharsets.ISO_8859_1)) {
            writer.write("#!/bin/sh\nprintf '" + headers + "\\r\\n\\r\\n'\n");
        }
        Assert.assertTrue(script.setExecutable(true));

        Tomcat tomcat = getTomcatInstance();
        Context ctx = tomcat.addContext("", docBase.getAbsolutePath());
        ctx.setPrivileged(true);
        Wrapper w = Tomcat.addServlet(ctx, "cgi", new CGIServlet());
        // Run the script directly
        w.addInitParameter("executable", "");
        w.addInitParameter("cgiPathPrefix", "WEB-INF/cgi");
        ctx.addServletMapping("/cgi-bin/*", "cgi");

        tomcat.start();

        ByteChunk out = new ByteChunk();
        Map<String,List<String>> resHead = new HashMap<>();
        int rc = methodUrl("http://localhost:" + getPort() + "/cgi-bin/redirect.sh", out, DEFAULT_CLIENT_TIMEOUT_MS,
                null, resHead, Method.GET, false);

        Assert.assertEquals(expectedStatus, rc);
        Assert.assertEquals(TARGET, getSingleHeader("Location", resHead));
    }
}
