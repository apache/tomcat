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
package org.apache.catalina.valves;

import java.io.IOException;
import java.io.Serial;
import java.net.ServerSocket;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.Valve;
import org.apache.catalina.core.StandardHost;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.tomcat.util.buf.ByteChunk;

public class TestProxyErrorReportValve extends TomcatBaseTest {

    private static final String PROXY_VALVE =
            "org.apache.catalina.valves.ProxyErrorReportValve";


    @Test
    public void testRedirectMode() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        StandardHost host = (StandardHost) tomcat.getHost();
        host.setErrorReportValveClass(PROXY_VALVE);

        Context ctx = getProgrammaticRootContext();

        Tomcat.addServlet(ctx, "error", new SendErrorServlet(
                HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Server broke"));
        ctx.addServletMapping("/", "error");

        // Register an error page at the Host's error report valve level
        // so findErrorPage() returns a URL for the redirect
        Tomcat.addServlet(ctx, "errorPage", new ErrorPageServlet());
        ctx.addServletMapping("/error-page", "errorPage");

        tomcat.start();

        ProxyErrorReportValve valve = null;
        Valve[] valves = host.getPipeline().getValves();
        for (Valve valveCandidate : valves) {
            if (PROXY_VALVE.equals(valveCandidate.getClass().getName())) {
                valve = (ProxyErrorReportValve)valveCandidate;
                break;
            }
        }
        Assert.assertNotNull(valve);
        valve.setUseRedirect(true);
        valve.setProperty("errorCode." + HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                "http://localhost:" + getPort() + "/error-page");

        int rc = getUrl("http://localhost:" + getPort(), new ByteChunk(), false);

        Assert.assertEquals(HttpServletResponse.SC_FOUND, rc);
    }

    @Test
    public void testProxyMode() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        StandardHost host = (StandardHost) tomcat.getHost();
        host.setErrorReportValveClass(PROXY_VALVE);

        Context ctx = getProgrammaticRootContext();

        Tomcat.addServlet(ctx, "error", new SendErrorServlet(
                HttpServletResponse.SC_NOT_FOUND, "Not found"));
        ctx.addServletMapping("/", "error");

        Tomcat.addServlet(ctx, "errorPage", new ErrorPageServlet());
        ctx.addServletMapping("/error-page", "errorPage");

        tomcat.start();

        ProxyErrorReportValve valve = null;
        Valve[] valves = host.getPipeline().getValves();
        for (Valve valveCandidate : valves) {
            if (PROXY_VALVE.equals(valveCandidate.getClass().getName())) {
                valve = (ProxyErrorReportValve)valveCandidate;
                break;
            }
        }
        Assert.assertNotNull(valve);
        valve.setUseRedirect(false);
        valve.setProperty("errorCode." + HttpServletResponse.SC_NOT_FOUND,
                "http://localhost:" + getPort() + "/error-page");

        ByteChunk res = new ByteChunk();
        int rc = getUrl("http://localhost:" + getPort(), res, null);

        Assert.assertEquals(HttpServletResponse.SC_NOT_FOUND, rc);
        Assert.assertTrue(res.toString().contains("ERROR_PAGE_OK"));
    }


    @Test
    public void testProxyModeAfterWriterUsed() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        StandardHost host = (StandardHost) tomcat.getHost();
        host.setErrorReportValveClass(PROXY_VALVE);

        Context ctx = getProgrammaticRootContext();

        Tomcat.addServlet(ctx, "error", new WriteThenErrorServlet());
        ctx.addServletMapping("/", "error");

        Tomcat.addServlet(ctx, "errorPage", new ErrorPageServlet());
        ctx.addServletMapping("/error-page", "errorPage");

        tomcat.start();

        ProxyErrorReportValve valve = null;
        Valve[] valves = host.getPipeline().getValves();
        for (Valve valveCandidate : valves) {
            if (PROXY_VALVE.equals(valveCandidate.getClass().getName())) {
                valve = (ProxyErrorReportValve) valveCandidate;
                break;
            }
        }
        Assert.assertNotNull(valve);
        valve.setUseRedirect(false);
        valve.setProperty("errorCode." + HttpServletResponse.SC_NOT_FOUND,
                "http://localhost:" + getPort() + "/error-page");

        ByteChunk res = new ByteChunk();
        int rc = getUrl("http://localhost:" + getPort(), res, null);

