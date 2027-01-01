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
package org.apache.coyote.http11.filters;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

import jakarta.servlet.AsyncContext;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import static org.apache.catalina.startup.SimpleHttpClient.CRLF;
import org.apache.catalina.Context;
import org.apache.catalina.Wrapper;
import org.apache.catalina.startup.SimpleHttpClient;
import org.apache.catalina.startup.TesterServlet;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;

public class TestChunkedInputFilter extends TomcatBaseTest {

    private static final int EXT_SIZE_LIMIT = 10;
    private static final int TRAILER_SIZE_LIMIT = 8 * 1024;
    private static final int TRAILER_COUNT_LIMIT = 3;

    @Test
    public void testChunkHeaderCRLF() throws Exception {
        doTestChunkingCRLF(true, true, true, true, true, true);
    }

    @Test
    public void testChunkHeaderLF() throws Exception {
        doTestChunkingCRLF(false, true, true, true, true, false);
    }

    @Test
    public void testChunkCRLF() throws Exception {
        doTestChunkingCRLF(true, true, true, true, true, true);
    }

    @Test
    public void testChunkLF() throws Exception {
        doTestChunkingCRLF(true, false, true, true, true, false);
    }

    @Test
    public void testFirstTrailingHeadersCRLF() throws Exception {
        doTestChunkingCRLF(true, true, true, true, true, true);
    }

    @Test
    public void testFirstTrailingHeadersLF() throws Exception {
        doTestChunkingCRLF(true, true, false, true, true, false);
    }

    @Test
    public void testSecondTrailingHeadersCRLF() throws Exception {
        doTestChunkingCRLF(true, true, true, true, true, true);
    }

    @Test
    public void testSecondTrailingHeadersLF() throws Exception {
        doTestChunkingCRLF(true, true, true, false, true, false);
    }

    @Test
    public void testEndCRLF() throws Exception {
        doTestChunkingCRLF(true, true, true, true, true, true);
    }

    @Test
    public void testEndLF() throws Exception {
        doTestChunkingCRLF(true, true, true, true, false, false);
    }

    private void doTestChunkingCRLF(boolean chunkHeaderUsesCRLF,
            boolean chunkUsesCRLF, boolean firstheaderUsesCRLF,
            boolean secondheaderUsesCRLF, boolean endUsesCRLF,
            boolean expectPass) throws Exception {

        // Setup Tomcat instance
        Tomcat tomcat = getTomcatInstance();

        // No file system docBase required
        Context ctx = getProgrammaticRootContext();

        // Configure allowed trailer headers
        Assert.assertTrue(tomcat.getConnector().setProperty("allowedTrailerHeaders", "x-trailer1,x-trailer2"));

        EchoHeaderServlet servlet = new EchoHeaderServlet(expectPass);
        Tomcat.addServlet(ctx, "servlet", servlet);
        ctx.addServletMapping("/", "servlet");

        tomcat.start();

        // @formatter:off
        String[] request = new String[] {
                "POST /echo-params.jsp HTTP/1.1" + CRLF +
                    "Host: any" + CRLF +
                    "Transfer-encoding: chunked" + CRLF +
                    SimpleHttpClient.HTTP_HEADER_CONTENT_TYPE_FORM_URL_ENCODING +
                    "Connection: close" + CRLF +
                    CRLF +
                    "3" + (chunkHeaderUsesCRLF ? CRLF : SimpleHttpClient.LF) +
                    "a=0" + (chunkUsesCRLF ? CRLF : SimpleHttpClient.LF) +
                    "4" + CRLF +
                    "&b=1" + CRLF +
                    "0" + CRLF +
                    "x-trailer1: Test", "Value1" +
                    (firstheaderUsesCRLF ? CRLF : SimpleHttpClient.LF) +
                    "x-trailer2: TestValue2" +
                    (secondheaderUsesCRLF ? CRLF : SimpleHttpClient.LF) +
                    (endUsesCRLF ? CRLF : SimpleHttpClient.LF)
        };
        // @formatter:on

        TrailerClient client =
                new TrailerClient(tomcat.getConnector().getLocalPort());
        client.setRequest(request);

        client.connect();
        Exception processException = null;
        try {
            client.processRequest();
        } catch (Exception e) {
            // Socket was probably closed before client had a chance to read
            // response
            processException = e;
        }

        if (expectPass) {
            Assert.assertTrue(client.isResponse200());
            Assert.assertEquals("nullnull7TestValue1TestValue2",
                    client.getResponseBody());
            Assert.assertNull(processException);
            Assert.assertFalse(servlet.getExceptionDuringRead());
        } else {
            if (processException == null) {
                Assert.assertTrue(client.getResponseLine(), client.isResponse400());
            } else {
                // Use fall-back for checking the error occurred
                Assert.assertTrue(servlet.getExceptionDuringRead());
            }
        }
    }


    @Test
    public void testTrailerFieldNamesAreLowerCase() throws Exception {
        doTestTrailerFieldNames("X-Trailer1: TestValue1" + CRLF + "X-TRAILER2: TestValue2" + CRLF,
                "nullnull7TestValue1TestValue2");
    }


    @Test
    public void testTrailerFieldNamesDifferingInCaseAreMerged() throws Exception {
        doTestTrailerFieldNames("X-Trailer1: a" + CRLF + "x-trailer1: b" + CRLF, "nullnull7a,bnull");
    }


    private void doTestTrailerFieldNames(String trailers, String expectedBody) throws Exception {
        // Setup Tomcat instance
        Tomcat tomcat = getTomcatInstance();

        // No file system docBase required
        Context ctx = getProgrammaticRootContext();

        // Configure allowed trailer headers
        Assert.assertTrue(tomcat.getConnector().setProperty("allowedTrailerHeaders", "x-trailer1,x-trailer2"));

        EchoHeaderServlet servlet = new EchoHeaderServlet(true);
        Tomcat.addServlet(ctx, "servlet", servlet);
        ctx.addServletMapping("/", "servlet");

        tomcat.start();

        // @formatter:off
        String[] request = new String[] {
                "POST /echo-params.jsp HTTP/1.1" + CRLF +
                    "Host: any" + CRLF +
                    "Transfer-encoding: chunked" + CRLF +
                    SimpleHttpClient.HTTP_HEADER_CONTENT_TYPE_FORM_URL_ENCODING +
                    "Connection: close" + CRLF +
                    CRLF +
                    "3" + CRLF +
                    "a=0" + CRLF +
                    "4" + CRLF +
                    "&b=1" + CRLF +
                    "0" + CRLF +
                    trailers +
                    CRLF
        };
        // @formatter:on

        TrailerClient client = new TrailerClient(tomcat.getConnector().getLocalPort());
        client.setRequest(request);

        client.connect();
        client.processRequest();

        Assert.assertTrue(client.isResponse200());
        Assert.assertEquals(expectedBody, client.getResponseBody());
    }


