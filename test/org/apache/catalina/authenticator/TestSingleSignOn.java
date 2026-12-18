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
package org.apache.catalina.authenticator;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.tomcat.util.buf.ByteChunk;

public class TestSingleSignOn extends TomcatBaseTest {

    @Test
    public void testStaleCookieNoContext() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        tomcat.getHost().getPipeline().addValve(new SingleSignOn());
        tomcat.addContext("/test", null);
        tomcat.start();

        Map<String,List<String>> reqHead = new HashMap<>();
        List<String> cookie = new ArrayList<>();
        cookie.add("JSESSIONIDSSO=0123456789ABCDEF");
        reqHead.put("Cookie", cookie);
        Map<String,List<String>> resHead = new HashMap<>();

        int rc = getUrl("http://localhost:" + getPort() + "/", new ByteChunk(), reqHead, resHead);

        Assert.assertEquals(404, rc);
        Assert.assertNull(resHead.get("Set-Cookie"));
    }


    @Test
    public void testStaleCookieWithContext() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        tomcat.getHost().getPipeline().addValve(new SingleSignOn());
        Context ctx = tomcat.addContext("/test", null);
        ctx.setUseHttpOnly(true);
        tomcat.start();

        Map<String,List<String>> reqHead = new HashMap<>();
        List<String> cookie = new ArrayList<>();
        cookie.add("JSESSIONIDSSO=0123456789ABCDEF");
        reqHead.put("Cookie", cookie);
        Map<String,List<String>> resHead = new HashMap<>();

        getUrl("http://localhost:" + getPort() + "/test/", new ByteChunk(), reqHead, resHead);

        List<String> setCookie = resHead.get("Set-Cookie");
        Assert.assertNotNull(setCookie);
        Assert.assertTrue(setCookie.get(0), setCookie.get(0).startsWith("JSESSIONIDSSO=REMOVE"));
        Assert.assertTrue(setCookie.get(0), setCookie.get(0).contains("HttpOnly"));
    }
}
