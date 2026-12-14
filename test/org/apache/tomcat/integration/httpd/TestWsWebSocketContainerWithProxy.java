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

import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Rule;

import org.apache.tomcat.websocket.TestWsWebSocketContainer;

/**
 * Runs the {@link TestWsWebSocketContainer} tests with the WebSocket client connecting via an httpd forward proxy.
 */
public class TestWsWebSocketContainerWithProxy extends TestWsWebSocketContainer {

    /*
     * The forward proxy configuration. The Tomcat instance started by the tests listens on %{TOMCAT_PORT} so the proxy
     * is allowed to connect to it.
     */
    private static final String HTTPD_CONFIG =
            "LoadModule proxy_module modules/mod_proxy.so\n" +
            "LoadModule proxy_connect_module modules/mod_proxy_connect.so\n" +
            "ProxyRequests On\n" +
            "ProxyVia On\n" +
            "AllowCONNECT %{TOMCAT_PORT}\n";

    private TesterHttpd httpd;
    private int httpdPort;

    /*
     * Routes the WebSocket client connections of the tests via the forward proxy. The rule replaces the JVM-wide
     * default proxy selector for the duration of each test; see its Javadoc for the isolation requirements.
     */
    @Rule
    public final TesterProxySelector proxySelector = new TesterProxySelector();


    @BeforeClass
    public static void obtainHttpdBinaryLock() throws IOException {
        HttpdTestSupport.obtainBinaryLock();
    }


    @AfterClass
    public static void releaseHttpdBinaryLock() throws IOException {
        HttpdTestSupport.releaseBinaryLock();
    }


    @Override
    public void setUp() throws Exception {
        super.setUp();

        // Allocate the proxy and Tomcat ports with a single, simultaneous allocation so the ports are guaranteed to
        // be distinct
        int[] ports = HttpdTestSupport.findFreePorts(2);
        httpdPort = ports[0];
        // Use a fixed port for Tomcat so the httpd configuration can allow connections to it
        int tomcatPort = ports[1];
        getTomcatInstance().getConnector().setPort(tomcatPort);

        // Start the forward proxy
        File confDir = getTemporaryDirectory();
        HttpdTestSupport.generateHttpdConfig(confDir, HTTPD_CONFIG, httpdPort, 0, tomcatPort);
        httpd = HttpdTestSupport.startHttpd(confDir, httpdPort);

        /*
         * Route the WebSocket client connections via the forward proxy. The selector only matches the endpoint the
         * tests connect to (localhost:tomcatPort), so every other destination keeps its previous routing.
         */
        proxySelector.useProxy("localhost", tomcatPort, httpdPort);
    }


    @Override
    public void tearDown() throws Exception {
        /*
         * Ensure the tests did not silently bypass the proxy: a direct connection to Tomcat would also satisfy the
         * underlying tests' assertions, so every HTTP destination the client selects must be routed via the proxy.
         * The client consults the proxy selector only once it gets as far as connecting: the invalid scheme and
         * missing host tests fail before that point and are expected to select nothing at all, as is a test whose
         * set-up was skipped before the proxy was configured. The assertion must not prevent the clean-up below it.
         */
        try {
            Assert.assertEquals("An HTTP destination was not routed via the proxy",
                    proxySelector.getHttpSelections(), proxySelector.getRoutedSelections());
        } finally {
            try {
                // Stop Tomcat before httpd so the proxy tunnels are closed first. See TestWebSocketClientProxy.
                getTomcatInstance().stop();
            } finally {
                if (httpd != null) {
                    httpd.stop();
                    httpd = null;
                }
                super.tearDown();
            }
        }
    }
}
