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

import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.io.StringReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;


import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;
import org.apache.tomcat.jdbc.pool.util.ExceptionUtils;
import org.apache.tomcat.jdbc.pool.util.MessageFactory;

/**
 * Implementation of {@link PoolConfiguration} that holds the configuration properties for a connection pool.
 * <p>
 * The setters that maintain the database properties, the credentials, the validator, the interceptor list and the
 * initialization statement list publish their changes under this instance's monitor, which is also the monitor
 * {@link #clone()} and serialization take.
 * Those setters are the snapshot boundary for the state they own. Setters that assign a single plain field do not take
 * the monitor, so a copy taken under it is not a consistent snapshot of those fields against a concurrent write.
 * <p>
 * This class is a programmatic configuration surface and returns raw configured values: {@link #getPassword()},
 * {@link #getUrl()}, {@link #getConnectionProperties()}, {@link #getInitSQL()}, {@link #getInitSQLs()},
 * {@link #getValidationQuery()}, {@link #getJdbcInterceptors()} and the database-properties entries are not masked
 * here. The bean ({@link DataSourceProxy}) and JMX
 * ({@link org.apache.tomcat.jdbc.pool.jmx.ConnectionPool}) surfaces that publish the same configuration mask
 * credentials for display; code that exposes configuration across a security boundary should use those masked
 * accessors rather than this object.
 */
public class PoolProperties implements PoolConfiguration, Cloneable, Serializable {

    private static final long serialVersionUID = -8519283440854213745L;
    private static final Log log = LogFactory.getLog(PoolProperties.class);

    /** The mask the {@link #toString()} dump prints in place of a password. */
    private static final String PASSWORD_MASK = "********";

    /** The display placeholder printed in place of SQL statement text. */
    private static final String SQL_MASK = "<sql>";

    /**
     * Constructs a PoolProperties with default values and a generated default pool name. The counter makes the names of
     * programmatically built pools distinct within this class loader; container-managed pools are given their own name
     * before they start.
     */
    public PoolProperties() {
        this("Tomcat Connection Pool[" + (poolCounter.addAndGet(1)) + "]");
    }

    /**
     * Constructs a PoolProperties carrying the given name without consuming a default-name counter value. Snapshot
     * copies use this: they carry the source configuration's name and are not pools of their own.
     *
     * @param name the pool name, possibly {@code null}
     */
    private PoolProperties(String name) {
        this.name = name;
    }

    /**
     * Default maximum number of active connections.
     */
    public static final int DEFAULT_MAX_ACTIVE = 100;

    /**
     * Counter for tracking the number of pools created.
     */
    protected static final AtomicInteger poolCounter = new AtomicInteger(0);
    /** Database-specific properties. */
    private volatile Properties dbProperties = new Properties();
    /** The JDBC connection URL. */
    private volatile String url = null;
    /** The JDBC driver class name. */
    private volatile String driverClassName = null;
    /** The default auto-commit setting for connections. */
    private volatile Boolean defaultAutoCommit = null;
    /** The default read-only setting for connections. */
    private volatile Boolean defaultReadOnly = null;
    /** The default transaction isolation level. */
    private volatile int defaultTransactionIsolation = DataSourceFactory.UNKNOWN_TRANSACTIONISOLATION;
    /** The default catalog for connections. */
    private volatile String defaultCatalog = null;
    /** Additional connection properties. */
    private volatile String connectionProperties;
    /** Keys the last parse of {@link #connectionProperties} contributed to {@link #dbProperties}. */
    private volatile Set<String> connectionPropertyKeys = Collections.emptySet();
    /** The initial number of connections in the pool. */
    private volatile int initialSize = 10;
    /** The maximum number of active connections. */
    private volatile int maxActive = DEFAULT_MAX_ACTIVE;
    /** The maximum number of idle connections. */
    private volatile int maxIdle = maxActive;
    /**
     * The minimum number of idle connections, initialized once from
     * {@link #initialSize} at construction; a later change to
     * {@code initialSize} does not move it.
     */
    private volatile int minIdle = initialSize;
    /** The maximum wait time in milliseconds for a connection. */
    private volatile int maxWait = 30000;
    /** The SQL query used for validation. */
    private volatile String validationQuery;
    /** The validation query timeout in seconds. */
    private volatile int validationQueryTimeout = -1;
    /** The fully qualified class name of the validator. */
    private volatile String validatorClassName;
    /** The validator instance. */
    private transient volatile Validator validator;
    /** Whether to validate connections on borrow. */
    private volatile boolean testOnBorrow = false;
    /** Whether to validate connections on return. */
    private volatile boolean testOnReturn = false;
    /** Whether to validate idle connections. */
    private volatile boolean testWhileIdle = false;
    /** The time between eviction runs in milliseconds. */
    private volatile int timeBetweenEvictionRunsMillis = 5000;
    /** The number of connections to test per eviction run. */
    private volatile int numTestsPerEvictionRun;
    /** The minimum idle time before a connection is eligible for eviction. */
    private volatile int minEvictableIdleTimeMillis = 60000;
    /** Whether to allow access to the underlying connection. */
    private volatile boolean accessToUnderlyingConnectionAllowed = true;
    /** Whether to remove abandoned connections. */
    private volatile boolean removeAbandoned = false;
    /** The timeout in seconds for abandoned connection removal. */
    private volatile int removeAbandonedTimeout = 60;
    /** Whether to log abandoned connections. */
    private volatile boolean logAbandoned = false;
    /**
     * The pool name. A programmatically built configuration receives a generated default in its constructor; a
     * snapshot copy carries the source configuration's name instead. The counter is what makes the generated names
     * distinct within this class loader; upstream's default also carried the identity hash of this class object, which
     * identifies only the class loader that loaded it - the same value for every pool in a JVM - and so is not in the
     * name any more.
     */
    private volatile String name;
    /** The database password. */
    private volatile String password;
    /**
     * Whether {@link #setPassword(String)} explicitly cleared the password. A
     * cleared password must also stop a password supplied by the
     * {@code connectionProperties} string from authenticating connections when
     * there is no database-properties collection to remove it from.
     */
    private volatile boolean passwordCleared = false;
    /** The database username. */
    private volatile String username;
    /**
     * Whether {@link #setUsername(String)} explicitly cleared the user name. A
     * cleared user name must also stop a user name supplied by the
     * {@code connectionProperties} string from authenticating connections when
     * there is no database-properties collection to remove it from.
     */
    private volatile boolean usernameCleared = false;
    /** The validation interval in milliseconds. */
    private volatile long validationInterval = 3000;
    /** Whether JMX registration is enabled. */
    private volatile boolean jmxEnabled = true;
    /** The SQL to execute on connection creation. */
    private volatile String initSQL;
    /** The ordered SQL statements to execute on connection creation. */
    private volatile String[] initSQLs;
    /** Whether to validate connections on creation. */
    private volatile boolean testOnConnect = false;
    /** The JDBC interceptors configuration. */
    private volatile String jdbcInterceptors = null;
    /** Whether to use a fair queue for connection requests. */
    private volatile boolean fairQueue = true;
    /** Whether to use equals for object comparison. */
    private volatile boolean useEquals = true;
    /** The percentage threshold for abandoning connections. */
    private volatile int abandonWhenPercentageFull = 0;
    /** The maximum age of a connection in milliseconds. */
    private volatile long maxAge = 0;
    /** Whether to use locking for thread safety. */
    private volatile boolean useLock = false;
    /** The interceptor definitions. */
    private volatile InterceptorDefinition[] interceptors = null;
    /** The suspect timeout in seconds. */
    private volatile int suspectTimeout = 0;
    /** The underlying data source. */
    private volatile Object dataSource = null;
    /** The JNDI name of the data source. */
    private volatile String dataSourceJNDI = null;
    /** Whether alternate usernames are allowed. */
    private volatile boolean alternateUsernameAllowed = false;
    /** Whether to commit on connection return. */
    private volatile boolean commitOnReturn = false;
    /** Whether to rollback on connection return. */
    private volatile boolean rollbackOnReturn = false;
    /** Whether to rollback an abandoned connection before closing it. */
    private volatile boolean rollbackOnAbandon = false;
    /**
     * Whether to use a disposable connection facade.
     *
     * @deprecated The disposable connection facade is always used, so this property no longer has any effect.
     */
    @Deprecated
    private volatile boolean useDisposableConnectionFacade = true;
    /** Whether to log validation errors. */
    private volatile boolean logValidationErrors = false;
    /** Whether to propagate interrupt state. */
    private volatile boolean propagateInterruptState = false;
    /** Whether to ignore exceptions during pre-load. */
    private volatile boolean ignoreExceptionOnPreLoad = false;
    /**
     * Whether to use a statement facade.
     *
     * @deprecated The statement facade is always used, so this property no longer has any effect.
     */
    @Deprecated
    private volatile boolean useStatementFacade = true;

    @Override
    public void setAbandonWhenPercentageFull(int percentage) {
        if (percentage < 0) {
            abandonWhenPercentageFull = 0;
        } else if (percentage > 100) {
            abandonWhenPercentageFull = 100;
        } else {
            abandonWhenPercentageFull = percentage;
        }
    }

    @Override
    public int getAbandonWhenPercentageFull() {
        return abandonWhenPercentageFull;
    }

    @Override
    public boolean isFairQueue() {
        return fairQueue;
    }

    @Override
    public void setFairQueue(boolean fairQueue) {
        this.fairQueue = fairQueue;
    }

    @Override
    public boolean isAccessToUnderlyingConnectionAllowed() {
        return accessToUnderlyingConnectionAllowed;
    }


    @Override
    public String getConnectionProperties() {
        return connectionProperties;
    }


    @Override
    public Properties getDbProperties() {
        return dbProperties;
    }


    @Override
    public Boolean isDefaultAutoCommit() {
        return defaultAutoCommit;
    }


    @Override
    public String getDefaultCatalog() {
        return defaultCatalog;
    }


    @Override
    public Boolean isDefaultReadOnly() {
        return defaultReadOnly;
    }


    @Override
    public int getDefaultTransactionIsolation() {
        return defaultTransactionIsolation;
    }


    @Override
    public String getDriverClassName() {
        return driverClassName;
    }


    @Override
    public int getInitialSize() {
        return initialSize;
    }


    @Override
    public boolean isLogAbandoned() {
        return logAbandoned;
    }


    @Override
    public int getMaxActive() {
        return maxActive;
    }


    @Override
    public int getMaxIdle() {
        return maxIdle;
    }


    @Override
    public int getMaxWait() {
        return maxWait;
    }


    @Override
    public int getMinEvictableIdleTimeMillis() {
        return minEvictableIdleTimeMillis;
    }


    @Override
    public int getMinIdle() {
        return minIdle;
    }


    @Override
    public String getName() {
        return name;
    }


    @Override
    public int getNumTestsPerEvictionRun() {
        return numTestsPerEvictionRun;
    }


    @Override
    public String getPassword() {
        return password;
    }


    /**
     * Whether the password was explicitly cleared with {@link #setPassword(String)}. The connect path uses this to
     * remove a password carried by the {@code connectionProperties} string when there is no database-properties
     * collection to remove it from.
     *
     * @return {@code true} if the password was explicitly cleared
     */
    boolean isPasswordCleared() {
        return passwordCleared;
    }


    @Override
    public String getPoolName() {
        return getName();
    }


    @Override
    public boolean isRemoveAbandoned() {
        return removeAbandoned;
    }


    @Override
    public int getRemoveAbandonedTimeout() {
        return removeAbandonedTimeout;
    }


    @Override
    public boolean isTestOnBorrow() {
        return testOnBorrow;
    }


    @Override
    public boolean isTestOnReturn() {
        return testOnReturn;
    }


    @Override
    public boolean isTestWhileIdle() {
        return testWhileIdle;
    }


    @Override
    public int getTimeBetweenEvictionRunsMillis() {
        return timeBetweenEvictionRunsMillis;
    }


    @Override
    public String getUrl() {
        return url;
    }


