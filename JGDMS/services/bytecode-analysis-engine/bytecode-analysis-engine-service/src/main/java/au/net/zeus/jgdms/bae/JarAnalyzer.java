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

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.AccessController;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.PrivilegedActionException;
import java.security.PrivilegedExceptionAction;
import java.security.Signature;
import java.security.SignatureException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.apache.river.api.net.PrivateJarCopy;
import au.net.zeus.jgdms.api.codebase.AnalysisException;
import au.net.zeus.jgdms.api.codebase.AnalysisRequest;
import au.net.zeus.jgdms.api.codebase.AtomicSerialVerdict;
import au.net.zeus.jgdms.api.codebase.ClassAnalysisResult;
import au.net.zeus.jgdms.api.codebase.ClinitVerdict;
import au.net.zeus.jgdms.api.codebase.ConstrainableProxyVerdict;
import au.net.zeus.jgdms.api.codebase.JarAnalysisReport;

/**
 * Coordinates the two-phase analysis of a JAR file using ASM bytecode visitors.
 *
 * <h2>Phase 1 — Indexing</h2>
 * <p>Every {@code .class} entry in the JAR is parsed using
 * {@link ClinitBlockingVisitor#indexClass} to build a shared call-graph map.
 * Classes that ASM cannot parse are recorded as parse failures; they will
 * receive a fail-secure verdict of {@link ClinitVerdict#BLOCKING} +
 * {@link AtomicSerialVerdict#MISSING_CONSTRUCTOR}.
 * The optional {@code META-INF/PERMISSIONS.LIST} entry is also read during
 * this phase; its non-blank, non-comment lines are collected and included in
 * the {@link JarAnalysisReport} as {@link JarAnalysisReport#getDeclaredPermissions()
 * declared permissions}.
 *
 * <h2>Phase 2 — Analysis</h2>
 * <p>For each class:
 * <ol>
 *   <li>{@link ClinitBlockingVisitor#analyzeClinitReachability} performs a
 *       BFS from the class's {@code <clinit>} up to
 *       {@link AnalysisRequest#getMaxBfsDepth()} hops, looking for blocking
 *       sinks or unregistered native calls.</li>
 *   <li>{@link AtomicSerialComplianceVisitor#analyze} checks the class for
 *       {@code @AtomicSerial} protocol compliance.</li>
 *   <li>{@link ConstrainableProxyComplianceVisitor#verdict} resolves the
 *       constrainable-smart-proxy contract for the class against a whole-JAR
 *       facts map ({@link ConstrainableProxyComplianceVisitor#extract extracted}
 *       once up front), catching non-constrainable proxies and silent
 *       {@code setConstraints} downgrades.</li>
 * </ol>
 * <p>After per-class analysis, {@link ClinitBlockingVisitor#detectClinitCycles}
 * is run once to find circular {@code <clinit>} dependency cycles; cycle
 * participants have their verdict upgraded to {@link ClinitVerdict#CYCLE}.
 *
 * <h2>Signing</h2>
 * <p>The assembled {@link JarAnalysisReport} is signed with the engine's
 * private key before being returned.
 *
 * @see ClinitBlockingVisitor
 * @see AtomicSerialComplianceVisitor
 * @see BlockingSinkRegistry
 * @since 3.1.1
 * @author Peter Firmstone
 * @author GitHub Copilot
 */
final class JarAnalyzer {

    private static final Logger logger =
            Logger.getLogger(JarAnalyzer.class.getName());

    /**
     * Non-empty placeholder signature used only to build the intermediate
     * {@link JarAnalysisReport} whose {@link JarAnalysisReport#canonicalBytes()}
     * is signed.  The signature field is excluded from the canonical form, so
     * its value never affects the signed/verified bytes.
     */
    private static final byte[] PLACEHOLDER_SIGNATURE = new byte[]{ 0 };

    /**
     * Decompression-bomb guard: maximum uncompressed size of any single ZIP
     * entry.  Checked incrementally as bytes are read (every
     * {@value #READ_CHUNK_SIZE}-byte chunk), so an oversized entry aborts
     * mid-inflate rather than after fully inflating past the cap.  Applies to
     * every entry — including ones whose content is discarded (see
     * {@link #drainEntry}) — so a huge-compression-ratio entry that is not a
     * {@code .class} file cannot be used as an unbounded-CPU-time bypass.
     */
    private static final long MAX_ENTRY_UNCOMPRESSED_SIZE = 64L * 1024 * 1024;

