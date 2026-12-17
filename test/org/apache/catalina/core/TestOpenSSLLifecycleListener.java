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
package org.apache.catalina.core;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Lifecycle;
import org.apache.catalina.LifecycleEvent;
import org.apache.catalina.Server;

public class TestOpenSSLLifecycleListener {

    @Test
    public void testFIPSModeDefault() {
        OpenSSLLifecycleListener listener = new OpenSSLLifecycleListener();
        Assert.assertEquals("off", listener.getFIPSMode());
    }


    /*
     * Not all of the systems used to run the tests support FIPS mode. This test does not depend on that support.
     * Whether it is because Java 25 is not available, the OpenSSL library is not available or FIPS mode is not
     * available, a request for FIPS mode must either result in FIPS mode being active or initialization failing.
     */
    @Test
    public void testFIPSModeRequested() {
        Server server = new StandardServer();
        OpenSSLLifecycleListener listener = new OpenSSLLifecycleListener();
        listener.setFIPSMode("on");

        // The requested mode must not be lost if the FFM based OpenSSL support is not available
        Assert.assertEquals("on", listener.getFIPSMode());

        boolean initFailed = false;
        boolean fipsModeActive = false;
        try {
            listener.lifecycleEvent(new LifecycleEvent(server, Lifecycle.BEFORE_INIT_EVENT, null));
            fipsModeActive = listener.isFIPSModeActive();
        } catch (Error e) {
            initFailed = true;
        } finally {
            listener.lifecycleEvent(new LifecycleEvent(server, Lifecycle.AFTER_DESTROY_EVENT, null));
        }

        Assert.assertTrue("FIPS mode was requested but is not active and initialization did not fail",
                initFailed || fipsModeActive);
    }
}
