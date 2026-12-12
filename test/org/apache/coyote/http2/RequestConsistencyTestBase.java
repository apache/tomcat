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
package org.apache.coyote.http2;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatLifecycle;
import org.apache.catalina.startup.TomcatScope;

/**
 * Sends the same requests over HTTP/1.1 and HTTP/2 and checks that the application sees the same request through the
 * Servlet API. Each test compares everything the application can see with the expected result so a field that one
 * protocol adds, drops or changes is reported. Each sub-class sends the requests with one protocol.
 */
@TomcatLifecycle(TomcatScope.PER_CLASS)
public abstract class RequestConsistencyTestBase extends Http2TestBase {

    /**
     * Returned by {@link #send(TestRequest)} when the request is rejected with a 400 response or a stream error.
     */
    protected static final String REJECTED = "rejected";

    /**
     * Returned by {@link #send(TestRequest)} when the request causes a connection error.
     */
    protected static final String CONNECTION_ERROR = "connection error";

    /**
     * The last line written by the echo servlet.
     */
    protected static final String END = "--end--";

    /**
     * Added by {@link #send(TestRequest)} when a 100 response was received before the final response.
     */
    protected static final String CONTINUE = "interim=100";


    /**
     * Sends the request.
     *
     * @param request The request to send
     *
     * @return The output of the echo servlet (preceded by {@link #CONTINUE} if a 100 response was received),
     *             {@link #REJECTED}, {@link #CONNECTION_ERROR} or {@code status=<code>} for any other status
     *
     * @throws Exception If the request cannot be sent or the response cannot be read
     */
    protected abstract String send(TestRequest request) throws Exception;


    @Override
    protected void configureCommon() throws Exception {
        super.configureCommon();
        Assert.assertTrue(getTomcatInstance().getConnector().setProperty("allowedTrailerHeaders", "x-t-trailer"));
    }


    @Override
    protected void configureWebApplication() {
        Context ctxt = getProgrammaticRootContext();
        // Used by the HTTP/2 upgrade request
        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");
        Tomcat.addServlet(ctxt, "echo", new EchoServlet());
        ctxt.addServletMapping("/echo/*", "echo");
    }


    @Test
    public void testGet() throws Exception {
        TestRequest request = new TestRequest("GET", "/echo/path");
        assertEcho(request);
    }


    @Test
    public void testAbsoluteForm() throws Exception {
        TestRequest request = new TestRequest("GET", "/echo/path").absoluteForm();
        assertEcho(request);
    }


    @Test
    public void testHostWithoutPort() throws Exception {
        TestRequest request = new TestRequest("GET", "/echo/path").host("localhost");
        assertEcho(request, "serverPort=" + (isCommonTls() ? 443 : 80));
    }


    @Test
    public void testQueryString() throws Exception {
        TestRequest request = new TestRequest("GET", "/echo/path?a=1&b=2&a=3");
        assertEcho(request, "query=a=1&b=2&a=3", "param.a=<1><3>", "param.b=<2>");
    }


    @Test
    public void testQueryStringDecoding() throws Exception {
        TestRequest request = new TestRequest("GET", "/echo/path?q=a%2Bb+c&e=");
        assertEcho(request, "query=q=a%2Bb+c&e=", "param.e=<>", "param.q=<a+b c>");
    }


    @Test
    public void testQueryInvalidCharacter() throws Exception {
        assertRejected(new TestRequest("GET", "/echo/path?b=|"));
    }


    @Test
    public void testPercentEncodedPath() throws Exception {
        TestRequest request = new TestRequest("GET", "/echo/a%20b/%C3%A9");
        assertEcho(request, "uri=/echo/a%20b/%C3%A9", "pathInfo=/a b/\u00e9");
    }


    @Test
    public void testPathParameter() throws Exception {
        TestRequest request = new TestRequest("GET", "/echo/a;x=1/b");
        assertEcho(request, "uri=/echo/a;x=1/b", "pathInfo=/a/b");
    }


    @Test
    public void testPathNormalization() throws Exception {
        TestRequest request = new TestRequest("GET", "/echo/a/../b/./c");
        assertEcho(request, "uri=/echo/a/../b/./c", "pathInfo=/b/c");
    }


    @Test
    public void testPathEncodedSolidus() throws Exception {
        assertRejected(new TestRequest("GET", "/echo/a%2Fb"));
    }


    @Test
    public void testPathEncodedNull() throws Exception {
        assertRejected(new TestRequest("GET", "/echo/a%00b"));
    }


    @Test
    public void testPathInvalidCharacter() throws Exception {
        assertRejected(new TestRequest("GET", "/echo/a{b"));
    }


    @Test
    public void testPathFragment() throws Exception {
        assertRejected(new TestRequest("GET", "/echo/a#b"));
    }


