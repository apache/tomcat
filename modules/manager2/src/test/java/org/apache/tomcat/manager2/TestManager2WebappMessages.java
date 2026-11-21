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

import java.io.File;
import java.lang.reflect.Field;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.util.Map;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.startup.SimpleHttpClient;
import org.apache.tomcat.util.res.StringManager;

/**
 * The messages of the manager2 webapp are those of the copy that is deployed. In a class of its own, because the
 * test has to be the first thing that happens in its JVM.
 */
public class TestManager2WebappMessages extends Manager2WebappTestBase {

    private static final String PACKAGE = "org.apache.tomcat.manager2";


    /*
     * A web application that is deployed again in a running server answers with its own texts. The server keeps the
     * messages of a package for the whole JVM, and what is put there first stays: a copy that was deployed first had
     * put its own there, and a newer copy then answered with the texts of the older one, with nothing where a text
     * was new, and its pages showed the names of the texts in the place of the texts.
     *
     * A request also made the server keep such a set of messages for every language that it named, whether there is
     * a translation for it or not, pushing the ones in use out.
     */
    @Test
    public void testMessagesAreThoseOfTheCopyThatIsDeployed() throws Exception {
        // What an earlier copy of the web application has left in the server
        File earlier = new File(getTemporaryDirectory(), "earlier-copy");
        File bundle = new File(earlier, PACKAGE.replace('.', '/') + "/LocalStrings.properties");
        Assert.assertTrue(bundle.getParentFile().mkdirs());
        addDeleteOnTearDown(earlier);
        Files.writeString(bundle.toPath(), "manager2.notFound=A text of the copy that was deployed before\n");
        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        try (URLClassLoader loader = new URLClassLoader(new URL[] { earlier.toURI().toURL() }, null)) {
            thread.setContextClassLoader(loader);
            Assert.assertEquals("This test needs a JVM in which the web application has not run, and without its " +
                    "classes on the class path", "A text of the copy that was deployed before",
                    StringManager.getManager(PACKAGE).getString("manager2.notFound"));
        } finally {
            thread.setContextClassLoader(original);
        }

        setup(false);

        SimpleHttpClient client = new TestClient();
        client.setPort(getPort());
        client.connect();
        String token = loginAndGetToken(client, "manager1");

        // A text that the earlier copy had as well, and one that it did not have
        request(client, "GET", MANAGER2 + "/api/nothing-here", null, null, 404);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"message\":\"Not found\""));
        request(client, "POST", MANAGER2 + "/api/apps/nosuchapp/start?path=%2Fnosuchapp", token, "{}", 404);
        Assert.assertTrue(client.getResponseBody(),
                client.getResponseBody().contains("There is no application [/nosuchapp] on this host."));
        // The texts of the pages
        requestRaw(client, "GET", MANAGER2 + "/i18n", 200);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"manager2.ui.shell.logout\":\""));

        // Languages that there is no translation for
        request(client, "GET", MANAGER2 + "/api/info", null, null, "xx-XX, yy;q=0.9, zz-ZZ;q=0.8, tlh;q=0.7", 200);
        request(client, "GET", MANAGER2 + "/i18n", null, null, "xx-XX, yy;q=0.9, zz-ZZ;q=0.8, tlh;q=0.7", 200);
        Assert.assertTrue(client.getResponseBody(), client.getResponseBody().contains("\"manager2.ui.shell.logout\":\""));
        Field managers = StringManager.class.getDeclaredField("managers");
        managers.setAccessible(true);
        Map<?,?> kept = (Map<?,?>) ((Map<?,?>) managers.get(null)).get(PACKAGE);
        // What this test has put there itself, and nothing that the web application added
        Assert.assertEquals(String.valueOf(kept.keySet()), 1, kept.size());

        client.disconnect();
    }
}
