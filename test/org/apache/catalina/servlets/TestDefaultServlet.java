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

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import static org.apache.catalina.startup.SimpleHttpClient.CRLF;
import org.apache.catalina.Context;
import org.apache.catalina.Wrapper;
import org.apache.catalina.startup.SimpleHttpClient;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.catalina.webresources.StandardRoot;
import org.apache.coyote.http11.AbstractHttp11Protocol;
import org.apache.tomcat.util.buf.ByteChunk;
import org.apache.tomcat.util.descriptor.web.ErrorPage;
import org.apache.tomcat.util.http.FastHttpDateFormat;
import org.apache.tomcat.websocket.server.WsContextListener;

public class TestDefaultServlet extends TomcatBaseTest {

    /*
     * Test attempting to access special paths (WEB-INF/META-INF) using
     * DefaultServlet.
     */
    @Test
    public void testGetSpecials() throws Exception {
        Tomcat tomcat = getTomcatInstance();

        String contextPath = "/examples";

        File appDir = new File(getBuildDirectory(), "webapps" + contextPath);
        // app dir is relative to server home
        tomcat.addWebapp(null, "/examples", appDir.getAbsolutePath());

        tomcat.start();

        final ByteChunk res = new ByteChunk();

        int rc =getUrl("http://localhost:" + getPort() + contextPath +
                "/WEB-INF/web.xml", res, null);
        Assert.assertEquals(HttpServletResponse.SC_NOT_FOUND, rc);

        rc =getUrl("http://localhost:" + getPort() + contextPath +
                "/WEB-INF/doesntexistanywhere", res, null);
        Assert.assertEquals(HttpServletResponse.SC_NOT_FOUND, rc);

        rc =getUrl("http://localhost:" + getPort() + contextPath +
                "/WEB-INF/", res, null);
        Assert.assertEquals(HttpServletResponse.SC_NOT_FOUND, rc);

        rc =getUrl("http://localhost:" + getPort() + contextPath +
                "/META-INF/MANIFEST.MF", res, null);
        Assert.assertEquals(HttpServletResponse.SC_NOT_FOUND, rc);

        rc =getUrl("http://localhost:" + getPort() + contextPath +
                "/META-INF/doesntexistanywhere", res, null);
        Assert.assertEquals(HttpServletResponse.SC_NOT_FOUND, rc);

    }

    /*
     * RFC 9110, section 8.8.2.1: an origin server must not generate a Last-Modified date that is later than the Date
     * of the response. If the last modification time of the resource is in the future the message origination date
     * must be used.
     */
    @Test
    public void testLastModifiedNotInFuture() throws Exception {
        Tomcat tomcat = getTomcatInstance();

        File appDir = new File(getTemporaryDirectory(), "testLastModifiedNotInFuture");
        addDeleteOnTearDown(appDir);
        Assert.assertTrue(appDir.mkdirs());
        File futureFile = new File(appDir, "future.txt");
        Files.writeString(futureFile.toPath(), "future");
        File pastFile = new File(appDir, "past.txt");
        Files.writeString(pastFile.toPath(), "past");
        long now = System.currentTimeMillis();
        Assert.assertTrue(futureFile.setLastModified(now + 24 * 60 * 60 * 1000L));
        Assert.assertTrue(pastFile.setLastModified(now - 24 * 60 * 60 * 1000L));

        Context ctxt = tomcat.addContext("", appDir.getAbsolutePath());
        Tomcat.addServlet(ctxt, "default", "org.apache.catalina.servlets.DefaultServlet");
        ctxt.addServletMapping("/", "default");

        tomcat.start();

        Map<String,List<String>> headers = new HashMap<>();
        Assert.assertEquals(HttpServletResponse.SC_OK,
                getUrl("http://localhost:" + getPort() + "/future.txt", new ByteChunk(), headers));
        long lastModified = FastHttpDateFormat.parseDate(headers.get("Last-Modified").get(0));
        long date = FastHttpDateFormat.parseDate(headers.get("Date").get(0));
        Assert.assertTrue("Last-Modified is later than Date", lastModified <= date);
        // The date is replaced by the time of the response, not by some arbitrary earlier time
        Assert.assertTrue("Last-Modified is not the message origination date", lastModified >= (now / 1000) * 1000);

        // A last modified time in the past is not changed
        headers = new HashMap<>();
        Assert.assertEquals(HttpServletResponse.SC_OK,
                getUrl("http://localhost:" + getPort() + "/past.txt", new ByteChunk(), headers));
        Assert.assertEquals(FastHttpDateFormat.formatDate(pastFile.lastModified()), headers.get("Last-Modified").get(0));
    }

    /*
     * A resource that is served from the resource cache must still be given the message origination date of each
     * response, not the date of the response that populated the cache.
     */
    @Test
    public void testLastModifiedNotInFutureCached() throws Exception {
        Tomcat tomcat = getTomcatInstance();

        File appDir = new File(getTemporaryDirectory(), "testLastModifiedNotInFutureCached");
        addDeleteOnTearDown(appDir);
        Assert.assertTrue(appDir.mkdirs());
        File futureFile = new File(appDir, "future.txt");
        Files.writeString(futureFile.toPath(), "future");
        Assert.assertTrue(futureFile.setLastModified(System.currentTimeMillis() + 24 * 60 * 60 * 1000L));

        Context ctxt = tomcat.addContext("", appDir.getAbsolutePath());
        Tomcat.addServlet(ctxt, "default", "org.apache.catalina.servlets.DefaultServlet");
        ctxt.addServletMapping("/", "default");

        tomcat.start();

        // The cache TTL (default 5 seconds) must be longer than the delay between the requests
        Assert.assertTrue(ctxt.getResources().getCacheTtl() > 3000);

        for (int i = 0; i < 2; i++) {
            Map<String,List<String>> headers = new HashMap<>();
            Assert.assertEquals(HttpServletResponse.SC_OK,
                    getUrl("http://localhost:" + getPort() + "/future.txt", new ByteChunk(), headers));
            long lastModified = FastHttpDateFormat.parseDate(headers.get("Last-Modified").get(0));
            long date = FastHttpDateFormat.parseDate(headers.get("Date").get(0));
            Assert.assertTrue("Request " + i + ": Last-Modified is later than Date", lastModified <= date);
            Assert.assertTrue("Request " + i + ": Last-Modified is not the message origination date",
                    date - lastModified <= 1000);
            Thread.sleep(2000);
        }
    }

