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
package org.apache.tomcat.util.net;

import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Collections;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLServerSocketFactory;
import javax.net.ssl.SSLSessionContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509KeyManager;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.util.net.SSLHostConfigCertificate.Type;
import org.apache.tomcat.util.net.jsse.JSSEKeyManager;

/**
 * Tests the methods that the interface implements itself.
 */
public class TestSSLContext {

    @Test
    public void testCreateSSLEngineClientMode() throws Exception {
        SSLEngine engine = createEngine();
        engine.setUseClientMode(false);
        TesterSSLContext context = new TesterSSLContext(engine);

        Assert.assertSame(engine, context.createSSLEngine(true));
        Assert.assertTrue(engine.getUseClientMode());
        // The mode is set for the engine that is returned
        Assert.assertEquals(1, context.engineCount);
    }


    @Test
    public void testCreateSSLEngineServerMode() throws Exception {
        SSLEngine engine = createEngine();
        engine.setUseClientMode(true);
        TesterSSLContext context = new TesterSSLContext(engine);

        Assert.assertSame(engine, context.createSSLEngine(false));
        Assert.assertFalse(engine.getUseClientMode());
        // The mode is set for the engine that is returned
        Assert.assertEquals(1, context.engineCount);
    }


    @Test
    public void testServerKeyManagersDefault() {
        SSLContext context = new TesterSSLContext(null);

        Assert.assertEquals(0, context.getServerKeyManagers(createCertificate("configured")).length);
    }


    @Test
    public void testServedAliasNoKeyManager() {
        SSLContext context = new TesterSSLContext(null);

        Assert.assertEquals("configured", context.getServedAlias(createCertificate("configured")));
        Assert.assertEquals("tomcat", context.getServedAlias(createCertificate(null)));

        // An entry without a key manager is skipped
        SSLHostConfigCertificate certificate = createCertificate("configured");
        Assert.assertEquals("configured", createContext(certificate, null, null).getServedAlias(certificate));
    }


    /*
     * Tomcat did not wrap the key manager, and the key manager has the configured alias. That alias is served. The key
     * manager is not asked to choose an alias, and the key manager after it is not asked.
     */
    @Test
    public void testServedAliasConfiguredAliasHeld() {
        SSLHostConfigCertificate certificate = createCertificate("configured");
        TesterKeyManager keyManager = new TesterKeyManager("EC");
        keyManager.setCertificateChain("configured", new X509Certificate[1]);
        TesterKeyManager next = new TesterKeyManager("EC");

        Assert.assertEquals("configured", createContext(certificate, keyManager, next).getServedAlias(certificate));
        Assert.assertEquals(Collections.singletonList("configured"), keyManager.getRequestedAliases());
        Assert.assertEquals(Collections.emptyList(), keyManager.getRequestedKeyTypes());
        Assert.assertEquals(Collections.emptyList(), next.getRequestedAliases());
        Assert.assertEquals(Collections.emptyList(), next.getRequestedKeyTypes());
    }


    @Test
    public void testServedAliasDefaultAliasHeld() {
        SSLHostConfigCertificate certificate = createCertificate(null);
        TesterKeyManager keyManager = new TesterKeyManager("EC");
        keyManager.setCertificateChain("tomcat", new X509Certificate[1]);
        TesterKeyManager next = new TesterKeyManager("EC");

        Assert.assertEquals("tomcat", createContext(certificate, keyManager, next).getServedAlias(certificate));
        Assert.assertEquals(Collections.singletonList("tomcat"), keyManager.getRequestedAliases());
        Assert.assertEquals(Collections.emptyList(), keyManager.getRequestedKeyTypes());
        Assert.assertEquals(Collections.emptyList(), next.getRequestedAliases());
        Assert.assertEquals(Collections.emptyList(), next.getRequestedKeyTypes());
    }


    /*
     * Tomcat did not wrap the key manager, and the key manager does not have the configured alias. The alias that the
     * key manager chooses for the type of the certificate is served.
     */
    @Test
    public void testServedAliasConfiguredAliasNotHeld() {
        SSLHostConfigCertificate certificate = createCertificate("configured");
        TesterKeyManager keyManager = new TesterKeyManager("RSA", "EC");
        keyManager.setCertificateChain("other", new X509Certificate[1]);

        Assert.assertEquals("alias-EC", createContext(certificate, keyManager).getServedAlias(certificate));
        Assert.assertEquals(Collections.singletonList("configured"), keyManager.getRequestedAliases());
        Assert.assertEquals(Collections.singletonList("EC"), keyManager.getRequestedKeyTypes());

        // A chain without a certificate is the same as no chain
        keyManager = new TesterKeyManager("RSA", "EC");
        keyManager.setCertificateChain("configured", new X509Certificate[0]);

        Assert.assertEquals("alias-EC", createContext(certificate, keyManager).getServedAlias(certificate));
        Assert.assertEquals(Collections.singletonList("configured"), keyManager.getRequestedAliases());
        Assert.assertEquals(Collections.singletonList("EC"), keyManager.getRequestedKeyTypes());
    }


    /*
     * Tomcat wrapped the key manager and gave it the alias to serve. That alias is served, although the key manager
     * has the configured alias.
     */
    @Test
    public void testServedAliasJsseKeyManagerWithAlias() {
        SSLHostConfigCertificate certificate = createCertificate("configured");
        TesterKeyManager delegate = new TesterKeyManager("EC");
        delegate.setCertificateChain("configured", new X509Certificate[1]);
        X509KeyManager keyManager = new JSSEKeyManager(delegate, "served");

        Assert.assertEquals("served", createContext(certificate, keyManager).getServedAlias(certificate));
        Assert.assertEquals(Collections.emptyList(), delegate.getRequestedAliases());
        Assert.assertEquals(Collections.emptyList(), delegate.getRequestedKeyTypes());
    }


