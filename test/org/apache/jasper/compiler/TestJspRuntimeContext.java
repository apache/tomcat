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

import jakarta.servlet.ServletContext;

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


    private JspRuntimeContext createRuntimeContext(boolean development) {
        Options options = EasyMock.createNiceMock(Options.class);
        EasyMock.expect(Boolean.valueOf(options.getDevelopment())).andReturn(Boolean.valueOf(development)).anyTimes();
        EasyMock.expect(Integer.valueOf(options.getCheckInterval())).andReturn(Integer.valueOf(1)).anyTimes();
        EasyMock.expect(options.getScratchDir()).andReturn(new File(System.getProperty("java.io.tmpdir"))).anyTimes();

        ServletContext context = EasyMock.createNiceMock(ServletContext.class);
        EasyMock.expect(context.getRealPath("/")).andReturn("/").anyTimes();

        EasyMock.replay(options, context);

        return new JspRuntimeContext(context, options);
    }
}
