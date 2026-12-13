/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.river.outrigger;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

import net.jini.core.transaction.CannotJoinException;

/**
 * {@code Txn.ensureActive} and {@code allowStateChange} hold a transaction active for
 * one operation; {@code makeInactive} waits for the operations in progress and then
 * lets the transaction prepare, commit or abort. The invariant: a state change that
 * waited goes ahead when the last operation in progress ends, and not before.
 *
 * <p>The first three tests are from the blind review of 2026-12-13 (finding F2).
 *
 * <p>Runtime tier: fast.
 */
public class TxnStateChangeTest {

    private static final long WAIT_SECONDS = 10;

    /** A transaction that operations may run under; {@code Txn(long)} alone is not active. */
    private static Txn activeTxn() throws Exception {
        Txn txn = new Txn(1L);
        java.lang.reflect.Field state = Txn.class.getDeclaredField("state");
        state.setAccessible(true);
        state.setInt(txn, net.jini.core.transaction.server.TransactionConstants.ACTIVE);
        return txn;
    }

    /** Start {@code makeInactive} on its own thread and wait until it waits there. */
    private static Thread changing(final Txn txn) throws InterruptedException {
        Thread change = new Thread(txn::makeInactive, "state change");
        change.setDaemon(true);
        change.start();
        final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (!waitingInMakeInactive(change)) {
            if (System.nanoTime() > end) {
                fail("makeInactive did not wait for the operation in progress");
            }
            Thread.sleep(5);
        }
        return change;
    }

    private static boolean waitingInMakeInactive(Thread thread) {
        if (thread.getState() != Thread.State.WAITING) {
            return false;
        }
        for (StackTraceElement frame : thread.getStackTrace()) {
            if (frame.getClassName().equals(Txn.class.getName())
                    && frame.getMethodName().equals("makeInactive")) {
                return true;
            }
        }
        return false;
    }

    private static void awaitEnd(Thread thread) throws InterruptedException {
        thread.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
    }

    @Test
    public void aStateChangeGoesAheadWhenTheOperationInProgressEnds() throws Exception {
        Txn txn = activeTxn();
        txn.ensureActive();
        Thread change = changing(txn);
        txn.allowStateChange();
        awaitEnd(change);
        assertFalse("makeInactive never returned: the operation's hold was not released",
                change.isAlive());
    }

    @Test
    public void aHoldInsideAnotherIsNotLostToAWaitingStateChange() throws Exception {
        Txn txn = activeTxn();
        txn.ensureActive();
        Thread change = changing(txn);

        txn.ensureActive();
        txn.allowStateChange();
        change.join(200);
        assertTrue("the state change went ahead inside the outer hold", change.isAlive());

        txn.allowStateChange();
        awaitEnd(change);
        assertFalse("makeInactive never returned: the operation's hold was not released",
                change.isAlive());
    }

    @Test
    public void anOperationThatCouldNotStartReleasesNoOtherHold() throws Exception {
        final Txn txn = activeTxn();
        txn.ensureActive();
        Thread change = changing(txn);

        final CompletableFuture<Boolean> refused = new CompletableFuture<Boolean>();
        Thread late = new Thread(() -> {
            try {
                try {
                    txn.ensureActive();
                    refused.complete(Boolean.FALSE);
                } catch (CannotJoinException e) {
                    refused.complete(Boolean.TRUE);
                } finally {
                    txn.allowStateChange();
                }
            } catch (Throwable t) {
                refused.completeExceptionally(t);
            }
        }, "late operation");
        late.setDaemon(true);
        late.start();
        assertTrue("an operation started while a state change was waiting",
                refused.get(WAIT_SECONDS, TimeUnit.SECONDS));
        awaitEnd(late);

        change.join(200);
        assertTrue("the state change went ahead while an operation held the transaction active",
                change.isAlive());

        txn.allowStateChange();
        awaitEnd(change);
        assertFalse("makeInactive never returned: the operation's hold was not released",
                change.isAlive());
    }

    /**
     * {@code TxnMonitorTask} aborts an unreachable transaction while it holds the
     * transaction's monitor, and an operation in progress still needs that monitor to
     * add to the transaction. So {@code makeInactive} must release it while it waits.
     */
    @Test
    public void waitingForAnOperationReleasesTheTransactionsMonitor() throws Exception {
        final Txn txn = activeTxn();
        txn.ensureActive();
        Thread change = new Thread(() -> {
            synchronized (txn) {
                txn.makeInactive();
            }
        }, "monitor task");
        change.setDaemon(true);
        change.start();
        final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (!waitingInMakeInactive(change)) {
            if (System.nanoTime() > end) {
                fail("makeInactive did not wait for the operation in progress");
            }
            Thread.sleep(5);
        }
        CompletableFuture<Void> operation = CompletableFuture.runAsync(() -> {
            synchronized (txn) {
                // as txn.add does while the operation is under way
            }
        });
        operation.get(WAIT_SECONDS, TimeUnit.SECONDS);
        txn.allowStateChange();
        awaitEnd(change);
        assertFalse(change.isAlive());
    }
}
