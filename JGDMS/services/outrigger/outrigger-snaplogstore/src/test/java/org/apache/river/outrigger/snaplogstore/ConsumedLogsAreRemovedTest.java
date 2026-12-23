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
package org.apache.river.outrigger.snaplogstore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import net.jini.config.AbstractConfiguration;
import net.jini.config.Configuration;
import net.jini.config.ConfigurationException;
import net.jini.config.NoSuchEntryException;
import net.jini.id.Uuid;
import net.jini.id.UuidFactory;
import org.apache.river.outrigger.LogOps;
import org.apache.river.outrigger.OutriggerServerImpl;
import org.apache.river.outrigger.Recover;
import org.apache.river.outrigger.StoredObject;
import org.apache.river.outrigger.StoredResource;
import org.apache.river.outrigger.proxy.StorableObject;
import org.apache.river.outrigger.proxy.StorableResource;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * A log file the back end has applied to its snapshot is removed, and is
 * never applied a second time.
 *
 * <p>The back end applies each completed {@code LogStore.N} file to the
 * snapshot, then deletes it. On Windows a file cannot be deleted while a
 * stream is open on it, so a reader that leaves its stream open leaves the
 * file behind. Of the files left behind the back end skips only the last
 * one applied, so every earlier one is applied again, on the next pass and
 * on every restart: a take whose write is in an earlier file comes back, and a
 * transaction that committed comes back prepared with its writes already in
 * the space, which the server refuses to recover.
 *
 * <p>The invariants, for a store with a small {@code maxOps} so that a few
 * operations span several files:
 * <ol>
 * <li>once the back end has consumed the completed files, only the file being
 *     written is left;
 * <li>after a restart the entries are exactly those the operations leave,
 *     and recovery succeeds;
 * <li>a file whose delete fails is reported at WARNING or above, and is not
 *     applied again once the file is no longer held open;
 * <li>a snapshot that cannot be deleted keeps the logs applied to the newer
 *     one, and never leaves three snapshots, so a restart recovers the
 *     right state.
 * </ol>
 *
 * <p>Real parts: {@link LogStore}, {@link LogOutputFile}, {@code BackEnd}, the
 * snapshot and its recovery. Stand-in: the {@link Recover} the server would
 * supply, which refuses a cookie recovered twice as the server's entry
 * holder does ({@code An EntryHandle with that Cookie already exists}).
 *
 * <p>The first two tests, with no file held open, fail without the fix on the
 * leftover files only: replaying every leftover file in order happens to give
 * the right state. The tests that hold a file open show the wrong state.
 *
 * <p>Platform: the leftover files only occur where an open stream blocks a
 * delete, which is Windows; elsewhere the first two tests pass with or without
 * the fix and the ones that hold a file open are skipped.
 *
 * <p>Runtime tier: fast (each case a few hundred milliseconds when the files
 * are consumed; up to a few seconds waiting for files that never go).
 */
public class ConsumedLogsAreRemovedTest {

    private static final long WAIT_MILLIS = 3_000;

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    /** Collects what the store logs at WARNING and above. */
    private final List<LogRecord> warnings =
            Collections.synchronizedList(new ArrayList<LogRecord>());
    private final Logger storeLogger = Logger.getLogger(OutriggerServerImpl.storeLoggerName);
    private final Handler handler = new Handler() {
        public void publish(LogRecord r) {
            if (r.getLevel().intValue() >= Level.WARNING.intValue()) warnings.add(r);
        }
        public void flush() { }
        public void close() { }
    };

    {
        storeLogger.addHandler(handler);
    }

    @After
    public void detach() {
        storeLogger.removeHandler(handler);
    }

    // ---- stand-ins ----

    /** {@code maxOps} operations to a file, so a few operations span several. */
    private static class DirConfiguration extends AbstractConfiguration {
        private final String dir;
        DirConfiguration(String dir) { this.dir = dir; }

        @Override
        protected <T> Object getEntryInternal(String component, String name,
                Class<T> type, Object data) throws ConfigurationException {
            if (OutriggerServerImpl.PERSISTENCE_DIR_CONFIG_ENTRY.equals(name)) return dir;
            if ("maxOps".equals(name)) return new Primitive<Integer>(Integer.valueOf(2));
            throw new NoSuchEntryException(name);
        }
    }

