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

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.List;

import javax.net.ssl.SSLException;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Test;

import org.apache.catalina.core.OpenSSLLifecycleListener;
import org.apache.tomcat.util.net.SSLHostConfig;
import org.apache.tomcat.util.net.SSLHostConfigCertificate;
import org.apache.tomcat.util.net.SSLHostConfigCertificate.Type;
import org.apache.tomcat.util.net.SSLHostConfigPreSharedKey;
import org.apache.tomcat.util.openssl.openssl_h;
import org.apache.tomcat.util.openssl.openssl_h_Macros;

public class TestOpenSSLContextAlpn {

    @BeforeClass
    public static void initOpenSSL() {
        new OpenSSLLifecycleListener();
        Assume.assumeTrue(OpenSSLLifecycleListener.isAvailable());
    }


    @Test
    public void testSetAlpnProtos() {
        MemorySegment sslCtx = openssl_h.SSL_CTX_new(openssl_h.TLS_client_method());
        Assert.assertFalse(MemorySegment.NULL.equals(sslCtx));
        try (Arena arena = Arena.ofConfined()) {
            byte[] wire = { 2, 'h', '2', 8, 'h', 't', 't', 'p', '/', '1', '.', '1' };
            MemorySegment protos = arena.allocateFrom(ValueLayout.JAVA_BYTE, wire);
            Assert.assertEquals(0, openssl_h_Macros.SSL_CTX_set_alpn_protos(sslCtx, protos, wire.length));
        } finally {
            openssl_h.SSL_CTX_free(sslCtx);
        }
    }


    @Test
    public void testEmptyAlpnProtocolRejected() {
        SSLHostConfig sslHostConfig = new SSLHostConfig();
        sslHostConfig.setEnabledProtocols(new String[] { "TLSv1.2", "TLSv1.3" });
        SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(sslHostConfig, Type.RSA);
        Assert.assertThrows(SSLException.class, () -> new OpenSSLContext(certificate, List.of("")));
    }


    @Test
    public void testClientAlpnInitialization() throws Exception {
        SSLHostConfig sslHostConfig = new SSLHostConfig();
        sslHostConfig.setEnabledProtocols(new String[] { "TLSv1.2", "TLSv1.3" });
        SSLHostConfigPreSharedKey psk = new SSLHostConfigPreSharedKey(sslHostConfig);
        psk.setIdentity("client");
        psk.setKey("00112233");
        sslHostConfig.addPreSharedKey(psk);
        SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(sslHostConfig, Type.RSA);
        OpenSSLContext context = new OpenSSLContext(certificate, List.of("h2"), true);
        try {
            context.init(null, null, null);
            Assert.assertNotNull(context.getServerSessionContext());
        } finally {
            context.destroy();
        }
    }
}
