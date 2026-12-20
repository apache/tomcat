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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;
import org.apache.tomcat.util.res.StringManager;

/**
 * This class implements a String cache for ByteChunk and CharChunk.
 */
public class StringCache {

    /**
     * Constructs a new StringCache with default settings.
     */
    public StringCache() {
    }

    private static final Log log = LogFactory.getLog(StringCache.class);
    private static final StringManager sm = StringManager.getManager(StringCache.class);


    // ------------------------------------------------------- Static Variables


    /**
     * Enabled ?
     */
    protected static boolean byteEnabled = Boolean.getBoolean("tomcat.util.buf.StringCache.byte.enabled");


    /**
     * Whether the char chunk string cache is enabled.
     */
    protected static boolean charEnabled = Boolean.getBoolean("tomcat.util.buf.StringCache.char.enabled");


    /**
     * Number of toString calls required before the cache is built.
     */
    protected static int trainThreshold =
            Integer.getInteger("tomcat.util.buf.StringCache.trainThreshold", 20000).intValue();


    /**
     * Maximum size of the string cache.
     */
    protected static int cacheSize = Integer.getInteger("tomcat.util.buf.StringCache.cacheSize", 200).intValue();


    /**
     * Maximum length of strings to cache.
     */
    protected static final int maxStringSize =
            Integer.getInteger("tomcat.util.buf.StringCache.maxStringSize", 128).intValue();


    /**
     * Statistics hash map for byte chunk.
     */
    protected static final HashMap<ByteEntry,int[]> bcStats = new HashMap<>(cacheSize);


    /**
     * toString count for byte chunk.
     */
    protected static int bcCount = 0;


    /**
     * Cache for byte chunk.
     */
    protected static volatile ByteEntry[] bcCache = null;


    /**
     * Statistics hash map for char chunk.
     */
    protected static final HashMap<CharEntry,int[]> ccStats = new HashMap<>(cacheSize);


    /**
     * toString count for char chunk.
     */
    protected static int ccCount = 0;


    /**
     * Cache for char chunk.
     */
    protected static volatile CharEntry[] ccCache = null;


    /**
     * Access count.
     */
    protected static long accessCount = 0;


    /**
     * Hit count.
     */
    protected static long hitCount = 0;


    // ------------------------------------------------------------ Properties


    /**
     * Returns the maximum size of the string cache.
     *
     * @return the cache size
     */
    public int getCacheSize() {
        return cacheSize;
    }


    /**
     * Sets the maximum size of the string cache.
     *
     * @param cacheSize the cache size
     */
    public void setCacheSize(int cacheSize) {
        StringCache.cacheSize = cacheSize;
    }


    /**
     * Returns whether the byte chunk string cache is enabled.
     *
     * @return true if byte chunk caching is enabled
     */
    public boolean getByteEnabled() {
        return byteEnabled;
    }


    /**
     * Sets whether the byte chunk string cache is enabled.
     *
     * @param byteEnabled true if byte chunk caching should be enabled
     */
    public void setByteEnabled(boolean byteEnabled) {
        StringCache.byteEnabled = byteEnabled;
    }


    /**
     * Returns whether the char chunk string cache is enabled.
     *
     * @return true if char chunk caching is enabled
     */
    public boolean getCharEnabled() {
        return charEnabled;
    }


    /**
     * Sets whether the char chunk string cache is enabled.
     *
     * @param charEnabled true if char chunk caching should be enabled
     */
    public void setCharEnabled(boolean charEnabled) {
        StringCache.charEnabled = charEnabled;
    }


    /**
     * Returns the number of toString calls required before the cache is built.
     *
     * @return the training threshold
     */
    public int getTrainThreshold() {
        return trainThreshold;
    }


    /**
     * Sets the number of toString calls required before the cache is built.
     *
     * @param trainThreshold the training threshold
     */
    public void setTrainThreshold(int trainThreshold) {
        StringCache.trainThreshold = trainThreshold;
    }


    /**
     * Returns the total number of cache lookups performed. If the total is more than {@link Integer#MAX_VALUE},
     * {@link Integer#MAX_VALUE} is returned.
     *
     * @return the access count
     *
     * @deprecated Use {@link #getAccessCountLong()}. This method will be removed in Tomcat 12.0.x onwards.
     */
    @Deprecated
    public int getAccessCount() {
        long accessCount = StringCache.accessCount;
        if (accessCount > Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        } else {
            return (int) accessCount;
        }
    }


    /**
     * Returns the total number of cache lookups performed.
     *
     * @return the access count
     */
    public long getAccessCountLong() {
        return accessCount;
    }

