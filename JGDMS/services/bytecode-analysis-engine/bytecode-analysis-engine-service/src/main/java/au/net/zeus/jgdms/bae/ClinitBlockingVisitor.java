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
package au.net.zeus.jgdms.bae;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import au.net.zeus.jgdms.api.codebase.AnalysisRequest;
import au.net.zeus.jgdms.api.codebase.ClinitVerdict;

/**
 * ASM-based visitor that indexes a class's call graph and answers
 * registry-driven, allowlist-based, fail-secure reachability questions over it.
 *
 * <p>The visitor is used in two phases by {@link JarAnalyzer}:
 * <ol>
 *   <li><strong>Index phase</strong> — {@link #indexClass} is called for every
 *       {@code .class} entry in the JAR.  It populates the shared call-graph
 *       map: for <em>each defined method</em> of each class, the set of
 *       {@link MethodKey}s it directly calls (plus synthetic
 *       {@code <clinit>} edges for static-field references).</li>
 *   <li><strong>Analysis phase</strong> — a BFS over the indexed call graph
 *       looks for calls that reach a
 *       {@link BlockingSinkRegistry#BLOCKING_SINKS known blocking sink} or an
 *       unregistered native method, up to a configurable depth.  The BFS is
 *       exposed at three levels of generality, all sharing one implementation
 *       ({@link #analyzeReachability}):
 *       <ul>
 *         <li>{@link #analyzeClinitReachability} — rooted at a class's
 *             {@code <clinit>} only (the original virtual-thread carrier-pinning
 *             DoS check; behaviour unchanged).</li>
 *         <li>{@link #analyzeInvocableSurfaceReachability} — rooted at a
 *             downloaded proxy's whole constructible / invocable surface.</li>
 *         <li>{@link #analyzeReachability} — the multi-source primitive, rooted
 *             at any caller-supplied set of methods and parameterised by a
 *             {@link SinkPolicy} so future consumers (a {@code nanoTime}-family
 *             timing denylist, a lock-contention detector) reuse the machinery
 *             rather than duplicating it.</li>
 *       </ul></li>
 * </ol>
 *
 * <p>Thread safety: this class is stateless; all state is passed as method
 * arguments.  Multiple threads may safely call the static methods concurrently
 * as long as they use separate {@code callGraph} maps.
 *
 * @see JarAnalyzer
 * @see BlockingSinkRegistry
 * @since 3.1.1
 * @author Peter Firmstone
 * @author GitHub Copilot
 */
final class ClinitBlockingVisitor {

    /** ASM opcode set flag. */
    private static final int ASM_API = Opcodes.ASM9;

    private static final Logger logger =
            Logger.getLogger(ClinitBlockingVisitor.class.getName());

    private ClinitBlockingVisitor() { }

    // -------------------------------------------------------------------------
    // Phase 1: index a class into the call graph
    // -------------------------------------------------------------------------

    /**
     * Parses {@code classBytes} using ASM and records, in {@code callGraph},
     * the set of call sites directly invoked from the class's {@code <clinit>}
     * method.  Each call site is stored as a {@link MethodKey}.
     *
     * <p>Also records whether each method in the class is {@code native}
     * ({@code isNativeMap}).
     *
     * <p><strong>Fail-secure contract.</strong> {@code visit()} — ASM's first
     * callback — sets {@code clinitOwner[0]} before any method body has been
     * parsed.  A class crafted to parse its header cleanly and then throw
     * mid-method-body (e.g. a {@link StackOverflowError} from ASM's unbounded
     * annotation-element-value recursion) must not leave the caller believing
     * the class was fully indexed with {@code clinitOwner[0]} non-null: doing
     * so would let a BFS run over a partial, truncated call graph whose
     * blocking-sink edges were never recorded, yielding a false {@code CLEAN}
     * verdict.  So on <em>any</em> {@link Throwable} thrown while parsing:
     * <ul>
     *   <li>{@code clinitOwner[0]} is reset to {@code null}, undoing whatever
     *       {@code visit()} set, so the caller's existing
     *       {@code clinitOwner[0] == null} check correctly detects the
     *       failure;</li>
     *   <li>any {@code callGraph}/{@code isNativeMap} entries added for this
     *       class before the throw are purged, so no half-recorded state
     *       survives into the BFS phase;</li>
     *   <li>this method returns {@code false} (in addition to the
     *       {@code clinitOwner[0] == null} signal) so a failure can never be
     *       silently missed by a caller that only checks the return value.</li>
     * </ul>
     * The caller ({@link JarAnalyzer}) is expected to route both signals
     * through its existing parse-failure path (fail-secure verdict), exactly
     * as it already does for a class ASM cannot parse at all.
     *
     * <p>{@link StackOverflowError} is caught and swallowed (the stack is
     * fully unwound at this catch frame, so it is safe to continue analysing
     * the rest of the JAR).  Other {@link VirtualMachineError}s (e.g.
     * {@link OutOfMemoryError}) are <em>not</em> swallowed — they are more
     * likely genuine infra pressure than crafted input, and continuing
     * analysis after one is unreliable, so they propagate to the caller.
     * Every swallowed {@link Throwable} is logged at {@code WARNING} so
     * operators retain the signal that a class failed to fully analyze, even
     * though the overall verdict is correctly fail-secure.
     *
     * @param classBytes raw bytes of a single {@code .class} entry
     * @param callGraph  shared call-graph map to populate;
     *                   key = the method,
     *                   value = set of call sites invoked from that method
     * @param isNativeMap shared map of native methods;
     *                    key = the method,
     *                    value = {@code true}
     * @param clinitOwner output single-element array; set to the internal
     *                    class name of the parsed class on success, or reset
     *                    to {@code null} if parsing failed partway through
     * @return {@code true} if the class was fully indexed; {@code false} if
     *         any {@link Throwable} was caught while parsing (a fail-secure
     *         signal — the caller must treat this the same as a parse
     *         failure)
     */
    static boolean indexClass(byte[] classBytes,
                           Map<MethodKey, Set<MethodKey>> callGraph,
                           Map<MethodKey, Boolean> isNativeMap,
                           String[] clinitOwner) {
        return indexClass(classBytes, callGraph, isNativeMap, clinitOwner, null);
    }

