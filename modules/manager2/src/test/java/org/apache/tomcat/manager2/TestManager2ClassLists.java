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
import java.io.IOException;
import java.lang.reflect.Modifier;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.ResourceBundle;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.LifecycleListener;
import org.apache.catalina.Loader;
import org.apache.catalina.Manager;
import org.apache.catalina.Realm;
import org.apache.catalina.SessionIdGenerator;
import org.apache.catalina.Valve;
import org.apache.catalina.WebResourceRoot;
import org.apache.catalina.ha.CatalinaCluster;
import org.apache.catalina.ha.ClusterDeployer;
import org.apache.catalina.ha.ClusterListener;
import org.apache.catalina.startup.LoggingBaseTest;
import org.apache.catalina.storeconfig.StoreConfigLifecycleListener;
import org.apache.catalina.tribes.Channel;
import org.apache.catalina.tribes.ChannelInterceptor;
import org.apache.catalina.tribes.ChannelReceiver;
import org.apache.catalina.tribes.ChannelSender;
import org.apache.catalina.tribes.MembershipService;
import org.apache.catalina.tribes.transport.MultiPointSender;
import org.apache.coyote.UpgradeProtocol;
import org.apache.tomcat.util.http.CookieProcessor;

/**
 * The Configuration page offers the classes of Tomcat that can be added as lists, which are written by hand. This test
 * compares them with the classes that Tomcat has: a new valve or listener is either offered, or is named here with the
 * reason why it is not.
 */
public class TestManager2ClassLists {

    /** What a class has to be, by the types that the page has a list for. Two lists can be of the same kind. */
    private static final Map<Class<?>,List<String>> KINDS = new LinkedHashMap<>();
    static {
        KINDS.put(Valve.class, List.of("valve", "clusterValve"));
        KINDS.put(LifecycleListener.class, List.of("listener"));
        KINDS.put(Realm.class, List.of("realm"));
        KINDS.put(Manager.class, List.of("manager", "clusterManager"));
        KINDS.put(SessionIdGenerator.class, List.of("sessionIdGenerator"));
        KINDS.put(WebResourceRoot.class, List.of("resources"));
        KINDS.put(Loader.class, List.of("loader"));
        KINDS.put(CookieProcessor.class, List.of("cookieProcessor"));
        KINDS.put(UpgradeProtocol.class, List.of("upgradeProtocol"));
        KINDS.put(CatalinaCluster.class, List.of("cluster"));
        KINDS.put(ClusterListener.class, List.of("clusterListener"));
        KINDS.put(ClusterDeployer.class, List.of("deployer"));
        KINDS.put(Channel.class, List.of("channel"));
        KINDS.put(MembershipService.class, List.of("membership"));
        KINDS.put(ChannelSender.class, List.of("sender"));
        KINDS.put(ChannelReceiver.class, List.of("receiver"));
        KINDS.put(MultiPointSender.class, List.of("transport"));
        KINDS.put(ChannelInterceptor.class, List.of("interceptor"));
    }

    /** The classes that the page does not offer, by what they are. */
    private static final Map<Class<?>,Set<String>> LEFT_OUT = new LinkedHashMap<>();
    static {
        LEFT_OUT.put(Valve.class, Set.of(
                // It does not start before it knows its filter, which it cannot be told when it is added.
                "org.apache.catalina.valves.FilterValve"));
        LEFT_OUT.put(LifecycleListener.class, Set.of(
                // Tomcat adds these to its components itself.
                "org.apache.catalina.core.NamingContextListener", "org.apache.catalina.startup.ContextConfig",
                "org.apache.catalina.startup.EngineConfig", "org.apache.catalina.startup.HostConfig",
                // Only for a Tomcat that is started by an application
                "org.apache.catalina.startup.Tomcat$DefaultWebXmlListener",
                "org.apache.catalina.startup.Tomcat$FixContextListener"));
        LEFT_OUT.put(ClusterListener.class, Set.of(
                // It is added as the deployer of the cluster.
                "org.apache.catalina.ha.deploy.FarmWarDeployer"));
        LEFT_OUT.put(ChannelInterceptor.class, Set.of(
                // The two ends of the chain that the interceptors are put into
                "org.apache.catalina.tribes.group.ChannelCoordinator",
                "org.apache.catalina.tribes.group.GroupChannel"));
    }


