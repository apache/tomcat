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
package org.apache.coyote.http11.filters;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.zip.GZIPOutputStream;

import org.apache.coyote.Response;
import org.apache.coyote.http11.HttpOutputBuffer;
import org.apache.coyote.http11.OutputFilter;
import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;
import org.apache.tomcat.util.res.StringManager;

/**
 * Gzip output filter that compresses response data using the GZIP algorithm.
 */
public class GzipOutputFilter implements OutputFilter {

    /**
     * Logger for this filter.
     */
    protected static final Log log = LogFactory.getLog(GzipOutputFilter.class);
    private static final StringManager sm = StringManager.getManager(GzipOutputFilter.class);

    /**
     * Constructs a new GzipOutputFilter.
     */
    public GzipOutputFilter() {
    }


    // ----------------------------------------------------- Instance Variables

    /**
     * Next buffer in the pipeline.
     */
    protected HttpOutputBuffer buffer;


    /**
     * Compression output stream.
     */
    protected GZIPOutputStream compressionStream = null;


    /**
     * Fake internal output stream.
     */
    protected final OutputStream fakeOutputStream = new FakeOutputStream();


    /**
     * Has the compressed output been finished? Once {@link #end()} has been called, the compression stream must not be
     * finished again: if writing the compressed data failed (e.g. the client reset the HTTP/2 stream), the JDK has
     * already ended the Deflater and a second finish() would throw a NullPointerException.
     */
    private boolean finished = false;


    // --------------------------------------------------- OutputBuffer Methods

    @Override
    public int doWrite(ByteBuffer chunk) throws IOException {
        if (compressionStream == null) {
            compressionStream = new GZIPOutputStream(fakeOutputStream, true);
        }
        int len = chunk.remaining();
        if (chunk.hasArray()) {
            compressionStream.write(chunk.array(), chunk.arrayOffset() + chunk.position(), len);
            chunk.position(chunk.position() + len);
        } else {
            byte[] bytes = new byte[len];
            chunk.get(bytes);
            compressionStream.write(bytes, 0, len);
        }
        return len;
    }


    @Override
    public long getBytesWritten() {
        return buffer.getBytesWritten();
    }


    // --------------------------------------------------- OutputFilter Methods

    /**
     * {@inheritDoc} Added to allow flushing to happen for the gzip'ed outputstream.
     */
    @Override
    public void flush() throws IOException {
        if (compressionStream != null) {
            try {
                if (log.isTraceEnabled()) {
                    log.trace("Flushing the compression stream!");
                }
                compressionStream.flush();
            } catch (IOException ioe) {
                if (log.isDebugEnabled()) {
                    log.debug(sm.getString("gzipOutputFilter.flushFail"), ioe);
                }
            }
        }
        buffer.flush();
    }


    @Override
    public void setResponse(Response response) {
        // NOOP: No need for parameters from response in this filter
    }


    @Override
    public void setBuffer(HttpOutputBuffer buffer) {
        this.buffer = buffer;
    }


    @Override
    public void end() throws IOException {
        if (!finished) {
            finished = true;
            if (compressionStream == null) {
                compressionStream = new GZIPOutputStream(fakeOutputStream, true);
            }
            compressionStream.finish();
            compressionStream.close();
        }
        buffer.end();
    }


    @Override
    public void recycle() {
        // Set compression stream to null
        compressionStream = null;
        finished = false;
    }


    // ------------------------------------------- FakeOutputStream Inner Class


    /**
     * Internal output stream that writes data to the underlying buffer.
     */
    protected class FakeOutputStream extends OutputStream {
        /**
         * Single-byte buffer used for writing individual bytes.
         */
        protected final ByteBuffer outputChunk = ByteBuffer.allocate(1);

        /**
         * Constructs a new FakeOutputStream.
         */
        public FakeOutputStream() {
        }

        @Override
        public void write(int b) throws IOException {
            // Shouldn't get used for good performance, but is needed for
            // compatibility with Sun JDK 1.4.0
            outputChunk.clear();
            outputChunk.put((byte) (b & 0xff));
            outputChunk.flip();
            buffer.doWrite(outputChunk);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            buffer.doWrite(ByteBuffer.wrap(b, off, len));
        }

        @Override
        public void flush() throws IOException {
            // NOOP
        }

        @Override
        public void close() throws IOException {
            // NOOP
        }
    }


}
