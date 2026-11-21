/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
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
package org.apache.tomcat.manager2;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Assert;
import org.junit.Test;

/**
 * The JSON that the API writes.
 */
public class TestJson {

    /*
     * A figure that is not a number (a rate that is nothing divided by nothing) or is without end is written as no
     * figure: JSON cannot write it, and written as Java writes it, it made the whole answer unreadable.
     */
    @Test
    public void testFiguresThatJsonCannotWrite() {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("nothing", Double.valueOf(Double.NaN));
        values.put("endless", Double.valueOf(Double.POSITIVE_INFINITY));
        values.put("less", Float.valueOf(Float.NEGATIVE_INFINITY));
        values.put("half", Double.valueOf(0.5));
        values.put("two", Double.valueOf(2.0));
        values.put("many", Long.valueOf(Long.MAX_VALUE));
        Assert.assertEquals("{\"nothing\":null,\"endless\":null,\"less\":null,\"half\":0.5,\"two\":2," +
                "\"many\":9223372036854775807}", Json.write(values));
    }
}