    /**
     * Decompression-bomb guard: maximum aggregate uncompressed size across
     * every entry read or drained during one {@link #analyze} call.  Unlike
     * {@link #MAX_ENTRY_UNCOMPRESSED_SIZE}, this is a running total for the
     * whole JAR, so many entries individually under the per-entry cap cannot
     * be combined to exhaust memory/CPU.
     */
    private static final long MAX_TOTAL_INFLATED_SIZE = 256L * 1024 * 1024;

    /** Cap on the total number of ZIP entries (of any kind) processed per JAR. */
    private static final int MAX_ENTRIES = 10_000;

    /** Cap on the number of {@code .class} entries processed per JAR. */
    private static final int MAX_CLASS_ENTRIES = 5_000;

    /**
     * Read-buffer size, and the granularity at which the decompression caps
     * above are checked (every chunk read, not after fully inflating an
     * entry).
     */
    private static final int READ_CHUNK_SIZE = 8192;

    private final PrivateKey enginePrivateKey;
    private final String     sigAlgorithm;
    final long               maxEdgesExamined;
    final long               maxMethodsAndCallsIndexed;

    /** The {@code PERMISSIONS.LIST} lines of one jar that are logged as the reason it is not confirmed. */
    static final int MAX_LINE_WARNINGS = 5;

    /**
     * Creates a new {@code JarAnalyzer}.
     *
     * @param enginePrivateKey the engine's private key for signing reports;
     *                         must be non-null
     * @param sigAlgorithm     JCA standard name of the signature algorithm
     *                         (e.g. {@code "SHA256withRSA"}); must be non-null
     */
    JarAnalyzer(PrivateKey enginePrivateKey, String sigAlgorithm) {
        this(enginePrivateKey, sigAlgorithm, ClinitBlockingVisitor.MAX_EDGES_EXAMINED);
    }

    /**
     * As the two-argument constructor, with the call-graph edges the
     * reachability searches of one jar may examine
     * ({@link ClinitBlockingVisitor#MAX_EDGES_EXAMINED} says why there is a
     * bound); a test gives a small one.
     */
    JarAnalyzer(PrivateKey enginePrivateKey, String sigAlgorithm, long maxEdgesExamined) {
        this(enginePrivateKey, sigAlgorithm, maxEdgesExamined,
                ClinitBlockingVisitor.MAX_METHODS_AND_CALLS_INDEXED);
    }

    /**
     * As the three-argument constructor, with the methods and calls the
     * classes of one jar may declare
     * ({@link ClinitBlockingVisitor#MAX_METHODS_AND_CALLS_INDEXED} says why
     * there is a bound); a test gives a small one.
     */
    JarAnalyzer(PrivateKey enginePrivateKey, String sigAlgorithm, long maxEdgesExamined,
                long maxMethodsAndCallsIndexed) {
        if (enginePrivateKey == null) throw new NullPointerException("enginePrivateKey");
        if (sigAlgorithm == null)     throw new NullPointerException("sigAlgorithm");
        this.enginePrivateKey = enginePrivateKey;
        this.sigAlgorithm     = sigAlgorithm;
        this.maxEdgesExamined = maxEdgesExamined;
        this.maxMethodsAndCallsIndexed = maxMethodsAndCallsIndexed;
    }

    // -------------------------------------------------------------------------
    // Main entry point
    // -------------------------------------------------------------------------

