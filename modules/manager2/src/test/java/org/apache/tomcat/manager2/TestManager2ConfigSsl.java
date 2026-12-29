/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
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
package org.apache.tomcat.manager2;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.math.BigInteger;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.Lifecycle;
import org.apache.catalina.LifecycleState;
import org.apache.catalina.Loader;
import org.apache.catalina.Manager;
import org.apache.catalina.Service;
import org.apache.catalina.connector.Connector;
import org.apache.catalina.startup.SimpleHttpClient;
import org.apache.coyote.http11.AbstractHttp11Protocol;
import org.apache.tomcat.util.net.SSLHostConfig;
import org.apache.tomcat.util.net.SSLHostConfig.CertificateVerification;

/**
 * The TLS host configuration (with a generated keystore) and the context child components through the manager2
 * configuration API.
 */
public class TestManager2ConfigSsl extends Manager2ConfigTestBase {

    /*
     * The certificates of the tests are self signed.
     */
    private static final TrustManager[] TRUST_ALL = new TrustManager[] { new X509TrustManager() {
        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    } };

    @Test
    public void testSslHostConfig() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        // A PKCS12 keystore with an RSA key for the test certificate.
        File keystore = createKeystore(new File(getTemporaryDirectory(), "ssl-test"));

        // A dedicated service so that the TLS connector never is the
        // connector that hosts this web application itself.
        String serviceId = "server/service/CatalinaTLS";
        String connectorId = null;
        int port = 0;

