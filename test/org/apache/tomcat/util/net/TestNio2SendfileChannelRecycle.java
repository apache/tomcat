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

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.lang.reflect.Method;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.Globals;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.coyote.AbstractProtocol;
import org.apache.coyote.http11.Http11Nio2Protocol;

public class TestNio2SendfileChannelRecycle extends TomcatBaseTest {

    /*
     * An asynchronous sendfile operation does not hold the read or write permit or the socket wrapper lock but its
     * completion handler uses the channel, and the buffers that belong to it, until the operation has finished. If the
     * connection is closed while the operation is in progress the channel must not be reset and passed to a different
     * connection.
     */
    @Test
    public void testChannelNotRecycledWhileSendfileInProgress() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Assume.assumeTrue("NIO2 only", tomcat.getConnector().getProtocolHandler() instanceof Http11Nio2Protocol);

        File file = File.createTempFile("sendfile", ".bin", getTemporaryDirectory());
        file.deleteOnExit();
        try (RandomAccessFile raf = new RandomAccessFile(file, "rw")) {
            // Much larger than the socket buffers so the write can't complete while the client is not reading
            raf.setLength(256L * 1024 * 1024);
        }

        Context ctx = getProgrammaticRootContext();
        Tomcat.addServlet(ctx, "sendfile", new SendfileServlet(file));
        ctx.addServletMappingDecoded("/sendfile", "sendfile");
        // The pool is disabled by default if the heap is small so enable it explicitly
        Assert.assertTrue(tomcat.getConnector().setProperty("socket.bufferPool", "100"));
        tomcat.start();

        Method getEndpoint = AbstractProtocol.class.getDeclaredMethod("getEndpoint");
        getEndpoint.setAccessible(true);
        Nio2Endpoint endpoint = (Nio2Endpoint) getEndpoint.invoke(tomcat.getConnector().getProtocolHandler());
        Assert.assertNull("The pool should be empty at the start", endpoint.getNioChannels().pop());

        try (Socket socket = new Socket("localhost", getPort())) {
            // Reset the connection when it is closed rather than closing it cleanly
            socket.setSoLinger(true, 0);
            OutputStream os = socket.getOutputStream();
            os.write(("GET /sendfile HTTP/1.1\r\nHost: localhost:" + getPort() + "\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            os.flush();
            // Read the response headers so that we know sendfile is under way. Leave the body unread.
            InputStream is = socket.getInputStream();
            StringBuilder headers = new StringBuilder();
            while (!headers.toString().endsWith("\r\n\r\n")) {
                int b = is.read();
                Assert.assertTrue("Unexpected end of response", b != -1);
                headers.append((char) b);
            }
            Assert.assertTrue(headers.toString(), headers.toString().startsWith("HTTP/1.1 200"));
            // Give the server time to fill the socket buffers so the write is pending
            Thread.sleep(1000);
        }

        // Wait for the server to notice that the connection has been reset and close the socket
        long end = System.currentTimeMillis() + 10000;
        // The acceptor holds one connection permit so the count is 1 when there are no connections
        while (endpoint.getConnectionCount() > 1 && System.currentTimeMillis() < end) {
            Thread.sleep(50);
        }
        Assert.assertTrue("The connection was not closed", endpoint.getConnectionCount() <= 1);
        // The close completes after the connection is counted as closed
        Thread.sleep(500);

        Assert.assertNull("The channel of a connection with an unfinished sendfile operation must not be re-used",
                endpoint.getNioChannels().pop());
    }


    private static class SendfileServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        private final File file;

        SendfileServlet(File file) {
            this.file = file;
        }

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            Assert.assertEquals(Boolean.TRUE, req.getAttribute(Globals.SENDFILE_SUPPORTED_ATTR));
            resp.setContentType("application/octet-stream");
            resp.setContentLengthLong(file.length());
            req.setAttribute(Globals.SENDFILE_FILENAME_ATTR, file.getAbsolutePath());
            req.setAttribute(Globals.SENDFILE_FILE_START_ATTR, Long.valueOf(0));
            req.setAttribute(Globals.SENDFILE_FILE_END_ATTR, Long.valueOf(file.length()));
        }
    }
}
