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
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.SecureRandom;
import java.security.UnrecoverableKeyException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.logging.Filter;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import javax.management.ObjectName;
import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLServerSocketFactory;
import javax.net.ssl.SSLSessionContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import org.apache.tomcat.util.net.SSLHostConfig.CertificateVerification;
import org.apache.tomcat.util.net.SSLHostConfig.Type;
import org.apache.tomcat.util.net.openssl.OpenSSLConf;
import org.apache.tomcat.util.net.openssl.OpenSSLConfCmd;
import org.apache.tomcat.util.net.openssl.ciphers.Cipher;
import org.apache.tomcat.util.net.openssl.ciphers.Group;
import org.apache.tomcat.util.net.openssl.ciphers.MessageDigest;
import org.apache.tomcat.util.res.StringManager;

public class TestSSLHostConfig {

    private static final StringManager sm = StringManager.getManager(SSLHostConfig.class);

    private static final String HOST_NAME = "host.example";

    private static final String[] ALL_PROTOCOLS = { "SSLv2Hello", "TLSv1", "TLSv1.1", "TLSv1.2", "TLSv1.3" };

    private static final String[] NONE = {};

    private static final String DEFAULT_CIPHER_SUITES =
            "TLS_AES_256_GCM_SHA384:TLS_CHACHA20_POLY1305_SHA256:TLS_AES_128_GCM_SHA256";

    /*
     * The system properties that provide default values. They are removed while a test runs so that the tests do not
     * depend on how the JVM was started.
     */
    private static final String[] DEFAULT_VALUE_PROPERTIES = { "javax.net.ssl.trustStore",
            "javax.net.ssl.trustStorePassword", "javax.net.ssl.trustStoreProvider", "javax.net.ssl.trustStoreType",
            "jdk.tls.namedGroups" };

    /*
     * The properties that hold a value and return it unchanged. Each one has the value that it has when it has not
     * been set, a different value to set, and the type of configuration, if any, that it is specific to.
     */
    private static final List<Property<?>> PROPERTIES = new ArrayList<>();

    static {
        // Internal
        common("tls13RenegotiationAvailable", Boolean.FALSE, Boolean.TRUE,
                SSLHostConfig::setTls13RenegotiationAvailable, SSLHostConfig::isTls13RenegotiationAvailable);
        common("openSslConfContext", Long.valueOf(0), Long.valueOf(11), SSLHostConfig::setOpenSslConfContext,
                SSLHostConfig::getOpenSslConfContext);
        common("openSslContext", Long.valueOf(0), Long.valueOf(12), SSLHostConfig::setOpenSslContext,
                SSLHostConfig::getOpenSslContext);
        common("enabledProtocols", null, new String[] { "protocol" }, SSLHostConfig::setEnabledProtocols,
                SSLHostConfig::getEnabledProtocols);
        common("enabledCiphers", null, new String[] { "cipher" }, SSLHostConfig::setEnabledCiphers,
                SSLHostConfig::getEnabledCiphers);
        common("objectName", null, ObjectName.WILDCARD, SSLHostConfig::setObjectName, SSLHostConfig::getObjectName);

        // Common
        common("certificateRevocationListFile", null, "crl-file", SSLHostConfig::setCertificateRevocationListFile,
                SSLHostConfig::getCertificateRevocationListFile);
        common("certificateVerificationDepth", Integer.valueOf(10), Integer.valueOf(13),
                SSLHostConfig::setCertificateVerificationDepth, SSLHostConfig::getCertificateVerificationDepth);
        common("honorCipherOrder", Boolean.FALSE, Boolean.TRUE, SSLHostConfig::setHonorCipherOrder,
                SSLHostConfig::getHonorCipherOrder);
        common("hostName", "_default_", HOST_NAME, SSLHostConfig::setHostName, SSLHostConfig::getHostName);
        common("ocspEnabled", Boolean.FALSE, Boolean.TRUE, SSLHostConfig::setOcspEnabled,
                SSLHostConfig::getOcspEnabled);
        common("ocspSoftFail", Boolean.TRUE, Boolean.FALSE, SSLHostConfig::setOcspSoftFail,
                SSLHostConfig::getOcspSoftFail);
        common("ocspTimeout", Integer.valueOf(15000), Integer.valueOf(14), SSLHostConfig::setOcspTimeout,
                SSLHostConfig::getOcspTimeout);
        common("ocspVerifyFlags", Integer.valueOf(0), Integer.valueOf(15), SSLHostConfig::setOcspVerifyFlags,
                SSLHostConfig::getOcspVerifyFlags);
        common("sessionCacheSize", Integer.valueOf(-1), Integer.valueOf(16), SSLHostConfig::setSessionCacheSize,
                SSLHostConfig::getSessionCacheSize);
        common("sessionTimeout", Integer.valueOf(86400), Integer.valueOf(17), SSLHostConfig::setSessionTimeout,
                SSLHostConfig::getSessionTimeout);
        common("groups", null, "x25519", SSLHostConfig::setGroups, SSLHostConfig::getGroups);

        // JSSE
        config(Type.JSSE, "keyManagerAlgorithm", KeyManagerFactory.getDefaultAlgorithm(), "key-manager-algorithm",
                SSLHostConfig::setKeyManagerAlgorithm, SSLHostConfig::getKeyManagerAlgorithm);
        config(Type.JSSE, "revocationEnabled", Boolean.FALSE, Boolean.TRUE, SSLHostConfig::setRevocationEnabled,
                SSLHostConfig::getRevocationEnabled);
        config(Type.JSSE, "sslProtocol", "TLS", "ssl-protocol", SSLHostConfig::setSslProtocol,
                SSLHostConfig::getSslProtocol);
        trust(Type.JSSE, "trustManagerClassName", null, "trust-manager-class-name",
                SSLHostConfig::setTrustManagerClassName, SSLHostConfig::getTrustManagerClassName);
        trust(Type.JSSE, "truststoreAlgorithm", TrustManagerFactory.getDefaultAlgorithm(), "truststore-algorithm",
                SSLHostConfig::setTruststoreAlgorithm, SSLHostConfig::getTruststoreAlgorithm);
        trust(Type.JSSE, "truststoreFile", null, "truststore-file", SSLHostConfig::setTruststoreFile,
                SSLHostConfig::getTruststoreFile);
        trust(Type.JSSE, "truststorePassword", null, "truststore-password", SSLHostConfig::setTruststorePassword,
                SSLHostConfig::getTruststorePassword);
        trust(Type.JSSE, "truststoreProvider", SSLHostConfigCertificate.DEFAULT_KEYSTORE_PROVIDER,
                "truststore-provider", SSLHostConfig::setTruststoreProvider, SSLHostConfig::getTruststoreProvider);
        trust(Type.JSSE, "truststoreType", SSLHostConfigCertificate.DEFAULT_KEYSTORE_TYPE, "truststore-type",
                SSLHostConfig::setTruststoreType, SSLHostConfig::getTruststoreType);

        // OpenSSL
        config(Type.OPENSSL, "certificateRevocationListPath", null, "crl-path",
                SSLHostConfig::setCertificateRevocationListPath, SSLHostConfig::getCertificateRevocationListPath);
        trust(Type.OPENSSL, "caCertificateFile", null, "ca-file", SSLHostConfig::setCaCertificateFile,
                SSLHostConfig::getCaCertificateFile);
        trust(Type.OPENSSL, "caCertificatePath", null, "ca-path", SSLHostConfig::setCaCertificatePath,
                SSLHostConfig::getCaCertificatePath);
        config(Type.OPENSSL, "disableCompression", Boolean.TRUE, Boolean.FALSE, SSLHostConfig::setDisableCompression,
                SSLHostConfig::getDisableCompression);
        config(Type.OPENSSL, "disableSessionTickets", Boolean.FALSE, Boolean.TRUE,
                SSLHostConfig::setDisableSessionTickets, SSLHostConfig::getDisableSessionTickets);
        config(Type.OPENSSL, "insecureRenegotiation", Boolean.FALSE, Boolean.TRUE,
                SSLHostConfig::setInsecureRenegotiation, SSLHostConfig::getInsecureRenegotiation);
    }

    private final Map<String,String> savedProperties = new HashMap<>();


    @Before
    public void removeDefaultValueProperties() {
        for (String name : DEFAULT_VALUE_PROPERTIES) {
            savedProperties.put(name, System.getProperty(name));
            System.clearProperty(name);
        }
    }


    @After
    public void restoreDefaultValueProperties() {
        for (Map.Entry<String,String> entry : savedProperties.entrySet()) {
            if (entry.getValue() == null) {
                System.clearProperty(entry.getKey());
            } else {
                System.setProperty(entry.getKey(), entry.getValue());
            }
        }
    }


    @Test
    public void testCipher01() {
        SSLHostConfig hc = new SSLHostConfig();
        Cipher c = Cipher.TLS_RSA_WITH_NULL_MD5;

        // Single JSSE name
        hc.setCiphers(c.getJsseNames().iterator().next());
        Assert.assertEquals(c.getOpenSSLAlias(), hc.getCiphers());

        // TLS 1.3 should be using defaults
        Assert.assertEquals(SSLHostConfig.DEFAULT_TLS_CIPHERS_13, hc.getCipherSuites());
    }


    @Test
    public void testCipher02() {
        SSLHostConfig hc = new SSLHostConfig();
        Cipher c1 = Cipher.TLS_RSA_WITH_NULL_MD5;
        Cipher c2 = Cipher.TLS_RSA_WITH_NULL_SHA;

        // Two JSSE names
        hc.setCiphers(c1.getJsseNames().iterator().next() + "," +
                c2.getJsseNames().iterator().next());
        Assert.assertEquals(c1.getOpenSSLAlias() + ":" + c2.getOpenSSLAlias(), hc.getCiphers());

        // TLS 1.3 should be using defaults
        Assert.assertEquals(SSLHostConfig.DEFAULT_TLS_CIPHERS_13, hc.getCipherSuites());
    }


    @Test
    public void testCipher03() {
        SSLHostConfig hc = new SSLHostConfig();
        // Single OpenSSL alias
        hc.setCiphers("ALL");
        Assert.assertEquals("ALL", hc.getCiphers());

        // TLS 1.3 should be using defaults
        Assert.assertEquals(SSLHostConfig.DEFAULT_TLS_CIPHERS_13, hc.getCipherSuites());
    }


    @Test
    public void testCipher04() {
        SSLHostConfig hc = new SSLHostConfig();
        Cipher c = Cipher.TLS_RSA_WITH_NULL_MD5;

        // Single OpenSSLName name
        hc.setCiphers(c.getOpenSSLAlias());
        Assert.assertEquals(c.getOpenSSLAlias(), hc.getCiphers());

        // TLS 1.3 should be using defaults
        Assert.assertEquals(SSLHostConfig.DEFAULT_TLS_CIPHERS_13, hc.getCipherSuites());
    }


    @Test
    public void testCipher05() {
        SSLHostConfig hc = new SSLHostConfig();
        Cipher c = Cipher.TLS_AES_128_CCM_SHA256;

        // Single TLSv1.3 name - should be filtered out ...
        hc.setCiphers(c.getOpenSSLAlias());
        Assert.assertEquals("", hc.getCiphers());

        // ... and added to cipher suite list
        Assert.assertEquals(SSLHostConfig.DEFAULT_TLS_CIPHERS_13 + ":" + c.getOpenSSLAlias(), hc.getCipherSuites());
    }


