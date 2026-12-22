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
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.logging.Level;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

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
 * The network input buffer is expanded if that is necessary to read the client hello. It may then hold more data than
 * the largest TLS packet. All of the TLS implementations have to be able to process that data.
 */
@RunWith(Parameterized.class)
public class TestSecureNioChannelExpandedBuffer extends TomcatBaseTest {

    private static final String OTHER_HOST = "other.example";

    // Large enough to fill the expanded buffer more than once
    private static final int UPLOAD_SIZE = 512 * 1024;

    // The channel that expands the buffer, and therefore the logger, depends on the connector that is tested
    private static final String LOGGER_NAME = "org.apache.tomcat.util.net";

    @Parameterized.Parameters(name = "{0}, direct buffers [{3}]")
    public static Collection<Object[]> parameters() {
        List<Object[]> parameterSets = new ArrayList<>();
        for (Boolean direct : new Boolean[] { Boolean.FALSE, Boolean.TRUE }) {
            parameterSets.add(new Object[] {
                    "JSSE", Boolean.FALSE, "org.apache.tomcat.util.net.jsse.JSSEImplementation", direct });
            parameterSets.add(new Object[] {
                    "OpenSSL", Boolean.TRUE, "org.apache.tomcat.util.net.openssl.OpenSSLImplementation", direct });
            parameterSets.add(new Object[] { "OpenSSL-FFM", Boolean.TRUE,
                    "org.apache.tomcat.util.net.openssl.panama.OpenSSLImplementation", direct });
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
    public boolean directSslBuffer;


    /*
     * The channel is used again for later connections. The buffer that was expanded for an earlier connection must not
     * prevent the data of a later connection from being processed.
     */
    @Test
    public void testLaterConnection() throws Exception {
        Tomcat tomcat = configureTomcat();
        // Always cache the first channel that is closed and only that one so that channel has to be used again
        Assert.assertTrue(tomcat.getConnector().setProperty("socket.bufferPool", "1"));

        try (LogCapture logCapture = attachLogCapture(Level.INFO, LOGGER_NAME)) {
            tomcat.start();

            // A handshake record with a length that is not valid and too large for sniParseLimit
            byte[] record = new byte[65537];
            record[0] = 22; // Handshake content type
            record[1] = 3;
            record[2] = 3;
            record[3] = (byte) 0xFF; // Record length of 65535
            record[4] = (byte) 0xFF;
            record[5] = 1; // ClientHello handshake type
            try (Socket socket = new Socket("localhost", getPort())) {
                socket.setSoTimeout(30000);
                socket.getOutputStream().write(record);
                InputStream is = socket.getInputStream();
                while (is.read() != -1) {
                    // Wait for Tomcat to close the connection
                }
            } catch (SocketTimeoutException ste) {
                Assert.fail("Connection was not closed after the client hello was rejected");
            } catch (IOException ioe) {
                // Also an acceptable way for the connection to end
            }
            assertBufferExpanded(logCapture);

            // The first connection may be made before the channel is available again
            for (int i = 0; i < 3; i++) {
                try (SSLSocket socket = connect()) {
                    doUpload(socket, "localhost");
                }
            }
        }
    }


    /*
     * The client splits a client hello of this size across two TLS records.
     */
    @Test
    public void testSplitClientHello() throws Exception {
        Tomcat tomcat = configureTomcat();
        addOtherHost(tomcat);

        try (LogCapture logCapture = attachLogCapture(Level.INFO, LOGGER_NAME)) {
            tomcat.start();

            // Around 20k of application protocols
            try (SSLSocket socket = connectToOtherHost(80)) {
                assertBufferExpanded(logCapture);
                Assert.assertEquals("EC", getCertificateAlgorithm(socket));
                doUpload(socket, OTHER_HOST);
            }
        }
    }


    /*
     * The OpenSSL based implementations retain a buffer that is larger than this limit. The limit has to be applied to
     * every connection, not just to the first connection that uses the channel.
     */
    @Test
    public void testClientHelloLargerThanParseLimit() throws Exception {
        Tomcat tomcat = configureTomcat();
        addOtherHost(tomcat);
        Assert.assertTrue(tomcat.getConnector().setProperty("socket.bufferPool", "1"));
        Assert.assertTrue(tomcat.getConnector().setProperty("sniParseLimit", "17000"));

        try (LogCapture logCapture = attachLogCapture(Level.INFO, LOGGER_NAME)) {
            tomcat.start();

            // The first connection may be made before the channel is available again
            for (int i = 0; i < 4; i++) {
                /*
                 * The client hello has to be larger than the limit and smaller than the largest packet supported by
                 * OpenSSL (18713). The application protocols use 16817 bytes. The remainder is around 500 bytes, or
                 * around 1700 bytes if the client also sends a post-quantum key share.
                 */
                try (SSLSocket socket = connectToOtherHost(67)) {
                    // As if no server name was indicated by the client
                    Assert.assertEquals("Connection " + i, "RSA", getCertificateAlgorithm(socket));
                    doUpload(socket, "localhost");
                }
            }
            assertBufferExpanded(logCapture);
        }
    }


    /*
     * A limit that is smaller than the initial size of the buffer does not prevent a client hello that fits in that
     * buffer from being used.
     */
    @Test
    public void testClientHelloSmallerThanInitialBuffer() throws Exception {
        Tomcat tomcat = configureTomcat();
        addOtherHost(tomcat);
        Assert.assertTrue(tomcat.getConnector().setProperty("socket.bufferPool", "1"));
        Assert.assertTrue(tomcat.getConnector().setProperty("sniParseLimit", "-1"));
        tomcat.start();

        for (int i = 0; i < 4; i++) {
            try (SSLSocket socket = connectToOtherHost(1)) {
                Assert.assertEquals("Connection " + i, "EC", getCertificateAlgorithm(socket));
                doUpload(socket, OTHER_HOST);
            }
        }
    }


    private Tomcat configureTomcat() throws Exception {
        // Tomcat only reads the client hello for the JSSE based endpoints (NIO and NIO2)
        Assume.assumeFalse(
                "org.apache.coyote.http11.Http11AprProtocol".equals(System.getProperty("tomcat.test.protocol")));

        Tomcat tomcat = getTomcatInstance();

        Context ctx = getProgrammaticRootContext();
        Tomcat.addServlet(ctx, "bodySize", new BodySizeServlet());
        ctx.addServletMapping("/", "bodySize");

        TesterSupport.initSsl(tomcat);
        TesterSupport.configureSSLImplementation(tomcat, sslImplementationName, useOpenSSL);
        Assert.assertTrue(
                tomcat.getConnector().setProperty("socket.directSslBuffer", Boolean.toString(directSslBuffer)));
        return tomcat;
    }


    /*
     * The default host uses an RSA certificate and the other host uses an EC certificate.
     */
    private static void addOtherHost(Tomcat tomcat) {
        SSLHostConfig otherHostConfig = new SSLHostConfig();
        otherHostConfig.setHostName(OTHER_HOST);
        SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(otherHostConfig, Type.EC);
        certificate.setCertificateKeystoreFile(new File(TesterSupport.LOCALHOST_EC_JKS).getAbsolutePath());
        certificate.setCertificateKeystorePassword(TesterSupport.JKS_PASS);
        otherHostConfig.addCertificate(certificate);
        tomcat.getConnector().addSslHostConfig(otherHostConfig);
    }


    private static String getCertificateAlgorithm(SSLSocket socket) throws IOException {
        return socket.getSession().getPeerCertificates()[0].getPublicKey().getAlgorithm();
    }


    /*
     * Each application protocol adds 251 bytes to the client hello.
     */
    private SSLSocket connectToOtherHost(int protocolCount) throws Exception {
        String[] protocols = new String[protocolCount];
        for (int i = 0; i < protocols.length; i++) {
            protocols[i] = String.format("%0250d", Integer.valueOf(i));
        }
        SSLSocket socket = connect();
        SSLParameters parameters = socket.getSSLParameters();
        parameters.setApplicationProtocols(protocols);
        parameters.setServerNames(Collections.singletonList(new SNIHostName(OTHER_HOST)));
        socket.setSSLParameters(parameters);
        socket.startHandshake();
        return socket;
    }


    private SSLSocket connect() throws Exception {
        SSLContext sc = SSLContext.getInstance(Constants.SSL_PROTO_TLS);
        sc.init(null, new TrustManager[] { new TesterSupport.TrustAllCerts() }, null);
        SSLSocket socket = (SSLSocket) sc.getSocketFactory().createSocket("localhost", getPort());
        socket.setSoTimeout(30000);
        return socket;
    }


    private static void doUpload(SSLSocket socket, String host) throws IOException {
        OutputStream os = socket.getOutputStream();
        os.write(("POST / HTTP/1.1\r\n" + "Host: " + host + "\r\n" + "Content-Length: " + UPLOAD_SIZE + "\r\n" +
                "Connection: close\r\n" + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
        os.write(new byte[UPLOAD_SIZE]);

        BufferedReader reader =
                new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.ISO_8859_1));
        Assert.assertEquals("HTTP/1.1 200 ", reader.readLine());
        String line = reader.readLine();
        while (line != null && !line.isEmpty()) {
            line = reader.readLine();
        }
        Assert.assertEquals(Integer.toString(UPLOAD_SIZE), reader.readLine());
    }


    private static void assertBufferExpanded(LogCapture logCapture) {
        Assert.assertTrue(logCapture.containsText(
                getKeyFromPropertiesFile("org.apache.tomcat.util.net", "channel.nio.ssl.expandNetInBuffer")));
    }


    private static class BodySizeServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            int size = 0;
            byte[] buffer = new byte[8192];
            int read;
            while ((read = req.getInputStream().read(buffer)) > 0) {
                size += read;
            }
            String body = Integer.toString(size);
            resp.setContentLength(body.length());
            resp.getOutputStream().print(body);
        }
    }
}
