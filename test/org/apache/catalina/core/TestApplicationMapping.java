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
package org.apache.catalina.core;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;

import jakarta.el.ELProcessor;
import jakarta.servlet.AsyncContext;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletMapping;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.MappingMatch;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.Wrapper;
import org.apache.catalina.mapper.MappingData;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.tomcat.util.buf.ByteChunk;

public class TestApplicationMapping extends TomcatBaseTest {

    @Test
    public void testExpressionLanguage() {
        MappingData mappingData = new MappingData();
        mappingData.matchType = MappingMatch.EXACT;
        mappingData.wrapperPath.setString("/foo");
        HttpServletMapping mapping = new ApplicationMapping(mappingData).getHttpServletMapping();

        ELProcessor processor = new ELProcessor();
        processor.defineBean("mapping", mapping);
        Assert.assertEquals("foo", processor.eval("mapping.matchValue"));
        Assert.assertEquals("/foo", processor.eval("mapping.pattern"));
        Assert.assertEquals("", processor.eval("mapping.servletName"));
        Assert.assertEquals(MappingMatch.EXACT, processor.eval("mapping.mappingMatch"));
    }

    @Test
    public void testContextNonRootMappingContextRoot() throws Exception {
        doTestMapping("/dummy", "", "", "", "CONTEXT_ROOT");
    }

    @Test
    public void testContextNonRootMappingDefault() throws Exception {
        doTestMapping("/dummy", "/", "/foo", "", "DEFAULT");
    }

    @Test
    public void testContextNonRootMappingExtension() throws Exception {
        doTestMapping("/dummy", "*.test", "/foo/bar.test", "foo/bar", "EXTENSION");
    }

    @Test
    public void testContextNonRootMappingExact() throws Exception {
        doTestMapping("/dummy", "/foo/bar", "/foo/bar", "foo/bar", "EXACT");
    }

    @Test
    public void testContextNonRootMappingPathNone() throws Exception {
        doTestMapping("/dummy", "/foo/bar/*", "/foo/bar", null, "PATH");
    }

    @Test
    public void testContextNonRootMappingPathSeparatorOnly() throws Exception {
        doTestMapping("/dummy", "/foo/bar/*", "/foo/bar/", "", "PATH");
    }

    @Test
    public void testContextNonRootMappingPath() throws Exception {
        doTestMapping("/dummy", "/foo/bar/*", "/foo/bar/foo2", "foo2", "PATH");
    }

    @Test
    public void testContextRootMappingContextRoot() throws Exception {
        doTestMapping("", "", "", "", "CONTEXT_ROOT");
    }

    @Test
    public void testContextRootMappingDefault() throws Exception {
        doTestMapping("", "/", "/foo", "", "DEFAULT");
    }

    @Test
    public void testContextRootMappingExtension() throws Exception {
        doTestMapping("", "*.test", "/foo/bar.test", "foo/bar", "EXTENSION");
    }

    @Test
    public void testContextRootMappingExact() throws Exception {
        doTestMapping("", "/foo/bar", "/foo/bar", "foo/bar", "EXACT");
    }

    @Test
    public void testContextRootMappingPath() throws Exception {
        doTestMapping("", "/foo/bar/*", "/foo/bar/foo2", "foo2", "PATH");
    }

    @Test
    public void testWelcomeFileDefault() throws Exception {
        doTestMappingWelcomeFile("/", "index.html", "", "DEFAULT");
    }

    @Test
    public void testWelcomeFileExtension() throws Exception {
        doTestMappingWelcomeFile("*.test", "index.test", "index", "EXTENSION");
    }

    @Test
    public void testJspWildCardMappingWelcomeFile() throws Exception {
        Tomcat tomcat = getTomcatInstance();

        // No file system docBase required
        Context ctx = tomcat.addContext("/dummy", null);
        ctx.addWelcomeFile("index.jsp");

        Tomcat.addServlet(ctx, "jsp", new MappingServlet());
        ctx.addServletMapping("/jsp/*", "jsp", true);

        tomcat.start();

        ByteChunk bc = getUrl("http://localhost:" + getPort() + "/dummy/jsp/");
        String body = bc.toString();

        Assert.assertTrue(body, body.contains("MatchValue=[index.jsp]"));
        Assert.assertTrue(body, body.contains("Pattern=[/jsp/*]"));
        Assert.assertTrue(body, body.contains("MatchType=[PATH]"));
        Assert.assertTrue(body, body.contains("ServletPath=[/jsp]"));
        Assert.assertTrue(body, body.contains("PathInfo=[/index.jsp]"));
    }

