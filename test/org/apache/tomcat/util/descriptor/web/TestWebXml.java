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
package org.apache.tomcat.util.descriptor.web;

import java.io.File;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.util.descriptor.DigesterFactory;
import org.apache.tomcat.util.descriptor.XmlErrorHandler;
import org.apache.tomcat.util.descriptor.XmlIdentifiers;
import org.apache.tomcat.util.digester.Digester;
import org.apache.tomcat.util.http.Method;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

/**
 * Test case for {@link WebXml}.
 */
public class TestWebXml {

    @Test
    public void testParseVersion() {

        WebXml webxml = new WebXml();

        // Defaults
        Assert.assertEquals(6, webxml.getMajorVersion());
        Assert.assertEquals(1, webxml.getMinorVersion());

        // Both get changed
        webxml.setVersion("2.5");
        Assert.assertEquals(2, webxml.getMajorVersion());
        Assert.assertEquals(5, webxml.getMinorVersion());

        // unknown input should be ignored
        webxml.setVersion("0.0");
        Assert.assertEquals(2, webxml.getMajorVersion());
        Assert.assertEquals(5, webxml.getMinorVersion());

        // null input should be ignored
        webxml.setVersion(null);
        Assert.assertEquals(2, webxml.getMajorVersion());
        Assert.assertEquals(5, webxml.getMinorVersion());
    }

    @Test
    public void testParsePublicIdVersion22() {

        WebXml webxml = new WebXml();

        webxml.setPublicId(XmlIdentifiers.WEB_22_PUBLIC);
        Assert.assertEquals(2, webxml.getMajorVersion());
        Assert.assertEquals(2, webxml.getMinorVersion());
        Assert.assertEquals("2.2", webxml.getVersion());
    }

    @Test
    public void testParsePublicIdVersion23() {

        WebXml webxml = new WebXml();

        webxml.setPublicId(XmlIdentifiers.WEB_23_PUBLIC);
        Assert.assertEquals(2, webxml.getMajorVersion());
        Assert.assertEquals(3, webxml.getMinorVersion());
        Assert.assertEquals("2.3", webxml.getVersion());
    }

    @Test
    public void testParseVersion24() {

        WebXml webxml = new WebXml();

        webxml.setVersion("2.4");
        Assert.assertEquals(2, webxml.getMajorVersion());
        Assert.assertEquals(4, webxml.getMinorVersion());
        Assert.assertEquals("2.4", webxml.getVersion());
    }

    @Test
    public void testParseVersion25() {

        WebXml webxml = new WebXml();

        webxml.setVersion("2.5");
        Assert.assertEquals(2, webxml.getMajorVersion());
        Assert.assertEquals(5, webxml.getMinorVersion());
        Assert.assertEquals("2.5", webxml.getVersion());
    }

    @Test
    public void testParseVersion30() {

        WebXml webxml = new WebXml();

        webxml.setVersion("3.0");
        Assert.assertEquals(3, webxml.getMajorVersion());
        Assert.assertEquals(0, webxml.getMinorVersion());
        Assert.assertEquals("3.0", webxml.getVersion());
    }

    @Test
    public void testParseVersion31() {

        WebXml webxml = new WebXml();

        webxml.setVersion("3.1");
        Assert.assertEquals(3, webxml.getMajorVersion());
        Assert.assertEquals(1, webxml.getMinorVersion());
        Assert.assertEquals("3.1", webxml.getVersion());
    }

    @Test
    public void testParseVersion40() {

        WebXml webxml = new WebXml();

        webxml.setVersion("4.0");
        Assert.assertEquals(4, webxml.getMajorVersion());
        Assert.assertEquals(0, webxml.getMinorVersion());
        Assert.assertEquals("4.0", webxml.getVersion());
    }

    @Test
    public void testValidateVersion22() throws IOException, SAXException {
        doTestValidateVersion("2.2");
    }

    @Test
    public void testValidateVersion23() throws IOException, SAXException {
        doTestValidateVersion("2.3");
    }

    @Test
    public void testValidateVersion24() throws IOException, SAXException {
        doTestValidateVersion("2.4");
    }

    @Test
    public void testValidateVersion25() throws IOException, SAXException {
        doTestValidateVersion("2.5");
    }

    @Test
    public void testValidateVersion30() throws IOException, SAXException {
        doTestValidateVersion("3.0");
    }

    @Test
    public void testValidateVersion31() throws IOException, SAXException {
        doTestValidateVersion("3.1");
    }

    @Test
    public void testValidateVersion40() throws IOException, SAXException {
        doTestValidateVersion("4.0");
    }

    @Test
    public void testValidateVersion50() throws IOException, SAXException {
        doTestValidateVersion("5.0");
    }

    @Test
    public void testValidateVersion60() throws IOException, SAXException {
        doTestValidateVersion("6.0");
    }

