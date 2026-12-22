/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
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
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.Serializable;
import java.lang.management.LockInfo;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Stream;

import net.jini.config.Configuration;
import net.jini.config.ConfigurationException;
import net.jini.core.entry.Entry;
import net.jini.core.event.RemoteEvent;
import net.jini.core.event.RemoteEventListener;
import net.jini.core.lease.Lease;
import net.jini.core.transaction.UnknownTransactionException;
import net.jini.core.transaction.server.ServerTransaction;
import net.jini.core.transaction.server.TransactionConstants;
import net.jini.core.transaction.server.TransactionManager;
import net.jini.core.transaction.server.TransactionParticipant;
import net.jini.id.UuidFactory;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.PutArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;
import org.apache.river.outrigger.proxy.EntryRep;
import org.apache.river.outrigger.proxy.StorableObject;
import org.apache.river.outrigger.proxy.StorableResource;
import org.apache.river.outrigger.snaplogstore.LogStore;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.RuleChain;
import org.junit.rules.TemporaryFolder;
import org.junit.rules.TestWatcher;
import org.junit.rules.Timeout;
import org.junit.runner.Description;
import org.junit.runners.model.TestTimedOutException;

/**
 * An operation the space has acknowledged must survive the space stopping.
 * {@code write}, a non-transactional {@code take}, a {@code PREPARED} vote and
 * a {@code commit} must all be in the log by the time the call returns.
 *
 * <p>Real parts: {@link PersistentOutriggerImpl}, the snaplogstore and its
 * recovery. Stand-ins: the exporter, the transaction manager, and the crash.
 * For the crash the store directory is copied as soon as the call returns, and
 * a second space is booted from the copy. While the call runs, a record ahead
 * of its own is stalled (a join-state record that is slow to serialise, as a
 * slow disk would be slow to write). A space that returns without waiting for
 * its record is copied without it. The stall relies on the store: it has to
 * serialise the join state in the record's turn, and to take records in turn.
 * Each case checks that first, with a record that must not finish behind the
 * stalled one, so a store that changes either fails there. Each case has a
 * control that stalls nothing and closes the store before the copy is taken.
 * The copy holds what the operating system has buffered, so these cases do not
 * see a missing sync.
 *
 * <p>The other cases: records from many threads stay whole, a client object
 * slow to serialise holds up its own caller only, a closed store refuses a
 * record, {@code close} and {@code destroy} wait a limited time for the record
 * being written, a {@code destroy} that gives up leaves a store a space can
 * start on, a {@code destroy} that leaves a file says so, a refused commit
 * keeps its transaction, and a record that cannot be written leaves the log
 * readable. With the default attributes that last is the join-state record of
 * every space. A wait that runs out prints where every thread is.
 */
public class LogDurabilityCrashRecoveryTest {

    private static final long ID = 1L;
    private static final long OTHER_ID = 2L;
    private static final String STALLED = "stalled";
    /** How long a call is given to return ahead of the stalled record. */
    private static final long RETURN_WINDOW_MILLIS = 2000;
    /** How long another caller's record may take while a client object is stalled. */
    private static final long OTHER_CALLER_MILLIS = 10000;
    /** The store's wait for its log, in the cases that let the wait run out. */
    private static final long SHORT_CLOSE_DELAY_MILLIS = 1000;
    /** The store's wait for its log if the configuration says nothing. */
    private static final long SHIPPED_CLOSE_DELAY_MILLIS = 30000;
    private static final int CALLERS = 8;
    private static final int CONCURRENT_WRITES = 200;
    /** A lease long enough to outlast setting up a stall, short enough to wait out. */
    private static final long BRIEF_LEASE_MILLIS = 5000;
    /**
     * Quick reaping of expired leases. The wait for calls in progress is left
     * at its two minutes, so a destroy thread that waited that long for the
     * lease expiry thread would miss the time limit.
     */
    private static final String QUICK_REAPING = "    reapingInterval = 200L;\n";

    /** A record held back while it is serialised, so before any byte of it is written. */
    private static final class Stall {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        /** Of {@link #stallAnEarlierRecord}: the stalled call and one behind it. */
        Future<?> held, behind;

        void await() throws IOException {
            entered.countDown();
            try {
                if (!release.await(60, TimeUnit.SECONDS)) {
                    throw new IOException("the stalled record was never released");
                }
            } catch (InterruptedException e) {
                throw new InterruptedIOException("interrupted while stalled");
            }
        }
    }

    private static volatile Stall stall;

    public static class Item implements Entry {
        private static final long serialVersionUID = 1L;
        public String name;
        public Item() {}
        public Item(String name) { this.name = name; }
    }

    /** A manager that is still voting. */
    @AtomicSerial
    public static class Manager implements TransactionManager, Serializable {
        private static final long serialVersionUID = 1L;
        private static final String NAME = "name";

        public static SerialForm[] serialForm() {
            return new SerialForm[] { new SerialForm(NAME, String.class) };
        }

        public static void serialize(PutArg arg, Manager m) throws IOException {
            final Stall s = stall;
            if (s != null && STALLED.equals(m.name)) s.await();
            arg.put(NAME, m.name);
            arg.writeArgs();
        }

        private final String name;

        public Manager(GetArg arg) throws IOException, ClassNotFoundException {
            this(arg.get(NAME, null, String.class));
        }

        public Manager(String name) { this.name = name; }

        @Override
        public boolean equals(Object o) {
            return o instanceof Manager && name.equals(((Manager) o).name);
        }

        @Override
        public int hashCode() { return name.hashCode(); }

        public int getState(long id) { return TransactionConstants.VOTING; }

        public void join(long id, TransactionParticipant part, long crashCount) {}
        public Created create(long lease) { throw new UnsupportedOperationException(); }
        public void commit(long id) { throw new UnsupportedOperationException(); }
        public void commit(long id, long waitFor) { throw new UnsupportedOperationException(); }
        public void abort(long id) { throw new UnsupportedOperationException(); }
        public void abort(long id, long waitFor) { throw new UnsupportedOperationException(); }
    }

    /** A listener that is slow to serialise while a stall is set. */
    @AtomicSerial
    public static class SlowListener implements RemoteEventListener, Serializable {
        private static final long serialVersionUID = 1L;
        private static final String NAME = "name";

        public static SerialForm[] serialForm() {
            return new SerialForm[] { new SerialForm(NAME, String.class) };
        }

        public static void serialize(PutArg arg, SlowListener l) throws IOException {
            final Stall s = stall;
            if (s != null) s.await();
            arg.put(NAME, l.name);
            arg.writeArgs();
        }

        private final String name;

        public SlowListener(GetArg arg) throws IOException, ClassNotFoundException {
            this(arg.get(NAME, null, String.class));
        }

        public SlowListener(String name) { this.name = name; }

        @Override
        public void notify(RemoteEvent event) {}
    }

    private static volatile LogStore lastStore;
    private static volatile LogOps lastLog;

    /** Called from the configuration file: the real store, its log remembered. */
    public static Store openStore(Configuration config) throws ConfigurationException {
        final LogStore real = new LogStore(config);
        lastStore = real;
        return new Store() {
            public LogOps setupStore(Recover space, String entryFormat) throws IOException {
                return lastLog = real.setupStore(space, entryFormat);
            }
            public void destroy() throws IOException { real.destroy(); }
            public void close() throws IOException { real.close(); }
        };
    }

    // ---- driving the server ----

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    /**
     * A store that deadlocks fails here rather than hanging the build. Where
     * every thread is goes to the output then, before the test is torn down.
     */
    @Rule
    public RuleChain timeout = RuleChain.outerRule(new TestWatcher() {
        @Override
        protected void failed(Throwable e, Description test) {
            if (e instanceof TestTimedOutException) {
                observed(test.getMethodName(), " timed out; threads:", stacks(null));
            }
        }
    }).around(Timeout.seconds(120));

    private final List<OutriggerServerWrapper> started = new ArrayList<OutriggerServerWrapper>();
    private final ExecutorService calls = Executors.newFixedThreadPool(CALLERS);
    /** Whether the last held operation returned ahead of the stalled record. */
    private boolean returnedEarly;
    /** Set in the child JVM: the stalled record, released, exits it. */
    private boolean exitFromTheStalledRecord;
    /** Undoes what a test put in place, run after it. */
    private final List<Runnable> undo = new ArrayList<Runnable>();

    @After
    public void stopServers() throws InterruptedException {
        for (Runnable r : undo) r.run();
        if (stall != null) stall.release.countDown();
        stall = null;
        calls.shutdown();
        calls.awaitTermination(30, TimeUnit.SECONDS);
        for (int i = started.size() - 1; i >= 0; i--) {
            try {
                started.get(i).destroy();
            } catch (Throwable ignored) {
                // best effort: ends the server's threads
            }
        }
    }

