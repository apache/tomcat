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
package org.apache.catalina.webresources;

import java.util.Comparator;
import java.util.Iterator;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

import org.apache.catalina.WebResource;
import org.apache.catalina.WebResourceRoot.CacheStrategy;
import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;
import org.apache.tomcat.util.res.StringManager;

/**
 * Cache for web resources managed by a StandardRoot.
 */
public class Cache {

    private static final Log log = LogFactory.getLog(Cache.class);
    /**
     * String manager for internationalized messages.
     */
    protected static final StringManager sm = StringManager.getManager(Cache.class);

    private static final long TARGET_FREE_PERCENT_GET = 5;
    private static final long TARGET_FREE_PERCENT_BACKGROUND = 10;

    // objectMaxSize must be < maxSize/20
    private static final int OBJECT_MAX_SIZE_FACTOR = 20;

    private final StandardRoot root;
    private final AtomicLong size = new AtomicLong(0);

    private long ttl = 5000;
    private long maxSize = 10 * 1024 * 1024;
    private int objectMaxSize = (int) maxSize / OBJECT_MAX_SIZE_FACTOR;
    private CacheStrategy cacheStrategy;

    private final LongAdder lookupCount = new LongAdder();
    private final LongAdder hitCount = new LongAdder();

    private final ConcurrentMap<String,CachedResource> resourceCache = new ConcurrentHashMap<>();

    // System.nanoTime() value before which no entry has expired, bar one added during the last scan; scans are skipped
    // until then. Initialised to a value in the past so that nothing is skipped until a scan has recorded a time.
    private volatile long noEvictionBefore = System.nanoTime();

    /**
     * Constructs a cache for the given root.
     *
     * @param root the standard root
     */
    public Cache(StandardRoot root) {
        this.root = root;
    }

    /**
     * Retrieves a single resource from the cache.
     *
     * @param path                    resource path
     * @param useClassLoaderResources whether to use class loader resources
     *
     * @return the web resource
     */
    protected WebResource getResource(String path, boolean useClassLoaderResources) {

        if (noCache(path)) {
            return root.getResourceInternal(path, useClassLoaderResources);
        }

        CacheStrategy strategy = getCacheStrategy();
        if (strategy != null) {
            if (strategy.noCache(path)) {
                return root.getResourceInternal(path, useClassLoaderResources);
            }
        }

        lookupCount.increment();

        CachedResource cacheEntry = resourceCache.get(path);

        if (cacheEntry != null && !cacheEntry.validateResource(useClassLoaderResources)) {
            removeCacheEntry(path);
            cacheEntry = null;
        }

        if (cacheEntry == null) {
            // Local copy to ensure consistency
            int objectMaxSizeBytes = getObjectMaxSizeBytes();
            CachedResource newCacheEntry =
                    new CachedResource(this, root, path, getTtl(), objectMaxSizeBytes, useClassLoaderResources);

            // Concurrent callers will end up with the same CachedResource
            // instance
            cacheEntry = resourceCache.putIfAbsent(path, newCacheEntry);

            if (cacheEntry == null) {
                // newCacheEntry was inserted into the cache - validate it
                cacheEntry = newCacheEntry;
                cacheEntry.validateResource(useClassLoaderResources);

                // Even if the resource content larger than objectMaxSizeBytes
                // there is still benefit in caching the resource metadata

                long delta = cacheEntry.getSize();
                long result = size.addAndGet(delta);
                if (log.isDebugEnabled()) {
                    log.debug(sm.getString("cache.sizeTracking.add", Long.toString(delta), cacheEntry, path,
                            Long.toString(result)));
                }

                if (size.get() > maxSize) {
                    long newSize = evictOnRequest();
                    if (newSize > maxSize) {
                        // Unable to create sufficient space for this resource
                        // Remove it from the cache
                        removeCacheEntry(path);
                        log.warn(sm.getString("cache.addFail", path, root.getContext().getName()));
                    }
                }
            } else {
                // Another thread added the entry to the cache
                if (cacheEntry.usesClassLoaderResources() != useClassLoaderResources) {
                    // Race condition adding cache entries with the same path
                    // but differing values for useClassLoaderResources.
                    // Cache only supports one entry per path with one value of
                    // useClassLoaderResources.
                    // Let the other thread "win" and add the resource to the
                    // cache. This thread will receive a cacheEntry instance
                    // that isn't added to the cache.
                    // There are assumptions here. They are:
                    // - refactoring the Cache to use a combined key of
                    // path+useClassLoaderResources adds unnecessary
                    // complexity
                    // - the race condition is rare (over the lifetime of an
                    // application)
                    // - it would be rare for an application to need to cache a
                    // resource for both values of useClassLoaderResources
                    cacheEntry = newCacheEntry;
                }
                // Make sure it is validated
                cacheEntry.validateResource(useClassLoaderResources);
            }
        } else {
            hitCount.increment();
        }

        return cacheEntry;
    }

