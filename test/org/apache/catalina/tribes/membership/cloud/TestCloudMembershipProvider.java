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
package org.apache.catalina.tribes.membership.cloud;

import org.junit.Assert;
import org.junit.Test;

/*
 * Tests the namespace lookup with the DNS provider, which has no source of its own for the namespace.
 */
public class TestCloudMembershipProvider {

    @Test
    public void testNamespaceFromFirstVariable() {
        Assert.assertEquals("first", new DNSMembershipProvider().resolveNamespace("first", "second"));
    }

    @Test
    public void testNamespaceFromSecondVariableWhenFirstNotSet() {
        Assert.assertEquals("second", new DNSMembershipProvider().resolveNamespace(null, "second"));
    }

    /*
     * A variable that is set to an empty value is treated as not set. It must not hide the variable that follows it.
     */
    @Test
    public void testNamespaceFromSecondVariableWhenFirstEmpty() {
        Assert.assertEquals("second", new DNSMembershipProvider().resolveNamespace("", "second"));
    }

    @Test
    public void testDefaultNamespaceWhenVariablesNotSet() {
        Assert.assertEquals("tomcat", new DNSMembershipProvider().resolveNamespace(null, null));
    }

    @Test
    public void testDefaultNamespaceWhenVariablesEmpty() {
        Assert.assertEquals("tomcat", new DNSMembershipProvider().resolveNamespace("", ""));
    }
}
