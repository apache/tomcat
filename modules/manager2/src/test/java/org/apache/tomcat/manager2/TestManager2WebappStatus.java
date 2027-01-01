/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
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
package org.apache.tomcat.manager2;

import java.io.IOException;
import java.net.ServerSocket;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import static org.apache.catalina.startup.SimpleHttpClient.CRLF;
import org.apache.catalina.Context;
import org.apache.catalina.LifecycleState;
import org.apache.catalina.connector.Connector;
import org.apache.catalina.core.StandardContext;
import org.apache.catalina.core.StandardThreadExecutor;
import org.apache.catalina.startup.SimpleHttpClient;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.util.ContextName;

/**
 * The read-only status endpoints of the manager2 webapp: the server and per-application status, the cluster view, the
 * system snapshot and the status history.
 */
public class TestManager2WebappStatus extends Manager2WebappTestBase {

    @Test
    public void testStatusEndpoints() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");

        request(client, "GET", MANAGER2 + "/api/status", null, null, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"jvm\""));
        Assert.assertTrue(client.getResponseBody().contains("\"memory\""));

        // The request that asks is one of the requests in progress
        request(client, "GET", MANAGER2 + "/api/status/workers", null, null, 200);
        Assert.assertTrue(client.getResponseBody().startsWith("["));
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("/api/status/workers"));

        request(client, "GET", MANAGER2 + "/api/status/apps/testapp?path=%2Ftestapp", null, null, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"wrappers\""));
        Assert.assertTrue(client.getResponseBody().contains("\"state\":\"STARTED\""));

        client.disconnect();
    }


    /*
     * A request that takes its time is in the list for as long as it does, with what was asked for and for how long
     * it has been running.
     */
    @Test
    public void testRequestInProgress() throws Exception {
        setup(false);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        Context testapp = (Context) getTomcatInstance().getHost().findChild(TESTAPP);
        Tomcat.addServlet(testapp, "slow", new HttpServlet() {

            private static final long serialVersionUID = 1L;

            @Override
            protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
                started.countDown();
                try {
                    finish.await(60, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    throw new IOException(e);
                }
                resp.getWriter().print("done");
            }
        });
        testapp.addServletMapping("/slow", "slow");

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");

        SimpleHttpClient slow = new TestClient();
        slow.setPort(getPort());
        slow.connect();
        Thread waiting = new Thread(() -> {
            try {
                requestRaw(slow, "GET", TESTAPP + "/slow?report=stock", 200);
            } catch (Exception e) {
                // What the list says is what is tested
            }
        });
        waiting.start();
        try {
            Assert.assertTrue(started.await(30, TimeUnit.SECONDS));
            Thread.sleep(50);
            request(client, "GET", MANAGER2 + "/api/status/workers", null, null, 200);
            String body = client.getResponseBody();
            Matcher matcher = Pattern.compile("\\{\"stage\":\"S\",\"time\":(\\d+),[^}]*\"method\":\"GET\"," +
                    "\"uri\":\"/testapp/slow\",\"queryString\":\"report=stock\"").matcher(body);
            Assert.assertTrue(body, matcher.find());
            Assert.assertTrue(body, Long.parseLong(matcher.group(1)) >= 50);
        } finally {
            finish.countDown();
            waiting.join(30000);
        }
        request(client, "GET", MANAGER2 + "/api/status/workers", null, null, 200);
        Assert.assertFalse(client.getResponseBody(), client.getResponseBody().contains("/testapp/slow"));

        slow.disconnect();
        client.disconnect();
    }


    /*
     * The status of one application was looked up by MBean names put together from the path of the request. The
     * session manager of the root application was not found that way (its path is empty, its MBean says "/"), so
     * the session figures of the root application of every installation were missing. An application that is one of
     * several versions was not found at all. And a path with a star in it found some other application, one with a
     * comma ended in a server error.
     */
    @Test
    public void testApplicationStatusIsReadFromTheApplication() throws Exception {
        setup(false);
        Tomcat tomcat = getTomcatInstance();
        tomcat.addContext("", null);
        ContextName name = new ContextName("/versioned", "2");
        Context versioned = new StandardContext();
        versioned.setName(name.getName());
        versioned.setPath(name.getPath());
        versioned.setWebappVersion(name.getVersion());
        versioned.addLifecycleListener(new Tomcat.FixContextListener());
        tomcat.getHost().addChild(versioned);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");
        String apps = MANAGER2 + "/api/status/apps/";

        // The root application has its session figures.
        request(client, "GET", apps + "root/localhost?path=", null, null, 200);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"manager\":{\"activeSessions\""));
        request(client, "GET", apps + "root", null, null, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"manager\":{\"activeSessions\""));

        // A version of an application is found with its version, and only with it.
        request(client, "GET", apps + "versioned/localhost?path=%2Fversioned&version=2", null, null, 200);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"name\":\"localhost/versioned##2\""));
        Assert.assertTrue(client.getResponseBody().contains("\"manager\":{\"activeSessions\""));
        request(client, "GET", apps + "versioned/localhost?path=%2Fversioned", null, null, 404);
        request(client, "GET", MANAGER2 + "/api/status", null, null, 200);
        Assert.assertTrue(client.getResponseBody(),
                client.getResponseBody().contains("\"path\":\"/versioned\",\"version\":\"2\""));

        // A path is a path: what a search for MBeans would read as a pattern finds nothing.
        for (String path : new String[] { "%2F*", "%2Ftest*", "a,b", "%2Ftestapp%22", "%2Ftestapp,*", "%2Fnosuch" }) {
            request(client, "GET", apps + "x?path=" + path, null, null, 404);
        }
        request(client, "GET", apps + "testapp?path=%2Ftestapp", null, null, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"name\":\"localhost/testapp\""));
        Assert.assertTrue(client.getResponseBody().contains("\"wrappers\":[{\"name\":"));

        client.disconnect();
    }


    /*
     * A connector says -1 for a thread figure it cannot give and -2 when it has no executor. These went out as
     * numbers of threads: two connectors with a pool of their service in common each reported "-1" as its maximum
     * (and the threads of the pool, twice), and a stopped connector "-2" threads.
     */
    @Test
    public void testThreadFiguresOfASharedPoolAndOfAStoppedConnector() throws Exception {
        setup(false);
        Tomcat tomcat = getTomcatInstance();
        StandardThreadExecutor shared = new StandardThreadExecutor();
        shared.setName("shared");
        shared.setMaxThreads(37);
        tomcat.getService().addExecutor(shared);
        Connector[] sharing = new Connector[2];
        for (int i = 0; i < sharing.length; i++) {
            sharing[i] = new Connector("HTTP/1.1");
            sharing[i].setPort(0);
            sharing[i].getProtocolHandler().setExecutor(shared);
            tomcat.getService().addConnector(sharing[i]);
        }
        Connector stopped = new Connector("HTTP/1.1");
        stopped.setPort(0);
        tomcat.getService().addConnector(stopped);
        stopped.stop();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");
        request(client, "GET", MANAGER2 + "/api/status", null, null, 200);
        String all = client.getResponseBody();
        String body = all.substring(all.indexOf("\"connectors\""), all.indexOf("\"apps\""));
        Assert.assertFalse(body, body.contains(":-1") || body.contains(":-2"));

        // The two connectors that share the pool have its maximum, and name the same pool.
        Matcher pools = Pattern.compile("\\{\"max\":37,[^}]*\"pool\":\"([0-9a-f]+)\"").matcher(body);
        Assert.assertTrue(body, pools.find());
        String pool = pools.group(1);
        Assert.assertTrue(body, pools.find());
        Assert.assertEquals(pool, pools.group(1));
        // The stopped connector has no figures.
        Assert.assertTrue(body, body.contains(
                "\"running\":false,\"threads\":{\"max\":null,\"current\":null,\"busy\":null"));
        // It is the only one that does not run.
        Assert.assertEquals(body, 3, body.split("\"running\":true", -1).length - 1);
        Assert.assertEquals(body, 1, body.split("\"running\":false", -1).length - 1);

        client.disconnect();
    }


    @Test
    public void testClusterEndpointUnclustered() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();

        // Unauthenticated: the endpoint is protected like the other status
        // endpoints and forwards to the login page.
        client.setRequest(
                new String[] { "GET " + MANAGER2 + "/api/status/cluster HTTP/1.1" + CRLF,
                        "Host: localhost:" + getPort() + CRLF, "Connection: Close" + CRLF, CRLF });
        client.connect();
        client.processRequest(true);
        Assert.assertEquals(200, client.getStatusCode());
        Assert.assertTrue(client.getResponseBody().contains("j_security_check"));

        // As manager-gui: the programmatic test server has no cluster, so the
        // endpoint reports the empty shape.
        login(client, "manager1");
        request(client, "GET", MANAGER2 + "/api/status/cluster", null, null, 200);
        Assert.assertEquals("{\"clustered\":false,\"clusters\":[]}", client.getResponseBody());

        // The authenticated deep link serves the SPA shell (HomeServlet).
        requestRaw(client, "GET", MANAGER2 + "/cluster", 200);
        Assert.assertTrue(client.getResponseBody().contains("shell-main"));

        client.disconnect();
    }


    @Test
    public void testStatusSystemEndpoint() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");

        // The instant CPU and memory snapshot, after a garbage collection: how much was in use then is reported.
        System.gc();
        request(client, "GET", MANAGER2 + "/api/status/system", null, null, 200);
        String body = client.getResponseBody();
        Assert.assertTrue(body.contains("\"cpu\""));
        Assert.assertTrue(body.contains("\"memory\""));
        Assert.assertTrue(body.contains("\"availableProcessors\""));
        Assert.assertTrue(body.contains("\"systemLoad\""));
        Assert.assertTrue(body.contains("\"processLoad\""));
        Assert.assertTrue(body.contains("\"loadAverage\""));
        Assert.assertTrue(body.contains("\"threads\""));
        Assert.assertTrue(body.contains("\"heap\""));
        Assert.assertTrue(body.contains("\"nonHeap\""));
        Assert.assertTrue(body.contains("\"pools\""));
        // The JVM runs on at least one core, so the snapshot must not report
        // an unusable machine.
        Assert.assertFalse(body.contains("\"availableProcessors\":0"));
        // The heap is always present and in use by the running webapp.
        Assert.assertFalse(body.contains("\"heap\":{\"used\":0,"));
        Assert.assertTrue(body, Pattern.compile("\"heap\":\\{[^}]*\"afterCollection\":[1-9]\\d+").matcher(body).find());

        // Physical memory: the total and free of the MXBean. The "available"
        // figure read from /proc/meminfo is platform dependent; where it is
        // present it must sit between zero and the total.
        Matcher physical = Pattern.compile("\"physical\":\\{\"total\":(\\d+)").matcher(body);
        Assert.assertTrue("physical memory block missing", physical.find());
        Matcher available = Pattern.compile("\"physical\":\\{[^}]*\"available\":(\\d+)").matcher(body);
        if (available.find()) {
            long value = Long.parseLong(available.group(1));
            Assert.assertTrue("available outside 0..total",
                    value >= 0 && value <= Long.parseLong(physical.group(1)));
        }

        client.disconnect();
    }


    @Test
    public void testStatusHistory() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");

        // The StatusApi servlet is load-on-startup, so the background
        // collection already runs at deployment time. The response reports
        // the configured defaults (10 minute window, 2 second tick).
        request(client, "GET", MANAGER2 + "/api/status/history", null, null, 200);
        String body = client.getResponseBody();
        Assert.assertTrue(body.contains("\"windowMs\":600000"));
        Assert.assertTrue(body.contains("\"tickMs\":2000"));
        Assert.assertTrue(body.contains("\"samples\""));

        // Every sample after the first has a baseline, so its rates are numbers. Looked for until it is there (two
        // collections, two seconds apart), not after a wait of a fixed length, which is too short on a slow machine
        // and too long on any other.
        long deadline = System.currentTimeMillis() + 30000;
        int sampleCount;
        int nullRates;
        do {
            Thread.sleep(250);
            request(client, "GET", MANAGER2 + "/api/status/history", null, null, 200);
            body = client.getResponseBody();
            sampleCount = body.split("\"ts\":", -1).length - 1;
            nullRates = body.split("\"rps\":null", -1).length - 1;
        } while ((sampleCount < 2 || nullRates >= sampleCount) && System.currentTimeMillis() < deadline);
        Assert.assertTrue("Expected at least 2 samples, found " + sampleCount, sampleCount >= 2);
        Assert.assertTrue("Expected at least one sample with a non-null rate", nullRates < sampleCount);

        // A page that has samples asks for the ones after the last it has, and is not sent the window again
        Matcher lastTs = Pattern.compile(".*\"ts\":(\\d+)", Pattern.DOTALL).matcher(body);
        Assert.assertTrue(lastTs.find());
        request(client, "GET", MANAGER2 + "/api/status/history?since=" + lastTs.group(1), null, null, 200);
        String newer = client.getResponseBody();
        Assert.assertTrue(newer, newer.contains("\"windowMs\":600000"));
        Assert.assertTrue("Sent " + newer.length() + " characters where the window is " + body.length(),
                newer.length() < body.length() / 2 || sampleCount < 4);
        Assert.assertFalse(newer, newer.contains("\"ts\":" + lastTs.group(1)));
        // What is no time gets the window
        request(client, "GET", MANAGER2 + "/api/status/history?since=yesterday", null, null, 200);
        Assert.assertTrue(client.getResponseBody().contains("\"ts\":" + lastTs.group(1)));

        client.disconnect();
    }


    /*
     * What the first line of the Dashboard says: which applications and connectors do not run, and why.
     */
    @Test
    public void testProblems() throws Exception {
        setup(false);
        Tomcat tomcat = getTomcatInstance();

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");
        String history = MANAGER2 + "/api/status/history";
        request(client, "GET", history, null, null, 200);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().endsWith("\"problems\":[]}"));
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"path\":\"/testapp\"," +
                "\"version\":\"\",\"displayName\":\"Manager2 Test App\",\"state\":\"running\",\"activeSessions\":0}"));

        // An application and a connector that somebody has stopped, and ones that did not start
        Context testapp = (Context) tomcat.getHost().findChild(TESTAPP);
        testapp.stop();
        Context bad = tomcat.addContext("/bad", null);
        bad.stop();
        bad.addApplicationListener("org.example.NoSuchListener");
        bad.start();
        Connector stopped = new Connector("HTTP/1.1");
        stopped.setPort(0);
        tomcat.getService().addConnector(stopped);
        stopped.stop();
        Connector failed = new Connector("HTTP/1.1");
        failed.setThrowOnFailure(false);
        try (ServerSocket taken = new ServerSocket(0)) {
            failed.setPort(taken.getLocalPort());
            tomcat.getService().addConnector(failed);
        }
        Assert.assertEquals(LifecycleState.FAILED, failed.getState());

        request(client, "GET", history, null, null, 200);
        String body = client.getResponseBody();
        String apps = body.substring(body.indexOf("\"apps\""), body.indexOf("\"problems\""));
        Assert.assertTrue(apps, apps.matches(".*\"path\":\"/bad\"[^}]*\"state\":\"failed\".*" +
                "\"path\":\"/manager2\"[^}]*\"state\":\"running\".*\"path\":\"/testapp\"[^}]*\"state\":\"stopped\".*"));
        // What somebody has stopped is no problem when it is an application, and is one when it is a connector: the
        // clients of a whole port are waiting.
        String problems = body.substring(body.indexOf("\"problems\""));
        Assert.assertEquals(problems, 3, problems.split("\"type\"", -1).length - 1);
        Assert.assertTrue(problems, problems.contains(
                "{\"type\":\"application\",\"host\":\"localhost\",\"path\":\"/bad\",\"version\":\"\"," +
                        "\"displayName\":null,\"log\":"));
        Assert.assertTrue(problems, problems.contains("{\"type\":\"connector\",\"name\":\"HTTP/1.1 (port " +
                failed.getPort() + ")\",\"state\":\"failed\",\"log\":"));
        Assert.assertTrue(problems, problems.matches(
                ".*\\{\"type\":\"connector\",\"name\":\"HTTP/1.1 \\(port \\d+\\)\",\"state\":\"stopped\"}.*"));

        // The name of a connector without the quotes that it has in the name of its MBean
        request(client, "GET", MANAGER2 + "/api/status", null, null, 200);
        body = client.getResponseBody();
        Assert.assertTrue(body, body.contains("\"connectors\":[{\"name\":\"http"));

        client.disconnect();
    }


    /*
     * An address of the status that is none is "not found". Anything that began like an address of the status was
     * answered as that address: a misspelled one looked like one that works, and gave the figures of something else.
     */
    @Test
    public void testAddressesOfTheStatusAreExact() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");

        for (String address : new String[] { "/api/status/nothing", "/api/status/workers-of-yesterday",
                "/api/status/systems", "/api/status/history/2", "/api/status/clusters", "/api/status/" }) {
            request(client, "GET", MANAGER2 + address, null, null, 404);
            Assert.assertTrue(address + ": " + client.getResponseBody(),
                    client.getResponseBody().contains("\"error\":\"NOT_FOUND\""));
        }
        for (String address : new String[] { "/api/status", "/api/status/workers", "/api/status/system",
                "/api/status/history", "/api/status/cluster", "/api/info", "/api/csrf" }) {
            request(client, "GET", MANAGER2 + address, null, null, 200);
        }

        client.disconnect();
    }


    /*
     * The counters of a connector only go up, from one reading to the next: the rates that the charts show are the
     * difference of two readings.
     */
    @Test
    public void testCountersOfAConnectorGoUp() throws Exception {
        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        login(client, "manager1");

        long[] first = counters(client);
        requestRaw(client, "GET", MANAGER2 + "/js/main.js", 200);
        long[] second = counters(client);
        Assert.assertTrue("Requests: " + first[0] + ", then " + second[0], second[0] >= first[0] + 2);
        Assert.assertTrue("Bytes sent: " + first[1] + ", then " + second[1], second[1] > first[1]);

        client.disconnect();
    }


    /*
     * The number of requests and of bytes sent of the first connector, as the status reports them.
     */
    private long[] counters(SimpleHttpClient client) throws Exception {
        request(client, "GET", MANAGER2 + "/api/status", null, null, 200);
        Matcher matcher = Pattern.compile("\"requests\":\\{[^}]*\"count\":(\\d+),[^}]*\"bytesSent\":(\\d+)")
                .matcher(client.getResponseBody());
        Assert.assertTrue(client.getResponseBody(), matcher.find());
        return new long[] { Long.parseLong(matcher.group(1)), Long.parseLong(matcher.group(2)) };
    }
}
