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
package org.apache.tomcat.jdbc.pool;


import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import javax.management.ObjectName;

import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;
import org.apache.tomcat.jdbc.pool.interceptor.ConnectionState;
import org.apache.tomcat.jdbc.pool.jmx.JmxUtil;
import org.apache.tomcat.jdbc.pool.util.ExceptionUtils;
import org.apache.tomcat.jdbc.pool.util.MessageFactory;

/**
 * Represents a pooled connection and holds a reference to the {@link java.sql.Connection} object
 */
public class PooledConnection implements PooledConnectionMBean {
    /**
     * Logger
     */
    private static final Log log = LogFactory.getLog(PooledConnection.class);

    /**
     * Attribute key for the username.
     */
    public static final String PROP_USER = PoolUtilities.PROP_USER;

    /**
     * Attribute key for the password.
     */
    public static final String PROP_PASSWORD = PoolUtilities.PROP_PASSWORD;

    /**
     * Validate when connection is borrowed flag
     */
    public static final int VALIDATE_BORROW = 1;
    /**
     * Validate when connection is returned flag
     */
    public static final int VALIDATE_RETURN = 2;
    /**
     * Validate when connection is idle flag
     */
    public static final int VALIDATE_IDLE = 3;
    /**
     * Validate when connection is initialized flag
     */
    public static final int VALIDATE_INIT = 4;
    /**
     * The properties for the connection pool
     */
    protected PoolConfiguration poolProperties;
    /**
     * The underlying database connection
     */
    private volatile java.sql.Connection connection;

    /**
     * If using a XAConnection underneath. On an XA session this is the pool's
     * {@link XABranchTracker} wrapper around the handle the data source returned.
     */
    protected volatile javax.sql.XAConnection xaConnection;
    /**
     * If using a ConnectionPoolDataSource underneath, this is the javax.sql.PooledConnection handle obtained from it.
     * Per the JDBC specification, closing the logical connection obtained from that handle does not close the physical
     * connection, so the handle itself must be kept in order to close the physical connection.
     */
    private volatile javax.sql.PooledConnection cpdsConnection;
    /**
     * When abandon traces are tracked, the borrow site of this connection: either a {@link StackTraceElement} array, the
     * formatted String it was turned into, or {@code null}. Formatting is deferred to {@link #getStackTrace()}.
     */
    private final AtomicReference<Object> abandonTrace = new AtomicReference<>();
    /**
     * Timestamp the connection was last 'touched' by the pool. Seeded at construction - itself a pool action - so a
     * connection that registers its MBean inside a successful connect() never publishes the epoch-0 initial value
     * before the pool's first setTimestamp() lands.
     */
    private volatile long timestamp = System.currentTimeMillis();
    /**
     * The same instant as {@link #timestamp}, measured with {@link System#nanoTime()}. The elapsed time checks that
     * decide suspect marking, abandonment and idle eviction measure from it, so they do not depend on the wall clock.
     */
    private volatile long timestampNanos = System.nanoTime();
    /**
     * Lock for this connection only
     */
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock(false);
    /**
     * Set to true if this connection has been discarded by the pool
     */
    private volatile boolean discarded = false;
    /**
     * Whether a statement has executed, or a row has been changed, since the transaction was last ended. A transaction
     * exists on the session only when auto-commit is off and work has been done in it; the state interceptor uses this
     * marker to decide whether a borrow must roll a pending transaction back, instead of paying a rollback round trip
     * on every borrow of a pool whose sessions run in manual commit mode. It is raised before the execution reaches
     * the driver, so a failed execution whose transaction state is unknown still forces the rollback. Ending
     * operations - {@code commit()}, {@code rollback()} without a savepoint and {@code setAutoCommit(true)} - clear it
     * once the driver accepted them; a validation that ends the transaction itself clears it the same way.
     */
    private volatile boolean transactionDirty = false;
    /**
     * The Timestamp when the last time the connect() method was called successfully
     */
    private volatile long lastConnected = -1;
    /**
     * The same instant as {@link #lastConnected}, measured with {@link System#nanoTime()}, or <code>null</code>
     * while this pooled connection has no physical session. The max age check measures from it, so it does not depend
     * on the wall clock.
     */
    private volatile Long lastConnectedNanos = null;
    /**
     * Timestamp of the last completed successful validation, used to keep track of validation intervals. Seeded with
     * the time this pooled connection was created, and reset to 0 when a new physical session is established: a
     * validation that completed on the session just replaced says nothing about the new one.
     */
    private volatile long lastValidated = System.currentTimeMillis();
    /**
     * The same instant as {@link #lastValidated}, measured with {@link System#nanoTime()}, or <code>null</code>
     * while the current session has not been validated. Used for the validation interval elapsed time check, which
     * must not depend on the wall clock.
     */
    private volatile Long lastValidatedNanos = Long.valueOf(System.nanoTime());
    /**
     * The parent
     */
    protected ConnectionPool parent;

    /**
     * The per-connection attribute map shared with the interceptor chain. Synchronized, because a late statement-cache
     * call from an ended borrow can read it while a reconnect stages credentials or the connect path writes a
     * statement-cache binding; it must also accept a null credential value.
     */
    private final Map<Object, Object> attributes = Collections.synchronizedMap(new HashMap<>());

    private volatile long connectionVersion = 0;

    private static final AtomicLong connectionIndex = new AtomicLong(0);

    /**
     * The JMX name this connection is registered under, or null while it is not registered. Written and cleared under
     * this connection's monitor (see {@link #createMBean()} and {@link #release()}), and read unlocked by
     * {@link #getObjectName()}, so the field is volatile.
     */
    private volatile ObjectName oname = null;

    /**
     * The first link of the interceptor chain built for this connection, cached so that the chain is not rebuilt on
     * every borrow. The cache holds the chain by ordinary strong references - a pooled connection keeps the interceptors
     * it was given alive with itself. The pool writes the chain at each borrow (see
     * {@link #setHandler(JdbcInterceptor)}) and clears it when the connection goes out of service.
     */
    private volatile JdbcInterceptor handler = null;

    private AtomicBoolean released = new AtomicBoolean(false);

    /**
     * Whether the borrow this pooled connection currently serves was counted in the pool's borrowed statistic and its
     * return is therefore still to be counted. The pool sets it at a counted hand-off and clears it when that return is
     * counted, so an internal setup that no caller receives is neither counted as a borrow nor as a return.
     */
    private volatile boolean borrowCounted = false;

    private volatile boolean suspect = false;

    private volatile java.sql.Driver driver = null;

    /**
     * The configured driver class name the cached driver was instantiated for. A live change of the
     * {@code driverClassName} property invalidates the cache, so a reconnect after the change uses the configured driver
     * rather than the one the connection was first built with.
     */
    private volatile String driverClass = null;

    /**
     * Constructor
     *
     * @param prop   - pool properties
     * @param parent - the parent connection pool
     */
    public PooledConnection(PoolConfiguration prop, ConnectionPool parent) {
        poolProperties = prop;
        this.parent = parent;
        connectionVersion = parent.getPoolVersion();
    }

    @Override
    public long getConnectionVersion() {
        return connectionVersion;
    }

    /**
     * @deprecated use {@link #shouldForceReconnect(String, String)} method kept since it was public, to avoid changing
     *                 interface.
     *
     * @param username The user name
     * @param password The password
     *
     * @return <code>true</code> if the pool does not need to reconnect
     */
    @Deprecated
    public boolean checkUser(String username, String password) {
        return !shouldForceReconnect(username, password);
    }

    /**
     * Returns true if we must force reconnect based on credentials passed in. Returns false if the
     * username/password has not changed since this connection was connected. This is a comparison only; the identity a
     * session is established with is written by the reconnect that follows the decision.
     *
     * @param username the username you wish to connect with, pass in null to accept the default username from
     *                     {@link PoolConfiguration#getUsername()}
     * @param password the password you wish to connect with, pass in null to accept the default username from
     *                     {@link org.apache.tomcat.jdbc.pool.PoolConfiguration#getPassword()}
     *
     * @return true if the pool must reconnect
     */
    public boolean shouldForceReconnect(String username, String password) {
        PoolConfiguration configuration = configuration();
        if (!configuration.isAlternateUsernameAllowed()) {
            // With alternate identities disallowed, the identity every session
            // must serve under is the pool's configured one.
            username = configuration.getUsername();
            password = configuration.getPassword();
        }

        if (username == null) {
            username = configuration.getUsername();
        }
        if (password == null) {
            password = configuration.getPassword();
        }

        String storedUsr = (String) getAttributes().get(PROP_USER);
        String storedPwd = (String) getAttributes().get(PROP_PASSWORD);

        boolean noChangeInCredentials = (username == null && storedUsr == null);
        noChangeInCredentials = (noChangeInCredentials || (username != null && username.equals(storedUsr)));

        noChangeInCredentials = noChangeInCredentials &&
                ((password == null && storedPwd == null) || (password != null && password.equals(storedPwd)));

        return !noChangeInCredentials;
    }

    /**
     * Connects the underlying connection to the database.
     *
     * @throws SQLException if the method {@link #release()} has been called.
     * @throws SQLException if driver instantiation fails
     * @throws SQLException if a call to {@link java.sql.Driver#connect(String, java.util.Properties)} fails.
     * @throws SQLException if default properties are configured and a call to
     *                          {@link java.sql.Connection#setAutoCommit(boolean)},
     *                          {@link java.sql.Connection#setCatalog(String)},
     *                          {@link java.sql.Connection#setTransactionIsolation(int)} or
     *                          {@link java.sql.Connection#setReadOnly(boolean)} fails.
     */
    public void connect() throws SQLException {
        connect(connectConfiguration());
    }


    /**
     * Applies configured connection state defaults to a freshly established physical session. Called at connect time
     * when no ConnectionState interceptor owns the defaults, and at init-time validation when a ConnectionState
     * interceptor is configured but init SQL runs before the first borrow.
     *
     * @param configuration the configuration generation supplying the defaults
     *
     * @throws SQLException if the driver refuses any configured default
     */
    private void applyConfiguredDefaults(PoolConfiguration configuration) throws SQLException {
        if (configuration.getDefaultTransactionIsolation() != DataSourceFactory.UNKNOWN_TRANSACTIONISOLATION) {
            connection.setTransactionIsolation(configuration.getDefaultTransactionIsolation());
        }
        if (configuration.getDefaultReadOnly() != null) {
            connection.setReadOnly(configuration.getDefaultReadOnly().booleanValue());
        }
        if (configuration.getDefaultAutoCommit() != null) {
            connection.setAutoCommit(configuration.getDefaultAutoCommit().booleanValue());
        }
        if (configuration.getDefaultCatalog() != null) {
            connection.setCatalog(configuration.getDefaultCatalog());
        }
    }

