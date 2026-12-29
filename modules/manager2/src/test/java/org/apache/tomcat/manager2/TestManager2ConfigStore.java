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
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.UserDatabase;
import org.apache.catalina.core.StandardContext;
import org.apache.catalina.startup.SimpleHttpClient;
import org.apache.catalina.startup.Tomcat;
import org.apache.tomcat.util.buf.UriUtil;
import org.apache.tomcat.util.descriptor.web.ContextResource;
import org.apache.tomcat.util.json.JSONFilter;

/**
 * Persistence through the manager2 configuration API: the global naming resources round trip and the store
 * preview and save of {@code server.xml} (with backups) of the server of the test, together with the files of the
 * web applications that were changed, and of no other.
 */
public class TestManager2ConfigStore extends Manager2ConfigTestBase {

    @Test
    public void testNamingResources() throws Exception {
        setup(true);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String serverNrId = "server/namingResources/0";
        File usersXml = new File(getTemporaryDirectory(), "conf/tomcat-users.xml");
        Assert.assertTrue("Expected the test user file", usersXml.isFile());

        String ctxId = null;
        try {
            // --------------------------- Server level ----------------------

            // The server exposes a single, global naming resources node.
            Map<String, Object> tree = fetchTree(client);
            Map<String, Object> serverNr = findChild(tree, "namingResources", "NamingResourcesImpl");
            Assert.assertNotNull("Expected the global naming resources", serverNr);
            Assert.assertEquals(serverNrId, serverNr.get("id"));
            request(client, "GET", MANAGER2 + "/api/config/node/" + serverNrId, null, null, 200);
            Map<String, Object> nrDetail = parseObject(client.getResponseBody());
            Assert.assertEquals("namingResources", nrDetail.get("type"));
            Assert.assertEquals(Boolean.TRUE, nrDetail.get("global"));

            // Add a global UserDatabase with a first party factory.
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + serverNrId + "\",\"type\":\"resource\"," +
                            "\"name\":\"UserDatabaseTest\",\"jndiType\":\"org.apache.catalina.UserDatabase\"," +
                            "\"factory\":\"org.apache.catalina.users.MemoryUserDatabaseFactory\"," +
                            "\"params\":{\"pathname\":\"" + usersXml.getAbsolutePath() + "\",\"readonly\":\"true\"}}",
                    200);
            Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));

            // The resource is bound in the live global naming context and
            // loaded the configured users.
            Object lookedUp = getTomcatInstance().getServer().getGlobalNamingContext().lookup("UserDatabaseTest");
            Assert.assertTrue("Expected a UserDatabase to be bound", lookedUp instanceof UserDatabase);
            Assert.assertNotNull(((UserDatabase) lookedUp).findUser("manager1"));

            // The tree shows the resource and its node detail exposes the
            // closed factory options (with the set values) as parameters.
            tree = fetchTree(client);
            Map<String, Object> dbRes = findChild(findChild(tree, "namingResources", "NamingResourcesImpl"), "resource",
                    "UserDatabaseTest");
            Assert.assertNotNull("Expected the resource in the tree", dbRes);
            Assert.assertEquals(serverNrId + "/resource/UserDatabaseTest", dbRes.get("id"));
            String dbId = (String) dbRes.get("id");
            request(client, "GET", MANAGER2 + "/api/config/node/" + dbId, null, null, 200);
            Map<String, Object> dbDetail = parseObject(client.getResponseBody());
            Assert.assertEquals("resource", dbDetail.get("type"));
            Assert.assertEquals(Boolean.TRUE, findProperty(dbDetail, "name").get("writable"));
            Assert.assertEquals(Boolean.TRUE, findProperty(dbDetail, "pathname").get("param"));
            Assert.assertEquals(usersXml.getAbsolutePath(), findProperty(dbDetail, "pathname").get("value"));
            Assert.assertEquals("true", findProperty(dbDetail, "readonly").get("value"));
            // A closed factory option that is not set is still listed.
            Assert.assertNotNull(findProperty(dbDetail, "watchSource"));

            // Add the other global entry types.
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + serverNrId + "\",\"type\":\"environment\"," +
                            "\"name\":\"genv\",\"jndiType\":\"java.lang.Integer\",\"value\":\"42\"}",
                    200);
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + serverNrId + "\",\"type\":\"ejb\"," +
                            "\"name\":\"gejb\",\"jndiType\":\"org.example.Home\"," + "\"home\":\"org.example.Home\"}",
                    200);
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + serverNrId + "\",\"type\":\"localEjb\"," +
                            "\"name\":\"glejb\",\"jndiType\":\"org.example.Local\"," +
                            "\"local\":\"org.example.Local\"}",
                    200);
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + serverNrId + "\",\"type\":\"serviceRef\"," +
                            "\"name\":\"gservice\",\"jndiType\":\"org.example.Svc\"," +
                            "\"interface\":\"org.example.Svc\",\"displayname\":\"test\"}",
                    200);
            tree = fetchTree(client);
            Map<String, Object> serverNr2 = findChild(tree, "namingResources", "NamingResourcesImpl");
            Assert.assertNotNull(findChild(serverNr2, "environment", "genv"));
            Assert.assertNotNull(findChild(serverNr2, "ejb", "gejb"));
            Assert.assertNotNull(findChild(serverNr2, "localEjb", "glejb"));
            Assert.assertNotNull(findChild(serverNr2, "serviceRef", "gservice"));

            // The generic string parameters of every JNDI entry type (the
            // ResourceBase property map) are shown in the entry detail and
            // can be added, edited and removed there.
            String genvId = serverNrId + "/environment/genv";
            request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                    "{\"id\":\"" + genvId + "\",\"name\":\"envKey\",\"value\":\"envValue\"}", 200);
            request(client, "GET", MANAGER2 + "/api/config/node/" + genvId, null, null, 200);
            Map<String, Object> genvDetail = parseObject(client.getResponseBody());
            Assert.assertEquals("envValue", findProperty(genvDetail, "envKey").get("value"));
            Assert.assertEquals(Boolean.TRUE, findProperty(genvDetail, "envKey").get("param"));
            // An ejb and a web service reference expose their parameters too.
            String gejbId = serverNrId + "/ejb/gejb";
            request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                    "{\"id\":\"" + gejbId + "\",\"name\":\"ejbKey\",\"value\":\"ejbValue\"}", 200);
            request(client, "GET", MANAGER2 + "/api/config/node/" + gejbId, null, null, 200);
            Assert.assertEquals("ejbValue", findProperty(parseObject(client.getResponseBody()), "ejbKey").get("value"));
            String gsvcId = serverNrId + "/serviceRef/gservice";
            request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                    "{\"id\":\"" + gsvcId + "\",\"name\":\"svcKey\",\"value\":\"svcValue\"}", 200);
            request(client, "GET", MANAGER2 + "/api/config/node/" + gsvcId, null, null, 200);
            Assert.assertEquals("svcValue", findProperty(parseObject(client.getResponseBody()), "svcKey").get("value"));
            // A parameter can be edited and then removed (by clearing it).
            request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                    "{\"id\":\"" + genvId + "\",\"name\":\"envKey\",\"value\":\"envValue2\"}", 200);
            request(client, "GET", MANAGER2 + "/api/config/node/" + genvId, null, null, 200);
            Assert.assertEquals("envValue2",
                    findProperty(parseObject(client.getResponseBody()), "envKey").get("value"));
            request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                    "{\"id\":\"" + genvId + "\",\"name\":\"envKey\",\"value\":\"\"}", 200);
            request(client, "GET", MANAGER2 + "/api/config/node/" + genvId, null, null, 200);
            Assert.assertNull(findProperty(parseObject(client.getResponseBody()), "envKey"));

            // Guards (server level).
            request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + serverNrId +
                    "\",\"type\":\"resource\"," + "\"name\":\"UserDatabaseTest\",\"jndiType\":\"java.lang.String\"}",
                    409);
            Assert.assertTrue(client.getResponseBody().contains("DUPLICATE"));
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + serverNrId + "\",\"type\":\"resource\",\"name\":\"noType\"}", 400);
            Assert.assertTrue(client.getResponseBody().contains("MISSING_FIELD"));
            // Resource links are not part of the global naming environment.
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + serverNrId + "\",\"type\":\"resourceLink\"," +
                            "\"name\":\"glink\",\"jndiType\":\"java.lang.String\",\"global\":\"x\"}",
                    400);
            Assert.assertTrue(client.getResponseBody().contains("BAD_PARENT"));
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + serverNrId + "\",\"type\":\"resource\"," +
                            "\"name\":\"badfactory\",\"jndiType\":\"javax.sql.DataSource\"," +
                            "\"factory\":\"org.example.NoSuchFactory\"}",
                    400);
            Assert.assertTrue(client.getResponseBody().contains("INVALID_CLASS"));

            // A parameter update re-registers the entry, so the live JNDI
            // environment reflects the change (and stays bound).
            request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                    "{\"id\":\"" + dbId + "\",\"name\":\"readonly\",\"value\":\"false\"}", 200);
            request(client, "GET", MANAGER2 + "/api/config/node/" + dbId, null, null, 200);
            Assert.assertEquals("false", findProperty(parseObject(client.getResponseBody()), "readonly").get("value"));
            Assert.assertNotNull(getTomcatInstance().getServer().getGlobalNamingContext().lookup("UserDatabaseTest"));

            // A boolean factory option also accepts the JSON boolean the
            // checkbox of the form sends (it is stored as its string
            // form), and a value that does not fit the declared type of
            // the option is rejected (the stored value is unchanged).
            request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                    "{\"id\":\"" + dbId + "\",\"name\":\"readonly\",\"value\":true}", 200);
            request(client, "GET", MANAGER2 + "/api/config/node/" + dbId, null, null, 200);
            Assert.assertEquals("true", findProperty(parseObject(client.getResponseBody()), "readonly").get("value"));
            request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                    "{\"id\":\"" + dbId + "\",\"name\":\"readonly\",\"value\":\"not-a-boolean\"}", 400);
            Assert.assertTrue(client.getResponseBody().contains("SET_FAILED"));
            request(client, "GET", MANAGER2 + "/api/config/node/" + dbId, null, null, 200);
            Assert.assertEquals("true", findProperty(parseObject(client.getResponseBody()), "readonly").get("value"));

            // Removing a typed factory option clears the parameter (it
            // must not be stored as the string "false"): the option is
            // listed again with no value and can be set again.
            request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                    "{\"id\":\"" + dbId + "\",\"name\":\"readonly\",\"value\":\"\"}", 200);
            request(client, "GET", MANAGER2 + "/api/config/node/" + dbId, null, null, 200);
            Assert.assertNull(findProperty(parseObject(client.getResponseBody()), "readonly").get("value"));
            request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                    "{\"id\":\"" + dbId + "\",\"name\":\"readonly\",\"value\":\"true\"}", 200);
            request(client, "GET", MANAGER2 + "/api/config/node/" + dbId, null, null, 200);
            Assert.assertEquals("true", findProperty(parseObject(client.getResponseBody()), "readonly").get("value"));

            // Renaming requires a type-to-confirm and rebinds the resource.
            request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                    "{\"id\":\"" + dbId + "\",\"name\":\"name\"," + "\"value\":\"UserDatabaseRenamed\"}", 400);
            Assert.assertTrue(client.getResponseBody().contains("CONFIRM_REQUIRED"));
            request(client, "POST", MANAGER2 + "/api/config/attribute", token, "{\"id\":\"" + dbId +
                    "\",\"name\":\"name\"," + "\"value\":\"UserDatabaseRenamed\",\"confirm\":\"UserDatabaseTest\"}",
                    200);
            Assert.assertNotNull(
                    getTomcatInstance().getServer().getGlobalNamingContext().lookup("UserDatabaseRenamed"));
            try {
                getTomcatInstance().getServer().getGlobalNamingContext().lookup("UserDatabaseTest");
                Assert.fail("Expected the old name to be unbound");
            } catch (Exception e) {
                Assert.assertTrue(e instanceof javax.naming.NameNotFoundException);
            }
            String dbId2 = serverNrId + "/resource/UserDatabaseRenamed";

            // A free form parameter can be added and cleared.
            request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                    "{\"id\":\"" + dbId2 + "\",\"name\":\"extraKey\",\"value\":\"hello\"}", 200);
            request(client, "GET", MANAGER2 + "/api/config/node/" + dbId2, null, null, 200);
            Assert.assertEquals("hello", findProperty(parseObject(client.getResponseBody()), "extraKey").get("value"));
            request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                    "{\"id\":\"" + dbId2 + "\",\"name\":\"extraKey\",\"value\":\"\"}", 200);
            request(client, "GET", MANAGER2 + "/api/config/node/" + dbId2, null, null, 200);
            Assert.assertNull(findProperty(parseObject(client.getResponseBody()), "extraKey"));

            // The global naming resources node is required (cannot be removed).
            request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                    "{\"id\":\"" + serverNrId + "\",\"confirm\":\"x\"}", 400);
            Assert.assertTrue(client.getResponseBody().contains("REQUIRED_COMPONENT"));

            // The global naming resources round trip to server.xml,
            // including the web service reference (ServiceRef).
            storeConf();
            request(client, "GET", MANAGER2 + "/api/config/store/preview", null, null, 200);
            String xml = (String) parseObject(client.getResponseBody()).get("xml");
            Assert.assertTrue(xml.contains("<GlobalNamingResources"));
            Assert.assertTrue(xml.contains("UserDatabaseRenamed"));
            Assert.assertTrue(xml.contains("<ServiceRef"));
            Assert.assertTrue(xml.contains("<EJB"));
            Assert.assertTrue(xml.contains("<Environment"));
            // The generic parameters of the entries round trip too.
            Assert.assertTrue(xml.contains("ejbKey=\"ejbValue\""));
            Assert.assertTrue(xml.contains("svcKey=\"svcValue\""));

            // --------------------------- Context level ---------------------

            Map<String, Object> engine = firstChildOfType(firstChildOfType(tree, "service"), "engine");
            String hostId = (String) findChild(engine, "host", "localhost").get("id");
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + hostId + "\",\"type\":\"context\",\"path\":\"/comptest\"}", 200);
            tree = fetchTree(client);
            Map<String, Object> engine2 = firstChildOfType(firstChildOfType(tree, "service"), "engine");
            Map<String, Object> ctxEntry = findChild(findChild(engine2, "host", "localhost"), "context", "/comptest");
            Assert.assertNotNull("Expected the new context", ctxEntry);
            ctxId = (String) ctxEntry.get("id");
            String ctxNrId = ctxId + "/namingResources/0";

            // A context naming resources node is not global.
            request(client, "GET", MANAGER2 + "/api/config/node/" + ctxNrId, null, null, 200);
            Assert.assertEquals(Boolean.FALSE, parseObject(client.getResponseBody()).get("global"));

            // A context may hold resource links (unlike the server).
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + ctxNrId + "\",\"type\":\"resourceLink\"," +
                            "\"name\":\"link/db\",\"jndiType\":\"org.apache.catalina.UserDatabase\"," +
                            "\"global\":\"UserDatabaseRenamed\"}",
                    200);
            // A context resource that resolves to the default (first party)
            // data source factory from its type.
            request(client, "POST", MANAGER2 + "/api/config/child", token,
                    "{\"parent\":\"" + ctxNrId + "\",\"type\":\"resource\"," +
                            "\"name\":\"jdbc/ctxds\",\"jndiType\":\"javax.sql.DataSource\"," +
                            "\"params\":{\"url\":\"jdbc:h2:mem:ctx\",\"username\":\"sa\"," + "\"maxTotal\":\"10\"}}",
                    200);

            StandardContext context = (StandardContext) getTomcatInstance().getHost().findChild("/comptest");
            javax.naming.Context envCtx = context.getNamingContextListener().getEnvContext();
            // The link is configured to point to the global resource.
            request(client, "GET", MANAGER2 + "/api/config/node/" + ctxNrId + "/resourceLink/link+db", null, null, 200);
            Assert.assertEquals("UserDatabaseRenamed",
                    findProperty(parseObject(client.getResponseBody()), "global").get("value"));
            // The resource is bound in the live context environment.
            Object ds = envCtx.lookup("jdbc/ctxds");
            Assert.assertTrue("Expected a DataSource to be bound", ds instanceof javax.sql.DataSource);

            tree = fetchTree(client);
            Map<String, Object> ctxNr = findChild(findChildById(tree, ctxId), "namingResources", "NamingResourcesImpl");
            Assert.assertNotNull(findChild(ctxNr, "resourceLink", "link/db"));
            Assert.assertNotNull(findChild(ctxNr, "resource", "jdbc/ctxds"));
            String dsId = ctxNrId + "/resource/jdbc+ctxds";
            request(client, "GET", MANAGER2 + "/api/config/node/" + dsId, null, null, 200);
            Map<String, Object> dsDetail = parseObject(client.getResponseBody());
            Assert.assertEquals("jdbc:h2:mem:ctx", findProperty(dsDetail, "url").get("value"));
            Assert.assertEquals("10", findProperty(dsDetail, "maxTotal").get("value"));

            // A parameter update re-registers the entry (the live re-lookup
            // still resolves).
            request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                    "{\"id\":\"" + dsId + "\",\"name\":\"maxTotal\",\"value\":\"5\"}", 200);
            request(client, "GET", MANAGER2 + "/api/config/node/" + dsId, null, null, 200);
            Assert.assertEquals("5", findProperty(parseObject(client.getResponseBody()), "maxTotal").get("value"));
            Assert.assertTrue(envCtx.lookup("jdbc/ctxds") instanceof javax.sql.DataSource);

            // Context guard: duplicate name.
            request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + ctxNrId +
                    "\",\"type\":\"resource\"," + "\"name\":\"jdbc/ctxds\",\"jndiType\":\"java.lang.String\"}", 409);
            Assert.assertTrue(client.getResponseBody().contains("DUPLICATE"));

            // Removing an entry (type-to-confirm) unbinds it.
            request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                    "{\"id\":\"" + dsId + "\",\"confirm\":\"jdbc/ctxds\"}", 200);
            try {
                envCtx.lookup("jdbc/ctxds");
                Assert.fail("Expected the resource to be unbound");
            } catch (Exception e) {
                Assert.assertTrue(e instanceof javax.naming.NameNotFoundException);
            }
        } finally {
            // Best effort cleanup (ignore failures: the test failure itself
            // is reported).
            try {
                if (ctxId != null) {
                    request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                            "{\"id\":\"" + ctxId + "\",\"confirm\":\"/comptest\"}", 200);
                }
            } catch (Throwable e) {
                // Best effort.
            }
            String[][] globals = { { "resource", "UserDatabaseRenamed" }, { "environment", "genv" }, { "ejb", "gejb" },
                    { "localEjb", "glejb" }, { "serviceRef", "gservice" } };
            for (String[] g : globals) {
                try {
                    request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                            "{\"id\":\"" + serverNrId + "/" + g[0] + "/" + g[1] + "\",\"confirm\":\"" + g[1] + "\"}",
                            200);
                } catch (Throwable e) {
                    // Best effort.
                }
            }
        }

        client.disconnect();
    }


    /*
     * The JNDI entries of all types share their names, and Tomcat leaves out an entry whose name is in use without an
     * error: an environment entry with the name of a resource was answered as added, and nothing was added. An
     * environment entry whose value cannot be turned into its type is left out in the same way when it is bound: it
     * was listed, and no application could look it up. Changing the value of an entry that was bound to such a
     * value took the entry away from the applications.
     */
    @Test
    public void testJndiNameThatIsInUseAndValueThatDoesNotFit() throws Exception {
        setup(true);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String namingId = "server/namingResources/0";
        javax.naming.Context global = getTomcatInstance().getServer().getGlobalNamingContext();

        addEntry(client, token, namingId, "environment", "shared", "java.lang.Integer", "\"value\":\"1\"", 200);
        Assert.assertEquals(Integer.valueOf(1), global.lookup("shared"));

        // The name is in use, for an entry of any type.
        addEntry(client, token, namingId, "resourceEnvRef", "shared", "org.example.Queue", null, 409);
        Assert.assertEquals("DUPLICATE", parseObject(client.getResponseBody()).get("error"));
        addEntry(client, token, namingId, "ejb", "shared", "org.example.Home", "\"home\":\"org.example.Home\"", 409);
        addEntry(client, token, namingId, "resource", "shared", "javax.sql.DataSource", null, 409);
        addEntry(client, token, namingId, "environment", "shared", "java.lang.Integer", "\"value\":\"2\"", 409);
        Map<String, Object> naming = findChildById(fetchTree(client), namingId);
        Assert.assertEquals(1, getList(naming, "children").stream()
                .filter(child -> "shared".equals(((Map<?, ?>) child).get("name"))).count());
        Assert.assertEquals(Integer.valueOf(1), global.lookup("shared"));

        // A value that cannot be turned into the type of the entry.
        String[][] unfit = { { "java.lang.Integer", "abc" }, { "java.lang.Integer", "" }, { "java.lang.Long", "1.5" },
                { "java.lang.Double", "one" }, { "java.lang.Character", "ab" }, { "java.lang.Byte", "300" } };
        for (String[] entry : unfit) {
            addEntry(client, token, namingId, "environment", "unfit", entry[0], "\"value\":\"" + entry[1] + "\"",
                    400);
            Assert.assertEquals(entry[0], "INVALID_VALUE", parseObject(client.getResponseBody()).get("error"));
        }
        Assert.assertNull(findChildById(fetchTree(client), namingId + "/environment/unfit"));
        // What the listener that binds the entries takes is taken: a number in another base, an entry without a value.
        addEntry(client, token, namingId, "environment", "mask", "java.lang.Integer", "\"value\":\"0x1F\"", 200);
        Assert.assertEquals(Integer.valueOf(31), global.lookup("mask"));
        addEntry(client, token, namingId, "environment", "unset", "java.lang.Long", null, 200);
        Assert.assertEquals(Long.valueOf(0), global.lookup("unset"));

        // An entry that is bound keeps its value when the new one does not fit, and its type when the value it has
        // does not fit the new one.
        String sharedId = namingId + "/environment/shared";
        request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                "{\"id\":\"" + sharedId + "\",\"name\":\"value\",\"value\":\"many\"}", 400);
        Assert.assertEquals("INVALID_VALUE", parseObject(client.getResponseBody()).get("error"));
        Assert.assertEquals(Integer.valueOf(1), global.lookup("shared"));
        addEntry(client, token, namingId, "environment", "word", "java.lang.String", "\"value\":\"many\"", 200);
        request(client, "POST", MANAGER2 + "/api/config/attribute", token, "{\"id\":\"" + namingId +
                "/environment/word\",\"name\":\"type\",\"value\":\"java.lang.Integer\"}", 400);
        Assert.assertEquals("INVALID_VALUE", parseObject(client.getResponseBody()).get("error"));
        Assert.assertEquals("many", global.lookup("word"));
        // A value that fits is taken, as before.
        request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                "{\"id\":\"" + sharedId + "\",\"name\":\"value\",\"value\":\"7\"}", 200);
        Assert.assertEquals(Integer.valueOf(7), global.lookup("shared"));

        client.disconnect();
    }


    private void addEntry(SimpleHttpClient client, String token, String namingId, String type, String name,
            String jndiType, String more, int expectedStatus) throws Exception {
        request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + namingId + "\",\"type\":\"" +
                type + "\",\"name\":\"" + name + "\",\"jndiType\":\"" + jndiType + "\"" + (more == null ? "" : "," + more) +
                "}", expectedStatus);
    }


    @Test
    public void testStorePreviewDoesNotWrite() throws Exception {
        setup();

        File conf = storeConf();

        int before = conf.list().length;

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        request(client, "GET", MANAGER2 + "/api/config/store/preview", null, null, 200);
        Map<String, Object> res = parseObject(client.getResponseBody());
        String xml = (String) res.get("xml");
        Assert.assertNotNull(xml);
        Assert.assertTrue(xml.contains("<Server"));
        // The live state (the default host) is part of the preview.
        Assert.assertTrue(xml.contains("localhost"));

        // Nothing was changed, so the save would write server.xml and no other file: the manager runs from its own
        // context.xml, which stays as it is, and the manager is not restarted.
        Assert.assertEquals(List.of(), res.get("files"));
        Assert.assertEquals(Boolean.FALSE, res.get("restartsManager"));

        // Once the manager's own application is changed, the preview reports its file and the restart.
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + selfContextId(fetchTree(client)) + "/namingResources/0\",\"type\":\"environment\"," +
                        "\"name\":\"preview\",\"jndiType\":\"java.lang.String\",\"value\":\"x\"}",
                200);
        request(client, "GET", MANAGER2 + "/api/config/store/preview", null, null, 200);
        res = parseObject(client.getResponseBody());
        @SuppressWarnings("unchecked")
        List<Object> files = (List<Object>) res.get("files");
        Assert.assertEquals(1, files.size());
        Assert.assertTrue(String.valueOf(files.get(0)).endsWith("context.xml"));
        Assert.assertEquals(Boolean.TRUE, res.get("restartsManager"));

        // The preview must not have written anything: not to the conf directory, not next to that file.
        Assert.assertEquals(before, conf.list().length);
        Assert.assertEquals(List.of("context.xml"), List.of(new File(manager2DocBase, "META-INF").list()));

        client.disconnect();
    }


    @Test
    public void testStoreWritesFileAndBackup() throws Exception {
        setup();

        File conf = storeConf();
        // A pre-existing server.xml so that a backup can be created.
        try (PrintWriter pw = new PrintWriter(new File(conf, "server.xml"), StandardCharsets.UTF_8)) {
            pw.println("<Server port=\"8005\" shutdown=\"SHUTDOWN\"></Server>");
        }

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String ctxId = selfContextId(fetchTree(client));
        String hostId = hostIdOf(ctxId);

        // Add a recognizable component that must end up in the stored file.
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + hostId + "\",\"type\":\"alias\",\"alias\":\"store-test-alias\"}", 200);

        try {
            request(client, "POST", MANAGER2 + "/api/config/store", token, "{}", 200);
            Map<String, Object> res = parseObject(client.getResponseBody());
            Assert.assertEquals(Boolean.TRUE, res.get("ok"));
            Assert.assertEquals("conf/server.xml", res.get("file"));
            String backup = (String) res.get("backup");
            Assert.assertNotNull("Expected a backup file name", backup);

            // The live state (including the added alias) was written.
            String written = readFile(new File(conf, "server.xml"));
            Assert.assertTrue(written.contains("store-test-alias"));
            Assert.assertTrue(written.contains("<Server"));

            // A timestamped backup of the previous file was kept.
            Assert.assertTrue(new File(conf, backup).isFile());

            // The manager runs from its own context.xml, which was not changed and is therefore not rewritten: no
            // backup was made next to it, and the manager was not restarted by the save.
            Assert.assertEquals(List.of("context.xml"), List.of(new File(manager2DocBase, "META-INF").list()));
            fetchTree(client);
        } finally {
            try {
                remove(client, token, hostId + "/alias/store-test-alias", 200);
            } catch (Throwable e) {
                // Best effort.
            }
        }

        client.disconnect();
    }

    /*
     * A save writes server.xml. An application that has a file of its own, or none at all, is not part of server.xml:
     * its file is written only when the application was changed here. Writing it for no reason is not harmless.
     * Tomcat watches these files and deploys an application again when its file changes, which ends its sessions, and
     * an application that had no file gets one, which from then on overrides the file inside its archive.
     */
    @Test
    public void testSaveLeavesUnchangedApplicationsAlone() throws Exception {
        setup();
        File conf = storeConf();

        Tomcat tomcat = getTomcatInstance();
        File withFile = contextFileOf(addApplicationWithItsOwnFile("/withfile"));
        tomcat.addContext("/quiet", null);
        File own = new File(new File(manager2DocBase, "META-INF"), "context.xml");
        String ownBefore = readFile(own);
        String withFileBefore = readFile(withFile);
        File descriptors = tomcat.getHost().getConfigBaseFile();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        request(client, "GET", MANAGER2 + "/api/config/store/preview", null, null, 200);
        Map<String, Object> preview = parseObject(client.getResponseBody());
        Assert.assertEquals(List.of(), preview.get("files"));
        Assert.assertEquals(Boolean.FALSE, preview.get("restartsManager"));

        request(client, "POST", MANAGER2 + "/api/config/store", token, "{}", 200);
        Assert.assertTrue(readFile(new File(conf, "server.xml")).contains("<Server"));

        // The two files are as they were, with no backup next to them, and no file was made for the third.
        Assert.assertEquals(ownBefore, readFile(own));
        Assert.assertEquals(List.of("context.xml"), List.of(own.getParentFile().list()));
        Assert.assertEquals(withFileBefore, readFile(withFile));
        Assert.assertEquals(List.of("context.xml"), List.of(withFile.getParentFile().list()));
        Assert.assertFalse(new File(descriptors, "quiet.xml").exists());

        // The administrator is still signed in: nothing restarted the manager.
        fetchTree(client);

        client.disconnect();
    }


    @Test
    public void testSaveWritesTheApplicationsThatWereChanged() throws Exception {
        setup();
        storeConf();

        Tomcat tomcat = getTomcatInstance();
        File withFile = contextFileOf(addApplicationWithItsOwnFile("/withfile"));
        tomcat.addContext("/plain", null);
        tomcat.addContext("/untouched", null);
        File own = new File(new File(manager2DocBase, "META-INF"), "context.xml");
        String ownBefore = readFile(own);
        File descriptors = tomcat.getHost().getConfigBaseFile();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        // A valve for the application with a file and for one without.
        String hostId = hostIdOf(selfContextId(fetchTree(client)));
        for (String path : new String[] { "+withfile", "+plain" }) {
            request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + hostId + "/context/" +
                    path + "\",\"type\":\"valve\",\"className\":\"org.apache.catalina.valves.RemoteIpValve\"}", 200);
        }

        request(client, "GET", MANAGER2 + "/api/config/store/preview", null, null, 200);
        Map<String, Object> preview = parseObject(client.getResponseBody());
        @SuppressWarnings("unchecked")
        List<Object> files = (List<Object>) preview.get("files");
        Assert.assertEquals(String.valueOf(files), 2, files.size());
        Assert.assertTrue(String.valueOf(files), files.stream().anyMatch(f -> String.valueOf(f).endsWith("plain.xml")));
        Assert.assertTrue(String.valueOf(files),
                files.stream().anyMatch(f -> String.valueOf(f).endsWith("withfile/META-INF/context.xml")));
        Assert.assertEquals(Boolean.FALSE, preview.get("restartsManager"));

        request(client, "POST", MANAGER2 + "/api/config/store", token, "{}", 200);

        // Both were written with the change, the first with a backup of its file. The others were left alone.
        Assert.assertTrue(readFile(withFile).contains("RemoteIpValve"));
        Assert.assertEquals(2, withFile.getParentFile().list().length);
        Assert.assertTrue(readFile(new File(descriptors, "plain.xml")).contains("RemoteIpValve"));
        Assert.assertFalse(new File(descriptors, "untouched.xml").exists());
        Assert.assertEquals(ownBefore, readFile(own));

        // They are saved now: the next save has nothing to write for them.
        request(client, "GET", MANAGER2 + "/api/config/store/preview", null, null, 200);
        Assert.assertEquals(List.of(), parseObject(client.getResponseBody()).get("files"));
        request(client, "POST", MANAGER2 + "/api/config/store", token, "{}", 200);
        Assert.assertEquals(2, withFile.getParentFile().list().length);

        client.disconnect();
    }


    /*
     * Which applications were changed has to outlive the manager: a restart of its host, its engine or its service
     * restarts the manager as well, and that is what an administrator does to make a change take effect before
     * saving it.
     */
    @Test
    public void testChangesAreRememberedAcrossARestartOfTheManager() throws Exception {
        setup();
        storeConf();

        Tomcat tomcat = getTomcatInstance();
        tomcat.addContext("/plain", null);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        String plainId = hostIdOf(selfContextId(fetchTree(client))) + "/context/+plain";
        request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + plainId +
                "\",\"type\":\"valve\",\"className\":\"org.apache.catalina.valves.RemoteIpValve\"}", 200);
        client.disconnect();

        Context manager2 = (Context) tomcat.getHost().findChild(MANAGER2);
        manager2.stop();
        manager2.start();

        // The restart ended the session.
        SimpleHttpClient second = new TestClient();
        second.setPort(getPort());
        second.connect();
        login(second, "manager1");
        request(second, "GET", MANAGER2 + "/api/config/store/preview", null, null, 200);
        @SuppressWarnings("unchecked")
        List<Object> files = (List<Object>) parseObject(second.getResponseBody()).get("files");
        Assert.assertEquals(String.valueOf(files), 1, files.size());
        Assert.assertTrue(String.valueOf(files.get(0)).endsWith("plain.xml"));

        second.disconnect();
    }


    /*
     * Two saves at the same time, by two administrators or by a second click on the button, wrote the same temporary
     * file and chose the same name for the backup. The second failed with a server error, and what was put in place
     * as server.xml could be the output of both, or of neither.
     */
    @Test
    public void testSavesAtTheSameTime() throws Exception {
        setup();
        File conf = storeConf();
        try (PrintWriter pw = new PrintWriter(new File(conf, "server.xml"), StandardCharsets.UTF_8)) {
            pw.println("<Server port=\"8005\" shutdown=\"SHUTDOWN\"></Server>");
        }

        int rounds = 12;
        int clients = 3;
        List<String> problems = Collections.synchronizedList(new ArrayList<>());
        Thread[] threads = new Thread[clients];
        CyclicBarrier barrier = new CyclicBarrier(clients);
        for (int i = 0; i < clients; i++) {
            threads[i] = new Thread(() -> {
                try {
                    SimpleHttpClient client = new TestClient();
                    client.setPort(getPort());
                    client.connect();
                    String token = loginAndGetToken(client, "manager1");
                    for (int round = 0; round < rounds; round++) {
                        barrier.await(30, TimeUnit.SECONDS);
                        request(client, "POST", MANAGER2 + "/api/config/store", token, "{}", 200);
                        // What is in place after this save is a whole document, and it is the server.
                        String written = readFile(new File(conf, "server.xml"));
                        if (!written.stripTrailing().endsWith("</Server>") || written.indexOf("<Server") < 0 ||
                                written.indexOf("<Server") != written.lastIndexOf("<Server ")) {
                            problems.add("round " + round + ": server.xml is not one whole document (" +
                                    written.length() + " characters)");
                        }
                    }
                    client.disconnect();
                } catch (Throwable t) {
                    problems.add(String.valueOf(t));
                    barrier.reset();
                }
            });
            threads[i].start();
        }
        for (Thread thread : threads) {
            thread.join(120000);
        }
        Assert.assertEquals(List.of(), problems);
        // Every save kept the file it replaced: the one that was there at the start, and one per save after it.
        String[] backups = conf.list((dir, name) -> name.startsWith("server.xml."));
        Assert.assertNotNull(backups);
        Assert.assertEquals(rounds * clients, backups.length);
        Assert.assertFalse(new File(conf, "server.xml.new").exists());
    }


    /*
     * An application that is deployed from an archive without being unpacked has its configuration file inside the
     * archive, where nothing can be written. A change to such an application is saved as a file for it in the
     * configuration directory of its host, which is the file Tomcat reads first when it deploys the application.
     * Trying to write into the archive ended the save with an error after other files had been written.
     */
    @Test
    public void testSaveOfAnApplicationWhoseFileIsInsideItsArchive() throws Exception {
        setup();
        File conf = storeConf();

        Tomcat tomcat = getTomcatInstance();
        StandardContext packed = (StandardContext) tomcat.addContext("/packed", null);
        File archive = new File(getTemporaryDirectory(), "packed.war");
        packed.setConfigFile(UriUtil.buildJarUrl(archive, "META-INF/context.xml"));
        File descriptor = new File(tomcat.getHost().getConfigBaseFile(), "packed.xml");
        Assert.assertFalse(descriptor.exists());

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + hostIdOf(selfContextId(fetchTree(client))) + "/context/+packed\"," +
                        "\"type\":\"valve\",\"className\":\"org.apache.catalina.valves.RemoteIpValve\"}",
                200);

        // The preview names the file that will be written, not an address inside the archive.
        request(client, "GET", MANAGER2 + "/api/config/store/preview", null, null, 200);
        @SuppressWarnings("unchecked")
        List<Object> files = (List<Object>) parseObject(client.getResponseBody()).get("files");
        Assert.assertEquals(String.valueOf(files), 1, files.size());
        Assert.assertTrue(String.valueOf(files.get(0)), String.valueOf(files.get(0)).endsWith("/packed.xml"));
        Assert.assertFalse(String.valueOf(files.get(0)).contains("jar:"));
        Assert.assertFalse(descriptor.exists());

        request(client, "POST", MANAGER2 + "/api/config/store", token, "{}", 200);
        Assert.assertTrue(readFile(descriptor).contains("RemoteIpValve"));
        Assert.assertTrue(readFile(new File(conf, "server.xml")).contains("<Server"));
        Assert.assertFalse(archive.exists());

        client.disconnect();
    }


    /*
     * A configuration file holds passwords, and an administrator may have closed it to everybody but its owner. A
     * save writes a new file and puts it in the place of the old one: the new file takes over the permissions of the
     * old one, or the save silently opens up what was closed.
     */
    @Test
    public void testSaveKeepsThePermissionsOfTheFiles() throws Exception {
        Assume.assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        setup();
        File conf = storeConf();
        File serverXml = new File(conf, "server.xml");
        try (PrintWriter pw = new PrintWriter(serverXml, StandardCharsets.UTF_8)) {
            pw.println("<Server port=\"8005\" shutdown=\"SHUTDOWN\"></Server>");
        }
        File withFile = contextFileOf(addApplicationWithItsOwnFile("/withfile"));
        Set<PosixFilePermission> ownerOnly = PosixFilePermissions.fromString("rw-------");
        Files.setPosixFilePermissions(serverXml.toPath(), ownerOnly);
        Files.setPosixFilePermissions(withFile.toPath(), ownerOnly);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + hostIdOf(selfContextId(fetchTree(client))) + "/context/+withfile\"," +
                        "\"type\":\"valve\",\"className\":\"org.apache.catalina.valves.RemoteIpValve\"}",
                200);
        request(client, "POST", MANAGER2 + "/api/config/store", token, "{}", 200);

        Assert.assertTrue(readFile(serverXml).contains("<Service"));
        Assert.assertTrue(readFile(withFile).contains("RemoteIpValve"));
        Assert.assertEquals(ownerOnly, Files.getPosixFilePermissions(serverXml.toPath()));
        Assert.assertEquals(ownerOnly, Files.getPosixFilePermissions(withFile.toPath()));

        client.disconnect();
    }


    /*
     * A save that cannot write one of its files fails as a whole and leaves nothing half done: server.xml is the one
     * that was there, and no unfinished file is left next to it.
     */
    @Test
    public void testFailedSaveLeavesNoUnfinishedFile() throws Exception {
        setup();
        File conf = storeConf();
        File serverXml = new File(conf, "server.xml");
        try (PrintWriter pw = new PrintWriter(serverXml, StandardCharsets.UTF_8)) {
            pw.println("<Server port=\"8005\" shutdown=\"SHUTDOWN\"></Server>");
        }
        String before = readFile(serverXml);

        Tomcat tomcat = getTomcatInstance();
        tomcat.addContext("/blocked", null);
        // Something else is where the file of the application would go.
        File descriptor = new File(tomcat.getHost().getConfigBaseFile(), "blocked.xml");
        Assert.assertTrue(descriptor.mkdirs());
        Assert.assertTrue(new File(descriptor, "in-the-way").createNewFile());

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + hostIdOf(selfContextId(fetchTree(client))) + "/context/+blocked\"," +
                        "\"type\":\"valve\",\"className\":\"org.apache.catalina.valves.RemoteIpValve\"}",
                200);

        request(client, "POST", MANAGER2 + "/api/config/store", token, "{}", 500);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"STORE_FAILED\""));
        Assert.assertEquals(before, readFile(serverXml));
        // Nothing next to it: no unfinished file, no copy of the old one.
        Assert.assertEquals(List.of("server.xml"), List.of(conf.list((dir, name) -> name.startsWith("server.xml"))));
        Assert.assertTrue(descriptor.isDirectory());
        for (String name : descriptor.getParentFile().list()) {
            Assert.assertFalse("An unfinished file was left: " + name, name.endsWith(".new"));
        }

        // With the obstacle gone the same save works, and writes what the failed one did not.
        Assert.assertTrue(new File(descriptor, "in-the-way").delete());
        Assert.assertTrue(descriptor.delete());
        request(client, "POST", MANAGER2 + "/api/config/store", token, "{}", 200);
        Assert.assertTrue(readFile(descriptor).contains("RemoteIpValve"));
        Assert.assertTrue(readFile(serverXml).contains("<Service"));

        client.disconnect();
    }



    /*
     * A web application that is deployed from a directory with a context.xml of its own.
     */
    private Context addApplicationWithItsOwnFile(String path) throws Exception {
        File docBase = new File(getTemporaryDirectory(), path.substring(1));
        File metaInf = new File(docBase, "META-INF");
        Assert.assertTrue(metaInf.mkdirs());
        addDeleteOnTearDown(docBase);
        try (PrintWriter pw = new PrintWriter(new File(metaInf, "context.xml"), StandardCharsets.UTF_8)) {
            pw.println("<Context>");
            pw.println("  <!-- A comment of the administrator. -->");
            pw.println("</Context>");
        }
        return getTomcatInstance().addWebapp(null, path, docBase.getAbsolutePath());
    }


    private static File contextFileOf(Context context) throws Exception {
        return new File(context.getConfigFile().toURI());
    }


    /*
     * The Hosts page saves with the save of the Configuration page. It had one of its own, that of the host manager,
     * which hands the work to a component that a server has only when its server.xml configures it.
     */
    @Test
    public void testHostOfTheHostsPageIsSaved() throws Exception {
        setup();

        File conf = storeConf();
        try (PrintWriter pw = new PrintWriter(new File(conf, "server.xml"), StandardCharsets.UTF_8)) {
            pw.println("<Server port=\"8005\" shutdown=\"SHUTDOWN\"></Server>");
        }

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        request(client, "POST", MANAGER2 + "/api/hosts", token, "{\"name\":\"saved.hosts.test\"}", 200);
        try {
            request(client, "GET", MANAGER2 + "/api/hosts", null, null, 200);
            Assert.assertTrue(client.getResponseBody().contains("\"unsaved\":true"));
            request(client, "POST", MANAGER2 + "/api/hosts/persist", token, null, 404);
            request(client, "POST", MANAGER2 + "/api/config/store", token, "{}", 200);
            Map<String, Object> res = parseObject(client.getResponseBody());
            Assert.assertEquals(Boolean.TRUE, res.get("ok"));
            Assert.assertEquals("conf/server.xml", res.get("file"));
            String backup = (String) res.get("backup");
            Assert.assertNotNull("Expected a backup file name", backup);
            Assert.assertTrue(new File(conf, backup).isFile());
            String written = readFile(new File(conf, "server.xml"));
            Assert.assertTrue(written, written.contains("saved.hosts.test"));
            request(client, "GET", MANAGER2 + "/api/hosts", null, null, 200);
            Assert.assertTrue(client.getResponseBody().contains("\"unsaved\":false"));
        } finally {
            request(client, "DELETE", MANAGER2 + "/api/hosts/saved.hosts.test", token, null, 200);
        }

        client.disconnect();
    }


    /*
     * The page says when the running configuration is not the one in the files. A change makes it so, one that was
     * refused does not, and a save ends it. A servlet that was added is in no file that a save writes.
     */
    @Test
    public void testChangesThatAreNotSaved() throws Exception {
        setup();

        File conf = storeConf();
        try (PrintWriter pw = new PrintWriter(new File(conf, "server.xml"), StandardCharsets.UTF_8)) {
            pw.println("<Server port=\"8005\" shutdown=\"SHUTDOWN\"></Server>");
        }

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String contextId = selfContextId(fetchTree(client));
        String hostId = hostIdOf(contextId);
        Assert.assertFalse(unsaved(client));

        request(client, "POST", MANAGER2 + "/api/config/attributes", token,
                "{\"id\":\"" + hostId + "\",\"values\":{\"startStopThreads\":\"many\"}}", 400);
        request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + contextId +
                "\",\"type\":\"wrapper\",\"name\":\"added\"," +
                "\"servletClass\":\"org.apache.catalina.servlets.DefaultServlet\"," +
                "\"urlPatterns\":[\"/added\"]}", 200);
        request(client, "POST", MANAGER2 + "/api/config/attributes", token,
                "{\"id\":\"" + contextId + "/wrapper/added\",\"values\":{\"loadOnStartup\":\"3\"}}", 200);
        Assert.assertFalse(unsaved(client));

        String[][] changes = {
                { "POST", "/api/config/attributes", "{\"id\":\"" + hostId + "\",\"values\":{\"copyXML\":true}}" },
                { "POST", "/api/config/attribute",
                        "{\"id\":\"" + hostId + "\",\"name\":\"copyXML\",\"value\":false}" },
                { "POST", "/api/config/child",
                        "{\"parent\":\"" + hostId + "\",\"type\":\"alias\",\"alias\":\"other.test\"}" },
                { "DELETE", "/api/config/child",
                        "{\"id\":\"" + hostId + "/alias/other.test\",\"confirm\":\"other.test\"}" },
                { "POST", "/api/hosts", "{\"name\":\"unsaved.hosts.test\"}" },
                { "DELETE", "/api/hosts/unsaved.hosts.test", null } };
        for (String[] change : changes) {
            request(client, change[0], MANAGER2 + change[1], token, change[2], 200);
            Assert.assertTrue(change[0] + " " + change[1], unsaved(client));
            request(client, "POST", MANAGER2 + "/api/config/store", token, "{}", 200);
            Assert.assertFalse("after the save", unsaved(client));
        }

        // A save that does not work does not end it.
        request(client, "POST", MANAGER2 + "/api/config/attributes", token,
                "{\"id\":\"" + hostId + "\",\"values\":{\"copyXML\":true}}", 200);
        File inTheWay = new File(conf, "server.xml.new");
        Assert.assertTrue(inTheWay.mkdir());
        try {
            request(client, "POST", MANAGER2 + "/api/config/store", token, "{}", 500);
            Assert.assertTrue(unsaved(client));
        } finally {
            Assert.assertTrue(inTheWay.delete());
        }
        request(client, "POST", MANAGER2 + "/api/config/store", token, "{}", 200);
        Assert.assertFalse(unsaved(client));

        client.disconnect();
    }


    /*
     * The page shows what was changed and not saved: the component, the setting with its value before the first change
     * and the one that it has now, and who did it. What was taken back is no change.
     */
    @Test
    public void testListOfChangesThatAreNotSaved() throws Exception {
        setup();

        File conf = storeConf();
        try (PrintWriter pw = new PrintWriter(new File(conf, "server.xml"), StandardCharsets.UTF_8)) {
            pw.println("<Server port=\"8005\" shutdown=\"SHUTDOWN\"></Server>");
        }

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        Map<String, Object> tree = fetchTree(client);
        String hostId = hostIdOf(selfContextId(tree));
        String connectorId = (String) firstChildOfType(firstChildOfType(tree, "service"), "connector").get("id");
        Assert.assertEquals(List.of(), changes(client));

        // Changed twice: from the first value to the last one
        for (String threads : new String[] { "2", "3" }) {
            request(client, "POST", MANAGER2 + "/api/config/attributes", token, "{\"id\":\"" + hostId +
                    "\",\"values\":{\"startStopThreads\":\"" + threads + "\"}}", 200);
        }
        request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                "{\"id\":\"" + hostId + "\",\"name\":\"copyXML\",\"value\":true}", 200);
        // One of these is refused
        request(client, "POST", MANAGER2 + "/api/config/attributes", token, "{\"id\":\"" + connectorId +
                "\",\"values\":{\"acceptCount\":\"many\",\"proxyName\":\"www.example.com\"}}", 200);
        Assert.assertEquals(List.of("changed localhost startStopThreads 1 3", "changed localhost copyXML false true",
                "changed " + connectorName(client) + " proxyName null www.example.com"), changes(client));
        Assert.assertEquals("manager1", list(client).get(0).get("user"));
        Assert.assertEquals("host", list(client).get(0).get("type"));
        Assert.assertEquals(hostId, list(client).get(0).get("id"));
        Assert.assertTrue(System.currentTimeMillis() - ((Number) list(client).get(0).get("time")).longValue() < 60000);

        // Back at the old value
        request(client, "POST", MANAGER2 + "/api/config/attributes", token, "{\"id\":\"" + hostId +
                "\",\"values\":{\"startStopThreads\":\"1\",\"copyXML\":false}}", 200);
        request(client, "POST", MANAGER2 + "/api/config/attributes", token,
                "{\"id\":\"" + connectorId + "\",\"values\":{\"proxyName\":\"\"}}", 200);
        Assert.assertEquals(List.of(), changes(client));
        Assert.assertFalse("Everything is as it was", unsaved(client));

        // A component that was added has its settings with it, and leaves nothing behind when it is removed again.
        request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + hostId +
                "\",\"type\":\"valve\",\"className\":\"org.apache.catalina.valves.StuckThreadDetectionValve\"}", 200);
        String valveId = (String) findChild(findChildById(fetchTree(client), hostId), "valve",
                "StuckThreadDetectionValve").get("id");
        request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                "{\"id\":\"" + valveId + "\",\"name\":\"threshold\",\"value\":\"77\"}", 200);
        Assert.assertEquals(List.of("added StuckThreadDetectionValve"), changes(client));
        Assert.assertEquals("localhost", getMap(list(client).get(0), "parent").get("name"));
        // The same list comes with what a save would write.
        requestRaw(client, "GET", MANAGER2 + "/api/config/store/preview", 200);
        Assert.assertEquals(1, getList(parseObject(client.getResponseBody()), "changes").size());
        remove(client, token, valveId, 200);
        Assert.assertEquals(List.of(), changes(client));
        Assert.assertFalse(unsaved(client));

        // Saved, it is a part of the configuration, and its removal is a change. What was changed in it is not.
        request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + hostId +
                "\",\"type\":\"valve\",\"className\":\"org.apache.catalina.valves.StuckThreadDetectionValve\"}", 200);
        request(client, "POST", MANAGER2 + "/api/config/store", token, "{}", 200);
        Assert.assertEquals(List.of(), changes(client));
        valveId = (String) findChild(findChildById(fetchTree(client), hostId), "valve", "StuckThreadDetectionValve")
                .get("id");
        request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                "{\"id\":\"" + valveId + "\",\"name\":\"threshold\",\"value\":\"77\"}", 200);
        remove(client, token, valveId, 200);
        Assert.assertEquals(List.of("removed StuckThreadDetectionValve"), changes(client));

        // Hosts and their aliases, whichever page they are changed on
        request(client, "POST", MANAGER2 + "/api/hosts", token, "{\"name\":\"listed.hosts.test\"}", 200);
        request(client, "POST", MANAGER2 + "/api/config/child", token,
                "{\"parent\":\"" + hostId + "\",\"type\":\"alias\",\"alias\":\"other.test\"}", 200);
        Assert.assertEquals(
                List.of("removed StuckThreadDetectionValve", "added listed.hosts.test", "added other.test"),
                changes(client));
        request(client, "DELETE", MANAGER2 + "/api/hosts/listed.hosts.test", token, null, 200);
        remove(client, token, hostId + "/alias/other.test", 200);
        Assert.assertEquals(List.of("removed StuckThreadDetectionValve"), changes(client));

        // A save that does not work leaves the list as it is.
        File inTheWay = new File(conf, "server.xml.new");
        Assert.assertTrue(inTheWay.mkdir());
        try {
            request(client, "POST", MANAGER2 + "/api/config/store", token, "{}", 500);
            Assert.assertEquals(List.of("removed StuckThreadDetectionValve"), changes(client));
        } finally {
            Assert.assertTrue(inTheWay.delete());
        }
        request(client, "POST", MANAGER2 + "/api/config/store", token, "{}", 200);
        Assert.assertEquals(List.of(), changes(client));

        client.disconnect();
    }


    /*
     * Whatever is added is one line in the list, under the type that it has in the tree, and none when it is removed
     * again.
     */
    @Test
    public void testEveryKindOfAdditionIsListed() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        Map<String, Object> tree = fetchTree(client);
        String serviceId = (String) firstChildOfType(tree, "service").get("id");
        String contextId = selfContextId(tree);
        String hostId = hostIdOf(contextId);
        String engineId = hostId.substring(0, hostId.indexOf("/host/"));
        String namingId = contextId + "/namingResources/0";
        String valve = "\"className\":\"org.apache.catalina.valves.StuckThreadDetectionValve\"";
        String type = "\"jndiType\":\"java.lang.String\"";
        String[][] additions = { { "server", "service", "\"name\":\"listed\"" },
                { "server", "listener", "\"className\":\"org.apache.catalina.startup.VersionLoggerListener\"" },
                { serviceId, "connector", "\"port\":" + freePort() }, { serviceId, "executor", "\"name\":\"listed\"" },
                { engineId, "host", "\"name\":\"kinds.hosts.test\"" }, { engineId, "valve", valve },
                { hostId, "alias", "\"alias\":\"kinds.test\"" }, { hostId, "valve", valve },
                { hostId, "context", "\"path\":\"/listed\"" }, { contextId, "valve", valve },
                { namingId, "environment", "\"name\":\"a\"," + type + ",\"value\":\"x\"" },
                { namingId, "resource", "\"name\":\"b\",\"jndiType\":\"javax.sql.DataSource\"" },
                { namingId, "resourceLink", "\"name\":\"c\",\"global\":\"c\"," + type },
                { namingId, "resourceEnvRef", "\"name\":\"d\"," + type },
                { namingId, "ejb", "\"name\":\"e\"," + type + ",\"home\":\"a.B\",\"remote\":\"a.C\"" },
                { namingId, "localEjb", "\"name\":\"f\"," + type + ",\"home\":\"a.B\",\"local\":\"a.C\"" },
                { namingId, "serviceRef", "\"name\":\"g\"," + type } };
        for (String[] addition : additions) {
            request(client, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + addition[0] +
                    "\",\"type\":\"" + addition[1] + "\"," + addition[2] + "}", 200);
            List<Map<String, Object>> list = list(client);
            Assert.assertEquals(addition[1] + ": " + list, 1, list.size());
            Assert.assertEquals("added", list.get(0).get("action"));
            Assert.assertEquals(addition[1], list.get(0).get("type"));
            String confirm = String.valueOf(list.get(0).get("name"));
            request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                    "{\"id\":\"" + list.get(0).get("id") + "\",\"confirm\":\"" + confirm + "\"}", 200);
            Assert.assertEquals(addition[1], List.of(), changes(client));
            Assert.assertFalse(addition[1], unsaved(client));
        }

        client.disconnect();
    }


    /*
     * What is remembered of a change is in the system properties, which many can read: a password is not among it. The
     * list has the name of the setting and no value.
     */
    @Test
    public void testChangeOfASecretIsListedWithoutIt() throws Exception {
        setup();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        request(client, "POST", MANAGER2 + "/api/config/attribute", token,
                "{\"id\":\"server\",\"name\":\"shutdown\",\"value\":\"only-we-know\"}", 200);
        Assert.assertEquals(List.of("changed StandardServer shutdown - -"), changes(client));
        Assert.assertFalse(client.getResponseBody(), client.getResponseBody().contains("only-we-know"));
        for (Object value : System.getProperties().values()) {
            Assert.assertFalse(String.valueOf(value).contains("only-we-know"));
        }

        client.disconnect();
    }


    /*
     * The options of a JNDI entry are kept as text, whatever they are. The list has their values all the same, unless
     * the text could be a secret, and knows when they are as they were.
     */
    @Test
    public void testChangeOfAResourceIsListedWithItsValues() throws Exception {
        setup(true);
        String database = "server/namingResources/0/resource/ListedUsers";
        String pool = "server/namingResources/0/resource/ListedPool";
        ContextResource users = new ContextResource();
        users.setName("ListedUsers");
        users.setType(UserDatabase.class.getName());
        users.setDescription("Before");
        users.setProperty("factory", "org.apache.catalina.users.MemoryUserDatabaseFactory");
        users.setProperty("pathname", new File(getTemporaryDirectory(), "conf/tomcat-users.xml").getAbsolutePath());
        users.setProperty("readonly", "false");
        getTomcatInstance().getServer().getGlobalNamingResources().addResource(users);
        ContextResource connections = new ContextResource();
        connections.setName("ListedPool");
        connections.setType("javax.sql.DataSource");
        connections.setProperty("factory", "org.apache.tomcat.dbcp.dbcp2.BasicDataSourceFactory");
        connections.setProperty("maxTotal", "8");
        connections.setProperty("password", "11111");
        connections.setProperty("url", "jdbc:test:one");
        connections.setProperty("someSwitch", "true");
        getTomcatInstance().getServer().getGlobalNamingResources().addResource(connections);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        // Yes or no is the same as in every other place, and a setting that was not set has no value.
        set(client, token, database, "\"readonly\":\"true\",\"description\":\"After\",\"watchSource\":\"false\"");
        Assert.assertEquals(List.of("changed ListedUsers readonly false true",
                "changed ListedUsers description Before After", "changed ListedUsers watchSource null false"),
                changes(client));
        Assert.assertEquals(Boolean.FALSE, list(client).get(0).get("from"));
        Assert.assertEquals(Boolean.TRUE, list(client).get(0).get("to"));
        // Not set any more
        set(client, token, database, "\"description\":\"\"");
        Assert.assertEquals("After is nowhere", List.of("changed ListedUsers readonly false true",
                "changed ListedUsers watchSource null false", "changed ListedUsers description Before "),
                changes(client));
        // As it was
        set(client, token, database, "\"readonly\":\"false\",\"description\":\"Before\",\"watchSource\":\"\"");
        Assert.assertEquals(List.of(), changes(client));
        Assert.assertFalse("Everything is as it was", unsaved(client));

        // A number and a switch, also one that is not known, and what is or can have a password, also one of digits
        set(client, token, pool, "\"maxTotal\":\"9\",\"someSwitch\":\"false\",\"password\":\"22222\"," +
                "\"url\":\"jdbc:test:two?password=only-we-know\"");
        Assert.assertEquals(List.of("changed ListedPool maxTotal 8 9", "changed ListedPool someSwitch true false",
                "changed ListedPool password - -", "changed ListedPool url - -"), changes(client));
        // Once a value was not remembered, the one that is saved is not known any more
        set(client, token, pool, "\"password\":\"true\"");
        set(client, token, pool, "\"password\":\"false\"");
        Assert.assertEquals("Not from true to false", List.of("changed ListedPool maxTotal 8 9",
                "changed ListedPool someSwitch true false", "changed ListedPool url - -",
                "changed ListedPool password - -"), changes(client));
        for (Object value : System.getProperties().values()) {
            String text = String.valueOf(value);
            Assert.assertFalse(text, text.contains("11111") || text.contains("22222") || text.contains("jdbc:test:"));
        }

        client.disconnect();
    }


    private void set(SimpleHttpClient client, String token, String id, String values) throws Exception {
        request(client, "POST", MANAGER2 + "/api/config/attributes", token,
                "{\"id\":\"" + id + "\",\"values\":{" + values + "}}", 200);
    }


    /*
     * The text of server.xml: what is written, what is refused, and what is said about a file that is not the one in
     * use.
     */
    @Test
    public void testTextOfTheFile() throws Exception {
        File conf = storeConf();
        File file = new File(conf, "server.xml");
        setup();
        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        String api = MANAGER2 + "/api/config/file";

        // A server that was started without one
        request(client, "GET", api, null, null, 404);
        Assert.assertEquals("FILE_MISSING", parseObject(client.getResponseBody()).get("error"));
        request(client, "POST", api, token, "{\"text\":\"<Server/>\"}", 404);
        Assert.assertFalse(file.exists());
        Assert.assertEquals(Boolean.FALSE, tree(client).get("hasFile"));
        Assert.assertEquals(Boolean.FALSE, tree(client).get("fileEdited"));

        // What is in use is written to the file, and that is no change of the file.
        request(client, "POST", MANAGER2 + "/api/config/store", token, "{}", 200);
        Assert.assertEquals(Boolean.TRUE, tree(client).get("hasFile"));
        Assert.assertEquals(Boolean.FALSE, tree(client).get("fileEdited"));
        request(client, "GET", api, null, null, 200);
        Map<String, Object> loaded = parseObject(client.getResponseBody());
        String inUse = readFile(file);
        Assert.assertEquals(inUse, loaded.get("text"));
        Assert.assertEquals("conf/server.xml", loaded.get("path"));
        Assert.assertEquals(file.lastModified(), ((Number) loaded.get("modified")).longValue());

        // Refused, with the line, and nothing is written
        request(client, "POST", api, token, text("<Server>\n<Service>\n</Server>", null), 400);
        Map<String, Object> refused = parseObject(client.getResponseBody());
        Assert.assertEquals("INVALID_XML", refused.get("error"));
        Assert.assertEquals(3, ((Number) refused.get("line")).intValue());
        request(client, "POST", api, token, "{}", 400);
        Assert.assertEquals("INVALID_BODY", parseObject(client.getResponseBody()).get("error"));
        request(client, "POST", api, token, text("<Server><Listener className='org.example.None'/></Server>", null),
                400);
        // Somebody else was faster
        request(client, "POST", api, token, text("<Server/>", Long.valueOf(file.lastModified() - 1)), 409);
        Assert.assertEquals("FILE_CHANGED", parseObject(client.getResponseBody()).get("error"));
        Assert.assertEquals(inUse, readFile(file));
        Assert.assertEquals(0, backups(conf).length);

        // The same text is not written, and leaves no backup behind.
        request(client, "POST", api, token, text(inUse, Long.valueOf(file.lastModified())), 200);
        Assert.assertNull(parseObject(client.getResponseBody()).get("backup"));
        Assert.assertEquals(0, backups(conf).length);

        // Written with a copy of the old file, for the next start: the running server is as it was.
        Object before = tree(client).get("tree");
        String edited = "<Server port=\"-1\">\n  <!-- by hand -->\n  <Listener" +
                " className=\"org.apache.catalina.startup.VersionLoggerListener\"/>\n</Server>\n";
        request(client, "POST", api, token, text(edited, Long.valueOf(file.lastModified())), 200);
        Map<String, Object> saved = parseObject(client.getResponseBody());
        Assert.assertEquals(edited, readFile(file));
        Assert.assertEquals(file.lastModified(), ((Number) saved.get("modified")).longValue());
        Assert.assertArrayEquals(new String[] { (String) saved.get("backup") }, backups(conf));
        Assert.assertEquals(inUse, readFile(new File(conf, (String) saved.get("backup"))));
        Assert.assertEquals(before, tree(client).get("tree"));
        Assert.assertEquals(Boolean.FALSE, tree(client).get("unsaved"));

        // A save of what is in use would take the text away again, and says so before.
        Assert.assertEquals(Boolean.TRUE, tree(client).get("fileEdited"));
        requestRaw(client, "GET", MANAGER2 + "/api/config/store/preview", 200);
        Assert.assertEquals(Boolean.TRUE, parseObject(client.getResponseBody()).get("fileEdited"));
        // The old text is what is in use, whoever writes it.
        Files.writeString(file.toPath(), inUse);
        Assert.assertEquals(Boolean.FALSE, tree(client).get("fileEdited"));
        Files.writeString(file.toPath(), edited);
        Assert.assertEquals(Boolean.TRUE, tree(client).get("fileEdited"));
        request(client, "POST", MANAGER2 + "/api/config/store", token, "{}", 200);
        Assert.assertEquals(Boolean.FALSE, tree(client).get("fileEdited"));

        // Not for an account that may only look
        client.disconnect();
        SimpleHttpClient viewer = new TestClient();
        viewer.setPort(getPort());
        viewer.connect();
        loginAndGetToken(viewer, "status1");
        request(viewer, "GET", api, null, null, 403);
        viewer.disconnect();
    }


    private static String text(String text, Long modified) {
        return "{\"text\":\"" + JSONFilter.escape(text) + "\",\"modified\":" + modified + "}";
    }


    private static String[] backups(File conf) {
        return conf.list((dir, name) -> name.startsWith("server.xml."));
    }


    private Map<String, Object> tree(SimpleHttpClient client) throws Exception {
        request(client, "GET", MANAGER2 + "/api/config/tree", null, null, 200);
        return parseObject(client.getResponseBody());
    }


    private String connectorName(SimpleHttpClient client) throws Exception {
        return (String) firstChildOfType(firstChildOfType(fetchTree(client), "service"), "connector").get("name");
    }


    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> list(SimpleHttpClient client) throws Exception {
        request(client, "GET", MANAGER2 + "/api/config/changes", null, null, 200);
        List<Map<String, Object>> list = new ArrayList<>();
        for (Object change : getList(parseObject(client.getResponseBody()), "changes")) {
            list.add((Map<String, Object>) change);
        }
        return list;
    }


    private List<String> changes(SimpleHttpClient client) throws Exception {
        List<String> changes = new ArrayList<>();
        for (Map<String, Object> change : list(client)) {
            String text = change.get("action") + " " + change.get("name");
            if (change.containsKey("setting")) {
                text += " " + change.get("setting") + " " + (change.containsKey("from") ? change.get("from") : "-") +
                        " " + (change.containsKey("to") ? change.get("to") : "-");
            }
            changes.add(text);
        }
        return changes;
    }


    private boolean unsaved(SimpleHttpClient client) throws Exception {
        request(client, "GET", MANAGER2 + "/api/config/tree", null, null, 200);
        return Boolean.TRUE.equals(parseObject(client.getResponseBody()).get("unsaved"));
    }
}
