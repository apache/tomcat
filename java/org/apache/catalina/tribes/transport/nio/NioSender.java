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
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.util.Arrays;

import org.apache.catalina.tribes.RemoteProcessException;
import org.apache.catalina.tribes.io.XByteBuffer;
import org.apache.catalina.tribes.transport.AbstractSender;
import org.apache.catalina.tribes.util.StringManager;
import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;

/**
 * This class is NOT thread safe and should never be used with more than one thread at a time. This is a state machine,
 * handled by the process method. States are:
 * <ul>
 * <li>NOT_CONNECTED -&gt; connect() -&gt; CONNECTED</li>
 * <li>CONNECTED -&gt; setMessage() -&gt; READY TO WRITE</li>
 * <li>READY_TO_WRITE -&gt; write() -&gt; READY TO WRITE | READY TO READ</li>
 * <li>READY_TO_READ -&gt; read() -&gt; READY_TO_READ | TRANSFER_COMPLETE</li>
 * <li>TRANSFER_COMPLETE -&gt; CONNECTED</li>
 * </ul>
 * Thread-safety / synchronisation is managed by ParallelNioSender
 */
public class NioSender extends AbstractSender {

    private static final Log log = LogFactory.getLog(NioSender.class);
    /**
     * String manager for this class.
     */
    protected static final StringManager sm = StringManager.getManager(NioSender.class);


    /**
     * The NIO selector for multiplexing channels.
     */
    protected Selector selector;

    /**
     * The TCP socket channel.
     */
    protected SocketChannel socketChannel = null;

    /**
     * The UDP datagram channel.
     */
    protected DatagramChannel dataChannel = null;

    /*
     * STATE VARIABLES *
     */
    /**
     * Buffer for reading from the channel.
     */
    protected ByteBuffer readbuf = null;

    /**
     * Buffer for writing to the channel.
     */
    protected ByteBuffer writebuf = null;

    /**
     * Current message being processed.
     */
    protected volatile byte[] current = null;

    /**
     * Acknowledgment buffer.
     */
    protected final XByteBuffer ackbuf = new XByteBuffer(128, true);

    /**
     * Number of remaining bytes to send.
     */
    protected int remaining = 0;

    /**
     * Flag indicating send completion.
     */
    protected boolean complete;

    /**
     * Flag indicating connection in progress.
     */
    protected boolean connecting = false;

    /**
     * Default constructor.
     */
    public NioSender() {
        super();

    }

    /**
     * State machine to send data.
     *
     * @param key        The key to use
     * @param waitForAck Wait for an ack
     *
     * @return <code>true</code> if the processing was successful
     *
     * @throws IOException An IO error occurred
     */
    public boolean process(SelectionKey key, boolean waitForAck) throws IOException {
        int ops = key.readyOps();
        key.interestOps(key.interestOps() & ~ops);
        // in case disconnect has been called
        if ((!isConnected()) && (!connecting)) {
            throw new IOException(sm.getString("nioSender.sender.disconnected"));
        }
        if (!key.isValid()) {
            throw new IOException(sm.getString("nioSender.key.inValid"));
        }
        if (key.isConnectable()) {
            if (socketChannel.finishConnect()) {
                completeConnect();
                if (current != null) {
                    key.interestOps(key.interestOps() | SelectionKey.OP_WRITE);
                }
            } else {
                // wait for the connection to finish
                key.interestOps(key.interestOps() | SelectionKey.OP_CONNECT);
            }
            return false;
        } else if (key.isWritable()) {
            boolean writecomplete = write();
            if (writecomplete) {
                // we are completed, should we read an ack?
                if (waitForAck) {
                    // register to read the ack
                    key.interestOps(key.interestOps() | SelectionKey.OP_READ);
                } else {
                    // if not, we are ready, setMessage will reregister us for another write interest
                    // do a health check, we have no way of verify a disconnected
                    // socket since we don't register for OP_READ on waitForAck=false
                    read();// this causes overhead
                    setRequestCount(getRequestCount() + 1);
                    return true;
                }
            } else {
                // we are not complete, lets write some more
                key.interestOps(key.interestOps() | SelectionKey.OP_WRITE);
            }
        } else if (key.isReadable()) {
            boolean readcomplete = read();
            if (readcomplete) {
                setRequestCount(getRequestCount() + 1);
                return true;
            } else {
                key.interestOps(key.interestOps() | SelectionKey.OP_READ);
            } // end if
        } else {
            // unknown state, should never happen
            log.warn(sm.getString("nioSender.unknown.state", Integer.toString(ops)));
            throw new IOException(sm.getString("nioSender.unknown.state", Integer.toString(ops)));
        } // end if
        return false;
    }

