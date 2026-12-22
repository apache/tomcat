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
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;
import org.apache.tomcat.util.buf.HexUtils;
import org.apache.tomcat.util.http.parser.HttpParser;
import org.apache.tomcat.util.net.openssl.ciphers.Cipher;
import org.apache.tomcat.util.net.openssl.ciphers.Group;
import org.apache.tomcat.util.net.openssl.ciphers.SignatureScheme;
import org.apache.tomcat.util.res.StringManager;

/**
 * This class extracts the SNI host name, ALPN protocols, supported versions, supported groups and signature schemes
 * from a TLS client-hello message. The client-hello message may be split across more than one TLS record.
 */
public class TLSClientHelloExtractor {

    private static final Log log = LogFactory.getLog(TLSClientHelloExtractor.class);
    private static final StringManager sm = StringManager.getManager(TLSClientHelloExtractor.class);

    private final ExtractorResult result;
    private final List<Cipher> clientRequestedCiphers;
    private final List<String> clientRequestedCipherNames;
    private final String sniValue;
    private final List<String> clientRequestedApplicationProtocols;
    private final List<String> clientRequestedProtocols;
    private final List<Group> clientSupportedGroups;
    private final List<SignatureScheme> clientSignatureSchemes;

    private static final int TLS_RECORD_HEADER_LEN = 5;
    private static final int TLS_RECORD_TYPE_HANDSHAKE = 22;

    // Message type followed by the size of the message
    private static final int TLS_HANDSHAKE_HEADER_LEN = 4;
    private static final int TLS_HANDSHAKE_SIZE_LEN = 3;

    private static final int TLS_EXTENSION_SERVER_NAME = 0;
    private static final int TLS_EXTENSION_SUPPORTED_GROUPS = 10;
    // Note: Signature algorithms is the name of the extension
    // Starting with TLS 1.3, this contains signature schemes
    // For TLS before 1.3, this contains signature algorithms
    private static final int TLS_EXTENSION_SIGNATURE_ALGORITHMS = 13;
    private static final int TLS_EXTENSION_ALPN = 16;
    private static final int TLS_EXTENSION_SUPPORTED_VERSION = 43;

    private static final int SNI_NAME_TYPE_HOST_NAME = 0;

    /**
     * HTTP response sent to clients that connect without TLS when TLS is required.
     */
    public static byte[] USE_TLS_RESPONSE =
            ("HTTP/1.1 400 \r\n" + "Content-Type: text/plain;charset=UTF-8\r\n" + "Connection: close\r\n" + "\r\n" +
                    "Bad Request\r\n" + "This combination of host and port requires TLS.\r\n")
                    .getBytes(StandardCharsets.UTF_8);