    /**
     * Analyses the JAR described by {@code request} and returns a signed
     * {@link JarAnalysisReport}.
     *
     * @param request the analysis request; must be non-null
     * @return the signed report; never {@code null}
     * @throws AnalysisException if the JAR bytes cannot be parsed, if no
     *                           class entries are found, or if signing fails
     */
    JarAnalysisReport analyze(AnalysisRequest request) throws AnalysisException {
        if (request == null) throw new NullPointerException("request");

        byte[] jarBytes    = request.getJarBytes();
        String contentHash = request.getContentHash();
        int    maxDepth    = request.getMaxBfsDepth();

        // ---- Phase 1: Index all class bytes ---------------------------------
        // callGraph:   method → the calls it makes
        // isNativeMap: method → true  (only for native methods)
        // rawClasses:  className → raw class bytes (for Phase 2 AtomicSerial check)
        // parseFailures: set of className strings that ASM could not parse
        // permissionLines: lines from META-INF/PERMISSIONS.LIST (if present)

        Map<MethodKey, Set<MethodKey>> callGraph = new HashMap<MethodKey, Set<MethodKey>>();
        Map<MethodKey, Boolean> isNativeMap = new HashMap<MethodKey, Boolean>();
        Map<String, byte[]>      rawClasses   = new LinkedHashMap<String, byte[]>();
        Set<String>              parseFailures = new HashSet<String>();
        List<String>             permissionLines = new ArrayList<String>();
        // One for the whole jar: what its classes may still declare.
        ClinitBlockingVisitor.SearchBudget indexBudget =
                ClinitBlockingVisitor.SearchBudget.forIndexing(maxMethodsAndCallsIndexed);

        // NOTE on decompression-cap enforcement: once ANY cap below is
        // exceeded the whole JAR is abandoned by throwing, which propagates
        // out through the catch blocks below to an AnalysisException — the
        // same fail-secure, whole-JAR-rejection outcome already used for an
        // unreadable JAR.  (When this loop read a ZipInputStream, looping on
        // after a cap would also have let its closeEntry() inflate the rest
        // of the abandoned entry unchecked.)
        //
        // WHICH ENTRIES ARE ANALYSED (Fable review 2026-12-14).  The client's
        // class loader opens a verified jar with java.util.jar.JarFile, which
        // reads the CENTRAL DIRECTORY at the end of the file.  Until that
        // review this loop read the jar with ZipInputStream, which walks the
        // local headers from the start of the file and stops at the first
        // thing that is not one.  The two views of one byte array can differ:
        // a jar of benign classes with a second jar appended is "the benign
        // classes" to ZipInputStream and "the appended jar" to JarFile, so the
        // appended classes were loaded on a COMPLIANT verdict that never saw
        // them.  The jar is therefore read here through the same central
        // directory the loader uses, which needs a file: java.util.zip.ZipFile
        // has no in-memory form.
        try {
            final PrivateJarCopy copy = createCopy(jarBytes);
            try {
                ZipFile zip = copy.jarFile();
                CapCounters counters = new CapCounters();
                Set<String> declaredClassNames = new HashSet<String>();
                try {
                    Enumeration<? extends ZipEntry> entries = zip.entries();
                    while (entries.hasMoreElements()) {
                        ZipEntry entry = entries.nextElement();
                        counters.entries++;
                        if (counters.entries > MAX_ENTRIES) {
                            throw new CapExceededException(new StringBuilder()
                                    .append("JAR contains more than ").append(MAX_ENTRIES)
                                    .append(" entries").toString());
                        }
                        String entryName = entry.getName();
                        InputStream in = zip.getInputStream(entry);
                        if (in == null) {
                            throw new IOException(new StringBuilder()
                                    .append("JAR entry '").append(entryName)
                                    .append("' is listed but cannot be opened").toString());
                        }
                        try {
                            if ("META-INF/PERMISSIONS.LIST".equals(entryName)) {
                                byte[] data = readEntry(in, entryName, counters);
                                parsePermissionsList(data, permissionLines);
                                continue;
                            }
                            if (!entryName.endsWith(".class")) {
                                // Not a class entry: still read under the same
                                // caps, so the caps describe the whole jar.
                                long drained = drainEntry(in, entryName, counters);
                                if (drained > 0 && entryName.endsWith("/")) {
                                    // An entry named as a directory that holds
                                    // data.  JarFile.getJarEntry("p/C.class")
                                    // answers with the entry "p/C.class/" when
                                    // no entry has the exact name, and its
                                    // stream gives this data.  The client's
                                    // loader defined a class from it, and read
                                    // a permissions list from it, that this
                                    // loop had read past: the jar derived
                                    // COMPLIANT with a class nobody analysed
                                    // (Fable review 2026-12-23; measured,
                                    // DirtyChai JDK 27, JarAnalyzerTest).  The
                                    // jar is refused like one holding a class
                                    // that cannot be parsed; a directory entry
                                    // of an ordinary jar holds no data.
                                    parseFailures.add(entryName);
                                }
                                continue;
                            }
                            counters.classEntries++;
                            if (counters.classEntries > MAX_CLASS_ENTRIES) {
                                throw new CapExceededException(new StringBuilder()
                                        .append("JAR contains more than ")
                                        .append(MAX_CLASS_ENTRIES)
                                        .append(" .class entries").toString());
                            }
                            byte[] classBytes = readEntry(in, entryName, counters);
                            String[] clinitOwner = new String[1];
                            // Indexed apart, and merged into the jar's graph
                            // only when the class is accepted below, so no
                            // entry can replace or remove what another class
                            // put there.
                            Map<MethodKey, Set<MethodKey>> ownCalls = new HashMap<MethodKey, Set<MethodKey>>();
                            Map<MethodKey, Boolean> ownNatives = new HashMap<MethodKey, Boolean>();
                            boolean indexed = ClinitBlockingVisitor.indexClass(
                                    classBytes, ownCalls, ownNatives, clinitOwner, indexBudget);
                            String className = clinitOwner[0];
                            if (!indexed || className == null || className.isEmpty()) {
                                // ASM could not fully index the class — either it
                                // could not determine the class name at all, or
                                // indexClass caught a Throwable partway through
                                // parsing (see ClinitBlockingVisitor#indexClass).
                                // Either way, fail-secure: treat as parse failure.
                                parseFailures.add(entryNameToClassName(entryName));
                            } else if (!declaredClassNames.add(className)) {
                                // A second entry declares a class already seen.
                                // Results are keyed by the class's own name, so
                                // the later entry replaced the earlier one: a
                                // benign class file stored under any other path
                                // hid the one the loader loads by its path
                                // (Fable review 2026-12-14).  The analysis
                                // cannot say which the loader would define, so
                                // the class is failed and the jar refused.  A
                                // multi-release jar's versioned copy of a class
                                // lands here too.
                                rawClasses.remove(className);
                                parseFailures.add(className);
                            } else {
                                // A method's key holds its class's name apart,
                                // so a class can add no method of another
                                // (see MethodKey).
                                callGraph.putAll(ownCalls);
                                isNativeMap.putAll(ownNatives);
                                rawClasses.put(className, classBytes);
                            }
                        } finally {
                            in.close();
                        }
                    }
                } finally {
                    zip.close();
                }
            } finally {
                copy.close();
            }
        } catch (CapExceededException e) {
            throw new AnalysisException(
                    "JAR analysis aborted: decompression cap exceeded", e);
        } catch (ClinitBlockingVisitor.SearchBudgetException tooMuch) {
            // The same whole-jar refusal as a decompression cap: no verdict.
            throw new AnalysisException(new StringBuilder("JAR analysis aborted: ")
                    .append(tooMuch.getMessage()).toString(), tooMuch);
        } catch (IOException e) {
            throw new AnalysisException("Cannot read JAR bytes as a JAR stream", e);
        }

        String[] declaredPermissions = permissionLines.toArray(new String[0]);
        // A jar that is not confirmed is refused by a client in strict mode, so
        // the engine says which line of the list is the reason.  The jar's
        // author chooses how many such lines there are: the first few are
        // named, the rest counted.
        int refusedLines = 0;
        for (String line : declaredPermissions) {
            String reason = JarAnalysisReport.whyNotCompliant(line);
            if (reason != null && ++refusedLines <= MAX_LINE_WARNINGS) {
                logger.log(Level.WARNING,
                        "JAR {0} is not COMPLIANT: a PERMISSIONS.LIST line {1}: {2}",
                        new Object[]{contentHash, reason, printable(line)});
            }
        }
        if (refusedLines > MAX_LINE_WARNINGS) {
            logger.log(Level.WARNING, "JAR {0}: {1} more such PERMISSIONS.LIST lines are not logged",
                    new Object[]{contentHash, Integer.valueOf(refusedLines - MAX_LINE_WARNINGS)});
        }

        if (rawClasses.isEmpty() && parseFailures.isEmpty()) {
            throw new AnalysisException("JAR contains no class entries");
        }

        // ---- Phase 2a: Detect <clinit> cycles --------------------------------
        Set<String> cyclicClasses =
                ClinitBlockingVisitor.detectClinitCycles(callGraph);

        // ---- Phase 2a': Extract constrainable-proxy facts (whole-JAR) --------
        // Two-pass: gather per-class facts first, then resolve each verdict
        // against the whole-JAR map (super-chain, in-JAR subclasses, the type a
        // setConstraints override constructs).  Keyed by internal name, matching
        // rawClasses / ClassAnalysisResult.
        Map<String, ConstrainableProxyComplianceVisitor.ProxyClassFacts> proxyFacts =
                new HashMap<String, ConstrainableProxyComplianceVisitor.ProxyClassFacts>(
                        rawClasses.size());
        for (Map.Entry<String, byte[]> e : rawClasses.entrySet()) {
            proxyFacts.put(e.getKey(),
                    ConstrainableProxyComplianceVisitor.extract(e.getValue()));
        }

        // ---- Phase 2a'': The jar's own class hierarchy, for Serializable by inheritance
        // One for the whole jar: it also carries the jar's budget of super type names.
        AtomicSerialComplianceVisitor.JarShapes hierarchy =
                AtomicSerialComplianceVisitor.shapesOf(rawClasses);
        ConstrainableProxyComplianceVisitor.Walks proxyWalks =
                new ConstrainableProxyComplianceVisitor.Walks();

        // One for the whole jar: the sinks as this jar's own list qualifies
        // them, what its searches may still examine, and (made when a class
        // first needs it) the graph without the methods that call a guard.
        ClinitBlockingVisitor.SinkPolicy sinks = sinkPolicy(declaredPermissions);
        ClinitBlockingVisitor.SearchBudget searchBudget =
                new ClinitBlockingVisitor.SearchBudget(maxEdgesExamined);
        Map<MethodKey, Set<MethodKey>> unguarded = null;

        // ---- Phase 2b: Per-class analysis ------------------------------------
        Map<String, ClassAnalysisResult> results =
                new LinkedHashMap<String, ClassAnalysisResult>(
                        rawClasses.size() + parseFailures.size());

        // Parse failures get fail-secure verdicts
        for (String failedClass : parseFailures) {
            results.put(failedClass, new ClassAnalysisResult(
                    failedClass,
                    ClinitVerdict.BLOCKING,
                    AtomicSerialVerdict.MISSING_CONSTRUCTOR,
                    ConstrainableProxyVerdict.UNREADABLE,
                    Collections.singletonList(new StringBuilder().append(failedClass).append(" (parse failure)").toString()),
                    Collections.<String>emptyList()));
        }

        for (Map.Entry<String, byte[]> e : rawClasses.entrySet()) {
            String className  = e.getKey();
            byte[] classBytes = e.getValue();

            // A failure recorded under this name stands.  Failures are named
            // from the entry's path or from a class file's own claim, so a
            // second, benign class file declaring the name of a class that
            // could not be indexed put its clean result over the failure, and
            // the jar derived COMPLIANT while the client's loader defined the
            // class that was never analysed (measured, round 5, 2026-12-23,
            // JarAnalyzerTest).
            if (results.containsKey(className)) {
                continue;
            }

            // Clinit analysis
            ClinitBlockingVisitor.ClinitAnalysisResult clinitResult;
            if (cyclicClasses.contains(className)) {
                // Cycle detection overrides blocking/native-opacity
                clinitResult = new ClinitBlockingVisitor.ClinitAnalysisResult(
                        ClinitVerdict.CYCLE,
                        Collections.<String>emptyList());
            } else {
                try {
                    clinitResult = ClinitBlockingVisitor.analyzeClinitReachability(
                            className, callGraph, isNativeMap, maxDepth, sinks, searchBudget);
                    if (clinitResult.verdict == ClinitVerdict.BLOCKING_GUARDED
                            || clinitResult.verdict == ClinitVerdict.NATIVE_OPACITY) {
                        // The search keeps one path to each method, the first
                        // it finds.  If that one passes a guard, the sink
                        // behind it reads as guarded although another route
                        // to the same sink passes none, and the class was
                        // BLOCKING_GUARDED (INCONCLUSIVE) where it is BLOCKING
                        // (Fable review round 5, 2026-12-23; measured,
                        // JarAnalyzerTest).  So a class with no worse result
                        // than these two is searched again where no method
                        // calls a guard.
                        if (unguarded == null) {
                            unguarded = ClinitBlockingVisitor.withoutGuardedMethods(callGraph);
                        }
                        ClinitBlockingVisitor.ClinitAnalysisResult noGuard =
                                ClinitBlockingVisitor.analyzeClinitReachability(
                                        className, unguarded, isNativeMap, maxDepth, sinks, searchBudget);
                        if (noGuard.verdict == ClinitVerdict.BLOCKING) {
                            clinitResult = noGuard;
                        }
                    }
                } catch (ClinitBlockingVisitor.SearchBudgetException tooMuch) {
                    // The same whole-jar refusal as a decompression cap: no verdict.
                    throw new AnalysisException(new StringBuilder("JAR analysis aborted: ")
                            .append(tooMuch.getMessage()).toString(), tooMuch);
                }
            }

            // AtomicSerial compliance
            AtomicSerialVerdict atomicVerdict;
            try {
                atomicVerdict = AtomicSerialComplianceVisitor.analyze(classBytes, hierarchy);
            } catch (AtomicSerialComplianceVisitor.UnresolvableSupertypeException unlinkable) {
                // A super type that cannot be linked or looked up: no verdict, rather than "not Serializable".
                throw new AnalysisException(new StringBuilder("JAR analysis aborted: class ")
                        .append(className).append(" has a super type that cannot be resolved").toString(), unlinkable);
            } catch (AtomicSerialComplianceVisitor.SupertypeBudgetException tooMany) {
                // The same whole-jar refusal as a decompression cap: no verdict.
                throw new AnalysisException(new StringBuilder("JAR analysis aborted: ")
                        .append(tooMany.getMessage()).toString(), tooMany);
            }

            // Constrainable-smart-proxy contract (resolved against the whole JAR)
            ConstrainableProxyVerdict proxyVerdict =
                    ConstrainableProxyComplianceVisitor.verdict(
                            proxyFacts.get(className), proxyFacts, proxyWalks);

            // Build cycle participant list for CYCLE verdicts
            List<String> cycleParticipants;
            if (clinitResult.verdict == ClinitVerdict.CYCLE) {
                cycleParticipants = new ArrayList<String>(cyclicClasses);
            } else {
                cycleParticipants = Collections.emptyList();
            }

            results.put(className, new ClassAnalysisResult(
                    className,
                    clinitResult.verdict,
                    atomicVerdict,
                    proxyVerdict,
                    clinitResult.callPath,
                    cycleParticipants));
        }

        logger.log(Level.FINE, "JAR {0}: the reachability searches examined {1} call-graph edges",
                new Object[]{contentHash, Long.valueOf(maxEdgesExamined - searchBudget.left())});

        // ---- Codebase URLs for traceability / reactive condemnation ---------
        String[] codebaseUrls = (request.getOriginalUri() != null)
                ? new String[]{ request.getOriginalUri().toString() }
                : new String[0];

        // ---- Sign the report ------------------------------------------------
        // The signed bytes are exactly JarAnalysisReport.canonicalBytes() — the
        // single source of truth shared with the VerdictRegistry verifier.  We
        // sign a placeholder-signature report's canonicalBytes() (the signature
        // field is excluded from the canonical form), then rebuild the final
        // report carrying the real signature.
        byte[] signature;
        try {
            JarAnalysisReport unsigned = new JarAnalysisReport(
                    contentHash, results, PLACEHOLDER_SIGNATURE,
                    declaredPermissions, codebaseUrls);
            signature = sign(unsigned.canonicalBytes());
        } catch (Exception ex) {
            throw new AnalysisException("Failed to sign JarAnalysisReport", ex);
        }

        return new JarAnalysisReport(
                contentHash, results, signature, declaredPermissions, codebaseUrls);
    }