    /**
     * Connects using one configuration generation. The generation decides the data source or driver route, the URL and
     * driver properties, the default connection state, and the interceptor configuration used when no chain exists yet.
     * Callers that must pair credentials or other decisions with the connect use this overload so a concurrent live
     * reconfiguration cannot mix two generations in one attempt.
     *
     * @param configuration the configuration generation this connect reads
     *
     * @throws SQLException if the connection cannot be established
     */
    private void connect(PoolConfiguration configuration) throws SQLException {
        if (released.get()) {
            throw new SQLException(MessageFactory.get("pooledConnection.cannotReestablish"));
        }
        if (parent != null && parent.isClosed()) {
            throw new SQLException(MessageFactory.get("connectionPool.poolClosed"));
        }
        if (connection != null || xaConnection != null || cpdsConnection != null) {
            try {
                this.disconnect(false);
            } catch (Throwable x) {
                // A non-fatal Error from the previous session's teardown is
                // a failed disconnect, not a reason to abort the new
                // connection attempt.
                ExceptionUtils.handleThrowable(x);
                if (log.isDebugEnabled()) {
                    log.debug("Unable to disconnect previous connection.", PoolUtilities.maskCredentials(x));
                }
            }
        }
        // A reconnect starts a new session; the previous session's discard, set by its disconnect above, does
        // not apply to it. Clear it before the new session is established, under the monitor shared with
        // setDiscarded(), so a discard raised while that session is being connected is not overwritten when
        // connect() completes. A flag observed after the connect path is therefore a genuine discard of the
        // new session.
        synchronized (this) {
            this.discarded = false;
        }
        try {
            if (configuration.getDataSource() != null) {
                connectUsingDataSource(configuration);
            } else {
                connectUsingDriver(configuration);
            }

            // Set up the default state, unless we expect the interceptor to do it
            if (!hasConnectionStateInterceptor(configuration)) {
                applyConfiguredDefaults(configuration);
            }
            this.lastConnectedNanos = Long.valueOf(System.nanoTime());
            this.lastConnected = System.currentTimeMillis();
            // A new session starts with no transaction of a previous borrower on it.
            this.transactionDirty = false;
            // The validation timestamp belongs to the session that was just given
            // up: a new physical session must be due for its own validation, or a
            // recently validated predecessor lets the configured testOnBorrow /
            // testOnReturn policy skip the check on this one.
            this.lastValidated = 0;
            this.lastValidatedNanos = null;

            // The physical session is up: this is the point at which the
            // connection can publish itself below the pool's MBean. Tying that to
            // the first borrow instead left a connection the pool pre-created for
            // its initial size, or one that is simply never borrowed, counted in
            // the pool's size yet invisible to JMX for its whole life. This also
            // covers every reconnect; a connection that is already registered
            // keeps its registration across a reconnect, and createMBean() leaves
            // such a call alone by its own guards. With JMX disabled the pool has
            // no JMX object to register under, and the borrow path still calls the
            // registration unconditionally, so it is skipped here rather than
            // called only to do nothing.
            if (parent.getJmxPool() != null) {
                createMBean();
            }
            // A release may have won while the driver connect was in flight.
            // The release claim is taken under this monitor; check it after
            // the session has been installed so a connect that passed the
            // entry check cannot leave a live session behind in a released
            // object. The monitor is only held for the check, never across
            // the driver call.
            boolean releasedAfterConnect;
            boolean poolClosedAfterConnect;
            synchronized (this) {
                releasedAfterConnect = released.get();
                poolClosedAfterConnect = parent != null && parent.isClosed();
            }
            if (releasedAfterConnect || poolClosedAfterConnect) {
                disconnect(true);
                throw new SQLException(MessageFactory.get(releasedAfterConnect
                        ? "pooledConnection.cannotReestablish" : "connectionPool.poolClosed"));
            }
        } catch (Throwable x) {
            ExceptionUtils.handleThrowable(x);
            // The attempt did not establish the replacement session, or it failed after establishing it. Either
            // way the pooled connection no longer has a usable session to serve, and a discard raised while the
            // attempt was in flight must not be cleared by its failure path.
            synchronized (this) {
                if (!discarded) {
                    discarded = true;
                }
            }
            throw wrapConnectFailure(x);
        }
    }

    /**
     * The configuration the ordinary connection methods read. A connection the pool created holds the pool's live
     * configuration view; a connection constructed directly around a caller's configuration reads that configuration.
     *
     * @return the configuration for the current operation
     */
    private PoolConfiguration configuration() {
        return poolProperties;
    }

    /**
     * The configuration one connect decision reads.
     * <p>
     * A connection the pool created holds the pool's live configuration view; for it, the immutable snapshot behind
     * the view is used, so one connect reads one generation. A connection constructed directly around a caller's
     * configuration keeps reading that configuration, which is what the standalone and test uses of this class
     * expect.
     *
     * @return the configuration snapshot for the current connect
     */
    private PoolConfiguration connectConfiguration() {
        if (parent != null && poolProperties == parent.getPoolProperties()) {
            return parent.getCurrentConfiguration();
        }
        return poolProperties;
    }

    /**
     * Returns <code>true</code> if the configured interceptor chain contains the {@link ConnectionState} interceptor
     * or a subclass of it, which applies the configured default connection state itself every time the connection is
     * borrowed.
     *
     * <p>The interceptor is recognized by its resolved class rather than by its name in the configuration string:
     * the documented short name resolves to the same class as the fully qualified name, a subclass inherits the job
     * whatever it is named, and an interceptor merely named after the state interceptor does not do its job.</p>
     *
     * @return <code>true</code> if a {@link ConnectionState} interceptor is configured
     */
    private boolean hasConnectionStateInterceptor() {
        return hasConnectionStateInterceptor(configuration());
    }


    /**
     * Whether the given configuration generation supplies a {@link ConnectionState} interceptor for a connection whose
     * chain has not been built yet, or the cached chain itself contains one. The cached chain is authoritative once it
     * exists: a live interceptor change only affects chains built later, so a connection with a cached chain that lacks
     * ConnectionState must keep applying the defaults at reconnect even when the current configuration now lists the
     * interceptor.
     *
     * @param configuration the configuration generation this decision reads
     *
     * @return {@code true} when a {@link ConnectionState} interceptor is configured
     */
    private boolean hasConnectionStateInterceptor(PoolConfiguration configuration) {
        JdbcInterceptor interceptor = handler;
        if (interceptor != null) {
            while (interceptor != null) {
                if (interceptor instanceof ConnectionState) {
                    return true;
                }
                interceptor = interceptor.getNext();
            }
            return false;
        }
        // A connection with no chain yet will build one from this
        // configuration generation during setup.
        for (PoolProperties.InterceptorDefinition definition : configuration.getJdbcInterceptorsAsArray()) {
            try {
                if (ConnectionState.class.isAssignableFrom(definition.getInterceptorClass())) {
                    return true;
                }
            } catch (ClassNotFoundException e) {
                // An interceptor whose class cannot be loaded can never join the chain, so this definition cannot be
                // the state interceptor; fall through to the next one.
            }
        }
        return false;
    }

    /**
     * Returns a credential staged in the attribute map, or stores and returns the configured value when the attribute
     * is absent. A present entry is authoritative even when its value is null; only the absence of the key falls back
     * to the configuration.
     *
     * @param key            the attribute key
     * @param configuredValue the configuration value to stage when the attribute is absent
     *
     * @return the staged or configured credential
     */
    private String attributeOrConfiguredCredential(String key, String configuredValue) {
        Map<Object, Object> attributes = getAttributes();
        if (attributes.containsKey(key)) {
            return (String) attributes.get(key);
        }
        attributes.put(key, configuredValue);
        return configuredValue;
    }


    /**
     * Connects using the configured DataSource.
     *
     * @throws SQLException if unable to obtain a connection from the DataSource
     */
    protected void connectUsingDataSource() throws SQLException {
        connectUsingDataSource(connectConfiguration());
    }

    /**
     * Connects using the DataSource held by the given configuration generation.
     *
     * @param configuration the configuration generation this connect reads
     *
     * @throws SQLException if unable to obtain a connection from the DataSource
     */
    protected void connectUsingDataSource(PoolConfiguration configuration) throws SQLException {
        String usr;
        String pwd;
        // A caller-supplied configuration is still mutable and its credential
        // setters publish the field and its database-properties entry together
        // under its monitor; take the pair under that monitor. The pool's own
        // snapshot is immutable, so the same block only makes the read atomic
        // for a custom configuration.
        synchronized (configuration) {
            usr = attributeOrConfiguredCredential(PROP_USER, configuration.getUsername());
            pwd = attributeOrConfiguredCredential(PROP_PASSWORD, configuration.getPassword());
        }
        Object dataSource = configuration.getDataSource();
        if (dataSource instanceof javax.sql.XADataSource) {
            javax.sql.XADataSource xds = (javax.sql.XADataSource) dataSource;
            javax.sql.XAConnection pooled = (usr != null || pwd != null) ? xds.getXAConnection(usr, pwd)
                    : xds.getXAConnection();
            if (pooled == null) {
                // A provider must return a handle or throw. Do not dereference
                // the null and turn the contract violation into an unrelated
                // NullPointerException in the connection's diagnostic.
                throw new SQLException(MessageFactory.get(
                        "pooledConnection.xaDataSourceNullHandle", objectIdentity(xds)));
            }
            // Keep the handle before obtaining the logical connection: the
            // physical connection is only closed when the handle is closed,
            // so losing the handle here would leak the physical connection.
            xaConnection = pooled;
            Throwable failure = null;
            try {
                connection = pooled.getConnection();
            } catch (Throwable t) {
                ExceptionUtils.handleThrowable(t);
                failure = t;
            }
            if (connection == null && failure == null) {
                // Contract-violating provider: a handle without a logical
                // connection is of no use either.
                failure = new SQLException(
                        MessageFactory.get("pooledConnection.xaDataSourceNullConnection", objectIdentity(xds)));
            }
            if (failure != null) {
                // Do not strand the handle if the logical connection
                // could not be obtained, whatever the provider failed with.
                boolean closed = false;
                try {
                    pooled.close();
                    closed = true;
                } catch (Throwable closeX) {
                    ExceptionUtils.handleThrowable(closeX);
                    if (closeX != failure) {
                        failure.addSuppressed(closeX);
                    }
                }
                if (closed) {
                    xaConnection = null;
                }
                connection = null;
                throw wrapConnectFailure(failure);
            }
            // Once the session is fully established, hand out the pool's
            // wrapper rather than the driver's handle: it tracks the
            // transaction branches started through this session, so a return
            // can tell whether its borrower is leaving a branch behind (see
            // hasUnresolvedXaBranches()). The connect above holds the driver's
            // handle directly, and the wrapper below only delegates - a close
            // through the field still physically closes the session.
            xaConnection = new XABranchTracker(pooled);
        } else if (dataSource instanceof javax.sql.DataSource) {
            javax.sql.DataSource ds = (javax.sql.DataSource) dataSource;
            if (usr != null || pwd != null) {
                connection = ds.getConnection(usr, pwd);
            } else {
                connection = ds.getConnection();
            }
            if (connection == null) {
                // The DataSource contract allows getConnection to return null
                // when no connection can be provided; keeping that null would
                // surface later as a misleading validation failure, or as a
                // null pointer when the default connection state is applied.
                throw new SQLException(MessageFactory.get("pooledConnection.dataSourceNullConnection",
                        objectIdentity(ds)));
            }
        } else if (dataSource instanceof javax.sql.ConnectionPoolDataSource) {
            javax.sql.ConnectionPoolDataSource ds = (javax.sql.ConnectionPoolDataSource) dataSource;
            javax.sql.PooledConnection pooled = (usr != null || pwd != null) ? ds.getPooledConnection(usr, pwd)
                    : ds.getPooledConnection();
            if (pooled == null) {
                // A provider must return a handle or throw; fail cleanly
                // rather than dereferencing the missing handle.
                throw new SQLException(MessageFactory.get(
                        "pooledConnection.connectionPoolDataSourceNullHandle", objectIdentity(ds)));
            }
            // Keep the handle before obtaining the logical connection: the
            // physical connection is only closed when the handle is closed,
            // so losing the handle here would leak the physical connection.
            cpdsConnection = pooled;
            Throwable failure = null;
            try {
                connection = pooled.getConnection();
            } catch (Throwable t) {
                ExceptionUtils.handleThrowable(t);
                failure = t;
            }
            if (connection == null && failure == null) {
                // Contract-violating provider: a handle without a logical
                // connection is of no use either.
                failure = new SQLException(
                        MessageFactory.get("pooledConnection.connectionPoolDataSourceNullConnection",
                                objectIdentity(ds)));
            }
            if (failure != null) {
                // Do not strand the handle if the logical connection
                // could not be obtained, whatever the provider failed with.
                boolean closed = false;
                try {
                    pooled.close();
                    closed = true;
                } catch (Throwable closeX) {
                    ExceptionUtils.handleThrowable(closeX);
                    if (closeX != failure) {
                        failure.addSuppressed(closeX);
                    }
                }
                if (closed) {
                    cpdsConnection = null;
                }
                connection = null;
                throw wrapConnectFailure(failure);
            }
        } else {
            throw new SQLException(MessageFactory.get("pooledConnection.unknownDataSource",
                    (dataSource != null ? dataSource.getClass() : "null")));
        }
    }

