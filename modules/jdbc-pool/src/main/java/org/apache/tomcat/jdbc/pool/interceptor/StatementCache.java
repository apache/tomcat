/* Licensed to the Apache Software Foundation (ASF) under one or more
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
package org.apache.tomcat.jdbc.pool.interceptor;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import javax.management.ObjectName;

import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;
import org.apache.tomcat.jdbc.pool.ConnectionPool;
import org.apache.tomcat.jdbc.pool.JdbcInterceptor;
import org.apache.tomcat.jdbc.pool.PoolProperties.InterceptorProperty;
import org.apache.tomcat.jdbc.pool.PoolUtilities;
import org.apache.tomcat.jdbc.pool.PooledConnection;
import org.apache.tomcat.jdbc.pool.ProxyConnection;
import org.apache.tomcat.jdbc.pool.jmx.JmxUtil;
import org.apache.tomcat.jdbc.pool.util.ExceptionUtils;
import org.apache.tomcat.jdbc.pool.util.MessageFactory;

/**
 * Interceptor that caches {@code PreparedStatement} and/or {@code CallableStatement} instances on a connection.
 * <p>
 * A cache hit is answered by this interceptor alone: the rest of the chain is not invoked for it, and a recycled
 * statement is restored to the properties the driver prepared it with. Interceptors listed after this one therefore do
 * not see reused statements. A {@link StatementFinalizer} beneath the cache would close a parked statement at
 * connection return, so it must be listed before the cache, and the cache otherwise refuses to park at all.
 * <p>
 * The properties a recycled statement is restored to are the ones it reported when it was prepared. A driver that
 * applies the query timeout to the session rather than to the statement reports, on every statement of the connection,
 * the timeout last set through any of them. H2 is the only driver known to do this. With such a driver a statement
 * prepared while a timeout the application set through another statement is in effect is restored to that timeout on
 * every recycle, which can keep it in effect on the connection after the application has finished with it. A statement
 * in the cache also takes on a timeout set through another statement, including the one the pool validates the
 * connection with, so {@link QueryTimeoutInterceptor} must then be listed before the cache. The drivers for Apache
 * Derby, HSQLDB, MariaDB, Microsoft SQL Server, MySQL, PostgreSQL and SQLite are known to keep the query timeout per
 * statement and are not affected.
 * <p>
 * With JMX enabled, a cache publishes an MBean below its connection's MBean. It is released when the connection goes
 * out of service (the chain teardown {@code reset(null, null)}), when the pool closes, or when the pool MBean is
 * deregistered - not on an ordinary return and re-borrow. A pool abandoned without closing keeps its registrations,
 * and through them the pool, its sessions and its driver class loader reachable.
 */
public class StatementCache extends StatementDecoratorInterceptor implements StatementCacheMBean {
    private static final Log log = LogFactory.getLog(StatementCache.class);
    /**
     * All statement types (prepared and callable).
     */
    protected static final String[] ALL_TYPES = new String[] { PREPARE_STATEMENT, PREPARE_CALL };
    /**
     * Callable statement type only.
     */
    protected static final String[] CALLABLE_TYPE = new String[] { PREPARE_CALL };
    /**
     * Prepared statement type only.
     */
    protected static final String[] PREPARED_TYPE = new String[] { PREPARE_STATEMENT };
    /**
     * No statement types.
     */
    protected static final String[] NO_TYPE = new String[] {};

    /**
     * Attribute key for storing the statement cache in connection attributes.
     */
    protected static final String STATEMENT_CACHE_ATTR = StatementCache.class.getName() + ".cache";

    private static final String SET_POOLABLE = "setPoolable";
    private static final String SET_CURSOR_NAME = "setCursorName";
    private static final String REGISTER_OUT_PARAMETER = "registerOutParameter";

    /**
     * State of the one look for a tracker beneath this interceptor: the chain has not been looked at yet.
     */
    private static final int TRACKER_UNCHECKED = 0;
    /**
     * State of the look: no tracker that closes parked statements sits beneath this interceptor.
     */
    private static final int TRACKER_NONE_BELOW = 1;
    /**
     * State of the look: such a tracker sits beneath this interceptor and statements must not be recycled.
     */
    private static final int TRACKER_BELOW = 2;

    /**
     * Default constructor.
     */
    public StatementCache() {
    }

    // Written during chain construction, before the connection publishes the
    // handler, and never changed afterwards.
    private boolean cachePrepared = true;
    private boolean cacheCallable = false;
    private int maxCacheSize = 50;
    // Re-armed on every borrow and read from management/close threads.
    private volatile PooledConnection pcon;
    private volatile String[] types;

    /**
     * The {@link ProxyConnection} at the tail of this interceptor's chain,
     * resolved once on first use. Only the tail's identity of the handle the
     * current borrow runs under can tell a cache hit of that borrow from one
     * left parked above this cache across a clean recycle (see
     * {@link #servesCurrentBorrow(Object)}).
     */
    private volatile ProxyConnection chainFence = null;

    private ObjectName oname = null;

    @Override
    public boolean isCachePrepared() {
        return cachePrepared;
    }

    @Override
    public boolean isCacheCallable() {
        return cacheCallable;
    }

    @Override
    public int getMaxCacheSize() {
        return maxCacheSize;
    }

    /**
     * Returns the statement types being cached.
     * <p>
     * A copy is returned because the arrays a cache matches against are shared
     * by every instance in the class loader; mutating the array behind the
     * accessor would change what every pool in the JVM caches, not just this
     * one. This is an extension accessor: the pool itself does not read it.
     *
     * @return array of statement type strings
     */
    public String[] getTypes() {
        String[] t = this.types;
        return t == null ? null : t.clone();
    }

