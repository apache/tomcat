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
package org.apache.tomcat.util.net.openssl.panama;

import org.junit.Assert;
import org.junit.Test;

public class TestOpenSSLContextCipherPolicy {

    @Test
    public void testCipherPolicyOverride() {
        String property = OpenSSLContext.INSECURE_EXPORT_CIPHERS_PROPERTY;
        String previous = System.getProperty(property);
        try {
            System.clearProperty(property);
            Assert.assertEquals("!aNULL:!eNULL:!EXP:ALL:eNULL", OpenSSLContext.applyCipherPolicy("ALL:eNULL"));

            System.setProperty(property, "true");
            Assert.assertEquals("ALL:eNULL", OpenSSLContext.applyCipherPolicy("ALL:eNULL"));

            System.setProperty(property, "false");
            Assert.assertEquals("!aNULL:!eNULL:!EXP:ALL:eNULL", OpenSSLContext.applyCipherPolicy("ALL:eNULL"));
            Assert.assertNull(OpenSSLContext.applyCipherPolicy(null));
        } finally {
            if (previous == null) {
                System.clearProperty(property);
            } else {
                System.setProperty(property, previous);
            }
        }
    }
}
