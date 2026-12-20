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

import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import org.apache.tomcat.unittest.TesterLogValidationFilter;
import org.apache.tomcat.util.res.StringManager;

public class TestStringCache {

    private static final StringManager sm = StringManager.getManager(StringCache.class);

    private static final String[] VALUES = new String[] { "a", "b", "c", "d", "e" };

    private final StringCache sc = new StringCache();
    private boolean byteEnabled;
    private boolean charEnabled;
    private int trainThreshold;
    private int cacheSize;

    private static final byte[] BYTES_VALID = new byte[] { 65, 66, 67, 68};
    private static final byte[] BYTES_INVALID = new byte[] {65, 66, -1, 67, 68};

    private static final ByteChunk INPUT_VALID = new ByteChunk();
    private static final ByteChunk INPUT_INVALID = new ByteChunk();

    private static final CodingErrorAction[] actions =
            new CodingErrorAction[] { CodingErrorAction.IGNORE, CodingErrorAction.REPLACE, CodingErrorAction.REPORT };

    static {
        INPUT_VALID.setBytes(BYTES_VALID, 0, BYTES_VALID.length);
        INPUT_VALID.setCharset(StandardCharsets.UTF_8);
        INPUT_INVALID.setBytes(BYTES_INVALID, 0, BYTES_INVALID.length);
        INPUT_INVALID.setCharset(StandardCharsets.UTF_8);
    }


    /*
     * The cache settings are static so save them before each test and restore them afterwards.
     */
    @Before
    public void saveSettings() {
        byteEnabled = sc.getByteEnabled();
        charEnabled = sc.getCharEnabled();
        trainThreshold = sc.getTrainThreshold();
        cacheSize = sc.getCacheSize();
        sc.reset();
    }


    @After
    public void restoreSettings() {
        sc.setByteEnabled(byteEnabled);
        sc.setCharEnabled(charEnabled);
        sc.setTrainThreshold(trainThreshold);
        sc.setCacheSize(cacheSize);
        sc.reset();
    }


    @Test
    public void testResetDuringTraining() {
        sc.setByteEnabled(true);
        sc.setCharEnabled(true);
        // Stay in training
        sc.setTrainThreshold(10);
        trainBytes("old", 3);
        trainChars("old", 3);
        Assert.assertEquals(1, StringCache.bcStats.size());
        Assert.assertEquals(1, StringCache.ccStats.size());

        sc.reset();

        // Training starts again from nothing
        Assert.assertTrue(StringCache.bcStats.isEmpty());
        Assert.assertTrue(StringCache.ccStats.isEmpty());
        Assert.assertEquals(0, StringCache.bcCount);
        Assert.assertEquals(0, StringCache.ccCount);
    }


    @Test
    public void testFindWithoutCache() {
        // A reset can clear the cache after toString() has found that there is one and before it is searched
        Assert.assertNull(StringCache.bcCache);
        Assert.assertNull(StringCache.ccCache);
        Assert.assertNull(
                StringCache.find(createByteChunk("a"), CodingErrorAction.REPLACE, CodingErrorAction.REPLACE));
        Assert.assertNull(StringCache.find(createCharChunk("a")));
    }


    @Test
    public void testResetDuringLookups() throws Exception {
        sc.setByteEnabled(true);
        sc.setCharEnabled(true);
        // The caches are built again as soon as they have been reset
        sc.setTrainThreshold(0);

        AtomicBoolean stop = new AtomicBoolean();
        AtomicInteger lookups = new AtomicInteger();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread thread = new Thread(() -> {
            ByteChunk bc = createByteChunk("a");
            CharChunk cc = createCharChunk("a");
            try {
                while (!stop.get()) {
                    Assert.assertEquals("a", StringCache.toString(bc));
                    Assert.assertEquals("a", StringCache.toString(cc));
                    lookups.incrementAndGet();
                }
            } catch (Throwable t) {
                failure.set(t);
            }
        });
        thread.start();
        try {
            while (lookups.get() < 100000 && failure.get() == null) {
                sc.reset();
            }
        } finally {
            stop.set(true);
            thread.join();
        }

        if (failure.get() != null) {
            throw new AssertionError("Lookup failed during reset", failure.get());
        }
    }


