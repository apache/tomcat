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
package org.apache.tomcat.manager2;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECKey;
import java.security.interfaces.RSAKey;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.management.ObjectName;
import javax.naming.InvalidNameException;
import javax.naming.ldap.LdapName;
import javax.naming.ldap.Rdn;
import javax.net.ssl.KeyManager;
import javax.net.ssl.X509KeyManager;
import javax.security.auth.x500.X500Principal;

import org.apache.catalina.Engine;
import org.apache.catalina.Host;
import org.apache.catalina.Service;
import org.apache.catalina.connector.Connector;
import org.apache.coyote.AbstractProtocol;
import org.apache.coyote.ProtocolHandler;
import org.apache.coyote.http11.AbstractHttp11Protocol;
import org.apache.tomcat.util.net.SSLContext;
import org.apache.tomcat.util.net.SSLHostConfig;
import org.apache.tomcat.util.net.SSLHostConfigCertificate;
import org.apache.tomcat.util.net.SSLImplementation;
import org.apache.tomcat.util.res.StringManager;


/**
 * The connectors that use TLS: their certificates, the ciphers and the certificates that they trust, as they are in use
 * right now, and reading the certificates again. The inherited manager gives a certificate as one long text, in which
 * nobody finds the day on which it ends, and says of a reload that failed only that it failed.
 */
final class TlsConnectors {


    /**
     * The TLS host name of the settings that are for no name of their own.
     */
    static final String ANY_HOST = "_default_";


    /**
     * From how long before its end on a certificate is said to end soon. One that is for a short time from the start
     * would always be: there it is the last quarter of its time. Certificates for 90 days are renewed when 30 are left,
     * so that with these 23 days nothing is said until the renewal is a week late.
     */
    private static final long SOON = Duration.ofDays(30).toMillis();


    /**
     * What is asked of the connectors.
     */
    enum Part {
        CERTIFICATES,
        CIPHERS,
        TRUSTED
    }


    /**
     * What came of reading the certificates again.
     *
     * @param read   the TLS host names whose certificates were read
     * @param failed the ones whose certificates could not be used, with the reason: these keep what they had
     */
    record Reload(Set<String> read, Map<String, String> failed) {
    }


    /**
     * The time in which a certificate can be used.
     */
    enum Validity {
        VALID,
        ENDS_SOON,
        EXPIRED,
        NOT_YET
    }


    private TlsConnectors() {
        // Utility class, do not instantiate
    }


