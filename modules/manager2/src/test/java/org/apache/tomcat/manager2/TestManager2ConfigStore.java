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

/**
 * Persistence through the manager2 configuration API: the global naming resources round trip and the store
 * preview and save of {@code server.xml} (with backups) to the redirected store base, together with the files of the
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
            File storeBase = new File(getTemporaryDirectory(), "store-naming-base");
            File storeConf = new File(storeBase, "conf");
            Assert.assertTrue(storeConf.mkdirs());
            addDeleteOnTearDown(storeBase);
            setStoreBase(storeBase);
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

        File storeBase = new File(getTemporaryDirectory(), "store-preview-base");
        File conf = new File(storeBase, "conf");
        Assert.assertTrue(conf.mkdirs());
        addDeleteOnTearDown(storeBase);
        setStoreBase(storeBase);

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

        File storeBase = new File(getTemporaryDirectory(), "store-base");
        File conf = new File(storeBase, "conf");
        Assert.assertTrue(conf.mkdirs());
        addDeleteOnTearDown(storeBase);
        setStoreBase(storeBase);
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
                request(client, "DELETE", MANAGER2 + "/api/config/child", token,
                        "{\"id\":\"" + hostId + "/alias/store-test-alias\"}", 200);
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
        File conf = storeConf("store-unchanged");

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
        storeConf("store-changed");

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
        storeConf("store-restart");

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
        File conf = storeConf("store-concurrent");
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
        File conf = storeConf("store-archive");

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
        File conf = storeConf("store-permissions");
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
        File conf = storeConf("store-failing");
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
        Assert.assertEquals(List.of("server.xml"), List.of(conf.list()));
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


    private File storeConf(String name) throws Exception {
        File storeBase = new File(getTemporaryDirectory(), name);
        File conf = new File(storeBase, "conf");
        Assert.assertTrue(conf.mkdirs());
        addDeleteOnTearDown(storeBase);
        setStoreBase(storeBase);
        return conf;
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
     * The "Save" of the Hosts page writes the configuration as the Configuration page does. It asked the host
     * manager, which hands the work to a component that a server has only when its server.xml configures it. The
     * default one does not, and there the button answered "please enable StoreConfig". It was also a second way to
     * write server.xml, without what the first one takes care of.
     */
    @Test
    public void testSaveOfTheHostsPageIsTheSaveOfTheConfiguration() throws Exception {
        setup();

        File storeBase = new File(getTemporaryDirectory(), "store-hosts-base");
        File conf = new File(storeBase, "conf");
        Assert.assertTrue(conf.mkdirs());
        addDeleteOnTearDown(storeBase);
        setStoreBase(storeBase);
        try (PrintWriter pw = new PrintWriter(new File(conf, "server.xml"), StandardCharsets.UTF_8)) {
            pw.println("<Server port=\"8005\" shutdown=\"SHUTDOWN\"></Server>");
        }

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        request(client, "POST", MANAGER2 + "/api/hosts", token, "{\"name\":\"saved.hosts.test\"}", 200);
        try {
            request(client, "POST", MANAGER2 + "/api/hosts/persist", token, null, 200);
            Map<String, Object> res = parseObject(client.getResponseBody());
            Assert.assertEquals(Boolean.TRUE, res.get("ok"));
            Assert.assertEquals("conf/server.xml", res.get("file"));
            String backup = (String) res.get("backup");
            Assert.assertNotNull("Expected a backup file name", backup);
            Assert.assertTrue(new File(conf, backup).isFile());
            String written = readFile(new File(conf, "server.xml"));
            Assert.assertTrue(written, written.contains("saved.hosts.test"));
        } finally {
            request(client, "DELETE", MANAGER2 + "/api/hosts/saved.hosts.test", token, null, 200);
        }

        client.disconnect();
    }
}
