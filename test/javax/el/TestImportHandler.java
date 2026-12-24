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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Locale;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.authenticator.DigestAuthenticator;
import org.apache.tomcat.util.res.StringManager;

public class TestImportHandler {

    /**
     * java.lang should be imported by default
     */
    @Test
    public void testResolveClass01() {
        ImportHandler handler = new ImportHandler();

        Class<?> result = handler.resolveClass("String");

        Assert.assertEquals(String.class, result);
    }


    /**
     * Resolve an unknown class
     */
    @Test
    public void testResolveClass02() {
        ImportHandler handler = new ImportHandler();

        Class<?> result = handler.resolveClass("Foo");

        Assert.assertNull(result);
    }


    /**
     * Conflict on resolution.
     */
    @Test
    public void testResolveClass03() {
        ImportHandler handler = new ImportHandler();

        handler.importPackage("org.apache.tomcat.util");
        handler.importPackage("org.apache.jasper.runtime");

        for (int i = 1; i <= 3; i++) {
            try {
                Class<?> clazz = handler.resolveClass("ExceptionUtils");
                Assert.fail("Expected ELException but got [" + clazz.getName() + "] on iteration " + i);
            } catch (ELException ex) {
                // Expected
            }
        }
    }


    /**
     * Multiple package imports with a single match. https://bz.apache.org/bugzilla/show_bug.cgi?id=57113
     */
    @Test
    public void testResolveClass04() {
        ImportHandler handler = new ImportHandler();

        handler.importPackage("java.util");
        handler.importPackage("java.net");

        Class<?> clazz = handler.resolveClass("ArrayList");

        Assert.assertEquals(ArrayList.class, clazz);
    }


    /**
     * Attempting to resolve something that isn't a simple class name
     * https://bz.apache.org/bugzilla/show_bug.cgi?id=57132
     */
    @Test
    public void testResolveClass05() {
        ImportHandler handler = new ImportHandler();

        handler.importPackage("java.nio");

        Class<?> clazz = handler.resolveClass("charset.StandardCharsets");

        Assert.assertNull(clazz);
    }

    /**
     * Attempting to resolve something that isn't a simple class name
     * https://bz.apache.org/bugzilla/show_bug.cgi?id=57132
     */
    @Test
    public void testResolveClass06() {
        ImportHandler handler = new ImportHandler();

        handler.importPackage("java.nio");

        Class<?> clazz = handler.resolveClass(null);

        Assert.assertNull(clazz);
    }

    /**
     * Import a valid class.
     */
    @Test
    public void testImportClass01() {
        ImportHandler handler = new ImportHandler();

        handler.importClass("org.apache.tomcat.util.res.StringManager");

        Class<?> result = handler.resolveClass("StringManager");

        Assert.assertEquals(StringManager.class, result);
    }


    /**
     * Import an invalid class.
     */
    @Test
    public void testImportClass02() {
        ImportHandler handler = new ImportHandler();
        handler.importClass("org.apache.tomcat.util.res.StringManagerX");
        Class<?> result = handler.resolveClass("StringManagerX");
        Assert.assertNull(result);
    }


    /**
     * Import conflicting classes
     */
    @Test
    public void testImportClass03() {
        ImportHandler handler = new ImportHandler();

        handler.importClass("org.apache.tomcat.util.ExceptionUtils");
        for (int i = 1; i <= 3; i++) {
            try {
                handler.importClass("org.apache.jasper.util.ExceptionUtils");
                Assert.fail("Expected ELException but got none on iteration " + i);
            } catch (ELException ex) {
                // Expected
            }
        }
    }


    /**
     * Import duplicate classes (i.e. the same class twice).
     */
    @Test
    public void testImportClass04() {
        ImportHandler handler = new ImportHandler();

        handler.importClass("org.apache.tomcat.util.res.StringManager");
        handler.importClass("org.apache.tomcat.util.res.StringManager");

        Class<?> result = handler.resolveClass("StringManager");

        Assert.assertEquals(StringManager.class, result);
    }


    /**
     * Import an invalid package.
     */
    @Test
    public void testImportPackage01_57574() {
        ImportHandler handler = new ImportHandler();

        handler.importPackage("org.apache.tomcat.foo");

        // No exception is expected
    }


