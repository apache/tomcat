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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Random;
import java.util.zip.GZIPOutputStream;

import org.junit.Assert;
import org.junit.Test;

import org.apache.coyote.Response;
import org.apache.coyote.http11.HttpOutputBuffer;

/**
 * Test case to demonstrate the interaction between gzip and flushing in the
 * output filter.
 */
public class TestGzipOutputFilter {

    /*
     * Test the interaction between gzip and flushing. The idea is to: 1. create
     * an internal output buffer, response, and attach an active gzipoutputfilter
     * to the output buffer 2. set the output stream of the internal buffer to
     * be a ByteArrayOutputStream so we can inspect the output bytes 3. write a
     * chunk out using the gzipoutputfilter and invoke a flush on the
     * InternalOutputBuffer 4. read from the ByteArrayOutputStream to find out
     * what's being written out (flushed) 5. find out what's expected by writing
     * to GZIPOutputStream and close it (to force flushing) 6. Compare the size
     * of the two arrays, they should be close (instead of one being much
     * shorter than the other one)
     *
     * @throws Exception
     */
    @Test
    public void testFlushingWithGzip() throws Exception {
        // set up response, InternalOutputBuffer, and ByteArrayOutputStream
        Response res = new Response();
        TesterOutputBuffer tob = new TesterOutputBuffer(res, 8 * 1024);
        res.setOutputBuffer(tob);

        // set up GzipOutputFilter to attach to the TesterOutputBuffer
        GzipOutputFilter gf = new GzipOutputFilter();
        tob.addFilter(gf);
        tob.addActiveFilter(gf);

        // write a chunk out
        byte[] d = "Hello there tomcat developers, there is a bug in JDK".getBytes();
        tob.doWrite(ByteBuffer.wrap(d));

        // flush the InternalOutputBuffer
        tob.flush();

        // read from the ByteArrayOutputStream to find out what's being written
        // out (flushed)
        byte[] dataFound = tob.toByteArray();

        // find out what's expected by writing to GZIPOutputStream and close it
        // (to force flushing)
        ByteArrayOutputStream gbos = new ByteArrayOutputStream(1024);
        GZIPOutputStream gos = new GZIPOutputStream(gbos);
        gos.write(d);
        gos.close();

        // read the expected data
        byte[] dataExpected = gbos.toByteArray();

        // most of the data should have been flushed out
        Assert.assertTrue(dataFound.length >= (dataExpected.length - 20));
    }


    /*
     * If a response is abandoned, the filter is recycled without end() being called. The compressor must be released
     * rather than left for garbage collection and nothing more may be written to the response.
     */
    @Test
    public void testRecycleReleasesCompressor() throws Exception {
        Response res = new Response();
        TesterOutputBuffer tob = new TesterOutputBuffer(res, 8 * 1024);
        res.setOutputBuffer(tob);

        GzipOutputFilter gf = new GzipOutputFilter();
        tob.addFilter(gf);
        tob.addActiveFilter(gf);

        byte[] d = "Hello there tomcat developers".getBytes();
        tob.doWrite(ByteBuffer.wrap(d));
        tob.flush();
        int written = tob.toByteArray().length;

        GZIPOutputStream compressionStream = gf.compressionStream;
        Assert.assertNotNull(compressionStream);

        gf.recycle();

        Assert.assertNull(gf.compressionStream);
        tob.flush();
        Assert.assertEquals("Recycling must not write to the response", written, tob.toByteArray().length);
        /*
         * A compressor that has been released can no longer be used. A thread that is still writing to the abandoned
         * response must see an IOException rather than the unchecked exception a released compressor throws.
         */
        try {
            compressionStream.write(d);
            Assert.fail("The compressor was not released");
        } catch (IOException expected) {
            // Expected
        }
        try {
            compressionStream.flush();
            Assert.fail("The compressor was not released");
        } catch (IOException expected) {
            // Expected
        }
        try {
            compressionStream.finish();
            Assert.fail("The compressor was not released");
        } catch (IOException expected) {
            // Expected
        }
    }