    @Test
    public void testTrailingHeadersSizeLimitBelowLimit() throws Exception {
        doTestTrailingHeadersSizeLimit(17, "x-trailer: Test", false);
    }


    @Test
    public void testTrailingHeadersSizeLimitAtLimit() throws Exception {
        doTestTrailingHeadersSizeLimit(18, "x-trailer: Test", false);
    }


    @Test
    public void testTrailingHeadersSizeLimitAboveLimit() throws Exception {
        doTestTrailingHeadersSizeLimit(19, "x-trailer: Test", true);
    }


    @Test
    public void testTrailingHeadersSizeLimitReadByServletOver8k() throws Exception {
        Tomcat tomcat = getTomcatInstance();

        Context ctx = getProgrammaticRootContext();

        BodyReadServlet servlet = new BodyReadServlet(false, Integer.MAX_VALUE);
        Tomcat.addServlet(ctx, "servlet", servlet);
        ctx.addServletMapping("/", "servlet");

        tomcat.start();

        TrailerClient client = new TrailerClient(tomcat.getConnector().getLocalPort());
        client.setRequest(createChunkedRequest(createTrailerHeader(TRAILER_SIZE_LIMIT + 1), true));

        client.connect();
        Exception processException = null;
        try {
            client.processRequest();
        } catch (Exception e) {
            processException = e;
        }

        Assert.assertEquals(7, servlet.getCountRead());
        Assert.assertTrue(servlet.getExceptionDuringRead());
        if (processException == null) {
            Assert.assertTrue(client.getResponseLine(), client.isResponse400());
        }
    }


    @Test
    public void testTrailingHeadersSizeLimitSwallowedOver8k() throws Exception {
        Tomcat tomcat = getTomcatInstance();

        Context ctx = getProgrammaticRootContext();

        Tomcat.addServlet(ctx, "servlet", new CommitResponseServlet());
        ctx.addServletMapping("/", "servlet");

        tomcat.start();

        TrailerClient client = new TrailerClient(tomcat.getConnector().getLocalPort());
        client.setUseContentLength(true);
        client.setRequest(createChunkedRequest(createTrailerHeader(TRAILER_SIZE_LIMIT + 1), false));

        client.connect();
        client.sendRequest();
        client.readResponse(true);

        Assert.assertTrue(client.getResponseLine(), client.isResponse200());
        Assert.assertEquals("OK", client.getResponseBody());

        client.resetResponse();
        try {
            client.sendRequest();
            client.readResponse(true);
        } catch (IOException ioe) {
            // Ignore - in case the read fails due to a closed connection
        }

        Assert.assertNull(client.getResponseLine());
    }


    /*
     * This test uses the fact that the header is simply concatenated to insert a pipelined request. The pipelined
     * request should not trigger the trailing header size limit. Note that 19 is just enough for the first request.
     */
    @Test
    public void testTrailingHeadersSizeLimitPipelining() throws Exception {
        // @formatter:off
        doTestTrailingHeadersSizeLimit(19,
                "x-trailer: Test" + CRLF +
                CRLF +
                "POST /echo-params.jsp HTTP/1.1" + CRLF +
                "Host: any" + CRLF +
                "Transfer-encoding: chunked" + CRLF +
                SimpleHttpClient.HTTP_HEADER_CONTENT_TYPE_FORM_URL_ENCODING +
                "Connection: close" + CRLF +
                CRLF +
                "3" + CRLF +
                "a=0" + CRLF +
                "4" + CRLF +
                "&b=1" + CRLF +
                "0" + CRLF +
                "x-trailer: Test",
                true);
        // @formatter:on
    }


    @Test
    public void testTrailingHeadersCountLimitBelowLimit() throws Exception {
        doTestTrailingHeadersCountLimit(TRAILER_COUNT_LIMIT - 1, true);
    }


    @Test
    public void testTrailingHeadersCountLimitAtLimit() throws Exception {
        doTestTrailingHeadersCountLimit(TRAILER_COUNT_LIMIT, true);
    }


    @Test
    public void testTrailingHeadersCountLimitAboveLimit() throws Exception {
        doTestTrailingHeadersCountLimit(TRAILER_COUNT_LIMIT + 1, false);
    }


    /*
     * maxTrailerCount=-1 disables the count limit entirely; 50 trailers must be accepted.
     * Total trailer bytes are ~850, well within the default maxTrailerSize (8 KiB).
     */
    @Test
    public void testTrailingHeadersCountLimitDisabled() throws Exception {
        doTestTrailingHeadersCountLimit(50, true, -1);
    }


    /*
     * maxTrailerCount=0 means zero trailers are permitted; even one trailer must be rejected.
     * Mirrors the HTTP/2 count=0 case in TestHttp2Limits.
     */
    @Test
    public void testTrailingHeadersCountLimitZeroRejectsAny() throws Exception {
        doTestTrailingHeadersCountLimit(1, false, 0);
    }


    /*
     * maxTrailerCount=0 with no trailers sent: the limit guard (trailerCount > 0) is never
     * triggered, so the request must succeed.
     */
    @Test
    public void testTrailingHeadersCountLimitZeroAllowsNone() throws Exception {
        doTestTrailingHeadersCountLimit(0, true, 0);
    }


    /*
     * Positive parse assertion: proves trailers are actually echoed (not silently dropped)
     * when the count is under the limit.  EchoHeaderServlet outputs:
     *   {pre-read x-trailer1}{pre-read x-trailer2}{body-byte-count}
     *   {post-read x-trailer1}{post-read x-trailer2}
     * Body "a=0&b=1" = 7 bytes; only x-trailer1 is sent and allowed.
     */
    @Test
    public void testTrailingHeadersCountLimitParsedCorrectly() throws Exception {
        Tomcat tomcat = getTomcatInstance();

        Context ctx = getProgrammaticRootContext();

        Assert.assertTrue(tomcat.getConnector().setProperty("maxTrailerCount", Integer.toString(TRAILER_COUNT_LIMIT)));
        Assert.assertTrue(tomcat.getConnector().setProperty("allowedTrailerHeaders", "x-trailer1"));

        Tomcat.addServlet(ctx, "servlet", new EchoHeaderServlet(true));
        ctx.addServletMapping("/", "servlet");

        tomcat.start();

        // @formatter:off
        String[] request = new String[] {
                "POST /echo-params.jsp HTTP/1.1" + CRLF +
                    "Host: any" + CRLF +
                    "Transfer-encoding: chunked" + CRLF +
                    SimpleHttpClient.HTTP_HEADER_CONTENT_TYPE_FORM_URL_ENCODING +
                    "Connection: close" + CRLF +
                    CRLF +
                    "3" + CRLF +
                    "a=0" + CRLF +
                    "4" + CRLF +
                    "&b=1" + CRLF +
                    "0" + CRLF +
                    "x-trailer1: TestValue1" + CRLF +
                    CRLF
        };
        // @formatter:on

        TrailerClient client = new TrailerClient(tomcat.getConnector().getLocalPort());
        client.setRequest(request);

        client.connect();
        client.processRequest();
        Assert.assertTrue(client.isResponse200());
        // pre-read trailers both null; 7 body bytes; post-read x-trailer1 echoed; x-trailer2 not sent -> null
        Assert.assertEquals("nullnull7TestValue1null", client.getResponseBody());
    }


