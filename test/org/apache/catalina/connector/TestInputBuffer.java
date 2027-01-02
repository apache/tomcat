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
package org.apache.catalina.connector;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CoderResult;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.tomcat.util.buf.ByteChunk;
import org.apache.tomcat.util.buf.TestUtf8;
import org.apache.tomcat.util.buf.TestUtf8.Utf8TestCase;

public class TestInputBuffer extends TomcatBaseTest {

    @Test
    public void testCharBufferNotAllocatedUntilReaderUsed() throws Exception {
        InputBuffer ib = new InputBuffer(1024, new org.apache.coyote.Request());
        Assert.assertEquals(0, getCharBufferCapacity(ib));
        ib.checkConverter();
        Assert.assertEquals(1024, getCharBufferCapacity(ib));
        // Retained for re-use once allocated
        ib.recycle();
        Assert.assertEquals(1024, getCharBufferCapacity(ib));
    }


    private static int getCharBufferCapacity(InputBuffer ib) throws ReflectiveOperationException {
        Field f = InputBuffer.class.getDeclaredField("cb");
        f.setAccessible(true);
        return ((CharBuffer) f.get(ib)).capacity();
    }


    @Test
    public void testUtf8Body() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Context root = tomcat.addContext("", TEMP_DIR);
        Tomcat.addServlet(root, "Echo", new Utf8Echo());
        root.addServletMapping("/test", "Echo");

        tomcat.start();

