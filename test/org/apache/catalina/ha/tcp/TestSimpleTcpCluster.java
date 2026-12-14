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
package org.apache.catalina.ha.tcp;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.management.MBeanServer;
import javax.management.ObjectName;

import jakarta.servlet.ServletException;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Engine;
import org.apache.catalina.JmxEnabled;
import org.apache.catalina.Lifecycle;
import org.apache.catalina.LifecycleException;
import org.apache.catalina.LifecycleState;
import org.apache.catalina.Valve;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.ha.CatalinaCluster;
import org.apache.catalina.ha.ClusterValve;
import org.apache.catalina.ha.session.JvmRouteBinderValve;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.catalina.tribes.ManagedChannel;
import org.apache.catalina.tribes.TesterUtil;
import org.apache.catalina.tribes.group.GroupChannel;
import org.apache.catalina.tribes.transport.ReceiverBase;
import org.apache.catalina.valves.ValveBase;
import org.apache.tomcat.util.modeler.Registry;

public class TestSimpleTcpCluster extends TomcatBaseTest {

    /**
     * Stopping the cluster removes the cluster valves from the container
     * pipeline, which also destroys them. Starting the cluster again must
     * register new valve instances, otherwise session replication and jvmRoute
     * binding are silently lost.
     */
    @Test
    public void testClusterStopStartReusesDefaultValves() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        SimpleTcpCluster cluster = createCluster(tomcat);
        tomcat.start();

        Engine engine = tomcat.getEngine();

        Valve[] initialValves = findClusterValves(engine);
        Assert.assertEquals(2, initialValves.length);
        for (Valve valve : initialValves) {
            Assert.assertEquals(LifecycleState.STARTED, ((Lifecycle) valve).getState());
        }

        // Stop and start the cluster, as the JMX start/stop operations allow
        cluster.stop();

        // The valves are removed from the pipeline but are stopped, not destroyed, so they can be used again
        Assert.assertEquals(0, findClusterValves(engine).length);
        for (Valve valve : initialValves) {
            Assert.assertEquals(LifecycleState.STOPPED, ((Lifecycle) valve).getState());
            Assert.assertNull(((ClusterValve) valve).getCluster());
        }

        cluster.start();

        // The same valves are added to the pipeline and started again
        Valve[] restartedValves = findClusterValves(engine);
        Assert.assertEquals(2, restartedValves.length);
        for (Valve initialValve : initialValves) {
            Assert.assertTrue(Arrays.asList(restartedValves).contains(initialValve));
            Assert.assertEquals(LifecycleState.STARTED, ((Lifecycle) initialValve).getState());
            Assert.assertSame(cluster, ((ClusterValve) initialValve).getCluster());
        }

