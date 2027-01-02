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

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.Writer;
import java.lang.reflect.Field;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;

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
import org.apache.tomcat.util.buf.C2BConverter;

public class TestOutputBuffer extends TomcatBaseTest {

    @Test
    public void testCharBufferNotAllocatedForByteOutput() throws Exception {
        OutputBuffer ob = new OutputBuffer(1024, new org.apache.coyote.Response());
        byte[] data = "data: event\n\n".getBytes(StandardCharsets.UTF_8);
        ob.write(data, 0, data.length);
        Assert.assertEquals(0, getCharBufferCapacity(ob));
    }


    @Test
    public void testCharBufferAllocatedOnFirstCharWrite() throws Exception {
        OutputBuffer ob = new OutputBuffer(1024, new org.apache.coyote.Response());
        Assert.assertEquals(0, getCharBufferCapacity(ob));
        ob.write("abc");
        Assert.assertEquals(1024, getCharBufferCapacity(ob));
        // Retained for re-use once allocated
        ob.recycle();
        Assert.assertEquals(1024, getCharBufferCapacity(ob));
    }


    private static int getCharBufferCapacity(OutputBuffer ob) throws ReflectiveOperationException {
        Field f = OutputBuffer.class.getDeclaredField("cb");
        f.setAccessible(true);
        return ((CharBuffer) f.get(ob)).capacity();
    }


    /*
     * Expect that the buffered results are slightly slower since Tomcat now has an internal buffer so an extra one just
     * adds overhead.
     *
     * @see "https://bz.apache.org/bugzilla/show_bug.cgi?id=52328"
     */
    @Test
    public void testWriteSpeed() throws Exception {
        Tomcat tomcat = getTomcatInstance();

        Context root = tomcat.addContext("", TEMP_DIR);

        for (int i = 1; i <= WritingServlet.EXPECTED_CONTENT_LENGTH; i *= 10) {
            WritingServlet servlet = new WritingServlet(i);
            Tomcat.addServlet(root, "servlet" + i, servlet);
            root.addServletMapping("/servlet" + i, "servlet" + i);
        }

        tomcat.start();

        ByteChunk bc = new ByteChunk();

        for (int i = 1; i <= WritingServlet.EXPECTED_CONTENT_LENGTH; i *= 10) {
            int rc = getUrl("http://localhost:" + getPort() + "/servlet" + i, bc, null, null);
            Assert.assertEquals(HttpServletResponse.SC_OK, rc);
            Assert.assertEquals(WritingServlet.EXPECTED_CONTENT_LENGTH, bc.getLength());

            bc.recycle();

            rc = getUrl("http://localhost:" + getPort() + "/servlet" + i + "?useBuffer=y", bc, null, null);
            Assert.assertEquals(HttpServletResponse.SC_OK, rc);
            Assert.assertEquals(WritingServlet.EXPECTED_CONTENT_LENGTH, bc.getLength());

            bc.recycle();
        }
    }

    @Test
    public void testBug52577() throws Exception {
        Tomcat tomcat = getTomcatInstance();

        Context root = tomcat.addContext("", TEMP_DIR);

        Bug52577Servlet bug52577 = new Bug52577Servlet();
        Tomcat.addServlet(root, "bug52577", bug52577);
        root.addServletMapping("/", "bug52577");

        tomcat.start();

        ByteChunk bc = new ByteChunk();

        int rc = getUrl("http://localhost:" + getPort() + "/", bc, null, null);
        Assert.assertEquals(HttpServletResponse.SC_OK, rc);
        Assert.assertEquals("OK", bc.toString());
    }

    private static class WritingServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        protected static final int EXPECTED_CONTENT_LENGTH = 100000;

        private final String writeString;
        private final int writeCount;

