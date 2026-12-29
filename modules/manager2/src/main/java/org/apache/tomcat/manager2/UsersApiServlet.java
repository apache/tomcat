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
import java.io.IOException;
import java.io.Serial;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.Principal;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import javax.naming.NamingException;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.apache.catalina.Container;
import org.apache.catalina.ContainerServlet;
import org.apache.catalina.Context;
import org.apache.catalina.Engine;
import org.apache.catalina.Globals;
import org.apache.catalina.Group;
import org.apache.catalina.Role;
import org.apache.catalina.Server;
import org.apache.catalina.Service;
import org.apache.catalina.Session;
import org.apache.catalina.User;
import org.apache.catalina.UserDatabase;
import org.apache.catalina.Wrapper;
import org.apache.catalina.users.DataSourceUserDatabase;
import org.apache.catalina.users.MemoryUserDatabase;
import org.apache.tomcat.util.descriptor.web.ContextResource;


/**
 * The Manager2 users API. Manages the users, groups and roles of the {@link UserDatabase} JNDI resources configured for
 * this server (the default {@code server.xml} configures the file based {@code MemoryUserDatabase} that backs
 * {@code conf/tomcat-users.xml}).
 * <p>
 * User databases are discovered through the server's global JNDI naming context: every binding whose type is
 * {@code org.apache.catalina.UserDatabase} is resolved and listed (other bindings are left untouched). When several
 * databases are configured, the {@code name} JSON body field or query parameter selects the one to operate on.
 * <p>
 * A password is stored the way the realms that use the database compare it (see {@link DatabaseRealms}): as a hash when
 * they compare hashes, and as it is otherwise. Passwords are never returned by this API.
 * <p>
 * Like the rest of the API that is not part of the read-only status endpoints, this API requires the
 * {@code manager-gui} role.
 */
public class UsersApiServlet extends HttpServlet implements ContainerServlet {


    @Serial
    private static final long serialVersionUID = 1L;


    /**
     * The JNDI type of the user database resources.
     */
    private static final String UDB_TYPE = UserDatabase.class.getName();


    private transient Wrapper wrapper = null;

    private transient Server server = null;


    // ------------------------------------------------ ContainerServlet API


    @Override
    public Wrapper getWrapper() {
        return wrapper;
    }


    @Override
    public void setWrapper(Wrapper wrapper) {
        this.wrapper = wrapper;
        if (wrapper == null) {
            server = null;
        } else {
            server = null;
            Context context = (Context) wrapper.getParent();
            Container host = context.getParent();
            if (host != null) {
                Container engine = host.getParent();
                if (engine instanceof Engine engineContainer) {
                    Service service = engineContainer.getService();
                    if (service != null) {
                        server = service.getServer();
                    }
                }
            }
        }
    }


