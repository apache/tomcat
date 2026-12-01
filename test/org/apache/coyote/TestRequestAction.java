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

import java.util.concurrent.atomic.AtomicReference;

import org.junit.Assert;
import org.junit.Test;

public class TestRequestAction {

    /*
     * The hook is cleared when a request is recycled. That can happen on another thread while a non-container thread is
     * still calling action(), for example after it has called AsyncContext.complete(). The call must not fail. The test
     * is probabilistic: it fails quickly if action() reads the hook field more than once but always passes if it does
     * not.
     */
    @Test
    public void testActionWhileHookCleared() throws Exception {
        final Request request = new Request();
        final ActionHook hook = (actionCode, param) -> { };
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final long end = System.nanoTime() + 2_000_000_000L;

        Thread toggler = new Thread(() -> {
            while (System.nanoTime() < end && failure.get() == null) {
                request.setHook(hook);
                request.setHook(null);
            }
        });
        Thread caller = new Thread(() -> {
            try {
                while (System.nanoTime() < end && failure.get() == null) {
                    request.action(ActionCode.DISPATCH_EXECUTE, null);
                }
            } catch (Throwable t) {
                failure.set(t);
            }
        });

        toggler.start();
        caller.start();
        caller.join();
        toggler.join();

        if (failure.get() != null) {
            throw new AssertionError("action() failed while the hook was being cleared", failure.get());
        }
        Assert.assertNull(failure.get());
    }
}
