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

import java.io.IOException;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.startup.SimpleHttpClient;
import org.apache.catalina.startup.Tomcat;

/**
 * Role based access control of the manager2 webapp: what the read-only manager-status role may and may not reach.
 */
public class TestManager2WebappRbac extends Manager2WebappTestBase {

    @Test
    public void testReadOnlyRoleCannotMutate() throws Exception {
        setup(true);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "status1");

        // Read access to the status endpoints is allowed.
        request(client, "GET", MANAGER2 + "/api/status", null, null, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"jvm\""));

        // What the Dashboard shows, and what tells the pages to leave out what the account can never use.
        request(client, "GET", MANAGER2 + "/api/status/history", null, null, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"problems\":"));
        request(client, "GET", MANAGER2 + "/api/info", null, null, 200);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"manage\":false"));

        // The cluster view is read-only status data as well.
        request(client, "GET", MANAGER2 + "/api/status/cluster", null, null, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"clustered\""));

        // Mutations are not (the CSRF filter and the security constraints
        // both reject the request).
        String token = getCsrfToken(client);
        request(client, "POST", MANAGER2 + "/api/apps/testapp/stop?path=%2Ftestapp", token, "{}", 403);

        client.disconnect();
    }


    @Test
    public void testLogApiReadOnlyRoleDenied() throws Exception {
        setup(true);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "status1");

        // The log API is not part of the read-only status endpoints.
        request(client, "GET", MANAGER2 + "/api/logs", null, null, 403);
        request(client, "GET", MANAGER2 + "/api/access-log", null, null, 403);
        request(client, "GET", MANAGER2 + "/api/logs/download?name=catalina.log", null, null, 403);
        request(client, "GET", MANAGER2 + "/api/access-log/download?name=localhost_access_log.txt", null, null, 403);

        client.disconnect();
    }


    @Test
    public void testLogConfigAccessAndValidation() throws Exception {
        setup(true);

        // The read-only status role cannot even read the configuration.
        SimpleHttpClient statusClient = new TestClient();
        statusClient.setPort(getPort());
        statusClient.connect();
        login(statusClient, "status1");
        request(statusClient, "GET", MANAGER2 + "/api/logs/config", null, null, 403);
        for (String operation : new String[] { "file", "level", "levels", "logs", "apply" }) {
            request(statusClient, "POST", MANAGER2 + "/api/logs/config/" + operation, null, "{}", 403);
        }
        statusClient.disconnect();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");

        request(client, "GET", MANAGER2 + "/api/info", null, null, 200);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"manage\":true"));

        // Mutations need the CSRF token like the rest of the API.
        request(client, "POST", MANAGER2 + "/api/logs/config/file", null, "{\"text\":\"x\"}", 403);

        String token = loginAndGetToken(client, "manager1");

        // The GET payload: the file, the capability flag, the loggers and the log files.
        request(client, "GET", MANAGER2 + "/api/logs/config", null, null, 200);
        String body = client.getResponseBody();
        // Where the file is depends on how the JVM of the test was started: the editor follows the log manager
        Assert.assertTrue(body, body.matches("(?s).*\"path\":\"[^\"]*logging\\.properties\".*"));
        Assert.assertTrue(body.contains("\"liveApply\":"));
        Assert.assertTrue(body.contains("\"loggers\":[{\"name\":\"\""));
        Assert.assertTrue(body.contains("\"logs\":["));

        // Validation of the inputs: no name, a name that is none, a level that is none, no level, and the root logger,
        // which has nobody to take a level from.
        for (String level : new String[] { "{\"level\":\"FINE\"}", "{\"name\":\"a\\nb\",\"level\":\"FINE\"}",
                "{\"name\":\"no.such.logger.xyz\",\"level\":\"NOTALEVEL\"}", "{\"name\":\"no.such.logger.xyz\"}",
                "{\"name\":\"\",\"level\":\"INHERIT\"}" }) {
            request(client, "POST", MANAGER2 + "/api/logs/config/level", token, level, 400);
        }
        // Without the token of the session nothing is changed.
        for (String operation : new String[] { "level", "levels", "logs", "apply" }) {
            request(client, "POST", MANAGER2 + "/api/logs/config/" + operation, null, "{}", 403);
        }

        client.disconnect();
    }


    @Test
    public void testUsersApiReadOnlyRoleDenied() throws Exception {
        setup(true);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "status1");

        // The users API is not part of the read-only status endpoints.
        request(client, "GET", MANAGER2 + "/api/users", null, null, 403);
        request(client, "GET", MANAGER2 + "/api/groups", null, null, 403);

        client.disconnect();
    }


    /*
     * The read-only role reads the status, and nothing that the pages of the status do not show: not the
     * applications and their sessions, the hosts, the TLS settings, the diagnostics, the resources or the roles.
     */
    @Test
    public void testReadOnlyRoleReadsTheStatusOnly() throws Exception {
        setup(true);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "status1");

        for (String allowed : new String[] { "/api/info", "/api/csrf", "/api/status", "/api/status/system",
                "/api/status/workers", "/api/status/history", "/api/status/cluster" }) {
            request(client, "GET", MANAGER2 + allowed, null, null, 200);
        }
        for (String refused : new String[] { "/api/apps", "/api/apps/testapp/sessions?path=%2Ftestapp", "/api/hosts",
                "/api/ssl/ciphers", "/api/ssl/certs", "/api/ssl/trusted", "/api/leaks", "/api/resources",
                "/api/diagnostics/vminfo", "/api/diagnostics/threaddump", "/api/roles", "/api/groups" }) {
            request(client, "GET", MANAGER2 + refused, null, null, 403);
            Assert.assertFalse(refused, client.getResponseBody().contains("\"ok\":true"));
        }

        client.disconnect();
    }


    /*
     * An answer of the API is JSON, also when it is an error that no servlet of the API answers: an account without
     * the role, an address that is nothing, a method that is not taken, an exception that nothing caught. These
     * were HTML pages of the server, the last one with the stack trace of the exception. The pages of the web
     * application keep their own error pages.
     */
    @Test
    public void testErrorsOfTheApiAreJson() throws Exception {
        setup(true);
        Context manager2 = (Context) getTomcatInstance().getHost().findChild(MANAGER2);
        Tomcat.addServlet(manager2, "TestTrouble", new HttpServlet() {
            private static final long serialVersionUID = 1L;

            @Override
            protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
                if ("status".equals(request.getParameter("how"))) {
                    response.sendError(HttpServletResponse.SC_CONFLICT);
                    return;
                }
                throw new IllegalStateException("the secret of the server");
            }
        });
        manager2.addServletMapping("/api/test-trouble", "TestTrouble");

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "status1");
        String statusToken = loginToken(client);

        // An account without the role, reading and changing
        request(client, "GET", MANAGER2 + "/api/apps", null, null, 403);
        assertJsonError(client, "FORBIDDEN");
        request(client, "POST", MANAGER2 + "/api/apps/testapp/stop?path=%2Ftestapp", statusToken, "{}", 403);
        assertJsonError(client, "FORBIDDEN");

        SimpleHttpClient admin = new TestClient();
        admin.setPort(getPort());
        admin.connect();
        String token = loginAndGetToken(admin, "manager1");

        // An address that is nothing, and a method that is not taken
        request(admin, "GET", MANAGER2 + "/api/nothing/here", null, null, 404);
        assertJsonError(admin, "NOT_FOUND");
        request(admin, "DELETE", MANAGER2 + "/api/status", token, null, 405);
        assertJsonError(admin, "METHOD_NOT_ALLOWED");
        Assert.assertTrue(admin.getResponseBody(), admin.getResponseBody().contains("[DELETE]"));

        // An error that a servlet hands to the server, and an exception that nothing catches
        request(admin, "GET", MANAGER2 + "/api/test-trouble?how=status", null, null, 409);
        assertJsonError(admin, "REQUEST_REFUSED");
        request(admin, "GET", MANAGER2 + "/api/test-trouble", null, null, 500);
        assertJsonError(admin, "INTERNAL_ERROR");
        Assert.assertFalse(admin.getResponseBody(), admin.getResponseBody().contains("secret"));
        Assert.assertFalse(admin.getResponseBody(), admin.getResponseBody().contains("Exception"));

        // A page that is not there is still a page
        requestRaw(admin, "GET", MANAGER2 + "/nothing-here", 404);
        Assert.assertTrue(admin.getResponseBody(), admin.getResponseBody().contains("<html"));

        client.disconnect();
        admin.disconnect();
    }


    private String loginToken(SimpleHttpClient client) throws Exception {
        request(client, "GET", MANAGER2 + "/api/info", null, null, 200);
        return getCsrfToken(client);
    }


    private static void assertJsonError(SimpleHttpClient client, String code) {
        String body = client.getResponseBody();
        Assert.assertTrue(body, body.startsWith("{\"ok\":false,\"error\":\"" + code + "\",\"message\":\""));
        Assert.assertFalse(body, body.contains("<html"));
        boolean json = false;
        for (String header : client.getResponseHeaders()) {
            json |= header.toLowerCase(java.util.Locale.ENGLISH).startsWith("content-type: application/json");
        }
        Assert.assertTrue("The answer is not sent as JSON", json);
    }
}