        // The valves are destroyed when the cluster is destroyed
        tomcat.stop();
        tomcat.destroy();
        for (Valve valve : initialValves) {
            Assert.assertEquals(LifecycleState.DESTROYED, ((Lifecycle) valve).getState());
        }
    }


    @Test
    public void testClusterStopStartKeepsConfiguredValve() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        SimpleTcpCluster cluster = createCluster(tomcat);
        ReplicationValve configuredValve = new ReplicationValve();
        configuredValve.setFilter(".*\\.gif");
        cluster.addValve(configuredValve);
        tomcat.start();

        Engine engine = tomcat.getEngine();
        Assert.assertArrayEquals(new Valve[] { configuredValve }, findClusterValves(engine));

        cluster.stop();
        cluster.start();

        // The configured valve, and so its configuration, is retained and no default valves are added
        Assert.assertArrayEquals(new Valve[] { configuredValve }, findClusterValves(engine));
        Assert.assertEquals(LifecycleState.STARTED, configuredValve.getState());
        Assert.assertEquals(".*\\.gif", configuredValve.getFilter());

        tomcat.stop();
        tomcat.destroy();
        Assert.assertEquals(LifecycleState.DESTROYED, configuredValve.getState());
    }


    @Test
    public void testEngineStopStartReusesValves() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        createCluster(tomcat);
        tomcat.start();

        Engine engine = tomcat.getEngine();
        Valve[] initialValves = findClusterValves(engine);
        Assert.assertEquals(2, initialValves.length);

        engine.stop();
        Assert.assertEquals(0, findClusterValves(engine).length);
        for (Valve valve : initialValves) {
            Assert.assertEquals(LifecycleState.STOPPED, ((Lifecycle) valve).getState());
        }
        engine.start();

        Valve[] restartedValves = findClusterValves(engine);
        Assert.assertEquals(2, restartedValves.length);
        for (Valve valve : initialValves) {
            Assert.assertTrue(Arrays.asList(restartedValves).contains(valve));
            Assert.assertEquals(LifecycleState.STARTED, ((Lifecycle) valve).getState());
        }

        tomcat.stop();
        tomcat.destroy();
    }


    @Test
    public void testReplacedClusterValvesAreDestroyed() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        createCluster(tomcat);
        tomcat.start();

        Engine engine = tomcat.getEngine();
        Valve[] originalValves = findClusterValves(engine);
        Assert.assertEquals(2, originalValves.length);

        SimpleTcpCluster replacement = createCluster(tomcat);

        // The cluster that was replaced is destroyed, which also destroys its valves
        for (Valve valve : originalValves) {
            Assert.assertEquals(LifecycleState.DESTROYED, ((Lifecycle) valve).getState());
        }
        // Only the valves of the new cluster remain
        Valve[] replacementValves = findClusterValves(engine);
        Assert.assertEquals(2, replacementValves.length);
        for (Valve valve : replacementValves) {
            Assert.assertEquals(LifecycleState.STARTED, ((Lifecycle) valve).getState());
            Assert.assertSame(replacement, ((ClusterValve) valve).getCluster());
            Assert.assertFalse(Arrays.asList(originalValves).contains(valve));
        }

        // The new valves use the same JMX names as the valves they replaced. Destroying the old valves must not have
        // unregistered them.
        MBeanServer mbeanServer = Registry.getRegistry(null).getMBeanServer();
        for (Valve valve : replacementValves) {
            ObjectName oname = ((JmxEnabled) valve).getObjectName();
            Assert.assertNotNull(oname);
            Assert.assertTrue(oname.toString(), mbeanServer.isRegistered(oname));
        }

        tomcat.stop();
        tomcat.destroy();
    }


    /**
     * The built-in cluster valves look up the cluster themselves if they are started without one, which hides a valve
     * being started before it has been given its cluster. A valve that requires the cluster when it starts does not.
     */
    @Test
    public void testConfiguredValveHasClusterWhenRestarted() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        SimpleTcpCluster cluster = createCluster(tomcat);
        ClusterRequiredValve valve = new ClusterRequiredValve();
        cluster.addValve(valve);
        tomcat.start();

        Engine engine = tomcat.getEngine();
        Assert.assertEquals(LifecycleState.STARTED, valve.getState());

        cluster.stop();
        Assert.assertNull(valve.getCluster());
        cluster.start();

        Assert.assertEquals(LifecycleState.STARTED, valve.getState());
        Assert.assertSame(cluster, valve.getCluster());
        Assert.assertTrue(Arrays.asList(engine.getPipeline().getValves()).contains(valve));

        tomcat.stop();
        tomcat.destroy();
    }


    private SimpleTcpCluster createCluster(Tomcat tomcat) {
        SimpleTcpCluster cluster = new SimpleTcpCluster();
        GroupChannel channel = (GroupChannel) cluster.getChannel();
        ((ReceiverBase) channel.getChannelReceiver()).setHost("localhost");
        ((ReceiverBase) channel.getChannelReceiver()).setPort(0);
        // Avoid discovering unrelated cluster members and waiting for their session state.
        TesterUtil.addRandomDomain(new ManagedChannel[] { channel });
        tomcat.getEngine().setCluster(cluster);
        return cluster;
    }

    private Valve[] findClusterValves(Engine engine) {
        List<Valve> clusterValves = new ArrayList<>();
        for (Valve valve : engine.getPipeline().getValves()) {
            if (valve instanceof ReplicationValve || valve instanceof JvmRouteBinderValve) {
                clusterValves.add(valve);
            }
        }
        return clusterValves.toArray(new Valve[0]);
    }

    private static class ClusterRequiredValve extends ValveBase implements ClusterValve {

        private CatalinaCluster cluster;

        ClusterRequiredValve() {
            super(false);
        }

        @Override
        public CatalinaCluster getCluster() {
            return cluster;
        }

        @Override
        public void setCluster(CatalinaCluster cluster) {
            this.cluster = cluster;
        }

        @Override
        protected void startInternal() throws LifecycleException {
            if (cluster == null) {
                throw new LifecycleException("The cluster must be set before the valve is started");
            }
            super.startInternal();
        }

        @Override
        public void invoke(Request request, Response response) throws IOException, ServletException {
            getNext().invoke(request, response);
        }
    }
}