    @Test
    public void testCodingErrorLookup() {

        sc.setByteEnabled(true);

        for (int i = 0; i < StringCache.trainThreshold * 2; i++) {
            for (CodingErrorAction malformedInputAction : actions) {
                try {
                    // UTF-8 doesn't have any unmappable characters
                    INPUT_VALID.toString(malformedInputAction, CodingErrorAction.IGNORE);
                    INPUT_INVALID.toString(malformedInputAction, CodingErrorAction.IGNORE);
                } catch (CharacterCodingException e) {
                    // Ignore
                }
            }
        }

        Assert.assertNotNull(StringCache.bcCache);

        // Check the valid input is cached correctly
        for (CodingErrorAction malformedInputAction : actions) {
            try {
                Assert.assertEquals("ABCD", INPUT_VALID.toString(malformedInputAction, CodingErrorAction.IGNORE));
            } catch (CharacterCodingException e) {
                // Should not happen for valid input
                Assert.fail();
            }
        }

        // Check the valid input is cached correctly
        try {
            Assert.assertEquals("ABCD", INPUT_INVALID.toString(CodingErrorAction.IGNORE, CodingErrorAction.IGNORE));
        } catch (CharacterCodingException e) {
            // Should not happen for invalid input with IGNORE
            Assert.fail();
        }
        try {
            Assert.assertEquals("AB\ufffdCD", INPUT_INVALID.toString(CodingErrorAction.REPLACE, CodingErrorAction.IGNORE));
        } catch (CharacterCodingException e) {
            // Should not happen for invalid input with REPLACE
            Assert.fail();
        }
        try {
            Assert.assertEquals("ABCD", INPUT_INVALID.toString(CodingErrorAction.REPORT, CodingErrorAction.IGNORE));
            // Should throw exception
            Assert.fail();
        } catch (CharacterCodingException e) {
            // Ignore
        }

    }


    @Test
    public void testByteCacheKeepsMostUsedString() {
        sc.setByteEnabled(true);
        sc.setTrainThreshold(20);
        sc.setCacheSize(1);

        ByteChunk frequent = createByteChunk("frequent");
        for (int i = 0; i < 10; i++) {
            StringCache.toString(createByteChunk("rare" + i));
        }
        for (int i = 0; i < 11; i++) {
            StringCache.toString(frequent);
        }

        // Each use of the same string must be counted
        int frequentCount = 0;
        synchronized (StringCache.bcStats) {
            for (Map.Entry<StringCache.ByteEntry,int[]> entry : StringCache.bcStats.entrySet()) {
                if ("frequent".equals(entry.getKey().toString())) {
                    frequentCount = entry.getValue()[0];
                }
            }
        }
        Assert.assertEquals(11, frequentCount);

        // The training threshold has been passed so this call builds the cache
        Assert.assertNull(StringCache.bcCache);
        StringCache.toString(frequent);
        Assert.assertNotNull(StringCache.bcCache);
        Assert.assertEquals(1, StringCache.bcCache.length);

        // Only the most used string is kept
        Assert.assertEquals("frequent", StringCache.toString(frequent));
        Assert.assertEquals("rare0", StringCache.toString(createByteChunk("rare0")));
        Assert.assertEquals(2, sc.getAccessCountLong());
        Assert.assertEquals(1, sc.getHitCountLong());
    }


    @Test
    public void testByteCacheKeepsMostUsedCharset() {
        // The same bytes are a different entry for each charset. The charset that is rarely used is seen first.
        doTestByteCacheKeepsMostUsedBytes(createByteChunk("abc", StandardCharsets.US_ASCII),
                createByteChunk("abc", StandardCharsets.UTF_8));
    }


    @Test
    public void testByteCacheKeepsMostUsedBytes() {
        // Both are converted to "A\ufffd" as neither 0xFF nor 0xFE is valid in UTF-8
        ByteChunk rare = createByteChunk(new byte[] { 65, -1 }, StandardCharsets.UTF_8);
        ByteChunk frequent = createByteChunk(new byte[] { 65, -2 }, StandardCharsets.UTF_8);
        Assert.assertEquals(StringCache.toString(rare), StringCache.toString(frequent));
        doTestByteCacheKeepsMostUsedBytes(rare, frequent);
    }


