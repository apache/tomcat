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
package org.apache.tomcat.manager2;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Container;
import org.apache.catalina.Context;
import org.apache.catalina.startup.SimpleHttpClient;

/**
 * The jars of clustering and of the configuration writer ({@code catalina-ha.jar}, {@code catalina-tribes.jar},
 * {@code catalina-storeconfig.jar}) can be taken out of a Tomcat that does not use them, and the classic manager works
 * without them. The Configuration page and the Cluster page of this web application need them. Without them the
 * other pages have to work, and these two have to say what is missing: the first one answered "not found" and the
 * second one that the server ran into an error.
 */
public class TestManager2WebappWithoutOptionalJars extends Manager2WebappTestBase {

    @Test
    public void testPagesThatNeedTheJarsSayWhichAreMissing() throws Exception {
        // The web application may reach the server (it is "privileged"), so its classes look for those of Tomcat
        // where the server has its own, whatever the engine or the host are given as their class loader. It is
        // given its class loader itself, when the set-up adds it to the host.
        ClassLoader without = new WithoutOptionalJars(getClass().getClassLoader());
        getTomcatInstance().getHost().addContainerListener(event -> {
            if (Container.ADD_CHILD_EVENT.equals(event.getType()) && event.getData() instanceof Context added) {
                added.setParentClassLoader(without);
            }
        });
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        // What does not need the jars works.
        request(client, "GET", MANAGER2 + "/api/apps", null, null, 200);
        request(client, "GET", MANAGER2 + "/api/status", null, null, 200);
        request(client, "GET", MANAGER2 + "/api/hosts", null, null, 200);

        // What needs them says so, from the first request on.
        for (String address : new String[] { "/api/config/tree", "/api/config/store/preview",
                "/api/status/cluster" }) {
            request(client, "GET", MANAGER2 + address, null, null, 501);
            String body = client.getResponseBody();
            Assert.assertTrue(address + ": " + body, body.contains("\"error\":\"LIBRARY_MISSING\""));
            Assert.assertTrue(address + ": " + body, body.contains("catalina-ha.jar"));
            Assert.assertTrue(address + ": " + body, body.contains("catalina-tribes.jar"));
            Assert.assertTrue(address + ": " + body, body.contains("catalina-storeconfig.jar"));
        }
        request(client, "POST", MANAGER2 + "/api/config/store", token, "{}", 501);
        Assert.assertTrue(client.getResponseBody().contains("\"error\":\"LIBRARY_MISSING\""));

        client.disconnect();
    }


    /**
     * A class loader that does not find the classes of the three jars. (The classes of the web application are its
     * own in this test, as they are in a server: the tests of the deployed web application run without the jar of
     * the module on their class path, see {@code build.xml}.)
     */
    private static final class WithoutOptionalJars extends ClassLoader {

        WithoutOptionalJars(ClassLoader parent) {
            super(parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.startsWith("org.apache.catalina.ha.") || name.startsWith("org.apache.catalina.tribes.") ||
                    name.startsWith("org.apache.catalina.storeconfig.")) {
                throw new ClassNotFoundException(name);
            }
            return super.loadClass(name, resolve);
        }
    }
}
