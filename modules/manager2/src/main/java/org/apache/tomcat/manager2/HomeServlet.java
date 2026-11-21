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

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.catalina.ContainerServlet;
import org.apache.catalina.Context;
import org.apache.catalina.Wrapper;


/**
 * Serves the SPA entry point and the SPA deep-link routes (e.g. {@code /apps}, {@code /hosts}, {@code /monitoring},
 * {@code /diagnostics}) which have no server-side resource of their own.
 * <p>
 * Unauthenticated visitors are forwarded to the login page. Authenticated users get the SPA shell (rendered from
 * {@code /index.html}, with the {@code <base>} element injected) so that the browser keeps the requested URL (deep
 * links survive a reload), unless their account has no role that the API asks for: they get the "access denied" page
 * (403), because the shell would show them nothing. Rendering the shell as a template - instead of forwarding to the static file - is what
 * makes multi-segment deep links (e.g. {@code /apps/localhost/myapp}) work: without a base element the browser would
 * resolve the shell's relative asset URLs against the deep path.
 * <p>
 * The SPA shell itself is deliberately <em>not</em> protected with a security constraint: a constraint on {@code /}
 * would match every request in the context (including the CSS and JS that the login page needs) and would poison the
 * FORM authentication "saved request" with asset URLs. Access control for the data is enforced by the constraints on
 * {@code /api/*}.
 */
public class HomeServlet extends HttpServlet implements ContainerServlet {


    private static final long serialVersionUID = 1L;

    /**
     * The request the shell makes before it shows anything: who is signed in, and to which server.
     */
    private static final String FIRST_REQUEST = "/api/info";

    private transient Wrapper wrapper = null;


    @Override
    public Wrapper getWrapper() {
        return wrapper;
    }


    @Override
    public void setWrapper(Wrapper wrapper) {
        this.wrapper = wrapper;
    }


    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {

        if (request.getServletPath().isEmpty() && !request.getRequestURI().endsWith("/")) {
            // The request targets the context root without a trailing slash
            // (e.g. /manager2). Redirect to the trailing-slash form so that
            // the browser resolves this application's relative URLs (CSS,
            // JS, images) against the context instead of the server root.
            // The mapper's own context root redirect
            // (Context#setMapperContextRootRedirectEnabled) cannot do this:
            // it only applies when no servlet is mapped to the context
            // root, but this servlet is (via the empty URL pattern, which
            // the mapper registers as the exact match "/").
            response.sendRedirect(request.getContextPath() + "/");
            return;
        }

        // The address of a page with a solidus at its end is that page. The browser is sent to the address without
        // it, which is the one the pages, the login and the links know.
        String page = request.getServletPath();
        if (request.getPathInfo() == null && page.length() > 1 && page.endsWith("/")) {
            String query = request.getQueryString();
            response.sendRedirect(request.getContextPath() + page.substring(0, page.length() - 1) +
                    (query == null ? "" : '?' + query));
            return;
        }

        if (request.getUserPrincipal() != null) {
            // The login checks the name and the password only, so an account without a role of this web
            // application signs in successfully. It cannot use the shell: the first request of the shell is refused,
            // and the shell shows nothing until that request is answered. Such an account is told that it has no
            // access, by the page that the other refused requests get.
            if (wrapper != null && !Api.mayCall((Context) wrapper.getParent(), FIRST_REQUEST, "GET",
                    request::isUserInRole)) {
                response.sendError(HttpServletResponse.SC_FORBIDDEN);
                return;
            }
            String template = Html.readTemplate(getServletContext(), "/index.html");
            if (template == null) {
                response.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                        Strings.manager(request).getString("manager2.shellMissing"));
                return;
            }
            Html.render(request, response, template);
        } else {
            request.getRequestDispatcher("/login").forward(request, response);
        }
    }


    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
    }
}