    /**
     * The pool-wide count of statements parked in the caches of all
     * connections. Parked statements are physically open until the cache is
     * disposed, so this is not the number of statements ready to run.
     *
     * @return the count, or {@code -1} once this interceptor has been disposed
     *         and the pool-wide counter is gone
     */
    @Override
    public int getCacheSize() {
        AtomicInteger size = this.cacheSize;
        return size == null ? -1 : size.get();
    }

    @Override
    public void setProperties(Map<String, InterceptorProperty> properties) {
        super.setProperties(properties);
        warnUnknownProperties(properties, this::isKnownProperty, log, "statementCache.unknownProperty");
        InterceptorProperty p = properties.get("prepared");
        if (p != null) {
            warnInvalidBoolean(log, "prepared", p, cachePrepared);
            cachePrepared = p.getValueAsBoolean(cachePrepared);
        }
        p = properties.get("callable");
        if (p != null) {
            warnInvalidBoolean(log, "callable", p, cacheCallable);
            cacheCallable = p.getValueAsBoolean(cacheCallable);
        }
        p = properties.get("max");
        if (p != null) {
            warnInvalidInteger(log, "max", p, maxCacheSize);
            maxCacheSize = p.getValueAsInt(maxCacheSize);
        }
        if (cachePrepared && cacheCallable) {
            this.types = ALL_TYPES;
        } else if (cachePrepared) {
            this.types = PREPARED_TYPE;
        } else if (cacheCallable) {
            this.types = CALLABLE_TYPE;
        } else {
            this.types = NO_TYPE;
        }

    }

    /**
     * Whether this interceptor configuration reads the named property. {@code useEquals} belongs to the base class;
     * the rest are this interceptor's own names.
     *
     * @param name the property name to test
     *
     * @return {@code true} if the name configures this interceptor
     */
    protected boolean isKnownProperty(String name) {
        return "prepared".equals(name) || "callable".equals(name) || "max".equals(name)
                || "useEquals".equals(name);
    }

    private static final Map<ConnectionPool, AtomicInteger> cacheSizeMap =
            Collections.synchronizedMap(new WeakHashMap<ConnectionPool, AtomicInteger>());

    private volatile AtomicInteger cacheSize;

    /**
     * Whether {@link #disconnected(ConnectionPool, PooledConnection, boolean)} is purging this cache. A park that
     * observes it set refuses to cache; a park that inserted just as the purge started withdraws its own entry.
     */
    private volatile boolean draining;

    /**
     * Whether a tracker that closes its tracked statements at the connection return sits beneath this interceptor in
     * the chain. A {@link StatementFinalizer} below the cache tracks the driver's statement - its close-aware proxy is
     * reached only by a close that descends through the cache, and the close that parks a statement stops here - so a
     * parked statement, deliberately left open, would be closed by that tracker at the connection return out from
     * under a live cache entry, and the next hit would hand the borrower a closed statement. A park is refused when
     * this answers true, which leaves the close to the normal path; the safe order, in which the tracker sits above
     * the cache and tracks the cache handle that retires itself at the park, answers false and keeps caching. The
     * chain of an interceptor is fixed once built, so the first look settles the answer for the life of this
     * connection's chain; the state is settled by compare-and-set, so of two concurrent first parks exactly one
     * settles and reports, and the other re-reads the settled value.
     */
    private final AtomicInteger trackerBelow = new AtomicInteger(TRACKER_UNCHECKED);

    /**
     * Looks once down the chain below this interceptor for a statement tracker that would close a parked statement at
     * the connection return.
     *
     * @return true if such a tracker sits beneath this cache, in which case statements are not recycled
     */
    private boolean trackerBelow() {
        int state = trackerBelow.get();
        if (state == TRACKER_UNCHECKED) {
            boolean below = false;
            for (JdbcInterceptor i = getNext(); i != null; i = i.getNext()) {
                if (i instanceof StatementFinalizer) {
                    below = true;
                    break;
                }
            }
            if (trackerBelow.compareAndSet(TRACKER_UNCHECKED, below ? TRACKER_BELOW : TRACKER_NONE_BELOW)) {
                if (below) {
                    log.warn(MessageFactory.get("statementCache.trackerBeneathCache"));
                }
                return below;
            }
            state = trackerBelow.get();
        }
        return state == TRACKER_BELOW;
    }

    @Override
    public void poolStarted(ConnectionPool pool) {
        synchronized (cacheSizeMap) {
            if (!cacheSizeMap.containsKey(pool)) {
                cacheSizeMap.put(pool, new AtomicInteger(0));
            }
        }
        super.poolStarted(pool);
    }

    @Override
    public void poolClosed(ConnectionPool pool) {
        synchronized (cacheSizeMap) {
            cacheSizeMap.remove(pool);
        }
        super.poolClosed(pool);
    }

    @Override
    public void reset(ConnectionPool parent, PooledConnection con) {
        super.reset(parent, con);
        if (parent == null) {
            cacheSize = null;
            this.pcon = null;
            synchronized (this) {
                if (oname != null) {
                    JmxUtil.unregisterJmx(oname);
                    oname = null;
                }
            }
        } else {
            draining = false;
            synchronized (cacheSizeMap) {
                cacheSize = cacheSizeMap.get(parent);
                if (cacheSize == null) {
                    // A definition added to a running pool did not exist when
                    // its start registered the counter; create it on the first
                    // borrow that builds a chain for the definition.
                    cacheSize = new AtomicInteger(0);
                    cacheSizeMap.put(parent, cacheSize);
                }
            }
            this.pcon = con;
            if (!pcon.getAttributes().containsKey(STATEMENT_CACHE_ATTR)) {
                ConcurrentHashMap<CacheKey, CachedStatement> cache = new ConcurrentHashMap<>();
                pcon.getAttributes().put(STATEMENT_CACHE_ATTR, cache);
            }
            synchronized (this) {
                if (oname == null) {
                    String simpleName = getClass().getSimpleName();
                    if (simpleName.isEmpty()) {
                        // An anonymous subclass has no simple name; fall back
                        // to the base class's name so the JMX key is never
                        // empty.
                        simpleName = StatementCache.class.getSimpleName();
                    }
                    String keyprop = ",JdbcInterceptor=" + simpleName;
                    oname = JmxUtil.registerJmx(pcon.getObjectName(), keyprop, this);
                }
            }
        }
    }

