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

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.Assert;
import org.junit.Test;

import static org.apache.catalina.startup.SimpleHttpClient.CRLF;
import org.apache.catalina.Context;
import org.apache.catalina.Host;
import org.apache.catalina.Session;
import org.apache.catalina.startup.SimpleHttpClient;

/**
 * FORM login (redirects, error handling) and CSRF protection of the manager2 webapp.
 */
public class TestManager2WebappAuth extends Manager2WebappTestBase {

    @Test
    public void testUnauthenticatedSeesLoginPage() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();

        // Request the SPA entry point: FORM authentication forwards to the
        // login page.
        client.setRequest(new String[] { "GET " + MANAGER2 + "/ HTTP/1.1" + CRLF, "Host: localhost:" + getPort() + CRLF,
                "Connection: Close" + CRLF, CRLF });
        client.connect();
        client.processRequest(true);
        Assert.assertEquals(200, client.getStatusCode());
        Assert.assertTrue(client.getResponseBody().contains("j_security_check"));

        // API requests are protected as well.
        client.setRequest(new String[] { "GET " + MANAGER2 + "/api/apps HTTP/1.1" + CRLF,
                "Host: localhost:" + getPort() + CRLF, "Connection: Close" + CRLF, CRLF });
        client.connect();
        client.processRequest(true);
        Assert.assertEquals(200, client.getStatusCode());
        Assert.assertTrue(client.getResponseBody().contains("j_security_check"));

