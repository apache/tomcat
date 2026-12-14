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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.Assert;
import org.junit.AssumptionViolatedException;
import org.junit.Test;
import org.junit.runner.Description;
import org.junit.runners.model.Statement;

/**
 * Tests the routing, delegation and restoration behaviour of {@link TesterProxySelector}. These tests do not
 * require httpd.
 */
public class TestProxySelectorRule {

    private static final String ENDPOINT_HOST = "localhost";
    private static final int ENDPOINT_PORT = 8080;
    private static final int PROXY_PORT = 3128;


    @Test
    public void testEndpointSelectionsAreRoutedViaTheProxy() {
        TesterProxySelector rule = new TesterProxySelector();
        ProxySelector original = ProxySelector.getDefault();
        try {
            rule.useProxy(ENDPOINT_HOST, ENDPOINT_PORT, PROXY_PORT);

            List<Proxy> proxies = ProxySelector.getDefault()
                    .select(URI.create("http://localhost:8080/echoAsync"));
            Assert.assertEquals(1, proxies.size());
            Assert.assertEquals(Proxy.Type.HTTP, proxies.get(0).type());
            Assert.assertTrue(proxies.get(0).address() instanceof InetSocketAddress);
            Assert.assertEquals(PROXY_PORT, ((InetSocketAddress) proxies.get(0).address()).getPort());

            // The client converts wss to https before selecting; host matching is case-insensitive.
            ProxySelector.getDefault().select(URI.create("https://LOCALHOST:8080/echoAsync"));
            Assert.assertEquals(2, rule.getHttpSelections());
            Assert.assertEquals(2, rule.getRoutedSelections());

            // Non-HTTP selections for the endpoint, such as the raw sockets used for readiness checks, are not
            // routed via the proxy.
            ProxySelector.getDefault().select(URI.create("socket://localhost:8080"));
            Assert.assertEquals(2, rule.getHttpSelections());
            Assert.assertEquals(2, rule.getRoutedSelections());
        } finally {
            rule.after();
        }
        Assert.assertSame(original, ProxySelector.getDefault());
    }


    @Test
    public void testOtherSelectionsDelegateToThePreviousSelector() {
        TesterProxySelector rule = new TesterProxySelector();
        ProxySelector original = ProxySelector.getDefault();
        RecordingSelector previous = new RecordingSelector();
        ProxySelector.setDefault(previous);
        try {
            rule.useProxy(ENDPOINT_HOST, ENDPOINT_PORT, PROXY_PORT);
            ProxySelector selector = ProxySelector.getDefault();

            selector.select(URI.create("http://other.example:80/"));
            selector.select(URI.create("http://localhost:9999/"));
            selector.select(URI.create("socket://localhost:8080"));
            Assert.assertEquals(2, rule.getHttpSelections());
            Assert.assertEquals(0, rule.getRoutedSelections());
            Assert.assertEquals(3, previous.selected.size());

            // Failures for destinations routed via the test's own proxy are not reported to the previous selector;
            // failures for delegated destinations are.
            selector.connectFailed(URI.create("http://localhost:8080/"),
                    new InetSocketAddress(ENDPOINT_HOST, PROXY_PORT), new IOException("proxy failure"));
            Assert.assertEquals(0, previous.failed.size());
            selector.connectFailed(URI.create("http://other.example:80/"),
                    new InetSocketAddress("other.example", 80), new IOException("direct failure"));
            Assert.assertEquals(1, previous.failed.size());

            rule.after();
            Assert.assertSame(previous, ProxySelector.getDefault());
        } finally {
            ProxySelector.setDefault(original);
        }
    }


    @Test
    public void testSelectionsDelegateToDirectConnectionWithoutPreviousSelector() {
        TesterProxySelector rule = new TesterProxySelector();
        ProxySelector original = ProxySelector.getDefault();
        ProxySelector.setDefault(null);
        try {
            rule.useProxy(ENDPOINT_HOST, ENDPOINT_PORT, PROXY_PORT);

            List<Proxy> proxies = ProxySelector.getDefault().select(URI.create("http://other.example:80/"));
            Assert.assertEquals(1, proxies.size());
            Assert.assertEquals(Proxy.NO_PROXY, proxies.get(0));
            Assert.assertEquals(1, rule.getHttpSelections());
            Assert.assertEquals(0, rule.getRoutedSelections());

            rule.after();
            // A null previous selector must be restored as null, not replaced with another selector.
            Assert.assertNull(ProxySelector.getDefault());
        } finally {
            ProxySelector.setDefault(original);
        }
    }


    @Test
    public void testRuleRestoresDefaultSelectorAfterCompletion() throws Throwable {
        ProxySelector original = ProxySelector.getDefault();
        TesterProxySelector rule = new TesterProxySelector();
        rule.apply(new Statement() {
            @Override
            public void evaluate() {
                rule.useProxy(ENDPOINT_HOST, ENDPOINT_PORT, PROXY_PORT);
                Assert.assertNotSame(original, ProxySelector.getDefault());
            }
        }, Description.createTestDescription(getClass(), "testRuleRestoresDefaultSelectorAfterCompletion"))
                .evaluate();
        Assert.assertSame(original, ProxySelector.getDefault());
    }