    // -------------------------------------------------------------------------
    // Private helpers
    // -------------------------------------------------------------------------

    /**
     * Makes the private copy of the jar that is analysed.  {@code doPrivileged}:
     * {@code RuntimePermission("createPrivateJarCopy")} is the engine's own, not
     * that of the code that asked for the analysis.  Limited to that one
     * permission, which is all the engine has to lend: the copy does its file
     * operations in its own domain.
     */
    private static PrivateJarCopy createCopy(final byte[] jarBytes) throws IOException {
        try {
            return AccessController.doPrivileged(new PrivilegedExceptionAction<PrivateJarCopy>() {
                @Override
                public PrivateJarCopy run() throws IOException {
                    return PrivateJarCopy.create(jarBytes, "jgdms-bae-", false);
                }
            }, null, new RuntimePermission("createPrivateJarCopy"));
        } catch (PrivilegedActionException e) {
            throw (IOException) e.getException();
        }
    }

    /**
     * The blocking sinks as a jar with these {@code PERMISSIONS.LIST} lines has
     * them: a guarded sink is BLOCKING_DECLARED when the list declares a
     * permission that guards it.  Such a declaration signals that the developer
     * intends the permission to be granted; granting it enables the blocking
     * path and creates a potential Denial of Service (DoS) via virtual-thread
     * carrier pinning.  For dual-guard sinks (e.g. SocketChannel.connect) any
     * one of the sink's guards being declared is enough.
     *
     * <p>Decided for every sink the search reaches.  It was decided after the
     * search, for the one sink the search had stopped at, so a guarded sink
     * whose permission IS declared went unseen behind an earlier one whose
     * permission is not (Fable review round 5, 2026-12-23; measured,
     * JarAnalyzerTest).
     */
    static ClinitBlockingVisitor.SinkPolicy sinkPolicy(String[] declaredPermissions) {
        final ClinitBlockingVisitor.SinkPolicy blocking = ClinitBlockingVisitor.BLOCKING_SINK_POLICY;
        // Worked out here, once: the search asks of every guarded sink it
        // reaches, and the list, whose length the jar's author chooses, was
        // read again for each (Opus review 2026-12-23).
        final Set<String> declaredSinks = declaredSinks(declaredPermissions);
        if (declaredSinks.isEmpty()) {
            return blocking;
        }
        return new ClinitBlockingVisitor.SinkPolicy() {
            @Override
            public boolean isSink(String owner, String name, String descriptor) {
                return blocking.isSink(owner, name, descriptor);
            }

            @Override
            public boolean isSafeNative(String owner, String name, String descriptor) {
                return blocking.isSafeNative(owner, name, descriptor);
            }

            @Override
            public ClinitVerdict sinkVerdict(MethodKey sink, boolean guarded) {
                ClinitVerdict verdict = blocking.sinkVerdict(sink, guarded);
                return verdict == ClinitVerdict.BLOCKING_GUARDED && declaredSinks.contains(sink.toString())
                        ? ClinitVerdict.BLOCKING_DECLARED : verdict;
            }
        };
    }

