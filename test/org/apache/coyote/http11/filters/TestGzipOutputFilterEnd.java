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
package org.apache.coyote.http11.filters;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Random;

import org.junit.Assert;
import org.junit.Test;

import org.apache.coyote.http11.HttpOutputBuffer;

/**
 * If the underlying buffer fails while the compressed data is being finished (e.g. because the client has reset the
 * HTTP/2 stream) {@link GzipOutputFilter#end()} throws an IOException and the JDK ends the Deflater. HTTP/2 then
 * calls end() a second time when the stream processor closes the response. That second call must report an
 * IOException, not a NullPointerException ("Deflater has been closed"), else the HTTP/2 connection is closed with
 * INTERNAL_ERROR rather than just the one stream.
 */
public class TestGzipOutputFilterEnd {

    @Test
    public void testEndTwiceAfterWriteFailure() throws Exception {
        FailingOutputBuffer next = new FailingOutputBuffer();
        GzipOutputFilter gf = new GzipOutputFilter();
        gf.setBuffer(next);

        // Data that does not compress (e.g. an image) so the Deflater still has output pending when end() is called
        gf.doWrite(ByteBuffer.wrap(randomBytes()));

        // The client resets the stream
        next.fail = true;

        try {
            gf.end();
            Assert.fail("First end() should fail");
        } catch (IOException expected) {
            // Expected
        }

        try {
            gf.end();
        } catch (IOException expected) {
            // Expected - the stream has been reset
        }
        // A RuntimeException (NullPointerException: Deflater has been closed) fails the test
    }


    @Test
    public void testRecycleAfterFailure() throws Exception {
        FailingOutputBuffer next = new FailingOutputBuffer();
        GzipOutputFilter gf = new GzipOutputFilter();
        gf.setBuffer(next);

        gf.doWrite(ByteBuffer.wrap(randomBytes()));
        next.fail = true;
        try {
            gf.end();
        } catch (IOException expected) {
            // Expected
        }
        gf.recycle();

        // A recycled filter compresses a new response as normal
        next.fail = false;
        next.ended = false;
        gf.doWrite(ByteBuffer.wrap(randomBytes()));
        gf.end();
        Assert.assertTrue(next.ended);
    }


    private static byte[] randomBytes() {
        byte[] data = new byte[64 * 1024];
        new Random(42).nextBytes(data);
        return data;
    }


    private static class FailingOutputBuffer implements HttpOutputBuffer {

        private volatile boolean fail = false;
        private boolean ended = false;
        private long bytesWritten = 0;

        @Override
        public int doWrite(ByteBuffer chunk) throws IOException {
            if (fail) {
                throw new IOException("Stream reset");
            }
            int len = chunk.remaining();
            chunk.position(chunk.limit());
            bytesWritten += len;
            return len;
        }

        @Override
        public long getBytesWritten() {
            return bytesWritten;
        }

        @Override
        public void end() throws IOException {
            if (fail) {
                throw new IOException("Stream reset");
            }
            ended = true;
        }

        @Override
        public void flush() throws IOException {
            if (fail) {
                throw new IOException("Stream reset");
            }
        }
    }
}
