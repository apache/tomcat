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
package org.apache.coyote;

import java.io.IOException;
import java.net.InetAddress;
import java.net.SocketException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import javax.management.InstanceNotFoundException;
import javax.management.MBeanRegistration;
import javax.management.MBeanRegistrationException;
import javax.management.MBeanServer;
import javax.management.MalformedObjectNameException;
import javax.management.ObjectName;

import jakarta.servlet.http.HttpUpgradeHandler;
import jakarta.servlet.http.WebConnection;

import org.apache.coyote.http11.upgrade.InternalHttpUpgradeHandler;
import org.apache.coyote.http11.upgrade.UpgradeProcessorBase;
import org.apache.juli.logging.Log;
import org.apache.tomcat.InstanceManager;
import org.apache.tomcat.util.ExceptionUtils;
import org.apache.tomcat.util.collections.SynchronizedStack;
import org.apache.tomcat.util.modeler.Registry;
import org.apache.tomcat.util.net.AbstractEndpoint;
import org.apache.tomcat.util.net.AbstractEndpoint.Handler;
import org.apache.tomcat.util.net.SocketEvent;
import org.apache.tomcat.util.net.SocketWrapperBase;
import org.apache.tomcat.util.res.StringManager;

/**
 * Abstract base class for protocol handlers.
 *
 * @param <S> the type of the socket
 */
public abstract class AbstractProtocol<S> implements ProtocolHandler, MBeanRegistration {

    /**
     * The string manager for this package.
     */
    private static final StringManager sm = StringManager.getManager(AbstractProtocol.class);

    /**
     * Counter used to generate unique JMX names for connectors using automatic port binding.
     */
    private static final AtomicInteger nameCounter = new AtomicInteger(0);

    /**
     * Unique ID for this connector. Only used if the connector is configured to use a random port as the port will
     * change if stop(), start() is called.
     */
    private int nameIndex = 0;


    /**
     * Endpoint that provides low-level network I/O - must be matched to the ProtocolHandler implementation
     * (ProtocolHandler using NIO, requires NIO Endpoint etc.).
     */
    private final AbstractEndpoint<S,?> endpoint;


    /** The handler. */
    private Handler<S> handler;


    /** Set of processors currently waiting for async processing. */
    private final Set<Processor> waitingProcessors = ConcurrentHashMap.newKeySet();

    /** Scheduled future for the periodic monitor task. */
    private volatile ScheduledFuture<?> monitorFuture;

    /** Controller for the timeout scheduling. Accessed under timeoutSchedulingLock. */
    private ScheduledFuture<?> timeoutFuture = null;
    private boolean timeoutEnabled;
    /** Guards the scheduling of the asynchronous timeout task. */
    private final Object timeoutSchedulingLock = new Object();

    /**
     * Creates a new protocol handler.
     *
     * @param endpoint The endpoint for low-level network I/O
     */
    public AbstractProtocol(AbstractEndpoint<S,?> endpoint) {
        this.endpoint = endpoint;
        ConnectionHandler<S> cHandler = new ConnectionHandler<>(this);
        getEndpoint().setHandler(cHandler);
        setHandler(cHandler);
        setConnectionLinger(Constants.DEFAULT_CONNECTION_LINGER);
        setTcpNoDelay(Constants.DEFAULT_TCP_NO_DELAY);
    }


    // ----------------------------------------------- Generic property handling

    /**
     * Generic property setter used by the digester. Other code should not need to use this. The digester will only use
     * this method if it can't find a more specific setter. That means the property belongs to the Endpoint, the
     * ServerSocketFactory or some other lower level component. This method ensures that it is visible to both.
     *
     * @param name  The name of the property to set
     * @param value The value, in string form, to set for the property
     *
     * @return <code>true</code> if the property was set successfully, otherwise <code>false</code>
     */
    public boolean setProperty(String name, String value) {
        return endpoint.setProperty(name, value);
    }


    /**
     * Generic property getter used by the digester. Other code should not need to use this.
     *
     * @param name The name of the property to get
     *
     * @return The value of the property converted to a string
     */
    public String getProperty(String name) {
        return endpoint.getProperty(name);
    }


    // ------------------------------- Properties managed by the ProtocolHandler

    /**
     * Name of MBean for the Global Request Processor.
     */
    protected ObjectName rgOname = null;

    /**
     * Gets the MBean name for the Global Request Processor.
     *
     * @return the MBean name
     */
    public ObjectName getGlobalRequestProcessorMBeanName() {
        return rgOname;
    }

    /**
     * The adapter provides the link between the ProtocolHandler and the connector.
     */
    protected Adapter adapter;

    /**
     * Sets the adapter.
     *
     * @param adapter The adapter
     */
    @Override
    public void setAdapter(Adapter adapter) {
        this.adapter = adapter;
    }

    /**
     * Gets the adapter.
     *
     * @return the adapter
     */
    @Override
    public Adapter getAdapter() {
        return adapter;
    }


    /**
     * The maximum number of idle processors that will be retained in the cache and re-used with a subsequent request.
     * The default is 200. A value of -1 means unlimited. In the unlimited case, the theoretical maximum number of
     * cached Processor objects is {@link #getMaxConnections()} although it will usually be closer to
     * {@link #getMaxThreads()}.
     */
    protected int processorCache = 200;

    /**
     * Gets the processor cache size.
     *
     * @return the processor cache size
     */
    public int getProcessorCache() {
        return this.processorCache;
    }

    /**
     * Sets the maximum number of idle processors to cache.
     *
     * @param processorCache The processor cache size (-1 for unlimited)
     */
    public void setProcessorCache(int processorCache) {
        this.processorCache = processorCache;
    }


    private String clientCertProvider = null;

    /**
     * When client certificate information is presented in a form other than instances of
     * {@link java.security.cert.X509Certificate} it needs to be converted before it can be used and this property
     * controls which JSSE provider is used to perform the conversion. For example it is used with the AJP connectors
     * and with the {@link org.apache.catalina.valves.SSLValve}. If not specified, the default provider will be used.
     *
     * @return The name of the JSSE provider to use
     */
    public String getClientCertProvider() {
        return clientCertProvider;
    }

    /**
     * Sets the JSSE provider to use for client certificate conversion.
     *
     * @param s The provider name
     */
    public void setClientCertProvider(String s) {
        this.clientCertProvider = s;
    }


    private int maxHeaderCount = 100;

