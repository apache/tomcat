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
package org.apache.tomcat.util.net;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.net.ssl.SSLSession;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.unittest.TesterLogCapture;
import org.apache.tomcat.util.net.jsse.JSSEImplementation;
import org.apache.tomcat.util.res.StringManager;

public class TestSSLImplementation {

    private static final StringManager sm = StringManager.getManager(SSLImplementation.class);


    @Test
    public void testDefaultImplementation() throws Exception {
        SSLImplementation implementation = SSLImplementation.getInstance(null);

        Assert.assertSame(JSSEImplementation.class, implementation.getClass());
        // Each call creates an object
        Assert.assertNotSame(implementation, SSLImplementation.getInstance(null));
    }


    @Test
    public void testNamedImplementation() throws Exception {
        String className = "org.apache.tomcat.util.net.TestSSLImplementation$TesterImplementation";
        SSLImplementation implementation = SSLImplementation.getInstance(className);

        Assert.assertSame(TesterImplementation.class, implementation.getClass());
        // Each call creates an object
        Assert.assertNotSame(implementation, SSLImplementation.getInstance(className));

        implementation = SSLImplementation.getInstance("org.apache.tomcat.util.net.jsse.JSSEImplementation");
        Assert.assertSame(JSSEImplementation.class, implementation.getClass());
    }


    @Test
    public void testImplementationCannotBeCreated() {
        try (TesterLogCapture log = new TesterLogCapture(SSLImplementation.class, Level.FINE)) {
            // No such class
            doTestCannotBeCreated("org.apache.tomcat.util.net.NoSuchImplementation", ClassNotFoundException.class,
                    log);
            doTestCannotBeCreated("", ClassNotFoundException.class, log);
            // Not an implementation
            doTestCannotBeCreated("java.lang.String", ClassCastException.class, log);
            // An abstract class
            doTestCannotBeCreated("org.apache.tomcat.util.net.SSLImplementation", InstantiationException.class, log);
            // No public constructor without parameters
            doTestCannotBeCreated("org.apache.tomcat.util.net.TestSSLImplementation$NoDefaultConstructor",
                    NoSuchMethodException.class, log);
            doTestCannotBeCreated("org.apache.tomcat.util.net.TestSSLImplementation$NoPublicConstructor",
                    NoSuchMethodException.class, log);
            // The constructor fails
            doTestCannotBeCreated("org.apache.tomcat.util.net.TestSSLImplementation$FailingConstructor",
                    InvocationTargetException.class, log);
        }
    }


    /*
     * The failure is the same when the debug level is not enabled. Then, the cause is only in the exception.
     */
    @Test
    public void testImplementationCannotBeCreatedWithoutDebug() {
        Logger logger = Logger.getLogger(SSLImplementation.class.getName());
        Level level = logger.getLevel();
        logger.setLevel(Level.INFO);
        try {
            doTestCannotBeCreated("org.apache.tomcat.util.net.NoSuchImplementation", ClassNotFoundException.class,
                    null);
            doTestCannotBeCreated("java.lang.String", ClassCastException.class, null);
        } finally {
            logger.setLevel(level);
        }
    }


    /*
     * An implementation that does not use the additional attributes only has the method without them.
     */
    @Test
    public void testSSLSupportWithoutAdditionalAttributes() {
        SSLSession session = createProxy(SSLSession.class);
        TesterImplementation implementation = new TesterImplementation();

        Assert.assertSame(implementation.sslSupport,
                implementation.getSSLSupport(session, Collections.emptyMap()));
        Assert.assertSame(session, implementation.session);
    }


    private void doTestCannotBeCreated(String className, Class<? extends Exception> cause, TesterLogCapture log) {
        // A key that is not in the resource file gives the key, in the code that is tested as well as here
        String message = sm.getString("sslImplementation.cnfe", className);
        Assert.assertNotEquals("sslImplementation.cnfe", message);

        ClassNotFoundException e =
                Assert.assertThrows(ClassNotFoundException.class, () -> SSLImplementation.getInstance(className));
        Assert.assertEquals(message, e.getMessage());
        Assert.assertSame(className, cause, e.getCause().getClass());

        if (log != null) {
            // The message and the cause are logged at the debug level
            Assert.assertEquals(Collections.singletonList(message), log.getMessages());
            Assert.assertEquals(1, log.getThrowables().size());
            Assert.assertSame(e.getCause(), log.getThrowables().get(0));
            log.getMessages().clear();
            log.getThrowables().clear();
        }
    }


    /*
     * Provides an object that can be told apart from another one. It cannot be used.
     */
    private static <T> T createProxy(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type },
                (proxy, method, args) -> {
                    if ("toString".equals(method.getName())) {
                        return type.getSimpleName();
                    }
                    throw new UnsupportedOperationException(method.getName());
                }));
    }


    public static class TesterImplementation extends SSLImplementation {

        private final SSLSupport sslSupport = createProxy(SSLSupport.class);
        private SSLSession session = null;

        @Deprecated
        @Override
        public SSLSupport getSSLSupport(SSLSession session) {
            this.session = session;
            return sslSupport;
        }

        @Override
        public SSLUtil getSSLUtil(SSLHostConfigCertificate certificate) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean isAlpnSupported() {
            throw new UnsupportedOperationException();
        }
    }


    public static class NoDefaultConstructor extends TesterImplementation {

        public NoDefaultConstructor(String name) {
            Assert.assertNotNull(name);
        }
    }


    public static class NoPublicConstructor extends TesterImplementation {

        NoPublicConstructor() {
        }
    }


    public static class FailingConstructor extends TesterImplementation {

        public FailingConstructor() {
            throw new IllegalStateException();
        }
    }
}
