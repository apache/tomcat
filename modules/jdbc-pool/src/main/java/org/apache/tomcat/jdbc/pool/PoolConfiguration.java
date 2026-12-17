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

import java.util.Collection;
import java.util.Properties;

import org.apache.tomcat.jdbc.pool.PoolProperties.InterceptorDefinition;

/**
 * A list of properties that are configurable for a connection pool. The {@link DataSource} object also implements this
 * interface so that it can be easily configured through an IoC container without having to specify a secondary object
 * with a setter method.
 */

public interface PoolConfiguration {

    /**
     * Package name prefix used to resolve unqualified interceptor class names configured through the
     * {@link #setJdbcInterceptors(String) jdbcInterceptors} property.
     */
    String PKG_PREFIX = "org.apache.tomcat.jdbc.pool.interceptor.";

    /**
     * Connections that have been abandoned (timed out) won't get closed and reported up unless the number of connections
     * in use are above the percentage defined by abandonWhenPercentageFull. The value should be between 0-100. The
     * default value is 0, which implies that connections are eligible for closure as soon as removeAbandonedTimeout has
     * been reached.
     *
     * @param percentage a value between 0 and 100 to indicate when connections that have been abandoned/timed out are
     *                       considered abandoned
     */
    void setAbandonWhenPercentageFull(int percentage);

    /**
     * Connections that have been abandoned (timed out) won't get closed and reported up unless the number of connections
     * in use are above the percentage defined by abandonWhenPercentageFull. The value should be between 0-100. The
     * default value is 0, which implies that connections are eligible for closure as soon as removeAbandonedTimeout has
     * been reached.
     *
     * @return percentage - a value between 0 and 100 to indicate when connections that have been abandoned/timed out
     *             are considered abandoned
     */
    int getAbandonWhenPercentageFull();

    /**
     * Returns <code>true</code> if a fair queue is being used by the connection pool
     *
     * @return <code>true</code> if a fair waiting queue is being used
     */
    boolean isFairQueue();

    /**
     * Set to true if you wish that calls to getConnection should be treated fairly in a true FIFO fashion. This uses
     * the {@link FairBlockingQueue} implementation for the list of the idle connections. The default value is true.
     * This flag is required when you want to use asynchronous connection retrieval.
     *
     * @param fairQueue <code>true</code> to use a fair queue
     */
    void setFairQueue(boolean fairQueue);

    /**
     * Property not used. Access is always allowed. The driver's own connection can be reached through
     * {@link java.sql.Wrapper#unwrap(Class)} on the pooled connection, for example {@code connection.unwrap(Connection.class)}.
     * The returned object is the driver's connection, not a pool proxy; closing it bypasses the pool and does not return
     * the connection to it. {@link javax.sql.PooledConnection#getConnection()} returns the pooled logical handle, not
     * the driver connection.
     *
     * @return <code>true</code>
     */
    boolean isAccessToUnderlyingConnectionAllowed();

    /**
     * No-op
     *
     * @param accessToUnderlyingConnectionAllowed parameter ignored
     */
    void setAccessToUnderlyingConnectionAllowed(boolean accessToUnderlyingConnectionAllowed);

    /**
     * The connection properties that will be sent to the JDBC driver when establishing new connections. Format of the
     * string is [propertyName=property;] <br>
     * NOTE - The "user" and "password" properties will be passed explicitly, so they do not need to be included here.
     * The default value is null.
     * <p>
     * A public bean or JMX view of this configuration may return a masked copy of the value, so a credential the
     * configured string carries is not exposed in cleartext; such a copy is for display and is not safe to write back.
     *
     * @return the connection properties
     */
    String getConnectionProperties();

    /**
     * The properties that will be passed into {@link java.sql.Driver#connect(String, Properties)} method. Username and
     * password do not need to be stored here, they will be passed into the properties right before the connection is
     * established.
     * <p>
     * Re-setting the string re-applies it: the pairs the previous value of the
     * string contributed are removed from the driver properties before the new
     * ones are parsed in, so a reconfigure that drops a pair really stops
     * sending it, while entries contributed from elsewhere - the explicitly
     * passed user and password among them - are kept. A {@code null} value
     * clears the string and takes its contributed pairs with it.
     *
     * @param connectionProperties properties - Format of the string is [propertyName=property;]* Example:
     *                                 prop1=value1;prop2=value2, may be {@code null}
     */
    void setConnectionProperties(String connectionProperties);

    /**
     * Returns the database properties that are passed into the {@link java.sql.Driver#connect(String, Properties)}
     * method.
     * <p>
     * A public bean or JMX view of this configuration may return a copy with its credential entries removed, so a
     * password the collection carries is not exposed in cleartext; such a copy is for display and is not safe to write
     * back.
     *
     * @return database properties that are passed into the {@link java.sql.Driver#connect(String, Properties)}
     *             method, or {@code null} when the configuration has none
     */
    Properties getDbProperties();

    /**
     * Overrides the database properties passed into the {@link java.sql.Driver#connect(String, Properties)} method. A
     * {@code null} collection is accepted as a configuration state, and it means what it says: the configuration has no
     * driver properties in that collection. The credential setters then have no property to mirror into and
     * {@link #getDbProperties()} returns {@code null}. It is not a configuration that cannot connect - the URL and the
     * {@link #getUsername() user name} and {@link #getPassword() password} still establish connections, with no extra
     * properties from the collection sent along, while a configured {@link #getConnectionProperties() connection
     * properties} string still contributes its pairs to the driver. Connections made through a configured
     * {@link javax.sql.DataSource} do not consult the database properties at all.
     * <p>
     * A non-null collection replaces the collection the connection properties string was parsed into. The string's
     * pairs are not parsed into the replacement again: the replacement is the caller's complete collection, and only
     * the explicitly passed credentials are layered over it. Call {@link #setConnectionProperties(String)} after
     * replacing the collection to reapply the current string, or put the pairs in the replacement collection. As a
     * result, {@link #getConnectionProperties()} can report a string whose pairs are not present in
     * {@link #getDbProperties()} until that setter runs again.
     *
     * @param dbProperties The database properties, may be {@code null}
     */
    void setDbProperties(Properties dbProperties);

    /**
     * The default auto-commit state of connections created by this pool. If not set (null), default is JDBC driver
     * default (If set to null then the {@link java.sql.Connection#setAutoCommit(boolean)} method will not be called.)
     * When the {@link org.apache.tomcat.jdbc.pool.interceptor.ConnectionState} interceptor is configured, it applies
     * this setting on every borrow rather than at connection creation, and re-applies it whenever a borrower has
     * changed it.
     *
     * @return the default auto commit setting, null is Driver default.
     */
    Boolean isDefaultAutoCommit();

    /**
     * The default auto-commit state of connections created by this pool. If not set (null), default is JDBC driver
     * default (If set to null then the {@link java.sql.Connection#setAutoCommit(boolean)} method will not be called.)
     * When the {@link org.apache.tomcat.jdbc.pool.interceptor.ConnectionState} interceptor is configured, it applies
     * this setting on every borrow rather than at connection creation, and re-applies it whenever a borrower has
     * changed it.
     *
     * @return the default auto commit setting, null is Driver default.
     */
    Boolean getDefaultAutoCommit();

