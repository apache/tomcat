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

import java.io.BufferedInputStream;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.Globals;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.tomcat.util.buf.ByteChunk;

public class TestSendFile extends TomcatBaseTest {

    public static final int ITERATIONS = 10;
    public static final int EXPECTED_CONTENT_LENGTH = 100000;

    @Test
    public void testSendFile() throws Exception {

        Tomcat tomcat = getTomcatInstance();

        Context root = tomcat.addContext("", TEMP_DIR);

        File[] files = new File[ITERATIONS];
        for (int i = 0; i < ITERATIONS; i++) {
            files[i] = generateFile(TEMP_DIR, "-" + i, EXPECTED_CONTENT_LENGTH * (i + 1));
            addDeleteOnTearDown(files[i]);
        }

        for (int i = 0; i < ITERATIONS; i++) {
            WritingServlet servlet = new WritingServlet(files[i]);
            Tomcat.addServlet(root, "servlet" + i, servlet);
            root.addServletMapping("/servlet" + i, "servlet" + i);
        }

        tomcat.start();

        ByteChunk bc = new ByteChunk();
        Map<String,List<String>> respHeaders = new HashMap<>();
        for (int i = 0; i < ITERATIONS; i++) {
            long start = System.currentTimeMillis();
            int rc = getUrl("http://localhost:" + getPort() + "/servlet" + i, bc, null, respHeaders);
            Assert.assertEquals(HttpServletResponse.SC_OK, rc);
            System.out.println(
                    "Client received " + bc.getLength() + " bytes in " + (System.currentTimeMillis() - start) + " ms.");
            Assert.assertEquals("Expected [" + EXPECTED_CONTENT_LENGTH * (i + 1L) + "], was [" + bc.getLength() + "]",
                    EXPECTED_CONTENT_LENGTH * (i + 1L), bc.getLength());

            bc.recycle();
        }
    }

    public File generateFile(String dir, String suffix, int size) throws IOException {
        String name = "testSendFile-" + System.currentTimeMillis() + suffix + ".txt";
        File f = new File(dir, name);
        try (FileWriter fw = new FileWriter(f, false); BufferedWriter w = new BufferedWriter(fw)) {
            int defSize = 8192;
            while (size > 0) {
                int bytes = Math.min(size, defSize);
                char[] b = new char[bytes];
                Arrays.fill(b, 'X');
                w.write(b);
                size = size - bytes;
            }
            w.flush();
        }
        System.out.println("Created file:" + f.getAbsolutePath() + " with " + f.length() + " bytes.");
        return f;

    }


    private static class WritingServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        private final File f;