    /**
     * The diagnostic identity of a third-party object - a data source, driver or other provider handle: its class and
     * identity hash, never its {@code toString()}, which may carry the configured URL, user name or credentials.
     *
     * @param object the object, possibly {@code null}
     *
     * @return the identity text
     */
    private static String objectIdentity(Object object) {
        return object == null ? "null" : object.getClass().getName() + "@" +
                Integer.toHexString(System.identityHashCode(object));
    }

    /**
     * Connects using the configured JDBC Driver class.
     *
     * @throws SQLException if unable to instantiate the driver or obtain a connection
     */
    protected void connectUsingDriver() throws SQLException {
        connectUsingDriver(connectConfiguration());
    }

    /**
     * Connects using the JDBC Driver class held by the given configuration generation.
     *
     * @param configuration the configuration generation this connect reads
     *
     * @throws SQLException if unable to instantiate the driver or obtain a connection
     */
    protected void connectUsingDriver(PoolConfiguration configuration) throws SQLException {
        String configuredDriver = configuration.getDriverClassName();
        try {
            if (driver != null && !Objects.equals(driverClass, configuredDriver)) {
                // The configuration named a different driver since this
                // connection cached one. Reconnect with the configured
                // driver, not with the one the first session was built with.
                driver = null;
                driverClass = null;
            }
            if (driver == null) {
                if (configuredDriver == null) {
                    // Rely on DriverManager
                    if (log.isDebugEnabled()) {
                        log.debug("No driverClassName is configured so the driver will be located by DriverManager.");
                    }
                } else {
                    if (log.isDebugEnabled()) {
                        // The dump of the configuration masks this URL (see
                        // PoolProperties#maskCredentials), and a DEBUG level
                        // is a standard support step, so a URL that carries
                        // its credential inline must reach this line masked
                        // as well - the driver is handed the real URL below.
                        log.debug("Instantiating driver using class: " +
                                PoolUtilities.maskAndFlatten(configuredDriver) +
                                " [url=" + PoolUtilities.maskAndFlatten(configuration.getUrl()) + "]");
                    }
                    driver = (java.sql.Driver) ClassLoaderUtil.loadClass(configuredDriver,
                            PooledConnection.class.getClassLoader(), Thread.currentThread().getContextClassLoader())
                            .getConstructor().newInstance();
                    driverClass = configuredDriver;
                }
            }
        } catch (Exception cn) {
            if (log.isDebugEnabled()) {
                log.debug("Unable to instantiate JDBC driver.", PoolUtilities.maskCredentials(cn));
            }
            SQLException ex = new SQLException(cn.getMessage());
            ex.initCause(cn);
            throw ex;
        }
        String driverURL = configuration.getUrl();
        String usr;
        String pwd;
        // A null database-properties collection becomes an empty one: the URL
        // and credentials are enough for the driver. The configured
        // connectionProperties string is a source of driver properties in its
        // own right and must still reach the driver, so it is parsed here when
        // there is no collection to hold its pairs; the string and the null
        // collection are read under the same monitor, so the driver cannot
        // receive a torn mix of two configurations. The credential fields and
        // the database-properties collection are published together under that
        // monitor, which is their snapshot boundary, so the credentials are
        // read there as well: a rotation that lands between an unlocked field
        // read and the copy would otherwise be undone by overlaying the
        // superseded value on the new collection. The pool's own configuration
        // is an immutable snapshot, so for it this block only makes the read
        // atomic for a direct caller's mutable configuration.
        Properties properties;
        boolean clearedUsername = false;
        boolean clearedPassword = false;
        synchronized (configuration) {
            Properties dbProperties = configuration.getDbProperties();
            if (dbProperties == null) {
                try {
                    properties = PoolProperties.getProperties(
                            configuration.getConnectionProperties(), new Properties());
                } catch (RuntimeException x) {
                    SQLException ex = new SQLException(
                            MessageFactory.get("pooledConnection.invalidConnectionProperties"));
                    ex.initCause(x);
                    throw ex;
                }
                if (configuration instanceof PoolProperties) {
                    // The string is the only place a credential can now come
                    // from, so an explicit clear has to be applied to the parse
                    // rather than to a collection that does not exist.
                    PoolProperties poolProperties = (PoolProperties) configuration;
                    clearedUsername = poolProperties.isUsernameCleared();
                    clearedPassword = poolProperties.isPasswordCleared();
                }
            } else {
                properties = PoolUtilities.clone(dbProperties);
            }
            usr = attributeOrConfiguredCredential(PROP_USER, configuration.getUsername());
            pwd = attributeOrConfiguredCredential(PROP_PASSWORD, configuration.getPassword());
        }
        // The overlay is the credential setters' every-spelling rule at the
        // last boundary: while a credential field is set its value replaces
        // every spelling of the key, so a superseded pass, pwd, passwd, PASSWORD or
        // USER entry in the live collection cannot reach the driver next to
        // the canonical one. With the field unset nothing is removed: the
        // entry in the collection is then the one the driver gets, as
        // documented. The one exception is a credential explicitly cleared by
        // a setter while there was no collection to remove it from: the parsed
        // connectionProperties string is the remaining source of the
        // superseded value and must be stripped as well.
        if (usr != null) {
            PoolUtilities.removeUsernameKeys(properties);
            properties.setProperty(PROP_USER, usr);
        } else if (clearedUsername) {
            PoolUtilities.removeUsernameKeys(properties);
        }
        if (pwd != null) {
            PoolUtilities.removeCredentialKeys(properties);
            properties.setProperty(PROP_PASSWORD, pwd);
        } else if (clearedPassword) {
            PoolUtilities.removeCredentialKeys(properties);
        }

        try {
            if (driver == null) {
                connection = DriverManager.getConnection(driverURL, properties);
            } else {
                connection = driver.connect(driverURL, properties);
            }
        } catch (Exception x) {
            if (log.isDebugEnabled()) {
                // The driver's message is credential-bearing on the very
                // failure this line exists to diagnose, so it is masked and
                // logged without the raw exception.
                log.debug("Unable to connect to database. " + x.getClass().getName() + ": " +
                        PoolUtilities.maskAndFlatten(x.getMessage()));
            }
            // Read the pool's JMX object only once: close() gives it up
            // concurrently, and a second read can observe the null the first
            // one did not
            org.apache.tomcat.jdbc.pool.jmx.ConnectionPool jmx = parent.getJmxPool();
            if (jmx != null) {
                jmx.notify(org.apache.tomcat.jdbc.pool.jmx.ConnectionPool.NOTIFY_CONNECT,
                        ConnectionPool.getStackTrace(x));
            }
            if (x instanceof SQLException) {
                throw (SQLException) x;
            } else {
                SQLException ex = new SQLException(x.getMessage());
                ex.initCause(x);
                throw ex;
            }
        }
        if (connection == null) {
            // A driver declining the URL is the persistent-misconfiguration
            // case: this message leaves connect() as the borrow's own
            // SQLException and is logged as the pool's failure on every
            // attempt, at the default log level. It carries the pool's own
            // words, so it carries the URL masked - the way the dump and the
            // debug line above do; the driver's identity and the rest of the
            // URL stay readable.
            throw new SQLException(MessageFactory.get("pooledConnection.driverReturnedNull",
                    objectIdentity(driver), PoolProperties.maskCredentials(driverURL)));
        }
    }

    /**
     * @return true if connect() was called successfully and disconnect has not yet been called
     */
    @Override
    public boolean isInitialized() {
        return connection != null;
    }

    /**
     * Returns true if the connection has been connected more than {@link PoolConfiguration#getMaxAge()} milliseconds.
     * false otherwise. When a max age is configured, a connection that currently has no physical session - see
     * {@link #getLastConnected()} - also returns true, as a session that is not connected is never young enough to
     * keep; without a configured max age this method always returns false.
     *
     * @return Returns true if the connection has been connected more than {@link PoolConfiguration#getMaxAge()}
     *             milliseconds. false otherwise.
     */
    @Override
    public boolean isMaxAgeExpired() {
        // Read the configured value once: a concurrent live change between a
        // guard read and a calculation read would make the expiry decision
        // describe a configuration that never existed.
        long maxAge = getPoolProperties().getMaxAge();
        if (maxAge > 0) {
            // Measured on the monotonic clock. A connection without a session has no connect time and is never young
            // enough to keep
            Long lastConnectedNanos = this.lastConnectedNanos;
            return lastConnectedNanos == null ||
                    (System.nanoTime() - lastConnectedNanos.longValue()) > TimeUnit.MILLISECONDS.toNanos(maxAge);
        } else {
            return false;
        }
    }

    /**
     * Issues a call to {@link #disconnect(boolean)} with the argument false followed by a call to {@link #connect()}
     *
     * @throws SQLException if the call to {@link #connect()} fails.
     */
    public void reconnect() throws SQLException {
        this.disconnect(false);
        this.connect();
    }