    /** A leased entry; the store only needs its cookie, and a form to serialize. */
    private static final class Item implements StorableResource<Item> {
        private final Uuid cookie = UuidFactory.generate();
        private volatile long expiration = Long.MAX_VALUE;
        public void store(ObjectOutputStream out) throws IOException { out.writeInt(1); }
        public Item restore(ObjectInputStream in) { return this; }
        public void setExpiration(long newExpiration) { expiration = newExpiration; }
        public long getExpiration() { return expiration; }
        public Uuid getCookie() { return cookie; }
    }

    private static final class Tx implements StorableObject<Tx> {
        public void store(ObjectOutputStream out) throws IOException { out.writeInt(2); }
        public Tx restore(ObjectInputStream in) { return this; }
    }

    /**
     * What recovery handed the server, refusing a cookie a second time as the
     * server's entry holder does.
     */
    private static final class RecoverStub implements Recover {
        final Map<ByteArrayWrapper, Long> recovered =
                new ConcurrentHashMap<ByteArrayWrapper, Long>();
        final List<Long> transactions = new ArrayList<Long>();

        public void recoverSessionId(long sessionId) { }
        public void recoverJoinState(StoredObject state) { }
        public void recoverWrite(StoredResource entry, Long txnId) {
            final ByteArrayWrapper cookie = ((Resource) entry).getCookieAsWrapper();
            if (recovered.put(cookie, txnId == null ? Long.valueOf(-1) : txnId) != null) {
                throw new IllegalStateException(
                        "An EntryHandle with that Cookie already exists in idMap");
            }
        }
        public void recoverTake(Uuid cookie, Long txnId) { }
        public void recoverRegister(StoredResource registration, String type,
                StoredObject[] templates) { }
        public void recoverTransaction(Long txnId, StoredObject transaction) {
            transactions.add(txnId);
        }
        public void recoverUuid(Uuid uuid) { }
        public void recoverEntryFormat(String format) { }
    }

    // ---- driving the store ----

    private File dir() {
        return new File(tmp.getRoot(), "space");
    }

    private LogStore open(RecoverStub recover, LogOps[] log) throws Exception {
        dir().mkdirs();
        final LogStore store = new LogStore(new DirConfiguration(dir().getAbsolutePath()));
        log[0] = store.setupStore(recover, "ATOMIC_DER");
        Thread.sleep(100);	// the consumer thread is waiting before the first file completes
        return store;
    }

    /** The log files in the directory, by number. */
    private TreeMap<Integer, File> logFiles() {
        final TreeMap<Integer, File> found = new TreeMap<Integer, File>();
        final String[] names = dir().list();
        if (names != null) {
            for (String n : names) {
                if (n.startsWith("LogStore.")) {
                    found.put(Integer.valueOf(n.substring("LogStore.".length())),
                            new File(dir(), n));
                }
            }
        }
        return found;
    }

    private interface Condition {
        boolean holds();
    }

    private static boolean await(Condition c) throws InterruptedException {
        final long end = System.nanoTime() + WAIT_MILLIS * 1_000_000;
        while (!c.holds()) {
            if (System.nanoTime() > end) return false;
            Thread.sleep(10);
        }
        return true;
    }

    private static String describe(Map<Integer, File> files) {
        return files.keySet().toString();
    }

    /** What recovery of the directory as it now stands gives. */
    private RecoverStub restart(List<String> problems) throws Exception {
        final RecoverStub recover = new RecoverStub();
        final LogOps[] log = new LogOps[1];
        try {
            open(recover, log).close();
        } catch (Throwable t) {
            problems.add("restart failed: " + t + (t.getCause() == null ? ""
                    : " caused by " + t.getCause()));
        }
        return recover;
    }

    private static void check(List<String> problems, RecoverStub recovered, String what,
            Item item, boolean present) {
        final boolean is = recovered.recovered.containsKey(
                new ByteArrayWrapper(ByteArrayWrapper.toByteArray(item.getCookie())));
        if (is != present) {
            problems.add("after the restart " + what + (is ? " is back" : " is missing"));
        }
    }