    @Test
    public void testValidateVersion61() throws IOException, SAXException {
        doTestValidateVersion("6.1");
    }

    @Test
    public void testValidateVersion62() throws IOException, SAXException {
        /*
         * Partly here to test behaviour on invalid versions. Partly here as a reminder to update the tests when adding
         * support for a new Servlet version.
         */
        doTestValidateVersion("6.2", "6.1");
    }

    @Test
    public void testValidateVersion70() throws IOException, SAXException {
        /*
         * Partly here to test behaviour on invalid versions. Partly here as a reminder to update the tests when adding
         * support for a new Servlet version.
         */
        doTestValidateVersion("7.0", "6.1");
    }

    private void doTestValidateVersion(String version) throws IOException, SAXException {
        doTestValidateVersion(version, version);
    }

    private void doTestValidateVersion(String version, String expected) throws IOException, SAXException {
        WebXml webxml = new WebXml();

        // Special cases
        if ("2.2".equals(version)) {
            webxml.setPublicId(XmlIdentifiers.WEB_22_PUBLIC);
        } else if ("2.3".equals(version)) {
            webxml.setPublicId(XmlIdentifiers.WEB_23_PUBLIC);
        } else {
            webxml.setVersion(version);
        }

        // Merged web.xml that is published as MERGED_WEB_XML context attribute
        // in the simplest case consists of webapp's web.xml file
        // plus the default conf/web.xml one.
        Set<WebXml> defaults = new HashSet<>();
        defaults.add(getDefaultWebXmlFragment());
        webxml.merge(defaults);

        Digester digester = DigesterFactory.newDigester(true, true, new WebRuleSet(), true);

        XmlErrorHandler handler = new XmlErrorHandler();
        digester.setErrorHandler(handler);

        InputSource is = new InputSource(new StringReader(webxml.toXml()));
        WebXml webxmlResult = new WebXml();
        digester.push(webxmlResult);
        digester.parse(is);

        Assert.assertEquals(0, handler.getErrors().size());
        Assert.assertEquals(0, handler.getWarnings().size());

        Assert.assertEquals(expected, webxml.getVersion());
        Assert.assertEquals(expected, webxmlResult.getVersion());
    }

