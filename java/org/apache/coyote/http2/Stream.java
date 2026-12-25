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

import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.AccessController;
import java.security.PrivilegedActionException;
import java.security.PrivilegedExceptionAction;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

import javax.servlet.RequestDispatcher;

import org.apache.coyote.ActionCode;
import org.apache.coyote.CloseNowException;
import org.apache.coyote.InputBuffer;
import org.apache.coyote.Request;
import org.apache.coyote.Response;
import org.apache.coyote.http11.AbstractHttp11Protocol;
import org.apache.coyote.http11.HttpOutputBuffer;
import org.apache.coyote.http11.OutputFilter;
import org.apache.coyote.http11.filters.SavedRequestInputFilter;
import org.apache.coyote.http11.filters.VoidOutputFilter;
import org.apache.coyote.http2.HpackDecoder.HeaderEmitter;
import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;
import org.apache.tomcat.util.buf.ByteChunk;
import org.apache.tomcat.util.buf.MessageBytes;
import org.apache.tomcat.util.http.HeaderUtil;
import org.apache.tomcat.util.http.Method;
import org.apache.tomcat.util.http.MimeHeaders;
import org.apache.tomcat.util.http.parser.Host;
import org.apache.tomcat.util.http.parser.HttpParser;
import org.apache.tomcat.util.http.parser.Priority;
import org.apache.tomcat.util.net.ApplicationBufferHandler;
import org.apache.tomcat.util.net.SocketEvent;
import org.apache.tomcat.util.net.WriteBuffer;
import org.apache.tomcat.util.res.StringManager;

class Stream extends AbstractNonZeroStream implements HeaderEmitter {

    private static final Log log = LogFactory.getLog(Stream.class);
    private static final StringManager sm = StringManager.getManager(Stream.class);

    private static final int HEADER_STATE_START = 0;
    private static final int HEADER_STATE_PSEUDO = 1;
    private static final int HEADER_STATE_REGULAR = 2;
    private static final int HEADER_STATE_TRAILER = 3;

    private static final long CONTENT_LENGTH_UNRESOLVED = -2;

    private static final MimeHeaders ACK_HEADERS;

    private static final Integer HTTP_UPGRADE_STREAM = Integer.valueOf(1);

    static {
        Response response = new Response();
        response.setStatus(100);
        StreamProcessor.prepareHeaders(null, response, true, null, null);
        ACK_HEADERS = response.getMimeHeaders();
    }

    private volatile long contentLengthReceived = 0;
    // Resolved on the connection thread as the container thread may modify the request headers
    private volatile long requestContentLength = CONTENT_LENGTH_UNRESOLVED;

    private final Http2UpgradeHandler handler;
    private final WindowAllocationManager allocationManager = new WindowAllocationManager(this);
    private final Request coyoteRequest;
    private final Response coyoteResponse;
    private final StreamInputBuffer inputBuffer;
    private final StreamOutputBuffer streamOutputBuffer = new StreamOutputBuffer();
    private final Http2OutputBuffer http2OutputBuffer;
    private final AtomicBoolean removedFromActiveCount = new AtomicBoolean(false);
    private volatile boolean noContent = false;
    private volatile boolean ackSent = false;

    // State machine would be too much overhead
    private int headerState = HEADER_STATE_START;
    private StreamException headerException = null;

    private volatile StringBuilder cookieHeader = null;
    private volatile StringBuilder priorityHeader = null;
    private volatile boolean hostHeaderSeen = false;

    private final Object pendingWindowUpdateForStreamLock = new Object();
    private int pendingWindowUpdateForStream = 0;

    private volatile int urgency = Priority.DEFAULT_URGENCY;
    private volatile boolean incremental = Priority.DEFAULT_INCREMENTAL;
    // Priority received in a PRIORITY_UPDATE frame while this stream was idle
    private Priority idleStreamPriority;

    private final Object recycledLock = new Object();
    private volatile boolean recycled = false;
    private volatile boolean recycleComplete = false;
    // The processor handling the request for this stream. Set when the processor is created.
    private volatile StreamProcessor streamProcessor = null;
    // A stream error raised by the connection thread while the processor was still processing the request.
    private volatile StreamException streamError = null;
    private final AtomicBoolean streamErrorNotified = new AtomicBoolean(false);


    Stream(Integer identifier, Http2UpgradeHandler handler) {
        this(identifier, handler, null);
    }


    @SuppressWarnings("deprecation")
    Stream(Integer identifier, Http2UpgradeHandler handler, Request coyoteRequest) {
        super(handler.getConnectionId(), identifier);
        this.handler = handler;
        setWindowSize(handler.getRemoteSettings().getInitialWindowSize());

        if (coyoteRequest == null) {
            // HTTP/2 new request
            this.coyoteRequest = handler.getProtocol().popRequestAndResponse();
            this.coyoteResponse = this.coyoteRequest.getResponse();
            this.inputBuffer = new StandardStreamInputBuffer();
            this.coyoteRequest.setInputBuffer(inputBuffer);
        } else {
            // HTTP/2 Push or HTTP/1.1 upgrade
            /*
             * Implementation note. The request passed in is always newly created so it is safe to recycle it for re-use
             * in the Stream.recycle() method. Need to create a matching, new response.
             */
            this.coyoteRequest = coyoteRequest;
            this.coyoteResponse = new Response();
            this.coyoteRequest.setResponse(coyoteResponse);
            this.inputBuffer =
                    new SavedRequestStreamInputBuffer((SavedRequestInputFilter) this.coyoteRequest.getInputBuffer());
            // Headers have been read by this point
            state.receivedStartOfHeaders();
            if (HTTP_UPGRADE_STREAM.equals(identifier)) {
                // Populate coyoteRequest from headers (HTTP/1.1 only)
                try {
                    prepareRequest();
                } catch (IllegalArgumentException iae) {
                    // Something in the headers is invalid
                    // Set correct return status
                    coyoteResponse.setStatus(400);
                    // Set error flag. This triggers error processing rather than
                    // the normal mapping
                    coyoteResponse.setError();
                }
            }
            // Request body, if any, has been read and buffered
            state.receivedEndOfStream();
        }
        this.coyoteRequest.setSendfile(handler.hasAsyncIO() && handler.getProtocol().getUseSendfile());
        http2OutputBuffer = new Http2OutputBuffer(this.coyoteResponse, streamOutputBuffer);
        this.coyoteResponse.setOutputBuffer(http2OutputBuffer);
        this.coyoteRequest.setResponse(coyoteResponse);
        this.coyoteRequest.protocol().setString("HTTP/2.0");
        this.coyoteRequest.setStartTime(System.currentTimeMillis());
    }


    private void prepareRequest() {
        if (coyoteRequest.scheme().isNull()) {
            if (((AbstractHttp11Protocol<?>) handler.getProtocol().getHttp11Protocol()).isSSLEnabled()) {
                coyoteRequest.scheme().setString("https");
            } else {
                coyoteRequest.scheme().setString("http");
            }
        }
        MessageBytes hostValueMB = coyoteRequest.getMimeHeaders().getUniqueValue("host");
        if (hostValueMB == null) {
            throw new IllegalArgumentException();
        }
        // This processing expects bytes. Server push will have used a String
        // so trigger a conversion if required.
        hostValueMB.toBytes();
        ByteChunk valueBC = hostValueMB.getByteChunk();
        byte[] valueB = valueBC.getBytes();
        int valueL = valueBC.getLength();
        int valueS = valueBC.getStart();

        int colonPos = Host.parse(hostValueMB);
        if (colonPos != -1) {
            int port = 0;
            for (int i = colonPos + 1; i < valueL; i++) {
                char c = (char) valueB[i + valueS];
                if (c < '0' || c > '9') {
                    throw new IllegalArgumentException();
                }
                int digit = c - '0';
                if (port > (Integer.MAX_VALUE - digit) / 10) {
                    throw new IllegalArgumentException();
                }
                port = port * 10 + digit;
            }
            coyoteRequest.setServerPort(port);

            // Only need to copy the host name up to the :
            valueL = colonPos;
        }

        // Extract the host name
        char[] hostNameC = new char[valueL];
        for (int i = 0; i < valueL; i++) {
            hostNameC[i] = (char) valueB[i + valueS];
        }
        coyoteRequest.serverName().setChars(hostNameC, 0, valueL);
    }


