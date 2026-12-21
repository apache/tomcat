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
package org.apache.tomcat.util.net.openssl.panama;

import java.io.FileInputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.security.KeyManagementException;
import java.security.KeyStore;
import java.util.ArrayList;

import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLException;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Test;

import org.apache.catalina.core.OpenSSLLifecycleListener;
import org.apache.tomcat.util.net.SSLHostConfig;
import org.apache.tomcat.util.net.SSLHostConfig.CertificateVerification;
import org.apache.tomcat.util.net.SSLHostConfigCertificate;
import org.apache.tomcat.util.net.SSLHostConfigCertificate.Type;
import org.apache.tomcat.util.net.TesterSupport;
import org.apache.tomcat.util.openssl.openssl_h;

public class TestOpenSSLContextLifecycle {

    private static final String DESTROYED_MESSAGE = "SSL context has been destroyed";
    private static final String NOT_INITIALIZED_MESSAGE = "SSL context is not initialized";


    @BeforeClass
    public static void initOpenSSL() {
        new OpenSSLLifecycleListener();
        Assume.assumeTrue(OpenSSLLifecycleListener.isAvailable());
    }


    private static OpenSSLContext createContext(String certificateFile) throws Exception {
        SSLHostConfig sslHostConfig = new SSLHostConfig();
        sslHostConfig.setEnabledProtocols(new String[] { "TLSv1.2", "TLSv1.3" });
        SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(sslHostConfig, Type.RSA);
        if (certificateFile != null) {
            certificate.setCertificateFile(certificateFile);
        }
        return new OpenSSLContext(certificate, null);
    }


    private static OpenSSLContext createInitializedContext(CertificateVerification verification) throws Exception {
        SSLHostConfig sslHostConfig = new SSLHostConfig();
        String verificationValue = null;
        if (verification.equals(CertificateVerification.NONE)) {
            verificationValue = "none";
        } else if (verification.equals(CertificateVerification.OPTIONAL)) {
            verificationValue = "optional";
        } else if (verification.equals(CertificateVerification.OPTIONAL_NO_CA)) {
            verificationValue = "optionalNoCA";
        } else if (verification.equals(CertificateVerification.REQUIRED)) {
            verificationValue = "required";
        }
        sslHostConfig.setCertificateVerification(verificationValue);

        KeyStore keyStore = KeyStore.getInstance("JKS");
        try (InputStream input = new FileInputStream(TesterSupport.LOCALHOST_RSA_JKS)) {
            keyStore.load(input, TesterSupport.JKS_PASS.toCharArray());
        }
        SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(sslHostConfig, Type.UNDEFINED);
        certificate.setCertificateKeystore(keyStore);
        certificate.setCertificateKeystoreType("JKS");
        certificate.setCertificateKeystorePassword(TesterSupport.JKS_PASS);
        sslHostConfig.addCertificate(certificate);

        OpenSSLUtil util = new OpenSSLUtil(certificate);
        sslHostConfig.setEnabledProtocols(util.getEnabledProtocols());
        sslHostConfig.setEnabledCiphers(util.getEnabledCiphers());
        return (OpenSSLContext) util.createSSLContext(new ArrayList<>());
    }


    private static int getCertificateVerifyMode(OpenSSLEngine engine) throws Exception {
        Field stateField = OpenSSLEngine.class.getDeclaredField("state");
        stateField.setAccessible(true);
        Object state = stateField.get(engine);
        Field modeField = state.getClass().getDeclaredField("certificateVerifyMode");
        modeField.setAccessible(true);
        return modeField.getInt(state);
    }


    private static SSLHostConfig getSslHostConfig(OpenSSLContext context) throws Exception {
        Field field = OpenSSLContext.class.getDeclaredField("sslHostConfig");
        field.setAccessible(true);
        return (SSLHostConfig) field.get(context);
    }


    private static String getFallbackApplicationProtocol(OpenSSLEngine engine) throws Exception {
        Field field = OpenSSLEngine.class.getDeclaredField("fallbackApplicationProtocol");
        field.setAccessible(true);
        return (String) field.get(engine);
    }


    private static void assertVerificationMode(CertificateVerification verification, boolean needClientAuth,
            boolean wantClientAuth, int expectedMode) throws Exception {
        OpenSSLContext context = createInitializedContext(verification);
        try {
            OpenSSLEngine engine = (OpenSSLEngine) context.createSSLEngine();
            try {
                Assert.assertEquals(needClientAuth, engine.getNeedClientAuth());
                Assert.assertEquals(wantClientAuth, engine.getWantClientAuth());
                Assert.assertEquals(expectedMode, getCertificateVerifyMode(engine));
            } finally {
                engine.shutdown();
            }
        } finally {
            context.destroy();
        }
    }


