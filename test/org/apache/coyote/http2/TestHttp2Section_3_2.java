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
package org.apache.coyote.http2;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;

/**
 * Unit tests for Section 3.2 of <a href="https://tools.ietf.org/html/rfc7540">RFC 7540</a>. <br>
 * The order of tests in this class is aligned with the order of the requirements in the RFC.
 */
public class TestHttp2Section_3_2 extends Http2TestBase {

    // Note: Tests for zero/multiple HTTP2-Settings fields can be found below
    // in the tests for section 3.2.1

    // Note: Further tests for initial requests with bodies can be found in
    // TestHttp2UpgradeHandler

    /*
     * RFC 7540, section 3.2: Requests that contain a payload body MUST be sent in their entirety before the client
     * can send HTTP/2 frames.
     */
    @Test
    public void testInitialRequestBodyEmpty() throws Exception {
        doTestInitialRequestBody(-1, "Content-Length: 0\r\n", "", 0);
    }


    @Test
    public void testInitialRequestBodyOneByte() throws Exception {
        doTestInitialRequestBody(-1, "Content-Length: 1\r\n", "X", 1);
    }


    @Test
    public void testInitialRequestBodyAtMaxSavePostSize() throws Exception {
        doTestInitialRequestBody(10, "Content-Length: 10\r\n", "0123456789", 10);
    }


    @Test
    public void testInitialRequestBodyExceedsMaxSavePostSize() throws Exception {
        doTestInitialRequestBody(10, "Content-Length: 11\r\n", "0123456789X", -1);
    }


    @Test
    public void testInitialRequestBodyLarge() throws Exception {
        // Larger than the default HTTP/2 initial window size (65,535 bytes) so maxSavePostSize has to be increased
        int size = 100 * 1024;
        StringBuilder body = new StringBuilder(size);
        for (int i = 0; i < size; i++) {
            body.append((char) ('a' + i % 26));
        }
        doTestInitialRequestBody(size, "Content-Length: " + size + "\r\n", body.toString(), size);
    }


    @Test
    public void testInitialRequestBodyChunked() throws Exception {
        doTestInitialRequestBody(-1, "Transfer-Encoding: chunked\r\n", "5\r\nHello\r\n6\r\n World\r\n0\r\n\r\n", 11);
    }


    private void doTestInitialRequestBody(int maxSavePostSize, String bodyHeader, String body, int expectedBodySize)
            throws Exception {
        enableHttp2();

        Tomcat tomcat = getTomcatInstance();
        if (maxSavePostSize > -1) {
            tomcat.getConnector().setProperty("maxSavePostSize", Integer.toString(maxSavePostSize));
        }

        Context ctxt = getProgrammaticRootContext();
        Tomcat.addServlet(ctxt, "ReadRequestBodyServlet", new ReadRequestBodyServlet());
        ctxt.addServletMapping("/", "ReadRequestBodyServlet");
        tomcat.start();

        openClientConnection();
        output.setTraceBody(true);

        byte[] upgradeRequest = ("POST / HTTP/1.1\r\n" + "Host: localhost:" + getPort() + "\r\n" + bodyHeader +
                "Connection: " + DEFAULT_CONNECTION_HEADER_VALUE + "\r\n" + "Upgrade: h2c\r\n" +
                EMPTY_HTTP2_SETTINGS_HEADER + "\r\n" + body).getBytes(StandardCharsets.ISO_8859_1);
        os.write(upgradeRequest);
        os.flush();

        if (expectedBodySize < 0) {
            // Body too large to buffer so the upgrade must be rejected
            String[] responseHeaders = readHttpResponseHeaders();
            Assert.assertNotNull(responseHeaders);
            Assert.assertNotEquals(0, responseHeaders.length);
            Assert.assertEquals("HTTP/1.1 413 ", responseHeaders[0]);
            return;
        }

        Assert.assertTrue("Failed to read HTTP Upgrade response", readHttpUpgradeResponse());

        sendClientPreface();

        // - settings (server settings - must be first)
        // - settings ack (for the settings frame in the client preface)
        // - ping
        // - headers (for response)
        // - data (for response body)
        parser.readFrame();
        parser.readFrame();
        parser.readFrame();
        parser.readFrame();
        parser.readFrame();

        String responseBody = "Total bytes read from request body [" + expectedBodySize + "]";
        Assert.assertEquals("0-Settings-[3]-[200]\n" + "0-Settings-End\n" + "0-Settings-Ack\n" +
                "0-Ping-[0,0,0,0,0,0,0,1]\n" + "1-HeadersStart\n" + "1-Header-[:status]-[200]\n" +
                "1-Header-[content-type]-[text/plain;charset=UTF-8]\n" + "1-Header-[content-length]-[" +
                responseBody.length() + "]\n" + "1-Header-[date]-[" + DEFAULT_DATE + "]\n" + "1-HeadersEnd\n" +
                "1-EndOfStream\n" + "1-Body-" + responseBody + "\n", output.getTrace());
    }


    @Test
    public void testConnectionNoHttp2Support() throws Exception {
        configureAndStartWebApplication();
        openClientConnection();
        doHttpUpgrade(DEFAULT_CONNECTION_HEADER_VALUE, "h2c", EMPTY_HTTP2_SETTINGS_HEADER, false);
        parseHttp11Response();
    }


    /*
     * RFC 9110, section 7.8: A server that receives an Upgrade header field in an HTTP/1.0 request MUST ignore that
     * Upgrade field.
     */
    @Test
    public void testConnectionUpgradeHttp10() throws Exception {
        enableHttp2();
        configureAndStartWebApplication();
        openClientConnection();
        byte[] upgradeRequest = ("GET /simple HTTP/1.0\r\n" + "Host: localhost:" + getPort() + "\r\n" +
                "Connection: " + DEFAULT_CONNECTION_HEADER_VALUE + "\r\n" + "Upgrade: h2c\r\n" +
                EMPTY_HTTP2_SETTINGS_HEADER + "\r\n").getBytes(StandardCharsets.ISO_8859_1);
        os.write(upgradeRequest);
        os.flush();
        parseHttp11Response();
    }


