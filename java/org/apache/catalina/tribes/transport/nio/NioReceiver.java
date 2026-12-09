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
package org.apache.catalina.tribes.transport.nio;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.channels.CancelledKeyException;
import java.nio.channels.ClosedSelectorException;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SelectableChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.Deque;
import java.util.Iterator;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.ssl.SSLException;

import org.apache.catalina.tribes.ChannelMessage;
import org.apache.catalina.tribes.group.GroupChannel;
import org.apache.catalina.tribes.io.ChannelData;
import org.apache.catalina.tribes.io.ObjectReader;
import org.apache.catalina.tribes.transport.AbstractRxTask;
import org.apache.catalina.tribes.transport.Constants;
import org.apache.catalina.tribes.transport.ReceiverBase;
import org.apache.catalina.tribes.transport.RxTaskPool;
import org.apache.catalina.tribes.transport.TribesSslContext;
import org.apache.catalina.tribes.util.ExceptionUtils;
import org.apache.catalina.tribes.util.StringManager;
import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;

/**
 * NIO-based receiver for cluster communication.
 */
public class NioReceiver extends ReceiverBase implements Runnable, NioReceiverMBean {

    private static final Log log = LogFactory.getLog(NioReceiver.class);

    /**
     * The string manager for this package.
     */
    protected static final StringManager sm = StringManager.getManager(NioReceiver.class);

    // Number of listener threads in run(). A counter rather than a flag so that a stale thread of an earlier start
    // that exits late cannot hide a live listener of a later start.
    private final AtomicInteger runningListeners = new AtomicInteger();

    private final Object channelLock = new Object();
    private final AtomicReference<Selector> selector = new AtomicReference<>();
    private ServerSocketChannel serverChannel = null;
    private volatile ServerSocketChannel secureServerChannel = null;
    private DatagramChannel datagramChannel = null;
    private final Set<SocketChannel> secureSockets = ConcurrentHashMap.newKeySet();
    private volatile Semaphore secureConnectionSlots;

    /**
     * Queue of events to be processed by the selector thread.
     */
    protected final Deque<Runnable> events = new ConcurrentLinkedDeque<>();

    /**
     * Default constructor.
     */
    public NioReceiver() {
    }

    private void startSecureListener() throws IOException {
        if (getSecurePort() < 0) {
            return;
        }
        if (!(getChannel() instanceof GroupChannel)) {
            return;
        }
        if (((GroupChannel) getChannel()).getSslContext() == null) {
            if (((GroupChannel) getChannel()).getSecure()) {
                throw new IOException(sm.getString("nioReceiver.tlsUnavailable"));
            }
            // TLS is not available so nothing is bound to the secure port
            return;
        }
        secureServerChannel = ServerSocketChannel.open();
        bind(secureServerChannel.socket(), getSecurePort(), getAutoBind(), true);
        secureConnectionSlots = new Semaphore(Math.max(1, getMaxTasks()));
        Thread thread =
                new Thread(() -> runSecureListener(((GroupChannel) getChannel()).getSslContext()), "NioReceiver-TLS");
        thread.setDaemon(true);
        thread.start();
    }

    private void runSecureListener(TribesSslContext sslContext) {
        ServerSocketChannel server = secureServerChannel;
        while (server != null && server.isOpen()) {
            try {
                SocketChannel socket = server.accept();
                try {
                    socket.configureBlocking(true);
                    socket.socket().setSoTimeout(getTimeout());
                } catch (Throwable t) {
                    ExceptionUtils.handleThrowable(t);
                    try {
                        socket.close();
                    } catch (IOException ioe) {
                        t.addSuppressed(ioe);
                    }
                    throw t;
                }
                Semaphore connectionSlots = secureConnectionSlots;
                if (connectionSlots == null || !connectionSlots.tryAcquire()) {
                    socket.close();
                    continue;
                }
                secureSockets.add(socket);
                try {
                    getExecutor().execute(() -> {
                        try {
                            processSecureConnection(socket, sslContext);
                        } finally {
                            secureSockets.remove(socket);
                            connectionSlots.release();
                        }
                    });
                } catch (RuntimeException re) {
                    secureSockets.remove(socket);
                    connectionSlots.release();
                    socket.close();
                    log.warn(sm.getString("nioReceiver.requestError"), re);
                }
            } catch (IOException ioe) {
                if (isListening()) {
                    log.warn(sm.getString("nioReceiver.requestError"), ioe);
                }
            }
        }
    }

