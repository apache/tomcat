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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.CredentialHandler;
import org.apache.catalina.realm.LockOutRealm;
import org.apache.catalina.realm.MessageDigestCredentialHandler;
import org.apache.catalina.realm.UserDatabaseRealm;
import org.apache.catalina.startup.SimpleHttpClient;
import org.apache.catalina.users.MemoryUserDatabase;
import org.apache.tomcat.util.json.JSONParser;

/**
 * The Users page with a sign-in that comes from the user database it edits, as on a server that is set up the usual
 * way: the realm of the engine asks that database. In the other tests of the Users page the session is signed in by
 * the realm of the test server, and the database that is edited merely has a user of the same name, so that what a
 * change does to the people who are signed in cannot show there.
 */
public class TestManager2WebappUsersRealm extends Manager2WebappTestBase {

    private MemoryUserDatabase database;


    private void setupWithRealm() throws Exception {
        setupWithRealm(null);
    }


    private void setupWithRealm(CredentialHandler handler) throws Exception {
        setup(false, true);
        File xmlFile = new File(getTemporaryDirectory(), "tomcat-users-realm.xml");
        writeUserDatabaseXml(xmlFile, "  <role rolename=\"manager-gui\"/>\n" + "  <role rolename=\"manager-status\"/>\n" +
                "  <user username=\"admin1\" password=\"secret\" roles=\"manager-gui\"/>\n" +
                "  <user username=\"admin2\" password=\"secret\" roles=\"manager-gui\"/>\n");
        database = addUserDatabase("Users", xmlFile, false);
        UserDatabaseRealm realm = new UserDatabaseRealm();
        realm.setResourceName("Users");
        if (handler != null) {
            realm.setCredentialHandler(handler);
        }
        // As in the server.xml that comes with the server
        LockOutRealm lockOut = new LockOutRealm();
        lockOut.addRealm(realm);
        getTomcatInstance().getEngine().setRealm(lockOut);
    }


