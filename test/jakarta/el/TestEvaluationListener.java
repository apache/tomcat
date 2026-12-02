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
package jakarta.el;

import java.util.List;

import jakarta.el.TesterEvaluationListener.Pair;

import org.junit.Assert;
import org.junit.Test;

public class TestEvaluationListener extends ELBaseTest {


    @Test
    public void testPropertyResolved01() {
        ELContext context = new TesterELContext();
        ELResolver resolver = new BeanELResolver();
        TesterBean bean = new TesterBean("test");
        TesterEvaluationListener listener = new TesterEvaluationListener();

        context.addEvaluationListener(listener);

        Object result = resolver.getValue(context, bean, "name");

        Assert.assertTrue(context.isPropertyResolved());
        Assert.assertEquals("test", result);
        List<Pair> events = listener.getResolvedProperties();

        Assert.assertEquals(1, events.size());
        Pair p = events.get(0);
        Assert.assertEquals(bean, p.getBase());
        Assert.assertEquals("name", p.getProperty());
    }


    @Test
    public void testPropertyResolved02() {
        ELContext context = new TesterELContext();
        ELResolver resolver = new BeanELResolver();
        TesterBean bean = new TesterBean("test");
        TesterEvaluationListener listener = new TesterEvaluationListener();

        context.addEvaluationListener(listener);

        Exception exception = null;
        try {
            resolver.getValue(context, bean, "foo");
        } catch (PropertyNotFoundException e) {
            exception = e;
        }

        Assert.assertNotNull(exception);

        // Still expect the property to be resolved and the listener to fire
        // since the vent is at the time of resolution. The EL spec could be a
        // lot clear on this.
        Assert.assertTrue(context.isPropertyResolved());
        List<Pair> events = listener.getResolvedProperties();

        Assert.assertEquals(1, events.size());
        Pair p = events.get(0);
        Assert.assertEquals(bean, p.getBase());
        Assert.assertEquals("foo", p.getProperty());
    }


    @Test
    public void testEvaluation01() {
        ExpressionFactory factory = ELManager.getExpressionFactory();
        ELContext context = new TesterELContext();
        String expression = "${1 + 1}";
        ValueExpression ve = factory.createValueExpression(context, expression, int.class);

        TesterEvaluationListener listener = new TesterEvaluationListener();
        context.addEvaluationListener(listener);

        Object result = ve.getValue(context);

        // Check the result
        Assert.assertEquals(Integer.valueOf(2), result);

        List<String> before = listener.getBeforeEvaluationExpressions();
        Assert.assertEquals(1, before.size());
        Assert.assertEquals(expression, before.get(0));

        List<String> after = listener.getAfterEvaluationExpressions();
        Assert.assertEquals(1, after.size());
        Assert.assertEquals(expression, after.get(0));
    }


    @Test
    public void testEvaluation02() {
        ExpressionFactory factory = ELManager.getExpressionFactory();
        ELContext context = new TesterELContext(new CompositeELResolver());
        String expression = "${foo.bar + 1}";
        ValueExpression ve = factory.createValueExpression(context, expression, int.class);

        TesterEvaluationListener listener = new TesterEvaluationListener();
        context.addEvaluationListener(listener);

        Exception e = null;
        try {
            ve.getValue(context);
        } catch (PropertyNotFoundException pnfe) {
            e = pnfe;
        }
        Assert.assertNotNull(e);

        List<String> before = listener.getBeforeEvaluationExpressions();
        Assert.assertEquals(1, before.size());
        Assert.assertEquals(expression, before.get(0));

        List<String> after = listener.getAfterEvaluationExpressions();
        Assert.assertEquals(0, after.size());
    }


    /*
     * Instances of ValueExpression created via ExpressionFactory.createValueExpression(Object, Class) do not notify
     * the listener. Using one as a variable in another expression results in a single notification for the expression
     * that was evaluated.
     */
    @Test
    public void testInstanceVariableGetValue() {
        VariableFixture f = new VariableFixture();

        ValueExpression ve = f.factory.createValueExpression(f.context, "${bean.name}", String.class);
        Assert.assertEquals(0, f.listener.getBeforeEvaluationExpressions().size());

        Assert.assertEquals("test", ve.getValue(f.context));

        f.assertEvaluatedOnce("${bean.name}");
    }


    @Test
    public void testInstanceVariableSetValue() {
        VariableFixture f = new VariableFixture();

        ValueExpression ve = f.factory.createValueExpression(f.context, "${bean.name}", String.class);
        ve.setValue(f.context, "updated");

        Assert.assertEquals("updated", f.bean.getName());
        f.assertEvaluatedOnce("${bean.name}");
    }


    @Test
    public void testInstanceVariableInvoke() {
        VariableFixture f = new VariableFixture();

        MethodExpression me = f.factory.createMethodExpression(f.context, "${bean.setName}", null,
                new Class<?>[] { String.class });
        me.invoke(f.context, new Object[] { "invoked" });

        Assert.assertEquals("invoked", f.bean.getName());
        f.assertEvaluatedOnce("${bean.setName}");
    }


