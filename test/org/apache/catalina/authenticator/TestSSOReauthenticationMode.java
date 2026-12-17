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

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.startup.TesterServletEncodeUrl;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.tomcat.util.buf.ByteChunk;
import org.apache.tomcat.util.descriptor.web.LoginConfig;
import org.apache.tomcat.util.descriptor.web.SecurityCollection;
import org.apache.tomcat.util.descriptor.web.SecurityConstraint;

/**
 * Tests the per-Authenticator {@code ssoReauthenticationMode} when the SSO Valve is configured with
 * {@code requireReauthentication="true"} and a previous login has cached the user name and password in the SSO
 * entry.
 * <p>
 * The {@code full} mode is documented as "Only a normal authentication will be performed. The SSO Valve is
 * effectively ignored." A request that carries nothing but an SSO cookie must therefore be challenged rather than
 * re-authenticated from the cached credentials. The {@code default} and {@code password} modes are expected to
 * re-authenticate from the SSO cache.
 */
public class TestSSOReauthenticationMode extends TomcatBaseTest {

    private static final String USER = "user";
    private static final String PWD = "pwd";
    private static final String ROLE = "role";
    private static final String URI_PROTECTED = "/protected";

    private static final String HTTP_PREFIX = "http://localhost:";
    private static final String CLIENT_AUTH_HEADER = "authorization";
    private static final String CLIENT_COOKIE_HEADER = "Cookie";
    private static final String SERVER_COOKIE_HEADER = "Set-Cookie";
    private static final String NICE_METHOD = "Basic";

    private Tomcat tomcat;
    private Context context;
    private AuthenticatorBase authenticator;

    @Override
    public void setUp() throws Exception {
        super.setUp();

        tomcat = getTomcatInstance();

        // SSO Valve that requires re-authentication
        SingleSignOn sso = new SingleSignOn();
        sso.setRequireReauthentication(true);
        tomcat.getHost().getPipeline().addValve(sso);

        tomcat.addUser(USER, PWD);
        tomcat.addRole(USER, ROLE);

        context = tomcat.addContext("", System.getProperty("java.io.tmpdir"));
        Tomcat.addServlet(context, "protected", new TesterServletEncodeUrl());
        context.addServletMapping(URI_PROTECTED, "protected");

        SecurityCollection collection = new SecurityCollection();
        collection.addPattern(URI_PROTECTED);
        SecurityConstraint sc = new SecurityConstraint();
        sc.addAuthRole(ROLE);
        sc.addCollection(collection);
        context.addConstraint(sc);

        LoginConfig lc = new LoginConfig();
        lc.setAuthMethod("BASIC");
        context.setLoginConfig(lc);

        authenticator = new BasicAuthenticator();
        context.getPipeline().addValve(authenticator);

        tomcat.start();
    }

    @Override
    public void tearDown() throws Exception {
        tomcat.stop();
    }

    /*
     * full mode: "Only a normal authentication will be performed. The SSO Valve is effectively ignored." A request
     * that carries nothing but the SSO cookie must be challenged even though the SSO entry has cached credentials
     * that could be used to re-authenticate it.
     */
    @Test
    public void testFullModeRequiresCredentials() throws Exception {
        doTest("FULL", HttpServletResponse.SC_UNAUTHORIZED);
    }

    /*
     * default mode with requireReauthentication="true": the calling Authenticator type decides and BASIC passes
     * useSsoCachedUserAndPassword=true, so the cached credentials are used to re-authenticate the request.
     */
    @Test
    public void testDefaultModeUsesCachedCredentials() throws Exception {
        doTest("DEFAULT", HttpServletResponse.SC_OK);
    }

    @Test
    public void testPasswordModeUsesCachedCredentials() throws Exception {
        doTest("PASSWORD", HttpServletResponse.SC_OK);
    }

    private void doTest(String mode, int expectedCookieOnlyRc) throws Exception {
        authenticator.setSsoReauthenticationMode(mode);

        // BASIC login: authenticates, establishes the SSO session and caches the credentials
        List<String> cookies = basicLogin();

        // A request with the SSO cookie but no credentials
        int rc = cookieOnlyRequest(cookies);
        Assert.assertEquals("Unexpected return code for ssoReauthenticationMode=" + mode, expectedCookieOnlyRc, rc);
    }

    private List<String> basicLogin() throws Exception {
        String credentials = NICE_METHOD + ' ' + Base64.getEncoder()
                .encodeToString((USER + ':' + PWD).getBytes(StandardCharsets.ISO_8859_1));
        Map<String, List<String>> reqHeaders = new HashMap<>();
        List<String> auth = new ArrayList<>();
        auth.add(credentials);
        reqHeaders.put(CLIENT_AUTH_HEADER, auth);

        Map<String, List<String>> respHeaders = new HashMap<>();
        ByteChunk bc = new ByteChunk();
        int rc = getUrl(HTTP_PREFIX + getPort() + URI_PROTECTED, bc, reqHeaders, respHeaders);
        Assert.assertEquals("BASIC login should succeed", HttpServletResponse.SC_OK, rc);

        List<String> cookies = new ArrayList<>();
        List<String> setCookies = respHeaders.get(SERVER_COOKIE_HEADER);
        if (setCookies != null) {
            for (String setCookie : setCookies) {
                cookies.add(setCookie.substring(0, setCookie.indexOf(';')));
            }
        }
        Assert.assertFalse("The login should have set a cookie", cookies.isEmpty());
        return cookies;
    }

    private int cookieOnlyRequest(List<String> cookies) throws Exception {
        Map<String, List<String>> reqHeaders = new HashMap<>();
        StringBuilder cookieHeader = new StringBuilder();
        boolean first = true;
        for (String cookie : cookies) {
            if (!first) {
                cookieHeader.append(';');
            } else {
                first = false;
            }
            cookieHeader.append(cookie);
        }
        List<String> cookieValues = new ArrayList<>();
        cookieValues.add(cookieHeader.toString());
        reqHeaders.put(CLIENT_COOKIE_HEADER, cookieValues);

        Map<String, List<String>> respHeaders = new HashMap<>();
        ByteChunk bc = new ByteChunk();
        return getUrl(HTTP_PREFIX + getPort() + URI_PROTECTED, bc, reqHeaders, respHeaders);
    }
}