    /**
     * Import a valid static field.
     */
    @Test
    public void testImportStatic01() {
        ImportHandler handler = new ImportHandler();

        handler.importStatic("org.apache.tomcat.util.scan.Constants.Package");

        Class<?> result = handler.resolveStatic("Package");

        Assert.assertEquals(org.apache.tomcat.util.scan.Constants.class, result);
    }


    /**
     * Import an invalid static field - does not exist.
     */
    @Test(expected = ELException.class)
    public void testImportStatic02() {
        ImportHandler handler = new ImportHandler();

        handler.importStatic("org.apache.tomcat.util.buf.Constants.PackageXX");
    }


    /**
     * Import an invalid static field - non-public.
     */
    @Test
    public void testImportStatic03() {
        ImportHandler handler = new ImportHandler();

        handler.importStatic("org.apache.tomcat.util.buf.Ascii.toLower");

        Class<?> result = handler.resolveStatic("toLower");

        Assert.assertEquals(org.apache.tomcat.util.buf.Ascii.class, result);
    }


    /**
     * Import an invalid static field - conflict.
     */
    @Test
    public void testImportStatic04() {
        ImportHandler handler = new ImportHandler();

        handler.importStatic("org.apache.tomcat.util.scan.Constants.Package");
        for (int i = 1; i <= 3; i++) {
            try {
                handler.importStatic("org.apache.tomcat.util.threads.Constants.Package");
                Assert.fail("Expected ELException but got none on iteration " + i);
            } catch (ELException ex) {
                // Expected
            }
        }
    }


    /**
     * Package imports with conflicts due to non-public classes should not conflict.
     */
    @Test
    public void testBug57135() {
        ImportHandler importHandler = new ImportHandler();

        importHandler.importPackage("util.a");
        importHandler.importPackage("util.b");

        importHandler.resolveClass("Foo");
    }


    /**
     * Support for inner classes.
     * <p>
     * https://bz.apache.org/bugzilla/show_bug.cgi?id=69635
     */
    @Test
    public void testResolveInnerClass() {
        ImportHandler importHandler = new ImportHandler();

        importHandler.importClass("org.apache.catalina.authenticator.DigestAuthenticator.AuthDigest");
        Class<?> clazz = importHandler.resolveClass("AuthDigest");

        Assert.assertEquals(DigestAuthenticator.AuthDigest.class, clazz);
    }


    /**
     * Static imports from an inner class using the canonical class name.
     */
    @Test
    public void testImportStaticInnerClass() {
        ImportHandler importHandler = new ImportHandler();

        importHandler.importStatic("java.util.Locale.Category.FORMAT");
        importHandler.importStatic("java.util.Locale.Category.valueOf");

        Assert.assertEquals(Locale.Category.class, importHandler.resolveStatic("FORMAT"));
        Assert.assertEquals(Locale.Category.class, importHandler.resolveStatic("valueOf"));
    }


    /**
     * Static import from an inner class using the binary class name.
     */
    @Test
    public void testImportStaticInnerClassBinaryName() {
        ImportHandler importHandler = new ImportHandler();

        importHandler.importStatic("java.util.Locale$Category.FORMAT");

        Assert.assertEquals(Locale.Category.class, importHandler.resolveStatic("FORMAT"));
    }


    /**
     * Static import from a class that is nested in a nested class.
     */
    @Test
    public void testImportStaticInnerClassOfInnerClass() {
        ImportHandler importHandler = new ImportHandler();

        importHandler.importStatic("java.lang.ProcessBuilder.Redirect.Type.PIPE");

        Assert.assertEquals(ProcessBuilder.Redirect.Type.class, importHandler.resolveStatic("PIPE"));
    }


    /**
     * Support for a class that is nested in a nested class.
     */
    @Test
    public void testResolveInnerClassOfInnerClass() {
        ImportHandler importHandler = new ImportHandler();

        importHandler.importClass("java.lang.ProcessBuilder.Redirect.Type");

        Assert.assertEquals(ProcessBuilder.Redirect.Type.class, importHandler.resolveClass("Type"));
    }


    /**
     * A nested class must meet the same requirements as any other class. Redirect is abstract.
     */
    @Test(expected = ELException.class)
    public void testImportStaticInnerClassAbstract() {
        new ImportHandler().importStatic("java.lang.ProcessBuilder.Redirect.PIPE");
    }