    /**
     * Returns the number of cache hits. If the total is more than {@link Integer#MAX_VALUE}, {@link Integer#MAX_VALUE}
     * is returned.
     *
     * @return the hit count
     *
     * @deprecated Use {@link #getHitCountLong()}. This method will be removed in Tomcat 12.0.x onwards.
     */
    @Deprecated
    public int getHitCount() {
        long hitCount = StringCache.hitCount;
        if (hitCount > Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        } else {
            return (int) hitCount;
        }
    }


    /**
     * Returns the number of cache hits.
     *
     * @return the hit count
     */
    public long getHitCountLong() {
        return hitCount;
    }


    // -------------------------------------------------- Public Static Methods

    /**
     * Resets all cache statistics and clears the cache.
     */
    public void reset() {
        hitCount = 0;
        accessCount = 0;
        synchronized (bcStats) {
            bcCache = null;
            bcCount = 0;
            bcStats.clear();
        }
        synchronized (ccStats) {
            ccCache = null;
            ccCount = 0;
            ccStats.clear();
        }
    }


    /**
     * Converts the given ByteChunk to a String using the cache.
     *
     * @param bc the ByteChunk to convert
     * @return the resulting String
     */
    public static String toString(ByteChunk bc) {
        try {
            return toString(bc, CodingErrorAction.REPLACE, CodingErrorAction.REPLACE);
        } catch (CharacterCodingException e) {
            // Unreachable code. Use of REPLACE above means the exception will never be thrown.
            throw new IllegalStateException(e);
        }
    }


    /**
     * Converts the given ByteChunk to a String using the cache, with the specified
     * error handling actions.
     *
     * @param bc the ByteChunk to convert
     * @param malformedInputAction action for malformed input
     * @param unmappableCharacterAction action for unmappable characters
     * @return the resulting String
     * @throws CharacterCodingException if a coding error occurs
     */
    public static String toString(ByteChunk bc, CodingErrorAction malformedInputAction,
            CodingErrorAction unmappableCharacterAction) throws CharacterCodingException {

        // If the cache is null, then either caching is disabled, or we're
        // still training
        if (bcCache == null) {
            String value = bc.toStringInternal(malformedInputAction, unmappableCharacterAction);
            if (byteEnabled && (value.length() < maxStringSize)) {
                // If training, everything is synced
                synchronized (bcStats) {
                    // If the cache has been generated on a previous invocation
                    // while waiting for the lock, just return the toString
                    // value we just calculated
                    if (bcCache != null) {
                        return value;
                    }
                    // Two cases: either we just exceeded the train count, in
                    // which case the cache must be created, or we just update
                    // the count for the string
                    if (bcCount > trainThreshold) {
                        long t1 = System.nanoTime();
                        // Sort the entries according to occurrence
                        TreeMap<Integer,ArrayList<ByteEntry>> tempMap = new TreeMap<>();
                        for (Entry<ByteEntry,int[]> item : bcStats.entrySet()) {
                            ByteEntry entry = item.getKey();
                            int[] countA = item.getValue();
                            Integer count = Integer.valueOf(countA[0]);
                            // Add to the list for that count
                            tempMap.computeIfAbsent(count, k -> new ArrayList<>()).add(entry);
                        }
                        // Allocate array of the right size
                        int size = bcStats.size();
                        if (size > cacheSize) {
                            size = cacheSize;
                        }
                        ByteEntry[] tempbcCache = new ByteEntry[size];
                        // Fill it up in descending order of occurrence count, breaking ties in alphabetical order,
                        // using a dumb insert sort
                        ByteChunk tempChunk = new ByteChunk();
                        int n = 0;
                        while (n < size) {
                            Object key = tempMap.lastKey();
                            ArrayList<ByteEntry> list = tempMap.get(key);
                            for (int i = 0; i < list.size() && n < size; i++) {
                                ByteEntry entry = list.get(i);
                                tempChunk.setBytes(entry.name, 0, entry.name.length);
                                int insertPos = findClosest(tempChunk, tempbcCache, n);
                                System.arraycopy(tempbcCache, insertPos + 1, tempbcCache, insertPos + 2,
                                        n - insertPos - 1);
                                tempbcCache[insertPos + 1] = entry;
                                n++;
                            }
                            tempMap.remove(key);
                        }
                        bcCount = 0;
                        bcStats.clear();
                        bcCache = tempbcCache;
                        if (log.isDebugEnabled()) {
                            long t2 = System.nanoTime();
                            log.debug(sm.getString("stringCache.byteTime",
                                    Long.valueOf(TimeUnit.NANOSECONDS.toMillis(t2 - t1))));
                        }
                    } else {
                        bcCount++;
                        /*
                         * Allocate new ByteEntry for the lookup. The key is the bytes, the charset and the actions,
                         * as it is when the cache is searched, so they must be set before the lookup.
                         */
                        ByteEntry entry = new ByteEntry();
                        entry.name = Arrays.copyOfRange(bc.getBuffer(), bc.getStart(), bc.getEnd());
                        entry.charset = bc.getCharset();
                        entry.malformedInputAction = malformedInputAction;
                        entry.unmappableCharacterAction = unmappableCharacterAction;
                        entry.value = value;
                        int[] count = bcStats.get(entry);
                        if (count == null) {
                            // Initialize occurrence count to one
                            count = new int[1];
                            count[0] = 1;
                            // Set in the stats hash map
                            bcStats.put(entry, count);
                        } else {
                            count[0] = count[0] + 1;
                        }
                    }
                }
            }
            return value;
        } else {
            accessCount++;
            // Find the corresponding String
            String result = find(bc, malformedInputAction, unmappableCharacterAction);
            if (result == null) {
                return bc.toStringInternal(malformedInputAction, unmappableCharacterAction);
            }
            // Note: We don't care about safety for the stats
            hitCount++;
            return result;
        }

    }


