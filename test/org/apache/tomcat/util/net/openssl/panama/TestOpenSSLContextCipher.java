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

import java.lang.foreign.MemorySegment;
import java.lang.reflect.Method;

import org.junit.Assert;
import org.junit.Test;

public class TestOpenSSLContextCipher {

    private static final int NID_KX_RSA = 1037;
    private static final int NID_KX_ECDHE = 1038;
    private static final int NID_KX_DHE = 1039;
    private static final int NID_AUTH_RSA = 1046;
    private static final int NID_AUTH_ECDSA = 1047;
    private static final int NID_AUTH_DSS = 1049;
    private static final int NID_AUTH_NULL = 1053;


    private static String authenticationMethod(int auth, int kx) throws Exception {
        Method method = OpenSSLContext.class.getDeclaredMethod("getCipherAuthenticationMethod", int.class, int.class);
        method.setAccessible(true);
        return (String) method.invoke(null, auth, kx);
    }


    @Test
    public void testCipherAuthenticationMethodMapping() throws Exception {
        Assert.assertEquals("RSA", authenticationMethod(NID_AUTH_RSA, NID_KX_RSA));
        Assert.assertEquals("DHE_DSS", authenticationMethod(NID_AUTH_DSS, NID_KX_DHE));
        Assert.assertEquals("DHE_RSA", authenticationMethod(NID_AUTH_RSA, NID_KX_DHE));
        Assert.assertEquals("DH_anon", authenticationMethod(NID_AUTH_NULL, NID_KX_DHE));
        Assert.assertEquals("UNKNOWN", authenticationMethod(0, NID_KX_DHE));
        Assert.assertEquals("ECDHE_ECDSA", authenticationMethod(NID_AUTH_ECDSA, NID_KX_ECDHE));
        Assert.assertEquals("ECDHE_RSA", authenticationMethod(NID_AUTH_RSA, NID_KX_ECDHE));
        Assert.assertEquals("ECDH_anon", authenticationMethod(NID_AUTH_NULL, NID_KX_ECDHE));
        Assert.assertEquals("UNKNOWN", authenticationMethod(0, NID_KX_ECDHE));
        Assert.assertEquals("UNKNOWN", authenticationMethod(NID_AUTH_RSA, 0));
    }


    @Test
    public void testGetCiphersWithNullContext() {
        Assert.assertNull(OpenSSLContext.getCiphers(MemorySegment.NULL));
    }
}