    // A simplified copy of ContextConfig.getDefaultWebXmlFragment().
    // Assuming that global web.xml exists, host-specific web.xml does not exist.
    private WebXml getDefaultWebXmlFragment() throws IOException, SAXException {
        InputSource globalWebXml = new InputSource(new File("conf/web.xml")
                .getAbsoluteFile().toURI().toString());

        WebXml webXmlDefaultFragment = new WebXml();
        webXmlDefaultFragment.setOverridable(true);
        webXmlDefaultFragment.setDistributable(true);
        webXmlDefaultFragment.setAlwaysAddWelcomeFiles(false);

        Digester digester = DigesterFactory.newDigester(true, true, new WebRuleSet(), true);
        XmlErrorHandler handler = new XmlErrorHandler();
        digester.setErrorHandler(handler);
        digester.push(webXmlDefaultFragment);
        digester.parse(globalWebXml);
        Assert.assertEquals(0, handler.getErrors().size());
        Assert.assertEquals(0, handler.getWarnings().size());

        webXmlDefaultFragment.setReplaceWelcomeFiles(true);

        // Assert that web.xml was parsed and is not empty. Default servlet is known to be there.
        Assert.assertNotNull(webXmlDefaultFragment.getServlets().get("default"));

        // Manually add some version specific features to ensure that these do
        // not cause problems for the merged web.xml

        // Filters were added in 2.3 so should be excluded in 2.2
        FilterDef filterDef = new FilterDef();
        filterDef.setFilterClass("org.apache.tomcat.DummyFilter");
        filterDef.setFilterName("Dummy");
        webXmlDefaultFragment.addFilter(filterDef);

        FilterMap filterMap = new FilterMap();
        filterMap.setFilterName("Dummy");
        filterMap.addURLPattern("/*");
        webXmlDefaultFragment.addFilterMapping(filterMap);

        // Listeners were added in 2.3 so should be excluded in 2.2
        webXmlDefaultFragment.addListener("org.apache.tomcat.DummyListener");

        // resource-env-ref was added in 2.3 so should be excluded in 2.2
        ContextResourceEnvRef resourceEnvRef = new ContextResourceEnvRef();
        resourceEnvRef.setName("dummy");
        resourceEnvRef.setType("dummy");

        webXmlDefaultFragment.addResourceEnvRef(resourceEnvRef);

        // ejb-local-ref was added in 2.3 so should be excluded in 2.2
        ContextLocalEjb ejbLocalRef = new ContextLocalEjb();
        ejbLocalRef.setName("dummy");
        ejbLocalRef.setType("Session");
        ejbLocalRef.setLocal("dummy");
        ejbLocalRef.setHome("dummy");
        webXmlDefaultFragment.addEjbLocalRef(ejbLocalRef);

        // Servlet/run-as was added in 2.3 so should be excluded in 2.2
        ServletDef servletDef = new ServletDef();
        servletDef.setServletName("Dummy");
        servletDef.setServletClass("org.apache.tomcat.DummyServlet");
        servletDef.setRunAs("dummy");
        webXmlDefaultFragment.addServlet(servletDef);

        webXmlDefaultFragment.addServletMapping("/dummy", "Dummy");

        // resource-ref/res-sharing-scope was added in 2.3 so should be excluded
        // in 2.2
        ContextResource contextResource = new ContextResource();
        contextResource.setName("dummy");
        contextResource.setType("dummy");
        contextResource.setAuth("Container");
        contextResource.setScope("Shareable");
        webXmlDefaultFragment.addResourceRef(contextResource);

        // security-constraint/display-name was added in 2.3 so should be
        // excluded in 2.2
        SecurityConstraint sc = new SecurityConstraint();
        sc.setDisplayName("dummy");
        SecurityCollection collection = new SecurityCollection();
        collection.setName("dummy");
        collection.addPattern("/*");
        collection.addMethod(Method.DELETE);
        sc.addCollection(collection);
        webXmlDefaultFragment.addSecurityConstraint(sc);

        // service-ref was added in 2.4 so should be excluded in 2.3 and earlier
        ContextService serviceRef = new ContextService();
        serviceRef.setName("dummy");
        serviceRef.setInterface("dummy");
        webXmlDefaultFragment.addServiceRef(serviceRef);

        // message-destination-ref was added in 2.4 so should be excluded in 2.3
        // and earlier
        MessageDestinationRef mdRef = new MessageDestinationRef();
        mdRef.setName("dummy");
        mdRef.setType("dummy");
        mdRef.setUsage("Consumes");
        webXmlDefaultFragment.addMessageDestinationRef(mdRef);

        // message-destination was added in 2.4 so should be excluded in 2.3
        // and earlier
        MessageDestination md = new MessageDestination();
        md.setName("dummy");
        webXmlDefaultFragment.addMessageDestination(md);

        // local-encoding-mapping-list was added in 2.4 so should be excluded in
        // 2.3 and earlier
        webXmlDefaultFragment.addLocaleEncodingMapping("en", "UTF-8");

        // jsp-config was added in Servlet 2.4
        webXmlDefaultFragment.addTaglib("dummy", "dummy");

        // filter-mapping/dispatcher added in Servlet 2.4
        filterMap.setDispatcher("REQUEST");

        // listener-[description|display-name|icon] added in Servlet 2.4
        // None of these are supported in WebXml

        // filter-mapping/dispatcher/ASYNC added in Servlet 3.0
        filterMap.setDispatcher("ASYNC");

        // error-page with just location allowed in Servlet 3.0+
        ErrorPage errorPage = new ErrorPage();
        errorPage.setLocation("/dummy");
        webXmlDefaultFragment.addErrorPage(errorPage);

        // async-supported added to Servlet and Filter in 3.0
        filterDef.setAsyncSupported("false");
        servletDef.setAsyncSupported("false");

        // session-cookie-config added in 3.0
        SessionConfig sessionConfig = new SessionConfig();
        sessionConfig.setCookieDomain("dummy");
        webXmlDefaultFragment.setSessionConfig(sessionConfig);

        // http-method-omission added in Servlet 3.0
        // Let this trigger a validation error as dropping it silently could
        // be a security concern

        // multi-part-config added in Servlet 3.0
        MultipartDef multiPart = new MultipartDef();
        servletDef.setMultipartDef(multiPart);

        // deny-uncovered-http-methods added in Servlet 3.1
        webXmlDefaultFragment.setDenyUncoveredHttpMethods(true);

        return webXmlDefaultFragment;
    }

    @Test
    public void testLifecycleMethodsWebXml() {
        WebXml webxml = new WebXml();
        webxml.addPostConstructMethods("a", "a");
        webxml.addPreDestroyMethods("b", "b");

        WebXml fragment = new WebXml();
        fragment.addPostConstructMethods("c", "c");
        fragment.addPreDestroyMethods("d", "d");

        Set<WebXml> fragments = new HashSet<>();
        fragments.add(fragment);

        webxml.merge(fragments);

        Map<String, String> postConstructMethods = webxml.getPostConstructMethods();
        Map<String, String> preDestroyMethods = webxml.getPreDestroyMethods();
        Assert.assertEquals(1, postConstructMethods.size());
        Assert.assertEquals(1, preDestroyMethods.size());

        Assert.assertEquals("a", postConstructMethods.get("a"));
        Assert.assertEquals("b", preDestroyMethods.get("b"));
    }

