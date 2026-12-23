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

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.net.Socket;
import java.security.KeyStore;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.Set;

import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContextSpi;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLServerSocketFactory;
import javax.net.ssl.SSLSessionContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.net.ssl.X509KeyManager;
import javax.net.ssl.X509TrustManager;

import org.junit.Assert;
import org.junit.Test;

public class TestSSLContextWrapper {

    private static final char[] PASSWORD = TesterSupport.JKS_PASS.toCharArray();

    private static final String ENGINE_KEYSTORE = "test/org/apache/tomcat/util/net/localhost-rsa-serverauth.jks";
    private static final String SOCKET_KEYSTORE = "test/org/apache/tomcat/util/net/localhost-rsa-serverauth2.jks";

    private static final X509Certificate[] ACCEPTED_ISSUERS = new X509Certificate[0];

    private static final X509TrustManager TRUST = new X509TrustManager() {
        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) {
            // No-op: the test never validates a peer.
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {
            // No-op: the test never validates a peer.
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return ACCEPTED_ISSUERS;
        }
    };

    /*
     * A key manager that deliberately disagrees between the socket and engine server-alias callbacks, as the JDK
     * contract permits. The engine callback reflects the alias an SSLEngine handshake actually serves.
     */
    private static final class SplitKeyManager extends X509ExtendedKeyManager {
        private final X509KeyManager delegate;

        SplitKeyManager(X509KeyManager delegate) {
            this.delegate = delegate;
        }

        @Override
        public String chooseServerAlias(String keyType, Principal[] issuers, Socket socket) {
            return "RSA".equals(keyType) ? "socket" : null;
        }

        @Override
        public String chooseEngineServerAlias(String keyType, Principal[] issuers, SSLEngine engine) {
            return "RSA".equals(keyType) ? "engine" : null;
        }

        @Override
        public X509Certificate[] getCertificateChain(String alias) {
            return delegate.getCertificateChain(alias);
        }

        @Override
        public PrivateKey getPrivateKey(String alias) {
            return delegate.getPrivateKey(alias);
        }

        @Override
        public String[] getServerAliases(String keyType, Principal[] issuers) {
            return delegate.getServerAliases(keyType, issuers);
        }

        @Override
        public String[] getClientAliases(String keyType, Principal[] issuers) {
            return delegate.getClientAliases(keyType, issuers);
        }

        @Override
        public String chooseClientAlias(String[] keyType, Principal[] issuers, Socket socket) {
            return delegate.chooseClientAlias(keyType, issuers, socket);
        }
    }

    private static void copyKey(KeyStore target, String alias, String keystoreFile) throws Exception {
        KeyStore source = KeyStore.getInstance("JKS");
        try (InputStream is = new FileInputStream(new File(keystoreFile))) {
            source.load(is, PASSWORD);
        }
        String original = source.aliases().nextElement();
        target.setKeyEntry(alias, source.getKey(original, PASSWORD), PASSWORD, source.getCertificateChain(original));
    }

    /*
     * Tests expiry monitoring for a supplied javax.net.ssl.SSLContext whose custom key manager selects different
     * aliases for the socket and engine server-alias callbacks. Tomcat serves over an SSLEngine, so monitoring must
     * track the engine selection, not the socket one.
     */
    @Test
    public void testExpiryMonitoringTracksEngineServedCertificate() throws Exception {
        KeyStore store = KeyStore.getInstance("JKS");
        store.load(null, null);
        copyKey(store, "engine", ENGINE_KEYSTORE);
        copyKey(store, "socket", SOCKET_KEYSTORE);

        KeyManagerFactory kmf = KeyManagerFactory.getInstance("SunX509");
        kmf.init(store, PASSWORD);
        X509ExtendedKeyManager keyManager = new SplitKeyManager((X509KeyManager) kmf.getKeyManagers()[0]);

        javax.net.ssl.SSLContext jsse = javax.net.ssl.SSLContext.getInstance("TLS");
        jsse.init(new KeyManager[] { keyManager }, new TrustManager[] { TRUST }, null);

        SSLContext context = SSLUtil.createSSLContext(jsse, keyManager, TRUST);
        SSLHostConfig host = new SSLHostConfig();
        SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(host, SSLHostConfigCertificate.Type.RSA);
        certificate.setCertificateKeyAlias("engine");
        certificate.setSslContext(context);
        host.addCertificate(certificate);

        X509Certificate engineCertificate = context.getCertificateChain("engine")[0];
        X509Certificate socketCertificate = context.getCertificateChain("socket")[0];
        Assert.assertNotEquals("Fixtures must provide two distinct certificates", engineCertificate,
                socketCertificate);

        Set<X509Certificate> monitored = host.certificatesExpiringBefore(new Date(Long.MAX_VALUE));

        Assert.assertTrue("The engine-served certificate must be monitored for expiry",
                monitored.contains(engineCertificate));
        Assert.assertFalse("The socket-selected certificate must not be monitored",
                monitored.contains(socketCertificate));
    }


    @Test
    public void testRequiredArguments() throws Exception {
        javax.net.ssl.SSLContext jsse = new TesterSSLContextSpi().createSSLContext();
        X509KeyManager keyManager = new TesterKeyManager();

        Assert.assertThrows(NullPointerException.class, () -> SSLUtil.createSSLContext(null, keyManager, TRUST));
        Assert.assertThrows(NullPointerException.class, () -> SSLUtil.createSSLContext(jsse, null, TRUST));
        Assert.assertThrows(NullPointerException.class, () -> SSLUtil.createSSLContext(jsse, keyManager, null));
    }