    @Test
    public void testPathTraversal() throws Exception {
        assertRejected(new TestRequest("GET", "/../echo/path"));
    }


    @Test
    public void testExtensionMethod() throws Exception {
        TestRequest request = new TestRequest("FOO", "/echo/path");
        assertEcho(request);
    }


    @Test
    public void testRepeatedHeader() throws Exception {
        TestRequest request = new TestRequest("GET", "/echo/path").header("x-t-a", "1").header("x-t-a", "2");
        assertEcho(request, "header.x-t-a=<1><2> first=<1>");
    }


    @Test
    public void testRepeatedHeaderSeparated() throws Exception {
        TestRequest request = new TestRequest("GET", "/echo/path").header("x-t-a", "1").header("x-t-b", "2")
                .header("x-t-a", "3");
        assertEcho(request, "header.x-t-a=<1><3> first=<1>", "header.x-t-b=<2> first=<2>");
    }


    @Test
    public void testHeaderValueWithComma() throws Exception {
        TestRequest request = new TestRequest("GET", "/echo/path").header("x-t-list", "a, b");
        assertEcho(request, "header.x-t-list=<a, b> first=<a, b>");
    }


    @Test
    public void testEmptyHeaderValue() throws Exception {
        TestRequest request = new TestRequest("GET", "/echo/path").header("x-t-empty", "");
        assertEcho(request, "header.x-t-empty=<> first=<>");
    }


    @Test
    public void testHeaderValueObsText() throws Exception {
        TestRequest request = new TestRequest("GET", "/echo/path").header("x-t-latin", "caf\u00e9");
        assertEcho(request, "header.x-t-latin=<caf\u00e9> first=<caf\u00e9>");
    }


    @Test
    public void testHeaderValueControlCharacter() throws Exception {
        assertRejected(new TestRequest("GET", "/echo/path").header("x-t-ctl", "a\u0001b"));
    }


    @Test
    public void testHeaderNameInvalid() throws Exception {
        assertRejected(new TestRequest("GET", "/echo/path").header("x-t-a(b)", "v"));
    }


    @Test
    public void testCookies() throws Exception {
        TestRequest request = new TestRequest("GET", "/echo/path").cookie("a=1").cookie("b=2");
        assertEcho(request, "header.cookie=<a=1; b=2> first=<a=1; b=2>", "cookies=a=1,b=2");
    }


    @Test
    public void testPriority() throws Exception {
        TestRequest request = new TestRequest("GET", "/echo/path").header("priority", "u=1, i");
        assertEcho(request, "header.priority=<u=1, i> first=<u=1, i>");
    }


    @Test
    public void testTe() throws Exception {
        TestRequest request = new TestRequest("GET", "/echo/path").header("te", "trailers");
        assertEcho(request, "header.te=<trailers> first=<trailers>");
    }


    @Test
    public void testPostBody() throws Exception {
        TestRequest request = new TestRequest("POST", "/echo/path").header("content-type", "application/octet-stream")
                .body("hello");
        assertEcho(request, "contentType=application/octet-stream",
                "header.content-type=<application/octet-stream> first=<application/octet-stream>", "contentLength=5",
                "header.content-length=<5> first=<5>", "body=5:hello");
    }


    @Test
    public void testPostEmptyBody() throws Exception {
        TestRequest request = new TestRequest("POST", "/echo/path").body("");
        assertEcho(request, "contentLength=0", "header.content-length=<0> first=<0>");
    }


    @Test
    public void testPostBodyWithoutContentLength() throws Exception {
        TestRequest request = new TestRequest("POST", "/echo/path").body("hello").withoutContentLength();
        assertEcho(request, "body=5:hello");
    }


    @Test
    public void testPostCharacterEncoding() throws Exception {
        TestRequest request = new TestRequest("POST", "/echo/path").header("content-type",
                "text/plain;charset=ISO-8859-1").body("x");
        assertEcho(request, "contentType=text/plain;charset=ISO-8859-1", "characterEncoding=ISO-8859-1",
                "header.content-type=<text/plain;charset=ISO-8859-1> first=<text/plain;charset=ISO-8859-1>",
                "contentLength=1", "header.content-length=<1> first=<1>", "body=1:x");
    }


    @Test
    public void testPostQuotedCharset() throws Exception {
        TestRequest request = new TestRequest("POST", "/echo/path").header("content-type",
                "text/plain; charset=\"UTF-8\"").body("x");
        assertEcho(request, "contentType=text/plain; charset=\"UTF-8\"", "characterEncoding=UTF-8",
                "header.content-type=<text/plain; charset=\"UTF-8\"> first=<text/plain; charset=\"UTF-8\">",
                "contentLength=1", "header.content-length=<1> first=<1>", "body=1:x");
    }


