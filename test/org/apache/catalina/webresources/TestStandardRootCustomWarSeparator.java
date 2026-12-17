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
package org.apache.catalina.webresources;

import java.io.File;
import java.net.URI;
import java.net.URL;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.webresources.StandardRoot.BaseLocation;

/*
 * The WAR separator is read once, when UriUtil is loaded, so these tests need
 * a JVM of their own.
 */
public class TestStandardRootCustomWarSeparator {

    static {
        TomcatURLStreamHandlerFactory.register();
        System.setProperty("org.apache.tomcat.util.buf.UriUtil.WAR_SEPARATOR", "F");
    }


    @Test
    public void testBaseLocationEncodedCharacterBeforeSlash() throws Exception {
        URL url = URI.create("war:file:/patha/pathb%3F/path.warF/internal/path").toURL();
        BaseLocation baseLocation = new BaseLocation(url);
        Assert.assertEquals(new File("/patha/pathb?/path.war").getAbsolutePath(), baseLocation.getBasePath());
        Assert.assertEquals("internal/path", baseLocation.getArchivePath());
    }
}