    /**
     * Creates the instance of the parser and processes the provided buffer. The buffer position and limit will be
     * modified during the execution of this method, but they will be returned to the original values before the method
     * exits.
     *
     * @param netInBuffer The buffer containing the TLS data to process
     *
     * @throws IOException If the client hello message is malformed
     */
    public TLSClientHelloExtractor(ByteBuffer netInBuffer) throws IOException {
        // Buffer is in write mode at this point. Record the current position so
        // the buffer state can be restored at the end of this method.
        int pos = netInBuffer.position();
        int limit = netInBuffer.limit();
        ExtractorResult result = ExtractorResult.NOT_PRESENT;
        List<Cipher> clientRequestedCiphers = new ArrayList<>();
        List<String> clientRequestedCipherNames = new ArrayList<>();
        List<String> clientRequestedApplicationProtocols = new ArrayList<>();
        List<String> clientRequestedProtocols = new ArrayList<>();
        List<Group> clientSupportedGroups = new ArrayList<>();
        List<SignatureScheme> clientSignatureSchemes = new ArrayList<>();
        String sniValue = null;
        try {
            // Switch to read mode.
            netInBuffer.flip();

            // A complete TLS record header is required before we can figure out
            // how many bytes there are in the record.
            if (!isAvailable(netInBuffer, TLS_RECORD_HEADER_LEN)) {
                result = handleIncompleteRead(netInBuffer);
                return;
            }

            if (!isTLSHandshake(netInBuffer)) {
                // Is the client trying to use clear text HTTP?
                if (isHttp(netInBuffer)) {
                    result = ExtractorResult.NON_SECURE;
                }
                return;
            }

            // Next two bytes (unsigned) are the size of the record. We need all of it.
            int recordSize = netInBuffer.getChar();
            if (!isAvailable(netInBuffer, recordSize)) {
                result = handleIncompleteRead(netInBuffer);
                return;
            }
            // The buffer may contain further records. They must not be read as part of this one.
            netInBuffer.limit(netInBuffer.position() + recordSize);

            if (!isClientHello(netInBuffer)) {
                return;
            }

            // Next three bytes (unsigned) are the size of the client hello. We need all of it.
            ByteBuffer clientHello = netInBuffer;
            int clientHelloSize = readClientHelloSize(clientHello);
            if (clientHelloSize < 0 || !isAvailable(clientHello, clientHelloSize)) {
                // The client hello continues in the next record. Start again with all of the data received.
                netInBuffer.limit(pos);
                netInBuffer.position(0);
                ExtractorResult splitResult = findSplitClientHello(netInBuffer);
                if (splitResult != ExtractorResult.COMPLETE) {
                    result = splitResult;
                    return;
                }
                clientHello = joinSplitClientHello(netInBuffer);
                clientHelloSize = readClientHelloSize(clientHello);
            }
            // There may be further messages after the client hello. They must not be read as part of the client hello.
            int clientHelloEnd = clientHello.position() + clientHelloSize;
            clientHello.limit(clientHelloEnd);

            // Protocol Version
            String legacyVersion = readProtocol(clientHello);
            // Random
            skipBytes(clientHello, 32);
            // Session ID (single byte for length)
            skipBytes(clientHello, (clientHello.get() & 0xFF));

            // Cipher Suites
            // (2 bytes for length, each cipher ID is 2 bytes)
            int cipherCount = clientHello.getChar() / 2;
            for (int i = 0; i < cipherCount; i++) {
                char cipherId = clientHello.getChar();
                Cipher c = Cipher.valueOf(cipherId);
                // Some clients transmit grease values (see RFC 8701)
                if (c == null) {
                    clientRequestedCipherNames.add("Unknown(0x" + HexUtils.toHexString(cipherId) + ")");
                } else {
                    clientRequestedCiphers.add(c);
                    clientRequestedCipherNames.add(c.name());
                }
            }

            // Compression methods (single byte for length)
            skipBytes(clientHello, (clientHello.get() & 0xFF));

            if (!clientHello.hasRemaining()) {
                // No more data means no extensions present
                clientRequestedProtocols.add(legacyVersion);
                return;
            }

            // Extension length
            int extensionsLength = clientHello.getChar();
            int extensionsEnd = clientHello.position() + extensionsLength;
            if (extensionsEnd > clientHelloEnd) {
                throw new IllegalArgumentException(sm.getString("sniExtractor.extensions.invalidLength"));
            }
            // An extension of each type may only be present once
            Set<Character> extensionTypes = new HashSet<>();
            // Read all the extensions as they may arrive in any order
            while (clientHello.position() < extensionsEnd) {
                // Extension type is two byte
                char extensionType = clientHello.getChar();
                if (!extensionTypes.add(Character.valueOf(extensionType))) {
                    throw new IllegalArgumentException(
                            sm.getString("sniExtractor.extension.duplicate", Integer.toString(extensionType)));
                }
                // Extension size is another two bytes
                int extensionDataSize = clientHello.getChar();
                int extensionEnd = clientHello.position() + extensionDataSize;
                if (extensionEnd > extensionsEnd) {
                    throw new IllegalArgumentException(
                            sm.getString("sniExtractor.extension.invalidLength", Integer.toString(extensionType)));
                }
                /*
                 * Restrict reading to the data of the extension so that an extension that is longer than its declared
                 * size is detected rather than being allowed to read the start of the next extension.
                 */
                int readLimit = clientHello.limit();
                clientHello.limit(extensionEnd);
                try {
                    switch (extensionType) {
                        case TLS_EXTENSION_SERVER_NAME: {
                            sniValue = readSniExtension(clientHello);
                            break;
                        }
                        case TLS_EXTENSION_SUPPORTED_GROUPS:
                            readSupportedGroups(clientHello, clientSupportedGroups);
                            break;
                        case TLS_EXTENSION_SIGNATURE_ALGORITHMS:
                            readSignatureSchemes(clientHello, clientSignatureSchemes);
                            break;
                        case TLS_EXTENSION_ALPN:
                            readAlpnExtension(clientHello, clientRequestedApplicationProtocols);
                            break;
                        case TLS_EXTENSION_SUPPORTED_VERSION:
                            readSupportedVersions(clientHello, clientRequestedProtocols);
                            break;
                        default: {
                            skipBytes(clientHello, extensionDataSize);
                        }
                    }
                } finally {
                    clientHello.limit(readLimit);
                }
                // An extension that is shorter than its declared size is also malformed
                if (clientHello.position() != extensionEnd) {
                    throw new IllegalArgumentException(
                            sm.getString("sniExtractor.extension.invalidLength", Integer.toString(extensionType)));
                }
            }
            if (clientRequestedProtocols.isEmpty()) {
                clientRequestedProtocols.add(legacyVersion);
            }
            result = ExtractorResult.COMPLETE;
        } catch (BufferUnderflowException | IllegalArgumentException e) {
            throw new IOException(sm.getString("sniExtractor.clientHelloInvalid"), e);
        } finally {
            this.result = result;
            this.clientRequestedCiphers = clientRequestedCiphers;
            this.clientRequestedCipherNames = clientRequestedCipherNames;
            this.clientRequestedApplicationProtocols = clientRequestedApplicationProtocols;
            this.sniValue = sniValue;
            this.clientRequestedProtocols = clientRequestedProtocols;
            this.clientSupportedGroups = clientSupportedGroups;
            this.clientSignatureSchemes = clientSignatureSchemes;
            if (log.isTraceEnabled()) {
                log.trace("TLS Client Hello: " + clientRequestedCiphers + " Names " + clientRequestedCipherNames +
                        " Protocols " + clientRequestedApplicationProtocols + " sniValue " + sniValue +
                        " clientRequestedProtocols " + clientRequestedProtocols + " clientSupportedGroups " + clientSupportedGroups +
                        " clientSignatureSchemes " + clientSignatureSchemes);
            }
            // Whatever happens, return the buffer to its original state
            netInBuffer.limit(limit);
            netInBuffer.position(pos);
        }
    }