    /**
     * The default auto-commit state of connections created by this pool. If not set (null), default is JDBC driver
     * default (If set to null then the {@link java.sql.Connection#setAutoCommit(boolean)} method will not be called.)
     * When the {@link org.apache.tomcat.jdbc.pool.interceptor.ConnectionState} interceptor is configured, it applies
     * this setting on every borrow rather than at connection creation, and re-applies it whenever a borrower has
     * changed it.
     *
     * @param defaultAutoCommit default auto commit setting, null is Driver default.
     */
    void setDefaultAutoCommit(Boolean defaultAutoCommit);

    /**
     * If non null, during connection creation the method {@link java.sql.Connection#setCatalog(String)} will be called
     * with the set value. When the {@link org.apache.tomcat.jdbc.pool.interceptor.ConnectionState} interceptor is
     * configured, it applies this setting on every borrow rather than at connection creation, and re-applies it
     * whenever a borrower has changed it.
     *
     * @return the default catalog, null if not set and accepting the driver default.
     */
    String getDefaultCatalog();

    /**
     * If non null, during connection creation the method {@link java.sql.Connection#setCatalog(String)} will be called
     * with the set value. When the {@link org.apache.tomcat.jdbc.pool.interceptor.ConnectionState} interceptor is
     * configured, it applies this setting on every borrow rather than at connection creation, and re-applies it
     * whenever a borrower has changed it.
     *
     * @param defaultCatalog null if not set and accepting the driver default.
     */
    void setDefaultCatalog(String defaultCatalog);

    /**
     * Returns the default read-only state configured for connections created by this pool. When the
     * {@link org.apache.tomcat.jdbc.pool.interceptor.ConnectionState} interceptor is configured, it applies this
     * setting on every borrow rather than at connection creation, and re-applies it whenever a borrower has changed
     * it.
     *
     * @return the configured default read-only value, or {@code null} when the pool does not configure one and the
     *             driver default applies
     */
    Boolean isDefaultReadOnly();

    /**
     * Returns the default read-only state configured for connections created by this pool. When the
     * {@link org.apache.tomcat.jdbc.pool.interceptor.ConnectionState} interceptor is configured, it applies this
     * setting on every borrow rather than at connection creation, and re-applies it whenever a borrower has changed
     * it.
     *
     * @return the configured default read-only value, or {@code null} when the pool does not configure one and the
     *             driver default applies
     */
    Boolean getDefaultReadOnly();

    /**
     * If non null, during connection creation the method {@link java.sql.Connection#setReadOnly(boolean)} will be
     * called with the set value. When the {@link org.apache.tomcat.jdbc.pool.interceptor.ConnectionState} interceptor
     * is configured, it applies this setting on every borrow rather than at connection creation, and re-applies it
     * whenever a borrower has changed it.
     *
     * @param defaultReadOnly null if not set and accepting the driver default.
     */
    void setDefaultReadOnly(Boolean defaultReadOnly);


    /**
     * Returns the default transaction isolation level. If set to {@link DataSourceFactory#UNKNOWN_TRANSACTIONISOLATION}
     * the method {@link java.sql.Connection#setTransactionIsolation(int)} will not be called during connection
     * creation. When the {@link org.apache.tomcat.jdbc.pool.interceptor.ConnectionState} interceptor is configured, it
     * applies this setting on every borrow rather than at connection creation, and re-applies it whenever a borrower
     * has changed it; a level the driver refuses on a session is the one documented exception to that enforcement -
     * the session stays in service and that level is not retried on it.
     *
     * @return driver transaction isolation level, or -1 {@link DataSourceFactory#UNKNOWN_TRANSACTIONISOLATION} if not
     *             set.
     */
    int getDefaultTransactionIsolation();

    /**
     * If set to {@link DataSourceFactory#UNKNOWN_TRANSACTIONISOLATION} the method
     * {@link java.sql.Connection#setTransactionIsolation(int)} will not be called during connection creation. Otherwise
     * the method will be called with the isolation level set by this property. When the
     * {@link org.apache.tomcat.jdbc.pool.interceptor.ConnectionState} interceptor is configured, it applies this
     * setting on every borrow rather than at connection creation, and re-applies it whenever a borrower has changed it
     * (see {@link #getDefaultTransactionIsolation()} for the refused-level exception).
     *
     * @param defaultTransactionIsolation a value of {@link java.sql.Connection#TRANSACTION_NONE},
     *                                        {@link java.sql.Connection#TRANSACTION_READ_COMMITTED},
     *                                        {@link java.sql.Connection#TRANSACTION_READ_UNCOMMITTED},
     *                                        {@link java.sql.Connection#TRANSACTION_REPEATABLE_READ},
     *                                        {@link java.sql.Connection#TRANSACTION_SERIALIZABLE} or
     *                                        {@link DataSourceFactory#UNKNOWN_TRANSACTIONISOLATION} The last value will
     *                                        not be set on the connection.
     */
    void setDefaultTransactionIsolation(int defaultTransactionIsolation);

    /**
     * The fully qualified Java class name of the JDBC driver to be used. The driver has to be accessible from the same
     * classloader as tomcat-jdbc.jar
     *
     * @return fully qualified JDBC driver name.
     */
    String getDriverClassName();

    /**
     * The fully qualified Java class name of the JDBC driver to be used. The driver has to be accessible from the same
     * classloader as tomcat-jdbc.jar
     *
     * @param driverClassName a fully qualified Java class name of a {@link java.sql.Driver} implementation.
     */
    void setDriverClassName(String driverClassName);

    /**
     * Returns the number of connections that will be established when the connection pool is started. Default value is
     * 10
     *
     * @return number of connections to be started when pool is started
     */
    int getInitialSize();

    /**
     * Set the number of connections that will be established when the connection pool is started. Default value is 10.
     * If this value exceeds {@link #setMaxActive(int)} it will automatically be lowered.
     *
     * @param initialSize the number of connections to be established.
     */
    void setInitialSize(int initialSize);

    /**
     * boolean flag to set if stack traces should be logged for application code which abandoned a Connection. Logging
     * of abandoned Connections adds overhead for every Connection borrow because a stack trace has to be generated. The
     * default value is false.
     *
     * @return true if the connection pool logs stack traces when connections are borrowed from the pool.
     */
    boolean isLogAbandoned();

    /**
     * boolean flag to set if stack traces should be logged for application code which abandoned a Connection. Logging
     * of abandoned Connections adds overhead for every Connection borrow because a stack trace has to be generated. The
     * default value is false.
     *
     * @param logAbandoned set to true if stack traces should be recorded when {@link DataSource#getConnection()} is
     *                         called.
     */
    void setLogAbandoned(boolean logAbandoned);

    /**
     * The maximum number of active connections that can be allocated from this pool at the same time. The default value
     * is 100
     *
     * @return the maximum number of connections used by this pool
     */
    int getMaxActive();

    /**
     * The maximum number of active connections that can be allocated from this pool at the same time. The default value
     * is 100
     *
     * @param maxActive hard limit for number of managed connections by this pool
     */
    void setMaxActive(int maxActive);