    /**
     * As {@link #indexClass(byte[], Map, Map, String[])}, spending from
     * {@code budget} for every method and every call the class declares
     * ({@link #MAX_METHODS_AND_CALLS_INDEXED} says why).  Pass the same budget
     * for every class of one jar.
     *
     * @param budget what the jar's classes may still declare, or {@code null}
     *               for no bound
     * @throws SearchBudgetException if the budget is spent: not a parse
     *         failure of this class, the whole jar has no verdict
     */
    static boolean indexClass(byte[] classBytes,
                           Map<MethodKey, Set<MethodKey>> callGraph,
                           Map<MethodKey, Boolean> isNativeMap,
                           String[] clinitOwner,
                           SearchBudget budget) {
        ClinitIndexVisitor visitor = null;
        try {
            ClassReader cr = new ClassReader(classBytes);
            visitor = new ClinitIndexVisitor(callGraph, isNativeMap, clinitOwner, budget);
            cr.accept(visitor, ClassReader.SKIP_FRAMES | ClassReader.SKIP_DEBUG);
            return true;
        } catch (SearchBudgetException tooMuch) {
            throw tooMuch;
        } catch (StackOverflowError soe) {
            // Stack is fully unwound at this frame — safe to continue with
            // the rest of the JAR.  Still fail-secure for THIS class.
            purgePartialState(visitor, callGraph, isNativeMap, clinitOwner);
            logger.log(Level.WARNING,
                    "StackOverflowError parsing class bytecode (possible crafted deep-recursion input) — treating as parse failure (fail-secure)",
                    soe);
            return false;
        } catch (VirtualMachineError vme) {
            // Not the stack-safe case above (e.g. OutOfMemoryError): more
            // likely genuine infra pressure than crafted input, and
            // continuing analysis after this is unreliable — propagate.
            throw vme;
        } catch (Throwable t) {
            // Malformed class (ASM throws a variety of unchecked exceptions
            // for bad bytecode) — caller handles by treating as no-clinit /
            // parse failure.
            purgePartialState(visitor, callGraph, isNativeMap, clinitOwner);
            logger.log(Level.WARNING,
                    "Failed to parse class bytecode — treating as parse failure (fail-secure)", t);
            return false;
        }
    }

    /**
     * Undoes any partial state a failed {@link #indexClass} attempt may have
     * recorded: resets {@code clinitOwner[0]} to {@code null} (it may have
     * been set by {@code visit()} before the failure) and removes every
     * {@code callGraph}/{@code isNativeMap} entry the (possibly {@code null})
     * {@code visitor} added for this class before the throw.
     */
    private static void purgePartialState(ClinitIndexVisitor visitor,
                                          Map<MethodKey, Set<MethodKey>> callGraph,
                                          Map<MethodKey, Boolean> isNativeMap,
                                          String[] clinitOwner) {
        if (clinitOwner != null && clinitOwner.length > 0) {
            clinitOwner[0] = null;
        }
        if (visitor != null) {
            for (MethodKey key : visitor.addedMethodKeys) {
                callGraph.remove(key);
                isNativeMap.remove(key);
            }
        }
    }

    // -------------------------------------------------------------------------
    // Phase 2: BFS reachability analysis
    // -------------------------------------------------------------------------

    /**
     * Pluggable policy that tells {@link #analyzeReachability} which call sites
     * are terminal "hits", which native methods are known-safe (so they do not
     * trip the fail-secure {@link ClinitVerdict#NATIVE_OPACITY} default-deny),
     * and — for a sink hit — which {@link ClinitVerdict} to assign.
     *
     * <p>This is the seam that lets a future <em>call-based</em> sink denylist
     * (e.g. a {@code System.nanoTime}-family timing denylist — confirmed
     * buildable this way, see {@code ReachabilitySurfaceTest}) reuse the whole
     * call-graph BFS machinery in {@link #analyzeReachability} by supplying a
     * <em>different</em> sink set rather than mutating the shared {@link
     * BlockingSinkRegistry} (which would cross-contaminate the existing
     * {@code <clinit>} blocking analysis).  It is deliberately minimal: three
     * methods, matching exactly what the traversal needs and no more.
     *
     * <p><b>Does NOT generalize to opcode-level or method-flag detection —
     * confirmed by direct testing, not assumed.</b> This seam, and the call
     * graph it walks, model only method-call edges (populated by {@link
     * #indexClass} from {@code INVOKE*} instructions) and the synthetic
     * static-field {@code <clinit>} edges; a {@code synchronized} block or
     * method's {@code MONITORENTER}/{@code MONITOREXIT}/{@code
     * ACC_SYNCHRONIZED} never produces a call-graph node or edge at all, so no
     * {@code SinkPolicy}, however aggressive, is ever consulted about a
     * monitor operation through this seam. A future lock-contention detector
     * therefore <b>cannot</b> be built by "supplying a different sink set" —
     * it needs the shared indexer ({@code ClinitIndexVisitor}) itself extended
     * to synthesize monitor pseudo-edges, which is exactly the shared-machinery
     * change this seam exists to avoid for call-based sinks. Scope that work
     * accordingly rather than assuming this seam already covers it.
     *
     * <p>The default {@link #BLOCKING_SINK_POLICY} reproduces the historical
     * {@code <clinit>}-blocking behaviour byte-for-byte.
     */
    interface SinkPolicy {
        /**
         * @return {@code true} if the call site {@code owner/name/descriptor}
         *         is a terminal sink that must halt the traversal with a hit.
         */
        boolean isSink(String owner, String name, String descriptor);

        /**
         * @return {@code true} if the <em>native</em> method
         *         {@code owner/name/descriptor} is known not to warrant a
         *         {@link ClinitVerdict#NATIVE_OPACITY} verdict (i.e. it is on
         *         the known-safe allowlist).  Anything not covered here that is
         *         native and reachable is treated fail-secure as opaque.
         */
        boolean isSafeNative(String owner, String name, String descriptor);

        /**
         * Maps a discovered sink hit to a verdict.  No path is given: one is
         * built only for a hit the search keeps.
         *
         * @param sink    the sink reached
         * @param guarded whether a method on the way to it, root included,
         *                calls a permission guard
         * @return the verdict for this sink hit; never {@code null}
         */
        ClinitVerdict sinkVerdict(MethodKey sink, boolean guarded);
    }

    /**
     * The default policy: the exact {@code <clinit>}-blocking semantics this
     * class shipped with.  Sinks are {@link BlockingSinkRegistry#isBlocking};
     * safe natives are {@link BlockingSinkRegistry#isSafeNative}; a sink hit is
     * {@link ClinitVerdict#BLOCKING_GUARDED} when a permission guard is present
     * on the path and {@link ClinitVerdict#BLOCKING} otherwise.
     */
    static final SinkPolicy BLOCKING_SINK_POLICY = new SinkPolicy() {
        @Override
        public boolean isSink(String owner, String name, String descriptor) {
            return BlockingSinkRegistry.isBlocking(owner, name, descriptor);
        }

        @Override
        public boolean isSafeNative(String owner, String name, String descriptor) {
            return BlockingSinkRegistry.isSafeNative(owner, name, descriptor);
        }

        @Override
        public ClinitVerdict sinkVerdict(MethodKey sink, boolean guarded) {
            return guarded ? ClinitVerdict.BLOCKING_GUARDED : ClinitVerdict.BLOCKING;
        }
    };

