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

package org.apache.tomcat.integration.httpd;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.io.Reader;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.Assert;


public class TesterHttpd {

    private final File httpdConfDir;
    private final int httpdPort;

    private static final String HTTPD_PATH = "tomcat.test.httpd.path";

    private Process p;

    public TesterHttpd(File httpdConfDir, int httpdPort) {
        this.httpdConfDir = httpdConfDir;
        this.httpdPort = httpdPort;
    }

    public void start() throws IOException, InterruptedException {
        start(false);
    }

    public void start(boolean swallowOutput) throws IOException, InterruptedException {
        if (p != null) {
            throw new IllegalStateException("Already started");
        }

        String httpdPath = System.getProperty(HTTPD_PATH);
        if (httpdPath == null || httpdPath.isEmpty()) {
            httpdPath = "httpd";
        }

        File httpdConfFile = new File(httpdConfDir, "httpd.conf");
        validateHttpdConfig(httpdPath, httpdConfFile.getAbsolutePath());

        List<String> cmd = new ArrayList<>(4);
        cmd.add(httpdPath);
        cmd.add("-f");
        cmd.add(httpdConfFile.getAbsolutePath());
        cmd.add("-X");

        ProcessBuilder pb = new ProcessBuilder(cmd.toArray(new String[0]));

        p = pb.start();

        try {
            redirect(new BufferedReader(new InputStreamReader(p.getInputStream())), System.out, swallowOutput);
            redirect(new BufferedReader(new InputStreamReader(p.getErrorStream())), System.err, swallowOutput);

            Assert.assertTrue(p.isAlive() && isHttpdReady());

            /*
             * The readiness check above may have connected to another process that took the port between its
             * allocation and httpd binding it. Such a process also keeps httpd from binding the port, which makes
             * httpd exit, possibly only after the readiness check has connected. Confirm httpd is still alive shortly
             * after the readiness check, so a lost port is reported here as a start-up failure (with httpd's own
             * output, for example "Address already in use", in the test log) rather than as an obscure connection
             * failure in the test.
             */
            if (p.waitFor(100, TimeUnit.MILLISECONDS)) {
                throw new IllegalStateException("Httpd exited during start-up.");
            }
        } catch (Throwable t) {
            // Do not leave httpd running if the start-up failed
            p.destroyForcibly();
            p = null;
            throw t;
        }
    }

    public void stop() {
        if (p == null) {
            throw new IllegalStateException("Not started");
        }
        // httpd performs a graceful shut down on SIGTERM and waits for open connections to close. A connection that
        // is only half closed (the peer has closed its side) is not always reaped once the graceful shut down has
        // started, in which case httpd never exits. The httpd instances started by the tests hold no state that
        // requires a clean shut down, so kill httpd if it does not exit promptly.
        p.destroy();
        try {
            if (!p.waitFor(30, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                if (!p.waitFor(30, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Failed to stop");
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting to stop", e);
        }
    }

    private void redirect(final Reader r, final PrintStream os, final boolean swallow) {
        /*
         * InputStream will close when process ends. Thread will exit once stream closes.
         */
        new Thread( () -> {
            char[] cbuf = new char[1024];
            try {
                int read;
                while ((read = r.read(cbuf)) > 0) {
                    if (!swallow) {
                        os.print(new String(cbuf, 0, read));
                    }
                }
            } catch (IOException ignore) {
                // Ignore
            }

        }).start();
    }

    private static void validateHttpdConfig(final String httpdPath, final String httpdConfPath) throws IOException, InterruptedException {
        List<String> cmd = new ArrayList<>(4);

        cmd.add(httpdPath);
        cmd.add("-t");
        cmd.add("-f");
        cmd.add(httpdConfPath);

        ProcessBuilder pb = new ProcessBuilder(cmd.toArray(new String[0]));
        pb.redirectErrorStream(true);

        Process p = pb.start();

        ByteArrayOutputStream byteArrayOutputStream = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int len;
        while ((len = p.getInputStream().read(buf)) != -1) {
            byteArrayOutputStream.write(buf, 0, len);
        }
        String output = byteArrayOutputStream.toString();
        int exitCode = p.waitFor();

        if (exitCode != 0) {
            throw new IllegalStateException("Httpd configuration invalid. Output: " + output);
        }
    }

    @SuppressWarnings("BusyWait")
    private boolean isHttpdReady() throws InterruptedException {
        long deadline = System.currentTimeMillis() + 1000;
        while (System.currentTimeMillis() < deadline) {
            try (@SuppressWarnings("unused") Socket ignored = new Socket("localhost", this.httpdPort)) {
                return true;
            } catch (IOException e) {
                Thread.sleep(100);
            }
        }
        throw new IllegalStateException("Httpd has not been started.");
    }


}