    /**
     * The maximum number of connections that should be kept in the idle pool if {@link #isPoolSweeperEnabled()} returns
     * false. If {@link #isPoolSweeperEnabled()} returns true, then returned connections are kept beyond this bound so
     * the idle pool can grow up to {@link #getMaxActive}; nothing creates idle connections beyond the connections
     * borrowers return, and the sweeper only trims idle connections according to
     * {@link #getMinEvictableIdleTimeMillis()}. Default value is the value of {@link #getMaxActive} when the
     * configuration was created (100 with the default configuration); changing {@code maxActive} afterwards does not
     * change {@code maxIdle}. At pool start and on a live configuration apply, a negative or inconsistent
     * {@code maxIdle} is repaired by the pool's configuration check, with a warning.
     *
     * @return the maximum number of idle connections.
     */
    int getMaxIdle();

    /**
     * The maximum number of connections that should be kept in the idle pool if {@link #isPoolSweeperEnabled()} returns
     * false. If {@link #isPoolSweeperEnabled()} returns true, then returned connections are kept beyond this bound so
     * the idle pool can grow up to {@link #getMaxActive}; nothing creates idle connections beyond the connections
     * borrowers return, and the sweeper only trims idle connections according to
     * {@link #getMinEvictableIdleTimeMillis()}. Default value is the value of {@link #getMaxActive} when the
     * configuration was created (100 with the default configuration); changing {@code maxActive} afterwards does not
     * change {@code maxIdle}. At pool start and on a live configuration apply, a negative or inconsistent
     * {@code maxIdle} is repaired by the pool's configuration check, with a warning.
     *
     * @param maxIdle the maximum size of the idle pool
     */
    void setMaxIdle(int maxIdle);

    /**
     * The maximum number of milliseconds that the pool will wait (when there are no available connections and the
     * {@link #getMaxActive} has been reached) for a connection to be returned before throwing an exception. A value
     * less than or equal to zero makes the pool wait indefinitely for a connection to be returned instead of timing
     * out. Default value is 30000 (30 seconds)
     *
     * @return the number of milliseconds to wait for a connection to become available if the pool is maxed out.
     */
    int getMaxWait();

    /**
     * The maximum number of milliseconds that the pool will wait (when there are no available connections and the
     * {@link #getMaxActive} has been reached) for a connection to be returned before throwing an exception. A value
     * less than or equal to zero makes the pool wait indefinitely for a connection to be returned instead of timing
     * out. Default value is 30000 (30 seconds)
     *
     * @param maxWait the maximum number of milliseconds to wait.
     */
    void setMaxWait(int maxWait);

    /**
     * The minimum amount of time an object must sit idle in the pool before it is eligible for eviction. The default
     * value is 60000 (60 seconds).
     *
     * @return the minimum amount of idle time in milliseconds before a connection is considered idle and eligible for
     *             eviction.
     */
    int getMinEvictableIdleTimeMillis();

    /**
     * The minimum amount of time an object must sit idle in the pool before it is eligible for eviction. The default
     * value is 60000 (60 seconds).
     *
     * @param minEvictableIdleTimeMillis the number of milliseconds a connection must be idle to be eligible for
     *                                       eviction.
     */
    void setMinEvictableIdleTimeMillis(int minEvictableIdleTimeMillis);

    /**
     * The minimum number of established connections that should be kept in the pool at all times. The connection pool
     * can shrink below this number if validation queries fail and connections get closed. The default is the value
     * {@link #getInitialSize()} had when this configuration was constructed; changing {@code initialSize} later does
     * not move it, so set this explicitly to change the floor (also see {@link #setTestWhileIdle(boolean)}). The
     * eviction run normally keeps the total number of connections in the pool - idle plus busy - at or above this
     * value, hence the number of actual connections can be between {@link #getMinIdle()} and somewhere between
     * {@link #getMaxIdle()} and {@link #getMaxActive()}. Connections are created by borrows, not to reach this floor:
     * the value is an eviction floor, so a pool with no borrows holds no more connections than its initial pre-load. A
     * connection left over from an earlier pool generation is released regardless, so an explicit idle check after a
     * purge can take the pool below the floor. At pool start and on a live configuration apply, a negative or
     * inconsistent {@code minIdle} is repaired by the pool's configuration check, with a warning.
     *
     * @return the minimum number of idle or established connections
     */
    int getMinIdle();

    /**
     * The minimum number of established connections that should be kept in the pool at all times. The connection pool
     * can shrink below this number if validation queries fail and connections get closed. The default is the value
     * {@link #getInitialSize()} had when this configuration was constructed; changing {@code initialSize} later does
     * not move it, so set this explicitly to change the floor (also see {@link #setTestWhileIdle(boolean)}). The
     * eviction run normally keeps the total number of connections in the pool - idle plus busy - at or above this
     * value, hence the number of actual connections can be between {@link #getMinIdle()} and somewhere between
     * {@link #getMaxIdle()} and {@link #getMaxActive()}. Connections are created by borrows, not to reach this floor:
     * the value is an eviction floor, so a pool with no borrows holds no more connections than its initial pre-load. A
     * connection left over from an earlier pool generation is released regardless, so an explicit idle check after a
     * purge can take the pool below the floor. At pool start and on a live configuration apply, a negative or
     * inconsistent {@code minIdle} is repaired by the pool's configuration check, with a warning.
     *
     * @param minIdle the minimum number of idle or established connections
     */
    void setMinIdle(int minIdle);

    /**
     * Returns the name of the connection pool. Tomcat gives every pool it manages a name of its own. By default a
     * name unique within this class loader is assigned; it is a counter, so it is unique but predictable, not random.
     * Two class loaders that each load this module can therefore produce the same default name, which the pool's
     * statistics and JMX registration treat as the same name: give pools that must coexist a name of their own. A
     * duplicate name among live pools is reported as an error by the query reporting interceptors.
     *
     * @return the name of the pool, unique within this class loader by default
     */
    String getName();

    /**
     * Sets the name of the connection pool
     *
     * @param name the name of the pool, unique among the live pools that share its statistics and JMX space
     */
    void setName(String name);

    /**
     * Property not used
     *
     * @return the stored value, which the pool never reads
     */
    int getNumTestsPerEvictionRun();

    /**
     * Property not used
     *
     * @param numTestsPerEvictionRun parameter ignored.
     */
    void setNumTestsPerEvictionRun(int numTestsPerEvictionRun);

    /**
     * Returns the password used when establishing connections to the database. Some implementations mask the value -
     * the {@link DataSourceProxy} and the JMX bean return a placeholder instead of the password so that it cannot be
     * read out through JMX - so a consumer of this contract must not treat the returned string as the configured
     * password.
     *
     * @return the password in string format, or a masking placeholder in implementations that hide it
     */
    String getPassword();

    /**
     * Sets the password to establish the connection with. The password will be included as a database property with the
     * name 'password'. A {@code null} password removes that entry instead, so that a credential which has been taken
     * away is not left behind in the database properties to keep authenticating connections - the connect path lets a
     * non-null password override the database property, but a removed one has nothing to override with. A
     * configuration whose {@link #getDbProperties() database properties} are {@code null} has no property collection to
     * hold the entry.
     *
     * @param password The password
     *
     * @see #getDbProperties()
     */
    void setPassword(String password);

    /**
     * Returns the name of the connection pool. This is the same value as returned by {@link #getName()}.
     *
     * @return the pool name
     */
    String getPoolName();

