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
package org.apache.catalina.filters;

import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.Serial;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import jakarta.servlet.FilterChain;
import jakarta.servlet.GenericFilter;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.catalina.AccessLog;
import org.apache.catalina.Globals;
import org.apache.catalina.util.NetMaskSet;
import org.apache.catalina.util.RequestUtil;
import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;
import org.apache.tomcat.util.buf.StringUtils;
import org.apache.tomcat.util.http.FastHttpDateFormat;
import org.apache.tomcat.util.http.parser.Forwarded;
import org.apache.tomcat.util.http.parser.Host;
import org.apache.tomcat.util.res.StringManager;

/**
 * <p>
 * Servlet filter to integrate "X-Forwarded-For" and "X-Forwarded-Proto" HTTP headers.
 * </p>
 * <p>
 * Most of the design of this Servlet Filter is a port of
 * <a href="https://httpd.apache.org/docs/trunk/mod/mod_remoteip.html">mod_remoteip</a>, this servlet filter replaces
 * the apparent client remote IP address and hostname for the request with the IP address list presented by a proxy or a
 * load balancer via a request headers (e.g. "X-Forwarded-For").
 * </p>
 * <p>
 * Another feature of this servlet filter is to replace the apparent scheme (http/https) and server port with the scheme
 * presented by a proxy or a load balancer via a request header (e.g. "X-Forwarded-Proto").
 * </p>
 * <p>
 * This servlet filter proceeds as follows:
 * </p>
 * <p>
 * If the incoming <code>request.getRemoteAddr()</code> matches the servlet filter's list of internal or trusted
 * proxies:
 * </p>
 * <ul>
 * <li>Loop on the comma-delimited list of IPs and hostnames passed by the preceding load balancer or proxy in the given
 * request's Http header named <code>$remoteIpHeader</code> (default value <code>x-forwarded-for</code>). Values are
 * processed in right-to-left order.</li>
 * <li>For each ip/host of the list:
 * <ul>
 * <li>if it matches the internal proxies list, the ip/host is swallowed</li>
 * <li>if it matches the trusted proxies list, the ip/host is added to the created proxies header</li>
 * <li>otherwise, the ip/host is declared to be the remote ip and looping is stopped.</li>
 * </ul>
 * </li>
 * <li>If the request http header named <code>$protocolHeader</code> (default value <code>X-Forwarded-Proto</code>)
 * consists only of forwards that match <code>protocolHeaderHttpsValue</code> configuration parameter (default
 * <code>https</code>) then <code>request.isSecure = true</code>, <code>request.scheme = https</code> and
 * <code>request.serverPort = 443</code>. Note that 443 can be overwritten with the <code>$httpsServerPort</code>
 * configuration parameter.</li>
 * <li>Mark the request with the attribute {@link Globals#REQUEST_FORWARDED_ATTRIBUTE} and value {@code Boolean.TRUE} to
 * indicate that this request has been forwarded by one or more proxies.</li>
 * </ul>
 * <table border="1">
 * <caption>Configuration parameters</caption>
 * <tr>
 * <th>RemoteIpFilter property</th>
 * <th>Description</th>
 * <th>Equivalent mod_remoteip directive</th>
 * <th>Format</th>
 * <th>Default Value</th>
 * </tr>
 * <tr>
 * <td>remoteIpHeader</td>
 * <td>Name of the Http Header read by this servlet filter that holds the list of traversed IP addresses starting from
 * the requesting client</td>
 * <td>RemoteIPHeader</td>
 * <td>Compliant http header name</td>
 * <td>X-Forwarded-For</td>
 * </tr>
 * <tr>
 * <td>internalProxies</td>
 * <td>A comma separated list of CIDR blocks that matches the IP addresses of the internal proxies. If they appear in
 * the <code>remoteIpHeader</code> value, they will be trusted and will not appear in the <code>proxiesHeader</code>
 * value</td>
 * <td>RemoteIPInternalProxy</td>
 * <td>Comma separated list of CIDR blocks</td>
 * <td>10.0.0.0/8,172.16.0.0/12,192.168.0.0/16,169.254.0.0/16,100.64.0.0/10,127.0.0.0/8,::1/128,fe80::/10,fc00::/7</td>
 * </tr>
 * <tr>
 * <td>proxiesHeader</td>
 * <td>Name of the http header created by this servlet filter to hold the list of proxies that have been processed in
 * the incoming <code>remoteIpHeader</code></td>
 * <td>RemoteIPProxiesHeader</td>
 * <td>Compliant http header name</td>
 * <td>X-Forwarded-By</td>
 * </tr>
 * <tr>
 * <td>trustedProxies</td>
 * <td>A comma separated list of CIDR blocks that matches the IP addresses of the internal proxies. If they appear in
 * the <code>remoteIpHeader</code> value, they will be trusted and will appear in the <code>proxiesHeader</code> value
 * </td>
 * <td>RemoteIPTrustedProxy</td>
 * <td>Comma separated list of CIDR blocks</td>
 * <td>&nbsp;</td>
 * </tr>
 * <tr>
 * <td>protocolHeader</td>
 * <td>Name of the http header read by this servlet filter that holds the protocol the client used to connect to the
 * proxy</td>
 * <td>N/A</td>
 * <td>Compliant http header name like <code>X-Forwarded-Proto</code>, <code>X-Forwarded-Ssl</code> or
 * <code>Front-End-Https</code></td>
 * <td><code>X-Forwarded-Proto</code></td>
 * </tr>
 * <tr>
 * <td>protocolHeaderHttpsValue</td>
 * <td>Value of the <code>protocolHeader</code> to indicate that it is a Https request</td>
 * <td>N/A</td>
 * <td>String like <code>https</code> or <code>ON</code></td>
 * <td><code>https</code></td>
 * </tr>
 * <tr>
 * <td>httpServerPort</td>
 * <td>Value returned by {@link ServletRequest#getServerPort()} when the <code>protocolHeader</code> indicates
 * <code>http</code> protocol</td>
 * <td>N/A</td>
 * <td>integer</td>
 * <td>80</td>
 * </tr>
 * <tr>
 * <td>httpsServerPort</td>
 * <td>Value returned by {@link ServletRequest#getServerPort()} when the <code>protocolHeader</code> indicates
 * <code>https</code> protocol</td>
 * <td>N/A</td>
 * <td>integer</td>
 * <td>443</td>
 * </tr>
 * <tr>
 * <td>forwardedStrategy</td>
 * <td>Selects the headers that describe the original request: <code>legacy</code> for the headers named by the other
 * properties, <code>rfc7239</code> for the <code>Forwarded</code> header only or <code>both</code> to use the
 * <code>Forwarded</code> header when the request has one and the legacy headers otherwise</td>
 * <td>N/A</td>
 * <td><code>legacy</code>, <code>rfc7239</code> or <code>both</code></td>
 * <td><code>legacy</code></td>
 * </tr>
 * <tr>
 * <td>enableLookups</td>
 * <td>Should a DNS lookup be performed to provide a host name when calling {@link ServletRequest#getRemoteHost()}</td>
 * <td>N/A</td>
 * <td>boolean</td>
 * <td>false</td>
 * </tr>
 * </table>
 * <hr>
 * <p>
 * <strong>Sample with internal proxies</strong>
 * </p>
 * <p>
 * RemoteIpFilter configuration:
 * </p>
 *
 * <pre>
 * &lt;filter&gt;
 *    &lt;filter-name&gt;RemoteIpFilter&lt;/filter-name&gt;
 *    &lt;filter-class&gt;org.apache.catalina.filters.RemoteIpFilter&lt;/filter-class&gt;
 *    &lt;init-param&gt;
 *       &lt;param-name&gt;internalProxies&lt;/param-name&gt;
 *       &lt;param-value&gt;192.168.0.10/31&lt;/param-value&gt;
 *    &lt;/init-param&gt;
 *    &lt;init-param&gt;
 *       &lt;param-name&gt;remoteIpHeader&lt;/param-name&gt;
 *       &lt;param-value&gt;x-forwarded-for&lt;/param-value&gt;
 *    &lt;/init-param&gt;
 *    &lt;init-param&gt;
 *       &lt;param-name&gt;proxiesHeader&lt;/param-name&gt;
 *       &lt;param-value&gt;x-forwarded-by&lt;/param-value&gt;
 *    &lt;/init-param&gt;
 *    &lt;init-param&gt;
 *       &lt;param-name&gt;protocolHeader&lt;/param-name&gt;
 *       &lt;param-value&gt;x-forwarded-proto&lt;/param-value&gt;
 *    &lt;/init-param&gt;
 * &lt;/filter&gt;
 *
 * &lt;filter-mapping&gt;
 *    &lt;filter-name&gt;RemoteIpFilter&lt;/filter-name&gt;
 *    &lt;url-pattern&gt;/*&lt;/url-pattern&gt;
 *    &lt;dispatcher&gt;REQUEST&lt;/dispatcher&gt;
 * &lt;/filter-mapping&gt;
 * </pre>
 * <table border="1">
 * <caption>Request Values</caption>
 * <tr>
 * <th>property</th>
 * <th>Value Before RemoteIpFilter</th>
 * <th>Value After RemoteIpFilter</th>
 * </tr>
 * <tr>
 * <td>request.remoteAddr</td>
 * <td>192.168.0.10</td>
 * <td>140.211.11.130</td>
 * </tr>
 * <tr>
 * <td>request.header['x-forwarded-for']</td>
 * <td>140.211.11.130, 192.168.0.10</td>
 * <td>null</td>
 * </tr>
 * <tr>
 * <td>request.header['x-forwarded-by']</td>
 * <td>null</td>
 * <td>null</td>
 * </tr>
 * <tr>
 * <td>request.header['x-forwarded-proto']</td>
 * <td>https</td>
 * <td>https</td>
 * </tr>
 * <tr>
 * <td>request.scheme</td>
 * <td>http</td>
 * <td>https</td>
 * </tr>
 * <tr>
 * <td>request.secure</td>
 * <td>false</td>
 * <td>true</td>
 * </tr>
 * <tr>
 * <td>request.serverPort</td>
 * <td>80</td>
 * <td>443</td>
 * </tr>
 * </table>
 * Note : <code>x-forwarded-by</code> header is null because only internal proxies have been traversed by the request.
 * <hr>
 * <p>
 * <strong>Sample with trusted proxies</strong>
 * </p>
 * <p>
 * RemoteIpFilter configuration:
 * </p>
 *
 * <pre>
 * &lt;filter&gt;
 *    &lt;filter-name&gt;RemoteIpFilter&lt;/filter-name&gt;
 *    &lt;filter-class&gt;org.apache.catalina.filters.RemoteIpFilter&lt;/filter-class&gt;
 *    &lt;init-param&gt;
 *       &lt;param-name&gt;internalProxies&lt;/param-name&gt;
 *       &lt;param-value&gt;192.168.0.10/31&lt;/param-value&gt;
 *    &lt;/init-param&gt;
 *    &lt;init-param&gt;
 *       &lt;param-name&gt;remoteIpHeader&lt;/param-name&gt;
 *       &lt;param-value&gt;x-forwarded-for&lt;/param-value&gt;
 *    &lt;/init-param&gt;
 *    &lt;init-param&gt;
 *       &lt;param-name&gt;proxiesHeader&lt;/param-name&gt;
 *       &lt;param-value&gt;x-forwarded-by&lt;/param-value&gt;
 *    &lt;/init-param&gt;
 *    &lt;init-param&gt;
 *       &lt;param-name&gt;trustedProxies&lt;/param-name&gt;
 *       &lt;param-value&gt;proxy1|proxy2&lt;/param-value&gt;
 *    &lt;/init-param&gt;
 * &lt;/filter&gt;
 *
 * &lt;filter-mapping&gt;
 *    &lt;filter-name&gt;RemoteIpFilter&lt;/filter-name&gt;
 *    &lt;url-pattern&gt;/*&lt;/url-pattern&gt;
 *    &lt;dispatcher&gt;REQUEST&lt;/dispatcher&gt;
 * &lt;/filter-mapping&gt;
 * </pre>
 * <table border="1">
 * <caption>Request Values</caption>
 * <tr>
 * <th>property</th>
 * <th>Value Before RemoteIpFilter</th>
 * <th>Value After RemoteIpFilter</th>
 * </tr>
 * <tr>
 * <td>request.remoteAddr</td>
 * <td>192.168.0.10</td>
 * <td>140.211.11.130</td>
 * </tr>
 * <tr>
 * <td>request.header['x-forwarded-for']</td>
 * <td>140.211.11.130, proxy1, proxy2</td>
 * <td>null</td>
 * </tr>
 * <tr>
 * <td>request.header['x-forwarded-by']</td>
 * <td>null</td>
 * <td>proxy1, proxy2</td>
 * </tr>
 * </table>
 * <p>
 * Note : <code>proxy1</code> and <code>proxy2</code> are both trusted proxies that come in <code>x-forwarded-for</code>
 * header, they both are migrated in <code>x-forwarded-by</code> header.
 * </p>
 * <hr>
 * <p>
 * <strong>Sample with internal and trusted proxies</strong>
 * </p>
 * <p>
 * RemoteIpFilter configuration:
 * </p>
 *
 * <pre>
 * &lt;filter&gt;
 *    &lt;filter-name&gt;RemoteIpFilter&lt;/filter-name&gt;
 *    &lt;filter-class&gt;org.apache.catalina.filters.RemoteIpFilter&lt;/filter-class&gt;
 *    &lt;init-param&gt;
 *       &lt;param-name&gt;internalProxies&lt;/param-name&gt;
 *       &lt;param-value&gt;192.168.0.10/31&lt;/param-value&gt;
 *    &lt;/init-param&gt;
 *    &lt;init-param&gt;
 *       &lt;param-name&gt;remoteIpHeader&lt;/param-name&gt;
 *       &lt;param-value&gt;x-forwarded-for&lt;/param-value&gt;
 *    &lt;/init-param&gt;
 *    &lt;init-param&gt;
 *       &lt;param-name&gt;proxiesHeader&lt;/param-name&gt;
 *       &lt;param-value&gt;x-forwarded-by&lt;/param-value&gt;
 *    &lt;/init-param&gt;
 *    &lt;init-param&gt;
 *       &lt;param-name&gt;trustedProxies&lt;/param-name&gt;
 *       &lt;param-value&gt;proxy1|proxy2&lt;/param-value&gt;
 *    &lt;/init-param&gt;
 * &lt;/filter&gt;
 *
 * &lt;filter-mapping&gt;
 *    &lt;filter-name&gt;RemoteIpFilter&lt;/filter-name&gt;
 *    &lt;url-pattern&gt;/*&lt;/url-pattern&gt;
 *    &lt;dispatcher&gt;REQUEST&lt;/dispatcher&gt;
 * &lt;/filter-mapping&gt;
 * </pre>
 * <table border="1">
 * <caption>Request Values</caption>
 * <tr>
 * <th>property</th>
 * <th>Value Before RemoteIpFilter</th>
 * <th>Value After RemoteIpFilter</th>
 * </tr>
 * <tr>
 * <td>request.remoteAddr</td>
 * <td>192.168.0.10</td>
 * <td>140.211.11.130</td>
 * </tr>
 * <tr>
 * <td>request.header['x-forwarded-for']</td>
 * <td>140.211.11.130, proxy1, proxy2, 192.168.0.10</td>
 * <td>null</td>
 * </tr>
 * <tr>
 * <td>request.header['x-forwarded-by']</td>
 * <td>null</td>
 * <td>proxy1, proxy2</td>
 * </tr>
 * </table>
 * <p>
 * Note : <code>proxy1</code> and <code>proxy2</code> are both trusted proxies that come in <code>x-forwarded-for</code>
 * header, they both are migrated in <code>x-forwarded-by</code> header. As <code>192.168.0.10</code> is an internal
 * proxy, it does not appear in <code>x-forwarded-by</code>.
 * </p>
 * <hr>
 * <p>
 * <strong>Sample with an untrusted proxy</strong>
 * </p>
 * <p>
 * RemoteIpFilter configuration:
 * </p>
 *
 * <pre>
 * &lt;filter&gt;
 *    &lt;filter-name&gt;RemoteIpFilter&lt;/filter-name&gt;
 *    &lt;filter-class&gt;org.apache.catalina.filters.RemoteIpFilter&lt;/filter-class&gt;
 *    &lt;init-param&gt;
 *       &lt;param-name&gt;internalProxies&lt;/param-name&gt;
 *       &lt;param-value&gt;192.168.0.10/31&lt;/param-value&gt;
 *    &lt;/init-param&gt;
 *    &lt;init-param&gt;
 *       &lt;param-name&gt;remoteIpHeader&lt;/param-name&gt;
 *       &lt;param-value&gt;x-forwarded-for&lt;/param-value&gt;
 *    &lt;/init-param&gt;
 *    &lt;init-param&gt;
 *       &lt;param-name&gt;proxiesHeader&lt;/param-name&gt;
 *       &lt;param-value&gt;x-forwarded-by&lt;/param-value&gt;
 *    &lt;/init-param&gt;
 *    &lt;init-param&gt;
 *       &lt;param-name&gt;trustedProxies&lt;/param-name&gt;
 *       &lt;param-value&gt;proxy1|proxy2&lt;/param-value&gt;
 *    &lt;/init-param&gt;
 * &lt;/filter&gt;
 *
 * &lt;filter-mapping&gt;
 *    &lt;filter-name&gt;RemoteIpFilter&lt;/filter-name&gt;
 *    &lt;url-pattern&gt;/*&lt;/url-pattern&gt;
 *    &lt;dispatcher&gt;REQUEST&lt;/dispatcher&gt;
 * &lt;/filter-mapping&gt;
 * </pre>
 * <table border="1">
 * <caption>Request Values</caption>
 * <tr>
 * <th>property</th>
 * <th>Value Before RemoteIpFilter</th>
 * <th>Value After RemoteIpFilter</th>
 * </tr>
 * <tr>
 * <td>request.remoteAddr</td>
 * <td>192.168.0.10</td>
 * <td>untrusted-proxy</td>
 * </tr>
 * <tr>
 * <td>request.header['x-forwarded-for']</td>
 * <td>140.211.11.130, untrusted-proxy, proxy1</td>
 * <td>140.211.11.130</td>
 * </tr>
 * <tr>
 * <td>request.header['x-forwarded-by']</td>
 * <td>null</td>
 * <td>proxy1</td>
 * </tr>
 * </table>
 * <p>
 * Note : <code>x-forwarded-by</code> holds the trusted proxy <code>proxy1</code>. <code>x-forwarded-for</code> holds
 * <code>140.211.11.130</code> because <code>untrusted-proxy</code> is not trusted and thus, we cannot trust that
 * <code>untrusted-proxy</code> is the actual remote ip. <code>request.remoteAddr</code> is <code>untrusted-proxy</code>
 * that is an IP verified by <code>proxy1</code>.
 * </p>
 * <hr>
 */
