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

import java.nio.charset.Charset;

import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

import org.apache.catalina.Context;
import org.apache.catalina.connector.Connector;
import org.apache.catalina.connector.Request;
import org.apache.catalina.mapper.MappingData;
import org.easymock.EasyMock;

public class TestRequestUtil {

    @Test
    public void testGetContextPathEncodedRoot() {
        doTestGetContextPathEncoded("", "/foo/bar", "");
    }


    @Test
    public void testGetContextPathEncodedSimple() {
        doTestGetContextPathEncoded("/examples", "/examples/async/async0", "/examples");
    }


    @Test
    public void testGetContextPathEncodedNoServletPath() {
        doTestGetContextPathEncoded("/examples", "/examples", "/examples");
    }


    @Test
    public void testGetContextPathEncodedMultiSegment() {
        doTestGetContextPathEncoded("/a/b", "/a/b/c/d", "/a/b");
    }


    @Test
    public void testGetContextPathEncodedPathParameters() {
        doTestGetContextPathEncoded("/examples", "/examples;a=b/async/async0", "/examples;a=b");
    }


    @Test
    public void testGetContextPathEncodedEncoded() {
        doTestGetContextPathEncoded("/ex amples", "/ex%20amples/async/async0", "/ex%20amples");
    }


    @Test
    public void testGetContextPathEncodedMultipleSlashes() {
        doTestGetContextPathEncoded("/examples", "/examples//async/async0", "/examples");
    }


    /*
     * The context path is reached via a path that is normalized by the container.
     */
    @Test
    public void testGetContextPathEncodedLeadingDotSegments() {
        doTestGetContextPathEncoded("/examples", "/a/b/../../examples/async/async0", "/a/b/../../examples");
    }


    /*
     * The first candidate that matches is followed by '..' so the context path must be longer. If it isn't, the
     * remainder of the URI is not within the context.
     */
    @Test
    public void testGetContextPathEncodedDotSegmentsAfterContext() {
        doTestGetContextPathEncoded("/examples", "/examples/../examples/async/async0", "/examples/../examples");
    }


    @Test
    public void testGetContextPathEncodedDotSegmentsAfterContextRepeated() {
        doTestGetContextPathEncoded("/examples", "/examples/../examples/../examples/async/async0",
                "/examples/../examples/../examples");
    }


    @Test
    public void testGetContextPathEncodedEncodedDotSegmentsAfterContext() {
        doTestGetContextPathEncoded("/examples", "/examples/%2e%2e/examples/async/async0",
                "/examples/%2e%2e/examples");
        doTestGetContextPathEncoded("/examples", "/examples/.%2E/examples/async/async0", "/examples/.%2E/examples");
    }


    @Test
    public void testGetContextPathEncodedDotSegmentsWithPathParameterAfterContext() {
        doTestGetContextPathEncoded("/examples", "/examples/..;x=y/examples/async/async0",
                "/examples/..;x=y/examples");
    }


    @Test
    public void testGetContextPathEncodedMultiSegmentDotSegmentsAfterContext() {
        doTestGetContextPathEncoded("/a/b", "/a/b/../b/c/d", "/a/b/../b");
    }


    /*
     * The dot segments that climb out of the context do not immediately follow the first match for the context path.
     */
    @Test
    public void testGetContextPathEncodedDotSegmentsLaterClimbOutOfContext() {
        doTestGetContextPathEncoded("/examples", "/examples/a/../../examples/async/async0",
                "/examples/a/../../examples");
        doTestGetContextPathEncoded("/examples", "/examples/a/b/c/../../../../examples/async/async0",
                "/examples/a/b/c/../../../../examples");
        doTestGetContextPathEncoded("/examples", "/examples/a/b/c/../../../../examples/a/../b",
                "/examples/a/b/c/../../../../examples");
    }


    /*
     * Enough dot segments to reach the context path but not to climb out of the context.
     */
    @Test
    public void testGetContextPathEncodedDotSegmentsReturnToContext() {
        doTestGetContextPathEncoded("/examples", "/examples/a/b/c/../../..", "/examples");
        doTestGetContextPathEncoded("/examples", "/examples/a/b/c/../../../d", "/examples");
    }


