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
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Role;
import org.apache.catalina.User;
import org.apache.catalina.startup.SimpleHttpClient;
import org.apache.catalina.users.MemoryUserDatabase;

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
        request(client, "POST", MANAGER2 + "/api/users/alice/password", token, "{\"password\":\"newsecret\"}", 200);
        Assert.assertTrue(readFile(xmlFile).contains("password=\"newsecret\""));

        // The roles of a user can be replaced.
        request(client, "POST", MANAGER2 + "/api/users/alice/roles", token, "{\"roles\":[\"ops\"]}", 200);
        request(client, "GET", MANAGER2 + "/api/users", null, null, 200);
        Assert.assertTrue(client.getResponseBody()
                .contains("\"username\":\"alice\",\"fullName\":\"Alice\",\"hasPassword\":true,\"roles\":[\"ops\"]"));

        // Groups can be created, their members and roles set, and removed.
        request(client, "POST", MANAGER2 + "/api/groups", token,
                "{\"groupname\":\"staff\",\"description\":\"The staff\",\"roles\":[\"ops\"]}", 200);
        request(client, "POST", MANAGER2 + "/api/groups/staff/members", token, "{\"members\":[\"alice\",\"manager1\"]}",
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
        request(client, "POST", MANAGER2 + "/api/groups/staff/members", token, "{\"members\":[\"nobody\"]}", 400);
        Assert.assertTrue(client.getResponseBody().contains("UNKNOWN_GROUP_MEMBER"));

        // The group roles can be replaced.
        request(client, "POST", MANAGER2 + "/api/groups/staff/roles", token, "{\"roles\":[\"manager-status\"]}", 200);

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
        request(client, "POST", MANAGER2 + "/api/users/alice/roles", token, "{\"roles\":[\"ops\",\"audit\"]}", 200);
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
            request(client, "POST", MANAGER2 + "/api/users/alice/password", token, "{\"password\":" + text + "}", 400);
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
        request(client, "POST", MANAGER2 + "/api/users/alice/password", token, "{\"password\":" + json + "}", 200);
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

        // The own list of roles: without the role, emptied, left out of the request, or with the role misspelt.
        for (String body : new String[] { "{\"roles\":[\"ops\"]}", "{\"roles\":[]}", "{}",
                "{\"roles\":[\"manger-gui\",\"ops\"]}" }) {
            request(client, "POST", MANAGER2 + "/api/users/manager1/roles", token, body, 400);
            Assert.assertTrue(body + " -> " + client.getResponseBody(),
                    client.getResponseBody().contains("\"error\":\"SELF_LOCKOUT\""));
        }
        // Nothing was changed, in memory or in the file. The misspelt role was not created on the way.
        Assert.assertEquals(List.of("manager-gui"), rolesOf(db.findUser("manager1")));
        Assert.assertNull(db.findRole("manger-gui"));
        Assert.assertNull(db.findRole("ops"));
        Assert.assertEquals(stored, readFile(xmlFile));

        // A list that keeps the role is taken, and so is any list for another user.
        request(client, "POST", MANAGER2 + "/api/users/manager1/roles", token, "{\"roles\":[\"manager-gui\",\"ops\"]}",
                200);
        request(client, "POST", MANAGER2 + "/api/users/bob/roles", token, "{\"roles\":[]}", 200);
        Assert.assertEquals(List.of(), rolesOf(db.findUser("bob")));

        // Through a group: the role now comes from the group only.
        request(client, "POST", MANAGER2 + "/api/groups", token,
                "{\"groupname\":\"admins\",\"roles\":[\"manager-gui\"]}", 200);
        request(client, "POST", MANAGER2 + "/api/groups/admins/members", token, "{\"members\":[\"manager1\",\"bob\"]}",
                200);
        request(client, "POST", MANAGER2 + "/api/users/manager1/roles", token, "{\"roles\":[\"ops\"]}", 200);
        Assert.assertEquals(List.of("ops"), rolesOf(db.findUser("manager1")));

        // The roles of the group, its members, and the group itself.
        request(client, "POST", MANAGER2 + "/api/groups/admins/roles", token, "{\"roles\":[\"ops\"]}", 400);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"SELF_LOCKOUT\""));
        request(client, "POST", MANAGER2 + "/api/groups/admins/members", token, "{\"members\":[\"bob\"]}", 400);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"SELF_LOCKOUT\""));
        request(client, "DELETE", MANAGER2 + "/api/groups/admins", token, null, 400);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"SELF_LOCKOUT\""));
        Assert.assertNotNull(db.findGroup("admins"));
        Assert.assertEquals(List.of("manager-gui"), rolesOf(db.findGroup("admins").getRoles()));
        Assert.assertTrue(db.findUser("manager1").isInGroup(db.findGroup("admins")));

        // What does not cost the access is taken: another role for the group, another member leaving.
        request(client, "POST", MANAGER2 + "/api/groups/admins/roles", token,
                "{\"roles\":[\"manager-gui\",\"audit\"]}", 200);
        request(client, "POST", MANAGER2 + "/api/groups/admins/members", token, "{\"members\":[\"manager1\"]}", 200);

        // With the role held directly again, the group can go.
        request(client, "POST", MANAGER2 + "/api/users/manager1/roles", token, "{\"roles\":[\"manager-gui\"]}", 200);
        request(client, "DELETE", MANAGER2 + "/api/groups/admins", token, null, 200);
        Assert.assertNull(db.findGroup("admins"));

        // The administrator is still let in.
        request(client, "GET", MANAGER2 + "/api/users", null, null, 200);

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
                { "POST", "/api/users/alice/password", "{\"password\":\"changed\"}" },
                { "POST", "/api/users/alice/roles", "{\"roles\":[\"audit\"]}" },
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
}
