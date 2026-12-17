/*
 *  Licensed to the Apache Software Foundation (ASF) under one or more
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
package org.apache.catalina.servlets;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.LifecycleException;
import org.apache.catalina.Wrapper;
import org.apache.catalina.startup.Tomcat;
import org.apache.coyote.http2.Http2TestBase;
import org.apache.tomcat.util.compat.JrePlatform;

public class TestCGIServletHttp2 extends Http2TestBase {

    private String configuredHttpHost = null;

    @Override
    protected void configureAndStartWebApplication() throws LifecycleException {
        File docBase = new File(getTemporaryDirectory(), "cgi-http2");
        File cgiDir = new File(docBase, "WEB-INF/cgi");
        Assert.assertTrue(cgiDir.mkdirs());
        addDeleteOnTearDown(docBase);
        File script = new File(cgiDir, "host.sh");
        try (Writer writer = new OutputStreamWriter(new FileOutputStream(script), StandardCharsets.ISO_8859_1)) {
            writer.write("#!/bin/sh\nprintf 'Content-Type: text/plain\\r\\n\\r\\nHTTP_HOST=[%s]' \"$HTTP_HOST\"\n");
        } catch (IOException e) {
            throw new LifecycleException(e);
        }
        Assert.assertTrue(script.setExecutable(true));

        Tomcat tomcat = getTomcatInstance();
        Context ctx = tomcat.addContext("", docBase.getAbsolutePath());
        ctx.setPrivileged(true);
        // Used by the HTTP/2 upgrade request
        Tomcat.addServlet(ctx, "simple", new SimpleServlet());
        ctx.addServletMapping("/simple", "simple");
        Wrapper w = Tomcat.addServlet(ctx, "cgi", new CGIServlet());
        // Run the script directly
        w.addInitParameter("executable", "");
        w.addInitParameter("cgiPathPrefix", "WEB-INF/cgi");
        if (configuredHttpHost != null) {
            w.addInitParameter("environment-variable-HTTP_HOST", configuredHttpHost);
        }
        ctx.addServletMapping("/cgi-bin/*", "cgi");

        tomcat.start();
    }


    @Test
    public void testHttpHost() throws Exception {
        doTestHttpHost();
    }


    @Test
    public void testHttpHostOverridesConfiguredValue() throws Exception {
        // As for HTTP/1.1, the host of the request replaces a value from the configured environment
        configuredHttpHost = "configured.invalid";
        doTestHttpHost();
    }


    private void doTestHttpHost() throws Exception {
        Assume.assumeFalse("The test uses a shell script", JrePlatform.IS_WINDOWS);

        http2Connect();
        output.setTraceBody(true);

        byte[] frameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);
        buildGetRequest(frameHeader, headersPayload, null, 3, "/cgi-bin/host.sh");
        writeFrame(frameHeader, headersPayload);

        while (!output.getTrace().contains("3-EndOfStream")) {
            parser.readFrame();
        }

        String trace = output.getTrace();
        Assert.assertTrue(trace, trace.contains("3-Header-[:status]-[200]\n"));
        Assert.assertTrue(trace, trace.contains("3-Body-HTTP_HOST=[localhost:" + getPort() + "]"));
        Assert.assertTrue(trace, trace.contains("3-EndOfStream\n"));
    }
}