    /*
     * Dot segments that are within the servlet path / path info (do not climb out of the context) are not part of the
     * context path.
     */
    @Test
    public void testGetContextPathEncodedDotSegmentsWithinContext() {
        doTestGetContextPathEncoded("/examples", "/examples/foo/../bar", "/examples");
        doTestGetContextPathEncoded("/examples", "/examples/./bar", "/examples");
    }


    /*
     * If there is no longer candidate that matches, the first match is used rather than failing.
     */
    @Test
    public void testGetContextPathEncodedDotSegmentsNoLongerMatch() {
        doTestGetContextPathEncoded("/examples", "/examples/../x", "/examples");
        doTestGetContextPathEncoded("/examples", "/examples/..", "/examples");
        // More dot segments than there are segments (the request would be rejected before this point)
        doTestGetContextPathEncoded("/examples", "/examples/a/b/c/../../../../..", "/examples");
    }


    /*
     * Encoded solidus and reverse solidus. The remainder of the URI must be decoded using the connector's
     * configuration. If the encoded characters are passed through they are part of a path segment (not separators)
     * so there is no '..' segment and the remainder does not leave the context.
     */
    @Test
    public void testGetContextPathEncodedEncodedSolidusPassThrough() {
        doTestGetContextPathEncoded("/test", "/test/a%2f..%2f..%2ftest/target", "/test", "passthrough",
                "reject");
    }


    @Test
    public void testGetContextPathEncodedEncodedSolidusDecode() {
        // The encoded solidus are separators so the remainder does leave the context
        doTestGetContextPathEncoded("/test", "/test/a%2f..%2f..%2ftest/target", "/test/a%2f..%2f..%2ftest", "decode",
                "reject");
    }


    @Test
    public void testGetContextPathEncodedEncodedSolidusReject() {
        // Such requests are rejected before this method would be called. It must not fail.
        doTestGetContextPathEncoded("/test", "/test/a%2f..%2f..%2ftest/target", "/test", "reject", "reject");
    }


    @Test
    public void testGetContextPathEncodedEncodedReverseSolidusPassThrough() {
        doTestGetContextPathEncoded("/test", "/test/a%5c..%5c..%5ctest/target", "/test", "reject", "passthrough");
    }


    @Test
    public void testGetContextPathEncodedEncodedReverseSolidusDecode() {
        doTestGetContextPathEncoded("/test", "/test/a%5c..%5c..%5ctest/target", "/test/a%5c..%5c..%5ctest", "reject",
                "decode");
    }


    /*
     * The candidates for the context path must be decoded using the connector's configuration too. If the encoded
     * solidus are passed through, test%2fx is a single segment so /test/../test%2fx/.. does not return to /test.
     */
    @Test
    public void testGetContextPathEncodedEncodedSolidusPassThroughCandidates() {
        doTestGetContextPathEncoded("/test", "/test/../test%2fx/../test/target", "/test/../test%2fx/../test",
                "passthrough", "reject");
    }


    @Test
    public void testGetContextPathEncodedEncodedSolidusDecodeCandidates() {
        // test%2fx is test/x so /test/../test%2fx/.. does return to /test
        doTestGetContextPathEncoded("/test", "/test/../test%2fx/../test/target", "/test/../test",
                "decode", "reject");
    }


    @Test
    public void testGetContextPathEncodedEncodedReverseSolidusPassThroughCandidates() {
        doTestGetContextPathEncoded("/test", "/test/../test%5cx/../test/target", "/test/../test%5cx/../test", "reject",
                "passthrough");
    }


    @Test
    public void testGetContextPathEncodedEncodedReverseSolidusDecodeCandidates() {
        // The encoded reverse solidus is a separator so the context path ends at the first one that follows /test/../test
        doTestGetContextPathEncoded("/test", "/test/../test%5cx/../test/target", "/test/../test", "reject", "decode");
    }


    /*
     * If the connector decodes encoded solidus and/or encoded reverse solidus they are path separators so the context
     * path may end at one.
     */
    @Test
    public void testGetContextPathEncodedContextPathEndsAtEncodedSolidus() {
        doTestGetContextPathEncoded("/test", "/test%2fx/target", "/test", "decode", "reject");
        doTestGetContextPathEncoded("/test", "/test%5cx/target", "/test", "reject", "decode");
    }


