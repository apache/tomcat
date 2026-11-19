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
package org.apache.catalina.servlets;

import java.io.File;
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

public class TestDefaultServletMultipleRanges extends TomcatBaseTest {

    /*
     * Unsatisfiable ranges are skipped, the satisfiable ones are each sent as a part of the multipart response.
     */
    @Test
    public void testUnsatisfiableRangeIsNotSent() throws Exception {
        Tomcat tomcat = getTomcatInstance();

        File appDir = new File("test/webapp");
        Context ctxt = tomcat.addContext("", appDir.getAbsolutePath());
        Tomcat.addServlet(ctxt, "default", DefaultServlet.class.getName());
        ctxt.addServletMapping("/", "default");
        tomcat.start();

        long len = new File(appDir, "index.html").length();
        Map<String,List<String>> requestHeaders = new HashMap<>();
        List<String> values = new ArrayList<>();
        values.add("bytes=0-9, 1000-2000, 20-29");
        requestHeaders.put("Range", values);
        Map<String,List<String>> responseHeaders = new HashMap<>();

        ByteChunk responseBody = new ByteChunk();
        int rc = getUrl("http://localhost:" + getPort() + "/index.html", responseBody, requestHeaders,
                responseHeaders);

        Assert.assertEquals(206, rc);
        Assert.assertTrue(responseHeaders.get("Content-Type").get(0).startsWith("multipart/byteranges"));
        String body = responseBody.toString();
        Assert.assertEquals(2, body.split("Content-Range:", -1).length - 1);
        Assert.assertTrue(body.contains("Content-Range: bytes 0-9/" + len));
        Assert.assertTrue(body.contains("Content-Range: bytes 20-29/" + len));
        Assert.assertFalse(body.contains("bytes 1000-"));
    }
}