    /**
     * Performs a BFS from {@code rootClass + "/<clinit>/()V"} through the
     * {@code callGraph} up to {@code maxDepth} hops, using the default
     * {@link #BLOCKING_SINK_POLICY}.  Returns the {@link ClinitVerdict} and the
     * shortest path to the first blocking sink, if any.
     *
     * <p>This is the original, {@code <clinit>}-rooted entry point, retained
     * unchanged for {@link JarAnalyzer}'s per-class blocking verdict.  It is now
     * a thin adapter over the generalized {@link #analyzeReachability} (rooted
     * at the single {@code <clinit>} method), which the T2 work introduced so
     * the same machinery can be rooted at an arbitrary invocable surface.  Its
     * behaviour — verdicts <em>and</em> reconstructed paths — is identical to
     * the pre-T2 implementation for every input.
     *
     * @param rootClass  the internal binary class name to start from
     * @param callGraph  populated by {@link #indexClass} for all JAR classes
     * @param isNativeMap populated by {@link #indexClass} for all JAR classes
     * @param maxDepth   maximum BFS depth (see {@link
     *                   au.net.zeus.jgdms.api.codebase.AnalysisRequest#getMaxBfsDepth()})
     * @return a {@link ClinitAnalysisResult} carrying the verdict and the path
     *         of call-site triples leading to the blocking sink (empty for
     *         {@code CLEAN} / {@code NATIVE_OPACITY} with no path)
     */
    static ClinitAnalysisResult analyzeClinitReachability(
            String rootClass,
            Map<MethodKey, Set<MethodKey>> callGraph,
            Map<MethodKey, Boolean> isNativeMap,
            int maxDepth) {
        return analyzeClinitReachability(rootClass, callGraph, isNativeMap, maxDepth,
                BLOCKING_SINK_POLICY, null);
    }

    /**
     * As {@link #analyzeClinitReachability(String, Map, Map, int)}, with the
     * sink policy and the jar's {@link SearchBudget}; {@link JarAnalyzer} calls
     * this for every class of a jar.
     *
     * @param policy the sink policy (never {@code null})
     * @param budget the budget of the jar under analysis, or {@code null} for
     *               a single search that needs none
     * @throws SearchBudgetException if the jar's budget is spent
     */
    static ClinitAnalysisResult analyzeClinitReachability(
            String rootClass,
            Map<MethodKey, Set<MethodKey>> callGraph,
            Map<MethodKey, Boolean> isNativeMap,
            int maxDepth,
            SinkPolicy policy,
            SearchBudget budget) {

        MethodKey clinitKey = MethodKey.initialiser(rootClass);

        // If there is no <clinit> at all, it's clean.  (analyzeReachability
        // would also return CLEAN for an absent root, but the explicit
        // short-circuit here documents and pins the historical contract.)
        if (!callGraph.containsKey(clinitKey)) {
            return new ClinitAnalysisResult(ClinitVerdict.CLEAN,
                    Collections.<String>emptyList());
        }

        return analyzeReachability(Collections.singleton(clinitKey),
                callGraph, isNativeMap, maxDepth, policy, budget);
    }

    /**
     * The call-graph edges the reachability searches of ONE jar may examine in
     * all; one more and the analysis fails with no verdict.
     *
     * <p>Why there is a bound.  A search runs for every class of the jar and
     * walks everything that class's initialiser reaches, so the work is the
     * number of classes times the number of edges, and the jar's author
     * chooses both.  Measured (Fable review round 5, 2026-12-23, DirtyChai JDK
     * 27, {@code JarAnalyzer.analyze}): one class of 2,000 methods that each
     * call all 2,000 (4,000,000 edges; a 12 MB class file in a 112 KB jar)
     * costs 0.30 s a search, and with 50 classes whose initialisers call into
     * it the analysis took 14.7 s.  The 4,999 further classes a jar may hold
     * would take about 25 minutes, and a denser graph hours (by
     * multiplication, not run).  Nothing bounded it.
     *
     * <p>Why 100,000,000.  A POLICY bound, not a measured need: 5 to 8 s of
     * searching at the 53 to 75 ns an edge measured above.  Of 14 jars
     * examined in the same review (this project's ten {@code -dl} jars,
     * jgdms-platform, jgdms-lib, jgdms-jeri and asm 9.10.1) the one that
     * needs most, jgdms-jeri with 420 classes, needs 954 (counted when every
     * edge was one; a long name now adds to it, see
     * {@link #NAME_CHARACTERS_AN_EDGE}, and the 14 jars were not counted
     * again).  Not ruled by the operator; change it here if it refuses a real
     * jar.
     */
    static final long MAX_EDGES_EXAMINED = 100000000L;

    /**
     * The characters of a method's joined form that count as one more edge or
     * call ({@link #surcharge}).
     *
     * <p>Why names count.  Examining an edge looks its callee up in hash sets,
     * and a lookup compares names, so its time grows with their length; the
     * class file chooses the length, up to 65,535 bytes for each of the three
     * parts.  Counted as one each, the edges within the bound above took not
     * seconds but hours.  Measured (review of 2026-12-23, DirtyChai JDK 27,
     * {@code JarAnalyzer.analyze}, CPU time of the analysing thread): the same
     * 720,200 edges took 0.4 s where the methods' names have 16 characters and
     * 38.7 s where they have 60,016, which is 54 microseconds an edge and 90
     * minutes for the bound (by multiplication, not run).
     *
     * <p>Why 64.  A POLICY number: a method whose joined form is shorter adds
     * nothing, and one of the longest names a class file can hold counts as
     * about 3,000 edges.  Not ruled by the operator.
     */
    static final int NAME_CHARACTERS_AN_EDGE = 64;

    /** What the length of {@code key}'s names adds to the one that examining or declaring it costs. */
    static int surcharge(MethodKey key) {
        return key.length() / NAME_CHARACTERS_AN_EDGE;
    }

    /**
     * The methods and calls the classes of ONE jar may declare in all, each
     * counted as one and its {@link #surcharge}; one more and the analysis
     * fails with no verdict.
     *
     * <p>Why there is a bound.  Every method and every call of a class file is
     * entered in the call graph and read again by the passes after it, at a
     * cost that grows with the length of its names, and a class file repeats a
     * call of the same names at three bytes a time.  So the work is the number
     * of calls times the length of their names, the jar's author chooses both,
     * and no cap on the jar's size bounds their product.  Measured (same
     * review, same way): 100,000 calls of one method took 0.08 s of CPU time
     * where its owner's name has 60 characters and 1.7 s where it has 60,000,
     * before a key stopped copying its names; since then it is the comparing
     * of names that still grows.
     *
     * <p>Why 200,000,000.  A POLICY bound.  A jar within the caps of
     * {@code JarAnalyzer} inflates to 256 MB, a call takes three bytes and a
     * method eight, so it declares fewer than 90,000,000 of them; none whose
     * methods' joined forms are shorter than 128 characters is refused by this
     * bound.  Not ruled by the operator; change it here if it refuses a real
     * jar.
     */
    static final long MAX_METHODS_AND_CALLS_INDEXED = 200000000L;