    /**
     * Describe the connectors of the server.
     *
     * @param host the host that the web application is installed in
     * @param part what is asked of them
     * @param sm   the messages of the inherited manager in the language of the user
     *
     * @return the connectors that use TLS with their TLS host names, and the names of the ones that do not
     */
    static Map<String, Object> describe(Host host, Part part, StringManager sm) {
        List<Map<String, Object>> connectors = new ArrayList<>();
        List<String> withoutTls = new ArrayList<>();
        for (Connector connector : connectors(host)) {
            if (!usesTls(connector)) {
                withoutTls.add(name(connector));
                continue;
            }
            List<Map<String, Object>> hosts = new ArrayList<>();
            for (SSLHostConfig hostConfig : connector.findSslHostConfigs()) {
                Map<String, Object> tlsHost = new LinkedHashMap<>();
                tlsHost.put("name", hostConfig.getHostName());
                tlsHost.put("isDefault", Boolean.valueOf(isDefault(connector, hostConfig)));
                switch (part) {
                    case CERTIFICATES -> tlsHost.put("certificates", certificates(hostConfig, sm));
                    case CIPHERS -> {
                        List<String> protocols = listOf(hostConfig.getEnabledProtocols());
                        Collections.sort(protocols);
                        tlsHost.put("protocols", protocols);
                        tlsHost.put("ciphers", listOf(hostConfig.getEnabledCiphers()));
                    }
                    case TRUSTED -> trusted(hostConfig, tlsHost, sm);
                }
                hosts.add(tlsHost);
            }
            // The one for every other name first, then by name: the connector gives them in no order
            hosts.sort((a, b) -> a.get("isDefault").equals(b.get("isDefault")) ?
                    String.valueOf(a.get("name")).compareTo(String.valueOf(b.get("name"))) :
                    Boolean.TRUE.equals(a.get("isDefault")) ? -1 : 1);
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", name(connector));
            entry.put("hosts", hosts);
            connectors.add(entry);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("connectors", connectors);
        result.put("withoutTls", withoutTls);
        return result;
    }


    /**
     * Read the certificates again, each TLS host name on its own: one that cannot be read does not keep the others from
     * being read.
     *
     * @param host    the host that the web application is installed in
     * @param tlsHost the TLS host name, or {@code null} for all of them
     *
     * @return what came of it, with nothing in it when there is no such TLS host name
     */
    static Reload reload(Host host, String tlsHost) {
        Reload result = new Reload(new LinkedHashSet<>(), new LinkedHashMap<>());
        for (Connector connector : connectors(host)) {
            if (!usesTls(connector)) {
                continue;
            }
            AbstractHttp11Protocol<?> protocol = (AbstractHttp11Protocol<?>) connector.getProtocolHandler();
            for (SSLHostConfig hostConfig : protocol.findSslHostConfigs()) {
                String name = hostConfig.getHostName();
                if (tlsHost != null && !name.equalsIgnoreCase(tlsHost)) {
                    continue;
                }
                try {
                    checkKeys(connector, hostConfig);
                    protocol.reloadSslHostConfig(name);
                } catch (RuntimeException e) {
                    // The endpoint says only that there was an error, and the exception below it says which.
                    Throwable reason = e.getCause() == null ? e : e.getCause();
                    result.failed().put(name,
                            reason.getMessage() == null ? reason.getClass().getName() : reason.getMessage());
                    continue;
                }
                result.read().add(name);
            }
        }
        return result;
    }


    /**
     * Refuse files in which the private key does not belong to the certificate, before a connector reads them. JSSE
     * takes the two without a word, and then no client can connect. The files are read the way the connector reads
     * them. What cannot be read is left to the connector, which says why.
     *
     * @param connector  the connector that is about to read the files
     * @param hostConfig the TLS settings that name them
     *
     * @throws IllegalArgumentException if there is such a key
     */
    static void checkKeys(Connector connector, SSLHostConfig hostConfig) {
        if (!(connector.getProtocolHandler() instanceof AbstractHttp11Protocol<?> protocol)) {
            return;
        }
        for (SSLHostConfigCertificate certificate : hostConfig.getCertificates()) {
            if (certificate.getSslContext() != certificate.getSslContextGenerated()) {
                // Given by a program: the connector reads no files for it.
                continue;
            }
            KeyManager[] keyManagers;
            try {
                keyManagers = SSLImplementation.getInstance(protocol.getSslImplementationName())
                        .getSSLUtil(certificate).getKeyManagers();
            } catch (Exception e) {
                continue;
            }
            if (keyManagers == null) {
                continue;
            }
            for (KeyManager keyManager : keyManagers) {
                if (keyManager instanceof X509KeyManager x509 &&
                        hasWrongKey(x509, certificate.chooseServerAlias(x509))) {
                    throw new IllegalArgumentException(Strings.sm().getString("manager2.tlsWrongKey"));
                }
            }
        }
    }


    /**
     * The certificates that cannot be used, or not for much longer.
     *
     * @param host the host that the web application is installed in
     *
     * @return for each of them its {@code name}, the {@code connectors} that use it, its {@code validity} and when that
     *             time begins or ends ({@code ts}), the one that ends first at the beginning
     */
    static List<Map<String, Object>> outOfTime(Host host) {
        // A certificate can be used by several connectors, and for several host names.
        Map<X509Certificate, Set<String>> users = new LinkedHashMap<>();
        for (Connector connector : connectors(host)) {
            if (!usesTls(connector)) {
                continue;
            }
            for (SSLHostConfig hostConfig : connector.findSslHostConfigs()) {
                for (SSLHostConfigCertificate certificate : hostConfig.getCertificates()) {
                    X509Certificate[] chain = chain(certificate);
                    if (chain != null && chain.length > 0) {
                        users.computeIfAbsent(chain[0], key -> new LinkedHashSet<>()).add(name(connector));
                    }
                }
            }
        }
        List<Map<String, Object>> result = new ArrayList<>();
        users.forEach((certificate, connectors) -> {
            Validity validity = validity(certificate);
            if (validity != Validity.VALID) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("name", nameOf(certificate));
                entry.put("connectors", new ArrayList<>(connectors));
                entry.put("validity", validity.name());
                entry.put("ts", Long.valueOf((validity == Validity.NOT_YET ? certificate.getNotBefore() :
                        certificate.getNotAfter()).getTime()));
                result.add(entry);
            }
        });
        result.sort(Comparator.comparing(entry -> (Long) entry.get("ts")));
        return result;
    }