    /**
     * Re-establishes this connection under the credentials handed in, giving up the session it currently holds only
     * once a session established under those credentials has been opened. Unlike {@link #reconnect()}, a refused
     * credential change therefore leaves the healthy session in place. The staged credentials are restored if the
     * attempt fails.
     *
     * @param username the username to re-establish the connection with, pass in null to accept the default username
     *                     from {@link PoolConfiguration#getUsername()}
     * @param password the password to re-establish the connection with, pass in null to accept the default password
     *                     from {@link PoolConfiguration#getPassword()}
     *
     * @throws SQLException if the database refused the credentials or a session under them could not be established.
     *                         This connection then still holds the session, and carries the credentials, it held
     *                         before the call.
     */
    public void reconnectWith(String username, String password) throws SQLException {
        // The credentials staged here are consumed by the connect this method
        // performs immediately afterwards, so they must come from the same
        // configuration generation that connect reads for the URL and driver
        // properties. Reading the live view here would let a credential write
        // that has not been published yet be paired with the older generation.
        PoolConfiguration configuration = connectConfiguration();
        if (username == null) {
            username = configuration.getUsername();
        }
        if (password == null) {
            password = configuration.getPassword();
        }

        // The state a refused attempt has to hand back: the session this
        // connection is serving and the identity that session was opened
        // with. Capture and detach it under the same monitor as the release
        // claim, so a release that arrives after this block cannot close the
        // served session from underneath the attempt; a release that arrived
        // before the block owns the session and this attempt refuses without
        // touching it.
        java.sql.Connection served;
        javax.sql.XAConnection servedXa;
        javax.sql.PooledConnection servedCpds;
        long servedLastConnected;
        Long servedLastConnectedNanos;
        long servedLastValidated;
        Long servedLastValidatedNanos;
        boolean servedDiscarded;
        Map<Object, Object> sessionAttributes = getAttributes();
        boolean hadUser;
        Object servedUser;
        boolean hadPassword;
        Object servedPassword;
        boolean stagedServed;
        synchronized (this) {
            if (released.get()) {
                throw new SQLException(MessageFactory.get("pooledConnection.cannotReestablish"));
            }
            served = connection;
            servedXa = xaConnection;
            servedCpds = cpdsConnection;
            servedLastConnected = lastConnected;
            servedLastConnectedNanos = lastConnectedNanos;
            servedLastValidated = lastValidated;
            servedLastValidatedNanos = lastValidatedNanos;
            servedDiscarded = discarded;
            hadUser = sessionAttributes.containsKey(PROP_USER);
            servedUser = sessionAttributes.get(PROP_USER);
            hadPassword = sessionAttributes.containsKey(PROP_PASSWORD);
            servedPassword = sessionAttributes.get(PROP_PASSWORD);
            stagedServed = served != null || servedXa != null || servedCpds != null;
            // Set the session being replaced out of reach of the connect
            // below, which closes any session it finds before it opens the new
            // one. This one has to stay open until the attempt that replaces it
            // is known to have succeeded. The connected timestamp goes with it:
            // while the fields read null, the published LastConnected must read
            // -1 like in every other no-session state, as the per-connection
            // MBean stays registered across this window.
            connection = null;
            xaConnection = null;
            cpdsConnection = null;
            lastConnected = -1;
            lastConnectedNanos = null;
            // The validation timestamp belongs to the session being replaced too. Clear it with the other
            // session fields so the per-connection MBean, which stays registered across this window, does
            // not report a timestamp for a session that is no longer current.
            lastValidated = 0;
            lastValidatedNanos = null;
        }

        // Stage the credentials the attempt is made under. A null stands for
        // the pool's default, which the connect substitutes the same way it
        // does for a plain connect.
        if (username == null) {
            sessionAttributes.remove(PROP_USER);
        } else {
            sessionAttributes.put(PROP_USER, username);
        }
        if (password == null) {
            sessionAttributes.remove(PROP_PASSWORD);
        } else {
            sessionAttributes.put(PROP_PASSWORD, password);
        }

        try {
            connect(configuration);
        } catch (Throwable x) {
            // A connect can fail after it established the session - the
            // default state it applies to a new session can be refused, or a
            // driver wrapper can fail with a non-fatal LinkageError - so
            // whatever is in the fields is closed here rather than dropped.
            // The interceptor chain is told nothing: this session never
            // served anyone, and the state the chain holds belongs to the
            // session that is about to be back in service.
            ExceptionUtils.handleThrowable(x);
            java.sql.Connection partial;
            javax.sql.XAConnection partialXa;
            javax.sql.PooledConnection partialCpds;
            boolean releasedNow;
            synchronized (this) {
                partial = connection;
                partialXa = xaConnection;
                partialCpds = cpdsConnection;
                connection = null;
                xaConnection = null;
                cpdsConnection = null;
                lastConnected = -1;
                lastConnectedNanos = null;
                lastValidated = 0;
                lastValidatedNanos = null;
                releasedNow = released.get();
                if (releasedNow) {
                    // Release owns the terminal lifecycle. Do not restore the
                    // served session into a released object.
                    discarded = true;
                } else {
                    // Restore even if the partial session could not be closed:
                    // the served session is what the pool still owns, and a
                    // null field would leave it open but unreachable.
                    connection = served;
                    xaConnection = servedXa;
                    cpdsConnection = servedCpds;
                    lastConnected = servedLastConnected;
                    lastConnectedNanos = servedLastConnectedNanos;
                    lastValidated = servedLastValidated;
                    lastValidatedNanos = servedLastValidatedNanos;
                    discarded = servedDiscarded;
                    if (hadUser) {
                        sessionAttributes.put(PROP_USER, servedUser);
                    } else {
                        sessionAttributes.remove(PROP_USER);
                    }
                    if (hadPassword) {
                        sessionAttributes.put(PROP_PASSWORD, servedPassword);
                    } else {
                        sessionAttributes.remove(PROP_PASSWORD);
                    }
                }
            }
            try {
                closeSession(partial, partialXa, partialCpds);
            } catch (Throwable closeFailure) {
                ExceptionUtils.handleThrowable(closeFailure);
                x.addSuppressed(closeFailure);
            }
            if (releasedNow && stagedServed) {
                // The release could not see the served session: it was staged
                // out of the fields before the release claim was settled.
                try {
                    closeSession(served, servedXa, servedCpds);
                } catch (Throwable closeFailure) {
                    ExceptionUtils.handleThrowable(closeFailure);
                    x.addSuppressed(closeFailure);
                }
            }
            if (x instanceof SQLException) {
                throw (SQLException) x;
            } else if (x instanceof RuntimeException) {
                throw (RuntimeException) x;
            } else if (x instanceof Error) {
                throw (Error) x;
            }
            SQLException ex = new SQLException(x.getMessage());
            ex.initCause(x);
            throw ex;
        }

        if (served == null && servedXa == null && servedCpds == null) {
            // There was no session or handle to replace: this is a plain
            // connect of a connection that had none, and the new session is
            // already in place.
            return;
        }

        // The database accepted the credentials, so the session they replace
        // can be given up now. The chain is told about it - as it is for every
        // other retirement - before the session is closed. The release claim
        // and this retirement share the monitor, which is held only for the
        // state transitions: the served session is removed from the fields
        // under it, and the notification that may run interceptor and driver
        // code runs outside it, the same split disconnect() uses. A release
        // arriving after the transition therefore cannot capture the served
        // session and close it a second time, and a hook that blocks cannot
        // hold up release, connect or JMX work on this connection.
        java.sql.Connection accepted;
        javax.sql.XAConnection acceptedXa;
        javax.sql.PooledConnection acceptedCpds;
        long acceptedLastConnected;
        Long acceptedLastConnectedNanos;
        long acceptedLastValidated;
        Long acceptedLastValidatedNanos;
        boolean releasedNow;
        boolean notifyServed;
        boolean acceptedOwned = false;
        synchronized (this) {
            accepted = connection;
            acceptedXa = xaConnection;
            acceptedCpds = cpdsConnection;
            acceptedLastConnected = lastConnected;
            acceptedLastConnectedNanos = lastConnectedNanos;
            acceptedLastValidated = lastValidated;
            acceptedLastValidatedNanos = lastValidatedNanos;
            releasedNow = released.get();
            notifyServed = !releasedNow && accepted != null;
            if (notifyServed) {
                // Clear the fields before leaving the monitor: the notification
                // below must not leave the terminal session reachable, and a
                // release that captures from the fields must not find it.
                connection = null;
                xaConnection = null;
                cpdsConnection = null;
                lastConnected = -1;
                lastConnectedNanos = null;
                lastValidated = 0;
                lastValidatedNanos = null;
            } else if (releasedNow) {
                // A release won while the replacement was being established.
                // If the fields still hold the accepted session, take it out
                // of the released object and close it; otherwise the release
                // already captured it.
                if (accepted != null && connection == accepted) {
                    connection = null;
                    xaConnection = null;
                    cpdsConnection = null;
                    lastConnected = -1;
                    lastConnectedNanos = null;
                    lastValidated = 0;
                    lastValidatedNanos = null;
                    discarded = true;
                    acceptedOwned = true;
                }
            }
        }
        if (notifyServed) {
            notifyDisconnected(false);
        }
        if (releasedNow) {
            closeSession(served, servedXa, servedCpds);
            if (acceptedOwned) {
                closeSession(accepted, acceptedXa, acceptedCpds);
            }
            throw new SQLException(MessageFactory.get("pooledConnection.cannotReestablish"));
        }
        closeSession(served, servedXa, servedCpds);

        // Publish the accepted session only if a release did not land while
        // the served session was being retired. If it did, the accepted
        // session is not the released connection's to keep.
        synchronized (this) {
            releasedNow = released.get();
            if (!releasedNow) {
                connection = accepted;
                xaConnection = acceptedXa;
                cpdsConnection = acceptedCpds;
                lastConnected = acceptedLastConnected;
                lastConnectedNanos = acceptedLastConnectedNanos;
                lastValidated = acceptedLastValidated;
                lastValidatedNanos = acceptedLastValidatedNanos;
            } else if (accepted != null) {
                acceptedOwned = true;
            }
        }
        if (releasedNow) {
            if (acceptedOwned) {
                closeSession(accepted, acceptedXa, acceptedCpds);
            }
            throw new SQLException(MessageFactory.get("pooledConnection.cannotReestablish"));
        }
    }

    /**
     * Disconnects the connection. A failure of the physical close is logged and the connection is still retired.
     *
     * @param finalize if set to true, the interceptors receive {@code disconnected(finalizing=true)}; the chain's
     *                     teardown reset is performed once by {@link ConnectionPool#release(PooledConnection)}
     */
    private void disconnect(boolean finalize) {
        java.sql.Connection session;
        javax.sql.XAConnection xa;
        javax.sql.PooledConnection cpds;
        if (finalize) {
            // The terminal notification clears the cached credentials even
            // when there is no session left to close below. A failed connect
            // marks the connection discarded with all session fields null, so
            // the early return in the monitor would otherwise skip this block.
            attributes.remove(PROP_USER);
            attributes.remove(PROP_PASSWORD);
        }
        // Take the terminal session out of the fields under the monitor shared
        // with the release claim and the connect completion check. Only this
        // call captures it, so a concurrent release/connect/post-connect
        // discard cannot close the same session twice, and a session that is
        // installed after the capture is caught by the connect completion
        // check instead. The physical close itself runs outside the monitor.
        synchronized (this) {
            if (isDiscarded() && connection == null && xaConnection == null && cpdsConnection == null) {
                return;
            }
            setDiscarded(true);
            session = connection;
            xa = xaConnection;
            cpds = cpdsConnection;
            connection = null;
            xaConnection = null;
            cpdsConnection = null;
            lastConnected = -1;
            lastConnectedNanos = null;
            // The validation timestamp belongs to the session that was just given
            // up. Clearing it here keeps the published value at the documented 0
            // for a connection whose current session has not been validated, even
            // across the reconnect window while the per-connection MBean stays
            // registered.
            lastValidated = 0;
            lastValidatedNanos = null;
            transactionDirty = false;
        }
        if (session != null) {
            // The session fields have already been cleared, so this notification
            // does not leave the terminal session reachable from the object. It
            // runs outside the monitor, so a listener or interceptor hook that
            // blocks cannot hold up another release/connect transition.
            notifyDisconnected(finalize);
        }
        if (session != null || xa != null || cpds != null) {
            // Close any handle too: an XA/CPDS handle owns the physical
            // session even when obtaining its logical connection failed.
            closeSession(session, xa, cpds);
        }
        // The chain's teardown reset is delivered once, by the release that
        // clears the handler after it has freed the pool slot - see
        // ConnectionPool.release(). The disconnect event above is a separate
        // notification and does not replace it.
    }