    private void processSecureConnection(SocketChannel socketChannel, TribesSslContext sslContext) {
        try (Socket socket = socketChannel.socket()) {
            try (TlsChannel channel = new TlsChannel(socket, sslContext.createServerEngine())) {
                ObjectReader reader = new ObjectReader(getRxBufSize());
                ByteBuffer buffer = ByteBuffer.allocate(getRxBufSize());
                while (channel.isOpen()) {
                    int read = channel.read(buffer);
                    if (read < 0) {
                        return;
                    }
                    buffer.flip();
                    reader.append(buffer, read, false);
                    buffer.clear();
                    for (ChannelMessage message : reader.execute()) {
                        if (ChannelData.sendAckAsync(message.getOptions())) {
                            channel.write(ByteBuffer.wrap(Constants.ACK_COMMAND));
                        }
                        try {
                            messageDataReceived(message);
                            if (ChannelData.sendAckSync(message.getOptions())) {
                                channel.write(ByteBuffer.wrap(Constants.ACK_COMMAND));
                            }
                        } catch (RuntimeException re) {
                            if (ChannelData.sendAckSync(message.getOptions())) {
                                channel.write(ByteBuffer.wrap(Constants.FAIL_ACK_COMMAND));
                            }
                        }
                    }
                }
            }
        } catch (RuntimeException | SSLException e) {
            log.warn(sm.getString("nioReceiver.requestError"), e);
        } catch (IOException ioe) {
            if (log.isDebugEnabled()) {
                log.debug(sm.getString("nioReceiver.requestError"), ioe);
            }
        }
    }

