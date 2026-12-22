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
import java.util.Arrays;
import java.util.Collections;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.util.net.TLSClientHelloExtractor.ExtractorResult;
import org.apache.tomcat.util.net.openssl.ciphers.Cipher;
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


    @Test
    public void testSniHostNameAfterOtherNameType() throws IOException {
        // Only host_name is defined but other types are allowed. They are skipped.
        byte[] names = concat(serverName(1, "other"), serverName(0, "good.example"));
        Assert.assertEquals("good.example", extractSni(extension(0, vector16(names))));
    }


    @Test
    public void testSniHostNameBeforeOtherNameType() throws IOException {
        byte[] names = concat(serverName(0, "good.example"), serverName(1, "other"));
        Assert.assertEquals("good.example", extractSni(extension(0, vector16(names))));
    }


    @Test
    public void testSniOtherNameTypeOnly() throws IOException {
        // Not a host name so no host name is present
        Assert.assertNull(extractSni(extension(0, vector16(serverName(1, "other")))));
    }


    @Test(expected = IOException.class)
    public void testSniDuplicateHostName() throws IOException {
        byte[] names = concat(serverName(0, "good.example"), serverName(0, "evil.example"));
        extractSni(extension(0, vector16(names)));
    }


    @Test(expected = IOException.class)
    public void testSniEmptyList() throws IOException {
        extractSni(extension(0, vector16(new byte[0])));
    }


    @Test(expected = IOException.class)
    public void testSniNameLongerThanList() throws IOException {
        // The name claims to be longer than the list that contains it
        byte[] name = concat(new byte[] { 0 }, new byte[] { 0, 20 }, "good.example".getBytes(StandardCharsets.US_ASCII));
        extractSni(extension(0, vector16(name)));
    }


    @Test(expected = IOException.class)
    public void testSniListShorterThanExtension() throws IOException {
        // Data in the extension after the list
        byte[] data = concat(vector16(serverName(0, "good.example")), new byte[] { 0, 0, 0, 0 });
        extractSni(extension(0, data));
    }


    @Test(expected = IOException.class)
    public void testSniListLongerThanExtension() throws IOException {
        // The extension is too short for the list it contains
        byte[] data = vector16(serverName(0, "good.example"));
        extractSni(extensionWithLength(0, 4, data));
    }


    @Test(expected = IOException.class)
    public void testExtensionSizeLessThanContent() throws IOException {
        byte[] groups = extensionWithLength(10, 2, vector16(new byte[] { 0, 0x1D }));
        extractSni(extension(0, vector16(serverName(0, "good.example"))), groups);
    }


    @Test(expected = IOException.class)
    public void testExtensionSizeGreaterThanContent() throws IOException {
        byte[] groups = extensionWithLength(10, 8, vector16(new byte[] { 0, 0x1D }));
        extractSni(extension(0, vector16(serverName(0, "good.example"))), groups);
    }


    @Test(expected = IOException.class)
    public void testUnknownExtensionExtendsBeyondExtensions() throws IOException {
        // The extension claims to extend beyond the end of the extensions in the client hello
        extractSni(extensionWithLength(0x1234, 100, new byte[4]));
    }


    @Test(expected = IOException.class)
    public void testDuplicateKnownExtension() throws IOException {
        byte[] alpn = extension(16, vector16(new byte[] { 2, 'h', '2' }));
        extractSni(alpn, alpn);
    }


    @Test(expected = IOException.class)
    public void testDuplicateSniExtension() throws IOException {
        byte[] sni = extension(0, vector16(serverName(0, "good.example")));
        extractSni(sni, sni);
    }


    @Test(expected = IOException.class)
    public void testDuplicateUnknownExtension() throws IOException {
        extractSni(extension(0x1234, new byte[2]), extension(0x1234, new byte[3]));
    }


    @Test
    public void testDifferentUnknownExtensions() throws IOException {
        // GREASE values (RFC 8701) are different types
        Assert.assertEquals("good.example", extractSni(extension(0x0A0A, new byte[0]),
                extension(0, vector16(serverName(0, "good.example"))), extension(0x1A1A, new byte[1])));
    }


    @Test(expected = IOException.class)
    public void testExtensionsLongerThanClientHello() throws IOException {
        byte[] extensions = extension(0, vector16(serverName(0, "good.example")));
        byte[] body = concat(new byte[] { 3, 3 }, new byte[32], new byte[] { 0 }, vector16(new byte[] { 0x13, 0x01 }),
                new byte[] { 1, 0 }, concat(new byte[] { (byte) ((extensions.length + 8) >> 8),
                        (byte) (extensions.length + 8) }, extensions));
        byte[] handshake = concat(new byte[] { 1, 0, (byte) (body.length >> 8), (byte) body.length }, body);
        byte[] record = concat(new byte[] { 22, 3, 1 }, vector16(handshake));

        ByteBuffer testInput = ByteBuffer.allocate(1024);
        testInput.put(record);
        // More data after the client hello that the extensions must not be allowed to read
        testInput.put(new byte[8]);
        @SuppressWarnings("unused")
        TLSClientHelloExtractor unused = new TLSClientHelloExtractor(testInput);
    }


    @Test
    public void testClientHelloInTwoRecords() throws IOException {
        /*
         * The content of a client hello that does not fit into a single record is never used, whether or not the next
         * record has been received and wherever the client hello is split. In particular, the header of the next record
         * must not be read as if it was part of the client hello.
         */
        byte[] sni = extension(0, vector16(serverName(0, "good.example")));
        byte[] handshake = handshake(CLIENT_HELLO_START, vector16(sni));
        for (int i = 1; i < handshake.length; i++) {
            byte[] first = record(Arrays.copyOfRange(handshake, 0, i));
            byte[] second = record(Arrays.copyOfRange(handshake, i, handshake.length));
            assertNothingExtracted("First record only, split at [" + i + "]", first);
            assertNothingExtracted("Both records, split at [" + i + "]", concat(first, second));
        }
    }


    private void assertNothingExtracted(String message, byte[] data) throws IOException {
        ByteBuffer testInput = ByteBuffer.allocate(1024);
        testInput.put(data);
        TLSClientHelloExtractor extractor = new TLSClientHelloExtractor(testInput);
        Assert.assertEquals(message, ExtractorResult.NOT_PRESENT, extractor.getResult());
        Assert.assertTrue(message, extractor.getClientRequestedCipherNames().isEmpty());
        Assert.assertTrue(message, extractor.getClientRequestedProtocols().isEmpty());
        // The buffer is passed to the TLS implementation so it must be unchanged
        Assert.assertEquals(message, data.length, testInput.position());
        Assert.assertEquals(message, testInput.capacity(), testInput.limit());
    }


    @Test
    public void testNoExtensions() throws IOException {
        doTestNoExtensions(record(handshake(CLIENT_HELLO_START)));
    }


    @Test
    public void testNoExtensionsWithRecordAfter() throws IOException {
        // The record that follows the client hello must not be read as the extensions
        doTestNoExtensions(concat(record(handshake(CLIENT_HELLO_START)), new byte[] { 20, 3, 3, 0, 1, 1 }));
    }


    @Test
    public void testNoExtensionsWithHandshakeMessageAfter() throws IOException {
        // The same but for a message that follows the client hello in the same record
        doTestNoExtensions(record(concat(handshake(CLIENT_HELLO_START), new byte[] { 16, 0, 0, 2, 0, 0 })));
    }


    private void doTestNoExtensions(byte[] data) throws IOException {
        ByteBuffer testInput = ByteBuffer.allocate(1024);
        testInput.put(data);
        TLSClientHelloExtractor extractor = new TLSClientHelloExtractor(testInput);
        Assert.assertEquals(ExtractorResult.NOT_PRESENT, extractor.getResult());
        Assert.assertEquals(Collections.singletonList(Cipher.TLS_AES_128_GCM_SHA256),
                extractor.getClientRequestedCiphers());
        // Without the supported versions extension, the version of the client hello is the requested protocol
        Assert.assertEquals(Collections.singletonList(Constants.SSL_PROTO_TLSv1_2),
                extractor.getClientRequestedProtocols());
    }


    @Test(expected = IOException.class)
    public void testContentLongerThanClientHello() throws IOException {
        // The declared size ends in the middle of the cipher suites. The rest is in the record but not in the message.
        byte[] handshake = handshake(CLIENT_HELLO_START);
        handshake[3] = 38;
        doTestNoExtensions(record(handshake));
    }


    private String extractSni(byte[]... extensions) throws IOException {
        byte[] body = concat(new byte[] { 3, 3 }, new byte[32], new byte[] { 0 }, vector16(new byte[] { 0x13, 0x01 }),
                new byte[] { 1, 0 }, vector16(concat(extensions)));
        byte[] handshake = concat(new byte[] { 1, 0, (byte) (body.length >> 8), (byte) body.length }, body);
        byte[] record = concat(new byte[] { 22, 3, 1 }, vector16(handshake));

        ByteBuffer testInput = ByteBuffer.allocate(1024);
        testInput.put(record);
        TLSClientHelloExtractor extractor = new TLSClientHelloExtractor(testInput);

        Assert.assertEquals(ExtractorResult.COMPLETE, extractor.getResult());
        return extractor.getSNIValue();
    }


    // Everything before the extensions: TLS 1.2, random, no session ID, one cipher suite and no compression
    private static final byte[] CLIENT_HELLO_START = concat(new byte[] { 3, 3 }, new byte[32], new byte[] { 0 },
            vector16(new byte[] { 0x13, 0x01 }), new byte[] { 1, 0 });


    /*
     * A client hello message that contains the given parts.
     */
    private static byte[] handshake(byte[]... parts) {
        byte[] body = concat(parts);
        return concat(new byte[] { 1, 0, (byte) (body.length >> 8), (byte) body.length }, body);
    }


    /*
     * A handshake record that contains the given data.
     */
    private static byte[] record(byte[] data) {
        return concat(new byte[] { 22, 3, 1 }, vector16(data));
    }


    private static byte[] serverName(int type, String name) {
        return concat(new byte[] { (byte) type }, vector16(name.getBytes(StandardCharsets.US_ASCII)));
    }


    private static byte[] extensionWithLength(int type, int length, byte[] data) {
        return concat(new byte[] { (byte) (type >> 8), (byte) type, (byte) (length >> 8), (byte) length }, data);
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