    @Test
    public void testRuleRestoresDefaultSelectorAfterFailure() throws Throwable {
        ProxySelector original = ProxySelector.getDefault();
        TesterProxySelector rule = new TesterProxySelector();
        try {
            rule.apply(new Statement() {
                @Override
                public void evaluate() {
                    rule.useProxy(ENDPOINT_HOST, ENDPOINT_PORT, PROXY_PORT);
                    throw new IllegalStateException("Simulated test failure");
                }
            }, Description.createTestDescription(getClass(), "testRuleRestoresDefaultSelectorAfterFailure"))
                    .evaluate();
            Assert.fail("The simulated failure was not propagated");
        } catch (IllegalStateException expected) {
            // The rule must not swallow the failure it restores after.
        }
        Assert.assertSame(original, ProxySelector.getDefault());
    }


    @Test
    public void testRuleRestoresDefaultSelectorWhenSetUpIsSkipped() throws Throwable {
        ProxySelector original = ProxySelector.getDefault();
        TesterProxySelector rule = new TesterProxySelector();
        try {
            rule.apply(new Statement() {
                @Override
                public void evaluate() {
                    // The proxy is never configured, for example because httpd is not available.
                    throw new AssumptionViolatedException("httpd not available");
                }
            }, Description.createTestDescription(getClass(), "testRuleRestoresDefaultSelectorWhenSetUpIsSkipped"))
                    .evaluate();
            Assert.fail("The assumption violation was not propagated");
        } catch (AssumptionViolatedException expected) {
            // Expected
        }
        Assert.assertSame(original, ProxySelector.getDefault());
    }


    @Test
    public void testProxyMayOnlyBeConfiguredOnce() {
        TesterProxySelector rule = new TesterProxySelector();
        try {
            rule.useProxy(ENDPOINT_HOST, ENDPOINT_PORT, PROXY_PORT);
            rule.useProxy(ENDPOINT_HOST, ENDPOINT_PORT, PROXY_PORT);
            Assert.fail("Configuring the proxy twice was not rejected");
        } catch (IllegalStateException expected) {
            // Expected
        } finally {
            rule.after();
        }
    }


    @Test
    public void testProxyConfigurationIsValidated() {
        TesterProxySelector rule = new TesterProxySelector();
        assertInvalidConfiguration(rule, null, ENDPOINT_PORT, PROXY_PORT);
        assertInvalidConfiguration(rule, "", ENDPOINT_PORT, PROXY_PORT);
        assertInvalidConfiguration(rule, ENDPOINT_HOST, 0, PROXY_PORT);
        assertInvalidConfiguration(rule, ENDPOINT_HOST, -1, PROXY_PORT);
        assertInvalidConfiguration(rule, ENDPOINT_HOST, ENDPOINT_PORT, 0);
        assertInvalidConfiguration(rule, ENDPOINT_HOST, ENDPOINT_PORT, -1);
        Assert.assertEquals(0, rule.getHttpSelections());
    }


    private void assertInvalidConfiguration(TesterProxySelector rule, String host, int port, int proxyPort) {
        try {
            rule.useProxy(host, port, proxyPort);
            Assert.fail("An invalid proxy configuration was accepted");
        } catch (IllegalArgumentException expected) {
            // Expected
        }
    }


    @Test
    public void testProxySystemPropertiesAreNotModified() {
        String proxyHost = System.getProperty("http.proxyHost");
        String proxyPort = System.getProperty("http.proxyPort");
        String nonProxyHosts = System.getProperty("http.nonProxyHosts");
        TesterProxySelector rule = new TesterProxySelector();
        try {
            rule.useProxy(ENDPOINT_HOST, ENDPOINT_PORT, PROXY_PORT);
            ProxySelector.getDefault().select(URI.create("http://localhost:8080/"));
            ProxySelector.getDefault().select(URI.create("http://other.example:80/"));
        } finally {
            rule.after();
        }
        Assert.assertEquals(proxyHost, System.getProperty("http.proxyHost"));
        Assert.assertEquals(proxyPort, System.getProperty("http.proxyPort"));
        Assert.assertEquals(nonProxyHosts, System.getProperty("http.nonProxyHosts"));
    }


    private static final class RecordingSelector extends ProxySelector {

        private final List<URI> selected = new ArrayList<>();
        private final List<URI> failed = new ArrayList<>();


        @Override
        public List<Proxy> select(URI uri) {
            selected.add(uri);
            return Collections.singletonList(Proxy.NO_PROXY);
        }


        @Override
        public void connectFailed(URI uri, SocketAddress socketAddress, IOException ioe) {
            failed.add(uri);
        }
    }
}
