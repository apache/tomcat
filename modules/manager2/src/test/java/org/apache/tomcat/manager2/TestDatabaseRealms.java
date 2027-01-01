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

import java.util.List;
import java.util.Set;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.CredentialHandler;
import org.apache.catalina.Realm;
import org.apache.catalina.Server;
import org.apache.catalina.UserDatabase;
import org.apache.catalina.core.StandardContext;
import org.apache.catalina.core.StandardEngine;
import org.apache.catalina.core.StandardHost;
import org.apache.catalina.core.StandardServer;
import org.apache.catalina.core.StandardService;
import org.apache.catalina.realm.CombinedRealm;
import org.apache.catalina.realm.MessageDigestCredentialHandler;
import org.apache.catalina.realm.NestedCredentialHandler;
import org.apache.catalina.realm.NullRealm;
import org.apache.catalina.realm.UserDatabaseRealm;
import org.apache.catalina.users.DataSourceUserDatabase;
import org.apache.catalina.users.MemoryUserDatabase;

/**
 * Which realms use a user database, how they want a password, and which applications are behind them.
 */
public class TestDatabaseRealms {

    private static final String DATABASE = "UserDatabase";

    private final StandardServer server = new StandardServer();
    private final StandardEngine engine = new StandardEngine();
    private final StandardHost host = new StandardHost();


    public TestDatabaseRealms() {
        StandardService service = new StandardService();
        service.setName("Catalina");
        engine.setName("Catalina");
        host.setName("localhost");
        service.setContainer(engine);
        server.addService(service);
        engine.addChild(host);
        engine.setRealm(new NullRealm());
    }


    private static UserDatabaseRealm realm(String database, CredentialHandler handler) {
        UserDatabaseRealm realm = new UserDatabaseRealm();
        realm.setResourceName(database);
        realm.setCredentialHandler(handler);
        return realm;
    }


    private static MessageDigestCredentialHandler digest(String algorithm) throws Exception {
        MessageDigestCredentialHandler handler = new MessageDigestCredentialHandler();
        if (algorithm != null) {
            handler.setAlgorithm(algorithm);
        }
        return handler;
    }


    private Context application(String path, Realm realm, String... roles) {
        StandardContext application = new StandardContext();
        application.setPath(path);
        application.setName(path);
        if (realm != null) {
            application.setRealm(realm);
        }
        for (String role : roles) {
            application.addSecurityRole(role);
        }
        host.addChild(application);
        return application;
    }


    private DatabaseRealms find(Server where) {
        return new DatabaseRealms(where, DATABASE);
    }


    private static MemoryUserDatabase file(String pathname, boolean watched) {
        MemoryUserDatabase database = new MemoryUserDatabase(DATABASE);
        database.setPathname(pathname);
        database.setWatchSource(watched);
        return database;
    }


    private static DataSourceUserDatabase tables(String dataSource, String users) {
        DataSourceUserDatabase database = new DataSourceUserDatabase(null, DATABASE);
        database.setDataSourceName(dataSource);
        database.setUserTable(users);
        return database;
    }


    private boolean isOutdated(String resource, UserDatabase used, UserDatabase current) {
        engine.setRealm(new UserDatabaseRealm() {
            {
                setResourceName(resource);
                database = used;
            }
        });
        return find(server).isSignInOutdated(current);
    }


    /*
     * A realm that has found its database keeps it when the resource is changed. That matters when the two do not have
     * the same accounts for longer than some seconds.
     */
    @Test
    public void testSignInWithTheAccountsFromBefore() {
        MemoryUserDatabase current = file("conf/users.xml", true);
        Assert.assertFalse("the same", isOutdated(DATABASE, current, current));
        Assert.assertFalse("follows the file", isOutdated(DATABASE, file("conf/users.xml", true), current));
        Assert.assertTrue("does not look at the file", isOutdated(DATABASE, file("conf/users.xml", false), current));
        Assert.assertTrue("another file", isOutdated(DATABASE, file("conf/old.xml", true), current));
        Assert.assertTrue("another kind", isOutdated(DATABASE, tables("jdbc/users", "users"), current));

        DataSourceUserDatabase tables = tables("jdbc/users", "users");
        Assert.assertFalse("the same tables", isOutdated(DATABASE, tables("jdbc/users", "users"), tables));
        Assert.assertTrue("another data source", isOutdated(DATABASE, tables("jdbc/old", "users"), tables));
        Assert.assertTrue("another table", isOutdated(DATABASE, tables("jdbc/users", "people"), tables));

        Assert.assertFalse("nobody has signed in", isOutdated(DATABASE, null, current));
        Assert.assertFalse("another resource", isOutdated("AppUsers", file("conf/old.xml", true), current));
    }


