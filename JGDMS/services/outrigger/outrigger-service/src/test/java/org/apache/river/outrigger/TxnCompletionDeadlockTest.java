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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.HashSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

import net.jini.core.entry.Entry;
import net.jini.core.transaction.CannotJoinException;
import net.jini.core.transaction.TransactionException;
import net.jini.core.transaction.server.ServerTransaction;
import net.jini.core.transaction.server.TransactionConstants;
import net.jini.core.transaction.server.TransactionManager;
import net.jini.id.Uuid;

import org.apache.river.outrigger.proxy.EntryRep;

/**
 * A transaction completes while holding its own monitor, and tells each query
 * watcher under it, which takes that watcher's monitor. A watcher captures while
 * holding its own monitor. So nothing a capture does before the transaction is
 * held active may wait for the transaction's monitor, or the two threads stop
 * for good (CL-UPMERGE-0010).
 *
 * <p>Each test stops the completion inside the transaction's monitor, ahead of
 * the watcher, starts a capture by the real watcher, and lets the completion go
 * on.
 *
 * <p>Runtime tier: fast.
 */
public class TxnCompletionDeadlockTest {

    public static class Item implements Entry {
        public String name;
        public Item() {}
        public Item(String name) { this.name = name; }
    }

    private static final long WAIT_SECONDS = 10;

    /** How a transaction is completed. */
    private interface Completion {
        void complete(OutriggerServerImpl space, TransactionManager mgr, long id) throws Exception;
    }

    private static final Completion ABORT = (space, mgr, id) -> space.abort(mgr, id);
    private static final Completion PREPARE = (space, mgr, id) -> space.prepare(mgr, id);
    private static final Completion PREPARE_AND_COMMIT =
            (space, mgr, id) -> space.prepareAndCommit(mgr, id);

    /** A transactional query watcher, and the two ways an entry reaches it. */
    private interface Kind {
        QueryWatcher watcher(Txn txn);
    }

    private static final Kind TAKE = txn -> new ConsumingWatcher(
            Long.MAX_VALUE, 0, 0, new HashSet<EntryHandle>(), txn, true);
    private static final Kind READ = txn -> new ConsumingWatcher(
            Long.MAX_VALUE, 0, 0, new HashSet<EntryHandle>(), txn, false);
    private static final Kind TAKE_IF_EXISTS = txn -> new TakeIfExistsWatcher(
            Long.MAX_VALUE, 0, 0, new HashSet<Uuid>(), new HashSet<EntryHandle>(), txn);
    private static final Kind READ_IF_EXISTS = txn -> new TransactableReadIfExistsWatcher(
            Long.MAX_VALUE, 0, 0, new HashSet<Uuid>(), new HashSet<EntryHandle>(), txn);
    private static final Kind TAKE_MULTIPLE = txn -> new TakeMultipleWatcher(
            10, Long.MAX_VALUE, 0, 0, new HashSet<EntryHandle>(), txn);

    /** Holds the completion inside the transaction's monitor until released. */
    private static final class Gate implements Transactable {
        final CountDownLatch reached = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);

        private void hold() {
            reached.countDown();
            try {
                if (!release.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                    throw new AssertionError("gate never released");
                }
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        }

        public int prepare(TransactableMgr mgr, OutriggerServerImpl space) {
            hold();
            return TransactionConstants.NOTCHANGED;
        }

        public void abort(TransactableMgr mgr, OutriggerServerImpl space) {
            hold();
        }

        public void commit(TransactableMgr mgr, OutriggerServerImpl space) {
        }
    }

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

    private static void set(Object target, String field, Object value) throws Exception {
        Field f = OutriggerServerImpl.class.getDeclaredField(field);
        f.setAccessible(true);
        f.set(target, value);
    }

    /** One transaction, one entry, and one watcher under the transaction. */
    private static final class Rig {
        final OutriggerServerImpl space;
        final TransactionManager mgr = manager();
        final Txn txn;
        final Gate gate = new Gate();
        final QueryWatcher watcher;
        final EntryHandle handle;

