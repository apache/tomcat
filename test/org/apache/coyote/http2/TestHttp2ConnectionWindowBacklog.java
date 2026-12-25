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
package org.apache.coyote.http2;

import jakarta.servlet.ServletConnection;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.util.net.SocketWrapperBase;
import org.easymock.EasyMock;

/*
 * Deterministic accounting test for the connection window backlog (no network, no threads).
 *
 * Connection window credit granted by the client must always end up either in the connection window or in a
 * stream's connection allocation (made or already consumed). The test drives Http2UpgradeHandler directly:
 *
 * 1. stream 1 uses the whole initial 65535 byte connection window;
 * 2. streams 3 and 5 each request 8192 bytes and are placed in the backlog;
 * 3. WINDOW_UPDATE(0, 1024): smaller than the backlog, so releaseBackLog() allocates 1024 to stream 3;
 * 4. WINDOW_UPDATE(0, 20000): larger than the remaining backlog, so releaseBackLog() clears the whole backlog.
 *
 * Demonstration: the writer for stream 3 has not yet consumed its 1024 allocation before step 4 (the normal
 * situation when two updates are processed before the container thread wakes up).
 * Control: the writer for stream 3 consumes its 1024 allocation between step 3 and step 4.
 */
public class TestHttp2ConnectionWindowBacklog {

    private static final int INITIAL = 65535;
    private static final int FIRST_UPDATE = 1024;
    private static final int SECOND_UPDATE = 20000;

    @Test
    public void testClearBacklogKeepsUnconsumedAllocation() throws Exception {
        doTest(false);
    }

    @Test
    public void testClearBacklogAfterAllocationConsumed() throws Exception {
        doTest(true);
    }

    private void doTest(boolean consumeBetweenUpdates) throws Exception {
        Http2UpgradeHandler handler = createHandler();
        Stream s1 = createOpenStream(handler, 1);
        Stream s3 = createOpenStream(handler, 3);
        Stream s5 = createOpenStream(handler, 5);

        Assert.assertEquals(INITIAL, handler.reserveWindowSize(s1, INITIAL, false));
        Assert.assertEquals(0, handler.reserveWindowSize(s3, 8192, false));
        Assert.assertEquals(0, handler.reserveWindowSize(s5, 8192, false));

        handler.incrementWindowSize(FIRST_UPDATE);
        Assert.assertEquals(FIRST_UPDATE, s3.getConnectionAllocationMade());
        Assert.assertEquals(0, s5.getConnectionAllocationMade());

        long consumed = INITIAL;
        if (consumeBetweenUpdates) {
            // The writer for stream 3 wakes up and takes its allocation
            consumed += handler.reserveWindowSize(s3, 8192, false);
        }

        handler.incrementWindowSize(SECOND_UPDATE);

        long accounted = consumed + s1.getConnectionAllocationMade() + s3.getConnectionAllocationMade() +
                s5.getConnectionAllocationMade() + handler.getWindowSize();
        long granted = (long) INITIAL + FIRST_UPDATE + SECOND_UPDATE;
        Assert.assertEquals("connection window credit lost or created: stream 3 made=" +
                s3.getConnectionAllocationMade() + ", stream 5 made=" + s5.getConnectionAllocationMade() +
                ", connection window=" + handler.getWindowSize(), granted, accounted);
    }

    private static Http2UpgradeHandler createHandler() {
        SocketWrapperBase<?> socket = EasyMock.createNiceMock(SocketWrapperBase.class);
        ServletConnection connection = EasyMock.createNiceMock(ServletConnection.class);
        EasyMock.expect(socket.getServletConnection("h2c", "")).andStubReturn(connection);
        EasyMock.expect(connection.getConnectionId()).andStubReturn("0");
        EasyMock.replay(socket, connection);
        return new Http2UpgradeHandler(new Http2Protocol(), null, null, socket);
    }

    private static Stream createOpenStream(Http2UpgradeHandler handler, int id) {
        Stream s = new Stream(Integer.valueOf(id), handler);
        // IDLE -> OPEN so that the stream may write
        s.state.receivedStartOfHeaders();
        return s;
    }
}
