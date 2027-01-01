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
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.Engine;
import org.apache.catalina.Host;
import org.apache.catalina.LifecycleState;
import org.apache.catalina.core.StandardContext;
import org.apache.catalina.core.StandardHost;
import org.apache.catalina.mapper.MappingData;
import org.apache.catalina.servlets.DefaultServlet;
import org.apache.catalina.startup.FailedContext;
import org.apache.catalina.startup.SimpleHttpClient;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.util.ContextName;
import org.apache.tomcat.util.buf.MessageBytes;

/**
 * The read side of the manager2 configuration API: the component tree, the node details and their descriptions,
 * the root context, the contexts of versioned web applications, the aliases of a host and the attribute round trip
 * with its guards.
 */
public class TestManager2ConfigTree extends Manager2ConfigTestBase {

    @Test
    public void testTreeShape() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");

        request(client, "GET", MANAGER2 + "/api/config/tree", null, null, 200);
        Map<String, Object> root = parseObject(client.getResponseBody());
        Map<String, Object> tree = getMap(root, "tree");

        Assert.assertEquals("server", tree.get("type"));
        Assert.assertEquals("server", tree.get("id"));

        // The default service / engine / host are present. The service and
        // engine names are not fixed, so resolve them by type.
        Map<String, Object> service = firstChildOfType(tree, "service");
        Assert.assertNotNull("Expected a service", service);
        Map<String, Object> engine = firstChildOfType(service, "engine");
        Assert.assertNotNull("Expected an engine", engine);
        Map<String, Object> host = findChild(engine, "host", "localhost");
        Assert.assertNotNull("Expected the localhost host", host);

        // The manager2 context is a child of the host, addressed by its
        // encoded path, and is flagged as the self component.
        Map<String, Object> self = firstChildOfType(host, "context");
        Assert.assertNotNull("Expected the manager2 context", self);
        Assert.assertEquals(Boolean.TRUE, self.get("self"));
        Assert.assertTrue(((String) self.get("id")).endsWith("/context/+manager2"));

