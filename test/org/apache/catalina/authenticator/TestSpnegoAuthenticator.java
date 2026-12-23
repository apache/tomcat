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
import java.nio.charset.StandardCharsets;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.startup.SimpleHttpClient;
import org.apache.catalina.startup.TesterServlet;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.tomcat.util.descriptor.web.ErrorPage;
import org.apache.tomcat.util.descriptor.web.LoginConfig;
import org.apache.tomcat.util.descriptor.web.SecurityCollection;
import org.apache.tomcat.util.descriptor.web.SecurityConstraint;

public class TestSpnegoAuthenticator extends TomcatBaseTest {

    @Test
    public void testAuthorizationHeaderKeptInvalidToken() throws Exception {
        // Not valid base64 so rejected with 401 before any Kerberos processing
        doTestAuthorizationHeaderKept("Negotiate !!!!", HttpServletResponse.SC_UNAUTHORIZED);
    }

    @Test
    public void testAuthorizationHeaderKeptServiceLoginFailure() throws Exception {
        // Valid base64 but no JAAS configuration so the service login fails with 500
        doTestAuthorizationHeaderKept("Negotiate YWJj", HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    }

    private void doTestAuthorizationHeaderKept(String authorization, int expectedStatus) throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Context ctxt = getProgrammaticRootContext();

        Tomcat.addServlet(ctxt, "protected", new TesterServlet());
        ctxt.addServletMapping("/protected", "protected");

        Tomcat.addServlet(ctxt, "error", new AuthorizationHeaderServlet());
        ctxt.addServletMapping("/error", "error");
        ErrorPage errorPage = new ErrorPage();
        errorPage.setLocation("/error");
        ctxt.addErrorPage(errorPage);

        SecurityCollection collection = new SecurityCollection();
        collection.addPattern("/protected");
        SecurityConstraint sc = new SecurityConstraint();
        sc.addAuthRole("role");
        sc.addCollection(collection);
        ctxt.addConstraint(sc);

        LoginConfig lc = new LoginConfig();
        lc.setAuthMethod("SPNEGO");
        ctxt.setLoginConfig(lc);
        ctxt.getPipeline().addValve(new SpnegoAuthenticator());

        tomcat.start();

        Client client = new Client(getPort());
        // @formatter:off
        String request =
                "GET /protected HTTP/1.1" + SimpleHttpClient.CRLF +
                "Host: localhost" + SimpleHttpClient.CRLF +
                "Authorization: " + authorization + SimpleHttpClient.CRLF +
                "Connection: close" + SimpleHttpClient.CRLF +
                SimpleHttpClient.CRLF;
        // @formatter:on
        client.setRequest(new String[] { request });
        client.connect();
        client.processRequest(true);

        Assert.assertEquals(expectedStatus, client.getStatusCode());
        Assert.assertEquals(authorization, client.getResponseBody());
    }


    private static class Client extends SimpleHttpClient {

        Client(int port) {
            setPort(port);
            setUseContentLength(true);
        }

        @Override
        public boolean isResponseBodyOK() {
            return true;
        }
    }


    private static class AuthorizationHeaderServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void service(HttpServletRequest req, HttpServletResponse resp) throws IOException {
            byte[] body = String.valueOf(req.getHeader("Authorization")).getBytes(StandardCharsets.ISO_8859_1);
            resp.setContentType("text/plain");
            resp.setContentLength(body.length);
            resp.getOutputStream().write(body);
        }
    }
}
