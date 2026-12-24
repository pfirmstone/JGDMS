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
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Test;

import net.jini.core.entry.Entry;
import net.jini.core.transaction.Transaction;
import net.jini.core.transaction.server.ServerTransaction;
import net.jini.core.transaction.server.TransactionManager;
import net.jini.id.Uuid;
import net.jini.id.UuidFactory;

import org.apache.river.outrigger.proxy.EntryRep;
import org.apache.river.outrigger.proxy.FilterEnvelope;

import au.net.zeus.jgdms.cel.authoring.CelEncoder;
import au.net.zeus.jgdms.cel.authoring.CelRecordBuilder;
import au.net.zeus.jgdms.cel.authoring.CelTextParser;
import au.net.zeus.jgdms.cel.verifier.DerSchemaChainView;
import au.net.zeus.jgdms.cel.verifier.SchemaView;
import au.net.zeus.jgdms.der.entry.EntryRepV2Codec;

/**
 * A filtered ifExists query does not wait for an entry its filter has rejected
 * (CL-UPMERGE-0011). An entry's content does not change, so such an entry can
 * never satisfy the query, and the query answers "nothing matches" once no other
 * entry may.
 *
 * <p>The query tests make the real call, while the only entry is written under a
 * transaction and so cannot yet be seen or filtered.
 *
 * <p>Runtime tier: fast.
 */
public class FilteredIfExistsTest {

    public static class Item implements Entry {
        public String name;
        public Item() {}
        public Item(String name) { this.name = name; }
    }

    private static final long WAIT_SECONDS = 10;

    /** A query left waiting for a rejected entry lasts this long. */
    private static final long QUERY_MILLIS = 5000;

    private static final long WRITER = 1L;
    private static final long OTHER_WRITER = 2L;
    private static final long READER = 3L;

    private final TransactionManager mgr = manager();
    private OutriggerServerImpl space;
    private OperationJournal journal;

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