    // ------------------------------------------------------------ Request API


    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {

        String path = fullPath(request);

        try {
            if ("/api/users".equals(path)) {
                list(request, response, request.getParameter("name"));
            } else {
                Api.notFound(response);
            }
        } catch (Exception e) {
            log(Strings.sm().getString("manager2.error.users"), e);
            throw new ServletException(e);
        }
    }


    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {

        String path = fullPath(request);
        String[] tail = tail(path);

        try {
            if ("/api/users".equals(path)) {
                createUser(request, response);
            } else if (path.startsWith("/api/users/") && tail.length == 1) {
                changeUser(request, response, tail[0]);
            } else if ("/api/groups".equals(path)) {
                createGroup(request, response);
            } else if (path.startsWith("/api/groups/") && tail.length == 1) {
                changeGroup(request, response, tail[0]);
            } else if ("/api/roles".equals(path)) {
                createRole(request, response);
            } else if (path.startsWith("/api/roles/") && tail.length == 1) {
                changeRole(request, response, tail[0]);
            } else {
                Api.notFound(response);
            }
        } catch (IllegalArgumentException e) {
            // A body that is not JSON, or does not have the shape that is asked for: the fault of the request.
            Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "INVALID_JSON", e.getMessage());
        } catch (Exception e) {
            log(Strings.sm().getString("manager2.error.users"), e);
            throw new ServletException(e);
        }
    }


    @Override
    protected void doDelete(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {

        String path = fullPath(request);
        String[] tail = tail(path);

        try {
            if (path.startsWith("/api/users/") && tail.length == 1) {
                removeUser(request, response, tail[0]);
            } else if (path.startsWith("/api/groups/") && tail.length == 1) {
                removeGroup(request, response, tail[0]);
            } else if (path.startsWith("/api/roles/") && tail.length == 1) {
                removeRole(request, response, tail[0]);
            } else {
                Api.notFound(response);
            }
        } catch (IllegalArgumentException e) {
            // A body that is not JSON, or does not have the shape that is asked for: the fault of the request.
            Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "INVALID_JSON", e.getMessage());
        } catch (Exception e) {
            log(Strings.sm().getString("manager2.error.users"), e);
            throw new ServletException(e);
        }
    }


    // ---------------------------------------------------------------- List


    private void list(HttpServletRequest request, HttpServletResponse response, String selected) throws IOException {

        List<Map.Entry<String, UserDatabase>> found = discover();
        if (found.isEmpty()) {
            Api.error(response, HttpServletResponse.SC_NOT_FOUND, "USER_DATABASE_MISSING",
                    Strings.sm().getString("manager2.userDatabaseMissing"));
            return;
        }

        Map.Entry<String, UserDatabase> dbEntry = select(selected, found, response);
        if (dbEntry == null) {
            return;
        }
        UserDatabase db = dbEntry.getValue();

        // Read first: whether a database can be reached is only known once it has been asked.
        // The users and the groups are read once each, and both lists are made from that. Every group was asked
        // for its users, which makes a database go through all of its users again for each group, and every user
        // and every group of the lists was then looked up once more, one at a time: behind a data source each of
        // those is a round of statements.
        List<User> allUsers = collect(db.getUsers());
        List<Group> allGroups = collect(db.getGroups());
        DatabaseRealms realms = new DatabaseRealms(server, dbEntry.getKey());
        List<Map<String, Object>> users = listUsers(request, allUsers, allGroups);
        List<Map<String, Object>> groups = listGroups(allUsers, allGroups);
        List<Map<String, Object>> roles = listRoles(db, realms);

        List<Map<String, Object>> databases = new ArrayList<>();
        for (Map.Entry<String, UserDatabase> entry : found) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", entry.getKey());
            item.put("id", entry.getValue().getId());
            item.put("type", entry.getValue().getClass().getSimpleName());
            item.put("readonly", readonly(entry.getValue()));
            item.put("available", entry.getValue().isAvailable());
            item.put("writable", writable(entry.getValue()));
            item.put("file", entry.getValue() instanceof MemoryUserDatabase memory ? memory.getPathname() : null);
            databases.add(item);
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("databases", databases);
        payload.put("name", dbEntry.getKey());
        payload.put("readonly", readonly(db));
        payload.put("available", db.isAvailable());
        payload.put("writable", writable(db));
        boolean empty = users.isEmpty() && groups.isEmpty() && roles.isEmpty();
        payload.put("loaded", Boolean.valueOf(!empty || !lostItsFile(db)));
        payload.put("signInOutdated", Boolean.valueOf(realms.isSignInOutdated(db)));
        payload.put("users", users);
        payload.put("groups", groups);
        payload.put("roles", roles);
        payload.put("otherRoles", listOtherRoles(roles, realms));
        payload.put("readablePasswords", Boolean.valueOf(realms.keepsReadablePasswords()));
        Api.json(response, payload);
    }


    private List<Map<String, Object>> listUsers(HttpServletRequest request, List<User> allUsers,
            List<Group> allGroups) {
        Map<String, Group> groupOfName = new HashMap<>();
        for (Group group : allGroups) {
            groupOfName.put(group.getGroupname(), group);
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (User user : allUsers) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("username", user.getUsername());
            item.put("fullName", user.getFullName());
            item.put("hasPassword", user.getPassword() != null);
            item.put("self", Boolean.valueOf(isCaller(request, user.getUsername())));
            List<String> roles = collectNames(user.getRoles(), Role::getRolename);
            List<String> groups = collectNames(user.getGroups(), Group::getGroupname);
            item.put("roles", roles);
            item.put("groups", groups);
            Set<String> effective = new LinkedHashSet<>(roles);
            for (String groupname : groups) {
                // A group that the database has: a name that it does not know gives no role
                Group group = groupOfName.get(groupname);
                if (group != null) {
                    effective.addAll(collectNames(group.getRoles(), Role::getRolename));
                }
            }
            item.put("effectiveRoles", new ArrayList<>(effective));
            result.add(item);
        }
        result.sort((a, b) -> String.valueOf(a.get("username")).compareTo(String.valueOf(b.get("username"))));
        return result;
    }


    private List<Map<String, Object>> listGroups(List<User> allUsers, List<Group> allGroups) {
        // Who is in which group, from the users of the database: a member is a user that it has.
        Map<String, List<String>> membersOf = new HashMap<>();
        for (User user : allUsers) {
            for (String groupname : collectNames(user.getGroups(), Group::getGroupname)) {
                membersOf.computeIfAbsent(groupname, name -> new ArrayList<>()).add(user.getUsername());
            }
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (Group group : allGroups) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("groupname", group.getGroupname());
            item.put("description", group.getDescription());
            item.put("roles", collectNames(group.getRoles(), Role::getRolename));
            List<String> members = membersOf.getOrDefault(group.getGroupname(), new ArrayList<>());
            members.sort(String::compareTo);
            item.put("members", members);
            result.add(item);
        }
        result.sort((a, b) -> String.valueOf(a.get("groupname")).compareTo(String.valueOf(b.get("groupname"))));
        return result;
    }


    private List<Map<String, Object>> listRoles(UserDatabase db, DatabaseRealms realms) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Role role : collect(db.getRoles())) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("rolename", role.getRolename());
            item.put("description", role.getDescription());
            item.put("applications", realms.getApplications(role.getRolename()));
            result.add(item);
        }
        result.sort((a, b) -> String.valueOf(a.get("rolename")).compareTo(String.valueOf(b.get("rolename"))));
        return result;
    }


    /**
     * The roles that applications ask for and the database does not have. A new server has none, and the names that
     * are of any use could only be found in the documentation. A name that this API would not create is left out.
     */
    private List<Map<String, Object>> listOtherRoles(List<Map<String, Object>> roles, DatabaseRealms realms) {
        Set<String> names = new LinkedHashSet<>(realms.getRoles());
        roles.forEach(role -> names.remove(role.get("rolename")));
        names.removeIf(name -> !validName(name));
        List<Map<String, Object>> result = new ArrayList<>();
        for (String name : names) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("rolename", name);
            item.put("applications", realms.getApplications(name));
            result.add(item);
        }
        return result;
    }


    // ------------------------------------------------------------- Mutations


    private void createUser(HttpServletRequest request, HttpServletResponse response) throws IOException {

        Map<String, Object> body = Api.readJson(request);
        String username = asString(body.get("username"));
        Audit.detail("user", username);
        if (!isName(response, username, "username", "manager2.usernameMissing") ||
                !isPassword(response, body.get("password")) || !isFullName(response, body)) {
            return;
        }
        List<String> roles = asStringList(body.get("roles"));
        List<String> groups = asStringList(body.get("groups"));
        Audit.detail("roles", roles);
        Audit.detail("groups", body.get("groups"));

        Map.Entry<String, UserDatabase> selected = selected(request, body, response);
        if (selected == null) {
            return;
        }
        UserDatabase db = selected.getValue();
        if (!writableForMutation(db, response) || !validRoles(db, roles, response) ||
                !validGroups(db, groups, response)) {
            return;
        }

        String password = new DatabaseRealms(server, selected.getKey()).toStore((String) body.get("password"));
        User user = db.createUser(username, password, asText(body, "fullName"));
        if (user == null) {
            error(response, HttpServletResponse.SC_CONFLICT, "USER_EXISTS", "username",
                    Strings.sm().getString("manager2.userExists", username));
            return;
        }
        for (String role : roles) {
            user.addRole(findOrCreateRole(db, role));
        }
        for (String group : groups) {
            user.addGroup(db.findGroup(group));
        }
        save(db, response);
    }


    /**
     * Change what the request names of a user, its full name, password, roles and groups, and leave the rest. It is
     * one change: when a part of it cannot be made, none is.
     */
    private void changeUser(HttpServletRequest request, HttpServletResponse response, String username)
            throws IOException {

        Map<String, Object> body = Api.readJson(request);
        if (!saysWhatToChange(response, body, List.of("fullName", "password"), List.of("roles", "groups")) ||
                body.containsKey("password") && !isPassword(response, body.get("password")) ||
                !isFullName(response, body)) {
            return;
        }
        List<String> roles = body.containsKey("roles") ? asStringList(body.get("roles")) : null;
        List<String> groups = body.containsKey("groups") ? asStringList(body.get("groups")) : null;
        // Never the password itself, only that there is a new one
        Audit.detail("password", body.containsKey("password") ? "changed" : null);
        Audit.detail("roles", roles);
        Audit.detail("groups", groups);

        Map.Entry<String, UserDatabase> selected = selected(request, body, response);
        if (selected == null) {
            return;
        }
        UserDatabase db = selected.getValue();
        User user = db.findUser(username);
        if (user == null) {
            Api.error(response, HttpServletResponse.SC_NOT_FOUND, "USER_NOT_FOUND",
                    Strings.sm().getString("manager2.userNotFound", username));
            return;
        }
        if (!writableForMutation(db, response) || roles != null && !validRoles(db, roles, response) ||
                groups != null && !validGroups(db, groups, response)) {
            return;
        }
        if (isCaller(request, username)) {
            Set<String> after = new LinkedHashSet<>(roles != null ? roles : rolesOf(user));
            List<Group> groupsAfter =
                    groups != null ? groups.stream().map(db::findGroup).toList() : collect(user.getGroups());
            groupsAfter.forEach(group -> after.addAll(rolesOf(group)));
            if (!keepsOwnAccess(request, response, db, after, roles != null ? "roles" : "groups")) {
                return;
            }
        }

        if (body.containsKey("fullName")) {
            user.setFullName(asText(body, "fullName"));
        }
        if (body.containsKey("password")) {
            user.setPassword(new DatabaseRealms(server, selected.getKey()).toStore((String) body.get("password")));
        }
        if (roles != null) {
            user.removeRoles();
            for (String role : roles) {
                user.addRole(findOrCreateRole(db, role));
            }
        }
        if (groups != null) {
            user.removeGroups();
            for (String group : groups) {
                user.addGroup(db.findGroup(group));
            }
        }
        if (body.containsKey("password")) {
            saveAndEndSessions(request, response, selected, username);
        } else {
            save(db, response);
        }
    }


    private void removeUser(HttpServletRequest request, HttpServletResponse response, String username)
            throws IOException {

        Map.Entry<String, UserDatabase> selected = selected(request, null, response);
        if (selected == null) {
            return;
        }
        UserDatabase db = selected.getValue();
        User user = db.findUser(username);
        if (user == null) {
            Api.error(response, HttpServletResponse.SC_NOT_FOUND, "USER_NOT_FOUND",
                    Strings.sm().getString("manager2.userNotFound", username));
            return;
        }
        if (isCaller(request, username)) {
            Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "SELF_REMOVAL",
                    Strings.sm().getString("manager2.selfRemoval"));
            return;
        }
        if (!writableForMutation(db, response)) {
            return;
        }
        db.removeUser(user);
        saveAndEndSessions(request, response, selected, username);
    }


    private void createGroup(HttpServletRequest request, HttpServletResponse response) throws IOException {

        Map<String, Object> body = Api.readJson(request);
        String groupname = asString(body.get("groupname"));
        Audit.detail("group", groupname);
        if (!isName(response, groupname, "groupname", "manager2.groupnameMissing") ||
                !isDescription(response, body)) {
            return;
        }
        List<String> roles = asStringList(body.get("roles"));
        List<String> members = asStringList(body.get("members"));
        Audit.detail("roles", roles);
        Audit.detail("members", body.get("members"));

        Map.Entry<String, UserDatabase> selected = selected(request, body, response);
        if (selected == null) {
            return;
        }
        UserDatabase db = selected.getValue();
        if (!writableForMutation(db, response) || !validRoles(db, roles, response) ||
                !validMembers(db, members, response)) {
            return;
        }

        Group group = db.createGroup(groupname, asText(body, "description"));
        if (group == null) {
            error(response, HttpServletResponse.SC_CONFLICT, "GROUP_EXISTS", "groupname",
                    Strings.sm().getString("manager2.groupExists", groupname));
            return;
        }
        for (String role : roles) {
            group.addRole(findOrCreateRole(db, role));
        }
        for (String member : members) {
            db.findUser(member).addGroup(group);
        }
        save(db, response);
    }


    /**
     * Change what the request names of a group, its description, roles and members, and leave the rest.
     */
    private void changeGroup(HttpServletRequest request, HttpServletResponse response, String groupname)
            throws IOException {

        Map<String, Object> body = Api.readJson(request);
        if (!saysWhatToChange(response, body, List.of("description"), List.of("roles", "members")) ||
                !isDescription(response, body)) {
            return;
        }
        List<String> roles = body.containsKey("roles") ? asStringList(body.get("roles")) : null;
        List<String> members = body.containsKey("members") ? asStringList(body.get("members")) : null;
        Audit.detail("roles", roles);
        Audit.detail("members", members);

        Map.Entry<String, UserDatabase> selected = selected(request, body, response);
        if (selected == null) {
            return;
        }
        UserDatabase db = selected.getValue();
        Group group = db.findGroup(groupname);
        if (group == null) {
            Api.error(response, HttpServletResponse.SC_NOT_FOUND, "GROUP_NOT_FOUND",
                    Strings.sm().getString("manager2.groupNotFound", groupname));
            return;
        }
        if (!writableForMutation(db, response) || roles != null && !validRoles(db, roles, response) ||
                members != null && !validMembers(db, members, response)) {
            return;
        }
        Boolean isMember = members == null ? null : Boolean.valueOf(members.contains(callerName(request)));
        if (!keepsOwnAccess(request, response, db, ownRolesAfter(request, db, group, isMember, roles),
                Boolean.FALSE.equals(isMember) ? "members" : "roles")) {
            return;
        }

        if (body.containsKey("description")) {
            group.setDescription(asText(body, "description"));
        }
        if (roles != null) {
            group.removeRoles();
            for (String role : roles) {
                group.addRole(findOrCreateRole(db, role));
            }
        }
        if (members != null) {
            for (User user : collect(group.getUsers())) {
                if (!members.contains(user.getUsername())) {
                    user.removeGroup(group);
                }
            }
            for (String member : members) {
                db.findUser(member).addGroup(group);
            }
        }
        save(db, response);
    }


    private void removeGroup(HttpServletRequest request, HttpServletResponse response, String groupname)
            throws IOException {

        Map.Entry<String, UserDatabase> selected = selected(request, null, response);
        if (selected == null) {
            return;
        }
        UserDatabase db = selected.getValue();
        Group group = db.findGroup(groupname);
        if (group == null) {
            Api.error(response, HttpServletResponse.SC_NOT_FOUND, "GROUP_NOT_FOUND",
                    Strings.sm().getString("manager2.groupNotFound", groupname));
            return;
        }
        if (!writableForMutation(db, response) || !keepsOwnAccess(request, response, db,
                ownRolesAfter(request, db, group, Boolean.FALSE, null), null)) {
            return;
        }
        db.removeGroup(group);
        save(db, response);
    }


    private void createRole(HttpServletRequest request, HttpServletResponse response) throws IOException {

        Map<String, Object> body = Api.readJson(request);
        String rolename = asString(body.get("rolename"));
        Audit.detail("role", rolename);
        if (!isName(response, rolename, "rolename", "manager2.rolenameMissing") || !isDescription(response, body)) {
            return;
        }

        Map.Entry<String, UserDatabase> selected = selected(request, body, response);
        if (selected == null || !writableForMutation(selected.getValue(), response)) {
            return;
        }
        UserDatabase db = selected.getValue();
        Role role = db.createRole(rolename, asText(body, "description"));
        if (role == null) {
            error(response, HttpServletResponse.SC_CONFLICT, "ROLE_EXISTS", "rolename",
                    Strings.sm().getString("manager2.roleExists", rolename));
            return;
        }
        save(db, response);
    }


    private void changeRole(HttpServletRequest request, HttpServletResponse response, String rolename)
            throws IOException {

        Map<String, Object> body = Api.readJson(request);
        if (!saysWhatToChange(response, body, List.of("description"), List.of()) || !isDescription(response, body)) {
            return;
        }
        Map.Entry<String, UserDatabase> selected = selected(request, body, response);
        if (selected == null) {
            return;
        }
        UserDatabase db = selected.getValue();
        Role role = db.findRole(rolename);
        if (role == null) {
            Api.error(response, HttpServletResponse.SC_NOT_FOUND, "ROLE_NOT_FOUND",
                    Strings.sm().getString("manager2.roleNotFound", rolename));
            return;
        }
        if (!writableForMutation(db, response)) {
            return;
        }
        role.setDescription(asText(body, "description"));
        save(db, response);
    }


    private void removeRole(HttpServletRequest request, HttpServletResponse response, String rolename)
            throws IOException {

        Map.Entry<String, UserDatabase> selected = selected(request, null, response);
        if (selected == null) {
            return;
        }
        UserDatabase db = selected.getValue();
        Role role = db.findRole(rolename);
        if (role == null) {
            Api.error(response, HttpServletResponse.SC_NOT_FOUND, "ROLE_NOT_FOUND",
                    Strings.sm().getString("manager2.roleNotFound", rolename));
            return;
        }
        // Removing a role detaches it from every user and group that holds it,
        // so a manager must not be able to remove a role they hold themselves:
        // that would drop their own access at their next request (the realm
        // of a user database asks it for the roles of a user every time).
        User caller = db.findUser(callerName(request));
        if (caller != null && effectiveRoles(caller).contains(rolename)) {
            Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "SELF_ROLE_REMOVAL",
                    Strings.sm().getString("manager2.selfRoleRemoval", rolename));
            return;
        }
        if (!writableForMutation(db, response)) {
            return;
        }
        db.removeRole(role);
        save(db, response);
    }


    // ------------------------------------------------------ What a request says


    /**
     * Answer a request that cannot be done because of one of its fields, which the answer names for the page to show
     * the reason there.
     */
    private static void error(HttpServletResponse response, int status, String code, String field, String message)
            throws IOException {
        Api.error(response, status, code, message, field == null ? Map.of() : Map.of("field", field));
    }


    /**
     * Whether a request for a change says what is to be changed. A list that is named has to be there: an empty one
     * removes all, and a request without it (a misspelled name, no body) is not a request to do that, though it was
     * taken as one.
     *
     * @return {@code false} when it does not and the request has been answered
     */
    private static boolean saysWhatToChange(HttpServletResponse response, Map<String, Object> body, List<String> texts,
            List<String> lists) throws IOException {
        for (String list : lists) {
            if (body.containsKey(list) && body.get(list) == null) {
                error(response, HttpServletResponse.SC_BAD_REQUEST, "MISSING_FIELD", list,
                        Strings.sm().getString("manager2.listRequired", list));
                return false;
            }
        }
        List<String> known = new ArrayList<>(texts);
        known.addAll(lists);
        if (known.stream().noneMatch(body::containsKey)) {
            Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "MISSING_FIELD",
                    Strings.sm().getString("manager2.changeMissing", String.join(", ", known)));
            return false;
        }
        return true;
    }


    private static boolean isName(HttpServletResponse response, String name, String field, String key)
            throws IOException {
        if (validName(name)) {
            return true;
        }
        error(response, HttpServletResponse.SC_BAD_REQUEST, "INVALID_NAME", field,
                name == null ? Strings.sm().getString("manager2.nameMissing") : Strings.sm().getString(key, name));
        return false;
    }


    private static boolean isPassword(HttpServletResponse response, Object value) throws IOException {
        if (!(value instanceof String password)) {
            error(response, HttpServletResponse.SC_BAD_REQUEST, "MISSING_FIELD", "password",
                    Strings.sm().getString("manager2.passwordMissing"));
            return false;
        }
        // An account with an empty password is open to anyone who knows its name: the realm compares what is
        // typed with what is stored, and nothing with nothing is equal.
        if (password.isBlank() || !validText(password)) {
            error(response, HttpServletResponse.SC_BAD_REQUEST, "INVALID_VALUE", "password", Strings.sm()
                    .getString(password.isBlank() ? "manager2.passwordEmpty" : "manager2.passwordInvalid"));
            return false;
        }
        return true;
    }


    private static boolean isFullName(HttpServletResponse response, Map<String, Object> body) throws IOException {
        if (validText(asText(body, "fullName"))) {
            return true;
        }
        error(response, HttpServletResponse.SC_BAD_REQUEST, "INVALID_VALUE", "fullName",
                Strings.sm().getString("manager2.fullNameInvalid"));
        return false;
    }


    private static boolean isDescription(HttpServletResponse response, Map<String, Object> body) throws IOException {
        if (validText(asText(body, "description"))) {
            return true;
        }
        error(response, HttpServletResponse.SC_BAD_REQUEST, "INVALID_VALUE", "description",
                Strings.sm().getString("manager2.descriptionInvalid"));
        return false;
    }


    // -------------------------------------------------------------- Discovery


    /**
     * The user databases of this server: the resources of its global naming context that are declared as one.
     * <p>
     * They are taken from the declarations and asked for one by one. Listing what the naming context holds made every
     * resource of the server ready, a pool of database connections as well, at every request for the list of users,
     * and one resource that could not be made ready ended the listing, so that the page said that the server has no
     * user database. A database whose name has a solidus in it ({@code auth/Users}) was not found that way either.
     */
    private List<Map.Entry<String, UserDatabase>> discover() {

        List<Map.Entry<String, UserDatabase>> found = new ArrayList<>();
        if (server == null || server.getGlobalNamingResources() == null) {
            return found;
        }
        javax.naming.Context jndi = server.getGlobalNamingContext();
        if (jndi == null) {
            return found;
        }
        List<String> names = new ArrayList<>();
        for (ContextResource resource : server.getGlobalNamingResources().findResources()) {
            if (UDB_TYPE.equals(resource.getType())) {
                names.add(resource.getName());
            }
        }
        // In an order that does not change from one request to the next
        Collections.sort(names);
        for (String name : names) {
            try {
                if (jndi.lookup(name) instanceof UserDatabase udb) {
                    found.add(new AbstractMap.SimpleEntry<>(name, udb));
                }
            } catch (NamingException e) {
                log(Strings.sm().getString("manager2.userDatabaseLookup", name), e);
            }
        }
        return found;
    }


    /**
     * Select the user database to operate on. When no name is given, the single configured database is used (or the one
     * named {@code UserDatabase}, or the first one, when several are configured). Writes an error response and returns
     * {@code null} on failure.
     */
    private Map.Entry<String, UserDatabase> select(String name, List<Map.Entry<String, UserDatabase>> found,
            HttpServletResponse response) throws IOException {

        if (name == null || name.isEmpty()) {
            if (found.size() == 1) {
                return found.get(0);
            }
            for (Map.Entry<String, UserDatabase> entry : found) {
                if ("UserDatabase".equals(entry.getKey())) {
                    return entry;
                }
            }
            return found.get(0);
        }
        for (Map.Entry<String, UserDatabase> entry : found) {
            if (entry.getKey().equals(name)) {
                return entry;
            }
        }
        Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "USER_DATABASE_NOT_FOUND",
                Strings.sm().getString("manager2.userDatabaseNotFound", name));
        return null;
    }


    /**
     * The user database that a change is for, selected by the {@code name} JSON body field (POST requests) or query
     * parameter (DELETE requests). With several databases a change has to name its database: the one that is taken
     * for a request without a name is the database of the server itself, and a change that was meant for another one
     * would give its users new passwords and roles, or remove them. Writes an error response and returns
     * {@code null} on failure.
     */
    private Map.Entry<String, UserDatabase> selected(HttpServletRequest request, Map<String, Object> body,
            HttpServletResponse response) throws IOException {

        String name = null;
        if (body != null && body.get("name") instanceof String s && !s.isEmpty()) {
            name = s;
            Audit.detail("database", name);
        } else {
            String param = request.getParameter("name");
            name = (param == null || param.isEmpty()) ? null : param;
        }
        List<Map.Entry<String, UserDatabase>> found = discover();
        if (found.isEmpty()) {
            Api.error(response, HttpServletResponse.SC_NOT_FOUND, "USER_DATABASE_MISSING",
                    Strings.sm().getString("manager2.userDatabaseMissing"));
            return null;
        }
        if (name == null && found.size() > 1) {
            Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "USER_DATABASE_NAME_REQUIRED",
                    Strings.sm().getString("manager2.userDatabaseNameRequired"));
            return null;
        }
        return select(name, found, response);
    }


    /**
     * Check that the database accepts mutations: it must not be read-only, it must be reachable, and (for the file
     * based database) its storage location must be writable. Writes an error response and returns {@code false} on
     * failure.
     */
    private boolean writableForMutation(UserDatabase db, HttpServletResponse response) throws IOException {

        if (readonly(db)) {
            Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "USER_DATABASE_READONLY",
                    Strings.sm().getString("manager2.userDatabaseReadonly", db.getId()));
            return false;
        }
        if (!db.isAvailable()) {
            Api.error(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "USER_DATABASE_UNAVAILABLE",
                    Strings.sm().getString("manager2.userDatabaseUnavailable", db.getId()));
            return false;
        }
        if (lostItsFile(db)) {
            Api.error(response, HttpServletResponse.SC_CONFLICT, "USER_DATABASE_NOT_LOADED",
                    Strings.sm().getString("manager2.userDatabaseNotLoaded", db.getId()));
            return false;
        }
        if (!writable(db)) {
            Api.error(response, HttpServletResponse.SC_BAD_REQUEST, "USER_DATABASE_NOT_WRITABLE",
                    Strings.sm().getString("manager2.userDatabaseNotWritable", db.getId()));
            return false;
        }
        return true;
    }


    /**
     * Save the change that has just been made to the running database, or undo it. A change that could not be saved
     * must not stay in effect: the server would run on a state that its file does not have, a removed user would be
     * back after a restart, and the next save that works would write a change that was reported as failed.
     */
    private void save(UserDatabase db, HttpServletResponse response) throws IOException {
        if (isSaved(db, response)) {
            Api.ok(response, Strings.sm().getString("manager2.usersSaved"));
        }
    }


    /**
     * Save a change after which nobody may go on with what a user signed in with before: the account is gone, or has
     * another password. The answer says how many sessions were ended.
     */
    private void saveAndEndSessions(HttpServletRequest request, HttpServletResponse response,
            Map.Entry<String, UserDatabase> selected, String username) throws IOException {
        // Not before the change is saved: one that cannot be saved is undone
        if (isSaved(selected.getValue(), response)) {
            int ended = endSessions(request, selected.getKey(), username);
            Audit.detail("sessions ended", ended == 0 ? null : Integer.valueOf(ended));
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("ok", Boolean.TRUE);
            payload.put("message", Strings.sm().getString("manager2.usersSaved"));
            payload.put("sessionsEnded", Integer.valueOf(ended));
            Api.json(response, payload);
        }
    }


    /**
     * End the sessions that a user has in this web application, all but the one of the request. A session holds the
     * name of its user and is not asked for the password again. The session of an account that was removed may do
     * nothing, until there is a new account of that name: it then has the roles of that one.
     * <p>
     * The sessions of other web applications are left alone: what is lost with them is not known here.
     *
     * @return how many were ended
     */
    private int endSessions(HttpServletRequest request, String database, String username) {
        Context context = (Context) wrapper.getParent();
        if (!new DatabaseRealms(server, database).signsIn(context)) {
            // Somebody of the same name, from somewhere else
            return 0;
        }
        HttpSession own = request.getSession(false);
        int ended = 0;
        for (Session session : context.getManager().findSessions()) {
            Principal user = session.getPrincipal();
            if (user != null && username.equals(user.getName()) &&
                    (own == null || !own.getId().equals(session.getIdInternal()))) {
                session.expire();
                ended++;
            }
        }
        return ended;
    }


    /**
     * Save a change.
     *
     * @return {@code false} when it could not be saved and the request has been answered
     */
    private boolean isSaved(UserDatabase db, HttpServletResponse response) throws IOException {
        try {
            db.save();
            // A database that keeps its users in a database of its own returns from a save without an error, and
            // without having saved, when it cannot reach that database.
            if (!db.isAvailable()) {
                throw new IllegalStateException(Strings.sm().getString("manager2.userDatabaseUnavailable", db.getId()));
            }
        } catch (Exception e) {
            log(Strings.sm().getString("manager2.error.users"), e);
            String key = discardUnsaved(db) ? "manager2.userDatabaseSaveFailed" : "manager2.userDatabaseSaveFailedKept";
            Api.error(response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "USER_DATABASE_SAVE_FAILED",
                    Strings.sm().getString(key, String.valueOf(e.getMessage())));
            return false;
        }
        return true;
    }


    /**
     * Undo the changes of a save that failed, by reading the database again from its file. Every change is saved at
     * once, so the file holds the state before the change that could not be saved: a save writes a new file next to
     * it and puts that in its place as its last step. Only the file based database can be read again; any other
     * keeps the change in memory, which the answer then says.
     * <p>
     * The file is read into a database of its own first. The running database empties itself before it reads, and
     * stays empty when the file cannot be read: nobody could sign in after that.
     *
     * @return {@code true} when the running database is in the state of its file again
     */
    private boolean discardUnsaved(UserDatabase db) {
        if (!(db instanceof MemoryUserDatabase memory)) {
            return false;
        }
        // The new file of the failed save holds every password. It is no longer needed.
        File unfinished = fileOf(memory.getPathname() + ".new");
        if (unfinished.isFile() && !unfinished.delete()) {
            log(Strings.sm().getString("manager2.userDatabaseLeftover", unfinished.getPath()));
        }
        try {
            MemoryUserDatabase check = new MemoryUserDatabase();
            check.setPathname(memory.getPathname());
            check.open();
            if (!check.getUsers().hasNext() || !fileOf(memory.getPathname()).isFile()) {
                return false;
            }
            memory.open();
            return true;
        } catch (Exception e) {
            log(Strings.sm().getString("manager2.error.users"), e);
            return false;
        }
    }


    /**
     * The file of the given path name of a file based database, which is relative to the Catalina base unless it is
     * absolute.
     */
    private static File fileOf(String pathname) {
        File file = new File(pathname);
        return file.isAbsolute() ? file : new File(System.getProperty(Globals.CATALINA_BASE_PROP), pathname);
    }


    // ---------------------------------------------------------------- Helpers


    /**
     * Whether the database is configured read-only. The interface does not say; the two implementations of Tomcat do,
     * and both are read-only unless they are configured otherwise. A read-only database takes changes in memory all
     * the same, and its save returns without an error and without saving, so the question must be asked before a
     * change. Any other implementation is assumed to be writable.
     */
    private static boolean readonly(UserDatabase db) {
        if (db instanceof MemoryUserDatabase memory) {
            return memory.getReadonly();
        }
        return db instanceof DataSourceUserDatabase dataSource && dataSource.getReadonly();
    }


    /**
     * Whether a file based database is empty in memory although its file is not. That is what is left when the
     * server could not read the file again (a hand edit that broke it): it clears what it had. A change made now
     * would be saved, which writes what is in memory over the file, and the file is all there is of the users.
     */
    private static boolean lostItsFile(UserDatabase db) {
        if (!(db instanceof MemoryUserDatabase memory) || db.getUsers().hasNext() || db.getGroups().hasNext() ||
                db.getRoles().hasNext()) {
            return false;
        }
        File file = fileOf(memory.getPathname());
        if (!file.isFile()) {
            return false;
        }
        try {
            String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.ISO_8859_1);
            return text.contains("<user ") || text.contains("<group ") || text.contains("<role ");
        } catch (IOException e) {
            return false;
        }
    }


    /**
     * Whether a change to the database can be saved: the storage location of the file based database is writable, and
     * any other database can be reached.
     */
    private static boolean writable(UserDatabase db) {
        if (db instanceof MemoryUserDatabase memory) {
            return memory.isWritable();
        }
        return db.isAvailable();
    }


    /**
     * The role of that name, created when the database does not have it. Two requests that give out the same new
     * role at the same time both find that it is not there and both create it: the database hands the second one
     * nothing, and nothing was then stored as a role of a user, after which neither a save nor a list worked.
     */
    static Role findOrCreateRole(UserDatabase db, String rolename) {
        Role role = db.findRole(rolename);
        if (role == null) {
            role = db.createRole(rolename, null);
            if (role == null) {
                role = db.findRole(rolename);
            }
        }
        if (role == null) {
            throw new IllegalStateException(Strings.sm().getString("manager2.roleNotCreated", rolename));
        }
        return role;
    }


    /** The name of the account that makes the request, empty when there is none. */
    private static String callerName(HttpServletRequest request) {
        return request.getUserPrincipal() == null ? "" : request.getUserPrincipal().getName();
    }


    private static boolean isCaller(HttpServletRequest request, String username) {
        return callerName(request).equals(username);
    }


    private static List<String> rolesOf(User user) {
        return collectNames(user.getRoles(), Role::getRolename);
    }


    private static List<String> rolesOf(Group group) {
        return collectNames(group.getRoles(), Role::getRolename);
    }


    /** The roles of a user, its own and those of its groups. */
    private static Set<String> effectiveRoles(User user) {
        Set<String> roles = new LinkedHashSet<>(rolesOf(user));
        for (Group group : collect(user.getGroups())) {
            roles.addAll(rolesOf(group));
        }
        return roles;
    }


    /**
     * The roles that the caller would have after a change of a group.
     *
     * @param group  the group
     * @param member whether the caller would be a member of it, {@code null} when the members stay
     * @param roles  the roles that the group would have, {@code null} when they stay
     *
     * @return the roles, none when the caller is not a user of the database
     */
    private static Set<String> ownRolesAfter(HttpServletRequest request, UserDatabase db, Group group, Boolean member,
            List<String> roles) {
        Set<String> after = new LinkedHashSet<>();
        User caller = db.findUser(callerName(request));
        if (caller != null) {
            after.addAll(rolesOf(caller));
            boolean isMember = false;
            for (Group current : collect(caller.getGroups())) {
                if (group.getGroupname().equals(current.getGroupname())) {
                    isMember = true;
                } else {
                    after.addAll(rolesOf(current));
                }
            }
            if (member == null ? isMember : member.booleanValue()) {
                after.addAll(roles != null ? roles : rolesOf(group));
            }
        }
        return after;
    }


    /**
     * Check that a change to the roles of the caller's own account leaves the caller with the access he is using. The
     * role that lets him in is held like any other: it is in a list of roles that is replaced as a whole, or it comes
     * from a group that is changed or removed. Such a change takes effect at once, so without this check the request
     * that would correct it is already refused, and when the caller was the only administrator the file of the
     * database has to be edited by hand.
     * <p>
     * Nothing has been changed when the check fails. The account of the caller is the user of that name in this
     * database; when it is not in this database, or does not get the access from it, the change cannot take it away.
     * Writes an error response and returns {@code false} when the change is refused.
     *
     * @param after the roles that the caller would have
     * @param field the field of the request that would take the access away, {@code null} for a removal
     */
    private boolean keepsOwnAccess(HttpServletRequest request, HttpServletResponse response, UserDatabase db,
            Set<String> after, String field) throws IOException {

        User caller = db.findUser(callerName(request));
        if (caller == null || !mayCall(request, effectiveRoles(caller)) || mayCall(request, after)) {
            return true;
        }
        error(response, HttpServletResponse.SC_BAD_REQUEST, "SELF_LOCKOUT", field,
                Strings.sm().getString("manager2.selfLockout"));
        return false;
    }


    /**
     * Whether a user with the given roles may make the request that is being served (see {@link Api#mayCall}).
     */
    private boolean mayCall(HttpServletRequest request, Set<String> roles) {
        return Api.mayCall((Context) wrapper.getParent(), fullPath(request), request.getMethod(), roles::contains);
    }


    /**
     * The longest name of a user, a group or a role that this API creates.
     */
    private static final int MAX_NAME_LENGTH = 255;


    /**
     * {@code true} for a name that is safe in the XML storage format (the names are persisted in comma separated lists)
     * and in a URL path segment (the user and group names are also addressed that way): a non empty string of letters,
     * digits and the characters {@code . _ - @ +}.
     */
    private static boolean validName(String name) {
        // No longer than a column of a database usually is, and not made of dots only: "." and ".." in an address
        // are not a name but the way to another address, so that something with such a name could be created and
        // then not be reached.
        if (name == null || name.isEmpty() || name.length() > MAX_NAME_LENGTH || name.chars().allMatch(c -> c == '.')) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean valid = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '.' ||
                    c == '_' || c == '-' || c == '@' || c == '+';
            if (!valid) {
                return false;
            }
        }
        return true;
    }


    /**
     * {@code true} for free text (a full name, a description, a password) that the XML storage format stores and
     * returns unchanged, and for {@code null}. Control characters are not: most of them cannot be written to an XML
     * 1.0 document in any form, so that a single one makes the file of the database unreadable at the next start, and
     * a tab or a line break in an attribute value is read back as a space. Neither are the other code points that are
     * not XML characters: U+FFFE, U+FFFF and a surrogate without its pair.
     */
    private static boolean validText(String text) {
        if (text == null) {
            return true;
        }
        int i = 0;
        while (i < text.length()) {
            int codePoint = text.codePointAt(i);
            if (Character.isISOControl(codePoint) || codePoint == 0xFFFE || codePoint == 0xFFFF ||
                    (codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE)) {
                return false;
            }
            i += Character.charCount(codePoint);
        }
        return true;
    }


    private static <T> List<T> collect(Iterator<T> iterator) {
        List<T> result = new ArrayList<>();
        while (iterator.hasNext()) {
            result.add(iterator.next());
        }
        return result;
    }


    private static <T> List<String> collectNames(Iterator<T> iterator, Function<T, String> nameOf) {
        List<String> result = new ArrayList<>();
        for (T item : collect(iterator)) {
            result.add(nameOf.apply(item));
        }
        Collections.sort(result);
        return result;
    }


    /**
     * The servlet path plus the path info, e.g. {@code /api/users/manager1/roles}.
     */
    private static String fullPath(HttpServletRequest request) {
        String path = request.getServletPath();
        String info = request.getPathInfo();
        if (info != null && !info.isEmpty()) {
            path = path + info;
        }
        return path;
    }


    /**
     * The path segments after the leading {@code /api/users}, {@code /api/groups} or {@code /api/roles}, e.g.
     * {@code [manager1]}.
     */
    private static String[] tail(String path) {
        String[] segments = path.split("/");
        String[] result = new String[Math.max(0, segments.length - 3)];
        System.arraycopy(segments, 3, result, 0, result.length);
        return result;
    }


    private static String asString(Object value) {
        return value instanceof String s && !s.isEmpty() ? s : null;
    }


    /**
     * A text of a request, {@code null} when it is not there or empty. Anything but a text is refused: taken for
     * nothing, it would clear what is there.
     */
    private static String asText(Map<String, Object> body, String name) {
        Object value = body.get(name);
        if (value != null && !(value instanceof String)) {
            throw new IllegalArgumentException(Strings.sm().getString("manager2.invalidJson",
                    Strings.sm().getString("manager2.expectedString", name)));
        }
        return asString(value);
    }


    /**
     * A JSON array of strings (empty when absent). Whether the strings are names that can be used is checked where
     * they are used (see {@link #validRoles}; the members of a group have to exist).
     */
    private static List<String> asStringList(Object value) {
        if (value == null) {
            return new ArrayList<>();
        }
        if (!(value instanceof List<?> list)) {
            throw new IllegalArgumentException(Strings.sm().getString("manager2.invalidJson",
                    Strings.sm().getString("manager2.expectedStringArray")));
        }
        List<String> result = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof String s) || s.isEmpty()) {
                throw new IllegalArgumentException(Strings.sm().getString("manager2.invalidJson",
                        Strings.sm().getString("manager2.expectedStringArray")));
            }
            result.add(s);
        }
        return result;
    }


    /**
     * Check the names of a list of roles that is about to replace the roles of a user or a group. A role that the
     * database has is accepted under whatever name it has: the file of a database may hold names that this API would
     * not create (only the comma is special there), the list is replaced as a whole, and a dialog sends the roles that
     * are there together with the new ones. A role that would be created by the change needs a name of the safe set.
     * Writes an error response and returns {@code false} on failure.
     */
    private static boolean validRoles(UserDatabase db, List<String> roles, HttpServletResponse response)
            throws IOException {
        for (String role : roles) {
            if (db.findRole(role) == null && !validName(role)) {
                error(response, HttpServletResponse.SC_BAD_REQUEST, "INVALID_NAME", "roles",
                        Strings.sm().getString("manager2.rolenameMissing", role));
                return false;
            }
        }
        return true;
    }


    /** Check that the groups of a user are there. Writes an error response and returns {@code false} on failure. */
    private static boolean validGroups(UserDatabase db, List<String> groups, HttpServletResponse response)
            throws IOException {
        List<String> missing = new ArrayList<>(groups);
        missing.removeIf(group -> db.findGroup(group) != null);
        if (missing.isEmpty()) {
            return true;
        }
        error(response, HttpServletResponse.SC_BAD_REQUEST, "UNKNOWN_GROUP", "groups",
                Strings.sm().getString("manager2.unknownGroup", String.join(", ", missing)));
        return false;
    }


    /** Check that the members of a group are there. Writes an error response and returns {@code false} on failure. */
    private static boolean validMembers(UserDatabase db, List<String> members, HttpServletResponse response)
            throws IOException {
        List<String> missing = new ArrayList<>(members);
        missing.removeIf(member -> db.findUser(member) != null);
        if (missing.isEmpty()) {
            return true;
        }
        error(response, HttpServletResponse.SC_BAD_REQUEST, "UNKNOWN_GROUP_MEMBER", "members",
                Strings.sm().getString("manager2.unknownGroupMember", String.join(", ", missing)));
        return false;
    }


    @Override
    public String getServletInfo() {
        return "Manager2 Users API";
    }
}