    private void configureSocket() throws IOException {
        // The timeout is a long in milliseconds but SO_TIMEOUT is an int,
        // so cap it at the largest value the socket option can represent.
        // Casting directly would overflow to a negative value for timeouts
        // larger than Integer.MAX_VALUE, which the socket then rejects with
        // an IllegalArgumentException.
        int soTimeout = (int) Math.min(getTimeout(), Integer.MAX_VALUE);
        if (socketChannel != null) {
            socketChannel.configureBlocking(false);
            socketChannel.socket().setSendBufferSize(getTxBufSize());
            socketChannel.socket().setReceiveBufferSize(getRxBufSize());
            socketChannel.socket().setSoTimeout(soTimeout);
            socketChannel.socket().setTcpNoDelay(getTcpNoDelay());
            socketChannel.socket().setKeepAlive(getSoKeepAlive());
            socketChannel.socket().setReuseAddress(getSoReuseAddress());
            socketChannel.socket().setOOBInline(getOoBInline());
            socketChannel.socket().setSoLinger(getSoLingerOn(), getSoLingerTime());
            socketChannel.socket().setTrafficClass(getSoTrafficClass());
        } else if (dataChannel != null) {
            dataChannel.configureBlocking(false);
            dataChannel.socket().setSendBufferSize(getUdpTxBufSize());
            dataChannel.socket().setReceiveBufferSize(getUdpRxBufSize());
            dataChannel.socket().setSoTimeout(soTimeout);
            dataChannel.socket().setReuseAddress(getSoReuseAddress());
            dataChannel.socket().setTrafficClass(getSoTrafficClass());
        }
    }

    private void completeConnect() {
        // we connected, register ourselves for writing
        setConnected(true);
        connecting = false;
        setRequestCount(0);
        recordConnectTime();
    }


    /**
     * Reads acknowledgment data from the channel.
     *
     * @return {@code true} if the read phase is complete (acknowledgment received, or there was nothing to read),
     *             {@code false} if more data is still needed
     *
     * @throws IOException If an I/O error occurs
     */
    protected boolean read() throws IOException {
        // if there is no message here, we are done
        if (current == null) {
            return true;
        }
        int read = isUdpBased() ? dataChannel.read(readbuf) : socketChannel.read(readbuf);
        // end of stream
        if (read == -1) {
            throw new IOException(sm.getString("nioSender.unable.receive.ack"));
        } else if (read == 0) {
            return false;
        }
        readbuf.flip();
        ackbuf.append(readbuf, read);
        readbuf.clear();
        if (ackbuf.doesPackageExist()) {
            byte[] ackcmd = ackbuf.extractDataPackage(true).getBytes();
            boolean ack = Arrays.equals(ackcmd, org.apache.catalina.tribes.transport.Constants.ACK_DATA);
            boolean fack = Arrays.equals(ackcmd, org.apache.catalina.tribes.transport.Constants.FAIL_ACK_DATA);
            if (fack && getThrowOnFailedAck()) {
                throw new RemoteProcessException(sm.getString("nioSender.receive.failedAck"));
            }
            return ack || fack;
        } else {
            return false;
        }
    }


    /**
     * Writes the current message to the channel.
     *
     * @return {@code true} if the message was fully written
     *
     * @throws IOException If an I/O error occurs
     */
    protected boolean write() throws IOException {
        if ((!isConnected()) || (this.socketChannel == null && this.dataChannel == null)) {
            throw new IOException(sm.getString("nioSender.not.connected"));
        }
        if (current != null) {
            if (remaining > 0) {
                // we have written everything, or we are starting a new package
                // protect against buffer overwrite
                int byteswritten = isUdpBased() ? dataChannel.write(writebuf) : socketChannel.write(writebuf);
                remaining -= byteswritten;
                // if the entire message was written from the buffer
                // reset the position counter
                if (remaining < 0) {
                    remaining = 0;
                }
            }
            return (remaining == 0);
        }
        // no message to send, we can consider that complete
        return true;
    }

