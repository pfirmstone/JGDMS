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
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.io.Serializable;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.rmi.RemoteException;
import java.security.AccessController;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import net.jini.config.Configuration;
import net.jini.config.ConfigurationException;
import net.jini.core.entry.Entry;
import net.jini.core.lease.Lease;
import net.jini.core.transaction.UnknownTransactionException;
import net.jini.core.transaction.server.ServerTransaction;
import net.jini.core.transaction.server.TransactionConstants;
import net.jini.core.transaction.server.TransactionManager;
import net.jini.core.transaction.server.TransactionParticipant;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.PutArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;
import org.apache.river.outrigger.proxy.EntryRep;
import org.apache.river.outrigger.snaplogstore.LogStore;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * {@code TxnMonitorTask} may abort a transaction while its manager's
 * {@code prepare} is under way. The log must then never read as if the
 * transaction had been prepared after it was aborted: a space that stops there
 * comes back willing to commit it, without the writes and takes made under it.
 *
 * <p>The invariant, for an abort at each point injected here, the monitor
 * task's or the manager's own, crash or no crash: after a restart the entries
 * match what the manager was told, and a transaction answered
 * {@code PREPARED} can still be committed unless its manager aborted it.
 *
 * <p>Real parts: {@link PersistentOutriggerImpl}, {@code TxnMonitorTask}, the
 * snaplogstore and its recovery. Stand-ins: the exporter, the transaction
 * manager, and the crash, which drops every log record submitted after the
 * prepare record.
 *
 * <p>Runtime tier: moderate (each case starts two servers; a few seconds).
 */
public class PrepareAbortCrashRecoveryTest {

    private static final long ID = 1L;
    private static final long WAIT_MILLIS = 10_000;

    public static class Item implements Entry {
        private static final long serialVersionUID = 1L;
        public String name;
        public Item() {}
        public Item(String name) { this.name = name; }
    }

    /** A manager that is still voting, and can be made unreachable for {@code getState}. */
    @AtomicSerial
    public static class Manager implements TransactionManager, Serializable {
        private static final long serialVersionUID = 1L;
        private static final String NAME = "name";

        static volatile boolean unreachable;

        public static SerialForm[] serialForm() {
            return new SerialForm[] { new SerialForm(NAME, String.class) };
        }

        public static void serialize(PutArg arg, Manager m) throws IOException {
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

        public int getState(long id) throws RemoteException {
            if (unreachable) throw new RemoteException("unreachable");
            return TransactionConstants.VOTING;
        }

        public void join(long id, TransactionParticipant part, long crashCount) {}
        public Created create(long lease) { throw new UnsupportedOperationException(); }
        public void commit(long id) { throw new UnsupportedOperationException(); }
        public void commit(long id, long waitFor) { throw new UnsupportedOperationException(); }
        public void abort(long id) { throw new UnsupportedOperationException(); }
        public void abort(long id, long waitFor) { throw new UnsupportedOperationException(); }
    }

    // ---- the store, with a hook before the prepare record and a crash after it ----

    private static volatile LogStore lastStore;
    private static volatile Step beforePrepareRecord;
    private static volatile Step afterAbortRecord;
    private static volatile boolean crashAfterPrepareRecord;
    private static volatile boolean crashed;
    private static final List<String> records = new ArrayList<String>();

    private interface Step {
        void run() throws Exception;
    }

    /** Called from the configuration file. */
    public static Store openStore(Configuration config) throws ConfigurationException {
        final LogStore real = new LogStore(config);
        lastStore = real;
        return new Store() {
            public LogOps setupStore(Recover space, String entryFormat) throws IOException {
                return intercept(real.setupStore(space, entryFormat));
            }
            public void destroy() throws IOException { real.destroy(); }
            public void close() throws IOException { real.close(); }
        };
    }

    private static LogOps intercept(final LogOps log) {
        return (LogOps) Proxy.newProxyInstance(LogOps.class.getClassLoader(),
                new Class<?>[] { LogOps.class }, new InvocationHandler() {
            public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                final String name = method.getName();
                // Dropped as in PoisonSuperclassesRestartTest; not under test.
                if (name.equals("joinStateOp")) return null;
                if (name.equals("prepareOp") && beforePrepareRecord != null) {
                    final Step hook = beforePrepareRecord;
                    beforePrepareRecord = null;
                    hook.run();
                }
                final boolean transactionRecord = name.equals("prepareOp")
                        || name.equals("abortOp") || name.equals("commitOp");
                if (crashed) {
                    if (transactionRecord) records.add(name + " (lost in the crash)");
                    return null;
                }
                if (transactionRecord) records.add(name);
                final Object result;
                try {
                    result = method.invoke(log, args);
                } catch (InvocationTargetException e) {
                    throw e.getCause();
                } finally {
                    if (name.equals("prepareOp") && crashAfterPrepareRecord) crashed = true;
                }
                if (name.equals("abortOp") && afterAbortRecord != null) {
                    final Step hook = afterAbortRecord;
                    afterAbortRecord = null;
                    hook.run();
                }
                return result;
            }
        });
    }