        for (Utf8TestCase testCase : TestUtf8.TEST_CASES) {
            String expected = null;
            if (testCase.invalidIndex == -1) {
                expected = testCase.outputReplaced;
            }
            doUtf8BodyTest(testCase.description, testCase.input, expected);
        }
    }


    @Test
    public void testUtf8BodySplitAcrossReads() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Context root = tomcat.addContext("", TEMP_DIR);
        Tomcat.addServlet(root, "Echo", new Utf8Echo());
        root.addServletMapping("/test", "Echo");

        // Limit socket reads so multi-byte characters are split across reads
        Assert.assertTrue(tomcat.getConnector().setProperty("socket.appReadBufSize", "2"));

        tomcat.start();

        byte[] requestBody = "\uD83D\uDE00\uD83D\uDE01".getBytes(StandardCharsets.UTF_8);

        ByteChunk bc = new ByteChunk();
        int rc = postUrl(requestBody, "http://localhost:" + getPort() + "/test", bc, null);
        Assert.assertEquals(HttpServletResponse.SC_OK, rc);
        bc.setCharset(StandardCharsets.UTF_8);
        Assert.assertEquals("\uD83D\uDE00\uD83D\uDE01", bc.toString());
    }


    @Test
    public void testNonBlockingReadWithoutCompleteCharacter() throws Exception {
        org.apache.coyote.Request coyoteRequest = new org.apache.coyote.Request();
        coyoteRequest.setCharsetHolder(org.apache.tomcat.util.buf.CharsetHolder.getInstance(StandardCharsets.UTF_8));

        // First two bytes of a four byte UTF-8 character
        byte[] partialCharacter = new byte[] { (byte) 0xF0, (byte) 0x9F };
        AtomicInteger reads = new AtomicInteger();
        try (InputBuffer inputBuffer = new InputBuffer(8, coyoteRequest) {
            @Override
            boolean isBlocking() {
                return false;
            }

            @Override
            public int realReadBytes() {
                if (reads.getAndIncrement() == 0) {
                    setByteBuffer(ByteBuffer.wrap(partialCharacter));
                    return partialCharacter.length;
                }
                return 0;
            }
        }) {
            /*
             * The available bytes are not enough to complete a character. In non-blocking mode, a read with no character
             * available must fail with IllegalStateException rather than BufferUnderflowException. The second read also
             * exercises the converter's handling of a zero-byte read while completing a leftover character.
             */
            for (int i = 0; i < 2; i++) {
                try {
                    inputBuffer.read();
                    Assert.fail("Expected IllegalStateException");
                } catch (IllegalStateException expected) {
                    // Expected
                }
            }
        }
    }


    /*
     * CoyoteReader.readLine() marks the reader. The character that requires a surrogate pair is split across reads and
     * the first byte is read when there is space for a single character left in the buffer.
     */
    @Test(timeout = 10000)
    public void testReadLineSurrogatePairSplitAcrossReads() throws Exception {
        try (InputBuffer inputBuffer = new TesterInputBuffer(8, new org.apache.coyote.Request(), utf8("aaaaaaa"),
                new byte[] { (byte) 0xF0 }, new byte[] { (byte) 0x9F },
                new byte[] { (byte) 0x98, (byte) 0x80, (byte) '\n' }, utf8("b"));
                CoyoteReader reader = new CoyoteReader(inputBuffer)) {
            Assert.assertEquals("aaaaaaa\uD83D\uDE00", reader.readLine());
            Assert.assertEquals("b", reader.readLine());
            Assert.assertNull(reader.readLine());
        }
    }


    /*
     * As testReadLineSurrogatePairSplitAcrossReads() but the character that requires a surrogate pair is the end of the
     * request body. It must not be lost.
     */
    @Test(timeout = 10000)
    public void testReadLineSurrogatePairSplitAtEndOfBody() throws Exception {
        try (InputBuffer inputBuffer = new TesterInputBuffer(8, new org.apache.coyote.Request(), utf8("aaaaaaa"),
                new byte[] { (byte) 0xF0 }, new byte[] { (byte) 0x9F }, new byte[] { (byte) 0x98, (byte) 0x80 });
                CoyoteReader reader = new CoyoteReader(inputBuffer)) {
            Assert.assertEquals("aaaaaaa\uD83D\uDE00", reader.readLine());
            Assert.assertNull(reader.readLine());
        }
    }


    /*
     * The buffer may not grow beyond the read ahead limit plus the initial buffer size. A character that requires a
     * surrogate pair is next when there is space for a single character left before that limit is reached.
     */
    @Test(timeout = 10000)
    public void testReadSurrogatePairAtMarkLimit() throws Exception {
        String body = "aaaaaaaa\uD83D\uDE00b";
        try (InputBuffer inputBuffer = new TesterInputBuffer(8, new org.apache.coyote.Request(), utf8(body))) {
            inputBuffer.mark(1);
            Assert.assertEquals('a', inputBuffer.read());
            inputBuffer.reset();

            StringBuilder result = new StringBuilder();
            char[] buf = new char[16];
            int n;
            while ((n = inputBuffer.read(buf)) != -1) {
                Assert.assertNotEquals("Blocking read returned zero characters", 0, n);
                result.append(buf, 0, n);
            }
            Assert.assertEquals(body, result.toString());
        }
    }


    /*
     * The mark is retained when the end of the request body is reached, even if the buffer is full, so the reader can
     * still be reset.
     */
    @Test(timeout = 10000)
    public void testResetAtEndOfBodyWithFullBuffer() throws Exception {
        try (InputBuffer inputBuffer = new TesterInputBuffer(8, new org.apache.coyote.Request(), utf8("aaaaaaaa"))) {
            inputBuffer.mark(0);
            char[] buf = new char[16];
            Assert.assertEquals(8, inputBuffer.read(buf));
            Assert.assertEquals(-1, inputBuffer.read(buf));
            inputBuffer.reset();
            Assert.assertEquals(8, inputBuffer.read(buf));
        }
    }


    @Test
    public void testMarkMaximumReadAheadLimit() throws Exception {
        String body = "abcdefghijklmnopqrstuvwxyz";
        try (InputBuffer inputBuffer = new TesterInputBuffer(8, new org.apache.coyote.Request(), utf8(body))) {
            // Mark the reader when it is not at the start of the buffer
            Assert.assertEquals('a', inputBuffer.read());
            inputBuffer.mark(Integer.MAX_VALUE);
            for (int i = 1; i < body.length(); i++) {
                Assert.assertEquals(body.charAt(i), inputBuffer.read());
            }
            Assert.assertEquals(-1, inputBuffer.read());

            inputBuffer.reset();
            for (int i = 1; i < body.length(); i++) {
                Assert.assertEquals(body.charAt(i), inputBuffer.read());
            }
            Assert.assertEquals(-1, inputBuffer.read());
        }
    }


    /*
     * CoyoteReader.readLine() reads one character more than the read ahead limit if the last character within the limit
     * is a carriage return.
     */
    @Test
    public void testReadLineSmallBufferLineFeedInNextRead() throws Exception {
        char[] line = new char[4095];
        Arrays.fill(line, 'a');
        String expected = new String(line);
        try (CoyoteReader reader = new CoyoteReader(
                new TesterInputBuffer(1, new org.apache.coyote.Request(), utf8(expected + "\r"), utf8("\nb")))) {
            Assert.assertEquals(expected, reader.readLine());
            Assert.assertEquals("b", reader.readLine());
            Assert.assertNull(reader.readLine());
        }
    }


    @Test(timeout = 10000)
    public void testReadSmallBufferSurrogatePair() throws Exception {
        doTestReadSmallBufferSurrogatePair(utf8("a\uD83D\uDE00"));
    }


    @Test(timeout = 10000)
    public void testReadSmallBufferSurrogatePairSplitAcrossReads() throws Exception {
        doTestReadSmallBufferSurrogatePair(new byte[] { 'a', (byte) 0xF0 },
                new byte[] { (byte) 0x9F, (byte) 0x98, (byte) 0x80 });
    }


    private void doTestReadSmallBufferSurrogatePair(byte[]... reads) throws Exception {
        // The requested size is too small to hold a surrogate pair
        try (InputBuffer inputBuffer = new TesterInputBuffer(1, new org.apache.coyote.Request(), reads)) {
            Assert.assertEquals('a', inputBuffer.read());
            Assert.assertEquals('\uD83D', inputBuffer.read());
            Assert.assertEquals('\uDE00', inputBuffer.read());
            Assert.assertEquals(-1, inputBuffer.read());
        }
    }


    @Test(expected = IllegalArgumentException.class)
    public void testNegativeBufferSize() {
        new TesterInputBuffer(-1, new org.apache.coyote.Request());
    }


    @Test(timeout = 10000)
    public void testReadInsufficientSpace() throws Exception {
        org.apache.coyote.Request coyoteRequest = new org.apache.coyote.Request();
        try (InputBuffer inputBuffer = new TesterInputBuffer(2, coyoteRequest, new byte[] { 'a' })) {
            coyoteRequest.setCharsetHolder(
                    org.apache.tomcat.util.buf.CharsetHolder.getInstance(new TesterThreeCharactersCharset()));
            try {
                inputBuffer.read();
                Assert.fail("Expected IOException");
            } catch (IOException expected) {
                Assert.assertSame(expected, coyoteRequest.getErrorException());
            }
        }
    }


    @Test
    public void testBug60400() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Context root = tomcat.addContext("", TEMP_DIR);
        Tomcat.addServlet(root, "Bug60400Servlet", new Bug60400Servlet());
        root.addServletMapping("/", "Bug60400Servlet");

        Assert.assertTrue(tomcat.getConnector().setProperty("socket.appReadBufSize", "9000"));
        tomcat.start();

        ByteChunk bc = new ByteChunk();
        byte[] requestBody = new byte[9500];
        Arrays.fill(requestBody, (byte) 1);
        int rc = postUrl(requestBody, "http://localhost:" + getPort() + "/", bc, null);
        Assert.assertEquals(HttpServletResponse.SC_OK, rc);
        Assert.assertEquals(requestBody.length, bc.getLength());
    }


    @Test
    public void testLargeReadBufSize() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Context root = tomcat.addContext("", TEMP_DIR);
        Tomcat.addServlet(root, "Echo", new Utf8Echo());
        root.addServletMapping("/test", "Echo");

        Assert.assertTrue(tomcat.getConnector().setProperty("socket.appReadBufSize", "10500"));

        tomcat.start();

        Assert.assertTrue(tomcat.getConnector().setProperty("socket.appReadBufSize", "10500"));
        tomcat.start();

        ByteChunk bc = new ByteChunk();
        byte[] requestBody = new byte[95000];
        Arrays.fill(requestBody, (byte) '0');
        int rc = postUrl(requestBody, "http://localhost:" + getPort() + "/test", bc, null);
        Assert.assertEquals(HttpServletResponse.SC_OK, rc);
        Assert.assertEquals(requestBody.length, bc.getLength());
    }


    @Test
    public void testSkip() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Context root = tomcat.addContext("", TEMP_DIR);
        Tomcat.addServlet(root, "Skip", new SkipServlet());
        root.addServletMapping("/test", "Skip");

        // Limit socket reads to 10 bytes so skip() has to refill repeatedly
        Assert.assertTrue(tomcat.getConnector().setProperty("socket.appReadBufSize", "10"));

        tomcat.start();

        StringBuilder body = new StringBuilder();
        for (int i = 0; i < 210; i++) {
            body.append((char) ('a' + i % 26));
        }

        ByteChunk bc = new ByteChunk();
        Map<String,List<String>> responseHeaders = new HashMap<>();
        int rc = postUrl(body.toString().getBytes(StandardCharsets.US_ASCII),
                "http://localhost:" + getPort() + "/test", bc, responseHeaders);
        bc.setCharset(StandardCharsets.US_ASCII);

        Assert.assertEquals(HttpServletResponse.SC_OK, rc);
        // One character read, then 20 skipped before the remainder was echoed
        Assert.assertEquals("20", responseHeaders.get("X-Skip").get(0));
        Assert.assertEquals(body.substring(21), bc.toString());
    }


    @Test
    public void testZeroLengthReadAtEof() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Context root = tomcat.addContext("", TEMP_DIR);
        Tomcat.addServlet(root, "ZeroRead", new ZeroReadServlet());
        root.addServletMapping("/test", "ZeroRead");

        tomcat.start();

        ByteChunk bc = new ByteChunk();
        Map<String,List<String>> responseHeaders = new HashMap<>();
        int rc = postUrl("abc".getBytes(StandardCharsets.US_ASCII),
                "http://localhost:" + getPort() + "/test", bc, responseHeaders);

        Assert.assertEquals(HttpServletResponse.SC_OK, rc);
        // Per the InputStream contract, a zero-length read returns 0, even at EOF
        Assert.assertEquals("0", responseHeaders.get("X-Zero").get(0));
    }


    private void doUtf8BodyTest(String description, int[] input, String expected) throws Exception {

        byte[] bytes = new byte[input.length];
        for (int i = 0; i < input.length; i++) {
            bytes[i] = (byte) input[i];
        }

        ByteChunk bc = new ByteChunk();
        int rc = postUrl(bytes, "http://localhost:" + getPort() + "/test", bc, null);

        if (expected == null) {
            Assert.assertEquals(description, HttpServletResponse.SC_OK, rc);
            Assert.assertEquals(description, "FAILED", bc.toString());
        } else if (expected.length() == 0) {
            Assert.assertNull(description, bc.toString());
        } else {
            bc.setCharset(StandardCharsets.UTF_8);
            Assert.assertEquals(description, expected, bc.toString());
        }
    }


    private static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }


    /*
     * Every byte is decoded to three characters. None of the JRE provided character sets require more than two.
     */
    private static class TesterThreeCharactersCharset extends Charset {

        TesterThreeCharactersCharset() {
            super("x-tester-three-characters", null);
        }

        @Override
        public boolean contains(Charset cs) {
            return false;
        }

        @Override
        public CharsetDecoder newDecoder() {
            return new CharsetDecoder(this, 3, 3) {
                @Override
                protected CoderResult decodeLoop(ByteBuffer in, CharBuffer out) {
                    while (in.hasRemaining()) {
                        if (out.remaining() < 3) {
                            return CoderResult.OVERFLOW;
                        }
                        char c = (char) in.get();
                        out.put(c).put(c).put(c);
                    }
                    return CoderResult.UNDERFLOW;
                }
            };
        }

        @Override
        public CharsetEncoder newEncoder() {
            throw new UnsupportedOperationException();
        }
    }


    /*
     * Blocking InputBuffer for a UTF-8 request body where each read returns the next of the provided blocks of data.
     */
    private static class TesterInputBuffer extends InputBuffer {

        private final byte[][] reads;
        private int next = 0;

        TesterInputBuffer(int size, org.apache.coyote.Request coyoteRequest, byte[]... reads) {
            super(size, coyoteRequest);
            coyoteRequest
                    .setCharsetHolder(org.apache.tomcat.util.buf.CharsetHolder.getInstance(StandardCharsets.UTF_8));
            this.reads = reads;
        }

        @Override
        boolean isBlocking() {
            return true;
        }

        @Override
        public int realReadBytes() {
            if (next == reads.length) {
                return -1;
            }
            byte[] read = reads[next++];
            setByteBuffer(ByteBuffer.wrap(read));
            return read.length;
        }
    }


    private static class Utf8Echo extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            // Should use POST
            resp.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
        }

        @Override
        protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            req.setCharacterEncoding("UTF-8");
            Reader r = req.getReader();

            resp.setCharacterEncoding("UTF-8");
            resp.setContentType("text/plain");
            Writer w = resp.getWriter();

            try {
                // Copy one character at a time
                int c = r.read();
                while (c != -1) {
                    w.write(c);
                    c = r.read();
                }
                w.close();
            } catch (MalformedInputException mie) {
                resp.resetBuffer();
                w.write("FAILED");
            }
        }
    }


    private static class ZeroReadServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            InputStream is = req.getInputStream();
            while (is.read() >= 0) {
                // Drain the body
            }
            int zero = is.read(new byte[1], 0, 0);

            resp.setHeader("X-Zero", Integer.toString(zero));
            resp.getWriter().write("ok");
        }
    }


    private static class SkipServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            Reader r = req.getReader();
            StringBuilder result = new StringBuilder();

            // Consume one character so the skip below starts with 9 buffered chars
            r.read();
            long skipped = r.skip(20);

            char[] cbuf = new char[80];
            int n = r.read(cbuf);
            while (n > 0) {
                result.append(cbuf, 0, n);
                n = r.read(cbuf);
            }

            resp.setHeader("X-Skip", Long.toString(skipped));
            resp.setContentType("text/plain");
            resp.setCharacterEncoding("US-ASCII");
            resp.getWriter().write(result.toString());
        }
    }


    private static class Bug60400Servlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            StringBuilder builder = new StringBuilder();
            try (BufferedReader reader = req.getReader()) {
                String line;
                while ((line = reader.readLine()) != null) {
                    builder.append(line);
                }
            }
            resp.getWriter().print(builder);
        }
    }
}
