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
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Hashtable;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import javax.naming.Name;
import javax.naming.RefAddr;
import javax.naming.Reference;
import javax.naming.spi.ObjectFactory;
import javax.sql.DataSource;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.Role;
import org.apache.catalina.Server;
import org.apache.catalina.User;
import org.apache.catalina.realm.UserDatabaseRealm;
import org.apache.catalina.startup.SimpleHttpClient;
import org.apache.catalina.users.DataSourceUserDatabase;
import org.apache.catalina.users.MemoryUserDatabase;
import org.apache.tomcat.util.descriptor.web.ContextResource;
import org.apache.tomcat.util.json.JSONParser;

/**
 * The user, group and role management API of the manager2 webapp, backed by a file based {@code UserDatabase} JNDI
 * resource.
 */
public class TestManager2WebappUsers extends Manager2WebappTestBase {

    @Test
    public void testUsersApiWithoutUserDatabase() throws Exception {
        setup(false);

        // The programmatic test instance has no UserDatabase JNDI resource
        // configured, so the API reports that no user database is available.
        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        request(client, "GET", MANAGER2 + "/api/users", null, null, 404);
        String body = client.getResponseBody();
        Assert.assertTrue(body.contains("\"error\":\"USER_DATABASE_MISSING\""));

        // Mutations are rejected for the same reason.
        request(client, "POST", MANAGER2 + "/api/users", token, "{\"username\":\"x\",\"password\":\"y\"}", 404);

        client.disconnect();
    }


