/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.tomcat.manager2;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

import org.apache.catalina.Container;
import org.apache.catalina.Context;
import org.apache.catalina.CredentialHandler;
import org.apache.catalina.Engine;
import org.apache.catalina.Host;
import org.apache.catalina.Realm;
import org.apache.catalina.Server;
import org.apache.catalina.Service;
import org.apache.catalina.UserDatabase;
import org.apache.catalina.realm.CombinedRealm;
import org.apache.catalina.realm.MessageDigestCredentialHandler;
import org.apache.catalina.realm.NestedCredentialHandler;
import org.apache.catalina.realm.UserDatabaseRealm;
import org.apache.catalina.users.DataSourceUserDatabase;
import org.apache.catalina.users.MemoryUserDatabase;


/**
 * The realms that sign users in from a user database of the server, as they are when this is made. The database only
 * keeps text. What a password has to look like in it, and which roles are of any use, is known by the realms and by
 * the applications behind them.
 */
final class DatabaseRealms {

    private final String database;

    private final List<UserDatabaseRealm> realms = new ArrayList<>();

    private final List<CredentialHandler> handlers = new ArrayList<>();

    /** The applications that ask for a role, by the name of the role. */
    private final Map<String, List<Map<String, Object>>> applications = new TreeMap<>();


    /**
     * Look for the realms.
     *
     * @param server   the server
     * @param database the name of the database in the global naming resources of the server
     */
    DatabaseRealms(Server server, String database) {
        this.database = database;
        for (Service service : server.findServices()) {
            Engine engine = service.getContainer();
            if (engine == null) {
                continue;
            }
            uses(engine.getRealm());
            for (Container host : engine.findChildren()) {
                uses(host.getRealm());
                for (Context application : StatusSnapshot.applications((Host) host)) {
                    if (uses(application.getRealm())) {
                        for (String role : application.findSecurityRoles()) {
                            applications.computeIfAbsent(role, name -> new ArrayList<>())
                                    .add(StatusSnapshot.nameOf((Host) host, application));
                        }
                    }
                }
            }
        }
    }


    private boolean uses(Realm realm) {
        if (realm instanceof CombinedRealm combined) {
            boolean found = false;
            for (Realm nested : combined.getNestedRealms()) {
                found |= uses(nested);
            }
            return found;
        }
        // One with a local resource looks for the name in the web application and not in the server.
        if (realm instanceof UserDatabaseRealm users && !users.getLocalJndiResource() &&
                database.equals(users.getResourceName())) {
            if (!realms.contains(users)) {
                realms.add(users);
            }
            CredentialHandler handler = users.getCredentialHandler();
            if (handler != null && !handlers.contains(handler)) {
                handlers.add(handler);
            }
            return true;
        }
        return false;
    }


    /**
     * Whether the users of an application are signed in from the database.
     *
     * @param application the application
     *
     * @return {@code false} if a user of the database is nobody there, or somebody else of the same name
     */
    boolean signsIn(Context application) {
        return uses(application.getRealm());
    }


    /**
     * Whether people sign in with other accounts than those of the database. A realm keeps the database that it has
     * found at its start. A change to the resource makes a new one, which the realm only finds after a restart.
     *
     * @param current the database that the resource stands for now
     *
     * @return {@code false} if the realms use this database, or follow it
     */
    boolean isSignInOutdated(UserDatabase current) {
        for (UserDatabaseRealm realm : realms) {
            UserDatabase used = databaseOf(realm);
            if (used != null && used != current && !follows(used, current)) {
                return true;
            }
        }
        return false;
    }


    /**
     * The database that a realm has found. There is no method to ask for it.
     */
    private static UserDatabase databaseOf(UserDatabaseRealm realm) {
        try {
            Field database = UserDatabaseRealm.class.getDeclaredField("database");
            database.setAccessible(true);
            return (UserDatabase) database.get(realm);
        } catch (ReflectiveOperationException | RuntimeException e) {
            // A Tomcat that has no such field: nothing can be said about its realms.
            return null;
        }
    }


    /**
     * Whether what is changed in one database is soon found in the other one as well: both have the same file, and the
     * one that is used looks for changes of it every few seconds, or both read the same tables.
     */
    private static boolean follows(UserDatabase used, UserDatabase current) {
        if (used instanceof MemoryUserDatabase file && current instanceof MemoryUserDatabase other) {
            return file.getWatchSource() && Objects.equals(file.getPathname(), other.getPathname());
        }
        if (used instanceof DataSourceUserDatabase && current instanceof DataSourceUserDatabase) {
            try {
                // The name of the data source, and those of the tables and the columns
                for (Method method : DataSourceUserDatabase.class.getMethods()) {
                    if (method.getName().startsWith("get") && method.getReturnType() == String.class &&
                            method.getParameterCount() == 0 &&
                            !Objects.equals(method.invoke(used), method.invoke(current))) {
                        return false;
                    }
                }
                return true;
            } catch (ReflectiveOperationException e) {
                return false;
            }
        }
        return false;
    }


    /**
     * What to keep in the database for a password. A realm that compares hashes does not accept the password itself:
     * kept as it was typed, nobody could sign in with it, and it could be read next to the hashes of the others.
     *
     * @param password the password as it is typed to sign in
     *
     * @return the text that the realms accept for it; when they do not agree, the text for the first of them
     */
    String toStore(String password) {
        String first = null;
        for (CredentialHandler handler : handlers) {
            CredentialHandler maker = maker(handler);
            String stored = comparesPasswords(maker) ? password : maker.mutate(password);
            if (stored != null && handlers.stream().allMatch(other -> accepts(other, password, stored))) {
                return stored;
            }
            first = first == null ? stored : first;
        }
        return first == null ? password : first;
    }


    /**
     * Whether a new password can be read in the database: it is kept as it was typed.
     *
     * @return {@code false} if the realms compare hashes
     */
    boolean keepsReadablePasswords() {
        return handlers.isEmpty() || comparesPasswords(maker(handlers.getFirst()));
    }


    /** The one that makes the text for a password: of several, the first. */
    private static CredentialHandler maker(CredentialHandler handler) {
        CredentialHandler maker = handler;
        while (maker instanceof NestedCredentialHandler nested && nested.getCredentialHandlers().length > 0) {
            maker = nested.getCredentialHandlers()[0];
        }
        return maker;
    }


    /**
     * Whether a handler compares the passwords themselves, as the one that a realm has without any configuration. It
     * is not asked to make the text: it puts a salt in front of the password, and then does not accept that.
     */
    private static boolean comparesPasswords(CredentialHandler maker) {
        return maker instanceof MessageDigestCredentialHandler digest && digest.getAlgorithm() == null ||
                maker instanceof NestedCredentialHandler;
    }


    private static boolean accepts(CredentialHandler handler, String password, String stored) {
        try {
            return handler.matches(password, stored);
        } catch (IllegalArgumentException e) {
            // A password with two dollar signs in it is taken for a salt and a hash, which it is not
            return false;
        }
    }


    /**
     * The roles that the applications ask for.
     *
     * @return the names, in order
     */
    Set<String> getRoles() {
        return applications.keySet();
    }


    /**
     * The applications that ask for a role.
     *
     * @param role the name of the role
     *
     * @return what tells the applications apart (see {@link StatusSnapshot#nameOf})
     */
    List<Map<String, Object>> getApplications(String role) {
        return applications.getOrDefault(role, List.of());
    }
}
