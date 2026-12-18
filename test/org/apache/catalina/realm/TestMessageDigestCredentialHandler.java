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
package org.apache.catalina.realm;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.util.security.ConcurrentMessageDigest;

public class TestMessageDigestCredentialHandler {

    private static final String[] DIGESTS = new String[] {"MD5", "SHA-1", "SHA-512"};

    private static final String PWD = "password";

    static {
        try {
            ConcurrentMessageDigest.init("SHA-512");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalArgumentException(e);
        }
    }

    @Test
    public void testGeneral() throws Exception {
        for (String digest : DIGESTS) {
            for (int saltLength = 0; saltLength < 20; saltLength++) {
                for (int iterations = 1; iterations < 100; iterations += 10) {
                    doTest(digest, saltLength, iterations);
                }
            }
        }
    }

    /*
     * A stored credential that specifies fewer than one iteration is invalid. It must not be treated as valid and it
     * must not trigger an exception during verification.
     */
    @Test
    public void testZeroIterationsStoredCredential() throws Exception {
        MessageDigestCredentialHandler mdch = new MessageDigestCredentialHandler();
        mdch.setAlgorithm("SHA-512");
        mdch.setIterations(1);
        mdch.setSaltLength(8);
        String storedCredential = mdch.mutate(PWD);

        int sep1 = storedCredential.indexOf('$');
        int sep2 = storedCredential.indexOf('$', sep1 + 1);
        Assert.assertTrue(sep1 > 0 && sep2 > sep1);
        String tamperedCredential = storedCredential.substring(0, sep1 + 1) + "0" + storedCredential.substring(sep2);

        MessageDigestCredentialHandler verifier = new MessageDigestCredentialHandler();
        verifier.setAlgorithm("SHA-512");
        Assert.assertFalse(verifier.matches(PWD, tamperedCredential));
    }


    @Test
    public void testPrefixedShaUsesConfiguredEncoding() throws Exception {
        String password = "p\u00e4ssw\u00f6rd\u20ac";
        MessageDigestCredentialHandler handler = new MessageDigestCredentialHandler();
        handler.setAlgorithm("SHA-1");

        String stored = "{SHA}" + Base64.getEncoder().encodeToString(sha1(password, StandardCharsets.UTF_8, null));
        Assert.assertTrue(handler.matches(password, stored));
        Assert.assertFalse(handler.matches("p\u00e4ssw\u00f6rd?", stored));
    }


    @Test
    public void testSaltedShaUsesConfiguredEncoding() throws Exception {
        String password = "p\u00e4ssw\u00f6rd\u20ac";
        byte[] salt = new byte[] { 1, 2, 3, 4 };
        MessageDigestCredentialHandler handler = new MessageDigestCredentialHandler();
        handler.setAlgorithm("SHA-1");

        Assert.assertTrue(handler.matches(password, ssha(password, StandardCharsets.UTF_8, salt)));
        Assert.assertFalse(handler.matches("p\u00e4ssw\u00f6rd?", ssha(password, StandardCharsets.UTF_8, salt)));
    }


    @Test
    public void testPrefixedShaWithLatin1Encoding() throws Exception {
        String password = "p\u00e4ssw\u00f6rd";
        byte[] salt = new byte[] { 1, 2, 3, 4 };
        MessageDigestCredentialHandler handler = new MessageDigestCredentialHandler();
        handler.setAlgorithm("SHA-1");
        handler.setEncoding("ISO-8859-1");

        String stored = "{SHA}" + Base64.getEncoder().encodeToString(sha1(password, StandardCharsets.ISO_8859_1, null));
        Assert.assertTrue(handler.matches(password, stored));
        Assert.assertTrue(handler.matches(password, ssha(password, StandardCharsets.ISO_8859_1, salt)));
        Assert.assertFalse(handler.matches(password, "{SHA}" +
                Base64.getEncoder().encodeToString(sha1(password, StandardCharsets.UTF_8, null))));
    }


    private static byte[] sha1(String password, Charset charset, byte[] salt) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-1");
        md.update(password.getBytes(charset));
        if (salt != null) {
            md.update(salt);
        }
        return md.digest();
    }


    private static String ssha(String password, Charset charset, byte[] salt) throws Exception {
        byte[] digest = sha1(password, charset, salt);
        byte[] all = new byte[digest.length + salt.length];
        System.arraycopy(digest, 0, all, 0, digest.length);
        System.arraycopy(salt, 0, all, digest.length, salt.length);
        return "{SSHA}" + Base64.getEncoder().encodeToString(all);
    }


    private void doTest(String digest, int saltLength, int iterations) throws NoSuchAlgorithmException {
        MessageDigestCredentialHandler mdch = new MessageDigestCredentialHandler();
        MessageDigestCredentialHandler verifier = new MessageDigestCredentialHandler();
        mdch.setAlgorithm(digest);
        mdch.setIterations(iterations);
        mdch.setSaltLength(saltLength);
        verifier.setAlgorithm(digest);
        String storedCredential = mdch.mutate(PWD);
        Assert.assertTrue(verifier.matches(PWD, storedCredential));
    }
}
