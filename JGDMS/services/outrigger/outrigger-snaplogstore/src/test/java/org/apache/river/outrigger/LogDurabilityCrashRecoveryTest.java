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
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.io.Serializable;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Stream;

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
import org.apache.river.outrigger.proxy.StorableObject;
import org.apache.river.outrigger.proxy.StorableResource;
import org.apache.river.outrigger.snaplogstore.LogStore;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * An operation the space has acknowledged must survive the space stopping.
 * {@code write}, a non-transactional {@code take}, a {@code PREPARED} vote and
 * a {@code commit} must all be in the log by the time the call returns.
 *
 * <p>Real parts: {@link PersistentOutriggerImpl}, the snaplogstore and its
 * recovery. Stand-ins: the exporter, the transaction manager, and the crash.
 * For the crash the log thread is held by a task queued ahead of the
 * operation's record (a delay the scheduler or a slow disk can produce), the
 * store directory is copied as soon as the call returns, and a second space is
 * booted from the copy. Each case has a control that differs only in letting
 * the log thread run before the copy is taken.
 *
 * <p>The last two cases cover a record that cannot be written: it must leave
 * the log readable. With the default attributes that is the join-state record
 * of every space.
 */
public class LogDurabilityCrashRecoveryTest {

    private static final long ID = 1L;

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

    private final List<PersistentOutriggerImpl> started = new ArrayList<PersistentOutriggerImpl>();
    private CountDownLatch release;

    @After
    public void stopServers() {
        if (release != null) release.countDown();
        for (int i = started.size() - 1; i >= 0; i--) {
            try {
                started.get(i).destroy();
            } catch (Throwable ignored) {
                // best effort: ends the server's threads
            }
        }
    }

    private PersistentOutriggerImpl boot(File dir) throws Exception {
        final String text = "import org.apache.river.outrigger.PoisonSuperclassesRestartTest;\n"
                + "import org.apache.river.outrigger.LogDurabilityCrashRecoveryTest;\n"
                + "org.apache.river.outrigger {\n"
                + "    persistenceDirectory = \"" + dir.getAbsolutePath().replace('\\', '/') + "\";\n"
                + "    store = LogDurabilityCrashRecoveryTest.openStore(this);\n"
                + "    serverExporter = new PoisonSuperclassesRestartTest.ProxyExporter();\n"
                + "    initialLookupGroups = new String[]{};\n"
                + "}\n";
        final File f = tmp.newFile();
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
        final PersistentOutriggerImpl server =
                new PersistentOutriggerImpl(new String[] { f.getAbsolutePath() }, null);
        started.add(server);
        server.start();
        return server;
    }

    private static ExecutorService logThread() throws Exception {
        final Object log = field(lastStore, "log");
        return (ExecutorService) field(log, "executor");
    }

