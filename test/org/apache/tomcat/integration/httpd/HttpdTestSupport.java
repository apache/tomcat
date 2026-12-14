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

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.UnknownHostException;
import java.nio.channels.FileLock;
import java.util.ArrayList;
import java.util.List;

import org.junit.Assume;

import org.apache.tomcat.util.compat.JrePlatform;
import org.apache.tomcat.util.net.TesterSupport;

/**
 * Shared support for the httpd integration tests. Provides management of the lock that serialises use of the httpd
 * binary across concurrently executing test JVMs, generation of the httpd configuration file and starting of the httpd
 * process.
 */
final class HttpdTestSupport {

    /*
     * The base configuration every test builds upon. The placeholders (%{...}) are replaced when the configuration is
     * written to disk. All listeners are bound to the loopback interface so the httpd instances started by the tests
     * are not reachable from the network. This is essential for the forward proxy tests that would otherwise start an
     * open proxy. The loopback address is the address this JVM resolves "localhost" to, so httpd listens on the
     * address the test clients (that use "localhost") connect to, also when the JVM prefers IPv6.
     */
    private static final String HTTPD_CONFIG =
               """
                      Listen %{LOOPBACK_ADDRESS}:%{HTTPD_PORT}
                      PidFile %{CONF_DIR}/httpd.pid
                      LoadModule authz_core_module modules/mod_authz_core.so
                """
                + (JrePlatform.IS_WINDOWS ?
                """
                      ErrorLog "|C:/Windows/System32/more.com"
                """
                :
                """
                      LoadModule unixd_module modules/mod_unixd.so
                      LoadModule mpm_event_module modules/mod_mpm_event.so
                      ErrorLog /dev/stderr
                """
                ) +
                """
                      LogLevel warn
                      ServerName localhost:%{HTTPD_PORT}
                """;

    /*
     * The name given to the standard test servlet used by tests that proxy requests to Tomcat.
     */
    static final String SERVLET_NAME = "snoop";

    /*
     * The loopback address this JVM resolves "localhost" to. httpd connects to Tomcat via this address, so it is the
     * address Tomcat observes as the remote address of requests proxied by httpd.
     */
    private static final InetAddress LOOPBACK = getLoopback();

    /*
     * The loopback address in the syntax httpd expects for a Listen directive.
     */
    private static final String LOOPBACK_ADDRESS = getLoopbackAddressForListen();

    private static final File lockFile = new File("test/org/apache/tomcat/integration/httpd/httpd-binary.lock");
    private static FileLock lock = null;


    private HttpdTestSupport() {
        // Utility class. Hide default constructor.
    }


    private static InetAddress getLoopback() {
        try {
            return InetAddress.getByName("localhost");
        } catch (UnknownHostException e) {
            // localhost always resolves
            throw new IllegalStateException(e);
        }
    }


    private static String getLoopbackAddressForListen() {
        if (LOOPBACK instanceof Inet6Address) {
            return "[" + LOOPBACK.getHostAddress() + "]";
        }
        return LOOPBACK.getHostAddress();
    }


    /**
     * Returns the loopback address this JVM resolves "localhost" to. httpd connects to Tomcat via this address so it
     * is the address Tomcat observes as the remote address of the requests proxied by httpd.
     *
     * @return The loopback address
     */
    static String getLoopbackHostAddress() {
        return LOOPBACK.getHostAddress();
    }


    /**
     * Obtains the lock that serialises use of the httpd binary across concurrently executing test JVMs. The lock is
     * held until {@link #releaseBinaryLock()} is called.
     */
    static void obtainBinaryLock() throws IOException {
        @SuppressWarnings("resource")
        FileOutputStream fos = new FileOutputStream(lockFile);
        lock = fos.getChannel().lock();
    }


    /**
     * Releases the lock obtained by {@link #obtainBinaryLock()}.
     */
    static void releaseBinaryLock() throws IOException {
        // Should not be null but in case obtaining the lock fails, avoid a second error.
        if (lock != null) {
            lock.release();
        }
    }


    /**
     * Generates the httpd configuration file for a test. The provided configuration is appended to the base
     * configuration and the standard placeholders are replaced.
     *
     * @param confDir          The directory the configuration file is written to
     * @param additionalConfig The test specific configuration
     * @param httpdPort        The port httpd listens on
     * @param httpdSslPort     The port httpd listens on for SSL, if configured
     * @param tomcatPort       The port Tomcat listens on
     */
    static void generateHttpdConfig(File confDir, String additionalConfig, int httpdPort, int httpdSslPort,
            int tomcatPort) throws IOException {

        String httpdConf = HTTPD_CONFIG + additionalConfig;

        httpdConf = httpdConf.replace("%{LOOPBACK_ADDRESS}", LOOPBACK_ADDRESS)
                             .replace("%{HTTPD_PORT}", Integer.toString(httpdPort))
                             .replace("%{TOMCAT_PORT}", Integer.toString(tomcatPort))
                             .replace("%{SERVLET_NAME}", SERVLET_NAME)
                             .replace("%{CONF_DIR}", confDir.getAbsolutePath())
                             .replace("%{HTTPD_SSL_PORT}", Integer.toString(httpdSslPort))
                             .replace("%{SSL_CERT_FILE}", new File(TesterSupport.LOCALHOST_RSA_CERT_PEM).getAbsolutePath())
                             .replace("%{SSL_KEY_FILE}", new File(TesterSupport.LOCALHOST_RSA_KEY_PEM).getAbsolutePath())
                             .replace("%{SSL_CA_CERT_FILE}", new File(TesterSupport.CA_CERT_PEM).getAbsolutePath());

        try (PrintWriter writer = new PrintWriter(new File(confDir, "httpd.conf"))) {
            writer.write(httpdConf);
        }
    }


    /**
     * Starts httpd using the configuration in the provided directory. If the httpd binary is not available or the
     * configuration references httpd modules that are not available, the test is skipped. Any other failure to start
     * httpd is re-thrown and fails the test. If starting httpd is interrupted, the interrupt status is restored and
     * the test fails.
     *
     * @param confDir   The directory containing the httpd configuration file
     * @param httpdPort The port httpd is expected to listen on
     *
     * @return The started httpd instance
     */
    static TesterHttpd startHttpd(File confDir, int httpdPort) {
        TesterHttpd httpd = new TesterHttpd(confDir, httpdPort);
        try {
            httpd.start();
        } catch (IOException e) {
            // The httpd binary is not available. Skip the test.
            Assume.assumeNoException("httpd not available: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            // The test was interrupted while starting httpd. That is not an availability problem so fail the test
            // rather than skip it.
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while starting httpd", e);
        } catch (IllegalStateException ise) {
            Assume.assumeFalse("Required httpd module not available: " + ise.getMessage(),
                    ise.getMessage() != null && ise.getMessage().contains("Cannot load modules"));
            throw ise;
        }
        return httpd;
    }


    /**
     * Returns the requested number of ports that are currently free and distinct from each other. The ports are
     * allocated with all the test sockets bound at the same time to guarantee they are distinct. Note that there is no
     * guarantee that the ports will remain free.
     *
     * @param count The number of ports to allocate
     */
    static int[] findFreePorts(int count) throws IOException {
        int[] ports = new int[count];
        List<ServerSocket> sockets = new ArrayList<>(count);
        try {
            for (int i = 0; i < count; i++) {
                ServerSocket socket = new ServerSocket(0);
                sockets.add(socket);
                ports[i] = socket.getLocalPort();
            }
        } finally {
            for (ServerSocket socket : sockets) {
                socket.close();
            }
        }
        return ports;
    }
}