        Rig(Kind kind) throws Exception {
            space = stubServer();
            EntryHolderSet contents = new EntryHolderSet(space);
            TxnTable txns = new TxnTable(null);
            set(space, "contents", contents);
            set(space, "txnTable", txns);
            txn = txns.put(new ServerTransaction(mgr, 1L));
            EntryRep rep = new EntryRep(new Item("x"));
            handle = put(contents.holderFor(rep), rep);
            watcher = kind.watcher(txn);
            new TransitionWatchers(space).add(watcher, rep);
            synchronized (txn) {
                txn.add(gate);
                txn.add((Transactable) watcher);
            }
        }

        EntryTransition written() {
            return new EntryTransition(handle, null, true, true, true);
        }
    }

    private static Thread start(String name, final CompletableFuture<Void> done,
            final Callable work) {
        Thread t = new Thread(() -> {
            try {
                work.call();
                done.complete(null);
            } catch (Throwable e) {
                done.completeExceptionally(e);
            }
        }, name);
        t.setDaemon(true);
        t.start();
        return t;
    }

    private interface Callable {
        void call() throws Exception;
    }

    private static void completionAndCapture(Kind kind, Completion completion, boolean catchUp)
            throws Exception {
        final Rig rig = new Rig(kind);
        final CompletableFuture<Void> completed = new CompletableFuture<Void>();
        final CompletableFuture<Void> captured = new CompletableFuture<Void>();
        Thread completing = start("completion", completed,
                () -> completion.complete(rig.space, rig.mgr, 1L));
        assertTrue("the completion never reached the transaction's participants",
                rig.gate.reached.await(WAIT_SECONDS, TimeUnit.SECONDS));

        Thread capturing = start("capture", captured, () -> {
            if (catchUp) {
                rig.watcher.catchUp(rig.written(), System.currentTimeMillis());
            } else {
                rig.watcher.process(rig.written(), System.currentTimeMillis());
            }
        });
        awaitEndOrBlockedBy(capturing, completing);
        rig.gate.release.countDown();

        completing.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
        capturing.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
        if (completing.isAlive() || capturing.isAlive()) {
            fail("deadlock: " + describe(completing) + "; " + describe(capturing));
        }
        completed.getNow(null);
        captured.getNow(null);
        assertTrue("the watcher was not told", rig.watcher.isResolved());
        assertTrue("the query was not ended by the completion",
                thrown(rig.watcher) instanceof TransactionException);
        assertFalse("an entry was captured under a completing transaction",
                rig.handle.knownMgr(rig.txn));
    }

    private static Throwable thrown(QueryWatcher watcher) {
        return watcher instanceof TakeMultipleWatcher
                ? ((TakeMultipleWatcher) watcher).resolvedWithThrowable()
                : ((SingletonQueryWatcher) watcher).resolvedWithThrowable();
    }

    private static void awaitEndOrBlockedBy(Thread thread, Thread owner)
            throws InterruptedException {
        ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (thread.isAlive()) {
            ThreadInfo info = threads.getThreadInfo(thread.getId());
            if (info != null && info.getThreadState() == Thread.State.BLOCKED
                    && info.getLockOwnerId() == owner.getId()) {
                return;
            }
            if (System.nanoTime() > end) {
                fail("the capture neither ended nor waited for the completion: "
                        + describe(thread));
            }
            Thread.sleep(5);
        }
    }

    private static String describe(Thread thread) {
        ThreadInfo info = ManagementFactory.getThreadMXBean()
                .getThreadInfo(thread.getId(), Integer.MAX_VALUE);
        if (info == null) {
            return thread.getName() + " ended";
        }
        StringBuilder s = new StringBuilder(thread.getName())
                .append(' ').append(info.getThreadState())
                .append(" on ").append(info.getLockName())
                .append(" held by ").append(info.getLockOwnerName());
        for (StackTraceElement frame : info.getStackTrace()) {
            s.append("\n    at ").append(frame);
        }
        return s.toString();
    }

    /** The control for the tests below: this capture does happen, and shows on the entry. */
    @Test
    public void aCaptureUnderAnActiveTransactionIsRecordedOnTheEntry() throws Exception {
        Rig rig = new Rig(TAKE);
        rig.watcher.process(rig.written(), System.currentTimeMillis());
        assertTrue(rig.watcher.isResolved());
        assertTrue(rig.handle.knownMgr(rig.txn));
    }

