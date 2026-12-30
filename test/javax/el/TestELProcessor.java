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
package javax.el;

import org.junit.Assert;
import org.junit.Test;

public class TestELProcessor {

    @Test
    public void testDefineBean01() {
        ELProcessor elp = new ELProcessor();
        elp.defineBean("bean01", new TesterBean("name01"));
        Assert.assertEquals("name01", elp.eval("bean01.name"));
    }


    @Test(expected = ELException.class)
    public void testEval01() {
        ELProcessor elp = new ELProcessor();
        elp.eval("${1+1}");
    }


    @Test(expected = ELException.class)
    public void testEval02() {
        ELProcessor elp = new ELProcessor();
        elp.eval("#{1+1}");
    }


    @Test
    public void testEval03() {
        ELProcessor elp = new ELProcessor();
        // Note \ is escaped as \\ in Java source code
        String result = (String) elp.eval("'\\\\'");
        Assert.assertEquals("\\", result);
    }


    @Test
    public void testDefineFunctionMethod01() throws Exception {
        ELProcessor elp = new ELProcessor();
        elp.defineFunction("fn", "toBoolean", Boolean.class.getMethod("valueOf", String.class));
        Assert.assertEquals(Boolean.valueOf(true), elp.eval("fn:toBoolean(true)"));
    }


    @Test
    public void testDefineFunctionMethodEmptyName() throws Exception {
        ELProcessor elp = new ELProcessor();
        elp.defineFunction("fn", "", Boolean.class.getMethod("valueOf", String.class));
        Assert.assertEquals(Boolean.valueOf(true), elp.eval("fn:valueOf(true)"));
    }


    @Test
    public void testDefineFunctionName01() throws Exception {
        ELProcessor elp = new ELProcessor();
        // java.lang should be automatically imported so no need for full class
        // name
        elp.defineFunction("fn", "toBoolean", "Boolean", "valueOf");
        Assert.assertEquals(Boolean.valueOf(true), elp.eval("fn:toBoolean(true)"));
    }


    @Test
    public void testDefineFunctionName02() throws Exception {
        ELProcessor elp = new ELProcessor();
        elp.defineFunction("fn", "test", "java.lang.Integer", "Integer valueOf(int)");
        Assert.assertEquals(Integer.valueOf(1), elp.eval("fn:test(1)"));
    }


    @Test
    public void testDefineFunctionName03() throws Exception {
        TesterFunctions.resetCallList();
        ELProcessor elp = new ELProcessor();
        elp.defineFunction("fn", "test", "javax.el.TesterFunctions", "void doIt()");
        elp.eval("fn:test()");
        Assert.assertEquals("A", TesterFunctions.getCallList());
    }


    @Test
    public void testDefineFunctionName04() throws Exception {
        TesterFunctions.resetCallList();
        ELProcessor elp = new ELProcessor();
        elp.defineFunction("fn", "test", "javax.el.TesterFunctions", "void doIt(int)");
        elp.eval("fn:test(5)");
        Assert.assertEquals("B", TesterFunctions.getCallList());
    }


    @Test
    public void testDefineFunctionName05() throws Exception {
        TesterFunctions.resetCallList();
        ELProcessor elp = new ELProcessor();
        elp.defineFunction("fn", "test", "javax.el.TesterFunctions", "void doIt(Integer)");
        elp.eval("fn:test(null)");
        Assert.assertEquals("C", TesterFunctions.getCallList());
    }


    @Test
    public void testDefineFunctionName06() throws Exception {
        TesterFunctions.resetCallList();
        ELProcessor elp = new ELProcessor();
        elp.defineFunction("", "", "javax.el.TesterFunctions", "void doIt(int)");
        elp.eval("doIt(5)");
        Assert.assertEquals("B", TesterFunctions.getCallList());
    }


    @Test
    public void testDefineFunctionName07() throws Exception {
        TesterFunctions.resetCallList();
        ELProcessor elp = new ELProcessor();
        elp.defineFunction("fn", "", "javax.el.TesterFunctions", "void doIt(int)");
        elp.eval("fn:doIt(5)");
        Assert.assertEquals("B", TesterFunctions.getCallList());
    }


