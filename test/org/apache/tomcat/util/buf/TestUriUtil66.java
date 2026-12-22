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

import java.io.IOException;
import java.net.URI;
import java.net.URL;

import org.junit.Assert;
import org.junit.Test;

/*
 * f is a hex digit so "f/" also appears in URLs at the end of an encoded byte that uses lower case hex digits and is
 * followed by "/", such as "%c3%af/" for U+00EF followed by "/". Only the separator may be escaped or replaced.
 */
public class TestUriUtil66 extends TesterUriUtilBase {

    public TestUriUtil66() {
        super("f");
    }

    @Test
    public void testBuildJarUrlEncodedCharacterBeforeSlash() throws IOException {
        String result = UriUtil.buildJarUrl("file:/patha/pathb%c3%af/pathcf/pathd").toString();
        Assert.assertEquals("jar:file:/patha/pathb%c3%af/pathc%66/pathd!/", result);
    }

    @Test
    public void testWarToJarEncodedCharacterBeforeSlash() throws IOException {
        URL warUrl = URI.create("war:file:/patha/pathb%c3%af/path.warf/internal/path").toURL();
        Assert.assertEquals("jar:file:/patha/pathb%c3%af/path.war!/internal/path",
                UriUtil.warToJar(warUrl).toString());
    }

    @Test
    public void testIndexOfWarSeparatorEncodedCharacterBeforeSlash() {
        Assert.assertEquals(36, UriUtil.indexOfWarSeparator("war:file:/patha/pathb%c3%af/path.warf/internal/path"));
        Assert.assertEquals(-1, UriUtil.indexOfWarSeparator("war:file:/patha/pathb%c3%af/path.war"));
    }
}