    @Test
    public void testProvidedContextIsUsed() throws Exception {
        TesterSSLContextSpi spi = new TesterSSLContextSpi();
        SSLContext context = SSLUtil.createSSLContext(spi.createSSLContext(), new TesterKeyManager(), TRUST);

        Assert.assertSame(spi.serverSessionContext, context.getServerSessionContext());
        Assert.assertSame(spi.engine, context.createSSLEngine());
        Assert.assertSame(spi.serverSocketFactory, context.getServerSocketFactory());
        Assert.assertSame(spi.supportedParameters, context.getSupportedSSLParameters());
    }


    /*
     * The provided context is initialized when Tomcat receives it, and Tomcat does not own it.
     */
    @Test
    public void testProvidedContextIsNotInitializedAgain() throws Exception {
        TesterSSLContextSpi spi = new TesterSSLContextSpi();
        TesterKeyManager keyManager = new TesterKeyManager();
        SSLContext context = SSLUtil.createSSLContext(spi.createSSLContext(), keyManager, TRUST);

        context.init(new KeyManager[] { new TesterKeyManager() }, new TrustManager[] { TRUST }, new SecureRandom());
        context.init(null, null, null);
        Assert.assertEquals(0, spi.initCount);

        // The context can be used after it is destroyed
        context.destroy();
        Assert.assertSame(spi.engine, context.createSSLEngine());
        keyManager.setCertificateChain("served", new X509Certificate[1]);
        Assert.assertEquals(1, context.getCertificateChain("served").length);
    }


    @Test
    public void testCertificateChain() throws Exception {
        X509Certificate[] chain = new X509Certificate[1];
        TesterKeyManager keyManager = new TesterKeyManager();
        keyManager.setCertificateChain("served", chain);
        SSLContext context = SSLUtil.createSSLContext(new TesterSSLContextSpi().createSSLContext(), keyManager, TRUST);

        Assert.assertSame(chain, context.getCertificateChain("served"));
        Assert.assertNull(context.getCertificateChain("other"));
        Assert.assertEquals(Arrays.asList("served", "other"), keyManager.getRequestedAliases());
    }


    @Test
    public void testAcceptedIssuers() throws Exception {
        SSLContext context =
                SSLUtil.createSSLContext(new TesterSSLContextSpi().createSSLContext(), new TesterKeyManager(), TRUST);

        Assert.assertSame(ACCEPTED_ISSUERS, context.getAcceptedIssuers());
    }


    /*
     * The configured alias, or the default alias, is the answer. The key manager is not asked, although it has a
     * certificate chain for the configured alias and although it chooses another alias.
     */
    @Test
    public void testServedAlias() throws Exception {
        TesterKeyManager keyManager = new TesterKeyManager("RSA");
        keyManager.setCertificateChain("configured", new X509Certificate[1]);
        SSLContext context = SSLUtil.createSSLContext(new TesterSSLContextSpi().createSSLContext(), keyManager, TRUST);
        SSLHostConfigCertificate certificate =
                new SSLHostConfigCertificate(new SSLHostConfig(), SSLHostConfigCertificate.Type.RSA);

        Assert.assertEquals("tomcat", context.getServedAlias(certificate));

        certificate.setCertificateKeyAlias("configured");
        Assert.assertEquals("configured", context.getServedAlias(certificate));

        Assert.assertEquals(0, context.getServerKeyManagers(certificate).length);
        Assert.assertEquals(Collections.emptyList(), keyManager.getRequestedAliases());
        Assert.assertEquals(Collections.emptyList(), keyManager.getRequestedKeyTypes());
    }


    /*
     * Returns objects that a test can recognize and counts how many times it is initialized. The objects come from a
     * context of the JVM. The managers of that context are given, and empty, so that the defaults of the JVM are not
     * loaded.
     */
    private static final class TesterSSLContextSpi extends SSLContextSpi {

        private final SSLSessionContext serverSessionContext;
        private final SSLEngine engine;
        private final SSLServerSocketFactory serverSocketFactory;
        private final SSLParameters supportedParameters = new SSLParameters();
        private int initCount = 0;

        TesterSSLContextSpi() throws Exception {
            javax.net.ssl.SSLContext context = javax.net.ssl.SSLContext.getInstance("TLS");
            context.init(new KeyManager[0], new TrustManager[0], null);
            serverSessionContext = context.getServerSessionContext();
            engine = context.createSSLEngine();
            serverSocketFactory = context.getServerSocketFactory();
        }

        javax.net.ssl.SSLContext createSSLContext() {
            return new javax.net.ssl.SSLContext(this, null, "Tester") {
            };
        }

        @Override
        protected void engineInit(KeyManager[] km, TrustManager[] tm, SecureRandom sr) {
            initCount++;
        }

        @Override
        protected SSLSessionContext engineGetServerSessionContext() {
            return serverSessionContext;
        }

        @Override
        protected SSLEngine engineCreateSSLEngine() {
            return engine;
        }

        @Override
        protected SSLServerSocketFactory engineGetServerSocketFactory() {
            return serverSocketFactory;
        }

        @Override
        protected SSLParameters engineGetSupportedSSLParameters() {
            return supportedParameters;
        }

        @Override
        protected SSLEngine engineCreateSSLEngine(String host, int port) {
            throw new UnsupportedOperationException();
        }

        @Override
        protected SSLSocketFactory engineGetSocketFactory() {
            throw new UnsupportedOperationException();
        }

        @Override
        protected SSLSessionContext engineGetClientSessionContext() {
            throw new UnsupportedOperationException();
        }
    }
}
