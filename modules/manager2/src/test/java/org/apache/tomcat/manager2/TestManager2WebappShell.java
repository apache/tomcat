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

import jakarta.servlet.Servlet;

import org.junit.Assert;
import org.junit.Test;

import static org.apache.catalina.startup.SimpleHttpClient.CRLF;
import org.apache.catalina.Container;
import org.apache.catalina.Context;
import org.apache.catalina.Wrapper;
import org.apache.catalina.startup.SimpleHttpClient;

/**
 * The SPA shell, its static assets, the server-side localization and the public i18n endpoint of the manager2
 * webapp.
 */
public class TestManager2WebappShell extends Manager2WebappTestBase {

    @Test
    public void testStaticAssetsArePublic() throws Exception {
        setup(false);

        // Regression test: a security constraint with the pattern "/" matches
        // every request in the context. When the SPA shell was protected with
        // such a constraint, the login page's own CSS and JS requests were
        // sent through FORM authentication (leaving the login page unstyled)
        // and the saved request pointed at an asset file.
        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();

        requestRaw(client, "GET", MANAGER2 + "/css/manager2.css", 200);
        boolean css = false;
        for (String header : client.getResponseHeaders()) {
            if (header.toLowerCase().startsWith("content-type:") && header.contains("text/css")) {
                css = true;
            }
        }
        Assert.assertTrue("Expected text/css for the stylesheet", css);

        requestRaw(client, "GET", MANAGER2 + "/js/main.js", 200);

        // The login page asks for the script of the theme before anybody has signed in.
        requestRaw(client, "GET", MANAGER2 + "/js/theme.js", 200);
        Assert.assertTrue(client.getResponseBody().contains("manager2.theme"));

        // The i18n endpoint is public too (the login page needs it).
        requestRaw(client, "GET", MANAGER2 + "/i18n", 200);

        client.disconnect();
    }


    @Test
    public void testI18nEndpointServesClientMessages() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();

        // Public endpoint: it carries only the manager2.ui.* messages of the
        // bundle, localized with the best bundle match for the request
        // (the bundle is English only, so the base bundle always wins).
        requestRaw(client, "GET", MANAGER2 + "/i18n", 200);
        String body = client.getResponseBody();
        Assert.assertTrue(body.contains("\"locale\":\"en\""));
        Assert.assertTrue(body.contains("\"manager2.ui.brand.name\":\"Tomcat Manager\""));
        Assert.assertTrue(body.contains("\"manager2.ui.nav.dashboard\":\"Dashboard\""));
        Assert.assertTrue(body.contains("\"manager2.ui.nav.cluster\":\"Cluster\""));
        // The dynamic manager2.ui.type.* keys are served as well.
        Assert.assertTrue(body.contains("\"manager2.ui.type.connector\":\"Connector\""));
        // Server-side-only keys are never exposed to the browser.
        Assert.assertFalse(body.contains("manager2.uploadNoFile"));
        Assert.assertFalse(body.contains("csrfFilter.invalid"));
        boolean vary = false;
        for (String header : client.getResponseHeaders()) {
            if (header.toLowerCase().startsWith("vary:") && header.toLowerCase().contains("accept-language")) {
                vary = true;
            }
        }
        Assert.assertTrue("Expected a Vary: Accept-Language header", vary);

        // A locale without a bundle falls back to the base (English) bundle.
        client.setRequest(new String[] { "GET " + MANAGER2 + "/i18n HTTP/1.1" + CRLF,
                "Host: localhost:" + getPort() + CRLF, "Accept-Language: de-DE,de;q=0.9" + CRLF,
                "Connection: Close" + CRLF, CRLF });
        client.connect();
        client.processRequest(true);
        Assert.assertEquals(200, client.getStatusCode());
        Assert.assertTrue(client.getResponseBody().contains("\"locale\":\"en\""));

        // Messages only: the endpoint answers GET.
        request(client, "POST", MANAGER2 + "/i18n", null, null, 405);