    /**
     * Returns the username used to establish the connection with
     *
     * @return the username used to establish the connection with
     */
    String getUsername();

    /**
     * Sets the username used to establish the connection with It will also be a property called 'user' in the database
     * properties. A {@code null} user name removes that entry instead, as {@link #setPassword(String)} does its
     * password, and for the same reason; the removal covers a differently cased spelling of the key as well, so a
     * {@code USER} entry cannot keep authenticating connections either.
     *
     * @param username The user name
     *
     * @see #getDbProperties()
     */
    void setUsername(String username);


    /**
     * boolean flag to remove abandoned connections if they exceed the removeAbandonedTimeout. If set to true a
     * connection is considered abandoned and eligible for removal if it has been in use longer than the
     * {@link #getRemoveAbandonedTimeout()} and the condition for {@link #getAbandonWhenPercentageFull()} is met.
     * Setting this to true can recover db connections from applications that fail to close a connection. See also
     * {@link #isLogAbandoned()} The default value is false.
     *
     * @return true if abandoned connections can be closed and expelled out of the pool
     */
    boolean isRemoveAbandoned();

    /**
     * boolean flag to remove abandoned connections if they exceed the removeAbandonedTimeout. If set to true a
     * connection is considered abandoned and eligible for removal if it has been in use longer than the
     * {@link #getRemoveAbandonedTimeout()} and the condition for {@link #getAbandonWhenPercentageFull()} is met.
     * Setting this to true can recover db connections from applications that fail to close a connection. See also
     * {@link #isLogAbandoned()} and {@link #setRollbackOnAbandon(boolean)}. The default value is false.
     *
     * @param removeAbandoned set to true if abandoned connections can be closed and expelled out of the pool
     */
    void setRemoveAbandoned(boolean removeAbandoned);

    /**
     * The time in seconds before a connection can be considered abandoned. The timer can be reset upon queries using an
     * interceptor.
     *
     * @param removeAbandonedTimeout the time in seconds before a used connection can be considered abandoned
     *
     * @see org.apache.tomcat.jdbc.pool.interceptor.ResetAbandonedTimer
     */
    void setRemoveAbandonedTimeout(int removeAbandonedTimeout);

    /**
     * The time in seconds before a connection can be considered abandoned. The timer can be reset upon queries using an
     * interceptor.
     *
     * @see org.apache.tomcat.jdbc.pool.interceptor.ResetAbandonedTimer
     *
     * @return the time in seconds before a used connection can be considered abandoned
     */
    int getRemoveAbandonedTimeout();

    /**
     * The indication of whether objects will be validated before being borrowed from the pool. If the object fails to
     * validate, a reconnection of the same pooled connection is attempted and validated again; if that also fails, the
     * object is dropped from the pool and the borrow fails with an SQLException. NOTE - if no validationQuery is set,
     * {@link java.sql.Connection#isValid(int)} is used to validate the connection. Default value is false In order to
     * have a more efficient validation, see {@link #setValidationInterval(long)}
     *
     * @return true if the connection is to be validated upon borrowing a connection from the pool
     *
     * @see #getValidationInterval()
     */
    boolean isTestOnBorrow();

    /**
     * The indication of whether objects will be validated before being borrowed from the pool. If the object fails to
     * validate, a reconnection of the same pooled connection is attempted and validated again; if that also fails, the
     * object is dropped from the pool and the borrow fails with an SQLException. NOTE - if no validationQuery is set,
     * {@link java.sql.Connection#isValid(int)} is used to validate the connection. Default value is false In order to
     * have a more efficient validation, see {@link #setValidationInterval(long)}
     *
     * @param testOnBorrow set to true if validation should take place before a connection is handed out to the
     *                         application
     *
     * @see #getValidationInterval()
     */
    void setTestOnBorrow(boolean testOnBorrow);

    /**
     * The indication of whether objects will be validated after being returned to the pool. If the object fails to
     * validate, it will be dropped from the pool. NOTE - if no validationQuery is set,
     * {@link java.sql.Connection#isValid(int)} is used to validate the connection. Default value is false In order to
     * have a more efficient validation, see {@link #setValidationInterval(long)}
     *
     * @return true if validation should take place after a connection is returned to the pool
     *
     * @see #getValidationInterval()
     */
    boolean isTestOnReturn();

    /**
     * The indication of whether objects will be validated after being returned to the pool. If the object fails to
     * validate, it will be dropped from the pool. NOTE - if no validationQuery is set,
     * {@link java.sql.Connection#isValid(int)} is used to validate the connection. Default value is false In order to
     * have a more efficient validation, see {@link #setValidationInterval(long)}
     *
     * @param testOnReturn true if validation should take place after a connection is returned to the pool
     *
     * @see #getValidationInterval()
     */
    void setTestOnReturn(boolean testOnReturn);


    /**
     * Set to true if query validation should take place while the connection is idle.
     *
     * @return true if validation should take place during idle checks
     *
     * @see #setTimeBetweenEvictionRunsMillis(int)
     */
    boolean isTestWhileIdle();

    /**
     * Set to true if query validation should take place while the connection is idle.
     *
     * @param testWhileIdle true if validation should take place during idle checks
     *
     * @see #setTimeBetweenEvictionRunsMillis(int)
     */
    void setTestWhileIdle(boolean testWhileIdle);

    /**
     * The number of milliseconds to sleep between runs of the idle connection validation, abandoned cleaner and idle
     * pool resizing. This value should not be set under 1 second. It dictates how often we check for idle, abandoned
     * connections, and how often we validate idle connection and resize the idle pool. The default value is 5000 (5
     * seconds)
     *
     * @return the sleep time in between validations in milliseconds
     */
    int getTimeBetweenEvictionRunsMillis();

    /**
     * The number of milliseconds to sleep between runs of the idle connection validation, abandoned cleaner and idle
     * pool resizing. This value should not be set under 1 second. It dictates how often we check for idle, abandoned
     * connections, and how often we validate idle connection and resize the idle pool. The default value is 5000 (5
     * seconds)
     *
     * @param timeBetweenEvictionRunsMillis the sleep time in between validations in milliseconds
     */
    void setTimeBetweenEvictionRunsMillis(int timeBetweenEvictionRunsMillis);

    /**
     * The URL used to connect to the database
     * <p>
     * A public bean or JMX view of this configuration may return the URL with an inline credential masked, so the
     * password is not exposed in cleartext; such a value is for display and is not safe to write back.
     *
     * @return the configured URL for this connection pool
     *
     * @see java.sql.Driver#connect(String, Properties)
     */
    String getUrl();

    /**
     * Sets the URL used to connect to the database.
     * <p>
     * A change on a running pool applies to connections established from then on. An existing idle or in-use pooled
     * connection keeps the session it already holds until that connection is evicted, expires, or is re-established for
     * another reason; changing the URL does not move those sessions to the new database.
     *
     * @param url the configured URL for this connection pool
     *
     * @see java.sql.Driver#connect(String, Properties)
     */
    void setUrl(String url);

