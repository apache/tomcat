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
    protected volatile GZIPOutputStream compressionStream = null;


    /**
     * Set once the response has been abandoned. See {@link #abandon()}.
     * <p>
     * How a filter is cleaned up depends on the protocol:
     * <ul>
     * <li>HTTP/1.1 creates one filter per processor and reuses it for each response that processor handles. It calls
     * {@link #recycle()} between responses, which releases the compressor and leaves the filter ready for the next
     * response.</li>
     * <li>HTTP/2 creates a new filter for each stream that uses compression and never reuses it. When the stream is
     * cleaned up it calls {@link #abandon()}, which releases the compressor and permanently disables the filter. That
     * is necessary because the stream may be cleaned up while an application thread is still writing to the response
     * and a compressor created by that write would otherwise never be released.</li>
     * </ul>
     */
    private volatile boolean abandoned = false;


    /**
     * Fake internal output stream.
     */
    protected final OutputStream fakeOutputStream = new FakeOutputStream();


    // --------------------------------------------------- OutputBuffer Methods

    @Override
    public int doWrite(ByteBuffer chunk) throws IOException {
        GZIPOutputStream compressionStream = getCompressionStream();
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


    /*
     * The filter may be recycled or abandoned by another thread while it is in use. Each operation therefore reads
     * the field once and then uses that reference throughout, so that it never sees the field change part way through.
     * Using a compression stream that has been released triggers an IOException.
     */
    private GZIPOutputStream getCompressionStream() throws IOException {
        if (abandoned) {
            throw new IOException(sm.getString("gzipOutputFilter.released"));
        }
        GZIPOutputStream compressionStream = this.compressionStream;
        if (compressionStream == null) {
            compressionStream = new ReleasableGZIPOutputStream(fakeOutputStream);
            this.compressionStream = compressionStream;
            /*
             * The filter may have been abandoned while the compression stream was being created. Either abandon()
             * saw the new compression stream and released it or this thread sees that the filter has been abandoned
             * and releases it here. Releasing it more than once is harmless.
             */
            if (abandoned) {
                recycle();
                ((ReleasableGZIPOutputStream) compressionStream).release();
                throw new IOException(sm.getString("gzipOutputFilter.released"));
            }
        }
        return compressionStream;
    }


    /**
     * Abandon the response. The compressor is released without writing anything further to the response and the filter
     * cannot be used again. Any further attempt to write to or end the response via this filter triggers an
     * IOException. This is for use when the filter is not going to be reused, as {@link #recycle()} leaves the filter
     * ready for the next response.
     */
    public void abandon() {
        abandoned = true;
        recycle();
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
        // Read the field once. See getCompressionStream().
        GZIPOutputStream compressionStream = this.compressionStream;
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
        GZIPOutputStream compressionStream = getCompressionStream();
        compressionStream.finish();
        compressionStream.close();
        buffer.end();
    }


    @Override
    public void recycle() {
        /*
         * If the response was abandoned, end() will not have been called, or will not have completed, so the
         * compressor will not have been released. Release it here without writing anything further to the response
         * rather than waiting for it to be garbage collected.
         */
        GZIPOutputStream compressionStream = this.compressionStream;
        this.compressionStream = null;
        if (compressionStream instanceof ReleasableGZIPOutputStream) {
            ((ReleasableGZIPOutputStream) compressionStream).release();
        }
    }


    // -------------------------------- ReleasableGZIPOutputStream Inner Class


    /*
     * Allows the compressor to be released without writing the remaining compressed data and the GZIP trailer.
     *
     * An abandoned response may be released while another thread is still using it, for example an application thread
     * that is still writing when the stream is closed. Using a released compressor fails with an unchecked exception.
     * Report that as an IOException, which is what the caller expects when writing to a response that has been closed.
     */
    private static class ReleasableGZIPOutputStream extends GZIPOutputStream {

        private volatile boolean released = false;

        ReleasableGZIPOutputStream(OutputStream out) throws IOException {
            super(out, true);
        }

        @Override
        public synchronized void write(byte[] buf, int off, int len) throws IOException {
            checkReleased();
            try {
                super.write(buf, off, len);
            } catch (RuntimeException e) {
                throw convertIfReleased(e);
            }
        }

        @Override
        public void flush() throws IOException {
            checkReleased();
            try {
                super.flush();
            } catch (RuntimeException e) {
                throw convertIfReleased(e);
            }
        }

        @Override
        public void finish() throws IOException {
            checkReleased();
            try {
                super.finish();
            } catch (RuntimeException e) {
                throw convertIfReleased(e);
            }
        }

        void release() {
            released = true;
            // NO-OP if the compressor has already been released
            def.end();
        }

        private void checkReleased() throws IOException {
            if (released) {
                throw new IOException(sm.getString("gzipOutputFilter.released"));
            }
        }

        private RuntimeException convertIfReleased(RuntimeException e) throws IOException {
            if (released) {
                throw new IOException(sm.getString("gzipOutputFilter.released"), e);
            }
            return e;
        }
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