    private static void set(Object target, String name, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static Object get(Object target, String name) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    /** A server with the parts a query, a write and a transaction's completion use. */
    private OutriggerServerImpl space() throws Exception {
        if (space != null) {
            return space;
        }
        space = stubServer();
        set(space, "contents", new EntryHolderSet(space));
        TransitionWatchers templates = new TransitionWatchers(space);
        set(space, "templates", templates);
        journal = new OperationJournal(templates);
        journal.setDaemon(true);
        set(space, "operationJournal", journal);
        set(space, "types", new TypeTree());
        set(space, "typeHashes", new HashMap<String, Long>());
        set(space, "txnTable", new TxnTable(null));
        // Accepts requests to monitor a conflicting transaction; nothing runs them.
        Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
        uf.setAccessible(true);
        Object unsafe = uf.get(null);
        Object monitor = unsafe.getClass().getMethod("allocateInstance", Class.class)
                .invoke(unsafe, TxnMonitor.class);
        set(monitor, "pending", new LinkedList<Object>());
        set(space, "txnMonitor", monitor);
        journal.start();
        return space;
    }

    @After
    public void stopJournal() throws Exception {
        if (journal != null) {
            journal.terminate();
            journal.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
        }
    }

    private Transaction transaction(long id) throws Exception {
        ServerTransaction tr = new ServerTransaction(mgr, id);
        ((TxnTable) get(space(), "txnTable")).put(tr);
        return tr;
    }

    private Txn txn(long id) throws Exception {
        return ((TxnTable) get(space(), "txnTable")).get(mgr, id);
    }

    /** Write as the server's write does, less the lease and the log. */
    private EntryHandle write(String name, Txn txn) throws Exception {
        EntryRep rep = new EntryRep(new Item(name));
        rep.pickID();
        rep.setExpiration(Long.MAX_VALUE);
        EntryHolder holder = ((EntryHolderSet) get(space(), "contents")).holderFor(rep);
        EntryHandle handle = holder.newEntryHandle(rep, txn);
        synchronized (handle) {
            ((TypeTree) get(space(), "types")).addTypes(rep);
            holder.add(handle, txn);
            space().recordTransition(new EntryTransition(handle, txn, true, true, true));
        }
        return handle;
    }

    private static byte[] wantedOnly() throws Exception {
        EntryRep template = new EntryRep(new Item());
        SchemaView schema = new DerSchemaChainView(
                EntryRepV2Codec.decodeEntrySchemaChain(template.bodyBytes()).chain());
        return FilterEnvelope.encode(CelEncoder.encode(CelRecordBuilder.predicate(
                CelTextParser.parse("name == \"wanted\"", schema))));
    }

    private static FilterSet wanted() throws Exception {
        return FilterSet.of(FilterAdmission.admit(wantedOnly(), new EntryRep(new Item())));
    }

    /** A filtered ifExists call on its own thread. */
    private final class Query {
        final CompletableFuture<Object> result = new CompletableFuture<Object>();
        final Thread thread;
        final long started = System.nanoTime();

        Query(final boolean take, final Transaction under) throws Exception {
            final OutriggerServerImpl server = space();
            final EntryRep template = new EntryRep(new Item());
            final byte[] filter = wantedOnly();
            thread = new Thread(() -> {
                try {
                    result.complete(take
                            ? server.takeIfExists(template, under, QUERY_MILLIS, null, filter)
                            : server.readIfExists(template, under, QUERY_MILLIS, null, filter));
                } catch (Throwable e) {
                    result.completeExceptionally(e);
                }
            }, "query");
            thread.setDaemon(true);
            thread.start();
        }

        /** Wait until the initial search and the backlog are done and it blocks. */
        Query awaitBlocked() throws Exception {
            final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
            while (true) {
                for (StackTraceElement frame : thread.getStackTrace()) {
                    if (frame.getMethodName().equals("waitOnResolution")) {
                        return this;
                    }
                }
                if (!thread.isAlive() || System.nanoTime() > end) {
                    fail("the query never blocked: " + result.getNow("no result"));
                }
                Thread.sleep(5);
            }
        }

        Object answer() throws Exception {
            return result.get(WAIT_SECONDS, TimeUnit.SECONDS);
        }

        void assertNothingMatches() throws Exception {
            final Object answer = answer();
            final long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            assertNull("after " + millis + " ms", answer);
            assertTrue("answered only when it timed out", millis < QUERY_MILLIS);
        }
    }

    private void theOnlyEntryFails(boolean take, boolean underTxn) throws Exception {
        final Transaction reader = underTxn ? transaction(READER) : null;
        transaction(WRITER);
        write("other", txn(WRITER));
        final Query query = new Query(take, reader).awaitBlocked();
        space().prepareAndCommit(mgr, WRITER);
        query.assertNothingMatches();
    }

    private void theOnlyEntryPasses(boolean take, boolean underTxn) throws Exception {
        final Transaction reader = underTxn ? transaction(READER) : null;
        transaction(WRITER);
        final EntryHandle handle = write("wanted", txn(WRITER));
        final Query query = new Query(take, reader).awaitBlocked();
        space().prepareAndCommit(mgr, WRITER);
        assertEquals(handle.rep(), query.answer());
    }

    @Test
    public void takeIfExistsDoesNotWaitForARejectedEntry() throws Exception {
        theOnlyEntryFails(true, false);
    }

    @Test
    public void readIfExistsDoesNotWaitForARejectedEntry() throws Exception {
        theOnlyEntryFails(false, false);
    }

    @Test
    public void takeIfExistsUnderATransactionDoesNotWaitForARejectedEntry() throws Exception {
        theOnlyEntryFails(true, true);
    }

    @Test
    public void readIfExistsUnderATransactionDoesNotWaitForARejectedEntry() throws Exception {
        theOnlyEntryFails(false, true);
    }

    @Test
    public void takeIfExistsStillGetsAPassingEntry() throws Exception {
        theOnlyEntryPasses(true, false);
    }

    @Test
    public void readIfExistsStillGetsAPassingEntry() throws Exception {
        theOnlyEntryPasses(false, false);
    }

    @Test
    public void takeIfExistsUnderATransactionStillGetsAPassingEntry() throws Exception {
        theOnlyEntryPasses(true, true);
    }

    @Test
    public void readIfExistsUnderATransactionStillGetsAPassingEntry() throws Exception {
        theOnlyEntryPasses(false, true);
    }

    /** A rejected entry written while the query waits for another does not hold it. */
    @Test
    public void aRejectedEntryWrittenWhileTheQueryWaitsDoesNotHoldIt() throws Exception {
        final Transaction reader = transaction(READER);
        transaction(WRITER);
        write("wanted", txn(WRITER));
        final Query query = new Query(true, reader).awaitBlocked();
        write("other", null);
        space().abort(mgr, WRITER);
        query.assertNothingMatches();
    }

    /** Rejecting one entry does not end the wait for another that may yet match. */
    @Test
    public void rejectingOneEntryLeavesTheQueryWaitingForAnother() throws Exception {
        transaction(WRITER);
        transaction(OTHER_WRITER);
        write("other", txn(WRITER));
        final EntryHandle wanted = write("wanted", txn(OTHER_WRITER));
        final Query query = new Query(true, null).awaitBlocked();
        space().prepareAndCommit(mgr, WRITER);
        query.thread.join(500);
        assertFalse("answered while a matching entry was still locked", query.result.isDone());
        space().prepareAndCommit(mgr, OTHER_WRITER);
        assertEquals(wanted.rep(), query.answer());
    }

    /* The journal thread may give a watcher a later transition before the query
     * thread has given it an earlier one from the backlog. These drive a watcher
     * in that order, and through the backlog.
     */

    /** A transactional query watcher and the set it was given. */
    private interface Kind {
        SingletonQueryWatcher watcher(Set<Uuid> locked, Txn txn);
    }

    private static final Kind[] KINDS = {
        (locked, txn) -> new TakeIfExistsWatcher(
                Long.MAX_VALUE, 0, 0, locked, new HashSet<EntryHandle>(), null),
        (locked, txn) -> new ReadIfExistsWatcher(Long.MAX_VALUE, 0, 0, locked),
        (locked, txn) -> new TransactableReadIfExistsWatcher(
                Long.MAX_VALUE, 0, 0, locked, new HashSet<EntryHandle>(), txn),
    };

    private static void assertResolvedWithNothing(SingletonQueryWatcher watcher) {
        final String kind = watcher.getClass().getSimpleName();
        assertTrue(kind + " still waits", watcher.isResolved());
        assertNull(kind, watcher.resolvedWithEntry());
        assertTrue(kind, ((IfExistsWatcher) watcher).isLockedEntrySetEmpty());
    }

    @Test
    public void anEntryRejectedFromTheBacklogIsNoLongerWaitedFor() throws Exception {
        transaction(READER);
        final EntryHandle handle = write("other", null);
        final long now = System.currentTimeMillis();
        for (Kind kind : KINDS) {
            // As the initial search leaves it: it found the entry locked.
            final Set<Uuid> locked = new HashSet<Uuid>();
            locked.add(handle.rep().id());
            final SingletonQueryWatcher watcher = kind.watcher(locked, txn(READER));
            watcher.setFilters(wanted());
            new TransitionWatchers(space()).add(watcher, handle.rep());

            watcher.catchUp(new EntryTransition(handle, null, true, true, true), now);
            ((IfExistsWatcher) watcher).caughtUp();
            assertResolvedWithNothing(watcher);
        }
    }

    /** Rejecting an entry does not end a query whose backlog is still to come. */
    @Test
    public void aRejectionBeforeTheBacklogIsDoneDoesNotEndTheQuery() throws Exception {
        transaction(READER);
        final long now = System.currentTimeMillis();
        for (Kind kind : KINDS) {
            final EntryHandle rejected = write("other", null);
            final EntryHandle wanted = write("wanted", null);
            final SingletonQueryWatcher watcher =
                    kind.watcher(new HashSet<Uuid>(), txn(READER));
            watcher.setFilters(wanted());
            new TransitionWatchers(space()).add(watcher, rejected.rep());

            watcher.process(new EntryTransition(rejected, null, true, true, true), now);
            watcher.catchUp(new EntryTransition(wanted, null, true, true, true), now);
            final String name = watcher.getClass().getSimpleName();
            assertTrue(name, watcher.isResolved());
            assertEquals(name, wanted, watcher.resolvedWithEntry());
        }
    }

    /**
     * An entry that is locked when the watcher comes to capture it is not a
     * rejected one: the query waits, and gets it when the lock goes.
     */
    @Test
    public void anEntryLockedAtCaptureIsStillWaitedFor() throws Exception {
        transaction(READER);
        transaction(WRITER);
        final Txn other = txn(WRITER);
        final long now = System.currentTimeMillis();
        // The non-transactional readIfExists does not capture.
        for (Kind kind : new Kind[] {KINDS[0], KINDS[2]}) {
            for (boolean backlog : new boolean[] {false, true}) {
                final EntryHandle handle = write("wanted", null);
                synchronized (handle) {
                    handle.add(other, TransactableMgr.TAKE, ((EntryHolderSet)
                            get(space(), "contents")).holderFor(handle.rep()));
                }
                final SingletonQueryWatcher watcher =
                        kind.watcher(new HashSet<Uuid>(), txn(READER));
                watcher.setFilters(wanted());
                new TransitionWatchers(space()).add(watcher, handle.rep());
                final String name = watcher.getClass().getSimpleName()
                        + (backlog ? " from the backlog" : "");

                final EntryTransition written =
                        new EntryTransition(handle, null, true, true, true);
                if (backlog) {
                    watcher.catchUp(written, now);
                } else {
                    watcher.process(written, now);
                }
                ((IfExistsWatcher) watcher).caughtUp();
                assertFalse(name + " gave up", watcher.isResolved());

                handle.abort(other, space());
                watcher.process(new EntryTransition(handle, null, true, true, false), now);
                assertEquals(name, handle, watcher.resolvedWithEntry());
            }
        }
    }

    /** So that the set of rejections does not outgrow the space. */
    @Test
    public void aRejectionIsForgottenOnceTheEntryIsGone() {
        final LockedEntries locked = new LockedEntries(new HashSet<Uuid>());
        final Uuid id = UuidFactory.generate();
        locked.reject(id);
        assertFalse(locked.add(id));
        locked.remove(id);
        assertTrue(locked.add(id));
    }

    @Test
    public void anEarlierTransitionDoesNotBringBackARejectedEntry() throws Exception {
        transaction(READER);
        transaction(WRITER);
        final Txn writer = txn(WRITER);
        final EntryHandle handle = write("other", null);
        final long now = System.currentTimeMillis();
        for (Kind kind : KINDS) {
            final SingletonQueryWatcher watcher =
                    kind.watcher(new HashSet<Uuid>(), txn(READER));
            watcher.setFilters(wanted());
            new TransitionWatchers(space()).add(watcher, handle.rep());

            // The commit of the write, then the write itself.
            watcher.process(new EntryTransition(handle, null, true, true, true), now);
            watcher.catchUp(new EntryTransition(handle, writer, true, true, true), now);
            ((IfExistsWatcher) watcher).caughtUp();
            assertResolvedWithNothing(watcher);
        }
    }

    /** The entry is gone from the space, as a take or an expiry leaves it. */
    private static void remove(EntryHandle handle) {
        synchronized (handle) {
            assertTrue(handle.remove());
        }
    }

    /**
     * The watcher forgets a rejection once the entry is gone, whichever of
     * the removal and the rejection it came to first: after the removal has
     * been processed, a replay of the entry's write from the backlog must not
     * leave a rejection that nothing will ever forget.
     */
    @Test
    public void aRejectionOfAnEntryAlreadyGoneDoesNotOutliveIt() throws Exception {
        transaction(READER);
        final long now = System.currentTimeMillis();
        for (Kind kind : KINDS) {
            final EntryHandle handle = write("other", null);
            final SingletonQueryWatcher watcher =
                    kind.watcher(new HashSet<Uuid>(), txn(READER));
            watcher.setFilters(wanted());
            new TransitionWatchers(space()).add(watcher, handle.rep());

            remove(handle);
            watcher.process(new EntryTransition(handle, null, false, false, false), now);
            watcher.catchUp(new EntryTransition(handle, null, true, true, true), now);

            final LockedEntries locked = (LockedEntries) get(watcher, "lockedEntries");
            final String name = watcher.getClass().getSimpleName();
            assertTrue(name + " still remembers a rejection", locked.add(handle.rep().id()));
        }
    }

    /**
     * A rejected entry that is then removed is not waited for when the
     * backlog replays an earlier transition of it: the replay must not put it
     * back, now that the rejection has been forgotten.
     */
    @Test
    public void aRemovedEntryIsNotWaitedForWhenAnEarlierTransitionIsReplayed()
            throws Exception {
        transaction(READER);
        transaction(WRITER);
        final Txn writer = txn(WRITER);
        final long now = System.currentTimeMillis();
        for (Kind kind : KINDS) {
            final EntryHandle handle = write("other", null);
            final SingletonQueryWatcher watcher =
                    kind.watcher(new HashSet<Uuid>(), txn(READER));
            watcher.setFilters(wanted());
            new TransitionWatchers(space()).add(watcher, handle.rep());

            watcher.process(new EntryTransition(handle, null, true, true, true), now);
            remove(handle);
            watcher.process(new EntryTransition(handle, null, false, false, false), now);
            watcher.catchUp(new EntryTransition(handle, writer, true, true, true), now);
            ((IfExistsWatcher) watcher).caughtUp();
            assertResolvedWithNothing(watcher);
        }
    }
}