    /**
     * Returns the result of the TLS ClientHello extraction.
     *
     * @return the extraction result
     */
    public ExtractorResult getResult() {
        return result;
    }


    /**
     * Returns the SNI value provided by the client.
     *
     * @return The SNI value provided by the client converted to lower case if not already lower case
     */
    public String getSNIValue() {
        if (result == ExtractorResult.COMPLETE) {
            return sniValue;
        } else {
            throw new IllegalStateException(sm.getString("sniExtractor.tooEarly"));
        }
    }


    /**
     * Returns the list of cipher suites requested by the client.
     *
     * @return the list of requested cipher suites
     */
    public List<Cipher> getClientRequestedCiphers() {
        if (result == ExtractorResult.COMPLETE || result == ExtractorResult.NOT_PRESENT) {
            return clientRequestedCiphers;
        } else {
            throw new IllegalStateException(sm.getString("sniExtractor.tooEarly"));
        }
    }


    /**
     * Returns the names of cipher suites requested by the client.
     *
     * @return the list of cipher suite names
     */
    public List<String> getClientRequestedCipherNames() {
        if (result == ExtractorResult.COMPLETE || result == ExtractorResult.NOT_PRESENT) {
            return clientRequestedCipherNames;
        } else {
            throw new IllegalStateException(sm.getString("sniExtractor.tooEarly"));
        }
    }


