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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.UnrecoverableKeyException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.logging.Level;

import javax.crypto.spec.SecretKeySpec;
import javax.management.ObjectName;
import javax.net.ssl.X509KeyManager;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.unittest.TesterLogCapture;
import org.apache.tomcat.util.net.SSLHostConfigCertificate.StoreType;
import org.apache.tomcat.util.net.SSLHostConfigCertificate.Type;
import org.apache.tomcat.util.net.openssl.ciphers.Authentication;
import org.apache.tomcat.util.net.openssl.ciphers.SignatureScheme;
import org.apache.tomcat.util.res.StringManager;

public class TestSSLHostConfigCertificate {

    private static final StringManager sm = StringManager.getManager(SSLHostConfigCertificate.class);

    private static final String HOST_NAME = "host.example";

    private static final String KEY_ALIAS = "tomcat";

    /*
     * The properties that hold a text value. Each one has the value that it has when it has not been set, the name of
     * the type of configuration, if any, that it is specific to, and the type of storage, if any, that it is specific
     * to. The defaults for the key store depend on the system properties that the JVM was started with.
     */
    private static final List<Property> PROPERTIES = Arrays.asList(
            // Common
            new Property("certificateKeyPassword", null, null, null,
                    SSLHostConfigCertificate::setCertificateKeyPassword,
                    SSLHostConfigCertificate::getCertificateKeyPassword),
            new Property("certificateKeyPasswordFile", null, null, null,
                    SSLHostConfigCertificate::setCertificateKeyPasswordFile,
                    SSLHostConfigCertificate::getCertificateKeyPasswordFile),
            // JSSE
            new Property("certificateKeyAlias", null, "JSSE", null,
                    SSLHostConfigCertificate::setCertificateKeyAlias,
                    SSLHostConfigCertificate::getCertificateKeyAlias),
            new Property("certificateKeystoreFile", System.getProperty("user.home") + File.separator + ".keystore",
                    "JSSE", StoreType.KEYSTORE,
                    SSLHostConfigCertificate::setCertificateKeystoreFile,
                    SSLHostConfigCertificate::getCertificateKeystoreFile),
            new Property("certificateKeystorePassword", "changeit", "JSSE", StoreType.KEYSTORE,
                    SSLHostConfigCertificate::setCertificateKeystorePassword,
                    SSLHostConfigCertificate::getCertificateKeystorePassword),
            new Property("certificateKeystorePasswordFile", null, "JSSE", StoreType.KEYSTORE,
                    SSLHostConfigCertificate::setCertificateKeystorePasswordFile,
                    SSLHostConfigCertificate::getCertificateKeystorePasswordFile),
            new Property("certificateKeystoreProvider", System.getProperty("javax.net.ssl.keyStoreProvider"),
                    "JSSE", StoreType.KEYSTORE,
                    SSLHostConfigCertificate::setCertificateKeystoreProvider,
                    SSLHostConfigCertificate::getCertificateKeystoreProvider),
            new Property("certificateKeystoreType", System.getProperty("javax.net.ssl.keyStoreType", "JKS"),
                    "JSSE", StoreType.KEYSTORE,
                    SSLHostConfigCertificate::setCertificateKeystoreType,
                    SSLHostConfigCertificate::getCertificateKeystoreType),
            // PEM files
            new Property("certificateChainFile", null, null, StoreType.PEM,
                    SSLHostConfigCertificate::setCertificateChainFile,
                    SSLHostConfigCertificate::getCertificateChainFile),
            new Property("certificateFile", null, null, StoreType.PEM,
                    SSLHostConfigCertificate::setCertificateFile,
                    SSLHostConfigCertificate::getCertificateFile),
            new Property("certificateKeyFile", null, null, StoreType.PEM,
                    SSLHostConfigCertificate::setCertificateKeyFile,
                    SSLHostConfigCertificate::getCertificateKeyFile));