    @Test
    public void testLifecycleMethodsWebFragments() {
        WebXml webxml = new WebXml();

        WebXml fragment1 = new WebXml();
        fragment1.addPostConstructMethods("a", "a");
        fragment1.addPreDestroyMethods("b", "b");

        WebXml fragment2 = new WebXml();
        fragment2.addPostConstructMethods("c", "c");
        fragment2.addPreDestroyMethods("d", "d");

        Set<WebXml> fragments = new HashSet<>();
        fragments.add(fragment1);
        fragments.add(fragment2);

        webxml.merge(fragments);

        Map<String, String> postConstructMethods = webxml.getPostConstructMethods();
        Map<String, String> preDestroyMethods = webxml.getPreDestroyMethods();
        Assert.assertEquals(2, postConstructMethods.size());
        Assert.assertEquals(2, preDestroyMethods.size());

        Assert.assertEquals("a", postConstructMethods.get("a"));
        Assert.assertEquals("c", postConstructMethods.get("c"));
        Assert.assertEquals("b", preDestroyMethods.get("b"));
        Assert.assertEquals("d", preDestroyMethods.get("d"));
    }

    @Test
    public void testLifecycleMethodsWebFragmentsWithConflicts() {
        WebXml webxml = new WebXml();

        WebXml fragment1 = new WebXml();
        fragment1.addPostConstructMethods("a", "a");
        fragment1.addPreDestroyMethods("b", "a");

        WebXml fragment2 = new WebXml();
        fragment2.addPostConstructMethods("a", "b");

        Set<WebXml> fragments = new HashSet<>();
        fragments.add(fragment1);
        fragments.add(fragment2);

        Assert.assertFalse(webxml.merge(fragments));

        Assert.assertEquals(0, webxml.getPostConstructMethods().size());

        WebXml fragment3 = new WebXml();
        fragment3.addPreDestroyMethods("b", "b");

        fragments.remove(fragment2);
        fragments.add(fragment3);

        Assert.assertFalse(webxml.merge(fragments));

        Assert.assertEquals(0, webxml.getPreDestroyMethods().size());
    }

    @Test(expected=IllegalArgumentException.class)
    public void testBug54387a() {
        // Multiple servlets may not be mapped to the same url-pattern
        WebXml webxml = new WebXml();
        webxml.addServletMapping("/foo", "a");
        webxml.addServletMapping("/foo", "b");
    }

    @Test(expected=IllegalArgumentException.class)
    public void testBug54387b() {
        // Multiple servlets may not be mapped to the same url-pattern
        WebXml webxml = new WebXml();
        WebXml f1 = new WebXml();
        WebXml f2 = new WebXml();

        HashSet<WebXml> fragments = new HashSet<>();
        fragments.add(f1);
        fragments.add(f2);

        f1.addServletMapping("/foo", "a");
        f2.addServletMapping("/foo", "b");

        webxml.merge(fragments);
    }

    @Test
    public void testBug54387c() {
        // Multiple servlets may not be mapped to the same url-pattern but main
        // web.xml takes priority
        WebXml webxml = new WebXml();
        WebXml f1 = new WebXml();
        WebXml f2 = new WebXml();

        HashSet<WebXml> fragments = new HashSet<>();
        fragments.add(f1);
        fragments.add(f2);

        f1.addServletMapping("/foo", "a");
        f2.addServletMapping("/foo", "b");
        webxml.addServletMapping("/foo", "main");

        webxml.merge(fragments);
    }


    @SuppressWarnings("deprecation")
    @Test
    public void testEncoding() {
        WebXml webXml = new WebXml();
        webXml.setCharset(StandardCharsets.ISO_8859_1);

        webXml.addErrorPage(new ErrorPage());
        Collection<ErrorPage> errorPages = webXml.getErrorPages().values();
        for (ErrorPage errorPage : errorPages) {
            Assert.assertEquals(StandardCharsets.ISO_8859_1, errorPage.getCharset());
        }

        webXml.addFilterMapping(new FilterMap());
        Set<FilterMap> filterMaps = webXml.getFilterMappings();
        for (FilterMap filterMap : filterMaps) {
            Assert.assertEquals(StandardCharsets.ISO_8859_1, filterMap.getCharset());
        }

        webXml.addJspPropertyGroup(new JspPropertyGroup());
        Set<JspPropertyGroup> jspPropertyGroups = webXml.getJspPropertyGroups();
        for (JspPropertyGroup jspPropertyGroup : jspPropertyGroups) {
            Assert.assertEquals(StandardCharsets.ISO_8859_1, jspPropertyGroup.getCharset());
        }

        webXml.setLoginConfig(new LoginConfig());
        LoginConfig loginConfig = webXml.getLoginConfig();
        Assert.assertEquals(StandardCharsets.ISO_8859_1, loginConfig.getCharset());

        SecurityConstraint constraint = new SecurityConstraint();
        constraint.addCollection(new SecurityCollection());
        webXml.addSecurityConstraint(constraint);
        Set<SecurityConstraint> securityConstraints = webXml.getSecurityConstraints();
        for (SecurityConstraint securityConstraint : securityConstraints) {
            Assert.assertEquals(StandardCharsets.ISO_8859_1, securityConstraint.getCharset());
            for (SecurityCollection securityCollection : securityConstraint.findCollections()) {
                Assert.assertEquals(StandardCharsets.ISO_8859_1, securityCollection.getCharset());
            }
        }
    }


