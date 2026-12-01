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

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.core.AsyncContextImpl;

/**
 * Tests {@link AsyncContextImpl#setErrorState(Throwable, boolean)} when the application completes the asynchronous
 * processing between the container checking that the request is still in the error state and the container completing
 * it. The window is a few instructions wide so the competing call is simulated by an {@link ActionHook} that stands in
 * for the async state machine.
 */
public class TestAsyncContextImplSetErrorState {

    /**
     * Mimics the parts of the async state machine used by setErrorState(): the error state, and a state that rejects a
     * second call to complete().
     */
    private static class StubHook implements ActionHook {

        private final boolean competingComplete;
        private final AtomicBoolean inError = new AtomicBoolean(true);
        private final AtomicBoolean completed = new AtomicBoolean(false);
        private final AtomicInteger isErrorChecks = new AtomicInteger();

        StubHook(boolean competingComplete) {
            this.competingComplete = competingComplete;
        }

        @Override
        public void action(ActionCode actionCode, Object param) {
            switch (actionCode) {
                case ASYNC_IS_ERROR: {
                    AtomicBoolean result = (AtomicBoolean) param;
                    // Checks 1 and 2 are the two made by setErrorState() before it calls complete()
                    int check = isErrorChecks.incrementAndGet();
                    result.set(inError.get());
                    if (competingComplete && check == 2) {
                        // The application calls complete() after the container has seen the error state
                        complete();
                    }
                    break;
                }
                case ASYNC_COMPLETE: {
                    complete();
                    break;
                }
                default:
                    break;
            }
        }

        private void complete() {
            if (!completed.compareAndSet(false, true)) {
                throw new IllegalStateException();
            }
            inError.set(false);
        }
    }


    private static AsyncContextImpl createAsyncContext(StubHook hook) {
        Request coyoteRequest = new Request();
        coyoteRequest.setHook(hook);
        org.apache.catalina.connector.Request request = new org.apache.catalina.connector.Request(null);
        request.setCoyoteRequest(coyoteRequest);
        return new AsyncContextImpl(request);
    }


    @Test
    public void testCompleteCalledByApplicationDuringErrorHandling() {
        StubHook hook = new StubHook(true);
        AsyncContextImpl asyncContext = createAsyncContext(hook);

        // The container's call to complete() loses the race and must not fail
        asyncContext.setErrorState(null, false);

        // The two checks before complete() plus the check after it failed
        Assert.assertEquals(3, hook.isErrorChecks.get());
        Assert.assertTrue(hook.completed.get());
    }


    @Test
    public void testCompleteFailureWhileStillInErrorStateIsReported() {
        StubHook hook = new StubHook(false) {
            @Override
            public void action(ActionCode actionCode, Object param) {
                if (actionCode == ActionCode.ASYNC_COMPLETE) {
                    // Reject the call without leaving the error state
                    throw new IllegalStateException();
                }
                super.action(actionCode, param);
            }
        };
        AsyncContextImpl asyncContext = createAsyncContext(hook);

        try {
            asyncContext.setErrorState(null, false);
            Assert.fail("IllegalStateException expected");
        } catch (IllegalStateException expected) {
            // Expected
        }
    }
}