    /**
     * Tells the interceptor chain that the connection is going out of service, so that each link can give up what it
     * holds for the session being retired.
     *
     * @param finalizing whether the retirement is the one that ends the pooled connection
     */
    private void notifyDisconnected(boolean finalizing) {
        try {
            parent.disconnectEvent(this, finalizing);
        } catch (Throwable x) {
            ExceptionUtils.handleThrowable(x);
            // The event itself isolates each link of the chain, so this
            // catch only guards against a failure of the walk itself;
            // an interceptor must not be able to keep the physical
            // connection from being closed
            log.warn(MessageFactory.get("pooledConnection.interceptorDisconnectedFailed"),
                    PoolUtilities.maskCredentials(x));
        }
    }

    /**
     * Turns a failure while acquiring a logical connection into the exception a connect reports, preserving
     * SQLException, RuntimeException and Error, and wrapping any other Throwable.
     *
     * @param failure the failure to rethrow
     *
     * @return a wrapper for a checked failure that is not an SQLException
     *
     * @throws SQLException the original SQLException
     * @throws RuntimeException the original RuntimeException
     * @throws Error the original Error
     */
    private static SQLException wrapConnectFailure(Throwable failure) throws SQLException {
        if (failure instanceof SQLException) {
            throw (SQLException) failure;
        } else if (failure instanceof RuntimeException) {
            throw (RuntimeException) failure;
        } else if (failure instanceof Error) {
            throw (Error) failure;
        }
        SQLException ex = new SQLException(failure.getMessage());
        ex.initCause(failure);
        return ex;
    }

    /**
     * Closes a physical session and the handle it came in on, if it came in on one. The session is passed in rather
     * than read from the fields, because a caller that has already taken on the session replacing this one - see
     * {@link #reconnectWith(String, String)} - still has to close the session it gave up.
     *
     * @param session    the session to close, ignored when null
     * @param xaHandle   the XA handle the session was obtained through, or null
     * @param cpdsHandle the {@link javax.sql.PooledConnection} handle the session was obtained through, or null
     */
    private void closeSession(java.sql.Connection session, javax.sql.XAConnection xaHandle,
            javax.sql.PooledConnection cpdsHandle) {
        if (cpdsHandle == null && xaHandle == null && session == null) {
            return;
        }
        if (xaHandle instanceof XABranchTracker) {
            // Mark the handle retired before the physical close: branch
            // work on a resource captured from this handle then meets the
            // pool's clean XA refusal instead of the driver's half-closed
            // state.
            ((XABranchTracker) xaHandle).markClosed();
        }
        try {
            if (cpdsHandle != null) {
                // Closing the handle closes the physical connection
                // and invalidates the logical connection; closing the
                // logical connection alone would not.
                cpdsHandle.close();
            } else if (xaHandle != null) {
                xaHandle.close();
            } else {
                session.close();
            }
        } catch (Throwable ignore) {
            // A non-fatal Error from the driver's close is a failed close,
            // not a reason to let the pool lose the slot or leave the chain
            // installed: the caller has already settled the release.
            ExceptionUtils.handleThrowable(ignore);
            if (cpdsHandle != null || xaHandle != null) {
                log.warn(MessageFactory.get("pooledConnection.unableToCloseUnderlyingConnection"),
                        PoolUtilities.maskCredentials(ignore));
            } else if (log.isDebugEnabled()) {
                log.debug("Unable to close underlying SQL connection", PoolUtilities.maskCredentials(ignore));
            }
        }
    }


    /**
     * Returns abandon timeout in milliseconds
     *
     * @return abandon timeout in milliseconds
     */
    public long getAbandonTimeout() {
        // Read the configured timeout once: a concurrent live change between
        // the guard read and the multiplication would turn a guard that passed
        // on a positive value into a zero or negative abandon timeout.
        int removeAbandonedTimeout = configuration().getRemoveAbandonedTimeout();
        if (removeAbandonedTimeout <= 0) {
            return Long.MAX_VALUE;
        } else {
            return removeAbandonedTimeout * 1000L;
        }
    }

    /**
     * Returns <code>true</code> if the connection pool is configured to do validation for a certain action.
     *
     * @param action The validation action
     */
    private boolean doValidate(int action) {
        PoolConfiguration configuration = configuration();
        if (action == VALIDATE_BORROW && configuration.isTestOnBorrow()) {
            return true;
        } else if (action == VALIDATE_RETURN && configuration.isTestOnReturn()) {
            return true;
        } else if (action == VALIDATE_IDLE && configuration.isTestWhileIdle()) {
            return true;
        } else if (action == VALIDATE_INIT && configuration.isTestOnConnect()) {
            return true;
        } else if (action == VALIDATE_INIT && PoolProperties.hasInitSQL(configuration)) {
            return true;
        } else {
            return false;
        }
    }

    /**
     * Returns <code>true</code> if the object is still valid. A false answer is the caller's cue to stop trusting this
     * session: a newly established connection that fails its check is released rather than pooled, a borrow whose check
     * fails is re-established before it is served, and an idle sweep that reports failure takes the connection out of
     * service.
     *
     * @param validateAction The value
     *
     * @return <code>true</code> if the connection is valid
     */
    public boolean validate(int validateAction) {
        return validate(validateAction, null);
    }

