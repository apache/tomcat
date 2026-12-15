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
package org.apache.tomcat.util.net.openssl;

import java.util.Arrays;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.util.net.SSLHostConfig;

public class TestOpenSSLUtil {

    /*
     * OpenSSL does not permit a session ID context that is longer than 32 bytes.
     */
    private static final int SSL_MAX_SID_CTX_LENGTH = 32;


    @Test
    public void testSessionIdContextSameForSameHost() {
        byte[] first = OpenSSLUtil.getSessionIdContext(createSSLHostConfig("a.example.com"));
        byte[] second = OpenSSLUtil.getSessionIdContext(createSSLHostConfig("a.example.com"));

        Assert.assertArrayEquals(first, second);
    }


    @Test
    public void testSessionIdContextSameForSameHostDifferentCase() {
        byte[] first = OpenSSLUtil.getSessionIdContext(createSSLHostConfig("a.example.com"));
        byte[] second = OpenSSLUtil.getSessionIdContext(createSSLHostConfig("A.Example.COM"));

        Assert.assertArrayEquals(first, second);
    }


    @Test
    public void testSessionIdContextDifferentForDifferentHosts() {
        byte[] defaultHost = OpenSSLUtil.getSessionIdContext(new SSLHostConfig());
        byte[] hostA = OpenSSLUtil.getSessionIdContext(createSSLHostConfig("a.example.com"));
        byte[] hostB = OpenSSLUtil.getSessionIdContext(createSSLHostConfig("b.example.com"));
        byte[] wildcard = OpenSSLUtil.getSessionIdContext(createSSLHostConfig("*.example.com"));

        Assert.assertFalse(Arrays.equals(defaultHost, hostA));
        Assert.assertFalse(Arrays.equals(defaultHost, hostB));
        Assert.assertFalse(Arrays.equals(defaultHost, wildcard));
        Assert.assertFalse(Arrays.equals(hostA, hostB));
        Assert.assertFalse(Arrays.equals(hostA, wildcard));
        Assert.assertFalse(Arrays.equals(hostB, wildcard));
    }


    @Test
    public void testSessionIdContextLength() {
        // A long host name must not result in a session ID context that OpenSSL would reject
        StringBuilder hostName = new StringBuilder();
        for (int i = 0; i < 20; i++) {
            hostName.append("label").append(i).append('.');
        }
        hostName.append("example.com");

        for (SSLHostConfig sslHostConfig : new SSLHostConfig[] { new SSLHostConfig(),
                createSSLHostConfig("a.example.com"), createSSLHostConfig(hostName.toString()) }) {
            byte[] sessionIdContext = OpenSSLUtil.getSessionIdContext(sslHostConfig);
            Assert.assertTrue(sessionIdContext.length > 0);
            Assert.assertTrue(sessionIdContext.length <= SSL_MAX_SID_CTX_LENGTH);
        }
    }


    private static SSLHostConfig createSSLHostConfig(String hostName) {
        SSLHostConfig sslHostConfig = new SSLHostConfig();
        sslHostConfig.setHostName(hostName);
        return sslHostConfig;
    }
}
