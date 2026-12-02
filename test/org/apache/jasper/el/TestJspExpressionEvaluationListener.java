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
package org.apache.jasper.el;

import java.util.List;

import jakarta.el.ELContext;
import jakarta.el.ELManager;
import jakarta.el.ExpressionFactory;
import jakarta.el.MethodExpression;
import jakarta.el.TesterBean;
import jakarta.el.TesterEvaluationListener;
import jakarta.el.ValueExpression;

import org.junit.Assert;
import org.junit.Test;

/*
 * The JSP wrappers add the location of the expression to any exception. The wrapped expression notifies the
 * EvaluationListener so the wrappers must not.
 */
public class TestJspExpressionEvaluationListener {

    private final ExpressionFactory factory = ELManager.getExpressionFactory();
    private final ELContext context = new ELManager().getELContext();
    private final TesterBean bean = new TesterBean("test");
    private final TesterEvaluationListener listener = new TesterEvaluationListener();

    private void setup() {
        context.getVariableMapper().setVariable("bean", factory.createValueExpression(bean, TesterBean.class));
        context.addEvaluationListener(listener);
    }


    @Test
    public void testValueExpressionGetValue() {
        setup();
        String expression = "${bean.name}";
        ValueExpression ve = new JspValueExpression("mark", factory.createValueExpression(context, expression,
                String.class));

        Assert.assertEquals("test", ve.getValue(context));

        assertEvaluatedOnce(expression);
    }


    @Test
    public void testValueExpressionSetValue() {
        setup();
        String expression = "${bean.name}";
        ValueExpression ve = new JspValueExpression("mark", factory.createValueExpression(context, expression,
                String.class));

        ve.setValue(context, "updated");

        Assert.assertEquals("updated", bean.getName());
        assertEvaluatedOnce(expression);
    }


    @Test
    public void testValueExpressionOtherMethods() {
        setup();
        ValueExpression ve = new JspValueExpression("mark", factory.createValueExpression(context, "${bean.name}",
                String.class));

        Assert.assertFalse(ve.isReadOnly(context));
        Assert.assertEquals(String.class, ve.getType(context));
        ve.getValueReference(context);

        assertNotEvaluated();
    }


    @Test
    public void testMethodExpressionInvoke() {
        setup();
        String expression = "${bean.setName}";
        MethodExpression me = new JspMethodExpression("mark", factory.createMethodExpression(context, expression,
                null, new Class<?>[] { String.class }));

        me.invoke(context, new Object[] { "invoked" });

        Assert.assertEquals("invoked", bean.getName());
        assertEvaluatedOnce(expression);
    }


    @Test
    public void testMethodExpressionOtherMethods() {
        setup();
        MethodExpression me = new JspMethodExpression("mark", factory.createMethodExpression(context,
                "${bean.getName()}", String.class, new Class<?>[0]));

        Assert.assertNotNull(me.getMethodInfo(context));
        Assert.assertNotNull(me.getMethodReference(context));

        assertNotEvaluated();
    }


    private void assertEvaluatedOnce(String expression) {
        Assert.assertEquals(List.of(expression), listener.getBeforeEvaluationExpressions());
        Assert.assertEquals(List.of(expression), listener.getAfterEvaluationExpressions());
    }


    private void assertNotEvaluated() {
        Assert.assertEquals(0, listener.getBeforeEvaluationExpressions().size());
        Assert.assertEquals(0, listener.getAfterEvaluationExpressions().size());
    }
}
