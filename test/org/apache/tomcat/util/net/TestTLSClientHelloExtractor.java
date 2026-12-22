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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.unittest.TesterLogValidationFilter;
import org.apache.tomcat.util.net.TLSClientHelloExtractor.ExtractorResult;
import org.apache.tomcat.util.net.openssl.ciphers.Cipher;
import org.apache.tomcat.util.net.openssl.ciphers.Group;
import org.apache.tomcat.util.net.openssl.ciphers.SignatureScheme;
import org.apache.tomcat.util.res.StringManager;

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
    public void testSniNameLongerThanListWithinExtension() throws IOException {
        // The name claims 2 bytes more than the list that contains it. The extension has those bytes after the list.
        byte[] data = concat(new byte[] { 0, 15 }, new byte[] { 0 }, new byte[] { 0, 14 },
                "good.examplexx".getBytes(StandardCharsets.US_ASCII));
        extractSni(extension(0, data));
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
    public void testExtensionSizeGreaterThanContentWithExtensionAfter() throws IOException {
        // The data in the extension after the list of groups would be a valid extension
        byte[] groups = extension(10, concat(vector16(new byte[] { 0, 0x1D }), extension(0x1234, new byte[0])));
        extractSni(extension(0, vector16(serverName(0, "good.example"))), groups);
    }


    @Test(expected = IOException.class)
    public void testUnknownExtensionExtendsBeyondExtensions() throws IOException {
        // The extension claims to extend beyond the end of the extensions in the client hello
        extractSni(extensionWithLength(0x1234, 100, new byte[4]));
    }


    @Test(expected = IOException.class)
    public void testUnknownExtensionExtendsBeyondExtensionsWithinClientHello() throws IOException {
        // The client hello has 4 bytes after the extensions and the extension claims them
        byte[] extensions = extensionWithLength(0x1234, 8, new byte[4]);
        ByteBuffer testInput = ByteBuffer.allocate(1024);
        testInput.put(record(handshake(CLIENT_HELLO_START, vector16(extensions), new byte[4])));
        @SuppressWarnings("unused")
        TLSClientHelloExtractor unused = new TLSClientHelloExtractor(testInput);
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
        // Wherever the client hello is split, including within the size of the client hello
        byte[] handshake = handshake(CLIENT_HELLO_START, vector16(SNI_GOOD_EXAMPLE));
        for (int i = 1; i < handshake.length; i++) {
            byte[] first = record(Arrays.copyOfRange(handshake, 0, i));
            byte[] second = record(Arrays.copyOfRange(handshake, i, handshake.length));
            byte[] both = concat(first, second);
            doTestSplitClientHello("Split at [" + i + "]", both);

            // Any part of the second record may not have been received yet
            for (int received = first.length; received < both.length; received++) {
                String message = "Split at [" + i + "], received [" + received + "]";
                ByteBuffer testInput = ByteBuffer.allocate(1024);
                testInput.put(both, 0, received);
                Assert.assertEquals(message, ExtractorResult.NEED_READ,
                        new TLSClientHelloExtractor(testInput).getResult());

                // The same but there is no room in the buffer to read the rest
                testInput = ByteBuffer.allocate(received);
                testInput.put(both, 0, received);
                Assert.assertEquals(message, ExtractorResult.UNDERFLOW,
                        new TLSClientHelloExtractor(testInput).getResult());
            }
        }
    }


    @Test
    public void testClientHelloInManyRecords() throws IOException {
        byte[] handshake = handshake(CLIENT_HELLO_START, vector16(SNI_GOOD_EXAMPLE));
        for (int size = 1; size < handshake.length; size++) {
            byte[] data = new byte[0];
            for (int i = 0; i < handshake.length; i += size) {
                data = concat(data, record(Arrays.copyOfRange(handshake, i, Math.min(i + size, handshake.length))));
            }
            doTestSplitClientHello("Records of [" + size + "]", data);
        }
    }


    @Test
    public void testClientHelloLargerThan64k() throws IOException {
        // 30000 cipher suites and a padding extension of 40000 bytes
        ByteBuffer body = ByteBuffer.allocate(110000);
        body.putShort((short) 0x0303).put(new byte[32]).put((byte) 0);
        body.putShort((short) 60000);
        for (int i = 0; i < 30000; i++) {
            body.putShort((short) 0x1301);
        }
        body.put((byte) 1).put((byte) 0);
        body.putShort((short) (SNI_GOOD_EXAMPLE.length + 4 + 40000));
        body.put(SNI_GOOD_EXAMPLE);
        body.putShort((short) 21).putShort((short) 40000).put(new byte[40000]);
        body.flip();
        // All three bytes of the size are used and the lower two are 128 or more
        int size = body.remaining();
        Assert.assertEquals(0x0186E2, size);

        ByteBuffer handshake = ByteBuffer.allocate(4 + size);
        handshake.put((byte) 1).put((byte) (size >> 16)).put((byte) (size >> 8)).put((byte) size).put(body);
        handshake.flip();

        // Records of the largest size
        ByteBuffer testInput = ByteBuffer.allocate(120000);
        while (handshake.hasRemaining()) {
            byte[] data = new byte[Math.min(16384, handshake.remaining())];
            handshake.get(data);
            testInput.put((byte) 22).put((byte) 3).put((byte) 3).putShort((short) data.length).put(data);
        }
        int position = testInput.position();

        TLSClientHelloExtractor extractor = new TLSClientHelloExtractor(testInput);
        Assert.assertEquals(ExtractorResult.COMPLETE, extractor.getResult());
        Assert.assertEquals("good.example", extractor.getSNIValue());
        Assert.assertEquals(Collections.nCopies(30000, "TLS_AES_128_GCM_SHA256"),
                extractor.getClientRequestedCipherNames());
        Assert.assertEquals(position, testInput.position());
    }


    @Test
    public void testClientHelloInTwoRecordsWithMessageAfter() throws IOException {
        // The second record contains the end of the client hello and the start of another message
        byte[] handshake = handshake(CLIENT_HELLO_START, vector16(SNI_GOOD_EXAMPLE));
        byte[] first = record(Arrays.copyOfRange(handshake, 0, 50));
        byte[] second = record(concat(Arrays.copyOfRange(handshake, 50, handshake.length), new byte[] { 16, 0, 0, 2 }));
        doTestSplitClientHello("Message after", concat(first, second));
    }


    @Test
    public void testClientHelloInTwoRecordsWithEmptyRecordBetween() throws IOException {
        // Not permitted by RFC 8446. Some TLS implementations reject it and some do not. It has no content to add.
        byte[] handshake = handshake(CLIENT_HELLO_START, vector16(SNI_GOOD_EXAMPLE));
        byte[] first = record(Arrays.copyOfRange(handshake, 0, 50));
        byte[] second = record(Arrays.copyOfRange(handshake, 50, handshake.length));
        doTestSplitClientHello("Empty record", concat(first, record(new byte[0]), second));
    }


    @Test
    public void testClientHelloInTwoRecordsDirectBuffer() throws IOException {
        byte[] handshake = handshake(CLIENT_HELLO_START, vector16(SNI_GOOD_EXAMPLE));
        ByteBuffer testInput = ByteBuffer.allocateDirect(1024);
        testInput.put(record(Arrays.copyOfRange(handshake, 0, 50)));
        testInput.put(record(Arrays.copyOfRange(handshake, 50, handshake.length)));
        Assert.assertEquals("good.example", new TLSClientHelloExtractor(testInput).getSNIValue());
    }


    @Test(expected = IOException.class)
    public void testClientHelloInTwoRecordsMalformed() throws IOException {
        // The size of the extensions is greater than the size of the client hello
        byte[] handshake = handshake(CLIENT_HELLO_START, new byte[] { 0, 8, 0x12, 0x34, 0, 0 });
        ByteBuffer testInput = ByteBuffer.allocate(1024);
        testInput.put(record(Arrays.copyOfRange(handshake, 0, 20)));
        testInput.put(record(Arrays.copyOfRange(handshake, 20, handshake.length)));
        // More data that the extensions must not be allowed to read
        testInput.put(record(new byte[8]));
        @SuppressWarnings("unused")
        TLSClientHelloExtractor unused = new TLSClientHelloExtractor(testInput);
    }


    @Test
    public void testClientHelloInterrupted() throws IOException {
        // A record of another type is not permitted between the records of a client hello
        byte[] handshake = handshake(CLIENT_HELLO_START, vector16(SNI_GOOD_EXAMPLE));
        byte[] first = record(Arrays.copyOfRange(handshake, 0, 50));
        byte[] alert = new byte[] { 21, 3, 3, 0, 2, 1, 90 };
        byte[] second = record(Arrays.copyOfRange(handshake, 50, handshake.length));

        String loggerName = TLSClientHelloExtractor.class.getName();
        // Hold a reference so the level is not lost when the logger is garbage collected
        Logger logger = Logger.getLogger(loggerName);
        Level level = logger.getLevel();
        try {
            for (Level l : new Level[] { Level.INFO, Level.FINE }) {
                logger.setLevel(l);
                TesterLogValidationFilter filter = TesterLogValidationFilter.add(Level.FINE,
                        sm.getString("sniExtractor.clientHelloInterrupted", "21"), null, loggerName);
                assertNotPresent(concat(first, alert, second));
                Assert.assertEquals(l == Level.FINE ? 1 : 0, filter.getMessageCount());
            }
        } finally {
            logger.setFilter(null);
            logger.setLevel(level);
        }
    }


    private void doTestSplitClientHello(String message, byte[] data) throws IOException {
        ByteBuffer testInput = ByteBuffer.allocate(1024);
        testInput.put(data);
        TLSClientHelloExtractor extractor = new TLSClientHelloExtractor(testInput);
        Assert.assertEquals(message, ExtractorResult.COMPLETE, extractor.getResult());
        Assert.assertEquals(message, "good.example", extractor.getSNIValue());
        Assert.assertEquals(message, Collections.singletonList("TLS_AES_128_GCM_SHA256"),
                extractor.getClientRequestedCipherNames());
        Assert.assertEquals(message, Collections.singletonList(Constants.SSL_PROTO_TLSv1_2),
                extractor.getClientRequestedProtocols());

        // The buffer is passed to the TLS implementation so it must be unchanged
        Assert.assertEquals(message, data.length, testInput.position());
        Assert.assertEquals(message, testInput.capacity(), testInput.limit());
        byte[] content = new byte[data.length];
        testInput.flip();
        testInput.get(content);
        Assert.assertArrayEquals(message, data, content);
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
        assertTooEarly(extractor, false);
        Assert.assertEquals(Collections.singletonList(Cipher.TLS_AES_128_GCM_SHA256),
                extractor.getClientRequestedCiphers());
        Assert.assertEquals(Collections.singletonList("TLS_AES_128_GCM_SHA256"),
                extractor.getClientRequestedCipherNames());
        Assert.assertTrue(extractor.getClientRequestedApplicationProtocols().isEmpty());
        Assert.assertTrue(extractor.getClientSupportedGroups().isEmpty());
        Assert.assertTrue(extractor.getClientSignatureSchemes().isEmpty());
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


    @Test
    public void testIncompleteRecordHeader() throws IOException {
        ByteBuffer testInput = ByteBuffer.allocate(1024);
        testInput.put(new byte[] { 22, 3, 1, 0 });
        Assert.assertEquals(ExtractorResult.NEED_READ, new TLSClientHelloExtractor(testInput).getResult());
    }


    @Test
    public void testIncompleteRecordHeaderBufferFull() throws IOException {
        // There is no room to read the rest of the record header
        ByteBuffer testInput = ByteBuffer.allocate(4);
        testInput.put(new byte[] { 22, 3, 1, 0 });
        Assert.assertEquals(ExtractorResult.UNDERFLOW, new TLSClientHelloExtractor(testInput).getResult());
    }


    @Test
    public void testIncompleteRecord() throws IOException {
        byte[] record = clientHello(0x0303, SNI_GOOD_EXAMPLE);
        ByteBuffer testInput = ByteBuffer.allocate(1024);
        testInput.put(record, 0, record.length - 1);
        Assert.assertEquals(ExtractorResult.NEED_READ, new TLSClientHelloExtractor(testInput).getResult());

        // Once the rest of the record has been read, the same buffer can be parsed
        testInput.put(record[record.length - 1]);
        TLSClientHelloExtractor extractor = new TLSClientHelloExtractor(testInput);
        Assert.assertEquals(ExtractorResult.COMPLETE, extractor.getResult());
        Assert.assertEquals("good.example", extractor.getSNIValue());
    }


    @Test
    public void testIncompleteRecordBufferFull() throws IOException {
        // There is no room to read the rest of the record
        byte[] record = clientHello(0x0303, SNI_GOOD_EXAMPLE);
        ByteBuffer testInput = ByteBuffer.allocate(record.length - 1);
        testInput.put(record, 0, record.length - 1);
        Assert.assertEquals(ExtractorResult.UNDERFLOW, new TLSClientHelloExtractor(testInput).getResult());
    }


    @Test
    public void testBufferStateRestored() throws IOException {
        byte[] record = clientHello(0x0303, SNI_GOOD_EXAMPLE);

        // Complete
        ByteBuffer testInput = ByteBuffer.allocate(1024);
        testInput.put(record);
        testInput.limit(1000);
        Assert.assertEquals(ExtractorResult.COMPLETE, new TLSClientHelloExtractor(testInput).getResult());
        Assert.assertEquals(record.length, testInput.position());
        Assert.assertEquals(1000, testInput.limit());

        // Need to read more data
        testInput = ByteBuffer.allocate(1024);
        testInput.put(record, 0, 20);
        testInput.limit(1000);
        Assert.assertEquals(ExtractorResult.NEED_READ, new TLSClientHelloExtractor(testInput).getResult());
        Assert.assertEquals(20, testInput.position());
        Assert.assertEquals(1000, testInput.limit());

        // Malformed
        testInput = ByteBuffer.allocate(1024);
        testInput.put(clientHello(0x0303, extension(0, vector16(new byte[0]))));
        int position = testInput.position();
        testInput.limit(1000);
        try {
            new TLSClientHelloExtractor(testInput).getResult();
            Assert.fail("Malformed client hello was accepted");
        } catch (IOException ioe) {
            // Expected
        }
        Assert.assertEquals(position, testInput.position());
        Assert.assertEquals(1000, testInput.limit());
    }


    @Test
    public void testBufferStateRestoredWithDataAfter() throws IOException {
        byte[] record = clientHello(0x0303, SNI_GOOD_EXAMPLE);

        // Complete, with data after the client hello that is not read
        ByteBuffer testInput = ByteBuffer.allocate(1024);
        testInput.put(record);
        testInput.put(new byte[10]);
        testInput.limit(1000);
        Assert.assertEquals(ExtractorResult.COMPLETE, new TLSClientHelloExtractor(testInput).getResult());
        Assert.assertEquals(record.length + 10, testInput.position());
        Assert.assertEquals(1000, testInput.limit());

        // Malformed, detected before the end of the data
        testInput = ByteBuffer.allocate(1024);
        testInput.put(clientHello(0x0303, SNI_GOOD_EXAMPLE, SNI_GOOD_EXAMPLE, extension(0x1234, new byte[20])));
        int position = testInput.position();
        testInput.limit(1000);
        try {
            new TLSClientHelloExtractor(testInput).getResult();
            Assert.fail("Malformed client hello was accepted");
        } catch (IOException ioe) {
            // Expected
        }
        Assert.assertEquals(position, testInput.position());
        Assert.assertEquals(1000, testInput.limit());
    }


    @Test
    public void testGettersWhenMoreDataIsRequired() throws IOException {
        ByteBuffer testInput = ByteBuffer.allocate(1024);
        TLSClientHelloExtractor extractor = new TLSClientHelloExtractor(testInput);
        Assert.assertEquals(ExtractorResult.NEED_READ, extractor.getResult());
        assertTooEarly(extractor, true);
    }


    @Test
    public void testGettersWhenBufferIsTooSmall() throws IOException {
        ByteBuffer testInput = ByteBuffer.allocate(4);
        testInput.put(new byte[] { 22, 3, 1, 0 });
        TLSClientHelloExtractor extractor = new TLSClientHelloExtractor(testInput);
        Assert.assertEquals(ExtractorResult.UNDERFLOW, extractor.getResult());
        assertTooEarly(extractor, true);
    }


    @Test
    public void testNotHandshakeRecord() throws IOException {
        // An application data record
        assertNotPresent(new byte[] { 23, 3, 3, 0, 4, 1, 2, 3, 4 });
    }


    @Test
    public void testRecordVersionSsl2() throws IOException {
        byte[] record = clientHello(0x0303, SNI_GOOD_EXAMPLE);
        record[1] = 2;
        record[2] = 0;
        assertNotPresent(record);
    }


    @Test
    public void testRecordVersionSsl3() throws IOException {
        // At least TLS 1.0 is required
        byte[] record = clientHello(0x0303, SNI_GOOD_EXAMPLE);
        record[1] = 3;
        record[2] = 0;
        assertNotPresent(record);
    }


    @Test
    public void testRecordVersionTls12() throws IOException {
        byte[] record = clientHello(0x0303, SNI_GOOD_EXAMPLE);
        record[1] = 3;
        record[2] = 3;
        Assert.assertEquals("good.example", extract(record).getSNIValue());
    }


    @Test
    public void testRecordVersionLaterMajorVersion() throws IOException {
        byte[] record = clientHello(0x0303, SNI_GOOD_EXAMPLE);
        record[1] = 4;
        record[2] = 0;
        Assert.assertEquals("good.example", extract(record).getSNIValue());
    }


    @Test
    public void testNotClientHello() throws IOException {
        // Handshake type 2 is a server hello
        byte[] record = clientHello(0x0303, SNI_GOOD_EXAMPLE);
        record[5] = 2;
        assertNotPresent(record);
    }


    @Test
    public void testHttp() throws IOException {
        doTestHttp("GET / HTTP/1.1\r\n", ExtractorResult.NON_SECURE);
    }


    @Test
    public void testHttpLineFeedOnly() throws IOException {
        doTestHttp("GET / HTTP/1.1\n", ExtractorResult.NON_SECURE);
    }


    @Test
    public void testHttpAfterBlankLines() throws IOException {
        doTestHttp("\r\n\n\rPOST /index.html?a=b HTTP/1.0\r\nHost: localhost\r\n\r\n", ExtractorResult.NON_SECURE);
    }


    @Test
    public void testHttpTabsAndSpaces() throws IOException {
        doTestHttp("GET\t \t/ \t HTTP/2.0\r\n", ExtractorResult.NON_SECURE);
    }


    @Test
    public void testHttpSpacesAndTabs() throws IOException {
        doTestHttp("GET \t /\t \tHTTP/2.0\r\n", ExtractorResult.NON_SECURE);
    }


    @Test
    public void testHttpBlankLinesOnly() throws IOException {
        doTestHttp("\r\n\r\n\r\n", ExtractorResult.NOT_PRESENT);
    }


    @Test
    public void testHttpInvalidMethod() throws IOException {
        doTestHttp("G(T / HTTP/1.1\r\n", ExtractorResult.NOT_PRESENT);
    }


    @Test
    public void testHttpMethodOnly() throws IOException {
        doTestHttp("OPTIONS", ExtractorResult.NOT_PRESENT);
    }


    @Test
    public void testHttpNoTarget() throws IOException {
        doTestHttp("GET \t ", ExtractorResult.NOT_PRESENT);
    }


    @Test
    public void testHttpInvalidTarget() throws IOException {
        doTestHttp("GET /<a> HTTP/1.1\r\n", ExtractorResult.NOT_PRESENT);
    }


    @Test
    public void testHttpTargetOnly() throws IOException {
        doTestHttp("GET /index.html", ExtractorResult.NOT_PRESENT);
    }


    @Test
    public void testHttpNoProtocol() throws IOException {
        doTestHttp("GET /index.html \t ", ExtractorResult.NOT_PRESENT);
    }


    @Test
    public void testHttpInvalidProtocol() throws IOException {
        doTestHttp("GET / FTP/1.1\r\n", ExtractorResult.NOT_PRESENT);
    }


    @Test
    public void testHttpNoEndOfLine() throws IOException {
        doTestHttp("GET / HTTP/1.1", ExtractorResult.NOT_PRESENT);
    }


    @Test
    public void testHttpNonAscii() throws IOException {
        // Bytes with the top bit set are not valid anywhere in a request line
        byte[] request = "GET /a HTTP/1.1\r\n".getBytes(StandardCharsets.ISO_8859_1);
        for (int i = 0; i < request.length - 2; i++) {
            if (request[i] == ' ') {
                continue;
            }
            byte[] invalid = request.clone();
            invalid[i] = (byte) 0xC9;
            ByteBuffer testInput = ByteBuffer.allocate(1024);
            testInput.put(invalid);
            TLSClientHelloExtractor extractor = new TLSClientHelloExtractor(testInput);
            Assert.assertEquals("Position [" + i + "]", ExtractorResult.NOT_PRESENT, extractor.getResult());
        }
    }


    private void doTestHttp(String data, ExtractorResult expected) throws IOException {
        ByteBuffer testInput = ByteBuffer.allocate(1024);
        testInput.put(data.getBytes(StandardCharsets.ISO_8859_1));
        TLSClientHelloExtractor extractor = new TLSClientHelloExtractor(testInput);
        Assert.assertEquals(expected, extractor.getResult());
        if (expected == ExtractorResult.NON_SECURE) {
            assertTooEarly(extractor, true);
        }
    }


    @Test
    public void testUseTlsResponse() {
        // The response sent to a client that used HTTP where TLS is required
        String response = new String(TLSClientHelloExtractor.USE_TLS_RESPONSE, StandardCharsets.UTF_8);
        Assert.assertTrue(response, response.startsWith("HTTP/1.1 400 \r\n"));
        Assert.assertTrue(response, response.contains("\r\nConnection: close\r\n"));
        Assert.assertTrue(response,
                response.endsWith("\r\n\r\nBad Request\r\nThis combination of host and port requires TLS.\r\n"));
    }


    @Test
    public void testCipherSuites() throws IOException {
        // Includes a GREASE value (RFC 8701)
        byte[] cipherSuites = new byte[] { 0x13, 0x01, 0x0A, 0x0A, (byte) 0xC0, 0x2F };
        TLSClientHelloExtractor extractor =
                extract(clientHelloWithCipherSuites(0x0303, cipherSuites, SNI_GOOD_EXAMPLE));

        Assert.assertEquals(
                Arrays.asList(Cipher.TLS_AES_128_GCM_SHA256, Cipher.TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256),
                extractor.getClientRequestedCiphers());
        Assert.assertEquals(Arrays.asList("TLS_AES_128_GCM_SHA256", "Unknown(0x0a0a)",
                "TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256"), extractor.getClientRequestedCipherNames());
    }


    @Test
    public void testEmptyExtensions() throws IOException {
        TLSClientHelloExtractor extractor = extract(clientHello(0x0303));

        Assert.assertNull(extractor.getSNIValue());
        Assert.assertEquals(Collections.singletonList("TLSv1.2"), extractor.getClientRequestedProtocols());
        Assert.assertTrue(extractor.getClientRequestedApplicationProtocols().isEmpty());
        Assert.assertTrue(extractor.getClientSupportedGroups().isEmpty());
        Assert.assertTrue(extractor.getClientSignatureSchemes().isEmpty());
    }


    @Test
    public void testLegacyVersion() throws IOException {
        // Without the supported versions extension, the version is the requested protocol
        doTestLegacyVersion(0x0300, "SSLv3");
        doTestLegacyVersion(0x0301, "TLSv1.0");
        doTestLegacyVersion(0x0302, "TLSv1.1");
        doTestLegacyVersion(0x0303, "TLSv1.2");
        doTestLegacyVersion(0x0304, "TLSv1.3");
        doTestLegacyVersion(0x0305, "Unknown(0x0305)");
        doTestLegacyVersion(0xFEFD, "Unknown(0xfefd)");
    }


    private void doTestLegacyVersion(int version, String expected) throws IOException {
        TLSClientHelloExtractor extractor = extract(clientHello(version, SNI_GOOD_EXAMPLE));
        Assert.assertEquals(Collections.singletonList(expected), extractor.getClientRequestedProtocols());
    }


    @Test
    public void testSupportedVersions() throws IOException {
        // In the client's order of preference, including a GREASE value. The legacy version is not included.
        byte[] versions = extension(43, new byte[] { 6, 3, 4, 0x7A, 0x7A, 3, 3 });
        TLSClientHelloExtractor extractor = extract(clientHello(0x0301, versions));
        Assert.assertEquals(Arrays.asList("TLSv1.3", "Unknown(0x7a7a)", "TLSv1.2"),
                extractor.getClientRequestedProtocols());
    }


    @Test(expected = IOException.class)
    public void testSupportedVersionsLongerThanExtension() throws IOException {
        extract(clientHello(0x0303, extension(43, new byte[] { 4, 3, 4 })));
    }


    @Test
    public void testAlpn() throws IOException {
        byte[] names = concat(new byte[] { 2, 'h', '2' },
                concat(new byte[] { 8 }, "http/1.1".getBytes(StandardCharsets.US_ASCII)));
        TLSClientHelloExtractor extractor = extract(clientHello(0x0303, extension(16, vector16(names))));
        Assert.assertEquals(Arrays.asList("h2", "http/1.1"), extractor.getClientRequestedApplicationProtocols());
    }


    @Test
    public void testAlpnLongestName() throws IOException {
        byte[] name = new byte[255];
        Arrays.fill(name, (byte) 'a');
        byte[] names = concat(new byte[] { (byte) 255 }, name);
        TLSClientHelloExtractor extractor = extract(clientHello(0x0303, extension(16, vector16(names))));
        Assert.assertEquals(Collections.singletonList(new String(name, StandardCharsets.US_ASCII)),
                extractor.getClientRequestedApplicationProtocols());
    }


    @Test(expected = IOException.class)
    public void testAlpnNameLongerThanList() throws IOException {
        extract(clientHello(0x0303, extension(16, vector16(new byte[] { 3, 'h', '2' }))));
    }


    @Test(expected = IOException.class)
    public void testAlpnNameLongerThanListWithExtensionAfter() throws IOException {
        // The name must not be read from the extension that follows
        extract(clientHello(0x0303, extension(16, vector16(new byte[] { 9, 'h', '2' })), SNI_GOOD_EXAMPLE));
    }


    @Test(expected = IOException.class)
    public void testAlpnListShorterThanExtension() throws IOException {
        byte[] data = concat(vector16(new byte[] { 2, 'h', '2' }), new byte[] { 2, 'h', '3' });
        extract(clientHello(0x0303, extension(16, data)));
    }


    @Test
    public void testSupportedGroups() throws IOException {
        // In the client's order of preference. Groups that are not known, here a GREASE value, are ignored.
        byte[] groups = extension(10, vector16(new byte[] { 0, 0x1D, 0x0A, 0x0A, 0, 0x17 }));
        TLSClientHelloExtractor extractor = extract(clientHello(0x0303, groups));
        Assert.assertEquals(Arrays.asList(Group.x25519, Group.secp256r1), extractor.getClientSupportedGroups());
    }


    @Test
    public void testSignatureSchemes() throws IOException {
        // In the client's order of preference. Schemes that are not known, here a GREASE value, are ignored.
        byte[] schemes = extension(13, vector16(new byte[] { 8, 4, 0x0A, 0x0A, 4, 3 }));
        TLSClientHelloExtractor extractor = extract(clientHello(0x0303, schemes));
        Assert.assertEquals(Arrays.asList(SignatureScheme.rsa_pss_rsae_sha256, SignatureScheme.ecdsa_secp256r1_sha256),
                extractor.getClientSignatureSchemes());
    }


    @Test
    public void testSniLowerCase() throws IOException {
        Assert.assertEquals("good.example", extractSni(extension(0, vector16(serverName(0, "GOOD.Example")))));
    }


    @Test
    public void testSniTrailingPeriod() {
        try {
            extractSni(extension(0, vector16(serverName(0, "Good.Example."))));
            Assert.fail("Host name with a trailing period was accepted");
        } catch (IOException ioe) {
            Assert.assertEquals(sm.getString("sniExtractor.clientHelloInvalid"), ioe.getMessage());
            Assert.assertEquals(sm.getString("sniExtractor.host.invalid.trailingPeriod", "good.example."),
                    ioe.getCause().getMessage());
        }
    }


    @Test
    public void testNonAsciiNames() throws IOException {
        // The names are read as UTF-8. This name ends with U+00E9, which is two bytes.
        byte[] name = new byte[] { 'c', 'a', 'f', (byte) 0xC3, (byte) 0xA9 };
        byte[] sni = extension(0, vector16(concat(new byte[] { 0 }, vector16(name))));
        byte[] alpn = extension(16, vector16(concat(new byte[] { 5 }, name)));
        TLSClientHelloExtractor extractor = extract(clientHello(0x0303, sni, alpn));

        String expected = "caf" + (char) 0xE9;
        Assert.assertEquals(expected, extractor.getSNIValue());
        Assert.assertEquals(Collections.singletonList(expected), extractor.getClientRequestedApplicationProtocols());
    }


    @Test(expected = IOException.class)
    public void testSessionIdLongerThanData() throws IOException {
        byte[] body = concat(new byte[] { 3, 3 }, new byte[32], new byte[] { 32, 1, 2, 3 });
        ByteBuffer testInput = ByteBuffer.allocate(1024);
        testInput.put(record(handshake(body)));
        @SuppressWarnings("unused")
        TLSClientHelloExtractor unused = new TLSClientHelloExtractor(testInput);
    }


    @Test(expected = IOException.class)
    public void testCipherSuitesLongerThanData() throws IOException {
        byte[] body = concat(new byte[] { 3, 3 }, new byte[32], new byte[] { 0 }, new byte[] { 0, 8, 0x13, 0x01 });
        ByteBuffer testInput = ByteBuffer.allocate(1024);
        testInput.put(record(handshake(body)));
        @SuppressWarnings("unused")
        TLSClientHelloExtractor unused = new TLSClientHelloExtractor(testInput);
    }


    @Test(expected = IOException.class)
    public void testCompressionMethodsLongerThanData() throws IOException {
        byte[] body = concat(new byte[] { 3, 3 }, new byte[32], new byte[] { 0 }, vector16(new byte[] { 0x13, 0x01 }),
                new byte[] { 4, 0 });
        ByteBuffer testInput = ByteBuffer.allocate(1024);
        testInput.put(record(handshake(body)));
        @SuppressWarnings("unused")
        TLSClientHelloExtractor unused = new TLSClientHelloExtractor(testInput);
    }


    @Test
    public void testSingleByteLengthsOf128OrMore() throws IOException {
        // The parser skips the session ID and the compression methods. It does not check that they are valid.
        byte[] sessionId = new byte[201];
        sessionId[0] = (byte) 200;
        byte[] compressionMethods = new byte[201];
        compressionMethods[0] = (byte) 200;
        // 64 versions use 128 bytes
        byte[] versions = new byte[129];
        versions[0] = (byte) 128;
        for (int i = 1; i < versions.length; i += 2) {
            versions[i] = 3;
            versions[i + 1] = 4;
        }
        TLSClientHelloExtractor extractor = extract(record(handshake(new byte[] { 3, 3 }, new byte[32], sessionId,
                vector16(new byte[] { 0x13, 0x01 }), compressionMethods,
                vector16(concat(SNI_GOOD_EXAMPLE, extension(43, versions))))));

        Assert.assertEquals("good.example", extractor.getSNIValue());
        Assert.assertEquals(Collections.nCopies(64, Constants.SSL_PROTO_TLSv1_3),
                extractor.getClientRequestedProtocols());
    }


    @Test
    public void testTrace() throws IOException {
        String loggerName = TLSClientHelloExtractor.class.getName();
        // Hold a reference so the level is not lost when the logger is garbage collected
        Logger logger = Logger.getLogger(loggerName);
        Level level = logger.getLevel();
        logger.setLevel(Level.ALL);
        try {
            TesterLogValidationFilter filter = TesterLogValidationFilter.add(Level.FINER,
                    "TLS Client Hello: [TLS_AES_128_GCM_SHA256] Names [TLS_AES_128_GCM_SHA256] Protocols [h2] " +
                            "sniValue good.example clientRequestedProtocols [TLSv1.3] clientSupportedGroups [x25519] " +
                            "clientSignatureSchemes [ecdsa_secp256r1_sha256]",
                    null, loggerName);
            extract(clientHello(0x0303, SNI_GOOD_EXAMPLE, extension(16, vector16(new byte[] { 2, 'h', '2' })),
                    extension(43, new byte[] { 2, 3, 4 }), extension(13, vector16(new byte[] { 4, 3 })),
                    extension(10, vector16(new byte[] { 0, 0x1D }))));
            Assert.assertEquals(1, filter.getMessageCount());
        } finally {
            logger.setFilter(null);
            logger.setLevel(level);
        }
    }


    private static final StringManager sm = StringManager.getManager(TLSClientHelloExtractor.class);

    private static final byte[] SNI_GOOD_EXAMPLE = extension(0, vector16(serverName(0, "good.example")));


    /*
     * The getters that depend on the content of the client hello must not be used unless the client hello was read.
     * The SNI host name additionally requires that the extensions were read.
     */
    private static void assertTooEarly(TLSClientHelloExtractor extractor, boolean all) {
        List<Function<TLSClientHelloExtractor,Object>> getters = new ArrayList<>();
        getters.add(TLSClientHelloExtractor::getSNIValue);
        if (all) {
            getters.add(TLSClientHelloExtractor::getClientRequestedCiphers);
            getters.add(TLSClientHelloExtractor::getClientRequestedCipherNames);
            getters.add(TLSClientHelloExtractor::getClientRequestedApplicationProtocols);
            getters.add(TLSClientHelloExtractor::getClientRequestedProtocols);
            getters.add(TLSClientHelloExtractor::getClientSupportedGroups);
            getters.add(TLSClientHelloExtractor::getClientSignatureSchemes);
        }
        for (int i = 0; i < getters.size(); i++) {
            try {
                getters.get(i).apply(extractor);
                Assert.fail("Getter [" + i + "] did not throw an exception");
            } catch (IllegalStateException ise) {
                Assert.assertEquals(sm.getString("sniExtractor.tooEarly"), ise.getMessage());
            }
        }
    }


    /*
     * Data that is not a client hello is passed to the TLS implementation unchanged. Nothing was extracted from it.
     */
    private static void assertNotPresent(byte[] data) throws IOException {
        ByteBuffer testInput = ByteBuffer.allocate(1024);
        testInput.put(data);
        TLSClientHelloExtractor extractor = new TLSClientHelloExtractor(testInput);

        Assert.assertEquals(ExtractorResult.NOT_PRESENT, extractor.getResult());
        assertTooEarly(extractor, false);
        Assert.assertTrue(extractor.getClientRequestedCiphers().isEmpty());
        Assert.assertTrue(extractor.getClientRequestedCipherNames().isEmpty());
        Assert.assertTrue(extractor.getClientRequestedApplicationProtocols().isEmpty());
        Assert.assertTrue(extractor.getClientRequestedProtocols().isEmpty());
        Assert.assertTrue(extractor.getClientSupportedGroups().isEmpty());
        Assert.assertTrue(extractor.getClientSignatureSchemes().isEmpty());
    }


    private static TLSClientHelloExtractor extract(byte[] record) throws IOException {
        ByteBuffer testInput = ByteBuffer.allocate(1024);
        testInput.put(record);
        TLSClientHelloExtractor extractor = new TLSClientHelloExtractor(testInput);
        Assert.assertEquals(ExtractorResult.COMPLETE, extractor.getResult());
        return extractor;
    }


    private static byte[] clientHello(int legacyVersion, byte[]... extensions) {
        return clientHelloWithCipherSuites(legacyVersion, new byte[] { 0x13, 0x01 }, extensions);
    }


    private static byte[] clientHelloWithCipherSuites(int legacyVersion, byte[] cipherSuites, byte[]... extensions) {
        return record(handshake(new byte[] { (byte) (legacyVersion >> 8), (byte) legacyVersion }, new byte[32],
                new byte[] { 0 }, vector16(cipherSuites), new byte[] { 1, 0 }, vector16(concat(extensions))));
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
