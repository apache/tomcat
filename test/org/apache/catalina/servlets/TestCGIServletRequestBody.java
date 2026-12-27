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
import java.util.Arrays;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

import static org.apache.catalina.startup.SimpleHttpClient.CRLF;
import org.apache.catalina.Context;
import org.apache.catalina.Wrapper;
import org.apache.catalina.startup.SimpleHttpClient;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.tomcat.util.compat.JrePlatform;

/*
 * RFC 3875, section 4.2: the request body is made available to the script for every method passed to it.
 */
public class TestCGIServletRequestBody extends TomcatBaseTest {

    @Test
    public void testGet() throws Exception {
        doTest("GET");
    }


    @Test
    public void testPost() throws Exception {
        doTest("POST");
    }


    @Test
    public void testPut() throws Exception {
        doTest("PUT");
    }


    @Test
    public void testPatch() throws Exception {
        doTest("PATCH");
    }


    @Test
    public void testDelete() throws Exception {
        doTest("DELETE");
    }


    @Test
    public void testBodyNotReadByScript() throws Exception {
        Assume.assumeFalse("The test uses a shell script", JrePlatform.IS_WINDOWS);

        File docBase = new File(getTemporaryDirectory(), "cgi-request-body-not-read");
        addDeleteOnTearDown(docBase);
        File script = new File(docBase, "WEB-INF/cgi/noread.sh");
        Assert.assertTrue(script.getParentFile().mkdirs());
        try (Writer writer = new OutputStreamWriter(new FileOutputStream(script), StandardCharsets.ISO_8859_1)) {
            writer.write("#!/bin/sh\nprintf 'Content-Type: text/plain\\r\\n\\r\\nOK'\n");
        }
        Assert.assertTrue(script.setExecutable(true));

        startTomcat(docBase);

        // Larger than the pipe to the script
        char[] body = new char[200000];
        Arrays.fill(body, 'x');
        SimpleHttpClient client = doRequest("POST", "noread.sh", new String(body));

        Assert.assertTrue(client.getResponseLine(), client.isResponse200());
        Assert.assertEquals("OK", client.getResponseBody());
    }


    private void doTest(String method) throws Exception {
        Assume.assumeFalse("The test uses a shell script", JrePlatform.IS_WINDOWS);

        File docBase = new File(getTemporaryDirectory(), "cgi-request-body");
        addDeleteOnTearDown(docBase);
        File script = new File(docBase, "WEB-INF/cgi/echo.sh");
        Assert.assertTrue(script.getParentFile().mkdirs());
        try (Writer writer = new OutputStreamWriter(new FileOutputStream(script), StandardCharsets.ISO_8859_1)) {
            writer.write("#!/bin/sh\nprintf 'Content-Type: text/plain\\r\\n\\r\\n" +
                    "CONTENT_LENGTH=[%s] BODY=[%s]' \"$CONTENT_LENGTH\" \"$(cat)\"\n");
        }
        Assert.assertTrue(script.setExecutable(true));

        startTomcat(docBase);

        SimpleHttpClient client = doRequest(method, "echo.sh", "hello");

        Assert.assertTrue(client.getResponseLine(), client.isResponse200());
        Assert.assertEquals("CONTENT_LENGTH=[5] BODY=[hello]", client.getResponseBody());
    }


    private void startTomcat(File docBase) throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Context ctx = tomcat.addContext("", docBase.getAbsolutePath());
        ctx.setPrivileged(true);
        Wrapper w = Tomcat.addServlet(ctx, "cgi", new CGIServlet());
        // Run the script directly
        w.addInitParameter("executable", "");
        w.addInitParameter("cgiPathPrefix", "WEB-INF/cgi");
        w.addInitParameter("cgiMethods", "GET,POST,PUT,PATCH,DELETE");
        ctx.addServletMapping("/cgi-bin/*", "cgi");

        tomcat.start();
    }


    private SimpleHttpClient doRequest(String method, String script, String body) throws Exception {
        SimpleHttpClient client = new SimpleHttpClient() {
            @Override
            public boolean isResponseBodyOK() {
                return true;
            }
        };
        client.setPort(getPort());
        // @formatter:off
        client.setRequest(new String[] {
                method + " /cgi-bin/" + script + " HTTP/1.1" + CRLF +
                    "Host: localhost:" + getPort() + CRLF +
                    "Content-Type: text/plain" + CRLF +
                    "Content-Length: " + body.length() + CRLF +
                    "Connection: close" + CRLF +
                    CRLF +
                    body
                });
        // @formatter:on
        client.connect(10000, 10000);
        client.processRequest();
        client.disconnect();
        return client;
    }
}
