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
package au.net.zeus.jgdms.showcase.pushdown;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingStream;

import net.jini.export.ProxyAccessor;
import net.jini.lookup.ServiceProxyAccessor;

import org.apache.river.api.util.Startable;
import org.apache.river.outrigger.FilterAdmission;
import org.apache.river.start.lifecycle.LifeCycle;

/**
 * demo7 orchestrator (design memo B3 &sect;8).
 *
 * <h3>One JVM with two class loaders</h3>
 * The class-free headline needs the Outrigger space to run where
 * {@code WeatherReading} is <b>absent</b>, and the client to run where it is
 * <b>present</b>.
 * <p>demo7 keeps <b>one</b> JVM and splits the class space with a class
 * loader instead of a process boundary — which is <em>strictly stronger</em> for
 * the class-free claim, because the proxy is shared as a live object (no
 * marshalling can smuggle the class in):
 * <ul>
 *   <li>This orchestrator runs in the application loader, whose classpath
 *       <b>provably lacks</b> {@code WeatherReading} (asserted by a
 *       {@link Class#forName} that must throw). The Outrigger space and Mahalo
 *       run here; the space never loads the entry class.</li>
 *   <li>The client logic runs in a <b>child</b> {@link URLClassLoader} that adds
 *       the entry-class folder ({@code out/entry}); only there is
 *       {@code WeatherReading} loadable. It authors the predicate and drives the
 *       filtered operations against the shared proxy.</li>
 * </ul>
 * The filtered space operations are still <b>real</b>: the proxy makes genuine
 * JERI calls over a loopback {@code TcpServerEndpoint}, so entries are DER-
 * marshalled over the wire and the server evaluates the predicate over each
 * candidate's own v2 schema without the child loader ever being consulted.
 *
 * <p>Observation stays server-side and operator-only: {@link FilterAdmission}
 * counters (read in-process) and the {@code org.apache.river.outrigger.
 * FilterEvaluation} JFR stream.
 */
public final class Server {

    private static final String WEATHER_CLASS =
            "au.net.zeus.jgdms.showcase.pushdown.records.WeatherReading";
    private static final String FILTER_EVENT =
            "org.apache.river.outrigger.FilterEvaluation";
    private static final String CLIENT_LOGIC =
            "au.net.zeus.jgdms.showcase.pushdown.ClientLogic";

    private static boolean allHeld = true;

    private static final class Ev {
        final String outcome;
        Ev(String outcome) { this.outcome = outcome; }
    }
    private static final List<Ev> events =
            Collections.synchronizedList(new ArrayList<Ev>());

    public static void main(String[] args) {
        int exit = 1;
        try {
            // Plaintext TCP: no JAAS login / Subject needed (see the configs).
            exit = run(args);
        } catch (Throwable t) {
            System.out.println("  [FAIL] demo7 aborted with an exception:");
            t.printStackTrace(System.out);
            exit = 1;
        }
        System.out.flush();
        System.exit(exit);
    }