    /**
     * Gets the maximum header count.
     *
     * @return the maximum header count
     */
    public int getMaxHeaderCount() {
        return maxHeaderCount;
    }

    /**
     * Sets the maximum header count.
     *
     * @param maxHeaderCount The maximum header count
     */
    public void setMaxHeaderCount(int maxHeaderCount) {
        this.maxHeaderCount = maxHeaderCount;
    }


    /**
     * Checks if sendfile is supported.
     *
     * @return <code>true</code> if sendfile is supported
     */
    @Override
    public boolean isSendfileSupported() {
        return endpoint.getUseSendfile();
    }

    /**
     * Gets the protocol ID.
     *
     * @return the protocol ID
     */
    @Override
    public String getId() {
        return endpoint.getId();
    }


    // ---------------------- Properties that are passed through to the EndPoint


    /**
     * Gets the executor for this protocol handler.
     *
     * @return the executor
     */
    @Override
    public Executor getExecutor() {
        return endpoint.getExecutor();
    }

    /**
     * Sets the executor for this protocol handler.
     *
     * @param executor The executor
     */
    @Override
    public void setExecutor(Executor executor) {
        endpoint.setExecutor(executor);
    }


    /**
     * Gets the utility executor for this protocol handler.
     *
     * @return The utility executor
     */
    @Override
    public ScheduledExecutorService getUtilityExecutor() {
        return endpoint.getUtilityExecutor();
    }

    /**
     * Sets the utility executor for this protocol handler.
     *
     * @param utilityExecutor The utility executor
     */
    @Override
    public void setUtilityExecutor(ScheduledExecutorService utilityExecutor) {
        endpoint.setUtilityExecutor(utilityExecutor);
    }


    /**
     * Gets the maximum number of threads.
     *
     * @return the maximum number of threads
     */
    public int getMaxThreads() {
        return endpoint.getMaxThreads();
    }

    /**
     * Sets the maximum number of threads.
     *
     * @param maxThreads The maximum number of threads
     */
    public void setMaxThreads(int maxThreads) {
        endpoint.setMaxThreads(maxThreads);
    }

    /**
     * Gets the maximum number of connections.
     *
     * @return the maximum number of connections
     */
    public int getMaxConnections() {
        return endpoint.getMaxConnections();
    }

    /**
     * Sets the maximum number of connections.
     *
     * @param maxConnections The maximum number of connections
     */
    public void setMaxConnections(int maxConnections) {
        endpoint.setMaxConnections(maxConnections);
    }

    /**
     * Gets the minimum number of spare threads.
     *
     * @return the minimum spare threads
     */
    public int getMinSpareThreads() {
        return endpoint.getMinSpareThreads();
    }

    /**
     * Sets the minimum number of spare threads.
     *
     * @param minSpareThreads The minimum spare threads
     */
    public void setMinSpareThreads(int minSpareThreads) {
        endpoint.setMinSpareThreads(minSpareThreads);
    }

    /**
     * Gets the thread priority.
     *
     * @return the thread priority
     */
    public int getThreadPriority() {
        return endpoint.getThreadPriority();
    }

    /**
     * Sets the thread priority.
     *
     * @param threadPriority The thread priority
     */
    public void setThreadPriority(int threadPriority) {
        endpoint.setThreadPriority(threadPriority);
    }

    /**
     * Gets the maximum queue size.
     *
     * @return the maximum queue size
     */
    public int getMaxQueueSize() {
        return endpoint.getMaxQueueSize();
    }

    /**
     * Sets the maximum queue size.
     *
     * @param maxQueueSize The maximum queue size
     */
    public void setMaxQueueSize(int maxQueueSize) {
        endpoint.setMaxQueueSize(maxQueueSize);
    }

    /**
     * Gets the accept count.
     *
     * @return the accept count
     */
    public int getAcceptCount() {
        return endpoint.getAcceptCount();
    }

    /**
     * Sets the accept count.
     *
     * @param acceptCount The accept count
     */
    public void setAcceptCount(int acceptCount) {
        endpoint.setAcceptCount(acceptCount);
    }


    /**
     * Gets whether TCP no-delay is enabled.
     *
     * @return <code>true</code> if TCP no-delay is enabled
     */
    public boolean getTcpNoDelay() {
        return endpoint.getTcpNoDelay();
    }

    /**
     * Sets whether TCP no-delay is enabled.
     *
     * @param tcpNoDelay <code>true</code> to enable TCP no-delay
     */
    public void setTcpNoDelay(boolean tcpNoDelay) {
        endpoint.setTcpNoDelay(tcpNoDelay);
    }

    /**
     * Gets the connection linger time.
     *
     * @return the connection linger time
     */
    public int getConnectionLinger() {
        return endpoint.getConnectionLinger();
    }


    /**
     * Sets the connection linger time.
     *
     * @param connectionLinger The connection linger time
     */
    public void setConnectionLinger(int connectionLinger) {
        endpoint.setConnectionLinger(connectionLinger);
    }


    /**
     * The time Tomcat will wait for a subsequent request before closing the connection. The default is
     * {@link #getConnectionTimeout()}.
     *
     * @return The timeout in milliseconds
     */
    public int getKeepAliveTimeout() {
        return endpoint.getKeepAliveTimeout();
    }


    /**
     * Sets the keep-alive timeout.
     *
     * @param keepAliveTimeout The keep-alive timeout in milliseconds
     */
    public void setKeepAliveTimeout(int keepAliveTimeout) {
        endpoint.setKeepAliveTimeout(keepAliveTimeout);
    }


    /**
     * Gets the address.
     *
     * @return the address
     */
    public InetAddress getAddress() {
        return endpoint.getAddress();
    }


    /**
     * Sets the address.
     *
     * @param ia The address
     */
    public void setAddress(InetAddress ia) {
        endpoint.setAddress(ia);
    }


    /**
     * Gets the port.
     *
     * @return the port
     */
    public int getPort() {
        return endpoint.getPort();
    }


    /**
     * Sets the port.
     *
     * @param port The port
     */
    public void setPort(int port) {
        endpoint.setPort(port);
    }


    /**
     * Gets the port offset.
     *
     * @return the port offset
     */
    public int getPortOffset() {
        return endpoint.getPortOffset();
    }


    /**
     * Sets the port offset.
     *
     * @param portOffset The port offset
     */
    public void setPortOffset(int portOffset) {
        endpoint.setPortOffset(portOffset);
    }