    private static void fail(List<String> problems) {
        assertTrue(String.join("; ", problems), problems.isEmpty());
    }

    // ---- the cases ----

    /**
     * A take whose write is in an earlier file: after the consumed files go and
     * the space restarts, the entry stays taken.
     */
    @Test
    public void consumedFilesGoAndATakenEntryStaysTaken() throws Exception {
        final List<String> problems = new ArrayList<String>();
        final Item a = new Item(), b = new Item(), c = new Item(), d = new Item();
        final LogOps[] log = new LogOps[1];
        final LogStore store = open(new RecoverStub(), log);

        // two operations to a file; the consumer is given time to drain
        // each completed file before the next is completed
        log[0].writeOp(a, null);
        log[0].writeOp(b, null);
        settle(problems, "after file 0 (write a, write b)", 1);
        log[0].takeOp(a.getCookie(), null);
        log[0].writeOp(c, null);
        settle(problems, "after file 1 (take a, write c)", 2);
        log[0].writeOp(d, null);
        store.close();

        final RecoverStub recovered = restart(problems);
        check(problems, recovered, "the taken entry", a, false);
        check(problems, recovered, "entry b", b, true);
        check(problems, recovered, "entry c", c, true);
        check(problems, recovered, "entry d", d, true);
        if (logFiles().size() > 1) {
            problems.add("log files left after the restart: " + describe(logFiles()));
        }
        fail(problems);
    }

    /**
     * A transaction that committed, its write and prepare in an earlier file
     * than its commit: it does not come back prepared, which would recover its
     * write a second time.
     */
    @Test
    public void committedTransactionIsNotRecoveredAsPrepared() throws Exception {
        final List<String> problems = new ArrayList<String>();
        final Item e = new Item(), x = new Item(), y = new Item();
        final Long txn = Long.valueOf(7);
        final LogOps[] log = new LogOps[1];
        final LogStore store = open(new RecoverStub(), log);

        log[0].writeOp(e, txn);
        log[0].prepareOp(txn, new Tx());
        settle(problems, "after file 0 (write e under txn, prepare)", 1);
        log[0].commitOp(txn);
        log[0].writeOp(x, null);
        settle(problems, "after file 1 (commit, write x)", 2);
        log[0].writeOp(y, null);
        store.close();

        final RecoverStub recovered = restart(problems);
        check(problems, recovered, "the entry the committed transaction wrote", e, true);
        check(problems, recovered, "entry x", x, true);
        check(problems, recovered, "entry y", y, true);
        if (!recovered.transactions.isEmpty()) {
            problems.add("the committed transaction was recovered as prepared: "
                    + recovered.transactions);
        }
        fail(problems);
    }

    /**
     * A consumed file that cannot be deleted, here because something else holds
     * it open: the failure is reported, and once it can be deleted it is, without
     * being applied again meanwhile (which would bring back a taken entry).
     */
    @Test
    public void undeletableFileIsReportedAndNotAppliedAgain() throws Exception {
        assumeTrue("an open stream does not block a delete here", openStreamBlocksDelete());
        final List<String> problems = new ArrayList<String>();
        final Item a = new Item(), b = new Item(), c = new Item(), d = new Item(),
                e = new Item(), f = new Item(), g = new Item();
        final LogOps[] log = new LogOps[1];
        final LogStore store = open(new RecoverStub(), log);

        // something outside the store (an indexer, a scanner) holds file 0 open
        final FileInputStream holder = new FileInputStream(logFiles().get(0));
        try {
            log[0].writeOp(a, null);
            log[0].writeOp(b, null);
            settle(problems, "after file 0 (write a, write b), held open", 0, 1);
            if (!await(() -> reportsFailedDelete("LogStore.0"))) {
                problems.add("the failed delete of LogStore.0 was not logged at WARNING or "
                        + "above: " + warnings.size() + " records");
            }
            log[0].takeOp(a.getCookie(), null);
            log[0].writeOp(c, null);
            settle(problems, "after file 1 (take a, write c), file 0 still held", 0, 1, 2);
            log[0].writeOp(d, null);
            log[0].writeOp(e, null);
            settle(problems, "after file 2 (write d, write e), file 0 still held", 0, 1, 2, 3);
        } finally {
            holder.close();
        }

        // two more operations: a pass of the consumer, which deletes file 0 and
        // must not apply it again
        log[0].writeOp(f, null);
        log[0].writeOp(g, null);
        settle(problems, "after file 3 (write f, write g), file 0 released", 4);
        store.close();

        final RecoverStub recovered = restart(problems);
        check(problems, recovered, "the taken entry", a, false);
        for (Item kept : new Item[] { b, c, d, e, f, g }) {
            check(problems, recovered, "a kept entry", kept, true);
        }
        fail(problems);
    }

