/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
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
package org.apache.tomcat.manager2;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.authenticator.FormAuthenticator;
import org.apache.catalina.connector.Connector;
import org.apache.catalina.core.StandardContext;
import org.apache.catalina.realm.LockOutRealm;
import org.apache.catalina.session.PersistentManager;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.catalina.valves.ExtendedAccessLogValve;
import org.apache.tomcat.manager2.StartSettings.UsedAfter;

/**
 * The list of the settings that Tomcat reads only when something starts.
 */
public class TestStartSettings extends TomcatBaseTest {

    /*
     * The list has names of classes and settings as text. One that is misspelled, or that Tomcat does not have any
     * more, would be a note that nobody ever sees.
     */
    @Test
    public void testEverySettingExists() throws Exception {
        Map<String, Set<String>> all = StartSettings.all();
        Assert.assertFalse(all.isEmpty());
        for (Map.Entry<String, Set<String>> entry : all.entrySet()) {
            Class<?> type = Class.forName(entry.getKey());
            for (String name : entry.getValue()) {
                String setter = "set" + name.substring(0, 1).toUpperCase() + name.substring(1);
                Assert.assertTrue(entry.getKey() + " has no " + setter,
                        Arrays.stream(type.getMethods()).filter(method -> method.getParameterCount() == 1)
                                .map(Method::getName).anyMatch(setter::equals));
            }
        }
    }


    @Test
    public void testSettingsOfASuperclass() {
        Assert.assertEquals(UsedAfter.LOG_FILE, StartSettings.usedAfter(new ExtendedAccessLogValve(), "prefix"));
        Assert.assertEquals(UsedAfter.COMPONENT,
                StartSettings.usedAfter(new FormAuthenticator(), "secureRandomClass"));
        Assert.assertEquals(UsedAfter.APPLICATION,
                StartSettings.usedAfter(new PersistentManager(), "secureRandomClass"));
        Assert.assertNull(StartSettings.usedAfter(new FormAuthenticator(), "landingPage"));
        Assert.assertNull(StartSettings.usedAfter(new LockOutRealm(), "failureCount"));
        Assert.assertNull(StartSettings.usedAfter(new StandardContext(), "reloadable"));
    }


    /*
     * By default a connector opens its port when it is made, and a stop leaves it open. A connector that opens its
     * port when it is started closes it when it is stopped, so a restart of the connector is enough.
     */
    @Test
    public void testConnectorThatOpensItsPortAtItsStart() throws Exception {
        Connector connector = getTomcatInstance().getConnector();
        Assert.assertEquals(UsedAfter.COMPONENT, StartSettings.usedAfter(connector, "acceptCount"));
        getTomcatInstance().start();
        Assert.assertEquals(UsedAfter.TOMCAT, StartSettings.usedAfter(connector, "acceptCount"));

        Connector later = new Connector();
        later.setPort(0);
        Assert.assertTrue(later.setProperty("bindOnInit", "false"));
        getTomcatInstance().getService().addConnector(later);
        Assert.assertTrue(later.getLocalPort() > 0);
        Assert.assertEquals(UsedAfter.COMPONENT, StartSettings.usedAfter(later, "acceptCount"));
        Assert.assertEquals(UsedAfter.COMPONENT, StartSettings.waitsFor(later, "acceptCount"));
        later.stop();
        Assert.assertNull(StartSettings.waitsFor(later, "acceptCount"));
    }
}
