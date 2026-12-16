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
package org.apache.jasper.compiler;

import java.io.File;
import java.util.concurrent.TimeUnit;

import jakarta.servlet.ServletContext;

import org.junit.Assert;
import org.junit.Test;

import org.apache.jasper.JspCompilationContext;
import org.apache.jasper.Options;
import org.apache.jasper.servlet.JspServletWrapper;
import org.easymock.EasyMock;

public class TestJspRuntimeContext {

    /*
     * Background compilation is not used in development mode so the registered JSPs must never be checked.
     */
    @Test
    public void testCheckCompileDisabled() throws Exception {
        JspRuntimeContext rctxt = createRuntimeContext(true);

        // Any call to this mock will trigger a failure
        JspServletWrapper jsw = EasyMock.createMock(JspServletWrapper.class);
        EasyMock.replay(jsw);
        rctxt.addWrapper("/test.jsp", jsw);

        // Longer than the check interval
        Thread.sleep(1100);
        rctxt.checkCompile();

        EasyMock.verify(jsw);
    }


    @Test
    public void testCheckCompileEnabled() throws Exception {
        JspRuntimeContext rctxt = createRuntimeContext(false);

        JspCompilationContext ctxt = EasyMock.createMock(JspCompilationContext.class);
        ctxt.compile();
        EasyMock.expectLastCall().once();
        JspServletWrapper jsw = EasyMock.createMock(JspServletWrapper.class);
        EasyMock.expect(jsw.getJspEngineContext()).andReturn(ctxt).once();
        EasyMock.expect(Boolean.valueOf(jsw.getReload())).andReturn(Boolean.FALSE).once();
        EasyMock.replay(ctxt, jsw);
        rctxt.addWrapper("/test.jsp", jsw);

        // Longer than the check interval
        Thread.sleep(1100);
        rctxt.checkCompile();
        // The check interval has not passed since the previous call so this must not trigger another check
        rctxt.checkCompile();

        EasyMock.verify(ctxt, jsw);
    }


    /*
     * A JSP that has been idle for longer than the idle timeout is unloaded and one that has not is retained. The
     * idle time is calculated from the monotonic last usage time.
     */
    @Test
    public void testCheckUnloadIdle() throws Exception {
        JspRuntimeContext rctxt = createRuntimeContext(false);

        JspServletWrapper idle = EasyMock.createMock(JspServletWrapper.class);
        EasyMock.expect(Long.valueOf(idle.getLastUsageTimeNanos()))
                .andReturn(Long.valueOf(System.nanoTime() - TimeUnit.SECONDS.toNanos(2))).anyTimes();
        EasyMock.expect(idle.getJspUri()).andReturn("/idle.jsp").anyTimes();
        idle.destroy();
        EasyMock.expectLastCall().once();

        JspServletWrapper active = EasyMock.createMock(JspServletWrapper.class);
        // Read the clock when called so that a pause before the check cannot make this JSP look idle
        EasyMock.expect(Long.valueOf(active.getLastUsageTimeNanos()))
                .andAnswer(() -> Long.valueOf(System.nanoTime())).anyTimes();

        EasyMock.replay(idle, active);
        rctxt.addWrapper("/idle.jsp", idle);
        rctxt.addWrapper("/active.jsp", active);

        rctxt.checkUnload();

        EasyMock.verify(idle, active);
        Assert.assertEquals(1, rctxt.getJspCount());
        Assert.assertEquals(1, rctxt.getJspUnloadCount());
    }


    /*
     * The time of the last unload check is public and has always been in milliseconds since the epoch.
     */
    @Test
    public void testLastJspQueueUpdateIsWallClock() throws Exception {
        JspRuntimeContext rctxt = createRuntimeContext(false);

        long before = System.currentTimeMillis();
        long beforeNanos = System.nanoTime();
        rctxt.checkUnload();
        long lastUpdate = rctxt.getLastJspQueueUpdate();
        long lastUpdateNanos = rctxt.getLastJspQueueUpdateNanos();
        long after = System.currentTimeMillis();
        long afterNanos = System.nanoTime();

        /*
         * The getter reads both clocks. A pause between those reads makes the result earlier by the length of the
         * pause, which cannot be longer than the time this test took. Allow a further millisecond either side for the
         * conversion between the two clocks.
         */
        long window = TimeUnit.NANOSECONDS.toMillis(afterNanos - beforeNanos) + 1;
        Assert.assertTrue("Last update [" + lastUpdate + "] not in [" + before + "] to [" + after + "] allowing [" +
                window + "] ms", lastUpdate >= before - window - 1 && lastUpdate <= after + 1);
        Assert.assertTrue(lastUpdateNanos - beforeNanos >= 0 && afterNanos - lastUpdateNanos >= 0);
    }


    private JspRuntimeContext createRuntimeContext(boolean development) {
        Options options = EasyMock.createNiceMock(Options.class);
        EasyMock.expect(Boolean.valueOf(options.getDevelopment())).andReturn(Boolean.valueOf(development)).anyTimes();
        EasyMock.expect(Integer.valueOf(options.getCheckInterval())).andReturn(Integer.valueOf(1)).anyTimes();
        EasyMock.expect(Integer.valueOf(options.getJspIdleTimeout())).andReturn(Integer.valueOf(1)).anyTimes();
        EasyMock.expect(options.getScratchDir()).andReturn(new File(System.getProperty("java.io.tmpdir"))).anyTimes();

        ServletContext context = EasyMock.createNiceMock(ServletContext.class);
        EasyMock.expect(context.getRealPath("/")).andReturn("/").anyTimes();

        EasyMock.replay(options, context);

        return new JspRuntimeContext(context, options);
    }
}
