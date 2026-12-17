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

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Assert;
import org.junit.Test;

import org.apache.coyote.Response;
import org.apache.coyote.http11.filters.GzipOutputFilter;
import org.apache.coyote.http11.filters.VoidOutputFilter;

public class TestHttp2OutputBuffer {

    /*
     * When a response is abandoned, every filter that was added must be recycled so it can release its resources.
     */
    @Test
    public void testRecycleFilters() {
        Http2OutputBuffer outputBuffer = new Http2OutputBuffer(new Response(), null);

        // No filters
        outputBuffer.recycleFilters();

        RecordingFilter first = new RecordingFilter();
        RecordingFilter second = new RecordingFilter();
        GzipOutputFilter gzip = new GzipOutputFilter();
        outputBuffer.addFilter(first);
        outputBuffer.addFilter(second);
        outputBuffer.addFilter(gzip);

        outputBuffer.recycleFilters();

        Assert.assertEquals(1, first.recycled.get());
        Assert.assertEquals(1, second.recycled.get());

        // The filters are not reused so the compression filter must be abandoned rather than made ready for reuse
        try {
            gzip.doWrite(ByteBuffer.wrap(new byte[] { 1 }));
            Assert.fail("The compression filter was not abandoned");
        } catch (IOException expected) {
            // Expected
        }
    }


    private static class RecordingFilter extends VoidOutputFilter {

        private final AtomicInteger recycled = new AtomicInteger();

        @Override
        public void recycle() {
            recycled.incrementAndGet();
            super.recycle();
        }
    }
}