    final void receiveReset(long errorCode) {
        if (log.isTraceEnabled()) {
            log.trace(
                    sm.getString("stream.reset.receive", getConnectionId(), getIdAsString(), Long.toString(errorCode)));
        }
        // Set the new state first since read and write both check this
        state.receivedReset();
        // Reads wait internally so need to call a method to break the wait()
        inputBuffer.receiveReset();
        cancelAllocationRequests();
    }


    final void cancelAllocationRequests() {
        allocationManager.notifyAny();
    }


    @Override
    final void incrementWindowSize(int windowSizeIncrement) throws Http2Exception {
        windowAllocationLock.lock();
        try {
            // If this is zero then any thread that has been trying to write for
            // this stream will be waiting. Notify that thread it can continue. Use
            // notify all even though only one thread is waiting to be on the safe
            // side.
            boolean notify = getWindowSize() < 1;
            super.incrementWindowSize(windowSizeIncrement);
            if (notify && getWindowSize() > 0) {
                allocationManager.notifyStream();
            }
        } finally {
            windowAllocationLock.unlock();
        }
    }


    final int reserveWindowSize(int reservation, boolean block) throws IOException {
        windowAllocationLock.lock();
        try {
            long windowSize = getWindowSize();
            while (windowSize < 1) {
                if (!canWrite()) {
                    throw new CloseNowException(sm.getString("stream.notWritable", getConnectionId(), getIdAsString()));
                }
                if (block) {
                    try {
                        long writeTimeout = handler.getProtocol().getStreamWriteTimeout();
                        allocationManager.waitForStream(writeTimeout);
                        windowSize = getWindowSize();
                        /*
                         * A wait that ends without a notification has timed out. The window may be negative at that
                         * point if the client has reduced the initial window size. A wait that was ended by a
                         * notification without the window opening (e.g. the stream was reset) is not a timeout. The
                         * check at the start of the loop handles that.
                         */
                        if (windowSize < 1 && canWrite() && allocationManager.isWaitingForStream()) {
                            doStreamCancel(sm.getString("stream.writeTimeout"), Http2Error.ENHANCE_YOUR_CALM);
                        }
                    } catch (InterruptedException e) {
                        // Possible shutdown / rst or similar. Use an IOException to
                        // signal to the client that further I/O isn't possible for this
                        // Stream.
                        throw new IOException(e);
                    }
                } else {
                    allocationManager.waitForStreamNonBlocking();
                    return 0;
                }
            }
            int allocation;
            if (windowSize < reservation) {
                allocation = (int) windowSize;
            } else {
                allocation = reservation;
            }
            decrementWindowSize(allocation);
            return allocation;
        } finally {
            windowAllocationLock.unlock();
        }
    }


    @SuppressWarnings("deprecation")
    void doStreamCancel(String msg, Http2Error error) throws CloseNowException {
        StreamException se = new StreamException(msg, error, getIdAsInt());
        // Prevent the application making further writes
        streamOutputBuffer.closed = true;
        // Prevent Tomcat's error handling trying to write
        coyoteResponse.setError();
        coyoteResponse.setErrorReported();
        // Trigger a reset once control returns to Tomcat
        streamOutputBuffer.reset = se;
        throw new CloseNowException(msg, se);
    }


    void waitForConnectionAllocation(long timeout) throws InterruptedException {
        allocationManager.waitForConnection(timeout);
    }


    void waitForConnectionAllocationNonBlocking() {
        allocationManager.waitForConnectionNonBlocking();
    }


    void notifyConnection() {
        allocationManager.notifyConnection();
    }


    boolean isWaitingForConnectionAllocation() {
        return allocationManager.isWaitingForConnection();
    }


    @Override
    public final void emitHeader(String name, String value) throws HpackException {
        if (log.isTraceEnabled()) {
            log.trace(sm.getString("stream.header.debug", getConnectionId(), getIdAsString(), name, value));
        }

        // Validate field name
        if (name.isEmpty()) {
            headerException =
                    new StreamException(sm.getString("stream.header.empty", getConnectionId(), getIdAsString()),
                            Http2Error.PROTOCOL_ERROR, getIdAsInt());
            // No need for further processing. The stream will be reset.
            return;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            // Skip pseudo headers
            if (i == 0 && c == ':') {
                continue;
            }
            if (!HttpParser.isToken(c) || Character.isUpperCase(c)) {
                headerException =
                        new StreamException(sm.getString("stream.header.name.invalidCharacter", getConnectionId(),
                                getIdAsString(), Character.toString(c), name), Http2Error.PROTOCOL_ERROR, getIdAsInt());
                // No need for further processing. The stream will be reset.
                return;
            }
        }

        // Validate field value
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (i == 0) {
                if (!HttpParser.isFieldVChar(c)) {
                    headerException = new StreamException(
                            sm.getString("stream.header.value.invalidCharacter.start", getConnectionId(),
                                    getIdAsString(), Character.toString(c), value),
                            Http2Error.PROTOCOL_ERROR, getIdAsInt());
                    // No need for further processing. The stream will be reset.
                    return;
                }
            } else if (i == value.length() - 1) {
                if (!HttpParser.isFieldVChar(c)) {
                    headerException = new StreamException(
                            sm.getString("stream.header.value.invalidCharacter.end", getConnectionId(),
                                    getIdAsString(), Character.toString(c), value),
                            Http2Error.PROTOCOL_ERROR, getIdAsInt());
                    // No need for further processing. The stream will be reset.
                    return;
                }
            } else {
                if (!HttpParser.isFieldContent(c)) {
                    headerException =
                            new StreamException(
                                    sm.getString("stream.header.value.invalidCharacter", getConnectionId(),
                                            getIdAsString(), Character.toString(c), value),
                                    Http2Error.PROTOCOL_ERROR, getIdAsInt());
                    // No need for further processing. The stream will be reset.
                    return;
                }
            }
        }


        if (Constants.CONNECTION_SPECIFIC_HEADERS.contains(name)) {
            headerException = new StreamException(
                    sm.getString("stream.header.connection", getConnectionId(), getIdAsString(), name),
                    Http2Error.PROTOCOL_ERROR, getIdAsInt());
            // No need for further processing. The stream will be reset.
            return;
        }

        if ("te".equals(name)) {
            // "trailers" is an ABNF literal so it is case-insensitive (RFC 9110, section 10.1.4 and RFC 5234)
            if (!"trailers".equalsIgnoreCase(value)) {
                headerException =
                        new StreamException(sm.getString("stream.header.te", getConnectionId(), getIdAsString(), value),
                                Http2Error.PROTOCOL_ERROR, getIdAsInt());
                // No need for further processing. The stream will be reset.
                return;
            }
        }

        if (headerException != null) {
            // Don't bother processing the header since the stream is going to
            // be reset anyway
            return;
        }

        boolean pseudoHeader = name.charAt(0) == ':';

        if (pseudoHeader && headerState != HEADER_STATE_PSEUDO) {
            headerException = new StreamException(
                    sm.getString("stream.header.unexpectedPseudoHeader", getConnectionId(), getIdAsString(), name),
                    Http2Error.PROTOCOL_ERROR, getIdAsInt());
            // No need for further processing. The stream will be reset.
            return;
        }

        if (headerState == HEADER_STATE_PSEUDO && !pseudoHeader) {
            headerState = HEADER_STATE_REGULAR;
        }

        if (headerState == HEADER_STATE_TRAILER) {
            // Trailer fields are never processed as request headers
            if (handler.getProtocol().isTrailerHeaderAllowed(name)) {
                // HTTP/2 headers are already always lower case
                coyoteRequest.getMimeTrailerFields().addValue(name).setString(value);
            }
            return;
        }

