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
                                // abort() logs abortOp and then Txn.abort refuses a
                                // committed transaction; the log is checked for the
                                // commit record first, not for the whole sequence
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
        assertEquals("a commit record must not follow an abort record: " + rig.written,
                "commitOp", rig.written.get(0));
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