    /**
     * Returns the application-level protocols requested by the client.
     *
     * @return the list of requested application protocols
     */
    public List<String> getClientRequestedApplicationProtocols() {
        if (result == ExtractorResult.COMPLETE || result == ExtractorResult.NOT_PRESENT) {
            return clientRequestedApplicationProtocols;
        } else {
            throw new IllegalStateException(sm.getString("sniExtractor.tooEarly"));
        }
    }


    /**
     * Returns the transport protocols requested by the client.
     *
     * @return the list of requested protocols
     */
    public List<String> getClientRequestedProtocols() {
        if (result == ExtractorResult.COMPLETE || result == ExtractorResult.NOT_PRESENT) {
            return clientRequestedProtocols;
        } else {
            throw new IllegalStateException(sm.getString("sniExtractor.tooEarly"));
        }
    }


    /**
     * Returns the key exchange groups supported by the client.
     *
     * @return the list of supported groups
     */
    public List<Group> getClientSupportedGroups() {
        if (result == ExtractorResult.COMPLETE || result == ExtractorResult.NOT_PRESENT) {
            return clientSupportedGroups;
        } else {
            throw new IllegalStateException(sm.getString("sniExtractor.tooEarly"));
        }
    }


    /**
     * Returns the signature schemes requested by the client.
     *
     * @return the list of signature schemes
     */
    public List<SignatureScheme> getClientSignatureSchemes() {
        if (result == ExtractorResult.COMPLETE || result == ExtractorResult.NOT_PRESENT) {
            return clientSignatureSchemes;
        } else {
            throw new IllegalStateException(sm.getString("sniExtractor.tooEarly"));
        }
    }


    private static ExtractorResult handleIncompleteRead(ByteBuffer bb) {
        if (bb.limit() == bb.capacity()) {
            // Buffer not big enough
            return ExtractorResult.UNDERFLOW;
        } else {
            // Need to read more data into buffer
            return ExtractorResult.NEED_READ;
        }
    }


    private static boolean isAvailable(ByteBuffer bb, int size) {
        if (bb.remaining() < size) {
            bb.position(bb.limit());
            return false;
        }
        return true;
    }


    private static boolean isTLSHandshake(ByteBuffer bb) {
        // For a TLS client hello the first byte must be 22 - handshake
        if (bb.get() != TLS_RECORD_TYPE_HANDSHAKE) {
            return false;
        }
        // Next two bytes are major/minor version. We need at least 3.1.
        byte b2 = bb.get();
        byte b3 = bb.get();
        return b2 >= 3 && (b2 != 3 || b3 != 0);
    }


    private static boolean isHttp(ByteBuffer bb) {
        // Based on code in Http11InputBuffer
        // Note: The actual request is not important. This code only checks that
        // the buffer contains a correctly formatted HTTP request line.
        // The method, target and protocol are not validated.
        byte chr;
        bb.position(0);

        // Skip blank lines
        do {
            if (!bb.hasRemaining()) {
                return false;
            }
            chr = bb.get();
        } while (chr == '\r' || chr == '\n');

        // Read the method
        do {
            if (!HttpParser.isToken(chr) || !bb.hasRemaining()) {
                return false;
            }
            chr = bb.get();
        } while (chr != ' ' && chr != '\t');

        // Whitespace between method and target
        while (chr == ' ' || chr == '\t') {
            if (!bb.hasRemaining()) {
                return false;
            }
            chr = bb.get();
        }

        // Read the target
        while (chr != ' ' && chr != '\t') {
            if (HttpParser.isNotRequestTarget(chr) || !bb.hasRemaining()) {
                return false;
            }
            chr = bb.get();
        }

        // Whitespace between target and protocol
        while (chr == ' ' || chr == '\t') {
            if (!bb.hasRemaining()) {
                return false;
            }
            chr = bb.get();
        }

        // Read protocol
        do {
            if (!HttpParser.isHttpProtocol(chr) || !bb.hasRemaining()) {
                return false;
            }
            chr = bb.get();

        } while (chr != '\r' && chr != '\n');

        return true;
    }


