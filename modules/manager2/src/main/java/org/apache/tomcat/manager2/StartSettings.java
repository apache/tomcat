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

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import org.apache.catalina.Lifecycle;
import org.apache.catalina.connector.Connector;


/**
 * The settings that Tomcat reads only when something starts. A change of one of them is stored in the component, and
 * nothing else happens: the port stays open with the queue it has, the threads keep their priority. Without a note the
 * page would say that such a change is in use.
 * <p>
 * The list was made by looking at what reads each setting that the Configuration page can change. A setting is on it
 * when only the code of a start does, or when what is read then is kept (the connection to a directory, the filters of
 * a connector that are used again and again).
 * <p>
 * Tomcat does not tell this at run time: the descriptors of its components have no place for it. So the list has to
 * follow the code. Whoever changes when a component reads a setting has to look here as well. A setting that is not on
 * the list has no note, and that includes the settings of components that are not a part of Tomcat.
 */
final class StartSettings {

    /**
     * The smallest restart after which a setting is used. The page has a text for each.
     */
    enum UsedAfter {
        /** Tomcat itself. Starting the component again is not enough, or it cannot be done. */
        TOMCAT,
        /** The component that has the setting. */
        COMPONENT,
        /** The application that the component belongs to. */
        APPLICATION,
        /** The cluster that the component belongs to. */
        CLUSTER,
        /** The component, or without any restart the next log file. */
        LOG_FILE
    }


    private record Settings(UsedAfter usedAfter, Set<String> names) {
    }


    private static final Settings RANDOM_OF_A_VALVE = new Settings(UsedAfter.COMPONENT,
            Set.of("secureRandomAlgorithm", "secureRandomClass", "secureRandomProvider"));

    private static final Settings BACKGROUND = new Settings(UsedAfter.COMPONENT, Set.of("backgroundProcessorDelay"));

    /**
     * By the name of the class, since the cluster is an optional part of Tomcat. The settings of a class are those of
     * the classes that extend it as well.
     */
    private static final Map<String,List<Settings>> SETTINGS = Map.ofEntries(
            Map.entry("org.apache.catalina.core.StandardServer",
                    List.of(new Settings(UsedAfter.TOMCAT, Set.of("port", "portOffset", "address")))),
            // Every application takes the route of its engine when it starts.
            Map.entry("org.apache.catalina.core.StandardEngine",
                    List.of(BACKGROUND, new Settings(UsedAfter.COMPONENT, Set.of("jvmRoute")))),
            // An application keeps the work folder that it got from its host at its first start.
            Map.entry("org.apache.catalina.core.StandardHost",
                    List.of(BACKGROUND, new Settings(UsedAfter.COMPONENT, Set.of("createDirs", "deployOnStartup")),
                            new Settings(UsedAfter.TOMCAT, Set.of("workDir")))),
            // The last ones are read when the application is made, or by the loader, which an application keeps.
            Map.entry("org.apache.catalina.core.StandardContext",
                    List.of(new Settings(UsedAfter.APPLICATION, Set.of("altDDName", "antiResourceLocking",
                            "backgroundProcessorDelay", "clearReferencesRmiTargets", "clearReferencesStopThreads",
                            "clearReferencesStopTimerThreads", "clearReferencesThreadLocals", "cookies",
                            "defaultWebXml", "docBase", "ignoreAnnotations", "logEffectiveWebXml",
                            "parallelAnnotationScanning", "privileged", "tldValidation", "unpackWAR", "useNaming",
                            "workDir", "xmlNamespaceAware", "xmlValidation")),
                            new Settings(UsedAfter.TOMCAT, Set.of("defaultContextXml", "delegate", "override")))),
            Map.entry("org.apache.catalina.loader.WebappLoader",
                    List.of(new Settings(UsedAfter.APPLICATION, Set.of("delegate", "jakartaConverter",
                            "loaderClass")))),
            Map.entry("org.apache.catalina.session.ManagerBase",
                    List.of(new Settings(UsedAfter.APPLICATION, Set.of("secureRandomAlgorithm", "secureRandomClass",
                            "secureRandomProvider")))),
            Map.entry("org.apache.catalina.core.StandardThreadExecutor",
                    List.of(new Settings(UsedAfter.COMPONENT, Set.of("daemon", "maxQueueSize", "namePrefix",
                            "threadPriority")))),
            Map.entry("org.apache.catalina.authenticator.AuthenticatorBase", List.of(RANDOM_OF_A_VALVE)),
            Map.entry("org.apache.catalina.valves.AccessLogValve",
                    List.of(new Settings(UsedAfter.LOG_FILE, Set.of("directory", "encoding", "prefix",
                            "renameOnRotate", "suffix")))),
            // Requests that are being served would lose the semaphore, so not the valve alone.
            Map.entry("org.apache.catalina.valves.SemaphoreValve",
                    List.of(new Settings(UsedAfter.TOMCAT, Set.of("concurrency", "fairness")))),
            Map.entry("org.apache.catalina.realm.UserDatabaseRealm",
                    List.of(new Settings(UsedAfter.COMPONENT, Set.of("localJndiResource", "resourceName")))),
            Map.entry("org.apache.catalina.realm.DataSourceRealm",
                    List.of(new Settings(UsedAfter.COMPONENT, Set.of("roleNameCol", "userCredCol", "userNameCol",
                            "userRoleTable", "userTable")))),
            // Its connection to the directory stays open.
            Map.entry("org.apache.catalina.realm.JNDIRealm",
                    List.of(new Settings(UsedAfter.COMPONENT, Set.of("alternateURL", "authentication",
                            "connectionName", "connectionPassword", "connectionTimeout", "connectionURL",
                            "contextFactory", "protocol", "referrals")))),
            // Started again, it would have the users of both files.
            Map.entry("org.apache.catalina.realm.MemoryRealm",
                    List.of(new Settings(UsedAfter.TOMCAT, Set.of("pathname")))),
            Map.entry("org.apache.catalina.ha.tcp.SimpleTcpCluster",
                    List.of(new Settings(UsedAfter.CLUSTER, Set.of("channelStartOptions", "clusterName")))),
            Map.entry("org.apache.catalina.ha.session.BackupManager",
                    List.of(new Settings(UsedAfter.APPLICATION, Set.of("accessTimeout", "rpcTimeout",
                            "terminateOnStartFailure")))),
            Map.entry("org.apache.catalina.ha.authenticator.ClusterSingleSignOn",
                    List.of(new Settings(UsedAfter.COMPONENT, Set.of("accessTimeout", "rpcTimeout",
                            "terminateOnStartFailure")))),
            Map.entry("org.apache.catalina.ha.deploy.FarmWarDeployer",
                    List.of(new Settings(UsedAfter.CLUSTER, Set.of("watchDir", "watchEnabled")))),
            Map.entry("org.apache.catalina.tribes.group.GroupChannel",
                    List.of(new Settings(UsedAfter.CLUSTER, Set.of("heartbeat", "heartbeatSleeptime", "jmxDomain",
                            "jmxPrefix", "name", "optionCheck")))),
            Map.entry("org.apache.catalina.tribes.membership.McastService",
                    List.of(new Settings(UsedAfter.CLUSTER, Set.of("address", "dropTime", "frequency",
                            "localLoopbackDisabled", "port", "recoveryEnabled", "recoverySleepTime", "soTimeout",
                            "ttl")))),
            Map.entry("org.apache.catalina.tribes.transport.ReceiverBase",
                    List.of(new Settings(UsedAfter.CLUSTER, Set.of("address", "autoBind", "maxThreads", "minThreads",
                            "port", "udpPort")))),
            Map.entry("org.apache.catalina.tribes.group.interceptors.MessageDispatchInterceptor",
                    List.of(new Settings(UsedAfter.CLUSTER, Set.of("keepAliveTime", "maxSpareThreads",
                            "maxThreads")))));