        client.disconnect();
    }


    @Test
    public void testLoginAndErrorPagesAreLocalizedServerSide() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();

        // Unauthenticated SPA entry point: the login template is rendered
        // with the bundle's messages, including the lang attribute, before
        // any script runs.
        client.setRequest(new String[] { "GET " + MANAGER2 + "/ HTTP/1.1" + CRLF, "Host: localhost:" + getPort() + CRLF,
                "Connection: Close" + CRLF, CRLF });
        client.connect();
        client.processRequest(true);
        Assert.assertEquals(200, client.getStatusCode());
        String login = client.getResponseBody();
        Assert.assertTrue(login.contains("j_security_check"));
        Assert.assertTrue(login.contains("lang=\"en\""));
        Assert.assertTrue(login.contains("Sign in"));
        Assert.assertTrue(login.contains("User name"));
        Assert.assertFalse("Unsubstituted token left in the login page", login.contains("#{"));
        Assert.assertFalse("Unsubstituted lang token left in the login page", login.contains("{{"));

        // 404 error page, rendered by the ErrorServlet.
        requestRaw(client, "GET", MANAGER2 + "/does-not-exist", 404);
        String error = client.getResponseBody();
        Assert.assertTrue(error.contains("Not found"));
        Assert.assertTrue(error.contains("Back to dashboard"));
        Assert.assertFalse("Unsubstituted token left in the error page", error.contains("#{"));

        client.disconnect();
    }


    @Test
    public void testAuthenticatedRootServesShell() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");

        // The context root serves the SPA shell to authenticated users.
        requestRaw(client, "GET", MANAGER2 + "/", 200);
        Assert.assertTrue(client.getResponseBody().contains("shell-main"));
        Assert.assertTrue(client.getResponseBody().contains("js/main.js"));

        // The SPA deep-link routes serve the shell as well (deep links survive
        // a reload).
        requestRaw(client, "GET", MANAGER2 + "/apps", 200);
        Assert.assertTrue(client.getResponseBody().contains("shell-main"));

        // The address of a page with a solidus at its end leads to the page (it was "not found").
        requestRaw(client, "GET", MANAGER2 + "/configuration/", 302);
        boolean redirected = false;
        for (String header : client.getResponseHeaders()) {
            redirected |= header.toLowerCase().replace(" ", "").endsWith("location:" + MANAGER2 + "/configuration") ||
                    header.toLowerCase().replace(" ", "").endsWith(":" + getPort() + MANAGER2 + "/configuration");
        }
        Assert.assertTrue(String.valueOf(client.getResponseHeaders()), redirected);
        requestRaw(client, "GET", MANAGER2 + "/users/?db=one", 302);

        // A multi-segment deep link (e.g. an application detail page) must also
        // serve the shell, with a base element so the shell's relative asset URLs
        // resolve against the context instead of the deep path.
        requestRaw(client, "GET", MANAGER2 + "/apps/localhost/myapp", 200);
        Assert.assertTrue(client.getResponseBody().contains("shell-main"));
        Assert.assertTrue(client.getResponseBody().contains("<base href=\"" + MANAGER2 + "/\">"));

        client.disconnect();
    }

    /*
     * The login checks the name and the password only, so an account without a role of this web application signs in
     * successfully. It has to be told that it has no access here. Given the page of the application, it saw nothing
     * at all: before the page shows anything it asks the server who is signed in, and that request is refused.
     */
    @Test
    public void testAccountWithoutAManagerRoleIsToldSo() throws Exception {
        setup(true);
        getTomcatInstance().addUser("visitor", "secret");

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "visitor");

        // The start page and every other page of the application: access denied, said by the page for it.
        for (String route : new String[] { "/", "/users", "/apps/localhost/testapp" }) {
            requestRaw(client, "GET", MANAGER2 + route, 403);
            String page = client.getResponseBody();
            Assert.assertFalse("Unexpected application page at " + route, page.contains("shell-main"));
            Assert.assertTrue(page.contains("Access denied"));
            Assert.assertTrue(page.contains("<base href=\"" + MANAGER2 + "/\">"));
        }
        client.disconnect();

        // An account that may only read the status has pages to look at, and gets the application.
        SimpleHttpClient reader = new TestClient();
        reader.setPort(getPort());
        reader.connect();
        login(reader, "status1");
        requestRaw(reader, "GET", MANAGER2 + "/", 200);
        Assert.assertTrue(reader.getResponseBody().contains("shell-main"));
        reader.disconnect();
    }

    /*
     * Over HTTPS the header that tells a browser to use HTTPS only for a host must not be sent with a lifetime of
     * zero: that tells the browser to forget the policy, also when the host set one somewhere else. The filter that
     * adds the header has zero as its default, so the header is switched off here, as in the other administration
     * applications of Tomcat. The other headers of that filter stay.
     */
    @Test
    public void testSecurityHeadersOnASecureConnection() throws Exception {
        // What a connector behind a proxy that ends the TLS connection is set to: its requests count as secure.
        getTomcatInstance().getConnector().setSecure(true);
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        requestRaw(client, "GET", MANAGER2 + "/", 200);

        boolean frameOptions = false;
        boolean noSniff = false;
        for (String header : client.getResponseHeaders()) {
            String lower = header.toLowerCase();
            Assert.assertFalse("Unexpected header: " + header, lower.startsWith("strict-transport-security"));
            frameOptions |= lower.replace(" ", "").equals("x-frame-options:deny");
            noSniff |= lower.replace(" ", "").equals("x-content-type-options:nosniff");
        }
        Assert.assertTrue(frameOptions);
        Assert.assertTrue(noSniff);

        client.disconnect();
    }


    /*
     * The web application is tested as it is deployed: with the classes of its own WEB-INF/lib. With the classes of
     * the module on the class path of the test they would be taken from there: a web application asks the server
     * first for anything in org.apache.tomcat, and the server keeps its own copy of a servlet that is a container
     * servlet. A stale or incomplete jar in the deployed copy would then go unnoticed, and what the web application
     * does to find its messages in its own jar would not be used. The build runs the tests of the deployed web
     * application without the classes of the module on their class path, and this test fails where that is not so
     * (when the tests are run in another way, for example).
     */
    @Test
    public void testWebApplicationRunsItsOwnClasses() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        // The servlets behind these two are container servlets, and the server creates them when they are asked for
        request(client, "GET", MANAGER2 + "/api/apps", token, null, 200);
        request(client, "GET", MANAGER2 + "/api/hosts", token, null, 200);
        client.disconnect();

        Context manager2 = (Context) getTomcatInstance().getHost().findChild(MANAGER2);
        ClassLoader own = manager2.getLoader().getClassLoader();
        String hint = "The classes of the module are on the class path of this test, so the web application did " +
                "not run its own copy of ";

        // What the web application gets when it asks for one of its classes
        Class<?> asked = own.loadClass("org.apache.tomcat.manager2.Api");
        Assert.assertSame(hint + asked.getName(), own, asked.getClassLoader());

        // What the server has created for it
        int created = 0;
        for (Container child : manager2.findChildren()) {
            Servlet servlet = ((Wrapper) child).getServlet();
            if (servlet != null && servlet.getClass().getName().startsWith("org.apache.tomcat.manager2.")) {
                Assert.assertSame(hint + servlet.getClass().getName(), own, servlet.getClass().getClassLoader());
                created++;
            }
        }
        // At least the login, the status (created with the web application), the applications and the hosts
        Assert.assertTrue(String.valueOf(created), created >= 4);
    }


    /*
     * What every answer tells the browser about the page: where its scripts and styles may come from, that it is not
     * to be shown inside another page, that the type of a file is not to be guessed, and that the address of a page
     * is not passed on. An answer of the API is not to be kept, and the cookie of the session is neither readable by
     * a script nor sent with a request from another site.
     */
    @Test
    public void testHeadersOfThePagesAndTheApi() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();

        // The login page, with which the session starts
        requestRaw(client, "GET", MANAGER2 + "/", 200);
        assertPolicyHeaders(client);
        String cookie = header(client, "set-cookie");
        Assert.assertNotNull(cookie);
        Assert.assertTrue(cookie, cookie.contains("jsessionid="));
        Assert.assertTrue(cookie, cookie.contains("httponly"));
        Assert.assertTrue(cookie, cookie.contains("samesite=strict"));
        Assert.assertTrue(cookie, cookie.contains("path=" + MANAGER2));

        // A file of the page, the page itself, and the API
        requestRaw(client, "GET", MANAGER2 + "/js/main.js", 200);
        assertPolicyHeaders(client);
        String token = loginAndGetToken(client, "manager1");
        requestRaw(client, "GET", MANAGER2 + "/", 200);
        Assert.assertTrue(client.getResponseBody().contains("shell-main"));
        assertPolicyHeaders(client);
        request(client, "GET", MANAGER2 + "/api/apps", token, null, 200);
        assertPolicyHeaders(client);
        Assert.assertEquals("no-store", header(client, "cache-control"));
        // An error of the API as well
        request(client, "POST", MANAGER2 + "/api/apps/nosuchapp/start?path=%2Fnosuchapp", token, "{}", 404);
        assertPolicyHeaders(client);
        Assert.assertEquals("no-store", header(client, "cache-control"));

        // A browser keeps nothing of the web application without asking whether it has changed: the files of the
        // page, the page, and the texts of the page, which say when they have not.
        requestRaw(client, "GET", MANAGER2 + "/js/main.js", 200);
        Assert.assertEquals("no-cache", header(client, "cache-control"));
        requestRaw(client, "GET", MANAGER2 + "/css/manager2.css", 200);
        Assert.assertEquals("no-cache", header(client, "cache-control"));
        requestRaw(client, "GET", MANAGER2 + "/", 200);
        Assert.assertEquals("no-cache", header(client, "cache-control"));
        requestRaw(client, "GET", MANAGER2 + "/i18n", 200);
        Assert.assertEquals("no-cache", header(client, "cache-control"));
        String tag = header(client, "etag");
        Assert.assertNotNull("No ETag for the texts of the page", tag);
        client.setRequest(new String[] { "GET " + MANAGER2 + "/i18n HTTP/1.1" + CRLF,
                "Host: localhost:" + getPort() + CRLF, "If-None-Match: " + tag + CRLF, "Connection: Close" + CRLF,
                CRLF });
        client.connect();
        client.processRequest(true);
        Assert.assertEquals(304, client.getStatusCode());

        // And what the server answers without a filter having seen the request first: the login page for a request
        // of the API without a session, the page after a wrong password, and a page that is not there.
        SimpleHttpClient stranger = new TestClient();
        stranger.setPort(getPort());
        stranger.connect();
        requestRaw(stranger, "GET", MANAGER2 + "/api/apps", 200);
        Assert.assertTrue(stranger.getResponseBody().contains("j_security_check"));
        assertPolicyHeaders(stranger);
        String wrong = "j_username=manager1&j_password=wrong";
        stranger.setRequest(new String[] { "POST " + MANAGER2 + "/j_security_check HTTP/1.1" + CRLF,
                "Host: localhost:" + getPort() + CRLF, "Cookie: JSESSIONID=" + stranger.getSessionId() + CRLF,
                "Content-Type: application/x-www-form-urlencoded" + CRLF, "Content-Length: " + wrong.length() + CRLF,
                "Connection: Close" + CRLF, CRLF, wrong });
        stranger.connect();
        stranger.processRequest(true);
        Assert.assertTrue(stranger.getResponseBody().contains("j_security_check"));
        assertPolicyHeaders(stranger);
        requestRaw(client, "GET", MANAGER2 + "/nothing-here", 404);
        assertPolicyHeaders(client);

        client.disconnect();
        stranger.disconnect();
    }


    /*
     * The pages are made from templates, which have the names of texts where the texts go. A template is not a page:
     * asked for by its file name it was sent as the file it is, names and all, and the address of the error page
     * itself answered "not found" with the status of a success.
     */
    @Test
    public void testTemplatesAreNotPages() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();

        for (String address : new String[] { "/error", "/login.html", "/error-403.html", "/error-404.html" }) {
            requestRaw(client, "GET", MANAGER2 + address, 404);
            Assert.assertFalse(address + ": " + client.getResponseBody(), client.getResponseBody().contains("#{"));
            Assert.assertFalse(address, client.getResponseBody().contains("j_security_check"));
        }
        // The file of the shell is the address of the shell: the login for who is not signed in, then the shell
        requestRaw(client, "GET", MANAGER2 + "/index.html", 200);
        Assert.assertTrue(client.getResponseBody().contains("j_security_check"));
        Assert.assertFalse(client.getResponseBody(), client.getResponseBody().contains("#{"));
        loginAndGetToken(client, "manager1");
        requestRaw(client, "GET", MANAGER2 + "/index.html", 200);
        Assert.assertTrue(client.getResponseBody().contains("shell-main"));
        Assert.assertFalse(client.getResponseBody(), client.getResponseBody().contains("#{"));

        client.disconnect();
    }



    private static void assertPolicyHeaders(SimpleHttpClient client) {
        String policy = header(client, "content-security-policy");
        Assert.assertNotNull("No Content-Security-Policy", policy);
        for (String directive : new String[] { "default-src 'self'", "script-src 'self'", "style-src 'self'",
                "img-src 'self';", "object-src 'none'", "frame-ancestors 'none'" }) {
            Assert.assertTrue(policy, policy.contains(directive));
        }
        // Nothing of the pages is an image written into a page or a style sheet, so no such image is allowed
        Assert.assertFalse(policy, policy.contains("data:"));
        Assert.assertFalse(policy, policy.contains("unsafe-inline"));
        Assert.assertFalse(policy, policy.contains("unsafe-eval"));
        Assert.assertEquals("deny", header(client, "x-frame-options"));
        Assert.assertEquals("nosniff", header(client, "x-content-type-options"));
        Assert.assertEquals("no-referrer", header(client, "referrer-policy"));
    }


    /*
     * The value of a header of the last answer, in lower case, or null when the answer does not have the header.
     */
    private static String header(SimpleHttpClient client, String name) {
        for (String header : client.getResponseHeaders()) {
            String lower = header.toLowerCase(java.util.Locale.ENGLISH);
            if (lower.startsWith(name + ":")) {
                return lower.substring(name.length() + 1).strip();
            }
        }
        return null;
    }
}
