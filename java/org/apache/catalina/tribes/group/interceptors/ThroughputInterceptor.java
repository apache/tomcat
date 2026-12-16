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
package org.apache.catalina.tribes.group.interceptors;

import java.text.DecimalFormat;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.catalina.tribes.ChannelException;
import org.apache.catalina.tribes.ChannelMessage;
import org.apache.catalina.tribes.Member;
import org.apache.catalina.tribes.group.ChannelInterceptorBase;
import org.apache.catalina.tribes.group.InterceptorPayload;
import org.apache.catalina.tribes.io.ChannelData;
import org.apache.catalina.tribes.io.XByteBuffer;
import org.apache.catalina.tribes.util.StringManager;
import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;

/**
 * Interceptor that measures and reports message throughput statistics.
 */
public class ThroughputInterceptor extends ChannelInterceptorBase implements ThroughputInterceptorMBean {

    /**
     * Constructs a new ThroughputInterceptor.
     */
    public ThroughputInterceptor() {
    }

    private static final Log log = LogFactory.getLog(ThroughputInterceptor.class);

    /**
     * The string manager for this package.
     */
    protected static final StringManager sm = StringManager.getManager(ThroughputInterceptor.class);

    // Statistics are best effort: the increments below may lose updates when several
    // threads update them at once. Volatile is used to keep individual reads and writes
    // atomic and visible without adding any locking to the message path, which is
    // shared by every interceptor in the channel.
    volatile double mbTx = 0;
    volatile double mbAppTx = 0;
    volatile double mbRx = 0;
    volatile double timeTx = 0;
    volatile double lastCnt = 0;
    final AtomicLong msgTxCnt = new AtomicLong(1);
    final AtomicLong msgRxCnt = new AtomicLong(0);
    final AtomicLong msgTxErr = new AtomicLong(0);
    int interval = 10000;
    final AtomicInteger access = new AtomicInteger(0);
    /**
     * The start of the transmit window. {@code null} means that no message has been sent yet.
     */
    private volatile StartTime txStart = null;
    /**
     * The start of the receive window, which is set once. {@code null} means that no message has been received yet.
     */
    private final AtomicReference<StartTime> rxStart = new AtomicReference<>();


    /*
     * The start of a window. The monotonic time is used to measure elapsed time. The wall clock time is captured with
     * it so that a system clock change does not move the reported start time. Both are held by a single immutable
     * object so that they are always published together.
     */
    private static final class StartTime {
        private final long nanos = System.nanoTime();
        private final long wallTimeMillis = System.currentTimeMillis();
    }


    @Override
    public void sendMessage(Member[] destination, ChannelMessage msg, InterceptorPayload payload)
            throws ChannelException {
        if (access.addAndGet(1) == 1) {
            txStart = new StartTime();
        }
        boolean completed = false;
        try {
            long bytes = XByteBuffer.getDataPackageLength(((ChannelData) msg).getDataPackageLength());
            super.sendMessage(destination, msg, payload);
            mbTx += (bytes * destination.length) / (1024d * 1024d);
            mbAppTx += bytes / (1024d * 1024d);
            completed = true;
        } catch (ChannelException x) {
            msgTxErr.addAndGet(1);
            throw x;
        } finally {
            // Release the in-flight slot exactly once for every exit path.
            if (access.addAndGet(-1) == 0 && completed) {
                long stop = System.nanoTime();
                StartTime start = txStart;
                if (start != null) {
                    timeTx += (stop - start.nanos) / 1_000_000_000d;
                }
                if ((msgTxCnt.get() / (double) interval) >= lastCnt) {
                    lastCnt++;
                    report(timeTx);
                }
            }
        }
        msgTxCnt.addAndGet(1);
    }

    @Override
    public void messageReceived(ChannelMessage msg) {
        if (rxStart.get() == null) {
            // Only the first message received sets the start of the receive window
            rxStart.compareAndSet(null, new StartTime());
        }
        long bytes = XByteBuffer.getDataPackageLength(((ChannelData) msg).getDataPackageLength());
        mbRx += bytes / (1024d * 1024d);
        msgRxCnt.addAndGet(1);
        if (msgRxCnt.get() % interval == 0) {
            report(timeTx);
        }
        super.messageReceived(msg);

    }

    @Override
    public void report(double timeTx) {
        if (log.isInfoEnabled()) {
            // Local formatter: DecimalFormat is not thread safe and this method can be
            // entered concurrently by send and receive threads.
            DecimalFormat df = new DecimalFormat("#0.00");
            double txRate = timeTx > 0 ? mbTx / timeTx : 0;
            double appTxRate = timeTx > 0 ? mbAppTx / timeTx : 0;
            StartTime start = rxStart.get();
            double rxElapsed = start == null ? 0 : (System.nanoTime() - start.nanos) / 1_000_000_000d;
            double rxRate = rxElapsed > 0 ? mbRx / rxElapsed : 0;
            log.info(sm.getString("throughputInterceptor.report", msgTxCnt, df.format(mbTx), df.format(mbAppTx),
                    df.format(timeTx), df.format(txRate), df.format(appTxRate), msgTxErr, msgRxCnt,
                    df.format(rxRate), df.format(mbRx)));
        }
    }

    @Override
    public void setInterval(int interval) {
        this.interval = interval;
    }

    @Override
    public int getInterval() {
        return interval;
    }

    @Override
    public double getLastCnt() {
        return lastCnt;
    }

    @Override
    public double getMbAppTx() {
        return mbAppTx;
    }

    @Override
    public double getMbRx() {
        return mbRx;
    }

    @Override
    public double getMbTx() {
        return mbTx;
    }

    @Override
    public AtomicLong getMsgRxCnt() {
        return msgRxCnt;
    }

    @Override
    public AtomicLong getMsgTxCnt() {
        return msgTxCnt;
    }

    @Override
    public AtomicLong getMsgTxErr() {
        return msgTxErr;
    }

    @Override
    public long getRxStart() {
        StartTime start = rxStart.get();
        return start == null ? 0 : start.wallTimeMillis;
    }

    @Override
    public double getTimeTx() {
        return timeTx;
    }

    @Override
    public long getTxStart() {
        StartTime start = txStart;
        return start == null ? 0 : start.wallTimeMillis;
    }

}