    @Test
    public void testInstanceValueExpressionDoesNotNotify() {
        VariableFixture f = new VariableFixture();
        ValueExpression ve = f.factory.createValueExpression(f.bean, TesterBean.class);

        Assert.assertSame(f.bean, ve.getValue(f.context));
        Assert.assertEquals(TesterBean.class, ve.getExpectedType());
        Assert.assertTrue(ve.isReadOnly(f.context));
        ve.getType(f.context);
        ve.getValueReference(f.context);
        ve.getExpressionString();
        ve.isLiteralText();
        ve.toString();
        try {
            ve.setValue(f.context, f.bean);
            Assert.fail("Expected PropertyNotWritableException");
        } catch (PropertyNotWritableException e) {
            // Expected
        }

        Assert.assertEquals(0, f.listener.getBeforeEvaluationExpressions().size());
        Assert.assertEquals(0, f.listener.getAfterEvaluationExpressions().size());
    }


    /*
     * A variable that is a ValueExpression created from a String is a normal expression so it notifies the listener
     * in addition to the expression that references it.
     */
    @Test
    public void testStringVariableNotifiesTwice() {
        ExpressionFactory factory = ELManager.getExpressionFactory();
        ELContext context = new ELManager().getELContext();
        TesterEvaluationListener listener = new TesterEvaluationListener();
        context.addEvaluationListener(listener);

        context.getVariableMapper().setVariable("answer",
                factory.createValueExpression(context, "${1 + 2}", Long.class));
        ValueExpression ve = factory.createValueExpression(context, "${answer * 2}", Long.class);

        Assert.assertEquals(Long.valueOf(6), ve.getValue(context));

        Assert.assertEquals(List.of("${answer * 2}", "${1 + 2}"), listener.getBeforeEvaluationExpressions());
        Assert.assertEquals(List.of("${1 + 2}", "${answer * 2}"), listener.getAfterEvaluationExpressions());
    }


    /*
     * Methods other than ValueExpression.getValue(), ValueExpression.setValue() and MethodExpression.invoke() do not
     * notify the listener.
     */
    @Test
    public void testValueExpressionOtherMethodsDoNotNotify() {
        VariableFixture f = new VariableFixture();
        ValueExpression ve = f.factory.createValueExpression(f.context, "${bean.name}", String.class);

        Assert.assertEquals(String.class, ve.getExpectedType());
        Assert.assertEquals("${bean.name}", ve.getExpressionString());
        Assert.assertFalse(ve.isLiteralText());
        Assert.assertFalse(ve.isReadOnly(f.context));
        Assert.assertEquals(String.class, ve.getType(f.context));
        Assert.assertNotNull(ve.getValueReference(f.context));
        ve.equals(ve);
        ve.hashCode();
        ve.toString();

        Assert.assertEquals(0, f.listener.getBeforeEvaluationExpressions().size());
        Assert.assertEquals(0, f.listener.getAfterEvaluationExpressions().size());
    }


    @Test
    public void testMethodExpressionOtherMethodsDoNotNotify() {
        VariableFixture f = new VariableFixture();
        MethodExpression me = f.factory.createMethodExpression(f.context, "${bean.setName}", null,
                new Class<?>[] { String.class });
        MethodExpression meWithParameters = f.factory.createMethodExpression(f.context, "${bean.getName()}",
                String.class, new Class<?>[0]);

        Assert.assertEquals("${bean.setName}", me.getExpressionString());
        Assert.assertFalse(me.isLiteralText());
        Assert.assertFalse(me.isParametersProvided());
        Assert.assertNotNull(me.getMethodInfo(f.context));
        Assert.assertTrue(meWithParameters.isParametersProvided());
        Assert.assertNotNull(meWithParameters.getMethodInfo(f.context));
        Assert.assertNotNull(meWithParameters.getMethodReference(f.context));
        me.hashCode();
        me.toString();

        Assert.assertEquals(0, f.listener.getBeforeEvaluationExpressions().size());
        Assert.assertEquals(0, f.listener.getAfterEvaluationExpressions().size());
    }


    @Test
    public void testLiteralMethodExpression() {
        ExpressionFactory factory = ELManager.getExpressionFactory();
        ELContext context = new ELManager().getELContext();
        TesterEvaluationListener listener = new TesterEvaluationListener();
        context.addEvaluationListener(listener);

        String expression = "plain text";
        MethodExpression me = factory.createMethodExpression(context, expression, String.class, new Class<?>[0]);

        Assert.assertTrue(me.isLiteralText());
        Assert.assertNotNull(me.getMethodInfo(context));
        Assert.assertNotNull(me.getMethodReference(context));
        me.toString();
        Assert.assertEquals(0, listener.getBeforeEvaluationExpressions().size());
        Assert.assertEquals(0, listener.getAfterEvaluationExpressions().size());

        Assert.assertEquals(expression, me.invoke(context, null));

        Assert.assertEquals(List.of(expression), listener.getBeforeEvaluationExpressions());
        Assert.assertEquals(List.of(expression), listener.getAfterEvaluationExpressions());
    }


    /*
     * Registers a TesterBean as the variable "bean" using ExpressionFactory.createValueExpression(Object, Class) and
     * adds a listener.
     */
    private static class VariableFixture {
        final ExpressionFactory factory = ELManager.getExpressionFactory();
        final ELContext context = new ELManager().getELContext();
        final TesterBean bean = new TesterBean("test");
        final TesterEvaluationListener listener = new TesterEvaluationListener();

        VariableFixture() {
            context.getVariableMapper().setVariable("bean", factory.createValueExpression(bean, TesterBean.class));
            context.addEvaluationListener(listener);
        }

        void assertEvaluatedOnce(String expression) {
            Assert.assertEquals(List.of(expression), listener.getBeforeEvaluationExpressions());
            Assert.assertEquals(List.of(expression), listener.getAfterEvaluationExpressions());
        }
    }
}