    @Test
    public void testCipher06() {
        SSLHostConfig hc = new SSLHostConfig();
        Cipher c1 = Cipher.TLS_AES_128_CCM_SHA256;
        Cipher c2 = Cipher.TLS_RSA_WITH_NULL_MD5;

        // TLSv1.3 then TLSv1.2 - TLSv1.3 name should be filtered out ...
        hc.setCiphers(c1.getOpenSSLAlias() + ":" + c2.getOpenSSLAlias());
        Assert.assertEquals(c2.getOpenSSLAlias(), hc.getCiphers());

        // ... and added to cipher suite list
        Assert.assertEquals(SSLHostConfig.DEFAULT_TLS_CIPHERS_13 + ":" + c1.getOpenSSLAlias(), hc.getCipherSuites());
    }


    @Test
    public void testCipher07() {
        SSLHostConfig hc = new SSLHostConfig();
        Cipher c1 = Cipher.TLS_AES_128_CCM_SHA256;
        Cipher c2 = Cipher.TLS_RSA_WITH_NULL_MD5;

        // TLSv1.2 then TLSv1.3 - TLSv1.3 name should be filtered out ...
        hc.setCiphers(c2.getOpenSSLAlias() + ":" + c1.getOpenSSLAlias());
        Assert.assertEquals(c2.getOpenSSLAlias(), hc.getCiphers());

        // ... and added to cipher suite list
        Assert.assertEquals(SSLHostConfig.DEFAULT_TLS_CIPHERS_13 + ":" + c1.getOpenSSLAlias(), hc.getCipherSuites());
    }


    @Test
    public void testCiphersuite01() {
        SSLHostConfig hc = new SSLHostConfig();
        Cipher c = Cipher.TLS_AES_128_CCM_SHA256;

        // Single TLSv1.3 cipher suite name
        hc.setCipherSuites(c.getOpenSSLAlias());
        Assert.assertEquals(c.getOpenSSLAlias(), hc.getCipherSuites());
    }


    @Test
    public void testCiphersuite02() {
        SSLHostConfig hc = new SSLHostConfig();
        Cipher c1 = Cipher.TLS_AES_128_CCM_SHA256;
        Cipher c2 = Cipher.TLS_RSA_WITH_NULL_MD5;

        // TLSv1.3 then TLSv1.2 - TLSv1.2 name should be filtered out
        hc.setCipherSuites(c1.getOpenSSLAlias() + ":" + c2.getOpenSSLAlias());
        Assert.assertEquals(c1.getOpenSSLAlias(), hc.getCipherSuites());
    }


    @Test
    public void testCiphersuite03() {
        SSLHostConfig hc = new SSLHostConfig();
        Cipher c1 = Cipher.TLS_AES_128_CCM_SHA256;
        Cipher c2 = Cipher.TLS_RSA_WITH_NULL_MD5;

        // TLSv1.2 then TLSv1.3 - TLSv1.2 name should be filtered out
        hc.setCipherSuites(c2.getOpenSSLAlias() + ":" + c1.getOpenSSLAlias());
        Assert.assertEquals(c1.getOpenSSLAlias(), hc.getCipherSuites());
    }


    @Test
    public void testCiphersuite04() {
        SSLHostConfig hc = new SSLHostConfig();
        Cipher c1 = Cipher.TLS_AES_128_CCM_SHA256;
        Cipher c2 = Cipher.TLS_AES_256_GCM_SHA384;

        // JSSE format (comma separated) list of JSSE names. The result should be
        // an OpenSSL format (colon separated) list of OpenSSL names.
        hc.setCipherSuites(c1.getJsseNames().iterator().next() + "," +
                c2.getJsseNames().iterator().next());
        Assert.assertEquals(c1.getOpenSSLAlias() + ":" + c2.getOpenSSLAlias(), hc.getCipherSuites());
    }


    @Test
    public void testCiphersuite05() {
        SSLHostConfig hc = new SSLHostConfig();

        // Null restores the default, as it does for setCiphers()
        hc.setCipherSuites(Cipher.TLS_AES_128_CCM_SHA256.getOpenSSLAlias());
        hc.setCipherSuites(null);
        Assert.assertEquals(SSLHostConfig.DEFAULT_TLS_CIPHERS_13, hc.getCipherSuites());
        // and the derived values must be usable
        Assert.assertFalse(hc.getJsseCipherNames().isEmpty());
    }


    @Test
    public void testCiphersWithoutTls13KeepDefaultCipherSuites() {
        // Setting ciphers that do not include any TLS 1.3 cipher suites must not remove the default TLS 1.3 cipher
        // suites, whatever the format of the ciphers list
        String[] ciphersLists = { Cipher.TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256.getOpenSSLAlias(),
                Cipher.TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256.getOpenSSLAlias() + ":" +
                        Cipher.TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384.getOpenSSLAlias(),
                Cipher.TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256.getOpenSSLAlias() + "," +
                        Cipher.TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384.getOpenSSLAlias(),
                "" };

        for (String ciphersList : ciphersLists) {
            SSLHostConfig hc = new SSLHostConfig();
            hc.setCiphers(ciphersList);
            Assert.assertEquals(ciphersList, SSLHostConfig.DEFAULT_TLS_CIPHERS_13, hc.getCipherSuites());
        }
    }


    @Test
    public void testCiphersWithoutTls13KeepJsseCipherSuites() {
        SSLHostConfig hc = new SSLHostConfig();

        // A single TLS 1.2 cipher, which is not in OpenSSL (colon separated) format
        hc.setCiphers(Cipher.TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256.getOpenSSLAlias());
        String tls13Name = Cipher.TLS_AES_256_GCM_SHA384.getJsseNames().iterator().next();
        Assert.assertTrue(hc.getJsseCipherNames().contains(tls13Name));
    }


    @Test
    public void testCiphersNull() {
        SSLHostConfig hc = new SSLHostConfig();

        // Null restores the default
        hc.setCiphers(Cipher.TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256.getOpenSSLAlias());
        hc.setCiphers(null);
        Assert.assertEquals(SSLHostConfig.DEFAULT_TLS_CIPHERS_12, hc.getCiphers());
        // and the derived values must be usable
        Assert.assertFalse(hc.getCipherList().isEmpty());
        Assert.assertFalse(hc.getJsseCipherNames().isEmpty());
    }


    @Test
    public void testPreSharedKey() {
        SSLHostConfig sslHostConfig = new SSLHostConfig();
        SSLHostConfigPreSharedKey preSharedKey = new SSLHostConfigPreSharedKey(sslHostConfig);
        Assert.assertEquals("SHA256", preSharedKey.getDigest());
        Assert.assertEquals(MessageDigest.SHA256, preSharedKey.getDigestInternal());
        preSharedKey.setIdentity("test");
        preSharedKey.setKey("00010203");
        preSharedKey.setDigest("SHA256");
        sslHostConfig.addPreSharedKey(preSharedKey);

        Assert.assertSame(sslHostConfig, preSharedKey.getSSLHostConfig());
        Assert.assertEquals("test", preSharedKey.getIdentity());
        Assert.assertEquals("00010203", preSharedKey.getKey());
        Assert.assertArrayEquals(new byte[] { 0, 1, 2, 3 }, preSharedKey.getKeyInternal());
        Assert.assertEquals("SHA256", preSharedKey.getDigest());
        Assert.assertEquals(MessageDigest.SHA256, preSharedKey.getDigestInternal());
        Assert.assertSame(preSharedKey, sslHostConfig.getPreSharedKeys().iterator().next());
    }


    @Test(expected = IllegalArgumentException.class)
    public void testPreSharedKeyInvalidKey() {
        SSLHostConfigPreSharedKey preSharedKey = new SSLHostConfigPreSharedKey(null);
        preSharedKey.setKey("invalid");
    }


    @Test(expected = IllegalArgumentException.class)
    public void testPreSharedKeyInvalidDigest() {
        SSLHostConfigPreSharedKey preSharedKey = new SSLHostConfigPreSharedKey(null);
        preSharedKey.setDigest("invalid");
    }


    @Test
    public void testPreSharedKeyOnly() {
        SSLHostConfig sslHostConfig = new SSLHostConfig();
        SSLHostConfigPreSharedKey preSharedKey = new SSLHostConfigPreSharedKey(sslHostConfig);
        sslHostConfig.addPreSharedKey(preSharedKey);

        Assert.assertTrue(sslHostConfig.isPreSharedKeyOnly());

        // Creating the default certificate used to hold the SSLContext must not change the result.
        sslHostConfig.getCertificates(true);
        Assert.assertTrue(sslHostConfig.isPreSharedKeyOnly());

        SSLHostConfig withCertificate = new SSLHostConfig();
        withCertificate.addPreSharedKey(new SSLHostConfigPreSharedKey(withCertificate));
        withCertificate.addCertificate(
                new SSLHostConfigCertificate(withCertificate, SSLHostConfigCertificate.Type.UNDEFINED));
        Assert.assertFalse(withCertificate.isPreSharedKeyOnly());
    }


    @Test
    public void testSerialization() throws IOException, ClassNotFoundException {
        // Dummy OpenSSL command name/value pair
        String name = "foo";
        String value = "bar";

        // Set up the object
        SSLHostConfig sslHostConfig = new SSLHostConfig();
        OpenSSLConf openSSLConf = new OpenSSLConf();
        OpenSSLConfCmd openSSLConfCmd = new OpenSSLConfCmd();
        openSSLConfCmd.setName(name);
        openSSLConfCmd.setValue(value);
        openSSLConf.addCmd(openSSLConfCmd);
        sslHostConfig.setOpenSslConf(openSSLConf);
        SSLHostConfigPreSharedKey preSharedKey = new SSLHostConfigPreSharedKey(sslHostConfig);
        preSharedKey.setIdentity("test");
        preSharedKey.setKey("00010203");
        preSharedKey.setDigest("SHA256");
        sslHostConfig.addPreSharedKey(preSharedKey);

        // Serialize
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ObjectOutputStream oos = new ObjectOutputStream(baos);
        oos.writeObject(sslHostConfig);
        oos.close();

        // Deserialize
        ByteArrayInputStream bais = new ByteArrayInputStream(baos.toByteArray());
        ObjectInputStream ois = new ObjectInputStream(bais);
        SSLHostConfig output = (SSLHostConfig) ois.readObject();

        // Check values
        List<OpenSSLConfCmd> commands = output.getOpenSslConf().getCommands();
        Assert.assertEquals(1, commands.size());
        OpenSSLConfCmd command = commands.get(0);
        Assert.assertEquals(name, command.getName());
        Assert.assertEquals(value, command.getValue());
        SSLHostConfigPreSharedKey outputPreSharedKey = output.getPreSharedKeys().iterator().next();
        Assert.assertSame(output, outputPreSharedKey.getSSLHostConfig());
        Assert.assertEquals("test", outputPreSharedKey.getIdentity());
        Assert.assertEquals("00010203", outputPreSharedKey.getKey());
        Assert.assertEquals("SHA256", outputPreSharedKey.getDigest());
        Assert.assertArrayEquals(new byte[] { 0, 1, 2, 3 }, outputPreSharedKey.getKeyInternal());
        Assert.assertEquals(MessageDigest.SHA256, outputPreSharedKey.getDigestInternal());
    }