    private PersistentOutriggerImpl boot(File dir) throws Exception {
        return boot(dir, null);
    }

    /** A space on the directory; a null delay leaves the store's own. */
    private PersistentOutriggerImpl boot(File dir, Long maxLogCloseDelay) throws Exception {
        return boot(dir, maxLogCloseDelay, "");
    }

    /** As above, with further configuration entries, a line each. */
    private PersistentOutriggerImpl boot(File dir, Long maxLogCloseDelay, String entries)
            throws Exception {
        final StringBuilder config = new StringBuilder()
            .append("import org.apache.river.outrigger.PoisonSuperclassesRestartTest;\n")
            .append("import org.apache.river.outrigger.LogDurabilityCrashRecoveryTest;\n")
            .append("org.apache.river.outrigger {\n")
            .append("    persistenceDirectory = \"")
            .append(dir.getAbsolutePath().replace('\\', '/'))
            .append("\";\n")
            .append("    store = LogDurabilityCrashRecoveryTest.openStore(this);\n")
            .append("    serverExporter = new PoisonSuperclassesRestartTest.ProxyExporter();\n")
            .append("    initialLookupGroups = new String[]{};\n");
        if (maxLogCloseDelay != null) {
            config.append("    maxLogCloseDelay = ")
                    .append(maxLogCloseDelay.longValue())
                    .append("L;\n");
        }
        config.append(entries);
        final File f = tmp.newFile();
        Files.write(f.toPath(), config.append("}\n").toString().getBytes(StandardCharsets.UTF_8));
        final PersistentOutriggerImpl server =
                new PersistentOutriggerImpl(new String[] { f.getAbsolutePath() }, null);
        started.add(server);
        server.start();
        return server;
    }

    /**
     * Leaves a record ahead of the next operation's unwritten: a join-state
     * record that stalls while it is serialised, which the store does in the
     * record's turn. Returns once a record behind it has been seen to wait.
     * Released, it is written if <code>written</code>, with no join state in
     * it, so a space cannot recover from a copy taken after that. Otherwise it
     * fails and is never written.
     */
    private Stall stallAnEarlierRecord(boolean written) throws Exception {
        final Stall s = stall = new Stall();
        final StorableObject<?> slow = (StorableObject<?>) Proxy.newProxyInstance(
                StorableObject.class.getClassLoader(),
                new Class<?>[] { StorableObject.class }, (proxy, method, args) -> {
            if (method.getName().equals("store")) {
                s.await();
                if (exitFromTheStalledRecord) System.exit(CHILD_EXIT);
                if (!written) {
                    throw new UnsupportedOperationException("the stalled record is abandoned");
                }
            }
            return null;
        });
        s.held = calls.submit(() -> lastLog.joinStateOp(slow));
        assertStalls("the earlier record did not stall", s);
        s.behind = calls.submit(() -> lastLog.renewOp(UuidFactory.generate(), 0L));
        assertFalse("premise: a record behind the stalled one did not wait",
                finishesWithin(s.behind, RETURN_WINDOW_MILLIS));
        return s;
    }

    /** Adds a handler to a logger, to be removed after the test. */
    private void addHandler(Logger logger, Handler handler) {
        final Level level = logger.getLevel();
        logger.addHandler(handler);
        undo.add(() -> {
            logger.removeHandler(handler);
            logger.setLevel(level);
        });
    }

    /** What one logger says at WARNING, from here to the end of the test. */
    private static final class Warnings extends Handler {
        private final List<String> messages = Collections.synchronizedList(new ArrayList<String>());

        public void publish(LogRecord r) {
            if (r.getLevel() == Level.WARNING) messages.add(r.getMessage());
        }
        public void flush() {}
        public void close() {}

        void assertContains(String part) {
            synchronized (messages) {
                for (String message : messages) {
                    if (message.contains(part)) return;
                }
                fail(text("no warning says \"", part, "\" among ", messages));
            }
        }
    }

    private Warnings warnings(String loggerName) {
        final Warnings w = new Warnings();
        addHandler(Logger.getLogger(loggerName), w);
        return w;
    }

    /** Another transaction is being prepared and its manager is slow to serialise. */
    private Stall stallAPrepareRecord(PersistentOutriggerImpl server) throws Exception {
        final Manager slow = new Manager(STALLED);
        server.write(new EntryRep(new Item("slow")), new ServerTransaction(slow, OTHER_ID),
                Lease.FOREVER);
        final Stall s = stall = new Stall();
        calls.submit(() -> server.prepare(slow, OTHER_ID));
        assertStalls("the earlier record did not stall", s);
        return s;
    }

    /** The store directory as a crash at this instant would leave it. */
    private File crashImage(File dir) throws IOException {
        final Path from = dir.toPath();
        final Path to = tmp.newFolder("image").toPath();
        try (Stream<Path> paths = Files.walk(from)) {
            for (Path p : (Iterable<Path>) paths::iterator) {
                if (!p.equals(from)) Files.copy(p, to.resolve(from.relativize(p)));
            }
        }
        return to.toFile();
    }

    /**
     * Runs the operation and boots a second space from the store directory as a
     * crash just after its return would leave it. With <code>held</code> an
     * earlier record is stalled meanwhile: a call that returns without waiting
     * is copied at once, one that waits is let through after the window.
     * Without it the store is closed first, which writes whatever is pending.
     */
    private PersistentOutriggerImpl crashAfter(PersistentOutriggerImpl first, File dir,
            boolean held, Callable<?> operation) throws Exception {
        if (!held) {
            operation.call();
            lastStore.close();
            return boot(crashImage(dir));
        }
        final Stall s = stallAnEarlierRecord(false);
        final Future<?> call = calls.submit(operation);
        returnedEarly = finishesWithin(call, RETURN_WINDOW_MILLIS);
        if (!returnedEarly) {
            s.release.countDown();
            /* Timed out in 1 of 3 runs at 284ab193d (the write case,
             * 2026-12-23), cause not found. Where every thread is tells a wait
             * for the disk from a wait for a lock.
             */
            await(call, 30000);
        }
        final File image = crashImage(dir);
        s.release.countDown();
        observed("returned while an earlier record was unwritten=", returnedEarly);
        return boot(image);
    }

    /**
     * The held call waited for the record ahead of it. Checked apart from
     * recovery: a store that writes out of turn recovers the operation too.
     */
    private void assertWaited() {
        assertFalse("the call returned while an earlier record was unwritten", returnedEarly);
    }

    private static boolean finishesWithin(Future<?> call, long millis) throws Exception {
        try {
            call.get(millis, TimeUnit.MILLISECONDS);
            return true;
        } catch (TimeoutException waiting) {
            return false;
        }
    }

