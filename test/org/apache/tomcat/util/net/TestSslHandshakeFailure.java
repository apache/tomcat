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

package org.apache.tomcat.util.net;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLHandshakeException;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameter;

import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.tomcat.util.compat.JreCompat;

@RunWith(Parameterized.class)
public class TestSslHandshakeFailure extends TomcatBaseTest {

    @Parameterized.Parameters(name = "{0}")
    public static Collection<Object[]> parameters() {
        List<Object[]> parameterSets = new ArrayList<>();
        parameterSets.add(new Object[] {
                "JSSE", Boolean.FALSE, "org.apache.tomcat.util.net.jsse.JSSEImplementation"});
        parameterSets.add(new Object[] {
                "OpenSSL", Boolean.TRUE, "org.apache.tomcat.util.net.openssl.OpenSSLImplementation"});
        parameterSets.add(new Object[] {
                "OpenSSL-FFM", Boolean.TRUE, "org.apache.tomcat.util.net.openssl.panama.OpenSSLImplementation"});

        return parameterSets;
    }

    @Parameter(0)
    public String connectorName;

    @Parameter(1)
    public boolean useOpenSSL;

    @Parameter(2)
    public String sslImplementationName;

    @Test
    public void testMissingClientCertificate() throws Exception {
        // This test was not run for the APR connector before it was parameterized. That is unchanged.
        Assume.assumeFalse(
                "org.apache.coyote.http11.Http11AprProtocol".equals(System.getProperty("tomcat.test.protocol")));

        Tomcat tomcat = getTomcatInstance();

        Context ctx = getProgrammaticRootContext();
        Tomcat.addServlet(ctx, "hello", new HelloWorldServlet());
        ctx.addServletMapping("/", "hello");

        TesterSupport.initSsl(tomcat);
        TesterSupport.configureSSLImplementation(tomcat, sslImplementationName, useOpenSSL);

        tomcat.getConnector().findSslHostConfigs()[0].setCertificateVerification("required");

        tomcat.start();

        SSLContext sc = SSLContext.getInstance(Constants.SSL_PROTO_TLSv1_2);
        sc.init(null, TesterSupport.getTrustManagers(), null);
        HttpsURLConnection.setDefaultSSLSocketFactory(sc.getSocketFactory());

        try {
            getUrl("https://localhost:" + getPort() + "/");
            Assert.fail("SSLHandshakeException expected, but handshake did not fail");
        } catch (SSLHandshakeException e) {
            // Expected
        } catch (SSLException e) {
            // Java 8 might throw SSLException instead of SSLHandshakeException
            if (JreCompat.isJre9Available()) {
                throw(e);
            }
        } catch (SocketException e) {
            // Expected - SocketException has also been observed (less often)
        }
    }


    @Test
    public void testConnectionClosed() throws Exception {
        doTestConnectionClosed(0);
    }


    /*
     * Send more data than the TLS implementation and Tomcat can buffer between them.
     */
    @Test
    public void testConnectionClosedWithFurtherData() throws Exception {
        doTestConnectionClosed(1024 * 1024);
    }


    private void doTestConnectionClosed(int furtherDataSize) throws Exception {
        // The TLS engines are not used by the APR connector
        Assume.assumeFalse(
                "org.apache.coyote.http11.Http11AprProtocol".equals(System.getProperty("tomcat.test.protocol")));

        Tomcat tomcat = getTomcatInstance();

        getProgrammaticRootContext();

        TesterSupport.initSsl(tomcat);
        TesterSupport.configureSSLImplementation(tomcat, sslImplementationName, useOpenSSL);
        // The connection must be closed because the handshake failed, not because of a timeout
        Assert.assertTrue(tomcat.getConnector().setProperty("connectionTimeout", "60000"));

        tomcat.start();

        try (Socket socket = new Socket("localhost", getPort())) {
            socket.setSoTimeout(10000);
            OutputStream os = socket.getOutputStream();
            os.write(getClientHelloWithUnknownCipherSuite());

            InputStream is = socket.getInputStream();
            // TLS alert
            Assert.assertEquals(21, is.read());

            try {
                os.write(new byte[furtherDataSize]);
                while (is.read() != -1) {
                    // Read the remainder of the alert and then wait for Tomcat to close the connection
                }
            } catch (SocketTimeoutException ste) {
                Assert.fail("Connection was not closed after the handshake failed");
            } catch (IOException ioe) {
                // Expected if the connection is closed before all of the further data has been read
            }
        }
    }


    private static byte[] getClientHelloWithUnknownCipherSuite() {
        ByteBuffer record = ByteBuffer.allocate(50);
        // Record header: handshake, TLS 1.0, size
        record.put((byte) 22).putShort((short) 0x0301).putShort((short) 45);
        // Message header: client hello, size
        record.put((byte) 1).put((byte) 0).putShort((short) 41);
        // TLS 1.2, random
        record.putShort((short) 0x0303).put(new byte[32]);
        // No session ID
        record.put((byte) 0);
        // One cipher suite which is reserved so it is never supported
        record.putShort((short) 2).putShort((short) 0xFAFA);
        // One compression method: none
        record.put((byte) 1).put((byte) 0);
        Assert.assertFalse(record.hasRemaining());
        return record.array();
    }
}