    private static boolean isClientHello(ByteBuffer bb) {
        // Client hello is handshake type 1
        return bb.get() == 1;
    }


    private static int readClientHelloSize(ByteBuffer bb) {
        if (!isAvailable(bb, TLS_HANDSHAKE_SIZE_LEN)) {
            // The record ends before the end of the size
            return -1;
        }
        // Three bytes (unsigned) are the size of the client hello
        return ((bb.get() & 0xFF) << 16) + ((bb.get() & 0xFF) << 8) + (bb.get() & 0xFF);
    }


    /*
     * Looks for the end of a client hello that is split across more than one record. The buffer must be positioned at
     * the start of the first record. If the client hello is complete, the position of the buffer will be the end of the
     * record that contains the end of the client hello.
     *
     * This only reads the record headers and the size of the client hello so that nothing is copied each time that more
     * data is received.
     */
    private static ExtractorResult findSplitClientHello(ByteBuffer bb) {
        // The type and the size of the client hello
        int messageHeader = 0;
        int messageHeaderRead = 0;
        // The rest of the client hello, along with anything that follows it in the last record
        int messageDataSize = 0;

        while (messageHeaderRead < TLS_HANDSHAKE_HEADER_LEN || messageDataSize < (messageHeader & 0xFFFFFF)) {
            if (!isAvailable(bb, TLS_RECORD_HEADER_LEN)) {
                return handleIncompleteRead(bb);
            }
            int recordType = bb.get() & 0xFF;
            if (recordType != TLS_RECORD_TYPE_HANDSHAKE) {
                /*
                 * Not permitted. Treat this as not present and leave it to the TLS implementation, which will process
                 * the same data, to reject it.
                 */
                if (log.isDebugEnabled()) {
                    log.debug(sm.getString("sniExtractor.clientHelloInterrupted", Integer.toString(recordType)));
                }
                return ExtractorResult.NOT_PRESENT;
            }
            // Record version
            skipBytes(bb, 2);
            int recordSize = bb.getChar();
            if (!isAvailable(bb, recordSize)) {
                return handleIncompleteRead(bb);
            }
            int recordEnd = bb.position() + recordSize;
            while (messageHeaderRead < TLS_HANDSHAKE_HEADER_LEN && bb.position() < recordEnd) {
                messageHeader = (messageHeader << 8) + (bb.get() & 0xFF);
                messageHeaderRead++;
            }
            messageDataSize += recordEnd - bb.position();
            bb.position(recordEnd);
        }
        return ExtractorResult.COMPLETE;
    }


    /*
     * Copies the content of the records before the current position to a new buffer. The new buffer will be positioned
     * at the size of the client hello, which follows the message type.
     */
    private static ByteBuffer joinSplitClientHello(ByteBuffer bb) {
        ByteBuffer result = ByteBuffer.allocate(bb.position());
        bb.flip();
        int end = bb.limit();
        while (bb.position() < end) {
            // Record type and version
            skipBytes(bb, 3);
            int recordSize = bb.getChar();
            bb.limit(bb.position() + recordSize);
            result.put(bb);
            bb.limit(end);
        }
        result.flip();
        // Message type
        skipBytes(result, 1);
        return result;
    }


    private static void skipBytes(ByteBuffer bb, int size) {
        bb.position(bb.position() + size);
    }


    private static String readProtocol(ByteBuffer bb) {
        char protocol = bb.getChar();
        switch (protocol) {
            case 0x0300: {
                return Constants.SSL_PROTO_SSLv3;
            }
            case 0x0301: {
                return Constants.SSL_PROTO_TLSv1_0;
            }
            case 0x0302: {
                return Constants.SSL_PROTO_TLSv1_1;
            }
            case 0x0303: {
                return Constants.SSL_PROTO_TLSv1_2;
            }
            case 0x0304: {
                return Constants.SSL_PROTO_TLSv1_3;
            }
            default:
                return "Unknown(0x" + HexUtils.toHexString(protocol) + ")";
        }
    }


