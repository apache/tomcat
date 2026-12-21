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
package org.apache.naming;

import java.util.HashMap;
import java.util.Hashtable;
import java.util.Map;

import javax.naming.Context;
import javax.naming.NameClassPair;
import javax.naming.NamingEnumeration;
import javax.naming.NamingException;

import org.junit.After;
import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.LifecycleListener;
import org.apache.catalina.core.NamingContextListener;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.naming.factory.ResourceLinkFactory;
import org.apache.tomcat.util.descriptor.web.ContextEnvironment;
import org.apache.tomcat.util.descriptor.web.ContextResourceLink;

public class TestNamingContext extends TomcatBaseTest {

    private static final String COMP_ENV = "comp/env";
    private static final String MODULE_ENV = "module/env";
    private static final String GLOBAL_NAME = "global";
    private static final String LOCAL_NAME = "local";
    private static final String DATA = "Cabbage";


    @Test
    public void testGlobalNaming() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        tomcat.enableNaming();

        org.apache.catalina.Context ctx = getProgrammaticRootContext();

        tomcat.start();

        Context webappInitial = ContextBindings.getContext(ctx);

        // Nothing added at the moment so should be null
        Object obj = doLookup(webappInitial, COMP_ENV + "/" + LOCAL_NAME);
        Assert.assertNull(obj);

        ContextEnvironment ce = new ContextEnvironment();
        ce.setName(GLOBAL_NAME);
        ce.setValue(DATA);
        ce.setType(DATA.getClass().getName());

        tomcat.getServer().getGlobalNamingResources().addEnvironment(ce);

        // No link so still should be null
        obj = doLookup(webappInitial, COMP_ENV + "/" + LOCAL_NAME);
        Assert.assertNull(obj);

        // Now add a resource link to the context
        ContextResourceLink crl = new ContextResourceLink();
        crl.setGlobal(GLOBAL_NAME);
        crl.setName(LOCAL_NAME);
        crl.setType(DATA.getClass().getName());
        ctx.getNamingResources().addResourceLink(crl);

        // Link exists so should be OK now
        obj = doLookup(webappInitial, COMP_ENV + "/" + LOCAL_NAME);
        Assert.assertEquals(DATA, obj);

        // Try shortcut
        ResourceLinkFactory factory = new ResourceLinkFactory();
        ResourceLinkRef rlr = new ResourceLinkRef(DATA.getClass().getName(), GLOBAL_NAME, null, null);
        obj = factory.getObjectInstance(rlr, null, null, null);
        Assert.assertEquals(DATA, obj);

        // Remove the link
        ctx.getNamingResources().removeResourceLink(LOCAL_NAME);

        // No link so should be null
        obj = doLookup(webappInitial, COMP_ENV + "/" + LOCAL_NAME);
        Assert.assertNull(obj);

