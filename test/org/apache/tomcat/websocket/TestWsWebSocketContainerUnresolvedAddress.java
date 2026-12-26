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
package org.apache.tomcat.websocket;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.util.Collections;
import java.util.List;

import javax.websocket.ClientEndpointConfig;
import javax.websocket.ContainerProvider;
import javax.websocket.DeploymentException;
import javax.websocket.WebSocketContainer;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.startup.LoggingBaseTest;
import org.apache.tomcat.util.res.StringManager;
import org.apache.tomcat.websocket.TesterMessageCountClient.TesterProgrammaticEndpoint;

/**
 * A host name that cannot be resolved must be reported with a DeploymentException. The tests are not
 * part of {@link TestWsWebSocketContainer} as that class is also run through a proxy by a sub-class.
 */
public class TestWsWebSocketContainerUnresolvedAddress extends LoggingBaseTest {

    private static final StringManager sm = StringManager.getManager(WsWebSocketContainer.class);


    @Test
    public void testConnectToServerEndpointUnknownHost() throws Exception {
        WebSocketContainer wsContainer = ContainerProvider.getWebSocketContainer();
        try {
            wsContainer.connectToServer(TesterProgrammaticEndpoint.class,
                    ClientEndpointConfig.Builder.create().build(), new URI("ws://no-such-host.invalid:8080/"));
            Assert.fail("The connection was established");
        } catch (DeploymentException e) {
            Assert.assertEquals(
                    sm.getString("wsWebSocketContainer.unresolvedAddress", "no-such-host.invalid", "8080"),
                    e.getMessage());
        }
    }


    @Test
    public void testConnectToServerEndpointUnknownProxyHost() throws Exception {
        ProxySelector previous = ProxySelector.getDefault();
        ProxySelector.setDefault(new ProxySelector() {

            @Override
            public List<Proxy> select(URI uri) {
                return Collections.singletonList(new Proxy(Proxy.Type.HTTP,
                        InetSocketAddress.createUnresolved("no-such-proxy.invalid", 3128)));
            }

            @Override
            public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
                // NO-OP
            }
        });
        try {
            WebSocketContainer wsContainer = ContainerProvider.getWebSocketContainer();
            wsContainer.connectToServer(TesterProgrammaticEndpoint.class,
                    ClientEndpointConfig.Builder.create().build(), new URI("ws://localhost:8080/"));
            Assert.fail("The connection was established");
        } catch (DeploymentException e) {
            Assert.assertEquals(
                    sm.getString("wsWebSocketContainer.unresolvedAddress", "no-such-proxy.invalid", "3128"),
                    e.getMessage());
        } finally {
            ProxySelector.setDefault(previous);
        }
    }
}
