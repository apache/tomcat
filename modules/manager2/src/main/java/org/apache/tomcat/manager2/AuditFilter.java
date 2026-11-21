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

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;


/**
 * The audit log of the Manager2 API. For every request that changes something (anything but GET, HEAD, OPTIONS and
 * TRACE) one line is written, at INFO, to the logger of this class: who made the request and from which address, what
 * was asked for (the method and the address of the request, with its query), what it was about as far as the servlet
 * said (see {@link Audit}), and how it ended (the status, and the code of the error if there was one). Requests that
 * are refused are written as well, also those that the CSRF filter turns away, so this filter comes before it.
 * <p>
 * The line never has a value that can be a secret. The address of the request is written as it was sent, encoded, and
 * every other part is cleaned of control characters, so that a name cannot start a line of its own in the log. The
 * text is in the language of the server, not of the client, as the log is read by who runs the server.
 */
public class AuditFilter implements Filter {

    private final Log log = LogFactory.getLog(AuditFilter.class); // must not be static


    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {

        HttpServletRequest req = (HttpServletRequest) request;
        if (CsrfFilter.isSafeMethod(req.getMethod())) {
            chain.doFilter(request, response);
            return;
        }

        Audit.begin();
        boolean answered = false;
        try {
            chain.doFilter(request, response);
            answered = true;
        } finally {
            Audit audit = Audit.end();
            log.info(line(req, (HttpServletResponse) response, audit, answered));
        }
    }


    private static String line(HttpServletRequest request, HttpServletResponse response, Audit audit,
            boolean answered) {
        String target = request.getRequestURI().substring(request.getContextPath().length());
        if (request.getQueryString() != null) {
            target = target + '?' + request.getQueryString();
        }
        StringBuilder details = new StringBuilder();
        String outcome;
        if (answered) {
            outcome = String.valueOf(response.getStatus());
        } else {
            outcome = Strings.manager().getString("manager2.auditException");
        }
        if (audit != null) {
            for (String detail : audit.getDetails()) {
                details.append(details.isEmpty() ? " (" : ", ").append(detail);
            }
            if (!details.isEmpty()) {
                details.append(')');
            }
            if (answered && audit.getErrorCode() != null) {
                outcome = outcome + ' ' + audit.getErrorCode();
            }
        }
        return Strings.manager().getString("manager2.audit", clean(request.getRemoteUser()),
                clean(request.getRemoteAddr()), clean(request.getMethod()), clean(target), clean(details.toString()),
                outcome);
    }


    /**
     * Replace the control characters of a text, which would otherwise let it break a line of the log in two.
     */
    private static String clean(String text) {
        if (text == null) {
            return "-";
        }
        StringBuilder result = null;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x20 || c == 0x7f) {
                if (result == null) {
                    result = new StringBuilder(text);
                }
                result.setCharAt(i, '?');
            }
        }
        return result == null ? text : result.toString();
    }
}