    @Test
    public void testUserDatabaseReadonlyRejectsMutations() throws Exception {
        setup(false, true);

        File xmlFile = new File(getTemporaryDirectory(), "tomcat-users-readonly.xml");
        writeUserDatabaseXml(xmlFile, "  <role rolename=\"manager-gui\"/>\n" +
                "  <user username=\"manager1\" password=\"secret\" roles=\"manager-gui\"/>\n");
        addUserDatabase("Users", xmlFile, true);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        // The list reports the database as read-only.
        request(client, "GET", MANAGER2 + "/api/users", null, null, 200);
        String body = client.getResponseBody();
        Assert.assertTrue(body.contains("\"name\":\"Users\""));
        Assert.assertTrue(body.contains("\"readonly\":true"));
        Assert.assertTrue(body.contains("\"username\":\"manager1\""));
        Assert.assertTrue(body.contains("\"rolename\":\"manager-gui\""));

        // Mutations are rejected while the database is read-only.
        request(client, "POST", MANAGER2 + "/api/users", token, "{\"username\":\"bob\",\"password\":\"secret\"}", 400);
        Assert.assertTrue(client.getResponseBody().contains("USER_DATABASE_READONLY"));

        // A database that is not there, for reading and for a change.
        request(client, "GET", MANAGER2 + "/api/users?name=NoSuchDatabase", null, null, 400);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("USER_DATABASE_NOT_FOUND"));
        request(client, "POST", MANAGER2 + "/api/users?name=NoSuchDatabase", token,
                "{\"username\":\"bob\",\"password\":\"secret\"}", 400);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("USER_DATABASE_NOT_FOUND"));

        client.disconnect();
    }


    @Test
    public void testUsersAndGroupsCrudAndPersistence() throws Exception {
        setup(false, true);

        File xmlFile = new File(getTemporaryDirectory(), "tomcat-users-test.xml");
        writeUserDatabaseXml(xmlFile, "  <role rolename=\"manager-gui\"/>\n" +
                "  <user username=\"manager1\" password=\"secret\" roles=\"manager-gui\"/>\n");
        addUserDatabase("Users", xmlFile, false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        // Create a user with a new role; the change is persisted to the XML
        // file.
        request(client, "POST", MANAGER2 + "/api/users", token,
                "{\"username\":\"alice\",\"password\":\"wonderland\",\"fullName\":\"Alice\"," +
                        "\"roles\":[\"manager-gui\",\"ops\"]}",
                200);
        Assert.assertTrue(client.getResponseBody().contains("\"ok\":true"));
        Assert.assertTrue(readFile(xmlFile).contains("username=\"alice\""));
        Assert.assertTrue(readFile(xmlFile).contains("rolename=\"ops\""));

        // The list shows the user, its roles and the new role definition.
        request(client, "GET", MANAGER2 + "/api/users", null, null, 200);
        String body = client.getResponseBody();
        Assert.assertTrue(body.contains("\"username\":\"alice\""));
        Assert.assertTrue(body.contains("\"fullName\":\"Alice\""));
        Assert.assertTrue(body.contains("\"hasPassword\":true"));
        Assert.assertTrue(body.contains("\"rolename\":\"ops\""));

        // The password can be changed and is persisted.
        request(client, "POST", MANAGER2 + "/api/users/alice", token, "{\"password\":\"newsecret\"}", 200);
        Assert.assertTrue(readFile(xmlFile).contains("password=\"newsecret\""));

        // The roles of a user can be replaced.
        request(client, "POST", MANAGER2 + "/api/users/alice", token, "{\"roles\":[\"ops\"]}", 200);
        request(client, "GET", MANAGER2 + "/api/users", null, null, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"username\":\"alice\",\"fullName\":\"Alice\"," +
                "\"hasPassword\":true,\"self\":false,\"roles\":[\"ops\"]"));

        // Groups can be created, their members and roles set, and removed.
        request(client, "POST", MANAGER2 + "/api/groups", token,
                "{\"groupname\":\"staff\",\"description\":\"The staff\",\"roles\":[\"ops\"]}", 200);
        request(client, "POST", MANAGER2 + "/api/groups/staff", token, "{\"members\":[\"alice\",\"manager1\"]}",
                200);
        request(client, "GET", MANAGER2 + "/api/users", null, null, 200);
        body = client.getResponseBody();
        Assert.assertTrue(body.contains("\"groupname\":\"staff\""));
        Assert.assertTrue(body.contains("\"description\":\"The staff\""));
        Assert.assertTrue(body.contains("\"members\":[\"alice\",\"manager1\"]"));
        // alice inherits the group role in addition to her direct roles.
        Assert.assertTrue(body.contains("\"effectiveRoles\":[\"manager-gui\",\"ops\"]"));
        // The group is persisted.
        Assert.assertTrue(readFile(xmlFile).contains("groupname=\"staff\""));

        // Unknown members are rejected.
        request(client, "POST", MANAGER2 + "/api/groups/staff", token, "{\"members\":[\"nobody\"]}", 400);
        Assert.assertTrue(client.getResponseBody().contains("UNKNOWN_GROUP_MEMBER"));

        // The group roles can be replaced.
        request(client, "POST", MANAGER2 + "/api/groups/staff", token, "{\"roles\":[\"manager-status\"]}", 200);

        // Removing the group detaches it from its members.
        request(client, "DELETE", MANAGER2 + "/api/groups/staff", token, null, 200);
        request(client, "GET", MANAGER2 + "/api/users", null, null, 200);
        body = client.getResponseBody();
        Assert.assertFalse(body.contains("\"groupname\":\"staff\""));
        Assert.assertFalse(body.contains("\"members\":[\"alice\""));

        // Roles can be created explicitly (with a description) and are
        // persisted to the XML file.
        request(client, "POST", MANAGER2 + "/api/roles", token,
                "{\"rolename\":\"audit\",\"description\":\"Audit role\"}", 200);
        Assert.assertTrue(readFile(xmlFile).contains("rolename=\"audit\""));
        request(client, "GET", MANAGER2 + "/api/users", null, null, 200);
        body = client.getResponseBody();
        Assert.assertTrue(body.contains("\"rolename\":\"audit\",\"description\":\"Audit role\""));

        // An existing role name is rejected.
        request(client, "POST", MANAGER2 + "/api/roles", token, "{\"rolename\":\"audit\"}", 409);
        Assert.assertTrue(client.getResponseBody().contains("ROLE_EXISTS"));

        // Removing a role detaches it from the users that hold it.
        request(client, "POST", MANAGER2 + "/api/users/alice", token, "{\"roles\":[\"ops\",\"audit\"]}", 200);
        request(client, "DELETE", MANAGER2 + "/api/roles/audit", token, null, 200);
        request(client, "GET", MANAGER2 + "/api/users", null, null, 200);
        body = client.getResponseBody();
        Assert.assertFalse(body.contains("\"rolename\":\"audit\""));
        Assert.assertTrue(body.contains("\"roles\":[\"ops\"]"));
        Assert.assertFalse(readFile(xmlFile).contains("rolename=\"audit\""));

        // An unknown role is reported.
        request(client, "DELETE", MANAGER2 + "/api/roles/ghost", token, null, 404);
        Assert.assertTrue(client.getResponseBody().contains("ROLE_NOT_FOUND"));

        // A role held by the signed-in account cannot be removed.
        request(client, "DELETE", MANAGER2 + "/api/roles/manager-gui", token, null, 400);
        Assert.assertTrue(client.getResponseBody().contains("SELF_ROLE_REMOVAL"));

        // Removing a user removes it from the database and the file.
        request(client, "DELETE", MANAGER2 + "/api/users/alice", token, null, 200);
        Assert.assertFalse(readFile(xmlFile).contains("username=\"alice\""));

        // Existing names are rejected, unknown ones reported.
        request(client, "POST", MANAGER2 + "/api/users", token, "{\"username\":\"manager1\",\"password\":\"x\"}", 409);
        Assert.assertTrue(client.getResponseBody().contains("USER_EXISTS"));
        request(client, "POST", MANAGER2 + "/api/groups", token, "{\"groupname\":\"staff\"}", 200);
        request(client, "POST", MANAGER2 + "/api/groups", token, "{\"groupname\":\"staff\"}", 409);
        Assert.assertTrue(client.getResponseBody().contains("GROUP_EXISTS"));
        request(client, "DELETE", MANAGER2 + "/api/users/ghost", token, null, 404);
        Assert.assertTrue(client.getResponseBody().contains("USER_NOT_FOUND"));
        request(client, "DELETE", MANAGER2 + "/api/groups/ghost", token, null, 404);
        Assert.assertTrue(client.getResponseBody().contains("GROUP_NOT_FOUND"));

        // The signed-in account cannot remove itself.
        request(client, "DELETE", MANAGER2 + "/api/users/manager1", token, null, 400);
        Assert.assertTrue(client.getResponseBody().contains("SELF_REMOVAL"));

        client.disconnect();
    }

    @Test
    public void testTextThatCannotBeStoredIsRejected() throws Exception {
        setup(false, true);

        File xmlFile = new File(getTemporaryDirectory(), "tomcat-users-text.xml");
        writeUserDatabaseXml(xmlFile, "  <role rolename=\"manager-gui\"/>\n" +
                "  <user username=\"manager1\" password=\"secret\" roles=\"manager-gui\"/>\n");
        addUserDatabase("Users", xmlFile, false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        request(client, "POST", MANAGER2 + "/api/users", token, "{\"username\":\"alice\",\"password\":\"wonderland\"}",
                200);

        // Text that the XML file of the database cannot hold (most control
        // characters, U+FFFE, U+FFFF, half of a surrogate pair) or returns
        // changed (a tab or a line break in an attribute value is read back
        // as a space). Each entry is a JSON string escape.
        String[] rejected = { "\\u000b", "\\u0000", "\\t", "\\n", "\\r", "\\u007f", "\\u0085", "\\ufffe", "\\uffff",
                "\\ud800" };
        for (String escape : rejected) {
            String text = "\"a" + escape + "b\"";
            request(client, "POST", MANAGER2 + "/api/users", token,
                    "{\"username\":\"bob\",\"password\":\"secret\",\"fullName\":" + text + "}", 400);
            Assert.assertTrue(escape, client.getResponseBody().contains("\"error\":\"INVALID_VALUE\""));
            request(client, "POST", MANAGER2 + "/api/users", token, "{\"username\":\"bob\",\"password\":" + text + "}",
                    400);
            Assert.assertTrue(escape, client.getResponseBody().contains("\"error\":\"INVALID_VALUE\""));
            request(client, "POST", MANAGER2 + "/api/users/alice", token, "{\"password\":" + text + "}", 400);
            Assert.assertTrue(escape, client.getResponseBody().contains("\"error\":\"INVALID_VALUE\""));
            request(client, "POST", MANAGER2 + "/api/groups", token,
                    "{\"groupname\":\"staff\",\"description\":" + text + "}", 400);
            Assert.assertTrue(escape, client.getResponseBody().contains("\"error\":\"INVALID_VALUE\""));
            request(client, "POST", MANAGER2 + "/api/roles", token,
                    "{\"rolename\":\"ops\",\"description\":" + text + "}", 400);
            Assert.assertTrue(escape, client.getResponseBody().contains("\"error\":\"INVALID_VALUE\""));
        }

        // Nothing was created or changed, and the file can still be loaded,
        // which is what the server does at its next start.
        MemoryUserDatabase stored = load(xmlFile);
        Assert.assertNull(stored.findUser("bob"));
        Assert.assertNull(stored.findGroup("staff"));
        Assert.assertNull(stored.findRole("ops"));
        Assert.assertEquals("wonderland", stored.findUser("alice").getPassword());

        // Any other text is accepted and read back unchanged: accented
        // letters, Chinese, an emoji, the characters XML reserves, spaces.
        String json = "\"Zo\\u00eb  \\u674e\\u96f7 \\ud83d\\ude00 <&'\\\">\"";
        String text = "Zo\u00eb  \u674e\u96f7 \ud83d\ude00 <&'\">";
        request(client, "POST", MANAGER2 + "/api/users", token,
                "{\"username\":\"carol\",\"password\":" + json + ",\"fullName\":" + json + "}", 200);
        request(client, "POST", MANAGER2 + "/api/users/alice", token, "{\"password\":" + json + "}", 200);
        request(client, "POST", MANAGER2 + "/api/groups", token,
                "{\"groupname\":\"staff\",\"description\":" + json + "}", 200);
        request(client, "POST", MANAGER2 + "/api/roles", token, "{\"rolename\":\"ops\",\"description\":" + json + "}",
                200);

        stored = load(xmlFile);
        Assert.assertEquals(text, stored.findUser("carol").getFullName());
        Assert.assertEquals(text, stored.findUser("carol").getPassword());
        Assert.assertEquals(text, stored.findUser("alice").getPassword());
        Assert.assertEquals(text, stored.findGroup("staff").getDescription());
        Assert.assertEquals(text, stored.findRole("ops").getDescription());

        client.disconnect();
    }


    /*
     * The role that lets an administrator use this web application is held like any other: it is in the list of roles
     * that this API replaces as a whole, or it comes from a group that this API changes or removes. Without a check,
     * a typo in that list, or tidying up a group, takes the access away at once, also for the request that would put
     * it back. When that was the only administrator, somebody has to edit the file on the server.
     */
    @Test
    public void testOwnAccessCannotBeGivenUp() throws Exception {
        setup(false, true);

        File xmlFile = new File(getTemporaryDirectory(), "tomcat-users-self.xml");
        writeUserDatabaseXml(xmlFile, "  <role rolename=\"manager-gui\"/>\n" +
                "  <user username=\"manager1\" password=\"secret\" roles=\"manager-gui\"/>\n" +
                "  <user username=\"bob\" password=\"secret\" roles=\"manager-gui\"/>\n");
        MemoryUserDatabase db = addUserDatabase("Users", xmlFile, false);
        String stored = readFile(xmlFile);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        // The own list of roles: without the role, emptied, or with the role misspelt.
        for (String body : new String[] { "{\"roles\":[\"ops\"]}", "{\"roles\":[]}",
                "{\"roles\":[\"manger-gui\",\"ops\"]}" }) {
            request(client, "POST", MANAGER2 + "/api/users/manager1", token, body, 400);
            Assert.assertTrue(body + " -> " + client.getResponseBody(),
                    client.getResponseBody().contains("\"error\":\"SELF_LOCKOUT\""));
        }
        // Left out of the request, the list is not taken to be empty: the request is not one to remove the roles
        request(client, "POST", MANAGER2 + "/api/users/manager1", token, "{}", 400);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"error\":\"MISSING_FIELD\""));
        // Nothing was changed, in memory or in the file. The misspelt role was not created on the way.
        Assert.assertEquals(List.of("manager-gui"), rolesOf(db.findUser("manager1")));
        Assert.assertNull(db.findRole("manger-gui"));
        Assert.assertNull(db.findRole("ops"));
        Assert.assertEquals(stored, readFile(xmlFile));

        // A list that keeps the role is taken, and so is any list for another user.
        request(client, "POST", MANAGER2 + "/api/users/manager1", token, "{\"roles\":[\"manager-gui\",\"ops\"]}",
                200);
        request(client, "POST", MANAGER2 + "/api/users/bob", token, "{\"roles\":[]}", 200);
        Assert.assertEquals(List.of(), rolesOf(db.findUser("bob")));

        // Through a group: the role now comes from the group only.
        request(client, "POST", MANAGER2 + "/api/groups", token,
                "{\"groupname\":\"admins\",\"roles\":[\"manager-gui\"]}", 200);
        request(client, "POST", MANAGER2 + "/api/groups/admins", token, "{\"members\":[\"manager1\",\"bob\"]}",
                200);
        request(client, "POST", MANAGER2 + "/api/users/manager1", token, "{\"roles\":[\"ops\"]}", 200);
        Assert.assertEquals(List.of("ops"), rolesOf(db.findUser("manager1")));

        // The roles of the group, its members, and the group itself.
        request(client, "POST", MANAGER2 + "/api/groups/admins", token, "{\"roles\":[\"ops\"]}", 400);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"SELF_LOCKOUT\""));
        request(client, "POST", MANAGER2 + "/api/groups/admins", token, "{\"members\":[\"bob\"]}", 400);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"SELF_LOCKOUT\""));
        request(client, "DELETE", MANAGER2 + "/api/groups/admins", token, null, 400);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"SELF_LOCKOUT\""));
        Assert.assertNotNull(db.findGroup("admins"));
        Assert.assertEquals(List.of("manager-gui"), rolesOf(db.findGroup("admins").getRoles()));
        Assert.assertTrue(db.findUser("manager1").isInGroup(db.findGroup("admins")));

        // What does not cost the access is taken: another role for the group, another member leaving.
        request(client, "POST", MANAGER2 + "/api/groups/admins", token,
                "{\"roles\":[\"manager-gui\",\"audit\"]}", 200);
        request(client, "POST", MANAGER2 + "/api/groups/admins", token, "{\"members\":[\"manager1\"]}", 200);

        // The own groups, as the user: left without the group, or put into one that does not give the role.
        request(client, "POST", MANAGER2 + "/api/groups", token, "{\"groupname\":\"staff\",\"roles\":[\"ops\"]}",
                200);
        for (String body : new String[] { "{\"groups\":[]}", "{\"groups\":[\"staff\"]}" }) {
            request(client, "POST", MANAGER2 + "/api/users/manager1", token, body, 400);
            Assert.assertTrue(client.getResponseBody(),
                    client.getResponseBody().contains("\"error\":\"SELF_LOCKOUT\""));
            Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"field\":\"groups\""));
        }
        Assert.assertTrue(db.findUser("manager1").isInGroup(db.findGroup("admins")));
        // What counts is what is left after the whole change: the role comes back in the request that takes the group.
        request(client, "POST", MANAGER2 + "/api/users/manager1", token,
                "{\"roles\":[\"manager-gui\"],\"groups\":[]}", 200);
        request(client, "POST", MANAGER2 + "/api/users/manager1", token,
                "{\"roles\":[],\"groups\":[\"admins\",\"staff\"]}", 200);
        Assert.assertEquals(List.of(), rolesOf(db.findUser("manager1")));

        // With the role held directly again, the group can go.
        request(client, "POST", MANAGER2 + "/api/users/manager1", token, "{\"roles\":[\"manager-gui\"]}", 200);
        request(client, "DELETE", MANAGER2 + "/api/groups/admins", token, null, 200);
        Assert.assertNull(db.findGroup("admins"));

        // The administrator is still let in.
        request(client, "GET", MANAGER2 + "/api/users", null, null, 200);

        client.disconnect();
    }


    /*
     * A user is changed in one go: the full name, the password, the roles and the groups. What a request does not name
     * stays as it is, so that a change does not undo what somebody else has changed in the meantime, and when one part
     * of it cannot be made, no part is.
     */
    @Test
    public void testChangeOfAUserIsOneChange() throws Exception {
        setup(false, true);

        File xmlFile = new File(getTemporaryDirectory(), "tomcat-users-one.xml");
        writeUserDatabaseXml(xmlFile, "  <role rolename=\"manager-gui\"/>\n  <role rolename=\"ops\"/>\n" +
                "  <group groupname=\"staff\" roles=\"ops\"/>\n  <group groupname=\"night\"/>\n" +
                "  <user username=\"manager1\" password=\"secret\" roles=\"manager-gui\"/>\n" +
                "  <user username=\"alice\" password=\"wonderland\" fullName=\"Alice\" groups=\"staff\" " +
                "roles=\"ops\"/>\n");
        MemoryUserDatabase db = addUserDatabase("Users", xmlFile, false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        String alice = MANAGER2 + "/api/users/alice";

        // One part cannot be made. The answer says which.
        String[][] refused = { { "groups", "UNKNOWN_GROUP", "\"groups\":[\"night\",\"ghost\"]" },
                { "roles", "INVALID_NAME", "\"roles\":[\"a,b\"]" },
                { "password", "INVALID_VALUE", "\"password\":\"\"" },
                { "password", "MISSING_FIELD", "\"password\":null" },
                { "fullName", "INVALID_VALUE", "\"fullName\":\"a\\u000bb\"" } };
        String stored = readFile(xmlFile);
        for (String[] part : refused) {
            StringBuilder body = new StringBuilder("{" + part[2]);
            for (String[] other : new String[][] { { "fullName", "\"Alice Liddell\"" }, { "password", "\"new-one\"" },
                    { "roles", "[\"audit\"]" }, { "groups", "[\"night\"]" } }) {
                if (!other[0].equals(part[0])) {
                    body.append(",\"" + other[0] + "\":" + other[1]);
                }
            }
            request(client, "POST", alice, token, body + "}", 400);
            Map<String, Object> answer = new JSONParser(client.getResponseBody()).parseObject();
            Assert.assertEquals(part[1], answer.get("error"));
            Assert.assertEquals(part[0], answer.get("field"));
        }
        // Taken for no name at all, a number would have cleared the name
        request(client, "POST", alice, token, "{\"fullName\":7}", 400);
        Assert.assertEquals(stored, readFile(xmlFile));
        Assert.assertEquals("Alice", db.findUser("alice").getFullName());
        Assert.assertNull(db.findRole("audit"));

        // Each on its own, and the rest stays
        request(client, "POST", alice, token, "{\"groups\":[\"night\"]}", 200);
        User user = db.findUser("alice");
        Assert.assertTrue(user.isInGroup(db.findGroup("night")));
        Assert.assertFalse(user.isInGroup(db.findGroup("staff")));
        Assert.assertEquals(List.of("ops"), rolesOf(user));
        Assert.assertEquals("Alice", user.getFullName());
        Assert.assertEquals("wonderland", user.getPassword());
        request(client, "POST", alice, token, "{\"fullName\":\"\"}", 200);
        Assert.assertNull(user.getFullName());
        Assert.assertEquals("wonderland", user.getPassword());

        // All of it
        request(client, "POST", alice, token, "{\"fullName\":\"Alice Liddell\",\"password\":\"new-one\"," +
                "\"roles\":[\"audit\"],\"groups\":[\"staff\",\"night\"]}", 200);
        User reloaded = load(xmlFile).findUser("alice");
        Assert.assertEquals("Alice Liddell", reloaded.getFullName());
        Assert.assertEquals("new-one", reloaded.getPassword());
        Assert.assertEquals(List.of("audit"), rolesOf(reloaded));
        Assert.assertTrue(readFile(xmlFile), readFile(xmlFile).contains("groups=\"staff,night\"") ||
                readFile(xmlFile).contains("groups=\"night,staff\""));

        request(client, "POST", MANAGER2 + "/api/users/ghost", token, "{\"fullName\":\"Nobody\"}", 404);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"USER_NOT_FOUND\""));

        client.disconnect();
    }


    /*
     * A user is put into its groups, and a group gets its members, in the request that creates it. The page needed a
     * second one, and when that failed the user was there with less than was asked for.
     */
    @Test
    public void testNewUserAndNewGroupAreComplete() throws Exception {
        setup(false, true);

        File xmlFile = new File(getTemporaryDirectory(), "tomcat-users-complete.xml");
        writeUserDatabaseXml(xmlFile, "  <role rolename=\"manager-gui\"/>\n  <group groupname=\"staff\"/>\n" +
                "  <user username=\"manager1\" password=\"secret\" roles=\"manager-gui\"/>\n");
        MemoryUserDatabase db = addUserDatabase("Users", xmlFile, false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        request(client, "POST", MANAGER2 + "/api/users", token,
                "{\"username\":\"bob\",\"password\":\"secret\",\"groups\":[\"staff\",\"ghost\"]}", 400);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"field\":\"groups\""));
        Assert.assertNull(db.findUser("bob"));
        request(client, "POST", MANAGER2 + "/api/users", token,
                "{\"username\":\"bob\",\"password\":\"secret\",\"groups\":[\"staff\"]}", 200);
        Assert.assertTrue(db.findUser("bob").isInGroup(db.findGroup("staff")));

        request(client, "POST", MANAGER2 + "/api/groups", token,
                "{\"groupname\":\"night\",\"members\":[\"bob\",\"ghost\"]}", 400);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"field\":\"members\""));
        Assert.assertNull(db.findGroup("night"));
        request(client, "POST", MANAGER2 + "/api/groups", token,
                "{\"groupname\":\"night\",\"members\":[\"bob\"]}", 200);
        Assert.assertTrue(db.findUser("bob").isInGroup(db.findGroup("night")));

        // The description of a group and of a role can be changed, which only the file could
        request(client, "POST", MANAGER2 + "/api/groups/night", token, "{\"description\":\"The night shift\"}", 200);
        Assert.assertEquals("The night shift", db.findGroup("night").getDescription());
        Assert.assertTrue(db.findUser("bob").isInGroup(db.findGroup("night")));
        request(client, "POST", MANAGER2 + "/api/roles/manager-gui", token, "{\"description\":\"The boss\"}", 200);
        Assert.assertEquals("The boss", load(xmlFile).findRole("manager-gui").getDescription());
        request(client, "POST", MANAGER2 + "/api/roles/ghost", token, "{\"description\":\"x\"}", 404);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"ROLE_NOT_FOUND\""));

        // A name that is taken or that cannot be one: the answer says that it is the name
        String[][] names = { { "users", "username", "bob", "409" }, { "users", "username", "b b", "400" },
                { "users", "username", "", "400" }, { "groups", "groupname", "night", "409" },
                { "groups", "groupname", "", "400" }, { "roles", "rolename", "manager-gui", "409" },
                { "roles", "rolename", "", "400" } };
        for (String[] name : names) {
            request(client, "POST", MANAGER2 + "/api/" + name[0], token,
                    "{\"" + name[1] + "\":\"" + name[2] + "\",\"password\":\"secret\"}", Integer.parseInt(name[3]));
            Assert.assertTrue(client.getResponseBody(),
                    client.getResponseBody().contains("\"field\":\"" + name[1] + "\""));
        }

        client.disconnect();
    }


    /*
     * Every change is made in the running database first and then saved to its file. When the save fails, the change
     * must not stay behind in memory: the server would run on a state that the file does not have, the removed user
     * would be back after a restart, and the next save that works would write a change that was reported as failed.
     */
    @Test
    public void testFailedSaveChangesNothing() throws Exception {
        setup(false, true);

        File xmlFile = new File(getTemporaryDirectory(), "tomcat-users-failing.xml");
        writeUserDatabaseXml(xmlFile, "  <role rolename=\"manager-gui\"/>\n" + "  <role rolename=\"ops\"/>\n" +
                "  <user username=\"manager1\" password=\"secret\" roles=\"manager-gui\"/>\n" +
                "  <user username=\"alice\" password=\"wonderland\" roles=\"ops\"/>\n");
        MemoryUserDatabase db = addUserDatabase("Users", xmlFile, false);
        String stored = readFile(xmlFile);
        File newFile = new File(xmlFile.getPath() + ".new");
        File oldFile = new File(xmlFile.getPath() + ".old");

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        // The file that a save writes first cannot be written: something else is in its place.
        Assert.assertTrue(newFile.mkdir());
        Assert.assertTrue(new File(newFile, "in-the-way").createNewFile());
        String[][] changes = new String[][] {
                { "POST", "/api/users", "{\"username\":\"bob\",\"password\":\"secret\",\"roles\":[\"audit\"]}" },
                { "POST", "/api/users/alice", "{\"password\":\"changed\"}" },
                { "POST", "/api/users/alice", "{\"roles\":[\"audit\"]}" },
                { "POST", "/api/roles/ops", "{\"description\":\"changed\"}" },
                { "POST", "/api/groups", "{\"groupname\":\"staff\",\"roles\":[\"ops\"]}" },
                { "POST", "/api/roles", "{\"rolename\":\"extra\"}" }, { "DELETE", "/api/roles/ops", null },
                { "DELETE", "/api/users/alice", null } };
        for (String[] change : changes) {
            request(client, change[0], MANAGER2 + change[1], token, change[2], 500);
            Assert.assertTrue(change[1] + " -> " + client.getResponseBody(),
                    client.getResponseBody().contains("\"error\":\"USER_DATABASE_SAVE_FAILED\""));
        }
        assertAsStored(db, client);
        Assert.assertEquals(stored, readFile(xmlFile));
        Assert.assertTrue(new File(newFile, "in-the-way").delete());
        Assert.assertTrue(newFile.delete());

        // The new file is written, but cannot be put in place: the previous copy cannot be cleared away.
        Assert.assertTrue(oldFile.mkdir());
        Assert.assertTrue(new File(oldFile, "in-the-way").createNewFile());
        request(client, "POST", MANAGER2 + "/api/users", token, "{\"username\":\"carol\",\"password\":\"secret\"}",
                500);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"USER_DATABASE_SAVE_FAILED\""));
        Assert.assertNull(db.findUser("carol"));
        assertAsStored(db, client);
        Assert.assertEquals(stored, readFile(xmlFile));
        // The new file holds every password. It is not left lying next to the database.
        Assert.assertFalse(newFile.exists());
        Assert.assertTrue(new File(oldFile, "in-the-way").delete());
        Assert.assertTrue(oldFile.delete());

        // With the obstacle gone, a change is saved as before, and only that change.
        request(client, "POST", MANAGER2 + "/api/users", token, "{\"username\":\"dave\",\"password\":\"secret\"}",
                200);
        MemoryUserDatabase reloaded = load(xmlFile);
        Assert.assertNotNull(reloaded.findUser("dave"));
        Assert.assertNull(reloaded.findUser("bob"));
        Assert.assertNull(reloaded.findUser("carol"));
        Assert.assertEquals("wonderland", reloaded.findUser("alice").getPassword());
        Assert.assertNull(reloaded.findRole("audit"));

        client.disconnect();
    }


    /*
     * A user database that keeps its users in a database of its own is read-only unless it is configured otherwise,
     * and then takes every change in memory and saves nothing, without an error. One that is writable does the same
     * while its database cannot be reached. Neither may be shown as writable, and neither may answer "saved".
     */
    @Test
    public void testDatabaseBackedStoreIsNotReportedWritable() throws Exception {
        setup(false, true);

        File xmlFile = new File(getTemporaryDirectory(), "tomcat-users-jdbc.xml");
        writeUserDatabaseXml(xmlFile, "  <role rolename=\"manager-gui\"/>\n" +
                "  <user username=\"manager1\" password=\"secret\" roles=\"manager-gui\"/>\n");
        addUserDatabase("Users", xmlFile, false);
        DataSourceUserDatabase asConfiguredByDefault = addUnreachableDatabase("JdbcDefault", null);
        DataSourceUserDatabase writable = addUnreachableDatabase("JdbcWritable", "false");

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        // Read-only, as it is unless it is configured otherwise.
        request(client, "GET", MANAGER2 + "/api/users?name=JdbcDefault", null, null, 200);
        Map<String, Object> list = new JSONParser(client.getResponseBody()).parseObject();
        Assert.assertEquals("JdbcDefault", list.get("name"));
        Assert.assertEquals(Boolean.TRUE, list.get("readonly"));
        request(client, "POST", MANAGER2 + "/api/users", token,
                "{\"name\":\"JdbcDefault\",\"username\":\"mallory\",\"password\":\"secret\"}", 400);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"USER_DATABASE_READONLY\""));
        request(client, "POST", MANAGER2 + "/api/roles", token, "{\"name\":\"JdbcDefault\",\"rolename\":\"ops\"}", 400);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"USER_DATABASE_READONLY\""));
        // Nothing was taken into memory on the way.
        Assert.assertNull(asConfiguredByDefault.findUser("mallory"));

        // Writable, but its database cannot be reached: nothing can be listed, and nothing would be saved.
        request(client, "GET", MANAGER2 + "/api/users?name=JdbcWritable", null, null, 200);
        list = new JSONParser(client.getResponseBody()).parseObject();
        Assert.assertEquals(Boolean.FALSE, list.get("readonly"));
        Assert.assertEquals(Boolean.FALSE, list.get("available"));
        Assert.assertEquals(Boolean.FALSE, list.get("writable"));
        request(client, "POST", MANAGER2 + "/api/users", token,
                "{\"name\":\"JdbcWritable\",\"username\":\"mallory\",\"password\":\"secret\"}", 503);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"USER_DATABASE_UNAVAILABLE\""));
        Assert.assertNull(writable.findUser("mallory"));

        // The list of the databases says the same about each of them, whichever one is selected.
        request(client, "GET", MANAGER2 + "/api/users?name=Users", null, null, 200);
        list = new JSONParser(client.getResponseBody()).parseObject();
        Assert.assertEquals(Boolean.TRUE, list.get("available"));
        Assert.assertEquals(Boolean.TRUE, list.get("writable"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> databases = (List<Map<String, Object>>) list.get("databases");
        for (Map<String, Object> database : databases) {
            String name = (String) database.get("name");
            Assert.assertEquals(name, Boolean.valueOf("JdbcDefault".equals(name)), database.get("readonly"));
            // Both of the other two were asked for their users above, and neither could reach its database.
            Assert.assertEquals(name, Boolean.valueOf("Users".equals(name)), database.get("available"));
        }

        client.disconnect();
    }


    /*
     * An account with an empty password is open to anyone who knows its name: the login compares what is typed with
     * what is stored, and nothing with nothing is equal. It is created by a slip, saving a password dialog whose field
     * is still empty, and nothing in the list of users shows it.
     */
    @Test
    public void testEmptyPasswordIsRefused() throws Exception {
        setup(false, true);

        File xmlFile = new File(getTemporaryDirectory(), "tomcat-users-empty.xml");
        writeUserDatabaseXml(xmlFile, "  <role rolename=\"manager-gui\"/>\n" +
                "  <user username=\"manager1\" password=\"secret\" roles=\"manager-gui\"/>\n" +
                "  <user username=\"alice\" password=\"wonderland\"/>\n");
        MemoryUserDatabase db = addUserDatabase("Users", xmlFile, false);
        String stored = readFile(xmlFile);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        for (String empty : new String[] { "", " ", "   " }) {
            request(client, "POST", MANAGER2 + "/api/users", token,
                    "{\"username\":\"bob\",\"password\":\"" + empty + "\"}", 400);
            Map<String, Object> answer = new JSONParser(client.getResponseBody()).parseObject();
            Assert.assertEquals("INVALID_VALUE", answer.get("error"));
            Assert.assertNotNull(answer.get("message"));
            request(client, "POST", MANAGER2 + "/api/users/alice", token, "{\"password\":\"" + empty + "\"}",
                    400);
            Assert.assertTrue(client.getResponseBody().contains("\"error\":\"INVALID_VALUE\""));
        }
        Assert.assertNull(db.findUser("bob"));
        Assert.assertEquals("wonderland", db.findUser("alice").getPassword());
        Assert.assertEquals(stored, readFile(xmlFile));

        // A password with a space in it is a password.
        request(client, "POST", MANAGER2 + "/api/users/alice", token, "{\"password\":\"two words\"}", 200);
        Assert.assertEquals("two words", db.findUser("alice").getPassword());

        client.disconnect();
    }


    /*
     * Who changed what, from where, and how it ended: the design promises a line in the log for every change. There
     * was none for users, roles and passwords, and the lines of the other pages named neither the administrator nor
     * the address, and nothing was written for a change that was refused.
     */
    @Test
    public void testChangesAreWrittenToTheAuditLog() throws Exception {
        setup(false, true);

        File xmlFile = new File(getTemporaryDirectory(), "tomcat-users-audit.xml");
        writeUserDatabaseXml(xmlFile, "  <role rolename=\"manager-gui\"/>\n" +
                "  <user username=\"manager1\" password=\"secret\" roles=\"manager-gui\"/>\n");
        addUserDatabase("Users", xmlFile, false);
        UserDatabaseRealm realm = new UserDatabaseRealm();
        realm.setResourceName("Users");
        getTomcatInstance().getEngine().setRealm(realm);

        List<String> logged = new CopyOnWriteArrayList<>();
        Handler handler = new Handler() {

            @Override
            public void publish(LogRecord record) {
                logged.add(record.getMessage() + " " + record.getThrown());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        Context own = (Context) getTomcatInstance().getHost().findChild(MANAGER2);
        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        thread.setContextClassLoader(own.getLoader().getClassLoader());
        Logger ownRoot;
        try {
            ownRoot = Logger.getLogger("");
        } finally {
            thread.setContextClassLoader(original);
        }
        ownRoot.addHandler(handler);
        try {
            SimpleHttpClient client = new TestClient();
            client.setPort(getPort());
            client.connect();
            String token = loginAndGetToken(client, "manager1");

            // A change that is made, one that is refused, and one that the check of the token turns away.
            request(client, "POST", MANAGER2 + "/api/users", token,
                    "{\"username\":\"bob\",\"password\":\"pa55-w0rd\",\"roles\":[\"manager-status\",\"extra\"]}", 200);
            request(client, "POST", MANAGER2 + "/api/users", token,
                    "{\"username\":\"bob\",\"password\":\"pa55-w0rd\"}", 409);
            request(client, "POST", MANAGER2 + "/api/users/bob", token,
                    "{\"password\":\"an0ther-pa55\",\"groups\":[]}", 200);
            request(client, "POST", MANAGER2 + "/api/users/bob", "not-the-token",
                    "{\"password\":\"an0ther-pa55\"}", 403);
            // Another session of the same user, which a new password ends
            SimpleHttpClient second = new TestClient();
            second.setPort(getPort());
            second.connect();
            login(second, "manager1");
            second.disconnect();
            request(client, "POST", MANAGER2 + "/api/users/manager1", token, "{\"password\":\"an0ther-pa55\"}", 200);
            // What a change is about can be in its address alone, and it can be about something else than users.
            request(client, "DELETE", MANAGER2 + "/api/users/bob", token, null, 200);
            request(client, "POST", MANAGER2 + "/api/apps/testapp/expire?path=%2Ftestapp", token, "{\"idle\":30}",
                    200);
            // Reading changes nothing and is not written.
            request(client, "GET", MANAGER2 + "/api/users", null, null, 200);

            client.disconnect();
        } finally {
            ownRoot.removeHandler(handler);
        }

        List<String> audit = new ArrayList<>();
        for (String line : logged) {
            // Never a password, in any line that was logged.
            Assert.assertFalse(line, line.contains("pa55-w0rd") || line.contains("an0ther-pa55"));
            if (line.startsWith("Audit: ")) {
                audit.add(line.substring(0, line.lastIndexOf(' ')));
            }
        }
        String who = "Audit: user [manager1] from [127.0.0.1]: ";
        Assert.assertEquals(List.of(
                who + "POST /api/users (user [bob], roles [manager-status, extra]) -> 200",
                who + "POST /api/users (user [bob], roles []) -> 409 USER_EXISTS",
                who + "POST /api/users/bob (password [changed], groups []) -> 200",
                who + "POST /api/users/bob -> 403 CSRF",
                who + "POST /api/users/manager1 (password [changed], sessions ended [1]) -> 200",
                who + "DELETE /api/users/bob -> 200",
                who + "POST /api/apps/testapp/expire?path=%2Ftestapp (idle [30]) -> 200"), audit);
    }


    /*
     * A request body that is not valid JSON is the fault of the request: 400, with a message. The parser quotes the
     * text it has read in its own message, and a body of this API holds passwords, so that message goes neither into
     * the answer nor into the log. Part of what the parser finds it reports with an Error (an escape it does not
     * know, a raw tab in a string, a body that ends inside a string); unhandled, that ended in the error page of the
     * container, with the beginning of the password on it and in the log.
     */
    @Test
    public void testMalformedBodyDoesNotGiveThePasswordAway() throws Exception {
        setup(false, true);

        File xmlFile = new File(getTemporaryDirectory(), "tomcat-users-json.xml");
        writeUserDatabaseXml(xmlFile, "  <role rolename=\"manager-gui\"/>\n" +
                "  <user username=\"manager1\" password=\"secret\" roles=\"manager-gui\"/>\n" +
                "  <user username=\"alice\" password=\"wonderland\" roles=\"manager-gui\"/>\n");
        MemoryUserDatabase db = addUserDatabase("Users", xmlFile, false);

        // What the web application and the container log while the requests are made.
        List<String> logged = new CopyOnWriteArrayList<>();
        Handler handler = new Handler() {

            @Override
            public void publish(LogRecord record) {
                logged.add(record.getMessage() + " " + record.getThrown());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        Context own = (Context) getTomcatInstance().getHost().findChild(MANAGER2);
        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        thread.setContextClassLoader(own.getLoader().getClassLoader());
        Logger ownRoot;
        try {
            ownRoot = Logger.getLogger("");
        } finally {
            thread.setContextClassLoader(original);
        }
        Logger serverRoot = Logger.getLogger("");
        ownRoot.addHandler(handler);
        serverRoot.addHandler(handler);
        try {
            SimpleHttpClient client = new TestClient();
            client.setPort(getPort());
            client.connect();
            String token = loginAndGetToken(client, "manager1");

            String[] bodies = new String[] {
                    // An escape that JSON does not have, a raw tab, and a body that ends inside the password.
                    "{\"username\":\"svc\",\"password\":\"Sup3r\\wSecret\"}",
                    "{\"username\":\"svc\",\"password\":\"Sup3r\tSecret\"}", "{\"username\":\"svc\",\"password\":\"Sup3rSecret",
                    // An ordinary syntax error after the password.
                    "{\"username\":\"svc\",\"password\":\"Sup3rSecret\" \"roles\":[]}" };
            for (String body : bodies) {
                request(client, "POST", MANAGER2 + "/api/users", token, body, 400);
                String answer = client.getResponseBody();
                Assert.assertTrue(answer, answer.contains("\"error\":\"INVALID_JSON\""));
                Assert.assertFalse(answer, answer.contains("Sup3r"));
                request(client, "POST", MANAGER2 + "/api/users/alice", token, body, 400);
                Assert.assertFalse(client.getResponseBody().contains("Sup3r"));
            }
            // A list with something in it that is not a name.
            request(client, "POST", MANAGER2 + "/api/users/alice", token, "{\"roles\":[\"manager-gui\",7]}", 400);
            Assert.assertTrue(client.getResponseBody().contains("\"ok\":false"));
            request(client, "POST", MANAGER2 + "/api/users/alice", token, "{\"roles\":\"manager-gui\"}", 400);
            Assert.assertTrue(client.getResponseBody().contains("\"ok\":false"));

            client.disconnect();
        } finally {
            ownRoot.removeHandler(handler);
            serverRoot.removeHandler(handler);
        }

        Assert.assertNull(db.findUser("svc"));
        Assert.assertEquals("wonderland", db.findUser("alice").getPassword());
        Assert.assertEquals(List.of("manager-gui"), rolesOf(db.findUser("alice")));
        for (String line : logged) {
            Assert.assertFalse("The log has the password: " + line, line.contains("Sup3r"));
        }
    }


    /*
     * The file of a user database may hold names that this API would not create: a role with a space in it, a user
     * with an accented letter. Only the comma is special in the file. The lists of the roles of a user and of the
     * members of a group are replaced as a whole, and the dialogs send the names that are there together with the
     * new ones, so a name that exists must be taken; refusing it made these lists impossible to change at all.
     */
    @Test
    public void testNamesThatAreAlreadyThereAreAccepted() throws Exception {
        setup(false, true);

        File xmlFile = new File(getTemporaryDirectory(), "tomcat-users-names.xml");
        writeUserDatabaseXml(xmlFile, "  <role rolename=\"manager-gui\"/>\n" + "  <role rolename=\"Domain Users\"/>\n" +
                "  <group groupname=\"staff\" roles=\"Domain Users\"/>\n" +
                "  <user username=\"manager1\" password=\"secret\" roles=\"manager-gui\"/>\n" +
                "  <user username=\"alice\" password=\"wonderland\" roles=\"Domain Users\"/>\n" +
                "  <user username=\"j\u00f6rg\" password=\"secret\" groups=\"staff\"/>\n");
        MemoryUserDatabase db = addUserDatabase("Users", xmlFile, false);
        Assert.assertNotNull(db.findUser("j\u00f6rg"));

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        // A role is added to a user who has the role with the space in its name, and to the group.
        request(client, "POST", MANAGER2 + "/api/users/alice", token, "{\"roles\":[\"Domain Users\",\"ops\"]}", 200);
        Assert.assertEquals(List.of("Domain Users", "ops"), rolesOf(db.findUser("alice")));
        request(client, "POST", MANAGER2 + "/api/groups/staff", token, "{\"roles\":[\"Domain Users\",\"ops\"]}",
                200);
        Assert.assertEquals(List.of("Domain Users", "ops"), rolesOf(db.findGroup("staff").getRoles()));
        // A member is added to the group that has the user with the accented letter.
        request(client, "POST", MANAGER2 + "/api/groups/staff", token, "{\"members\":[\"j\\u00f6rg\",\"alice\"]}",
                200);
        Assert.assertTrue(db.findUser("j\u00f6rg").isInGroup(db.findGroup("staff")));
        Assert.assertTrue(db.findUser("alice").isInGroup(db.findGroup("staff")));

        // A name like that is still not created here, and the answer says which name it is.
        request(client, "POST", MANAGER2 + "/api/users/alice", token, "{\"roles\":[\"ops\",\"New Role\"]}", 400);
        Map<String, Object> answer = new JSONParser(client.getResponseBody()).parseObject();
        Assert.assertEquals("INVALID_NAME", answer.get("error"));
        Assert.assertTrue(String.valueOf(answer.get("message")).contains("New Role"));
        Assert.assertNull(db.findRole("New Role"));
        Assert.assertEquals(List.of("Domain Users", "ops"), rolesOf(db.findUser("alice")));
        request(client, "POST", MANAGER2 + "/api/groups", token, "{\"groupname\":\"more\",\"roles\":[\"New Role\"]}", 400);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"INVALID_NAME\""));
        Assert.assertNull(db.findGroup("more"));
        request(client, "POST", MANAGER2 + "/api/users", token,
                "{\"username\":\"bob\",\"password\":\"secret\",\"roles\":[\"New Role\"]}", 400);
        Assert.assertNull(db.findUser("bob"));

        client.disconnect();
    }


    /*
     * With several user databases a change has to say which one it is for. A change that does not say went to the
     * default one, which is the database the server itself signs its administrators in against: the page showed one
     * database and changed the passwords, the roles and the users of another.
     */
    @Test
    public void testChangeNamesItsDatabaseWhenThereAreSeveral() throws Exception {
        setup(false, true);

        File serverFile = new File(getTemporaryDirectory(), "tomcat-users-server.xml");
        writeUserDatabaseXml(serverFile, "  <role rolename=\"manager-gui\"/>\n" +
                "  <user username=\"manager1\" password=\"secret\" roles=\"manager-gui\"/>\n" +
                "  <user username=\"admin\" password=\"server-secret\"/>\n");
        File applicationFile = new File(getTemporaryDirectory(), "tomcat-users-application.xml");
        writeUserDatabaseXml(applicationFile, "  <user username=\"admin\" password=\"application-secret\"/>\n");
        // The first is the one that is taken when a request names none.
        MemoryUserDatabase server = addUserDatabase("UserDatabase", serverFile, false);
        MemoryUserDatabase application = addUserDatabase("AppUsers", applicationFile, false);
        String serverStored = readFile(serverFile);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        // Reading without a name still shows the default database, and lists both.
        request(client, "GET", MANAGER2 + "/api/users", null, null, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"name\":\"UserDatabase\",\"readonly\""));

        // A change without a name is for neither.
        String[][] unnamed = new String[][] {
                { "POST", "/api/users", "{\"username\":\"bob\",\"password\":\"secret\"}" },
                { "POST", "/api/users/admin", "{\"password\":\"changed\"}" },
                { "POST", "/api/users/admin", "{\"roles\":[\"ops\"]}" },
                { "POST", "/api/groups", "{\"groupname\":\"staff\"}" }, { "POST", "/api/roles", "{\"rolename\":\"ops\"}" },
                { "DELETE", "/api/users/admin", null } };
        for (String[] change : unnamed) {
            request(client, change[0], MANAGER2 + change[1], token, change[2], 400);
            Assert.assertTrue(change[1] + " -> " + client.getResponseBody(),
                    client.getResponseBody().contains("\"error\":\"USER_DATABASE_NAME_REQUIRED\""));
        }
        Assert.assertNull(server.findUser("bob"));
        Assert.assertEquals("server-secret", server.findUser("admin").getPassword());
        Assert.assertEquals(serverStored, readFile(serverFile));

        // The same changes for the second database reach the second database, and only it.
        request(client, "POST", MANAGER2 + "/api/users", token,
                "{\"name\":\"AppUsers\",\"username\":\"bob\",\"password\":\"secret\"}", 200);
        request(client, "POST", MANAGER2 + "/api/users/admin", token,
                "{\"name\":\"AppUsers\",\"password\":\"changed\"}", 200);
        request(client, "DELETE", MANAGER2 + "/api/users/bob?name=AppUsers", token, null, 200);
        Assert.assertEquals("changed", application.findUser("admin").getPassword());
        Assert.assertNull(application.findUser("bob"));
        Assert.assertTrue(readFile(applicationFile).contains("password=\"changed\""));
        Assert.assertEquals("server-secret", server.findUser("admin").getPassword());
        Assert.assertEquals(serverStored, readFile(serverFile));

        client.disconnect();
    }


    /*
     * A user database of the kind that keeps its users in a database of its own, whose database cannot be reached.
     */
    private DataSourceUserDatabase addUnreachableDatabase(String name, String readonly) throws Exception {
        ContextResource resource = new ContextResource();
        resource.setName(name);
        resource.setType("org.apache.catalina.UserDatabase");
        resource.setProperty("factory", UnreachableUserDatabaseFactory.class.getName());
        if (readonly != null) {
            resource.setProperty("readonly", readonly);
        }
        getTomcatInstance().getServer().getGlobalNamingResources().addResource(resource);
        return (DataSourceUserDatabase) getTomcatInstance().getServer().getGlobalNamingContext().lookup(name);
    }


    public static class UnreachableUserDatabaseFactory implements ObjectFactory {

        @Override
        public Object getObjectInstance(Object obj, Name name, javax.naming.Context nameCtx,
                Hashtable<?,?> environment) throws Exception {
            DataSourceUserDatabase database = new DataSourceUserDatabase(new UnreachableDataSource(), name.toString());
            database.setUserTable("users");
            database.setUserNameCol("user_name");
            database.setUserCredCol("user_pass");
            RefAddr readonly = ((Reference) obj).get("readonly");
            if (readonly != null) {
                database.setReadonly(Boolean.parseBoolean(String.valueOf(readonly.getContent())));
            }
            database.open();
            return database;
        }
    }


    public static class UnreachableDataSource implements DataSource {

        @Override
        public Connection getConnection() throws SQLException {
            throw new SQLException("The database of this test cannot be reached");
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return getConnection();
        }

        @Override
        public PrintWriter getLogWriter() {
            return null;
        }

        @Override
        public void setLogWriter(PrintWriter out) {
        }

        @Override
        public void setLoginTimeout(int seconds) {
        }

        @Override
        public int getLoginTimeout() {
            return 0;
        }

        @Override
        public Logger getParentLogger() throws SQLFeatureNotSupportedException {
            throw new SQLFeatureNotSupportedException();
        }

        @Override
        public <T> T unwrap(Class<T> iface) throws SQLException {
            throw new SQLException();
        }

        @Override
        public boolean isWrapperFor(Class<?> iface) {
            return false;
        }
    }


    /*
     * The state of the database file of the test above: nothing of the changes that could not be saved is in effect.
     */
    private void assertAsStored(MemoryUserDatabase db, SimpleHttpClient client) throws Exception {
        Assert.assertNull(db.findUser("bob"));
        Assert.assertNotNull(db.findUser("alice"));
        Assert.assertEquals("wonderland", db.findUser("alice").getPassword());
        Assert.assertEquals(List.of("ops"), rolesOf(db.findUser("alice")));
        Assert.assertNull(db.findGroup("staff"));
        Assert.assertNull(db.findRole("audit"));
        Assert.assertNull(db.findRole("extra"));
        Assert.assertNotNull(db.findRole("ops"));
        Assert.assertEquals(List.of("manager-gui"), rolesOf(db.findUser("manager1")));
        // The list that the page shows says the same.
        request(client, "GET", MANAGER2 + "/api/users", null, null, 200);
        String list = client.getResponseBody();
        Assert.assertFalse(list.contains("\"username\":\"bob\""));
        Assert.assertTrue(list.contains("\"username\":\"alice\""));
        Assert.assertFalse(list.contains("\"groupname\":\"staff\""));
    }


    private static List<String> rolesOf(User user) {
        return rolesOf(user.getRoles());
    }


    private static List<String> rolesOf(Iterator<Role> roles) {
        List<String> names = new ArrayList<>();
        while (roles.hasNext()) {
            names.add(roles.next().getRolename());
        }
        Collections.sort(names);
        return names;
    }


    /**
     * Load the file the way the server does when it starts. Fails if the file cannot be parsed.
     */
    private static MemoryUserDatabase load(File xmlFile) throws Exception {
        MemoryUserDatabase database = new MemoryUserDatabase();
        database.setPathname(xmlFile.getAbsolutePath());
        database.open();
        return database;
    }

    /*
     * A request that replaces the roles of a user or of a group, or the members of a group, has to say what the new
     * list is. Without the list (a body without it, with a misspelled name for it, or no body at all) the request
     * was taken to mean "none" and removed them all, with the answer of a success.
     */
    @Test
    public void testReplacingAListNeedsTheList() throws Exception {
        setup(false, true);

        File xmlFile = new File(getTemporaryDirectory(), "tomcat-users-list.xml");
        writeUserDatabaseXml(xmlFile, "  <role rolename=\"manager-gui\"/>\n  <role rolename=\"ops\"/>\n" +
                "  <group groupname=\"staff\" roles=\"ops\"/>\n" +
                "  <user username=\"manager1\" password=\"secret\" roles=\"manager-gui\"/>\n" +
                "  <user username=\"alice\" password=\"secret\" groups=\"staff\" roles=\"ops\"/>\n");
        MemoryUserDatabase db = addUserDatabase("Users", xmlFile, false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String[] addresses = { "/api/users/alice", "/api/groups/staff", "/api/roles/ops" };
        for (String address : addresses) {
            for (String body : new String[] { "{}", "{\"role\":[\"ops\"],\"member\":[\"alice\"]}",
                    "{\"roles\":null,\"members\":null}", null }) {
                request(client, "POST", MANAGER2 + address, token, body, 400);
                Assert.assertTrue(address + " " + body + ": " + client.getResponseBody(),
                        client.getResponseBody().contains("\"error\":\"MISSING_FIELD\""));
            }
        }
        Assert.assertTrue(db.findUser("alice").getRoles().hasNext());
        Assert.assertTrue(db.findGroup("staff").getRoles().hasNext());
        Assert.assertTrue(db.findGroup("staff").getUsers().hasNext());

        // An empty list is how to say "none"
        request(client, "POST", MANAGER2 + "/api/users/alice", token, "{\"roles\":[]}", 200);
        Assert.assertFalse(db.findUser("alice").getRoles().hasNext());
        request(client, "POST", MANAGER2 + "/api/groups/staff", token, "{\"members\":[]}", 200);
        Assert.assertFalse(db.findGroup("staff").getUsers().hasNext());
        request(client, "POST", MANAGER2 + "/api/groups/staff", token, "{\"roles\":[]}", 200);
        Assert.assertFalse(db.findGroup("staff").getRoles().hasNext());

        client.disconnect();
    }

    /*
     * A name made of dots only (".", "..") is not the name of a user, a group or a role: it was created, and could
     * then not be reached any more, because an address with such a part is the address of something else. Nor is a
     * name that is longer than a database column holds.
     */
    @Test
    public void testNamesThatCannotBeAddressedAreRefused() throws Exception {
        setup(false, true);

        File xmlFile = new File(getTemporaryDirectory(), "tomcat-users-names.xml");
        writeUserDatabaseXml(xmlFile, "  <role rolename=\"manager-gui\"/>\n  <role rolename=\"ops\"/>\n" +
                "  <group groupname=\"staff\" roles=\"ops\"/>\n" +
                "  <user username=\"manager1\" password=\"secret\" roles=\"manager-gui\"/>\n" +
                "  <user username=\"alice\" password=\"secret\" groups=\"staff\" roles=\"ops\"/>\n");
        MemoryUserDatabase db = addUserDatabase("Users", xmlFile, false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        String longName = "n".repeat(300);
        for (String name : new String[] { ".", "..", "...", longName }) {
            request(client, "POST", MANAGER2 + "/api/users", token,
                    "{\"username\":\"" + name + "\",\"password\":\"secret\"}", 400);
            Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"error\":\"INVALID_NAME\""));
            request(client, "POST", MANAGER2 + "/api/groups", token, "{\"groupname\":\"" + name + "\"}", 400);
            Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"error\":\"INVALID_NAME\""));
            request(client, "POST", MANAGER2 + "/api/roles", token, "{\"rolename\":\"" + name + "\"}", 400);
            Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"error\":\"INVALID_NAME\""));
            Assert.assertNull(db.findUser(name));
            Assert.assertNull(db.findGroup(name));
            Assert.assertNull(db.findRole(name));
        }
        // A dot in a name is fine
        request(client, "POST", MANAGER2 + "/api/roles", token, "{\"rolename\":\"team.one\"}", 200);
        Assert.assertNotNull(db.findRole("team.one"));

        client.disconnect();
    }

    /*
     * A file based database that the server could not read again (a hand edit that left the file broken) is empty
     * in memory, and its file is all that is left of its users. A change through the API was written over that
     * file: the one user that was added replaced all the others. Such a database takes no change until its file can
     * be read again.
     */
    @Test
    public void testDatabaseThatCouldNotBeReadTakesNoChange() throws Exception {
        setup(false, true);

        File xmlFile = new File(getTemporaryDirectory(), "tomcat-users-lost.xml");
        writeUserDatabaseXml(xmlFile, "  <role rolename=\"manager-gui\"/>\n  <role rolename=\"ops\"/>\n" +
                "  <group groupname=\"staff\" roles=\"ops\"/>\n" +
                "  <user username=\"manager1\" password=\"secret\" roles=\"manager-gui\"/>\n" +
                "  <user username=\"alice\" password=\"secret\" groups=\"staff\" roles=\"ops\"/>\n");
        MemoryUserDatabase db = addUserDatabase("Users", xmlFile, false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        // What a hand edit can leave behind: the file is not XML any more
        String broken = readFile(xmlFile).replace("</tomcat-users>", "<role rolename=\"added-by-hand\">");
        Assert.assertTrue(broken.contains("<user username=\"alice\""));
        writeLogFile(xmlFile, broken);
        // The server reads a file again that has another time than the one it read, and is not being written
        Assert.assertTrue(xmlFile.setLastModified(System.currentTimeMillis() - 60000));
        db.backgroundProcess();
        Assert.assertNull("The server has read the broken file after all", db.findUser("alice"));

        request(client, "POST", MANAGER2 + "/api/users", token, "{\"username\":\"bob\",\"password\":\"secret\"}",
                409);
        Assert.assertTrue(client.getResponseBody(),
                client.getResponseBody().contains("\"error\":\"USER_DATABASE_NOT_LOADED\""));
        // The list has nobody in it, and says that this is not so
        request(client, "GET", MANAGER2 + "/api/users", null, null, 200);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"loaded\":false"));
        request(client, "POST", MANAGER2 + "/api/roles", token, "{\"rolename\":\"fresh\"}", 409);
        // The file is as the hand edit left it, to be put right
        Assert.assertEquals(broken, readFile(xmlFile));

        client.disconnect();
    }


    /*
     * The user databases are found among the resources of the server. Looking for them made every resource of the
     * server ready, a pool of database connections for example, and one resource that could not be made ready ended
     * the search: the page then said that the server has no user database. A database whose name has a part before
     * a solidus ("auth/Users") was not found either.
     */
    @Test
    public void testUserDatabasesAreFoundNextToOtherResources() throws Exception {
        setup(false, true);

        Server server = getTomcatInstance().getServer();
        // A resource that cannot be made ready, with a name that comes before the others
        ContextResource broken = new ContextResource();
        broken.setName("AAA-broken");
        broken.setType("javax.sql.DataSource");
        broken.setProperty("factory", "org.apache.tomcat.manager2.NoSuchFactory");
        server.getGlobalNamingResources().addResource(broken);
        // One that leaves a mark when it is made ready
        System.clearProperty(MarkingFactory.MADE);
        ContextResource marking = new ContextResource();
        marking.setName("BBB-marking");
        marking.setType("java.lang.String");
        marking.setProperty("factory", MarkingFactory.class.getName());
        server.getGlobalNamingResources().addResource(marking);

        File xmlFile = new File(getTemporaryDirectory(), "tomcat-users-found.xml");
        writeUserDatabaseXml(xmlFile, "  <role rolename=\"manager-gui\"/>\n" +
                "  <user username=\"manager1\" password=\"secret\" roles=\"manager-gui\"/>\n");
        addUserDatabase("Users", xmlFile, false);
        File nestedFile = new File(getTemporaryDirectory(), "tomcat-users-nested.xml");
        writeUserDatabaseXml(nestedFile, "  <user username=\"nested1\" password=\"secret\"/>\n");
        addUserDatabase("auth/Users", nestedFile, false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        loginAndGetToken(client, "manager1");

        request(client, "GET", MANAGER2 + "/api/users?name=Users", null, null, 200);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"username\":\"manager1\""));
        request(client, "GET", MANAGER2 + "/api/users?name=auth%2FUsers", null, null, 200);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"username\":\"nested1\""));
        Assert.assertNull("A resource that is no user database was made ready", System.getProperty(MarkingFactory.MADE));

        client.disconnect();
    }


    /*
     * The list is made from one reading of the users and one of the groups. Every group was asked for its users,
     * which makes a database go through all of its users once more for each group, and every user and every group
     * of the list was looked up again, one at a time. Behind a data source each of those is a round of statements.
     */
    @Test
    public void testListReadsTheDatabaseOnce() throws Exception {
        setup(false, true);

        File xmlFile = new File(getTemporaryDirectory(), "tomcat-users-counted.xml");
        writeUserDatabaseXml(xmlFile, "  <role rolename=\"reader\"/>\n" + "  <role rolename=\"writer\"/>\n" +
                "  <group groupname=\"readers\" roles=\"reader\"/>\n" +
                "  <group groupname=\"writers\" roles=\"writer\"/>\n" + "  <group groupname=\"nobody\"/>\n" +
                "  <user username=\"anna\" password=\"secret\" groups=\"readers,writers\"/>\n" +
                "  <user username=\"ben\" password=\"secret\" groups=\"readers\"/>\n" +
                "  <user username=\"cleo\" password=\"secret\" roles=\"writer\"/>\n");
        ContextResource resource = new ContextResource();
        resource.setName("Counted");
        resource.setType("org.apache.catalina.UserDatabase");
        resource.setProperty("factory", CountingDatabaseFactory.class.getName());
        resource.setProperty("pathname", xmlFile.getAbsolutePath());
        getTomcatInstance().getServer().getGlobalNamingResources().addResource(resource);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");

        // Once before, so that the database is there, and then counted
        request(client, "GET", MANAGER2 + "/api/users?name=Counted", null, null, 200);
        CountingDatabase.reset();
        request(client, "GET", MANAGER2 + "/api/users?name=Counted", null, null, 200);
        Assert.assertEquals("Readings of all users", 1, CountingDatabase.allUsers.get());
        Assert.assertEquals("Readings of all groups", 1, CountingDatabase.allGroups.get());
        Assert.assertEquals("Users and groups looked up one at a time", 0, CountingDatabase.single.get());

        // And it says what it said
        Map<String, Object> payload = new JSONParser(client.getResponseBody()).parseObject();
        Map<String, List<Object>> members = new java.util.HashMap<>();
        for (Object group : (List<?>) payload.get("groups")) {
            Map<?,?> entry = (Map<?,?>) group;
            @SuppressWarnings("unchecked")
            List<Object> names = (List<Object>) entry.get("members");
            members.put(String.valueOf(entry.get("groupname")), names);
        }
        Assert.assertEquals(List.of("anna", "ben"), members.get("readers"));
        Assert.assertEquals(List.of("anna"), members.get("writers"));
        Assert.assertEquals(List.of(), members.get("nobody"));
        for (Object user : (List<?>) payload.get("users")) {
            Map<?,?> entry = (Map<?,?>) user;
            List<?> effective = (List<?>) entry.get("effectiveRoles");
            switch (String.valueOf(entry.get("username"))) {
                case "anna" -> Assert.assertEquals(List.of("reader", "writer"), effective);
                case "ben" -> Assert.assertEquals(List.of("reader"), effective);
                default -> Assert.assertEquals(List.of("writer"), effective);
            }
        }

        client.disconnect();
    }


    /**
     * A user database in a file that counts how it is read.
     */
    public static class CountingDatabase extends MemoryUserDatabase {

        static final AtomicInteger allUsers = new AtomicInteger();
        static final AtomicInteger allGroups = new AtomicInteger();
        static final AtomicInteger single = new AtomicInteger();

        public CountingDatabase(String id) {
            super(id);
        }

        static void reset() {
            allUsers.set(0);
            allGroups.set(0);
            single.set(0);
        }

        @Override
        public Iterator<User> getUsers() {
            allUsers.incrementAndGet();
            return super.getUsers();
        }

        @Override
        public Iterator<org.apache.catalina.Group> getGroups() {
            allGroups.incrementAndGet();
            return super.getGroups();
        }

        @Override
        public User findUser(String username) {
            single.incrementAndGet();
            return super.findUser(username);
        }

        @Override
        public org.apache.catalina.Group findGroup(String groupname) {
            single.incrementAndGet();
            return super.findGroup(groupname);
        }
    }


    public static class CountingDatabaseFactory implements ObjectFactory {

        @Override
        public Object getObjectInstance(Object obj, Name name, javax.naming.Context nameCtx,
                Hashtable<?,?> environment) throws Exception {
            CountingDatabase database = new CountingDatabase(name.toString());
            database.setPathname(String.valueOf(((Reference) obj).get("pathname").getContent()));
            database.open();
            return database;
        }
    }


    /**
     * A resource factory that leaves a mark when it is asked for its object.
     */
    public static class MarkingFactory implements ObjectFactory {

        static final String MADE = "manager2.test.resource.made";

        @Override
        public Object getObjectInstance(Object obj, Name name, javax.naming.Context nameCtx,
                Hashtable<?,?> environment) {
            System.setProperty("manager2.test.resource.made", "true");
            return "made";
        }
    }
}