    @Override
    public String getUsername() {
        return username;
    }


    /**
     * Whether the user name was explicitly cleared with {@link #setUsername(String)}. The connect path uses this to
     * remove a user name carried by the {@code connectionProperties} string when there is no database-properties
     * collection to remove it from.
     *
     * @return {@code true} if the user name was explicitly cleared
     */
    boolean isUsernameCleared() {
        return usernameCleared;
    }


    @Override
    public String getValidationQuery() {
        return validationQuery;
    }

    @Override
    public int getValidationQueryTimeout() {
        return validationQueryTimeout;
    }

    @Override
    public void setValidationQueryTimeout(int validationQueryTimeout) {
        this.validationQueryTimeout = validationQueryTimeout;
    }


    @Override
    public String getValidatorClassName() {
        return validatorClassName;
    }


    @Override
    public Validator getValidator() {
        return validator;
    }

    @Override
    public synchronized void setValidator(Validator validator) {
        this.validator = validator;
        if (validator != null) {
            this.validatorClassName = validator.getClass().getName();
        } else {
            this.validatorClassName = null;
        }
    }


    @Override
    public long getValidationInterval() {
        return validationInterval;
    }


    @Override
    public String getInitSQL() {
        return initSQL;
    }


    @Override
    public Collection<String> getInitSQLs() {
        String[] statements = initSQLs;
        if (statements == null) {
            return Collections.emptyList();
        }
        return Collections.unmodifiableList(Arrays.asList(statements.clone()));
    }


    @Override
    public boolean isTestOnConnect() {
        return testOnConnect;
    }


    @Override
    public String getJdbcInterceptors() {
        return jdbcInterceptors;
    }


    /**
     * {@inheritDoc}
     *
     * <p>The string is parsed on first use and the result cached. The check,
     * the parse and the publish run inside this one synchronized method, under
     * the same lock {@link #setJdbcInterceptors(String)} takes to clear the
     * cache: a parse that read the previous value of the string can therefore
     * never store its result back after a reconfiguration cleared it, which is
     * what would leave every later caller on the discarded interceptor chain
     * for good. The string is read once into a local so the parse works on a
     * single snapshot. A malformed value throws before the cache is written, so
     * a later call parses the then-current value again. The lock is never held
     * over interceptor class loading: an {@link InterceptorDefinition} parsed
     * from the string only keeps the class name, and those classes are loaded
     * later by the pool, outside this lock.</p>
     *
     * <p>The returned array is a copy, so a caller cannot change the cached
     * definition array or the chain later connections build. The definitions
     * it holds are shared and must be treated as read-only.</p>
     */
    @Override
    public synchronized InterceptorDefinition[] getJdbcInterceptorsAsArray() {
        if (interceptors == null) {
            // Read once: the parse below must work on a single snapshot.
            String interceptorList = jdbcInterceptors;
            if (interceptorList == null) {
                interceptors = new InterceptorDefinition[0];
            } else {
                List<String> interceptorValues = splitInterceptorDefinitions(interceptorList);
                List<InterceptorDefinition> definitions =
                        new ArrayList<>(interceptorValues.size() + 1);
                // Always add the trap interceptor to the mix
                definitions.add(new InterceptorDefinition(TrapException.class));
                for (String segment : interceptorValues) {
                    int propIndex = segment.indexOf('(');
                    String name;
                    String propsAsString = null;
                    if (propIndex < 0) {
                        name = segment.trim();
                        if (name.indexOf(')') >= 0) {
                            throw invalidInterceptorDefinition(segment);
                        }
                    } else {
                        int endIndex = findClosingParenthesis(segment, propIndex);
                        if (endIndex < 0) {
                            throw invalidInterceptorDefinition(segment);
                        }
                        if (!segment.substring(endIndex + 1).trim().isEmpty()) {
                            // Silently ignoring text after the closing
                            // parenthesis would apply a configuration other
                            // than the one written.
                            throw invalidInterceptorDefinition(segment);
                        }
                        name = segment.substring(0, propIndex).trim();
                        propsAsString = segment.substring(propIndex + 1, endIndex);
                    }
                    if (name.isEmpty()) {
                        // A leading or doubled separator, or a segment that
                        // opens straight on "(", leaves no interceptor name:
                        // there is nothing to load, and a definition without
                        // a class name fails the whole pool start later, on
                        // the generated "...pool.interceptor." class, with a
                        // message naming nothing. The definition splitter keeps
                        // empty segments and the property parse tolerates a
                        // redundant separator inside the parentheses, so
                        // skipping the empty name makes a redundant separator
                        // cosmetic throughout the syntax rather than fatal.
                        continue;
                    }
                    InterceptorDefinition definition = new InterceptorDefinition(name);
                    if (propsAsString != null) {
                        for (String prop : splitInterceptorProperties(propsAsString)) {
                            if (prop.trim().isEmpty()) {
                                // An empty segment comes from Name(), Name( )
                                // or a redundant separator: there is no property
                                // to add, so tolerate it rather than fail the
                                // whole pool start on a cosmetic spelling
                                continue;
                            }
                            int pidx = prop.indexOf('=');
                            if (pidx < 0) {
                                throw new IllegalArgumentException(MessageFactory.get(
                                        "poolProperties.invalidInterceptorProperty", prop.trim(),
                                        maskInterceptorCredentials(segment)));
                            }
                            String propName = prop.substring(0, pidx).trim();
                            String propValue = prop.substring(pidx + 1).trim();
                            definition.addProperty(new InterceptorProperty(propName, propValue));
                        }
                    }
                    definitions.add(definition);
                }
                interceptors = definitions.toArray(new InterceptorDefinition[0]);
            }
        }
        return interceptors.clone();
    }