    @Test
    public void testPostFormParameters() throws Exception {
        TestRequest request = new TestRequest("POST", "/echo/path?a=1")
                .header("content-type", "application/x-www-form-urlencoded").body("b=2&a=3");
        assertEcho(request, "query=a=1", "contentType=application/x-www-form-urlencoded",
                "header.content-type=<application/x-www-form-urlencoded> first=<application/x-www-form-urlencoded>",
                "contentLength=7", "header.content-length=<7> first=<7>", "param.a=<1><3>", "param.b=<2>",
                "body=consumed");
    }


    @Test
    public void testPostFormParametersWithoutContentLength() throws Exception {
        TestRequest request = new TestRequest("POST", "/echo/path")
                .header("content-type", "application/x-www-form-urlencoded").body("a=1&b=2").withoutContentLength();
        assertEcho(request, "contentType=application/x-www-form-urlencoded",
                "header.content-type=<application/x-www-form-urlencoded> first=<application/x-www-form-urlencoded>",
                "param.a=<1>", "param.b=<2>", "body=consumed");
    }


    @Test
    public void testPostExpectContinue() throws Exception {
        TestRequest request = new TestRequest("POST", "/echo/path").header("expect", "100-continue").body("hello");
        assertEcho(request, CONTINUE, "header.expect=<100-continue> first=<100-continue>", "contentLength=5",
                "header.content-length=<5> first=<5>", "body=5:hello");
    }


    @Test
    public void testContentLengthInvalid() throws Exception {
        assertRejected(new TestRequest("POST", "/echo/path").header("content-length", "5x"));
    }


    @Test
    public void testContentLengthRepeated() throws Exception {
        TestRequest request = new TestRequest("POST", "/echo/path").header("content-length", "5")
                .header("content-length", "5").body("hello");
        assertRejected(request);
    }


    @Test
    public void testPostTrailers() throws Exception {
        TestRequest request = new TestRequest("POST", "/echo/path").body("hello").trailer("x-t-trailer", "v");
        assertEcho(request, "body=5:hello", "trailer.x-t-trailer=v");
    }


    @Test
    public void testPostTrailersRepeated() throws Exception {
        TestRequest request = new TestRequest("POST", "/echo/path").body("hello").trailer("x-t-trailer", "1")
                .trailer("x-t-trailer", "2");
        assertEcho(request, "body=5:hello", "trailer.x-t-trailer=1,2");
    }


    @Test
    public void testPostTrailersWithCookies() throws Exception {
        TestRequest request = new TestRequest("POST", "/echo/path").cookie("a=1").cookie("b=2").body("hello")
                .trailer("x-t-trailer", "v");
        assertEcho(request, "header.cookie=<a=1; b=2> first=<a=1; b=2>", "cookies=a=1,b=2", "body=5:hello",
                "trailer.x-t-trailer=v");
    }


    @Test
    public void testPostTrailerNotAllowed() throws Exception {
        TestRequest request = new TestRequest("POST", "/echo/path").body("hello").trailer("x-t-other", "v");
        assertEcho(request, "body=5:hello");
    }


    /**
     * Checks the output of the echo servlet against the result of a GET of {@code /echo/path} with no request headers,
     * changed as described by {@link ConsistencyAssert#assertLines(List, List, String...)}.
     */
    private void assertEcho(TestRequest request, String... changes) throws Exception {
        String result = send(request);
        List<String> actual = new ArrayList<>(List.of(result.split("\n")));
        Assert.assertEquals(result, END, actual.remove(actual.size() - 1));
        ConsistencyAssert.assertLines(actual,
                List.of("method=" + request.method, "uri=/echo/path", "servletPath=/echo", "pathInfo=/path",
                        "query=null", "scheme=" + getScheme(), "secure=" + isCommonTls(), "serverName=localhost",
                        "serverPort=" + getPort(), "contentType=null", "contentLength=-1", "characterEncoding=null",
                        "body=0:", "trailersReady=true"),
                changes);
    }


    /**
     * @return The scheme of the requests
     */
    protected String getScheme() {
        return isCommonTls() ? "https" : "http";
    }


    private void assertRejected(TestRequest request) throws Exception {
        Assert.assertEquals(REJECTED, send(request));
    }


    /**
     * A request independent of the protocol used to send it. A body without trailers is sent with a content length
     * unless {@link #withoutContentLength()} is used.
     */
    protected static class TestRequest {
        final String method;
        final String target;
        final List<String[]> headers = new ArrayList<>();
        final List<String> cookies = new ArrayList<>();
        final List<String[]> trailers = new ArrayList<>();
        String host;
        String body;
        boolean noContentLength;
        boolean absoluteForm;

