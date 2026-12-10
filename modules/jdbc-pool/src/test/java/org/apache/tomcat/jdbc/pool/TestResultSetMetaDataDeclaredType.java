/*
 *  Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements.  See the NOTICE file distributed with
 *  this work for additional information regarding copyright ownership.
 *  The ASF licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.apache.tomcat.jdbc.pool;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * A driver whose result set also implements ResultSetMetaData and answers
 * getMetaData() with itself (the way sqlite-jdbc does) must not have that
 * value sealed in a ResultSet-only proxy, or the call fails with a
 * ClassCastException.
 */
public class TestResultSetMetaDataDeclaredType {

    @Test
    public void getMetaDataHandsBackTheDriversObject() throws Exception {
        getMetaDataThroughPool(false);
    }

    @Test
    public void getMetaDataHandsBackTheDriversObjectWithResetAbandonedTimer() throws Exception {
        getMetaDataThroughPool(true);
    }

    private void getMetaDataThroughPool(boolean withTimer) throws Exception {
        PoolProperties p = new PoolProperties();
        p.setDataSource(stubDriver());
        p.setMaxActive(1);
        if (withTimer) {
            p.setJdbcInterceptors("org.apache.tomcat.jdbc.pool.interceptor.ResetAbandonedTimer");
        }
        DataSource ds = new DataSource(p);
        ds.createPool();
        try (Connection con = ds.getConnection();
                Statement st = con.createStatement();
                ResultSet rs = st.executeQuery("select 1")) {
            Assertions.assertEquals(1, rs.getMetaData().getColumnCount());
        } finally {
            ds.close(true);
        }
    }

    /*
     * A javax.sql.DataSource, a Connection and a Statement whose
     * executeQuery answers with an object implementing ResultSet AND
     * ResultSetMetaData, answering getMetaData() with itself - a stub of
     * how sqlite-jdbc's result set is shaped. Every other call answers
     * the type's default value.
     */
    private static javax.sql.DataSource stubDriver() {
        ClassLoader cl = TestResultSetMetaDataDeclaredType.class.getClassLoader();
        InvocationHandler driver = new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) {
                switch (method.getName()) {
                case "getConnection":
                    return Proxy.newProxyInstance(cl, new Class<?>[] { Connection.class }, this);
                case "createStatement":
                    return Proxy.newProxyInstance(cl, new Class<?>[] { Statement.class }, this);
                case "executeQuery":
                    return Proxy.newProxyInstance(cl, new Class<?>[] { ResultSet.class,
                            ResultSetMetaData.class }, this);
                case "getMetaData":
                    return proxy;
                case "getColumnCount":
                    return Integer.valueOf(1);
                default:
                    Class<?> type = method.getReturnType();
                    if (!type.isPrimitive()) {
                        return null;
                    }
                    return type == boolean.class ? Boolean.FALSE : Integer.valueOf(0);
                }
            }
        };
        return (javax.sql.DataSource) Proxy.newProxyInstance(cl,
                new Class<?>[] { javax.sql.DataSource.class }, driver);
    }
}
