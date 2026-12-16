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
package org.apache.tomcat.util.buf;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import org.junit.Assert;
import org.junit.Test;

public class TestC2BConverter {

    @Test
    public void testSlicedBuffers() throws Exception {
        C2BConverter conv = new C2BConverter(StandardCharsets.UTF_8);
        char[] chars = "xxabcd".toCharArray();
        byte[] bytes = new byte[8];
        // The output starts at index 4 of the array and holds no bytes yet
        ByteBuffer out = ByteBuffer.wrap(bytes, 4, 4).slice();
        out.limit(0);

        CharBuffer in = CharBuffer.wrap(chars, 2, 2).slice();
        conv.convert(in, out);
        Assert.assertEquals(2, in.position());
        Assert.assertEquals("6162", hex(out));

        // The same arrays again, so the converter reuses its own buffers
        in = CharBuffer.wrap(chars, 4, 2).slice();
        conv.convert(in, out);
        Assert.assertEquals(2, in.position());
        Assert.assertEquals("61626364", hex(out));
        Assert.assertArrayEquals(new byte[] { 0, 0, 0, 0, 'a', 'b', 'c', 'd' }, bytes);
    }


    private static String hex(ByteBuffer bb) {
        return HexUtils.toHexString(Arrays.copyOfRange(bb.array(), bb.arrayOffset() + bb.position(),
                bb.arrayOffset() + bb.limit()));
    }
}