    @Test
    public void testDefaultValues() throws Exception {
        SSLHostConfigCertificate certificate = new SSLHostConfigCertificate();

        Assert.assertNull(certificate.getSSLHostConfig());
        Assert.assertEquals(Type.UNDEFINED, certificate.getType());
        for (Property property : PROPERTIES) {
            Assert.assertEquals(property.name, property.defaultValue, property.getter.apply(certificate));
        }
        Assert.assertEquals(KEY_ALIAS, certificate.getCertificateKeyAliasOrDefault());
        Assert.assertNull(certificate.getStoreType());
        Assert.assertNull(certificate.getSslContext());
        Assert.assertNull(certificate.getSslContextGenerated());
        Assert.assertNull(certificate.getObjectName());
        Assert.assertNull(certificate.getCertificateKeyManager());
        Assert.assertNull(certificate.getCertificateKeystoreInternal());
        Assert.assertNull(certificate.getCertificateKeystore());
    }


    @Test
    public void testHostConfigAndType() {
        SSLHostConfig hc = new SSLHostConfig();
        for (Type type : Type.values()) {
            SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(hc, type);
            Assert.assertSame(hc, certificate.getSSLHostConfig());
            Assert.assertEquals(type, certificate.getType());
        }
        // A certificate does not fix the type of the configuration until one of its properties does
        Assert.assertNull(hc.getConfigType());
    }


    @Test
    public void testPropertyIsStored() {
        for (Property property : PROPERTIES) {
            SSLHostConfig hc = new SSLHostConfig();
            SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(hc, Type.RSA);

            try (TesterLogCapture hostLog = new TesterLogCapture(SSLHostConfig.class, Level.WARNING);
                    TesterLogCapture log = new TesterLogCapture(SSLHostConfigCertificate.class, Level.WARNING)) {
                property.setter.accept(certificate, property.value());
                Assert.assertEquals(property.name, Collections.emptyList(), hostLog.getMessages());
                Assert.assertEquals(property.name, Collections.emptyList(), log.getMessages());
            }

            // Only this property changes
            for (Property other : PROPERTIES) {
                String expected = other == property ? property.value() : other.defaultValue;
                Assert.assertEquals(property.name + " " + other.name, expected, other.getter.apply(certificate));
            }
            Assert.assertEquals(property.name, property.configType, hc.getConfigType());
            Assert.assertEquals(property.name, property.storeType, certificate.getStoreType());

            // The value can be removed. The default value does not come back.
            property.setter.accept(certificate, null);
            Assert.assertNull(property.name, property.getter.apply(certificate));
            Assert.assertEquals(property.name, property.storeType, certificate.getStoreType());
        }
    }


    @Test
    public void testStoreTypeMismatch() {
        for (Property first : PROPERTIES) {
            if (first.storeType == null) {
                continue;
            }
            for (Property second : PROPERTIES) {
                String description = first.name + " " + second.name;
                SSLHostConfig hc = new SSLHostConfig();
                hc.setHostName(HOST_NAME);
                SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(hc, Type.RSA);
                first.setter.accept(certificate, first.value());

                // The first type of storage is kept. A property for the other type is reported.
                List<String> expected = new ArrayList<>();
                if (second.storeType != null && second.storeType != first.storeType) {
                    expected.add(message("sslHostConfigCertificate.mismatch", "Certificate." + second.name, HOST_NAME,
                            second.storeType.name(), first.storeType.name()));
                }
                try (TesterLogCapture log = new TesterLogCapture(SSLHostConfigCertificate.class, Level.WARNING)) {
                    second.setter.accept(certificate, second.value());
                    Assert.assertEquals(description, expected, log.getMessages());
                }
                Assert.assertEquals(description, first.storeType, certificate.getStoreType());

                // The value is stored
                Assert.assertEquals(description, second.value(), second.getter.apply(certificate));
            }
        }
    }


    @Test
    public void testConfigTypeMismatch() {
        for (Property property : PROPERTIES) {
            SSLHostConfig hc = new SSLHostConfig();
            hc.setHostName(HOST_NAME);
            hc.setProperty("first", SSLHostConfig.Type.OPENSSL);
            SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(hc, Type.RSA);

            // A property that is specific to JSSE is reported with the name that it has in the configuration
            List<String> expected = new ArrayList<>();
            if ("JSSE".equals(property.configType)) {
                expected.add(message("sslHostConfig.mismatch", "Certificate." + property.name, HOST_NAME, "JSSE",
                        "OPENSSL"));
            }
            try (TesterLogCapture hostLog = new TesterLogCapture(SSLHostConfig.class, Level.WARNING)) {
                property.setter.accept(certificate, property.value());
                Assert.assertEquals(property.name, expected, hostLog.getMessages());
            }
            Assert.assertEquals(property.name, "OPENSSL", hc.getConfigType());

            // The value is stored
            Assert.assertEquals(property.name, property.value(), property.getter.apply(certificate));
        }
    }