    @Test
    public void testDefineFunctionName08() throws Exception {
        TesterFunctions.resetCallList();
        ELProcessor elp = new ELProcessor();
        elp.defineFunction("fn", "", "javax.el.TesterFunctions", "void doIt(int[])");
        elp.eval("fn:doIt([5].stream().toArray())");
        Assert.assertEquals("D", TesterFunctions.getCallList());
    }


    @Test
    public void testDefineFunctionName09() throws Exception {
        TesterFunctions.resetCallList();
        ELProcessor elp = new ELProcessor();
        elp.defineFunction("fn", "", "javax.el.TesterFunctions", "void doIt(int[][])");
        elp.eval("fn:doIt([[5].stream().toArray()].stream().toArray())");
        Assert.assertEquals("E", TesterFunctions.getCallList());
    }


    @Test
    public void testDefineFunctionName10() throws Exception {
        TesterFunctions.resetCallList();
        ELProcessor elp = new ELProcessor();
        elp.defineFunction("fn", "test1", "java.lang.Integer", "Integer valueOf(int)");
        elp.defineFunction("fn", "test2", "javax.el.TesterFunctions", "void doIt(Integer[])");
        elp.eval("fn:test2([fn:test1(1), fn:test1(2)].stream().toArray())");
        Assert.assertEquals("F", TesterFunctions.getCallList());
    }


    @Test
    public void testDefineFunctionName11() throws Exception {
        TesterFunctions.resetCallList();
        ELProcessor elp = new ELProcessor();
        elp.defineFunction("fn", "test1", "java.lang.Integer", "Integer valueOf(int)");
        elp.defineFunction("fn", "test2", "javax.el.TesterFunctions", "void doIt(Integer[][])");
        elp.eval("fn:test2([[fn:test1(1), fn:test1(2)].stream().toArray()].stream().toArray())");
        Assert.assertEquals("G", TesterFunctions.getCallList());
    }


    @Test
    public void testDefineFunctionName12() throws Exception {
        TesterFunctions.resetCallList();
        ELProcessor elp = new ELProcessor();
        elp.defineFunction("fn", "test", "javax.el.TesterFunctions", "void doIt(long...)");
        elp.eval("fn:test(1,2)");
        Assert.assertEquals("H", TesterFunctions.getCallList());
    }


    @Test
    public void testDefineFunctionName13() throws Exception {
        TesterFunctions.resetCallList();
        ELProcessor elp = new ELProcessor();
        elp.defineFunction("fn", "test", "javax.el.TesterFunctions", "void doIt(Object...)");
        elp.eval("fn:test(null, null)");
        Assert.assertEquals("I", TesterFunctions.getCallList());
    }


    /*
     * Tests based on https://github.com/jakartaee/expression-language/issues/492 and variants.
     */

    private void doDefineFunctionSignature(String function, String signature, String expectedName, String expr,
            String expectedCalls) throws Exception {
        TesterFunctions.resetCallList();
        ELProcessor elp = new ELProcessor();
        elp.defineFunction("fn", function, "javax.el.TesterFunctions", signature);
        Assert.assertNotNull(
                elp.getELManager().getELContext().getFunctionMapper().resolveFunction("fn", expectedName));
        elp.eval(expr);
        Assert.assertEquals(expectedCalls, TesterFunctions.getCallList());
    }


    @Test
    public void testDefineFunctionNoParams01() throws Exception {
        doDefineFunctionSignature("test", "void doIt()", "test", "fn:test()", "A");
    }


    @Test
    public void testDefineFunctionNoParams02() throws Exception {
        doDefineFunctionSignature("test", "void doIt( )", "test", "fn:test()", "A");
    }


    @Test
    public void testDefineFunctionTwoParamsWithSpace() throws Exception {
        doDefineFunctionSignature("test", "void doIt(int, int)", "test", "fn:test(1,2)", "J");
    }


    @Test
    public void testDefineFunctionTwoParamsNoSpace() throws Exception {
        doDefineFunctionSignature("test", "void doIt(int,int)", "test", "fn:test(1,2)", "J");
    }


    @Test
    public void testDefineFunctionTwoParamsExtraSpace() throws Exception {
        doDefineFunctionSignature("test", "void doIt( int ,  int )", "test", "fn:test(1,2)", "J");
    }


    @Test
    public void testDefineFunctionTwoParamsTab() throws Exception {
        doDefineFunctionSignature("test", "void doIt(int,\tint)", "test", "fn:test(1,2)", "J");
    }