    /**
     * Retrieves multiple resources from the cache.
     *
     * @param path                    resource path
     * @param useClassLoaderResources whether to use class loader resources
     *
     * @return the web resources
     */
    protected WebResource[] getResources(String path, boolean useClassLoaderResources) {
        lookupCount.increment();

        // Don't call noCache(path) since the class loader only caches
        // individual resources. Therefore, always cache collections here

        CachedResource cacheEntry = resourceCache.get(path);

        if (cacheEntry != null && !cacheEntry.validateResources(useClassLoaderResources)) {
            removeCacheEntry(path);
            cacheEntry = null;
        }

        if (cacheEntry == null) {
            // Local copy to ensure consistency
            int objectMaxSizeBytes = getObjectMaxSizeBytes();
            CachedResource newCacheEntry =
                    new CachedResource(this, root, path, getTtl(), objectMaxSizeBytes, useClassLoaderResources);

            // Concurrent callers will end up with the same CachedResource
            // instance
            cacheEntry = resourceCache.putIfAbsent(path, newCacheEntry);

            if (cacheEntry == null) {
                // newCacheEntry was inserted into the cache - validate it
                cacheEntry = newCacheEntry;
                cacheEntry.validateResources(useClassLoaderResources);

                // Content will not be cached but we still need metadata size
                long delta = cacheEntry.getSize();
                long result = size.addAndGet(delta);
                if (log.isDebugEnabled()) {
                    log.debug(sm.getString("cache.sizeTracking.add", Long.toString(delta), cacheEntry, path,
                            Long.toString(result)));
                }

                if (size.get() > maxSize) {
                    long newSize = evictOnRequest();
                    if (newSize > maxSize) {
                        // Unable to create sufficient space for this resource
                        // Remove it from the cache
                        removeCacheEntry(path);
                        log.warn(sm.getString("cache.addFail", path, root.getContext().getName()));
                    }
                }
            } else {
                // Another thread added the entry to the cache
                if (cacheEntry.usesClassLoaderResources() != useClassLoaderResources) {
                    // Race condition adding cache entries with the same path
                    // but differing values for useClassLoaderResources. As per
                    // getResource(), let the other thread "win" and keep the
                    // entry in the cache. This thread will use a cache entry
                    // instance that isn't added to the cache.
                    cacheEntry = newCacheEntry;
                }
                // Make sure it is validated
                cacheEntry.validateResources(useClassLoaderResources);
            }
        } else {
            hitCount.increment();
        }

        return cacheEntry.getWebResources();
    }

    /**
     * Performs background cache maintenance, evicting expired entries.
     */
    protected void backgroundProcess() {
        // Create an ordered set of all cached resources with the least recently
        // used first. This is a background process so we can afford to take the
        // time to order the elements first. The raw nanoTime based next check
        // times are only used for ordering here; the eviction decision itself
        // compares the elapsed time.
        TreeSet<CachedResource> orderedResources = new TreeSet<>(
                Comparator.comparingLong(CachedResource::getNextCheck).thenComparingLong(CachedResource::getUniqueId));
        orderedResources.addAll(resourceCache.values());

        Iterator<CachedResource> iter = orderedResources.iterator();

        long targetSize = maxSize * (100 - TARGET_FREE_PERCENT_BACKGROUND) / 100;
        long newSize = evict(targetSize, iter);

        if (newSize > targetSize) {
            log.info(sm.getString("cache.backgroundEvictFail", Long.valueOf(TARGET_FREE_PERCENT_BACKGROUND),
                    root.getContext().getName(), Long.valueOf(newSize / 1024)));
        }
    }

    private boolean noCache(String path) {
        // Don't cache classes. The class loader handles this.
        // Don't cache JARs. The ResourceSet handles this.
        return (path.endsWith(".class") &&
                (path.startsWith("/WEB-INF/classes/") || path.startsWith("/WEB-INF/lib/"))) ||
                (path.startsWith("/WEB-INF/lib/") && path.endsWith(".jar"));
    }

    private long evictOnRequest() {
        if (System.nanoTime() - noEvictionBefore < 0) {
            // No entry has expired since the last eviction removed every expired entry
            return size.get();
        }

        // Process resources unordered for speed. Trades cache efficiency (younger entries may be evicted before older
        // ones) for speed since this is on the critical path for request processing
        long targetSize = maxSize * (100 - TARGET_FREE_PERCENT_GET) / 100;
        return evict(targetSize, resourceCache.values().iterator());
    }

