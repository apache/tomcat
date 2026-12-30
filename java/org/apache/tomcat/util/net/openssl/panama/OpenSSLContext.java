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

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.ref.Cleaner;
import java.lang.ref.Cleaner.Cleanable;
import java.nio.charset.StandardCharsets;
import java.security.KeyManagementException;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLServerSocketFactory;
import javax.net.ssl.SSLSessionContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509KeyManager;
import javax.net.ssl.X509TrustManager;

import static org.apache.tomcat.util.openssl.openssl_h.*;
import static org.apache.tomcat.util.openssl.openssl_h_Compatibility.*;
import static org.apache.tomcat.util.openssl.openssl_h_Macros.*;
import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;
import org.apache.tomcat.util.file.ConfigFileLoader;
import org.apache.tomcat.util.file.ConfigurationSource.Resource;
import org.apache.tomcat.util.net.Constants;
import org.apache.tomcat.util.net.SSLHostConfig;
import org.apache.tomcat.util.net.SSLHostConfig.CertificateVerification;
import org.apache.tomcat.util.net.SSLHostConfigCertificate;
import org.apache.tomcat.util.net.SSLHostConfigCertificate.Type;
import org.apache.tomcat.util.net.SSLHostConfigPreSharedKey;
import org.apache.tomcat.util.net.openssl.OpenSSLConf;
import org.apache.tomcat.util.net.openssl.OpenSSLConfCmd;
import org.apache.tomcat.util.net.openssl.OpenSSLPreSharedKeySelector;
import org.apache.tomcat.util.net.openssl.OpenSSLStatus;
import org.apache.tomcat.util.net.openssl.OpenSSLUtil;
import org.apache.tomcat.util.net.openssl.ciphers.Group;
import org.apache.tomcat.util.openssl.SSL_CTX_set_alpn_select_cb$cb;
import org.apache.tomcat.util.openssl.SSL_CTX_set_cert_verify_callback$cb;
import org.apache.tomcat.util.openssl.SSL_CTX_set_tmp_dh_callback$dh;
import org.apache.tomcat.util.openssl.SSL_CTX_set_verify$callback;
import org.apache.tomcat.util.openssl.SSL_psk_client_cb_func;
import org.apache.tomcat.util.openssl.SSL_psk_find_session_cb_func;
import org.apache.tomcat.util.openssl.SSL_psk_server_cb_func;
import org.apache.tomcat.util.openssl.SSL_psk_use_session_cb_func;
import org.apache.tomcat.util.openssl.SSL_set_info_callback$cb;
import org.apache.tomcat.util.openssl.openssl_h;
import org.apache.tomcat.util.openssl.openssl_h_Compatibility;
import org.apache.tomcat.util.openssl.pem_password_cb;
import org.apache.tomcat.util.res.StringManager;

public class OpenSSLContext implements org.apache.tomcat.util.net.SSLContext {

    private static final Log log = LogFactory.getLog(OpenSSLContext.class);
    private static final StringManager sm = StringManager.getManager(OpenSSLContext.class);

    private static final Cleaner cleaner = Cleaner.create();

    private static final String defaultProtocol = "TLS";

    public static final int SSL_PROTOCOL_NONE = 0;
    public static final int SSL_PROTOCOL_SSLV2 = 1;
    public static final int SSL_PROTOCOL_SSLV3 = (1 << 1);
    public static final int SSL_PROTOCOL_TLSV1 = (1 << 2);
    public static final int SSL_PROTOCOL_TLSV1_1 = (1 << 3);
    public static final int SSL_PROTOCOL_TLSV1_2 = (1 << 4);
    public static final int SSL_PROTOCOL_TLSV1_3 = (1 << 5);
    public static final int SSL_PROTOCOL_ALL =
            (SSL_PROTOCOL_TLSV1 | SSL_PROTOCOL_TLSV1_1 | SSL_PROTOCOL_TLSV1_2 | SSL_PROTOCOL_TLSV1_3);

    static final int OPTIONAL_NO_CA = 3;

    private static final String BEGIN_KEY = "-----BEGIN PRIVATE KEY-----\n";
    private static final String END_KEY = "\n-----END PRIVATE KEY-----";
    static final String CIPHERS_ALWAYS_DISABLED = "!aNULL:!eNULL:!EXP:";

    // Mirror Tomcat Native's --enable-insecure-export-ciphers option.
    static final String INSECURE_EXPORT_CIPHERS_PROPERTY =
            "org.apache.tomcat.util.net.openssl.panama.OpenSSLContext.INSECURE_EXPORT_CIPHERS";

    static String applyCipherPolicy(String cipherList) {
        if (cipherList == null || Boolean.getBoolean(INSECURE_EXPORT_CIPHERS_PROPERTY)) {
            return cipherList;
        }
        return CIPHERS_ALWAYS_DISABLED + cipherList;
    }

    private static final byte[] HTTP_11_PROTOCOL = new byte[] { 'h', 't', 't', 'p', '/', '1', '.', '1' };

    static final CertificateFactory X509_CERT_FACTORY;
    static {
        try {
            X509_CERT_FACTORY = CertificateFactory.getInstance("X.509");
        } catch (CertificateException e) {
            throw new IllegalStateException(sm.getString("openssl.X509FactoryError"), e);
        }
    }

    private final SSLHostConfig sslHostConfig;
    private final SSLHostConfigCertificate certificate;
    private final boolean clientMode;
    /*
     * Each TLS virtual host uses a different session ID context so that a session established with one TLS virtual
     * host can not be resumed with another.
     */
    private final byte[] sessionIdContext;
    private final boolean alpn;
    private final int minTlsVersion;
    private final int maxTlsVersion;
    private final List<byte[]> negotiableProtocols;

    private OpenSSLSessionContext sessionContext;
    private String enabledProtocol = defaultProtocol;
    private volatile boolean initialized = false;
    private volatile boolean destroyed = false;

    private boolean noOcspCheck = false;
    private boolean ocspSoftFail = true;
    // 15 seconds, matching JSSE
    private int ocspTimeout = 15000;
    private int ocspVerifyFlags = 0;
    private X509TrustManager x509TrustManager;

    private final ContextState state;
    private final Arena contextArena;
    private final Cleanable cleanable;

    private static String[] getCiphers(MemorySegment sslCtx) {
        MemorySegment sk = SSL_CTX_get_ciphers(sslCtx);
        int len = openssl_h_Compatibility.OPENSSL_sk_num(sk);
        if (len <= 0) {
            return null;
        }
        ArrayList<String> ciphers = new ArrayList<>(len);
        for (int i = 0; i < len; i++) {
            MemorySegment cipher = openssl_h_Compatibility.OPENSSL_sk_value(sk, i);
            MemorySegment cipherName = SSL_CIPHER_get_name(cipher);
            ciphers.add(cipherName.getString(0));
        }
        return ciphers.toArray(new String[0]);
    }

    private static boolean isProtocolEnabled(long version, long minVersion, long maxVersion, long options,
            long disableOption) {
        return (minVersion == 0 || version >= minVersion) && (maxVersion == 0 || version <= maxVersion) &&
                (options & disableOption) == 0;
    }


    private static boolean hasCommand(OpenSSLConf conf, String name) {
        for (OpenSSLConfCmd command : conf.getCommands()) {
            if (name.equalsIgnoreCase(command.getName())) {
                return true;
            }
        }
        return false;
    }


    /**
     * Constructs an OpenSSLContext for the given certificate and protocols.
     *
     * @param certificate         The SSL host config certificate
     * @param negotiableProtocols The list of negotiable protocols
     *
     * @throws SSLException if initialization fails
     */
    public OpenSSLContext(SSLHostConfigCertificate certificate, List<String> negotiableProtocols) throws SSLException {
        this(certificate, negotiableProtocols, false);
    }