    @Test
    public void testDefaultCompression() throws Exception {

        Tomcat tomcat = getTomcatInstance();
        ((AbstractHttp11Protocol<?>) tomcat.getConnector().getProtocolHandler()).setCompression("force");

        File appDir = new File("test/webapp");

        // app dir is relative to server home
        Context ctxt = tomcat.addContext("", appDir.getAbsolutePath());
        Wrapper defaultServlet = Tomcat.addServlet(ctxt, "default",
                "org.apache.catalina.servlets.DefaultServlet");
        defaultServlet.addInitParameter("fileEncoding", "ISO-8859-1");
        ctxt.addServletMapping("/", "default");

        ctxt.addMimeMapping("html", "text/html");

        tomcat.start();

        TestCompressedClient gzipClient = new TestCompressedClient(getPort());

        gzipClient.reset();
        gzipClient.setRequest(new String[] {
                "GET /index.html HTTP/1.1" + CRLF +
                    "Host: localhost" + CRLF +
                    "Connection: Close" + CRLF +
                    "Accept-Encoding: gzip" + CRLF + CRLF });
        gzipClient.connect();
        gzipClient.processRequest();
        Assert.assertTrue(gzipClient.isResponse200());
        List<String> responseHeaders = gzipClient.getResponseHeaders();
        Assert.assertTrue(responseHeaders.contains("Content-Encoding: gzip"));
        for (String header : responseHeaders) {
            Assert.assertFalse(header.startsWith("Content-Length: "));
        }
    }

    /*
     * Verify serving of gzipped resources from context root.
     */
    @Test
    public void testGzippedFile() throws Exception {

        Tomcat tomcat = getTomcatInstance();

        File appDir = new File("test/webapp");

        File gzipIndex = new File(appDir, "index.html.gz");
        long gzipSize = gzipIndex.length();

        File index = new File(appDir, "index.html");
        long indexSize = index.length();

        // app dir is relative to server home
        Context ctxt = tomcat.addContext("", appDir.getAbsolutePath());
        Wrapper defaultServlet = Tomcat.addServlet(ctxt, "default",
                "org.apache.catalina.servlets.DefaultServlet");
        defaultServlet.addInitParameter("gzip", "true");
        defaultServlet.addInitParameter("fileEncoding", "ISO-8859-1");
        ctxt.addServletMapping("/", "default");

        ctxt.addMimeMapping("html", "text/html");

        tomcat.start();

        TestCompressedClient gzipClient = new TestCompressedClient(getPort());

        gzipClient.reset();
        gzipClient.setRequest(new String[] {
                "GET /index.html HTTP/1.1" + CRLF +
                    "Host: localhost" + CRLF +
                    "Connection: Close" + CRLF +
                    "Accept-Encoding: gzip, br" + CRLF + CRLF });
        gzipClient.connect();
        gzipClient.processRequest();
        Assert.assertTrue(gzipClient.isResponse200());
        List<String> responseHeaders = gzipClient.getResponseHeaders();
        Assert.assertTrue(responseHeaders.contains("Content-Encoding: gzip"));
        Assert.assertTrue(responseHeaders.contains("Content-Length: " + gzipSize));
        Assert.assertTrue(responseHeaders.contains("vary: accept-encoding"));

        gzipClient.reset();
        gzipClient.setRequest(new String[] {
                "GET /index.html HTTP/1.1" + CRLF +
                    "Host: localhost" + CRLF +
                    "Connection: Close" + CRLF+ CRLF });
        gzipClient.connect();
        gzipClient.processRequest();
        Assert.assertTrue(gzipClient.isResponse200());
        responseHeaders = gzipClient.getResponseHeaders();
        Assert.assertTrue(responseHeaders.contains("Content-Type: text/html"));
        Assert.assertFalse(responseHeaders.contains("Content-Encoding: gzip"));
        Assert.assertTrue(responseHeaders.contains("Content-Length: " + indexSize));
        Assert.assertTrue(responseHeaders.contains("vary: accept-encoding"));
    }

    /*
     * Verify serving of brotli compressed resources from context root.
     */
    @Test
    public void testBrotliCompressedFile() throws Exception {

        Tomcat tomcat = getTomcatInstance();

        File appDir = new File("test/webapp");

        long brSize = new File(appDir, "index.html.br").length();
        long indexSize = new File(appDir, "index.html").length();

        // app dir is relative to server home
        Context ctxt = tomcat.addContext("", appDir.getAbsolutePath());
        Wrapper defaultServlet = Tomcat.addServlet(ctxt, "default",
                "org.apache.catalina.servlets.DefaultServlet");
        defaultServlet.addInitParameter("precompressed", "true");
        defaultServlet.addInitParameter("fileEncoding", "ISO-8859-1");

        ctxt.addServletMapping("/", "default");
        ctxt.addMimeMapping("html", "text/html");

        tomcat.start();

        TestCompressedClient client = new TestCompressedClient(getPort());

        client.reset();
        // @formatter:off
        client.setRequest(new String[] {
                "GET /index.html HTTP/1.1" + CRLF +
                    "Host: localhost" + CRLF +
                    "Connection: Close" + CRLF +
                    "Accept-Encoding: br, gzip" + CRLF +
                    CRLF
                });
        // @formatter:on
        client.connect();
        client.processRequest();
        Assert.assertTrue(client.isResponse200());
        List<String> responseHeaders = client.getResponseHeaders();
        Assert.assertTrue(responseHeaders.contains("Content-Encoding: br"));
        Assert.assertTrue(responseHeaders.contains("Content-Length: " + brSize));
        Assert.assertTrue(responseHeaders.contains("vary: accept-encoding"));

        client.reset();
        // @formatter:off
        client.setRequest(new String[] {
                "GET /index.html HTTP/1.1" + CRLF +
                    "Host: localhost" + CRLF +
                    "Connection: Close" + CRLF +
                    CRLF
                });
        // @formatter:on
        client.connect();
        client.processRequest();
        Assert.assertTrue(client.isResponse200());
        responseHeaders = client.getResponseHeaders();
        Assert.assertTrue(responseHeaders.contains("Content-Type: text/html"));
        Assert.assertFalse(responseHeaders.contains("Content-Encoding"));
        Assert.assertTrue(responseHeaders.contains("Content-Length: " + indexSize));
        Assert.assertTrue(responseHeaders.contains("vary: accept-encoding"));
    }