    private void doTestTrailingHeadersCountLimit(int trailerCount, boolean ok) throws Exception {
        doTestTrailingHeadersCountLimit(trailerCount, ok, TRAILER_COUNT_LIMIT);
    }


    private void doTestTrailingHeadersCountLimit(int trailerCount, boolean ok, int maxTrailerCount) throws Exception {
        // Setup Tomcat instance
        Tomcat tomcat = getTomcatInstance();

        // No file system docBase required
        Context ctx = getProgrammaticRootContext();

        Tomcat.addServlet(ctx, "servlet", new EchoHeaderServlet(false));
        ctx.addServletMapping("/", "servlet");

        // Limit the number of trailing headers
        Assert.assertTrue(tomcat.getConnector().setProperty("maxTrailerCount", Integer.toString(maxTrailerCount)));
        tomcat.start();

        // Build a chunked request with trailerCount distinct trailer headers
        StringBuilder trailerHeaders = new StringBuilder();
        for (int i = 0; i < trailerCount; i++) {
            trailerHeaders.append("x-trailer-").append(i).append(": a").append(CRLF);
        }

        // @formatter:off
        String[] request = new String[] {
                "POST /echo-params.jsp HTTP/1.1" + CRLF +
                    "Host: any" + CRLF +
                    "Transfer-encoding: chunked" + CRLF +
                    SimpleHttpClient.HTTP_HEADER_CONTENT_TYPE_FORM_URL_ENCODING +
                    "Connection: close" + CRLF +
                    CRLF +
                    "3" + CRLF +
                    "a=0" + CRLF +
                    "4" + CRLF +
                    "&b=1" + CRLF +
                    "0" + CRLF +
                    trailerHeaders.toString() +
                    CRLF
        };
        // @formatter:on

        TrailerClient client = new TrailerClient(tomcat.getConnector().getLocalPort());
        client.setRequest(request);

        client.connect();
        client.processRequest();
        if (ok) {
            Assert.assertTrue(client.getResponseLine(), client.isResponse200());
        } else {
            Assert.assertTrue(client.getResponseLine(), client.isResponse400());
        }
    }


    /*
     * Since limit includes CRLF at end of trailer and final CRLF
     */
    private void doTestTrailingHeadersSizeLimit(int trailerSizeLimit, String trailerHeader, boolean pass) throws Exception {
        // Setup Tomcat instance
        Tomcat tomcat = getTomcatInstance();

        // No file system docBase required
        Context ctx = getProgrammaticRootContext();

        Tomcat.addServlet(ctx, "servlet", new EchoHeaderServlet(false));
        ctx.addServletMapping("/", "servlet");

        // Limit the size of the trailing header
        Assert.assertTrue(tomcat.getConnector().setProperty("maxTrailerSize", Integer.toString(trailerSizeLimit)));
        tomcat.start();

        // @formatter:off
        String[] request = new String[] {
                "POST /echo-params.jsp HTTP/1.1" + CRLF +
                    "Host: any" + CRLF +
                    "Transfer-encoding: chunked" + CRLF +
                    SimpleHttpClient.HTTP_HEADER_CONTENT_TYPE_FORM_URL_ENCODING +
                    "Connection: close" + CRLF +
                    CRLF +
                    "3" + CRLF +
                    "a=0" + CRLF +
                    "4" + CRLF +
                    "&b=1" + CRLF +
                    "0" + CRLF +
                    trailerHeader + CRLF +
                    CRLF
        };
        // @formatter:on

        TrailerClient client =
                new TrailerClient(tomcat.getConnector().getLocalPort());
        client.setRequest(request);

        client.connect();
        client.processRequest();
        if (pass) {
            Assert.assertTrue(client.isResponse200());
        } else {
            Assert.assertTrue(client.isResponse400());
        }
    }


    private String[] createChunkedRequest(String trailerHeader, boolean closeConnection) {
        String connectionHeader = closeConnection ? "Connection: close" + CRLF : "";

        // @formatter:off
        return new String[] {
                "POST / HTTP/1.1" + CRLF +
                    "Host: localhost" + CRLF +
                    "Transfer-encoding: chunked" + CRLF +
                    SimpleHttpClient.HTTP_HEADER_CONTENT_TYPE_FORM_URL_ENCODING +
                    connectionHeader +
                    CRLF +
                    "3" + CRLF +
                    "a=0" + CRLF +
                    "4" + CRLF +
                    "&b=1" + CRLF +
                    "0" + CRLF +
                    trailerHeader + CRLF +
                    CRLF
        };
        // @formatter:on
    }


    private String createTrailerHeader(int totalTrailerSize) {
        int valueSize = totalTrailerSize - "x-trailer: ".length() - (2 * CRLF.length());
        return "x-trailer: " + "x".repeat(valueSize);
    }


    @Test
    public void testExtensionSizeLimitOneBelow() throws Exception {
        doTestExtensionSizeLimit(EXT_SIZE_LIMIT - 1, true);
    }


    @Test
    public void testExtensionSizeLimitExact() throws Exception {
        doTestExtensionSizeLimit(EXT_SIZE_LIMIT, true);
    }


    @Test
    public void testExtensionSizeLimitOneOver() throws Exception {
        doTestExtensionSizeLimit(EXT_SIZE_LIMIT + 1, false);
    }


    @Test
    public void testExtensionSizeLimitBwsExact() throws Exception {
        doTestExtensionSizeLimit(EXT_SIZE_LIMIT, true, true);
    }


    @Test
    public void testExtensionSizeLimitBwsOneOver() throws Exception {
        doTestExtensionSizeLimit(EXT_SIZE_LIMIT + 1, false, true);
    }


    private void doTestExtensionSizeLimit(int len, boolean ok) throws Exception {
        doTestExtensionSizeLimit(len, ok, false);
    }


