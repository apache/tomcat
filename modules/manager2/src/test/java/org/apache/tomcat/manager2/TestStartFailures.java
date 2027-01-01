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
package org.apache.tomcat.manager2;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.ContainerListener;
import org.apache.catalina.Context;
import org.apache.catalina.Engine;
import org.apache.catalina.Globals;
import org.apache.catalina.Host;
import org.apache.catalina.Lifecycle;
import org.apache.catalina.LifecycleState;
import org.apache.catalina.core.StandardContext;
import org.apache.catalina.core.StandardHost;
import org.apache.catalina.startup.SimpleHttpClient;
import org.apache.catalina.startup.Tomcat;

/**
 * Applications that do not start: Tomcat stops them, and only the manager can say that nobody else did.
 */
public class TestStartFailures extends Manager2WebappTestBase {

    private static final String MISSING_LISTENER = "org.example.NoSuchListener";


    /*
     * What the class knows of an application that failed before it was there depends on when that was: while the host
     * starts, nobody can have stopped an application.
     */
    @Test
    public void testFailuresFromBeforeAndAfter() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Host host = tomcat.getHost();
        Context good = tomcat.addContext("/good", null);
        Context bad = tomcat.addContext("/bad", null);
        bad.addApplicationListener(MISSING_LISTENER);
        AtomicReference<StartFailures> atStart = new AtomicReference<>();
        host.addLifecycleListener(event -> {
            // The applications of the host have been started by now, and the host has not finished to start.
            if (Lifecycle.START_EVENT.equals(event.getType())) {
                atStart.set(new StartFailures(host));
                atStart.get().watch();
            }
        });
        tomcat.start();
        StartFailures failures = atStart.get();
        StartFailures late = new StartFailures(host);
        late.watch();

        Assert.assertFalse(bad.getState().isAvailable());
        Assert.assertTrue(failures.isFailed(bad));
        Assert.assertFalse(failures.isFailed(good));
        Assert.assertFalse("Nobody can tell whether it was stopped", late.isFailed(bad));

        // One that was stopped did not fail.
        good.stop();
        Assert.assertFalse(failures.isFailed(good));

        // Failures that are seen, of an application that was there and of one that is added. (An application that
        // is stopped forgets its listeners: the missing one has to be there again for every start that is to fail.)
        bad.addApplicationListener(MISSING_LISTENER);
        bad.start();
        Assert.assertTrue(failures.isFailed(bad));
        Assert.assertTrue(late.isFailed(bad));
        Context added = tomcat.addContext("/added", null);
        Assert.assertFalse(late.isFailed(added));
        added.stop();
        added.addApplicationListener(MISSING_LISTENER);
        added.start();
        Assert.assertTrue(late.isFailed(added));

        // One that starts at last has not failed, also after it was stopped.
        bad.start();
        Assert.assertTrue(bad.getState().isAvailable());
        Assert.assertFalse(failures.isFailed(bad));
        bad.stop();
        Assert.assertFalse(failures.isFailed(bad));

