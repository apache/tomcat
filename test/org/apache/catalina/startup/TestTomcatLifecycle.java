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

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import javax.management.ObjectName;

import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.FixMethodOrder;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TestName;
import org.junit.runners.MethodSorters;

import org.apache.catalina.Context;
import org.apache.catalina.LifecycleState;
import org.apache.tomcat.util.modeler.Registry;

/**
 * Tests the three {@link TomcatScope}s. The class default is {@link TomcatScope#PER_CLASS}; individual methods override
 * it.
 * <p>
 * The order of the tests is fixed so that the tests can check that a shared instance is discarded when a per-test
 * instance is created, and that it is rebuilt after a test stops it, after it is marked dirty (what happens when a test
 * fails) and when the key changes. Each check is only made if the test that sets it up has just run so that individual
 * tests can still be run on their own.
 */
@TomcatLifecycle(TomcatScope.PER_CLASS)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
public class TestTomcatLifecycle extends TomcatBaseTest {

    private static final String OTHER_KEY_PREFIX = "test09";
    private static final int SHARED_TESTS = 7;
    private static final int SHARED_INSTANCES = 6;

    private static final Map<Tomcat,Boolean> sharedInstances = new IdentityHashMap<>();
    private static final List<Tomcat> configuredInstances = new ArrayList<>();
    private static int sharedRuns;
    private static int perTestCommonRuns;
    private static int perTestCustomRuns;
    private static boolean forcePerTest;
    private static Tomcat previousShared;
    private static int previousSharedStep;

    @Rule
    public final TestName testName = new TestName();

    @BeforeClass
    public static void init() {
        forcePerTest = Boolean.getBoolean("tomcat.test.forcePerTest");
        sharedInstances.clear();
        configuredInstances.clear();
        sharedRuns = 0;
        perTestCommonRuns = 0;
        perTestCustomRuns = 0;
        previousShared = null;
        previousSharedStep = 0;
    }

    @AfterClass
    public static void checkCounts() {
        /*
         * PER_TEST_CUSTOM must never call configureCommon(). Every other test configures one instance, except that
         * the PER_CLASS tests share instances. If the scope is being forced they are PER_TEST_COMMON as well. The
         * tests may be run selectively so the expected numbers are derived from what actually ran.
         */
        Assert.assertTrue(perTestCustomRuns <= 1);
        if (forcePerTest) {
            Assert.assertTrue(sharedInstances.isEmpty());
            Assert.assertEquals(sharedRuns + perTestCommonRuns, configuredInstances.size());
        } else {
            Assert.assertEquals(sharedInstances.size() + perTestCommonRuns, configuredInstances.size());
            Assert.assertEquals(Boolean.valueOf(sharedRuns > 0), Boolean.valueOf(!sharedInstances.isEmpty()));
            if (sharedRuns == SHARED_TESTS) {
                Assert.assertEquals(SHARED_INSTANCES, sharedInstances.size());
            }
        }
    }


    @Override
    protected Object getSharedTomcatKey() {
        return testName.getMethodName().startsWith(OTHER_KEY_PREFIX) ? "other" : "default";
    }


    @Override
    protected void configureCommon() throws Exception {
        configuredInstances.add(getTomcatInstance());

        Context ctx = getProgrammaticRootContext();
        Tomcat.addServlet(ctx, "hello", new HelloWorldServlet());
        ctx.addServletMapping("/", "hello");
    }


    private void checkServing() throws Exception {
        Assert.assertEquals(LifecycleState.STARTED, getTomcatInstance().getServer().getState());
        Assert.assertEquals(HelloWorldServlet.RESPONSE_TEXT, getUrl("http://localhost:" + getPort() + "/").toString());
        // Instances share a JMX domain so a second instance must not have displaced this one's MBeans
        Assert.assertTrue(Registry.getRegistry(null, null).getMBeanServer()
                .isRegistered(new ObjectName("Tomcat:type=Engine")));
    }


    /**
     * Checks that the instance is serving and that it is, or is not, the instance used by the previous shared test. The
     * relationship is only checked if the previous shared test is the one that sets it up.
     *
     * @param step       The position of this test among the shared tests
     * @param expectSame Should this be the instance used by the previous shared test
     */
    private void checkShared(int step, boolean expectSame) throws Exception {
        sharedRuns++;
        checkServing();
        Tomcat tomcat = getTomcatInstance();
        if (!forcePerTest) {
            sharedInstances.put(tomcat, Boolean.TRUE);
            if (previousSharedStep == step - 1 && previousShared != null) {
                if (expectSame) {
                    Assert.assertSame(previousShared, tomcat);
                } else {
                    Assert.assertNotSame(previousShared, tomcat);
                }
            }
        }
        previousShared = tomcat;
        previousSharedStep = step;
    }


    @Test
    public void test01SharedFirst() throws Exception {
        checkShared(1, false);
    }


    @Test
    @TomcatLifecycle(TomcatScope.PER_TEST_COMMON)
    public void test02PerTestCommon() throws Exception {
        perTestCommonRuns++;
        checkServing();
        Assert.assertFalse(sharedInstances.containsKey(getTomcatInstance()));
    }


    @Test
    public void test03SharedAfterPerTest() throws Exception {
        /*
         * Per-test instances use the same JMX domain and directories as the shared instance so it is discarded when
         * one is created and this test must be given a new one.
         */
        checkShared(2, false);
    }


    @Test
    @TomcatLifecycle(TomcatScope.PER_TEST_CUSTOM)
    public void test04PerTestCustom() throws Exception {
        perTestCustomRuns++;
        // Not configured and not started
        Assert.assertEquals(LifecycleState.NEW, getTomcatInstance().getServer().getState());
        Assert.assertFalse(sharedInstances.containsKey(getTomcatInstance()));
        Assert.assertFalse(configuredInstances.contains(getTomcatInstance()));

        // The test is free to configure the instance itself
        Context ctx = getProgrammaticRootContext();
        Tomcat.addServlet(ctx, "custom", new HelloWorldServlet());
        ctx.addServletMapping("/custom", "custom");
        getTomcatInstance().start();
        Assert.assertEquals(HelloWorldServlet.RESPONSE_TEXT,
                getUrl("http://localhost:" + getPort() + "/custom").toString());
    }


    @Test
    public void test05SharedThenStop() throws Exception {
        // The preceding PER_TEST_CUSTOM test also discarded the shared instance
        checkShared(3, false);
        // Tests should not do this. The next test must not be given a stopped instance.
        getTomcatInstance().stop();
    }


    @Test
    public void test06SharedAfterStop() throws Exception {
        checkShared(4, false);
    }


    @Test
    public void test07SharedThenDirty() throws Exception {
        checkShared(5, true);
        // What happens when a test fails
        TomcatFixture.markSharedDirty();
    }


    @Test
    public void test08SharedAfterDirty() throws Exception {
        checkShared(6, false);
    }


    @Test
    public void test09SharedOtherKey() throws Exception {
        // A different key must not be given the instance built for the previous one
        checkShared(7, false);
    }
}
