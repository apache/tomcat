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

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import jakarta.servlet.AsyncContext;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.Wrapper;
import org.apache.catalina.connector.Connector;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.connector.ResponseFacade;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.valves.ValveBase;
import org.apache.tomcat.util.compat.JrePlatform;
import org.apache.tomcat.util.http.FastHttpDateFormat;
import org.apache.tomcat.util.http.Method;

public class TestStreamProcessor extends Http2TestBase {

    private static final int INCOMPLETE_READ_BODY_SIZE = 8192;

    private static CountDownLatch incompleteReadLatch = null;

    @Test
    public void testAsyncComplete() throws Exception {
        enableHttp2();

        Tomcat tomcat = getTomcatInstance();

        // Map the async servlet to /simple so we can re-use the HTTP/2 handling
        // logic from the super class.
        Context ctxt = getProgrammaticRootContext();
        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");
        Wrapper w = Tomcat.addServlet(ctxt, "async", new AsyncComplete());
        w.setAsyncSupported(true);
        ctxt.addServletMapping("/async", "async");

        tomcat.start();

        openClientConnection();
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse();

        byte[] frameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);
        buildGetRequest(frameHeader, headersPayload, null, 3, "/async");
        writeFrame(frameHeader, headersPayload);

        readSimpleGetResponse();
        // Flush before startAsync means body is written in two packets so an
        // additional frame needs to be read
        parser.readFrame();