    @Test
    public void testMergeServletMultipartAndAsyncSupported() {
        WebXml main = new WebXml();
        WebXml fragment = new WebXml();

        main.addServlet(createMultipartServlet("s", null));
        fragment.addServlet(createMultipartServlet("s", "true"));

        Set<WebXml> fragments = new HashSet<>();
        fragments.add(fragment);

        Assert.assertTrue(main.merge(fragments));
        Assert.assertEquals(Boolean.TRUE, main.getServlets().get("s").getAsyncSupported());
    }


    @Test
    public void testMergeServletMultipartAndAsyncSupportedConflict() {
        WebXml main = new WebXml();
        WebXml fragmentA = new WebXml();
        WebXml fragmentB = new WebXml();

        fragmentA.addServlet(createMultipartServlet("s", "true"));
        fragmentB.addServlet(createMultipartServlet("s", "false"));

        Set<WebXml> fragments = new HashSet<>();
        fragments.add(fragmentA);
        fragments.add(fragmentB);

        Assert.assertFalse(main.merge(fragments));
    }


    private static ServletDef createMultipartServlet(String name, String asyncSupported) {
        ServletDef servletDef = new ServletDef();
        servletDef.setServletName(name);
        servletDef.setServletClass("org.apache.tomcat.DummyServlet");
        MultipartDef multipartDef = new MultipartDef();
        multipartDef.setMaxFileSize("1024");
        servletDef.setMultipartDef(multipartDef);
        if (asyncSupported != null) {
            servletDef.setAsyncSupported(asyncSupported);
        }
        return servletDef;
    }


    @Test
    public void testMergeSessionCookieConfig01() {
        WebXml main = new WebXml();
        WebXml fragmentA = new WebXml();
        WebXml fragmentB = new WebXml();

        fragmentA.getSessionConfig().setCookieHttpOnly("true");
        fragmentB.getSessionConfig().setCookieSecure("true");

        Set<WebXml> fragments = new HashSet<>();
        fragments.add(fragmentA);
        fragments.add(fragmentB);

        Assert.assertTrue(main.merge(fragments));
        Assert.assertEquals(Boolean.TRUE, main.getSessionConfig().getCookieHttpOnly());
        Assert.assertEquals(Boolean.TRUE, main.getSessionConfig().getCookieSecure());
    }


    @Test
    public void testMergeSessionCookieConfig02() {
        WebXml main = new WebXml();
        WebXml fragmentA = new WebXml();
        WebXml fragmentB = new WebXml();

        fragmentA.getSessionConfig().setCookieHttpOnly("true");
        fragmentB.getSessionConfig().setCookieHttpOnly("false");

        Set<WebXml> fragments = new HashSet<>();
        fragments.add(fragmentA);
        fragments.add(fragmentB);

        Assert.assertFalse(main.merge(fragments));
    }


    @Test
    public void testMergeSessionCookieConfig03() {
        WebXml main = new WebXml();
        WebXml fragmentA = new WebXml();
        WebXml fragmentB = new WebXml();

        main.getSessionConfig().setCookieHttpOnly("false");
        fragmentA.getSessionConfig().setCookieHttpOnly("true");
        fragmentB.getSessionConfig().setCookieSecure("true");

        Set<WebXml> fragments = new HashSet<>();
        fragments.add(fragmentA);
        fragments.add(fragmentB);

        Assert.assertTrue(main.merge(fragments));
        Assert.assertEquals(Boolean.FALSE, main.getSessionConfig().getCookieHttpOnly());
        Assert.assertEquals(Boolean.TRUE, main.getSessionConfig().getCookieSecure());
    }


    @Test
    public void testMergeSessionCookieConfig04() {
        WebXml main = new WebXml();
        WebXml fragmentA = new WebXml();
        WebXml fragmentB = new WebXml();

        fragmentA.getSessionConfig().setCookieAttribute("aaa", "bbb");
        fragmentB.getSessionConfig().setCookieAttribute("AAA", "bbb");

        Set<WebXml> fragments = new HashSet<>();
        fragments.add(fragmentA);
        fragments.add(fragmentB);

        Assert.assertTrue(main.merge(fragments));
        Assert.assertEquals("bbb", main.getSessionConfig().getCookieAttribute("aAa"));
    }


