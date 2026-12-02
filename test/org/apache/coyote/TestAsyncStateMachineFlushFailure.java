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
package org.apache.coyote;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Assert;
import org.junit.Test;

import org.apache.coyote.http11.Http11NioProtocol;
import org.apache.coyote.http11.Http11Processor;

/**
 * Tests that a failure to flush buffered output when asynchronous processing completes, or when a dispatch that can no
 * longer be performed is completed, for example because the client has reset the stream, does not prevent the request
 * from being completed.
 */
public class TestAsyncStateMachineFlushFailure {

    @Test
    public void testFlushFailureWhenCompleting() {
        TestProcessor processor = new TestProcessor();
        TestAsyncContextCallback asyncCtxt = new TestAsyncContextCallback();

        processor.action(ActionCode.ASYNC_START, asyncCtxt);
        processor.action(ActionCode.ASYNC_POST_PROCESS, null);
        processor.action(ActionCode.ASYNC_COMPLETE, null);

        // Flushing the buffered output fails
        processor.action(ActionCode.ASYNC_POST_PROCESS, null);

        Assert.assertEquals("The flush should have been attempted", 1, processor.flushAttempts.get());
        Assert.assertEquals("onComplete() must still be fired", 1, asyncCtxt.completes.get());
        Assert.assertEquals("The in-progress async count must still be decremented", 1, asyncCtxt.decrements.get());
        Assert.assertTrue("The failure must still be handled", processor.getErrorState().isError());
    }


    @Test
    public void testFlushFailureWhenDispatchCannotBePerformed() {
        TestProcessor processor = new TestProcessor();
        TestAsyncContextCallback asyncCtxt = new TestAsyncContextCallback();

        processor.action(ActionCode.ASYNC_START, asyncCtxt);
        // A dispatch requested on the container thread while the request is starting
        processor.getRequest().setRequestThread();
        processor.action(ActionCode.ASYNC_DISPATCH, null);
        // The connection will be closed but the response can still be completed
        processor.setErrorState(ErrorState.CLOSE_CLEAN, null);

        // Flushing the buffered output fails
        processor.action(ActionCode.ASYNC_POST_PROCESS, null);

        Assert.assertEquals("The flush should have been attempted", 1, processor.flushAttempts.get());
        Assert.assertEquals("onComplete() must still be fired", 1, asyncCtxt.completes.get());
        Assert.assertEquals("The in-progress async count must still be decremented", 1, asyncCtxt.decrements.get());
        Assert.assertTrue("The failure must still be handled", processor.getErrorState().isError());
    }


    @Test
    public void testFlushFailureWhenDispatching() {
        TestProcessor processor = new TestProcessor();
        TestAsyncContextCallback asyncCtxt = new TestAsyncContextCallback();

        processor.action(ActionCode.ASYNC_START, asyncCtxt);
        processor.action(ActionCode.ASYNC_POST_PROCESS, null);
        // A dispatch requested from a non-container thread
        processor.action(ActionCode.ASYNC_DISPATCH, null);

        // Flushing the buffered output fails
        processor.action(ActionCode.ASYNC_POST_PROCESS, null);

        Assert.assertEquals("The flush should have been attempted", 1, processor.flushAttempts.get());
        Assert.assertEquals("onComplete() must still be fired", 1, asyncCtxt.completes.get());
        Assert.assertEquals("The in-progress async count must still be decremented", 1, asyncCtxt.decrements.get());
        Assert.assertTrue("The failure must still be handled", processor.getErrorState().isError());
    }


    private static class TestProcessor extends Http11Processor {

        private final AtomicInteger flushAttempts = new AtomicInteger();

        TestProcessor() {
            super(new Http11NioProtocol(), null);
        }

        @Override
        protected boolean flushBufferedWrite() throws IOException {
            flushAttempts.incrementAndGet();
            throw new CloseNowException("The stream is not writable");
        }

        @Override
        protected void processSocketEvent(org.apache.tomcat.util.net.SocketEvent event, boolean dispatch) {
            // NO-OP. No socket or endpoint is available.
        }
    }


    private static class TestAsyncContextCallback implements AsyncContextCallback {

        private final AtomicInteger completes = new AtomicInteger();
        private final AtomicInteger decrements = new AtomicInteger();

        @Override
        public void fireOnComplete() {
            completes.incrementAndGet();
        }

        @Override
        public boolean isAvailable() {
            return true;
        }

        @Override
        public void incrementInProgressAsyncCount() {
            // NO-OP
        }

        @Override
        public void decrementInProgressAsyncCount() {
            decrements.incrementAndGet();
        }
    }
}