    /**
     * The SQL query that will be used to validate connections from this pool before returning them to the caller or
     * pool. If specified, this query does not have to return any data, it just can't throw an SQLException. The default
     * value is null. A blank query means the unset value: no statement, the built-in
     * {@link java.sql.Connection#isValid(int)} check runs instead. Example values are SELECT 1(mysql), select 1 from
     * dual(oracle), SELECT 1(MS Sql Server)
     * <p>
     * A public bean or JMX view of this configuration may return a display placeholder in place of the SQL text, since
     * a statement can embed a credential; such a placeholder reports presence only and is not safe to write back.
     * Programmatic callers read the raw query from the configuration object.
     *
     * @return the query used for validation or null if no validation is performed
     */
    String getValidationQuery();

    /**
     * The SQL query that will be used to validate connections from this pool before returning them to the caller or
     * pool. If specified, this query does not have to return any data, it just can't throw an SQLException. The default
     * value is null. A blank query is stored as the unset value: a configuration surface that cannot express null is
     * written empty to mean "no statement", and no statement can be blank. A blank value therefore reads back as
     * {@code null} from {@link #getValidationQuery()}. Example values are SELECT 1(mysql), select 1 from
     * dual(oracle), SELECT 1(MS Sql Server)
     *
     * @param validationQuery the query used for validation, or null or a blank string if no validation query is set
     */
    void setValidationQuery(String validationQuery);

    /**
     * The timeout in seconds before a connection validation queries fail. A value less than or equal to zero will
     * disable this feature. Defaults to -1.
     *
     * @return the timeout value in seconds
     */
    int getValidationQueryTimeout();

    /**
     * The timeout in seconds before a connection validation queries fail. A value less than or equal to zero will
     * disable this feature. Defaults to -1.
     *
     * @param validationQueryTimeout The timeout value
     */
    void setValidationQueryTimeout(int validationQueryTimeout);

    /**
     * Return the name of the optional validator class - may be null.
     *
     * @return the name of the optional validator class - may be null
     */
    String getValidatorClassName();

    /**
     * Set the name for an optional validator class which will be used in place of test queries. If set to null,
     * standard validation will be used.
     *
     * @param className the name of the optional validator class
     */
    void setValidatorClassName(String className);

    /**
     * Returns the validator object used for connection validation. May be null if the pool is using a standard
     * validation query instead.
     *
     * @return the optional validator object - may be null
     */
    Validator getValidator();

    /**
     * Sets the validator object If this is a non null object, it will be used as a validator instead of the
     * validationQuery If this is null, remove the usage of the validator.
     *
     * @param validator The validator object
     */
    void setValidator(Validator validator);

    /**
     * avoid excess validation, only run validation at most at this frequency - time in milliseconds. If a connection is
     * due for validation, but has been validated previously within this interval, it will not be validated again. The
     * default value is 3000 (3 seconds).
     *
     * @return the validation interval in milliseconds
     */
    long getValidationInterval();

    /**
     * avoid excess validation, only run validation at most at this frequency - time in milliseconds. If a connection is
     * due for validation, but has been validated previously within this interval, it will not be validated again. The
     * default value is 3000 (3 seconds).
     *
     * @param validationInterval the validation interval in milliseconds
     */
    void setValidationInterval(long validationInterval);

    /**
     * A custom query to be run when a connection is first created. The default value is null. This query only runs once
     * per connection, and that is when a new connection is established to the database. If this value is non null, it
     * will replace the validation query during connection creation.
     * <p>
     * This is the single-statement form. When {@link #getInitSQLs()} returns a non-empty collection, that collection is
     * used instead and this value is ignored. The query runs while the pool is initializing the freshly established
     * session, and the pool terminates the transaction it executes into by commit, so its effects - a data change or a
     * session setting - persist for the lifetime of the connection even when the pool runs with auto commit off. A
     * validation query follows the opposite rule and terminates an open transaction by rollback, so a health check never
     * commits application work. A pool configured with a custom {@link Validator} does not run this query at all: the
     * validator replaces the validation itself.
     * <p>
     * A public bean or JMX view of this configuration may return a display placeholder in place of the SQL text, since
     * a statement can embed a credential; such a placeholder reports presence only and is not safe to write back.
     * Programmatic callers read the raw statement from the configuration object.
     *
     * @return the init SQL used to run against the DB or null if not set
     */
    String getInitSQL();

    /**
     * A custom query to be run when a connection is first created. The default value is null. This query only runs once
     * per connection, and that is when a new connection is established to the database. If this value is non null, it
     * will replace the validation query during connection creation.
     * <p>
     * This is the single-statement form. When {@link #getInitSQLs()} returns a non-empty collection, that collection is
     * used instead and this value is ignored. The query runs while the pool is initializing the freshly established
     * session, and the pool terminates the transaction it executes into by commit, so its effects - a data change or a
     * session setting - persist for the lifetime of the connection even when the pool runs with auto commit off. A
     * validation query follows the opposite rule and terminates an open transaction by rollback, so a health check never
     * commits application work. A pool configured with a custom {@link Validator} does not run this query at all: the
     * validator replaces the validation itself.
     *
     * @param initSQL the init SQL used to run against the DB or null if no query should be executed
     */
    void setInitSQL(String initSQL);

    /**
     * Returns the custom statements to run when a connection is first created, in order. A non-empty collection takes
     * precedence over {@link #getInitSQL()}; an empty collection means no multi-statement initialization is configured
     * and the single {@link #getInitSQL()} value, if any, is used.
     * <p>
     * The statements are executed in the order returned, on one session, when the pool creates or re-establishes that
     * session. When the pool runs with auto commit off, all of the statements run in one transaction that is committed
     * after the last one succeeds; a failure rolls the whole initialization back and takes the session out of service.
     * Blank entries are not statements and are ignored.
     * <p>
     * A configured custom {@link Validator} replaces the statement-based validation, so while one is set these
     * statements are not executed. See {@link Validator#validate(java.sql.Connection, int)} for the validation contract.
     * <p>
     * This is a programmatic configuration surface. A JNDI/XML attribute cannot carry a collection; the single
     * {@link #setInitSQL(String)} attribute remains the declarative route.
     * <p>
     * A public bean or JMX view of this configuration may return a collection of display placeholders in place of the
     * statement texts, since statements can embed credentials; such placeholders report presence and count only and
     * are not safe to write back. Programmatic callers read the raw statements from the configuration object.
     *
     * @return the initialization statements, possibly empty but never {@code null}
     */
    Collection<String> getInitSQLs();

    /**
     * Sets the custom statements to run when a connection is first created, in order. A non-empty collection takes
     * precedence over {@link #setInitSQL(String)}; an empty collection or {@code null} clears the multi-statement
     * configuration and leaves the single init SQL, if set, in effect.
     * <p>
     * The collection is copied. Blank entries are ignored, and the remaining statements run in the order supplied,
     * under the transaction rules described by {@link #getInitSQLs()}. A configured custom {@link Validator}
     * suppresses the statements, as {@link #getInitSQLs()} describes.
     *
     * @param initSQLs the initialization statements in execution order, or {@code null} to clear them
     */
    void setInitSQLs(Collection<String> initSQLs);

    /**
     * Returns true if we should run the validation query when connecting to the database for the first time on a
     * connection. Normally this is always set to false, unless one wants to use the validationQuery as an init query.
     *
     * @return true if we should run the validation query upon connect
     */
    boolean isTestOnConnect();

