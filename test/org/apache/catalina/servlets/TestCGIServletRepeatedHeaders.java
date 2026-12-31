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

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.Wrapper;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.tomcat.util.compat.JrePlatform;

/*
 * RFC 3875, section 4.1.18: multiple header fields with the same name must be rewritten as a single value.
 */
public class TestCGIServletRepeatedHeaders extends TomcatBaseTest {

    @Test
    public void testSingleField() throws Exception {
        doTest("Accept-Language", "de", "HTTP_ACCEPT_LANGUAGE=[de]");
    }


    @Test
    public void testRepeatedFields() throws Exception {
        doTest("Accept-Language", "de,en", "HTTP_ACCEPT_LANGUAGE=[de, en]");
    }


    @Test
    public void testRepeatedCookieFields() throws Exception {
        doTest("Cookie", "a=1,b=2", "HTTP_COOKIE=[a=1; b=2]");
    }


    private void doTest(String name, String values, String expected) throws Exception {
        Assume.assumeFalse("The test uses a shell script", JrePlatform.IS_WINDOWS);

        File docBase = new File(getTemporaryDirectory(), "cgi-repeated-headers");
        addDeleteOnTearDown(docBase);
        File script = new File(docBase, "WEB-INF/cgi/env.sh");
        Assert.assertTrue(script.getParentFile().mkdirs());
        try (Writer writer = new OutputStreamWriter(new FileOutputStream(script), StandardCharsets.ISO_8859_1)) {
            writer.write("#!/bin/sh\nprintf 'Content-Type: text/plain\\r\\n\\r\\n" +
                    "HTTP_ACCEPT_LANGUAGE=[%s]HTTP_COOKIE=[%s]' \"$HTTP_ACCEPT_LANGUAGE\" \"$HTTP_COOKIE\"\n");
        }
        Assert.assertTrue(script.setExecutable(true));

        Tomcat tomcat = getTomcatInstance();
        Context ctx = tomcat.addContext("/test", docBase.getAbsolutePath());
        ctx.setPrivileged(true);
        Wrapper w = Tomcat.addServlet(ctx, "cgi", new CGIServlet());
        // Run the script directly
        w.addInitParameter("executable", "");
        w.addInitParameter("cgiPathPrefix", "WEB-INF/cgi");
        ctx.addServletMapping("/cgi-bin/*", "cgi");

        tomcat.start();

        StringBuilder request = new StringBuilder("GET /test/cgi-bin/env.sh HTTP/1.1\r\n");
        request.append("Host: localhost:").append(getPort()).append("\r\n");
        for (String value : values.split(",")) {
            request.append(name).append(": ").append(value).append("\r\n");
        }
        request.append("Connection: close\r\n\r\n");

        String response;
        try (Socket socket = new Socket("localhost", getPort())) {
            socket.getOutputStream().write(request.toString().getBytes(StandardCharsets.ISO_8859_1));
            socket.getOutputStream().flush();
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[1024];
            int read;
            while ((read = socket.getInputStream().read(chunk)) != -1) {
                buffer.write(chunk, 0, read);
            }
            response = new String(buffer.toByteArray(), StandardCharsets.ISO_8859_1);
        }

        Assert.assertTrue(response, response.startsWith("HTTP/1.1 200"));
        Assert.assertTrue(response, response.contains(expected));
    }
}
