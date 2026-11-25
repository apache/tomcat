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

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;


/**
 * Renders the 403 and 404 error pages. The pages are rendered from their templates (instead of being served as static
 * resources) so that a {@code <base>} element can be injected: error pages can be displayed at arbitrary URLs (the
 * browser keeps the URL of the failed request) and the relative link to the CSS would otherwise break.
 */
public class ErrorServlet extends HttpServlet {


    private static final long serialVersionUID = 1L;

    private static final String TEMPLATE_403 = "/error-403.html";
    private static final String TEMPLATE_404 = "/error-404.html";


    /**
     * The page, or the answer, for an error that the server has found. It is asked for with the method of the request
     * that failed, so it is the same for every method (as {@code doGet} it gave a second error, "method not
     * allowed", for anything but a GET).
     */
    @Override
    protected void service(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {

        int status = HttpServletResponse.SC_NOT_FOUND;
        Object errorStatus = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE);
        if (errorStatus instanceof Integer code) {
            status = code;
        } else {
            // Asked for by its own address (or by the address of a template), this is no page of the web
            // application: "not found", with the status of that. It answered 200.
            response.setStatus(status);
        }

        // An answer of the API is JSON also when the server refused the request before a filter or a servlet of the
        // API saw it, which is what happens to an account without the role.
        if (request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI) instanceof String address &&
                (address.equals(request.getContextPath() + "/api") ||
                        address.startsWith(request.getContextPath() + "/api/"))) {
            if (status == HttpServletResponse.SC_FORBIDDEN && request.getUserPrincipal() == null) {
                // Nobody is signed in, so this is not an account without the role. It is a request that the server
                // could not keep until after the login, because its body is larger than what it keeps: the
                // session ended, and the page sent what the administrator had typed. The status says what it is,
                // and sends the page to the login.
                Api.error(response, HttpServletResponse.SC_UNAUTHORIZED, "UNAUTHENTICATED",
                        Strings.sm().getString("manager2.unauthenticated"));
                return;
            }
            // The configuration, on a server that is without a jar that its servlet needs: the server cannot load
            // the servlet and answers "not found" for each of its addresses.
            if (status == HttpServletResponse.SC_NOT_FOUND &&
                    address.startsWith(request.getContextPath() + "/api/config") && Api.libraryMissing(response)) {
                return;
            }
            Api.errorOfStatus(response, status, request.getMethod());
            return;
        }

        String template = Html.readTemplate(getServletContext(),
                status == HttpServletResponse.SC_FORBIDDEN ? TEMPLATE_403 : TEMPLATE_404);
        if (template == null) {
            return; // Let the container render the default error page.
        }

        Html.render(request, response, template);
    }
}