    /**
     * Set to true if we should run the validation query when connecting to the database for the first time on a
     * connection. Normally this is always set to false, unless one wants to use the validationQuery as an init query.
     * Setting an {@link #setInitSQL(String)} will override this setting, as the init SQL will be used instead of the
     * validation query. A configured custom {@link Validator} replaces both the validation query and the init SQL,
     * as {@link Validator#validate(java.sql.Connection, int)} describes.
     *
     * @param testOnConnect set to true if we should run the validation query upon connect
     */
    void setTestOnConnect(boolean testOnConnect);

    /**
     * A semicolon separated list of classnames extending {@link org.apache.tomcat.jdbc.pool.JdbcInterceptor} class.
     * These interceptors will be inserted as an interceptor into the chain of operations on a java.sql.Connection
     * object. Example interceptors are {@link org.apache.tomcat.jdbc.pool.interceptor.StatementFinalizer
     * StatementFinalizer} to close all used statements during the session.
     * {@link org.apache.tomcat.jdbc.pool.interceptor.ResetAbandonedTimer ResetAbandonedTimer} resets the timer upon any
     * activity on the connection, upon any statement execution and upon any read of a result set, whether the operation
     * succeeded or failed. {@link org.apache.tomcat.jdbc.pool.interceptor.ConnectionState ConnectionState} caches the
     * auto commit, read only, transaction isolation and catalog settings to avoid round trips to the DB. The default
     * value is null.
     * <p>
     * A public bean or JMX view of this configuration may return the list with a credential in a definition's
     * parameter list masked, so it is not exposed in cleartext; such a value is for display and is not safe to write
     * back.
     *
     * @return the interceptors that are used for connections. Example format:
     *             'ConnectionState(useEquals=true,fast=yes);ResetAbandonedTimer'
     */
    String getJdbcInterceptors();

    /**
     * A semicolon separated list of classnames extending {@link org.apache.tomcat.jdbc.pool.JdbcInterceptor} class.
     * These interceptors will be inserted as an interceptor into the chain of operations on a java.sql.Connection
     * object. Example interceptors are {@link org.apache.tomcat.jdbc.pool.interceptor.StatementFinalizer
     * StatementFinalizer} to close all used statements during the session.
     * {@link org.apache.tomcat.jdbc.pool.interceptor.ResetAbandonedTimer ResetAbandonedTimer} resets the timer upon any
     * activity on the connection, upon any statement execution and upon any read of a result set, whether the operation
     * succeeded or failed. {@link org.apache.tomcat.jdbc.pool.interceptor.ConnectionState ConnectionState} caches the
     * auto commit, read only, transaction isolation and catalog settings to avoid round trips to the DB. The default
     * value is null.
     *
     * @param jdbcInterceptors the interceptors that are used for connections. Example format:
     *                             'ConnectionState(useEquals=true,fast=yes);ResetAbandonedTimer'
     */
    void setJdbcInterceptors(String jdbcInterceptors);

    /**
     * Returns the {@link #getJdbcInterceptors()} as an array of objects with properties and the classes.
     *
     * @return an array of interceptors that have been configured
     */
    InterceptorDefinition[] getJdbcInterceptorsAsArray();


    /**
     * If set to true, the connection pool creates a {@link org.apache.tomcat.jdbc.pool.jmx.ConnectionPoolMBean} object
     * that can be registered with JMX to receive notifications and state about the pool. The ConnectionPool object
     * doesn't register itself, as there is no way to keep a static non changing ObjectName across JVM restarts.
     *
     * @return true if the mbean object will be created upon startup.
     */
    boolean isJmxEnabled();

    /**
     * If set to true, the connection pool creates a {@link org.apache.tomcat.jdbc.pool.jmx.ConnectionPoolMBean} object
     * that can be registered with JMX to receive notifications and state about the pool. The ConnectionPool object
     * doesn't register itself, as there is no way to keep a static non changing ObjectName across JVM restarts.
     *
     * @param jmxEnabled set to true if the mbean object should be created upon startup.
     */
    void setJmxEnabled(boolean jmxEnabled);

    /**
     * Returns true if the pool sweeper is enabled for the connection pool. The pool sweeper is enabled if any settings
     * that require async intervention in the pool are turned on. Implementations are expected to run the background
     * maintenance whenever <code>
     * boolean timer = getTimeBetweenEvictionRunsMillis()&gt;0;
     * boolean result = timer &amp;&amp; (isRemoveAbandoned() &amp;&amp; getRemoveAbandonedTimeout()&gt;0);
     * result = result || (timer &amp;&amp; getSuspectTimeout()&gt;0);
     * result = result || (timer &amp;&amp; isTestWhileIdle());
     * result = result || (timer &amp;&amp; getMinEvictableIdleTimeMillis()&gt;0);
     * result = result || (timer &amp;&amp; getMaxAge()&gt;0);
     * return result;
     * </code> so enabling the maintenance when any one of these triggers is turned on satisfies the contract. With the
     * defaults shipped by {@link PoolProperties} the sweeper is enabled. When it runs, the background cleaner thread
     * checks for abandoned connections when {@link #isRemoveAbandoned()} is set, marks and reports connections that
     * exceeded {@link #getSuspectTimeout()}, evicts idle connections towards {@link #getMinIdle()}, validates idle
     * connections when {@link #isTestWhileIdle()} is set and reconnects idle connections that exceeded
     * {@link #getMaxAge()}. While the sweeper is enabled, the pool also takes the per-connection lock when borrowing
     * and returning connections (the same lock {@link #getUseLock()} forces on) and returned connections are kept
     * beyond {@link #getMaxIdle()}, letting the idle pool grow towards {@link #getMaxActive()} as the cleaner trims it.
     *
     * @return true if a background thread is or will be enabled for this pool
     */
    boolean isPoolSweeperEnabled();

    /**
     * Set to true if you wish the <code>ProxyConnection</code> class to use <code>String.equals</code> instead of
     * <code>==</code> when comparing method names. This property does not apply to added interceptors as those are
     * configured individually. The default value is <code>true</code>.
     *
     * @return true if pool uses {@link String#equals(Object)} instead of == when comparing method names on
     *             {@link java.sql.Connection} methods
     */
    boolean isUseEquals();

    /**
     * Set to true if you wish the <code>ProxyConnection</code> class to use <code>String.equals</code> instead of
     * <code>==</code> when comparing method names. This property does not apply to added interceptors as those are
     * configured individually. The default value is <code>true</code>.
     *
     * @param useEquals set to true if the pool should use {@link String#equals(Object)} instead of == when comparing
     *                      method names on {@link java.sql.Connection} methods
     */
    void setUseEquals(boolean useEquals);

    /**
     * Time in milliseconds to keep this connection before reconnecting. When a connection is idle, returned to the pool
     * or borrowed from the pool, the pool will check to see if the ((now - time-when-connected) &gt; maxAge) has been
     * reached, and if so, it reconnects. Note that the age of idle connections will only be checked if
     * {@link #getTimeBetweenEvictionRunsMillis()} returns a value greater than 0. The default value is 0, which implies
     * that connections will be left open and no age checks will be done. This is a useful setting for database sessions
     * that leak memory as it ensures that the session will have a finite life span.
     *
     * @return the time in milliseconds a connection will be open for when used
     */
    long getMaxAge();

