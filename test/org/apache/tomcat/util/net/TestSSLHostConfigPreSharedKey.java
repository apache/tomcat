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
package org.apache.tomcat.util.net;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.util.net.openssl.ciphers.MessageDigest;

public class TestSSLHostConfigPreSharedKey {

    @Test
    public void testDefaultValues() {
        SSLHostConfigPreSharedKey preSharedKey = new SSLHostConfigPreSharedKey();

        Assert.assertNull(preSharedKey.getSSLHostConfig());
        Assert.assertNull(preSharedKey.getIdentity());
        Assert.assertNull(preSharedKey.getKey());
        Assert.assertNull(preSharedKey.getKeyInternal());
        Assert.assertEquals("SHA256", preSharedKey.getDigest());
        Assert.assertSame(MessageDigest.SHA256, preSharedKey.getDigestInternal());
    }


    @Test
    public void testHostConfig() {
        SSLHostConfig hc = new SSLHostConfig();
        SSLHostConfigPreSharedKey preSharedKey = new SSLHostConfigPreSharedKey(hc);

        Assert.assertSame(hc, preSharedKey.getSSLHostConfig());
        // The host must add the key. The key does not do that.
        Assert.assertTrue(hc.getPreSharedKeys().isEmpty());

        Assert.assertNull(new SSLHostConfigPreSharedKey(null).getSSLHostConfig());
    }


    @Test
    public void testIdentity() {
        SSLHostConfigPreSharedKey preSharedKey = new SSLHostConfigPreSharedKey();

        preSharedKey.setIdentity("client-1");
        Assert.assertEquals("client-1", preSharedKey.getIdentity());

        preSharedKey.setIdentity(null);
        Assert.assertNull(preSharedKey.getIdentity());

        // Only the identity changed
        Assert.assertNull(preSharedKey.getKeyInternal());
        Assert.assertSame(MessageDigest.SHA256, preSharedKey.getDigestInternal());
    }


    @Test
    public void testKey() {
        SSLHostConfigPreSharedKey preSharedKey = new SSLHostConfigPreSharedKey();

        // Upper case and lower case digits are accepted. The text form is always in lower case.
        preSharedKey.setKey("00017f80FFaB");
        Assert.assertArrayEquals(new byte[] { 0, 1, 0x7f, (byte) 0x80, (byte) 0xff, (byte) 0xab },
                preSharedKey.getKeyInternal());
        Assert.assertEquals("00017f80ffab", preSharedKey.getKey());

        preSharedKey.setKey("");
        Assert.assertEquals(0, preSharedKey.getKeyInternal().length);
        Assert.assertEquals("", preSharedKey.getKey());

        preSharedKey.setKey("0a");
        preSharedKey.setKey(null);
        Assert.assertNull(preSharedKey.getKeyInternal());
        Assert.assertNull(preSharedKey.getKey());

        // Only the key changed
        Assert.assertNull(preSharedKey.getIdentity());
        Assert.assertSame(MessageDigest.SHA256, preSharedKey.getDigestInternal());
    }


    @Test
    public void testKeyInvalid() {
        SSLHostConfigPreSharedKey preSharedKey = new SSLHostConfigPreSharedKey();
        preSharedKey.setKey("0a0b");

        // An odd number of digits, and characters that are not hexadecimal digits
        for (String invalid : new String[] { "0", "0a0", "0g", "g0", "0a 0b", "0x0a", "-1" }) {
            Assert.assertThrows(invalid, IllegalArgumentException.class, () -> preSharedKey.setKey(invalid));
            // The key that was set before is kept
            Assert.assertEquals(invalid, "0a0b", preSharedKey.getKey());
        }
    }


