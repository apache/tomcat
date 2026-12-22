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
import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.webresources.TomcatURLStreamHandlerFactory;

public class TestUriUtil {

    @Test
    public void testResolve01() throws URISyntaxException, MalformedURLException {
        URI base = new URI("file:/aaa/bbb/base.xml");
        String target = "target.xml";
        URI result = UriUtil.resolve(base, target);
        Assert.assertEquals(new URI("file:/aaa/bbb/target.xml"), result);
    }

    @Test
    public void testResolve02() throws URISyntaxException, MalformedURLException {
        URI base = new URI("file:/aaa/bbb/base.xml");
        String target = "../target.xml";
        URI result = UriUtil.resolve(base, target);
        Assert.assertEquals(new URI("file:/aaa/target.xml"), result);
    }

    @Test
    public void testResolve03() throws URISyntaxException, MalformedURLException {
        URI base = new URI("jar:file:/aaa/bbb!/ccc/ddd/base.xml");
        String target = "target.xml";
        URI result = UriUtil.resolve(base, target);
        Assert.assertEquals(new URI("jar:file:/aaa/bbb!/ccc/ddd/target.xml"), result);
    }

    @Test
    public void testResolve04() throws URISyntaxException, MalformedURLException {
        URI base = new URI("jar:file:/aaa/bbb!/ccc/ddd/base.xml");
        String target = "../target.xml";
        URI result = UriUtil.resolve(base, target);
        Assert.assertEquals(new URI("jar:file:/aaa/bbb!/ccc/target.xml"), result);
    }

    @Test
    public void testResolve05() throws URISyntaxException, MalformedURLException {
        URI base = new URI("jar:file:/aaa/bbb!/ccc/ddd/base.xml");
        String target = "../../target.xml";
        URI result = UriUtil.resolve(base, target);
        Assert.assertEquals(new URI("jar:file:/aaa/bbb!/target.xml"), result);
    }


    @Test
    public void testWarToJar() throws Exception {
        doTestWarToJar("war:file:/aaa/bbb.war*/WEB-INF/lib/ccc.jar", "jar:file:/aaa/bbb.war!/WEB-INF/lib/ccc.jar");
    }


    @Test
    public void testWarToJarSeparatorInArchivePath() throws Exception {
        // Only the first separator marks the end of the WAR file
        doTestWarToJar("war:file:/aaa/bbb.war*/WEB-INF/lib/ccc*/ddd.jar",
                "jar:file:/aaa/bbb.war!/WEB-INF/lib/ccc*/ddd.jar");
    }


    @Test
    public void testWarToJarPercentEncoded() throws Exception {
        // The path is already percent-encoded and must not be encoded again
        doTestWarToJar("war:file:/aaa%20bbb/ccc.war*/WEB-INF/lib/ddd.jar",
                "jar:file:/aaa%20bbb/ccc.war!/WEB-INF/lib/ddd.jar");
    }


    @Test
    public void testIndexOfWarSeparator() {
        Assert.assertEquals(17, UriUtil.indexOfWarSeparator("war:file:/aaa.war*/WEB-INF/lib/bbb.jar"));
        Assert.assertEquals(-1, UriUtil.indexOfWarSeparator("war:file:/aaa.war"));
    }


    private void doTestWarToJar(String warUrl, String expected) throws Exception {
        URL result = UriUtil.warToJar(createUrl(warUrl));
        Assert.assertEquals(expected, result.toString());
    }


    /*
     * Uses the deprecated constructor as it accepts a URL, such as one with a space, that is not a valid URI.
     */
    @SuppressWarnings("deprecation")
    private URL createUrl(String url) throws MalformedURLException {
        TomcatURLStreamHandlerFactory.getInstance();
        return new URL(url);
    }


    @Test
    public void testHasScheme() {
        Assert.assertTrue(UriUtil.hasScheme("http://foo"));
        Assert.assertTrue(UriUtil.hasScheme("svn+ssh:"));
        Assert.assertTrue(UriUtil.hasScheme("a-b.c:foo"));
        Assert.assertTrue(UriUtil.hasScheme(new StringBuilder("x1:")));
        // No scheme before the colon
        Assert.assertFalse(UriUtil.hasScheme(":foo"));
        // A character that is not permitted in a scheme
        Assert.assertFalse(UriUtil.hasScheme("a b:foo"));
        Assert.assertFalse(UriUtil.hasScheme("/a:b"));
        // No colon
        Assert.assertFalse(UriUtil.hasScheme("foo"));
        Assert.assertFalse(UriUtil.hasScheme(""));
    }


    @Test
    public void testGetWarSeparator() {
        Assert.assertEquals("*/", UriUtil.getWarSeparator());
    }


    @Test
    public void testBuildJarUrlWithEntry() throws IOException {
        Assert.assertEquals("jar:file:/aaa/bbb%21/ccc%2a/ddd.jar!/eee%21/fff%2a/ggg",
                UriUtil.buildJarUrl("file:/aaa/bbb!/ccc*/ddd.jar", "eee!/fff*/ggg").toString());
        Assert.assertEquals("jar:file:/aaa/bbb.jar!/", UriUtil.buildJarUrl("file:/aaa/bbb.jar").toString());
    }


    @Test
    public void testBuildJarUrlFileWithEntry() throws IOException {
        String result = UriUtil.buildJarUrl(new File("/aaa/bbb.jar"), "ccc").toString();
        Assert.assertTrue(result, result.startsWith("jar:file:/"));
        Assert.assertTrue(result, result.endsWith("/aaa/bbb.jar!/ccc"));
    }


    @Test(expected = IOException.class)
    public void testBuildJarUrlInvalid() throws IOException {
        UriUtil.buildJarUrl("file:/aaa bbb.jar");
    }


    @Test
    public void testBuildJarSafeUrl() throws IOException {
        String result = UriUtil.buildJarSafeUrl(new File("/aaa/bbb!/ccc*/ddd.jar")).toString();
        Assert.assertTrue(result, result.startsWith("file:/"));
        Assert.assertTrue(result, result.endsWith("/aaa/bbb%21/ccc%2a/ddd.jar"));
    }


    @Test
    public void testWarToJarNoSeparator() throws Exception {
        URL warUrl = createUrl("war:file:/aaa/bbb.war");
        // With no separator to replace, the result is not a valid JAR URL
        Assert.assertThrows(MalformedURLException.class, () -> UriUtil.warToJar(warUrl));
    }


    @Test
    public void testWarToJarInvalid() throws Exception {
        URL warUrl = createUrl("war:file:/aaa bbb.war*/ccc");
        // The space is not valid in a URI
        IOException ioe = Assert.assertThrows(IOException.class, () -> UriUtil.warToJar(warUrl));
        Assert.assertTrue(String.valueOf(ioe.getCause()), ioe.getCause() instanceof URISyntaxException);
    }
}