    /**
     * As above for a transaction that committed: the file with its write and
     * prepare cannot be deleted, the file with its commit can. Applying the
     * first again would bring the transaction back prepared, with its write
     * already in the space, and the restart would fail ({@code An EntryHandle
     * with that Cookie already exists}).
     */
    @Test
    public void undeletableFileDoesNotBringBackACommittedTransaction() throws Exception {
        assumeTrue("an open stream does not block a delete here", openStreamBlocksDelete());
        final List<String> problems = new ArrayList<String>();
        final Item e = new Item(), x = new Item(), y = new Item(), z = new Item(),
                v = new Item(), w = new Item();
        final Long txn = Long.valueOf(7);
        final LogOps[] log = new LogOps[1];
        final LogStore store = open(new RecoverStub(), log);

        final FileInputStream holder = new FileInputStream(logFiles().get(0));
        try {
            log[0].writeOp(e, txn);
            log[0].prepareOp(txn, new Tx());
            settle(problems, "after file 0 (write e under txn, prepare), held open", 0, 1);
            if (!await(() -> reportsFailedDelete("LogStore.0"))) {
                problems.add("the failed delete of LogStore.0 was not logged");
            }
            log[0].commitOp(txn);
            log[0].writeOp(x, null);
            settle(problems, "after file 1 (commit, write x), file 0 still held", 0, 1, 2);
            log[0].writeOp(y, null);
            log[0].writeOp(z, null);
            settle(problems, "after file 2 (write y, write z), file 0 still held", 0, 1, 2, 3);
        } finally {
            holder.close();
        }
        log[0].writeOp(v, null);
        log[0].writeOp(w, null);
        settle(problems, "after file 3 (write v, write w), file 0 released", 4);
        store.close();

        final RecoverStub recovered = restart(problems);
        for (Item kept : new Item[] { e, x, y, z, v, w }) {
            check(problems, recovered, "a written entry", kept, true);
        }
        if (!recovered.transactions.isEmpty()) {
            problems.add("the committed transaction was recovered as prepared: "
                    + recovered.transactions);
        }
        fail(problems);
    }

    /**
     * The previous snapshot cannot be deleted: a restart then finds two,
     * takes the newer for a partial one and recovers the older, so the log
     * applied to the newer must still be there to be replayed, and no third
     * snapshot may be written (a restart refuses three).
     */
    @Test
    public void undeletableSnapshotKeepsTheLogsItNeeds() throws Exception {
        assumeTrue("an open stream does not block a delete here", openStreamBlocksDelete());
        final List<String> problems = new ArrayList<String>();
        final Item a = new Item(), b = new Item(), c = new Item(), d = new Item(),
                e = new Item(), f = new Item(), g = new Item();
        final LogOps[] log = new LogOps[1];
        final LogStore store = open(new RecoverStub(), log);

        log[0].writeOp(a, null);
        log[0].writeOp(b, null);
        settle(problems, "after file 0 (write a, write b)", 1);
        final File snapshot = snapshots().get(0);
        final FileInputStream holder = new FileInputStream(snapshot);
        try {
            log[0].takeOp(a.getCookie(), null);
            log[0].writeOp(c, null);
            // the new snapshot is written; the held one cannot go, so file 1 stays
            settle(problems, "after file 1 (take a, write c), " + snapshot.getName() + " held", 1, 2);
            log[0].writeOp(d, null);
            log[0].writeOp(e, null);
            // no third snapshot, no more files consumed
            settle(problems, "after file 2 (write d, write e), snapshot still held", 1, 2, 3);
            if (snapshots().size() > 2) {
                problems.add("more than two snapshots: " + snapshots());
            }
        } finally {
            holder.close();
        }
        log[0].writeOp(f, null);
        log[0].writeOp(g, null);
        settle(problems, "after file 3 (write f, write g), snapshot released", 4);
        store.close();
        if (snapshots().size() != 1) {
            problems.add("snapshots after the close: " + snapshots());
        }

        final RecoverStub recovered = restart(problems);
        check(problems, recovered, "the taken entry", a, false);
        for (Item kept : new Item[] { b, c, d, e, f, g }) {
            check(problems, recovered, "a kept entry", kept, true);
        }
        fail(problems);
    }

