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
package org.apache.jasper.tagplugins.jstl.core;

import java.io.File;

import jakarta.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.util.buf.ByteChunk;

public class TestUrl extends AbstractTestTag {

    @Override
    protected File getTagPluginsFile() {
        return new File("test/org/apache/jasper/tagplugins/jstl/core/url-tagPlugins.xml");
    }


    /*
     * A context path with a trailing slash must be joined with the value
     * without producing a doubled slash, as the standard handler strips the
     * trailing slash from the context before concatenation. Only the exact
     * context "/" was special cased before, so any other context ending in a
     * slash resolved to a path with "//" in it.
     */
    @Test
    public void testContextWithTrailingSlash() throws Exception {
        ByteChunk res = new ByteChunk();

        int rc = getUrl("http://localhost:" + getPort() +
                "/test/jstl/url-context-slash.jsp", res, null);

        Assert.assertEquals(HttpServletResponse.SC_OK, rc);

        String body = res.toString();
        Assert.assertTrue(body, body.contains("TRAILING=[/jstltest/index.jsp]"));
        // The root context keeps resolving to just the value
        Assert.assertTrue(body, body.contains("ROOT=[/index.jsp]"));
        // A context without a trailing slash is simply concatenated
        Assert.assertTrue(body, body.contains("PLAIN=[/jstltest/index.jsp]"));
    }


    /*
     * The <c:param> plugin must add its parameters to the URL of its own
     * <c:url> tag, URL-encoded, the first one following an existing query
     * string with "&".
     */
    @Test
    public void testParams() throws Exception {
        ByteChunk res = new ByteChunk();

        int rc = getUrl("http://localhost:" + getPort() +
                "/test/jstl/url-params.jsp", res, null);

        Assert.assertEquals(HttpServletResponse.SC_OK, rc);

        String body = res.toString();
        Assert.assertTrue(body, body.contains("U=[/test/a.jsp?sp=x+y&u2=%26%3D&x=1]"));
    }


    /*
     * A <c:param> may provide its value in its body. The plugin does not
     * support that so the parameter, the <c:url> it belongs to and the other
     * parameters of that tag are returned to the standard tag handlers.
     */
    @Test
    public void testParamValueInBody() throws Exception {
        ByteChunk res = new ByteChunk();

        int rc = getUrl("http://localhost:" + getPort() +
                "/test/jstl/url-param-body.jsp", res, null);

        Assert.assertEquals(HttpServletResponse.SC_OK, rc);

        String body = res.toString();
        Assert.assertTrue(body, body.contains("BODY=[/test/a.jsp?message=hello+world]"));
        Assert.assertTrue(body, body.contains("MIXED=[/test/a.jsp?p1=1&message=hello+world&p3=3&q=1]"));
    }


    /*
     * A nested <c:url> in the body of another <c:url> (a nesting the JSTL tag
     * library validator accepts) must not disturb the outer tag. The plugins
     * used to exchange the working URL through the fixed page scope attribute
     * "url_without_param": the inner tag removed that attribute, so the outer
     * tag read it back as null and printed the literal "null". The working URL
     * is now shared with the body through the plugin context, so the inner tag
     * cannot interfere with the outer one.
     */
    @Test
    public void testNestedUrl() throws Exception {
        ByteChunk res = new ByteChunk();

        int rc = getUrl("http://localhost:" + getPort() +
                "/test/jstl/url-nested.jsp", res, null);

        Assert.assertEquals(HttpServletResponse.SC_OK, rc);

        String body = res.toString();
        // The outer tag renders its own URL, never the literal "null". The
        // URL rendered by the inner tag is part of the body of the outer tag
        // so it is discarded, as the standard tag handler does.
        Assert.assertTrue(body, body.contains("NEXT=[/test/a.jsp]"));
    }


