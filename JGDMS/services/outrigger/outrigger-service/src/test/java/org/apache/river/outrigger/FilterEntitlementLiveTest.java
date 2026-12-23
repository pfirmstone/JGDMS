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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.AccessControlException;
import java.security.AccessController;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.MissingResourceException;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import javax.security.auth.Subject;

import net.jini.core.entry.Entry;
import net.jini.core.event.EventRegistration;
import net.jini.core.event.RemoteEvent;
import net.jini.core.event.RemoteEventListener;
import net.jini.core.lease.Lease;
import net.jini.core.transaction.Transaction;
import net.jini.core.transaction.TransactionFactory;
import net.jini.core.transaction.server.TransactionManager;
import net.jini.export.Exporter;
import net.jini.id.ReferentUuid;
import net.jini.jeri.AtomicDerILFactory;
import net.jini.jeri.BasicJeriExporter;
import net.jini.jeri.tcp.TcpServerEndpoint;
import net.jini.lookup.ServiceProxyAccessor;
import net.jini.space.AvailabilityEvent;
import net.jini.space.FilteredTupleSpace;
import net.jini.space.JavaSpace05;
import net.jini.space.MatchSet;

import org.apache.river.admin.DestroyAdmin;
import org.apache.river.api.util.Startable;
import org.apache.river.outrigger.proxy.EntryRep;
import org.apache.river.outrigger.proxy.FilterEnvelope;
import org.apache.river.start.lifecycle.LifeCycle;

import au.net.zeus.jgdms.cel.authoring.CelEncoder;
import au.net.zeus.jgdms.cel.authoring.CelRecordBuilder;
import au.net.zeus.jgdms.cel.authoring.CelTextParser;
import au.net.zeus.jgdms.cel.verifier.DerSchemaChainView;
import au.net.zeus.jgdms.cel.verifier.SchemaView;
import au.net.zeus.jgdms.der.entry.EntryRepV2Codec;

