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
package org.apache.catalina.ssi;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.Wrapper;
import org.apache.catalina.servlets.DefaultServlet;
import org.apache.catalina.startup.LoggingBaseTest;
import org.apache.catalina.startup.SimpleHttpClient;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.tomcat.util.buf.ByteChunk;

public class TestSsiServlet extends TomcatBaseTest {

    static final String HTTP_HOST_DOC = "HTTP_HOST=[<!--#echo var=\"HTTP_HOST\" -->]";

    /*
     * Creates a document base, which is deleted when the test ends, that holds a single document.
     */
    static File createDocBase(LoggingBaseTest test, String name, String docName, String content) throws IOException {
        File appDir = new File(getTemporaryDirectory(), name);
        Assert.assertTrue(appDir.mkdirs() || appDir.isDirectory());
        test.addDeleteOnTearDown(appDir);
        File doc = new File(appDir, docName);
        try (Writer writer = new OutputStreamWriter(new FileOutputStream(doc), StandardCharsets.ISO_8859_1)) {
            writer.write(content);
        }
        return appDir;
    }


    /*
     * Starts Tomcat with a web application that holds a single document and maps *.shtml to the SSI servlet.
     */
    private void startWithDoc(String name, String docName, String content) throws Exception {
        Tomcat tomcat = getTomcatInstance();
        File appDir = createDocBase(this, name, docName, content);
        Context ctxt = tomcat.addContext("", appDir.getAbsolutePath());
        Tomcat.addServlet(ctxt, "ssi", new SSIServlet());
        ctxt.addServletMapping("*.shtml", "ssi");
        tomcat.start();
    }


    @Test
    public void testServlet() throws Exception {
        Tomcat tomcat = getTomcatInstance();

        File appDir = new File("test/webapp");
        Context ctxt = tomcat.addContext("", appDir.getAbsolutePath());

        Tomcat.addServlet(ctxt, "default", new DefaultServlet());
        ctxt.addServletMapping("/", "default");

        Wrapper ssi = Tomcat.addServlet(ctxt, "ssi", new SSIServlet());
        ssi.addInitParameter("allowExec", "true");
        ctxt.addServletMapping("*.shtml", "ssi");

        tomcat.start();

        Map<String,List<String>> resHeaders= new HashMap<>();
        String path = "http://localhost:" + getPort() + "/index.shtml";
        ByteChunk out = new ByteChunk();

        int rc = getUrl(path, out, resHeaders);
        Assert.assertEquals(HttpServletResponse.SC_OK, rc);
        String body = new String(out.getBytes(), StandardCharsets.ISO_8859_1);
        Assert.assertTrue(body.contains("should fail[errmsg works!]"));
        Assert.assertTrue(body.contains("including works!"));
        Assert.assertTrue(body.contains("path is interpreted"));
        Assert.assertTrue(body.contains("path is relative"));
        Assert.assertTrue(body.contains("path is relative"));
        Assert.assertTrue(body.contains("path is relative"));
        Assert.assertTrue(body.contains("1k"));
        Assert.assertTrue(body.contains("SERVER_PROTOCOL"));
        // Any undefined variable renders as "(none)". The page only echoes
        // variables that must be defined, including the built-in date variables.
        Assert.assertFalse(body.contains("(none)"));

    }


    @Test
    public void testBadConditionalExpressionReportsError() throws Exception {
        // A conditional directive with an expression that cannot be parsed
        // stops processing of the document, but it must report the default
        // error message rather than truncating the response silently.
        startWithDoc("ssi-badif", "badif.shtml",
                "BEFORE-CONTENT\n" + "<!--#if expr=\"this is not valid (\"-->\n" + "AFTER-CONTENT\n");

        Map<String,List<String>> resHeaders = new HashMap<>();
        String path = "http://localhost:" + getPort() + "/badif.shtml";
        ByteChunk out = new ByteChunk();

        int rc = getUrl(path, out, resHeaders);
        Assert.assertEquals(HttpServletResponse.SC_OK, rc);
        String body = new String(out.getBuffer(), 0, out.getLength(), StandardCharsets.ISO_8859_1);
        Assert.assertTrue(body.contains("BEFORE-CONTENT"));
        Assert.assertTrue(body.contains("[an error occurred"));
        // Processing of the remainder of the document stops at the failing directive
        Assert.assertFalse(body.contains("AFTER-CONTENT"));
    }


    @Test
    public void testHttpHostHttp10WithoutHostHeader() throws Exception {
        startWithDoc("ssi-host", "host.shtml", HTTP_HOST_DOC);

        // HTTP/1.0 does not require a host header and none is invented
        SimpleHttpClient client = new SimpleHttpClient() {
            @Override
            public boolean isResponseBodyOK() {
                return true;
            }
        };
        client.setPort(getPort());
        client.setRequest(new String[] { "GET /host.shtml HTTP/1.0" + SimpleHttpClient.CRLF + SimpleHttpClient.CRLF });
        client.connect();
        client.processRequest();
        Assert.assertTrue(client.getResponseLine(), client.isResponse200());
        Assert.assertEquals("HTTP_HOST=[(none)]", client.getResponseBody());
    }
}