    /** The guarded sinks one of whose permissions these {@code PERMISSIONS.LIST} lines declare. */
    private static Set<String> declaredSinks(String[] declaredPermissions) {
        Set<String> guards = new HashSet<String>();
        for (Set<String> sinkGuards : BlockingSinkRegistry.SINK_TO_PERMISSION_CLASS.values()) {
            guards.addAll(sinkGuards);
        }
        Set<String> declared = JarAnalysisReport.declaredAmong(declaredPermissions, guards);
        Set<String> sinks = new HashSet<String>();
        for (Map.Entry<String, Set<String>> sink : BlockingSinkRegistry.SINK_TO_PERMISSION_CLASS.entrySet()) {
            if (!Collections.disjoint(sink.getValue(), declared)) {
                sinks.add(sink.getKey());
            }
        }
        return sinks;
    }

    /** At most 200 characters of a line the jar's author wrote, without control characters. */
    private static String printable(String line) {
        StringBuilder out = new StringBuilder();
        for (int i = 0, l = Math.min(line.length(), 200); i < l; i++) {
            char c = line.charAt(i);
            out.append(Character.isISOControl(c) ? '?' : c);
        }
        return out.toString();
    }

    /**
     * Converts a JAR entry name (e.g. {@code "com/example/Foo.class"}) to a
     * binary class name (e.g. {@code "com.example.Foo"}).
     */
    private static String entryNameToClassName(String entryName) {
        String slashFixed = entryName.replace('/', '.');
        if (slashFixed.endsWith(".class")) {
            return slashFixed.substring(0, slashFixed.length() - ".class".length());
        }
        return slashFixed;
    }

