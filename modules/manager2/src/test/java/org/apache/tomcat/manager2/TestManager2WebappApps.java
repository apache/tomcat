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

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import jakarta.servlet.MultipartConfigElement;

import org.junit.Assert;
import org.junit.Test;

import static org.apache.catalina.startup.SimpleHttpClient.CRLF;
import org.apache.catalina.Context;
import org.apache.catalina.Engine;
import org.apache.catalina.Host;
import org.apache.catalina.Manager;
import org.apache.catalina.Session;
import org.apache.catalina.Valve;
import org.apache.catalina.Wrapper;
import org.apache.catalina.session.StandardSession;
import org.apache.catalina.startup.SimpleHttpClient;
import org.apache.catalina.valves.RemoteCIDRValve;
import org.apache.tomcat.util.buf.ByteChunk;

/**
 * The application lifecycle API of the manager2 webapp: listing, start/stop/undeploy, deployment from a server-side
 * WAR, the session endpoints and the host and resource listings.
 */
public class TestManager2WebappApps extends Manager2WebappTestBase {

    @Test
    public void testAppLifecycleAndList() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        // The list of applications includes the test app.
        request(client, "GET", MANAGER2 + "/api/apps", null, null, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"path\":\"" + TESTAPP + "\""));

        // The test app is deployed and serving.
        requestRaw(client, "GET", TESTAPP + "/", 200);

        // Stop the test app.
        request(client, "POST", MANAGER2 + "/api/apps/testapp/stop?path=%2Ftestapp", token, "{}", 200);
        Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));
        requestRaw(client, "GET", TESTAPP + "/", 404);

        // A reload of an application that is not running is answered in plain words, not with the exception
        // that the reload ran into.
        request(client, "POST", MANAGER2 + "/api/apps/testapp/reload?path=%2Ftestapp", token, "{}", 400);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"error\":\"NOT_RUNNING\""));
        Assert.assertFalse(client.getResponseBody(), client.getResponseBody().contains("Exception"));

        // Start it again.
        request(client, "POST", MANAGER2 + "/api/apps/testapp/start?path=%2Ftestapp", token, "{}", 200);
        Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));
        requestRaw(client, "GET", TESTAPP + "/", 200);

        // Undeploy it.
        request(client, "DELETE", MANAGER2 + "/api/apps/testapp?path=%2Ftestapp", token, null, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));
        requestRaw(client, "GET", TESTAPP + "/", 404);

        client.disconnect();
    }


    @Test
    public void testDeleteOnlyUndeploysExactPath() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        // Undeploy stops the application and deletes its files, so only the
        // exact undeploy path may trigger it. None of these paths is one. The
        // first three are what is left of a request to remove a session
        // attribute named "", "." or ".." once the URL has been normalized.
        String[] paths = { "/api/apps/testapp/sessions/0123/attributes/",
                "/api/apps/testapp/sessions/0123/attributes/.", "/api/apps/testapp/sessions/0123/attributes/..",
                "/api/apps/testapp/sessions", "/api/apps/testapp/" };
        for (String path : paths) {
            request(client, "DELETE", MANAGER2 + path + "?path=%2Ftestapp", token, null, 404);
            // The application is still deployed and serving.
            requestRaw(client, "GET", TESTAPP + "/", 200);
        }

        // The exact path still undeploys the application.
        request(client, "DELETE", MANAGER2 + "/api/apps/testapp?path=%2Ftestapp", token, null, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));
        requestRaw(client, "GET", TESTAPP + "/", 404);

        client.disconnect();
    }


    @Test
    public void testDeleteUndeploysNestedContextPath() throws Exception {
        setup(false);
        // A context path with several segments reaches the API with a %2F in
        // the request path, which the connector has to be told to decode.
        getTomcatInstance().getConnector().setEncodedSolidusHandling("decode");

        File warFile = createTestWar();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String body = "{\"path\":\"/nested/app\",\"war\":\"file://" + warFile.getAbsolutePath() + "\"}";
        request(client, "POST", MANAGER2 + "/api/apps/deploy", token, body, 200);
        requestRaw(client, "GET", "/nested/app/", 200);

        // More than the context path is not an undeploy request, and neither
        // is a path that names a different application than the parameter.
        request(client, "DELETE", MANAGER2 + "/api/apps/nested%2Fapp%2Fsessions?path=%2Fnested%2Fapp", token, null,
                404);
        request(client, "DELETE", MANAGER2 + "/api/apps/nested%2Fother?path=%2Fnested%2Fapp", token, null, 404);
        requestRaw(client, "GET", "/nested/app/", 200);

        // Exactly the context path is.
        request(client, "DELETE", MANAGER2 + "/api/apps/nested%2Fapp?path=%2Fnested%2Fapp", token, null, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));
        requestRaw(client, "GET", "/nested/app/", 404);

        client.disconnect();
    }


    @Test
    public void testResultDoesNotDependOnLanguage() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        // The inherited operations report their result as text only: it is a
        // success when it starts with "OK -". The translations of that text
        // cannot be relied on for this, so it is always English and the same
        // request has the same result whatever language the client asks for.
        for (String language : new String[] { null, "en", "de", "es", "fr", "ja", "ko", "ru", "zh-CN" }) {
            // The application is there already, and there is no such host.
            request(client, "POST", MANAGER2 + "/api/apps/deploy", token,
                    "{\"path\":\"/testapp\",\"war\":\"file:///no/such.war\"}", language, 400);
            Assert.assertTrue(language, client.getResponseBody().contains("\"error\":\"OPERATION_FAILED\""));
            Assert.assertTrue(language, client.getResponseBody()
                    .contains("\"message\":\"FAIL - Application already exists at path [/testapp]\""));
            request(client, "POST", MANAGER2 + "/api/hosts/nosuchhost/stop", token, "{}", language, 400);
            Assert.assertTrue(language, client.getResponseBody().contains("\"error\":\"OPERATION_FAILED\""));
            Assert.assertTrue(language,
                    client.getResponseBody().contains("\"message\":\"FAIL - Host name [nosuchhost] does not exist\""));

            // The test app can be stopped and started again.
            request(client, "POST", MANAGER2 + "/api/apps/testapp/stop?path=%2Ftestapp", token, "{}", language, 200);
            Assert.assertTrue(language, client.getResponseBody()
                    .contains("\"message\":\"OK - Stopped application at context path [/testapp]\""));
            request(client, "POST", MANAGER2 + "/api/apps/testapp/start?path=%2Ftestapp", token, "{}", language, 200);
            Assert.assertTrue(language, client.getResponseBody()
                    .contains("\"message\":\"OK - Started application at context path [/testapp]\""));
        }

        client.disconnect();
    }

    @Test
    public void testHostsEndpoint() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");

        request(client, "GET", MANAGER2 + "/api/hosts", null, null, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"name\":\"localhost\""));
        Assert.assertTrue(client.getResponseBody().contains("\"state\":\"running\""));
        Assert.assertTrue(client.getResponseBody().contains("\"self\":true"));
        Assert.assertTrue(client.getResponseBody().contains("\"default\":true"));

        client.disconnect();
    }


    /*
     * A host starts whether its applications do or not, and says nothing about them: the list has how many are
     * running and which ones are not.
     */
    @Test
    public void testApplicationsOfAHost() throws Exception {
        setup(false);
        File appBase = new File(getTemporaryDirectory(), "apps.hosts.test");
        addDeleteOnTearDown(appBase);
        for (String name : new String[] { "good", "bad" }) {
            File webInf = new File(appBase, name + "/WEB-INF");
            Assert.assertTrue(webInf.mkdirs());
            Files.writeString(new File(webInf, "web.xml").toPath(),
                    "<web-app xmlns=\"https://jakarta.ee/xml/ns/jakartaee\" version=\"6.1\">" +
                            ("bad".equals(name) ? "<listener><listener-class>no.Such</listener-class></listener>" :
                                    "") +
                            "</web-app>");
        }

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        String hosts = MANAGER2 + "/api/hosts";

        request(client, "POST", hosts, token, "{\"name\":\"apps.hosts.test\"}", 200);
        request(client, "GET", hosts, null, null, 200);
        String body = client.getResponseBody();
        Assert.assertTrue(body, body.contains("\"state\":\"running\",\"self\":false,\"default\":false," +
                "\"applications\":{\"total\":2,\"running\":1,\"sessions\":0,\"failed\":[{" +
                "\"host\":\"apps.hosts.test\",\"path\":\"/bad\""));
        Assert.assertTrue(body, body.contains("\"stopped\":[],\"log\":"));

        Context good = (Context) getTomcatInstance().getEngine().findChild("apps.hosts.test").findChild("/good");
        good.getManager().createSession(null);
        request(client, "GET", hosts, null, null, 200);
        body = client.getResponseBody();
        Assert.assertTrue(body, body.contains("{\"total\":2,\"running\":1,\"sessions\":1,"));

        // One that somebody stopped is no failure
        good.stop();
        request(client, "GET", hosts, null, null, 200);
        body = client.getResponseBody();
        Assert.assertTrue(body, body.contains("\"stopped\":[{\"host\":\"apps.hosts.test\",\"path\":\"/good\""));
        Assert.assertTrue(body, body.contains("\"failed\":[{\"host\":\"apps.hosts.test\",\"path\":\"/bad\""));
        good.start();

        // The applications of a stopped host stop with it
        request(client, "POST", hosts + "/apps.hosts.test/stop", token, "{}", 200);
        request(client, "GET", hosts, null, null, 200);
        body = client.getResponseBody();
        Assert.assertTrue(body, body.contains("\"state\":\"stopped\",\"self\":false,\"default\":false," +
                "\"applications\":{\"total\":2,\"running\":0,\"sessions\":0,"));

        // The files are there when the host is not any more, as the page says
        request(client, "DELETE", hosts + "/apps.hosts.test", token, null, 200);
        Assert.assertTrue(new File(appBase, "good/WEB-INF/web.xml").isFile());

        client.disconnect();
    }


    /*
     * Any text was taken as the name of a host. One with a name that no request can ask for was created, with a
     * folder, and never reached.
     */
    @Test
    public void testNewHostNeedsANameThatARequestCanHave() throws Exception {
        setup(false);
        Engine engine = getTomcatInstance().getEngine();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        String hosts = MANAGER2 + "/api/hosts";

        for (String name : new String[] { "", ".", "..", "my host", "http://name.hosts.test", "name.hosts.test:8080",
                "name.hosts.test/shop", "name..hosts.test", "-name.hosts.test", "*.hosts.test" }) {
            request(client, "POST", hosts, token, "{\"name\":\"" + name + "\"}", 400);
            Assert.assertTrue(name, client.getResponseBody().contains("\"error\":\"INVALID_NAME\""));
            Assert.assertTrue(name, client.getResponseBody().contains("\"field\":\"name\""));
        }
        for (String alias : new String[] { "http://name.hosts.test", "name.hosts.test:8080", "*", "*.", "a.*.test" }) {
            request(client, "POST", hosts, token,
                    "{\"name\":\"name.hosts.test\",\"aliases\":[\"free.hosts.test\",\"" + alias + "\"]}", 400);
            Assert.assertTrue(alias, client.getResponseBody().contains("\"error\":\"INVALID_NAME\""));
            Assert.assertTrue(alias, client.getResponseBody().contains("\"field\":\"aliases\""));
        }
        // A folder outside of the one of the server has to be given with its whole path
        request(client, "POST", hosts, token, "{\"name\":\"name.hosts.test\",\"appBase\":\"../elsewhere\"}", 400);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"INVALID_PATH\""));
        Assert.assertTrue(client.getResponseBody().contains("\"field\":\"appBase\""));
        Assert.assertEquals(1, engine.findChildren().length);
        Assert.assertFalse(new File(getTemporaryDirectory(), "name.hosts.test").exists());

        File outside = new File(getTemporaryDirectory(), "../" + getTemporaryDirectory().getName() + "-outside");
        addDeleteOnTearDown(outside.getCanonicalFile());
        addDeleteOnTearDown(new File(getTemporaryDirectory(), "10.1.2.3"));
        request(client, "POST", hosts, token, "{\"name\":\"Name-1.hosts.test\",\"aliases\":[\"*.name.hosts.test\"]," +
                "\"appBase\":\"" + outside.getCanonicalPath().replace("\\", "\\\\") + "\"}", 200);
        request(client, "POST", hosts, token, "{\"name\":\"10.1.2.3\",\"aliases\":[\"[2001:db8::1]\"]}", 200);
        request(client, "DELETE", hosts + "/name-1.hosts.test", token, null, 200);
        request(client, "DELETE", hosts + "/10.1.2.3", token, null, 200);

        client.disconnect();
    }


    /*
     * A name leads to one host. The Hosts page adds a host with the code of the host manager, which only asks
     * whether a host has the name of the new one: a new host whose name was an alias of a host, or with an alias that
     * was taken, was created and never reached under that name.
     */
    @Test
    public void testNewHostCannotTakeANameThatIsTaken() throws Exception {
        setup(false);
        Engine engine = getTomcatInstance().getEngine();
        getTomcatInstance().getHost().addAlias("taken.hosts.test");

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String[] refused = {
                // An alias that is an alias of a host, in a list and in any spelling.
                "{\"name\":\"new.hosts.test\",\"aliases\":[\"free.hosts.test\",\"TAKEN.hosts.test\"]}",
                // An alias that is the name of a host, in text separated by commas.
                "{\"name\":\"new.hosts.test\",\"aliases\":\"free.hosts.test, localhost\"}",
                // The name of the new host is an alias of a host.
                "{\"name\":\"Taken.Hosts.Test\"}" };
        for (String body : refused) {
            request(client, "POST", MANAGER2 + "/api/hosts", token, body, 409);
            Assert.assertTrue(body, client.getResponseBody().contains("\"error\":\"DUPLICATE\""));
            Assert.assertTrue(body, client.getResponseBody().contains("leads to the host [localhost]"));
            Assert.assertEquals(body, 1, engine.findChildren().length);
        }

        // So is the name of a host
        request(client, "POST", MANAGER2 + "/api/hosts", token, "{\"name\":\"LOCALHOST\"}", 409);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"DUPLICATE\""));
        Assert.assertTrue(client.getResponseBody().contains("\"field\":\"name\""));

        // Names that are free are given to the new host.
        request(client, "POST", MANAGER2 + "/api/hosts", token,
                "{\"name\":\"new.hosts.test\",\"aliases\":[\"free.hosts.test\"]}", 200);
        Host added = (Host) engine.findChild("new.hosts.test");
        Assert.assertNotNull(added);
        Assert.assertEquals(List.of("free.hosts.test"), List.of(added.findAliases()));
        request(client, "DELETE", MANAGER2 + "/api/hosts/new.hosts.test", token, null, 200);

        client.disconnect();
    }


    /*
     * "Deploy the manager webapp to this host" of the Hosts page. The code of the host manager, which adds the host,
     * takes the manager from a file that only the host manager has (WEB-INF/manager.xml, which names the classic
     * manager): with the option, a host was never added. A host that is added with it gets this web application, at
     * the path that it has here and with the settings that it comes with.
     */
    @Test
    public void testNewHostWithTheManager() throws Exception {
        setup(false);
        Engine engine = getTomcatInstance().getEngine();
        // The descriptors of the applications of a host are kept below conf, which the server of a test does not have.
        File conf = new File(getTemporaryDirectory(), "conf");
        Assert.assertTrue(conf.mkdirs() || conf.isDirectory());
        addDeleteOnTearDown(conf);
        addDeleteOnTearDown(new File(getTemporaryDirectory(), "managed.hosts.test"));

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        request(client, "POST", MANAGER2 + "/api/hosts", token, "{\"name\":\"managed.hosts.test\",\"manager\":true}",
                200);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("[" + MANAGER2 + "]"));
        Host added = (Host) engine.findChild("managed.hosts.test");
        Assert.assertNotNull(added);

        // The manager of the new host: this web application, running, from the same files.
        Context here = (Context) getTomcatInstance().getHost().findChild(MANAGER2);
        Context there = (Context) added.findChild(MANAGER2);
        Assert.assertNotNull("The manager was not deployed to the new host", there);
        Assert.assertTrue(there.getState().isAvailable());
        Assert.assertEquals(new File(here.getDocBase()).getCanonicalFile(),
                new File(there.getDocBase()).getCanonicalFile());
        // As the web application comes: it may reach the server, and only local addresses may reach it.
        Assert.assertTrue(there.getPrivileged());
        boolean addressFilter = false;
        for (Valve valve : there.getPipeline().getValves()) {
            addressFilter |= valve instanceof RemoteCIDRValve;
        }
        Assert.assertTrue(addressFilter);
        File descriptor = new File(added.getConfigBaseFile(), "manager2.xml");
        Assert.assertTrue(descriptor.isFile());

        // Without the option a host gets no manager.
        addDeleteOnTearDown(new File(getTemporaryDirectory(), "plain.hosts.test"));
        request(client, "POST", MANAGER2 + "/api/hosts", token, "{\"name\":\"plain.hosts.test\"}", 200);
        Assert.assertNull(engine.findChild("plain.hosts.test").findChild(MANAGER2));

        request(client, "DELETE", MANAGER2 + "/api/hosts/plain.hosts.test", token, null, 200);
        request(client, "DELETE", MANAGER2 + "/api/hosts/managed.hosts.test", token, null, 200);
        client.disconnect();
    }


    @Test
    public void testResourcesEndpointDropsStatusLine() throws Exception {
        setup(false, true);

        File xmlFile = new File(getTemporaryDirectory(), "tomcat-users-resources.xml");
        writeUserDatabaseXml(xmlFile, "");
        addUserDatabase("UserDatabase", xmlFile, false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");

        request(client, "GET", MANAGER2 + "/api/resources", null, null, 200);
        String body = client.getResponseBody();
        // The registered resource is listed with its class name (the
        // resolved implementation class of the factory).
        Assert.assertTrue(body.contains("UserDatabase:org.apache.catalina.users.MemoryUserDatabase"));
        // The human readable status line the classic manager renders first
        // ("OK - Listed global resources of all types") is not part of the
        // resource list.
        Assert.assertFalse(body.contains("Listed global resources"));

        client.disconnect();
    }


    @Test
    public void testDeployFromServerWar() throws Exception {
        setup(false);

        File warFile = createTestWar();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        // Deploy from a server-side WAR location.
        String body = "{\"path\":\"/deployed\",\"war\":\"file://" + warFile.getAbsolutePath() + "\"}";
        request(client, "POST", MANAGER2 + "/api/apps/deploy", token, body, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));
        requestRaw(client, "GET", "/deployed/", 200);

        // Undeploy again.
        request(client, "DELETE", MANAGER2 + "/api/apps/deployed?path=%2Fdeployed", token, null, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));

        client.disconnect();
    }


    /*
     * An uploaded application that does not start was answered as a success: the page showed "the application was
     * not deployed" as good news and closed the dialog, and a script that looks at the status believed that the
     * deployment had worked.
     */
    @Test
    public void testUploadSaysWhenTheApplicationDoesNotStart() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        Host host = getTomcatInstance().getHost();

        // An application that starts.
        upload(client, token, "?path=%2Fuploaded", "uploaded.war", Files.readAllBytes(createTestWar().toPath()), 200);
        Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));
        requestRaw(client, "GET", "/uploaded/", 200);

        // One whose web.xml cannot be read, and one that is no archive at all: the answer is an error that says
        // what happened. The application is there, stopped, to be looked at and undeployed.
        upload(client, token, "?path=%2Fbroken", "broken.war", war("<web-app><servlet></web-app>"), 400);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"error\":\"NOT_STARTED\""));
        Assert.assertTrue(client.getResponseBody().contains("[/broken]"));
        Assert.assertNotNull(host.findChild("/broken"));
        Assert.assertFalse(host.findChild("/broken").getState().isAvailable());
        upload(client, token, "?path=%2Fcorrupt", "corrupt.war", "not an archive".getBytes(StandardCharsets.UTF_8),
                400);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"ok\":false"));

        for (String path : new String[] { "uploaded", "broken", "corrupt" }) {
            request(client, "DELETE", MANAGER2 + "/api/apps/" + path + "?path=%2F" + path, token, null, 200);
        }

        client.disconnect();
    }


    /*
     * The manager does not stop, reload or undeploy itself. It could be replaced, though: an upload or a deployment
     * for its own path with "replace" wrote the new archive over the manager and deployed that. With an archive that
     * does not start, the manager is gone, and with it the way to put it back.
     */
    @Test
    public void testManagerIsNotReplacedThroughItself() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        File appBase = getTomcatInstance().getHost().getAppBaseFile();
        File war = createTestWar();

        for (String query : new String[] { "?path=%2Fmanager2&replace=true", "?path=%2Fmanager2" }) {
            upload(client, token, query, "manager2.war", Files.readAllBytes(war.toPath()), 403);
            Assert.assertTrue(client.getResponseBody().contains("\"error\":\"SELF_COMPONENT\""));
        }
        upload(client, token, "?replace=true", "manager2.war", Files.readAllBytes(war.toPath()), 403);
        request(client, "POST", MANAGER2 + "/api/apps/deploy", token,
                "{\"path\":\"/manager2\",\"war\":\"file://" + war.getAbsolutePath() + "\",\"replace\":true}", 403);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"SELF_COMPONENT\""));

        // Nothing was written where the deployer would find it, and the manager answers.
        Assert.assertFalse(new File(appBase, "manager2.war").exists());
        Assert.assertFalse(new File(appBase, "manager2.war.tmp").exists());
        request(client, "GET", MANAGER2 + "/api/apps", null, null, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"path\":\"/manager2\""));

        client.disconnect();
    }


    /*
     * The classic manager takes an application as the body of a PUT request, for its Ant tasks. The servlet of this
     * API is built on the classic one and had kept that door: a body of any size was stored as an application and
     * deployed, and the answer was plain text with the status 200 whatever had happened.
     */
    @Test
    public void testDeploymentByPutIsNotInherited() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        Host host = getTomcatInstance().getHost();

        request(client, "PUT", MANAGER2 + "/api/apps/deploy?path=%2Fputted", token, "not an archive", 405);
        Assert.assertTrue(client.getResponseBody(),
                client.getResponseBody().contains("\"error\":\"METHOD_NOT_ALLOWED\""));
        Assert.assertNull(host.findChild("/putted"));
        Assert.assertFalse(new File(host.getAppBaseFile(), "putted.war").exists());

        client.disconnect();
    }


    /*
     * Send a file to the upload of the applications API, the way the form of the page does.
     */
    private void upload(SimpleHttpClient client, String token, String query, String filename, byte[] war,
            int expectedStatus) throws Exception {
        upload(client, token, query, "war", filename, war, expectedStatus);
    }


    private void upload(SimpleHttpClient client, String token, String query, String field, String filename,
            byte[] war, int expectedStatus) throws Exception {
        String boundary = "----manager2-test-boundary";
        // The test client writes its request as ISO-8859-1, which keeps every byte of the file as it is.
        String body = "--" + boundary + CRLF + "Content-Disposition: form-data; name=\"" + field +
                "\"; filename=\"" + filename + "\"" + CRLF + "Content-Type: application/octet-stream" + CRLF + CRLF +
                new String(war, StandardCharsets.ISO_8859_1) + CRLF + "--" + boundary + "--" + CRLF;
        StringBuilder request = new StringBuilder();
        request.append("POST ").append(MANAGER2).append("/api/apps/upload").append(query).append(" HTTP/1.1")
                .append(CRLF);
        request.append("Host: localhost:").append(getPort()).append(CRLF);
        request.append("Cookie: JSESSIONID=").append(client.getSessionId()).append(CRLF);
        if (token != null) {
            request.append("X-CSRF-Token: ").append(token).append(CRLF);
        }
        request.append("Content-Type: multipart/form-data; boundary=").append(boundary).append(CRLF);
        request.append("Content-Length: ").append(body.length()).append(CRLF);
        request.append("Connection: Close").append(CRLF);
        request.append(CRLF);
        request.append(body);
        client.setRequest(new String[] { request.toString() });
        client.connect();
        client.processRequest(true);
        Assert.assertEquals(client.getResponseBody(), expectedStatus, client.getStatusCode());
    }


    /*
     * An archive with one page and the given WEB-INF/web.xml.
     */
    private static byte[] war(String webXml) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("index.html"));
            zip.write("<html><body>upload test</body></html>".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("WEB-INF/web.xml"));
            zip.write(webXml.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }


    @Test
    public void testSessionsFlow() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();

        // Create a session in the test app.
        requestRaw(client, "GET", TESTAPP + "/session.jsp", 200);

        String token = loginAndGetToken(client, "manager1");

        // List sessions.
        request(client, "GET", MANAGER2 + "/api/apps/testapp/sessions?path=%2Ftestapp", null, null, 200);
        String body = client.getResponseBody();
        Assert.assertTrue(body.contains("\"sessions\":["));
        int idStart = body.indexOf("\"id\":\"");
        Assert.assertTrue("Expected at least one session", idStart >= 0);
        String sessionId = body.substring(idStart + 6, body.indexOf('"', idStart + 6));

        // Session detail includes attributes.
        request(client, "GET", MANAGER2 + "/api/apps/testapp/sessions/" + sessionId + "?path=%2Ftestapp", null, null,
                200);
        Assert.assertTrue(client.getResponseBody().contains("\"name\":\"testAttr\""));

        // Invalidate the session.
        request(client, "POST", MANAGER2 + "/api/apps/testapp/sessions/invalidate?path=%2Ftestapp", token,
                "{\"ids\":[\"" + sessionId + "\"]}", 200);
        Assert.assertTrue(client.getResponseBody().contains("\"count\":1"));

        client.disconnect();
    }


    /*
     * An application can have more sessions than a page can show: it asks for the first ones and is told how many
     * there are.
     */
    @Test
    public void testSessionListWithALimit() throws Exception {
        setup(false);

        // Each one without a cookie, and so with a session of its own
        for (int i = 0; i < 3; i++) {
            Assert.assertEquals(200, getUrl("http://localhost:" + getPort() + TESTAPP + "/session.jsp",
                    new ByteChunk(), null));
        }
        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        loginAndGetToken(client, "manager1");
        String sessions = MANAGER2 + "/api/apps/testapp/sessions?path=%2Ftestapp";

        for (int[] expected : new int[][] { { 2, 2 }, { 3, 3 }, { 4, 3 } }) {
            request(client, "GET", sessions + "&limit=" + expected[0], null, null, 200);
            String body = client.getResponseBody();
            Assert.assertTrue(body, body.contains("\"total\":3"));
            Assert.assertEquals(body, expected[1], body.split("\"id\":", -1).length - 1);
        }
        request(client, "GET", sessions, null, null, 200);
        Assert.assertEquals(3, client.getResponseBody().split("\"id\":", -1).length - 1);
        for (String limit : new String[] { "", "0", "-1", "ten", "1.5", "99999999999" }) {
            request(client, "GET", sessions + "&limit=" + limit, null, null, 400);
            Assert.assertTrue(client.getResponseBody().contains("\"error\":\"INVALID_VALUE\""));
        }

        client.disconnect();
    }


    /*
     * The page shows the first sessions only, so it is the server that finds the one of a user: also the one that is
     * not among the first ones. A part of the id finds a session too.
     */
    @Test
    public void testSessionListWithATextToFind() throws Exception {
        setup(false);

        for (int i = 0; i < 3; i++) {
            Assert.assertEquals(200, getUrl("http://localhost:" + getPort() + TESTAPP + "/session.jsp",
                    new ByteChunk(), null));
        }
        Manager manager = ((Context) getTomcatInstance().getHost().findChild(TESTAPP)).getManager();
        Session[] all = manager.findSessions();
        Assert.assertEquals(3, all.length);
        // The one that was not used for the longest time is the last one of the list
        Session own = all[0];
        for (Session session : all) {
            if (session.getLastAccessedTimeInternal() < own.getLastAccessedTimeInternal()) {
                own = session;
            }
        }
        own.getSession().setAttribute("userName", "Anna Example");

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        loginAndGetToken(client, "manager1");
        String sessions = MANAGER2 + "/api/apps/testapp/sessions?path=%2Ftestapp&limit=1&find=";

        String id = own.getIdInternal();
        for (String find : new String[] { "anna", "ANNA%20ex", "%20example%20", id, id.substring(4, 20),
                id.toLowerCase(Locale.ENGLISH) }) {
            request(client, "GET", sessions + find, null, null, 200);
            String body = client.getResponseBody();
            Assert.assertTrue(find + ": " + body, body.contains("\"all\":3"));
            Assert.assertTrue(find + ": " + body, body.contains("\"total\":1"));
            Assert.assertTrue(find + ": " + body, body.contains("\"id\":\"" + id + "\""));
        }
        request(client, "GET", sessions + "nobody", null, null, 200);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"total\":0"));
        Assert.assertFalse(client.getResponseBody(), client.getResponseBody().contains("\"id\":"));
        // Nothing to find is no filter
        for (String find : new String[] { "", "%20" }) {
            request(client, "GET", sessions + find, null, null, 200);
            Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"total\":3"));
        }

        client.disconnect();
    }


    /*
     * Sessions end all the time: a user signs out, a session expires. One that ends after the list of sessions was
     * taken and before its row is written is still in the list and no longer answers questions about itself. One such
     * session turned the whole list, and its own detail, into a server error; the classic manager leaves it out.
     */
    @Test
    public void testSessionThatEndsWhileItIsListed() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        requestRaw(client, "GET", TESTAPP + "/session.jsp", 200);
        String token = loginAndGetToken(client, "manager1");

        // A session in that state: its session manager still has it, and it is not valid any more.
        Context testapp = (Context) getTomcatInstance().getHost().findChild(TESTAPP);
        Session ending = testapp.getManager().createSession(null);
        ending.setValid(false);
        String endingId = ending.getIdInternal();
        Assert.assertEquals(2, testapp.getManager().findSessions().length);

        // The list has the session that lives, and not the one that ended.
        request(client, "GET", MANAGER2 + "/api/apps/testapp/sessions?path=%2Ftestapp", null, null, 200);
        String body = client.getResponseBody();
        Assert.assertFalse(body.contains(endingId));
        Assert.assertEquals(body, 1, body.split("\"id\":\"", -1).length - 1);
        request(client, "GET", MANAGER2 + "/api/apps/testapp/sessions?path=%2Ftestapp&sort=CreationTime", null, null,
                200);
        Assert.assertFalse(client.getResponseBody().contains(endingId));

        // Asked for by its id, it is a session that is not there, for the detail and for its attributes.
        request(client, "GET", MANAGER2 + "/api/apps/testapp/sessions/" + endingId + "?path=%2Ftestapp", null, null,
                404);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"SESSION_NOT_FOUND\""));
        request(client, "POST", MANAGER2 + "/api/apps/testapp/sessions/attributes/remove?path=%2Ftestapp", token,
                "{\"id\":\"" + endingId + "\",\"name\":\"testAttr\"}", 404);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"SESSION_NOT_FOUND\""));

        client.disconnect();
    }


    /*
     * The value of an attribute is shown as the text it gives of itself, and some values fail at that: an object of
     * a persistence layer that has lost its connection is the usual case. One such attribute made the detail of the
     * session a server error, so that no attribute of the session could be looked at or removed. The classic manager
     * shows the attribute without a value.
     */
    @Test
    public void testSessionAttributeThatCannotBeShown() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        requestRaw(client, "GET", TESTAPP + "/session.jsp", 200);
        String token = loginAndGetToken(client, "manager1");

        Context testapp = (Context) getTomcatInstance().getHost().findChild(TESTAPP);
        Session session = testapp.getManager().findSessions()[0];
        session.getSession().setAttribute("broken", new Object() {
            @Override
            public String toString() {
                throw new IllegalStateException("no connection");
            }
        });
        String detail = MANAGER2 + "/api/apps/testapp/sessions/" + session.getIdInternal() + "?path=%2Ftestapp";

        // The session is shown with all its attributes; the one that fails says so in the place of its value.
        request(client, "GET", detail, null, null, 200);
        String body = client.getResponseBody();
        Assert.assertTrue(body, body.contains("\"name\":\"testAttr\""));
        int broken = body.indexOf("\"name\":\"broken\"");
        Assert.assertTrue(body, broken >= 0);
        String entry = body.substring(broken, body.indexOf('}', broken));
        Assert.assertTrue(entry, entry.contains("\"unreadable\":true"));
        Assert.assertTrue(entry, entry.contains("java.lang.IllegalStateException"));

        // And it can be removed.
        request(client, "POST", MANAGER2 + "/api/apps/testapp/sessions/attributes/remove?path=%2Ftestapp", token,
                "{\"id\":\"" + session.getIdInternal() + "\",\"name\":\"broken\"}", 200);
        request(client, "GET", detail, null, null, 200);
        Assert.assertFalse(client.getResponseBody().contains("\"name\":\"broken\""));
        Assert.assertTrue(client.getResponseBody().contains("\"name\":\"testAttr\""));

        client.disconnect();
    }


    /*
     * The list of sessions shows whose a session is and which language it has, guessed as the classic manager
     * guesses them. The classic manager writes both into an HTML page and escapes them for that, and the list
     * showed the escaped text with its entities: "O&#39;Brien &amp; Sons".
     */
    @Test
    public void testUserAndLocaleOfASessionAreShownAsTheyAre() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        requestRaw(client, "GET", TESTAPP + "/session.jsp", 200);
        String token = loginAndGetToken(client, "manager1");

        Context testapp = (Context) getTomcatInstance().getHost().findChild(TESTAPP);
        Session session = testapp.getManager().findSessions()[0];
        session.getSession().setAttribute("userName", "O'Brien & <Sons>");
        session.getSession().setAttribute("Locale", Locale.forLanguageTag("fr-CA"));

        request(client, "GET", MANAGER2 + "/api/apps/testapp/sessions?path=%2Ftestapp", token, null, 200);
        Assert.assertTrue(client.getResponseBody(),
                client.getResponseBody().contains("\"user\":\"O'Brien & <Sons>\""));
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"locale\":\"fr_CA\""));
        request(client, "GET",
                MANAGER2 + "/api/apps/testapp/sessions/" + session.getIdInternal() + "?path=%2Ftestapp", null, null,
                200);
        Assert.assertTrue(client.getResponseBody(),
                client.getResponseBody().contains("\"user\":\"O'Brien & <Sons>\""));

        // An object that cannot give its text is no user, as for the classic manager
        session.getSession().setAttribute("userName", new Object() {
            @Override
            public String toString() {
                throw new IllegalStateException("no connection");
            }
        });
        request(client, "GET", MANAGER2 + "/api/apps/testapp/sessions?path=%2Ftestapp", token, null, 200);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"user\":\"\""));

        client.disconnect();
    }


    /*
     * "Expire idle" ends the sessions that were not used for a number of minutes. A number that is not a whole
     * number of minutes was cut down without a word: half a minute, and a number too large to hold, became zero, and
     * zero minutes ends every session of the application. Text was ignored, and answered as done.
     */
    @Test
    public void testExpireIdleTakesWholeMinutesOnly() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        requestRaw(client, "GET", TESTAPP + "/session.jsp", 200);
        String token = loginAndGetToken(client, "manager1");
        Context testapp = (Context) getTomcatInstance().getHost().findChild(TESTAPP);
        Assert.assertEquals(1, testapp.getManager().findSessions().length);

        String expire = MANAGER2 + "/api/apps/testapp/expire?path=%2Ftestapp";
        for (String idle : new String[] { "0.5", "4294967296", "1e30", "\"30\"", "true", "[30]" }) {
            request(client, "POST", expire, token, "{\"idle\":" + idle + "}", 400);
            Assert.assertTrue(idle, client.getResponseBody().contains("\"error\":\"INVALID_VALUE\""));
            Assert.assertEquals(idle, 1, testapp.getManager().findSessions().length);
        }

        // Whole minutes are taken: thirty leaves a session that was just used, zero ends it.
        request(client, "POST", expire, token, "{\"idle\":30}", 200);
        Assert.assertEquals(1, testapp.getManager().findSessions().length);
        request(client, "POST", expire, token, "{\"idle\":0}", 200);
        Assert.assertEquals(0, testapp.getManager().findSessions().length);

        client.disconnect();
    }


    /*
     * The page says how many sessions will end before it ends the unused ones. The list with the same number of minutes
     * is where it gets that number from, so both have to mean the same sessions.
     */
    @Test
    public void testListOfUnusedSessionsIsWhatExpireIdleEnds() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        requestRaw(client, "GET", TESTAPP + "/session.jsp", 200);
        String token = loginAndGetToken(client, "manager1");
        Context testapp = (Context) getTomcatInstance().getHost().findChild(TESTAPP);
        Assert.assertEquals(1, testapp.getManager().findSessions().length);

        // Two more, which nobody used for just over 15 minutes and for almost 15 minutes
        String over = unusedFor(testapp, 15 * 60 + 5);
        String under = unusedFor(testapp, 14 * 60 + 30);

        String sessions = MANAGER2 + "/api/apps/testapp/sessions?path=%2Ftestapp";
        request(client, "GET", sessions, null, null, 200);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"total\":3"));
        request(client, "GET", sessions + "&idle=0", null, null, 200);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"total\":3"));
        request(client, "GET", sessions + "&idle=15", null, null, 200);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"total\":1"));
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains(over));
        request(client, "GET", sessions + "&idle=14&limit=1", null, null, 200);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"total\":2"));
        request(client, "GET", sessions + "&idle=60", null, null, 200);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"total\":0"));

        for (String idle : new String[] { "-1", "0.5", "4294967296", "x", "" }) {
            request(client, "GET", sessions + "&idle=" + idle, null, null, 400);
            Assert.assertTrue(idle, client.getResponseBody().contains("\"error\":\"INVALID_VALUE\""));
        }

        // The one that was listed is the one that ends.
        request(client, "POST", MANAGER2 + "/api/apps/testapp/expire?path=%2Ftestapp", token, "{\"idle\":15}", 200);
        Assert.assertNull(testapp.getManager().findSession(over));
        Assert.assertNotNull(testapp.getManager().findSession(under));
        Assert.assertEquals(2, testapp.getManager().findSessions().length);

        client.disconnect();
    }


    /**
     * A session of an application that nobody used for some time.
     */
    private static String unusedFor(Context context, int seconds) throws Exception {
        StandardSession session = (StandardSession) context.getManager().createSession(null);
        session.setMaxInactiveInterval(24 * 60 * 60);
        long then = System.currentTimeMillis() - seconds * 1000L;
        for (String name : new String[] { "lastAccessedTime", "thisAccessedTime" }) {
            Field field = StandardSession.class.getDeclaredField(name);
            field.setAccessible(true);
            field.setLong(session, then);
        }
        return session.getIdInternal();
    }


    @Test
    public void testRemoveSessionAttribute() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();

        // Create a session in the test app that holds an ordinary attribute
        // and the attributes with the odd names.
        requestRaw(client, "GET", TESTAPP + "/attributes.jsp", 200);

        String token = loginAndGetToken(client, "manager1");

        request(client, "GET", MANAGER2 + "/api/apps/testapp/sessions?path=%2Ftestapp", null, null, 200);
        String body = client.getResponseBody();
        int idStart = body.indexOf("\"id\":\"");
        Assert.assertTrue("Expected at least one session", idStart >= 0);
        String sessionId = body.substring(idStart + 6, body.indexOf('"', idStart + 6));

        String detail = MANAGER2 + "/api/apps/testapp/sessions/" + sessionId + "?path=%2Ftestapp";
        String remove = MANAGER2 + "/api/apps/testapp/sessions/attributes/remove?path=%2Ftestapp";

        request(client, "GET", detail, null, null, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"name\":\"keptAttr\""));
        for (String name : ODD_ATTRIBUTE_NAMES) {
            Assert.assertTrue(name, client.getResponseBody().contains("\"name\":\"" + name + "\""));
        }

        // The session id and the attribute name are sent in the request body,
        // so every attribute can be removed, whatever its name is.
        for (String name : ODD_ATTRIBUTE_NAMES) {
            request(client, "POST", remove, token, "{\"id\":\"" + sessionId + "\",\"name\":\"" + name + "\"}", 200);
            Assert.assertTrue(name, client.getResponseBody().contains("\"ok\":true"));
        }
        request(client, "GET", detail, null, null, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"name\":\"keptAttr\""));
        for (String name : ODD_ATTRIBUTE_NAMES) {
            Assert.assertFalse(name, client.getResponseBody().contains("\"name\":\"" + name + "\""));
        }

        // An attribute that is not there (any more), or an unknown session.
        request(client, "POST", remove, token, "{\"id\":\"" + sessionId + "\",\"name\":\"..\"}", 404);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"ATTRIBUTE_NOT_FOUND\""));
        request(client, "POST", remove, token, "{\"id\":\"0123\",\"name\":\"keptAttr\"}", 404);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"ATTRIBUTE_NOT_FOUND\""));

        // The session id and the attribute name are both required.
        request(client, "POST", remove, token, "{\"id\":\"" + sessionId + "\"}", 400);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"MISSING_FIELD\""));
        request(client, "POST", remove, token, "{\"name\":\"keptAttr\"}", 400);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"MISSING_FIELD\""));
        request(client, "POST", remove, token, "{\"id\":\"" + sessionId + "\",\"name\":7}", 400);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"MISSING_FIELD\""));
        request(client, "POST", remove, token, "{\"id\":}", 400);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"INVALID_JSON\""));

        // The attribute name is not accepted as part of the request path.
        request(client, "DELETE",
                MANAGER2 + "/api/apps/testapp/sessions/" + sessionId + "/attributes/keptAttr?path=%2Ftestapp", token,
                null, 404);

        // None of the requests above removed the ordinary attribute or
        // undeployed the application.
        request(client, "GET", detail, null, null, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"name\":\"keptAttr\""));
        requestRaw(client, "GET", TESTAPP + "/", 200);

        client.disconnect();
    }


    /*
     * The operations on an application are those of the classic manager, which answers 200 and a line of text that
     * begins with FAIL when it could not do what it was asked. Here a failure has the status of one, and what was
     * there before is still there.
     */
    @Test
    public void testOperationsOnApplicationsThatFail() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        Host host = getTomcatInstance().getHost();
        String failed = "\"error\":\"OPERATION_FAILED\"";
        int applications = host.findChildren().length;
        List<String> files = List.of(host.getAppBaseFile().list());

        // An application that is not there is not found, whatever is asked of it
        String missing = "\"error\":\"APP_NOT_FOUND\"";
        for (String operation : new String[] { "start", "stop", "reload", "expire", "sessions/invalidate",
                "sessions/attributes/remove" }) {
            request(client, "POST", MANAGER2 + "/api/apps/nosuchapp/" + operation + "?path=%2Fnosuchapp", token,
                    "{\"idle\":1,\"ids\":[\"x\"],\"id\":\"x\",\"name\":\"x\"}", 404);
            Assert.assertTrue(operation + ": " + client.getResponseBody(), client.getResponseBody().contains(missing));
            Assert.assertTrue(operation + ": " + client.getResponseBody(),
                    client.getResponseBody().contains("[/nosuchapp]"));
        }
        request(client, "DELETE", MANAGER2 + "/api/apps/nosuchapp?path=%2Fnosuchapp", token, null, 404);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains(missing));
        request(client, "GET", MANAGER2 + "/api/apps/nosuchapp/sessions?path=%2Fnosuchapp", token, null, 404);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains(missing));
        request(client, "GET", MANAGER2 + "/api/apps/nosuchapp/sessions/x?path=%2Fnosuchapp", token, null, 404);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains(missing));

        // A body that is not JSON is called that, by every operation that reads one
        for (String operation : new String[] { "expire", "sessions/invalidate", "sessions/attributes/remove" }) {
            request(client, "POST", MANAGER2 + "/api/apps/testapp/" + operation + "?path=%2Ftestapp", token,
                    "not json", 400);
            Assert.assertTrue(operation + ": " + client.getResponseBody(),
                    client.getResponseBody().contains("\"error\":\"INVALID_JSON\""));
        }
        request(client, "POST", MANAGER2 + "/api/ssl/reload", token, "not json", 400);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"error\":\"INVALID_JSON\""));

        // A deployment to the path of an application that is there, without asking for it to be replaced
        File warFile = createTestWar();
        request(client, "POST", MANAGER2 + "/api/apps/deploy", token,
                "{\"path\":\"" + TESTAPP + "\",\"war\":\"file://" + warFile.getAbsolutePath() + "\"}", 400);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains(failed));
        Assert.assertTrue(host.findChild(TESTAPP).getState().isAvailable());

        // A deployment of a file that is not there
        request(client, "POST", MANAGER2 + "/api/apps/deploy", token,
                "{\"path\":\"/ghost\",\"war\":\"file:///no/such/directory/ghost.war\"}", 400);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains(failed));
        Assert.assertNull(host.findChild("/ghost"));

        // A deployment that names nothing, one with a path that is not a path, and a body that is not JSON
        request(client, "POST", MANAGER2 + "/api/apps/deploy", token, "{}", 400);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"error\":\"INVALID_PATH\""));
        request(client, "POST", MANAGER2 + "/api/apps/deploy", token,
                "{\"path\":\"/a/../b\",\"war\":\"file://" + warFile.getAbsolutePath() + "\"}", 400);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"error\":\"INVALID_PATH\""));
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("[/a/../b]"));
        Assert.assertEquals(applications, host.findChildren().length);
        // Nothing is left in the directory of the applications by what was refused
        Assert.assertEquals(files, List.of(host.getAppBaseFile().list()));
        request(client, "POST", MANAGER2 + "/api/apps/deploy", token, "path=/x", 400);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"error\":\"INVALID_JSON\""));

        client.disconnect();
    }


    /*
     * What an upload is refused for before anything is written: a request without the file, a file that is not a web
     * application archive, a path that is not one, an application that is there already, and a file over the limit.
     * The limit is the one of the classic manager. The name that the browser gives the file is used without its
     * directories, so a name does not place the file outside the directory of the applications.
     */
    @Test
    public void testUploadsThatAreRefused() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        Host host = getTomcatInstance().getHost();
        byte[] war = Files.readAllBytes(createTestWar().toPath());
        int applications = host.findChildren().length;
        List<String> files = List.of(host.getAppBaseFile().list());

        // Without the token of the session, an upload is refused like any other change
        upload(client, null, "?path=%2Fnotoken", "notoken.war", war, 403);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"error\":\"CSRF\""));
        // Something that is not an upload at all
        request(client, "POST", MANAGER2 + "/api/apps/upload?path=%2Fnoupload", token, "{}", 415);
        Assert.assertTrue(client.getResponseBody(),
                client.getResponseBody().contains("\"error\":\"UNSUPPORTED_MEDIA_TYPE\""));
        upload(client, token, "?path=%2Fnofile", "other", "nofile.war", war, 400);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"error\":\"UPLOAD_NO_FILE\""));
        upload(client, token, "?path=%2Fnotes", "notes.txt", war, 400);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"error\":\"UPLOAD_NOT_WAR\""));
        upload(client, token, "?path=%2Fa%2F..%2Fb", "dots.war", war, 400);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"error\":\"INVALID_PATH\""));
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("[/a/../b]"));
        upload(client, token, "?path=%2Ftestapp", "testapp.war", war, 400);
        Assert.assertTrue(client.getResponseBody(),
                client.getResponseBody().contains("\"error\":\"ALREADY_DEPLOYED\""));
        Assert.assertEquals(applications, host.findChildren().length);
        Assert.assertEquals(files, List.of(host.getAppBaseFile().list()));

        // The limit, and a file over it. The test sets a small limit for the time of one request: a file of 50 MiB
        // is not something to send in a test.
        Wrapper appsApi = (Wrapper) host.findChild(MANAGER2).findChild("AppsApi");
        MultipartConfigElement configured = appsApi.getMultipartConfigElement();
        Assert.assertEquals(50L * 1024 * 1024, configured.getMaxFileSize());
        Assert.assertEquals(50L * 1024 * 1024, configured.getMaxRequestSize());
        appsApi.setMultipartConfigElement(new MultipartConfigElement("", 1024, 8192, 0));
        try {
            upload(client, token, "?path=%2Fbig", "big.war", new byte[4096], 413);
            Assert.assertTrue(client.getResponseBody(),
                    client.getResponseBody().contains("\"error\":\"UPLOAD_TOO_LARGE\""));
            // What the limit is, and nothing about the inside of the server
            Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("1024"));
            Assert.assertFalse(client.getResponseBody(), client.getResponseBody().contains("Exception"));
        } finally {
            appsApi.setMultipartConfigElement(configured);
        }
        Assert.assertNull(host.findChild("/big"));
        Assert.assertFalse(new File(host.getAppBaseFile(), "big.war").exists());

        // A name with directories in it
        upload(client, token, "", "../../outside.war", war, 200);
        Assert.assertNotNull(host.findChild("/outside"));
        Assert.assertTrue(new File(host.getAppBaseFile(), "outside.war").isFile());
        Assert.assertFalse(new File(host.getAppBaseFile().getParentFile().getParentFile(), "outside.war").exists());
        request(client, "DELETE", MANAGER2 + "/api/apps/outside?path=%2Foutside", token, null, 200);

        client.disconnect();
    }


    /*
     * What the Diagnostics page reads, with the code of the classic manager behind it: the TLS settings of the
     * connectors, the applications that did not let go of their classes, and the two texts about the JVM. And what
     * its button answers when there is no TLS configuration to read again.
     */
    @Test
    public void testTlsLeaksAndDiagnostics() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        // The connector of the test has no TLS: it is listed, and said to have none
        for (String what : new String[] { "ciphers", "certs", "trusted" }) {
            request(client, "GET", MANAGER2 + "/api/ssl/" + what, token, null, 200);
            Assert.assertTrue(what + ": " + client.getResponseBody(),
                    client.getResponseBody().contains("\"connectors\":[]"));
            Assert.assertTrue(what + ": " + client.getResponseBody(),
                    client.getResponseBody().contains("\"withoutTls\":[\"http-nio"));
        }
        request(client, "POST", MANAGER2 + "/api/ssl/reload", token, "{}", 400);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"error\":\"NO_TLS\""));

        // Looking for leaks runs a garbage collection: it is a POST with the token, not something a link can start
        request(client, "GET", MANAGER2 + "/api/leaks", token, null, 405);
        request(client, "POST", MANAGER2 + "/api/leaks", null, null, 403);
        request(client, "POST", MANAGER2 + "/api/leaks", token, null, 200);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"leaks\":["));

        request(client, "GET", MANAGER2 + "/api/diagnostics/vminfo", token, null, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"info\":\""));
        Assert.assertTrue(client.getResponseBody().contains("java.home"));

        request(client, "GET", MANAGER2 + "/api/diagnostics/threaddump", token, null, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"dump\":\""));
        Assert.assertTrue(client.getResponseBody().contains("http-nio"));

        client.disconnect();
    }


    /*
     * The Hosts page, with the code of the host manager behind it: a host is added, stopped, started and removed,
     * and each of these has the status of a failure when it cannot be done (the host manager answers 200 with a line
     * of text that begins with FAIL). The host that this web application runs in is neither stopped nor removed.
     */
    @Test
    public void testHostLifecycle() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        Engine engine = getTomcatInstance().getEngine();
        String hosts = MANAGER2 + "/api/hosts";
        String failed = "\"error\":\"OPERATION_FAILED\"";

        request(client, "POST", hosts, token, "{\"name\":\"life.hosts.test\"}", 200);
        Host added = (Host) engine.findChild("life.hosts.test");
        Assert.assertNotNull(added);
        Assert.assertTrue(added.getState().isAvailable());

        request(client, "POST", hosts + "/life.hosts.test/stop", token, "{}", 200);
        Assert.assertFalse(added.getState().isAvailable());
        request(client, "GET", hosts, token, null, 200);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"state\":\"stopped\""));
        request(client, "POST", hosts + "/life.hosts.test/stop", token, "{}", 400);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains(failed));
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("already stopped"));

        request(client, "POST", hosts + "/life.hosts.test/start", token, "{}", 200);
        Assert.assertTrue(added.getState().isAvailable());
        request(client, "POST", hosts + "/life.hosts.test/start", token, "{}", 400);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains(failed));
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("already started"));

        // A host that is not there
        for (String operation : new String[] { "start", "stop" }) {
            request(client, "POST", hosts + "/no.such.host/" + operation, token, "{}", 400);
            Assert.assertTrue(operation + ": " + client.getResponseBody(), client.getResponseBody().contains(failed));
        }
        request(client, "DELETE", hosts + "/no.such.host", token, null, 400);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains(failed));

        // The host of this web application
        request(client, "POST", hosts + "/localhost/stop", token, "{}", 400);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("Cannot stop your own host"));
        request(client, "DELETE", hosts + "/localhost", token, null, 400);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("Cannot remove your own host"));
        Assert.assertTrue(getTomcatInstance().getHost().getState().isAvailable());

        request(client, "DELETE", hosts + "/life.hosts.test", token, null, 200);
        Assert.assertNull(engine.findChild("life.hosts.test"));

        // A host with the name of an operation is a host like any other
        for (String name : new String[] { "stop", "start" }) {
            request(client, "POST", hosts, token, "{\"name\":\"" + name + "\"}", 200);
            Host named = (Host) engine.findChild(name);
            Assert.assertNotNull(name, named);
            request(client, "POST", hosts + "/" + name + "/stop", token, "{}", 200);
            Assert.assertFalse(name, named.getState().isAvailable());
            request(client, "POST", hosts + "/" + name + "/start", token, "{}", 200);
            Assert.assertTrue(name, named.getState().isAvailable());
            request(client, "DELETE", hosts + "/" + name, token, null, 200);
            Assert.assertNull(name, engine.findChild(name));
        }

        client.disconnect();
    }


    /*
     * Which application a request is for. Three things went wrong here. What the server had already decoded was
     * decoded again, so a plus sign in a context path became a space: a deployment to /a+b made /a b. The
     * application named in the address was not looked at when the request also had a path parameter, so a request
     * whose address said one application acted on another. And "root" in the address stood for the application at
     * the root of the host, also when the request meant an application at /root.
     */
    @Test
    public void testApplicationOfARequestIsTheOneItNames() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        Host host = getTomcatInstance().getHost();
        String war = "\"war\":\"file://" + createTestWar().getAbsolutePath() + "\"";
        String apps = MANAGER2 + "/api/apps/";

        // A path with a plus sign in it, by deployment, by upload and in the requests that follow
        request(client, "POST", apps + "deploy", token, "{\"path\":\"/a+b\"," + war + "}", 200);
        Assert.assertNotNull(host.findChild("/a+b"));
        Assert.assertNull(host.findChild("/a b"));
        request(client, "POST", apps + "a%2Bb/stop?path=%2Fa%2Bb", token, "{}", 200);
        Assert.assertFalse(host.findChild("/a+b").getState().isAvailable());
        request(client, "DELETE", apps + "a%2Bb?path=%2Fa%2Bb", token, null, 200);
        Assert.assertNull(host.findChild("/a+b"));
        upload(client, token, "?path=%2Fc%2Bd", "plus.war", Files.readAllBytes(createTestWar().toPath()), 200);
        Assert.assertNotNull(host.findChild("/c+d"));
        // Named by the address alone, as the name its files have
        request(client, "DELETE", apps + "c%2Bd", token, null, 200);
        Assert.assertNull(host.findChild("/c+d"));

        // An address that names one application and a parameter that names another
        request(client, "POST", apps + "deploy", token, "{\"path\":\"/other\"," + war + "}", 200);
        request(client, "POST", apps + "testapp/stop?path=%2Fother", token, "{}", 400);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"error\":\"INVALID_PATH\""));
        request(client, "DELETE", apps + "testapp?path=%2Fother", token, null, 400);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"error\":\"INVALID_PATH\""));
        Assert.assertTrue(host.findChild("/other").getState().isAvailable());
        Assert.assertTrue(host.findChild(TESTAPP).getState().isAvailable());
        // The same application named twice, the version in the parameter only
        request(client, "POST", apps + "other/stop?path=%2Fother&version=", token, "{}", 200);
        Assert.assertFalse(host.findChild("/other").getState().isAvailable());
        request(client, "DELETE", apps + "other?path=%2Fother", token, null, 200);

        // The application at the root of the host is ROOT, as its files are; "root" is an application at /root
        request(client, "POST", apps + "deploy", token, "{\"path\":\"/\"," + war + "}", 200);
        Context root = (Context) host.findChild("");
        Assert.assertNotNull(root);
        request(client, "POST", apps + "root/stop", token, "{}", 404);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("[/root]"));
        Assert.assertTrue(client.getResponseBody(), root.getState().isAvailable());
        request(client, "POST", apps + "ROOT/stop", token, "{}", 200);
        Assert.assertFalse(root.getState().isAvailable());
        request(client, "POST", apps + "ROOT/start?path=", token, "{}", 200);
        Assert.assertTrue(root.getState().isAvailable());
        // What a page of an earlier version sends for it is still understood: the parameter says which it is
        request(client, "POST", apps + "root/stop?path=", token, "{}", 200);
        Assert.assertFalse(root.getState().isAvailable());
        request(client, "DELETE", apps + "ROOT?path=", token, null, 200);
        Assert.assertNull(host.findChild(""));

        client.disconnect();
    }
}