    /**
     * Constructs an OpenSSLContext for the given certificate, protocols and client/server mode.
     * <p>
     * Client mode has the following limitations:
     * <ul>
     * <li>The certificate presented by the server is only verified if the {@code certificateVerification} attribute of
     * the {@link SSLHostConfig} is set to {@code required} or {@code optional}. The default is {@code none} which
     * means that any certificate presented by the server is accepted.</li>
     * <li>The host name of the server is not verified against the certificate presented by the server. Any endpoint
     * identification algorithm configured using {@link javax.net.ssl.SSLParameters} is ignored. If the host name needs
     * to be verified, the caller must do that once the handshake has completed.</li>
     * </ul>
     *
     * @param certificate         The SSL host config certificate
     * @param negotiableProtocols The list of negotiable protocols
     * @param clientMode          {@code true} for client mode, otherwise server mode
     *
     * @throws SSLException if initialization fails
     */
    public OpenSSLContext(SSLHostConfigCertificate certificate, List<String> negotiableProtocols, boolean clientMode)
            throws SSLException {
        if (!OpenSSLStatus.isInitialized()) {
            try {
                OpenSSLLibrary.init();
            } catch (Exception e) {
                throw new SSLException(e);
            }
        }

        this.sslHostConfig = certificate.getSSLHostConfig();
        this.certificate = certificate;
        this.clientMode = clientMode;
        this.sessionIdContext = OpenSSLUtil.getSessionIdContext(sslHostConfig);
        contextArena = Arena.ofAuto();

        MemorySegment sslCtx = MemorySegment.NULL;
        MemorySegment confCtx = MemorySegment.NULL;
        List<byte[]> negotiableProtocolsBytes = null;
        boolean success = false;
        try {
            OpenSSLConf openSslConf = sslHostConfig.getOpenSslConf();
            if (openSslConf != null) {
                if (log.isTraceEnabled()) {
                    log.trace(sm.getString("openssl.makeConf"));
                }
                if (!openssl_h_Compatibility.BORINGSSL) {
                    confCtx = SSL_CONF_CTX_new();
                    if (MemorySegment.NULL.equals(confCtx)) {
                        throw new SSLException(sm.getString("openssl.errMakeConf", OpenSSLLibrary.getLastError()));
                    }
                    SSL_CONF_CTX_set_flags(confCtx, SSL_CONF_FLAG_FILE() | SSL_CONF_FLAG_SERVER() |
                            SSL_CONF_FLAG_CERTIFICATE() | SSL_CONF_FLAG_SHOW_ERRORS());
                } else {
                    log.error(sm.getString("opensslconf.unsupported"));
                }
            }

            // SSL protocol
            sslCtx = SSL_CTX_new(clientMode ? TLS_client_method() : TLS_server_method());
            if (MemorySegment.NULL.equals(sslCtx)) {
                throw new SSLException(sm.getString("openssl.errMakeContext", OpenSSLLibrary.getLastError()));
            }

            int protocol = SSL_PROTOCOL_NONE;
            for (String enabledProtocol : sslHostConfig.getEnabledProtocols()) {
                if (Constants.SSL_PROTO_SSLv2Hello.equalsIgnoreCase(enabledProtocol)) {
                    // NO-OP. OpenSSL always supports SSLv2Hello
                } else if (Constants.SSL_PROTO_SSLv3.equalsIgnoreCase(enabledProtocol)) {
                    protocol |= SSL_PROTOCOL_SSLV3;
                } else if (Constants.SSL_PROTO_TLSv1.equalsIgnoreCase(enabledProtocol)) {
                    protocol |= SSL_PROTOCOL_TLSV1;
                } else if (Constants.SSL_PROTO_TLSv1_1.equalsIgnoreCase(enabledProtocol)) {
                    protocol |= SSL_PROTOCOL_TLSV1_1;
                } else if (Constants.SSL_PROTO_TLSv1_2.equalsIgnoreCase(enabledProtocol)) {
                    protocol |= SSL_PROTOCOL_TLSV1_2;
                } else if (Constants.SSL_PROTO_TLSv1_3.equalsIgnoreCase(enabledProtocol)) {
                    protocol |= SSL_PROTOCOL_TLSV1_3;
                } else if (Constants.SSL_PROTO_ALL.equalsIgnoreCase(enabledProtocol)) {
                    protocol |= SSL_PROTOCOL_ALL;
                } else {
                    // Should not happen since filtering to build
                    // enabled protocols removes invalid values.
                    throw new Exception(sm.getString("openssl.invalidSslProtocol", enabledProtocol));
                }
            }
            if (protocol == SSL_PROTOCOL_NONE) {
                throw new SSLException(sm.getString("openssl.noProtocol"));
            }
            // Set maximum and minimum protocol versions
            int prot = SSL2_VERSION();
            if ((protocol & SSL_PROTOCOL_TLSV1_3) > 0) {
                prot = TLS1_3_VERSION();
            } else if ((protocol & SSL_PROTOCOL_TLSV1_2) > 0) {
                prot = TLS1_2_VERSION();
            } else if ((protocol & SSL_PROTOCOL_TLSV1_1) > 0) {
                prot = TLS1_1_VERSION();
            } else if ((protocol & SSL_PROTOCOL_TLSV1) > 0) {
                prot = TLS1_VERSION();
            } else if ((protocol & SSL_PROTOCOL_SSLV3) > 0) {
                prot = SSL3_VERSION();
            }
            maxTlsVersion = prot;
            if (SSL_CTX_set_max_proto_version(sslCtx, prot) <= 0) {
                throw new SSLException(sm.getString("openssl.errorSettingProtocol", Integer.toHexString(prot)));
            }
            if (prot == TLS1_3_VERSION() && (protocol & SSL_PROTOCOL_TLSV1_2) > 0) {
                prot = TLS1_2_VERSION();
            }
            if (prot == TLS1_2_VERSION() && (protocol & SSL_PROTOCOL_TLSV1_1) > 0) {
                prot = TLS1_1_VERSION();
            }
            if (prot == TLS1_1_VERSION() && (protocol & SSL_PROTOCOL_TLSV1) > 0) {
                prot = TLS1_VERSION();
            }
            if (prot == TLS1_VERSION() && (protocol & SSL_PROTOCOL_SSLV3) > 0) {
                prot = SSL3_VERSION();
            }
            minTlsVersion = prot;
            if (SSL_CTX_set_min_proto_version(sslCtx, prot) <= 0) {
                throw new SSLException(sm.getString("openssl.errorSettingProtocol", Integer.toHexString(prot)));
            }

            // Disable compression, usually unsafe
            openssl_h_Compatibility.SSL_CTX_set_options(sslCtx, SSL_OP_NO_COMPRESSION());

            // Disallow a session from being resumed during a renegotiation,
            // so that an acceptable cipher suite can be negotiated.
            openssl_h_Compatibility.SSL_CTX_set_options(sslCtx, SSL_OP_NO_SESSION_RESUMPTION_ON_RENEGOTIATION());

            openssl_h_Compatibility.SSL_CTX_set_options(sslCtx, SSL_OP_SINGLE_DH_USE());
            openssl_h_Compatibility.SSL_CTX_set_options(sslCtx, SSL_OP_SINGLE_ECDH_USE());

            // Default session context id and cache size
            SSL_CTX_sess_set_cache_size(sslCtx, 256);

            // Session cache is disabled by default
            SSL_CTX_set_session_cache_mode(sslCtx, SSL_SESS_CACHE_OFF());

            // Longer session timeout
            SSL_CTX_set_timeout(sslCtx, 14400);

            // Set int pem_password_cb(char *buf, int size, int rwflag, void *u) callback
            SSL_CTX_set_default_passwd_cb(sslCtx, pem_password_cb.allocate(new PasswordCallback(null), contextArena));

            // Set ssl_info_callback
            SSL_CTX_set_info_callback(sslCtx, SSL_set_info_callback$cb.allocate(new OpenSSLEngine.InfoCallback(), contextArena));

            // Set server groups; per-connection overrides are less efficient than using the context list
            if (sslHostConfig.getGroupList() != null) {
                StringBuilder sb = new StringBuilder();
                boolean first = true;
                for (Group group : sslHostConfig.getGroupList()) {
                    if (first) {
                        first = false;
                    } else {
                        sb.append(':');
                    }
                    sb.append(group.toString());
                }
                try (var localArena = Arena.ofConfined()) {
                    if (SSL_CTX_set1_groups_list(sslCtx, localArena.allocateFrom(sb.toString())) <= 0) {
                        logLastError("openssl.errorSettingGroups");
                    }
                }
            }

            if (negotiableProtocols != null && !negotiableProtocols.isEmpty()) {
                alpn = true;
                negotiableProtocolsBytes = new ArrayList<>(negotiableProtocols.size() + 1);
                for (String negotiableProtocol : negotiableProtocols) {
                    byte[] negotiableProtocolBytes = negotiableProtocol.getBytes(StandardCharsets.UTF_8);
                    if (negotiableProtocolBytes.length == 0) {
                        throw new IllegalArgumentException(sm.getString("openssl.alpn.empty"));
                    }
                    if (negotiableProtocolBytes.length > 255) {
                        throw new IllegalArgumentException(sm.getString("openssl.alpn.tooLong", negotiableProtocol));
                    }
                    negotiableProtocolsBytes.add(negotiableProtocolBytes);
                }
                negotiableProtocolsBytes.add(HTTP_11_PROTOCOL);
            } else {
                alpn = false;
            }

            success = true;
        } catch (Exception e) {
            throw new SSLException(sm.getString("openssl.errorSSLCtxInit"), e);
        } finally {
            this.negotiableProtocols = negotiableProtocolsBytes;
            state = new ContextState(sslCtx, confCtx);
            /*
             * When an SSLHostConfig is replaced at runtime, the old OpenSSLContext is deliberately not destroyed
             * because in-progress connections may still be using it. A reference chain (see OpenSSLSessionContext)
             * keeps the context reachable while those connections are alive. Once they complete, the context becomes
             * eligible for GC and the native state/arena cleanup releases the associated native resources.
             */
            cleanable = cleaner.register(this, state);

            if (!success) {
                destroy();
            }
        }
    }


    /**
     * Returns the fallback application protocol used for new engines.
     *
     * @return the fallback application protocol
     */
    public String getEnabledProtocol() {
        return enabledProtocol;
    }


    /**
     * Sets the fallback application protocol used for new engines.
     *
     * @param protocol the protocol, or {@code null} to restore the default
     */
    public void setEnabledProtocol(String protocol) {
        enabledProtocol = (protocol == null) ? defaultProtocol : protocol;
    }


    @Override
    public void destroy() {
        if (!destroyed) {
            destroyed = true;
            cleanable.clean();
        }
    }


    private boolean checkConf(OpenSSLConf conf) {
        boolean result = true;
        OpenSSLConfCmd cmd;
        String name;
        String value;
        boolean ok;
        for (OpenSSLConfCmd command : conf.getCommands()) {
            cmd = command;
            name = cmd.getName();
            value = cmd.getValue();
            if (name == null) {
                log.error(sm.getString("opensslconf.noCommandName", value));
                result = false;
                continue;
            }
            if (log.isTraceEnabled()) {
                log.trace(sm.getString("opensslconf.checkCommand", name, value));
            }
            try (var localArena = Arena.ofConfined()) {
                if (name.equals(OpenSSLConfCmd.NO_OCSP_CHECK)) {
                    ok = true;
                } else if (name.equals(OpenSSLConfCmd.OCSP_SOFT_FAIL)) {
                    ok = true;
                } else if (name.equals(OpenSSLConfCmd.OCSP_TIMEOUT)) {
                    ok = true;
                } else if (name.equals(OpenSSLConfCmd.OCSP_VERIFY_FLAGS)) {
                    ok = true;
                } else {
                    openssl_h.ERR_clear_error();
                    int code = SSL_CONF_cmd_value_type(state.confCtx, localArena.allocateFrom(name));
                    ok = true;
                    String errorMessage = OpenSSLLibrary.getLastError();
                    if (errorMessage != null) {
                        log.error(sm.getString("opensslconf.checkFailed", errorMessage));
                        ok = false;
                    }
                    if (code == SSL_CONF_TYPE_UNKNOWN()) {
                        log.error(sm.getString("opensslconf.typeUnknown", name));
                        ok = false;
                    }
                    if (code == SSL_CONF_TYPE_FILE()) {
                        File file = new File(value);
                        if (!file.isFile() || !file.canRead()) {
                            log.error(sm.getString("opensslconf.badFile", name, value));
                            ok = false;
                        }
                    }
                    if (code == SSL_CONF_TYPE_DIR()) {
                        File file = new File(value);
                        if (!file.isDirectory()) {
                            log.error(sm.getString("opensslconf.badDirectory", name, value));
                            ok = false;
                        }
                    }
                }
            } catch (Exception e) {
                log.error(sm.getString("opensslconf.checkFailed", e.getLocalizedMessage()), e);
                return false;
            }
            if (!ok) {
                log.error(sm.getString("opensslconf.failedCommand", name, value, Boolean.FALSE));
                result = false;
            } else if (log.isTraceEnabled()) {
                log.trace(sm.getString("opensslconf.resultCommand", name, value, Boolean.TRUE));
            }
        }
        return result;
    }