    @Test
    public void testDefaults() throws IOException {
        SSLHostConfig hc = new SSLHostConfig();

        for (Property<?> property : PROPERTIES) {
            Assert.assertEquals(property.name, property.defaultValue, property.get(hc));
        }

        Assert.assertEquals(CertificateVerification.NONE, hc.getCertificateVerification());
        Assert.assertEquals("NONE", hc.getCertificateVerificationAsString());
        Assert.assertFalse(hc.isCertificateVerificationDepthConfigured());
        Assert.assertEquals("HIGH:!aNULL:!eNULL:!DES:!RC4:!MD5:!kRSA", hc.getCiphers());
        Assert.assertEquals("TLS_AES_256_GCM_SHA384:TLS_CHACHA20_POLY1305_SHA256:TLS_AES_128_GCM_SHA256",
                hc.getCipherSuites());
        Assert.assertEquals(setOf(ALL_PROTOCOLS), hc.getProtocols());
        for (String protocol : ALL_PROTOCOLS) {
            Assert.assertFalse(protocol, hc.isExplicitlyRequestedProtocol(protocol));
        }
        Assert.assertNull(hc.getGroupList());
        Assert.assertNull(hc.getOpenSslConf());
        Assert.assertNull(hc.getTruststore());
        Assert.assertTrue(hc.getCertificates().isEmpty());
        Assert.assertNull(hc.getDefaultCertificate());
        Assert.assertTrue(hc.getPreSharedKeys().isEmpty());
        Assert.assertFalse(hc.isPreSharedKeyOnly());

        // The collections that are returned are the ones that the object uses. Callers depend on that.
        Assert.assertSame(hc.getProtocols(), hc.getProtocols());
        Assert.assertSame(hc.getCertificates(), hc.getCertificates(false));
        Assert.assertSame(hc.getCertificates(), hc.getCertificates(true));
        Assert.assertSame(hc.getPreSharedKeys(), hc.getPreSharedKeys());
    }


    @SuppressWarnings("deprecation")
    @Test
    public void testDefaultCipherConstants() {
        Assert.assertEquals("HIGH:!aNULL:!eNULL:!DES:!RC4:!MD5:!kRSA", SSLHostConfig.DEFAULT_TLS_CIPHERS_12);
        Assert.assertEquals("TLS_AES_256_GCM_SHA384:TLS_CHACHA20_POLY1305_SHA256:TLS_AES_128_GCM_SHA256",
                SSLHostConfig.DEFAULT_TLS_CIPHERS_13);
        Assert.assertEquals("HIGH:!aNULL:!eNULL:!DES:!RC4:!MD5:!kRSA", SSLHostConfig.DEFAULT_TLS_CIPHERS);
    }


    @Test
    public void testDefaultsFromSystemProperties() {
        System.setProperty("javax.net.ssl.trustStore", "property-file");
        System.setProperty("javax.net.ssl.trustStorePassword", "property-password");
        System.setProperty("javax.net.ssl.trustStoreProvider", "property-provider");
        System.setProperty("javax.net.ssl.trustStoreType", "property-type");
        System.setProperty("jdk.tls.namedGroups", "secp256r1,x25519");

        SSLHostConfig hc = new SSLHostConfig();

        // The system properties are read when the object is created. Later changes have no effect.
        for (String name : DEFAULT_VALUE_PROPERTIES) {
            System.clearProperty(name);
        }

        Assert.assertEquals("property-file", hc.getTruststoreFile());
        Assert.assertEquals("property-password", hc.getTruststorePassword());
        Assert.assertEquals("property-provider", hc.getTruststoreProvider());
        Assert.assertEquals("property-type", hc.getTruststoreType());
        Assert.assertEquals("secp256r1,x25519", hc.getGroups());
        Assert.assertEquals(Arrays.asList(Group.secp256r1, Group.x25519), new ArrayList<>(hc.getGroupList()));
    }


    @Test
    public void testProperties() {
        // Set one property at a time. That property must change and no other property may change.
        for (Property<?> changed : PROPERTIES) {
            SSLHostConfig hc = new SSLHostConfig();
            changed.set(hc);
            for (Property<?> property : PROPERTIES) {
                Object expected = (property == changed) ? property.value : property.defaultValue;
                Assert.assertEquals(changed.name + " then " + property.name, expected, property.get(hc));
            }
            Assert.assertEquals(changed.name, Boolean.valueOf("certificateVerificationDepth".equals(changed.name)),
                    Boolean.valueOf(hc.isCertificateVerificationDepthConfigured()));
        }
    }


    @Test
    public void testCertificateVerificationDepthConfigured() {
        SSLHostConfig hc = new SSLHostConfig();

        // The depth counts as configured even when the value that is set is the default
        hc.setCertificateVerificationDepth(10);
        Assert.assertEquals(10, hc.getCertificateVerificationDepth());
        Assert.assertTrue(hc.isCertificateVerificationDepthConfigured());
    }


    @Test
    public void testConfigurationType() {
        SSLHostConfig jsse = new SSLHostConfig();
        jsse.setSslProtocol("TLS");
        Assert.assertEquals("JSSE", jsse.getConfigType());

        SSLHostConfig openssl = new SSLHostConfig();
        openssl.setDisableCompression(true);
        Assert.assertEquals("OPENSSL", openssl.getConfigType());

        /*
         * A property that is specific to one type fixes that type for the configuration or for the trust
         * configuration, never for both. Any other property fixes neither. A type that is not yet fixed accepts a
         * property of either type.
         */
        int refused = 0;
        try (LogCapture log = new LogCapture()) {
            for (Property<?> property : PROPERTIES) {
                for (Type type : Type.values()) {
                    SSLHostConfig hc = new SSLHostConfig();
                    property.set(hc);
                    if (property.configType == null) {
                        Assert.assertNull(property.name, hc.getConfigType());
                    } else {
                        Assert.assertEquals(property.name, property.configType.name(), hc.getConfigType());
                    }
                    boolean accepted = property.configType == null || property.configType == type;
                    Assert.assertEquals(property.name + " then configuration " + type, Boolean.valueOf(accepted),
                            Boolean.valueOf(hc.setProperty("test", type)));
                    if (!accepted) {
                        refused++;
                    }

                    hc = new SSLHostConfig();
                    property.set(hc);
                    accepted = property.trustType == null || property.trustType == type;
                    Assert.assertEquals(property.name + " then trust configuration " + type,
                            Boolean.valueOf(accepted), Boolean.valueOf(hc.setTrustProperty("test", type)));
                    if (!accepted) {
                        refused++;
                    }
                }
            }
            // Something is logged when, and only when, a property is refused
            Assert.assertEquals(refused, log.getMessages().size());
        }
    }


    @Test
    public void testConfigurationTypeNotKnown() {
        // The type is not known until a property that is specific to JSSE or to OpenSSL is set
        SSLHostConfig hc = new SSLHostConfig();
        Assert.assertNull(hc.getConfigType());

        // Certificates in PEM files can be used with JSSE and with OpenSSL
        SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(hc, SSLHostConfigCertificate.Type.RSA);
        certificate.setCertificateFile("certificate.pem");
        certificate.setCertificateKeyFile("key.pem");
        hc.addCertificate(certificate);
        Assert.assertNull(hc.getConfigType());

        // The type of the trust configuration is separate
        hc.setTruststorePassword("truststore-password");
        Assert.assertNull(hc.getConfigType());

        hc.setSslProtocol("TLS");
        Assert.assertEquals("JSSE", hc.getConfigType());
    }


    @Test
    public void testConfigurationTypeMismatch() {
        for (Property<?> property : PROPERTIES) {
            if (property.configType == null && property.trustType == null) {
                continue;
            }

            // Fix the other type first
            SSLHostConfig hc = new SSLHostConfig();
            hc.setHostName(HOST_NAME);
            Type other;
            String expected;
            if (property.configType != null) {
                other = (property.configType == Type.JSSE) ? Type.OPENSSL : Type.JSSE;
                Assert.assertTrue(hc.setProperty("first", other));
                expected = message("sslHostConfig.mismatch", property.name, HOST_NAME, property.configType, other);
            } else {
                other = (property.trustType == Type.JSSE) ? Type.OPENSSL : Type.JSSE;
                Assert.assertTrue(hc.setTrustProperty("first", other));
                expected = message("sslHostConfig.mismatch.trust", property.name, HOST_NAME, property.trustType,
                        other);
            }

            try (LogCapture log = new LogCapture()) {
                property.set(hc);
                Assert.assertEquals(property.name, Collections.singletonList(expected), log.getMessages());
            }

            // The mismatch is reported but the value is still set and the type that was fixed first is kept
            Assert.assertEquals(property.name, property.value, property.get(hc));
            if (property.configType != null) {
                Assert.assertEquals(property.name, other.name(), hc.getConfigType());
                Assert.assertTrue(property.name, hc.setProperty("test", other));
            } else {
                Assert.assertTrue(property.name, hc.setTrustProperty("test", other));
            }
        }
    }


    @Test
    public void testConfigurationTypeIndependentOfTrustType() {
        // A JSSE configuration may use OpenSSL style trust configuration and the other way around
        try (LogCapture log = new LogCapture()) {
            SSLHostConfig hc = new SSLHostConfig();
            hc.setSslProtocol("TLS");
            hc.setCaCertificateFile("ca-file");
            hc.setKeyManagerAlgorithm("algorithm");
            hc.setCaCertificatePath("ca-path");

            hc = new SSLHostConfig();
            hc.setDisableCompression(false);
            hc.setTruststoreFile("truststore-file");
            hc.setInsecureRenegotiation(true);
            hc.setTruststorePassword("truststore-password");

            Assert.assertEquals(Collections.emptyList(), log.getMessages());
        }
    }


    @Test
    public void testCaCertificateReplacesDefaultTruststoreFile() {
        System.setProperty("javax.net.ssl.trustStore", "property-file");

        // The trust store of the JVM is not used once trusted certificates are configured in the OpenSSL style
        SSLHostConfig hc = new SSLHostConfig();
        Assert.assertEquals("property-file", hc.getTruststoreFile());
        hc.setCaCertificateFile("ca-file");
        Assert.assertNull(hc.getTruststoreFile());
        Assert.assertEquals("ca-file", hc.getCaCertificateFile());

        hc = new SSLHostConfig();
        hc.setCaCertificatePath("ca-path");
        Assert.assertNull(hc.getTruststoreFile());
        Assert.assertEquals("ca-path", hc.getCaCertificatePath());

        // It is kept when the trust configuration is in the JSSE style
        try (LogCapture log = new LogCapture()) {
            hc = new SSLHostConfig();
            hc.setTruststorePassword("truststore-password");
            hc.setCaCertificateFile("ca-file");
            hc.setCaCertificatePath("ca-path");
            Assert.assertEquals("property-file", hc.getTruststoreFile());
            Assert.assertEquals("ca-file", hc.getCaCertificateFile());
            Assert.assertEquals("ca-path", hc.getCaCertificatePath());
            Assert.assertEquals(2, log.getMessages().size());
        }
    }


    @Test
    public void testCertificates() {
        SSLHostConfig hc = new SSLHostConfig();
        SSLHostConfigCertificate rsa = new SSLHostConfigCertificate(hc, SSLHostConfigCertificate.Type.RSA);
        SSLHostConfigCertificate ec = new SSLHostConfigCertificate(hc, SSLHostConfigCertificate.Type.EC);
        SSLHostConfigCertificate dsa = new SSLHostConfigCertificate(hc, SSLHostConfigCertificate.Type.DSA);

        hc.addCertificate(rsa);
        Assert.assertEquals(Collections.singletonList(rsa), new ArrayList<>(hc.getCertificates()));

        // A certificate without a type cannot be added to a certificate that has one
        doTestAddCertificateInvalid(hc, SSLHostConfigCertificate.Type.UNDEFINED);

        hc.addCertificate(ec);
        doTestAddCertificateInvalid(hc, SSLHostConfigCertificate.Type.UNDEFINED);

        hc.addCertificate(dsa);
        doTestAddCertificateInvalid(hc, SSLHostConfigCertificate.Type.UNDEFINED);

        // The certificates are kept in the order in which they were added
        Assert.assertEquals(Arrays.asList(rsa, ec, dsa), new ArrayList<>(hc.getCertificates()));

        // No placeholder is created when a certificate has been configured
        Assert.assertEquals(Arrays.asList(rsa, ec, dsa), new ArrayList<>(hc.getCertificates(true)));
        Assert.assertNull(hc.getDefaultCertificate());
    }


