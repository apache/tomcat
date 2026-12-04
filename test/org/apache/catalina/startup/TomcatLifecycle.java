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

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Selects the {@link TomcatScope} used by a {@link TomcatBaseTest}.
 * <p>
 * When placed on a class it sets the default for every test in that class and its sub-classes. When placed on a test
 * method it overrides the class level setting for that test only. If the annotation is absent the scope is
 * {@link TomcatScope#PER_TEST_CUSTOM}.
 * <p>
 * Setting the system property {@code tomcat.test.forcePerTest} to {@code true} (Ant property
 * {@code test.forcePerTest}) downgrades every {@link TomcatScope#PER_CLASS} to {@link TomcatScope#PER_TEST_COMMON}.
 * A test that passes with that setting but fails without it is sharing state between tests.
 */
@Documented
@Inherited
@Retention(RetentionPolicy.RUNTIME)
@Target({ ElementType.TYPE, ElementType.METHOD })
public @interface TomcatLifecycle {

    /**
     * @return The scope to use
     */
    TomcatScope value();
}
