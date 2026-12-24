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
package org.apache.catalina.util;

import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;

import jakarta.servlet.http.HttpServletRequest;

import org.apache.catalina.connector.Connector;
import org.apache.catalina.connector.Request;
import org.apache.tomcat.util.buf.EncodedSolidusHandling;
import org.apache.tomcat.util.buf.UDecoder;
import org.apache.tomcat.util.res.StringManager;

/**
 * General purpose request parsing and encoding utility methods.
 */
public final class RequestUtil {

    private static final StringManager sm = StringManager.getManager(RequestUtil.class);

    // Marker for 'no candidate has matched the context path yet'. -1 is used to represent the end of the URI.
    private static final int NO_MATCH = -2;

    /**
     * Default constructor.
     */
    public RequestUtil() {
    }

    /**
     * Build an appropriate return value for {@link HttpServletRequest#getRequestURL()} based on the provided request
     * object. Note that this will also work for instances of {@link jakarta.servlet.http.HttpServletRequestWrapper}.
     *
     * @param request The request object for which the URL should be built
     *
     * @return The request URL for the given request object
     */
    public static StringBuffer getRequestURL(HttpServletRequest request) {
        StringBuffer url = new StringBuffer();
        url.append(request.getScheme());
        url.append("://");
        url.append(request.getServerName());
        int port = getNonDefaultPort(request);
        if (port != -1) {
            url.append(':');
            url.append(port);
        }
        url.append(request.getRequestURI());

        return url;
    }


    /**
     * Build the host, and the port if it is not the default for the scheme, for the provided request object.
     *
     * @param request The request object for which the host should be built
     *
     * @return The host and, if required, the port for the given request object
     */
    public static String getHost(HttpServletRequest request) {
        int port = getNonDefaultPort(request);
        if (port == -1) {
            return request.getServerName();
        }
        return request.getServerName() + ':' + port;
    }


    /**
     * Obtain the value of the host header for the provided request object. HTTP/2 requests use
     * <code>:authority</code> rather than a host header, so for an HTTP/2 request that has no host header the value is
     * built from the server name and port of the request. Those normally come from <code>:authority</code> but they
     * are the effective values, so they reflect a <code>proxyName</code> or <code>proxyPort</code> configured for
     * the Connector and any change made by the <code>RemoteIpValve</code> or the <code>RemoteIpFilter</code>.
     *
     * @param request The request object for which the value of the host header should be obtained
     *
     * @return The value of the host header, or {@code null} if the request has neither a host header nor an equivalent
     */
    public static String getHostHeader(HttpServletRequest request) {
        String host = request.getHeader("host");
        if (host == null && "HTTP/2.0".equals(request.getProtocol())) {
            host = getHost(request);
        }
        return host;
    }


    private static int getNonDefaultPort(HttpServletRequest request) {
        String scheme = request.getScheme();
        int port = request.getServerPort();
        if (port < 0) {
            // Work around java.net.URL bug
            port = 80;
        }
        if ((scheme.equals("http") && (port != 80)) || (scheme.equals("https") && (port != 443))) {
            return port;
        }
        return -1;
    }


    /**
     * Strip parameters for given path.
     *
     * @param input   the input path
     * @param request the request to add the parameters to
     *
     * @return the cleaned path
     */
    public static String stripPathParams(String input, Request request) {
        // Shortcut
        if (input.indexOf(';') < 0) {
            return input;
        }

        StringBuilder sb = new StringBuilder(input.length());
        int pos = 0;
        int limit = input.length();
        while (pos < limit) {
            int nextSemiColon = input.indexOf(';', pos);
            if (nextSemiColon < 0) {
                nextSemiColon = limit;
            }
            sb.append(input, pos, nextSemiColon);
            int followingSlash = input.indexOf('/', nextSemiColon);
            if (followingSlash < 0) {
                pos = limit;
            } else {
                pos = followingSlash;
            }
            if (request != null && nextSemiColon + 1 < pos) {
                String pathVariablesString = input.substring(nextSemiColon + 1, pos);
                String[] pathVariables = pathVariablesString.split(";");
                for (String pathVariable : pathVariables) {
                    int equals = pathVariable.indexOf('=');
                    if (equals > -1 && equals + 1 < pathVariable.length()) {
                        String name = pathVariable.substring(0, equals);
                        String value = pathVariable.substring(equals + 1);
                        request.addPathParameter(name, value);
                    }
                }
            }
        }

        return sb.toString();
    }


