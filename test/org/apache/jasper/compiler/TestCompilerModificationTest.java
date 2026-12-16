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

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import org.apache.jasper.JspCompilationContext;
import org.apache.jasper.Options;
import org.apache.jasper.servlet.JspServletWrapper;
import org.easymock.Capture;
import org.easymock.EasyMock;

/*
 * Tests the use of the modification test interval. The class file used does not exist so the JSP is always out of date
 * if the modification test is performed.
 */
public class TestCompilerModificationTest {

    private JspCompilationContext ctxt;

    @Before
    public void setUp() {
        Options options = EasyMock.createNiceMock(Options.class);
        EasyMock.expect(Integer.valueOf(options.getModificationTestInterval())).andReturn(Integer.valueOf(3600))
                .anyTimes();

        ctxt = EasyMock.createNiceMock(JspCompilationContext.class);
        EasyMock.expect(ctxt.getOptions()).andReturn(options).anyTimes();
        EasyMock.expect(ctxt.getClassFileName()).andReturn("does-not-exist.class").anyTimes();

        EasyMock.replay(options, ctxt);
    }


    @Test
    public void testNoPreviousTest() {
        JspServletWrapper jsw = EasyMock.createMock(JspServletWrapper.class);
        // Either the first test or a test that has been forced
        EasyMock.expect(Long.valueOf(jsw.getLastModificationTest())).andReturn(Long.valueOf(Long.MIN_VALUE)).once();
        Capture<Long> testTime = Capture.newInstance();
        jsw.setLastModificationTest(EasyMock.captureLong(testTime));
        EasyMock.expectLastCall().once();
        EasyMock.replay(jsw);

        long before = System.nanoTime();
        Assert.assertTrue(isOutDated(jsw));
        long after = System.nanoTime();

        EasyMock.verify(jsw);
        Assert.assertTrue(testTime.getValue().longValue() - before >= 0);
        Assert.assertTrue(after - testTime.getValue().longValue() >= 0);
    }


    @Test
    public void testWithinInterval() {
        JspServletWrapper jsw = EasyMock.createMock(JspServletWrapper.class);
        EasyMock.expect(Long.valueOf(jsw.getLastModificationTest())).andReturn(Long.valueOf(System.nanoTime())).once();
        EasyMock.replay(jsw);

        // No modification test so not reported as out of date and the time of the last test is not changed
        Assert.assertFalse(isOutDated(jsw));

        EasyMock.verify(jsw);
    }


    private boolean isOutDated(JspServletWrapper jsw) {
        Compiler compiler = new JDTCompiler();
        compiler.init(ctxt, jsw);
        return compiler.isOutDated(true);
    }
}