    /*
     * Without a realm that uses it there is nobody to ask how a password is to look like: it is kept as it is.
     */
    @Test
    public void testDatabaseThatNoRealmUses() throws Exception {
        // One of another database, and one of a resource of the application that has the same name
        application("/other", realm("AppUsers", digest("SHA-256")), "other");
        UserDatabaseRealm local = realm(DATABASE, digest("SHA-256"));
        local.setLocalJndiResource(true);
        application("/local", local, "local");

        DatabaseRealms realms = find(server);
        Assert.assertFalse(realms.signsIn((Context) host.findChild("/other")));
        Assert.assertFalse(realms.signsIn((Context) host.findChild("/local")));
        Assert.assertEquals("secret", realms.toStore("secret"));
        Assert.assertTrue(realms.keepsReadablePasswords());
        Assert.assertEquals(Set.of(), realms.getRoles());
        Assert.assertEquals(List.of(), realms.getApplications("other"));
    }


    /*
     * A realm is found wherever it is set: on the engine, a host or an application, and inside others. An application
     * without one of its own is behind the realm of its host or engine.
     */
    @Test
    public void testRealmIsFoundWhereverItIs() throws Exception {
        CombinedRealm inner = new CombinedRealm();
        inner.addRealm(new NullRealm());
        inner.addRealm(realm(DATABASE, digest("SHA-256")));
        CombinedRealm outer = new CombinedRealm();
        outer.addRealm(inner);

        application("/a", null, "reader", "writer");
        application("/b", new NullRealm(), "stranger");
        for (int at = 0; at < 3; at++) {
            engine.setRealm(at == 0 ? outer : new NullRealm());
            host.setRealm(at == 1 ? outer : null);
            Context own = (Context) host.findChild("/a");
            own.setRealm(at == 2 ? outer : null);
            DatabaseRealms realms = find(server);
            Assert.assertTrue(realms.signsIn(own));
            Assert.assertFalse(realms.signsIn((Context) host.findChild("/b")));
            Assert.assertNotEquals("secret", realms.toStore("secret"));
            Assert.assertFalse(realms.keepsReadablePasswords());
            Assert.assertEquals(Set.of("reader", "writer"), realms.getRoles());
            Assert.assertEquals("/a", realms.getApplications("reader").getFirst().get("path"));
            Assert.assertEquals(1, realms.getApplications("reader").size());
        }
    }


    /*
     * The handler that a realm has without any configuration compares the password itself. What it makes of a password
     * has a salt in front, which it does not accept: saved like that, nobody could sign in on a server that is set up
     * the usual way.
     */
    @Test
    public void testPasswordIsKeptWhereItIsComparedAsItIs() throws Exception {
        for (String password : new String[] { "secret", "a$1$b", "00$1$zz", "two words" }) {
            engine.setRealm(realm(DATABASE, digest(null)));
            Assert.assertEquals(password, find(server).toStore(password));
            Assert.assertTrue(find(server).keepsReadablePasswords());
            // Next to a realm that takes such a password for a salt and a hash
            host.setRealm(realm(DATABASE, digest("SHA-256")));
            Assert.assertEquals(password, find(server).toStore(password));
            host.setRealm(null);
        }
    }


    /*
     * A realm that takes several kinds of text makes the first kind of them.
     */
    @Test
    public void testFirstOfSeveralHandlersMakesTheText() throws Exception {
        NestedCredentialHandler nested = new NestedCredentialHandler();
        nested.addCredentialHandler(digest("SHA-256"));
        nested.addCredentialHandler(digest(null));
        engine.setRealm(realm(DATABASE, nested));
        Assert.assertTrue(digest("SHA-256").matches("secret", find(server).toStore("secret")));
        Assert.assertFalse(find(server).keepsReadablePasswords());

        NestedCredentialHandler turned = new NestedCredentialHandler();
        turned.addCredentialHandler(digest(null));
        turned.addCredentialHandler(digest("SHA-256"));
        engine.setRealm(realm(DATABASE, turned));
        Assert.assertEquals("secret", find(server).toStore("secret"));
        Assert.assertTrue(find(server).keepsReadablePasswords());

        // One without any accepts nothing. The text is kept, there is no other
        engine.setRealm(realm(DATABASE, new NestedCredentialHandler()));
        Assert.assertEquals("secret", find(server).toStore("secret"));
        Assert.assertTrue(find(server).keepsReadablePasswords());
    }


    /*
     * Two realms for the same database: the text that both take, whichever of them makes it.
     */
    @Test
    public void testTextIsTheOneThatAllRealmsTake() throws Exception {
        NestedCredentialHandler both = new NestedCredentialHandler();
        both.addCredentialHandler(digest("SHA-512"));
        both.addCredentialHandler(digest("SHA-256"));
        engine.setRealm(realm(DATABASE, both));
        host.setRealm(realm(DATABASE, digest("SHA-256")));
        Assert.assertTrue(digest("SHA-256").matches("secret", find(server).toStore("secret")));

        // When there is none, the first one gets what it takes
        engine.setRealm(realm(DATABASE, digest("SHA-512")));
        Assert.assertTrue(digest("SHA-512").matches("secret", find(server).toStore("secret")));
    }
}