        WritingServlet(File f) {
            this.f = f;
        }

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {

            resp.setContentType("'application/octet-stream");
            resp.setCharacterEncoding("ISO-8859-1");
            resp.setContentLengthLong(f.length());
            if (Boolean.TRUE.equals(req.getAttribute(Globals.SENDFILE_SUPPORTED_ATTR))) {
                req.setAttribute(Globals.SENDFILE_FILENAME_ATTR, f.getAbsolutePath());
                req.setAttribute(Globals.SENDFILE_FILE_START_ATTR, Long.valueOf(0));
                req.setAttribute(Globals.SENDFILE_FILE_END_ATTR, Long.valueOf(f.length()));
            } else {
                byte[] c = new byte[8192];
                try (BufferedInputStream in = new BufferedInputStream(new FileInputStream(f))) {
                    int len = 0;
                    int written = 0;
                    long start = System.currentTimeMillis();
                    do {
                        len = in.read(c);
                        if (len > 0) {
                            resp.getOutputStream().write(c, 0, len);
                            written += len;
                        }
                    } while (len > 0);
                    System.out.println(
                            "Server Wrote " + written + " bytes in " + (System.currentTimeMillis() - start) + " ms.");
                }
            }
        }
    }


    @Test
    public void testBug60409() throws Exception {
        Tomcat tomcat = getTomcatInstance();

        Context ctx = tomcat.addContext("", TEMP_DIR);
        File file = generateFile(TEMP_DIR, "", EXPECTED_CONTENT_LENGTH);
        Tomcat.addServlet(ctx, "test", new Bug60409Servlet(file));
        ctx.addServletMapping("/", "test");

        tomcat.start();

        ByteChunk bc = new ByteChunk();
        try {
            getUrl("http://localhost:" + getPort() + "/test/?" + Globals.SENDFILE_SUPPORTED_ATTR + "=true", bc, null);
        } catch (IOException ioe) {
            // Ignore possible IOE due to file delete on the server
            System.out.println("Ignored: " + ioe.getMessage());
        }

        CountDownLatch latch = new CountDownLatch(2);
        List<Throwable> throwables = new CopyOnWriteArrayList<>();
        new Thread(new RequestExecutor("http://localhost:" + getPort() + "/test/", latch, throwables)).start();
        new Thread(new RequestExecutor("http://localhost:" + getPort() + "/test/", latch, throwables)).start();

        latch.await(3000, TimeUnit.MILLISECONDS);

        if (throwables.size() > 0) {
            Assert.fail("[" + throwables.size() + "] throwables observed");
        }
    }

    private static final class Bug60409Servlet extends HttpServlet {
        private static final long serialVersionUID = 1L;
        private final File file;

        Bug60409Servlet(File file) {
            this.file = file;
        }

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            if (Boolean.valueOf(req.getParameter(Globals.SENDFILE_SUPPORTED_ATTR)).booleanValue()) {
                resp.setContentType("'application/octet-stream");
                resp.setCharacterEncoding("ISO-8859-1");
                resp.setContentLengthLong(file.length());
                req.setAttribute(Globals.SENDFILE_FILENAME_ATTR, file.getAbsolutePath());
                req.setAttribute(Globals.SENDFILE_FILE_START_ATTR, Long.valueOf(0));
                req.setAttribute(Globals.SENDFILE_FILE_END_ATTR, Long.valueOf(file.length()));
                if (!file.delete()) {
                    throw new ServletException("Failed to delete [" + file + "]");
                }
            } else {
                byte[] c = new byte[1024];
                Random rd = new Random();
                rd.nextBytes(c);
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    e.printStackTrace();
                }
                resp.getOutputStream().write(c);
            }
        }

    }

    private static final class RequestExecutor implements Runnable {
        private final String url;
        private final CountDownLatch latch;
        private final List<Throwable> exceptions;

        RequestExecutor(String url, CountDownLatch latch, List<Throwable> exceptions) {
            this.url = url;
            this.latch = latch;
            this.exceptions = exceptions;
        }

        @Override
        public void run() {
            try {
                ByteChunk result = new ByteChunk();
                int rc = getUrl(url, result, null);
                Assert.assertEquals(HttpServletResponse.SC_OK, rc);
                Assert.assertEquals(1024, result.getLength());
            } catch (Throwable e) {
                e.printStackTrace();
                exceptions.add(e);
            } finally {
                latch.countDown();
            }
        }

    }

    /*
     * If sendfile does not complete inline, the idle connection must wait for the next request using
     * keepAliveTimeout, not connectionTimeout.
     *
     * https://bz.apache.org/bugzilla/show_bug.cgi?id=70287
     */
    @Test
    public void testKeepAliveTimeoutAfterPendingSendfile() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        tomcat.getConnector().setProperty("connectionTimeout", "3000");
        tomcat.getConnector().setProperty("keepAliveTimeout", "20000");

        Context ctx = tomcat.addContext("", TEMP_DIR);
        // Large enough that sendfile can't complete while the client isn't reading
        File file = generateFile(TEMP_DIR, "-keepalive", 64 * 1024 * 1024);
        addDeleteOnTearDown(file);
        Tomcat.addServlet(ctx, "test", new WritingServlet(file));
        ctx.addServletMapping("/", "test");

        tomcat.start();

        try (Socket s = new Socket("localhost", getPort())) {
            long requestTime = System.nanoTime();
            s.getOutputStream().write(("GET /test HTTP/1.1\r\nHost: localhost\r\n\r\n").getBytes(
                    StandardCharsets.ISO_8859_1));
            s.getOutputStream().flush();

            // Let the server block on a pending sendfile, then drain the response
            Thread.sleep(1000);
            InputStream is = s.getInputStream();
            s.setSoTimeout(10000);
            byte[] buf = new byte[65536];
            long total = 0;
            long expected = file.length();
            StringBuilder hdr = new StringBuilder();
            // Read headers
            int b;
            while (!hdr.toString().endsWith("\r\n\r\n") && (b = is.read()) != -1) {
                hdr.append((char) b);
            }
            while (total < expected) {
                int n = is.read(buf);
                Assert.assertTrue("Premature EOF after [" + total + "] bytes", n > 0);
                total += n;
            }

            // Response complete. Connection is idle. connectionTimeout (3s) has been exceeded (measured from the
            // request) after 4s but keepAliveTimeout (20s) has not. The connection must still be open.
            long remaining = 5000 - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - requestTime);
            Thread.sleep(Math.max(remaining, 0));
            s.setSoTimeout(500);
            try {
                int r = is.read();
                Assert.fail("Unexpected data/close: server closed idle connection early (read returned " + r + ")");
            } catch (SocketTimeoutException expectedTimeout) {
                // Connection still open - expected
            }
        }
    }


    /*
     * If sendfile does not complete inline, keepAliveTimeout must be measured from the end of the transfer, not from
     * the time the request was read.
     */
    @Test
    public void testKeepAliveTimeoutStartsAfterPendingSendfile() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        tomcat.getConnector().setProperty("connectionTimeout", "30000");
        tomcat.getConnector().setProperty("keepAliveTimeout", "3000");

        Context ctx = tomcat.addContext("", TEMP_DIR);
        // Large enough that sendfile can't complete while the client isn't reading
        File file = generateFile(TEMP_DIR, "-keepalive-start", 32 * 1024 * 1024);
        addDeleteOnTearDown(file);
        Tomcat.addServlet(ctx, "test", new WritingServlet(file));
        ctx.addServletMapping("/", "test");

        tomcat.start();

        try (Socket s = new Socket("localhost", getPort())) {
            s.getOutputStream().write(("GET /test HTTP/1.1\r\nHost: localhost\r\n\r\n").getBytes(
                    StandardCharsets.ISO_8859_1));
            s.getOutputStream().flush();

            // The transfer takes longer than keepAliveTimeout because the client does not read
            Thread.sleep(3500);

            InputStream is = s.getInputStream();
            s.setSoTimeout(10000);
            byte[] buf = new byte[65536];
            long total = 0;
            long expected = file.length();
            StringBuilder hdr = new StringBuilder();
            int b;
            while (!hdr.toString().endsWith("\r\n\r\n") && (b = is.read()) != -1) {
                hdr.append((char) b);
            }
            while (total < expected) {
                int n = is.read(buf);
                Assert.assertTrue("Premature EOF after [" + total + "] bytes", n > 0);
                total += n;
            }

            // The Poller checks for timeouts every second so a connection timed out from the request would be
            // closed within a second of the end of the transfer
            s.setSoTimeout(1500);
            try {
                int r = is.read();
                Assert.fail("Server closed the connection as soon as the transfer completed (read returned " + r + ")");
            } catch (SocketTimeoutException expectedTimeout) {
                // Connection still open - expected
            }

            // keepAliveTimeout runs from the end of the transfer and then the connection is closed
            s.setSoTimeout(5000);
            Assert.assertEquals("Connection not closed by keepAliveTimeout", -1, is.read());
        }
    }
}
