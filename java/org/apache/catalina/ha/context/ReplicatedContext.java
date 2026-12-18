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
package org.apache.catalina.ha.context;

import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import jakarta.servlet.ServletContext;

import org.apache.catalina.Globals;
import org.apache.catalina.LifecycleException;
import org.apache.catalina.Loader;
import org.apache.catalina.core.ApplicationContext;
import org.apache.catalina.core.StandardContext;
import org.apache.catalina.ha.CatalinaCluster;
import org.apache.catalina.tribes.Channel;
import org.apache.catalina.tribes.tipis.AbstractReplicatedMap;
import org.apache.catalina.tribes.tipis.AbstractReplicatedMap.MapOwner;
import org.apache.catalina.tribes.tipis.ReplicatedMap;
import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;
import org.apache.tomcat.util.res.StringManager;

/**
 * Replicated context that supports session replication across cluster nodes.
 */
public class ReplicatedContext extends StandardContext implements MapOwner {
    /**
     * Options for sending map updates.
     */
    private int mapSendOptions = Channel.SEND_OPTIONS_DEFAULT;
    private static final Log log = LogFactory.getLog(ReplicatedContext.class);
    /**
     * Default replication timeout in milliseconds.
     */
    protected static final long DEFAULT_REPL_TIMEOUT = 15000;// 15 seconds
    private static final StringManager sm = StringManager.getManager(ReplicatedContext.class);

    /**
     * Default constructor.
     */
    public ReplicatedContext() {
        super();
    }

    /**
     * Start this component and implement the requirements of
     * {@link org.apache.catalina.util.LifecycleBase#startInternal()}.
     *
     * @exception LifecycleException if this component detects a fatal error that prevents this component from being
     *                                   used
     */
    @Override
    protected void startInternal() throws LifecycleException {
        super.startInternal();
        try {
            CatalinaCluster catclust = (CatalinaCluster) this.getCluster();
            if (catclust != null) {
                ReplicatedMap<String,Object> map = new ReplicatedMap<>(this, catclust.getChannel(),
                        DEFAULT_REPL_TIMEOUT, getName(), getClassLoaders());
                map.setChannelSendOptions(mapSendOptions);
                ((ReplApplContext) this.context).setAttributeMap(map);
            }
        } catch (Exception e) {
            log.error(sm.getString("replicatedContext.startUnable", getName()), e);
            throw new LifecycleException(sm.getString("replicatedContext.startFailed", getName()), e);
        }
    }

    /**
     * Stop this component and implement the requirements of
     * {@link org.apache.catalina.util.LifecycleBase#stopInternal()}.
     *
     * @exception LifecycleException if this component detects a fatal error that prevents this component from being
     *                                   used
     */
    @Override
    protected void stopInternal() throws LifecycleException {

        Map<String,Object> map = this.context != null ? ((ReplApplContext) this.context).getAttributeMap() : null;

        super.stopInternal();

        if (map instanceof ReplicatedMap) {
            ((ReplicatedMap<?,?>) map).breakdown();
        }

    }


    /**
     * Set the options for sending map updates. The value is only used when
     * the context (re)starts.
     *
     * @param mapSendOptions the send options
     */
    public void setMapSendOptions(int mapSendOptions) {
        this.mapSendOptions = mapSendOptions;
    }

    /**
     * Return the options for sending map updates.
     *
     * @return the send options
     */
    public int getMapSendOptions() {
        return mapSendOptions;
    }

    /**
     * Return the class loaders to use for serialization.
     *
     * @return the class loaders
     */
    public ClassLoader[] getClassLoaders() {
        Loader loader;
        ClassLoader classLoader = null;
        loader = this.getLoader();
        if (loader != null) {
            classLoader = loader.getClassLoader();
        }
        Thread currentThread = Thread.currentThread();
        if (classLoader == null) {
            classLoader = currentThread.getContextClassLoader();
        }
        if (classLoader == currentThread.getContextClassLoader()) {
            return new ClassLoader[] { classLoader };
        } else {
            return new ClassLoader[] { classLoader, currentThread.getContextClassLoader() };
        }
    }

    @Override
    public ServletContext getServletContext() {
        if (context == null) {
            synchronized (this) {
                if (context == null) {
                    context = new ReplApplContext(this);
                    if (getAltDDName() != null) {
                        context.setAttribute(Globals.ALT_DD_ATTR, getAltDDName());
                    }
                }
            }
        }

        return ((ReplApplContext) context).getFacade();

    }


    /**
     * Application context implementation for replicated contexts.
     */
    protected static class ReplApplContext extends ApplicationContext {
        /**
         * Attribute name prefixes reserved for internal use: the namespaces reserved by the Servlet
         * specification and Tomcat's own namespace. Attributes using these names likely contain node
         * specific state and must therefore never be replicated.
         */
        private static final String[] NON_REPLICATED_ATTRIBUTE_PREFIXES = { "java.", "javax.", "jakarta.",
                "org.apache." };

        /**
         * Check if an attribute with the given name is an internal attribute that must not be replicated.
         *
         * @param attributeName The attribute name
         *
         * @return {@code true} if the attribute name starts with one of the internal prefixes
         */
        private static boolean isNonReplicatedAttribute(String attributeName) {
            for (String prefix : NON_REPLICATED_ATTRIBUTE_PREFIXES) {
                if (attributeName.startsWith(prefix)) {
                    return true;
                }
            }
            return false;
        }

