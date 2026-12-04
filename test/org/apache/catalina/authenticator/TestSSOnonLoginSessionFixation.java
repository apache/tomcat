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
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.tomcat.util.buf.ByteChunk;
import org.apache.tomcat.util.descriptor.web.LoginConfig;
import org.apache.tomcat.util.descriptor.web.SecurityCollection;
import org.apache.tomcat.util.descriptor.web.SecurityConstraint;

/**
 * Test that a session that exists before a Principal is inherited from the SSO Valve by the NonLoginAuthenticator is
 * not associated with that Principal without the session ID being changed.
 */
public class TestSSOnonLoginSessionFixation extends TomcatBaseTest {

    public static class Srv extends HttpServlet {
        private static final long serialVersionUID = 1L;
        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
            if (req.getParameter("mk") != null) {
                req.getSession(true);
            }
            resp.setContentType("text/plain");
            resp.getWriter().print("OK user=" + req.getRemoteUser());
        }
    }

    private Context ctx(Tomcat t, String path, String method, AuthenticatorBase a) {
        Context c = t.addContext(path, System.getProperty("java.io.tmpdir"));
        Tomcat.addServlet(c, "s", new Srv());
        c.addServletMapping("/protected", "s");
        c.addServletMapping("/pub", "s");
        SecurityCollection col = new SecurityCollection();
        col.addPattern("/protected");
        SecurityConstraint sc = new SecurityConstraint();
        sc.addAuthRole("role");
        sc.addCollection(col);
        c.addConstraint(sc);
        LoginConfig lc = new LoginConfig();
        lc.setAuthMethod(method);
        c.setLoginConfig(lc);
        c.getPipeline().addValve(a);
        return c;
    }

    private String hdr(Map<String,List<String>> h, String prefix) {
        List<String> setCookies = h.get("Set-Cookie");
        if (setCookies == null) {
            return null;
        }
        for (String s : setCookies) {
            if (s.startsWith(prefix)) {
                return s.substring(0, s.indexOf(';'));
            }
        }
        return null;
    }

    private int get(String uri, String cookie, String auth, Map<String,List<String>> resp, ByteChunk bc) throws Exception {
        Map<String,List<String>> req = new HashMap<>();
        if (cookie != null) {
            List<String> l = new ArrayList<>(); l.add(cookie); req.put("Cookie", l);
        }
        if (auth != null) {
            List<String> l = new ArrayList<>(); l.add(auth); req.put("authorization", l);
        }
        return getUrl("http://localhost:" + getPort() + uri, bc, req, resp);
    }

    private Tomcat setUpTomcat() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        tomcat.getHost().getPipeline().addValve(new SingleSignOn());
        tomcat.addUser("victim", "pwd");
        tomcat.addRole("victim", "role");
        ctx(tomcat, "/nologin", "NONE", new NonLoginAuthenticator());
        ctx(tomcat, "/login", "BASIC", new BasicAuthenticator());
        tomcat.start();
        return tomcat;
    }


    private String loginAndGetSsoCookie() throws Exception {
        Map<String,List<String>> r = new HashMap<>();
        String basic = "Basic " + Base64.getEncoder().encodeToString("victim:pwd".getBytes(StandardCharsets.UTF_8));
        Assert.assertEquals(200, get("/login/protected", null, basic, r, new ByteChunk()));
        String sso = hdr(r, "JSESSIONIDSSO=");
        Assert.assertNotNull(sso);
        return sso;
    }


    @Test
    public void testExistingSessionIdChanged() throws Exception {
        setUpTomcat();

        // Another user obtains a session in the NonLogin web application
        Map<String,List<String>> r = new HashMap<>();
        Assert.assertEquals(200, get("/nologin/pub?mk=1", null, null, r, new ByteChunk()));
        String originalCookie = hdr(r, "JSESSIONID=");
        Assert.assertNotNull(originalCookie);
        String originalId = originalCookie.substring("JSESSIONID=".length());

        String sso = loginAndGetSsoCookie();

        // The authenticated user uses the existing session ID with a valid SSO cookie
        r = new HashMap<>();
        ByteChunk bc = new ByteChunk();
        Assert.assertEquals(200, get("/nologin/protected;jsessionid=" + originalId, sso, null, r, bc));
        Assert.assertEquals("OK user=victim", bc.toString());

        // The session ID must have changed
        String newCookie = hdr(r, "JSESSIONID=");
        Assert.assertNotNull(newCookie);
        Assert.assertNotEquals(originalCookie, newCookie);

        // The original session ID must not provide access without the SSO cookie
        r = new HashMap<>();
        Assert.assertEquals(403, get("/nologin/protected", originalCookie, null, r, new ByteChunk()));
    }


    @Test
    public void testNewSessionIdNotChangedOnSubsequentRequests() throws Exception {
        setUpTomcat();
        String sso = loginAndGetSsoCookie();

        // No existing session so the session is created with the inherited Principal
        Map<String,List<String>> r = new HashMap<>();
        ByteChunk bc = new ByteChunk();
        Assert.assertEquals(200, get("/nologin/protected", sso, null, r, bc));
        Assert.assertEquals("OK user=victim", bc.toString());
        String sessionCookie = hdr(r, "JSESSIONID=");
        Assert.assertNotNull(sessionCookie);

        // Subsequent request with the session and SSO cookies must not change the session ID
        r = new HashMap<>();
        Assert.assertEquals(200, get("/nologin/protected", sessionCookie + "; " + sso, null, r, new ByteChunk()));
        Assert.assertNull(hdr(r, "JSESSIONID="));

        // The session alone provides access
        r = new HashMap<>();
        Assert.assertEquals(200, get("/nologin/protected", sessionCookie, null, r, new ByteChunk()));
    }
}
