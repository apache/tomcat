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

/**
 * Defines how long a {@link Tomcat} instance used by a {@link TomcatBaseTest} lives and where its configuration comes
 * from. Select the scope with {@link TomcatLifecycle}.
 */
public enum TomcatScope {

    /**
     * One Tomcat instance is created, configured by {@link TomcatBaseTest#configureCommon()} and started for the first
     * test that needs it. It is shared by every test in the class (or, for parameterised tests, by every test with the
     * same {@link TomcatBaseTest#getSharedTomcatKey()}) and destroyed at the end of the class.
     * <p>
     * Tests must not modify the server side configuration. A test that fails, or that leaves the shared instance
     * stopped, causes it to be discarded and rebuilt for the next test.
     */
    PER_CLASS,

    /**
     * A new Tomcat instance is created for every test and is configured and started by
     * {@link TomcatBaseTest#configureCommon()}. This gives the isolation of {@link #PER_TEST_CUSTOM} with the common
     * configuration of {@link #PER_CLASS}.
     */
    PER_TEST_COMMON,

    /**
     * A new Tomcat instance is created for every test. It has a connector but is otherwise unconfigured: the test (or
     * its {@code setUp()}) is responsible for configuring and starting it. This is the behaviour of
     * {@link TomcatBaseTest} before scopes were introduced and is the default.
     */
    PER_TEST_CUSTOM
}
