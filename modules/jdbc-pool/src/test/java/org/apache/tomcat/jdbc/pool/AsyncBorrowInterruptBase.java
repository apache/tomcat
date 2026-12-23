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
package org.apache.tomcat.jdbc.pool;

import java.lang.reflect.Field;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import org.apache.tomcat.jdbc.JdbcPoolBaseTest;
import org.apache.tomcat.jdbc.pool.AsyncBorrowCancelRaceBase.ParkingValidator;

/**
 * Expected behaviour of a timed asynchronous borrow whose calling thread is
 * interrupted while the connection it produced is being set up.
 */
abstract class AsyncBorrowInterruptBase extends JdbcPoolBaseTest {

    @Test
    void interruptingTheWaitDeregistersTheAsyncWaiter() throws Exception {
        DataSource ds = newDataSource();
        ds.getPoolProperties().setFairQueue(true);
        ds.getPoolProperties().setInitialSize(0);
        ds.getPoolProperties().setMinIdle(0);
        ds.getPoolProperties().setMaxActive(1);
        ds.getPoolProperties().setMaxIdle(1);
        ds.getPoolProperties().setMaxWait(5000);
        ds.createPool();

        Connection holder = ds.getConnection();
        setSessionMarker(holder, 12);
        Future<Connection> future = ds.getConnectionAsync();
        Assertions.assertFalse(future.isDone(), "the poll must wait for the held connection");

        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread caller = new Thread(() -> {
            try {
                future.get(AWAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (Throwable x) {
                failure.set(x);
            }
        }, "interrupted-async-waiter");
        caller.setDaemon(true);
        caller.start();
        awaitUntil(() -> caller.getState() == Thread.State.WAITING
                || caller.getState() == Thread.State.TIMED_WAITING);

        caller.interrupt();
        caller.join(AWAIT_TIMEOUT_MS);
        Assertions.assertFalse(caller.isAlive(), "the interrupted get() must return");
        Assertions.assertTrue(failure.get() instanceof InterruptedException,
                "the timed get() must report InterruptedException, got " + failure.get());
        Assertions.assertTrue(future.isDone(),
                "an interrupted queue wait must complete the future, not leave it waiting");

        holder.close();
        try (Connection next = ds.getConnection()) {
            Assertions.assertEquals(Integer.valueOf(12), sessionMarker(next),
                    "the returned connection must go to the next borrower, not to the interrupted waiter");
        }
        Assertions.assertEquals(1, poolSessions(), "the pool must keep its single physical session");
        Assertions.assertEquals(1, ds.getIdle());
        ds.close();
    }

    @Test
    void interruptingTheTimedGetDuringSetupReturnsTheProducedConnection() throws Exception {
        ParkingValidator validator = new ParkingValidator();
        DataSource ds = newDataSource();
        ds.getPoolProperties().setFairQueue(true);
        ds.getPoolProperties().setInitialSize(0);
        ds.getPoolProperties().setMinIdle(0);
        ds.getPoolProperties().setMaxActive(1);
        ds.getPoolProperties().setMaxIdle(1);
        ds.getPoolProperties().setTestOnBorrow(true);
        ds.getPoolProperties().setValidationInterval(0);
        ds.getPoolProperties().setValidator(validator);
        ds.createPool();
        ConnectionPool pool = ds.getPool();

        Connection holder = ds.getConnection();
        Future<Connection> future = ds.getConnectionAsync();
        Assertions.assertFalse(future.isDone(), "the poll must wait for the held connection");

        CountDownLatch insideSetup = new CountDownLatch(1);
        CountDownLatch resumeSetup = new CountDownLatch(1);
        validator.insideSetup = insideSetup;
        validator.resumeSetup = resumeSetup;

        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread caller = new Thread(() -> {
            try {
                future.get(AWAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (Throwable x) {
                failure.set(x);
            }
        }, "interrupted-async-borrower");
        caller.setDaemon(true);
        caller.start();

        holder.close();
        Assertions.assertTrue(insideSetup.await(AWAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS),
                "the borrower must have taken the returned connection and entered setup");
        pool.resetStats();

        caller.interrupt();
        caller.join(AWAIT_TIMEOUT_MS);
        Assertions.assertFalse(caller.isAlive(), "the interrupted get() must return");
        Assertions.assertTrue(failure.get() instanceof InterruptedException,
                "the timed get() must report InterruptedException, got " + failure.get());

        resumeSetup.countDown();
        awaitUntil(() -> ds.getActive() == 0 && ds.getIdle() == 1);

        Assertions.assertTrue(future.isDone(), "an abandoned setup must complete the future");
        Assertions.assertEquals(1, ds.getSize(), "the connection must remain in the pool");
        Assertions.assertEquals(0, ds.getActive(), "the interrupted caller must not keep the connection busy");
        Assertions.assertEquals(1, ds.getIdle(), "the produced connection must be returned to the pool");
        Assertions.assertEquals(0, pool.getBorrowedCount(), "the interrupted setup never reached a caller");
        Assertions.assertEquals(0, pool.getReturnedCount(), "the interrupted setup's cleanup is not a borrower's return");
    }

    @Test
    void interruptingAfterTheConnectionIsDeliveredReturnsItToThePool() throws Exception {
        doTestInterruptAfterTheConnectionIsDelivered(false, false);
    }

    /*
     * A second interrupt, received before the interrupted get() has reclaimed the delivered connection, must not stop
     * it from reclaiming that connection. The interrupt is left pending for the caller.
     */
    @Test
    void interruptingTwiceAfterTheConnectionIsDeliveredReturnsItToThePool() throws Exception {
        doTestInterruptAfterTheConnectionIsDelivered(true, false);
    }

    /*
     * The interrupted borrow is complete. A later get() reports the interruption rather than waiting, or setting up
     * the connection that has been returned to the pool.
     */
    @Test
    void gettingAgainAfterAnInterruptedDeliveryReportsTheInterruption() throws Exception {
        doTestInterruptAfterTheConnectionIsDelivered(false, true);
    }

    private void doTestInterruptAfterTheConnectionIsDelivered(boolean interruptTwice, boolean getAgain)
            throws Exception {
        DataSource ds = newDataSource();
        ds.getPoolProperties().setFairQueue(true);
        ds.getPoolProperties().setInitialSize(0);
        ds.getPoolProperties().setMinIdle(0);
        ds.getPoolProperties().setMaxActive(1);
        ds.getPoolProperties().setMaxIdle(1);
        ds.createPool();
        ConnectionPool pool = ds.getPool();

        Connection holder = ds.getConnection();
        setSessionMarker(holder, 27);
        Future<Connection> future = ds.getConnectionAsync();

        Field idleField = ConnectionPool.class.getDeclaredField("idle");
        idleField.setAccessible(true);
        @SuppressWarnings("unchecked")
        FairBlockingQueue<PooledConnection> idle =
                (FairBlockingQueue<PooledConnection>) idleField.get(pool);

        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicBoolean interruptPending = new AtomicBoolean();
        Thread caller = new Thread(() -> {
            try {
                future.get(AWAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (Throwable x) {
                failure.set(x);
            }
            interruptPending.set(Thread.currentThread().isInterrupted());
        }, "interrupted-delivered-async-waiter");
        caller.setDaemon(true);
        caller.start();
        awaitUntil(() -> idle.waiters.size() == 1);
        pool.resetStats();

        // Hold the queue lock across the interrupt so the waiter is pinned
        // between observing the interrupt and deregistering its waiter. An
        // offer while the lock is held then commits the held connection to
        // that waiter's latch before the waiter can decide it was interrupted.
        idle.lock.lock();
        try {
            caller.interrupt();
            awaitUntil(() -> !caller.isInterrupted());
            if (interruptTwice) {
                // The waiter has consumed the first interrupt and is waiting
                // for the queue lock, which is not an interruptible wait
                caller.interrupt();
            }
            holder.close();
        } finally {
            idle.lock.unlock();
        }

        caller.join(AWAIT_TIMEOUT_MS);
        Assertions.assertFalse(caller.isAlive(), "the interrupted get must return");
        Assertions.assertInstanceOf(InterruptedException.class, failure.get(),
                "the interrupted get must report InterruptedException, got " + failure.get());
        Assertions.assertEquals(Boolean.valueOf(interruptTwice), Boolean.valueOf(interruptPending.get()),
                "only an interrupt that get() did not report is left pending");

        awaitUntil(() -> ds.getIdle() == 1 && ds.getActive() == 0 && ds.getSize() == 1);
        Assertions.assertTrue(future.isDone(), "the interrupted borrow must be complete");
        Assertions.assertFalse(future.isCancelled(), "an interruption is not a cancellation");
        Assertions.assertFalse(future.cancel(true),
                "a completed interrupted borrow must not be cancelled again");
        if (getAgain) {
            // Without a timeout, a get() that wrongly claimed the connection would set it up and return it
            // rather than start the setup and wait for it. The outer timeout stops a failure from hanging the test.
            ExecutionException later = Assertions.assertTimeoutPreemptively(Duration.ofMillis(AWAIT_TIMEOUT_MS),
                    () -> Assertions.assertThrows(ExecutionException.class, () -> future.get(),
                            "a later get must report the failure of the borrow"));
            Assertions.assertInstanceOf(SQLException.class, later.getCause());
            Assertions.assertInstanceOf(InterruptedException.class, later.getCause().getCause());
            Assertions.assertEquals(1, ds.getIdle(), "a later get must not take the connection from the pool");
        }
        Assertions.assertEquals(0, pool.getBorrowedCount(),
                "the connection returned for the interrupted waiter never reached a borrower");
        Assertions.assertEquals(1, pool.getReturnedCount(),
                "only the holder's hand-back is a borrower's return; the cleanup is not");

        try (Connection next = ds.getConnection()) {
            Assertions.assertEquals(Integer.valueOf(27), sessionMarker(next),
                    "the session handed to the interrupted waiter must serve the next borrower");
        }
        Assertions.assertEquals(1, poolSessions(), "the pool must keep its single physical session");
        Assertions.assertEquals(1, ds.getIdle());
        ds.close();
    }
}