    @Test
    public void abortDuringATake() throws Exception {
        completionAndCapture(TAKE, ABORT, false);
    }

    @Test
    public void abortDuringARead() throws Exception {
        completionAndCapture(READ, ABORT, false);
    }

    @Test
    public void abortDuringATakeOfTheBacklog() throws Exception {
        completionAndCapture(TAKE, ABORT, true);
    }

    @Test
    public void abortDuringATakeIfExists() throws Exception {
        completionAndCapture(TAKE_IF_EXISTS, ABORT, false);
    }

    @Test
    public void abortDuringAReadIfExists() throws Exception {
        completionAndCapture(READ_IF_EXISTS, ABORT, false);
    }

    @Test
    public void abortDuringATakeMultiple() throws Exception {
        completionAndCapture(TAKE_MULTIPLE, ABORT, false);
    }

    @Test
    public void prepareDuringATake() throws Exception {
        completionAndCapture(TAKE, PREPARE, false);
    }

    @Test
    public void prepareAndCommitDuringATake() throws Exception {
        completionAndCapture(TAKE, PREPARE_AND_COMMIT, false);
    }

    /**
     * The refused operation's {@code allowStateChange} counts too: it runs in a
     * finally block, under the watcher's monitor, after the refusal.
     */
    @Test
    public void aRefusedOperationNeverWaitsForTheTransactionsMonitor() throws Exception {
        final Txn txn = new Txn(1L);
        Field state = Txn.class.getDeclaredField("state");
        state.setAccessible(true);
        state.setInt(txn, TransactionConstants.ACTIVE);
        txn.makeInactive();

        final CompletableFuture<Void> done = new CompletableFuture<Void>();
        synchronized (txn) {
            Thread late = start("late operation", done, () -> {
                try {
                    txn.ensureActive();
                    throw new AssertionError("an operation started on an inactive transaction");
                } catch (CannotJoinException expected) {
                } finally {
                    txn.allowStateChange();
                }
            });
            late.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
            assertFalse("the refused operation waited: " + describe(late), late.isAlive());
        }
        assertNull(done.getNow(null));
    }
    /**
     * Waking a waiting state change takes the transaction's monitor. The hold
     * must still count until that monitor is had: released sooner, the state
     * change could go on to the transaction's participants while this thread,
     * perhaps under a watcher's monitor, still waits for the transaction's.
     */
    @Test
    public void aHoldCountsUntilItsReleaseHasTheTransactionsMonitor() throws Exception {
        final Txn txn = new Txn(1L);
        Field state = Txn.class.getDeclaredField("state");
        state.setAccessible(true);
        state.setInt(txn, TransactionConstants.ACTIVE);
        final Field holds = Txn.class.getDeclaredField("stateReaders");
        holds.setAccessible(true);

        final CountDownLatch held = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CompletableFuture<Void> operated = new CompletableFuture<Void>();
        Thread operation = start("operation", operated, () -> {
            txn.ensureActive();
            held.countDown();
            release.await(WAIT_SECONDS, TimeUnit.SECONDS);
            txn.allowStateChange();
        });
        assertTrue(held.await(WAIT_SECONDS, TimeUnit.SECONDS));
        final CompletableFuture<Void> changed = new CompletableFuture<Void>();
        Thread change = start("state change", changed, txn::makeInactive);
        final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (change.getState() != Thread.State.WAITING) {
            assertTrue("makeInactive did not wait", System.nanoTime() < end);
            Thread.sleep(5);
        }

        synchronized (txn) {
            release.countDown();
            awaitEndOrBlockedBy(operation, Thread.currentThread());
            assertTrue("the release did not need the monitor", operation.isAlive());
            assertEquals("the hold was given up before the monitor was had",
                    1, holds.getInt(txn));
        }
        operation.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
        change.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
        assertFalse(describe(operation), operation.isAlive());
        assertFalse(describe(change), change.isAlive());
        operated.getNow(null);
        changed.getNow(null);
    }
}