    @Test
    public void testSslContext() {
        SSLHostConfig hc = new SSLHostConfig();
        SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(hc, Type.RSA);
        SSLContext provided = createSSLContext("provided");
        SSLContext generated = createSSLContext("generated");

        certificate.setSslContextGenerated(generated);
        Assert.assertSame(generated, certificate.getSslContext());
        Assert.assertSame(generated, certificate.getSslContextGenerated());

        // A context that is provided is used in preference to the one that is generated from the configuration
        certificate.setSslContext(provided);
        Assert.assertSame(provided, certificate.getSslContext());
        Assert.assertSame(generated, certificate.getSslContextGenerated());

        certificate.setSslContextGenerated(null);
        Assert.assertSame(provided, certificate.getSslContext());
        Assert.assertNull(certificate.getSslContextGenerated());

        certificate.setSslContextGenerated(generated);
        certificate.setSslContext(null);
        Assert.assertSame(generated, certificate.getSslContext());

        Assert.assertNull(hc.getConfigType());
        Assert.assertNull(certificate.getStoreType());
    }


    @Test
    public void testObjectNameAndKeyManager() throws Exception {
        SSLHostConfig hc = new SSLHostConfig();
        SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(hc, Type.RSA);

        ObjectName objectName = new ObjectName("Tomcat:type=SSLHostConfigCertificate,name=test");
        certificate.setObjectName(objectName);
        Assert.assertSame(objectName, certificate.getObjectName());

        X509KeyManager keyManager = new TesterKeyManager();
        certificate.setCertificateKeyManager(keyManager);
        Assert.assertSame(keyManager, certificate.getCertificateKeyManager());

        Assert.assertNull(hc.getConfigType());
        Assert.assertNull(certificate.getStoreType());
    }


    @Test
    public void testCertificateKeyAliasOrDefault() {
        SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(new SSLHostConfig(), Type.RSA);
        Assert.assertEquals(KEY_ALIAS, certificate.getCertificateKeyAliasOrDefault());

        certificate.setCertificateKeyAlias("other");
        Assert.assertEquals("other", certificate.getCertificateKeyAliasOrDefault());

        certificate.setCertificateKeyAlias(null);
        Assert.assertEquals(KEY_ALIAS, certificate.getCertificateKeyAliasOrDefault());
    }


    @Test
    public void testKeystoreProvided() throws Exception {
        SSLHostConfig hc = new SSLHostConfig();
        SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(hc, Type.RSA);
        KeyStore provided = KeyStore.getInstance("PKCS12");

        // A key store that is provided is JSSE configuration and it is used as it is
        try (TesterLogCapture hostLog = new TesterLogCapture(SSLHostConfig.class, Level.WARNING);
                TesterLogCapture log = new TesterLogCapture(SSLHostConfigCertificate.class, Level.WARNING)) {
            certificate.setCertificateKeystore(provided);
            Assert.assertEquals(Collections.emptyList(), hostLog.getMessages());
            Assert.assertEquals(Collections.emptyList(), log.getMessages());
        }
        Assert.assertSame(provided, certificate.getCertificateKeystore());
        Assert.assertSame(provided, certificate.getCertificateKeystoreInternal());
        Assert.assertEquals("JSSE", hc.getConfigType());
        Assert.assertEquals(StoreType.KEYSTORE, certificate.getStoreType());

        // The type is taken from the key store
        Assert.assertEquals("PKCS12", certificate.getCertificateKeystoreType());
        certificate.setCertificateKeystoreType("JKS");
        certificate.setCertificateKeystore(provided);
        Assert.assertEquals("PKCS12", certificate.getCertificateKeystoreType());

        // When the key store is removed, the file is used again and the type is kept
        certificate.setCertificateKeystoreFile(path(TesterSupport.LOCALHOST_RSA_JKS));
        certificate.setCertificateKeystorePassword(TesterSupport.JKS_PASS);
        certificate.setCertificateKeystore(null);
        Assert.assertNull(certificate.getCertificateKeystoreInternal());
        Assert.assertEquals("PKCS12", certificate.getCertificateKeystoreType());
        setKeystoreFormat(certificate, "JKS");
        Assert.assertEquals(Collections.singletonList(KEY_ALIAS),
                Collections.list(certificate.getCertificateKeystore().aliases()));
    }


