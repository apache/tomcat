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
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import jakarta.servlet.SessionTrackingMode;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Container;
import org.apache.catalina.Context;
import org.apache.catalina.Host;
import org.apache.catalina.Valve;
import org.apache.catalina.connector.Connector;
import org.apache.catalina.core.StandardHost;
import org.apache.catalina.servlets.DefaultServlet;
import org.apache.catalina.startup.SimpleHttpClient;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.valves.AccessLogValve;
import org.apache.catalina.valves.RemoteCIDRValve;
import org.apache.catalina.valves.RemoteHostValve;
import org.apache.tomcat.util.net.SSLHostConfig;
import org.apache.tomcat.util.net.SSLHostConfig.CertificateVerification;

/**
 * Attribute changes that are refused, and the address filter valves, through the manager2 configuration API: a change
 * that is refused changes nothing, and a filter on the way to this web application keeps letting in the address the
 * request comes from. And what the log says about a change.
 */
public class TestManager2ConfigAttributes extends Manager2ConfigTestBase {

    private static final String CIDR_VALVE = "org.apache.catalina.valves.RemoteCIDRValve";

    // Both loopback networks: the tests connect to localhost, over IPv4 or IPv6.
    private static final String LOOPBACK = "127.0.0.0/8,::1/128";


    /*
     * A setter may change its component before it notices that the value is not valid. The filter that takes networks
     * empties its list first and then remembers the failure, so that it denies everyone and does not start again; the
     * filter that takes a pattern keeps the pattern and remembers the failure. A refused value must reach neither.
     */
    @Test
    public void testRefusedValueLeavesAnAddressFilterAsItWas() throws Exception {
        setup();

        Context filtered = getTomcatInstance().addContext("/filtered", null);
        RemoteCIDRValve byNetwork = new RemoteCIDRValve();
        byNetwork.setAllow(LOOPBACK);
        filtered.getPipeline().addValve(byNetwork);
        RemoteHostValve byPattern = new RemoteHostValve();
        byPattern.setAllow("localhost|127[.]0[.]0[.]1");
        filtered.getPipeline().addValve(byPattern);
        String networks = byNetwork.getAllow();
        String pattern = byPattern.getAllow();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        Map<String, Object> engine = firstChildOfType(firstChildOfType(fetchTree(client), "service"), "engine");
        String contextId = findChild(engine, "host", "localhost").get("id") + "/context/+filtered";
        Map<String, Object> contextNode = fetchNode(client, contextId);
        String byNetworkId = (String) findChild(contextNode, "valve", "RemoteCIDRValve").get("id");
        String byPatternId = (String) findChild(contextNode, "valve", "RemoteHostValve").get("id");

        // One network of the list has a mask that does not exist.
        setAttribute(client, token, byNetworkId, "allow", "127.0.0.0/8,10.0.0.0/33", 400);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"SET_FAILED\""));
        Assert.assertEquals(networks, byNetwork.getAllow());
        Assert.assertTrue(byNetwork.isAllowValid());
        Assert.assertTrue(byNetwork.isAllowed("127.0.0.1"));

        setAttribute(client, token, byNetworkId, "deny", "10.0.0.0/33", 400);
        Assert.assertEquals("", byNetwork.getDeny());
        Assert.assertTrue(byNetwork.isDenyValid());
        Assert.assertTrue(byNetwork.isAllowed("127.0.0.1"));

        // A pattern that does not compile.
        setAttribute(client, token, byPatternId, "allow", "(", 400);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"SET_FAILED\""));
        Assert.assertEquals(pattern, byPattern.getAllow());
        Assert.assertTrue(byPattern.isAllowValid());
        Assert.assertTrue(byPattern.isAllowed("localhost"));

        // A valid value is taken, as before.
        setAttribute(client, token, byNetworkId, "allow", "127.0.0.0/8", 200);
        Assert.assertEquals("127.0.0.0/8", byNetwork.getAllow());
        setAttribute(client, token, byPatternId, "allow", "localhost", 200);
        Assert.assertEquals("localhost", byPattern.getAllow());

        client.disconnect();
    }


    /*
     * The same for a component that is not a valve. An executor takes a new maximum number of threads and then hands
     * it to its running pool, which refuses a maximum below its minimum: the executor would report a limit that the
     * pool does not have, and the next save would write it.
     */
    @Test
    public void testRefusedValueIsPutBack() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String serviceId = (String) firstChildOfType(fetchTree(client), "service").get("id");
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + serviceId + "\",\"type\":\"executor\",\"name\":\"attributes\"}", 200);
        String executorId = serviceId + "/executor/attributes";
        try {
            Map<String, Object> executor = fetchNode(client, executorId);
            Object maxThreads = findProperty(executor, "maxThreads").get("value");
            Object minSpareThreads = findProperty(executor, "minSpareThreads").get("value");
            Assert.assertTrue(((Number) minSpareThreads).intValue() > 1);

            setAttribute(client, token, executorId, "maxThreads", "1", 400);
            Assert.assertTrue(client.getResponseBody().contains("\"error\":\"SET_FAILED\""));
            Assert.assertEquals(maxThreads, findProperty(fetchNode(client, executorId), "maxThreads").get("value"));

            // A maximum the pool accepts is taken, as before.
            setAttribute(client, token, executorId, "maxThreads", "50", 200);
            Assert.assertEquals(50,
                    ((Number) findProperty(fetchNode(client, executorId), "maxThreads").get("value")).intValue());
        } finally {
            request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                    "{\"id\":\"" + executorId + "\",\"confirm\":\"attributes\"}", 200);
        }

        client.disconnect();
    }


    /*
     * And for the attributes of the components that are listed by hand, as those of TLS are. The setting that says
     * whether a client is asked for a certificate takes a value it does not know as "required", the strictest one,
     * and then refuses the value: after a typo every new TLS connection to that host had to present a certificate,
     * while the answer said that the value was not accepted.
     */
    @Test
    public void testRefusedCertificateVerificationIsPutBack() throws Exception {
        setup();
        // Given to the protocol handler of the connector of the test, which keeps it and goes on without TLS (the
        // connector itself would switch TLS on for a configuration that is added to it).
        SSLHostConfig sslHostConfig = new SSLHostConfig();
        getTomcatInstance().getConnector().getProtocolHandler().addSslHostConfig(sslHostConfig);
        Assert.assertEquals(CertificateVerification.NONE, sslHostConfig.getCertificateVerification());

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String serviceId = (String) firstChildOfType(fetchTree(client), "service").get("id");
        String sslHostConfigId = serviceId + "/connector/0/sslHostConfig/_default_";
        Assert.assertEquals("NONE",
                findProperty(fetchNode(client, sslHostConfigId), "certificateVerification").get("value"));

        setAttribute(client, token, sslHostConfigId, "certificateVerification", "optionnal", 400);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"SET_FAILED\""));
        Assert.assertEquals(CertificateVerification.NONE, sslHostConfig.getCertificateVerification());

        // A mode that exists is taken, as before, and it stays when the next value is refused.
        setAttribute(client, token, sslHostConfigId, "certificateVerification", "optional", 200);
        Assert.assertEquals(CertificateVerification.OPTIONAL, sslHostConfig.getCertificateVerification());
        setAttribute(client, token, sslHostConfigId, "certificateVerification", "sometimes", 400);
        Assert.assertEquals(CertificateVerification.OPTIONAL, sslHostConfig.getCertificateVerification());
        Assert.assertEquals("OPTIONAL",
                findProperty(fetchNode(client, sslHostConfigId), "certificateVerification").get("value"));

        client.disconnect();
    }


    /*
     * An engine, a host, an application and a servlet are known by the name they had when they were added: the
     * parent keeps its children by that name, and so do the mapper and JMX. A new name was answered as set, and from
     * then on the tree showed a component that nothing found under the name it showed: every request for it, and
     * for what is below it, answered 404. The same for the path of an application.
     */
    @Test
    public void testNameOfAContainerCannotBeChanged() throws Exception {
        setup();
        Tomcat tomcat = getTomcatInstance();
        Host host = tomcat.getHost();
        Context app = tomcat.addContext("/renameme", null);
        Tomcat.addServlet(app, "plain", new DefaultServlet());
        StandardHost other = new StandardHost();
        other.setName("other.rename.test");
        tomcat.getEngine().addChild(other);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String hostId = hostIdOf(selfContextId(fetchTree(client)));
        String engineId = hostId.substring(0, hostId.lastIndexOf("/host/"));
        String appId = hostId + "/context/+renameme";
        String[][] names = { { engineId, "name", tomcat.getEngine().getName() }, { hostId, "name", host.getName() },
                { appId, "name", "/renameme" }, { appId, "path", "/renameme" },
                { appId + "/wrapper/plain", "name", "plain" } };
        for (String[] name : names) {
            Map<String, Object> property = findProperty(fetchNode(client, name[0]), name[1]);
            if (property != null) {
                Assert.assertEquals(name[0], Boolean.FALSE, property.get("writable"));
            }
            request(client, "POST", MANAGER2 + "/api/config/attribute", token, "{\"id\":\"" + name[0] +
                    "\",\"name\":\"" + name[1] + "\",\"value\":\"renamed\",\"confirm\":\"" + name[2] + "\"}", 400);
            Assert.assertEquals(name[0], "READ_ONLY", parseObject(client.getResponseBody()).get("error"));
        }
        Assert.assertSame(host, tomcat.getEngine().findChild(host.getName()));
        Assert.assertSame(app, host.findChild("/renameme"));
        Assert.assertEquals("/renameme", app.getPath());
        Assert.assertNotNull(app.findChild("plain"));
        // Everything is still found where the tree shows it.
        fetchNode(client, appId + "/wrapper/plain");

        // The host that takes the requests for unknown names is a setting that works: it is changed, with the
        // name of the engine typed to confirm.
        request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                "{\"id\":\"" + engineId + "\",\"name\":\"defaultHost\",\"value\":\"other.rename.test\"}", 400);
        Assert.assertEquals("CONFIRM_REQUIRED", parseObject(client.getResponseBody()).get("error"));
        request(client, "POST", MANAGER2 + "/api/config/attribute", token, "{\"id\":\"" + engineId +
                "\",\"name\":\"defaultHost\",\"value\":\"other.rename.test\",\"confirm\":\"" +
                tomcat.getEngine().getName() + "\"}", 200);
        Assert.assertEquals("other.rename.test", tomcat.getEngine().getDefaultHost());
        request(client, "POST", MANAGER2 + "/api/config/attribute", token, "{\"id\":\"" + engineId +
                "\",\"name\":\"defaultHost\",\"value\":\"" + host.getName() + "\",\"confirm\":\"" +
                tomcat.getEngine().getName() + "\"}", 200);

        client.disconnect();
    }


    /*
     * A connector opens its port when Tomcat starts and keeps it: a restart of the connector does not open another
     * one. A new port was answered as set and the tree showed the connector under it, while the connector went on
     * listening on the old one.
     */
    @Test
    public void testPortOfAListeningConnector() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String serviceId = (String) firstChildOfType(fetchTree(client), "service").get("id");
        int port = freePort();
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + serviceId + "\",\"type\":\"connector\",\"port\":" + port + "}", 200);
        String connectorId = serviceId + "/connector/1";
        String label = "HTTP/1.1 (port " + port + ")";
        try {
            int wanted = freePort();
            setAttribute(client, token, connectorId, "port", String.valueOf(wanted), 200);
            // The answer says what has to be done for the new port to be used.
            String message = String.valueOf(parseObject(client.getResponseBody()).get("message"));
            Assert.assertTrue(message, message.contains("To use [port]") && message.contains("restart Tomcat"));

            // The setting is the new port; the connector is shown, and found, where it listens.
            Map<String, Object> node = fetchNode(client, connectorId);
            Assert.assertEquals(label, node.get("name"));
            Assert.assertEquals(wanted, ((Number) findProperty(node, "port").get("value")).intValue());
            Assert.assertEquals(port, ((Number) findProperty(node, "localPort").get("value")).intValue());
            Assert.assertTrue(listens(port));
            Assert.assertFalse(listens(wanted));

            // A restart of the connector changes nothing about that.
            request(client, "POST", MANAGER2 + "/api/config/lifecycle", token,
                    "{\"id\":\"" + connectorId + "\",\"op\":\"restart\"}", 200);
            Assert.assertEquals(label, fetchNode(client, connectorId).get("name"));
            Assert.assertTrue(listens(port));
            Assert.assertFalse(listens(wanted));

            // Another setting is answered as before.
            setAttribute(client, token, connectorId, "maxThreads", "50", 200);
            Assert.assertFalse(client.getResponseBody().contains("To use"));
        } finally {
            request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                    "{\"id\":\"" + connectorId + "\",\"confirm\":\"" + label + "\"}", 200);
        }

        client.disconnect();
    }


    /*
     * Tomcat reads some settings only when something starts. The answer said that they were updated, and the setting
     * showed the new value, while the old one stayed in use. Both say now what has to be restarted, and that is
     * enough.
     */
    @Test
    public void testSettingsThatAreReadAtAStart() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String serviceId = (String) firstChildOfType(fetchTree(client), "service").get("id");
        int port = freePort();
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + serviceId + "\",\"type\":\"connector\",\"port\":" + port + "}", 200);
        String connectorId = serviceId + "/connector/1";
        String label = "HTTP/1.1 (port " + port + ")";
        try {
            Map<String, Object> node = fetchNode(client, connectorId);
            Assert.assertEquals("tomcat", findProperty(node, "acceptCount").get("usedAfter"));
            Assert.assertEquals("component", findProperty(node, "threadPriority").get("usedAfter"));
            Assert.assertNull(findProperty(node, "maxThreads").get("usedAfter"));
            // One that cannot be changed on its own needs no note, although it is read when the port is opened.
            Assert.assertEquals(Boolean.FALSE, findProperty(node, "portOffset").get("writable"));
            Assert.assertNull(findProperty(node, "portOffset").get("usedAfter"));

            // Each kind of restart is named with its own settings, and the others are not named.
            Map<String, Object> answer = setAttributes(client, token, connectorId,
                    "\"acceptCount\":\"77\",\"threadPriority\":\"3\",\"maxSwallowSize\":\"4096\"," +
                            "\"maxThreads\":\"50\"", 200);
            Assert.assertEquals("[4] settings of [" + label + "] have been updated. " +
                    "To use [acceptCount, maxSwallowSize], choose Keep after restart, then restart Tomcat. " +
                    "To use [threadPriority], restart this component.", answer.get("message"));

            // What the answer says is what happens.
            Assert.assertEquals(Set.of(Integer.valueOf(Thread.NORM_PRIORITY)), prioritiesOfThreads(port));
            request(client, "POST", MANAGER2 + "/api/config/lifecycle", token,
                    "{\"id\":\"" + connectorId + "\",\"op\":\"restart\"}", 200);
            Assert.assertEquals(Set.of(Integer.valueOf(3)), prioritiesOfThreads(port));

            // A connector that is stopped takes the priority when it is started. Its port is open all the same.
            request(client, "POST", MANAGER2 + "/api/config/lifecycle", token,
                    "{\"id\":\"" + connectorId + "\",\"op\":\"stop\"}", 200);
            answer = setAttributes(client, token, connectorId, "\"threadPriority\":\"4\"", 200);
            Assert.assertFalse(client.getResponseBody(), String.valueOf(answer.get("message")).contains("To use"));
            answer = setAttributes(client, token, connectorId, "\"acceptCount\":\"78\"", 200);
            Assert.assertTrue(client.getResponseBody(),
                    String.valueOf(answer.get("message")).contains("restart Tomcat"));
        } finally {
            request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                    "{\"id\":\"" + connectorId + "\",\"confirm\":\"" + label + "\"}", 200);
        }

        // A setting of an application, and one of a part of it, whose settings the page has from a list of its own
        Context context = getTomcatInstance().addContext("/restarted", null);
        String contextId = hostIdOf(selfContextId(fetchTree(client))) + "/context/+restarted";
        Assert.assertEquals("application", findProperty(fetchNode(client, contextId), "cookies").get("usedAfter"));
        Map<String, Object> answer = setAttributes(client, token, contextId, "\"cookies\":false", 200);
        Assert.assertTrue(client.getResponseBody(),
                String.valueOf(answer.get("message")).endsWith("To use [cookies], restart the application."));
        Assert.assertTrue(cookiesAreUsed(context));
        request(client, "POST", MANAGER2 + "/api/config/lifecycle", token,
                "{\"id\":\"" + contextId + "\",\"op\":\"restart\"}", 200);
        Assert.assertFalse(cookiesAreUsed(context));
        String loaderId = (String) firstChildOfType(fetchNode(client, contextId), "loader").get("id");
        setAttribute(client, token, loaderId, "delegate", "true", 200);
        Assert.assertTrue(client.getResponseBody(),
                client.getResponseBody().contains("To use [delegate], restart the application."));

        client.disconnect();
    }


    private static Set<Integer> prioritiesOfThreads(int port) {
        Set<Integer> priorities = new HashSet<>();
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            if (thread.getName().contains("-" + port + "-exec-")) {
                priorities.add(Integer.valueOf(thread.getPriority()));
            }
        }
        return priorities;
    }


    private static boolean cookiesAreUsed(Context context) {
        return context.getServletContext().getEffectiveSessionTrackingModes().contains(SessionTrackingMode.COOKIE);
    }


    private static boolean listens(int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 2000);
            return true;
        } catch (IOException e) {
            return false;
        }
    }


    /*
     * This web application ships with an address filter that lets in the local addresses, and with the advice to adjust
     * it for remote administration. A change that would make the filter deny the address the request comes from is the
     * administrator shutting the door on himself: every later request is denied, also the one that would correct the
     * list.
     */
    @Test
    public void testOwnAddressFilterKeepsLettingTheCallerIn() throws Exception {
        setup();

        RemoteCIDRValve own = addressFilterOf(getTomcatInstance().getHost().findChild(MANAGER2));
        Assert.assertNotNull("Expected the address filter of META-INF/context.xml", own);
        String networks = own.getAllow();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        Map<String, Object> tree = fetchTree(client);
        String ownId = (String) findChild(findChildById(tree, selfContextId(tree)), "valve", "RemoteCIDRValve")
                .get("id");

        // A list of allowed networks that leaves out the caller.
        setAttribute(client, token, ownId, "allow", "10.0.0.0/8", 403);
        Map<String, Object> answer = parseObject(client.getResponseBody());
        Assert.assertEquals("SELF_LOCKOUT", answer.get("error"));
        Assert.assertNotNull("Expected a message with the refusal", answer.get("message"));
        Assert.assertEquals(networks, own.getAllow());

        // A list of denied networks that names the caller.
        setAttribute(client, token, ownId, "deny", LOOPBACK, 403);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"SELF_LOCKOUT\""));
        Assert.assertEquals("", own.getDeny());

        // The caller is still let in, and a list that keeps his address is taken.
        fetchTree(client);
        setAttribute(client, token, ownId, "allow", LOOPBACK + ",10.0.0.0/8", 200);
        Assert.assertTrue(own.isAllowed("10.1.2.3"));
        Assert.assertTrue(own.isAllowed("127.0.0.1"));
        fetchTree(client);

        client.disconnect();
    }


    /*
     * An address filter denies every request that it is not told to allow, from the moment it is added. Added on the
     * way to this web application, it would deny the request that sets its list, and the one that removes it. The
     * settings therefore come with the request that adds it, and are applied before the valve sees a request.
     */
    @Test
    public void testAddressFilterOnOwnPathIsAddedWithItsSettings() throws Exception {
        setup();

        Host host = getTomcatInstance().getHost();
        Container own = host.findChild(MANAGER2);
        Assert.assertNull(addressFilterOf(host));
        int hostValves = host.getPipeline().getValves().length;
        int ownValves = own.getPipeline().getValves().length;

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String ownId = selfContextId(fetchTree(client));
        String hostId = hostIdOf(ownId);

        // Without settings it would deny everyone: refused on the host and on the application itself.
        for (String parentId : new String[] { hostId, ownId }) {
            addFilter(client, token, parentId, null, 403);
            Map<String, Object> answer = parseObject(client.getResponseBody());
            Assert.assertEquals("SELF_LOCKOUT", answer.get("error"));
            Assert.assertNotNull("Expected a message with the refusal", answer.get("message"));
        }
        // With settings that leave out the caller: refused as well.
        addFilter(client, token, hostId, "{\"allow\":\"10.0.0.0/8\"}", 403);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"SELF_LOCKOUT\""));
        // With a value the valve refuses, or a setting it does not have.
        addFilter(client, token, hostId, "{\"allow\":\"10.0.0.0/33\"}", 400);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"SET_FAILED\""));
        addFilter(client, token, hostId, "{\"noSuchSetting\":\"1\"}", 404);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"ATTRIBUTE_NOT_FOUND\""));
        addFilter(client, token, hostId, "\"allow\"", 400);

        // Nothing was added, and the caller is still let in.
        Assert.assertEquals(hostValves, host.getPipeline().getValves().length);
        Assert.assertEquals(ownValves, own.getPipeline().getValves().length);
        fetchTree(client);

        // With settings that let the caller in, the filter is added as it was asked for.
        addFilter(client, token, hostId, "{\"allow\":\"" + LOOPBACK + ",10.0.0.0/8\",\"denyStatus\":404}", 200);
        RemoteCIDRValve added = addressFilterOf(host);
        Assert.assertNotNull(added);
        Assert.assertTrue(added.getState().isAvailable());
        Assert.assertTrue(added.isAllowed("10.1.2.3"));
        Assert.assertFalse(added.isAllowed("192.168.1.1"));
        Assert.assertEquals(404, added.getDenyStatus());
        Map<String, Object> hostNode = fetchNode(client, hostId);
        request(client, "DELETE", MANAGER2 + "/api/config/child", token, "{\"id\":\"" +
                findChild(hostNode, "valve", "RemoteCIDRValve").get("id") + "\",\"confirm\":\"RemoteCIDRValve\"}",
                200);
        Assert.assertNull(addressFilterOf(host));

        // Somewhere that does not lead to this web application the filter is added without settings, as before: it
        // denies the requests to that application until it is told what to allow.
        Context elsewhere = getTomcatInstance().addContext("/elsewhere", null);
        addFilter(client, token, hostId + "/context/+elsewhere", null, 200);
        RemoteCIDRValve unconfigured = addressFilterOf(elsewhere);
        Assert.assertNotNull(unconfigured);
        Assert.assertFalse(unconfigured.isAllowed("127.0.0.1"));
        fetchTree(client);

        client.disconnect();
    }


    /*
     * Every attribute change is written to the log of this web application, which more people read than may sign in
     * here. A value that is text may be a secret (the password of a keystore or of a database, a shared key), and
     * nothing tells a secret from other text, so the log names the attribute and leaves the value out. A number or a
     * switch cannot hold a secret and is logged with its value.
     */
    @Test
    public void testTextValuesAreNotLogged() throws Exception {
        setup();

        List<String> lines = new CopyOnWriteArrayList<>();
        Handler handler = new Handler() {

            @Override
            public void publish(LogRecord record) {
                lines.add(String.valueOf(record.getMessage()));
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        // A servlet writes with log() to the logger of its web application. The log manager of Tomcat keeps the
        // loggers of each web application apart, by class loader, so the logger is asked for as the web application
        // would ask for it.
        Tomcat tomcat = getTomcatInstance();
        Context own = (Context) tomcat.getHost().findChild(MANAGER2);
        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        Logger logger;
        thread.setContextClassLoader(own.getLoader().getClassLoader());
        try {
            logger = Logger.getLogger(own.getLogName());
        } finally {
            thread.setContextClassLoader(original);
        }
        logger.addHandler(handler);
        try {
            SimpleHttpClient client = new TestClient();
            client.setPort(getPort());
            client.connect();
            String token = loginAndGetToken(client, "manager1");

            Map<String, Object> tree = fetchTree(client);
            String serviceId = (String) firstChildOfType(tree, "service").get("id");
            String namingId = selfContextId(tree) + "/namingResources/0";
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + serviceId + "\",\"type\":\"executor\",\"name\":\"logged\"}", 200);
            request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + namingId +
                    "\",\"type\":\"environment\",\"name\":\"logged\",\"jndiType\":\"java.lang.String\"," +
                    "\"value\":\"s3cr3t-zero\"}", 200);

            // Text, on a component that is described by Tomcat and on one that this web application describes.
            setAttribute(client, token, serviceId + "/executor/logged", "namePrefix", "s3cr3t-one-", 200);
            setAttribute(client, token, namingId + "/environment/logged", "value", "s3cr3t-two", 200);
            // A number and a switch.
            setAttribute(client, token, serviceId + "/executor/logged", "maxThreads", "77", 200);
            setAttribute(client, token, serviceId + "/executor/logged", "daemon", "false", 200);

            client.disconnect();
        } finally {
            logger.removeHandler(handler);
        }

        String log = String.join("\n", lines);
        Assert.assertTrue(log, log.contains("[namePrefix]"));
        Assert.assertTrue(log, log.contains("[value]"));
        Assert.assertTrue(log, log.contains("[maxThreads]") && log.contains("[77]"));
        Assert.assertTrue(log, log.contains("[daemon]") && log.contains("[false]"));
        Assert.assertFalse(log, log.contains("s3cr3t"));
    }


    /*
     * A component that does not take a value does not always say so. A connector keeps the length of its queue when
     * it is given zero, and the generator of session ids keeps the length of its ids when it is given one, with a
     * line in the log. The answer was "updated" both times, and the value on the page was the old one.
     */
    @Test
    public void testValueThatIsNotTakenIsNotReportedAsSet() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        Map<String, Object> tree = fetchTree(client);
        String serviceId = (String) firstChildOfType(tree, "service").get("id");
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + serviceId + "\",\"type\":\"connector\",\"port\":" + freePort() + "}", 200);
        String connectorId = serviceId + "/connector/1";
        Connector connector = getTomcatInstance().getService().findConnectors()[1];
        String queue = String.valueOf(connector.getProperty("acceptCount"));

        setAttribute(client, token, connectorId, "acceptCount", "0", 400);
        Assert.assertEquals(client.getResponseBody(), "VALUE_NOT_TAKEN",
                parseObject(client.getResponseBody()).get("error"));
        Assert.assertEquals(queue, String.valueOf(connector.getProperty("acceptCount")));
        // The value it has, and another one, are taken
        setAttribute(client, token, connectorId, "acceptCount", queue, 200);
        setAttribute(client, token, connectorId, "acceptCount", "50", 200);
        Assert.assertEquals("50", String.valueOf(connector.getProperty("acceptCount")));

        String generatorId = selfContextId(tree) + "/manager/0/sessionIdGenerator/0";
        Object length = findProperty(fetchNode(client, generatorId), "sessionIdLength").get("value");
        setAttribute(client, token, generatorId, "sessionIdLength", "1", 400);
        Assert.assertEquals(client.getResponseBody(), "VALUE_NOT_TAKEN",
                parseObject(client.getResponseBody()).get("error"));
        Assert.assertEquals(length, findProperty(fetchNode(client, generatorId), "sessionIdLength").get("value"));
        setAttribute(client, token, generatorId, "sessionIdLength", "20", 200);
        setAttribute(client, token, generatorId, "sessionIdLength", String.valueOf(length), 200);

        client.disconnect();
    }


    /*
     * A connector hands most of its settings on to its protocol handler: it has no method of its own for the number of
     * threads, the timeouts or the queue of waiting connections. Tomcat reads and writes them by name, and so must
     * this API. Asked for methods of the connector, it showed these settings empty and could not change them.
     */
    @Test
    public void testConnectorSettingsOfItsProtocolHandler() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        Map<String, Object> tree = fetchTree(client);
        String serviceId = (String) firstChildOfType(tree, "service").get("id");
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + serviceId + "\",\"type\":\"connector\",\"port\":" + freePort() + "}", 200);
        String connectorId = serviceId + "/connector/1";
        Connector connector = getTomcatInstance().getService().findConnectors()[1];

        Map<String, Object> node = fetchNode(client, connectorId);
        for (String name : new String[] { "maxThreads", "minSpareThreads", "acceptCount", "connectionTimeout",
                "keepAliveTimeout", "maxKeepAliveRequests", "processorCache", "tcpNoDelay" }) {
            Map<String, Object> property = findProperty(node, name);
            Assert.assertNotNull("Expected the setting " + name, property);
            Assert.assertEquals("Unexpected value of " + name, String.valueOf(connector.getProperty(name)),
                    String.valueOf(property.get("value")));
            Assert.assertEquals("Expected " + name + " to be editable", Boolean.TRUE, property.get("writable"));
        }
        // What only another protocol has is not a setting of this connector.
        Assert.assertNull(findProperty(node, "packetSize"));
        Assert.assertNull(findProperty(node, "secretRequired"));

        // A number and a switch are changed, and read back.
        setAttribute(client, token, connectorId, "maxThreads", "123", 200);
        Assert.assertEquals("123", String.valueOf(connector.getProperty("maxThreads")));
        setAttribute(client, token, connectorId, "tcpNoDelay", "false", 200);
        Assert.assertEquals("false", String.valueOf(connector.getProperty("tcpNoDelay")));
        node = fetchNode(client, connectorId);
        Assert.assertEquals(123, ((Number) findProperty(node, "maxThreads").get("value")).intValue());
        Assert.assertEquals(Boolean.FALSE, findProperty(node, "tcpNoDelay").get("value"));

        // A value that is not a number is refused, and the setting stays.
        setAttribute(client, token, connectorId, "maxThreads", "many", 400);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"INVALID_VALUE\""));
        Assert.assertEquals("123", String.valueOf(connector.getProperty("maxThreads")));

        // Elsewhere, what a component has no method to set is shown as it is: not editable. A change is refused
        // as for any other read-only attribute, not answered with a server error.
        String hostId = hostIdOf(selfContextId(tree));
        Assert.assertEquals(Boolean.FALSE, findProperty(fetchNode(client, hostId), "aliases").get("writable"));
        setAttribute(client, token, hostId, "aliases", "www.example.org", 400);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"READ_ONLY\""));

        client.disconnect();
    }


    private void setAttribute(SimpleHttpClient client, String token, String id, String name, String value,
            int expectedStatus) throws Exception {
        request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                "{\"id\":\"" + id + "\",\"name\":\"" + name + "\",\"value\":\"" + value + "\"}", expectedStatus);
    }


    private void addFilter(SimpleHttpClient client, String token, String parentId, String attributes,
            int expectedStatus) throws Exception {
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + parentId + "\",\"type\":\"valve\",\"className\":\"" + CIDR_VALVE + "\"" +
                        (attributes == null ? "" : ",\"attributes\":" + attributes) + "}",
                expectedStatus);
    }


    private static RemoteCIDRValve addressFilterOf(Container container) {
        for (Valve valve : container.getPipeline().getValves()) {
            if (valve instanceof RemoteCIDRValve filter) {
                return filter;
            }
        }
        return null;
    }


    /*
     * What a value of a request becomes. Nothing (null) for a text was the text "null": a request to take a value
     * away put those four letters in its place. Anything that was not "true" was false for a switch, a slip of the
     * pen included, with the answer of a success.
     */
    @Test
    public void testNothingIsNotTheWordNullAndASwitchIsTrueOrFalse() throws Exception {
        setup();
        Tomcat tomcat = getTomcatInstance();
        Context app = tomcat.addContext("/values", null);
        Tomcat.addServlet(app, "plain", new DefaultServlet());
        app.setDisplayName("A name");
        app.setReloadable(true);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        String appId = hostIdOf(selfContextId(fetchTree(client))) + "/context/+values";
        String start = "{\"id\":\"" + appId + "\",\"name\":\"";

        request(client, "POST", MANAGER2 + "/api/config/attribute", token, start + "displayName\",\"value\":null}",
                200);
        Assert.assertNull(app.getDisplayName());

        for (String value : new String[] { "\"yes\"", "\"flase\"", "1", "null", "\"\"" }) {
            request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                    start + "reloadable\",\"value\":" + value + "}", 400);
            Assert.assertEquals(value, "INVALID_VALUE", parseObject(client.getResponseBody()).get("error"));
            Assert.assertTrue(value, app.getReloadable());
        }
        request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                start + "reloadable\",\"value\":\"FALSE\"}", 200);
        Assert.assertFalse(app.getReloadable());
        request(client, "POST", MANAGER2 + "/api/config/attribute", token, start + "reloadable\",\"value\":true}",
                200);
        Assert.assertTrue(app.getReloadable());

        client.disconnect();
    }


    /*
     * The page sends whatever was changed in a component with one request. What the server refuses is named with its
     * reason and stays as it was, and the others are changed all the same.
     */
    @Test
    public void testSeveralSettingsAtOnce() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        Map<String, Object> tree = fetchTree(client);
        String serviceId = (String) firstChildOfType(tree, "service").get("id");
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + serviceId + "\",\"type\":\"connector\",\"port\":" + freePort() + "}", 200);
        String connectorId = serviceId + "/connector/1";
        Connector connector = getTomcatInstance().getService().findConnectors()[1];

        Map<String, Object> answer = setAttributes(client, token, connectorId,
                "\"maxThreads\":\"123\",\"tcpNoDelay\":false,\"URIEncoding\":\"ISO-8859-1\"", 200);
        Assert.assertEquals(Boolean.TRUE, answer.get("ok"));
        Assert.assertEquals(List.of("maxThreads", "tcpNoDelay", "URIEncoding"), getList(answer, "changed"));
        Assert.assertEquals(connectorId, answer.get("id"));
        Assert.assertTrue(client.getResponseBody(), String.valueOf(answer.get("message")).startsWith("[3] "));
        Assert.assertEquals("123", String.valueOf(connector.getProperty("maxThreads")));
        Assert.assertEquals("false", String.valueOf(connector.getProperty("tcpNoDelay")));
        Assert.assertEquals("ISO-8859-1", connector.getURIEncoding());

        // One is no number, one cannot be changed and one does not exist: the fourth is changed.
        answer = setAttributes(client, token, connectorId,
                "\"maxThreads\":\"many\",\"localPort\":\"1\",\"noSuchSetting\":\"1\",\"redirectPort\":\"9443\"", 200);
        Assert.assertEquals(Boolean.FALSE, answer.get("ok"));
        Assert.assertEquals(List.of("redirectPort"), getList(answer, "changed"));
        Assert.assertEquals(Set.of("maxThreads", "localPort", "noSuchSetting"), getMap(answer, "errors").keySet());
        Assert.assertTrue(client.getResponseBody(), String.valueOf(answer.get("message")).startsWith("[1] of [4] "));
        Assert.assertEquals("123", String.valueOf(connector.getProperty("maxThreads")));
        Assert.assertEquals(9443, connector.getRedirectPort());

        // Nothing was changed: that is an error, and it has the reasons as well.
        answer = setAttributes(client, token, connectorId, "\"maxThreads\":\"many\",\"localPort\":\"1\"", 400);
        Assert.assertEquals(Set.of("maxThreads", "localPort"), getMap(answer, "errors").keySet());
        answer = setAttributes(client, token, connectorId, "\"maxThreads\":\"many\"", 400);
        Assert.assertEquals("INVALID_VALUE", answer.get("error"));
        Assert.assertEquals("Enter a whole number.", getMap(answer, "errors").get("maxThreads"));
        Assert.assertEquals("maxThreads: Enter a whole number.", answer.get("message"));
        answer = setAttributes(client, token, connectorId, "\"maxThreads\":\"99999999999\"", 400);
        Assert.assertEquals("This number is too large.", getMap(answer, "errors").get("maxThreads"));

        // Requests that name no setting, or no component
        answer = setAttributes(client, token, connectorId, "", 400);
        Assert.assertEquals("INVALID_VALUE", answer.get("error"));
        request(client, "POST", MANAGER2 + "/api/config/attributes", token, "{\"id\":\"" + connectorId + "\"}", 400);
        request(client, "POST", MANAGER2 + "/api/config/attributes", token, "{\"values\":{\"port\":1}}", 400);
        setAttributes(client, token, serviceId + "/connector/7", "\"maxThreads\":\"5\"", 404);
        // A component that is not the one the page was shown
        request(client, "POST", MANAGER2 + "/api/config/attributes", token,
                "{\"id\":\"" + connectorId + "\",\"ref\":\"another\",\"values\":{\"maxThreads\":\"5\"}}", 409);
        Assert.assertEquals("STALE_ID", parseObject(client.getResponseBody()).get("error"));
        Assert.assertEquals("123", String.valueOf(connector.getProperty("maxThreads")));

        client.disconnect();
    }


    /*
     * Some settings only fit together: the type and the value of an environment entry. Which of the two has to be
     * changed first depends on the values, and whoever fills in the page does not have to know. The name goes last,
     * since the entry is found by it, and the answer has the id that the entry has from then on.
     */
    @Test
    public void testSettingsThatFitTogetherAndANewName() throws Exception {
        setup(true);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String namingId = selfContextId(fetchTree(client)) + "/namingResources/0";
        request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + namingId +
                "\",\"type\":\"environment\",\"name\":\"limit\",\"jndiType\":\"java.lang.Integer\",\"value\":\"5\"}",
                200);
        String entryId = namingId + "/environment/limit";

        // "hello" is no number, and "Boolean" does not fit to 5
        setAttributes(client, token, entryId, "\"value\":\"hello\",\"type\":\"java.lang.String\"", 200);
        Assert.assertEquals("hello", findProperty(fetchNode(client, entryId), "value").get("value"));
        setAttributes(client, token, entryId, "\"type\":\"java.lang.Integer\",\"value\":\"7\"", 200);
        Assert.assertEquals("java.lang.Integer", findProperty(fetchNode(client, entryId), "type").get("value"));

        // A new name asks for a confirmation, and only the name does.
        Map<String, Object> answer = setAttributes(client, token, entryId, "\"name\":\"most\",\"value\":\"8\"", 200);
        Assert.assertEquals(List.of("value"), getList(answer, "changed"));
        Assert.assertEquals(Set.of("name"), getMap(answer, "errors").keySet());
        Assert.assertEquals(entryId, answer.get("id"));

        request(client, "POST", MANAGER2 + "/api/config/attributes", token, "{\"id\":\"" + entryId +
                "\",\"confirm\":\"limit\",\"values\":" +
                "{\"name\":\"most\",\"value\":\"9\",\"description\":\"The most\"}}", 200);
        answer = parseObject(client.getResponseBody());
        Assert.assertEquals(List.of("value", "description", "name"), getList(answer, "changed"));
        Assert.assertEquals(namingId + "/environment/most", answer.get("id"));
        Map<String, Object> node = fetchNode(client, namingId + "/environment/most");
        Assert.assertEquals("9", findProperty(node, "value").get("value"));
        Assert.assertEquals("The most", findProperty(node, "description").get("value"));

        client.disconnect();
    }


    /*
     * The page says what a setting would be if nobody had set it. A server has its settings from the start-up of
     * Tomcat, and a parameter of a JNDI entry has no value before it is given one.
     */
    @Test
    public void testDefaultsOfTheSettings() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        Map<String, Object> tree = fetchTree(client);
        String connectorId = (String) firstChildOfType(firstChildOfType(tree, "service"), "connector").get("id");
        Connector connector = getTomcatInstance().getConnector();
        Object before = connector.getProperty("maxThreads");
        setAttribute(client, token, connectorId, "maxThreads", "77", 200);
        try {
            Map<String, Object> property = findProperty(fetchNode(client, connectorId), "maxThreads");
            Assert.assertEquals(77, getInt(property.get("value")).intValue());
            Assert.assertEquals(200, getInt(property.get("default")).intValue());
            // What cannot be changed has no default
            Assert.assertFalse(findProperty(fetchNode(client, connectorId), "localPort").containsKey("default"));
            // A connector without an open port says that this is 1, whatever its setting is.
            Assert.assertFalse(
                    findProperty(fetchNode(client, connectorId), "maxKeepAliveRequests").containsKey("default"));
        } finally {
            setAttribute(client, token, connectorId, "maxThreads", String.valueOf(before), 200);
        }
        Map<String, Object> host = fetchNode(client, hostIdOf(selfContextId(tree)));
        Assert.assertEquals("webapps", findProperty(host, "appBase").get("default"));
        // An attribute without a descriptor
        Assert.assertEquals("false", String.valueOf(findProperty(
                fetchNode(client, selfContextId(tree) + "/cookieProcessor/0"), "partitioned").get("default")));
        Assert.assertFalse(findProperty(fetchNode(client, "server"), "port").containsKey("default"));

        client.disconnect();
    }


    /*
     * For how many days the files of an access log are kept is a setting of the valve that its descriptor does not
     * have. The page of the access logs changes it, and adds an access log in one step with all of its settings.
     */
    @Test
    public void testAccessLogWithItsSettings() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        String hostId = hostIdOf(selfContextId(fetchTree(client)));

        File logs = new File(getTemporaryDirectory(), "manager2-access-logs");
        addDeleteOnTearDown(logs);
        String add = "{\"parent\":\"" + hostId + "\",\"type\":\"valve\",\"className\":\"" + AccessLogValve.class.getName() +
                "\",\"attributes\":{\"directory\":\"" + logs.getAbsolutePath().replace('\\', '/') +
                "\",\"prefix\":\"one\",\"suffix\":\".txt\",\"pattern\":\"common\",\"maxDays\":%s}}";
        request(client, "POST", MANAGER2 + "/api/config/child", token, String.format(add, "\"many\""), 400);
        Assert.assertNull("A valve that was refused stays", accessLog());
        request(client, "POST", MANAGER2 + "/api/config/child", token, String.format(add, "30"), 200);
        AccessLogValve valve = accessLog();
        Assert.assertNotNull(valve);
        Assert.assertEquals("one", valve.getPrefix());
        Assert.assertEquals(30, valve.getMaxDays());
        Assert.assertEquals("It writes nothing", 1, logs.list().length);

        String id = (String) findChild(findChildById(fetchTree(client), hostId), "valve", "AccessLogValve").get("id");
        Map<String, Object> maxDays = findProperty(fetchNode(client, id), "maxDays");
        Assert.assertEquals(30, getInt(maxDays.get("value")).intValue());
        Assert.assertEquals(-1, getInt(maxDays.get("default")).intValue());
        setAttribute(client, token, id, "maxDays", "14", 200);
        Assert.assertEquals(14, valve.getMaxDays());
        setAttribute(client, token, id, "maxDays", "a week", 400);
        Assert.assertEquals(14, valve.getMaxDays());

        requestRaw(client, "GET", MANAGER2 + "/api/config/store/preview", 200);
        String xml = (String) parseObject(client.getResponseBody()).get("xml");
        Assert.assertTrue(xml, xml.contains("maxDays=\"14\""));

        remove(client, token, id, 200);
        client.disconnect();
    }


    private AccessLogValve accessLog() {
        for (Valve valve : getTomcatInstance().getHost().getPipeline().getValves()) {
            if (valve instanceof AccessLogValve log) {
                return log;
            }
        }
        return null;
    }


    private Map<String, Object> setAttributes(SimpleHttpClient client, String token, String id, String values,
            int expectedStatus) throws Exception {
        request(client, "POST", MANAGER2 + "/api/config/attributes", token,
                "{\"id\":\"" + id + "\",\"values\":{" + values + "}}", expectedStatus);
        return parseObject(client.getResponseBody());
    }
}