    @Test
    public void testJspWildCardMapping() throws Exception {
        doTestJspWildCardMapping("/dummy", "/jsp/*", "/jsp/hello.jsp", "hello.jsp");
    }

    @Test
    public void testJspWildCardMappingNested() throws Exception {
        doTestJspWildCardMapping("/dummy", "/jsp/*", "/jsp/a/hello.jsp", "a/hello.jsp");
    }

    @Test
    public void testJspWildCardMappingPathNone() throws Exception {
        doTestJspWildCardMapping("/dummy", "/jsp/*", "/jsp", null);
    }

    @Test
    public void testJspWildCardMappingAll() throws Exception {
        doTestJspWildCardMapping("", "/*", "/hello.jsp", "hello.jsp");
    }

    @Test
    public void testJspWildCardMappingForwardTarget() throws Exception {
        String body = doTestJspWildCardMappingDispatch(new DispatchServlet("/jsp/hello.jsp", false));

        Assert.assertTrue(body, body.contains("MatchValue=[hello.jsp]"));
        Assert.assertTrue(body, body.contains("Pattern=[/jsp/*]"));
        Assert.assertTrue(body, body.contains("MatchType=[PATH]"));
        Assert.assertTrue(body, body.contains("ServletName=[jsp]"));
        Assert.assertTrue(body, body.contains("ServletPath=[/jsp/hello.jsp]"));
        Assert.assertTrue(body, body.contains("PathInfo=[null]"));
    }

    @Test
    public void testJspWildCardMappingIncludeTarget() throws Exception {
        String body = doTestJspWildCardMappingDispatch(new DispatchServlet("/jsp/hello.jsp", true));

        Assert.assertTrue(body, body.contains("IncludeMatchValue=[hello.jsp]"));
        Assert.assertTrue(body, body.contains("IncludePattern=[/jsp/*]"));
        Assert.assertTrue(body, body.contains("IncludeMatchType=[PATH]"));
        Assert.assertTrue(body, body.contains("IncludeServletName=[jsp]"));
        Assert.assertTrue(body, body.contains("IncludeServletPath=[/jsp/hello.jsp]"));
        Assert.assertTrue(body, body.contains("IncludePathInfo=[null]"));
    }

    @Test
    public void testJspWildCardMappingForwardSource() throws Exception {
        String body = doTestJspWildCardMappingSource(new ForwardServlet());

        Assert.assertTrue(body, body.contains("ForwardMatchValue=[hello.jsp]"));
        Assert.assertTrue(body, body.contains("ForwardPattern=[/jsp/*]"));
        Assert.assertTrue(body, body.contains("ForwardMatchType=[PATH]"));
        Assert.assertTrue(body, body.contains("ForwardServletName=[jsp]"));
    }

    @Test
    public void testJspWildCardMappingAsyncSource() throws Exception {
        String body = doTestJspWildCardMappingSource(new AsyncServlet());

        Assert.assertTrue(body, body.contains("AsyncMatchValue=[hello.jsp]"));
        Assert.assertTrue(body, body.contains("AsyncPattern=[/jsp/*]"));
        Assert.assertTrue(body, body.contains("AsyncMatchType=[PATH]"));
        Assert.assertTrue(body, body.contains("AsyncServletName=[jsp]"));
    }