    private long evict(long targetSize, Iterator<CachedResource> iter) {

        long now = System.nanoTime();

        long newSize = size.get();
        long earliestNextCheck = 0;
        boolean entrySkipped = false;

        while (newSize > targetSize && iter.hasNext()) {
            CachedResource resource = iter.next();

            // Don't expire anything that has been checked within the TTL
            long nextCheck = resource.getNextCheck();
            if (nextCheck - now > 0) {
                // Compare with a subtraction as nanoTime() values may wrap
                if (!entrySkipped || nextCheck - earliestNextCheck < 0) {
                    earliestNextCheck = nextCheck;
                    entrySkipped = true;
                }
                continue;
            }

            // Remove the entry from the cache
            removeCacheEntry(resource.getWebappPath());

            newSize = size.get();
        }

        if (newSize > targetSize && entrySkipped) {
            // Every expired entry has been removed
            noEvictionBefore = earliestNextCheck;
        }

        return newSize;
    }

    void removeCacheEntry(String path) {
        // With concurrent calls for the same path, the entry is only removed
        // once and the cache size is only updated (if required) once.
        CachedResource cachedResource = resourceCache.remove(path);
        if (cachedResource != null) {
            long delta = cachedResource.getSize();
            long result = size.addAndGet(-delta);
            if (log.isDebugEnabled()) {
                log.debug(sm.getString("cache.sizeTracking.remove", Long.toString(delta), cachedResource, path,
                        Long.toString(result)));
            }
        }
    }

    /**
     * Returns the cache strategy.
     *
     * @return the cache strategy
     */
    public CacheStrategy getCacheStrategy() {
        return cacheStrategy;
    }

    /**
     * Sets the cache strategy.
     *
     * @param cacheStrategy the cache strategy
     */
    public void setCacheStrategy(CacheStrategy cacheStrategy) {
        this.cacheStrategy = cacheStrategy;
    }

    /**
     * Returns the time-to-live for cached entries.
     *
     * @return the TTL in milliseconds
     */
    public long getTtl() {
        return ttl;
    }

    /**
     * Sets the time-to-live for cached entries.
     *
     * @param ttl the TTL in milliseconds
     */
    public void setTtl(long ttl) {
        this.ttl = ttl;
        noEvictionBefore = System.nanoTime();
    }

    /**
     * Returns the maximum cache size in kilobytes.
     *
     * @return the maximum size in KB
     */
    public long getMaxSize() {
        // Internally bytes, externally kilobytes
        return maxSize / 1024;
    }

    /**
     * Sets the maximum cache size in kilobytes.
     *
     * @param maxSize the maximum size in KB
     */
    public void setMaxSize(long maxSize) {
        // Internally bytes, externally kilobytes
        this.maxSize = maxSize * 1024;
    }

    /**
     * Returns the total number of cache lookups.
     *
     * @return the lookup count
     */
    public long getLookupCount() {
        return lookupCount.sum();
    }

    /**
     * Returns the total number of cache hits.
     *
     * @return the hit count
     */
    public long getHitCount() {
        return hitCount.sum();
    }

    /**
     * Sets the maximum size of a single cached object in kilobytes.
     *
     * @param objectMaxSize the maximum object size in KB
     */
    public void setObjectMaxSize(int objectMaxSize) {
        if (objectMaxSize * 1024L > Integer.MAX_VALUE) {
            log.warn(sm.getString("cache.objectMaxSizeTooBigBytes", Integer.valueOf(objectMaxSize)));
            this.objectMaxSize = Integer.MAX_VALUE;
        } else {
            // Internally bytes, externally kilobytes
            this.objectMaxSize = objectMaxSize * 1024;
        }
    }

    /**
     * Returns the maximum size of a single cached object in kilobytes.
     *
     * @return the maximum object size in KB
     */
    public int getObjectMaxSize() {
        // Internally bytes, externally kilobytes
        return objectMaxSize / 1024;
    }

    /**
     * Returns the maximum size of a single cached object in bytes.
     *
     * @return the maximum object size in bytes
     */
    public int getObjectMaxSizeBytes() {
        return objectMaxSize;
    }

    void enforceObjectMaxSizeLimit() {
        long limit = maxSize / OBJECT_MAX_SIZE_FACTOR;
        if (limit > Integer.MAX_VALUE) {
            return;
        }
        if (objectMaxSize > limit) {
            log.warn(sm.getString("cache.objectMaxSizeTooBig", Integer.valueOf(objectMaxSize / 1024),
                    Integer.valueOf((int) limit / 1024)));
            objectMaxSize = (int) limit;
        }
    }

    /**
     * Clears all entries from the cache.
     */
    public void clear() {
        resourceCache.clear();
        size.set(0);
    }

    /**
     * Returns the current cache size in kilobytes.
     *
     * @return the current size in KB
     */
    public long getSize() {
        return size.get() / 1024;
    }
}