    @Test
    public void testKeystoreProvidedWithPemFiles() throws Exception {
        SSLHostConfig hc = new SSLHostConfig();
        hc.setHostName(HOST_NAME);
        SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(hc, Type.RSA);
        certificate.setCertificateFile(path(TesterSupport.LOCALHOST_RSA_CERT_PEM));
        KeyStore provided = KeyStore.getInstance("JKS");

        // The key store is reported as configuration for the other type of storage, by the property for its type
        try (TesterLogCapture log = new TesterLogCapture(SSLHostConfigCertificate.class, Level.WARNING)) {
            certificate.setCertificateKeystore(provided);
            Assert.assertEquals(Collections.singletonList(message("sslHostConfigCertificate.mismatch",
                    "Certificate.certificateKeystoreType", HOST_NAME, "KEYSTORE", "PEM")), log.getMessages());
        }
        Assert.assertEquals(StoreType.PEM, certificate.getStoreType());

        // It is still provided to the code that creates the key managers
        Assert.assertSame(provided, certificate.getCertificateKeystore());
    }


    @Test
    public void testKeystoreFromFile() throws Exception {
        SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(new SSLHostConfig(), Type.RSA);
        certificate.setCertificateKeystoreFile(path(TesterSupport.LOCALHOST_RSA_JKS));
        setKeystoreFormat(certificate, "JKS");
        certificate.setCertificateKeystorePassword(TesterSupport.JKS_PASS);

        KeyStore keystore = certificate.getCertificateKeystore();
        Assert.assertEquals(Collections.singletonList(KEY_ALIAS), Collections.list(keystore.aliases()));
        Assert.assertTrue(keystore.isKeyEntry(KEY_ALIAS));

        // The file is read each time, so that a file that has changed is used when the TLS configuration is reloaded
        Assert.assertNotSame(keystore, certificate.getCertificateKeystore());
        Assert.assertNull(certificate.getCertificateKeystoreInternal());

        // The password is used
        certificate.setCertificateKeystorePassword("not-the-password");
        try {
            certificate.getCertificateKeystore();
            Assert.fail("A key store was read with a password that is not its password");
        } catch (IOException ioe) {
            Assert.assertTrue(ioe.getCause() instanceof UnrecoverableKeyException);
        }
    }


    @Test
    public void testKeystorePasswordFile() throws Exception {
        SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(new SSLHostConfig(), Type.RSA);
        certificate.setCertificateKeystoreFile(path(TesterSupport.LOCALHOST_RSA_JKS));
        setKeystoreFormat(certificate, "JKS");

        // The password in the file is used in preference to the password
        certificate.setCertificateKeystorePassword("not-the-password");
        certificate.setCertificateKeystorePasswordFile(path(TesterSupport.JKS_PASS_FILE));
        Assert.assertEquals(Collections.singletonList(KEY_ALIAS),
                Collections.list(certificate.getCertificateKeystore().aliases()));

        // A file that holds the password of the key, which is not the password of the key store
        certificate.setCertificateKeystorePassword(TesterSupport.JKS_PASS);
        certificate.setCertificateKeystorePasswordFile(path(TesterSupport.JKS_KEY_PASS_FILE));
        try {
            certificate.getCertificateKeystore();
            Assert.fail("A key store was read with a password file that does not hold its password");
        } catch (IOException ioe) {
            Assert.assertTrue(ioe.getCause() instanceof UnrecoverableKeyException);
        }
    }


