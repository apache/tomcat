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

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.Locale;

import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.Wrapper;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.coyote.http11.AbstractHttp11Protocol;
import org.apache.tomcat.util.descriptor.web.FilterDef;
import org.apache.tomcat.util.descriptor.web.FilterMap;

/*
 * A static file large enough for sendfile, served with trailer fields set by a filter, must be a valid HTTP/1.1
 * message.
 */
public class TestDefaultServletTrailerFields extends TomcatBaseTest {

    private static final int FILE_SIZE = 100 * 1024;


    @Test
    public void testTrailerFieldsSetBeforeServing() throws Exception {
        String response = doTest(true);
        // The file is not sent with sendfile so the trailer fields can be sent
        Assert.assertTrue(response, response.toLowerCase(Locale.ENGLISH).contains("transfer-encoding: chunked"));
        Assert.assertEquals(FILE_SIZE, dechunk(response, "Server-Timing: app;dur=1"));
    }


    @Test
    public void testTrailerFieldsSetAfterServing() throws Exception {
        String response = doTest(false);
        // The file is sent with sendfile so the trailer fields cannot be sent
        String lower = response.toLowerCase(Locale.ENGLISH);
        Assert.assertFalse(response, lower.contains("transfer-encoding"));
        Assert.assertTrue(response, lower.contains("content-length: " + FILE_SIZE));
        Assert.assertEquals(FILE_SIZE, response.length() - response.indexOf("\r\n\r\n") - 4);
    }


    private String doTest(boolean before) throws Exception {
        File docBase = new File(getTemporaryDirectory(), "trailer-fields");
        Assert.assertTrue(docBase.mkdirs());
        addDeleteOnTearDown(docBase);
        byte[] content = new byte[FILE_SIZE];
        Arrays.fill(content, (byte) 'x');
        Files.write(new File(docBase, "big.txt").toPath(), content);

        Tomcat tomcat = getTomcatInstance();
        Context ctx = tomcat.addContext("", docBase.getAbsolutePath());
        Wrapper w = Tomcat.addServlet(ctx, "default", new DefaultServlet());
        w.addInitParameter("sendfileSize", "48");
        ctx.addServletMapping("/", "default");

        FilterDef filterDef = new FilterDef();
        filterDef.setFilterName("trailer");
        filterDef.setFilter(new TrailerFilter(before));
        ctx.addFilterDef(filterDef);
        FilterMap filterMap = new FilterMap();
        filterMap.setFilterName("trailer");
        filterMap.addURLPattern("/*");
        ctx.addFilterMap(filterMap);

        tomcat.start();
        Assert.assertTrue(((AbstractHttp11Protocol<?>) tomcat.getConnector().getProtocolHandler()).getUseSendfile());

        try (Socket socket = new Socket("localhost", getPort())) {
            OutputStream os = socket.getOutputStream();
            os.write(("GET /big.txt HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
            os.flush();
            InputStream is = socket.getInputStream();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) >= 0) {
                baos.write(buf, 0, n);
            }
            String response = new String(baos.toByteArray(), StandardCharsets.ISO_8859_1);
            Assert.assertTrue(response, response.startsWith("HTTP/1.1 200"));
            return response;
        }
    }


    /*
     * Returns the size of the chunked body and checks the trailer section.
     */
    private static int dechunk(String response, String expectedTrailer) {
        int pos = response.indexOf("\r\n\r\n") + 4;
        int size = 0;
        while (true) {
            int eol = response.indexOf("\r\n", pos);
            int chunkSize = Integer.parseInt(response.substring(pos, eol), 16);
            pos = eol + 2;
            if (chunkSize == 0) {
                break;
            }
            size += chunkSize;
            pos += chunkSize;
            Assert.assertEquals("\r\n", response.substring(pos, pos + 2));
            pos += 2;
        }
        Assert.assertEquals(expectedTrailer + "\r\n\r\n", response.substring(pos));
        return size;
    }


    private static class TrailerFilter implements Filter {

        private final boolean before;

        TrailerFilter(boolean before) {
            this.before = before;
        }

        @Override
        public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
                throws IOException, ServletException {
            HttpServletResponse resp = (HttpServletResponse) response;
            if (before) {
                resp.setTrailerFields(() -> Collections.singletonMap("Server-Timing", "app;dur=1"));
            }
            chain.doFilter(request, response);
            if (!before) {
                resp.setTrailerFields(() -> Collections.singletonMap("Server-Timing", "app;dur=1"));
            }
        }
    }
}