    /*
     * Verify serving of custom compressed resources from context root.
     */
    @Test
    public void testCustomCompressedFile() throws Exception {

        Tomcat tomcat = getTomcatInstance();

        File appDir = new File("test/webapp");

        long brSize = new File(appDir, "index.html.br").length();
        long gzSize = new File(appDir, "index.html.gz").length();

        // app dir is relative to server home
        Context ctxt = tomcat.addContext("", appDir.getAbsolutePath());
        Wrapper defaultServlet = Tomcat.addServlet(ctxt, "default",
                DefaultServlet.class.getName());
        defaultServlet.addInitParameter("precompressed", "gzip=.gz,custom=.br");

        ctxt.addServletMapping("/", "default");
        ctxt.addMimeMapping("html", "text/html");

        tomcat.start();

        TestCompressedClient client = new TestCompressedClient(getPort());

        client.reset();
        // @formatter:off
        client.setRequest(new String[] {
                "GET /index.html HTTP/1.1" + CRLF +
                    "Host: localhost" + CRLF +
                    "Connection: Close" + CRLF +
                    "Accept-Encoding: br, gzip ; q = 0.5 , custom" + CRLF +
                    CRLF
                });
        // @formatter:on
        client.connect();
        client.processRequest();
        Assert.assertTrue(client.isResponse200());
        List<String> responseHeaders = client.getResponseHeaders();
        Assert.assertTrue(responseHeaders.contains("Content-Encoding: custom"));
        Assert.assertTrue(responseHeaders.contains("Content-Length: " + brSize));
        Assert.assertTrue(responseHeaders.contains("vary: accept-encoding"));

        client.reset();
        // @formatter:off
        client.setRequest(new String[] {
                "GET /index.html HTTP/1.1" + CRLF +
                    "Host: localhost" + CRLF +
                    "Connection: Close" + CRLF +
                    "Accept-Encoding: br;q=1,gzip,custom" + CRLF +
                    CRLF });
        // @formatter:on
        client.connect();
        client.processRequest();
        Assert.assertTrue(client.isResponse200());
        responseHeaders = client.getResponseHeaders();
        Assert.assertTrue(responseHeaders.contains("Content-Encoding: gzip"));
        Assert.assertTrue(responseHeaders.contains("Content-Length: " + gzSize));
        Assert.assertTrue(responseHeaders.contains("vary: accept-encoding"));
    }

    /*
     * Verify that "*" and "identity" values are handled correctly in accept-encoding header.
     */
    @Test
    public void testIdentityAndStarAcceptEncodings() throws Exception {

        Tomcat tomcat = getTomcatInstance();

        File appDir = new File("test/webapp");

        long brSize = new File(appDir, "index.html.br").length();
        long indexSize = new File(appDir, "index.html").length();

        // app dir is relative to server home
        Context ctxt = tomcat.addContext("", appDir.getAbsolutePath());
        Wrapper defaultServlet = Tomcat.addServlet(ctxt, "default",
                DefaultServlet.class.getName());
        defaultServlet.addInitParameter("precompressed", "br=.br,gzip=.gz");
        defaultServlet.addInitParameter("fileEncoding", "ISO-8859-1");

        ctxt.addServletMapping("/", "default");
        ctxt.addMimeMapping("html", "text/html");

        tomcat.start();

        TestCompressedClient client = new TestCompressedClient(getPort());

        client.reset();
        // @formatter:off
        client.setRequest(new String[] {
                "GET /index.html HTTP/1.1" + CRLF +
                    "Host: localhost" + CRLF +
                    "Connection: Close" + CRLF +
                    "Accept-Encoding: gzip;q=0.9,*" + CRLF +
                    CRLF
                });
        // @formatter:on
        client.connect();
        client.processRequest();
        Assert.assertTrue(client.isResponse200());
        List<String> responseHeaders = client.getResponseHeaders();
        Assert.assertTrue(responseHeaders.contains("Content-Encoding: br"));
        Assert.assertTrue(responseHeaders.contains("Content-Length: " + brSize));
        Assert.assertTrue(responseHeaders.contains("vary: accept-encoding"));

        client.reset();
        // @formatter:off
        client.setRequest(new String[] {
                "GET /index.html HTTP/1.1" + CRLF +
                    "Host: localhost" + CRLF +
                    "Connection: Close" + CRLF +
                    "Accept-Encoding: gzip;q=0.9,br;q=0,identity," + CRLF +
                    CRLF
                });
        // @formatter:on
        client.connect();
        client.processRequest();
        Assert.assertTrue(client.isResponse200());
        responseHeaders = client.getResponseHeaders();
        Assert.assertFalse(responseHeaders.contains("Content-Encoding"));
        Assert.assertTrue(responseHeaders.contains("Content-Length: " + indexSize));
        Assert.assertTrue(responseHeaders.contains("vary: accept-encoding"));
    }

    /*
     * Verify that a malformed q-value in Accept-Encoding does not fail the
     * request and only causes the affected preference to be ignored.
     */
    @Test
    public void testMalformedPrecompressedQValue() throws Exception {

        Tomcat tomcat = getTomcatInstance();

        File appDir = new File("test/webapp");

        long gzSize = new File(appDir, "index.html.gz").length();
        long indexSize = new File(appDir, "index.html").length();

        // app dir is relative to server home
        Context ctxt = tomcat.addContext("", appDir.getAbsolutePath());
        Wrapper defaultServlet = Tomcat.addServlet(ctxt, "default",
                DefaultServlet.class.getName());
        defaultServlet.addInitParameter("precompressed", "br=.br,gzip=.gz");
        defaultServlet.addInitParameter("fileEncoding", "ISO-8859-1");

        ctxt.addServletMapping("/", "default");
        ctxt.addMimeMapping("html", "text/html");

        tomcat.start();

        TestCompressedClient client = new TestCompressedClient(getPort());

        client.reset();
        // @formatter:off
        client.setRequest(new String[] {
                "GET /index.html HTTP/1.1" + CRLF +
                    "Host: localhost" + CRLF +
                    "Connection: Close" + CRLF +
                    "Accept-Encoding: br;q=abc" + CRLF +
                    CRLF
                });
        // @formatter:on
        client.connect();
        client.processRequest();
        Assert.assertTrue(client.isResponse200());
        List<String> responseHeaders = client.getResponseHeaders();
        for (String responseHeader : responseHeaders) {
            Assert.assertFalse(responseHeader.startsWith("Content-Encoding"));
        }
        Assert.assertTrue(responseHeaders.contains("Content-Length: " + indexSize));
        Assert.assertTrue(responseHeaders.contains("vary: accept-encoding"));

        client.reset();
        // @formatter:off
        client.setRequest(new String[] {
                "GET /index.html HTTP/1.1" + CRLF +
                    "Host: localhost" + CRLF +
                    "Connection: Close" + CRLF +
                    "Accept-Encoding: br;q=abc,gzip" + CRLF +
                    CRLF
                });
        // @formatter:on
        client.connect();
        client.processRequest();
        Assert.assertTrue(client.isResponse200());
        responseHeaders = client.getResponseHeaders();
        Assert.assertTrue(responseHeaders.contains("Content-Encoding: gzip"));
        Assert.assertTrue(responseHeaders.contains("Content-Length: " + gzSize));
        Assert.assertTrue(responseHeaders.contains("vary: accept-encoding"));
    }

