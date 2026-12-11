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
package org.apache.catalina.authenticator;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.security.NoSuchAlgorithmException;
import java.security.Principal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.apache.catalina.LifecycleException;
import org.apache.catalina.Realm;
import org.apache.catalina.connector.Request;
import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;
import org.apache.tomcat.util.buf.HexUtils;
import org.apache.tomcat.util.buf.MessageBytes;
import org.apache.tomcat.util.buf.StringUtils;
import org.apache.tomcat.util.http.parser.Authorization;
import org.apache.tomcat.util.http.parser.HttpParser;
import org.apache.tomcat.util.security.ConcurrentMessageDigest;
import org.apache.tomcat.util.security.ConstantTime;


/**
 * An <b>Authenticator</b> and <b>Valve</b> implementation of HTTP DIGEST Authentication, as outlined in RFC 7616: "HTTP
 * Digest Authentication"
 */
public class DigestAuthenticator extends AuthenticatorBase {

    private final Log log = LogFactory.getLog(DigestAuthenticator.class); // must not be static


    // -------------------------------------------------------------- Constants

    /**
     * Tomcat's DIGEST implementation only supports auth quality of protection.
     */
    protected static final String QOP = "auth";

    private static final AuthDigest FALLBACK_DIGEST = AuthDigest.MD5;

    private static final String NONCE_DIGEST = "SHA-256";

    // List permitted algorithms and maps them to Java standard names
    private static final Map<String,AuthDigest> PERMITTED_ALGORITHMS = new HashMap<>();
    static {
        // Allows the digester to be configured with either the Standard Java name or the name used the RFC.
        for (AuthDigest authDigest : AuthDigest.values()) {
            PERMITTED_ALGORITHMS.put(authDigest.getJavaName(), authDigest);
            PERMITTED_ALGORITHMS.put(authDigest.getRfcName(), authDigest);
        }
    }


    // ----------------------------------------------------------- Constructors

    /**
     * Construct a new DigestAuthenticator with caching disabled.
     */
    public DigestAuthenticator() {
        super();
        setCache(false);
    }


    // ----------------------------------------------------- Instance Variables

    /**
     * List of server nonce values currently being tracked
     */
    protected Map<String,NonceInfo> nonces;


    /**
     * The last timestamp used to generate a nonce. Each nonce should get a unique timestamp.
     */
    protected long lastTimestamp = System.nanoTime() - 1;

    /**
     * Lock object used to ensure unique timestamps for nonce generation.
     */
    protected final Object lastTimestampLock = new Object();


    /**
     * Maximum number of server nonces to keep in the cache. If not specified, the default value of 1000 is used.
     */
    protected int nonceCacheSize = 1000;


    /**
     * The window size to use to track seen nonce count values for a given nonce. If not specified, the default of 100
     * is used.
     */
    protected int nonceCountWindowSize = 100;

    /**
     * Private key.
     */
    protected String key = null;


    /**
     * How long server nonces are valid for in milliseconds. Defaults to 5 minutes.
     */
    protected long nonceValidity = TimeUnit.MINUTES.toMillis(5);


    /**
     * Opaque string.
     */
    protected String opaque;


    /**
     * Should the URI be validated as required by RFC 7616? Can be disabled in reverse proxies where the proxy has
     * modified the URI.
     */
    protected boolean validateUri = true;


    /**
     * Algorithms to use for WWW-Authenticate challenges.
     */
    private List<AuthDigest> algorithms = Arrays.asList(AuthDigest.SHA_256, AuthDigest.MD5);


    // ------------------------------------------------------------- Properties

    /**
     * Get the window size to use to track seen nonce count values for a given nonce.
     *
     * @return Nonce count window size
     */
    public int getNonceCountWindowSize() {
        return nonceCountWindowSize;
    }

    /**
     * Set the window size to use to track seen nonce count values for a given nonce.
     *
     * @param nonceCountWindowSize Nonce count window size
     */
    public void setNonceCountWindowSize(int nonceCountWindowSize) {
        this.nonceCountWindowSize = nonceCountWindowSize;
    }

    /**
     * Get the maximum number of server nonces to keep in the cache.
     *
     * @return Nonce cache size
     */
    public int getNonceCacheSize() {
        return nonceCacheSize;
    }