public class RemoteIpFilter extends GenericFilter {

    /**
     * Default constructor.
     */
    public RemoteIpFilter() {
    }

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * Wrapper for {@link HttpServletRequest} that allows modification of headers, remote address, scheme, and other
     * properties used by the RemoteIpFilter.
     */
    public static class XForwardedRequest extends HttpServletRequestWrapper {

        /**
         * Map of header names to their values.
         */
        protected final Map<String,List<String>> headers;

        /**
         * The local name of the server.
         */
        protected String localName;

        /**
         * The local port of the server.
         */
        protected int localPort;

        /**
         * The remote address of the client.
         */
        protected String remoteAddr;

        /**
         * The remote host of the client.
         */
        protected String remoteHost;

        /**
         * The scheme of the request.
         */
        protected String scheme;

        /**
         * The server name.
         */
        protected String serverName;

        /**
         * The server port.
         */
        protected int serverPort;

        /**
         * Create a new XForwardedRequest wrapper.
         *
         * @param request the request to wrap
         */
        public XForwardedRequest(HttpServletRequest request) {
            super(request);
            this.localName = request.getLocalName();
            this.localPort = request.getLocalPort();
            this.remoteAddr = request.getRemoteAddr();
            this.remoteHost = request.getRemoteHost();
            this.scheme = request.getScheme();
            this.serverName = request.getServerName();
            this.serverPort = request.getServerPort();

            headers = new HashMap<>();
            for (Enumeration<String> headerNames = request.getHeaderNames(); headerNames.hasMoreElements();) {
                String header = headerNames.nextElement();
                headers.put(header, Collections.list(request.getHeaders(header)));
            }
        }

