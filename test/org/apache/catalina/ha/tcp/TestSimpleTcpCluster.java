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

import java.util.ArrayList;
import java.util.List;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Engine;
import org.apache.catalina.Lifecycle;
import org.apache.catalina.LifecycleState;
import org.apache.catalina.Valve;
import org.apache.catalina.ha.session.JvmRouteBinderValve;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.catalina.tribes.ManagedChannel;
import org.apache.catalina.tribes.TesterUtil;
import org.apache.catalina.tribes.group.GroupChannel;
import org.apache.catalina.tribes.transport.ReceiverBase;

public class TestSimpleTcpCluster extends TomcatBaseTest {

    /**
     * Stopping the cluster removes the cluster valves from the container
     * pipeline, which also destroys them. Starting the cluster again must
     * register new valve instances, otherwise session replication and jvmRoute
     * binding are silently lost.
     */
    @Test
    public void testClusterStopStartRecreatesValves() throws Exception {
        Tomcat tomcat = getTomcatInstance();

        SimpleTcpCluster cluster = new SimpleTcpCluster();
        GroupChannel channel = (GroupChannel) cluster.getChannel();
        ((ReceiverBase) channel.getChannelReceiver()).setHost("localhost");
        ((ReceiverBase) channel.getChannelReceiver()).setPort(0);
        // Avoid discovering unrelated cluster members and waiting for their session state.
        TesterUtil.addRandomDomain(new ManagedChannel[] { channel });
        tomcat.getEngine().setCluster(cluster);
        tomcat.start();

        Engine engine = tomcat.getEngine();

        Valve[] initialValves = findClusterValves(engine);
        Assert.assertEquals(2, initialValves.length);
        for (Valve valve : initialValves) {
            Assert.assertEquals(LifecycleState.STARTED, ((Lifecycle) valve).getState());
        }

        // Stop and start the cluster, as the JMX start/stop operations allow
        cluster.stop();
        cluster.start();

        Valve[] restartedValves = findClusterValves(engine);
        Assert.assertEquals(2, restartedValves.length);
        for (Valve valve : restartedValves) {
            Assert.assertEquals(LifecycleState.STARTED, ((Lifecycle) valve).getState());
            for (Valve initialValve : initialValves) {
                Assert.assertNotSame(initialValve, valve);
            }
        }

        tomcat.stop();
        tomcat.destroy();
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
}