    @Test
    public void testKeystoreCannotBeRead() throws Exception {
        SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(new SSLHostConfig(), Type.RSA);
        setKeystoreFormat(certificate, "JKS");
        certificate.setCertificateKeystorePassword(TesterSupport.JKS_PASS);

        certificate.setCertificateKeystoreFile(path(TesterSupport.SSL_DIR + "does-not-exist.jks"));
        try {
            certificate.getCertificateKeystore();
            Assert.fail("A key store was created from a file that does not exist");
        } catch (FileNotFoundException fnfe) {
            // Expected
        }

        // Not a key store
        certificate.setCertificateKeystoreFile(path(TesterSupport.LOCALHOST_RSA_CERT_PEM));
        try {
            certificate.getCertificateKeystore();
            Assert.fail("A key store was created from a file that is not a key store");
        } catch (IOException ioe) {
            Assert.assertFalse(ioe.getCause() instanceof UnrecoverableKeyException);
        }

        // A type and a provider that do not exist. The file can be read until one of them is configured.
        certificate.setCertificateKeystoreFile(path(TesterSupport.LOCALHOST_RSA_JKS));
        Assert.assertNotNull(certificate.getCertificateKeystore());
        try (TesterLogCapture utilLog = new TesterLogCapture(SSLUtilBase.class, Level.SEVERE)) {
            certificate.setCertificateKeystoreType("no-such-type");
            try {
                certificate.getCertificateKeystore();
                Assert.fail("A key store was created with a type that does not exist");
            } catch (IOException ioe) {
                // Expected
            }
            certificate.setCertificateKeystoreType("JKS");
            certificate.setCertificateKeystoreProvider("no-such-provider");
            try {
                certificate.getCertificateKeystore();
                Assert.fail("A key store was created with a provider that does not exist");
            } catch (IOException ioe) {
                // Expected
            }
            Assert.assertEquals(2, utilLog.getMessages().size());
        }
    }


    @Test
    public void testKeystoreTypeIsUsed() throws Exception {
        // A key store in a format that can only be read when the configured type is used
        File tempDir = new File(System.getProperty("tomcat.test.temp", "output/tmp"));
        Assert.assertTrue(tempDir.mkdirs() || tempDir.isDirectory());
        File file = File.createTempFile("keystore", ".jceks", tempDir);
        try {
            KeyStore jceks = KeyStore.getInstance("JCEKS");
            jceks.load(null, null);
            jceks.setKeyEntry("test", new SecretKeySpec(new byte[16], "AES"), "password".toCharArray(), null);
            try (OutputStream os = new FileOutputStream(file)) {
                jceks.store(os, "password".toCharArray());
            }

            SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(new SSLHostConfig(), Type.RSA);
            certificate.setCertificateKeystoreFile(file.getAbsolutePath());
            certificate.setCertificateKeystorePassword("password");
            setKeystoreFormat(certificate, "JCEKS");
            Assert.assertEquals(Collections.singletonList("test"),
                    Collections.list(certificate.getCertificateKeystore().aliases()));

            setKeystoreFormat(certificate, "JKS");
            try {
                certificate.getCertificateKeystore();
                Assert.fail("A key store was read with a type that is not its type");
            } catch (IOException ioe) {
                // Expected
            }
        } finally {
            Assert.assertTrue(file.delete());
        }
    }


    @Test
    public void testKeystoreNotUsedWithPemFiles() throws Exception {
        SSLHostConfig hc = new SSLHostConfig();
        hc.setHostName(HOST_NAME);
        SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(hc, Type.RSA);
        certificate.setCertificateFile(path(TesterSupport.LOCALHOST_RSA_CERT_PEM));
        certificate.setCertificateKeyFile(path(TesterSupport.LOCALHOST_RSA_KEY_PEM));
        Assert.assertNull(certificate.getCertificateKeystore());

        // A key store that is configured after the PEM files is not used. Each of its four properties is reported.
        try (TesterLogCapture log = new TesterLogCapture(SSLHostConfigCertificate.class, Level.WARNING)) {
            certificate.setCertificateKeystoreFile(path(TesterSupport.LOCALHOST_RSA_JKS));
            setKeystoreFormat(certificate, "JKS");
            certificate.setCertificateKeystorePassword(TesterSupport.JKS_PASS);
            Assert.assertEquals(4, log.getMessages().size());
        }
        Assert.assertNull(certificate.getCertificateKeystore());
    }


    @Test
    public void testChooseServerAlias() {
        Map<Type,String> keyTypes = new EnumMap<>(Type.class);
        keyTypes.put(Type.RSA, "RSA");
        keyTypes.put(Type.DSA, "DSA");
        keyTypes.put(Type.EC, "EC");
        keyTypes.put(Type.MLDSA, "ML-DSA");

        for (Map.Entry<Type,String> entry : keyTypes.entrySet()) {
            SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(new SSLHostConfig(), entry.getKey());
            String keyType = entry.getValue();

            // Only the type of key of the certificate is requested
            TesterKeyManager keyManager = new TesterKeyManager("RSA", "DSA", "EC", "ML-DSA");
            Assert.assertEquals("alias-" + keyType, certificate.chooseServerAlias(keyManager));
            Assert.assertEquals(Collections.singletonList(keyType), keyManager.getRequestedKeyTypes());

            // No key of that type
            List<String> others = new ArrayList<>(keyTypes.values());
            others.remove(keyType);
            keyManager = new TesterKeyManager(others.toArray(new String[0]));
            Assert.assertNull(certificate.chooseServerAlias(keyManager));
            Assert.assertEquals(Collections.singletonList(keyType), keyManager.getRequestedKeyTypes());
        }
    }


