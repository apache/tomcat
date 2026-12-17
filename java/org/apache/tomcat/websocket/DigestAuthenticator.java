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
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.apache.tomcat.util.buf.HexUtils;
import org.apache.tomcat.util.compat.JreCompat;
import org.apache.tomcat.util.http.parser.HttpParser;
import org.apache.tomcat.util.res.StringManager;

/**
 * Authenticator supporting the DIGEST authentication method.
 */
public class DigestAuthenticator extends Authenticator {

    /**
     * Construct a new DigestAuthenticator.
     */
    public DigestAuthenticator() {
        super();
    }

    private static final StringManager sm = StringManager.getManager(DigestAuthenticator.class);

    /**
     * Name of the DIGEST authentication scheme.
     */
    public static final String schemeName = "digest";
    private static final Object cnonceGeneratorLock = new Object();
    private static volatile SecureRandom cnonceGenerator;
    private int nonceCount = 0;
    private long cNonce;

    @Override
    public String getAuthorization(String method, String requestUri, String authenticateHeader, String userName,
            String userPassword, String userRealm) throws AuthenticationException {

        validateUsername(userName);
        validatePassword(userPassword);

        Map<String,String> parameterMap = parseAuthenticateHeader(authenticateHeader);
        String realm = parameterMap.get("realm");
        if (realm == null || realm.isEmpty()) {
            throw new AuthenticationException(sm.getString("digestAuthenticator.noRealm"));
        }

        validateRealm(userRealm, realm);

        String nonce = parameterMap.get("nonce");
        String messageQop = parameterMap.get("qop");
        if (messageQop == null || messageQop.isEmpty()) {
            throw new AuthenticationException(sm.getString("digestAuthenticator.noQop"));
        }
        // Convert to lower case now to avoid handling case differences later
        messageQop = messageQop.toLowerCase(Locale.ENGLISH);
        Set<String> qopValues = new HashSet<>();
        String qop;
        if (messageQop.indexOf(',') > -1) {
            // Multiple values
            String[] qopValuesArray = messageQop.split(",");
            for (String q : qopValuesArray) {
                qopValues.add(JreCompat.getInstance().strip(q));
            }
        } else {
            // Single value
            qopValues.add(JreCompat.getInstance().strip(messageQop));
        }
        if (qopValues.contains("auth-int")) {
            qop = "auth-int";
        } else if (qopValues.contains("auth")) {
            qop = "auth";
        } else {
            throw new AuthenticationException(sm.getString("digestAuthenticator.unknownQop", messageQop));
        }

        String algorithm = parameterMap.get("algorithm") == null ? "MD5" : parameterMap.get("algorithm");
        String opaque = parameterMap.get("opaque");
        if (cnonceGenerator == null) {
            synchronized (cnonceGeneratorLock) {
                if (cnonceGenerator == null) {
                    cnonceGenerator = new SecureRandom();
                }
            }
        }
        cNonce = cnonceGenerator.nextLong();
        nonceCount++;

        StringBuilder challenge = new StringBuilder();

        challenge.append("Digest ");
        challenge.append("username=").append(HttpParser.quote(userName)).append(",");
        challenge.append("realm=").append(HttpParser.quote(realm)).append(",");
        challenge.append("nonce=").append(HttpParser.quote(nonce)).append(",");
        challenge.append("uri=").append(HttpParser.quote(requestUri)).append(",");

        try {
            challenge.append("response=\"");
            challenge.append(calculateRequestDigest(method, requestUri, userName, userPassword, realm, nonce, qop,
                    algorithm));
            challenge.append("\",");
        }

        catch (NoSuchAlgorithmException e) {
            throw new AuthenticationException(sm.getString("digestAuthenticator.algorithm", e.getMessage()));
        }

        challenge.append("algorithm=").append(algorithm).append(",");
        if (opaque != null) {
            challenge.append("opaque=").append(HttpParser.quote(opaque)).append(",");
        }

        // RFC 7616, section 3.4: algorithm, qop and nc must not be sent as quoted strings
        challenge.append("qop=").append(qop);
        challenge.append(",cnonce=\"").append(cNonce).append("\",");
        challenge.append("nc=").append(String.format("%08x", Integer.valueOf(nonceCount)));

        return challenge.toString();

    }

    private String calculateRequestDigest(String method, String requestUri, String userName, String password,
            String realm, String nonce, String qop, String algorithm) throws NoSuchAlgorithmException {

        boolean session = false;
        if (algorithm.toLowerCase(Locale.ENGLISH).endsWith("-sess")) {
            algorithm = algorithm.substring(0, algorithm.length() - 5);
            session = true;
        }

        StringBuilder preDigest = new StringBuilder();
        String A1;

        if (session) {
            A1 = encode(algorithm, userName + ":" + realm + ":" + password) + ":" + nonce + ":" + cNonce;
        } else {
            A1 = userName + ":" + realm + ":" + password;
        }

        /*
         * If the "qop" value is "auth-int", then A2 is:
         * A2 = Method ":" request-uri ":" H(entity-body)
         * There is no entity-body for a WebSocket handshake but the hash of
         * the empty body still has to be included.
         */
        String A2 = method + ":" + requestUri;
        if ("auth-int".equals(qop)) {
            A2 = A2 + ":" + encode(algorithm, "");
        }

        preDigest.append(encode(algorithm, A1));
        preDigest.append(':');
        preDigest.append(nonce);

        preDigest.append(':');
        preDigest.append(String.format("%08x", Integer.valueOf(nonceCount)));
        preDigest.append(':');
        preDigest.append(String.valueOf(cNonce));
        preDigest.append(':');
        preDigest.append(qop);

        preDigest.append(':');
        preDigest.append(encode(algorithm, A2));

        return encode(algorithm, preDigest.toString());
    }

    private String encode(String algorithm, String value) throws NoSuchAlgorithmException {
        byte[] bytesOfMessage = value.getBytes(StandardCharsets.ISO_8859_1);
        MessageDigest md = MessageDigest.getInstance(getJavaName(algorithm));
        byte[] thedigest = md.digest(bytesOfMessage);

        return HexUtils.toHexString(thedigest);
    }

    /*
     * Maps an RFC 7616 algorithm token to the name used by the JRE where the two differ.
     */
    private static String getJavaName(String algorithm) {
        if ("SHA-512-256".equalsIgnoreCase(algorithm)) {
            return "SHA-512/256";
        }
        return algorithm;
    }

    @Override
    public String getSchemeName() {
        return schemeName;
    }
}
