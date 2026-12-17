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
package org.apache.catalina.ssi;

import java.io.IOException;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;

import org.junit.Assert;
import org.junit.Test;

public class TestSSIExecParseCommand {

    private static String[] parse(String value, String... variables) {
        SSIExternalResolver r = new TesterSSIExternalResolver();
        for (int i = 0; i < variables.length; i += 2) {
            r.setVariableValue(variables[i], variables[i + 1]);
        }
        SSIMediator mediator = new SSIMediator(r, 0);
        return SSIExec.parseCommand(mediator, value);
    }


    @Test
    public void testSimple() {
        Assert.assertArrayEquals(new String[] { "prog", "a", "b" }, parse("prog a b"));
    }


    @Test
    public void testQuotedArguments() {
        Assert.assertArrayEquals(new String[] { "prog", "a b", "c d" }, parse("prog 'a b' \"c d\""));
    }


    @Test
    public void testVariable() {
        Assert.assertArrayEquals(new String[] { "prog", "x" }, parse("prog ${V}", "V", "x"));
    }


    @Test
    public void testVariableWithWhitespace() {
        Assert.assertArrayEquals(new String[] { "prog", "a --output /tmp/x" },
                parse("prog ${V}", "V", "a --output /tmp/x"));
    }


    @Test
    public void testVariableWithQuoteInQuotes() {
        Assert.assertArrayEquals(new String[] { "prog", "x' --output /tmp/x '" },
                parse("prog '${V}'", "V", "x' --output /tmp/x '"));
    }


    @Test
    public void testVariableWithDoubleQuoteInQuotes() {
        Assert.assertArrayEquals(new String[] { "prog", "x\" --output /tmp/x \"" },
                parse("prog \"${V}\"", "V", "x\" --output /tmp/x \""));
    }


    @Test
    public void testVariableWithinArgument() {
        Assert.assertArrayEquals(new String[] { "prog", "--name=a b" },
                parse("prog --name=${V}", "V", "a b"));
    }


    @Test
    public void testEmptyVariableDropped() {
        Assert.assertArrayEquals(new String[] { "prog", "file" }, parse("prog ${V} file"));
    }


    @Test
    public void testEmpty() {
        Assert.assertEquals(0, parse("  ").length);
    }


    /**
     * Minimal implementation that provides the bare essentials required for the unit tests.
     */
    private static class TesterSSIExternalResolver implements SSIExternalResolver {

        private final Map<String,String> variables = new HashMap<>();

        @Override
        public void addVariableNames(Collection<String> variableNames) {
            // NO-OP
        }

        @Override
        public String getVariableValue(String name) {
            return variables.get(name);
        }

        @Override
        public void setVariableValue(String name, String value) {
            variables.put(name, value);
        }

        @Override
        public Date getCurrentDate() {
            return null;
        }

        @Override
        public long getFileSize(String path, boolean virtual) throws IOException {
            return 0;
        }

        @Override
        public long getFileLastModified(String path, boolean virtual) throws IOException {
            return 0;
        }

        @Override
        public String getFileText(String path, boolean virtual) throws IOException {
            return null;
        }

        @Override
        public void log(String message, Throwable throwable) {
            // NO-OP
        }
    }
}