    @Test
    public void testGetContextPathEncodedContextPathContainsEncodedSolidus() {
        doTestGetContextPathEncoded("/a/b", "/a%2fb/target", "/a%2fb", "decode", "reject");
        doTestGetContextPathEncoded("/a/b", "/a%5cb/target", "/a%5cb", "reject", "decode");
        doTestGetContextPathEncoded("/a/b/c", "/a%2fb%5cc/target", "/a%2fb%5cc", "decode", "decode");
    }


    /*
     * Path parameters are removed before the URI is decoded so an encoded solidus or reverse solidus within a path
     * parameter is not a separator.
     */
    @Test
    public void testGetContextPathEncodedEncodedSeparatorInPathParameter() {
        doTestGetContextPathEncoded("/test", "/test;v=%5cignored/target", "/test;v=%5cignored", "reject", "decode");
        doTestGetContextPathEncoded("/test", "/test;v=%2fignored/target", "/test;v=%2fignored", "decode", "reject");
        doTestGetContextPathEncoded("/test", "/test;a=%2f;b=%5c/target", "/test;a=%2f;b=%5c", "decode", "decode");
        doTestGetContextPathEncoded("/a/b", "/a;x=%2f/b;y=%5c/c", "/a;x=%2f/b;y=%5c", "decode", "decode");
    }


    @Test
    public void testGetContextPathEncodedEncodedSeparatorInPathParameterAfterContext() {
        doTestGetContextPathEncoded("/test", "/test/target;v=%2fx", "/test", "decode", "decode");
        doTestGetContextPathEncoded("/test", "/test/..;v=%2f/test/target", "/test/..;v=%2f/test", "decode", "decode");
    }


    @Test
    public void testGetContextPathEncodedPathParameterToEndOfUri() {
        doTestGetContextPathEncoded("/test", "/test;v=%2f", "/test;v=%2f", "decode", "decode");
    }


    @Test
    public void testGetContextPathEncodedEncodedSeparatorsNotDecoded() {
        // Neither is a separator unless the connector decodes it
        doTestGetContextPathEncoded("/test", "/test/x%2fy%5cz", "/test", "passthrough", "passthrough");
    }


    /*
     * A candidate that matches the context path is not used if a later part of the URI removes one of the segments of
     * the context path, even if the URI then returns to the context.
     */
    @Test
    public void testGetContextPathEncodedMultiSegmentLeavesAndReturnsToContext() {
        doTestGetContextPathEncoded("/a/b", "/a/b/../c/../b/target", "/a/b/../c/../b");
        doTestGetContextPathEncoded("/a/b", "/a/b/../../a/b/target", "/a/b/../../a/b");
        doTestGetContextPathEncoded("/a/b", "/a/b/../b/../../a/b/target", "/a/b/../b/../../a/b");
        doTestGetContextPathEncoded("/a/a", "/a/a/../a/target", "/a/a/../a");
    }


    /*
     * Such requests are rejected before this method would be called. It must not fail and it does not look for a
     * longer context path.
     */
    @Test
    public void testGetContextPathEncodedInvalidEncodingAfterMatch() {
        doTestGetContextPathEncoded("/test", "/test/target%zz", "/test");
        doTestGetContextPathEncoded("/test", "/test/../test/target%zz", "/test");
    }


    @Test
    public void testGetContextPathEncodedNullByteAfterMatch() {
        doTestGetContextPathEncoded("/test", "/test/../test/%00", "/test");
    }


    /*
     * The connector normalizes the decoded bytes of the URI before it converts them to characters so a separator is
     * always a separator. It is never the second byte of a multi-byte character. In Shift_JIS, 0x83 0x5c and 0x81 0x5c
     * are each a single character.
     */
    @Test
    public void testGetContextPathEncodedSeparatorAfterMultiByteLeadByte() {
        Assume.assumeTrue(Charset.isSupported("Shift_JIS"));
        Connector connector = new Connector();
        connector.setURIEncoding("Shift_JIS");
        connector.setEncodedReverseSolidusHandling("decode");
        doTestGetContextPathEncoded("/a/b", "/%83%5c../a/b/target", "/%83%5c../a/b", connector);
        doTestGetContextPathEncoded("/test", "/test/x%81%5cy/../../test/target", "/test", connector);
    }


