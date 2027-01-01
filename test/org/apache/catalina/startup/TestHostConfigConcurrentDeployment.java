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
import java.io.FileWriter;
import java.io.IOException;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.After;
import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.Lifecycle;
import org.apache.catalina.LifecycleException;
import org.apache.catalina.LifecycleState;
import org.apache.catalina.core.StandardContext;
import org.apache.catalina.core.StandardHost;
import org.apache.catalina.session.StandardManager;
import org.apache.tomcat.util.scan.StandardJarScanner;

/**
 * Tests for {@link HostConfig#check(String)} when called concurrently, as the Manager does.
 */
public class TestHostConfigConcurrentDeployment extends TomcatBaseTest {

    /**
     * Upper bound for a step that is expected to complete.
     */
    private static final long TIMEOUT_SECONDS = 10;

    /**
     * Bound for a step that only completes if the code under test is correct, so that a failure is reported quickly.
     */
    private static final long SHORT_TIMEOUT_SECONDS = 5;

    private static volatile CyclicBarrier startBarrier;
    private static volatile CountDownLatch startEntered;
    private static volatile CountDownLatch startRelease;
    private static volatile boolean stopHostOnStart;
    private static volatile CountDownLatch contextStopEntered;
    private static volatile CountDownLatch contextStopRelease;
    private static final AtomicInteger starts = new AtomicInteger();

    private StandardHost host;
    private HostConfig hostConfig;
    private ExecutorService executor;
    private CountDownLatch stopEntered;
    private volatile Thread periodicThread;
    private final AtomicBoolean gateArmed = new AtomicBoolean();
    private final CountDownLatch atGate = new CountDownLatch(1);
    private final CountDownLatch gate = new CountDownLatch(1);