        @Override
        public long getDateHeader(String name) {
            String value = getHeader(name);
            if (value == null) {
                return -1;
            }
            long date = FastHttpDateFormat.parseDate(value);
            if (date == -1) {
                throw new IllegalArgumentException(value);
            }
            return date;
        }

        @Override
        public String getHeader(String name) {
            Map.Entry<String,List<String>> header = getHeaderEntry(name);
            if (header == null || header.getValue() == null || header.getValue().isEmpty()) {
                return null;
            }
            return header.getValue().getFirst();
        }

        /**
         * Find the header entry for the given name (case-insensitive).
         *
         * @param name the header name to look up
         *
         * @return the header entry, or {@code null} if not found
         */
        protected Map.Entry<String,List<String>> getHeaderEntry(String name) {
            for (Map.Entry<String,List<String>> entry : headers.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(name)) {
                    return entry;
                }
            }
            return null;
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            return Collections.enumeration(headers.keySet());
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            Map.Entry<String,List<String>> header = getHeaderEntry(name);
            if (header == null || header.getValue() == null) {
                return Collections.enumeration(Collections.emptyList());
            }
            return Collections.enumeration(header.getValue());
        }

        @Override
        public int getIntHeader(String name) {
            String value = getHeader(name);
            if (value == null) {
                return -1;
            }
            return Integer.parseInt(value);
        }

        @Override
        public String getLocalName() {
            return localName;
        }

        @Override
        public int getLocalPort() {
            return localPort;
        }

        @Override
        public String getRemoteAddr() {
            return this.remoteAddr;
        }

        @Override
        public String getRemoteHost() {
            return this.remoteHost;
        }