    /**
     * Gets the port with offset applied.
     *
     * @return the port with offset
     */
    public int getPortWithOffset() {
        return endpoint.getPortWithOffset();
    }


    /**
     * Gets the local port.
     *
     * @return the local port
     */
    public int getLocalPort() {
        return endpoint.getLocalPort();
    }


    /**
     * Gets the connection timeout.
     * When Tomcat expects data from the client, this is the time Tomcat will wait for that data to arrive before
     * closing the connection.
     *
     * @return the connection timeout
     */
    public int getConnectionTimeout() {
        return endpoint.getConnectionTimeout();
    }


    /**
     * Sets the connection timeout.
     *
     * @param timeout The connection timeout in milliseconds
     */
    public void setConnectionTimeout(int timeout) {
        endpoint.setConnectionTimeout(timeout);
    }


    /**
     * Gets the connection count.
     *
     * @return the connection count
     */
    public long getConnectionCount() {
        return endpoint.getConnectionCount();
    }


    /**
     * Sets the acceptor thread priority.
     *
     * @param threadPriority The thread priority
     */
    public void setAcceptorThreadPriority(int threadPriority) {
        endpoint.setAcceptorThreadPriority(threadPriority);
    }


    /**
     * Gets the acceptor thread priority.
     *
     * @return the acceptor thread priority
     */
    public int getAcceptorThreadPriority() {
        return endpoint.getAcceptorThreadPriority();
    }


    // ---------------------------------------------------------- Public methods


    /**
     * Gets the name index for this protocol.
     *
     * @return the name index
     */
    public synchronized int getNameIndex() {
        if (nameIndex == 0) {
            nameIndex = nameCounter.incrementAndGet();
        }

        return nameIndex;
    }


    /**
     * Gets the name of this protocol instance.
     * The name will be prefix-id if the endpoint id is non-null, prefix-address-port if address is non-null and
     * prefix-port if the address is null.
     *
     * @return A name for this protocol instance that is appropriately quoted for use in an ObjectName.
     */
    public String getName() {
        return ObjectName.quote(getNameInternal());
    }


    /**
     * Gets the internal name for this protocol instance.
     *
     * @return The internal name
     */
    private String getNameInternal() {
        StringBuilder name = new StringBuilder(getNamePrefix());
        name.append('-');
        String id = getId();
        if (id != null) {
            name.append(id);
        } else {
            if (getAddress() != null) {
                name.append(getAddress().getHostAddress());
                name.append('-');
            }
            int port = getPortWithOffset();
            if (port == 0) {
                // Auto binding is in use. Check if port is known
                name.append("auto-");
                name.append(getNameIndex());
                port = getLocalPort();
                if (port != -1) {
                    name.append('-');
                    name.append(port);
                }
            } else {
                name.append(port);
            }
        }
        return name.toString();
    }


    /**
     * Adds a processor to the waiting processors set.
     *
     * @param processor The processor
     */
    public void addWaitingProcessor(Processor processor) {
        if (getLog().isTraceEnabled()) {
            getLog().trace(sm.getString("abstractProtocol.waitingProcessor.add", processor));
        }
        waitingProcessors.add(processor);
    }


    /**
     * Removes a processor from the waiting processors set.
     *
     * @param processor The processor
     */
    public void removeWaitingProcessor(Processor processor) {
        boolean result = waitingProcessors.remove(processor);
        if (getLog().isTraceEnabled()) {
            getLog().trace(
                    sm.getString("abstractProtocol.waitingProcessor.remove", processor, Boolean.valueOf(result)));
        }
    }


    /*
     * Primarily for debugging and testing. Could be exposed via JMX if considered useful.
     */
    /**
     * Gets the count of waiting processors.
     *
     * @return the waiting processor count
     */
    public int getWaitingProcessorCount() {
        return waitingProcessors.size();
    }


    // ----------------------------------------------- Accessors for sub-classes

    /**
     * Gets the endpoint.
     *
     * @return the endpoint
     */
    protected AbstractEndpoint<S,?> getEndpoint() {
        return endpoint;
    }

    /**
     * Gets the handler.
     *
     * @return the handler
     */
    public Handler<S> getHandler() {
        return handler;
    }

    /**
     * Sets the handler.
     *
     * @param handler The handler
     */
    protected void setHandler(Handler<S> handler) {
        this.handler = handler;
    }


    // -------------------------------------------------------- Abstract methods

    /**
     * Concrete implementations need to provide access to their logger to be used by the abstract classes.
     *
     * @return the logger
     */
    protected abstract Log getLog();


    /**
     * Obtain the prefix to be used when construction a name for this protocol handler. The name will be
     * prefix-address-port.
     *
     * @return the prefix
     */
    protected abstract String getNamePrefix();


    /**
     * Obtain the name of the protocol, (Http, Ajp, etc.). Used with JMX.
     *
     * @return the protocol name
     */
    protected abstract String getProtocolName();


    /**
     * Find a suitable handler for the protocol negotiated at the network layer.
     *
     * @param name The name of the requested negotiated protocol.
     *
     * @return The instance where {@link UpgradeProtocol#getAlpnName()} matches the requested protocol
     */
    protected abstract UpgradeProtocol getNegotiatedProtocol(String name);


    /**
     * Find a suitable handler for the protocol upgraded name specified. This is used for direct connection protocol
     * selection.
     *
     * @param name The name of the requested negotiated protocol.
     *
     * @return The instance where {@link UpgradeProtocol#getAlpnName()} matches the requested protocol
     */
    protected abstract UpgradeProtocol getUpgradeProtocol(String name);


    /**
     * Create and configure a new Processor instance for the current protocol implementation.
     *
     * @return A fully configured Processor instance that is ready to use
     */
    protected abstract Processor createProcessor();


    /**
     * Create and configure a new Processor instance for upgrade connections.
     *
     * @param socket       The socket for the upgrade connection
     * @param upgradeToken The upgrade token containing upgrade information
     * @return A fully configured Processor instance that is ready to use
     */
    protected abstract Processor createUpgradeProcessor(SocketWrapperBase<?> socket, UpgradeToken upgradeToken);


    // ----------------------------------------------------- JMX related methods

    /** The domain for JMX. */
    protected String domain;
    /** The JMX object name. */
    protected ObjectName oname;
    /** The MBean server. */
    protected MBeanServer mserver;

    /**
     * Gets the object name.
     *
     * @return the object name
     */
    public ObjectName getObjectName() {
        return oname;
    }