    @Test(expected = ELException.class)
    public void testResolveInnerClassAbstract() {
        ImportHandler importHandler = new ImportHandler();

        importHandler.importClass("java.lang.ProcessBuilder.Redirect");

        importHandler.resolveClass("Redirect");
    }


    /**
     * The name of a top-level class may contain '$'. Such a class is not the class that is nested as the canonical name
     * describes, so it must not be used for that name.
     */
    @Test(expected = ELException.class)
    public void testImportStaticCanonicalNameOfTopLevelClass() {
        new ImportHandler().importStatic("javax.el.TesterImportHandler.Dollar.FIELD");
    }


    @Test
    public void testImportStaticBinaryNameOfTopLevelClass() {
        ImportHandler importHandler = new ImportHandler();

        importHandler.importStatic("javax.el.TesterImportHandler$Dollar.FIELD");

        Assert.assertEquals(TesterImportHandler$Dollar.class, importHandler.resolveStatic("FIELD"));
    }


    @Test
    public void testResolveCanonicalNameOfTopLevelClass() {
        ImportHandler importHandler = new ImportHandler();

        importHandler.importClass("javax.el.TesterImportHandler.Dollar");

        Assert.assertNull(importHandler.resolveClass("Dollar"));
    }


    @Test
    public void testResolveBinaryNameOfTopLevelClass() {
        ImportHandler importHandler = new ImportHandler();

        importHandler.importClass("javax.el.TesterImportHandler$Dollar");

        Assert.assertEquals(TesterImportHandler$Dollar.class, importHandler.resolveClass("TesterImportHandler$Dollar"));
    }


    /**
     * If a class that encloses a nested class cannot be loaded, it is not known whether the nested class is the class
     * that the canonical name refers to, so it is not used.
     */
    @Test(expected = ELException.class)
    public void testImportStaticInnerClassEnclosingClassMissing() {
        doWithoutEnclosingClass(() -> new ImportHandler().importStatic(NESTED_CANONICAL_NAME + ".FIELD"));
    }


    @Test
    public void testResolveInnerClassEnclosingClassMissing() {
        doWithoutEnclosingClass(() -> {
            ImportHandler importHandler = new ImportHandler();
            importHandler.importClass(NESTED_CANONICAL_NAME);
            Assert.assertNull(importHandler.resolveClass("Nested"));
        });
    }


    /**
     * The binary name identifies the class without reference to the classes that enclose it.
     */
    @Test
    public void testImportStaticInnerClassBinaryNameEnclosingClassMissing() {
        doWithoutEnclosingClass(() -> {
            ImportHandler importHandler = new ImportHandler();
            importHandler.importStatic(NESTED_BINARY_NAME + ".FIELD");
            Assert.assertEquals(NESTED_BINARY_NAME, importHandler.resolveStatic("FIELD").getName());
        });
    }


    private static final String NESTED_CANONICAL_NAME = Nested.class.getCanonicalName();
    private static final String NESTED_BINARY_NAME = Nested.class.getName();


    public static class Nested {

        public static final String FIELD = "field";
    }


    /*
     * Runs the test with a class loader that has its own copy of the nested class and does not have the class that
     * encloses it, as is the case for an incomplete library.
     */
    private static void doWithoutEnclosingClass(Runnable test) {
        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        thread.setContextClassLoader(new ClassLoader(TestImportHandler.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (TestImportHandler.class.getName().equals(name)) {
                    throw new ClassNotFoundException(name);
                }
                if (!NESTED_BINARY_NAME.equals(name)) {
                    return super.loadClass(name, resolve);
                }
                synchronized (getClassLoadingLock(name)) {
                    Class<?> result = findLoadedClass(name);
                    if (result == null) {
                        try (InputStream is = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                            ByteArrayOutputStream baos = new ByteArrayOutputStream();
                            byte[] buffer = new byte[4096];
                            int read;
                            while ((read = is.read(buffer)) > -1) {
                                baos.write(buffer, 0, read);
                            }
                            byte[] bytes = baos.toByteArray();
                            result = defineClass(name, bytes, 0, bytes.length);
                        } catch (IOException e) {
                            throw new ClassNotFoundException(name, e);
                        }
                    }
                    return result;
                }
            }
        });
        try {
            test.run();
        } finally {
            thread.setContextClassLoader(original);
        }
    }
}
