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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.Assert;

/**
 * Compares the lines that describe what the application saw with the expected lines.
 */
final class ConsistencyAssert {

    private ConsistencyAssert() {
    }


    /**
     * Each change is added to the defaults or, when the part before the first {@code =} matches, replaces the default.
     * The order of the lines is not significant.
     */
    static void assertLines(List<String> actual, List<String> defaults, String... changes) {
        Map<String,String> expected = new TreeMap<>();
        for (String line : defaults) {
            expected.put(key(line), line);
        }
        for (String change : changes) {
            expected.put(key(change), change);
        }
        List<String> expectedLines = new ArrayList<>(expected.values());
        Collections.sort(expectedLines);
        List<String> actualLines = new ArrayList<>(actual);
        Collections.sort(actualLines);
        Assert.assertEquals(escape(String.join("\n", expectedLines)), escape(String.join("\n", actualLines)));
    }


    private static String key(String line) {
        int equals = line.indexOf('=');
        return equals == -1 ? line : line.substring(0, equals);
    }


    private static String escape(String s) {
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) {
            if (c > 0x7E || c < 0x20 && c != '\n') {
                sb.append(String.format("\\u%04x", Integer.valueOf(c)));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