    private boolean applyConf(OpenSSLConf conf) {
        boolean result = true;
        SSL_CONF_CTX_set_ssl_ctx(state.confCtx, state.sslCtx);
        OpenSSLConfCmd cmd;
        String name;
        String value;
        int rc;
        for (OpenSSLConfCmd command : conf.getCommands()) {
            cmd = command;
            name = cmd.getName();
            value = cmd.getValue();
            if (name == null) {
                log.error(sm.getString("opensslconf.noCommandName", value));
                result = false;
                continue;
            }
            if (log.isTraceEnabled()) {
                log.trace(sm.getString("opensslconf.applyCommand", name, value));
            }
            try (var localArena = Arena.ofConfined()) {
                // Tomcat internal settings are applied directly rather than through OpenSSLConf.
                if (name.equals(OpenSSLConfCmd.NO_OCSP_CHECK)) {
                    rc = 1;
                } else if (name.equals(OpenSSLConfCmd.OCSP_SOFT_FAIL)) {
                    rc = 1;
                } else if (name.equals(OpenSSLConfCmd.OCSP_TIMEOUT)) {
                    rc = 1;
                } else if (name.equals(OpenSSLConfCmd.OCSP_VERIFY_FLAGS)) {
                    rc = 1;
                } else {
                    openssl_h.ERR_clear_error();
                    String commandValue = "CipherString".equals(name) ? applyCipherPolicy(value) : value;
                    rc = SSL_CONF_cmd(state.confCtx, localArena.allocateFrom(name),
                            localArena.allocateFrom(commandValue));
                    String errorMessage = OpenSSLLibrary.getLastError();
                    if (rc <= 0 || errorMessage != null) {
                        log.error(sm.getString("opensslconf.commandError", name, value, errorMessage));
                        rc = 0;
                    }
                }
            } catch (Exception e) {
                log.error(sm.getString("opensslconf.applyFailed"), e);
                return false;
            }
            if (rc <= 0) {
                log.error(sm.getString("opensslconf.failedCommand", name, value, Integer.toString(rc)));
                result = false;
            } else if (log.isTraceEnabled()) {
                log.trace(sm.getString("opensslconf.resultCommand", name, value, Integer.toString(rc)));
            }
        }
        rc = SSL_CONF_CTX_finish(state.confCtx);
        if (rc <= 0) {
            log.error(sm.getString("opensslconf.finishFailed", Integer.toString(rc)));
            result = false;
        }
        if (!result) {
            log.error(sm.getString("opensslconf.applyFailed"));
        }
        return result;
    }

    /**
     * Set up the SSL_CTX.
     *
     * @param kms The key managers, which must include a {@code JSSEKeyManager} or another {@code X509KeyManager}
     * @param tms Must contain a TrustManager of the type {@code X509TrustManager}
     * @param sr  Is not used for this implementation.
     *
     * @throws KeyManagementException if an error occurs
     */
    @Override
    public void init(KeyManager[] kms, TrustManager[] tms, SecureRandom sr) throws KeyManagementException {
        if (destroyed) {
            throw new KeyManagementException(sm.getString("openssl.contextDestroyed"));
        }
        if (initialized) {
            log.warn(sm.getString("openssl.doubleInit"));
            return;
        }
        boolean success = true;
        Exception cause = null;
        long sslCtxAddress = state.sslCtx.address();
        try (var localArena = Arena.ofConfined()) {
            if (sslHostConfig.getInsecureRenegotiation()) {
                openssl_h_Compatibility.SSL_CTX_set_options(state.sslCtx, SSL_OP_ALLOW_UNSAFE_LEGACY_RENEGOTIATION());
            } else {
                openssl_h_Compatibility.SSL_CTX_clear_options(state.sslCtx, SSL_OP_ALLOW_UNSAFE_LEGACY_RENEGOTIATION());
            }

            // Use the server's cipher preference order
            if (sslHostConfig.getHonorCipherOrder()) {
                openssl_h_Compatibility.SSL_CTX_set_options(state.sslCtx, SSL_OP_CIPHER_SERVER_PREFERENCE());
            } else {
                openssl_h_Compatibility.SSL_CTX_clear_options(state.sslCtx, SSL_OP_CIPHER_SERVER_PREFERENCE());
            }

            // Disable compression if requested
            if (sslHostConfig.getDisableCompression()) {
                openssl_h_Compatibility.SSL_CTX_set_options(state.sslCtx, SSL_OP_NO_COMPRESSION());
            } else {
                openssl_h_Compatibility.SSL_CTX_clear_options(state.sslCtx, SSL_OP_NO_COMPRESSION());
            }

            // Disable TLS Session Tickets (RFC4507) to protect perfect forward secrecy
            if (sslHostConfig.getDisableSessionTickets()) {
                openssl_h_Compatibility.SSL_CTX_set_options(state.sslCtx, SSL_OP_NO_TICKET());
            } else {
                openssl_h_Compatibility.SSL_CTX_clear_options(state.sslCtx, SSL_OP_NO_TICKET());
            }

            boolean ciphersSet = false;
            String tls12Warning = null;
            String tls13Warning = null;
            if (minTlsVersion <= TLS1_2_VERSION()) {
                if (SSL_CTX_set_cipher_list(state.sslCtx,
                        localArena.allocateFrom(applyCipherPolicy(sslHostConfig.getCiphers()))) <= 0) {
                    tls12Warning = sm.getString("engine.failedCipherList", sslHostConfig.getCiphers());
                } else {
                    ciphersSet = true;
                }
            }
            if (maxTlsVersion >= TLS1_3_VERSION()) {
                try {
                    if (SSL_CTX_set_ciphersuites(state.sslCtx,
                            localArena.allocateFrom(sslHostConfig.getCipherSuites())) <= 0) {
                        tls13Warning = sm.getString("engine.failedCipherSuite", sslHostConfig.getCipherSuites());
                    } else {
                        ciphersSet = true;
                    }
                } catch (NoClassDefFoundError | UnsatisfiedLinkError e) {
                    // Ignore unavailable TLS 1.3 call, which might be compiled out sometimes on LibreSSL
                    tls13Warning = sm.getString("engine.failedCipherSuite", sslHostConfig.getCipherSuites());
                }
            }
            if (!ciphersSet) {
                if (tls12Warning != null) {
                    log.warn(tls12Warning);
                }
                if (tls13Warning != null) {
                    log.warn(tls13Warning);
                }
            }

            if (!sslHostConfig.isPreSharedKeyOnly()) {
                // If there is no certificate file must be using a KeyStore so a KeyManager is required.
                // If there is a certificate file a KeyManager is helpful but not strictly necessary.
                certificate.setCertificateKeyManager(
                        OpenSSLUtil.chooseKeyManager(kms, certificate.getCertificateFile() == null));

                if (!addCertificate(certificate, localArena)) {
                    String certificateName = certificate.getCertificateFile() == null ?
                            certificate.getCertificateKeyAliasOrDefault() : certificate.getCertificateFile();
                    throw new SSLException(sm.getString("openssl.errorLoadingCertificate", certificateName));
                }
            }

            // Client certificate verification
            int value = switch (sslHostConfig.getCertificateVerification()) {
                case NONE -> SSL_VERIFY_NONE();
                case OPTIONAL -> SSL_VERIFY_PEER();
                case OPTIONAL_NO_CA -> SSL_VERIFY_PEER();
                case REQUIRED -> SSL_VERIFY_PEER() | SSL_VERIFY_FAIL_IF_NO_PEER_CERT();
            };

            if (sslHostConfig.getCertificateVerification() == CertificateVerification.OPTIONAL_NO_CA ||
                    !sslHostConfig.getOcspEnabled()) {
                noOcspCheck = true;
            }
            ocspSoftFail = sslHostConfig.getOcspSoftFail();
            ocspTimeout = sslHostConfig.getOcspTimeout();
            ocspVerifyFlags = sslHostConfig.getOcspVerifyFlags();

            // Set int verify_callback(int preverify_ok, X509_STORE_CTX *x509_ctx) callback
            SSL_CTX_set_verify(state.sslCtx, value,
                    SSL_CTX_set_verify$callback.allocate(new OpenSSLEngine.VerifyCallback(), contextArena));

            // Trust and certificate verification (optional - may not be configured)
            if (tms != null) {
                // Client certificate verification based on custom trust managers
                x509TrustManager = chooseTrustManager(tms);
                SSL_CTX_set_cert_verify_callback(state.sslCtx, SSL_CTX_set_cert_verify_callback$cb
                        .allocate(new CertVerifyCallback(x509TrustManager, clientMode), contextArena), state.sslCtx);

                // Pass along the DER encoded certificates of the accepted client
                // certificate issuers, so that their subjects can be presented
                // by the server during the handshake to allow the client choosing
                // an acceptable certificate
                for (X509Certificate caCert : x509TrustManager.getAcceptedIssuers()) {
                    var rawCACertificate = localArena.allocateFrom(ValueLayout.JAVA_BYTE, caCert.getEncoded());
                    var rawCACertificatePointer = localArena.allocateFrom(ValueLayout.ADDRESS, rawCACertificate);
                    var x509CACert = d2i_X509(MemorySegment.NULL, rawCACertificatePointer, rawCACertificate.byteSize());
                    if (MemorySegment.NULL.equals(x509CACert)) {
                        logLastError("openssl.errorLoadingCertificate");
                    } else if (SSL_CTX_add_client_CA(state.sslCtx, x509CACert) <= 0) {
                        logLastError("openssl.errorAddingCertificate");
                    } else if (log.isDebugEnabled()) {
                        log.debug(sm.getString("openssl.addedClientCaCert", caCert.toString()));
                    }
                    X509_free(x509CACert);
                }
            } else if (sslHostConfig.getCaCertificateFile() != null || sslHostConfig.getCaCertificatePath() != null) {
                // Client certificate verification based on trusted CA files and dirs
                MemorySegment caCertificateFileNative = sslHostConfig.getCaCertificateFile() != null ?
                        localArena
                                .allocateFrom(SSLHostConfig.adjustRelativePath(sslHostConfig.getCaCertificateFile())) :
                        MemorySegment.NULL;
                MemorySegment caCertificatePathNative = sslHostConfig.getCaCertificatePath() != null ?
                        localArena
                                .allocateFrom(SSLHostConfig.adjustRelativePath(sslHostConfig.getCaCertificatePath())) :
                        MemorySegment.NULL;
                if (SSL_CTX_load_verify_locations(state.sslCtx, caCertificateFileNative,
                        caCertificatePathNative) <= 0) {
                    logLastError("openssl.errorConfiguringLocations");
                } else {
                    var caCerts = SSL_CTX_get_client_CA_list(state.sslCtx);
                    if (MemorySegment.NULL.equals(caCerts)) {
                        caCerts = SSL_load_client_CA_file(caCertificateFileNative);
                        if (!MemorySegment.NULL.equals(caCerts)) {
                            SSL_CTX_set_client_CA_list(state.sslCtx, caCerts);
                        }
                    } else {
                        // OpenSSL might crash here when passing null on some platforms
                        if (MemorySegment.NULL.equals(caCertificateFileNative) ||
                                (SSL_add_file_cert_subjects_to_stack(caCerts, caCertificateFileNative) <= 0)) {
                            caCerts = MemorySegment.NULL;
                        }
                    }
                    if (MemorySegment.NULL.equals(caCerts)) {
                        log.warn(sm.getString("openssl.noCACerts"));
                    }
                }
            }

            Set<SSLHostConfigPreSharedKey> psks = sslHostConfig.getPreSharedKeys();
            if (!psks.isEmpty()) {
                OpenSSLPreSharedKeySelector selector = OpenSSLPreSharedKeySelector.createDetached(psks);
                for (String protocol : sslHostConfig.getEnabledProtocols()) {
                    if (Constants.SSL_PROTO_TLSv1_2.equals(protocol) && clientMode) {
                        if (openssl_h_Compatibility.LIBRESSL) {
                            throw new SSLException(sm.getString("openssl.pskTls12Unsupported"));
                        }
                        SSL_CTX_set_psk_client_callback(state.sslCtx,
                                SSL_psk_client_cb_func.allocate(new PskClientCallback(selector), contextArena));
                    } else if (Constants.SSL_PROTO_TLSv1_3.equals(protocol) && clientMode) {
                        if (openssl_h_Compatibility.LIBRESSL || openssl_h_Compatibility.BORINGSSL) {
                            throw new SSLException(sm.getString("openssl.pskTls13Unsupported"));
                        }
                        SSL_CTX_set_psk_use_session_callback(state.sslCtx, SSL_psk_use_session_cb_func
                                .allocate(new PskUseSessionCallback(selector, sessionIdContext), contextArena));
                    } else if (Constants.SSL_PROTO_TLSv1_2.equals(protocol) && !clientMode) {
                        if (openssl_h_Compatibility.LIBRESSL) {
                            throw new SSLException(sm.getString("openssl.pskTls12Unsupported"));
                        }
                        SSL_CTX_set_psk_server_callback(state.sslCtx, SSL_psk_server_cb_func
                                .allocate(new PskServerCallback(selector), contextArena));
                    } else if (Constants.SSL_PROTO_TLSv1_3.equals(protocol) && !clientMode) {
                        if (openssl_h_Compatibility.LIBRESSL || openssl_h_Compatibility.BORINGSSL) {
                            throw new SSLException(sm.getString("openssl.pskTls13Unsupported"));
                        }
                        SSL_CTX_set_psk_find_session_callback(state.sslCtx, SSL_psk_find_session_cb_func
                                .allocate(new PskFindSessionCallback(selector, sessionIdContext), contextArena));
                    }
                }
            }

            if (negotiableProtocols != null && !negotiableProtocols.isEmpty()) {
                if (clientMode) {
                    setAlpnProtocols(negotiableProtocols);
                } else {
                    SSL_CTX_set_alpn_select_cb(state.sslCtx, SSL_CTX_set_alpn_select_cb$cb
                            .allocate(new ALPNSelectCallback(negotiableProtocols), contextArena), state.sslCtx);
                }
            }

            // Log any non fatal init errors
            String errMessage = OpenSSLLibrary.getLastError();
            while (errMessage != null) {
                log.info(sm.getString("openssl.errorInit", errMessage));
                errMessage = OpenSSLLibrary.getLastError();
            }

            OpenSSLConf openSslConf = sslHostConfig.getOpenSslConf();
            if (openSslConf != null && !MemorySegment.NULL.equals(state.confCtx)) {
                if (log.isTraceEnabled()) {
                    log.trace(sm.getString("openssl.checkConf"));
                }
                try {
                    if (!checkConf(openSslConf)) {
                        log.error(sm.getString("openssl.errCheckConf"));
                        throw new Exception(sm.getString("openssl.errCheckConf"));
                    }
                } catch (Exception e) {
                    throw new Exception(sm.getString("openssl.errCheckConf"), e);
                }
                if (log.isTraceEnabled()) {
                    log.trace(sm.getString("openssl.applyConf"));
                }
                try {
                    if (!applyConf(openSslConf)) {
                        log.error(sm.getString("openssl.errApplyConf"));
                        throw new SSLException(sm.getString("openssl.errApplyConf"));
                    }
                } catch (Exception e) {
                    throw new SSLException(sm.getString("openssl.errApplyConf"), e);
                }
                // Reconfigure the enabled protocols using both the version bounds and option bits
                long minProto = SSL_CTX_get_min_proto_version(state.sslCtx);
                long maxProto = SSL_CTX_get_max_proto_version(state.sslCtx);
                long opts = openssl_h_Compatibility.SSL_CTX_get_options(state.sslCtx);
                List<String> enabled = new ArrayList<>();
                // Seems like there is no way to explicitly disable SSLv2Hello
                // in OpenSSL so it is always enabled
                enabled.add(Constants.SSL_PROTO_SSLv2Hello);
                if (isProtocolEnabled(TLS1_VERSION(), minProto, maxProto, opts, SSL_OP_NO_TLSv1())) {
                    enabled.add(Constants.SSL_PROTO_TLSv1);
                }
                if (isProtocolEnabled(TLS1_1_VERSION(), minProto, maxProto, opts, SSL_OP_NO_TLSv1_1())) {
                    enabled.add(Constants.SSL_PROTO_TLSv1_1);
                }
                if (isProtocolEnabled(TLS1_2_VERSION(), minProto, maxProto, opts, SSL_OP_NO_TLSv1_2())) {
                    enabled.add(Constants.SSL_PROTO_TLSv1_2);
                }
                if (isProtocolEnabled(TLS1_3_VERSION(), minProto, maxProto, opts, SSL_OP_NO_TLSv1_3())) {
                    enabled.add(Constants.SSL_PROTO_TLSv1_3);
                }
                if (isProtocolEnabled(SSL3_VERSION(), minProto, maxProto, opts, SSL_OP_NO_SSLv3())) {
                    enabled.add(Constants.SSL_PROTO_SSLv3);
                }
                sslHostConfig.setEnabledProtocols(enabled.toArray(new String[0]));

                // Configure any cipher generation required by the final range, unless explicitly configured
                if (!hasCommand(openSslConf, "CipherString") && minProto <= TLS1_2_VERSION() &&
                        SSL_CTX_set_cipher_list(state.sslCtx,
                                localArena.allocateFrom(applyCipherPolicy(sslHostConfig.getCiphers()))) <= 0) {
                    log.warn(sm.getString("engine.failedCipherList", sslHostConfig.getCiphers()));
                }
                if (!hasCommand(openSslConf, "Ciphersuites") && maxProto >= TLS1_3_VERSION()) {
                    try {
                        if (SSL_CTX_set_ciphersuites(state.sslCtx,
                                localArena.allocateFrom(sslHostConfig.getCipherSuites())) <= 0) {
                            log.warn(sm.getString("engine.failedCipherSuite", sslHostConfig.getCipherSuites()));
                        }
                    } catch (NoClassDefFoundError | UnsatisfiedLinkError e) {
                        log.warn(sm.getString("engine.failedCipherSuite", sslHostConfig.getCipherSuites()));
                    }
                }
                sslHostConfig.setEnabledCiphers(getCiphers(state.sslCtx));
            }

            sessionContext = new OpenSSLSessionContext(this);
            // If client authentication is being used, OpenSSL requires that
            // this is set so always set it in case an app is configured to
            // require it
            sessionContext.setSessionIdContext(sessionIdContext);
            sslHostConfig.setOpenSslContext(Long.valueOf(state.sslCtx.address()));
            initialized = true;
        } catch (Exception e) {
            cause = e;
            success = false;
        }
        if (!success) {
            if (Long.valueOf(sslCtxAddress).equals(sslHostConfig.getOpenSslContext())) {
                sslHostConfig.setOpenSslContext(null);
            }
            sessionContext = null;
            initialized = false;
            destroy();
            throw new KeyManagementException(sm.getString("openssl.errorSSLCtxInit"), cause);
        }
    }


