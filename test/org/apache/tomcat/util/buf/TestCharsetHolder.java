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
package org.apache.tomcat.util.buf;

import java.io.UnsupportedEncodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import org.junit.Assert;
import org.junit.Test;

public class TestCharsetHolder {

    @Test
    public void testEmpty() throws Exception {
        Assert.assertSame(CharsetHolder.EMPTY, CharsetHolder.getInstance((String) null));
        Assert.assertSame(CharsetHolder.EMPTY, CharsetHolder.getInstance((Charset) null));
        Assert.assertNull(CharsetHolder.EMPTY.getName());
        Assert.assertNull(CharsetHolder.EMPTY.getCharset());
        Assert.assertNull(CharsetHolder.EMPTY.getValidatedCharset());
    }


    @Test
    public void testFromName() throws Exception {
        CharsetHolder holder = CharsetHolder.getInstance("utf-8");
        Assert.assertEquals("utf-8", holder.getName());
        Assert.assertEquals(StandardCharsets.UTF_8, holder.getCharset());
        Assert.assertEquals(StandardCharsets.UTF_8, holder.getValidatedCharset());
    }


    @Test
    public void testFromCharset() throws Exception {
        CharsetHolder holder = CharsetHolder.getInstance(StandardCharsets.ISO_8859_1);
        Assert.assertEquals("ISO-8859-1", holder.getName());
        Assert.assertEquals(StandardCharsets.ISO_8859_1, holder.getCharset());
        Assert.assertEquals(StandardCharsets.ISO_8859_1, holder.getValidatedCharset());
    }


    @Test
    public void testFromUnknownName() {
        CharsetHolder holder = CharsetHolder.getInstance("x-does-not-exist");
        Assert.assertEquals("x-does-not-exist", holder.getName());
        // The error is reported when the charset is used
        Assert.assertNull(holder.getCharset());
        Assert.assertThrows(UnsupportedEncodingException.class, holder::validate);
        Assert.assertThrows(UnsupportedEncodingException.class, holder::getValidatedCharset);
    }
}