    /*
     * The two chunks are converted to the same string. Uses of one must not be counted as uses of the other since a
     * cached entry is only used for the same bytes and the same charset.
     */
    private void doTestByteCacheKeepsMostUsedBytes(ByteChunk rare, ByteChunk frequent) {
        sc.setByteEnabled(true);
        sc.setTrainThreshold(29);
        sc.setCacheSize(1);
        sc.reset();

        String value = StringCache.toString(rare);
        for (int i = 0; i < 29; i++) {
            Assert.assertEquals(value, StringCache.toString(frequent));
        }
        Assert.assertEquals(2, StringCache.bcStats.size());

        // The training threshold has been passed so this call builds the cache
        Assert.assertNull(StringCache.bcCache);
        StringCache.toString(frequent);
        Assert.assertNotNull(StringCache.bcCache);
        Assert.assertEquals(1, StringCache.bcCache.length);

        // The most used bytes and charset are kept
        Assert.assertEquals(value, StringCache.toString(frequent));
        Assert.assertEquals(1, sc.getAccessCountLong());
        Assert.assertEquals(1, sc.getHitCountLong());
        Assert.assertEquals(value, StringCache.toString(rare));
        Assert.assertEquals(2, sc.getAccessCountLong());
        Assert.assertEquals(1, sc.getHitCountLong());
    }


    @Test
    public void testByteCacheLookupSameBytes() throws CharacterCodingException {
        Charset[] charsets = { StandardCharsets.UTF_8, StandardCharsets.ISO_8859_1 };
        CodingErrorAction[][] actionPairs = { { CodingErrorAction.REPLACE, CodingErrorAction.REPLACE },
                { CodingErrorAction.REPORT, CodingErrorAction.REPLACE },
                { CodingErrorAction.REPLACE, CodingErrorAction.REPORT } };

        sc.setByteEnabled(true);
        // 1 + 2 + ... + 6 uses of "b", one each of "a" and "c". The next use builds the cache.
        sc.setTrainThreshold(22);
        // One entry for each of the six ways "b" is used, one each for "a" and "c"
        sc.setCacheSize(8);
        sc.reset();

        /*
         * The same bytes are cached once for each charset and each combination of actions. Each is used a different
         * number of times so that the order in which they are added to the cache varies.
         */
        int times = 0;
        for (Charset charset : charsets) {
            for (CodingErrorAction[] actionPair : actionPairs) {
                times++;
                for (int i = 0; i < times; i++) {
                    Assert.assertEquals("b",
                            StringCache.toString(createByteChunk("b", charset), actionPair[0], actionPair[1]));
                }
            }
        }
        trainBytes("a", 1);
        trainBytes("c", 1);
        Assert.assertNull(StringCache.bcCache);
        StringCache.toString(createByteChunk("a"));
        Assert.assertNotNull(StringCache.bcCache);
        Assert.assertEquals(8, StringCache.bcCache.length);

        // Every entry is found, wherever it is among the entries for the same bytes
        int lookups = 0;
        for (Charset charset : charsets) {
            for (CodingErrorAction[] actionPair : actionPairs) {
                Assert.assertEquals("b",
                        StringCache.toString(createByteChunk("b", charset), actionPair[0], actionPair[1]));
                lookups++;
                Assert.assertEquals(lookups, sc.getAccessCountLong());
                Assert.assertEquals(charset + " " + actionPair[0] + " " + actionPair[1], lookups,
                        sc.getHitCountLong());
            }
        }
        Assert.assertEquals("a", StringCache.toString(createByteChunk("a")));
        Assert.assertEquals("c", StringCache.toString(createByteChunk("c")));
        Assert.assertEquals(8, sc.getAccessCountLong());
        Assert.assertEquals(8, sc.getHitCountLong());

        // The same bytes with a charset or with actions that are not cached are not found
        Assert.assertEquals("b", StringCache.toString(createByteChunk("b", StandardCharsets.US_ASCII)));
        Assert.assertEquals("b",
                StringCache.toString(createByteChunk("b"), CodingErrorAction.IGNORE, CodingErrorAction.IGNORE));
        Assert.assertEquals(10, sc.getAccessCountLong());
        Assert.assertEquals(8, sc.getHitCountLong());
    }