    /*
     * Verify how the Accept-Encoding header is processed when selecting a precompressed resource. The server
     * preference is br followed by gzip.
     */
    @Test
    public void testPrecompressedAcceptEncodingProcessing() throws Exception {

        Tomcat tomcat = getTomcatInstance();

        File appDir = new File("test/webapp");

        long gzSize = new File(appDir, "index.html.gz").length();
        long brSize = new File(appDir, "index.html.br").length();
        long indexSize = new File(appDir, "index.html").length();

        // app dir is relative to server home
        Context ctxt = tomcat.addContext("", appDir.getAbsolutePath());
        Wrapper defaultServlet = Tomcat.addServlet(ctxt, "default", DefaultServlet.class.getName());
        defaultServlet.addInitParameter("precompressed", "br=.br,gzip=.gz");
        defaultServlet.addInitParameter("fileEncoding", "ISO-8859-1");

        ctxt.addServletMapping("/", "default");
        ctxt.addMimeMapping("html", "text/html");

        tomcat.start();

        TestCompressedClient client = new TestCompressedClient(getPort());

        // Content coding names are case insensitive
        assertPrecompressedResponse(client, "GZIP", "gzip", gzSize);
        assertPrecompressedResponse(client, "Br", "br", brSize);

        // q=0 means not acceptable
        assertPrecompressedResponse(client, "gzip;q=0", null, indexSize);
        assertPrecompressedResponse(client, "br;q=0,gzip", "gzip", gzSize);

        // Weights that do not follow the RFC grammar are ignored
        assertPrecompressedResponse(client, "br;q=Infinity,gzip", "gzip", gzSize);
        assertPrecompressedResponse(client, "br;q=5,gzip;q=0.5", "gzip", gzSize);
        assertPrecompressedResponse(client, "br;q=1e0,gzip;q=0.5", "gzip", gzSize);
        assertPrecompressedResponse(client, "br;q=NaN,gzip;q=0.5", "gzip", gzSize);
        assertPrecompressedResponse(client, "br;q=1d,gzip;q=0.5", "gzip", gzSize);
        assertPrecompressedResponse(client, "br;foo=bar,gzip;q=0.5", "gzip", gzSize);

        // Equal weights, so the server preference decides
        assertPrecompressedResponse(client, "gzip, br", "br", brSize);
        assertPrecompressedResponse(client, "gzip;q=1, br;q=1.0", "br", brSize);

        // Weights take precedence over server preference
        assertPrecompressedResponse(client, "gzip, br;q=0.5", "gzip", gzSize);

        // identity is case insensitive
        assertPrecompressedResponse(client, "gzip;q=0.9, identity", null, indexSize);
        assertPrecompressedResponse(client, "gzip;q=0.9, Identity", null, indexSize);

        // Explicitly excluded encodings are not selected by "*"
        assertPrecompressedResponse(client, "*;q=0.5, br;q=0", "gzip", gzSize);

        // An explicit weight of zero is authoritative even if the same coding is also listed with a positive weight
        assertPrecompressedResponse(client, "gzip, gzip;q=0", null, indexSize);
        assertPrecompressedResponse(client, "gzip;q=0, gzip", null, indexSize);
        assertPrecompressedResponse(client, "GZIP, gzip;q=0", null, indexSize);
        assertPrecompressedResponse(client, "br, br;q=0, gzip", "gzip", gzSize);
        assertPrecompressedResponse(client, "br;q=0, gzip, br", "gzip", gzSize);
        assertPrecompressedResponse(client, "br, gzip, br;q=0, gzip;q=0", null, indexSize);
        assertPrecompressedResponse(client, "*, gzip;q=0, br;q=0", null, indexSize);
    }


    private void assertPrecompressedResponse(TestCompressedClient client, String acceptEncoding,
            String expectedEncoding, long expectedLength) throws Exception {
        client.reset();
        // @formatter:off
        client.setRequest(new String[] {
                "GET /index.html HTTP/1.1" + CRLF +
                    "Host: localhost" + CRLF +
                    "Connection: Close" + CRLF +
                    "Accept-Encoding: " + acceptEncoding + CRLF +
                    CRLF
                });
        // @formatter:on
        client.connect();
        client.processRequest();
        String message = "Accept-Encoding: " + acceptEncoding;
        Assert.assertTrue(message, client.isResponse200());
        List<String> responseHeaders = client.getResponseHeaders();
        if (expectedEncoding == null) {
            for (String responseHeader : responseHeaders) {
                Assert.assertFalse(message, responseHeader.toLowerCase(Locale.ROOT).startsWith("content-encoding"));
            }
        } else {
            Assert.assertTrue(message, responseHeaders.contains("Content-Encoding: " + expectedEncoding));
        }
        Assert.assertTrue(message, responseHeaders.contains("Content-Length: " + expectedLength));
        Assert.assertTrue(message, responseHeaders.contains("vary: accept-encoding"));
    }

    /*
     * RFC 9110, section 15.4.5: a 304 response must include the Vary header field that the 200 response would have
     * included.
     */
    @Test
    public void testPrecompressedNotModifiedIncludesVary() throws Exception {

        Tomcat tomcat = getTomcatInstance();

        File appDir = new File("test/webapp");

        // app dir is relative to server home
        Context ctxt = tomcat.addContext("", appDir.getAbsolutePath());
        Wrapper defaultServlet = Tomcat.addServlet(ctxt, "default", DefaultServlet.class.getName());
        defaultServlet.addInitParameter("precompressed", "br=.br,gzip=.gz");
        defaultServlet.addInitParameter("fileEncoding", "ISO-8859-1");

        ctxt.addServletMapping("/", "default");
        ctxt.addMimeMapping("html", "text/html");

        tomcat.start();

        TestCompressedClient client = new TestCompressedClient(getPort());

        client.reset();
        // @formatter:off
        client.setRequest(new String[] {
                "GET /index.html HTTP/1.1" + CRLF +
                    "Host: localhost" + CRLF +
                    "Connection: Close" + CRLF +
                    "Accept-Encoding: gzip" + CRLF +
                    CRLF
                });
        // @formatter:on
        client.connect();
        client.processRequest();
        Assert.assertTrue(client.isResponse200());
        Assert.assertTrue(client.getResponseHeaders().contains("vary: accept-encoding"));
        String eTag = null;
        String lastModified = null;
        for (String responseHeader : client.getResponseHeaders()) {
            if (responseHeader.startsWith("ETag: ")) {
                eTag = responseHeader.substring("ETag: ".length());
            } else if (responseHeader.startsWith("Last-Modified: ")) {
                lastModified = responseHeader.substring("Last-Modified: ".length());
            }
        }
        Assert.assertNotNull(eTag);
        Assert.assertNotNull(lastModified);

        for (String condition : new String[] { "If-None-Match: " + eTag, "If-Modified-Since: " + lastModified }) {
            client.reset();
            // @formatter:off
            client.setRequest(new String[] {
                    "GET /index.html HTTP/1.1" + CRLF +
                        "Host: localhost" + CRLF +
                        "Connection: Close" + CRLF +
                        "Accept-Encoding: gzip" + CRLF +
                        condition + CRLF +
                        CRLF
                    });
            // @formatter:on
            client.connect();
            client.processRequest();
            Assert.assertTrue(condition, client.getResponseLine().startsWith("HTTP/1.1 304"));
            Assert.assertTrue(condition, client.getResponseHeaders().contains("vary: accept-encoding"));
        }
    }

