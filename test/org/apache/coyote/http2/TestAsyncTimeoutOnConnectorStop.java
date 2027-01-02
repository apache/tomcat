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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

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
import org.apache.catalina.startup.Tomcat;

/**
 * Stopping a connector waits for the timeouts of the asynchronous requests that it forces to be picked up by a
 * container thread. An HTTP/2 stream is still waiting while its timeout is processed, so the wait must end once that
 * processing has started rather than when the stream has finished.
 */
public class TestAsyncTimeoutOnConnectorStop extends Http2TestBase {

    @Test
    public void testStopDoesNotWaitForOnTimeoutToFinish() throws Exception {
        enableHttp2();

        Tomcat tomcat = getTomcatInstance();
        Connector connector = tomcat.getConnector();
        Assert.assertTrue(connector.setProperty("executorTerminationTimeoutMillis", "5000"));

        Context ctxt = getProgrammaticRootContext();
        // This is the target of the HTTP/2 upgrade request
        Tomcat.addServlet(ctxt, "simple", new SimpleServlet());
        ctxt.addServletMapping("/simple", "simple");
        BlockingOnTimeoutServlet asyncServlet = new BlockingOnTimeoutServlet();
        Wrapper w = Tomcat.addServlet(ctxt, "async", asyncServlet);
        w.setAsyncSupported(true);
        ctxt.addServletMapping("/async", "async");
        tomcat.start();

        openClientConnection();
        doHttpUpgrade();
        sendClientPreface();
        validateHttp2InitialResponse();

        byte[] frameHeader = new byte[9];
        ByteBuffer headersPayload = ByteBuffer.allocate(128);
        buildGetRequest(frameHeader, headersPayload, null, 3, "/async");
        writeFrame(frameHeader, headersPayload);
        Assert.assertTrue(asyncServlet.started.await(10, TimeUnit.SECONDS));

        ExecutorService stopper = Executors.newSingleThreadExecutor();
        try {
            long start = System.nanoTime();
            Future<?> stop = stopper.submit(() -> {
                connector.stop();
                return null;
            });
            Assert.assertTrue("onTimeout() was not called", asyncServlet.timeout.await(10, TimeUnit.SECONDS));
            stop.get(10, TimeUnit.SECONDS);
            long stopMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            // onTimeout() blocks until the executor is shut down. Waiting for it to finish would take 5000ms.
            Assert.assertTrue("Stopping took [" + stopMillis + "] ms", stopMillis < 2500);
        } finally {
            stopper.shutdownNow();
        }
    }


    private static class BlockingOnTimeoutServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        private final transient CountDownLatch started = new CountDownLatch(1);
        private final transient CountDownLatch timeout = new CountDownLatch(1);

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
            AsyncContext asyncContext = req.startAsync();
            asyncContext.setTimeout(TimeUnit.MINUTES.toMillis(1));
            asyncContext.addListener(new AsyncListener() {

                @Override
                public void onTimeout(AsyncEvent event) throws IOException {
                    timeout.countDown();
                    try {
                        // Released by the interrupt sent when the executor is shut down
                        Thread.sleep(TimeUnit.SECONDS.toMillis(10));
                    } catch (InterruptedException ie) {
                        // Expected
                    }
                    event.getAsyncContext().complete();
                }

                @Override
                public void onStartAsync(AsyncEvent event) throws IOException {
                    // NO-OP
                }

                @Override
                public void onError(AsyncEvent event) throws IOException {
                    // NO-OP
                }

                @Override
                public void onComplete(AsyncEvent event) throws IOException {
                    // NO-OP
                }
            });
            started.countDown();
        }
    }
}
