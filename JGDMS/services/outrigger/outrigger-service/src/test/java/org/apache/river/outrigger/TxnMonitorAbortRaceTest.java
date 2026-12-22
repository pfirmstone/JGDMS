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

import static org.apache.river.outrigger.EntryRepMalformedBodyRegressionTest.stubServer;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.rmi.NoSuchObjectException;
import java.rmi.RemoteException;
import java.security.AccessController;
import java.util.LinkedList;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import net.jini.core.transaction.server.ServerTransaction;
import net.jini.core.transaction.server.TransactionConstants;
import net.jini.core.transaction.server.TransactionManager;

/**
 * {@code TxnMonitorTask} gives up on an active transaction whose manager keeps
 * failing to answer, and aborts it. It must not abort one that completed, or
 * voted {@code PREPARED}, while the task waited for an operation under it to
 * end: a space that has voted {@code PREPARED} must be able to commit.
 *
 * <p>Waiting releases the transaction's monitor, so the manager's own call can
 * get in first. Each test makes it do so by holding the monitor from the end of
 * the operation until the manager's call has returned.
 *
 * <p>A manager whose remote object is gone ({@code NoSuchObjectException}) is
 * held to the same rule: it cannot settle a transaction, so it is no grounds
 * for aborting a prepared one.
 *
 * <p>Runtime tier: fast.
 */
public class TxnMonitorAbortRaceTest {

    private static final long WAIT_SECONDS = 10;
    private static final long ID = 1L;

    /** A participant that votes as told and records how the transaction ended. */
    private static final class Participant implements Transactable {
        private final int vote;
        volatile boolean aborted;
        volatile boolean committed;

        Participant(int vote) {
            this.vote = vote;
        }

        public int prepare(TransactableMgr mgr, OutriggerServerImpl space) {
            return vote;
        }

        public void abort(TransactableMgr mgr, OutriggerServerImpl space) {
            aborted = true;
        }

        public void commit(TransactableMgr mgr, OutriggerServerImpl space) {
            committed = true;
        }
    }

    private static void set(Class<?> owner, Object target, String field, Object value)
            throws Exception {
        Field f = owner.getDeclaredField(field);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static <T> T allocate(Class<T> type) throws Exception {
        Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
        uf.setAccessible(true);
        Object unsafe = uf.get(null);
        return type.cast(unsafe.getClass().getMethod("allocateInstance", Class.class)
                .invoke(unsafe, type));
    }

    /** A manager whose {@code getState} always fails, as the rig says. */
    private static TransactionManager failing(Rig rig) {
        return (TransactionManager) Proxy.newProxyInstance(
                TransactionManager.class.getClassLoader(),
                new Class<?>[] {TransactionManager.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "equals": return proxy == args[0];
                        case "hashCode": return System.identityHashCode(proxy);
                        case "toString": return "manager";
                        case "getState":
                            rig.whenAsked.call();
                            if (rig.answer != null) {
                                return rig.answer;
                            }
                            throw rig.failure;
                        default: throw new UnsupportedOperationException(method.getName());
                    }
                });
    }

    /**
     * One transaction with an operation in progress under it, and its monitor
     * task one failure short of giving up.
     */
    private static final class Rig {
        final OutriggerServerImpl space;
        final TransactionManager mgr = failing(this);
        volatile RemoteException failure = new RemoteException("unreachable");
        /** When not null, the state the manager reports instead of failing. */
        volatile Integer answer;
        volatile Callable<?> whenAsked = () -> null;
        final TxnTable txns = new TxnTable(null);
        final Txn txn;
        final Participant participant;
        final TxnMonitorTask task;

        Rig(int vote) throws Exception {
            space = stubServer();
            set(OutriggerServerImpl.class, space, "txnTable", txns);
            TxnMonitor monitor = allocate(TxnMonitor.class);
            set(TxnMonitor.class, monitor, "space", space);
            set(TxnMonitor.class, monitor, "pending", new LinkedList<Object>());
            set(OutriggerServerImpl.class, space, "txnMonitor", monitor);

            txn = txns.put(new ServerTransaction(mgr, ID));
            participant = new Participant(vote);
            txn.add(participant);
            txn.ensureActive();

            task = new TxnMonitorTask(txn, monitor, null, null, AccessController.getContext());
            // tryOnce does nothing on the first run.
            Field attempt = task.getClass().getSuperclass().getDeclaredField("attempt");
            attempt.setAccessible(true);
            ((AtomicInteger) attempt.get(task)).set(1);
            Field failures = TxnMonitorTask.class.getDeclaredField("failCnt");
            failures.setAccessible(true);
            ((AtomicInteger) failures.get(task)).set(2);
        }

        /** Run the monitor task and wait until it waits for the operation to end. */
        CompletableFuture<Boolean> giveUp() throws InterruptedException {
            final CompletableFuture<Boolean> done = new CompletableFuture<Boolean>();
            Thread t = new Thread(() -> {
                try {
                    done.complete(task.tryOnce());
                } catch (Throwable e) {
                    done.completeExceptionally(e);
                }
            }, "monitor task");
            t.setDaemon(true);
            t.start();
            final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
            while (!waitingInMakeInactive(t)) {
                if (done.isDone() || System.nanoTime() > end) {
                    fail("the monitor task did not wait for the operation in progress");
                }
                Thread.sleep(5);
            }
            return done;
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

        Object filed() throws Exception {
            return txns.get(mgr, ID);
        }
    }