    private void doTestExtensionSizeLimit(int len, boolean ok, boolean bws) throws Exception {
        // Setup Tomcat instance
        Tomcat tomcat = getTomcatInstance();

        Assert.assertTrue(tomcat.getConnector().setProperty(
                "maxExtensionSize", Integer.toString(EXT_SIZE_LIMIT)));

        // No file system docBase required
        Context ctx = getProgrammaticRootContext();

        Tomcat.addServlet(ctx, "servlet", new EchoHeaderServlet(ok));
        ctx.addServletMapping("/", "servlet");

        tomcat.start();

        // @formatter:off
        String[] request = new String[] {
                "POST /echo-params.jsp HTTP/1.1" + CRLF +
                    "Host: any" + CRLF +
                    "Transfer-encoding: chunked" + CRLF +
                    SimpleHttpClient.HTTP_HEADER_CONTENT_TYPE_FORM_URL_ENCODING +
                    "Connection: close" + CRLF +
                    CRLF +
                    "3" + createExtension(len, bws) + CRLF +
                    "a=0" + CRLF +
                    "4" + CRLF +
                    "&b=1" + CRLF +
                    "0" + CRLF +
                    CRLF
        };
        // @formatter:on

        TrailerClient client =
                new TrailerClient(tomcat.getConnector().getLocalPort());
        client.setRequest(request);

        client.connect();
        client.processRequest();

        if (ok) {
            Assert.assertTrue(client.getResponseLine(), client.isResponse200());
        } else {
            Assert.assertTrue(client.getResponseLine(), client.isResponse400());
        }
    }


    /*
     * Creates a chunk extension of the given length. If BWS is requested, it is placed before the extension and is
     * included in the length since it counts towards the limit.
     */
    private static String createExtension(int len, boolean bws) {
        StringBuilder extension = new StringBuilder(len);
        if (bws) {
            String ext = ";foo=x";
            for (int i = 0; i < (len - ext.length()); i++) {
                extension.append(' ');
            }
            extension.append(ext);
        } else {
            extension.append(";foo=");
            while (extension.length() < len) {
                extension.append('x');
            }
        }
        return extension.toString();
    }

    @Test
    public void testNoTrailingHeaders() throws Exception {
        // Setup Tomcat instance
        Tomcat tomcat = getTomcatInstance();

        // No file system docBase required
        Context ctx = getProgrammaticRootContext();

        Tomcat.addServlet(ctx, "servlet", new EchoHeaderServlet(true));
        ctx.addServletMapping("/", "servlet");

        tomcat.start();

        // @formatter:off
        String request =
                "POST /echo-params.jsp HTTP/1.1" + CRLF +
                "Host: any" + CRLF +
                "Transfer-encoding: chunked" + CRLF +
                SimpleHttpClient.HTTP_HEADER_CONTENT_TYPE_FORM_URL_ENCODING +
                "Connection: close" + CRLF +
                CRLF +
                "3" + CRLF +
                "a=0" + CRLF +
                "4" + CRLF +
                "&b=1" + CRLF +
                "0" + CRLF +
                CRLF;
        // @formatter:on

        TrailerClient client =
                new TrailerClient(tomcat.getConnector().getLocalPort());
        client.setRequest(new String[] {request});

        client.connect();
        client.processRequest();
        Assert.assertEquals("nullnull7nullnull", client.getResponseBody());
    }

    @Test
    public void testChunkSizeZero() throws Exception {
        doTestChunkSize(true, true, "", 10, 0);
    }

    @Test
    public void testChunkSizeAbsent() throws Exception {
        doTestChunkSize(false, false, CRLF, 10, 0);
    }

    @Test
    public void testChunkSizeTwentyFive() throws Exception {
        doTestChunkSize(true, true, "19" + CRLF
                + "Hello World!Hello World!!" + CRLF, 40, 25);
    }

    @Test
    public void testChunkSizeEightDigit() throws Exception {
        doTestChunkSize(true, true, "0000000C" + CRLF
                + "Hello World!" + CRLF, 20, 12);
    }

    @Test
    public void testChunkSizeNineDigit() throws Exception {
        doTestChunkSize(false, false, "00000000C" + CRLF
                + "Hello World!" + CRLF, 20, 12);
    }

    @Test
    public void testChunkSizeLong() throws Exception {
        doTestChunkSize(true, false, "7fFFffFF" + CRLF
                + "Hello World!" + CRLF, 10, 10);
    }

    @Test
    public void testChunkSizeIntegerMinValue() throws Exception {
        doTestChunkSize(false, false, "80000000" + CRLF
                + "Hello World!" + CRLF, 10, 10);
    }

    @Test
    public void testChunkSizeMinusOne() throws Exception {
        doTestChunkSize(false, false, "ffffffff" + CRLF
                + "Hello World!" + CRLF, 10, 10);
    }

    @Test
    public void testChunkSizeBwsBeforeExtension() throws Exception {
        // RFC 9112, section 7.1.1: chunk-ext = *( BWS ";" BWS chunk-ext-name [ BWS "=" BWS chunk-ext-val ] )
        doTestChunkSize(true, true, "C ;a=b" + CRLF + "Hello World!" + CRLF, 20, 12);
    }

    @Test
    public void testChunkSizeBwsTabBeforeExtension() throws Exception {
        doTestChunkSize(true, true, "C \t ;a" + CRLF + "Hello World!" + CRLF, 20, 12);
    }

    @Test
    public void testChunkSizeBwsWithoutExtension() throws Exception {
        doTestChunkSize(false, false, "C " + CRLF + "Hello World!" + CRLF, 20, 12);
    }

    @Test
    public void testChunkSizeBwsBeforeChunkSize() throws Exception {
        doTestChunkSize(false, false, " C;a" + CRLF + "Hello World!" + CRLF, 20, 12);
    }

    @Test
    public void testChunkSizeBwsWithinChunkSize() throws Exception {
        doTestChunkSize(false, false, "C C;a" + CRLF + "Hello World!" + CRLF, 20, 12);
    }

