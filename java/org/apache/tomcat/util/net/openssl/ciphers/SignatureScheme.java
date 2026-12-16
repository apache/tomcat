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
package org.apache.tomcat.util.net.openssl.ciphers;

import java.security.AlgorithmParameters;
import java.security.PublicKey;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * All the signature schemes for TLS 1.3.
 *
 * @see <a href="https://www.iana.org/assignments/tls-parameters/tls-parameters.xhtml#tls-signaturescheme" >The
 *          signature schemes registry</a>
 */
public enum SignatureScheme {

    // RSASSA-PKCS1-v1_5 algorithms
    /** RSA with SHA-256 (PKCS1-v1_5). */
    rsa_pkcs1_sha256(0x0401, Authentication.RSA),
    /** RSA with SHA-384 (PKCS1-v1_5). */
    rsa_pkcs1_sha384(0x0501, Authentication.RSA),
    /** RSA with SHA-512 (PKCS1-v1_5). */
    rsa_pkcs1_sha512(0x0601, Authentication.RSA),

    // ECDSA algorithms
    /** ECDSA with P-256 and SHA-256. */
    ecdsa_secp256r1_sha256(0x0403, Authentication.ECDSA),
    /** ECDSA with P-384 and SHA-384. */
    ecdsa_secp384r1_sha384(0x0503, Authentication.ECDSA),
    /** ECDSA with P-521 and SHA-512. */
    ecdsa_secp521r1_sha512(0x0603, Authentication.ECDSA),

    // RSASSA-PSS algorithms with public key OID rsaEncryption
    /** RSA-PSS with RSA-E and SHA-256. */
    rsa_pss_rsae_sha256(0x0804, Authentication.RSA),
    /** RSA-PSS with RSA-E and SHA-384. */
    rsa_pss_rsae_sha384(0x0805, Authentication.RSA),
    /** RSA-PSS with RSA-E and SHA-512. */
    rsa_pss_rsae_sha512(0x0806, Authentication.RSA),

    // EdDSA algorithms
    /** EdDSA with Ed25519. */
    ed25519(0x0807, Authentication.EdDSA),
    /** EdDSA with Ed448. */
    ed448(0x0808, Authentication.EdDSA),

    // RSASSA-PSS algorithms with public key OID RSASSA-PSS
    /** RSA-PSS with SHA-256. */
    rsa_pss_pss_sha256(0x0809, Authentication.RSA),
    /** RSA-PSS with SHA-384. */
    rsa_pss_pss_sha384(0x080a, Authentication.RSA),
    /** RSA-PSS with SHA-512. */
    rsa_pss_pss_sha512(0x080b, Authentication.RSA),

    // Legacy algorithms
    /** RSA with SHA-1 (PKCS1-v1_5, legacy). */
    rsa_pkcs1_sha1(0x0201, Authentication.RSA),
    /** ECDSA with SHA-1 (legacy). */
    ecdsa_sha1(0x0203, Authentication.ECDSA),

    // ML-DSA algorithms
    /** ML-DSA level 2. */
    mldsa44(0x0904, Authentication.MLDSA),
    /** ML-DSA level 3. */
    mldsa65(0x0905, Authentication.MLDSA),
    /** ML-DSA level 5. */
    mldsa87(0x0906, Authentication.MLDSA),

    // SLH-DSA algorithms
    // Note: Mapped to ML-DSA for now, since not working
    /** SLH-DSA SHA2-128S. */
    slhdsa_sha2_128s(0x0911, Authentication.MLDSA),
    /** SLH-DSA SHA2-128F. */
    slhdsa_sha2_128f(0x0912, Authentication.MLDSA),
    /** SLH-DSA SHA2-192S. */
    slhdsa_sha2_192s(0x0913, Authentication.MLDSA),
    /** SLH-DSA SHA2-192F. */
    slhdsa_sha2_192f(0x0914, Authentication.MLDSA),
    /** SLH-DSA SHA2-256S. */
    slhdsa_sha2_256s(0x0915, Authentication.MLDSA),
    /** SLH-DSA SHA2-256F. */
    slhdsa_sha2_256f(0x0916, Authentication.MLDSA),
    /** SLH-DSA SHAKE-128S. */
    slhdsa_shake_128s(0x0917, Authentication.MLDSA),
    /** SLH-DSA SHAKE-128F. */
    slhdsa_shake_128f(0x0918, Authentication.MLDSA),
    /** SLH-DSA SHAKE-192S. */
    slhdsa_shake_192s(0x0919, Authentication.MLDSA),
    /** SLH-DSA SHAKE-192F. */
    slhdsa_shake_192f(0x091a, Authentication.MLDSA),
    /** SLH-DSA SHAKE-256S. */
    slhdsa_shake_256s(0x091b, Authentication.MLDSA),
    /** SLH-DSA SHAKE-256F. */
    slhdsa_shake_256f(0x091c, Authentication.MLDSA),

