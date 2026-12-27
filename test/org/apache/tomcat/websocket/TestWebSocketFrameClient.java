/*
 *  Licensed to the Apache Software Foundation (ASF) under one or more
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
package org.apache.tomcat.websocket;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import jakarta.servlet.ServletContextEvent;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.websocket.ClientEndpointConfig;
import jakarta.websocket.ClientEndpointConfig.Configurator;
import jakarta.websocket.ContainerProvider;
import jakarta.websocket.DeploymentException;
import jakarta.websocket.HandshakeResponse;
import jakarta.websocket.OnMessage;
import jakarta.websocket.Session;
import jakarta.websocket.WebSocketContainer;
import jakarta.websocket.server.ServerContainer;
import jakarta.websocket.server.ServerEndpoint;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.authenticator.AuthenticatorBase;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.servlets.DefaultServlet;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.valves.ValveBase;
import org.apache.tomcat.util.buf.ByteChunk;
import org.apache.tomcat.util.descriptor.web.LoginConfig;
import org.apache.tomcat.util.descriptor.web.SecurityCollection;
import org.apache.tomcat.util.descriptor.web.SecurityConstraint;
import org.apache.tomcat.util.res.StringManager;
import org.apache.tomcat.websocket.TesterMessageCountClient.BasicText;
import org.apache.tomcat.websocket.TesterMessageCountClient.TesterEndpoint;
import org.apache.tomcat.websocket.TesterMessageCountClient.TesterProgrammaticEndpoint;
import org.apache.tomcat.websocket.server.WsContextListener;

public class TestWebSocketFrameClient extends WebSocketBaseTest {

    private static final String USER = "Aladdin";
    private static final String PWD = "open sesame";
    private static final String ROLE = "role";
    private static final String URI_PROTECTED = "/foo";

    private static final StringManager sm = StringManager.getManager(WsWebSocketContainer.class);

    // Challenges that the client cannot use
    private static final String UNSUPPORTED_SCHEME = "Negotiate";
    private static final String DIGEST_UNKNOWN_ALGORITHM =
            "Digest realm=\"test\", qop=\"auth\", nonce=\"abc\", algorithm=UNKNOWN";
    private static final String DIGEST_NO_QOP = "Digest realm=\"test\", nonce=\"abc\"";
    private static final String DIGEST_UNKNOWN_QOP = "Digest realm=\"test\", qop=\"unknown\", nonce=\"abc\"";

    @Test
    public void testConnectToServerEndpoint() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        // No file system docBase required
        Context ctx = getProgrammaticRootContext();
        ctx.addApplicationListener(TesterFirehoseServer.ConfigInline.class.getName());
        Tomcat.addServlet(ctx, "default", new DefaultServlet());
        ctx.addServletMapping("/", "default");

        tomcat.start();

        WebSocketContainer wsContainer = ContainerProvider.getWebSocketContainer();

        // BZ 62596
        ClientEndpointConfig clientEndpointConfig =
                ClientEndpointConfig.Builder.create().configurator(new Configurator() {
                    @Override
                    public void beforeRequest(Map<String,List<String>> headers) {
                        headers.put("Dummy",
                                Collections.singletonList(String.join("", Collections.nCopies(4000, "A"))));
                        super.beforeRequest(headers);
                    }
                }).build();

        Session wsSession = wsContainer.connectToServer(TesterProgrammaticEndpoint.class, clientEndpointConfig,
                new URI("ws://localhost:" + getPort() + TesterFirehoseServer.PATH));
        CountDownLatch latch = new CountDownLatch(TesterFirehoseServer.MESSAGE_COUNT);
        BasicText handler = new BasicText(latch, TesterFirehoseServer.MESSAGE);
        wsSession.addMessageHandler(handler);
        wsSession.getBasicRemote().sendText("Hello");

        System.out.println("Sent Hello message, waiting for data");

        // Ignore the latch result as the message count test below will tell us
        // if the right number of messages arrived
        handler.getLatch().await(TesterFirehoseServer.WAIT_TIME_MILLIS, TimeUnit.MILLISECONDS);

        Assert.assertEquals(TesterFirehoseServer.MESSAGE_COUNT, handler.getMessageCount());
    }

    @Test
    public void testConnectToRootEndpoint() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        // No file system docBase required
        Context ctx = getProgrammaticRootContext();
        ctx.addApplicationListener(TesterEchoServer.Config.class.getName());
        Tomcat.addServlet(ctx, "default", new DefaultServlet());
        ctx.addServletMapping("/", "default");
        Context ctx2 = tomcat.addContext("/foo", null);
        ctx2.addApplicationListener(TesterEchoServer.Config.class.getName());
        Tomcat.addServlet(ctx2, "default", new DefaultServlet());
        ctx2.addServletMapping("/", "default");

        tomcat.start();

        echoTester("", null);
        echoTester("/", null);
        // This will trigger a redirect so there will be 5 requests logged
        echoTester("/foo", null);
        echoTester("/foo/", null);
    }

    public void echoTester(String path, ClientEndpointConfig clientEndpointConfig) throws Exception {
        WebSocketContainer wsContainer = ContainerProvider.getWebSocketContainer();

        if (clientEndpointConfig == null) {
            clientEndpointConfig = ClientEndpointConfig.Builder.create().build();
        }
        // Increase default timeout from 5s to 10s to try and reduce errors on
        // CI systems.
        clientEndpointConfig.getUserProperties().put(Constants.IO_TIMEOUT_MS_PROPERTY, "10000");

        Session wsSession = wsContainer.connectToServer(TesterProgrammaticEndpoint.class, clientEndpointConfig,
                new URI("ws://localhost:" + getPort() + path));
        CountDownLatch latch = new CountDownLatch(1);
        BasicText handler = new BasicText(latch);
        wsSession.addMessageHandler(handler);
        wsSession.getBasicRemote().sendText("Hello");

        boolean latchResult = handler.getLatch().await(10, TimeUnit.SECONDS);
        Assert.assertTrue(latchResult);

        Queue<String> messages = handler.getMessages();
        Assert.assertEquals(1, messages.size());
        for (String message : messages) {
            Assert.assertEquals("Hello", message);
        }
        wsSession.close();
    }

    @Test
    public void testConnectToBasicEndpoint() throws Exception {
        doTestConnectToBasicEndpoint(null);
    }


    /*
     * RFC 9110, section 11.6.1. A field may hold more than one challenge.
     */
    @Test
    public void testConnectToBasicEndpointChallengesInOneField() throws Exception {
        doTestConnectToBasicEndpoint(new ChallengesValve(true, Arrays.asList(UNSUPPORTED_SCHEME), null, true));
    }


    @Test
    public void testConnectToBasicEndpointEmptyFirstField() throws Exception {
        doTestConnectToBasicEndpoint(new ChallengesValve(true, Arrays.asList(""), null, false));
    }


    private void doTestConnectToBasicEndpoint(ChallengesValve challengesValve) throws Exception {

        Tomcat tomcat = getTomcatInstance();
        Context ctx = tomcat.addContext(URI_PROTECTED, null);
        ctx.addApplicationListener(TesterEchoServer.Config.class.getName());
        Tomcat.addServlet(ctx, "default", new DefaultServlet());
        ctx.addServletMapping("/", "default");

        SecurityCollection collection = new SecurityCollection();
        collection.addPattern("/");
        String utf8User = "test";
        String utf8Pass = "123\u00A3"; // pound sign

        tomcat.addUser(utf8User, utf8Pass);
        tomcat.addRole(utf8User, ROLE);

        SecurityConstraint sc = new SecurityConstraint();
        sc.addAuthRole(ROLE);
        sc.addCollection(collection);
        ctx.addConstraint(sc);

        LoginConfig lc = new LoginConfig();
        lc.setAuthMethod("BASIC");
        ctx.setLoginConfig(lc);

        AuthenticatorBase basicAuthenticator = new org.apache.catalina.authenticator.BasicAuthenticator();
        if (challengesValve != null) {
            ctx.getPipeline().addValve(challengesValve);
        }
        ctx.getPipeline().addValve(basicAuthenticator);

        tomcat.start();

        ClientEndpointConfig clientEndpointConfig = ClientEndpointConfig.Builder.create().build();
        clientEndpointConfig.getUserProperties().put(Constants.WS_AUTHENTICATION_USER_NAME, utf8User);
        clientEndpointConfig.getUserProperties().put(Constants.WS_AUTHENTICATION_PASSWORD, utf8Pass);

        echoTester(URI_PROTECTED, clientEndpointConfig);
    }

    @Test
    public void testAuthenticatedWebSocketClosedWhenHttpSessionEndsWithoutRotatedSession() throws Exception {
        doTestAuthenticatedWebSocketClosedWhenHttpSessionEnds(false);
    }


    @Test
    public void testAuthenticatedWebSocketClosedWhenHttpSessionEndsWithRotatedSession() throws Exception {
        doTestAuthenticatedWebSocketClosedWhenHttpSessionEnds(true);
    }


    private void doTestAuthenticatedWebSocketClosedWhenHttpSessionEnds(boolean rotateSessionID) throws Exception {

        Tomcat tomcat = getTomcatInstance();
        Context ctx = tomcat.addContext(URI_PROTECTED, null);
        ctx.addApplicationListener(TesterEchoServer.Config.class.getName());
        Tomcat.addServlet(ctx, "default", new DefaultServlet());
        ctx.addServletMapping("/", "default");
        Tomcat.addServlet(ctx, "invalidate", new HttpServlet() {

            @Override
            protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
                req.getSession(false).invalidate();
            }
        });
        ctx.addServletMapping("/invalidate", "invalidate");
        Tomcat.addServlet(ctx, "changeSessionID", new HttpServlet() {

            @Override
            protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
                req.changeSessionId();
            }
        });
        ctx.addServletMapping("/changeSessionID", "changeSessionID");

        SecurityCollection collection = new SecurityCollection();
        collection.addPattern("/*");

        tomcat.addUser(USER, PWD);
        tomcat.addRole(USER, ROLE);

        SecurityConstraint sc = new SecurityConstraint();
        sc.addAuthRole(ROLE);
        sc.addCollection(collection);
        ctx.addConstraint(sc);

        LoginConfig lc = new LoginConfig();
        lc.setAuthMethod("BASIC");
        ctx.setLoginConfig(lc);

        AuthenticatorBase basicAuthenticator = new org.apache.catalina.authenticator.BasicAuthenticator();
        basicAuthenticator.setAlwaysUseSession(true);
        ctx.getPipeline().addValve(basicAuthenticator);

        tomcat.start();

        AtomicReference<String> sessionCookie = new AtomicReference<>();
        ClientEndpointConfig clientEndpointConfig =
                ClientEndpointConfig.Builder.create().configurator(new Configurator() {

                    @Override
                    public void afterResponse(HandshakeResponse hr) {
                        List<String> cookies = hr.getHeaders().get("Set-Cookie");
                        if (cookies != null) {
                            for (String cookie : cookies) {
                                if (cookie.startsWith("JSESSIONID=")) {
                                    sessionCookie.set(cookie.split(";", 2)[0]);
                                    break;
                                }
                            }
                        }
                    }
                }).build();
        clientEndpointConfig.getUserProperties().put(Constants.WS_AUTHENTICATION_USER_NAME, USER);
        clientEndpointConfig.getUserProperties().put(Constants.WS_AUTHENTICATION_PASSWORD, PWD);

        WebSocketContainer wsContainer = ContainerProvider.getWebSocketContainer();
        Session wsSession = wsContainer.connectToServer(TesterProgrammaticEndpoint.class, clientEndpointConfig,
                new URI("ws://localhost:" + getPort() + URI_PROTECTED + TesterEchoServer.Config.PATH_BASIC));

        CountDownLatch messageLatch = new CountDownLatch(1);
        BasicText handler = new BasicText(messageLatch);
        wsSession.addMessageHandler(handler);
        wsSession.getBasicRemote().sendText("Hello");
        Assert.assertTrue(messageLatch.await(10, TimeUnit.SECONDS));
        Assert.assertEquals("Hello", handler.getMessages().poll());

        if (rotateSessionID) {
            Assert.assertNotNull(sessionCookie.get());
            Map<String,List<String>> requestHeaders = new HashMap<>();
            requestHeaders.put("Cookie", List.of(sessionCookie.get()));
            Map<String,List<String>> responseHeaders = new HashMap<>();
            int status = getUrl("http://localhost:" + getPort() + URI_PROTECTED + "/changeSessionID", new ByteChunk(),
                    requestHeaders, responseHeaders);
            List<String> cookies = responseHeaders.get("Set-Cookie");
            Assert.assertNotNull(cookies);
            Assert.assertEquals(1, cookies.size());
            sessionCookie.set(cookies.get(0).split(";", 2)[0]);
            Assert.assertEquals(HttpServletResponse.SC_OK, status);

            // CyclicBarrier would be cleaner but that requires a larger refactoring
            wsSession.removeMessageHandler(handler);
            CountDownLatch messageLatch2 = new CountDownLatch(1);
            BasicText handler2 = new BasicText(messageLatch2);
            wsSession.addMessageHandler(handler2);
            wsSession.getBasicRemote().sendText("Hello");
            Assert.assertTrue(messageLatch2.await(10, TimeUnit.SECONDS));
            Assert.assertEquals("Hello", handler2.getMessages().poll());
        }

        CountDownLatch closeLatch = new CountDownLatch(1);
        TesterEndpoint endpoint = (TesterEndpoint) wsSession.getUserProperties().get("endpoint");
        endpoint.setLatch(closeLatch);

        Assert.assertNotNull(sessionCookie.get());
        Map<String,List<String>> requestHeaders = new HashMap<>();
        requestHeaders.put("Cookie", List.of(sessionCookie.get()));
        int status = getUrl("http://localhost:" + getPort() + URI_PROTECTED + "/invalidate", new ByteChunk(),
                requestHeaders, null);
        Assert.assertEquals(HttpServletResponse.SC_OK, status);

        Assert.assertTrue(closeLatch.await(10, TimeUnit.SECONDS));
        // Account for a timing window
        int i = 0;
        while (wsSession.isOpen() && i < 100) {
            Thread.sleep(50);
        }
        Assert.assertFalse(wsSession.isOpen());
    }


    @Test
    public void testConnectToDigestEndpoint() throws Exception {
        doTestConnectToDigestEndpoint(null, null);
    }


    @Test
    public void testConnectToDigestEndpointSha512256() throws Exception {
        doTestConnectToDigestEndpoint("SHA-512-256", null);
    }


    @Test
    public void testConnectToDigestEndpointFirstChallengesUnsupported() throws Exception {
        doTestConnectToDigestEndpoint(null,
                new ChallengesValve(true, Arrays.asList(UNSUPPORTED_SCHEME, DIGEST_UNKNOWN_ALGORITHM), null, false));
    }


    /*
     * As testConnectToDigestEndpointFirstChallengesUnsupported() but all of the challenges are in one field.
     */
    @Test
    public void testConnectToDigestEndpointChallengesInOneField() throws Exception {
        doTestConnectToDigestEndpoint(null,
                new ChallengesValve(true, Arrays.asList(UNSUPPORTED_SCHEME, DIGEST_UNKNOWN_ALGORITHM), null, true));
    }


    /*
     * The parameters of a challenge that follows in the same field are not parameters of the DIGEST challenge. The
     * realm of the BASIC challenge used to replace the realm of the DIGEST challenge.
     */
    @Test
    public void testConnectToDigestEndpointBasicChallengeInSameField() throws Exception {
        doTestConnectToDigestEndpoint(null,
                new ChallengesValve(true, null, Arrays.asList("Basic realm=\"other\""), true));
    }


    @Test
    public void testConnectToDigestEndpointEmptyFirstField() throws Exception {
        doTestConnectToDigestEndpoint(null, new ChallengesValve(true, Arrays.asList(""), null, false));
    }


    /*
     * The first challenge that is supported is used, not the last. The server only accepts DIGEST so the connection
     * fails if the client uses the BASIC challenge.
     */
    @Test
    public void testConnectToDigestEndpointBasicChallengeLast() throws Exception {
        doTestConnectToDigestEndpoint(null,
                new ChallengesValve(true, null, Arrays.asList("Basic realm=\"test\""), false));
    }


    /*
     * If none of the schemes are supported, the first one is reported.
     */
    @Test
    public void testConnectAllSchemesUnsupported() throws Exception {
        DeploymentException e = connectToDigestEndpointExpectingFailure(
                new ChallengesValve(false, Arrays.asList(UNSUPPORTED_SCHEME, "NTLM"), null, false));

        // The expected message is looked up so the check does not depend on the locale
        Assert.assertEquals(sm.getString("wsWebSocketContainer.unsupportedAuthScheme",
                Integer.valueOf(HttpServletResponse.SC_UNAUTHORIZED), UNSUPPORTED_SCHEME), e.getMessage());
    }


    /*
     * If the schemes are supported but none of the challenges can be used, the first failure is reported.
     */
    @Test
    public void testConnectAllChallengesFail() throws Exception {
        DeploymentException e = connectToDigestEndpointExpectingFailure(
                new ChallengesValve(false, Arrays.asList(DIGEST_NO_QOP, DIGEST_UNKNOWN_QOP), null, false));

        Assert.assertTrue(String.valueOf(e.getCause()), e.getCause() instanceof AuthenticationException);
        Assert.assertEquals(sm.getString("digestAuthenticator.noQop"), e.getCause().getMessage());
    }


    /*
     * A challenge that could not be used says more about the failure than a scheme that is not supported, wherever it
     * appears in the list.
     */
    @Test
    public void testConnectFailureReportedBeforeUnsupportedScheme() throws Exception {
        DeploymentException e = connectToDigestEndpointExpectingFailure(
                new ChallengesValve(false, Arrays.asList(UNSUPPORTED_SCHEME, DIGEST_NO_QOP), null, false));

        Assert.assertTrue(String.valueOf(e.getCause()), e.getCause() instanceof AuthenticationException);
        Assert.assertEquals(sm.getString("digestAuthenticator.noQop"), e.getCause().getMessage());
    }


    /*
     * A response with fields that are all empty has no challenge.
     */
    @Test
    public void testConnectNoChallenges() throws Exception {
        DeploymentException e = connectToDigestEndpointExpectingFailure(
                new ChallengesValve(false, Arrays.asList("", ""), null, false));

        Assert.assertEquals(sm.getString("wsWebSocketContainer.missingAuthenticateHeader",
                Integer.toString(HttpServletResponse.SC_UNAUTHORIZED), "WWW-Authenticate"), e.getMessage());
    }


    private void doTestConnectToDigestEndpoint(String algorithms, ChallengesValve challengesValve) throws Exception {
        echoTester(URI_PROTECTED, startDigestEndpoint(algorithms, challengesValve));
    }


    private DeploymentException connectToDigestEndpointExpectingFailure(ChallengesValve challengesValve)
            throws Exception {
        ClientEndpointConfig clientEndpointConfig = startDigestEndpoint(null, challengesValve);
        WebSocketContainer wsContainer = ContainerProvider.getWebSocketContainer();
        try {
            wsContainer.connectToServer(TesterProgrammaticEndpoint.class, clientEndpointConfig,
                    new URI("ws://localhost:" + getPort() + URI_PROTECTED));
        } catch (DeploymentException e) {
            return e;
        }
        Assert.fail("The connection was established");
        return null;
    }


    /*
     * Starts Tomcat with an endpoint protected by DIGEST authentication and returns the configuration for a client that
     * has the credentials to connect to it.
     */
    private ClientEndpointConfig startDigestEndpoint(String algorithms, ChallengesValve challengesValve)
            throws Exception {

        Tomcat tomcat = getTomcatInstance();
        Context ctx = tomcat.addContext(URI_PROTECTED, null);
        ctx.addApplicationListener(TesterEchoServer.Config.class.getName());
        Tomcat.addServlet(ctx, "default", new DefaultServlet());
        ctx.addServletMapping("/", "default");

        SecurityCollection collection = new SecurityCollection();
        collection.addPattern("/*");

        tomcat.addUser(USER, PWD);
        tomcat.addRole(USER, ROLE);

        SecurityConstraint sc = new SecurityConstraint();
        sc.addAuthRole(ROLE);
        sc.addCollection(collection);
        ctx.addConstraint(sc);

        LoginConfig lc = new LoginConfig();
        lc.setAuthMethod("DIGEST");
        ctx.setLoginConfig(lc);

        org.apache.catalina.authenticator.DigestAuthenticator digestAuthenticator =
                new org.apache.catalina.authenticator.DigestAuthenticator();
        if (algorithms != null) {
            digestAuthenticator.setAlgorithms(algorithms);
        }
        if (challengesValve != null) {
            ctx.getPipeline().addValve(challengesValve);
        }
        ctx.getPipeline().addValve(digestAuthenticator);

        tomcat.start();

        ClientEndpointConfig clientEndpointConfig = ClientEndpointConfig.Builder.create().build();
        clientEndpointConfig.getUserProperties().put(Constants.WS_AUTHENTICATION_USER_NAME, USER);
        clientEndpointConfig.getUserProperties().put(Constants.WS_AUTHENTICATION_PASSWORD, PWD);

        return clientEndpointConfig;
    }


    /*
     * RFC 3986, section 2.4. The components of the target of a redirect must not be decoded and encoded again.
     */
    @Test
    public void testRedirectHttpLocationKeepsEncoding() throws Exception {
        doTestRedirectKeepsEncoding("http", "/info/q?token=a%2Bb%26c%3D1");
    }


    @Test
    public void testRedirectWsLocationKeepsEncoding() throws Exception {
        doTestRedirectKeepsEncoding("ws", "/info/q?token=a%2Bb%26c%3D1");
    }


    @Test
    public void testRedirectHttpLocationKeepsPathEncoding() throws Exception {
        doTestRedirectKeepsEncoding("http", "/info/a%2Fb?x=1");
    }


    @Test
    public void testRedirectWsLocationKeepsPathEncoding() throws Exception {
        doTestRedirectKeepsEncoding("ws", "/info/a%2Fb?x=1");
    }


    private void doTestRedirectKeepsEncoding(String locationScheme, String target) throws Exception {
        Tomcat tomcat = getTomcatInstance();
        // Accept an encoded solidus in the path of the redirect target
        tomcat.getConnector().setEncodedSolidusHandling("passthrough");
        // No file system docBase required
        Context ctx = getProgrammaticRootContext();
        ctx.addApplicationListener(RequestInfoConfig.class.getName());
        Tomcat.addServlet(ctx, "redirect", new HttpServlet() {

            private static final long serialVersionUID = 1L;

            @Override
            protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
                resp.setStatus(HttpServletResponse.SC_FOUND);
                resp.setHeader("Location", locationScheme + "://localhost:" + getPort() + target);
            }
        });
        ctx.addServletMapping("/redirect", "redirect");
        // The WebSocket filter only applies to mapped requests
        Tomcat.addServlet(ctx, "default", new DefaultServlet());
        ctx.addServletMapping("/", "default");

        tomcat.start();

        WebSocketContainer wsContainer = ContainerProvider.getWebSocketContainer();
        Session wsSession = wsContainer.connectToServer(TesterProgrammaticEndpoint.class,
                ClientEndpointConfig.Builder.create().build(), new URI("ws://localhost:" + getPort() + "/redirect"));
        CountDownLatch latch = new CountDownLatch(1);
        BasicText handler = new BasicText(latch);
        wsSession.addMessageHandler(handler);
        wsSession.getBasicRemote().sendText("Hello");

        Assert.assertTrue(latch.await(10, TimeUnit.SECONDS));
        Assert.assertEquals(target, handler.getMessages().poll());
        wsSession.close();
    }


    public static class RequestInfoConfig extends WsContextListener {

        @Override
        public void contextInitialized(ServletContextEvent sce) {
            super.contextInitialized(sce);
            ServerContainer sc = (ServerContainer) sce.getServletContext().getAttribute(
                    org.apache.tomcat.websocket.server.Constants.SERVER_CONTAINER_SERVLET_CONTEXT_ATTRIBUTE);
            try {
                sc.addEndpoint(RequestInfo.class);
            } catch (DeploymentException e) {
                throw new IllegalStateException(e);
            }
        }
    }


    /*
     * Replies with the path and query of the URI the connection was opened with, as sent.
     */
    @ServerEndpoint("/info/{p}")
    public static class RequestInfo {

        @OnMessage
        public String onMessage(Session session, @SuppressWarnings("unused") String msg) {
            URI uri = session.getRequestURI();
            return uri.getRawPath() + "?" + uri.getRawQuery();
        }
    }


    /*
     * Changes the challenges in a 401 response. The challenges added by the authenticator are either kept, between the
     * challenges to send first and the challenges to send last, or removed. The challenges are sent in a field each or
     * all in one field.
     */
    private static class ChallengesValve extends ValveBase {

        private final boolean keepAuthenticatorChallenges;
        private final List<String> first;
        private final List<String> last;
        private final boolean oneField;

        ChallengesValve(boolean keepAuthenticatorChallenges, List<String> first, List<String> last, boolean oneField) {
            this.keepAuthenticatorChallenges = keepAuthenticatorChallenges;
            this.first = first == null ? Collections.emptyList() : first;
            this.last = last == null ? Collections.emptyList() : last;
            this.oneField = oneField;
        }

        @Override
        public void invoke(Request request, Response response) throws IOException, ServletException {
            getNext().invoke(request, response);
            if (response.getStatus() == HttpServletResponse.SC_UNAUTHORIZED) {
                List<String> challenges = new ArrayList<>(first);
                if (keepAuthenticatorChallenges) {
                    challenges.addAll(response.getHeaders("WWW-Authenticate"));
                }
                challenges.addAll(last);
                if (oneField) {
                    response.setHeader("WWW-Authenticate", String.join(", ", challenges));
                } else {
                    response.setHeader("WWW-Authenticate", challenges.get(0));
                    for (int i = 1; i < challenges.size(); i++) {
                        response.addHeader("WWW-Authenticate", challenges.get(i));
                    }
                }
            }
        }
    }
}