    private void doTestJspWildCardMapping(String contextPath, String mapping, String requestPath, String matchValue)
            throws Exception {
        Tomcat tomcat = getTomcatInstance();

        // No file system docBase required
        Context ctx = tomcat.addContext(contextPath, null);

        // A wildcard mapping for the servlet named jsp is what a jsp-property-group url-pattern creates
        Tomcat.addServlet(ctx, "jsp", new MappingServlet());
        ctx.addServletMapping(mapping, "jsp", true);

        tomcat.start();

        ByteChunk bc = getUrl("http://localhost:" + getPort() + contextPath + requestPath);
        String body = bc.toString();

        Assert.assertTrue(body, body.contains("MatchValue=[" + matchValue + "]"));
        Assert.assertTrue(body, body.contains("Pattern=[" + mapping + "]"));
        Assert.assertTrue(body, body.contains("MatchType=[PATH]"));
        Assert.assertTrue(body, body.contains("ServletName=[jsp]"));
        // The JSP servlet depends on the full path being the servlet path
        Assert.assertTrue(body, body.contains("ServletPath=[" + requestPath + "]"));
        Assert.assertTrue(body, body.contains("PathInfo=[null]"));
    }

    private String doTestJspWildCardMappingDispatch(HttpServlet dispatchServlet) throws Exception {
        Tomcat tomcat = getTomcatInstance();

        // No file system docBase required
        Context ctx = tomcat.addContext("/dummy", null);

        Tomcat.addServlet(ctx, "Dispatch", dispatchServlet);
        ctx.addServletMapping("/dispatch", "Dispatch");
        Tomcat.addServlet(ctx, "jsp", new MappingServlet());
        ctx.addServletMapping("/jsp/*", "jsp", true);

        tomcat.start();

        ByteChunk bc = getUrl("http://localhost:" + getPort() + "/dummy/dispatch");
        return bc.toString();
    }

    private String doTestJspWildCardMappingSource(HttpServlet jspServlet) throws Exception {
        Tomcat tomcat = getTomcatInstance();

        // No file system docBase required
        Context ctx = tomcat.addContext("/dummy", null);

        Wrapper w = Tomcat.addServlet(ctx, "jsp", jspServlet);
        w.setAsyncSupported(true);
        ctx.addServletMapping("/jsp/*", "jsp", true);
        Tomcat.addServlet(ctx, "Mapping", new MappingServlet());
        ctx.addServletMapping("/mapping", "Mapping");

        tomcat.start();

        ByteChunk bc = getUrl("http://localhost:" + getPort() + "/dummy/jsp/hello.jsp");
        return bc.toString();
    }

    private void doTestMappingWelcomeFile(String mapping, String welcomeFile, String matchValue, String matchType)
            throws Exception {
        Tomcat tomcat = getTomcatInstance();

        File docBase = new File(getTemporaryDirectory(), "mapping-welcome");
        Assert.assertTrue(docBase.mkdirs());
        addDeleteOnTearDown(docBase);
        Assert.assertTrue(new File(docBase, welcomeFile).createNewFile());

        Context ctx = tomcat.addContext("/dummy", docBase.getAbsolutePath());
        ctx.addWelcomeFile(welcomeFile);

        Tomcat.addServlet(ctx, "Mapping", new MappingServlet());
        ctx.addServletMapping(mapping, "Mapping");

        tomcat.start();

        // The welcome file is mapped as if it had been requested directly
        ByteChunk bc = getUrl("http://localhost:" + getPort() + "/dummy/");
        String body = bc.toString();

        Assert.assertTrue(body, body.contains("MatchValue=[" + matchValue + "]"));
        Assert.assertTrue(body, body.contains("Pattern=[" + mapping + "]"));
        Assert.assertTrue(body, body.contains("MatchType=[" + matchType + "]"));
        Assert.assertTrue(body, body.contains("ServletName=[Mapping]"));
    }

    private void doTestMapping(String contextPath, String mapping, String requestPath, String matchValue,
            String matchType) throws Exception {
        doTestMappingDirect(contextPath, mapping, requestPath, matchValue, matchType);
        tearDown();
        setUp();
        doTestMappingInclude(contextPath, mapping, requestPath, matchValue, matchType);
        tearDown();
        setUp();
        doTestMappingNamedInclude(contextPath, mapping, requestPath, matchValue, matchType);
        tearDown();
        setUp();
        doTestMappingForward(contextPath, mapping, requestPath, matchValue, matchType);
        tearDown();
        setUp();
        doTestMappingNamedForward(contextPath, mapping, requestPath, matchValue, matchType);
        tearDown();
        setUp();
        doTestMappingAsync(contextPath, mapping, requestPath, matchValue, matchType);
    }

