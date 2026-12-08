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
package org.apache.coyote.http11.upgrade;

import java.io.IOException;
import java.nio.ByteBuffer;

import jakarta.servlet.http.WebConnection;

import org.apache.coyote.AbstractProcessorLight;
import org.apache.coyote.Request;
import org.apache.coyote.UpgradeToken;
import org.apache.tomcat.util.net.AbstractEndpoint.Handler.SocketState;
import org.apache.tomcat.util.net.SocketWrapperBase;

/**
 * Base class for HTTP upgrade processors.
 */
public abstract class UpgradeProcessorBase extends AbstractProcessorLight implements WebConnection {

    /**
     * Timeout value that disables timeout checking.
     */
    protected static final int INFINITE_TIMEOUT = -1;

    /**
     * The upgrade token containing handler and context information.
     */
    private final UpgradeToken upgradeToken;

    /**
     * Constructs a new UpgradeProcessorBase.
     *
     * @param upgradeToken the upgrade token
     */
    public UpgradeProcessorBase(UpgradeToken upgradeToken) {
        this.upgradeToken = upgradeToken;
    }


    // ------------------------------------------- Implemented Processor methods

    /**
     * Called when the input or output stream of the upgraded connection has been closed by the application. The default
     * implementation does nothing.
     */
    void streamClosed() {
        // NO-OP
    }


    @Override
    public final boolean isUpgrade() {
        return true;
    }


    @Override
    public UpgradeToken getUpgradeToken() {
        return upgradeToken;
    }


    /**
     * {@inheritDoc}
     * <p>
     * Upgrade processors are not recycled and re-used. This method is only used to trigger any necessary clean-up once
     * the upgrade processor is no longer required.
     */
    @Override
    public void recycle() {
        // NO-OP. Sub-classes override this to release resources when the
        // processor is released by the container.
    }


    // ---------------------------- Processor methods that are NO-OP for upgrade

    @Override
    public final SocketState service(SocketWrapperBase<?> socketWrapper) throws IOException {
        return null;
    }


    @Override
    public final SocketState asyncPostProcess() {
        return null;
    }


    @Override
    public final boolean isAsync() {
        return false;
    }


    @Override
    public final Request getRequest() {
        return null;
    }


    @Override
    public ByteBuffer getLeftoverInput() {
        return null;
    }


    @Override
    public boolean checkAsyncTimeoutGeneration() {
        return false;
    }


    // ----------------- Processor methods that are NO-OP by default for upgrade

    @Override
    public void timeoutAsync(long now) {
        // NO-OP
    }
}
