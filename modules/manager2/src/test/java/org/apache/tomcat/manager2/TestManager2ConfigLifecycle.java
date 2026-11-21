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

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import jakarta.servlet.ServletException;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.Lifecycle;
import org.apache.catalina.LifecycleException;
import org.apache.catalina.LifecycleListener;
import org.apache.catalina.LifecycleState;
import org.apache.catalina.Realm;
import org.apache.catalina.Server;
import org.apache.catalina.Valve;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.core.StandardThreadExecutor;
import org.apache.catalina.mapper.MapperListener;
import org.apache.catalina.realm.LockOutRealm;
import org.apache.catalina.realm.MemoryRealm;
import org.apache.catalina.startup.SimpleHttpClient;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.valves.ValveBase;

/**
 * Lifecycle operations (start / stop / restart) and realm configuration through the manager2 configuration API.
 */
public class TestManager2ConfigLifecycle extends Manager2ConfigTestBase {

    @Test
    public void testLifecycle() throws Exception {
        setup(true);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String serviceId = null;
        String hostId = null;
        String contextId = null;

        try {
            // A throw-away service that never hosts this web application.
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"server\",\"type\":\"service\",\"name\":\"LifecycleSvc\"}", 200);
            Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));
            serviceId = "server/service/LifecycleSvc";
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + serviceId + "/engine/LifecycleSvc\"," +
                            "\"type\":\"host\",\"name\":\"lifecycle-host\"}", 200);
            hostId = serviceId + "/engine/LifecycleSvc/host/lifecycle-host";
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + hostId + "\",\"type\":\"context\",\"path\":\"/lifecycle\"}", 200);
            contextId = hostId + "/context/+lifecycle";

            // The node detail flags -------------------------------------
            //
            // The components that route this web application are reported
            // as affecting it. Their ids are derived from the id of the
            // self context (server/service/{s}/engine/{e}/host/{h}/
            // context/{p}). The server is not one of them: it offers no
            // lifecycle operations (testServerHasNoLifecycleOperations).
            String selfCtxId = selfContextId(fetchTree(client));
            int ctxIx = selfCtxId.lastIndexOf("/context/");
            String selfHostId = selfCtxId.substring(0, ctxIx);
            int hostIx = selfHostId.lastIndexOf("/host/");
            String selfEngineId = selfHostId.substring(0, hostIx);
            int engIx = selfEngineId.lastIndexOf("/engine/");
            String selfServiceId = selfEngineId.substring(0, engIx);
            String selfConnectorId = selfServiceId + "/connector/0";
            for (String id : new String[] { selfServiceId, selfEngineId, selfHostId, selfCtxId,
                    selfConnectorId }) {
                Map<String, Object> node = fetchNode(client, id);
                Assert.assertEquals(Boolean.TRUE, node.get("lifecycle"));
                Assert.assertEquals("Expected " + id + " to affect this web application",
                        Boolean.TRUE, node.get("affectsSelf"));
            }
            // A wrapper of the context that runs this web application
            // affects it as well.
            Map<String, Object> selfWrapper = firstChildOfType(fetchNode(client, selfCtxId), "wrapper");
            Assert.assertNotNull(selfWrapper);
            Map<String, Object> wrapperNode = fetchNode(client, (String) selfWrapper.get("id"));
            Assert.assertEquals(Boolean.TRUE, wrapperNode.get("lifecycle"));
            Assert.assertEquals(Boolean.TRUE, wrapperNode.get("affectsSelf"));

            // The throw-away components are lifecycles as well, but they
            // do not affect this web application.
            for (String id : new String[] { serviceId, hostId, contextId }) {
                Map<String, Object> node = fetchNode(client, id);
                Assert.assertEquals(Boolean.TRUE, node.get("lifecycle"));
                Assert.assertNull("Expected " + id + " not to affect this web application",
                        node.get("affectsSelf"));
            }
            // A valve is a lifecycle as well (ValveBase extends
            // LifecycleBase).
            Map<String, Object> valveNode = fetchNode(client, selfCtxId + "/valve/0");
            Assert.assertEquals(Boolean.TRUE, valveNode.get("lifecycle"));
            Assert.assertNull(valveNode.get("affectsSelf"));

            // A component without a lifecycle (a JNDI entry) does not
            // report the flag at all.
            String envId = selfCtxId + "/namingResources/0/environment/lcenv";
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + selfCtxId + "/namingResources/0\",\"type\":\"environment\"," +
                            "\"name\":\"lcenv\",\"jndiType\":\"java.lang.String\",\"value\":\"x\"}",
                    200);
            Map<String, Object> envNode = fetchNode(client, envId);
            Assert.assertNull(envNode.get("lifecycle"));

            // Guards: a start or stop of a component that affects this
            // web application is refused (a restart is not - but it is
            // not exercised here, as it would restart the very server
            // that serves this test).
            for (String id : new String[] { selfServiceId, selfEngineId, selfHostId, selfCtxId, selfConnectorId,
                    (String) selfWrapper.get("id") }) {
                request(client, "POST", MANAGER2 + "/api/config/lifecycle", token,
                        "{\"id\":\"" + id + "\",\"op\":\"stop\"}", 403);
                Assert.assertTrue(client.getResponseBody().contains("SELF_COMPONENT"));
                request(client, "POST", MANAGER2 + "/api/config/lifecycle", token,
                        "{\"id\":\"" + id + "\",\"op\":\"start\"}", 403);
                Assert.assertTrue(client.getResponseBody().contains("SELF_COMPONENT"));
            }

            // Stop / start / restart of a component that does not affect
            // this web application.
            //
            // Stop.
            request(client, "POST", MANAGER2 + "/api/config/lifecycle", token,
                    "{\"id\":\"" + contextId + "\",\"op\":\"stop\"}", 200);
            Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));
            Map<String, Object> ctx = fetchNode(client, contextId);
            Assert.assertEquals("STOPPED", ctx.get("state"));
            // A second stop is a (reported) no-op.
            request(client, "POST", MANAGER2 + "/api/config/lifecycle", token,
                    "{\"id\":\"" + contextId + "\",\"op\":\"stop\"}", 200);
            Assert.assertTrue(client.getResponseBody().contains("already stopped"));
            // Start.
            request(client, "POST", MANAGER2 + "/api/config/lifecycle", token,
                    "{\"id\":\"" + contextId + "\",\"op\":\"start\"}", 200);
            Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));
            ctx = fetchNode(client, contextId);
            Assert.assertEquals("STARTED", ctx.get("state"));
            // A second start is a (reported) no-op.
            request(client, "POST", MANAGER2 + "/api/config/lifecycle", token,
                    "{\"id\":\"" + contextId + "\",\"op\":\"start\"}", 200);
            Assert.assertTrue(client.getResponseBody().contains("already running"));
            // Restart (stop followed by start).
            request(client, "POST", MANAGER2 + "/api/config/lifecycle", token,
                    "{\"id\":\"" + contextId + "\",\"op\":\"restart\"}", 200);
            Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));
            ctx = fetchNode(client, contextId);
            Assert.assertEquals("STARTED", ctx.get("state"));

            // Guards: an unknown operation and a component without a
            // lifecycle are rejected.
            request(client, "POST", MANAGER2 + "/api/config/lifecycle", token,
                    "{\"id\":\"" + contextId + "\",\"op\":\"bogus\"}", 400);
            Assert.assertTrue(client.getResponseBody().contains("INVALID_OP"));
            request(client, "POST", MANAGER2 + "/api/config/lifecycle", token,
                    "{\"id\":\"" + envId + "\",\"op\":\"stop\"}", 400);
            Assert.assertTrue(client.getResponseBody().contains("NOT_A_LIFECYCLE"));

            // Remove the throw-away components (leaves first).
            request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                    "{\"id\":\"" + envId + "\",\"confirm\":\"lcenv\"}", 200);
            request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                    "{\"id\":\"" + contextId + "\",\"confirm\":\"/lifecycle\"}", 200);
            request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                    "{\"id\":\"" + hostId + "\",\"confirm\":\"lifecycle-host\"}", 200);
            request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                    "{\"id\":\"" + serviceId + "\",\"confirm\":\"LifecycleSvc\"}", 200);
        } finally {
            cleanup(client, token, serviceId, hostId, contextId, null, null, null, null, null);
        }

        client.disconnect();
    }


    /*
     * The server cannot be restarted from inside. Stopping it is what a standalone Tomcat waits for to end its process,
     * so the process ends instead of coming back. The server therefore offers none of the lifecycle operations.
     */
    @Test
    public void testServerHasNoLifecycleOperations() throws Exception {
        setup();

        // What the server goes through from here on. It fires a periodic event on its own, which says nothing here.
        List<String> events = new CopyOnWriteArrayList<>();
        LifecycleListener listener = event -> {
            if (!Lifecycle.PERIODIC_EVENT.equals(event.getType())) {
                events.add(event.getType());
            }
        };
        Server server = getTomcatInstance().getServer();
        server.addLifecycleListener(listener);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        try {
            // The node detail does not announce the operations, which is what keeps their buttons off the page.
            Map<String, Object> serverNode = fetchNode(client, "server");
            Assert.assertNull(serverNode.get("lifecycle"));
            Assert.assertNull(serverNode.get("affectsSelf"));

            // A request for one of them is refused, a restart included, and the answer says why.
            for (String op : new String[] { "stop", "start", "restart" }) {
                request(client, "POST", MANAGER2 + "/api/config/lifecycle", token,
                        "{\"id\":\"server\",\"op\":\"" + op + "\"}", 400);
                Map<String, Object> answer = parseObject(client.getResponseBody());
                Assert.assertEquals("Unexpected answer to " + op, "SERVER_COMPONENT", answer.get("error"));
                Assert.assertNotNull("Expected a message with the refusal of " + op, answer.get("message"));
            }

            // The server was refused before anything was stopped, and it is still running.
            Assert.assertEquals(Collections.emptyList(), events);
            Assert.assertEquals("STARTED", fetchNode(client, "server").get("state"));
        } finally {
            server.removeLifecycleListener(listener);
        }

        client.disconnect();
    }


    @SuppressWarnings("unchecked")
    @Test
    public void testRealm() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String hostId = null;
        String ctxId = null;
        try {
            // Display --------------------------------------------------

            Map<String, Object> tree = fetchTree(client);
            Map<String, Object> service = firstChildOfType(tree, "service");
            Map<String, Object> engine = firstChildOfType(service, "engine");
            String engineId = (String) engine.get("id");
            Map<String, Object> hostNode = findChild(engine, "host", "localhost");
            hostId = (String) hostNode.get("id");

            // The engine has its own realm (see setup()) and it is shown
            // as a child of the engine.
            Map<String, Object> engineRealm = findChild(engine, "realm", "MemoryRealm");
            Assert.assertNotNull("Expected the engine realm", engineRealm);
            String engineRealmId = (String) engineRealm.get("id");
            Assert.assertEquals(engineId + "/realm/0", engineRealmId);

            // A container without its own realm does not show one (it
            // inherits the parent realm, which is not its child).
            Assert.assertNull("Expected no realm on the host", findChild(hostNode, "realm", "MemoryRealm"));

            // The node detail of a realm exposes its modeler properties.
            request(client, "GET", MANAGER2 + "/api/config/node/" + engineRealmId, null, null, 200);
            Map<String, Object> realmDetail = parseObject(client.getResponseBody());
            Assert.assertEquals("realm", realmDetail.get("type"));
            Assert.assertEquals("MemoryRealm", realmDetail.get("name"));
            Assert.assertEquals(Boolean.FALSE, realmDetail.get("acceptsSubRealm"));
            Assert.assertNotNull(findProperty(realmDetail, "allRolesMode"));

            // Add ------------------------------------------------------

            // A (sub) realm can only be added to a container or to a
            // combined realm. A plain realm does not accept sub realms.
            request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + engineRealmId +
                    "\",\"type\":\"realm\"," + "\"className\":\"org.apache.catalina.realm.MemoryRealm\"}", 400);
            Assert.assertTrue(client.getResponseBody().contains("BAD_PARENT"));
            // An unknown realm class is rejected.
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + hostId + "\",\"type\":\"realm\"," + "\"className\":\"org.example.NoSuchRealm\"}",
                    400);
            Assert.assertTrue(client.getResponseBody().contains("INVALID_CLASS"));

            // A realm can be added to a container ...
            request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + hostId +
                    "\",\"type\":\"realm\"," + "\"className\":\"org.apache.catalina.realm.MemoryRealm\"}", 200);
            Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));
            // ...but a container holds at most one realm of its own.
            request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + hostId +
                    "\",\"type\":\"realm\"," + "\"className\":\"org.apache.catalina.realm.MemoryRealm\"}", 409);
            Assert.assertTrue(client.getResponseBody().contains("DUPLICATE"));

            tree = fetchTree(client);
            hostNode = findChild(firstChildOfType(firstChildOfType(tree, "service"), "engine"), "host", "localhost");
            Map<String, Object> hostRealm = findChild(hostNode, "realm", "MemoryRealm");
            Assert.assertNotNull("Expected the host realm", hostRealm);
            String hostRealmId = (String) hostRealm.get("id");

            // Configure ------------------------------------------------

            // An attribute of the realm can be updated ...
            request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                    "{\"id\":\"" + hostRealmId + "\",\"name\":\"allRolesMode\"," + "\"value\":\"authOnly\"}", 200);
            Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));
            request(client, "GET", MANAGER2 + "/api/config/node/" + hostRealmId, null, null, 200);
            realmDetail = parseObject(client.getResponseBody());
            Assert.assertEquals("authOnly", findProperty(realmDetail, "allRolesMode").get("value"));
            // ...and an invalid value is rejected by the realm itself.
            request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                    "{\"id\":\"" + hostRealmId + "\",\"name\":\"allRolesMode\"," + "\"value\":\"bogus\"}", 400);
            Assert.assertTrue(client.getResponseBody().contains("SET_FAILED"));

            // Sub realms ------------------------------------------------

            // A context gets a combined realm (a LockOutRealm, which is a
            // CombinedRealm) with a sub realm.
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + hostId + "\",\"type\":\"context\"," + "\"path\":\"/realmapp\"}", 200);
            Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));
            tree = fetchTree(client);
            hostNode = findChild(firstChildOfType(firstChildOfType(tree, "service"), "engine"), "host", "localhost");
            ctxId = (String) findChild(hostNode, "context", "/realmapp").get("id");

            request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + ctxId +
                    "\",\"type\":\"realm\"," + "\"className\":\"org.apache.catalina.realm.LockOutRealm\"}", 200);
            Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));
            String ctxRealmId = ctxId + "/realm/0";
            String subRealmId = ctxRealmId + "/realm/0";

            // The combined realm is shown with its sub realms.
            tree = fetchTree(client);
            Map<String, Object> ctxNode = findChildById(tree, ctxId);
            Assert.assertNotNull("Expected the context in the tree", ctxNode);
            Map<String, Object> ctxRealm = findChild(ctxNode, "realm", "LockOutRealm");
            Assert.assertNotNull("Expected the context realm", ctxRealm);
            Map<String, Object> subRealm = findChild(ctxRealm, "realm", "MemoryRealm");
            Assert.assertNull("Expected no sub realm, yet", subRealm);

            // The node detail of a combined realm reports that it accepts
            // sub realms.
            request(client, "GET", MANAGER2 + "/api/config/node/" + ctxRealmId, null, null, 200);
            realmDetail = parseObject(client.getResponseBody());
            Assert.assertEquals(Boolean.TRUE, realmDetail.get("acceptsSubRealm"));

            // A sub realm can be added ...
            request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + ctxRealmId +
                    "\",\"type\":\"realm\"," + "\"className\":\"org.apache.catalina.realm.MemoryRealm\"}", 200);
            Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));
            // ...a second one, and both are shown.
            request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + ctxRealmId +
                    "\",\"type\":\"realm\"," + "\"className\":\"org.apache.catalina.realm.MemoryRealm\"}", 200);
            Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));
            tree = fetchTree(client);
            ctxNode = findChildById(tree, ctxId);
            ctxRealm = findChild(ctxNode, "realm", "LockOutRealm");
            Assert.assertEquals("Expected two sub realms", 2, ((List<Object>) ctxRealm.get("children")).size());
            Assert.assertNotNull(findChild(ctxRealm, "realm", "MemoryRealm"));

            // The sub realm's node detail resolves.
            request(client, "GET", MANAGER2 + "/api/config/node/" + subRealmId, null, null, 200);
            realmDetail = parseObject(client.getResponseBody());
            Assert.assertEquals("realm", realmDetail.get("type"));
            Assert.assertEquals("MemoryRealm", realmDetail.get("name"));
            Assert.assertEquals(Boolean.FALSE, realmDetail.get("acceptsSubRealm"));

            // The context was not deployed from server.xml and has no
            // configuration file, so the store gives it a new context file
            // instead of inlining it in server.xml. The combined realm and
            // its sub realms are part of that file, not of the server.xml.
            request(client, "GET", MANAGER2 + "/api/config/store/preview", null, null, 200);
            Map<String, Object> preview = parseObject(client.getResponseBody());
            String xml = (String) preview.get("xml");
            Assert.assertFalse(xml.contains("org.apache.catalina.realm.LockOutRealm"));
            List<Object> previewFiles = (List<Object>) preview.get("files");
            Assert.assertTrue("Expected a new context file for /realmapp: " + previewFiles,
                    previewFiles.stream().anyMatch(f -> String.valueOf(f).endsWith("realmapp.xml")));

            // Remove ---------------------------------------------------

            // A sub realm can be removed (and, with it, its effect).
            request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                    "{\"id\":\"" + subRealmId + "\",\"confirm\":\"MemoryRealm\"}", 200);
            Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));
            tree = fetchTree(client);
            ctxNode = findChildById(tree, ctxId);
            ctxRealm = findChild(ctxNode, "realm", "LockOutRealm");
            Assert.assertEquals("Expected one sub realm left", 1, ((List<Object>) ctxRealm.get("children")).size());

            // A directly attached realm can be removed when the container
            // falls back to a parent realm ...
            request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                    "{\"id\":\"" + ctxRealmId + "\",\"confirm\":\"LockOutRealm\"}", 200);
            Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));
            tree = fetchTree(client);
            Assert.assertNull("Expected no realm on the context",
                    findChild(findChildById(tree, ctxId), "realm", "LockOutRealm"));

            // ...but not when the container would be left without a realm.
            request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                    "{\"id\":\"" + engineRealmId + "\",\"confirm\":\"MemoryRealm\"}", 400);
            Assert.assertTrue(client.getResponseBody().contains("LAST_REALM"));

            // The host realm (the host falls back to the engine realm)
            // can be removed.
            request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                    "{\"id\":\"" + hostRealmId + "\",\"confirm\":\"MemoryRealm\"}", 200);
            Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));
        } finally {
            // Best effort cleanup (ignore failures, including assertion
            // errors: the failure of the test itself is reported).
            try {
                if (ctxId != null) {
                    request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                            "{\"id\":\"" + ctxId + "\",\"confirm\":\"/realmapp\"}", 200);
                }
            } catch (Throwable e) {
                // Best effort.
            }
            try {
                if (hostId != null) {
                    request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                            "{\"id\":\"" + hostId + "/realm/0\",\"confirm\":\"MemoryRealm\"}", 200);
                }
            } catch (Throwable e) {
                // Best effort.
            }
        }

        client.disconnect();
    }

    /*
     * A combined realm knows no user itself: it asks the realms inside it. The default configuration protects every
     * application with one (the lock out realm, around the realm of the users file). Its last sub realm must stay:
     * without it nobody can sign in, and the session of the user who removed it is refused from the next request on.
     */
    @Test
    public void testLastSubRealmCannotBeRemoved() throws Exception {
        setup();

        // The realm layout of the default server.xml.
        LockOutRealm lockOut = new LockOutRealm();
        lockOut.addRealm(new MemoryRealm());
        getTomcatInstance().getEngine().setRealm(lockOut);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        Map<String, Object> tree = fetchTree(client);
        String realmId = firstChildOfType(firstChildOfType(tree, "service"), "engine").get("id") + "/realm/0";
        Assert.assertEquals("LockOutRealm", fetchNode(client, realmId).get("name"));
        String subRealmId = realmId + "/realm/0";

        // The only sub realm cannot be removed, and the answer says why.
        request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                "{\"id\":\"" + subRealmId + "\",\"confirm\":\"MemoryRealm\"}", 400);
        Map<String, Object> answer = parseObject(client.getResponseBody());
        Assert.assertEquals("LAST_REALM", answer.get("error"));
        Assert.assertNotNull("Expected a message with the refusal", answer.get("message"));
        Assert.assertEquals(1, lockOut.getNestedRealms().length);

        // The user who asked is still let in, and so is a new login.
        Assert.assertEquals("MemoryRealm", fetchNode(client, subRealmId).get("name"));
        SimpleHttpClient second = new TestClient();
        second.setPort(getPort());
        second.connect();
        loginAndGetToken(second, "manager1");
        second.disconnect();

        // Replacing it stays possible: the new realm first, then the old one.
        request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + realmId +
                "\",\"type\":\"realm\",\"className\":\"org.apache.catalina.realm.MemoryRealm\"}", 200);
        Assert.assertEquals(2, lockOut.getNestedRealms().length);
        Realm replacement = lockOut.getNestedRealms()[1];
        request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                "{\"id\":\"" + subRealmId + "\",\"confirm\":\"MemoryRealm\"}", 200);
        Assert.assertArrayEquals(new Realm[] { replacement }, lockOut.getNestedRealms());

        // The replacement is now the last one, and the same rule protects it.
        request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                "{\"id\":\"" + subRealmId + "\",\"confirm\":\"MemoryRealm\"}", 400);
        Assert.assertTrue(client.getResponseBody().contains("LAST_REALM"));
        Assert.assertArrayEquals(new Realm[] { replacement }, lockOut.getNestedRealms());
        fetchTree(client);

        client.disconnect();
    }

    /*
     * A component affects this web application when the request passes through it: the connector it arrived on, and
     * the service, engine, host and context that lead here. Another connector of the same service does not, and
     * neither does another service whose engine has a host of the same name.
     */
    @Test
    public void testOnlyWhatTheRequestPassesThroughAffectsThisApplication() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String selfHostId = hostIdOf(selfContextId(fetchTree(client)));
        String selfEngineId = selfHostId.substring(0, selfHostId.lastIndexOf("/host/"));
        String selfServiceId = selfEngineId.substring(0, selfEngineId.lastIndexOf("/engine/"));
        String servingId = selfServiceId + "/connector/0";
        String otherId = selfServiceId + "/connector/1";
        String twinId = "server/service/Twin";

        // A second connector on the service of this web application.
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + selfServiceId + "\",\"type\":\"connector\",\"port\":" + freePort() + "}", 200);
        Assert.assertEquals(Boolean.TRUE, fetchNode(client, servingId).get("affectsSelf"));
        Map<String, Object> other = fetchNode(client, otherId);
        Assert.assertEquals(Boolean.TRUE, other.get("lifecycle"));
        Assert.assertNull("Expected the second connector not to affect this web application",
                other.get("affectsSelf"));

        // It can be stopped and started, and it takes a TLS configuration: this one is refused for the
        // certificate it lacks, not for the connector it is meant for.
        lifecycle(client, token, otherId, "stop", 200);
        Assert.assertEquals("STOPPED", fetchNode(client, otherId).get("state"));
        lifecycle(client, token, otherId, "start", 200);
        Assert.assertEquals("STARTED", fetchNode(client, otherId).get("state"));
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + otherId + "\",\"type\":\"sslHostConfig\",\"hostName\":\"tls.example\"}", 400);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"INVALID_VALUE\""));

        // The connector that the request arrives on is still protected.
        lifecycle(client, token, servingId, "stop", 403);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"SELF_COMPONENT\""));
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + servingId + "\",\"type\":\"sslHostConfig\",\"hostName\":\"tls.example\"}", 403);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"SELF_COMPONENT\""));

        // A second service with a host named like the host of this web application.
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"server\",\"type\":\"service\",\"name\":\"Twin\"}", 200);
        request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + twinId +
                "/engine/Twin\",\"type\":\"host\",\"name\":\"" + getTomcatInstance().getHost().getName() + "\"}",
                200);
        for (String id : new String[] { twinId, twinId + "/engine/Twin" }) {
            Assert.assertNull("Expected " + id + " not to affect this web application",
                    fetchNode(client, id).get("affectsSelf"));
        }
        lifecycle(client, token, twinId, "stop", 200);
        Assert.assertEquals("STOPPED", fetchNode(client, twinId).get("state"));
        lifecycle(client, token, twinId, "start", 200);
        request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                "{\"id\":\"" + twinId + "\",\"confirm\":\"Twin\"}", 200);

        // The service and the engine that lead here are still protected.
        for (String id : new String[] { selfServiceId, selfEngineId }) {
            Assert.assertEquals(Boolean.TRUE, fetchNode(client, id).get("affectsSelf"));
            lifecycle(client, token, id, "stop", 403);
            Assert.assertTrue(client.getResponseBody().contains("\"error\":\"SELF_COMPONENT\""));
        }

        // The second connector can be removed, as before.
        Map<String, Object> second = null;
        for (Object child : getList(fetchNode(client, selfServiceId), "children")) {
            @SuppressWarnings("unchecked")
            Map<String, Object> entry = (Map<String, Object>) child;
            if (otherId.equals(entry.get("id"))) {
                second = entry;
            }
        }
        Assert.assertNotNull(second);
        request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                "{\"id\":\"" + otherId + "\",\"confirm\":\"" + second.get("name") + "\"}", 200);

        client.disconnect();
    }


    /*
     * Some parts of a component implement the lifecycle interface without having a life of their own: the class
     * loader, the resources and the naming resources are started and stopped by the application (or the server) they
     * belong to, and the listener that keeps the request mapping up to date by its service. Stopped alone, they leave
     * a running application without its classes or files, close the shared database pools, or let the mapping go
     * stale. They offer no lifecycle operation.
     */
    @Test
    public void testPartsOfAComponentHaveNoLifecycleOperations() throws Exception {
        setup();

        Tomcat tomcat = getTomcatInstance();
        Context owner = tomcat.addContext("/owner", null);
        MapperListener mapperListener = null;
        for (LifecycleListener listener : tomcat.getEngine().findLifecycleListeners()) {
            if (listener instanceof MapperListener found) {
                mapperListener = found;
            }
        }
        Assert.assertNotNull(mapperListener);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        Map<String, Object> engine = firstChildOfType(firstChildOfType(fetchTree(client), "service"), "engine");
        String ownerId = findChild(engine, "host", "localhost").get("id") + "/context/+owner";
        Map<String, Object> mapperNode = findChild(engine, "listener", "MapperListener");
        Assert.assertNotNull("Expected the mapper listener among the listeners of the engine", mapperNode);

        String[] parts = new String[] { ownerId + "/loader/0", ownerId + "/resources/0",
                ownerId + "/namingResources/0", "server/namingResources/0", (String) mapperNode.get("id") };
        for (String id : parts) {
            // The node detail does not announce the operations, which is what keeps their buttons off the page.
            Map<String, Object> node = fetchNode(client, id);
            Assert.assertNull("Unexpected lifecycle operations for " + id, node.get("lifecycle"));
            Assert.assertNull(node.get("affectsSelf"));
            // A request for one of them is refused, and the answer says why.
            for (String op : new String[] { "stop", "start", "restart" }) {
                lifecycle(client, token, id, op, 400);
                Map<String, Object> answer = parseObject(client.getResponseBody());
                Assert.assertEquals("Unexpected answer to " + op + " of " + id, "DEPENDENT_COMPONENT",
                        answer.get("error"));
                Assert.assertNotNull("Expected a message with the refusal", answer.get("message"));
            }
        }

        // Nothing was stopped.
        Assert.assertEquals(LifecycleState.STARTED, ((Lifecycle) owner.getLoader()).getState());
        Assert.assertEquals(LifecycleState.STARTED, owner.getResources().getState());
        Assert.assertEquals(LifecycleState.STARTED, owner.getNamingResources().getState());
        Assert.assertEquals(LifecycleState.STARTED, tomcat.getServer().getGlobalNamingResources().getState());
        Assert.assertEquals(LifecycleState.STARTED, mapperListener.getState());

        // The application they belong to is restarted as before, and takes them with it.
        lifecycle(client, token, ownerId, "restart", 200);
        Assert.assertEquals(LifecycleState.STARTED, ((Lifecycle) owner.getLoader()).getState());

        client.disconnect();
    }


    /*
     * Two more components that the administrator depends on. The session manager of this web application holds his
     * session: stopped, it ends every session and accepts no new one, so nobody can sign in. A thread pool that is
     * shared by the connector his requests arrive on runs them: stopped, the connector accepts connections and
     * answers none.
     */
    @Test
    public void testOwnSessionManagerAndThreadPoolAffectThisApplication() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        StandardThreadExecutor shared = new StandardThreadExecutor();
        shared.setName("shared");
        tomcat.getService().addExecutor(shared);
        tomcat.getConnector().getProtocolHandler().setExecutor(shared);
        setup();
        Context other = tomcat.addContext("/other", null);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String selfCtxId = selfContextId(fetchTree(client));
        String selfHostId = hostIdOf(selfCtxId);
        String selfServiceId = selfHostId.substring(0, selfHostId.lastIndexOf("/engine/"));
        String sharedId = selfServiceId + "/executor/shared";
        String spareId = selfServiceId + "/executor/spare";
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + selfServiceId + "\",\"type\":\"executor\",\"name\":\"spare\"}", 200);

        for (String id : new String[] { selfCtxId + "/manager/0", sharedId }) {
            Map<String, Object> node = fetchNode(client, id);
            Assert.assertEquals(Boolean.TRUE, node.get("lifecycle"));
            Assert.assertEquals("Expected " + id + " to affect this web application", Boolean.TRUE,
                    node.get("affectsSelf"));
            for (String op : new String[] { "stop", "start" }) {
                lifecycle(client, token, id, op, 403);
                Assert.assertTrue(client.getResponseBody().contains("\"error\":\"SELF_COMPONENT\""));
            }
        }
        Assert.assertEquals(LifecycleState.STARTED, shared.getState());
        // The session of the administrator is still there.
        fetchTree(client);

        // The session manager of another application and a thread pool that no connector uses are not in his way.
        for (String id : new String[] { selfHostId + "/context/+other/manager/0", spareId }) {
            Map<String, Object> node = fetchNode(client, id);
            Assert.assertEquals(Boolean.TRUE, node.get("lifecycle"));
            Assert.assertNull("Expected " + id + " not to affect this web application", node.get("affectsSelf"));
            lifecycle(client, token, id, "stop", 200);
            Assert.assertEquals("STOPPED", fetchNode(client, id).get("state"));
            lifecycle(client, token, id, "start", 200);
        }
        Assert.assertEquals(LifecycleState.STARTED, ((Lifecycle) other.getManager()).getState());

        client.disconnect();
    }


    /*
     * A container without a realm of its own uses the realm of the container above it. When a realm that is added to
     * it does not start, the container goes back to that: it must not end up holding the realm of the engine as its
     * own, because a container stops and destroys the realm it holds when it is stopped or removed.
     */
    @Test
    public void testRealmThatDoesNotStartLeavesTheInheritedRealmAlone() throws Exception {
        setup();

        Tomcat tomcat = getTomcatInstance();
        Realm engineRealm = tomcat.getEngine().getRealm();
        Assert.assertSame(tomcat.getEngine(), engineRealm.getContainer());

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String hostId = hostIdOf(selfContextId(fetchTree(client)));
        // This realm needs a user database among the resources of the server, and there is none.
        request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + hostId +
                "\",\"type\":\"realm\",\"className\":\"org.apache.catalina.realm.UserDatabaseRealm\"}", 400);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"START_FAILED\""));

        Assert.assertSame(engineRealm, tomcat.getHost().getRealm());
        Assert.assertSame("The realm of the engine was handed to the host", tomcat.getEngine(),
                engineRealm.getContainer());
        Assert.assertNull(firstChildOfType(fetchNode(client, hostId), "realm"));

        client.disconnect();
    }


    private void lifecycle(SimpleHttpClient client, String token, String id, String op, int expectedStatus)
            throws Exception {
        request(client, "POST", MANAGER2 + "/api/config/lifecycle", token,
                "{\"id\":\"" + id + "\",\"op\":\"" + op + "\"}", expectedStatus);
    }


    /*
     * A component that fails at stopping: the answer says that it did not stop, and why, with the status of a
     * failure, and the server goes on answering.
     */
    @Test
    public void testStopThatFailsIsAnsweredAsAFailure() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String engineId = (String) firstChildOfType(firstChildOfType(fetchTree(client), "service"), "engine").get("id");
        StubbornValve.refuse = true;
        try {
            request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + engineId +
                    "\",\"type\":\"valve\",\"className\":\"" + StubbornValve.class.getName() + "\"}", 200);
            Valve[] valves = getTomcatInstance().getEngine().getPipeline().getValves();
            int index = -1;
            for (int i = 0; i < valves.length; i++) {
                if (valves[i] instanceof StubbornValve) {
                    index = i;
                }
            }
            Assert.assertTrue("The valve was not added", index >= 0);
            String valveId = engineId + "/valve/" + index;

            request(client, "POST", MANAGER2 + "/api/config/lifecycle", token,
                    "{\"id\":\"" + valveId + "\",\"op\":\"stop\"}", 400);
            Map<String, Object> answer = parseObject(client.getResponseBody());
            Assert.assertEquals(client.getResponseBody(), "STOP_FAILED", answer.get("error"));
            Assert.assertTrue(client.getResponseBody(), String.valueOf(answer.get("message")).contains("will not stop"));

            // The server goes on, and the valve is taken out once it lets go.
            request(client, "GET", MANAGER2 + "/api/config/tree", null, null, 200);
            StubbornValve.refuse = false;
            request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                    "{\"id\":\"" + valveId + "\",\"confirm\":\"StubbornValve\"}", 200);
            for (Valve valve : getTomcatInstance().getEngine().getPipeline().getValves()) {
                Assert.assertFalse(valve instanceof StubbornValve);
            }
        } finally {
            StubbornValve.refuse = false;
        }

        client.disconnect();
    }


    /**
     * A valve that passes every request on and, while it is told to, fails at stopping.
     */
    public static class StubbornValve extends ValveBase {

        static volatile boolean refuse = false;

        @Override
        public void invoke(Request request, Response response) throws IOException, ServletException {
            getNext().invoke(request, response);
        }

        @Override
        protected void stopInternal() throws LifecycleException {
            if (refuse) {
                throw new LifecycleException("will not stop");
            }
            super.stopInternal();
        }
    }
}
