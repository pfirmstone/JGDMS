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

import static org.apache.river.outrigger.EntryRepMalformedBodyRegressionTest.newHolder;
import static org.apache.river.outrigger.EntryRepMalformedBodyRegressionTest.put;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.junit.Test;

import net.jini.core.entry.Entry;

import org.apache.river.outrigger.proxy.EntryRep;
import org.apache.river.outrigger.proxy.FilterEnvelope;

import au.net.zeus.jgdms.cel.authoring.CelEncoder;
import au.net.zeus.jgdms.cel.authoring.CelRecordBuilder;
import au.net.zeus.jgdms.cel.authoring.CelTextParser;
import au.net.zeus.jgdms.cel.verifier.DerSchemaChainView;
import au.net.zeus.jgdms.cel.verifier.SchemaView;
import au.net.zeus.jgdms.der.entry.EntryRepV2Codec;

/**
 * A client's filter runs without the entry's lock (RL-JGDMS-0325). The lock is taken
 * only to decide: the filter never runs on an entry the client cannot see, and an
 * entry is never read or taken unless it passed and is still available.
 *
 * <p>Each "the lock is held elsewhere" test holds the handle's monitor in the test
 * thread, so a filter evaluated under that lock can neither finish nor be counted.
 *
 * <p>Runtime tier: fast.
 */
public class FilterOutsideEntryLockTest {

    public static class Item implements Entry {
        public String name;
        public Item() {}
        public Item(String name) { this.name = name; }
    }

    /** How long a capture that must not block is given. */
    private static final long WAIT_SECONDS = 10;

    private static final FilterSet WANTED = wanted();