    /*
     * Verify preferring of brotli in default configuration for actual Firefox and Chrome requests.
     */
    @Test
    public void testBrotliPreference() throws Exception {

        Tomcat tomcat = getTomcatInstance();

        File appDir = new File("test/webapp");

        long brSize = new File(appDir, "index.html.br").length();

        // app dir is relative to server home
        Context ctxt = tomcat.addContext("", appDir.getAbsolutePath());
        Wrapper defaultServlet = Tomcat.addServlet(ctxt, "default",
                DefaultServlet.class.getName());
        defaultServlet.addInitParameter("precompressed", "true");

        ctxt.addServletMapping("/", "default");
        ctxt.addMimeMapping("html", "text/html");

        tomcat.start();

        TestCompressedClient client = new TestCompressedClient(getPort());

        // Firefox 45 Accept-Encoding
        client.reset();
        // @formatter:off
        client.setRequest(new String[] {
                "GET /index.html HTTP/1.1" + CRLF +
                    "Host: localhost" + CRLF +
                    "Connection: Close" + CRLF +
                    "Accept-Encoding: gzip, deflate, br" + CRLF +
                    CRLF
                });
        // @formatter:on
        client.connect();
        client.processRequest();
        Assert.assertTrue(client.isResponse200());
        List<String> responseHeaders = client.getResponseHeaders();
        Assert.assertTrue(responseHeaders.contains("Content-Encoding: br"));
        Assert.assertTrue(responseHeaders.contains("Content-Length: " + brSize));
        Assert.assertTrue(responseHeaders.contains("vary: accept-encoding"));

        // Chrome 50 Accept-Encoding
        client.reset();
        // @formatter:off
        client.setRequest(new String[] {
                "GET /index.html HTTP/1.1" + CRLF +
                    "Host: localhost" + CRLF +
                    "Connection: Close" + CRLF +
                    "Accept-Encoding: gzip, deflate, sdch, br" + CRLF +
                    CRLF
                });
        // @formatter:on
        client.connect();
        client.processRequest();
        Assert.assertTrue(client.isResponse200());
        responseHeaders = client.getResponseHeaders();
        Assert.assertTrue(responseHeaders.contains("Content-Encoding: br"));
        Assert.assertTrue(responseHeaders.contains("Content-Length: " + brSize));
        Assert.assertTrue(responseHeaders.contains("vary: accept-encoding"));
    }

    /*
     * Test https://bz.apache.org/bugzilla/show_bug.cgi?id=50026
     * Verify serving of resources from context root with subpath mapping.
     */
    @Test
    public void testGetWithSubpathmount() throws Exception {
        Tomcat tomcat = getTomcatInstance();

        String contextPath = "/examples";

        File appDir = new File(getBuildDirectory(), "webapps" + contextPath);
        // app dir is relative to server home
        Context ctx = tomcat.addWebapp(null, "/examples", appDir.getAbsolutePath());
        ctx.addApplicationListener(WsContextListener.class.getName());

        // Override the default servlet with our own mappings
        Tomcat.addServlet(ctx, "default2", new DefaultServlet());
        ctx.addServletMapping("/", "default2");
        ctx.addServletMapping("/servlets/*", "default2");
        ctx.addServletMapping("/static/*", "default2");

        tomcat.start();

        final ByteChunk res = new ByteChunk();

        // Make sure DefaultServlet isn't exposing special directories
        // by remounting the webapp under a sub-path

        int rc =getUrl("http://localhost:" + getPort() + contextPath +
                "/static/WEB-INF/web.xml", res, null);

        Assert.assertEquals(HttpServletResponse.SC_NOT_FOUND, rc);
        rc =getUrl("http://localhost:" + getPort() + contextPath +
                "/static/WEB-INF/doesntexistanywhere", res, null);
        Assert.assertEquals(HttpServletResponse.SC_NOT_FOUND, rc);

        Assert.assertEquals(HttpServletResponse.SC_NOT_FOUND, rc);
        rc =getUrl("http://localhost:" + getPort() + contextPath +
                "/static/WEB-INF/", res, null);
        Assert.assertEquals(HttpServletResponse.SC_NOT_FOUND, rc);

        rc =getUrl("http://localhost:" + getPort() + contextPath +
                "/static/META-INF/MANIFEST.MF", res, null);
        Assert.assertEquals(HttpServletResponse.SC_NOT_FOUND, rc);

        rc =getUrl("http://localhost:" + getPort() + contextPath +
                "/static/META-INF/doesntexistanywhere", res, null);
        Assert.assertEquals(HttpServletResponse.SC_NOT_FOUND, rc);

        // Make sure DefaultServlet is serving resources relative to the
        // context root regardless of where the it is mapped

        final ByteChunk rootResource = new ByteChunk();
        rc =getUrl("http://localhost:" + getPort() + contextPath +
                "/index.html", rootResource, null);
        Assert.assertEquals(HttpServletResponse.SC_OK, rc);

        final ByteChunk subpathResource = new ByteChunk();
        rc =getUrl("http://localhost:" + getPort() + contextPath +
                "/servlets/index.html", subpathResource, null);
        Assert.assertEquals(HttpServletResponse.SC_OK, rc);

        Assert.assertFalse(rootResource.toString().equals(subpathResource.toString()));

        rc =getUrl("http://localhost:" + getPort() + contextPath +
                "/static/index.html", res, null);
        Assert.assertEquals(HttpServletResponse.SC_NOT_FOUND, rc);

    }