    /**
     * Validates a connection.
     *
     * @param validateAction the action used. One of {@link #VALIDATE_BORROW}, {@link #VALIDATE_IDLE},
     *                           {@link #VALIDATE_INIT} or {@link #VALIDATE_RETURN}
     * @param sql            the SQL to be used during validation. If the {@link PoolConfiguration#setInitSQL(String)}
     *                           or {@link PoolConfiguration#setInitSQLs(java.util.Collection)} has configured
     *                           initialization work and the action is {@link #VALIDATE_INIT}, that work is used for
     *                           validation, and a blank argument, like a blank configured statement, reads as no
     *                           statement. Whether anything runs at all is the action's own configuration that decides:
     *                           for an action the pool has not enabled, this method returns true without executing the
     *                           statement or touching the connection.
     *
     * @return true if the connection was validated successfully. It returns true even if validation was not performed,
     *             such as when {@link PoolConfiguration#setValidationInterval(long)} has been called with a positive
     *             value.
     *             <p>
     *             false if the validation failed. The caller should close the connection if false is returned since a
     *             session could have been left in an unknown state during initialization. A connection that was never
     *             connected, or has already been disconnected, is always reported as invalid.
     *             <p>
     *             A validation that runs its built-in check against the database also ends any transaction that is open
     *             on the session when the check completes - a pool configured with a custom {@link Validator} is not,
     *             as the validator replaces the check and owns the session state it observes. The transaction ended is
     *             the one the check itself may have started, or one a previous borrower left open. A read-only check is
     *             ended with a rollback, never with a commit: a pool health check must not commit application work the
     *             application itself never committed. The one exception is the {@link #VALIDATE_INIT} execution of the
     *             configured {@link PoolConfiguration#getInitSQL() init SQL} or
     *             {@link PoolConfiguration#getInitSQLs() init SQL statements}: that work is not a check but the pool's
     *             own initialization of the session it has just established, so its transaction is ended with a commit
     *             and the initialization persists for the connection's lifetime. When the transaction cannot be ended -
     *             by the commit or by the rollback - the session state is unknown, so the validation is reported as
     *             failed and the pool takes the connection out of service.
     */
    public boolean validate(int validateAction, String sql) {
        PoolConfiguration configuration = configuration();
        if (connection == null) {
            // Never connected - a wake-up placeholder that no borrower took
            // - or already disconnected; there is nothing to validate and it
            // cannot be handed out
            return false;
        }
        if (this.isDiscarded()) {
            return false;
        }

        if (!doValidate(validateAction)) {
            // No validation required, no init sql and props not set
            return true;
        }

        // Don't bother validating if already have recently enough. The elapsed time is measured on the monotonic
        // clock, so a system clock jump can neither skip validations nor force them. An unvalidated session has no
        // time to measure from so it is always validated.
        long now = System.nanoTime();
        Long lastValidatedNanos = this.lastValidatedNanos;
        if (validateAction != VALIDATE_INIT && configuration.getValidationInterval() > 0 &&
                lastValidatedNanos != null &&
                (now - lastValidatedNanos.longValue()) <
                        TimeUnit.MILLISECONDS.toNanos(configuration.getValidationInterval())) {
            return true;
        }

        // One read of a runtime-reconfigurable field. The validator is
        // volatile and its setter is a supported live surface (JMX, the
        // DataSource), so a second read could name a different validator
        // than the one being called: the call would NPE on a null
        // replacement and the guard below would read it as this session
        // failing its own check, retiring a healthy connection that no
        // validator ever refused; a swap to a different validator would
        // run that one mid-borrow and name it in a log line about work
        // the first one did. The snapshot decides, is called, and signs
        // the log lines alike.
        final Validator validator = configuration.getValidator();
        if (validator != null) {
            boolean valid;
            try {
                valid = validator.validate(connection, validateAction);
            } catch (Throwable x) {
                ExceptionUtils.handleThrowable(x);
                // The SPI declares no checked exception, so throwing is the
                // only way an implementation can report its own failure; the
                // pool must treat that as a failed validation, because a
                // throw escaping from here unwinds the borrow or return path
                // between the idle and busy queues and strands the pooled
                // connection - permanently shrinking the pool. Errors belong
                // in this guard too: an implementation loaded through a web
                // application class loader fails with LinkageError variants -
                // a NoClassDefFoundError once the context has stopped is the
                // common one - and that is a check that cannot vouch for the
                // session, nothing else. Only the fatal conditions that
                // handleThrowable re-throws keep propagating.
                if (configuration().getLogValidationErrors()) {
                    log.error(MessageFactory.get("pooledConnection.customValidationThrew",
                            validator), PoolUtilities.maskCredentials(x));
                } else if (log.isDebugEnabled()) {
                    log.debug("Custom validation threw an exception.", PoolUtilities.maskCredentials(x));
                }
                return false;
            }
            if (valid) {
                this.lastValidated = System.currentTimeMillis();
                this.lastValidatedNanos = Long.valueOf(System.nanoTime());
                return true;
            } else {
                if (configuration().getLogValidationErrors()) {
                    log.error(MessageFactory.get("pooledConnection.customValidationFailed",
                            validator));
                }
                return false;
            }
        }

        String query = PoolProperties.configuredStatement(sql);

        // The init SQL is not a health check: it is the pool deliberately
        // initializing the physical session it has just established, and its
        // documented purpose is to leave effects that persist for the
        // connection's lifetime. The pool only ever runs the init action on a
        // session that connect() established moments ago, so the transaction
        // this execution opens is the pool's own initialization work, and
        // nothing a borrower could have left behind on it. The statements are
        // read once, so a live configuration change cannot switch from the
        // single init SQL to a list (or back) midway through the work.
        String[] initSQLs = PoolProperties.initStatements(configuration);
        boolean executingInitSql = validateAction == VALIDATE_INIT && initSQLs.length > 0;

        if (!executingInitSql && query == null) {
            query = PoolProperties.configuredStatement(configuration.getValidationQuery());
        }

        if (!executingInitSql && query == null) {
            boolean transactionTerminated = false;
            int validationQueryTimeout = configuration.getValidationQueryTimeout();
            if (validationQueryTimeout < 0) {
                validationQueryTimeout = 0;
            }
            try {
                if (connection.isValid(validationQueryTimeout)) {
                    this.lastValidated = System.currentTimeMillis();
                    this.lastValidatedNanos = Long.valueOf(System.nanoTime());
                    // Terminate - by rollback, never by commit - any
                    // transaction the isValid() call opened, or that a
                    // previous borrower left open: a read-only health check
                    // must not commit application work.
                    transactionTerminated = silentlyRollbackTransactionIfNeeded();
                    return transactionTerminated;
                } else {
                    if (configuration().getLogValidationErrors()) {
                        log.error(MessageFactory.get("pooledConnection.isValidReturnedFalse"));
                    }
                    return false;
                }
            } catch (SQLException | RuntimeException e) {
                // A driver or connection wrapper can also fail isValid()
                // with an unchecked exception, which likewise means the
                // session cannot be vouched for; like the checked failure
                // it is reported as a failed validation, because a throw
                // escaping from here unwinds the borrow path between the
                // idle and busy queues and strands the pooled connection -
                // permanently shrinking the pool
                if (configuration().getLogValidationErrors()) {
                    log.error(MessageFactory.get("pooledConnection.isValidFailed"),
                            PoolUtilities.maskCredentials(e));
                } else if (e instanceof RuntimeException) {
                    // Unlike the checked failure this anomaly would once
                    // have escaped as the driver's own throw; the caller
                    // is handed only a generic validation SQLException that
                    // says nothing about it, so it is logged at warn rather
                    // than debug - otherwise at the default log level a
                    // broken driver would fail every validation with no
                    // trace anywhere
                    log.warn(MessageFactory.get("pooledConnection.isValidFailed"),
                            PoolUtilities.maskCredentials(e));
                } else if (log.isDebugEnabled()) {
                    log.debug("isValid() failed.", PoolUtilities.maskCredentials(e));
                }
                return false;
            } catch (Throwable x) {
                // Same reasoning one step further: a driver or wrapper that
                // fails the check with an Error - a LinkageError surfacing
                // through a wrapper whose class loader has lost a class is
                // the realistic arrival - has answered the question the
                // check asks, "can this session be vouched for", with
                // nothing better than an exception would; handleThrowable
                // keeps the fatal conditions it keeps everywhere else.
                ExceptionUtils.handleThrowable(x);
                if (configuration().getLogValidationErrors()) {
                    log.error(MessageFactory.get("pooledConnection.isValidFailed"),
                            PoolUtilities.maskCredentials(x));
                } else {
                    // Logged like the unchecked case above: this is the
                    // same anomaly one type further out
                    log.warn(MessageFactory.get("pooledConnection.isValidFailed"),
                            PoolUtilities.maskCredentials(x));
                }
                return false;
            } finally {
                if (!transactionTerminated) {
                    silentlyRollbackTransactionIfNeeded();
                }
            }
        }

        boolean transactionTerminated = false;
        Statement stmt = null;
        try {
            if (executingInitSql && hasConnectionStateInterceptor()) {
                // A ConnectionState interceptor deliberately defers the
                // configured defaults to the borrow-time reset, but the init
                // SQL runs before the first borrow. Apply all configured
                // defaults here so the statements run in the configured
                // catalog, read-only and isolation state, and share one
                // transaction the commit/rollback below can terminate even
                // when the interceptor owns the defaults. Without the
                // interceptor the connect path has already applied them, and
                // an extra driver round trip is not wanted.
                applyConfiguredDefaults(configuration);
            }
            stmt = connection.createStatement();

            int validationQueryTimeout = configuration.getValidationQueryTimeout();
            if (validationQueryTimeout > 0) {
                stmt.setQueryTimeout(validationQueryTimeout);
            }

            if (executingInitSql) {
                for (String initSql : initSQLs) {
                    stmt.execute(initSql);
                }
            } else {
                stmt.execute(query);
            }
            stmt.close();
            this.lastValidated = System.currentTimeMillis();
            this.lastValidatedNanos = Long.valueOf(System.nanoTime());
            if (executingInitSql) {
                // Terminate the transaction the init SQL executed into by
                // committing it: this is the pool's own initialization of a
                // freshly established session, and its effects are meant to
                // persist (Bugzilla 56586). A commit the driver refuses
                // leaves the session in an unknown state, so - like a failed
                // rollback - it fails the validation and the pool takes the
                // connection out of service, with the finally below rolling
                // the session back to a clean state before it goes.
                transactionTerminated = silentlyCommitTransactionIfNeeded();
            } else {
                // Terminate - by rollback, never by commit - any transaction
                // the validation query opened, or that a previous borrower
                // left open: a read-only health check must not commit
                // application work. A session whose transaction cannot be
                // terminated is in an unknown state, so it fails the
                // validation and the pool takes the connection out of
                // service.
                transactionTerminated = silentlyRollbackTransactionIfNeeded();
            }
            return transactionTerminated;
        } catch (Throwable ex) {
            // The checked and unchecked failures of the driver calls above
            // are failed validations, and so is an Error short of the fatal
            // conditions handleThrowable keeps: an escaping throw unwinds
            // the borrow path between the idle and busy queues and strands
            // the pooled connection, whatever the throw's type.
            ExceptionUtils.handleThrowable(ex);
            if (configuration().getLogValidationErrors()) {
                log.error(MessageFactory.get("pooledConnection.sqlValidationError"),
                        PoolUtilities.maskCredentials(ex));
            } else if (log.isDebugEnabled()) {
                log.debug("Unable to validate object:", PoolUtilities.maskCredentials(ex));
            }
            if (stmt != null) {
                try {
                    stmt.close();
                } catch (Throwable ignore2) {
                    ExceptionUtils.handleThrowable(ignore2);
                }
            }

        } finally {
            if (!transactionTerminated) {
                silentlyRollbackTransactionIfNeeded();
            }
        }
        return false;
    }


    /**
     * Terminates a transaction open on the session by committing it, for the
     * one case where the pending transaction is the pool's own deliberate
     * initialization work: the init SQL the init-time validation has just
     * executed on a freshly established session. A failure to commit -
     * checked or unchecked - means the session cannot be vouched for, so it
     * is reported as false and the caller treats the validation as failed;
     * an unchecked failure must not escape through the caller's finally
     * block, outside the catch that converts it, and strand the pooled
     * connection between the idle and busy queues.
     */
    private boolean silentlyCommitTransactionIfNeeded() {
        try {
            if (!connection.getAutoCommit()) {
                connection.commit();
            }
            transactionDirty = false;
            return true;
        } catch (SQLException e) {
            if (configuration().getLogValidationErrors()) {
                log.error(MessageFactory.get("pooledConnection.commitFailed"), PoolUtilities.maskCredentials(e));
            } else if (log.isDebugEnabled()) {
                log.debug("Failed to commit transaction", PoolUtilities.maskCredentials(e));
            }
        } catch (Throwable e) {
            // A non-fatal Error is the same failed commit an unchecked
            // exception is: it must not escape through the caller's finally
            // block and strand the connection.
            ExceptionUtils.handleThrowable(e);
            if (configuration().getLogValidationErrors()) {
                log.error(MessageFactory.get("pooledConnection.commitFailed"), PoolUtilities.maskCredentials(e));
            } else {
                // The unchecked variant is logged at warn rather than debug,
                // like the rollback helper's: the caller surfaces it only as
                // the generic validation failure, so at the default log level
                // a driver that fails to commit would otherwise destroy
                // connection after connection with no trace anywhere
                log.warn(MessageFactory.get("pooledConnection.commitFailed"), PoolUtilities.maskCredentials(e));
            }
        }
        return false;
    }


    private boolean silentlyRollbackTransactionIfNeeded() {
        try {
            if (!connection.getAutoCommit()) {
                connection.rollback();
            }
            transactionDirty = false;
            return true;
        } catch (SQLException e) {
            if (configuration().getLogValidationErrors()) {
                log.error(MessageFactory.get("pooledConnection.rollbackFailed"), PoolUtilities.maskCredentials(e));
            } else if (log.isDebugEnabled()) {
                log.debug("Failed to rollback transaction", PoolUtilities.maskCredentials(e));
            }
        } catch (Throwable e) {
            // A non-fatal Error is handled exactly like the unchecked
            // failure below.
            ExceptionUtils.handleThrowable(e);
            // A failure to end the transaction is a failure whether the
            // driver reports it checked or unchecked: the caller reads the
            // false as a failed validation and takes the session out of
            // service, while a throw escaping from here would escape even
            // through a caller's finally block, outside the catch that
            // converts it, and strand the pooled connection between the
            // idle and busy queues
            if (configuration().getLogValidationErrors()) {
                log.error(MessageFactory.get("pooledConnection.rollbackFailed"), PoolUtilities.maskCredentials(e));
            } else {
                // The unchecked variant is an anomaly of the same kind as
                // a throwing custom Validator, and unlike the checked
                // rollback failure the pool surfaces it only as the same
                // generic validation failure as any other, so it is logged
                // at warn rather than debug: otherwise at the default log
                // level a driver that fails to end a transaction unchecked
                // would destroy connection after connection with no trace
                // anywhere
                log.warn(MessageFactory.get("pooledConnection.rollbackFailed"), PoolUtilities.maskCredentials(e));
            }
        }
        return false;
    }


    /**
     * The time limit for how long the object can remain unused before it is released
     *
     * @return {@link PoolConfiguration#getMinEvictableIdleTimeMillis()}
     */
    public long getReleaseTime() {
        return configuration().getMinEvictableIdleTimeMillis();
    }

    /**
     * This method is called if (Now - timeCheckedIn &gt; getReleaseTime()). It claims the {@link #released} flag first,
     * so any attempt to connect this cached object again fails per {@link #connect()}, and then disconnects the
     * connection; a failure of the disconnect itself is logged. Only the call that settles the flag drives the
     * disconnection, and later calls return without touching the session. The connection pool uses the atomic return
     * value to decrement the pool size counter.
     *
     * @return true if this is the first time this method has been called. false if this method has been called before.
     */
    public boolean release() {
        // The claim precedes the acting: the terminal sequence must not be
        // driven twice. The flag and the MBean name are settled together under
        // this connection's monitor, so a racing registration either completes
        // first and is unregistered here, or sees the released flag and
        // publishes nothing.
        boolean first;
        synchronized (this) {
            if (oname != null) {
                JmxUtil.unregisterJmx(oname);
                oname = null;
            }
            first = released.compareAndSet(false, true);
        }
        if (first) {
            try {
                disconnect(true);
            } catch (Throwable x) {
                // A non-fatal Error from the driver's close is a failed
                // disconnect, not a reason to skip the first-CAS result the
                // pool uses to retire the slot and count the release.
                ExceptionUtils.handleThrowable(x);
                if (log.isDebugEnabled()) {
                    log.debug("Unable to close SQL connection", PoolUtilities.maskCredentials(x));
                }
            }
        }
        return first;
    }