        Assert.assertEquals("3-HeadersStart\n" + "3-Header-[:status]-[200]\n" +
                "3-Header-[content-type]-[text/plain;charset=UTF-8]\n" +
                "3-Header-[date]-[Wed, 11 Nov 2015 19:18:42 GMT]\n" + "3-HeadersEnd\n" + "3-Body-17\n" + "3-Body-8\n" +
                "3-EndOfStream\n", output.getTrace());
    }


    /*
     * RFC 9113, section 8.1.1 states that a response is malformed if the value of the content-length header field is
     * not the sum of the DATA frame payloads. As for HTTP/1.1, data written beyond the content length is discarded.
     */
    @Test
    public void testResponseLongerThanContentLength() throws Exception {
        enableHttp2();

        Tomcat tomcat = getTomcatInstance();

        // Map the servlet to /simple so we can re-use the HTTP/2 handling logic from the super class.
        Context ctxt = getProgrammaticRootContext();
        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");
        Tomcat.addServlet(ctxt, "excess", new ExcessContent());
        ctxt.addServletMapping("/excess", "excess");

        tomcat.start();

        openClientConnection();
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse();

        byte[] frameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);
        buildGetRequest(frameHeader, headersPayload, null, 3, "/excess");
        writeFrame(frameHeader, headersPayload);

        // Headers and then the body, which ends the stream
        parser.readFrame();
        while (!output.getTrace().contains("3-EndOfStream")) {
            parser.readFrame();
        }

        Assert.assertEquals("3-HeadersStart\n" + "3-Header-[:status]-[200]\n" +
                "3-Header-[content-type]-[text/plain]\n" + "3-Header-[content-length]-[5]\n" +
                "3-Header-[date]-[Wed, 11 Nov 2015 19:18:42 GMT]\n" + "3-HeadersEnd\n" + "3-Body-5\n" +
                "3-EndOfStream\n", output.getTrace());
    }


    @Test
    public void testAsyncDispatch() throws Exception {
        enableHttp2();

        Tomcat tomcat = getTomcatInstance();

        // Map the async servlet to /simple so we can re-use the HTTP/2 handling
        // logic from the super class.
        Context ctxt = getProgrammaticRootContext();
        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");
        Wrapper w = Tomcat.addServlet(ctxt, "async", new AsyncDispatch());
        w.setAsyncSupported(true);
        ctxt.addServletMapping("/async", "async");

        tomcat.start();

        openClientConnection();
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse();

        byte[] frameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);
        buildGetRequest(frameHeader, headersPayload, null, 3, "/async");
        writeFrame(frameHeader, headersPayload);

        readSimpleGetResponse();
        Assert.assertEquals(getSimpleResponseTrace(3), output.getTrace());
    }


    @Test
    public void testPrepareHeaders() throws Exception {
        enableHttp2();

        Tomcat tomcat = getTomcatInstance();

        File appDir = new File("test/webapp");
        Context ctxt = tomcat.addWebapp(null, "", appDir.getAbsolutePath());

        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");

        tomcat.start();

        openClientConnection();
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse();

        byte[] frameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);

        List<Header> headers = new ArrayList<>(3);
        headers.add(new Header(":method", Method.GET));
        headers.add(new Header(":scheme", "http"));
        headers.add(new Header(":path", "/index.html"));
        headers.add(new Header(":authority", "localhost:" + getPort()));
        headers.add(new Header("if-modified-since", FastHttpDateFormat.getCurrentDate()));

        buildGetRequest(frameHeader, headersPayload, null, headers, 3);

        writeFrame(frameHeader, headersPayload);

        parser.readFrame();

        StringBuilder expected = new StringBuilder();
        expected.append("3-HeadersStart\n");
        expected.append("3-Header-[:status]-[304]\n");
        // Different line-endings -> different files size -> different weak eTag
        if (JrePlatform.IS_WINDOWS) {
            expected.append("3-Header-[etag]-[W/\"957-1447269522000\"]\n");
        } else {
            expected.append("3-Header-[etag]-[W/\"934-1447269522000\"]\n");
        }
        expected.append("3-Header-[date]-[Wed, 11 Nov 2015 19:18:42 GMT]\n");
        expected.append("3-HeadersEnd\n");
        expected.append("3-EndOfStream\n");

        Assert.assertEquals(expected.toString(), output.getTrace());
    }


    @Test
    public void testPrepareHeadersNoContent() throws Exception {
        enableHttp2();

        Tomcat tomcat = getTomcatInstance();

        File appDir = new File("test/webapp");
        Context ctxt = tomcat.addWebapp(null, "", appDir.getAbsolutePath());

        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");
        Tomcat.addServlet(ctxt, "noContent", new NoContentServlet());
        ctxt.addServletMapping("/noContent", "noContent");


        tomcat.start();

        openClientConnection();
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse();

        byte[] frameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);

        List<Header> headers = new ArrayList<>(3);
        headers.add(new Header(":method", Method.GET));
        headers.add(new Header(":scheme", "http"));
        headers.add(new Header(":path", "/noContent"));
        headers.add(new Header(":authority", "localhost:" + getPort()));

        buildGetRequest(frameHeader, headersPayload, null, headers, 3);

        writeFrame(frameHeader, headersPayload);

        parser.readFrame();

        StringBuilder expected = new StringBuilder();
        expected.append("3-HeadersStart\n");
        expected.append("3-Header-[:status]-[204]\n");
        expected.append("3-Header-[date]-[Wed, 11 Nov 2015 19:18:42 GMT]\n");
        expected.append("3-HeadersEnd\n");
        expected.append("3-EndOfStream\n");

        Assert.assertEquals(expected.toString(), output.getTrace());
    }


    @Test
    public void testValidateRequestMethod() throws Exception {
        enableHttp2();

        Tomcat tomcat = getTomcatInstance();

        File appDir = new File("test/webapp");
        Context ctxt = tomcat.addWebapp(null, "", appDir.getAbsolutePath());

        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");

        tomcat.start();

        openClientConnection();
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse();

        byte[] frameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);

        List<Header> headers = new ArrayList<>(4);
        headers.add(new Header(":method", "not,token"));
        headers.add(new Header(":scheme", "http"));
        headers.add(new Header(":path", "/index.html"));
        headers.add(new Header(":authority", "localhost:" + getPort()));

        buildGetRequest(frameHeader, headersPayload, null, headers, 3);

        writeFrame(frameHeader, headersPayload);

        parser.readFrame();

        StringBuilder expected = new StringBuilder();
        expected.append("3-HeadersStart\n");
        expected.append("3-Header-[:status]-[400]\n");
        expected.append("3-Header-[date]-[Wed, 11 Nov 2015 19:18:42 GMT]\n");
        expected.append("3-HeadersEnd\n");

        Assert.assertEquals(expected.toString(), output.getTrace());
    }


    @Test
    public void testValidateRequestHeaderName() throws Exception {
        enableHttp2();

        Tomcat tomcat = getTomcatInstance();

        File appDir = new File("test/webapp");
        Context ctxt = tomcat.addWebapp(null, "", appDir.getAbsolutePath());

        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");

        tomcat.start();

        openClientConnection();
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse();

        byte[] frameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);

        List<Header> headers = new ArrayList<>(5);
        headers.add(new Header(":method", Method.GET));
        headers.add(new Header(":scheme", "http"));
        headers.add(new Header(":path", "/index.html"));
        headers.add(new Header(":authority", "localhost:" + getPort()));
        headers.add(new Header("not token", "value"));

        buildGetRequest(frameHeader, headersPayload, null, headers, 3);

        writeFrame(frameHeader, headersPayload);

        parser.readFrame();

        StringBuilder expected = new StringBuilder();
        expected.append("3-RST-[1]\n");

        Assert.assertEquals(expected.toString(), output.getTrace());
    }


    @Test
    public void testValidateRequestURI() throws Exception {
        enableHttp2();

        Tomcat tomcat = getTomcatInstance();

        File appDir = new File("test/webapp");
        Context ctxt = tomcat.addWebapp(null, "", appDir.getAbsolutePath());

        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");

        tomcat.start();

        openClientConnection();
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse();

        byte[] frameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);

        List<Header> headers = new ArrayList<>(4);
        headers.add(new Header(":method", Method.GET));
        headers.add(new Header(":scheme", "http"));
        headers.add(new Header(":path", "/index^html"));
        headers.add(new Header(":authority", "localhost:" + getPort()));

        buildGetRequest(frameHeader, headersPayload, null, headers, 3);

        writeFrame(frameHeader, headersPayload);

        parser.readFrame();

        StringBuilder expected = new StringBuilder();
        expected.append("3-HeadersStart\n");
        expected.append("3-Header-[:status]-[400]\n");
        expected.append("3-Header-[date]-[Wed, 11 Nov 2015 19:18:42 GMT]\n");
        expected.append("3-HeadersEnd\n");

        Assert.assertEquals(expected.toString(), output.getTrace());
    }


    @Test
    public void testValidateRequestQueryString() throws Exception {
        enableHttp2();

        Tomcat tomcat = getTomcatInstance();

        File appDir = new File("test/webapp");
        Context ctxt = tomcat.addWebapp(null, "", appDir.getAbsolutePath());

        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");

        tomcat.start();

        openClientConnection();
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse();

        byte[] frameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);

        List<Header> headers = new ArrayList<>(4);
        headers.add(new Header(":method", Method.GET));
        headers.add(new Header(":scheme", "http"));
        headers.add(new Header(":path", "/index.html?foo=[]"));
        headers.add(new Header(":authority", "localhost:" + getPort()));

        buildGetRequest(frameHeader, headersPayload, null, headers, 3);

        writeFrame(frameHeader, headersPayload);

        parser.readFrame();

        StringBuilder expected = new StringBuilder();
        expected.append("3-HeadersStart\n");
        expected.append("3-Header-[:status]-[400]\n");
        expected.append("3-Header-[date]-[Wed, 11 Nov 2015 19:18:42 GMT]\n");
        expected.append("3-HeadersEnd\n");

        Assert.assertEquals(expected.toString(), output.getTrace());
    }


    @Test
    public void testValidateRequestQueryStringRelaxed() throws Exception {
        enableHttp2();

        Tomcat tomcat = getTomcatInstance();

        File appDir = new File("test/webapp");
        Context ctxt = tomcat.addWebapp(null, "", appDir.getAbsolutePath());

        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");

        tomcat.getConnector().setProperty("relaxedQueryChars", "[]");

        tomcat.start();

        openClientConnection();
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse();

        byte[] frameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);

        List<Header> headers = new ArrayList<>(4);
        headers.add(new Header(":method", Method.GET));
        headers.add(new Header(":scheme", "http"));
        headers.add(new Header(":path", "/index.html?foo=[]"));
        headers.add(new Header(":authority", "localhost:" + getPort()));

        buildGetRequest(frameHeader, headersPayload, null, headers, 3);

        writeFrame(frameHeader, headersPayload);

        parser.readFrame();

        StringBuilder expected = new StringBuilder();
        expected.append("3-HeadersStart\n");
        expected.append("3-Header-[:status]-[200]\n");

        // The status code is the most important thing to test
        Assert.assertTrue(output.getTrace().startsWith(expected.toString()));
    }


    private static final class AsyncComplete extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest request, HttpServletResponse response)
                throws ServletException, IOException {

            response.setContentType("text/plain");
            response.setCharacterEncoding("UTF-8");

            PrintWriter pw = response.getWriter();
            pw.print("Enter-");

            final AsyncContext asyncContext = request.startAsync(request, response);
            pw.print("StartAsync-");
            pw.flush();

            asyncContext.start(new Runnable() {

                @Override
                public void run() {
                    try {
                        asyncContext.getResponse().getWriter().print("Complete");
                        asyncContext.complete();
                    } catch (Exception e) {
                        e.printStackTrace();
                    }
                }
            });
        }
    }


    private static final class AsyncDispatch extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest request, HttpServletResponse response)
                throws ServletException, IOException {

            final AsyncContext asyncContext = request.startAsync(request, response);
            asyncContext.start(new Runnable() {

                @Override
                public void run() {
                    try {
                        asyncContext.dispatch("/simple");
                    } catch (Exception e) {
                        e.printStackTrace();
                    }
                }
            });
        }
    }


    @Test
    public void testCompression() throws Exception {
        enableHttp2();

        Tomcat tomcat = getTomcatInstance();

        Context ctxt = getProgrammaticRootContext();
        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");
        Tomcat.addServlet(ctxt, "compression", new CompressionServlet());
        ctxt.addServletMapping("/compression", "compression");

        // Enable compression
        Connector connector = tomcat.getConnector();
        Assert.assertTrue(connector.setProperty("compression", "on"));

        tomcat.start();

        enableHttp2();
        openClientConnection();
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse();


        byte[] frameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);

        List<Header> headers = new ArrayList<>(3);
        headers.add(new Header(":method", Method.GET));
        headers.add(new Header(":scheme", "http"));
        headers.add(new Header(":path", "/compression"));
        headers.add(new Header(":authority", "localhost:" + getPort()));
        headers.add(new Header("accept-encoding", "gzip"));

        buildGetRequest(frameHeader, headersPayload, null, headers, 3);

        writeFrame(frameHeader, headersPayload);

        readSimpleGetResponse();

        Assert.assertEquals("3-HeadersStart\n" + "3-Header-[:status]-[200]\n" + "3-Header-[vary]-[accept-encoding]\n" +
                "3-Header-[content-encoding]-[gzip]\n" + "3-Header-[content-type]-[text/plain;charset=UTF-8]\n" +
                "3-Header-[date]-[Wed, 11 Nov 2015 19:18:42 GMT]\n" + "3-HeadersEnd\n" + "3-Body-97\n" +
                "3-EndOfStream\n", output.getTrace());
    }


    /*
     * A client reset of a stream with a compressed response must not close the connection.
     */
    @Test
    public void testCompressionStreamReset() throws Exception {
        enableHttp2();

        Tomcat tomcat = getTomcatInstance();

        Context ctxt = getProgrammaticRootContext();
        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");
        CompressionResetServlet servlet = new CompressionResetServlet();
        Tomcat.addServlet(ctxt, "compressionReset", servlet);
        ctxt.addServletMapping("/compressionReset", "compressionReset");

        Connector connector = tomcat.getConnector();
        Assert.assertTrue(connector.setProperty("compression", "on"));

        tomcat.start();

        openClientConnection();
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse();

        byte[] frameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);

        List<Header> headers = new ArrayList<>(5);
        headers.add(new Header(":method", Method.GET));
        headers.add(new Header(":scheme", "http"));
        headers.add(new Header(":path", "/compressionReset"));
        headers.add(new Header(":authority", "localhost:" + getPort()));
        headers.add(new Header("accept-encoding", "gzip"));

        buildGetRequest(frameHeader, headersPayload, null, headers, 3);
        writeFrame(frameHeader, headersPayload);

        Assert.assertTrue(servlet.started.await(10, TimeUnit.SECONDS));

        // The ping ack means the reset has been processed
        sendRst(3, Http2Error.CANCEL.getCode());
        sendPing();
        parser.readFrame();
        Assert.assertEquals("0-Ping-Ack-[0,0,0,0,0,0,0,0]\n", output.getTrace());
        output.clearTrace();

        servlet.release.countDown();
        Assert.assertTrue(servlet.done.await(10, TimeUnit.SECONDS));

        // The connection must still work. No RST_STREAM may be sent for stream 3 since the client reset it.
        sendSimpleGetRequest(5);
        int frames = 0;
        while (!output.getTrace().contains("5-EndOfStream") && frames++ < 10) {
            parser.readFrame();
        }
        String trace = output.getTrace();
        Assert.assertEquals(getSimpleResponseTrace(5), trace);
    }


    private static class CompressionResetServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        private final transient CountDownLatch started = new CountDownLatch(1);
        private final transient CountDownLatch release = new CountDownLatch(1);
        private final transient CountDownLatch done = new CountDownLatch(1);

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            try {
                started.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    throw new ServletException(e);
                }
                resp.setContentType("text/plain");
                resp.setCharacterEncoding("UTF-8");
                try {
                    resp.getWriter().print("Compressed response");
                    resp.flushBuffer();
                } catch (IOException ignore) {
                    // Expected as the client has reset the stream
                }
            } finally {
                done.countDown();
            }
        }
    }


    /*
     * A client reset while the compressed response is being finished must not close the connection.
     */
    @Test
    public void testCompressionStreamResetDuringEnd() throws Exception {
        enableHttp2();

        Tomcat tomcat = getTomcatInstance();

        Context ctxt = getProgrammaticRootContext();
        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");
        Tomcat.addServlet(ctxt, "incompressible", new IncompressibleServlet());
        ctxt.addServletMapping("/incompressible", "incompressible");

        Connector connector = tomcat.getConnector();
        Assert.assertTrue(connector.setProperty("compression", "on"));

        tomcat.start();

        // Length of the complete compressed response
        int length = requestIncompressible(Integer.MAX_VALUE, false);

        /*
         * Stop the response at different points near the end so that the reset arrives while the compressed data is
         * being finished.
         */
        for (int remaining = 8000; remaining <= 24000; remaining += 4000) {
            requestIncompressible(length - remaining, true);

            // The connection must still work. No RST_STREAM may be sent for stream 3 since the client reset it.
            sendSimpleGetRequest(5);
            int frames = 0;
            while (!output.getTrace().contains("5-EndOfStream") && !output.getTrace().contains("0-Goaway-") &&
                    frames++ < 10) {
                parser.readFrame();
            }
            String trace = output.getTrace();
            Assert.assertEquals(getSimpleResponseTrace(5), trace);
        }
    }


    /*
     * Requests the incompressible response on a new connection with the given stream window and reads the response
     * until the window is used. Returns the length of the response body received.
     */
    private int requestIncompressible(int window, boolean reset) throws Exception {
        if (s != null) {
            s.close();
        }
        openClientConnection();
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse();
        sendSettings(0, false, new SettingValue(Setting.INITIAL_WINDOW_SIZE.getId(), window));
        sendWindowUpdate(0, Integer.MAX_VALUE - ConnectionSettingsBase.DEFAULT_INITIAL_WINDOW_SIZE);

        byte[] frameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);
        List<Header> headers = new ArrayList<>(5);
        headers.add(new Header(":method", Method.GET));
        headers.add(new Header(":scheme", "http"));
        headers.add(new Header(":path", "/incompressible"));
        headers.add(new Header(":authority", "localhost:" + getPort()));
        headers.add(new Header("accept-encoding", "gzip"));
        buildGetRequest(frameHeader, headersPayload, null, headers, 3);
        writeFrame(frameHeader, headersPayload);

        int received = 0;
        while (received < window && !output.getTrace().contains("3-EndOfStream")) {
            output.clearTrace();
            parser.readFrame();
            String trace = output.getTrace();
            if (trace.startsWith("3-Body-")) {
                received += Integer.parseInt(trace.substring(7, trace.indexOf('\n')));
            }
        }
        if (reset) {
            output.clearTrace();
            sendRst(3, Http2Error.CANCEL.getCode());
        }
        return received;
    }


    private static class IncompressibleServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            byte[] content = new byte[300000];
            new Random(0).nextBytes(content);
            resp.setContentType("text/plain");
            resp.getOutputStream().write(content);
        }
    }


    @Test
    public void testCompressionNoContent() throws Exception {
        doTestCompressionNoBody(204);
    }


    @Test
    public void testCompressionNotModified() throws Exception {
        doTestCompressionNoBody(304);
    }


    private void doTestCompressionNoBody(int status) throws Exception {
        enableHttp2();

        Tomcat tomcat = getTomcatInstance();

        Context ctxt = getProgrammaticRootContext();
        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");
        Tomcat.addServlet(ctxt, "noBody", new NoBodyServlet(status));
        ctxt.addServletMapping("/noBody", "noBody");

        Connector connector = tomcat.getConnector();
        Assert.assertTrue(connector.setProperty("compression", "on"));

        tomcat.start();

        openClientConnection();
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse();

        byte[] frameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);

        List<Header> headers = new ArrayList<>(5);
        headers.add(new Header(":method", Method.GET));
        headers.add(new Header(":scheme", "http"));
        headers.add(new Header(":path", "/noBody"));
        headers.add(new Header(":authority", "localhost:" + getPort()));
        headers.add(new Header("accept-encoding", "gzip"));

        buildGetRequest(frameHeader, headersPayload, null, headers, 3);
        writeFrame(frameHeader, headersPayload);

        int frames = 0;
        while (!output.getTrace().contains("3-EndOfStream") && frames++ < 10) {
            parser.readFrame();
        }
        String trace = output.getTrace();
        Assert.assertTrue(trace, trace.contains("3-Header-[:status]-[" + status + "]"));
        Assert.assertFalse(trace, trace.contains("content-encoding"));
        Assert.assertTrue(trace, trace.contains("3-HeadersEnd\n3-EndOfStream\n"));
        output.clearTrace();

        // The connection must still work
        sendSimpleGetRequest(5);
        frames = 0;
        while (!output.getTrace().contains("5-EndOfStream") && frames++ < 10) {
            parser.readFrame();
        }
        Assert.assertEquals(getSimpleResponseTrace(5), output.getTrace());
    }


    private static class NoBodyServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        private final int status;

        NoBodyServlet(int status) {
            this.status = status;
        }

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            // Compressible content type
            resp.setContentType("text/html");
            resp.setStatus(status);
            resp.flushBuffer();
        }
    }


    private static class CompressionServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            // Generate content type that is compressible
            resp.setContentType("text/plain");
            resp.setCharacterEncoding("UTF-8");

            // Make ir large enough to trigger compression
            int count = 64 * 1024;

            // One bytes per entry
            resp.setContentLengthLong(count);

            OutputStream os = resp.getOutputStream();
            for (int i = 0; i < count; i++) {
                os.write('X');
            }
        }
    }


    @Test
    public void testConnect() throws Exception {
        http2Connect();

        List<Header> headers = new ArrayList<>(4);
        headers.add(new Header(":method", Method.CONNECT));
        headers.add(new Header(":authority", "example.local"));

        byte[] headersFrameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);

        buildGetRequest(headersFrameHeader, headersPayload, null, headers, 3);

        writeFrame(headersFrameHeader, headersPayload);

        parser.readFrame();

        String trace = output.getTrace();
        Assert.assertTrue(trace, trace.contains("3-Header-[:status]-[501]"));
    }


    // RFC 9113, section 5.1: a stream reset by Tomcat must not be reset again when the application writes to it
    @Test
    public void testSingleResetForAppWriteAfterReset() throws Exception {
        enableHttp2();

        Tomcat tomcat = getTomcatInstance();

        // Map the servlet to /simple so we can re-use the HTTP/2 handling logic from the super class.
        Context ctxt = getProgrammaticRootContext();
        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");
        WriteAfterReset servlet = new WriteAfterReset();
        Tomcat.addServlet(ctxt, "writeAfterReset", servlet);
        ctxt.addServletMapping("/writeAfterReset", "writeAfterReset");

        tomcat.start();

        openClientConnection();
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse();

        byte[] headersFrameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);
        byte[] dataFrameHeader = new byte[9];
        // More data than the content-length header field states
        ByteBuffer dataPayload = ByteBuffer.allocate(5);
        buildPostRequest(headersFrameHeader, headersPayload, false, null, 3, "/writeAfterReset", dataFrameHeader,
                dataPayload, null, false, 3);
        writeFrame(headersFrameHeader, headersPayload);
        // Wait until the application is running so it will write after the stream has been reset
        Assert.assertTrue(servlet.awaitStarted());
        writeFrame(dataFrameHeader, dataPayload);

        while (!output.getTrace().contains("3-RST-[" + Http2Error.PROTOCOL_ERROR.getCode() + "]")) {
            parser.readFrame();
        }
        output.clearTrace();

        // Let the application write to the reset stream and wait for it to finish
        servlet.release();
        Assert.assertTrue(servlet.awaitFinished());
        // The reset (if any) is sent as soon as the application returns control to Tomcat
        Thread.sleep(500);

        sendPing(0, false, new byte[] { 1, 2, 3, 4, 5, 6, 7, 8 });
        while (!output.getTrace().contains("0-Ping-Ack-[1,2,3,4,5,6,7,8]")) {
            parser.readFrame();
        }

        Assert.assertFalse(output.getTrace(), output.getTrace().contains("3-RST-"));
    }


    @Test
    public void testEarlyHints() throws Exception {
        enableHttp2();

        Tomcat tomcat = getTomcatInstance();

        Context ctxt = getProgrammaticRootContext();
        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");
        Tomcat.addServlet(ctxt, "ehs", new EarlyHintsServlet());
        ctxt.addServletMapping("/ehs", "ehs");
        tomcat.start();

        openClientConnection();
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse();

        // Disable overhead protection for window update as it breaks some tests
        http2Protocol.setOverheadWindowUpdateThreshold(0);

        byte[] headersFrameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);

        buildGetRequest(headersFrameHeader, headersPayload, null, 3, "/ehs");

        // Write the headers
        writeFrame(headersFrameHeader, headersPayload);

        parser.readFrame();

        Assert.assertEquals("3-HeadersStart\n" + "3-Header-[:status]-[103]\n" +
                "3-Header-[link]-[</style.css>; rel=preload; as=style]\n" + "3-HeadersEnd\n", output.getTrace());
        output.clearTrace();

        parser.readFrame();
        parser.readFrame();

        Assert.assertEquals("3-HeadersStart\n" + "3-Header-[:status]-[200]\n" +
                "3-Header-[link]-[</style.css>; rel=preload; as=style]\n" +
                "3-Header-[content-type]-[text/plain;charset=UTF-8]\n" +
                "3-Header-[content-length]-[2]\n" +
                "3-Header-[date]-[" + DEFAULT_DATE + "]\n" + "3-HeadersEnd\n" + "3-Body-2\n" + "3-EndOfStream\n",
                output.getTrace());
    }


    private static class EarlyHintsServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            resp.addHeader("Link", "</style.css>; rel=preload; as=style");

            ((ResponseFacade) resp).sendEarlyHints();

            resp.setCharacterEncoding(StandardCharsets.UTF_8);
            resp.setContentType("text/plain");

            resp.getWriter().write("OK");
        }
    }


    @Test
    public void testServerHeaderDefault() throws Exception {
        enableHttp2();

        Tomcat tomcat = getTomcatInstance();

        Context ctxt = getProgrammaticRootContext();
        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");
        Tomcat.addServlet(ctxt, "server", new ServerHeaderServlet());
        ctxt.addServletMapping("/server", "server");
        tomcat.start();

        openClientConnection();
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse();

        // Disable overhead protection for window update as it breaks some tests
        http2Protocol.setOverheadWindowUpdateThreshold(0);

        byte[] headersFrameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);

        buildGetRequest(headersFrameHeader, headersPayload, null, 3, "/server");

        // Write the headers
        writeFrame(headersFrameHeader, headersPayload);

        parser.readFrame();
        parser.readFrame();

        Assert.assertEquals("3-HeadersStart\n" + "3-Header-[:status]-[200]\n" +
                "3-Header-[server]-[TestServerApp]\n" +
                "3-Header-[content-type]-[text/plain;charset=UTF-8]\n" +
                "3-Header-[content-length]-[2]\n" +
                "3-Header-[date]-[" + DEFAULT_DATE + "]\n" + "3-HeadersEnd\n" + "3-Body-2\n" + "3-EndOfStream\n",
                output.getTrace());
    }


    @Test
    public void testServerHeaderRemove() throws Exception {
        enableHttp2();

        Tomcat tomcat = getTomcatInstance();

        tomcat.getConnector().setProperty("serverRemoveAppProvidedValues", "true");

        Context ctxt = getProgrammaticRootContext();
        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");
        Tomcat.addServlet(ctxt, "server", new ServerHeaderServlet());
        ctxt.addServletMapping("/server", "server");
        tomcat.start();

        openClientConnection();
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse();

        // Disable overhead protection for window update as it breaks some tests
        http2Protocol.setOverheadWindowUpdateThreshold(0);

        byte[] headersFrameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);

        buildGetRequest(headersFrameHeader, headersPayload, null, 3, "/server");

        // Write the headers
        writeFrame(headersFrameHeader, headersPayload);

        parser.readFrame();
        parser.readFrame();

        Assert.assertEquals("3-HeadersStart\n" + "3-Header-[:status]-[200]\n" +
                "3-Header-[content-type]-[text/plain;charset=UTF-8]\n" +
                "3-Header-[content-length]-[2]\n" +
                "3-Header-[date]-[" + DEFAULT_DATE + "]\n" + "3-HeadersEnd\n" + "3-Body-2\n" + "3-EndOfStream\n",
                output.getTrace());
    }


    @Test
    public void testServerHeaderForce() throws Exception {
        enableHttp2();

        Tomcat tomcat = getTomcatInstance();

        Context ctxt = getProgrammaticRootContext();
        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");
        Tomcat.addServlet(ctxt, "server", new ServerHeaderServlet());
        ctxt.addServletMapping("/server", "server");
        tomcat.start();

        openClientConnection();
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse();

        /*
         * This adds the server header to every response. Set this after the initial response has been validated to
         * avoid having to update the validation code to account for the additional server header.
         */
        tomcat.getConnector().setProperty("server", "TestServerForce");

        // Disable overhead protection for window update as it breaks some tests
        http2Protocol.setOverheadWindowUpdateThreshold(0);

        byte[] headersFrameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);

        buildGetRequest(headersFrameHeader, headersPayload, null, 3, "/server");

        // Write the headers
        writeFrame(headersFrameHeader, headersPayload);

        parser.readFrame();
        parser.readFrame();

        Assert.assertEquals("3-HeadersStart\n" + "3-Header-[:status]-[200]\n" +
                "3-Header-[server]-[TestServerForce]\n" +
                "3-Header-[content-type]-[text/plain;charset=UTF-8]\n" +
                "3-Header-[content-length]-[2]\n" +
                "3-Header-[date]-[" + DEFAULT_DATE + "]\n" + "3-HeadersEnd\n" + "3-Body-2\n" + "3-EndOfStream\n",
                output.getTrace());
    }


    private static class ServerHeaderServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            resp.addHeader("server", "TestServerApp");

            resp.setCharacterEncoding(StandardCharsets.UTF_8);
            resp.setContentType("text/plain");

            resp.getWriter().write("OK");
        }
    }


    /*
     * Connection window leak.
     * <p>
     * https://bz.apache.org/bugzilla/show_bug.cgi?id=70247
     * <p>
     * The client sends the complete request body. The application does not read it.
     */
    @Test
    public void testWindowLeakWithUnreadRequestBody() throws Exception {
        incompleteReadLatch = null;

        enableHttp2(200, false, 10000, 10000, 2000, 5000, 5000);

        Tomcat tomcat = getTomcatInstance();

        Context ctxt = getProgrammaticRootContext();
        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");
        Tomcat.addServlet(ctxt, "reject", new RejectServlet());
        ctxt.addServletMapping("/reject", "reject");

        tomcat.start();

        openClientConnection();
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse();

        byte[] headersFrameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);
        byte[] dataFrameHeader = new byte[9];
        ByteBuffer dataPayload = ByteBuffer.allocate(INCOMPLETE_READ_BODY_SIZE);

        buildPostRequest(headersFrameHeader, headersPayload, false, null, -1, "/reject", dataFrameHeader,
                dataPayload, null, false, 3);

        writeFrame(headersFrameHeader, headersPayload);
        writeFrame(dataFrameHeader, dataPayload);

        // Response headers
        parser.readFrame();
        // Empty response body with end of stream
        parser.readFrame();
        // connection window update
        parser.readFrame();

        Assert.assertEquals("3-HeadersStart\n" + "3-Header-[:status]-[403]\n" + "3-Header-[content-length]-[0]\n" +
                "3-Header-[date]-[" + DEFAULT_DATE + "]\n" + "3-HeadersEnd\n" + "3-Body-0\n" + "3-EndOfStream\n" +
                "0-WindowSize-[" + INCOMPLETE_READ_BODY_SIZE + "]\n", output.getTrace());
    }


    /*
     * Connection window leak.
     * <p>
     * https://bz.apache.org/bugzilla/show_bug.cgi?id=70247
     * <p>
     * The client resets the stream after the response has been written but before the container completes the request.
     * The request body that the application did not read must still be returned to the connection window.
     */
    @Test
    public void testResetAfterResponseCommitted() throws Exception {
        incompleteReadLatch = new CountDownLatch(1);

        enableHttp2(200, false, 10000, 10000, 2000, 5000, 5000);

        Tomcat tomcat = getTomcatInstance();

        Context ctxt = getProgrammaticRootContext();
        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");
        Tomcat.addServlet(ctxt, "reject", new RejectServlet());
        ctxt.addServletMapping("/reject", "reject");

        tomcat.start();

        openClientConnection();
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse();

        // No end of stream. The client keeps the stream open and then cancels it.
        byte[] headersFrameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);
        byte[] dataFrameHeader = new byte[9];
        ByteBuffer dataPayload = ByteBuffer.allocate(INCOMPLETE_READ_BODY_SIZE);

        buildPostRequest(headersFrameHeader, headersPayload, false, null, -1, "/reject", dataFrameHeader,
                dataPayload, null, false, 3);
        // Clear the end of stream flag set by buildPostRequest()
        dataFrameHeader[4] = 0x00;

        writeFrame(headersFrameHeader, headersPayload);
        writeFrame(dataFrameHeader, dataPayload);

        // The servlet commits the response and then waits
        // Response headers
        parser.readFrame();
        Assert.assertTrue(output.getTrace(), output.getTrace().contains("3-Header-[:status]-[403]\n"));
        output.clearTrace();

        // Cancel the stream. The ping confirms the connection thread processed the reset before the request
        // processing thread continues.
        sendRst(3, Http2Error.CANCEL.getCode());
        sendPing();
        parser.readFrame();
        Assert.assertEquals("0-Ping-Ack-[0,0,0,0,0,0,0,0]\n", output.getTrace());
        output.clearTrace();

        // Let the request processing thread complete the request
        incompleteReadLatch.countDown();

        // The stream is reset, thus only the connection window update remains
        parser.readFrame();
        Assert.assertEquals("0-WindowSize-[" + INCOMPLETE_READ_BODY_SIZE + "]\n", output.getTrace());
    }


    private static class RejectServlet extends SimpleServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            // The request body has to be buffered by the container before the request completes
            waitForRequestBody(req);

            // Reject the request without reading the request body
            resp.setStatus(HttpServletResponse.SC_FORBIDDEN);

            CountDownLatch latch = incompleteReadLatch;
            if (latch != null) {
                // Commit the response and then wait for the client to reset the stream
                resp.flushBuffer();
                try {
                    Assert.assertTrue(latch.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    throw new IOException(e);
                }
            }
        }


        /*
         * available() returns a positive value once the complete DATA frame has been buffered. The parser processes
         * the end of stream flag of that frame before it makes the payload available.
         */
        private void waitForRequestBody(HttpServletRequest req) throws IOException {
            long count = 0;
            while (req.getInputStream().available() == 0) {
                // Allow 10s (far more than necessary)
                if (count > 200) {
                    throw new IOException("Request body did not arrive");
                }
                try {
                    Thread.sleep(50);
                } catch (InterruptedException e) {
                    throw new IOException(e);
                }
                count++;
            }
        }
    }

    private static final class ExcessContent extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
            response.setContentType("text/plain");
            response.setContentLength(5);
            // More than the content length
            response.getOutputStream().write("0123456789".getBytes(StandardCharsets.ISO_8859_1));
        }
    }

    private static final class WriteAfterReset extends HttpServlet {

        private static final long serialVersionUID = 1L;

        private final transient CountDownLatch started = new CountDownLatch(1);
        private final transient CountDownLatch release = new CountDownLatch(1);
        private final transient CountDownLatch finished = new CountDownLatch(1);

        boolean awaitStarted() throws InterruptedException {
            return started.await(10, TimeUnit.SECONDS);
        }

        void release() {
            release.countDown();
        }

        boolean awaitFinished() throws InterruptedException {
            return finished.await(10, TimeUnit.SECONDS);
        }

        @Override
        protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
            started.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
                response.setContentType("text/plain");
                response.getOutputStream().write("response".getBytes(StandardCharsets.ISO_8859_1));
                response.flushBuffer();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                finished.countDown();
            }
        }
    }


    /*
     * The client must be able to see that the response is incomplete.
     */
    @Test
    public void testFailureAfterCommit() throws Exception {
        enableHttp2();

        Tomcat tomcat = getTomcatInstance();

        Context ctxt = getProgrammaticRootContext();
        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");
        Tomcat.addServlet(ctxt, "failure", new FailureAfterCommitServlet());
        ctxt.addServletMapping("/failure", "failure");

        tomcat.start();

        openClientConnection();
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse();

        byte[] frameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);
        buildGetRequest(frameHeader, headersPayload, null, 3, "/failure");
        writeFrame(frameHeader, headersPayload);

        while (!output.getTrace().contains("3-RST-") && !output.getTrace().contains("3-EndOfStream")) {
            parser.readFrame();
        }

        Assert.assertEquals("3-HeadersStart\n" + "3-Header-[:status]-[200]\n" +
                "3-Header-[content-type]-[text/plain;charset=UTF-8]\n" +
                "3-Header-[date]-[Wed, 11 Nov 2015 19:18:42 GMT]\n" + "3-HeadersEnd\n" + "3-Body-5\n" +
                "3-RST-[" + Http2Error.INTERNAL_ERROR.getCode() + "]\n", output.getTrace());
    }


    /*
     * A failure that is not handled by the error handling in the container pipeline, such as an exception thrown by
     * a Valve configured on the Engine, must also allow the client to see that the response is incomplete.
     */
    @Test
    public void testValveFailureAfterCommit() throws Exception {
        doTestValveFailureAfterCommit(false);
    }


    @Test
    public void testValveIOExceptionAfterCommit() throws Exception {
        doTestValveFailureAfterCommit(true);
    }


    private void doTestValveFailureAfterCommit(boolean ioe) throws Exception {
        doTestValveFailure(true, ioe);

        Assert.assertEquals("3-HeadersStart\n" + "3-Header-[:status]-[200]\n" +
                "3-Header-[content-type]-[text/plain;charset=UTF-8]\n" +
                "3-Header-[date]-[Wed, 11 Nov 2015 19:18:42 GMT]\n" + "3-HeadersEnd\n" + "3-Body-5\n" +
                "3-RST-[" + Http2Error.INTERNAL_ERROR.getCode() + "]\n", output.getTrace());
    }


    /*
     * If the response has not been committed, the client is sent a complete error response.
     */
    @Test
    public void testValveFailureBeforeCommit() throws Exception {
        doTestValveFailure(false, false);

        Assert.assertEquals("3-HeadersStart\n" + "3-Header-[:status]-[500]\n" +
                "3-Header-[date]-[Wed, 11 Nov 2015 19:18:42 GMT]\n" + "3-HeadersEnd\n" + "3-Body-0\n" +
                "3-EndOfStream\n", output.getTrace());
    }


    /*
     * As testFailureAfterCommit() but with a compressed response. Abandoning the response must not write the end of
     * the compressed data and must not prevent the stream from being reset.
     */
    @Test
    public void testFailureAfterCommitWithCompression() throws Exception {
        enableHttp2();

        Tomcat tomcat = getTomcatInstance();

        Context ctxt = getProgrammaticRootContext();
        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");
        Tomcat.addServlet(ctxt, "failure", new FailureAfterCommitServlet());
        ctxt.addServletMapping("/failure", "failure");

        Connector connector = tomcat.getConnector();
        Assert.assertTrue(connector.setProperty("compression", "on"));

        tomcat.start();

        openClientConnection();
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse();

        byte[] frameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);

        List<Header> headers = new ArrayList<>(5);
        headers.add(new Header(":method", Method.GET));
        headers.add(new Header(":scheme", "http"));
        headers.add(new Header(":path", "/failure"));
        headers.add(new Header(":authority", "localhost:" + getPort()));
        headers.add(new Header("accept-encoding", "gzip"));

        buildGetRequest(frameHeader, headersPayload, null, headers, 3);
        writeFrame(frameHeader, headersPayload);

        while (!output.getTrace().contains("3-RST-") && !output.getTrace().contains("3-EndOfStream")) {
            parser.readFrame();
        }

        String trace = output.getTrace();
        Assert.assertTrue(trace, trace.contains("3-Header-[content-encoding]-[gzip]\n"));
        Assert.assertTrue(trace, trace.endsWith("3-RST-[" + Http2Error.INTERNAL_ERROR.getCode() + "]\n"));
        // The headers, the data that was flushed and the reset. Nothing is written when the response is abandoned.
        Assert.assertEquals(trace, 1, trace.split("3-Body-").length - 1);
    }


    /*
     * A failure during an asynchronous dispatch, after part of a compressed response has been written, must reset the
     * stream.
     */
    @Test
    public void testAsyncDispatchFailureAfterCommitWithCompression() throws Exception {
        enableHttp2();

        Tomcat tomcat = getTomcatInstance();

        Context ctxt = getProgrammaticRootContext();
        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");
        Wrapper w = Tomcat.addServlet(ctxt, "asyncFailure", new AsyncDispatchFailureServlet());
        w.setAsyncSupported(true);
        ctxt.addServletMapping("/asyncFailure", "asyncFailure");

        tomcat.getEngine().getPipeline().addValve(new AsyncDispatchFailureValve());

        Connector connector = tomcat.getConnector();
        Assert.assertTrue(connector.setProperty("compression", "on"));

        tomcat.start();

        openClientConnection();
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse();

        byte[] frameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);

        List<Header> headers = new ArrayList<>(5);
        headers.add(new Header(":method", Method.GET));
        headers.add(new Header(":scheme", "http"));
        headers.add(new Header(":path", "/asyncFailure"));
        headers.add(new Header(":authority", "localhost:" + getPort()));
        headers.add(new Header("accept-encoding", "gzip"));

        buildGetRequest(frameHeader, headersPayload, null, headers, 3);
        writeFrame(frameHeader, headersPayload);

        while (!output.getTrace().contains("3-RST-") && !output.getTrace().contains("3-EndOfStream")) {
            parser.readFrame();
        }

        String trace = output.getTrace();
        Assert.assertTrue(trace, trace.contains("3-Header-[content-encoding]-[gzip]\n"));
        Assert.assertTrue(trace, trace.endsWith("3-RST-[" + Http2Error.INTERNAL_ERROR.getCode() + "]\n"));
    }


    private static class AsyncDispatchFailureServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            AsyncContext ac = req.startAsync();
            resp.setContentType("text/plain");
            resp.setCharacterEncoding("UTF-8");
            resp.getWriter().print("hello");
            resp.flushBuffer();
            req.setAttribute(AsyncDispatchFailureValve.FAIL, Boolean.TRUE);
            ac.dispatch();
        }
    }


    private static class AsyncDispatchFailureValve extends ValveBase {

        private static final String FAIL = "org.apache.coyote.http2.TestStreamProcessor.FAIL";

        AsyncDispatchFailureValve() {
            super(true);
        }

        @Override
        public void invoke(Request request, Response response) throws IOException, ServletException {
            if (request.getAttribute(FAIL) != null) {
                throw new ServletException("Simulated failure");
            }
            getNext().invoke(request, response);
        }
    }


    private void doTestValveFailure(boolean commit, boolean ioe) throws Exception {
        enableHttp2();

        Tomcat tomcat = getTomcatInstance();

        Context ctxt = getProgrammaticRootContext();
        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");

        tomcat.getEngine().getPipeline().addValve(new FailureValve(commit, ioe));

        tomcat.start();

        openClientConnection();
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse();

        byte[] frameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);
        buildGetRequest(frameHeader, headersPayload, null, 3, "/failure");
        writeFrame(frameHeader, headersPayload);

        while (!output.getTrace().contains("3-RST-") && !output.getTrace().contains("3-EndOfStream")) {
            parser.readFrame();
        }
    }


    private static class FailureValve extends ValveBase {

        private final boolean commit;
        private final boolean ioe;

        FailureValve(boolean commit, boolean ioe) {
            this.commit = commit;
            this.ioe = ioe;
        }

        @Override
        public void invoke(Request request, Response response) throws IOException, ServletException {
            if (!"/failure".equals(request.getRequestURI())) {
                getNext().invoke(request, response);
                return;
            }
            if (commit) {
                response.setContentType("text/plain");
                response.setCharacterEncoding("UTF-8");
                response.getWriter().print("hello");
                response.flushBuffer();
            }
            if (ioe) {
                throw new IOException("Simulated failure");
            }
            throw new ServletException("Simulated failure");
        }
    }


    private static class FailureAfterCommitServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            resp.setContentType("text/plain");
            resp.setCharacterEncoding("UTF-8");
            resp.getWriter().print("hello");
            resp.flushBuffer();
            throw new IOException();
        }
    }
}