    private void doTestMappingDirect(String contextPath, String mapping, String requestPath, String matchValue,
            String matchType) throws Exception {
        Tomcat tomcat = getTomcatInstance();

        // No file system docBase required
        Context ctx = tomcat.addContext(contextPath, null);

        Tomcat.addServlet(ctx, "Mapping", new MappingServlet());
        ctx.addServletMapping(mapping, "Mapping");

        tomcat.start();

        ByteChunk bc = getUrl("http://localhost:" + getPort() + contextPath + requestPath);
        String body = bc.toString();

        Assert.assertTrue(body, body.contains("MatchValue=[" + matchValue + "]"));
        Assert.assertTrue(body, body.contains("Pattern=[" + mapping + "]"));
        Assert.assertTrue(body, body.contains("MatchType=[" + matchType + "]"));
        Assert.assertTrue(body, body.contains("ServletName=[Mapping]"));
    }

    private void doTestMappingInclude(String contextPath, String mapping, String requestPath, String matchValue,
            String matchType) throws Exception {
        Tomcat tomcat = getTomcatInstance();

        // No file system docBase required
        Context ctx = tomcat.addContext(contextPath, null);

        Tomcat.addServlet(ctx, "Include", new IncludeServlet());
        ctx.addServletMapping(mapping, "Include");
        Tomcat.addServlet(ctx, "Mapping", new MappingServlet());
        ctx.addServletMapping("/mapping", "Mapping");

        tomcat.start();

        ByteChunk bc = getUrl("http://localhost:" + getPort() + contextPath + requestPath);
        String body = bc.toString();

        Assert.assertTrue(body, body.contains("MatchValue=[" + matchValue + "]"));
        Assert.assertTrue(body, body.contains("Pattern=[" + mapping + "]"));
        Assert.assertTrue(body, body.contains("MatchType=[" + matchType + "]"));
        Assert.assertTrue(body, body.contains("ServletName=[Include]"));

        Assert.assertTrue(body, body.contains("IncludeMatchValue=[mapping]"));
        Assert.assertTrue(body, body.contains("IncludePattern=[/mapping]"));
        Assert.assertTrue(body, body.contains("IncludeMatchType=[EXACT]"));
        Assert.assertTrue(body, body.contains("IncludeServletName=[Mapping]"));
    }

    private void doTestMappingNamedInclude(String contextPath, String mapping, String requestPath, String matchValue,
            String matchType) throws Exception {
        Tomcat tomcat = getTomcatInstance();

        // No file system docBase required
        Context ctx = tomcat.addContext(contextPath, null);

        Tomcat.addServlet(ctx, "Include", new NamedIncludeServlet());
        ctx.addServletMapping(mapping, "Include");
        Tomcat.addServlet(ctx, "Mapping", new MappingServlet());
        ctx.addServletMapping("/mapping", "Mapping");

        tomcat.start();

        ByteChunk bc = getUrl("http://localhost:" + getPort() + contextPath + requestPath);
        String body = bc.toString();

        Assert.assertTrue(body, body.contains("MatchValue=[" + matchValue + "]"));
        Assert.assertTrue(body, body.contains("Pattern=[" + mapping + "]"));
        Assert.assertTrue(body, body.contains("MatchType=[" + matchType + "]"));
        Assert.assertTrue(body, body.contains("ServletName=[Include]"));
    }

    private void doTestMappingForward(String contextPath, String mapping, String requestPath, String matchValue,
            String matchType) throws Exception {
        Tomcat tomcat = getTomcatInstance();

        // No file system docBase required
        Context ctx = tomcat.addContext(contextPath, null);

        Tomcat.addServlet(ctx, "Forward", new ForwardServlet());
        ctx.addServletMapping(mapping, "Forward");
        Tomcat.addServlet(ctx, "Mapping", new MappingServlet());
        ctx.addServletMapping("/mapping", "Mapping");

        tomcat.start();

        ByteChunk bc = getUrl("http://localhost:" + getPort() + contextPath + requestPath);
        String body = bc.toString();

        Assert.assertTrue(body, body.contains("MatchValue=[mapping]"));
        Assert.assertTrue(body, body.contains("Pattern=[/mapping]"));
        Assert.assertTrue(body, body.contains("MatchType=[EXACT]"));
        Assert.assertTrue(body, body.contains("ServletName=[Mapping]"));

        Assert.assertTrue(body, body.contains("ForwardMatchValue=[" + matchValue + "]"));
        Assert.assertTrue(body, body.contains("ForwardPattern=[" + mapping + "]"));
        Assert.assertTrue(body, body.contains("ForwardMatchType=[" + matchType + "]"));
        Assert.assertTrue(body, body.contains("ForwardServletName=[Forward]"));
    }