    /**
     * Set the maximum number of server nonces to keep in the cache.
     *
     * @param nonceCacheSize Nonce cache size
     */
    public void setNonceCacheSize(int nonceCacheSize) {
        this.nonceCacheSize = nonceCacheSize;
    }


    /**
     * Get the private key used for nonce generation.
     *
     * @return Private key
     */
    public String getKey() {
        return key;
    }


    /**
     * Set the private key used for nonce generation.
     *
     * @param key Private key
     */
    public void setKey(String key) {
        this.key = key;
    }

    /**
     * Get how long server nonces are valid for in milliseconds.
     *
     * @return Nonce validity in milliseconds
     */
    public long getNonceValidity() {
        return nonceValidity;
    }

    /**
     * Set how long server nonces are valid for in milliseconds.
     *
     * @param nonceValidity Nonce validity in milliseconds
     */
    public void setNonceValidity(long nonceValidity) {
        this.nonceValidity = nonceValidity;
    }

    /**
     * Get the opaque string.
     *
     * @return Opaque string
     */
    public String getOpaque() {
        return opaque;
    }

    /**
     * Set the opaque string.
     *
     * @param opaque Opaque string
     */
    public void setOpaque(String opaque) {
        this.opaque = opaque;
    }

    /**
     * Get whether the URI should be validated as required by RFC 7616.
     *
     * @return {@code true} if URI validation is enabled
     */
    public boolean isValidateUri() {
        return validateUri;
    }

    /**
     * Set whether the URI should be validated as required by RFC 7616.
     *
     * @param validateUri {@code true} to enable URI validation
     */
    public void setValidateUri(boolean validateUri) {
        this.validateUri = validateUri;
    }


    /**
     * Get the configured authentication algorithms as a comma-separated list.
     *
     * @return Comma-separated list of algorithm names
     */
    public String getAlgorithms() {
        StringBuilder result = new StringBuilder();
        StringUtils.join(algorithms, ',', AuthDigest::getRfcName, result);
        return result.toString();
    }


    /**
     * Set the configured authentication algorithms as a comma-separated list.
     *
     * @param algorithmsString Comma-separated list of algorithm names
     */
    public void setAlgorithms(String algorithmsString) {
        String[] algorithmsArray = algorithmsString.split(",");
        List<AuthDigest> algorithms = new ArrayList<>();

        // Ignore the new setting if any of the algorithms are invalid
        for (String algorithm : algorithmsArray) {
            AuthDigest authDigest = PERMITTED_ALGORITHMS.get(algorithm);
            if (authDigest == null) {
                log.warn(sm.getString("digestAuthenticator.invalidAlgorithm", algorithmsString, algorithm));
                return;
            }
            algorithms.add(authDigest);
        }

        initAlgorithms(algorithms);
        this.algorithms = algorithms;
    }


    /*
     * Initialise algorithms, removing ones that the JRE does not support
     */
    private void initAlgorithms(List<AuthDigest> algorithms) {
        Iterator<AuthDigest> algorithmIterator = algorithms.iterator();
        while (algorithmIterator.hasNext()) {
            AuthDigest algorithm = algorithmIterator.next();
            try {
                ConcurrentMessageDigest.init(algorithm.getJavaName());
            } catch (NoSuchAlgorithmException e) {
                // In theory, a JRE can choose not to implement SHA-512/256
                log.warn(sm.getString("digestAuthenticator.unsupportedAlgorithm", algorithms, algorithm.getJavaName()),
                        e);
                algorithmIterator.remove();
            }
        }
    }


    // --------------------------------------------------------- Public Methods

