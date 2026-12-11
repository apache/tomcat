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

import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.AccessLog;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;

/**
 * Test case for {@link AccessLogAdapter}.
 */
public class TestAccessLogAdapter {

    @Test
    public void testLogIsolatesFailingDelegate() {
        AtomicInteger failingCalls = new AtomicInteger();
        AtomicInteger successfulCalls = new AtomicInteger();

        AccessLog failingLog = new AccessLog() {

            @Override
            public void log(Request request, Response response, long time) {
                failingCalls.incrementAndGet();
                throw new IllegalStateException("Test failure");
            }

            @Override
            public void setRequestAttributesEnabled(boolean requestAttributesEnabled) {
                // NOOP
            }

            @Override
            public boolean getRequestAttributesEnabled() {
                return false;
            }
        };

        AccessLog successfulLog = new AccessLog() {

            @Override
            public void log(Request request, Response response, long time) {
                successfulCalls.incrementAndGet();
            }

            @Override
            public void setRequestAttributesEnabled(boolean requestAttributesEnabled) {
                // NOOP
            }

            @Override
            public boolean getRequestAttributesEnabled() {
                return false;
            }
        };

        AccessLogAdapter adapter = new AccessLogAdapter(failingLog);
        adapter.add(successfulLog);

        // The failure of one access log must not prevent the remaining access
        // logs from logging the request and must not propagate to the caller
        adapter.log(null, null, 0L);

        Assert.assertEquals(1, failingCalls.get());
        Assert.assertEquals(1, successfulCalls.get());
    }

    @Test
    public void testLogIsolatesFailingDelegateAtEnd() {
        AtomicInteger successfulCalls = new AtomicInteger();

        AccessLog successfulLog = new AccessLog() {

            @Override
            public void log(Request request, Response response, long time) {
                successfulCalls.incrementAndGet();
            }

            @Override
            public void setRequestAttributesEnabled(boolean requestAttributesEnabled) {
                // NOOP
            }

            @Override
            public boolean getRequestAttributesEnabled() {
                return false;
            }
        };

        AccessLog failingLog = new AccessLog() {

            @Override
            public void log(Request request, Response response, long time) {
                throw new IllegalStateException("Test failure");
            }

            @Override
            public void setRequestAttributesEnabled(boolean requestAttributesEnabled) {
                // NOOP
            }

            @Override
            public boolean getRequestAttributesEnabled() {
                return false;
            }
        };

        AccessLogAdapter adapter = new AccessLogAdapter(successfulLog);
        adapter.add(failingLog);

        adapter.log(null, null, 0L);

        Assert.assertEquals(1, successfulCalls.get());
    }

    @Test
    public void testVirtualMachineErrorPropagates() {
        AccessLog failingLog = new AccessLog() {

            @Override
            public void log(Request request, Response response, long time) {
                throw new OutOfMemoryError("Test");
            }

            @Override
            public void setRequestAttributesEnabled(boolean requestAttributesEnabled) {
                // NOOP
            }

            @Override
            public boolean getRequestAttributesEnabled() {
                return false;
            }
        };

        AccessLogAdapter adapter = new AccessLogAdapter(failingLog);

        try {
            adapter.log(null, null, 0L);
            Assert.fail("Expected OutOfMemoryError");
        } catch (OutOfMemoryError e) {
            // VirtualMachineErrors must not be swallowed by the isolation
        }
    }
}