        // Nothing is heard of any more, neither of the applications nor of the host.
        late.unwatch();
        added.addApplicationListener(MISSING_LISTENER);
        added.start();
        Assert.assertFalse(late.isFailed(added));
        Assert.assertTrue(failures.isFailed(added));
        failures.unwatch();
        for (ContainerListener listener : host.findContainerListeners()) {
            Assert.assertFalse(listener instanceof StartFailures);
        }
    }


    /*
     * The same for every host of an engine. One that the server started before this application was there has started
     * by then, but the server has not.
     */
    @Test
    public void testFailuresOnTheOtherHosts() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Engine engine = tomcat.getEngine();
        Host other = host("other.hosts.test");
        tomcat.getHost();
        engine.addChild(other);
        Context bad = tomcat.addContext(other, "/bad", null);
        bad.addApplicationListener(MISSING_LISTENER);
        AtomicReference<EngineStartFailures> atStart = new AtomicReference<>();
        AtomicReference<LifecycleState> otherAtStart = new AtomicReference<>();
        engine.addLifecycleListener(event -> {
            if (Lifecycle.START_EVENT.equals(event.getType())) {
                otherAtStart.set(other.getState());
                atStart.set(new EngineStartFailures(engine));
                atStart.get().watch();
            }
        });
        tomcat.start();
        EngineStartFailures failures = atStart.get();
        Assert.assertEquals(LifecycleState.STARTED, otherAtStart.get());
        Assert.assertTrue(failures.isFailed(other, bad));

        // One that somebody stopped did not fail. A host that is stopped is no host that is starting.
        Context good = tomcat.addContext(other, "/good", null);
        good.stop();
        Assert.assertFalse(failures.isFailed(other, good));
        other.stop();
        EngineStartFailures late = new EngineStartFailures(engine);
        late.watch();
        Assert.assertFalse(late.isFailed(other, good));
        Assert.assertFalse(late.isFailed(other, bad));
        late.unwatch();

        // A host that is added later
        Host added = host("added.hosts.test");
        Context addedBad = new StandardContext();
        addedBad.setName("/bad");
        addedBad.setPath("/bad");
        addedBad.addLifecycleListener(new Tomcat.FixContextListener());
        addedBad.addApplicationListener(MISSING_LISTENER);
        added.addChild(addedBad);
        engine.addChild(added);
        Assert.assertTrue(added.getState().isAvailable());
        Assert.assertTrue(failures.isFailed(added, addedBad));

        // Nothing stays behind, neither on a host that is removed nor on the others.
        Assert.assertTrue(isWatched(added));
        engine.removeChild(added);
        Assert.assertFalse(isWatched(added));
        Assert.assertTrue(isWatched(other));
        failures.unwatch();
        Assert.assertFalse(isWatched(other));
        for (ContainerListener listener : engine.findContainerListeners()) {
            Assert.assertFalse(listener instanceof EngineStartFailures);
        }
    }


    private Host host(String name) {
        Host host = new StandardHost();
        host.setName(name);
        host.setAppBase(getTemporaryDirectory().getAbsolutePath());
        return host;
    }


    @Test
    public void testStateOfAnApplication() throws Exception {
        setup(false);
        File logs = new File(System.getProperty(Globals.CATALINA_BASE_PROP), "logs");
        Assert.assertTrue(logs.isDirectory() || logs.mkdirs());
        File serverLog = new File(logs, "catalina.2999-01-01.log");
        File hostLog = new File(logs, "localhost.2999-01-01.log");
        for (File log : new File[] { serverLog, hostLog }) {
            addDeleteOnTearDown(log);
            writeLogFile(log, "01-Jan-2999 00:00:00.000 INFO [main] org.example.Test.test Started\n");
            Assert.assertTrue(log.setLastModified(System.currentTimeMillis() + 3600_000));
        }

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        Assert.assertEquals("running", value(client, "state"));
        operation(client, token, "stop", 200);
        Assert.assertEquals("stopped", value(client, "state"));
        operation(client, token, "start", 200);
        Assert.assertEquals("running", value(client, "state"));

        // A reload that leaves the application stopped is no success. (It was answered as one.)
        Path webXml = getTomcatInstance().getHost().getAppBaseFile().toPath().resolve("testapp/WEB-INF/web.xml");
        String original = Files.readString(webXml);
        Files.writeString(webXml, original.replace("</web-app>", "<listener><listener-class>" + MISSING_LISTENER +
                "</listener-class></listener></web-app>"));
        operation(client, token, "reload", 400);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"error\":\"NOT_STARTED\""));
        Assert.assertEquals("failed", value(client, "state"));
        // What goes wrong inside an application is in the log of the host.
        Assert.assertEquals(hostLog.getName(), value(client, "log"));

        // Neither is a start. What cannot even be read is in the log of the server.
        Files.writeString(webXml, "<web-app><servlet></web-app>");
        operation(client, token, "start", 400);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"error\":\"NOT_STARTED\""));
        Assert.assertEquals("failed", value(client, "state"));
        Assert.assertEquals(serverLog.getName(), value(client, "log"));

        Files.writeString(webXml, original);
        operation(client, token, "start", 200);
        Assert.assertEquals("running", value(client, "state"));
        Assert.assertNull(value(client, "log"));
        client.disconnect();

        // The host does not keep the listener of a manager that was stopped.
        Host host = getTomcatInstance().getHost();
        Assert.assertTrue(isWatched(host));
        ((Context) host.findChild(MANAGER2)).stop();
        Assert.assertFalse(isWatched(host));
    }


    private static boolean isWatched(Host host) {
        for (ContainerListener listener : host.findContainerListeners()) {
            // By name: the class of the web application need not be the one of this test.
            if (listener.getClass().getName().equals(StartFailures.class.getName())) {
                return true;
            }
        }
        return false;
    }


    private void operation(SimpleHttpClient client, String token, String action, int status) throws Exception {
        request(client, "POST", MANAGER2 + "/api/apps/testapp/" + action + "?path=%2Ftestapp", token, "{}", status);
    }


    /*
     * What the list of applications says about the test application.
     */
    private String value(SimpleHttpClient client, String name) throws Exception {
        request(client, "GET", MANAGER2 + "/api/apps", null, null, 200);
        String body = client.getResponseBody();
        int path = body.indexOf("\"path\":\"" + TESTAPP + "\"");
        Assert.assertTrue(body, path >= 0);
        int end = body.indexOf('}', path);
        Matcher matcher = Pattern.compile("\"" + name + "\":\"([^\"]*)\"").matcher(body.substring(path, end));
        return matcher.find() ? matcher.group(1) : null;
    }
}
