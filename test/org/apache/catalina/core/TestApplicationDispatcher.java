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

import java.io.IOException;
import java.io.PrintWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import jakarta.servlet.GenericServlet;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.ServletResponseWrapper;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.tomcat.util.buf.ByteChunk;
import org.apache.tomcat.util.descriptor.web.ErrorPage;
import org.apache.tomcat.util.http.Method;


public class TestApplicationDispatcher extends TomcatBaseTest {

    private static final int PLAIN = 0;
    private static final int WRAPPED = 1;
    private static final int NON_HTTP = 2;

    @Test
    public void testDispatchErrorToServlet() throws Exception {
        Tomcat tomcat = getTomcatInstance();

        // No file system docBase required
        Context ctx = getProgrammaticRootContext();

        Tomcat.addServlet(ctx, "errorTrigger", new ErrorTriggerServlet());
        ctx.addServletMapping("/trigger", "errorTrigger");

        Tomcat.addServlet(ctx, "errorHandling", new ErrorHandlingServlet());
        ctx.addServletMapping("/error", "errorHandling");

        ErrorPage ep = new ErrorPage();
        ep.setExceptionType(Throwable.class.getName());
        ep.setLocation("/error");
        ctx.addErrorPage(ep);

        tomcat.start();

        ByteChunk response = new ByteChunk();
        int rc = postUrl(new byte[0], "http://localhost:" + getPort() + "/trigger", response, null);

        Assert.assertEquals(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, rc);
        Assert.assertEquals("OK", response.toString());
    }


    @Test
    public void testDispatchErrorToJspWithErrorPage() throws Exception {
        getTomcatInstanceTestWebapp(false, true);

        ByteChunk response = new ByteChunk();
        int rc = postUrl(new byte[0], "http://localhost:" + getPort() + "/test/dispatch/trigger-with-error-page.jsp",
                response, null);

        Assert.assertEquals(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, rc);
        Assert.assertEquals("OK", response.toString().strip());
    }


    @Test
    public void testDispatchErrorToJspWithoutErrorPage() throws Exception {
        Tomcat tomcat = getTomcatInstanceTestWebapp(false, false);
        Context ctx = (Context) tomcat.getHost().findChildren()[0];

        Tomcat.addServlet(ctx, "errorHandling", new ErrorHandlingServlet());
        ctx.addServletMapping("/error", "errorHandling");

        ErrorPage ep = new ErrorPage();
        ep.setExceptionType(Throwable.class.getName());
        ep.setLocation("/error");
        ctx.addErrorPage(ep);

        tomcat.start();

        ByteChunk response = new ByteChunk();
        int rc = postUrl(new byte[0], "http://localhost:" + getPort() + "/test/dispatch/trigger-without-error-page.jsp",
                response, null);

        Assert.assertEquals(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, rc);
        Assert.assertEquals("OK", response.toString().strip());
    }


    @Test
    public void testIncludeCannotChangeCharacterEncoding() throws Exception {
        doTestIncludeCannotChangeCharacterEncoding("/includer");
    }


    @Test
    public void testIncludeWithPlainWrapperCannotChangeCharacterEncoding() throws Exception {
        doTestIncludeCannotChangeCharacterEncoding("/includer-wrapped");
    }


    @Test
    public void testIncludeWithNonHttpResponseCannotChangeCharacterEncoding() throws Exception {
        doTestIncludeCannotChangeCharacterEncoding("/includer-non-http");
    }


    private void doTestIncludeCannotChangeCharacterEncoding(String path) throws Exception {
        Tomcat tomcat = getTomcatInstance();

        Context ctx = getProgrammaticRootContext();

        Tomcat.addServlet(ctx, "includer", new IncluderServlet(PLAIN));
        ctx.addServletMapping("/includer", "includer");
        Tomcat.addServlet(ctx, "includer-wrapped", new IncluderServlet(WRAPPED));
        ctx.addServletMapping("/includer-wrapped", "includer-wrapped");
        Tomcat.addServlet(ctx, "includer-non-http", new IncluderServlet(NON_HTTP));
        ctx.addServletMapping("/includer-non-http", "includer-non-http");
        Tomcat.addServlet(ctx, "included", new EncodingChangingServlet());
        ctx.addServletMapping("/included", "included");

        tomcat.start();

        ByteChunk response = new ByteChunk();
        response.setCharset(StandardCharsets.UTF_8);
        Map<String,List<String>> headers = new HashMap<>();
        int rc = getUrl("http://localhost:" + getPort() + path, response, headers);

        Assert.assertEquals(HttpServletResponse.SC_OK, rc);
        Assert.assertEquals("text/plain;charset=UTF-8", headers.get("Content-Type").get(0));
        Assert.assertEquals("\u20ac", response.toString());
    }


    private static class IncluderServlet extends HttpServlet {
        private static final long serialVersionUID = 1L;

        private final int mode;

        IncluderServlet(int mode) {
            this.mode = mode;
        }

        @Override
        protected void service(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            resp.setContentType("text/plain;charset=UTF-8");
            ServletResponse target = resp;
            if (mode == WRAPPED) {
                target = new ServletResponseWrapper(resp);
            } else if (mode == NON_HTTP) {
                // A response that is not an HttpServletResponse is wrapped in an ApplicationResponse
                target = (ServletResponse) Proxy.newProxyInstance(ServletResponse.class.getClassLoader(),
                        new Class<?>[] { ServletResponse.class }, (proxy, method, args) -> {
                            try {
                                return method.invoke(resp, args);
                            } catch (InvocationTargetException e) {
                                throw e.getCause();
                            }
                        });
            }
            req.getRequestDispatcher("/included").include(req, target);
            resp.getWriter().print("\u20ac");
        }
    }


    private static class EncodingChangingServlet extends GenericServlet {
        private static final long serialVersionUID = 1L;

        @Override
        public void service(ServletRequest req, ServletResponse resp) throws ServletException, IOException {
            resp.setCharacterEncoding("ISO-8859-1");
            resp.setCharacterEncoding(StandardCharsets.ISO_8859_1);
        }
    }


    private static class ErrorTriggerServlet extends HttpServlet {
        private static final long serialVersionUID = 1L;

        @Override
        protected void service(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            throw new RuntimeException("Forced failure");
        }
    }


    private static class ErrorHandlingServlet extends HttpServlet {
        private static final long serialVersionUID = 1L;

        @Override
        protected void service(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            resp.setContentType("text/plain");
            resp.setCharacterEncoding(StandardCharsets.UTF_8);
            PrintWriter pw = resp.getWriter();

            if (Method.POST.equals(req.getAttribute(RequestDispatcher.ERROR_METHOD)) && Method.GET.equals(req.getMethod())) {
                pw.print("OK");
            } else {
                pw.print("FAIL");
            }
        }
    }
}