    @Test
    public void testChooseServerAliasUndefinedType() {
        SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(new SSLHostConfig(), Type.UNDEFINED);

        // Each type of key is requested until the key manager provides an alias
        TesterKeyManager keyManager = new TesterKeyManager("RSA", "DSA", "EC", "ML-DSA");
        Assert.assertEquals("alias-RSA", certificate.chooseServerAlias(keyManager));
        Assert.assertEquals(Collections.singletonList("RSA"), keyManager.getRequestedKeyTypes());

        keyManager = new TesterKeyManager("EC", "ML-DSA");
        Assert.assertEquals("alias-EC", certificate.chooseServerAlias(keyManager));
        Assert.assertEquals(Arrays.asList("RSA", "DSA", "EC"), keyManager.getRequestedKeyTypes());

        keyManager = new TesterKeyManager("ML-DSA");
        Assert.assertEquals("alias-ML-DSA", certificate.chooseServerAlias(keyManager));
        Assert.assertEquals(Arrays.asList("RSA", "DSA", "EC", "ML-DSA"), keyManager.getRequestedKeyTypes());

        // No key at all
        keyManager = new TesterKeyManager();
        Assert.assertNull(certificate.chooseServerAlias(keyManager));
        Assert.assertEquals(Arrays.asList("RSA", "DSA", "EC", "ML-DSA"), keyManager.getRequestedKeyTypes());
    }


    @Test
    public void testTypeKeyType() {
        Assert.assertEquals("RSA", Type.RSA.getKeyType());
        Assert.assertEquals("DSA", Type.DSA.getKeyType());
        Assert.assertEquals("EC", Type.EC.getKeyType());
        Assert.assertEquals("ML-DSA", Type.MLDSA.getKeyType());

        // The type of key is not the name that is used in the configuration
        Assert.assertEquals("MLDSA", Type.MLDSA.toString());
        Assert.assertSame(Type.MLDSA, Type.valueOf("MLDSA"));
    }


    @Test
    public void testTypeAuthentication() {
        Map<Type,Set<Authentication>> expected = new EnumMap<>(Type.class);
        expected.put(Type.UNDEFINED, EnumSet.noneOf(Authentication.class));
        expected.put(Type.RSA, EnumSet.of(Authentication.RSA));
        expected.put(Type.DSA, EnumSet.of(Authentication.DSS, Authentication.EdDSA));
        expected.put(Type.EC, EnumSet.of(Authentication.ECDH, Authentication.ECDSA));
        expected.put(Type.MLDSA, EnumSet.of(Authentication.MLDSA));

        for (Type type : Type.values()) {
            for (Authentication authentication : Authentication.values()) {
                Assert.assertEquals(type + " " + authentication,
                        Boolean.valueOf(expected.get(type).contains(authentication)),
                        Boolean.valueOf(type.isCompatibleWith(authentication)));
            }
        }
    }


    @Test
    public void testTypeSignatureScheme() {
        // One signature scheme for each type of certificate
        assertCompatibleType(Type.RSA, SignatureScheme.rsa_pss_rsae_sha256);
        assertCompatibleType(Type.DSA, SignatureScheme.ed25519);
        assertCompatibleType(Type.EC, SignatureScheme.ecdsa_secp256r1_sha256);
        assertCompatibleType(Type.MLDSA, SignatureScheme.mldsa65);

        // Every signature scheme is treated as its type of authentication is treated
        for (SignatureScheme scheme : SignatureScheme.values()) {
            for (Type type : Type.values()) {
                Assert.assertEquals(type + " " + scheme, Boolean.valueOf(type.isCompatibleWith(scheme.getAuth())),
                        Boolean.valueOf(type.isCompatibleWith(scheme)));
            }
        }
    }