    @Test
    public void testSettings() {
        sc.setByteEnabled(true);
        Assert.assertTrue(sc.getByteEnabled());
        sc.setByteEnabled(false);
        Assert.assertFalse(sc.getByteEnabled());
        sc.setCharEnabled(true);
        Assert.assertTrue(sc.getCharEnabled());
        sc.setCharEnabled(false);
        Assert.assertFalse(sc.getCharEnabled());
        sc.setTrainThreshold(42);
        Assert.assertEquals(42, sc.getTrainThreshold());
        sc.setCacheSize(7);
        Assert.assertEquals(7, sc.getCacheSize());
    }


    @Test
    public void testByteCacheDisabled() {
        sc.setByteEnabled(false);
        sc.setTrainThreshold(0);
        for (int i = 0; i < 3; i++) {
            Assert.assertEquals("value", StringCache.toString(createByteChunk("value")));
        }
        Assert.assertTrue(StringCache.bcStats.isEmpty());
        Assert.assertNull(StringCache.bcCache);
    }


    @Test
    public void testByteCacheSkipsLongStrings() {
        sc.setByteEnabled(true);
        sc.setTrainThreshold(0);
        String value = new String(new char[StringCache.maxStringSize]).replace('\0', 'x');
        for (int i = 0; i < 3; i++) {
            Assert.assertEquals(value, StringCache.toString(createByteChunk(value)));
        }
        Assert.assertTrue(StringCache.bcStats.isEmpty());
        Assert.assertNull(StringCache.bcCache);
    }


    @Test
    public void testByteCacheLookup() throws CharacterCodingException {
        buildByteCache();

        for (String value : VALUES) {
            Assert.assertEquals(value, StringCache.toString(createByteChunk(value)));
        }
        Assert.assertEquals(5, sc.getAccessCountLong());
        Assert.assertEquals(5, sc.getHitCountLong());

        // Misses still return the right value
        Assert.assertEquals("0", StringCache.toString(createByteChunk("0")));
        Assert.assertEquals("bb", StringCache.toString(createByteChunk("bb")));
        Assert.assertEquals("b", StringCache.toString(createByteChunk("b", StandardCharsets.ISO_8859_1)));
        Assert.assertEquals("b",
                StringCache.toString(createByteChunk("b"), CodingErrorAction.REPORT, CodingErrorAction.REPLACE));
        Assert.assertEquals("b",
                StringCache.toString(createByteChunk("b"), CodingErrorAction.REPLACE, CodingErrorAction.REPORT));
        Assert.assertEquals(10, sc.getAccessCountLong());
        Assert.assertEquals(5, sc.getHitCountLong());
    }


    @Test
    public void testByteCacheSearch() {
        buildByteCache();
        StringCache.ByteEntry[] cache = StringCache.bcCache;

        Assert.assertEquals(-1, StringCache.findClosest(createByteChunk("b"), cache, 0));
        Assert.assertEquals(0, StringCache.findClosest(createByteChunk("z"), cache, 1));
        Assert.assertEquals(-1, StringCache.findClosest(createByteChunk(""), cache, 5));
        Assert.assertEquals(0, StringCache.findClosest(createByteChunk("a"), cache, 5));
        Assert.assertEquals(1, StringCache.findClosest(createByteChunk("bb"), cache, 5));
        Assert.assertEquals(2, StringCache.findClosest(createByteChunk("c"), cache, 5));
        Assert.assertEquals(3, StringCache.findClosest(createByteChunk("d"), cache, 5));
        Assert.assertEquals(4, StringCache.findClosest(createByteChunk("e"), cache, 5));
        Assert.assertEquals(4, StringCache.findClosest(createByteChunk("z"), cache, 5));

        // The chunk does not have to start at the beginning of its buffer
        byte[] bytes = "xxc".getBytes(StandardCharsets.UTF_8);
        ByteChunk offset = new ByteChunk();
        offset.setBytes(bytes, 2, 1);
        Assert.assertEquals(2, StringCache.findClosest(offset, cache, 5));
        Assert.assertEquals(0, StringCache.compare(offset, bytes("c")));

        Assert.assertEquals(-1, StringCache.compare(createByteChunk("b"), bytes("bb")));
        Assert.assertEquals(1, StringCache.compare(createByteChunk("bb"), bytes("b")));
        Assert.assertEquals(-1, StringCache.compare(createByteChunk("ab"), bytes("b")));
        Assert.assertEquals(-1, StringCache.compare(createByteChunk("ab"), bytes("bb")));
        Assert.assertEquals(1, StringCache.compare(createByteChunk("c"), bytes("b")));
    }