    /**
     * Reads all bytes from the current ZIP entry stream, enforcing the
     * per-entry and aggregate decompression caps.
     *
     * @param zis       the stream positioned at the entry to read
     * @param entryName the entry's name, for diagnostics
     * @param counters  running totals shared across the whole {@link #analyze}
     *                  call
     * @return the entry's bytes; never {@code null}
     * @throws CapExceededException if the per-entry or aggregate cap is
     *                               exceeded while reading
     * @throws IOException if a genuine I/O error occurs
     */
    private static byte[] readEntry(InputStream zis, String entryName,
                                    CapCounters counters) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(READ_CHUNK_SIZE);
        readCapped(zis, entryName, counters, buf);
        return buf.toByteArray();
    }

    /**
     * Reads and discards all bytes from the current ZIP entry stream — used
     * for entries whose content is not needed (e.g. non-{@code .class}
     * entries) — while still enforcing the same per-entry and aggregate
     * decompression caps as {@link #readEntry}.
     *
     * <p>Every entry is read, so the caps describe the whole jar the client
     * will hold, not only its classes.  (Bypass 2 of the zip-bomb guard: when
     * the jar was read with {@code ZipInputStream}, an entry skipped via
     * {@code continue} was inflated in full, unchecked, by the next
     * {@code getNextEntry()} call.)
     *
     * @param zis       the stream positioned at the entry to drain
     * @param entryName the entry's name, for diagnostics
     * @param counters  running totals shared across the whole {@link #analyze}
     *                  call
     * @return the number of bytes the entry held
     * @throws CapExceededException if the per-entry or aggregate cap is
     *                               exceeded while draining
     * @throws IOException if a genuine I/O error occurs
     */
    private static long drainEntry(InputStream zis, String entryName,
                                   CapCounters counters) throws IOException {
        return readCapped(zis, entryName, counters, null);
    }

    /**
     * Shared implementation for {@link #readEntry} and {@link #drainEntry}:
     * reads the current ZIP entry to EOF in {@link #READ_CHUNK_SIZE}-byte
     * chunks, checking both the per-entry ({@link #MAX_ENTRY_UNCOMPRESSED_SIZE})
     * and aggregate ({@link #MAX_TOTAL_INFLATED_SIZE}) caps after every chunk
     * — i.e. the cap fires the moment it is exceeded, not after the entry has
     * been fully (and unboundedly) inflated.
     *
     * @param capture where the bytes are accumulated, or {@code null} to read
     *                and discard them (draining)
     * @return the number of bytes read from the entry
     */
    private static long readCapped(InputStream zis, String entryName,
                                   CapCounters counters, ByteArrayOutputStream capture)
            throws IOException {
        byte[] tmp = new byte[READ_CHUNK_SIZE];
        long entryTotal = 0;
        int n;
        while ((n = zis.read(tmp)) != -1) {
            entryTotal += n;
            counters.totalInflated += n;
            if (entryTotal > MAX_ENTRY_UNCOMPRESSED_SIZE) {
                throw new CapExceededException(new StringBuilder()
                        .append("JAR entry '").append(entryName)
                        .append("' exceeds the per-entry uncompressed size cap of ")
                        .append(MAX_ENTRY_UNCOMPRESSED_SIZE).append(" bytes").toString());
            }
            if (counters.totalInflated > MAX_TOTAL_INFLATED_SIZE) {
                throw new CapExceededException(new StringBuilder()
                        .append("Aggregate uncompressed size of JAR exceeds ")
                        .append(MAX_TOTAL_INFLATED_SIZE)
                        .append(" bytes (while reading entry '").append(entryName)
                        .append("')").toString());
            }
            if (capture != null) {
                capture.write(tmp, 0, n);
            }
        }
        return entryTotal;
    }

    /**
     * Running totals shared across the entry-reading loop in one
     * {@link #analyze} call; local to that call (never a static/instance
     * field) so concurrent {@code analyze} calls on the same
     * {@code JarAnalyzer} instance never share counters.
     */
    private static final class CapCounters {
        /** Aggregate uncompressed bytes read/drained so far this call. */
        long totalInflated;
        /** Total ZIP entries seen so far this call (of any kind). */
        int  entries;
        /** {@code .class} entries seen so far this call. */
        int  classEntries;
    }

    /**
     * Signals that a decompression cap ({@link #MAX_ENTRY_UNCOMPRESSED_SIZE},
     * {@link #MAX_TOTAL_INFLATED_SIZE}, {@link #MAX_ENTRIES}, or
     * {@link #MAX_CLASS_ENTRIES}) was exceeded while reading a JAR.  A subtype
     * of {@link IOException} so it can be caught either specifically (for a
     * clearer diagnostic) or generically alongside genuine I/O errors.
     */
    private static final class CapExceededException extends IOException {
        CapExceededException(String message) {
            super(message);
        }
    }

    /**
     * Signs {@code canonicalBytes} with the engine's private key.
     *
     * <p>The bytes passed here MUST be exactly
     * {@link JarAnalysisReport#canonicalBytes()} so that the registry, which
     * verifies against the same single-source-of-truth canonical form, accepts
     * the signature.
     *
     * @param canonicalBytes the report's canonical byte form; must be non-null
     * @return the DER-encoded signature
     */
    private byte[] sign(byte[] canonicalBytes)
            throws NoSuchAlgorithmException, InvalidKeyException, SignatureException {
        Signature signer = Signature.getInstance(sigAlgorithm);
        signer.initSign(enginePrivateKey);
        signer.update(canonicalBytes);
        return signer.sign();
    }

    /**
     * Reads and parses the content of a {@code META-INF/PERMISSIONS.LIST}
     * JAR entry into {@code target}.
     *
     * <p>Each line is trimmed; blank lines and lines whose first non-whitespace
     * character is {@code #} (comments) are discarded.  All other lines are
     * added to {@code target} in the order they appear in the file.
     *
     * @param data   raw bytes of the entry; must be non-null
     * @param target list to which non-blank, non-comment lines are appended
     */
    private static void parsePermissionsList(byte[] data, List<String> target) {
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(new ByteArrayInputStream(data),
                        StandardCharsets.UTF_8));
        try {
            String line;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (!line.isEmpty() && !line.startsWith("#")) {
                    target.add(line);
                }
            }
        } catch (IOException e) {
            // ByteArrayInputStream never throws — this branch is unreachable
            logger.log(Level.WARNING, "Unexpected I/O error reading PERMISSIONS.LIST", e);
        }
    }
}