    @Override
    public void unregisterMBean() {
        synchronized (this) {
            if (oname != null) {
                JmxUtil.unregisterJmx(oname);
                oname = null;
            }
        }
    }

    @Override
    public void disconnected(ConnectionPool parent, PooledConnection con, boolean finalizing) {
        @SuppressWarnings("unchecked")
        ConcurrentHashMap<CacheKey, CachedStatement> statements = (ConcurrentHashMap<CacheKey, CachedStatement>) con
                .getAttributes().get(STATEMENT_CACHE_ATTR);
        List<CachedStatement> toClose = null;
        // Every park is refused from here on. A park that read the flag
        // before this write and inserted during the walk withdraws its own
        // entry when it re-reads it, so sweeping until the map is empty closes
        // exactly the entries the purge owns. Each removal decrements the
        // counter once; closing runs after the sweep because it reaches the
        // driver.
        AtomicInteger size = cacheSize;
        draining = true;
        if (statements != null) {
            do {
                boolean removed = false;
                for (Map.Entry<CacheKey, CachedStatement> entry : statements.entrySet()) {
                    CachedStatement statement = entry.getValue();
                    if (statement != null && statements.remove(entry.getKey(), statement)) {
                        removed = true;
                        if (toClose == null) {
                            toClose = new ArrayList<>();
                        }
                        toClose.add(statement);
                        if (size != null) {
                            size.decrementAndGet();
                        }
                    }
                }
                if (!removed) {
                    // No entry could be removed by identity: the value under
                    // a key changed or the map is otherwise unable to make
                    // progress for this call. The purge owns every entry in
                    // the cache now, so take the remaining mappings and close
                    // what they hold rather than looping forever.
                    for (Map.Entry<CacheKey, CachedStatement> entry : statements.entrySet()) {
                        CachedStatement statement = statements.remove(entry.getKey());
                        if (statement != null) {
                            if (toClose == null) {
                                toClose = new ArrayList<>();
                            }
                            toClose.add(statement);
                            if (size != null) {
                                size.decrementAndGet();
                            }
                        }
                    }
                }
            } while (!statements.isEmpty());
        }
        if (toClose != null) {
            for (CachedStatement statement : toClose) {
                statement.forceClose();
            }
        }

        super.disconnected(parent, con, finalizing);
    }

    /**
     * Resolves, once, the proxy connection at the tail of the chain this
     * interceptor serves in. The chain wiring is fixed when it is built and an
     * interceptor instance belongs to exactly one chain, so the walk below
     * runs until the tail is found and then never again.
     *
     * @return the tail of the chain, or {@code null} if there is none
     */
    private ProxyConnection resolveChainFence() {
        ProxyConnection tail = chainFence;
        if (tail == null) {
            JdbcInterceptor link = this;
            while (link != null && !(link instanceof ProxyConnection)) {
                link = link.getNext();
            }
            if (link instanceof ProxyConnection) {
                tail = (ProxyConnection) link;
                chainFence = tail;
            }
        }
        return tail;
    }


    /**
     * Whether the calling handle is the handle of the borrow this cache is
     * currently armed for. A call that entered the chain during one borrow can
     * finish after that borrow has ended and after the pooled connection has
     * been handed to the next borrower; a cache hit must not be served to such
     * a call, because the hit answers above the tail's borrow fence and would
     * remove and re-bind the cached statement for a borrow that is over.
     *
     * @param proxy the connection handle the call arrived on
     *
     * @return true if the handle names the current borrow
     */
    private boolean servesCurrentBorrow(Object proxy) {
        ProxyConnection fence = resolveChainFence();
        return fence != null && proxy != null && proxy == fence.getBorrowHandle();
    }


    /**
     * Closes the given cached statement by forcing it to close.
     *
     * @param st the cached statement to close
     */
    public void closeStatement(CachedStatement st) {
        if (st == null) {
            return;
        }
        st.forceClose();
    }

    @Override
    protected Object createDecorator(Object proxy, Method method, Object[] args, Object statement,
            Constructor<?> constructor, String sql)
            throws InstantiationException, IllegalAccessException, InvocationTargetException {
        boolean process = process(this.types, method, false);
        if (process) {
            Object result = null;
            CachedStatement statementProxy = new CachedStatement((PreparedStatement) statement, sql);
            result = constructor.newInstance(new Object[] { statementProxy });
            statementProxy.setActualProxy(result);
            statementProxy.setConnection(proxy);
            statementProxy.setConstructor(constructor);
            statementProxy.setCacheKey(createCacheKey(method, args));
            return result;
        } else {
            return super.createDecorator(proxy, method, args, statement, constructor, sql);
        }
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        boolean process = process(this.types, method, false);
        if (process && args.length > 0 && args[0] instanceof String) {
            CachedStatement statement = isCached(method, args);
            if (statement != null && removeStatement(statement)) {
                if (!servesCurrentBorrow(proxy)) {
                    // The call that reached this hit belongs to a borrow that
                    // has already ended. The entry has been taken out of the
                    // cache for this call, so close it rather than handing a
                    // sealed per-borrow statement handle to the old caller;
                    // the next borrower must see a fresh prepare.
                    closeStatement(statement);
                    throw new SQLException(MessageFactory.get("statementCache.connectionClosedOrAbandoned"));
                }
                if (statement.getAssociatedConnection() != currentPhysicalConnection()) {
                    // The entry belongs to a connection that has been
                    // replaced (a statement close that raced a reconnect
                    // parked it after the disconnect purge ran). It is a
                    // statement of a dead connection: close it and prepare
                    // again rather than hand it to this borrower.
                    closeStatement(statement);
                    return super.invoke(proxy, method, args);
                }
                // The cached proxy carries the connection handle of the
                // borrower that closed the statement, which by now is a
                // disposed facade. Re-bind it to the borrower the proxy is
                // handed to, so that getConnection() on the reused statement
                // reports a live handle instead of the previous borrower's.
                statement.setConnection(proxy);
                return statement.getActualProxy();
            }
            // No entry, or another thread won the removal (a disconnect purge
            // closed it): prepare a fresh statement rather than hand out an
            // entry this call does not own.
            return super.invoke(proxy, method, args);
        } else {
            return super.invoke(proxy, method, args);
        }
    }

