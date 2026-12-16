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
package org.apache.tomcat.websocket.server;

import org.junit.Test;

import org.easymock.EasyMock;

public class TestWsWriteTimeout {

    /*
     * A write with an extreme timeout has an expiry time that is as far ahead of the current time as it is possible to
     * be. If such a write starts after the timeout check has read the current time, the check must not treat the write
     * as timed out.
     */
    @Test
    public void testWriteWithExtremeTimeoutStartedDuringCheck() {
        WsRemoteEndpointImplServer endpoint = EasyMock.createStrictMock(WsRemoteEndpointImplServer.class);
        EasyMock.expect(Long.valueOf(endpoint.getTimeoutExpiry())).andStubAnswer(() -> {
            // Make sure the clock has moved on from any earlier reading
            long start = System.nanoTime();
            while (System.nanoTime() - start <= 0) {
                // Spin. The wait is at most one tick of the clock.
            }
            long expiry = System.nanoTime() + Long.MAX_VALUE;
            // Long.MAX_VALUE is reserved for no timeout
            return Long.valueOf(expiry == Long.MAX_VALUE ? expiry - 1 : expiry);
        });
        // Any call to onTimeout() is unexpected and fails the test
        EasyMock.replay(endpoint);

        WsWriteTimeout wsWriteTimeout = new WsWriteTimeout();
        wsWriteTimeout.register(endpoint);
        try {
            wsWriteTimeout.backgroundProcess();
        } finally {
            wsWriteTimeout.unregister(endpoint);
        }
        EasyMock.verify(endpoint);
    }
}
