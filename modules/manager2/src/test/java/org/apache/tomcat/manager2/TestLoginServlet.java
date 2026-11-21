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
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.authenticator.SavedRequest;
import org.apache.catalina.connector.Request;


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


    /*
     * The request that follows a login is made by the authenticator from what the login page has saved for it, and
     * has the headers and languages that were saved and no others. None were: the first page after a login was
     * written in the language of the server, and had no user agent in the access log.
     */
    @Test
    public void testRequestAfterLoginHasTheLanguagesOfTheBrowser() {
        org.apache.coyote.Request coyoteRequest = new org.apache.coyote.Request();
        coyoteRequest.getMimeHeaders().addValue("accept-language").setString("de-CH,fr;q=0.8");
        coyoteRequest.getMimeHeaders().addValue("user-agent").setString("a browser");
        coyoteRequest.getMimeHeaders().addValue("authorization").setString("Basic secret");
        coyoteRequest.getMimeHeaders().addValue("cookie").setString("JSESSIONID=1234");
        Request request = new Request(null, coyoteRequest);

        SavedRequest saved = LoginServlet.savedRequest(request, "/manager2/apps", "/manager2/apps", null, null);

        Assert.assertEquals(List.of("de-CH,fr;q=0.8"), list(saved.getHeaderValues("accept-language")));
        Assert.assertEquals(List.of("a browser"), list(saved.getHeaderValues("user-agent")));
        List<String> names = list(saved.getHeaderNames());
        Collections.sort(names);
        Assert.assertEquals(List.of("accept-language", "user-agent"), names);
        Assert.assertEquals(List.of(Locale.forLanguageTag("de-CH"), Locale.FRENCH), list(saved.getLocales()));
        Assert.assertEquals("GET", saved.getMethod());
    }


    private static <T> List<T> list(Iterator<T> iterator) {
        List<T> result = new ArrayList<>();
        iterator.forEachRemaining(result::add);
        return result;
    }
}