    @Override
    public void connect() throws IOException {
        if ((connecting || isConnected()) && (isUdpBased() ? dataChannel == null : socketChannel == null)) {
            // The kept-alive connection uses the other transport
            disconnect();
        }
        if (connecting || isConnected()) {
            return;
        }
        connecting = true;
        if (isConnected()) {
            throw new IOException(sm.getString("nioSender.already.connected"));
        }
        if (readbuf == null) {
            readbuf = getReadBuffer();
        } else {
            readbuf.clear();
        }
        if (writebuf == null) {
            writebuf = getWriteBuffer();
        } else {
            writebuf.clear();
        }

        if (isUdpBased()) {
            InetSocketAddress daddr = new InetSocketAddress(getAddress(), getUdpPort());
            if (dataChannel != null) {
                throw new IOException(sm.getString("nioSender.datagram.already.established"));
            }
            dataChannel = DatagramChannel.open();
            configureSocket();
            dataChannel.connect(daddr);
            completeConnect();
            dataChannel.register(getSelector(), SelectionKey.OP_WRITE, this);

        } else {
            InetSocketAddress addr = new InetSocketAddress(getAddress(), getPort());
            if (socketChannel != null) {
                throw new IOException(sm.getString("nioSender.socketChannel.already.established"));
            }
            socketChannel = SocketChannel.open();
            configureSocket();
            if (socketChannel.connect(addr)) {
                completeConnect();
                socketChannel.register(getSelector(), SelectionKey.OP_WRITE, this);
            } else {
                socketChannel.register(getSelector(), SelectionKey.OP_CONNECT, this);
            }
        }
    }


    @Override
    public void disconnect() {
        try {
            connecting = false;
            setConnected(false);
            if (socketChannel != null) {
                try {
                    try {
                        socketChannel.socket().close();
                    } catch (Exception e) {
                        // Ignore
                    }
                    // error free close, all the way
                    try {
                        socketChannel.close();
                    } catch (Exception e) {
                        // Ignore
                    }
                } finally {
                    socketChannel = null;
                }
            }
            if (dataChannel != null) {
                try {
                    try {
                        dataChannel.socket().close();
                    } catch (Exception e) {
                        // Ignore
                    }
                    // error free close, all the way
                    try {
                        dataChannel.close();
                    } catch (Exception e) {
                        // Ignore
                    }
                } finally {
                    dataChannel = null;
                }
            }
        } catch (Exception e) {
            log.error(sm.getString("nioSender.unable.disconnect", e.getMessage()));
            if (log.isDebugEnabled()) {
                log.debug(sm.getString("nioSender.unable.disconnect", e.getMessage()), e);
            }
        }
    }

    /**
     * Resets the sender state for reuse.
     */
    public void reset() {
        if (isConnected() && readbuf == null) {
            readbuf = getReadBuffer();
        }
        if (readbuf != null) {
            readbuf.clear();
        }
        if (writebuf != null) {
            writebuf.clear();
        }
        current = null;
        ackbuf.clear();
        remaining = 0;
        complete = false;
        setAttempt(0);
        setUdpBased(false);
    }

    private ByteBuffer getReadBuffer() {
        return getBuffer(getRxBufSize());
    }

    private ByteBuffer getWriteBuffer() {
        return getBuffer(getTxBufSize());
    }

    private ByteBuffer getBuffer(int size) {
        return getDirectBuffer() ? ByteBuffer.allocateDirect(size) : ByteBuffer.allocate(size);
    }

    /**
     * Send message.
     *
     * @param data ChannelMessage
     *
     * @throws IOException if an error occurs
     */
    public void setMessage(byte[] data) throws IOException {
        setMessage(data, 0, data.length);
    }

    /**
     * Sets the message to be sent.
     *
     * @param data The message data
     * @param offset The offset in the data array
     * @param length The length of the data to send
     *
     * @throws IOException If an I/O error occurs
     */
    public void setMessage(byte[] data, int offset, int length) throws IOException {
        if (data != null) {
            if (offset == 0 && length == data.length) {
                current = data;
            } else {
                current = Arrays.copyOfRange(data, offset, offset + length);
            }
            remaining = length;
            ackbuf.clear();
            if (writebuf != null) {
                writebuf.clear();
            } else {
                writebuf = getBuffer(length);
            }
            if (writebuf.capacity() < length) {
                writebuf = getBuffer(length);
            }
            writebuf.put(data, offset, length);
            writebuf.flip();
            if (isConnected()) {
                if (isUdpBased()) {
                    dataChannel.register(getSelector(), SelectionKey.OP_WRITE, this);
                } else {
                    socketChannel.register(getSelector(), SelectionKey.OP_WRITE, this);
                }
            }
        }
    }

    /**
     * Returns the current message being sent.
     *
     * @return the current message byte array
     */
    public byte[] getMessage() {
        return current;
    }


    /**
     * Checks if the send operation is complete.
     *
     * @return {@code true} if the send is complete
     */
    public boolean isComplete() {
        return complete;
    }

    /**
     * Returns the NIO selector.
     *
     * @return the selector
     */
    public Selector getSelector() {
        return selector;
    }

    /**
     * Sets the NIO selector.
     *
     * @param selector the selector
     */
    public void setSelector(Selector selector) {
        this.selector = selector;
    }


    /**
     * Sets the completion flag.
     *
     * @param complete the completion status
     */
    public void setComplete(boolean complete) {
        this.complete = complete;
    }
}
