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
package org.apache.tomcat.util.net;

import java.nio.ByteBuffer;

import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLEngineResult;
import javax.net.ssl.SSLEngineResult.HandshakeStatus;
import javax.net.ssl.SSLEngineResult.Status;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSession;

/**
 * Wraps an {@link SSLEngine} so that it handles input the way the OpenSSL based engines do. Each unwrap consumes all of
 * the input, holding what it cannot process yet, and processes as many records as it can. The result of an unwrap may
 * therefore report plaintext together with {@link Status#CLOSED}, and the engine may hold records while the caller's
 * input buffer is empty.
 */
public class TesterBufferingSslEngine extends SSLEngine {

    private final SSLEngine delegate;
    // Input that has been consumed but not processed. Kept in write mode.
    private final ByteBuffer held;


    public TesterBufferingSslEngine(SSLEngine delegate) {
        this.delegate = delegate;
        held = ByteBuffer.allocate(delegate.getSession().getPacketBufferSize() * 4);
    }


    @Override
    public SSLEngineResult unwrap(ByteBuffer src, ByteBuffer[] dsts, int offset, int length) throws SSLException {
        int consumed = src.remaining();
        held.put(src);
        held.flip();
        int produced = 0;
        SSLEngineResult result;
        try {
            do {
                result = delegate.unwrap(held, dsts, offset, length);
                produced += result.bytesProduced();
            } while (result.getStatus() == Status.OK && held.hasRemaining());
        } finally {
            held.compact();
        }
        Status status = result.getStatus();
        if (status != Status.CLOSED && produced > 0) {
            // Report the records that were processed, the next unwrap reports why the last one was not
            status = Status.OK;
        }
        return new SSLEngineResult(status, result.getHandshakeStatus(), consumed, produced);
    }


    @Override
    public SSLEngineResult wrap(ByteBuffer[] srcs, int offset, int length, ByteBuffer dst) throws SSLException {
        return delegate.wrap(srcs, offset, length, dst);
    }


    @Override
    public Runnable getDelegatedTask() {
        return delegate.getDelegatedTask();
    }


    @Override
    public void closeInbound() throws SSLException {
        delegate.closeInbound();
    }


    @Override
    public boolean isInboundDone() {
        return delegate.isInboundDone();
    }


    @Override
    public void closeOutbound() {
        delegate.closeOutbound();
    }


    @Override
    public boolean isOutboundDone() {
        return delegate.isOutboundDone();
    }


    @Override
    public String[] getSupportedCipherSuites() {
        return delegate.getSupportedCipherSuites();
    }


    @Override
    public String[] getEnabledCipherSuites() {
        return delegate.getEnabledCipherSuites();
    }


    @Override
    public void setEnabledCipherSuites(String[] suites) {
        delegate.setEnabledCipherSuites(suites);
    }


    @Override
    public String[] getSupportedProtocols() {
        return delegate.getSupportedProtocols();
    }


    @Override
    public String[] getEnabledProtocols() {
        return delegate.getEnabledProtocols();
    }


    @Override
    public void setEnabledProtocols(String[] protocols) {
        delegate.setEnabledProtocols(protocols);
    }


    @Override
    public SSLSession getSession() {
        return delegate.getSession();
    }


    @Override
    public void beginHandshake() throws SSLException {
        delegate.beginHandshake();
    }


    @Override
    public HandshakeStatus getHandshakeStatus() {
        return delegate.getHandshakeStatus();
    }


    @Override
    public void setUseClientMode(boolean mode) {
        delegate.setUseClientMode(mode);
    }


    @Override
    public boolean getUseClientMode() {
        return delegate.getUseClientMode();
    }


    @Override
    public void setNeedClientAuth(boolean need) {
        delegate.setNeedClientAuth(need);
    }


    @Override
    public boolean getNeedClientAuth() {
        return delegate.getNeedClientAuth();
    }


    @Override
    public void setWantClientAuth(boolean want) {
        delegate.setWantClientAuth(want);
    }


    @Override
    public boolean getWantClientAuth() {
        return delegate.getWantClientAuth();
    }


    @Override
    public void setEnableSessionCreation(boolean flag) {
        delegate.setEnableSessionCreation(flag);
    }


    @Override
    public boolean getEnableSessionCreation() {
        return delegate.getEnableSessionCreation();
    }
}