    /**
     * Checks if a statement for the given method and arguments is currently cached.
     *
     * @param method the SQL method (prepareStatement or prepareCall)
     * @param args   the method arguments
     *
     * @return the cached statement, or null if not cached
     */
    public CachedStatement isCached(Method method, Object[] args) {
        ConcurrentHashMap<CacheKey, CachedStatement> cache = getCache();
        if (cache == null) {
            return null;
        }
        CacheKey key = createCacheKey(method, args);
        if (key == null) {
            throw new IllegalArgumentException(MessageFactory.get("statementCache.nullKey"));
        }
        return cache.get(key);
    }

    /**
     * Caches the given statement proxy if there is room in the cache.
     * <p>
     * The insertion is atomic: of two statements closed concurrently under one key exactly one is parked, and the other
     * is refused as a duplicate - a park can never overwrite, and so can never orphan, a statement another close has
     * already parked. A proxy that is refused was never in the map, and the caller that receives {@code false} must
     * close the statement it offered.
     *
     * @param proxy the statement proxy to cache
     *
     * @return true if the statement was cached, false otherwise
     */
    public boolean cacheStatement(CachedStatement proxy) {
        if (draining) {
            return false;
        }
        // Capture both the map and the counter once. A disposal can null the
        // counter field while this park is in flight; the captured counter
        // object still has to receive the reservation withdrawal, and the
        // captured map still contains the entry to withdraw.
        ConcurrentHashMap<CacheKey, CachedStatement> cache = getCache();
        AtomicInteger size = cacheSize;
        if (cache == null || size == null) {
            return false;
        }
        boolean parked = cacheStatementInternal(cache, size, proxy);
        if (parked && (draining || cacheSize != size)) {
            // The purge may have started while this park was in flight, or the
            // cache may have been disposed. If the entry is still ours,
            // withdraw it and let the caller close it; if the purge already
            // removed it, the purge closes it.
            if (cache.remove(proxy.getCacheKey(), proxy)) {
                size.decrementAndGet();
                return false;
            }
            return true;
        }
        return parked;
    }

    private boolean cacheStatementInternal(ConcurrentHashMap<CacheKey, CachedStatement> cache, AtomicInteger size,
            CachedStatement proxy) {
        if (proxy.getCacheKey() == null) {
            return false;
        } else if (proxy.getAssociatedConnection() != currentPhysicalConnection()) {
            // The physical connection the statement was prepared on has
            // been replaced (typically a close that raced a
            // disconnect/reconnect, landing after the disconnected() purge
            // had already run). The statement belongs to a dead connection
            // and must not be parked in the cache of the new one.
            logLostAssociationOnce(proxy);
            return false;
        } else if (size.get() >= maxCacheSize) {
            return false;
        } else if (size.incrementAndGet() > maxCacheSize) {
            size.decrementAndGet();
            return false;
        }
        // Reserve the slot first and let the map itself arbitrate the
        // duplicate check: putIfAbsent makes the statement visible
        // atomically, so a second close racing in under the same key
        // either sees the parked statement and is refused, or parks its
        // own - it can no longer overwrite it. (The separate
        // containsKey/put pair this replaces let both racers pass the
        // check, counted both, and let the second put orphan the
        // statement the first one had parked.) Reserving before the
        // insert keeps the pool-wide count ahead of the map's visibility,
        // as increment-then-put already did, so retracting a reservation
        // never has to withdraw an entry that another thread can already
        // see, hand out, or close underneath.
        boolean parked = false;
        try {
            parked = cache.putIfAbsent(proxy.getCacheKey(), proxy) == null;
        } finally {
            if (!parked) {
                // The key was already taken, or the insert threw: this
                // statement is not in the map and never was. Undo exactly
                // the one increment this call made and let the caller
                // close it - nothing here can leak a slot or a statement.
                size.decrementAndGet();
            }
        }
        return parked;
    }

    /**
     * Removes the given statement from the cache. The removal is identity-aware: it only takes effect while the entry
     * under the statement's key still holds this very proxy, so a proxy that was never parked - or is no longer the
     * cached statement - cannot evict a different statement parked under an equal key.
     *
     * @param proxy the statement proxy to remove
     *
     * @return true if the statement was removed, false otherwise
     */
    public boolean removeStatement(CachedStatement proxy) {
        return removeStatementInternal(proxy);
    }