    private static Object field(Object target, String name) throws Exception {
        final Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    /** Waits until every record submitted so far has been written and synced. */
    private static void drain() throws Exception {
        logThread().submit(() -> { }).get(10, TimeUnit.SECONDS);
    }

    /** Parks the log thread: records submitted from now on stay in its queue. */
    private void holdLogThread() throws Exception {
        drain();
        final CountDownLatch parked = new CountDownLatch(1);
        final CountDownLatch go = release = new CountDownLatch(1);
        logThread().submit(() -> {
            parked.countDown();
            go.await();
            return null;
        });
        assertTrue("log thread did not park", parked.await(10, TimeUnit.SECONDS));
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

    /** Takes the crash image, either at once (log thread held) or after it has caught up. */
    private PersistentOutriggerImpl restart(File dir, boolean held) throws Exception {
        if (!held) drain();
        final File image = crashImage(dir);
        if (release != null) release.countDown();
        return boot(image);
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

    private static void observed(String text) {
        System.out.println("DURABILITY OBSERVED: " + text);
    }

    // ---- write ----

    private void write(boolean held) throws Exception {
        final File dir = tmp.newFolder("space");
        final PersistentOutriggerImpl first = boot(dir);
        if (held) holdLogThread();
        first.write(new EntryRep(new Item("a")), null, Lease.FOREVER);
        final boolean recovered = present(restart(dir, held), "a");
        observed("write held=" + held + ": entry present after restart=" + recovered);
        assertTrue("an acknowledged write was lost", recovered);
    }

    @Test
    public void acknowledgedWriteSurvivesACrash() throws Exception { write(true); }

    @Test
    public void controlWriteSurvivesACrashOnceTheLogThreadHasRun() throws Exception { write(false); }

    // ---- take ----

    private void take(boolean held) throws Exception {
        final File dir = tmp.newFolder("space");
        final PersistentOutriggerImpl first = boot(dir);
        first.write(new EntryRep(new Item("a")), null, Lease.FOREVER);
        if (held) holdLogThread();
        assertTrue(first.take(new EntryRep(new Item("a")), null, 0, null) instanceof EntryRep);
        final boolean back = present(restart(dir, held), "a");
        observed("take held=" + held + ": taken entry back after restart=" + back);
        assertTrue("an acknowledged take was undone: the entry can be taken twice", !back);
    }

    @Test
    public void acknowledgedTakeSurvivesACrash() throws Exception { take(true); }

    @Test
    public void controlTakeSurvivesACrashOnceTheLogThreadHasRun() throws Exception { take(false); }

    // ---- prepare ----

    private void prepare(boolean held) throws Exception {
        final File dir = tmp.newFolder("space");
        final Manager mgr = new Manager("mgr");
        final PersistentOutriggerImpl first = boot(dir);
        first.write(new EntryRep(new Item("a")), new ServerTransaction(mgr, ID), Lease.FOREVER);
        if (held) holdLogThread();
        assertTrue(first.prepare(mgr, ID) == TransactionConstants.PREPARED);
        final String after = vote(restart(dir, held), mgr);
        observed("prepare held=" + held + ": voted PREPARED; after restart=" + after);
        assertTrue("a PREPARED vote was forgotten: " + after, after.equals(
                org.apache.river.constants.TxnConstants.getName(TransactionConstants.PREPARED)));
    }

    @Test
    public void preparedVoteSurvivesACrash() throws Exception { prepare(true); }

    @Test
    public void controlPreparedVoteSurvivesACrashOnceTheLogThreadHasRun() throws Exception {
        prepare(false);
    }

    // ---- commit ----

    private void commit(boolean held) throws Exception {
        final File dir = tmp.newFolder("space");
        final Manager mgr = new Manager("mgr");
        final PersistentOutriggerImpl first = boot(dir);
        first.write(new EntryRep(new Item("a")), new ServerTransaction(mgr, ID), Lease.FOREVER);
        assertTrue(first.prepare(mgr, ID) == TransactionConstants.PREPARED);
        if (held) holdLogThread();
        first.commit(mgr, ID);
        final PersistentOutriggerImpl second = restart(dir, held);
        final boolean visible = present(second, "a");
        observed("commit held=" + held + ": committed entry visible after restart=" + visible
                + (visible ? "" : "; vote=" + vote(second, mgr)));
        assertTrue("an acknowledged commit was lost", visible);
    }

    @Test
    public void acknowledgedCommitSurvivesACrash() throws Exception { commit(true); }

    @Test
    public void controlCommitSurvivesACrashOnceTheLogThreadHasRun() throws Exception {
        commit(false);
    }

    // ---- a record that cannot be written ----

    /** Writes, stops the space cleanly and boots it again. */
    private void cleanRestart(PersistentOutriggerImpl first, File dir, String label)
            throws Exception {
        first.write(new EntryRep(new Item("a")), null, Lease.FOREVER);
        drain();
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
        observed(label + ": restart failure root cause=" + root
                + "; entry recovered=" + recovered);
        assertTrue("the space did not restart with its entry: " + failure, recovered);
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
}