    // SM2 algorithms
    // Note: Mapped to ML-DSA for now, since not confirmed to be working
    /** SM2 with SM3. */
    sm2sig_sm3(0x0708, Authentication.MLDSA);

    /** The numeric ID of this signature scheme. */
    private final int id;
    /** The authentication type for this scheme. */
    private final Authentication auth;

    /**
     * Creates a new signature scheme.
     * @param id the numeric ID
     * @param auth the authentication type
     */
    SignatureScheme(int id, Authentication auth) {
        this.id = id;
        this.auth = auth;
    }

    /**
     * Returns the numeric ID of this signature scheme.
     * @return the ID
     */
    public int getId() {
        return this.id;
    }

    /**
     * Returns the authentication type for this scheme.
     * @return the authentication type
     */
    public Authentication getAuth() {
        return this.auth;
    }

    /**
     * Determines if this signature scheme may be used to sign a TLS 1.3 handshake. A TLS 1.3 client may offer the
     * RSASSA-PKCS1-v1_5 schemes and the SHA-1 schemes but they only apply to the signatures in certificates. RFC 8446,
     * section 4.4.3 does not allow them to be used for the signature of the handshake itself.
     *
     * @return {@code false} if this signature scheme must not be used to sign a TLS 1.3 handshake, otherwise
     *             {@code true}
     */
    public boolean isPermittedForTls13Handshake() {
        switch (this) {
            case rsa_pkcs1_sha1:
            case rsa_pkcs1_sha256:
            case rsa_pkcs1_sha384:
            case rsa_pkcs1_sha512:
            case ecdsa_sha1:
                return false;
            default:
                return true;
        }
    }


    /**
     * Determines if a certificate with the given public key is able to produce signatures with this signature scheme.
     * {@link #getAuth()} only identifies the family of key (RSA, ECDSA, EdDSA etc.) so this checks the details that
     * differ between schemes of the same family:
     * <ul>
     * <li>ECDSA schemes (other than the legacy SHA-1 scheme) are tied to a specific curve</li>
     * <li>EdDSA schemes are tied to a specific curve (Ed25519 or Ed448)</li>
     * <li>RSA-PSS schemes with {@code rsae} (and the PKCS#1 schemes) require a key with the RSA algorithm identifier
     * whereas those with {@code pss} require a key with the RSASSA-PSS algorithm identifier</li>
     * <li>RSA schemes require an RSA key that is large enough for the hash used by the scheme. For example, a 1024 bit
     * key is too small for the SHA-512 variants of RSA-PSS</li>
     * </ul>
     * Schemes that are not checked, including those for which this class has no key details, are reported as usable.
     *
     * @param key the public key of the certificate, may be {@code null}
     *
     * @return {@code false} if the key can not be used with this signature scheme, otherwise {@code true}
     */
    public boolean isUsableWith(PublicKey key) {
        if (key == null) {
            return true;
        }
        switch (this) {
            case ecdsa_secp256r1_sha256:
                return isEcKeyOnCurve(key, "secp256r1");
            case ecdsa_secp384r1_sha384:
                return isEcKeyOnCurve(key, "secp384r1");
            case ecdsa_secp521r1_sha512:
                return isEcKeyOnCurve(key, "secp521r1");
            case ecdsa_sha1:
                return key instanceof ECPublicKey;
            case ed25519:
                return isEdKeyOnCurve(key, "Ed25519", ED25519_OID);
            case ed448:
                return isEdKeyOnCurve(key, "Ed448", ED448_OID);
            case rsa_pss_rsae_sha256:
                return isRsaKey(key, "RSA", PSS_SHA256_BYTES);
            case rsa_pss_rsae_sha384:
                return isRsaKey(key, "RSA", PSS_SHA384_BYTES);
            case rsa_pss_rsae_sha512:
                return isRsaKey(key, "RSA", PSS_SHA512_BYTES);
            case rsa_pss_pss_sha256:
                return isRsaKey(key, "RSASSA-PSS", PSS_SHA256_BYTES);
            case rsa_pss_pss_sha384:
                return isRsaKey(key, "RSASSA-PSS", PSS_SHA384_BYTES);
            case rsa_pss_pss_sha512:
                return isRsaKey(key, "RSASSA-PSS", PSS_SHA512_BYTES);
            case rsa_pkcs1_sha1:
                return isRsaKey(key, "RSA", PKCS1_SHA1_BYTES);
            case rsa_pkcs1_sha256:
                return isRsaKey(key, "RSA", PKCS1_SHA256_BYTES);
            case rsa_pkcs1_sha384:
                return isRsaKey(key, "RSA", PKCS1_SHA384_BYTES);
            case rsa_pkcs1_sha512:
                return isRsaKey(key, "RSA", PKCS1_SHA512_BYTES);
            default:
                return true;
        }
    }