    private boolean removeStatementInternal(CachedStatement proxy) {
        ConcurrentHashMap<CacheKey, CachedStatement> cache = getCache();
        // The counter is read once for the same disposal window as in
        // cacheStatement: a disposal is answered like at the other entry
        // points, with false, because its disconnect purge has already walked
        // the entries and withdrew their slots while the fields were still
        // set. The counter object outlives the field's nulling, so the local
        // keeps it reachable for the decrement below.
        AtomicInteger size = cacheSize;
        if (cache == null || size == null) {
            return false;
        }
        if (cache.remove(proxy.getCacheKey(), proxy)) {
            size.decrementAndGet();
            return true;
        } else {
            return false;
        }
    }

    /**
     * Returns the physical connection behind the pooled connection this interceptor is bound to, or {@code null} if
     * there is none (yet).
     *
     * @return the current physical connection, or null
     */
    private Connection currentPhysicalConnection() {
        PooledConnection pCon = this.pcon;
        return pCon == null ? null : pCon.getConnection();
    }

    /**
     * Whether a reported connection is one of the handles the pool itself hands out - a proxy whose invocation
     * handler is a pool interceptor - rather than a physical connection. Only the pool's own handles are read this
     * way; an answer from anything else stays the statement's reported binding, so a driver that honestly names a
     * replaced (dead) session keeps refusing the park.
     *
     * @param reported the value reported as a statement's connection
     *
     * @return true if the value is one of the pool's own connection handles
     */
    private static boolean isPoolHandle(Connection reported) {
        return reported != null && Proxy.isProxyClass(reported.getClass())
                && Proxy.getInvocationHandler(reported) instanceof JdbcInterceptor;
    }

    /**
     * Set once the refusal of a park for a lost association has been logged for the pooled connection this
     * interceptor instance is bound to (the pool builds one chain, and so one interceptor instance, per pooled
     * connection), so the note appears once per connection and not once per refused statement. The claim is a
     * compare-and-set run under the debug guard, so of two refusals on concurrent closes exactly one logs, and
     * a refusal met while debug is off leaves the claim unspent for a later refusal to make after debug is
     * enabled.
     */
    private final AtomicBoolean associationLossLogged = new AtomicBoolean();

    /**
     * Renders SQL text for interpolation into a log message. JULI writes message text without newline escaping, and
     * SQL is application- and user-shaped data, so embedded CR/LF would forge additional log lines. They are replaced
     * by spaces, keeping the statement readable in the one line the log entry owns.
     * <p>
     * The text is not masked or truncated. This cache only reports SQL on a debug diagnostic, but SQL literals can
     * still carry application or credential data; enable debug logging for this interceptor only where that exposure
     * is acceptable.
     *
     * @param sql the SQL text, possibly null
     *
     * @return the text safe to interpolate into a log message
     */
    private static String sqlForLog(String sql) {
        if (sql == null) {
            return "null";
        }
        if (sql.indexOf('\r') < 0 && sql.indexOf('\n') < 0) {
            return sql;
        }
        return sql.replace('\r', ' ').replace('\n', ' ');
    }

    /**
     * Logs, at most once per connection, that a park was refused because the connection recorded for the statement
     * is not the current physical one. The usual cause is benign - a close racing a session replacement - but a
     * wrapper beneath this cache that answers the statement's {@code getConnection()} with a value this cache
     * cannot resolve to a physical session reaches this refusal for every statement it closes, and a cache that
     * never caches is worth one line of log.
     *
     * @param proxy the statement whose park was refused
     */
    private void logLostAssociationOnce(CachedStatement proxy) {
        // The debug guard runs first, so a refusal met while debug is off does
        // not spend the claim, and the compare-and-set runs second, so of the
        // refusals met while debug is on exactly one logs.
        if (log.isDebugEnabled() && associationLossLogged.compareAndSet(false, true)) {
            log.debug("Not caching statement [" + sqlForLog(proxy.getSql()) + "]: the connection recorded for it is "
                    + "not the current physical connection. Either the session was replaced while the "
                    + "statement was being closed, or an interceptor listed below "
                    + getClass().getSimpleName() + " answers the statement's getConnection() with a value "
                    + "that cannot be resolved to the physical session, which keeps every statement out "
                    + "of the cache.");
        }
    }

    /**
     * Returns the statement cache for the current pooled connection.
     *
     * @return the cache map, or null if the connection has been closed
     */
    protected ConcurrentHashMap<CacheKey, CachedStatement> getCache() {
        PooledConnection pCon = this.pcon;
        if (pCon == null) {
            if (log.isWarnEnabled()) {
                log.warn(MessageFactory.get("statementCache.connectionClosedOrAbandoned"));
            }
            return null;
        }
        @SuppressWarnings("unchecked")
        ConcurrentHashMap<CacheKey, CachedStatement> cache = (ConcurrentHashMap<CacheKey, CachedStatement>) pCon
                .getAttributes().get(STATEMENT_CACHE_ATTR);
        return cache;
    }

    @Override
    public int getCacheSizePerConnection() {
        // Answer a disposed or never set up binding quietly, as getCacheSize()
        // does: a JMX read can land in the disposal window, and a benign
        // monitoring call should not log.
        if (pcon == null) {
            return 0;
        }
        ConcurrentHashMap<CacheKey, CachedStatement> cache = getCache();
        if (cache == null) {
            return 0;
        }
        return cache.size();
    }

    /**
     * A getter of one initial statement property.
     */
    private interface StatementPropertyReader {
        int read() throws SQLException;
    }


