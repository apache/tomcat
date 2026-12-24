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
package org.apache.catalina.mbeans;

import java.util.Set;

import javax.management.Attribute;
import javax.management.MBeanServer;
import javax.management.ObjectName;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.authenticator.DigestAuthenticator;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.catalina.valves.RemoteIpValve;
import org.apache.tomcat.util.modeler.Registry;

public class TestValveMBeanAttributes extends TomcatBaseTest {

    @Test
    public void testDigestAuthenticator() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Context ctx = getProgrammaticRootContext();
        DigestAuthenticator digest = new DigestAuthenticator();
        digest.setNonceCacheSize(123);
        digest.setValidateUri(false);
        ctx.getPipeline().addValve(digest);
        tomcat.start();

        MBeanServer server = Registry.getRegistry(null).getMBeanServer();
        ObjectName oname = findOne(server, "*:type=Valve,name=DigestAuthenticator,*");

        Assert.assertEquals(Integer.valueOf(123), server.getAttribute(oname, "nonceCacheSize"));
        Assert.assertEquals(Boolean.FALSE, server.getAttribute(oname, "validateUri"));

        server.setAttribute(oname, new Attribute("nonceCacheSize", Integer.valueOf(456)));
        Assert.assertEquals(456, digest.getNonceCacheSize());
    }


    @Test
    public void testRemoteIpValve() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Context ctx = getProgrammaticRootContext();
        RemoteIpValve remoteIp = new RemoteIpValve();
        ctx.getPipeline().addValve(remoteIp);
        tomcat.start();

        MBeanServer server = Registry.getRegistry(null).getMBeanServer();
        ObjectName oname = findOne(server, "*:type=Valve,name=RemoteIpValve,*");

        server.setAttribute(oname, new Attribute("httpServerPort", Integer.valueOf(8081)));
        server.setAttribute(oname, new Attribute("httpsServerPort", Integer.valueOf(8444)));
        Assert.assertEquals(8081, remoteIp.getHttpServerPort());
        Assert.assertEquals(8444, remoteIp.getHttpsServerPort());
        Assert.assertEquals(Integer.valueOf(8081), server.getAttribute(oname, "httpServerPort"));
    }


    private static ObjectName findOne(MBeanServer server, String pattern) throws Exception {
        Set<ObjectName> names = server.queryNames(new ObjectName(pattern), null);
        Assert.assertEquals(names.toString(), 1, names.size());
        return names.iterator().next();
    }
}
