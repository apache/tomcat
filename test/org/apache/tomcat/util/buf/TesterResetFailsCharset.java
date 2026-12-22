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
package org.apache.tomcat.util.buf;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CoderResult;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.junit.Assert;

import org.apache.tomcat.unittest.TesterLogValidationFilter;

/**
 * A character set for testing a converter with a decoder or an encoder that fails when it is reset. The decoder decodes
 * each byte below 0x80 as that char and holds back other bytes until more input arrives. The encoder encodes each char
 * as its low byte and holds back a high surrogate until more input arrives.
 */
public class TesterResetFailsCharset extends Charset {

    private static final String NAME = "x-test-reset-fails";


    public TesterResetFailsCharset() {
        super(NAME, null);
    }


    /**
     * Runs an action that resets a decoder or an encoder of this character set and checks that the failure is logged
     * once.
     *
     * @param loggingClass The class that is expected to log the failure
     * @param reset        The action that triggers the reset
     */
    public static void assertResetFailureLogged(Class<?> loggingClass, Runnable reset) {
        // Hold a reference so the filter is not lost when the logger is garbage collected
        String loggerName = loggingClass.getName();
        Logger logger = Logger.getLogger(loggerName);
        try {
            // The log message is localized so only look for the name of the character set in it
            TesterLogValidationFilter filter =
                    TesterLogValidationFilter.add(Level.WARNING, NAME, "IllegalStateException", loggerName);
            reset.run();
            Assert.assertEquals(1, filter.getMessageCount());
        } finally {
            logger.setFilter(null);
        }
    }


    @Override
    public boolean contains(Charset cs) {
        return false;
    }


    @Override
    public CharsetDecoder newDecoder() {
        return new CharsetDecoder(this, 1, 1) {

            @Override
            protected CoderResult decodeLoop(ByteBuffer in, CharBuffer out) {
                while (in.hasRemaining()) {
                    if (in.get(in.position()) < 0) {
                        return CoderResult.UNDERFLOW;
                    }
                    if (!out.hasRemaining()) {
                        return CoderResult.OVERFLOW;
                    }
                    out.put((char) in.get());
                }
                return CoderResult.UNDERFLOW;
            }

            @Override
            protected void implReset() {
                throw new IllegalStateException();
            }
        };
    }


    @Override
    public CharsetEncoder newEncoder() {
        return new CharsetEncoder(this, 1, 1) {

            @Override
            protected CoderResult encodeLoop(CharBuffer in, ByteBuffer out) {
                while (in.hasRemaining()) {
                    if (Character.isHighSurrogate(in.get(in.position())) && in.remaining() == 1) {
                        return CoderResult.UNDERFLOW;
                    }
                    if (!out.hasRemaining()) {
                        return CoderResult.OVERFLOW;
                    }
                    out.put((byte) in.get());
                }
                return CoderResult.UNDERFLOW;
            }

            @Override
            protected void implReset() {
                throw new IllegalStateException();
            }
        };
    }
}
