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
package org.apache.catalina.connector;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.Wrapper;
import org.apache.catalina.core.StandardContext;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.coyote.AbstractProtocol;
import org.apache.coyote.ActionCode;
import org.apache.coyote.RequestGroupInfo;
import org.apache.coyote.ajp.SimpleAjpClient;
import org.apache.coyote.ajp.TesterAjpMessage;

/**
 * Tests a write error on a non-container thread that is reported after {@link CoyoteAdapter#service} has returned but
 * before the container thread has finished processing the request.
 */
public class TestCoyoteAdapterAsyncErrorAfterService extends TomcatBaseTest {

    private final AtomicInteger onErrorCount = new AtomicInteger();
    private final AtomicInteger onCompleteCount = new AtomicInteger();
    private final AtomicInteger onTimeoutCount = new AtomicInteger();
    private final CountDownLatch onCompleteLatch = new CountDownLatch(1);


    @Test
    public void testWriteErrorAfterService() throws Exception {
        doTestWriteErrorAfterService(false, AfterError.NONE);
    }


    @Test
    public void testWriteErrorThenCompleteAfterService() throws Exception {
        doTestWriteErrorAfterService(false, AfterError.COMPLETE);
    }


    @Test
    public void testWriteErrorThenDispatchAfterService() throws Exception {
        doTestWriteErrorAfterService(false, AfterError.DISPATCH);
    }


    @Test
    public void testWriteErrorAfterServiceAjp() throws Exception {
        doTestWriteErrorAfterService(true, AfterError.NONE);
    }


    @Test
    public void testWriteErrorThenCompleteAfterServiceAjp() throws Exception {
        doTestWriteErrorAfterService(true, AfterError.COMPLETE);
    }


    @Test
    public void testWriteErrorThenDispatchAfterServiceAjp() throws Exception {
        doTestWriteErrorAfterService(true, AfterError.DISPATCH);
    }


    private void doTestWriteErrorAfterService(boolean ajp, AfterError afterError) throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Context ctx = getProgrammaticRootContext();
        Wrapper wrapper = Tomcat.addServlet(ctx, "async", new AsyncServlet());
        wrapper.setAsyncSupported(true);
        ctx.addServletMapping("/async", "async");

        Connector connector;
        if (ajp) {
            connector = new Connector("org.apache.coyote.ajp.AjpNioProtocol");
            connector.setPort(0);
            Assert.assertTrue(connector.setProperty("secretRequired", "false"));
            tomcat.getService().addConnector(connector);
        } else {
            connector = tomcat.getConnector();
        }
        tomcat.init();
        connector.getProtocolHandler().setAdapter(new ErrorAfterServiceAdapter(connector, afterError));
        tomcat.start();

        if (ajp) {
            SimpleAjpClient ajpClient = new SimpleAjpClient();
            ajpClient.setPort(connector.getLocalPort());
            ajpClient.setUri("/async");
            ajpClient.connect();
            TesterAjpMessage forwardMessage = ajpClient.createForwardMessage();
            forwardMessage.end();
            try {
                ajpClient.sendMessage(forwardMessage);
            } catch (IOException ioe) {
                // The connection is closed because of the error
            }
            ajpClient.disconnect();
        } else {
            try (Socket socket = new Socket(InetAddress.getByName("localhost"), getPort())) {
                socket.setSoTimeout(10000);
                OutputStream os = socket.getOutputStream();
                os.write("GET /async HTTP/1.1\r\nHost: localhost\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                os.flush();
                // The connection is closed because of the error
                InputStream is = socket.getInputStream();
                while (is.read() != -1) {
                    // Ignore the response
                }
            }
        }

        Assert.assertTrue("onComplete() was not called", onCompleteLatch.await(10, TimeUnit.SECONDS));
        if (afterError == AfterError.NONE) {
            Assert.assertEquals(1, onErrorCount.get());
        }
        Assert.assertEquals(1, onCompleteCount.get());
        Assert.assertEquals(0, onTimeoutCount.get());
        Assert.assertEquals(0, ((StandardContext) ctx).getInProgressAsyncCount());

        // The statistics are updated after onComplete() so allow some time for that
        RequestGroupInfo global =
                (RequestGroupInfo) ((AbstractProtocol<?>) connector.getProtocolHandler()).getHandler().getGlobal();
        int count = 0;
        while (global.getRequestCount() == 0 && count < 100) {
            Thread.sleep(50);
            count++;
        }
        Thread.sleep(500);
        Assert.assertEquals("The request must be counted once", 1, global.getRequestCount());
    }


    private class AsyncServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) {
            if (req.getDispatcherType() == DispatcherType.ASYNC) {
                return;
            }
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

        private final AfterError afterError;

        ErrorAfterServiceAdapter(Connector connector, AfterError afterError) {
            super(connector);
            this.afterError = afterError;
        }

        @Override
        public void service(org.apache.coyote.Request req, org.apache.coyote.Response res) throws Exception {
            super.service(req, res);
            Request request = (Request) req.getNote(ADAPTER_NOTES);
            if (request != null && request.isAsyncStarted()) {
                Thread writer = new Thread(() -> {
                    res.action(ActionCode.CLOSE_NOW, new IOException());
                    // As an application may do when its write fails
                    if (afterError == AfterError.COMPLETE) {
                        request.getAsyncContext().complete();
                    } else if (afterError == AfterError.DISPATCH) {
                        request.getAsyncContext().dispatch();
                    }
                });
                writer.start();
                writer.join();
            }
        }
    }


    private enum AfterError {
        NONE,
        COMPLETE,
        DISPATCH
    }
}