    /*
     * The standard tag handler buffers the body of <c:url> and then discards
     * it, so the parameters are the only part of the body that has any effect.
     * The plugin used to write the rest of the body, including the white space
     * between the parameters, to the page.
     */
    @Test
    public void testBodyContentDiscarded() throws Exception {
        ByteChunk res = new ByteChunk();

        int rc = getUrl("http://localhost:" + getPort() +
                "/test/jstl/url-body-content.jsp", res, null);

        Assert.assertEquals(HttpServletResponse.SC_OK, rc);

        String body = res.toString();
        Assert.assertTrue(body, body.contains("TEXT=[]"));
        Assert.assertTrue(body, body.contains("U=[/test/a.jsp?a=1]"));
        Assert.assertTrue(body, body.contains("INLINE=[/test/b.jsp?b=2]"));
    }


    /*
     * The <c:url>/<c:param> plugin pair must not clobber an application page
     * scope attribute named "url_without_param". The plugins used to store the
     * working URL in such an attribute and remove it afterwards, overwriting
     * and then deleting the application attribute. The URL is now shared with
     * the body through the plugin context instead.
     */
    @Test
    public void testParamKeepsUserAttribute() throws Exception {
        ByteChunk res = new ByteChunk();

        int rc = getUrl("http://localhost:" + getPort() +
                "/test/jstl/url-clobber.jsp", res, null);

        Assert.assertEquals(HttpServletResponse.SC_OK, rc);

        String body = res.toString();
        Assert.assertTrue(body, body.contains("KEEP=[keepme]"));
        // The parameter is still appended to the tag's own URL
        Assert.assertTrue(body, body.contains("U=[/test/a.jsp?p=q]"));
    }


    /*
     * A <c:param> nested in a plugin processed tag inside the <c:url> body,
     * as the JSTL tag library validator allows, must still reach the working
     * URL of the enclosing URL tag, as the standard handler adds it to the
     * closest URL tag ancestor. The append must stay conditional on the
     * enclosing tag having been executed.
     */
    @Test
    public void testParamNestedInIf() throws Exception {
        ByteChunk res = new ByteChunk();

        int rc = getUrl("http://localhost:" + getPort() +
                "/test/jstl/url-param-nested-if.jsp", res, null);

        Assert.assertEquals(HttpServletResponse.SC_OK, rc);

        String body = res.toString();
        // The parameter of the executed <c:if> reaches the URL
        Assert.assertTrue(body, body.contains("U=[/test/a.jsp?p=q]"));
        // The parameter of the skipped <c:if> does not
        Assert.assertTrue(body, body.contains("U2=[/test/a.jsp]"));
    }


    /*
     * A <c:param> nested in a tag whose plugin falls back to the standard
     * handler, as <c:forEach> with a varStatus, is generated into the tag
     * method of that handler, where the working URL variable of an enclosing
     * plugin URL tag is out of scope. The enclosing URL tag, and the
     * parameters of that tag already generated inline, must then use the
     * standard handlers, which exchange the parameters at runtime. The
     * parameters precede the existing query string, as in the standard
     * handler.
     */
    @Test
    public void testParamNestedInPluginFallback() throws Exception {
        ByteChunk res = new ByteChunk();

        int rc = getUrl("http://localhost:" + getPort() +
                "/test/jstl/url-param-fallback-nested.jsp", res, null);

        String body = res.toString();
        Assert.assertEquals(body, HttpServletResponse.SC_OK, rc);
        Assert.assertTrue(body, body.contains("U=[/test/a.jsp?p=q]"));
        // Parameters before, within and after the fallen back tag
        Assert.assertTrue(body, body.contains("MIXED=[/test/a.jsp?a=1&b=2&c=3&q=1]"));
        // Only the closest URL tag returns to the standard handler
        Assert.assertTrue(body, body.contains("OUTER=[/test/o.jsp?x=1&z=3]"));
        Assert.assertTrue(body, body.contains("INNER=[/test/i.jsp?y=2]"));
        // Several parameters keep their order ahead of the query string
        Assert.assertTrue(body, body.contains("ORDERED=[/test/a.jsp?a=1&b=2&q=1&r=2]"));
    }
}
