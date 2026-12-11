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
package org.apache.coyote.http11.upgrade;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;

import javax.net.SocketFactory;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import static org.apache.catalina.startup.SimpleHttpClient.CRLF;
import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;

/**
 * Tests that an unread request body is swallowed, rather than leaked into the upgraded protocol, when an
 * application-initiated protocol upgrade carries {@code Expect: 100-continue}. A {@code 101 Switching Protocols}
 * response is a successful protocol switch rather than a failed request, so the {@code Expect: 100-continue}
 * handling that disables body swallowing for non-2xx responses must not apply; otherwise the buffered body bytes
 * survive as leftover input and are delivered to the upgraded protocol handler.
 */
public class TestUpgradeExpectContinueBody extends TomcatBaseTest {

    // The body ends with a newline so the leaked bytes can be read as a line by the echo handler.
    private static final String BODY = "SECRET-BODY" + CRLF;

    @Test
    public void testUnreadBodyIsNotLeakedIntoUpgradedProtocol() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Assert.assertTrue(tomcat.getConnector().setProperty("useAsyncIO", "true"));

        Context ctx = getProgrammaticRootContext();
        Tomcat.addServlet(ctx, "servlet", new UpgradeServlet());
        ctx.addServletMapping("/", "servlet");
        tomcat.start();

        // Raw socket so the necessary control is available after the HTTP upgrade.
        Socket socket = SocketFactory.getDefault().createSocket("localhost", getPort());
        socket.setSoTimeout(5000);
        Writer writer = new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8);
        BufferedReader reader =
                new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));

        // Application-initiated upgrade that also carries Expect: 100-continue and a request body the
        // application never reads.
        writer.write("GET / HTTP/1.1" + CRLF);
        writer.write("Host: whatever" + CRLF);
        writer.write("Expect: 100-continue" + CRLF);
        writer.write("Content-Length: " + BODY.length() + CRLF);
        writer.write(CRLF);
        writer.write(BODY);
        writer.flush();

        // Skip any interim 1xx response (e.g. 100 Continue) and read the final status line.
        String status = reader.readLine();
        while (status != null && isInterim(status)) {
            String header = reader.readLine();
            while (header != null && !header.isEmpty()) {
                header = reader.readLine();
            }
            status = reader.readLine();
        }
        Assert.assertNotNull("A response was expected", status);
        Assert.assertEquals("101", getStatusCode(status));

        // Skip the 101 response headers.
        String line = reader.readLine();
        while (line != null && !line.isEmpty()) {
            line = reader.readLine();
        }

        // The unread request body must have been swallowed. The echo upgrade handler echoes anything it
        // receives, so a line read here means the body was delivered to the upgraded protocol (the defect).
        // With the fix the body is swallowed and this read times out with nothing delivered.
        try {
            String leaked = reader.readLine();
            Assert.fail("Unread request body was delivered to the upgraded protocol: " + leaked);
        } catch (SocketTimeoutException expected) {
            // Correct: the body was swallowed; nothing was leaked into the upgraded protocol.
        } finally {
            socket.close();
        }
    }

    private static boolean isInterim(String statusLine) {
        String code = getStatusCode(statusLine);
        return code.length() == 3 && code.charAt(0) == '1' && !"101".equals(code);
    }

    private static class UpgradeServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp)
                throws ServletException, IOException {
            // No request Upgrade header is sent so set a fixed value on the response, and upgrade without
            // reading the request body.
            resp.setHeader("upgrade", "test");
            req.upgrade(TestUpgradeInternalHandler.EchoAsync.class);
        }
    }
}