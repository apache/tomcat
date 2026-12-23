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
 * A and B are hex digits so "AB/" also appears in URLs as both digits of an encoded byte followed by "/", such as
 * "%C2%AB/" for U+00AB followed by "/". Only the separator may be escaped or replaced.
 */
public class TestUriUtil4142 extends TesterUriUtilBase {

    public TestUriUtil4142() {
        super("AB");
    }

    @Test
    public void testBuildJarUrlEncodedCharacterBeforeSlash() throws IOException {
        String result = UriUtil.buildJarUrl("file:/patha/pathb%C2%AB/pathcAB/pathd").toString();
        Assert.assertEquals("jar:file:/patha/pathb%C2%AB/pathc%41%42/pathd!/", result);
    }

    @Test
    public void testWarToJarEncodedCharacterBeforeSlash() throws IOException {
        URL warUrl = URI.create("war:file:/patha/pathb%C2%AB/path.warAB/internal/path").toURL();
        Assert.assertEquals("jar:file:/patha/pathb%C2%AB/path.war!/internal/path",
                UriUtil.warToJar(warUrl).toString());
    }

    @Test
    public void testIndexOfWarSeparatorEncodedCharacterBeforeSlash() {
        Assert.assertEquals(36, UriUtil.indexOfWarSeparator("war:file:/patha/pathb%C2%AB/path.warAB/internal/path"));
        Assert.assertEquals(-1, UriUtil.indexOfWarSeparator("war:file:/patha/pathb%C2%AB/path.war"));
    }
}
