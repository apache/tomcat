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

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;
import org.apache.tomcat.util.ExceptionUtils;
import org.apache.tomcat.util.res.StringManager;

/**
 * NIO based character decoder.
 */
public class B2CConverter {

    private static final Log log = LogFactory.getLog(B2CConverter.class);
    private static final StringManager sm = StringManager.getManager(B2CConverter.class);

    private static final CharsetCache charsetCache = new CharsetCache();


    // Protected so unit tests can use it
    /** Maximum size for leftover bytes used for incomplete characters during decoding. */
    protected static final int LEFTOVER_SIZE = 9;

    /**
     * Obtain the Charset for the given encoding
     *
     * @param enc The name of the encoding for the required charset
     *
     * @return The Charset corresponding to the requested encoding
     *
     * @throws UnsupportedEncodingException If the requested Charset is not available
     */
    public static Charset getCharset(String enc) throws UnsupportedEncodingException {

        // Encoding names should all be ASCII
        String lowerCaseEnc = enc.toLowerCase(Locale.ENGLISH);

        Charset charset = charsetCache.getCharset(lowerCaseEnc);

        if (charset == null) {
            // Pre-population of the cache means this must be invalid
            throw new UnsupportedEncodingException(sm.getString("b2cConverter.unknownEncoding", lowerCaseEnc));
        }
        return charset;
    }


    private final CharsetDecoder decoder;
    private ByteBuffer bb = null;
    private CharBuffer cb = null;

    /**
     * Leftover buffer used for incomplete characters.
     */
    private final ByteBuffer leftovers;

    /**
     * Constructs a B2CConverter for the given charset, reporting errors on malformed input.
     *
     * @param charset the charset to use for decoding
     */
    public B2CConverter(Charset charset) {
        this(charset, false);
    }

    /**
     * Constructs a B2CConverter for the given charset.
     *
     * @param charset the charset to use for decoding
     * @param replaceOnError if {@code true}, replace malformed/unmappable input; otherwise report errors
     */
    public B2CConverter(Charset charset, boolean replaceOnError) {
        byte[] left = new byte[LEFTOVER_SIZE];
        leftovers = ByteBuffer.wrap(left);
        CodingErrorAction action;
        if (replaceOnError) {
            action = CodingErrorAction.REPLACE;
        } else {
            action = CodingErrorAction.REPORT;
        }
        // Special case. Use the Apache Harmony based UTF-8 decoder because it
        // - a) rejects invalid sequences that the JVM decoder does not
        // - b) fails faster for some invalid sequences
        if (charset.equals(StandardCharsets.UTF_8)) {
            decoder = new Utf8Decoder();
        } else {
            decoder = charset.newDecoder();
        }
        decoder.onMalformedInput(action);
        decoder.onUnmappableCharacter(action);
    }

    /**
     * Reset the decoder state and release the references to the buffers used for the previous conversion.
     */
    public void recycle() {
        reset();
        // Recycled converters may be pooled. Don't retain what may be very large arrays.
        bb = null;
        cb = null;
    }

    /**
     * Reset the decoder state but retain the references to the buffers used for the previous conversion. This avoids
     * creating new wrappers if the next conversion uses the same buffers.
     */
    public void reset() {
        try {
            decoder.reset();
        } catch (Throwable t) {
            ExceptionUtils.handleThrowable(t);
            log.warn(sm.getString("b2cConverter.decoderResetFail", decoder.charset()), t);
        }
        leftovers.position(0);
    }

    /**
     * Convert the given bytes to characters.
     *
     * @param bc         byte input
     * @param cc         char output
     * @param endOfInput Is this all of the available data
     *
     * @throws IOException If the conversion can not be completed
     */
    public void convert(ByteChunk bc, CharChunk cc, boolean endOfInput) throws IOException {
        if ((bb == null) || (bb.array() != bc.getBuffer())) {
            // Create a new byte buffer if anything changed
            bb = ByteBuffer.wrap(bc.getBuffer(), bc.getStart(), bc.getLength());
        } else {
            // Initialize the byte buffer
            bb.limit(bc.getEnd());
            bb.position(bc.getStart());
        }
        if ((cb == null) || (cb.array() != cc.getBuffer())) {
            // Create a new char buffer if anything changed
            cb = CharBuffer.wrap(cc.getBuffer(), cc.getEnd(), cc.getBuffer().length - cc.getEnd());
        } else {
            // Initialize the char buffer
            cb.limit(cc.getBuffer().length);
            cb.position(cc.getEnd());
        }
        CoderResult result;
        // Parse leftover if any are present
        if (leftovers.position() > 0) {
            do {
                // Previous call may have triggered overflow in cb so try conversion first
                leftovers.flip();
                result = decoder.decode(leftovers, cb, false);
                if (result.isOverflow()) {
                    leftovers.position(leftovers.limit());
                    leftovers.limit(leftovers.array().length);
                    return;
                } else if (result.isError()) {
                    result.throwException();
                } else if (leftovers.remaining() == 0) {
                    // leftovers have been converted
                    leftovers.clear();
                    bb.position(bc.getStart());
                    break;
                } else {
                    // leftovers is incomplete
                    leftovers.position(leftovers.limit());
                    leftovers.limit(leftovers.array().length);
                }
                // Try
                int b = bc.subtract();
                if (b < 0) {
                    if (endOfInput) {
                        throw new MalformedInputException(leftovers.position());
                    }
                    // Underflow - need more bytes to complete the leftover character
                    return;
                }
                leftovers.put((byte) b);
            } while (true);
        }
        // Do the decoding and get the results into the byte chunk and the char
        // chunk
        result = decoder.decode(bb, cb, endOfInput);
        if (result.isError()) {
            result.throwException();
        }
        // Propagate current positions to the byte chunk and char chunk. After
        // an overflow, if this continues the char buffer will get resized
        bc.setStart(bb.position());
        cc.setEnd(cb.position());
        if (result.isUnderflow() && bc.getLength() > 0) {
            // Put leftovers in the leftovers byte buffer
            leftovers.limit(leftovers.array().length);
            leftovers.position(bc.getLength());
            bc.subtract(leftovers.array(), 0, bc.getLength());
        }
    }

