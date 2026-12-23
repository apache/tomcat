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
package org.apache.tomcat.unittest;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Filter;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * Collects what a class logs at one level and keeps it out of the output of the test. A logger only passes a message to
 * its filter if its level permits that message, so the level is changed, until the capture is closed, if the logging
 * configuration does not permit it.
 */
public final class TesterLogCapture implements Filter, AutoCloseable {

    private final Logger logger;
    private final Level level;
    private final Filter previousFilter;
    private final Level previousLevel;
    private final List<String> messages = new CopyOnWriteArrayList<>();
    private final List<Throwable> throwables = new CopyOnWriteArrayList<>();


    /**
     * Starts to collect the messages. The capture must be closed to restore the logger.
     *
     * @param source The class that logs the messages
     * @param level  The level of the messages to collect
     */
    public TesterLogCapture(Class<?> source, Level level) {
        this.logger = Logger.getLogger(source.getName());
        this.level = level;
        this.previousFilter = logger.getFilter();
        this.previousLevel = logger.getLevel();
        logger.setFilter(this);
        if (!logger.isLoggable(level)) {
            logger.setLevel(level);
        }
    }


    @Override
    public boolean isLoggable(LogRecord record) {
        if (record.getLevel() != level) {
            return true;
        }
        messages.add(record.getMessage());
        if (record.getThrown() != null) {
            throwables.add(record.getThrown());
        }
        return false;
    }


    /**
     * @return The messages collected so far, in the order in which they were logged
     */
    public List<String> getMessages() {
        return messages;
    }


    /**
     * @return The exceptions that were logged with the messages collected so far
     */
    public List<Throwable> getThrowables() {
        return throwables;
    }


    @Override
    public void close() {
        logger.setLevel(previousLevel);
        logger.setFilter(previousFilter);
    }
}