    @Test
    public void testMergeSessionCookieConfig05() {
        WebXml main = new WebXml();
        WebXml fragmentA = new WebXml();
        WebXml fragmentB = new WebXml();

        fragmentA.getSessionConfig().setCookieAttribute("aaa", "bBb");
        fragmentB.getSessionConfig().setCookieAttribute("AAA", "bbb");

        Set<WebXml> fragments = new HashSet<>();
        fragments.add(fragmentA);
        fragments.add(fragmentB);

        Assert.assertFalse(main.merge(fragments));
    }


    @Test
    public void testMergeErrorPagesIdentical() {
        WebXml main = new WebXml();
        WebXml fragmentA = new WebXml();
        WebXml fragmentB = new WebXml();

        ErrorPage errorPageA = new ErrorPage();
        errorPageA.setErrorCode(404);
        errorPageA.setLocation("/404.html");
        ErrorPage errorPageB = new ErrorPage();
        errorPageB.setErrorCode(404);
        errorPageB.setLocation("/404.html");
        fragmentA.addErrorPage(errorPageA);
        fragmentB.addErrorPage(errorPageB);

        Set<WebXml> fragments = new HashSet<>();
        fragments.add(fragmentA);
        fragments.add(fragmentB);

        // Identical error pages declared in different fragments must not be
        // reported as a merge conflict
        Assert.assertTrue(main.merge(fragments));
        Assert.assertEquals(1, main.getErrorPages().size());
        Assert.assertEquals("/404.html", main.getErrorPages().get("404").getLocation());
    }


    @Test
    public void testMergeErrorPagesIdenticalExceptionType() {
        WebXml main = new WebXml();
        WebXml fragmentA = new WebXml();
        WebXml fragmentB = new WebXml();

        ErrorPage errorPageA = new ErrorPage();
        errorPageA.setExceptionType("java.lang.IllegalArgumentException");
        errorPageA.setLocation("/iae.html");
        ErrorPage errorPageB = new ErrorPage();
        errorPageB.setExceptionType("java.lang.IllegalArgumentException");
        errorPageB.setLocation("/iae.html");
        fragmentA.addErrorPage(errorPageA);
        fragmentB.addErrorPage(errorPageB);

        Set<WebXml> fragments = new HashSet<>();
        fragments.add(fragmentA);
        fragments.add(fragmentB);

        Assert.assertTrue(main.merge(fragments));
        Assert.assertEquals(1, main.getErrorPages().size());
        Assert.assertEquals("/iae.html",
                main.getErrorPages().get("java.lang.IllegalArgumentException").getLocation());
    }


    @Test
    public void testMergeErrorPagesConflict() {
        WebXml main = new WebXml();
        WebXml fragmentA = new WebXml();
        WebXml fragmentB = new WebXml();

        ErrorPage errorPageA = new ErrorPage();
        errorPageA.setErrorCode(404);
        errorPageA.setLocation("/404-a.html");
        ErrorPage errorPageB = new ErrorPage();
        errorPageB.setErrorCode(404);
        errorPageB.setLocation("/404-b.html");
        fragmentA.addErrorPage(errorPageA);
        fragmentB.addErrorPage(errorPageB);

        Set<WebXml> fragments = new HashSet<>();
        fragments.add(fragmentA);
        fragments.add(fragmentB);

        // Genuinely different error pages for the same key must still conflict
        Assert.assertFalse(main.merge(fragments));
    }


    @Test
    public void testMergeDisplayNameIdentical() {
        WebXml main = new WebXml();
        WebXml fragmentA = new WebXml();
        WebXml fragmentB = new WebXml();

        fragmentA.setDisplayName("MyLib");
        fragmentB.setDisplayName("MyLib");

        Set<WebXml> fragments = new HashSet<>();
        fragments.add(fragmentA);
        fragments.add(fragmentB);

        // Identical display names declared in different fragments must not be
        // reported as a merge conflict
        Assert.assertTrue(main.merge(fragments));
        Assert.assertEquals("MyLib", main.getDisplayName());
    }


    @Test
    public void testMergeDisplayNameConflict() {
        WebXml main = new WebXml();
        WebXml fragmentA = new WebXml();
        WebXml fragmentB = new WebXml();

        fragmentA.setDisplayName("LibA");
        fragmentB.setDisplayName("LibB");

        Set<WebXml> fragments = new HashSet<>();
        fragments.add(fragmentA);
        fragments.add(fragmentB);

        // Different display names must still conflict
        Assert.assertFalse(main.merge(fragments));
    }


    @Test
    public void testToXml01() throws Exception {
        // Empty web.xml
        doTestToXml("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                "<web-app xmlns=\"https://jakarta.ee/xml/ns/jakartaee\"\n" +
                "         xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"\n" +
                "         xsi:schemaLocation=\"https://jakarta.ee/xml/ns/jakartaee" +
                " https://jakarta.ee/xml/ns/jakartaee/web-app_6_1.xsd\"\n" +
                "         version=\"6.1\"\n" +
                "         metadata-complete=\"true\">\n" +
                "\n" +
                "</web-app>");
    }


