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

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.util.Collections;
import java.util.List;

import org.junit.rules.ExternalResource;

/**
 * Routes the WebSocket client connections of a test via a forward proxy.
 * <p>
 * The WebSocket client implementation obtains its proxy from the JVM-wide default {@link ProxySelector}. To route a
 * test's connections via a locally started forward proxy without changing production code, and without modifying the
 * JVM-wide proxy system properties, this rule replaces the default selector for the duration of the test with a
 * selector that returns the forward proxy for the endpoint under test and delegates every other destination to the
 * previous default selector.
 * <p>
 * Note that the JVM-wide default selector is still replaced while the rule is active: tests using this rule must not
 * run concurrently with other tests in the same JVM. The standard test runner isolates test classes in separate
 * JVMs.
 */
public final class TesterProxySelector extends ExternalResource {

    private String host;
    private int port = -1;
    private ProxySelector previous;
    private boolean installed;
    private int httpSelections;
    private int routedSelections;


    /**
     * Routes connections to the given endpoint via the forward proxy that listens on the given port. May only be
     * called once while the rule is active.
     *
     * @param host      The host of the endpoint whose connections are routed via the proxy
     * @param port      The port of the endpoint whose connections are routed via the proxy
     * @param proxyPort The port the forward proxy listens on
     */
    public void useProxy(String host, int port, int proxyPort) {
        if (installed) {
            throw new IllegalStateException("The proxy is already configured for this test");
        }
        if (host == null || host.isEmpty() || port <= 0 || proxyPort <= 0) {
            throw new IllegalArgumentException("A non-empty host and positive ports are required");
        }
        this.host = host;
        this.port = port;
        previous = ProxySelector.getDefault();
        installed = true;
        httpSelections = 0;
        routedSelections = 0;
        ProxySelector.setDefault(
                new Selector(new Proxy(Proxy.Type.HTTP, new InetSocketAddress(host, proxyPort))));
    }


    /**
     * Returns the number of HTTP and HTTPS selections the installed selector has seen.
     *
     * @return The number of HTTP and HTTPS selections
     */
    public int getHttpSelections() {
        return httpSelections;
    }


    /**
     * Returns the number of selections that were routed via the forward proxy, that is the selections for the
     * endpoint under test.
     *
     * @return The number of selections routed via the proxy
     */
    public int getRoutedSelections() {
        return routedSelections;
    }


    /**
     * Restores the default proxy selector that was active before {@link #useProxy(String, int, int)} was called.
     * Does nothing if no proxy was configured, for example because set-up was skipped.
     */
    @Override
    protected void after() {
        if (installed) {
            installed = false;
            ProxySelector.setDefault(previous);
            previous = null;
            host = null;
            port = -1;
        }
    }


    /**
     * The selector installed while the rule is active. Routes the endpoint under test via the forward proxy and
     * delegates everything else, including non-HTTP selections such as the raw sockets used for the proxy's own
     * readiness check, to the previous default selector.
     */
    private final class Selector extends ProxySelector {

        private final Proxy proxy;


        Selector(Proxy proxy) {
            this.proxy = proxy;
        }


        @Override
        public List<Proxy> select(URI uri) {
            if (isHttp(uri)) {
                httpSelections++;
                if (isEndpoint(uri)) {
                    routedSelections++;
                    return Collections.singletonList(proxy);
                }
            }
            return selectPrevious(uri);
        }


        @Override
        public void connectFailed(URI uri, SocketAddress socketAddress, IOException ioe) {
            // A failure of the test's own proxy is reported by the client that tried to connect to it. Failures
            // for delegated destinations are of interest to the selector they came from.
            if (!isEndpoint(uri)) {
                ProxySelector selector = previous;
                if (selector != null) {
                    selector.connectFailed(uri, socketAddress, ioe);
                }
            }
        }


        private boolean isEndpoint(URI uri) {
            return isHttp(uri) && host.equalsIgnoreCase(uri.getHost()) && uri.getPort() == port;
        }


        private boolean isHttp(URI uri) {
            String scheme = uri.getScheme();
            return "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme);
        }


        private List<Proxy> selectPrevious(URI uri) {
            ProxySelector selector = previous;
            if (selector == null) {
                return Collections.singletonList(Proxy.NO_PROXY);
            }
            return selector.select(uri);
        }
    }
}
