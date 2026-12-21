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
package org.apache.tomcat.util.net.openssl.panama;

import java.security.KeyManagementException;

import javax.net.ssl.SSLEngine;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Test;

import org.apache.catalina.core.OpenSSLLifecycleListener;
import org.apache.tomcat.util.net.SSLHostConfig;
import org.apache.tomcat.util.net.SSLHostConfigCertificate;
import org.apache.tomcat.util.net.SSLHostConfigCertificate.Type;

public class TestOpenSSLContextLifecycle {

    private static final String DESTROYED_MESSAGE = "SSL context has been destroyed";
    private static final String NOT_INITIALIZED_MESSAGE = "SSL context is not initialized";


    @BeforeClass
    public static void initOpenSSL() {
        new OpenSSLLifecycleListener();
        Assume.assumeTrue(OpenSSLLifecycleListener.isAvailable());
    }


    private static OpenSSLContext createContext(String certificateFile) throws Exception {
        SSLHostConfig sslHostConfig = new SSLHostConfig();
        sslHostConfig.setEnabledProtocols(new String[] { "TLSv1.2", "TLSv1.3" });
        SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(sslHostConfig, Type.RSA);
        if (certificateFile != null) {
            certificate.setCertificateFile(certificateFile);
        }
        return new OpenSSLContext(certificate, null);
    }


    @Test
    public void testInitAfterFailureIsRejected() throws Exception {
        OpenSSLContext context = createContext("test/org/apache/tomcat/util/net/missing.pem");
        try {
            Assert.assertThrows(KeyManagementException.class, () -> context.init(null, null, null));
            KeyManagementException exception =
                    Assert.assertThrows(KeyManagementException.class, () -> context.init(null, null, null));
            Assert.assertEquals(DESTROYED_MESSAGE, exception.getMessage());
        } finally {
            context.destroy();
        }
    }


    @Test
    public void testCreateEngineBeforeInitializationIsRejected() throws Exception {
        OpenSSLContext context = createContext(null);
        SSLEngine engine = null;
        try {
            engine = context.createSSLEngine();
            Assert.fail("Engine creation must require initialization");
        } catch (IllegalStateException e) {
            Assert.assertEquals(NOT_INITIALIZED_MESSAGE, e.getMessage());
        } finally {
            if (engine != null) {
                ((OpenSSLEngine) engine).shutdown();
            }
            context.destroy();
        }
    }


    @Test
    public void testCreateEngineAfterDestroyIsRejected() throws Exception {
        OpenSSLContext context = createContext(null);
        context.destroy();
        IllegalStateException exception =
                Assert.assertThrows(IllegalStateException.class, context::createSSLEngine);
        Assert.assertEquals(DESTROYED_MESSAGE, exception.getMessage());
    }
}
