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
package org.apache.juli.logging;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.nio.file.FileSystems;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.Objects;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.logging.LogManager;

import aQute.bnd.annotation.spi.ServiceConsumer;

/**
 * This is a modified LogFactory that uses a simple {@link ServiceLoader} based discovery mechanism with a default of
 * using JDK based logging. An implementation that uses the full Commons Logging discovery mechanism is available as
 * part of the Tomcat extras download.
 * <p>
 * Why? It is an attempt to strike a balance between simpler code (no discovery) and providing flexibility -
 * particularly for those projects that embed Tomcat or some of Tomcat's components - is an alternative logging
 * implementation is desired.
 * <p>
 * Note that this implementation is not just a wrapper around JDK logging (like the original commons-logging impl).
 * <p>
 * The removal of 'abstract' preserves binary backward compatibility. It is possible to preserve the abstract - and
 * introduce another (hardcoded) factory - but I see no benefit.
 * <p>
 * Since this class is not intended to be extended - all protected methods are removed. This can be changed - but again,
 * there is little value in keeping dead code. Just take a quick look at the removed code ( and it's complexity).
 * <p>
 * Original comment:
 * <p>
 * Factory for creating {@link Log} instances, with discovery and configuration features similar to that employed by
 * standard Java APIs such as JAXP.
 * <p>
 * <strong>IMPLEMENTATION NOTE</strong> - This implementation is heavily based on the SAXParserFactory and
 * DocumentBuilderFactory implementations (corresponding to the JAXP pluggability APIs) found in Apache Xerces.
 */
@ServiceConsumer(value = Log.class)
public class LogFactory {

    private static final LogFactory singleton = new LogFactory();

    private static final int FALLBACK_FAILURE_LIMIT = 100;

    private final Constructor<? extends Log> discoveredLogConstructor;

    /**
     * Private constructor that is not available for public use.
     */
    private LogFactory() {
        /*
         * Work-around known a JRE bug. https://bugs.openjdk.java.net/browse/JDK-8194653
         *
         * Preload the default file system. No performance impact as we need to load the default file system anyway.
         * Just do it earlier to avoid the potential deadlock.
         *
         * This can be removed once the oldest JRE supported by Tomcat includes a fix.
         */
        FileSystems.getDefault();

        // Look via a ServiceLoader for a Log implementation that has a
        // constructor taking the String name. Providers that cannot be
        // loaded or that do not expose the required constructor are
        // ignored, so a malformed provider does not prevent the discovery
        // of a usable one, nor the fall back to DirectJDKLog. Class-path
        // providers need a public no-argument constructor; named-module
        // providers may instead use a factory method.
        ClassLoader tccl = Thread.currentThread().getContextClassLoader();
        ClassLoader serviceClassLoader;
        // The number of failures to iterate past before the discovery is abandoned
        int failureLimit;
        try {
            serviceClassLoader = new ServiceLoaderClassLoader(tccl);
            // Every failure advances the iteration
            failureLimit = Integer.MAX_VALUE;
        } catch (SecurityException e) {
            // A SecurityManager policy that does not grant createClassLoader to JULI. Use the context class loader
            // directly. A failure obtaining the service files is then not turned into an empty enumeration, so it
            // would be repeated on every call of hasNext() without the iteration advancing.
            // Individual service files and providers may still fail, so continue past failures, but only up to a
            // limit as there is no means to tell which failures are which.
            serviceClassLoader = tccl;
            failureLimit = FALLBACK_FAILURE_LIMIT;
        }
        ServiceLoader<Log> logLoader = ServiceLoader.load(Log.class, serviceClassLoader);
        Constructor<? extends Log> m = null;
        Iterator<ServiceLoader.Provider<Log>> providers = logLoader.stream().iterator();
        int failures = 0;
        while (m == null) {
            ServiceLoader.Provider<Log> provider;
            try {
                if (!providers.hasNext()) {
                    break;
                }
                provider = providers.next();
            } catch (ServiceConfigurationError | SecurityException | LinkageError e) {
                // An individual service file or provider may be unusable. The resource enumeration has already
                // advanced past it, so continue with the next file or provider.
                if (failures >= failureLimit) {
                    break;
                }
                failures++;
                continue;
            }
            try {
                Class<? extends Log> type = provider.type();
                if (type.getModule().isNamed()) {
                    // For a factory-method provider, type() is the method's declared return type, which may be
                    // the Log interface or a base class rather than the implementation whose constructor we need.
                    type = provider.get().getClass();
                }
                Constructor<? extends Log> candidate = type.getConstructor(String.class);
                // Instances are created later, by reflection from this class. A provider that is not accessible
                // to it would fail every call of getInstance(), so treat it as unusable now.
                if (Modifier.isPublic(type.getModifiers()) &&
                        type.getModule().isExported(type.getPackageName(), LogFactory.class.getModule())) {
                    m = candidate;
                }
            } catch (ReflectiveOperationException | SecurityException | ServiceConfigurationError | LinkageError e) {
                // Not a usable provider, for example because a type it refers to is not available. Ignore it and
                // look at the next one.
            }
        }
        discoveredLogConstructor = m;
    }


    /**
     * Delegate service discovery to the context class loader, but turn a failed resource lookup into an empty
     * enumeration. Unlike a failure reading an individual service file, a failure obtaining the enumeration leaves
     * ServiceLoader unable to advance, so retrying its iterator would repeat the same lookup indefinitely.
     */
    private static class ServiceLoaderClassLoader extends ClassLoader {

