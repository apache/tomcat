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
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import jakarta.servlet.Servlet;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runners.Parameterized.Parameter;

import static org.apache.catalina.startup.SimpleHttpClient.CRLF;
import org.apache.catalina.Wrapper;
import org.apache.catalina.startup.ExpandWar;
import org.apache.catalina.startup.SimpleHttpClient;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.catalina.startup.TomcatLifecycle;
import org.apache.catalina.startup.TomcatScope;
import org.apache.catalina.webresources.StandardRoot;
import org.apache.tomcat.util.scan.StandardJarScanner;

@TomcatLifecycle(TomcatScope.PER_CLASS)
public abstract class ServletOptionsBaseTest extends TomcatBaseTest {

    protected static final String COLLECTION_NAME = "collection";
    protected static final String FILE_NAME = "file";
    protected static final String UNKNOWN_NAME = "unknown";

    @Parameter(0)
    public boolean listings;

    @Parameter(1)
    public boolean readonly;

    @Parameter(2)
    public boolean trace;

    @Parameter(3)
    public String url;

    @Parameter(4)
    public String method;


    /*
     * The server side configuration depends only on listings, readonly and trace. The parameters are generated so that
     * tests with the same values are consecutive so there is one Tomcat instance for each combination rather than one
     * for each test.
     */
    @Override
    protected Object getSharedTomcatKey() {
        return Arrays.asList(Boolean.valueOf(listings), Boolean.valueOf(readonly), Boolean.valueOf(trace));
    }


    private static File docBase;


    /*
     * Some of the methods tested (PUT, DELETE, MKCOL, COPY, MOVE) change the doc base so restore it before each test.
     */
    @Override
    public void setUp() throws Exception {
        super.setUp();

        for (File child : docBase.listFiles()) {
            ExpandWar.delete(child);
        }
        Assert.assertTrue(new File(docBase, COLLECTION_NAME).mkdirs());
        Assert.assertTrue(new File(docBase, FILE_NAME).createNewFile());
    }


    @Override
    protected void configureCommon() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        tomcat.getConnector().setAllowTrace(trace);

        // A new doc base for each instance. It is removed with the temporary directory at the end of the class.
        docBase = Files.createTempDirectory(getTemporaryDirectory().toPath(), "webdav").toFile();

        // app dir is relative to server home
        org.apache.catalina.Context ctx = tomcat.addWebapp(null, "/webdav", docBase.getAbsolutePath());
        // The doc base is reset before each test so make sure the changes are visible immediately
        StandardRoot resources = new StandardRoot(ctx);
        resources.setCachingAllowed(false);
        ctx.setResources(resources);
        Wrapper w = Tomcat.addServlet(ctx, "servlet", createServlet());
        w.addInitParameter("listings", Boolean.toString(listings));
        w.addInitParameter("readonly", Boolean.toString(readonly));
        w.addInitParameter("allowPostAsGet", "true");
        ctx.addServletMapping("/*", "servlet");
        // Disable class path scanning - it slows the tests down by almost an order of magnitude
        ((StandardJarScanner) ctx.getJarScanner()).setScanClassPath(false);
    }


    /*
     * Check that methods returned by OPTIONS are consistent with the return
     * http status code.
     * Method not present in options response -> 405 expected
     * Method present in options response     -> anything other than 405 expected
     */
    @Test
    public void testOptions() throws Exception {
        OptionsHttpClient client = new OptionsHttpClient();
        client.setPort(getPort());
        // @formatter:off
        client.setRequest(new String[] {
                "OPTIONS /webdav/" + url + " HTTP/1.1" + CRLF +
                    "Host: localhost:" + getPort() + CRLF +
                    "Connection: close" + CRLF +
                    CRLF
                });
        // @formatter:on

        client.connect();
        client.processRequest();

        Assert.assertTrue(client.getResponseLine(), client.isResponse200());
        Set<String> allowed = client.getAllowedMethods();

        client.disconnect();
        client.reset();

        // @formatter:off
        client.setRequest(new String[] {
                method + " /webdav/" + url + " HTTP/1.1" + CRLF +
                    "Host: localhost:" + getPort() + CRLF +
                    "Connection: close" + CRLF +
                    CRLF
                });
        // @formatter:on

        client.connect();
        client.processRequest();

        String msg = "Listings[" + listings + "], readonly [" + readonly +
                "], trace[ " + trace + "], url[" + url + "], method[" + method + "]";

        Assert.assertNotNull(client.getResponseLine());

        if (allowed.contains(method)) {
            Assert.assertFalse(msg, client.isResponse405());
        } else {
            Assert.assertTrue(msg, client.isResponse405());
            allowed = client.getAllowedMethods();
            Assert.assertFalse(msg, allowed.contains(method));
        }
    }


    protected abstract Servlet createServlet();


    private static class OptionsHttpClient extends SimpleHttpClient {

        @Override
        public boolean isResponseBodyOK() {
            return true;
        }

        public Set<String> getAllowedMethods() {
            String valueList = null;
            for (String header : getResponseHeaders()) {
                if (header.startsWith("Allow:")) {
                    valueList = header.substring(6).trim();
                    break;
                }
            }
            Assert.assertNotNull(valueList);
            String[] values = valueList.split(",");
            for (int i = 0; i < values.length; i++) {
                values[i] = values[i].trim();
            }
            Set<String> allowed = new HashSet<>(Arrays.asList(values));

            return allowed;
        }
    }
}
