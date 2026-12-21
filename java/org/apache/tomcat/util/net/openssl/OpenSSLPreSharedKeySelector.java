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
package org.apache.tomcat.util.net.openssl;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;
import org.apache.tomcat.jni.PreSharedKeySelector;
import org.apache.tomcat.util.net.SSLHostConfigPreSharedKey;
import org.apache.tomcat.util.res.StringManager;

/**
 * Callback implementation that Tomcat uses to select a pre-shared key for a given connection based on the identity
 * provided by the client.
 */
public class OpenSSLPreSharedKeySelector implements PreSharedKeySelector {

    private static final Log log = LogFactory.getLog(OpenSSLPreSharedKeySelector.class);
    private static final StringManager sm = StringManager.getManager(OpenSSLPreSharedKeySelector.class);

    private final Map<String,SSLHostConfigPreSharedKey> identityToKeyMap = new HashMap<>();

    /**
     * Creates a selector for the given set of pre-shared keys.
     *
     * @param psks The pre-shared keys to select from
     * @throws IllegalArgumentException if a pre-shared key is missing its identity or key, or if
     *             multiple pre-shared keys share the same identity
     */
    public OpenSSLPreSharedKeySelector(Set<SSLHostConfigPreSharedKey> psks) {
        this(psks, false);
    }


    private OpenSSLPreSharedKeySelector(Set<SSLHostConfigPreSharedKey> psks, boolean detached) {
        for (SSLHostConfigPreSharedKey psk : psks) {
            if (psk.getIdentity() == null) {
                throw new IllegalArgumentException(sm.getString("opensslPreSharedKeySelector.identity.missing"));
            }
            byte[] key = psk.getKeyInternal();
            if (key == null || key.length == 0) {
                throw new IllegalArgumentException(sm.getString("opensslPreSharedKeySelector.key.missing"));
            }
            SSLHostConfigPreSharedKey old = identityToKeyMap.put(psk.getIdentity(), detached ? detach(psk) : psk);
            if (old != null) {
                throw new IllegalArgumentException(sm.getString("opensslPreSharedKeySelector.identity.duplicate",
                        psk.getIdentity(), psk.getSSLHostConfig() == null ? null : psk.getSSLHostConfig().getHostName()));
            }
        }
    }


    /**
     * Creates a selector containing a detached snapshot of the supplied pre-shared keys. The selector does not
     * retain the supplied host configuration, allowing it to be used by native callbacks without forming a
     * retention cycle back to the SSL context.
     *
     * @param psks The pre-shared keys to select from
     * @return A selector backed by detached key material
     * @throws IllegalArgumentException if a pre-shared key is missing its identity or key, or if
     *             multiple pre-shared keys share the same identity
     */
    public static OpenSSLPreSharedKeySelector createDetached(Set<SSLHostConfigPreSharedKey> psks) {
        return new OpenSSLPreSharedKeySelector(psks, true);
    }


    private static SSLHostConfigPreSharedKey detach(SSLHostConfigPreSharedKey psk) {
        SSLHostConfigPreSharedKey result = new SSLHostConfigPreSharedKey(null);
        result.setIdentity(psk.getIdentity());
        result.setKey(psk.getKey());
        result.setDigest(psk.getDigest());
        return result;
    }

    @Override
    public byte[] selectClient(long ssl, String[] identity) {
        if (identityToKeyMap.isEmpty()) {
            return null;
        }
        SSLHostConfigPreSharedKey psk = identityToKeyMap.values().iterator().next();
        identity[0] = psk.getIdentity();
        // Need to limit keys to 512 bytes for TLS 1.2
        return truncateToLength(psk.getIdentity(), psk.getKeyInternal(), 512);
    }

    @Override
    public byte[] select(long ssl, String identity) {
        SSLHostConfigPreSharedKey psk = identityToKeyMap.get(identity);
        if (psk == null) {
            return null;
        }
        // Need to limit keys to 512 bytes for TLS 1.2
        return truncateToLength(identity, psk.getKeyInternal(), 512);
    }

    @Override
    public byte[] select(long ssl, byte[] identity, int[] cipherSuite) {
        String identityString = new String(identity, StandardCharsets.UTF_8);
        SSLHostConfigPreSharedKey psk = identityToKeyMap.get(identityString);
        if (psk == null) {
            return null;
        }
        if (!setCipherSuite(psk, cipherSuite)) {
            return null;
        }
        // Need to limit keys to 48 bytes for TLS 1.3
        return truncateToLength(identityString, psk.getKeyInternal(), 48);
    }

    @Override
    public byte[] selectClient(long ssl, String[] identity, int[] cipherSuite) {
        if (identityToKeyMap.isEmpty()) {
            return null;
        }
        SSLHostConfigPreSharedKey psk = identityToKeyMap.values().iterator().next();
        if (!setCipherSuite(psk, cipherSuite)) {
            return null;
        }
        identity[0] = psk.getIdentity();
        // Need to limit keys to 48 bytes for TLS 1.3
        return truncateToLength(psk.getIdentity(), psk.getKeyInternal(), 48);
    }

    private static boolean setCipherSuite(SSLHostConfigPreSharedKey psk, int[] cipherSuite) {
        switch (psk.getDigestInternal()) {
            case SHA256:
                // Any TLS ciphersuite that OpenSSL recognises that uses SHA256 works here
                cipherSuite[0] = 0x1301;
                return true;
            case SHA384:
                // Any TLS ciphersuite that OpenSSL recognises that uses SHA384 works here
                cipherSuite[0] = 0x1302;
                return true;
            case AEAD:
            case GOST89MAC:
            case GOST94:
            case MD5:
            case SHA1:
            default:
                // Unsupported digest
                return false;
        }
    }


    private byte[] truncateToLength(String identity, byte[] input, int length) {
        byte[] result;
        if (input.length > length) {
            result = new byte[length];
            System.arraycopy(input, 0, result, 0, length);
            log.warn(sm.getString("opensslPreSharedKeySelector.truncate", identity, Integer.toString(length)));
        } else {
            result = input;
        }
        return result;
    }
}
