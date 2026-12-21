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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.fail;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

import net.jini.core.transaction.UnknownTransactionException;
import net.jini.core.transaction.server.ServerTransaction;
import net.jini.core.transaction.server.TransactionConstants;
import net.jini.core.transaction.server.TransactionManager;

/**
 * <code>commit</code> is a remote method that any caller able to name a
 * transaction's manager and id can reach, and the store applies a commit
 * record whatever state it holds for the transaction. So a commit of a
 * transaction that has not voted PREPARED must be refused before anything is
 * logged, and must leave the transaction where its manager can still end it.
 *
 * <p>Runtime tier: fast.
 */
public class CommitUnpreparedTxnTest {

    private static final long ID = 1L;

    /** A manager that is only ever a key; no call reaches it. */
    private static TransactionManager manager() {
        return (TransactionManager) Proxy.newProxyInstance(
                TransactionManager.class.getClassLoader(),
                new Class<?>[] {TransactionManager.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "equals": return proxy == args[0];
                        case "hashCode": return System.identityHashCode(proxy);
                        case "toString": return "manager";
                        default: throw new UnsupportedOperationException(method.getName());
                    }
                });
    }

    /** A log that records the name of each operation written to it, in order. */
    private static LogOps recordingLog(final List<String> written) {
        return (LogOps) Proxy.newProxyInstance(
                LogOps.class.getClassLoader(),
                new Class<?>[] {LogOps.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "equals": return proxy == args[0];
                        case "hashCode": return System.identityHashCode(proxy);
                        case "toString": return "log";
                        default: written.add(method.getName()); return null;
                    }
                });
    }

    private static void set(Class<?> owner, Object target, String field, Object value)
            throws Exception {
        Field f = owner.getDeclaredField(field);
        f.setAccessible(true);
        f.set(target, value);
    }

    /** A space with a log and one transaction, in the active state. */
    private static final class Rig {
        final OutriggerServerImpl space;
        final TransactionManager mgr = manager();
        final TxnTable txns = new TxnTable(null);
        final List<String> written = Collections.synchronizedList(new ArrayList<String>());
        final Txn txn;

        Rig() throws Exception {
            space = stubServer();
            set(OutriggerServerImpl.class, space, "txnTable", txns);
            set(OutriggerServerImpl.class, space, "log", recordingLog(written));
            txn = txns.put(new ServerTransaction(mgr, ID));
        }

        void refusedCommit() throws Exception {
            try {
                space.commit(mgr, ID);
                fail("an active transaction was committed");
            } catch (IllegalStateException expected) {
                // refused
            }
        }
    }

    @Test
    public void aCommitOfAnActiveTransactionWritesNoCommitRecord() throws Exception {
        Rig rig = new Rig();
        rig.refusedCommit();
        assertFalse("a commit record was logged for a transaction that never prepared: "
                + rig.written, rig.written.contains("commitOp"));
    }

    @Test
    public void aRefusedCommitLeavesTheTransactionActiveAndKnown() throws Exception {
        Rig rig = new Rig();
        rig.refusedCommit();
        assertSame("the transaction was forgotten", rig.txn, rig.txns.get(rig.mgr, ID));
        assertEquals(TransactionConstants.ACTIVE, rig.txn.getState());
        // an operation under it still starts
        rig.txn.ensureActive();
        rig.txn.allowStateChange();
    }

    @Test
    public void theManagerCanStillAbortAfterARefusedCommit() throws Exception {
        Rig rig = new Rig();
        rig.refusedCommit();
        try {
            rig.space.abort(rig.mgr, ID);
        } catch (UnknownTransactionException e) {
            fail("the refused commit left the transaction where no abort reaches it");
        }
        assertEquals(TransactionConstants.ABORTED, rig.txn.getState());
        assertEquals(Collections.singletonList("abortOp"), rig.written);
    }

    /**
     * A commit and an abort of a prepared transaction are ordered by the
     * transaction's monitor: an abort that arrives while the commit record is
     * being logged waits, so no commit record follows an abort record. A
     * commit record after an abort record is applied at the next recovery,
     * which commits what the abort discarded.
     */
    @Test
    public void anAbortArrivingAsTheCommitRecordIsLoggedWaitsForIt() throws Exception {
        final Rig rig = new Rig();
        set(Txn.class, rig.txn, "state", Integer.valueOf(TransactionConstants.PREPARED));
        final Thread[] aborter = new Thread[1];
        final boolean[] waited = new boolean[1];
        set(OutriggerServerImpl.class, rig.space, "log", Proxy.newProxyInstance(
                LogOps.class.getClassLoader(),
                new Class<?>[] {LogOps.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "equals": return proxy == args[0];
                        case "hashCode": return System.identityHashCode(proxy);
                        case "toString": return "log";
                        default:
                    }
                    if (method.getName().equals("commitOp")) {
                        Thread t = new Thread(() -> {
                            try {
                                rig.space.abort(rig.mgr, ID);
                            } catch (Throwable ignored) {
                                // refused: the transaction committed
                            }
                        }, "abort");
                        t.setDaemon(true);
                        aborter[0] = t;
                        t.start();
                        final long end = System.nanoTime() + 10_000_000_000L;
                        while (t.getState() != Thread.State.BLOCKED
                                && t.getState() != Thread.State.TERMINATED
                                && System.nanoTime() < end) {
                            Thread.sleep(2);
                        }
                        waited[0] = t.getState() == Thread.State.BLOCKED;
                    }
                    rig.written.add(method.getName());
                    return null;
                }));
        rig.space.commit(rig.mgr, ID);
        aborter[0].join(10_000);
        assertEquals("the abort did not wait for the commit record to be logged",
                true, waited[0]);
        assertEquals("the abort of a committed transaction must write no record: "
                + rig.written, Collections.singletonList("commitOp"), rig.written);
    }

    /** An abort of a committed transaction is refused before any record is written. */
    @Test
    public void anAbortOfACommittedTransactionWritesNoAbortRecord() throws Exception {
        Rig rig = new Rig();
        set(Txn.class, rig.txn, "state", Integer.valueOf(TransactionConstants.COMMITTED));
        try {
            rig.space.abort(rig.mgr, ID);
            fail("a committed transaction was aborted");
        } catch (IllegalStateException expected) {
            // refused
        }
        assertEquals("an abort record was written for a committed transaction: "
                + rig.written, Collections.emptyList(), rig.written);
        assertEquals(TransactionConstants.COMMITTED, rig.txn.getState());
    }

    private static <T> T allocate(Class<T> type) throws Exception {
        Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
        uf.setAccessible(true);
        Object unsafe = uf.get(null);
        return type.cast(unsafe.getClass().getMethod("allocateInstance", Class.class)
                .invoke(unsafe, type));
    }

    /** Join a participant that votes as told; the space needs a monitor to add one. */
    private static void join(Rig rig, int vote) throws Exception {
        TxnMonitor monitor = allocate(TxnMonitor.class);
        set(TxnMonitor.class, monitor, "space", rig.space);
        set(TxnMonitor.class, monitor, "pending", new java.util.LinkedList<Object>());
        set(OutriggerServerImpl.class, rig.space, "txnMonitor", monitor);
        rig.txn.add(new Voter(vote));
    }

    /** A participant that votes as told. */
    private static final class Voter implements Transactable {
        private final int vote;

        Voter(int vote) {
            this.vote = vote;
        }

        public int prepare(TransactableMgr mgr, OutriggerServerImpl space) {
            return vote;
        }

        public void abort(TransactableMgr mgr, OutriggerServerImpl space) {
        }

        public void commit(TransactableMgr mgr, OutriggerServerImpl space) {
        }
    }

    /** A log that, as the commit record is written, lets an abort arrive and checks it waits. */
    private static LogOps abortArrivesAtCommitRecord(final Rig rig, final boolean[] waited,
            final Thread[] aborter, final Throwable[] thrown) {
        return (LogOps) Proxy.newProxyInstance(
                LogOps.class.getClassLoader(),
                new Class<?>[] {LogOps.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "equals": return proxy == args[0];
                        case "hashCode": return System.identityHashCode(proxy);
                        case "toString": return "log";
                        default:
                    }
                    if (method.getName().equals("commitOp")) {
                        Thread t = new Thread(() -> {
                            try {
                                rig.space.abort(rig.mgr, ID);
                            } catch (Throwable e) {
                                thrown[0] = e;  // refused: the transaction committed
                            }
                        }, "abort");
                        t.setDaemon(true);
                        aborter[0] = t;
                        t.start();
                        final long end = System.nanoTime() + 10_000_000_000L;
                        while (t.getState() != Thread.State.BLOCKED
                                && t.getState() != Thread.State.TERMINATED
                                && System.nanoTime() < end) {
                            Thread.sleep(2);
                        }
                        waited[0] = t.getState() == Thread.State.BLOCKED;
                    }
                    rig.written.add(method.getName());
                    return null;
                });
    }

    /**
     * The one-participant path votes and commits in one call. An abort that
     * arrives while its commit record is written waits for it, as for commit().
     */
    @Test
    public void anAbortArrivingAsPrepareAndCommitLogsTheCommitWaitsForIt() throws Exception {
        final Rig rig = new Rig();
        join(rig, TransactionConstants.PREPARED);
        final boolean[] waited = new boolean[1];
        final Thread[] aborter = new Thread[1];
        final Throwable[] thrown = new Throwable[1];
        set(OutriggerServerImpl.class, rig.space, "log",
                abortArrivesAtCommitRecord(rig, waited, aborter, thrown));
        assertEquals(TransactionConstants.COMMITTED, rig.space.prepareAndCommit(rig.mgr, ID));
        aborter[0].join(10_000);
        assertEquals("the abort did not wait for the commit record to be logged",
                true, waited[0]);
        assertEquals("the abort of a committed transaction must write no record: "
                + rig.written, Collections.singletonList("commitOp"), rig.written);
        assertEquals("the abort of a committed transaction was not refused",
                IllegalStateException.class,
                thrown[0] == null ? null : thrown[0].getClass());
    }

    /**
     * The refusal in abort() must come after makeInactive(): that waits for the
     * transaction's operations with the monitor released, and a manager's
     * prepare() and commit() can complete in that wait. A check made before it
     * would have read ACTIVE and logged an abort record after the commit record.
     */
    @Test
    public void anAbortWaitingForOperationsWhileTheTransactionCommitsWritesNoRecord()
            throws Exception {
        final Rig rig = new Rig();
        join(rig, TransactionConstants.PREPARED);
        rig.txn.ensureActive();     // an operation under the transaction, on this thread
        final Throwable[] thrown = new Throwable[1];
        final Thread aborter = new Thread(() -> {
            try {
                rig.space.abort(rig.mgr, ID);
            } catch (Throwable t) {
                thrown[0] = t;
            }
        }, "abort");
        aborter.setDaemon(true);
        aborter.start();
        final long end = System.nanoTime() + 10_000_000_000L;
        while (aborter.getState() != Thread.State.WAITING && System.nanoTime() < end) {
            Thread.sleep(2);
        }
        assertEquals("the abort did not wait for the operation",
                Thread.State.WAITING, aborter.getState());
        synchronized (rig.txn) {
            // the operation ends; the abort wakes but cannot have the monitor
            rig.txn.allowStateChange();
            assertEquals(TransactionConstants.PREPARED, rig.space.prepare(rig.mgr, ID));
            rig.space.commit(rig.mgr, ID);
        }
        aborter.join(10_000);
        assertEquals("an abort record followed the commit record: " + rig.written,
                java.util.Arrays.asList("prepareOp", "commitOp"), rig.written);
        assertEquals("the abort of a committed transaction was not refused",
                IllegalStateException.class,
                thrown[0] == null ? null : thrown[0].getClass());
    }

    /** The control: the one-participant path still commits. */
    @Test
    public void prepareAndCommitStillCommits() throws Exception {
        Rig rig = new Rig();
        join(rig, TransactionConstants.PREPARED);
        assertEquals(TransactionConstants.COMMITTED, rig.space.prepareAndCommit(rig.mgr, ID));
        assertEquals(Collections.singletonList("commitOp"), rig.written);
        assertNull(rig.txns.get(rig.mgr, ID));
    }

    /**
     * The other order: an abort that completes before the commit has the
     * monitor is seen by the check. The commit thread is held at the monitor
     * until the abort is done, so it cannot have passed a check made earlier.
     */
    @Test
    public void anAbortBeforeTheCommitEntersTheMonitorIsSeenByTheCheck() throws Exception {
        final Rig rig = new Rig();
        set(Txn.class, rig.txn, "state", Integer.valueOf(TransactionConstants.PREPARED));
        final Throwable[] thrown = new Throwable[1];
        Thread committer;
        synchronized (rig.txn) {
            committer = new Thread(() -> {
                try {
                    rig.space.commit(rig.mgr, ID);
                } catch (Throwable t) {
                    thrown[0] = t;
                }
            }, "commit");
            committer.setDaemon(true);
            committer.start();
            final long end = System.nanoTime() + 10_000_000_000L;
            while (committer.getState() != Thread.State.BLOCKED
                    && System.nanoTime() < end) {
                Thread.sleep(2);
            }
            assertEquals("the commit did not wait for the monitor",
                    Thread.State.BLOCKED, committer.getState());
            rig.space.abort(rig.mgr, ID);   // reentrant: this thread holds the monitor
        }
        committer.join(10_000);
        assertEquals("a commit record must not follow an abort record: " + rig.written,
                Collections.singletonList("abortOp"), rig.written);
        assertEquals("the commit was not refused",
                IllegalStateException.class,
                thrown[0] == null ? null : thrown[0].getClass());
    }

    /** The control: the refusal is of the state, not of commit. */
    @Test
    public void aPreparedTransactionStillCommits() throws Exception {
        Rig rig = new Rig();
        set(Txn.class, rig.txn, "state", Integer.valueOf(TransactionConstants.PREPARED));
        rig.space.commit(rig.mgr, ID);
        assertEquals(Collections.singletonList("commitOp"), rig.written);
        assertEquals(TransactionConstants.COMMITTED, rig.txn.getState());
        assertNull("a committed transaction stayed in the table",
                rig.txns.get(rig.mgr, ID));
    }
}