    /**
     * Returns the native SSL context.
     *
     * @return the native SSL context segment, owned by this context and not to be freed by the caller
     */
    public MemorySegment getSSLContext() {
        return state.sslCtx;
    }

    // DH *(*tmp_dh_callback)(SSL *ssl, int is_export, int keylength)
    private static class TmpDHCallback implements SSL_CTX_set_tmp_dh_callback$dh.Function {
        @Override
        public MemorySegment apply(MemorySegment ssl, int isExport, int keylength) {
            try {
                var pkey = SSL_get_privatekey(ssl);
                int type = (MemorySegment.NULL.equals(pkey)) ? EVP_PKEY_NONE() : EVP_PKEY_base_id(pkey);
                /*
                 * OpenSSL will call us with either keylen == 512 or keylen == 1024 (see the definition of
                 * SSL_EXPORT_PKEYLENGTH in ssl_locl.h). Adjust the DH parameter length according to the size of the RSA/DSA
                 * private key used for the current connection, and always use at least 1024-bit parameters. Note: This may
                 * cause interoperability issues with implementations which limit their DH support to 1024 bit - e.g. Java 7
                 * and earlier. In this case, SSLCertificateFile can be used to specify fixed 1024-bit DH parameters (with
                 * the effect that OpenSSL skips this callback).
                 */
                int keylen = 0;
                if (type == EVP_PKEY_RSA() || type == EVP_PKEY_DSA()) {
                    keylen = EVP_PKEY_bits(pkey);
                }
                for (int i = 0; i < OpenSSLLibrary.dhParameters.length; i++) {
                    if (OpenSSLLibrary.dhParameters[i] != null && keylen >= OpenSSLLibrary.dhParameters[i].min) {
                        return OpenSSLLibrary.dhParameters[i].dh;
                    }
                }
                return MemorySegment.NULL;
            } catch (Throwable t) {
                log.error(sm.getString("openssl.callbackError"), t);
                return MemorySegment.NULL;
            }
        }
    }

    // int SSL_callback_alpn_select_proto(SSL* ssl, const unsigned char **out, unsigned char *outlen,
    // const unsigned char *in, unsigned int inlen, void *arg)
    private static class ALPNSelectCallback implements SSL_CTX_set_alpn_select_cb$cb.Function {
        private final List<byte[]> negotiableProtocols;

        ALPNSelectCallback(List<byte[]> negotiableProtocols) {
            this.negotiableProtocols = negotiableProtocols;
        }

