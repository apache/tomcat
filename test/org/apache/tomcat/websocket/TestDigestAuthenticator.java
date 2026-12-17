/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.tomcat.websocket;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.util.buf.HexUtils;

public class TestDigestAuthenticator {

    private static final Pattern RESPONSE_PATTERN = Pattern.compile("response=\"([^\"]+)\"");
    private static final Pattern CNONCE_PATTERN = Pattern.compile("cnonce=\"([^\"]+)\"");
    private static final Pattern NC_PATTERN = Pattern.compile("nc=([0-9a-fA-F]{8})");

    @Test
    public void testAuthorizationQopAuth() throws Exception {
        doTestAuthorization("auth");
    }

    @Test
    public void testAuthorizationQopAuthInt() throws Exception {
        doTestAuthorization("auth-int");
    }

    @Test
    public void testAuthorizationRealmWithQuotedPairs() throws Exception {
        // Note: Java escaped. The realm as the server sees it is CORP\Intranet "Test"
        String escapedRealm = "CORP\\\\Intranet \\\"Test\\\"";
        String realm = "CORP\\Intranet \"Test\"";
        String nonce = "0000f844a605d5c0cb0270f1e2f10ca0";

        String authenticateHeader = "Digest realm=\"" + escapedRealm + "\", qop=\"auth\", nonce=\"" + nonce +
                "\", algorithm=MD5";

        DigestAuthenticator authenticator = new DigestAuthenticator();
        String authorization =
                authenticator.getAuthorization("GET", "/ws/echo", authenticateHeader, "user", "password", null);

        // The realm must be sent back escaped
        Assert.assertTrue(authorization, authorization.contains("realm=\"" + escapedRealm + "\","));

        // The digest must be calculated using the unescaped realm
        String response = extract(RESPONSE_PATTERN, authorization);
        String cnonce = extract(CNONCE_PATTERN, authorization);
        String nc = extract(NC_PATTERN, authorization);
        String a1 = "user:" + realm + ":password";
        String a2 = "GET:/ws/echo";
        Assert.assertEquals(
                encode(encode(a1) + ":" + nonce + ":" + nc + ":" + cnonce + ":auth:" + encode(a2)), response);
    }

    @Test
    public void testAuthorizationQopAndAlgorithmNotQuoted() throws Exception {
        String authorization = getAuthorization("MD5");

        // RFC 7616, section 3.4: algorithm, qop and nc must not be sent as quoted strings
        Assert.assertTrue(authorization, authorization.contains("algorithm=MD5,"));
        Assert.assertTrue(authorization, authorization.contains("qop=auth,"));
        Assert.assertTrue(authorization, authorization.contains("nc=00000001"));
    }

    @Test
    public void testAuthorizationSha512256() throws Exception {
        doTestAuthorizationAlgorithm("SHA-512-256", "SHA-512/256", false);
    }

    @Test
    public void testAuthorizationSha512256Session() throws Exception {
        doTestAuthorizationAlgorithm("SHA-512-256-sess", "SHA-512/256", true);
    }

    @Test
    public void testAuthorizationSha256() throws Exception {
        doTestAuthorizationAlgorithm("SHA-256", "SHA-256", false);
    }

    @Test(expected = AuthenticationException.class)
    public void testAuthorizationUnknownAlgorithm() throws Exception {
        getAuthorization("UNKNOWN");
    }

    @Test(expected = AuthenticationException.class)
    public void testAuthorizationMissingRealm() throws Exception {
        String authenticateHeader =
                "Digest qop=\"auth\", nonce=\"0000f844a605d5c0cb0270f1e2f10ca0\", algorithm=MD5";

        DigestAuthenticator authenticator = new DigestAuthenticator();
        authenticator.getAuthorization("GET", "/ws/echo", authenticateHeader, "user", "password", null);
    }

    private void doTestAuthorization(String qop) throws Exception {
        String method = "GET";
        String requestUri = "/ws/echo";
        String userName = "user";
        String password = "password";
        String realm = "realm";
        String nonce = "0000f844a605d5c0cb0270f1e2f10ca0";
        String algorithm = "MD5";

        String authenticateHeader = "Digest realm=\"" + realm + "\", qop=\"" + qop + "\", nonce=\"" + nonce +
                "\", algorithm=" + algorithm;

        DigestAuthenticator authenticator = new DigestAuthenticator();
        String authorization =
                authenticator.getAuthorization(method, requestUri, authenticateHeader, userName, password, null);

        String response = extract(RESPONSE_PATTERN, authorization);
        String cnonce = extract(CNONCE_PATTERN, authorization);
        String nc = extract(NC_PATTERN, authorization);
        Assert.assertEquals("00000001", nc);

        // Calculate the expected response independently of the code under
        // test, in the same way as a server would, per RFC 7616 section 3.4.2.
        String a1 = userName + ":" + realm + ":" + password;
        String a2 = method + ":" + requestUri;
        if ("auth-int".equals(qop)) {
            // RFC 7616: A2 includes H(entity-body). A WebSocket handshake
            // does not have an entity body so use the hash of the empty
            // string.
            a2 = a2 + ":" + encode("");
        }
        String expected = encode(encode(a1) + ":" + nonce + ":" + nc + ":" + cnonce + ":" + qop + ":" + encode(a2));

        Assert.assertEquals(expected, response);
    }

    private static String getAuthorization(String algorithm) throws AuthenticationException {
        String authenticateHeader = "Digest realm=\"realm\", qop=\"auth\", nonce=\"0000f844a605d5c0cb0270f1e2f10ca0\"" +
                ", algorithm=" + algorithm;
        return new DigestAuthenticator().getAuthorization("GET", "/ws/echo", authenticateHeader, "user", "password",
                null);
    }

    private void doTestAuthorizationAlgorithm(String algorithm, String javaAlgorithm, boolean session)
            throws Exception {
        String nonce = "0000f844a605d5c0cb0270f1e2f10ca0";
        String authorization = getAuthorization(algorithm);

        // The algorithm is sent back as received
        Assert.assertTrue(authorization, authorization.contains("algorithm=" + algorithm + ","));

        String response = extract(RESPONSE_PATTERN, authorization);
        String cnonce = extract(CNONCE_PATTERN, authorization);
        String nc = extract(NC_PATTERN, authorization);
        String a1 = "user:realm:password";
        if (session) {
            a1 = encode(javaAlgorithm, a1) + ":" + nonce + ":" + cnonce;
        }
        String a2 = "GET:/ws/echo";
        Assert.assertEquals(encode(javaAlgorithm, encode(javaAlgorithm, a1) + ":" + nonce + ":" + nc + ":" + cnonce +
                ":auth:" + encode(javaAlgorithm, a2)), response);
    }

    private static String extract(Pattern pattern, String authorization) {
        Matcher m = pattern.matcher(authorization);
        Assert.assertTrue(m.find());
        return m.group(1);
    }

    private static String encode(String value) throws Exception {
        return encode("MD5", value);
    }

    private static String encode(String algorithm, String value) throws Exception {
        MessageDigest md = MessageDigest.getInstance(algorithm);
        byte[] digest = md.digest(value.getBytes(StandardCharsets.ISO_8859_1));
        return HexUtils.toHexString(digest);
    }
}