    /*
     * Tomcat wrapped the key manager without an alias to serve. The alias that the key manager chooses is served,
     * although the key manager has the configured alias.
     */
    @Test
    public void testServedAliasJsseKeyManagerWithoutAlias() {
        SSLHostConfigCertificate certificate = createCertificate("configured");
        TesterKeyManager delegate = new TesterKeyManager("EC");
        delegate.setCertificateChain("configured", new X509Certificate[1]);
        X509KeyManager keyManager = new JSSEKeyManager(delegate, null);

        Assert.assertEquals("alias-EC", createContext(certificate, keyManager).getServedAlias(certificate));
        Assert.assertEquals(Collections.emptyList(), delegate.getRequestedAliases());
        Assert.assertEquals(Collections.singletonList("EC"), delegate.getRequestedKeyTypes());
    }


    /*
     * The first key manager that names an alias decides. The key managers after it are not asked.
     */
    @Test
    public void testServedAliasFirstKeyManagerThatNamesAnAlias() {
        SSLHostConfigCertificate certificate = createCertificate("configured");
        TesterKeyManager first = new TesterKeyManager("RSA");
        TesterKeyManager second = new TesterKeyManager("EC");
        TesterKeyManager third = new TesterKeyManager("EC");
        third.setCertificateChain("configured", new X509Certificate[1]);
        SSLContext context = createContext(certificate, null, first, new JSSEKeyManager(second, null), third);

        Assert.assertEquals("alias-EC", context.getServedAlias(certificate));
        Assert.assertEquals(Collections.singletonList("configured"), first.getRequestedAliases());
        Assert.assertEquals(Collections.singletonList("EC"), first.getRequestedKeyTypes());
        Assert.assertEquals(Collections.emptyList(), second.getRequestedAliases());
        Assert.assertEquals(Collections.singletonList("EC"), second.getRequestedKeyTypes());
        Assert.assertEquals(Collections.emptyList(), third.getRequestedAliases());
        Assert.assertEquals(Collections.emptyList(), third.getRequestedKeyTypes());
    }


    /*
     * The configured alias, or the default alias, is used if no key manager names an alias.
     */
    @Test
    public void testServedAliasNoKeyManagerNamesAnAlias() {
        SSLHostConfigCertificate certificate = createCertificate("configured");
        TesterKeyManager first = new TesterKeyManager("RSA");
        TesterKeyManager second = new TesterKeyManager("RSA");
        SSLContext context = createContext(certificate, first, new JSSEKeyManager(second, null));

        Assert.assertEquals("configured", context.getServedAlias(certificate));
        Assert.assertEquals(Collections.singletonList("EC"), first.getRequestedKeyTypes());
        Assert.assertEquals(Collections.singletonList("EC"), second.getRequestedKeyTypes());

        certificate = createCertificate(null);
        context = createContext(certificate, new TesterKeyManager("RSA"));
        Assert.assertEquals("tomcat", context.getServedAlias(certificate));
    }


    /*
     * A certificate of the type EC, so that a test fails if the type of key is not taken from the certificate.
     */
    private static SSLHostConfigCertificate createCertificate(String alias) {
        SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(new SSLHostConfig(), Type.EC);
        if (alias != null) {
            certificate.setCertificateKeyAlias(alias);
        }
        return certificate;
    }


    /*
     * Provides a context that has the key managers for the certificate, and for no other certificate.
     */
    private static SSLContext createContext(SSLHostConfigCertificate expected, X509KeyManager... keyManagers) {
        return new TesterSSLContext(null) {
            @Override
            public X509KeyManager[] getServerKeyManagers(SSLHostConfigCertificate certificate) {
                Assert.assertSame(expected, certificate);
                return keyManagers;
            }
        };
    }


    /*
     * Provides an engine of the JVM. The managers are given, and empty, so that the defaults of the JVM are not loaded.
     */
    private static SSLEngine createEngine() throws Exception {
        javax.net.ssl.SSLContext context = javax.net.ssl.SSLContext.getInstance("TLS");
        context.init(new KeyManager[0], new TrustManager[0], null);
        return context.createSSLEngine();
    }


    /*
     * Has no methods of its own apart from the ones that the interface does not implement.
     */
    private static class TesterSSLContext implements SSLContext {

        private final SSLEngine engine;
        private int engineCount = 0;

        TesterSSLContext(SSLEngine engine) {
            this.engine = engine;
        }

        @Override
        public SSLEngine createSSLEngine() {
            engineCount++;
            return engine;
        }

        @Override
        public void init(KeyManager[] kms, TrustManager[] tms, SecureRandom sr) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void destroy() {
            throw new UnsupportedOperationException();
        }

        @Override
        public SSLSessionContext getServerSessionContext() {
            throw new UnsupportedOperationException();
        }

        @Override
        public SSLServerSocketFactory getServerSocketFactory() {
            throw new UnsupportedOperationException();
        }

        @Override
        public SSLParameters getSupportedSSLParameters() {
            throw new UnsupportedOperationException();
        }

        @Override
        public X509Certificate[] getCertificateChain(String alias) {
            throw new UnsupportedOperationException();
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            throw new UnsupportedOperationException();
        }
    }
}