        @Override
        public int apply(MemorySegment ssl, MemorySegment out, MemorySegment outlen, MemorySegment in, int inlen,
                MemorySegment arg) {
            try (var localArena = Arena.ofConfined()) {
                MemorySegment inSeg = in.reinterpret(inlen, localArena, null);
                byte[] advertisedBytes = inSeg.toArray(ValueLayout.JAVA_BYTE);
                for (byte[] negotiableProtocolBytes : negotiableProtocols) {
                    int protocolStart = 0;
                    while (protocolStart < advertisedBytes.length) {
                        int protocolLength = advertisedBytes[protocolStart] & 0xFF;
                        protocolStart++;
                        if (protocolLength == 0 || protocolLength > advertisedBytes.length - protocolStart) {
                            return SSL_TLSEXT_ERR_NOACK();
                        }
                        if (Arrays.equals(advertisedBytes, protocolStart, protocolStart + protocolLength,
                                negotiableProtocolBytes, 0, negotiableProtocolBytes.length)) {
                            MemorySegment outSeg =
                                    out.reinterpret(ValueLayout.ADDRESS.byteSize(), localArena, null);
                            outSeg.set(ValueLayout.ADDRESS, 0, inSeg.asSlice(protocolStart));
                            MemorySegment outlenSeg =
                                    outlen.reinterpret(ValueLayout.JAVA_BYTE.byteSize(), localArena, null);
                            outlenSeg.set(ValueLayout.JAVA_BYTE, 0, (byte) negotiableProtocolBytes.length);
                            return SSL_TLSEXT_ERR_OK();
                        }
                        protocolStart += protocolLength;
                    }
                }
            } catch (Throwable t) {
                log.error(sm.getString("openssl.callbackError"), t);
            }
            return SSL_TLSEXT_ERR_NOACK();
        }
    }

    private static class PskServerCallback implements SSL_psk_server_cb_func.Function {

        private final OpenSSLPreSharedKeySelector selector;

        PskServerCallback(OpenSSLPreSharedKeySelector selector) {
            this.selector = selector;
        }

        @Override
        public int apply(MemorySegment ssl, MemorySegment identity, MemorySegment psk, int maxPskLength) {
            try {
                if (MemorySegment.NULL.equals(identity)) {
                    return 0;
                }
                byte[] key = selector.select(ssl.address(), identity.getString(0));
                if (key == null || key.length == 0 || key.length > maxPskLength) {
                    return 0;
                }
                try (var localArena = Arena.ofConfined()) {
                    psk.reinterpret(key.length, localArena, null).copyFrom(MemorySegment.ofArray(key));
                }
                return key.length;
            } catch (Throwable t) {
                log.error(sm.getString("openssl.callbackError"), t);
                return 0;
            }
        }
    }

    private static class PskClientCallback implements SSL_psk_client_cb_func.Function {

        private final OpenSSLPreSharedKeySelector selector;

        PskClientCallback(OpenSSLPreSharedKeySelector selector) {
            this.selector = selector;
        }

        @Override
        public int apply(MemorySegment ssl, MemorySegment hint, MemorySegment identity, int maxIdentityLength,
                MemorySegment psk, int maxPskLength) {
            try {
                String[] selectedIdentity = new String[1];
                byte[] key = selector.selectClient(ssl.address(), selectedIdentity);
                if (key == null || selectedIdentity[0] == null) {
                    return 0;
                }
                byte[] identityBytes = selectedIdentity[0].getBytes(StandardCharsets.UTF_8);
                if (key.length == 0 || key.length > maxPskLength || identityBytes.length + 1 > maxIdentityLength) {
                    return 0;
                }
                try (var localArena = Arena.ofConfined()) {
                    MemorySegment identitySegment = identity.reinterpret(identityBytes.length + 1, localArena, null);
                    identitySegment.copyFrom(localArena.allocateFrom(selectedIdentity[0]));
                    psk.reinterpret(key.length, localArena, null).copyFrom(MemorySegment.ofArray(key));
                }
                return key.length;
            } catch (Throwable t) {
                log.error(sm.getString("openssl.callbackError"), t);
                return 0;
            }
        }
    }

    private static class PskFindSessionCallback implements SSL_psk_find_session_cb_func.Function {

        private final OpenSSLPreSharedKeySelector selector;
        // OpenSSL rejects the session unless it has the session ID context that is configured for the SSL context
        private final byte[] sessionIdContext;

        PskFindSessionCallback(OpenSSLPreSharedKeySelector selector, byte[] sessionIdContext) {
            this.selector = selector;
            this.sessionIdContext = sessionIdContext;
        }

        @Override
        public int apply(MemorySegment ssl, MemorySegment identity, long identityLength, MemorySegment sessionPointer) {
            try (var localArena = Arena.ofConfined()) {
                MemorySegment sessionPointerSegment =
                        sessionPointer.reinterpret(ValueLayout.ADDRESS.byteSize(), localArena, null);
                sessionPointerSegment.set(ValueLayout.ADDRESS, 0, MemorySegment.NULL);
                if (MemorySegment.NULL.equals(identity) || identityLength < 0 || identityLength > Integer.MAX_VALUE) {
                    return 0;
                }

                byte[] identityBytes =
                        identity.reinterpret(identityLength, localArena, null).toArray(ValueLayout.JAVA_BYTE);
                int[] cipherSuite = new int[1];
                byte[] key = selector.select(ssl.address(), identityBytes, cipherSuite);
                if (key == null) {
                    return 1;
                }
                if (key.length == 0 || cipherSuite[0] <= 0 || cipherSuite[0] > 0xFFFF) {
                    return 0;
                }

                byte[] cipherId = new byte[] { (byte) (cipherSuite[0] >> 8), (byte) cipherSuite[0] };
                MemorySegment cipher =
                        SSL_CIPHER_find(ssl, localArena.allocateFrom(ValueLayout.JAVA_BYTE, cipherId));
                if (MemorySegment.NULL.equals(cipher)
                        || !Constants.SSL_PROTO_TLSv1_3.equals(SSL_CIPHER_get_version(cipher).getString(0))) {
                    return 0;
                }

                MemorySegment session = SSL_SESSION_new();
                if (MemorySegment.NULL.equals(session)) {
                    return 0;
                }
                boolean success = false;
                try {
                    MemorySegment keySegment = localArena.allocateFrom(ValueLayout.JAVA_BYTE, key);
                    try {
                        MemorySegment sidCtxSegment =
                                localArena.allocateFrom(ValueLayout.JAVA_BYTE, sessionIdContext);
                        if (SSL_SESSION_set1_master_key(session, keySegment, key.length) == 0 ||
                                SSL_SESSION_set_cipher(session, cipher) == 0 ||
                                SSL_SESSION_set_protocol_version(session, TLS1_3_VERSION()) == 0 ||
                                SSL_SESSION_set1_id_context(session, sidCtxSegment, sessionIdContext.length) == 0) {
                            return 0;
                        }
                    } finally {
                        keySegment.fill((byte) 0);
                    }
                    sessionPointerSegment.set(ValueLayout.ADDRESS, 0, session);
                    success = true;
                    return 1;
                } finally {
                    if (!success) {
                        SSL_SESSION_free(session);
                    }
                }
            }
        }
    }

    private static class PskUseSessionCallback implements SSL_psk_use_session_cb_func.Function {

        private final OpenSSLPreSharedKeySelector selector;
        // OpenSSL rejects the session unless it has the session ID context that is configured for the SSL context
        private final byte[] sessionIdContext;
        private final Arena identityArena = Arena.ofAuto();
        private final Map<String,ClientIdentity> identities = new ConcurrentHashMap<>();

        PskUseSessionCallback(OpenSSLPreSharedKeySelector selector, byte[] sessionIdContext) {
            this.selector = selector;
            this.sessionIdContext = sessionIdContext;
        }

        @Override
        public int apply(MemorySegment ssl, MemorySegment md, MemorySegment identity, MemorySegment identityLength,
                MemorySegment sessionPointer) {
            try (var localArena = Arena.ofConfined()) {
                MemorySegment sessionPointerSegment =
                        sessionPointer.reinterpret(ValueLayout.ADDRESS.byteSize(), localArena, null);
                sessionPointerSegment.set(ValueLayout.ADDRESS, 0, MemorySegment.NULL);
                identity.reinterpret(ValueLayout.ADDRESS.byteSize(), localArena, null)
                        .set(ValueLayout.ADDRESS, 0, MemorySegment.NULL);
                setIdentityLength(identityLength.reinterpret(ValueLayout.ADDRESS.byteSize(), localArena, null), 0);

                String[] selectedIdentity = new String[1];
                int[] cipherSuite = new int[1];
                byte[] key = selector.selectClient(ssl.address(), selectedIdentity, cipherSuite);
                if (key == null || selectedIdentity[0] == null) {
                    return 1;
                }
                if (key.length == 0 || cipherSuite[0] <= 0 || cipherSuite[0] > 0xFFFF) {
                    return 0;
                }

                byte[] cipherId = new byte[] { (byte) (cipherSuite[0] >> 8), (byte) cipherSuite[0] };
                MemorySegment cipher =
                        SSL_CIPHER_find(ssl, localArena.allocateFrom(ValueLayout.JAVA_BYTE, cipherId));
                if (MemorySegment.NULL.equals(cipher)
                        || !Constants.SSL_PROTO_TLSv1_3.equals(SSL_CIPHER_get_version(cipher).getString(0))) {
                    return 0;
                }
                if (!isPskDigestCompatible(cipher, md)) {
                    // Ignore an incompatible PSK so OpenSSL can try another PSK or a full handshake.
                    return 1;
                }

                MemorySegment session = SSL_SESSION_new();
                if (MemorySegment.NULL.equals(session)) {
                    return 0;
                }
                boolean success = false;
                try {
                    MemorySegment keySegment = localArena.allocateFrom(ValueLayout.JAVA_BYTE, key);
                    try {
                        MemorySegment sidCtxSegment =
                                localArena.allocateFrom(ValueLayout.JAVA_BYTE, sessionIdContext);
                        if (SSL_SESSION_set1_master_key(session, keySegment, key.length) == 0 ||
                                SSL_SESSION_set_cipher(session, cipher) == 0 ||
                                SSL_SESSION_set_protocol_version(session, TLS1_3_VERSION()) == 0 ||
                                SSL_SESSION_set1_id_context(session, sidCtxSegment, sessionIdContext.length) == 0) {
                            return 0;
                        }
                    } finally {
                        keySegment.fill((byte) 0);
                    }

                    ClientIdentity clientIdentity =
                            identities.computeIfAbsent(selectedIdentity[0], this::createIdentity);
                    identity.reinterpret(ValueLayout.ADDRESS.byteSize(), localArena, null)
                            .set(ValueLayout.ADDRESS, 0, clientIdentity.value());
                    setIdentityLength(identityLength.reinterpret(ValueLayout.ADDRESS.byteSize(), localArena, null),
                            clientIdentity.length());
                    sessionPointerSegment.set(ValueLayout.ADDRESS, 0, session);
                    success = true;
                    return 1;
                } finally {
                    if (!success) {
                        SSL_SESSION_free(session);
                    }
                }
            } catch (Throwable t) {
                log.error(sm.getString("openssl.callbackError"), t);
                return 0;
            }
        }