    /**
     * Time in milliseconds to keep this connection before reconnecting. When a connection is idle, returned to the pool
     * or borrowed from the pool, the pool will check to see if the ((now - time-when-connected) &gt; maxAge) has been
     * reached, and if so, it reconnects. Note that the age of idle connections will only be checked if
     * {@link #getTimeBetweenEvictionRunsMillis()} returns a value greater than 0. The default value is 0, which implies
     * that connections will be left open and no age checks will be done. This is a useful setting for database sessions
     * that leak memory as it ensures that the session will have a finite life span.
     *
     * @param maxAge the time in milliseconds a connection will be open for when used
     */
    void setMaxAge(long maxAge);

    /**
     * Return true if a lock should be used when operations are performed on the connection object. Should be set to
     * false unless you plan to have a background thread of your own doing idle and abandon checking such as JMX
     * clients. If the pool sweeper is enabled, then the lock will automatically be used regardless of this setting.
     *
     * @return true if a lock is used.
     */
    boolean getUseLock();

    /**
     * Set to true if a lock should be used when operations are performed on the connection object. Should be set to
     * false unless you plan to have a background thread of your own doing idle and abandon checking such as JMX
     * clients. If the pool sweeper is enabled, then the lock will automatically be used regardless of this setting.
     *
     * @param useLock set to true if a lock should be used on connection operations
     */
    void setUseLock(boolean useLock);

    /**
     * Similar to {@link #setRemoveAbandonedTimeout(int)} but instead of treating the connection as abandoned, and
     * potentially closing the connection, this simply logs the warning if {@link #isLogAbandoned()} returns true. If
     * this value is equal or less than 0, no suspect checking will be performed. Suspect checking only takes place if
     * the timeout value is larger than 0 and the connection was not abandoned or if abandon check is disabled. If a
     * connection is suspect a WARN message gets logged and a JMX notification gets sent once.
     *
     * @param seconds - the amount of time in seconds that has to pass before a connection is marked suspect.
     */
    void setSuspectTimeout(int seconds);

    /**
     * Returns the time in seconds to pass before a connection is marked an abandoned suspect. Any value lesser than or
     * equal to 0 means the check is disabled.
     *
     * @return Returns the time in seconds to pass before a connection is marked an abandoned suspect.
     */
    int getSuspectTimeout();

    /**
     * Injects a datasource that will be used to retrieve/create connections. If a data source is set, the
     * {@link PoolConfiguration#getUrl()} and {@link PoolConfiguration#getDriverClassName()} methods are ignored and not
     * used by the pool. If either the {@link PoolConfiguration#getUsername()} or the
     * {@link PoolConfiguration#getPassword()} value is set, the method {@link javax.sql.DataSource#getConnection(String,
     * String)} method will be called with both values, passing the unset one as {@code null}, instead of the
     * {@link javax.sql.DataSource#getConnection()} method; when both are unset, the no-argument method is used. If the
     * data source implements {@link javax.sql.XADataSource} the methods {@link javax.sql.XADataSource#getXAConnection()}
     * and {@link javax.sql.XADataSource#getXAConnection(String,String)} will be invoked on the same rule. If it implements
     * {@link javax.sql.ConnectionPoolDataSource} the methods
     * {@link javax.sql.ConnectionPoolDataSource#getPooledConnection()} and
     * {@link javax.sql.ConnectionPoolDataSource#getPooledConnection(String,String)} will be invoked instead.
     * <p>
     * If the object implements more than one of these interfaces, {@link javax.sql.XADataSource} takes precedence over
     * {@link javax.sql.DataSource}, and {@link javax.sql.DataSource} takes precedence over
     * {@link javax.sql.ConnectionPoolDataSource}.
     * <p>
     * A provider that requires both credential arguments or rejects a null one makes a configuration with only one of
     * the credentials set fail; the two-argument method is called with the unset value as {@code null}. Configure both
     * credentials, or configure neither so the provider's no-argument method and its own defaults are used. A provider
     * that treats a null password as an empty password rather than its configured default can also authenticate
     * differently than the pool configuration suggests.
     * <p>
     * A change on a running pool applies to connections established from then on. An existing idle or in-use pooled
     * connection keeps the session it already holds until that connection is evicted, expires, or is re-established for
     * another reason; changing the data source does not move those sessions to the new provider.
     *
     * @param ds the {@link javax.sql.DataSource} to be used for creating connections to be pooled.
     */
    void setDataSource(Object ds);

    /**
     * Returns a datasource, if one exists that is being used to create connections. This method will return null if the
     * pool is using a {@link java.sql.Driver}
     *
     * @return the backing object - a {@link javax.sql.DataSource}, {@link javax.sql.XADataSource} or
     *             {@link javax.sql.ConnectionPoolDataSource} - used for creating connections to be pooled, or null if a
     *             Driver is used.
     */
    Object getDataSource();

    /**
     * Configures a JNDI name for the backing data source. Instead of injecting the object through
     * {@link PoolConfiguration#setDataSource(Object)}, this names it. The name is resolved by
     * {@link DataSourceFactory}, which looks it up when the pool is created through the factory and JNDI path and
     * injects the found object through {@link PoolConfiguration#setDataSource(Object)}; after that lookup,
     * {@link PoolConfiguration#getDataSource()} does not return null. Nothing else performs the lookup: set on a pool
     * configured programmatically, the property never becomes a data source and the pool keeps connecting through the
     * driver properties.
     *
     * @param jndiDS the JNDI name of the data source to wrap
     */
    void setDataSourceJNDI(String jndiDS);

    /**
     * Returns the JNDI string configured for data source usage.
     *
     * @return the JNDI string or null if not set
     */
    String getDataSourceJNDI();

    /**
     * Returns true if the call {@link DataSource#getConnection(String, String) getConnection(username,password)} is
     * allowed. This is used for when the pool is used by an application accessing multiple schemas. There is a
     * performance impact turning this option on.
     *
     * @return true if {@link DataSource#getConnection(String, String) getConnection(username,password)} is honored,
     *             false if it is ignored.
     */
    boolean isAlternateUsernameAllowed();

    /**
     * Set to true if the call {@link DataSource#getConnection(String, String) getConnection(username,password)} is
     * allowed and honored. This is used for when the pool is used by an application accessing multiple schemas. There
     * is a performance impact turning this option on, even when not used due to username checks.
     *
     * @param alternateUsernameAllowed - set true if {@link DataSource#getConnection(String, String)
     *                                     getConnection(username,password)} is honored, false if it is to be ignored.
     */
    void setAlternateUsernameAllowed(boolean alternateUsernameAllowed);

    /**
     * Set to true if you want the connection pool to commit any pending transaction when a connection is returned. The
     * default value is false, as this could result in committing data. This parameter is ignored if
     * {@link #setRollbackOnReturn(boolean)} is also set to true. The commit is only performed when the returned
     * connection is actually in a transaction. A transaction is inferred from
     * {@link java.sql.Connection#getAutoCommit()} returning false: a transaction a driver or raw SQL leaves open
     * while auto-commit is true is outside this handling.
     *
     * @param commitOnReturn set to true if the pool should call {@link java.sql.Connection#commit()} when a connection
     *                           is returned to the pool. Default is false
     */
    void setCommitOnReturn(boolean commitOnReturn);

