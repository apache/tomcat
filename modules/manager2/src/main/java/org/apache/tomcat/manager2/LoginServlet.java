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

import java.io.IOException;
import java.lang.reflect.Field;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.catalina.Context;
import org.apache.catalina.Session;
import org.apache.catalina.Valve;
import org.apache.catalina.authenticator.Constants;
import org.apache.catalina.authenticator.FormAuthenticator;
import org.apache.catalina.authenticator.SavedRequest;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.RequestFacade;
import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;


/**
 * Renders the login page (the FORM authentication {@code form-login-page}) and makes sure that a successful login
 * always sends the browser back to the SPA root.
 * <p>
 * FORM authentication remembers the request that triggered the redirect to the login page (the "saved request") and,
 * after a successful login, redirects the browser to it. That saved request is whatever the browser requested last
 * while unauthenticated - which, for a single-page application, is frequently a CSS or JS file or a JSON API call. To
 * keep the post-login redirect pointing at the application, the saved request is replaced with a GET of the context
 * root ({@code /}) every time the login page is rendered.
 * <p>
 * The {@code landingPage} of the {@link FormAuthenticator} is set as well, as a safety net for logins where no request
 * was saved at all.
 */
public class LoginServlet extends HttpServlet {


    private static final long serialVersionUID = 1L;

    private static final String TEMPLATE = "/login.html";

    /**
     * How long a session lives that is there for a login and has nobody signed in yet: what the authenticator of the
     * server gives to the sessions that it starts for a login.
     */
    private static final int LOGIN_SESSION_SECONDS = 120;
    private static final String APP_ROOT = "/";

    /**
     * The headers of the request for the login page that the request after the login is given (see
     * {@link #savedRequest}).
     */
    private static final List<String> KEPT_HEADERS = List.of("accept-language", "user-agent");

    private static final Log log = LogFactory.getLog(LoginServlet.class);

    private volatile boolean landingConfigured = false;

    // The servlet request chain ends in a RequestFacade (which wraps the
    // container Request but is not an HttpServletRequestWrapper). The
    // container Request is only reachable through this protected field, so
    // it is resolved once via reflection.
    private static final Field REQUEST_FACADE_REQUEST_FIELD = resolveRequestFacadeField();