    @Test
    public void testCertificateWithoutType() {
        SSLHostConfig hc = new SSLHostConfig();
        SSLHostConfigCertificate undefined = new SSLHostConfigCertificate(hc, SSLHostConfigCertificate.Type.UNDEFINED);

        // A certificate does not need a type when it is the only one
        hc.addCertificate(undefined);
        Assert.assertEquals(Collections.singletonList(undefined), new ArrayList<>(hc.getCertificates()));

        // No other certificate can then be added, whether it has a type or not
        for (SSLHostConfigCertificate.Type type : SSLHostConfigCertificate.Type.values()) {
            doTestAddCertificateInvalid(hc, type);
        }
    }


    private void doTestAddCertificateInvalid(SSLHostConfig hc, SSLHostConfigCertificate.Type type) {
        List<SSLHostConfigCertificate> before = new ArrayList<>(hc.getCertificates());
        try {
            hc.addCertificate(new SSLHostConfigCertificate(hc, type));
            Assert.fail("Added a certificate of type " + type + " to " + before.size() + " certificate(s)");
        } catch (IllegalArgumentException iae) {
            Assert.assertEquals(message("sslHostConfig.certificate.notype"), iae.getMessage());
        }
        Assert.assertEquals(before, new ArrayList<>(hc.getCertificates()));
    }


    @Test
    public void testDefaultCertificate() {
        SSLHostConfig hc = new SSLHostConfig();

        // The placeholder is only created on request
        Assert.assertTrue(hc.getCertificates().isEmpty());
        Assert.assertTrue(hc.getCertificates(false).isEmpty());
        Assert.assertNull(hc.getDefaultCertificate());

        Set<SSLHostConfigCertificate> certificates = hc.getCertificates(true);
        Assert.assertEquals(1, certificates.size());
        SSLHostConfigCertificate placeholder = certificates.iterator().next();
        Assert.assertEquals(SSLHostConfigCertificate.Type.UNDEFINED, placeholder.getType());
        Assert.assertSame(hc, placeholder.getSSLHostConfig());
        Assert.assertSame(placeholder, hc.getDefaultCertificate());

        // and it is only created once
        Assert.assertEquals(Collections.singletonList(placeholder), new ArrayList<>(hc.getCertificates(true)));
        Assert.assertEquals(Collections.singletonList(placeholder), new ArrayList<>(hc.getCertificates(false)));
        Assert.assertEquals(Collections.singletonList(placeholder), new ArrayList<>(hc.getCertificates()));
        Assert.assertSame(placeholder, hc.getDefaultCertificate());

        // It is a certificate without a type so no other certificate can be added
        doTestAddCertificateInvalid(hc, SSLHostConfigCertificate.Type.RSA);
    }


    /*
     * The attributes of a certificate that can be set on the SSLHostConfig. They configure the placeholder
     * certificate, which is created when the first of them is set.
     */
    @Test
    @SuppressWarnings("deprecation")
    public void testCertificateAttributes() {
        List<CertificateAttribute> attributes = new ArrayList<>();
        attributes.add(new CertificateAttribute("certificateChainFile", null, SSLHostConfig::setCertificateChainFile,
                SSLHostConfig::getCertificateChainFile, SSLHostConfigCertificate::getCertificateChainFile));
        attributes.add(new CertificateAttribute("certificateFile", null, SSLHostConfig::setCertificateFile,
                SSLHostConfig::getCertificateFile, SSLHostConfigCertificate::getCertificateFile));
        attributes.add(new CertificateAttribute("certificateKeyFile", null, SSLHostConfig::setCertificateKeyFile,
                SSLHostConfig::getCertificateKeyFile, SSLHostConfigCertificate::getCertificateKeyFile));
        attributes.add(new CertificateAttribute("certificateKeyPassword", null,
                SSLHostConfig::setCertificateKeyPassword, SSLHostConfig::getCertificateKeyPassword,
                SSLHostConfigCertificate::getCertificateKeyPassword));
        attributes.add(new CertificateAttribute("certificateKeyPasswordFile", null,
                SSLHostConfig::setCertificateKeyPasswordFile, SSLHostConfig::getCertificateKeyPasswordFile,
                SSLHostConfigCertificate::getCertificateKeyPasswordFile));
        // The attributes for a key store are specific to JSSE
        attributes.add(new CertificateAttribute("certificateKeyAlias", Type.JSSE,
                SSLHostConfig::setCertificateKeyAlias, SSLHostConfig::getCertificateKeyAlias,
                SSLHostConfigCertificate::getCertificateKeyAlias));
        attributes.add(new CertificateAttribute("certificateKeystoreFile", Type.JSSE,
                SSLHostConfig::setCertificateKeystoreFile, SSLHostConfig::getCertificateKeystoreFile,
                SSLHostConfigCertificate::getCertificateKeystoreFile));
        attributes.add(new CertificateAttribute("certificateKeystorePassword", Type.JSSE,
                SSLHostConfig::setCertificateKeystorePassword, SSLHostConfig::getCertificateKeystorePassword,
                SSLHostConfigCertificate::getCertificateKeystorePassword));
        attributes.add(new CertificateAttribute("certificateKeystorePasswordFile", Type.JSSE,
                SSLHostConfig::setCertificateKeystorePasswordFile, SSLHostConfig::getCertificateKeystorePasswordFile,
                SSLHostConfigCertificate::getCertificateKeystorePasswordFile));
        attributes.add(new CertificateAttribute("certificateKeystoreProvider", Type.JSSE,
                SSLHostConfig::setCertificateKeystoreProvider, SSLHostConfig::getCertificateKeystoreProvider,
                SSLHostConfigCertificate::getCertificateKeystoreProvider));
        attributes.add(new CertificateAttribute("certificateKeystoreType", Type.JSSE,
                SSLHostConfig::setCertificateKeystoreType, SSLHostConfig::getCertificateKeystoreType,
                SSLHostConfigCertificate::getCertificateKeystoreType));

        for (CertificateAttribute attribute : attributes) {
            for (Type type : Type.values()) {
                SSLHostConfig hc = new SSLHostConfig();
                // There is no certificate to provide a value
                Assert.assertNull(attribute.name, attribute.getter.apply(hc));
                Assert.assertTrue(attribute.name, hc.getCertificates().isEmpty());

                attribute.setter.accept(hc, attribute.value);
                Assert.assertEquals(attribute.name, attribute.value, attribute.getter.apply(hc));
                Set<SSLHostConfigCertificate> certificates = hc.getCertificates();
                Assert.assertEquals(attribute.name, 1, certificates.size());
                SSLHostConfigCertificate certificate = certificates.iterator().next();
                Assert.assertEquals(attribute.name, SSLHostConfigCertificate.Type.UNDEFINED, certificate.getType());
                Assert.assertSame(attribute.name, hc, certificate.getSSLHostConfig());
                Assert.assertEquals(attribute.name, attribute.value, attribute.certificateGetter.apply(certificate));

                boolean accepted = attribute.configType == null || attribute.configType == type;
                try (LogCapture log = new LogCapture()) {
                    Assert.assertEquals(attribute.name + " then configuration " + type, Boolean.valueOf(accepted),
                            Boolean.valueOf(hc.setProperty("test", type)));
                    Assert.assertEquals(attribute.name, accepted ? 0 : 1, log.getMessages().size());
                }
            }
        }

        // One placeholder certificate holds all of the attributes
        SSLHostConfig hc = new SSLHostConfig();
        for (CertificateAttribute attribute : attributes) {
            attribute.setter.accept(hc, attribute.value);
        }
        Set<SSLHostConfigCertificate> certificates = hc.getCertificates();
        Assert.assertEquals(1, certificates.size());
        SSLHostConfigCertificate certificate = certificates.iterator().next();
        for (CertificateAttribute attribute : attributes) {
            Assert.assertEquals(attribute.name, attribute.value, attribute.getter.apply(hc));
            Assert.assertEquals(attribute.name, attribute.value, attribute.certificateGetter.apply(certificate));
        }
    }


    @Test
    @SuppressWarnings("deprecation")
    public void testCertificateAttributeAfterCertificate() {
        /*
         * The attributes on the SSLHostConfig configure a certificate that has no type. There cannot be a certificate
         * without a type if there is more than one certificate.
         */
        SSLHostConfig hc = new SSLHostConfig();
        SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(hc, SSLHostConfigCertificate.Type.RSA);
        hc.addCertificate(certificate);

        try {
            hc.setCertificateKeystoreFile("keystore");
            Assert.fail("A certificate without a type was added");
        } catch (IllegalArgumentException iae) {
            Assert.assertEquals(message("sslHostConfig.certificate.notype"), iae.getMessage());
        }
        Assert.assertNull(hc.getCertificateKeystoreFile());
        Assert.assertEquals(Collections.singleton(certificate), hc.getCertificates());
    }


    @Test
    public void testOpenSslConf() {
        SSLHostConfig hc = new SSLHostConfig();

        try {
            hc.setOpenSslConf(null);
            Assert.fail("null was accepted");
        } catch (IllegalArgumentException iae) {
            Assert.assertEquals(message("sslHostConfig.opensslconf.null"), iae.getMessage());
        }
        Assert.assertNull(hc.getOpenSslConf());

        OpenSSLConf conf = new OpenSSLConf();
        hc.setOpenSslConf(conf);
        Assert.assertSame(conf, hc.getOpenSslConf());

        // It can be set once only
        try {
            hc.setOpenSslConf(new OpenSSLConf());
            Assert.fail("A second OpenSSLConf was accepted");
        } catch (IllegalArgumentException iae) {
            Assert.assertEquals(message("sslHostConfig.opensslconf.alreadyset"), iae.getMessage());
        }
        try {
            hc.setOpenSslConf(null);
            Assert.fail("null was accepted");
        } catch (IllegalArgumentException iae) {
            Assert.assertEquals(message("sslHostConfig.opensslconf.null"), iae.getMessage());
        }
        Assert.assertSame(conf, hc.getOpenSslConf());
    }


    @Test
    public void testPreSharedKeyOnlyMoreThanOneCertificate() {
        SSLHostConfig hc = new SSLHostConfig();
        hc.addCertificate(new SSLHostConfigCertificate(hc, SSLHostConfigCertificate.Type.RSA));
        hc.addCertificate(new SSLHostConfigCertificate(hc, SSLHostConfigCertificate.Type.EC));

        // No pre-shared key
        Assert.assertFalse(hc.isPreSharedKeyOnly());

        hc.addPreSharedKey(new SSLHostConfigPreSharedKey(hc));
        Assert.assertFalse(hc.isPreSharedKeyOnly());
    }