    @Test
    public void testDirectEngineUsesConfiguredVerification() throws Exception {
        assertVerificationMode(CertificateVerification.NONE, false, false, openssl_h.SSL_VERIFY_NONE());
        assertVerificationMode(CertificateVerification.OPTIONAL, false, true, openssl_h.SSL_VERIFY_PEER());
        assertVerificationMode(CertificateVerification.OPTIONAL_NO_CA, false, true, OpenSSLContext.OPTIONAL_NO_CA);
        assertVerificationMode(CertificateVerification.REQUIRED, true, false,
                openssl_h.SSL_VERIFY_FAIL_IF_NO_PEER_CERT());
    }


    private static void assertProtocolSelectionRejected(String... protocols) {
        SSLHostConfig sslHostConfig = new SSLHostConfig();
        sslHostConfig.setEnabledProtocols(protocols);
        SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(sslHostConfig, Type.RSA);
        Assert.assertThrows(SSLException.class, () -> new OpenSSLContext(certificate, null));
    }


    @Test
    public void testEnabledProtocolControlsFallback() throws Exception {
        OpenSSLContext context = createInitializedContext(CertificateVerification.NONE);
        try {
            Assert.assertEquals("TLS", context.getEnabledProtocol());
            OpenSSLEngine engine = (OpenSSLEngine) context.createSSLEngine();
            try {
                Assert.assertEquals("TLS", getFallbackApplicationProtocol(engine));
            } finally {
                engine.shutdown();
            }

            context.setEnabledProtocol("h2");
            engine = (OpenSSLEngine) context.createSSLEngine();
            try {
                Assert.assertEquals("h2", getFallbackApplicationProtocol(engine));
            } finally {
                engine.shutdown();
            }
        } finally {
            context.destroy();
        }
    }


    @Test
    public void testUnsupportedSocketApis() throws Exception {
        OpenSSLContext context = createContext(null);
        try {
            Assert.assertThrows(UnsupportedOperationException.class, context::getServerSocketFactory);
            Assert.assertThrows(UnsupportedOperationException.class, context::getSupportedSSLParameters);
        } finally {
            context.destroy();
        }
    }


    @Test
    public void testSessionCacheSizeEnablesCache() throws Exception {
        OpenSSLContext context = createContext(null);
        try {
            OpenSSLSessionContext sessionContext = new OpenSSLSessionContext(context);
            sessionContext.setSessionCacheSize(10);
            Assert.assertTrue(sessionContext.isSessionCacheEnabled());
            Assert.assertEquals(10, sessionContext.getSessionCacheSize());
        } finally {
            context.destroy();
        }
    }


    @Test
    public void testEmptyProtocolSelectionIsRejected() {
        assertProtocolSelectionRejected();
        assertProtocolSelectionRejected("SSLv2Hello");
    }


    @Test
    public void testInitAfterFailureIsRejected() throws Exception {
        OpenSSLContext context = createContext("test/org/apache/tomcat/util/net/missing.pem");
        try {
            KeyManagementException first = Assert.assertThrows(KeyManagementException.class,
                    () -> context.init(null, null, null));
            Assert.assertNotNull(first.getCause());
            Assert.assertNull(context.getServerSessionContext());
            Assert.assertEquals(Long.valueOf(0), getSslHostConfig(context).getOpenSslContext());

            KeyManagementException exception =
                    Assert.assertThrows(KeyManagementException.class, () -> context.init(null, null, null));
            Assert.assertEquals(DESTROYED_MESSAGE, exception.getMessage());
        } finally {
            context.destroy();
        }
    }


    @Test
    public void testCreateEngineBeforeInitializationIsRejected() throws Exception {
        OpenSSLContext context = createContext(null);
        SSLEngine engine = null;
        try {
            engine = context.createSSLEngine();
            Assert.fail("Engine creation must require initialization");
        } catch (IllegalStateException e) {
            Assert.assertEquals(NOT_INITIALIZED_MESSAGE, e.getMessage());
        } finally {
            if (engine != null) {
                ((OpenSSLEngine) engine).shutdown();
            }
            context.destroy();
        }
    }


    @Test
    public void testCreateEngineAfterDestroyIsRejected() throws Exception {
        OpenSSLContext context = createContext(null);
        context.destroy();
        IllegalStateException exception =
                Assert.assertThrows(IllegalStateException.class, context::createSSLEngine);
        Assert.assertEquals(DESTROYED_MESSAGE, exception.getMessage());
    }
}
