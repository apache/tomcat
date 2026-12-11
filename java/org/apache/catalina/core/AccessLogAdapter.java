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
package org.apache.catalina.core;

import java.util.Arrays;
import java.util.Objects;

import org.apache.catalina.AccessLog;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;
import org.apache.tomcat.util.ExceptionUtils;
import org.apache.tomcat.util.res.StringManager;

/**
 * A helper class that wraps several AccessLog instances.
 */
public class AccessLogAdapter implements AccessLog {

    /**
     * The string resources for this package.
     */
    protected static final StringManager sm = StringManager.getManager(AccessLogAdapter.class);

    private static final Log log = LogFactory.getLog(AccessLogAdapter.class);

    private AccessLog[] logs;

    /**
     * Constructs a new adapter wrapping a single access log.
     *
     * @param log The access log to wrap
     */
    public AccessLogAdapter(AccessLog log) {
        Objects.requireNonNull(log);
        logs = new AccessLog[] { log };
    }

    /**
     * Adds an access log to this adapter.
     *
     * @param log The access log to add
     */
    public void add(AccessLog log) {
        Objects.requireNonNull(log);
        AccessLog[] newArray = Arrays.copyOf(logs, logs.length + 1);
        newArray[newArray.length - 1] = log;
        logs = newArray;
    }

    @Override
    public void log(Request request, Response response, long time) {
        for (AccessLog accessLog : logs) {
            try {
                accessLog.log(request, response, time);
            } catch (Throwable t) {
                ExceptionUtils.handleThrowable(t);
                // Isolate the failure so that one failing access log does not
                // prevent the remaining access logs from logging the request
                // and does not escalate the failure into request processing
                log.error(sm.getString("accessLogAdapter.logException",
                        accessLog.getClass().getName()), t);
            }
        }
    }

    /**
     * This method is a NO-OP. Each wrapped AccessLog instance maintains its own
     * <code>requestAttributesEnabled</code> setting, so a single value cannot be applied to all of the wrapped
     * instances.
     *
     * @param requestAttributesEnabled Ignored
     */
    @Override
    public void setRequestAttributesEnabled(boolean requestAttributesEnabled) {
        // NOOP
    }

    @Override
    public boolean getRequestAttributesEnabled() {
        for (AccessLog accessLog : logs) {
            // Return true if any AccessLog is going to use the attributes
            if (accessLog.getRequestAttributesEnabled()) {
                return true;
            }
        }
        return false;
    }
}