    /**
     * Returns whether the pool commits any pending transaction when a connection is returned. See
     * {@link PoolConfiguration#setCommitOnReturn(boolean)} for details.
     *
     * @return {@code true} if the pool should commit when a connection is returned to it
     */
    boolean getCommitOnReturn();

    /**
     * Set to true if you want the connection pool to rollback any pending transaction when a connection is returned.
     * The default value is false, as this could result in discarding data the application has not committed. The
     * rollback is only performed when the returned connection is actually in a transaction, inferred from
     * {@link java.sql.Connection#getAutoCommit()} returning false; a transaction a driver or raw SQL leaves open while
     * auto-commit is true is outside this handling.
     *
     * @param rollbackOnReturn set to true if the pool should call {@link java.sql.Connection#rollback()} when a
     *                             connection is returned to the pool. Default is false
     */
    void setRollbackOnReturn(boolean rollbackOnReturn);

    /**
     * Returns whether the pool rolls back any pending transaction when a connection is returned. See
     * {@link PoolConfiguration#setRollbackOnReturn(boolean)} for details.
     *
     * @return {@code true} if the pool should rollback when a connection is returned to it
     */
    boolean getRollbackOnReturn();

    /**
     * Set to true if you want the connection pool to roll back any pending transaction when a connection is
     * abandoned. The default value is false. The rollback runs before the physical connection is closed, so a driver
     * that commits on close - Oracle is the usual example - cannot commit work the application left uncommitted. This
     * is independent of {@link #setRollbackOnReturn(boolean)}: that option applies only when a connection is returned
     * to the pool, not when the pool takes an abandoned connection out of service.
     * <p>
     * The rollback is only performed when the abandoned connection is actually in a transaction, inferred from
     * {@link java.sql.Connection#getAutoCommit()} returning false; a transaction a driver or raw SQL leaves open while
     * auto-commit is true is outside this handling. A rollback failure is logged and the connection is still closed,
     * because an abandoned session cannot be returned to the pool.
     *
     * @param rollbackOnAbandon set to true if the pool should call {@link java.sql.Connection#rollback()} before
     *                              closing an abandoned connection. Default is false
     */
    void setRollbackOnAbandon(boolean rollbackOnAbandon);

    /**
     * Returns whether the pool rolls back any pending transaction when a connection is abandoned. See
     * {@link PoolConfiguration#setRollbackOnAbandon(boolean)} for details.
     *
     * @return {@code true} if the pool should rollback before closing an abandoned connection
     */
    boolean getRollbackOnAbandon();

    /**
     * Stores the value of the deprecated {@code useDisposableConnectionFacade} property. The pool always wraps the
     * connection handle in a facade that disallows use of the connection after {@link java.sql.Connection#close()} has
     * been called, whatever value is stored here.
     *
     * @param useDisposableConnectionFacade the configured value, retained but without effect
     *
     * @deprecated The disposable connection facade is always used, so this property no longer has any effect. Setting
     *                 it to <code>false</code> used to hand out connection handles that stayed usable, or worse, able
     *                 to return and drive the connection of a later borrower.
     */
    @Deprecated
    void setUseDisposableConnectionFacade(boolean useDisposableConnectionFacade);

    /**
     * Returns the value stored for the deprecated {@code useDisposableConnectionFacade} property. The pool always wraps
     * the connection handle in a facade that disallows use of the connection after {@link java.sql.Connection#close()}
     * has been called, whatever value is returned here.
     *
     * @return the configured value, retained but without effect
     *
     * @deprecated The disposable connection facade is always used, so this property no longer has any effect.
     */
    @Deprecated
    boolean getUseDisposableConnectionFacade();

    /**
     * Set to true if you wish that errors from validation should be logged as error messages.
     *
     * @param logValidationErrors set to true to log validation errors
     */
    void setLogValidationErrors(boolean logValidationErrors);

    /**
     * Returns true if errors that happen during validation will be logged
     *
     * @return true if errors that happen during validation will be logged
     */
    boolean getLogValidationErrors();

    /**
     * Returns true if the pool is configured to propagate interrupt state of a thread. A thread waiting for a
     * connection, can have its wait interrupted, and by default will clear the interrupt flag and throw a
     * {@link java.sql.SQLException} reporting the interrupted wait, with the {@link InterruptedException} as its cause.
     *
     * @return true if the pool is configured to propagate and not clear the thread interrupt state
     */
    boolean getPropagateInterruptState();

    /**
     * Configure the pool to propagate interrupt state for interrupted threads waiting for a connection A thread waiting
     * for a connection, can have its wait interrupted, and by default will clear the interrupt flag and throw a
     * {@link java.sql.SQLException} reporting the interrupted wait, with the {@link InterruptedException} as its cause.
     * If set to true, this behavior will change, while the {@link java.sql.SQLException} is still thrown, the threads
     * interrupted state is still set.
     *
     * @param propagateInterruptState - set to true to not clear, but propagate, a threads interrupted state.
     */
    void setPropagateInterruptState(boolean propagateInterruptState);

    /**
     * Set to true if you want to ignore error of connection creation while initializing the pool. Set to false if you
     * want to fail the initialization of the pool by throwing exception.
     *
     * @param ignoreExceptionOnPreLoad set to true if you want to ignore error of connection creation while initializing
     *                                     the pool.
     */
    void setIgnoreExceptionOnPreLoad(boolean ignoreExceptionOnPreLoad);

    /**
     * Returns whether exceptions during connection creation at pool initialization should be ignored. See
     * {@link PoolConfiguration#setIgnoreExceptionOnPreLoad(boolean)} for details.
     *
     * @return {@code true} to ignore exceptions during pre-load
     */
    boolean isIgnoreExceptionOnPreLoad();

    /**
     * Stores the value of the deprecated {@code useStatementFacade} property. The pool always wraps the statements it
     * hands out - and the result sets read from them - in a facade, whatever value is stored here. That facade answers
     * {@code equals()}, {@code hashCode()} and {@code toString()} on closed statements, answers
     * {@link java.sql.Statement#getConnection()} with the pooled connection the statement was created from, and stops
     * the statement and its result sets from working once that connection has been returned to the pool.
     *
     * @param useStatementFacade the configured value, retained but without effect
     *
     * @deprecated The statement facade is always used, so this property no longer has any effect. Setting it to
     *                 <code>false</code> used to leave statement and result set handles usable after the borrow they
     *                 came from had ended, so a handle kept by the application could go on executing on the session the
     *                 next borrower held, and {@link java.sql.Statement#getConnection()} returned the driver's own
     *                 connection, which survives the borrow and bypasses every configured interceptor.
     */
    @Deprecated
    void setUseStatementFacade(boolean useStatementFacade);

    /**
     * Returns the value stored for the deprecated {@code useStatementFacade} property. The pool always wraps the
     * statements it hands out - and the result sets read from them - in a facade, whatever value is returned here.
     *
     * @return the configured value, retained but without effect
     *
     * @deprecated The statement facade is always used, so this property no longer has any effect.
     */
    @Deprecated
    boolean getUseStatementFacade();
}
