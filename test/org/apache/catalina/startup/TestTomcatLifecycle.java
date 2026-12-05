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

import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.LifecycleState;

/**
 * Tests the three {@link TomcatScope}s. The class default is {@link TomcatScope#PER_CLASS}; individual methods override
 * it. Nothing here depends on the order in which the tests run.
 */
@TomcatLifecycle(TomcatScope.PER_CLASS)
public class TestTomcatLifecycle extends TomcatBaseTest {

    private static final Map<Tomcat,Boolean> sharedInstances = new IdentityHashMap<>();
    private static final List<Tomcat> configuredInstances = new ArrayList<>();
    private static int perTestCommonRuns;
    private static boolean forcePerTest;

    @BeforeClass
    public static void init() {
        forcePerTest = Boolean.getBoolean("tomcat.test.forcePerTest");
    }

    @AfterClass
    public static void checkCounts() {
        /*
         * PER_TEST_CUSTOM must never call configureCommon(). One call for the shared instance plus one for each
         * PER_TEST_COMMON test. If the scope is being forced, every PER_CLASS test is PER_TEST_COMMON as well.
         */
        if (forcePerTest) {
            Assert.assertTrue(sharedInstances.isEmpty());
            Assert.assertEquals(3, configuredInstances.size());
        } else {
            Assert.assertEquals(1, sharedInstances.size());
            Assert.assertEquals(1 + perTestCommonRuns, configuredInstances.size());
        }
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
    }


    private void checkShared() throws Exception {
        checkServing();
        if (!forcePerTest) {
            sharedInstances.put(getTomcatInstance(), Boolean.TRUE);
        }
    }


    @Test
    public void testSharedA() throws Exception {
        checkShared();
    }


    @Test
    public void testSharedB() throws Exception {
        checkShared();
    }


    @Test
    @TomcatLifecycle(TomcatScope.PER_TEST_COMMON)
    public void testPerTestCommon() throws Exception {
        perTestCommonRuns++;
        checkServing();
        Assert.assertFalse(sharedInstances.containsKey(getTomcatInstance()));
    }


    @Test
    @TomcatLifecycle(TomcatScope.PER_TEST_CUSTOM)
    public void testPerTestCustom() throws Exception {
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
}