    /**
     * What is left of {@link #MAX_EDGES_EXAMINED}, or of
     * {@link #MAX_METHODS_AND_CALLS_INDEXED}, for the jar under analysis.  One
     * of each per jar; not thread-safe.
     */
    static final class SearchBudget {
        private long left;
        private final String spent;

        SearchBudget(long edges) {
            this(edges, "The jar's reachability searches examined more call-graph edges than its budget");
        }

        private SearchBudget(long units, String spent) {
            this.left = units;
            this.spent = spent;
        }

        /** The budget of the methods and calls a jar's classes may declare. */
        static SearchBudget forIndexing(long methodsAndCalls) {
            return new SearchBudget(methodsAndCalls,
                    "The jar's classes declare more methods and calls than its budget");
        }

        /** @throws SearchBudgetException if fewer than {@code edges} are left */
        void spend(int edges) {
            left -= edges;
            if (left < 0) {
                throw new SearchBudgetException(spent);
            }
        }

        /** The edges not yet spent. */
        long left() {
            return left;
        }
    }

    /**
     * The reachability searches of a jar examined more call-graph edges than
     * its {@link SearchBudget}: the analysis fails and no verdict is issued
     * ({@link JarAnalyzer#analyze} reports an {@code AnalysisException}).
     */
    static final class SearchBudgetException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        SearchBudgetException(String message) {
            super(message);
        }
    }

    /**
     * The call graph without the methods that call a permission guard
     * themselves.  A sink reached in it is reached with no guard on the way,
     * whatever path the search of the whole graph kept to the same method.
     *
     * @param callGraph populated by {@link #indexClass} for all JAR classes
     * @return a new map sharing the callee sets of {@code callGraph}
     */
    static Map<MethodKey, Set<MethodKey>> withoutGuardedMethods(Map<MethodKey, Set<MethodKey>> callGraph) {
        Map<MethodKey, Set<MethodKey>> unguarded = new HashMap<MethodKey, Set<MethodKey>>(callGraph.size() * 2);
        for (Map.Entry<MethodKey, Set<MethodKey>> method : callGraph.entrySet()) {
            boolean guarded = false;
            for (MethodKey callee : method.getValue()) {
                if (BlockingSinkRegistry.isPermissionGuardKey(callee)) {
                    guarded = true;
                    break;
                }
            }
            if (!guarded) {
                unguarded.put(method.getKey(), method.getValue());
            }
        }
        return unguarded;
    }

    /**
     * Whether a hit ends the search.  A hit a jar is refused for does.  One it
     * is only INCONCLUSIVE for ({@code NATIVE_OPACITY}, {@code BLOCKING_GUARDED})
     * does not: the search used to return the first hit of any kind, so an
     * opaque native call one hop from the initialiser hid an unguarded
     * {@code Thread.sleep} two hops from it, and the jar derived INCONCLUSIVE
     * where it is NON_COMPLIANT (Fable review round 5, 2026-12-23; measured,
     * JarAnalyzerTest).  A constant added later ends the search
     * until it is named here.
     */
    private static boolean endsTheSearch(ClinitVerdict verdict) {
        return verdict != ClinitVerdict.NATIVE_OPACITY && verdict != ClinitVerdict.BLOCKING_GUARDED;
    }

    /**
     * Builds a one-time {@code owner class -> its own method keys} index over
     * {@code callGraph}, for O(1)-per-class lookup by {@link
     * #invocableSurfaceRoots(String, Map)}.
     *
     * <p><b>Exists to close a real, measured quadratic-cost gap</b>: without a
     * pre-built index, computing per-class invocable-surface roots by scanning
     * the whole shared {@code callGraph} for every class (the intended usage —
     * once per class in a JAR, to build the whole-JAR reachability guarantee
     * {@link #analyzeInvocableSurfaceReachability} documents as a MUST) is
     * O(N&middot;M) in total JAR method count: benign at small scale, measured
     * at ~2.4s for 25k methods across 5k classes, and did not complete within
     * 90s for 20k classes. A caller analysing more than one class from the
     * same {@code callGraph} <b>MUST</b> build this index once via this method
     * and reuse it, rather than calling the single-scan overload of {@link
     * #invocableSurfaceRoots(String, Map)} in a per-class loop.
     *
     * @param callGraph populated by {@link #indexClass} for all JAR classes
     * @return an index from internal binary class name to the set of method
     *         keys that class itself defines
     */
    static Map<String, Set<MethodKey>> buildOwnerIndex(
            Map<MethodKey, Set<MethodKey>> callGraph) {
        Map<String, Set<MethodKey>> index = new HashMap<String, Set<MethodKey>>();
        for (MethodKey key : callGraph.keySet()) {
            Set<MethodKey> ownedKeys = index.get(key.owner);
            if (ownedKeys == null) {
                ownedKeys = new LinkedHashSet<MethodKey>();
                index.put(key.owner, ownedKeys);
            }
            ownedKeys.add(key);
        }
        return index;
    }

    /**
     * Returns the set of method keys that
     * constitute {@code rootClass}'s own invocable surface: <em>every</em>
     * method the class defines — its {@code <clinit>}, every constructor, and
     * every declared method regardless of access modifier.
     *
     * <p>The whole surface (not merely {@code public}/interface methods) is
     * returned deliberately, on fail-secure grounds: for a downloaded proxy the
     * attacker controls the class's own bytecode, so a dangerous call reachable
     * only from a {@code private} method — e.g. one invoked reflectively from a
     * public method, a hop the call graph cannot follow — must still be rooted.
     * Rooting at the whole surface is a strict superset of any narrower entry
     * set, so it can only ever find <em>more</em> reachable sinks, never fewer.
     *
     * <p><b>O(1) lookup — pass a pre-built {@link #buildOwnerIndex} result, not
     * the raw {@code callGraph}, when analysing more than one class.</b> See
     * {@link #invocableSurfaceRoots(String, Map)} for the single-scan overload
     * this replaces for repeated/per-class use, and {@link #buildOwnerIndex}
     * for why the single-scan overload is unsafe to call in a per-class loop.
     *
     * @param rootClass  the internal binary class name whose surface to collect
     * @param ownerIndex the result of {@link #buildOwnerIndex} over the same
     *                   call graph
     * @return the (possibly empty) set of method keys owned by {@code rootClass}
     */
    static Set<MethodKey> invocableSurfaceRootsIndexed(
            String rootClass, Map<String, Set<MethodKey>> ownerIndex) {
        Set<MethodKey> owned = ownerIndex.get(rootClass);
        return owned != null ? owned : Collections.<MethodKey>emptySet();
    }

    /**
     * Single-scan convenience overload: builds a fresh {@link #buildOwnerIndex}
     * and immediately discards it. <b>Safe for a single, one-off lookup only —
     * do not call this in a per-class loop over one JAR</b>; each call is
     * O(N) in total {@code callGraph} size, so a per-class loop over M classes
     * is O(N&middot;M), a real, measured DoS-shaped cost (see {@link
     * #buildOwnerIndex} for the measured numbers). Callers analysing more than
     * one class from the same {@code callGraph} must call {@link
     * #buildOwnerIndex} once and use {@link #invocableSurfaceRootsIndexed}
     * instead.
     *
     * @param rootClass the internal binary class name whose surface to collect
     * @param callGraph populated by {@link #indexClass} for all JAR classes
     * @return the (possibly empty) set of method keys owned by {@code rootClass}
     */
    static Set<MethodKey> invocableSurfaceRoots(
            String rootClass, Map<MethodKey, Set<MethodKey>> callGraph) {
        return invocableSurfaceRootsIndexed(rootClass, buildOwnerIndex(callGraph));
    }

    /**
     * Convenience entry point that runs {@link #analyzeReachability} rooted at
     * {@code rootClass}'s entire {@linkplain #invocableSurfaceRoots invocable
     * surface}.  This is the generalization T2 exists to provide: the same
     * registry-driven, allowlist-based, fail-secure BFS the {@code <clinit>}
     * check uses, but covering a downloaded proxy's whole constructible /
     * invocable surface rather than static initialization alone.
     *
     * <p><b>Hard precondition for any caller analyzing a multi-class artifact
     * (e.g. a downloaded proxy JAR): rooting a single class's surface only
     * catches a dangerous call reachable via an ordinary, non-reflective
     * invocation edge into another class.</b> A call reached via reflection
     * ({@code Method.invoke}) or a {@code MethodHandle} into a
     * <em>different</em> class — a helper class the entry class delegates to,
     * or a compiler-generated anonymous/inner class — is opaque to this BFS
     * the same way any reflective edge is, and evades detection when only the
     * entry class's own surface is rooted, even though the target method is
     * itself a definite sink and would be caught immediately if analysed on
     * its own. Rooting a single class's surface closes reflection laundering
     * only for calls that land back inside that same class; it does not, by
     * itself, close it for the JAR as a whole.
     *
     * <p>A caller that needs the whole-JAR guarantee (e.g. deciding whether a
     * downloaded proxy is safe to load) <b>MUST</b> compute the union of
     * {@link #invocableSurfaceRoots} for <em>every</em> class in the JAR and
     * pass that whole set to {@link #analyzeReachability} directly (or
     * equivalently call this method once per class and treat any non-CLEAN
     * result as disqualifying) — never analyse only the proxy's own entry
     * class in isolation and treat a CLEAN result as covering the JAR.
     *
     * @param rootClass  the internal binary class name whose surface to analyse
     * @param callGraph  populated by {@link #indexClass} for all JAR classes
     * @param isNativeMap populated by {@link #indexClass} for all JAR classes
     * @param maxDepth   maximum BFS depth
     * @param policy     the sink policy (e.g. {@link #BLOCKING_SINK_POLICY}, or
     *                   a future timing / lock-contention policy)
     * @return the reachability verdict and path; {@code CLEAN} if the class
     *         defines no methods or none reach a sink within {@code maxDepth}
     */
    static ClinitAnalysisResult analyzeInvocableSurfaceReachability(
            String rootClass,
            Map<MethodKey, Set<MethodKey>> callGraph,
            Map<MethodKey, Boolean> isNativeMap,
            int maxDepth,
            SinkPolicy policy) {
        return analyzeReachability(
                invocableSurfaceRoots(rootClass, callGraph),
                callGraph, isNativeMap, maxDepth, policy);
    }

    /**
     * Same as {@link #analyzeInvocableSurfaceReachability}, but takes a
     * pre-built {@link #buildOwnerIndex} result instead of scanning the whole
     * {@code callGraph} for {@code rootClass}'s surface on every call. <b>This
     * is the overload a per-class loop over one JAR must use</b> — build the
     * index once via {@link #buildOwnerIndex}, then call this once per class;
     * see {@link #buildOwnerIndex}'s javadoc for the measured quadratic cost
     * of doing this via the single-scan {@link
     * #analyzeInvocableSurfaceReachability} overload instead.
     *
     * @param rootClass  the internal binary class name whose surface to analyse
     * @param ownerIndex the result of {@link #buildOwnerIndex} over {@code callGraph}
     * @param callGraph  populated by {@link #indexClass} for all JAR classes
     * @param isNativeMap populated by {@link #indexClass} for all JAR classes
     * @param maxDepth   maximum BFS depth
     * @param policy     the sink policy (e.g. {@link #BLOCKING_SINK_POLICY}, or
     *                   a future timing / lock-contention policy)
     * @return the reachability verdict and path; {@code CLEAN} if the class
     *         defines no methods or none reach a sink within {@code maxDepth}
     */
    static ClinitAnalysisResult analyzeInvocableSurfaceReachabilityIndexed(
            String rootClass,
            Map<String, Set<MethodKey>> ownerIndex,
            Map<MethodKey, Set<MethodKey>> callGraph,
            Map<MethodKey, Boolean> isNativeMap,
            int maxDepth,
            SinkPolicy policy) {
        return analyzeReachability(
                invocableSurfaceRootsIndexed(rootClass, ownerIndex),
                callGraph, isNativeMap, maxDepth, policy);
    }

    /**
     * Generalized, multi-source reachability BFS — the keystone T2 primitive.
     * Performs a breadth-first traversal of {@code callGraph} seeded at
     * <em>every</em> method key in {@code rootMethodKeys} simultaneously (all at
     * depth 0), up to {@code maxDepth} hops, and returns the shortest-path hit
     * against {@code policy}, or {@code CLEAN} if none is reachable.
     *
     * <p>Root selection is a real parameter here (not hardcoded to
     * {@code <clinit>}): callers pass a single method, a class's whole invocable
     * surface, or any arbitrary set.  Because the traversal shares one
     * {@code visited} set across all roots, seeding many roots is no more
     * expensive in the worst case than seeding one — total work stays
     * O(V + E) over the reachable sub-graph, independent of the root count.
     *
     * <p><strong>Fail-secure posture (unchanged from the {@code <clinit>}
     * version):</strong> any reachable native method not affirmed safe by
     * {@code policy.isSafeNative} yields {@link ClinitVerdict#NATIVE_OPACITY};
     * this default-deny is applied to the roots themselves as well as their
     * transitive callees, so a downloaded class's own unregistered native
     * method — which has no body and therefore no out-edges for a callee-only
     * scan to discover — is still caught when it is a root.
     *
     * <p>Each node records its parent once, at first-visit, and a path is built
     * only for a hit that is returned or is the first weaker one, so this is
     * O(V + E) in memory and, the guard question being answered once a node, in
     * time: the budget counts edges, and no work per hit grows with them.
     *
     * @param rootMethodKeys the method keys to seed the BFS from; keys not
     *                       present in {@code callGraph} are ignored, and an
     *                       empty/all-absent set yields {@code CLEAN}
     * @param callGraph      populated by {@link #indexClass} for all JAR classes
     * @param isNativeMap    populated by {@link #indexClass} for all JAR classes
     * @param maxDepth       maximum BFS depth; defensively clamped to
     *                       {@link AnalysisRequest#MAX_MAX_BFS_DEPTH}
     * @param policy         the sink policy (never {@code null})
     * @return the reachability verdict and the shortest root-to-sink path
     */
    static ClinitAnalysisResult analyzeReachability(
            Collection<MethodKey> rootMethodKeys,
            Map<MethodKey, Set<MethodKey>> callGraph,
            Map<MethodKey, Boolean> isNativeMap,
            int maxDepth,
            SinkPolicy policy) {
        return analyzeReachability(rootMethodKeys, callGraph, isNativeMap, maxDepth, policy, null);
    }

    /**
     * As {@link #analyzeReachability(Collection, Map, Map, int, SinkPolicy)},
     * spending {@code budget} for every edge examined.  The hit returned is
     * the first one that {@linkplain #endsTheSearch ends the search}; if there
     * is none, the first hit of any kind; if there is none, {@code CLEAN}.
     *
     * @param budget the budget of the jar under analysis, or {@code null}
     * @throws SearchBudgetException if the budget is spent
     */
    static ClinitAnalysisResult analyzeReachability(
            Collection<MethodKey> rootMethodKeys,
            Map<MethodKey, Set<MethodKey>> callGraph,
            Map<MethodKey, Boolean> isNativeMap,
            int maxDepth,
            SinkPolicy policy,
            SearchBudget budget) {

        // Defensive depth clamp: JarAnalyzer already validates maxDepth via
        // AnalysisRequest, but a future consumer of this primitive might not,
        // and an unbounded depth over a whole invocable surface is a DoS vector
        // in its own right.  Never widen past the platform ceiling.
        if (maxDepth > AnalysisRequest.MAX_MAX_BFS_DEPTH) {
            maxDepth = AnalysisRequest.MAX_MAX_BFS_DEPTH;
        }

        // Retain only roots that actually exist in the call graph, preserving
        // encounter order for deterministic shortest-path selection when equal-
        // length paths exist from different roots.
        Set<MethodKey> roots = new LinkedHashSet<MethodKey>();
        for (MethodKey r : rootMethodKeys) {
            if (r != null && callGraph.containsKey(r)) {
                roots.add(r);
            }
        }
        if (roots.isEmpty()) {
            return new ClinitAnalysisResult(ClinitVerdict.CLEAN,
                    Collections.<String>emptyList());
        }

        // BFS with parent pointers (see method javadoc for the memory rationale).
        Set<MethodKey> visited           = new HashSet<MethodKey>();
        Map<MethodKey, MethodKey> parent = new HashMap<MethodKey, MethodKey>();
        Deque<BfsNode> queue       = new ArrayDeque<BfsNode>();

        // Seed all roots at depth 0.  Evaluate each root as a potential hit
        // first (fail-secure: a root that is itself an unregistered native must
        // not be skipped just because it has no out-edges to walk).
        // The first hit that does not end the search (see endsTheSearch).  A
        // sink or an opaque native method has nothing to follow, so the node
        // of such a hit is not expanded.
        ClinitAnalysisResult weaker = null;
        for (MethodKey root : roots) {
            visited.add(root);
            ClinitVerdict rootHit = evaluateNode(root, null, callGraph, isNativeMap, policy);
            if (rootHit != null) {
                if (endsTheSearch(rootHit)) return found(rootHit, root, roots, parent);
                if (weaker == null) weaker = found(rootHit, root, roots, parent);
                continue;
            }
            queue.add(new BfsNode(root, 0, null));
        }

        while (!queue.isEmpty()) {
            BfsNode current = queue.poll();
            if (current.depth > maxDepth) continue;

            Set<MethodKey> callees = callGraph.get(current.key);
            if (callees == null) continue;
            if (budget != null) budget.spend(callees.size());

            for (MethodKey callee : callees) {
                // Before the lookup, whose cost it is (see NAME_CHARACTERS_AN_EDGE).
                if (budget != null) budget.spend(surcharge(callee));
                if (visited.contains(callee)) continue;
                visited.add(callee);
                // Record the parent at first-visit time — even for callees
                // that are never enqueued below (depth boundary reached, or
                // no callGraph entry of their own).  A sink can be such a
                // leaf, and it must still have its parent recorded so the
                // path can be reconstructed if it turns out to be the hit.
                parent.put(callee, current.key);

                ClinitVerdict hit = evaluateNode(callee, current, callGraph, isNativeMap, policy);
                if (hit != null) {
                    if (endsTheSearch(hit)) return found(hit, callee, roots, parent);
                    if (weaker == null) weaker = found(hit, callee, roots, parent);
                    continue;
                }

                // Continue BFS if callee has its own call graph entry.  The
                // depth boundary is preserved exactly as before: a node AT
                // maxDepth still has its callees checked for sink/native
                // status above, it is just not enqueued for further
                // expansion beyond that.
                if (callGraph.containsKey(callee) && current.depth < maxDepth) {
                    queue.add(new BfsNode(callee, current.depth + 1, current));
                }
            }
        }

        if (weaker != null) {
            return weaker;
        }
        return new ClinitAnalysisResult(ClinitVerdict.CLEAN,
                Collections.<String>emptyList());
    }

    /**
     * Evaluates a single already-visited node {@code key} against
     * {@code policy}: the verdict if the node is a terminal sink or an
     * unregistered (opaque) native method, otherwise {@code null}.
     *
     * @param from the node {@code key} was reached from, or {@code null} for a root
     */
    private static ClinitVerdict evaluateNode(
            MethodKey key,
            BfsNode from,
            Map<MethodKey, Set<MethodKey>> callGraph,
            Map<MethodKey, Boolean> isNativeMap,
            SinkPolicy policy) {

        // Terminal sink?  The policy decides the verdict (e.g. BLOCKING vs
        // BLOCKING_GUARDED for the default blocking policy).
        if (policy.isSink(key.owner, key.name, key.descriptor)) {
            return policy.sinkVerdict(key, from != null && from.guardOnPath(callGraph));
        }

        // Unregistered native — fail-secure default-deny.
        Boolean isNative = isNativeMap.get(key);
        if (Boolean.TRUE.equals(isNative)
                && !policy.isSafeNative(key.owner, key.name, key.descriptor)) {
            return ClinitVerdict.NATIVE_OPACITY;
        }

        return null;
    }

    /** The result for a hit, with the path to it. */
    private static ClinitAnalysisResult found(ClinitVerdict verdict,
                                              MethodKey hit,
                                              Set<MethodKey> roots,
                                              Map<MethodKey, MethodKey> parent) {
        return new ClinitAnalysisResult(verdict, joined(reconstructPath(hit, roots, parent)));
    }

    /**
     * Reconstructs the root-to-{@code sink} path by walking the
     * {@code parent} pointers backward from {@code sink} and reversing the
     * result.  Produces exactly the same sequence the old full-path-copy BFS
     * built: {@code [root, ..., sink]}.
     *
     * <p>Termination is explicit — the walk stops the moment it reaches any
     * seeded {@code root} (roots never have a {@code parent} entry of their own)
     * rather than relying on {@code parent.get(...)} incidentally returning
     * {@code null}, so the loop cannot spin forever even if the map were ever
     * mutated unexpectedly.  For a single-root ({@code <clinit>}) traversal this
     * is byte-for-byte the prior behaviour.
     *
     * @param sink   the node the path must end at (a blocking sink or
     *               native-opaque callee); may itself be a root (path of one)
     * @param roots  the seeded root set the path must start at
     * @param parent child → parent map, populated once per node at first-visit
     * @return the path from the reaching root to {@code sink}, inclusive
     */
    private static List<MethodKey> reconstructPath(MethodKey sink,
                                                   Set<MethodKey> roots,
                                                   Map<MethodKey, MethodKey> parent) {
        List<MethodKey> path = new ArrayList<MethodKey>();
        MethodKey cur = sink;
        while (cur != null) {
            path.add(cur);
            if (roots.contains(cur)) {
                break; // reached a seeded root — stop explicitly
            }
            cur = parent.get(cur);
        }
        Collections.reverse(path);
        return path;
    }

    /** A path as results and reports give it. */
    private static List<String> joined(List<MethodKey> path) {
        List<String> out = new ArrayList<String>(path.size());
        for (MethodKey method : path) {
            out.add(method.toString());
        }
        return out;
    }

    // -------------------------------------------------------------------------
    // Cycle detection — separate pass
    // -------------------------------------------------------------------------

    /**
     * Detects circular {@code <clinit>} dependency cycles across all classes
     * in the JAR.  Returns the set of class names that participate in at least
     * one cycle.
     *
     * <p>Two classes A and B form a cycle when A's {@code <clinit>} (directly
     * or indirectly) calls a method on B that triggers B's {@code <clinit>},
     * and B's {@code <clinit>} similarly depends on A.
     *
     * <p>Implementation: builds a directed graph from each class's
     * {@code <clinit>} to the <em>owners</em> of all methods it calls (since
     * referencing a class's member triggers that class's {@code <clinit>}).
     * Then uses Tarjan's SCC algorithm to find SCCs of size ≥ 2.
     *
     * @param callGraph populated by repeated calls to {@link #indexClass}
     * @return set of internal class names that are members of a cycle;
     *         empty if no cycles exist
     */
    static Set<String> detectClinitCycles(Map<MethodKey, Set<MethodKey>> callGraph) {
        // Build class-level dependency graph from <clinit> entries.
        // Nodes = internal class names.
        // Edge A → B if A's <clinit> calls any method owned by B
        //   and B has a <clinit> (to avoid spurious edges to e.g. java.lang.*)
        Map<String, Set<String>> classDeps = new HashMap<String, Set<String>>();
        for (Map.Entry<MethodKey, Set<MethodKey>> entry : callGraph.entrySet()) {
            if (!entry.getKey().isInitialiser()) continue;

            String fromClass = entry.getKey().owner;
            Set<String> deps = new HashSet<String>();
            classDeps.put(fromClass, deps);

            for (MethodKey callee : entry.getValue()) {
                String toClass = callee.owner;
                if (!toClass.equals(fromClass)
                        && callGraph.containsKey(MethodKey.initialiser(toClass))) {
                    deps.add(toClass);
                }
            }
        }

        // Tarjan's SCC
        TarjanScc tarjan = new TarjanScc(classDeps);
        return tarjan.findCyclicNodes();
    }

    // -------------------------------------------------------------------------
    // Result holder
    // -------------------------------------------------------------------------

    /** Simple result holder returned by {@link #analyzeClinitReachability}. */
    static final class ClinitAnalysisResult {
        final ClinitVerdict verdict;
        /** Path to the blocking sink, or the single native-opaque callee. */
        final List<String>  callPath;

        ClinitAnalysisResult(ClinitVerdict verdict, List<String> callPath) {
            this.verdict  = verdict;
            this.callPath = callPath;
        }
    }

    // -------------------------------------------------------------------------
    // BFS node
    // -------------------------------------------------------------------------

    private static final class BfsNode {
        final MethodKey key;
        final int       depth;
        private final BfsNode from;
        private Boolean       guarded;

        BfsNode(MethodKey key, int depth, BfsNode from) {
            this.key   = key;
            this.depth = depth;
            this.from  = from;
        }

        /**
         * Whether a method on the path from the root to this one, both
         * included, calls a permission guard: a {@code SecurityManager}
         * {@code check*} method or {@code AccessController.checkPermission}.
         *
         * <p>A conservative <em>sibling-call</em> heuristic: a sink reached
         * through a method that also calls a guard counts as guarded whichever
         * call comes first, which a call graph cannot tell.
         *
         * <p>Asked once a node and kept, so the methods on a path are not read
         * again for every sink below them.
         */
        boolean guardOnPath(Map<MethodKey, Set<MethodKey>> callGraph) {
            if (guarded == null) {
                guarded = Boolean.valueOf((from != null && from.guardOnPath(callGraph))
                        || callsGuard(callGraph.get(key)));
            }
            return guarded.booleanValue();
        }

        private static boolean callsGuard(Set<MethodKey> callees) {
            if (callees != null) {
                for (MethodKey callee : callees) {
                    if (BlockingSinkRegistry.isPermissionGuardKey(callee)) {
                        return true;
                    }
                }
            }
            return false;
        }
    }

    // -------------------------------------------------------------------------
    // ASM ClassVisitor: indexes a single class's call graph
    // -------------------------------------------------------------------------

    private static final class ClinitIndexVisitor extends ClassVisitor {

        private final Map<MethodKey, Set<MethodKey>> callGraph;
        private final Map<MethodKey, Boolean>     isNativeMap;
        private final String[]                 clinitOwner;
        private String                         className;

        /**
         * Method keys this visitor has added to {@code callGraph} (and
         * possibly {@code isNativeMap}) so far.  If parsing this class fails
         * partway through, {@link #purgePartialState} removes exactly these
         * keys so no half-recorded state for this class survives.
         */
        private final Set<MethodKey> addedMethodKeys = new HashSet<MethodKey>();

        /** What the jar's classes may still declare, or {@code null}. */
        private final SearchBudget budget;

        ClinitIndexVisitor(Map<MethodKey, Set<MethodKey>> callGraph,
                           Map<MethodKey, Boolean> isNativeMap,
                           String[] clinitOwner,
                           SearchBudget budget) {
            super(ASM_API);
            this.callGraph   = callGraph;
            this.isNativeMap = isNativeMap;
            this.clinitOwner = clinitOwner;
            this.budget      = budget;
        }

        @Override
        public void visit(int version, int access, String name, String signature,
                          String superName, String[] interfaces) {
            this.className = name;
            if (clinitOwner != null && clinitOwner.length > 0) {
                clinitOwner[0] = name;
            }
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor,
                                         String signature, String[] exceptions) {
            MethodKey methodKey = new MethodKey(className, name, descriptor);
            if (budget != null) budget.spend(1 + surcharge(methodKey));

            // Track native methods
            if ((access & Opcodes.ACC_NATIVE) != 0) {
                isNativeMap.put(methodKey, Boolean.TRUE);
            }

            // Only index methods that have a body (i.e. not abstract/native stubs)
            // However we still need to record calls from ALL methods so that
            // BFS can follow them.  We index every method here.
            Set<MethodKey> callees = new HashSet<MethodKey>();
            callGraph.put(methodKey, callees);
            addedMethodKeys.add(methodKey);

            return new MethodCallIndexer(ASM_API, callees, budget);
        }
    }

    // -------------------------------------------------------------------------
    // ASM MethodVisitor: records call sites
    // -------------------------------------------------------------------------

    private static final class MethodCallIndexer extends MethodVisitor {

        private final Set<MethodKey> callees;
        private final SearchBudget budget;

        MethodCallIndexer(int api, Set<MethodKey> callees, SearchBudget budget) {
            super(api);
            this.callees = callees;
            this.budget = budget;
        }

        /** Every call is paid for, a repeated one too: it is looked up before it is known to be one. */
        private void call(MethodKey callee) {
            if (budget != null) budget.spend(1 + surcharge(callee));
            callees.add(callee);
        }

        @Override
        public void visitMethodInsn(int opcode, String owner, String name,
                                     String descriptor, boolean isInterface) {
            call(new MethodKey(owner, name, descriptor));
        }

        /**
         * Models the class-initialization edge created by a static-field
         * reference.  A {@code GETSTATIC} or {@code PUTSTATIC} instruction
         * triggers the owner class's {@code <clinit>} (JVMS §5.5), so we add a
         * synthetic callee edge to {@code owner + "/<clinit>/()V"}.  This lets
         * the BFS reachability scan and the cycle detector follow a blocking
         * {@code <clinit>} reached purely through a static-field reference chain
         * into another JAR class.
         *
         * <p>Instance-field instructions ({@code GETFIELD}/{@code PUTFIELD}) do
         * not trigger initialization on their own and are intentionally left
         * unmodeled.
         */
        @Override
        public void visitFieldInsn(int opcode, String owner, String name,
                                   String descriptor) {
            if (opcode == Opcodes.GETSTATIC || opcode == Opcodes.PUTSTATIC) {
                call(MethodKey.initialiser(owner));
            }
        }
    }

    // -------------------------------------------------------------------------
    // Tarjan's SCC algorithm (iterative, to avoid stack overflow)
    // -------------------------------------------------------------------------

    private static final class TarjanScc {

        private final Map<String, Set<String>> graph;
        private final Map<String, Integer>     index  = new HashMap<String, Integer>();
        private final Map<String, Integer>     lowlink = new HashMap<String, Integer>();
        private final Map<String, Boolean>     onStack = new HashMap<String, Boolean>();
        private final Deque<String>            stack   = new ArrayDeque<String>();
        private int                            nextIndex = 0;
        private final Set<String>              cyclicNodes = new LinkedHashSet<String>();

        TarjanScc(Map<String, Set<String>> graph) {
            this.graph = graph;
        }

        Set<String> findCyclicNodes() {
            for (String node : graph.keySet()) {
                if (!index.containsKey(node)) {
                    strongConnect(node);
                }
            }
            return Collections.unmodifiableSet(cyclicNodes);
        }

        private void strongConnect(String startNode) {
            // Iterative Tarjan's using an explicit call stack to avoid
            // Java stack overflow on deep graphs.
            Deque<Frame> callStack = new ArrayDeque<Frame>();
            callStack.push(new Frame(startNode, new ArrayList<String>(
                    graph.containsKey(startNode)
                    ? graph.get(startNode)
                    : Collections.<String>emptySet())));

            index.put(startNode, nextIndex);
            lowlink.put(startNode, nextIndex);
            nextIndex++;
            stack.push(startNode);
            onStack.put(startNode, Boolean.TRUE);

            while (!callStack.isEmpty()) {
                Frame frame = callStack.peek();
                String v = frame.node;

                if (frame.hasNext()) {
                    String w = frame.next();
                    if (!index.containsKey(w)) {
                        // Recurse on w
                        index.put(w, nextIndex);
                        lowlink.put(w, nextIndex);
                        nextIndex++;
                        stack.push(w);
                        onStack.put(w, Boolean.TRUE);
                        callStack.push(new Frame(w, new ArrayList<String>(
                                graph.containsKey(w)
                                ? graph.get(w)
                                : Collections.<String>emptySet())));
                    } else if (Boolean.TRUE.equals(onStack.get(w))) {
                        int wIdx = index.get(w);
                        int vLow = lowlink.get(v);
                        if (wIdx < vLow) lowlink.put(v, wIdx);
                    }
                } else {
                    // Done with v's children
                    callStack.pop();
                    if (!callStack.isEmpty()) {
                        String parent = callStack.peek().node;
                        int vLow    = lowlink.get(v);
                        int parLow  = lowlink.get(parent);
                        if (vLow < parLow) lowlink.put(parent, vLow);
                    }
                    // Check if v is root of an SCC
                    if (lowlink.get(v).equals(index.get(v))) {
                        List<String> scc = new ArrayList<String>();
                        String w;
                        do {
                            w = stack.pop();
                            onStack.put(w, Boolean.FALSE);
                            scc.add(w);
                        } while (!w.equals(v));
                        if (scc.size() >= 2) {
                            cyclicNodes.addAll(scc);
                        }
                    }
                }
            }
        }

        private static final class Frame {
            final String       node;
            final List<String> children;
            int                pos = 0;

            Frame(String node, List<String> children) {
                this.node     = node;
                this.children = children;
            }

            boolean hasNext() { return pos < children.size(); }
            String  next()    { return children.get(pos++); }
        }
    }
}
