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

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.util.net.TLSClientHelloExtractor.ExtractorResult;
import org.apache.tomcat.util.net.openssl.ciphers.Group;
import org.apache.tomcat.util.net.openssl.ciphers.SignatureScheme;

public class TestTLSClientHelloExtractor {

    @Test
    public void testInputNeedRead01() throws IOException {
        ByteBuffer testInput = ByteBuffer.allocate(1024);
        doTestInputNeedRead(testInput);
    }


    @Test(expected=IOException.class)
    public void testInputMalformed01() throws IOException {
        ByteBuffer testInput = ByteBuffer.allocate(1024);

        // TLS handshake
        testInput.put((byte) 22);
        // TLS 1.0
        testInput.put((byte) 3);
        testInput.put((byte) 1);
        // Record length 0 (correct, but not legal)
        testInput.put((byte) 0);
        testInput.put((byte) 0);

        doTestInputNeedRead(testInput);
    }


    @Test(expected=IOException.class)
    public void testInputMalformed02() throws IOException {
        ByteBuffer testInput = ByteBuffer.allocate(1024);

        // TLS handshake
        testInput.put((byte) 22);
        // TLS 1.0
        testInput.put((byte) 3);
        testInput.put((byte) 1);
        // Record length 4
        testInput.put((byte) 0);
        testInput.put((byte) 4);
        // Type 1 (client hello)
        testInput.put((byte) 1);
        // Client hello size 0 (correct, but not legal)
        testInput.put((byte) 0);
        testInput.put((byte) 0);
        testInput.put((byte) 0);

        doTestInputNeedRead(testInput);
    }


    @Test
    public void testExtensionsAfterSniAlpnAndVersions() throws IOException {
        doTestExtensionsAfterSniAlpnAndVersions(new byte[0]);
    }


    @Test
    public void testDataAfterClientHello() throws IOException {
        // A change cipher spec record
        doTestExtensionsAfterSniAlpnAndVersions(new byte[] { 20, 3, 3, 0, 1, 1 });
    }


    private void doTestExtensionsAfterSniAlpnAndVersions(byte[] trailingData) throws IOException {
        // Extensions can arrive in any order
        byte[] host = "localhost".getBytes(StandardCharsets.US_ASCII);
        byte[] sni = extension(0, vector16(concat(new byte[] { 0 }, vector16(host))));
        byte[] alpn = extension(16, vector16(new byte[] { 2, 'h', '2' }));
        byte[] versions = extension(43, new byte[] { 2, 3, 4 });
        byte[] signatureSchemes = extension(13, vector16(new byte[] { 4, 3 }));
        byte[] groups = extension(10, vector16(new byte[] { 0, 0x1D }));
        byte[] extensions = concat(sni, alpn, versions, signatureSchemes, groups);

        byte[] body = concat(new byte[] { 3, 3 }, new byte[32], new byte[] { 0 }, vector16(new byte[] { 0x13, 0x01 }),
                new byte[] { 1, 0 }, vector16(extensions));
        byte[] handshake = concat(new byte[] { 1, 0, (byte) (body.length >> 8), (byte) body.length }, body);
        byte[] record = concat(new byte[] { 22, 3, 1 }, vector16(handshake));

        ByteBuffer testInput = ByteBuffer.allocate(1024);
        testInput.put(record);
        testInput.put(trailingData);
        TLSClientHelloExtractor extractor = new TLSClientHelloExtractor(testInput);

        Assert.assertEquals(ExtractorResult.COMPLETE, extractor.getResult());
        Assert.assertEquals("localhost", extractor.getSNIValue());
        Assert.assertTrue(extractor.getClientSignatureSchemes().contains(SignatureScheme.ecdsa_secp256r1_sha256));
        Assert.assertTrue(extractor.getClientSupportedGroups().contains(Group.x25519));
    }


    private static byte[] extension(int type, byte[] data) {
        return concat(new byte[] { (byte) (type >> 8), (byte) type }, vector16(data));
    }


    private static byte[] vector16(byte[] data) {
        return concat(new byte[] { (byte) (data.length >> 8), (byte) data.length }, data);
    }


    private static byte[] concat(byte[]... parts) {
        ByteBuffer bb = ByteBuffer.allocate(1024);
        for (byte[] part : parts) {
            bb.put(part);
        }
        byte[] result = new byte[bb.position()];
        bb.flip();
        bb.get(result);
        return result;
    }


    public void doTestInputMalformed(ByteBuffer input) throws IOException {
        TLSClientHelloExtractor extractor = new TLSClientHelloExtractor(input);
        // Expect this to fail
        extractor.getResult();
    }


    public void doTestInputNeedRead(ByteBuffer input) throws IOException {
        TLSClientHelloExtractor extractor = new TLSClientHelloExtractor(input);
        // Expect this to fail
        ExtractorResult result = extractor.getResult();
        Assert.assertEquals(ExtractorResult.NEED_READ, result);
    }
}