        private ClientIdentity createIdentity(String identity) {
            byte[] bytes = identity.getBytes(StandardCharsets.UTF_8);
            return new ClientIdentity(identityArena.allocateFrom(identity), bytes.length);
        }
    }

    private record ClientIdentity(MemorySegment value, long length) {
    }


    private static class CertVerifyCallback implements SSL_CTX_set_cert_verify_callback$cb.Function {
        private final X509TrustManager x509TrustManager;
        private final boolean clientMode;

        CertVerifyCallback(X509TrustManager x509TrustManager, boolean clientMode) {
            this.x509TrustManager = x509TrustManager;
            this.clientMode = clientMode;
        }

        @Override
        public int apply(MemorySegment x509_ctx, MemorySegment param) {
            try {
                return verify(x509_ctx, param);
            } catch (Throwable t) {
                log.error(sm.getString("openssl.callbackError"), t);
                return 0;
            }
        }


        private int verify(MemorySegment x509_ctx, MemorySegment param) {
            if (log.isTraceEnabled()) {
                log.trace("Certificate verification");
            }
            if (MemorySegment.NULL.equals(param)) {
                return 0;
            }
            try (var localArena = Arena.ofConfined()) {
                MemorySegment ssl = X509_STORE_CTX_get_ex_data(x509_ctx, SSL_get_ex_data_X509_STORE_CTX_idx());
                MemorySegment /* STACK_OF(X509) */ sk = X509_STORE_CTX_get0_untrusted(x509_ctx);
                if (MemorySegment.NULL.equals(sk)) {
                    return 0;
                }
                int len = openssl_h_Compatibility.OPENSSL_sk_num(sk);
                byte[][] certificateChain = new byte[len][];
                if (!OpenSSLLibrary.populateCertificateChain(localArena, sk, certificateChain)) {
                    return 0;
                }
                MemorySegment cipher = SSL_get_current_cipher(ssl);
                String authMethod = (MemorySegment.NULL.equals(cipher)) ? "UNKNOWN" :
                        getCipherAuthenticationMethod(SSL_CIPHER_get_auth_nid(cipher), SSL_CIPHER_get_kx_nid(cipher));
                X509Certificate[] peerCerts = certificates(certificateChain);
                checkTrusted(x509TrustManager, clientMode, peerCerts, authMethod);
                OpenSSLEngine.markPostHandshakeAuthComplete(ssl);
                return 1;
            } catch (Throwable t) {
                log.error(sm.getString("openssl.certificateVerificationFailed"), t);
            }
            return 0;
        }
    }

    // Key exchange and authentication NIDs. The values are hard-coded since
    // these OpenSSL constants are macros that are not present in the
    // generated bindings. They are defined in OpenSSL's obj_mac.h.
    private static final int NID_kx_rsa = 1037;
    private static final int NID_kx_ecdhe = 1038;
    private static final int NID_kx_dhe = 1039;

    private static final int NID_auth_rsa = 1046;
    private static final int NID_auth_ecdsa = 1047;
    private static final int NID_auth_dss = 1049;
    private static final int NID_auth_null = 1053;

    private static final String SSL_TXT_RSA = "RSA";
    private static final String SSL_TXT_DH = "DH";
    private static final String SSL_TXT_DSS = "DSS";
    private static final String SSL_TXT_ECDH = "ECDH";
    private static final String SSL_TXT_ECDSA = "ECDSA";

    private static void setIdentityLength(MemorySegment segment, long length) {
        if (ValueLayout.ADDRESS.byteSize() == ValueLayout.JAVA_LONG.byteSize()) {
            segment.set(ValueLayout.JAVA_LONG, 0, length);
        } else {
            segment.set(ValueLayout.JAVA_INT, 0, (int) length);
        }
    }


    static boolean isPskDigestCompatible(MemorySegment cipher, MemorySegment md) {
        return MemorySegment.NULL.equals(md) ||
                SSL_CIPHER_get_handshake_digest(cipher).address() == md.address();
    }


    static void checkTrusted(X509TrustManager trustManager, boolean clientMode, X509Certificate[] chain,
            String authMethod) throws CertificateException {
        if (clientMode) {
            trustManager.checkServerTrusted(chain, authMethod);
        } else {
            trustManager.checkClientTrusted(chain, authMethod);
        }
    }


    private static String getCipherAuthenticationMethod(int auth, int kx) {
        // Match the JNI authentication-method mapping, including UNKNOWN for unsupported combinations.
        return switch (kx) {
            case NID_kx_rsa -> SSL_TXT_RSA;
            case NID_kx_dhe -> switch (auth) {
                case NID_auth_dss -> "DHE_" + SSL_TXT_DSS;
                case NID_auth_rsa -> "DHE_" + SSL_TXT_RSA;
                case NID_auth_null -> SSL_TXT_DH + "_anon";
                default -> "UNKNOWN";
            };
            case NID_kx_ecdhe -> switch (auth) {
                case NID_auth_ecdsa -> "ECDHE_" + SSL_TXT_ECDSA;
                case NID_auth_rsa -> "ECDHE_" + SSL_TXT_RSA;
                case NID_auth_null -> SSL_TXT_ECDH + "_anon";
                default -> "UNKNOWN";
            };
            default -> "UNKNOWN";
        };
    }

    private static class PasswordCallback implements pem_password_cb.Function {
        private final String callbackPassword;

        PasswordCallback(String callbackPassword) {
            this.callbackPassword = callbackPassword;
        }

        @Override
        public int apply(MemorySegment /* char **/ buf, int bufsiz, int verify, MemorySegment /* void **/ cb) {
            try {
                if (log.isTraceEnabled()) {
                    log.trace("Return password for certificate");
                }
                if (callbackPassword != null && !callbackPassword.isEmpty()) {
                    try (var localArena = Arena.ofConfined()) {
                        MemorySegment callbackPasswordNative = localArena.allocateFrom(callbackPassword);
                        if (callbackPasswordNative.byteSize() > bufsiz) {
                            log.error(sm.getString("openssl.passwordTooLong"));
                        } else {
                            MemorySegment bufSegment = buf.reinterpret(bufsiz, localArena, null);
                            bufSegment.copyFrom(callbackPasswordNative);
                            // OpenSSL expects the password length excluding the NUL terminator.
                            return (int) callbackPasswordNative.byteSize() - 1;
                        }
                    }
                }
            } catch (Throwable t) {
                log.error(sm.getString("openssl.callbackError"), t);
            }
            return 0;
        }
    }


