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
import java.util.logging.Filter;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

import org.apache.tomcat.unittest.TesterLogValidationFilter;
import org.apache.tomcat.util.res.StringManager;

public class TestByteBufferUtils {

    @Test
    public void testExpandLargeEnough() {
        ByteBuffer in = ByteBuffer.allocate(8);
        Assert.assertSame(in, ByteBufferUtils.expand(in, 8));
        Assert.assertSame(in, ByteBufferUtils.expand(in, 4));
    }


    @Test
    public void testExpandHeap() {
        ByteBuffer in = ByteBuffer.allocate(4);
        in.put(new byte[] { 1, 2, 3 });
        try (CleanFailureCounter counter = new CleanFailureCounter()) {
            ByteBuffer out = ByteBufferUtils.expand(in, 8);
            Assert.assertFalse(out.isDirect());
            doTestExpanded(out);
            // Only direct buffers can be cleaned so no attempt is made to clean the old buffer
            Assert.assertEquals(0, counter.getCount());
        }
    }


    @Test
    public void testExpandDirect() {
        ByteBuffer in = ByteBuffer.allocateDirect(4);
        in.put(new byte[] { 1, 2, 3 });
        try (CleanFailureCounter counter = new CleanFailureCounter()) {
            // The old buffer is freed so it must not be used after this
            ByteBuffer out = ByteBufferUtils.expand(in, 8);
            Assert.assertTrue(out.isDirect());
            doTestExpanded(out);
            ByteBufferUtils.cleanDirectBuffer(out);
            Assert.assertEquals(0, counter.getCount());
        }
    }


    private void doTestExpanded(ByteBuffer out) {
        Assert.assertEquals(8, out.capacity());
        // The data is copied and the buffer is ready for more
        Assert.assertEquals(3, out.position());
        Assert.assertEquals(5, out.remaining());
        out.flip();
        byte[] data = new byte[3];
        out.get(data);
        Assert.assertArrayEquals(new byte[] { 1, 2, 3 }, data);
    }


    @Test
    public void testExpandDirectCleansOldBuffer() {
        // Only the cleaner used with Java 9 onwards reports that it cannot clean a duplicate
        Assume.assumeTrue(ByteBufferUtilsUnsafe.invokeCleanerMethod != null);

        ByteBuffer original = ByteBuffer.allocateDirect(4);
        // A duplicate is direct but cannot be cleaned so the attempt to clean it is logged
        ByteBuffer in = original.duplicate();
        try (CleanFailureCounter counter = new CleanFailureCounter()) {
            ByteBuffer out = ByteBufferUtils.expand(in, 8);
            Assert.assertEquals(1, counter.getCount());
            ByteBufferUtils.cleanDirectBuffer(out);
            Assert.assertEquals(1, counter.getCount());
        }
        ByteBufferUtils.cleanDirectBuffer(original);
    }


    @Test
    public void testCleanHeapBuffer() {
        // Only direct buffers can be cleaned. The failure is ignored.
        ByteBufferUtils.cleanDirectBuffer(ByteBuffer.allocate(4));
    }


    @Test
    public void testCleanHeapBufferDebug() {
        // Without a cleaner, no attempt is made to clean the buffer so there is no failure to log
        boolean cleanerAvailable =
                ByteBufferUtilsUnsafe.cleanMethod != null || ByteBufferUtilsUnsafe.invokeCleanerMethod != null;
        int expected = cleanerAvailable ? 1 : 0;
        try (CleanFailureCounter counter = new CleanFailureCounter()) {
            ByteBufferUtils.cleanDirectBuffer(ByteBuffer.allocate(4));
            Assert.assertEquals(expected, counter.getCount());
        }
    }


    /*
     * Counts the failures to clean a buffer, which are logged at debug level, until it is closed.
     */
    private static class CleanFailureCounter implements AutoCloseable {

        // Hold a reference so the level and filter are not lost when the logger is garbage collected
        private final Logger logger = Logger.getLogger(ByteBufferUtilsUnsafe.class.getName());
        private final Level level = logger.getLevel();
        private final Filter filter = logger.getFilter();
        private final TesterLogValidationFilter counter;

        CleanFailureCounter() {
            logger.setLevel(Level.ALL);
            String message = StringManager.getManager(ByteBufferUtilsUnsafe.class).getString("byteBufferUtils.cleaner");
            counter = TesterLogValidationFilter.add(Level.FINE, message, "IllegalArgumentException", logger.getName());
        }

        int getCount() {
            return counter.getMessageCount();
        }

        @Override
        public void close() {
            logger.setFilter(filter);
            logger.setLevel(level);
        }
    }
}