    private static int run(String[] args) throws Exception {
        if (args.length != 3) {
            System.err.println(
                "usage: Server <entry-classes-dir> <outrigger-config> <mahalo-config>");
            return 2;
        }
        final File entryDir = new File(args[0]);

        System.out.println();
        System.out.println("==================== demo7: class-free CEL filter pushdown ====================");
        System.out.println();

        // ------------------------------------------------------------------
        // 1. HEADLINE: the entry class is absent from THIS (the space's) loader.
        // ------------------------------------------------------------------
        String cnfe = null;
        try {
            Class.forName(WEATHER_CLASS);
        } catch (ClassNotFoundException expected) {
            cnfe = expected.toString();
        }
        check(cnfe != null,
              new StringBuilder("the space's class loader provably LACKS WeatherReading -> ")
                      .append(cnfe).toString());
        System.out.println(new StringBuilder("  The space will filter temperatureCelsius > 20.0 && ")
                .append("stationName.startsWith(\"North\") class-free, over each candidate's"));
        System.out.println("  own DER v2 schema, without ever loading that class.");
        System.out.println();

        try (RecordingStream rs = new RecordingStream()) {
            rs.setReuse(false);
            rs.enable(FILTER_EVENT);
            rs.onEvent(FILTER_EVENT, new Consumer<RecordedEvent>() {
                public void accept(RecordedEvent e) {
                    String outcome = null;
                    try { outcome = e.getString("outcome"); } catch (Throwable ignore) {}
                    events.add(new Ev(outcome));
                }
            });
            rs.startAsync();

            // --------------------------------------------------------------
            // 2. Boot transient Mahalo + Outrigger; keep the LIVE proxies.
            // --------------------------------------------------------------
            System.out.println("  Starting transient Mahalo (transaction manager) ...");
            Object txnMgr = startService(
                    "org.apache.river.mahalo.TransientMahaloImpl", args[2]);
            System.out.println("  Starting transient Outrigger (JavaSpace) ...");
            Object space = startService(
                    "org.apache.river.outrigger.TransientOutriggerImpl", args[1]);
            System.out.println(new StringBuilder("  Exported over plaintext TCP JERI (TcpServerEndpoint, no ")
                    .append("constraints -- plaintext cannot satisfy Integrity.YES): Outrigger=AtomicDerILFactory, ")
                    .append("Mahalo=AtomicILFactory; no TLS."));
            System.out.println();

            // --------------------------------------------------------------
            // 3. Child loader that DOES have the entry class; load the client.
            // --------------------------------------------------------------
            URL[] childUrls = { entryDir.toURI().toURL() };
            try (URLClassLoader child = new URLClassLoader(
                    childUrls, Server.class.getClassLoader())) {
                Class<?> clc = Class.forName(CLIENT_LOGIC, true, child);
                Constructor<?> ctor = clc.getConstructor(Object.class, Object.class);
                Object client = ctor.newInstance(space, txnMgr);

                final long[] B0 = FilterAdmission.metrics();

                // §8.2 + §8.4a/b (client-side identity checks).
                boolean cHappy = invokeBool(child, client, "happyPath");
                final long[] S1 = FilterAdmission.metrics();
                long dEval = delta(S1, B0, "filter.evaluated");
                long dPass = delta(S1, B0, "filter.passed");
                long dExF  = delta(S1, B0, "filter.excludedFalse");
                long dFail = delta(S1, B0, "filter.failClosedExclusions");
                System.out.println("---- §8.2 class-free filtering (server-side counter deltas) ----");
                System.out.println(new StringBuilder("  filter.evaluated += ").append(dEval)
                        .append(", filter.passed += ").append(dPass)
                        .append(", filter.excludedFalse += ").append(dExF)
                        .append(", filter.failClosedExclusions += ").append(dFail));
                check(dEval > dPass, "§8.2 candidates were EVALUATED and cleanly rejected (evaluated > passed)");
                check(dPass > 0, "§8.2 at least one candidate PASSED the predicate");
                check(dFail == 0, "§8.2 happy path: ZERO fail-closed exclusions (every candidate decoded)");
                check(cHappy, "§8.2/§8.4a/b client-side identity checks all held");
                System.out.println();

                // §8.4c projection budget (hard).
                final long[] preBudget = FilterAdmission.metrics();
                final int preBudgetE = events.size();
                boolean cBudget = invokeBool(child, client, "budgetCandidate");
                long budgetDelta = 0;
                boolean budgetEvent = false;
                long deadline = System.nanoTime() + 5_000L * 1_000_000L;
                do {
                    long[] m = FilterAdmission.metrics();
                    budgetDelta = delta(m, preBudget, "filter.rejected.projectionBudget");
                    budgetEvent = containsOutcomeSince(preBudgetE, "PROJECTION_BUDGET");
                    if (budgetDelta >= 1 && budgetEvent) break;
                    Thread.sleep(50);
                } while (System.nanoTime() < deadline);
                System.out.println("---- §8.4c projection-budget bound (>64 KiB candidate) ----");
                System.out.println(new StringBuilder("  filter.rejected.projectionBudget delta = ")
                        .append(budgetDelta)
                        .append(", a PROJECTION_BUDGET FilterEvaluation event appeared = ").append(budgetEvent));
                check(budgetDelta >= 1,
                      "§8.4c the >64 KiB candidate was EXCLUDED and counted in filter.rejected.projectionBudget");
                check(budgetEvent, "§8.4c a PROJECTION_BUDGET FilterEvaluation event was recorded");
                check(cBudget, "§8.4c client's targeted filtered read on the oversized candidate returned null");
                System.out.println();

                confusedDeputy(child, client);

                // JFR delivers asynchronously; stop() hands over the rest first.
                rs.stop();
                printFinal();
            }
        }

        System.out.println();
        System.out.println(allHeld
                ? "RESULT: demo7 succeeded (class-free, value-expressive, fail-closed, confused-deputy-safe)."
                : "RESULT: demo7 FAILED - see the [FAIL] line(s) above.");
        return allHeld ? 0 : 1;
    }

