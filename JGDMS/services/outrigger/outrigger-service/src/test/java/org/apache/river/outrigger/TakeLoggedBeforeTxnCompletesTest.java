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

import static org.apache.river.outrigger.EntryRepMalformedBodyRegressionTest.put;
import static org.apache.river.outrigger.EntryRepMalformedBodyRegressionTest.stubServer;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

import net.jini.core.entry.Entry;
import net.jini.core.transaction.CannotJoinException;
import net.jini.core.transaction.server.ServerTransaction;
import net.jini.core.transaction.server.TransactionConstants;
import net.jini.core.transaction.server.TransactionManager;
import net.jini.id.Uuid;

import org.apache.river.outrigger.proxy.EntryRep;

/**
 * A take under a transaction changes memory when the entry is captured and is
 * logged later, by <code>completeTake</code>. The transaction may be completed
 * between the two.
 *
 * <p>Invariant defended: <b>after a transaction has been decided, the entries
 * the space holds in memory are the entries a restart would recover from the
 * log, and an entry that left the space was delivered to a client.</b> The log
 * is read as the snapshot log store reads it: a take is applied by the commit
 * record of the transaction it names, or at once if it names none; a take
 * logged for a transaction after that transaction's commit or abort record is
 * dropped.
 *
 * <p>The take is made when the entry is captured, and a prepare that follows
 * has voted for it, so a take that was captured is delivered and logged rather
 * than refused.
 * A transaction that was aborted has given the entry back, and then the take
 * is refused.
 *
 * <p>Runtime tier: fast.
 */
public class TakeLoggedBeforeTxnCompletesTest {

    public static class Item implements Entry {
        public String name;
        public Item() {}
        public Item(String name) { this.name = name; }
    }

    private static final long WAIT_SECONDS = 10;
    private static final long ID = 1L;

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

    /** One record written to the log. */
    private static final class Record {
        final String op;
        final Object[] args;

        Record(String op, Object[] args) {
            this.op = op;
            this.args = args == null ? new Object[0] : args;
        }

        public String toString() {
            return op + (args.length > 1 ? "(" + describe(args[0]) + "," + args[1] + ")"
                    : args.length == 1 ? "(" + describe(args[0]) + ")" : "");
        }

        private static String describe(Object o) {
            return o instanceof Uuid[] ? java.util.Arrays.toString((Uuid[]) o) : String.valueOf(o);
        }
    }

    /**
     * What a restart recovers, from the log as the snapshot log store reads
     * it: the set of entries that are still in the space.
     */
    private static Set<Uuid> replay(List<Record> log, Set<Uuid> written) {
        final Set<Uuid> alive = new HashSet<Uuid>(written);
        final Map<Long, Set<Uuid>> pending = new HashMap<Long, Set<Uuid>>();
        for (Record r : log) {
            switch (r.op) {
                case "takeOp": {
                    final Uuid[] taken = r.args[0] instanceof Uuid[]
                            ? (Uuid[]) r.args[0] : new Uuid[] {(Uuid) r.args[0]};
                    final Long txnId = (Long) r.args[1];
                    for (Uuid u : taken) {
                        if (txnId == null) {
                            alive.remove(u);
                        } else {
                            Set<Uuid> p = pending.get(txnId);
                            if (p == null) {
                                p = new HashSet<Uuid>();
                                pending.put(txnId, p);
                            }
                            p.add(u);
                        }
                    }
                    break;
                }
                case "commitOp": {
                    final Set<Uuid> p = pending.remove((Long) r.args[0]);
                    if (p != null) {
                        alive.removeAll(p);
                    }
                    break;
                }
                case "abortOp":
                    pending.remove((Long) r.args[0]);
                    break;
                default:
                    break;
            }
        }
        // a transaction that is neither committed nor aborted and was not
        // prepared is dropped by recovery; none of these tests leaves one
        return alive;
    }

