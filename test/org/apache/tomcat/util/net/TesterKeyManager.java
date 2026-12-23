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
package org.apache.tomcat.util.net;

import java.net.Socket;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.net.ssl.X509KeyManager;

import org.junit.Assert;

/**
 * A key manager that answers from what a test gave it and that records what it was asked. For each type of key that it
 * was created with, it chooses the alias "alias-" followed by that type of key. It has no private key.
 */
public final class TesterKeyManager implements X509KeyManager {

    private final Map<String,String> aliases = new HashMap<>();
    private final Map<String,X509Certificate[]> chains = new HashMap<>();
    private final List<String> requestedKeyTypes = new ArrayList<>();
    private final List<String> requestedAliases = new ArrayList<>();


    public TesterKeyManager(String... keyTypes) {
        for (String keyType : keyTypes) {
            aliases.put(keyType, "alias-" + keyType);
        }
    }


    public void setCertificateChain(String alias, X509Certificate[] chain) {
        chains.put(alias, chain);
    }


    /**
     * @return The types of key for which a server alias was requested, in the order of the requests
     */
    public List<String> getRequestedKeyTypes() {
        return requestedKeyTypes;
    }


    /**
     * @return The aliases for which a certificate chain was requested, in the order of the requests
     */
    public List<String> getRequestedAliases() {
        return requestedAliases;
    }


    @Override
    public String chooseServerAlias(String keyType, Principal[] issuers, Socket socket) {
        Assert.assertNull(issuers);
        Assert.assertNull(socket);
        requestedKeyTypes.add(keyType);
        return aliases.get(keyType);
    }


    @Override
    public X509Certificate[] getCertificateChain(String alias) {
        requestedAliases.add(alias);
        return chains.get(alias);
    }


    @Override
    public String[] getServerAliases(String keyType, Principal[] issuers) {
        throw new UnsupportedOperationException();
    }


    @Override
    public String chooseClientAlias(String[] keyType, Principal[] issuers, Socket socket) {
        throw new UnsupportedOperationException();
    }


    @Override
    public String[] getClientAliases(String keyType, Principal[] issuers) {
        throw new UnsupportedOperationException();
    }


    @Override
    public PrivateKey getPrivateKey(String alias) {
        throw new UnsupportedOperationException();
    }
}