    @Test
    public void testCertificateVerificationFromString() {
        doTestCertificateVerificationFromString(CertificateVerification.REQUIRED, "true", "yes", "require",
                "required");
        doTestCertificateVerificationFromString(CertificateVerification.OPTIONAL, "optional", "want");
        doTestCertificateVerificationFromString(CertificateVerification.OPTIONAL_NO_CA, "optionalNoCA",
                "optional_no_ca");
        doTestCertificateVerificationFromString(CertificateVerification.NONE, "false", "no", "none");

        // Each name of the enumeration can be used
        for (CertificateVerification value : CertificateVerification.values()) {
            Assert.assertEquals(value, CertificateVerification.fromString(value.name()));
        }

        for (String invalid : new String[] { null, "", " ", " required", "none ", "optional-no-ca", "on", "off",
                "requires" }) {
            try {
                CertificateVerification.fromString(invalid);
                Assert.fail("[" + invalid + "] was accepted");
            } catch (IllegalArgumentException iae) {
                Assert.assertEquals(message("sslHostConfig.certificateVerificationInvalid", invalid),
                        iae.getMessage());
            }
        }
    }


    private void doTestCertificateVerificationFromString(CertificateVerification expected, String... values) {
        for (String value : values) {
            Assert.assertEquals(value, expected, CertificateVerification.fromString(value));
            Assert.assertEquals(value, expected, CertificateVerification.fromString(value.toUpperCase(Locale.ENGLISH)));
            Assert.assertEquals(value, expected, CertificateVerification.fromString(value.toLowerCase(Locale.ENGLISH)));
        }
    }


    @Test
    public void testCertificateVerificationOptional() {
        Assert.assertFalse(CertificateVerification.NONE.isOptional());
        Assert.assertTrue(CertificateVerification.OPTIONAL_NO_CA.isOptional());
        Assert.assertTrue(CertificateVerification.OPTIONAL.isOptional());
        Assert.assertFalse(CertificateVerification.REQUIRED.isOptional());
    }


    @Test
    public void testCertificateVerification() {
        SSLHostConfig hc = new SSLHostConfig();

        hc.setCertificateVerification("optional");
        Assert.assertEquals(CertificateVerification.OPTIONAL, hc.getCertificateVerification());
        Assert.assertEquals("OPTIONAL", hc.getCertificateVerificationAsString());

        hc.setCertificateVerification("optionalNoCA");
        Assert.assertEquals(CertificateVerification.OPTIONAL_NO_CA, hc.getCertificateVerification());
        Assert.assertEquals("OPTIONAL_NO_CA", hc.getCertificateVerificationAsString());

        hc.setCertificateVerification("required");
        Assert.assertEquals(CertificateVerification.REQUIRED, hc.getCertificateVerification());
        Assert.assertEquals("REQUIRED", hc.getCertificateVerificationAsString());

        hc.setCertificateVerification("none");
        Assert.assertEquals(CertificateVerification.NONE, hc.getCertificateVerification());
        Assert.assertEquals("NONE", hc.getCertificateVerificationAsString());

        // The value that is returned as a String can be used to set the same value
        for (CertificateVerification value : CertificateVerification.values()) {
            hc.setCertificateVerificationAsString(value.toString());
            Assert.assertEquals(value, hc.getCertificateVerification());
            hc.setCertificateVerificationAsString(hc.getCertificateVerificationAsString());
            Assert.assertEquals(value, hc.getCertificateVerification());
        }
    }


    @Test
    public void testCertificateVerificationInvalid() {
        // A value that is not recognised is rejected and the strictest setting is used
        for (String valid : new String[] { "none", "optional", "optionalNoCA", "required" }) {
            SSLHostConfig hc = new SSLHostConfig();
            hc.setCertificateVerification(valid);
            try {
                hc.setCertificateVerification("nome");
                Assert.fail("An invalid value was accepted after " + valid);
            } catch (IllegalArgumentException iae) {
                Assert.assertEquals(message("sslHostConfig.certificateVerificationInvalid", "nome"),
                        iae.getMessage());
            }
            Assert.assertEquals(valid, CertificateVerification.REQUIRED, hc.getCertificateVerification());
        }

        SSLHostConfig hc = new SSLHostConfig();
        try {
            hc.setCertificateVerificationAsString("nome");
            Assert.fail("An invalid value was accepted");
        } catch (IllegalArgumentException iae) {
            Assert.assertEquals(message("sslHostConfig.certificateVerificationInvalid", "nome"),
                    iae.getMessage());
        }
        Assert.assertEquals(CertificateVerification.REQUIRED, hc.getCertificateVerification());
    }


    @Test
    public void testCiphersOpenSSLFormat() {
        SSLHostConfig hc = new SSLHostConfig();

        try (LogCapture log = new LogCapture()) {
            hc.setCiphers("ECDHE-RSA-AES128-GCM-SHA256:!aNULL");
            Assert.assertEquals("ECDHE-RSA-AES128-GCM-SHA256:!aNULL", hc.getCiphers());
            Assert.assertEquals(DEFAULT_CIPHER_SUITES, hc.getCipherSuites());
            Assert.assertEquals(Collections.emptyList(), log.getMessages());

            /*
             * White space is removed. A TLS 1.3 cipher suite is reported, removed and added to the end of the cipher
             * suites, wherever it is in the list.
             */
            hc.setCiphers(" TLS_AES_256_GCM_SHA384 : ECDHE-RSA-AES128-GCM-SHA256 :TLS_AES_128_GCM_SHA256:!aNULL ");
            Assert.assertEquals("ECDHE-RSA-AES128-GCM-SHA256:!aNULL", hc.getCiphers());
            Assert.assertEquals(DEFAULT_CIPHER_SUITES + ":TLS_AES_256_GCM_SHA384:TLS_AES_128_GCM_SHA256",
                    hc.getCipherSuites());
            String key = "sslHostConfig.handleTls13CiphersuiteInCiphers";
            Assert.assertEquals(
                    Arrays.asList(message(key, "TLS_AES_256_GCM_SHA384"), message(key, "TLS_AES_128_GCM_SHA256")),
                    log.getMessages());
        }
    }


    @Test
    public void testCiphersListOfNames() {
        SSLHostConfig hc = new SSLHostConfig();

        try (LogCapture log = new LogCapture()) {
            /*
             * JSSE names are converted to OpenSSL names. Names that are not JSSE names are used as they are. White
             * space and empty elements are removed.
             */
            hc.setCiphers(" TLS_RSA_WITH_NULL_MD5 , ,NULL-SHA,, TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256 ,UNKNOWN");
            Assert.assertEquals("NULL-MD5:NULL-SHA:ECDHE-RSA-AES128-GCM-SHA256:UNKNOWN", hc.getCiphers());
            Assert.assertEquals(DEFAULT_CIPHER_SUITES, hc.getCipherSuites());
            Assert.assertEquals(Collections.emptyList(), log.getMessages());

            /*
             * A TLS 1.3 cipher suite is reported, removed and added to the end of the cipher suites, wherever it is in
             * the list.
             */
            hc.setCiphers("TLS_AES_256_GCM_SHA384,TLS_RSA_WITH_NULL_MD5,TLS_AES_128_GCM_SHA256,NULL-SHA");
            Assert.assertEquals("NULL-MD5:NULL-SHA", hc.getCiphers());
            Assert.assertEquals(DEFAULT_CIPHER_SUITES + ":TLS_AES_256_GCM_SHA384:TLS_AES_128_GCM_SHA256",
                    hc.getCipherSuites());
            String key = "sslHostConfig.handleTls13CiphersuiteInCiphers";
            Assert.assertEquals(
                    Arrays.asList(message(key, "TLS_AES_256_GCM_SHA384"), message(key, "TLS_AES_128_GCM_SHA256")),
                    log.getMessages());
        }

        // An empty value is not the same as no value: it does not select the default
        hc.setCiphers("");
        Assert.assertEquals("", hc.getCiphers());
        Assert.assertTrue(hc.getCipherList().isEmpty());
    }


    @Test
    public void testCiphersTls13AddedToCipherSuites() {
        SSLHostConfig hc = new SSLHostConfig();

        try (LogCapture log = new LogCapture()) {
            // The TLS 1.3 cipher suites from the ciphers follow the configured cipher suites
            hc.setCipherSuites("TLS_AES_128_GCM_SHA256");
            hc.setCiphers("TLS_AES_128_CCM_SHA256:ECDHE-RSA-AES128-GCM-SHA256:TLS_AES_128_CCM_8_SHA256");
            Assert.assertEquals("ECDHE-RSA-AES128-GCM-SHA256", hc.getCiphers());
            Assert.assertEquals("TLS_AES_128_GCM_SHA256:TLS_AES_128_CCM_SHA256:TLS_AES_128_CCM_8_SHA256",
                    hc.getCipherSuites());
            Assert.assertEquals(Arrays.asList("TLS_AES_128_GCM_SHA256", "TLS_AES_128_CCM_SHA256",
                    "TLS_AES_128_CCM_8_SHA256", "TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256"), hc.getJsseCipherNames());

            // A change to the cipher suites keeps them
            hc.setCipherSuites("TLS_AES_256_GCM_SHA384");
            Assert.assertEquals("TLS_AES_256_GCM_SHA384:TLS_AES_128_CCM_SHA256:TLS_AES_128_CCM_8_SHA256",
                    hc.getCipherSuites());

            // So does a return to the default cipher suites
            hc.setCipherSuites(null);
            Assert.assertEquals(DEFAULT_CIPHER_SUITES + ":TLS_AES_128_CCM_SHA256:TLS_AES_128_CCM_8_SHA256",
                    hc.getCipherSuites());

            // They are the only cipher suites if the list of cipher suites is empty
            hc.setCipherSuites("");
            Assert.assertEquals("TLS_AES_128_CCM_SHA256:TLS_AES_128_CCM_8_SHA256", hc.getCipherSuites());

            // New ciphers replace them
            hc.setCiphers("TLS_AES_128_CCM_8_SHA256,TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256");
            Assert.assertEquals("ECDHE-RSA-AES128-GCM-SHA256", hc.getCiphers());
            Assert.assertEquals("TLS_AES_128_CCM_8_SHA256", hc.getCipherSuites());
            Assert.assertEquals(Arrays.asList("TLS_AES_128_CCM_8_SHA256", "TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256"),
                    hc.getJsseCipherNames());

            // New ciphers without a TLS 1.3 cipher suite remove them
            hc.setCiphers("ECDHE-RSA-AES128-GCM-SHA256");
            Assert.assertEquals("", hc.getCipherSuites());
            Assert.assertEquals(Collections.singletonList("TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256"),
                    hc.getJsseCipherNames());

            // So does a return to the default ciphers
            hc.setCiphers("TLS_AES_128_CCM_SHA256");
            Assert.assertEquals("TLS_AES_128_CCM_SHA256", hc.getCipherSuites());
            hc.setCiphers(null);
            Assert.assertEquals("", hc.getCipherSuites());

            String key = "sslHostConfig.handleTls13CiphersuiteInCiphers";
            Assert.assertEquals(
                    Arrays.asList(message(key, "TLS_AES_128_CCM_SHA256"), message(key, "TLS_AES_128_CCM_8_SHA256"),
                            message(key, "TLS_AES_128_CCM_8_SHA256"), message(key, "TLS_AES_128_CCM_SHA256")),
                    log.getMessages());
        }
    }