    /**
     * Captures one statement property as the driver prepared it. A getter the driver does not support returns
     * {@code null}, so the recycle leaves that property untouched; a SQLException falls back to the JDBC default, as
     * before, so an application change is still cleared. Non-fatal throwables follow the module fatal-error policy and
     * are treated as an unavailable property.
     *
     * @param reader   the driver getter
     * @param fallback the JDBC default for the property
     *
     * @return the captured value, the fallback, or {@code null} when the property is unsupported or unavailable
     */
    private static Integer readInitialStatementProperty(StatementPropertyReader reader, int fallback) {
        try {
            return Integer.valueOf(reader.read());
        } catch (SQLFeatureNotSupportedException | UnsupportedOperationException | AbstractMethodError x) {
            // The driver does not support this property getter; leave the
            // property as the driver initialises it on recycle.
            return null;
        } catch (SQLException x) {
            // A driver that cannot report the property is restored to the JDBC
            // default, as before, so one failure does not discard the others.
            return Integer.valueOf(fallback);
        } catch (Throwable x) {
            ExceptionUtils.handleThrowable(ExceptionUtils.unwrapInvocationTargetException(x));
            return null;
        }
    }


    /**
     * Proxy for a cached prepared statement.
     */
    protected class CachedStatement extends StatementDecoratorInterceptor.StatementProxy<PreparedStatement> {
        /**
         * Cache key for this statement.
         */
        CacheKey key;
        /**
         * Whether this logical handle has started closing. The close that wins
         * the claim is the only one that may reset, park or physically close
         * the delegate. Other closes are repeated closes and must be no-ops.
         */
        private final AtomicBoolean closeStarted = new AtomicBoolean();
        /**
         * The physical connection this statement was prepared on. Cached statements are bound to the connection they
         * were prepared on; if the pooled connection is reconnected, the entries become stale and must neither be
         * cached nor handed out.
         */
        private final Connection associatedConnection;
        /**
         * Poolable hint set by the application. Tracked here as some drivers (e.g. H2) always return false from
         * {@code isPoolable()}.
         */
        private volatile boolean poolable = true;
        /**
         * Whether the application set a cursor name on this statement. A
         * cached statement must not hand a previous borrower's cursor name to
         * the next one, so a park clears it first; the flag avoids calling
         * {@code setCursorName(null)} on drivers that do not support cursor
         * names when the application never used one.
         */
        private volatile boolean cursorNameSet = false;
        /**
         * Whether the application registered a callable statement out
         * parameter. JDBC has no standard way to clear those registrations
         * (clearing parameters releases values, not registrations), so a
         * statement with any registered out parameter is closed rather than
         * parked. Reusing it could otherwise expose a stale registration to
         * the next borrower.
         */
        private volatile boolean outParametersRegistered = false;
        /**
         * Statement properties as the driver prepared them. A recycle restores these rather than zero, as a driver
         * may initialise them from connection properties.
         */
        private final Integer initialQueryTimeout;
        private final Integer initialMaxRows;
        private final Integer initialFetchSize;
        private final Integer initialMaxFieldSize;
        private final Integer initialFetchDirection;

        /**
         * Constructs a CachedStatement, recording the physical connection the statement was prepared on as the
         * answer of the statement itself (or, when that answer is not a physical connection the cache can read, of
         * the pool's own record of the session the prepare ran on).
         *
         * @param parent the parent prepared statement
         * @param sql    the SQL text
         */
        public CachedStatement(PreparedStatement parent, String sql) {
            super(parent, sql);
            associatedConnection = associatedConnectionOf(parent);
            initialQueryTimeout = readInitialStatementProperty(parent::getQueryTimeout, 0);
            initialMaxRows = readInitialStatementProperty(parent::getMaxRows, 0);
            initialFetchSize = readInitialStatementProperty(parent::getFetchSize, 0);
            initialMaxFieldSize = readInitialStatementProperty(parent::getMaxFieldSize, 0);
            initialFetchDirection = readInitialStatementProperty(parent::getFetchDirection, ResultSet.FETCH_FORWARD);
        }

        /**
         * Constructs a CachedStatement with an already determined binding to the physical connection the statement
         * was prepared on. {@link #closeInvoked()} parks through this constructor, carrying the binding that was
         * made when the statement was prepared down to the proxy that enters the cache: asking the delegate again
         * at park time would hand a wrapper beneath this cache another chance to answer with something that is not
         * the physical session, while the binding made at prepare time names the session the statement was really
         * prepared on and still lets a session replacement between the prepare and the park refuse it.
         *
         * @param parent   the parent prepared statement
         * @param sql      the SQL text
         * @param previous the statement being parked, which supplies the binding and the initial statement properties
         */
        CachedStatement(PreparedStatement parent, String sql, CachedStatement previous) {
            super(parent, sql);
            this.associatedConnection = previous.associatedConnection;
            this.initialQueryTimeout = previous.initialQueryTimeout;
            this.initialMaxRows = previous.initialMaxRows;
            this.initialFetchSize = previous.initialFetchSize;
            this.initialMaxFieldSize = previous.initialMaxFieldSize;
            this.initialFetchDirection = previous.initialFetchDirection;
        }

        /**
         * Resolves the physical connection a statement belongs to. The connection the driver reports for the
         * statement itself is authoritative; a wrapper listed beneath this cache may however intercept the call and
         * answer it with a pool handle rather than forward it to the driver, and a handle names no session of its
         * own - the physical session that sits behind the handle now, and behind the prepare of this very
         * statement, serves as the binding for that answer. Only when the driver will not answer does the pool's
         * own record of the current connection serve as the binding.
         *
         * @param statement the statement whose associated connection to determine
         *
         * @return the physical connection of the statement
         */
        private Connection associatedConnectionOf(PreparedStatement statement) {
            try {
                Connection reported = statement.getConnection();
                if (reported == currentPhysicalConnection()) {
                    return reported;
                }
                if (isPoolHandle(reported)) {
                    // A wrapper beneath the cache intercepted the call (the
                    // StatementDecoratorInterceptor answers it with the
                    // handle of the borrow, among others). The handle is
                    // this pooled connection's own, and the current borrow
                    // - on whose session this prepare ran - sits on its
                    // current physical connection: that session is the
                    // statement's binding.
                    return currentPhysicalConnection();
                }
                return reported;
            } catch (Throwable x) {
                ExceptionUtils.handleThrowable(ExceptionUtils.unwrapInvocationTargetException(x));
                return currentPhysicalConnection();
            }
        }