    /**
     * Authenticate the user making this request, based on the specified login configuration. Return <code>true</code>
     * if any specified constraint has been satisfied, or <code>false</code> if we have created a response challenge
     * already.
     *
     * @param request  Request we are processing
     * @param response Response we are creating
     *
     * @exception IOException if an input/output error occurs
     */
    @Override
    protected boolean doAuthenticate(Request request, HttpServletResponse response) throws IOException {

        /*
         * Reauthentication using the cached user name and password (if any) is not enabled for DIGEST authentication.
         * This was an historical design decision made because DIGEST authentication is viewed as more secure than
         * BASIC/FORM.
         *
         * However, reauthentication was introduced to handle the case where the Realm took additional actions on
         * authentication. Reauthenticating with the cached user name and password should be sufficient for DIGEST in
         * that scenario. However, the original behaviour to reauthenticate has been retained in case of any (very
         * unlikely) backwards compatibility issues.
         */
        if (checkForCachedAuthentication(request, response, false)) {
            return true;
        }

        // Validate any credentials already included with this request
        Principal principal = null;
        String authorization = request.getHeader("authorization");
        DigestInfo digestInfo = new DigestInfo(getOpaque(), getNonceValidity(), getKey(), nonces, isValidateUri());
        if (authorization != null) {
            if (digestInfo.parse(request, authorization)) {
                if (digestInfo.validate(request, algorithms)) {
                    principal = digestInfo.authenticate(context.getRealm());
                }

                if (principal != null && !digestInfo.isNonceStale()) {
                    register(request, response, principal, HttpServletRequest.DIGEST_AUTH, digestInfo.getUsername(),
                            null);
                    return true;
                }
            }
        }

        // Send an "unauthorized" response and an appropriate challenge

        // Next, generate a nonce token (that is a token which is supposed
        // to be unique).
        String nonce = generateNonce(request);

        setAuthenticateHeader(request, response, nonce, principal != null && digestInfo.isNonceStale());
        response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
        return false;
    }


    @Override
    protected String getAuthMethod() {
        return HttpServletRequest.DIGEST_AUTH;
    }


    // ------------------------------------------------------ Protected Methods


    /**
     * Removes the quotes on a string. RFC2617 states quotes are optional for all parameters except realm.
     *
     * @param quotedString   The quoted string
     * @param quotesRequired <code>true</code> if quotes were required
     *
     * @return The unquoted string
     *
     * @deprecated This will be removed in Tomcat 11 onwards. Unused.
     */
    @Deprecated
    protected static String removeQuotes(String quotedString, boolean quotesRequired) {
        // support both quoted and non-quoted
        if (quotedString.length() > 0 && quotedString.charAt(0) != '"' && !quotesRequired) {
            return quotedString;
        } else if (quotedString.length() > 2) {
            return quotedString.substring(1, quotedString.length() - 1);
        } else {
            return "";
        }
    }

    /**
     * Removes the quotes on a string.
     *
     * @param quotedString The quoted string
     *
     * @return The unquoted string
     *
     * @deprecated This will be removed in Tomcat 11 onwards. Unused.
     */
    @Deprecated
    protected static String removeQuotes(String quotedString) {
        return removeQuotes(quotedString, false);
    }

    /**
     * Generate a unique token. The token is generated according to the following pattern. NOnceToken = time-stamp ":"
     * Hex ( NONCE_DIGEST ( client-IP ":" time-stamp ":" private-key ) ).
     *
     * @param request HTTP Servlet request
     *
     * @return The generated nonce
     */
    protected String generateNonce(Request request) {

        long nanoTime = System.nanoTime();

        synchronized (lastTimestampLock) {
            if (nanoTime > lastTimestamp) {
                lastTimestamp = nanoTime;
            } else {
                nanoTime = ++lastTimestamp;
            }
        }

        String ipTimeKey = request.getRemoteAddr() + ":" + nanoTime + ":" + getKey();

        // Note: The digest used to generate the nonce is independent of the digest used for authentication.
        byte[] buffer = ConcurrentMessageDigest.digest(NONCE_DIGEST, ipTimeKey.getBytes(StandardCharsets.ISO_8859_1));
        String nonce = nanoTime + ":" + HexUtils.toHexString(buffer);

        NonceInfo info = new NonceInfo(nanoTime, getNonceCountWindowSize());
        synchronized (nonces) {
            nonces.put(nonce, info);
        }

        return nonce;
    }


