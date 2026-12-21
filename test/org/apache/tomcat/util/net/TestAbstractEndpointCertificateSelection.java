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
package org.apache.tomcat.util.net;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import org.apache.tomcat.util.net.SSLHostConfigCertificate.Type;
import org.apache.tomcat.util.net.openssl.ciphers.Cipher;
import org.apache.tomcat.util.net.openssl.ciphers.SignatureScheme;

/**
 * Tests the selection of a certificate using the signature schemes offered by the client. The host has an RSA
 * certificate and an EC certificate with a P-256 key.
 */
public class TestAbstractEndpointCertificateSelection {

    private static final List<String> TLS13 = Collections.singletonList(Constants.SSL_PROTO_TLSv1_3);

    private NioEndpoint endpoint;
    private SSLHostConfig sslHostConfig;


    @Before
    public void setUp() throws Exception {
        endpoint = new NioEndpoint();
        endpoint.setSSLEnabled(true);

        sslHostConfig = new SSLHostConfig();
        sslHostConfig.setProtocols("TLSv1.3");
        // RSA first so that it is the certificate that would be chosen if the signature schemes were ignored
        addCertificate(Type.RSA, TesterSupport.LOCALHOST_RSA_JKS);
        addCertificate(Type.EC, TesterSupport.LOCALHOST_EC_JKS);
        endpoint.addSslHostConfig(sslHostConfig);
        endpoint.initialiseSsl();
    }


    @After
    public void tearDown() throws Exception {
        endpoint.destroy();
    }


    private void addCertificate(Type type, String keystoreFile) {
        SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(sslHostConfig, type);
        certificate.setCertificateKeystoreFile(new java.io.File(keystoreFile).getAbsolutePath());
        certificate.setCertificateKeystorePassword(TesterSupport.JKS_PASS);
        sslHostConfig.addCertificate(certificate);
    }


    private Type select(SignatureScheme... schemes) {
        return endpoint.selectCertificate(sslHostConfig, Collections.<Cipher>emptyList(), TLS13, Arrays.asList(schemes)).getType();
    }


    @Test
    public void testEcSchemeMatchingCurve() {
        Assert.assertEquals(Type.EC, select(SignatureScheme.ecdsa_secp256r1_sha256, SignatureScheme.rsa_pss_rsae_sha256));
    }


    @Test
    public void testRsaSchemeFirst() {
        Assert.assertEquals(Type.RSA, select(SignatureScheme.rsa_pss_rsae_sha256, SignatureScheme.ecdsa_secp256r1_sha256));
    }


    /*
     * The client prefers ECDSA with P-384 which the P-256 certificate can not use. The RSA certificate must be selected
     * rather than the EC certificate.
     */
    @Test
    public void testEcSchemeWithOtherCurveIsSkipped() {
        Assert.assertEquals(Type.RSA, select(SignatureScheme.ecdsa_secp384r1_sha384, SignatureScheme.rsa_pss_rsae_sha256));
        Assert.assertEquals(Type.RSA, select(SignatureScheme.ecdsa_secp521r1_sha512, SignatureScheme.rsa_pss_rsae_sha256));
    }


    @Test
    public void testLaterSchemeMatchesEc() {
        Assert.assertEquals(Type.EC, select(SignatureScheme.ecdsa_secp384r1_sha384, SignatureScheme.ecdsa_secp256r1_sha256));
    }


    @Test
    public void testRsaPssWithPssKeyIsSkipped() {
        // The RSA certificate does not have an RSASSA-PSS key so the rsa_pss_pss scheme is not usable. The EC one is.
        Assert.assertEquals(Type.EC, select(SignatureScheme.rsa_pss_pss_sha256, SignatureScheme.ecdsa_secp256r1_sha256));
    }


    @Test
    public void testHonorCipherOrderUsesConfiguredOrder() {
        sslHostConfig.setHonorCipherOrder(true);
        // Both certificates are usable. The configured order wins over the order of the client's schemes.
        Assert.assertEquals(Type.RSA, select(SignatureScheme.ecdsa_secp256r1_sha256, SignatureScheme.rsa_pss_rsae_sha256));
    }


    /*
     * RFC 8446, section 4.4.3: the RSASSA-PKCS1-v1_5 schemes and the SHA-1 schemes can not be used to sign a TLS 1.3
     * handshake so they must not select a certificate.
     */
    @Test
    public void testSchemeNotPermittedForHandshakeIsSkipped() {
        Assert.assertEquals(Type.EC, select(SignatureScheme.rsa_pkcs1_sha256, SignatureScheme.ecdsa_secp256r1_sha256));
        Assert.assertEquals(Type.EC, select(SignatureScheme.rsa_pkcs1_sha384, SignatureScheme.ecdsa_secp256r1_sha256));
        Assert.assertEquals(Type.EC, select(SignatureScheme.rsa_pkcs1_sha512, SignatureScheme.ecdsa_secp256r1_sha256));
        Assert.assertEquals(Type.EC, select(SignatureScheme.rsa_pkcs1_sha1, SignatureScheme.ecdsa_secp256r1_sha256));
        Assert.assertEquals(Type.RSA, select(SignatureScheme.ecdsa_sha1, SignatureScheme.rsa_pss_rsae_sha256));
    }


    @Test
    public void testHonorCipherOrderSchemeNotPermittedForHandshakeIsSkipped() {
        sslHostConfig.setHonorCipherOrder(true);
        // The first configured certificate (RSA) can only use a scheme that is not permitted for the handshake
        Assert.assertEquals(Type.EC, select(SignatureScheme.ecdsa_secp256r1_sha256, SignatureScheme.rsa_pkcs1_sha256));
        Assert.assertEquals(Type.EC, select(SignatureScheme.rsa_pkcs1_sha256, SignatureScheme.ecdsa_secp256r1_sha256));
    }


    @Test
    public void testHonorCipherOrderSkipsUnusableCertificate() {
        sslHostConfig.setHonorCipherOrder(true);
        // The first configured certificate (RSA) has no key that can use the offered schemes
        Assert.assertEquals(Type.EC, select(SignatureScheme.rsa_pss_pss_sha256, SignatureScheme.ecdsa_secp256r1_sha256));
    }
}