    /** Waits for a call that has to finish; if it does not, prints every thread first. */
    private static <T> T await(Future<T> call, long millis) throws Exception {
        try {
            return call.get(millis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException slow) {
            observed("a call did not finish within ", millis, " ms; threads:", stacks(null));
            throw slow;
        }
    }

    /** As {@link #await}, failing with the message. */
    private static void assertFinishes(String message, Future<?> call, long millis)
            throws Exception {
        try {
            await(call, millis);
        } catch (TimeoutException slow) {
            fail(message);
        }
    }

    /** The stalled record has to be reached; if it is not, prints every thread. */
    private static void assertStalls(String message, Stall s) throws InterruptedException {
        final boolean entered = s.entered.await(10, TimeUnit.SECONDS);
        if (!entered) observed(message, "; threads:", stacks(null));
        assertTrue(message, entered);
    }

    private static boolean present(PersistentOutriggerImpl server, String item) throws Exception {
        return server.read(new EntryRep(new Item(item)), null, 0, null) instanceof EntryRep;
    }

    private static String vote(PersistentOutriggerImpl server, TransactionManager mgr)
            throws Exception {
        try {
            return org.apache.river.constants.TxnConstants.getName(server.prepare(mgr, ID));
        } catch (UnknownTransactionException e) {
            return "UnknownTransactionException";
        }
    }

    private static String text(Object... parts) {
        final StringBuilder b = new StringBuilder();
        for (Object part : parts) b.append(part);
        return b.toString();
    }

    /**
     * Where the threads are: all of them, or those with the given name. Each
     * with its whole stack, the lock it waits for and who holds that.
     */
    private static String stacks(String threadName) {
        final StringBuilder b = new StringBuilder();
        for (ThreadInfo t : ManagementFactory.getThreadMXBean().dumpAllThreads(true, true)) {
            if (threadName != null && !threadName.equals(t.getThreadName())) continue;
            b.append("\n  ").append(t.getThreadName())
                    .append(" (").append(t.getThreadState()).append(")");
            if (t.getLockName() != null) b.append(" waiting for ").append(t.getLockName());
            if (t.getLockOwnerName() != null) b.append(" held by ").append(t.getLockOwnerName());
            for (StackTraceElement frame : t.getStackTrace()) b.append("\n    at ").append(frame);
            for (LockInfo held : t.getLockedSynchronizers()) b.append("\n    holds ").append(held);
        }
        return b.toString();
    }

    private static void observed(Object... parts) {
        System.out.println(text("DURABILITY OBSERVED: ", text(parts)));
    }

    // ---- write ----

    private void write(boolean held) throws Exception {
        final File dir = tmp.newFolder("space");
        final PersistentOutriggerImpl first = boot(dir);
        final PersistentOutriggerImpl second = crashAfter(first, dir, held,
                () -> first.write(new EntryRep(new Item("a")), null, Lease.FOREVER));
        final boolean recovered = present(second, "a");
        observed("write held=", held, ": entry present after restart=", recovered);
        assertTrue("an acknowledged write was lost", recovered);
        assertWaited();
    }

    @Test
    public void acknowledgedWriteSurvivesACrash() throws Exception { write(true); }

    @Test
    public void controlWriteSurvivesACrashOnceTheStoreIsClosed() throws Exception { write(false); }

    // ---- take ----

    private void take(boolean held) throws Exception {
        final File dir = tmp.newFolder("space");
        final PersistentOutriggerImpl first = boot(dir);
        first.write(new EntryRep(new Item("a")), null, Lease.FOREVER);
        final PersistentOutriggerImpl second = crashAfter(first, dir, held, () -> {
            assertTrue(first.take(new EntryRep(new Item("a")), null, 0, null) instanceof EntryRep);
            return null;
        });
        final boolean back = present(second, "a");
        observed("take held=", held, ": taken entry back after restart=", back);
        assertTrue("an acknowledged take was undone: the entry can be taken twice", !back);
        assertWaited();
    }

    @Test
    public void acknowledgedTakeSurvivesACrash() throws Exception { take(true); }

    @Test
    public void controlTakeSurvivesACrashOnceTheStoreIsClosed() throws Exception { take(false); }

    // ---- prepare ----

    private void prepare(boolean held) throws Exception {
        final File dir = tmp.newFolder("space");
        final Manager mgr = new Manager("mgr");
        final PersistentOutriggerImpl first = boot(dir);
        first.write(new EntryRep(new Item("a")), new ServerTransaction(mgr, ID), Lease.FOREVER);
        final PersistentOutriggerImpl second = crashAfter(first, dir, held, () -> {
            assertEquals(TransactionConstants.PREPARED, first.prepare(mgr, ID));
            return null;
        });
        final String after = vote(second, mgr);
        observed("prepare held=", held, ": voted PREPARED; after restart=", after);
        assertEquals("a PREPARED vote was forgotten",
                org.apache.river.constants.TxnConstants.getName(TransactionConstants.PREPARED),
                after);
        assertWaited();
    }

    @Test
    public void preparedVoteSurvivesACrash() throws Exception { prepare(true); }

    @Test
    public void controlPreparedVoteSurvivesACrashOnceTheStoreIsClosed() throws Exception {
        prepare(false);
    }

    // ---- commit ----

    private void commit(boolean held) throws Exception {
        final File dir = tmp.newFolder("space");
        final Manager mgr = new Manager("mgr");
        final PersistentOutriggerImpl first = boot(dir);
        first.write(new EntryRep(new Item("a")), new ServerTransaction(mgr, ID), Lease.FOREVER);
        assertEquals(TransactionConstants.PREPARED, first.prepare(mgr, ID));
        final PersistentOutriggerImpl second = crashAfter(first, dir, held, () -> {
            first.commit(mgr, ID);
            return null;
        });
        final boolean visible = present(second, "a");
        observed("commit held=", held, ": committed entry visible after restart=", visible,
                visible ? "" : text("; vote=", vote(second, mgr)));
        assertTrue("an acknowledged commit was lost", visible);
        assertWaited();
    }

    @Test
    public void acknowledgedCommitSurvivesACrash() throws Exception { commit(true); }

    @Test
    public void controlCommitSurvivesACrashOnceTheStoreIsClosed() throws Exception {
        commit(false);
    }

    // ---- many callers, and a closed store ----

    /** Records are written by their callers, so this fails if they are not kept apart. */
    @Test
    public void writesFromManyThreadsAreAllRecovered() throws Exception {
        final File dir = tmp.newFolder("space");
        final PersistentOutriggerImpl first = boot(dir);
        final List<Callable<long[]>> writes = new ArrayList<Callable<long[]>>();
        for (int i = 0; i < CONCURRENT_WRITES; i++) {
            final String name = Integer.toString(i);
            writes.add(() -> first.write(new EntryRep(new Item(name)), null, Lease.FOREVER));
        }
        for (Future<long[]> written : calls.invokeAll(writes, 60, TimeUnit.SECONDS)) {
            if (written.isCancelled()) observed("a write timed out; threads:", stacks(null));
            written.get();
        }
        lastStore.close();
        final PersistentOutriggerImpl second = boot(crashImage(dir));
        for (int i = 0; i < CONCURRENT_WRITES; i++) {
            assertTrue(text("write lost: ", i), present(second, Integer.toString(i)));
        }
    }

    /**
     * A transaction manager is the client's object, and code of its class runs
     * when the prepare record is serialised. A slow one holds up its own
     * caller, not the records of the others.
     */
    @Test
    public void aManagerSlowToSerialiseDoesNotHoldUpAnotherCaller() throws Exception {
        final PersistentOutriggerImpl first = boot(tmp.newFolder("space"));
        final Stall s = stallAPrepareRecord(first);
        final Future<?> write = calls.submit(
                () -> first.write(new EntryRep(new Item("a")), null, Lease.FOREVER));
        final boolean waited = !finishesWithin(write, OTHER_CALLER_MILLIS);
        if (waited) observed("another caller's write is stuck; threads:", stacks(null));
        s.release.countDown();
        observed("another caller's write waited for a stalled manager=", waited);
        assertFalse("another caller's write waited for a manager that is slow to serialise",
                waited);
    }

    /** As for a manager: a listener is the client's object too. */
    @Test
    public void aListenerSlowToSerialiseDoesNotHoldUpAnotherCaller() throws Exception {
        final PersistentOutriggerImpl first = boot(tmp.newFolder("space"));
        final Stall s = stall = new Stall();
        final Future<?> registration = calls.submit(() -> first.notify(
                new EntryRep(new Item("l")), null, new SlowListener("l"), Lease.FOREVER, null));
        assertStalls("the registration did not stall", s);
        final Future<?> write = calls.submit(
                () -> first.write(new EntryRep(new Item("a")), null, Lease.FOREVER));
        final boolean waited = !finishesWithin(write, OTHER_CALLER_MILLIS);
        if (waited) observed("another caller's write is stuck; threads:", stacks(null));
        s.release.countDown();
        await(registration, 30000);
        observed("another caller's write waited for a stalled listener=", waited);
        assertFalse("another caller's write waited for a listener that is slow to serialise",
                waited);
    }

    @Test(expected = RejectedExecutionException.class)
    public void aWriteAfterTheStoreIsClosedIsRefused() throws Exception {
        final PersistentOutriggerImpl first = boot(tmp.newFolder("space"));
        lastStore.close();
        first.write(new EntryRep(new Item("a")), null, Lease.FOREVER);
    }

    /**
     * A commit that the log refuses leaves the transaction in the table, for
     * its manager to ask again. Removed, it would be answered with
     * UnknownTransactionException, which a manager may take for a commit that
     * has been done.
     */
    @Test
    public void aCommitRefusedByAClosedLogKeepsTheTransaction() throws Exception {
        final Manager mgr = new Manager("mgr");
        final PersistentOutriggerImpl first = boot(tmp.newFolder("space"));
        first.write(new EntryRep(new Item("a")), new ServerTransaction(mgr, ID), Lease.FOREVER);
        assertEquals(TransactionConstants.PREPARED, first.prepare(mgr, ID));
        lastStore.close();
        try {
            first.commit(mgr, ID);
            fail("a commit was accepted by a closed log");
        } catch (RejectedExecutionException expected) {
            observed("a commit was refused");
        }
        assertEquals("the transaction was forgotten",
                org.apache.river.constants.TxnConstants.getName(TransactionConstants.PREPARED),
                vote(first, mgr));
    }

    // ---- closing and destroying while a record is being written ----

    /**
     * The limit the store works to, as it reports it: the shipped one is too
     * long to sit through.
     */
    @Test
    public void theStoreWaitsThirtySecondsForItsLogUnlessConfigured() throws Exception {
        final List<Object> limits = Collections.synchronizedList(new ArrayList<Object>());
        final Logger storeLogger = Logger.getLogger(OutriggerServerImpl.storeLoggerName);
        final Level level = storeLogger.getLevel();
        final Handler handler = new Handler() {
            public void publish(LogRecord r) {
                if (r.getLevel() == Level.CONFIG && r.getMessage().contains("for the log")) {
                    limits.add(r.getParameters()[0]);
                }
            }
            public void flush() {}
            public void close() {}
        };
        storeLogger.addHandler(handler);
        storeLogger.setLevel(Level.CONFIG);
        try {
            boot(tmp.newFolder("space"));
            boot(tmp.newFolder("other"), SHORT_CLOSE_DELAY_MILLIS);
        } finally {
            storeLogger.setLevel(level);
            storeLogger.removeHandler(handler);
        }
        assertEquals(Arrays.<Object>asList(SHIPPED_CLOSE_DELAY_MILLIS, SHORT_CLOSE_DELAY_MILLIS),
                limits);
    }

    private static void assertRefused(PersistentOutriggerImpl server) throws Exception {
        try {
            server.write(new EntryRep(new Item("late")), null, Lease.FOREVER);
            fail("a write was accepted by a closed log");
        } catch (RejectedExecutionException expected) {
            observed("a later write was refused");
        }
    }

    /**
     * close() lets the record being written, and those waiting for their turn,
     * finish, and the log refuses the ones that come after.
     */
    @Test
    public void closeWaitsForTheRecordsAheadOfIt() throws Exception {
        final File dir = tmp.newFolder("space");
        final PersistentOutriggerImpl first = boot(dir);
        final Stall s = stallAnEarlierRecord(false);
        final Future<?> write = calls.submit(
                () -> first.write(new EntryRep(new Item("a")), null, Lease.FOREVER));
        assertFalse("the write did not wait its turn",
                finishesWithin(write, RETURN_WINDOW_MILLIS));
        final Future<?> close = calls.submit(() -> {
            lastStore.close();
            return null;
        });
        final boolean closedEarly = finishesWithin(close, RETURN_WINDOW_MILLIS);
        s.release.countDown();
        assertFalse("close() returned while a record was being written", closedEarly);
        await(write, 30000);
        await(close, 30000);
        assertRefused(first);
        assertTrue("the write that close() waited for was lost",
                present(boot(crashImage(dir)), "a"));
    }

    /**
     * Lets a stalled record go once close() or destroy() has given up on it.
     * The record must still be written in full, then the log takes no other,
     * and its thread closes the file.
     */
    private void assertTheStalledRecordIsWrittenAndTheLogClosed(Stall s,
            PersistentOutriggerImpl server, File dir) throws Exception {
        final long before = bytesLogged(dir);
        s.release.countDown();
        await(s.held, 30000);
        try {
            await(s.behind, 30000);
            fail("a record that was waiting was accepted by a closed log");
        } catch (ExecutionException e) {
            assertTrue(text("the waiting record failed: ", e.getCause()),
                    e.getCause() instanceof RejectedExecutionException);
        }
        assertTrue("the record in progress was not written", bytesLogged(dir) > before);
        assertRefused(server);
        /* Windows will not delete a file that is open; elsewhere this passes
         * whether or not the file was closed.
         */
        for (File file : dir.listFiles()) {
            assertTrue(text("still open: ", file), file.delete());
        }
    }

    private static long bytesLogged(File dir) {
        long bytes = 0;
        for (File file : dir.listFiles()) {
            if (file.getName().startsWith("LogStore.")) bytes += file.length();
        }
        return bytes;
    }

    /**
     * An I/O failure exits the JVM with the lock held, and the shutdown hook
     * calls close(). So close() gives up after a while, and leaves the file to
     * the writer: closing it under one would fail its write.
     */
    @Test
    public void closeGivesUpOnARecordThatDoesNotFinish() throws Exception {
        final File dir = tmp.newFolder("space");
        final PersistentOutriggerImpl first = boot(dir, SHORT_CLOSE_DELAY_MILLIS);
        final Stall s = stallAnEarlierRecord(true);
        final Future<?> close = calls.submit(() -> {
            lastStore.close();
            return null;
        });
        assertFinishes("close() waited without limit", close, OTHER_CALLER_MILLIS);
        assertTheStalledRecordIsWrittenAndTheLogClosed(s, first, dir);
    }

    /** What the call threw, or null. It has to finish within the time limit. */
    private static Throwable failureOf(Future<?> call) throws Exception {
        return failureWithin(call, OTHER_CALLER_MILLIS);
    }

    /** Whether a call ends in time, by returning or by throwing. */
    private static boolean finishesOrFails(Future<?> call, long millis) throws Exception {
        try {
            return finishesWithin(call, millis);
        } catch (ExecutionException e) {
            return true;
        }
    }

    private static Throwable failureWithin(Future<?> call, long millis) throws Exception {
        try {
            await(call, millis);
            return null;
        } catch (ExecutionException e) {
            return e.getCause();
        }
    }

    /**
     * destroy() does not delete a log that a record is being written to. It
     * says so, also from an interrupted thread, which stays interrupted.
     */
    @Test
    public void destroyGivesUpOnARecordThatDoesNotFinish() throws Exception {
        final File dir = tmp.newFolder("space");
        final PersistentOutriggerImpl first = boot(dir, SHORT_CLOSE_DELAY_MILLIS);
        final Stall s = stallAnEarlierRecord(true);
        final Future<Boolean> destroy = calls.submit(() -> {
            Thread.currentThread().interrupt();
            try {
                lastStore.destroy();
                throw new AssertionError("destroy() reported success");
            } catch (IOException busy) {
                observed("destroy() threw ", busy);
            }
            return Thread.interrupted();
        });
        assertTrue("the interrupt was lost",
                await(destroy, OTHER_CALLER_MILLIS));
        assertTheStalledRecordIsWrittenAndTheLogClosed(s, first, dir);
    }

    /**
     * A destroy() that gives up deletes nothing: the snapshot holds what the
     * log files no longer need to, and without it a space started on the
     * directory would have only part of the store.
     */
    @Test
    public void destroyThatGivesUpLeavesAStoreThatRestarts() throws Exception {
        final File dir = tmp.newFolder("space");
        boot(dir).write(new EntryRep(new Item("old")), null, Lease.FOREVER);
        lastStore.close();
        final PersistentOutriggerImpl second = boot(dir, SHORT_CLOSE_DELAY_MILLIS);
        second.write(new EntryRep(new Item("new")), null, Lease.FOREVER);
        final Stall s = stallAnEarlierRecord(false);
        final List<String> files = Arrays.asList(dir.list());
        assertTrue(text("premise: no snapshot to lose among ", files),
                files.stream().anyMatch(name -> name.startsWith("Snapshot.")));

        final Throwable failure = failureOf(calls.submit(() -> {
            lastStore.destroy();
            return null;
        }));

        final List<String> left = Arrays.asList(dir.list());
        observed("destroy() that gave up threw ", failure, "; files left=", left);
        assertTrue(text("destroy() did not say the store is busy: ", failure),
                failure instanceof IOException);
        assertTrue(text("destroy() deleted part of the store, left ", left, " of ", files),
                left.containsAll(files));
        final PersistentOutriggerImpl third = boot(crashImage(dir));
        assertTrue("an entry in the snapshot was lost", present(third, "old"));
        assertTrue("an entry in the log was lost", present(third, "new"));
        s.release.countDown();
        assertRefused(second);
    }

    // ---- destroying through the server, as an administrator does ----

    /**
     * Destroys the space through the server while a record is stalled, and
     * says whether the store gave up within the time limit. The cases above
     * call destroy() on the store; here the server's destroy thread has to
     * get that far.
     */
    private boolean storeGivesUpWhenTheServerIsDestroyed(PersistentOutriggerImpl server)
            throws Exception {
        final CountDownLatch gaveUp = new CountDownLatch(1);
        final Logger storeLogger = Logger.getLogger(OutriggerServerImpl.storeLoggerName);
        final Handler handler = new Handler() {
            public void publish(LogRecord r) {
                if (r.getLevel() == Level.WARNING && r.getMessage().contains("left intact")) {
                    gaveUp.countDown();
                }
            }
            public void flush() {}
            public void close() {}
        };
        storeLogger.addHandler(handler);
        try {
            server.destroy();
            final boolean inTime = gaveUp.await(OTHER_CALLER_MILLIS, TimeUnit.MILLISECONDS);
            if (!inTime) observed("the store did not give up; threads:", stacks(null));
            return inTime;
        } finally {
            storeLogger.removeHandler(handler);
        }
    }

    /** The control for the next case: nothing else is waiting for the log. */
    @Test
    public void destroyThroughTheServerGivesUpOnARecordThatDoesNotFinish() throws Exception {
        final PersistentOutriggerImpl first =
                boot(tmp.newFolder("space"), SHORT_CLOSE_DELAY_MILLIS, QUICK_REAPING);
        final Stall s = stallAnEarlierRecord(true);
        final boolean gaveUp = storeGivesUpWhenTheServerIsDestroyed(first);
        s.release.countDown();
        assertTrue("the server's destroy did not get to the store's time limit", gaveUp);
    }

    /**
     * A lease that runs out is recorded by the server's expiration thread,
     * which waits for the log like any caller. The destroy thread must not
     * wait for it without limit: the store's own limit comes after it.
     */
    @Test
    public void destroyThroughTheServerGivesUpWhileALeaseExpiryWaitsForTheLog() throws Exception {
        final PersistentOutriggerImpl first =
                boot(tmp.newFolder("space"), SHORT_CLOSE_DELAY_MILLIS, QUICK_REAPING);
        final long expires = System.currentTimeMillis() + BRIEF_LEASE_MILLIS;
        first.write(new EntryRep(new Item("brief")), null, BRIEF_LEASE_MILLIS);
        final Stall s = stallAnEarlierRecord(true);
        final long left = expires - System.currentTimeMillis();
        assertTrue("premise: the lease ran out before the record was stalled", left > 0);
        Thread.sleep(left + 1500);
        assertFalse("premise: the lease did not run out", present(first, "brief"));
        final String expiry = stacks("Expiration Op Queue");
        assertTrue(text("premise: no lease expiry is waiting for the log:", expiry),
                expiry.contains("LogOutputFile.record"));

        final boolean gaveUp = storeGivesUpWhenTheServerIsDestroyed(first);
        s.release.countDown();
        assertTrue("the server's destroy waited for a lease expiry that was waiting for the log",
                gaveUp);
    }

    /**
     * A log that a starting space has read into its snapshot is deleted, and
     * destroy() leaves nothing behind: a space started on the directory later
     * reads any log file it finds. Windows does not delete a file that is
     * open, so this fails there if the log is read and not closed; elsewhere
     * it passes either way.
     */
    @Test
    public void aLogReadAtTheStartIsDeletedAndDestroyLeavesNoFile() throws Exception {
        final File dir = tmp.newFolder("space");
        boot(dir).write(new EntryRep(new Item("old")), null, Lease.FOREVER);
        lastStore.close();
        final PersistentOutriggerImpl second = boot(dir);
        assertTrue("premise: the entry was not recovered", present(second, "old"));
        final List<String> logs = new ArrayList<String>();
        for (String name : dir.list()) {
            if (name.startsWith("LogStore.")) logs.add(name);
        }
        lastStore.destroy();
        final String[] left = dir.list();
        final Object leftNow = left == null ? "no directory" : Arrays.asList(left);
        observed("log files after the restart=", logs, "; after destroy()=", leftNow);
        assertEquals(text("the log read at the start was not deleted: ", logs), 1, logs.size());
        assertTrue(text("destroy() left ", leftNow), left == null);
    }

    // ---- a destroy that cannot delete a file ----

    /** Puts in the store a directory with a file in it: no delete of it succeeds, anywhere. */
    private static void addUndeletable(File dir, String name) throws IOException {
        final File f = new File(dir, name);
        assertTrue(f.mkdir());
        assertTrue(new File(f, "held").createNewFile());
    }

    /** A space started again on its directory, so that its snapshot holds an entry. */
    private File spaceWithASnapshot() throws Exception {
        final File dir = tmp.newFolder("space");
        boot(dir).write(new EntryRep(new Item("old")), null, Lease.FOREVER);
        lastStore.close();
        boot(dir);
        return dir;
    }

    private static List<String> named(File dir, String prefix) {
        final List<String> names = new ArrayList<String>();
        for (String name : dir.list()) {
            if (name.startsWith(prefix)) names.add(name);
        }
        return names;
    }

    /** What destroy() on the store says when it fails, as it has to here. */
    private static String refusalOfDestroy() {
        try {
            lastStore.destroy();
        } catch (IOException e) {
            observed("destroy() threw ", e);
            return e.getMessage();
        }
        throw new AssertionError("destroy() reported success with a file left");
    }

    /**
     * Log files without their snapshot would recover as part of the space, so
     * while one cannot be deleted the snapshot stays, and the caller is told.
     * Logs are deleted newest first, so the older ones stay with it: a gap
     * among them would lose what a later take or commit depends on.
     */
    @Test
    public void destroyThatCannotDeleteALogSaysSoAndKeepsTheSnapshot() throws Exception {
        final File dir = spaceWithASnapshot();
        addUndeletable(dir, "LogStore.99");
        final Set<String> logs = new HashSet<String>(named(dir, "LogStore."));
        assertTrue(text("premise: no log older than the one added: ", logs), logs.size() > 1);
        final String message = refusalOfDestroy();
        assertTrue(message, message.contains("LogStore.99"));
        assertEquals("a log older than the one that stays was deleted",
                logs, new HashSet<String>(named(dir, "LogStore.")));
        assertFalse("the snapshot was deleted", named(dir, "Snapshot.").isEmpty());
    }

    /** What is not the store's keeps the directory, and destroy() says so. */
    @Test
    public void destroyThatLeavesTheDirectorySaysSo() throws Exception {
        final File dir = spaceWithASnapshot();
        assertTrue(new File(dir, "foreign").createNewFile());
        final String message = refusalOfDestroy();
        assertTrue(message, message.contains("foreign"));
        assertEquals(Collections.singletonList("foreign"), Arrays.asList(dir.list()));
    }

    @Test
    public void destroyThatCannotDeleteASnapshotSaysSo() throws Exception {
        final File dir = spaceWithASnapshot();
        addUndeletable(dir, "Snapshot.99");
        final String message = refusalOfDestroy();
        assertTrue(message, message.contains("Snapshot.99"));
        assertEquals(Collections.<String>emptyList(), named(dir, "LogStore."));
        assertEquals(Collections.singletonList("Snapshot.99"), named(dir, "Snapshot."));
    }

    // ---- threads that are behind a stalled record ----

    /**
     * A renewal keeps the entry locked while it waits for the log, and the
     * entry reaper locks every entry. Returns with both waiting.
     */
    private Stall renewalAndReaperBehindAStalledRecord(PersistentOutriggerImpl server)
            throws Exception {
        final long[] w = server.write(new EntryRep(new Item("held")), null, Lease.FOREVER);
        final Stall s = stallAnEarlierRecord(true);
        final Future<?> renewal = calls.submit(
                () -> server.renew(UuidFactory.create(w[1], w[2]), 60000L));
        assertFalse("premise: the renewal did not wait",
                finishesWithin(renewal, RETURN_WINDOW_MILLIS));
        final String reaper = stacks("Entry Reaping Thread");
        assertTrue(text("premise: the reaper is not waiting for the entry:", reaper),
                reaper.contains("(BLOCKED)"));
        return s;
    }

    /**
     * The reaper is waited for no longer than the log: the destroy thread must
     * still get to the store, and says which thread it left behind.
     */
    @Test
    public void destroyThroughTheServerGivesUpWhileARenewalWaitsForTheLog() throws Exception {
        final PersistentOutriggerImpl first =
                boot(tmp.newFolder("space"), SHORT_CLOSE_DELAY_MILLIS, QUICK_REAPING);
        final Stall s = renewalAndReaperBehindAStalledRecord(first);
        final Warnings warnings = warnings(OutriggerServerImpl.lifecycleLoggerName);

        final boolean gaveUp = storeGivesUpWhenTheServerIsDestroyed(first);
        s.release.countDown();
        assertTrue("the server's destroy waited for a reaper behind a renewal", gaveUp);
        warnings.assertContains("Entry Reaping Thread is still running");
    }

    /**
     * With a delay of zero the destroy thread still waits for the reapers, so
     * that a record that finishes late does not make it leave the store.
     */
    @Test
    public void destroyWithAZeroDelayWaitsForAReaperBehindALateRecord() throws Exception {
        final File dir = tmp.newFolder("space");
        final PersistentOutriggerImpl first = boot(dir, 0L, QUICK_REAPING);
        final Stall s = renewalAndReaperBehindAStalledRecord(first);

        first.destroy();
        assertFalse("the destroy thread did not wait for the reaper",
                destroyThreadEndsWithin(RETURN_WINDOW_MILLIS));
        s.release.countDown();
        assertDestroyEnds(OTHER_CALLER_MILLIS, "destroy did not end once the record had:");
        assertFalse(text("destroy() left the store: ", Arrays.toString(dir.list())),
                dir.exists());
    }

    /**
     * An I/O failure exits the JVM with the log held, and the shutdown hook
     * waits for the reapers. The child JVM here does the same.
     */
    @Test
    public void exitFromInsideARecordEndsTheJvmWhileARenewalWaits() throws Exception {
        assertChildJvmExits("the child JVM did not exit from inside its record:\n");
    }

    /** Runs {@link #main} with the arguments and expects it to exit with CHILD_EXIT. */
    private void assertChildJvmExits(String wrongExit, String... args) throws Exception {
        final File childTmp = tmp.newFolder("child");
        final List<String> command = new ArrayList<String>();
        command.add(new File(new File(System.getProperty("java.home"), "bin"), "java").getPath());
        for (String argument : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
            // The child could not listen on a debugger's port a second time.
            if (!argument.startsWith("-agentlib:jdwp") && !argument.startsWith("-Xrunjdwp")
                    && !argument.equals("-Xdebug")) {
                command.add(argument);
            }
        }
        command.add("-Djava.rmi.server.RMIClassLoaderSpi=default");
        command.add(text("-Djava.io.tmpdir=", childTmp.getAbsolutePath()));
        command.add("-cp");
        command.add(System.getProperty("java.class.path"));
        command.add(LogDurabilityCrashRecoveryTest.class.getName());
        command.addAll(Arrays.asList(args));
        final File output = tmp.newFile();
        final ProcessBuilder builder = new ProcessBuilder(command)
                .redirectErrorStream(true).redirectOutput(output);
        // The environment can name a debugger's port too.
        builder.environment().keySet().removeAll(
                Arrays.asList("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS"));
        final Process child = builder.start();
        final boolean exited = child.waitFor(90, TimeUnit.SECONDS);
        if (!exited) child.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
        final String said = new String(Files.readAllBytes(output.toPath()),
                StandardCharsets.ISO_8859_1);
        assertTrue(text("the child JVM did not end:\n", said), exited);
        assertEquals(text(wrongExit, said),
                CHILD_EXIT, child.exitValue());
    }

    /** What the child JVM exits with from inside a record. */
    private static final int CHILD_EXIT = 3;
    /** How long the child JVM has to end before it says where it is and halts. */
    private static final long CHILD_HUNG_MILLIS = 30000;

    /**
     * The child of exitFromInsideARecordEndsTheJvmWhileARenewalWaits: a record
     * that calls System.exit, as LogOutputFileImpl does on an I/O error, with a
     * renewal and the entry reaper waiting behind it.
     */
    public static void main(String[] args) throws Exception {
        final LogDurabilityCrashRecoveryTest t = new LogDurabilityCrashRecoveryTest();
        t.tmp.create();
        if (args.length > 0 && args[0].equals("listeners")) {
            listenersHeld = new CountDownLatch(1);
            t.journalBehindListeners(t.transientBoot(SHORT_CLOSE_DELAY_MILLIS, QUICK_REAPING));
            startWatchdog();
            System.exit(CHILD_EXIT);
        }
        t.exitFromTheStalledRecord = true;
        final Stall s = t.renewalAndReaperBehindAStalledRecord(
                t.boot(t.tmp.newFolder("space"), SHORT_CLOSE_DELAY_MILLIS, QUICK_REAPING));
        startWatchdog();
        s.release.countDown();
        // The exit ends this; without it, fail rather than return normally.
        Thread.sleep(2 * CHILD_HUNG_MILLIS);
        Runtime.getRuntime().halt(98);
    }

    /** Halts the child JVM, saying where its threads are, if it does not end. */
    private static void startWatchdog() {
        final Thread watchdog = new Thread(() -> {
            try {
                Thread.sleep(CHILD_HUNG_MILLIS);
            } catch (InterruptedException e) {
                return;
            }
            observed("the JVM has not ended; threads:", stacks(null));
            Runtime.getRuntime().halt(99);
        });
        watchdog.setDaemon(true);
        watchdog.start();
    }

    // ---- a snapshot writer that does not finish ----

    /** Log records to a file, so that a few writes give the writer a log to take up. */
    private static final String ONE_RECORD_A_LOG = "    maxOps = 1;\n";

    /**
     * Whether this is said by the snapshot writer of a space this case booted,
     * as it takes up a log. The thread that starts a space says it too, and so
     * may a writer an earlier case left behind; both are let through.
     */
    private boolean isThisCasesSnapshotWriter(LogRecord r) {
        final Thread t = Thread.currentThread();
        return r.getMessage() != null && r.getMessage().startsWith("processing")
                && t.getClass().getSimpleName().equals("ConsumerThread")
                && !threadsBefore.contains(t);
    }

    /**
     * Holds the thread that writes snapshots as it takes up its next log, as a
     * disk that has stopped would: an interrupt does not release it.
     */
    private Stall stallTheSnapshotWriter(PersistentOutriggerImpl server) throws Exception {
        final Stall s = new Stall();
        undo.add(s.release::countDown);
        final Logger storeLogger = Logger.getLogger(OutriggerServerImpl.storeLoggerName);
        addHandler(storeLogger, new Handler() {
            public void publish(LogRecord r) {
                if (!isThisCasesSnapshotWriter(r)) return;
                s.entered.countDown();
                while (true) {
                    try {
                        s.release.await();
                        return;
                    } catch (InterruptedException ignored) {
                        // a stopped disk does not answer an interrupt either
                    }
                }
            }
            public void flush() {}
            public void close() {}
        });
        // Set after addHandler, which keeps the level to put back.
        storeLogger.setLevel(Level.FINE);
        // A write can come while the writer is busy, and it misses that log.
        // At least one is made: the writer can stall on a log from the start.
        int writes = 0;
        do {
            server.write(new EntryRep(new Item("old")), null, Lease.FOREVER);
        } while (++writes < 100 && !s.entered.await(100, TimeUnit.MILLISECONDS));
        assertStalls("the snapshot writer did not stall", s);
        return s;
    }

    /** The shutdown hook closes the store, so close() must not wait without limit. */
    @Test
    public void closeGivesUpOnASnapshotWriterThatDoesNotFinish() throws Exception {
        final PersistentOutriggerImpl first =
                boot(tmp.newFolder("space"), SHORT_CLOSE_DELAY_MILLIS, ONE_RECORD_A_LOG);
        stallTheSnapshotWriter(first);
        final Warnings warnings = warnings(OutriggerServerImpl.storeLoggerName);

        assertFinishes("close() waited for the snapshot writer", calls.submit(() -> {
            lastStore.close();
            return null;
        }), OTHER_CALLER_MILLIS);
        warnings.assertContains("LogStore snapshot writer is still running");
    }

    /** It would write the snapshot again, of a space that was destroyed. */
    @Test
    public void destroyDeletesNothingWhileTheSnapshotWriterRuns() throws Exception {
        final File dir = tmp.newFolder("space");
        final PersistentOutriggerImpl first =
                boot(dir, SHORT_CLOSE_DELAY_MILLIS, ONE_RECORD_A_LOG);
        stallTheSnapshotWriter(first);
        final List<String> files = Arrays.asList(dir.list());

        // Waited for past its limit, so that the files are what is judged.
        final Throwable failure = failureWithin(calls.submit(() -> {
            lastStore.destroy();
            return null;
        }), 90000);

        final String[] now = dir.list();
        final List<String> left = now == null
                ? Collections.<String>emptyList() : Arrays.asList(now);
        assertTrue(text("destroy() deleted part of the store, left ", left, " of ", files),
                left.containsAll(files));
        assertTrue(text("destroy() did not say the store is busy: ", failure),
                failure instanceof IOException && failure.getMessage().contains("left intact"));
        assertTrue("an entry was lost", present(boot(crashImage(dir)), "old"));
    }

    /** With a record stalled as well, the wait for the writer is still limited. */
    @Test
    public void destroyGivesUpWithARecordAndTheSnapshotWriterStalled() throws Exception {
        final PersistentOutriggerImpl first =
                boot(tmp.newFolder("space"), SHORT_CLOSE_DELAY_MILLIS, ONE_RECORD_A_LOG);
        final Stall writer = stallTheSnapshotWriter(first);
        final Stall record = stallAnEarlierRecord(true);
        final Warnings warnings = warnings(OutriggerServerImpl.storeLoggerName);
        try {
            final Future<?> destroy = calls.submit(() -> {
                lastStore.destroy();
                return null;
            });
            assertTrue("destroy() waited for the snapshot writer past its limit",
                    finishesOrFails(destroy, OTHER_CALLER_MILLIS));
            final Throwable failure = failureOf(destroy);
            assertTrue(text("destroy() did not say the store is busy: ", failure),
                    failure instanceof IOException);
            warnings.assertContains("A snapshot is still being written");
        } finally {
            writer.release.countDown();
            record.release.countDown();
        }
    }

    /** A space that is not persistent reads the delay, so a negative one is refused. */
    @Test
    public void aTransientSpaceRefusesANegativeLogCloseDelay() throws Exception {
        Throwable thrown = null;
        try {
            transientBoot(-1L, "");
        } catch (Throwable t) {
            thrown = t;
        }
        if (thrown == null) {
            started.get(started.size() - 1).destroy();
            fail("a transient space started with a negative maxLogCloseDelay");
        }
        Throwable cause = thrown;
        while (cause != null && !(cause instanceof ConfigurationException)) {
            cause = cause.getCause();
        }
        observed("a negative maxLogCloseDelay was refused with ", thrown);
        assertTrue(text("no ConfigurationException in ", thrown), cause != null);
    }

    // ---- a record that cannot be written ----

    /** Writes, stops the space cleanly and boots it again. */
    private void cleanRestart(PersistentOutriggerImpl first, File dir, String label)
            throws Exception {
        first.write(new EntryRep(new Item("a")), null, Lease.FOREVER);
        lastStore.close();

        Throwable failure = null;
        boolean recovered = false;
        try {
            recovered = present(boot(dir), "a");
        } catch (Throwable t) {
            failure = t;
        }
        Throwable root = failure;
        while (root != null && root.getCause() != null) root = root.getCause();
        observed(label, ": restart failure root cause=", root, "; entry recovered=", recovered);
        assertTrue(text("the space did not restart with its entry: ", failure), recovered);

    }

    private static final String UNSTORABLE = "cannot be stored";

    /** One of each record that carries an object, none of which can be stored. */
    @Test
    public void aRecordThatCannotBeWrittenIsLoggedAndLeavesTheLogReadable() throws Exception {
        final File dir = tmp.newFolder("space");
        final PersistentOutriggerImpl first = boot(dir);
        final List<Throwable> logged = Collections.synchronizedList(new ArrayList<Throwable>());
        final Logger storeLogger = Logger.getLogger(OutriggerServerImpl.storeLoggerName);
        final Handler handler = new Handler() {
            public void publish(LogRecord r) {
                if (r.getLevel() == Level.SEVERE && r.getThrown() != null
                        && UNSTORABLE.equals(r.getThrown().getMessage())) {
                    logged.add(r.getThrown());
                }
            }
            public void flush() {}
            public void close() {}
        };
        final StorableResource<?> bad = (StorableResource<?>) Proxy.newProxyInstance(
                StorableResource.class.getClassLoader(),
                new Class<?>[] { StorableResource.class }, (proxy, method, args) -> {
            if (method.getName().equals("store")) {
                throw new UnsupportedOperationException(UNSTORABLE);
            }
            return null;
        });
        storeLogger.addHandler(handler);
        try {
            lastLog.joinStateOp(bad);
            lastLog.writeOp(bad, null);
            lastLog.writeOp(new StorableResource[] { bad }, null);
            lastLog.registerOp(bad, "type", new StorableObject[0]);
            lastLog.prepareOp(Long.valueOf(ID), bad);
            cleanRestart(first, dir, "unstorable records");
        } finally {
            storeLogger.removeHandler(handler);
        }
        assertEquals("every record that was not written is logged", 5, logged.size());
    }

    /** Nothing injected: the space as configured, join state included. */
    @Test
    public void aSpaceWithTheDefaultAttributesRestarts() throws Exception {
        final File dir = tmp.newFolder("space");
        cleanRestart(boot(dir), dir, "default attributes, clean restart");
    }

    // ---- listeners that do not answer, and logs waiting for the snapshot writer ----

    /** Counted down to let the deliveries to a {@link BlockedListener} return. */
    private static volatile CountDownLatch listenersHeld;

    /** A listener that does not answer, and takes no notice of an interrupt. */
    @AtomicSerial
    public static class BlockedListener implements RemoteEventListener, Serializable {
        private static final long serialVersionUID = 1L;
        private static final String NAME = "name";

        public static SerialForm[] serialForm() {
            return new SerialForm[] { new SerialForm(NAME, String.class) };
        }

        public static void serialize(PutArg arg, BlockedListener l) throws IOException {
            arg.put(NAME, l.name);
            arg.writeArgs();
        }

        private final String name;

        public BlockedListener(GetArg arg) throws IOException, ClassNotFoundException {
            this(arg.get(NAME, null, String.class));
        }

        public BlockedListener(String name) { this.name = name; }

        @Override
        public void notify(RemoteEvent event) {
            awaitDespiteInterrupts(listenersHeld);
        }
    }

    /**
     * Waits for the latch and takes no notice of an interrupt, which the
     * thread keeps.
     */
    private static void awaitDespiteInterrupts(CountDownLatch latch) {
        boolean interrupted = false;
        while (true) {
            try {
                latch.await();
                break;
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    /**
     * An executor that does not return from execute while the listeners are
     * held. Called from the configuration file.
     */
    public static ExecutorService executorThatDoesNotReturn() {
        return new AbstractExecutorService() {
            private volatile boolean shutdown;

            @Override
            public void execute(Runnable delivery) {
                awaitDespiteInterrupts(listenersHeld);
            }
            @Override
            public void shutdown() { shutdown = true; }
            @Override
            public List<Runnable> shutdownNow() {
                shutdown = true;
                return Collections.emptyList();
            }
            @Override
            public boolean isShutdown() { return shutdown; }
            @Override
            public boolean isTerminated() { return false; }
            @Override
            public boolean awaitTermination(long time, TimeUnit unit) { return false; }
        };
    }

    /** The threads there before the case booted its space. */
    private final Set<Thread> threadsBefore =
            new HashSet<Thread>(Thread.getAllStackTraces().keySet());

    /** A space that is not persistent, started; a null delay leaves the entry out. */
    private TransientOutriggerImpl transientBoot(Long maxLogCloseDelay, String entries)
            throws Exception {
        final StringBuilder config = new StringBuilder()
            .append("import org.apache.river.outrigger.PoisonSuperclassesRestartTest;\n")
            .append("org.apache.river.outrigger {\n")
            .append("    serverExporter = new PoisonSuperclassesRestartTest.ProxyExporter();\n")
            .append("    initialLookupGroups = new String[]{};\n");
        if (maxLogCloseDelay != null) {
            config.append("    maxLogCloseDelay = ")
                    .append(maxLogCloseDelay.longValue())
                    .append("L;\n");
        }
        config.append(entries);
        final File f = tmp.newFile();
        Files.write(f.toPath(), config.append("}\n").toString().getBytes(StandardCharsets.UTF_8));
        final TransientOutriggerImpl server =
                new TransientOutriggerImpl(new String[] { f.getAbsolutePath() }, null);
        started.add(server);
        server.start();
        return server;
    }

    /** Polls until the named thread's stack shows the text, or fails with the stack. */
    private static void assertStackShows(String threadName, String part, String message)
            throws InterruptedException {
        final long end = System.currentTimeMillis() + 15000;
        String stack = stacks(threadName);
        while (!stack.contains(part) && System.currentTimeMillis() < end) {
            Thread.sleep(50);
            stack = stacks(threadName);
        }
        assertTrue(text(message, stack), stack.contains(part));
    }

    /**
     * One registration whose listener does not answer and more matching
     * writes than there are delivery slots. Returns with the journal waiting
     * for a slot and the template reaper waiting for the registration.
     */
    private void journalBehindListeners(OutriggerServerWrapper server) throws Exception {
        journalHeldDelivering(server, 520, "acquireUninterruptibly");
    }

    /**
     * One registration with a listener that does not answer, and that many
     * matching writes. Returns with the journal held, delivering, where its
     * stack shows {@code frame}, and the template reaper waiting for the
     * registration.
     */
    private void journalHeldDelivering(OutriggerServerWrapper server, int writes, String frame)
            throws Exception {
        final CountDownLatch held = listenersHeld;
        undo.add(held::countDown);
        server.notify(new EntryRep(new Item("ev")), null, new BlockedListener("b"),
                Lease.FOREVER, null);
        for (int i = 0; i < writes; i++) {
            server.write(new EntryRep(new Item("ev")), null, Lease.FOREVER);
        }
        assertStackShows("OperationJournal", frame,
                text("premise: the journal is not held in ", frame, ":"));
        assertStackShows("Template Reaping Thread", "(BLOCKED)",
                "premise: the template reaper is not waiting for the registration:");
    }

    /** Whether the destroy thread of the space just destroyed ends in time. */
    private boolean destroyThreadEndsWithin(long millis) throws InterruptedException {
        final long appearBy = System.currentTimeMillis() + 5000;
        Thread destroy = null;
        while (destroy == null && System.currentTimeMillis() < appearBy) {
            for (Thread t : Thread.getAllStackTraces().keySet()) {
                if (t.getName().equals("DestroyThread") && !threadsBefore.contains(t)) {
                    destroy = t;
                }
            }
            if (destroy == null) Thread.sleep(10);
        }
        if (destroy == null) return true;
        destroy.join(millis);
        return !destroy.isAlive();
    }

    private void assertDestroyEnds(long millis, String message) throws InterruptedException {
        if (!destroyThreadEndsWithin(millis)) {
            fail(text(message, stacks("DestroyThread"), stacks("OperationJournal"),
                    stacks("Template Reaping Thread")));
        }
    }

    /** The threads of spaces this case booted that are still alive. */
    private String leftRunning() {
        final List<String> names = Arrays.asList("OperationJournal", "Template Reaping Thread",
                "Entry Reaping Thread", "Contents Query Reaping Thread",
                "Expiration Op Queue", "TxnMonitor");
        final StringBuilder b = new StringBuilder();
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if (!t.isAlive() || threadsBefore.contains(t) || !names.contains(t.getName())) {
                continue;
            }
            b.append("\n  ").append(t.getName()).append(" daemon=").append(t.isDaemon())
                    .append(" state=").append(t.getState());
        }
        return b.toString();
    }

    @Test
    public void aTransientSpaceIsDestroyedWhileListenersDoNotAnswer() throws Exception {
        listenersHeld = new CountDownLatch(1);
        final TransientOutriggerImpl server = transientBoot(null, QUICK_REAPING);
        journalBehindListeners(server);

        server.destroy();
        assertDestroyEnds(10000, "destroy did not end while the journal waited for listeners:");
        final long end = System.currentTimeMillis() + 5000;
        String left = leftRunning();
        while (left.length() > 0 && System.currentTimeMillis() < end) {
            Thread.sleep(50);
            left = leftRunning();
        }
        assertTrue(text("threads left running after destroy:", left), left.length() == 0);
    }

    @Test
    public void aTransientSpaceBoundsItsDestroyWhileListenersDoNotAnswer() throws Exception {
        listenersHeld = new CountDownLatch(1);
        final TransientOutriggerImpl server =
                transientBoot(SHORT_CLOSE_DELAY_MILLIS, QUICK_REAPING);
        journalBehindListeners(server);

        server.destroy();
        assertDestroyEnds(10000, "destroy did not end while the journal waited for listeners:");
        observed("T2 left running after destroy: ", leftRunning());
    }

    @Test
    public void aPersistentSpaceLeavesNoThreadBehindWhileListenersDoNotAnswer()
            throws Exception {
        listenersHeld = new CountDownLatch(1);
        final PersistentOutriggerImpl server =
                boot(tmp.newFolder("space"), SHORT_CLOSE_DELAY_MILLIS, QUICK_REAPING);
        journalBehindListeners(server);

        server.destroy();
        assertDestroyEnds(20000, "destroy did not end:");
        Thread.sleep(2000);
        final String left = leftRunning();
        observed("T3 left running after destroy: ", left);
        assertTrue(text("threads that keep the JVM from ending were left behind:", left),
                left.length() == 0);
    }

    /**
     * terminate() frees a journal that waits for a delivery slot, so the cases
     * above do not need the delay. It cannot free one that a configured
     * executor holds in execute; only the delay ends the destroy thread then.
     */
    @Test
    public void aTransientSpaceStopsWaitingForAJournalThatTerminateCannotFree() throws Exception {
        listenersHeld = new CountDownLatch(1);
        final TransientOutriggerImpl server = transientBoot(SHORT_CLOSE_DELAY_MILLIS,
                text(QUICK_REAPING, "    notificationsExecutorService = ",
                        LogDurabilityCrashRecoveryTest.class.getName(),
                        ".executorThatDoesNotReturn();\n"));
        journalHeldDelivering(server, 1, "awaitDespiteInterrupts");
        final Warnings warnings = warnings(OutriggerServerImpl.lifecycleLoggerName);

        server.destroy();
        assertDestroyEnds(10000, "destroy did not end while an executor held the journal:");
        warnings.assertContains("OperationJournal is still running after");
        warnings.assertContains("Template Reaping Thread is still running after");
    }

    /** The shutdown hook of a space that is not persistent waits behind them too. */
    @Test
    public void exitEndsTheJvmOfATransientSpaceWhileListenersDoNotAnswer() throws Exception {
        assertChildJvmExits("the child JVM did not exit with listeners not answering:\n",
                "listeners");
    }

    /**
     * Holds the snapshot writer as it takes up a log while logs pile up behind
     * it, then lets it work through them, each taking a while. Returns with it
     * two logs or more into that list.
     *
     * @param taken counts the logs the writer takes up after the held one
     * @return how many entries, "e0" upwards, were written
     */
    private int snapshotWriterWithLogsWaiting(PersistentOutriggerImpl server,
            AtomicInteger taken) throws Exception {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch gate = new CountDownLatch(1);
        undo.add(gate::countDown);
        final AtomicInteger seen = new AtomicInteger();
        final Logger storeLogger = Logger.getLogger(OutriggerServerImpl.storeLoggerName);
        addHandler(storeLogger, new Handler() {
            public void publish(LogRecord r) {
                if (!isThisCasesSnapshotWriter(r)) return;
                if (seen.getAndIncrement() == 0) {
                    entered.countDown();
                    while (true) {
                        try {
                            gate.await();
                            return;
                        } catch (InterruptedException ignored) {
                            // held whatever it is told
                        }
                    }
                }
                taken.incrementAndGet();
                // Stands in for the time one snapshot of a large space takes.
                final long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(300);
                while (System.nanoTime() < end) {
                    try {
                        Thread.sleep(10);
                    } catch (InterruptedException ignored) {
                        // writing a snapshot does not answer an interrupt
                    }
                }
            }
            public void flush() {}
            public void close() {}
        });
        // Set after addHandler, which keeps the level to put back.
        storeLogger.setLevel(Level.FINE);
        int written = 0;
        for (; written < 100 && !entered.await(100, TimeUnit.MILLISECONDS); written++) {
            server.write(new EntryRep(new Item(text("e", written))), null, Lease.FOREVER);
        }
        assertTrue("the snapshot writer did not stall", entered.await(10, TimeUnit.SECONDS));
        for (int i = 0; i < 20; i++, written++) {
            server.write(new EntryRep(new Item(text("e", written))), null, Lease.FOREVER);
        }
        gate.countDown();
        // A write can come while the writer is busy, and it misses that log.
        final long end = System.currentTimeMillis() + 10000;
        while (taken.get() < 2 && System.currentTimeMillis() < end) {
            server.write(new EntryRep(new Item(text("e", written))), null, Lease.FOREVER);
            written++;
            Thread.sleep(100);
        }
        assertTrue(text("premise: the writer did not take up two logs: ", taken.get()),
                taken.get() >= 2);
        return written;
    }

    @Test
    public void destroyEndsWithLogsWaitingForTheSnapshotWriter() throws Exception {
        final File dir = tmp.newFolder("space");
        final PersistentOutriggerImpl first =
                boot(dir, SHORT_CLOSE_DELAY_MILLIS, ONE_RECORD_A_LOG);
        final AtomicInteger taken = new AtomicInteger();
        snapshotWriterWithLogsWaiting(first, taken);
        final int before = taken.get();
        final List<String> files = Arrays.asList(dir.list());

        final long start = System.nanoTime();
        final Future<?> destroy = calls.submit(() -> {
            lastStore.destroy();
            return null;
        });
        Throwable failure;
        try {
            failure = failureWithin(destroy, 15000);
        } catch (TimeoutException slow) {
            failure = slow;
        }
        final long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        final int after = taken.get();
        final String[] now = dir.list();
        final Object left = now == null ? "no directory" : Arrays.asList(now);
        observed("T5 destroy: elapsed=", elapsed, " ms failure=", failure,
                " logs taken before=", before, " after=", after, " files before=", files,
                " files left=", left);
        assertTrue(text("destroy() left the store with logs waiting for the snapshot writer: ",
                failure), failure == null);
        assertFalse(text("destroy() left ", left), dir.exists());
    }

    @Test
    public void closeWithLogsWaitingLosesNothing() throws Exception {
        final File dir = tmp.newFolder("space");
        final PersistentOutriggerImpl first =
                boot(dir, SHORT_CLOSE_DELAY_MILLIS, ONE_RECORD_A_LOG);
        final AtomicInteger taken = new AtomicInteger();
        final int written = snapshotWriterWithLogsWaiting(first, taken);
        final int before = taken.get();

        await(calls.submit(() -> {
            lastStore.close();
            return null;
        }), 15000);
        observed("T5b close: entries written=", written, " logs taken before=", before,
                " after=", taken.get(), " LogStore files after close=",
                named(dir, "LogStore.").size());
        assertTrue(text("premise: no logs were left for the next start: ",
                named(dir, "LogStore.")), named(dir, "LogStore.").size() > 1);
        final PersistentOutriggerImpl second = boot(crashImage(dir));
        for (int i = 0; i < written; i++) {
            assertTrue(text("write lost: e", i), present(second, text("e", i)));
        }
    }
}