        client.disconnect();
    }


    @Test
    public void testNodeDetails() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");

        request(client, "GET", MANAGER2 + "/api/config/node/server", null, null, 200);
        Map<String, Object> node = parseObject(client.getResponseBody());
        Assert.assertEquals("server", node.get("id"));
        Assert.assertEquals("server", node.get("type"));
        Assert.assertNotNull(node.get("className"));
        Assert.assertTrue(getList(node, "properties").size() > 0);
        // The descriptions come from the message bundle: the standard,
        // descriptor-backed attributes of a seeded type are overridden with
        // the (translatable) bundle text.
        Assert.assertEquals("TCP port (excluding any offset) for shutdown messages",
                propertyDescription(node, "port"));

        // The self context reports the self flag and its id.
        String ctxId = selfContextId(fetchTree(client));
        request(client, "GET", MANAGER2 + "/api/config/node/" + ctxId, null, null, 200);
        node = parseObject(client.getResponseBody());
        Assert.assertEquals("context", node.get("type"));
        Assert.assertEquals(Boolean.TRUE, node.get("self"));
        Assert.assertTrue(((String) node.get("id")).endsWith("/context/+manager2"));
        Assert.assertEquals("The display name of this web application",
                propertyDescription(node, "displayName"));

        // A component without a modeler descriptor: the description of an
        // explicitly defined attribute is looked up from the bundle by scope
        // and name (manager2.attr.cookieProcessor.sameSiteCookies).
        request(client, "GET", MANAGER2 + "/api/config/node/" + ctxId + "/cookieProcessor/0", null, null, 200);
        node = parseObject(client.getResponseBody());
        Assert.assertEquals("cookieProcessor", node.get("type"));
        Assert.assertEquals(
                "The SameSite attribute added to the cookies of this web application (Unset, None, Lax or Strict).",
                propertyDescription(node, "sameSiteCookies"));

        // An unknown node is reported.
        request(client, "GET", MANAGER2 + "/api/config/node/nowhere", null, null, 404);
        Assert.assertTrue(client.getResponseBody().contains("NOT_FOUND"));

        client.disconnect();
    }


    @Test
    public void testRootContext() throws Exception {
        setup();

        // Add a root context (the empty path) to the default host, like a
        // ROOT webapp deployed from the app base.
        File rootDocBase = new File(getTemporaryDirectory(), "rootapp");
        Assert.assertTrue(rootDocBase.isDirectory() || rootDocBase.mkdirs());
        getTomcatInstance().addWebapp(null, "", rootDocBase.getAbsolutePath());

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        // The root context is named "/" and addressed with a bare "+"
        // segment in its node id.
        Map<String, Object> tree = fetchTree(client);
        Map<String, Object> service = firstChildOfType(tree, "service");
        Map<String, Object> engine = firstChildOfType(service, "engine");
        Map<String, Object> hostNode = findChild(engine, "host", "localhost");
        Map<String, Object> rootNode = findChild(hostNode, "context", "/");
        Assert.assertNotNull("Expected the root context", rootNode);
        String rootId = (String) rootNode.get("id");
        Assert.assertTrue("Unexpected root context id: " + rootId, rootId.endsWith("/context/+"));

        // The node detail of the root context resolves...
        request(client, "GET", MANAGER2 + "/api/config/node/" + rootId, null, null, 200);
        Map<String, Object> node = parseObject(client.getResponseBody());
        Assert.assertEquals("context", node.get("type"));
        Assert.assertEquals("/", node.get("name"));

        // ...and so do child components of the root context.
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + rootId + "\",\"type\":\"wrapper\"," + "\"name\":\"e2e-root-default\"," +
                        "\"servletClass\":\"org.apache.catalina.servlets.DefaultServlet\"}",
                200);
        request(client, "GET", MANAGER2 + "/api/config/node/" + rootId, null, null, 200);
        node = parseObject(client.getResponseBody());
        Map<String, Object> wrapper = findChild(node, "wrapper", "e2e-root-default");
        Assert.assertNotNull("Expected the wrapper in the root context", wrapper);
        request(client, "GET", MANAGER2 + "/api/config/node/" + wrapper.get("id"), null, null, 200);
        node = parseObject(client.getResponseBody());
        Assert.assertEquals("wrapper", node.get("type"));

        client.disconnect();
    }


    @Test
    public void testVersionsOfAnApplicationHaveTheirOwnNodes() throws Exception {
        setup();

        // Two versions of one web application deployed side by side, as for
        // "app" and "app##2" in the appBase. They share the context path.
        addDeployed("app");
        addDeployed("app##2");

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");

        Map<String, Object> hostNode = localhostNode(fetchTree(client));
        List<Map<String, Object>> nodes = contextsWithPath(hostNode, "/app");
        Assert.assertEquals(2, nodes.size());

        // Each version has its own id: a request made for one of the two
        // must not reach the other one.
        Assert.assertNotEquals("Both versions have the same id", nodes.get(0).get("id"), nodes.get(1).get("id"));

        // The version is part of the id and of the name...
        Map<String, Object> plain = findChild(hostNode, "context", "/app");
        Assert.assertNotNull("Expected the context without a version", plain);
        String plainId = (String) plain.get("id");
        Assert.assertTrue("Unexpected context id: " + plainId, plainId.endsWith("/context/+app"));
        Map<String, Object> versioned = findChild(hostNode, "context", "/app##2");
        Assert.assertNotNull("Expected the context of version 2", versioned);
        String versionedId = (String) versioned.get("id");
        Assert.assertTrue("Unexpected context id: " + versionedId, versionedId.endsWith("/context/+app%23%232"));

        // ...and each id leads to its own web application.
        Map<String, Object> node = fetchNodeLikeThePage(client, plainId);
        Assert.assertEquals(plainId, node.get("id"));
        Assert.assertEquals("/app", node.get("name"));
        Assert.assertEquals("", findProperty(node, "webappVersion").get("value"));
        node = fetchNodeLikeThePage(client, versionedId);
        Assert.assertEquals(versionedId, node.get("id"));
        Assert.assertEquals("/app##2", node.get("name"));
        Assert.assertEquals("2", findProperty(node, "webappVersion").get("value"));

        client.disconnect();
    }


    @Test
    public void testVersionedContextWithoutUnversionedOne() throws Exception {
        setup();

        // Only versioned web applications, as for "solo##3" and "ROOT##2" in
        // the appBase: the host has no context under the path alone.
        addDeployed("solo##3");
        addDeployed("ROOT##2");

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");

        Map<String, Object> hostNode = localhostNode(fetchTree(client));

        List<Map<String, Object>> nodes = contextsWithPath(hostNode, "/solo");
        Assert.assertEquals(1, nodes.size());
        Map<String, Object> node = fetchNodeLikeThePage(client, (String) nodes.get(0).get("id"));
        Assert.assertEquals("/solo##3", node.get("name"));
        Assert.assertEquals("3", findProperty(node, "webappVersion").get("value"));

        // A version of the root context: its id is made of the version
        // only, and is not the bare "+" of the root context.
        nodes = contextsWithPath(hostNode, "/");
        Assert.assertEquals(1, nodes.size());
        String rootId = (String) nodes.get(0).get("id");
        node = fetchNodeLikeThePage(client, rootId);
        Assert.assertEquals("/##2", node.get("name"));
        Assert.assertEquals("2", findProperty(node, "webappVersion").get("value"));
        Assert.assertTrue("Unexpected root context id: " + rootId, rootId.endsWith("/context/%23%232"));

        client.disconnect();
    }


    @Test
    public void testOperationsReachTheSelectedVersion() throws Exception {
        setup();

        Context plain = addDeployed("app");
        Context versioned = addDeployed("app##2");
        Host host = getTomcatInstance().getHost();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        Map<String, Object> versionedNode = findChild(localhostNode(fetchTree(client)), "context", "/app##2");
        Assert.assertNotNull("Expected the context of version 2", versionedNode);
        String id = (String) versionedNode.get("id");

        // An attribute update changes version 2 and nothing else.
        int timeout = plain.getSessionTimeout();
        request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                "{\"id\":\"" + id + "\",\"name\":\"sessionTimeout\",\"value\":" + (timeout + 7) + "}", 200);
        Assert.assertEquals(timeout + 7, versioned.getSessionTimeout());
        Assert.assertEquals(timeout, plain.getSessionTimeout());

        // So does a stop.
        request(client, "POST", MANAGER2 + "/api/config/lifecycle", token, "{\"id\":\"" + id + "\",\"op\":\"stop\"}",
                200);
        Assert.assertEquals(LifecycleState.STOPPED, versioned.getState());
        Assert.assertEquals(LifecycleState.STARTED, plain.getState());

        // The removal is confirmed with the name of the node, which carries
        // the version. The path alone is the name of the other web
        // application and is not accepted.
        request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                "{\"id\":\"" + id + "\",\"confirm\":\"/app\"}", 400);
        Assert.assertTrue(client.getResponseBody().contains("CONFIRM_REQUIRED"));
        Assert.assertSame(versioned, host.findChild("/app##2"));
        request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                "{\"id\":\"" + id + "\",\"confirm\":\"/app##2\"}", 200);
        Assert.assertNull(host.findChild("/app##2"));
        Assert.assertSame(plain, host.findChild("/app"));
        Assert.assertEquals(LifecycleState.STARTED, plain.getState());

        // The tree shows the same: version 2 is gone, the other one is left.
        Map<String, Object> hostNode = localhostNode(fetchTree(client));
        Assert.assertNull(findChild(hostNode, "context", "/app##2"));
        Assert.assertNotNull(findChild(hostNode, "context", "/app"));

        client.disconnect();
    }


    /*
     * An alias is one more name of a host, not a component of its own. Its node is the name and nothing of the host.
     */
    @Test
    public void testAliasNodeIsOnlyAName() throws Exception {
        setup();

        getTomcatInstance().getHost().addAlias("www.alias-name.test");

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");

        Map<String, Object> entry = findChild(localhostNode(fetchTree(client)), "alias", "www.alias-name.test");
        Assert.assertNotNull("Expected the alias in the tree", entry);

        Map<String, Object> alias = fetchNode(client, (String) entry.get("id"));
        Assert.assertEquals("alias", alias.get("type"));
        Assert.assertEquals("www.alias-name.test", alias.get("name"));
        // The detail describes what the tree shows, a name, and not the host behind it: not its class, its state
        // or its lifecycle operations, and none of its attributes and children. A name has no class of its own
        // either: the tree and the detail said "java.lang.String", and the page showed that as the class of a
        // component.
        Assert.assertNull(entry.get("className"));
        Assert.assertNull(alias.get("className"));
        Assert.assertNull(alias.get("state"));
        Assert.assertNull(alias.get("lifecycle"));
        Assert.assertEquals(Boolean.FALSE, alias.get("acceptsListener"));
        Assert.assertEquals(Collections.emptyList(), getList(alias, "properties"));
        Assert.assertEquals(Collections.emptyList(), getList(alias, "children"));

        client.disconnect();
    }


    /*
     * The detail of a node names the nodes directly below it, and the tree has what is below those. The detail
     * carried the whole part of the tree below its node: the detail of the server was the tree once more.
     */
    @Test
    public void testNodeDetailNamesItsDirectChildrenOnly() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");

        Map<String, Object> tree = fetchTree(client);
        List<Object> inTree = getList(tree, "children");
        List<Object> inDetail = getList(fetchNode(client, (String) tree.get("id")), "children");
        Assert.assertEquals(inTree.size(), inDetail.size());
        boolean deeper = false;
        for (int i = 0; i < inTree.size(); i++) {
            @SuppressWarnings("unchecked")
            Map<String, Object> ofTree = (Map<String, Object>) inTree.get(i);
            @SuppressWarnings("unchecked")
            Map<String, Object> ofDetail = (Map<String, Object>) inDetail.get(i);
            Assert.assertEquals(ofTree.get("id"), ofDetail.get("id"));
            Assert.assertEquals(ofTree.get("type"), ofDetail.get("type"));
            Assert.assertEquals(ofTree.get("name"), ofDetail.get("name"));
            Assert.assertNull("The detail has what is below " + ofDetail.get("id"), ofDetail.get("children"));
            deeper |= ofTree.get("children") != null && !getList(ofTree, "children").isEmpty();
        }
        // A server whose parts have nothing below them would let the test pass whatever the detail carries.
        Assert.assertTrue(deeper);

        client.disconnect();
    }


    /*
     * What is addressed to an alias must not reach its host. While the node of an alias was the host under a second
     * id, a stop of the alias stopped the host, and an attribute or a child meant for the alias went to the host.
     */
    @Test
    public void testOperationsOnAnAliasDoNotReachItsHost() throws Exception {
        setup();

        // A second host, so that a stop does not take this web application along.
        StandardHost host = new StandardHost();
        host.setName("alias-host.test");
        host.addAlias("www.alias-host.test");
        getTomcatInstance().getEngine().addChild(host);
        boolean autoDeploy = host.getAutoDeploy();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        Map<String, Object> engine = firstChildOfType(firstChildOfType(fetchTree(client), "service"), "engine");
        Map<String, Object> hostNode = findChild(engine, "host", "alias-host.test");
        Assert.assertNotNull("Expected the second host in the tree", hostNode);
        String aliasId = hostNode.get("id") + "/alias/www.alias-host.test";

        // A lifecycle operation.
        for (String op : new String[] { "stop", "restart", "start" }) {
            request(client, "POST", MANAGER2 + "/api/config/lifecycle", token,
                    "{\"id\":\"" + aliasId + "\",\"op\":\"" + op + "\"}", 400);
            Assert.assertTrue(client.getResponseBody().contains("NOT_A_LIFECYCLE"));
            Assert.assertEquals(LifecycleState.STARTED, host.getState());
        }

        // An attribute of the host.
        request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                "{\"id\":\"" + aliasId + "\",\"name\":\"autoDeploy\",\"value\":" + !autoDeploy + "}", 404);
        Assert.assertTrue(client.getResponseBody().contains("ATTRIBUTE_NOT_FOUND"));
        Assert.assertEquals(Boolean.valueOf(autoDeploy), Boolean.valueOf(host.getAutoDeploy()));

        // A child for the host.
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + aliasId + "\",\"type\":\"context\",\"path\":\"/viaalias\"}", 400);
        Assert.assertTrue(client.getResponseBody().contains("BAD_PARENT"));
        Assert.assertNull(host.findChild("/viaalias"));
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + aliasId + "\",\"type\":\"alias\",\"alias\":\"second.alias-host.test\"}", 400);
        Assert.assertTrue(client.getResponseBody().contains("BAD_PARENT"));
        Assert.assertArrayEquals(new String[] { "www.alias-host.test" }, host.findAliases());

        // The alias itself can be removed, and that removes the name only.
        remove(client, token, aliasId, 200);
        Assert.assertEquals(0, host.findAliases().length);
        Assert.assertSame(host, getTomcatInstance().getEngine().findChild("alias-host.test"));
        Assert.assertEquals(LifecycleState.STARTED, host.getState());

        client.disconnect();
    }


    /*
     * The host of this web application refuses to be stopped. An alias of that host must not be a way around it.
     */
    @Test
    public void testAliasOfOwnHostCannotStopIt() throws Exception {
        setup();

        Host host = getTomcatInstance().getHost();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String hostId = hostIdOf(selfContextId(fetchTree(client)));
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + hostId + "\",\"type\":\"alias\",\"alias\":\"alias.manager2.test\"}", 200);
        String aliasId = hostId + "/alias/alias.manager2.test";

        request(client, "POST", MANAGER2 + "/api/config/lifecycle", token,
                "{\"id\":\"" + hostId + "\",\"op\":\"stop\"}", 403);
        Assert.assertTrue(client.getResponseBody().contains("SELF_COMPONENT"));

        request(client, "POST", MANAGER2 + "/api/config/lifecycle", token,
                "{\"id\":\"" + aliasId + "\",\"op\":\"stop\"}", 400);
        Assert.assertTrue(client.getResponseBody().contains("NOT_A_LIFECYCLE"));
        Assert.assertEquals(LifecycleState.STARTED, host.getState());

        // This web application still answers, here to the removal of the alias.
        remove(client, token, aliasId, 200);
        Assert.assertEquals(0, host.findAliases().length);

        client.disconnect();
    }


    /*
     * A name leads to one host. Tomcat keeps host names and aliases in lower case and maps each name once: an alias
     * that is taken is skipped without an error when it is added, and it is removed from the mapping whoever owns it.
     * An alias that was "added" to a second host was therefore shown there without ever leading to it, and removing
     * it took the name away from the host that had it.
     */
    /*
     * As on the Hosts page: a name that no request can ask for is no name of a host. Any text was taken as the name of
     * a host, and nearly any as an alias.
     */
    @Test
    public void testNameOfAHostIsOneThatARequestCanHave() throws Exception {
        setup();
        Engine engine = getTomcatInstance().getEngine();
        Host localhost = getTomcatInstance().getHost();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String localhostId = hostIdOf(selfContextId(fetchTree(client)));
        String engineId = localhostId.substring(0, localhostId.lastIndexOf("/host/"));
        String add = "{\"parent\":\"" + engineId + "\",\"type\":\"host\",\"name\":\"";

        for (String name : new String[] { "http://name.test", "name.test:8080", "my name.test", "name.test/shop", "",
                ".", "..", "name..test", "-name.test" }) {
            addAlias(client, token, localhostId, name, 400);
            Assert.assertEquals("INVALID_NAME", parseObject(client.getResponseBody()).get("error"));
            request(client, "POST", MANAGER2 + "/api/config/child", token, add + name + "\"}", 400);
            Assert.assertEquals("INVALID_NAME", parseObject(client.getResponseBody()).get("error"));
            Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("such as shop.example.com"));
            // (An empty text in a list is left out.)
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    add + "name.test\",\"aliases\":[\"" + (name.isEmpty() ? "*" : name) + "\"]}", 400);
            Assert.assertEquals("INVALID_NAME", parseObject(client.getResponseBody()).get("error"));
        }
        // All the names of a domain are an alias, and not a name.
        request(client, "POST", MANAGER2 + "/api/config/child", token, add + "*.name.test\"}", 400);
        Assert.assertEquals(0, localhost.findAliases().length);
        Assert.assertEquals(1, engine.findChildren().length);
        addAlias(client, token, localhostId, "*.name.test", 200);
        Assert.assertEquals(List.of("*.name.test"), List.of(localhost.findAliases()));

        client.disconnect();
    }


    @Test
    public void testAliasIsANameOfOneHost() throws Exception {
        setup();
        Host localhost = getTomcatInstance().getHost();
        StandardHost other = new StandardHost();
        other.setName("other.alias.test");
        getTomcatInstance().getEngine().addChild(other);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String localhostId = hostIdOf(selfContextId(fetchTree(client)));
        String engineId = localhostId.substring(0, localhostId.lastIndexOf("/host/"));
        String otherId = engineId + "/host/other.alias.test";

        // An alias is stored in lower case, and the answer names it as it is stored.
        addAlias(client, token, localhostId, "WWW.Shared.Test", 200);
        Assert.assertTrue(client.getResponseBody().contains("[www.shared.test]"));
        Assert.assertEquals(List.of("www.shared.test"), List.of(localhost.findAliases()));

        // The same name again, in any spelling, on the same host or on another one.
        for (String again : new String[] { "www.shared.test", "WWW.SHARED.TEST" }) {
            for (String hostId : new String[] { localhostId, otherId }) {
                addAlias(client, token, hostId, again, 409);
                Map<String, Object> answer = parseObject(client.getResponseBody());
                Assert.assertEquals("DUPLICATE", answer.get("error"));
                Assert.assertTrue(String.valueOf(answer.get("message")).contains("localhost"));
            }
        }
        // The name of a host is taken as well: of another host, and the host's own.
        addAlias(client, token, localhostId, "Other.Alias.Test", 409);
        addAlias(client, token, localhostId, "localhost", 409);
        Assert.assertEquals(List.of("www.shared.test"), List.of(localhost.findAliases()));
        Assert.assertEquals(List.of(), List.of(other.findAliases()));

        // A new host cannot take the name either: not as its name, not as one of its aliases.
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + engineId + "\",\"type\":\"host\",\"name\":\"www.shared.test\"}", 409);
        request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + engineId +
                "\",\"type\":\"host\",\"name\":\"third.alias.test\",\"aliases\":[\"a.third.test\",\"WWW.shared.test\"]}", 409);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"DUPLICATE\""));
        Assert.assertNull(getTomcatInstance().getEngine().findChild("third.alias.test"));
        Assert.assertNull(getTomcatInstance().getEngine().findChild("www.shared.test"));

        // Moving the name: it is removed from the host that has it, and then the other host takes it.
        remove(client, token, localhostId + "/alias/www.shared.test", 200);
        addAlias(client, token, otherId, "www.shared.test", 200);
        Assert.assertEquals(List.of(), List.of(localhost.findAliases()));
        Assert.assertEquals(List.of("www.shared.test"), List.of(other.findAliases()));
        Assert.assertSame(other, hostReachedAs("www.shared.test"));

        // Two hosts that list the same alias: a configuration file can say so. The name leads to the host that was
        // given it first, and removing it from the other host leaves that as it is.
        other.addAlias("both.alias.test");
        localhost.addAlias("both.alias.test");
        Assert.assertSame(other, hostReachedAs("both.alias.test"));
        remove(client, token, localhostId + "/alias/both.alias.test", 200);
        Assert.assertEquals(List.of(), List.of(localhost.findAliases()));
        Assert.assertTrue(List.of(other.findAliases()).contains("both.alias.test"));
        Assert.assertSame(other, hostReachedAs("both.alias.test"));

        client.disconnect();
    }


    /*
     * The host that a request with this host name is sent to: the answer of the mapper of the service, which is what
     * routes the requests. A name that no host has leads to the default host.
     */
    private Host hostReachedAs(String name) throws Exception {
        MessageBytes host = MessageBytes.newInstance();
        host.setString(name);
        MessageBytes uri = MessageBytes.newInstance();
        uri.setString("/");
        MappingData mapping = new MappingData();
        getTomcatInstance().getService().getMapper().map(host, uri, null, mapping);
        return mapping.host;
    }


    /*
     * An application that could not be deployed, because its context file cannot be read, is kept by its host as a
     * placeholder that has a name and a state and none of the parts of an application. One of them made the whole
     * tree answer with a server error, and with it the Configuration page.
     */
    @Test
    public void testApplicationThatCouldNotBeDeployed() throws Exception {
        setup();
        storeConf();

        // The way the deployer of a host leaves an application that it could not deploy.
        Host host = getTomcatInstance().getHost();
        FailedContext broken = new FailedContext();
        broken.setName("/broken");
        broken.setPath("/broken");
        broken.setDocBase("broken");
        String contextFile = new File(host.getConfigBaseFile(), "broken.xml").toURI().toURL().toString();
        broken.setConfigFile(new File(host.getConfigBaseFile(), "broken.xml").toURI().toURL());
        try {
            host.addChild(broken);
            Assert.fail("The placeholder does not start");
        } catch (IllegalStateException e) {
            // It stays with the host, in the state FAILED.
        }
        Assert.assertSame(broken, host.findChild("/broken"));

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        // The tree lists it, with its state and without parts, next to the applications that run.
        Map<String, Object> tree = fetchTree(client);
        String selfId = selfContextId(tree);
        String brokenId = hostIdOf(selfId) + "/context/+broken";
        Map<String, Object> entry = findChildById(tree, brokenId);
        Assert.assertNotNull(entry);
        Assert.assertEquals("/broken", entry.get("name"));
        Assert.assertEquals("FAILED", entry.get("state"));
        Assert.assertEquals(List.of(), entry.get("children"));
        Assert.assertFalse(getList(findChildById(tree, selfId), "children").isEmpty());

        // Its detail is what the deployer knows about it. Nothing of it can be changed or operated.
        Map<String, Object> detail = fetchNode(client, brokenId);
        Assert.assertEquals("FAILED", detail.get("state"));
        Assert.assertNull(detail.get("lifecycle"));
        Assert.assertEquals(Boolean.FALSE, detail.get("acceptsListener"));
        Assert.assertEquals(4, getList(detail, "properties").size());
        Assert.assertEquals("/broken", findProperty(detail, "path").get("value"));
        Assert.assertEquals("broken", findProperty(detail, "docBase").get("value"));
        Assert.assertEquals(contextFile, findProperty(detail, "configFile").get("value"));
        Assert.assertEquals(Boolean.FALSE, findProperty(detail, "configFile").get("writable"));

        // There is nothing below it.
        for (String part : new String[] { "/valve/0", "/listener/0", "/namingResources/0", "/manager/0" }) {
            request(client, "GET", MANAGER2 + "/api/config/node/" + brokenId + part, null, null, 404);
        }

        // It is not started, stopped, changed or given parts, and the answer says why.
        String[][] refused = {
                { "lifecycle", "{\"id\":\"" + brokenId + "\",\"op\":\"start\"}", "NOT_DEPLOYED" },
                { "lifecycle", "{\"id\":\"" + brokenId + "\",\"op\":\"stop\"}", "NOT_DEPLOYED" },
                { "lifecycle", "{\"id\":\"" + brokenId + "\",\"op\":\"restart\"}", "NOT_DEPLOYED" },
                { "attribute", "{\"id\":\"" + brokenId + "\",\"name\":\"docBase\",\"value\":\"other\"}", "READ_ONLY" },
                { "child", "{\"parent\":\"" + brokenId +
                        "\",\"type\":\"valve\",\"className\":\"org.apache.catalina.valves.RemoteIpValve\"}",
                        "NOT_DEPLOYED" },
                { "child", "{\"parent\":\"" + brokenId +
                        "\",\"type\":\"listener\",\"className\":\"org.apache.catalina.core.ThreadLocalLeakPreventionListener\"}",
                        "NOT_DEPLOYED" },
                { "child", "{\"parent\":\"" + brokenId + "\",\"type\":\"manager\"}", "NOT_DEPLOYED" } };
        for (String[] change : refused) {
            request(client, "POST", MANAGER2 + "/api/config/" + change[0], token, change[1], 400);
            Assert.assertEquals(change[1], change[2], parseObject(client.getResponseBody()).get("error"));
        }
        Assert.assertEquals(LifecycleState.FAILED, broken.getState());
        Assert.assertEquals("broken", broken.getDocBase());

        // The configuration is shown and saved without it.
        request(client, "GET", MANAGER2 + "/api/config/store/preview", null, null, 200);
        Assert.assertFalse(client.getResponseBody().contains("broken"));
        request(client, "POST", MANAGER2 + "/api/config/store", token, "{}", 200);
        Assert.assertFalse(new File(host.getConfigBaseFile(), "broken.xml").exists());

        // It can be removed.
        request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                "{\"id\":\"" + brokenId + "\",\"confirm\":\"/broken\"}", 200);
        Assert.assertNull(host.findChild("/broken"));
        Assert.assertNull(findChildById(fetchTree(client), brokenId));

        client.disconnect();
    }


    /*
     * The id of a node is made of the names on the way to it. A slash in a name is written as a plus sign, because
     * the server refuses an encoded slash in an address. A space was written as a plus sign as well, and read back as
     * a slash: a servlet named "Faces Servlet" was looked for as "Faces/Servlet", and it and everything about it
     * answered 404. An application at "/my app" was looked for at "/my/app", which can be another application.
     */
    @Test
    public void testNamesWithSpaces() throws Exception {
        setup();
        Tomcat tomcat = getTomcatInstance();
        Context spaced = tomcat.addContext("/my app", null);
        Tomcat.addServlet(spaced, "Faces Servlet", new DefaultServlet());
        Tomcat.addServlet(spaced, "a+b", new DefaultServlet());
        Context nested = tomcat.addContext("/my/app", null);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        Map<String, Object> hostNode = localhostNode(fetchTree(client));
        Map<String, Object> spacedNode = findChild(hostNode, "context", "/my app");
        Assert.assertNotNull(spacedNode);
        String spacedId = (String) spacedNode.get("id");
        Map<String, Object> nestedNode = findChild(hostNode, "context", "/my/app");
        Assert.assertNotEquals(spacedId, nestedNode.get("id"));

        // Each id of the tree leads to its own node, in the address of a request and in the body of one.
        Map<String, Object> servletNode = findChild(spacedNode, "wrapper", "Faces Servlet");
        Map<String, Object> plusNode = findChild(spacedNode, "wrapper", "a+b");
        for (Map<String, Object> node : List.of(spacedNode, nestedNode, servletNode, plusNode)) {
            String id = (String) node.get("id");
            request(client, "GET", MANAGER2 + "/api/config/node/" + inAddress(id), null, null, 200);
            Map<String, Object> detail = parseObject(client.getResponseBody());
            Assert.assertEquals(id, detail.get("id"));
            Assert.assertEquals(node.get("name"), detail.get("name"));
        }
        int timeout = nested.getSessionTimeout();
        request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                "{\"id\":\"" + spacedId + "\",\"name\":\"sessionTimeout\",\"value\":" + (timeout + 3) + "}", 200);
        Assert.assertEquals(timeout + 3, spaced.getSessionTimeout());
        Assert.assertEquals(timeout, nested.getSessionTimeout());

        // And the removal of the one leaves the other.
        request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                "{\"id\":\"" + spacedId + "\",\"confirm\":\"/my app\"}", 200);
        Assert.assertNull(tomcat.getHost().findChild("/my app"));
        Assert.assertSame(nested, tomcat.getHost().findChild("/my/app"));

        client.disconnect();
    }


    /*
     * An id as the page puts it into the address of a request: each part of it percent-encoded.
     */
    private static String inAddress(String id) {
        StringBuilder address = new StringBuilder();
        for (String part : id.split("/")) {
            if (!address.isEmpty()) {
                address.append('/');
            }
            address.append(URLEncoder.encode(part, StandardCharsets.UTF_8).replace("+", "%20"));
        }
        return address.toString();
    }


    private void addAlias(SimpleHttpClient client, String token, String hostId, String alias, int expectedStatus)
            throws Exception {
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + hostId + "\",\"type\":\"alias\",\"alias\":\"" + alias + "\"}", expectedStatus);
    }


    @Test
    public void testAttributeRoundTripAndGuards() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String ctxId = selfContextId(fetchTree(client));

        // Read the current (writable) sessionTimeout of the self context.
        request(client, "GET", MANAGER2 + "/api/config/node/" + ctxId, null, null, 200);
        Map<String, Object> node = parseObject(client.getResponseBody());
        Number original = getInt(findProperty(node, "sessionTimeout").get("value"));
        Assert.assertNotNull("Expected a sessionTimeout property", original);

        // Update it and read it back.
        int updated = original.intValue() + 1;
        request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                "{\"id\":\"" + ctxId + "\",\"name\":\"sessionTimeout\",\"value\":" + updated + "}", 200);
        Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));
        request(client, "GET", MANAGER2 + "/api/config/node/" + ctxId, null, null, 200);
        node = parseObject(client.getResponseBody());
        Assert.assertEquals(updated, getInt(findProperty(node, "sessionTimeout").get("value")).intValue());

        // Restore the original value.
        request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                "{\"id\":\"" + ctxId + "\",\"name\":\"sessionTimeout\",\"value\":" + original + "}", 200);

        // Guards ----------------------------------------------------------------

        // A read-only attribute is rejected.
        request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                "{\"id\":\"server\",\"name\":\"portWithOffset\",\"value\":8005}", 400);
        Assert.assertTrue(client.getResponseBody().contains("READ_ONLY"));

        // An unknown attribute is reported.
        request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                "{\"id\":\"server\",\"name\":\"noSuchAttribute\",\"value\":1}", 404);
        Assert.assertTrue(client.getResponseBody().contains("ATTRIBUTE_NOT_FOUND"));

        // A value that does not convert to the attribute type is rejected.
        request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                "{\"id\":\"" + ctxId + "\",\"name\":\"sessionTimeout\",\"value\":\"not-a-number\"}", 400);
        Assert.assertTrue(client.getResponseBody().contains("INVALID_VALUE"));

        // The name/path of the self context cannot be changed. The
        // self-component guard takes precedence over the risky-attribute
        // confirmation, with or without a confirm.
        request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                "{\"id\":\"" + ctxId + "\",\"name\":\"path\",\"value\":\"/renamed\"}", 403);
        Assert.assertTrue(client.getResponseBody().contains("SELF_COMPONENT"));
        request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                "{\"id\":\"" + ctxId + "\",\"name\":\"path\",\"value\":\"/renamed\",\"confirm\":\"/manager2\"}", 403);
        Assert.assertTrue(client.getResponseBody().contains("SELF_COMPONENT"));

        client.disconnect();
    }


    /**
     * Add a context to the default host the way the deployer does it for a directory or a WAR of the appBase: the base
     * name {@code app##2} gives a context with the name {@code /app##2}, the path {@code /app} and the version
     * {@code 2}.
     *
     * @param baseName  The base name of the web application
     *
     * @return The context, which is started
     */
    private Context addDeployed(String baseName) {
        ContextName cn = new ContextName(baseName, false);
        Context context = new StandardContext();
        context.setName(cn.getName());
        context.setPath(cn.getPath());
        context.setWebappVersion(cn.getVersion());
        context.addLifecycleListener(new Tomcat.FixContextListener());
        getTomcatInstance().getHost().addChild(context);
        return context;
    }


    private static Map<String, Object> localhostNode(Map<String, Object> tree) {
        Map<String, Object> service = firstChildOfType(tree, "service");
        Assert.assertNotNull("Expected a service", service);
        Map<String, Object> engine = firstChildOfType(service, "engine");
        Assert.assertNotNull("Expected an engine", engine);
        Map<String, Object> host = findChild(engine, "host", "localhost");
        Assert.assertNotNull("Expected the localhost host", host);
        return host;
    }


    /**
     * The context nodes of a host for one context path: the context without a version and each of the versions.
     *
     * @param hostNode  The node of the host
     * @param path      The context path, {@code /} for the root context
     *
     * @return The context nodes, in the order of the tree
     */
    private static List<Map<String, Object>> contextsWithPath(Map<String, Object> hostNode, String path) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object child : getList(hostNode, "children")) {
            @SuppressWarnings("unchecked")
            Map<String, Object> node = (Map<String, Object>) child;
            String name = (String) node.get("name");
            if ("context".equals(node.get("type")) && (path.equals(name) || name.startsWith(path + "##"))) {
                result.add(node);
            }
        }
        return result;
    }


    /**
     * Fetch the detail of a node like the page does it: each segment of the id is percent encoded once more to build
     * the request path, so that the id reaches the servlet unchanged once the container has decoded the path.
     *
     * @param client    The client to use
     * @param id        The id of the node, as found in the tree
     *
     * @return The parsed node detail
     *
     * @throws Exception If the node cannot be fetched
     */
    private Map<String, Object> fetchNodeLikeThePage(SimpleHttpClient client, String id) throws Exception {
        StringBuilder path = new StringBuilder(MANAGER2 + "/api/config/node");
        for (String segment : id.split("/")) {
            path.append('/').append(URLEncoder.encode(segment, StandardCharsets.UTF_8));
        }
        request(client, "GET", path.toString(), null, null, 200);
        return parseObject(client.getResponseBody());
    }


    /*
     * An id with a part that cannot be read as one (a percent sign that is not the beginning of an encoded
     * character) is the id of nothing: 404, for reading and for a change. It was an exception that nothing caught,
     * answered with the error page of the server.
     */
    @Test
    public void testIdThatCannotBeReadIsNotFound() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        String engineId = (String) firstChildOfType(firstChildOfType(fetchTree(client), "service"), "engine").get("id");

        request(client, "GET", MANAGER2 + "/api/config/node/" + engineId + "/host/%25zz", null, null, 404);
        Assert.assertEquals("NOT_FOUND", parseObject(client.getResponseBody()).get("error"));
        request(client, "POST", MANAGER2 + "/api/config/lifecycle", token,
                "{\"id\":\"" + engineId + "/host/%zz\",\"op\":\"stop\"}", 404);
        Assert.assertEquals("NOT_FOUND", parseObject(client.getResponseBody()).get("error"));

        client.disconnect();
    }


    /*
     * A node has one id, the one that the tree gives it. Several ids led to the same node: whatever followed the
     * name of an alias was not looked at, a service was accepted after any beginning, the engine of a service under
     * any name, the cluster of a container under any number, and a position in more than one spelling. Nothing
     * followed from it, because what is allowed is decided by the component and not by the id; an id that went on
     * after an alias had once been one more way to reach the host.
     */
    @Test
    public void testANodeHasOneId() throws Exception {
        setup();
        getTomcatInstance().getHost().addAlias("www.one-id.test");

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        Map<String, Object> service = firstChildOfType(fetchTree(client), "service");
        String serviceId = (String) service.get("id");
        String engineId = (String) firstChildOfType(service, "engine").get("id");
        String hostId = (String) localhostNode(fetchTree(client)).get("id");
        String aliasId = hostId + "/alias/www.one-id.test";

        // The ids of the tree
        for (String id : new String[] { serviceId, engineId, hostId, aliasId, engineId + "/valve/0" }) {
            fetchNode(client, id);
        }
        // What used to lead to the same nodes
        for (String id : new String[] { aliasId + "/valve/0", aliasId + "/alias/www.one-id.test",
                aliasId + "/context/+manager2", engineId + "/service/" + service.get("name"),
                hostId + "/service/" + service.get("name"), serviceId + "/engine/another-name",
                engineId + "/valve/00", engineId + "/valve/+0", engineId + "/valve/-0" }) {
            request(client, "GET", MANAGER2 + "/api/config/node/" + id, null, null, 404);
            Assert.assertEquals(id, "NOT_FOUND", parseObject(client.getResponseBody()).get("error"));
            request(client, "POST", MANAGER2 + "/api/config/lifecycle", token,
                    "{\"id\":\"" + id + "\",\"op\":\"stop\"}", 404);
            Assert.assertEquals(id, "NOT_FOUND", parseObject(client.getResponseBody()).get("error"));
        }

        client.disconnect();
    }


    /*
     * The page leaves out what Tomcat adds to a component by itself, and has to be told which listeners these are. One
     * that was configured is not among them.
     */
    @Test
    public void testListenersThatTomcatAddsItself() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String contextId = selfContextId(fetchTree(client));
        request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + contextId +
                "\",\"type\":\"listener\"," +
                "\"className\":\"org.apache.catalina.core.JreMemoryLeakPreventionListener\"}", 200);

        Map<String, Object> context = findChildById(fetchTree(client), contextId);
        Assert.assertNull(findChild(context, "listener", "JreMemoryLeakPreventionListener").get("internal"));
        Assert.assertEquals(Boolean.TRUE, findChild(context, "listener", "MapperListener").get("internal"));

        client.disconnect();
    }


    /*
     * Many parts are found by their position, which is that of another part after one before it was removed. The mark of
     * a part stays the same, and the tree has it as well, so that the page can follow a part.
     */
    @Test
    public void testMarksFollowTheParts() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String hostId = hostIdOf(selfContextId(fetchTree(client)));
        for (String child : new String[] { "\"type\":\"alias\",\"alias\":\"one.test\"",
                "\"type\":\"alias\",\"alias\":\"two.test\"",
                "\"type\":\"valve\",\"className\":\"org.apache.catalina.valves.RemoteIpValve\"",
                "\"type\":\"valve\",\"className\":\"org.apache.catalina.valves.StuckThreadDetectionValve\"" }) {
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + hostId + "\"," + child + "}", 200);
        }
        Map<String, Object> tree = fetchTree(client);
        Assert.assertTrue(checkMarks(client, tree) > 20);

        Map<String, Object> host = findChildById(tree, hostId);
        Assert.assertNotEquals(findChild(host, "alias", "one.test").get("ref"),
                findChild(host, "alias", "two.test").get("ref"));
        Map<String, Object> second = findChild(host, "valve", "StuckThreadDetectionValve");
        remove(client, token, (String) findChild(host, "valve", "RemoteIpValve").get("id"), 200);
        Map<String, Object> moved =
                findChild(findChildById(fetchTree(client), hostId), "valve", "StuckThreadDetectionValve");
        Assert.assertNotEquals(second.get("id"), moved.get("id"));
        Assert.assertEquals(second.get("ref"), moved.get("ref"));

        client.disconnect();
    }
}
