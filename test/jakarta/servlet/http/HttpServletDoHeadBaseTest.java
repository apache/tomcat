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
package jakarta.servlet.http;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import jakarta.servlet.ServletException;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runners.Parameterized.Parameter;

import org.apache.catalina.Wrapper;
import org.apache.catalina.connector.OutputBuffer;
import org.apache.catalina.connector.Response;
import org.apache.catalina.connector.ResponseFacade;
import org.apache.catalina.core.StandardContext;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatLifecycle;
import org.apache.catalina.startup.TomcatScope;
import org.apache.coyote.http2.Http2TestBase;
import org.apache.tomcat.util.buf.ByteChunk;
import org.apache.tomcat.util.collections.CaseInsensitiveKeyMap;
import org.apache.tomcat.util.http.Method;

/*
 * The behaviour of the servlet is controlled by request parameters so the server configuration is the same for every
 * test. This allows the tests to share a Tomcat instance rather than each starting their own.
 */
@TomcatLifecycle(TomcatScope.PER_CLASS)
public class HttpServletDoHeadBaseTest extends Http2TestBase {

    // Tomcat has a minimum output buffer size of 8 * 1024.
    // (8 * 1024) /16 = 512

    private static final String VALID = "** valid data **";
    private static final String INVALID = "* invalid data *";

    protected static final Integer BUFFERS[] =
            new Integer[] { Integer.valueOf(16), Integer.valueOf(8 * 1024), Integer.valueOf(16 * 1024) };

    protected static final Integer COUNTS[] =
            new Integer[] { Integer.valueOf(0), Integer.valueOf(1), Integer.valueOf(511), Integer.valueOf(512),
                    Integer.valueOf(513), Integer.valueOf(1023), Integer.valueOf(1024), Integer.valueOf(1025) };

    @Parameter(1)
    public boolean useLegacy;
    @Parameter(2)
    public int bufferSize;
    @Parameter(3)
    public boolean useWriter;
    @Parameter(4)
    public int invalidWriteCount;
    @Parameter(5)
    public ResetType resetType;
    @Parameter(6)
    public int validWriteCount;
    @Parameter(7)
    public boolean explicitFlush;