    /**
     * Generates the WWW-Authenticate header(s) as per RFC 7616.
     *
     * @param request      HTTP Servlet request
     * @param response     HTTP Servlet response
     * @param nonce        nonce token
     * @param isNonceStale <code>true</code> to add a stale parameter
     */
    protected void setAuthenticateHeader(HttpServletRequest request, HttpServletResponse response, String nonce,
            boolean isNonceStale) {

        String realmName = HttpParser.quote(getRealmName(context));

        boolean first = true;
        for (AuthDigest algorithm : algorithms) {
            StringBuilder authenticateHeader = new StringBuilder(200);
            authenticateHeader.append("Digest realm=");
            authenticateHeader.append(realmName);
            authenticateHeader.append(", qop=\"");
            authenticateHeader.append(QOP);
            authenticateHeader.append("\", nonce=\"");
            authenticateHeader.append(nonce);
            authenticateHeader.append("\", opaque=\"");
            authenticateHeader.append(getOpaque());
            authenticateHeader.append("\"");
            if (isNonceStale) {
                authenticateHeader.append(", stale=true");
            }
            authenticateHeader.append(", algorithm=");
            authenticateHeader.append(algorithm.getRfcName());

            if (first) {
                response.setHeader(AUTH_HEADER_NAME, authenticateHeader.toString());
                first = false;
            } else {
                response.addHeader(AUTH_HEADER_NAME, authenticateHeader.toString());
            }
            /*
             * Note: userhash is not supported by this implementation so don't include it. The clients will use the
             * default of false.
             */
        }
    }


    @Override
    protected boolean isPreemptiveAuthPossible(Request request) {
        MessageBytes authorizationHeader = request.getCoyoteRequest().getMimeHeaders().getValue("authorization");
        if (authorizationHeader != null && authorizationHeader.startsWithIgnoreCase("digest ", 0)) {
            return true;
        }
        return isPreemptiveAuthRequired(request);
    }


    // ------------------------------------------------------- Lifecycle Methods

    @Override
    protected void startInternal() throws LifecycleException {
        super.startInternal();

        // Generate a random secret key
        if (getKey() == null) {
            setKey(sessionIdGenerator.generateSessionId());
        }

        // Generate the opaque string the same way
        if (getOpaque() == null) {
            setOpaque(sessionIdGenerator.generateSessionId());
        }

        /*
         * This is a FIFO cache as using an older nonce should not delay its removal from the cache in favour of more
         * recent values.
         */
        nonces = new LinkedHashMap<String,DigestAuthenticator.NonceInfo>() {

            private static final long serialVersionUID = 1L;
            // 5 minutes in nanoseconds
            private static final long LOG_SUPPRESS_TIME = 5 * 60 * 1000 * 1000 * 1000;

            private long lastLog = System.nanoTime() - 1;

            @Override
            protected boolean removeEldestEntry(Map.Entry<String,NonceInfo> eldest) {
                // This is called from a sync so keep it simple
                long nanoTime = System.nanoTime();
                if (size() > getNonceCacheSize()) {
                    long nonceValidityNanos = TimeUnit.MILLISECONDS.toNanos(getNonceValidity());
                    if ((nanoTime - lastLog) > 0 && nanoTime - eldest.getValue().getTimestamp() < nonceValidityNanos) {
                        // Replay attack is possible
                        log.warn(sm.getString("digestAuthenticator.cacheRemove"));
                        lastLog = nanoTime + LOG_SUPPRESS_TIME;
                    }
                    return true;
                }
                return false;
            }
        };

        initAlgorithms(algorithms);
        try {
            ConcurrentMessageDigest.init(NONCE_DIGEST);
        } catch (NoSuchAlgorithmException e) {
            // Not possible. NONCE_DIGEST uses an algorithm that JREs must support.
        }
    }


    /**
     * Holds the parsed and validated information from a Digest authentication request.
     */
    public static class DigestInfo {

        private final String opaque;
        private final long nonceValidityNanos;
        private final String key;
        private final Map<String,NonceInfo> nonces;
        private final boolean validateUri;

        private String userName = null;
        private String method = null;
        private String uri = null;
        private String response = null;
        private String nonce = null;
        private String nc = null;
        private String cnonce = null;
        private String realmName = null;
        private String qop = null;
        private String opaqueReceived = null;

        private boolean nonceStale = false;
        private AuthDigest algorithm = null;


        /**
         * Create a new DigestInfo instance.
         *
         * @param opaque        Opaque string
         * @param nonceValidity Nonce validity in milliseconds
         * @param key           Private key
         * @param nonces        Map of tracked nonces
         * @param validateUri   Whether to validate the URI
         */
        public DigestInfo(String opaque, long nonceValidity, String key, Map<String,NonceInfo> nonces,
                boolean validateUri) {
            this.opaque = opaque;
            this.nonceValidityNanos = TimeUnit.MILLISECONDS.toNanos(nonceValidity);
            this.key = key;
            this.nonces = nonces;
            this.validateUri = validateUri;
        }


