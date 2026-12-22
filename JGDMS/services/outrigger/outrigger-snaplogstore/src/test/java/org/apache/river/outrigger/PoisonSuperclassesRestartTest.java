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

import au.net.zeus.jgdms.der.getarg.ResolutionContext;
import au.net.zeus.jgdms.der.stream.DerMarshalInputStream;
import au.net.zeus.jgdms.der.stream.DerMarshalOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InvalidObjectException;
import java.io.Serializable;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.rmi.Remote;
import java.rmi.UnmarshalException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import net.jini.config.Configuration;
import net.jini.config.ConfigurationException;
import net.jini.config.ConfigurationProvider;
import net.jini.core.constraint.MarshallingFormat;
import net.jini.core.constraint.RemoteMethodControl;
import net.jini.core.entry.Entry;
import net.jini.core.event.RemoteEvent;
import net.jini.core.event.RemoteEventListener;
import net.jini.core.lease.Lease;
import net.jini.core.transaction.CannotJoinException;
import net.jini.core.transaction.TransactionException;
import net.jini.core.transaction.server.ServerTransaction;
import net.jini.core.transaction.server.TransactionManager;
import net.jini.export.Exporter;
import net.jini.id.Uuid;
import net.jini.lookup.entry.Comment;
import net.jini.lookup.entry.Name;
import net.jini.space.FilterRejectedException;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.PutArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;
import org.apache.river.outrigger.proxy.EntryRep;
import org.apache.river.outrigger.proxy.FilterEnvelope;
import org.apache.river.outrigger.proxy.OutriggerServer;
import org.apache.river.outrigger.proxy.SpaceProxy2;
import org.apache.river.outrigger.snaplogstore.LogStore;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * R1: can one remote write leave a persistent space unable to restart?
 *
 * <p>The write path logs a rep before it applies it ({@code OutriggerServerImpl.write}: "nothing can
 * go wrong, log this addition"), and recovery aborts the start-up on any exception while replaying
 * the log. A rep whose {@code superclasses} holds a null element passed the unmarshal checks, was
 * logged, then failed when the type tree took the null as a class name; on restart the same replay
 * step failed again (design 2026-11-21, Q3 reason 1, a HYPOTHESIS until this test).
 *
 * <p>Real parts: the DER wire path, a real {@link PersistentOutriggerImpl}, the real snaplogstore
 * ({@link LogStore}) and its recovery. Stand-ins: the exporter (a recording proxy, no network), the
 * lookup groups (none) and the join-state log record, which is dropped (see
 * {@link StoreWithoutJoinState}). The test sits in package {@code org.apache.river.outrigger} because
 * {@code PersistentOutriggerImpl} is package-private.
 *
 * <p>Each run reports what happened at each step on standard output ("R1 OBSERVED") so that a failure
 * on unfixed code shows which step differs from the prediction.
 *
 * <p>Runtime tier: moderate (starts two servers; a few seconds).
 */
public class PoisonSuperclassesRestartTest {

    public static class Wide implements Entry {
        private static final long serialVersionUID = 1L;
        public String a;
        public String b;
        public Wide() {}
        public Wide(String a, String b) { this.a = a; this.b = b; }
    }

    /** A subclass of {@link Wide}: its chain is [Wide]. */
    public static class WideSub extends Wide {
        private static final long serialVersionUID = 1L;
        public String c;
        public WideSub() {}
        public WideSub(String a, String b, String c) { super(a, b); this.c = c; }
    }

    /** A subclass of {@link WideSub}: its chain is [WideSub, Wide], so Wide is at position 1. */
    public static class WideLeaf extends WideSub {
        private static final long serialVersionUID = 1L;
        public String d;
        public WideLeaf() {}
        public WideLeaf(String a, String b, String c, String d) { super(a, b, c); this.d = d; }
    }

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    // ---- fixtures handed to the server through the configuration file ----

    /** Answers every call on the stand-in proxy with a default. */
    private static final class DefaultAnswers implements InvocationHandler {
        public Object invoke(Object proxy, Method method, Object[] args) {
            switch (method.getName()) {
                case "setConstraints": return proxy;
                case "getConstraints": return null;
                case "equals": return proxy == args[0];
                case "hashCode": return System.identityHashCode(proxy);
                case "toString": return "ProxyExporterProxy";
                default: {
                    Class<?> rt = method.getReturnType();
                    if (rt == boolean.class) return Boolean.FALSE;
                    if (rt.isPrimitive() && rt != void.class) return 0;
                    return null;
                }
            }
        }
    }

    /** An exporter that exports nothing: a constrainable proxy that answers every call with a default. */
    public static final class ProxyExporter implements Exporter {
        public Remote export(Remote impl) {
            return (Remote) Proxy.newProxyInstance(
                PoisonSuperclassesRestartTest.class.getClassLoader(),
                new Class<?>[]{OutriggerServer.class, RemoteMethodControl.class},
                new DefaultAnswers());
        }

        public boolean unexport(boolean force) {
            return true;
        }
    }

    private static volatile Exporter exporter;
    private static volatile LogStore lastStore;

    /** Called from the configuration file. */
    public static Exporter testExporter() { return exporter; }

    /** Called from the configuration file ({@code this} is the configuration): the real store, remembered so the test can close it. */
    public static Store openStore(Configuration config) throws ConfigurationException {
        LogStore opened = new LogStore(config);
        lastStore = opened;
        return new StoreWithoutJoinState(opened);
    }

    /**
     * The real store, minus the join-state record. MEASURED at 1c4f13726 (one harness, this one): with the
     * server's own default attributes the join state cannot be written, because
     * {@code net.jini.lookup.entry.ServiceInfo} has no DER form ({@code UnsupportedOperationException} from
     * {@code JoinStateManager.writeAttributes}), and {@code LogOutputFile} runs every op on an executor whose
     * {@code submit} discards the failure. The record is left half written, the next record is appended to it,
     * and recovery then fails with an {@code OptionalDataException}. That is a separate defect that fails every
     * restart, with or without a poison write. Dropping the record keeps the log readable, so this test
     * isolates the write under test.
     */
    private static final class StoreWithoutJoinState implements Store {
        private final LogStore real;

        StoreWithoutJoinState(LogStore real) { this.real = real; }

        public LogOps setupStore(Recover space, String entryFormat) throws IOException {
            final LogOps log = real.setupStore(space, entryFormat);
            return (LogOps) Proxy.newProxyInstance(LogOps.class.getClassLoader(), new Class<?>[] { LogOps.class },
                new InvocationHandler() {
                    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                        if (method.getName().equals("joinStateOp")) return null;
                        try {
                            return method.invoke(log, args);
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    }
                });
        }

        public void destroy() throws IOException { real.destroy(); }

        public void close() throws IOException { real.close(); }
    }

    // ---- the wire path ----

    /** The production wire path: @AtomicSerial DER encode, then the EntryRep(GetArg) decode. */
    private static EntryRep wire(EntryRep rep) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DerMarshalOutputStream out = new DerMarshalOutputStream(bos);
        out.writeObject(rep);
        out.flush();
        out.close();
        DerMarshalInputStream in = new DerMarshalInputStream(new ByteArrayInputStream(bos.toByteArray()),
                ResolutionContext.of(EntryRep.class.getClassLoader()));
        return in.readObject(EntryRep.class);
    }

    /** What a hostile client sends: a Wide rep whose superclasses holds a single null name. */
    private static EntryRep nullSuperclassRep() throws Exception {
        EntryRep rep = new EntryRep(new Wide("p", "x"));
        set(rep, "superclasses", new String[] { null });
        set(rep, "hashes", new long[] { 0L });
        return rep;
    }

    private static void set(EntryRep rep, String field, Object value) throws Exception {
        Field f = EntryRep.class.getDeclaredField(field);
        f.setAccessible(true);
        f.set(rep, value);
    }

    // ---- the log, read back through the real store ----

    /** Reads what the real store replays: one summary line per recovered write. */
    private static final class RecoveryProbe implements Recover {
        final List<String> writes = new ArrayList<String>();

        public void recoverSessionId(long sessionId) { }
        public void recoverJoinState(StoredObject state) throws Exception { }
        public void recoverWrite(StoredResource entry, Long txnId) throws Exception {
            EntryRep rep = new EntryRep();
            entry.restore(rep);
            writes.add(Arrays.toString(rep.superclasses()));
        }
        public void recoverTake(Uuid cookie, Long txnId) throws Exception { }
        public void recoverRegister(StoredResource registration, String type,
                StoredObject[] templates) throws Exception { }
        public void recoverTransaction(Long txnId, StoredObject transaction) throws Exception { }
        public void recoverUuid(Uuid uuid) { }
        public void recoverEntryFormat(String format) { }
    }

    private String writeConfig(String dir) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("import org.apache.river.outrigger.PoisonSuperclassesRestartTest;\n");
        sb.append("org.apache.river.outrigger {\n");
        sb.append("    persistenceDirectory = \"").append(dir).append("\";\n");
        sb.append("    store = PoisonSuperclassesRestartTest.openStore(this);\n");
        sb.append("    serverExporter = PoisonSuperclassesRestartTest.testExporter();\n");
        sb.append("    initialLookupGroups = new String[]{};\n");
        sb.append("}\n");
        File f = tmp.newFile("outrigger-restart.config");
        Files.write(f.toPath(), sb.toString().getBytes(StandardCharsets.UTF_8));
        return f.getAbsolutePath();
    }

    private static PersistentOutriggerImpl boot(String config) throws Exception {
        PersistentOutriggerImpl server = new PersistentOutriggerImpl(new String[] { config }, null);
        server.start();
        return server;
    }

    private static void destroyQuietly(PersistentOutriggerImpl server) {
        try {
            server.destroy();
        } catch (Throwable ignored) {
            // best effort: ends the server's threads so the test JVM can exit
        }
    }

    private static String text(Object... parts) {
        StringBuilder sb = new StringBuilder();
        for (Object part : parts) sb.append(part);
        return sb.toString();
    }

    private static InvalidObjectException invalidObject(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c instanceof InvalidObjectException) return (InvalidObjectException) c;
        }
        return null;
    }

    /** What happened at each step of one run. */
    private static final class Outcome {
        Throwable refusedAtWire;
        Throwable writeFailure;
        boolean reachedServer;
        List<String> replayed = new ArrayList<String>();
        Throwable restartFailure;

        String observed() {
            return text("R1 OBSERVED: refusedAtWire=", describe(refusedAtWire),
                    "; reachedServer=", reachedServer,
                    "; writeFailure=", describe(writeFailure),
                    "; writesReplayed=", replayed,
                    "; restartFailure=", describe(restartFailure));
        }

        private static String describe(Throwable t) {
            return t == null ? "none" : t.getClass().getName();
        }
    }

    /**
     * Boots a server on a fresh directory, writes one honest entry and then (if {@code poison}) one rep
     * with a null superclass name through the DER wire path, closes the store, replays the log through
     * the real store, and boots a second server on the same directory.
     */
    private Outcome run(boolean poison) throws Exception {
        exporter = new ProxyExporter();
        String dir = new File(tmp.getRoot(), "space").getAbsolutePath().replace('\\', '/');
        String config = writeConfig(dir);
        Outcome outcome = new Outcome();
        List<PersistentOutriggerImpl> started = new ArrayList<PersistentOutriggerImpl>();
        try {
            PersistentOutriggerImpl first = boot(config);
            started.add(first);
            first.write(wire(new EntryRep(new Wide("h", "x"))), null, Lease.FOREVER);

            if (poison) {
                EntryRep decoded = null;
                try {
                    decoded = wire(nullSuperclassRep());
                } catch (Exception e) {
                    outcome.refusedAtWire = e;
                }
                if (decoded != null) {
                    outcome.reachedServer = true;
                    try {
                        first.write(decoded, null, Lease.FOREVER);
                    } catch (Throwable t) {
                        outcome.writeFailure = t;
                    }
                }
            }
            lastStore.close();

            RecoveryProbe probe = new RecoveryProbe();
            LogStore reopened = new LogStore(ConfigurationProvider.getInstance(new String[] { config }));
            reopened.setupStore(probe, MarshallingFormat.ATOMIC_DER.getFormat());
            reopened.close();
            outcome.replayed = probe.writes;

            try {
                started.add(boot(config));
            } catch (Throwable t) {
                outcome.restartFailure = t;
            }
        } finally {
            for (int i = started.size() - 1; i >= 0; i--) destroyQuietly(started.get(i));
        }
        System.out.println(outcome.observed());
        return outcome;
    }

    /**
     * R1: a rep with a null superclass name must be refused at unmarshal, so the log never holds it and the
     * space restarts. On unfixed code the rep is accepted, logged, fails in the type tree, and the replay
     * of the log fails the restart (the prediction this test checks).
     */
    @Test
    public void r1_nullSuperclassWriteLeavesTheSpaceRestartable() throws Exception {
        Outcome o = run(true);
        String observed = o.observed();

        assertNotNull(text("the rep must be refused at unmarshal. ", observed), o.refusedAtWire);
        assertTrue(text("the refusal must be an InvalidObjectException. ", observed),
                invalidObject(o.refusedAtWire) != null);
        assertEquals(text("the refused rep must not reach the server. ", observed), false, o.reachedServer);
        assertNull(text("no server write fails. ", observed), o.writeFailure);
        assertEquals(text("the log must hold only the honest write. ", observed), 1, o.replayed.size());
        assertNull(text("the space must restart. ", observed), o.restartFailure);
    }

    /** R1 control: honest write only. The log holds it and the space restarts. Reads the same either way. */
    @Test
    public void r1control_honestWriteSurvivesARestart() throws Exception {
        Outcome o = run(false);
        String observed = o.observed();

        assertNull(observed, o.writeFailure);
        assertEquals(observed, 1, o.replayed.size());
        assertEquals(observed, "[]", o.replayed.get(0));
        assertNull(observed, o.restartFailure);
    }

    // ---- F2 (CL-TURNSTILE-0002): a refused write must leave no trace in the type registry ----

    /**
     * A Comment rep whose AbstractEntry hash differs from the one a stored Name recorded: what a client
     * holding another version of the shared superclass sends. The leaf (Comment) is a type the space has
     * not seen, the superclass is one it has.
     */
    private static EntryRep commentWithOtherSuperclassHash() throws Exception {
        EntryRep rep = new EntryRep(new Comment("c"));
        long[] other = rep.getHashes().clone();
        other[0] ^= 1L;
        set(rep, "hashes", other);
        return wire(rep);
    }

    /** The server behind the wrapper. */
    private static Object implOf(PersistentOutriggerImpl server) throws Exception {
        Object impl = server;
        for (Class<?> c = server.getClass(); c != null; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (OutriggerServerImpl.class.isAssignableFrom(f.getType())) {
                    f.setAccessible(true);
                    impl = f.get(server);
                }
            }
        }
        return impl;
    }

    /** How many event registrations the server holds ({@code eventRegistrations}). */
    private static int registrationsOf(PersistentOutriggerImpl server) throws Exception {
        Field f = OutriggerServerImpl.class.getDeclaredField("eventRegistrations");
        f.setAccessible(true);
        return ((Map<?, ?>) f.get(implOf(server))).size();
    }

    /** The registry the server checks writes against ({@code typeHashes}), copied. */
    private static Map<String, Long> registryOf(PersistentOutriggerImpl server) throws Exception {
        Field f = OutriggerServerImpl.class.getDeclaredField("typeHashes");
        f.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, Long> registry = (Map<String, Long>) f.get(implOf(server));
        synchronized (registry) {
            return new HashMap<String, Long>(registry);
        }
    }

    private static String attempt(PersistentOutriggerImpl server, EntryRep rep) throws Exception {
        try {
            server.write(rep, null, Lease.FOREVER);
            return "ACCEPTED";
        } catch (UnmarshalException e) {
            return text("REFUSED ", e.getMessage());
        }
    }

    /**
     * F2 part 1: a write refused for a superclass mismatch is refused again when retried, and the refusal
     * changes nothing in the registry. At 085efbe2d the leaf hash was recorded before the superclass was
     * checked, so the retry was ACCEPTED.
     *
     * <p>Runtime tier: moderate (one server; about a second).
     */
    @Test
    public void f2_refusedWriteIsRefusedAgainAndChangesNothing() throws Exception {
        exporter = new ProxyExporter();
        String config = writeConfig(new File(tmp.getRoot(), "space").getAbsolutePath().replace('\\', '/'));
        PersistentOutriggerImpl server = boot(config);
        try {
            server.write(wire(new EntryRep(new Name("a"))), null, Lease.FOREVER);
            Map<String, Long> before = registryOf(server);

            String first = attempt(server, commentWithOtherSuperclassHash());
            Map<String, Long> afterRefusal = registryOf(server);
            String retry = attempt(server, commentWithOtherSuperclassHash());
            String honest = attempt(server, wire(new EntryRep(new Comment("c"))));
            String observed = text("F2 OBSERVED: first=", first, "; retry=", retry, "; honest comment=", honest,
                    "; registry before=", before, "; after refusal=", afterRefusal);
            System.out.println(observed);

            assertEquals(observed, "REFUSED Class mismatch: net.jini.entry.AbstractEntry", first);
            assertEquals(observed, before, afterRefusal);
            assertEquals(observed, first, retry);
            assertEquals(observed, "ACCEPTED", honest);
            assertTrue(observed, registryOf(server).containsKey(Comment.class.getName()));
        } finally {
            destroyQuietly(server);
        }
    }

    /**
     * F2 part 2: after a refused write and its retry the persistent space restarts and still holds the
     * honest entry. At 085efbe2d the retry was accepted and logged, and replay threw "Class mismatch".
     *
     * <p>Runtime tier: moderate (starts two servers; a few seconds).
     */
    @Test
    public void f2_spaceRestartsAfterARefusedWriteAndItsRetry() throws Exception {
        exporter = new ProxyExporter();
        String config = writeConfig(new File(tmp.getRoot(), "space").getAbsolutePath().replace('\\', '/'));
        List<PersistentOutriggerImpl> started = new ArrayList<PersistentOutriggerImpl>();
        try {
            PersistentOutriggerImpl first = boot(config);
            started.add(first);
            first.write(wire(new EntryRep(new Name("a"))), null, Lease.FOREVER);
            String one = attempt(first, commentWithOtherSuperclassHash());
            String two = attempt(first, commentWithOtherSuperclassHash());
            lastStore.close();

            Throwable restartFailure = null;
            Object found = null;
            try {
                PersistentOutriggerImpl second = boot(config);
                started.add(second);
                found = second.read(wire(new EntryRep(new Name("a"))), null, 0, null);
            } catch (Throwable t) {
                restartFailure = t;
            }
            String observed = text("F2 OBSERVED: first=", one, "; retry=", two, "; restartFailure=",
                    restartFailure, "; Name found after restart=", found != null);
            System.out.println(observed);

            assertNull(observed, restartFailure);
            assertNotNull(observed, found);
        } finally {
            for (int i = started.size() - 1; i >= 0; i--) destroyQuietly(started.get(i));
        }
    }

    // ---- F2b: a class the space already knows must not excuse the classes above it ----

    /** A rep of {@code entry} carrying the given superclass names and hashes instead of its own, off the wire. */
    private static EntryRep withChain(Entry entry, String[] superclasses, long[] hashes) throws Exception {
        EntryRep rep = new EntryRep(entry);
        set(rep, "superclasses", superclasses);
        set(rep, "hashes", hashes);
        return wire(rep);
    }

    /**
     * Closes the first server's store, boots a second server on the same directory and reads
     * {@code template} from it. Returns what happened as text: the restart failure, or whether the entry
     * was found.
     */
    private String restartAndRead(String config, List<PersistentOutriggerImpl> started, Entry template)
            throws Exception {
        lastStore.close();
        try {
            PersistentOutriggerImpl second = boot(config);
            started.add(second);
            Object found = second.read(wire(new EntryRep(template)), null, 0, null);
            return found != null ? "RESTARTED, entry found" : "RESTARTED, entry missing";
        } catch (Throwable t) {
            return text("RESTART FAILED ", t);
        }
    }

    /**
     * F2b part 1: the leaf class is known to the space, the superclass hash is not the recorded one. The
     * write must be refused. The leaf is known because an honest Name was written (until F3, CL-TURNSTILE-0003,
     * a read with a Name template made it known without storing anything). The names and hashes of the
     * superclasses are the client's, and nothing ties them to the leaf hash.
     *
     * <p>MEASURED at 9447068b3 (this test, 2026-12-13): the write was ACCEPTED, because a matching leaf
     * ended the check; the log then held a Name with one AbstractEntry hash and a Comment with another, and
     * the restart failed with InternalSpaceException "Error recovering entries" (cause: Class mismatch).
     *
     * <p>Runtime tier: moderate (starts two servers; a few seconds).
     */
    @Test
    public void f2b_knownLeafDoesNotExcuseItsSuperclasses() throws Exception {
        exporter = new ProxyExporter();
        String config = writeConfig(new File(tmp.getRoot(), "space").getAbsolutePath().replace('\\', '/'));
        List<PersistentOutriggerImpl> started = new ArrayList<PersistentOutriggerImpl>();
        try {
            PersistentOutriggerImpl first = boot(config);
            started.add(first);
            String known = attempt(first, wire(new EntryRep(new Name("nobody"))));

            EntryRep name = new EntryRep(new Name("n"));
            long[] other = name.getHashes();
            other[0] ^= 1L;
            String hostile = attempt(first, withChain(new Name("n"), name.superclasses(), other));
            String honest = attempt(first, wire(new EntryRep(new Comment("c"))));
            String restart = restartAndRead(config, started, new Comment("c"));
            String observed = text("F2b OBSERVED: honest Name write=", known, "; known leaf, other superclass hash=",
                    hostile, "; honest comment=", honest, "; ", restart);
            System.out.println(observed);

            assertEquals(observed, "REFUSED Class mismatch: net.jini.entry.AbstractEntry", hostile);
            assertEquals(observed, "ACCEPTED", honest);
            assertEquals(observed, "RESTARTED, entry found", restart);
        } finally {
            for (int i = started.size() - 1; i >= 0; i--) destroyQuietly(started.get(i));
        }
    }

    /**
     * F2b part 2: the leaf is new, its first superclass is known and matches, and a second name above it
     * carries a hash that is not the recorded one. The write must be refused.
     *
     * <p>MEASURED at 9447068b3 (this test, 2026-12-13): the write was ACCEPTED, because a matching
     * superclass ended the check; the restart then failed with "Error recovering entries" (cause: Class
     * mismatch). One replay order was run; by reading typeCheck the other order meets the same mismatch.
     *
     * <p>Runtime tier: moderate (starts two servers; a few seconds).
     */
    @Test
    public void f2b_knownSuperclassDoesNotExcuseTheClassesAboveIt() throws Exception {
        exporter = new ProxyExporter();
        String config = writeConfig(new File(tmp.getRoot(), "space").getAbsolutePath().replace('\\', '/'));
        List<PersistentOutriggerImpl> started = new ArrayList<PersistentOutriggerImpl>();
        try {
            PersistentOutriggerImpl first = boot(config);
            started.add(first);
            EntryRep wide = new EntryRep(new Wide("h", "x"));
            first.write(wire(wide), null, Lease.FOREVER);
            String known = attempt(first, wire(new EntryRep(new Name("nobody"))));

            EntryRep comment = new EntryRep(new Comment("c"));
            String[] names = { comment.superclasses()[0], Wide.class.getName() };
            long[] hashes = { comment.getHashes()[0], wide.getHash() ^ 1L };
            Map<String, Long> before = registryOf(first);
            String hostile = attempt(first, withChain(new Comment("c"), names, hashes));
            Map<String, Long> after = registryOf(first);
            String restart = restartAndRead(config, started, new Wide("h", "x"));
            String observed = text("F2b OBSERVED: honest Name write=", known,
                    "; new leaf, known superclass, other hash above it=", hostile, "; ", restart,
                    "; registry before=", before, "; after=", after);
            System.out.println(observed);

            assertEquals(observed, text("REFUSED Class mismatch: ", Wide.class.getName()), hostile);
            assertEquals(observed, before, after);
            assertEquals(observed, "RESTARTED, entry found", restart);
        } finally {
            for (int i = started.size() - 1; i >= 0; i--) destroyQuietly(started.get(i));
        }
    }

    /**
     * One rep that names a class twice with two hashes is refused and records nothing, whether the two are
     * both superclasses or the leaf and a superclass. Neither name is known to the space beforehand, so
     * only the comparison inside the one rep can refuse it.
     *
     * <p>Runtime tier: moderate (one server; about a second).
     */
    @Test
    public void f2b_oneRepNamingAClassTwiceWithTwoHashesIsRefused() throws Exception {
        exporter = new ProxyExporter();
        String config = writeConfig(new File(tmp.getRoot(), "space").getAbsolutePath().replace('\\', '/'));
        PersistentOutriggerImpl server = boot(config);
        try {
            Map<String, Long> before = registryOf(server);
            String twoSuperclasses = attempt(server, withChain(new Comment("c"),
                    new String[] { "x.Twice", "x.Twice" }, new long[] { 1L, 2L }));
            long leafHash = new EntryRep(new Comment("c")).getHash();
            String leafAgain = attempt(server, withChain(new Comment("c"),
                    new String[] { Comment.class.getName() }, new long[] { leafHash ^ 1L }));
            Map<String, Long> after = registryOf(server);
            String observed = text("F2b OBSERVED: superclass twice=", twoSuperclasses, "; leaf again=", leafAgain,
                    "; registry before=", before, "; after=", after);
            System.out.println(observed);

            assertEquals(observed, "REFUSED Class mismatch: x.Twice", twoSuperclasses);
            assertEquals(observed, text("REFUSED Class mismatch: ", Comment.class.getName()), leafAgain);
            assertEquals(observed, before, after);
        } finally {
            destroyQuietly(server);
        }
    }

    // ---- F3 (CL-TURNSTILE-0003): only a write that is stored may put a class hash in the registry ----

    /** A rep of {@code entry} whose first superclass hash (AbstractEntry for Comment and Name) is not the true one, off the wire. */
    private static EntryRep withSuperclassHashFlipped(Entry entry) throws Exception {
        EntryRep rep = new EntryRep(entry);
        long[] other = rep.getHashes().clone();
        other[0] ^= 1L;
        set(rep, "hashes", other);
        return wire(rep);
    }

    /** A rep of {@code entry} whose own (leaf) class hash is not the true one, off the wire. */
    private static EntryRep withLeafHashFlipped(Entry entry) throws Exception {
        EntryRep rep = new EntryRep(entry);
        Field f = EntryRep.class.getDeclaredField("hash");
        f.setAccessible(true);
        f.setLong(rep, f.getLong(rep) ^ 1L);
        return wire(rep);
    }

    private static String attemptBatch(PersistentOutriggerImpl server, EntryRep... reps) throws Exception {
        long[] leases = new long[reps.length];
        Arrays.fill(leases, Lease.FOREVER);
        try {
            server.write(reps, null, leases);
            return "ACCEPTED";
        } catch (UnmarshalException e) {
            return text("REFUSED ", e.getMessage());
        }
    }

    /**
     * F3 (a): a template whose superclass hash is forged records nothing, so the honest write of that class
     * is accepted, the registry then holds the true hashes, a forged write is refused, and the space restarts.
     * At 19fabc41d the template recorded the forged AbstractEntry hash and the honest Comment write was
     * REFUSED (and at 9447068b3, which ended the walk at a known leaf, it was accepted and the restart failed
     * with "Error recovering entries": review-opus probeP1template).
     *
     * <p>Runtime tier: moderate (starts two servers; a few seconds).
     */
    @Test
    public void f3_templateWithForgedSuperclassHashRecordsNothingAndTheSpaceRestarts() throws Exception {
        exporter = new ProxyExporter();
        String config = writeConfig(new File(tmp.getRoot(), "space").getAbsolutePath().replace('\\', '/'));
        List<PersistentOutriggerImpl> started = new ArrayList<PersistentOutriggerImpl>();
        try {
            PersistentOutriggerImpl first = boot(config);
            started.add(first);
            first.read(withSuperclassHashFlipped(new Comment("t")), null, 0, null);
            Map<String, Long> afterTemplate = registryOf(first);
            String honest = attempt(first, wire(new EntryRep(new Comment("c"))));
            Map<String, Long> afterHonest = registryOf(first);
            String forged = attempt(first, withSuperclassHashFlipped(new Name("n")));
            String forgedLeaf = attempt(first, withLeafHashFlipped(new Name("n")));
            String restart = restartAndRead(config, started, new Comment("c"));
            EntryRep truth = new EntryRep(new Comment("c"));
            String observed = text("F3a OBSERVED: registry after template=", afterTemplate, "; honest comment=",
                    honest, "; registry after honest write=", afterHonest, "; forged name=", forged, "; ", restart);
            System.out.println(observed);

            assertEquals(observed, new HashMap<String, Long>(), afterTemplate);
            assertEquals(observed, "ACCEPTED", honest);
            assertEquals(observed, Long.valueOf(truth.getHashes()[0]), afterHonest.get(truth.superclasses()[0]));
            assertEquals(observed, "REFUSED Class mismatch: net.jini.entry.AbstractEntry", forged);
            assertEquals(observed, "RESTARTED, entry found", restart);
        } finally {
            for (int i = started.size() - 1; i >= 0; i--) destroyQuietly(started.get(i));
        }
    }

    /**
     * F3 (b), later entry refused: the first entry of a batch is a class the space has not seen, the second
     * carries a forged superclass hash for a stored class. The batch is refused and the first entry's class
     * is not recorded (at 19fabc41d it was), so the honest write of it is accepted and the space restarts.
     *
     * <p>Runtime tier: moderate (starts two servers; a few seconds).
     */
    @Test
    public void f3_refusedBatchRecordsNothingAndTheSpaceRestarts() throws Exception {
        exporter = new ProxyExporter();
        String config = writeConfig(new File(tmp.getRoot(), "space").getAbsolutePath().replace('\\', '/'));
        List<PersistentOutriggerImpl> started = new ArrayList<PersistentOutriggerImpl>();
        try {
            PersistentOutriggerImpl first = boot(config);
            started.add(first);
            first.write(wire(new EntryRep(new Name("a"))), null, Lease.FOREVER);
            Map<String, Long> before = registryOf(first);
            String batch = attemptBatch(first, wire(new EntryRep(new Comment("b0"))),
                    withSuperclassHashFlipped(new Name("b1")));
            Map<String, Long> after = registryOf(first);
            String honest = attempt(first, wire(new EntryRep(new Comment("c"))));
            String restart = restartAndRead(config, started, new Comment("c"));
            String observed = text("F3b OBSERVED: batch=", batch, "; registry before=", before, "; after=", after,
                    "; honest comment=", honest, "; ", restart);
            System.out.println(observed);

            assertEquals(observed, "REFUSED Class mismatch: net.jini.entry.AbstractEntry", batch);
            assertEquals(observed, before, after);
            assertEquals(observed, "ACCEPTED", honest);
            assertEquals(observed, "RESTARTED, entry found", restart);
        } finally {
            for (int i = started.size() - 1; i >= 0; i--) destroyQuietly(started.get(i));
        }
    }

    /**
     * F3 (b), two entries disagree: nothing is known beforehand and two entries of one batch name the same
     * class with two hashes. Only a check that carries the classes of the earlier entries into the later
     * ones can refuse it (this also kills mutant M3 of review-opus, F-B, on the batch route). Nothing is
     * recorded (review-opus probeP1batch: at 19fabc41d the space then failed to restart).
     *
     * <p>Runtime tier: moderate (starts two servers; a few seconds).
     */
    @Test
    public void f3_batchWhoseEntriesDisagreeIsRefusedAndRecordsNothing() throws Exception {
        exporter = new ProxyExporter();
        String config = writeConfig(new File(tmp.getRoot(), "space").getAbsolutePath().replace('\\', '/'));
        List<PersistentOutriggerImpl> started = new ArrayList<PersistentOutriggerImpl>();
        try {
            PersistentOutriggerImpl first = boot(config);
            started.add(first);
            Map<String, Long> before = registryOf(first);
            String batch = attemptBatch(first, withSuperclassHashFlipped(new Comment("b0")),
                    withLeafHashFlipped(new Comment("b1")));
            Map<String, Long> after = registryOf(first);
            String honest = attempt(first, wire(new EntryRep(new Comment("c"))));
            String restart = restartAndRead(config, started, new Comment("c"));
            String observed = text("F3b OBSERVED: batch=", batch, "; registry before=", before, "; after=", after,
                    "; honest comment=", honest, "; ", restart);
            System.out.println(observed);

            assertEquals(observed, text("REFUSED Class mismatch: ", Comment.class.getName()), batch);
            assertEquals(observed, before, after);
            assertEquals(observed, "ACCEPTED", honest);
            assertEquals(observed, "RESTARTED, entry found", restart);
        } finally {
            for (int i = started.size() - 1; i >= 0; i--) destroyQuietly(started.get(i));
        }
    }

    /**
     * A listener the store can write. The registration record holds the listener in DER form, which needs
     * an {@code @AtomicSerial} class. MEASURED 2026-12-14 at 65a4a3648 (this harness, one run): with a
     * {@code java.lang.reflect.Proxy} listener the notify call returned normally, the log record was left
     * unreadable and the restart failed with "Error consuming log file" (OptionalDataException); the same
     * silent store failure as the join-state record, see {@link StoreWithoutJoinState}.
     */
    @AtomicSerial
    public static class StoredListener implements RemoteEventListener, Serializable {
        private static final long serialVersionUID = 1L;
        private static final String ID = "id";

        public static SerialForm[] serialForm() {
            return new SerialForm[] { new SerialForm(ID, String.class) };
        }

        public static void serialize(PutArg arg, StoredListener l) throws IOException {
            arg.put(ID, l.id);
            arg.writeArgs();
        }

        public final String id;

        public StoredListener(String id) { this.id = id; }

        public StoredListener(GetArg arg) throws IOException, ClassNotFoundException {
            this(arg.get(ID, null, String.class));
        }

        /** Events received, by listener id. A listener recovered after a restart is a new object with the same id. */
        private static final ConcurrentMap<String, AtomicInteger> EVENTS = new ConcurrentHashMap<String, AtomicInteger>();

        static int eventsFor(String id) {
            AtomicInteger n = EVENTS.get(id);
            return n == null ? 0 : n.get();
        }

        public void notify(RemoteEvent theEvent) {
            EVENTS.putIfAbsent(id, new AtomicInteger());
            EVENTS.get(id).incrementAndGet();
        }
    }

    /** One template call of the kind a read-only client makes, with both hashes of a Comment template forged. */
    private enum ReadOnlyCall {
        READ(false) { void call(PersistentOutriggerImpl s, EntryRep t) throws Exception { s.read(t, null, 0, null); } },
        TAKE_IF_EXISTS(false) { void call(PersistentOutriggerImpl s, EntryRep t) throws Exception { s.takeIfExists(t, null, 0, null); } },
        CONTENTS(false) { void call(PersistentOutriggerImpl s, EntryRep t) throws Exception { s.contents(new EntryRep[] { t }, null, 60000L, 10L); } },
        READ_IF_EXISTS(false) { void call(PersistentOutriggerImpl s, EntryRep t) throws Exception { s.readIfExists(t, null, 0, null); } },
        TAKE(false) { void call(PersistentOutriggerImpl s, EntryRep t) throws Exception { s.take(t, null, 0, null); } },
        TAKE_MULTIPLE(false) { void call(PersistentOutriggerImpl s, EntryRep t) throws Exception { s.take(new EntryRep[] { t }, null, 0L, 10, null); } },
        CONTENTS_SINGLE(false) { void call(PersistentOutriggerImpl s, EntryRep t) throws Exception { s.contents(t, null); } },
        NOTIFY(false) { void call(PersistentOutriggerImpl s, EntryRep t) throws Exception { s.notify(t, null, listener(), 60000L, null); } },
        AVAILABILITY(false) { void call(PersistentOutriggerImpl s, EntryRep t) throws Exception { s.registerForAvailabilityEvent(new EntryRep[] { t }, null, true, listener(), 60000L, null); } },

        // The eight overloads that take a CEL filter envelope. Each checks its template at its own entry
        // (typeCheck, before the filter is admitted) and a shared method checks it again, so no call above
        // reaches these eight checks (review-fablepatches-opus C1: the mutants N3 and N4 survived).
        READ_FILTERED(true) { void call(PersistentOutriggerImpl s, EntryRep t) throws Exception { s.read(t, null, 0, null, JUNK_FILTER); } },
        READ_IF_EXISTS_FILTERED(true) { void call(PersistentOutriggerImpl s, EntryRep t) throws Exception { s.readIfExists(t, null, 0, null, JUNK_FILTER); } },
        TAKE_FILTERED(true) { void call(PersistentOutriggerImpl s, EntryRep t) throws Exception { s.take(t, null, 0, null, JUNK_FILTER); } },
        TAKE_IF_EXISTS_FILTERED(true) { void call(PersistentOutriggerImpl s, EntryRep t) throws Exception { s.takeIfExists(t, null, 0, null, JUNK_FILTER); } },
        NOTIFY_FILTERED(true) { void call(PersistentOutriggerImpl s, EntryRep t) throws Exception { s.notify(t, null, listener(), 60000L, null, JUNK_FILTER); } },
        AVAILABILITY_FILTERED(true) { void call(PersistentOutriggerImpl s, EntryRep t) throws Exception { s.registerForAvailabilityEvent(new EntryRep[] { t }, null, true, listener(), 60000L, null, JUNK_FILTER); } },
        CONTENTS_FILTERED(true) { void call(PersistentOutriggerImpl s, EntryRep t) throws Exception { s.contents(new EntryRep[] { t }, null, 60000L, 10L, JUNK_FILTER); } },
        TAKE_MULTIPLE_FILTERED(true) { void call(PersistentOutriggerImpl s, EntryRep t) throws Exception { s.take(new EntryRep[] { t }, null, 0L, 10, null, JUNK_FILTER); } };

        /**
         * A well-formed filter envelope around bytes that are not a CEL filter. The server decodes the
         * envelope, checks the template's classes, and only then admits the filter, which rejects these
         * bytes. A call that reached its class check therefore ends in a {@link FilterRejectedException}.
         */
        static final byte[] JUNK_FILTER = FilterEnvelope.encode(new byte[] { 0 });

        /** True for the overloads that take a filter envelope: they end in a FilterRejectedException. */
        final boolean filtered;

        ReadOnlyCall(boolean filtered) { this.filtered = filtered; }

        /** A listener that is never called: the registration is the call under test. */
        static RemoteEventListener listener() {
            return new StoredListener("L");
        }

        abstract void call(PersistentOutriggerImpl s, EntryRep t) throws Exception;
    }

    /** A Comment template with both of its hashes (leaf and AbstractEntry) forged, off the wire. */
    private static EntryRep forgedCommentTemplate() throws Exception {
        EntryRep forged = new EntryRep(new Comment("t"));
        long[] other = forged.getHashes().clone();
        other[0] ^= 1L;
        set(forged, "hashes", other);
        Field leaf = EntryRep.class.getDeclaredField("hash");
        leaf.setAccessible(true);
        leaf.setLong(forged, leaf.getLong(forged) ^ 1L);
        return wire(forged);
    }

    /**
     * F3 (c): a client that only reads names a class nobody has written, with forged hashes (leaf and
     * superclass). Its call stores nothing, so it must leave nothing in the registry and a later honest
     * write of that class must be accepted. At 19fabc41d the forged hashes were recorded and the honest
     * write was refused.
     *
     * <p>Runtime tier: fast (one server; about a second).
     */
    private void readOnlyClientCannotBlockAnHonestWrite(ReadOnlyCall call) throws Exception {
        exporter = new ProxyExporter();
        String config = writeConfig(new File(tmp.getRoot(), "space").getAbsolutePath().replace('\\', '/'));
        PersistentOutriggerImpl server = boot(config);
        try {
            boolean filterRejected = false;
            try {
                call.call(server, forgedCommentTemplate());
            } catch (FilterRejectedException e) {
                filterRejected = true;
            }
            Map<String, Long> afterCall = registryOf(server);
            String honest = attempt(server, wire(new EntryRep(new Comment("c"))));
            String observed = text("F3c OBSERVED: ", call, " filter rejected=", filterRejected, "; registry after=",
                    afterCall, "; honest comment=", honest);
            System.out.println(observed);

            // A filtered call that did not end in a rejection never reached its filter, so it proved nothing.
            assertEquals(observed, call.filtered, filterRejected);
            assertEquals(observed, new HashMap<String, Long>(), afterCall);
            assertEquals(observed, "ACCEPTED", honest);
        } finally {
            destroyQuietly(server);
        }
    }

    @Test
    public void f3_readOnlyClientsReadCannotBlockAnHonestWrite() throws Exception {
        readOnlyClientCannotBlockAnHonestWrite(ReadOnlyCall.READ);
    }

    @Test
    public void f3_readOnlyClientsTakeIfExistsCannotBlockAnHonestWrite() throws Exception {
        readOnlyClientCannotBlockAnHonestWrite(ReadOnlyCall.TAKE_IF_EXISTS);
    }

    @Test
    public void f3_readOnlyClientsContentsCannotBlockAnHonestWrite() throws Exception {
        readOnlyClientCannotBlockAnHonestWrite(ReadOnlyCall.CONTENTS);
    }

    // The six below add the remaining unfiltered overloads. readIfExists and take reach only the check in
    // the shared getMatch, which read and takeIfExists already reach; they are kept for the full set.
    // notify and the availability registration matter most: their templates ARE kept and logged, which is
    // the call most likely to be mistaken for a store and switched to recordTypes. The eight filtered
    // overloads further down are the ones that reach checks of their own.

    @Test
    public void f3_readOnlyClientsReadIfExistsCannotBlockAnHonestWrite() throws Exception {
        readOnlyClientCannotBlockAnHonestWrite(ReadOnlyCall.READ_IF_EXISTS);
    }

    @Test
    public void f3_readOnlyClientsTakeCannotBlockAnHonestWrite() throws Exception {
        readOnlyClientCannotBlockAnHonestWrite(ReadOnlyCall.TAKE);
    }

    @Test
    public void f3_readOnlyClientsTakeMultipleCannotBlockAnHonestWrite() throws Exception {
        readOnlyClientCannotBlockAnHonestWrite(ReadOnlyCall.TAKE_MULTIPLE);
    }

    @Test
    public void f3_readOnlyClientsContentsSingleCannotBlockAnHonestWrite() throws Exception {
        readOnlyClientCannotBlockAnHonestWrite(ReadOnlyCall.CONTENTS_SINGLE);
    }

    @Test
    public void f3_readOnlyClientsNotifyCannotBlockAnHonestWrite() throws Exception {
        readOnlyClientCannotBlockAnHonestWrite(ReadOnlyCall.NOTIFY);
    }

    @Test
    public void f3_readOnlyClientsAvailabilityCannotBlockAnHonestWrite() throws Exception {
        readOnlyClientCannotBlockAnHonestWrite(ReadOnlyCall.AVAILABILITY);
    }

    // The eight overloads that take a CEL filter envelope, each with a class check of its own.

    @Test
    public void f3_readOnlyClientsReadFilteredCannotBlockAnHonestWrite() throws Exception {
        readOnlyClientCannotBlockAnHonestWrite(ReadOnlyCall.READ_FILTERED);
    }

    @Test
    public void f3_readOnlyClientsReadIfExistsFilteredCannotBlockAnHonestWrite() throws Exception {
        readOnlyClientCannotBlockAnHonestWrite(ReadOnlyCall.READ_IF_EXISTS_FILTERED);
    }

    @Test
    public void f3_readOnlyClientsTakeFilteredCannotBlockAnHonestWrite() throws Exception {
        readOnlyClientCannotBlockAnHonestWrite(ReadOnlyCall.TAKE_FILTERED);
    }

    @Test
    public void f3_readOnlyClientsTakeIfExistsFilteredCannotBlockAnHonestWrite() throws Exception {
        readOnlyClientCannotBlockAnHonestWrite(ReadOnlyCall.TAKE_IF_EXISTS_FILTERED);
    }

    @Test
    public void f3_readOnlyClientsNotifyFilteredCannotBlockAnHonestWrite() throws Exception {
        readOnlyClientCannotBlockAnHonestWrite(ReadOnlyCall.NOTIFY_FILTERED);
    }

    @Test
    public void f3_readOnlyClientsAvailabilityFilteredCannotBlockAnHonestWrite() throws Exception {
        readOnlyClientCannotBlockAnHonestWrite(ReadOnlyCall.AVAILABILITY_FILTERED);
    }

    @Test
    public void f3_readOnlyClientsContentsFilteredCannotBlockAnHonestWrite() throws Exception {
        readOnlyClientCannotBlockAnHonestWrite(ReadOnlyCall.CONTENTS_FILTERED);
    }

    @Test
    public void f3_readOnlyClientsTakeMultipleFilteredCannotBlockAnHonestWrite() throws Exception {
        readOnlyClientCannotBlockAnHonestWrite(ReadOnlyCall.TAKE_MULTIPLE_FILTERED);
    }

    /**
     * Guard for "templates check but never record": a template whose hash disagrees with a class the space
     * has stored is still refused, and the refusal changes nothing.
     *
     * <p>Runtime tier: fast (one server; about a second).
     */
    @Test
    public void f3_templateIsStillCheckedAgainstWrittenClasses() throws Exception {
        exporter = new ProxyExporter();
        String config = writeConfig(new File(tmp.getRoot(), "space").getAbsolutePath().replace('\\', '/'));
        PersistentOutriggerImpl server = boot(config);
        try {
            server.write(wire(new EntryRep(new Name("a"))), null, Lease.FOREVER);
            Map<String, Long> before = registryOf(server);
            String leaf;
            try {
                server.read(withLeafHashFlipped(new Name("t")), null, 0, null);
                leaf = "ACCEPTED";
            } catch (UnmarshalException e) {
                leaf = text("REFUSED ", e.getMessage());
            }
            String superclass;
            try {
                server.read(withSuperclassHashFlipped(new Name("t")), null, 0, null);
                superclass = "ACCEPTED";
            } catch (UnmarshalException e) {
                superclass = text("REFUSED ", e.getMessage());
            }
            Map<String, Long> after = registryOf(server);
            String observed = text("F3 OBSERVED: leaf template=", leaf, "; superclass template=", superclass,
                    "; registry before=", before, "; after=", after);
            System.out.println(observed);

            assertEquals(observed, text("REFUSED Class mismatch: ", Name.class.getName()), leaf);
            assertEquals(observed, "REFUSED Class mismatch: net.jini.entry.AbstractEntry", superclass);
            assertEquals(observed, before, after);
        } finally {
            destroyQuietly(server);
        }
    }

    // ---- F3, review3-fable (2026-12-14): the store sites, and the refusals that are not about classes ----
    //
    // MEASURED 2026-12-14 at 65a4a3648, before these tests existed (one build per change): the 14 tests
    // of this class all passed with the batch write never recording, with recovery never recording, and
    // with either write recording at its first check, before the lease and the transaction are looked at.

    /** A transaction whose manager refuses every join, so a write under it is refused before it is stored. */
    private static ServerTransaction transactionThatCannotBeJoined() {
        TransactionManager mgr = (TransactionManager) Proxy.newProxyInstance(
            PoisonSuperclassesRestartTest.class.getClassLoader(),
            new Class<?>[] { TransactionManager.class },
            new InvocationHandler() {
                public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                    switch (method.getName()) {
                        case "join": throw new CannotJoinException("test manager refuses every join");
                        case "equals": return proxy == args[0];
                        case "hashCode": return System.identityHashCode(proxy);
                        case "toString": return "RefusingTransactionManager";
                        default: return null;
                    }
                }
            });
        return new ServerTransaction(mgr, 7L);
    }

    /**
     * A batch that is stored records its classes: afterwards a write that disagrees with it is refused and
     * the space restarts. A batch write that stored its entries without recording them would let a later
     * write disagree with them, and the log would then hold two hashes for one class.
     *
     * <p>Runtime tier: moderate (starts two servers; a few seconds).
     */
    @Test
    public void f3_storedBatchRecordsItsClassesAndTheSpaceRestarts() throws Exception {
        exporter = new ProxyExporter();
        String config = writeConfig(new File(tmp.getRoot(), "space").getAbsolutePath().replace('\\', '/'));
        List<PersistentOutriggerImpl> started = new ArrayList<PersistentOutriggerImpl>();
        try {
            PersistentOutriggerImpl first = boot(config);
            started.add(first);
            String batch = attemptBatch(first, wire(new EntryRep(new Comment("b0"))),
                    wire(new EntryRep(new Name("b1"))));
            Map<String, Long> afterBatch = registryOf(first);
            String forged = attempt(first, withSuperclassHashFlipped(new Name("n")));
            String forgedLeaf = attempt(first, withLeafHashFlipped(new Name("n")));
            String restart = restartAndRead(config, started, new Comment("b0"));
            EntryRep truth = new EntryRep(new Comment("c"));
            String observed = text("F3 OBSERVED: batch=", batch, "; registry after batch=", afterBatch,
                    "; forged name=", forged, "; forged name leaf=", forgedLeaf, "; ", restart);
            System.out.println(observed);

            assertEquals(observed, "ACCEPTED", batch);
            assertEquals(observed, Long.valueOf(truth.getHash()), afterBatch.get(Comment.class.getName()));
            assertEquals(observed, Long.valueOf(truth.getHashes()[0]), afterBatch.get(truth.superclasses()[0]));
            assertEquals(observed, "REFUSED Class mismatch: net.jini.entry.AbstractEntry", forged);
            // The batch's second entry is a different class: it must be recorded too, not only the first.
            assertEquals(observed, text("REFUSED Class mismatch: ", Name.class.getName()), forgedLeaf);
            assertEquals(observed, "RESTARTED, entry found", restart);
        } finally {
            for (int i = started.size() - 1; i >= 0; i--) destroyQuietly(started.get(i));
        }
    }

    /**
     * A restart rebuilds the registry from the stored entries: the restarted space holds the same hashes
     * and still refuses a write that disagrees with an entry it recovered. Without that, a write after a
     * restart could disagree with a recovered entry and the next restart would fail.
     *
     * <p>Runtime tier: moderate (starts two servers; a few seconds).
     */
    @Test
    public void f3_restartRebuildsTheRegistryFromTheStoredEntries() throws Exception {
        exporter = new ProxyExporter();
        String config = writeConfig(new File(tmp.getRoot(), "space").getAbsolutePath().replace('\\', '/'));
        List<PersistentOutriggerImpl> started = new ArrayList<PersistentOutriggerImpl>();
        try {
            PersistentOutriggerImpl first = boot(config);
            started.add(first);
            first.write(wire(new EntryRep(new Name("a"))), null, Lease.FOREVER);
            Map<String, Long> beforeRestart = registryOf(first);
            lastStore.close();
            PersistentOutriggerImpl second = boot(config);
            started.add(second);
            Map<String, Long> afterRestart = registryOf(second);
            String forged = attempt(second, withSuperclassHashFlipped(new Comment("c")));
            String honest = attempt(second, wire(new EntryRep(new Comment("c"))));
            String observed = text("F3 OBSERVED: registry before restart=", beforeRestart, "; after restart=",
                    afterRestart, "; forged comment=", forged, "; honest comment=", honest);
            System.out.println(observed);

            assertEquals(observed, 2, beforeRestart.size());
            assertEquals(observed, beforeRestart, afterRestart);
            assertEquals(observed, "REFUSED Class mismatch: net.jini.entry.AbstractEntry", forged);
            assertEquals(observed, "ACCEPTED", honest);
        } finally {
            for (int i = started.size() - 1; i >= 0; i--) destroyQuietly(started.get(i));
        }
    }

    /**
     * A single write refused for its lease, or because its transaction cannot be joined, stores nothing
     * and so records nothing: the forged hashes it carried do not block the honest write that follows.
     * MEASURED 2026-12-14 with the server code of 19fabc41d (one run): this test failed there, because the
     * first check recorded the forged hashes before the lease and the transaction were looked at.
     *
     * <p>Not covered: a transaction that joins and is no longer active when the write is stored. Recording
     * ahead of that check passes this test (review-fablepatches-opus, mutants N6 and N7, severity LOW: a
     * client that may write can already fix a hash by writing under a transaction that then aborts).
     *
     * <p>Runtime tier: fast (one server; about a second).
     */
    @Test
    public void f3_singleWriteRefusedForItsLeaseOrBecauseItsTransactionCannotBeJoinedRecordsNothing() throws Exception {
        exporter = new ProxyExporter();
        String config = writeConfig(new File(tmp.getRoot(), "space").getAbsolutePath().replace('\\', '/'));
        PersistentOutriggerImpl server = boot(config);
        try {
            String badLease;
            try {
                server.write(withSuperclassHashFlipped(new Comment("l")), null, -5L);
                badLease = "ACCEPTED";
            } catch (IllegalArgumentException e) {
                badLease = "REFUSED IllegalArgumentException";
            }
            Map<String, Long> afterLease = registryOf(server);
            String badTransaction;
            try {
                server.write(withSuperclassHashFlipped(new Comment("t")), transactionThatCannotBeJoined(),
                        Lease.FOREVER);
                badTransaction = "ACCEPTED";
            } catch (TransactionException e) {
                badTransaction = text("REFUSED ", e.getClass().getSimpleName());
            }
            Map<String, Long> afterTransaction = registryOf(server);
            String honest = attempt(server, wire(new EntryRep(new Comment("c"))));
            String observed = text("F3 OBSERVED: bad lease=", badLease, "; registry after=", afterLease,
                    "; bad transaction=", badTransaction, "; registry after=", afterTransaction,
                    "; honest comment=", honest);
            System.out.println(observed);

            assertEquals(observed, "REFUSED IllegalArgumentException", badLease);
            assertEquals(observed, new HashMap<String, Long>(), afterLease);
            assertEquals(observed, "REFUSED CannotJoinException", badTransaction);
            assertEquals(observed, new HashMap<String, Long>(), afterTransaction);
            assertEquals(observed, "ACCEPTED", honest);
        } finally {
            destroyQuietly(server);
        }
    }

    /**
     * A batch refused because its transaction cannot be joined stores nothing and so records nothing. (The
     * batch write checks the leases before the classes, so a bad lease does not reach the class check.)
     * Not covered: a transaction that joins and is no longer active when the batch is stored (see the
     * single-write test above).
     *
     * <p>Runtime tier: fast (one server; about a second).
     */
    @Test
    public void f3_batchWriteRefusedBecauseItsTransactionCannotBeJoinedRecordsNothing() throws Exception {
        exporter = new ProxyExporter();
        String config = writeConfig(new File(tmp.getRoot(), "space").getAbsolutePath().replace('\\', '/'));
        PersistentOutriggerImpl server = boot(config);
        try {
            EntryRep[] reps = { withSuperclassHashFlipped(new Comment("b0")),
                    withSuperclassHashFlipped(new Comment("b1")) };
            String badTransaction;
            try {
                server.write(reps, transactionThatCannotBeJoined(), new long[] { Lease.FOREVER, Lease.FOREVER });
                badTransaction = "ACCEPTED";
            } catch (TransactionException e) {
                badTransaction = text("REFUSED ", e.getClass().getSimpleName());
            }
            Map<String, Long> afterTransaction = registryOf(server);
            String honest = attempt(server, wire(new EntryRep(new Comment("c"))));
            String observed = text("F3 OBSERVED: bad transaction=", badTransaction, "; registry after=",
                    afterTransaction, "; honest comment=", honest);
            System.out.println(observed);

            assertEquals(observed, "REFUSED CannotJoinException", badTransaction);
            assertEquals(observed, new HashMap<String, Long>(), afterTransaction);
            assertEquals(observed, "ACCEPTED", honest);
        } finally {
            destroyQuietly(server);
        }
    }

    /** Rounds of {@link #f3_twoBatchesRacingOverNewClassesOneIsStoredWholeTheOtherLeavesNothing}. */
    private static final int RACE_ROUNDS = 400;

    /**
     * Two batches race over two classes nobody has written, and disagree about both. Whatever the timing,
     * one batch is stored whole and the registry holds its two hashes; the other is refused and leaves
     * nothing. If the store site recorded entry by entry, each batch could record one class and then be
     * refused on the other: nothing stored, and a mixed pair of hashes left behind that fits neither
     * client. This test cannot fail on correct code. On code that records entry by entry it fails only in
     * a round where the two threads interleave, so a pass is weaker evidence than a failure. MEASURED
     * 2026-12-14 at 65a4a3648 with the store site changed to record entry by entry: failed in 5 builds of
     * 5, each time in round 0 (the first, cold round); the later rounds were never reached there.
     *
     * <p>Runtime tier: moderate (one server, {@value #RACE_ROUNDS} rounds of two threads).
     */
    @Test
    public void f3_twoBatchesRacingOverNewClassesOneIsStoredWholeTheOtherLeavesNothing() throws Exception {
        exporter = new ProxyExporter();
        String config = writeConfig(new File(tmp.getRoot(), "space").getAbsolutePath().replace('\\', '/'));
        final PersistentOutriggerImpl server = boot(config);
        try {
            String violation = null;
            int roundsRun = 0;
            for (int round = 0; round < RACE_ROUNDS && violation == null; round++) {
                roundsRun++;
                final String a = text("x.RaceA", round);
                final String b = text("x.RaceB", round);
                final EntryRep[][] batches = {
                    { withChain(new Comment("r"), new String[] { a }, new long[] { 1L }),
                      withChain(new Comment("r"), new String[] { b }, new long[] { 1L }) },
                    { withChain(new Comment("r"), new String[] { b }, new long[] { 2L }),
                      withChain(new Comment("r"), new String[] { a }, new long[] { 2L }) } };
                final String[] results = new String[2];
                final CyclicBarrier together = new CyclicBarrier(2);
                Thread[] writers = new Thread[2];
                for (int w = 0; w < 2; w++) {
                    final int me = w;
                    writers[w] = new Thread(new Runnable() {
                        public void run() {
                            try {
                                together.await(30L, TimeUnit.SECONDS);
                                results[me] = attemptBatch(server, batches[me]);
                            } catch (Throwable t) {
                                results[me] = text("FAILED ", t);
                            }
                        }
                    });
                    writers[w].start();
                }
                for (int w = 0; w < 2; w++) {
                    // Bounded, so a deadlock fails the test instead of hanging the build.
                    writers[w].join(30000L);
                    if (writers[w].isAlive() && violation == null) {
                        violation = text("round ", round, ": writer ", w, " did not finish in 30 s");
                    }
                }
                if (violation != null) break;
                Map<String, Long> registry = registryOf(server);
                boolean firstWon = "ACCEPTED".equals(results[0]);
                boolean secondWon = "ACCEPTED".equals(results[1]);
                Long winner = firstWon ? Long.valueOf(1L) : Long.valueOf(2L);
                if (firstWon == secondWon || !winner.equals(registry.get(a)) || !winner.equals(registry.get(b))) {
                    violation = text("round ", round, ": first=", results[0], "; second=", results[1],
                            "; registry ", a, "=", registry.get(a), ", ", b, "=", registry.get(b));
                }
            }
            String observed = text("F3 OBSERVED: race rounds run=", roundsRun, "; violation=", violation);
            System.out.println(observed);

            assertNull(observed, violation);
        } finally {
            destroyQuietly(server);
        }
    }

    /**
     * A registered template is kept and logged, but it is not a stored entry: recovery must neither record
     * its hashes nor check them. A notify template with forged hashes is registered, then the honest
     * write of that class is accepted (templates record nothing), so the log holds both. The space must
     * restart with the registration and the entry. MEASURED 2026-12-14 at 65a4a3648 (one build each): with
     * {@code recoverRegister} changed to check the recovered template ({@code typeCheck}) or to record it
     * ({@code recordTypes}), the restart failed with "Error recovering registrations" (cause: Class
     * mismatch), because this store replays the entries before the registrations. A client that may only
     * register for events could then stop the restart.
     *
     * <p>Runtime tier: moderate (starts two servers; a few seconds).
     */
    @Test
    public void f3_registeredTemplateWithForgedHashesDoesNotStopTheRestart() throws Exception {
        exporter = new ProxyExporter();
        String config = writeConfig(new File(tmp.getRoot(), "space").getAbsolutePath().replace('\\', '/'));
        List<PersistentOutriggerImpl> started = new ArrayList<PersistentOutriggerImpl>();
        try {
            PersistentOutriggerImpl first = boot(config);
            started.add(first);
            first.notify(forgedCommentTemplate(), null, ReadOnlyCall.listener(), 3600000L, null);
            int registered = registrationsOf(first);
            String honest = attempt(first, wire(new EntryRep(new Comment("c"))));
            String restart = restartAndRead(config, started, new Comment("c"));
            int recovered = started.size() == 2 ? registrationsOf(started.get(1)) : -1;
            String observed = text("F3 OBSERVED: registrations=", registered, "; honest comment=", honest, "; ",
                    restart, "; registrations after restart=", recovered);
            System.out.println(observed);

            assertEquals(observed, 1, registered);
            assertEquals(observed, "ACCEPTED", honest);
            assertEquals(observed, "RESTARTED, entry found", restart);
            assertEquals(observed, 1, recovered);
        } finally {
            for (int i = started.size() - 1; i >= 0; i--) destroyQuietly(started.get(i));
        }
    }

    /**
     * The registry is rebuilt from the log at restart, so a forged superclass hash is refused after a
     * restart exactly as before it. If recovery only checked the replayed entries and did not record them,
     * the restarted registry would be empty, the forged write would be accepted, and the next restart would
     * fail with "Class mismatch" (CL-TURNSTILE-0002 reached without a red test; review3-opus mutant M5,
     * recoverWrite calling typeCheck instead of recordTypes).
     *
     * <p>Runtime tier: moderate (starts two servers; a few seconds).
     */
    @Test
    public void rv3_registryIsRebuiltFromTheLogAtRestart() throws Exception {
        exporter = new ProxyExporter();
        String config = writeConfig(new File(tmp.getRoot(), "space").getAbsolutePath().replace('\\', '/'));
        List<PersistentOutriggerImpl> started = new ArrayList<PersistentOutriggerImpl>();
        try {
            PersistentOutriggerImpl first = boot(config);
            started.add(first);
            first.write(wire(new EntryRep(new Name("a"))), null, Lease.FOREVER);
            lastStore.close();
            PersistentOutriggerImpl second = boot(config);
            started.add(second);
            Map<String, Long> registry = registryOf(second);
            String forged = attempt(second, withSuperclassHashFlipped(new Comment("c")));
            String observed = text("RV3-RECOVER OBSERVED: registry after restart=", registry, "; forged comment=",
                    forged);
            System.out.println(observed);
            assertTrue(observed, registry.containsKey(Name.class.getName()));
            assertEquals(observed, "REFUSED Class mismatch: net.jini.entry.AbstractEntry", forged);
        } finally {
            for (int i = started.size() - 1; i >= 0; i--) destroyQuietly(started.get(i));
        }
    }

    /**
     * Pins the behaviour for a rep whose leaf class the space knows and whose superclass it does not: the
     * write is accepted, and the stored rep puts the new superclass name and hash in the registry (first
     * writer wins), so a later write that names that superclass with another hash is refused and the space
     * restarts. Nothing here is new capability, since a write of an unknown leaf could always record
     * arbitrary superclass names; the test makes a later change to this rule deliberate (review3-sonnet F-1).
     *
     * <p>Runtime tier: moderate (starts two servers; a few seconds).
     */
    @Test
    public void f3_knownLeafWithAnUnknownSuperclassIsAcceptedAndItsSuperclassRecorded() throws Exception {
        exporter = new ProxyExporter();
        String config = writeConfig(new File(tmp.getRoot(), "space").getAbsolutePath().replace('\\', '/'));
        List<PersistentOutriggerImpl> started = new ArrayList<PersistentOutriggerImpl>();
        try {
            PersistentOutriggerImpl first = boot(config);
            started.add(first);
            String known = attempt(first, wire(new EntryRep(new Name("a"))));
            EntryRep name = new EntryRep(new Name("n"));
            String abstractEntry = name.superclasses()[0];
            long abstractEntryHash = name.getHashes()[0];
            String extra = "x.Extra";
            String withExtra = attempt(first, withChain(new Name("n"), new String[] { abstractEntry, extra },
                    new long[] { abstractEntryHash, 7L }));
            Map<String, Long> registry = registryOf(first);
            String other = attempt(first, withChain(new Name("m"), new String[] { abstractEntry, extra },
                    new long[] { abstractEntryHash, 8L }));
            String restart = restartAndRead(config, started, new Name("n"));
            String observed = text("F-1 OBSERVED: honest Name=", known, "; known leaf, unknown superclass=",
                    withExtra, "; registry=", registry, "; same superclass, other hash=", other, "; ", restart);
            System.out.println(observed);

            assertEquals(observed, "ACCEPTED", known);
            assertEquals(observed, "ACCEPTED", withExtra);
            assertEquals(observed, Long.valueOf(7L), registry.get(extra));
            assertEquals(observed, text("REFUSED Class mismatch: ", extra), other);
            assertEquals(observed, "RESTARTED, entry found", restart);
        } finally {
            for (int i = started.size() - 1; i >= 0; i--) destroyQuietly(started.get(i));
        }
    }

    // ---- CL-TURNSTILE-0008 / RL-JGDMS-0376: a template matches only entries of its own class version ----
    //
    // Templates record no class hash (CL-TURNSTILE-0003), so a call that waits, or a registration made
    // before the first write of a class, can meet an entry written with another version of that class
    // (another hash). EntryRep.matches binds a template to its own class hash: an entry of the template's
    // class must carry the same hash, an entry of a subclass must carry the same hash at the position of
    // the template's class in its chain. Match-any templates are exempt.

    /** How long a waiting call waits for a write, in milliseconds. */
    private static final long WAIT_MS = 3000L;

    /** How long a call that must be handed an entry waits, in milliseconds (it returns when the entry arrives). */
    private static final long WAIT_POSITIVE_MS = 15000L;

    /** How long the write is held back so the call is waiting first, in milliseconds (r4_firstEntryOfAClassDoesNotHide...: a positive, so a late call still passes). */
    private static final long WRITE_AFTER_MS = 800L;

    /** The most a test waits for a waiting call to register its watcher, in milliseconds. */
    private static final long REGISTER_LIMIT_MS = 20000L;

    /** The most a test waits for the journal to process a write (an event at a registration), in milliseconds. */
    private static final long EVENT_LIMIT_MS = 10000L;

    /**
     * How long a call that must not be handed an entry is watched once the journal has processed the write, in
     * milliseconds. The journal has offered the call's watcher the transition by then (see
     * {@link #waitingCallMeetsWrite}), and a call thread that is handed an entry returns within microseconds, so
     * this bounds only how late a faulty server could return and be missed. It cannot fail a correct server,
     * however slow the write was.
     */
    private static final long NOT_HANDED_WATCH_MS = 1500L;

    /** How long a duplicate event is waited for once the expected number have arrived, in milliseconds. */
    private static final long DUPLICATE_WINDOW_MS = 300L;

    /** The most a test waits for a waiting call to return, in milliseconds. A hang fails the test. */
    private static final long WAIT_LIMIT_MS = 20000L;

    /** A call that waits for a matching entry. */
    private enum WaitingCall {
        TAKE { Object call(PersistentOutriggerImpl s, EntryRep t, long ms) throws Exception { return s.take(t, null, ms, null); } },
        READ { Object call(PersistentOutriggerImpl s, EntryRep t, long ms) throws Exception { return s.read(t, null, ms, null); } },
        TAKE_MULTIPLE { Object call(PersistentOutriggerImpl s, EntryRep t, long ms) throws Exception { return s.take(new EntryRep[] { t }, null, ms, 10, null); } },
        /** A take of two templates whose SECOND is the one under test (the first names a Name nobody writes). */
        TAKE_MULTIPLE_SECOND { Object call(PersistentOutriggerImpl s, EntryRep t, long ms) throws Exception { return s.take(new EntryRep[] { wire(new EntryRep(new Name("r5-nobody-writes-this"))), t }, null, ms, 10, null); } },
        /** A take of two templates whose FIRST is the one under test (the second names a Name nobody writes). */
        TAKE_MULTIPLE_FIRST { Object call(PersistentOutriggerImpl s, EntryRep t, long ms) throws Exception { return s.take(new EntryRep[] { t, wire(new EntryRep(new Name("r5-nobody-writes-this"))) }, null, ms, 10, null); } };

        abstract Object call(PersistentOutriggerImpl s, EntryRep t, long ms) throws Exception;

        /** Whether the call removes the entry it hands over (a take does, a read does not). */
        boolean removes() { return this != READ; }

        /** The entry a call handed back, or null if it handed back none (it timed out or failed). */
        EntryRep handedEntry(Object result) {
            if (result instanceof EntryRep) return (EntryRep) result;
            if (result instanceof EntryRep[] && ((EntryRep[]) result).length > 0) return ((EntryRep[]) result)[0];
            return null;
        }
    }

    /** What a waiting call was handed, and what the write that it waited for did. */
    private static final class Meeting {
        /** Whether the call had registered its watcher before the write was made. */
        boolean registered;
        String write;
        /** Whether the call is one that must be handed nothing; the four fields below are measured for it only. */
        boolean negative;
        /** Whether the journal had processed the write: a match-any registration made after the call's was told of it. */
        boolean processed;
        /** How many events that match-any registration held when the barrier ended (the barrier wants exactly one). */
        int events;
        /** Whether the call's watcher had been resolved with an entry when the barrier ended, before the call was interrupted. */
        boolean watcherResolvedWithEntry;
        /** Whether the space still held the written entry when the barrier ended, before the call was interrupted. */
        boolean writtenEntryKept;
        /** Whether the call was still waiting {@link #NOT_HANDED_WATCH_MS} after the journal had processed the write. */
        boolean waitingAfterWatch;
        boolean finished;
        EntryRep handed;
        String raw;
        /** Whether the space still held an entry that the call's template matches once the call had returned (measured for a positive call only). */
        boolean entryLeft;

        /** A measured value, or "n/a" where this kind of meeting does not measure it. */
        private String measured(boolean applies, boolean value) {
            return applies ? String.valueOf(value) : "n/a";
        }

        String observed(WaitingCall kind) {
            boolean barrier = negative && registered;
            return text("F4 OBSERVED: ", kind, " write=", write, "; call finished=", finished, "; handed=",
                    handed == null ? "nothing" : text(handed.classFor(), " hash=", handed.getHash()), "; raw=", raw,
                    "; watcher registered before the write=", registered,
                    "; journal processed the write=", measured(barrier, processed),
                    " (events at the match-any registration=", barrier ? String.valueOf(events) : "n/a", ")",
                    "; call's watcher resolved with an entry before the interrupt=", measured(barrier, watcherResolvedWithEntry),
                    "; written entry still in the space before the interrupt=", measured(barrier, writtenEntryKept),
                    "; still waiting after the watch=", measured(barrier, waitingAfterWatch),
                    "; entry left in the space=", measured(!negative, entryLeft));
        }
    }

    /**
     * For a call that must NOT be handed {@code written}: starts {@code kind} on {@code template} on its own thread,
     * waits until the call has registered its watcher (a latch counted down after {@code TransitionWatchers.add},
     * see {@link HookedTransitionWatchers}), registers a match-any notify, then writes. The notify is registered
     * after the call's watcher and the journal offers a transition to its watchers in registration order, so an
     * event at the notify proves the call's watcher has been offered the write. The call is then watched for
     * {@link #NOT_HANDED_WATCH_MS} and ended by an interrupt. No clock decides whether the write and the call met,
     * so a slow write cannot fail a correct server (review7-opus R7-3, MEASURED: a write of 2.5 s failed the six
     * tests of the earlier guard, "the two never met"). The call waits {@link #WAIT_POSITIVE_MS} so that a slow
     * write cannot outlast it. A null template is match-any.
     *
     * <p>The sentinel review7-opus proposed to end the call, an entry of the template's own version written after
     * the other version, cannot be written: the write of the other version records the class hash, and the space
     * refuses the template's own version as "Class mismatch" (see the REFUSED assertion of
     * {@code f3_knownLeafWithAnUnknownSuperclassIsAcceptedAndItsSuperclassRecorded}). The notify stands in for it.
     */
    private Meeting waitingCallMeetsWrite(WaitingCall kind, EntryRep template, EntryRep written) throws Exception {
        return meet(kind, template, written, false);
    }

    /**
     * As above for a call that must be handed the entry: it waits {@link #WAIT_POSITIVE_MS} and returns as soon
     * as the entry arrives, so a slow write (review4-opus R4-5: one failure in 17 runs under load, with a 3 s wait
     * and a write at 0.8 s) cannot time it out.
     */
    private Meeting positiveCallMeetsWrite(WaitingCall kind, EntryRep template, EntryRep written) throws Exception {
        return meet(kind, template, written, true);
    }

    private Meeting meet(WaitingCall kind, EntryRep template, EntryRep written, boolean handsIt) throws Exception {
        exporter = new ProxyExporter();
        String config = writeConfig(new File(tmp.getRoot(), "space").getAbsolutePath().replace('\\', '/'));
        final PersistentOutriggerImpl server = boot(config);
        try {
            final CountDownLatch registered = new CountDownLatch(1);
            HookedTransitionWatchers hook = hookTemplates(server);
            hook.arm(null, registered);
            final WaitingCall call = kind;
            final EntryRep tmpl = template;
            final Object[] result = new Object[1];
            Thread waiter = new Thread(new Runnable() {
                public void run() {
                    try {
                        result[0] = call.call(server, tmpl, WAIT_POSITIVE_MS);
                    } catch (Throwable t) {
                        result[0] = t;
                    }
                }
            });
            waiter.setDaemon(true);
            waiter.start();
            Meeting m = new Meeting();
            m.negative = !handsIt;
            m.registered = registered.await(REGISTER_LIMIT_MS, TimeUnit.MILLISECONDS);
            if (m.registered) {
                String told = text("meet-", System.nanoTime());
                if (!handsIt) server.notify(null, null, new StoredListener(told), 3600000L, null);
                // A copy off the wire made before the write: the server may change the object it is given, and the
                // space's own version of the class is the one this entry carries.
                EntryRep writtenCopy = wire(written);
                m.write = attempt(server, written);
                if (handsIt) {
                    waiter.join(WAIT_LIMIT_MS);
                } else {
                    m.processed = awaitEvents(told, 1, EVENT_LIMIT_MS);
                    m.events = StoredListener.eventsFor(told);
                    // The call's watcher has been offered the write by now. What it was resolved with, and
                    // whether the entry is still in the space, are read here, before the interrupt can
                    // disturb the call thread (review8-opus R8-1): no clock decides.
                    // The space is asked with a contents query, not a read: a read of the written fieldless Marker
                    // (and a match-any read) returns a query cookie although the entry is in the space (MEASURED).
                    m.watcherResolvedWithEntry = hook.resolvedWithAnEntry();
                    m.writtenEntryKept = firstBatchSize(server.contents(new EntryRep[] { writtenCopy }, null, EVENT_LIMIT_MS, 10L)) == 1;
                    waiter.join(NOT_HANDED_WATCH_MS);
                    m.waitingAfterWatch = waiter.isAlive();
                    if (m.waitingAfterWatch) {
                        waiter.interrupt();
                        waiter.join(WAIT_LIMIT_MS);
                    }
                }
            }
            m.finished = !waiter.isAlive();
            m.raw = text(result[0]);
            m.handed = kind.handedEntry(result[0]);
            // Only where the template is the space's own version: a read of the other version is refused as "Class mismatch".
            if (handsIt) m.entryLeft = server.read(template, null, 0L, null) instanceof EntryRep;
            System.out.println(m.observed(kind));
            return m;
        } finally {
            destroyQuietly(server);
        }
    }

    /**
     * The call was handed nothing although the journal had offered its watcher the write, and it was still
     * waiting afterwards. The handed check comes before the two that need a measurement, so that a server that
     * hands the entry fails with the entry shown; the other two turn a run in which nothing was measured from a
     * vacuous pass into a failure.
     */
    private static void assertNotHandedAndMet(Meeting m, String observed) {
        assertTrue(text("the call never registered its watcher, so nothing was measured: ", observed), m.registered);
        assertFalse(text("the call's watcher was resolved with the entry (the call was not interrupted by then): ", observed),
                m.watcherResolvedWithEntry);
        assertTrue(text("the written entry was removed from the space, though the call was handed nothing yet: ", observed),
                m.writtenEntryKept);
        assertNull(observed, m.handed);
        assertTrue(text("the match-any registration held ", m.events, " events, expected exactly 1, so the journal did not process the write once and nothing was measured: ", observed),
                m.processed);
        assertTrue(text("the call returned although nothing matched it: ", observed), m.waitingAfterWatch);
    }

    /** A take removes the entry it hands over and a read leaves it (review7-opus R7-5: nothing checked the space). */
    private static void assertEntryAfterCall(String observed, WaitingCall kind, boolean entryLeft) {
        assertEquals(observed, !kind.removes(), entryLeft);
    }

    private void otherVersionIsNotHanded(WaitingCall kind) throws Exception {
        Meeting m = waitingCallMeetsWrite(kind, wire(new EntryRep(new Comment())),
                withLeafHashFlipped(new Comment("v2")));
        String observed = m.observed(kind);
        assertEquals(observed, "ACCEPTED", m.write);
        assertTrue(observed, m.finished);
        assertNotHandedAndMet(m, observed);
    }

    private void ownVersionIsHanded(WaitingCall kind) throws Exception {
        Meeting m = positiveCallMeetsWrite(kind, wire(new EntryRep(new Comment())), wire(new EntryRep(new Comment("c"))));
        String observed = m.observed(kind);
        assertEquals(observed, "ACCEPTED", m.write);
        assertTrue(observed, m.finished);
        assertNotNull(observed, m.handed);
        assertEquals(observed, Comment.class.getName(), m.handed.classFor());
        assertEntryAfterCall(observed, kind, m.entryLeft);
    }

    /**
     * A take waits on a template of a class the space has never stored; a write of ANOTHER VERSION of that
     * class (another leaf hash) is accepted, because templates record nothing and the class is unseen. The
     * take must not be handed it: a take removes the entry, and the taker cannot use another version. At
     * 65a4a3648 (before RL-JGDMS-0376) the take was handed it (review3-opus R3-1, MEASURED: "TOOK rep
     * hash=...86 template hash=...87").
     *
     * <p>Runtime tier: moderate (one server; about 2 s).
     */
    @Test(timeout = 60000L)
    public void rv3_pendingTakeIsNotHandedAnotherVersionOfItsClass() throws Exception {
        otherVersionIsNotHanded(WaitingCall.TAKE);
    }

    /** As the take above, for a read: it must not be handed another version of its class. Tier: moderate (about 2 s). */
    @Test(timeout = 60000L)
    public void f4_pendingReadIsNotHandedAnotherVersionOfItsClass() throws Exception {
        otherVersionIsNotHanded(WaitingCall.READ);
    }

    /** As the take above, for a take of several templates (ContinuingQuery.handleMatch and the watcher; the journal catch-up loop is reached by r4_journalCatchUpOfTakeMultipleAppliesMatches). Tier: moderate (about 2 s). */
    @Test(timeout = 60000L)
    public void f4_pendingTakeMultipleIsNotHandedAnotherVersionOfItsClass() throws Exception {
        otherVersionIsNotHanded(WaitingCall.TAKE_MULTIPLE);
    }

    /** No regression: a waiting take is handed an entry written with the template's own version. Tier: fast. */
    @Test(timeout = 60000L)
    public void f4_pendingTakeIsHandedAnEntryOfItsOwnVersion() throws Exception {
        ownVersionIsHanded(WaitingCall.TAKE);
    }

    /** No regression, for a read. Tier: fast. */
    @Test(timeout = 60000L)
    public void f4_pendingReadIsHandedAnEntryOfItsOwnVersion() throws Exception {
        ownVersionIsHanded(WaitingCall.READ);
    }

    /** No regression, for a take of several templates. Tier: fast. */
    @Test(timeout = 60000L)
    public void f4_pendingTakeMultipleIsHandedAnEntryOfItsOwnVersion() throws Exception {
        ownVersionIsHanded(WaitingCall.TAKE_MULTIPLE);
    }

    /** A rep of {@code entry} whose hash at chain position {@code k} is not the true one, off the wire. */
    private static EntryRep withHashFlippedAt(Entry entry, int k) throws Exception {
        EntryRep rep = new EntryRep(entry);
        long[] other = rep.getHashes().clone();
        other[k] ^= 1L;
        set(rep, "hashes", other);
        return wire(rep);
    }

    /**
     * A take of a SUPERCLASS template (Wide) waits; a WideLeaf (chain [WideSub, Wide]) is written whose hash
     * at the position of Wide (1) is not the true one. The write is accepted (the classes are unseen) and
     * the take must not be handed it.
     *
     * <p>Runtime tier: moderate (one server; about 2 s).
     */
    @Test(timeout = 60000L)
    public void f4_pendingSuperclassTakeIsNotHandedASubclassWithAnotherVersionOfTheSuperclass() throws Exception {
        Meeting m = waitingCallMeetsWrite(WaitingCall.TAKE, wire(new EntryRep(new Wide())),
                withHashFlippedAt(new WideLeaf("a", "b", "c", "d"), 1));
        String observed = m.observed(WaitingCall.TAKE);
        assertEquals(observed, "ACCEPTED", m.write);
        assertTrue(observed, m.finished);
        assertNotHandedAndMet(m, observed);
    }

    /**
     * The same superclass take is handed a WideLeaf whose hash at Wide's position is the true one.
     *
     * <p>Runtime tier: fast (one server).
     */
    @Test(timeout = 60000L)
    public void f4_pendingSuperclassTakeIsHandedASubclassWhoseSuperclassHashMatches() throws Exception {
        Meeting honest = positiveCallMeetsWrite(WaitingCall.TAKE, wire(new EntryRep(new Wide())),
                wire(new EntryRep(new WideLeaf("a", "b", "c", "d"))));
        String observed = honest.observed(WaitingCall.TAKE);
        assertEquals(observed, "ACCEPTED", honest.write);
        assertNotNull(observed, honest.handed);
        assertEquals(observed, WideLeaf.class.getName(), honest.handed.classFor());
        assertEntryAfterCall(observed, WaitingCall.TAKE, honest.entryLeft);
    }

    /**
     * Hash differs only at ANOTHER position (WideSub's, 0): the template names Wide, so only Wide's hash
     * counts and the take is handed it. Fails a check that compares the wrong position. Tier: fast.
     */
    @Test(timeout = 60000L)
    public void f4_pendingSuperclassTakeIsHandedASubclassWhoseOtherSuperclassHashDiffers() throws Exception {
        Meeting m = positiveCallMeetsWrite(WaitingCall.TAKE, wire(new EntryRep(new Wide())),
                withHashFlippedAt(new WideLeaf("a", "b", "c", "d"), 0));
        String observed = m.observed(WaitingCall.TAKE);
        assertEquals(observed, "ACCEPTED", m.write);
        assertNotNull(observed, m.handed);
        assertEquals(observed, WideLeaf.class.getName(), m.handed.classFor());
        assertEntryAfterCall(observed, WaitingCall.TAKE, m.entryLeft);
    }

    /**
     * A match-any template (null) still matches everything: a waiting take(null) is handed an entry
     * whatever version of its class it carries.
     *
     * <p>Runtime tier: fast.
     */
    @Test(timeout = 60000L)
    public void f4_pendingMatchAnyTakeIsHandedEveryVersion() throws Exception {
        Meeting m = positiveCallMeetsWrite(WaitingCall.TAKE, null, withLeafHashFlipped(new Comment("v2")));
        String observed = m.observed(WaitingCall.TAKE);
        assertEquals(observed, "ACCEPTED", m.write);
        assertTrue(observed, m.finished);
        assertNotNull(observed, m.handed);
        assertEquals(observed, Comment.class.getName(), m.handed.classFor());
        assertEntryAfterCall(observed, WaitingCall.TAKE, m.entryLeft);
    }

    /** The number of entries a contents call returned in its first batch (MatchSetData.reps, by reflection; the array is padded with nulls). */
    private static int firstBatchSize(Object matchSet) throws Exception {
        Field f = matchSet.getClass().getDeclaredField("reps");
        f.setAccessible(true);
        int size = 0;
        for (EntryRep rep : (EntryRep[]) f.get(matchSet)) {
            if (rep != null) size++;
        }
        return size;
    }

    /**
     * No regression: with an honest entry stored, a read, a contents query and a take with the honest
     * template find it, and so does a read with a null (match-any) template.
     *
     * <p>Runtime tier: fast (one server).
     */
    @Test(timeout = 60000L)
    public void f4_honestReadContentsAndTakeStillMatch() throws Exception {
        exporter = new ProxyExporter();
        String config = writeConfig(new File(tmp.getRoot(), "space").getAbsolutePath().replace('\\', '/'));
        PersistentOutriggerImpl server = boot(config);
        try {
            server.write(wire(new EntryRep(new Comment("c"))), null, Lease.FOREVER);
            Object read = server.read(wire(new EntryRep(new Comment())), null, 0, null);
            Object readAny = server.read(null, null, 0, null);
            Object contents = server.contents(new EntryRep[] { wire(new EntryRep(new Comment())) }, null, 60000L, 10L);
            int found = firstBatchSize(contents);
            Object taken = server.take(wire(new EntryRep(new Comment())), null, 0, null);
            String observed = text("F4 OBSERVED: read=", read, "; read(null)=", readAny, "; contents batch=", found,
                    "; take=", taken);
            System.out.println(observed);

            assertTrue(observed, read instanceof EntryRep);
            assertTrue(observed, readAny instanceof EntryRep);
            assertEquals(observed, 1, found);
            assertTrue(observed, taken instanceof EntryRep);
        } finally {
            destroyQuietly(server);
        }
    }

    /**
     * Waits until the listener has received {@code exactly} events, waits {@link #DUPLICATE_WINDOW_MS} for more,
     * and returns whether it holds exactly that many. False if fewer arrive within the limit. An at-least count
     * passed a server that told one registration twice (review7-opus R7-5).
     */
    private static boolean awaitEvents(String id, int exactly, long limitMs) throws InterruptedException {
        long end = System.currentTimeMillis() + limitMs;
        while (StoredListener.eventsFor(id) < exactly && System.currentTimeMillis() < end) Thread.sleep(50L);
        if (StoredListener.eventsFor(id) < exactly) return false;
        Thread.sleep(DUPLICATE_WINDOW_MS);
        return StoredListener.eventsFor(id) == exactly;
    }

    /** Fails at once, with the count shown, unless the listener holds exactly {@code exactly} events (see {@link #awaitEvents}). */
    private static void assertToldExactly(String step, String id, int exactly) throws InterruptedException {
        boolean met = awaitEvents(id, exactly, EVENT_LIMIT_MS);
        assertTrue(text("R7 OBSERVED at ", step, ": ", id, " holds ", StoredListener.eventsFor(id), " events, expected exactly ", exactly), met);
    }

    /**
     * Notify and availability registrations made BEFORE the first write of a class: one with the honest
     * template and one with another version's template, both accepted (the class is unseen). The honest
     * write must reach the honest registrations and a match-any one, and must not reach the other
     * version's. The honest ones are the control: if they never fire the test proves nothing and fails.
     *
     * <p>Runtime tier: moderate (one server; about 3 s).
     */
    @Test(timeout = 60000L)
    public void f4_notifyAndAvailabilityAreToldOnlyOfTheirOwnVersion() throws Exception {
        exporter = new ProxyExporter();
        String config = writeConfig(new File(tmp.getRoot(), "space").getAbsolutePath().replace('\\', '/'));
        PersistentOutriggerImpl server = boot(config);
        try {
            long lease = 3600000L;
            EntryRep honest = wire(new EntryRep(new Comment()));
            EntryRep other = withLeafHashFlipped(new Comment());
            server.notify(honest, null, new StoredListener("f4n-honest"), lease, null);
            server.notify(other, null, new StoredListener("f4n-other"), lease, null);
            server.notify(null, null, new StoredListener("f4n-any"), lease, null);
            server.registerForAvailabilityEvent(new EntryRep[] { honest }, null, true,
                    new StoredListener("f4a-honest"), lease, null);
            server.registerForAvailabilityEvent(new EntryRep[] { other }, null, true,
                    new StoredListener("f4a-other"), lease, null);
            String write = attempt(server, wire(new EntryRep(new Comment("c"))));
            boolean honestNotified = awaitEvents("f4n-honest", 1, 10000L);
            boolean anyNotified = awaitEvents("f4n-any", 1, 10000L);
            boolean honestAvailable = awaitEvents("f4a-honest", 1, 10000L);
            Thread.sleep(1500L);
            String observed = text("F4 OBSERVED: write=", write, "; notify honest=", StoredListener.eventsFor("f4n-honest"),
                    ", match-any=", StoredListener.eventsFor("f4n-any"), ", other version=",
                    StoredListener.eventsFor("f4n-other"), "; availability honest=",
                    StoredListener.eventsFor("f4a-honest"), ", other version=", StoredListener.eventsFor("f4a-other"));
            System.out.println(observed);

            assertEquals(observed, "ACCEPTED", write);
            assertTrue(observed, honestNotified);
            assertTrue(observed, anyNotified);
            assertTrue(observed, honestAvailable);
            assertEquals(observed, 0, StoredListener.eventsFor("f4n-other"));
            assertEquals(observed, 0, StoredListener.eventsFor("f4a-other"));
        } finally {
            destroyQuietly(server);
        }
    }

    /**
     * A notify registration recovered after a restart does not fire for another version. The registrations
     * (honest and another version's) are made before the first write, the space restarts, and the honest
     * write on the restarted space reaches the honest registration only. Both are recovered
     * (registrations after restart is 2), so the silence of the other one is the check at work.
     *
     * <p>Runtime tier: moderate (starts two servers; about 4 s).
     */
    @Test(timeout = 60000L)
    public void f4_notifyRecoveredAfterRestartIsNotToldOfAnotherVersion() throws Exception {
        exporter = new ProxyExporter();
        String config = writeConfig(new File(tmp.getRoot(), "space").getAbsolutePath().replace('\\', '/'));
        List<PersistentOutriggerImpl> started = new ArrayList<PersistentOutriggerImpl>();
        try {
            PersistentOutriggerImpl first = boot(config);
            started.add(first);
            long lease = 3600000L;
            first.notify(wire(new EntryRep(new Comment())), null, new StoredListener("f4r-honest"), lease, null);
            first.notify(withLeafHashFlipped(new Comment()), null, new StoredListener("f4r-other"), lease, null);
            lastStore.close();
            PersistentOutriggerImpl second = boot(config);
            started.add(second);
            int recovered = registrationsOf(second);
            String write = attempt(second, wire(new EntryRep(new Comment("c"))));
            boolean honestNotified = awaitEvents("f4r-honest", 1, 10000L);
            Thread.sleep(1500L);
            String observed = text("F4 OBSERVED: registrations after restart=", recovered, "; write=", write,
                    "; honest=", StoredListener.eventsFor("f4r-honest"), ", other version=",
                    StoredListener.eventsFor("f4r-other"));
            System.out.println(observed);

            assertEquals(observed, 2, recovered);
            assertEquals(observed, "ACCEPTED", write);
            assertTrue(observed, honestNotified);
            assertEquals(observed, 0, StoredListener.eventsFor("f4r-other"));
        } finally {
            for (int i = started.size() - 1; i >= 0; i--) destroyQuietly(started.get(i));
        }
    }

    // ---- CL-TURNSTILE-0007: the batch write returns one (duration, id high, id low) triple per entry ----

    /**
     * A batch of three entries with three different lease requests: the result holds three triples, in the
     * order of the entries, each with its own granted duration and its own entry's id. SpaceProxy2.write
     * (list form) reads the result three longs at a time (duration, high bits, low bits). At 435fdc3ad
     * the server filled the slots at i, i+1 and i+2 instead of 3i, 3i+1 and 3i+2, so each entry overwrote
     * the one before it (MEASURED by review3-opus: length 9, raw [60000, 120000, 180000, hi2, lo2, 0, 0,
     * 0, 0]).
     *
     * <p>Runtime tier: fast (one server).
     */
    @Test(timeout = 60000L)
    public void f5_batchWriteReturnsATripleForEachEntryWithItsOwnLease() throws Exception {
        exporter = new ProxyExporter();
        String config = writeConfig(new File(tmp.getRoot(), "space").getAbsolutePath().replace('\\', '/'));
        PersistentOutriggerImpl server = boot(config);
        try {
            EntryRep[] reps = { wire(new EntryRep(new Name("b0"))), wire(new EntryRep(new Name("b1"))),
                    wire(new EntryRep(new Name("b2"))) };
            long[] leases = { 60000L, 120000L, 180000L };
            long[] r = server.write(reps, null, leases);
            StringBuilder sb = new StringBuilder("F5 OBSERVED: length=");
            sb.append(r.length).append("; raw=").append(Arrays.toString(r));
            for (int i = 0; i < reps.length; i++) {
                sb.append("; entry ").append(i).append(" id high=").append(reps[i].id().getMostSignificantBits())
                  .append(" low=").append(reps[i].id().getLeastSignificantBits());
            }
            String observed = sb.toString();
            System.out.println(observed);

            assertEquals(observed, 9, r.length);
            for (int i = 0; i < reps.length; i++) {
                assertEquals(observed, leases[i], r[3 * i]);
                assertEquals(observed, reps[i].id().getMostSignificantBits(), r[3 * i + 1]);
                assertEquals(observed, reps[i].id().getLeastSignificantBits(), r[3 * i + 2]);
            }
        } finally {
            destroyQuietly(server);
        }
    }

    // ---- CL-TURNSTILE-0010: a template of a class with no fields is not the match-any template ----

    /** No fields and no superclass but Object: its legacy class hash is the hash of the match-any stand-in. */
    public static class Marker implements Entry {
        private static final long serialVersionUID = 1L;
        public Marker() {}
    }

    /**
     * A waiting take of a class with no fields is not handed another version of that class. The legacy hash
     * of such a class is the hash of the match-any stand-in (both 957977401221134810, MEASURED by
     * review4-fable and review4-opus at 1f8bfa4ac), so {@code isMatchAny} took the template for match-any
     * and skipped the version check: CL-TURNSTILE-0008 again, for a marker class. Without the class name in
     * {@code isMatchAny} the take removed the other version's entry.
     *
     * <p>Runtime tier: moderate (one server; about 2 s).
     */
    @Test(timeout = 60000L)
    public void r4_pendingTakeOfAFieldlessClassIsNotHandedAnotherVersionOfIt() throws Exception {
        otherVersionOfMarkerIsNotHanded(WaitingCall.TAKE);
    }

    /** As the take above, for a read. Tier: moderate (about 2 s). */
    @Test(timeout = 60000L)
    public void r4_pendingReadOfAFieldlessClassIsNotHandedAnotherVersionOfIt() throws Exception {
        otherVersionOfMarkerIsNotHanded(WaitingCall.READ);
    }

    /**
     * A stored entry of a class with no fields is found by a single read, readIfExists and take, with its
     * own template and with the match-any template. Such an entry has nothing for the per-field index to
     * hold, and an empty index aborted every indexed search, so each of these calls returned no entry
     * while contents found it (CL-TURNSTILE-0016). A waiting call met the later write through the
     * journal instead, which is why the waiting-call tests above passed.
     *
     * <p>Runtime tier: fast (one server).
     */
    @Test(timeout = 60000L)
    public void r9_storedFieldlessEntryIsFoundByASingleReadOrTake() throws Exception {
        exporter = new ProxyExporter();
        String config = writeConfig(new File(tmp.getRoot(), "space").getAbsolutePath().replace('\\', '/'));
        PersistentOutriggerImpl server = boot(config);
        try {
            server.write(wire(new EntryRep(new Marker())), null, Lease.FOREVER);
            Object matchAny = server.read(null, null, 0, null);
            Object own = server.read(wire(new EntryRep(new Marker())), null, 0, null);
            Object ifExists = server.readIfExists(wire(new EntryRep(new Marker())), null, 0, null);
            Object taken = server.take(wire(new EntryRep(new Marker())), null, 0, null);
            int left = firstBatchSize(server.contents(new EntryRep[] { null }, null, 60000L, 10L));
            String observed = text("R9 OBSERVED: read(null)=", matchAny, "; read(Marker)=", own,
                    "; readIfExists(Marker)=", ifExists, "; take(Marker)=", taken, "; left in the space=", left);
            System.out.println(observed);
            for (Object found : new Object[] { matchAny, own, ifExists, taken }) {
                assertTrue(observed, found instanceof EntryRep);
                assertEquals(observed, Marker.class.getName(), ((EntryRep) found).classFor());
            }
            assertEquals(observed, 0, left);
        } finally {
            destroyQuietly(server);
        }
    }

    private void otherVersionOfMarkerIsNotHanded(WaitingCall kind) throws Exception {
        Meeting m = waitingCallMeetsWrite(kind, wire(new EntryRep(new Marker())), withLeafHashFlipped(new Marker()));
        String observed = m.observed(kind);
        assertEquals(observed, "ACCEPTED", m.write);
        assertTrue(observed, m.finished);
        assertNotHandedAndMet(m, observed);
    }

    /**
     * The control: the same waiting take is handed an entry of its own version. A refusal that also refused
     * this one would pass the test above.
     *
     * <p>Runtime tier: fast (one server).
     */
    @Test(timeout = 60000L)
    public void r4_pendingTakeOfAFieldlessClassIsHandedItsOwnVersion() throws Exception {
        Meeting m = positiveCallMeetsWrite(WaitingCall.TAKE, wire(new EntryRep(new Marker())),
                wire(new EntryRep(new Marker())));
        String observed = m.observed(WaitingCall.TAKE);
        assertEquals(observed, "ACCEPTED", m.write);
        assertNotNull(observed, m.handed);
        assertEquals(observed, Marker.class.getName(), m.handed.classFor());
        assertEntryAfterCall(observed, WaitingCall.TAKE, m.entryLeft);
    }

    // ---- CL-TURNSTILE-0011: an entry keeps the superclass chain its own writer sent ----

    /** What a call did, as text: the entry it returned, or what it threw. */
    private static String outcome(Callable<Object> call) {
        try {
            Object r = call.call();
            if (r == null) return "null";
            if (r instanceof EntryRep) return text("EntryRep[", ((EntryRep) r).classFor(), "]");
            if (r instanceof EntryRep[]) return text("EntryRep[] of ", ((EntryRep[]) r).length);
            if (r instanceof String || r instanceof Number) return String.valueOf(r);
            return r.getClass().getName();
        } catch (Throwable t) {
            return text("THREW ", t.getClass().getName(), ": ", t.getMessage());
        }
    }

    private String freshConfig() throws IOException {
        exporter = new ProxyExporter();
        return writeConfig(new File(tmp.getRoot(), "space").getAbsolutePath().replace('\\', '/'));
    }

    /**
     * P3: the first entry of a class names no superclass; an honest entry of the same class written after it
     * must still be found by a template of its superclass (scan paths: read, contents, take of several).
     */
    @Test(timeout = 60000L)
    public void r4_firstEntryOfAClassDoesNotHideLaterEntriesFromSuperclassTemplates() throws Exception {
        final PersistentOutriggerImpl server = boot(freshConfig());
        try {
            String evilWrite = attempt(server, withChain(new WideSub("m", "m", "m"), new String[0], new long[0]));
            String honestWrite = attempt(server, wire(new EntryRep(new WideSub("a", "b", "c"))));
            final EntryRep superTmpl = wire(new EntryRep(new Wide("a", null)));
            String readSuper = outcome(() -> server.read(superTmpl, null, 0, null));
            final EntryRep ownTmpl = wire(new EntryRep(new WideSub("a", null, null)));
            String readOwn = outcome(() -> server.read(ownTmpl, null, 0, null));
            final EntryRep contentsTmpl = wire(new EntryRep(new Wide("a", null)));
            String contents = outcome(() -> Integer.valueOf(firstBatchSize(
                    server.contents(new EntryRep[] { contentsTmpl }, null, 60000L, 10L))));
            final EntryRep severalTmpl = wire(new EntryRep(new Wide("a", null)));
            String takeSeveral = outcome(() -> server.take(new EntryRep[] { severalTmpl }, null, 0L, 10, null));
            String observed = text("RV4 P3 OBSERVED: first write (WideSub, no superclass named)=", evilWrite,
                    "; honest WideSub write=", honestWrite, "; read(Wide a)=", readSuper, "; read(WideSub a)=", readOwn,
                    "; contents(Wide a) batch=", contents, "; take several(Wide a)=", takeSeveral);
            System.out.println(observed);
            assertEquals(observed, "ACCEPTED", evilWrite);
            assertEquals(observed, "ACCEPTED", honestWrite);
            assertEquals(observed, text("EntryRep[", WideSub.class.getName(), "]"), readSuper);
            assertEquals(observed, "1", contents);
            assertEquals(observed, "EntryRep[] of 1", takeSeveral);
        } finally {
            destroyQuietly(server);
        }
    }

    /** P3b: as P3, for a take of the superclass that is already waiting when the honest entry is written. */
    @Test(timeout = 60000L)
    public void r4_firstEntryOfAClassDoesNotHideLaterEntriesFromAWaitingSuperclassTake() throws Exception {
        final PersistentOutriggerImpl server = boot(freshConfig());
        try {
            String evilWrite = attempt(server, withChain(new WideSub("m", "m", "m"), new String[0], new long[0]));
            final EntryRep superTmpl = wire(new EntryRep(new Wide("a", null)));
            final Object[] result = new Object[1];
            Thread waiter = new Thread(new Runnable() {
                public void run() {
                    try {
                        result[0] = server.take(superTmpl, null, WAIT_POSITIVE_MS, null);
                    } catch (Throwable t) {
                        result[0] = t;
                    }
                }
            });
            waiter.setDaemon(true);
            waiter.start();
            Thread.sleep(WRITE_AFTER_MS);
            String honestWrite = attempt(server, wire(new EntryRep(new WideSub("a", "b", "c"))));
            waiter.join(WAIT_LIMIT_MS);
            String handed = result[0] instanceof EntryRep ? ((EntryRep) result[0]).classFor() : text(result[0]);
            String observed = text("RV4 P3b OBSERVED: first write (WideSub, no superclass named)=", evilWrite,
                    "; honest WideSub write=", honestWrite, "; waiting take(Wide a) handed=", handed);
            System.out.println(observed);
            assertEquals(observed, WideSub.class.getName(), handed);
        } finally {
            destroyQuietly(server);
        }
    }

    /**
     * P4: the first entry of a class names another, unrelated class (Comment) as its superclass; an honest
     * entry of the same class written after it must not be handed to a taker of Comment.
     */
    @Test(timeout = 60000L)
    public void r4_firstEntryOfAClassCannotSendLaterEntriesToAnotherClasssTakers() throws Exception {
        final PersistentOutriggerImpl server = boot(freshConfig());
        try {
            long commentHash = new EntryRep(new Comment()).getHash();
            String evilWrite = attempt(server, withChain(new WideSub("m", "m", "m"),
                    new String[] { Comment.class.getName() }, new long[] { commentHash }));
            String honestWrite = attempt(server, wire(new EntryRep(new WideSub("a", "b", "c"))));
            final EntryRep t1 = wire(new EntryRep(new Comment()));
            String take1 = outcome(() -> server.take(t1, null, 0, null));
            final EntryRep t2 = wire(new EntryRep(new Comment()));
            String take2 = outcome(() -> server.take(t2, null, 0, null));
            final EntryRep ownTmpl = wire(new EntryRep(new WideSub("a", null, null)));
            String still = outcome(() -> server.read(ownTmpl, null, 0, null));
            String observed = text("RV4 P4 OBSERVED: first write (WideSub naming Comment)=", evilWrite,
                    "; honest WideSub write=", honestWrite, "; take(Comment) 1=", take1, "; take(Comment) 2=", take2,
                    "; honest entry still readable as WideSub=", still);
            System.out.println(observed);
            assertEquals(observed, "ACCEPTED", honestWrite);
            assertEquals(observed, text("EntryRep[", WideSub.class.getName(), "]"), still);
        } finally {
            destroyQuietly(server);
        }
    }

    /**
     * The first stored entry of a class names only the first of the class's two superclasses (review5-fable F1). An honest entry of the class written later must still be found by a template of the
     * superclass the first one left out ({@code TypeTree.addTypes} used to stop at the first pair it knew).
     *
     * <p>Runtime tier: fast (one server).
     */
    @Test(timeout = 60000L)
    public void r5_firstEntryWithAShortChainDoesNotHideLaterEntriesFromSuperclassTemplates() throws Exception {
        final PersistentOutriggerImpl server = boot(freshConfig());
        try {
            EntryRep honest = new EntryRep(new WideLeaf("a", "b", "c", "d"));
            String[] names = honest.superclasses();
            long[] hashes = honest.getHashes();
            String first = attempt(server, withChain(new WideLeaf("x", "x", "x", "x"), new String[] { names[0] },
                    new long[] { hashes[0] }));
            String write = attempt(server, wire(new EntryRep(new WideLeaf("a", "b", "c", "d"))));
            final EntryRep top = wire(new EntryRep(new Wide("a", null)));
            Object viaTop = server.read(top, null, 0, null);
            final EntryRep own = wire(new EntryRep(new WideLeaf("a", null, null, null)));
            Object viaOwn = server.read(own, null, 0, null);
            String observed = text("R5 F2 SHORT ENTRY OBSERVED: WideLeaf chain=", Arrays.toString(names),
                    "; first WideLeaf entry naming only ", names[0], "=", first, "; honest WideLeaf write=", write,
                    "; read(WideLeaf a)=", viaOwn instanceof EntryRep ? "an entry" : "nothing",
                    "; read(Wide a)=", viaTop instanceof EntryRep ? "an entry" : "nothing");
            System.out.println(observed);
            assertEquals(observed, 2, names.length);
            assertEquals(observed, "ACCEPTED", first);
            assertEquals(observed, "ACCEPTED", write);
            assertTrue(observed, viaOwn instanceof EntryRep);
            assertTrue(observed, viaTop instanceof EntryRep);
        } finally {
            destroyQuietly(server);
        }
    }

    // ---- CL-TURNSTILE-0012 / RL-JGDMS-0377: names a client sends cannot break the type tree; a chain is capped ----

    /** P2: a stored entry that names one superclass twice (same hash) must not break other clients' queries. */
    @Test(timeout = 60000L)
    public void r4_entryNamingASuperclassTwiceDoesNotBreakOtherClientsQueries() throws Exception {
        final PersistentOutriggerImpl server = boot(freshConfig());
        try {
            String honestWrite = attempt(server, wire(new EntryRep(new Wide("a", "b"))));
            long wideHash = new EntryRep(new Wide()).getHash();
            String wide = Wide.class.getName();
            final EntryRep twice = withChain(new WideSub("m", "m", "m"), new String[] { wide, wide },
                    new long[] { wideHash, wideHash });
            String evilWrite = outcome(() -> attempt(server, twice));
            final EntryRep wideTmpl = wire(new EntryRep(new Wide("a", null)));
            String readWide = outcome(() -> server.read(wideTmpl, null, 0, null));
            String readAny = outcome(() -> server.read(null, null, 0, null));
            String observed = text("RV4 P2 OBSERVED: honest write=", honestWrite, "; write naming Wide twice=", evilWrite,
                    "; read(Wide a)=", readWide, "; read(null)=", readAny);
            System.out.println(observed);
            assertEquals(observed, text("EntryRep[", wide, "]"), readWide);
            assertTrue(observed, readAny.startsWith("EntryRep["));
        } finally {
            destroyQuietly(server);
        }
    }

    /**
     * P2b: a registered template (a client that may only register for events) naming its own class as its
     * superclass must not break other clients' queries, before or after a restart.
     */
    @Test(timeout = 60000L)
    public void r4_registeredTemplateNamingItselfAsSuperclassDoesNotBreakOtherClientsQueries() throws Exception {
        String config = freshConfig();
        List<PersistentOutriggerImpl> started = new ArrayList<PersistentOutriggerImpl>();
        try {
            final PersistentOutriggerImpl first = boot(config);
            started.add(first);
            String honestWrite = attempt(first, wire(new EntryRep(new Wide("a", "b"))));
            EntryRep loop = new EntryRep(new Comment());
            set(loop, "className", "rv4.Loop");
            set(loop, "superclasses", new String[] { "rv4.Loop" });
            set(loop, "hashes", new long[] { loop.getHash() });
            final EntryRep tmpl = wire(loop);
            String register = outcome(() -> first.notify(tmpl, null, new StoredListener("rv4-p2b"), 3600000L, null));
            String readAny = outcome(() -> first.read(null, null, 0, null));
            final EntryRep wideTmpl = wire(new EntryRep(new Wide("a", null)));
            String readWide = outcome(() -> first.read(wideTmpl, null, 0, null));
            lastStore.close();
            String readAnyAfter;
            try {
                final PersistentOutriggerImpl second = boot(config);
                started.add(second);
                readAnyAfter = outcome(() -> second.read(null, null, 0, null));
            } catch (Throwable t) {
                readAnyAfter = text("RESTART FAILED ", t);
            }
            String observed = text("RV4 P2b OBSERVED: honest write=", honestWrite, "; notify with looping template=", register,
                    "; read(null)=", readAny, "; read(Wide a)=", readWide, "; read(null) after restart=", readAnyAfter);
            System.out.println(observed);
            assertTrue(observed, readAny.startsWith("EntryRep["));
            assertTrue(observed, readAnyAfter.startsWith("EntryRep["));
        } finally {
            for (int i = started.size() - 1; i >= 0; i--) destroyQuietly(started.get(i));
        }
    }

    /** {@code n} distinct class names with a made-up hash each, for a superclass chain. */
    private static String[] deepNames(int n) {
        String[] names = new String[n];
        for (int i = 0; i < n; i++) names[i] = text("rv4.Deep", i);
        return names;
    }

    private static long[] deepHashes(int n) {
        long[] hashes = new long[n];
        Arrays.fill(hashes, 1L);
        return hashes;
    }

    /**
     * RL-JGDMS-0377: a rep whose superclass chain names 256 classes is accepted, one that names 257 is refused
     * at unmarshal (the EntryRep(GetArg) constructor every server entry point decodes with), with a message
     * that cites the ruling, and nothing of it reaches the server. After the refusal the space still answers.
     * A 256-name template is accepted too (a read of it finds no match and does not fail).
     *
     * <p>Runtime tier: fast (one server).
     */
    @Test(timeout = 60000L)
    public void r4_chainOf256NamesIsAcceptedAndOf257IsRefused() throws Exception {
        final PersistentOutriggerImpl server = boot(freshConfig());
        try {
            int cap = 256; // the number RL-JGDMS-0377 rules; deliberately not EntryRep.MAX_SUPERCLASSES
            String atCap = attempt(server, withChain(new Wide("m", "m"), deepNames(cap), deepHashes(cap)));
            final EntryRep tmplAtCap = withChain(new Wide("zzz", null), deepNames(cap), deepHashes(cap));
            String readAtCap = outcome(() -> server.read(tmplAtCap, null, 0, null));
            String refusal;
            try {
                withChain(new Wide("m", "m"), deepNames(cap + 1), deepHashes(cap + 1));
                refusal = "NOT REFUSED";
            } catch (Exception e) {
                InvalidObjectException io = invalidObject(e);
                refusal = io == null ? text("OTHER ", e) : text("REFUSED ", io.getMessage());
            }
            String refusedTemplate;
            try {
                withChain(new Wide("zzz", null), deepNames(cap + 1), deepHashes(cap + 1));
                refusedTemplate = "NOT REFUSED";
            } catch (Exception e) {
                refusedTemplate = invalidObject(e) == null ? text("OTHER ", e) : "REFUSED";
            }
            String readAny = outcome(() -> server.read(null, null, 0, null));
            String observed = text("R4 CAP OBSERVED: 256-name entry write=", atCap, "; read of a 256-name template=",
                    readAtCap, "; 257-name entry=", refusal, "; 257-name template=", refusedTemplate, "; read(null)=", readAny);
            System.out.println(observed);
            assertEquals(observed, "ACCEPTED", atCap);
            assertTrue(observed, readAtCap.endsWith("OutriggerQueryCookie")); // no match, no failure
            assertTrue(observed, refusal.startsWith("REFUSED ") && refusal.contains("RL-JGDMS-0377"));
            assertEquals(observed, "REFUSED", refusedTemplate);
            assertTrue(observed, readAny.startsWith("EntryRep["));
        } finally {
            destroyQuietly(server);
        }
    }

    /**
     * A chain longer than the cap that is already in the log (written before the cap, or by a path that does not
     * unmarshal) is neither refused nor dropped at recovery, and it breaks no query before or after the restart.
     * Recovery restores the rep as the log holds it; refusing it would stop the space restarting (question 2 in
     * the round 5 RESULT). The chain has 20000 distinct names; the rep is handed to the server directly, as the
     * unmarshal check is what refuses it from a client.
     *
     * <p>Runtime tier: moderate (starts two servers).
     */
    @Test(timeout = 180000L)
    public void r4_chainLongerThanTheCapAlreadyInTheLogBreaksNoQueryAndSurvivesARestart() throws Exception {
        String config = freshConfig();
        List<PersistentOutriggerImpl> started = new ArrayList<PersistentOutriggerImpl>();
        try {
            final PersistentOutriggerImpl first = boot(config);
            started.add(first);
            int depth = 20000;
            EntryRep deep = new EntryRep(new Wide("m", "m"));
            set(deep, "superclasses", deepNames(depth));
            set(deep, "hashes", deepHashes(depth));
            String honestWrite = attempt(first, wire(new EntryRep(new Comment("honest"))));
            String deepWrite = outcome(() -> first.write(deep, null, Lease.FOREVER) == null ? "null" : "ACCEPTED");
            String readAny = outcome(() -> first.read(null, null, 0, null));
            final EntryRep wideTmpl = wire(new EntryRep(new Wide("m", null)));
            String readWide = outcome(() -> first.read(wideTmpl, null, 0, null));
            lastStore.close();
            String afterRestart;
            try {
                final PersistentOutriggerImpl second = boot(config);
                started.add(second);
                afterRestart = text("read(null)=", outcome(() -> second.read(null, null, 0, null)), "; read(Wide m)=",
                        outcome(() -> second.read(wideTmpl, null, 0, null)));
            } catch (Throwable t) {
                afterRestart = text("RESTART FAILED ", t);
            }
            String observed = text("R4 LONG OBSERVED: honest write=", honestWrite, "; chain of ", depth, " names written=",
                    deepWrite, "; read(null)=", readAny, "; read(Wide m)=", readWide, "; after restart: ", afterRestart);
            System.out.println(observed);
            assertEquals(observed, "ACCEPTED", honestWrite);
            assertTrue(observed, readAny.startsWith("EntryRep["));
            assertTrue(observed, readWide.startsWith("EntryRep["));
            assertTrue(observed, afterRestart.startsWith("read(null)=EntryRep["));
            assertTrue(observed, afterRestart.contains("read(Wide m)=EntryRep["));
        } finally {
            for (int i = started.size() - 1; i >= 0; i--) destroyQuietly(started.get(i));
        }
    }

    // ---- CL-TURNSTILE-0009: a notify(null) registration survives a restart ----

    /** P5: a match-any (null template) notify registration is recovered after a restart and still fires. */
    @Test(timeout = 60000L)
    public void r4_matchAnyNotifyRecoveredAfterRestartStillFires() throws Exception {
        String config = freshConfig();
        List<PersistentOutriggerImpl> started = new ArrayList<PersistentOutriggerImpl>();
        try {
            PersistentOutriggerImpl first = boot(config);
            started.add(first);
            first.notify(null, null, new StoredListener("rv4-p5-any"), 3600000L, null);
            lastStore.close();
            String restart;
            int recovered = -1;
            String write = "not attempted";
            boolean notified = false;
            try {
                PersistentOutriggerImpl second = boot(config);
                started.add(second);
                recovered = registrationsOf(second);
                write = attempt(second, wire(new EntryRep(new Comment("c"))));
                notified = awaitEvents("rv4-p5-any", 1, 10000L);
                restart = "RESTARTED";
            } catch (Throwable t) {
                restart = text("RESTART FAILED ", t);
            }
            String observed = text("RV4 P5 OBSERVED: ", restart, "; registrations after restart=", recovered,
                    "; write=", write, "; match-any notified=", notified);
            System.out.println(observed);
            assertEquals(observed, "RESTARTED", restart);
            assertEquals(observed, 1, recovered);
            assertTrue(observed, notified);
        } finally {
            for (int i = started.size() - 1; i >= 0; i--) destroyQuietly(started.get(i));
        }
    }

    // ---- review4 test gaps: the journal catch-up match sites, the batch lease through the proxy, a class outside the chain ----

    /**
     * Stands in for the server's {@code templates}. Armed with {@link #arm}, it acts on the first registration after
     * that, the one a waiting call makes after its scan: it runs an action before the registration reaches the real
     * object, and counts a latch down after it. A write made by the action is past the call's scan. The action
     * waits until the journal has processed its writes (an event at a match-any registration made before the call,
     * review7-opus R7-1), so they are in the journal window and only the catch-up loop after the registration can
     * hand them over. A fixed 600 ms sleep gave that only while the journal was less than 600 ms behind (review7-opus
     * JM4, MEASURED: a journal 2 s behind let a catch-up that handed nothing pass every test). The earlier hook, on
     * the type tree, ran before the scan, where an honest entry is found by the scan and the catch-up never decides
     * (review6-opus R6-1). The latch tells a test that the call's watcher is registered, so a write made then meets
     * the watcher.
     *
     * <p>The journal keeps its own reference to the real object, so the hook only sees registrations.
     */
    static final class HookedTransitionWatchers extends TransitionWatchers {
        /** What to do around the next registration. */
        private static final class Arming {
            final Runnable before;
            final CountDownLatch after;
            /** The watcher this registration added; set before {@code after} is counted down. */
            volatile TransitionWatcher watcher;

            Arming(Runnable before, CountDownLatch after) {
                this.before = before;
                this.after = after;
            }
        }

        private final TransitionWatchers real;
        private volatile Arming armed;
        /** The arming of the latest {@link #arm}; {@link #armed} is cleared by the registration it was for. */
        private volatile Arming latest;

        HookedTransitionWatchers(OutriggerServerImpl server, TransitionWatchers real) {
            super(server);
            this.real = real;
        }

        /** Runs {@code before} (if not null) before, and counts {@code after} (if not null) down after, the next registration. */
        void arm(Runnable before, CountDownLatch after) {
            Arming arming = new Arming(before, after);
            latest = arming;
            armed = arming;
        }

        /**
         * Whether the watcher of the registration that {@link #arm} was for has been resolved with an entry (a
         * take of several templates: with entries). False while it is unresolved or resolved with none. A fault
         * that hands the entry to a call is visible here before the call thread returns it, so an interrupt that
         * ends the call cannot hide it (review8-opus R8-1).
         */
        boolean resolvedWithAnEntry() {
            TransitionWatcher watcher = latest.watcher;
            if (watcher instanceof SingletonQueryWatcher) {
                SingletonQueryWatcher single = (SingletonQueryWatcher) watcher;
                return single.isResolved() && single.resolvedWithEntry() != null;
            }
            if (watcher instanceof TakeMultipleWatcher) {
                TakeMultipleWatcher several = (TakeMultipleWatcher) watcher;
                return several.isResolved() && several.resolvedWithEntries() != null;
            }
            throw new IllegalStateException(text("the registered watcher is not a query watcher: ", watcher));
        }

        @Override
        void add(TransitionWatcher watcher, EntryRep template) {
            Arming arming = armed;
            armed = null;
            if (arming != null && arming.before != null) arming.before.run();
            real.add(watcher, template);
            if (arming != null) arming.watcher = watcher;
            if (arming != null && arming.after != null) arming.after.countDown();
        }

        @Override
        java.util.SortedSet<TransitionWatcher> allMatches(EntryTransition transition, long ordinal) {
            return real.allMatches(transition, ordinal);
        }

        @Override
        void reap() { real.reap(); }
    }

    private static HookedTransitionWatchers hookTemplates(PersistentOutriggerImpl server) throws Exception {
        Field f = OutriggerServerImpl.class.getDeclaredField("templates");
        f.setAccessible(true);
        OutriggerServerImpl impl = (OutriggerServerImpl) implOf(server);
        HookedTransitionWatchers hooked = new HookedTransitionWatchers(impl, (TransitionWatchers) f.get(impl));
        f.set(impl, hooked);
        return hooked;
    }

    /** What a call was handed when the writes it met were made in its journal window. */
    private static final class CatchUp {
        String write = "hook did not run";
        /** Whether the journal had processed the writes before the call registered its watcher. */
        boolean processedBeforeRegistration;
        /** How many events the match-any registration held when the barrier ended (the barrier wants exactly one per write). */
        int eventsBeforeRegistration;
        EntryRep handed;
        String raw;
        /** Whether the space still held an entry that the call's template matches once the call had returned. */
        boolean entryLeft;

        String observed(WaitingCall kind) {
            return text("R4 CATCH-UP OBSERVED: ", kind, " hook write=", write, "; journal had processed it=",
                    processedBeforeRegistration, " (events at the match-any registration=", eventsBeforeRegistration,
                    "); handed=",
                    handed == null ? "nothing" : text(handed.classFor(), " hash=", handed.getHash()), "; raw=", raw,
                    "; entry left in the space=", entryLeft);
        }
    }

    /**
     * Runs {@code kind} on {@code template}; {@code written} are written, in order, after the call's scan and
     * before its watcher is registered, and the journal has processed them by then: the action waits for one event
     * per write at a match-any registration made before the call. Only the catch-up loop can hand them over.
     * {@code readBack} reads the space for the template afterwards: only where the template is the space's own
     * version (a template of another version is refused as "Class mismatch").
     */
    private CatchUp callWithWritesInItsJournalWindow(WaitingCall kind, EntryRep template, long waitMs, boolean readBack,
            final EntryRep... written) throws Exception {
        final PersistentOutriggerImpl server = boot(freshConfig());
        try {
            final CatchUp result = new CatchUp();
            final String processed = text("catch-up-", System.nanoTime());
            server.notify(null, null, new StoredListener(processed), 3600000L, null);
            hookTemplates(server).arm(new Runnable() {
                public void run() {
                    try {
                        String outcome = "ACCEPTED";
                        for (EntryRep rep : written) {
                            String one = attempt(server, rep);
                            if ("ACCEPTED".equals(outcome)) outcome = one;
                        }
                        result.write = outcome;
                        result.processedBeforeRegistration = awaitEvents(processed, written.length, EVENT_LIMIT_MS);
                        result.eventsBeforeRegistration = StoredListener.eventsFor(processed);
                    } catch (Exception e) {
                        result.write = text("FAILED ", e);
                    }
                }
            }, null);
            Object returned = kind.call(server, template, waitMs);
            result.handed = kind.handedEntry(returned);
            result.raw = returned == null ? "null" : returned.getClass().getName();
            if (readBack) result.entryLeft = server.read(template, null, 0L, null) instanceof EntryRep;
            System.out.println(result.observed(kind));
            return result;
        } finally {
            destroyQuietly(server);
        }
    }

    /**
     * A write of ANOTHER VERSION of the template's class lands in the journal after the call's scan and is
     * processed before the call registers its watcher. The scan does not match it, so only the catch-up loop reads
     * it, and that loop must apply {@code matches}: the call must not be handed it. Mutants M10 and M11 of
     * review4-opus (the loop without {@code tmpl.matches(rep)}) survived every suite before this test: the first
     * scan and the watcher were the only match sites any test reached.
     */
    private void otherVersionInTheJournalWindowIsNotCaughtUp(final WaitingCall kind) throws Exception {
        CatchUp c = callWithWritesInItsJournalWindow(kind, wire(new EntryRep(new Comment())), WAIT_MS, false,
                withLeafHashFlipped(new Comment("v2")));
        String observed = c.observed(kind);
        assertEquals(observed, "ACCEPTED", c.write);
        assertTrue(text("the match-any registration held ", c.eventsBeforeRegistration, " events, expected exactly 1, before the call registered, so the journal had not processed the write once and the watcher could decide: ", observed),
                c.processedBeforeRegistration);
        assertNull(observed, c.handed);
    }

    /**
     * The twin of the above for an entry the template matches: the catch-up loop must hand it over, and it must
     * read past a transition that does not match. The window holds two writes, Comment "not-it" and then Comment
     * "want", for a template Comment "want". A loop that handed nothing (review6-opus mutants M4, M5) left every call
     * that met a write in this window waiting out its timeout while the entry sat in the space; a loop that read
     * only the first transition (review7-opus M11, MEASURED: it passed all 355 tests) never reached "want"; a loop
     * without {@code matches} hands "not-it". The call waits {@link #WAIT_POSITIVE_MS} and returns when the entry
     * is handed; a take must have removed it by then, a read must have left it.
     *
     * <p>Both writes are of one version of Comment, not "another version then the template's own": the space
     * records the class hash with the first write and refuses the other version as "Class mismatch".
     */
    private void ownVersionInTheJournalWindowIsCaughtUp(final WaitingCall kind) throws Exception {
        EntryRep want = wire(new EntryRep(new Comment("want")));
        CatchUp c = callWithWritesInItsJournalWindow(kind, wire(new EntryRep(new Comment("want"))), WAIT_POSITIVE_MS, true,
                wire(new EntryRep(new Comment("not-it"))), want);
        String observed = c.observed(kind);
        assertEquals(observed, "ACCEPTED", c.write);
        assertTrue(text("the match-any registration held ", c.eventsBeforeRegistration, " events, expected exactly 2, before the call registered, so the journal had not processed the writes once each and the watcher could decide: ", observed),
                c.processedBeforeRegistration);
        assertNotNull(observed, c.handed);
        assertEquals(observed, Comment.class.getName(), c.handed.classFor());
        assertEquals(observed, want.getHash(), c.handed.getHash());
        assertEquals(observed, "want", ((Comment) c.handed.entry()).comment);
        assertEntryAfterCall(observed, kind, c.entryLeft);
    }

    /** The single-template catch-up in {@code getMatch} (take, read). Tier: moderate (one server; about 3 s). */
    @Test(timeout = 60000L)
    public void r4_journalCatchUpOfASingleTemplateAppliesMatches() throws Exception {
        otherVersionInTheJournalWindowIsNotCaughtUp(WaitingCall.TAKE);
    }

    /** The catch-up in take of several templates ({@code doTakeMultiple}). Tier: moderate (one server; about 3 s). */
    @Test(timeout = 60000L)
    public void r4_journalCatchUpOfTakeMultipleAppliesMatches() throws Exception {
        otherVersionInTheJournalWindowIsNotCaughtUp(WaitingCall.TAKE_MULTIPLE);
    }

    /** The same catch-up loop of {@code getMatch}, reached by a read (review5-fable: a loop that applied {@code matches} for takes only passed the take test). Tier: moderate (one server; about 3 s). */
    @Test(timeout = 60000L)
    public void r5_journalCatchUpOfAReadAppliesMatches() throws Exception {
        otherVersionInTheJournalWindowIsNotCaughtUp(WaitingCall.READ);
    }

    /** The catch-up of take of several templates, for a template that is not the first (review5-fable: a loop that applied {@code matches} to the first template only passed the one-template test). Tier: moderate (one server; about 3 s). */
    @Test(timeout = 60000L)
    public void r5_journalCatchUpOfTakeMultipleAppliesMatchesToEveryTemplate() throws Exception {
        otherVersionInTheJournalWindowIsNotCaughtUp(WaitingCall.TAKE_MULTIPLE_SECOND);
    }

    /**
     * The catch-up of take of several templates, for the template that IS the first of two (review6-opus M6: a loop
     * that applied {@code matches} to the last template only passed every test, because the one-template take and
     * the second-of-two take both test the last template). Tier: moderate (one server; about 3 s).
     */
    @Test(timeout = 60000L)
    public void r7_journalCatchUpOfTakeMultipleAppliesMatchesToTheFirstTemplate() throws Exception {
        otherVersionInTheJournalWindowIsNotCaughtUp(WaitingCall.TAKE_MULTIPLE_FIRST);
    }

    /** The catch-up of {@code getMatch} hands a waiting take an entry of its own version (review6-opus R6-1). Tier: fast (one server; about 1 s). */
    @Test(timeout = 60000L)
    public void r7_journalCatchUpHandsAWaitingTakeItsEntry() throws Exception {
        ownVersionInTheJournalWindowIsCaughtUp(WaitingCall.TAKE);
    }

    /** As the take above, for a read (the same loop, reached with {@code takeIt} false). Tier: fast (about 1 s). */
    @Test(timeout = 60000L)
    public void r7_journalCatchUpHandsAWaitingReadItsEntry() throws Exception {
        ownVersionInTheJournalWindowIsCaughtUp(WaitingCall.READ);
    }

    /** The catch-up of {@code doTakeMultiple} hands a take of one template its entry. Tier: fast (about 1 s). */
    @Test(timeout = 60000L)
    public void r7_journalCatchUpHandsATakeOfSeveralTemplatesItsEntry() throws Exception {
        ownVersionInTheJournalWindowIsCaughtUp(WaitingCall.TAKE_MULTIPLE);
    }

    /** As above where the template that matches is the first of two. Tier: fast (about 1 s). */
    @Test(timeout = 60000L)
    public void r7_journalCatchUpHandsATakeOfSeveralTemplatesItsEntryWhenTheMatchIsFirst() throws Exception {
        ownVersionInTheJournalWindowIsCaughtUp(WaitingCall.TAKE_MULTIPLE_FIRST);
    }

    /** As above where the template that matches is the second of two. Tier: fast (about 1 s). */
    @Test(timeout = 60000L)
    public void r7_journalCatchUpHandsATakeOfSeveralTemplatesItsEntryWhenTheMatchIsSecond() throws Exception {
        ownVersionInTheJournalWindowIsCaughtUp(WaitingCall.TAKE_MULTIPLE_SECOND);
    }

    /**
     * Writes three entries through {@link SpaceProxy2#write(List, net.jini.core.transaction.Transaction, List)} with a
     * request the server does NOT grant as asked (Lease.ANY, which the entry lease policy grants as one day) and two
     * it grants as asked. The leases the proxy builds must expire at the GRANTED time (review4-opus R4-4: a server
     * that returned the requested duration passed the earlier test, which asked for what the policy grants as asked),
     * must carry one id each, and renewing the third must reach the third entry's lease.
     *
     * <p>Runtime tier: fast (one server).
     */
    @Test(timeout = 60000L)
    public void r4_batchWriteThroughSpaceProxy2BuildsLeasesWithTheGrantedDurationsAndOwnIds() throws Exception {
        final PersistentOutriggerImpl server = boot(freshConfig());
        try {
            SpaceProxy2 proxy = new SpaceProxy2(server, net.jini.id.UuidFactory.generate(), 10000L,
                    MarshallingFormat.ATOMIC_DER) { };
            long day = 24L * 60L * 60L * 1000L;
            List<Entry> entries = new ArrayList<Entry>(Arrays.<Entry>asList(new Name("p0"), new Name("p1"), new Name("p2")));
            List<Long> requested = new ArrayList<Long>(Arrays.asList(Long.valueOf(Lease.ANY), Long.valueOf(60000L),
                    Long.valueOf(120000L)));
            long before = System.currentTimeMillis();
            List<?> leases = proxy.write(entries, null, requested);
            long after = System.currentTimeMillis();
            long[] granted = { day, 60000L, 120000L };
            StringBuilder sb = new StringBuilder("R4 BATCH OBSERVED: leases=").append(leases.size());
            for (int i = 0; i < leases.size(); i++) {
                Lease l = (Lease) leases.get(i);
                sb.append("; lease ").append(i).append(" expires in ").append(l.getExpiration() - before).append(" ms, id ")
                  .append(((net.jini.id.ReferentUuid) l).getReferentUuid());
            }
            String observed = sb.toString();
            System.out.println(observed);
            assertEquals(observed, 3, leases.size());
            java.util.Set<Object> ids = new java.util.HashSet<Object>();
            for (int i = 0; i < 3; i++) {
                Lease l = (Lease) leases.get(i);
                assertTrue(observed, l.getExpiration() >= before + granted[i] && l.getExpiration() <= after + granted[i] + 1000L);
                ids.add(((net.jini.id.ReferentUuid) l).getReferentUuid());
            }
            assertEquals(observed, 3, ids.size());
            Lease third = (Lease) leases.get(2);
            long renewBefore = System.currentTimeMillis();
            third.renew(300000L);
            long renewAfter = System.currentTimeMillis();
            observed = text(observed, "; third renewed to expire in ", third.getExpiration() - renewBefore, " ms");
            System.out.println(observed);
            assertTrue(observed, third.getExpiration() >= renewBefore + 300000L && third.getExpiration() <= renewAfter + 300000L + 1000L);
            // Each lease must carry its OWN entry's id: cancelling the leases in order removes p0, then p1, then p2,
            // and after each cancel exactly those entries are gone. Pinning only the third id let a server that
            // swapped the ids of entries 0 and 1 pass (review6-opus R6-3, mutant M7).
            for (int i = 0; i < 3; i++) {
                ((Lease) leases.get(i)).cancel();
                observed = text(observed, "; after cancelling lease ", i, ": ");
                for (int j = 0; j < 3; j++) {
                    boolean stored = server.read(wire(new EntryRep(new Name(text("p", j)))), null, 0, null) instanceof EntryRep;
                    observed = text(observed, "p", j, "=", stored ? "stored " : "gone ");
                    assertEquals(observed, j > i, stored);
                }
            }
            System.out.println(observed);
        } finally {
            destroyQuietly(server);
        }
    }

    /**
     * A template whose class is not in a stored entry's chain matches nothing, at the server (the branch of
     * {@code isSameClassVersionAs} that review4-fable's M4 turned to "true" without any server test failing before
     * CL-TURNSTILE-0011). The first WideSub names no superclass, so Wide's type-tree bucket does not list it; an
     * honest WideSub then lists WideSub under Wide, so a read of Wide scans the holder that holds both. The first
     * entry's fields equal the template's, so only the chain refuses it. Then an honest WideSub that equals the
     * template is found, and the one found is the honest one (its chain holds Wide).
     *
     * <p>Runtime tier: fast (one server).
     */
    @Test(timeout = 60000L)
    public void r4_templateWhoseClassIsNotInAStoredEntrysChainMatchesNothingAtTheServer() throws Exception {
        final PersistentOutriggerImpl server = boot(freshConfig());
        try {
            String first = attempt(server, withChain(new WideSub("a", "b", "c"), new String[0], new long[0]));
            String second = attempt(server, wire(new EntryRep(new WideSub("zz", "b", "c"))));
            final EntryRep tmpl = wire(new EntryRep(new Wide("a", null)));
            Object before = server.read(tmpl, null, 0, null);
            String third = attempt(server, wire(new EntryRep(new WideSub("a", "b", "c"))));
            Object after = server.read(tmpl, null, 0, null);
            String observed = text("R4 NOT-IN-CHAIN OBSERVED: first (no chain)=", first, "; honest other=", second,
                    "; read(Wide a) before the honest match=", before instanceof EntryRep ? "an entry" : "nothing",
                    "; honest match=", third, "; read(Wide a) after=",
                    after instanceof EntryRep ? text("an entry with ", ((EntryRep) after).superclasses().length, " superclass(es)")
                                              : "nothing");
            System.out.println(observed);
            assertEquals(observed, "ACCEPTED", first);
            assertEquals(observed, "ACCEPTED", second);
            assertEquals(observed, "ACCEPTED", third);
            assertTrue(observed, !(before instanceof EntryRep));
            assertTrue(observed, after instanceof EntryRep);
            assertEquals(observed, 1, ((EntryRep) after).superclasses().length);
        } finally {
            destroyQuietly(server);
        }
    }

    // ---- review5-fable F1: a registered template leaves nothing in the type tree ----

    /** How many class names the server's type tree holds ({@code TypeTree.subclasses}). */
    private static int typeTreeKeysOf(PersistentOutriggerImpl server) throws Exception {
        Field types = OutriggerServerImpl.class.getDeclaredField("types");
        types.setAccessible(true);
        Field keys = TypeTree.class.getDeclaredField("subclasses");
        keys.setAccessible(true);
        return ((Map<?, ?>) keys.get(types.get(implOf(server)))).size();
    }

    /**
     * A notify registration and an availability registration, each with a template of 256 class names the space has
     * never seen, leave the type tree as they found it. Nothing is ever removed from the tree and every match-any
     * query walks all of it, so while templates were added to it a client that may only register for events could
     * slow every other client's queries without limit: the cap of RL-JGDMS-0377 bounds one chain, not the sum.
     * MEASURED 2026-12-22 at 797cf098a (review5-fable probe P2): 1000 such registrations, all cancelled, left
     * 256000 names and took the median read(null) from 25 us to 83 ms.
     *
     * <p>Runtime tier: fast (one server).
     */
    @Test(timeout = 60000L)
    public void r5_registeredTemplatesLeaveNothingInTheTypeTree() throws Exception {
        final PersistentOutriggerImpl server = boot(freshConfig());
        try {
            String honest = attempt(server, wire(new EntryRep(new Comment("honest"))));
            int before = typeTreeKeysOf(server);
            EntryRep n = new EntryRep(new Comment());
            set(n, "className", "rv5.NotifyLeaf");
            set(n, "superclasses", deepNames(256));
            set(n, "hashes", deepHashes(256));
            EntryRep a = new EntryRep(new Comment());
            set(a, "className", "rv5.AvailabilityLeaf");
            set(a, "superclasses", deepNames(256));
            set(a, "hashes", deepHashes(256));
            server.notify(wire(n), null, new StoredListener("r5-f1-notify"), 60000L, null);
            server.registerForAvailabilityEvent(new EntryRep[] { wire(a) }, null, true, new StoredListener("r5-f1-avail"),
                    60000L, null);
            int after = typeTreeKeysOf(server);
            String observed = text("R5 F1 OBSERVED: honest write=", honest, "; registrations=", registrationsOf(server),
                    "; type tree names before=", before, ", after two registrations of 256 unseen names=", after);
            System.out.println(observed);
            assertEquals(observed, "ACCEPTED", honest);
            assertEquals(observed, 2, registrationsOf(server));
            assertEquals(observed, before, after);
        } finally {
            destroyQuietly(server);
        }
    }

    /**
     * A registration whose template names only the first of its class's two superclasses must not hide entries of
     * that class, written later, from a template of the superclass it left out. While a template's names went into
     * the type tree, the pair (first superclass, class) came from the template, and the tree took the rest of the
     * chain above that pair as already listed. MEASURED 2026-12-22 at 797cf098a: read(Wide) found nothing.
     *
     * <p>This is a combined regression test: either repair alone passes it (review6-sonnet F2, review6-opus Q3).
     * It fails only with both reverted, the template names back in the tree and the early return back in addTypes;
     * {@link #r5_registeredTemplatesLeaveNothingInTheTypeTree} and
     * {@link #r5_firstEntryWithAShortChainDoesNotHideLaterEntriesFromSuperclassTemplates} each fail for one.
     *
     * <p>Runtime tier: fast (one server).
     */
    @Test(timeout = 60000L)
    public void r5_registeredTemplateWithAShortChainDoesNotHideLaterEntriesFromSuperclassTemplates() throws Exception {
        final PersistentOutriggerImpl server = boot(freshConfig());
        try {
            EntryRep honest = new EntryRep(new WideLeaf("a", "b", "c", "d"));
            String[] names = honest.superclasses();
            long[] hashes = honest.getHashes();
            final EntryRep shortTmpl = withChain(new WideLeaf("a", "b", "c", "d"), new String[] { names[0] },
                    new long[] { hashes[0] });
            String register = outcome(() -> server.notify(shortTmpl, null, new StoredListener("r5-f1-short"), 60000L, null));
            String write = attempt(server, wire(new EntryRep(new WideLeaf("a", "b", "c", "d"))));
            final EntryRep top = wire(new EntryRep(new Wide("a", null)));
            Object viaTop = server.read(top, null, 0, null);
            final EntryRep own = wire(new EntryRep(new WideLeaf("a", null, null, null)));
            Object viaOwn = server.read(own, null, 0, null);
            String observed = text("R5 F1 SHORT OBSERVED: WideLeaf chain=", Arrays.toString(names),
                    "; notify with a WideLeaf template naming only ", names[0], "=", register, "; honest WideLeaf write=", write,
                    "; read(WideLeaf a)=", viaOwn instanceof EntryRep ? "an entry" : "nothing",
                    "; read(Wide a)=", viaTop instanceof EntryRep ? "an entry" : "nothing");
            System.out.println(observed);
            assertEquals(observed, 2, names.length);
            assertEquals(observed, 1, registrationsOf(server));
            assertEquals(observed, "ACCEPTED", write);
            assertTrue(observed, viaOwn instanceof EntryRep);
            assertTrue(observed, viaTop instanceof EntryRep);
        } finally {
            destroyQuietly(server);
        }
    }

    /**
     * Notify and availability registered with a SUPERCLASS template (Wide) are told of an entry of a subclass
     * (WideLeaf, then WideSub), before and after a restart; a notify registered after the restart is told too.
     * The registrations leave nothing in the type tree (5263749eb), so delivery rests on
     * {@code TransitionWatchers.allMatches} finding the watchers by the entry's own superclass names; no other test
     * registers a superclass template for a subclass entry (review6-sonnet F3, review6-opus Q3 mutant M10). Both
     * registrations are recovered after the restart (registrations is 2), so the second event is the recovered
     * registration at work.
     *
     * <p>Runtime tier: moderate (starts two servers; about 2 s).
     */
    @Test(timeout = 60000L)
    public void r7_superclassTemplateRegistrationsAreToldOfSubclassEntriesBeforeAndAfterRestart() throws Exception {
        exporter = new ProxyExporter();
        String config = writeConfig(new File(tmp.getRoot(), "space").getAbsolutePath().replace('\\', '/'));
        List<PersistentOutriggerImpl> started = new ArrayList<PersistentOutriggerImpl>();
        try {
            PersistentOutriggerImpl first = boot(config);
            started.add(first);
            long lease = 3600000L;
            EntryRep top = wire(new EntryRep(new Wide("a", null)));
            first.notify(top, null, new StoredListener("r7-n1"), lease, null);
            first.registerForAvailabilityEvent(new EntryRep[] { top }, null, true, new StoredListener("r7-a1"), lease, null);
            String w1 = attempt(first, wire(new EntryRep(new WideLeaf("a", "b", "c", "d"))));
            assertEquals(text("R7 OBSERVED: write1=", w1), "ACCEPTED", w1);
            assertToldExactly("the first write", "r7-n1", 1);
            assertToldExactly("the first write", "r7-a1", 1);
            lastStore.close();
            PersistentOutriggerImpl second = boot(config);
            started.add(second);
            int recovered = registrationsOf(second);
            assertEquals(text("R7 OBSERVED: registrations after restart=", recovered), 2, recovered);
            second.notify(top, null, new StoredListener("r7-n2"), lease, null);
            String w2 = attempt(second, wire(new EntryRep(new WideSub("a", "b", "c"))));
            assertEquals(text("R7 OBSERVED: write2=", w2), "ACCEPTED", w2);
            assertToldExactly("the write after the restart", "r7-n1", 2);
            assertToldExactly("the write after the restart", "r7-a1", 2);
            assertToldExactly("the write after the restart", "r7-n2", 1);
            System.out.println(text("R7 OBSERVED: write1=", w1, "; recovered=", recovered, "; write2=", w2,
                    "; events notify=", StoredListener.eventsFor("r7-n1"), " availability=",
                    StoredListener.eventsFor("r7-a1"), " notify registered after restart=",
                    StoredListener.eventsFor("r7-n2")));
        } finally {
            for (int i = started.size() - 1; i >= 0; i--) destroyQuietly(started.get(i));
        }
    }
}