    /**
     * The space stops, or crashes, with the older snapshot still held. A
     * start while it is held fails with a message and changes nothing that
     * matters; once it is let go of the next start recovers the older snapshot
     * and the retained logs.
     */
    @Test
    public void undeletableSnapshotAtRestartFailsLoudlyThenRecovers() throws Exception {
        assumeTrue("an open stream does not block a delete here", openStreamBlocksDelete());
        final List<String> problems = new ArrayList<String>();
        final Item a = new Item(), b = new Item(), c = new Item(), d = new Item();
        final LogOps[] log = new LogOps[1];
        final LogStore store = open(new RecoverStub(), log);

        log[0].writeOp(a, null);
        log[0].writeOp(b, null);
        settle(problems, "after file 0 (write a, write b)", 1);
        final FileInputStream holder = new FileInputStream(snapshots().get(0));
        try {
            log[0].takeOp(a.getCookie(), null);
            log[0].writeOp(c, null);
            settle(problems, "after file 1 (take a, write c), snapshot held", 1, 2);
            log[0].writeOp(d, null);
            store.close();

            final List<String> whileHeld = new ArrayList<String>();
            restart(whileHeld);
            if (whileHeld.size() != 1 || !whileHeld.get(0).contains("Do not delete log files")) {
                problems.add("the start with the snapshot held did not fail as designed: "
                        + whileHeld);
            }
        } finally {
            holder.close();
        }

        final RecoverStub recovered = restart(problems);
        check(problems, recovered, "the taken entry", a, false);
        for (Item kept : new Item[] { b, c, d }) {
            check(problems, recovered, "a kept entry", kept, true);
        }
        fail(problems);
    }

    /**
     * A held file that is let go of before the space closes is deleted by the
     * close, so the restart does not apply it over a committed transaction
     * and refuse to start.
     */
    @Test
    public void closeRemovesAFileThatCouldNotBeDeleted() throws Exception {
        assumeTrue("an open stream does not block a delete here", openStreamBlocksDelete());
        final List<String> problems = new ArrayList<String>();
        final Item e = new Item(), x = new Item(), y = new Item();
        final Long txn = Long.valueOf(7);
        final LogOps[] log = new LogOps[1];
        final LogStore store = open(new RecoverStub(), log);

        final FileInputStream holder = new FileInputStream(logFiles().get(0));
        try {
            log[0].writeOp(e, txn);
            log[0].prepareOp(txn, new Tx());
            settle(problems, "after file 0 (write e under txn, prepare), held open", 0, 1);
            log[0].commitOp(txn);
            log[0].writeOp(x, null);
            settle(problems, "after file 1 (commit, write x), file 0 still held", 0, 1, 2);
            log[0].writeOp(y, null);
        } finally {
            holder.close();
        }
        store.close();
        if (logFiles().containsKey(Integer.valueOf(0))) {
            problems.add("LogStore.0 was left by the close: " + describe(logFiles()));
        }

        final RecoverStub recovered = restart(problems);
        for (Item kept : new Item[] { e, x, y }) {
            check(problems, recovered, "a written entry", kept, true);
        }
        if (!recovered.transactions.isEmpty()) {
            problems.add("the committed transaction was recovered as prepared: "
                    + recovered.transactions);
        }
        fail(problems);
    }