        @Override
        public String getScheme() {
            return scheme;
        }

        @Override
        public String getServerName() {
            return serverName;
        }

        @Override
        public int getServerPort() {
            return serverPort;
        }

        /**
         * Remove a header by name.
         *
         * @param name the header name to remove
         */
        public void removeHeader(String name) {
            Map.Entry<String,List<String>> header = getHeaderEntry(name);
            if (header != null) {
                headers.remove(header.getKey());
            }
        }

        /**
         * Set a header value.
         *
         * @param name  the header name
         * @param value the header value
         */
        public void setHeader(String name, String value) {
            List<String> values = Collections.singletonList(value);
            Map.Entry<String,List<String>> header = getHeaderEntry(name);
            if (header == null) {
                headers.put(name, values);
            } else {
                header.setValue(values);
            }

        }

        /**
         * Set the local name.
         *
         * @param localName the local name
         */
        public void setLocalName(String localName) {
            this.localName = localName;
        }

        /**
         * Set the local port.
         *
         * @param localPort the local port
         */
        public void setLocalPort(int localPort) {
            this.localPort = localPort;
        }

        /**
         * Set the remote address.
         *
         * @param remoteAddr the remote address
         */
        public void setRemoteAddr(String remoteAddr) {
            this.remoteAddr = remoteAddr;
        }

        /**
         * Set the remote host.
         *
         * @param remoteHost the remote host
         */
        public void setRemoteHost(String remoteHost) {
            this.remoteHost = remoteHost;
        }

        /**
         * Set the scheme.
         *
         * @param scheme the scheme
         */
        public void setScheme(String scheme) {
            this.scheme = scheme;
        }

        /**
         * Set whether the request is secure.
         *
         * @param secure whether the request is secure
         */
        public void setSecure(boolean secure) {
            super.getRequest().setAttribute(Globals.REMOTE_IP_FILTER_SECURE, Boolean.valueOf(secure));
        }

        /**
         * Set the server name.
         *
         * @param serverName the server name
         */
        public void setServerName(String serverName) {
            this.serverName = serverName;
        }

        /**
         * Set the server port.
         *
         * @param serverPort the server port
         */
        public void setServerPort(int serverPort) {
            this.serverPort = serverPort;
        }

