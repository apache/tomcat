/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.tomcat.util.collections;

import java.util.AbstractMap;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import org.junit.Assert;
import org.junit.Test;

public class TestManagedConcurrentWeakHashMap {

    @Test
    public void testEntryEqualsAndHashCode() {
        String key = "a";
        Object value = new Object();

        ManagedConcurrentWeakHashMap<String,Object> map = new ManagedConcurrentWeakHashMap<>();
        map.put(key, value);

        Map.Entry<String,Object> entry = map.entrySet().iterator().next();
        Map.Entry<String,Object> expectedEntry = new AbstractMap.SimpleEntry<>(key, value);

        // Map.Entry contract
        Assert.assertTrue(entry.equals(expectedEntry));
        Assert.assertTrue(expectedEntry.equals(entry));
        Assert.assertEquals(expectedEntry.hashCode(), entry.hashCode());

        // equals() boundary cases
        Assert.assertTrue(entry.equals(entry));
        Assert.assertFalse(entry.equals(null));
        Assert.assertFalse(entry.equals("other"));
        Assert.assertFalse(entry.equals(new AbstractMap.SimpleEntry<>("b", value)));
        Assert.assertFalse(entry.equals(new AbstractMap.SimpleEntry<>(key, new Object())));
        Assert.assertFalse(entry.equals(new AbstractMap.SimpleEntry<>(null, value)));
        Assert.assertFalse(entry.equals(new AbstractMap.SimpleEntry<>(key, null)));
    }


    @Test
    public void testMapEqualsAndHashCode() {
        String key1 = "a";
        String key2 = "b";
        Object value1 = new Object();
        Object value2 = new Object();

        ManagedConcurrentWeakHashMap<String,Object> map = new ManagedConcurrentWeakHashMap<>();
        map.put(key1, value1);
        map.put(key2, value2);

        // hashCode() must be consistent across repeated invocations
        Assert.assertEquals(map.hashCode(), map.hashCode());

        Map<String,Object> expected = new HashMap<>();
        expected.put(key1, value1);
        expected.put(key2, value2);

        // Map contract: equal maps must have equal hash codes
        Assert.assertEquals(expected, map);
        Assert.assertEquals(map, expected);
        Assert.assertEquals(expected.hashCode(), map.hashCode());
    }


    @Test
    public void testEntrySetEqualsContainsAndRemove() {
        String key = "a";
        Object value = new Object();

        ManagedConcurrentWeakHashMap<String,Object> map = new ManagedConcurrentWeakHashMap<>();
        map.put(key, value);

        Set<Map.Entry<String,Object>> entrySet = map.entrySet();
        Assert.assertEquals(entrySet, map.entrySet());

        Map.Entry<String,Object> entry = entrySet.iterator().next();
        Map.Entry<String,Object> externalEntry = new AbstractMap.SimpleEntry<>(key, value);

        Assert.assertTrue(entrySet.contains(entry));
        Assert.assertTrue(entrySet.contains(externalEntry));
        Assert.assertFalse(entrySet.contains(new AbstractMap.SimpleEntry<>(key, new Object())));

        // Remove using an external Map.Entry
        Assert.assertTrue(entrySet.remove(externalEntry));
        Assert.assertFalse(map.containsKey(key));
        Assert.assertTrue(map.isEmpty());

        // Remove using an entry obtained from the map's own iterator
        map.put(key, value);
        Map.Entry<String,Object> ownEntry = map.entrySet().iterator().next();
        Assert.assertTrue(map.entrySet().remove(ownEntry));
        Assert.assertFalse(map.containsKey(key));
        Assert.assertTrue(map.isEmpty());
    }


    @Test
    public void testEntrySetValueUpdatesEqualsAndHashCode() {
        String key = "a";
        Object value1 = new Object();
        Object value2 = new Object();

        ManagedConcurrentWeakHashMap<String,Object> map = new ManagedConcurrentWeakHashMap<>();
        map.put(key, value1);

        Map.Entry<String,Object> entry = map.entrySet().iterator().next();
        Object previous = entry.setValue(value2);

        Assert.assertEquals(value1, previous);
        Assert.assertEquals(value2, entry.getValue());
        Assert.assertEquals(value2, map.get(key));

        Map.Entry<String,Object> expectedUpdated = new AbstractMap.SimpleEntry<>(key, value2);
        Assert.assertTrue(entry.equals(expectedUpdated));
        Assert.assertTrue(expectedUpdated.equals(entry));
        Assert.assertEquals(expectedUpdated.hashCode(), entry.hashCode());
        Assert.assertFalse(entry.equals(new AbstractMap.SimpleEntry<>(key, value1)));

        Map<String,Object> expectedMap = new HashMap<>();
        expectedMap.put(key, value2);
        Assert.assertEquals(expectedMap, map);
        Assert.assertEquals(expectedMap.hashCode(), map.hashCode());
    }
}
