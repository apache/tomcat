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
package org.apache.coyote.http2;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.Wrapper;
import org.apache.catalina.connector.Connector;
import org.apache.catalina.connector.CoyoteAdapter;
import org.apache.catalina.connector.Request;
import org.apache.catalina.core.StandardContext;
import org.apache.catalina.startup.Tomcat;
import org.apache.coyote.ActionCode;

/**
 * Tests a write error on a non-container thread that is reported after {@link CoyoteAdapter#service} has returned but
 * before the container thread has finished processing the stream.
 */
public class TestStreamProcessorAsyncErrorAfterService extends Http2TestBase {

    private final AtomicInteger onErrorCount = new AtomicInteger();
    private final AtomicInteger onCompleteCount = new AtomicInteger();
    private final AtomicInteger onTimeoutCount = new AtomicInteger();
    private final CountDownLatch onCompleteLatch = new CountDownLatch(1);


    @Test
    public void testWriteErrorAfterService() throws Exception {
        doTestWriteErrorAfterService(false);
    }


    @Test
    public void testWriteErrorThenCompleteAfterService() throws Exception {
        doTestWriteErrorAfterService(true);
    }


    private void doTestWriteErrorAfterService(boolean complete) throws Exception {
        enableHttp2();

        Tomcat tomcat = getTomcatInstance();
        Context ctx = getProgrammaticRootContext();
        Tomcat.addServlet(ctx, "simple", new SimpleServlet());
        ctx.addServletMapping("/simple", "simple");
        Wrapper wrapper = Tomcat.addServlet(ctx, "async", new AsyncServlet());
        wrapper.setAsyncSupported(true);
        ctx.addServletMapping("/async", "async");

        Connector connector = tomcat.getConnector();
        tomcat.init();
        connector.getProtocolHandler().setAdapter(new ErrorAfterServiceAdapter(connector, complete));
        tomcat.start();

        openClientConnection();
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse();

        // Wait for the upgrade request to be counted
        int count = 0;
        while (http2Protocol.getGlobal().getRequestCount() == 0 && count < 100) {
            Thread.sleep(50);
            count++;
        }
        Thread.sleep(500);
        long countBefore = http2Protocol.getGlobal().getRequestCount();
        Assert.assertEquals(1, countBefore);

        byte[] frameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);
        buildGetRequest(frameHeader, headersPayload, null, 3, "/async");
        writeFrame(frameHeader, headersPayload);

        Assert.assertTrue("onComplete() was not called", onCompleteLatch.await(10, TimeUnit.SECONDS));
        if (!complete) {
            Assert.assertEquals(1, onErrorCount.get());
        }
        Assert.assertEquals(1, onCompleteCount.get());
        Assert.assertEquals(0, onTimeoutCount.get());
        Assert.assertEquals(0, ((StandardContext) ctx).getInProgressAsyncCount());

        // The statistics are updated after onComplete() so allow some time for that
        count = 0;
        while (http2Protocol.getGlobal().getRequestCount() == countBefore && count < 100) {
            Thread.sleep(50);
            count++;
        }
        Thread.sleep(500);
        Assert.assertEquals("The request must be counted once", countBefore + 1,
                http2Protocol.getGlobal().getRequestCount());
    }


    private class AsyncServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) {
            AsyncContext ac = req.startAsync();
            ac.setTimeout(30000);
            ac.addListener(new AsyncListener() {

                @Override
                public void onComplete(AsyncEvent event) {
                    onCompleteCount.incrementAndGet();
                    onCompleteLatch.countDown();
                }

                @Override
                public void onTimeout(AsyncEvent event) {
                    onTimeoutCount.incrementAndGet();
                }

                @Override
                public void onError(AsyncEvent event) {
                    onErrorCount.incrementAndGet();
                }

                @Override
                public void onStartAsync(AsyncEvent event) {
                    // NO-OP
                }
            });
        }
    }


    /*
     * Reports a write error from a non-container thread once CoyoteAdapter.service() has returned, as a failed write
     * on an application thread does if it happens at that point.
     */
    private static class ErrorAfterServiceAdapter extends CoyoteAdapter {

        private final boolean complete;

        ErrorAfterServiceAdapter(Connector connector, boolean complete) {
            super(connector);
            this.complete = complete;
        }

        @Override
        public void service(org.apache.coyote.Request req, org.apache.coyote.Response res) throws Exception {
            super.service(req, res);
            Request request = (Request) req.getNote(ADAPTER_NOTES);
            if (request != null && request.isAsyncStarted()) {
                Thread writer = new Thread(() -> {
                    res.action(ActionCode.CLOSE_NOW, new IOException());
                    // As an application may do when its write fails
                    if (complete) {
                        request.getAsyncContext().complete();
                    }
                });
                writer.start();
                writer.join();
            }
        }
    }
}
