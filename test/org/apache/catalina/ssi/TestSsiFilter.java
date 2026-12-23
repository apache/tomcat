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
package org.apache.catalina.ssi;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.servlets.DefaultServlet;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.tomcat.util.buf.ByteChunk;
import org.apache.tomcat.util.collections.CaseInsensitiveKeyMap;
import org.apache.tomcat.util.descriptor.web.FilterDef;
import org.apache.tomcat.util.descriptor.web.FilterMap;
import org.apache.tomcat.util.http.Method;

/*
 * A HEAD request must return the same headers as a GET request for the content processed by the filter.
 */
public class TestSsiFilter extends TomcatBaseTest {

    private static final String PROCESSED = "AoneB";


    @Test
    public void testGet() throws Exception {
        Map<String,List<String>> resHeaders = new CaseInsensitiveKeyMap<>();
        ByteChunk out = new ByteChunk();
        int rc = getUrl(startAndGetUrl(), out, resHeaders);

        Assert.assertEquals(HttpServletResponse.SC_OK, rc);
        Assert.assertEquals(PROCESSED, out.toString());
        Assert.assertEquals(Integer.toString(PROCESSED.length()), getSingleHeader("Content-Length", resHeaders));
    }


    @Test
    public void testHead() throws Exception {
        Map<String,List<String>> resHeaders = new CaseInsensitiveKeyMap<>();
        ByteChunk out = new ByteChunk();
        int rc = headUrl(startAndGetUrl(), out, resHeaders);

        Assert.assertEquals(HttpServletResponse.SC_OK, rc);
        Assert.assertEquals(Integer.toString(PROCESSED.length()), getSingleHeader("Content-Length", resHeaders));
    }


    @Test
    public void testHeadWithRange() throws Exception {
        Map<String,List<String>> reqHeaders = new CaseInsensitiveKeyMap<>();
        reqHeaders.put("Range", Collections.singletonList("bytes=0-1"));
        Map<String,List<String>> resHeaders = new CaseInsensitiveKeyMap<>();
        ByteChunk out = new ByteChunk();
        int rc = methodUrl(startAndGetUrl(), out, DEFAULT_CLIENT_TIMEOUT_MS, reqHeaders, resHeaders,
                Method.HEAD);

        Assert.assertEquals(HttpServletResponse.SC_OK, rc);
        Assert.assertEquals(Integer.toString(PROCESSED.length()), getSingleHeader("Content-Length", resHeaders));
        Assert.assertNull(getSingleHeader("Content-Range", resHeaders));
    }


    private String startAndGetUrl() throws Exception {
        File appDir = new File(getTemporaryDirectory(), "ssi-filter");
        Assert.assertTrue(appDir.mkdirs());
        addDeleteOnTearDown(appDir);
        writeFile(new File(appDir, "page.shtml"), "A<!--#include virtual=\"inc.html\" -->B");
        writeFile(new File(appDir, "inc.html"), "one");

        Tomcat tomcat = getTomcatInstance();
        Context ctxt = tomcat.addContext("", appDir.getAbsolutePath());
        ctxt.setPrivileged(true);
        ctxt.addMimeMapping("shtml", "text/x-server-parsed-html");
        ctxt.addMimeMapping("html", "text/html");

        Tomcat.addServlet(ctxt, "default", new DefaultServlet());
        ctxt.addServletMapping("/", "default");

        FilterDef filterDef = new FilterDef();
        filterDef.setFilterName("ssi");
        filterDef.setFilterClass(SSIFilter.class.getName());
        ctxt.addFilterDef(filterDef);
        FilterMap filterMap = new FilterMap();
        filterMap.setFilterName("ssi");
        filterMap.addURLPattern("*.shtml");
        ctxt.addFilterMap(filterMap);

        tomcat.start();

        return "http://localhost:" + getPort() + "/page.shtml";
    }


    private static void writeFile(File file, String content) throws Exception {
        try (Writer writer = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.ISO_8859_1)) {
            writer.write(content);
        }
    }
}