    /**
     * Gets the domain.
     *
     * @return the domain
     */
    public String getDomain() {
        return domain;
    }


    /**
     * Pre-registers this MBean.
     *
     * @param server The MBean server
     * @param name   The object name
     *
     * @return the object name
     *
     * @throws Exception if registration fails
     */
    @Override
    public ObjectName preRegister(MBeanServer server, ObjectName name) throws Exception {
        oname = name;
        mserver = server;
        domain = name.getDomain();
        return name;
    }

    /**
     * Post-registers this MBean.
     *
     * @param registrationDone The registration status
     */
    @Override
    public void postRegister(Boolean registrationDone) {
        // NOOP
    }

    /**
     * Pre-deregisters this MBean.
     *
     * @throws Exception if deregistration fails
     */
    @Override
    public void preDeregister() throws Exception {
        // NOOP
    }

    /**
     * Post-deregisters this MBean.
     */
    @Override
    public void postDeregister() {
        // NOOP
    }

    private ObjectName createObjectName() throws MalformedObjectNameException {
        // Use the same domain as the connector
        domain = getAdapter().getDomain();

        if (domain == null) {
            return null;
        }

        StringBuilder name = new StringBuilder(getDomain());
        name.append(":type=ProtocolHandler,port=");
        int port = getPortWithOffset();
        if (port > 0) {
            name.append(port);
        } else {
            name.append("auto-");
            name.append(getNameIndex());
        }
        InetAddress address = getAddress();
        if (address != null) {
            name.append(",address=");
            name.append(ObjectName.quote(address.getHostAddress()));
        }
        if (isUdp()) {
            name.append(",transport=UDP");
        }
        return new ObjectName(name.toString());
    }


    // ------------------------------------------------------- Lifecycle methods

    /*
     * NOTE: There is no maintenance of state or checking for valid transitions within this class. It is expected that
     * the connector will maintain state and prevent invalid state transitions.
     */

    /**
     * Initializes the protocol handler.
     *
     * @throws Exception if initialization fails
     */
    @Override
    public void init() throws Exception {
        if (getLog().isInfoEnabled()) {
            getLog().info(sm.getString("abstractProtocolHandler.init", getName()));
            logPortOffset();
        }

        if (oname == null) {
            // Component not pre-registered so register it
            oname = createObjectName();
            if (oname != null) {
                Registry.getRegistry(null).registerComponent(this, oname, null);
            }
        }

        if (this.domain != null) {
            ObjectName rgOname = new ObjectName(domain + ":type=GlobalRequestProcessor,name=" + getName());
            this.rgOname = rgOname;
            Registry.getRegistry(null).registerComponent(getHandler().getGlobal(), rgOname, null);
        }

        String endpointName = getName();
        endpoint.setName(endpointName.substring(1, endpointName.length() - 1));
        endpoint.setDomain(domain);

        endpoint.init();
    }


    /**
     * Starts the protocol handler.
     *
     * @throws Exception if start fails
     */
    @Override
    public void start() throws Exception {
        if (getLog().isInfoEnabled()) {
            getLog().info(sm.getString("abstractProtocolHandler.start", getName()));
            logPortOffset();
        }

        endpoint.start();
        synchronized (timeoutSchedulingLock) {
            timeoutEnabled = true;
        }
        monitorFuture = getUtilityExecutor().scheduleWithFixedDelay(this::startAsyncTimeout, 0, 60, TimeUnit.SECONDS);
    }


    /**
     * Note: The name of this method originated with the Servlet 3.0 asynchronous processing but evolved over time to
     * represent a timeout that is triggered independently of the socket read/write timeouts.
     */
    protected void startAsyncTimeout() {
        synchronized (timeoutSchedulingLock) {
            if (timeoutFuture == null || timeoutFuture.isDone()) {
                if (timeoutFuture != null && timeoutFuture.isDone()) {
                    // There was an error executing the scheduled task, get it and log it
                    try {
                        timeoutFuture.get();
                    } catch (InterruptedException | ExecutionException | CancellationException e) {
                        getLog().error(sm.getString("abstractProtocolHandler.asyncTimeoutError"), e);
                    }
                }
                if (timeoutEnabled) {
                    timeoutFuture = getUtilityExecutor().scheduleAtFixedRate(() -> {
                        long now = System.nanoTime();
                        if (now == Long.MIN_VALUE) {
                            // Valid time but timeoutAsync() uses it to force a timeout. 1ns makes no difference here.
                            now++;
                        }
                        for (Processor processor : waitingProcessors) {
                            processor.timeoutAsync(now);
                        }
                    }, 1, 1, TimeUnit.SECONDS);
                }
            }
        }
    }

    /**
     * Stops the async timeout scheduler.
     */
    protected void stopAsyncTimeout() {
        synchronized (timeoutSchedulingLock) {
            if (timeoutFuture != null) {
                timeoutFuture.cancel(false);
                timeoutFuture = null;
            }
            timeoutEnabled = false;
        }
    }

    /**
     * Pauses the protocol handler.
     *
     * @throws Exception if pause fails
     */
    @Override
    public void pause() throws Exception {
        if (getLog().isInfoEnabled()) {
            getLog().info(sm.getString("abstractProtocolHandler.pause", getName()));
        }

        endpoint.pause();
    }


    /**
     * Checks if the protocol handler is paused.
     *
     * @return <code>true</code> if paused
     */
    public boolean isPaused() {
        return endpoint.isPaused();
    }


    /**
     * Resumes the protocol handler.
     *
     * @throws Exception if resume fails
     */
    @Override
    public void resume() throws Exception {
        if (getLog().isInfoEnabled()) {
            getLog().info(sm.getString("abstractProtocolHandler.resume", getName()));
        }

        endpoint.resume();
    }


    /**
     * Stops the protocol handler.
     *
     * @throws Exception if stop fails
     */
    @Override
    public void stop() throws Exception {
        if (getLog().isInfoEnabled()) {
            getLog().info(sm.getString("abstractProtocolHandler.stop", getName()));
            logPortOffset();
        }

        if (monitorFuture != null) {
            monitorFuture.cancel(true);
            monitorFuture = null;
        }
        stopAsyncTimeout();
        // Timeout any waiting processor
        List<Processor> asyncProcessors = new ArrayList<>();
        for (Processor processor : waitingProcessors) {
            processor.timeoutAsync(Long.MIN_VALUE);
            if (!processor.isUpgrade()) {
                asyncProcessors.add(processor);
            }
        }
        awaitAsyncTimeouts(asyncProcessors);

        endpoint.stop();
    }


