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
package org.apache.tomcat.util.net.openssl;

import java.util.HashSet;
import java.util.Set;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.util.net.SSLHostConfig;
import org.apache.tomcat.util.net.SSLHostConfigPreSharedKey;

/**
 * Tests for {@link OpenSSLPreSharedKeySelector}.
 */
public class TestOpenSSLPreSharedKeySelector {

    @Test
    public void testMissingIdentityRejected() {
        SSLHostConfigPreSharedKey psk = new SSLHostConfigPreSharedKey();
        psk.setKey("00112233");
        assertRejected(psk);
    }

    @Test
    public void testMissingKeyRejected() {
        SSLHostConfigPreSharedKey psk = new SSLHostConfigPreSharedKey();
        psk.setIdentity("client");
        assertRejected(psk);
    }

    @Test
    public void testEmptyKeyRejected() {
        SSLHostConfigPreSharedKey psk = new SSLHostConfigPreSharedKey();
        psk.setIdentity("client");
        psk.setKey("");
        assertRejected(psk);
    }

    @Test
    public void testValidPskAccepted() {
        SSLHostConfigPreSharedKey psk = new SSLHostConfigPreSharedKey();
        psk.setIdentity("client");
        psk.setKey("00112233");

        Set<SSLHostConfigPreSharedKey> psks = new HashSet<>();
        psks.add(psk);
        OpenSSLPreSharedKeySelector selector = new OpenSSLPreSharedKeySelector(psks);

        Assert.assertArrayEquals(new byte[] { 0x00, 0x11, 0x22, 0x33 }, selector.select(0, "client"));
    }

    @Test
    public void testDetachedSelectorUsesSnapshot() {
        SSLHostConfig sslHostConfig = new SSLHostConfig();
        SSLHostConfigPreSharedKey psk = new SSLHostConfigPreSharedKey(sslHostConfig);
        psk.setIdentity("client");
        psk.setKey("00112233");
        Set<SSLHostConfigPreSharedKey> psks = new HashSet<>();
        psks.add(psk);
        OpenSSLPreSharedKeySelector selector = OpenSSLPreSharedKeySelector.createDetached(psks);

        psk.setKey("44556677");

        Assert.assertArrayEquals(new byte[] { 0x00, 0x11, 0x22, 0x33 }, selector.select(0, "client"));
    }


    private void assertRejected(SSLHostConfigPreSharedKey psk) {
        Set<SSLHostConfigPreSharedKey> psks = new HashSet<>();
        psks.add(psk);
        try {
            @SuppressWarnings("unused")
            OpenSSLPreSharedKeySelector unused = new OpenSSLPreSharedKeySelector(psks);
            Assert.fail("Expected IllegalArgumentException");
        } catch (IllegalArgumentException e) {
            // Expected
        }
    }
}
