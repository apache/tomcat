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
package org.apache.tomcat.websocket;

import org.junit.Assert;
import org.junit.Test;

import websocket.ExamplesConfigurator;

public class TestExamplesConfigurator {

    @Test
    public void testNoOrigin() {
        Assert.assertTrue(ExamplesConfigurator.isOriginAllowed(null, "example.com:8080"));
        Assert.assertTrue(ExamplesConfigurator.isOriginAllowed("", "example.com:8080"));
        Assert.assertTrue(ExamplesConfigurator.isOriginAllowed(null, null));
    }


    @Test
    public void testSameOrigin() {
        Assert.assertTrue(ExamplesConfigurator.isOriginAllowed("http://example.com:8080", "example.com:8080"));
        Assert.assertTrue(ExamplesConfigurator.isOriginAllowed("https://EXAMPLE.com", "example.com"));
        Assert.assertTrue(ExamplesConfigurator.isOriginAllowed("http://[::1]:8080", "[::1]:8080"));
        Assert.assertTrue(ExamplesConfigurator.isOriginAllowed("http://localhost:8080", "localhost:8080"));
    }


    @Test
    public void testCrossOrigin() {
        Assert.assertFalse(ExamplesConfigurator.isOriginAllowed("http://evil.example.org", "example.com:8080"));
        Assert.assertFalse(ExamplesConfigurator.isOriginAllowed("http://example.com:8081", "example.com:8080"));
        Assert.assertFalse(ExamplesConfigurator.isOriginAllowed("http://example.com", "example.com:8080"));
        Assert.assertFalse(ExamplesConfigurator.isOriginAllowed("http://example.com.evil.org", "example.com"));
        Assert.assertFalse(ExamplesConfigurator.isOriginAllowed("http://example.com@evil.org", "example.com"));
        Assert.assertFalse(ExamplesConfigurator.isOriginAllowed("http://user@example.com", "example.com"));
        Assert.assertFalse(ExamplesConfigurator.isOriginAllowed("null", "example.com"));
        Assert.assertFalse(ExamplesConfigurator.isOriginAllowed("not a uri", "example.com"));
        Assert.assertFalse(ExamplesConfigurator.isOriginAllowed("http://example.com", null));
    }
}
