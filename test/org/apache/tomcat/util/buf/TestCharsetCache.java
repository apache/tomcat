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

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

public class TestCharsetCache {

    @Test
    public void testAllKnownCharsets() {

        Set<String> known = new HashSet<>(Arrays.asList(CharsetCache.LAZY_CHARSETS));
        Set<String> initial = new HashSet<>(Arrays.asList(CharsetCache.INITIAL_CHARSETS));

        List<String> cacheMisses = new ArrayList<>();

        for (Charset charset: Charset.availableCharsets().values()) {
            String name = charset.name().toLowerCase(Locale.ENGLISH);

            // No need to test the charsets that are pre-loaded
            if (initial.contains(name)) {
                continue;
            }

            if (!known.contains(name)) {
                cacheMisses.add(name);
            }

            for (String alias : charset.aliases()) {
                alias = alias.toLowerCase(Locale.ENGLISH);
                if (!known.contains(alias)) {
                    cacheMisses.add(alias);
                }
            }
        }

        if (cacheMisses.size() != 0) {
            StringBuilder sb = new StringBuilder();
            Collections.sort(cacheMisses);
            for (String name : cacheMisses) {
                if (sb.length() == 0) {
                    sb.append('"');
                } else {
                    sb.append(", \"");
                }
                sb.append(name.toLowerCase(Locale.ENGLISH));
                sb.append('"');
            }
            System.out.println(sb.toString());
        }

        Assert.assertTrue(cacheMisses.size() == 0);
    }


    @Test
    public void testGetInitialCharset() {
        CharsetCache cache = new CharsetCache();
        Assert.assertEquals(StandardCharsets.UTF_8, cache.getCharset("UTF-8"));
        // An alias
        Assert.assertEquals(StandardCharsets.UTF_8, cache.getCharset("UTF8"));
        Assert.assertEquals(StandardCharsets.ISO_8859_1, cache.getCharset("iso-8859-1"));
    }


    @Test
    public void testGetLazyCharset() {
        CharsetCache charsetCache = new CharsetCache();
        Charset windows1252 = Charset.forName("windows-1252");
        // The cache holds a placeholder until the charset is requested
        Assert.assertNotEquals(windows1252, charsetCache.cache.get("windows-1252"));
        Assert.assertNotEquals(windows1252, charsetCache.cache.get("cp1252"));
        Assert.assertEquals(windows1252, charsetCache.getCharset("Windows-1252"));
        // Now in the cache, with its aliases
        Assert.assertEquals(windows1252, charsetCache.cache.get("windows-1252"));
        Assert.assertEquals(windows1252, charsetCache.cache.get("cp1252"));
        Assert.assertEquals(windows1252, charsetCache.getCharset("windows-1252"));
        Assert.assertEquals(windows1252, charsetCache.getCharset("cp1252"));
    }


    @Test
    public void testGetCharsetTurkishLocale() {
        Locale defaultLocale = Locale.getDefault();
        Locale defaultDisplayLocale = Locale.getDefault(Locale.Category.DISPLAY);
        Locale defaultFormatLocale = Locale.getDefault(Locale.Category.FORMAT);
        Locale.setDefault(Locale.forLanguageTag("tr-TR"));
        try {
            // In Turkish, the lower case form of 'I' is not 'i'
            Assert.assertEquals(StandardCharsets.ISO_8859_1, new CharsetCache().getCharset("ISO-8859-1"));
        } finally {
            // Setting the default locale also sets the default for each category
            Locale.setDefault(defaultLocale);
            Locale.setDefault(Locale.Category.DISPLAY, defaultDisplayLocale);
            Locale.setDefault(Locale.Category.FORMAT, defaultFormatLocale);
        }
    }


    @Test
    public void testGetUnknownCharset() {
        Assert.assertNull(new CharsetCache().getCharset("x-does-not-exist"));
    }


    @Test
    public void testGetLazyCharsetNotInJvm() {
        String unsupported = null;
        for (String name : CharsetCache.LAZY_CHARSETS) {
            if (!Charset.isSupported(name)) {
                unsupported = name;
                break;
            }
        }
        // The list includes names from other JVMs. This JVM provides all of them.
        Assume.assumeNotNull(unsupported);

        CharsetCache charsetCache = new CharsetCache();
        // The cache holds a placeholder until the charset is requested
        Assert.assertTrue(charsetCache.cache.containsKey(unsupported));
        Assert.assertNull(charsetCache.getCharset(unsupported));
        // Removed from the cache
        Assert.assertFalse(charsetCache.cache.containsKey(unsupported));
        Assert.assertNull(charsetCache.getCharset(unsupported));
    }
}