    private void doTestMappingNamedForward(String contextPath, String mapping, String requestPath, String matchValue,
            String matchType) throws Exception {
        Tomcat tomcat = getTomcatInstance();

        // No file system docBase required
        Context ctx = tomcat.addContext(contextPath, null);

        Tomcat.addServlet(ctx, "Forward", new NamedForwardServlet());
        ctx.addServletMapping(mapping, "Forward");
        Tomcat.addServlet(ctx, "Mapping", new MappingServlet());
        ctx.addServletMapping("/mapping", "Mapping");

        tomcat.start();

        ByteChunk bc = getUrl("http://localhost:" + getPort() + contextPath + requestPath);
        String body = bc.toString();

        Assert.assertTrue(body, body.contains("MatchValue=[" + matchValue + "]"));
        Assert.assertTrue(body, body.contains("Pattern=[" + mapping + "]"));
        Assert.assertTrue(body, body.contains("MatchType=[" + matchType + "]"));
        Assert.assertTrue(body, body.contains("ServletName=[Forward]"));
    }

    private void doTestMappingAsync(String contextPath, String mapping, String requestPath, String matchValue,
            String matchType) throws Exception {
        Tomcat tomcat = getTomcatInstance();

        // No file system docBase required
        Context ctx = tomcat.addContext(contextPath, null);

        Wrapper w = Tomcat.addServlet(ctx, "Async", new AsyncServlet());
        w.setAsyncSupported(true);
        ctx.addServletMapping(mapping, "Async");
        Tomcat.addServlet(ctx, "Mapping", new MappingServlet());
        ctx.addServletMapping("/mapping", "Mapping");

        tomcat.start();

        ByteChunk bc = getUrl("http://localhost:" + getPort() + contextPath + requestPath);
        String body = bc.toString();

        Assert.assertTrue(body, body.contains("MatchValue=[mapping]"));
        Assert.assertTrue(body, body.contains("Pattern=[/mapping]"));
        Assert.assertTrue(body, body.contains("MatchType=[EXACT]"));
        Assert.assertTrue(body, body.contains("ServletName=[Mapping]"));

        Assert.assertTrue(body, body.contains("AsyncMatchValue=[" + matchValue + "]"));
        Assert.assertTrue(body, body.contains("AsyncPattern=[" + mapping + "]"));
        Assert.assertTrue(body, body.contains("AsyncMatchType=[" + matchType + "]"));
        Assert.assertTrue(body, body.contains("AsyncServletName=[Async]"));
    }


    @Test
    public void testMappingAsyncAfterForward() throws Exception {
        Tomcat tomcat = getTomcatInstance();

        // No file system docBase required
        Context ctx = tomcat.addContext("", null);

        Wrapper w = Tomcat.addServlet(ctx, "Forward", new AsyncForwardServlet());
        w.setAsyncSupported(true);
        ctx.addServletMapping("/forward", "Forward");
        w = Tomcat.addServlet(ctx, "Async", new AsyncWrappedRequestServlet());
        w.setAsyncSupported(true);
        ctx.addServletMapping("/async", "Async");
        Tomcat.addServlet(ctx, "Mapping", new MappingServlet());
        ctx.addServletMapping("/mapping", "Mapping");

        tomcat.start();

        ByteChunk bc = getUrl("http://localhost:" + getPort() + "/forward");
        String body = bc.toString();

        // The async attributes describe the original request
        Assert.assertTrue(body, body.contains("AsyncMatchValue=[forward]"));
        Assert.assertTrue(body, body.contains("AsyncPattern=[/forward]"));
        Assert.assertTrue(body, body.contains("AsyncServletName=[Forward]"));
    }


