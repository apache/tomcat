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
package org.apache.tomcat.util.buf;

import java.io.File;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

import org.apache.tomcat.util.compat.JreCompat;
import org.apache.tomcat.util.res.StringManager;

public class TestToStringUtil {

    private static final StringManager sm = StringManager.getManager(ToStringUtil.class);

    private static final String HEADER = sm.getString("toStringUtil.classpath.header") + "\n";
    private static final String INDENT = "    ";


    @Test
    public void testNullClassLoader() {
        Assert.assertEquals(HEADER, ToStringUtil.classPathForCNFE(null));
    }


    @Test
    public void testURLClassLoader() throws Exception {
        URL a = URI.create("file:/a.jar").toURL();
        URL b = URI.create("file:/b/").toURL();
        try (URLClassLoader cl = new URLClassLoader(new URL[] { a, b }, null)) {
            Assert.assertEquals(HEADER + loader(cl) + entry(a) + entry(b), ToStringUtil.classPathForCNFE(cl));
        }
    }


    @Test
    public void testUnknownClassLoaderWithPlatformParent() {
        Assume.assumeTrue("Before Java 9 these class loaders extend URLClassLoader", JreCompat.isJre9Available());
        assumeDefaultSystemClassLoader();

        ClassLoader platform = ClassLoader.getSystemClassLoader().getParent();
        ClassLoader cl = new ClassLoader(platform) {
        };
        Assert.assertEquals(HEADER + loader(cl) + entry(sm.getString("toStringUtil.classpath.unknown")) +
                loader(platform) + entry(sm.getString("toStringUtil.classpath.platform")),
                ToStringUtil.classPathForCNFE(cl));
    }


    @Test
    public void testSystemClassLoader() {
        doTestSystemClassLoader("a" + File.pathSeparator + "b", entry("a") + entry("b"));
    }


    @Test
    public void testSystemClassLoaderEmptyClassPath() {
        doTestSystemClassLoader("", "");
    }


    @Test
    public void testSystemClassLoaderNoClassPath() {
        doTestSystemClassLoader(null, "");
    }


    private void doTestSystemClassLoader(String classPath, String expectedEntries) {
        Assume.assumeTrue("Before Java 9 these class loaders extend URLClassLoader", JreCompat.isJre9Available());
        assumeDefaultSystemClassLoader();

        ClassLoader system = ClassLoader.getSystemClassLoader();
        ClassLoader platform = system.getParent();
        String original = System.getProperty("java.class.path");
        try {
            if (classPath == null) {
                System.clearProperty("java.class.path");
            } else {
                System.setProperty("java.class.path", classPath);
            }
            String result = ToStringUtil.classPathForCNFE(system);
            Assert.assertEquals(HEADER + loader(system) + expectedEntries + loader(platform) +
                    entry(sm.getString("toStringUtil.classpath.platform")), result);
        } finally {
            if (original == null) {
                System.clearProperty("java.class.path");
            } else {
                System.setProperty("java.class.path", original);
            }
        }
    }


    /*
     * ToStringUtil takes the parent of the system class loader to be the platform class loader. A system class loader
     * configured with java.system.class.loader has a different type or different parents.
     */
    private static void assumeDefaultSystemClassLoader() {
        ClassLoader system = ClassLoader.getSystemClassLoader();
        Assume.assumeTrue("The system class loader is not the default one", !(system instanceof URLClassLoader) &&
                system.getParent() != null && system.getParent().getParent() == null);
    }


    private static String loader(ClassLoader cl) {
        return INDENT + sm.getString("toStringUtil.classpath.classloader", cl) + "\n";
    }


    private static String entry(Object o) {
        return INDENT + INDENT + o + "\n";
    }
}