    @Test
    public void testSerialization() throws Exception {
        SSLHostConfig hc = new SSLHostConfig();
        hc.setHostName(HOST_NAME);
        SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(hc, Type.EC);
        ObjectName objectName = new ObjectName("Tomcat:type=SSLHostConfigCertificate,name=test");
        certificate.setObjectName(objectName);
        certificate.setSslContext(createSSLContext("provided"));
        certificate.setSslContextGenerated(createSSLContext("generated"));
        certificate.setCertificateKeyManager(new TesterKeyManager());
        certificate.setCertificateKeystore(KeyStore.getInstance("JKS"));
        // The three properties for PEM files are reported because a key store is used
        try (TesterLogCapture log = new TesterLogCapture(SSLHostConfigCertificate.class, Level.WARNING)) {
            for (Property property : PROPERTIES) {
                property.setter.accept(certificate, property.value());
            }
            Assert.assertEquals(3, log.getMessages().size());
        }

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream oos = new ObjectOutputStream(bytes)) {
            oos.writeObject(certificate);
        }
        SSLHostConfigCertificate copy;
        try (ObjectInputStream ois = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            copy = (SSLHostConfigCertificate) ois.readObject();
        }

        // The configuration is kept
        Assert.assertEquals(Type.EC, copy.getType());
        Assert.assertEquals(HOST_NAME, copy.getSSLHostConfig().getHostName());
        Assert.assertEquals("JSSE", copy.getSSLHostConfig().getConfigType());
        Assert.assertEquals(objectName, copy.getObjectName());
        Assert.assertEquals(StoreType.KEYSTORE, copy.getStoreType());
        for (Property property : PROPERTIES) {
            Assert.assertEquals(property.name, property.value(), property.getter.apply(copy));
        }

        // The objects that were created from the configuration, or provided in place of it, are not
        Assert.assertNull(copy.getSslContext());
        Assert.assertNull(copy.getSslContextGenerated());
        Assert.assertNull(copy.getCertificateKeyManager());
        Assert.assertNull(copy.getCertificateKeystoreInternal());
    }


    private static void assertCompatibleType(Type expected, SignatureScheme scheme) {
        for (Type type : Type.values()) {
            Assert.assertEquals(type + " " + scheme, Boolean.valueOf(type == expected),
                    Boolean.valueOf(type.isCompatibleWith(scheme)));
        }
    }


    /*
     * Configures the type of the key store and the provider of that type. If they are not configured, the defaults
     * depend on the system properties that the JVM was started with.
     */
    private static void setKeystoreFormat(SSLHostConfigCertificate certificate, String type)
            throws KeyStoreException {
        certificate.setCertificateKeystoreType(type);
        certificate.setCertificateKeystoreProvider(KeyStore.getInstance(type).getProvider().getName());
    }


    private static String path(String file) {
        return new File(file).getAbsolutePath();
    }


    /*
     * Provides the expected text of a message. A key that is not in the resource file gives null, or the key if there
     * are arguments, in the code that is tested as well as here. Fail, so that a test cannot pass for that reason.
     */
    private static String message(String key, Object... args) {
        String message = args.length == 0 ? sm.getString(key) : sm.getString(key, args);
        Assert.assertNotNull(key, message);
        Assert.assertNotEquals(key, message);
        return message;
    }


    /*
     * Provides a context that can be told apart from another one. It cannot be used.
     */
    private static SSLContext createSSLContext(String name) {
        return (SSLContext) Proxy.newProxyInstance(SSLContext.class.getClassLoader(),
                new Class<?>[] { SSLContext.class }, (proxy, method, args) -> {
                    if ("toString".equals(method.getName())) {
                        return name;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }


    private static final class Property {

        private final String name;
        private final String defaultValue;
        private final String configType;
        private final StoreType storeType;
        private final BiConsumer<SSLHostConfigCertificate,String> setter;
        private final Function<SSLHostConfigCertificate,String> getter;

        Property(String name, String defaultValue, String configType, StoreType storeType,
                BiConsumer<SSLHostConfigCertificate,String> setter,
                Function<SSLHostConfigCertificate,String> getter) {
            this.name = name;
            this.defaultValue = defaultValue;
            this.configType = configType;
            this.storeType = storeType;
            this.setter = setter;
            this.getter = getter;
        }

        /*
         * A value that no other property has, and that is not a default value.
         */
        String value() {
            return "value-of-" + name;
        }
    }
}
