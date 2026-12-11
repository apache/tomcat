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
package org.apache.catalina.authenticator;

import java.io.IOException;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.Valve;
import org.apache.catalina.startup.SimpleHttpClient;
import org.apache.catalina.startup.TesterMapRealm;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.tomcat.util.descriptor.web.LoginConfig;
import org.apache.tomcat.util.descriptor.web.SecurityCollection;
import org.apache.tomcat.util.descriptor.web.SecurityConstraint;
import org.apache.tomcat.util.http.Method;

/**
 * A request saved by the FORM authenticator must only be restored for the GET (or HEAD) request that follows the
 * redirect issued after a successful login. A request that uses any other method, such as a CORS pre-flight OPTIONS
 * request, must neither restore nor consume the saved request.
 */
public class TestFormAuthenticatorSavedRequestMethod extends TomcatBaseTest {

    private static final String CRLF = "\r\n";
    private static final String PROTECTED_URI = "/admin/cmd";
    private static final String SAVED_BODY = "saved=yes";

    private String currentSessionId;

    @Test
    public void testPreflightDoesNotRestoreSavedRequest() throws Exception {
        Tomcat tomcat = getTomcatInstance();

        Context ctx = tomcat.addContext("", System.getProperty("java.io.tmpdir"));
        Tomcat.addServlet(ctx, "Cmd", new CmdServlet());
        ctx.addServletMapping(PROTECTED_URI, "Cmd");
        Tomcat.addServlet(ctx, "Login", new LoginServlet());
        ctx.addServletMapping("/login", "Login");

        SecurityConstraint constraint = new SecurityConstraint();
        SecurityCollection collection = new SecurityCollection();
        collection.setName("Admin");
        collection.addPattern("/admin/*");
        constraint.addCollection(collection);
        constraint.addAuthRole("admin");
        ctx.addConstraint(constraint);

        LoginConfig lc = new LoginConfig();
        lc.setAuthMethod("FORM");
        lc.setLoginPage("/login");
        ctx.setLoginConfig(lc);
        ctx.getPipeline().addValve(new FormAuthenticator());

        TesterMapRealm realm = new TesterMapRealm();
        realm.addUser("zero", "zero");
        realm.addUserRole("zero", "admin");
        ctx.setRealm(realm);

        tomcat.start();

        for (Valve valve : ctx.getPipeline().getValves()) {
            if (valve instanceof AuthenticatorBase) {
                ((AuthenticatorBase) valve).setAllowCorsPreflight("always");
            }
        }

        Client client = new Client();
        client.setPort(getPort());

        // 1. Anonymous POST. The request is saved and the login page is returned.
        client.send(request(Method.POST, PROTECTED_URI, null, SAVED_BODY));
        Assert.assertTrue(client.getResponseLine(), client.isResponse200());
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("LOGIN"));
        Assert.assertNotNull(client.getSessionId());
        client.reset();

        // 2. Log in. Do not follow the redirect.
        client.send(request(Method.POST, "/admin/j_security_check", null, "j_username=zero&j_password=zero"));
        Assert.assertTrue(client.getResponseLine(), client.isResponse303());
        client.reset();

        // 3. CORS pre-flight to the same URI. The application calls authenticate()
        client.send(request(Method.OPTIONS, PROTECTED_URI,
                "Origin: http://example.com" + CRLF + "Access-Control-Request-Method: POST" + CRLF, null));
        Assert.assertTrue(client.getResponseLine(), client.isResponse200());
        String body = client.getResponseBody();
        // The request must still be the OPTIONS request the client sent
        Assert.assertTrue(body, body.contains("OPTIONS-METHOD=" + Method.OPTIONS));
        Assert.assertFalse(body, body.contains(SAVED_BODY));
        client.reset();

        // 4. The saved request must not have been consumed by the pre-flight request. Following the redirect with GET
        // must still restore it.
        client.send(request(Method.GET, PROTECTED_URI, null, null));
        Assert.assertTrue(client.getResponseLine(), client.isResponse200());
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("POST;PARAM=yes"));
        client.reset();
    }


    private String[] request(String method, String uri, String extraHeaders, String body) {
        StringBuilder head = new StringBuilder();
        head.append(method).append(' ').append(uri).append(" HTTP/1.1").append(CRLF);
        head.append("Host: localhost").append(CRLF);
        head.append("Connection: close").append(CRLF);
        if (extraHeaders != null) {
            head.append(extraHeaders);
        }
        String sessionId = currentSessionId;
        if (sessionId != null) {
            head.append("Cookie: JSESSIONID=").append(sessionId).append(CRLF);
        }
        if (body != null) {
            head.append("Content-Type: application/x-www-form-urlencoded").append(CRLF);
            head.append("Content-Length: ").append(body.length()).append(CRLF);
        }
        head.append(CRLF);
        return new String[] { head.toString(), body };
    }

    private final class Client extends SimpleHttpClient {

        void send(String[] request) throws Exception {
            setRequest(request);
            setRequestPause(250);
            connect();
            processRequest();
            disconnect();
            if (getSessionId() != null) {
                currentSessionId = getSessionId();
            }
        }

        @Override
        public boolean isResponseBodyOK() {
            return true;
        }
    }


    private static final class LoginServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
            doGet(req, resp);
        }

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
            resp.setContentType("text/plain");
            resp.getWriter().print("LOGIN");
        }
    }


    private static final class CmdServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doOptions(HttpServletRequest req, HttpServletResponse resp)
                throws ServletException, IOException {
            // An application that checks authentication itself for pre-flight requests
            req.authenticate(resp);
            resp.setContentType("text/plain");
            StringBuilder sb = new StringBuilder();
            sb.append("OPTIONS-METHOD=").append(req.getMethod());
            sb.append(";PARAM=").append(req.getParameter("saved"));
            resp.getWriter().print(sb);
        }

        @Override
        protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
            resp.setContentType("text/plain");
            resp.getWriter().print("POST;PARAM=" + req.getParameter("saved"));
        }
    }
}
