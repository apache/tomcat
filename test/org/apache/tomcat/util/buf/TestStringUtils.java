/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.tomcat.util.buf;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;

import org.junit.Assert;
import org.junit.Test;

/*
 * None of the tests with null input should throw a NPE.
 */
public class TestStringUtils {

    @Test
    public void testNullArray() {
        Assert.assertEquals("", StringUtils.join((String[]) null));
    }


    @Test
    public void testNullArrayCharStringBuilder() {
        StringBuilder sb = new StringBuilder();
        StringUtils.join((String[]) null, ',', sb);
        Assert.assertEquals("", sb.toString());
    }


    @Test
    public void testNullCollection() {
        Assert.assertEquals("", StringUtils.join((Collection<String>) null));
    }


    @Test
    public void testNullCollectionChar() {
        Assert.assertEquals("", StringUtils.join(null, ','));
    }


    @Test
    public void testNullIterableCharStringBuilder() {
        StringBuilder sb = new StringBuilder();
        StringUtils.join((Iterable<String>) null, ',', sb);
        Assert.assertEquals("", sb.toString());
    }


    @Test
    public void testNullArrayCharFunctionStringBuilder() {
        StringBuilder sb = new StringBuilder();
        StringUtils.join((String[]) null, ',', null, sb);
        Assert.assertEquals("", sb.toString());
    }


    @Test
    public void testNullIterableCharFunctionStringBuilder() {
        StringBuilder sb = new StringBuilder();
        StringUtils.join((Iterable<String>) null, ',', null, sb);
        Assert.assertEquals("", sb.toString());
    }


    @Test
    public void testJoinTwoStrings() {
        Assert.assertEquals("a,b", StringUtils.join("a", "b"));
    }


    @Test
    public void testJoinArray() {
        Assert.assertEquals("a,b,c", StringUtils.join(new String[] { "a", "b", "c" }));
        StringBuilder sb = new StringBuilder("x");
        StringUtils.join(new String[] { "a", "b" }, ';', sb);
        Assert.assertEquals("xa;b", sb.toString());
    }


    @Test
    public void testJoinCollection() {
        Assert.assertEquals("", StringUtils.join(Collections.emptyList()));
        Assert.assertEquals("a", StringUtils.join(Collections.singletonList("a")));
        Assert.assertEquals("a,b", StringUtils.join(Arrays.asList("a", "b")));
        Assert.assertEquals("a|b", StringUtils.join(Arrays.asList("a", "b"), '|'));
    }


    @Test
    public void testJoinWithFunction() {
        StringBuilder sb = new StringBuilder();
        StringUtils.join(new Integer[] { Integer.valueOf(1), Integer.valueOf(2) }, ',', (i) -> "n" + i, sb);
        Assert.assertEquals("n1,n2", sb.toString());
    }


    @Test
    public void testSplitCommaSeparated() {
        Assert.assertArrayEquals(new String[0], StringUtils.splitCommaSeparated(null));
        Assert.assertArrayEquals(new String[0], StringUtils.splitCommaSeparated(""));
        Assert.assertArrayEquals(new String[] { "a", "b c", "d" }, StringUtils.splitCommaSeparated(" a , b c,d "));
        Assert.assertArrayEquals(new String[] { "a" }, StringUtils.splitCommaSeparated("a"));
    }


    @Test
    public void testSplitCommaSeparatedEmptyElements() {
        // Empty elements at the end are removed. Other empty elements are kept.
        Assert.assertArrayEquals(new String[] { "a" }, StringUtils.splitCommaSeparated("a,"));
        Assert.assertArrayEquals(new String[] { "a" }, StringUtils.splitCommaSeparated("a,,"));
        Assert.assertArrayEquals(new String[0], StringUtils.splitCommaSeparated(","));
        Assert.assertArrayEquals(new String[] { "", "a" }, StringUtils.splitCommaSeparated(",a"));
        Assert.assertArrayEquals(new String[] { "a", "", "b" }, StringUtils.splitCommaSeparated("a,,b"));
        Assert.assertArrayEquals(new String[] { "a", "", "b" }, StringUtils.splitCommaSeparated("a, ,b"));
        // An element of only whitespace is an empty element
        Assert.assertArrayEquals(new String[] { "a" }, StringUtils.splitCommaSeparated("a, "));
        Assert.assertArrayEquals(new String[] { "a" }, StringUtils.splitCommaSeparated("a , , "));
        Assert.assertArrayEquals(new String[0], StringUtils.splitCommaSeparated(" "));
        Assert.assertArrayEquals(new String[0], StringUtils.splitCommaSeparated(" , "));
    }


    @Test
    public void testSplitCommaSeparatedUnicodeWhitespace() {
        // U+2003 is an em space
        Assert.assertArrayEquals(new String[] { "a", "b" },
                StringUtils.splitCommaSeparated("\u2003a\u2003,\u2003b\u2003"));
    }
}