    /**
     * Whether a connector of the server uses TLS.
     *
     * @param host the host that the web application is installed in
     *
     * @return {@code true} if there is one
     */
    static boolean isUsed(Host host) {
        for (Connector connector : connectors(host)) {
            if (usesTls(connector)) {
                return true;
            }
        }
        return false;
    }


    private static List<Connector> connectors(Host host) {
        List<Connector> result = new ArrayList<>();
        if (host == null || !(host.getParent() instanceof Engine engine) || engine.getService() == null) {
            return result;
        }
        Service own = engine.getService();
        Service[] services = own.getServer() == null ? new Service[] { own } : own.getServer().findServices();
        for (Service service : services) {
            result.addAll(Arrays.asList(service.findConnectors()));
        }
        return result;
    }


    private static boolean usesTls(Connector connector) {
        return connector.getProtocolHandler() instanceof AbstractHttp11Protocol<?> protocol && protocol.isSSLEnabled();
    }


    private static String name(Connector connector) {
        ProtocolHandler protocol = connector.getProtocolHandler();
        if (protocol instanceof AbstractProtocol<?> named) {
            // In quotes as a part of the name of an MBean, which is not how a person writes it
            String name = named.getName();
            return name.startsWith("\"") ? ObjectName.unquote(name) : name;
        }
        return connector.toString();
    }


    private static boolean isDefault(Connector connector, SSLHostConfig hostConfig) {
        return connector.getProtocolHandler() instanceof AbstractHttp11Protocol<?> protocol &&
                hostConfig.getHostName().equalsIgnoreCase(protocol.getDefaultSSLHostConfigName());
    }


    private static List<String> listOf(String[] values) {
        // In the order of the connector, each one once
        return values == null ? new ArrayList<>() : new ArrayList<>(new LinkedHashSet<>(Arrays.asList(values)));
    }