    /**
     * Generates the test parameters.
     *
     * @param invalidCounts The invalid write counts to test
     * @param validCounts   The valid write counts to test
     * @param bufferSize    The response buffer size to test
     *
     * @return The parameters for every combination of those counts and the other parameters
     */
    protected static Collection<Object[]> parameters(Integer[] invalidCounts, Integer[] validCounts, int bufferSize) {
        List<Object[]> parameterSets = new ArrayList<>();
        for (Object[] base : data()) {
            for (Integer buf : BUFFERS) {
                if (buf.intValue() != bufferSize) {
                    continue;
                }
                for (Boolean l : booleans) {
                    for (Boolean w : booleans) {
                        for (Integer invalid : invalidCounts) {
                            for (ResetType rt : ResetType.values()) {
                                for (Integer valid : validCounts) {
                                    for (Boolean f : booleans) {
                                        parameterSets.add(new Object[] { base[0], l, buf, w, invalid, rt, valid, f });
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        return parameterSets;
    }


    @Test
    public void testDoHead() throws Exception {
        Map<String,List<String>> getHeaders = new CaseInsensitiveKeyMap<>();
        String path = "http://localhost:" + getPort() + getTestPath();
        ByteChunk out = new ByteChunk();

        int rc = getUrl(path, out, getHeaders);
        Assert.assertEquals(HttpServletResponse.SC_OK, rc);
        out.recycle();

        Map<String,List<String>> headHeaders = new CaseInsensitiveKeyMap<>();
        rc = headUrl(path, out, headHeaders);
        Assert.assertEquals(HttpServletResponse.SC_OK, rc);

        // Date header is likely to be different so just remove it from both GET and HEAD.
        getHeaders.remove("date");
        headHeaders.remove("date");
        /*
         * There are some headers that are optional for HEAD. See RFC 9110, section 9.3.2. If present, they must be the
         * same for both GET and HEAD. If not present in HEAD, remove them from GET.
         */
        for (String header : TesterConstants.OPTIONAL_HEADERS_WITH_HEAD) {
            if (!headHeaders.containsKey(header)) {
                getHeaders.remove(header);
            }
        }

        Assert.assertEquals("GET " + getHeaders + " HEAD " + headHeaders, getHeaders.size(), headHeaders.size());
        for (Map.Entry<String,List<String>> getHeader : getHeaders.entrySet()) {
            String headerName = getHeader.getKey();
            Assert.assertTrue(headerName, headHeaders.containsKey(headerName));
            List<String> getValues = getHeader.getValue();
            List<String> headValues = headHeaders.get(headerName);
            Assert.assertEquals(headerName + ": GET " + getValues + " HEAD " + headValues, getValues.size(),
                    headValues.size());
            for (String value : getValues) {
                Assert.assertTrue(headerName + ": GET " + getValues + " HEAD " + headValues, headValues.contains(value));
            }
        }
    }


    @Test
    public void testDoHeadHttp2() throws Exception {
        StringBuilder debug = new StringBuilder();
        try {
            http2Connect();

            // Get request
            byte[] frameHeaderGet = new byte[9];
            ByteBuffer headersPayloadGet = ByteBuffer.allocate(512);
            buildGetRequest(frameHeaderGet, headersPayloadGet, null, 3, getTestPath());
            writeFrame(frameHeaderGet, headersPayloadGet);

            // Want the headers frame for stream 3
            parser.readFrame();
            while (!output.getTrace().startsWith("3-HeadersStart\n")) {
                debug.append(output.getTrace());
                output.clearTrace();
                parser.readFrame();
            }
            String traceGet = output.getTrace();
            debug.append(output.getTrace());
            output.clearTrace();

            // Head request
            byte[] frameHeaderHead = new byte[9];
            ByteBuffer headersPayloadHead = ByteBuffer.allocate(512);
            buildHeadRequest(frameHeaderHead, headersPayloadHead, 5, getTestPath());
            writeFrame(frameHeaderHead, headersPayloadHead);

            // Want the headers frame for stream 5
            parser.readFrame();
            while (!output.getTrace().startsWith("5-HeadersStart\n")) {
                debug.append(output.getTrace());
                output.clearTrace();
                parser.readFrame();
            }
            String traceHead = output.getTrace();
            debug.append(output.getTrace());

            String[] getHeaders = traceGet.split("\n");
            String[] headHeaders = traceHead.split("\n");

            int i = 0;
            int j = 0;
            for (; i < getHeaders.length; i++) {
                /*
                 * There are some headers that are optional for HEAD. See RFC 9110, section 9.3.2. If present, they must
                 * be the same for both GET and HEAD. If not present in HEAD, ignore them in GET.
                 */
                boolean skip = false;
                for (String optional : TesterConstants.OPTIONAL_HEADERS_WITH_HEAD) {
                    if (getHeaders[i].contains(optional)) {
                        if (!headHeaders[i].contains(optional)) {
                            // Skip it
                            skip = true;
                        }
                        // Found it. Don't need to check the remaining headers
                        break;
                    }
                }
                if (skip) {
                    continue;
                }

                // Remaining headers should be the same, ignoring the first character which is the steam ID
                Assert.assertEquals(getHeaders[i] + "\n" + traceGet + traceHead, '3', getHeaders[i].charAt(0));
                Assert.assertEquals(headHeaders[j] + "\n" + traceGet + traceHead, '5', headHeaders[j].charAt(0));
                Assert.assertEquals(traceGet + traceHead, getHeaders[i].substring(1), headHeaders[j].substring(1));
                j++;
            }

            // Stream 5 should have one more trace entry
            Assert.assertEquals("5-EndOfStream", headHeaders[j]);
        } catch (Exception t) {
            System.out.println(debug.toString());
            throw t;
        }
    }


    /**
     * @return The path, including the query string that configures the servlet, for the current test
     */
    protected String getTestPath() {
        return (useLegacy ? "/legacy" : "/test") + "?bufferSize=" + bufferSize + "&useWriter=" + useWriter +
                "&invalidWriteCount=" + invalidWriteCount + "&resetType=" + resetType + "&validWriteCount=" +
                validWriteCount + "&explicitFlush=" + explicitFlush;
    }


    @Override
    @SuppressWarnings("removal")
    protected void configureWebApplication() {
        /*
         * The HTTP/1.1 tests re-use a keep-alive connection. By default Tomcat adds a "Connection: close" header to the
         * 100th response on a connection which would make the GET and HEAD responses differ.
         */
        Assert.assertTrue(getTomcatInstance().getConnector().setProperty("maxKeepAliveRequests", "-1"));

        // No file system docBase required
        StandardContext ctxt = (StandardContext) getProgrammaticRootContext();

        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");

        Tomcat.addServlet(ctxt, "HeadTestServlet", new HeadTestServlet());
        ctxt.addServletMapping("/test", "HeadTestServlet");

        Wrapper w = Tomcat.addServlet(ctxt, "HeadTestServletLegacy", new HeadTestServlet());
        w.addInitParameter(HttpServlet.LEGACY_DO_HEAD, "true");
        ctxt.addServletMapping("/legacy", "HeadTestServletLegacy");
    }


    private static class HeadTestServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @SuppressWarnings("removal")
        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {

            int bufferSize = Integer.parseInt(req.getParameter("bufferSize"));
            boolean useWriter = Boolean.parseBoolean(req.getParameter("useWriter"));
            int invalidWriteCount = Integer.parseInt(req.getParameter("invalidWriteCount"));
            ResetType resetType = ResetType.valueOf(req.getParameter("resetType"));
            int validWriteCount = Integer.parseInt(req.getParameter("validWriteCount"));
            boolean explicitFlush = Boolean.parseBoolean(req.getParameter("explicitFlush"));

            /*
             * The response, and its buffer, is pooled and shared with other requests. setBufferSize() only ever grows
             * the buffer and the buffer is only discarded once it is very large. A request that grows the buffer and
             * then commits before it can restore it (resetting the response throws an IllegalStateException if it is
             * committed) would otherwise leave an oversized buffer for the next request. Start every request with the
             * buffer a new Tomcat instance would have so that every test behaves as it would on its own instance.
             */
            setPooledBuffer(resp, OutputBuffer.DEFAULT_BUFFER_SIZE, true);

            int originalBufferSize = resp.getBufferSize();
            int adjustedBufferSize = bufferSize;
            boolean resetBufferSize = false;

            if (Boolean.parseBoolean(getServletConfig().getInitParameter(LEGACY_DO_HEAD)) &&
                    Method.HEAD.equals(req.getMethod()) && useWriter && resetType != ResetType.NONE) {
                /*
                 * Using legacy HEAD handling with a Writer.
                 *
                 * HttpServlet wraps the response. The test is sensitive to buffer sizes. For the tests to pass the
                 * number of characters that can be written before the response is committed needs to be the same.
                 *
                 * Internally, the Tomcat response buffer defaults to 8192 bytes. When a Writer is used, an additional
                 * 8192 byte buffer is used for char->byte.
                 *
                 * The char->byte buffer used by HttpServlet processing HEAD requests in legacy mode is created as a 512
                 * byte buffer.
                 *
                 * If the response isn't reset, none of this matters as it is just the size of the response buffer and
                 * the size of the response that determines if chunked encoding is used. However, if the response is
                 * reset then things get interesting as the amount of response data that can be written before
                 * committing the response is the combination of the char->byte buffer and the response buffer. The size
                 * of the response buffer needs to be adjusted so that both GET and HEAD can write the same amount of
                 * data before committing the response. To make matters worse, to obtain the correct behaviour the
                 * response buffer size needs to be reset back to 8192 after the reset.
                 *
                 * This is why the legacy mode is problematic and the new approach of the container handling HEAD is
                 * better.
                 */

                // Response buffer is always no smaller than originalBufferSize
                if (adjustedBufferSize < originalBufferSize) {
                    adjustedBufferSize = originalBufferSize;
                }

                // Adjust for smaller initial char -> byte buffer
                adjustedBufferSize = adjustedBufferSize + originalBufferSize - 512;

                resetBufferSize = true;
            }

            resp.setBufferSize(adjustedBufferSize);

            resp.setContentType("text/plain");
            resp.setCharacterEncoding("UTF-8");

            PrintWriter pw = null;
            OutputStream os = null;
            // Do this rather than repeated calls to getWriter() /
            // getOutputStream() to ensure that HEAD handling doesn't rely on
            // replacing the OutputStream / PrintWriter (an earlier
            // implementation did rely on this)
            if (useWriter) {
                pw = resp.getWriter();
            } else {
                os = resp.getOutputStream();
            }

            for (int i = 0; i < invalidWriteCount; i++) {
                write(INVALID, pw, os);
            }

            try {
                switch (resetType) {
                    case NONE: {
                        break;
                    }
                    case BUFFER: {
                        resp.resetBuffer();
                        if (resetBufferSize) {
                            resetResponseBuffer(resp, originalBufferSize, bufferSize);
                        }
                        break;
                    }
                    case FULL: {
                        resp.reset();
                        if (resetBufferSize) {
                            resetResponseBuffer(resp, originalBufferSize, bufferSize);
                        }
                        break;
                    }
                }
            } catch (IllegalStateException ise) {
                write("\nIllegalStateException\n", pw, os);
            }

            for (int i = 0; i < validWriteCount; i++) {
                write(VALID, pw, os);
            }

            if (explicitFlush) {
                resp.flushBuffer();
            }
        }

        private void write(String msg, PrintWriter pw, OutputStream os) throws IOException {
            // Only one of the writer and the output stream is used
            if (pw != null) {
                pw.print(msg);
            } else {
                os.write(msg.getBytes(StandardCharsets.UTF_8));
            }
        }

        private void resetResponseBuffer(HttpServletResponse resp, int size, int bufferSize) throws ServletException {
            setPooledBuffer(resp, Math.max(size, bufferSize), false);
        }


        /*
         * Tomcat keeps an empty buffer with a limit of zero. When the buffer is being restored to the state of a new
         * request it needs to be left that way. The buffer replaced after a reset is deliberately left in the state
         * ByteBuffer.allocate() creates as the legacy HEAD handling tests depend on it.
         */
        private void setPooledBuffer(HttpServletResponse resp, int size, boolean empty) throws ServletException {
            // This bypasses various checks but that is OK in this case.
            try {
                HttpServletResponse unwrapped = resp;
                while (unwrapped instanceof HttpServletResponseWrapper) {
                    unwrapped = (HttpServletResponse) ((HttpServletResponseWrapper) unwrapped).getResponse();
                }
                ResponseFacade responseFacade = (ResponseFacade) unwrapped;

                Field responseField = ResponseFacade.class.getDeclaredField("response");
                responseField.setAccessible(true);
                Response response = (Response) responseField.get(responseFacade);

                Field outputBufferField = Response.class.getDeclaredField("outputBuffer");
                outputBufferField.setAccessible(true);
                OutputBuffer outputBuffer = (OutputBuffer) outputBufferField.get(response);

                Field byteBufferField = OutputBuffer.class.getDeclaredField("bb");
                byteBufferField.setAccessible(true);
                ByteBuffer buffer = ByteBuffer.allocate(size);
                if (empty) {
                    buffer.rewind().limit(0);
                }
                byteBufferField.set(outputBuffer, buffer);
            } catch (NoSuchFieldException | IllegalArgumentException | IllegalAccessException e) {
                throw new ServletException(e);
            }
        }
    }


    enum ResetType {
        NONE,
        BUFFER,
        FULL
    }
}