    private static final class Rig {
        final OutriggerServerImpl space;
        final TransactionManager mgr = manager();
        final TxnTable txns = new TxnTable(null);
        final List<Record> log = Collections.synchronizedList(new ArrayList<Record>());
        final Txn txn;
        final EntryRep rep;
        final EntryHandle handle;
        final EntryHandle[] captured;
        volatile Runnable duringTakeOp = () -> { };

        Rig() throws Exception {
            space = stubServer();
            EntryHolderSet contents = new EntryHolderSet(space);
            set(OutriggerServerImpl.class, space, "contents", contents);
            set(OutriggerServerImpl.class, space, "txnTable", txns);
            set(OutriggerServerImpl.class, space, "operationJournal",
                    new OperationJournal(new TransitionWatchers(space)));
            TxnMonitor monitor = allocate(TxnMonitor.class);
            set(TxnMonitor.class, monitor, "space", space);
            set(TxnMonitor.class, monitor, "pending", new LinkedList<Object>());
            set(OutriggerServerImpl.class, space, "txnMonitor", monitor);
            set(OutriggerServerImpl.class, space, "log", Proxy.newProxyInstance(
                    LogOps.class.getClassLoader(),
                    new Class<?>[] {LogOps.class},
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "equals": return proxy == args[0];
                            case "hashCode": return System.identityHashCode(proxy);
                            case "toString": return "log";
                            default:
                        }
                        if (method.getName().equals("takeOp")) {
                            duringTakeOp.run();
                        }
                        log.add(new Record(method.getName(), args));
                        return null;
                    }));

            txn = txns.put(new ServerTransaction(mgr, ID));
            rep = new EntryRep(new Item("y"));
            handle = put(contents.holderFor(rep), rep);

