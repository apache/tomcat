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

import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;

import javax.net.ssl.X509TrustManager;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.util.net.openssl.OpenSSLCertificateVerifier;

public class TestOpenSSLContextTrust {

    private static class RecordingTrustManager implements X509TrustManager {
        private final boolean fail;
        private boolean clientCalled;
        private boolean serverCalled;

        RecordingTrustManager(boolean fail) {
            this.fail = fail;
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            clientCalled = true;
            if (fail) {
                throw new CertificateException("expected");
            }
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            serverCalled = true;
            if (fail) {
                throw new CertificateException("expected");
            }
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }


    @Test
    public void testClientModeUsesServerTrust() throws Exception {
        RecordingTrustManager ffmTrust = new RecordingTrustManager(false);
        OpenSSLContext.checkTrusted(ffmTrust, true, new X509Certificate[0], "RSA");
        Assert.assertTrue(ffmTrust.serverCalled);
        Assert.assertFalse(ffmTrust.clientCalled);

        RecordingTrustManager jniTrust = new RecordingTrustManager(true);
        OpenSSLCertificateVerifier verifier = new OpenSSLCertificateVerifier(jniTrust, true);
        Assert.assertFalse(verifier.verify(0, new byte[0][], "RSA"));
        Assert.assertTrue(jniTrust.serverCalled);
        Assert.assertFalse(jniTrust.clientCalled);
    }


    @Test
    public void testServerModeUsesClientTrust() throws Exception {
        RecordingTrustManager ffmTrust = new RecordingTrustManager(false);
        OpenSSLContext.checkTrusted(ffmTrust, false, new X509Certificate[0], "RSA");
        Assert.assertTrue(ffmTrust.clientCalled);
        Assert.assertFalse(ffmTrust.serverCalled);

        RecordingTrustManager jniTrust = new RecordingTrustManager(true);
        OpenSSLCertificateVerifier verifier = new OpenSSLCertificateVerifier(jniTrust, false);
        Assert.assertFalse(verifier.verify(0, new byte[0][], "RSA"));
        Assert.assertTrue(jniTrust.clientCalled);
        Assert.assertFalse(jniTrust.serverCalled);
    }
}
