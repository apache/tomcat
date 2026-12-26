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
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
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
import org.apache.catalina.valves.ValveBase;
import org.apache.coyote.AbstractProtocol;
import org.apache.coyote.ActionCode;
import org.apache.coyote.RequestGroupInfo;
import org.apache.coyote.ajp.SimpleAjpClient;
import org.apache.coyote.ajp.TesterAjpMessage;
import org.apache.tomcat.util.net.SocketEvent;

/**
 * Tests a write error on a non-container thread that is reported just as a container thread finishes processing an
 * asynchronous request.
 */
public class TestCoyoteAdapterAsyncErrorAfterService extends TomcatBaseTest {

    private final AtomicInteger onErrorCount = new AtomicInteger();
    private final AtomicInteger onCompleteCount = new AtomicInteger();
    private final AtomicInteger onTimeoutCount = new AtomicInteger();
    private final CountDownLatch onCompleteLatch = new CountDownLatch(1);


    @Test
    public void testWriteErrorAfterService() throws Exception {
        doTest(false, AfterError.NONE, Variant.SERVICE);
    }


    @Test
    public void testWriteErrorThenCompleteAfterService() throws Exception {
        doTest(false, AfterError.COMPLETE, Variant.SERVICE);
    }


    @Test
    public void testWriteErrorThenDispatchAfterService() throws Exception {
        doTest(false, AfterError.DISPATCH, Variant.SERVICE);
    }


    @Test
    public void testWriteErrorAfterServiceAjp() throws Exception {
        doTest(true, AfterError.NONE, Variant.SERVICE);
    }


    @Test
    public void testWriteErrorThenCompleteAfterServiceAjp() throws Exception {
        doTest(true, AfterError.COMPLETE, Variant.SERVICE);
    }


    @Test
    public void testWriteErrorThenDispatchAfterServiceAjp() throws Exception {
        doTest(true, AfterError.DISPATCH, Variant.SERVICE);
    }


    @Test
    public void testWriteErrorAfterRedispatchErrorCheck() throws Exception {
        doTest(false, AfterError.NONE, Variant.REDISPATCH_AFTER_ERROR_CHECK);
    }


    @Test
    public void testWriteErrorAfterRedispatch() throws Exception {
        doTest(false, AfterError.NONE, Variant.REDISPATCH_AFTER_DISPATCH);
    }


    @Test
    public void testWriteErrorAfterRedispatchErrorCheckAjp() throws Exception {
        doTest(true, AfterError.NONE, Variant.REDISPATCH_AFTER_ERROR_CHECK);
    }


    @Test
    public void testWriteErrorAfterRedispatchAjp() throws Exception {
        doTest(true, AfterError.NONE, Variant.REDISPATCH_AFTER_DISPATCH);
    }


    @Test
    public void testWriteErrorDuringReadListener() throws Exception {
        doTest(false, AfterError.NONE, Variant.READ_LISTENER_DURING_DISPATCH);
    }


    @Test
    public void testWriteErrorAfterReadListener() throws Exception {
        doTest(false, AfterError.NONE, Variant.READ_LISTENER_AFTER_DISPATCH);
    }


    private void doTest(boolean ajp, AfterError afterError, Variant variant) throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Context ctx = getProgrammaticRootContext();
        Wrapper wrapper = Tomcat.addServlet(ctx, "async", new AsyncServlet(variant));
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
        if (variant == Variant.REDISPATCH_AFTER_ERROR_CHECK) {
            tomcat.getEngine().getPipeline().addValve(new ArmAfterAsyncDispatchValve());
        }
        tomcat.init();
        connector.getProtocolHandler().setAdapter(new ErrorAfterServiceAdapter(connector, afterError, variant));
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
                if (variant.isReadListener()) {
                    os.write(("POST /async HTTP/1.1\r\nHost: localhost\r\nContent-Length: 10\r\n\r\n")
                            .getBytes(StandardCharsets.ISO_8859_1));
                    os.flush();
                    // Let the ReadListener be set before any of the body arrives
                    Thread.sleep(500);
                    os.write("12345".getBytes(StandardCharsets.ISO_8859_1));
                } else {
                    os.write("GET /async HTTP/1.1\r\nHost: localhost\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                }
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
        // Allow time for a second, incorrect, update
        Thread.sleep(500);
        Assert.assertEquals("The request must be counted once", 1, global.getRequestCount());
    }


    private class AsyncServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        private final Variant variant;

        AsyncServlet(Variant variant) {
            this.variant = variant;
        }

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) {
            if (req.getDispatcherType() == DispatcherType.REQUEST && variant.isRedispatch()) {
                req.startAsync().dispatch();
                return;
            }
            if (req.getDispatcherType() == DispatcherType.ASYNC && !variant.isRedispatch()) {
                return;
            }
            startAsync(req);
        }

