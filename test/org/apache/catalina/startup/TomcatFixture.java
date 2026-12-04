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
package org.apache.catalina.startup;

import java.io.File;
import java.net.InetAddress;
import java.util.Objects;

import org.junit.Assert;

import org.apache.catalina.Container;
import org.apache.catalina.Context;
import org.apache.catalina.Host;
import org.apache.catalina.LifecycleException;
import org.apache.catalina.LifecycleListener;
import org.apache.catalina.LifecycleState;
import org.apache.catalina.Manager;
import org.apache.catalina.Server;
import org.apache.catalina.Service;
import org.apache.catalina.connector.Connector;
import org.apache.catalina.core.AprLifecycleListener;
import org.apache.catalina.core.StandardServer;
import org.apache.catalina.session.ManagerBase;
import org.apache.catalina.session.StandardManager;
import org.apache.catalina.valves.AccessLogValve;
import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;
import org.apache.tomcat.util.scan.StandardJarScanner;

/**
 * Creates, starts and disposes of the {@link Tomcat} instances used by {@link TomcatBaseTest} and holds the single
 * instance that is shared when the scope is {@link TomcatScope#PER_CLASS}.
 * <p>
 * This class deliberately avoids anything that differs between the Servlet API namespaces so that it can be backported
 * without change.
 * <p>
 * Tests within a class run sequentially so no synchronisation is required. Ant forks a JVM per test class so the shared
 * state never spans classes in a build; {@link TomcatBaseTest} discards it after each class for IDE runs.
 */
final class TomcatFixture {

    private static final Log log = LogFactory.getLog(TomcatFixture.class);

    private static Tomcat shared;
    private static Object sharedKey;
    private static boolean sharedDirty;


    private TomcatFixture() {
        // Utility class. Hide default constructor.
    }


    /**
     * Create a Tomcat instance with a single connector listening on a random port on localhost. The instance is not
     * started.
     *
     * @param protocol         The protocol for the connector
     * @param accessLogEnabled Should an access log valve be added to the host
     *
     * @return The new instance
     *
     * @throws Exception If the instance cannot be created
     */
    static Tomcat create(String protocol, boolean accessLogEnabled) throws Exception {
        // Trigger loading of catalina.properties
        CatalinaProperties.getProperty("foo");

        File appBase = new File(LoggingBaseTest.getTemporaryDirectory(), "webapps");
        if (!appBase.exists() && !appBase.mkdir()) {
            Assert.fail("Unable to create appBase for test");
        }

        Tomcat tomcat = new TomcatWithFastSessionIDs();

        Connector connector = new Connector(protocol);
        // Listen only on localhost
        Assert.assertTrue(connector.setProperty("address", InetAddress.getByName("localhost").getHostAddress()));
        // Use random free port
        connector.setPort(0);
        // By default, a connector failure means a failed test
        connector.setThrowOnFailure(true);
        // Mainly set to reduce timeouts during async tests
        Assert.assertTrue(connector.setProperty("connectionTimeout", "3000"));
        tomcat.getService().addConnector(connector);
        tomcat.setConnector(connector);

        // Add AprLifecycleListener if we are using the Apr connector
        if (protocol.contains("Apr")) {
            StandardServer server = (StandardServer) tomcat.getServer();
            AprLifecycleListener listener = new AprLifecycleListener();
            listener.setSSLRandomSeed("/dev/urandom");
            server.addLifecycleListener(listener);
        }

        File catalinaBase = LoggingBaseTest.getTemporaryDirectory();
        tomcat.setBaseDir(catalinaBase.getAbsolutePath());
        tomcat.getHost().setAppBase(appBase.getAbsolutePath());

        if (accessLogEnabled) {
            String accessLogDirectory = System.getProperty("tomcat.test.reports");
            if (accessLogDirectory == null) {
                accessLogDirectory = new File(LoggingBaseTest.getBuildDirectory(), "logs").toString();
            }
            AccessLogValve alv = new AccessLogValve();
            alv.setDirectory(accessLogDirectory);
            alv.setPattern("%h %l %u %t \"%r\" %s %b %I %D");
            tomcat.getHost().getPipeline().addValve(alv);
        }

        return tomcat;
    }


