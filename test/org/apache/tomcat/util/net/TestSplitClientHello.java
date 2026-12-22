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
package org.apache.tomcat.util.net;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameter;

import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.tomcat.util.net.SSLHostConfigCertificate.Type;

/*
 * A client may split the client hello across more than one TLS record. The host name still has to be found in order to
 * select the correct SSLHostConfig.
 */
@RunWith(Parameterized.class)
public class TestSplitClientHello extends TomcatBaseTest {

    private static final String OTHER_HOST = "other.example";

    @Parameterized.Parameters(name = "{0}, record size [{3}]")
    public static Collection<Object[]> parameters() {
        List<Object[]> parameterSets = new ArrayList<>();
        // No split, more than one record and enough records to split the host name
        for (Integer recordSize : new Integer[] { Integer.valueOf(16384), Integer.valueOf(100), Integer.valueOf(5) }) {
            parameterSets.add(new Object[] {
                    "JSSE", Boolean.FALSE, "org.apache.tomcat.util.net.jsse.JSSEImplementation", recordSize });
            parameterSets.add(new Object[] {
                    "OpenSSL", Boolean.TRUE, "org.apache.tomcat.util.net.openssl.OpenSSLImplementation", recordSize });
            parameterSets.add(new Object[] { "OpenSSL-FFM", Boolean.TRUE,
                    "org.apache.tomcat.util.net.openssl.panama.OpenSSLImplementation", recordSize });
        }
        return parameterSets;
    }

    @Parameter(0)
    public String connectorName;

    @Parameter(1)
    public boolean useOpenSSL;

    @Parameter(2)
    public String sslImplementationName;

    @Parameter(3)
    public int recordSize;


    @Test
    public void testDefaultHost() throws Exception {
        doTest("localhost", "RSA");
    }


    @Test
    public void testOtherHost() throws Exception {
        doTest(OTHER_HOST, "EC");
    }


    private void doTest(String host, String expectedKeyAlgorithm) throws Exception {
        // Tomcat only reads the client hello for the JSSE based endpoints (NIO and NIO2)
        Assume.assumeFalse(
                "org.apache.coyote.http11.Http11AprProtocol".equals(System.getProperty("tomcat.test.protocol")));

        Tomcat tomcat = getTomcatInstance();

        Context ctx = getProgrammaticRootContext();
        Tomcat.addServlet(ctx, "hello", new HelloWorldServlet());
        ctx.addServletMapping("/", "hello");

        // The default host uses an RSA certificate and the other host uses an EC certificate
        TesterSupport.initSsl(tomcat);
        SSLHostConfig otherHostConfig = new SSLHostConfig();
        otherHostConfig.setHostName(OTHER_HOST);
        SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(otherHostConfig, Type.EC);
        certificate.setCertificateKeystoreFile(new File(TesterSupport.LOCALHOST_EC_JKS).getAbsolutePath());
        certificate.setCertificateKeystorePassword(TesterSupport.JKS_PASS);
        otherHostConfig.addCertificate(certificate);
        tomcat.getConnector().addSslHostConfig(otherHostConfig);
        TesterSupport.configureSSLImplementation(tomcat, sslImplementationName, useOpenSSL);

        tomcat.start();

        SSLContext sc = SSLContext.getInstance(Constants.SSL_PROTO_TLS);
        sc.init(null, new TrustManager[] { new TesterSupport.TrustAllCerts() }, null);

        try (Socket socket = new SplittingSocket(getPort(), recordSize);
                SSLSocket sslSocket = (SSLSocket) sc.getSocketFactory().createSocket(socket, host, getPort(), true)) {
            sslSocket.setSoTimeout(30000);
            SSLParameters parameters = sslSocket.getSSLParameters();
            parameters.setServerNames(Collections.singletonList(new SNIHostName(host)));
            sslSocket.setSSLParameters(parameters);
            sslSocket.startHandshake();

            Assert.assertEquals(expectedKeyAlgorithm,
                    sslSocket.getSession().getPeerCertificates()[0].getPublicKey().getAlgorithm());

            // The request is rejected if the host is not consistent with the SNI host name
            sslSocket.getOutputStream().write(("GET / HTTP/1.1\r\n" + "Host: " + host + "\r\n" +
                    "Connection: close\r\n" + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(sslSocket.getInputStream(), StandardCharsets.ISO_8859_1));
            Assert.assertEquals("HTTP/1.1 200 ", reader.readLine());
        }
    }


    /*
     * Splits the first TLS record sent, which contains the client hello, into records with no more than the given
     * amount of data.
     */
    private static class SplittingSocket extends Socket {

        private final int recordSize;

        SplittingSocket(int port, int recordSize) throws IOException {
            super("localhost", port);
            this.recordSize = recordSize;
        }

        @Override
        public OutputStream getOutputStream() throws IOException {
            return new FilterOutputStream(super.getOutputStream()) {

                private boolean first = true;

                @Override
                public void write(byte[] b, int off, int len) throws IOException {
                    if (!first) {
                        out.write(b, off, len);
                        return;
                    }
                    first = false;
                    // The only content is a single, complete handshake record with a 5 byte header
                    Assert.assertEquals(22, b[off]);
                    Assert.assertEquals(len - 5, ((b[off + 3] & 0xFF) << 8) + (b[off + 4] & 0xFF));
                    ByteArrayOutputStream records = new ByteArrayOutputStream();
                    for (int i = 5; i < len; i += recordSize) {
                        int size = Math.min(recordSize, len - i);
                        records.write(b, off, 3);
                        records.write(size >> 8);
                        records.write(size);
                        records.write(b, off + i, size);
                    }
                    out.write(records.toByteArray());
                }
            };
        }
    }
}