        @Override
        protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
            startAsync(req);
            ServletInputStream sis = req.getInputStream();
            sis.setReadListener(new ReadListener() {

                @Override
                public void onDataAvailable() throws IOException {
                    byte[] buf = new byte[16];
                    while (sis.isReady() && sis.read(buf) != -1) {
                        // Ignore the body
                    }
                    if (variant == Variant.READ_LISTENER_DURING_DISPATCH) {
                        reportWriteError(((ResponseFacade) resp).response.getCoyoteResponse(), null,
                                AfterError.NONE);
                    }
                }

                @Override
                public void onAllDataRead() {
                    // NO-OP
                }

                @Override
                public void onError(Throwable throwable) {
                    // NO-OP
                }
            });
        }

        private void startAsync(HttpServletRequest req) {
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
     * Reports a write error from a non-container thread, as a failed write on an application thread does.
     */
    private static void reportWriteError(org.apache.coyote.Response res, Request request, AfterError afterError) {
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
        try {
            writer.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }


    private static class ErrorAfterServiceAdapter extends CoyoteAdapter {

        private final Connector connector;
        private final AfterError afterError;
        private final Variant variant;

        ErrorAfterServiceAdapter(Connector connector, AfterError afterError, Variant variant) {
            super(connector);
            this.connector = connector;
            this.afterError = afterError;
            this.variant = variant;
        }

        @Override
        public void service(org.apache.coyote.Request req, org.apache.coyote.Response res) throws Exception {
            if (variant == Variant.REDISPATCH_AFTER_ERROR_CHECK && req.getNote(ADAPTER_NOTES) == null) {
                Request request = connector.createRequest(req);
                Response response = new ErrorWhenArmedResponse(res);
                request.setResponse(response);
                response.setRequest(request);
                req.setNote(ADAPTER_NOTES, request);
                res.setNote(ADAPTER_NOTES, response);
            }
            super.service(req, res);
            Request request = (Request) req.getNote(ADAPTER_NOTES);
            if (variant == Variant.SERVICE && request != null && request.isAsyncStarted()) {
                reportWriteError(res, request, afterError);
            }
        }

        @Override
        public boolean asyncDispatch(org.apache.coyote.Request req, org.apache.coyote.Response res,
                SocketEvent status) throws Exception {
            boolean result = super.asyncDispatch(req, res, status);
            Request request = (Request) req.getNote(ADAPTER_NOTES);
            if ((variant == Variant.REDISPATCH_AFTER_DISPATCH || variant == Variant.READ_LISTENER_AFTER_DISPATCH) &&
                    status == SocketEvent.OPEN_READ && request != null && request.isAsyncStarted()) {
                reportWriteError(res, request, afterError);
            }
            return result;
        }
    }


    /*
     * Arms the response once an async dispatch has passed through the pipeline. The next call to isError() is the one
     * CoyoteAdapter.asyncDispatch() makes straight after the pipeline returns.
     */
    private static class ArmAfterAsyncDispatchValve extends ValveBase {

        ArmAfterAsyncDispatchValve() {
            super(true);
        }

        @Override
        public void invoke(Request request, Response response) throws IOException, ServletException {
            boolean asyncDispatch = request.isAsyncDispatching();
            try {
                getNext().invoke(request, response);
            } finally {
                if (asyncDispatch) {
                    ((ErrorWhenArmedResponse) response).armed = true;
                }
            }
        }
    }


    /*
     * Reports a write error from a non-container thread on the first call to isError() once armed.
     */
    private static class ErrorWhenArmedResponse extends Response {

        private volatile boolean armed = false;

        ErrorWhenArmedResponse(org.apache.coyote.Response coyoteResponse) {
            super(coyoteResponse);
        }

        @Override
        public boolean isError() {
            boolean result = super.isError();
            if (armed) {
                armed = false;
                reportWriteError(getCoyoteResponse(), null, AfterError.NONE);
            }
            return result;
        }

        @Override
        public void recycle() {
            super.recycle();
            armed = false;
        }
    }


    private enum Variant {
        // Error once CoyoteAdapter.service() has returned
        SERVICE,
        // Error just after CoyoteAdapter.asyncDispatch() checks the response for an error, async started again
        REDISPATCH_AFTER_ERROR_CHECK,
        // Error once CoyoteAdapter.asyncDispatch() has returned, async started again
        REDISPATCH_AFTER_DISPATCH,
        // Error while a ReadListener is called from CoyoteAdapter.asyncDispatch()
        READ_LISTENER_DURING_DISPATCH,
        // Error once CoyoteAdapter.asyncDispatch() has called a ReadListener and returned
        READ_LISTENER_AFTER_DISPATCH;

        boolean isRedispatch() {
            return this == REDISPATCH_AFTER_ERROR_CHECK || this == REDISPATCH_AFTER_DISPATCH;
        }

        boolean isReadListener() {
            return this == READ_LISTENER_DURING_DISPATCH || this == READ_LISTENER_AFTER_DISPATCH;
        }
    }


    private enum AfterError {
        NONE,
        COMPLETE,
        DISPATCH
    }
}
