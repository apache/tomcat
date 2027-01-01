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

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.apache.catalina.Container;
import org.apache.catalina.ContainerEvent;
import org.apache.catalina.ContainerListener;
import org.apache.catalina.Engine;
import org.apache.catalina.Host;


/**
 * Remembers which applications did not start, on every host of an engine: the hosts it has and the ones it gets.
 *
 * @see StartFailures
 */
final class EngineStartFailures implements ContainerListener {

    private final Engine engine;

    private final Map<Container, StartFailures> hosts = new ConcurrentHashMap<>();


    EngineStartFailures(Engine engine) {
        this.engine = engine;
    }


    /**
     * Start to listen to the applications of the hosts.
     */
    void watch() {
        engine.addContainerListener(this);
        for (Container host : engine.findChildren()) {
            listenTo(host);
        }
    }


    /**
     * Stop to listen. Without it the engine would keep the classes of this web application after it was stopped.
     */
    void unwatch() {
        engine.removeContainerListener(this);
        for (Container host : hosts.keySet()) {
            forget(host);
        }
    }


    /**
     * Whether an application is not running because it did not start.
     *
     * @param host        a host of the engine
     * @param application an application of that host
     *
     * @return {@code true} if the last start of the application is known to have failed
     */
    boolean isFailed(Host host, Container application) {
        StartFailures failures = hosts.get(host);
        return failures != null && failures.isFailed(application);
    }


    @Override
    public void containerEvent(ContainerEvent event) {
        if (Container.ADD_CHILD_EVENT.equals(event.getType())) {
            // Sent before the host is started
            listenTo((Container) event.getData());
        } else if (Container.REMOVE_CHILD_EVENT.equals(event.getType())) {
            forget((Container) event.getData());
        }
    }


    private void listenTo(Container host) {
        hosts.computeIfAbsent(host, h -> {
            StartFailures failures = new StartFailures((Host) h);
            failures.watch();
            return failures;
        });
    }


    private void forget(Container host) {
        StartFailures failures = hosts.remove(host);
        if (failures != null) {
            failures.unwatch();
        }
    }
}