        // Shortcut should fail too
        obj = factory.getObjectInstance(rlr, null, null, null);
        Assert.assertNull(obj);
    }


    @Test
    public void testListReportsReferencedClassName() throws Exception {
        Context context = new NamingContext(new Hashtable<>(), "test");
        context.bind("resource", new ResourceRef("javax.sql.DataSource", null, null, null, false));
        context.bind("text", "value");
        context.bind("untyped", new ResourceRef(null, null, null, null, false));

        Map<String,String> classNames = new HashMap<>();
        NamingEnumeration<NameClassPair> names = context.list("");
        while (names.hasMore()) {
            NameClassPair pair = names.next();
            classNames.put(pair.getName(), pair.getClassName());
        }

        Assert.assertEquals("javax.sql.DataSource", classNames.get("resource"));
        Assert.assertEquals("java.lang.String", classNames.get("text"));
        // No type, so the class of the reference is the best that can be reported
        Assert.assertEquals(ResourceRef.class.getName(), classNames.get("untyped"));
    }


    @After
    public void resetResourceLinkGlobalContext() {
        // The test below installs a private global context in a static field
        ResourceLinkFactory.setGlobalContext(null);
    }


    @Test
    public void testResourceLinkWithoutGlobalIsRejectedBeforeBinding() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        tomcat.enableNaming();

        org.apache.catalina.Context ctx = getProgrammaticRootContext();
        tomcat.start();

        ContextResourceLink crl = new ContextResourceLink();
        crl.setName(LOCAL_NAME);
        crl.setType(DATA.getClass().getName());
        try {
            ctx.getNamingResources().addResourceLink(crl);
            Assert.fail("Expected an IllegalArgumentException for the missing global attribute");
        } catch (IllegalArgumentException iae) {
            Assert.assertTrue(iae.getMessage(), iae.getMessage().contains(LOCAL_NAME));
        }

        // The rejected link must not have been bound
        Assert.assertNull(doLookup(ContextBindings.getContext(ctx), COMP_ENV + "/" + LOCAL_NAME));
    }


    @Test
    public void testResourceLinkWithoutGlobalName() {
        // Use a private context to keep the global context validation out of
        // the way, whatever test order is used within the JVM
        Context context = new NamingContext(new Hashtable<>(), "test");
        ResourceLinkFactory.setGlobalContext(context);

        // A resource link without a global name is a configuration error that
        // must be reported as such, not as a NullPointerException
        try {
            ResourceLinkFactory.registerGlobalResourceAccess(context, LOCAL_NAME, null);
            Assert.fail("Expected an IllegalArgumentException for the missing global name");
        } catch (IllegalArgumentException iae) {
            // Expected
        }

        try {
            ResourceLinkFactory.registerGlobalResourceAccess(context, null, GLOBAL_NAME);
            Assert.fail("Expected an IllegalArgumentException for the missing local name");
        } catch (IllegalArgumentException iae) {
            // Expected
        }
    }


    @Test
    public void testCloseOnReadOnlyContextDoesNotThrow() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        tomcat.enableNaming();

        org.apache.catalina.Context ctx = getProgrammaticRootContext();
        tomcat.start();

        // After startup, the webapp's naming context is read-only
        Context webappInitial = ContextBindings.getContext(ctx);

        // close() on a read-only context should be a no-op, not throw
        // This is what the Jakarta EE TCK expects (com.sun.ts.tests.ejb30.lite.naming.context Client#close)
        webappInitial.close();

        // Verify the context is still usable after close()
        Object obj = doLookup(webappInitial, COMP_ENV + "/" + LOCAL_NAME);
        Assert.assertNull(obj);
    }


    @Test
    public void testModuleEquivalentToComp() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        tomcat.enableNaming();

        org.apache.catalina.Context ctx = getProgrammaticRootContext();

        tomcat.start();

        // Equivalent to: Context initContext = new InitialContext();
        Context webappInitial = ContextBindings.getContext(ctx);

        // Make it writable (it is normally read-only)
        String namingContextName = null;
        LifecycleListener[] listeners = ctx.findLifecycleListeners();
        for (LifecycleListener listener : listeners) {
            if (listener instanceof NamingContextListener) {
                NamingContextListener namingListener = (NamingContextListener) listener;
                namingContextName = namingListener.getName();
                break;
            }
        }
        ContextAccessController.setWritable(namingContextName, ctx.getNamingToken());

        // Nothing created so should be null
        Object obj = doLookup(webappInitial, COMP_ENV + "/" + LOCAL_NAME);
        Assert.assertNull(obj);
        obj = doLookup(webappInitial, MODULE_ENV + "/" + LOCAL_NAME);
        Assert.assertNull(obj);

        // Create in java:comp/env
        webappInitial.bind(COMP_ENV + "/" + LOCAL_NAME, DATA);

        // Check it was created in java:comp/env and java:module/env
        obj = doLookup(webappInitial, COMP_ENV + "/" + LOCAL_NAME);
        Assert.assertEquals(DATA,  obj);
        obj = doLookup(webappInitial, MODULE_ENV + "/" + LOCAL_NAME);
        Assert.assertEquals(DATA,  obj);

        // Remove it
        webappInitial.unbind(COMP_ENV + "/" + LOCAL_NAME);

        // Create in java:module/env
        webappInitial.bind(MODULE_ENV + "/" + LOCAL_NAME, DATA);

        // Check it was created in java:comp/env and java:module/env
        obj = doLookup(webappInitial, COMP_ENV + "/" + LOCAL_NAME);
        Assert.assertEquals(DATA,  obj);
        obj = doLookup(webappInitial, MODULE_ENV + "/" + LOCAL_NAME);
        Assert.assertEquals(DATA,  obj);
    }


    private Object doLookup(Context context, String name) {
        Object result = null;
        try {
            result = context.lookup(name);
        } catch (NamingException nnfe) {
            // Ignore
        }
        return result;
    }
}