    private static boolean finished(CompletableFuture<Boolean> done) throws Exception {
        return done.get(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    @Test
    public void aTransactionThatVotedPreparedIsNotAborted() throws Exception {
        Rig rig = new Rig(TransactionConstants.PREPARED);
        CompletableFuture<Boolean> task = rig.giveUp();
        synchronized (rig.txn) {
            rig.txn.allowStateChange();
            assertEquals(TransactionConstants.PREPARED, rig.space.prepare(rig.mgr, ID));
        }
        assertFalse("the monitor task must keep watching a prepared transaction",
                finished(task));
        assertFalse("a transaction that voted PREPARED was aborted", rig.participant.aborted);
        assertEquals(TransactionConstants.PREPARED, rig.txn.getState());
        rig.space.commit(rig.mgr, ID);
        assertTrue(rig.participant.committed);
    }

    @Test
    public void aTransactionThatCommittedIsLeftAlone() throws Exception {
        Rig rig = new Rig(TransactionConstants.PREPARED);
        CompletableFuture<Boolean> task = rig.giveUp();
        synchronized (rig.txn) {
            rig.txn.allowStateChange();
            assertEquals(TransactionConstants.COMMITTED,
                    rig.space.prepareAndCommit(rig.mgr, ID));
        }
        assertTrue(finished(task));
        assertFalse(rig.participant.aborted);
        assertTrue(rig.participant.committed);
    }

    @Test
    public void aTransactionThatVotedNotChangedIsLeftAlone() throws Exception {
        Rig rig = new Rig(TransactionConstants.NOTCHANGED);
        CompletableFuture<Boolean> task = rig.giveUp();
        synchronized (rig.txn) {
            rig.txn.allowStateChange();
            assertEquals(TransactionConstants.NOTCHANGED, rig.space.prepare(rig.mgr, ID));
        }
        assertTrue(finished(task));
        assertFalse(rig.participant.aborted);
    }

    /** The control: with no call from the manager, the task does abort. */
    @Test
    public void aTransactionStillActiveIsAbortedWhenTheOperationEnds() throws Exception {
        Rig rig = new Rig(TransactionConstants.PREPARED);
        CompletableFuture<Boolean> task = rig.giveUp();
        rig.txn.allowStateChange();
        assertTrue(finished(task));
        assertTrue(rig.participant.aborted);
        assertEquals(TransactionConstants.ABORTED, rig.txn.getState());
        assertEquals(null, rig.filed());
    }

    /** A rig with nothing in progress, whose manager's remote object is gone. */
    private static Rig managerGone(int vote) throws Exception {
        Rig rig = new Rig(vote);
        rig.txn.allowStateChange();
        rig.failure = new NoSuchObjectException("gone");
        return rig;
    }

    @Test
    public void aPreparedTransactionWhoseManagerIsGoneIsKept() throws Exception {
        Rig rig = managerGone(TransactionConstants.PREPARED);
        assertEquals(TransactionConstants.PREPARED, rig.space.prepare(rig.mgr, ID));
        assertFalse("the monitor task must keep watching a prepared transaction",
                rig.task.tryOnce());
        assertFalse("a transaction that voted PREPARED was aborted", rig.participant.aborted);
        assertEquals(TransactionConstants.PREPARED, rig.txn.getState());
        rig.space.commit(rig.mgr, ID);
        assertTrue(rig.participant.committed);
    }

    /** The manager prepares between the task's reading of the state and its abort. */
    @Test
    public void aTransactionThatPreparesWhileTheGoneManagerIsAskedIsKept() throws Exception {
        Rig rig = managerGone(TransactionConstants.PREPARED);
        rig.whenAsked = () -> rig.space.prepare(rig.mgr, ID);
        assertFalse("the monitor task must keep watching a prepared transaction",
                rig.task.tryOnce());
        assertFalse("a transaction that voted PREPARED was aborted", rig.participant.aborted);
        assertEquals(TransactionConstants.PREPARED, rig.txn.getState());
        rig.space.commit(rig.mgr, ID);
        assertTrue(rig.participant.committed);
    }

    /**
     * A manager that says COMMITTED for a transaction this space never voted
     * PREPARED for is refused by commit(). That refusal must not end the task:
     * it would leave the transaction unmonitored, holding its locks until the
     * manager called.
     */
    @Test
    public void aManagerSayingCommittedForAnActiveTransactionDoesNotEndTheTask()
            throws Exception {
        Rig rig = new Rig(TransactionConstants.PREPARED);
        rig.txn.allowStateChange();
        rig.answer = Integer.valueOf(TransactionConstants.COMMITTED);
        assertFalse("the task has nothing more to do for a transaction it cannot move",
                rig.task.tryOnce());
        assertEquals(TransactionConstants.ACTIVE, rig.txn.getState());
        assertFalse(rig.participant.committed);
        assertFalse(rig.participant.aborted);
        assertTrue("the transaction was forgotten", rig.filed() != null);
    }

    /** The control: an active transaction whose manager is gone is aborted. */
    @Test
    public void anActiveTransactionWhoseManagerIsGoneIsAborted() throws Exception {
        Rig rig = managerGone(TransactionConstants.PREPARED);
        assertTrue(rig.task.tryOnce());
        assertTrue(rig.participant.aborted);
        assertEquals(TransactionConstants.ABORTED, rig.txn.getState());
        assertEquals(null, rig.filed());
    }
}