    private static class AsyncWrappedRequestServlet extends HttpServlet {
        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            // Use the request as seen by this servlet, which is a wrapper after a forward
            AsyncContext ac = req.startAsync(req, resp);
            ac.dispatch("/mapping");
        }
    }


    private static class AsyncForwardServlet extends HttpServlet {
        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            req.getRequestDispatcher("/async").forward(req, resp);
        }
    }


    private static class DispatchServlet extends HttpServlet {
        private static final long serialVersionUID = 1L;

        private final String path;
        private final boolean include;

        DispatchServlet(String path, boolean include) {
            this.path = path;
            this.include = include;
        }

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            RequestDispatcher rd = req.getRequestDispatcher(path);
            if (include) {
                rd.include(req, resp);
            } else {
                rd.forward(req, resp);
            }
        }
    }


    private static class IncludeServlet extends HttpServlet {
        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            RequestDispatcher rd = req.getRequestDispatcher("/mapping");
            rd.include(req, resp);
        }
    }


    private static class NamedIncludeServlet extends HttpServlet {
        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            RequestDispatcher rd = req.getServletContext().getNamedDispatcher("Mapping");
            rd.include(req, resp);
        }
    }


    private static class NamedForwardServlet extends HttpServlet {
        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            RequestDispatcher rd = req.getServletContext().getNamedDispatcher("Mapping");
            rd.forward(req, resp);
        }
    }


    private static class ForwardServlet extends HttpServlet {
        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            RequestDispatcher rd = req.getRequestDispatcher("/mapping");
            rd.forward(req, resp);
        }
    }


    private static class AsyncServlet extends HttpServlet {
        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            AsyncContext ac = req.startAsync();
            ac.dispatch("/mapping");
        }
    }


    private static class MappingServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            resp.setContentType("text/plain;charset=UTF-8");
            PrintWriter pw = resp.getWriter();
            HttpServletMapping mapping = req.getHttpServletMapping();
            pw.println("MatchValue=[" + mapping.getMatchValue() + "]");
            pw.println("Pattern=[" + mapping.getPattern() + "]");
            pw.println("MatchType=[" + mapping.getMappingMatch() + "]");
            pw.println("ServletName=[" + mapping.getServletName() + "]");
            pw.println("ServletPath=[" + req.getServletPath() + "]");
            pw.println("PathInfo=[" + req.getPathInfo() + "]");
            HttpServletMapping includeMapping =
                    (HttpServletMapping) req.getAttribute(RequestDispatcher.INCLUDE_MAPPING);
            if (includeMapping != null) {
                pw.println("IncludeMatchValue=[" + includeMapping.getMatchValue() + "]");
                pw.println("IncludePattern=[" + includeMapping.getPattern() + "]");
                pw.println("IncludeMatchType=[" + includeMapping.getMappingMatch() + "]");
                pw.println("IncludeServletName=[" + includeMapping.getServletName() + "]");
                pw.println("IncludeServletPath=[" + req.getAttribute(RequestDispatcher.INCLUDE_SERVLET_PATH) + "]");
                pw.println("IncludePathInfo=[" + req.getAttribute(RequestDispatcher.INCLUDE_PATH_INFO) + "]");
            }
            HttpServletMapping forwardMapping =
                    (HttpServletMapping) req.getAttribute(RequestDispatcher.FORWARD_MAPPING);
            if (forwardMapping != null) {
                pw.println("ForwardMatchValue=[" + forwardMapping.getMatchValue() + "]");
                pw.println("ForwardPattern=[" + forwardMapping.getPattern() + "]");
                pw.println("ForwardMatchType=[" + forwardMapping.getMappingMatch() + "]");
                pw.println("ForwardServletName=[" + forwardMapping.getServletName() + "]");
            }
            HttpServletMapping asyncMapping = (HttpServletMapping) req.getAttribute(AsyncContext.ASYNC_MAPPING);
            if (asyncMapping != null) {
                pw.println("AsyncMatchValue=[" + asyncMapping.getMatchValue() + "]");
                pw.println("AsyncPattern=[" + asyncMapping.getPattern() + "]");
                pw.println("AsyncMatchType=[" + asyncMapping.getMappingMatch() + "]");
                pw.println("AsyncServletName=[" + asyncMapping.getServletName() + "]");
            }
        }
    }
}
