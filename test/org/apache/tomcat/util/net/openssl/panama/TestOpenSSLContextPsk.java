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
import org.apache.tomcat.util.openssl.openssl_h_Compatibility;
import org.apache.tomcat.util.openssl.openssl_h_Macros;

public class TestOpenSSLContextPsk {

    @BeforeClass
    public static void initOpenSSL() {
        new OpenSSLLifecycleListener();
        Assume.assumeTrue(OpenSSLLifecycleListener.isAvailable());
        Assume.assumeFalse("TLS 1.3 pre-shared keys are not supported with LibreSSL or BoringSSL",
                openssl_h_Compatibility.LIBRESSL || openssl_h_Compatibility.BORINGSSL);
    }


    private static MemorySegment findCipher(MemorySegment ssl, Arena arena, int id) {
        byte[] cipherId = { (byte) (id >> 8), (byte) id };
        MemorySegment cipher = openssl_h.SSL_CIPHER_find(ssl, arena.allocateFrom(ValueLayout.JAVA_BYTE, cipherId));
        Assert.assertFalse(MemorySegment.NULL.equals(cipher));
        return cipher;
    }


    @Test
    public void testPskDigestCompatibility() {
        MemorySegment sslCtx = openssl_h.SSL_CTX_new(openssl_h.TLS_client_method());
        Assert.assertFalse(MemorySegment.NULL.equals(sslCtx));
        MemorySegment ssl = openssl_h.SSL_new(sslCtx);
        Assert.assertFalse(MemorySegment.NULL.equals(ssl));
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment cipher256 = findCipher(ssl, arena, 0x1301);
            MemorySegment cipher384 = findCipher(ssl, arena, 0x1302);
            MemorySegment md256 = openssl_h_Macros.SSL_CIPHER_get_handshake_digest(cipher256);
            MemorySegment md384 = openssl_h_Macros.SSL_CIPHER_get_handshake_digest(cipher384);
            Assert.assertFalse(MemorySegment.NULL.equals(md256));
            Assert.assertFalse(MemorySegment.NULL.equals(md384));

            Assert.assertTrue(OpenSSLContext.isPskDigestCompatible(cipher256, md256));
            Assert.assertFalse(OpenSSLContext.isPskDigestCompatible(cipher256, md384));
            Assert.assertTrue(OpenSSLContext.isPskDigestCompatible(cipher256, MemorySegment.NULL));
        } finally {
            openssl_h.SSL_free(ssl);
            openssl_h.SSL_CTX_free(sslCtx);
        }
    }


    @Test
    public void testClientPskInitialization() throws Exception {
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
