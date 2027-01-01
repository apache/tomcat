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

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import javax.management.ListenerNotFoundException;
import javax.management.Notification;
import javax.management.NotificationEmitter;
import javax.management.NotificationListener;

import org.apache.catalina.Container;
import org.apache.catalina.ContainerEvent;
import org.apache.catalina.ContainerListener;
import org.apache.catalina.Context;
import org.apache.catalina.Host;
import org.apache.catalina.LifecycleState;


/**
 * Remembers which applications of a host did not start. Tomcat does not: an application that does not start is stopped
 * right away, and from then on it looks like one that somebody has stopped.
 * <p>
 * An application says that it failed with a notification. It is listened to on the application itself. A lifecycle
 * listener would hear of it as well, but the listeners of an application are written to <code>server.xml</code> when
 * the configuration is saved, and this one has no place there.
 */
final class StartFailures implements ContainerListener, NotificationListener {


    private static final String STARTING = "j2ee.state.starting";
    private static final String RUNNING = "j2ee.state.running";
    private static final String FAILED = "j2ee.object.failed";

    private final Host host;

    private final Set<Container> failed = ConcurrentHashMap.newKeySet();


    StartFailures(Host host) {
        this.host = host;
    }


    /**
     * Start to listen to the applications of the host, the ones it has and the ones it gets.
     */
    void watch() {
        // While the host or the server is starting nobody can have stopped one of the applications: one that is stopped
        // already did not start. Later on, that can no longer be told.
        boolean starting = isStarting(host) || isStarting(host.getParent());
        host.addContainerListener(this);
        for (Container application : host.findChildren()) {
            // Listened to first and looked at second: a failure in between is heard of, or seen.
            listenTo(application);
            if (starting && isStopped(application.getState())) {
                failed.add(application);
            }
        }
    }


    /**
     * Stop to listen. Without it the host would keep the classes of this web application after it was stopped.
     */
    void unwatch() {
        host.removeContainerListener(this);
        for (Container application : host.findChildren()) {
            forget(application);
        }
        failed.clear();
    }


    /**
     * Whether an application is not running because it did not start.
     *
     * @param application an application of the host
     *
     * @return {@code true} if the last start of the application is known to have failed
     */
    boolean isFailed(Container application) {
        LifecycleState state = application.getState();
        return LifecycleState.FAILED.equals(state) || !state.isAvailable() && failed.contains(application);
    }


    /**
     * The state of an application in the words of the API: {@code running}, {@code starting}, {@code failed} (it did
     * not start) or {@code stopped}.
     *
     * @param application an application of the host
     *
     * @return the state
     */
    String stateOf(Container application) {
        LifecycleState state = application.getState();
        if (state.isAvailable()) {
            return "running";
        }
        if (isFailed(application)) {
            return "failed";
        }
        return LifecycleState.STARTING_PREP.equals(state) ? "starting" : "stopped";
    }


    /**
     * The log file that has the reason why an application did not start, with the logging configuration that Tomcat
     * comes with: what goes wrong inside an application is in the log of its host, if the host has one, and what goes
     * wrong before that, such as a web.xml that cannot be read, is in the log of the server.
     *
     * @param host        the host of the application
     * @param application an application that did not start
     *
     * @return the name of the file, or {@code null} when there is none
     */
    static String log(Host host, Context application) {
        String log = application.getConfigured() ? LogsApiServlet.newestLog(host.getName() + ".") : null;
        return log != null ? log : LogsApiServlet.newestLog("catalina.");
    }


    @Override
    public void containerEvent(ContainerEvent event) {
        if (Container.ADD_CHILD_EVENT.equals(event.getType())) {
            // Sent before the application is started
            listenTo((Container) event.getData());
        } else if (Container.REMOVE_CHILD_EVENT.equals(event.getType())) {
            forget((Container) event.getData());
        }
    }


    @Override
    public void handleNotification(Notification notification, Object application) {
        switch (notification.getType()) {
            case FAILED -> failed.add((Container) application);
            case STARTING, RUNNING -> failed.remove(application);
            default -> {
                // An application that failed is stopped as well, which does not make it one that was stopped.
            }
        }
    }


    private void listenTo(Container application) {
        if (application instanceof NotificationEmitter emitter) {
            emitter.addNotificationListener(this, null, application);
        }
    }


    private void forget(Container application) {
        if (application instanceof NotificationEmitter emitter) {
            try {
                emitter.removeNotificationListener(this);
            } catch (ListenerNotFoundException e) {
                // Nothing to remove
            }
        }
        failed.remove(application);
    }


    private static boolean isStarting(Container container) {
        return container != null && (LifecycleState.STARTING_PREP.equals(container.getState()) ||
                LifecycleState.STARTING.equals(container.getState()));
    }


    private static boolean isStopped(LifecycleState state) {
        return switch (state) {
            case FAILED, STOPPING_PREP, STOPPING, STOPPED -> true;
            default -> false;
        };
    }
}
