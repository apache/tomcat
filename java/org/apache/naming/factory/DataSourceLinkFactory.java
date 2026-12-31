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
package org.apache.naming.factory;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Hashtable;
import java.util.LinkedHashSet;
import java.util.Set;

import javax.naming.Context;
import javax.naming.Name;
import javax.naming.NamingException;
import javax.naming.RefAddr;
import javax.naming.Reference;
import javax.sql.DataSource;


/**
 * <p>
 * Object factory for resource links for shared data sources.
 * </p>
 */
public class DataSourceLinkFactory extends ResourceLinkFactory {

    /**
     * Default constructor.
     */
    public DataSourceLinkFactory() {
        super();
    }

    /**
     * Set the global JNDI context used for lookups.
     *
     * @param newGlobalContext The new global context
     */
    public static void setGlobalContext(Context newGlobalContext) {
        ResourceLinkFactory.setGlobalContext(newGlobalContext);
    }
    // ------------------------------------------------- ObjectFactory Methods


    /**
     * Create a new resource instance.
     *
     * @param obj         The reference object describing the DataSource
     * @param name        the bound name
     * @param nameCtx     unused
     * @param environment unused
     *
     * @return the object instance
     *
     * @throws NamingException if an error occurs creating the instance
     */
    @Override
    public Object getObjectInstance(Object obj, Name name, Context nameCtx, Hashtable<?,?> environment)
            throws NamingException {
        Object result = super.getObjectInstance(obj, name, nameCtx, environment);
        // Can we process this request?
        if (result != null) {
            Reference ref = (Reference) obj;
            RefAddr userAttr = ref.get("username");
            RefAddr passAttr = ref.get("password");
            if (userAttr != null && passAttr != null && userAttr.getContent() != null &&
                    passAttr.getContent() != null) {
                result = wrapDataSource(result, userAttr.getContent().toString(), passAttr.getContent().toString());
            }
        }
        return result;
    }

    /**
     * Wrap a DataSource with a handler that injects the configured username and password
     * when {@code getConnection()} is called.
     *
     * @param datasource The DataSource to wrap
     * @param username The username to inject
     * @param password The password to inject
     * @return the wrapped DataSource proxy
     * @throws NamingException if wrapping fails
     */
    protected Object wrapDataSource(Object datasource, String username, String password) throws NamingException {
        try {
            DataSourceHandler handler = new DataSourceHandler((DataSource) datasource, username, password);
            Set<Class<?>> interfaces = new LinkedHashSet<>(Arrays.asList(datasource.getClass().getInterfaces()));
            // Interfaces inherited from a super class, if accessible
            for (Class<?> clazz = datasource.getClass().getSuperclass(); clazz != null; clazz = clazz
                    .getSuperclass()) {
                for (Class<?> iface : clazz.getInterfaces()) {
                    if (Modifier.isPublic(iface.getModifiers())) {
                        interfaces.add(iface);
                    }
                }
            }
            return Proxy.newProxyInstance(datasource.getClass().getClassLoader(), interfaces.toArray(new Class<?>[0]),
                    handler);
        } catch (Exception e) {
            if (e instanceof InvocationTargetException) {
                Throwable cause = e.getCause();
                if (cause instanceof ThreadDeath) {
                    throw (ThreadDeath) cause;
                }
                if (cause instanceof VirtualMachineError) {
                    throw (VirtualMachineError) cause;
                }
                if (cause instanceof Exception) {
                    e = (Exception) cause;
                }
            }
            if (e instanceof NamingException) {
                throw (NamingException) e;
            } else {
                NamingException nx = new NamingException(e.getMessage());
                nx.initCause(e);
                throw nx;
            }
        }
    }

    /**
     * Simple wrapper class that will allow a user to configure a ResourceLink for a data source so that when
     * {@link javax.sql.DataSource#getConnection()} is called, it will invoke
     * {@link javax.sql.DataSource#getConnection(String, String)} with the preconfigured username and password.
     */
    public static class DataSourceHandler implements InvocationHandler {
        private final DataSource ds;
        private final String username;
        private final String password;
        private final Method getConnection;

        /**
         * Construct a DataSourceHandler for the given DataSource and credentials.
         *
         * @param ds The DataSource to wrap
         * @param username The username to use on getConnection
         * @param password The password to use on getConnection
         * @throws Exception if the getConnection method cannot be found
         */
        public DataSourceHandler(DataSource ds, String username, String password) throws Exception {
            this.ds = ds;
            this.username = username;
            this.password = password;
            getConnection = ds.getClass().getMethod("getConnection", String.class, String.class);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {

            if ("getConnection".equals(method.getName()) && (args == null || args.length == 0)) {
                args = new String[] { username, password };
                method = getConnection;
            } else if ("unwrap".equals(method.getName())) {
                return unwrap((Class<?>) args[0]);
            } else if ("isWrapperFor".equals(method.getName())) {
                Class<?> iface = (Class<?>) args[0];
                if (iface != null && iface.isInstance(ds)) {
                    return Boolean.TRUE;
                }
                // If not, delegate to the wrapped resource
            }

            try {
                return method.invoke(ds, args);
            } catch (Throwable t) {
                if (t instanceof InvocationTargetException && t.getCause() != null) {
                    throw t.getCause();
                } else {
                    throw t;
                }
            }
        }

        /**
         * Unwrap the proxy and return the underlying DataSource if the requested interface matches.
         *
         * @param iface The interface to unwrap to
         * @return the underlying DataSource
         * @throws SQLException if the interface does not match DataSource
         */
        public Object unwrap(Class<?> iface) throws SQLException {
            if (iface == DataSource.class || iface.isInstance(ds)) {
                return ds;
            } else {
                return ds.unwrap(iface);
            }
        }
    }
}

