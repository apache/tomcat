/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.catalina.manager;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.startup.HostConfig;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;

public class TestJMXProxyServlet extends TomcatBaseTest {

    @Test
    public void testInvokeNoParameters() throws Exception {
        doTestInvoke("Tomcat:type=Service", "findConnectors", "");
    }


    @Test
    public void testInvokeEmptyParameters() throws Exception {
        // As used by the example in the Manager documentation
        doTestInvoke("Tomcat:type=Service", "findConnectors", "&ps=");
    }


    @Test
    public void testInvokeEmptyStringParameter() throws Exception {
        // The name of the ROOT web application is an empty string
        getTomcatInstance().getHost().addLifecycleListener(new HostConfig());
        doTestInvoke("Tomcat:type=Deployer,host=localhost", "isDeployed", "&ps=");
    }


    private void doTestInvoke(String name, String operation, String parameters) throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Context root = tomcat.addContext("", TEMP_DIR);
        Tomcat.addServlet(root, "jmxproxy", new JMXProxyServlet());
        root.addServletMapping("/", "jmxproxy");

        tomcat.start();

        String response = getUrl("http://localhost:" + getPort() + "/?invoke=" + name + "&op=" + operation + parameters)
                .toString();

        Assert.assertTrue(response, response.startsWith("OK - Operation " + operation + " returned:"));
    }
}