    /*
     * The minimum size of the encoded message (in bytes) for each hash:
     *
     * - RSA-PSS (RFC 8017, section 9.1.1) with a salt the same length as the hash: 2 * hash length + 2
     *
     * - RSA PKCS#1 v1.5 (RFC 8017, section 9.2): length of the DigestInfo structure + 11
     */
    private static final int PSS_SHA256_BYTES = 2 * 32 + 2;
    private static final int PSS_SHA384_BYTES = 2 * 48 + 2;
    private static final int PSS_SHA512_BYTES = 2 * 64 + 2;
    private static final int PKCS1_SHA1_BYTES = 15 + 20 + 11;
    private static final int PKCS1_SHA256_BYTES = 19 + 32 + 11;
    private static final int PKCS1_SHA384_BYTES = 19 + 48 + 11;
    private static final int PKCS1_SHA512_BYTES = 19 + 64 + 11;


    private static boolean isRsaKey(PublicKey key, String algorithm, int minimumEncodedMessageBytes) {
        if (!algorithm.equalsIgnoreCase(key.getAlgorithm())) {
            return false;
        }
        if (key instanceof RSAKey) {
            RSAKey rsaKey = (RSAKey) key;
            // The encoded message is one bit shorter than the modulus
            int encodedMessageBytes = (rsaKey.getModulus().bitLength() - 1 + 7) / 8;
            return encodedMessageBytes >= minimumEncodedMessageBytes;
        }
        // The size of the key is not known
        return true;
    }


    private static boolean isEcKeyOnCurve(PublicKey key, String curveName) {
        if (!(key instanceof ECPublicKey)) {
            return false;
        }
        ECParameterSpec actual = ((ECPublicKey) key).getParams();
        ECParameterSpec expected = getCurve(curveName);
        if (expected == null) {
            // The curve is not available so fall back to the size of the field
            return actual.getCurve().getField().getFieldSize() == Integer.parseInt(curveName.substring(4, 7));
        }
        return expected.getCurve().equals(actual.getCurve()) && expected.getGenerator().equals(actual.getGenerator()) &&
                expected.getOrder().equals(actual.getOrder()) && expected.getCofactor() == actual.getCofactor();
    }


    /*
     * The DER encoding of the object identifier of the algorithm (RFC 8410) that is found in the encoding of the key.
     * This is used rather than the algorithm name since, depending on the provider, the name is not always specific to
     * the curve.
     */
    private static final byte[] ED25519_OID = { 0x06, 0x03, 0x2B, 0x65, 0x70 };
    private static final byte[] ED448_OID = { 0x06, 0x03, 0x2B, 0x65, 0x71 };


    private static boolean isEdKeyOnCurve(PublicKey key, String curveName, byte[] oid) {
        if (curveName.equalsIgnoreCase(key.getAlgorithm())) {
            return true;
        }
        byte[] encoded = key.getEncoded();
        if (encoded == null) {
            return false;
        }
        // The encoded key is short and the object identifier is near the start
        int limit = Math.min(encoded.length, 24) - oid.length;
        for (int i = 0; i <= limit; i++) {
            boolean match = true;
            for (int j = 0; j < oid.length; j++) {
                if (encoded[i + j] != oid[j]) {
                    match = false;
                    break;
                }
            }
            if (match) {
                return true;
            }
        }
        return false;
    }


    private static ECParameterSpec getCurve(String curveName) {
        ECParameterSpec result = curves.get(curveName);
        if (result == null) {
            try {
                AlgorithmParameters parameters = AlgorithmParameters.getInstance("EC");
                parameters.init(new ECGenParameterSpec(curveName));
                result = parameters.getParameterSpec(ECParameterSpec.class);
                curves.put(curveName, result);
            } catch (Exception e) {
                // Curve not available. Caller will cope.
            }
        }
        return result;
    }


    /** Cache of the parameters of the curves used by the ECDSA schemes. */
    private static final Map<String,ECParameterSpec> curves = new ConcurrentHashMap<>();

    /** Mapping from numeric IDs to signature schemes. */
    private static final Map<Integer,SignatureScheme> idMap = new HashMap<>();

    static {
        for (SignatureScheme scheme : values()) {
            int id = scheme.getId();

            if (id >= 0 && id < 0xFFFF) {
                idMap.put(Integer.valueOf(id), scheme);
            }
        }
    }

    /**
     * Looks up a signature scheme by its numeric ID.
     * @param schemeId the numeric ID
     * @return the signature scheme, or {@code null} if not found
     */
    public static SignatureScheme valueOf(int schemeId) {
        return idMap.get(Integer.valueOf(schemeId));
    }
}