        WritingServlet(int writeLength) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < writeLength; i++) {
                sb.append('x');
            }
            writeString = sb.toString();
            writeCount = EXPECTED_CONTENT_LENGTH / writeLength;
        }

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {

            resp.setContentType("text/plain");
            resp.setCharacterEncoding("ISO-8859-1");

            Writer w = resp.getWriter();

            // Wrap with a buffer if necessary
            String useBufferStr = req.getParameter("useBuffer");
            if (useBufferStr != null) {
                w = new BufferedWriter(w);
            }

            long start = System.nanoTime();
            for (int i = 0; i < writeCount; i++) {
                w.write(writeString);
            }
            if (useBufferStr != null) {
                w.flush();
            }
            long lastRunNano = System.nanoTime() - start;

            System.out.println("Write length: " + writeString.length() + ", Buffered: " +
                    (useBufferStr == null ? "n" : "y") + ", Time: " + lastRunNano + "ns");
        }
    }

    private static class Bug52577Servlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            Writer w = resp.getWriter();
            w.write("OK");
            resp.resetBuffer();
            w.write("OK");
        }
    }


    @Test
    public void testUtf8SurrogateBody() throws Exception {
        // Create test data. This is carefully constructed to trigger the edge
        // case. Small variations may cause the test to miss the edge case.
        StringBuffer sb = new StringBuffer();
        sb.append('a');

        for (int i = 0x10000; i < 0x11000; i++) {
            char[] chars = Character.toChars(i);
            sb.append(chars);
        }
        String data = sb.toString();

        Tomcat tomcat = getTomcatInstance();
        Context root = tomcat.addContext("", TEMP_DIR);
        Tomcat.addServlet(root, "Test", new Utf8WriteChars(data));
        root.addServletMapping("/test", "Test");

        tomcat.start();

        ByteChunk bc = new ByteChunk();
        getUrl("http://localhost:" + getPort() + "/test", bc, null);

        bc.setCharset(StandardCharsets.UTF_8);
        Assert.assertEquals(data, bc.toString());
    }


    /*
     * The converter holds back a high surrogate at the end of the char buffer. When the next char shows that it is
     * unpaired it is replaced and the chars that follow it may not fit in the byte buffer. Those chars must still be
     * written.
     */
    @Test
    public void testUtf8UnpairedSurrogateBody() throws Exception {
        // Create test data. This is carefully constructed to trigger the edge
        // case. Small variations may cause the test to miss the edge case.
        int size = OutputBuffer.DEFAULT_BUFFER_SIZE;
        char twoBytes = (char) 0xE9;
        StringBuilder sb = new StringBuilder();
        // Fill the byte buffer so it is written
        sb.append("aa");
        for (int i = 0; i < size / 2 - 1; i++) {
            sb.append(twoBytes);
        }
        // Leave 4 bytes free in the byte buffer
        for (int i = 0; i < size / 2 - 2; i++) {
            sb.append(twoBytes);
        }
        String prefix = sb.toString();
        // The unpaired high surrogate is the last char of the char buffer. Its
        // replacement needs 1 byte and the pair that follows needs 4.
        String pair = new String(Character.toChars(0x1F600));
        String data = prefix + pair.charAt(0) + pair;
        String expected = prefix + '?' + pair;

        Tomcat tomcat = getTomcatInstance();
        Context root = tomcat.addContext("", TEMP_DIR);
        Tomcat.addServlet(root, "Test", new Utf8WriteChars(data));
        root.addServletMapping("/test", "Test");

        tomcat.start();

        ByteChunk bc = new ByteChunk();
        getUrl("http://localhost:" + getPort() + "/test", bc, null);

        bc.setCharset(StandardCharsets.UTF_8);
        Assert.assertEquals(expected, bc.toString());
    }


    @Test
    public void testRecycleRetainsConverter() throws Exception {
        doTestRecycleConverter(16 * 8, true);
    }


    /*
     * The byte buffer is discarded when it is too large. The converter references it so must be discarded as well.
     */
    @Test
    public void testRecycleDiscardsConverterWithLargeBuffer() throws Exception {
        doTestRecycleConverter(16 * 8 + 1, false);
    }


    private void doTestRecycleConverter(int bufferSize, boolean retained) throws Exception {
        try (OutputBuffer outputBuffer = new OutputBuffer(8, new org.apache.coyote.Response())) {
            outputBuffer.setBufferSize(bufferSize);
            outputBuffer.checkConverter();
            C2BConverter conv = outputBuffer.conv;
            outputBuffer.realWriteChars(CharBuffer.wrap(new char[] { 'a' }));

            outputBuffer.recycle();
            outputBuffer.checkConverter();

            Assert.assertEquals(Boolean.valueOf(retained), Boolean.valueOf(conv == outputBuffer.conv));
            // Nothing to write on close
            outputBuffer.setSuspended(true);
        }
    }


    private static class Utf8WriteChars extends HttpServlet {

        private static final long serialVersionUID = 1L;

        private final char[] chars;

        Utf8WriteChars(String data) {
            chars = data.toCharArray();
        }

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {

            resp.setCharacterEncoding("UTF-8");
            resp.setContentType("text/plain");
            Writer w = resp.getWriter();

            for (char aChar : chars) {
                w.write(aChar);
            }
        }
    }

}
