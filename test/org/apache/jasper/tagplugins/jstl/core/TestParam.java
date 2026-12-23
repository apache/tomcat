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
package org.apache.jasper.tagplugins.jstl.core;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.util.buf.ByteChunk;
import org.apache.tomcat.util.http.Method;

/**
 * Tests the Param plugin with the sample configuration. The sample does not register plugins for
 * {@code <c:url>} and {@code <c:redirect>}, so a {@code <c:param>} in the body of either has no plugin to add its
 * parameter to and has to be returned to the standard tag handler.
 */
public class TestParam extends AbstractTestTag {

    @Test
    public void testUrlParams() throws Exception {
        ByteChunk res = new ByteChunk();

        int rc = getUrl("http://localhost:" + getPort() + "/test/jstl/url-params.jsp", res, null);

        Assert.assertEquals(HttpServletResponse.SC_OK, rc);

        String body = res.toString();
        Assert.assertTrue(body, body.contains("U=[/test/a.jsp?sp=x+y&u2=%26%3D&x=1]"));
    }


    @Test
    public void testRedirectParams() throws Exception {
        ByteChunk res = new ByteChunk();
        Map<String,List<String>> resHead = new HashMap<>();

        int rc = methodUrl("http://localhost:" + getPort() + "/test/jstl/redirect-params.jsp", res,
                DEFAULT_CLIENT_TIMEOUT_MS, null, resHead, Method.GET, false);

        Assert.assertEquals(HttpServletResponse.SC_FOUND, rc);

        String location = getSingleHeader("Location", resHead);
        Assert.assertNotNull(location);
        Assert.assertTrue(location, location.endsWith("/test/jstl/redirect-target.jsp?sp=x+y&u=%26%3D&a=b"));
    }
}