        /**
         * Get the authenticated user name.
         *
         * @return User name
         */
        public String getUsername() {
            return userName;
        }

        /**
         * Parse the authorization header to extract digest credentials.
         *
         * @param request       HTTP request
         * @param authorization Authorization header value
         *
         * @return {@code true} if parsing succeeded
         */
        public boolean parse(Request request, String authorization) {
            // Validate the authorization credentials format
            if (authorization == null) {
                return false;
            }

            Map<String,String> directives;
            try {
                directives = Authorization.parseAuthorizationDigest(new StringReader(authorization));
            } catch (IOException ioe) {
                return false;
            }

            if (directives == null) {
                return false;
            }

            method = request.getMethod();
            userName = directives.get("username");
            realmName = directives.get("realm");
            nonce = directives.get("nonce");
            nc = directives.get("nc");
            cnonce = directives.get("cnonce");
            qop = directives.get("qop");
            uri = directives.get("uri");
            response = directives.get("response");
            opaqueReceived = directives.get("opaque");
            algorithm = PERMITTED_ALGORITHMS.get(directives.get("algorithm"));
            if (algorithm == null) {
                algorithm = FALLBACK_DIGEST;
            }

            return true;
        }

        @Deprecated
        public boolean validate(Request request) {
            List<AuthDigest> fallbackList = Arrays.asList(FALLBACK_DIGEST);
            return validate(request, fallbackList);
        }

        /**
         * Validate the parsed digest credentials against the request and configured algorithms.
         *
         * @param request    HTTP request
         * @param algorithms Configured authentication algorithms
         *
         * @return {@code true} if validation succeeded
         */
        public boolean validate(Request request, List<AuthDigest> algorithms) {
            if ((userName == null) || (realmName == null) || (nonce == null) || (uri == null) || (response == null)) {
                return false;
            }

            // Validate the URI - should match the request line sent by client
            if (validateUri) {
                String uriQuery;
                String query = request.getQueryString();
                if (query == null) {
                    uriQuery = request.getRequestURI();
                } else {
                    uriQuery = request.getRequestURI() + "?" + query;
                }
                if (!uri.equals(uriQuery)) {
                    // Some clients (older Android) use an absolute URI for
                    // DIGEST but a relative URI in the request line.
                    // request. 2.3.5 < fixed Android version <= 4.0.3
                    String host = request.getHeader("host");
                    String scheme = request.getScheme();
                    if (host != null && !uriQuery.startsWith(scheme)) {
                        StringBuilder absolute = new StringBuilder();
                        absolute.append(scheme);
                        absolute.append("://");
                        absolute.append(host);
                        absolute.append(uriQuery);
                        if (!uri.contentEquals(absolute)) {
                            return false;
                        }
                    } else {
                        return false;
                    }
                }
            }

            // Validate the Realm name
            if (!realmName.equals(getRealmName(request.getContext()))) {
                return false;
            }

            // Validate the opaque string
            if (!opaque.equals(opaqueReceived)) {
                return false;
            }

            // Validate nonce
            int i = nonce.indexOf(':');
            if (i < 0 || (i + 1) == nonce.length()) {
                return false;
            }
            long nonceTime;
            try {
                nonceTime = Long.parseLong(nonce.substring(0, i));
            } catch (NumberFormatException nfe) {
                return false;
            }
            String digestclientIpTimeKey = nonce.substring(i + 1);
            long nanoTime = System.nanoTime();
            if ((nanoTime - nonceTime) > nonceValidityNanos) {
                nonceStale = true;
                synchronized (nonces) {
                    nonces.remove(nonce);
                }
            }
            String serverIpTimeKey = request.getRemoteAddr() + ":" + nonceTime + ":" + key;
            // Note: The digest used to generate the nonce is independent of the digest used for authentication.
            byte[] buffer =
                    ConcurrentMessageDigest.digest(NONCE_DIGEST, serverIpTimeKey.getBytes(StandardCharsets.ISO_8859_1));
            String digestServerIpTimeKey = HexUtils.toHexString(buffer);
            if (!ConstantTime.equals(digestServerIpTimeKey, digestclientIpTimeKey, true)) {
                return false;
            }

            // Validate qop
            if (!QOP.equals(qop)) {
                return false;
            }

            // Validate cnonce and nc
            if (cnonce == null || nc == null) {
                return false;
            }
            // RFC 7616 says nc must be 8 digits long. Older Android clients
            // use 6. 2.3.5 < fixed Android version <= 4.0.3
            if (nc.length() < 6 || nc.length() > 8) {
                return false;
            }
            long count;
            try {
                count = Long.parseLong(nc, 16);
            } catch (NumberFormatException nfe) {
                return false;
            }
            NonceInfo info;
            synchronized (nonces) {
                info = nonces.get(nonce);
            }
            if (info == null) {
                // Nonce is valid but not in cache. It must have dropped out
                // of the cache - force a re-authentication
                nonceStale = true;
            } else {
                if (!info.nonceCountValid(count)) {
                    return false;
                }
            }

            // Validate algorithm is one of the algorithms configured for the authenticator
            return algorithms.contains(algorithm);
        }