    /**
     * @param expectPass
     *            If the servlet is expected to process the request
     * @param expectReadWholeBody
     *            If the servlet is expected to fully read the body and reliably
     *            deliver a response
     * @param chunks
     *            Text of chunks
     * @param readLimit
     *            Do not read more than this many bytes
     * @param expectReadCount
     *            Expected count of read bytes
     * @throws Exception
     *             Unexpected
     */
    private void doTestChunkSize(boolean expectPass,
            boolean expectReadWholeBody, String chunks, int readLimit,
            int expectReadCount) throws Exception {
        // Setup Tomcat instance
        Tomcat tomcat = getTomcatInstance();

        // No file system docBase required
        Context ctx = getProgrammaticRootContext();

        BodyReadServlet servlet = new BodyReadServlet(expectPass, readLimit);
        Tomcat.addServlet(ctx, "servlet", servlet);
        ctx.addServletMapping("/", "servlet");

        tomcat.start();

        // @formatter:off
        String request =
                "POST /echo-params.jsp HTTP/1.1" + CRLF +
                "Host: any" + CRLF +
                "Transfer-encoding: chunked" + CRLF +
                "Content-Type: text/plain" + CRLF +
                (expectPass ? "Connection: close" + CRLF : "") +
                CRLF +
                chunks +
                "0" + CRLF +
                CRLF;
        // @formatter:on

        TrailerClient client = new TrailerClient(tomcat.getConnector().getLocalPort());
        // Need to use the content length here as variations in Connector and
        // JVM+OS behaviour mean that in some circumstances the client may see
        // an IOException rather than the response body when the server closes
        // the connection.
        client.setUseContentLength(true);
        client.setRequest(new String[] { request });

        Exception processException = null;
        client.connect();
        try {
            client.processRequest();
            client.disconnect();
        } catch (Exception e) {
            // Socket was probably closed before client had a chance to read
            // response
            processException = e;
        }
        if (expectPass) {
            if (expectReadWholeBody) {
                Assert.assertNull(processException);
            }
            if (processException == null) {
                Assert.assertTrue(client.getResponseLine(), client.isResponse200());
                Assert.assertEquals(String.valueOf(expectReadCount),
                        client.getResponseBody());
            }
            Assert.assertEquals(expectReadCount, servlet.getCountRead());
        } else {
            if (processException == null) {
                Assert.assertTrue(client.getResponseLine(), client.isResponse400());
            }
            Assert.assertEquals(0, servlet.getCountRead());
            Assert.assertTrue(servlet.getExceptionDuringRead());
        }
    }


    @Test
    public void testTrailerHeaderNameNotTokenThrowException() throws Exception {
        doTestTrailerHeaderNameNotToken(false);
    }

    @Test
    public void testTrailerHeaderNameNotTokenSwallowException() throws Exception {
        doTestTrailerHeaderNameNotToken(true);
    }

    private void doTestTrailerHeaderNameNotToken(boolean swallowException) throws Exception {

        // Setup Tomcat instance
        Tomcat tomcat = getTomcatInstance();

        // No file system docBase required
        Context ctx = getProgrammaticRootContext();

        Tomcat.addServlet(ctx, "servlet", new SwallowBodyServlet(swallowException));
        ctx.addServletMapping("/", "servlet");

        tomcat.start();

        // @formatter:off
        String[] request = new String[] {
                "POST / HTTP/1.1" + CRLF +
                    "Host: localhost" + CRLF +
                    "Transfer-encoding: chunked" + CRLF +
                    SimpleHttpClient.HTTP_HEADER_CONTENT_TYPE_FORM_URL_ENCODING +
                    "Connection: close" + CRLF +
                    CRLF +
                    "3" + CRLF +
                    "a=0" + CRLF +
                    "4" + CRLF +
                    "&b=1" + CRLF +
                    "0" + CRLF +
                    "x@trailer: Test" + CRLF +
                    CRLF
        };
        // @formatter:on

        TrailerClient client = new TrailerClient(tomcat.getConnector().getLocalPort());
        client.setRequest(request);

        client.connect();
        client.processRequest();
        // Expected to fail because of invalid trailer header name
        Assert.assertTrue(client.getResponseLine(), client.isResponse400());
    }

    private static class SwallowBodyServlet extends HttpServlet {
        private static final long serialVersionUID = 1L;

        private final boolean swallowException;

        SwallowBodyServlet(boolean swallowException) {
            this.swallowException = swallowException;
        }

        @Override
        protected void doPost(HttpServletRequest req, HttpServletResponse resp)
                throws ServletException, IOException {
            resp.setContentType("text/plain");
            PrintWriter pw = resp.getWriter();

            // Read the body
            InputStream is = req.getInputStream();
            try {
                while (is.read() > -1) {
                }
                pw.write("OK");
            } catch (IOException ioe) {
                if (!swallowException) {
                    throw ioe;
                }
            }
        }
    }

    private static class CommitResponseServlet extends HttpServlet {
        private static final long serialVersionUID = 1L;

        @Override
        protected void doPost(HttpServletRequest req, HttpServletResponse resp)
                throws ServletException, IOException {
            resp.setContentType("text/plain");
            resp.setContentLength(2);
            resp.getWriter().write("OK");
            resp.flushBuffer();
        }
    }

    private static class EchoHeaderServlet extends HttpServlet {
        private static final long serialVersionUID = 1L;

        private boolean exceptionDuringRead = false;

        private final boolean expectPass;

        EchoHeaderServlet(boolean expectPass) {
            this.expectPass = expectPass;
        }

        @Override
        protected void doPost(HttpServletRequest req, HttpServletResponse resp)
                throws ServletException, IOException {
            resp.setContentType("text/plain");
            PrintWriter pw = resp.getWriter();
            // Headers not visible yet, body not processed
            dumpHeader("x-trailer1", req, pw);
            dumpHeader("x-trailer2", req, pw);

            // Read the body - quick and dirty
            InputStream is = req.getInputStream();
            int count = 0;
            try {
                while (is.read() > -1) {
                    count++;
                }
            } catch (IOException ioe) {
                exceptionDuringRead = true;
                if (!expectPass) { // as expected
                    log(ioe.toString());
                    if (!resp.isCommitted()) {
                        resp.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
                    }
                    return;
                }
                throw ioe;
            }

            pw.write(Integer.toString(count));

            // Headers should be visible now
            dumpHeader("x-trailer1", req, pw);
            dumpHeader("x-trailer2", req, pw);
        }

        public boolean getExceptionDuringRead() {
            return exceptionDuringRead;
        }

        private void dumpHeader(String headerName, HttpServletRequest req,
                PrintWriter pw) {
            String value = req.isTrailerFieldsReady() ? req.getTrailerFields().get(headerName) : null;
            if (value == null) {
                value = "null";
            }
            pw.write(value);
        }
    }

    /*
     * A bare CR in the chunk header line must be rejected regardless of whether available() has been called to
     * pre-parse the chunk header.
     */
    @Test
    public void testChunkHeaderBareCrBareLf() throws Exception {
        doTestChunkHeaderBareCr("2\r5\n", false);
    }

    @Test
    public void testChunkHeaderBareCrBareLfAvailable() throws Exception {
        doTestChunkHeaderBareCr("2\r5\n", true);
    }

    @Test
    public void testChunkHeaderExtensionBareCrBareLf() throws Exception {
        doTestChunkHeaderBareCr("2;a\r5\n", false);
    }

    @Test
    public void testChunkHeaderExtensionBareCrBareLfAvailable() throws Exception {
        doTestChunkHeaderBareCr("2;a\r5\n", true);
    }

    @Test
    public void testChunkSizeBwsBeforeExtensionAvailable() throws Exception {
        doTestSecondChunkHeader("25 ;a" + CRLF, true, true);
    }

    @Test
    public void testChunkSizeBwsWithoutExtensionAvailable() throws Exception {
        doTestSecondChunkHeader("25 " + CRLF, true, false);
    }

