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

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;

import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;


/**
 * Keeps the answers of the API in the form of the API. An answer is JSON, also when something goes wrong for which no
 * servlet has an answer: an address below {@code /api/} that is nothing, a method that a servlet does not take, an
 * exception that nothing caught. Left to the server, these were its HTML error pages, the last one with the stack
 * trace of the exception, which a client that reads JSON cannot read and should not be shown.
 * <p>
 * A request that the server refuses before it reaches this filter (an account without the role) is answered by the
 * {@link ErrorServlet}, in the same form.
 */
public class ApiErrorFilter implements Filter {

    private static final Log log = LogFactory.getLog(ApiErrorFilter.class);


    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {

        HttpServletRequest req = (HttpServletRequest) request;
        HttpServletResponse resp = (HttpServletResponse) response;

        try {
            chain.doFilter(request, new JsonErrors(req, resp));
        } catch (ServletException | RuntimeException e) {
            if (resp.isCommitted()) {
                // Part of another answer is on its way: there is nothing left to say.
                throw e;
            }
            log.error(Strings.manager().getString("manager2.apiException", req.getMethod(), req.getRequestURI()), e);
            resp.resetBuffer();
            Api.errorOfStatus(resp, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, req.getMethod());
        }
    }


    /**
     * A response whose errors are answers of the API. A servlet that does not handle a method, and the servlet that
     * serves the files of the web application for an address that is nothing, report an error to the server, which
     * then writes its page.
     */
    private static final class JsonErrors extends HttpServletResponseWrapper {

        private final HttpServletRequest request;

        JsonErrors(HttpServletRequest request, HttpServletResponse response) {
            super(response);
            this.request = request;
        }

        @Override
        public void sendError(int status) throws IOException {
            sendError(status, null);
        }

        @Override
        public void sendError(int status, String message) throws IOException {
            if (isCommitted()) {
                super.sendError(status, message);
                return;
            }
            resetBuffer();
            Api.errorOfStatus((HttpServletResponse) getResponse(), status, request.getMethod());
        }
    }
}