    /*
     * The timeouts forced by stop() are dispatched to the executor. Once the endpoint stops, an event that has not
     * started processing is discarded and the application is never notified. Wait until processing of each timeout
     * has started, for no longer than executorTerminationTimeoutMillis, the time that stopping the connector allows
     * request processing threads to finish.
     */
    private void awaitAsyncTimeouts(List<Processor> processors) {
        long waitMillis = endpoint.getExecutorTerminationTimeoutMillis();
        processors.removeIf(this::isAsyncTimeoutStarted);
        if (processors.isEmpty() || waitMillis <= 0) {
            return;
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMillis);
        long remainingMillis = waitMillis;
        while (remainingMillis > 0 && !processors.isEmpty()) {
            // Stop accepting new connections while waiting. The endpoint is not paused yet if the connector was
            // stopped directly rather than by its service, and it may be resumed by another thread.
            if (!endpoint.isPaused()) {
                endpoint.pause();
            }
            try {
                Thread.sleep(Math.min(50, remainingMillis));
            } catch (InterruptedException e) {
                Thread.interrupted();
                break;
            }
            processors.removeIf(this::isAsyncTimeoutStarted);
            remainingMillis = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
        }
        if (!processors.isEmpty()) {
            getLog().warn(sm.getString("abstractProtocol.stop.asyncTimeoutIncomplete",
                    Integer.valueOf(processors.size()), Long.valueOf(waitMillis), getName()));
        }
    }


    /*
     * Processing of the timeout marks it as processed when it reaches the application, after which
     * checkAsyncTimeoutGeneration() returns false, as it does once the asynchronous request moves to a new generation.
     * Whether the processor is in the waiting processors says nothing: it leaves them while it processes any event,
     * e.g. a read for a ReadListener, while the timeout may still be queued. Once the processor is no longer
     * asynchronous, the request the timeout was for has ended and the timeout would be ignored.
     */
    private boolean isAsyncTimeoutStarted(Processor processor) {
        return !processor.checkAsyncTimeoutGeneration() || !processor.isAsync();
    }


    /**
     * Destroys the protocol handler.
     *
     * @throws Exception if destroy fails
     */
    @Override
    public void destroy() throws Exception {
        if (getLog().isInfoEnabled()) {
            getLog().info(sm.getString("abstractProtocolHandler.destroy", getName()));
            logPortOffset();
        }

        try {
            endpoint.destroy();
        } finally {
            if (oname != null) {
                if (mserver == null) {
                    Registry.getRegistry(null).unregisterComponent(oname);
                } else {
                    // Possibly registered with a different MBeanServer
                    try {
                        mserver.unregisterMBean(oname);
                    } catch (MBeanRegistrationException | InstanceNotFoundException e) {
                        getLog().info(sm.getString("abstractProtocol.mbeanDeregistrationFailed", oname, mserver));
                    }
                }
            }

            ObjectName rgOname = getGlobalRequestProcessorMBeanName();
            if (rgOname != null) {
                Registry.getRegistry(null).unregisterComponent(rgOname);
            }
        }
    }


    /**
     * Closes the server socket gracefully.
     */
    @Override
    public void closeServerSocketGraceful() {
        endpoint.closeServerSocketGraceful();
    }


    /**
     * Awaits for connections to close.
     *
     * @param waitMillis The maximum time to wait in milliseconds
     *
     * @return the number of connections remaining after the wait
     */
    @Override
    public long awaitConnectionsClose(long waitMillis) {
        getLog().info(sm.getString("abstractProtocol.closeConnectionsAwait", Long.valueOf(waitMillis), getName()));
        return endpoint.awaitConnectionsClose(waitMillis);
    }


    private void logPortOffset() {
        if (getPort() != getPortWithOffset()) {
            getLog().info(sm.getString("abstractProtocolHandler.portOffset", getName(), String.valueOf(getPort()),
                    String.valueOf(getPortOffset())));
        }
    }


    // ------------------------------------------- Connection handler base class

    /**
     * Connection handler base class.
     *
     * @param <S> the type of the socket
     */
    protected static class ConnectionHandler<S> implements AbstractEndpoint.Handler<S> {

        /** The protocol handler. */
        private final AbstractProtocol<S> proto;
        private final RequestGroupInfo global = new RequestGroupInfo();
        private final AtomicLong registerCount = new AtomicLong(0);
        private final RecycledProcessors recycledProcessors = new RecycledProcessors(this);

        /**
         * Creates a new connection handler.
         *
         * @param proto The protocol
         */
        public ConnectionHandler(AbstractProtocol<S> proto) {
            this.proto = proto;
        }

        /**
         * Gets the protocol.
         *
         * @return the protocol
         */
        protected AbstractProtocol<S> getProtocol() {
            return proto;
        }

        /**
         * Gets the logger.
         *
         * @return the logger
         */
        protected Log getLog() {
            return getProtocol().getLog();
        }

        /**
         * Gets the global request processor.
         *
         * @return the global request processor
         */
        @Override
        public Object getGlobal() {
            return global;
        }

        /**
         * Recycles the handler.
         */
        @Override
        public void recycle() {
            recycledProcessors.clear();
        }