    @Test
    public void testEveryClassOfTomcatIsOfferedOrLeftOutOnPurpose() throws Exception {
        Map<String,Set<String>> lists = lists();
        Set<String> all = classesOfTomcat();
        List<String> wrong = new ArrayList<>();
        Set<String> checked = new TreeSet<>();
        for (Map.Entry<Class<?>,List<String>> kind : KINDS.entrySet()) {
            Set<String> offered = new TreeSet<>();
            for (String type : kind.getValue()) {
                checked.add(type);
                Assert.assertTrue("The page has no list for " + type, lists.containsKey(type));
                offered.addAll(lists.get(type));
            }
            Set<String> there = new TreeSet<>();
            for (String name : all) {
                if (canBeAdded(name, kind.getKey())) {
                    there.add(name);
                }
            }
            Set<String> expected = new TreeSet<>(there);
            expected.removeAll(LEFT_OUT.getOrDefault(kind.getKey(), Set.of()));
            if (!expected.equals(offered)) {
                Set<String> missing = new TreeSet<>(expected);
                missing.removeAll(offered);
                Set<String> gone = new TreeSet<>(offered);
                gone.removeAll(expected);
                wrong.add(kind.getValue() + ": not offered " + missing + ", offered and not there " + gone);
            }
            for (String name : LEFT_OUT.getOrDefault(kind.getKey(), Set.of())) {
                if (!there.contains(name)) {
                    wrong.add("Left out and not there: " + name);
                }
            }
        }
        Assert.assertEquals("Lists that this test knows nothing of", checked, new TreeSet<>(lists.keySet()));
        Assert.assertTrue(String.join("\n", wrong), wrong.isEmpty());
    }


    @Test
    public void testEveryClassThatIsOfferedHasADescription() throws Exception {
        Set<String> messages = ResourceBundle
                .getBundle(Constants.Package + ".LocalStrings", Locale.ROOT, getClass().getClassLoader()).keySet();
        Set<String> described = new TreeSet<>();
        for (String key : messages) {
            if (key.startsWith("manager2.ui.class.")) {
                described.add(key.substring("manager2.ui.class.".length()));
            }
        }
        Set<String> offered = new TreeSet<>();
        for (Set<String> names : lists().values()) {
            for (String name : names) {
                offered.add(name.substring(name.lastIndexOf('.') + 1));
            }
        }
        Assert.assertEquals(offered, described);
    }


    /** The lists of the page: the names of the classes, by the type of the component. */
    private static Map<String,Set<String>> lists() throws IOException {
        File webapp = Manager2WebappTestBase.webappUnderTest(LoggingBaseTest.getBuildDirectory());
        String script;
        if (webapp.isDirectory()) {
            script = Files.readString(webapp.toPath().resolve("js/pages/configclasses.js"), StandardCharsets.UTF_8);
        } else {
            try (FileSystem war = FileSystems.newFileSystem(webapp.toPath(), (ClassLoader) null)) {
                script = Files.readString(war.getPath("/js/pages/configclasses.js"), StandardCharsets.UTF_8);
            }
        }
        Map<String,Set<String>> lists = new LinkedHashMap<>();
        Matcher list = Pattern.compile("(?ms)^  (\\w+): \\[\\R(.*?)^  \\],$").matcher(script);
        while (list.find()) {
            Set<String> names = new LinkedHashSet<>();
            Matcher name = Pattern.compile("'(org\\.apache\\.[\\w.$]+)'").matcher(list.group(2));
            while (name.find()) {
                Assert.assertTrue("Twice in the list for " + list.group(1) + ": " + name.group(1),
                        names.add(name.group(1)));
            }
            lists.put(list.group(1), names);
        }
        return lists;
    }


    private static boolean canBeAdded(String name, Class<?> kind) throws ClassNotFoundException {
        Class<?> found = Class.forName(name, false, TestManager2ClassLists.class.getClassLoader());
        if (!kind.isAssignableFrom(found) || Modifier.isAbstract(found.getModifiers()) ||
                !Modifier.isPublic(found.getModifiers())) {
            return false;
        }
        try {
            found.getConstructor();
            return true;
        } catch (NoSuchMethodException e) {
            return false;
        }
    }


    /** The names of the classes in the JAR files, or in the folder, that the kinds of components come from. */
    private static Set<String> classesOfTomcat() throws IOException, URISyntaxException {
        Set<Path> places = new LinkedHashSet<>();
        places.add(placeOf(StoreConfigLifecycleListener.class));
        for (Class<?> kind : KINDS.keySet()) {
            places.add(placeOf(kind));
        }
        Set<String> names = new TreeSet<>();
        for (Path place : places) {
            if (Files.isDirectory(place)) {
                addClasses(place, names);
            } else {
                try (FileSystem jar = FileSystems.newFileSystem(place, (ClassLoader) null)) {
                    addClasses(jar.getPath("/"), names);
                }
            }
        }
        Assert.assertTrue("Only " + names.size() + " classes in " + places, names.size() > 500);
        return names;
    }


    private static Path placeOf(Class<?> known) throws URISyntaxException {
        return Path.of(known.getProtectionDomain().getCodeSource().getLocation().toURI());
    }


    private static void addClasses(Path root, Set<String> names) throws IOException {
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                String name = root.relativize(file).toString().replace(File.separatorChar, '/');
                // The packages of the kinds, without the tasks for Ant: these need Ant.
                if (name.endsWith(".class") && !name.startsWith("org/apache/catalina/ant/") &&
                        (name.startsWith("org/apache/catalina/") || name.startsWith("org/apache/coyote/") ||
                                name.startsWith("org/apache/tomcat/util/http/"))) {
                    names.add(name.substring(0, name.length() - ".class".length()).replace('/', '.'));
                }
            }
        }
    }
}