    @Test
    public void testByteCacheSizeLimitWithTie() {
        sc.setByteEnabled(true);
        sc.setTrainThreshold(4);
        sc.setCacheSize(2);
        trainBytes("a", 3);
        trainBytes("b", 1);
        trainBytes("c", 1);

        StringCache.toString(createByteChunk("a"));

        // "a" is kept and only one of the two strings used once
        Assert.assertEquals(2, StringCache.bcCache.length);
        Assert.assertEquals("a", StringCache.bcCache[0].toString());
        Assert.assertTrue("b".equals(StringCache.bcCache[1].toString()) ||
                "c".equals(StringCache.bcCache[1].toString()));
    }


    @Test
    public void testByteEntry() throws CharacterCodingException {
        sc.setByteEnabled(true);
        // Stay in training so that the counts can be examined
        sc.setTrainThreshold(10);
        // The same bytes converted with different actions or a different charset are counted separately
        StringCache.toString(createByteChunk("b"), CodingErrorAction.REPLACE, CodingErrorAction.REPLACE);
        StringCache.toString(createByteChunk("b"), CodingErrorAction.REPORT, CodingErrorAction.REPLACE);
        StringCache.toString(createByteChunk("b"), CodingErrorAction.REPLACE, CodingErrorAction.REPORT);
        StringCache.toString(createByteChunk("b", StandardCharsets.ISO_8859_1), CodingErrorAction.REPLACE,
                CodingErrorAction.REPLACE);
        StringCache.toString(createByteChunk("a"), CodingErrorAction.REPLACE, CodingErrorAction.REPLACE);
        // Using the same bytes again does not add an entry
        StringCache.toString(createByteChunk("b", StandardCharsets.ISO_8859_1), CodingErrorAction.REPLACE,
                CodingErrorAction.REPLACE);

        List<StringCache.ByteEntry> entries = new ArrayList<>(StringCache.bcStats.keySet());
        Assert.assertEquals(5, entries.size());
        for (StringCache.ByteEntry entry : entries) {
            Assert.assertTrue(entry.equals(entry));
            Assert.assertFalse(entry.equals(null));
            Assert.assertFalse(entry.equals(entry.toString()));
            for (StringCache.ByteEntry other : entries) {
                if (other != entry) {
                    Assert.assertFalse(entry.equals(other));
                }
            }
        }

        StringCache.ByteEntry empty1 = new StringCache.ByteEntry();
        StringCache.ByteEntry empty2 = new StringCache.ByteEntry();
        Assert.assertTrue(empty1.equals(empty2));
        Assert.assertEquals(empty1.hashCode(), empty2.hashCode());
    }


    @Test
    public void testCharCacheDisabled() {
        sc.setCharEnabled(false);
        sc.setTrainThreshold(0);
        for (int i = 0; i < 3; i++) {
            Assert.assertEquals("value", StringCache.toString(createCharChunk("value")));
        }
        Assert.assertTrue(StringCache.ccStats.isEmpty());
        Assert.assertNull(StringCache.ccCache);
    }


    @Test
    public void testCharCacheSkipsLongStrings() {
        sc.setCharEnabled(true);
        sc.setTrainThreshold(0);
        String value = new String(new char[StringCache.maxStringSize]).replace('\0', 'x');
        for (int i = 0; i < 3; i++) {
            Assert.assertEquals(value, StringCache.toString(createCharChunk(value)));
        }
        Assert.assertTrue(StringCache.ccStats.isEmpty());
        Assert.assertNull(StringCache.ccCache);
    }