    /**
     * Converts the given CharChunk to a String using the cache.
     *
     * @param cc the CharChunk to convert
     * @return the resulting String
     */
    public static String toString(CharChunk cc) {

        // If the cache is null, then either caching is disabled, or we're
        // still training
        if (ccCache == null) {
            String value = cc.toStringInternal();
            if (charEnabled && (value.length() < maxStringSize)) {
                // If training, everything is synced
                synchronized (ccStats) {
                    // If the cache has been generated on a previous invocation
                    // while waiting for the lock, just return the toString
                    // value we just calculated
                    if (ccCache != null) {
                        return value;
                    }
                    // Two cases: either we just exceeded the train count, in
                    // which case the cache must be created, or we just update
                    // the count for the string
                    if (ccCount > trainThreshold) {
                        long t1 = System.nanoTime();
                        // Sort the entries according to occurrence
                        TreeMap<Integer,ArrayList<CharEntry>> tempMap = new TreeMap<>();
                        for (Entry<CharEntry,int[]> item : ccStats.entrySet()) {
                            CharEntry entry = item.getKey();
                            int[] countA = item.getValue();
                            Integer count = Integer.valueOf(countA[0]);
                            // Add to the list for that count
                            ArrayList<CharEntry> list = tempMap.computeIfAbsent(count, k -> new ArrayList<>());
                            list.add(entry);
                        }
                        // Allocate array of the right size
                        int size = ccStats.size();
                        if (size > cacheSize) {
                            size = cacheSize;
                        }
                        CharEntry[] tempccCache = new CharEntry[size];
                        // Fill it up in descending order of occurrence count, breaking ties in alphabetical order,
                        // using a dumb insert sort
                        CharChunk tempChunk = new CharChunk();
                        int n = 0;
                        while (n < size) {
                            Object key = tempMap.lastKey();
                            ArrayList<CharEntry> list = tempMap.get(key);
                            for (int i = 0; i < list.size() && n < size; i++) {
                                CharEntry entry = list.get(i);
                                tempChunk.setChars(entry.name, 0, entry.name.length);
                                int insertPos = findClosest(tempChunk, tempccCache, n);
                                System.arraycopy(tempccCache, insertPos + 1, tempccCache, insertPos + 2,
                                        n - insertPos - 1);
                                tempccCache[insertPos + 1] = entry;
                                n++;
                            }
                            tempMap.remove(key);
                        }
                        ccCount = 0;
                        ccStats.clear();
                        ccCache = tempccCache;
                        if (log.isDebugEnabled()) {
                            long t2 = System.nanoTime();
                            log.debug(sm.getString("stringCache.charTime",
                                    Long.valueOf(TimeUnit.NANOSECONDS.toMillis(t2 - t1))));
                        }
                    } else {
                        ccCount++;
                        // Allocate new CharEntry for the lookup
                        CharEntry entry = new CharEntry();
                        entry.value = value;
                        int[] count = ccStats.get(entry);
                        if (count == null) {
                            int end = cc.getEnd();
                            int start = cc.getStart();
                            // Create char array and copy chars
                            entry.name = new char[cc.getLength()];
                            System.arraycopy(cc.getBuffer(), start, entry.name, 0, end - start);
                            // Initialize occurrence count to one
                            count = new int[1];
                            count[0] = 1;
                            // Set in the stats hash map
                            ccStats.put(entry, count);
                        } else {
                            count[0] = count[0] + 1;
                        }
                    }
                }
            }
            return value;
        } else {
            accessCount++;
            // Find the corresponding String
            String result = find(cc);
            if (result == null) {
                return cc.toStringInternal();
            }
            // Note: We don't care about safety for the stats
            hitCount++;
            return result;
        }

    }