    /*
     * In EUC-JP, 0xa4 is the first byte of a two byte character. The solidus that follows it is still a separator so
     * the remainder after the first match climbs out of the context.
     */
    @Test
    public void testGetContextPathEncodedSeparatorAfterIncompleteMultiByteCharacter() {
        Assume.assumeTrue(Charset.isSupported("EUC-JP"));
        Connector connector = new Connector();
        connector.setURIEncoding("EUC-JP");
        doTestGetContextPathEncoded("/a", "/a/x%a4/../../a/target", "/a/x%a4/../../a", connector);
    }


    /*
     * With these encodings, the remainder after the first match is tested as a whole when it has to be decoded.
     */
    @Test
    public void testGetContextPathEncodedSingleByteEncodings() {
        for (String encoding : new String[] { "ISO-8859-1", "US-ASCII" }) {
            Connector connector = new Connector();
            connector.setURIEncoding(encoding);
            doTestGetContextPathEncoded("/test", "/test/a%20b/%e9/target", "/test", connector);
            doTestGetContextPathEncoded("/test", "/test/%2e%2e/test/a%20b", "/test/%2e%2e/test", connector);
            doTestGetContextPathEncoded("/test", "/test/x%e9/../../test/target", "/test/x%e9/../../test", connector);
        }
    }


    /*
     * The cost of finding the context path must be proportional to the length of the URI. There is no timing check as
     * that would not be reliable. With these URIs, each test takes several seconds, rather than a few milliseconds, if
     * every candidate for the context path is processed from the start of the URI.
     */
    @Test
    public void testGetContextPathEncodedManyDotSegmentsBeforeContext() {
        String prefix = repeat("/.", 20000);
        doTestGetContextPathEncoded("/test", prefix + "/test/target", prefix + "/test");
    }


    @Test
    public void testGetContextPathEncodedManyEncodedDotSegmentsBeforeContext() {
        String prefix = repeat("/%2e", 10000);
        doTestGetContextPathEncoded("/test", prefix + "/test/target", prefix + "/test");
    }


    @Test
    public void testGetContextPathEncodedManyMatchingCandidates() {
        String prefix = repeat("/test/..", 10000);
        doTestGetContextPathEncoded("/test", prefix + "/test/target", prefix + "/test");
    }


    private static String repeat(String input, int count) {
        StringBuilder result = new StringBuilder(input.length() * count);
        for (int i = 0; i < count; i++) {
            result.append(input);
        }
        return result.toString();
    }


    /*
     * Additional leading slashes are removed and are not part of the returned context path. The search for the context
     * path has to start from the beginning of what remains.
     */
    @Test
    public void testGetContextPathEncodedMultipleLeadingSlashes() {
        doTestGetContextPathEncoded("/a", "//a/target", "/a");
        doTestGetContextPathEncoded("/a", "///a/./target", "/a");
        doTestGetContextPathEncoded("/ab", "///ab/target", "/ab");
        doTestGetContextPathEncoded("/a/b", "///a/b/target", "/a/b");
        doTestGetContextPathEncoded("/examples", "////examples/target", "/examples");
        doTestGetContextPathEncoded("/test", "//;v=%2f/test/target", "/;v=%2f/test", "decode", "decode");
    }


    private static void doTestGetContextPathEncoded(String canonicalContextPath, String requestUri, String expected,
            String encodedSolidusHandling, String encodedReverseSolidusHandling) {
        Connector connector = new Connector();
        connector.setEncodedSolidusHandling(encodedSolidusHandling);
        connector.setEncodedReverseSolidusHandling(encodedReverseSolidusHandling);
        doTestGetContextPathEncoded(canonicalContextPath, requestUri, expected, connector);
    }


    private static void doTestGetContextPathEncoded(String canonicalContextPath, String requestUri, String expected) {
        doTestGetContextPathEncoded(canonicalContextPath, requestUri, expected, new Connector());
    }


