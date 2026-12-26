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
package org.apache.catalina.authenticator;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.Globals;
import org.apache.catalina.LifecycleException;
import org.apache.catalina.startup.TesterMapRealm;
import org.apache.catalina.startup.Tomcat;
import org.apache.coyote.http2.Http2TestBase;
import org.apache.tomcat.util.descriptor.web.LoginConfig;
import org.apache.tomcat.util.descriptor.web.SecurityCollection;
import org.apache.tomcat.util.descriptor.web.SecurityConstraint;

public class TestFormAuthenticatorHttp2 extends Http2TestBase {

    private static final String USER = "user";
    private static final String ROLE = "role";

    @Override
    protected void configureAndStartWebApplication() throws LifecycleException {
        Tomcat tomcat = getTomcatInstance();
        Context ctx = getProgrammaticRootContext();

        // Used by the HTTP/2 upgrade request
        Tomcat.addServlet(ctx, "simple", new SimpleServlet());
        ctx.addServletMapping("/simple", "simple");
        Tomcat.addServlet(ctx, "login", new LoginServlet());
        ctx.addServletMapping("/login", "login");
        Tomcat.addServlet(ctx, "protected", new SimpleServlet());
        ctx.addServletMapping("/protected", "protected");

        TesterMapRealm realm = new TesterMapRealm();
        realm.addUser(USER, USER);
        realm.addUserRole(USER, ROLE);
        ctx.setRealm(realm);

        SecurityConstraint constraint = new SecurityConstraint();
        SecurityCollection collection = new SecurityCollection();
        collection.addPattern("/protected");
        constraint.addCollection(collection);
        constraint.addAuthRole(ROLE);
        ctx.addConstraint(constraint);

        LoginConfig lc = new LoginConfig();
        lc.setAuthMethod("FORM");
        lc.setLoginPage("/login");
        lc.setErrorPage("/login");
        ctx.setLoginConfig(lc);
        ctx.getPipeline().addValve(new FormAuthenticator());

        tomcat.start();
    }


    @Test
    public void testRedirectAfterLoginUses303() throws Exception {
        // Receive the login page and the session
        String trace = connectAndGet("/protected");
        Assert.assertTrue(trace, trace.contains("3-Body-j_security_check"));
        int start = trace.indexOf("JSESSIONID=");
        Assert.assertTrue(trace, start > -1);
        start += "JSESSIONID=".length();
        String sessionId = trace.substring(start, trace.indexOf(';', start));
        output.clearTrace();

        // Submit the login form
        byte[] body = ("j_username=" + USER + "&j_password=" + USER).getBytes(StandardCharsets.ISO_8859_1);
        byte[] headersFrameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(256);
        byte[] dataFrameHeader = new byte[9];
        ByteBuffer dataPayload = ByteBuffer.allocate(body.length);
        buildPostRequest(headersFrameHeader, headersPayload, null, Globals.CONTENT_TYPE_FORM_URL_ENCODING, body.length,
                "/j_security_check;jsessionid=" + sessionId, dataFrameHeader, dataPayload, null, false, 5);
        // Replace the generated content
        dataPayload.put(body);
        writeFrame(headersFrameHeader, headersPayload);
        writeFrame(dataFrameHeader, dataPayload);

        while (!output.getTrace().contains("5-EndOfStream")) {
            parser.readFrame();
        }
        trace = output.getTrace();
        Assert.assertTrue(trace, trace.contains("5-Header-[:status]-[303]\n"));
        Assert.assertTrue(trace, trace.contains("5-Header-[location]-[/protected"));
    }


    private static class LoginServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            resp.setContentType("text/plain");
            resp.getWriter().print("j_security_check");
        }
    }
}