    // ----------------------------------------------------- Protected Methods


    /**
     * Compare given byte chunk with byte array.
     *
     * @param name      The name to compare
     * @param compareTo The compared to data
     *
     * @return -1, 0 or +1 if inferior, equal, or superior to the String.
     */
    protected static int compare(ByteChunk name, byte[] compareTo) {
        int result = 0;

        byte[] b = name.getBuffer();
        int start = name.getStart();
        int end = name.getEnd();
        int len = compareTo.length;

        if ((end - start) < len) {
            len = end - start;
        }
        for (int i = 0; (i < len) && (result == 0); i++) {
            if (b[i + start] > compareTo[i]) {
                result = 1;
            } else if (b[i + start] < compareTo[i]) {
                result = -1;
            }
        }
        if (result == 0) {
            if (compareTo.length > (end - start)) {
                result = -1;
            } else if (compareTo.length < (end - start)) {
                result = 1;
            }
        }
        return result;
    }


    /**
     * Find an entry given its name in the cache and return the associated String.
     *
     * @param name The name to find
     *
     * @return the corresponding value
     *
     * @deprecated Unused. Will be removed in Tomcat 11. Use
     *                 {@link #find(ByteChunk, CodingErrorAction, CodingErrorAction)}
     */
    @Deprecated
    protected static final String find(ByteChunk name) {
        return find(name, CodingErrorAction.REPLACE, CodingErrorAction.REPLACE);
    }


    /**
     * Find an entry given its name in the cache and return the associated String.
     *
     * @param name                      The name to find
     * @param malformedInputAction      Action to take if a malformed input is encountered
     * @param unmappableCharacterAction Action to take if an unmappable character is encountered
     *
     * @return the corresponding value
     */
    protected static String find(ByteChunk name, CodingErrorAction malformedInputAction,
            CodingErrorAction unmappableCharacterAction) {
        // Read the cache once as it is cleared if the cache is reset
        ByteEntry[] cache = bcCache;
        if (cache == null) {
            return null;
        }
        int pos = findClosest(name, cache, cache.length);
        if (pos < 0 || compare(name, cache[pos].name) != 0) {
            return null;
        }
        /*
         * The cache may hold several entries for the same bytes that differ in the charset or in the actions. Those
         * entries are next to each other and the search may have found any one of them.
         */
        Charset charset = name.getCharset();
        if (cache[pos].matches(charset, malformedInputAction, unmappableCharacterAction)) {
            return cache[pos].value;
        }
        for (int i = pos - 1; i >= 0 && compare(name, cache[i].name) == 0; i--) {
            if (cache[i].matches(charset, malformedInputAction, unmappableCharacterAction)) {
                return cache[i].value;
            }
        }
        for (int i = pos + 1; i < cache.length && compare(name, cache[i].name) == 0; i++) {
            if (cache[i].matches(charset, malformedInputAction, unmappableCharacterAction)) {
                return cache[i].value;
            }
        }
        return null;
    }


    /**
     * Find an entry given its name in a sorted array of map elements. This will return the index for the closest
     * inferior or equal item in the given array.
     *
     * @param name  The name to find
     * @param array The array in which to look
     * @param len   The effective length of the array
     *
     * @return the position of the best match
     */
    protected static int findClosest(ByteChunk name, ByteEntry[] array, int len) {

        int a = 0;
        int b = len - 1;

        // Special cases: -1 and 0
        if (b == -1) {
            return -1;
        }

        if (compare(name, array[0].name) < 0) {
            return -1;
        }
        if (b == 0) {
            return 0;
        }

        int i;
        while (true) {
            i = (b + a) >>> 1;
            int result = compare(name, array[i].name);
            if (result == 1) {
                a = i;
            } else if (result == 0) {
                return i;
            } else {
                b = i;
            }
            if ((b - a) == 1) {
                int result2 = compare(name, array[b].name);
                if (result2 < 0) {
                    return a;
                } else {
                    return b;
                }
            }
        }

    }