    @Test
    public void testChunkSizeBwsWithinChunkSizeAvailable() throws Exception {
        doTestSecondChunkHeader("2 5;a" + CRLF, true, false);
    }

    /*
     * Processors, and the input filters they use, are reused. A chunk header that is rejected part way through must
     * not affect the next request that uses the same filter.
     */
    @Test
    public void testChunkSizeBwsWithoutExtensionThenValidRequest() throws Exception {
        Tomcat tomcat = getTomcatInstance();

        // No file system docBase required
        Context ctx = getProgrammaticRootContext();

        AvailableBodyServlet servlet = new AvailableBodyServlet(false);
        Tomcat.addServlet(ctx, "servlet", servlet);
        ctx.addServletMapping("/", "servlet");

        tomcat.start();

        /*
         * The client reads until the server closes the connection. The server releases the processor before it closes
         * the connection, so the second request uses the processor that the first request used.
         */
        TrailerClient client = new TrailerClient(tomcat.getConnector().getLocalPort());
        client.setRequest(new String[] { createSecondChunkHeaderRequest("25 " + CRLF) });
        client.connect();
        try {
            client.processRequest();
            client.disconnect();
        } catch (IOException ioe) {
            // Socket was probably closed before client had a chance to read response
        }
        Assert.assertTrue("Invalid chunk header was accepted", servlet.getExceptionDuringRead());

        client.reset();
        client.setRequest(new String[] { createSecondChunkHeaderRequest("25" + CRLF) });
        client.connect();
        client.processRequest();
        client.disconnect();
        Assert.assertTrue(client.getResponseLine(), client.isResponse200());
        Assert.assertEquals(40, servlet.getCountRead());
    }

    @Test
    public void testExtensionSizeLimitAvailableExact() throws Exception {
        doTestExtensionSizeLimitAvailable(EXT_SIZE_LIMIT, true, false);
    }

    @Test
    public void testExtensionSizeLimitAvailableOneOver() throws Exception {
        doTestExtensionSizeLimitAvailable(EXT_SIZE_LIMIT + 1, false, false);
    }

    @Test
    public void testExtensionSizeLimitBwsAvailableExact() throws Exception {
        doTestExtensionSizeLimitAvailable(EXT_SIZE_LIMIT, true, true);
    }

    @Test
    public void testExtensionSizeLimitBwsAvailableOneOver() throws Exception {
        doTestExtensionSizeLimitAvailable(EXT_SIZE_LIMIT + 1, false, true);
    }

    /*
     * The limit must also be applied when the chunk header is pre-parsed by a call to available().
     */
    private void doTestExtensionSizeLimitAvailable(int len, boolean ok, boolean bws) throws Exception {
        Assert.assertTrue(
                getTomcatInstance().getConnector().setProperty("maxExtensionSize", Integer.toString(EXT_SIZE_LIMIT)));
        doTestSecondChunkHeader("25" + createExtension(len, bws) + CRLF, true, ok);
    }

    private void doTestChunkHeaderBareCr(String secondChunkHeader, boolean callAvailable) throws Exception {
        doTestSecondChunkHeader(secondChunkHeader, callAvailable, false);
    }

    private void doTestSecondChunkHeader(String secondChunkHeader, boolean callAvailable, boolean expectPass)
            throws Exception {
        Tomcat tomcat = getTomcatInstance();

        // No file system docBase required
        Context ctx = getProgrammaticRootContext();

        AvailableBodyServlet servlet = new AvailableBodyServlet(callAvailable);
        Tomcat.addServlet(ctx, "servlet", servlet);
        ctx.addServletMapping("/", "servlet");

        tomcat.start();

        TrailerClient client = new TrailerClient(tomcat.getConnector().getLocalPort());
        client.setUseContentLength(true);
        client.setRequest(new String[] { createSecondChunkHeaderRequest(secondChunkHeader) });

        Exception processException = null;
        client.connect();
        try {
            client.processRequest();
            client.disconnect();
        } catch (Exception e) {
            // Socket was probably closed before client had a chance to read response
            processException = e;
        }

        if (expectPass) {
            Assert.assertNull(processException);
            Assert.assertTrue(client.getResponseLine(), client.isResponse200());
            Assert.assertFalse("Valid chunk header was rejected", servlet.getExceptionDuringRead());
            Assert.assertEquals(40, servlet.getCountRead());
            return;
        }
        if (processException == null) {
            Assert.assertTrue(client.getResponseLine(), client.isResponse400());
        }
        Assert.assertTrue("Invalid chunk header was accepted", servlet.getExceptionDuringRead());
        Assert.assertEquals("Data from the invalid chunk was read", 3, servlet.getCountRead());
    }


    /*
     * Creates a request with a three byte first chunk and a second chunk that has a size of 0x25 (37) if its header
     * is accepted.
     */
    private static String createSecondChunkHeaderRequest(String secondChunkHeader) {
        // @formatter:off
        return
                "POST / HTTP/1.1" + CRLF +
                "Host: any" + CRLF +
                "Transfer-encoding: chunked" + CRLF +
                "Content-Type: text/plain" + CRLF +
                "Connection: close" + CRLF +
                CRLF +
                "3" + CRLF +
                "abc" + CRLF +
                secondChunkHeader +
                "xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx" + CRLF +
                "0" + CRLF +
                CRLF;
        // @formatter:on
    }


    private static class AvailableBodyServlet extends HttpServlet {
        private static final long serialVersionUID = 1L;

        private final boolean callAvailable;
        private volatile boolean exceptionDuringRead = false;
        private volatile int countRead = 0;

        AvailableBodyServlet(boolean callAvailable) {
            this.callAvailable = callAvailable;
        }

        @Override
        protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            resp.setContentType("text/plain");

            InputStream is = req.getInputStream();
            try {
                // Read exactly the first chunk so the next read starts at the second chunk header
                byte[] first = new byte[3];
                int read = 0;
                while (read < first.length) {
                    int n = is.read(first, read, first.length - read);
                    if (n < 0) {
                        break;
                    }
                    read += n;
                }
                countRead = read;

                if (callAvailable) {
                    // Triggers pre-parsing of the next chunk header
                    is.available();
                }

                byte[] buf = new byte[64];
                int n;
                while ((n = is.read(buf)) > 0) {
                    countRead += n;
                }
            } catch (IOException ioe) {
                exceptionDuringRead = true;
                if (!resp.isCommitted()) {
                    resp.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
                }
                return;
            }
            resp.getWriter().write(Integer.toString(countRead));
        }

        public boolean getExceptionDuringRead() {
            return exceptionDuringRead;
        }

