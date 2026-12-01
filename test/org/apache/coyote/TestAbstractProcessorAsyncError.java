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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Assert;
import org.junit.Test;

import org.apache.coyote.http11.Http11NioProtocol;
import org.apache.coyote.http11.Http11Processor;
import org.apache.tomcat.util.net.SocketEvent;

/**
 * Tests the asynchronous error handling triggered by {@link AbstractProcessor#setErrorState(ErrorState, Throwable)},
 * which may be called on any thread, including while asynchronous processing completes on a container thread.
 */
public class TestAbstractProcessorAsyncError {

    @Test
    public void testErrorWhileAsyncInProgress() {
        TestProcessor processor = new TestProcessor();
        TestAsyncContextCallback asyncCtxt = new TestAsyncContextCallback();

        processor.action(ActionCode.ASYNC_START, asyncCtxt);
        processor.action(ActionCode.ASYNC_POST_PROCESS, null);

        processor.setErrorState(ErrorState.CLOSE_NOW, null);

        Assert.assertEquals("The error must be passed to a container thread", Collections.singletonList(SocketEvent.ERROR),
                processor.events);
    }


    /*
     * The asynchronous processing completes after setErrorState() has decided that it is in progress but before the
     * async state machine is told about the error. The completion has to win: nothing completes the request again so
     * incrementing the in-progress async count would leak it.
     */
    @Test
    public void testErrorAfterAsyncCompleted() {
        TestProcessor processor = new TestProcessor();
        TestAsyncContextCallback asyncCtxt = new TestAsyncContextCallback();

        processor.action(ActionCode.ASYNC_START, asyncCtxt);
        processor.action(ActionCode.ASYNC_POST_PROCESS, null);
        processor.action(ActionCode.ASYNC_COMPLETE, null);
        processor.action(ActionCode.ASYNC_POST_PROCESS, null);
        processor.events.clear();
        Assert.assertEquals(1, asyncCtxt.decrements.get());

        // Simulates the state having been checked before the processing completed
        processor.staleAsync = true;
        processor.setErrorState(ErrorState.CLOSE_NOW, null);

        Assert.assertEquals("The in-progress async count must not be incremented", 0, asyncCtxt.increments.get());
        Assert.assertEquals("No error event should be generated for a completed request", Collections.<SocketEvent>emptyList(),
                processor.events);
    }


    /*
     * Error handling on the container thread has already decided that the request is to be completed (MUST_COMPLETE)
     * when another thread reports an error. The completion must not be discarded else the container thread, which is
     * about to post-process the request, no longer sees it as completing and nothing completes the request.
     */
    @Test
    public void testErrorWhenCompletionAlreadyDecided() {
        TestProcessor processor = new TestProcessor();
        TestAsyncContextCallback asyncCtxt = new TestAsyncContextCallback();

        processor.action(ActionCode.ASYNC_START, asyncCtxt);
        // Error handling (on the container thread) while the request is starting, then it is completed
        processor.action(ActionCode.ASYNC_ERROR, null);
        processor.action(ActionCode.ASYNC_COMPLETE, null);
        Assert.assertTrue(processor.asyncStateMachine.isCompleting());
        processor.events.clear();

        // Another thread reports an error
        processor.setErrorState(ErrorState.CLOSE_NOW, null);

        Assert.assertTrue("The completion must not be discarded", processor.asyncStateMachine.isCompleting());
        Assert.assertEquals("No error event should be generated", Collections.<SocketEvent>emptyList(), processor.events);

        // The container thread post-processes the request
        processor.action(ActionCode.ASYNC_POST_PROCESS, null);
        Assert.assertEquals("onComplete() must be fired", 1, asyncCtxt.completes.get());
        Assert.assertEquals("The in-progress async count must be decremented", 1, asyncCtxt.decrements.get());
    }


    private static class TestProcessor extends Http11Processor {

        private final List<SocketEvent> events = new ArrayList<>();
        private volatile boolean staleAsync = false;

        TestProcessor() {
            super(new Http11NioProtocol(), null);
        }

        @Override
        public boolean isAsync() {
            return staleAsync || super.isAsync();
        }

        @Override
        protected boolean flushBufferedWrite() {
            // No socket is available and nothing is buffered
            return false;
        }

        @Override
        protected void processSocketEvent(SocketEvent event, boolean dispatch) {
            // Record the event rather than passing it on. No socket, endpoint or executor is available.
            events.add(event);
        }
    }


    private static class TestAsyncContextCallback implements AsyncContextCallback {

        private final AtomicInteger increments = new AtomicInteger();
        private final AtomicInteger decrements = new AtomicInteger();

        private final AtomicInteger completes = new AtomicInteger();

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
            increments.incrementAndGet();
        }

        @Override
        public void decrementInProgressAsyncCount() {
            decrements.incrementAndGet();
        }
    }
}
