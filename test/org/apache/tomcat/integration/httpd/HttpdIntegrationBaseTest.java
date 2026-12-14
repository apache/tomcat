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
import java.util.Arrays;
import java.util.List;

import org.junit.AfterClass;
import org.junit.BeforeClass;

import org.apache.catalina.Context;
import org.apache.catalina.LifecycleException;
import org.apache.catalina.Valve;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;

/**
 * Base class for httpd integration tests.
 * Manages httpd and Tomcat process lifecycle.
 */
public abstract class HttpdIntegrationBaseTest extends TomcatBaseTest {

    private TesterHttpd httpd;
    private int httpdPort;
    private int httpdSslPort;
    private int[] additionalPorts = new int[0];
    protected File httpdConfDir;
    protected int tomcatPort;

    protected abstract String getHttpdConfig();
    protected abstract List<Valve> getValveConfig();

    /**
     * Returns the number of additional ports the test requires, beyond the standard httpd, httpd SSL and Tomcat ports.
     * The ports are allocated, together with the standard ports, before {@link #setUpTomcat()} is called and may be
     * obtained via {@link #getAdditionalPort(int)}.
     *
     * @return The number of additional ports the test requires
     */
    protected int getAdditionalPortCount() {
        return 0;
    }

    /**
     * Returns an additional port allocated for this test. Only valid if {@link #getAdditionalPortCount()} returns a
     * value greater than zero.
     *
     * @param index The zero based index of the additional port
     *
     * @return The additional port at the given index
     */
    protected int getAdditionalPort(int index) {
        return additionalPorts[index];
    }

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
        allocatePorts();
        setUpTomcat();
        setUpHttpd();
    }

    /*
     * Allocates all the ports the test requires with a single, simultaneous allocation so the ports are guaranteed to
     * be distinct. This includes the port for the Tomcat connector: allocating the proxy ports first and leaving the
     * connector on the ephemeral default would allow the operating system to hand one of the just released proxy
     * ports to the connector when Tomcat starts.
     */
    private void allocatePorts() throws IOException {
        int[] ports = HttpdTestSupport.findFreePorts(3 + getAdditionalPortCount());
        httpdPort = ports[0];
        httpdSslPort = ports[1];
        tomcatPort = ports[2];
        additionalPorts = Arrays.copyOfRange(ports, 3, ports.length);
        getTomcatInstance().getConnector().setPort(tomcatPort);
    }

    @Override
    public void tearDown() throws Exception {
        if (httpd != null) {
            httpd.stop();
            httpd = null;
        }
        super.tearDown();
    }

    /**
     * Sets up the Tomcat instance that httpd proxies to. The default implementation deploys the standard test servlet.
     * Sub-classes may override this to provide a different deployment. The Tomcat connector is configured with
     * {@link #tomcatPort} before this method is called so sub-classes only need to start Tomcat (if they do so at
     * all).
     * 
     * @throws IOException May be thrown by sub-classes 
     */
    protected void setUpTomcat() throws LifecycleException, IOException {
        Tomcat tomcat = getTomcatInstance();
        Context ctx = getProgrammaticRootContext();
        for (Valve valve : getValveConfig()) {
            ctx.getPipeline().addValve(valve);
        }
        Tomcat.addServlet(ctx, HttpdTestSupport.SERVLET_NAME, new SnoopServlet());
        ctx.addServletMapping("/" + HttpdTestSupport.SERVLET_NAME, HttpdTestSupport.SERVLET_NAME);
        tomcat.start();
    }

    private void setUpHttpd() throws IOException {
        httpdConfDir = getTemporaryDirectory();
        generateHttpdConfig(getHttpdConfig());

        httpd = HttpdTestSupport.startHttpd(httpdConfDir, httpdPort);
    }

    public void generateHttpdConfig(String httpdConf) throws IOException {
        HttpdTestSupport.generateHttpdConfig(httpdConfDir, httpdConf, httpdPort, httpdSslPort, tomcatPort);
    }

    public int getHttpdPort() {
        return httpdPort;
    }

    public int getHttpdSslPort() {
        return httpdSslPort;
    }
}