    @Test
    public void testCipherSuitesFormats() {
        SSLHostConfig hc = new SSLHostConfig();

        try (LogCapture log = new LogCapture()) {
            // OpenSSL format
            hc.setCipherSuites(" TLS_AES_128_GCM_SHA256 : :TLS_AES_256_GCM_SHA384: TLS_CHACHA20_POLY1305_SHA256");
            Assert.assertEquals("TLS_AES_128_GCM_SHA256:TLS_AES_256_GCM_SHA384:TLS_CHACHA20_POLY1305_SHA256",
                    hc.getCipherSuites());

            // JSSE format
            hc.setCipherSuites(" TLS_CHACHA20_POLY1305_SHA256 , ,TLS_AES_256_GCM_SHA384,, TLS_AES_128_GCM_SHA256 ");
            Assert.assertEquals("TLS_CHACHA20_POLY1305_SHA256:TLS_AES_256_GCM_SHA384:TLS_AES_128_GCM_SHA256",
                    hc.getCipherSuites());
            Assert.assertEquals(Collections.emptyList(), log.getMessages());

            // A cipher for an earlier protocol is reported and removed wherever it is in the list
            hc.setCipherSuites("NULL-MD5:TLS_AES_128_GCM_SHA256:ECDHE-RSA-AES128-GCM-SHA256:TLS_AES_256_GCM_SHA384");
            Assert.assertEquals("TLS_AES_128_GCM_SHA256:TLS_AES_256_GCM_SHA384", hc.getCipherSuites());
            hc.setCipherSuites("TLS_AES_128_GCM_SHA256,TLS_RSA_WITH_NULL_SHA");
            Assert.assertEquals("TLS_AES_128_GCM_SHA256", hc.getCipherSuites());
            Assert.assertEquals(
                    Arrays.asList(message("sslHostConfig.ignoreNonTls13Ciphersuite", "NULL-MD5"),
                            message("sslHostConfig.ignoreNonTls13Ciphersuite", "ECDHE-RSA-AES128-GCM-SHA256"),
                            message("sslHostConfig.ignoreNonTls13Ciphersuite", "TLS_RSA_WITH_NULL_SHA")),
                    log.getMessages());
        }

        // An empty value is not the same as no value: it does not select the default
        hc.setCipherSuites("");
        Assert.assertEquals("", hc.getCipherSuites());
    }


    @Test
    public void testCipherList() {
        SSLHostConfig hc = new SSLHostConfig();

        hc.setCiphers("ECDHE-RSA-AES128-GCM-SHA256:ECDHE-RSA-AES256-GCM-SHA384");
        LinkedHashSet<Cipher> cipherList = hc.getCipherList();
        Assert.assertEquals(Arrays.asList(Cipher.TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256,
                Cipher.TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384), new ArrayList<>(cipherList));
        // The list is only created once for a configuration
        Assert.assertSame(cipherList, hc.getCipherList());

        // The cipher suites are not part of this list
        hc.setCipherSuites("TLS_AES_128_GCM_SHA256");
        Assert.assertSame(cipherList, hc.getCipherList());

        // A new configuration replaces the list
        hc.setCiphers("ECDHE-RSA-AES256-GCM-SHA384");
        Assert.assertEquals(Collections.singletonList(Cipher.TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384),
                new ArrayList<>(hc.getCipherList()));
    }


    @Test
    public void testJsseCipherNames() {
        SSLHostConfig hc = new SSLHostConfig();

        // The TLS 1.3 cipher suites are first, then the ciphers for the earlier protocols. Both keep their order.
        hc.setCiphers("ECDHE-RSA-AES256-GCM-SHA384:ECDHE-RSA-AES128-GCM-SHA256");
        hc.setCipherSuites("TLS_AES_128_GCM_SHA256:TLS_AES_256_GCM_SHA384");
        List<String> names = hc.getJsseCipherNames();
        Assert.assertEquals(Arrays.asList("TLS_AES_128_GCM_SHA256", "TLS_AES_256_GCM_SHA384",
                "TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384", "TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256"), names);
        // The list is only created once for a configuration
        Assert.assertSame(names, hc.getJsseCipherNames());

        // A change to either part of the configuration replaces the list
        hc.setCiphers("ECDHE-RSA-AES128-GCM-SHA256");
        Assert.assertEquals(Arrays.asList("TLS_AES_128_GCM_SHA256", "TLS_AES_256_GCM_SHA384",
                "TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256"), hc.getJsseCipherNames());

        hc.setCipherSuites("TLS_CHACHA20_POLY1305_SHA256");
        Assert.assertEquals(Arrays.asList("TLS_CHACHA20_POLY1305_SHA256", "TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256"),
                hc.getJsseCipherNames());

        // A return to the default for either part of the configuration replaces the list as well
        hc.setCipherSuites(null);
        Assert.assertEquals(Arrays.asList("TLS_AES_256_GCM_SHA384", "TLS_CHACHA20_POLY1305_SHA256",
                "TLS_AES_128_GCM_SHA256", "TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256"), hc.getJsseCipherNames());

        hc.setCiphers(null);
        names = hc.getJsseCipherNames();
        Assert.assertEquals(
                Arrays.asList("TLS_AES_256_GCM_SHA384", "TLS_CHACHA20_POLY1305_SHA256", "TLS_AES_128_GCM_SHA256"),
                names.subList(0, 3));
        Assert.assertTrue(names.size() > 4);
        Assert.assertTrue(names.contains("TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256"));
        Assert.assertTrue(names.contains("TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384"));
    }


    @Test
    public void testHostName() {
        SSLHostConfig hc = new SSLHostConfig();

        hc.setHostName("WWW.Example.ORG");
        Assert.assertEquals("www.example.org", hc.getHostName());

        // The conversion must not depend on the default locale. In Turkish, the lower case form of I is not i.
        Locale defaultLocale = Locale.getDefault();
        Locale.setDefault(Locale.forLanguageTag("tr-TR"));
        try {
            hc.setHostName("MAIL.EXAMPLE.ORG");
            Assert.assertEquals("mail.example.org", hc.getHostName());
        } finally {
            Locale.setDefault(defaultLocale);
        }
    }


    @Test
    public void testProtocols() {
        // The same object is used throughout. Each new value must replace the previous value completely.
        SSLHostConfig hc = new SSLHostConfig();
        hc.setHostName(HOST_NAME);

        // "all" in any case, with or without a prefix. The protocols that it adds are not explicitly requested.
        doTestProtocols(hc, "all", ALL_PROTOCOLS, NONE);
        doTestProtocols(hc, "ALL", ALL_PROTOCOLS, NONE);
        doTestProtocols(hc, "+All", ALL_PROTOCOLS, NONE);

        // Named protocols
        doTestProtocols(hc, "TLSv1.2", new String[] { "TLSv1.2" }, new String[] { "TLSv1.2" });
        doTestProtocols(hc, "+TLSv1.2+TLSv1.3", new String[] { "TLSv1.2", "TLSv1.3" },
                new String[] { "TLSv1.2", "TLSv1.3" });
        doTestProtocols(hc, "TLSv1.2+TLSv1.3", new String[] { "TLSv1.2", "TLSv1.3" },
                new String[] { "TLSv1.2", "TLSv1.3" });
        // Names that Tomcat does not know are kept here. Whether they can be used is decided later.
        doTestProtocols(hc, "+SSLv3+Unknown", new String[] { "SSLv3", "Unknown" },
                new String[] { "SSLv3", "Unknown" });
        // The shortest element that is not ignored
        doTestProtocols(hc, "+x", new String[] { "x" }, new String[] { "x" });

        // Removal
        doTestProtocols(hc, "all-TLSv1-SSLv2Hello", new String[] { "TLSv1.1", "TLSv1.2", "TLSv1.3" }, NONE);
        doTestProtocols(hc, "+TLSv1.2+TLSv1.3-TLSv1.2", new String[] { "TLSv1.3" }, new String[] { "TLSv1.3" });
        doTestProtocols(hc, "+TLSv1.2-TLSv1.2", NONE, NONE);
        doTestProtocols(hc, "-TLSv1.2", NONE, NONE);
        doTestProtocols(hc, "+SSLv3+all-ALL", new String[] { "SSLv3" }, new String[] { "SSLv3" });
        // The elements are used from left to right
        doTestProtocols(hc, "-TLSv1.2+TLSv1.2", new String[] { "TLSv1.2" }, new String[] { "TLSv1.2" });
        doTestProtocols(hc, "-all+TLSv1.2", new String[] { "TLSv1.2" }, new String[] { "TLSv1.2" });

        // White space around the names and the prefixes
        doTestProtocols(hc, "  + TLSv1.2  +  TLSv1.3 -  TLSv1.2 ", new String[] { "TLSv1.3" },
                new String[] { "TLSv1.3" });
        doTestProtocols(hc, " all ", ALL_PROTOCOLS, NONE);

        // A comma adds a protocol. The protocol is reported unless it is the first protocol in the list.
        doTestProtocols(hc, "TLSv1.2,TLSv1.3", new String[] { "TLSv1.2", "TLSv1.3" },
                new String[] { "TLSv1.2", "TLSv1.3" }, "TLSv1.3");
        doTestProtocols(hc, ",TLSv1.2 , TLSv1.3", new String[] { "TLSv1.2", "TLSv1.3" },
                new String[] { "TLSv1.2", "TLSv1.3" }, "TLSv1.3");
        doTestProtocols(hc, "TLSv1.2,All", ALL_PROTOCOLS, new String[] { "TLSv1.2" }, "All");
        doTestProtocols(hc, "all,TLSv1.2", ALL_PROTOCOLS, new String[] { "TLSv1.2" }, "TLSv1.2");
        doTestProtocols(hc, "-TLSv1.2,TLSv1.3", new String[] { "TLSv1.3" }, new String[] { "TLSv1.3" });

        // Nothing but separators
        for (String input : new String[] { "", " ", "+", "-", ",", " + ", "+-,", " + , - " }) {
            doTestProtocols(hc, input, NONE, NONE);
        }
    }


    private void doTestProtocols(SSLHostConfig hc, String input, String[] expected, String[] expectedExplicit,
            String... expectedMissingPrefix) {
        List<String> expectedMessages = new ArrayList<>();
        for (String protocol : expectedMissingPrefix) {
            expectedMessages.add(message("sslHostConfig.prefix_missing", protocol, HOST_NAME));
        }

        try (LogCapture log = new LogCapture()) {
            hc.setProtocols(input);
            Assert.assertEquals(input, expectedMessages, log.getMessages());
        }

        Assert.assertEquals(input, setOf(expected), hc.getProtocols());

        Set<String> explicit = setOf(expectedExplicit);
        Set<String> names = setOf(ALL_PROTOCOLS);
        names.addAll(Arrays.asList("SSLv3", "Unknown", "x", "all", "All", "ALL"));
        for (String name : names) {
            Assert.assertEquals(input + " " + name, Boolean.valueOf(explicit.contains(name)),
                    Boolean.valueOf(hc.isExplicitlyRequestedProtocol(name)));
        }
    }


    @Test
    public void testGroups() {
        SSLHostConfig hc = new SSLHostConfig();

        try (LogCapture log = new LogCapture()) {
            hc.setGroups(" secp384r1,x25519 , secp384r1");
            Assert.assertEquals(" secp384r1,x25519 , secp384r1", hc.getGroups());
            LinkedHashSet<Group> groupList = hc.getGroupList();
            // In the order in which they are configured. A group that is repeated is used once.
            Assert.assertEquals(Arrays.asList(Group.secp384r1, Group.x25519), new ArrayList<>(groupList));
            // The list is only created once for a configuration
            Assert.assertSame(groupList, hc.getGroupList());
            Assert.assertEquals(Collections.emptyList(), log.getMessages());

            // A new configuration replaces the list. Names that are not known are reported and are not used.
            hc.setGroups("ffdhe2048,X25519,,unknown, secp256r1");
            Assert.assertEquals(Arrays.asList(Group.ffdhe2048, Group.secp256r1), new ArrayList<>(hc.getGroupList()));
            Assert.assertEquals(Arrays.asList(message("sslHostConfig.unknownGroup", "X25519"),
                    message("sslHostConfig.unknownGroup", ""),
                    message("sslHostConfig.unknownGroup", "unknown")), log.getMessages());
        }

        // No configuration
        hc.setGroups(null);
        Assert.assertNull(hc.getGroups());
        Assert.assertNull(hc.getGroupList());
    }


