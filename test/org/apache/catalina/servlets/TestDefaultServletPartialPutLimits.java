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
package org.apache.catalina.servlets;

import java.io.File;
import java.nio.file.Files;

import org.junit.Assert;
import org.junit.Test;

import static org.apache.catalina.startup.SimpleHttpClient.CRLF;
import org.apache.catalina.Context;
import org.apache.catalina.Wrapper;
import org.apache.catalina.startup.ExpandWar;
import org.apache.catalina.startup.SimpleHttpClient;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;

/*
 * Tests that a partial PUT can't be used to create a file that is much larger than the data sent.
 */
public class TestDefaultServletPartialPutLimits extends TomcatBaseTest {

    private static final String START_TEXT = "Starting text";
    private static final int START_LEN = START_TEXT.length();

    private File tempDocBase;

    @Override
    public void setUp() throws Exception {
        super.setUp();
        tempDocBase = Files.createTempDirectory(getTemporaryDirectory().toPath(), "put").toFile();
    }


    @Override
    public void tearDown() throws Exception {
        try {
            ExpandWar.deleteDir(tempDocBase, false);
        } finally {
            super.tearDown();
        }
    }


    @Test
    public void testHugeCompleteLengthDoesNotExtendFile() throws Exception {
        doTest("bytes 0-0/9000000000000", "X", null, true, "Xtarting text");
    }


    @Test
    public void testHugeCompleteLengthDoesNotExtendNewFile() throws Exception {
        doTest("bytes 0-0/9000000000000", "X", null, false, "X");
    }


    @Test
    public void testStartFarBeyondEndRejected() throws Exception {
        doTest("bytes 8999999999999-8999999999999/9000000000000", "X", null, true, START_TEXT);
    }


    @Test
    public void testStartBeyondEndOfNewFileRejected() throws Exception {
        doTest("bytes 1-1/2", "X", null, false, null);
    }


    @Test
    public void testAppendAtEndPermitted() throws Exception {
        doTest("bytes " + START_LEN + "-" + START_LEN + "/" + (START_LEN + 1), "!", null, true, START_TEXT + "!");
    }


    @Test
    public void testGapRejectedByDefault() throws Exception {
        doTest("bytes " + (START_LEN + 1) + "-" + (START_LEN + 1) + "/" + (START_LEN + 2), "!", null, true,
                START_TEXT);
    }


    @Test
    public void testGapWithinLimitPermitted() throws Exception {
        doTest("bytes " + (START_LEN + 2) + "-" + (START_LEN + 2) + "/" + (START_LEN + 3), "!", "2", true,
                START_TEXT + "\0\0!");
    }


    @Test
    public void testGapBeyondLimitRejected() throws Exception {
        doTest("bytes " + (START_LEN + 3) + "-" + (START_LEN + 3) + "/" + (START_LEN + 4), "!", "2", true,
                START_TEXT);
    }


    /*
     * expectedText null means that the PUT is expected to be rejected and no resource is expected to exist. If the
     * expected text is not null and differs from the original text the PUT is expected to succeed, else it is expected
     * to be rejected.
     */
    private void doTest(String contentRange, String patch, String maxGap, boolean existing, String expectedText)
            throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Context ctxt = tomcat.addContext("", tempDocBase.getAbsolutePath());

        Wrapper w = Tomcat.addServlet(ctxt, "default", DefaultServlet.class.getName());
        w.addInitParameter("readonly", "false");
        if (maxGap != null) {
            w.addInitParameter("partialPutMaxGap", maxGap);
        }
        ctxt.addServletMapping("/", "default");

        tomcat.start();

        ctxt.getResources().setCachingAllowed(false);

        PutClient putClient = new PutClient(getPort());

        if (existing) {
            // @formatter:off
            putClient.setRequest(new String[] {
                    "PUT /test.txt HTTP/1.1" + CRLF +
                        "Host: localhost:" + getPort() + CRLF +
                        "Content-Length: " + START_LEN + CRLF +
                        CRLF +
                        START_TEXT
            });
            // @formatter:on
            putClient.connect();
            putClient.processRequest(false);
            Assert.assertTrue(putClient.isResponse201());
            putClient.disconnect();
            putClient.reset();
        }

        // @formatter:off
        putClient.setRequest(new String[] {
                "PUT /test.txt HTTP/1.1" + CRLF +
                    "Host: localhost:" + getPort() + CRLF +
                    "Content-Range: " + contentRange + CRLF +
                    "Content-Length: " + patch.length() + CRLF +
                    CRLF +
                    patch
        });
        // @formatter:on
        putClient.connect();
        putClient.processRequest(false);

        boolean expectSuccess = expectedText != null && !expectedText.equals(existing ? START_TEXT : null);
        if (expectSuccess) {
            Assert.assertTrue(putClient.getResponseLine(), existing ? putClient.isResponse204() :
                    putClient.isResponse201());
        } else {
            Assert.assertTrue(putClient.getResponseLine(), putClient.isResponse400());
        }

        File file = new File(tempDocBase, "test.txt");
        if (expectedText == null) {
            Assert.assertFalse(file.exists());
        } else {
            // Check the size on disk, not just the content served
            Assert.assertEquals(expectedText, new String(Files.readAllBytes(file.toPath()),
                    java.nio.charset.StandardCharsets.ISO_8859_1));
        }
    }


    private static class PutClient extends SimpleHttpClient {

        PutClient(int port) {
            setPort(port);
        }


        @Override
        public boolean isResponseBodyOK() {
            return false;
        }
    }
}