    @Test
    public void testDefineFunctionEmptyNameNoParams() throws Exception {
        doDefineFunctionSignature("", "void doIt()", "doIt", "fn:doIt()", "A");
    }


    @Test
    public void testDefineFunctionEmptyNameTwoParams() throws Exception {
        doDefineFunctionSignature("", "void doIt(int,int)", "doIt", "fn:doIt(1,2)", "J");
    }


    @Test
    public void testDefineFunctionEmptyNameTwoParamsWithSpace() throws Exception {
        doDefineFunctionSignature("", "void doIt(int, int)", "doIt", "fn:doIt(1,2)", "J");
    }


    @Test
    public void testDefineFunctionLeadingTrailingSpace() throws Exception {
        doDefineFunctionSignature("", "  void  doIt ( int , int )  ", "doIt", "fn:doIt(1,2)", "J");
    }


    @Test
    public void testDefineFunctionArraySpaceBetweenBrackets() throws Exception {
        doDefineFunctionSignature("test", "void doIt(Integer[] [])", "test", "fn:test([[1].stream().toArray()].stream().toArray())", "G");
    }


    @Test
    public void testDefineFunctionArraySpaceBeforeBrackets() throws Exception {
        doDefineFunctionSignature("test", "void doIt(Integer [])", "test", "fn:test([1].stream().toArray())", "F");
    }


    @Test
    public void testDefineFunctionVarArgsWithSpace() throws Exception {
        doDefineFunctionSignature("test", "void doIt( long ... )", "test", "fn:test(1,2)", "H");
    }


    private void doDefineFunctionInvalidSignature(String signature) {
        ELProcessor elp = new ELProcessor();
        try {
            elp.defineFunction("fn", "test", "jakarta.el.TesterFunctions", signature);
        } catch (ClassNotFoundException | NoSuchMethodException e) {
            // Expected
            return;
        }
        Assert.fail("Invalid signature [" + signature + "] was accepted");
    }


    @Test
    public void testDefineFunctionInvalidTrailingNonsense01() {
        doDefineFunctionInvalidSignature("void doIt() nonsense");
    }


    @Test
    public void testDefineFunctionInvalidTrailingNonsense02() {
        doDefineFunctionInvalidSignature("void doIt(int) nonsense");
    }


    @Test
    public void testDefineFunctionInvalidTrailingComma() {
        doDefineFunctionInvalidSignature("void doIt(int,)");
    }


    @Test
    public void testDefineFunctionInvalidTrailingCommaSpace() {
        doDefineFunctionInvalidSignature("void doIt(int, )");
    }


    @Test
    public void testDefineFunctionInvalidLeadingComma() {
        doDefineFunctionInvalidSignature("void doIt(,int)");
    }


    @Test
    public void testDefineFunctionInvalidOnlyComma() {
        doDefineFunctionInvalidSignature("void doIt(,)");
    }


    @Test
    public void testDefineFunctionInvalidDoubleComma() {
        doDefineFunctionInvalidSignature("void doIt(int,,int)");
    }


    @Test
    public void testDefineFunctionInvalidTrailingCommaTwoParams() {
        doDefineFunctionInvalidSignature("void doIt(int,int,)");
    }


    @Test
    public void testDefineFunctionInvalidMissingCloseParen() {
        doDefineFunctionInvalidSignature("void doIt(int,int");
    }


    @Test
    public void testDefineFunctionInvalidMissingReturnType() {
        doDefineFunctionInvalidSignature("doIt(int,int)");
    }


    @Test
    public void testDefineFunctionInvalidUnknownType() {
        doDefineFunctionInvalidSignature("void doIt(int,NoSuchType)");
    }


    @Test
    public void testPrimitiveArray01() {
        ELProcessor elp = new ELProcessor();
        TesterBean bean01 = new TesterBean("bean01");
        elp.defineBean("bean01", bean01);
        elp.defineBean("bean02", new TesterBean("bean02"));

        Object result = elp.eval("bean02.setValueC(bean01.valueB);bean02.valueC");

        Integer[] resultArray = (Integer[]) result;
        Assert.assertEquals(bean01.getValueB().length, resultArray.length);
        for (int i = 0; i < resultArray.length; i++) {
            Assert.assertEquals(bean01.getValueB()[i], resultArray[i].intValue());
        }
    }
}