        switch (name) {
            case ":method": {
                if (coyoteRequest.getMethod() == null) {
                    coyoteRequest.setMethod(value);
                } else {
                    headerException = new StreamException(
                            sm.getString("stream.header.duplicate", getConnectionId(), getIdAsString(), ":method"),
                            Http2Error.PROTOCOL_ERROR, getIdAsInt());
                }
                break;
            }
            case ":scheme": {
                if (coyoteRequest.scheme().isNull()) {
                    coyoteRequest.scheme().setString(value);
                    // Check scheme is consistent with TLS usage when required to be
                    if (!handler.getProtocol().getAllowSchemeMismatch() && "https"
                            .equals(value) != ((AbstractHttp11Protocol<?>) handler.getProtocol().getHttp11Protocol())
                                    .isSSLEnabled()) {
                        headerException =
                                new StreamException(
                                        sm.getString("stream.header.inconsistentScheme", getConnectionId(),
                                                getIdAsString(), value,
                                                Boolean.toString(((AbstractHttp11Protocol<?>) handler.getProtocol()
                                                        .getHttp11Protocol()).isSSLEnabled())),
                                        Http2Error.PROTOCOL_ERROR, getIdAsInt());
                    }
                } else {
                    headerException = new StreamException(
                            sm.getString("stream.header.duplicate", getConnectionId(), getIdAsString(), ":scheme"),
                            Http2Error.PROTOCOL_ERROR, getIdAsInt());
                }
                break;
            }
            case ":path": {
                if (!coyoteRequest.requestURI().isNull()) {
                    headerException = new StreamException(
                            sm.getString("stream.header.duplicate", getConnectionId(), getIdAsString(), ":path"),
                            Http2Error.PROTOCOL_ERROR, getIdAsInt());
                } else if (value.isEmpty()) {
                    headerException = new StreamException(
                            sm.getString("stream.header.noPath", getConnectionId(), getIdAsString()),
                            Http2Error.PROTOCOL_ERROR, getIdAsInt());
                } else {
                    int queryStart = value.indexOf('?');
                    String uri;
                    if (queryStart == -1) {
                        uri = value;
                    } else {
                        uri = value.substring(0, queryStart);
                        String query = value.substring(queryStart + 1);
                        coyoteRequest.queryString().setString(query);
                    }
                    // Bug 61120. Set the URI as bytes rather than String so:
                    // - any path parameters are correctly processed
                    // - the normalization security checks are performed that prevent
                    // directory traversal attacks
                    byte[] uriBytes = uri.getBytes(StandardCharsets.ISO_8859_1);
                    coyoteRequest.requestURI().setBytes(uriBytes, 0, uriBytes.length);
                }
                break;
            }
            case ":authority": {
                if (coyoteRequest.serverName().isNull()) {
                    parseAuthority(value);
                } else {
                    headerException = new StreamException(
                            sm.getString("stream.header.duplicate", getConnectionId(), getIdAsString(), ":authority"),
                            Http2Error.PROTOCOL_ERROR, getIdAsInt());
                }
                break;
            }
            case "cookie": {
                // Cookie headers need to be concatenated into a single header
                // See RFC 7540 8.1.2.5
                if (cookieHeader == null) {
                    cookieHeader = new StringBuilder();
                } else {
                    cookieHeader.append("; ");
                }
                cookieHeader.append(value);
                break;
            }
            case "host": {
                if (coyoteRequest.serverName().isNull()) {
                    // No :authority header. This is first host header. Use it.
                    hostHeaderSeen = true;
                    parseAuthority(value);
                } else if (!hostHeaderSeen) {
                    // First host header - must be consistent with :authority
                    hostHeaderSeen = true;
                    compareAuthority(value);
                } else {
                    // Multiple hosts headers - illegal
                    headerException = new StreamException(
                            sm.getString("stream.header.duplicate", getConnectionId(), getIdAsString(), "host"),
                            Http2Error.PROTOCOL_ERROR, getIdAsInt());
                }
                break;
            }
            default: {
                if ("expect".equals(name) && "100-continue".equalsIgnoreCase(value)) {
                    coyoteRequest.setExpectation(true);
                }
                if (pseudoHeader) {
                    headerException = new StreamException(
                            sm.getString("stream.header.unknownPseudoHeader", getConnectionId(), getIdAsString(), name),
                            Http2Error.PROTOCOL_ERROR, getIdAsInt());
                } else {
                    if ("priority".equals(name)) {
                        // All field lines are combined before the value is parsed (RFC 9651, section 4.2)
                        if (priorityHeader == null) {
                            priorityHeader = new StringBuilder();
                        } else {
                            priorityHeader.append(", ");
                        }
                        priorityHeader.append(value);
                    }
                    coyoteRequest.getMimeHeaders().addValue(name).setString(value);
                }
            }
        }
    }


    void configureVoidOutputFilter() {
        addOutputFilter(new VoidOutputFilter());
        // Prevent further writes by the application
        streamOutputBuffer.closed = true;
        noContent = true;
    }

    private void parseAuthority(String value) {
        int i;
        try {
            i = Host.parse(value);
            if (i > -1) {
                coyoteRequest.serverName().setString(value.substring(0, i));
                coyoteRequest.setServerPort(Integer.parseInt(value.substring(i + 1)));
            } else {
                coyoteRequest.serverName().setString(value);
            }
        } catch (IllegalArgumentException iae) {
            // Bad :authority / host header -> 400 response
            coyoteRequest.setNote(Request.NOTE_BAD_REQUEST, Boolean.TRUE);
        }
        // Match host name with SNI if required
        if (!handler.getProtocol().getHttp11Protocol().checkSni(handler.getSniHostName(),
                coyoteRequest.serverName().getString())) {
            headerException = new StreamException(sm.getString("stream.host.sni", getConnectionId(), getIdAsString(),
                    value, handler.getSniHostName()), Http2Error.PROTOCOL_ERROR, getIdAsInt());
        }
    }


    private void compareAuthority(String value) {
        int i;
        try {
            i = Host.parse(value);
            if (i == -1 &&
                    (!value.equals(coyoteRequest.serverName().getString()) || coyoteRequest.getServerPort() != -1) ||
                    i > -1 && ((!value.substring(0, i).equals(coyoteRequest.serverName().getString()) ||
                            Integer.parseInt(value.substring(i + 1)) != coyoteRequest.getServerPort()))) {
                // Host value inconsistent
                headerException = new StreamException(
                        sm.getString("stream.host.inconsistent", getConnectionId(), getIdAsString(), value,
                                coyoteRequest.serverName().getString(),
                                Integer.toString(coyoteRequest.getServerPort())),
                        Http2Error.PROTOCOL_ERROR, getIdAsInt());
            }
        } catch (IllegalArgumentException iae) {
            // Bad :authority / host header -> 400 response
            coyoteRequest.setNote(Request.NOTE_BAD_REQUEST, Boolean.TRUE);
        }

    }


    @Override
    public void setHeaderException(StreamException streamException) {
        if (headerException == null) {
            headerException = streamException;
        }
    }


    @Override
    public void validateHeaders() throws StreamException {
        if (headerException == null) {
            return;
        }
        handler.getHpackDecoder().setHeaderEmitter(Http2UpgradeHandler.HEADER_SINK);
        throw headerException;
    }


    final boolean receivedEndOfHeaders() throws StreamException {
        if (headerState == HEADER_STATE_TRAILER) {
            // The request has already been passed to the container
            return false;
        }

        boolean missingHeader = false;

        if (coyoteRequest.getMethod() == null) {
            missingHeader = true;
        } else if (Method.CONNECT.equals(coyoteRequest.getMethod())) {
            // CONNECT only
            if (!coyoteRequest.scheme().isNull() || !coyoteRequest.requestURI().isNull()) {
                throw new StreamException(
                        sm.getString("stream.header.invalidConnect", getConnectionId(), getIdAsString()),
                        Http2Error.PROTOCOL_ERROR, getIdAsInt());
            }
            if (coyoteRequest.serverName().isNull()) {
                missingHeader = true;
            }
        } else {
            // All other methods
            if (coyoteRequest.scheme().isNull() || coyoteRequest.requestURI().isNull() ||
                    coyoteRequest.serverName().isNull()) {
                missingHeader = true;
            }
        }

        if (missingHeader) {
            throw new StreamException(sm.getString("stream.header.required", getConnectionId(), getIdAsString()),
                    Http2Error.PROTOCOL_ERROR, getIdAsInt());
        }

        // Cookie headers need to be concatenated into a single header
        // See RFC 7540 8.1.2.5
        // Can only do this once the headers are fully received
        if (cookieHeader != null) {
            coyoteRequest.getMimeHeaders().addValue("cookie").setString(cookieHeader.toString());
        }

        if (priorityHeader != null) {
            try {
                Priority p = Priority.parsePriority(new StringReader(priorityHeader.toString()));
                setUrgency(p.getUrgency());
                setIncremental(p.getIncremental());
            } catch (IOException ioe) {
                // Not possible with StringReader
            } catch (IllegalArgumentException iae) {
                // Invalid priority header field values should be ignored
                if (log.isTraceEnabled()) {
                    log.trace(sm.getString("http2Parser.processFramePriorityUpdate.invalid", getConnectionId(),
                            getIdAsString()), iae);
                }
            }
            priorityHeader = null;
        }

        /*
         * RFC 9218, section 7. A PRIORITY_UPDATE frame received while the stream was idle is more recent than the
         * priority header field so it is applied once all the header fields have been processed.
         */
        if (idleStreamPriority != null) {
            setUrgency(idleStreamPriority.getUrgency());
            setIncremental(idleStreamPriority.getIncremental());
            idleStreamPriority = null;
        }

        // Must be resolved before the stream is passed to a container thread
        requestContentLength = getContentLengthLong();
        return true;
    }


    final void writeHeaders() throws IOException {
        // A response that cannot have content cannot have trailer fields either
        boolean endOfStream =
                streamOutputBuffer.hasNoBody() && (noContent || coyoteResponse.getTrailerFields() == null);
        handler.writeHeaders(this, 0, coyoteResponse.getMimeHeaders(), endOfStream,
                Constants.DEFAULT_HEADERS_FRAME_SIZE);
    }


    final void addOutputFilter(OutputFilter filter) {
        http2OutputBuffer.addFilter(filter);
    }


    final void recycleOutputFilters() {
        http2OutputBuffer.recycleFilters();
    }


    final void writeTrailers() throws IOException {
        Supplier<Map<String,String>> trailerFieldsSupplier = coyoteResponse.getTrailerFields();
        if (trailerFieldsSupplier == null) {
            // No supplier was set, end of stream will already have been sent
            return;
        }

        /*
         * Need a dedicated MimeHeaders for trailers as the MimeHeaders from the response needs to be retained in case
         * the access log needs to log header values.
         */
        MimeHeaders mimeHeaders = new MimeHeaders();

        Map<String,String> trailerFields = trailerFieldsSupplier.get();
        if (trailerFields == null) {
            trailerFields = Collections.emptyMap();
        }

        // Copy the contents of the Map to the MimeHeaders
        // TODO: Is there benefit in refactoring this? Is MimeHeaders too
        // heavyweight? Can we reduce the copy/conversions?
        for (Map.Entry<String,String> trailerField : trailerFields.entrySet()) {
            // Ignore disallowed headers
            if (HeaderUtil.isHeaderDisallowedInTrailers(trailerField.getKey())) {
                continue;
            }

            MessageBytes mb = mimeHeaders.addValue(trailerField.getKey());
            mb.setString(trailerField.getValue());
        }

        handler.writeHeaders(this, 0, mimeHeaders, true, Constants.DEFAULT_HEADERS_FRAME_SIZE);
    }


    final void writeAck() throws IOException {
        // The ACK may be requested more than once
        if (!ackSent) {
            ackSent = true;
            handler.writeHeaders(this, 0, ACK_HEADERS, false, Constants.DEFAULT_HEADERS_ACK_FRAME_SIZE);
        }
    }


    final void writeEarlyHints() throws IOException {
        MimeHeaders headers = coyoteResponse.getMimeHeaders();
        StreamProcessor.removeConnectionSpecificHeaders(headers);
        String originalStatus = headers.getHeader(":status");
        headers.setValue(":status").setString("103");
        try {
            handler.writeHeaders(this, 0, headers, false, Constants.DEFAULT_HEADERS_FRAME_SIZE);
        } finally {
            if (originalStatus == null) {
                headers.removeHeader(":status");
            } else {
                headers.setValue(":status").setString(originalStatus);
            }
        }
    }


    @Override
    final String getConnectionId() {
        return handler.getConnectionId();
    }


    final Request getCoyoteRequest() {
        return coyoteRequest;
    }


    final Response getCoyoteResponse() {
        return coyoteResponse;
    }


    @Override
    final ByteBuffer getInputByteBuffer(boolean create) {
        return inputBuffer.getInBuffer(create);
    }


    final void receivedStartOfHeaders(boolean headersEndStream) {
        if (headerState == HEADER_STATE_START) {
            headerState = HEADER_STATE_PSEUDO;
            handler.getHpackDecoder().setMaxHeaderCount(handler.getProtocol().getMaxHeaderCount());
            handler.getHpackDecoder().setMaxHeaderSize(handler.getProtocol().getMaxHeaderSize());
        } else if (headerState == HEADER_STATE_PSEUDO || headerState == HEADER_STATE_REGULAR) {
            // Trailer headers MUST include the end of stream flag
            if (!headersEndStream) {
                headerException = new StreamException(
                        sm.getString("stream.trailerHeader.noEndOfStream", getConnectionId(), getIdAsString()),
                        Http2Error.PROTOCOL_ERROR, getIdAsInt());
            }
            // Always process headers to keep HPack encoder/decoder in sync
            headerState = HEADER_STATE_TRAILER;
            handler.getHpackDecoder().setMaxHeaderCount(handler.getProtocol().getMaxTrailerCount());
            handler.getHpackDecoder().setMaxHeaderSize(handler.getProtocol().getMaxTrailerSize());
        }
        // Parser will catch attempt to send a headers frame after the stream
        // has closed.
        state.receivedStartOfHeaders();
    }


    @Override
    final void receivedData(int dataLength) throws Http2Exception {
        contentLengthReceived += dataLength;
        long contentLengthHeader = getContentLengthLong();
        if (contentLengthHeader > -1 && contentLengthReceived > contentLengthHeader) {
            throw new StreamException(
                    sm.getString("stream.header.contentLength", getConnectionId(), getIdAsString(),
                            Long.valueOf(contentLengthHeader), Long.valueOf(contentLengthReceived)),
                    Http2Error.PROTOCOL_ERROR, getIdAsInt());
        }
    }


    final void receivedEndOfStream() throws Http2Exception {
        if (isContentLengthInconsistent()) {
            throw new StreamException(
                    sm.getString("stream.header.contentLength", getConnectionId(), getIdAsString(),
                            Long.valueOf(getContentLengthLong()), Long.valueOf(contentLengthReceived)),
                    Http2Error.PROTOCOL_ERROR, getIdAsInt());
        }
        state.receivedEndOfStream();
        inputBuffer.notifyEof();
    }

    final long getContentLengthLong() throws StreamException {
        long contentLength = requestContentLength;
        if (contentLength != CONTENT_LENGTH_UNRESOLVED) {
            return contentLength;
        }
        try {
            return coyoteRequest.getContentLengthLong();
        } catch (Exception e) {
            throw new StreamException(
                    sm.getString("stream.header.contentLength.invalid", getConnectionId(), getIdAsString()),
                    Http2Error.PROTOCOL_ERROR, getIdAsInt(), e);
        }
    }

    final boolean isContentLengthInconsistent() throws Http2Exception {
        long contentLengthHeader = getContentLengthLong();
        return contentLengthHeader > -1 && contentLengthReceived != contentLengthHeader;
    }


    final void sentHeaders() {
        state.sentHeaders();
    }


    final void sentEndOfStream() {
        streamOutputBuffer.endOfStreamSent = true;
        state.sentEndOfStream();
    }


    final boolean isReadyForWrite() {
        return streamOutputBuffer.isReady();
    }


    final boolean flush(boolean block) throws IOException {
        return streamOutputBuffer.flush(block);
    }


    final StreamInputBuffer getInputBuffer() {
        return inputBuffer;
    }


    final HttpOutputBuffer getOutputBuffer() {
        return http2OutputBuffer;
    }


    final void sentPushPromise() {
        state.sentPushPromise();
    }


    final boolean isActive() {
        return state.isActive();
    }


    final boolean canWrite() {
        return state.canWrite();
    }


    final void closeIfIdle() {
        state.closeIfIdle();
    }


    final boolean isInputFinished() {
        return !state.isFrameTypePermitted(FrameType.DATA);
    }


    /**
     * Closes the stream following a stream error detected by the connection thread while processing incoming frames.
     * <p>
     * If a {@link StreamProcessor} is still processing the request, the request is, or may become, asynchronous. A
     * waiting processor can only complete its clean-up (remove itself from the waiting processors and recycle itself)
     * when it processes an event so it must be notified of the error. If the request is already in asynchronous mode
     * that is done here. Otherwise it is done by the processor once the request becomes asynchronous.
     *
     * @param streamException The stream error
     */
    final void closeOnStreamError(StreamException streamException) {
        StreamProcessor processor = streamProcessor;
        close(streamException);
        if (processor != null && !recycled) {
            /*
             * Record the error before checking if the request is asynchronous. The processor checks for a recorded
             * error after it has started asynchronous processing (see notifyProcessorOfStreamError()). With both
             * fields volatile, at least one of the two threads is guaranteed to see the other's update so the processor
             * is always notified, whichever thread wins the race.
             */
            streamError = streamException;
            if (processor.isAsync()) {
                notifyProcessorOfStreamError(processor);
            }
        }
    }


    /**
     * Called by the {@link StreamProcessor} once the request has started asynchronous processing. If the connection
     * thread raised a stream error before asynchronous processing started it will not have notified the processor, so
     * do so now. Without the notification, nothing would clean up the processor until the asynchronous timeout fired
     * (or never, if there is no timeout).
     *
     * @param processor The processor for this stream
     */
    final void notifyProcessorOfStreamError(StreamProcessor processor) {
        // Notify once only, whichever thread gets here first
        if (streamError != null && !recycled && streamErrorNotified.compareAndSet(false, true)) {
            /*
             * The request is deliberately not touched here. This may be called from a thread that does not own the
             * request and the attributes of the request are not thread-safe. The processor sets the error attribute on
             * the request when it processes the event (see StreamProcessor.process()).
             *
             * If the processor has already cleaned up before the event is processed, it ignores the event.
             */
            processor.processSocketEvent(SocketEvent.ERROR, true);
        }
    }


    /**
     * Obtain the stream error, if any, that was raised by the connection thread while the request for this stream was
     * still being processed.
     *
     * @return The stream error or {@code null}
     */
    final StreamException getStreamError() {
        return streamError;
    }


    /*
     * Called once the connection has been closed. Pending asynchronous writes will not be notified.
     */
    final void connectionClosed() {
        StreamProcessor processor = streamProcessor;
        if (processor != null) {
            processor.connectionClosed();
        }
    }


    final boolean isRecycled() {
        return recycled;
    }


    /*
     * Package private only so that tests can wait until recycling has finished, including returning the request and
     * response to the pool if that was allowed, before checking the result. isRecycled() is true as soon as recycling
     * starts. Not used by production code.
     */
    final boolean isRecycleComplete() {
        return recycleComplete;
    }


    /*
     * Package private only so that tests can obtain the processor for a stream without using reflection. Not used by
     * production code.
     */
    final StreamProcessor getStreamProcessor() {
        return streamProcessor;
    }


    final void setStreamProcessor(StreamProcessor streamProcessor) {
        this.streamProcessor = streamProcessor;
    }


    final void close(Http2Exception http2Exception) {
        if (http2Exception instanceof ConnectionException) {
            handler.closeConnection(http2Exception);
        } else {
            try {
                StreamException se = (StreamException) http2Exception;
                // se may be null when the clean-up is required without sending the reset
                if (se != null) {
                    if (log.isTraceEnabled()) {
                        log.trace(sm.getString("stream.reset.send", getConnectionId(), getIdAsString(), se.getError()));
                    }

                    // Need to update state atomically with the sending of the RST
                    // frame else other threads currently working with this stream
                    // may see the state change and send a RST frame before the RST
                    // frame triggered by this thread. If that happens the client
                    // may see out of order RST frames which may hard to follow if
                    // the client is unaware the RST frames may be received out of
                    // order.
                    handler.sendStreamReset(state, se);
                }

                cancelAllocationRequests();
                inputBuffer.swallowUnread();
            } catch (IOException ioe) {
                ConnectionException ce =
                        new ConnectionException(sm.getString("stream.reset.fail", getConnectionId(), getIdAsString()),
                                Http2Error.PROTOCOL_ERROR, ioe);
                handler.closeConnection(ce);
            }
        }
        replace();
        // If processing of this stream has not started, it never will
        handler.discardQueuedStream(this);
    }


    /*
     * This method calls the handler to replace this stream with an implementation that uses less memory. This is useful
     * because Stream instances are retained for a period after the Stream closes.
     */
    final void replace() {
        int remaining;
        // May be null if stream was closed before any DATA frames were processed. The client then still has the whole
        // stream window available.
        ByteBuffer inputByteBuffer = getInputByteBuffer(false);
        if (inputByteBuffer == null) {
            remaining = handler.getLocalSettings().getInitialWindowSize();
        } else {
            remaining = inputByteBuffer.remaining();
        }
        handler.replaceStream(this, new RecycledStream(getConnectionId(), getIdentifier(), state, remaining));
    }


    /*
     * This method is called recycle for consistency with the rest of the Tomcat code base. It does not recycle the
     * Stream since Stream objects are not re-used. It does recycle the request and response objects and ensures that
     * this is only done once.
     *
     * replace() should have been called before calling this method.
     *
     * It is important that this method is not called until any concurrent processing for the stream has completed. This
     * is currently achieved by:
     *
     * - only the StreamProcessor calls this method
     *
     * - the Http2UpgradeHandler does not call this method
     *
     * - this method is called once the StreamProcessor considers the Stream closed
     *
     * - the request and response are only added to the pool for re-use if the StreamProcessor considers the Stream to
     * have completed cleanly. If the Stream was closed due to an error, an application thread may still be using the
     * request and/or response (e.g. blocked in a write when an asynchronous timeout fired) so they must not be re-used.
     *
     * In theory, the protection against duplicate calls is not required in this method (the code in StreamProcessor
     * should be sufficient) but it is implemented as precaution along with the WARN level logging.
     */
    final void recycle(boolean reuseRequestAndResponse) {
        if (recycled) {
            log.warn(sm.getString("stream.recycle.duplicate", getConnectionId(), getIdAsString()));
            return;
        }
        synchronized (recycledLock) {
            if (recycled) {
                log.warn(sm.getString("stream.recycle.duplicate", getConnectionId(), getIdAsString()));
                return;
            }
            recycled = true;
        }
        if (log.isTraceEnabled()) {
            log.trace(sm.getString("stream.recycle.first", getConnectionId(), getIdAsString()));
        }
        try {
            // Notes are not reset when request is recycled but this is a per request note
            coyoteRequest.setNote(Request.NOTE_BAD_REQUEST, null);
            coyoteRequest.recycle();
            coyoteResponse.recycle();
            if (reuseRequestAndResponse) {
                handler.getProtocol().pushRequestAndResponse(coyoteRequest);
            }
        } finally {
            recycleComplete = true;
        }
    }


    final boolean isPushSupported() {
        return handler.getRemoteSettings().getEnablePush();
    }


    final void push(Request request) throws IOException {
        // Can only push when supported and from a peer initiated stream
        if (!isPushSupported() || getIdAsInt() % 2 == 0) {
            return;
        }
        // Set the special HTTP/2 headers
        request.getMimeHeaders().addValue(":method").setString(request.getMethod());
        request.getMimeHeaders().addValue(":scheme").duplicate(request.scheme());
        StringBuilder path = new StringBuilder(request.requestURI().toString());
        if (!request.queryString().isNull()) {
            path.append('?');
            path.append(request.queryString().toString());
        }
        request.getMimeHeaders().addValue(":path").setString(path.toString());

        // Authority needs to include the port only if a non-standard port is
        // being used.
        if (!(request.scheme().equals("http") && request.getServerPort() == 80) &&
                !(request.scheme().equals("https") && request.getServerPort() == 443)) {
            request.getMimeHeaders().addValue(":authority")
                    .setString(request.serverName().getString() + ":" + request.getServerPort());
        } else {
            request.getMimeHeaders().addValue(":authority").duplicate(request.serverName());
        }

        push(handler, request, this);
    }


    boolean isTrailerFieldsReady() {
        // Once EndOfStream has been received, canRead will be false
        return !state.canRead();
    }


    boolean isTrailerFieldsSupported() {
        return !streamOutputBuffer.endOfStreamSent;
    }


    boolean canReset() {
        return state.canReset();
    }


    StreamException getResetException() {
        return streamOutputBuffer.reset;
    }


    int getWindowUpdateSizeToWrite(int increment) {
        int result;
        int threshold = handler.getProtocol().getOverheadWindowUpdateThreshold();
        synchronized (pendingWindowUpdateForStreamLock) {
            if (increment > threshold) {
                result = increment + pendingWindowUpdateForStream;
                pendingWindowUpdateForStream = 0;
            } else {
                pendingWindowUpdateForStream += increment;
                if (pendingWindowUpdateForStream > threshold) {
                    result = pendingWindowUpdateForStream;
                    pendingWindowUpdateForStream = 0;
                } else {
                    result = 0;
                }
            }
        }
        return result;
    }


    public int getUrgency() {
        return urgency;
    }


    public void setUrgency(int urgency) {
        this.urgency = urgency;
    }


    public boolean getIncremental() {
        return incremental;
    }


    public void setIncremental(boolean incremental) {
        this.incremental = incremental;
    }


    void setIdleStreamPriority(Priority idleStreamPriority) {
        this.idleStreamPriority = idleStreamPriority;
    }


    int decrementAndGetActiveRemoteStreamCount() {
        /*
         * Protect against mis-counting of active streams. This method should only be called once per stream but since
         * the count of active streams is used to enforce the maximum concurrent streams limit, make sure each stream is
         * only removed from the active count exactly once.
         */
        if (removedFromActiveCount.compareAndSet(false, true)) {
            return handler.activeRemoteStreamCount.decrementAndGet();
        } else {
            return handler.activeRemoteStreamCount.get();
        }
    }


    private static void push(final Http2UpgradeHandler handler, final Request request, final Stream stream)
            throws IOException {
        if (org.apache.coyote.Constants.IS_SECURITY_ENABLED) {
            try {
                AccessController.doPrivileged(new PrivilegedPush(handler, request, stream));
            } catch (PrivilegedActionException ex) {
                Exception e = ex.getException();
                if (e instanceof IOException) {
                    throw (IOException) e;
                } else {
                    throw new IOException(ex);
                }
            }

        } else {
            handler.push(request, stream);
        }
    }


    private static class PrivilegedPush implements PrivilegedExceptionAction<Void> {

        private final Http2UpgradeHandler handler;
        private final Request request;
        private final Stream stream;

        PrivilegedPush(Http2UpgradeHandler handler, Request request, Stream stream) {
            this.handler = handler;
            this.request = request;
            this.stream = stream;
        }

        @Override
        public Void run() throws IOException {
            handler.push(request, stream);
            return null;
        }
    }


    class StreamOutputBuffer implements HttpOutputBuffer, WriteBuffer.Sink {

        private final Lock writeLock = new ReentrantLock();
        private final ByteBuffer buffer = ByteBuffer.allocate(8 * 1024);
        private final WriteBuffer writeBuffer = new WriteBuffer(32 * 1024);
        // Flag that indicates that data was left over on a previous
        // non-blocking write. Once set, this flag stays set until all the data
        // has been written.
        private boolean dataLeft;
        private volatile long written = 0;
        private int streamReservation = 0;
        private volatile boolean closed = false;
        private volatile StreamException reset = null;
        private volatile boolean endOfStreamSent = false;

        /*
         * The write methods share a common lock to ensure that only one thread at a time is able to access the buffer.
         * Without this protection, a client that performed concurrent writes could corrupt the buffer.
         */

        @Override
        public final int doWrite(ByteBuffer chunk) throws IOException {
            writeLock.lock();
            try {
                if (closed) {
                    if (reset != null) {
                        // The stream has been reset. That is a stream error, not a connection error.
                        throw new CloseNowException(reset);
                    }
                    throw new IOException(sm.getString("stream.closed", getConnectionId(), getIdAsString()));
                }
                // As for HTTP/1.1, discard data beyond the content length. Sending it makes the response malformed.
                long contentLength = coyoteResponse.getContentLengthLong();
                if (contentLength > -1) {
                    long remaining = contentLength - written;
                    if (remaining <= 0) {
                        chunk.position(chunk.limit());
                        return 0;
                    } else if (chunk.remaining() > remaining) {
                        chunk.limit(chunk.position() + (int) remaining);
                    }
                }
                // chunk is always fully written
                int result = chunk.remaining();
                if (writeBuffer.isEmpty()) {
                    int chunkLimit = chunk.limit();
                    while (chunk.remaining() > 0) {
                        int thisTime = Math.min(buffer.remaining(), chunk.remaining());
                        chunk.limit(chunk.position() + thisTime);
                        buffer.put(chunk);
                        chunk.limit(chunkLimit);
                        if (chunk.remaining() > 0 && !buffer.hasRemaining()) {
                            // Only flush if we have more data to write and the buffer
                            // is full
                            if (flush(true, coyoteResponse.getWriteListener() == null)) {
                                writeBuffer.add(chunk);
                                dataLeft = true;
                                break;
                            }
                        }
                    }
                } else {
                    writeBuffer.add(chunk);
                }
                written += result;
                return result;
            } finally {
                writeLock.unlock();
            }
        }

        final boolean flush(boolean block) throws IOException {
            writeLock.lock();
            try {
                /*
                 * Need to ensure that there is exactly one call to flush even when there is no data to write. Too few
                 * calls (i.e. zero) and the end of stream message is not sent for a completed asynchronous write. Too
                 * many calls and the end of stream message is sent too soon and trailer headers are not sent.
                 */
                boolean dataInBuffer = buffer.position() > 0;
                boolean flushed = false;

                if (dataInBuffer) {
                    dataInBuffer = flush(false, block);
                    flushed = true;
                }

                if (dataInBuffer) {
                    dataLeft = true;
                } else {
                    if (writeBuffer.isEmpty()) {
                        // Both buffer and writeBuffer are empty.
                        if (flushed) {
                            dataLeft = false;
                        } else {
                            dataLeft = flush(false, block);
                        }
                    } else {
                        dataLeft = writeBuffer.write(this, block);
                    }
                }

                return dataLeft;
            } finally {
                writeLock.unlock();
            }
        }

        private boolean flush(boolean writeInProgress, boolean block) throws IOException {
            writeLock.lock();
            try {
                if (log.isTraceEnabled()) {
                    log.trace(sm.getString("stream.outputBuffer.flush.debug", getConnectionId(), getIdAsString(),
                            Integer.toString(buffer.position()), Boolean.toString(writeInProgress),
                            Boolean.toString(closed)));
                }
                if (buffer.position() == 0) {
                    if (closed && !endOfStreamSent) {
                        // Handling this special case here is simpler than trying
                        // to modify the following code to handle it.
                        handler.writeBody(Stream.this, buffer, 0, coyoteResponse.getTrailerFields() == null);
                    }
                    // Buffer is empty. Nothing to do.
                    return false;
                }
                buffer.flip();
                int left = buffer.remaining();
                while (left > 0) {
                    if (streamReservation == 0) {
                        streamReservation = reserveWindowSize(left, block);
                        if (streamReservation == 0) {
                            // Must be non-blocking.
                            // Note: Can't add to the writeBuffer here as the write
                            // may originate from the writeBuffer.
                            buffer.compact();
                            return true;
                        }
                    }
                    while (streamReservation > 0) {
                        int connectionReservation = handler.reserveWindowSize(Stream.this, streamReservation, block);
                        if (connectionReservation == 0) {
                            // Must be non-blocking.
                            // Note: Can't add to the writeBuffer here as the write
                            // may originate from the writeBuffer.
                            buffer.compact();
                            return true;
                        }
                        // Do the write
                        if (!handler.writeBody(Stream.this, buffer, connectionReservation, !writeInProgress && closed &&
                                left == connectionReservation && coyoteResponse.getTrailerFields() == null)) {
                            handler.releaseConnectionAllocation(connectionReservation);
                        }
                        streamReservation -= connectionReservation;
                        left -= connectionReservation;
                    }
                }
                buffer.clear();
                return false;
            } finally {
                writeLock.unlock();
            }
        }

        final boolean isReady() {
            writeLock.lock();
            try {
                // Bug 63682
                // Only want to return false if the window size is zero AND we are
                // already waiting for an allocation.
                return (getWindowSize() <= 0 || !allocationManager.isWaitingForStream()) &&
                        (handler.getWindowSize() <= 0 || !allocationManager.isWaitingForConnection()) && !dataLeft;
            } finally {
                writeLock.unlock();
            }
        }

        @Override
        public final long getBytesWritten() {
            return written;
        }

        @Override
        public final void end() throws IOException {
            if (reset != null) {
                throw new CloseNowException(reset);
            }
            if (!closed) {
                closed = true;
                flush(true);
                writeTrailers();
            }
        }

        /**
         * @return <code>true</code> if it is certain that the associated response has no body.
         */
        final boolean hasNoBody() {
            return ((written == 0) && closed);
        }

        @Override
        public void flush() throws IOException {
            /*
             * This method should only be called during blocking I/O. All the Servlet API calls that end up here are
             * illegal during non-blocking I/O. Servlet 5.4. However, the wording Servlet specification states that the
             * behaviour is undefined so we do the best we can, which is to perform a flush using blocking I/O or
             * non-blocking I/O based depending on which is currently in use.
             */
            flush(getCoyoteResponse().getWriteListener() == null);
        }

        @Override
        public boolean writeFromBuffer(ByteBuffer src, boolean blocking) throws IOException {
            writeLock.lock();
            try {
                int chunkLimit = src.limit();
                while (src.remaining() > 0) {
                    int thisTime = Math.min(buffer.remaining(), src.remaining());
                    src.limit(src.position() + thisTime);
                    buffer.put(src);
                    src.limit(chunkLimit);
                    if (flush(false, blocking)) {
                        return true;
                    }
                }
                return false;
            } finally {
                writeLock.unlock();
            }
        }
    }


    abstract class StreamInputBuffer implements InputBuffer {

        private volatile boolean resetErrorDispatched;

        /*
         * Notifies the application, via the ReadListener, WriteListener and/or AsyncListener, that the client has reset
         * the stream or that the connection has been closed.
         */
        final void dispatchResetError() {
            /*
             * There is a potential race between a reset being received by the Http2UpgradeHandler and the
             * StreamProcessor recycling the Stream. The use of recycledLock ensures that an attempt is not made to
             * notify the application after the Stream has been recycled.
             */
            if (!recycled && !resetErrorDispatched) {
                synchronized (recycledLock) {
                    if (!recycled && !resetErrorDispatched) {
                        resetErrorDispatched = true;
                        getCoyoteRequest().setAttribute(RequestDispatcher.ERROR_EXCEPTION,
                                new IOException(sm.getString("stream.clientReset")));
                        coyoteRequest.action(ActionCode.DISPATCH_ERROR, null);
                        coyoteRequest.action(ActionCode.DISPATCH_EXECUTE, null);
                    }
                }
            }
        }

        abstract void receiveReset();

        abstract void swallowUnread() throws IOException;

        abstract void notifyEof();

        /**
         * Return, creating if necessary, the input buffer.
         *
         * @return The input buffer
         *
         * @deprecated Unused. Will be removed in Tomcat 11.
         */
        @Deprecated
        ByteBuffer getInBuffer() {
            return getInBuffer(true);
        }

        abstract ByteBuffer getInBuffer(boolean create);

        abstract void onDataAvailable() throws IOException;

        abstract boolean isReadyForRead();

        abstract boolean isRequestBodyFullyRead();

        abstract void insertReplayedBody(ByteChunk body);

        protected abstract boolean timeoutRead(long now);
    }


    class StandardStreamInputBuffer extends StreamInputBuffer {

        private final Lock readStateLock = new ReentrantLock();
        /*
         * Two buffers are required to avoid various multi-threading issues. These issues arise from the fact that the
         * Stream (or the Request/Response) used by the application is processed in one thread but the connection is
         * processed in another. Therefore it is possible that a request body frame could be received before the
         * application is ready to read it. If it isn't buffered, processing of the connection (and hence all streams)
         * would block until the application read the data. Hence the incoming data has to be buffered. If only one
         * buffer was used then it could become corrupted if the connection thread is trying to add to it at the same
         * time as the application is read it. While it should be possible to avoid this corruption by careful use of
         * the buffer it would still require the same copies as using two buffers and the behaviour would be less clear.
         *
         * The buffers are created lazily because they quickly add up to a lot of memory and most requests do not have
         * bodies.
         */
        // This buffer is used to populate the ByteChunk passed in to the read
        // method
        private byte[] outBuffer;
        // This buffer is the destination for incoming data. It is normally is
        // 'write mode'.
        private volatile ByteBuffer inBuffer;
        // The number of bytes at the start of inBuffer that are a replayed request body rather than data received from
        // the client. The client has already been credited for these bytes so no further window update is sent for
        // them. Only modified while synchronized on inBuffer (or before inBuffer is published).
        private volatile int replayedBytes;
        private volatile boolean readInterest;
        // If readInterest is true, data must be available to read no later than this time, measured with
        // System.nanoTime(). null means no timeout.
        private volatile Long readTimeoutExpiry;
        private volatile boolean closed;
        private volatile boolean resetReceived;

        private int endOfInput() throws IOException {
            // Closed or reset while the application is still reading is not a clean end of input
            if (closed || state.isReset()) {
                throw new IOException(sm.getString("stream.inputBuffer.reset"));
            }
            return -1;
        }


        @SuppressWarnings("deprecation")
        @Override
        public final int doRead(ApplicationBufferHandler applicationBufferHandler) throws IOException {

            ensureBuffersExist();

            int written;
            int windowUpdateSize;

            // It is still possible that the stream has been closed and inBuffer
            // set to null between the call to ensureBuffersExist() above and
            // the sync below. The checks just before and just inside the sync
            // ensure we don't get any NPEs reported.
            ByteBuffer tmpInBuffer = inBuffer;
            if (tmpInBuffer == null) {
                return endOfInput();
            }
            // Ensure that only one thread accesses inBuffer at a time
            synchronized (tmpInBuffer) {
                if (inBuffer == null) {
                    return endOfInput();
                }
                boolean canRead = false;
                // Only required if the read has to wait. The timeout is measured from the start of the wait.
                boolean waiting = false;
                long readTimeout = 0;
                long startNanos = 0;
                while (inBuffer.position() == 0 && (canRead = isActive() && !isInputFinished())) {
                    // Need to block until some data is written
                    try {
                        if (log.isTraceEnabled()) {
                            log.trace(sm.getString("stream.inputBuffer.empty"));
                        }

                        if (!waiting) {
                            waiting = true;
                            readTimeout = handler.getProtocol().getStreamReadTimeout();
                            startNanos = System.nanoTime();
                        }

                        if (readTimeout > 0) {
                            // Wake-ups without data (e.g. an empty DATA frame) must not be treated as a timeout
                            long remainingMillis =
                                    readTimeout - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
                            if (remainingMillis <= 0) {
                                String msg = sm.getString("stream.inputBuffer.readTimeout");
                                StreamException se = new StreamException(msg, Http2Error.ENHANCE_YOUR_CALM,
                                        getIdAsInt());
                                // Trigger a reset once control returns to Tomcat
                                coyoteResponse.setError();
                                streamOutputBuffer.reset = se;
                                throw new CloseNowException(msg, se);
                            }
                            inBuffer.wait(remainingMillis);
                        } else {
                            inBuffer.wait();
                        }

                        if (resetReceived) {
                            throw new IOException(sm.getString("stream.inputBuffer.reset"));
                        }
                    } catch (InterruptedException e) {
                        // Possible shutdown / rst or similar. Use an
                        // IOException to signal to the client that further I/O
                        // isn't possible for this Stream.
                        throw new IOException(e);
                    }
                }

                if (inBuffer.position() > 0) {
                    // Data is available in the inBuffer. Copy it to the
                    // outBuffer.
                    inBuffer.flip();
                    written = inBuffer.remaining();
                    if (log.isTraceEnabled()) {
                        log.trace(sm.getString("stream.inputBuffer.copy", Integer.toString(written)));
                    }
                    inBuffer.get(outBuffer, 0, written);
                    inBuffer.clear();
                    // The whole buffer has been consumed, including any replayed body
                    windowUpdateSize = written - Math.min(replayedBytes, written);
                    replayedBytes = 0;
                } else if (!canRead) {
                    return endOfInput();
                } else {
                    // Should never happen
                    throw new IllegalStateException();
                }
            }

            applicationBufferHandler.setByteBuffer(ByteBuffer.wrap(outBuffer, 0, written));

            // Increment client-side flow control windows by the number of bytes
            // read. Replayed bytes were never sent again by the client so are excluded.
            if (windowUpdateSize > 0) {
                handler.writeWindowUpdate(Stream.this, windowUpdateSize, true);
            }

            return written;
        }


        @Override
        final boolean isReadyForRead() {
            ensureBuffersExist();

            readStateLock.lock();
            try {
                if (available() > 0) {
                    return true;
                }

                if (resetReceived) {
                    // Trigger ReadListener.onError()
                    getCoyoteRequest().setAttribute(RequestDispatcher.ERROR_EXCEPTION,
                            new IOException(sm.getString("stream.clientResetRequest")));
                    coyoteRequest.action(ActionCode.DISPATCH_ERROR, null);
                    coyoteRequest.action(ActionCode.DISPATCH_EXECUTE, null);

                    return false;
                }

                if (!isRequestBodyFullyRead()) {
                    /*
                     * Data is written to the buffer without holding readStateLock so it may have arrived since the
                     * check above. If it has, report it now rather than registering read interest which would trigger
                     * an unnecessary dispatch. Any data that arrives after this point will trigger a call to
                     * onDataAvailable() which is blocked on readStateLock until this method returns.
                     */
                    if (available() > 0) {
                        return true;
                    }
                    long readTimeout = handler.getProtocol().getStreamReadTimeout();
                    // Set the deadline before the read interest, so that a concurrent timeout check that sees the
                    // interest also sees the deadline that belongs to it rather than one left by an earlier read
                    if (readTimeout > 0) {
                        readTimeoutExpiry =
                                Long.valueOf(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(readTimeout));
                    } else {
                        readTimeoutExpiry = null;
                    }
                    readInterest = true;
                }

                return false;
            } finally {
                readStateLock.unlock();
            }
        }

        @Override
        final boolean isRequestBodyFullyRead() {
            readStateLock.lock();
            try {
                /*
                 * Check for end of input first. The producer buffers data before it records end of stream so, once
                 * input is finished, the buffer check is reliable. The reverse order allows an old "buffer empty"
                 * observation to be combined with a newer "input finished" observation.
                 */
                return isInputFinished() && (inBuffer == null || inBuffer.position() == 0);
            } finally {
                readStateLock.unlock();
            }
        }


        @Override
        public final int available() {
            readStateLock.lock();
            try {
                if (inBuffer == null) {
                    return 0;
                }
                return inBuffer.position();
            } finally {
                readStateLock.unlock();
            }
        }


        /*
         * Called after placing some data in the inBuffer.
         */
        @Override
        final void onDataAvailable() throws IOException {
            readStateLock.lock();
            try {
                if (closed) {
                    swallowUnread();
                } else if (readInterest) {
                    if (available() == 0 && !isInputFinished()) {
                        /*
                         * There is nothing to read. Either the DATA frame was empty or the application has already
                         * read the data. The ReadListener must not be notified, and the read interest and the read
                         * timeout that belongs to it remain in place for the next DATA frame.
                         */
                        return;
                    }
                    if (log.isTraceEnabled()) {
                        log.trace(sm.getString("stream.inputBuffer.dispatch"));
                    }
                    readInterest = false;
                    coyoteRequest.action(ActionCode.DISPATCH_READ, null);
                    // Always need to dispatch since this thread is processing
                    // the incoming connection and streams are processed on their
                    // own.
                    coyoteRequest.action(ActionCode.DISPATCH_EXECUTE, null);
                } else {
                    if (log.isTraceEnabled()) {
                        log.trace(sm.getString("stream.inputBuffer.signal"));
                    }
                    synchronized (inBuffer) {
                        inBuffer.notifyAll();
                    }
                }
            } finally {
                readStateLock.unlock();
            }
        }


        @Override
        final ByteBuffer getInBuffer(boolean create) {
            if (create) {
                ensureBuffersExist();
            }
            return inBuffer;
        }


        @Override
        final void insertReplayedBody(ByteChunk body) {
            readStateLock.lock();
            try {
                /*
                 * The buffer must be in write mode (position = number of buffered bytes, limit = capacity) as that is
                 * the state expected by the other users of inBuffer. Ensure outBuffer exists as ensureBuffersExist()
                 * only creates it when inBuffer is null. Allow for a full initial flow control window in addition to
                 * the replayed body for any DATA frames already in flight when the replay was initiated.
                 */
                int length = body.getLength();
                int capacity = handler.getLocalSettings().getInitialWindowSize() + length;
                ByteBuffer newInBuffer = ByteBuffer.allocate(capacity);
                newInBuffer.put(body.getBytes(), body.getStart(), length);
                outBuffer = new byte[capacity];
                replayedBytes = length;
                inBuffer = newInBuffer;
            } finally {
                readStateLock.unlock();
            }
        }


        private void ensureBuffersExist() {
            if (inBuffer == null && !closed) {
                // The client must obey Tomcat's window size when sending so
                // this is the initial window size set by Tomcat that the client
                // uses (i.e. the local setting is required here).
                int size = handler.getLocalSettings().getInitialWindowSize();
                readStateLock.lock();
                try {
                    if (inBuffer == null && !closed) {
                        inBuffer = ByteBuffer.allocate(size);
                        outBuffer = new byte[size];
                    }
                } finally {
                    readStateLock.unlock();
                }
            }
        }


        @Override
        final void receiveReset() {
            if (inBuffer != null) {
                synchronized (inBuffer) {
                    resetReceived = true;
                    inBuffer.notifyAll();
                }
            }

            // If a read is in progress, cancel it.
            readStateLock.lock();
            try {
                if (readInterest) {
                    readInterest = false;
                }
            } finally {
                readStateLock.unlock();
            }

            dispatchResetError();
        }

        @Override
        final void notifyEof() {
            /*
             * The stream may be ended by a frame that is not a DATA frame (trailers), in which case there is no call
             * to onDataAvailable(). A non-blocking read that is waiting for data needs to be told there is none.
             */
            readStateLock.lock();
            try {
                if (readInterest && !closed) {
                    if (log.isTraceEnabled()) {
                        log.trace(sm.getString("stream.inputBuffer.dispatch"));
                    }
                    readInterest = false;
                    coyoteRequest.action(ActionCode.DISPATCH_READ, null);
                    // Always need to dispatch since this thread is processing the incoming connection and streams are
                    // processed on their own.
                    coyoteRequest.action(ActionCode.DISPATCH_EXECUTE, null);
                }
            } finally {
                readStateLock.unlock();
            }
            // Blocking reads wait internally
            if (inBuffer != null) {
                synchronized (inBuffer) {
                    inBuffer.notifyAll();
                }
            }
        }

        @Override
        final void swallowUnread() throws IOException {
            readStateLock.lock();
            try {
                closed = true;
            } finally {
                readStateLock.unlock();
            }
            if (inBuffer != null) {
                int unreadByteCount;
                int swallowedByteCount;
                synchronized (inBuffer) {
                    unreadByteCount = inBuffer.position();
                    // The client has already been credited for any replayed bytes
                    swallowedByteCount = unreadByteCount - Math.min(replayedBytes, unreadByteCount);
                    replayedBytes = 0;
                    if (log.isTraceEnabled()) {
                        log.trace(sm.getString("stream.inputBuffer.swallowUnread", Integer.valueOf(unreadByteCount)));
                    }
                    if (unreadByteCount > 0) {
                        inBuffer.position(0);
                        inBuffer.limit(inBuffer.limit() - unreadByteCount);
                    }
                    inBuffer.notifyAll();
                }
                // Do this outside of the sync because:
                // - it doesn't need to be inside the sync
                // - if inside the sync it can trigger a deadlock
                // https://markmail.org/message/vbglzkvj6wxlhh3p
                if (swallowedByteCount > 0) {
                    handler.onSwallowedDataFramePayload(getIdAsInt(), swallowedByteCount);
                }
            }
        }


        @Override
        protected boolean timeoutRead(long now) {
            if (!readInterest) {
                return false;
            }
            // Read once as it may be changed by a concurrent read
            Long readTimeoutExpiry = this.readTimeoutExpiry;
            return readTimeoutExpiry != null && readTimeoutExpiry.longValue() - now < 0;
        }
    }


    class SavedRequestStreamInputBuffer extends StreamInputBuffer {

        private final SavedRequestInputFilter inputFilter;

        SavedRequestStreamInputBuffer(SavedRequestInputFilter inputFilter) {
            this.inputFilter = inputFilter;
        }


        @Override
        public int doRead(ApplicationBufferHandler handler) throws IOException {
            return inputFilter.doRead(handler);
        }

        @Override
        public int available() {
            return inputFilter.available();
        }

        @Override
        void receiveReset() {
            /*
             * The request body, if any, has already been read so there is no read to cancel.
             *
             * This class is also used for pushed streams. A client may reset a pushed stream as soon as it receives the
             * PUSH_PROMISE frame, at which point the StreamProcessor may not have been fully constructed. Therefore,
             * only notify the application for the HTTP/1.1 upgrade stream.
             */
            if (HTTP_UPGRADE_STREAM.equals(getIdentifier())) {
                dispatchResetError();
            }
        }

        @Override
        void swallowUnread() throws IOException {
            // NO-OP
        }

        @Override
        void notifyEof() {
            // NO-OP
        }

        @Override
        ByteBuffer getInBuffer(boolean create) {
            return null;
        }

        @Override
        void onDataAvailable() throws IOException {
            // NO-OP
        }

        @Override
        boolean isReadyForRead() {
            return true;
        }

        @Override
        boolean isRequestBodyFullyRead() {
            return inputFilter.isFinished();
        }

        @Override
        void insertReplayedBody(ByteChunk body) {
            // NO-OP
        }


        @Override
        protected boolean timeoutRead(long now) {
            // Reading from a saved request. Will never time out.
            return false;
        }
    }
}