        /**
         * Map for Tomcat-specific attributes that should not be replicated.
         */
        protected final Map<String,Object> tomcatAttributes = new ConcurrentHashMap<>();

        /**
         * Create a new instance.
         *
         * @param context the replicated context
         */
        public ReplApplContext(ReplicatedContext context) {
            super(context);
        }

        /**
         * Return the parent replicated context.
         *
         * @return the parent context
         */
        protected ReplicatedContext getParent() {
            return (ReplicatedContext) getContext();
        }

        @Override
        protected ServletContext getFacade() {
            return super.getFacade();
        }

        /**
         * Return the attribute map.
         *
         * @return the attribute map
         */
        public Map<String,Object> getAttributeMap() {
            return this.attributes;
        }

        /**
         * Set the attribute map.
         *
         * @param map the new attribute map
         */
        public void setAttributeMap(Map<String,Object> map) {
            this.attributes = map;
        }

        @Override
        protected boolean isAttributeStored(String name) {
            return super.isAttributeStored(name) || tomcatAttributes.containsKey(name);
        }

        /**
         * Remove an attribute from the attribute map without notifying the other nodes.
         *
         * @param name The attribute name
         *
         * @return The removed value, or {@code null} if there was none
         */
        private Object removeFromAttributeMap(String name) {
            if (attributes instanceof AbstractReplicatedMap<?,?>) {
                return ((AbstractReplicatedMap<?,?>) attributes).remove(name, false);
            }
            return attributes.remove(name);
        }

        /**
         * Check if a change to the attribute with the given name must be kept to this node. That is the case for the
         * internal attributes and for any attribute while this node is not available, for example because it is
         * starting or stopping, as such a node must not change the attributes of the other nodes.
         *
         * @param name The attribute name
         *
         * @return {@code true} if a change to the attribute must not be sent to the other nodes
         */
        private boolean isLocalChange(String name) {
            return !getParent().getState().isAvailable() || isNonReplicatedAttribute(name);
        }

        @Override
        public void removeAttribute(String name) {
            if (isReadOnlyAttribute(name)) {
                return;
            }
            Object localValue = tomcatAttributes.remove(name);
            Object value = isLocalChange(name) ? removeFromAttributeMap(name) : attributes.remove(name);
            if (value == null) {
                value = localValue;
            }
            if (value != null) {
                fireContextAttributeRemoved(name, value);
            }
        }

        @Override
        public void setAttribute(String name, Object value) {
            if (name == null) {
                throw new NullPointerException(sm.getString("applicationContext.setAttribute.namenull"));
            }
            if (value == null) {
                removeAttribute(name);
                return;
            }
            if (isReadOnlyAttribute(name)) {
                return;
            }
            Object oldValue;
            if (isLocalChange(name)) {
                oldValue = tomcatAttributes.put(name, value);
                // The local value replaces one set while running. Do not remove it from the other nodes.
                Object replacedValue = removeFromAttributeMap(name);
                if (replacedValue != null) {
                    oldValue = replacedValue;
                }
            } else {
                // Store in the attribute map first so a value set during startup is replaced without a gap
                oldValue = attributes.put(name, value);
                Object localValue = tomcatAttributes.remove(name);
                if (oldValue == null) {
                    oldValue = localValue;
                }
            }
            // Neither store fires the event
            fireContextAttributeAddedOrReplaced(oldValue != null, name, oldValue != null ? oldValue : value);
        }

        @Override
        public Object getAttribute(String name) {
            if (isNonReplicatedAttribute(name)) {
                return tomcatAttributes.get(name);
            }
            // A value changed at runtime, here or on another node, replaces the startup value
            Object obj = super.getAttribute(name);
            return obj != null ? obj : tomcatAttributes.get(name);
        }

        @SuppressWarnings("unchecked")
        @Override
        public Enumeration<String> getAttributeNames() {
            Set<String> names = new HashSet<>(tomcatAttributes.keySet());
            // Names that are present in both stores are only reported once
            names.removeAll(attributes.keySet());

            return new MultiEnumeration<String>(
                    new Enumeration[] { super.getAttributeNames(), Collections.enumeration(names) });
        }
    }

    /**
     * Enumeration that combines multiple enumerations into one.
     *
     * @param <T> the type of elements
     */
    protected static class MultiEnumeration<T> implements Enumeration<T> {
        /**
         * The enumerations to combine.
         */
        private final Enumeration<T>[] enumerations;

        /**
         * Create a new instance.
         *
         * @param enumerations the enumerations to combine
         */
        public MultiEnumeration(Enumeration<T>[] enumerations) {
            this.enumerations = enumerations;
        }

        @Override
        public boolean hasMoreElements() {
            for (Enumeration<T> enumeration : enumerations) {
                if (enumeration.hasMoreElements()) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public T nextElement() {
            for (Enumeration<T> enumeration : enumerations) {
                if (enumeration.hasMoreElements()) {
                    return enumeration.nextElement();
                }
            }
            throw new NoSuchElementException();
        }
    }

    @Override
    public void objectMadePrimary(Object key, Object value) {
        // noop
    }
}