    /*
     * Test https://bz.apache.org/bugzilla/show_bug.cgi?id=50413 Serving a
     * custom error page
     */
    @Test
    public void testCustomErrorPage() throws Exception {

        Tomcat tomcat = getTomcatInstance();

        File appDir = new File("test/webapp");

        // app dir is relative to server home
        Context ctxt = tomcat.addContext("", appDir.getAbsolutePath());
        Wrapper defaultServlet = Tomcat.addServlet(ctxt, "default",
                DefaultServlet.class.getName());
        defaultServlet.addInitParameter("fileEncoding", "ISO-8859-1");

        ctxt.addServletMapping("/", "default");
        ctxt.addMimeMapping("html", "text/html");
        ErrorPage ep = new ErrorPage();
        ep.setErrorCode(404);
        ep.setLocation("/404.html");
        ctxt.addErrorPage(ep);

        tomcat.start();

        TestCustomErrorClient client =
                new TestCustomErrorClient(tomcat.getConnector().getLocalPort());

        client.reset();
        // @formatter:off
        client.setRequest(new String[] {
                "GET /MyApp/missing HTTP/1.0" + CRLF +
                    CRLF
                });
        // @formatter:on
        client.connect();
        client.processRequest();
        Assert.assertTrue(client.isResponse404());
        Assert.assertEquals("It is 404.html", client.getResponseBody());

        SimpleDateFormat format = new SimpleDateFormat(
                "EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("GMT"));
        String tomorrow = format.format(new Date(System.currentTimeMillis()
                + 24 * 60 * 60 * 1000));

        // https://bz.apache.org/bugzilla/show_bug.cgi?id=50413
        //
        client.reset();
        // @formatter:off
        client.setRequest(new String[] {
                "GET /MyApp/missing HTTP/1.1" + CRLF +
                    "Host: localhost" + CRLF +
                    "Connection: close" + CRLF +
                    "If-Modified-Since: " + tomorrow + CRLF +
                    CRLF
                });
        // @formatter:on
        client.connect();
        client.processRequest();
        Assert.assertTrue(client.isResponse404());
        Assert.assertEquals("It is 404.html", client.getResponseBody());

        // https://bz.apache.org/bugzilla/show_bug.cgi?id=50413#c6
        //
        client.reset();
        // @formatter:off
        client.setRequest(new String[] {
                "GET /MyApp/missing HTTP/1.1" + CRLF +
                    "Host: localhost" + CRLF +
                    "Connection: close" + CRLF +
                    "Range: bytes=0-100" + CRLF +
                    CRLF
                });
        // @formatter:on
        client.connect();
        client.processRequest();
        Assert.assertTrue(client.isResponse404());
        Assert.assertEquals("It is 404.html", client.getResponseBody());
    }

    @Test
    public void testCustomErrorPageContentType() throws Exception {
        Tomcat tomcat = getTomcatInstance();

        File appDir = new File("test/webapp");
        Context ctxt = tomcat.addContext("", appDir.getAbsolutePath());
        Tomcat.addServlet(ctxt, "default", DefaultServlet.class.getName());
        ctxt.addServletMapping("/", "default");
        Tomcat.addServlet(ctxt, "json", new JsonErrorServlet());
        ctxt.addServletMapping("/json", "json");
        ctxt.addMimeMapping("html", "text/html");
        ErrorPage ep = new ErrorPage();
        ep.setErrorCode(404);
        ep.setLocation("/404.html");
        ctxt.addErrorPage(ep);

        tomcat.start();

        ByteChunk out = new ByteChunk();
        Map<String,List<String>> resHeaders = new HashMap<>();
        int rc = getUrl("http://localhost:" + getPort() + "/json", out, resHeaders);
        Assert.assertEquals(HttpServletResponse.SC_NOT_FOUND, rc);
        Assert.assertEquals("It is 404.html", out.toString());
        // The type of the error page, not the type set for the response that failed
        Assert.assertTrue(getSingleHeader("Content-Type", resHeaders), getSingleHeader("Content-Type", resHeaders)
                .startsWith("text/html"));
    }

    private static class JsonErrorServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
            resp.setContentType("application/json");
            resp.sendError(HttpServletResponse.SC_NOT_FOUND);
        }
    }

    /*
     * Test what happens if a custom 404 page is configured,
     * but its file is actually missing.
     */
    @Test
    public void testCustomErrorPageMissing() throws Exception {
        File appDir = new File(getTemporaryDirectory(), "MyApp");
        File webInf = new File(appDir, "WEB-INF");
        addDeleteOnTearDown(appDir);
        if (!webInf.mkdirs() && !webInf.isDirectory()) {
            Assert.fail("Unable to create directory [" + webInf + "]");
        }

        File webxml = new File(appDir, "WEB-INF/web.xml");
        try (FileOutputStream fos = new FileOutputStream(webxml);
                Writer w = new OutputStreamWriter(fos, "UTF-8")) {
            // @formatter:off
            w.write("<?xml version='1.0' encoding='UTF-8'?>\n" +
                    "<web-app xmlns='http://java.sun.com/xml/ns/j2ee' " +
                    " xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance'" +
                    " xsi:schemaLocation='http://java.sun.com/xml/ns/j2ee " +
                    " http://java.sun.com/xml/ns/j2ee/web-app_2_4.xsd'" +
                    " version='2.4'>\n" +
                    "<error-page>\n<error-code>404</error-code>\n" +
                    "<location>/404-absent.html</location>\n</error-page>\n" +
                    "</web-app>\n");
            // @formatter:on
        }

        Tomcat tomcat = getTomcatInstance();
        String contextPath = "/MyApp";
        tomcat.addWebapp(null, contextPath, appDir.getAbsolutePath());
        tomcat.start();

        TestCustomErrorClient client =
                new TestCustomErrorClient(tomcat.getConnector().getLocalPort());

        client.reset();
        // @formatter:off
        client.setRequest(new String[] {
                "GET /MyApp/missing HTTP/1.0" + CRLF +
                    CRLF
                });
        // @formatter:on
        client.connect();
        client.processRequest();
        Assert.assertTrue(client.isResponse404());
    }

    /*
     * Verifies that the same Content-Length is returned for both GET and HEAD
     * operations when a static resource served by the DefaultServlet is
     * included.
     */
    @Test
    public void testBug57601() throws Exception {
        Tomcat tomcat = getTomcatInstanceTestWebapp(false, true);

        Map<String,List<String>> resHeaders= new HashMap<>();
        String path = "http://localhost:" + getPort() + "/test/bug5nnnn/bug57601.jsp";
        ByteChunk out = new ByteChunk();

        int rc = getUrl(path, out, resHeaders);
        Assert.assertEquals(HttpServletResponse.SC_OK, rc);
        String length = resHeaders.get("Content-Length").get(0);
        Assert.assertEquals(Long.parseLong(length), out.getLength());
        out.recycle();

        rc = headUrl(path, out, resHeaders);
        Assert.assertEquals(HttpServletResponse.SC_OK, rc);
        Assert.assertEquals(0, out.getLength());
        Assert.assertEquals(length, resHeaders.get("Content-Length").get(0));

        tomcat.stop();
    }

    public static int getUrl(String path, ByteChunk out,
            Map<String, List<String>> resHead) throws IOException {
        out.recycle();
        return TomcatBaseTest.getUrl(path, out, resHead);
    }

    private static class TestCustomErrorClient extends SimpleHttpClient {

        TestCustomErrorClient(int port) {
            setPort(port);
        }

        @Override
        public boolean isResponseBodyOK() {
            return true;
        }
    }

    private static class TestCompressedClient extends SimpleHttpClient {

        TestCompressedClient(int port) {
            setPort(port);
        }

        @Override
        public boolean isResponseBodyOK() {
            return true;
        }
    }

    /*
     * Bug 66609
     */
    @Test
    public void testXmlDirectoryListing() throws Exception {
        Tomcat tomcat = getTomcatInstance();

        File appDir = new File("test/webapp");
        Context ctxt = tomcat.addContext("", appDir.getAbsolutePath());

        Wrapper defaultServlet = Tomcat.addServlet(ctxt, "default", new DefaultServlet());
        defaultServlet.addInitParameter("listings", "true");
        defaultServlet.addInitParameter("localXsltFile", "_listing.xslt");

        ctxt.addServletMapping("/", "default");

        tomcat.start();

        Map<String,List<String>> resHeaders= new HashMap<>();
        String path = "http://localhost:" + getPort() + "/bug66609/";
        ByteChunk out = new ByteChunk();

        int rc = getUrl(path, out, resHeaders);
        Assert.assertEquals(HttpServletResponse.SC_OK, rc);
        String length = resHeaders.get("Content-Length").get(0);
        Assert.assertEquals(Long.parseLong(length), out.getLength());
        out.recycle();
        resHeaders.clear();

        rc = headUrl(path, out, resHeaders);
        Assert.assertEquals(HttpServletResponse.SC_OK, rc);
        Assert.assertEquals(0, out.getLength());
        Assert.assertNull(resHeaders.get("Content-Length"));
    }

    @Test
    public void testXmlDirectoryListingDirectory() throws Exception {
        Tomcat tomcat = getTomcatInstance();

        File appDir = new File(getTemporaryDirectory(), "xml-listing");
        File subDir = new File(appDir, "sub");
        Assert.assertTrue(subDir.mkdirs());
        File webInfDir = new File(appDir, "WEB-INF");
        Assert.assertTrue(webInfDir.mkdirs());
        addDeleteOnTearDown(appDir);
        try (Writer w = new OutputStreamWriter(new FileOutputStream(new File(webInfDir, "listing.xsl")),
                StandardCharsets.UTF_8)) {
            w.write("<?xml version=\"1.0\"?>" +
                    "<xsl:stylesheet version=\"1.0\" xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\">" +
                    "<xsl:output method=\"text\"/>" +
                    "<xsl:template match=\"listing\">" +
                    "[<xsl:value-of select=\"@directory\"/>][<xsl:value-of select=\"@hasParent\"/>]" +
                    "</xsl:template>" +
                    "</xsl:stylesheet>");
        }

        Context ctxt = tomcat.addContext("", appDir.getAbsolutePath());

        Wrapper defaultServlet = Tomcat.addServlet(ctxt, "default", new DefaultServlet());
        defaultServlet.addInitParameter("listings", "true");
        defaultServlet.addInitParameter("contextXsltFile", "/WEB-INF/listing.xsl");

        ctxt.addServletMapping("/", "default");

        tomcat.start();

        // Same directory and parent as the HTML listing
        ByteChunk out = getUrl("http://localhost:" + getPort() + "/");
        Assert.assertEquals("[/][false]", out.toString());

        out = getUrl("http://localhost:" + getPort() + "/sub/");
        Assert.assertEquals("[/sub/][true]", out.toString());
    }

    @Test
    public void testDirectoryListing() throws Exception {
        Tomcat tomcat = getTomcatInstance();

        File appDir = new File("test/webapp");
        Context ctxt = tomcat.addContext("", appDir.getAbsolutePath());

        Wrapper defaultServlet = Tomcat.addServlet(ctxt, "default", new DefaultServlet());
        defaultServlet.addInitParameter("listings", "true");
        defaultServlet.addInitParameter("sortListings", "true");
        defaultServlet.addInitParameter("sortDirectoriesFirst", "true");

        ctxt.addServletMapping("/", "default");

        tomcat.start();

        TestCompressedClient client = new TestCompressedClient(getPort());

        // @formatter:off
        client.setRequest(new String[] {
                "GET / HTTP/1.1" + CRLF +
                    "Host: localhost:" + getPort() + CRLF +
                    "Accept-Language: fr-FR, fr, en" + CRLF +
                    "Connection: Close" + CRLF +
                    CRLF
                });
        // @formatter:on
        client.connect();
        client.processRequest(true);
        Assert.assertEquals(HttpServletResponse.SC_OK, client.getStatusCode());
        Assert.assertTrue(client.getResponseBody().contains("Taille"));
        Assert.assertTrue(client.getResponseBody().contains("<tt>bug43nnn/"));

        // @formatter:off
        client.setRequest(new String[] {
                "GET /bug43nnn/ HTTP/1.1" + CRLF +
                    "Host: localhost:" + getPort() + CRLF +
                    "Accept-Language: fr-FR, fr, en" + CRLF +
                    "Connection: Close" + CRLF +
                    CRLF
                });
        // @formatter:on
        client.connect();
        client.processRequest(true);
        Assert.assertEquals(HttpServletResponse.SC_OK, client.getStatusCode());
    }

    @Test
    public void testDirectoryListingSubDirectoryLinkCacheEnabled() throws Exception {
        doTestDirectoryListingSubDirectoryLink(true);
    }

    @Test
    public void testDirectoryListingSubDirectoryLinkCacheDisabled() throws Exception {
        doTestDirectoryListingSubDirectoryLink(false);
    }

    private void doTestDirectoryListingSubDirectoryLink(boolean cachingAllowed) throws Exception {
        Tomcat tomcat = getTomcatInstance();

        File appDir = new File("test/webapp");
        Context ctxt = tomcat.addContext("", appDir.getAbsolutePath());
        StandardRoot resources = new StandardRoot(ctxt);
        resources.setCachingAllowed(cachingAllowed);
        ctxt.setResources(resources);

        Wrapper defaultServlet = Tomcat.addServlet(ctxt, "default", new DefaultServlet());
        defaultServlet.addInitParameter("listings", "true");

        ctxt.addServletMapping("/", "default");

        tomcat.start();

        ByteChunk out = getUrl("http://localhost:" + getPort() + "/");
        String body = out.toString();
        Assert.assertTrue(body, body.contains("<a href=\"/bug43nnn/\">"));
        Assert.assertFalse(body, body.contains("<a href=\"/bug43nnn//\">"));
        // Files must not gain a trailing slash
        Assert.assertTrue(body, body.contains("<a href=\"/index.html\">"));
    }

    @Test
    public void testCopyRangeContinuesAfterShortRead() throws IOException {
        byte[] source = new byte[] { 0, 1, 2, 3, 4, 5, 6, 7 };
        TesterServletOutputStream output = new TesterServletOutputStream();

        IOException exception = copy(new ShortReadingInputStream(source), output, 0, 7);

        Assert.assertNull(exception);
        Assert.assertArrayEquals(source, output.toByteArray());
    }


    @Test
    public void testCopyRangeReturnsEofExceptionAfterShortRead() throws IOException {
        byte[] source = new byte[] { 0, 1, 2 };
        TesterServletOutputStream output = new TesterServletOutputStream();

        IOException exception = copy(new ShortReadingInputStream(source), output, 0, 7);

        Assert.assertTrue(exception instanceof EOFException);
        Assert.assertArrayEquals(source, output.toByteArray());
    }


    @Test
    public void testCopyRangeReturnsEofExceptionForEmptyStream() throws IOException {
        TesterServletOutputStream output = new TesterServletOutputStream();

        IOException exception = copy(new ByteArrayInputStream(new byte[0]), output, 0, 7);

        Assert.assertTrue(exception instanceof EOFException);
        Assert.assertEquals(0, output.size());
    }


    @Test
    public void testCopyRangeAtBufferBoundaries() throws IOException {
        int bufferSize = new DefaultServlet().input;
        int[] sourceLengths = new int[] { bufferSize - 1, bufferSize, bufferSize + 1 };

        for (int sourceLength : sourceLengths) {
            byte[] source = new byte[sourceLength];
            for (int i = 0; i < source.length; i++) {
                source[i] = (byte) i;
            }
            TesterServletOutputStream output = new TesterServletOutputStream();

            IOException exception = copy(new ByteArrayInputStream(source), output, 0, sourceLength - 1);

            Assert.assertNull(exception);
            Assert.assertArrayEquals(source, output.toByteArray());
        }
    }


    /*
     * RFC 2046 requires that the boundary delimiter does not appear within any of the parts of a multipart body. Content
     * that contains the delimiter used by earlier versions must not be able to inject an additional part.
     */
    @Test
    public void testMultipartByteRangesBoundaryNotInContent() throws Exception {
        Tomcat tomcat = getTomcatInstance();

        File appDir = new File(getTemporaryDirectory(), "multipartBoundary");
        addDeleteOnTearDown(appDir);
        Assert.assertTrue(appDir.isDirectory() || appDir.mkdirs());
        String content = "AAAA\r\n--CATALINA_MIME_BOUNDARY\r\nContent-Type: text/html\r\n" +
                "Content-Range: bytes 0-3/5\r\n\r\nFORGED\r\nBBBB";
        try (FileOutputStream fos = new FileOutputStream(new File(appDir, "boundary.txt"))) {
            fos.write(content.getBytes(StandardCharsets.ISO_8859_1));
        }

        Context ctxt = tomcat.addContext("", appDir.getAbsolutePath());
        ctxt.addMimeMapping("txt", "text/plain");
        Tomcat.addServlet(ctxt, "default", DefaultServlet.class.getName());
        ctxt.addServletMapping("/", "default");

        tomcat.start();

        String rangeHeader = "bytes=0-" + (content.length() - 1) + ",0-3";
        String[] boundaries = new String[2];
        for (int i = 0; i < boundaries.length; i++) {
            ByteChunk body = new ByteChunk();
            Map<String,List<String>> reqHeaders = new HashMap<>();
            reqHeaders.put("Range", List.of(rangeHeader));
            Map<String,List<String>> resHeaders = new HashMap<>();
            int rc = getUrl("http://localhost:" + getPort() + "/boundary.txt", body, reqHeaders, resHeaders);
            Assert.assertEquals(HttpServletResponse.SC_PARTIAL_CONTENT, rc);

            String contentType = resHeaders.get("Content-Type").get(0);
            Assert.assertTrue(contentType, contentType.startsWith("multipart/byteranges; boundary="));
            boundaries[i] = contentType.substring(contentType.indexOf('=') + 1);
            Assert.assertNotEquals("CATALINA_MIME_BOUNDARY", boundaries[i]);

            // Two parts and the closing delimiter
            String delimiter = "--" + boundaries[i];
            String bodyText = body.toString();
            int count = 0;
            for (int pos = bodyText.indexOf(delimiter); pos != -1; pos = bodyText.indexOf(delimiter, pos + 1)) {
                count++;
            }
            Assert.assertEquals(3, count);
        }
        Assert.assertNotEquals(boundaries[0], boundaries[1]);
    }


    @Test
    public void testCopyRangeWithNonZeroStart() throws IOException {
        byte[] source = new byte[] { 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11 };
        TesterServletOutputStream output = new TesterServletOutputStream();

        IOException exception = copy(new ShortReadingInputStream(source), output, 2, 9);

        Assert.assertNull(exception);
        Assert.assertArrayEquals(Arrays.copyOfRange(source, 2, 10), output.toByteArray());
    }


    @Test
    public void testCopyRangeReturnsInputIOException() throws IOException {
        IOException expected = new IOException();
        InputStream input = new InputStream() {

            @Override
            public int read() throws IOException {
                throw expected;
            }

            @Override
            public int read(byte[] target, int offset, int length) throws IOException {
                throw expected;
            }
        };

        IOException actual = copy(input, new TesterServletOutputStream(), 0, 7);

        Assert.assertSame(expected, actual);
    }


    private static IOException copy(InputStream input, ServletOutputStream output, long start, long end)
            throws IOException {
        DefaultServlet servlet = new DefaultServlet();
        try (InputStream bufferedInput = new BufferedInputStream(input, servlet.input)) {
            return servlet.copyNoThrow(bufferedInput, output, start, end);
        }
    }


    private static class ShortReadingInputStream extends InputStream {

        private static final int MAX_READ_SIZE = 3;

        private final byte[] bytes;
        private int position;

        private ShortReadingInputStream(byte[] bytes) {
            this.bytes = bytes;
        }

        @Override
        public int read() {
            return position < bytes.length ? bytes[position++] & 0xFF : -1;
        }

        @Override
        public int read(byte[] target, int offset, int length) {
            if (position == bytes.length) {
                return -1;
            }
            int count = Math.min(Math.min(length, MAX_READ_SIZE), bytes.length - position);
            System.arraycopy(bytes, position, target, offset, count);
            position += count;
            return count;
        }
    }


    private static class TesterServletOutputStream extends ServletOutputStream {

        private final ByteArrayOutputStream output = new ByteArrayOutputStream();

        @Override
        public void write(int value) {
            output.write(value);
        }

        @Override
        public void write(byte[] bytes, int offset, int length) {
            output.write(bytes, offset, length);
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setWriteListener(WriteListener writeListener) {
            // NO-OP
        }

        private int size() {
            return output.size();
        }

        private byte[] toByteArray() {
            return output.toByteArray();
        }
    }
}