    /**
     * Splits an interceptor definition list at semicolons that are not inside
     * parentheses, so a property value or a nested property list may carry a
     * semicolon without ending its definition. Empty segments are kept for the
     * caller to tolerate.
     *
     * @param value the configured interceptor list
     *
     * @return the definition segments
     */
    private static List<String> splitInterceptorDefinitions(String value) {
        List<String> segments = new ArrayList<>();
        int start = 0;
        int depth = 0;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')' && depth > 0) {
                depth--;
            } else if (c == ';' && depth == 0) {
                segments.add(value.substring(start, i));
                start = i + 1;
            }
        }
        segments.add(value.substring(start));
        return segments;
    }


    /**
     * Finds the parenthesis matching the one at {@code openIndex}, honoring
     * nested parentheses inside a property value.
     *
     * @param value     the segment containing the opening parenthesis
     * @param openIndex the index of the opening parenthesis
     *
     * @return the index of the matching closing parenthesis, or {@code -1}
     */
    private static int findClosingParenthesis(String value, int openIndex) {
        int depth = 0;
        for (int i = openIndex; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }


    /**
     * Splits an interceptor property list at commas that are not inside
     * parentheses, so a value may carry a parenthesized list containing
     * commas. Empty segments are kept for the caller to tolerate.
     *
     * @param props the property list text
     *
     * @return the property segments
     */
    private static List<String> splitInterceptorProperties(String props) {
        List<String> segments = new ArrayList<>();
        int start = 0;
        int depth = 0;
        for (int i = 0; i < props.length(); i++) {
            char c = props.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')' && depth > 0) {
                depth--;
            } else if (c == ',' && depth == 0) {
                segments.add(props.substring(start, i));
                start = i + 1;
            }
        }
        segments.add(props.substring(start));
        return segments;
    }


    /**
     * Builds the failure for an interceptor definition whose parentheses or
     * trailing text cannot be parsed, with credentials in the definition
     * masked.
     *
     * @param segment the malformed definition segment
     *
     * @return the named failure
     */
    private static IllegalArgumentException invalidInterceptorDefinition(String segment) {
        return new IllegalArgumentException(MessageFactory.get(
                "poolProperties.invalidInterceptorDefinition", maskInterceptorCredentials(segment)));
    }


    @Override
    public void setAccessToUnderlyingConnectionAllowed(boolean accessToUnderlyingConnectionAllowed) {
    }


    /**
     * Stores the connection properties string and parses the pairs into the
     * database properties the pool connects with. The pairs contributed by the
     * previous value of the string are removed first, so reconfiguring a running
     * pool with a reduced or cleared string really stops sending the dropped
     * properties to the driver instead of leaving them merged in. Entries the
     * string never contributed, such as the {@code user} and {@code password}
     * injected by {@link DataSourceFactory#parsePoolProperties(Properties)} or
     * mirrored in by {@link DataSourceProxy}, are kept, and while a
     * {@code username}/{@code password} field is set its entry holds the
     * field's value even when this string names that key, the rule the
     * credential setters establish. A configuration whose
     * database properties are {@code null} only stores the raw string, as there
     * is no property collection to parse into; the connect path still parses
     * the string when it builds the driver properties, so the null collection
     * does not make the configured pairs inert. When there is a collection, the
     * string is parsed into it before any state is touched, so a value the
     * parser rejects - a malformed Unicode
     * escape - leaves the previous configuration fully in place
     * along with the exception. The remove and re-add run inside
     * this one synchronized method; an unsynchronised reader of the database
     * properties, which {@link #getDbProperties()} has always handed out live,
     * can therefore observe the contributed keys briefly missing.
     *
     * @param connectionProperties the property string with semicolon-separated
     *                             key=value pairs, or {@code null} to clear it
     */
    @Override
    public synchronized void setConnectionProperties(String connectionProperties) {
        // A blank string is the unset value, as the JNDI factory has always
        // treated it: storing it would make the getter report a value that was
        // never configured while the effective behaviour is "no pairs".
        if (connectionProperties != null && connectionProperties.trim().isEmpty()) {
            connectionProperties = null;
        }
        String previousConnectionProperties = this.connectionProperties;
        Properties dbProps = getDbProperties();
        // Parse into a fresh collection before anything is mutated: that is
        // what tells apart the keys this string contributes from the ones
        // dbProperties holds from elsewhere, and a string the parse rejects
        // must not have cost the previous configuration its pairs yet. When
        // there is no collection, the parse is only needed to see whether the
        // string declares a credential again, which clears the explicit-clear
        // marker; the connect path performs the parse that matters and reports
        // a malformed string there.
        Properties parsed;
        if (dbProps == null) {
            try {
                parsed = getProperties(connectionProperties, new Properties());
            } catch (RuntimeException x) {
                // The string is stored raw. A connect parses it and reports the
                // malformed value; the clear markers are left as they stand.
                parsed = null;
            }
        } else {
            parsed = getProperties(connectionProperties, new Properties());
        }
        this.connectionProperties = connectionProperties;
        if (parsed != null) {
            // Writing a string that names a credential is a fresh declaration
            // of that credential, so it re-enables a credential that was
            // explicitly cleared before the string was written.
            for (String key : parsed.stringPropertyNames()) {
                if (PoolUtilities.isUsernameKey(key)) {
                    usernameCleared = false;
                }
                if (PoolUtilities.isCredentialKey(key)) {
                    passwordCleared = false;
                }
            }
        }
        if (dbProps == null) {
            // The pairs have no collection to land in; nothing was contributed,
            // so there is nothing to track for a later removal either.
            connectionPropertyKeys = Collections.emptySet();
            return;
        }
        // Removing a key only reaches a directly present entry, so when the
        // collection is defaults-backed the removal can uncover the defaults
        // value instead of dropping the key. Detect that on each removal and,
        // if it happens, continue on a defaults-free copy that is published
        // instead of the live collection.
        Properties writable = dbProps;
        // A configuration serialized before this field existed deserializes
        // with it null, as field initializers do not run on deserialization.
        // The previous string is still part of that serialized state, so the
        // keys it contributed can be rebuilt from it instead of leaving them
        // in the collection for the life of the reconfiguration.
        if (connectionPropertyKeys == null) {
            if (previousConnectionProperties != null) {
                try {
                    Properties previous = getProperties(previousConnectionProperties, new Properties());
                    connectionPropertyKeys = new HashSet<>(previous.stringPropertyNames());
                } catch (RuntimeException x) {
                    // The old string is malformed and cannot name its keys; no
                    // tracking can be reconstructed for it.
                    connectionPropertyKeys = Collections.emptySet();
                }
            } else {
                connectionPropertyKeys = Collections.emptySet();
            }
        }
        for (String key : connectionPropertyKeys) {
            writable.remove(key);
            if (writable.getProperty(key) != null) {
                Properties copy = PoolUtilities.clone(writable);
                copy.remove(key);
                writable = copy;
            }
        }
        @SuppressWarnings("null")
        Set<String> keys = new HashSet<>(parsed.size());
        for (String key : parsed.stringPropertyNames()) {
            writable.setProperty(key, parsed.getProperty(key));
            keys.add(key);
        }
        // The credential setters' rule outlives the string: while a credential
        // field is set, its dbProperties entry holds the field's value, even
        // when this string named the key - DataSourceFactory injects the
        // configured username/password over the string's pairs, so a
        // reconfigure that drops the keys from the string must not strip
        // credentials the configuration still carries. The rule covers every
        // spelling of the credential, as the credential setters themselves do:
        // a pass, pwd, PASSWORD or USER pair the string carries must not
        // survive next to the canonical entry the field sets, or a driver that
        // recognizes one of those aliases can authenticate with the superseded
        // value. With the field unset this parse re-asserts nothing and the
        // entry is the string's own again. The entry can also be missing here
        // although the string names the key, because clearing a credential
        // takes the entry away whatever contributed it; this parse hands the
        // pair back - writing the string is a fresh declaration of what it
        // contributes.
        dbProperties = writable;
        if (username != null) {
            removeUsernameDbProperties(false);
            dbProperties.setProperty(PoolUtilities.PROP_USER, username);
        }
        if (password != null) {
            removeCredentialDbProperties(false);
            dbProperties.setProperty(PoolUtilities.PROP_PASSWORD, password);
        }
        connectionPropertyKeys = keys;
    }


    /**
     * Replaces the database properties the pool connects with. The keys tracked
     * from the last connection properties parse contributed to the previous
     * collection, not to the replacement, so the tracking is reset: the caller
     * owns whatever the new collection holds. The current
     * {@link #connectionProperties} string is not parsed into the replacement;
     * call {@link #setConnectionProperties(String)} after this method to
     * reapply it, or put the string's pairs in the replacement collection.
     *
     * @param dbProperties the new database properties, may be {@code null}
     */
    @Override
    public synchronized void setDbProperties(Properties dbProperties) {
        this.dbProperties = dbProperties;
        connectionPropertyKeys = Collections.emptySet();
    }


    @Override
    public void setDefaultAutoCommit(Boolean defaultAutoCommit) {
        this.defaultAutoCommit = defaultAutoCommit;
    }


    @Override
    public void setDefaultCatalog(String defaultCatalog) {
        this.defaultCatalog = defaultCatalog;
    }


    @Override
    public void setDefaultReadOnly(Boolean defaultReadOnly) {
        this.defaultReadOnly = defaultReadOnly;
    }


    @Override
    public void setDefaultTransactionIsolation(int defaultTransactionIsolation) {
        this.defaultTransactionIsolation = defaultTransactionIsolation;
    }


    @Override
    public void setDriverClassName(String driverClassName) {
        this.driverClassName = driverClassName;
    }


    @Override
    public void setInitialSize(int initialSize) {
        this.initialSize = initialSize;
    }


    @Override
    public void setLogAbandoned(boolean logAbandoned) {
        this.logAbandoned = logAbandoned;
    }


    @Override
    public void setMaxActive(int maxActive) {
        this.maxActive = maxActive;
    }


    @Override
    public void setMaxIdle(int maxIdle) {
        this.maxIdle = maxIdle;
    }


    @Override
    public void setMaxWait(int maxWait) {
        this.maxWait = maxWait;
    }


    @Override
    public void setMinEvictableIdleTimeMillis(int minEvictableIdleTimeMillis) {
        this.minEvictableIdleTimeMillis = minEvictableIdleTimeMillis;
    }


    @Override
    public void setMinIdle(int minIdle) {
        this.minIdle = minIdle;
    }


    @Override
    public void setName(String name) {
        this.name = name;
    }


    @Override
    public void setNumTestsPerEvictionRun(int numTestsPerEvictionRun) {
        this.numTestsPerEvictionRun = numTestsPerEvictionRun;
    }


    /**
     * Stores the password and, as {@link PoolConfiguration#setPassword(String)} promises, keeps the
     * {@code password} entry of the database properties in step with it.
     * <p>
     * Both halves have to be written together. The connect path clones the database properties and then lets a
     * non-null password override the copy, so while a password is set the entry is only what the override replaces;
     * once the password is removed there is nothing left to override with and the entry alone decides what the
     * driver is handed. A configuration that kept the two apart would therefore keep authenticating connections
     * with a credential that had been set aside. Writing them as one step matters for the same reason: a reader
     * that saw the field cleared but the entry still standing would be looking at exactly that state.
     * <p>
     * A configuration whose database properties are {@code null} has no collection to hold the entry, so only the
     * field is stored.
     * <p>
     * The removal covers the entry whatever put it there. A {@code connectionProperties} string that names
     * {@code password} contributes the same entry, and clearing the password takes that entry away as well: clearing
     * a credential has to win over every surface that still names the key, because it is the operation an operator
     * uses to stop a credential authenticating connections. The string is not modified, so
     * {@link #getConnectionProperties()} keeps reporting it and the next {@link #setConnectionProperties(String)}
     * whose value names the key applies that pair again. Retiring a credential the string carries means taking it
     * out of the string.
     *
     * @param password The password
     */
    @Override
    public synchronized void setPassword(String password) {
        this.password = password;
        this.passwordCleared = password == null;
        if (this.dbProperties != null) {
            // A non-null password replaces every spelling of the credential, not only the canonical
            // lower-case key: an older pass, pwd, passwd or PASSWORD entry must not keep authenticating
            // connections with the superseded value.
            removeCredentialDbProperties(password == null);
            if (password != null) {
                this.dbProperties.setProperty(PoolUtilities.PROP_PASSWORD, password);
            }
        }
    }


    /**
     * Removes every database property whose key is recognized as a password alias, so clearing the password also
     * stops a value configured as {@code pass}, {@code pwd} or {@code passwd} from still authenticating connections. When a new
     * password replaces the old one, the canonical entry is written again after this removal; the warning for a
     * credential the string still names is only wanted when the credential is actually being cleared.
     *
     * @param warnStringEntries whether to warn for each removed key the configured connection-properties string still
     *                              names
     */
    private void removeCredentialDbProperties(boolean warnStringEntries) {
        Properties props = this.dbProperties;
        if (props == null) {
            return;
        }
        // The keys have to be collected from the direct entries as well as the
        // resolved String names: stringPropertyNames() omits a key whose direct
        // value is not a String, and such an entry must still be removed.
        for (String key : allPropertyKeys(props)) {
            if (PoolUtilities.isCredentialKey(key)) {
                removeDbProperty(key);
                if (warnStringEntries) {
                    warnStringStillNamesCredential(key);
                }
            }
        }
    }


    /**
     * Removes every database property whose key names the user, ignoring case
     * and surrounding whitespace, so clearing the username also stops a value
     * configured as {@code USER} from still authenticating connections. A new
     * user name is written again after this removal.
     *
     * @param warnStringEntries whether to warn for each removed key the configured connection-properties string still
     *                              names
     */
    private void removeUsernameDbProperties(boolean warnStringEntries) {
        Properties props = this.dbProperties;
        if (props == null) {
            return;
        }
        for (String key : allPropertyKeys(props)) {
            if (PoolUtilities.isUsernameKey(key)) {
                removeDbProperty(key);
                if (warnStringEntries) {
                    warnStringStillNamesCredential(key);
                }
            }
        }
    }


    /**
     * Returns a snapshot of every String key a properties collection currently
     * resolves, including the keys whose only value is not a String. The
     * removal loops use the snapshot because removing an uncovered defaults
     * value can publish a replacement collection.
     *
     * @param props the properties to inspect
     *
     * @return the snapshot of String keys
     */
    private static Set<String> allPropertyKeys(Properties props) {
        Set<String> keys = new HashSet<>();
        for (Object key : props.keySet().toArray()) {
            if (key instanceof String) {
                keys.add((String) key);
            }
        }
        keys.addAll(props.stringPropertyNames());
        return keys;
    }


    @Override
    public void setRemoveAbandoned(boolean removeAbandoned) {
        this.removeAbandoned = removeAbandoned;
    }


    @Override
    public void setRemoveAbandonedTimeout(int removeAbandonedTimeout) {
        this.removeAbandonedTimeout = removeAbandonedTimeout;
    }


    @Override
    public void setTestOnBorrow(boolean testOnBorrow) {
        this.testOnBorrow = testOnBorrow;
    }


    @Override
    public void setTestWhileIdle(boolean testWhileIdle) {
        this.testWhileIdle = testWhileIdle;
    }


    @Override
    public void setTestOnReturn(boolean testOnReturn) {
        this.testOnReturn = testOnReturn;
    }


    @Override
    public void setTimeBetweenEvictionRunsMillis(int timeBetweenEvictionRunsMillis) {
        this.timeBetweenEvictionRunsMillis = timeBetweenEvictionRunsMillis;
    }


    @Override
    public void setUrl(String url) {
        this.url = url;
    }


    /**
     * Stores the user name and keeps the {@code user} entry of the database properties in step with it, for the
     * reason given on {@link #setPassword(String)}. A {@code null} user name likewise removes the entry whatever
     * contributed it, including a pair the {@code connectionProperties} string names; the key is matched ignoring
     * case and surrounding whitespace, so a {@code USER} spelling cannot keep authenticating connections either.
     *
     * @param username The user name
     */
    @Override
    public synchronized void setUsername(String username) {
        this.username = username;
        this.usernameCleared = username == null;
        if (this.dbProperties != null) {
            // A non-null user name replaces every spelling of the key, so an older USER entry cannot keep
            // authenticating connections with the superseded identity.
            removeUsernameDbProperties(username == null);
            if (username != null) {
                this.dbProperties.setProperty(PoolUtilities.PROP_USER, username);
            }
        }
    }


    /**
     * Removes an entry from the database properties, including a value that
     * the collection only resolves through a defaults table. A plain
     * {@link Properties#remove(Object)} reaches only a directly present entry,
     * so it would leave such a value in place - and the connect path
     * materializes it into the copy handed to the driver. The direct entry is
     * removed in place, and only when that uncovers a defaults value is the
     * result materialized into a defaults-free copy and published instead.
     * Called with the monitor held.
     *
     * @param key the property key to remove
     */
    private void removeDbProperty(String key) {
        Properties props = this.dbProperties;
        if (props == null) {
            return;
        }
        props.remove(key);
        if (props.getProperty(key) != null) {
            Properties copy = PoolUtilities.clone(props);
            copy.remove(key);
            this.dbProperties = copy;
        }
    }


    /**
     * Notes at warn level when clearing a credential has just removed an entry
     * that the configured {@code connectionProperties} string still names, so
     * the divergence between the reported configuration and the properties the
     * driver is handed is not silent. Names the key, never the value: the clear
     * is the operator's intent to retire the credential.
     *
     * @param key the credential key whose entry was removed
     */
    private void warnStringStillNamesCredential(String key) {
        // Called with the monitor held, which is also the one setConnectionProperties
        // publishes the tracking under.
        if (connectionPropertyKeys != null && connectionPropertyKeys.contains(key)) {
            log.warn(MessageFactory.get("poolProperties.credentialClearStripsStringEntry", key));
        }
    }


    @Override
    public void setValidationInterval(long validationInterval) {
        this.validationInterval = validationInterval;
    }


    /**
     * Stores the validation query through {@link #configuredStatement(String)}:
     * a blank query is the unset value it means, not a statement. A query that
     * carries anything is stored verbatim.
     *
     * @param validationQuery the query used for validation, or null or a blank
     *                            string if no validation query is set
     */
    @Override
    public void setValidationQuery(String validationQuery) {
        this.validationQuery = configuredStatement(validationQuery);
    }


    @Override
    public synchronized void setValidatorClassName(String className) {
        this.validatorClassName = className;

        validator = null;

        if (className == null) {
            return;
        }

        try {
            @SuppressWarnings("unchecked")
            Class<Validator> validatorClass = (Class<Validator>) ClassLoaderUtil.loadClass(className,
                    PoolProperties.class.getClassLoader(), Thread.currentThread().getContextClassLoader());
            validator = validatorClass.getConstructor().newInstance();
        } catch (ClassNotFoundException e) {
            log.warn(MessageFactory.get("poolProperties.validatorClassNotFound",
                    PoolUtilities.maskAndFlatten(className)), PoolUtilities.maskCredentials(e));
        } catch (ClassCastException e) {
            log.warn(MessageFactory.get("poolProperties.validatorNotValidator",
                    PoolUtilities.maskAndFlatten(className)), PoolUtilities.maskCredentials(e));
        } catch (IllegalAccessException e) {
            log.warn(MessageFactory.get("poolProperties.validatorInaccessible",
                    PoolUtilities.maskAndFlatten(className)), PoolUtilities.maskCredentials(e));
        } catch (ReflectiveOperationException | IllegalArgumentException | SecurityException e) {
            ExceptionUtils.handleThrowable(ExceptionUtils.unwrapInvocationTargetException(e));
            log.warn(MessageFactory.get("poolProperties.validatorCannotInstantiate",
                    PoolUtilities.maskAndFlatten(className)), PoolUtilities.maskCredentials(e));
        }

        if (validator == null) {
            // The line above names the cause; this names the consequence,
            // at the level an operator sees without enabling anything: the
            // configuration keeps reporting the validator's class name,
            // while validation in fact runs on the query path. Left at the
            // warning alone, that disagreement is invisible in the default
            // log.
            log.error(MessageFactory.get("poolProperties.validatorNotInEffect",
                    PoolUtilities.maskAndFlatten(className)));
        }
    }


    /**
     * Stores the init SQL through {@link #configuredStatement(String)}: a
     * blank init SQL is the unset value it means, not a statement a new
     * session should be given. A statement that carries anything is stored
     * verbatim.
     *
     * @param initSQL the statement a newly established session is
     *                    initialized with, or null or a blank string if there
     *                    is none
     */
    @Override
    public void setInitSQL(String initSQL) {
        this.initSQL = configuredStatement(initSQL);
    }


    /**
     * {@inheritDoc}
     * <p>
     * The collection is copied and stored in execution order. Null entries and
     * entries that are blank after {@link #configuredStatement(String)} treats
     * them are discarded, so an empty result really means no multi-statement
     * initialization was configured.
     */
    @Override
    public synchronized void setInitSQLs(Collection<String> initSQLs) {
        if (initSQLs == null) {
            this.initSQLs = null;
            return;
        }
        ArrayList<String> statements = new ArrayList<>();
        for (String statement : initSQLs) {
            String configured = configuredStatement(statement);
            if (configured != null) {
                statements.add(configured);
            }
        }
        this.initSQLs = statements.isEmpty() ? null : statements.toArray(new String[0]);
    }


    /**
     * Returns the statements the pool should execute for connection creation,
     * preferring the multi-statement list when it carries one and otherwise
     * falling back to the single {@link #getInitSQL() init SQL}.
     *
     * @param configuration the configuration to read
     *
     * @return the statements in execution order, never {@code null}
     */
    static String[] initStatements(PoolConfiguration configuration) {
        Collection<String> configured = configuration.getInitSQLs();
        if (configured != null && !configured.isEmpty()) {
            ArrayList<String> statements = new ArrayList<>();
            for (String statement : configured) {
                String value = configuredStatement(statement);
                if (value != null) {
                    statements.add(value);
                }
            }
            return statements.toArray(new String[0]);
        }
        String single = configuredStatement(configuration.getInitSQL());
        return single == null ? new String[0] : new String[] { single };
    }


    /**
     * Returns whether the configuration has any connection initialization
     * statements, including the single {@link #getInitSQL() init SQL}.
     *
     * @param configuration the configuration to read
     *
     * @return {@code true} if at least one statement would be executed
     */
    static boolean hasInitSQL(PoolConfiguration configuration) {
        return initStatements(configuration).length > 0;
    }


    @Override
    public void setTestOnConnect(boolean testOnConnect) {
        this.testOnConnect = testOnConnect;
    }


    /**
     * Stores the interceptor configuration string and drops the parsed cache
     * so the next {@link #getJdbcInterceptorsAsArray()} re-parses the new
     * value. The clear runs under the same lock the parse publishes under, so
     * a parse that started from the previous value of the string can never
     * store its result back after this clear.
     * <p>
     * Changing the list on a live pool takes effect only for connections whose interceptor chains are built after the
     * change. A pooled connection that already has a chain keeps it until that connection is destroyed; an ordinary
     * return and re-borrow does not rebuild it. The pool's lifecycle notifications follow the start, not the moment: the
     * close is delivered for the definitions configured when the pool started, whatever this property lists by then,
     * so removing a definition from a live pool does not strand what its registration at the pool's start put in
     * place. A definition added on a live pool does not receive {@code poolStarted}: the start-time setup hooks are
     * for the configuration the pool was created with. It is still told about the close, which is where a registration
     * made by a chain it served is released.
     * </p>
     *
     * @param jdbcInterceptors the semicolon separated interceptor configuration,
     *                         may be {@code null} to use none
     */
    @Override
    public synchronized void setJdbcInterceptors(String jdbcInterceptors) {
        this.jdbcInterceptors = jdbcInterceptors;
        this.interceptors = null;
    }


    /**
     * Best-effort dump of the configuration. The {@code password} field is
     * masked whenever it carries a secret and prints as {@code null} when
     * none is configured, and the {@code url}, {@code connectionProperties}
     * and {@code jdbcInterceptors} strings pass through credential masking,
     * and a configured live {@code dataSource} object is printed as its class
     * and identity rather than through its own {@code toString()}, and the
     * {@code initSQL}, {@code initSQLs} and {@code validationQuery} statements
     * print as {@code <sql>} rather than as text SQL syntax can shape around a
     * credential, so the dump
     * can be logged without carrying a cleartext credential. The
     * masking is best effort in the way {@link #maskCredentials(String)} and
     * {@link #maskInterceptorCredentials(String)} describe, so it removes the
     * credentials an operator normally configures rather than proving the
     * configuration holds no other secret. A property whose getter fails is
     * reported as an error in its own field and does not truncate the rest of
     * the dump. {@code object_name} has no getter of its own: the factory
     * applies it to the pool name, which the dump shows as {@code name}.
     *
     * @return the dump, always bracket-balanced even on internal failure
     */
    @Override
    public String toString() {
        StringBuilder buf = new StringBuilder("ConnectionPool[");
        try {
            // object_name has no getter of its own: the factory applies it to
            // the pool name, which the dump therefore prints explicitly.
            buf.append("name=").append(sanitizeForLog(name)).append("; ");
            String[] fields = DataSourceFactory.ALL_PROPERTIES;
            for (String field : fields) {
                final String[] prefix = new String[] { "get", "is" };
                for (int j = 0; j < prefix.length; j++) {

                    String name = prefix[j] + field.substring(0, 1).toUpperCase(Locale.ENGLISH) + field.substring(1);
                    Method m = null;
                    try {
                        m = getClass().getMethod(name);
                    } catch (NoSuchMethodException nm) {
                        continue;
                    } catch (Throwable x) {
                        // A lookup failure other than the method being absent -
                        // an access-control SecurityException, for instance - is
                        // this field's failure, not the dump's: report it in the
                        // field and keep printing the rest.
                        ExceptionUtils.handleThrowable(x);
                        buf.append(field);
                        buf.append('=');
                        appendError(buf, x);
                        buf.append("; ");
                        break;
                    }
                    buf.append(field);
                    buf.append('=');
                    // One bad property - a subclass getter that throws, or an
                    // object-valued property whose toString() throws - must cost
                    // only its own field, not the rest of the dump. The
                    // append itself is inside this try because buf.append
                    // calls the object's toString() directly: an Error from a
                    // hostile third-party toString() arrives unwrapped here,
                    // not wrapped like one from inside Method.invoke, and a
                    // dump that promises not to throw must hold that promise
                    // against the arbitrary objects it prints - except for
                    // the fatal errors, which the module convention is to
                    // propagate rather than report.
                    try {
                        Object value = m.invoke(this, new Object[0]);
                        if (DataSourceFactory.PROP_PASSWORD.equals(field)) {
                            buf.append(value == null ? "null" : PASSWORD_MASK);
                        } else if (DataSourceFactory.PROP_URL.equals(field)
                                || DataSourceFactory.PROP_CONNECTIONPROPERTIES.equals(field)) {
                            // The same dump prints these raw configuration
                            // strings, so a credential typed into one of them
                            // has to be masked too, not just the password field.
                            buf.append(value == null ? "null" : sanitizeForLog(maskCredentials((String) value)));
                        } else if (DataSourceFactory.PROP_INTERCEPTORS.equals(field)) {
                            // Interceptor properties reach a third-party
                            // interceptor through setProperties(), so this
                            // configuration string carries credentials the
                            // same way; its pairs live inside parentheses,
                            // which the segment-start walk above cannot see.
                            buf.append(value == null ? "null" : sanitizeForLog(maskInterceptorCredentials((String) value)));
                        } else if (DataSourceFactory.PROP_DATASOURCE.equals(field)) {
                            // A live data source object prints its identity
                            // only: its own toString() may carry the URL, the
                            // user or a password, and this dump promises not
                            // to hand those back.
                            buf.append(value == null ? "null"
                                    : value.getClass().getName() + "@" +
                                            Integer.toHexString(System.identityHashCode(value)));
                        } else if (DataSourceFactory.PROP_INITSQL.equals(field)
                                || DataSourceFactory.PROP_VALIDATIONQUERY.equals(field)) {
                            // SQL statement text is application-shaped and can
                            // embed a credential in syntax the credential
                            // masker does not know. The dump reports only the
                            // presence of the statement.
                            buf.append(value == null ? "null" : SQL_MASK);
                        } else {
                            buf.append(value == null ? "null" : sanitizeForLog(String.valueOf(value)));
                        }
                    } catch (ReflectiveOperationException | RuntimeException | Error x) {
                        Throwable cause = ExceptionUtils.unwrapInvocationTargetException(x);
                        ExceptionUtils.handleThrowable(cause);
                        appendError(buf, cause);
                    }
                    buf.append("; ");
                    break;
                }
            }
            // initSQLs is programmatic-only and therefore absent from
            // ALL_PROPERTIES. Report its presence without printing the SQL, as
            // the single initSQL field above does.
            if (initSQLs != null && initSQLs.length > 0) {
                buf.append("initSQLs=").append(SQL_MASK).append("; ");
            }
        } catch (Exception x) {
            // Shouldn't happen
            if (log.isDebugEnabled()) {
                log.debug("toString() call failed", x);
            }
        } finally {
            // The javadoc promises a bracket-balanced dump even on internal
            // failure, and an unterminated "ConnectionPool[" line is what a
            // truncated diagnostic log entry looks like.
            buf.append(']');
        }
        return buf.toString();
    }


    /**
     * Replaces carriage returns and line feeds with spaces in a value that is
     * interpolated into the one-line configuration dump, so application-shaped
     * text cannot forge additional log lines.
     *
     * @param value the text, possibly {@code null}
     *
     * @return the text with line breaks flattened, or {@code null}
     */
    private static String sanitizeForLog(String value) {
        if (value == null || (value.indexOf('\r') < 0 && value.indexOf('\n') < 0)) {
            return value;
        }
        return value.replace('\r', ' ').replace('\n', ' ');
    }


    /**
     * Appends the failure of one configuration field to the dump, cost only to
     * that field. A throwable whose own {@code toString()} throws falls back to
     * its class name, so the failure cannot take the rest of the dump with it
     * either.
     *
     * @param buf     the dump under construction
     * @param failure the field's failure
     */
    private static void appendError(StringBuilder buf, Throwable failure) {
        try {
            buf.append("<error: ").append(PoolUtilities.maskAndFlatten(String.valueOf(failure))).append('>');
        } catch (Throwable hostile) {
            // A Throwable whose own toString() throws must cost only its own
            // field, not every field after it: fall back to its class name.
            ExceptionUtils.handleThrowable(hostile);
            buf.append("<error: ").append(failure.getClass().getName()).append('>');
        }
    }


    /**
     * Returns the statement an SQL setting carries, or {@code null} when it carries none. A blank is not a statement:
     * a configuration surface that cannot express the unset value writes blank to mean exactly that. Both
     * {@link #setValidationQuery(String)} and {@link #setInitSQL(String)} store and read through this rule.
     *
     * @param sql the configured or passed statement, may be {@code null}
     *
     * @return the statement itself if it carries anything, {@code null} if it is null or blank
     */
    static String configuredStatement(String sql) {
        return sql != null && sql.trim().length() > 0 ? sql : null;
    }


    /**
     * Masks the credentials embedded in a raw configuration string so that a password typed into the JDBC URL or the
     * connection properties is not printed in cleartext. The pool applies this wherever it logs diagnostics about these
     * strings, so the log and the configuration dump agree on what a masked configuration looks like. Two shapes are
     * scrubbed: the value of a pair whose key is {@code password}, {@code pass}, {@code pwd} or {@code passwd}, and the password of a
     * URL {@code user:password@host} or {@code user/password@host} userinfo section. The pass is best effort: secrets
     * carried under another key or in a driver-specific dialect are not recognised.
     *
     * @param value the raw configuration string, may be {@code null}
     *
     * @return the string with every recognised credential replaced by the mask, or the string unchanged when it holds
     *             none
     */
    public static String maskCredentials(String value) {
        if (value == null) {
            return null;
        }
        // The authority pass runs first: a userinfo-only URL carries no pair
        // the segment walk below would recognise, and its colons must not
        // reach the walk as candidate value separators.
        String scrubbed = maskUrlAuthority(value);
        // Walk the parser's segments: one pair per segment, key first, exactly
        // as java.util.Properties reads them after the semicolons became new
        // lines. Anything that is not a recognised credential pair - the
        // JDBC URL itself, driver values carrying colons or spaces - is copied
        // verbatim.
        StringBuilder result = new StringBuilder(scrubbed.length());
        int i = 0;
        boolean afterPairBoundary = true;
        while (i < scrubbed.length()) {
            int segmentEnd = i;
            while (segmentEnd < scrubbed.length() && !isCredentialSegmentSeparator(scrubbed.charAt(segmentEnd))) {
                segmentEnd++;
            }
            // The reader skips leading white space before a key.
            int keyStart = i;
            while (keyStart < segmentEnd && isCredentialValueSeparator(scrubbed.charAt(keyStart))) {
                keyStart++;
            }
            int keyEnd = keyStart;
            while (keyEnd < segmentEnd && !isCredentialValueSeparator(scrubbed.charAt(keyEnd))) {
                keyEnd++;
            }
            if (keyEnd < segmentEnd
                    && isCredentialKey(decodePropertyEscapes(scrubbed.substring(keyStart, keyEnd)))) {
                // Keep the pair's key and the separator, hide the value.
                int valueEnd = segmentEnd;
                if (afterPairBoundary) {
                    // A pair the properties parser applies, so the value -
                    // the password the driver really receives - runs to the
                    // next boundary that parser sees. An '&' or '?' inside it
                    // is an ordinary character there, and a boundary the
                    // reader deletes as part of a backslash continuation is
                    // not such a boundary either.
                    valueEnd = segmentEnd;
                    while (valueEnd < scrubbed.length()) {
                        while (valueEnd < scrubbed.length()
                                && !isPairSeparator(scrubbed.charAt(valueEnd))) {
                            valueEnd++;
                        }
                        if (valueEnd < scrubbed.length() && continuesValueLine(scrubbed, valueEnd)) {
                            valueEnd++;
                            if (valueEnd < scrubbed.length() && scrubbed.charAt(valueEnd) == '\n') {
                                // The new line of a \r\n pair, which the
                                // reader deletes as one new line with the \r.
                                valueEnd++;
                            }
                        } else {
                            break;
                        }
                    }
                }
                result.append(scrubbed, i, keyEnd + 1);
                result.append(PASSWORD_MASK);
                i = valueEnd;
            } else {
                result.append(scrubbed, i, segmentEnd);
                i = segmentEnd;
            }
            if (i < scrubbed.length()) {
                // Keep the segment separator itself.
                char boundary = scrubbed.charAt(i);
                result.append(boundary);
                i++;
                afterPairBoundary = isPairSeparator(boundary);
            }
        }
        return result.toString();
    }


    /**
     * Decodes the escape sequences a {@link Properties} reader applies to a key, so a key written as
     * {@code \u0070assword} or {@code p\assword} is recognised as the credential spelling it represents. Malformed
     * escapes are left as they are; this is a comparison helper and must not reject a diagnostic string.
     *
     * @param value the raw key text
     *
     * @return the text with its property escape sequences decoded
     */
    private static String decodePropertyEscapes(String value) {
        StringBuilder decoded = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c != '\\' || i + 1 >= value.length()) {
                decoded.append(c);
                continue;
            }
            char escaped = value.charAt(i + 1);
            if (escaped == 'u' && i + 5 < value.length()) {
                int codePoint = 0;
                boolean valid = true;
                for (int j = i + 2; j <= i + 5; j++) {
                    int digit = Character.digit(value.charAt(j), 16);
                    if (digit < 0) {
                        valid = false;
                        break;
                    }
                    codePoint = codePoint * 16 + digit;
                }
                if (valid) {
                    decoded.append((char) codePoint);
                    i += 5;
                    continue;
                }
            }
            switch (escaped) {
                case 't':
                    decoded.append('\t');
                    break;
                case 'n':
                    decoded.append('\n');
                    break;
                case 'r':
                    decoded.append('\r');
                    break;
                case 'f':
                    decoded.append('\f');
                    break;
                default:
                    decoded.append(escaped);
                    break;
            }
            i++;
        }
        return decoded.toString();
    }


    /**
     * Returns a display placeholder in place of configured SQL statement text, or {@code null} when no statement is
     * configured. SQL is application-shaped and can embed credentials in syntax {@link #maskCredentials(String)} does
     * not recognise, so display surfaces report only whether a statement is configured; use the programmatic
     * configuration accessors for the raw SQL.
     *
     * @param sql the configured SQL statement, may be {@code null}
     *
     * @return {@code null} when {@code sql} is {@code null}, otherwise the SQL display placeholder
     */
    public static String maskSql(String sql) {
        return sql == null ? null : SQL_MASK;
    }


    /**
     * Returns an unmodifiable display view of configured SQL statements with one display placeholder per statement,
     * preserving the collection shape without exposing statement text.
     *
     * @param statements the configured statements, may be {@code null}
     *
     * @return an unmodifiable placeholder collection, empty when no statements are configured
     */
    public static Collection<String> maskSqlStatements(Collection<String> statements) {
        if (statements == null || statements.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> masked = new ArrayList<>(statements.size());
        for (int i = 0; i < statements.size(); i++) {
            masked.add(SQL_MASK);
        }
        return Collections.unmodifiableList(masked);
    }


    /**
     * Masks the credential values carried in an interceptor definition string, as a best-effort reading of that syntax
     * rather than a parse of it. Pairs at any parenthesis depth whose name is a key {@link #isCredentialKey recognises}
     * have their value replaced by the mask; class names, property names and non-credential values are copied verbatim.
     * Like {@link #maskCredentials(String)} this rules out the names this class treats as credentials, not any secret
     * an interceptor may hold under another name.
     *
     * @param value the raw interceptor definition string, may be {@code null}
     *
     * @return the string with every recognised credential value replaced by the mask, or the string unchanged when it
     *             holds none
     */
    public static String maskInterceptorCredentials(String value) {
        if (value == null) {
            return null;
        }
        StringBuilder result = new StringBuilder(value.length());
        int segmentStart = 0;
        int depth = 0;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')' && depth > 0) {
                depth--;
            } else if (c == ';' && depth == 0) {
                // A separator only ends a definition outside every property
                // list: a semicolon inside a value (a credential among them)
                // is part of that value, not a new definition.
                maskInterceptorSegment(value, segmentStart, i, result);
                result.append(';');
                segmentStart = i + 1;
            }
        }
        maskInterceptorSegment(value, segmentStart, value.length(), result);
        return result.toString();
    }


    /**
     * Appends one definition segment, masking a recognised credential pair at
     * any parenthesis depth. A {@code (} or {@code )} changes the depth and a
     * comma at a property-list depth starts a new pair; a pair typed inside a
     * nested list is therefore read the same way as one in the list the
     * interceptor parser consumes. A list that never closes is read to the end
     * of the segment.
     *
     * @param value the string being masked
     * @param start the start of the segment
     * @param end the end of the segment, exclusive
     * @param result the masked output
     */
    private static void maskInterceptorSegment(String value, int start, int end, StringBuilder result) {
        int depth = 0;
        int i = start;
        boolean pairStart = false;
        while (i < end) {
            char c = value.charAt(i);
            if (c == '(') {
                result.append(c);
                depth++;
                i++;
                pairStart = depth > 0;
                continue;
            }
            if (c == ')') {
                result.append(c);
                if (depth > 0) {
                    depth--;
                }
                i++;
                pairStart = false;
                continue;
            }
            if (c == ',' && depth > 0) {
                result.append(c);
                i++;
                pairStart = true;
                continue;
            }
            if (pairStart) {
                int separator = -1;
                int j = i;
                while (j < end) {
                    char next = value.charAt(j);
                    if (next == '=') {
                        separator = j;
                        break;
                    }
                    if (next == ',' || next == ')') {
                        break;
                    }
                    j++;
                }
                if (separator >= 0 && isCredentialKey(value.substring(i, separator).trim())) {
                    result.append(value, i, separator + 1);
                    result.append(PASSWORD_MASK);
                    int valueEnd = separator + 1;
                    int valueDepth = 0;
                    while (valueEnd < end) {
                        char next = value.charAt(valueEnd);
                        if (next == '(') {
                            valueDepth++;
                        } else if (next == ')') {
                            if (valueDepth == 0) {
                                break;
                            }
                            valueDepth--;
                        } else if (next == ',' && valueDepth == 0) {
                            break;
                        }
                        valueEnd++;
                    }
                    i = valueEnd;
                    pairStart = false;
                    continue;
                }
                pairStart = false;
            }
            result.append(c);
            i++;
        }
    }


    /**
     * Masks the credential values carried by an array of parsed interceptor
     * definitions, the display counterpart of
     * {@link #maskInterceptorCredentials(String)} for what
     * {@link #getJdbcInterceptorsAsArray()} has already parsed out of that
     * string. Every definition of the array is replaced by a new definition of
     * the same class name, and every property whose name is one of the keys
     * {@link #isCredentialKey recognises} by a property holding the mask; the
     * other property names and values, and the order of the array, are copied as
     * they stand, so the copy still shows which interceptors are configured and
     * which properties they carry. The copy is also defensive: it shares no
     * definition, no property and no array slot with the array it was made from,
     * so a reader handed the copy cannot reach through it to the definitions the
     * pool builds its interceptor chains from. Like the masking of the string
     * this rules out the names this class treats as credentials, not any secret
     * an interceptor may hold under another name.
     * <p>
     * The copy carries the interceptor's class <em>name</em> rather than the
     * class object a definition may have cached: a display copy is never meant
     * to instantiate an interceptor, and loading a class is not something a
     * read of the configuration should do.
     * </p>
     *
     * @param definitions the parsed definitions, may be {@code null}
     *
     * @return a masked copy of the array, or {@code null} when the array is
     *         {@code null}
     */
    public static InterceptorDefinition[] maskInterceptorCredentials(InterceptorDefinition[] definitions) {
        if (definitions == null) {
            return null;
        }
        InterceptorDefinition[] result = new InterceptorDefinition[definitions.length];
        for (int i = 0; i < definitions.length; i++) {
            InterceptorDefinition definition = definitions[i];
            if (definition == null) {
                // An array this class did not build may hold a hole; a hole is
                // copied as a hole rather than turned into a failure on the
                // read of a configuration.
                continue;
            }
            InterceptorDefinition copy = new InterceptorDefinition(definition.getClassName());
            for (InterceptorProperty property : definition.getProperties().values()) {
                copy.addProperty(new InterceptorProperty(property.getName(),
                        isCredentialKey(property.getName()) ? PASSWORD_MASK : property.getValue()));
            }
            result[i] = copy;
        }
        return result;
    }


    /**
     * Whether {@code c} ends a key and starts the pair's value, covering the
     * separators a {@link java.util.Properties} reader accepts; white space
     * doubles as the leading white space the reader skips before a key.
     *
     * @param c the character to test
     *
     * @return {@code true} when the character is a key/value separator
     */
    private static boolean isCredentialValueSeparator(char c) {
        return c == '=' || c == ':' || c == ' ' || c == '\t' || c == '\f';
    }


    /**
     * Masks the password of the authority section of every URL in a raw
     * configuration string, as a best-effort reading of the URL rather than a
     * parse of a driver's dialect, covering the {@code user:password@host}
     * userinfo form of a {@code scheme://} URL and the {@code user/password@host}
     * form of the legacy Oracle driver URLs. Every {@code scheme://} occurrence
     * is scanned so a failover or logging URL carried in a value is covered
     * too. The scan of an authority is bounded at a line break, a nested URL,
     * and the first path/query/fragment delimiter after a candidate {@code @};
     * a nested {@code ://} that follows a userinfo colon before any path or
     * query separator can belong to an unencoded password and is kept in the
     * scan. Separators before the candidate {@code @} are treated as part of
     * the credential, because a driver can accept them unencoded in a password.
     * The masking is intentionally conservative: if the text is ambiguous,
     * masking it is preferred to leaving a possible password tail in cleartext.
     *
     * @param value the raw configuration string, not {@code null}
     *
     * @return the string with every recognised authority password replaced by
     *         the mask, or the string unchanged when it carries none
     */
    private static String maskUrlAuthority(String value) {
        // Mask ranges are collected first and emitted in one pass at the end,
        // so the two recognisers below cannot interfere through the order in
        // which they happen to find their matches.
        List<int[]> ranges = new ArrayList<>(2);
        // Every scheme:// authority in the string: a failover or logging URL
        // carried in a value is as credential-bearing as the URL in front of
        // it. The scan of one URL runs until the next URL or a line break, and
        // then to the first path/query/host delimiter that follows a candidate
        // userinfo. A delimiter before the '@' is part of the password, not the
        // end of the authority, because a driver can accept those characters
        // unencoded in a credential.
        int from = 0;
        int schemeEnd;
        while ((schemeEnd = value.indexOf("://", from)) >= 0) {
            int authorityStart = schemeEnd + 3;
            int scanEnd = scanAuthority(value, authorityStart);
            int at = lastUserinfoAt(value, authorityStart, scanEnd);
            if (at >= 0 && at + 1 < scanEnd) {
                int colon = value.indexOf(':', authorityStart);
                if (colon >= 0 && colon < at) {
                    String secret = value.substring(colon + 1, at);
                    // The text between the first ':' and the last '@' can be
                    // the userinfo password even when it carries '/', '#' or
                    // white space, which drivers can accept unencoded in a
                    // password. A purely numeric prefix followed by one of
                    // those delimiters is indistinguishable from a host:port
                    // followed by a path or fragment, so it is left alone.
                    if (!looksLikePortAndPath(secret)) {
                        ranges.add(new int[] { colon + 1, at });
                    }
                }
            }
            // Advance past this scheme separator, not past the whole scan:
            // a nested :// kept in an unencoded password may still itself
            // enclose another credential-bearing URL, and a scan may have
            // swallowed a nested scheme separator as password text.
            from = authorityStart;
        }
        // Legacy Oracle form, e.g. jdbc:oracle:thin:user/password@host:1521:sid,
        // wherever it appears in the string - as the URL itself or as the
        // value of a pair. Its scan is bounded the same way, so an '@' of a
        // later URL cannot drag the mask across it.
        String oraclePrefix = "jdbc:oracle:";
        for (int p = indexOfIgnoreCase(value, oraclePrefix, 0); p >= 0;
                p = indexOfIgnoreCase(value, oraclePrefix, p + 1)) {
            int prefixEnd = p + oraclePrefix.length();
            int scanEnd = scanOracleAuthority(value, oraclePrefix, p, prefixEnd);
            int slash = value.indexOf('/', prefixEnd);
            int at = lastUserinfoAt(value, prefixEnd, scanEnd);
            if (at >= 0 && slash >= 0 && slash < at && at + 1 < scanEnd) {
                // The section opens with the user/password pair. An
                // unencoded '@' inside the password itself can only extend
                // the credential, so as in the scheme:// pass above it runs
                // up to the last '@' of the section; the at-sign-only connect
                // forms, which carry neither a user nor a password, are
                // already excluded by the slash lying behind the first '@'.
                ranges.add(new int[] { slash + 1, at });
            }
        }
        if (ranges.isEmpty()) {
            return value;
        }
        ranges.sort(Comparator.comparingInt(range -> range[0]));
        StringBuilder result = new StringBuilder(value.length());
        int copied = 0;
        for (int[] range : ranges) {
            if (range[0] < copied) {
                // Overlaps a mask already emitted - the pathological case of
                // one recognised form nested in the other's credential. The
                // earlier, outer mask has already hidden this region's start,
                // and re-masked text is never re-scanned.
                continue;
            }
            result.append(value, copied, range[0]);
            result.append(PASSWORD_MASK);
            copied = range[1];
        }
        result.append(value, copied, value.length());
        return result.toString();
    }


    /**
     * Whether a candidate credential begins with digits followed by a path, query, fragment or value boundary, the
     * shape a host:port authority followed by a path, query or fragment also has. The numeric prefix is what lets this
     * helper leave {@code host:5432/db?mail=admin@corp.com}, {@code host:5432?mail=admin@corp.com} and
     * {@code host:80#frag@x} readable instead of masking their host and query or path. A password whose own prefix is
     * purely numeric and followed by one of those characters remains ambiguous and is not masked; no URL-shaped scan
     * can distinguish the two.
     *
     * @param candidate the text between the first colon and the last '@'
     *
     * @return {@code true} when the candidate looks like a host:port followed by a path, query or fragment
     */
    private static boolean looksLikePortAndPath(String candidate) {
        int delimiter = -1;
        for (int i = 0; i < candidate.length(); i++) {
            char c = candidate.charAt(i);
            if (c == '/' || c == '?' || c == '#' || isWhitespace(c)) {
                delimiter = i;
                break;
            }
        }
        if (delimiter <= 0) {
            return false;
        }
        for (int i = 0; i < delimiter; i++) {
            if (!Character.isDigit(candidate.charAt(i))) {
                return false;
            }
        }
        return true;
    }


    /**
     * Whether a nested {@code ://} at {@code schemeStart} can be part of the
     * current authority's userinfo password rather than the start of an embedded
     * URL. It can when the first colon after {@code authorityStart} comes at or
     * before that separator and no authority delimiter or white space precedes
     * the colon: that is the shape of a userinfo separator (or a host:port colon
     * whose later numeric candidate {@link #looksLikePortAndPath} rules out a
     * password). A colon in a path, query, or nested URL after a separator is
     * not a userinfo separator and leaves the nested {@code ://} as a URL
     * boundary.
     *
     * @param value          the raw configuration string
     * @param authorityStart the first character after the outer {@code ://}
     * @param schemeStart    the index of the nested {@code ://}'s colon
     *
     * @return {@code true} when the nested separator may be password text
     */
    private static boolean nestedSchemeMayBePassword(String value, int authorityStart, int schemeStart) {
        int colon = value.indexOf(':', authorityStart);
        if (colon < 0 || colon > schemeStart) {
            return false;
        }
        int limit = colon < schemeStart ? colon : schemeStart;
        for (int i = authorityStart; i < limit; i++) {
            char c = value.charAt(i);
            if (isAuthorityDelimiter(c) || isWhitespace(c)) {
                return false;
            }
        }
        return true;
    }


    /**
     * Finds the end of one scheme:// URL scan. The scan runs until a line break,
     * a nested {@code ://} that is not part of the current userinfo password,
     * the end of the string, or a path/query/fragment delimiter that follows a
     * candidate '@'. Separators before that '@' are password characters,
     * including white space: a URL password may carry them unencoded, and ending
     * the authority at one would leave the password tail unmasked.
     *
     * @param value the raw configuration string
     * @param start the first character after the {@code ://}
     *
     * @return the exclusive end of the scan
     */
    private static int scanAuthority(String value, int start) {
        int at = -1;
        int i = start;
        while (i < value.length()) {
            char c = value.charAt(i);
            if (c == '\n' || c == '\r') {
                return i;
            }
            if (i > start && value.startsWith("://", i)) {
                if (!nestedSchemeMayBePassword(value, start, i)) {
                    return i;
                }
                // The separator's colon and slashes are password text, not an
                // authority delimiter: skip them so the slash after an
                // unencoded '@' inside the password does not end the scan.
                i += 3;
                continue;
            }
            if (c == '@') {
                at = i;
            } else if (at >= 0 && isAuthorityDelimiter(c)) {
                return i;
            }
            i++;
        }
        return value.length();
    }


    /**
     * Finds the end of one legacy Oracle URL scan. The same delimiters end it,
     * with one exception: an additional {@code /} before the candidate '@' is
     * part of the password, while the first {@code /} is the user/password
     * separator.
     *
     * @param value        the raw configuration string
     * @param oraclePrefix the legacy prefix
     * @param prefixStart  the index of the prefix in the string
     * @param start        the first character after the prefix
     *
     * @return the exclusive end of the scan
     */
    private static int scanOracleAuthority(String value, String oraclePrefix, int prefixStart, int start) {
        int at = -1;
        int i = start;
        while (i < value.length()) {
            char c = value.charAt(i);
            if (isWhitespace(c) ||
                    (i > prefixStart && value.regionMatches(true, i, oraclePrefix, 0, oraclePrefix.length()))) {
                return i;
            }
            if (c == '@') {
                at = i;
            } else if (at >= 0 && isAuthorityDelimiter(c)) {
                return i;
            }
            i++;
        }
        return value.length();
    }


    /**
     * Returns the last '@' of a URL scan, or {@code -1} when the scan carries
     * none.
     *
     * @param value the raw configuration string
     * @param start the first character of the scanned section
     * @param end   the exclusive end of the scan
     *
     * @return the index of the last '@', or {@code -1}
     */
    private static int lastUserinfoAt(String value, int start, int end) {
        int at = value.lastIndexOf('@', end - 1);
        return at >= start ? at : -1;
    }


    /**
     * Whether the character ends the host/port part of a URL once a candidate
     * userinfo has been seen. Before that candidate the same characters can be
     * part of the password and do not end the scan.
     *
     * @param c the character to test
     *
     * @return {@code true} when the character is an authority delimiter
     */
    private static boolean isAuthorityDelimiter(char c) {
        return c == '/' || c == '?' || c == ';' || c == '&' || c == '#' || c == ',' || c == '|';
    }


    /**
     * Whether the character is white space or a line break for the URL scan.
     *
     * @param c the character to test
     *
     * @return {@code true} when the character separates values
     */
    private static boolean isWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\f' || c == '\n' || c == '\r';
    }


    /**
     * Finds the first occurrence of {@code needle} in {@code value} at or
     * after {@code from}, ignoring case.
     *
     * @param value  the string to search
     * @param needle the literal to look for
     * @param from   the index to start at
     *
     * @return the index of the match, or {@code -1}
     */
    private static int indexOfIgnoreCase(String value, String needle, int from) {
        for (int i = Math.max(from, 0); i <= value.length() - needle.length(); i++) {
            if (value.regionMatches(true, i, needle, 0, needle.length())) {
                return i;
            }
        }
        return -1;
    }


    /**
     * Whether {@code c} ends one configuration segment and starts the next,
     * covering the URL query separators, the semicolon used by the connection
     * properties string and the new lines that separate the pairs for the
     * parser that applies the string.
     *
     * @param c the character to test
     *
     * @return {@code true} when the character is a segment boundary
     */
    private static boolean isCredentialSegmentSeparator(char c) {
        return c == ';' || c == '&' || c == '?' || c == '\n' || c == '\r';
    }


    /**
     * Whether {@code c} ends a pair for the properties parser that applies
     * the connection properties string, one of the boundaries along which a
     * delivered value cannot run - see {@link #continuesValueLine(String,
     * int)} for the one new line that is no boundary at all. The query
     * separators {@code &} and {@code ?} are ordinary characters inside a
     * delivered value and so are deliberately not pair boundaries here,
     * whatever they separate once a driver reads a URL-shaped value itself.
     *
     * @param c the character to test
     *
     * @return {@code true} when the character ends a pair for the parser
     */
    private static boolean isPairSeparator(char c) {
        return c == ';' || c == '\n' || c == '\r';
    }


    /**
     * Whether the new line at {@code lineBreak} is one the reader deletes as
     * a line continuation, joining the next line into the delivered value:
     * the line ends in an odd number of backslashes, of which the last one
     * escapes the new line while the others stand as literal pairs.
     *
     * @param value     the string being walked
     * @param lineBreak the index of the new line to test
     *
     * @return {@code true} when the value continues on the next line
     */
    private static boolean continuesValueLine(String value, int lineBreak) {
        int backslashes = 0;
        for (int i = lineBreak - 1; i >= 0 && value.charAt(i) == '\\'; i--) {
            backslashes++;
        }
        return (backslashes & 1) == 1;
    }


    /**
     * Whether {@code key} names a credential, ignoring case and surrounding
     * whitespace. The predicate is shared with the masked property copies
     * {@link PoolUtilities#cloneWithoutPassword(Properties)} builds, so the
     * two policies cannot drift apart.
     *
     * @param key the extracted key
     *
     * @return {@code true} when the key is one of the recognised credential keys
     */
    private static boolean isCredentialKey(String key) {
        return PoolUtilities.isCredentialKey(key);
    }

    /**
     * Returns the current pool counter value.
     *
     * @return the pool counter value
     */
    public static int getPoolCounter() {
        return poolCounter.get();
    }


    @Override
    public boolean isJmxEnabled() {
        return jmxEnabled;
    }


    @Override
    public void setJmxEnabled(boolean jmxEnabled) {
        this.jmxEnabled = jmxEnabled;
    }


    @Override
    public Boolean getDefaultAutoCommit() {
        return defaultAutoCommit;
    }


    @Override
    public Boolean getDefaultReadOnly() {
        return defaultReadOnly;
    }


    @Override
    public int getSuspectTimeout() {
        return this.suspectTimeout;
    }


    @Override
    public void setSuspectTimeout(int seconds) {
        this.suspectTimeout = seconds;
    }


    @Override
    public boolean isPoolSweeperEnabled() {
        boolean timer = getTimeBetweenEvictionRunsMillis() > 0;
        boolean result = timer && (isRemoveAbandoned() && getRemoveAbandonedTimeout() > 0);
        result = result || (timer && getSuspectTimeout() > 0);
        result = result || (timer && isTestWhileIdle());
        result = result || (timer && getMinEvictableIdleTimeMillis() > 0);
        result = result || (timer && getMaxAge() > 0);
        return result;
    }


    /**
     * Definition of a JDBC interceptor with its configuration properties.
     */
    public static class InterceptorDefinition implements Serializable {
        private static final long serialVersionUID = 1L;
        /**
         * Interceptor class name.
         */
        protected String className;
        /**
         * Map of interceptor properties.
         */
        protected Map<String, InterceptorProperty> properties = new HashMap<>();
        /**
         * Cached interceptor class.
         */
        protected volatile Class<?> clazz = null;

        /**
         * Constructs an InterceptorDefinition with the given class name.
         *
         * @param className the interceptor class name
         */
        public InterceptorDefinition(String className) {
            this.className = className;
        }

        /**
         * Constructs an InterceptorDefinition with the given class.
         *
         * @param cl the interceptor class
         */
        public InterceptorDefinition(Class<?> cl) {
            this(cl.getName());
            clazz = cl;
        }

        /**
         * Returns an independent copy of this definition, including its property map and the cached class reference. A
         * configuration clone shares no mutable definition state with its original: adding or replacing a property on
         * one copy cannot change what the other copy configures.
         *
         * @return the copy
         */
        InterceptorDefinition copy() {
            InterceptorDefinition copy = new InterceptorDefinition(className);
            copy.clazz = clazz;
            for (Map.Entry<String, InterceptorProperty> entry : properties.entrySet()) {
                InterceptorProperty property = entry.getValue();
                copy.properties.put(entry.getKey(), new InterceptorProperty(property.getName(), property.getValue()));
            }
            return copy;
        }

        /**
         * Returns the interceptor class name.
         *
         * @return the class name
         */
        public String getClassName() {
            return className;
        }

        /**
         * Adds a property with the given name and value.
         *
         * @param name  the property name
         * @param value the property value
         */
        public void addProperty(String name, String value) {
            InterceptorProperty p = new InterceptorProperty(name, value);
            addProperty(p);
        }

        /**
         * Adds the given interceptor property.
         *
         * @param p the property to add
         */
        public void addProperty(InterceptorProperty p) {
            properties.put(p.getName(), p);
        }

        /**
         * Returns the map of interceptor properties.
         *
         * @return the properties map
         */
        public Map<String, InterceptorProperty> getProperties() {
            return properties;
        }

        /**
         * Returns the interceptor class, loading it if necessary. The configured class must extend
         * {@link JdbcInterceptor}. The cast to {@code Class<? extends JdbcInterceptor>} is erased, so a class that
         * loads but does not extend {@link JdbcInterceptor} is returned from this method unchanged; the check is made
         * later, when the pool instantiates it and assigns the new object to a {@link JdbcInterceptor}, and is
         * reported as an interceptor-instantiation failure rather than as a {@link ClassCastException} here.
         *
         * @return the loaded class, nominally an interceptor class
         *
         * @throws ClassNotFoundException if the class cannot be found
         */
        @SuppressWarnings("unchecked")
        public Class<? extends JdbcInterceptor> getInterceptorClass() throws ClassNotFoundException {
            if (clazz == null) {
                if (getClassName().indexOf('.') < 0) {
                    if (log.isDebugEnabled()) {
                        log.debug("Loading interceptor class:" + PKG_PREFIX + getClassName());
                    }
                    clazz = ClassLoaderUtil.loadClass(PKG_PREFIX + getClassName(),
                            PoolProperties.class.getClassLoader(), Thread.currentThread().getContextClassLoader());
                } else {
                    if (log.isDebugEnabled()) {
                        log.debug("Loading interceptor class:" + getClassName());
                    }
                    clazz = ClassLoaderUtil.loadClass(getClassName(), PoolProperties.class.getClassLoader(),
                            Thread.currentThread().getContextClassLoader());
                }
            }
            return (Class<? extends JdbcInterceptor>) clazz;
        }
    }

    /**
     * Represents a property for a JDBC interceptor. Equality and hashing use the property name only, because the name
     * keys the property in the definitions' map; two properties with the same name but different values compare equal.
     */
    public static class InterceptorProperty implements Serializable {
        private static final long serialVersionUID = 1L;
        /**
         * Property name.
         */
        String name;
        /**
         * Property value.
         */
        String value;

        /**
         * Constructs an InterceptorProperty with the given name and value.
         *
         * @param name  the property name, not {@code null}
         * @param value the property value
         * @throws NullPointerException if the name is {@code null} - the name
         *                              keys the property in the definitions'
         *                              map, so a nameless property could only
         *                              fail later, from the map's hashing
         */
        public InterceptorProperty(String name, String value) {
            this.name = Objects.requireNonNull(name,
                    () -> MessageFactory.get("poolProperties.interceptorPropertyNameRequired"));
            this.value = value;
        }

        /**
         * Returns the property name.
         *
         * @return the property name
         */
        public String getName() {
            return name;
        }

        /**
         * Returns the property value.
         *
         * @return the property value
         */
        public String getValue() {
            return value;
        }

        /**
         * Returns the property value as a boolean.
         *
         * @param def the default value if the property is null or invalid
         *
         * @return the boolean value
         */
        public boolean getValueAsBoolean(boolean def) {
            if (value == null) {
                return def;
            }
            String trimmed = value.trim();
            if ("true".equalsIgnoreCase(trimmed)) {
                return true;
            }
            if ("false".equalsIgnoreCase(trimmed)) {
                return false;
            }
            return def;
        }

        /**
         * Returns the property value as an int.
         *
         * @param def the default value if the property is null or invalid
         *
         * @return the int value
         */
        public int getValueAsInt(int def) {
            if (value == null) {
                return def;
            }
            try {
                int v = Integer.parseInt(value.trim());
                return v;
            } catch (NumberFormatException nfe) {
                return def;
            }
        }

        /**
         * Returns the property value as a long.
         *
         * @param def the default value if the property is null or invalid
         *
         * @return the long value
         */
        public long getValueAsLong(long def) {
            if (value == null) {
                return def;
            }
            try {
                return Long.parseLong(value.trim());
            } catch (NumberFormatException nfe) {
                return def;
            }
        }

        /**
         * Returns the property value as a byte.
         *
         * @param def the default value if the property is null or invalid
         *
         * @return the byte value
         */
        public byte getValueAsByte(byte def) {
            if (value == null) {
                return def;
            }
            try {
                return Byte.parseByte(value.trim());
            } catch (NumberFormatException nfe) {
                return def;
            }
        }

        /**
         * Returns the property value as a short.
         *
         * @param def the default value if the property is null or invalid
         *
         * @return the short value
         */
        public short getValueAsShort(short def) {
            if (value == null) {
                return def;
            }
            try {
                return Short.parseShort(value.trim());
            } catch (NumberFormatException nfe) {
                return def;
            }
        }

        /**
         * Returns the property value as a float.
         *
         * @param def the default value if the property is null or invalid
         *
         * @return the float value
         */
        public float getValueAsFloat(float def) {
            if (value == null) {
                return def;
            }
            try {
                return Float.parseFloat(value.trim());
            } catch (NumberFormatException nfe) {
                return def;
            }
        }

        /**
         * Returns the property value as a double.
         *
         * @param def the default value if the property is null or invalid
         *
         * @return the double value
         */
        public double getValueAsDouble(double def) {
            if (value == null) {
                return def;
            }
            try {
                return Double.parseDouble(value.trim());
            } catch (NumberFormatException nfe) {
                return def;
            }
        }

        /**
         * Returns the property value as a char.
         * <p>
         * The method name has a lower-case {@code c} ({@code getValueAschar}
         * rather than {@code getValueAsChar}) in the upstream API. It is left
         * as published so the existing public signature is not broken.
         *
         * @param def the default value if the property is null or invalid
         *
         * @return the char value
         */
        public char getValueAschar(char def) {
            if (value == null) {
                return def;
            }
            try {
                return value.charAt(0);
            } catch (StringIndexOutOfBoundsException nfe) {
                return def;
            }
        }

        @Override
        public int hashCode() {
            return Objects.hashCode(name);
        }

        @Override
        public boolean equals(Object o) {
            if (o == this) {
                return true;
            }
            if (o instanceof InterceptorProperty) {
                InterceptorProperty other = (InterceptorProperty) o;
                return Objects.equals(other.name, this.name);
            }
            return false;
        }
    }


    @Override
    public boolean isUseEquals() {
        return useEquals;
    }


    @Override
    public void setUseEquals(boolean useEquals) {
        this.useEquals = useEquals;
    }


    @Override
    public long getMaxAge() {
        return maxAge;
    }


    @Override
    public void setMaxAge(long maxAge) {
        this.maxAge = maxAge;
    }


    @Override
    public boolean getUseLock() {
        return useLock;
    }


    @Override
    public void setUseLock(boolean useLock) {
        this.useLock = useLock;
    }


    @Override
    public void setDataSource(Object ds) {
        if (ds instanceof DataSourceProxy) {
            throw new IllegalArgumentException(MessageFactory.get("poolProperties.layeredPoolsNotAllowed"));
        }
        this.dataSource = ds;
    }

    @Override
    public Object getDataSource() {
        return dataSource;
    }


    @Override
    public void setDataSourceJNDI(String jndiDS) {
        this.dataSourceJNDI = jndiDS;
    }

    @Override
    public String getDataSourceJNDI() {
        return this.dataSourceJNDI;
    }


    /**
     * Parses a property string into a Properties object. Pairs are separated by semicolons; a semicolon that is part
     * of a value may be escaped as {@code \;}, and the escape is preserved for the {@link Properties} reader.
     *
     * @param propText the property string with semicolon-separated key=value pairs
     * @param props    the Properties object to populate, or null to create a new one
     *
     * @return the populated Properties object
     */
    public static Properties getProperties(String propText, Properties props) {
        if (props == null) {
            props = new Properties();
        }
        if (propText != null) {
            try {
                // Load through a Reader: Properties.load(InputStream) decodes as
                // ISO-8859-1 while encoding the string to bytes uses the platform
                // charset, silently corrupting any non-ASCII value on a
                // UTF-8-default JVM. A Reader carries the exact characters, so no
                // charset conversion takes place at all.
                props.load(new StringReader(separateConnectionProperties(propText)));
            } catch (IOException ioe) {
                throw new IllegalArgumentException(MessageFactory.get(
                        "poolProperties.invalidConnectionProperties", ioe.getMessage()), ioe);
            } catch (RuntimeException x) {
                // Properties.load rejects a malformed Unicode escape with a
                // bare IllegalArgumentException that does not name the value's
                // owner; identify it as the connection properties string.
                throw new IllegalArgumentException(MessageFactory.get(
                        "poolProperties.invalidConnectionProperties", x.getMessage()), x);
            }
        }
        return props;
    }


    /**
     * Replaces the semicolons that separate the pairs of a connection-properties string with new lines, leaving an
     * escaped semicolon ({@code \;}) intact for the {@link Properties} reader to decode. A semicolon is escaped when
     * an odd number of backslashes immediately precede it, so the literal backslashes of a value such as {@code \\;}
     * still let the semicolon separate the next pair.
     *
     * @param propText the connection-properties string, not {@code null}
     *
     * @return the string with unescaped semicolons turned into line breaks
     */
    private static String separateConnectionProperties(String propText) {
        StringBuilder separated = new StringBuilder(propText.length());
        boolean escaped = false;
        for (int i = 0; i < propText.length(); i++) {
            char c = propText.charAt(i);
            if (c == '\\') {
                escaped = !escaped;
                separated.append(c);
            } else {
                separated.append(c == ';' && !escaped ? '\n' : c);
                escaped = false;
            }
        }
        return separated.toString();
    }

    @Override
    public boolean isAlternateUsernameAllowed() {
        return alternateUsernameAllowed;
    }

    @Override
    public void setAlternateUsernameAllowed(boolean alternateUsernameAllowed) {
        this.alternateUsernameAllowed = alternateUsernameAllowed;
    }


    @Override
    public void setCommitOnReturn(boolean commitOnReturn) {
        this.commitOnReturn = commitOnReturn;
    }

    @Override
    public boolean getCommitOnReturn() {
        return this.commitOnReturn;
    }

    @Override
    public void setRollbackOnReturn(boolean rollbackOnReturn) {
        this.rollbackOnReturn = rollbackOnReturn;
    }

    @Override
    public boolean getRollbackOnReturn() {
        return this.rollbackOnReturn;
    }

    @Override
    public void setRollbackOnAbandon(boolean rollbackOnAbandon) {
        this.rollbackOnAbandon = rollbackOnAbandon;
    }

    @Override
    public boolean getRollbackOnAbandon() {
        return this.rollbackOnAbandon;
    }

    /**
     * {@inheritDoc}
     *
     * @deprecated The disposable connection facade is always used, so this property no longer has any effect.
     */
    @Override
    @Deprecated
    public void setUseDisposableConnectionFacade(boolean useDisposableConnectionFacade) {
        this.useDisposableConnectionFacade = useDisposableConnectionFacade;
    }

    /**
     * {@inheritDoc}
     *
     * @deprecated The disposable connection facade is always used, so this property no longer has any effect.
     */
    @Override
    @Deprecated
    public boolean getUseDisposableConnectionFacade() {
        return useDisposableConnectionFacade;
    }

    @Override
    public void setLogValidationErrors(boolean logValidationErrors) {
        this.logValidationErrors = logValidationErrors;
    }

    @Override
    public boolean getLogValidationErrors() {
        return this.logValidationErrors;
    }

    @Override
    public boolean getPropagateInterruptState() {
        return propagateInterruptState;
    }

    @Override
    public void setPropagateInterruptState(boolean propagateInterruptState) {
        this.propagateInterruptState = propagateInterruptState;
    }

    @Override
    public boolean isIgnoreExceptionOnPreLoad() {
        return ignoreExceptionOnPreLoad;
    }

    @Override
    public void setIgnoreExceptionOnPreLoad(boolean ignoreExceptionOnPreLoad) {
        this.ignoreExceptionOnPreLoad = ignoreExceptionOnPreLoad;
    }

    /**
     * {@inheritDoc}
     *
     * @deprecated The statement facade is always used, so this property no longer has any effect.
     */
    @Override
    @Deprecated
    public boolean getUseStatementFacade() {
        return useStatementFacade;
    }

    /**
     * {@inheritDoc}
     *
     * @deprecated The statement facade is always used, so this property no longer has any effect.
     */
    @Override
    @Deprecated
    public void setUseStatementFacade(boolean useStatementFacade) {
        this.useStatementFacade = useStatementFacade;
    }

    /**
     * Creates the pool-private {@link PoolProperties} snapshot a pool reads from a configuration.
     * <p>
     * The snapshot is always a plain {@code PoolProperties}, never the subclass instance the caller supplied: a
     * configuration subclass can override getters (the test fixtures use that to observe when a value is read) and
     * carry instance fields that do not belong to the configuration. Copying the base fields directly keeps the
     * snapshot values and the class stable while leaving the caller's builder untouched and still usable.
     *
     * @param source the configuration to copy
     *
     * @return a plain PoolProperties copy
     */
    static PoolProperties copyOf(PoolConfiguration source) {
        if (!(source instanceof PoolProperties)) {
            throw new IllegalArgumentException(MessageFactory.get(
                    "connectionPool.unsupportedConfiguration", source.getClass().getName()));
        }
        PoolProperties from = (PoolProperties) source;
        // The credential, connection-properties, validator and interceptor
        // setters publish under the source monitor. Take the same monitor for
        // the whole copy so the snapshot cannot capture a collection midway
        // through a reconfiguration, or a string paired with the definitions
        // of another generation.
        synchronized (from) {
            PoolProperties copy = new PoolProperties(from.name);
            copyFields(copy, from);
            return copy;
        }
    }


    /**
     * Copies every non-static field of the plain configuration into the target. Reflection keeps scalar fields in step
     * with the class automatically; the mutable collections and arrays need explicit deep copies. The caller holds the
     * source monitor.
     *
     * @param target the plain copy to populate
     * @param source the configuration to copy
     */
    private static void copyFields(PoolProperties target, PoolProperties source) {
        try {
            for (Field field : PoolProperties.class.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                field.setAccessible(true);
                Object value = field.get(source);
                switch (field.getName()) {
                    case "dbProperties":
                        value = value == null ? null : PoolUtilities.clone((Properties) value);
                        break;
                    case "connectionPropertyKeys":
                        value = value == null ? null : new HashSet<>((Set<?>) value);
                        break;
                    case "initSQLs":
                        value = value == null ? null : ((String[]) value).clone();
                        break;
                    case "interceptors":
                        InterceptorDefinition[] definitions = (InterceptorDefinition[]) value;
                        if (definitions != null) {
                            InterceptorDefinition[] copies = new InterceptorDefinition[definitions.length];
                            for (int i = 0; i < definitions.length; i++) {
                                copies[i] = definitions[i] == null ? null : definitions[i].copy();
                            }
                            value = copies;
                        }
                        break;
                    default:
                        break;
                }
                field.set(target, value);
            }
        } catch (IllegalAccessException x) {
            throw new IllegalStateException(MessageFactory.get("poolProperties.snapshotCopyFailed"), x);
        }
    }


    /**
     * Returns a copy of the configuration, including a copy of the driver-properties collection so a defaults-backed
     * property resolves on the copy too, and independent copies of the parsed interceptor definitions and their
     * property maps. A property added to or replaced on a definition in one copy therefore cannot reconfigure the
     * other. The validator instance is runtime state and is shared by the copy; replacing it through
     * {@link #setValidator(Validator)} or {@link #setValidatorClassName(String)} only changes the copy it is called
     * on. The copy is taken under the monitor the reconfiguring setters hold, so a concurrent reconfiguration cannot
     * appear in the copy as a state no setter ever published.
     *
     * @return the copy
     * @throws CloneNotSupportedException if cloning of this class is ever refused
     */
    @Override
    protected synchronized Object clone() throws CloneNotSupportedException {
        PoolProperties clone = (PoolProperties) super.clone();
        Properties dbProperties = clone.dbProperties;
        if (dbProperties != null) {
            clone.dbProperties = PoolUtilities.clone(dbProperties);
        }
        InterceptorDefinition[] definitions = clone.interceptors;
        if (definitions != null) {
            InterceptorDefinition[] copies = new InterceptorDefinition[definitions.length];
            for (int i = 0; i < definitions.length; i++) {
                copies[i] = definitions[i] == null ? null : definitions[i].copy();
            }
            clone.interceptors = copies;
        }
        if (clone.initSQLs != null) {
            clone.initSQLs = clone.initSQLs.clone();
        }
        Set<String> keys = clone.connectionPropertyKeys;
        if (keys != null && !keys.isEmpty()) {
            clone.connectionPropertyKeys = new HashSet<>(keys);
        }
        return clone;
    }


    /**
     * Serializes the configuration under the monitor the reconfiguring setters hold, so the stream cannot capture a
     * state between two writes of one reconfiguration.
     *
     * @param oos the stream to write the object graph to
     *
     * @throws IOException if the stream fails
     */
    private void writeObject(ObjectOutputStream oos) throws IOException {
        synchronized (this) {
            oos.defaultWriteObject();
        }
    }


    /**
     * Replays the validator configuration after deserialization. The validator
     * instance is transient - it is runtime state, an object loaded through
     * some class loader and carrying whatever that loader can reach - but the
     * class name it was built from is serialized, and a configuration that
     * read back the name without rebuilding the instance would validate on the
     * query path while reporting the validator as configured, which is the
     * disagreement {@link #setValidatorClassName(String)} was made to log.
     * Replaying the setter rebuilds the instance in the reading JVM, or
     * reports - as the original setter did - why it could not be built there.
     *
     * @param ois the stream to read the object graph from
     *
     * @throws IOException if the stream fails
     * @throws ClassNotFoundException if a serialized class cannot be found
     */
    private void readObject(ObjectInputStream ois) throws IOException, ClassNotFoundException {
        ois.defaultReadObject();
        if (validatorClassName != null) {
            setValidatorClassName(validatorClassName);
        }
    }


}
