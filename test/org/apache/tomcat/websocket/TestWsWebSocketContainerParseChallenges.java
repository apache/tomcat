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
package org.apache.tomcat.websocket;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameter;

/**
 * Tests the splitting of WWW-Authenticate and Proxy-Authenticate field values into challenges, RFC 9110 section
 * 11.6.1.
 */
@RunWith(Parameterized.class)
public class TestWsWebSocketContainerParseChallenges {

    @Parameterized.Parameters(name = "{index}: {0}")
    public static Collection<Object[]> parameters() {
        List<Object[]> parameterSets = new ArrayList<>();

        add(parameterSets, null);
        add(parameterSets, Collections.emptyList());
        add(parameterSets, Arrays.asList(""));
        add(parameterSets, Arrays.asList((String) null));
        add(parameterSets, Arrays.asList(" , ,"));

        add(parameterSets, Arrays.asList("Basic realm=\"x\""), "Basic realm=\"x\"");
        // One challenge for each field
        add(parameterSets, Arrays.asList("Basic", "Digest realm=\"a\""), "Basic", "Digest realm=\"a\"");
        // Empty fields are ignored wherever they appear
        add(parameterSets, Arrays.asList("", "Basic realm=\"x\"", null, ""), "Basic realm=\"x\"");

        // More than one challenge in a field
        add(parameterSets, Arrays.asList("Negotiate, Basic realm=\"x\""), "Negotiate", "Basic realm=\"x\"");
        add(parameterSets, Arrays.asList("Basic realm=\"x\", Negotiate"), "Basic realm=\"x\"", "Negotiate");
        add(parameterSets, Arrays.asList("Digest realm=\"a\", nonce=\"n\", qop=\"auth\", Basic realm=\"x\""),
                "Digest realm=\"a\", nonce=\"n\", qop=\"auth\"", "Basic realm=\"x\"");
        // A token68 rather than parameters
        add(parameterSets, Arrays.asList("Negotiate YII=, Basic realm=\"x\""), "Negotiate YII=", "Basic realm=\"x\"");

        // White space is allowed around "=" so a name followed by white space is not always a scheme
        add(parameterSets, Arrays.asList("Digest realm = \"a\" , nonce = n, Basic"), "Digest realm = \"a\", nonce = n",
                "Basic");
        // Empty list elements are ignored
        add(parameterSets, Arrays.asList(", Digest realm=\"a\",, nonce=n, ,Basic,"), "Digest realm=\"a\", nonce=n",
                "Basic");

        // A comma in a quoted string does not end the parameter, even if a challenge appears to follow
        add(parameterSets, Arrays.asList("Digest realm=\"a, Basic b\", nonce=n"), "Digest realm=\"a, Basic b\", nonce=n");
        // An escaped quote does not end the quoted string
        add(parameterSets, Arrays.asList("Digest realm=\"a\\\", Basic b\", nonce=n"),
                "Digest realm=\"a\\\", Basic b\", nonce=n");

        // A parameter that does not follow a scheme is not part of any challenge
        add(parameterSets, Arrays.asList("realm=\"orphan\", Basic realm=\"x\""), "Basic realm=\"x\"");

        return parameterSets;
    }


    private static void add(List<Object[]> parameterSets, List<String> fieldValues, String... challenges) {
        parameterSets.add(new Object[] { fieldValues, Arrays.asList(challenges) });
    }


    @Parameter(0)
    public List<String> fieldValues;

    @Parameter(1)
    public List<String> challenges;


    @Test
    public void testParseChallenges() {
        Assert.assertEquals(challenges, WsWebSocketContainer.parseChallenges(fieldValues));
    }
}