    /**
     * §8.3, INV-1: P's filter is not evaluated against Q's entry while Q's
     * transaction is open, and is evaluated when it commits. "Not evaluated" is read
     * after a public marker entry, written after Q's, has reached P: the journal
     * thread has then finished with Q's write, and P's event numbers leave no gap for
     * an event not yet delivered. The counters are one per VM and nothing else
     * filters during this section.
     * <p>
     * The wider matrix (notify, waiting reads and takes, abort, a client under its
     * own transaction) is outrigger-service's FilterEntitlementLiveTest.
     */
    private static void confusedDeputy(ClassLoader child, Object client) throws Exception {
        System.out.println("---- §8.3 confused-deputy (INV-1) ----");
        invokeVoid(child, client, "registerP");
        final long[] m0 = FilterAdmission.metrics();

        invokeVoid(child, client, "qWriteUncommitted");
        check(invokeBool(child, client, "pReadWhileUncommitted"),
              "§8.3 P's filtered read does not return Q's txn-private entry");
        checkEvaluations(m0, 0,
              "§8.3 P's read did not evaluate the filter against Q's entry");
        check(invokeBool(child, client, "writePublicMarker"),
              "§8.3 P's next event is the public marker's: none was generated for Q's entry");
        checkEvaluations(m0, 1,
              "§8.3 while Tq is open P's filter ran on the marker only");

        final long[] m1 = FilterAdmission.metrics();
        check(invokeBool(child, client, "qCommit"),
              "§8.3 after commit P receives Q's entry");
        check(invokeBool(child, client, "writePublicMarker"),
              "§8.3 and receives it once: the next event is the second marker's");
        checkEvaluations(m1, 2,
              "§8.3 after commit P's filter ran once on Q's entry and once on the marker");
        invokeVoid(child, client, "closeP");
        System.out.println();
    }

    /** No candidate failed closed either: that is a run not counted as evaluated. */
    private static void checkEvaluations(long[] since, long expected, String label) {
        final long[] now = FilterAdmission.metrics();
        final long evaluated = delta(now, since, "filter.evaluated");
        final long failClosed = delta(now, since, "filter.failClosedExclusions");
        check(evaluated == expected && failClosed == 0,
              new StringBuilder(label).append(" (filter.evaluated += ").append(evaluated)
                      .append(", expected ").append(expected)
                      .append("; failClosedExclusions += ").append(failClosed).append(')')
                      .toString());
    }

    // ---------------------------------------------------------------------
    // Client-logic invocation across the class-loader boundary. TCCL is set to
    // the child loader for the call so the space proxy resolves WeatherReading
    // (for entries it returns) via the loader that actually has it.
    // ---------------------------------------------------------------------
    private static boolean invokeBool(ClassLoader child, Object client, String method)
            throws Exception {
        return (Boolean) invoke(child, client, method);
    }
    private static void invokeVoid(ClassLoader child, Object client, String method)
            throws Exception {
        invoke(child, client, method);
    }
    private static Object invoke(ClassLoader child, Object client, String method)
            throws Exception {
        Method m = client.getClass().getMethod(method);
        Thread t = Thread.currentThread();
        ClassLoader prev = t.getContextClassLoader();
        t.setContextClassLoader(child);
        try {
            return m.invoke(client);
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable c = e.getCause();
            System.out.println(new StringBuilder("  [FAIL] client method ").append(method).append(" threw:"));
            (c != null ? c : e).printStackTrace(System.out);
            allHeld = false;
            return Boolean.FALSE;
        } finally {
            t.setContextClassLoader(prev);
        }
    }

