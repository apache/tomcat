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
package org.apache.coyote.http2;

import java.nio.charset.StandardCharsets;

import org.apache.catalina.startup.SimpleHttpClient;
import org.apache.tomcat.util.net.TesterSupport;

/**
 * Sends the requests of {@link RequestConsistencyTestBase} over HTTP/1.1.
 */
public class TestRequestConsistencyHttp11 extends RequestConsistencyTestBase {

    private static final String CRLF = SimpleHttpClient.CRLF;


    @Override
    protected String send(TestRequest request) throws Exception {
        StringBuilder sb = new StringBuilder();
        sb.append(request.method).append(' ');
        if (request.absoluteForm) {
            sb.append(getScheme()).append("://localhost:").append(getPort());
        }
        sb.append(request.target).append(" HTTP/1.1").append(CRLF);
        sb.append("Host: ").append(request.host == null ? "localhost:" + getPort() : request.host).append(CRLF);
        for (String[] header : request.headers) {
            sb.append(header[0]).append(": ").append(header[1]).append(CRLF);
        }
        if (!request.cookies.isEmpty()) {
            sb.append("Cookie: ").append(String.join("; ", request.cookies)).append(CRLF);
        }
        sb.append("Connection: close").append(CRLF);
        if (request.sendContentLength()) {
            sb.append("Content-Length: ").append(request.body.length()).append(CRLF);
        }
        if (request.body == null || request.hasHeader("content-length") || request.sendContentLength()) {
            sb.append(CRLF);
            if (request.body != null) {
                sb.append(request.body);
            }
        } else {
            sb.append("Transfer-Encoding: chunked").append(CRLF).append(CRLF);
            // Two chunks, when possible, to check the body is reassembled
            int split = request.body.length() / 2;
            for (String chunk : new String[] { request.body.substring(0, split), request.body.substring(split) }) {
                if (chunk.length() > 0) {
                    sb.append(Integer.toHexString(chunk.length())).append(CRLF).append(chunk).append(CRLF);
                }
            }
            sb.append('0').append(CRLF);
            for (String[] trailer : request.trailers) {
                sb.append(trailer[0]).append(": ").append(trailer[1]).append(CRLF);
            }
            sb.append(CRLF);
        }

        boolean expectContinue = request.hasHeader("expect");
        Client client = new Client();
        client.setPort(getPort());
        client.setRequest(new String[] { sb.toString() });
        // Fails if there is no 100 response
        client.setUseContinue(expectContinue);
        // Read to the end of the stream as the reader counts characters, not bytes
        client.setUseContentLength(false);
        client.setResponseBodyEncoding(StandardCharsets.UTF_8);
        if (isCommonTls()) {
            client.connect(TesterSupport.configureClientSsl().createSocket("localhost", getPort()));
        } else {
            client.connect();
        }
        try {
            client.processRequest();
        } finally {
            client.disconnect();
        }

        if (client.isResponse400()) {
            return REJECTED;
        }
        if (!client.isResponse200()) {
            return "status=" + client.getStatusCode();
        }
        return (expectContinue ? CONTINUE + "\n" : "") + client.getResponseBody();
    }


    private static class Client extends SimpleHttpClient {

        @Override
        public boolean isResponseBodyOK() {
            return true;
        }
    }
}