    /**
     * Compare given char chunk with char array.
     *
     * @param name      The name to compare
     * @param compareTo The compared to data
     *
     * @return -1, 0 or +1 if inferior, equal, or superior to the String.
     */
    protected static int compare(CharChunk name, char[] compareTo) {
        int result = 0;

        char[] c = name.getBuffer();
        int start = name.getStart();
        int end = name.getEnd();
        int len = compareTo.length;

        if ((end - start) < len) {
            len = end - start;
        }
        for (int i = 0; (i < len) && (result == 0); i++) {
            if (c[i + start] > compareTo[i]) {
                result = 1;
            } else if (c[i + start] < compareTo[i]) {
                result = -1;
            }
        }
        if (result == 0) {
            if (compareTo.length > (end - start)) {
                result = -1;
            } else if (compareTo.length < (end - start)) {
                result = 1;
            }
        }
        return result;
    }


    /**
     * Find an entry given its name in the cache and return the associated String.
     *
     * @param name The name to find
     *
     * @return the corresponding value
     */
    protected static String find(CharChunk name) {
        // Read the cache once as it is cleared if the cache is reset
        CharEntry[] cache = ccCache;
        if (cache == null) {
            return null;
        }
        int pos = findClosest(name, cache, cache.length);
        if ((pos < 0) || (compare(name, cache[pos].name) != 0)) {
            return null;
        } else {
            return cache[pos].value;
        }
    }


    /**
     * Find an entry given its name in a sorted array of map elements. This will return the index for the closest
     * inferior or equal item in the given array.
     *
     * @param name  The name to find
     * @param array The array in which to look
     * @param len   The effective length of the array
     *
     * @return the position of the best match
     */
    protected static int findClosest(CharChunk name, CharEntry[] array, int len) {

        int a = 0;
        int b = len - 1;

        // Special cases: -1 and 0
        if (b == -1) {
            return -1;
        }

        if (compare(name, array[0].name) < 0) {
            return -1;
        }
        if (b == 0) {
            return 0;
        }

        int i;
        while (true) {
            i = (b + a) >>> 1;
            int result = compare(name, array[i].name);
            if (result == 1) {
                a = i;
            } else if (result == 0) {
                return i;
            } else {
                b = i;
            }
            if ((b - a) == 1) {
                int result2 = compare(name, array[b].name);
                if (result2 < 0) {
                    return a;
                } else {
                    return b;
                }
            }
        }

    }


    // -------------------------------------------------- ByteEntry Inner Class

    /**
     * Cache entry for byte chunk to String mapping.
     */
    protected static class ByteEntry {

        /**
         * Constructs a new ByteEntry.
         */
        public ByteEntry() {
        }

        private byte[] name = null;
        private Charset charset = null;
        private CodingErrorAction malformedInputAction = null;
        private CodingErrorAction unmappableCharacterAction = null;
        private String value = null;

        @Override
        public String toString() {
            return value;
        }

        private boolean matches(Charset charset, CodingErrorAction malformedInputAction,
                CodingErrorAction unmappableCharacterAction) {
            return Objects.equals(this.charset, charset) &&
                    Objects.equals(this.malformedInputAction, malformedInputAction) &&
                    Objects.equals(this.unmappableCharacterAction, unmappableCharacterAction);
        }

        /*
         * The bytes, the charset and the actions identify an entry, as they do when the cache is searched. The value
         * is the result of converting those bytes so it is not part of the key.
         */
        @Override
        public int hashCode() {
            return 31 * Arrays.hashCode(name) + Objects.hash(charset, malformedInputAction, unmappableCharacterAction);
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (obj == null) {
                return false;
            }
            if (getClass() != obj.getClass()) {
                return false;
            }
            ByteEntry other = (ByteEntry) obj;
            return Arrays.equals(name, other.name) &&
                    other.matches(charset, malformedInputAction, unmappableCharacterAction);
        }
    }


    // -------------------------------------------------- CharEntry Inner Class


    /**
     * Cache entry for char chunk to String mapping.
     */
    protected static class CharEntry {

        /**
         * Constructs a new CharEntry.
         */
        public CharEntry() {
        }

        private char[] name = null;
        private String value = null;

        @Override
        public String toString() {
            return value;
        }

        @Override
        public int hashCode() {
            return value.hashCode();
        }

        @Override
        public boolean equals(Object obj) {
            if (obj instanceof CharEntry) {
                return value.equals(((CharEntry) obj).value);
            }
            return false;
        }

    }


}
