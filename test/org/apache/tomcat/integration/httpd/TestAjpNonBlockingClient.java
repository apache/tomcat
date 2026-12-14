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
package org.apache.tomcat.integration.httpd;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.net.SocketFactory;

import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.LifecycleException;
import org.apache.catalina.Valve;
import org.apache.catalina.connector.Connector;
import org.apache.catalina.nonblocking.TestNonBlockingAPI.DataWriter;
import org.apache.catalina.startup.Tomcat;
import org.apache.tomcat.util.buf.ByteChunk;

/**
 * Tests AJP support for Servlet 3.1 non-blocking IO with httpd (mod_proxy_ajp) proxying to the Tomcat examples web
 * application that is built as part of the standard Ant build.
 */
public class TestAjpNonBlockingClient extends HttpdIntegrationBaseTest {

    /*
     * Placeholders in the test configuration that are replaced by this test before the standard placeholders are
     * replaced by the base class.
     */
    private static final String TOMCAT_AJP_PORT = "%{TOMCAT_AJP_PORT}";

    private static final String HTTPD_CONFIG =
            "LoadModule proxy_module modules/mod_proxy.so\n" +
            "LoadModule proxy_ajp_module modules/mod_proxy_ajp.so\n" +
            "ProxyRequests Off\n" +
            "ProxyPass /examples ajp://localhost:%{TOMCAT_AJP_PORT}/examples\n" +
            "ProxyPassReverse /examples ajp://localhost:%{TOMCAT_AJP_PORT}/examples\n";

    private int ajpPort;


    @Override
    protected int getAdditionalPortCount() {
        return 1;
    }


    /*
     * Deploys the examples web application and adds an AJP connector for httpd to proxy to.
     */
    @Override
    protected void setUpTomcat() throws LifecycleException, IOException {
        Tomcat tomcat = getTomcatInstance();

        // Add the AJP connector httpd will proxy to
        ajpPort = getAdditionalPort(0);
        Connector ajpConnector = new Connector("AJP/1.3");
        ajpConnector.setPort(ajpPort);
        // Listen only on localhost
        Assert.assertTrue(ajpConnector.setProperty("address", InetAddress.getByName("localhost").getHostAddress()));
        // The test proxy does not use a secret
        Assert.assertTrue(ajpConnector.setProperty("secretRequired", "false"));
        tomcat.getService().addConnector(ajpConnector);

        // Deploy the examples web application
        File examplesWebapp = new File(getBuildDirectory(), "webapps/examples");
        Assert.assertTrue("Examples web application not found at " + examplesWebapp.getAbsolutePath() +
                ". Run the Ant build (including the deploy target) before running this test.",
                examplesWebapp.isDirectory());
        tomcat.addWebapp("/examples", examplesWebapp.getAbsolutePath());

        tomcat.start();
    }


    @Override
    protected List<Valve> getValveConfig() {
        return new ArrayList<>();
    }


    @Override
    protected String getHttpdConfig() {
        return HTTPD_CONFIG.replace(TOMCAT_AJP_PORT, Integer.toString(ajpPort));
    }


    @Test
    public void testAjpNonBlockingRead() throws Exception {
        Map<String,List<String>> resHeaders = new HashMap<>();
        ByteChunk out = new ByteChunk();
        int rc = postUrl(true, new DataWriter(2000, 5),
                "http://localhost:" + getHttpdPort() + "/examples/servlets/nonblocking/bytecounter",
                out, resHeaders, null);

        System.out.println(out.toString());

        Assert.assertEquals(HttpServletResponse.SC_OK, rc);
    }


    @Test
    public void testNonBlockingWrite() throws Exception {
        SocketFactory factory = SocketFactory.getDefault();
        try (Socket s = factory.createSocket("localhost", getHttpdPort())) {
            ByteChunk result = new ByteChunk();
            OutputStream os = s.getOutputStream();
            os.write(("GET /examples/servlets/nonblocking/numberwriter HTTP/1.1\r\n" +
                    "Host: localhost\r\n" +
                    "Connection: close\r\n" +
                    "\r\n").getBytes(StandardCharsets.ISO_8859_1));
            os.flush();

            InputStream is = s.getInputStream();
            byte[] buffer = new byte[8192];

            int read = 0;
            int readSinceLastPause = 0;
            while (read != -1) {
                read = is.read(buffer);
                if (read > 0) {
                    result.append(buffer, 0, read);
                }

                readSinceLastPause += read;
                if (readSinceLastPause > 40000) {
                    readSinceLastPause = 0;
                    Thread.sleep(500);
                }
            }

            // Validate the result
            String resultString = result.toString();
            log.info("Client read " + resultString.length() + " bytes");

            System.out.println(resultString);

            Assert.assertTrue(resultString.contains("00000000000000010000"));
        }
    }
}