        /**
         * Returns the physical connection this statement was prepared on.
         *
         * @return the connection associated with the statement
         */
        public Connection getAssociatedConnection() {
            return associatedConnection;
        }

        @Override
        public void closeInvoked() throws SQLException {
            if (!closeStarted.compareAndSet(false, true)) {
                // The close that won the claim owns retirement of this handle.
                // In particular, do not create a second cache proxy for the
                // same physical statement or close its delegate again.
                return;
            }
            try {
                closeInvokedInternal();
            } finally {
                closed = true;
                this.delegate = null;
            }
        }

        private void closeInvokedInternal() throws SQLException {
            // Should we cache it. Read the counter once, as getCacheSize()
            // does: a disposal (reset(null, null) from a finalize or from an
            // abandoned or closed session) nulls the field, and a handle the
            // application kept through that window must still close through
            // the normal path. The sibling entry points tolerate a disposed
            // cache and answer false or null - some of them through the
            // warning in getCache(); this first read has to tolerate it the
            // same way rather than dereference the field.
            AtomicInteger size = cacheSize;
            boolean shouldClose = true;
            PreparedStatement delegate = getDelegate();
            if (delegate == null) {
                // A concurrent forceClose() already retired this handle; there
                // is nothing left to reset or park.
                return;
            }
            if (size != null && size.get() < maxCacheSize && !trackerBelow() && !outParametersRegistered) {
                // A tracker beneath this cache (see trackerBelow) would close a
                // parked statement at the connection return, so the park is
                // refused here and the close falls to the normal path below.
                // Cache a proxy so that we don't reuse the facade. The
                // binding to the physical session made at the prepare is
                // carried over to the parked proxy rather than the delegate
                // asked again: a wrapper beneath this cache would intercept
                // that second question too, while the prepare-time binding
                // still names the session the statement was prepared on for
                // the session check in cacheStatement.
                CachedStatement proxy = new CachedStatement(delegate, getSql(), this);
                proxy.setCacheKey(getCacheKey());
                try {
                    // Only cache if statement has been marked as poolable and not close on completion
                    if (poolable && !delegate.isCloseOnCompletion()) {
                        // Clear a cursor name the application installed before
                        // the statement is handed to another borrow.
                        if (cursorNameSet) {
                            delegate.setCursorName(null);
                        }
                        // Clear Resultset
                        ResultSet result = delegate.getResultSet();
                        if (result != null && !result.isClosed()) {
                            result.close();
                        }
                        // Clear parameter
                        delegate.clearParameters();
                        // Clear batch
                        delegate.clearBatch();
                        // Clear warnings
                        delegate.clearWarnings();
                        // Reset the JDBC 4.2 large variants when the initial max rows are known: they share state
                        // with the int ones restored below. A driver without them has no such state; a refusal
                        // leaves the recycle to the close path. When the max-rows getter was unsupported, leave both
                        // the large and int limits untouched rather than resetting the shared state to zero.
                        if (initialMaxRows != null) {
                            resetLargeStatementState(delegate);
                        }
                        // Restore the properties the driver reported; a property
                        // whose getter was unsupported or unavailable is left as
                        // the driver initialises the statement.
                        if (initialQueryTimeout != null) {
                            delegate.setQueryTimeout(initialQueryTimeout.intValue());
                        }
                        if (initialFetchDirection != null) {
                            delegate.setFetchDirection(initialFetchDirection.intValue());
                        }
                        if (initialMaxFieldSize != null) {
                            delegate.setMaxFieldSize(initialMaxFieldSize.intValue());
                        }
                        if (initialMaxRows != null) {
                            delegate.setMaxRows(initialMaxRows.intValue());
                        }
                        if (initialFetchSize != null) {
                            delegate.setFetchSize(initialFetchSize.intValue());
                        }
                        // Reset the escape processing
                        delegate.setEscapeProcessing(true);
                        // Create a new facade
                        Object actualProxy = getConstructor().newInstance(new Object[] { proxy });
                        proxy.setActualProxy(actualProxy);
                        proxy.setConnection(getConnection());
                        proxy.setConstructor(getConstructor());
                        if (cacheStatement(proxy)) {
                            shouldClose = false;
                        }
                    }
                } catch (Throwable x) {
                    // The throw always precedes the park attempt in the try
                    // above, so this proxy is not in the cache; the
                    // identity-aware removal is a no-op for it and leaves any
                    // other statement parked under the same key alone. A
                    // non-fatal Error is the same failed recycle as an
                    // unchecked exception: close the handle through the normal
                    // path instead of leaving it open and unretired. A proxy
                    // constructor may wrap a fatal error in an
                    // InvocationTargetException, so the fatal policy looks
                    // through that wrapper.
                    ExceptionUtils.handleThrowable(ExceptionUtils.unwrapInvocationTargetException(x));
                    removeStatement(proxy);
                    if (log.isDebugEnabled()) {
                        log.debug("Unable to recycle statement: " + sqlForLog(getSql()),
                                PoolUtilities.maskCredentials(x));
                    }
                }
            }
            if (shouldClose) {
                // The physical close belongs to the superclass, and so does the
                // retirement of this handle: a driver that refuses the close
                // throws from there and the application hears about it. The
                // statement never reached the cache in this branch, so nothing
                // here has to be unwound for it. The wrapper above retires the
                // handle on every exit, including a failed recycle.
                super.closeInvoked();
            }
        }

