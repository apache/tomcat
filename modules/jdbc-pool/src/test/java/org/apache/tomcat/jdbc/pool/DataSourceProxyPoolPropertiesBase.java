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
package org.apache.tomcat.jdbc.pool;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import org.apache.tomcat.jdbc.JdbcPoolBaseTest;

/**
 * Replacing a data source's whole configuration is a start-time operation. A
 * live pool keeps the configuration object it was built from; replacing the
 * data source's field afterwards would make its setters and getters operate on
 * a second object that the running pool never reads.
 */
abstract class DataSourceProxyPoolPropertiesBase extends JdbcPoolBaseTest {

    private static PoolProperties replacementProperties() {
        PoolProperties properties = new PoolProperties();
        properties.setUrl(getUrl());
        properties.setDriverClassName("org.h2.Driver");
        properties.setUsername("sa");
        properties.setPassword("");
        properties.setInitialSize(0);
        properties.setTimeBetweenEvictionRunsMillis(-1);
        properties.setJmxEnabled(false);
        return properties;
    }

    @Test
    void replacingTheConfigurationAfterPoolStartIsRejected() throws Exception {
        DataSource ds = newDataSource();
        ds.createPool();
        PoolConfiguration original = ds.getPoolProperties();

        UnsupportedOperationException failure = Assertions.assertThrows(UnsupportedOperationException.class,
                () -> ds.setPoolProperties(replacementProperties()));

        Assertions.assertTrue(failure.getMessage().contains("poolProperties"),
                "the refusal must name the property, was: " + failure.getMessage());
        Assertions.assertSame(original, ds.getPoolProperties(),
                "a rejected replacement must leave the configuration the running pool uses untouched");
    }

    @Test
    void replacingTheConfigurationAfterCloseIsRejected() throws Exception {
        DataSource ds = newDataSource();
        ds.createPool();
        ds.close();
        PoolConfiguration original = ds.getPoolProperties();

        UnsupportedOperationException failure = Assertions.assertThrows(UnsupportedOperationException.class,
                () -> ds.setPoolProperties(replacementProperties()));

        Assertions.assertTrue(failure.getMessage().contains("poolProperties"),
                "the refusal must name the property, was: " + failure.getMessage());
        Assertions.assertSame(original, ds.getPoolProperties(),
                "a closed data source must not accept a configuration replacement");
    }

    @Test
    void replacingTheConfigurationWithADisplayOnlyViewIsRejected() {
        DataSourceProxy display = new DataSourceProxy();

        IllegalArgumentException constructorFailure = Assertions.assertThrows(IllegalArgumentException.class,
                () -> new DataSourceProxy(display));
        IllegalArgumentException setterFailure = Assertions.assertThrows(IllegalArgumentException.class,
                () -> new DataSourceProxy().setPoolProperties(display));
        IllegalArgumentException poolFailure = Assertions.assertThrows(IllegalArgumentException.class,
                () -> new ConnectionPool(display));

        Assertions.assertTrue(constructorFailure.getMessage().contains("display-only"));
        Assertions.assertTrue(setterFailure.getMessage().contains("display-only"));
        Assertions.assertTrue(poolFailure.getMessage().contains("display-only"));
    }

    @Test
    void replacingTheConfigurationWithACustomImplementationIsRejectedBeforeValidation() {
        PoolProperties base = replacementProperties();
        base.setMaxActive(2);
        base.setInitialSize(1000);
        PoolConfiguration custom = (PoolConfiguration) Proxy.newProxyInstance(
                PoolConfiguration.class.getClassLoader(), new Class<?>[] { PoolConfiguration.class },
                (proxy, method, args) -> {
                    try {
                        return method.invoke(base, args);
                    } catch (InvocationTargetException x) {
                        throw x.getCause();
                    }
                });

        IllegalArgumentException constructorFailure = Assertions.assertThrows(IllegalArgumentException.class,
                () -> new DataSourceProxy(custom));
        IllegalArgumentException setterFailure = Assertions.assertThrows(IllegalArgumentException.class,
                () -> new DataSourceProxy().setPoolProperties(custom));
        IllegalArgumentException poolFailure = Assertions.assertThrows(IllegalArgumentException.class,
                () -> new ConnectionPool(custom));

        Assertions.assertTrue(constructorFailure.getMessage().contains("cannot be snapshotted"),
                "the constructor must reject a configuration that cannot be snapshotted");
        Assertions.assertTrue(setterFailure.getMessage().contains("cannot be snapshotted"),
                "the setter must reject a configuration that cannot be snapshotted");
        Assertions.assertTrue(poolFailure.getMessage().contains("cannot be snapshotted"),
                "the pool constructor must reject a configuration that cannot be snapshotted");
        Assertions.assertEquals(1000, base.getInitialSize(),
                "the rejected configuration must not have been modified by validation");
    }

    @Test
    void replacingTheConfigurationWithAJmxWrapperIsRejected() throws Exception {
        DataSource ds = newDataSource();
        ds.getPoolProperties().setJmxEnabled(true);
        ds.createPool();
        org.apache.tomcat.jdbc.pool.jmx.ConnectionPool wrapper = ds.getPool().getJmxPool();

        IllegalArgumentException constructorFailure = Assertions.assertThrows(IllegalArgumentException.class,
                () -> new DataSourceProxy(wrapper));
        IllegalArgumentException setterFailure = Assertions.assertThrows(IllegalArgumentException.class,
                () -> new DataSourceProxy().setPoolProperties(wrapper));
        IllegalArgumentException poolFailure = Assertions.assertThrows(IllegalArgumentException.class,
                () -> new ConnectionPool(wrapper));

        Assertions.assertTrue(constructorFailure.getMessage().contains("display-only"));
        Assertions.assertTrue(setterFailure.getMessage().contains("display-only"));
        Assertions.assertTrue(poolFailure.getMessage().contains("display-only"));
    }

    @Test
    void aNullPoolConfigurationIsRejectedWithAClearMessage() {
        IllegalArgumentException failure = Assertions.assertThrows(IllegalArgumentException.class,
                () -> new ConnectionPool(null),
                "a null pool configuration must fail with an explicit null-configuration error");
        Assertions.assertTrue(failure.getMessage().contains("PoolConfiguration cannot be null"),
                "the failure must explain the null configuration, was: " + failure.getMessage());
    }

    @Test
    void replacingTheConfigurationBeforePoolStartIsAccepted() {
        DataSource ds = new DataSource();
        PoolProperties properties = replacementProperties();

        Assertions.assertDoesNotThrow(() -> ds.setPoolProperties(properties));
        Assertions.assertSame(properties, ds.getPoolProperties());
    }
}