    private SimpleHttpClient signedIn(String user) throws Exception {
        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, user);
        return client;
    }


    /*
     * A user that the page creates can sign in, with the role it was given and no other.
     */
    @Test
    public void testNewUserSignsIn() throws Exception {
        setupWithRealm();

        SimpleHttpClient admin = new TestClient();
        admin.setPort(getPort());
        admin.connect();
        String token = loginAndGetToken(admin, "admin1");
        request(admin, "POST", MANAGER2 + "/api/users", token,
                "{\"username\":\"carol\",\"password\":\"secret\",\"roles\":[\"manager-status\"]}", 200);

        SimpleHttpClient carol = signedIn("carol");
        request(carol, "GET", MANAGER2 + "/api/status", null, null, 200);
        request(carol, "GET", MANAGER2 + "/api/users", null, null, 403);

        carol.disconnect();
        admin.disconnect();
    }


    /*
     * After the resource was changed to another file, people sign in with the accounts of the old one until the server
     * is started again. The Users page and the Configuration page know that, and only then.
     */
    @Test
    public void testSignInAfterAChangeOfTheResource() throws Exception {
        setupWithRealm();
        File other = new File(getTemporaryDirectory(), "tomcat-users-other.xml");
        writeUserDatabaseXml(other, "  <role rolename=\"manager-gui\"/>\n" +
                "  <user username=\"admin1\" password=\"secret\" roles=\"manager-gui\"/>\n");

        SimpleHttpClient admin = new TestClient();
        admin.setPort(getPort());
        admin.connect();
        String token = loginAndGetToken(admin, "admin1");
        assertSignInOutdated(admin, false);

        changeResource(admin, token, "description", "The accounts of the manager");
        assertSignInOutdated(admin, false);

        changeResource(admin, token, "pathname", other.getAbsolutePath());
        assertSignInOutdated(admin, true);
        // It is so: one who is in the new file only cannot sign in, one who is in the old file only can
        request(admin, "POST", MANAGER2 + "/api/users", token,
                "{\"username\":\"carol\",\"password\":\"secret\",\"roles\":[\"manager-gui\"]}", 200);
        Assert.assertNull(database.findUser("carol"));
        assertSignedIn(signedIn("admin2"));
        // A resource of an application is another one, also under the same name
        String naming = "server/service/Tomcat/engine/Tomcat/host/localhost/context/+manager2/namingResources/0";
        request(admin, "POST", MANAGER2 + "/api/config/child", token, "{\"parent\":\"" + naming +
                "\",\"type\":\"resource\",\"name\":\"Users\",\"jndiType\":\"org.apache.catalina.UserDatabase\"}", 200);
        request(admin, "GET", MANAGER2 + "/api/config/node/" + naming + "/resource/Users", null, null, 200);
        Assert.assertNull(new JSONParser(admin.getResponseBody()).parseObject().get("signInOutdated"));

        changeResource(admin, token, "pathname", database.getPathname());
        assertSignInOutdated(admin, false);

        admin.disconnect();
    }


    private void changeResource(SimpleHttpClient client, String token, String setting, String value) throws Exception {
        request(client, "POST", MANAGER2 + "/api/config/attributes", token,
                "{\"id\":\"server/namingResources/0/resource/Users\",\"values\":{\"" + setting + "\":\"" +
                        value.replace("\\", "\\\\") + "\"}}",
                200);
    }


    private void assertSignInOutdated(SimpleHttpClient client, boolean expected) throws Exception {
        request(client, "GET", MANAGER2 + "/api/users", null, null, 200);
        Assert.assertEquals("Users page", Boolean.valueOf(expected),
                new JSONParser(client.getResponseBody()).parseObject().get("signInOutdated"));
        request(client, "GET", MANAGER2 + "/api/config/node/server/namingResources/0/resource/Users", null, null, 200);
        Assert.assertEquals("Configuration page", expected ? Boolean.TRUE : null,
                new JSONParser(client.getResponseBody()).parseObject().get("signInOutdated"));
    }


    /*
     * The account that the request is made with is not removed, and it does not give up the role that lets it in:
     * here the account is the one that the session was signed in with, not one of the same name.
     */
    @Test
    public void testOwnAccountIsProtected() throws Exception {
        setupWithRealm();

        SimpleHttpClient admin = new TestClient();
        admin.setPort(getPort());
        admin.connect();
        String token = loginAndGetToken(admin, "admin1");

        request(admin, "DELETE", MANAGER2 + "/api/users/admin1", token, null, 400);
        Assert.assertTrue(admin.getResponseBody(), admin.getResponseBody().contains("\"error\":\"SELF_REMOVAL\""));
        request(admin, "POST", MANAGER2 + "/api/users/admin1", token, "{\"roles\":[]}", 400);
        Assert.assertTrue(admin.getResponseBody(), admin.getResponseBody().contains("\"error\":\"SELF_LOCKOUT\""));
        Assert.assertNotNull(database.findUser("admin1"));
        // Still let in
        assertSignedIn(admin);

        admin.disconnect();
    }


    /*
     * What is taken from somebody who is signed in is gone at his next request, not at his next sign-in: the realm
     * asks the database for the roles of a user every time. With the account the session goes as well.
     */
    @Test
    public void testChangeReachesWhoIsSignedIn() throws Exception {
        setupWithRealm();

        SimpleHttpClient admin = new TestClient();
        admin.setPort(getPort());
        admin.connect();
        String token = loginAndGetToken(admin, "admin1");
        SimpleHttpClient other = signedIn("admin2");
        request(other, "GET", MANAGER2 + "/api/users", null, null, 200);

        // The role
        request(admin, "POST", MANAGER2 + "/api/users/admin2", token, "{\"roles\":[\"manager-status\"]}", 200);
        request(other, "GET", MANAGER2 + "/api/users", null, null, 403);
        request(other, "GET", MANAGER2 + "/api/status", null, null, 200);

        // The account
        request(admin, "DELETE", MANAGER2 + "/api/users/admin2", token, null, 200);
        Assert.assertEquals(1, sessionsEnded(admin));
        assertSignedOut(other);

        // Nor does it come back to life with a new account of the same name
        request(admin, "POST", MANAGER2 + "/api/users", token,
                "{\"username\":\"admin2\",\"password\":\"secret\",\"roles\":[\"manager-gui\"]}", 200);
        assertSignedOut(other);

        other.disconnect();
        admin.disconnect();
    }


    /*
     * A session does not ask for the password again: whoever got in with the old one stayed in. The one that makes
     * the change stays, and so does everybody else.
     */
    @Test
    public void testNewPasswordEndsTheSessions() throws Exception {
        setupWithRealm();

        SimpleHttpClient admin = new TestClient();
        admin.setPort(getPort());
        admin.connect();
        String token = loginAndGetToken(admin, "admin1");
        SimpleHttpClient ownOther = signedIn("admin1");
        SimpleHttpClient first = signedIn("admin2");
        SimpleHttpClient second = signedIn("admin2");

        // Another change is no reason
        request(admin, "POST", MANAGER2 + "/api/users/admin2", token, "{\"fullName\":\"Second\"}", 200);
        Assert.assertFalse(admin.getResponseBody(), admin.getResponseBody().contains("sessionsEnded"));
        assertSignedIn(first);

        request(admin, "POST", MANAGER2 + "/api/users/admin2", token, "{\"password\":\"secret\"}", 200);
        Assert.assertEquals(2, sessionsEnded(admin));
        assertSignedOut(first);
        assertSignedOut(second);
        assertSignedIn(ownOther);

        // The own one
        request(admin, "POST", MANAGER2 + "/api/users/admin1", token, "{\"password\":\"secret\"}", 200);
        Assert.assertEquals(1, sessionsEnded(admin));
        assertSignedOut(ownOther);
        assertSignedIn(admin);

        for (SimpleHttpClient client : new SimpleHttpClient[] { admin, ownOther, first, second }) {
            client.disconnect();
        }
    }


    /*
     * A user of the same name in a database that the manager does not sign in from is somebody else, and a change that
     * could not be saved did not take place.
     */
    @Test
    public void testSessionsThatAreNotEnded() throws Exception {
        setupWithRealm();
        File othersFile = new File(getTemporaryDirectory(), "tomcat-users-others.xml");
        writeUserDatabaseXml(othersFile, "  <user username=\"admin2\" password=\"secret\"/>\n");
        MemoryUserDatabase others = addUserDatabase("Others", othersFile, false);

        SimpleHttpClient admin = new TestClient();
        admin.setPort(getPort());
        admin.connect();
        String token = loginAndGetToken(admin, "admin1");
        SimpleHttpClient other = signedIn("admin2");

        request(admin, "POST", MANAGER2 + "/api/users/admin2", token,
                "{\"password\":\"changed\",\"name\":\"Others\"}", 200);
        Assert.assertEquals("changed", others.findUser("admin2").getPassword());
        Assert.assertEquals(0, sessionsEnded(admin));
        request(admin, "DELETE", MANAGER2 + "/api/users/admin2?name=Others", token, null, 200);
        Assert.assertEquals(0, sessionsEnded(admin));
        assertSignedIn(other);

        // A folder where the new file is to be written
        File newFile = new File(getTemporaryDirectory(), "tomcat-users-realm.xml.new");
        Assert.assertTrue(newFile.mkdir());
        Assert.assertTrue(new File(newFile, "in-the-way").createNewFile());
        request(admin, "POST", MANAGER2 + "/api/users/admin2", token,
                "{\"password\":\"changed\",\"name\":\"Users\"}", 500);
        assertSignedIn(other);

        other.disconnect();
        admin.disconnect();
    }


    /** Whoever is not signed in gets the login page, for any address and with the status of a success. */
    private void assertSignedOut(SimpleHttpClient client) throws Exception {
        request(client, "GET", MANAGER2 + "/api/status", null, null, 200);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("j_security_check"));
    }


    /** The status alone does not say it: the login page has the same one. */
    private void assertSignedIn(SimpleHttpClient client) throws Exception {
        request(client, "GET", MANAGER2 + "/api/users", null, null, 200);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().startsWith("{"));
    }


    /** What the answer to a change says about sessions. */
    private static int sessionsEnded(SimpleHttpClient client) throws Exception {
        Map<String, Object> answer = new JSONParser(client.getResponseBody()).parseObject();
        Assert.assertEquals(Boolean.TRUE, answer.get("ok"));
        return ((Number) answer.get("sessionsEnded")).intValue();
    }


    /*
     * A realm can compare hashes in place of the passwords themselves. A password that was saved as it was typed then
     * let nobody sign in, and could be read next to the hashes of the others.
     */
    @Test
    public void testPasswordIsSavedTheWayTheRealmComparesIt() throws Exception {
        MessageDigestCredentialHandler hashes = new MessageDigestCredentialHandler();
        hashes.setAlgorithm("SHA-256");
        setupWithRealm(hashes);
        database.findUser("admin1").setPassword(hashes.mutate("secret"));
        database.save();

        SimpleHttpClient admin = new TestClient();
        admin.setPort(getPort());
        admin.connect();
        String token = loginAndGetToken(admin, "admin1");
        request(admin, "GET", MANAGER2 + "/api/users", null, null, 200);
        Assert.assertTrue(admin.getResponseBody(), admin.getResponseBody().contains("\"readablePasswords\":false"));

        // Of a new user, and a new one of a user that is there
        request(admin, "POST", MANAGER2 + "/api/users", token,
                "{\"username\":\"carol\",\"password\":\"secret\",\"roles\":[\"manager-status\"]}", 200);
        request(admin, "POST", MANAGER2 + "/api/users/admin2", token, "{\"password\":\"secret\"}", 200);
        for (String name : new String[] { "carol", "admin2" }) {
            String stored = database.findUser(name).getPassword();
            Assert.assertNotEquals("secret", stored);
            Assert.assertTrue(stored, hashes.matches("secret", stored));
            SimpleHttpClient user = signedIn(name);
            request(user, "GET", MANAGER2 + "/api/status", null, null, 200);
            user.disconnect();
        }

        admin.disconnect();
    }


    /*
     * The list says which account is the own one, and which applications a role is for. It also has the roles that the
     * applications ask for and that the database does not have: on a new server these are all of them.
     */
    @Test
    public void testListSaysWhatTheRolesAreFor() throws Exception {
        setupWithRealm();
        Context shop = getTomcatInstance().addContext("/shop", null);
        shop.setDisplayName("Online shop");
        for (String role : new String[] { "manager-status", "shopper", "New Role" }) {
            shop.addSecurityRole(role);
        }

        SimpleHttpClient admin = new TestClient();
        admin.setPort(getPort());
        admin.connect();
        login(admin, "admin1");
        request(admin, "GET", MANAGER2 + "/api/users", null, null, 200);
        Map<String, Object> answer = new JSONParser(admin.getResponseBody()).parseObject();

        Assert.assertEquals(Map.of("admin1", Boolean.TRUE, "admin2", Boolean.FALSE), valueOf(answer, "users",
                "username", "self"));
        Map<Object, Object> applications = valueOf(answer, "roles", "rolename", "applications");
        Assert.assertEquals(List.of(MANAGER2), pathsOf(applications.get("manager-gui")));
        Assert.assertEquals(List.of(MANAGER2, "/shop"), pathsOf(applications.get("manager-status")));
        // Not the one with a name that is not created here
        Map<Object, Object> others = valueOf(answer, "otherRoles", "rolename", "applications");
        Assert.assertEquals(Set.of("shopper"), others.keySet());
        Assert.assertEquals(List.of("/shop"), pathsOf(others.get("shopper")));
        Assert.assertEquals(Boolean.TRUE, answer.get("readablePasswords"));
        Assert.assertEquals(Boolean.TRUE, answer.get("loaded"));

        admin.disconnect();
    }


    /** For every entry of a list of the answer, one of its values by another one. */
    private static Map<Object, Object> valueOf(Map<String, Object> answer, String list, String key, String value) {
        Map<Object, Object> result = new HashMap<>();
        for (Object item : (List<?>) answer.get(list)) {
            result.put(((Map<?, ?>) item).get(key), ((Map<?, ?>) item).get(value));
        }
        return result;
    }


    private static List<String> pathsOf(Object applications) {
        return ((List<?>) applications).stream().map(item -> String.valueOf(((Map<?, ?>) item).get("path"))).sorted()
                .toList();
    }
}
