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

import java.io.IOException;
import java.util.Arrays;

import jakarta.servlet.ServletException;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.LifecycleState;
import org.apache.catalina.Pipeline;
import org.apache.catalina.Valve;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ValveBase;

public class TestStandardPipeline {

    @Test
    public void testRemoveValveDestroys() throws Exception {
        doTestRemoveValve(true, LifecycleState.DESTROYED);
    }


    @Test
    public void testRemoveValveWithoutDestroy() throws Exception {
        doTestRemoveValve(false, LifecycleState.STOPPED);
    }


    @Test
    public void testRemovedValveCanBeAddedAgain() throws Exception {
        StandardEngine engine = new StandardEngine();
        Pipeline pipeline = engine.getPipeline();
        TesterValve valve = new TesterValve();
        pipeline.addValve(valve);
        valve.start();

        pipeline.removeValve(valve, false);
        Assert.assertNull(valve.getContainer());

        pipeline.addValve(valve);
        valve.start();
        Assert.assertSame(engine, valve.getContainer());
        Assert.assertEquals(LifecycleState.STARTED, valve.getState());
        Assert.assertTrue(Arrays.asList(pipeline.getValves()).contains(valve));
    }


    private void doTestRemoveValve(boolean destroy, LifecycleState expected) throws Exception {
        StandardEngine engine = new StandardEngine();
        Pipeline pipeline = engine.getPipeline();
        TesterValve valve = new TesterValve();
        pipeline.addValve(valve);
        valve.start();

        if (destroy) {
            pipeline.removeValve(valve);
        } else {
            pipeline.removeValve(valve, false);
        }

        Assert.assertEquals(expected, valve.getState());
        Assert.assertNull(valve.getContainer());
        Assert.assertFalse(Arrays.asList(pipeline.getValves()).contains((Valve) valve));
    }


    private static class TesterValve extends ValveBase {

        @Override
        public void invoke(Request request, Response response) throws IOException, ServletException {
            getNext().invoke(request, response);
        }
    }
}
