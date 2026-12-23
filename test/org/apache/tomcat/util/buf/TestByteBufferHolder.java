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

import org.junit.Assert;
import org.junit.Test;

public class TestByteBufferHolder {

    @Test
    public void testFlip() {
        ByteBuffer buf = ByteBuffer.allocate(8);
        buf.put(new byte[] { 1, 2 });
        ByteBufferHolder holder = new ByteBufferHolder(buf, false);
        Assert.assertSame(buf, holder.getBuf());
        Assert.assertFalse(holder.isFlipped());

        Assert.assertTrue(holder.flip());
        Assert.assertTrue(holder.isFlipped());
        Assert.assertEquals(0, buf.position());
        Assert.assertEquals(2, buf.limit());

        // Only the first call flips the buffer so data that has been read is not made available again
        Assert.assertEquals(1, buf.get());
        Assert.assertFalse(holder.flip());
        Assert.assertEquals(1, buf.position());
        Assert.assertEquals(2, buf.limit());
    }


    @Test
    public void testAlreadyFlipped() {
        ByteBuffer buf = ByteBuffer.allocate(8);
        ByteBufferHolder holder = new ByteBufferHolder(buf, true);
        Assert.assertTrue(holder.isFlipped());
        Assert.assertFalse(holder.flip());
        Assert.assertEquals(8, buf.limit());
    }
}
