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
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;

import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.Wrapper;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.tomcat.util.buf.ByteChunk;
import org.apache.tomcat.util.compat.JrePlatform;

/*
 * RFC 3875, section 4.1.13: SCRIPT_NAME is the URI path that identifies the script, so it includes the context path.
 */
public class TestCGIServletScriptName extends TomcatBaseTest {

    @Test
    public void testPathMapping() throws Exception {
        doTest("/cgi-bin/*", "WEB-INF/cgi", "WEB-INF/cgi/env.sh", "/cgi-bin/env.sh/extra",
                "SCRIPT_NAME=[/test/cgi-bin/env.sh] PATH_INFO=[/extra]");
    }


    @Test
    public void testPathMappingNoPathInfo() throws Exception {
        doTest("/cgi-bin/*", "WEB-INF/cgi", "WEB-INF/cgi/env.sh", "/cgi-bin/env.sh",
                "SCRIPT_NAME=[/test/cgi-bin/env.sh] PATH_INFO=[]");
    }


    @Test
    public void testExtensionMapping() throws Exception {
        doTest("*.sh", null, "scripts/env.sh", "/scripts/env.sh",
                "SCRIPT_NAME=[/test/scripts/env.sh] PATH_INFO=[]");
    }


    @Test
    public void testExtensionMappingWithPrefix() throws Exception {
        doTest("*.sh", "WEB-INF/cgi", "WEB-INF/cgi/scripts/env.sh", "/scripts/env.sh",
                "SCRIPT_NAME=[/test/scripts/env.sh] PATH_INFO=[]");
    }


    private void doTest(String mapping, String cgiPathPrefix, String scriptPath, String uri, String expected)
            throws Exception {
        Assume.assumeFalse("The test uses a shell script", JrePlatform.IS_WINDOWS);

        File docBase = new File(getTemporaryDirectory(), "cgi-script-name");
        addDeleteOnTearDown(docBase);
        File script = new File(docBase, scriptPath);
        Assert.assertTrue(script.getParentFile().mkdirs());
        try (Writer writer = new OutputStreamWriter(new FileOutputStream(script), StandardCharsets.ISO_8859_1)) {
            writer.write("#!/bin/sh\nprintf 'Content-Type: text/plain\\r\\n\\r\\n" +
                    "SCRIPT_NAME=[%s] PATH_INFO=[%s]' \"$SCRIPT_NAME\" \"$PATH_INFO\"\n");
        }
        Assert.assertTrue(script.setExecutable(true));

        Tomcat tomcat = getTomcatInstance();
        Context ctx = tomcat.addContext("/test", docBase.getAbsolutePath());
        ctx.setPrivileged(true);
        Wrapper w = Tomcat.addServlet(ctx, "cgi", new CGIServlet());
        // Run the script directly
        w.addInitParameter("executable", "");
        if (cgiPathPrefix != null) {
            w.addInitParameter("cgiPathPrefix", cgiPathPrefix);
        }
        ctx.addServletMapping(mapping, "cgi");

        tomcat.start();

        ByteChunk out = new ByteChunk();
        int rc = getUrl("http://localhost:" + getPort() + "/test" + uri, out, null);

        Assert.assertEquals(HttpServletResponse.SC_OK, rc);
        Assert.assertEquals(expected, out.toString());
    }
}