    @Test
    public void testCharCacheKeepsMostUsedString() {
        sc.setCharEnabled(true);
        sc.setTrainThreshold(20);
        sc.setCacheSize(1);
        for (int i = 0; i < 10; i++) {
            StringCache.toString(createCharChunk("rare" + i));
        }
        trainChars("frequent", 11);

        StringCache.toString(createCharChunk("frequent"));

        Assert.assertEquals(1, StringCache.ccCache.length);
        Assert.assertEquals("frequent", StringCache.ccCache[0].toString());
    }


    @Test
    public void testCharCacheLookup() {
        buildCharCache();

        for (String value : VALUES) {
            Assert.assertEquals(value, StringCache.toString(createCharChunk(value)));
        }
        Assert.assertEquals(5, sc.getAccessCountLong());
        Assert.assertEquals(5, sc.getHitCountLong());

        // Misses still return the right value
        Assert.assertEquals("0", StringCache.toString(createCharChunk("0")));
        Assert.assertEquals("bb", StringCache.toString(createCharChunk("bb")));
        Assert.assertEquals(7, sc.getAccessCountLong());
        Assert.assertEquals(5, sc.getHitCountLong());
    }


    @Test
    public void testCharCacheSearch() {
        buildCharCache();
        StringCache.CharEntry[] cache = StringCache.ccCache;

        Assert.assertEquals(-1, StringCache.findClosest(createCharChunk("b"), cache, 0));
        Assert.assertEquals(0, StringCache.findClosest(createCharChunk("z"), cache, 1));
        Assert.assertEquals(-1, StringCache.findClosest(createCharChunk(""), cache, 5));
        Assert.assertEquals(0, StringCache.findClosest(createCharChunk("a"), cache, 5));
        Assert.assertEquals(1, StringCache.findClosest(createCharChunk("bb"), cache, 5));
        Assert.assertEquals(2, StringCache.findClosest(createCharChunk("c"), cache, 5));
        Assert.assertEquals(3, StringCache.findClosest(createCharChunk("d"), cache, 5));
        Assert.assertEquals(4, StringCache.findClosest(createCharChunk("e"), cache, 5));
        Assert.assertEquals(4, StringCache.findClosest(createCharChunk("z"), cache, 5));

        // The chunk does not have to start at the beginning of its buffer
        CharChunk offset = new CharChunk();
        offset.setChars("xxc".toCharArray(), 2, 1);
        Assert.assertEquals(2, StringCache.findClosest(offset, cache, 5));
        Assert.assertEquals(0, StringCache.compare(offset, "c".toCharArray()));

        Assert.assertEquals(-1, StringCache.compare(createCharChunk("b"), "bb".toCharArray()));
        Assert.assertEquals(1, StringCache.compare(createCharChunk("bb"), "b".toCharArray()));
        Assert.assertEquals(-1, StringCache.compare(createCharChunk("ab"), "b".toCharArray()));
        Assert.assertEquals(-1, StringCache.compare(createCharChunk("ab"), "bb".toCharArray()));
        Assert.assertEquals(1, StringCache.compare(createCharChunk("c"), "b".toCharArray()));
    }


    @Test
    public void testCharCacheSizeLimitWithTie() {
        sc.setCharEnabled(true);
        sc.setTrainThreshold(4);
        sc.setCacheSize(2);
        trainChars("a", 3);
        trainChars("b", 1);
        trainChars("c", 1);

        StringCache.toString(createCharChunk("a"));

        // "a" is kept and only one of the two strings used once
        Assert.assertEquals(2, StringCache.ccCache.length);
        Assert.assertEquals("a", StringCache.ccCache[0].toString());
        Assert.assertTrue("b".equals(StringCache.ccCache[1].toString()) ||
                "c".equals(StringCache.ccCache[1].toString()));
    }


    @Test
    public void testCharEntry() {
        buildCharCache();
        StringCache.CharEntry a = StringCache.ccCache[0];
        StringCache.CharEntry b = StringCache.ccCache[1];

        Assert.assertTrue(a.equals(a));
        Assert.assertFalse(a.equals(b));
        Assert.assertFalse(a.equals("a"));
        Assert.assertEquals("a".hashCode(), a.hashCode());
    }