    /*
     * An abandoned response may be recycled while another thread is part way through using the filter. Whichever
     * write to the next buffer the recycling coincides with, the thread using the filter must either complete or see
     * an IOException. The recycling is triggered from the write to the next buffer so that each interleaving is tested
     * and the test is repeatable.
     */
    @Test
    public void testRecycleDuringUse() throws Exception {
        byte[] data = new byte[64 * 1024];
        new Random(0).nextBytes(data);

        // Find out how many writes are made to the next buffer when the filter is not recycled
        int writes = doTestRecycleDuringUse(data, 0, false);
        Assert.assertTrue(writes > 2);

        for (int trigger = 1; trigger <= writes; trigger++) {
            doTestRecycleDuringUse(data, trigger, false);
        }
    }


    /*
     * As testRecycleDuringUse() but the filter is abandoned. The first write to the next buffer is the GZIP header,
     * which is written while the compressor is being created and before the filter holds a reference to it. Whenever
     * the filter is abandoned, it must not be left holding a compressor and must not accept any more data.
     */
    @Test
    public void testAbandonDuringUse() throws Exception {
        byte[] data = new byte[64 * 1024];
        new Random(0).nextBytes(data);

        int writes = doTestRecycleDuringUse(data, 0, true);

        for (int trigger = 1; trigger <= writes; trigger++) {
            doTestRecycleDuringUse(data, trigger, true);
        }
    }


    @Test
    public void testAbandon() throws Exception {
        GzipOutputFilter gf = new GzipOutputFilter();
        gf.setBuffer(new RecyclingBuffer(gf, 0, true));

        byte[] d = "Hello there tomcat developers".getBytes();
        gf.doWrite(ByteBuffer.wrap(d));
        gf.abandon();

        Assert.assertNull(gf.compressionStream);
        try {
            gf.doWrite(ByteBuffer.wrap(d));
            Assert.fail("An abandoned filter accepted data");
        } catch (IOException expected) {
            // Expected
        }
        try {
            gf.end();
            Assert.fail("An abandoned filter ended the response");
        } catch (IOException expected) {
            // Expected
        }
        Assert.assertNull(gf.compressionStream);
    }


    private int doTestRecycleDuringUse(byte[] data, int trigger, boolean abandon) {
        GzipOutputFilter gf = new GzipOutputFilter();
        RecyclingBuffer buffer = new RecyclingBuffer(gf, trigger, abandon);
        gf.setBuffer(buffer);

        try {
            gf.doWrite(ByteBuffer.wrap(data));
            gf.flush();
            gf.end();
        } catch (IOException ioe) {
            // Acceptable once the filter has been recycled
            Assert.assertTrue("Unexpected failure before the filter was recycled", buffer.recycled);
        }

        if (abandon && trigger > 0) {
            Assert.assertTrue(buffer.recycled);
            Assert.assertNull("An abandoned filter was left holding a compressor", gf.compressionStream);
            Assert.assertEquals("An abandoned filter accepted more data", trigger, buffer.writes);
        }

        return buffer.writes;
    }


    private static class RecyclingBuffer implements HttpOutputBuffer {

        private final GzipOutputFilter gf;
        private final int trigger;
        private final boolean abandon;
        private int writes = 0;
        private boolean recycled = false;

        RecyclingBuffer(GzipOutputFilter gf, int trigger, boolean abandon) {
            this.gf = gf;
            this.trigger = trigger;
            this.abandon = abandon;
        }

        @Override
        public int doWrite(ByteBuffer chunk) throws IOException {
            writes++;
            int len = chunk.remaining();
            chunk.position(chunk.limit());
            if (writes == trigger) {
                recycled = true;
                if (abandon) {
                    gf.abandon();
                } else {
                    gf.recycle();
                }
            }
            return len;
        }

        @Override
        public long getBytesWritten() {
            return 0;
        }

        @Override
        public void end() throws IOException {
            // NO-OP
        }

        @Override
        public void flush() throws IOException {
            // NO-OP
        }
    }


    /*
     * Recycling a filter that completed normally, or that was never used, must not fail.
     */
    @Test
    public void testRecycleAfterEndAndWhenUnused() throws Exception {
        Response res = new Response();
        TesterOutputBuffer tob = new TesterOutputBuffer(res, 8 * 1024);
        res.setOutputBuffer(tob);

        GzipOutputFilter gf = new GzipOutputFilter();
        tob.addFilter(gf);
        tob.addActiveFilter(gf);

        // Unused
        gf.recycle();

        // Completed normally
        tob.doWrite(ByteBuffer.wrap("Hello there tomcat developers".getBytes()));
        gf.end();
        gf.recycle();
        Assert.assertNull(gf.compressionStream);
    }
}