        @Override
        public StringBuffer getRequestURL() {
            return RequestUtil.getRequestURL(this);
        }
    }


    /**
     * Parameter name for the forwarded strategy configuration.
     *
     * @since 12.0.0-M2
     */
    protected static final String FORWARDED_STRATEGY_PARAMETER = "forwardedStrategy";

    private static final String FORWARDED_HEADER = "Forwarded";

    private enum ForwardedStrategy {
        LEGACY,
        RFC7239,
        BOTH
    }

    /**
     * Parameter name for the HTTP server port configuration.
     */
    protected static final String HTTP_SERVER_PORT_PARAMETER = "httpServerPort";

    /**
     * Parameter name for the HTTPS server port configuration.
     */
    protected static final String HTTPS_SERVER_PORT_PARAMETER = "httpsServerPort";

    /**
     * Parameter name for the internal proxies configuration.
     */
    protected static final String INTERNAL_PROXIES_PARAMETER = "internalProxies";

    // Log must be non-static as loggers are created per class-loader and this
    // Filter may be used in multiple class loaders
    private transient Log log = LogFactory.getLog(RemoteIpFilter.class);
    /**
     * String manager for internationalized messages.
     */
    protected static final StringManager sm = StringManager.getManager(RemoteIpFilter.class);

    /**
     * Parameter name for the protocol header configuration.
     */
    protected static final String PROTOCOL_HEADER_PARAMETER = "protocolHeader";

    /**
     * Parameter name for the protocol header HTTPS value configuration.
     */
    protected static final String PROTOCOL_HEADER_HTTPS_VALUE_PARAMETER = "protocolHeaderHttpsValue";

    /**
     * Parameter name for the host header configuration.
     */
    protected static final String HOST_HEADER_PARAMETER = "hostHeader";

    /**
     * Parameter name for the port header configuration.
     */
    protected static final String PORT_HEADER_PARAMETER = "portHeader";

    /**
     * Parameter name for the change local name configuration.
     */
    protected static final String CHANGE_LOCAL_NAME_PARAMETER = "changeLocalName";

    /**
     * Parameter name for the change local port configuration.
     */
    protected static final String CHANGE_LOCAL_PORT_PARAMETER = "changeLocalPort";

    /**
     * Parameter name for the proxies header configuration.
     */
    protected static final String PROXIES_HEADER_PARAMETER = "proxiesHeader";

    /**
     * Parameter name for the remote IP header configuration.
     */
    protected static final String REMOTE_IP_HEADER_PARAMETER = "remoteIpHeader";

    /**
     * Parameter name for the trusted proxies configuration.
     */
    protected static final String TRUSTED_PROXIES_PARAMETER = "trustedProxies";

    /**
     * Parameter name for the enable lookups configuration.
     */
    protected static final String ENABLE_LOOKUPS_PARAMETER = "enableLookups";

    /** The strategy used to select the headers that describe the original request. */
    private volatile ForwardedStrategy forwardedStrategy = ForwardedStrategy.LEGACY;

    /** The default HTTP server port. */
    private int httpServerPort = 80;

    /** The default HTTPS server port. */
    private int httpsServerPort = 443;

    /** The set of internal proxy addresses. */
    private NetMaskSet internalProxies =
            NetMaskSet.parse("10.0.0.0/8,172.16.0.0/12,192.168.0.0/16,169.254.0.0/16,100.64.0.0/10,127.0.0.0/8," +
                    "::1/128,fe80::/10,fc00::/7");

    /** The header used to determine the protocol. */
    private String protocolHeader = "X-Forwarded-Proto";

    /** The protocol header value that indicates HTTPS. */
    private String protocolHeaderHttpsValue = "https";

    /** The header used to determine the host. */
    private String hostHeader = null;

    /** Whether to change the local name. */
    private boolean changeLocalName = false;

    /** The header used to determine the port. */
    private String portHeader = null;

    /** Whether to change the local port. */
    private boolean changeLocalPort = false;

    /** The header used to determine the proxy chain. */
    private String proxiesHeader = "X-Forwarded-By";

    /** The header used to determine the remote IP address. */
    private String remoteIpHeader = "X-Forwarded-For";

    /** Whether to set request attributes. */
    private boolean requestAttributesEnabled = true;

    /** The set of trusted proxy addresses. */
    private NetMaskSet trustedProxies = null;

    /** Whether DNS lookups are enabled. */
    private boolean enableLookups;


    /**
     * Process the incoming request, updating the remote address, scheme, and headers based on the configured forwarded
     * headers when the request comes from a trusted proxy.
     *
     * @param request  The servlet request to be processed
     * @param response The servlet response to be created
     * @param chain    The filter chain
     *
     * @throws IOException      if an input/output error occurs
     * @throws ServletException if a servlet error occurs
     */
    public void doFilter(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {

        final ForwardedStrategy strategy = forwardedStrategy;
        boolean isInternal = isInternalProxy(request.getRemoteAddr());

        if (isInternal || isTrustedProxy(request.getRemoteAddr())) {
            XForwardedRequest xRequest = new XForwardedRequest(request);
            List<Forwarded.Element> forwardedElements = null;
            if (strategy == ForwardedStrategy.RFC7239 ||
                    strategy == ForwardedStrategy.BOTH && request.getHeader(FORWARDED_HEADER) != null) {
                forwardedElements = Forwarded.parse(request.getHeaders(FORWARDED_HEADER));
                if (forwardedElements == null) {
                    // A malformed field value could hide the element added by a trusted proxy
                    if (log.isDebugEnabled()) {
                        log.debug(sm.getString("remoteIpFilter.invalidForwardedHeader", request.getRemoteAddr()));
                    }
                    response.sendError(HttpServletResponse.SC_BAD_REQUEST);
                    return;
                }
            }
            if (forwardedElements != null) {
                processForwarded(request, xRequest, isInternal, forwardedElements);
            } else {
                processLegacy(request, xRequest, isInternal);
            }
            request.setAttribute(Globals.REQUEST_FORWARDED_ATTRIBUTE, Boolean.TRUE);

            if (log.isTraceEnabled()) {
                log.trace("Incoming request " + request.getRequestURI() + " with originalRemoteAddr [" +
                        request.getRemoteAddr() + "], originalRemoteHost=[" + request.getRemoteHost() +
                        "], originalSecure=[" + request.isSecure() + "], originalScheme=[" + request.getScheme() +
                        "], originalServerName=[" + request.getServerName() + "], originalServerPort=[" +
                        request.getServerPort() + "] will be seen as newRemoteAddr=[" + xRequest.getRemoteAddr() +
                        "], newRemoteHost=[" + xRequest.getRemoteHost() + "], newSecure=[" + xRequest.isSecure() +
                        "], newScheme=[" + xRequest.getScheme() + "], newServerName=[" + xRequest.getServerName() +
                        "], newServerPort=[" + xRequest.getServerPort() + "]");
            }
            if (requestAttributesEnabled) {
                request.setAttribute(AccessLog.REMOTE_ADDR_ATTRIBUTE, xRequest.getRemoteAddr());
                request.setAttribute(Globals.REMOTE_ADDR_ATTRIBUTE, xRequest.getRemoteAddr());
                request.setAttribute(AccessLog.REMOTE_HOST_ATTRIBUTE, xRequest.getRemoteHost());
                request.setAttribute(AccessLog.PROTOCOL_ATTRIBUTE, xRequest.getProtocol());
                request.setAttribute(AccessLog.SERVER_NAME_ATTRIBUTE, xRequest.getServerName());
                request.setAttribute(AccessLog.SERVER_PORT_ATTRIBUTE, Integer.valueOf(xRequest.getServerPort()));
            }
            chain.doFilter(xRequest, response);
        } else {
            if (log.isTraceEnabled()) {
                log.trace("Skip RemoteIpFilter for request " + request.getRequestURI() + " with originalRemoteAddr '" +
                        request.getRemoteAddr() + "'");
            }
            chain.doFilter(request, response);
        }

    }

    private void processLegacy(HttpServletRequest request, XForwardedRequest xRequest, boolean isInternal) {
        String remoteIp = null;
        Deque<String> proxiesHeaderValue = new ArrayDeque<>();
        StringBuilder concatRemoteIpHeaderValue = new StringBuilder();

        for (Enumeration<String> e = request.getHeaders(remoteIpHeader); e.hasMoreElements();) {
            if (!concatRemoteIpHeaderValue.isEmpty()) {
                concatRemoteIpHeaderValue.append(", ");
            }

            concatRemoteIpHeaderValue.append(e.nextElement());
        }

        String[] remoteIpHeaderValue = StringUtils.splitCommaSeparated(concatRemoteIpHeaderValue.toString());
        int idx;
        if (!isInternal) {
            proxiesHeaderValue.addFirst(request.getRemoteAddr());
        }
        // loop on remoteIpHeaderValue to find the first trusted remote ip and to build the proxies chain
        for (idx = remoteIpHeaderValue.length - 1; idx >= 0; idx--) {
            String currentRemoteIp = remoteIpHeaderValue[idx];
            if (currentRemoteIp.isEmpty()) {
                // Skip empty entries, such as those resulting from a
                // whitespace-only header value, rather than ending up
                // setting an empty remote address
                continue;
            }
            remoteIp = currentRemoteIp;

            if (isInternalProxy(currentRemoteIp)) {
                // do nothing, internalProxies IPs are not appended to the
            } else if (isTrustedProxy(currentRemoteIp)) {
                proxiesHeaderValue.addFirst(currentRemoteIp);
            } else {
                idx--; // decrement idx because break statement doesn't do it
                break;
            }
        }
        // continue to loop on remoteIpHeaderValue to build the new value of the remoteIpHeader
        LinkedList<String> newRemoteIpHeaderValue = new LinkedList<>();
        for (; idx >= 0; idx--) {
            String currentRemoteIp = remoteIpHeaderValue[idx];
            if (currentRemoteIp.isEmpty()) {
                continue;
            }
            newRemoteIpHeaderValue.addFirst(currentRemoteIp);
        }

        if (remoteIp != null) {

            xRequest.setRemoteAddr(remoteIp);
            if (getEnableLookups()) {
                // This isn't a lazy lookup but that would be a little more
                // invasive - mainly in XForwardedRequest - and if
                // enableLookups is true is seems reasonable that the
                // hostname will be required so look it up here.
                try {
                    InetAddress inetAddress = NetMaskSet.toInetAddress(remoteIp);
                    // We know we need a DNS look up so use getCanonicalHostName()
                    xRequest.setRemoteHost(inetAddress.getCanonicalHostName());
                } catch (UnknownHostException e) {
                    if (log.isDebugEnabled()) {
                        log.debug(sm.getString("remoteIpFilter.invalidRemoteAddress", remoteIp), e);
                    }
                    xRequest.setRemoteHost(remoteIp);
                }
            } else {
                xRequest.setRemoteHost(remoteIp);
            }

            if (proxiesHeaderValue.isEmpty()) {
                xRequest.removeHeader(proxiesHeader);
            } else {
                String commaDelimitedListOfProxies = StringUtils.join(proxiesHeaderValue);
                xRequest.setHeader(proxiesHeader, commaDelimitedListOfProxies);
            }
            if (newRemoteIpHeaderValue.isEmpty()) {
                xRequest.removeHeader(remoteIpHeader);
            } else {
                String commaDelimitedRemoteIpHeaderValue = StringUtils.join(newRemoteIpHeaderValue);
                xRequest.setHeader(remoteIpHeader, commaDelimitedRemoteIpHeaderValue);
            }
        }

        if (protocolHeader != null && !protocolHeader.isEmpty()) {
            String protocolHeaderValue = RequestUtil.getMergedHeaderValue(request, protocolHeader);
            if (protocolHeaderValue == null) {
                // Don't modify the secure, scheme and serverPort attributes
                // of the request
            } else if (isForwardedProtoHeaderValueSecure(protocolHeaderValue)) {
                xRequest.setSecure(true);
                xRequest.setScheme("https");
                setPorts(xRequest, httpsServerPort);
            } else {
                xRequest.setSecure(false);
                xRequest.setScheme("http");
                setPorts(xRequest, httpServerPort);
            }
        }

        if (hostHeader != null) {
            String hostHeaderValue = request.getHeader(hostHeader);
            if (hostHeaderValue != null) {
                try {
                    int portIndex = Host.parse(hostHeaderValue);
                    if (portIndex > -1) {
                        if (log.isDebugEnabled()) {
                            log.debug(sm.getString("remoteIpFilter.invalidHostWithPort", hostHeaderValue,
                                    hostHeader));
                        }
                        hostHeaderValue = hostHeaderValue.substring(0, portIndex);
                    }

                    xRequest.setServerName(hostHeaderValue);
                    if (isChangeLocalName()) {
                        xRequest.setLocalName(hostHeaderValue);
                    }

                } catch (IllegalArgumentException iae) {
                    if (log.isDebugEnabled()) {
                        log.debug(sm.getString("remoteIpFilter.invalidHostHeader", hostHeaderValue, hostHeader),
                                iae);
                    }
                }
            }
        }
    }

    /**
     * Checks if the given IP address is from an internal proxy.
     *
     * @param remoteIp The IP address to check
     *
     * @return {@code true} if the IP address is from an internal proxy, otherwise {@code false}
     */
    private boolean isInternalProxy(String remoteIp) {
        return checkIsCidr(internalProxies, remoteIp);
    }

    /**
     * Checks if the given IP address is from a trusted proxy.
     *
     * @param remoteIp The IP address to check
     *
     * @return {@code true} if the IP address is from a trusted proxy, otherwise {@code false}
     */
    private boolean isTrustedProxy(String remoteIp) {
        return checkIsCidr(trustedProxies, remoteIp);
    }

    private boolean checkIsCidr(NetMaskSet netMaskSet, String remoteIp) {
        if (netMaskSet == null) {
            return false;
        }
        try {
            return netMaskSet.contains(remoteIp);
        } catch (UnknownHostException uhe) {
            if (log.isDebugEnabled()) {
                log.debug(sm.getString("remoteIpFilter.invalidRemoteAddress", remoteIp), uhe);
            }
        }
        return false;
    }

    /*
     * Considers the value to be secure if it exclusively holds forwards for {@link #protocolHeaderHttpsValue}.
     */
    private boolean isForwardedProtoHeaderValueSecure(String protocolHeaderValue) {
        if (!protocolHeaderValue.contains(",")) {
            return protocolHeaderHttpsValue.equalsIgnoreCase(protocolHeaderValue);
        }
        String[] forwardedProtocols = StringUtils.splitCommaSeparated(protocolHeaderValue);
        if (forwardedProtocols.length == 0) {
            return false;
        }
        for (String forwardedProtocol : forwardedProtocols) {
            if (!protocolHeaderHttpsValue.equalsIgnoreCase(forwardedProtocol)) {
                return false;
            }
        }
        return true;
    }

    /*
     * Process the Forwarded header (RFC 7239). Element i was added by the node identified by element i+1 (or by the
     * connection peer for the last element) so the elements are consumed right to left until one that does not
     * identify a known proxy is found.
     */
    private void processForwarded(HttpServletRequest request, XForwardedRequest xRequest, boolean isInternal,
            List<Forwarded.Element> elements) {
        String remoteIp = null;
        Deque<String> proxiesHeaderValue = new ArrayDeque<>();
        if (!isInternal) {
            proxiesHeaderValue.addFirst(request.getRemoteAddr());
        }
        String proto = null;
        String host = null;

        int idx;
        for (idx = elements.size() - 1; idx >= 0; idx--) {
            Forwarded.Element element = elements.get(idx);
            if (element.isValid()) {
                // The leftmost consumed element that has a value wins
                if (element.getProto() != null) {
                    proto = element.getProto();
                }
                if (element.getHost() != null) {
                    host = element.getHost();
                }
            }
            Forwarded.Node node = element.isValid() ? element.getForNode() : null;
            if (node == null || !node.isAddress()) {
                // Unknown, obfuscated or invalid. Never use these as the remote address.
                idx--;
                break;
            }
            // Only validated IP address literals reach the proxy checks so no name resolution can occur
            remoteIp = node.getName();
            if (isInternalProxy(remoteIp)) {
                // Internal proxies are not added to the proxies header
            } else if (isTrustedProxy(remoteIp)) {
                proxiesHeaderValue.addFirst(remoteIp);
            } else {
                idx--;
                break;
            }
        }

        if (remoteIp != null) {
            xRequest.setRemoteAddr(remoteIp);
            if (getEnableLookups()) {
                try {
                    InetAddress inetAddress = NetMaskSet.toInetAddress(remoteIp);
                    xRequest.setRemoteHost(inetAddress.getCanonicalHostName());
                } catch (UnknownHostException e) {
                    if (log.isDebugEnabled()) {
                        log.debug(sm.getString("remoteIpFilter.invalidRemoteAddress", remoteIp), e);
                    }
                    xRequest.setRemoteHost(remoteIp);
                }
            } else {
                xRequest.setRemoteHost(remoteIp);
            }
        }

        if (proxiesHeaderValue.isEmpty()) {
            xRequest.removeHeader(proxiesHeader);
        } else {
            xRequest.setHeader(proxiesHeader, StringUtils.join(proxiesHeaderValue));
        }

        if (idx < 0) {
            xRequest.removeHeader(FORWARDED_HEADER);
        } else {
            List<String> remaining = new ArrayList<>();
            for (int i = 0; i <= idx; i++) {
                remaining.add(elements.get(i).toHeaderValue());
            }
            xRequest.setHeader(FORWARDED_HEADER, String.join(", ", remaining));
        }

        int port = -1;
        if (host != null) {
            try {
                int portIndex = Host.parse(host);
                String serverName = host;
                if (portIndex > -1) {
                    port = parsePort(host.substring(portIndex + 1));
                    serverName = host.substring(0, portIndex);
                }
                xRequest.setServerName(serverName);
                if (isChangeLocalName()) {
                    xRequest.setLocalName(serverName);
                }
            } catch (IllegalArgumentException iae) {
                if (log.isDebugEnabled()) {
                    log.debug(sm.getString("remoteIpFilter.invalidForwardedHost", host), iae);
                }
            }
        }

        if ("https".equalsIgnoreCase(proto)) {
            xRequest.setSecure(true);
            xRequest.setScheme("https");
            setServerPort(xRequest, port > -1 ? port : httpsServerPort);
        } else if ("http".equalsIgnoreCase(proto)) {
            xRequest.setSecure(false);
            xRequest.setScheme("http");
            setServerPort(xRequest, port > -1 ? port : httpServerPort);
        } else if (port > -1) {
            setServerPort(xRequest, port);
        }
    }

    private int parsePort(String value) {
        try {
            int port = Integer.parseInt(value);
            if (port >= 1 && port <= 65535) {
                return port;
            }
        } catch (NumberFormatException nfe) {
            // Ignore the port
        }
        return -1;
    }

    private void setServerPort(XForwardedRequest xrequest, int port) {
        xrequest.setServerPort(port);
        if (isChangeLocalPort()) {
            xrequest.setLocalPort(port);
        }
    }

    private void setPorts(XForwardedRequest xrequest, int defaultPort) {
        int port = defaultPort;
        if (getPortHeader() != null) {
            String portHeaderValue = xrequest.getHeader(getPortHeader());
            if (portHeaderValue != null) {
                try {
                    port = Integer.parseInt(portHeaderValue);
                } catch (NumberFormatException nfe) {
                    if (log.isDebugEnabled()) {
                        log.debug(sm.getString("remoteIpFilter.invalidPort", portHeaderValue, getPortHeader()), nfe);
                    }
                }
                if (port < 1 || port > 65535) {
                    if (log.isDebugEnabled()) {
                        log.debug(sm.getString("remoteIpFilter.invalidPort", portHeaderValue, getPortHeader()));
                    }
                    port = defaultPort;
                }
            }
        }
        xrequest.setServerPort(port);
        if (isChangeLocalPort()) {
            xrequest.setLocalPort(port);
        }
    }

    /**
     * Wrap the incoming <code>request</code> in a {@link XForwardedRequest} if the http header
     * <code>x-forwarded-for</code> is not empty. {@inheritDoc}
     */
    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        if (request instanceof HttpServletRequest && response instanceof HttpServletResponse) {
            doFilter((HttpServletRequest) request, (HttpServletResponse) response, chain);
        } else {
            chain.doFilter(request, response);
        }
    }

    /**
     * Obtain the strategy used to select the headers that describe the original request.
     *
     * @return One of <code>legacy</code>, <code>rfc7239</code> or <code>both</code>
     *
     * @since 12.0.0-M2
     */
    public String getForwardedStrategy() {
        return forwardedStrategy.name().toLowerCase(Locale.ENGLISH);
    }

    /**
     * Set the strategy used to select the headers that describe the original request. With <code>legacy</code> the
     * <code>X-Forwarded-*</code> style headers are used and the <code>Forwarded</code> header (RFC 7239) is ignored.
     * With <code>rfc7239</code> only the <code>Forwarded</code> header is used. With <code>both</code> the
     * <code>Forwarded</code> header is used if the request has one and the legacy headers are used otherwise. The
     * two sources are never combined for a single request.
     *
     * @param forwardedStrategy One of <code>legacy</code>, <code>rfc7239</code> or <code>both</code>, ignoring case
     *
     * @throws IllegalArgumentException If the value is not one of the permitted values
     *
     * @since 12.0.0-M2
     */
    public void setForwardedStrategy(String forwardedStrategy) {
        ForwardedStrategy strategy = null;
        if (forwardedStrategy != null) {
            for (ForwardedStrategy candidate : ForwardedStrategy.values()) {
                if (candidate.name().equalsIgnoreCase(forwardedStrategy)) {
                    strategy = candidate;
                    break;
                }
            }
        }
        if (strategy == null) {
            throw new IllegalArgumentException(
                    sm.getString("remoteIpFilter.invalidForwardedStrategy", forwardedStrategy));
        }
        this.forwardedStrategy = strategy;
    }

    /**
     * Returns whether the local name is changed by this filter.
     *
     * @return true if the local name is changed
     */
    public boolean isChangeLocalName() {
        return changeLocalName;
    }

    /**
     * Returns whether the local port is changed by this filter.
     *
     * @return true if the local port is changed
     */
    public boolean isChangeLocalPort() {
        return changeLocalPort;
    }

    /**
     * Returns the configured HTTPS server port.
     *
     * @return the HTTPS server port
     */
    public int getHttpsServerPort() {
        return httpsServerPort;
    }

    /**
     * Obtain the currently configured internal proxies.
     *
     * @return The currently configured internal proxies.
     */
    public String getInternalProxies() {
        if (internalProxies != null) {
            return internalProxies.toString();
        } else {
            return null;
        }
    }

    /**
     * Returns the configured protocol header name.
     *
     * @return the protocol header name
     */
    public String getProtocolHeader() {
        return protocolHeader;
    }

    /**
     * Returns the configured port header name.
     *
     * @return the port header name
     */
    public String getPortHeader() {
        return portHeader;
    }

    /**
     * Returns the configured HTTPS value for the protocol header.
     *
     * @return the protocol header HTTPS value
     */
    public String getProtocolHeaderHttpsValue() {
        return protocolHeaderHttpsValue;
    }

    /**
     * Returns the configured proxies header name.
     *
     * @return the proxies header name
     */
    public String getProxiesHeader() {
        return proxiesHeader;
    }

    /**
     * Returns the configured remote IP header name.
     *
     * @return the remote IP header name
     */
    public String getRemoteIpHeader() {
        return remoteIpHeader;
    }

    /**
     * Returns whether request attributes for access logging are enabled.
     *
     * @see #setRequestAttributesEnabled(boolean)
     *
     * @return <code>true</code> if the attributes will be logged, otherwise <code>false</code>
     */
    public boolean getRequestAttributesEnabled() {
        return requestAttributesEnabled;
    }

    /**
     * Obtain the currently configured trusted proxies.
     *
     * @return The currently configured trusted proxies.
     */
    public String getTrustedProxies() {
        if (trustedProxies != null) {
            return trustedProxies.toString();
        } else {
            return null;
        }
    }

    /**
     * Returns whether DNS lookups are enabled for remote address resolution.
     *
     * @return true if DNS lookups are enabled
     */
    public boolean getEnableLookups() {
        return enableLookups;
    }

    @Override
    public void init() throws ServletException {
        if (getInitParameter(INTERNAL_PROXIES_PARAMETER) != null) {
            setInternalProxies(getInitParameter(INTERNAL_PROXIES_PARAMETER));
        }

        if (getInitParameter(FORWARDED_STRATEGY_PARAMETER) != null) {
            setForwardedStrategy(getInitParameter(FORWARDED_STRATEGY_PARAMETER));
        }

        if (getInitParameter(PROTOCOL_HEADER_PARAMETER) != null) {
            setProtocolHeader(getInitParameter(PROTOCOL_HEADER_PARAMETER));
        }

        if (getInitParameter(PROTOCOL_HEADER_HTTPS_VALUE_PARAMETER) != null) {
            setProtocolHeaderHttpsValue(getInitParameter(PROTOCOL_HEADER_HTTPS_VALUE_PARAMETER));
        }

        if (getInitParameter(HOST_HEADER_PARAMETER) != null) {
            setHostHeader(getInitParameter(HOST_HEADER_PARAMETER));
        }

        if (getInitParameter(PORT_HEADER_PARAMETER) != null) {
            setPortHeader(getInitParameter(PORT_HEADER_PARAMETER));
        }

        if (getInitParameter(CHANGE_LOCAL_NAME_PARAMETER) != null) {
            setChangeLocalName(Boolean.parseBoolean(getInitParameter(CHANGE_LOCAL_NAME_PARAMETER)));
        }

        if (getInitParameter(CHANGE_LOCAL_PORT_PARAMETER) != null) {
            setChangeLocalPort(Boolean.parseBoolean(getInitParameter(CHANGE_LOCAL_PORT_PARAMETER)));
        }

        if (getInitParameter(PROXIES_HEADER_PARAMETER) != null) {
            setProxiesHeader(getInitParameter(PROXIES_HEADER_PARAMETER));
        }

        if (getInitParameter(REMOTE_IP_HEADER_PARAMETER) != null) {
            setRemoteIpHeader(getInitParameter(REMOTE_IP_HEADER_PARAMETER));
        }

        if (getInitParameter(TRUSTED_PROXIES_PARAMETER) != null) {
            setTrustedProxies(getInitParameter(TRUSTED_PROXIES_PARAMETER));
        }

        if (getInitParameter(HTTP_SERVER_PORT_PARAMETER) != null) {
            try {
                setHttpServerPort(Integer.parseInt(getInitParameter(HTTP_SERVER_PORT_PARAMETER)));
            } catch (NumberFormatException e) {
                throw new NumberFormatException(sm.getString("remoteIpFilter.invalidNumber", HTTP_SERVER_PORT_PARAMETER,
                        e.getLocalizedMessage()));
            }
        }

        if (getInitParameter(HTTPS_SERVER_PORT_PARAMETER) != null) {
            try {
                setHttpsServerPort(Integer.parseInt(getInitParameter(HTTPS_SERVER_PORT_PARAMETER)));
            } catch (NumberFormatException e) {
                throw new NumberFormatException(sm.getString("remoteIpFilter.invalidNumber",
                        HTTPS_SERVER_PORT_PARAMETER, e.getLocalizedMessage()));
            }
        }

        if (getInitParameter(ENABLE_LOOKUPS_PARAMETER) != null) {
            setEnableLookups(Boolean.parseBoolean(getInitParameter(ENABLE_LOOKUPS_PARAMETER)));
        }
    }

    /**
     * <p>
     * If <code>true</code>, the return values for both {@link ServletRequest#getLocalName()} and
     * {@link ServletRequest#getServerName()} will be modified by this Filter rather than just
     * {@link ServletRequest#getServerName()}.
     * </p>
     * <p>
     * Default value : <code>false</code>
     * </p>
     *
     * @param changeLocalName The new flag value
     */
    public void setChangeLocalName(boolean changeLocalName) {
        this.changeLocalName = changeLocalName;
    }

    /**
     * <p>
     * If <code>true</code>, the return values for both {@link ServletRequest#getLocalPort()} and
     * {@link ServletRequest#getServerPort()} will be modified by this Filter rather than just
     * {@link ServletRequest#getServerPort()}.
     * </p>
     * <p>
     * Default value : <code>false</code>
     * </p>
     *
     * @param changeLocalPort The new flag value
     */
    public void setChangeLocalPort(boolean changeLocalPort) {
        this.changeLocalPort = changeLocalPort;
    }

    /**
     * <p>
     * Server Port value if the {@link #protocolHeader} indicates HTTP (i.e. {@link #protocolHeader} is not null and has
     * a value different of {@link #protocolHeaderHttpsValue}).
     * </p>
     * <p>
     * Default value : 80
     * </p>
     *
     * @param httpServerPort The server port to use
     */
    public void setHttpServerPort(int httpServerPort) {
        this.httpServerPort = httpServerPort;
    }

    /**
     * <p>
     * Server Port value if the {@link #protocolHeader} indicates HTTPS
     * </p>
     * <p>
     * Default value : 443
     * </p>
     *
     * @param httpsServerPort The server port to use
     */
    public void setHttpsServerPort(int httpsServerPort) {
        this.httpsServerPort = httpsServerPort;
    }

    /**
     * Set the internal proxies as a comma separated list of CIDR blocks.
     *
     * @param internalProxies The new internal proxies
     */
    public void setInternalProxies(String internalProxies) {
        if (internalProxies == null || internalProxies.isEmpty()) {
            this.internalProxies = null;
        } else {
            this.internalProxies = NetMaskSet.parse(internalProxies);
        }
    }

    /**
     * <p>
     * Header that holds the incoming host, usually named <code>X-Forwarded-Host</code>.
     * </p>
     * <p>
     * Default value : <code>null</code>
     * </p>
     *
     * @param hostHeader The header name
     */
    public void setHostHeader(String hostHeader) {
        this.hostHeader = hostHeader;
    }

    /**
     * <p>
     * Header that holds the incoming port, usually named <code>X-Forwarded-Port</code>. If <code>null</code>,
     * {@link #httpServerPort} or {@link #httpsServerPort} will be used.
     * </p>
     * <p>
     * Default value : <code>null</code>
     * </p>
     *
     * @param portHeader The header name
     */
    public void setPortHeader(String portHeader) {
        this.portHeader = portHeader;
    }

    /**
     * <p>
     * Header that holds the incoming protocol, usually named <code>X-Forwarded-Proto</code>. If <code>null</code>,
     * request.scheme and request.secure will not be modified.
     * </p>
     * <p>
     * Default value : <code>X-Forwarded-Proto</code>
     * </p>
     *
     * @param protocolHeader The header name
     */
    public void setProtocolHeader(String protocolHeader) {
        this.protocolHeader = protocolHeader;
    }

    /**
     * <p>
     * Case-insensitive value of the protocol header to indicate that the incoming http request uses HTTPS.
     * </p>
     * <p>
     * Default value : <code>https</code>
     * </p>
     *
     * @param protocolHeaderHttpsValue The header value
     */
    public void setProtocolHeaderHttpsValue(String protocolHeaderHttpsValue) {
        this.protocolHeaderHttpsValue = protocolHeaderHttpsValue;
    }

    /**
     * <p>
     * The proxiesHeader directive specifies a header into which mod_remoteip will collect a list of all of the
     * intermediate client IP addresses trusted to resolve the actual remote IP. Note that intermediate
     * RemoteIPTrustedProxy addresses are recorded in this header, while any intermediate RemoteIPInternalProxy
     * addresses are discarded.
     * </p>
     * <p>
     * Name of the http header that holds the list of trusted proxies that has been traversed by the http request.
     * </p>
     * <p>
     * The value of this header can be comma-delimited.
     * </p>
     * <p>
     * Default value : <code>X-Forwarded-By</code>
     * </p>
     *
     * @param proxiesHeader The header name
     */
    public void setProxiesHeader(String proxiesHeader) {
        this.proxiesHeader = proxiesHeader;
    }

    /**
     * <p>
     * Name of the http header from which the remote ip is extracted.
     * </p>
     * <p>
     * The value of this header can be comma-delimited.
     * </p>
     * <p>
     * Default value : <code>X-Forwarded-For</code>
     * </p>
     *
     * @param remoteIpHeader The header name
     */
    public void setRemoteIpHeader(String remoteIpHeader) {
        this.remoteIpHeader = remoteIpHeader;
    }

    /**
     * Should this filter set request attributes for IP address, Hostname, protocol and port used for the request? These
     * are typically used in conjunction with an {@link AccessLog} which will otherwise log the original values. Default
     * is <code>true</code>. The attributes set are:
     * <ul>
     * <li>org.apache.catalina.AccessLog.RemoteAddr</li>
     * <li>org.apache.catalina.AccessLog.RemoteHost</li>
     * <li>org.apache.catalina.AccessLog.Protocol</li>
     * <li>org.apache.catalina.AccessLog.ServerPort</li>
     * <li>org.apache.tomcat.remoteAddr</li>
     * </ul>
     *
     * @param requestAttributesEnabled <code>true</code> causes the attributes to be set, <code>false</code> disables
     *                                     the setting of the attributes.
     */
    public void setRequestAttributesEnabled(boolean requestAttributesEnabled) {
        this.requestAttributesEnabled = requestAttributesEnabled;
    }

    /**
     * Set the trusted proxies as a comma separated list of CIDR blocks.
     *
     * @param trustedProxies The new trusted proxies
     */
    public void setTrustedProxies(String trustedProxies) {
        if (trustedProxies == null || trustedProxies.isEmpty()) {
            this.trustedProxies = null;
        } else {
            this.trustedProxies = NetMaskSet.parse(trustedProxies);
        }
    }

    /**
     * Set whether DNS lookups are enabled.
     *
     * @param enableLookups {@code true} to enable DNS lookups
     */
    public void setEnableLookups(boolean enableLookups) {
        this.enableLookups = enableLookups;
    }

    /*
     * Log objects are not Serializable but this Filter is because it extends GenericFilter. Tomcat won't serialize a
     * Filter but in case something else does...
     */
    /**
     * Restores the log after deserialization.
     *
     * @param ois the object input stream
     *
     * @throws ClassNotFoundException if the class is not found
     * @throws IOException            if an I/O error occurs
     */
    @Serial
    private void readObject(ObjectInputStream ois) throws ClassNotFoundException, IOException {
        ois.defaultReadObject();
        log = LogFactory.getLog(RemoteIpFilter.class);
    }
}
