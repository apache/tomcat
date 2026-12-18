/*
 *  Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements.  See the NOTICE file distributed with
 *  this work for additional information regarding copyright ownership.
 *  The ASF licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.apache.catalina.ha.context;

import java.io.File;
import java.io.IOException;
import java.io.Serializable;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletContextAttributeEvent;
import jakarta.servlet.ServletContextAttributeListener;
import jakarta.servlet.ServletContextEvent;
import jakarta.servlet.ServletContextListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.Host;
import org.apache.catalina.LifecycleException;
import org.apache.catalina.core.StandardContext;
import org.apache.catalina.core.StandardHost;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.catalina.tribes.ErrorHandler;
import org.apache.catalina.tribes.Member;
import org.apache.catalina.tribes.UniqueId;
import org.apache.catalina.tribes.group.GroupChannel;
import org.apache.catalina.tribes.membership.MemberImpl;
import org.apache.catalina.tribes.tipis.ReplicatedMap;
import org.apache.tomcat.util.buf.ByteChunk;

public class TestReplicatedContext extends TomcatBaseTest {

    @Test
    public void testBug57425() throws LifecycleException, IOException {
        Tomcat tomcat = getTomcatInstance();
        Host host = tomcat.getHost();
        if (host instanceof StandardHost) {
            ((StandardHost) host).setContextClass(ReplicatedContext.class.getName());
        }

        File root = new File("test/webapp");
        Context context = tomcat.addWebapp(host, "", root.getAbsolutePath());

        Tomcat.addServlet(context, "test", new AccessContextServlet());
        context.addServletMapping("/access", "test");

        tomcat.start();

        ByteChunk result = getUrl("http://localhost:" + getPort() + "/access");

        Assert.assertEquals("OK", result.toString());

    }

    private static class AccessContextServlet extends HttpServlet {

        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            getServletContext().setAttribute("NULL", null);
            resp.getWriter().print("OK");
        }
    }

    @Test
    public void testInternalAttributesNotReplicated() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Host host = tomcat.getHost();
        if (host instanceof StandardHost) {
            ((StandardHost) host).setContextClass(ReplicatedContext.class.getName());
        }

        File root = new File("test/webapp");
        Context context = tomcat.addWebapp(host, "", root.getAbsolutePath());
        tomcat.start();

        ServletContext servletContext = context.getServletContext();

        String[] names = { "java.test.attr", "javax.test.attr", "jakarta.test.attr", "org.apache.test.attr" };
        for (String name : names) {
            servletContext.setAttribute(name, "value");
        }
        servletContext.setAttribute("test.attr", "value");

        ReplicatedContext.ReplApplContext replApplContext = getReplApplContext(context);
        Map<String,Object> replicated = replApplContext.getAttributeMap();

        for (String name : names) {
            Assert.assertEquals("value", servletContext.getAttribute(name));
            Assert.assertFalse("Attribute should not be replicated: " + name, replicated.containsKey(name));
            Assert.assertTrue("Attribute should be stored locally: " + name,
                    replApplContext.tomcatAttributes.containsKey(name));
        }

        Assert.assertEquals("value", servletContext.getAttribute("test.attr"));
        Assert.assertTrue("Attribute should be replicated", replicated.containsKey("test.attr"));
    }

    @Test
    public void testReadOnlyAttributeEnforcedLocally() throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Host host = tomcat.getHost();
        if (host instanceof StandardHost) {
            ((StandardHost) host).setContextClass(ReplicatedContext.class.getName());
        }

        File root = new File("test/webapp");
        Context context = tomcat.addWebapp(host, "", root.getAbsolutePath());
        tomcat.start();

        ServletContext servletContext = context.getServletContext();

        // The temp dir is set (and made read only) during context start, while the
        // attribute is still stored locally rather than in the replicated map
        ReplicatedContext.ReplApplContext replApplContext = getReplApplContext(context);
        Object tempDir = replApplContext.tomcatAttributes.get(ServletContext.TEMPDIR);
        Assert.assertNotNull("Temp dir attribute should be stored locally", tempDir);
        Assert.assertFalse("Temp dir attribute should not be replicated",
                replApplContext.getAttributeMap().containsKey(ServletContext.TEMPDIR));

        // Attempts to replace or remove the read only attribute must be ignored
        servletContext.setAttribute(ServletContext.TEMPDIR, "unexpected");
        Assert.assertSame(tempDir, servletContext.getAttribute(ServletContext.TEMPDIR));

        servletContext.removeAttribute(ServletContext.TEMPDIR);
        Assert.assertSame(tempDir, servletContext.getAttribute(ServletContext.TEMPDIR));
    }

    @Test
    public void testStopDoesNotRemoveAttributesOfOtherNodes() throws Exception {
        CountingChannel channel = new CountingChannel();
        Context context = startContextWithReplicatedMap(channel);
        ServletContext servletContext = context.getServletContext();

        servletContext.setAttribute("shared", "value");
        servletContext.setAttribute("local", new Object());
        int sent = channel.sendCalls.get();

        context.stop();

        Assert.assertEquals("Stopping the context must not send a message to the other nodes", sent,
                channel.sendCalls.get());
    }

    @Test
    public void testRemoveAttributeStillNotifiesOtherNodes() throws Exception {
        CountingChannel channel = new CountingChannel();
        Context context = startContextWithReplicatedMap(channel);
        ServletContext servletContext = context.getServletContext();

        servletContext.setAttribute("shared", "value");
        int sent = channel.sendCalls.get();
        servletContext.removeAttribute("shared");

        Assert.assertEquals(sent + 1, channel.sendCalls.get());
    }

    @Test
    public void testStartupAttributeStaysLocal() throws Exception {
        CountingChannel channel = new CountingChannel();
        Context context = startContextWithReplicatedMap(channel, "startup", "old");
        ServletContext servletContext = context.getServletContext();

        Assert.assertEquals("old", servletContext.getAttribute("startup"));
        Assert.assertFalse(getReplApplContext(context).getAttributeMap().containsKey("startup"));
        Assert.assertEquals(0, channel.sendCalls.get());
    }

    @Test
    public void testSetAttributeReplacesStartupAttribute() throws Exception {
        CountingChannel channel = new CountingChannel();
        Context context = startContextWithReplicatedMap(channel, "startup", "old");
        ServletContext servletContext = context.getServletContext();
        List<Object> replaced = new ArrayList<>();
        context.setApplicationEventListeners(new Object[] { new ServletContextAttributeListener() {
            @Override
            public void attributeReplaced(ServletContextAttributeEvent event) {
                replaced.add(event.getValue());
            }
        } });

        servletContext.setAttribute("startup", "new");

        Assert.assertEquals("new", servletContext.getAttribute("startup"));
        Assert.assertEquals("new", getReplApplContext(context).getAttributeMap().get("startup"));
        Assert.assertEquals(1, channel.sendCalls.get());
        Assert.assertEquals(1, replaced.size());
        Assert.assertEquals("old", replaced.get(0));
    }

    @Test
    public void testReplicatedValueTakesPrecedenceOverStartupAttribute() throws Exception {
        CountingChannel channel = new CountingChannel();
        Context context = startContextWithReplicatedMap(channel, "startup", "old");

        getReplApplContext(context).getAttributeMap().put("startup", "fromOtherNode");

        Assert.assertEquals("fromOtherNode", context.getServletContext().getAttribute("startup"));
    }

    @Test
    public void testSetAttributeWhileStoppingReplacesReplicatedValue() throws Exception {
        CountingChannel channel = new CountingChannel();
        Context context = startContextWithReplicatedMap(channel);
        List<Object> replaced = new ArrayList<>();
        List<Object> read = new ArrayList<>();
        stopWithDestroyAction(context, replaced, null, read,
                servletContext -> servletContext.setAttribute("shared", "new"), channel);

        Assert.assertEquals(Collections.singletonList("new"), read);
        Assert.assertEquals(Collections.singletonList("old"), replaced);
    }

    @Test
    public void testSetAttributeWhileStoppingWithoutReplicatedMap() throws Exception {
        CountingChannel channel = new CountingChannel();
        Context context = startContext(channel, "startup", "value", false);
        // A startup attribute is stored locally and visible
        Assert.assertEquals("value", context.getServletContext().getAttribute("startup"));
        List<Object> replaced = new ArrayList<>();
        List<Object> read = new ArrayList<>();
        stopWithDestroyAction(context, replaced, null, read,
                servletContext -> servletContext.setAttribute("shared", "new"), channel);

        Assert.assertEquals(Collections.singletonList("new"), read);
        Assert.assertEquals(Collections.singletonList("old"), replaced);
    }

    @Test
    public void testRemoveAttributeWhileStoppingDoesNotNotifyOtherNodes() throws Exception {
        CountingChannel channel = new CountingChannel();
        Context context = startContextWithReplicatedMap(channel);
        List<Object> removed = new ArrayList<>();
        List<Object> read = new ArrayList<>();
        stopWithDestroyAction(context, null, removed, read,
                servletContext -> servletContext.removeAttribute("shared"), channel);

        Assert.assertEquals(Collections.singletonList(null), read);
        Assert.assertEquals(Collections.singletonList("old"), removed);
    }

    @Test
    public void testSetAttributeNullWhileStoppingDoesNotNotifyOtherNodes() throws Exception {
        CountingChannel channel = new CountingChannel();
        Context context = startContextWithReplicatedMap(channel);
        List<Object> removed = new ArrayList<>();
        List<Object> read = new ArrayList<>();
        stopWithDestroyAction(context, null, removed, read,
                servletContext -> servletContext.setAttribute("shared", null), channel);

        Assert.assertEquals(Collections.singletonList(null), read);
        Assert.assertEquals(Collections.singletonList("old"), removed);
    }

    /*
     * A startup attribute is local to the node. A value replicated from another node takes precedence over it but
     * does not replace it, so the startup value is visible again once the other node removes the replicated value.
     */
    @Test
    public void testReplicatedRemovalRevealsStartupAttribute() throws Exception {
        CountingChannel channel = new CountingChannel();
        Context context = startContextWithReplicatedMap(channel, "startup", "old");
        ServletContext servletContext = context.getServletContext();
        ReplicatedMap<String,Object> map = getReplicatedMap(context);

        // Changes made by another node arrive in the replicated map without this node sending anything
        map.put("startup", "fromOtherNode", false);
        Assert.assertEquals("fromOtherNode", servletContext.getAttribute("startup"));
        Assert.assertEquals(1, Collections.frequency(Collections.list(servletContext.getAttributeNames()), "startup"));

        map.remove("startup", false);
        Assert.assertEquals("old", servletContext.getAttribute("startup"));
        Assert.assertEquals(1, Collections.frequency(Collections.list(servletContext.getAttributeNames()), "startup"));
        Assert.assertEquals(0, channel.sendCalls.get());
    }

    /*
     * The internal attributes are never replicated so they are only ever read from the local store.
     */
    @Test
    public void testInternalAttributeIsOnlyReadLocally() throws Exception {
        CountingChannel channel = new CountingChannel();
        Context context = startContextWithReplicatedMap(channel);
        ServletContext servletContext = context.getServletContext();
        ReplicatedMap<String,Object> map = getReplicatedMap(context);

        // A node should not replicate an internal attribute but, if one does, it is ignored
        map.put("org.apache.test.missing", "fromOtherNode", false);
        Assert.assertNull(servletContext.getAttribute("org.apache.test.missing"));

        servletContext.setAttribute("org.apache.test.present", "local");
        map.put("org.apache.test.present", "fromOtherNode", false);
        Assert.assertEquals("local", servletContext.getAttribute("org.apache.test.present"));
        Assert.assertEquals(0, channel.sendCalls.get());
    }

    @Test(expected = NullPointerException.class)
    public void testSetAttributeNullName() throws Exception {
        Context context = startContextWithReplicatedMap(new CountingChannel());
        context.getServletContext().setAttribute(null, "value");
    }

    /*
     * Sets the attribute "shared" to "old" while the context is running, then stops the context. The action is run
     * from contextDestroyed and the value of "shared" is read after it. Nothing may be sent to the other nodes.
     */
    private void stopWithDestroyAction(Context context, List<Object> replaced, List<Object> removed, List<Object> read,
            Consumer<ServletContext> action, CountingChannel channel) {
        context.setApplicationEventListeners(new Object[] { new ServletContextAttributeListener() {
            @Override
            public void attributeReplaced(ServletContextAttributeEvent event) {
                if (replaced != null) {
                    replaced.add(event.getValue());
                }
            }

            @Override
            public void attributeRemoved(ServletContextAttributeEvent event) {
                if (removed != null) {
                    removed.add(event.getValue());
                }
            }
        } });
        context.setApplicationLifecycleListeners(new Object[] { new ServletContextListener() {
            @Override
            public void contextDestroyed(ServletContextEvent event) {
                action.accept(event.getServletContext());
                read.add(event.getServletContext().getAttribute("shared"));
            }
        } });
        context.getServletContext().setAttribute("shared", "old");
        int sent = channel.sendCalls.get();

        try {
            context.stop();
        } catch (LifecycleException e) {
            throw new IllegalStateException(e);
        }

        Assert.assertEquals(sent, channel.sendCalls.get());
    }

    private Context startContextWithReplicatedMap(CountingChannel channel) throws Exception {
        return startContextWithReplicatedMap(channel, null, null);
    }

    private Context startContextWithReplicatedMap(CountingChannel channel, String startupName,
            Object startupValue) throws Exception {
        return startContext(channel, startupName, startupValue, true);
    }

    private Context startContext(CountingChannel channel, String startupName, Object startupValue,
            boolean replicatedMap) throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Host host = tomcat.getHost();
        if (host instanceof StandardHost) {
            ((StandardHost) host).setContextClass(ReplicatedContext.class.getName());
        }
        File root = new File("test/webapp");
        ReplicatedContext context = (ReplicatedContext) tomcat.addWebapp(host, "", root.getAbsolutePath());
        if (startupName != null) {
            context.addServletContainerInitializer(
                    (c, ctx) -> ctx.setAttribute(startupName, startupValue), null);
        }
        tomcat.start();
        if (!replicatedMap) {
            return context;
        }

        // Without a cluster, the context uses a local attribute map, so replace it with a replicated one
        ReplicatedMap<String,Object> map =
                new ReplicatedMap<>(context, channel, 1000, "TestReplicatedContext", null) {
                    {
                        memberAlive(new MemberImpl("localhost", 4040, -1));
                    }
                };
        getReplApplContext(context).setAttributeMap(map);
        return context;
    }

    private static final class CountingChannel extends GroupChannel {

        private final AtomicInteger sendCalls = new AtomicInteger();

        @Override
        public Member getMember(Member mbr) {
            return mbr;
        }

        @Override
        public UniqueId send(Member[] destination, Serializable msg, int options, ErrorHandler handler) {
            sendCalls.incrementAndGet();
            return new UniqueId();
        }
    }

    @SuppressWarnings("unchecked")
    private static ReplicatedMap<String,Object> getReplicatedMap(Context context) throws Exception {
        return (ReplicatedMap<String,Object>) getReplApplContext(context).getAttributeMap();
    }

    private static ReplicatedContext.ReplApplContext getReplApplContext(Context context) throws Exception {
        Field field = StandardContext.class.getDeclaredField("context");
        field.setAccessible(true);
        return (ReplicatedContext.ReplApplContext) field.get(context);
    }
}