    private static Field resolveRequestFacadeField() {
        try {
            Field field = RequestFacade.class.getDeclaredField("request");
            field.setAccessible(true);
            return field;
        } catch (NoSuchFieldException | RuntimeException e) {
            // The field is not there, or it may not be opened (a Tomcat this was not built for, or one on the module
            // path). The login page then says so, see renderLogin.
            return null;
        }
    }


    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        renderLogin(request, response);
    }


    /**
     * The form-error-page forward (after a failed login) keeps the POST method of the login form submission, so the
     * login page is rendered for POST requests as well.
     */
    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        renderLogin(request, response);
    }


    private void renderLogin(HttpServletRequest request, HttpServletResponse response) throws IOException {

        Request containerRequest = unwrap(request);

        if (containerRequest == null) {
            // Without the request of the container the session cannot be made ready for the login. The login form
            // was shown all the same, and every login then ended in "the time allowed for the login process has
            // been exceeded" (408), with nothing in the log that said why.
            log.error(Strings.manager().getString("manager2.loginUnavailable"));
            response.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    Strings.manager(request).getString("manager2.loginUnavailable"));
            return;
        }
        pointSavedRequestAtAppRoot(containerRequest);
        if (!landingConfigured) {
            setLandingPage(containerRequest);
        }

        String template = Html.readTemplate(getServletContext(), TEMPLATE);
        if (template == null) {
            response.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    Strings.manager(request).getString("manager2.loginTemplateMissing"));
            return;
        }
        if (request.getParameter("error") != null) {
            template = template.replace("id=\"login-error\" hidden", "id=\"login-error\"");
            // The message is tied to the field that has the focus when the page is shown, so that a screen reader
            // reads it with the field. A message that is on a page from the start is not read out by itself, and
            // the focus is in the user name field at once: who does not see the page was back at the form without
            // a word about why.
            template = template.replace("id=\"j_username\" name=\"j_username\"",
                    "id=\"j_username\" name=\"j_username\" aria-describedby=\"login-error\"");
        }
        Html.render(request, response, template);
    }


    /**
     * Normalize the FORM authentication saved request, if any, so that the post-login redirect lands in the
     * application.
     * <p>
     * When this servlet renders the login page on behalf of HomeServlet for an SPA route (the user's browser was on,
     * e.g., the Applications page when the session expired and re-navigated to that page, which the server then gated),
     * the forwarded request still carries the route URI and the saved request is pointed at that route, so that a
     * successful login returns the user to exactly the page they were on.
     * <p>
     * Otherwise, a saved request that already points at an SPA route is kept as-is and any other saved request (an API
     * call, a static asset, ...) is replaced with a GET of the SPA root.
     * <p>
     * A session is created (if the browser does not have one yet) so that the session cookie is issued with the login
     * page and the subsequent submission of the login form is tied to this session.
     */
    private void pointSavedRequestAtAppRoot(Request request) {
        Session session = request.getSessionInternal(true);
        // Record the current session ID. FormAuthenticator verifies the
        // session ID against this note during login and expires the session
        // when the note is missing (it is normally written when the
        // authenticator changes the session ID while forwarding to the
        // login page, which does not happen when this servlet renders the
        // login page on behalf of HomeServlet).
        session.setNote(Constants.SESSION_ID_NOTE, session.getIdInternal());

        String contextPath = request.getContextPath();

        // The saved request also carries the regular lifetime of the session. For a request without a session the
        // authenticator starts one that lives two minutes, the time it allows for the login, and puts the regular
        // lifetime back from the saved request after the login. A saved request that replaces the one of the
        // authenticator has to carry it over, or the session keeps the two minutes for good.
        Object note = session.getNote(Constants.FORM_REQUEST_NOTE);
        Integer lifetime = note instanceof SavedRequest previous ? previous.getOriginalMaxInactiveIntervalOptional()
                : null;
        // A session that this page has started itself, for a page of the application, gets the same: the time for
        // a login, and the regular lifetime back after it. It had the regular lifetime from the start, so that every
        // visitor of the login page left a session behind for half an hour.
        if (lifetime == null && session.getPrincipal() == null &&
                session.getMaxInactiveInterval() > LOGIN_SESSION_SECONDS) {
            lifetime = Integer.valueOf(session.getMaxInactiveInterval());
            session.setMaxInactiveInterval(LOGIN_SESSION_SECONDS);
        }

        // This login page was rendered for a page route (deep-link gate by
        // HomeServlet): point the saved request at that route so that a
        // successful login lands the user back on that page.
        String requestUri = request.getRequestURI();
        if (requestUri.startsWith(contextPath) && isSpaRoute(requestUri.substring(contextPath.length()))) {
            // The address as it was asked for, whole: with what follows its question mark, and in both of its
            // forms. The authenticator sends the browser to the encoded one after the login, and knows the request
            // that then arrives by the decoded one; kept as the encoded one in both places, an address with an
            // encoded character in it was never recognised, and stayed with the session.
            session.setNote(Constants.FORM_REQUEST_NOTE, savedRequest(request, requestUri,
                    request.getDecodedRequestURI(), request.getQueryString(), lifetime));
            return;
        }

        if (note instanceof SavedRequest saved && "GET".equals(saved.getMethod())) {
            String uri = saved.getRequestURI();
            if (uri != null && uri.startsWith(contextPath) && isSpaRoute(uri.substring(contextPath.length()))) {
                // Keep the saved request: it points at a page of this
                // application, so restoring it after login lands the user
                // back on that page.
                return;
            }
        }

        session.setNote(Constants.FORM_REQUEST_NOTE,
                savedRequest(request, contextPath + APP_ROOT, contextPath + APP_ROOT, null, lifetime));
    }


    /**
     * The request that the authenticator is to make of the one that follows a login: a GET of a page of this
     * application.
     * <p>
     * That request then has the headers and the languages that are put here, and no others. So it is given the
     * languages of the browser and its name, from the request for the login page: without them the first page after
     * a login was written in the language of the server and not of the browser, and had no user agent in the access
     * log.
     *
     * @param request                     the request for the login page
     * @param uri                         the address of the page, as it is sent
     * @param decodedUri                  the same address, decoded
     * @param queryString                 what follows the question mark, or {@code null}
     * @param originalMaxInactiveInterval the lifetime the session gets back after the login, or {@code null}
     *
     * @return the saved request
     */
    static SavedRequest savedRequest(Request request, String uri, String decodedUri, String queryString,
            Integer originalMaxInactiveInterval) {
        SavedRequest saved = new SavedRequest();
        saved.setMethod("GET");
        saved.setRequestURI(uri);
        saved.setDecodedRequestURI(decodedUri);
        saved.setQueryString(queryString);
        for (String name : KEPT_HEADERS) {
            Enumeration<String> values = request.getHeaders(name);
            while (values.hasMoreElements()) {
                saved.addHeader(name, values.nextElement());
            }
        }
        Enumeration<Locale> locales = request.getLocales();
        while (locales.hasMoreElements()) {
            saved.addLocale(locales.nextElement());
        }
        if (originalMaxInactiveInterval != null) {
            saved.setOriginalMaxInactiveInterval(originalMaxInactiveInterval.intValue());
        }
        return saved;
    }


    /**
     * The pages of the SPA, as its router knows them.
     */
    private static final Set<String> SPA_PAGES = Set.of("", "/", "/apps", "/hosts", "/configuration", "/monitoring",
            "/cluster", "/diagnostics", "/logs", "/access-log", "/users");


    /**
     * The routes that the SPA renders client-side and that HomeServlet serves as the application shell: its pages,
     * and the page of one application, {@code /apps/{host}/{path}}. Only these are remembered as the page to return
     * to after the login. HomeServlet answers everything below {@code /apps/}, so a request there that is not the
     * page of an application (an image or a style sheet that a page asked for by a relative address) must not take
     * that place: a successful login would lead to it.
     */
    private static boolean isSpaRoute(String path) {
        if (path == null) {
            return false;
        }
        if (SPA_PAGES.contains(path)) {
            return true;
        }
        if (!path.startsWith("/apps/")) {
            return false;
        }
        String[] segments = path.substring("/apps/".length()).split("/", -1);
        return segments.length == 2 && !segments[0].isEmpty() && !segments[1].isEmpty();
    }


    /**
     * Set the landing page of the FORM authenticator so that a successful login without a saved request still ends up
     * at the SPA root instead of a 400.
     */
    private void setLandingPage(Request request) {
        synchronized (this) {
            if (landingConfigured) {
                return;
            }
            Context context = request.getContext();
            if (context != null) {
                for (Valve valve : context.getPipeline().getValves()) {
                    if (valve instanceof FormAuthenticator formAuthenticator &&
                            formAuthenticator.getLandingPage() == null) {
                        formAuthenticator.setLandingPage(APP_ROOT);
                    }
                }
            }
            landingConfigured = true;
        }
    }


    /**
     * Unwrap the servlet request wrappers to reach the container request.
     *
     * @param request the servlet request
     *
     * @return the container request, or {@code null} if the chain does not end in one (should not happen in a standard
     *             Tomcat deployment)
     */
    private static Request unwrap(HttpServletRequest request) {
        HttpServletRequest current = request;
        int depth = 0;
        while (current instanceof HttpServletRequestWrapper wrapper) {
            current = (HttpServletRequest) wrapper.getRequest();
            if (++depth > 10) {
                return null;
            }
        }
        if (current instanceof Request containerRequest) {
            return containerRequest;
        }
        if (current instanceof RequestFacade && REQUEST_FACADE_REQUEST_FIELD != null) {
            try {
                return (Request) REQUEST_FACADE_REQUEST_FIELD.get(current);
            } catch (IllegalAccessException e) {
                return null;
            }
        }
        return null;
    }
}