    /**
     * Loads and applies a certificate and its private key to the SSL context.
     *
     * @param certificate the certificate configuration
     * @param localArena the arena used for temporary native allocations
     *
     * @return {@code true} if loading and applying succeeded, {@code false} otherwise
     *
     * @throws Exception if an error occurs
     */
    public boolean addCertificate(SSLHostConfigCertificate certificate, Arena localArena) throws Exception {
        if (certificate.getCertificateFile() != null) {
            // Pick right key password
            String keyPassToUse;
            String keyPass = certificate.getCertificateKeyPassword();
            if (keyPass == null) {
                keyPass = certificate.getCertificateKeystorePassword();
            }
            String keyPassFile = certificate.getCertificateKeyPasswordFile();
            if (keyPassFile == null) {
                keyPassFile = certificate.getCertificateKeystorePasswordFile();
            }
            if (keyPassFile != null) {
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(ConfigFileLoader.getSource().getResource(keyPassFile).getInputStream(),
                                StandardCharsets.UTF_8))) {
                    keyPassToUse = reader.readLine();
                } catch (IOException ioe) {
                    log.error(sm.getString("openssl.errorLoadingPassword", keyPassFile), ioe);
                    return false;
                }
            } else {
                keyPassToUse = keyPass;
            }
            // Set certificate
            byte[] certificateFileBytes;
            try (Resource resource = ConfigFileLoader.getSource().getResource(certificate.getCertificateFile())) {
                certificateFileBytes = resource.getInputStream().readAllBytes();
            } catch (IOException ioe) {
                log.error(sm.getString("openssl.errorLoadingCertificate", certificate.getCertificateFile()), ioe);
                return false;
            }
            MemorySegment certificateFileBytesNative =
                    localArena.allocateFrom(ValueLayout.JAVA_BYTE, certificateFileBytes);
            MemorySegment certificateBIO = BIO_new(BIO_s_mem());
            try {
                if (BIO_write(certificateBIO, certificateFileBytesNative, certificateFileBytes.length) <= 0) {
                    log.error(sm.getString("openssl.errorLoadingCertificateWithError", certificate.getCertificateFile(),
                            OpenSSLLibrary.getLastError()));
                    return false;
                }
                MemorySegment cert;
                MemorySegment key;
                if (certificate.getCertificateFile().endsWith(".pkcs12")) {
                    // Load pkcs12
                    MemorySegment p12 = d2i_PKCS12_bio(certificateBIO, MemorySegment.NULL);
                    if (MemorySegment.NULL.equals(p12)) {
                        log.error(sm.getString("openssl.errorLoadingCertificateWithError",
                                certificate.getCertificateFile(), OpenSSLLibrary.getLastError()));
                        return false;
                    }
                    MemorySegment passwordAddress = MemorySegment.NULL;
                    int passwordLength = 0;
                    if (keyPassToUse != null && !keyPassToUse.isEmpty()) {
                        passwordAddress = localArena.allocateFrom(keyPassToUse);
                        passwordLength = (int) (passwordAddress.byteSize() - 1);
                    }
                    if (PKCS12_verify_mac(p12, passwordAddress, passwordLength) <= 0) {
                        // Bad password
                        log.error(sm.getString("openssl.errorLoadingCertificateWithError",
                                certificate.getCertificateFile(), OpenSSLLibrary.getLastError()));
                        PKCS12_free(p12);
                        return false;
                    }
                    MemorySegment certPointer = localArena.allocate(ValueLayout.ADDRESS);
                    MemorySegment keyPointer = localArena.allocate(ValueLayout.ADDRESS);
                    if (PKCS12_parse(p12, passwordAddress, keyPointer, certPointer, MemorySegment.NULL) <= 0) {
                        log.error(sm.getString("openssl.errorLoadingCertificateWithError",
                                certificate.getCertificateFile(), OpenSSLLibrary.getLastError()));
                        PKCS12_free(p12);
                        return false;
                    }
                    PKCS12_free(p12);
                    cert = certPointer.get(ValueLayout.ADDRESS, 0);
                    key = keyPointer.get(ValueLayout.ADDRESS, 0);
                } else {
                    String certificateKeyFileName =
                            (certificate.getCertificateKeyFile() == null) ? certificate.getCertificateFile() :
                                    certificate.getCertificateKeyFile();
                    // Load key
                    byte[] certificateKeyFileBytes;
                    try (Resource resource = ConfigFileLoader.getSource().getResource(certificateKeyFileName)) {
                        certificateKeyFileBytes = resource.getInputStream().readAllBytes();
                    } catch (IOException ioe) {
                        log.error(sm.getString("openssl.errorLoadingCertificate", certificateKeyFileName), ioe);
                        return false;
                    }
                    MemorySegment certificateKeyFileBytesNative =
                            localArena.allocateFrom(ValueLayout.JAVA_BYTE, certificateKeyFileBytes);
                    MemorySegment keyBIO = BIO_new(BIO_s_mem());
                    try {
                        if (BIO_write(keyBIO, certificateKeyFileBytesNative, certificateKeyFileBytes.length) <= 0) {
                            log.error(sm.getString("openssl.errorLoadingCertificateWithError", certificateKeyFileName,
                                    OpenSSLLibrary.getLastError()));
                            return false;
                        }
                        key = MemorySegment.NULL;
                        for (int i = 0; i < 3; i++) {
                            key = PEM_read_bio_PrivateKey(keyBIO, MemorySegment.NULL,
                                    pem_password_cb.allocate(new PasswordCallback(keyPassToUse), contextArena),
                                    MemorySegment.NULL);
                            if (!MemorySegment.NULL.equals(key)) {
                                break;
                            }
                            BIO_reset(keyBIO);
                        }
                    } finally {
                        BIO_free(keyBIO);
                    }
                    if (MemorySegment.NULL.equals(key)) {
                        if (!MemorySegment.NULL.equals(OpenSSLLibrary.enginePointer)) {
                            // This needs a real file
                            key = ENGINE_load_private_key(OpenSSLLibrary.enginePointer,
                                    localArena.allocateFrom(SSLHostConfig.adjustRelativePath(certificateKeyFileName)),
                                    MemorySegment.NULL, MemorySegment.NULL);
                        }
                    }
                    if (MemorySegment.NULL.equals(key)) {
                        log.error(sm.getString("openssl.errorLoadingCertificateWithError", certificateKeyFileName,
                                OpenSSLLibrary.getLastError()));
                        return false;
                    }
                    // Load certificate
                    cert = PEM_read_bio_X509_AUX(certificateBIO, MemorySegment.NULL,
                            pem_password_cb.allocate(new PasswordCallback(keyPassToUse), contextArena),
                            MemorySegment.NULL);
                    if (MemorySegment.NULL.equals(cert) &&
                            // EOF is accepted, then try again
                            ((ERR_peek_last_error() & ERR_REASON_MASK()) == PEM_R_NO_START_LINE())) {
                        ERR_clear_error();
                        BIO_reset(certificateBIO);
                        cert = d2i_X509_bio(certificateBIO, MemorySegment.NULL);
                    }
                    if (MemorySegment.NULL.equals(cert)) {
                        log.error(sm.getString("openssl.errorLoadingCertificateWithError",
                                certificate.getCertificateFile(), OpenSSLLibrary.getLastError()));
                        EVP_PKEY_free(key);
                        return false;
                    }
                }
                if (SSL_CTX_use_certificate(state.sslCtx, cert) <= 0) {
                    logLastError("openssl.errorLoadingCertificate");
                    EVP_PKEY_free(key);
                    X509_free(cert);
                    return false;
                }
                X509_free(cert);
                if (SSL_CTX_use_PrivateKey(state.sslCtx, key) <= 0) {
                    logLastError("openssl.errorLoadingPrivateKey");
                    EVP_PKEY_free(key);
                    return false;
                }
                EVP_PKEY_free(key);
                if (SSL_CTX_check_private_key(state.sslCtx) <= 0) {
                    logLastError("openssl.errorPrivateKeyCheck");
                    return false;
                }
                // Try to read DH parameters from the SSLCertificateFile
                if (certificate.getType() == Type.RSA) {
                    BIO_reset(certificateBIO);
                    if (!openssl_h_Compatibility.BORINGSSL) {
                        if (!openssl_h_Compatibility.OPENSSL3) {
                            var dh = PEM_read_bio_DHparams(certificateBIO, MemorySegment.NULL, MemorySegment.NULL,
                                    MemorySegment.NULL);
                            if (!MemorySegment.NULL.equals(dh)) {
                                SSL_CTX_set_tmp_dh(state.sslCtx, dh);
                                DH_free(dh);
                            }
                        } else {
                            var pkey = PEM_read_bio_Parameters(certificateBIO, MemorySegment.NULL);
                            if (!MemorySegment.NULL.equals(pkey)) {
                                int numBits = EVP_PKEY_get_bits(pkey);
                                if (SSL_CTX_set0_tmp_dh_pkey(state.sslCtx, pkey) <= 0) {
                                    EVP_PKEY_free(pkey);
                                } else {
                                    log.debug(sm.getString("openssl.setCustomDHParameters", Integer.valueOf(numBits),
                                            certificate.getCertificateFile()));
                                }
                            } else {
                                String errMessage = OpenSSLLibrary.getLastError();
                                if (errMessage != null) {
                                    log.debug(sm.getString("openssl.errorReadingPEMParameters", errMessage,
                                            certificate.getCertificateFile()));
                                }
                                SSL_CTX_set_dh_auto(state.sslCtx, 1);
                            }
                        }
                    }
                }
                // Similarly, try to read the ECDH curve name from SSLCertificateFile...
                BIO_reset(certificateBIO);
                if (!openssl_h_Compatibility.BORINGSSL) {
                    if (!openssl_h_Compatibility.OPENSSL3) {
                        var ecparams = PEM_read_bio_ECPKParameters(certificateBIO, MemorySegment.NULL,
                                MemorySegment.NULL, MemorySegment.NULL);
                        if (!MemorySegment.NULL.equals(ecparams)) {
                            int nid = EC_GROUP_get_curve_name(ecparams);
                            var eckey = EC_KEY_new_by_curve_name(nid);
                            SSL_CTX_set_tmp_ecdh(state.sslCtx, eckey);
                            EC_KEY_free(eckey);
                            EC_GROUP_free(ecparams);
                        }
                        // Set callback for DH parameters
                        SSL_CTX_set_tmp_dh_callback(state.sslCtx,
                                SSL_CTX_set_tmp_dh_callback$dh.allocate(new TmpDHCallback(), contextArena));
                    } else {
                        var ecparams = PEM_ASN1_read_bio(d2i_ECPKParameters$SYMBOL(), PEM_STRING_ECPARAMETERS(),
                                certificateBIO, MemorySegment.NULL, MemorySegment.NULL, MemorySegment.NULL);
                        if (!MemorySegment.NULL.equals(ecparams)) {
                            int curveNid = EC_GROUP_get_curve_name(ecparams);
                            var curveNidAddress = localArena.allocateFrom(ValueLayout.JAVA_INT, curveNid);
                            if (SSL_CTX_set1_groups(state.sslCtx, curveNidAddress, 1) <= 0) {
                                curveNid = 0;
                            }
                            if (log.isDebugEnabled()) {
                                log.debug(sm.getString("openssl.setECDHCurve", Integer.valueOf(curveNid),
                                        certificate.getCertificateFile()));
                            }
                            EC_GROUP_free(ecparams);
                        }
                    }
                }
                // Set certificate chain file
                if (certificate.getCertificateChainFile() != null) {
                    byte[] certificateChainBytes;
                    try (Resource resource =
                            ConfigFileLoader.getSource().getResource(certificate.getCertificateChainFile())) {
                        certificateChainBytes = resource.getInputStream().readAllBytes();
                    } catch (IOException ioe) {
                        log.error(
                                sm.getString("openssl.errorLoadingCertificate", certificate.getCertificateChainFile()),
                                ioe);
                        return false;
                    }
                    MemorySegment certificateChainBytesNative =
                            localArena.allocateFrom(ValueLayout.JAVA_BYTE, certificateChainBytes);
                    MemorySegment certificateChainBIO = BIO_new(BIO_s_mem());
                    try {
                        if (BIO_write(certificateChainBIO, certificateChainBytesNative,
                                certificateChainBytes.length) <= 0) {
                            log.error(sm.getString("openssl.errorLoadingCertificateWithError",
                                    certificate.getCertificateChainFile(), OpenSSLLibrary.getLastError()));
                            return false;
                        }
                        MemorySegment certChainEntry = PEM_read_bio_X509_AUX(certificateChainBIO, MemorySegment.NULL,
                                MemorySegment.NULL, MemorySegment.NULL);
                        while (!MemorySegment.NULL.equals(certChainEntry)) {
                            if (SSL_CTX_add0_chain_cert(state.sslCtx, certChainEntry) <= 0) {
                                log.error(sm.getString("openssl.errorLoadingCertificateWithError",
                                        certificate.getCertificateChainFile(), OpenSSLLibrary.getLastError()));
                                X509_free(certChainEntry);
                            }
                            certChainEntry = PEM_read_bio_X509_AUX(certificateChainBIO, MemorySegment.NULL,
                                    MemorySegment.NULL, MemorySegment.NULL);
                        }
                        // EOF is accepted, otherwise log an error
                        if ((ERR_peek_last_error() & ERR_REASON_MASK()) == PEM_R_NO_START_LINE()) {
                            ERR_clear_error();
                        } else {
                            log.error(sm.getString("openssl.errorLoadingCertificateWithError",
                                    certificate.getCertificateChainFile(), OpenSSLLibrary.getLastError()));
                        }
                    } finally {
                        BIO_free(certificateChainBIO);
                    }
                }
            } finally {
                BIO_free(certificateBIO);
            }
        } else {
            X509KeyManager x509KeyManager = certificate.getCertificateKeyManager();
            String alias = getServedAlias(certificate);
            X509Certificate[] chain = x509KeyManager.getCertificateChain(alias);
            PrivateKey javaKey = x509KeyManager.getPrivateKey(alias);
            if (javaKey == null || javaKey.getEncoded() == null || chain == null || chain.length == 0) {
                // No native error will have been raised so identify the alias that could not be loaded
                log.error(sm.getString("openssl.errorLoadingCertificate", alias));
                return false;
            }
            String encodedKey = BEGIN_KEY + Base64.getMimeEncoder(64, new byte[] { '\n' })
                    .encodeToString(javaKey.getEncoded()) + END_KEY;
            var rawCertificate = localArena.allocateFrom(ValueLayout.JAVA_BYTE, chain[0].getEncoded());
            var rawCertificatePointer = localArena.allocateFrom(ValueLayout.ADDRESS, rawCertificate);
            var rawKey = localArena.allocateFrom(ValueLayout.JAVA_BYTE, encodedKey.getBytes(StandardCharsets.US_ASCII));
            var x509cert = d2i_X509(MemorySegment.NULL, rawCertificatePointer, rawCertificate.byteSize());
            if (MemorySegment.NULL.equals(x509cert)) {
                logLastError("openssl.errorLoadingCertificate");
                return false;
            }
            MemorySegment keyBIO = BIO_new(BIO_s_mem());
            try {
                BIO_write(keyBIO, rawKey, (int) rawKey.byteSize());
                MemorySegment privateKeyAddress =
                        PEM_read_bio_PrivateKey(keyBIO, MemorySegment.NULL, MemorySegment.NULL, MemorySegment.NULL);
                if (MemorySegment.NULL.equals(privateKeyAddress)) {
                    logLastError("openssl.errorLoadingPrivateKey");
                    X509_free(x509cert);
                    return false;
                }
                if (SSL_CTX_use_certificate(state.sslCtx, x509cert) <= 0) {
                    logLastError("openssl.errorLoadingCertificate");
                    EVP_PKEY_free(privateKeyAddress);
                    X509_free(x509cert);
                    return false;
                }
                X509_free(x509cert);
                if (SSL_CTX_use_PrivateKey(state.sslCtx, privateKeyAddress) <= 0) {
                    logLastError("openssl.errorLoadingPrivateKey");
                    EVP_PKEY_free(privateKeyAddress);
                    return false;
                }
                EVP_PKEY_free(privateKeyAddress);
                if (SSL_CTX_check_private_key(state.sslCtx) <= 0) {
                    logLastError("openssl.errorPrivateKeyCheck");
                    return false;
                }
                if (!openssl_h_Compatibility.OPENSSL3) {
                    SSL_CTX_set_tmp_dh_callback(state.sslCtx,
                            SSL_CTX_set_tmp_dh_callback$dh.allocate(new TmpDHCallback(), contextArena));
                } else {
                    BIO_reset(keyBIO);
                    var pkey = PEM_read_bio_Parameters(keyBIO, MemorySegment.NULL);
                    if (!MemorySegment.NULL.equals(pkey)) {
                        int numBits = EVP_PKEY_get_bits(pkey);
                        if (SSL_CTX_set0_tmp_dh_pkey(state.sslCtx, pkey) <= 0) {
                            EVP_PKEY_free(pkey);
                        } else {
                            log.debug(sm.getString("openssl.setCustomDHParameters", Integer.valueOf(numBits),
                                    x509KeyManager.toString()));
                        }
                    } else {
                        String errMessage = OpenSSLLibrary.getLastError();
                        if (errMessage != null) {
                            log.debug(sm.getString("openssl.errorReadingPEMParameters", errMessage,
                                    x509KeyManager.toString()));
                        }
                        SSL_CTX_set_dh_auto(state.sslCtx, 1);
                    }
                }
                for (int i = 1; i < chain.length; i++) {
                    var rawCertificateChain = localArena.allocateFrom(ValueLayout.JAVA_BYTE, chain[i].getEncoded());
                    var rawCertificateChainPointer = localArena.allocateFrom(ValueLayout.ADDRESS, rawCertificateChain);
                    var x509certChain =
                            d2i_X509(MemorySegment.NULL, rawCertificateChainPointer, rawCertificateChain.byteSize());
                    if (MemorySegment.NULL.equals(x509certChain)) {
                        logLastError("openssl.errorLoadingCertificate");
                        return false;
                    }
                    if (SSL_CTX_add0_chain_cert(state.sslCtx, x509certChain) <= 0) {
                        logLastError("openssl.errorAddingCertificate");
                        X509_free(x509certChain);
                        return false;
                    }
                }
            } finally {
                BIO_free(keyBIO);
            }
        }
        boolean crlPresent = false;
        MemorySegment certificateStore = SSL_CTX_get_cert_store(state.sslCtx);
        if (sslHostConfig.getCertificateRevocationListFile() != null) {
            MemorySegment x509Lookup = X509_STORE_add_lookup(certificateStore, X509_LOOKUP_file());
            if (MemorySegment.NULL.equals(x509Lookup)) {
                throw new IllegalArgumentException(sm.getString(
                        "openssl.errorLoadingCertificateRevocationListWithError",
                        sslHostConfig.getCertificateRevocationListFile(), OpenSSLLibrary.getLastError()));
            }
            var certificateRevocationListFileNative = localArena.allocateFrom(
                    SSLHostConfig.adjustRelativePath(sslHostConfig.getCertificateRevocationListFile()));
            if (X509_LOOKUP_load_file(x509Lookup, certificateRevocationListFileNative,
                    X509_FILETYPE_PEM()) <= 0) {
                throw new IllegalArgumentException(sm.getString(
                        "openssl.errorLoadingCertificateRevocationListWithError",
                        sslHostConfig.getCertificateRevocationListFile(), OpenSSLLibrary.getLastError()));
            }
            crlPresent = true;
        }
        if (sslHostConfig.getCertificateRevocationListPath() != null) {
            MemorySegment x509Lookup = X509_STORE_add_lookup(certificateStore, X509_LOOKUP_hash_dir());
            if (MemorySegment.NULL.equals(x509Lookup)) {
                throw new IllegalArgumentException(sm.getString(
                        "openssl.errorLoadingCertificateRevocationListWithError",
                        sslHostConfig.getCertificateRevocationListPath(), OpenSSLLibrary.getLastError()));
            }
            var certificateRevocationListPathNative = localArena.allocateFrom(
                    SSLHostConfig.adjustRelativePath(sslHostConfig.getCertificateRevocationListPath()));
            if (X509_LOOKUP_add_dir(x509Lookup, certificateRevocationListPathNative,
                    X509_FILETYPE_PEM()) <= 0) {
                throw new IllegalArgumentException(sm.getString(
                        "openssl.errorLoadingCertificateRevocationListWithError",
                        sslHostConfig.getCertificateRevocationListPath(), OpenSSLLibrary.getLastError()));
            }
            crlPresent = true;
        }
        if (crlPresent) {
            X509_STORE_set_flags(certificateStore, X509_V_FLAG_CRL_CHECK() | X509_V_FLAG_CRL_CHECK_ALL());
        }
        return true;
    }


    private void setAlpnProtocols(List<byte[]> protocols) throws SSLException {
        int length = 0;
        for (byte[] protocol : protocols) {
            length += protocol.length + 1;
        }
        try (var localArena = Arena.ofConfined()) {
            MemorySegment alpnProtos = localArena.allocate(length);
            int offset = 0;
            for (byte[] protocol : protocols) {
                alpnProtos.set(ValueLayout.JAVA_BYTE, offset, (byte) protocol.length);
                offset++;
                alpnProtos.asSlice(offset, protocol.length).copyFrom(MemorySegment.ofArray(protocol));
                offset += protocol.length;
            }
            try {
                if (SSL_CTX_set_alpn_protos(state.sslCtx, alpnProtos, length) != 0) {
                    throw new SSLException(sm.getString("openssl.errorSettingAlpn"));
                }
            } catch (NoClassDefFoundError | UnsatisfiedLinkError e) {
                throw new SSLException(sm.getString("openssl.errorSettingAlpn"), e);
            }
        }
    }


    private static X509TrustManager chooseTrustManager(TrustManager[] managers) {
        for (TrustManager m : managers) {
            if (m instanceof X509TrustManager) {
                return (X509TrustManager) m;
            }
        }
        throw new IllegalStateException(sm.getString("openssl.trustManagerMissing"));
    }

    private static X509Certificate[] certificates(byte[][] chain) {
        X509Certificate[] peerCerts = new X509Certificate[chain.length];
        for (int i = 0; i < peerCerts.length; i++) {
            peerCerts[i] = new OpenSSLX509Certificate(chain[i]);
        }
        return peerCerts;
    }


    private static void logLastError(String string) {
        String message = OpenSSLLibrary.getLastError();
        if (message != null) {
            log.error(sm.getString(string, message));
        }
    }


    @Override
    public SSLSessionContext getServerSessionContext() {
        return sessionContext;
    }

    @Override
    public SSLEngine createSSLEngine() {
        if (destroyed) {
            throw new IllegalStateException(sm.getString("openssl.contextDestroyed"));
        }
        if (!initialized) {
            throw new IllegalStateException(sm.getString("openssl.contextNotInitialized"));
        }
        return new OpenSSLEngine(cleaner, state.sslCtx, enabledProtocol, clientMode, sessionContext, alpn, initialized,
                sslHostConfig.getCertificateVerification(), sslHostConfig.getCertificateVerificationDepth(), noOcspCheck,
                ocspSoftFail, ocspTimeout, ocspVerifyFlags);
    }

    @Override
    public SSLEngine createSSLEngine(boolean clientMode) {
        if (clientMode != this.clientMode) {
            throw new IllegalArgumentException();
        }
        return createSSLEngine();
    }

    @Override
    public SSLServerSocketFactory getServerSocketFactory() {
        throw new UnsupportedOperationException();
    }

    @Override
    public SSLParameters getSupportedSSLParameters() {
        throw new UnsupportedOperationException();
    }

    @Override
    public X509Certificate[] getCertificateChain(String alias) {
        X509KeyManager x509KeyManager = certificate.getCertificateKeyManager();
        if (x509KeyManager == null) {
            return null;
        }
        return x509KeyManager.getCertificateChain(alias);
    }


    @Override
    public X509KeyManager[] getServerKeyManagers(SSLHostConfigCertificate certificate) {
        X509KeyManager x509KeyManager = certificate.getCertificateKeyManager();
        return x509KeyManager == null ? new X509KeyManager[0] : new X509KeyManager[] { x509KeyManager };
    }

    @Override
    public X509Certificate[] getAcceptedIssuers() {
        X509Certificate[] acceptedCerts = null;
        if (x509TrustManager != null) {
            acceptedCerts = x509TrustManager.getAcceptedIssuers();
        }
        return acceptedCerts;
    }


    private static class ContextState implements Runnable {

        private final Arena stateArena = Arena.ofShared();
        private final MemorySegment sslCtx;
        private final MemorySegment confCtx;

        private ContextState(MemorySegment sslCtx, MemorySegment confCtx) {
            // Use another arena to avoid keeping a reference through segments
            // This also allows making further accesses to the main pointers safer
            this.sslCtx = sslCtx.reinterpret(ValueLayout.ADDRESS.byteSize(), stateArena, openssl_h::SSL_CTX_free);
            if (!MemorySegment.NULL.equals(confCtx)) {
                this.confCtx =
                        confCtx.reinterpret(ValueLayout.ADDRESS.byteSize(), stateArena, openssl_h::SSL_CONF_CTX_free);
            } else {
                this.confCtx = MemorySegment.NULL;
            }
        }

        @Override
        public void run() {
            stateArena.close();
        }
    }
}