    @Test
    public void testTruststoreTypeDefault() {
        SSLHostConfig hc = new SSLHostConfig();
        SSLHostConfigCertificate rsa = new SSLHostConfigCertificate(hc, SSLHostConfigCertificate.Type.RSA);
        rsa.setCertificateKeystoreType("rsa-type");
        SSLHostConfigCertificate ec = new SSLHostConfigCertificate(hc, SSLHostConfigCertificate.Type.EC);
        ec.setCertificateKeystoreType("ec-type");

        // No certificate
        Assert.assertEquals(SSLHostConfigCertificate.DEFAULT_KEYSTORE_TYPE, hc.getTruststoreType());

        // One certificate: the type of its key store, unless that type is PKCS12
        hc.addCertificate(rsa);
        Assert.assertEquals("rsa-type", hc.getTruststoreType());
        rsa.setCertificateKeystoreType("PKCS12");
        Assert.assertEquals(SSLHostConfigCertificate.DEFAULT_KEYSTORE_TYPE, hc.getTruststoreType());
        rsa.setCertificateKeystoreType("pkcs12");
        Assert.assertEquals(SSLHostConfigCertificate.DEFAULT_KEYSTORE_TYPE, hc.getTruststoreType());
        rsa.setCertificateKeystoreType("rsa-type");

        // A configured type is always used
        hc.setTruststoreType("truststore-type");
        Assert.assertEquals("truststore-type", hc.getTruststoreType());
        hc.setTruststoreType(null);
        Assert.assertEquals("rsa-type", hc.getTruststoreType());

        // More than one certificate
        hc.addCertificate(ec);
        Assert.assertEquals(SSLHostConfigCertificate.DEFAULT_KEYSTORE_TYPE, hc.getTruststoreType());
        hc.setTruststoreType("truststore-type");
        Assert.assertEquals("truststore-type", hc.getTruststoreType());
    }


    @Test
    public void testTruststoreProviderDefault() {
        SSLHostConfig hc = new SSLHostConfig();
        SSLHostConfigCertificate rsa = new SSLHostConfigCertificate(hc, SSLHostConfigCertificate.Type.RSA);
        rsa.setCertificateKeystoreProvider("rsa-provider");
        SSLHostConfigCertificate ec = new SSLHostConfigCertificate(hc, SSLHostConfigCertificate.Type.EC);
        ec.setCertificateKeystoreProvider("ec-provider");

        // No certificate
        Assert.assertEquals(SSLHostConfigCertificate.DEFAULT_KEYSTORE_PROVIDER, hc.getTruststoreProvider());

        // One certificate: the provider of its key store
        hc.addCertificate(rsa);
        Assert.assertEquals("rsa-provider", hc.getTruststoreProvider());

        // A configured provider is always used
        hc.setTruststoreProvider("truststore-provider");
        Assert.assertEquals("truststore-provider", hc.getTruststoreProvider());
        hc.setTruststoreProvider(null);
        Assert.assertEquals("rsa-provider", hc.getTruststoreProvider());

        // More than one certificate
        hc.addCertificate(ec);
        Assert.assertEquals(SSLHostConfigCertificate.DEFAULT_KEYSTORE_PROVIDER, hc.getTruststoreProvider());
        hc.setTruststoreProvider("truststore-provider");
        Assert.assertEquals("truststore-provider", hc.getTruststoreProvider());
    }


    @Test
    public void testTruststore() throws Exception {
        SSLHostConfig hc = new SSLHostConfig();
        hc.setTruststoreFile(new File(TesterSupport.CA_JKS).getAbsolutePath());
        setTruststoreFormat(hc, "JKS");

        try (LogCapture log = new LogCapture()) {
            hc.setTruststorePassword(TesterSupport.JKS_PASS);
            KeyStore truststore = hc.getTruststore();
            Assert.assertEquals(Collections.singletonList(TesterSupport.CA_ALIAS),
                    Collections.list(truststore.aliases()));
            Assert.assertTrue(truststore.isCertificateEntry(TesterSupport.CA_ALIAS));

            // The password is only used to validate the trust store so it is optional
            hc.setTruststorePassword(null);
            truststore = hc.getTruststore();
            Assert.assertEquals(Collections.singletonList(TesterSupport.CA_ALIAS),
                    Collections.list(truststore.aliases()));

            Assert.assertEquals(Collections.emptyList(), log.getMessages());
        }

        // A trust store that is provided is used in place of the file
        KeyStore provided = KeyStore.getInstance("JKS");
        hc.setTrustStore(provided);
        Assert.assertSame(provided, hc.getTruststore());
        hc.setTrustStore(null);
        Assert.assertNotNull(hc.getTruststore());
    }


    @Test
    public void testTruststoreProvidedIsJsseTrustConfiguration() throws Exception {
        SSLHostConfig hc = new SSLHostConfig();
        hc.setHostName(HOST_NAME);
        Assert.assertTrue(hc.setTrustProperty("first", Type.OPENSSL));

        KeyStore provided = KeyStore.getInstance("JKS");
        try (LogCapture log = new LogCapture()) {
            hc.setTrustStore(provided);
            Assert.assertEquals(Collections.singletonList(
                    message("sslHostConfig.mismatch.trust", "trustStore", HOST_NAME, Type.JSSE, Type.OPENSSL)),
                    log.getMessages());
        }
        Assert.assertSame(provided, hc.getTruststore());

        // It does not fix the type of the configuration
        hc = new SSLHostConfig();
        hc.setTrustStore(provided);
        Assert.assertFalse(hc.setTrustProperty("test", Type.OPENSSL));
        Assert.assertTrue(hc.setProperty("test", Type.OPENSSL));
    }


    @Test
    public void testTruststoreInvalidPassword() throws Exception {
        SSLHostConfig hc = new SSLHostConfig();
        hc.setTruststoreFile(new File(TesterSupport.CA_JKS).getAbsolutePath());
        setTruststoreFormat(hc, "JKS");
        hc.setTruststorePassword("not-the-password");

        // The problem is reported and the trust store is used without validation
        try (LogCapture log = new LogCapture()) {
            KeyStore truststore = hc.getTruststore();
            Assert.assertEquals(Collections.singletonList(TesterSupport.CA_ALIAS),
                    Collections.list(truststore.aliases()));
            Assert.assertEquals(Collections.singletonList(message("sslHostConfig.invalid_truststore_password")),
                    log.getMessages());
            Assert.assertEquals(1, log.getThrowables().size());
            Assert.assertTrue(log.getThrowables().get(0) instanceof UnrecoverableKeyException);
        }
    }


    @Test
    public void testTruststoreCannotBeRead() throws Exception {
        SSLHostConfig hc = new SSLHostConfig();
        setTruststoreFormat(hc, "JKS");
        hc.setTruststorePassword(TesterSupport.JKS_PASS);

        // Any failure other than an invalid password is passed to the caller. The trust store is not read again.
        try (LogCapture log = new LogCapture()) {
            hc.setTruststoreFile(new File(TesterSupport.SSL_DIR, "does-not-exist.jks").getAbsolutePath());
            try {
                hc.getTruststore();
                Assert.fail("A trust store was created from a file that does not exist");
            } catch (FileNotFoundException fnfe) {
                // Expected
            }

            // Not a key store
            hc.setTruststoreFile(new File(TesterSupport.CA_CERT_PEM).getAbsolutePath());
            try {
                hc.getTruststore();
                Assert.fail("A trust store was created from a file that is not a key store");
            } catch (IOException ioe) {
                Assert.assertFalse(ioe.getCause() instanceof UnrecoverableKeyException);
            }

            // A type and a provider that do not exist. The file can be read until one of them is configured.
            hc.setTruststoreFile(new File(TesterSupport.CA_JKS).getAbsolutePath());
            Assert.assertNotNull(hc.getTruststore());
            try (LogCapture utilLog = new LogCapture(SSLUtilBase.class, Level.SEVERE)) {
                hc.setTruststoreType("no-such-type");
                try {
                    hc.getTruststore();
                    Assert.fail("A trust store was created with a type that does not exist");
                } catch (IOException ioe) {
                    // Expected
                }
                hc.setTruststoreType("JKS");
                hc.setTruststoreProvider("no-such-provider");
                try {
                    hc.getTruststore();
                    Assert.fail("A trust store was created with a provider that does not exist");
                } catch (IOException ioe) {
                    // Expected
                }
                Assert.assertEquals(2, utilLog.getMessages().size());
            }

            Assert.assertEquals(Collections.emptyList(), log.getMessages());
        }
    }


    @Test
    public void testTruststoreTypeIsUsed() throws Exception {
        // A trust store in a format that can only be read when the configured type is used
        File tempDir = new File(System.getProperty("tomcat.test.temp", "output/tmp"));
        Assert.assertTrue(tempDir.mkdirs() || tempDir.isDirectory());
        File file = File.createTempFile("truststore", ".jceks", tempDir);
        try {
            KeyStore jceks = KeyStore.getInstance("JCEKS");
            jceks.load(null, null);
            jceks.setCertificateEntry("test", getCertificate(TesterSupport.CA_JKS, TesterSupport.CA_ALIAS));
            try (OutputStream os = new FileOutputStream(file)) {
                jceks.store(os, "password".toCharArray());
            }

            SSLHostConfig hc = new SSLHostConfig();
            hc.setTruststoreFile(file.getAbsolutePath());
            setTruststoreFormat(hc, "JCEKS");

            try (LogCapture log = new LogCapture()) {
                hc.setTruststorePassword("password");
                Assert.assertEquals(Collections.singletonList("test"), Collections.list(hc.getTruststore().aliases()));
                Assert.assertEquals(Collections.emptyList(), log.getMessages());

                // The type is also used when the trust store is read again without the password
                hc.setTruststorePassword("not-the-password");
                Assert.assertEquals(Collections.singletonList("test"), Collections.list(hc.getTruststore().aliases()));
                Assert.assertEquals(
                        Collections.singletonList(message("sslHostConfig.invalid_truststore_password")),
                        log.getMessages());
            }
        } finally {
            Assert.assertTrue(file.delete());
        }
    }


