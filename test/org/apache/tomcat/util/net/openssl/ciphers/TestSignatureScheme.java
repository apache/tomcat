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
package org.apache.tomcat.util.net.openssl.ciphers;

import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

public class TestSignatureScheme {

    private static PublicKey ec(String curve) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new java.security.spec.ECGenParameterSpec(curve));
        return generator.generateKeyPair().getPublic();
    }


    private static PublicKey generate(String algorithm) throws Exception {
        return KeyPairGenerator.getInstance(algorithm).generateKeyPair().getPublic();
    }


    private static boolean isEdDsaAvailable() {
        try {
            KeyPairGenerator.getInstance("Ed25519");
            return true;
        } catch (NoSuchAlgorithmException e) {
            return false;
        }
    }


    @Test
    public void testNullKeyIsUsable() {
        for (SignatureScheme scheme : SignatureScheme.values()) {
            Assert.assertTrue(scheme.name(), scheme.isUsableWith(null));
        }
    }


    @Test
    public void testEcdsaCurve() throws Exception {
        PublicKey p256 = ec("secp256r1");
        PublicKey p384 = ec("secp384r1");
        PublicKey p521 = ec("secp521r1");

        Assert.assertTrue(SignatureScheme.ecdsa_secp256r1_sha256.isUsableWith(p256));
        Assert.assertFalse(SignatureScheme.ecdsa_secp256r1_sha256.isUsableWith(p384));
        Assert.assertFalse(SignatureScheme.ecdsa_secp256r1_sha256.isUsableWith(p521));

        Assert.assertFalse(SignatureScheme.ecdsa_secp384r1_sha384.isUsableWith(p256));
        Assert.assertTrue(SignatureScheme.ecdsa_secp384r1_sha384.isUsableWith(p384));
        Assert.assertFalse(SignatureScheme.ecdsa_secp384r1_sha384.isUsableWith(p521));

        Assert.assertFalse(SignatureScheme.ecdsa_secp521r1_sha512.isUsableWith(p256));
        Assert.assertFalse(SignatureScheme.ecdsa_secp521r1_sha512.isUsableWith(p384));
        Assert.assertTrue(SignatureScheme.ecdsa_secp521r1_sha512.isUsableWith(p521));

        // The legacy scheme does not specify a curve
        Assert.assertTrue(SignatureScheme.ecdsa_sha1.isUsableWith(p256));
        Assert.assertTrue(SignatureScheme.ecdsa_sha1.isUsableWith(p384));
    }


    @Test
    public void testEcdsaRequiresEcKey() throws Exception {
        PublicKey rsa = generate("RSA");

        Assert.assertFalse(SignatureScheme.ecdsa_secp256r1_sha256.isUsableWith(rsa));
        Assert.assertFalse(SignatureScheme.ecdsa_sha1.isUsableWith(rsa));
    }


    @Test
    public void testEcdsaNotUsableWithEdDsaKey() throws Exception {
        Assume.assumeTrue("EdDSA keys require Java 15+", isEdDsaAvailable());

        Assert.assertFalse(SignatureScheme.ecdsa_secp256r1_sha256.isUsableWith(generate("Ed25519")));
    }


    @Test
    public void testEdDsaCurve() throws Exception {
        Assume.assumeTrue("EdDSA keys require Java 15+", isEdDsaAvailable());

        PublicKey ed25519 = generate("Ed25519");
        PublicKey ed448 = generate("Ed448");

        Assert.assertTrue(SignatureScheme.ed25519.isUsableWith(ed25519));
        Assert.assertFalse(SignatureScheme.ed25519.isUsableWith(ed448));
        Assert.assertFalse(SignatureScheme.ed448.isUsableWith(ed25519));
        Assert.assertTrue(SignatureScheme.ed448.isUsableWith(ed448));
        Assert.assertFalse(SignatureScheme.ed25519.isUsableWith(ec("secp256r1")));
    }


    private static PublicKey rsa(String algorithm, int bits) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance(algorithm);
        generator.initialize(bits);
        return generator.generateKeyPair().getPublic();
    }


    @Test
    public void testRsaPssKeySize() throws Exception {
        PublicKey rsa512 = rsa("RSA", 512);
        PublicKey rsa1024 = rsa("RSA", 1024);
        PublicKey rsa2048 = rsa("RSA", 2048);

        // 512 bits is too small for any of the hashes
        Assert.assertFalse(SignatureScheme.rsa_pss_rsae_sha256.isUsableWith(rsa512));
        Assert.assertFalse(SignatureScheme.rsa_pss_rsae_sha384.isUsableWith(rsa512));
        Assert.assertFalse(SignatureScheme.rsa_pss_rsae_sha512.isUsableWith(rsa512));

        // 1024 bits is large enough for SHA-256 and SHA-384 but not SHA-512
        Assert.assertTrue(SignatureScheme.rsa_pss_rsae_sha256.isUsableWith(rsa1024));
        Assert.assertTrue(SignatureScheme.rsa_pss_rsae_sha384.isUsableWith(rsa1024));
        Assert.assertFalse(SignatureScheme.rsa_pss_rsae_sha512.isUsableWith(rsa1024));

        Assert.assertTrue(SignatureScheme.rsa_pss_rsae_sha256.isUsableWith(rsa2048));
        Assert.assertTrue(SignatureScheme.rsa_pss_rsae_sha384.isUsableWith(rsa2048));
        Assert.assertTrue(SignatureScheme.rsa_pss_rsae_sha512.isUsableWith(rsa2048));
    }


    @Test
    public void testRsaPssPssKeySize() throws Exception {
        PublicKey pss1024 = rsa("RSASSA-PSS", 1024);
        PublicKey pss2048 = rsa("RSASSA-PSS", 2048);

        Assert.assertTrue(SignatureScheme.rsa_pss_pss_sha256.isUsableWith(pss1024));
        Assert.assertTrue(SignatureScheme.rsa_pss_pss_sha384.isUsableWith(pss1024));
        Assert.assertFalse(SignatureScheme.rsa_pss_pss_sha512.isUsableWith(pss1024));
        Assert.assertTrue(SignatureScheme.rsa_pss_pss_sha512.isUsableWith(pss2048));
    }


    @Test
    public void testRsaPkcs1KeySize() throws Exception {
        PublicKey rsa512 = rsa("RSA", 512);
        PublicKey rsa1024 = rsa("RSA", 1024);

        // 512 bits is large enough for SHA-1 and SHA-256 but not SHA-384 or SHA-512
        Assert.assertTrue(SignatureScheme.rsa_pkcs1_sha1.isUsableWith(rsa512));
        Assert.assertTrue(SignatureScheme.rsa_pkcs1_sha256.isUsableWith(rsa512));
        Assert.assertFalse(SignatureScheme.rsa_pkcs1_sha384.isUsableWith(rsa512));
        Assert.assertFalse(SignatureScheme.rsa_pkcs1_sha512.isUsableWith(rsa512));

        Assert.assertTrue(SignatureScheme.rsa_pkcs1_sha384.isUsableWith(rsa1024));
        Assert.assertTrue(SignatureScheme.rsa_pkcs1_sha512.isUsableWith(rsa1024));
    }


    @Test
    public void testRsaKeyAlgorithm() throws Exception {
        PublicKey rsa = generate("RSA");
        PublicKey rsaPss = generate("RSASSA-PSS");

        Assert.assertTrue(SignatureScheme.rsa_pss_rsae_sha256.isUsableWith(rsa));
        Assert.assertFalse(SignatureScheme.rsa_pss_rsae_sha256.isUsableWith(rsaPss));
        Assert.assertTrue(SignatureScheme.rsa_pkcs1_sha256.isUsableWith(rsa));
        Assert.assertFalse(SignatureScheme.rsa_pkcs1_sha256.isUsableWith(rsaPss));

        Assert.assertFalse(SignatureScheme.rsa_pss_pss_sha256.isUsableWith(rsa));
        Assert.assertTrue(SignatureScheme.rsa_pss_pss_sha256.isUsableWith(rsaPss));

        Assert.assertFalse(SignatureScheme.rsa_pss_rsae_sha256.isUsableWith(ec("secp256r1")));
    }
}