    /**
     * The restart after a crash while the first real snapshot was being
     * written: the dummy {@code Snapshot.0} is recovered from, and must be
     * removed when the next snapshot commits, or the restart after that finds
     * two, takes the good one for a partial one and deletes it. No file is held
     * open: this is not specific to Windows.
     */
    @Test
    public void dummySnapshotLeftByACrashIsRemoved() throws Exception {
        final List<String> problems = new ArrayList<String>();
        final Item a = new Item();
        final LogOps[] log = new LogOps[1];
        final LogStore store = open(new RecoverStub(), log);
        log[0].writeOp(a, null);
        store.close();
        // the crash image: the dummy, a partial first snapshot, the log
        Files.write(new File(dir(), "Snapshot.1").toPath(), new byte[] { 1, 2, 3 });

        check(problems, restart(problems), "the entry, first restart", a, true);
        check(problems, restart(problems), "the entry, second restart", a, true);
        if (snapshots().size() != 1) {
            problems.add("snapshots: " + snapshots());
        }
        fail(problems);
    }

    /**
     * A store an earlier release left with a dummy {@code Snapshot.0} beside a
     * complete later snapshot: the start keeps the later one.
     */
    @Test
    public void dummySnapshotBesideACompleteOneIsDropped() throws Exception {
        final List<String> problems = new ArrayList<String>();
        final Item a = new Item(), b = new Item(), c = new Item();
        final LogOps[] log = new LogOps[1];
        final LogStore store = open(new RecoverStub(), log);
        log[0].writeOp(a, null);
        log[0].writeOp(b, null);
        settle(problems, "after file 0 (write a, write b)", 1);
        log[0].takeOp(a.getCookie(), null);
        log[0].writeOp(c, null);
        settle(problems, "after file 1 (take a, write c)", 2);
        store.close();
        Files.write(new File(dir(), "Snapshot.0").toPath(), new byte[] { 1, 2, 3 });

        final RecoverStub recovered = restart(problems);
        check(problems, recovered, "the taken entry", a, false);
        check(problems, recovered, "entry b", b, true);
        check(problems, recovered, "entry c", c, true);
        if (snapshots().size() != 1) {
            problems.add("snapshots: " + snapshots());
        }
        fail(problems);
    }

    /** The snapshot files, oldest first. */
    private List<File> snapshots() {
        final TreeMap<Integer, File> found = new TreeMap<Integer, File>();
        final String[] names = dir().list();
        if (names != null) {
            for (String n : names) {
                if (n.startsWith("Snapshot.")) {
                    found.put(Integer.valueOf(n.substring("Snapshot.".length())),
                            new File(dir(), n));
                }
            }
        }
        return new ArrayList<File>(found.values());
    }

    /**
     * Waits for the consumer to leave exactly the log files numbered
     * {@code only}, recording a problem if it does not; then lets it go back to
     * waiting, as a notification that arrives while it is consuming is lost.
     */
    private void settle(List<String> problems, String when, Integer... only)
            throws InterruptedException {
        final TreeSet<Integer> expected = new TreeSet<Integer>(Arrays.asList(only));
        if (!await(() -> logFiles().keySet().equals(expected))) {
            problems.add(when + ": log files " + describe(logFiles()) + ", not " + expected);
        }
        Thread.sleep(100);
    }


    private boolean reportsFailedDelete(String name) {
        synchronized (warnings) {
            for (LogRecord r : warnings) {
                final String text = r.getMessage() + " "
                        + (r.getParameters() == null ? "" : Arrays.toString(r.getParameters()));
                if (text.contains(name)) return true;
            }
        }
        return false;
    }

    /** Whether this platform refuses to delete a file a stream is open on. */
    private boolean openStreamBlocksDelete() throws IOException {
        final File probe = tmp.newFile("probe");
        try (FileInputStream in = new FileInputStream(probe)) {
            return !probe.delete();
        } finally {
            probe.delete();
        }
    }
}