    /**
     * Replaces the abandoned-connection trace. The pool itself only ever clears it - the return path hands the session
     * back with a null trace so no report can read the finished borrow's site - and a non-null value is the externally
     * supplied form of the trace, kept public for that use. Either way the value lands in the same slot the borrow-site
     * frames live in (see {@link #abandonTrace}), so a hand-written trace is replaced by the next borrow's site just
     * like a recorded one is.
     *
     * @param trace the stack trace for this connection, or null to clear it
     */
    public void setStackTrace(String trace) {
        abandonTrace.set(trace);
    }

    /**
     * Records the borrow-site frames for this connection. They are formatted into a trace only if an
     * abandoned-connection report reads them back (see {@link #getStackTrace()}), and each borrow simply swaps its own
     * frames into the slot, replacing whatever an earlier borrow's site had become.
     *
     * @param trace the borrow-site frames for this connection
     */
    void setStackTraceElements(StackTraceElement[] trace) {
        abandonTrace.set(trace);
    }

    /**
     * Returns the stack trace from when this connection was borrowed. Can return null if no stack trace was set.
     *
     * @return the stack trace or null of no trace was set
     */
    public String getStackTrace() {
        Object site = abandonTrace.get();
        if (site instanceof String) {
            // Already formatted and cached by this or an earlier read.
            return (String) site;
        }
        StackTraceElement[] elements = (StackTraceElement[]) site;
        if (elements == null) {
            return null;
        }
        Exception x = new Exception();
        x.setStackTrace(elements);
        String trace = ConnectionPool.getStackTrace(x);
        // Publish through compare-and-set on the very frames that were formatted:
        // a re-borrow that swapped its own site in during the formatting wins the
        // slot, and this reader's text - which it still returns - was for the
        // borrow that has since been replaced. (The abandonTrace field explains
        // why the swap has to be atomic; caching the text is what makes the
        // abandon path's two readings pay for a single formatting.)
        abandonTrace.compareAndSet(elements, trace);
        return trace;
    }

    /**
     * Sets a timestamp on this connection. A timestamp usually means that some operation performed successfully.
     *
     * @param timestamp the timestamp as defined by {@link System#currentTimeMillis()}
     */
    public void setTimestamp(long timestamp) {
        /*
         * The monotonic time used by the elapsed time checks is written once so that those checks never see an
         * intermediate value. If this is the current time from setTimestampNow(), use the reading taken with it.
         * Otherwise, including when a sub-class has adjusted that time, preserve the age of the supplied timestamp.
         */
        CurrentTime now = CURRENT_TIME.get();
        if (now != null && now.connection == this && now.millis == timestamp) {
            this.timestampNanos = now.nanos;
        } else {
            this.timestampNanos =
                    System.nanoTime() - TimeUnit.MILLISECONDS.toNanos(System.currentTimeMillis() - timestamp);
        }
        this.timestamp = timestamp;
        setSuspect(false);
    }

    /**
     * Sets the timestamp on this connection to the current time. This calls {@link #setTimestamp(long)} with the
     * current time, so a sub-class that overrides that method still sees every update and may adjust the time. Unlike
     * calling that method alone, when the time is not adjusted the time used by the elapsed time checks is the one
     * read here rather than one calculated from a second reading of the system clock, so a change to the system clock
     * between the two readings cannot alter it.
     */
    public void setTimestampNow() {
        /*
         * The reading is held for this thread and this connection only, so an update made at the same time by
         * another thread, or to another connection from within an override, can neither use nor remove it.
         */
        CurrentTime enclosing = CURRENT_TIME.get();
        CurrentTime now = new CurrentTime(this, System.currentTimeMillis(), System.nanoTime());
        CURRENT_TIME.set(now);
        try {
            setTimestamp(now.millis);
        } finally {
            if (enclosing == null) {
                CURRENT_TIME.remove();
            } else {
                CURRENT_TIME.set(enclosing);
            }
        }
    }

    /**
     * The current time while {@link #setTimestampNow()} is passing it to {@link #setTimestamp(long)} on this thread.
     * It is always removed before {@link #setTimestampNow()} returns.
     */
    private static final ThreadLocal<CurrentTime> CURRENT_TIME = new ThreadLocal<>();

    /**
     * A reading of the system clock and the reading of {@link System#nanoTime()} taken with it, for one connection.
     */
    private static final class CurrentTime {
        final PooledConnection connection;
        final long millis;
        final long nanos;

        CurrentTime(PooledConnection connection, long millis, long nanos) {
            this.connection = connection;
            this.millis = millis;
            this.nanos = nanos;
        }
    }

    @Override
    public boolean isSuspect() {
        return suspect;
    }

    /**
     * Sets the suspect flag for this connection.
     *
     * @param suspect true if the connection is suspected to be invalid
     */
    public void setSuspect(boolean suspect) {
        this.suspect = suspect;
    }

    /**
     * An interceptor can call this method with the value true, and the connection will be closed when it is returned to
     * the pool. An {@link java.sql.Connection#abort(java.util.concurrent.Executor) abort()} on a handle to this
     * connection completes the discard immediately rather than waiting for the return.
     *
     * @param discarded - only valid value is true
     *
     * @throws IllegalStateException if this method is called with the value false and the value true has already been
     *                                   set.
     */
    public synchronized void setDiscarded(boolean discarded) {
        if (discarded) {
            this.discarded = true;
        } else if (this.discarded) {
            throw new IllegalStateException(MessageFactory.get("pooledConnection.discardedStateChange"));
        }
        // A request to clear a flag that is already clear takes no write. The
        // flag only ever transitions false-to-true through this setter, so a
        // clear racing a discard can no longer read the false, be overtaken by
        // the true, and write the false back: that interleaving resurrected a
        // connection the pool had retired. The lifecycle reset that a reconnect
        // performs clears the field under the same monitor (see connect()), and
        // only before the replacement session is established, so a discard
        // raised while that session is connecting is not overwritten.
    }

    /**
     * Set the timestamp the connection was last validated. This flag is used to keep track when we are using a
     * {@link PoolConfiguration#setValidationInterval(long) validation-interval}.
     *
     * <p>The pool stamps this itself as each of its own validations completes; writing it by hand suppresses the checks
     * the interval would otherwise run for up to that interval, which makes the setter a surface for tests and for an
     * embedder driving that bookkeeping directly rather than a way to operate a running pool.</p>
     *
     * @param lastValidated a timestamp as defined by {@link System#currentTimeMillis()}
     */
    public void setLastValidated(long lastValidated) {
        this.lastValidated = lastValidated;
        // Preserve the age of the supplied timestamp when refreshing the monotonic anchor
        this.lastValidatedNanos = Long.valueOf(
                System.nanoTime() - TimeUnit.MILLISECONDS.toNanos(System.currentTimeMillis() - lastValidated));
    }

    /**
     * Sets the pool configuration for this connection and connection pool. Object is shared with the
     * {@link ConnectionPool}
     *
     * <p>Every connection of a pool reads the same configuration object, and the pool builds each connection against
     * the one it was created with; replacing the reference here therefore changes what this single connection sees
     * while the rest of the pool keeps reading the old configuration. That makes the setter a surface for tests and
     * for an embedder that owns the wiring, not a way to reconfigure a running pool.
     * {@link DataSourceProxy#setPoolProperties(PoolConfiguration)} likewise affects only a pool created afterwards; a
     * live pool keeps the configuration it was built from.</p>
     *
     * @param poolProperties The pool properties
     */
    public void setPoolProperties(PoolConfiguration poolProperties) {
        this.poolProperties = poolProperties;
        // The cached driver was built from the old configuration; the next
        // reconnect must build one from the configuration now in effect.
        this.driver = null;
        this.driverClass = null;
    }

    /**
     * Return the timestamps of last pool action. Timestamps are typically set when connections are borrowed from the
     * pool. It is used to keep track of {@link PoolConfiguration#setRemoveAbandonedTimeout(int) abandon-timeouts}. This
     * timestamp can also be reset by the
     * {@link org.apache.tomcat.jdbc.pool.interceptor.ResetAbandonedTimer#invoke(Object, java.lang.reflect.Method, Object[])}
     *
     * @return the timestamp of the last pool action as defined by {@link System#currentTimeMillis()}
     */
    @Override
    public long getTimestamp() {
        return timestamp;
    }

    /**
     * Returns the timestamp of this connection, measured with {@link System#nanoTime()}.
     *
     * @return the time the connection was last 'touched' by the pool, as returned by {@link System#nanoTime()}
     */
    long getTimestampNanos() {
        return timestampNanos;
    }

    /**
     * Returns the discarded flag.
     *
     * @return the discarded flag. If the value is true, either {@link #disconnect(boolean)} has been called or it will
     *             be called when the connection is returned to the pool.
     */
    @Override
    public boolean isDiscarded() {
        return discarded;
    }

    /**
     * Returns whether a statement has executed, or a row has been changed, since the transaction was last ended. A
     * connection running in manual commit mode can hold an open transaction only after work has been done in it, so the
     * state interceptor uses this marker to skip a rollback that would have nothing to undo. The marker is raised
     * before the work reaches the driver and cleared when {@code commit()}, {@code rollback()} without a savepoint or
     * {@code setAutoCommit(true)} succeeds, or when a validation ends the transaction itself.
     *
     * @return {@code true} if work may have been done since the last transaction-ending operation
     */
    public boolean isTransactionDirty() {
        return transactionDirty;
    }

    /**
     * Clears the transaction-dirty marker after the pending transaction has been terminated, or when the session is
     * known to have no transaction to terminate.
     */
    public void clearTransactionDirty() {
        transactionDirty = false;
    }

    /**
     * Marks the session as having work that may belong to an open transaction. Called by the statement facade before a
     * statement execution or a result set row change reaches the driver.
     */
    void markTransactionDirty() {
        transactionDirty = true;
    }

    /**
     * Returns the timestamp at which the last successful validation completed on the current physical session. While
     * the session has not been validated it reports 0, so a validation inherited from the session a reconnect replaced
     * cannot be mistaken for one of this session. Before any session has been established, it reports the time this
     * pooled connection was created: a placeholder that no borrower has taken yet carries its creation stamp, while a
     * pooled connection that has been connected and then disconnected reports 0. Disconnecting the session clears the
     * timestamp with it.
     *
     * @return the timestamp at which the last successful validation completed as defined by
     *             {@link System#currentTimeMillis()}, or 0 while the current session has not been validated
     */
    @Override
    public long getLastValidated() {
        return lastValidated;
    }

    /**
     * Returns the configuration for this connection and pool
     *
     * @return the configuration for this connection and pool
     */
    public PoolConfiguration getPoolProperties() {
        return poolProperties;
    }