    private static List<Map<String, Object>> certificates(SSLHostConfig hostConfig, StringManager sm) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (SSLHostConfigCertificate certificate : hostConfig.getCertificates()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            X509Certificate[] chain = chain(certificate);
            if (certificate.getSslContext() == null) {
                entry.put("problem", sm.getString("managerServlet.certsNotLoaded"));
            } else if (chain == null || chain.length == 0) {
                entry.put("problem", sm.getString("managerServlet.certsNotAvailable"));
            }
            entry.put("chain", describe(chain));
            entry.put("wrongKey", Boolean.valueOf(hasWrongKey(certificate)));
            result.add(entry);
        }
        return result;
    }


    /**
     * The certificate that is in use, with the ones that vouch for it, or {@code null}.
     */
    private static X509Certificate[] chain(SSLHostConfigCertificate certificate) {
        SSLContext sslContext = certificate.getSslContext();
        return sslContext == null ? null : sslContext.getCertificateChain(sslContext.getServedAlias(certificate));
    }


    private static void trusted(SSLHostConfig hostConfig, Map<String, Object> tlsHost, StringManager sm) {
        // The certificates of one host name share what they trust.
        SSLContext sslContext = null;
        for (SSLHostConfigCertificate certificate : hostConfig.getCertificates()) {
            if (sslContext == null) {
                sslContext = certificate.getSslContext();
            }
        }
        X509Certificate[] trusted = sslContext == null ? null : sslContext.getAcceptedIssuers();
        if (sslContext == null) {
            tlsHost.put("problem", sm.getString("managerServlet.certsNotLoaded"));
        } else if (trusted == null) {
            tlsHost.put("problem", sm.getString("managerServlet.certsNotAvailable"));
        }
        tlsHost.put("trusted", describe(trusted));
    }


    private static List<Map<String, Object>> describe(X509Certificate[] certificates) {
        List<Map<String, Object>> result = new ArrayList<>();
        if (certificates != null) {
            for (X509Certificate certificate : certificates) {
                result.add(describe(certificate));
            }
        }
        return result;
    }


    private static Map<String, Object> describe(X509Certificate certificate) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("name", nameOf(certificate));
        result.put("subject", certificate.getSubjectX500Principal().getName());
        result.put("names", names(certificate));
        result.put("issuerName", shortName(certificate.getIssuerX500Principal()));
        result.put("issuer", certificate.getIssuerX500Principal().getName());
        result.put("from", Long.valueOf(certificate.getNotBefore().getTime()));
        result.put("until", Long.valueOf(certificate.getNotAfter().getTime()));
        result.put("validity", validity(certificate).name());
        PublicKey key = certificate.getPublicKey();
        result.put("key", key.getAlgorithm());
        if (key instanceof RSAKey rsa) {
            result.put("keyBits", Integer.valueOf(rsa.getModulus().bitLength()));
        } else if (key instanceof ECKey ec) {
            result.put("keyBits", Integer.valueOf(ec.getParams().getOrder().bitLength()));
        }
        HexFormat hex = HexFormat.ofDelimiter(":").withUpperCase();
        result.put("serial", hex.formatHex(certificate.getSerialNumber().toByteArray()));
        try {
            result.put("sha256", hex.formatHex(MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded())));
        } catch (GeneralSecurityException e) {
            // Without a fingerprint then
        }
        result.put("text", certificate.toString());
        return result;
    }


    private static Validity validity(X509Certificate certificate) {
        return validity(certificate.getNotBefore().getTime(), certificate.getNotAfter().getTime(),
                System.currentTimeMillis());
    }


    static Validity validity(long from, long until, long now) {
        if (until < now) {
            return Validity.EXPIRED;
        }
        if (from > now) {
            return Validity.NOT_YET;
        }
        return until - now < Math.min(SOON, (until - from) / 4) ? Validity.ENDS_SOON : Validity.VALID;
    }


    /**
     * What a person calls a certificate. Some certificate authorities leave the owner empty: then it is the first of
     * the host names.
     */
    private static String nameOf(X509Certificate certificate) {
        String owner = shortName(certificate.getSubjectX500Principal());
        List<String> names = owner.isEmpty() ? names(certificate) : List.of();
        return names.isEmpty() ? owner : names.get(0);
    }


    /**
     * What a person calls the owner of a certificate: its common name, or all of the name when it has none.
     */
    private static String shortName(X500Principal principal) {
        String all = principal.getName();
        try {
            for (Rdn rdn : new LdapName(all).getRdns()) {
                if ("CN".equalsIgnoreCase(rdn.getType()) && rdn.getValue() instanceof String name) {
                    return name;
                }
            }
        } catch (InvalidNameException e) {
            // Then all of it
        }
        return all;
    }


    /**
     * The host names, addresses and e-mail addresses that a certificate is for.
     */
    private static List<String> names(X509Certificate certificate) {
        List<String> result = new ArrayList<>();
        try {
            Collection<List<?>> names = certificate.getSubjectAlternativeNames();
            if (names != null) {
                for (List<?> name : names) {
                    // The kind and the value, which is a text for the kinds that are of interest
                    if (name.get(1) instanceof String value) {
                        result.add(value);
                    }
                }
            }
        } catch (CertificateParsingException e) {
            // Then without them
        }
        return result;
    }


    /**
     * Whether a certificate is in use with a private key that is not its own (see {@link #checkKeys}): Tomcat can have
     * started with the two.
     */
    private static boolean hasWrongKey(SSLHostConfigCertificate certificate) {
        SSLContext sslContext = certificate.getSslContext();
        if (sslContext == null) {
            return false;
        }
        String alias = sslContext.getServedAlias(certificate);
        for (X509KeyManager keyManager : sslContext.getServerKeyManagers(certificate)) {
            if (keyManager != null && hasWrongKey(keyManager, alias)) {
                return true;
            }
        }
        return false;
    }


    /**
     * Whether the private key of an entry is not the one of its certificate. What cannot be told, for a key that does
     * not leave its hardware for example, is no wrong key.
     */
    private static boolean hasWrongKey(X509KeyManager keyManager, String alias) {
        if (alias == null) {
            return false;
        }
        X509Certificate[] chain = keyManager.getCertificateChain(alias);
        PrivateKey key = keyManager.getPrivateKey(alias);
        return key != null && chain != null && chain.length > 0 && !belongTogether(key, chain[0].getPublicKey());
    }


    /**
     * Whether what the private key signs is accepted by the public key.
     */
    static boolean belongTogether(PrivateKey privateKey, PublicKey publicKey) {
        String algorithm = switch (publicKey.getAlgorithm()) {
            case "RSA" -> "SHA256withRSA";
            case "EC" -> "SHA256withECDSA";
            default -> null;
        };
        if (algorithm == null) {
            return true;
        }
        if (!publicKey.getAlgorithm().equals(privateKey.getAlgorithm())) {
            return false;
        }
        try {
            byte[] data = publicKey.getEncoded();
            Signature signature = Signature.getInstance(algorithm);
            signature.initSign(privateKey);
            signature.update(data);
            byte[] signed = signature.sign();
            Signature check = Signature.getInstance(algorithm);
            check.initVerify(publicKey);
            check.update(data);
            return check.verify(signed);
        } catch (GeneralSecurityException e) {
            return true;
        }
    }
}