    /*
     * Returns the host name or null if the list of server names does not include one. RFC 6066 requires that there is
     * at most one name of each type and host_name (type 0) is the only type defined so names of other types are
     * skipped.
     */
    private static String readSniExtension(ByteBuffer bb) {
        // First 2 bytes are size of the server name list
        int listEnd = bb.getChar();
        if (listEnd == 0) {
            throw new IllegalArgumentException(sm.getString("sniExtractor.sni.emptyList"));
        }
        listEnd += bb.position();
        if (listEnd > bb.limit()) {
            throw new IllegalArgumentException(sm.getString("sniExtractor.sni.invalidLength"));
        }
        String result = null;
        while (bb.position() < listEnd) {
            // Each entry is a name type (one byte for the type, 0 for host name) and a length and name
            int nameType = bb.get() & 0xFF;
            int nameSize = bb.getChar();
            if (bb.position() + nameSize > listEnd) {
                throw new IllegalArgumentException(sm.getString("sniExtractor.sni.invalidLength"));
            }
            if (nameType != SNI_NAME_TYPE_HOST_NAME) {
                skipBytes(bb, nameSize);
                continue;
            }
            if (result != null) {
                throw new IllegalArgumentException(sm.getString("sniExtractor.sni.duplicateHostName"));
            }
            byte[] serverNameBytes = new byte[nameSize];
            bb.get(serverNameBytes);
            result = new String(serverNameBytes, StandardCharsets.UTF_8).toLowerCase(Locale.ENGLISH);
            if (result.endsWith(".")) {
                throw new IllegalArgumentException(sm.getString("sniExtractor.host.invalid.trailingPeriod", result));
            }
        }
        return result;
    }


    private static void readAlpnExtension(ByteBuffer bb, List<String> protocolNames) {
        // First 2 bytes are size of the protocol list
        char toRead = bb.getChar();
        byte[] inputBuffer = new byte[255];
        while (toRead > 0) {
            // Each list entry has one byte for length followed by a string of
            // that length
            int len = bb.get() & 0xFF;
            bb.get(inputBuffer, 0, len);
            protocolNames.add(new String(inputBuffer, 0, len, StandardCharsets.UTF_8));
            toRead--;
            toRead -= (char) len;
        }
    }


    private static void readSupportedVersions(ByteBuffer bb, List<String> protocolNames) {
        // First byte is the size of the list in bytes
        int count = (bb.get() & 0xFF) / 2;
        // Then the list of protocols
        for (int i = 0; i < count; i++) {
            protocolNames.add(readProtocol(bb));
        }
    }


    private static void readSupportedGroups(ByteBuffer bb, List<Group> groups) {
        // First 2 bytes are size of the group list
        int toRead = bb.getChar() / 2;
        // Then the list of groups
        for (int i = 0; i < toRead; i++) {
            char id = bb.getChar();
            Group group = Group.valueOf(id);
            if (group != null) {
                groups.add(group);
            }
        }
    }


    private static void readSignatureSchemes(ByteBuffer bb, List<SignatureScheme> signatureSchemes) {
        // First 2 bytes are size of the signature algorithm list
        int toRead = bb.getChar() / 2;
        // Then the list of schemes
        for (int i = 0; i < toRead; i++) {
            char id = bb.getChar();
            SignatureScheme signatureScheme = SignatureScheme.valueOf(id);
            if (signatureScheme != null) {
                signatureSchemes.add(signatureScheme);
            }
        }
    }


    /**
     * Possible results of TLS ClientHello extraction.
     */
    public enum ExtractorResult {
        /**
         * Extraction completed successfully.
         */
        COMPLETE,
        /**
         * The requested information is not present in the ClientHello.
         */
        NOT_PRESENT,
        /**
         * Not enough data available for extraction.
         */
        UNDERFLOW,
        /**
         * More data needs to be read.
         */
        NEED_READ,
        /**
         * The connection is not using TLS.
         */
        NON_SECURE
    }
}