        /**
         * Check if the nonce has expired and is considered stale.
         *
         * @return {@code true} if the nonce is stale
         */
        public boolean isNonceStale() {
            return nonceStale;
        }

        /**
         * Authenticate the user against the given realm using the parsed digest credentials.
         *
         * @param realm Realm to authenticate against
         *
         * @return Principal if authentication succeeded, {@code null} otherwise
         */
        public Principal authenticate(Realm realm) {
            String a2 = method + ":" + uri;

            byte[] buffer =
                    ConcurrentMessageDigest.digest(algorithm.getJavaName(), a2.getBytes(StandardCharsets.ISO_8859_1));
            String digestA2 = HexUtils.toHexString(buffer);

            return realm.authenticate(userName, response, nonce, nc, cnonce, qop, realmName, digestA2,
                    algorithm.getJavaName());
        }

    }

    /**
     * Tracks information about a server nonce, including timestamp and seen nonce counts.
     */
    public static class NonceInfo {
        private final long timestamp;
        private final boolean[] seen;
        private final int offset;
        private int count = 0;

        /**
         * Create a new NonceInfo instance.
         *
         * @param currentTime    Current timestamp
         * @param seenWindowSize Size of the window for tracking seen nonce counts
         */
        public NonceInfo(long currentTime, int seenWindowSize) {
            this.timestamp = currentTime;
            seen = new boolean[seenWindowSize];
            offset = seenWindowSize / 2;
        }

        /**
         * Validate the nonce count to detect replay attacks.
         *
         * @param nonceCount Nonce count from the client
         *
         * @return {@code true} if the nonce count is valid
         */
        public synchronized boolean nonceCountValid(long nonceCount) {
            if ((count - offset) >= nonceCount || (nonceCount > count - offset + seen.length)) {
                return false;
            }
            int checkIndex = (int) ((nonceCount + offset) % seen.length);
            if (seen[checkIndex]) {
                return false;
            } else {
                seen[checkIndex] = true;
                count++;
                seen[count % seen.length] = false;
                return true;
            }
        }

        /**
         * Get the timestamp when this nonce was created.
         *
         * @return Timestamp in nanoseconds (from {@link System#nanoTime()})
         */
        public long getTimestamp() {
            return timestamp;
        }
    }


    /**
     * This enum exists because RFC 7616 and Java use different names for some digests.
     */
    public enum AuthDigest {

        /**
         * MD5 digest algorithm.
         */
        MD5("MD5", "MD5"),

        /**
         * SHA-256 digest algorithm.
         */
        SHA_256("SHA-256", "SHA-256"),

        /**
         * SHA-512/256 digest algorithm.
         */
        SHA_512_256("SHA-512/256", "SHA-512-256");

        private final String javaName;
        private final String rfcName;

        /**
         * Create a new AuthDigest instance.
         *
         * @param javaName Java standard algorithm name
         * @param rfcName  RFC algorithm name
         */
        AuthDigest(String javaName, String rfcName) {
            this.javaName = javaName;
            this.rfcName = rfcName;
        }

        /**
         * Get the Java standard name for this digest algorithm.
         *
         * @return Java algorithm name
         */
        public String getJavaName() {
            return javaName;
        }

        /**
         * Get the RFC name for this digest algorithm.
         *
         * @return RFC algorithm name
         */
        public String getRfcName() {
            return rfcName;
        }
    }
}