        Assert.assertEquals(HttpServletResponse.SC_NOT_FOUND, rc);
        Assert.assertTrue(res.toString().contains("ERROR_PAGE_OK"));
    }


    @Test
    public void testRedirectModeAfterContentLengthSet() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        StandardHost host = (StandardHost) tomcat.getHost();
        host.setErrorReportValveClass(PROXY_VALVE);

        Context ctx = getProgrammaticRootContext();

        Tomcat.addServlet(ctx, "error", new ContentLengthThenErrorServlet());
        ctx.addServletMapping("/", "error");

        tomcat.start();

        ProxyErrorReportValve valve = null;
        for (Valve valveCandidate : host.getPipeline().getValves()) {
            if (valveCandidate instanceof ProxyErrorReportValve) {
                valve = (ProxyErrorReportValve) valveCandidate;
                break;
            }
        }
        Assert.assertNotNull(valve);
        valve.setUseRedirect(true);
        valve.setProperty("errorCode." + HttpServletResponse.SC_NOT_FOUND,
                "http://localhost:" + getPort() + "/error-page");

        ByteChunk res = new ByteChunk();
        Map<String, List<String>> resHead = new HashMap<>();
        int rc = methodUrl("http://localhost:" + getPort(), res,
                DEFAULT_CLIENT_TIMEOUT_MS, null, resHead, "GET", false);

        Assert.assertEquals(HttpServletResponse.SC_FOUND, rc);
        List<String> contentLength = resHead.get("Content-Length");
        Assert.assertTrue(contentLength == null || !contentLength.contains("10"));
    }


    @Test
    public void testNoErrorPageFallsBackToSuper() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        ((StandardHost) tomcat.getHost()).setErrorReportValveClass(PROXY_VALVE);

        Context ctx = getProgrammaticRootContext();

        Tomcat.addServlet(ctx, "error", new SendErrorServlet(
                HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "No page configured"));
        ctx.addServletMapping("/", "error");

        tomcat.start();

        ByteChunk res = new ByteChunk();
        int rc = getUrl("http://localhost:" + getPort(), res, null);

        Assert.assertEquals(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, rc);

        String body = res.toString();
        Assert.assertNotNull(body);
        Assert.assertTrue("Should contain HTML error report",
                body.contains("html") &&
                    body.contains(String.valueOf(HttpServletResponse.SC_INTERNAL_SERVER_ERROR)));
    }


    @Test
    public void testStatusBelow400Ignored() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        ((StandardHost) tomcat.getHost()).setErrorReportValveClass(PROXY_VALVE);

        Context ctx = getProgrammaticRootContext();

        Tomcat.addServlet(ctx, "hello", new HelloWorldServlet());
        ctx.addServletMapping("/", "hello");

        tomcat.start();

        ByteChunk res = new ByteChunk();
        int rc = getUrl("http://localhost:" + getPort(), res, null);

        Assert.assertEquals(HttpServletResponse.SC_OK, rc);
        Assert.assertEquals(HelloWorldServlet.RESPONSE_TEXT, res.toString());
    }


    @Test
    public void testStatusNotFound() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        ((StandardHost) tomcat.getHost()).setErrorReportValveClass(PROXY_VALVE);

        Context ctx = getProgrammaticRootContext();

        Tomcat.addServlet(ctx, "notFound", new SendErrorServlet(
                HttpServletResponse.SC_NOT_FOUND, "Resource not found"));
        ctx.addServletMapping("/", "notFound");

        tomcat.start();

        ByteChunk res = new ByteChunk();
        int rc = getUrl("http://localhost:" + getPort(), res, null);

        Assert.assertEquals(HttpServletResponse.SC_NOT_FOUND, rc);

        String body = res.toString();
        Assert.assertNotNull(body);
        Assert.assertTrue("Should contain error report",
                body.contains(String.valueOf(HttpServletResponse.SC_NOT_FOUND)));
    }


    @Test
    public void testGetSetProperties() {
        ProxyErrorReportValve valve = new ProxyErrorReportValve();

        Assert.assertFalse(valve.getUseRedirect());
        Assert.assertFalse(valve.getUsePropertiesFile());

        valve.setUseRedirect(true);
        Assert.assertTrue(valve.getUseRedirect());

        valve.setUsePropertiesFile(true);
        Assert.assertTrue(valve.getUsePropertiesFile());
    }


    @Test
    public void testMessageInErrorReport() throws Exception {
        final String customErrorMessage = "Custom error message";
        Tomcat tomcat = getTomcatInstance();
        ((StandardHost) tomcat.getHost()).setErrorReportValveClass(PROXY_VALVE);

        Context ctx = getProgrammaticRootContext();

        Tomcat.addServlet(ctx, "error", new SendErrorServlet(
                HttpServletResponse.SC_INTERNAL_SERVER_ERROR, customErrorMessage));
        ctx.addServletMapping("/", "error");

        tomcat.start();

        ByteChunk res = new ByteChunk();
        int rc = getUrl("http://localhost:" + getPort(), res, null);

        Assert.assertEquals(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, rc);

        String body = res.toString();
        Assert.assertNotNull(body);
        // Falls back to super.report() which includes the message
        Assert.assertTrue(body.contains(customErrorMessage));
    }


    @Test
    public void testExceptionErrorReport() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        ((StandardHost) tomcat.getHost()).setErrorReportValveClass(PROXY_VALVE);

        Context ctx = getProgrammaticRootContext();

        Tomcat.addServlet(ctx, "exception", new ExceptionServlet());
        ctx.addServletMapping("/", "exception");

        tomcat.start();

        ByteChunk res = new ByteChunk();
        int rc = getUrl("http://localhost:" + getPort(), res, null);

        Assert.assertEquals(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, rc);

        String body = res.toString();
        Assert.assertNotNull(body);
        Assert.assertTrue(body.contains("RuntimeException"));
    }


    @Test
    public void testRedirectShowReportFalse() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        StandardHost host = (StandardHost) tomcat.getHost();
        host.setErrorReportValveClass(PROXY_VALVE);

        Context ctx = getProgrammaticRootContext();

        Tomcat.addServlet(ctx, "sendError", new SendErrorServlet(
                HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Server broke"));
        ctx.addServletMapping("/", "sendError");

        Tomcat.addServlet(ctx, "errorPage", new ErrorPageServlet());
        ctx.addServletMapping("/error-page", "errorPage");

        tomcat.start();

        ProxyErrorReportValve proxyErrorReportValve = null;
        for (Valve valve : host.getPipeline().getValves()) {
            if (valve instanceof ProxyErrorReportValve) {
                proxyErrorReportValve = (ProxyErrorReportValve) valve;
                break;
            }
        }
        Assert.assertNotNull(proxyErrorReportValve);
        proxyErrorReportValve.setUseRedirect(true);
        proxyErrorReportValve.setShowReport(false);
        proxyErrorReportValve.setProperty("errorCode." + HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                "http://localhost:" + getPort() + "/error-page");

        ByteChunk res = new ByteChunk();
        Map<String, List<String>> resHead = new HashMap<>();
        int rc = methodUrl("http://localhost:" + getPort(), res,
                DEFAULT_CLIENT_TIMEOUT_MS, null, resHead, "GET", false);

        Assert.assertEquals(HttpServletResponse.SC_FOUND, rc);

        List<String> locationHeader = resHead.get("Location");
        Assert.assertNotNull(locationHeader);
        String location = locationHeader.getFirst();

        Assert.assertTrue(location.contains("statusCode="));
        Assert.assertTrue(location.contains("statusReason="));
        Assert.assertFalse(location.contains("message="));
        Assert.assertFalse(location.contains("throwable="));
        Assert.assertFalse(location.contains("statusDescription="));
    }


    @Test
    public void testNoErrorPageShowReportFalse() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        StandardHost host = (StandardHost) tomcat.getHost();
        host.setErrorReportValveClass(PROXY_VALVE);

        Context ctx = getProgrammaticRootContext();

        Tomcat.addServlet(ctx, "sendError", new SendErrorServlet(
                HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Server broke"));
        ctx.addServletMapping("/", "sendError");

        tomcat.start();

        ProxyErrorReportValve proxyErrorReportValve = null;
        for (Valve valve : host.getPipeline().getValves()) {
            if (valve instanceof ProxyErrorReportValve) {
                proxyErrorReportValve = (ProxyErrorReportValve) valve;
                break;
            }
        }
        Assert.assertNotNull(proxyErrorReportValve);
        proxyErrorReportValve.setShowReport(false);

        ByteChunk res = new ByteChunk();
        int rc = getUrl("http://localhost:" + getPort(), res, null);

        Assert.assertEquals(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, rc);

        String body = res.toString();
        Assert.assertNotNull(body);
        Assert.assertFalse(body.contains("Server broke"));
    }


    @Test
    public void testProxyModeRelativeLocationFallsBackToSuper() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        StandardHost host = (StandardHost) tomcat.getHost();
        host.setErrorReportValveClass(PROXY_VALVE);

        Context ctx = getProgrammaticRootContext();

        Tomcat.addServlet(ctx, "error", new SendErrorServlet(
                HttpServletResponse.SC_NOT_FOUND, "Not found"));
        ctx.addServletMapping("/", "error");

        tomcat.start();

        ProxyErrorReportValve valve = null;
        Valve[] valves = host.getPipeline().getValves();
        for (Valve valveCandidate : valves) {
            if (PROXY_VALVE.equals(valveCandidate.getClass().getName())) {
                valve = (ProxyErrorReportValve)valveCandidate;
                break;
            }
        }
        Assert.assertNotNull(valve);
        valve.setUseRedirect(false);
        // Relative locations cannot be proxied. The default error report must
        // be produced rather than an empty response.
        valve.setProperty("errorCode." + HttpServletResponse.SC_NOT_FOUND, "/error-page");

        ByteChunk res = new ByteChunk();
        int rc = getUrl("http://localhost:" + getPort(), res, null);

        Assert.assertEquals(HttpServletResponse.SC_NOT_FOUND, rc);

        String body = res.toString();
        Assert.assertNotNull("Response body should not be empty", body);
        Assert.assertTrue("Should contain HTML error report",
                body.contains("html") &&
                    body.contains(String.valueOf(HttpServletResponse.SC_NOT_FOUND)));
    }


    @Test
    public void testProxyModeUnreachableTargetFallsBackToSuper() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        StandardHost host = (StandardHost) tomcat.getHost();
        host.setErrorReportValveClass(PROXY_VALVE);

        Context ctx = getProgrammaticRootContext();

        Tomcat.addServlet(ctx, "error", new SendErrorServlet(
                HttpServletResponse.SC_NOT_FOUND, "Not found"));
        ctx.addServletMapping("/", "error");

        // Find a port that is not in use
        int deadPort;
        try (ServerSocket listener = new ServerSocket(0)) {
            deadPort = listener.getLocalPort();
        }

        tomcat.start();

        ProxyErrorReportValve valve = null;
        Valve[] valves = host.getPipeline().getValves();
        for (Valve valveCandidate : valves) {
            if (PROXY_VALVE.equals(valveCandidate.getClass().getName())) {
                valve = (ProxyErrorReportValve)valveCandidate;
                break;
            }
        }
        Assert.assertNotNull(valve);
        valve.setUseRedirect(false);
        // An unreachable proxy target must not result in an empty response.
        valve.setProperty("errorCode." + HttpServletResponse.SC_NOT_FOUND,
                "http://localhost:" + deadPort + "/error-page");

        ByteChunk res = new ByteChunk();
        int rc = getUrl("http://localhost:" + getPort(), res, null);

        Assert.assertEquals(HttpServletResponse.SC_NOT_FOUND, rc);

        String body = res.toString();
        Assert.assertNotNull("Response body should not be empty", body);
        Assert.assertTrue("Should contain HTML error report",
                body.contains("html") &&
                    body.contains(String.valueOf(HttpServletResponse.SC_NOT_FOUND)));
    }


    @Test
    public void testProxyModeUnsupportedProtocolFallsBackToSuper() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        StandardHost host = (StandardHost) tomcat.getHost();
        host.setErrorReportValveClass(PROXY_VALVE);

        Context ctx = getProgrammaticRootContext();

        Tomcat.addServlet(ctx, "error", new SendErrorServlet(
                HttpServletResponse.SC_NOT_FOUND, "Not found"));
        ctx.addServletMapping("/", "error");

        tomcat.start();

        ProxyErrorReportValve valve = null;
        Valve[] valves = host.getPipeline().getValves();
        for (Valve valveCandidate : valves) {
            if (PROXY_VALVE.equals(valveCandidate.getClass().getName())) {
                valve = (ProxyErrorReportValve)valveCandidate;
                break;
            }
        }
        Assert.assertNotNull(valve);
        valve.setUseRedirect(false);
        // Only http and https URLs can be proxied. The default error report
        // must be produced rather than an empty response.
        valve.setProperty("errorCode." + HttpServletResponse.SC_NOT_FOUND,
                "file:///tmp/does-not-exist");

        ByteChunk res = new ByteChunk();
        int rc = getUrl("http://localhost:" + getPort(), res, null);

        Assert.assertEquals(HttpServletResponse.SC_NOT_FOUND, rc);

        String body = res.toString();
        Assert.assertNotNull("Response body should not be empty", body);
        Assert.assertTrue("Should contain HTML error report",
                body.contains("html") &&
                    body.contains(String.valueOf(HttpServletResponse.SC_NOT_FOUND)));
    }


    @Test
    public void testProxyModeTargetErrorStatusFallsBackToSuper() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        StandardHost host = (StandardHost) tomcat.getHost();
        host.setErrorReportValveClass(PROXY_VALVE);

        Context ctx = getProgrammaticRootContext();

        Tomcat.addServlet(ctx, "error", new SendErrorServlet(
                HttpServletResponse.SC_NOT_FOUND, "Not found"));
        ctx.addServletMapping("/", "error");

        // The proxy target itself responds with an error status
        Tomcat.addServlet(ctx, "failingErrorPage", new SendErrorServlet(
                HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Target broke"));
        ctx.addServletMapping("/error-page", "failingErrorPage");

        tomcat.start();

        ProxyErrorReportValve valve = null;
        Valve[] valves = host.getPipeline().getValves();
        for (Valve valveCandidate : valves) {
            if (PROXY_VALVE.equals(valveCandidate.getClass().getName())) {
                valve = (ProxyErrorReportValve)valveCandidate;
                break;
            }
        }
        Assert.assertNotNull(valve);
        valve.setUseRedirect(false);
        valve.setProperty("errorCode." + HttpServletResponse.SC_NOT_FOUND,
                "http://localhost:" + getPort() + "/error-page");

        ByteChunk res = new ByteChunk();
        int rc = getUrl("http://localhost:" + getPort(), res, null);

        Assert.assertEquals(HttpServletResponse.SC_NOT_FOUND, rc);

        // A target that responds with an error status cannot be proxied. The
        // default error report must not be corrupted by target metadata.
        String body = res.toString();
        Assert.assertNotNull("Response body should not be empty", body);
        Assert.assertTrue("Should contain HTML error report",
                body.contains("html") &&
                    body.contains(String.valueOf(HttpServletResponse.SC_NOT_FOUND)));
    }


    @Test
    public void testMissingPropertiesBundleFallsBackToSuper() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        ((StandardHost) tomcat.getHost()).setErrorReportValveClass(PROXY_VALVE);

        Context ctx = getProgrammaticRootContext();

        Tomcat.addServlet(ctx, "error", new SendErrorServlet(
                HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Server broke"));
        ctx.addServletMapping("/", "error");

        tomcat.start();

        ProxyErrorReportValve valve = null;
        Valve[] valves = tomcat.getHost().getPipeline().getValves();
        for (Valve valveCandidate : valves) {
            if (PROXY_VALVE.equals(valveCandidate.getClass().getName())) {
                valve = (ProxyErrorReportValve)valveCandidate;
                break;
            }
        }
        Assert.assertNotNull(valve);
        // No ProxyErrorReportValve.properties bundle is available on the
        // test class path. The default error report must be produced rather
        // than an empty response.
        valve.setUsePropertiesFile(true);

        ByteChunk res = new ByteChunk();
        int rc = getUrl("http://localhost:" + getPort(), res, null);

        Assert.assertEquals(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, rc);

        String body = res.toString();
        Assert.assertNotNull("Response body should not be empty", body);
        Assert.assertTrue("Should contain HTML error report",
                body.contains("html") &&
                    body.contains(String.valueOf(HttpServletResponse.SC_INTERNAL_SERVER_ERROR)));
    }


    private static final class SendErrorServlet extends HttpServlet {

        @Serial
        private static final long serialVersionUID = 1L;

        private final int statusCode;
        private final String message;

        private SendErrorServlet(int statusCode, String message) {
            this.statusCode = statusCode;
            this.message = message;
        }

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp)
                throws IOException {
            resp.sendError(statusCode, message);
        }
    }

    private static final class WriteThenErrorServlet extends HttpServlet {

        @Serial
        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
            resp.getWriter().write("Partial");
            resp.sendError(HttpServletResponse.SC_NOT_FOUND);
        }
    }

    private static final class ContentLengthThenErrorServlet extends HttpServlet {

        @Serial
        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
            resp.setContentLengthLong(10);
            resp.sendError(HttpServletResponse.SC_NOT_FOUND);
        }
    }

    private static final class ErrorPageServlet extends HttpServlet {

        @Serial
        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp)
                throws IOException {
            resp.getWriter().print("ERROR_PAGE_OK");
        }
    }


    private static final class ExceptionServlet extends HttpServlet {

        @Serial
        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) {
            throw new RuntimeException("Test exception");
        }
    }
}
