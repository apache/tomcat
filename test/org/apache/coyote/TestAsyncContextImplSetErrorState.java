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

import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.core.AsyncContextImpl;

/**
 * Tests {@link AsyncContextImpl#setErrorState(Throwable, boolean)} when the application completes or dispatches the
 * asynchronous processing between the container checking that the request is still in the error state and the
 * container completing it. The window is a few instructions wide so the competing call is simulated by an
 * {@link ActionHook} that stands in for the async state machine.
 */
public class TestAsyncContextImplSetErrorState {

    private enum Competitor {
        NONE,
        COMPLETE,
        DISPATCH
    }


    /**
     * Mimics the parts of the async state machine used by setErrorState(): the error state, the dispatching state, and
     * a state that rejects a second call to complete().
     */
    private static class StubHook implements ActionHook {

        private final Competitor competitor;
        private final AtomicBoolean inError = new AtomicBoolean(true);
        private final AtomicBoolean dispatching = new AtomicBoolean(false);
        private final AtomicBoolean finished = new AtomicBoolean(false);
        private final AtomicInteger isErrorChecks = new AtomicInteger();

        StubHook(Competitor competitor) {
            this.competitor = competitor;
        }

        @Override
        public void action(ActionCode actionCode, Object param) {
            switch (actionCode) {
                case ASYNC_IS_ERROR: {
                    AtomicBoolean result = (AtomicBoolean) param;
                    // Checks 1 and 2 are the two made by setErrorState() before it calls complete()
                    int check = isErrorChecks.incrementAndGet();
                    result.set(inError.get());
                    if (check == 2 && competitor != Competitor.NONE) {
                        // The application calls complete() or dispatch() after the container has seen the error state
                        finish(competitor == Competitor.DISPATCH);
                    }
                    break;
                }
                case ASYNC_IS_DISPATCHING: {
                    ((AtomicBoolean) param).set(dispatching.get());
                    break;
                }
                case ASYNC_COMPLETE: {
                    finish(false);
                    break;
                }
                default:
                    break;
            }
        }

        private void finish(boolean dispatch) {
            if (!finished.compareAndSet(false, true)) {
                throw new IllegalStateException();
            }
            inError.set(false);
            dispatching.set(dispatch);
        }
    }


    private static AsyncContextImpl createAsyncContext(StubHook hook, org.apache.coyote.Response coyoteResponse)
            throws Exception {
        Request coyoteRequest = new Request();
        coyoteRequest.setHook(hook);
        org.apache.catalina.connector.Request request = new org.apache.catalina.connector.Request(null);
        request.setCoyoteRequest(coyoteRequest);
        org.apache.catalina.connector.Response response = new org.apache.catalina.connector.Response();
        response.setCoyoteResponse(coyoteResponse);
        request.setResponse(response);
        AsyncContextImpl asyncContext = new AsyncContextImpl(request);
        // Request.isAsyncDispatching() reports false unless the request has an async context
        Field field = org.apache.catalina.connector.Request.class.getDeclaredField("asyncContext");
        field.setAccessible(true);
        field.set(request, asyncContext);
        return asyncContext;
    }


    @Test
    public void testCompleteCalledByApplicationDuringErrorHandling() throws Exception {
        StubHook hook = new StubHook(Competitor.COMPLETE);
        org.apache.coyote.Response coyoteResponse = new org.apache.coyote.Response();
        coyoteResponse.setError();
        AsyncContextImpl asyncContext = createAsyncContext(hook, coyoteResponse);

        // The container's call to complete() loses the race and must not fail
        asyncContext.setErrorState(null, false);

        // The two checks before complete() plus the check after it failed
        Assert.assertEquals(3, hook.isErrorChecks.get());
        Assert.assertTrue(hook.finished.get());
        // The request completes with the error that was reported
        Assert.assertTrue(coyoteResponse.isErrorReportRequired());
    }


    @Test
    public void testDispatchCalledByApplicationDuringErrorHandling() throws Exception {
        StubHook hook = new StubHook(Competitor.DISPATCH);
        org.apache.coyote.Response coyoteResponse = new org.apache.coyote.Response();
        coyoteResponse.setError();
        AsyncContextImpl asyncContext = createAsyncContext(hook, coyoteResponse);

        // The container's call to complete() loses the race and must not fail
        asyncContext.setErrorState(null, false);

        Assert.assertEquals(3, hook.isErrorChecks.get());
        Assert.assertTrue(hook.finished.get());
        // The error state must be cleared else the dispatch triggers error page handling instead of reaching the target
        Assert.assertFalse(coyoteResponse.isError());
        Assert.assertFalse(coyoteResponse.isErrorReportRequired());
    }


    @Test
    public void testCompleteFailureWhileStillInErrorStateIsReported() throws Exception {
        StubHook hook = new StubHook(Competitor.NONE) {
            @Override
            public void action(ActionCode actionCode, Object param) {
                if (actionCode == ActionCode.ASYNC_COMPLETE) {
                    // Reject the call without leaving the error state
                    throw new IllegalStateException();
                }
                super.action(actionCode, param);
            }
        };
        AsyncContextImpl asyncContext = createAsyncContext(hook, new org.apache.coyote.Response());

        try {
            asyncContext.setErrorState(null, false);
            Assert.fail("IllegalStateException expected");
        } catch (IllegalStateException expected) {
            // Expected
        }
    }
}