        TestRequest(String method, String target) {
            this.method = method;
            this.target = target;
        }

        /*
         * The host header for HTTP/1.1 and :authority for HTTP/2. The default is localhost and the port.
         */
        TestRequest host(String host) {
            this.host = host;
            return this;
        }

        TestRequest header(String name, String value) {
            headers.add(new String[] { name, value });
            return this;
        }

        TestRequest cookie(String cookie) {
            cookies.add(cookie);
            return this;
        }

        TestRequest trailer(String name, String value) {
            trailers.add(new String[] { name, value });
            return this;
        }

        TestRequest body(String body) {
            this.body = body;
            return this;
        }

        TestRequest withoutContentLength() {
            noContentLength = true;
            return this;
        }

        /*
         * No effect for HTTP/2.
         */
        TestRequest absoluteForm() {
            absoluteForm = true;
            return this;
        }

        boolean hasHeader(String name) {
            for (String[] header : headers) {
                if (header[0].equalsIgnoreCase(name)) {
                    return true;
                }
            }
            return false;
        }

        boolean sendContentLength() {
            return body != null && trailers.isEmpty() && !noContentLength && !hasHeader("content-length");
        }
    }


    /*
     * Reports what the application sees, one item per line.
     */
    private static class EchoServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void service(HttpServletRequest req, HttpServletResponse resp) throws IOException {
            // Read the whole request first so anything that changes when the end of the request arrives is seen
            String body;
            if ("application/x-www-form-urlencoded".equals(req.getContentType())) {
                req.getParameterMap();
                body = "consumed";
            } else {
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                try (InputStream is = req.getInputStream()) {
                    is.transferTo(baos);
                }
                body = baos.size() + ":" + baos.toString(StandardCharsets.ISO_8859_1);
            }

            StringBuilder sb = new StringBuilder();
            line(sb, "method", req.getMethod());
            line(sb, "uri", req.getRequestURI());
            line(sb, "servletPath", req.getServletPath());
            line(sb, "pathInfo", req.getPathInfo());
            line(sb, "query", req.getQueryString());
            line(sb, "scheme", req.getScheme());
            line(sb, "secure", Boolean.toString(req.isSecure()));
            line(sb, "serverName", req.getServerName());
            line(sb, "serverPort", Integer.toString(req.getServerPort()));
            line(sb, "contentType", req.getContentType());
            line(sb, "contentLength", Long.toString(req.getContentLengthLong()));
            line(sb, "characterEncoding", req.getCharacterEncoding());

            Enumeration<String> names = req.getHeaderNames();
            while (names.hasMoreElements()) {
                String name = names.nextElement().toLowerCase(Locale.ENGLISH);
                // Only HTTP/1.1 has these fields. HTTP/2 uses :authority rather than host.
                if ("connection".equals(name) || "transfer-encoding".equals(name) || "host".equals(name)) {
                    continue;
                }
                // Look up with a different case to check that names are case insensitive
                line(sb, "header." + name, values(req.getHeaders(name.toUpperCase(Locale.ENGLISH))) + " first=<" +
                        req.getHeader(name) + ">");
            }

            Cookie[] cookies = req.getCookies();
            if (cookies != null) {
                StringBuilder c = new StringBuilder();
                for (Cookie cookie : cookies) {
                    if (c.length() > 0) {
                        c.append(',');
                    }
                    c.append(cookie.getName()).append('=').append(cookie.getValue());
                }
                line(sb, "cookies", c.toString());
            }

            for (Map.Entry<String,String[]> param : new TreeMap<>(req.getParameterMap()).entrySet()) {
                line(sb, "param." + param.getKey(), values(Collections.enumeration(List.of(param.getValue()))));
            }
            line(sb, "body", body);

            line(sb, "trailersReady", Boolean.toString(req.isTrailerFieldsReady()));
            for (Map.Entry<String,String> trailer : new TreeMap<>(req.getTrailerFields()).entrySet()) {
                line(sb, "trailer." + trailer.getKey(), trailer.getValue());
            }
            sb.append(END);

            byte[] out = sb.toString().getBytes(StandardCharsets.UTF_8);
            resp.setContentType("text/plain");
            resp.setCharacterEncoding("UTF-8");
            resp.setContentLength(out.length);
            resp.getOutputStream().write(out);
        }

        private static String values(Enumeration<String> values) {
            StringBuilder sb = new StringBuilder();
            while (values.hasMoreElements()) {
                sb.append('<').append(values.nextElement()).append('>');
            }
            return sb.toString();
        }

        private static void line(StringBuilder sb, String name, String value) {
            sb.append(name).append('=').append(value).append('\n');
        }
    }
}