        try {
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"server\",\"type\":\"service\",\"name\":\"CatalinaTLS\"}", 200);
            Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));

            port = freePort();
            request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + serviceId +
                    "\",\"type\":\"connector\",\"protocol\":\"HTTP/1.1\"," + "\"port\":" + port + "}", 200);
            Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));
            connectorId = serviceId + "/connector/0";

            // The node detail of a connector reports whether TLS is
            // enabled (it is not, yet).
            request(client, "GET", MANAGER2 + "/api/config/node/" + connectorId, null, null, 200);
            Map<String, Object> connectorNode = parseObject(client.getResponseBody());
            Assert.assertEquals(Boolean.FALSE, connectorNode.get("sslEnabled"));
            Assert.assertEquals(Boolean.FALSE, findProperty(connectorNode, "sslEnabled").get("value"));

            // Guards ---------------------------------------------------

            // An SSL host configuration can only be added to a connector.
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + serviceId + "/engine/CatalinaTLS\"," + "\"type\":\"sslHostConfig\"}", 400);
            Assert.assertTrue(client.getResponseBody().contains("BAD_PARENT"));

            // The running connector cannot be switched to TLS without a
            // certificate.
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + connectorId + "\",\"type\":\"sslHostConfig\"}", 400);
            Assert.assertTrue(client.getResponseBody().contains("INVALID_VALUE"));
            // Neither attempt leaves a trace in the tree.
            Map<String, Object> tree = fetchTree(client);
            Map<String, Object> connectorNodeTree = findChildById(tree, connectorId);
            Assert.assertNull("Expected no SSL host configuration after the rollback",
                    findChild(connectorNodeTree, "sslHostConfig", "_default_"));

            // A certificate whose keystore cannot be loaded is rejected
            // (the TLS configuration is validated before it is
            // applied) and rolled back; the connector keeps serving
            // plain HTTP without being interrupted.
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + connectorId + "\",\"type\":\"sslHostConfig\"," +
                            "\"certificate\":{\"type\":\"RSA\"," +
                            "\"certificateKeystoreFile\":\"/does/not/exist.p12\"," +
                            "\"certificateKeystorePassword\":\"changeit\"}}",
                    400);
            Assert.assertTrue(client.getResponseBody().contains("ADD_FAILED"));
            Assert.assertNull("Expected no SSL host configuration after the rollback",
                    findChild(findChildById(fetchTree(client), connectorId), "sslHostConfig", "_default_"));

            // An unknown certificate type is rejected.
            request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + connectorId +
                    "\",\"type\":\"sslHostConfig\"," + "\"certificate\":{\"type\":\"BOGUS\"}}", 400);
            Assert.assertTrue(client.getResponseBody().contains("INVALID_NAME"));

            // A certificate is only a child of an SSL host configuration.
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + connectorId + "\",\"type\":\"certificate\"}", 400);
            Assert.assertTrue(client.getResponseBody().contains("BAD_PARENT"));

            // Add ------------------------------------------------------

            // Add the SSL host configuration together with its
            // certificate. The running connector picks up TLS without
            // being interrupted and serves TLS from now on.
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + connectorId + "\",\"type\":\"sslHostConfig\"," +
                            "\"certificate\":{\"type\":\"RSA\",\"certificateKeystoreFile\":\"" + keystore.getPath() +
                            "\",\"certificateKeystorePassword\":\"changeit\"," +
                            "\"certificateKeyAlias\":\"tomcat\",\"certificateKeystoreType\":\"PKCS12\"}}",
                    200);
            Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));

            String sslHostConfigId = connectorId + "/sslHostConfig/_default_";
            String certificateId = sslHostConfigId + "/certificate/0";

            // The TLS branch is visible in the tree.
            tree = fetchTree(client);
            connectorNodeTree = findChildById(tree, connectorId);
            Assert.assertNotNull("Expected the connector in the tree", connectorNodeTree);
            Map<String, Object> sslNode = findChild(connectorNodeTree, "sslHostConfig", "_default_");
            Assert.assertNotNull("Expected the SSL host configuration in the tree", sslNode);
            Assert.assertEquals(sslHostConfigId, sslNode.get("id"));
            Map<String, Object> certNode = findChild(sslNode, "certificate", "RSA");
            Assert.assertNotNull("Expected the certificate in the tree", certNode);
            Assert.assertEquals(certificateId, certNode.get("id"));

            // The node details of the TLS components resolve...
            request(client, "GET", MANAGER2 + "/api/config/node/" + sslHostConfigId, null, null, 200);
            Map<String, Object> sslDetail = parseObject(client.getResponseBody());
            Assert.assertEquals("sslHostConfig", sslDetail.get("type"));
            Assert.assertEquals("_default_", sslDetail.get("name"));
            Assert.assertEquals(Boolean.TRUE, sslDetail.get("isDefault"));
            Map<String, Object> protocolsProp = findProperty(sslDetail, "protocols");
            Assert.assertNotNull("Expected a protocols property", protocolsProp);
            Assert.assertEquals(Boolean.TRUE, protocolsProp.get("writable"));
            request(client, "GET", MANAGER2 + "/api/config/node/" + certificateId, null, null, 200);
            Map<String, Object> certDetail = parseObject(client.getResponseBody());
            Assert.assertEquals("certificate", certDetail.get("type"));
            Assert.assertEquals("RSA", certDetail.get("name"));
            Assert.assertEquals("RSA", findProperty(certDetail, "type").get("value"));
            Assert.assertEquals(keystore.getPath(), findProperty(certDetail, "certificateKeystoreFile").get("value"));

            // ...as does the connector, which now reports TLS enabled.
            request(client, "GET", MANAGER2 + "/api/config/node/" + connectorId, null, null, 200);
            connectorNode = parseObject(client.getResponseBody());
            Assert.assertEquals(Boolean.TRUE, connectorNode.get("sslEnabled"));

            // The connector really serves TLS.
            int status = httpsGet(port, "/");
            Assert.assertTrue("Expected an HTTP response over TLS, got " + status, status >= 200 && status < 600);

            // An attribute of the SSL host configuration can be updated.
            request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                    "{\"id\":\"" + sslHostConfigId + "\",\"name\":\"protocols\"," + "\"value\":\"TLSv1.2+TLSv1.3\"}",
                    200);
            request(client, "GET", MANAGER2 + "/api/config/node/" + sslHostConfigId, null, null, 200);
            sslDetail = parseObject(client.getResponseBody());
            // The protocol set is order independent.
            String protocols = (String) findProperty(sslDetail, "protocols").get("value");
            Assert.assertEquals(new java.util.HashSet<>(List.of("TLSv1.2", "TLSv1.3")),
                    new java.util.HashSet<>(List.of(protocols.split("\\+"))));

            // Read-only TLS attributes are protected.
            request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                    "{\"id\":\"" + certificateId + "\",\"name\":\"type\",\"value\":\"DSA\"}", 400);
            Assert.assertTrue(client.getResponseBody().contains("READ_ONLY"));
            request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                    "{\"id\":\"" + sslHostConfigId + "\",\"name\":\"hostName\",\"value\":\"x\"}", 400);
            Assert.assertTrue(client.getResponseBody().contains("READ_ONLY"));

            // A second certificate can be added (and is applied at once
            // on the running connector) ... For a certificate the
            // "type" field carries the certificate type, not a child
            // component type.
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + sslHostConfigId + "\",\"type\":\"RSA\"," + "\"certificateKeystoreFile\":\"" +
                            keystore.getPath() + "\",\"certificateKeystorePassword\":\"changeit\"," +
                            "\"certificateKeyAlias\":\"tomcat\",\"certificateKeystoreType\":\"PKCS12\"}",
                    200);
            Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));

            // ...and removed again.
            remove(client, token, sslHostConfigId + "/certificate/1", 200);
            Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));

            // The last certificate of a running, TLS enabled connector
            // cannot be removed (the connector would not be able to
            // start anymore).
            remove(client, token, certificateId, 400);
            Assert.assertTrue(client.getResponseBody().contains("SSL_LAST_CERTIFICATE"));

            // Pre-shared keys ------------------------------------------

            // A pre-shared key can be added to the SSL host
            // configuration (it is applied at once on the running, TLS
            // enabled connector; inert for a JSSE based connector, which
            // is what the test connector is).
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + sslHostConfigId + "\",\"type\":\"preSharedKey\"," +
                            "\"identity\":\"client-a\",\"key\":\"000102030405060708090a0b0c0d0e0f\"}",
                    200);
            Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));
            String preSharedKeyId = sslHostConfigId + "/preSharedKey/0";

            // A missing identity or key, and a key that is not
            // hexadecimal, are rejected.
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + sslHostConfigId + "\",\"type\":\"preSharedKey\",\"key\":\"00ff\"}", 400);
            Assert.assertTrue(client.getResponseBody().contains("MISSING_FIELD"));
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + sslHostConfigId + "\",\"type\":\"preSharedKey\",\"identity\":\"x\"}", 400);
            Assert.assertTrue(client.getResponseBody().contains("MISSING_FIELD"));
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + sslHostConfigId + "\",\"type\":\"preSharedKey\"," +
                            "\"identity\":\"x\",\"key\":\"not-hex\"}",
                    400);
            Assert.assertTrue(client.getResponseBody().contains("INVALID_VALUE"));

            // A second key with the same identity is rejected (the keys
            // are selected by identity).
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + sslHostConfigId + "\",\"type\":\"preSharedKey\"," +
                            "\"identity\":\"client-a\",\"key\":\"00ff\"}",
                    409);
            Assert.assertTrue(client.getResponseBody().contains("DUPLICATE"));

            // A pre-shared key is only a child of an SSL host configuration.
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + connectorId + "\",\"type\":\"preSharedKey\"," +
                            "\"identity\":\"x\",\"key\":\"00ff\"}",
                    400);
            Assert.assertTrue(client.getResponseBody().contains("BAD_PARENT"));

            // The key is visible in the tree under its identity...
            tree = fetchTree(client);
            Map<String, Object> pskNode = findChild(
                    findChild(findChildById(tree, connectorId), "sslHostConfig", "_default_"),
                    "preSharedKey", "client-a");
            Assert.assertNotNull("Expected the pre-shared key in the tree", pskNode);
            Assert.assertEquals(preSharedKeyId, pskNode.get("id"));

            // ...and its node detail exposes the three attributes (the
            // key in its hexadecimal form, the digest with its default).
            request(client, "GET", MANAGER2 + "/api/config/node/" + preSharedKeyId, null, null, 200);
            Map<String, Object> pskDetail = parseObject(client.getResponseBody());
            Assert.assertEquals("preSharedKey", pskDetail.get("type"));
            Assert.assertEquals("client-a", pskDetail.get("name"));
            Assert.assertEquals("000102030405060708090a0b0c0d0e0f", findProperty(pskDetail, "key").get("value"));
            Assert.assertEquals("SHA256", findProperty(pskDetail, "digest").get("value"));

            // The digest can be changed and reads back...
            request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                    "{\"id\":\"" + preSharedKeyId + "\",\"name\":\"digest\",\"value\":\"SHA384\"}", 200);
            request(client, "GET", MANAGER2 + "/api/config/node/" + preSharedKeyId, null, null, 200);
            pskDetail = parseObject(client.getResponseBody());
            Assert.assertEquals("SHA384", findProperty(pskDetail, "digest").get("value"));

            // ...while a key that is not hexadecimal is refused.
            request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                    "{\"id\":\"" + preSharedKeyId + "\",\"name\":\"key\",\"value\":\"not-hex\"}", 400);
            Assert.assertTrue(client.getResponseBody().contains("SET_FAILED"));

            // The TLS configuration (including the pre-shared key) is
            // part of the stored server.xml.
            request(client, "GET", MANAGER2 + "/api/config/store/preview", null, null, 200);
            String xml = (String) parseObject(client.getResponseBody()).get("xml");
            Assert.assertTrue(xml.contains("<SSLHostConfig"));
            Assert.assertTrue(xml.contains("certificateKeystoreFile=\""));
            Assert.assertTrue(xml.contains(keystore.getPath()));
            Assert.assertTrue(xml.contains("<PreSharedKey"));
            Assert.assertTrue(xml.contains("identity=\"client-a\""));
            Assert.assertTrue(xml.contains("000102030405060708090a0b0c0d0e0f"));

            // A duplicate host name is rejected.
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + connectorId + "\",\"type\":\"sslHostConfig\"," +
                            "\"hostName\":\"_default_\",\"certificate\":{\"type\":\"RSA\"," +
                            "\"certificateKeystoreFile\":\"" + keystore.getPath() +
                            "\",\"certificateKeystorePassword\":\"changeit\"}}",
                    409);
            Assert.assertTrue(client.getResponseBody().contains("DUPLICATE"));

            // The last pre-shared key can be removed (unlike the last
            // certificate, a key is never required) and disappears from
            // the tree.
            remove(client, token, preSharedKeyId, 200);
            Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));
            tree = fetchTree(client);
            Assert.assertNull("Expected the pre-shared key to be gone",
                    findChild(findChild(findChildById(tree, connectorId), "sslHostConfig", "_default_"),
                            "preSharedKey", "client-a"));

            // The configuration for the clients that name no host, or a host without a configuration of its own,
            // is not taken out of a running connector while it has another one: those clients would be left
            // without TLS.
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + connectorId + "\",\"type\":\"sslHostConfig\",\"hostName\":\"other.tls.test\"," +
                            "\"certificate\":{\"type\":\"RSA\",\"certificateKeystoreFile\":\"" + keystore.getPath() +
                            "\",\"certificateKeystorePassword\":\"changeit\"," +
                            "\"certificateKeyAlias\":\"tomcat\",\"certificateKeystoreType\":\"PKCS12\"}}",
                    200);
            request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                    "{\"id\":\"" + sslHostConfigId + "\",\"confirm\":\"_default_\"}", 400);
            Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"error\":\"SSL_DEFAULT\""));
            status = httpsGet(port, "/");
            Assert.assertTrue("Expected an HTTP response over TLS, got " + status, status >= 200 && status < 600);
            request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                    "{\"id\":\"" + connectorId + "/sslHostConfig/other.tls.test\",\"confirm\":\"other.tls.test\"}", 200);

            // Remove ---------------------------------------------------

            // Remove the SSL host configuration: the connector is
            // restarted and serves plain HTTP again.
            request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                    "{\"id\":\"" + sslHostConfigId + "\",\"confirm\":\"_default_\"}", 200);
            Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));
            request(client, "GET", MANAGER2 + "/api/config/node/" + connectorId, null, null, 200);
            connectorNode = parseObject(client.getResponseBody());
            Assert.assertEquals(Boolean.FALSE, connectorNode.get("sslEnabled"));
            // The connector serves plain HTTP again (no TLS handshake).
            int plainStatus = httpGetPlain(port, "/");
            Assert.assertTrue("Expected plain HTTP, got " + plainStatus, plainStatus >= 200 && plainStatus < 600);
        } finally {
            // Best effort cleanup (ignore failures, including assertion
            // errors: the failure of the test itself is reported).
            try {
                if (connectorId != null) {
                    request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                            "{\"id\":\"" + connectorId + "\"," + "\"confirm\":\"HTTP/1.1 (port " + port + ")\"}", 200);
                }
            } catch (Throwable e) {
                // Best effort.
            }
            try {
                request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                        "{\"id\":\"" + serviceId + "\",\"confirm\":\"CatalinaTLS\"}", 200);
            } catch (Throwable e) {
                // Best effort.
            }
        }

        client.disconnect();
    }


    /*
     * A TLS configuration can be for the hosts of a domain: Tomcat looks for "*.example.com" when a host has no
     * configuration of its own. Such a name was refused as not being a name. And a certificate that is added
     * without a type says "certificate" where the type of a certificate goes, which is what the page sends when the
     * type is left as it is: that was refused as an invalid name too, where it asks for the default type.
     */
    @Test
    public void testWildcardHostAndCertificateWithoutAType() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        File keystore = createKeystore(new File(getTemporaryDirectory(), "tls-wild"));
        String store = "\"certificateKeystoreFile\":\"" + keystore.getPath() +
                "\",\"certificateKeystorePassword\":\"changeit\",\"certificateKeyAlias\":\"tomcat\"," +
                "\"certificateKeystoreType\":\"PKCS12\"}";
        String serviceId = "server/service/CatalinaWild";
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"server\",\"type\":\"service\",\"name\":\"CatalinaWild\"}", 200);
        request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + serviceId +
                "\",\"type\":\"connector\",\"protocol\":\"HTTP/1.1\",\"port\":" + freePort() + "}", 200);
        String connectorId = serviceId + "/connector/0";
        String rsa = "\",\"certificate\":{\"type\":\"RSA\"," + store + "}";
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + connectorId + "\",\"type\":\"sslHostConfig" + rsa, 200);

        request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + connectorId +
                "\",\"type\":\"sslHostConfig\",\"hostName\":\"*.Wild.tls.test" + rsa, 200);
        String wildId = connectorId + "/sslHostConfig/*.wild.tls.test";
        Assert.assertEquals("*.wild.tls.test", fetchNode(client, wildId).get("name"));
        for (String name : new String[] { "*", "*.", "*wild.tls.test", "www.*.tls.test", "wild.tls.*" }) {
            request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + connectorId +
                    "\",\"type\":\"sslHostConfig\",\"hostName\":\"" + name + rsa, 400);
            Assert.assertEquals(name, "INVALID_NAME", parseObject(client.getResponseBody()).get("error"));
        }

        // Without a type: Tomcat has the say, and it wants a type for each certificate once there are two.
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + wildId + "\",\"type\":\"certificate\"," + store, 400);
        Assert.assertEquals(client.getResponseBody(), "ADD_FAILED",
                parseObject(client.getResponseBody()).get("error"));
        // With one, as before
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + wildId + "\",\"type\":\"RSA\"," + store, 200);

        remove(client, token, wildId, 200);

        client.disconnect();
    }


    /*
     * A connector loads its keystores when it opens its port, and it keeps the port while it is stopped: starting it
     * again loads nothing. What was changed about TLS while the connector was stopped was therefore never used, and
     * a connector that was given its first TLS configuration while it was stopped started as a TLS connector that
     * had loaded no certificate: it completed no handshake, and answered no plain request any more.
     */
    @Test
    public void testTlsChangesOnAStoppedConnector() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        File first = createKeystore(new File(getTemporaryDirectory(), "tls-stopped-1"));
        File second = createKeystore(new File(getTemporaryDirectory(), "tls-stopped-2"));
        Assert.assertNotEquals(serialIn(first), serialIn(second));

        String serviceId = "server/service/CatalinaStopped";
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"server\",\"type\":\"service\",\"name\":\"CatalinaStopped\"}", 200);
        int port = freePort();
        request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + serviceId +
                "\",\"type\":\"connector\",\"protocol\":\"HTTP/1.1\",\"port\":" + port + "}", 200);
        String connectorId = serviceId + "/connector/0";
        String certificateId = connectorId + "/sslHostConfig/_default_/certificate/0";

        // The first TLS configuration of a stopped connector needs its certificate, as on a running one, and the
        // connector serves it when it is started.
        lifecycle(client, token, connectorId, "stop");
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + connectorId + "\",\"type\":\"sslHostConfig\"}", 400);
        Assert.assertEquals("INVALID_VALUE", parseObject(client.getResponseBody()).get("error"));
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + connectorId + "\",\"type\":\"sslHostConfig\"," +
                        "\"certificate\":{\"type\":\"RSA\",\"certificateKeystoreFile\":\"" + first.getPath() +
                        "\",\"certificateKeystorePassword\":\"changeit\"," +
                        "\"certificateKeyAlias\":\"tomcat\",\"certificateKeystoreType\":\"PKCS12\"}}",
                200);
        lifecycle(client, token, connectorId, "start");
        Assert.assertEquals(serialIn(first), servedSerial(port));

        // Another keystore that is set while the connector is stopped is the one it serves from then on.
        lifecycle(client, token, connectorId, "stop");
        request(client, "POST", MANAGER2 + "/api/config/attribute", token, "{\"id\":\"" + certificateId +
                "\",\"name\":\"certificateKeystoreFile\",\"value\":\"" + second.getPath() + "\"}", 200);
        lifecycle(client, token, connectorId, "start");
        Assert.assertEquals(serialIn(second), servedSerial(port));

        // And one that cannot be loaded is refused then, not found out at the next start of Tomcat.
        lifecycle(client, token, connectorId, "stop");
        request(client, "POST", MANAGER2 + "/api/config/attribute", token, "{\"id\":\"" + certificateId +
                "\",\"name\":\"certificateKeystoreFile\",\"value\":\"" + second.getPath() + ".missing\"}", 400);
        Assert.assertEquals("UPDATE_FAILED", parseObject(client.getResponseBody()).get("error"));
        lifecycle(client, token, connectorId, "start");
        Assert.assertEquals(serialIn(second), servedSerial(port));

        client.disconnect();
    }


    /*
     * A connector that asks every client for a certificate turns away who has none. Set on the connector that the
     * request itself arrived on, by an administrator who presents no certificate, that is the administrator shutting
     * the door on himself: no later request gets through, also not the one that would take the setting back.
     */
    @Test
    public void testOwnConnectorDoesNotDemandACertificateTheCallerLacks() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        String sessionId = client.getSessionId();

        // A second connector of the service of this web application, with TLS.
        File keystore = createKeystore(new File(getTemporaryDirectory(), "tls-own"));
        String serviceId = (String) firstChildOfType(fetchTree(client), "service").get("id");
        int port = freePort();
        request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + serviceId +
                "\",\"type\":\"connector\",\"protocol\":\"HTTP/1.1\",\"port\":" + port + "}", 200);
        String connectorId = serviceId + "/connector/1";
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + connectorId + "\",\"type\":\"sslHostConfig\"," +
                        "\"certificate\":{\"type\":\"RSA\",\"certificateKeystoreFile\":\"" + keystore.getPath() +
                        "\",\"certificateKeystorePassword\":\"changeit\"," +
                        "\"certificateKeyAlias\":\"tomcat\",\"certificateKeystoreType\":\"PKCS12\"}}",
                200);
        SSLHostConfig sslHostConfig = getTomcatInstance().getService().findConnectors()[1].findSslHostConfigs()[0];
        String change = "{\"id\":\"" + connectorId + "/sslHostConfig/_default_\",\"name\":\"certificateVerification\"," +
                "\"value\":\"%s\"}";

        // Through that connector, without a certificate: the demand is refused, a wish is not.
        String[] answer = httpsPost(port, MANAGER2 + "/api/config/attribute", String.format(change, "required"),
                sessionId, token);
        Assert.assertEquals(answer[1], "403", answer[0]);
        Assert.assertEquals("SELF_LOCKOUT", parseObject(answer[1]).get("error"));
        Assert.assertEquals(CertificateVerification.NONE, sslHostConfig.getCertificateVerification());
        answer = httpsPost(port, MANAGER2 + "/api/config/attribute", String.format(change, "optional"), sessionId,
                token);
        Assert.assertEquals(answer[1], "200", answer[0]);
        Assert.assertEquals(CertificateVerification.OPTIONAL, sslHostConfig.getCertificateVerification());

        // Through the other connector the demand is taken: who made the request is not kept out by it.
        request(client, "POST", MANAGER2 + "/api/config/attribute", token, String.format(change, "required"), 200);
        Assert.assertEquals(CertificateVerification.REQUIRED, sslHostConfig.getCertificateVerification());

        client.disconnect();
    }


    /*
     * A request of the signed-in administrator through a TLS connector: the status and the body of the answer.
     */
    private static String[] httpsPost(int port, String path, String body, String sessionId, String token)
            throws Exception {
        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(null, TRUST_ALL, new SecureRandom());
        HttpsURLConnection connection = (HttpsURLConnection) URI.create("https://localhost:" + port + path).toURL()
                .openConnection();
        connection.setSSLSocketFactory(sslContext.getSocketFactory());
        connection.setHostnameVerifier((hostname, session) -> true);
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(10000);
        connection.setRequestMethod("POST");
        connection.setRequestProperty("Cookie", "JSESSIONID=" + sessionId);
        connection.setRequestProperty("X-CSRF-Token", token);
        connection.setRequestProperty("Content-Type", "application/json");
        connection.setDoOutput(true);
        try {
            connection.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
            int status = connection.getResponseCode();
            InputStream in = status < 400 ? connection.getInputStream() : connection.getErrorStream();
            return new String[] { String.valueOf(status),
                    in == null ? "" : new String(in.readAllBytes(), StandardCharsets.UTF_8) };
        } finally {
            connection.disconnect();
        }
    }


    private void lifecycle(SimpleHttpClient client, String token, String id, String op) throws Exception {
        request(client, "POST", MANAGER2 + "/api/config/lifecycle", token,
                "{\"id\":\"" + id + "\",\"op\":\"" + op + "\"}", 200);
    }


    /*
     * The serial number of the certificate in a keystore of the tests.
     */
    private static BigInteger serialIn(File keystore) throws Exception {
        return certificateIn(keystore).getSerialNumber();
    }


    private static X509Certificate certificateIn(File keystore) throws Exception {
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream in = new FileInputStream(keystore)) {
            store.load(in, "changeit".toCharArray());
        }
        return (X509Certificate) store.getCertificate("tomcat");
    }


    /*
     * The serial number of the certificate that the connector on the given port presents.
     */
    private static BigInteger servedSerial(int port) throws Exception {
        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(null, TRUST_ALL, new SecureRandom());
        try (SSLSocket socket = (SSLSocket) sslContext.getSocketFactory().createSocket("localhost", port)) {
            socket.setSoTimeout(10000);
            socket.startHandshake();
            return ((X509Certificate) socket.getSession().getPeerCertificates()[0]).getSerialNumber();
        }
    }


    @Test
    public void testContextComponents() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String hostId = null;
        String ctxId = null;
        try {
            // A context to operate on (the self context is guarded).
            Map<String, Object> tree = fetchTree(client);
            Map<String, Object> engine = firstChildOfType(firstChildOfType(tree, "service"), "engine");
            String engineId = (String) engine.get("id");
            Map<String, Object> hostNode = findChild(engine, "host", "localhost");
            hostId = (String) hostNode.get("id");

            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + hostId + "\",\"type\":\"context\"," + "\"path\":\"/comptest\"}", 200);
            Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));

            // Display --------------------------------------------------

            // A running context always has a manager, a resource root,
            // a loader and a cookie processor (created at context start)
            // and they are all shown as children of the context.
            tree = fetchTree(client);
            Map<String, Object> engine2 = firstChildOfType(firstChildOfType(tree, "service"), "engine");
            Map<String, Object> hostNode2 = findChild(engine2, "host", "localhost");
            Map<String, Object> ctxEntry = findChild(hostNode2, "context", "/comptest");
            Assert.assertNotNull("Expected the new context in the tree", ctxEntry);
            ctxId = (String) ctxEntry.get("id");
            Map<String, Object> ctxNode = findChildById(tree, ctxId);
            Map<String, Object> manager = findChild(ctxNode, "manager", "StandardManager");
            Assert.assertNotNull("Expected the manager", manager);
            String managerId = (String) manager.get("id");
            Assert.assertEquals(ctxId + "/manager/0", managerId);
            Assert.assertEquals("STARTED", manager.get("state"));
            Map<String, Object> resources = findChild(ctxNode, "resources", "StandardRoot");
            Assert.assertNotNull("Expected the resources", resources);
            String resourcesId = (String) resources.get("id");
            Map<String, Object> loader = findChild(ctxNode, "loader", "WebappLoader");
            Assert.assertNotNull("Expected the loader", loader);
            String loaderId = (String) loader.get("id");
            Map<String, Object> cookie = findChild(ctxNode, "cookieProcessor", "Rfc6265CookieProcessor");
            Assert.assertNotNull("Expected the cookie processor", cookie);
            String cookieId = (String) cookie.get("id");

            // The manager shows its session id generator as a child.
            Map<String, Object> generator = findChild(manager, "sessionIdGenerator", "StandardSessionIdGenerator");
            Assert.assertNotNull("Expected the session id generator", generator);
            String generatorId = (String) generator.get("id");
            Assert.assertEquals(managerId + "/sessionIdGenerator/0", generatorId);

            // The node detail of each component exposes its properties:
            // the manager and the resources through their modeler
            // descriptor, the others through the explicit attribute list.
            request(client, "GET", MANAGER2 + "/api/config/node/" + managerId, null, null, 200);
            Map<String, Object> detail = parseObject(client.getResponseBody());
            Assert.assertEquals("manager", detail.get("type"));
            Assert.assertEquals(Boolean.TRUE, findProperty(detail, "maxActive").get("writable"));
            request(client, "GET", MANAGER2 + "/api/config/node/" + resourcesId, null, null, 200);
            detail = parseObject(client.getResponseBody());
            Assert.assertEquals(Boolean.TRUE, findProperty(detail, "allowLinking").get("writable"));
            request(client, "GET", MANAGER2 + "/api/config/node/" + loaderId, null, null, 200);
            detail = parseObject(client.getResponseBody());
            Assert.assertEquals(Boolean.TRUE, findProperty(detail, "delegate").get("writable"));
            request(client, "GET", MANAGER2 + "/api/config/node/" + cookieId, null, null, 200);
            detail = parseObject(client.getResponseBody());
            Assert.assertEquals(Boolean.TRUE, findProperty(detail, "sameSiteCookies").get("writable"));
            request(client, "GET", MANAGER2 + "/api/config/node/" + generatorId, null, null, 200);
            detail = parseObject(client.getResponseBody());
            Assert.assertEquals(Boolean.TRUE, findProperty(detail, "sessionIdLength").get("writable"));

            // Configure ------------------------------------------------

            // The attributes of each component can be updated and the
            // new value is reported by the node detail.
            request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                    "{\"id\":\"" + managerId + "\",\"name\":\"maxActive\",\"value\":42}", 200);
            request(client, "GET", MANAGER2 + "/api/config/node/" + managerId, null, null, 200);
            detail = parseObject(client.getResponseBody());
            Assert.assertEquals(42, ((Number) findProperty(detail, "maxActive").get("value")).intValue());
            request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                    "{\"id\":\"" + loaderId + "\",\"name\":\"delegate\",\"value\":true}", 200);
            request(client, "GET", MANAGER2 + "/api/config/node/" + loaderId, null, null, 200);
            detail = parseObject(client.getResponseBody());
            Assert.assertEquals(Boolean.TRUE, findProperty(detail, "delegate").get("value"));
            request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                    "{\"id\":\"" + cookieId + "\",\"name\":\"sameSiteCookies\"," + "\"value\":\"LAX\"}", 200);
            request(client, "GET", MANAGER2 + "/api/config/node/" + cookieId, null, null, 200);
            detail = parseObject(client.getResponseBody());
            Assert.assertEquals("LAX", findProperty(detail, "sameSiteCookies").get("value"));
            request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                    "{\"id\":\"" + generatorId + "\",\"name\":\"sessionIdLength\",\"value\":40}", 200);
            request(client, "GET", MANAGER2 + "/api/config/node/" + generatorId, null, null, 200);
            detail = parseObject(client.getResponseBody());
            Assert.assertEquals(40, ((Number) findProperty(detail, "sessionIdLength").get("value")).intValue());

            // An invalid value is rejected by the component itself.
            request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                    "{\"id\":\"" + cookieId + "\",\"name\":\"sameSiteCookies\"," + "\"value\":\"bogus\"}", 400);
            Assert.assertTrue(client.getResponseBody().contains("SET_FAILED"));

            // Add (replace) ---------------------------------------------

            // A context holds exactly one of each of these components, so
            // adding one replaces the current instance: the attribute
            // value set on the old instance is gone afterwards. The
            // cookie processor and the session id generator are replaced
            // while the application runs.
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + ctxId + "\",\"type\":\"cookieProcessor\"," +
                            "\"className\":\"org.apache.tomcat.util.http.Rfc6265CookieProcessor\"}",
                    200);
            request(client, "GET", MANAGER2 + "/api/config/node/" + cookieId, null, null, 200);
            detail = parseObject(client.getResponseBody());
            Assert.assertEquals("Expected the default sameSiteCookies of the new processor", "UNSET",
                    findProperty(detail, "sameSiteCookies").get("value"));

            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + managerId + "\",\"type\":\"sessionIdGenerator\"," +
                            "\"className\":\"org.apache.catalina.util.StandardSessionIdGenerator\"}",
                    200);
            request(client, "GET", MANAGER2 + "/api/config/node/" + generatorId, null, null, 200);
            detail = parseObject(client.getResponseBody());
            Assert.assertEquals("Expected the default sessionIdLength of the new generator", 16,
                    ((Number) findProperty(detail, "sessionIdLength").get("value")).intValue());

            // A class that does not implement the expected interface (or
            // that does not exist) is rejected.
            request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + ctxId +
                    "\",\"type\":\"manager\"," + "\"className\":\"org.apache.catalina.realm.MemoryRealm\"}", 400);
            Assert.assertTrue(client.getResponseBody().contains("INVALID_CLASS"));
            request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + ctxId +
                    "\",\"type\":\"loader\"," + "\"className\":\"org.example.NoSuchLoader\"}", 400);
            Assert.assertTrue(client.getResponseBody().contains("INVALID_CLASS"));
            request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + managerId +
                    "\",\"type\":\"sessionIdGenerator\"," + "\"className\":\"org.example.NoSuchGenerator\"}", 400);
            Assert.assertTrue(client.getResponseBody().contains("INVALID_CLASS"));

            // The parent must be a context (a manager for the session id
            // generator).
            request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + engineId +
                    "\",\"type\":\"manager\"," + "\"className\":\"org.apache.catalina.session.StandardManager\"}", 400);
            Assert.assertTrue(client.getResponseBody().contains("BAD_PARENT"));
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + ctxId + "\",\"type\":\"sessionIdGenerator\"," +
                            "\"className\":\"org.apache.catalina.util.StandardSessionIdGenerator\"}",
                    400);
            Assert.assertTrue(client.getResponseBody().contains("BAD_PARENT"));

            // Replacing the manager (or the loader) of this web
            // application's own context is refused: it would destroy the
            // admin session (or the classes of the running application).
            // (The self context id is derived directly: the context path
            // "/" encodes as "+", so "/manager2" becomes "+manager2".)
            String selfCtxId = hostId + "/context/" + MANAGER2.replace("/", "+");
            request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + selfCtxId +
                    "\",\"type\":\"manager\"," + "\"className\":\"org.apache.catalina.session.StandardManager\"}", 403);
            Assert.assertTrue(client.getResponseBody().contains("SELF_COMPONENT"));
            request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + selfCtxId +
                    "\",\"type\":\"loader\"," + "\"className\":\"org.apache.catalina.loader.WebappLoader\"}", 403);
            Assert.assertTrue(client.getResponseBody().contains("SELF_COMPONENT"));

            // The session manager, the class loader and the resources of
            // a running context cannot be replaced: the application runs
            // on them...
            Context context = (Context) getTomcatInstance().getHost().findChild("/comptest");
            Manager runningManager = context.getManager();
            Loader runningLoader = context.getLoader();
            String[][] replacements = new String[][] { { "manager", "org.apache.catalina.session.StandardManager" },
                    { "loader", "org.apache.catalina.loader.WebappLoader" },
                    { "resources", "org.apache.catalina.webresources.StandardRoot" } };
            for (String[] replacement : replacements) {
                request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + ctxId +
                        "\",\"type\":\"" + replacement[0] + "\",\"className\":\"" + replacement[1] + "\"}", 400);
                Map<String, Object> answer = parseObject(client.getResponseBody());
                Assert.assertEquals("Unexpected answer for " + replacement[0], "CONTEXT_RUNNING",
                        answer.get("error"));
                Assert.assertTrue(String.valueOf(answer.get("message")).contains("/comptest"));
            }
            Assert.assertSame(runningManager, context.getManager());
            Assert.assertSame(runningLoader, context.getLoader());
            Assert.assertEquals(LifecycleState.STARTED, ((Lifecycle) runningManager).getState());
            Assert.assertEquals(LifecycleState.STARTED, ((Lifecycle) runningLoader).getState());

            // ...but they can on a stopped context, and they are started
            // with it. The values set on the old instances are gone.
            context.stop();
            for (String[] replacement : replacements) {
                request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + ctxId +
                        "\",\"type\":\"" + replacement[0] + "\",\"className\":\"" + replacement[1] + "\"}", 200);
            }
            context.start();
            Assert.assertNotSame(runningManager, context.getManager());
            Assert.assertNotSame(runningLoader, context.getLoader());
            request(client, "GET", MANAGER2 + "/api/config/node/" + resourcesId, null, null, 200);
            detail = parseObject(client.getResponseBody());
            Assert.assertEquals("StandardRoot", detail.get("name"));
            Assert.assertEquals("STARTED", detail.get("state"));
            request(client, "GET", MANAGER2 + "/api/config/node/" + managerId, null, null, 200);
            detail = parseObject(client.getResponseBody());
            Assert.assertEquals("Expected the default maxActive of the new manager", 0,
                    ((Number) findProperty(detail, "maxActive").get("value")).intValue());
            Assert.assertEquals("STARTED", detail.get("state"));
            request(client, "GET", MANAGER2 + "/api/config/node/" + loaderId, null, null, 200);
            detail = parseObject(client.getResponseBody());
            Assert.assertEquals("Expected the default delegate of the new loader", Boolean.FALSE,
                    findProperty(detail, "delegate").get("value"));
            Assert.assertEquals("STARTED", detail.get("state"));
            // The new manager has its own (default) session id generator.
            tree = fetchTree(client);
            Map<String, Object> newManager = findChild(findChildById(tree, ctxId), "manager", "StandardManager");
            Assert.assertNotNull(findChild(newManager, "sessionIdGenerator", "StandardSessionIdGenerator"));

            // Remove ---------------------------------------------------

            // These components are required by the context (or the
            // manager) and cannot be removed - only replaced.
            for (String id : List.of(managerId, resourcesId, loaderId, cookieId, generatorId)) {
                request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                        "{\"id\":\"" + id + "\",\"confirm\":\"x\"}", 400);
                Assert.assertTrue(client.getResponseBody().contains("REQUIRED_COMPONENT"));
            }
        } finally {
            // Best effort cleanup (ignore failures, including assertion
            // errors: the failure of the test itself is reported).
            try {
                if (ctxId != null) {
                    request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                            "{\"id\":\"" + ctxId + "\",\"confirm\":\"/comptest\"}", 200);
                }
            } catch (Throwable e) {
                // Best effort.
            }
        }

        client.disconnect();
    }

    /*
     * A session manager that does not start is the reason the manager and the class loader are only replaced while
     * their application is stopped. A context destroys the manager it gives up, so there is nothing to go back to
     * when the new one fails; the application would run on with a destroyed manager and fail at its next start. With
     * the application stopped, the failure shows where it belongs, at the start, and the manager is replaced again.
     */
    @Test
    public void testSessionManagerThatDoesNotStartIsReplacedAgain() throws Exception {
        setup();

        Context app = getTomcatInstance().addContext("/swap", null);
        Manager first = app.getManager();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        Map<String, Object> engine = firstChildOfType(firstChildOfType(fetchTree(client), "service"), "engine");
        String ctxId = findChild(engine, "host", "localhost").get("id") + "/context/+swap";
        // A manager for a cluster. This application is in none, so the manager cannot start.
        String clustered = "{\"parent\":\"" + ctxId +
                "\",\"type\":\"manager\",\"className\":\"org.apache.catalina.ha.session.DeltaManager\"}";
        String standard = "{\"parent\":\"" + ctxId +
                "\",\"type\":\"manager\",\"className\":\"org.apache.catalina.session.StandardManager\"}";

        // While the application runs it keeps the manager it has, and its sessions.
        request(client, "POST", MANAGER2 + "/api/config/child", token, clustered, 400);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"CONTEXT_RUNNING\""));
        Assert.assertSame(first, app.getManager());
        Assert.assertEquals(LifecycleState.STARTED, ((Lifecycle) first).getState());

        // Stopped, it takes the new manager, and then does not start.
        lifecycle(client, token, ctxId, "stop", 200);
        request(client, "POST", MANAGER2 + "/api/config/child", token, clustered, 200);
        lifecycle(client, token, ctxId, "start", 400);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"START_FAILED\""));
        Assert.assertFalse(app.getState().isAvailable());

        // Another manager, and it starts.
        request(client, "POST", MANAGER2 + "/api/config/child", token, standard, 200);
        lifecycle(client, token, ctxId, "start", 200);
        Assert.assertEquals(LifecycleState.STARTED, app.getState());
        Assert.assertEquals(LifecycleState.STARTED, ((Lifecycle) app.getManager()).getState());
        Assert.assertEquals("org.apache.catalina.session.StandardManager", app.getManager().getClass().getName());

        client.disconnect();
    }


    private void lifecycle(SimpleHttpClient client, String token, String id, String op, int expectedStatus)
            throws Exception {
        request(client, "POST", MANAGER2 + "/api/config/lifecycle", token,
                "{\"id\":\"" + id + "\",\"op\":\"" + op + "\"}", expectedStatus);
    }


    /*
     * A new certificate and its key belong together. Changed one after the other, the connector would use the new
     * certificate with the old key in between, and nobody could connect. With one request the connector reads both at
     * once, and when they cannot be used, both are put back.
     */
    @Test
    public void testCertificateAndItsKeyAtOnce() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        File first = createKeystore(new File(getTemporaryDirectory(), "tls-pair-1"));
        File second = createKeystore(new File(getTemporaryDirectory(), "tls-pair-2"));
        File[] firstPair = pemOf(first);
        File[] secondPair = pemOf(second);

        String serviceId = "server/service/CatalinaPair";
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"server\",\"type\":\"service\",\"name\":\"CatalinaPair\"}", 200);
        int port = freePort();
        request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + serviceId +
                "\",\"type\":\"connector\",\"protocol\":\"HTTP/1.1\",\"port\":" + port + "}", 200);
        String connectorId = serviceId + "/connector/0";
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + connectorId + "\",\"type\":\"sslHostConfig\",\"certificate\":{\"type\":\"RSA\"," +
                        "\"certificateFile\":\"" + firstPair[0].getPath() + "\",\"certificateKeyFile\":\"" +
                        firstPair[1].getPath() + "\"}}",
                200);
        Assert.assertEquals(serialIn(first), servedSerial(port));
        String certificateId = connectorId + "/sslHostConfig/_default_/certificate/0";
        Assert.assertEquals(3, checkMarks(client, findChildById(fetchTree(client), connectorId)));

        // Both, and one of them is not there: neither is changed
        request(client, "POST", MANAGER2 + "/api/config/attributes", token, "{\"id\":\"" + certificateId +
                "\",\"values\":{\"certificateFile\":\"" + secondPair[0].getPath() + "\",\"certificateKeyFile\":\"" +
                secondPair[1].getPath() + ".missing\"}}", 400);
        Map<String, Object> answer = parseObject(client.getResponseBody());
        Assert.assertEquals("UPDATE_FAILED", answer.get("error"));
        Assert.assertEquals(2, getMap(answer, "errors").size());
        Map<String, Object> node = fetchNode(client, certificateId);
        Assert.assertEquals(firstPair[0].getPath(), findProperty(node, "certificateFile").get("value"));
        Assert.assertEquals(firstPair[1].getPath(), findProperty(node, "certificateKeyFile").get("value"));
        Assert.assertEquals(serialIn(first), servedSerial(port));

        // The new certificate with the old key: refused, for this host name and for another one
        request(client, "POST", MANAGER2 + "/api/config/attributes", token, "{\"id\":\"" + certificateId +
                "\",\"values\":{\"certificateFile\":\"" + secondPair[0].getPath() + "\"}}", 400);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("private key"));
        Assert.assertEquals(firstPair[0].getPath(),
                findProperty(fetchNode(client, certificateId), "certificateFile").get("value"));
        Assert.assertEquals(serialIn(first), servedSerial(port));
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + connectorId + "\",\"type\":\"sslHostConfig\",\"hostName\":\"other.tls.test\"," +
                        "\"certificate\":{\"type\":\"RSA\",\"certificateFile\":\"" + secondPair[0].getPath() +
                        "\",\"certificateKeyFile\":\"" + firstPair[1].getPath() + "\"}}",
                400);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("private key"));
        Assert.assertNull(findChildById(fetchTree(client), connectorId + "/sslHostConfig/other.tls.test"));

        // Both
        request(client, "POST", MANAGER2 + "/api/config/attributes", token, "{\"id\":\"" + certificateId +
                "\",\"values\":{\"certificateFile\":\"" + secondPair[0].getPath() + "\",\"certificateKeyFile\":\"" +
                secondPair[1].getPath() + "\"}}", 200);
        Assert.assertEquals(2, getList(parseObject(client.getResponseBody()), "changed").size());
        Assert.assertEquals(serialIn(second), servedSerial(port));

        client.disconnect();
    }


    /*
     * The SSL tab of Diagnostics: the certificates with the day on which they end, and reading them again. One that
     * cannot be read is named with the reason, keeps what it had, and does not keep the others from being read. JSSE
     * takes a key that does not belong to the certificate without a word, and then nobody can connect: these files are
     * not read at all. The Dashboard says which certificate ends soon.
     */
    @Test
    public void testCertificatesAreReadAgain() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        File first = createKeystore(new File(getTemporaryDirectory(), "tls-read-1"));
        File second = createKeystore(new File(getTemporaryDirectory(), "tls-read-2"));
        File shop = createKeystore(new File(getTemporaryDirectory(), "tls-read-shop"));
        File[] used = pemOf(first);
        File[] renewed = pemOf(second);
        File[] shopFiles = pemOf(shop);
        byte[] firstKey = Files.readAllBytes(used[1].toPath());

        String serviceId = "server/service/CatalinaRead";
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"server\",\"type\":\"service\",\"name\":\"CatalinaRead\"}", 200);
        int port = freePort();
        request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + serviceId +
                "\",\"type\":\"connector\",\"protocol\":\"HTTP/1.1\",\"port\":" + port + "}", 200);
        String connectorId = serviceId + "/connector/0";
        for (String[] host : new String[][] { { "_default_", used[0].getPath(), used[1].getPath() },
                { "shop.tls.test", shopFiles[0].getPath(), shopFiles[1].getPath() } }) {
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + connectorId + "\",\"type\":\"sslHostConfig\",\"hostName\":\"" + host[0] +
                            "\",\"certificate\":{\"type\":\"RSA\",\"certificateFile\":\"" + host[1] +
                            "\",\"certificateKeyFile\":\"" + host[2] + "\"}}",
                    200);
        }

        // The one for any other name is first
        Map<String, Object> certificate = shownCertificate(client, 0, "_default_");
        Map<String, Object> leaf = asMap(getList(certificate, "chain").get(0));
        Assert.assertEquals("localhost", leaf.get("name"));
        Assert.assertEquals("localhost", leaf.get("issuerName"));
        Assert.assertEquals("RSA", leaf.get("key"));
        Assert.assertEquals(2048, getInt(leaf.get("keyBits")).intValue());
        Assert.assertEquals(certificateIn(first).getNotAfter().getTime(), getInt(leaf.get("until")).longValue());
        Assert.assertEquals(Boolean.FALSE, certificate.get("wrongKey"));
        String shopBefore = shownSerial(client, 1, "shop.tls.test");

        request(client, "GET", MANAGER2 + "/api/ssl/ciphers", token, null, 200);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"TLSv1.3\""));
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"TLS_AES_256_GCM_SHA384\""));
        request(client, "GET", MANAGER2 + "/api/ssl/trusted", token, null, 200);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"trusted\":[]"));

        // Renewed files are used once they are read
        copy(renewed[0], used[0]);
        copy(renewed[1], used[1]);
        Assert.assertEquals(serialIn(first), servedSerial(port));
        request(client, "POST", MANAGER2 + "/api/ssl/reload", token, "{\"tlsHostName\":\"_DEFAULT_\"}", 200);
        Assert.assertEquals(serialIn(second), servedSerial(port));

        request(client, "POST", MANAGER2 + "/api/ssl/reload", token, "{\"tlsHostName\":\"other.tls.test\"}", 404);
        Map<String, Object> answer = parseObject(client.getResponseBody());
        Assert.assertEquals("TLS_HOST_NOT_FOUND", answer.get("error"));

        // One of the two cannot be read
        Files.writeString(used[0].toPath(), "no certificate");
        copy(renewed[0], shopFiles[0]);
        copy(renewed[1], shopFiles[1]);
        request(client, "POST", MANAGER2 + "/api/ssl/reload", token, "{}", 400);
        answer = parseObject(client.getResponseBody());
        Assert.assertEquals("OPERATION_FAILED", answer.get("error"));
        String message = String.valueOf(answer.get("message"));
        Assert.assertTrue(message, message.contains("[any host name]"));
        Assert.assertFalse(message, message.contains("shop.tls.test"));
        Assert.assertFalse(message, message.endsWith(": null"));
        Assert.assertEquals(serialIn(second), servedSerial(port));
        Assert.assertNotEquals(shopBefore, shownSerial(client, 1, "shop.tls.test"));

        // The new certificate with the old key
        copy(renewed[0], used[0]);
        Files.write(used[1].toPath(), firstKey);
        request(client, "POST", MANAGER2 + "/api/ssl/reload", token, "{}", 400);
        message = String.valueOf(parseObject(client.getResponseBody()).get("message"));
        Assert.assertTrue(message, message.contains("[any host name]") && message.contains("private key"));
        Assert.assertFalse(message, message.contains("shop.tls.test"));
        Assert.assertEquals(serialIn(second), servedSerial(port));
        Assert.assertEquals(Boolean.FALSE, shownCertificate(client, 0, "_default_").get("wrongKey"));

        // The connector itself takes them, when Tomcat starts for example: then the page says so
        Connector connector = null;
        for (Service service : getTomcatInstance().getServer().findServices()) {
            for (Connector candidate : service.findConnectors()) {
                connector = candidate.getPort() == port ? candidate : connector;
            }
        }
        ((AbstractHttp11Protocol<?>) connector.getProtocolHandler()).reloadSslHostConfig("_default_");
        Assert.assertEquals(Boolean.TRUE, shownCertificate(client, 0, "_default_").get("wrongKey"));
        Assert.assertEquals(Boolean.FALSE, shownCertificate(client, 1, "shop.tls.test").get("wrongKey"));

        copy(renewed[1], used[1]);
        request(client, "POST", MANAGER2 + "/api/ssl/reload", token, "{}", 200);
        Assert.assertEquals(serialIn(second), servedSerial(port));

        // A certificate that is in its last days
        request(client, "GET", MANAGER2 + "/api/status/history", token, null, 200);
        Assert.assertEquals(List.of(), getList(parseObject(client.getResponseBody()), "problems"));
        File old = createKeystore(new File(getTemporaryDirectory(), "tls-read-old"), 27);
        File[] oldFiles = pemOf(old);
        copy(oldFiles[0], shopFiles[0]);
        copy(oldFiles[1], shopFiles[1]);
        request(client, "POST", MANAGER2 + "/api/ssl/reload", token, "{\"tlsHostName\":\"shop.tls.test\"}", 200);
        request(client, "GET", MANAGER2 + "/api/status/history", token, null, 200);
        List<Object> problems = getList(parseObject(client.getResponseBody()), "problems");
        Assert.assertEquals(client.getResponseBody(), 1, problems.size());
        Map<String, Object> problem = asMap(problems.get(0));
        Assert.assertEquals("certificate", problem.get("type"));
        Assert.assertEquals("localhost", problem.get("name"));
        Assert.assertEquals("ENDS_SOON", problem.get("validity"));
        Assert.assertEquals(certificateIn(old).getNotAfter().getTime(), getInt(problem.get("ts")).longValue());
        Assert.assertEquals(1, getList(problem, "connectors").size());

        client.disconnect();
    }


    /*
     * The certificate of a TLS host name of the only connector that uses TLS, as Diagnostics shows it.
     */
    private Map<String, Object> shownCertificate(SimpleHttpClient client, int index, String hostName) throws Exception {
        request(client, "GET", MANAGER2 + "/api/ssl/certs", null, null, 200);
        List<Object> connectors = getList(parseObject(client.getResponseBody()), "connectors");
        Assert.assertEquals(client.getResponseBody(), 1, connectors.size());
        Map<String, Object> host = asMap(getList(asMap(connectors.get(0)), "hosts").get(index));
        Assert.assertEquals(hostName, host.get("name"));
        return asMap(getList(host, "certificates").get(0));
    }


    private String shownSerial(SimpleHttpClient client, int index, String hostName) throws Exception {
        return String.valueOf(asMap(getList(shownCertificate(client, index, hostName), "chain").get(0)).get("serial"));
    }


    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return (Map<String, Object>) value;
    }


    private static void copy(File from, File to) throws Exception {
        Files.copy(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }


    /*
     * The certificate and the key of a keystore of the tests, each in a file of its own.
     */
    private File[] pemOf(File keystore) throws Exception {
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream in = new FileInputStream(keystore)) {
            store.load(in, "changeit".toCharArray());
        }
        File certificate = new File(keystore.getParentFile(), "certificate.pem");
        File key = new File(keystore.getParentFile(), "key.pem");
        writePem(certificate, "CERTIFICATE", store.getCertificate("tomcat").getEncoded());
        writePem(key, "PRIVATE KEY", store.getKey("tomcat", "changeit".toCharArray()).getEncoded());
        return new File[] { certificate, key };
    }


    private void writePem(File file, String type, byte[] content) throws Exception {
        Files.writeString(file.toPath(), "-----BEGIN " + type + "-----\n" +
                Base64.getMimeEncoder(64, new byte[] { '\n' }).encodeToString(content) + "\n-----END " + type +
                "-----\n");
        addDeleteOnTearDown(file);
    }
}