    @Test
    public void testConnectionUpgradeWrongProtocol() throws Exception {
        enableHttp2();
        configureAndStartWebApplication();
        openClientConnection();
        doHttpUpgrade(DEFAULT_CONNECTION_HEADER_VALUE, "h2", EMPTY_HTTP2_SETTINGS_HEADER, false);
        parseHttp11Response();
    }


    @Test(timeout = 10000)
    public void testConnectionNoPreface() throws Exception {
        setupAsFarAsUpgrade();

        // If we don't send the preface the server should kill the connection.
        try {
            // Make the parser read something.
            parser.readFrame();
        } catch (IOException ioe) {
            // Expected because the server is going to drop the connection.
        }
    }


    @Test(timeout = 10000)
    public void testConnectionIncompletePrefaceStart() throws Exception {
        setupAsFarAsUpgrade();

        // If we send an incomplete preface the server should kill the
        // connection.
        os.write("PRI * HTTP/2.0\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
        os.flush();
        try {
            // Make the parser read something.
            parser.readFrame();
        } catch (IOException ioe) {
            // Expected because the server is going to drop the connection.
        }
    }


    @Test(timeout = 10000)
    public void testConnectionInvalidPrefaceStart() throws Exception {
        setupAsFarAsUpgrade();

        // If we send an incomplete preface the server should kill the
        // connection.
        os.write("xxxxxxxxx-xxxxxxxxx-xxxxxxxxx-xxxxxxxxxx".getBytes(StandardCharsets.ISO_8859_1));
        os.flush();
        try {
            // Make the parser read something.
            parser.readFrame();
        } catch (IOException ioe) {
            // Expected because the server is going to drop the connection.
        }
    }


    @Test
    public void testConnectionUpgradeFirstResponse() throws Exception {
        super.http2Connect();
    }


    private void setupAsFarAsUpgrade() throws Exception {
        enableHttp2();
        configureAndStartWebApplication();
        openClientConnection();
        doHttpUpgrade();
    }


    // ------------------------------------------------------------ Section 3.2.1

    @Test
    public void testZeroHttp2Settings() throws Exception {
        enableHttp2();
        configureAndStartWebApplication();
        openClientConnection();
        doHttpUpgrade(DEFAULT_CONNECTION_HEADER_VALUE, "h2c", "", false);
        parseHttp11Response();
    }


    @Test
    public void testMultipleHttp2Settings() throws Exception {
        enableHttp2();
        configureAndStartWebApplication();
        openClientConnection();
        doHttpUpgrade(DEFAULT_CONNECTION_HEADER_VALUE, "h2c", EMPTY_HTTP2_SETTINGS_HEADER + EMPTY_HTTP2_SETTINGS_HEADER,
                false);
        parseHttp11Response();
    }


    @Test
    public void testMissingConnectionValue() throws Exception {
        enableHttp2();
        configureAndStartWebApplication();
        openClientConnection();
        doHttpUpgrade("Upgrade", "h2c", EMPTY_HTTP2_SETTINGS_HEADER, false);
        parseHttp11Response();
    }


    @Test
    public void testSplitConnectionValue01() throws Exception {
        enableHttp2();
        configureAndStartWebApplication();
        openClientConnection();
        doHttpUpgrade("Upgrade\r\nConnection: HTTP2-Settings", "h2c", EMPTY_HTTP2_SETTINGS_HEADER, true);
        sendClientPreface();
        validateHttp2InitialResponse();
    }


    @Test
    public void testSplitConnectionValue02() throws Exception {
        enableHttp2();
        configureAndStartWebApplication();
        openClientConnection();
        doHttpUpgrade("HTTP2-Settings\r\nConnection: Upgrade", "h2c", EMPTY_HTTP2_SETTINGS_HEADER, true);
        sendClientPreface();
        validateHttp2InitialResponse();
    }

    // No need to test how trailing '=' are handled here. HTTP2Settings payloads
    // are always a multiple of 6 long which means valid payloads never end in
    // '='. Invalid payloads will be rejected anyway.

    @Test
    public void testInvalidBase64Http2Settings() throws Exception {
        // RFC 7540, section 3.2.1: a server MUST NOT upgrade if the HTTP2-Settings value is
        // not a valid BASE64URL-encoded SETTINGS payload. A value containing characters
        // outside the base64url alphabet must be rejected before the 101 is sent.
        enableHttp2();
        configureAndStartWebApplication();
        openClientConnection();
        doHttpUpgrade(DEFAULT_CONNECTION_HEADER_VALUE, "h2c", "HTTP2-Settings: !!!invalid!!!\r\n", false);
        parseHttp11Response();
    }


    @Test
    public void testInvalidLengthHttp2Settings() throws Exception {
        // RFC 7540, section 3.2.1: the HTTP2-Settings value must be a BASE64URL encoding of
        // an HTTP/2 SETTINGS payload (section 6.5). Each entry is exactly 6 octets, so the
        // decoded length must be a multiple of 6. A valid base64url string that decodes to a
        // length that is not a multiple of 6 must also be rejected.
        enableHttp2();
        configureAndStartWebApplication();
        openClientConnection();
        // "AQID" is valid base64url and decodes to 3 bytes, which is not a multiple of 6
        doHttpUpgrade(DEFAULT_CONNECTION_HEADER_VALUE, "h2c", "HTTP2-Settings: AQID\r\n", false);
        parseHttp11Response();
    }
}