    @Test
    public void testCacheGenerationIsLogged() {
        String loggerName = StringCache.class.getName();
        // Hold a reference so the level is not lost when the logger is garbage collected
        Logger logger = Logger.getLogger(loggerName);
        Level level = logger.getLevel();
        logger.setLevel(Level.ALL);
        try {
            sc.setByteEnabled(true);
            sc.setCharEnabled(true);
            sc.setTrainThreshold(0);

            TesterLogValidationFilter byteFilter =
                    TesterLogValidationFilter.add(Level.FINE, getLogMessagePrefix("stringCache.byteTime"), null,
                            loggerName);
            trainBytes("a", 2);
            Assert.assertNotNull(StringCache.bcCache);
            Assert.assertEquals(1, byteFilter.getMessageCount());

            TesterLogValidationFilter charFilter =
                    TesterLogValidationFilter.add(Level.FINE, getLogMessagePrefix("stringCache.charTime"), null,
                            loggerName);
            trainChars("a", 2);
            Assert.assertNotNull(StringCache.ccCache);
            Assert.assertEquals(1, charFilter.getMessageCount());
        } finally {
            logger.setFilter(null);
            logger.setLevel(level);
        }
    }


    /*
     * The log messages are localized so take the text that comes before the time from the resource bundle in use.
     */
    private static String getLogMessagePrefix(String key) {
        String marker = "[time]";
        String message = sm.getString(key, marker);
        int pos = message.indexOf(marker);
        Assert.assertTrue(message, pos > 0);
        return message.substring(0, pos);
    }


    /*
     * Builds a byte cache holding "a" to "e". The strings are used a different number of times so that building the
     * cache inserts entries at the start, at the end and between existing entries.
     */
    private void buildByteCache() {
        sc.setByteEnabled(true);
        sc.setTrainThreshold(14);
        sc.setCacheSize(VALUES.length);
        trainBytes("b", 5);
        trainBytes("d", 4);
        trainBytes("a", 3);
        trainBytes("e", 2);
        trainBytes("c", 1);
        Assert.assertNull(StringCache.bcCache);

        StringCache.toString(createByteChunk("b"));

        Assert.assertEquals(Arrays.toString(VALUES), Arrays.toString(StringCache.bcCache));
        Assert.assertEquals(0, sc.getAccessCountLong());
    }


    /*
     * Builds a char cache holding "a" to "e" in the same way as buildByteCache().
     */
    private void buildCharCache() {
        sc.setCharEnabled(true);
        sc.setTrainThreshold(14);
        sc.setCacheSize(VALUES.length);
        trainChars("b", 5);
        trainChars("d", 4);
        trainChars("a", 3);
        trainChars("e", 2);
        trainChars("c", 1);
        Assert.assertNull(StringCache.ccCache);

        StringCache.toString(createCharChunk("b"));

        Assert.assertEquals(Arrays.toString(VALUES), Arrays.toString(StringCache.ccCache));
        Assert.assertEquals(0, sc.getAccessCountLong());
    }


    private static void trainBytes(String value, int times) {
        for (int i = 0; i < times; i++) {
            Assert.assertEquals(value, StringCache.toString(createByteChunk(value)));
        }
    }


    private static void trainChars(String value, int times) {
        for (int i = 0; i < times; i++) {
            Assert.assertEquals(value, StringCache.toString(createCharChunk(value)));
        }
    }


    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }


    private static ByteChunk createByteChunk(String value) {
        return createByteChunk(value, StandardCharsets.UTF_8);
    }


    private static ByteChunk createByteChunk(String value, Charset charset) {
        return createByteChunk(value.getBytes(charset), charset);
    }


    private static ByteChunk createByteChunk(byte[] bytes, Charset charset) {
        ByteChunk bc = new ByteChunk();
        bc.setBytes(bytes, 0, bytes.length);
        bc.setCharset(charset);
        return bc;
    }


    private static CharChunk createCharChunk(String value) {
        char[] chars = value.toCharArray();
        CharChunk cc = new CharChunk();
        cc.setChars(chars, 0, chars.length);
        return cc;
    }
}