    @Override
    public void setUp() throws Exception {
        super.setUp();

        startBarrier = null;
        startEntered = new CountDownLatch(1);
        startRelease = null;
        stopHostOnStart = false;
        contextStopEntered = new CountDownLatch(1);
        contextStopRelease = null;
        starts.set(0);
        stopEntered = new CountDownLatch(1);

        Tomcat tomcat = getTomcatInstance();
        tomcat.getEngine().setBackgroundProcessorDelay(-1);

        host = (StandardHost) tomcat.getHost();
        // Registered first so it sees the event before HostConfig can block on it
        host.addLifecycleListener(event -> {
            if (Lifecycle.BEFORE_STOP_EVENT.equals(event.getType())) {
                stopEntered.countDown();
            }
        });

        hostConfig = new HostConfig() {
            @Override
            public boolean tryAddServiced(String name) {
                // Hold the periodic thread between its snapshot of the deployed applications and the claim
                if (Thread.currentThread() == periodicThread && gateArmed.compareAndSet(true, false)) {
                    atGate.countDown();
                    try {
                        gate.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                return super.tryAddServiced(name);
            }
        };
        hostConfig.setContextClass(BlockingContext.class.getName());
        host.addLifecycleListener(hostConfig);

        host.setContextClass(BlockingContext.class.getName());
        host.setAutoDeploy(false);
        host.setDeployOnStartup(false);

        File appBase = host.getAppBaseFile();
        for (String name : new String[] { "a", "b", "v##1", "v##2" }) {
            File dir = new File(appBase, name);
            Assert.assertTrue(dir.isDirectory() || dir.mkdirs());
            addDeleteOnTearDown(dir);
        }

        addDeleteOnTearDown(new File(tomcat.basedir, "/conf"));

        executor = Executors.newCachedThreadPool();
    }


    @After
    public void releaseAll() {
        // Never leave a blocked deployment behind if a test fails
        gate.countDown();
        CountDownLatch release = startRelease;
        if (release != null) {
            release.countDown();
        }
        CountDownLatch stopRelease = contextStopRelease;
        if (stopRelease != null) {
            stopRelease.countDown();
        }
        CyclicBarrier barrier = startBarrier;
        if (barrier != null) {
            barrier.reset();
        }
        if (executor != null) {
            executor.shutdownNow();
        }
    }


    @Test
    public void testDifferentApplicationsDeployInParallel() throws Exception {
        // Each start waits for the other so the test only passes if both run at the same time
        startBarrier = new CyclicBarrier(2);
        getTomcatInstance().start();

        Future<?> a = executor.submit(() -> hostConfig.check("/a"));
        Future<?> b = executor.submit(() -> hostConfig.check("/b"));

        a.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        b.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);

        Assert.assertEquals(2, starts.get());
        Assert.assertEquals(LifecycleState.STARTED, host.findChild("/a").getState());
        Assert.assertEquals(LifecycleState.STARTED, host.findChild("/b").getState());
    }


    @Test
    public void testSecondCheckOfSameApplicationReturnsAtOnce() throws Exception {
        startRelease = new CountDownLatch(1);
        getTomcatInstance().start();

        Future<?> first = executor.submit(() -> hostConfig.check("/a"));
        Assert.assertTrue(startEntered.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

        try {
            // The application is being serviced so the second call must neither wait nor deploy
            executor.submit(() -> hostConfig.check("/a")).get(SHORT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } finally {
            startRelease.countDown();
        }
        first.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);

        Assert.assertEquals(1, starts.get());
        Assert.assertEquals(LifecycleState.STARTED, host.findChild("/a").getState());
    }


    @Test
    public void testStopWaitsForDeployment() throws Exception {
        startRelease = new CountDownLatch(1);
        getTomcatInstance().start();

        Future<?> deploy = executor.submit(() -> hostConfig.check("/a"));
        Assert.assertTrue(startEntered.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

        Future<?> stop = executor.submit((Callable<Void>) () -> {
            host.stop();
            return null;
        });
        // Stop reaches the Host listeners only if the Host monitor is free, so do not require it
        stopEntered.await(2, TimeUnit.SECONDS);

        try {
            stop.get(500, TimeUnit.MILLISECONDS);
            Assert.fail("Host stopped while a deployment was in progress");
        } catch (TimeoutException e) {
            // Expected
        } finally {
            startRelease.countDown();
        }

        deploy.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        stop.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);

        Assert.assertEquals(LifecycleState.STOPPED, host.getState());
        Context context = (Context) host.findChild("/a");
        if (context != null) {
            Assert.assertNotEquals(LifecycleState.STARTED, context.getState());
        }
    }


    @Test
    public void testCheckWhenHostStopped() throws Exception {
        getTomcatInstance().start();
        host.stop();

        hostConfig.check("/b");
        Assert.assertNull(host.findChild("/b"));
        Assert.assertEquals(0, starts.get());

        host.start();
        hostConfig.check("/b");
        Assert.assertNotNull(host.findChild("/b"));
        Assert.assertEquals(LifecycleState.STARTED, host.findChild("/b").getState());
        Assert.assertEquals(1, starts.get());
    }


    @Test
    public void testHostBackgroundProcessNotBlockedByDeployment() throws Exception {
        startRelease = new CountDownLatch(1);
        getTomcatInstance().start();

        Future<?> deploy = executor.submit(() -> hostConfig.check("/a"));
        Assert.assertTrue(startEntered.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

        try {
            executor.submit(() -> host.backgroundProcess()).get(SHORT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } finally {
            startRelease.countDown();
        }
        deploy.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }


    @Test
    public void testDeploymentStopsHost() throws Exception {
        stopHostOnStart = true;
        getTomcatInstance().start();

        // The deploying thread stops the Host and must not wait for itself
        executor.submit(() -> hostConfig.check("/a")).get(SHORT_TIMEOUT_SECONDS, TimeUnit.SECONDS);

        Assert.assertEquals(LifecycleState.STOPPED, host.getState());
    }


    @Test
    public void testUndeployOldVersionUndeployedConcurrently() throws Exception {
        host.setUndeployOldVersions(true);
        getTomcatInstance().start();

        hostConfig.check("/v##1");
        hostConfig.check("/v##2");
        Context old = (Context) host.findChild("/v##1");
        Assert.assertNotNull(old);
        Assert.assertNotNull(host.findChild("/v##2"));

        // The old version is undeployed by another thread while it is being examined
        old.setManager(new StandardManager() {
            @Override
            public int getActiveSessions() {
                hostConfig.unmanageApp("/v##1");
                return 0;
            }
        });

        hostConfig.checkUndeploy();

        Assert.assertNull(host.findChild("/v##1"));
        Assert.assertNotNull(host.findChild("/v##2"));
    }


    @Test
    public void testPeriodicCheckSkipsApplicationReplacedConcurrently() throws Exception {
        host.setAutoDeploy(true);
        File descriptor = new File(host.getConfigBaseFile(), "a.xml");
        Assert.assertTrue(descriptor.getParentFile().isDirectory() || descriptor.getParentFile().mkdirs());
        addDeleteOnTearDown(descriptor);
        try (FileWriter writer = new FileWriter(descriptor)) {
            writer.write("<Context/>");
        } catch (IOException e) {
            Assert.fail(e.getMessage());
        }
        long past = System.currentTimeMillis() - 60000;
        Assert.assertTrue(descriptor.setLastModified(past));
        getTomcatInstance().start();

        hostConfig.check("/a");
        Context deployed = (Context) host.findChild("/a");
        Assert.assertNotNull(deployed);
        Assert.assertEquals(1, starts.get());

        // The periodic check takes its snapshot, then waits before claiming the application
        gateArmed.set(true);
        Future<?> periodic = executor.submit(() -> {
            periodicThread = Thread.currentThread();
            hostConfig.check();
        });
        Assert.assertTrue(atGate.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

        // The Manager replaces the application while the periodic check is waiting
        Assert.assertTrue(descriptor.setLastModified(past + 5000));
        hostConfig.check("/a");
        Context redeployed = (Context) host.findChild("/a");
        Assert.assertNotNull(redeployed);
        Assert.assertNotSame(deployed, redeployed);
        Assert.assertEquals(2, starts.get());

        gate.countDown();
        periodic.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);

        // The periodic check must not act on the application it examined before it was replaced
        Assert.assertSame(redeployed, host.findChild("/a"));
        Assert.assertEquals(LifecycleState.STARTED, redeployed.getState());
    }


    @Test
    public void testUndeployOldVersionRedeployedBeforeClaim() throws Exception {
        host.setUndeployOldVersions(true);
        File descriptor = new File(host.getConfigBaseFile(), "v##1.xml");
        Assert.assertTrue(descriptor.getParentFile().isDirectory() || descriptor.getParentFile().mkdirs());
        addDeleteOnTearDown(descriptor);
        try (FileWriter writer = new FileWriter(descriptor)) {
            writer.write("<Context/>");
        } catch (IOException e) {
            Assert.fail(e.getMessage());
        }
        long past = System.currentTimeMillis() - 60000;
        Assert.assertTrue(descriptor.setLastModified(past));
        getTomcatInstance().start();

        hostConfig.check("/v##1");
        hostConfig.check("/v##2");
        Context old = (Context) host.findChild("/v##1");
        Assert.assertNotNull(old);
        Assert.assertNotNull(host.findChild("/v##2"));
        Assert.assertEquals(2, starts.get());

        // The Manager redeploys the old version and is held while the old context stops
        contextStopRelease = new CountDownLatch(1);
        Assert.assertTrue(descriptor.setLastModified(past + 5000));
        Future<?> redeploy = executor.submit(() -> hostConfig.check("/v##1"));
        Assert.assertTrue(contextStopEntered.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

        // The periodic check finds the old context and waits before claiming it
        gateArmed.set(true);
        Future<?> periodic = executor.submit(() -> {
            periodicThread = Thread.currentThread();
            hostConfig.checkUndeploy();
        });
        Assert.assertTrue(atGate.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

        contextStopRelease.countDown();
        redeploy.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        Context redeployed = (Context) host.findChild("/v##1");
        Assert.assertNotNull(redeployed);
        Assert.assertNotSame(old, redeployed);

        gate.countDown();
        periodic.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);

        // The periodic check must not undeploy the new version on behalf of the old one
        Assert.assertSame(redeployed, host.findChild("/v##1"));
        Assert.assertEquals(LifecycleState.STARTED, redeployed.getState());
        Assert.assertTrue(descriptor.exists());
    }


    @Test
    public void testCheckUndeployWhileApplicationsComeAndGo() throws Exception {
        getTomcatInstance().start();
        hostConfig.deployed.put("/x", new HostConfig.DeployedApplication("/x", false));
        AtomicBoolean running = new AtomicBoolean(true);
        Future<?> churn = executor.submit(() -> {
            HostConfig.DeployedApplication app = new HostConfig.DeployedApplication("/y", false);
            while (running.get()) {
                hostConfig.deployed.put("/y", app);
                hostConfig.deployed.remove("/y");
            }
        });
        try {
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(SHORT_TIMEOUT_SECONDS);
            for (int i = 0; i < 100000 && System.nanoTime() < end; i++) {
                hostConfig.checkUndeploy();
            }
        } finally {
            running.set(false);
            churn.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        }
    }


    public static class BlockingContext extends StandardContext {

        public BlockingContext() {
            ((StandardJarScanner) getJarScanner()).setScanClassPath(false);
        }

        @Override
        protected synchronized void stopInternal() throws LifecycleException {
            CountDownLatch release = contextStopRelease;
            if (release != null) {
                contextStopEntered.countDown();
                try {
                    release.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            super.stopInternal();
        }

        @Override
        protected synchronized void startInternal() throws LifecycleException {
            starts.incrementAndGet();
            CountDownLatch entered = startEntered;
            if (entered != null) {
                entered.countDown();
            }
            if (stopHostOnStart) {
                getParent().stop();
                return;
            }
            try {
                CyclicBarrier barrier = startBarrier;
                if (barrier != null) {
                    barrier.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                }
                CountDownLatch release = startRelease;
                if (release != null && !release.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    throw new LifecycleException("Start was never released");
                }
            } catch (Exception e) {
                throw new LifecycleException(e);
            }
            super.startInternal();
        }
    }
}