    @Override
    public void stop() {
        RxTaskPool taskPool = getTaskPool();
        if (taskPool != null) {
            // Wake the listener if it is waiting for a receive task before waiting for it to stop
            taskPool.stop();
        }
        this.stopListening();
        synchronized (channelLock) {
            // Startup may fail before the channels are registered with the selector or the listener thread is started.
            if (serverChannel != null) {
                try {
                    serverChannel.close();
                } catch (IOException ioe) {
                    log.debug(sm.getString("nioReceiver.closeError"), ioe);
                }
                serverChannel = null;
            }
            if (datagramChannel != null) {
                try {
                    datagramChannel.close();
                } catch (IOException ioe) {
                    log.debug(sm.getString("nioReceiver.closeError"), ioe);
                }
                datagramChannel = null;
            }
        }
        if (secureServerChannel != null) {
            try {
                secureServerChannel.close();
            } catch (IOException ioe) {
                log.debug(sm.getString("nioReceiver.closeError"), ioe);
            }
            secureServerChannel = null;
        }
        for (SocketChannel socket : secureSockets) {
            try {
                socket.close();
            } catch (IOException ioe) {
                log.debug(sm.getString("nioReceiver.closeError"), ioe);
            }
        }
        secureSockets.clear();
        secureConnectionSlots = null;
        super.stop();
        if (getChannel() instanceof GroupChannel && ((GroupChannel) getChannel()).getSecure()) {
            try {
                // Should stop a lot faster than this as all the sockets have been closed.
                if (!getExecutor().awaitTermination(60, TimeUnit.SECONDS)) {
                    log.warn(sm.getString("nioReceiver.stop.executor.timeout"));
                }
            } catch (InterruptedException e) {
                log.warn(sm.getString("nioReceiver.stop.executor.interrupted"));
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public void start() throws IOException {
        try {
            super.start();
            setPool(new RxTaskPool(getMaxThreads(), getMinThreads(), this));
            resolveBind();
            getBind();
            boolean tlsOnly = getChannel() instanceof GroupChannel && ((GroupChannel) getChannel()).getSecure();
            if (!tlsOnly) {
                bind();
            }
            startSecureListener();
            if (tlsOnly) {
                // Non-secure port is disabled so nothing is bound to it
                setListen(true);
                return;
            }
            String channelName = "";
            if (getChannel().getName() != null) {
                channelName = "[" + getChannel().getName() + "]";
            }
            Thread t = new Thread(this, "NioReceiver" + channelName);
            t.setDaemon(true);
            t.start();
        } catch (Exception e) {
            try {
                stop();
            } catch (Exception cleanupException) {
                e.addSuppressed(cleanupException);
            }
            log.fatal(sm.getString("nioReceiver.start.fail"), e);
            if (e instanceof IOException) {
                throw (IOException) e;
            } else {
                throw new IOException(e.getMessage(), e);
            }
        }
    }

    @Override
    public AbstractRxTask createRxTask() {
        NioReplicationTask thread = new NioReplicationTask(this, this);
        thread.setUseBufferPool(this.getUseBufferPool());
        thread.setRxBufSize(getRxBufSize());
        thread.setOptions(getWorkerThreadOptions());
        return thread;
    }


    /**
     * Binds the server socket and datagram channels to their respective ports.
     *
     * @throws IOException If binding fails
     */
    protected void bind() throws IOException {
        synchronized (channelLock) {
            try {
                // allocate an unbound server socket channel
                serverChannel = ServerSocketChannel.open();
                // Get the associated ServerSocket to bind it with
                ServerSocket serverSocket = serverChannel.socket();
                // create a new Selector for use below
                this.selector.set(Selector.open());
                // set the port the server channel will listen to
                // serverSocket.bind(new InetSocketAddress(getBind(), getTcpListenPort()));
                bind(serverSocket, getPort(), getAutoBind(), false);
                // set non-blocking mode for the listening socket
                serverChannel.configureBlocking(false);
                // register the ServerSocketChannel with the Selector
                serverChannel.register(this.selector.get(), SelectionKey.OP_ACCEPT);

                // set up the datagram channel
                if (this.getUdpPort() >= 0) {
                    datagramChannel = DatagramChannel.open();
                    configureDatagramChannel();
                    // bind to the address to avoid security checks
                    bindUdp(datagramChannel.socket(), getUdpPort(), getAutoBind());
                }
            } catch (IOException | RuntimeException e) {
                // The caller of start() only sees the exception, so release
                // everything that was opened up to the failure point. Without
                // this, every failed start leaks the server channel descriptor,
                // the selector and, when the UDP bind is what failed, a bound
                // datagram channel that nothing will ever listen on.
                if (datagramChannel != null) {
                    try {
                        datagramChannel.close();
                    } catch (IOException ioe) {
                        e.addSuppressed(ioe);
                    }
                    datagramChannel = null;
                }
                if (serverChannel != null) {
                    try {
                        serverChannel.close();
                    } catch (IOException ioe) {
                        e.addSuppressed(ioe);
                    }
                    serverChannel = null;
                }
                try {
                    closeSelector();
                } catch (IOException ioe) {
                    e.addSuppressed(ioe);
                }
                throw e;
            }
        }
    }

    private void configureDatagramChannel() throws IOException {
        datagramChannel.configureBlocking(false);
        datagramChannel.socket().setSendBufferSize(getUdpTxBufSize());
        datagramChannel.socket().setReceiveBufferSize(getUdpRxBufSize());
        datagramChannel.socket().setReuseAddress(getSoReuseAddress());
        datagramChannel.socket().setSoTimeout(getTimeout());
        datagramChannel.socket().setTrafficClass(getSoTrafficClass());
    }

    /**
     * Adds a runnable event to the selector's event queue.
     *
     * @param event The event to add
     */
    public void addEvent(Runnable event) {
        Selector selector = this.selector.get();
        if (selector != null) {
            events.add(event);
            if (log.isTraceEnabled()) {
                log.trace("Adding event to selector:" + event);
            }
            if (isListening()) {
                try {
                    selector.wakeup();
                } catch (ClosedSelectorException ignore) {
                    // Selector already closed during shutdown
                }
            }
        }
    }

    /**
     * Processes all pending events in the event queue.
     */
    public void events() {
        if (events.isEmpty()) {
            return;
        }
        Runnable r;
        while ((r = events.pollFirst()) != null) {
            try {
                if (log.isTraceEnabled()) {
                    log.trace("Processing event in selector:" + r);
                }
                r.run();
            } catch (Exception e) {
                log.error(sm.getString("nioReceiver.eventsError"), e);
            }
        }
    }

    /**
     * Handles a cancelled selection key by closing associated channels and cleaning up resources.
     *
     * @param key The cancelled selection key
     */
    public static void cancelledKey(SelectionKey key) {
        ObjectReader reader = (ObjectReader) key.attachment();
        if (reader != null) {
            reader.setCancelled(true);
            reader.finish();
        }
        key.cancel();
        key.attach(null);
        if (key.channel() instanceof SocketChannel) {
            try {
                ((SocketChannel) key.channel()).socket().close();
            } catch (IOException ioe) {
                if (log.isDebugEnabled()) {
                    log.debug(sm.getString("nioReceiver.closeError"), ioe);
                }
            }
        }
        if (key.channel() instanceof DatagramChannel) {
            try {
                ((DatagramChannel) key.channel()).socket().close();
            } catch (Exception e) {
                if (log.isDebugEnabled()) {
                    log.debug(sm.getString("nioReceiver.closeError"), e);
                }
            }
        }
        try {
            key.channel().close();
        } catch (IOException ioe) {
            if (log.isDebugEnabled()) {
                log.debug(sm.getString("nioReceiver.closeError"), ioe);
            }
        }

    }

    /**
     * Timestamp of the last socket timeout check, measured with {@link System#nanoTime()}.
     */
    protected long lastCheck = System.nanoTime();

    /**
     * Checks for socket timeouts and handles expired connections.
     */
    protected void socketTimeouts() {
        long now = System.nanoTime();
        if (TimeUnit.NANOSECONDS.toMillis(now - lastCheck) < getSelectorTimeout()) {
            return;
        }
        // timeout
        Selector tmpsel = this.selector.get();
        Set<SelectionKey> keys = (isListening() && tmpsel != null) ? tmpsel.keys() : null;
        if (keys == null) {
            return;
        }
        for (SelectionKey key : keys) {
            try {
                // if (key.interestOps() == SelectionKey.OP_READ) {
                // //only timeout sockets that we are waiting for a read from
                // ObjectReader ka = (ObjectReader) key.attachment();
                // long delta = now - ka.getLastAccess();
                // if (delta > (long) getTimeout()) {
                // cancelledKey(key);
                // }
                // }
                // else
                if (key.interestOps() == 0) {
                    // check for keys that didn't make it in.
                    ObjectReader ka = (ObjectReader) key.attachment();
                    if (ka != null) {
                        long delta = now - ka.getLastAccess();
                        if (delta > TimeUnit.MILLISECONDS.toNanos(getTimeout()) && (!ka.isAccessed())) {
                            if (log.isWarnEnabled()) {
                                log.warn(sm.getString("nioReceiver.threadsExhausted", Integer.valueOf(getTimeout()),
                                        Boolean.valueOf(ka.isCancelled()), key,
                                        new java.sql.Timestamp(System.currentTimeMillis() -
                                                TimeUnit.NANOSECONDS.toMillis(now - ka.getLastAccess()))));
                            }
                            ka.setLastAccess(now);
                            // key.interestOps(SelectionKey.OP_READ);
                        } // end if
                    } else {
                        cancelledKey(key);
                    } // end if
                } // end if
            } catch (CancelledKeyException ckx) {
                cancelledKey(key);
            }
        }
        lastCheck = System.nanoTime();
    }


    /**
     * Get data from channel and store in byte array send it to cluster
     *
     * @throws IOException IO error
     */
    protected void listen() throws Exception {
        if (isListening()) {
            log.warn(sm.getString("nioReceiver.alreadyStarted"));
            // The flag belongs to the listener that is running, do not clear
            // it here
            return;
        }

        Selector selector;
        ServerSocketChannel serverChannel;
        DatagramChannel datagramChannel;
        synchronized (channelLock) {
            // Capture one receiver generation so a delayed listener cannot clean up resources created by a later start.
            selector = this.selector.get();
            serverChannel = this.serverChannel;
            datagramChannel = this.datagramChannel;
        }

        // Set the flag only if this thread gets to select. A receiver that
        // was stopped before this thread got here must not end up marked as
        // listening, so that a later start is not blocked by the "already
        // started" guard above.
        boolean ownsListenFlag = selector != null;
        if (ownsListenFlag) {
            setListen(true);
        }

        Exception exception = null;
        Error error = null;
        try {
            if (ownsListenFlag && datagramChannel != null) {
                ObjectReader oreader = new ObjectReader(MAX_UDP_SIZE); // max size for a datagram packet
                registerChannel(selector, datagramChannel, SelectionKey.OP_READ, oreader);
            }

            // Test the field, not only the local reference, so that a stop
            // which closes and nulls the selector while this thread is in the
            // select also ends this loop even if the thread had re-set the
            // listening flag in the meantime
            while (ownsListenFlag && isListening() && this.selector.get() == selector) {
                // this may block for a long time, upon return the
                // selected set contains keys of the ready channels
                try {
                    events();
                    socketTimeouts();
                    @SuppressWarnings("null") // Suppress IDE false positive for selector
                    int n = selector.select(getSelectorTimeout());
                    if (n == 0) {
                        // there is a good chance that we got here
                        // because the TcpReplicationThread called
                        // selector wakeup().
                        // if that happens, we must ensure that that
                        // thread has enough time to call interestOps
                        // synchronized (interestOpsMutex) {
                        // if we got the lock, means there are no
                        // keys trying to register for the
                        // interestOps method
                        // }
                        continue; // nothing to do
                    }
                    // get an iterator over the set of selected keys
                    Iterator<SelectionKey> it = selector.selectedKeys().iterator();
                    // look at each key in the selected set
                    while (it.hasNext()) {
                        SelectionKey key = it.next();
                        // Is a new connection coming in?
                        if (key.isAcceptable()) {
                            ServerSocketChannel server = (ServerSocketChannel) key.channel();
                            SocketChannel channel = server.accept();
                            try {
                                channel.socket().setReceiveBufferSize(getRxBufSize());
                                channel.socket().setSendBufferSize(getTxBufSize());
                                channel.socket().setTcpNoDelay(getTcpNoDelay());
                                channel.socket().setKeepAlive(getSoKeepAlive());
                                channel.socket().setOOBInline(getOoBInline());
                                channel.socket().setReuseAddress(getSoReuseAddress());
                                channel.socket().setSoLinger(getSoLingerOn(), getSoLingerTime());
                                channel.socket().setSoTimeout(getTimeout());
                                Object attach = new ObjectReader(channel);
                                registerChannel(selector, channel, SelectionKey.OP_READ, attach);
                            } catch (Throwable t) {
                                ExceptionUtils.handleThrowable(t);
                                try {
                                    channel.close();
                                } catch (IOException ioe) {
                                    t.addSuppressed(ioe);
                                }
                                throw t;
                            }
                        }
                        // is there data to read on this channel?
                        if (key.isReadable()) {
                            readDataFromSocket(key);
                        } else {
                            key.interestOps(key.interestOps() & (~SelectionKey.OP_WRITE));
                        }

                        // remove key from selected set, it's been handled
                        it.remove();
                    }
                } catch (ClosedSelectorException cse) {
                    // ignore is normal at shutdown or stop listen socket
                } catch (CancelledKeyException nx) {
                    log.warn(sm.getString("nioReceiver.clientDisconnect"));
                } catch (Throwable t) {
                    ExceptionUtils.handleThrowable(t);
                    log.error(sm.getString("nioReceiver.requestError"), t);
                }

            }
        } catch (Exception e) {
            exception = e;
            throw e;
        } catch (Error e) {
            error = e;
            throw e;
        } finally {
            if (ownsListenFlag) {
                synchronized (channelLock) {
                    Selector currentSelector = this.selector.get();
                    if (currentSelector == selector || currentSelector == null) {
                        // Do not clear the flag of a listener for a newer selector generation.
                        setListen(false);
                    }
                }
            }
            try {
                closeListenerResources(selector, serverChannel, datagramChannel);
            } catch (IOException ioe) {
                if (exception != null) {
                    exception.addSuppressed(ioe);
                } else if (error != null) {
                    error.addSuppressed(ioe);
                } else {
                    throw ioe;
                }
            }
        }
    }

    void closeListenerResources(Selector selector, ServerSocketChannel serverChannel, DatagramChannel datagramChannel)
            throws IOException {
        synchronized (channelLock) {
            IOException failure = null;
            if (serverChannel != null) {
                try {
                    serverChannel.close();
                } catch (IOException ioe) {
                    failure = ioe;
                }
                if (this.serverChannel == serverChannel) {
                    this.serverChannel = null;
                }
            }
            if (datagramChannel != null) {
                try {
                    datagramChannel.close();
                } catch (Exception e) {
                    if (log.isDebugEnabled()) {
                        log.debug(sm.getString("nioReceiver.closeError"), e);
                    }
                }
                if (this.datagramChannel == datagramChannel) {
                    this.datagramChannel = null;
                }
            }
            try {
                closeSelector(selector);
            } catch (IOException ioe) {
                if (failure == null) {
                    failure = ioe;
                } else {
                    failure.addSuppressed(ioe);
                }
            }
            if (failure != null) {
                throw failure;
            }
        }
    }


    /**
     * Close Selector.
     *
     * @see org.apache.catalina.tribes.transport.ReceiverBase#stop()
     */
    protected void stopListening() {
        setListen(false);
        Selector selector = this.selector.get();
        if (selector != null) {
            try {
                // Unlock the thread if it is blocked waiting for input
                selector.wakeup();
                // Wait for the receiver thread to finish
                int count = 0;
                while (runningListeners.get() > 0 && count < 50) {
                    Thread.sleep(100);
                    count++;
                }
                if (runningListeners.get() > 0) {
                    log.warn(sm.getString("nioReceiver.stop.threadRunning"));
                }
                closeSelector(selector);
            } catch (Exception e) {
                log.error(sm.getString("nioReceiver.stop.fail"), e);
            } finally {
                this.selector.compareAndSet(selector, null);
            }
        }
    }

    private void closeSelector() throws IOException {
        Selector selector = this.selector.getAndSet(null);
        closeSelector(selector, false);
    }

    private void closeSelector(Selector selector) throws IOException {
        closeSelector(selector, true);
    }

    private void closeSelector(Selector selector, boolean claim) throws IOException {
        if (selector == null) {
            return;
        }
        if (claim && !this.selector.compareAndSet(selector, null)) {
            return;
        }
        try {
            // look at each key in the selected set
            for (SelectionKey key : selector.keys()) {
                key.channel().close();
                key.attach(null);
                key.cancel();
            }
        } catch (IOException ioe) {
            if (log.isWarnEnabled()) {
                log.warn(sm.getString("nioReceiver.cleanup.fail"), ioe);
            }
        } catch (ClosedSelectorException ignore) {
            // Ignore
        }
        try {
            selector.selectNow();
        } catch (Throwable t) {
            ExceptionUtils.handleThrowable(t);
            // Ignore everything else
        }
        selector.close();
    }

    // ----------------------------------------------------------

    /**
     * Register the given channel with the given selector for the given operations of interest
     *
     * @param selector The selector to use
     * @param channel  The channel
     * @param ops      The operations to register
     * @param attach   Attachment object
     *
     * @throws Exception IO error with channel
     */
    protected void registerChannel(Selector selector, SelectableChannel channel, int ops, Object attach)
            throws Exception {
        if (channel == null) {
            return; // could happen
        }
        // set the new channel non-blocking
        channel.configureBlocking(false);
        // register it with the selector
        channel.register(selector, ops, attach);
    }

    /**
     * Start thread and listen
     */
    @Override
    public void run() {
        runningListeners.incrementAndGet();
        try {
            listen();
        } catch (Exception e) {
            log.error(sm.getString("nioReceiver.run.fail"), e);
        } finally {
            runningListeners.decrementAndGet();
        }
    }

    // ----------------------------------------------------------

    /**
     * Sample data handler method for a channel with data ready to read.
     *
     * @param key A SelectionKey object associated with a channel determined by the selector to be ready for reading. If
     *                the channel returns an EOF condition, it is closed here, which automatically invalidates the
     *                associated key. The selector will then de-register the channel on the next select call.
     *
     * @throws Exception IO error with channel
     */
    protected void readDataFromSocket(SelectionKey key) throws Exception {
        NioReplicationTask task = (NioReplicationTask) getTaskPool().getRxTask();
        if (task == null) {
            // No threads/tasks available, do nothing, the selection
            // loop will keep calling this method. getRxTask() blocks until a task
            // is released, so it only returns null after the pool has been stopped
            // or the calling thread has been interrupted.
            if (log.isDebugEnabled()) {
                log.debug(sm.getString("nioReceiver.noThread"));
            }
        } else {
            // invoking this wakes up the worker thread then returns
            // add task to thread pool
            try {
                task.serviceChannel(key);
                getExecutor().execute(task);
            } catch (RuntimeException | Error e) {
                // The task will never run so cancel its key and hand it back, otherwise the connection and task are
                // lost
                try {
                    task.cancel();
                } catch (RuntimeException | Error cleanup) {
                    e.addSuppressed(cleanup);
                }
                throw e;
            }
        }
    }


}