            // a take under the transaction is captured, as a blocked take is
            TakeMultipleWatcher watcher = new TakeMultipleWatcher(
                    1, Long.MAX_VALUE, 0, 0, new HashSet<EntryHandle>(), txn);
            new TransitionWatchers(space).add(watcher, rep);
            synchronized (txn) {
                txn.add((Transactable) watcher);
            }
            watcher.process(new EntryTransition(handle, null, true, true, true),
                    System.currentTimeMillis());
            assertTrue("the take did not capture the entry", watcher.isResolved());
            captured = watcher.resolvedWithEntries();
            assertNotNull(captured);
            assertTrue("the capture is not recorded on the entry", handle.knownMgr(txn));
        }

        /** What the client is given, or null if the take is refused. */
        EntryRep[] completeTake() throws Exception {
            Method m = OutriggerServerImpl.class.getDeclaredMethod(
                    "completeTake", EntryHandle[].class, int.class, Txn.class);
            m.setAccessible(true);
            try {
                return (EntryRep[]) m.invoke(space, captured, Integer.valueOf(captured.length), txn);
            } catch (InvocationTargetException e) {
                if (e.getCause() instanceof CannotJoinException) {
                    return null;
                }
                throw e;
            }
        }

        EntryRep completeSingleTake() throws Exception {
            Method m = OutriggerServerImpl.class.getDeclaredMethod(
                    "completeTake", EntryHandle.class, Txn.class);
            m.setAccessible(true);
            try {
                return (EntryRep) m.invoke(space, captured[0], txn);
            } catch (InvocationTargetException e) {
                if (e.getCause() instanceof CannotJoinException) {
                    return null;
                }
                throw e;
            }
        }

        boolean inMemory() {
            return !handle.removed();
        }

        boolean recovered() {
            return replay(log, Collections.singleton(rep.id())).contains(rep.id());
        }

        /** The invariant, once the transaction is decided. */
        void assertMemoryAndLogAgree(boolean delivered) {
            assertEquals("memory and a replay of the log disagree about the entry; log: " + log,
                    inMemory(), recovered());
            assertTrue("the entry is neither in the space nor with a client; log: " + log,
                    inMemory() || delivered);
            assertFalse("the entry is in the space and with a client; log: " + log,
                    inMemory() && delivered && txn.getState() == TransactionConstants.COMMITTED);
        }
    }

    /** The control: a take that is logged while its transaction is active. */
    @Test
    public void aTakeLoggedWhileTheTransactionIsActive() throws Exception {
        Rig rig = new Rig();
        EntryRep[] given = rig.completeTake();
        assertNotNull("a take under an active transaction was refused", given);
        assertEquals(TransactionConstants.PREPARED, rig.space.prepare(rig.mgr, ID));
        rig.space.commit(rig.mgr, ID);
        rig.assertMemoryAndLogAgree(true);
        assertFalse(rig.inMemory());
    }

    /**
     * The measured defect: the transaction votes PREPARED, with the take, after
     * the capture and before the take is logged.
     */
    @Test
    public void aTakeCapturedBeforeAPrepareIsLoggedAfterIt() throws Exception {
        Rig rig = new Rig();
        assertEquals(TransactionConstants.PREPARED, rig.space.prepare(rig.mgr, ID));
        EntryRep[] given = rig.completeTake();
        rig.space.commit(rig.mgr, ID);
        rig.assertMemoryAndLogAgree(given != null);
        assertNotNull("a take that a prepared transaction voted for was refused", given);
    }

    @Test
    public void aSingleTakeCapturedBeforeAPrepareIsLoggedAfterIt() throws Exception {
        Rig rig = new Rig();
        assertEquals(TransactionConstants.PREPARED, rig.space.prepare(rig.mgr, ID));
        EntryRep given = rig.completeSingleTake();
        rig.space.commit(rig.mgr, ID);
        rig.assertMemoryAndLogAgree(given != null);
        assertNotNull("a take that a prepared transaction voted for was refused", given);
    }

    @Test
    public void aTakeCapturedBeforeAPrepareAndCommitIsLoggedAfterIt() throws Exception {
        Rig rig = new Rig();
        assertEquals(TransactionConstants.COMMITTED, rig.space.prepareAndCommit(rig.mgr, ID));
        EntryRep[] given = rig.completeTake();
        rig.assertMemoryAndLogAgree(given != null);
        assertNotNull("a take that a committed transaction included was refused", given);
        assertFalse(rig.inMemory());
    }

    /** A transaction that aborted gave the entry back, so the take is refused. */
    @Test
    public void aTakeCapturedBeforeAnAbortIsRefused() throws Exception {
        Rig rig = new Rig();
        rig.space.abort(rig.mgr, ID);
        EntryRep[] given = rig.completeTake();
        assertEquals("a take under an aborted transaction was delivered", null, given);
        rig.assertMemoryAndLogAgree(false);
        assertTrue("an aborted take did not leave the entry in the space", rig.inMemory());
    }

    /**
     * The take's record must be written before the transaction can be
     * committed: a commit that arrives while it is written waits for it.
     */
    @Test
    public void aCommitArrivingAsTheTakeIsLoggedWaitsForIt() throws Exception {
        final Rig rig = new Rig();
        assertEquals(TransactionConstants.PREPARED, rig.space.prepare(rig.mgr, ID));
        final Thread[] committer = new Thread[1];
        final boolean[] waited = new boolean[1];
        rig.duringTakeOp = () -> {
            Thread t = new Thread(() -> {
                try {
                    rig.space.commit(rig.mgr, ID);
                } catch (Throwable ignored) {
                    // reported by the assertions below
                }
            }, "commit");
            t.setDaemon(true);
            committer[0] = t;
            t.start();
            final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
            try {
                while (!(t.getState() == Thread.State.WAITING || t.getState() == Thread.State.BLOCKED)
                        && t.getState() != Thread.State.TERMINATED && System.nanoTime() < end) {
                    Thread.sleep(2);
                }
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
            waited[0] = t.getState() != Thread.State.TERMINATED;
        };
        EntryRep[] given = rig.completeTake();
        assertNotNull(given);
        assertNotNull("the commit never ran", committer[0]);
        committer[0].join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
        assertFalse("the commit did not finish", committer[0].isAlive());
        assertTrue("the commit went ahead while the take was being logged; log: " + rig.log,
                waited[0]);
        List<String> ops = new ArrayList<String>();
        for (Record r : rig.log) {
            ops.add(r.op);
        }
        assertEquals("the take must be logged before the commit", java.util.Arrays.asList(
                "prepareOp", "takeOp", "prepareOp", "commitOp"), ops);
        rig.assertMemoryAndLogAgree(true);
    }

    /**
     * The store forces a take of an unprepared transaction when the prepare
     * record is written. A take that follows the prepare record is forced by
     * a prepare record that follows it; the first is not enough, and without
     * a forced record the take stays unwritten, even through a clean shutdown.
     */
    @Test
    public void aTakeLoggedAfterThePrepareIsFollowedByAPrepareRecord() throws Exception {
        Rig rig = new Rig();
        assertEquals(TransactionConstants.PREPARED, rig.space.prepare(rig.mgr, ID));
        assertNotNull(rig.completeTake());
        List<String> ops = new ArrayList<String>();
        for (Record r : rig.log) {
            ops.add(r.op);
        }
        assertEquals(java.util.Arrays.asList("prepareOp", "takeOp", "prepareOp"), ops);
    }

    /** The take is logged for the transaction, so an abort gives the entry back. */
    @Test
    public void aTakeLoggedAfterThePrepareIsUndoneByAnAbort() throws Exception {
        Rig rig = new Rig();
        assertEquals(TransactionConstants.PREPARED, rig.space.prepare(rig.mgr, ID));
        assertNotNull(rig.completeTake());
        rig.space.abort(rig.mgr, ID);
        rig.assertMemoryAndLogAgree(true);
        assertTrue("an aborted transaction did not give the entry back", rig.inMemory());
    }

    /**
     * A commit waits for a take to be logged, releasing the transaction's
     * monitor, so an abort can come first. No commit record may follow its
     * abort record.
     */
    @Test
    public void anAbortThatOvertakesAWaitingCommitIsNotFollowedByACommitRecord()
            throws Exception {
        for (int run = 0; run < 5; run++) {
            final Rig rig = new Rig();
            assertEquals(TransactionConstants.PREPARED, rig.space.prepare(rig.mgr, ID));
            assertEquals(TransactionConstants.PREPARED, rig.txn.holdCapturedTake());
            Thread abort = completing("abort", () -> rig.space.abort(rig.mgr, ID));
            awaitWaiting(abort);
            Thread commit = completing("commit", () -> rig.space.commit(rig.mgr, ID));
            awaitWaiting(commit);
            rig.txn.allowStateChange();
            abort.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
            commit.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
            assertFalse(abort.isAlive() || commit.isAlive());
            List<String> ops = new ArrayList<String>();
            for (Record r : rig.log) {
                ops.add(r.op);
            }
            assertFalse("a commit record follows an abort record: " + ops,
                    ops.contains("abortOp") && ops.contains("commitOp")
                    && ops.indexOf("abortOp") < ops.indexOf("commitOp"));
        }
    }

    private static Thread completing(String name, final Call c) {
        Thread t = new Thread(() -> {
            try {
                c.call();
            } catch (Throwable ignored) {
                // the loser is refused; the log is what is asserted
            }
        }, name);
        t.setDaemon(true);
        t.start();
        return t;
    }

    private interface Call {
        void call() throws Exception;
    }

    private static void awaitWaiting(Thread t) throws InterruptedException {
        final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (t.getState() != Thread.State.WAITING) {
            assertTrue(t.getName() + " did not wait", System.nanoTime() < end
                    && t.getState() != Thread.State.TERMINATED);
            Thread.sleep(2);
        }
    }

    @Test
    public void aRefusedTakeLeavesNoHoldOnTheTransaction() throws Exception {
        Rig rig = new Rig();
        rig.space.abort(rig.mgr, ID);
        assertEquals(null, rig.completeTake());
        Field readers = Txn.class.getDeclaredField("stateReaders");
        readers.setAccessible(true);
        assertEquals("a refused take kept the transaction held", 0, readers.getInt(rig.txn));
    }
}