    @Test
    public void testToXml02() throws Exception {
        // Deny all
        doTestToXml("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                "<web-app xmlns=\"https://jakarta.ee/xml/ns/jakartaee\"\n" +
                "         xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"\n" +
                "         xsi:schemaLocation=\"https://jakarta.ee/xml/ns/jakartaee" +
                " https://jakarta.ee/xml/ns/jakartaee/web-app_6_1.xsd\"\n" +
                "         version=\"6.1\"\n" +
                "         metadata-complete=\"true\">\n" +
                "\n" +
                "  <security-constraint>\n" +
                "    <web-resource-collection>\n" +
                "      <web-resource-name>Test</web-resource-name>\n" +
                "      <url-pattern>/deny-all</url-pattern>\n" +
                "    </web-resource-collection>\n" +
                "    <auth-constraint/>\n" +
                "    <user-data-constraint>\n" +
                "      <transport-guarantee>NONE</transport-guarantee>\n" +
                "    </user-data-constraint>\n" +
                "  </security-constraint>\n" +
                "\n" +
                "</web-app>");
    }


    @Test
    public void testToXml03() throws Exception {
        // other role plus all roles
        doTestToXml("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                "<web-app xmlns=\"https://jakarta.ee/xml/ns/jakartaee\"\n" +
                "         xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"\n" +
                "         xsi:schemaLocation=\"https://jakarta.ee/xml/ns/jakartaee" +
                " https://jakarta.ee/xml/ns/jakartaee/web-app_6_1.xsd\"\n" +
                "         version=\"6.1\"\n" +
                "         metadata-complete=\"true\">\n" +
                "\n" +
                "  <security-constraint>\n" +
                "    <web-resource-collection>\n" +
                "      <web-resource-name>Test</web-resource-name>\n" +
                "      <url-pattern>/deny-all</url-pattern>\n" +
                "    </web-resource-collection>\n" +
                "    <auth-constraint>\n" +
                "      <role-name>other</role-name>\n" +
                "      <role-name>*</role-name>\n" +
                "    </auth-constraint>\n" +
                "    <user-data-constraint>\n" +
                "      <transport-guarantee>NONE</transport-guarantee>\n" +
                "    </user-data-constraint>\n" +
                "  </security-constraint>\n" +
                "\n" +
                "</web-app>");
    }


    @Test
    public void testToXml04() throws Exception {
        // all roles
        doTestToXml("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                "<web-app xmlns=\"https://jakarta.ee/xml/ns/jakartaee\"\n" +
                "         xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"\n" +
                "         xsi:schemaLocation=\"https://jakarta.ee/xml/ns/jakartaee" +
                " https://jakarta.ee/xml/ns/jakartaee/web-app_6_1.xsd\"\n" +
                "         version=\"6.1\"\n" +
                "         metadata-complete=\"true\">\n" +
                "\n" +
                "  <security-constraint>\n" +
                "    <web-resource-collection>\n" +
                "      <web-resource-name>Test</web-resource-name>\n" +
                "      <url-pattern>/deny-all</url-pattern>\n" +
                "    </web-resource-collection>\n" +
                "    <auth-constraint>\n" +
                "      <role-name>*</role-name>\n" +
                "    </auth-constraint>\n" +
                "    <user-data-constraint>\n" +
                "      <transport-guarantee>NONE</transport-guarantee>\n" +
                "    </user-data-constraint>\n" +
                "  </security-constraint>\n" +
                "\n" +
                "</web-app>");
    }


    @Test
    public void testToXml05() throws Exception {
        // other role plus authenticated users
        doTestToXml("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                "<web-app xmlns=\"https://jakarta.ee/xml/ns/jakartaee\"\n" +
                "         xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"\n" +
                "         xsi:schemaLocation=\"https://jakarta.ee/xml/ns/jakartaee" +
                " https://jakarta.ee/xml/ns/jakartaee/web-app_6_1.xsd\"\n" +
                "         version=\"6.1\"\n" +
                "         metadata-complete=\"true\">\n" +
                "\n" +
                "  <security-constraint>\n" +
                "    <web-resource-collection>\n" +
                "      <web-resource-name>Test</web-resource-name>\n" +
                "      <url-pattern>/deny-all</url-pattern>\n" +
                "    </web-resource-collection>\n" +
                "    <auth-constraint>\n" +
                "      <role-name>other</role-name>\n" +
                "      <role-name>**</role-name>\n" +
                "    </auth-constraint>\n" +
                "    <user-data-constraint>\n" +
                "      <transport-guarantee>NONE</transport-guarantee>\n" +
                "    </user-data-constraint>\n" +
                "  </security-constraint>\n" +
                "\n" +
                "</web-app>");
    }


