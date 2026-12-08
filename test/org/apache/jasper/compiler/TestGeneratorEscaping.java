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
package org.apache.jasper.compiler;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.tomcat.util.buf.ByteChunk;

/**
 * Test that values taken from the JSP source are escaped when they are written to string literals in the generated
 * Java source.
 */
public class TestGeneratorEscaping extends TomcatBaseTest {

    private static final String PROPERTY_SET_PROPERTY = "jasper.test.injected.setproperty";
    private static final String PROPERTY_DOCTYPE = "jasper.test.injected.doctype";
    private static final String PROPERTY_COMMENT = "jasper.test.injected.comment";

    @Test
    public void testSetPropertyAttributesEscaped() throws Exception {
        System.clearProperty(PROPERTY_SET_PROPERTY);
        try {
            getTomcatInstanceTestWebapp(false, true);

            int rc = getUrl("http://localhost:" + getPort() + "/test/jsp/generator/escape-setproperty.jsp",
                    new ByteChunk(), null);

            // The property does not exist so a runtime failure is expected
            Assert.assertEquals(500, rc);
            Assert.assertNull(System.getProperty(PROPERTY_SET_PROPERTY));
        } finally {
            System.clearProperty(PROPERTY_SET_PROPERTY);
        }
    }


    @Test
    public void testDoctypeAttributesEscaped() throws Exception {
        System.clearProperty(PROPERTY_DOCTYPE);
        try {
            getTomcatInstanceTestWebapp(false, true);

            ByteChunk res = new ByteChunk();
            int rc = getUrl("http://localhost:" + getPort() + "/test/jsp/generator/escape-doctype.jspx", res, null);

            Assert.assertEquals(res.toString(), 200, rc);
            Assert.assertNull(System.getProperty(PROPERTY_DOCTYPE));
            Assert.assertTrue(res.toString(), res.toString().contains("<!DOCTYPE root SYSTEM \"x\");java.lang.System.setProperty("));
        } finally {
            System.clearProperty(PROPERTY_DOCTYPE);
        }
    }


    @Test
    public void testTagAttributeInfoInCommentEscaped() throws Exception {
        System.clearProperty(PROPERTY_COMMENT);
        try {
            getTomcatInstanceTestWebapp(false, true);

            ByteChunk res = new ByteChunk();
            int rc = getUrl("http://localhost:" + getPort() + "/test/jsp/generator/comment-injection.jsp", res, null);

            Assert.assertEquals(res.toString(), 200, rc);
            Assert.assertTrue(res.toString(), res.toString().contains("OK"));
            Assert.assertNull(System.getProperty(PROPERTY_COMMENT));
        } finally {
            System.clearProperty(PROPERTY_COMMENT);
        }
    }


    @Test
    public void testEscapeComment() {
        Assert.assertEquals("a b", Generator.escapeComment("a b"));
        Assert.assertEquals("null", Generator.escapeComment(null));
        // Line terminators must not survive
        Assert.assertEquals("a\\nb\\rc", Generator.escapeComment("a\nb\rc"));
        // Backslashes are doubled so a Unicode escape for a line terminator is not processed by javac
        Assert.assertEquals("a\\\\u000ab", Generator.escapeComment("a\\u000ab"));
        Assert.assertEquals("\\\\\\\\u000a", Generator.escapeComment("\\\\u000a"));
    }


    @Test
    public void testGetCharset() {
        Assert.assertEquals("UTF-8", Generator.getCharset("text/xml;charset=UTF-8", "ISO-8859-1"));
        Assert.assertEquals("UTF-8", Generator.getCharset("text/xml; Charset=UTF-8; other=x", "ISO-8859-1"));
        Assert.assertEquals("UTF-8", Generator.getCharset("text/xml;charset=\"UTF-8\"", "ISO-8859-1"));
        Assert.assertEquals("ISO-8859-1", Generator.getCharset("text/html", "ISO-8859-1"));
        Assert.assertEquals("ISO-8859-1", Generator.getCharset("text/xml;charset=", "ISO-8859-1"));
        Assert.assertEquals("ISO-8859-1", Generator.getCharset(null, "ISO-8859-1"));
    }
}
