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
import java.util.logging.Level;
import java.util.logging.Logger;

import org.junit.Assert;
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
        ByteBuffer out = ByteBufferUtils.expand(in, 8);
        Assert.assertFalse(out.isDirect());
        doTestExpanded(out);
    }


    @Test
    public void testExpandDirect() {
        ByteBuffer in = ByteBuffer.allocateDirect(4);
        in.put(new byte[] { 1, 2, 3 });
        // The old buffer is freed so it must not be used after this
        ByteBuffer out = ByteBufferUtils.expand(in, 8);
        Assert.assertTrue(out.isDirect());
        doTestExpanded(out);
        ByteBufferUtils.cleanDirectBuffer(out);
    }


    private void doTestExpanded(ByteBuffer out) {
        Assert.assertEquals(8, out.capacity());
        // The data is copied and the buffer is ready for more
        Assert.assertEquals(3, out.position());
        out.flip();
        byte[] data = new byte[3];
        out.get(data);
        Assert.assertArrayEquals(new byte[] { 1, 2, 3 }, data);
    }


    @Test
    public void testCleanHeapBuffer() {
        // Only direct buffers can be cleaned. The failure is ignored.
        ByteBufferUtils.cleanDirectBuffer(ByteBuffer.allocate(4));
    }


    @Test
    public void testCleanHeapBufferDebug() {
        String loggerName = ByteBufferUtilsUnsafe.class.getName();
        // Hold a reference so the level is not lost when the logger is garbage collected
        Logger logger = Logger.getLogger(loggerName);
        Level level = logger.getLevel();
        logger.setLevel(Level.ALL);
        try {
            String message = StringManager.getManager(ByteBufferUtilsUnsafe.class).getString("byteBufferUtils.cleaner");
            TesterLogValidationFilter filter =
                    TesterLogValidationFilter.add(Level.FINE, message, "IllegalArgumentException", loggerName);
            ByteBufferUtils.cleanDirectBuffer(ByteBuffer.allocate(4));
            Assert.assertEquals(1, filter.getMessageCount());
        } finally {
            logger.setFilter(null);
            logger.setLevel(level);
        }
    }
}
