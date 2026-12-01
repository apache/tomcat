/*
 *  Licensed to the Apache Software Foundation (ASF) under one or more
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
package org.apache.tomcat.jdbc.pool.interceptor;

import java.util.HashMap;
import java.util.Map;
import java.util.logging.LogRecord;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import org.apache.tomcat.jdbc.pool.PoolProperties.InterceptorProperty;

/**
 * The statement cache and the statement finalizer read their boolean and integer properties with parsers that keep
 * the current value for an unrecognized value. Without a report such a typo is silent; every configuration mistake in
 * these interceptors must leave a warning naming the property, and for an invalid value the value that was kept,
 * without repeating the supplied value because it may be a credential.
 */
abstract class InterceptorPropertyWarningsBase {

    private static final class LogCapture extends org.apache.tomcat.jdbc.test.support.LogCapture {
        LogCapture() {
            super("interceptor-property-warning-canary", StatementCache.class, StatementCache.class,
                    StatementFinalizer.class, ResetAbandonedTimer.class);
        clear();
        }




        void assertWarnedKeeping(String property, String kept, String rejected) {
            for (LogRecord record : records.toArray(new LogRecord[0])) {
                String message = record.getMessage();
                if (message != null && message.contains("[" + property + "]") && message.contains("[" + kept + "]")
                        && !message.contains(rejected)) {
                    return;
                }
            }
            Assertions.fail("no warning named the [" + property + "] property, kept [" + kept +
                    "] and withheld [" + rejected + "]; records: " + records);
        }

        void assertWarnedWithoutValue(String property, String rejected) {
            for (LogRecord record : records.toArray(new LogRecord[0])) {
                String message = record.getMessage();
                if (message != null && message.contains("[" + property + "]") && !message.contains(rejected)) {
                    return;
                }
            }
            Assertions.fail("no warning named the [" + property + "] property and withheld [" + rejected +
                    "]; records: " + records);
        }


    }

    private static Map<String, InterceptorProperty> properties(String... namesAndValues) {
        Map<String, InterceptorProperty> properties = new HashMap<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            properties.put(namesAndValues[i], new InterceptorProperty(namesAndValues[i], namesAndValues[i + 1]));
        }
        return properties;
    }

    @Test
    void statementCacheWarnsAboutInvalidBooleanAndIntegerValues() {
        try (LogCapture log = new LogCapture()) {
            StatementCache cache = new StatementCache();
            cache.setProperties(properties("prepared", "yes", "callable", "1", "max", "many"));

            log.assertWarnedKeeping("prepared", "true", "yes");
            log.assertWarnedKeeping("callable", "false", "1");
            log.assertWarnedKeeping("max", "50", "many");
        }
    }

    @Test
    void statementFinalizerWarnsAboutAnInvalidTraceValue() {
        try (LogCapture log = new LogCapture()) {
            StatementFinalizer finalizer = new StatementFinalizer();
            finalizer.setProperties(properties("trace", "perhaps"));

            log.assertWarnedKeeping("trace", "false", "perhaps");
        }
    }

    @Test
    void statementCacheWarnsAboutAnUnknownProperty() {
        try (LogCapture log = new LogCapture()) {
            StatementCache cache = new StatementCache();
            cache.setProperties(properties("cachePrepared", "true"));

            log.assertWarnedWithoutValue("cachePrepared", "true");
        }
    }

    @Test
    void statementFinalizerWarnsAboutAnUnknownProperty() {
        try (LogCapture log = new LogCapture()) {
            StatementFinalizer finalizer = new StatementFinalizer();
            finalizer.setProperties(properties("cacheStatements", "true"));

            log.assertWarnedWithoutValue("cacheStatements", "true");
        }
    }

    @Test
    void resetAbandonedTimerWarnsAboutAnUnknownProperty() {
        try (LogCapture log = new LogCapture()) {
            ResetAbandonedTimer timer = new ResetAbandonedTimer();
            timer.setProperties(properties("resetOnRead", "true"));

            log.assertWarnedWithoutValue("resetOnRead", "true");
        }
    }

    @Test
    void aCredentialShapedPropertyValueIsNotWrittenToTheWarning() {
        try (LogCapture log = new LogCapture()) {
            StatementCache cache = new StatementCache();
            cache.setProperties(properties("password", "Sup3rSecret"));

            log.assertWarnedWithoutValue("password", "Sup3rSecret");
        }
    }
}