        public int getCountRead() {
            return countRead;
        }
    }


    private static class BodyReadServlet extends HttpServlet {
        private static final long serialVersionUID = 1L;

        private boolean exceptionDuringRead = false;
        private int countRead = 0;
        private final boolean expectPass;
        private final int readLimit;

        BodyReadServlet(boolean expectPass, int readLimit) {
            this.expectPass = expectPass;
            this.readLimit = readLimit;
        }

        @Override
        protected void doPost(HttpServletRequest req, HttpServletResponse resp)
                throws ServletException, IOException {
            resp.setContentType("text/plain");
            PrintWriter pw = resp.getWriter();

            // Read the body - quick and dirty
            InputStream is = req.getInputStream();
            try {
                while (is.read() > -1 && countRead < readLimit) {
                    countRead++;
                }
            } catch (IOException ioe) {
                exceptionDuringRead = true;
                if (!expectPass) { // as expected
                    log(ioe.toString());
                    if (!resp.isCommitted()) {
                        resp.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
                    }
                    return;
                }
                throw ioe;
            }

            pw.write(Integer.toString(countRead));
        }

        public boolean getExceptionDuringRead() {
            return exceptionDuringRead;
        }

        public int getCountRead() {
            return countRead;
        }
    }

    private static class TrailerClient extends SimpleHttpClient {

        TrailerClient(int port) {
            setPort(port);
        }

        @Override
        public boolean isResponseBodyOK() {
            return getResponseBody().contains("TestTestTest");
        }
    }


    @Test
    public void doTestIncompleteChunkedBody() throws Exception {

        // Setup Tomcat instance
        Tomcat tomcat = getTomcatInstance();

        // No file system docBase required
        Context ctx = getProgrammaticRootContext();

        Tomcat.addServlet(ctx, "servlet", new SwallowBodyServlet(false));
        ctx.addServletMapping("/", "servlet");

        tomcat.start();

        // @formatter:off
        String[] request = new String[] {
                "POST / HTTP/1.1" + CRLF +
                    "Host: localhost" + CRLF +
                    "Transfer-encoding: chunked" + CRLF +
                    CRLF +
                    "3" + CRLF
        };
        // @formatter:on

        TrailerClient client = new TrailerClient(tomcat.getConnector().getLocalPort());
        client.setUseContentLength(true);

        client.setRequest(request);
        client.connect();
        try {
            client.processRequest();
        } catch (IOException ioe) {
            // Ignore - Triggered by connection being dropped after error
        }
        // NIO2 may (will?) return null here
        String responseLine = client.getResponseLine();
        if (responseLine == null) {
            // 400 response not read(/written?) before connection was dropped.
        } else {
            Assert.assertTrue(client.getResponseLine(), client.isResponse400());
        }
    }


    @Test
    public void doTestMaxSwallowSizeBelow() throws Exception {
        doTestMaxSwallowSize(1000, true);
    }


    @Test
    public void doTestMaxSwallowSizeAbove() throws Exception {
        doTestMaxSwallowSize(10, false);
    }


    private void doTestMaxSwallowSize(int maxSwallowSize, boolean pass) throws Exception {

        // Setup Tomcat instance
        Tomcat tomcat = getTomcatInstance();

        tomcat.getConnector().setProperty("connectionTimeout", "300000");
        // Reduce limits to facilitate testing
        tomcat.getConnector().setProperty("maxSwallowSize", Integer.toString(maxSwallowSize));

        // No file system docBase required
        Context ctx = getProgrammaticRootContext();

        Tomcat.addServlet(ctx, "servlet", new TesterServlet(false));
        ctx.addServletMapping("/", "servlet");

        tomcat.start();

        // @formatter:off
        String[] request = new String[] {
                "GET / HTTP/1.1" + CRLF +
                    "Host: localhost" + CRLF +
                    "Transfer-encoding: chunked" + CRLF +
                    CRLF +
                    "20" + CRLF +
                    "01234567890123456789012345678901" + CRLF +
                    "0" + CRLF +
                    CRLF
        };
        // @formatter:on

        TrailerClient client = new TrailerClient(tomcat.getConnector().getLocalPort());
        client.setUseContentLength(true);

        client.setRequest(request);
        client.connect();
        client.sendRequest();
        client.readResponse(true);

        // Response is committed before connection is closed.
        Assert.assertTrue(client.getResponseLine(), client.isResponse200());

        // Repeat request - should fail
        client.resetResponse();
        client.sendRequest();
        try {
            client.readResponse(true);
        } catch (IOException ioe) {
            // Ignore - in case the read fails due to a closed connection
        }
        if (pass) {
            Assert.assertTrue(client.getResponseLine(), client.isResponse200());
        } else {
            // Connection reset
            Assert.assertNull(client.getResponseLine());
        }
    }


    private static class BodyReadLineServlet extends HttpServlet {
        private static final long serialVersionUID = 1L;

        @Override
        protected void doPost(HttpServletRequest req, HttpServletResponse resp)
                throws ServletException, IOException {

            int lineCount = 0;
            int pauseCount = 0;

            // Read the body one line at a time. There should be ~1s between reads.
            try (InputStream is = req.getInputStream();
                    InputStreamReader isr = new InputStreamReader(is, StandardCharsets.UTF_8);
                    BufferedReader br = new BufferedReader(isr)) {
                long lastRead = 0;
                while (br.readLine() != null) {
                    long thisRead = System.nanoTime();
                    if (lineCount > 0) {
                       /*
                        * After the first line, look for a pause of at least 800ms between reads.
                        */
                        if ((thisRead - lastRead) > TimeUnit.MILLISECONDS.toNanos(800)) {
                            pauseCount++;
                        }
                    }
                    lastRead = thisRead;
                    lineCount++;
                }
            }

            resp.setContentType("text/plain");
            PrintWriter pw = resp.getWriter();
            pw.write(Integer.toString(lineCount) + "," + Integer.toString(pauseCount));
        }
    }


    private static class NonBlockingReadLineServlet extends HttpServlet {
        private static final long serialVersionUID = 1L;

        int lineCount = 0;
        int pauseCount = 0;
        long lastRead = 0;

        @Override
        protected void doPost(HttpServletRequest req, HttpServletResponse resp)
                throws ServletException, IOException {

            final AsyncContext ctx = req.startAsync();
            ServletInputStream is = req.getInputStream();
            is.setReadListener(new ReadListener() {
                @Override
                public void onDataAvailable() throws IOException {
                    byte[] buf = new byte[1024];
                    do {
                        int n = is.read(buf);
                        if (n < 0) {
                            break;
                        } else if (n > 0) {
                            String line = new String(buf, 0, n, StandardCharsets.UTF_8);
                            Assert.assertTrue(line.length() > 0);
                            long thisRead = System.nanoTime();
                            if (lineCount > 0) {
                                /*
                                 * After the first line, look for a pause of at least 800ms between reads.
                                 */
                                if ((thisRead - lastRead) > TimeUnit.MILLISECONDS.toNanos(800)) {
                                    pauseCount++;
                                }
                            }
                            lastRead = thisRead;
                            lineCount++;
                        }
                    } while (is.isReady());
                }

                @Override
                public void onAllDataRead() throws IOException {
                    resp.setContentType("text/plain");
                    PrintWriter pw = resp.getWriter();
                    pw.write(Integer.toString(lineCount) + "," + Integer.toString(pauseCount));
                    ctx.complete();
                }

                @Override
                public void onError(Throwable throwable) {
                    throwable.printStackTrace();
                }

            });

        }
    }


    private static class ReadLineClient extends SimpleHttpClient {

        ReadLineClient(int port) {
            setPort(port);
        }

        @Override
        public boolean isResponseBodyOK() {
            return getResponseBody().equals("5");
        }
    }


    @Test
    public void testChunkedSplitWithReader() throws Exception {
        // Setup Tomcat instance
        Tomcat tomcat = getTomcatInstance();

        // No file system docBase required
        Context ctx = getProgrammaticRootContext();

        BodyReadLineServlet servlet = new BodyReadLineServlet();
        Tomcat.addServlet(ctx, "servlet", servlet);
        ctx.addServletMapping("/test", "servlet");

        tomcat.getConnector().setProperty("connectionTimeout", "300000");
        tomcat.start();

        // @formatter:off
        String[] request = new String[] {
                "POST /test HTTP/1.1" + CRLF +
                    "Host: any" + CRLF +
                    "Transfer-encoding: chunked" + CRLF +
                    SimpleHttpClient.HTTP_HEADER_CONTENT_TYPE_FORM_URL_ENCODING +
                    "Connection: close" + CRLF +
                    CRLF +
                    "7" + CRLF +
                    "DATA01\n", CRLF +
                    "7", CRLF +
                    "DATA02\n" + CRLF,
                "7" + CRLF +
                    // Split the CRLF between writes
                    "DATA03\n" + SimpleHttpClient.CR,
                SimpleHttpClient.LF +
                    "7" + CRLF +
                    "DATA04\n", CRLF +
                    "13" + CRLF,
                "DATA05DATA05DATA05\n" + CRLF +
                    "0" + CRLF +
                    CRLF
        };
        // @formatter:on

        ReadLineClient client = new ReadLineClient(tomcat.getConnector().getLocalPort());
        client.setRequest(request);

        client.connect(300000,300000);
        client.processRequest();
        Assert.assertTrue(client.isResponse200());
        /*
         * Output is "<lines read>,<pauses observer>" so there should be 5 lines read with a pause between each.
         */
        Assert.assertEquals("5,4", client.getResponseBody());
    }


    @Test
    public void testChunkedSplitWithNonBlocking() throws Exception {
        // Setup Tomcat instance
        Tomcat tomcat = getTomcatInstance();

        // No file system docBase required
        Context ctx = getProgrammaticRootContext();

        NonBlockingReadLineServlet servlet = new NonBlockingReadLineServlet();
        Wrapper wrapper = Tomcat.addServlet(ctx, "servlet", servlet);
        wrapper.setAsyncSupported(true);
        ctx.addServletMapping("/test", "servlet");

        tomcat.getConnector().setProperty("connectionTimeout", "300000");
        tomcat.start();

        // @formatter:off
        String[] request = new String[] {
                "POST /test HTTP/1.1" + CRLF +
                    "Host: any" + CRLF +
                    "Transfer-encoding: chunked" + CRLF +
                    SimpleHttpClient.HTTP_HEADER_CONTENT_TYPE_FORM_URL_ENCODING +
                    "Connection: close" + CRLF +
                    CRLF +
                    "7" + CRLF +
                    "DATA01\n", CRLF +
                    "7", CRLF +
                    "DATA02\n" + CRLF,
                "7" + CRLF +
                // Split the CRLF between writes
                    "DATA03\n" + SimpleHttpClient.CR,
                SimpleHttpClient.LF +
                    "7" + CRLF +
                    "DATA04\n", CRLF +
                    "13" + CRLF,
                "DATA05DATA05DATA05\n" + CRLF +
                    "0" + CRLF +
                    CRLF
        };
        // @formatter:on

        ReadLineClient client = new ReadLineClient(tomcat.getConnector().getLocalPort());
        client.setRequest(request);

        client.connect(300000,300000);
        client.processRequest();
        Assert.assertTrue(client.isResponse200());
        /*
         * Output is "<lines read>,<pauses observer>" so there should be 5 lines read with a pause between each.
         */
        Assert.assertEquals("5,4", client.getResponseBody());
    }


    @Test
    public void testExtension01() throws Exception {
        doTestExtension("abc", true);
    }


    @Test
    public void testExtension02() throws Exception {
        doTestExtension("abc=def", true);
    }


    @Test
    public void testExtension03() throws Exception {
        doTestExtension(" a = b ", true);
    }


    @Test
    public void testExtension04() throws Exception {
        doTestExtension(" a = \"b\" ", true);
    }


    @Test
    public void testExtension05() throws Exception {
        doTestExtension("a=b=c", false);
    }


    @Test
    public void testExtension06() throws Exception {
        doTestExtension("a=b;", false);
    }


    @Test
    public void testExtension07() throws Exception {
        doTestExtension("a=\"aa\r\n\"", false);
    }


    private void doTestExtension(String extension, boolean ok) throws Exception {
        // Setup Tomcat instance
        Tomcat tomcat = getTomcatInstance();

        Assert.assertTrue(tomcat.getConnector().setProperty(
                "maxExtensionSize", Integer.toString(EXT_SIZE_LIMIT)));

        // No file system docBase required
        Context ctx = getProgrammaticRootContext();

        Tomcat.addServlet(ctx, "servlet", new EchoHeaderServlet(ok));
        ctx.addServletMapping("/", "servlet");

        tomcat.start();

        // @formatter:off
        String[] request = new String[] {
                "POST /echo-params.jsp HTTP/1.1" + CRLF +
                    "Host: any" + CRLF +
                    "Transfer-encoding: chunked" + CRLF +
                    SimpleHttpClient.HTTP_HEADER_CONTENT_TYPE_FORM_URL_ENCODING +
                    "Connection: close" + CRLF +
                    CRLF +
                    "3;" + extension + CRLF +
                    "a=0" + CRLF +
                    "4" + CRLF +
                    "&b=1" + CRLF +
                    "0" + CRLF +
                    CRLF
        };
        // @formatter:on

        TrailerClient client =
                new TrailerClient(tomcat.getConnector().getLocalPort());
        client.setRequest(request);

        client.connect();
        client.processRequest();

        if (ok) {
            Assert.assertTrue(client.isResponse200());
        } else {
            Assert.assertTrue(client.isResponse400());
        }
    }


}