    // ---- driving the server ----

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private String writeConfig() throws IOException {
        final String dir = new File(tmp.getRoot(), "space").getAbsolutePath().replace('\\', '/');
        final String text = "import org.apache.river.outrigger.PoisonSuperclassesRestartTest;\n"
                + "import org.apache.river.outrigger.PrepareAbortCrashRecoveryTest;\n"
                + "org.apache.river.outrigger {\n"
                + "    persistenceDirectory = \"" + dir + "\";\n"
                + "    store = PrepareAbortCrashRecoveryTest.openStore(this);\n"
                + "    serverExporter = new PoisonSuperclassesRestartTest.ProxyExporter();\n"
                + "    initialLookupGroups = new String[]{};\n"
                + "}\n";
        final File f = tmp.newFile("outrigger.config");
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
        return f.getAbsolutePath();
    }

    private static PersistentOutriggerImpl boot(String config) throws Exception {
        final PersistentOutriggerImpl server =
                new PersistentOutriggerImpl(new String[] { config }, null);
        server.start();
        return server;
    }

    private static Object field(Class<?> owner, Object target, String name) throws Exception {
        final Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    private static void setCounter(Class<?> owner, Object target, String name, int value)
            throws Exception {
        ((AtomicInteger) field(owner, target, name)).set(value);
    }

    private static Object impl(PersistentOutriggerImpl server) throws Exception {
        return field(OutriggerServerWrapper.class, server, "delegate");
    }

    private static Txn txnOf(PersistentOutriggerImpl server, TransactionManager mgr)
            throws Exception {
        return ((TxnTable) field(OutriggerServerImpl.class, impl(server), "txnTable"))
                .get(mgr, ID);
    }

    /**
     * The real monitor task, one {@code getState} failure short of giving up,
     * with the manager now unreachable to it.
     */
    private static TxnMonitorTask aboutToGiveUp(PersistentOutriggerImpl server,
            TransactionManager mgr) throws Exception {
        final TxnMonitor monitor =
                (TxnMonitor) field(OutriggerServerImpl.class, impl(server), "txnMonitor");
        final TxnMonitorTask task = new TxnMonitorTask(txnOf(server, mgr), monitor, null, null,
                AccessController.getContext());
        setCounter(task.getClass().getSuperclass(), task, "attempt", 1);
        setCounter(TxnMonitorTask.class, task, "failCnt", 2);
        Manager.unreachable = true;
        return task;
    }

    private static Thread start(String name, AtomicReference<Throwable> failure, Step step) {
        final Thread t = new Thread(() -> {
            try {
                step.run();
            } catch (Throwable e) {
                failure.set(e);
            }
        }, name);
        t.setDaemon(true);
        t.start();
        return t;
    }

    /** Waits until {@code t} has finished or is blocked on a monitor this thread holds. */
    private static void awaitDoneOrBlockedByMe(Thread t) throws InterruptedException {
        final long me = Thread.currentThread().getId();
        final long end = System.nanoTime() + WAIT_MILLIS * 1_000_000;
        while (t.isAlive()) {
            final ThreadInfo info = ManagementFactory.getThreadMXBean().getThreadInfo(t.getId());
            if (info != null && info.getThreadState() == Thread.State.BLOCKED
                    && info.getLockOwnerId() == me) {
                return;
            }
            assertTrue(t.getName() + " neither finished nor blocked", System.nanoTime() < end);
            Thread.sleep(5);
        }
    }

    private static void finish(Thread t, AtomicReference<Throwable> failure)
            throws InterruptedException {
        t.join(WAIT_MILLIS);
        assertTrue(t.getName() + " did not finish", !t.isAlive());
        if (failure.get() != null) {
            throw new AssertionError(t.getName() + " failed", failure.get());
        }
    }

    /** Where the monitor task gives up, relative to the manager's {@code prepare}. */
    private enum Abort {
        NEVER,
        /** After {@code prepare} found the transaction, before it made it inactive. */
        BEFORE_INACTIVE,
        /** As {@code prepare} is about to log its record. */
        AT_PREPARE_RECORD,
        /** The manager's own {@code abort}, at the same point. */
        MANAGERS_AT_PREPARE_RECORD,
        /** The manager's own {@code abort}, its record logged before {@code prepare} arrives. */
        MANAGERS_RECORD_FIRST
    }

    private static final class Outcome {
        Abort abort;
        boolean crash;
        boolean raced;
        final List<String> log = new ArrayList<String>();
        String voteBeforeRestart;
        String voteAfterRestart;
        boolean committed;
        boolean writtenPresent;
        boolean takenPresent;

        public String toString() {
            return "abort=" + abort + "; crash=" + crash + "; log=" + log + "; raced=" + raced
                    + "; vote before restart=" + voteBeforeRestart
                    + "; vote after restart=" + voteAfterRestart + "; manager committed=" + committed
                    + "; entry written under txn present=" + writtenPresent
                    + "; entry taken under txn present=" + takenPresent;
        }
    }

    private static String name(int state) {
        return org.apache.river.constants.TxnConstants.getName(state);
    }

    private static String vote(PersistentOutriggerImpl server, TransactionManager mgr)
            throws Exception {
        try {
            return name(server.prepare(mgr, ID));
        } catch (UnknownTransactionException e) {
            return "UnknownTransactionException";
        }
    }

    /** The manager's {@code prepare}, with the monitor task giving up where told. */
    private static void prepare(PersistentOutriggerImpl server, TransactionManager mgr,
            Outcome outcome) throws Exception {
        final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
        final Step vote = () -> outcome.voteBeforeRestart = vote(server, mgr);
        switch (outcome.abort) {
            case NEVER:
                vote.run();
                break;
            case BEFORE_INACTIVE: {
                final Txn txn = txnOf(server, mgr);
                final TxnMonitorTask task = aboutToGiveUp(server, mgr);
                final Thread voter;
                // prepare finds the transaction, then stops at its monitor
                synchronized (txn) {
                    voter = start("prepare", failure, vote);
                    awaitDoneOrBlockedByMe(voter);
                    assertTrue("prepare did not stop at the transaction", voter.isAlive());
                    outcome.raced = true;
                    task.tryOnce();
                }
                finish(voter, failure);
                break;
            }
            case AT_PREPARE_RECORD: {
                final AtomicReference<Thread> monitor = new AtomicReference<Thread>();
                beforePrepareRecord = () -> {
                    final TxnMonitorTask task = aboutToGiveUp(server, mgr);
                    outcome.raced = true;
                    monitor.set(start("monitor task", failure, () -> task.tryOnce()));
                    awaitDoneOrBlockedByMe(monitor.get());
                };
                vote.run();
                assertTrue("the abort was not injected: " + outcome, monitor.get() != null);
                finish(monitor.get(), failure);
                break;
            }
            case MANAGERS_AT_PREPARE_RECORD: {
                final AtomicReference<Thread> aborter = new AtomicReference<Thread>();
                beforePrepareRecord = () -> {
                    outcome.raced = true;
                    aborter.set(start("abort", failure, () -> server.abort(mgr, ID)));
                    awaitDoneOrBlockedByMe(aborter.get());
                };
                vote.run();
                assertTrue("the abort was not injected: " + outcome, aborter.get() != null);
                finish(aborter.get(), failure);
                break;
            }
            case MANAGERS_RECORD_FIRST: {
                final AtomicReference<Thread> voter = new AtomicReference<Thread>();
                afterAbortRecord = () -> {
                    outcome.raced = true;
                    voter.set(start("prepare", failure, vote));
                    awaitDoneOrBlockedByMe(voter.get());
                };
                server.abort(mgr, ID);
                assertTrue("the prepare was not injected: " + outcome, voter.get() != null);
                finish(voter.get(), failure);
                break;
            }
            default:
                throw new AssertionError(outcome.abort);
        }
    }

    /** A miss is answered with a query cookie or {@code null}, a match with the entry. */
    private static boolean present(PersistentOutriggerImpl server, String item) throws Exception {
        return server.read(new EntryRep(new Item(item)), null, 0, null) instanceof EntryRep;
    }

    /**
     * Writes one entry and takes another under a transaction, prepares it,
     * restarts the space (having lost every record after the prepare record,
     * if {@code crash}) and lets the manager ask again, committing if the
     * answer allows it.
     */
    private Outcome run(Abort abort, boolean crash) throws Exception {
        records.clear();
        crashed = false;
        crashAfterPrepareRecord = false;
        beforePrepareRecord = null;
        afterAbortRecord = null;
        Manager.unreachable = false;

        final String config = writeConfig();
        final Manager mgr = new Manager("mgr");
        final ServerTransaction txn = new ServerTransaction(mgr, ID);
        final Outcome outcome = new Outcome();
        outcome.abort = abort;
        outcome.crash = crash;
        final List<PersistentOutriggerImpl> started = new ArrayList<PersistentOutriggerImpl>();
        try {
            final PersistentOutriggerImpl first = boot(config);
            started.add(first);
            first.write(new EntryRep(new Item("taken")), null, Lease.FOREVER);
            assertTrue(first.take(new EntryRep(new Item("taken")), txn, 0, null) instanceof EntryRep);
            first.write(new EntryRep(new Item("written")), txn, Lease.FOREVER);

            crashAfterPrepareRecord = crash;
            prepare(first, mgr, outcome);
            outcome.log.addAll(records);
            lastStore.close();

            crashed = false;
            crashAfterPrepareRecord = false;
            Manager.unreachable = false;
            final PersistentOutriggerImpl second = boot(config);
            started.add(second);
            outcome.voteAfterRestart = vote(second, mgr);
            if (outcome.voteAfterRestart.equals(name(TransactionConstants.PREPARED))) {
                second.commit(mgr, ID);
                outcome.committed = true;
            } else if (outcome.voteAfterRestart.equals(name(TransactionConstants.NOTCHANGED))) {
                outcome.committed = true;
            }
            outcome.writtenPresent = present(second, "written");
            outcome.takenPresent = present(second, "taken");
        } finally {
            for (int i = started.size() - 1; i >= 0; i--) {
                try {
                    started.get(i).destroy();
                } catch (Throwable ignored) {
                    // best effort: ends the server's threads
                }
            }
        }
        System.out.println("PREPARE-ABORT OBSERVED: " + outcome);
        return outcome;
    }

    private static void assertInvariant(Outcome o) {
        assertEquals("written entry: " + o, o.committed, o.writtenPresent);
        assertEquals("taken entry: " + o, !o.committed, o.takenPresent);
        if (name(TransactionConstants.PREPARED).equals(o.voteBeforeRestart)) {
            assertTrue("a transaction that voted PREPARED was lost: " + o, o.committed);
        }
    }

    @Test
    public void anAbortAsThePrepareRecordIsLoggedSurvivesACrash() throws Exception {
        final Outcome o = run(Abort.AT_PREPARE_RECORD, true);
        assertTrue("the abort was not injected: " + o, o.raced);
        assertInvariant(o);
    }

    @Test
    public void anAbortBeforeTheTransactionIsMadeInactiveSurvivesACrash() throws Exception {
        final Outcome o = run(Abort.BEFORE_INACTIVE, true);
        assertTrue("the abort was not injected: " + o, o.raced);
        assertEquals(o.toString(), name(TransactionConstants.ABORTED), o.voteBeforeRestart);
        assertInvariant(o);
    }

    /**
     * {@code prepare} keeps the transaction's monitor while it logs, so an
     * abort that arrives then is logged after the prepare record, not before.
     */
    @Test
    public void anAbortArrivingAsThePrepareRecordIsLoggedIsLoggedAfterIt() throws Exception {
        final Outcome o = run(Abort.MANAGERS_AT_PREPARE_RECORD, false);
        assertTrue("the abort was not injected: " + o, o.raced);
        assertEquals(o.toString(), Arrays.asList("prepareOp", "abortOp"), o.log);
        assertEquals(o.toString(), "UnknownTransactionException", o.voteAfterRestart);
        assertTrue(o.toString(), !o.writtenPresent && o.takenPresent);
    }

    /**
     * {@code abort} keeps the monitor while it logs too, so a {@code prepare}
     * that arrives after the abort record logs nothing behind it.
     */
    @Test
    public void aPrepareArrivingAfterTheAbortRecordLogsNoPrepareRecord() throws Exception {
        final Outcome o = run(Abort.MANAGERS_RECORD_FIRST, true);
        assertTrue("the prepare was not injected: " + o, o.raced);
        assertEquals(o.toString(), name(TransactionConstants.ABORTED), o.voteBeforeRestart);
        assertEquals(o.toString(), "UnknownTransactionException", o.voteAfterRestart);
        assertTrue(o.toString(), !o.log.contains("prepareOp"));
        assertInvariant(o);
    }

    /** Control: the late abort, with the space living long enough to log everything. */
    @Test
    public void controlAnAbortWithoutACrashLeavesTheEntriesConsistent() throws Exception {
        assertInvariant(run(Abort.AT_PREPARE_RECORD, false));
    }

    /** Control: the crash with no abort recovers the prepared transaction whole. */
    @Test
    public void controlACrashWithoutAnAbortRecoversThePreparedTransaction() throws Exception {
        final Outcome o = run(Abort.NEVER, true);
        assertTrue(o.toString(), o.committed);
        assertInvariant(o);
    }
}