import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * INV-1, live: a client's filter is never evaluated against an entry that is private
 * to a transaction the client is not operating under
 * (docs/DESIGN-Outrigger-CEL-Filter-B3.md sections 2.1 and 8.3; chosen by the
 * operator 2026-12-22 over a demo-only proof).
 * <p>
 * A real transient Outrigger and a real transient Mahalo are exported over loopback
 * JERI with DER, and every operation goes through their proxies. P is the client with
 * the filter, Q the writer under transaction Tq.
 * <p>
 * The evidence is the server's evaluation count, not only what P receives: a filter
 * run on Q's private entry and then discarded delivers the same results. The count
 * ({@link FilterAdmission#metrics()}) is one per VM, so surefire runs this class in a
 * VM of its own (see the module pom).
 * <p>
 * "Nothing happened" is never shown by waiting. A {@link Sentinel} written afterwards
 * is delivered only when the journal thread has finished with every earlier
 * transition, and a registration's sequence numbers leave no gap for an event that
 * was generated and not yet delivered.
 * <p>
 * The test is not off the network, although every component is configured with an
 * inert discovery manager. Mahalo builds a default
 * {@code LookupDiscoveryManager} before it reads its configuration, then drops it
 * without terminating it. Its threads send multicast discovery requests and stay in
 * this VM until it exits, six more for each Mahalo started (measured in review,
 * 2026-12-23).
 * <p>
 * Runtime tier: fast (well under a minute). Needs DirtyChai, the JDK JGDMS targets;
 * on a JDK that lacks what the transport needs the class is skipped, saying why.
 */
public class FilterEntitlementLiveTest {

    /** The entry class that P filters. */
    public static class Item implements Entry {
        public String name;
        public Item() {}
        public Item(String name) { this.name = name; }
    }

    /** A class no filtered template matches, so it never reaches a filter. */
    public static class Sentinel implements Entry {
        public String name;
        public Sentinel() {}
        public Sentinel(String name) { this.name = name; }
    }

    /** Events received by one exported listener. */
    public static final class Inbox implements RemoteEventListener {
        final LinkedBlockingQueue<RemoteEvent> events = new LinkedBlockingQueue<RemoteEvent>();
        @Override public void notify(RemoteEvent theEvent) { events.add(theEvent); }
    }

    private static final long WAIT_MILLIS = TimeUnit.SECONDS.toMillis(30);
    private static final long QUERY_MILLIS = TimeUnit.SECONDS.toMillis(60);
    private static final long LEASE = TimeUnit.MINUTES.toMillis(5);
    private static final boolean COMMIT = true;
    private static final boolean ABORT = false;
    /** Entries in one batch of a contents query, set small so that a query continues. */
    private static final int BATCH = 4;

    /** The five queries that wait for an entry. */
    private enum Op {
        READ, TAKE, READ_IF_EXISTS, TAKE_IF_EXISTS, BULK_TAKE;

        boolean ifExists() {
            return this == READ_IF_EXISTS || this == TAKE_IF_EXISTS;
        }
    }

    /* The test waits for a server thread to reach a given frame, and a thread dump
     * from inside the VM does not list virtual threads, which JERI dispatches on by
     * default. Set before JERI's thread pool is loaded. */
    static {
        System.setProperty("org.apache.river.thread.platform", "true");
    }

    /** A JDK the transport cannot run on skips the class instead of failing each case. */
    @BeforeClass
    public static void requireTheTargetJdk() {
        final String lack = lackOfThisJdk();
        Assume.assumeTrue(new StringBuilder("SKIPPED: needs DirtyChai (release 25 or later, ")
                .append("with permission checks); this JVM, ")
                .append(System.getProperty("java.runtime.version")).append(", ").append(lack)
                .toString(), lack == null);
    }

    /**
     * What this JDK lacks, or null. Only the JDK is probed, never a JGDMS class, so a
     * defect in JGDMS cannot turn into a skip.
     */
    @SuppressWarnings("removal")
    private static String lackOfThisJdk() {
        if (Runtime.version().feature() < 25) {
            return "cannot load the release 25 classes of jgdms-der and jgdms-cel";
        }
        /* Stock JDK 24 and later: TcpServerEndpoint fails to initialise. */
        try {
            new RuntimePermission("getClassLoader").checkGuard(null);
        } catch (AccessControlException e) {
            // Refused by a check that was made, so checks are made.
        } catch (SecurityException e) {
            return "does not perform permission checks";
        }
        /* MEASURED 2026-12-23: a 25-internal build with authorization restored lacks a
         * message this call loads, and no JERI connection is accepted on it. */
        try {
            Subject.getSubject(AccessController.getContext());
        } catch (MissingResourceException e) {
            return "cannot run Subject.getSubject: a resource is missing";
        }
        return null;
    }

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private TransientOutriggerImpl outrigger;
    private Object mahalo;
    private JavaSpace05 space;
    private FilteredTupleSpace filtered;
    private TransactionManager manager;
    private byte[] filter;
    /** Strong references: an exporter holds its object only weakly. */
    private final List<Inbox> inboxes = new ArrayList<Inbox>();
    private final List<Exporter> exporters = new ArrayList<Exporter>();
    private Inbox sentinels;
    private int barriers;
    private long evaluatedBefore;
    private long failedClosedBefore;

    // ---- fixture -------------------------------------------------------------

    @Before
    public void start() throws Exception {
        outrigger = new TransientOutriggerImpl(new String[]{config(
                "org.apache.river.outrigger",
                "org.apache.river.outrigger.proxy.OutriggerServer")}, null);
        outrigger.start();
        mahalo = transientMahalo(config(
                "org.apache.river.mahalo", "org.apache.river.mahalo.proxy.TxnManager"));
        space = (JavaSpace05) outrigger.getServiceProxy();
        filtered = (FilteredTupleSpace) space;
        manager = (TransactionManager) ((ServiceProxyAccessor) mahalo).getServiceProxy();
        filter = Filters.hotOnly();

        sentinels = new Inbox();
        space.registerForAvailabilityEvent(Collections.singletonList(new Sentinel()),
                null, false, export(sentinels), LEASE, null);
    }

    @After
    public void stop() throws Exception {
        for (Exporter exporter : exporters) {
            exporter.unexport(true);
        }
        try {
            if (outrigger != null) {
                outrigger.destroy();
            }
        } finally {
            if (mahalo != null) {
                ((DestroyAdmin) mahalo).destroy();
            }
        }
    }

    private String config(String component, String proxyInterface) throws Exception {
        final StringBuilder text = new StringBuilder()
            .append("import net.jini.jeri.AtomicDerILFactory;\n")
            .append("import net.jini.jeri.BasicJeriExporter;\n")
            .append("import net.jini.jeri.tcp.TcpServerEndpoint;\n")
            .append("import org.apache.river.outrigger.DerOnlyConfigRejectTest;\n")
            .append(component).append(" {\n")
            .append("    loginContext = null;\n")
            /* Blank: an empty codebase, so proxy classes come from the class path. */
            .append("    Codebase_Annotation = \" \";\n")
            .append("    initialLookupGroups = new String[]{};\n")
            .append("    iteratorBatchSize = ").append(BATCH).append(";\n")
            .append("    discoveryManager = DerOnlyConfigRejectTest.inertDiscoveryManager();\n")
            .append("    serverExporter = new BasicJeriExporter(\n")
            .append("        TcpServerEndpoint.getInstance(\"127.0.0.1\", 0),\n")
            .append("        new AtomicDerILFactory(null, null, ").append(proxyInterface)
            .append(".class), false, true);\n")
            .append("}\n");
        final File file = tmp.newFile();
        Files.write(file.toPath(), text.toString().getBytes(StandardCharsets.UTF_8));
        return file.getAbsolutePath();
    }

    /** Mahalo's transient implementation is package private in another package. */
    private static Object transientMahalo(String config) throws Exception {
        final Constructor<?> constructor =
                Class.forName("org.apache.river.mahalo.TransientMahaloImpl")
                        .getDeclaredConstructor(String[].class, LifeCycle.class);
        constructor.setAccessible(true);
        final Object impl = constructor.newInstance(new String[]{config}, null);
        ((Startable) impl).start();
        return impl;
    }

    private RemoteEventListener export(Inbox inbox) throws Exception {
        final Exporter exporter = new BasicJeriExporter(
                TcpServerEndpoint.getInstance("127.0.0.1", 0),
                new AtomicDerILFactory(null, null, RemoteEventListener.class),
                false, true);
        inboxes.add(inbox);
        exporters.add(exporter);
        return (RemoteEventListener) exporter.export(inbox);
    }

    /**
     * The filter, built in a class of its own: verifying the test class must not load a
     * release 25 class, or an older JDK could not reach the skip above.
     */
    private static final class Filters {
        /** name.startsWith("hot") */
        static byte[] hotOnly() throws Exception {
            final EntryRep template = new EntryRep(new Item());
            final SchemaView schema = new DerSchemaChainView(
                    EntryRepV2Codec.decodeEntrySchemaChain(template.bodyBytes()).chain());
            return FilterEnvelope.encode(CelEncoder.encode(CelRecordBuilder.predicate(
                    CelTextParser.parse("name.startsWith(\"hot\")", schema))));
        }
    }

    // ---- entries, transactions and observations -------------------------------

    private Transaction transaction() throws Exception {
        return TransactionFactory.create(manager, LEASE).transaction;
    }

    private static void end(Transaction txn, boolean commit) throws Exception {
        if (commit) {
            txn.commit(WAIT_MILLIS);
        } else {
            txn.abort(WAIT_MILLIS);
        }
    }

    private Lease write(String name, Transaction txn) throws Exception {
        return space.write(new Item(name), txn, LEASE);
    }

    /** Remove one public entry without a filter. */
    private void remove(String name) throws Exception {
        assertNotNull(name, space.takeIfExists(new Item(name), null, 0));
    }

    /**
     * Return once the journal thread has processed everything recorded so far: write a
     * sentinel and wait for its event.
     */
    private void barrier() throws Exception {
        final String name = new StringBuilder("barrier-").append(++barriers).toString();
        space.write(new Sentinel(name), null, LEASE);
        assertEquals(name, nameIn(next(sentinels)));
    }

    private static RemoteEvent next(Inbox inbox) throws Exception {
        final RemoteEvent event = inbox.events.poll(WAIT_MILLIS, TimeUnit.MILLISECONDS);
        assertNotNull("no event arrived", event);
        return event;
    }

    private static String nameIn(RemoteEvent event) throws Exception {
        return nameOf(((AvailabilityEvent) event).getEntry());
    }

    private static String nameOf(Object entry) {
        if (entry == null) {
            return null;
        }
        return entry instanceof Item ? ((Item) entry).name : ((Sentinel) entry).name;
    }

    /** Start counting filter evaluations. */
    private void mark() {
        evaluatedBefore = FilterAdmission.EVALUATED.get();
        failedClosedBefore = FilterAdmission.FAIL_CLOSED_EXCLUSIONS.get();
    }

    /**
     * Assert the number of evaluations since {@link #mark}. A candidate that reached
     * the filter and failed closed is not in the evaluated count, so that count must
     * not move either.
     */
    private void assertEvaluations(String when, long expected) {
        assertEquals(when, expected, FilterAdmission.EVALUATED.get() - evaluatedBefore);
        assertEquals(when, 0, FilterAdmission.FAIL_CLOSED_EXCLUSIONS.get() - failedClosedBefore);
    }

    // ---- queries --------------------------------------------------------------

    /** Make one filtered call; returns the entry's name, or null. */
    private String call(Op op, Transaction txn, long timeout) throws Exception {
        switch (op) {
            case READ:
                return nameOf(filtered.read(new Item(), txn, timeout, filter));
            case TAKE:
                return nameOf(filtered.take(new Item(), txn, timeout, filter));
            case READ_IF_EXISTS:
                return nameOf(filtered.readIfExists(new Item(), txn, timeout, filter));
            case TAKE_IF_EXISTS:
                return nameOf(filtered.takeIfExists(new Item(), txn, timeout, filter));
            case BULK_TAKE:
                final Collection<?> taken = filtered.take(
                        Collections.singletonList(new Item()), txn, timeout, 1L, filter);
                assertTrue("more than the one entry asked for", taken.size() <= 1);
                return taken.isEmpty() ? null : nameOf(taken.iterator().next());
            default:
                throw new AssertionError(op);
        }
    }

    private List<String> contents(Transaction txn) throws Exception {
        return names(filtered.contents(
                Collections.singletonList(new Item()), txn, LEASE, 100L, filter));
    }

    private static List<String> names(MatchSet matches) throws Exception {
        final List<String> names = new ArrayList<String>();
        for (Entry entry = matches.next(); entry != null; entry = matches.next()) {
            names.add(nameOf(entry));
        }
        return names;
    }

    /** A filtered call on its own thread. */
    private final class Query {
        private final CompletableFuture<String> result = new CompletableFuture<String>();

        /** Server threads already waiting, left by another query. */
        private final Set<Thread> earlier = serverThreadsIn(false, "waitOnResolution");

        Query(final Op op, final Transaction txn) {
            final Thread thread = new Thread(() -> {
                try {
                    result.complete(call(op, txn, QUERY_MILLIS));
                } catch (Throwable e) {
                    result.completeExceptionally(e);
                }
            }, "filtered-query");
            thread.setDaemon(true);
            thread.start();
        }

        /** Wait until the server has searched, caught up and is waiting. */
        Query awaitWaiting() throws Exception {
            awaitServer("the query never waited", false, "waitOnResolution");
            assertStillWaiting("the query answered instead of waiting");
            return this;
        }

        void assertStillWaiting(String when) throws Exception {
            if (result.isDone()) {
                fail(new StringBuilder(when).append(": answered ").append(result.get())
                        .toString());
            }
        }

        /**
         * Wait until a server thread that was not there before this query started is in
         * one of the given frames and, if {@code blockedHere}, blocked on a monitor that
         * the calling thread holds.
         */
        void awaitServer(String failure, boolean blockedHere, String... methods)
                throws Exception {
            final long end = System.currentTimeMillis() + WAIT_MILLIS;
            while (earlier.containsAll(serverThreadsIn(blockedHere, methods))) {
                if (result.isDone() || System.currentTimeMillis() > end) {
                    fail(new StringBuilder(failure).append(": ")
                            .append(result.isDone() ? result.get() : "no answer").toString());
                }
                Thread.sleep(2);
            }
        }

        String answer() throws Exception {
            return result.get(WAIT_MILLIS, TimeUnit.MILLISECONDS);
        }
    }

    private static Set<Thread> serverThreadsIn(boolean blockedHere, String... methods) {
        final Set<Thread> found = new HashSet<Thread>();
        for (java.util.Map.Entry<Thread, StackTraceElement[]> thread
                : Thread.getAllStackTraces().entrySet()) {
            if (blockedHere && !blockedByThisThread(thread.getKey())) {
                continue;
            }
            for (StackTraceElement frame : thread.getValue()) {
                if (!frame.getClassName().startsWith("org.apache.river.outrigger.")) {
                    continue;
                }
                for (String method : methods) {
                    if (frame.getMethodName().equals(method)) {
                        found.add(thread.getKey());
                    }
                }
            }
        }
        return found;
    }

    private static boolean blockedByThisThread(Thread thread) {
        final ThreadInfo info =
                ManagementFactory.getThreadMXBean().getThreadInfo(thread.threadId());
        return info != null && info.getThreadState() == Thread.State.BLOCKED
                && info.getLockOwnerId() == Thread.currentThread().threadId();
    }

    /** The server's own handle for a written entry. */
    private Object handleOf(Lease lease) throws Exception {
        final Object server = field(OutriggerServerWrapper.class, "delegate", outrigger);
        final EntryHolderSet held = (EntryHolderSet) field(
                OutriggerServerImpl.class, "contents", server);
        final Object handle = held.handleFor(((ReferentUuid) lease).getReferentUuid());
        assertNotNull("no handle for the lease", handle);
        return handle;
    }

    private static Object field(Class<?> declaring, String name, Object target)
            throws Exception {
        final Field f = declaring.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    // ---- standing registrations ------------------------------------------------

    /**
     * P registers, Q writes under Tq, and Tq ends.
     *
     * @param notify    plain notify if true, else an availability registration
     * @param underTp   whether P registers under a transaction of its own
     */
    private void standing(boolean notify, boolean underTp, boolean commit) throws Exception {
        final Transaction tp = underTp ? transaction() : null;
        final Inbox p = new Inbox();
        final EventRegistration registration = register(notify, tp, p);
        /* An availability registration numbers its first event with the registration's
         * number, a notify registration with the next one. */
        long sequence = registration.getSequenceNumber() - (notify ? 0 : 1);

        mark();
        write("cold-public", null);
        write("hot-public", null);
        barrier();
        expect(p, notify, "hot-public", ++sequence);
        assertEvaluations("both public entries are filtered", 2);

        final Transaction tq = transaction();
        write("hot-private", tq);
        write("cold-private", tq);
        barrier();
        assertEvaluations("INV-1: the filter ran on an entry private to Tq", 2);

        write("hot-marker", null);
        barrier();
        // The next number: nothing was generated for Tq's entries.
        expect(p, notify, "hot-marker", ++sequence);
        assertEvaluations("after the marker", 3);

        mark();
        end(tq, commit);
        barrier();
        if (commit) {
            expect(p, notify, "hot-private", ++sequence);
            assertEvaluations("Tq's two entries, once each, on commit", 2);
        } else {
            assertEvaluations("Tq aborted: its entries are never filtered", 0);
        }

        mark();
        write("hot-last", null);
        barrier();
        expect(p, notify, "hot-last", ++sequence);
        assertEvaluations("only the last public entry", 1);
        assertNull("an extra event", p.events.poll());
        if (tp != null) {
            tp.abort(WAIT_MILLIS);
        }
    }

    private EventRegistration register(boolean notify, Transaction txn, Inbox inbox)
            throws Exception {
        final RemoteEventListener listener = export(inbox);
        return notify
                ? filtered.notify(new Item(), txn, listener, LEASE, null, filter)
                : filtered.registerForAvailabilityEvent(
                        Collections.singletonList(new Item()), txn, false, listener,
                        LEASE, null, filter);
    }

    /** A notify event names no entry, so only its number identifies it. */
    private static void expect(Inbox inbox, boolean notify, String name, long sequence)
            throws Exception {
        final RemoteEvent event = next(inbox);
        assertEquals(name, sequence, event.getSequenceNumber());
        if (!notify) {
            assertEquals(name, nameIn(event));
        }
    }

    @Test
    public void availabilityRegistrationThenCommit() throws Exception {
        standing(false, false, COMMIT);
    }

    @Test
    public void availabilityRegistrationThenAbort() throws Exception {
        standing(false, false, ABORT);
    }

    @Test
    public void availabilityRegistrationUnderItsOwnTransaction() throws Exception {
        standing(false, true, COMMIT);
    }

    @Test
    public void availabilityRegistrationUnderItsOwnTransactionThenAbort() throws Exception {
        standing(false, true, ABORT);
    }

    @Test
    public void notifyThenCommit() throws Exception {
        standing(true, false, COMMIT);
    }

    @Test
    public void notifyThenAbort() throws Exception {
        standing(true, false, ABORT);
    }

    @Test
    public void notifyUnderItsOwnTransaction() throws Exception {
        standing(true, true, COMMIT);
    }

    @Test
    public void notifyUnderItsOwnTransactionThenAbort() throws Exception {
        standing(true, true, ABORT);
    }

    // ---- waiting queries -------------------------------------------------------

    /**
     * P's query finds nothing it may see and waits; Q writes a second entry under Tq
     * while it waits; then Tq ends. An ifExists query waits because Tq's first entry
     * might still appear.
     */
    private void waiting(Op op, boolean underTp, boolean commit) throws Exception {
        mark();
        write("hot-control", null);
        assertEquals("hot-control", call(op, null, 0));
        assertEvaluations("the public matching entry", 1);
        if (op == Op.READ || op == Op.READ_IF_EXISTS) {
            remove("hot-control");
        }

        write("cold-public", null);
        final Transaction tq = transaction();
        write("hot-first", tq);
        final Transaction tp = underTp ? transaction() : null;

        mark();
        final Query p = new Query(op, tp).awaitWaiting();
        assertEvaluations("INV-1: the search filtered only the public entry", 1);

        write("hot-second", tq);
        write("cold-later", null);
        barrier();
        assertEvaluations("INV-1: the filter ran on an entry private to Tq", 2);
        p.assertStillWaiting("Tq is open");

        mark();
        end(tq, commit);
        if (commit) {
            final String answer = p.answer();
            assertTrue(answer, "hot-first".equals(answer) || "hot-second".equals(answer));
            barrier();
            assertEvaluations("the one entry returned", 1);
        } else if (op.ifExists()) {
            assertNull(p.answer());
            barrier();
            assertEvaluations("Tq aborted: its entries are never filtered", 0);
        } else {
            barrier();
            assertEvaluations("Tq aborted: its entries are never filtered", 0);
            p.assertStillWaiting("Tq aborted");
            write("hot-marker", null);
            assertEquals("hot-marker", p.answer());
            assertEvaluations("only the marker", 1);
        }
        if (tp != null) {
            tp.abort(WAIT_MILLIS);
        }
    }

    @Test
    public void readThenCommit() throws Exception {
        waiting(Op.READ, false, COMMIT);
    }

    @Test
    public void readThenAbort() throws Exception {
        waiting(Op.READ, false, ABORT);
    }

    @Test
    public void readUnderItsOwnTransaction() throws Exception {
        waiting(Op.READ, true, COMMIT);
    }

    @Test
    public void takeThenCommit() throws Exception {
        waiting(Op.TAKE, false, COMMIT);
    }

    @Test
    public void takeThenAbort() throws Exception {
        waiting(Op.TAKE, false, ABORT);
    }

    @Test
    public void takeUnderItsOwnTransaction() throws Exception {
        waiting(Op.TAKE, true, COMMIT);
    }

    @Test
    public void readIfExistsThenCommit() throws Exception {
        waiting(Op.READ_IF_EXISTS, false, COMMIT);
    }

    @Test
    public void readIfExistsThenAbort() throws Exception {
        waiting(Op.READ_IF_EXISTS, false, ABORT);
    }

    @Test
    public void readIfExistsUnderItsOwnTransaction() throws Exception {
        waiting(Op.READ_IF_EXISTS, true, COMMIT);
    }

    @Test
    public void takeIfExistsThenCommit() throws Exception {
        waiting(Op.TAKE_IF_EXISTS, false, COMMIT);
    }

    @Test
    public void takeIfExistsUnderItsOwnTransaction() throws Exception {
        waiting(Op.TAKE_IF_EXISTS, true, COMMIT);
    }

    @Test
    public void bulkTakeThenCommit() throws Exception {
        waiting(Op.BULK_TAKE, false, COMMIT);
    }

    @Test
    public void bulkTakeUnderItsOwnTransaction() throws Exception {
        waiting(Op.BULK_TAKE, true, COMMIT);
    }

    // ---- writes that arrive during the search -----------------------------------

    /**
     * Q writes while P's first search is still running, so the entry reaches P's
     * query through the catch-up over the journal, which has its own gate. The search
     * is held by taking the lock of an entry P cannot see, which the search takes when
     * it reaches that entry. The query's watcher is registered only after the search,
     * so a write that the journal thread has finished with while the search is blocked
     * on this thread's lock can reach the query through the catch-up only.
     */
    private void writtenDuringTheSearch(Op op) throws Exception {
        final Transaction other = transaction();
        final Object held = handleOf(write("hot-held", other));
        final Transaction tq = transaction();

        mark();
        final Query p;
        synchronized (held) {
            p = new Query(op, null);
            p.awaitServer("the search never blocked on the held entry", true,
                    "hasMatch", "next");
            write("hot-private", tq);
            barrier();
        }
        p.awaitWaiting();
        barrier();
        assertEvaluations("INV-1: the filter ran on an entry P cannot see", 0);

        write("cold-later", null);
        barrier();
        assertEvaluations("the public entry", 1);

        mark();
        tq.commit(WAIT_MILLIS);
        assertEquals("hot-private", p.answer());
        barrier();
        assertEvaluations("the one entry returned", 1);
        other.abort(WAIT_MILLIS);
    }

    @Test
    public void readCatchingUp() throws Exception {
        writtenDuringTheSearch(Op.READ);
    }

    @Test
    public void takeCatchingUp() throws Exception {
        writtenDuringTheSearch(Op.TAKE);
    }

    @Test
    public void readIfExistsCatchingUp() throws Exception {
        writtenDuringTheSearch(Op.READ_IF_EXISTS);
    }

    @Test
    public void takeIfExistsCatchingUp() throws Exception {
        writtenDuringTheSearch(Op.TAKE_IF_EXISTS);
    }

    @Test
    public void bulkTakeCatchingUp() throws Exception {
        writtenDuringTheSearch(Op.BULK_TAKE);
    }

    // ---- queries made while Tq already holds the entry --------------------------

    private void searching(boolean underTp) throws Exception {
        write("cold-public", null);
        final Transaction tq = transaction();
        write("hot-private", tq);
        final Transaction tp = underTp ? transaction() : null;

        for (Op op : Op.values()) {
            mark();
            assertNull(op.name(), call(op, tp, 0));
            assertEvaluations(op.name(), 1);
        }
        mark();
        assertEquals(Collections.<String>emptyList(), contents(tp));
        assertEvaluations("contents", 1);

        tq.commit(WAIT_MILLIS);
        remove("cold-public");
        mark();
        assertEquals(Collections.singletonList("hot-private"), contents(tp));
        assertEvaluations("contents after commit", 1);
        for (Op op : new Op[]{Op.READ, Op.READ_IF_EXISTS, Op.TAKE}) {
            mark();
            assertEquals(op.name(), "hot-private", call(op, tp, 0));
            assertEvaluations(op.name(), 1);
        }
        if (tp != null) {
            tp.abort(WAIT_MILLIS);
        }
    }

    @Test
    public void searchesWhileTheEntryIsPrivate() throws Exception {
        searching(false);
    }

    @Test
    public void searchesUnderAnotherTransaction() throws Exception {
        searching(true);
    }

    // ---- a batch write ----------------------------------------------------------

    /**
     * JavaSpace05's batch write builds its entries' transitions in its own code, apart
     * from the single write, and every standing and waiting gate trusts the transaction
     * named there.
     */
    @Test
    public void batchWriteUnderTq() throws Exception {
        final Inbox availability = new Inbox();
        final Inbox notify = new Inbox();
        long numbered = register(false, null, availability).getSequenceNumber() - 1;
        long notified = register(true, null, notify).getSequenceNumber();

        mark();
        writeBatch(null, "cold-public", "hot-public");
        barrier();
        expect(availability, false, "hot-public", ++numbered);
        expect(notify, true, "hot-public", ++notified);
        assertEvaluations("both public entries, both registrations", 4);
        remove("hot-public");

        mark();
        final Query waiting = new Query(Op.READ, null).awaitWaiting();
        assertEvaluations("the search filtered only the public entry", 1);

        mark();
        final Transaction tq = transaction();
        writeBatch(tq, "hot-first", "hot-second");
        barrier();
        assertEvaluations("INV-1: the filter ran on a batch private to Tq", 0);
        waiting.assertStillWaiting("Tq is open");

        tq.commit(WAIT_MILLIS);
        final String answer = waiting.answer();
        assertTrue(answer, "hot-first".equals(answer) || "hot-second".equals(answer));
        barrier();
        /* The two events may arrive in either order. */
        final Set<String> delivered = new HashSet<String>();
        final Set<Long> availabilityNumbers = new HashSet<Long>();
        final Set<Long> notifyNumbers = new HashSet<Long>();
        for (int i = 0; i < 2; i++) {
            final RemoteEvent event = next(availability);
            availabilityNumbers.add(event.getSequenceNumber());
            delivered.add(nameIn(event));
            notifyNumbers.add(next(notify).getSequenceNumber());
        }
        assertEquals(new HashSet<String>(Arrays.asList("hot-first", "hot-second")), delivered);
        assertEquals(new HashSet<Long>(Arrays.asList(numbered + 1, numbered + 2)),
                availabilityNumbers);
        assertEquals(new HashSet<Long>(Arrays.asList(notified + 1, notified + 2)),
                notifyNumbers);
        assertEvaluations("two entries for each registration, and one for the read", 5);
    }

    private void writeBatch(Transaction txn, String... names) throws Exception {
        final List<Entry> items = new ArrayList<Entry>();
        for (String name : names) {
            items.add(new Item(name));
        }
        space.write(items, txn, Collections.nCopies(names.length, Long.valueOf(LEASE)));
    }

    // ---- a contents query that continues ---------------------------------------

    /**
     * A contents query with more matches than one batch continues in later calls, which
     * resume the query the server retained. They filter public entries only, too.
     */
    private void contentsInBatches(boolean underTp) throws Exception {
        final Transaction tq = transaction();
        final Set<String> matching = new HashSet<String>();
        final int rounds = 3 * BATCH;
        for (int i = 0; i < rounds; i++) {
            final String hot = new StringBuilder("hot-").append(i).toString();
            matching.add(hot);
            write(hot, null);
            write("cold-public", null);
            write("hot-private", tq);
            write("cold-private", tq);
        }
        final Transaction tp = underTp ? transaction() : null;

        mark();
        final MatchSet matches = filtered.contents(
                Collections.singletonList(new Item()), tp, LEASE, 100L, filter);
        final long inFirstBatch = FilterAdmission.EVALUATED.get() - evaluatedBefore;
        assertTrue("the first call covered every entry, so nothing was continued",
                inFirstBatch < 2 * rounds);
        final List<String> found = names(matches);
        assertEquals(rounds, found.size());
        assertEquals(matching, new HashSet<String>(found));
        assertEvaluations("every public entry once, and no private one", 2 * rounds);

        tq.abort(WAIT_MILLIS);
        if (tp != null) {
            tp.abort(WAIT_MILLIS);
        }
    }

    @Test
    public void contentsContinued() throws Exception {
        contentsInBatches(false);
    }

    @Test
    public void contentsContinuedUnderAnotherTransaction() throws Exception {
        contentsInBatches(true);
    }

    // ---- registrations for visibility events only -------------------------------

    /**
     * {@code visibilityOnly} is a second condition in the availability watchers, tested
     * after the entitlement gate. P registers once with no transaction and once under
     * its own.
     */
    @Test
    public void visibilityOnlyRegistrations() throws Exception {
        final Transaction tp = transaction();
        final Inbox alone = new Inbox();
        final Inbox underTp = new Inbox();
        final long first = registerVisibilityOnly(null, alone).getSequenceNumber() - 1;
        final long firstUnderTp = registerVisibilityOnly(tp, underTp).getSequenceNumber() - 1;

        mark();
        write("cold-public", null);
        write("hot-public", null);
        barrier();
        expect(alone, false, "hot-public", first + 1);
        expect(underTp, false, "hot-public", firstUnderTp + 1);
        assertEvaluations("both public entries, both registrations", 4);

        mark();
        final Transaction tq = transaction();
        write("hot-private", tq);
        write("cold-private", tq);
        barrier();
        assertEvaluations("INV-1: the filter ran on an entry private to Tq", 0);

        tq.commit(WAIT_MILLIS);
        barrier();
        expect(alone, false, "hot-private", first + 2);
        expect(underTp, false, "hot-private", firstUnderTp + 2);
        assertEvaluations("Tq's two entries, once for each registration", 4);
        tp.abort(WAIT_MILLIS);
    }

    private EventRegistration registerVisibilityOnly(Transaction txn, Inbox inbox)
            throws Exception {
        return filtered.registerForAvailabilityEvent(Collections.singletonList(new Item()),
                txn, true, export(inbox), LEASE, null, filter);
    }

    // ---- the watchers' own gate -------------------------------------------------

    /**
     * Not an INV-1 case: the entry is public throughout. A waiting query is told when
     * one of two readers of a rejected entry ends, and the watcher's own gate keeps it
     * from running the filter on the entry again. INV-1 itself rests on the gate at
     * capture, which makes the other such watcher gates redundant for it.
     */
    @Test
    public void aReleasedReadLockDoesNotRefilterARejectedEntry() throws Exception {
        write("cold-public", null);
        final Transaction first = transaction();
        final Transaction second = transaction();
        final Transaction tp = transaction();
        assertNotNull(space.read(new Item("cold-public"), first, 0));
        assertNotNull(space.read(new Item("cold-public"), second, 0));
        final Query p = new Query(Op.READ, tp).awaitWaiting();

        mark();
        first.abort(WAIT_MILLIS);
        barrier();
        assertEvaluations("one of two read locks released", 0);

        write("hot-marker", null);
        assertEquals("hot-marker", p.answer());
        assertEvaluations("the marker", 1);
        second.abort(WAIT_MILLIS);
        tp.abort(WAIT_MILLIS);
    }

    // ---- the writer's own view --------------------------------------------------

    /**
     * Inside Tq, Q sees its entry and its filter runs on it, while P, also registered,
     * gets nothing and accounts for no evaluation.
     */
    @Test
    public void theWriterSeesAndFiltersItsOwnEntry() throws Exception {
        final Transaction tq = transaction();
        final Inbox pAvailability = new Inbox();
        final Inbox pNotify = new Inbox();
        final long pFirstAvailability =
                register(false, null, pAvailability).getSequenceNumber();
        final long pNotification = register(true, null, pNotify).getSequenceNumber();
        final Inbox qAvailability = new Inbox();
        final Inbox qNotify = new Inbox();
        final long availability = register(false, tq, qAvailability).getSequenceNumber();
        final long notification = register(true, tq, qNotify).getSequenceNumber();

        mark();
        final Query waiting = new Query(Op.READ, tq).awaitWaiting();
        write("hot-own", tq);
        assertEquals("hot-own", waiting.answer());
        barrier();
        expect(qAvailability, false, "hot-own", availability);
        expect(qNotify, true, "hot-own", notification + 1);
        assertEvaluations("Q's read and two registrations; none of P's", 3);

        mark();
        assertEquals("hot-own", call(Op.READ, tq, 0));
        assertEvaluations("Q's search", 1);

        mark();
        write("hot-marker", null);
        barrier();
        // P's first event is the marker's: nothing was generated for Q's entry.
        expect(pAvailability, false, "hot-marker", pFirstAvailability);
        expect(pNotify, true, "hot-marker", pNotification + 1);
        assertEvaluations("the marker, once for each of the four registrations", 4);
        tq.abort(WAIT_MILLIS);
    }
}