    /**
     * Start the instance unless it has already been started (some configuration methods start it themselves).
     *
     * @param tomcat The instance to start
     *
     * @throws LifecycleException If the instance fails to start
     */
    static void start(Tomcat tomcat) throws LifecycleException {
        if (!tomcat.getServer().getState().isAvailable()) {
            tomcat.start();
        }
    }


    /**
     * Some tests call {@code stop()}, some call {@code destroy()} and some call neither. Make sure that both are
     * called, once, as necessary.
     *
     * @param tomcat The instance to dispose of
     *
     * @throws LifecycleException If the instance fails to stop or destroy
     */
    static void stopAndDestroy(Tomcat tomcat) throws LifecycleException {
        if (tomcat.server != null && tomcat.server.getState() != LifecycleState.DESTROYED) {
            if (tomcat.server.getState() != LifecycleState.STOPPED) {
                tomcat.stop();
            }
            tomcat.destroy();
        }
    }


    /**
     * @param key The key identifying the configuration the caller needs
     *
     * @return {@code true} if there is a shared instance for the given key that is started and has not been marked
     *             dirty
     */
    static boolean isSharedUsable(Object key) {
        if (shared == null || !Objects.equals(sharedKey, key)) {
            return false;
        }
        if (sharedDirty) {
            log.info("Discarding shared Tomcat instance after test failure");
            return false;
        }
        if (shared.server == null || shared.server.getState() != LifecycleState.STARTED) {
            log.warn("Discarding shared Tomcat instance as it is no longer started. " +
                    "A test should not stop or destroy a PER_CLASS instance.");
            return false;
        }
        return true;
    }


    static Tomcat getShared() {
        return shared;
    }


    static void setShared(Tomcat tomcat, Object key) {
        shared = tomcat;
        sharedKey = key;
        sharedDirty = false;
    }


    /**
     * Records that the shared instance can no longer be trusted, e.g. because a test failed, so that it is rebuilt
     * before the next test.
     */
    static void markSharedDirty() {
        if (shared != null) {
            sharedDirty = true;
        }
    }


    /**
     * Stop and destroy the shared instance, if there is one, and remove the files it created. The directories are
     * deleted here rather than after each test because other tests may still be using them.
     *
     * @throws LifecycleException If the instance fails to stop or destroy
     */
    static void discardShared() throws LifecycleException {
        Tomcat tomcat = shared;
        shared = null;
        sharedKey = null;
        sharedDirty = false;

        if (tomcat != null) {
            try {
                stopAndDestroy(tomcat);
            } finally {
                File catalinaBase = LoggingBaseTest.getTemporaryDirectory();
                ExpandWar.delete(new File(catalinaBase, "webapps"));
                ExpandWar.delete(new File(catalinaBase, "work"));
            }
        }
    }


    private static class TomcatWithFastSessionIDs extends Tomcat {

        @Override
        public Context addWebapp(Host host, String contextPath, String docBase, LifecycleListener config) {
            Context ctx = super.addWebapp(host, contextPath, docBase, config);
            /*
             * Scanning the class path for TLDs and web fragments adds seconds to every web application start and few
             * tests need it. Tests that do can re-enable it with
             * ((StandardJarScanner) ctx.getJarScanner()).setScanClassPath(true).
             */
            ((StandardJarScanner) ctx.getJarScanner()).setScanClassPath(false);
            return ctx;
        }


        @Override
        public void start() throws LifecycleException {
            // Use fast, insecure session ID generation for all tests
            Server server = getServer();
            for (Service service : server.findServices()) {
                Container e = service.getContainer();
                for (Container h : e.findChildren()) {
                    for (Container c : h.findChildren()) {
                        Manager m = ((Context) c).getManager();
                        if (m == null) {
                            m = new StandardManager();
                            ((Context) c).setManager(m);
                        }
                        if (m instanceof ManagerBase) {
                            ((ManagerBase) m).setSecureRandomClass("org.apache.catalina.startup.FastNonSecureRandom");
                        }
                    }
                }
            }
            super.start();
        }
    }
}