        /**
         * Processes a socket event.
         *
         * @param wrapper The socket wrapper
         * @param status  The socket event
         *
         * @return the socket state
         */
        @Override
        public SocketState process(SocketWrapperBase<S> wrapper, SocketEvent status) {
            if (getLog().isTraceEnabled()) {
                getLog().trace(sm.getString("abstractConnectionHandler.process", wrapper.getSocket(), status));
            }
            if (wrapper == null) {
                // Nothing to do. Socket has been closed.
                return SocketState.CLOSED;
            }

            S socket = wrapper.getSocket();

            // We take complete ownership of the Processor inside of this method to ensure
            // no other thread can release it while we're using it. Whatever processor is
            // held by this variable will be associated with the SocketWrapper before this
            // method returns.
            Processor processor = (Processor) wrapper.takeCurrentProcessor();
            if (getLog().isTraceEnabled()) {
                getLog().trace(sm.getString("abstractConnectionHandler.connectionsGet", processor, socket));
            }

            // Timeouts are calculated on a dedicated thread and then
            // dispatched. Because of delays in the dispatch process, the
            // timeout may no longer be required. Check here and avoid
            // unnecessary processing.
            if (SocketEvent.TIMEOUT == status && (processor == null || !processor.isAsync() && !processor.isUpgrade() ||
                    processor.isAsync() && !processor.checkAsyncTimeoutGeneration())) {
                // This is effectively a NO-OP
                return SocketState.OPEN;
            }

            if (processor != null) {
                // Make sure an async timeout doesn't fire
                getProtocol().removeWaitingProcessor(processor);
            } else if (status == SocketEvent.DISCONNECT || status == SocketEvent.ERROR) {
                // Nothing to do. Endpoint requested a close and there is no
                // longer a processor associated with this socket.
                return SocketState.CLOSED;
            }

            /*
             * Tracks an HTTP upgrade for which the processor that was handling the HTTP request has been released but
             * the upgrade processor that takes ownership of the HttpUpgradeHandler has not yet been created. If
             * something goes wrong in that window there is no processor that cleanUpIfUpgrade() can use to find the
             * handler.
             */
            UpgradeToken pendingUpgradeToken = null;

            try {
                if (processor == null) {
                    String negotiatedProtocol = wrapper.getNegotiatedProtocol();
                    // OpenSSL typically returns null whereas JSSE typically
                    // returns "" when no protocol is negotiated
                    if (negotiatedProtocol != null && !negotiatedProtocol.isEmpty()) {
                        UpgradeProtocol upgradeProtocol = getProtocol().getNegotiatedProtocol(negotiatedProtocol);
                        if (upgradeProtocol != null) {
                            processor = upgradeProtocol.getProcessor(wrapper, getProtocol().getAdapter());
                            if (getLog().isTraceEnabled()) {
                                getLog().trace(sm.getString("abstractConnectionHandler.processorCreate", processor));
                            }
                        } else if (negotiatedProtocol.equals("http/1.1")) {
                            // Explicitly negotiated the default protocol.
                            // Obtain a processor below.
                        } else {
                            // TODO:
                            // OpenSSL 1.0.2's ALPN callback doesn't support
                            // failing the handshake with an error if no
                            // protocol can be negotiated. Therefore, we need to
                            // fail the connection here. Once this is fixed,
                            // replace the code below with the commented out
                            // block.
                            if (getLog().isDebugEnabled()) {
                                getLog().debug(sm.getString("abstractConnectionHandler.negotiatedProcessor.fail",
                                        negotiatedProtocol));
                            }
                            return SocketState.CLOSED;
                            /*
                             * To replace the code above once OpenSSL 1.1.0 is used. // Failed to create processor. This
                             * is a bug. throw new IllegalStateException(sm.getString(
                             * "abstractConnectionHandler.negotiatedProcessor.fail", negotiatedProtocol));
                             */
                        }
                    }
                }
                if (processor == null) {
                    processor = recycledProcessors.pop();
                    if (getLog().isTraceEnabled()) {
                        getLog().trace(sm.getString("abstractConnectionHandler.processorPop", processor));
                    }
                }
                if (processor == null) {
                    processor = getProtocol().createProcessor();
                    register(processor);
                    if (getLog().isTraceEnabled()) {
                        getLog().trace(sm.getString("abstractConnectionHandler.processorCreate", processor));
                    }
                }

                processor.setSslSupport(wrapper.getSslSupport());

                SocketState state;
                do {
                    state = processor.process(wrapper, status);

                    if (state == SocketState.UPGRADING) {
                        // Get the HTTP upgrade handler
                        UpgradeToken upgradeToken = processor.getUpgradeToken();
                        // Restore leftover input to the wrapper so the upgrade
                        // processor can process it.
                        ByteBuffer leftOverInput = processor.getLeftoverInput();
                        wrapper.unRead(leftOverInput);
                        if (upgradeToken == null) {
                            // Assume direct HTTP/2 connection
                            UpgradeProtocol upgradeProtocol = getProtocol().getUpgradeProtocol("h2c");
                            if (upgradeProtocol != null) {
                                // Release the Http11 processor to be re-used
                                release(processor);
                                // Make sure the released processor is not used or released again if the next step fails
                                processor = null;
                                // Create the upgrade processor
                                processor = upgradeProtocol.getProcessor(wrapper, getProtocol().getAdapter());
                            } else {
                                if (getLog().isDebugEnabled()) {
                                    getLog().debug(
                                            sm.getString("abstractConnectionHandler.negotiatedProcessor.fail", "h2c"));
                                }
                                // Exit loop and trigger appropriate clean-up
                                state = SocketState.CLOSED;
                            }
                        } else {
                            HttpUpgradeHandler httpUpgradeHandler = upgradeToken.httpUpgradeHandler();
                            // Release the Http11 processor to be re-used
                            release(processor);
                            /*
                             * The released processor no longer references the upgrade token. Make sure it is not used
                             * or released again and that the handler is cleaned up if the next step fails.
                             */
                            processor = null;
                            pendingUpgradeToken = upgradeToken;
                            // Create the upgrade processor
                            processor = getProtocol().createUpgradeProcessor(wrapper, upgradeToken);
                            // The upgrade processor now owns the upgrade token
                            pendingUpgradeToken = null;
                            if (getLog().isTraceEnabled()) {
                                getLog().trace(
                                        sm.getString("abstractConnectionHandler.upgradeCreate", processor, wrapper));
                            }
                            // Initialise the upgrade handler (which may trigger
                            // some IO using the new protocol which is why the lines
                            // above are necessary)
                            // This cast should be safe. If it fails the error
                            // handling for the surrounding try/catch will deal with
                            // it.
                            if (upgradeToken.instanceManager() == null) {
                                httpUpgradeHandler.init((WebConnection) processor);
                            } else {
                                ClassLoader oldCL = upgradeToken.contextBind().bind(null);
                                try {
                                    httpUpgradeHandler.init((WebConnection) processor);
                                } finally {
                                    upgradeToken.contextBind().unbind(oldCL);
                                }
                            }
                            if (httpUpgradeHandler instanceof InternalHttpUpgradeHandler) {
                                if (((InternalHttpUpgradeHandler) httpUpgradeHandler).hasAsyncIO()) {
                                    // The handler will initiate all further I/O
                                    state = SocketState.ASYNC_IO;
                                }
                            }
                        }
                    }
                } while (state == SocketState.UPGRADING);

                if (state == SocketState.LONG) {
                    // In the middle of processing a request/response. Keep the
                    // socket associated with the processor. Exact requirements
                    // depend on type of long poll
                    longPoll(wrapper, processor);
                    if (processor.isAsync()) {
                        getProtocol().addWaitingProcessor(processor);
                    }
                } else if (state == SocketState.OPEN) {
                    // In keep-alive but between requests. OK to recycle
                    // processor. Continue to poll for the next request.
                    release(processor);
                    processor = null;
                    wrapper.registerReadInterest();
                } else if (state == SocketState.SENDFILE) {
                    // Sendfile in progress. If it fails, the socket will be
                    // closed. If it works, the socket either be added to the
                    // poller (or equivalent) to await more data or processed
                    // if there are any pipe-lined requests remaining.
                } else if (state == SocketState.UPGRADED) {
                    // Don't add sockets back to the poller if this was a
                    // non-blocking write otherwise the poller may trigger
                    // multiple read events which may lead to thread starvation
                    // in the connector. The write() method will add this socket
                    // to the poller if necessary.
                    if (status != SocketEvent.OPEN_WRITE) {
                        longPoll(wrapper, processor);
                        getProtocol().addWaitingProcessor(processor);
                    }
                } else if (state == SocketState.UPGRADED_HALF_CLOSED) {
                    // Don't add sockets back to the poller.
                    // The handler will register for write as required
                    // Add to waiting processors so the processor is visible if the protocol is stopped
                    getProtocol().addWaitingProcessor(processor);
                } else if (state == SocketState.ASYNC_IO) {
                    // Don't add sockets back to the poller.
                    // The handler will initiate all further I/O
                    if (status != SocketEvent.OPEN_WRITE) {
                        getProtocol().addWaitingProcessor(processor);
                    }
                } else if (state == SocketState.SUSPENDED) {
                    // Don't add sockets back to the poller.
                    // The resumeProcessing() method will add this socket
                    // to the poller.
                } else {
                    // Connection closed. OK to recycle the processor.
                    // Processors handling upgrades require additional clean-up
                    // before release.
                    cleanUpIfUpgrade(processor);

                    release(processor);
                    processor = null;
                }

                if (processor != null) {
                    wrapper.setCurrentProcessor(processor);
                    if (wrapper.isClosed()) {
                        /*
                         * The socket was closed while this thread owned the processor so the close could not release
                         * it.
                         */
                        release(wrapper);
                    }
                }
                return state;
            } catch (SocketException e) {
                // SocketExceptions are normal
                if (getLog().isDebugEnabled()) {
                    getLog().debug(sm.getString("abstractConnectionHandler.socketexception.debug"), e);
                }
            } catch (IOException ioe) {
                // IOExceptions are normal
                if (getLog().isDebugEnabled()) {
                    getLog().debug(sm.getString("abstractConnectionHandler.ioexception.debug"), ioe);
                }
            } catch (ProtocolException e) {
                // Protocol exceptions normally mean the client sent invalid or incomplete data.
                if (getLog().isDebugEnabled()) {
                    getLog().debug(sm.getString("abstractConnectionHandler.protocolexception.debug"), e);
                }
            }
            // Future developers: if you discover any other
            // rare-but-nonfatal exceptions, catch them here, and log as
            // above.
            catch (OutOfMemoryError oome) {
                // Try and handle this here to give Tomcat a chance to close the
                // connection and prevent clients waiting until they time out.
                // Worst case, it isn't recoverable and the attempt at logging
                // will trigger another OOME.
                getLog().error(sm.getString("abstractConnectionHandler.oome"), oome);
            } catch (Throwable t) {
                ExceptionUtils.handleThrowable(t);
                // any other exception or error is odd. Here we log it
                // with "ERROR" level, so it will show up even on
                // less-than-verbose logs.
                getLog().error(sm.getString("abstractConnectionHandler.error"), t);
            }

            // Processors handling upgrades require additional clean-up
            // before release.
            cleanUpIfUpgrade(processor);
            cleanUpUpgradeToken(pendingUpgradeToken, false);
            // Make sure socket/processor is removed from the list of current
            // connections
            release(processor);
            return SocketState.CLOSED;
        }


