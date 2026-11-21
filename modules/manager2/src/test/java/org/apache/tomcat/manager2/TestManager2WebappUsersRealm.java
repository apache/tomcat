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

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.realm.UserDatabaseRealm;
import org.apache.catalina.startup.SimpleHttpClient;
import org.apache.catalina.users.MemoryUserDatabase;

/**
 * The Users page with a sign-in that comes from the user database it edits, as on a server that is set up the usual
 * way: the realm of the engine asks that database. In the other tests of the Users page the session is signed in by
 * the realm of the test server, and the database that is edited merely has a user of the same name, so that what a
 * change does to the people who are signed in cannot show there.
 */
public class TestManager2WebappUsersRealm extends Manager2WebappTestBase {

    private MemoryUserDatabase database;


    private void setupWithRealm() throws Exception {
        setup(false, true);
        File xmlFile = new File(getTemporaryDirectory(), "tomcat-users-realm.xml");
        writeUserDatabaseXml(xmlFile, "  <role rolename=\"manager-gui\"/>\n" + "  <role rolename=\"manager-status\"/>\n" +
                "  <user username=\"admin1\" password=\"secret\" roles=\"manager-gui\"/>\n" +
                "  <user username=\"admin2\" password=\"secret\" roles=\"manager-gui\"/>\n");
        database = addUserDatabase("Users", xmlFile, false);
        UserDatabaseRealm realm = new UserDatabaseRealm();
        realm.setResourceName("Users");
        getTomcatInstance().getEngine().setRealm(realm);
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
        request(admin, "POST", MANAGER2 + "/api/users/admin1/roles", token, "{\"roles\":[]}", 400);
        Assert.assertTrue(admin.getResponseBody(), admin.getResponseBody().contains("\"error\":\"SELF_LOCKOUT\""));
        Assert.assertNotNull(database.findUser("admin1"));
        // Still let in
        request(admin, "GET", MANAGER2 + "/api/users", null, null, 200);

        admin.disconnect();
    }


    /*
     * What is taken from somebody who is signed in is gone at his next request, not at his next sign-in: the realm
     * asks the database for the roles of a user every time. The session itself stays, with nothing it may do.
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
        request(admin, "POST", MANAGER2 + "/api/users/admin2/roles", token, "{\"roles\":[\"manager-status\"]}", 200);
        request(other, "GET", MANAGER2 + "/api/users", null, null, 403);
        request(other, "GET", MANAGER2 + "/api/status", null, null, 200);

        // The account
        request(admin, "DELETE", MANAGER2 + "/api/users/admin2", token, null, 200);
        request(other, "GET", MANAGER2 + "/api/status", null, null, 403);

        other.disconnect();
        admin.disconnect();
    }
}