    /**
     * Tests whether the provided URL is for a resource contained within the same web application as the request.
     *
     * @param request The request to test
     * @param url     The URL to test
     *
     * @return {@code true} if the provided URL is for a resource contained within the same web application as the
     *             request, otherwise {@code false}
     */
    public static boolean isSameWebApplication(HttpServletRequest request, URL url) {
        // Does this URL match down to (and including) the context path?
        if (!request.getScheme().equalsIgnoreCase(url.getProtocol())) {
            return false;
        }
        if (!request.getServerName().equalsIgnoreCase(url.getHost())) {
            return false;
        }
        int serverPort = request.getServerPort();
        if (serverPort == -1) {
            if ("https".equals(request.getScheme())) {
                serverPort = 443;
            } else {
                serverPort = 80;
            }
        }
        int urlPort = url.getPort();
        if (urlPort == -1) {
            if ("https".equals(url.getProtocol())) {
                urlPort = 443;
            } else {
                urlPort = 80;
            }
        }
        if (serverPort != urlPort) {
            return false;
        }

        /*
         * May not be perfect, but make a best efforts attempt to determine whether the URL belongs to current request
         * or not.
         *
         * Stripping of path parameters, decoding and normalization should all be unnecessary but are included here as
         * hardening against the application using untrusted data when constructing the URL.
         */
        String urlPath = url.getPath();
        urlPath = stripPathParams(urlPath, null);
        urlPath = UDecoder.URLDecode(urlPath, StandardCharsets.UTF_8);
        urlPath = org.apache.tomcat.util.http.RequestUtil.normalize(urlPath);
        if (urlPath == null) {
            // Normalization failed. Path tried to escape the root.
            return false;
        }

        // Context path will not end with "/"
        String requestContextPath = request.getServletContext().getContextPath();

        if (urlPath.equals(requestContextPath) || urlPath.startsWith(requestContextPath + "/")) {
            return true;
        }

        return false;
    }


    /**
     * Behaves the same way as {@link HttpServletRequest#getHeader(String)} but with the addition that, if multiple
     * headers of the specified name are present, the values are concatenated (with commas) before returning a single
     * combined value.
     *
     * @param request    The request from which the header value(s) should be retrieved
     * @param headerName The name of the HTTP header for which the merged value should be obtained
     *
     * @return The merged value for the given HTTP header.
     */
    public static String getMergedHeaderValue(HttpServletRequest request, String headerName) {
        Enumeration<String> values = request.getHeaders(headerName);
        if (!values.hasMoreElements()) {
            return null;
        }
        StringBuilder result = new StringBuilder();
        result.append(values.nextElement());
        while (values.hasMoreElements()) {
            result.append(',');
            result.append(values.nextElement());
        }
        return result.toString();
    }


    /**
     * Obtains the original, encoded, non-normalized (including sequences of multiple '/') context path as provided by
     * the user agent.
     *
     * @param connector          The Connector on which the request was received
     * @param httpServletRequest The request from which the original context path should be extracted
     *
     * @return The original, encoded, non-normalized context path
     */
    public static String getContextPathEncoded(Connector connector, HttpServletRequest httpServletRequest) {

        String canonicalContextPath = httpServletRequest.getServletContext().getContextPath();
        int lastSlash = slashCount(canonicalContextPath);
        // Special case handling for the root context
        if (lastSlash == 0) {
            return "";
        }

        String uri = httpServletRequest.getRequestURI();
        EncodedSolidusHandling encodedSolidusHandling = connector.getEncodedSolidusHandlingInternal();
        EncodedSolidusHandling encodedReverseSolidusHandling = connector.getEncodedReverseSolidusHandlingInternal();

        int pos = 0;
        char[] uriChars = uri.toCharArray();
        // Need at least the number of slashes in the context path
        while (lastSlash > 0) {
            pos = nextSlash(uriChars, pos + 1, encodedSolidusHandling, encodedReverseSolidusHandling);
            if (pos == -1) {
                break;
            }
            lastSlash--;
        }
        /*
         * Now allow for path parameters, normalization and/or encoding. Essentially, keep extending the candidate path
         * up to the next slash until the decoded and normalized candidate path (with the path parameters removed) is
         * the same as the canonical path.
         *
         * There may be more than one candidate that matches. For example, /examples/../examples matches the context
         * path /examples as does /examples. If the remainder of the URI after the first candidate climbs out of the
         * context (e.g. /../examples/foo or /a/b/../../../examples/foo) then the context path in the URI must be
         * longer. Keep going until a candidate that matches is followed by a remainder that stays within the
         * context. If there isn't one, fall back to the first match, which is what was returned before the remainder
         * was considered. That should only be possible for a URI that the connector would not have mapped to this
         * context in which case no candidate can be used for a dispatch.
         */
        int firstMatchPos = NO_MATCH;
        while (true) {
            String candidate = pos == -1 ? uri : uri.substring(0, pos);
            candidate = removePathParameters(candidate);
            try {
                candidate = decode(candidate, connector);
                candidate = org.apache.tomcat.util.http.RequestUtil.normalize(candidate);
            } catch (IllegalArgumentException iae) {
                // Invalid or rejected encoding. This candidate can't match.
                candidate = null;
            }
            if (canonicalContextPath.equals(candidate)) {
                if (firstMatchPos == NO_MATCH) {
                    firstMatchPos = pos;
                }
                if (pos == -1 || isRemainderWithinContext(uri.substring(pos), connector)) {
                    return pos == -1 ? uri : uri.substring(0, pos);
                }
            }
            if (pos == -1) {
                break;
            }
            pos = nextSlash(uriChars, pos + 1, encodedSolidusHandling, encodedReverseSolidusHandling);
        }

        if (firstMatchPos != NO_MATCH) {
            return firstMatchPos == -1 ? uri : uri.substring(0, firstMatchPos);
        }

        // Should never happen
        throw new IllegalStateException(sm.getString("requestUtil.getContextPath.ise", canonicalContextPath, uri));
    }