    private static final LifeCycle NO_OP_LIFECYCLE = impl -> false;

    // Instantiate the transient impl's pkg-private (String[] configArgs,
    // LifeCycle) constructor directly on the application loader (see the earlier
    // rationale: NonActivatableServiceDescriptor's ExportClassLoader would give
    // the LifeCycle parameter a mismatched Class identity).
    private static Object startService(String implClassName, String configPath)
            throws Exception {
        Class<?> impl = Class.forName(implClassName);
        Constructor<?> ctor =
                impl.getDeclaredConstructor(String[].class, LifeCycle.class);
        ctor.setAccessible(true);
        Object svc = ctor.newInstance(
                new Object[]{new String[]{configPath}, NO_OP_LIFECYCLE});
        if (svc instanceof Startable) {
            ((Startable) svc).start();
        }
        Object proxy;
        if (svc instanceof ServiceProxyAccessor) {
            proxy = ((ServiceProxyAccessor) svc).getServiceProxy();
        } else if (svc instanceof ProxyAccessor) {
            proxy = ((ProxyAccessor) svc).getProxy();
        } else {
            throw new IllegalStateException(new StringBuilder().append(implClassName)
                    .append(" exposes no proxy accessor").toString());
        }
        if (proxy == null) {
            throw new IllegalStateException(new StringBuilder("service ").append(implClassName)
                    .append(" produced a null proxy").toString());
        }
        return proxy;
    }

    // ---------------------------------------------------------------------
    // helpers
    // ---------------------------------------------------------------------
    private static long metric(long[] snap, String name) {
        String[] names = FilterAdmission.METRIC_NAMES;
        for (int i = 0; i < names.length; i++) {
            if (names[i].equals(name)) return snap[i];
        }
        throw new IllegalStateException(new StringBuilder("no such metric: ").append(name).toString());
    }
    private static long delta(long[] after, long[] before, String name) {
        return metric(after, name) - metric(before, name);
    }
    private static boolean containsOutcomeSince(int fromIndex, String outcome) {
        synchronized (events) {
            for (int i = fromIndex; i < events.size(); i++) {
                if (outcome.equals(events.get(i).outcome)) return true;
            }
        }
        return false;
    }
    private static void printFinal() {
        long[] m = FilterAdmission.metrics();
        System.out.println();
        System.out.println("---- final operator counter snapshot ----");
        for (String name : new String[]{
                "filter.evaluated", "filter.passed", "filter.excludedFalse",
                "filter.failClosedExclusions", "filter.rejected.projectionBudget"}) {
            System.out.printf("    %-34s = %d%n", name, metric(m, name));
        }
        int passed = 0, exFalse = 0, failClosed = 0, budget = 0, other = 0;
        synchronized (events) {
            for (Ev e : events) {
                if ("PASSED".equals(e.outcome)) passed++;
                else if ("EXCLUDED_FALSE".equals(e.outcome)) exFalse++;
                else if ("FAIL_CLOSED".equals(e.outcome)) failClosed++;
                else if ("PROJECTION_BUDGET".equals(e.outcome)) budget++;
                else other++;
            }
        }
        System.out.println("---- FilterEvaluation JFR events by outcome ----");
        System.out.printf("    PASSED=%d EXCLUDED_FALSE=%d FAIL_CLOSED=%d PROJECTION_BUDGET=%d other=%d (total=%d)%n",
                passed, exFalse, failClosed, budget, other, events.size());
    }
    private static void check(boolean condition, String label) {
        System.out.println(new StringBuilder("  ").append(condition ? "[PASS] " : "[FAIL] ").append(label));
        if (!condition) allHeld = false;
    }
}