        private void cleanUpIfUpgrade(Processor processor) {
            if (processor != null && processor.isUpgrade()) {
                /*
                 * Only an upgrade processor means the upgrade has been completed and the handler initialised. If the
                 * processor is anything else (an HTTP processor that still holds the upgrade token) the upgrade was
                 * abandoned before the handler was initialised.
                 */
                cleanUpUpgradeToken(processor.getUpgradeToken(), processor instanceof UpgradeProcessorBase);
            }
        }


        /**
         * Clean up the handler for an upgrade.
         *
         * @param upgradeToken The upgrade token for the upgrade
         * @param initialised  Has the handler been (or at least started to be) initialised? {@link
         *                         HttpUpgradeHandler#destroy()} must not be called if it has not as handlers may rely
         *                         on state set during initialisation.
         */
        private void cleanUpUpgradeToken(UpgradeToken upgradeToken, boolean initialised) {
            if (upgradeToken == null) {
                return;
            }
            HttpUpgradeHandler httpUpgradeHandler = upgradeToken.httpUpgradeHandler();
            InstanceManager instanceManager = upgradeToken.instanceManager();
            ClassLoader oldCL = null;
            if (instanceManager != null) {
                oldCL = upgradeToken.contextBind().bind(null);
            }
            try {
                if (initialised) {
                    /*
                     * An exception here must not prevent the rest of the clean-up or the release of the processor
                     * which is what de-registers it (and its statistics).
                     */
                    try {
                        httpUpgradeHandler.destroy();
                    } catch (Throwable t) {
                        ExceptionUtils.handleThrowable(t);
                        getLog().error(sm.getString("abstractConnectionHandler.upgradeDestroyFail"), t);
                    }
                }
            } finally {
                if (instanceManager != null) {
                    try {
                        instanceManager.destroyInstance(httpUpgradeHandler);
                    } catch (Throwable t) {
                        ExceptionUtils.handleThrowable(t);
                        getLog().error(sm.getString("abstractConnectionHandler.error"), t);
                    }
                    upgradeToken.contextBind().unbind(oldCL);
                }
            }
        }