    /**
     * What a connector reads when it opens its port. The filters for the body of a request, with the size that they
     * read and drop, and the buffers for AJP packets are used again for as long as the port is open.
     */
    private static final Set<String> OPENING_THE_PORT =
            Set.of("acceptCount", "address", "maxSwallowSize", "packetSize", "port", "portOffset");

    private static final Set<String> STARTING_A_CONNECTOR = Set.of("secretRequired", "threadPriority");


    private StartSettings() {
        // Only static methods
    }


    /**
     * After which restart a new value of the setting is used.
     *
     * @return the restart, or {@code null} for a setting whose new value is used at once
     */
    static UsedAfter usedAfter(Object component, String name) {
        if (component instanceof Connector connector) {
            if (OPENING_THE_PORT.contains(name)) {
                return keepsItsPort(connector) ? UsedAfter.TOMCAT : UsedAfter.COMPONENT;
            }
            return STARTING_A_CONNECTOR.contains(name) ? UsedAfter.COMPONENT : null;
        }
        for (Class<?> type = component.getClass(); type != null; type = type.getSuperclass()) {
            for (Settings settings : SETTINGS.getOrDefault(type.getName(), List.of())) {
                if (settings.names().contains(name)) {
                    return settings.usedAfter();
                }
            }
        }
        return null;
    }


    /**
     * Whether the change of the setting has to wait for a restart now. A component that does not run uses its settings
     * when it is started, and nobody expects them to be in use before.
     */
    static UsedAfter waitsFor(Object component, String name) {
        UsedAfter usedAfter = usedAfter(component, name);
        if (usedAfter != UsedAfter.TOMCAT && component instanceof Lifecycle lifecycle &&
                !lifecycle.getState().isAvailable()) {
            return null;
        }
        return usedAfter;
    }


    /**
     * Whether the connector has a port open that a stop of the connector does not close: by default it opens the port
     * when it is made, and closes it when Tomcat ends.
     */
    private static boolean keepsItsPort(Connector connector) {
        // The connector has the text that was set, and nothing when it has the default.
        return connector.getLocalPort() > 0 && !"false".equals(connector.getProperty("bindOnInit"));
    }


    /** The settings with a note, by the name of their class. For the tests. */
    static Map<String,Set<String>> all() {
        Map<String,Set<String>> all = new TreeMap<>();
        SETTINGS.forEach((type, list) -> {
            Set<String> names = new TreeSet<>();
            list.forEach(settings -> names.addAll(settings.names()));
            all.put(type, names);
        });
        return all;
    }
}