    @Test
    public void testDigest() {
        SSLHostConfigPreSharedKey preSharedKey = new SSLHostConfigPreSharedKey();

        // The case of the name, and any hyphen in it, are ignored
        String[][] digests = { { "SHA384", "SHA384" }, { "SHA-384", "SHA384" }, { "sha384", "SHA384" },
                { "Sha-256", "SHA256" }, { "s-h-a-1", "SHA1" }, { "md5", "MD5" }, { "GOST94", "GOST94" },
                { "gost89mac", "GOST89MAC" }, { "aead", "AEAD" } };
        for (String[] digest : digests) {
            preSharedKey.setDigest(digest[0]);
            Assert.assertEquals(digest[0], digest[1], preSharedKey.getDigest());
            Assert.assertSame(digest[0], MessageDigest.valueOf(digest[1]), preSharedKey.getDigestInternal());
        }

        // Only the digest changed
        Assert.assertNull(preSharedKey.getIdentity());
        Assert.assertNull(preSharedKey.getKeyInternal());
    }


    @Test
    public void testDigestNull() {
        SSLHostConfigPreSharedKey preSharedKey = new SSLHostConfigPreSharedKey();

        // Null removes the digest. It does not bring the default back.
        preSharedKey.setDigest(null);
        Assert.assertNull(preSharedKey.getDigest());
        Assert.assertNull(preSharedKey.getDigestInternal());

        preSharedKey.setDigest("SHA384");
        Assert.assertEquals("SHA384", preSharedKey.getDigest());
        Assert.assertSame(MessageDigest.SHA384, preSharedKey.getDigestInternal());
    }


    @Test
    public void testDigestInvalid() {
        SSLHostConfigPreSharedKey preSharedKey = new SSLHostConfigPreSharedKey();
        preSharedKey.setDigest("SHA384");

        for (String invalid : new String[] { "", "-", "SHA", "SHA512", "SHA_256", "SHA 256", " SHA256", "SHA256 " }) {
            Assert.assertThrows(invalid, IllegalArgumentException.class, () -> preSharedKey.setDigest(invalid));
            // The digest that was set before is kept
            Assert.assertEquals(invalid, "SHA384", preSharedKey.getDigest());
            Assert.assertSame(invalid, MessageDigest.SHA384, preSharedKey.getDigestInternal());
        }
    }


    @Test
    public void testSerialization() throws Exception {
        SSLHostConfig hc = new SSLHostConfig();
        hc.setHostName("psk.example.org");
        SSLHostConfigPreSharedKey preSharedKey = new SSLHostConfigPreSharedKey(hc);
        preSharedKey.setIdentity("client-1");
        preSharedKey.setKey("00017f80ffab");
        // Not the default, so that a copy that has the default is found
        preSharedKey.setDigest("SHA384");

        SSLHostConfigPreSharedKey copy = copy(preSharedKey);
        Assert.assertNotSame(preSharedKey, copy);
        Assert.assertNotSame(hc, copy.getSSLHostConfig());
        Assert.assertEquals("psk.example.org", copy.getSSLHostConfig().getHostName());
        Assert.assertEquals("client-1", copy.getIdentity());
        Assert.assertArrayEquals(new byte[] { 0, 1, 0x7f, (byte) 0x80, (byte) 0xff, (byte) 0xab },
                copy.getKeyInternal());
        Assert.assertSame(MessageDigest.SHA384, copy.getDigestInternal());

        // Values that are not set are not replaced by default values
        SSLHostConfigPreSharedKey empty = new SSLHostConfigPreSharedKey();
        empty.setDigest(null);
        copy = copy(empty);
        Assert.assertNull(copy.getSSLHostConfig());
        Assert.assertNull(copy.getIdentity());
        Assert.assertNull(copy.getKeyInternal());
        Assert.assertNull(copy.getDigestInternal());
    }


    private static SSLHostConfigPreSharedKey copy(SSLHostConfigPreSharedKey preSharedKey) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream oos = new ObjectOutputStream(bytes)) {
            oos.writeObject(preSharedKey);
        }
        try (ObjectInputStream ois = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            return (SSLHostConfigPreSharedKey) ois.readObject();
        }
    }
}