    @Test
    public void testToXml06() throws Exception {
        // authenticated users
        doTestToXml("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                "<web-app xmlns=\"https://jakarta.ee/xml/ns/jakartaee\"\n" +
                "         xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"\n" +
                "         xsi:schemaLocation=\"https://jakarta.ee/xml/ns/jakartaee" +
                " https://jakarta.ee/xml/ns/jakartaee/web-app_6_1.xsd\"\n" +
                "         version=\"6.1\"\n" +
                "         metadata-complete=\"true\">\n" +
                "\n" +
                "  <security-constraint>\n" +
                "    <web-resource-collection>\n" +
                "      <web-resource-name>Test</web-resource-name>\n" +
                "      <url-pattern>/deny-all</url-pattern>\n" +
                "    </web-resource-collection>\n" +
                "    <auth-constraint>\n" +
                "      <role-name>**</role-name>\n" +
                "    </auth-constraint>\n" +
                "    <user-data-constraint>\n" +
                "      <transport-guarantee>NONE</transport-guarantee>\n" +
                "    </user-data-constraint>\n" +
                "  </security-constraint>\n" +
                "\n" +
                "</web-app>");
    }


    private void doTestToXml(String input) throws Exception {
        Digester digester = DigesterFactory.newDigester(true, true, new WebRuleSet(), true);

        XmlErrorHandler handler = new XmlErrorHandler();
        digester.setErrorHandler(handler);

        InputSource is = new InputSource(new StringReader(input));
        WebXml webxml = new WebXml();
        digester.push(webxml);
        digester.parse(is);

        String output = webxml.toXml();

        Assert.assertEquals(input, output);
    }


    @Test
    public void testServiceRefMappedNameIsNotAnEndpoint() throws Exception {
        // The <mapped-name> of a <service-ref> is stored in the generic
        // properties of ResourceBase. It must not be confused with the
        // port-component-ref entries which were historically stored in the
        // same map.
        String input = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                "<web-app xmlns=\"https://jakarta.ee/xml/ns/jakartaee\"\n" +
                "         xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"\n" +
                "         xsi:schemaLocation=\"https://jakarta.ee/xml/ns/jakartaee" +
                " https://jakarta.ee/xml/ns/jakartaee/web-app_6_1.xsd\"\n" +
                "         version=\"6.1\"\n" +
                "         metadata-complete=\"true\">\n" +
                "\n" +
                "  <service-ref>\n" +
                "    <service-ref-name>service/Test</service-ref-name>\n" +
                "    <service-interface>com.example.TestService</service-interface>\n" +
                "    <service-qname>test</service-qname>\n" +
                "    <port-component-ref>\n" +
                "      <service-endpoint-interface>com.example.Hello</service-endpoint-interface>\n" +
                "      <port-component-link>HelloLink</port-component-link>\n" +
                "    </port-component-ref>\n" +
                "    <mapped-name>service/TestMapped</mapped-name>\n" +
                "  </service-ref>\n" +
                "\n" +
                "</web-app>";

        Digester digester = DigesterFactory.newDigester(true, true, new WebRuleSet(), true);
        XmlErrorHandler handler = new XmlErrorHandler();
        digester.setErrorHandler(handler);

        InputSource is = new InputSource(new StringReader(input));
        WebXml webxml = new WebXml();
        digester.push(webxml);
        digester.parse(is);

        Assert.assertEquals(0, handler.getErrors().size());
        Assert.assertEquals(0, handler.getWarnings().size());

        ContextService service = webxml.getServiceRefs().get("service/Test");
        Assert.assertNotNull(service);

        // Only the real endpoint must be reported.
        List<String> endpoints = new ArrayList<>();
        Iterator<String> iter = service.getServiceendpoints();
        while (iter.hasNext()) {
            endpoints.add(iter.next());
        }
        Assert.assertEquals(Collections.singletonList("com.example.Hello"), endpoints);
        Assert.assertEquals("HelloLink", service.getPortlink("com.example.Hello"));

        // The mapped-name remains available as the only generic property.
        List<String> properties = new ArrayList<>();
        Iterator<String> propIter = service.listProperties();
        while (propIter.hasNext()) {
            properties.add(propIter.next());
        }
        Assert.assertEquals(Collections.singletonList("mappedName"), properties);
        Assert.assertEquals("service/TestMapped", service.getProperty("mappedName"));

        // The effective web.xml serialization must contain exactly the real
        // port-component-ref and the mapped-name.
        String output = webxml.toXml();
        int firstPortComponentRef = output.indexOf("<port-component-ref>");
        Assert.assertTrue(output, firstPortComponentRef >= 0);
        Assert.assertTrue(output,
                output.indexOf("<port-component-ref>", firstPortComponentRef + 1) < 0);
        Assert.assertFalse(output, output.contains("<service-endpoint-interface>mappedName</service-endpoint-interface>"));
        Assert.assertTrue(output, output.contains("<port-component-link>HelloLink</port-component-link>"));
        Assert.assertTrue(output, output.contains("<mapped-name>service/TestMapped</mapped-name>"));
    }
}