    /**
     * Convert the given bytes to characters.
     *
     * @param bc         byte input
     * @param cc         char output
     * @param ic         byte input channel
     * @param endOfInput Is this all of the available data
     *
     * @throws IOException If the conversion can not be completed
     */
    public void convert(ByteBuffer bc, CharBuffer cc, ByteChunk.ByteInputChannel ic, boolean endOfInput)
            throws IOException {
        if ((bb == null) || (bb.array() != bc.array())) {
            // Create a new byte buffer if anything changed
            bb = ByteBuffer.wrap(bc.array(), bc.arrayOffset() + bc.position(), bc.remaining());
        } else {
            // Initialize the byte buffer
            bb.limit(bc.arrayOffset() + bc.limit());
            bb.position(bc.arrayOffset() + bc.position());
        }
        if ((cb == null) || (cb.array() != cc.array())) {
            // Create a new char buffer if anything changed
            cb = CharBuffer.wrap(cc.array(), cc.arrayOffset() + cc.limit(), cc.capacity() - cc.limit());
        } else {
            // Initialize the char buffer
            cb.limit(cc.arrayOffset() + cc.capacity());
            cb.position(cc.arrayOffset() + cc.limit());
        }
        CoderResult result;
        // Parse leftover if any are present
        if (leftovers.position() > 0) {
            do {
                // Previous call may have triggered overflow in cb so try conversion first
                leftovers.flip();
                result = decoder.decode(leftovers, cb, false);
                if (result.isOverflow()) {
                    leftovers.position(leftovers.limit());
                    leftovers.limit(leftovers.array().length);
                    return;
                } else if (result.isError()) {
                    result.throwException();
                } else if (leftovers.remaining() == 0) {
                    // leftovers have been converted
                    leftovers.clear();
                    bb.limit(bc.arrayOffset() + bc.limit());
                    bb.position(bc.arrayOffset() + bc.position());
                    break;
                } else {
                    // leftovers is incomplete
                    leftovers.position(leftovers.limit());
                    leftovers.limit(leftovers.array().length);
                }
                // Try
                if (bc.remaining() == 0) {
                    int n = ic.realReadBytes();
                    if (ic.getByteBuffer() != bc) {
                        // realReadBytes changed the ByteBuffer used by the caller
                        bc = ic.getByteBuffer();
                        bb = ByteBuffer.wrap(bc.array(), bc.arrayOffset() + bc.position(), bc.remaining());
                    }
                    if (n <= 0) {
                        if (n < 0 && endOfInput) {
                            throw new MalformedInputException(leftovers.position());
                        }
                        // Underflow - need more bytes to complete the leftover character
                        return;
                    }
                }
                leftovers.put(bc.get());
            } while (true);
        }
        // Do the decoding and get the results into the byte chunk and the char
        // chunk
        int bbStart = bb.position();
        result = decoder.decode(bb, cb, endOfInput);
        if (result.isError()) {
            result.throwException();
        }
        // Propagate current positions to the byte chunk and char chunk
        bc.position(bb.position() - bc.arrayOffset());
        cc.limit(cb.position() - cc.arrayOffset());
        if (result.isOverflow()) {
            if (bb.position() == bbStart && isIncompleteUtf8Character(bb)) {
                // Put leftovers in the leftovers byte buffer
                leftovers.limit(leftovers.array().length);
                leftovers.position(bc.remaining());
                bc.get(leftovers.array(), 0, bc.remaining());
            }
        } else if (bc.remaining() > 0) {
            // Underflow. Put leftovers in the leftovers byte buffer
            leftovers.limit(leftovers.array().length);
            leftovers.position(bc.remaining());
            bc.get(leftovers.array(), 0, bc.remaining());
        }
    }


    /*
     * If there is no space for any output, Utf8Decoder returns overflow for an incomplete character whereas the JRE
     * provided decoders return underflow. The bytes of a complete character must not be treated as leftovers else the
     * caller is unable to determine that more space is required.
     */
    private boolean isIncompleteUtf8Character(ByteBuffer input) {
        if (!(decoder instanceof Utf8Decoder) || input.remaining() > 3) {
            return false;
        }
        ByteBuffer copy = input.duplicate();
        // Space for a surrogate pair so an overflow is not possible
        CoderResult result = decoder.decode(copy, CharBuffer.allocate(2), false);
        return result.isUnderflow() && copy.position() == input.position();
    }


    /**
     * Returns the charset used by this converter.
     *
     * @return the charset
     */
    public Charset getCharset() {
        return decoder.charset();
    }
}