    private static void doTestGetContextPathEncoded(String canonicalContextPath, String requestUri, String expected,
            Connector connector) {
        ServletContext servletContext = EasyMock.createMock(ServletContext.class);
        EasyMock.expect(servletContext.getContextPath()).andStubReturn(canonicalContextPath);
        Context context = EasyMock.createMock(Context.class);
        EasyMock.expect(Boolean.valueOf(context.getAllowMultipleLeadingForwardSlashInPath())).andStubReturn(
                Boolean.FALSE);
        MappingData mappingData = new MappingData();
        mappingData.contextSlashCount = (int) canonicalContextPath.chars().filter(c -> c == '/').count();
        Request request = EasyMock.createMock(Request.class);
        EasyMock.expect(request.getMappingData()).andStubReturn(mappingData);
        EasyMock.expect(request.getServletContext()).andStubReturn(servletContext);
        EasyMock.expect(request.getContext()).andStubReturn(context);
        EasyMock.expect(request.getConnector()).andStubReturn(connector);
        EasyMock.expect(request.getRequestURI()).andStubReturn(requestUri);
        EasyMock.replay(servletContext, context, request);

        Assert.assertEquals(requestUri, expected, RequestUtil.getContextPathEncoded(request));
    }



    @Test
    public void testGetHostHttpDefaultPort() {
        doTestGetHost("http", 80, "example.com");
    }


    @Test
    public void testGetHostHttpNonDefaultPort() {
        doTestGetHost("http", 8080, "example.com:8080");
    }


    @Test
    public void testGetHostHttpWithHttpsDefaultPort() {
        doTestGetHost("http", 443, "example.com:443");
    }


    @Test
    public void testGetHostHttpsDefaultPort() {
        doTestGetHost("https", 443, "example.com");
    }


    @Test
    public void testGetHostHttpsNonDefaultPort() {
        doTestGetHost("https", 8443, "example.com:8443");
    }


    @Test
    public void testGetHostHttpsWithHttpDefaultPort() {
        doTestGetHost("https", 80, "example.com:80");
    }


    private void doTestGetHost(String scheme, int port, String expected) {
        HttpServletRequest request = createRequest(scheme, port, "HTTP/1.1", null);
        Assert.assertEquals(expected, RequestUtil.getHost(request));
        Assert.assertEquals(scheme + "://" + expected + "/test", RequestUtil.getRequestURL(request).toString());
    }


    @Test
    public void testGetHostHeaderHttp11() {
        // The header is used as it was sent
        HttpServletRequest request = createRequest("http", 8080, "HTTP/1.1", "other.example.com:80");
        Assert.assertEquals("other.example.com:80", RequestUtil.getHostHeader(request));
    }


    @Test
    public void testGetHostHeaderHttp10WithoutHostHeader() {
        // HTTP/1.0 does not require a host header and none is invented
        HttpServletRequest request = createRequest("http", 8080, "HTTP/1.0", null);
        Assert.assertNull(RequestUtil.getHostHeader(request));
    }


    @Test
    public void testGetHostHeaderHttp2WithoutHostHeader() {
        HttpServletRequest request = createRequest("https", 8443, "HTTP/2.0", null);
        Assert.assertEquals("example.com:8443", RequestUtil.getHostHeader(request));
    }


    @Test
    public void testGetHostHeaderHttp2WithoutHostHeaderDefaultPort() {
        HttpServletRequest request = createRequest("https", 443, "HTTP/2.0", null);
        Assert.assertEquals("example.com", RequestUtil.getHostHeader(request));
    }


    @Test
    public void testGetHostHeaderHttp2WithHostHeader() {
        HttpServletRequest request = createRequest("https", 8443, "HTTP/2.0", "other.example.com");
        Assert.assertEquals("other.example.com", RequestUtil.getHostHeader(request));
    }


    private static HttpServletRequest createRequest(String scheme, int port, String protocol, String hostHeader) {
        HttpServletRequest request = EasyMock.createNiceMock(HttpServletRequest.class);
        EasyMock.expect(request.getScheme()).andStubReturn(scheme);
        EasyMock.expect(request.getServerName()).andStubReturn("example.com");
        EasyMock.expect(Integer.valueOf(request.getServerPort())).andStubReturn(Integer.valueOf(port));
        EasyMock.expect(request.getRequestURI()).andStubReturn("/test");
        EasyMock.expect(request.getProtocol()).andStubReturn(protocol);
        EasyMock.expect(request.getHeader("host")).andStubReturn(hostHeader);
        EasyMock.replay(request);
        return request;
    }
}
