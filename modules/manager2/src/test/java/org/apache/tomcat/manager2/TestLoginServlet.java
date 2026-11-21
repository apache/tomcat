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

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;


/**
 * Tests of the login page servlet that need no server.
 */
public class TestLoginServlet {

    /*
     * The login page reaches for the request of the container to make the session ready for the login. Where it
     * cannot (a Tomcat it was not built for), it showed the login form all the same, and every login ended in "the
     * time allowed for the login process has been exceeded", with nothing in the log. It now says that it cannot.
     */
    @Test
    public void testLoginPageSaysWhenItCannotPrepareALogin() throws Exception {
        List<Object> error = new ArrayList<>();
        HttpServletRequest request = (HttpServletRequest) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] { HttpServletRequest.class }, (proxy, method, args) -> switch (method.getName()) {
                    case "getMethod" -> "GET";
                    case "getLocales" -> Collections.enumeration(List.of(Locale.ENGLISH));
                    case "getLocale" -> Locale.ENGLISH;
                    default -> method.getReturnType() == boolean.class ? Boolean.FALSE
                            : method.getReturnType() == int.class ? Integer.valueOf(0)
                                    : method.getReturnType() == long.class ? Long.valueOf(0) : null;
                });
        HttpServletResponse response = (HttpServletResponse) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] { HttpServletResponse.class }, (proxy, method, args) -> {
                    if ("sendError".equals(method.getName())) {
                        error.addAll(List.of(args));
                    }
                    return method.getReturnType() == boolean.class ? Boolean.FALSE
                            : method.getReturnType() == int.class ? Integer.valueOf(0) : null;
                });

        new LoginServlet().doGet(request, response);

        Assert.assertEquals(2, error.size());
        Assert.assertEquals(Integer.valueOf(HttpServletResponse.SC_INTERNAL_SERVER_ERROR), error.get(0));
        Assert.assertTrue(String.valueOf(error.get(1)), String.valueOf(error.get(1)).contains("login cannot be prepared"));
    }
}
