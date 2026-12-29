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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Container;
import org.apache.catalina.ContainerListener;
import org.apache.catalina.Context;
import org.apache.catalina.Engine;
import org.apache.catalina.Host;
import org.apache.catalina.LifecycleEvent;
import org.apache.catalina.LifecycleListener;
import org.apache.catalina.LifecycleState;
import org.apache.catalina.Wrapper;
import org.apache.catalina.connector.Connector;
import org.apache.catalina.core.StandardContext;
import org.apache.catalina.core.StandardHost;
import org.apache.catalina.core.StandardThreadExecutor;
import org.apache.catalina.realm.CombinedRealm;
import org.apache.catalina.startup.SimpleHttpClient;
import org.apache.catalina.startup.Tomcat;
import org.apache.coyote.ajp.AbstractAjpProtocol;
import org.apache.coyote.http11.Http11NioProtocol;

/**
 * Structural changes through the manager2 configuration API: adding and removing child components of every
 * supported type, with the add validation and the remove guards.
 */
public class TestManager2ConfigChildren extends Manager2ConfigTestBase {

    @Test
    public void testAddRemoveChildTypes() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String serviceId = null;
        String engineId = null;
        String hostId = null;
        String contextId = null;
        String wrapperId = null;
        String valveId = null;
        String connectorId = null;
        String executorId = "server/service/Catalina2/executor/e2e-exec";
        String aliasId = "server/service/Catalina2/engine/Catalina2/host/e2e-host/alias/e2e-alias";