        private ServiceLoaderClassLoader(ClassLoader parent) {
            super(parent == null ? ClassLoader.getSystemClassLoader() : parent);
        }

        @Override
        public Enumeration<URL> getResources(String name) {
            try {
                return super.getResources(name);
            } catch (IOException | SecurityException | LinkageError e) {
                return Collections.emptyEnumeration();
            }
        }
    }


    // --------------------------------------------------------- Public Methods

    // only those 2 methods need to change to use a different direct logger.

    /**
     * <p>
     * Construct (if necessary) and return a <code>Log</code> instance, using the factory's current set of configuration
     * attributes.
     * </p>
     * <p>
     * <strong>NOTE</strong> - Depending upon the implementation of the <code>LogFactory</code> you are using, the
     * <code>Log</code> instance you are returned may or may not be local to the current application, and may or may not
     * be returned again on a subsequent call with the same name argument.
     * </p>
     *
     * @param name Logical name of the <code>Log</code> instance to be returned (the meaning of this name is only known
     *                 to the underlying logging implementation that is being wrapped)
     *
     * @return A log instance with the requested name
     *
     * @exception LogConfigurationException if a suitable <code>Log</code> instance cannot be returned
     */
    public Log getInstance(String name) throws LogConfigurationException {
        if (discoveredLogConstructor == null) {
            return DirectJDKLog.getInstance(name);
        }

        try {
            return discoveredLogConstructor.newInstance(name);
        } catch (ReflectiveOperationException | IllegalArgumentException e) {
            throw new LogConfigurationException(e);
        }
    }


    /**
     * Convenience method to derive a name from the specified class and call <code>getInstance(String)</code> with it.
     *
     * @param clazz Class for which a suitable Log name will be derived
     *
     * @return A log instance with a name of clazz.getName()
     *
     * @exception LogConfigurationException if a suitable <code>Log</code> instance cannot be returned
     */
    public Log getInstance(Class<?> clazz) throws LogConfigurationException {
        return getInstance(clazz.getName());
    }


    // ------------------------------------------------------- Static Variables


    // --------------------------------------------------------- Static Methods


    /**
     * <p>
     * Return the singleton <code>LogFactory</code> instance. The {@link Log} implementation is discovered once, using
     * a {@link java.util.ServiceLoader} lookup for providers of the <code>Log</code> interface, falling back to
     * {@link DirectJDKLog} if no suitable provider is found. Providers that cannot be loaded or that do not expose a
     * public constructor taking the log name as its only argument are ignored.
     * </p>
     *
     * @return The singleton LogFactory instance
     *
     * @exception LogConfigurationException if the implementation class is not available or cannot be instantiated.
     */
    public static LogFactory getFactory() throws LogConfigurationException {
        return singleton;
    }


    /**
     * Convenience method to return a named logger, without the application having to care about factories.
     *
     * @param clazz Class from which a log name will be derived
     *
     * @return A log instance with a name of clazz.getName()
     *
     * @exception LogConfigurationException if a suitable <code>Log</code> instance cannot be returned
     */
    public static Log getLog(Class<?> clazz) throws LogConfigurationException {
        return getFactory().getInstance(clazz);
    }


    /**
     * Convenience method to return a named logger, without the application having to care about factories.
     *
     * @param name Logical name of the <code>Log</code> instance to be returned (the meaning of this name is only known
     *                 to the underlying logging implementation that is being wrapped)
     *
     * @return A log instance with the requested name
     *
     * @exception LogConfigurationException if a suitable <code>Log</code> instance cannot be returned
     */
    public static Log getLog(String name) throws LogConfigurationException {
        return getFactory().getInstance(name);
    }


    /**
     * Release the log handlers that the JULI {@link java.util.logging.LogManager} has associated with the given class
     * loader, so a stopped application no longer keeps its log files open. If the class loader has no logging
     * configuration yet, one is briefly created for it and released again. This is a NO-OP when the standard
     * <code>java.util.logging.LogManager</code> implementation is in use: that one has a single global configuration
     * and resetting it would discard the logging of the whole JVM. The JULI log manager associates its configuration
     * with the current thread's context class loader, so the given class loader is made current for the duration of
     * the reset.
     *
     * @param classLoader ClassLoader for which to release the LogFactory. Must not be null.
     */
    public static void release(ClassLoader classLoader) {
        Objects.requireNonNull(classLoader);
        // JULI's log manager looks at the current classLoader so the
        // classLoader to release has to be the current one, the default
        // implementation does not so calling reset in that case would reset
        // the global configuration and break the logging of the whole JVM
        if (!LogManager.getLogManager().getClass().getName().equals("java.util.logging.LogManager")) {
            Thread currentThread = Thread.currentThread();
            ClassLoader originalClassLoader = currentThread.getContextClassLoader();
            if (originalClassLoader == classLoader) {
                // The class loader to release is already the current one, as on the
                // regular container stop path that binds its thread beforehand
                LogManager.getLogManager().reset();
            } else {
                try {
                    currentThread.setContextClassLoader(classLoader);
                    LogManager.getLogManager().reset();
                } finally {
                    currentThread.setContextClassLoader(originalClassLoader);
                }
            }
        }
    }
}