    @Test
    public void testCertificatesExpiringBefore() throws Exception {
        X509Certificate early = getCertificate(TesterSupport.LOCALHOST_RSA_JKS, "tomcat");
        X509Certificate late = getCertificate(TesterSupport.CA_JKS, TesterSupport.CA_ALIAS);
        long earlyTime = early.getNotAfter().getTime();
        long lateTime = late.getNotAfter().getTime();
        Assert.assertTrue(earlyTime < lateTime);
        Date afterEarly = new Date(earlyTime + 1);
        Date afterLate = new Date(lateTime + 1);

        // A certificate is still valid at the time at which it expires
        SSLHostConfig hc = createWithChains(new X509Certificate[] { early });
        Assert.assertEquals(Collections.emptySet(), hc.certificatesExpiringBefore(new Date(0)));
        Assert.assertEquals(Collections.emptySet(), hc.certificatesExpiringBefore(new Date(earlyTime - 1)));
        Assert.assertEquals(Collections.emptySet(), hc.certificatesExpiringBefore(new Date(earlyTime)));
        Assert.assertEquals(Collections.singleton(early), hc.certificatesExpiringBefore(afterEarly));
        Assert.assertEquals(Collections.singleton(early), hc.certificatesExpiringBefore(new Date(Long.MAX_VALUE)));

        // Only the first certificate of a chain, which is the certificate of the server, is checked
        hc = createWithChains(new X509Certificate[] { early, late });
        Assert.assertEquals(Collections.singleton(early), hc.certificatesExpiringBefore(afterEarly));
        Assert.assertEquals(Collections.singleton(early), hc.certificatesExpiringBefore(afterLate));
        hc = createWithChains(new X509Certificate[] { late, early });
        Assert.assertEquals(Collections.emptySet(), hc.certificatesExpiringBefore(afterEarly));
        Assert.assertEquals(Collections.singleton(late), hc.certificatesExpiringBefore(afterLate));

        // Each certificate of the configuration is checked. One that has no chain is ignored.
        hc = createWithChains(new X509Certificate[] { early }, null, new X509Certificate[] { late });
        Assert.assertEquals(Collections.emptySet(), hc.certificatesExpiringBefore(new Date(earlyTime)));
        Assert.assertEquals(Collections.singleton(early), hc.certificatesExpiringBefore(afterEarly));
        Assert.assertEquals(Collections.singleton(early), hc.certificatesExpiringBefore(new Date(lateTime)));
        Assert.assertEquals(new HashSet<>(Arrays.asList(early, late)), hc.certificatesExpiringBefore(afterLate));
        hc = createWithChains(new X509Certificate[] {}, new X509Certificate[] { late });
        Assert.assertEquals(Collections.singleton(late), hc.certificatesExpiringBefore(afterLate));
    }


    /*
     * Creates a configuration with one certificate for each chain. The certificates have an SSLContext that provides
     * that chain.
     */
    private static SSLHostConfig createWithChains(X509Certificate[]... chains) {
        SSLHostConfigCertificate.Type[] types = { SSLHostConfigCertificate.Type.RSA, SSLHostConfigCertificate.Type.EC,
                SSLHostConfigCertificate.Type.DSA };
        SSLHostConfig hc = new SSLHostConfig();
        for (int i = 0; i < chains.length; i++) {
            SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(hc, types[i]);
            certificate.setSslContext(new TesterSSLContext(certificate, "alias-" + i, chains[i]));
            hc.addCertificate(certificate);
        }
        return hc;
    }


    @Test
    public void testCertificatesExpiringBeforeNoSslContext() {
        SSLHostConfig hc = new SSLHostConfig();

        // No certificate
        Assert.assertEquals(Collections.emptySet(), hc.certificatesExpiringBefore(new Date(Long.MAX_VALUE)));
        // and the check does not create the placeholder
        Assert.assertTrue(hc.getCertificates().isEmpty());

        // A certificate that has not been used to create an SSLContext
        hc.addCertificate(new SSLHostConfigCertificate(hc, SSLHostConfigCertificate.Type.RSA));
        Assert.assertEquals(Collections.emptySet(), hc.certificatesExpiringBefore(new Date(Long.MAX_VALUE)));
    }


    @Test
    public void testAdjustRelativePath() throws Exception {
        File tempDir = new File(System.getProperty("tomcat.test.temp", "output/tmp"));
        Assert.assertTrue(tempDir.mkdirs() || tempDir.isDirectory());
        File base = Files.createTempDirectory(tempDir.toPath(), "sslHostConfig").toFile();
        File directory = new File(base, "conf");
        File file = new File(directory, "ca.pem");
        String savedBase = System.getProperty("catalina.base");
        try {
            Assert.assertTrue(directory.mkdir());
            Assert.assertTrue(file.createNewFile());
            System.setProperty("catalina.base", base.getAbsolutePath());

            // No path
            Assert.assertNull(SSLHostConfig.adjustRelativePath(null));
            Assert.assertEquals("", SSLHostConfig.adjustRelativePath(""));

            // A relative path is relative to CATALINA_BASE. It may be the path of a file or of a directory.
            Assert.assertEquals(base.getAbsolutePath() + File.separator + "conf",
                    SSLHostConfig.adjustRelativePath("conf"));
            Assert.assertEquals(base.getAbsolutePath() + File.separator + "conf" + File.separator + "ca.pem",
                    SSLHostConfig.adjustRelativePath("conf" + File.separator + "ca.pem"));

            // An absolute path is not changed
            Assert.assertEquals(directory.getAbsolutePath(),
                    SSLHostConfig.adjustRelativePath(directory.getAbsolutePath()));
            Assert.assertEquals(file.getAbsolutePath(), SSLHostConfig.adjustRelativePath(file.getAbsolutePath()));

            // The path must exist
            doTestAdjustRelativePathNotFound("missing.pem", base.getAbsolutePath() + File.separator + "missing.pem");
            String missing = new File(directory, "missing.pem").getAbsolutePath();
            doTestAdjustRelativePathNotFound(missing, missing);
            // A relative path is not relative to the current directory
            Assert.assertTrue(new File(TesterSupport.CA_CERT_PEM).isFile());
            doTestAdjustRelativePathNotFound(TesterSupport.CA_CERT_PEM,
                    base.getAbsolutePath() + File.separator + TesterSupport.CA_CERT_PEM);
        } finally {
            if (savedBase == null) {
                System.clearProperty("catalina.base");
            } else {
                System.setProperty("catalina.base", savedBase);
            }
            Assert.assertTrue(file.delete());
            Assert.assertTrue(directory.delete());
            Assert.assertTrue(base.delete());
        }
    }


    private void doTestAdjustRelativePathNotFound(String path, String expectedPath) {
        try {
            SSLHostConfig.adjustRelativePath(path);
            Assert.fail("[" + path + "] was accepted");
        } catch (FileNotFoundException fnfe) {
            Assert.assertEquals(message("sslHostConfig.fileNotFound", expectedPath), fnfe.getMessage());
        }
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


    private static Set<String> setOf(String... values) {
        return new HashSet<>(Arrays.asList(values));
    }


    /*
     * Configures the type of the trust store and the provider of that type. If they are not configured, the defaults
     * for key stores are used, and those depend on the system properties that the JVM was started with.
     */
    private static void setTruststoreFormat(SSLHostConfig hc, String type) throws KeyStoreException {
        hc.setTruststoreType(type);
        hc.setTruststoreProvider(KeyStore.getInstance(type).getProvider().getName());
    }


    private static X509Certificate getCertificate(String keystoreFile, String alias) throws Exception {
        KeyStore keystore = KeyStore.getInstance("JKS");
        try (InputStream is = new FileInputStream(keystoreFile)) {
            keystore.load(is, TesterSupport.JKS_PASS.toCharArray());
        }
        X509Certificate certificate = (X509Certificate) keystore.getCertificate(alias);
        Assert.assertNotNull(certificate);
        return certificate;
    }


    private static <T> void common(String name, T defaultValue, T value, BiConsumer<SSLHostConfig,T> setter,
            Function<SSLHostConfig,T> getter) {
        PROPERTIES.add(new Property<>(name, defaultValue, value, null, null, setter, getter));
    }


    private static <T> void config(Type configType, String name, T defaultValue, T value,
            BiConsumer<SSLHostConfig,T> setter, Function<SSLHostConfig,T> getter) {
        PROPERTIES.add(new Property<>(name, defaultValue, value, configType, null, setter, getter));
    }


    private static <T> void trust(Type trustType, String name, T defaultValue, T value,
            BiConsumer<SSLHostConfig,T> setter, Function<SSLHostConfig,T> getter) {
        PROPERTIES.add(new Property<>(name, defaultValue, value, null, trustType, setter, getter));
    }


    /*
     * An attribute of a certificate that can be set on the SSLHostConfig. The value to set is different for each one.
     */
    private static final class CertificateAttribute {

        private final String name;
        private final String value;
        private final Type configType;
        private final BiConsumer<SSLHostConfig,String> setter;
        private final Function<SSLHostConfig,String> getter;
        private final Function<SSLHostConfigCertificate,String> certificateGetter;

        CertificateAttribute(String name, Type configType, BiConsumer<SSLHostConfig,String> setter,
                Function<SSLHostConfig,String> getter, Function<SSLHostConfigCertificate,String> certificateGetter) {
            this.name = name;
            this.value = name + "-value";
            this.configType = configType;
            this.setter = setter;
            this.getter = getter;
            this.certificateGetter = certificateGetter;
        }
    }


    private static final class Property<T> {

        private final String name;
        private final T defaultValue;
        private final T value;
        private final Type configType;
        private final Type trustType;
        private final BiConsumer<SSLHostConfig,T> setter;
        private final Function<SSLHostConfig,T> getter;

        Property(String name, T defaultValue, T value, Type configType, Type trustType,
                BiConsumer<SSLHostConfig,T> setter, Function<SSLHostConfig,T> getter) {
            this.name = name;
            this.defaultValue = defaultValue;
            this.value = value;
            this.configType = configType;
            this.trustType = trustType;
            this.setter = setter;
            this.getter = getter;
        }

        void set(SSLHostConfig hc) {
            setter.accept(hc, value);
        }

        T get(SSLHostConfig hc) {
            return getter.apply(hc);
        }
    }


    /*
     * Collects what a class logs at one level, by default what SSLHostConfig logs at warning level, and keeps it out
     * of the output of the test. A logger only passes a message to its filter if its level permits that message, so
     * the level is changed, until the capture is closed, if the logging configuration does not permit it.
     */
    private static final class LogCapture implements Filter, AutoCloseable {

        private final Logger logger;
        private final Level level;
        private final Filter previousFilter;
        private final Level previousLevel;
        private final List<String> messages = new ArrayList<>();
        private final List<Throwable> throwables = new ArrayList<>();

        LogCapture() {
            this(SSLHostConfig.class, Level.WARNING);
        }

        LogCapture(Class<?> source, Level level) {
            this.logger = Logger.getLogger(source.getName());
            this.level = level;
            this.previousFilter = logger.getFilter();
            this.previousLevel = logger.getLevel();
            logger.setFilter(this);
            if (!logger.isLoggable(level)) {
                logger.setLevel(level);
            }
        }

        @Override
        public boolean isLoggable(LogRecord record) {
            if (record.getLevel() != level) {
                return true;
            }
            messages.add(record.getMessage());
            if (record.getThrown() != null) {
                throwables.add(record.getThrown());
            }
            return false;
        }

        List<String> getMessages() {
            return messages;
        }

        List<Throwable> getThrowables() {
            return throwables;
        }

        @Override
        public void close() {
            logger.setLevel(previousLevel);
            logger.setFilter(previousFilter);
        }
    }


    /*
     * Provides a fixed certificate chain for a fixed alias. It checks that it is asked for the alias of the
     * certificate that it was created for, and then for the chain of that alias.
     */
    private static final class TesterSSLContext implements SSLContext {

        private final SSLHostConfigCertificate certificate;
        private final String alias;
        private final X509Certificate[] chain;

        TesterSSLContext(SSLHostConfigCertificate certificate, String alias, X509Certificate... chain) {
            this.certificate = certificate;
            this.alias = alias;
            this.chain = chain;
        }

        @Override
        public String getServedAlias(SSLHostConfigCertificate certificate) {
            Assert.assertSame(this.certificate, certificate);
            return alias;
        }

        @Override
        public X509Certificate[] getCertificateChain(String alias) {
            Assert.assertEquals(this.alias, alias);
            return chain;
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
        public SSLEngine createSSLEngine() {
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
        public X509Certificate[] getAcceptedIssuers() {
            throw new UnsupportedOperationException();
        }
    }
}