        try {
            // service (creates service + engine) -------------------------
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"server\",\"type\":\"service\",\"name\":\"Catalina2\"}", 200);
            Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));
            serviceId = "server/service/Catalina2";
            engineId = serviceId + "/engine/Catalina2";

            // connector ---------------------------------------------------
            int port = freePort();
            request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + serviceId +
                    "\",\"type\":\"connector\",\"protocol\":\"HTTP/1.1\",\"port\":" + port + "}", 200);
            connectorId = serviceId + "/connector/0";

            // executor ----------------------------------------------------
            request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + serviceId +
                    "\",\"type\":\"executor\",\"name\":\"e2e-exec\"," + "\"maxThreads\":10,\"minSpareThreads\":2}",
                    200);

            // host --------------------------------------------------------
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + engineId + "\",\"type\":\"host\",\"name\":\"e2e-host\"}", 200);
            hostId = engineId + "/host/e2e-host";

            // alias -------------------------------------------------------
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + hostId + "\",\"type\":\"alias\",\"alias\":\"e2e-alias\"}", 200);

            // context -----------------------------------------------------
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + hostId + "\",\"type\":\"context\",\"path\":\"/e2eapp\"}", 200);
            contextId = hostId + "/context/+e2eapp";

            // wrapper -----------------------------------------------------
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + contextId + "\",\"type\":\"wrapper\",\"name\":\"e2ewrapper\"," +
                            "\"servletClass\":\"org.apache.catalina.servlets.DefaultServlet\"}",
                    200);
            wrapperId = contextId + "/wrapper/e2ewrapper";

            // valve -------------------------------------------------------
            request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + contextId +
                    "\",\"type\":\"valve\"," + "\"className\":\"org.apache.catalina.valves.RemoteIpValve\"}", 200);

            // Verify the whole branch is visible in the tree --------------
            request(client, "GET", MANAGER2 + "/api/config/tree", null, null, 200);
            String tree = client.getResponseBody();
            Assert.assertTrue(tree.contains(serviceId));
            Assert.assertTrue(tree.contains(hostId));
            Assert.assertTrue(tree.contains(contextId));
            Assert.assertTrue(tree.contains(wrapperId));
            Assert.assertTrue(tree.contains(aliasId));
            Assert.assertTrue(tree.contains(executorId));
            Assert.assertTrue(tree.contains(connectorId));

            // The valve id is positional; resolve it from the node detail.
            request(client, "GET", MANAGER2 + "/api/config/node/" + contextId, null, null, 200);
            Map<String, Object> ctx = parseObject(client.getResponseBody());
            valveId = findChild(ctx, "valve", "RemoteIpValve").get("id").toString();

            // Remove each child (leaves first) ---------------------------
            request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                    "{\"id\":\"" + connectorId + "\",\"confirm\":\"HTTP/1.1 (port " + port + ")\"}", 200);
            request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                    "{\"id\":\"" + executorId + "\",\"confirm\":\"e2e-exec\"}", 200);
            request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                    "{\"id\":\"" + wrapperId + "\",\"confirm\":\"e2ewrapper\"}", 200);
            request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                    "{\"id\":\"" + valveId + "\",\"confirm\":\"RemoteIpValve\"}", 200);
            remove(client, token, aliasId, 200);
            request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                    "{\"id\":\"" + contextId + "\",\"confirm\":\"/e2eapp\"}", 200);
            request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                    "{\"id\":\"" + hostId + "\",\"confirm\":\"e2e-host\"}", 200);
            request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                    "{\"id\":\"" + serviceId + "\",\"confirm\":\"Catalina2\"}", 200);

            // The branch is gone.
            request(client, "GET", MANAGER2 + "/api/config/tree", null, null, 200);
            Assert.assertFalse(client.getResponseBody().contains(serviceId));
        } finally {
            cleanup(client, token, serviceId, hostId, contextId, wrapperId, valveId, connectorId, executorId, aliasId);
        }

        client.disconnect();
    }


    @Test
    public void testAddRemoveListener() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        // Resolve the default host from the tree.
        Map<String, Object> tree = fetchTree(client);
        Map<String, Object> service = firstChildOfType(tree, "service");
        Map<String, Object> engine = firstChildOfType(service, "engine");
        Map<String, Object> hostNode = findChild(engine, "host", "localhost");
        String hostId = (String) hostNode.get("id");

        // The node detail reports whether the component accepts a
        // lifecycle listener.
        request(client, "GET", MANAGER2 + "/api/config/node/" + hostId, null, null, 200);
        Assert.assertEquals(Boolean.TRUE, parseObject(client.getResponseBody()).get("acceptsListener"));

        // Add a listener...
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + hostId + "\",\"type\":\"listener\"," +
                        "\"className\":\"org.apache.catalina.mbeans.GlobalResourcesLifecycleListener\"}",
                200);
        Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));

        // ...it shows up in the tree and its node detail resolves...
        tree = fetchTree(client);
        hostNode = findChild(firstChildOfType(firstChildOfType(tree, "service"), "engine"), "host", "localhost");
        Map<String, Object> listener = findChild(hostNode, "listener", "GlobalResourcesLifecycleListener");
        Assert.assertNotNull("Expected the listener in the tree", listener);
        String listenerId = (String) listener.get("id");
        request(client, "GET", MANAGER2 + "/api/config/node/" + listenerId, null, null, 200);
        Map<String, Object> listenerDetail = parseObject(client.getResponseBody());
        Assert.assertEquals("listener", listenerDetail.get("type"));
        Assert.assertEquals("GlobalResourcesLifecycleListener", listenerDetail.get("name"));

        // ...and it can be removed (no confirmation is required for
        // listeners).
        remove(client, token, listenerId, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));
        tree = fetchTree(client);
        hostNode = findChild(firstChildOfType(firstChildOfType(tree, "service"), "engine"), "host", "localhost");
        Assert.assertNull(findChild(hostNode, "listener", "GlobalResourcesLifecycleListener"));

        // Guards: a class that is not a lifecycle listener (or does not
        // exist) is rejected...
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + hostId + "\",\"type\":\"listener\"," + "\"className\":\"java.lang.String\"}", 400);
        Assert.assertTrue(client.getResponseBody().contains("INVALID_CLASS"));
        request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + hostId +
                "\",\"type\":\"listener\"," + "\"className\":\"org.example.NoSuchListener\"}", 400);
        Assert.assertTrue(client.getResponseBody().contains("INVALID_CLASS"));

        // ...and an alias is not a valid parent.
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + hostId + "\",\"type\":\"alias\",\"alias\":\"e2e-lst-alias\"}", 200);
        String aliasId = hostId + "/alias/e2e-lst-alias";
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + aliasId + "\",\"type\":\"listener\"," +
                        "\"className\":\"org.apache.catalina.mbeans.GlobalResourcesLifecycleListener\"}",
                400);
        Assert.assertTrue(client.getResponseBody().contains("BAD_PARENT"));
        remove(client, token, aliasId, 200);

        client.disconnect();
    }


    @Test
    public void testAddValidationErrors() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        Map<String, Object> tree = fetchTree(client);
        Map<String, Object> service = firstChildOfType(tree, "service");
        Assert.assertNotNull("Expected a service", service);
        String serviceId = (String) service.get("id");
        String serviceName = (String) service.get("name");
        String ctxId = selfContextId(tree);

        // An unsupported child type.
        request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"server\",\"type\":\"bogus\"}",
                400);
        Assert.assertTrue(client.getResponseBody().contains("UNSUPPORTED_TYPE"));

        // A wrong parent (a host under a context is invalid).
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + ctxId + "\",\"type\":\"host\",\"name\":\"x\"}", 400);
        Assert.assertTrue(client.getResponseBody().contains("BAD_PARENT"));

        // A duplicate service name.
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"server\",\"type\":\"service\",\"name\":\"" + serviceName + "\"}", 409);
        Assert.assertTrue(client.getResponseBody().contains("DUPLICATE"));

        // An invalid connector port.
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + serviceId + "\",\"type\":\"connector\",\"port\":0}", 400);
        Assert.assertTrue(client.getResponseBody().contains("INVALID_VALUE"));

        // An executor whose minimum exceeds its maximum.
        request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + serviceId +
                "\",\"type\":\"executor\",\"name\":\"e2e-bad\"," + "\"maxThreads\":10,\"minSpareThreads\":20}", 400);
        Assert.assertTrue(client.getResponseBody().contains("INVALID_VALUE"));

        client.disconnect();
    }


    /*
     * A servlet is added with the URL patterns that lead to it. A pattern that is not one was reported after the
     * servlet had been added: the answer said that the request failed, the servlet was there without a pattern, and
     * the same request again was refused because the servlet existed. Tomcat keeps the patterns of a servlet that is
     * removed, and gives a pattern that is in use to the newcomer without a word: after a removal the next servlet
     * that asked for one of the patterns ended in a server error.
     */
    @Test
    public void testAddedServletAndItsUrlPatterns() throws Exception {
        setup();
        Context app = getTomcatInstance().addContext("/servlets", null);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        String appId = hostIdOf(selfContextId(fetchTree(client))) + "/context/+servlets";

        // A pattern that is none: nothing is added, also not for the patterns before it, and the same request with
        // a pattern that is one works.
        for (String wrong : new String[] { "hello", "/a/*.do" }) {
            addServlet(client, token, appId, "first", "\"/ok\",\"" + wrong + "\"", 400);
            Map<String, Object> answer = parseObject(client.getResponseBody());
            Assert.assertEquals("INVALID_VALUE", answer.get("error"));
            Assert.assertTrue(String.valueOf(answer.get("message")).contains(wrong));
            Assert.assertNull(app.findChild("first"));
            Assert.assertNull(app.findServletMapping("/ok"));
        }
        addServlet(client, token, appId, "first", "\"/ok\",\"*.ok\"", 200);
        Assert.assertEquals("first", app.findServletMapping("/ok"));
        Assert.assertEquals("first", app.findServletMapping("*.ok"));
        // The answer says what an added servlet is: not part of the application, gone at its next start.
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("restarted or reloaded"));

        // A pattern leads to one servlet: the newcomer does not take it away.
        addServlet(client, token, appId, "second", "\"/other\",\"/ok\"", 409);
        Assert.assertEquals("DUPLICATE", parseObject(client.getResponseBody()).get("error"));
        Assert.assertNull(app.findChild("second"));
        Assert.assertNull(app.findServletMapping("/other"));
        Assert.assertEquals("first", app.findServletMapping("/ok"));

        // The patterns of a servlet go with it, and the next servlet can have them.
        request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                "{\"id\":\"" + appId + "/wrapper/first\",\"confirm\":\"first\"}", 200);
        Assert.assertNull(app.findServletMapping("/ok"));
        Assert.assertNull(app.findServletMapping("*.ok"));
        addServlet(client, token, appId, "second", "\"/ok\"", 200);
        Assert.assertEquals("second", app.findServletMapping("/ok"));

        // A pattern that Tomcat still lists for a servlet that was removed in another way is free as well.
        app.removeChild(app.findChild("second"));
        Assert.assertEquals("second", app.findServletMapping("/ok"));
        addServlet(client, token, appId, "third", "\"/ok\"", 200);
        Assert.assertEquals("third", app.findServletMapping("/ok"));
        Assert.assertEquals(List.of("/ok"), List.of(((Wrapper) app.findChild("third")).findMappings()));

        client.disconnect();
    }


    private void addServlet(SimpleHttpClient client, String token, String contextId, String name, String patterns,
            int expectedStatus) throws Exception {
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + contextId + "\",\"type\":\"wrapper\",\"name\":\"" + name +
                        "\",\"servletClass\":\"org.apache.catalina.servlets.DefaultServlet\",\"urlPatterns\":[" +
                        patterns + "]}",
                expectedStatus);
    }


    @Test
    public void testAddHostWithTheNameOfAnExistingHost() throws Exception {
        setup();

        Engine engine = getTomcatInstance().getEngine();
        Host localhost = getTomcatInstance().getHost();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String ctxId = selfContextId(fetchTree(client));
        String hostId = hostIdOf(ctxId);
        String engineId = hostId.substring(0, hostId.lastIndexOf("/host/"));

        // Tomcat stores the name of a host in lower case: a name that only
        // differs by case from the name of a host is the name of that host.
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + engineId + "\",\"type\":\"host\",\"name\":\"LOCALHOST\"}", 409);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"DUPLICATE\""));

        // The host is untouched: the engine still holds it, it is running
        // and the tree still shows it, with this web application.
        Assert.assertSame(localhost, engine.findChild("localhost"));
        Assert.assertEquals(LifecycleState.STARTED, localhost.getState());
        Assert.assertEquals(ctxId, selfContextId(fetchTree(client)));

        client.disconnect();
    }


    @Test
    public void testAddedHostIsKnownByItsLowerCaseName() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String selfHostId = hostIdOf(selfContextId(fetchTree(client)));
        String engineId = selfHostId.substring(0, selfHostId.lastIndexOf("/host/"));
        String hostId = engineId + "/host/e2e.mixed-case.test";

        // The name is taken the way Tomcat stores it, in lower case: in the
        // answer, in the tree and as the default appBase.
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + engineId + "\",\"type\":\"host\",\"name\":\"E2E.Mixed-Case.TEST\"}", 200);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("[e2e.mixed-case.test]"));
        Map<String, Object> host = fetchNode(client, hostId);
        Assert.assertEquals("e2e.mixed-case.test", host.get("name"));
        Assert.assertEquals("e2e.mixed-case.test", findProperty(host, "appBase").get("value"));

        // Adding it once more is refused, whatever the case, and it stays.
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + engineId + "\",\"type\":\"host\",\"name\":\"e2e.MIXED-case.test\"}", 409);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"DUPLICATE\""));
        Assert.assertEquals(LifecycleState.STARTED.toString(), fetchNode(client, hostId).get("state"));

        // It is removed under the same name.
        request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                "{\"id\":\"" + hostId + "\",\"confirm\":\"e2e.mixed-case.test\"}", 200);
        Assert.assertNull(getTomcatInstance().getEngine().findChild("e2e.mixed-case.test"));

        client.disconnect();
    }


    @Test
    public void testAddOvertakenByAnotherAdd() throws Exception {
        setup();

        // A second host, on which a context of the same name shows up
        // between the moment the servlet has looked for it and the moment
        // the servlet adds its own.
        OvertakenHost host = new OvertakenHost();
        host.setName("overtaken.test");
        File appBase = new File(getTemporaryDirectory(), "overtaken");
        Assert.assertTrue(appBase.isDirectory() || appBase.mkdirs());
        host.setAppBase(appBase.getAbsolutePath());
        getTomcatInstance().getEngine().addChild(host);
        Context other = new StandardContext();
        other.setName("/race");
        other.setPath("/race");
        other.addLifecycleListener(new Tomcat.FixContextListener());
        host.overtaking = other;

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        Map<String, Object> engine = firstChildOfType(firstChildOfType(fetchTree(client), "service"), "engine");
        Assert.assertNotNull("Expected an engine", engine);

        // The addition fails: by now the name is taken.
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + engine.get("id") + "/host/overtaken.test\",\"type\":\"context\",\"path\":\"/race\"}",
                400);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"START_FAILED\""));

        // Undoing it does not touch the context that took the name.
        Assert.assertSame(other, host.findChild("/race"));
        Assert.assertEquals(LifecycleState.STARTED, other.getState());

        client.disconnect();
    }


    @Test
    public void testRemovedConnectorReleasesItsPort() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String serviceId = (String) firstChildOfType(fetchTree(client), "service").get("id");
        int port = freePort();
        String label = "HTTP/1.1 (port " + port + ")";
        String add = "{\"parent\":\"" + serviceId + "\",\"type\":\"connector\",\"protocol\":\"HTTP/1.1\",\"port\":" +
                port + "}";

        request(client, "POST", MANAGER2 + "/api/config/child", token, add, 200);
        Assert.assertTrue(acceptsConnections(port));

        // Nothing listens on the port of a removed connector...
        request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                "{\"id\":\"" + connectorId(client, serviceId, label) + "\",\"confirm\":\"" + label + "\"}", 200);
        Assert.assertFalse("The port of the removed connector still accepts connections", acceptsConnections(port));

        // ...so a connector can be added on that port again, and it serves
        // requests (any status shows that).
        request(client, "POST", MANAGER2 + "/api/config/child", token, add, 200);
        Assert.assertTrue("No answer from the connector added again", httpGetPlain(port, MANAGER2 + "/") > 0);
        request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                "{\"id\":\"" + connectorId(client, serviceId, label) + "\",\"confirm\":\"" + label + "\"}", 200);
        Assert.assertFalse("The port of the removed connector still accepts connections", acceptsConnections(port));

        client.disconnect();
    }


    @Test
    public void testRemovedServiceReleasesThePortsOfItsConnectors() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String serviceId = "server/service/e2e-ports";
        int port = freePort();
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"server\",\"type\":\"service\",\"name\":\"e2e-ports\"}", 200);
        request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + serviceId +
                "\",\"type\":\"connector\",\"protocol\":\"HTTP/1.1\",\"port\":" + port + "}", 200);
        Assert.assertTrue(acceptsConnections(port));

        // The connectors of a service are removed with it.
        request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                "{\"id\":\"" + serviceId + "\",\"confirm\":\"e2e-ports\"}", 200);
        Assert.assertFalse("The port of a connector of the removed service still accepts connections",
                acceptsConnections(port));

        client.disconnect();
    }


    @Test
    public void testFailedConnectorAddReleasesItsPort() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String serviceId = (String) firstChildOfType(fetchTree(client), "service").get("id");

        // This connector binds its port when it is initialized and then does not start.
        int port = freePort();
        long before = countChildrenOfType(firstChildOfType(fetchTree(client), "service"), "connector");
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + serviceId + "\",\"type\":\"connector\",\"protocol\":\"" +
                        ProtocolThatDoesNotStart.class.getName() + "\",\"port\":" + port + "}", 400);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"error\":\"START_FAILED\""));
        Assert.assertTrue("The port was not bound: the test shows nothing", ProtocolThatDoesNotStart.wasBound);

        // The connector is not part of the service and does not keep the port.
        Assert.assertEquals(before,
                countChildrenOfType(firstChildOfType(fetchTree(client), "service"), "connector"));
        Assert.assertFalse("The port of the connector that was not added still accepts connections",
                acceptsConnections(port));

        client.disconnect();
    }


    /** A connector for this protocol is initialized, which binds its port, and does not start. */
    public static class ProtocolThatDoesNotStart extends Http11NioProtocol {

        private static volatile boolean wasBound = false;

        @Override
        public void start() throws Exception {
            wasBound = acceptsConnections(getPort());
            throw new IllegalStateException("This protocol does not start.");
        }
    }


    @Test
    public void testAjpConnectorNeedsASecret() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        String serviceId = (String) firstChildOfType(fetchTree(client), "service").get("id");

        // Tomcat does not start an AJP connector without a secret. The answer says what is missing, and not only that
        // the connector could not be started.
        int port = freePort();
        String add = "{\"parent\":\"" + serviceId + "\",\"type\":\"connector\",\"protocol\":\"AJP/1.3\",\"port\":" + port;
        for (String without : new String[] { "}", ",\"secret\":\"\"}" }) {
            request(client, "POST", MANAGER2 + "/api/config/child", token, add + without, 400);
            Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("needs a secret"));
        }
        Assert.assertFalse(acceptsConnections(port));

        request(client, "POST", MANAGER2 + "/api/config/child", token, add + ",\"secret\":\"known-to-both\"}", 200);
        Assert.assertFalse("The secret is in the answer", client.getResponseBody().contains("known-to-both"));
        Assert.assertTrue(acceptsConnections(port));
        AbstractAjpProtocol<?> ajp = null;
        for (Connector connector : getTomcatInstance().getService().findConnectors()) {
            if (connector.getProtocolHandler() instanceof AbstractAjpProtocol<?> found) {
                ajp = found;
            }
        }
        Assert.assertNotNull(ajp);
        Assert.assertTrue("The connector takes requests without a secret", ajp.getSecretRequired());
        // It is written: Tomcat does not start the connector with a file that does not have it.
        requestRaw(client, "GET", MANAGER2 + "/api/config/store/preview", 200);
        String xml = (String) parseObject(client.getResponseBody()).get("xml");
        Matcher written = Pattern.compile("<Connector [^>]*port=\"" + port + "\"[^>]*>").matcher(xml);
        Assert.assertTrue(xml, written.find());
        Assert.assertTrue(written.group(), written.group().contains("secret=\"known-to-both\""));

        remove(client, token, (String) findChild(firstChildOfType(fetchTree(client), "service"), "connector",
                "AJP/1.3 (port " + port + ")").get("id"), 200);
        client.disconnect();
    }


    @Test
    public void testRemoveGuards() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        Map<String, Object> tree = fetchTree(client);
        Map<String, Object> service = firstChildOfType(tree, "service");
        Assert.assertNotNull("Expected a service", service);
        String serviceId = (String) service.get("id");
        String serviceName = (String) service.get("name");
        String ctxId = selfContextId(tree);
        String hostId = hostIdOf(ctxId);

        // The last service cannot be removed.
        request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                "{\"id\":\"" + serviceId + "\",\"confirm\":\"" + serviceName + "\"}", 400);
        Assert.assertTrue(client.getResponseBody().contains("LAST_SERVICE"));

        // The self context and self host cannot be removed.
        request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                "{\"id\":\"" + ctxId + "\",\"confirm\":\"/manager2\"}", 403);
        Assert.assertTrue(client.getResponseBody().contains("SELF_COMPONENT"));
        request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                "{\"id\":\"" + hostId + "\",\"confirm\":\"localhost\"}", 403);
        Assert.assertTrue(client.getResponseBody().contains("SELF_COMPONENT"));

        // The basic valve of a pipeline cannot be removed, not even with the
        // right confirmation. It is the last valve of the pipeline.
        Map<String, Object> basicValve = findChild(fetchNode(client, ctxId), "valve", "StandardContextValve");
        Assert.assertNotNull("Expected the basic valve of the context", basicValve);
        request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                "{\"id\":\"" + basicValve.get("id") + "\",\"confirm\":\"StandardContextValve\"}", 400);
        Assert.assertTrue(client.getResponseBody().contains("BASIC_COMPONENT"));

        client.disconnect();
    }


    /*
     * What a stop is refused for is refused for a removal as well: a removal stops the component first. That is the
     * connector the request arrived on, a thread pool shared by it, and the servlets of this web application. And two
     * kinds of changes that take this web application apart later: removing a listener that Tomcat installed itself
     * (the one that configures the application, the one that keeps the request mapping up to date), and changing an
     * attribute that this web application needs as it is.
     */
    @Test
    public void testWhatThisApplicationNeedsCannotBeRemoved() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        StandardThreadExecutor shared = new StandardThreadExecutor();
        shared.setName("shared");
        tomcat.getService().addExecutor(shared);
        tomcat.getConnector().getProtocolHandler().setExecutor(shared);
        setup();
        Context own = (Context) tomcat.getHost().findChild(MANAGER2);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        Map<String, Object> tree = fetchTree(client);
        String ownId = selfContextId(tree);
        Map<String, Object> service = firstChildOfType(tree, "service");
        String serviceId = (String) service.get("id");
        Map<String, Object> connector = firstChildOfType(service, "connector");
        Map<String, Object> ownNode = findChildById(tree, ownId);

        // The connector of the request, its thread pool and a servlet of this web application.
        Map<String, Object> servlet = firstChildOfType(ownNode, "wrapper");
        int servlets = own.findChildren().length;
        for (Map<String, Object> needed : List.of(connector, findChild(service, "executor", "shared"), servlet)) {
            request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                    "{\"id\":\"" + needed.get("id") + "\",\"confirm\":\"" + needed.get("name") + "\"}", 403);
            Assert.assertTrue("Unexpected answer for " + needed.get("id") + ": " + client.getResponseBody(),
                    client.getResponseBody().contains("\"error\":\"SELF_COMPONENT\""));
        }
        Assert.assertEquals(LifecycleState.STARTED, tomcat.getConnector().getState());
        Assert.assertEquals(LifecycleState.STARTED, shared.getState());
        Assert.assertEquals(servlets, own.findChildren().length);

        // The listeners that Tomcat installed itself. They are not in the configuration file.
        LifecycleListener[] listeners = own.findLifecycleListeners();
        int refused = 0;
        for (String name : new String[] { "ContextConfig", "MapperListener" }) {
            Map<String, Object> listener = findChild(ownNode, "listener", name);
            Assert.assertNotNull("Expected the listener " + name + " on the application", listener);
            request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                    "{\"id\":\"" + listener.get("id") + "\",\"confirm\":\"" + name + "\"}", 400);
            Map<String, Object> answer = parseObject(client.getResponseBody());
            Assert.assertEquals("REQUIRED_COMPONENT", answer.get("error"));
            Assert.assertNotNull("Expected a message with the refusal", answer.get("message"));
            refused++;
        }
        Assert.assertEquals(2, refused);
        Assert.assertArrayEquals(listeners, own.findLifecycleListeners());

        // The attributes that this web application needs as they are.
        String docBase = own.getDocBase();
        String[][] attributes = new String[][] { { ownId, "privileged", "false" }, { ownId, "docBase", "elsewhere" },
                { (String) servlet.get("id"), "available", "9223372036854775807" } };
        for (String[] attribute : attributes) {
            request(client, "POST", MANAGER2 + "/api/config/attribute", token, "{\"id\":\"" + attribute[0] +
                    "\",\"name\":\"" + attribute[1] + "\",\"value\":\"" + attribute[2] + "\"}", 403);
            Map<String, Object> answer = parseObject(client.getResponseBody());
            Assert.assertEquals("Unexpected answer for " + attribute[1], "SELF_COMPONENT", answer.get("error"));
            Assert.assertNotNull("Expected a message with the refusal", answer.get("message"));
        }
        Assert.assertTrue(own.getPrivileged());
        Assert.assertEquals(docBase, own.getDocBase());

        // All of it is still in place: the request for the tree needs it.
        fetchTree(client);

        client.disconnect();
    }


    /*
     * Tomcat knows a web application by the name it derives from its path: without the slashes at the end, and with
     * the empty path for the root application, which can also be written "/ROOT". An application that is added under
     * the path as it was typed is a second application for a path that is taken: the "already exists" check does not
     * see the first one, and the requests for the path go to the new one from then on.
     */
    @Test
    public void testAddedApplicationIsKnownByTheNameTomcatDerives() throws Exception {
        setup();

        Host host = getTomcatInstance().getHost();
        File appBase = host.getAppBaseFile();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        String hostId = hostIdOf(selfContextId(fetchTree(client)));

        // A path that is taken, written with a slash at the end.
        addContext(client, token, hostId, "/shop", 200);
        Container shop = host.findChild("/shop");
        Assert.assertNotNull(shop);
        addContext(client, token, hostId, "/shop/", 409);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"DUPLICATE\""));
        Assert.assertNull(host.findChild("/shop/"));
        Assert.assertSame(shop, host.findChild("/shop"));
        // The same for the manager itself.
        addContext(client, token, hostId, MANAGER2 + "/", 409);
        Assert.assertNull(host.findChild(MANAGER2 + "/"));

        // The root application is asked for as it is shown, "/". It gets the empty name and the ROOT folder, and
        // its row leads to it.
        Assert.assertNull(host.findChild(""));
        addContext(client, token, hostId, "/", 200);
        Context root = (Context) host.findChild("");
        Assert.assertNotNull("Expected the root application under the empty name", root);
        Assert.assertEquals("", root.getPath());
        Assert.assertEquals("ROOT", root.getDocBase());
        Assert.assertEquals("/", fetchNode(client, hostId + "/context/+").get("name"));
        // Every other way to write it names the same application.
        for (String again : new String[] { "/", "/ROOT", "/ROOT/", "//" }) {
            addContext(client, token, hostId, again, 409);
        }
        Assert.assertNull(host.findChild("/ROOT"));
        Assert.assertSame(root, host.findChild(""));

        // A path of several levels gets the folder that Tomcat itself would deploy it from. A folder inside a
        // folder would make the automatic deployment add an application for the outer one.
        addContext(client, token, hostId, "/api/v1", 200);
        Context nested = (Context) host.findChild("/api/v1");
        Assert.assertNotNull(nested);
        Assert.assertEquals("api#v1", nested.getDocBase());
        Assert.assertTrue(new File(appBase, "api#v1").isDirectory());
        Assert.assertFalse(new File(appBase, "api").exists());

        // What cannot be part of a path: the character that stands for a slash in a folder name, and with it the
        // marker of a version.
        for (String invalid : new String[] { "/a#b", "/shop##2", "/a//b", "shop" }) {
            addContext(client, token, hostId, invalid, 400);
            Assert.assertTrue(client.getResponseBody().contains("\"error\":\"INVALID_PATH\""));
        }

        client.disconnect();
    }


    private void addContext(SimpleHttpClient client, String token, String hostId, String path, int expectedStatus)
            throws Exception {
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + hostId + "\",\"type\":\"context\",\"path\":\"" + path + "\"}", expectedStatus);
    }


    @Test
    public void testBasicValveIsTheLastValve() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        Map<String, Object> tree = fetchTree(client);
        Map<String, Object> engine = firstChildOfType(firstChildOfType(tree, "service"), "engine");
        Map<String, Object> host = findChild(engine, "host", "localhost");
        Map<String, Object> context = findChildById(host, selfContextId(tree));

        // The basic valve of a container is the one that does its work: it
        // passes the request on to the host, to the context, to the servlet.
        // A pipeline runs it last, after the valves that were added to the
        // container, and the tree marks that one.
        assertBasicValve(engine, "StandardEngineValve");
        assertBasicValve(host, "StandardHostValve");
        assertBasicValve(context, "StandardContextValve");

        // Without it every request to the container fails, so it cannot be
        // removed, not even with the right confirmation.
        for (Map<String, Object> container : List.of(engine, host, context)) {
            List<Map<String, Object>> valves = valvesOf(container);
            Map<String, Object> basicValve = valves.get(valves.size() - 1);
            request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                    "{\"id\":\"" + basicValve.get("id") + "\",\"confirm\":\"" + basicValve.get("name") + "\"}", 400);
            Assert.assertTrue(client.getResponseBody().contains("\"error\":\"BASIC_COMPONENT\""));
        }

        // All three are still in place: the request for the tree goes
        // through them.
        tree = fetchTree(client);
        engine = firstChildOfType(firstChildOfType(tree, "service"), "engine");
        host = findChild(engine, "host", "localhost");
        Assert.assertNotNull(findChild(engine, "valve", "StandardEngineValve"));
        Assert.assertNotNull(findChild(host, "valve", "StandardHostValve"));
        Assert.assertNotNull(findChild(findChildById(host, selfContextId(tree)), "valve", "StandardContextValve"));

        client.disconnect();
    }


    @Test
    public void testFirstValveCanBeRemoved() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        Map<String, Object> tree = fetchTree(client);
        String engineId = (String) firstChildOfType(firstChildOfType(tree, "service"), "engine").get("id");

        // An engine starts with its basic valve only, so a valve added to it
        // becomes the first valve of the pipeline.
        Assert.assertEquals(1, valvesOf(fetchNode(client, engineId)).size());
        request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + engineId +
                "\",\"type\":\"valve\",\"className\":\"org.apache.catalina.valves.RemoteIpValve\"}", 200);
        List<Map<String, Object>> valves = valvesOf(fetchNode(client, engineId));
        Assert.assertEquals(2, valves.size());
        Assert.assertEquals("RemoteIpValve", valves.get(0).get("name"));
        Assert.assertEquals("StandardEngineValve", valves.get(1).get("name"));

        // It is an ordinary valve: it can be removed again, and the engine
        // is left with its basic valve.
        request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                "{\"id\":\"" + valves.get(0).get("id") + "\",\"confirm\":\"RemoteIpValve\"}", 200);
        Map<String, Object> engine = fetchNode(client, engineId);
        Assert.assertEquals(1, valvesOf(engine).size());
        assertBasicValve(engine, "StandardEngineValve");

        client.disconnect();
    }


    /*
     * Valves, listeners and other parts without a name are addressed by their position. After a part before them is
     * removed, by a second administrator or in another tab, a position is another part: a page that still shows the
     * old tree removed, stopped or changed something else than the row that was clicked. The detail of a node now
     * carries a mark of the component, and a change that sends the mark back is only made for that component.
     */
    @Test
    public void testChangeForAPartThatHasMovedIsRefused() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String engineId = (String) firstChildOfType(firstChildOfType(fetchTree(client), "service"), "engine").get("id");
        for (String valve : new String[] { "RemoteIpValve", "StuckThreadDetectionValve", "SSLValve" }) {
            request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + engineId +
                    "\",\"type\":\"valve\",\"className\":\"org.apache.catalina.valves." + valve + "\"}", 200);
        }
        Map<String, Object> engine = fetchNode(client, engineId);
        List<Map<String, Object>> valves = valvesOf(engine);
        Assert.assertEquals("StuckThreadDetectionValve", valves.get(1).get("name"));
        String first = (String) valves.get(0).get("id");
        String second = (String) valves.get(1).get("id");
        // What a page knows of the second valve when it shows it.
        String mark = (String) fetchNode(client, second).get("ref");
        Assert.assertNotNull(mark);
        Assert.assertNotEquals(mark, fetchNode(client, first).get("ref"));
        Assert.assertEquals(mark, fetchNode(client, second).get("ref"));

        // Somebody else removes the first valve: the id of the second one now leads to the third.
        request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                "{\"id\":\"" + first + "\",\"confirm\":\"RemoteIpValve\"}", 200);
        Assert.assertEquals("SSLValve", fetchNode(client, second).get("name"));

        String[][] meant = {
                { "DELETE", "child", "{\"id\":\"" + second + "\",\"confirm\":\"SSLValve\",\"ref\":\"" + mark + "\"}" },
                { "POST", "attribute", "{\"id\":\"" + second + "\",\"name\":\"asyncSupported\",\"value\":false," +
                        "\"ref\":\"" + mark + "\"}" },
                { "POST", "lifecycle", "{\"id\":\"" + second + "\",\"op\":\"stop\",\"ref\":\"" + mark + "\"}" },
                { "POST", "child", "{\"parent\":\"" + second + "\",\"type\":\"listener\",\"className\":" +
                        "\"org.apache.catalina.core.ThreadLocalLeakPreventionListener\",\"parentRef\":\"" + mark +
                        "\"}" } };
        for (String[] change : meant) {
            request(client, change[0], MANAGER2 + "/api/config/" + change[1], token, change[2], 409);
            Assert.assertEquals(change[2], "STALE_ID", parseObject(client.getResponseBody()).get("error"));
        }
        valves = valvesOf(fetchNode(client, engineId));
        Assert.assertEquals(3, valves.size());
        Assert.assertEquals("SSLValve", valves.get(1).get("name"));
        Assert.assertEquals("STARTED", fetchNode(client, second).get("state"));

        // With the mark of what the node is now the change is made, and so is one without a mark, as before.
        String now = (String) fetchNode(client, second).get("ref");
        request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                "{\"id\":\"" + second + "\",\"confirm\":\"SSLValve\",\"ref\":\"" + now + "\"}", 200);
        request(client, "DELETE", MANAGER2 + "/api/config/child", token, "{\"id\":\"" +
                valvesOf(fetchNode(client, engineId)).get(0).get("id") + "\",\"confirm\":\"StuckThreadDetectionValve\"}", 200);
        assertBasicValve(fetchNode(client, engineId), "StandardEngineValve");

        client.disconnect();
    }


    @Test
    public void testAuthenticatorValveCannotBeRemoved() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        // The authenticator of this web application. The container installs
        // it from the login configuration of the web application.
        Map<String, Object> context = fetchNode(client, selfContextId(fetchTree(client)));
        Map<String, Object> authenticator = findChild(context, "valve", "FormAuthenticator");
        Assert.assertNotNull("Expected the authenticator valve", authenticator);

        // It is the only component that enforces the security constraints.
        // Without it every protected resource of the application, here this
        // whole API, is open to anyone, so it cannot be removed.
        request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                "{\"id\":\"" + authenticator.get("id") + "\",\"confirm\":\"FormAuthenticator\"}", 400);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"REQUIRED_COMPONENT\""));
        Assert.assertTrue(client.getResponseBody().contains("The authenticator of a web application"));

        // It is still there and the API still requires a login.
        context = fetchNode(client, selfContextId(fetchTree(client)));
        Assert.assertNotNull(findChild(context, "valve", "FormAuthenticator"));
        SimpleHttpClient anonymous = new TestClient();
        anonymous.setPort(getPort());
        anonymous.connect();
        requestRaw(anonymous, "GET", MANAGER2 + "/api/config/tree", 200);
        Assert.assertTrue(anonymous.getResponseBody().contains("j_security_check"));
        anonymous.disconnect();

        client.disconnect();
    }


    /**
     * The valves of a container, in the order of its pipeline.
     */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> valvesOf(Map<String, Object> container) {
        List<Map<String, Object>> valves = new ArrayList<>();
        for (Object child : getList(container, "children")) {
            Map<String, Object> entry = (Map<String, Object>) child;
            if ("valve".equals(entry.get("type"))) {
                valves.add(entry);
            }
        }
        return valves;
    }


    /**
     * Check that the last valve of a container, and no other, is marked as its basic valve.
     */
    private static void assertBasicValve(Map<String, Object> container, String name) {
        List<Map<String, Object>> valves = valvesOf(container);
        Assert.assertFalse(valves.isEmpty());
        for (int i = 0; i < valves.size(); i++) {
            Map<String, Object> valve = valves.get(i);
            Assert.assertEquals((String) valve.get("name"), Boolean.valueOf(i == valves.size() - 1),
                    valve.get("basic"));
        }
        Assert.assertEquals(name, valves.get(valves.size() - 1).get("name"));
    }


    /**
     * The id of the connector with the given name. Connectors are addressed by their position in the service, which
     * the tree knows.
     */
    private String connectorId(SimpleHttpClient client, String serviceId, String name) throws Exception {
        Map<String, Object> connector = findChild(findChildById(fetchTree(client), serviceId), "connector", name);
        Assert.assertNotNull("Expected the connector " + name, connector);
        return (String) connector.get("id");
    }


    /**
     * Whether a connection to the given port of this machine is accepted. It is for as long as a socket is bound to
     * the port and listens, whether or not anything answers on the connection.
     */
    private static boolean acceptsConnections(int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 5000);
            return true;
        } catch (IOException e) {
            return false;
        }
    }


    /**
     * A host on which a context shows up right after it has been looked for and not found. This is what a caller sees
     * that looks for a name and then adds a context under it, when the automatic deployment or another administrator
     * adds a context of that name in between.
     */
    private static final class OvertakenHost extends StandardHost {

        // Set by the test, read by the thread that processes the request.
        private volatile Context overtaking;

        @Override
        public Container findChild(String name) {
            Container found = super.findChild(name);
            Context context = overtaking;
            if (found == null && context != null && context.getName().equals(name)) {
                overtaking = null;
                addChild(context);
            }
            return found;
        }
    }


    /*
     * A new JNDI entry is checked when it is added. One without a name was answered as an id that is not valid,
     * and the options of a data source were only checked when the request named the factory: without one Tomcat uses
     * its own, the same, and an option it cannot read was stored, to fail when the resource is first asked for.
     */
    @Test
    public void testNewJndiEntryIsChecked() throws Exception {
        setup(true);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        String start = "{\"parent\":\"server/namingResources/0\",\"type\":\"resource\",\"jndiType\":\"javax.sql.DataSource\"";

        request(client, "POST", MANAGER2 + "/api/config/child", token, start + "}", 400);
        Assert.assertEquals(client.getResponseBody(), "INVALID_NAME",
                parseObject(client.getResponseBody()).get("error"));

        request(client, "POST", MANAGER2 + "/api/config/child", token,
                start + ",\"name\":\"jdbc/checked\",\"params\":{\"maxTotal\":\"many\"}}", 400);
        Assert.assertEquals(client.getResponseBody(), "SET_FAILED", parseObject(client.getResponseBody()).get("error"));
        Assert.assertNull(getTomcatInstance().getServer().getGlobalNamingResources().findResource("jdbc/checked"));

        request(client, "POST", MANAGER2 + "/api/config/child", token,
                start + ",\"name\":\"jdbc/checked\",\"params\":{\"maxTotal\":\"8\"}}", 200);
        Assert.assertEquals("8", getTomcatInstance().getServer().getGlobalNamingResources().findResource("jdbc/checked")
                .getProperty("maxTotal"));

        client.disconnect();
    }


    /*
     * What is removed is named in the request, whatever it is. An alias, a lifecycle listener, a certificate, a
     * pre-shared key and the parts of a cluster were removed without the name, although most of them are found by
     * their position, and a position is another part after one before it has gone. The page has always asked for
     * the name, so this is about a request that something else sends.
     */
    @Test
    public void testEveryRemovalNeedsTheName() throws Exception {
        setup();
        Host host = getTomcatInstance().getHost();
        host.addAlias("www.named.test");
        // A listener of a class without a name. The tree shows it without one, and its type is what is typed.
        LifecycleListener nameless = new LifecycleListener() {

            @Override
            public void lifecycleEvent(LifecycleEvent event) {
                // Nothing to do
            }
        };
        host.addLifecycleListener(nameless);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        String hostId = hostIdOf(selfContextId(fetchTree(client)));
        String aliasId = hostId + "/alias/www.named.test";
        String listenerId = hostId + "/listener/" + List.of(host.findLifecycleListeners()).indexOf(nameless);
        Assert.assertEquals("", fetchNode(client, listenerId).get("name"));

        for (String id : new String[] { aliasId, listenerId }) {
            for (String confirm : new String[] { "", ",\"confirm\":\"another name\"" }) {
                request(client, "DELETE", MANAGER2 + "/api/config/child", token, "{\"id\":\"" + id + "\"" + confirm + "}",
                        400);
                Assert.assertEquals(id + confirm, "CONFIRM_REQUIRED", parseObject(client.getResponseBody()).get("error"));
            }
        }
        Assert.assertEquals(List.of("www.named.test"), List.of(host.findAliases()));
        Assert.assertTrue(List.of(host.findLifecycleListeners()).contains(nameless));

        request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                "{\"id\":\"" + listenerId + "\",\"confirm\":\"listener\"}", 200);
        Assert.assertFalse(List.of(host.findLifecycleListeners()).contains(nameless));
        request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                "{\"id\":\"" + aliasId + "\",\"confirm\":\"www.named.test\"}", 200);
        Assert.assertEquals(0, host.findAliases().length);

        client.disconnect();
    }


    /*
     * The engine of a service is not taken out. A service does not work without its engine: its connectors fail at
     * every request, it is saved without an Engine element, and nothing gives it an engine again. An engine without
     * hosts could be removed (one with hosts could not: they and their applications would have gone with it,
     * without having been named).
     */
    @Test
    public void testEngineOfAServiceIsNotRemoved() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        String serviceId = "server/service/CatalinaFull";
        String engineId = serviceId + "/engine/CatalinaFull";

        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"server\",\"type\":\"service\",\"name\":\"CatalinaFull\"}", 200);
        // Without hosts
        request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                "{\"id\":\"" + engineId + "\",\"confirm\":\"CatalinaFull\"}", 400);
        Assert.assertEquals(client.getResponseBody(), "REQUIRED_COMPONENT",
                parseObject(client.getResponseBody()).get("error"));
        Assert.assertNotNull(getTomcatInstance().getServer().findService("CatalinaFull").getContainer());

        // And with one
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + engineId + "\",\"type\":\"host\",\"name\":\"full.test\"}", 200);
        request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                "{\"id\":\"" + engineId + "\",\"confirm\":\"CatalinaFull\"}", 400);
        Assert.assertEquals(client.getResponseBody(), "REQUIRED_COMPONENT",
                parseObject(client.getResponseBody()).get("error"));
        Assert.assertNotNull(
                getTomcatInstance().getServer().findService("CatalinaFull").getContainer().findChild("full.test"));

        // The service, with its engine and the host, is what can be removed
        request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                "{\"id\":\"" + serviceId + "\",\"confirm\":\"CatalinaFull\"}", 200);
        Assert.assertNull(getTomcatInstance().getServer().findService("CatalinaFull"));

        client.disconnect();
    }


    /*
     * What is added below a component that is stopped is added and not started: it starts when that component is
     * started. It was refused as something that "did not start", so that nothing could be added below anything that
     * was stopped.
     */
    @Test
    public void testAddBelowAStoppedComponent() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        String serviceId = "server/service/Resting";
        String engineId = serviceId + "/engine/Resting";

        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"server\",\"type\":\"service\",\"name\":\"Resting\"}", 200);
        request(client, "POST", MANAGER2 + "/api/config/lifecycle", token,
                "{\"id\":\"" + serviceId + "\",\"op\":\"stop\"}", 200);
        Container engine = getTomcatInstance().getServer().findService("Resting").getContainer();
        Assert.assertFalse(engine.getState().isAvailable());

        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + engineId + "\",\"type\":\"host\",\"name\":\"resting.test\"}", 200);
        Container host = engine.findChild("resting.test");
        Assert.assertNotNull("The host was not added", host);
        Assert.assertFalse(host.getState().isAvailable());
        int valves = engine.getPipeline().getValves().length;
        request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + engineId +
                "\",\"type\":\"valve\",\"className\":\"org.apache.catalina.valves.StuckThreadDetectionValve\"}", 200);
        Assert.assertEquals(valves + 1, engine.getPipeline().getValves().length);

        // Started with what they were added to. (That a component which does not start below something that runs
        // is not kept is the subject of testFailedConnectorAddReleasesItsPort.)
        request(client, "POST", MANAGER2 + "/api/config/lifecycle", token,
                "{\"id\":\"" + serviceId + "\",\"op\":\"start\"}", 200);
        Assert.assertTrue(host.getState().isAvailable());

        client.disconnect();
    }


    /*
     * server.xml is read with three levels of realms inside each other, so a fourth is not added: it would be saved
     * and left out at the next start. The levels were counted from the wrong end, below the realm that gets the new
     * one and along its first sub realm only: a realm at the third level was given a realm, and the realm at the
     * first level was refused a second one because its first sub realm had realms of its own.
     */
    @Test
    public void testRealmsInsideEachOtherAreCountedFromTheTop() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        String engineId = "server/service/RealmLevels/engine/RealmLevels";
        String first = engineId + "/host/levels.test/realm/0";
        String combined = "\"type\":\"realm\",\"className\":\"org.apache.catalina.realm.CombinedRealm\"}";
        String plain = "\"type\":\"realm\",\"className\":\"org.apache.catalina.realm.NullRealm\"}";

        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"server\",\"type\":\"service\",\"name\":\"RealmLevels\"}", 200);
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + engineId + "\",\"type\":\"host\",\"name\":\"levels.test\"}", 200);
        // The first, the second and the third level
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + engineId + "/host/levels.test\"," + combined, 200);
        request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + first + "\"," + combined, 200);
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + first + "/realm/0\"," + combined, 200);

        // No fourth
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + first + "/realm/0/realm/0\"," + plain, 400);
        Assert.assertEquals(client.getResponseBody(), "INVALID_VALUE",
                parseObject(client.getResponseBody()).get("error"));
        // A second realm at the second level, next to the one that has realms of its own
        request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + first + "\"," + plain, 200);

        Container host =
                getTomcatInstance().getServer().findService("RealmLevels").getContainer().findChild("levels.test");
        CombinedRealm top = (CombinedRealm) host.getRealm();
        Assert.assertEquals(2, top.getNestedRealms().length);
        CombinedRealm third = (CombinedRealm) ((CombinedRealm) top.getNestedRealms()[0]).getNestedRealms()[0];
        Assert.assertEquals(0, third.getNestedRealms().length);

        client.disconnect();
    }


    /*
     * A component is created from the name of its class, and a class that is not of the kind that was asked for is
     * refused. It was refused after it had been made ready and an object of it had been made: whatever a class does
     * when it is loaded, and whatever its constructor does, was done for any class of the server that a request
     * named. The class is now looked at before anything of it runs.
     */
    @Test
    public void testClassOfAnotherKindIsRefusedBeforeItRuns() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        Map<String, Object> tree = fetchTree(client);
        String engineId = (String) firstChildOfType(firstChildOfType(tree, "service"), "engine").get("id");
        String contextId = selfContextId(tree);
        System.clearProperty(Bystander.LOADED);
        System.clearProperty(Bystander.MADE);

        String className = "\"className\":\"" + Bystander.class.getName() + "\"";
        for (String body : new String[] { "{\"parent\":\"" + engineId + "\",\"type\":\"valve\"," + className + "}",
                "{\"parent\":\"" + engineId + "\",\"type\":\"listener\"," + className + "}",
                "{\"parent\":\"" + engineId + "\",\"type\":\"realm\"," + className + "}",
                "{\"parent\":\"" + contextId + "\",\"type\":\"cookieProcessor\"," + className + "}" }) {
            request(client, "POST", MANAGER2 + "/api/config/child", token, body, 400);
            Assert.assertEquals(body + ": " + client.getResponseBody(), "INVALID_CLASS",
                    parseObject(client.getResponseBody()).get("error"));
        }
        Assert.assertNull("An object of the class was made", System.getProperty(Bystander.MADE));
        Assert.assertNull("The class was made ready", System.getProperty(Bystander.LOADED));

        client.disconnect();
    }


    /*
     * The folder of a new host, and of a new application, is made before the host or the application is added. When
     * the adding then fails, the folder was left: a folder that nobody asked for, and in the application folder of a
     * host a folder is an application, which the host deploys when it looks there the next time.
     */
    @Test
    public void testFolderOfWhatWasNotAddedIsNotLeftBehind() throws Exception {
        setup();
        Tomcat tomcat = getTomcatInstance();
        Engine engine = tomcat.getEngine();
        Host host = tomcat.getHost();
        // Whatever is called "fails..." does not get in
        ContainerListener refusing = event -> {
            if (Container.ADD_CHILD_EVENT.equals(event.getType()) && event.getData() instanceof Container child &&
                    child.getName().contains("fails")) {
                throw new IllegalStateException("made to fail by the test");
            }
        };
        engine.addContainerListener(refusing);
        host.addContainerListener(refusing);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        String hostId = hostIdOf(selfContextId(fetchTree(client)));
        String engineId = hostId.substring(0, hostId.lastIndexOf("/host/"));
        File base = engine.getCatalinaBase();

        try {
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + engineId + "\",\"type\":\"host\",\"name\":\"fails.test\"}", 400);
            Assert.assertEquals("START_FAILED", parseObject(client.getResponseBody()).get("error"));
            Assert.assertNull(engine.findChild("fails.test"));
            Assert.assertFalse("The folder of the host is left", new File(base, "fails.test").exists());

            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + hostId + "\",\"type\":\"context\",\"path\":\"/failsapp\"}", 400);
            Assert.assertEquals("START_FAILED", parseObject(client.getResponseBody()).get("error"));
            Assert.assertNull(host.findChild("/failsapp"));
            Assert.assertFalse("The folder of the application is left",
                    new File(host.getAppBaseFile(), "failsapp").exists());

            // A folder that was there before, and one with something in it, stay
            File kept = new File(base, "kept.fails.test");
            Assert.assertTrue(kept.mkdirs());
            addDeleteOnTearDown(kept);
            request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + engineId +
                    "\",\"type\":\"host\",\"name\":\"second.fails.test\",\"appBase\":\"kept.fails.test\"}", 400);
            Assert.assertTrue(kept.isDirectory());
        } finally {
            engine.removeContainerListener(refusing);
            host.removeContainerListener(refusing);
        }

        client.disconnect();
    }


    /**
     * A class of the server that is no component of it, and that leaves a mark when it is made ready and when an
     * object of it is made.
     */
    public static class Bystander {

        static final String LOADED = "manager2.test.bystander.loaded";
        static final String MADE = "manager2.test.bystander.made";

        static {
            System.setProperty("manager2.test.bystander.loaded", "true");
        }

        public Bystander() {
            System.setProperty("manager2.test.bystander.made", "true");
        }
    }
}