        /**
         * Resets the JDBC 4.2 large statement row limit. Drivers compiled before JDBC 4.2 may not implement the optional
         * method; such a driver has no large-limit state to reset, so an unsupported call is ignored. A driver that
         * implements the method and refuses the reset propagates the failure, causing this statement to be closed
         * rather than returned to the cache with an unknown limit.
         *
         * @param statement the statement whose large row limit to reset
         *
         * @throws SQLException if the driver refuses to reset a supported large row limit
         */
        private void resetLargeStatementState(PreparedStatement statement) throws SQLException {
            try {
                statement.setLargeMaxRows(0L);
            } catch (SQLFeatureNotSupportedException | UnsupportedOperationException | AbstractMethodError x) {
                // The driver does not support this optional JDBC 4.2 call;
                // there is no state to reset.
            }
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            Object result = super.invoke(proxy, method, args);
            if (compare(SET_POOLABLE, method)) {
                poolable = ((Boolean) args[0]).booleanValue();
            } else if (compare(SET_CURSOR_NAME, method)) {
                cursorNameSet = args != null && args.length > 0 && args[0] != null;
            } else if (compare(REGISTER_OUT_PARAMETER, method)) {
                outParametersRegistered = true;
            }
            return result;
        }

        /**
         * Forces immediate closure of this cached statement. No application waits on this close - the
         * pool is dropping the statement, from the purge that runs when a session is disconnected or
         * from a cache hit on an entry of a replaced session - so a driver that refuses it is logged
         * rather than thrown: the caller walks the cache, and one statement that will not close must
         * not keep the entries after it from being dropped as well.
         */
        public void forceClose() {
            if (!closeStarted.compareAndSet(false, true)) {
                // A normal close already owns this handle. It will either park
                // a replacement or close the delegate; a forced close must not
                // race it and close the delegate underneath that replacement.
                return;
            }
            try {
                removeStatement(this);
                super.closeInvoked();
            } catch (Throwable x) {
                // A non-fatal Error from the driver's close is a failed close
                // here, not a reason to abort the remainder of the purge.
                ExceptionUtils.handleThrowable(x);
                log.warn(MessageFactory.get("statementCache.unableToCloseDiscardedStatement", sqlForLog(getSql())),
                        PoolUtilities.maskCredentials(x));
            } finally {
                closed = true;
                this.delegate = null;
            }
        }

        /**
         * Returns the cache key for this statement.
         *
         * @return the cache key
         */
        public CacheKey getCacheKey() {
            return key;
        }

        /**
         * Sets the cache key for this statement.
         *
         * @param cacheKey the cache key
         */
        public void setCacheKey(CacheKey cacheKey) {
            key = cacheKey;
        }

    }

    /**
     * Creates a cache key from the given method and arguments.
     *
     * @param method the SQL method
     * @param args   the method arguments
     *
     * @return the cache key
     */
    protected CacheKey createCacheKey(Method method, Object[] args) {
        return createCacheKey(method.getName(), args);
    }

    /**
     * Creates a cache key from the given method name and arguments.
     *
     * @param methodName the SQL method name
     * @param args       the method arguments
     *
     * @return the cache key, or null if the method name doesn't match a cached type
     */
    protected CacheKey createCacheKey(String methodName, Object[] args) {
        CacheKey key = null;
        if (compare(PREPARE_STATEMENT, methodName)) {
            key = new CacheKey(PREPARE_STATEMENT, args);
        } else if (compare(PREPARE_CALL, methodName)) {
            key = new CacheKey(PREPARE_CALL, args);
        }
        return key;
    }


    private static final class CacheKey {
        private final String stmtType;
        private final Object[] args;

        /*
         * The key must be an immutable snapshot of the call it was made for.
         * It is built from the live argument array of the prepare call - the
         * outer Object[] allocated by the connection proxy for that call,
         * whose int[]/String[] elements (prepareStatement(String, int[]) and
         * prepareStatement(String, String[])) are the application's own
         * arrays - and the key built at creation time is the one that parks
         * the statement, living as long as the physical session. Storing
         * those arrays by reference would let a caller that reuses and
         * mutates one of them after the prepare move the parked entry's hash
         * bucket under the map, since hashCode() below re-computes
         * Arrays.deepHashCode over the live data: the entry becomes
         * unreachable to lookups while its statement stays open on the
         * session and its slot stays counted, each further drifted key
         * parking another such entry until the cache is full. So snapshot
         * everything the hash and the comparison descend into: the outer
         * array - per-call on the proxy path, but caller-owned through the
         * createCacheKey entry point - and every array element, one level
         * deep, which is as far as deepHashCode/deepEquals reach for the
         * arrays the prepare methods can carry, whose own elements are
         * immutable Strings or primitives. A null element is no array,
         * instanceof answers false for it, and it is stored and hashed as
         * it stands.
         */
        private CacheKey(String type, Object[] methodArgs) {
            stmtType = type;
            args = new Object[methodArgs.length];
            for (int i = 0; i < methodArgs.length; i++) {
                Object arg = methodArgs[i];
                if (arg instanceof int[]) {
                    arg = ((int[]) arg).clone();
                } else if (arg instanceof Object[]) {
                    arg = ((Object[]) arg).clone();
                }
                args[i] = arg;
            }
        }

        @Override
        public int hashCode() {
            final int prime = 31;
            int result = 1;
            result = prime * result + Arrays.deepHashCode(args);
            result = prime * result + ((stmtType == null) ? 0 : stmtType.hashCode());
            return result;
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
            CacheKey other = (CacheKey) obj;
            if (!Arrays.deepEquals(args, other.args)) {
                return false;
            }
            if (stmtType == null) {
                if (other.stmtType != null) {
                    return false;
                }
            } else if (!stmtType.equals(other.stmtType)) {
                return false;
            }
            return true;
        }
    }
}