    /**
     * Locks the connection only if either {@link PoolConfiguration#isPoolSweeperEnabled()} or
     * {@link PoolConfiguration#getUseLock()} return true. The per connection lock ensures thread safety if multiple
     * threads are performing operations on the connection. Otherwise this is a noop for performance
     */
    public void lock() {
        if (configuration().getUseLock() || configuration().isPoolSweeperEnabled()) {
            // Optimized, only use a lock when there is concurrency
            lock.writeLock().lock();
        }
    }

    /**
     * Unlocks the connection if, and only if, this thread currently holds the lock. The release decision is based on
     * the lock state rather than on the configuration that {@link #lock()} consulted, because that configuration is
     * mutable (it can be changed at runtime through JMX) and may differ between the two calls: deciding by
     * configuration would either leave the lock write-locked forever (enabled at lock() time, disabled at unlock()
     * time) or throw IllegalMonitorStateException (disabled at lock() time, enabled at unlock() time).
     */
    public void unlock() {
        if (lock.isWriteLockedByCurrentThread()) {
            // Release only what this thread actually acquired
            lock.writeLock().unlock();
        }
    }

    /**
     * Returns the underlying connection: the session the pool established for this entry, not a logical handle created
     * on demand. On a CPDS-configured pool the {@link javax.sql.PooledConnection} handle that creates such logical
     * handles is the separate <code>cpdsConnection</code> this class keeps, just as the XA handle is
     * {@link #getXAConnection()}.
     *
     * @return the underlying JDBC connection as it was returned from the JDBC driver
     */
    public java.sql.Connection getConnection() {
        return this.connection;
    }

    /**
     * Returns the underlying XA connection
     *
     * @return the XA connection of this session on an XA pool - the pool's
     *             {@link XABranchTracker} wrapper around the handle that the data
     *             source returned, which delegates every call to it - or null when
     *             the pool is not backed by an XA data source or this session has
     *             been disconnected
     */
    public javax.sql.XAConnection getXAConnection() {
        return this.xaConnection;
    }

    /**
     * Reports whether this session carries an XA transaction branch that was
     * started through its XA resource and never resolved. Such a branch is
     * attached to the physical connection until the database drops it - the
     * pool's return-time transaction termination unwinds only local work - so
     * the session must not go back to the idle queue with one on it.
     *
     * @return true if at least one branch started on this session was never
     *             committed, rolled back or forgotten
     */
    boolean hasUnresolvedXaBranches() {
        javax.sql.XAConnection xa = xaConnection;
        if (xa instanceof XABranchTracker) {
            return ((XABranchTracker) xa).hasUnresolvedBranches();
        }
        return false;
    }


    /**
     * Returns the timestamp of when the connection was last connected to the database, ie, a successful call to
     * {@link java.sql.Driver#connect(String, java.util.Properties)}.
     *
     * @return the timestamp of the last successful connection as defined by {@link System#currentTimeMillis()}, or -1
     *             when this pooled connection currently has no physical session - never connected, disconnected, or
     *             mid-reconnect
     */
    @Override
    public long getLastConnected() {
        return lastConnected;
    }

    /**
     * Returns the first handler in the interceptor chain
     *
     * @return the first interceptor for this connection
     */
    public JdbcInterceptor getHandler() {
        return handler;
    }

    /**
     * Drops the cached interceptor chain after the release has delivered its teardown reset, without walking it a
     * second time.
     */
    void clearHandler() {
        this.handler = null;
    }

    /**
     * Sets the interceptor chain handler for this connection.
     *
     * @param handler the first interceptor in the chain
     */
    public void setHandler(JdbcInterceptor handler) {
        try {
            if (this.handler != null && this.handler != handler) {
                JdbcInterceptor interceptor = this.handler;
                while (interceptor != null) {
                    // Read the next link before the callback, as the callback
                    // is allowed to modify it
                    JdbcInterceptor next = interceptor.getNext();
                    try {
                        interceptor.reset(null, null);
                    } catch (Throwable t) {
                        ExceptionUtils.handleThrowable(t);
                        // One broken interceptor must not stop the rest of the
                        // chain from being reset
                        log.warn(MessageFactory.get("pooledConnection.interceptorResetFailed",
                                interceptor.getClass().getName()), PoolUtilities.maskCredentials(t));
                    }
                    interceptor = next;
                }
            }
        } finally {
            // A released connection must never keep a stale chain,
            // even if resetting the old one failed
            this.handler = handler;
        }
    }

    /**
     * Returns a diagnostic rendering of this pooled connection that is safe to interpolate into a pool log message:
     * the connection's identity and whether it currently holds a physical session, never the driver's own
     * {@link java.sql.Connection}'s own {@code toString()}. That text is unmasked and may carry the URL, the user or other session details,
     * and it may contain newlines, so passing it into a pool warning could expose a credential or forge log lines. A
     * caller that wants the driver's text for an explicit dump can read the physical connection itself.
     *
     * @return the credential-safe diagnostic rendering
     */
    @Override
    public String toString() {
        return "PooledConnection@" + Integer.toHexString(System.identityHashCode(this))
                + (connection != null ? "[connected]" : "[null]");
    }

    /**
     * Returns true if this connection has been released and wont be reused.
     *
     * @return true if the method {@link #release()} has been called
     */
    @Override
    public boolean isReleased() {
        return released.get();
    }

    /**
     * Records whether the current borrow of this connection was counted as a borrow and still owes its return
     * statistic.
     *
     * @param borrowCounted {@code true} if the current borrow was counted
     */
    void setBorrowCounted(boolean borrowCounted) {
        this.borrowCounted = borrowCounted;
    }

    /**
     * Returns whether the current borrow of this connection was counted as a borrow and its return has not yet been
     * counted.
     *
     * @return {@code true} if a return of this borrow is still to be counted
     */
    boolean isBorrowCounted() {
        return borrowCounted;
    }

    /**
     * Returns the attributes map for this connection.
     * <p>
     * This is the live internal map, not a copy: the pool and the interceptor chain read and write it while the
     * session runs. It is a synchronized map, so a late statement-cache call from an ended borrow can read it while a
     * reconnect stages credentials on the same connection. It holds the plaintext credential entries the connect path
     * mirrors there while the connection is in service - they are removed when the session is terminally released -
     * so it is intended for internal and trusted interceptor code; application code that obtains a
     * {@link PooledConnection} through the delegate or reflection must not treat this as a public, credential-free
     * view. The wrapper contract refuses the internal pooled connection; this accessor is the one internal surface
     * that still exposes it.
     *
     * @return the live attributes map for this connection
     */
    public Map<Object, Object> getAttributes() {
        return attributes;
    }

    /**
     * Creates and registers an MBean for this pooled connection with JMX. The pool's own MBean is the registration
     * base; once close() has given it up - which a borrow can race - there is no base to register under, and the
     * registration is skipped. It is skipped as well for a connection that is already registered - the pool reaches a
     * live connection from the connect path and from the sweep it runs when its own MBean is published - and for a
     * released one, which would leave a registration of a dead connection behind with nothing left to unregister it.
     * The check and the publish are one synchronized step because those paths can meet on the same connection and must
     * never publish it twice: only one of the registrations would ever be unregistered. The
     * release of a connection settles its unregistration and its released flag under this same monitor (see
     * {@link #release()}), so whichever of the two passes first settles the outcome: a registration after a release
     * sees the released flag and publishes nothing, and a release after a registration finds the name and takes it
     * back.
     */
    public synchronized void createMBean() {
        if (oname != null || released.get()) {
            return;
        }
        org.apache.tomcat.jdbc.pool.jmx.ConnectionPool jmx = parent.getJmxPool();
        if (jmx == null) {
            return;
        }
        String keyprop = ",connections=PooledConnection[" + connectionIndex.getAndIncrement() + "]";
        oname = JmxUtil.registerJmx(jmx.getObjectName(), keyprop, this);
    }

    /**
     * Releases the MBeans published for this connection and for the interceptors of its chain, without releasing the
     * physical session. The pool uses this when its own MBean is released while the pool stays live: the connection
     * and its chain remain usable. A later reconnect, or the sweep that runs when the pool's own MBean is registered
     * again, publishes the connection MBean again. The interceptor MBeans are published again by the next borrow, when
     * the chain's reset runs; those paths do not rebuild or re-register them. An ordinary borrow does not publish a
     * connection MBean.
     */
    public void unregisterMBean() {
        synchronized (this) {
            if (oname != null) {
                JmxUtil.unregisterJmx(oname);
                oname = null;
            }
        }
        for (JdbcInterceptor interceptor = getHandler(); interceptor != null; interceptor = interceptor.getNext()) {
            try {
                interceptor.unregisterMBean();
            } catch (Throwable x) {
                // JMX is best effort: one interceptor that fails to release
                // its MBean must not keep the others registered
                ExceptionUtils.handleThrowable(x);
                if (log.isDebugEnabled()) {
                    log.debug("Unable to unregister interceptor MBean", PoolUtilities.maskCredentials(x));
                }
            }
        }
    }

    /**
     * Returns the JMX ObjectName for this pooled connection.
     *
     * @return the JMX ObjectName or null if not registered
     */
    public ObjectName getObjectName() {
        return oname;
    }

    /**
     * Returns the physical connection behind this pooled connection. The connection field is transiently null while a
     * reconnect is in flight (and after a failed one), during which the per-connection MBean stays registered, so the
     * JMX-exposed delegation methods must report that state rather than fail with a {@link NullPointerException}.
     *
     * @return the live physical connection
     *
     * @throws SQLException if this pooled connection currently has no physical connection
     */
    private java.sql.Connection requireConnection() throws SQLException {
        java.sql.Connection c = connection;
        if (c == null) {
            throw new SQLException(MessageFactory.get("pooledConnection.disconnected"));
        }
        return c;
    }

    /**
     * Clears the warnings on the physical connection. A no-op while this pooled connection has no physical
     * connection, as there is nothing to clear warnings on. Like the delegating getters below, this operation is
     * best effort against the live session: it does not take the per-connection lock, and the session it reaches
     * may be in use by a borrower or by the pool's own work.
     *
     * @throws SQLException if the driver refuses to clear the warnings
     */
    @Override
    public void clearWarnings() throws SQLException {
        java.sql.Connection c = connection;
        if (c == null) {
            return;
        }
        c.clearWarnings();
    }

    /**
     * Returns true if this pooled connection is closed: either it currently has no physical connection or that
     * connection is closed.
     *
     * @return true if disconnected or the physical connection is closed
     *
     * @throws SQLException if the physical connection reports a failure
     */
    @Override
    public boolean isClosed() throws SQLException {
        java.sql.Connection c = connection;
        return c == null || c.isClosed();
    }

    @Override
    public boolean getAutoCommit() throws SQLException {
        return requireConnection().getAutoCommit();
    }

    @Override
    public String getCatalog() throws SQLException {
        return requireConnection().getCatalog();
    }

    @Override
    public int getHoldability() throws SQLException {
        return requireConnection().getHoldability();
    }

    @Override
    public boolean isReadOnly() throws SQLException {
        return requireConnection().isReadOnly();
    }

    @Override
    public String getSchema() throws SQLException {
        return requireConnection().getSchema();
    }

    @Override
    public int getTransactionIsolation() throws SQLException {
        return requireConnection().getTransactionIsolation();
    }
}