        /**
         * Performs a long poll on the socket.
         *
         * @param socket    The socket wrapper
         * @param processor The processor
         */
        protected void longPoll(SocketWrapperBase<?> socket, Processor processor) {
            if (!processor.isAsync()) {
                // This is currently only used with HTTP
                // Either:
                // - this is an upgraded connection
                // - the request line/headers have not been completely
                // read
                socket.registerReadInterest();
            }
        }


        /**
         * Expected to be used by the handler once the processor is no longer required. Care must be taken to ensure
         * that this method is only called once per processor, after the request processing has completed.
         *
         * @param processor Processor being released (that was associated with the socket)
         */
        private void release(Processor processor) {
            if (processor != null) {
                processor.recycle();
                if (processor.isUpgrade()) {
                    // While UpgradeProcessor instances should not normally be
                    // present in waitingProcessors there are various scenarios
                    // where this can happen. E.g.:
                    // - when AsyncIO is used
                    // - WebSocket I/O error on non-container thread
                    // Err on the side of caution and always try and remove any
                    // UpgradeProcessor instances from waitingProcessors
                    getProtocol().removeWaitingProcessor(processor);
                } else {
                    // After recycling, only instances of UpgradeProcessorBase
                    // will return true for isUpgrade().
                    // Instances of UpgradeProcessorBase should not be added to
                    // recycledProcessors since that pool is only for AJP or
                    // HTTP processors
                    recycledProcessors.push(processor);
                    if (getLog().isTraceEnabled()) {
                        getLog().trace("Pushed Processor [" + processor + "]");
                    }
                }
            }
        }


        /**
         * Releases the socket wrapper.
         *
         * @param socketWrapper The socket wrapper
         */
        @Override
        public void release(SocketWrapperBase<S> socketWrapper) {
            Processor processor = (Processor) socketWrapper.takeCurrentProcessor();
            cleanUpIfUpgrade(processor);
            release(processor);
        }


        /**
         * Registers a processor.
         *
         * @param processor The processor
         */
        protected void register(Processor processor) {
            if (getProtocol().getDomain() != null) {
                synchronized (this) {
                    try {
                        long count = registerCount.incrementAndGet();
                        RequestInfo rp = processor.getRequest().getRequestProcessor();
                        rp.setGlobalProcessor(global);
                        ObjectName rpName = new ObjectName(
                                getProtocol().getDomain() + ":type=RequestProcessor,worker=" + getProtocol().getName() +
                                        ",name=" + getProtocol().getProtocolName() + "Request" + count);
                        if (getLog().isTraceEnabled()) {
                            getLog().trace("Register [" + processor + "] as [" + rpName + "]");
                        }
                        Registry.getRegistry(null).registerComponent(rp, rpName, null);
                        rp.setRpName(rpName);
                    } catch (Exception e) {
                        getLog().warn(sm.getString("abstractProtocol.processorRegisterError"), e);
                    }
                }
            }
        }

        /**
         * Unregisters a processor.
         *
         * @param processor The processor
         */
        protected void unregister(Processor processor) {
            if (getProtocol().getDomain() != null) {
                synchronized (this) {
                    try {
                        Request r = processor.getRequest();
                        if (r == null) {
                            // Probably an UpgradeProcessor
                            return;
                        }
                        RequestInfo rp = r.getRequestProcessor();
                        rp.setGlobalProcessor(null);
                        ObjectName rpName = rp.getRpName();
                        if (getLog().isTraceEnabled()) {
                            getLog().trace("Unregister [" + rpName + "]");
                        }
                        Registry.getRegistry(null).unregisterComponent(rpName);
                        rp.setRpName(null);
                    } catch (Exception e) {
                        getLog().warn(sm.getString("abstractProtocol.processorUnregisterError"), e);
                    }
                }
            }
        }

        /**
         * Pauses all processors.
         */
        @Override
        public final void pause() {
            /*
             * Inform all the processors associated with current connections that the endpoint is being paused. Most
             * won't care. Those processing multiplexed streams may wish to take action. For example, HTTP/2 may wish to
             * stop accepting new streams.
             *
             * Note that even if the endpoint is resumed, there is (currently) no API to inform the Processors of this.
             */
            for (SocketWrapperBase<S> wrapper : proto.getEndpoint().getConnections()) {
                Processor processor = (Processor) wrapper.getCurrentProcessor();
                if (processor != null) {
                    processor.pause();
                }
            }
        }
    }

    /**
     * Pool of recycled processors.
     */
    protected static class RecycledProcessors extends SynchronizedStack<Processor> {

        /** The connection handler. */
        private final transient ConnectionHandler<?> handler;
        /** The current size of the pool. */
        protected final AtomicInteger size = new AtomicInteger(0);

        /**
         * Creates a new recycled processors pool.
         *
         * @param handler The connection handler
         */
        public RecycledProcessors(ConnectionHandler<?> handler) {
            this.handler = handler;
        }

        /**
         * Pushes a processor to the pool. A processor that is not reusable is
         * not added to the pool and is unregistered instead. This may happen,
         * for example, after an asynchronous timeout or error while an
         * application thread was blocked in a write. Reusing such a processor
         * could write stale data to another request.
         *
         * @param processor The processor
         *
         * @return <code>true</code> if the processor was pushed
         */
        @SuppressWarnings("sync-override") // Size may exceed cache size a bit
        @Override
        public boolean push(Processor processor) {
            if (!processor.isReusable()) {
                // Also make sure any waiting-processor registration is
                // removed before the processor is unregistered.
                handler.getProtocol().removeWaitingProcessor(processor);
                handler.unregister(processor);
                return false;
            }
            int cacheSize = handler.getProtocol().getProcessorCache();
            boolean offer = cacheSize == -1 || size.get() < cacheSize;
            // avoid over growing our cache or add after we have stopped
            boolean result = false;
            if (offer) {
                result = super.push(processor);
                if (result) {
                    size.incrementAndGet();
                }
            }
            if (!result) {
                handler.unregister(processor);
            }
            return result;
        }

        /**
         * Pops a processor from the pool.
         *
         * @return the processor or null if empty
         */
        @SuppressWarnings("sync-override") // OK if size is too big briefly
        @Override
        public Processor pop() {
            Processor result = super.pop();
            if (result != null) {
                size.decrementAndGet();
            }
            return result;
        }

        /**
         * Clears the recycled processors pool.
         */
        @Override
        public synchronized void clear() {
            Processor next = pop();
            while (next != null) {
                handler.unregister(next);
                next = pop();
            }
            super.clear();
            size.set(0);
        }
    }

}