        client.disconnect();
    }


    /**
     * The login page has a script, which loads others and the texts. All of them are for a visitor who is not signed
     * in: with the login page in the place of one of them, the script does not run.
     */
    @Test
    public void testScriptsOfTheLoginPageNeedNoLogin() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();

        requestRaw(client, "GET", MANAGER2 + "/", 200);
        String page = client.getResponseBody();
        Assert.assertTrue(page, page.contains("<script type=\"module\" src=\"js/login.js\"></script>"));

        Pattern imports = Pattern.compile("from '\\./([a-z0-9]+\\.js)'");
        List<String> scripts = new ArrayList<>(List.of("login.js"));
        for (int i = 0; i < scripts.size(); i++) {
            requestRaw(client, "GET", MANAGER2 + "/js/" + scripts.get(i), 200);
            String script = client.getResponseBody();
            Assert.assertFalse(scripts.get(i), script.contains("j_security_check"));
            Matcher matcher = imports.matcher(script);
            while (matcher.find()) {
                if (!scripts.contains(matcher.group(1))) {
                    scripts.add(matcher.group(1));
                }
            }
        }
        Assert.assertTrue(scripts.toString(), scripts.containsAll(List.of("ui.js", "i18n.js")));

        requestRaw(client, "GET", MANAGER2 + "/i18n", 200);
        Assert.assertTrue(client.getResponseBody(),
                client.getResponseBody().contains("\"manager2.ui.common.showPassword\""));

        client.disconnect();
    }


    @Test
    public void testContextRootRedirectsToTrailingSlash() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();

        // The context root without a trailing slash is redirected to the
        // trailing-slash form, so that the browser resolves the
        // application's relative URLs (CSS, JS, images) against the
        // context instead of the server root.
        client.setRequest(new String[] { "GET " + MANAGER2 + " HTTP/1.1" + CRLF, "Host: localhost:" + getPort() + CRLF,
                "Connection: Close" + CRLF, CRLF });
        client.connect();
        client.processRequest(true);
        Assert.assertEquals(302, client.getStatusCode());
        String location = null;
        for (String header : client.getResponseHeaders()) {
            if (header.toLowerCase().startsWith("location: ")) {
                location = header.substring("Location: ".length());
            }
        }
        Assert.assertEquals(MANAGER2 + "/", location);

        client.disconnect();
    }


    @Test
    public void testLoginCsrfAndInfo() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");

        // Read-only endpoint; also issues the CSRF token.
        client.setRequest(
                new String[] { "GET " + MANAGER2 + "/api/info HTTP/1.1" + CRLF, "Host: localhost:" + getPort() + CRLF,
                        "Cookie: JSESSIONID=" + client.getSessionId() + CRLF, "Connection: Close" + CRLF, CRLF });
        client.connect();
        client.processRequest(true);

        Assert.assertEquals(200, client.getStatusCode());
        Assert.assertTrue(client.getResponseBody().contains("javaRuntimeVersion"));
        String token = getCsrfToken(client);
        Assert.assertNotNull("Expected an X-CSRF-Token header", token);
        Assert.assertTrue("Expected a 32+ character CSRF token", token.length() >= 32);

        client.disconnect();
    }


    @Test
    public void testPostLoginRedirectsToAppRoot() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();

        // Establish a session (and the saved request) via a protected API.
        client.setRequest(new String[] { "GET " + MANAGER2 + "/api/info HTTP/1.1" + CRLF,
                "Host: localhost:" + getPort() + CRLF, "Connection: Close" + CRLF, CRLF });
        client.connect();
        client.processRequest(true);

        // Submit the login form.
        String body = "j_username=manager1&j_password=secret";
        client.setRequest(new String[] { "POST " + MANAGER2 + "/j_security_check HTTP/1.1" + CRLF,
                "Host: localhost:" + getPort() + CRLF, "Cookie: JSESSIONID=" + client.getSessionId() + CRLF,
                "Content-Type: application/x-www-form-urlencoded" + CRLF,
                "Content-Length: " + body.getBytes(StandardCharsets.UTF_8).length + CRLF, "Connection: Close" + CRLF,
                CRLF, body });
        client.connect();
        client.processRequest(true);

        Assert.assertEquals(303, client.getStatusCode());

        // The post-login redirect must land at the application root, not at
        // the saved API request (or, historically, at a CSS/JS file).
        String location = null;
        for (String header : client.getResponseHeaders()) {
            if (header.toLowerCase().startsWith("location:")) {
                location = header.substring("location:".length()).trim();
            }
        }
        Assert.assertEquals(MANAGER2 + "/", location);

        // The redirect target is the SPA shell.
        requestRaw(client, "GET", MANAGER2 + "/", 200);
        Assert.assertTrue(client.getResponseBody().contains("shell-main"));

        client.disconnect();
    }


    @Test
    public void testPostLoginReturnsToSpaRoute() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();

        // Unauthenticated deep link to an SPA route: the server gates it to
        // the login page and must remember the route for the post-login
        // redirect (this is what the SPA does when the session expires
        // while the user is on that page).
        requestRaw(client, "GET", MANAGER2 + "/apps", 200);
        Assert.assertTrue(client.getResponseBody().contains("j_security_check"));
        Assert.assertNotNull("Expected a session to be established", client.getSessionId());

        // Submit the login form with the same session.
        String body = "j_username=manager1&j_password=secret";
        client.setRequest(new String[] { "POST " + MANAGER2 + "/j_security_check HTTP/1.1" + CRLF,
                "Host: localhost:" + getPort() + CRLF, "Cookie: JSESSIONID=" + client.getSessionId() + CRLF,
                "Content-Type: application/x-www-form-urlencoded" + CRLF,
                "Content-Length: " + body.getBytes(StandardCharsets.UTF_8).length + CRLF, "Connection: Close" + CRLF,
                CRLF, body });
        client.connect();
        client.processRequest(true);

        Assert.assertEquals(303, client.getStatusCode());

        // The post-login redirect must return the user to the page they
        // were on, not to the application root.
        String location = null;
        for (String header : client.getResponseHeaders()) {
            if (header.toLowerCase().startsWith("location:")) {
                location = header.substring("location:".length()).trim();
            }
        }
        Assert.assertEquals(MANAGER2 + "/apps", location);

        // The redirect target serves the SPA shell.
        requestRaw(client, "GET", MANAGER2 + "/apps", 200);
        Assert.assertTrue(client.getResponseBody().contains("shell-main"));

        client.disconnect();
    }


    /*
     * The page of one application is two levels below the application root. A login page that is shown there has to
     * say where its style sheet and its images are, or the browser asks for them two levels down as well: it gets the
     * login page again in their place, so the page is unstyled, and each of these requests is remembered as the page
     * to return to, so that a correct password leads to the address of an image.
     */
    @Test
    public void testLoginOnTheDetailPageOfAnApplication() throws Exception {
        setup(false);
        String route = MANAGER2 + "/apps/localhost/testapp";

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();

        // The session is gone, or the address was opened from a bookmark: the login page.
        requestRaw(client, "GET", route, 200);
        String page = client.getResponseBody();
        Assert.assertTrue(page.contains("j_security_check"));
        Assert.assertNotNull("Expected a session to be established", client.getSessionId());
        // It names the application root as the place its relative addresses start from.
        Assert.assertTrue("Expected a base element in the login page", page.contains("<base href=\"" + MANAGER2 + "/\">"));
        Assert.assertTrue(page.indexOf("<base href") < page.indexOf("css/manager2.css"));

        // A request below the page that is not a page of the application: what a browser asked for before the login
        // page had a base, and what a page that is still open from before an upgrade asks for. It is answered with
        // the login page, and it does not become the page to return to.
        for (String asset : new String[] { "/apps/localhost/css/manager2.css", "/apps/localhost/images/favicon.ico",
                "/apps/localhost/images/tomcat.svg" }) {
            requestRaw(client, "GET", MANAGER2 + asset, 200);
            Assert.assertTrue(client.getResponseBody().contains("j_security_check"));
        }

        // The login form, submitted to the address that the base gives it.
        String body = "j_username=manager1&j_password=secret";
        client.setRequest(new String[] { "POST " + MANAGER2 + "/j_security_check HTTP/1.1" + CRLF,
                "Host: localhost:" + getPort() + CRLF, "Cookie: JSESSIONID=" + client.getSessionId() + CRLF,
                "Content-Type: application/x-www-form-urlencoded" + CRLF,
                "Content-Length: " + body.getBytes(StandardCharsets.UTF_8).length + CRLF, "Connection: Close" + CRLF,
                CRLF, body });
        client.connect();
        client.processRequest(true);
        Assert.assertEquals(303, client.getStatusCode());
        String location = null;
        for (String header : client.getResponseHeaders()) {
            if (header.toLowerCase().startsWith("location:")) {
                location = header.substring("location:".length()).trim();
            }
        }
        Assert.assertEquals("Expected to return to the page of the application", route, location);

        client.disconnect();
    }


    /*
     * A page that is open when its session has ended notices it with its next request to the API. For that request
     * the container starts a new session and gives it two minutes, the time it allows for typing a password, and it
     * remembers the regular lifetime with the request it saved, to put it back after the login. The login page
     * replaces that saved request (the user is not sent back to an API address) and has to carry the lifetime over:
     * otherwise the session keeps the two minutes for good, and every pause on a page that does not poll ends it.
     */
    @Test
    public void testSessionGetsItsLifetimeBackAfterTheLogin() throws Exception {
        setup(false);
        Context manager2 = (Context) getTomcatInstance().getHost().findChild(MANAGER2);
        int regular = manager2.getSessionTimeout() * 60;
        Assert.assertTrue(regular > 120);

        // The login that starts with a request to the API, which is how the page notices that its session is gone.
        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");
        // The browser follows the redirect that answers the login. That is when the container puts the lifetime back.
        requestRaw(client, "GET", MANAGER2 + "/", 200);
        Assert.assertTrue(client.getResponseBody().contains("shell-main"));
        Session session = manager2.getManager().findSession(client.getSessionId());
        if (session == null) {
            // The session id changes at the login.
            Assert.assertEquals(1, manager2.getManager().findSessions().length);
            session = manager2.getManager().findSessions()[0];
        }
        Assert.assertNotNull(session.getPrincipal());
        Assert.assertEquals(regular, session.getMaxInactiveInterval());
        client.disconnect();
    }


    @Test
    public void testWrongPasswordShowsErrorPage() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();

        // Show the login page (establishes the session). It has the text of the error, not shown, and nothing
        // points at it.
        requestRaw(client, "GET", MANAGER2 + "/", 200);
        Assert.assertTrue(client.getResponseBody().contains("j_security_check"));
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("id=\"login-error\" hidden"));
        Assert.assertFalse(client.getResponseBody(), client.getResponseBody().contains("aria-describedby"));

        // Submit the login form with a bad password.
        String body = "j_username=manager1&j_password=wrong";
        client.setRequest(new String[] { "POST " + MANAGER2 + "/j_security_check HTTP/1.1" + CRLF,
                "Host: localhost:" + getPort() + CRLF, "Cookie: JSESSIONID=" + client.getSessionId() + CRLF,
                "Content-Type: application/x-www-form-urlencoded" + CRLF,
                "Content-Length: " + body.getBytes(StandardCharsets.UTF_8).length + CRLF, "Connection: Close" + CRLF,
                CRLF, body });
        client.connect();
        client.processRequest(true);

        // The error page is the login page with the error message shown.
        Assert.assertEquals(200, client.getStatusCode());
        Assert.assertTrue(client.getResponseBody().contains("j_security_check"));
        Assert.assertTrue(client.getResponseBody().contains("Sign in failed"));
        Assert.assertFalse(client.getResponseBody(), client.getResponseBody().contains("id=\"login-error\" hidden"));
        // The message is read with the field that has the focus when the page is shown. A message that is on the
        // page from the start is not read out by itself, and the focus is in the user name field at once: someone
        // who does not see the page was back at the form without a word about why.
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody()
                .contains("id=\"j_username\" name=\"j_username\" aria-describedby=\"login-error\""));

        client.disconnect();
    }


    @Test
    public void testWrongPasswordStaysUnauthenticated() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();

        // Establish a session via a protected resource.
        client.setRequest(new String[] { "GET " + MANAGER2 + "/api/info HTTP/1.1" + CRLF,
                "Host: localhost:" + getPort() + CRLF, "Connection: Close" + CRLF, CRLF });
        client.connect();
        client.processRequest(true);
        Assert.assertNotNull(client.getSessionId());

        // Submit the login form with a bad password.
        String body = "j_username=manager1&j_password=wrong";
        client.setRequest(new String[] { "POST " + MANAGER2 + "/j_security_check HTTP/1.1" + CRLF,
                "Host: localhost:" + getPort() + CRLF, "Cookie: JSESSIONID=" + client.getSessionId() + CRLF,
                "Content-Type: application/x-www-form-urlencoded" + CRLF,
                "Content-Length: " + body.getBytes(StandardCharsets.UTF_8).length + CRLF, "Connection: Close" + CRLF,
                CRLF, body });
        client.connect();
        client.processRequest(true);
        Assert.assertNotEquals(303, client.getStatusCode());

        // Still unauthenticated: API requests are forwarded to the login
        // page.
        client.setRequest(
                new String[] { "GET " + MANAGER2 + "/api/info HTTP/1.1" + CRLF, "Host: localhost:" + getPort() + CRLF,
                        "Cookie: JSESSIONID=" + client.getSessionId() + CRLF, "Connection: Close" + CRLF, CRLF });
        client.connect();
        client.processRequest(true);
        Assert.assertEquals(200, client.getStatusCode());
        Assert.assertTrue(client.getResponseBody().contains("j_security_check"));

        client.disconnect();
    }


    @Test
    public void testMutateWithoutCsrfTokenIsRejected() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");

        request(client, "POST", MANAGER2 + "/api/apps/testapp/stop?path=%2Ftestapp", null, "{}", 403);

        client.disconnect();
    }


    /*
     * A logout ends the session: who was signed in is asked to sign in again, by the pages and by the API, and a
     * request with the token of the ended session changes nothing.
     */
    @Test
    public void testLogoutEndsTheSession() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        request(client, "GET", MANAGER2 + "/api/apps", token, null, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"apps\""));
        Host host = getTomcatInstance().getHost();
        Context manager2 = (Context) host.findChild(MANAGER2);
        String session = client.getSessionId();
        Assert.assertNotNull(manager2.getManager().findSession(session));

        // The logout sends the browser to the first page ...
        requestRaw(client, "POST", MANAGER2 + "/logout", 303);
        Assert.assertNull(manager2.getManager().findSession(session));

        // ... which is the login page now, as it is for the API.
        client.setRequest(new String[] { "GET " + MANAGER2 + "/api/apps HTTP/1.1" + CRLF,
                "Host: localhost:" + getPort() + CRLF, "Cookie: JSESSIONID=" + session + CRLF,
                "X-CSRF-Token: " + token + CRLF, "Connection: Close" + CRLF, CRLF });
        client.connect();
        client.processRequest(true);
        Assert.assertEquals(200, client.getStatusCode());
        Assert.assertTrue(client.getResponseBody().contains("j_security_check"));
        Assert.assertFalse(client.getResponseBody().contains("\"apps\""));

        // And a change with what is left of the session is not made.
        client.setRequest(new String[] { "POST " + MANAGER2 + "/api/apps/testapp/stop?path=%2Ftestapp HTTP/1.1" + CRLF,
                "Host: localhost:" + getPort() + CRLF, "Cookie: JSESSIONID=" + session + CRLF,
                "X-CSRF-Token: " + token + CRLF, "Content-Type: application/json" + CRLF, "Content-Length: 2" + CRLF,
                "Connection: Close" + CRLF, CRLF, "{}" });
        client.connect();
        client.processRequest(true);
        Assert.assertFalse(client.getResponseBody(), client.getResponseBody().contains("\"ok\":true"));
        Assert.assertTrue(host.findChild(TESTAPP).getState().isAvailable());

        client.disconnect();
    }


    /*
     * Every request that changes something needs the token of its own session. One without a token, with a token
     * that is made up, with the token of another session or with the token of the session before a new login is
     * refused, whatever its method, and changes nothing.
     */
    @Test
    public void testEveryChangeNeedsTheTokenOfItsSession() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        Host host = getTomcatInstance().getHost();
        String stop = MANAGER2 + "/api/apps/testapp/stop?path=%2Ftestapp";

        // The token can also be asked for
        request(client, "GET", MANAGER2 + "/api/csrf", null, null, 200);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"token\":\"" + token + "\""));
        Assert.assertEquals(token, getCsrfToken(client));

        request(client, "POST", stop, "0123456789abcdef0123456789abcdef", "{}", 403);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"error\":\"CSRF\""));

        SimpleHttpClient other = new TestClient();
        other.setPort(getPort());
        other.connect();
        String tokenOfTheOther = loginAndGetToken(other, "manager1");
        Assert.assertNotEquals(token, tokenOfTheOther);
        request(client, "POST", stop, tokenOfTheOther, "{}", 403);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"error\":\"CSRF\""));

        request(client, "DELETE", MANAGER2 + "/api/apps/testapp?path=%2Ftestapp", null, null, 403);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"error\":\"CSRF\""));
        request(client, "PUT", MANAGER2 + "/api/apps/deploy?path=%2Fput", null, "{}", 403);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"error\":\"CSRF\""));
        Assert.assertTrue(host.findChild(TESTAPP).getState().isAvailable());
        Assert.assertNull(host.findChild("/put"));

        // After a logout and a new login in the same browser, the token of before is not the token any more
        requestRaw(client, "POST", MANAGER2 + "/logout", 303);
        String tokenOfTheNewLogin = loginAndGetToken(client, "manager1");
        Assert.assertNotEquals(token, tokenOfTheNewLogin);
        request(client, "POST", stop, token, "{}", 403);
        Assert.assertTrue(host.findChild(TESTAPP).getState().isAvailable());
        request(client, "POST", stop, tokenOfTheNewLogin, "{}", 200);
        Assert.assertFalse(host.findChild(TESTAPP).getState().isAvailable());
        request(client, "POST", MANAGER2 + "/api/apps/testapp/start?path=%2Ftestapp", tokenOfTheNewLogin, "{}", 200);

        client.disconnect();
        other.disconnect();
    }


    /*
     * A request that changes something sends no body, JSON, or the parts of an upload. A body of another kind was
     * taken as if it were JSON, or not seen at all: the server reads a form body as the parameters of the request,
     * and the servlet then finds nothing and does nothing, or the wrong thing, without a word (a tool that sends a
     * form unless it is told otherwise is all it takes). It is also the only kind of body that a page of another site
     * can make a browser send without asking first.
     */
    @Test
    public void testBodyOfAChangeIsJson() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");
        Host host = getTomcatInstance().getHost();
        String stop = MANAGER2 + "/api/apps/testapp/stop?path=%2Ftestapp";

        for (String type : new String[] { "text/plain", "application/x-www-form-urlencoded", null }) {
            send(client, token, stop, type, "{}", 415);
            Assert.assertTrue(type + ": " + client.getResponseBody(),
                    client.getResponseBody().contains("\"error\":\"UNSUPPORTED_MEDIA_TYPE\""));
            // The answer says what to send
            Assert.assertTrue(type + ": " + client.getResponseBody(),
                    client.getResponseBody().contains("application/json"));
            Assert.assertTrue(type, host.findChild(TESTAPP).getState().isAvailable());
        }
        // A kind that is named without a body is not what this API reads either
        send(client, token, stop, "text/plain", null, 415);
        Assert.assertTrue(host.findChild(TESTAPP).getState().isAvailable());

        // JSON, however it is spelled and with its character set, and no body at all
        send(client, token, stop, "Application/JSON; charset=UTF-8", "{}", 200);
        Assert.assertFalse(host.findChild(TESTAPP).getState().isAvailable());
        send(client, token, MANAGER2 + "/api/apps/testapp/start?path=%2Ftestapp", null, null, 200);
        Assert.assertTrue(host.findChild(TESTAPP).getState().isAvailable());

        client.disconnect();
    }


    /*
     * A request whose session has ended, with a body too large for the server to keep until after the login (4 KiB,
     * which a save of the logging configuration easily has), is refused by the server with the status of a missing
     * role, and the page told the administrator that the account lacks the role. Nobody is signed in: the answer
     * says that, with the status that sends the page to the login.
     */
    @Test
    public void testEndedSessionWithALargeBodyIsNotAMissingRole() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        StringBuilder large = new StringBuilder("{\"name\":\"large.test\",\"aliases\":\"");
        while (large.length() < 6000) {
            large.append("a.large.test,");
        }
        large.append("b.large.test\"}");

        request(client, "POST", MANAGER2 + "/api/hosts", "0123456789abcdef0123456789abcdef", large.toString(), 401);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"error\":\"UNAUTHENTICATED\""));
        Assert.assertNull(getTomcatInstance().getEngine().findChild("large.test"));

        client.disconnect();
    }


    /*
     * A logout is a request that changes something, and a browser makes a GET for a link, a picture or a page it
     * loads ahead: a GET of the logout address leads to the first page and leaves the session alone.
     */
    @Test
    public void testLogoutIsNotDoneByAGet() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        requestRaw(client, "GET", MANAGER2 + "/logout", 303);
        request(client, "GET", MANAGER2 + "/api/apps", token, null, 200);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"apps\""));

        client.disconnect();
    }


    /*
     * The page to return to after the login is the address that was asked for, whole: with the encoded characters of
     * a name, and with what follows the question mark. The address was kept in its encoded form where the server
     * compares the decoded one, so that the request after the login was not recognised as the one that was kept (it
     * stayed with the session for good), and the part after the question mark was dropped.
     */
    @Test
    public void testLoginReturnsToAnAddressWithEncodedCharactersAndAQuery() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String page = MANAGER2 + "/apps/localhost/my%20app?tab=sessions";

        requestRaw(client, "GET", page, 200);
        Assert.assertTrue(client.getResponseBody().contains("j_security_check"));
        String body = "j_username=manager1&j_password=secret";
        client.setRequest(new String[] { "POST " + MANAGER2 + "/j_security_check HTTP/1.1" + CRLF,
                "Host: localhost:" + getPort() + CRLF, "Cookie: JSESSIONID=" + client.getSessionId() + CRLF,
                "Content-Type: application/x-www-form-urlencoded" + CRLF, "Content-Length: " + body.length() + CRLF,
                "Connection: Close" + CRLF, CRLF, body });
        client.connect();
        client.processRequest(true);
        Assert.assertEquals(303, client.getStatusCode());
        String location = null;
        for (String header : client.getResponseHeaders()) {
            if (header.toLowerCase().startsWith("location:")) {
                location = header.substring("location:".length()).trim();
            }
        }
        Assert.assertEquals(page, location);

        requestRaw(client, "GET", page, 200);
        Assert.assertTrue(client.getResponseBody().contains("shell-main"));
        Context manager2 = (Context) getTomcatInstance().getHost().findChild(MANAGER2);
        Session session = manager2.getManager().findSession(client.getSessionId());
        Assert.assertNotNull(session);
        Assert.assertNull("The request that was kept for the login is still with the session",
                session.getNote(org.apache.catalina.authenticator.Constants.FORM_REQUEST_NOTE));

        client.disconnect();
    }


    /*
     * A session that nobody has signed in to is there for the login, and for as long as a login takes: the two
     * minutes that the server gives to the sessions it starts for a login itself. The ones that the login page
     * started lived the half hour of a signed-in session, one for every visitor of the login page. And a session is
     * named by its cookie, not by the address: an id in an address is in the history, in the logs, and in the
     * address that a link carries to the next site.
     */
    @Test
    public void testSessionBeforeTheLoginIsShortAndNotNamedInAddresses() throws Exception {
        setup(false);
        Context manager2 = (Context) getTomcatInstance().getHost().findChild(MANAGER2);
        int regular = manager2.getSessionTimeout() * 60;

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        // The login page, for a page of the application
        requestRaw(client, "GET", MANAGER2 + "/hosts", 200);
        Assert.assertTrue(client.getResponseBody().contains("j_security_check"));
        Session session = manager2.getManager().findSession(client.getSessionId());
        Assert.assertNotNull(session);
        Assert.assertNull(session.getPrincipal());
        Assert.assertTrue(String.valueOf(session.getMaxInactiveInterval()), session.getMaxInactiveInterval() <= 120);

        // After the login it has the lifetime of a session of the application
        String body = "j_username=manager1&j_password=secret";
        client.setRequest(new String[] { "POST " + MANAGER2 + "/j_security_check HTTP/1.1" + CRLF,
                "Host: localhost:" + getPort() + CRLF, "Cookie: JSESSIONID=" + client.getSessionId() + CRLF,
                "Content-Type: application/x-www-form-urlencoded" + CRLF, "Content-Length: " + body.length() + CRLF,
                "Connection: Close" + CRLF, CRLF, body });
        client.connect();
        client.processRequest(true);
        Assert.assertEquals(303, client.getStatusCode());
        requestRaw(client, "GET", MANAGER2 + "/hosts", 200);
        Assert.assertTrue(client.getResponseBody().contains("shell-main"));
        Assert.assertEquals(1, manager2.getManager().findSessions().length);
        session = manager2.getManager().findSessions()[0];
        Assert.assertNotNull(session.getPrincipal());
        Assert.assertEquals(regular, session.getMaxInactiveInterval());

        // The id of the session in an address opens nothing
        client.setRequest(new String[] {
                "GET " + MANAGER2 + "/api/info;jsessionid=" + session.getIdInternal() + " HTTP/1.1" + CRLF,
                "Host: localhost:" + getPort() + CRLF, "Connection: Close" + CRLF, CRLF });
        client.connect();
        client.processRequest(true);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("j_security_check"));

        client.disconnect();
    }


    private void send(SimpleHttpClient client, String token, String path, String contentType, String body,
            int expectedStatus) throws Exception {
        StringBuilder request = new StringBuilder();
        request.append("POST ").append(path).append(" HTTP/1.1").append(CRLF);
        request.append("Host: localhost:").append(getPort()).append(CRLF);
        request.append("Cookie: JSESSIONID=").append(client.getSessionId()).append(CRLF);
        request.append("X-CSRF-Token: ").append(token).append(CRLF);
        if (contentType != null) {
            request.append("Content-Type: ").append(contentType).append(CRLF);
        }
        if (body != null) {
            request.append("Content-Length: ").append(body.length()).append(CRLF);
        }
        request.append("Connection: Close").append(CRLF).append(CRLF);
        if (body != null) {
            request.append(body);
        }
        client.setRequest(new String[] { request.toString() });
        client.connect();
        client.processRequest(true);
        Assert.assertEquals(client.getResponseBody(), expectedStatus, client.getStatusCode());
    }
}
