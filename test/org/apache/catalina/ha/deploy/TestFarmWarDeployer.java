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
package org.apache.catalina.ha.deploy;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Host;
import org.apache.catalina.core.StandardHost;
import org.apache.catalina.ha.CatalinaCluster;
import org.apache.catalina.startup.HostConfig;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.catalina.tribes.Member;
import org.easymock.EasyMock;

public class TestFarmWarDeployer extends TomcatBaseTest {

    /*
     * An undeploy message for an application that is deployed removes it from the host.
     */
    @Test
    public void testUndeployMessageRemovesDeployedApplication() throws Exception {
        Host host = startHost(true);
        Assert.assertNotNull(host.findChild("/farm"));

        FarmWarDeployer deployer = createDeployer(host);
        try {
            deployer.messageReceived(new UndeployMessage(null, System.currentTimeMillis(), "undeploy", "/farm"));
        } finally {
            deployer.stop();
        }

        Assert.assertNull(host.findChild("/farm"));
    }

    /*
     * An undeploy message for a deployed WAR removes the context, the WAR and the expanded directory.
     */
    @Test
    public void testUndeployMessageRemovesWarAndDirectory() throws Exception {
        File appBase = new File(getTemporaryDirectory(), "farm-webapps");
        Assert.assertTrue(appBase.mkdirs());
        addDeleteOnTearDown(appBase);
        File war = new File(appBase, "farm.war");
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(war))) {
            zos.putNextEntry(new ZipEntry("index.html"));
            zos.write("farm".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }

        Host host = startHost(appBase, true);
        Assert.assertNotNull(host.findChild("/farm"));
        Assert.assertTrue(new File(appBase, "farm").isDirectory());

        FarmWarDeployer deployer = createDeployer(host);
        try {
            deployer.messageReceived(new UndeployMessage(null, System.currentTimeMillis(), "undeploy", "/farm"));
        } finally {
            deployer.stop();
        }

        Assert.assertNull(host.findChild("/farm"));
        Assert.assertFalse(war.exists());
        Assert.assertFalse(new File(appBase, "farm").exists());
    }

    /*
     * An undeploy message for an application that is in the appBase but not deployed must not deploy it.
     */
    @Test
    public void testUndeployMessageDoesNotDeployExistingDirectory() throws Exception {
        Host host = startHost(false);
        Assert.assertNull(host.findChild("/farm"));

        FarmWarDeployer deployer = createDeployer(host);
        try {
            deployer.messageReceived(new UndeployMessage(null, System.currentTimeMillis(), "undeploy", "/farm"));
        } finally {
            deployer.stop();
        }

        Assert.assertNull(host.findChild("/farm"));
    }

    /*
     * A local remove of an application that is in the appBase but not deployed must not deploy it.
     */
    @Test
    public void testLocalRemoveDoesNotDeployExistingDirectory() throws Exception {
        Host host = startHost(false);
        Assert.assertNull(host.findChild("/farm"));

        FarmWarDeployer deployer = createDeployer(host);
        try {
            deployer.remove("/farm", true);
        } finally {
            deployer.stop();
        }

        Assert.assertNull(host.findChild("/farm"));
    }


    private Host startHost(boolean deployOnStartup) throws Exception {
        File appBase = new File(getTemporaryDirectory(), "farm-webapps");
        Assert.assertTrue(new File(appBase, "farm").mkdirs());
        addDeleteOnTearDown(appBase);
        return startHost(appBase, deployOnStartup);
    }


    private Host startHost(File appBase, boolean deployOnStartup) throws Exception {
        Tomcat tomcat = getTomcatInstance();

        StandardHost host = (StandardHost) tomcat.getHost();
        host.setAppBase(appBase.getAbsolutePath());
        host.setAutoDeploy(false);
        host.setDeployOnStartup(deployOnStartup);
        host.addLifecycleListener(new HostConfig());

        tomcat.start();
        return host;
    }


    private FarmWarDeployer createDeployer(Host host) throws Exception {
        CatalinaCluster cluster = EasyMock.createNiceMock(CatalinaCluster.class);
        EasyMock.expect(cluster.getContainer()).andReturn(host).anyTimes();
        EasyMock.expect(cluster.getMembers()).andReturn(new Member[0]).anyTimes();
        EasyMock.replay(cluster);
        FarmWarDeployer deployer = new FarmWarDeployer();
        deployer.setCluster(cluster);
        deployer.start();
        return deployer;
    }
}