    private static FilterSet wanted() {
        try {
            EntryRep template = new EntryRep(new Item());
            SchemaView schema = new DerSchemaChainView(
                    EntryRepV2Codec.decodeEntrySchemaChain(template.bodyBytes()).chain());
            byte[] envelope = FilterEnvelope.encode(CelEncoder.encode(CelRecordBuilder.predicate(
                    CelTextParser.parse("name == \"wanted\"", schema))));
            return FilterSet.of(FilterAdmission.admit(envelope, template));
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    /** One entry filed in its own holder, and the bookkeeping a capture writes. */
    private static final class Filed {
        final EntryHolder holder;
        final EntryHandle handle;
        final Set<Object> conflicts = new HashSet<Object>();
        final Set<net.jini.id.Uuid> locked = new HashSet<net.jini.id.Uuid>();
        final Set<EntryHandle> removing = new HashSet<EntryHandle>();

        Filed(String name) throws Exception {
            holder = newHolder();
            handle = put(holder, new EntryRep(new Item(name)));
        }

        boolean capture(TransactableMgr txn, boolean take) {
            return holder.attemptCapture(handle, txn, take, conflicts, locked, removing,
                    System.currentTimeMillis(), WANTED, null) == EntryHolder.Capture.CAPTURED;
        }

        CompletableFuture<Boolean> captureElsewhere(final TransactableMgr txn, final boolean take) {
            final CompletableFuture<Boolean> result = new CompletableFuture<Boolean>();
            Thread t = new Thread(() -> {
                try {
                    result.complete(capture(txn, take));
                } catch (Throwable e) {
                    result.completeExceptionally(e);
                }
            }, "capture");
            t.setDaemon(true);
            t.start();
            return result;
        }

        boolean provisionallyRemoved() {
            synchronized (handle) {
                return handle.isProvisionallyRemoved();
            }
        }
    }

    /** A transaction that operations may run under; {@code Txn(long)} alone is not active. */
    private static Txn activeTxn() throws Exception {
        Txn txn = new Txn(1L);
        java.lang.reflect.Field state = Txn.class.getDeclaredField("state");
        state.setAccessible(true);
        state.setInt(txn, net.jini.core.transaction.server.TransactionConstants.ACTIVE);
        return txn;
    }

    private static long evaluated() {
        return FilterAdmission.EVALUATED.get();
    }

    private static void awaitEvaluation(long before) throws InterruptedException {
        final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (evaluated() == before) {
            if (System.nanoTime() > end) {
                fail("the filter was not evaluated while the entry's lock was held elsewhere");
            }
            Thread.sleep(5);
        }
    }

    private static boolean result(CompletableFuture<Boolean> capture) throws Exception {
        try {
            return capture.get(WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            throw new AssertionError("capture waited for the entry's lock");
        }
    }

    @Test
    public void aRejectedEntryIsDecidedWithoutItsLock() throws Exception {
        Filed filed = new Filed("other");
        synchronized (filed.handle) {
            assertFalse(result(filed.captureElsewhere(null, true)));
        }
        assertFalse(filed.provisionallyRemoved());
    }

    @Test
    public void aPassingEntryIsEvaluatedFirstAndThenTakenUnderItsLock() throws Exception {
        Filed filed = new Filed("wanted");
        CompletableFuture<Boolean> capture;
        synchronized (filed.handle) {
            long before = evaluated();
            capture = filed.captureElsewhere(null, true);
            awaitEvaluation(before);
            assertFalse("taking still needs the lock", capture.isDone());
        }
        assertTrue(result(capture));
        assertTrue(filed.provisionallyRemoved());
    }

    @Test
    public void anEntryTakenWhileItsFilterRanIsNotTakenAgain() throws Exception {
        Filed filed = new Filed("wanted");
        CompletableFuture<Boolean> capture;
        synchronized (filed.handle) {
            long before = evaluated();
            capture = filed.captureElsewhere(null, true);
            awaitEvaluation(before);
            filed.handle.provisionallyRemove();
        }
        assertFalse(result(capture));
        assertTrue(filed.removing.contains(filed.handle));
    }

    @Test
    public void anEntryLockedByATransactionWhileItsFilterRanIsReportedAsAConflict() throws Exception {
        Filed filed = new Filed("wanted");
        Txn other = new Txn(1L);
        CompletableFuture<Boolean> capture;
        synchronized (filed.handle) {
            long before = evaluated();
            capture = filed.captureElsewhere(null, true);
            awaitEvaluation(before);
            filed.handle.add(other, TransactableMgr.TAKE, filed.holder);
        }
        assertFalse(result(capture));
        assertTrue(filed.locked.contains(filed.handle.rep().id()));
        assertTrue(filed.conflicts.contains(other));
    }

    @Test
    public void theFilterNeverRunsOnAnEntryTheClientCannotSee() throws Exception {
        Filed filed = new Filed("wanted");
        synchronized (filed.handle) {
            filed.handle.add(new Txn(1L), TransactableMgr.TAKE, filed.holder);
        }
        long before = evaluated();
        assertFalse(filed.capture(null, false));
        assertEquals(before, evaluated());
        assertTrue(filed.locked.contains(filed.handle.rep().id()));
    }

    @Test
    public void theFilterNeverRunsOnAnEntryBeingRemoved() throws Exception {
        Filed filed = new Filed("wanted");
        synchronized (filed.handle) {
            filed.handle.provisionallyRemove();
        }
        long before = evaluated();
        assertFalse(filed.capture(null, true));
        assertEquals(before, evaluated());
        assertTrue(filed.removing.contains(filed.handle));
    }

    @Test
    public void aTransactionStillSeesItsOwnLockedEntryThroughTheFilter() throws Exception {
        Txn mine = activeTxn();
        Filed passing = new Filed("wanted");
        synchronized (passing.handle) {
            passing.handle.add(mine, TransactableMgr.READ, passing.holder);
        }
        assertTrue(passing.capture(mine, false));

        Filed rejected = new Filed("other");
        synchronized (rejected.handle) {
            rejected.handle.add(mine, TransactableMgr.READ, rejected.holder);
        }
        long before = evaluated();
        assertFalse(rejected.capture(mine, false));
        assertEquals(before + 1, evaluated());
        assertTrue(rejected.conflicts.isEmpty());
    }

    /** INV-2 at the point of capture: without a verdict nothing is read or taken. */
    @Test
    public void anAvailableEntryIsNotCapturedWithoutAVerdict() throws Exception {
        Filed filed = new Filed("wanted");
        assertEquals(EntryHolder.Capture.NEEDS_VERDICT,
                filed.holder.confirmAvailability(filed.handle.rep(), filed.handle, null, true,
                        System.currentTimeMillis(), filed.conflicts, filed.locked,
                        filed.removing, false));
        assertFalse(filed.provisionallyRemoved());
    }

    /** A holder whose server records transitions, so transactions can complete. */
    private static final class Transacted {
        final OutriggerServerImpl server;
        final EntryHolder holder;

        Transacted() throws Exception {
            server = EntryRepMalformedBodyRegressionTest.stubServer();
            java.lang.reflect.Field journal =
                    OutriggerServerImpl.class.getDeclaredField("operationJournal");
            journal.setAccessible(true);
            journal.set(server, new OperationJournal(new TransitionWatchers(server)));
            holder = new EntryHolder(server,
                    new java.util.concurrent.ConcurrentHashMap<net.jini.id.Uuid, EntryHandle>());
        }

        EntryHandle write(String name, TransactableMgr txn) throws Exception {
            EntryRep rep = new EntryRep(new Item(name));
            rep.pickID();
            rep.setExpiration(Long.MAX_VALUE);
            EntryHandle handle = holder.newEntryHandle(rep, txn);
            holder.add(handle, txn);
            return handle;
        }

        boolean read(EntryHandle handle) {
            return holder.attemptCapture(handle, null, false, null, null, null,
                    System.currentTimeMillis(), WANTED, null) == EntryHolder.Capture.CAPTURED;
        }
    }

    @Test
    public void anEntryWrittenUnderATransactionIsFilteredOnlyOnceItCommits() throws Exception {
        Transacted space = new Transacted();
        Txn writer = activeTxn();
        EntryHandle handle = space.write("wanted", writer);
        assertFalse(handle.visibleToAll());
        long before = evaluated();
        assertFalse(space.read(handle));
        assertEquals(before, evaluated());

        handle.commit(writer, space.server);
        assertTrue(handle.visibleToAll());
        assertTrue(space.read(handle));
        assertEquals(before + 1, evaluated());
    }

    @Test
    public void anAbortedWriteNeverBecomesVisible() throws Exception {
        Transacted space = new Transacted();
        Txn writer = activeTxn();
        EntryHandle handle = space.write("wanted", writer);
        handle.abort(writer, space.server);
        assertTrue(handle.removed());
        assertFalse(handle.visibleToAll());
    }

    @Test
    public void aLockOrRemovalHidesTheEntryUntilItIsReleased() throws Exception {
        Transacted space = new Transacted();
        EntryHandle handle = space.write("wanted", null);
        assertTrue(handle.visibleToAll());

        Txn reader = activeTxn();
        synchronized (handle) {
            handle.add(reader, TransactableMgr.READ, space.holder);
        }
        assertFalse(handle.visibleToAll());
        handle.prepare(reader, space.server);
        assertTrue(handle.visibleToAll());

        synchronized (handle) {
            handle.provisionallyRemove();
        }
        assertFalse(handle.visibleToAll());
        space.holder.remove(handle, false);
        assertFalse(handle.visibleToAll());
    }

    // Added by the blind review of 2026-12-13 (REVIEW.md, findings F3 and F4).

    /** A capture on its own thread, whose thread the test can look at. */
    private static final class Capturing {
        final Thread thread;
        final CompletableFuture<Boolean> result = new CompletableFuture<Boolean>();
        /** What the capture answered, once <code>result</code> is complete. */
        volatile EntryHolder.Capture capture;

        Capturing(final Filed filed, final TransactableMgr txn, final boolean take, final long now) {
            thread = new Thread(() -> {
                try {
                    capture = filed.holder.attemptCapture(filed.handle, txn, take,
                            filed.conflicts, filed.locked, filed.removing, now, WANTED, null);
                    result.complete(capture == EntryHolder.Capture.CAPTURED);
                } catch (Throwable e) {
                    result.completeExceptionally(e);
                }
            }, "capture");
            thread.setDaemon(true);
            thread.start();
        }

        /**
         * Wait until the capture is blocked entering a monitor directly in the named
         * {@code EntryHolder} method. The top stack frame is what places it: the thread
         * state alone does not say which monitor it waits for.
         */
        void awaitBlockedIn(String method) throws InterruptedException {
            final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
            while (true) {
                if (thread.getState() == Thread.State.BLOCKED) {
                    final StackTraceElement[] stack = thread.getStackTrace();
                    if (stack.length > 0
                            && stack[0].getClassName().equals(EntryHolder.class.getName())
                            && stack[0].getMethodName().equals(method)) {
                        return;
                    }
                }
                if (System.nanoTime() > end) {
                    fail("the capture did not reach the entry's lock in EntryHolder." + method);
                }
                Thread.sleep(5);
            }
        }
    }

    private static boolean within(CompletableFuture<Boolean> capture, String waitedFor)
            throws Exception {
        try {
            return capture.get(WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            throw new AssertionError("capture waited for " + waitedFor);
        }
    }

    /**
     * INV-2 where the first look and the locked check disagree. The entry is not seen at
     * the first look, because its lease has run out, and is available at the locked
     * check, because the lease was renewed in between. It must be filtered before it is
     * taken.
     */
    @Test
    public void anEntryThatBecomesAvailableAfterTheFirstLookIsNotTakenUnfiltered()
            throws Exception {
        Filed filed = new Filed("other");
        final long now = System.currentTimeMillis();
        filed.handle.rep().setExpiration(now);
        final long before = evaluated();
        Capturing capturing;
        synchronized (filed.handle) {
            capturing = new Capturing(filed, null, true, now);
            capturing.awaitBlockedIn("confirmAvailability");
            assertEquals("an expired entry is not filtered", before, evaluated());
            filed.handle.rep().setExpiration(Long.MAX_VALUE);
        }
        assertFalse(within(capturing.result, "an entry lock nobody holds"));
        assertEquals(EntryHolder.Capture.REJECTED, capturing.capture);
        assertEquals(before + 1, evaluated());
        assertFalse(filed.provisionallyRemoved());
    }

    /** The same second look, for an entry the filter passes: it is taken. */
    @Test
    public void anEntryThatBecomesAvailableAfterTheFirstLookIsFilteredAndThenTaken()
            throws Exception {
        Filed filed = new Filed("wanted");
        final long now = System.currentTimeMillis();
        filed.handle.rep().setExpiration(now);
        final long before = evaluated();
        Capturing capturing;
        synchronized (filed.handle) {
            capturing = new Capturing(filed, null, true, now);
            capturing.awaitBlockedIn("confirmAvailability");
            filed.handle.rep().setExpiration(Long.MAX_VALUE);
        }
        assertTrue(within(capturing.result, "an entry lock nobody holds"));
        assertEquals(before + 1, evaluated());
        assertTrue(filed.provisionallyRemoved());
    }

    /**
     * INV-1 for an entry removed outright, as a cancelled or expired lease removes it:
     * no provisional removal comes first, so {@code EntryHandle.remove} alone hides it.
     */
    @Test
    public void theFilterNeverRunsOnAnEntryRemovedOutright() throws Exception {
        Transacted space = new Transacted();
        EntryHandle handle = space.write("wanted", null);
        assertTrue(handle.visibleToAll());
        space.holder.remove(handle, false);
        assertFalse(handle.visibleToAll());
        long before = evaluated();
        assertFalse(space.read(handle));
        assertEquals(before, evaluated());
    }

    /**
     * The transaction is held active from before the first look to after capture, so it
     * cannot complete while its filter runs: a completion that slipped in could deadlock
     * with a query watcher making the capture. The capture is stopped at the first look,
     * which is before the filter and before the locked check.
     */
    @Test
    public void aTransactionCannotCompleteWhileItsCaptureIsFiltering() throws Exception {
        final Txn mine = activeTxn();
        Filed filed = new Filed("wanted");
        synchronized (filed.handle) {
            // Read locked by another transaction: readable, but not visible to all, so
            // the first look takes the handle's lock and the test can hold it there.
            filed.handle.add(new Txn(2L), TransactableMgr.READ, filed.holder);
        }
        final Thread completing = new Thread(mine::makeInactive, "completing");
        completing.setDaemon(true);
        final Capturing capturing;
        synchronized (filed.handle) {
            capturing = new Capturing(filed, mine, false, System.currentTimeMillis());
            capturing.awaitBlockedIn("maySee");
            completing.start();
            completing.join(500);
            assertTrue("the transaction completed while its operation was under way",
                    completing.isAlive());
        }
        // The counter is shared by the whole VM: a capture left running would be counted
        // in the next test.
        assertTrue(within(capturing.result, "an entry lock nobody holds"));
    }
}