    /**
     * Does the remainder of the URI, after the context path, stay within the context once path parameters have been
     * removed, it has been decoded and normalized? This is the same processing that is applied to the path of a
     * dispatch so a remainder that fails this test could not be used for one. The decoding must follow the connector's
     * configuration for encoded solidus and reverse solidus. If, for example, they are passed through, an encoded
     * solidus is part of a path segment and not a separator so it can not be part of a '..' that leaves the context.
     */
    private static boolean isRemainderWithinContext(String remainder, Connector connector) {
        String path = removePathParameters(remainder);
        try {
            path = decode(path, connector);
        } catch (IllegalArgumentException iae) {
            /*
             * Invalid or, more likely, rejected encoding. A request with such a URI would have been rejected before
             * it was processed. Don't look for a longer context path.
             */
            return true;
        }
        return org.apache.tomcat.util.http.RequestUtil.normalize(path) != null;
    }


    /**
     * Decode part of a request URI using the connector's configuration for encoded solidus and reverse solidus. These
     * must be handled in the same way as when the connector processed the request URI. If, for example, they are
     * passed through, an encoded solidus is part of a path segment and not a separator.
     */
    private static String decode(String input, Connector connector) {
        return UDecoder.URLDecode(input, connector.getURICharset(), connector.getEncodedSolidusHandlingInternal(),
                connector.getEncodedReverseSolidusHandlingInternal());
    }


    private static String removePathParameters(String input) {
        int nextSemiColon = input.indexOf(';');
        // Shortcut
        if (nextSemiColon == -1) {
            return input;
        }
        StringBuilder result = new StringBuilder(input.length());
        result.append(input, 0, nextSemiColon);
        while (true) {
            int nextSlash = input.indexOf('/', nextSemiColon);
            if (nextSlash == -1) {
                break;
            }
            nextSemiColon = input.indexOf(';', nextSlash);
            if (nextSemiColon == -1) {
                result.append(input.substring(nextSlash));
                break;
            } else {
                result.append(input, nextSlash, nextSemiColon);
            }
        }

        return result.toString();
    }


    private static int nextSlash(char[] uri, int startPos, EncodedSolidusHandling encodedSolidusHandling,
            EncodedSolidusHandling encodedReverseSolidusHandling) {
        int len = uri.length;
        int pos = startPos;
        // Skip any run of adjacent slashes so each candidate prefix ends after a non-empty path segment.
        while (pos < len && uri[pos] == '/') {
            pos++;
        }
        while (pos < len) {
            if (uri[pos] == '/') {
                return pos;
            } else if (uri[pos] == ';') {
                /*
                 * Path parameters are removed before the URI is decoded so anything that looks like an encoded solidus
                 * (or reverse solidus) within them is not a separator. Skip to the end of the path parameters which is
                 * the next solidus.
                 */
                do {
                    pos++;
                } while (pos < len && uri[pos] != '/');
                return pos < len ? pos : -1;
            } else if (uri[pos] == '%' && pos + 2 < len) {
                // An encoded solidus (or reverse solidus) is a separator if the connector decodes it
                if (encodedSolidusHandling == EncodedSolidusHandling.DECODE && uri[pos + 1] == '2' &&
                        (uri[pos + 2] == 'f' || uri[pos + 2] == 'F')) {
                    return pos;
                } else if (encodedReverseSolidusHandling == EncodedSolidusHandling.DECODE && uri[pos + 1] == '5' &&
                        (uri[pos + 2] == 'c' || uri[pos + 2] == 'C')) {
                    return pos;
                }
            }
            pos++;
        }
        return -1;
    }


    private static int slashCount(String uri) {
        int result = 0;
        int start = 0;
        while ((start = uri.indexOf('/', start)) > -1) {
            start++;
            result++;
        }

        return result;
    }
}
