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
package org.apache.naming.factory;

import java.sql.Connection;
import java.sql.SQLException;

import javax.sql.DataSource;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.dbcp.dbcp2.datasources.SharedPoolDataSource;

public class TestDataSourceLinkFactory {

    @Test
    public void testWrapDataSourceWithInheritedInterface() throws Exception {
        CredentialsDataSource dataSource = new CredentialsDataSource();

        // The DataSource interface is implemented by a super class
        Object wrapped = new DataSourceLinkFactory().wrapDataSource(dataSource, "foo", "foopass");

        Assert.assertTrue(wrapped instanceof DataSource);
        ((DataSource) wrapped).getConnection();
        Assert.assertEquals("foo", dataSource.userName);
        Assert.assertEquals("foopass", dataSource.password);
    }


    private static class CredentialsDataSource extends SharedPoolDataSource {

        private static final long serialVersionUID = 1L;

        private String userName;
        private String password;

        @Override
        public Connection getConnection(String userName, String password) throws SQLException {
            this.userName = userName;
            this.password = password;
            return null;
        }
    }
}
