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
package org.apache.catalina.ssi;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.LifecycleException;
import org.apache.catalina.startup.Tomcat;
import org.apache.coyote.http2.Http2TestBase;

public class TestSsiServletHttp2 extends Http2TestBase {

    @Override
    protected void configureAndStartWebApplication() throws LifecycleException {
        File appDir = new File(getTemporaryDirectory(), "ssi-http2");
        Assert.assertTrue(appDir.mkdirs());
        addDeleteOnTearDown(appDir);
        File doc = new File(appDir, "host.shtml");
        try (Writer writer = new OutputStreamWriter(new FileOutputStream(doc), StandardCharsets.ISO_8859_1)) {
            writer.write("HTTP_HOST=[<!--#echo var=\"HTTP_HOST\" -->]");
        } catch (IOException e) {
            throw new LifecycleException(e);
        }

        Tomcat tomcat = getTomcatInstance();
        Context ctxt = tomcat.addContext("", appDir.getAbsolutePath());
        // Used by the HTTP/2 upgrade request
        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");
        Tomcat.addServlet(ctxt, "ssi", new SSIServlet());
        ctxt.addServletMapping("*.shtml", "ssi");

        tomcat.start();
    }


    @Test
    public void testHttpHost() throws Exception {
        http2Connect();
        output.setTraceBody(true);

        byte[] frameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);
        buildGetRequest(frameHeader, headersPayload, null, 3, "/host.shtml");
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
