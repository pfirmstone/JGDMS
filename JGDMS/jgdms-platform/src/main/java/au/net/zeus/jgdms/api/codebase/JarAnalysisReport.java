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
package au.net.zeus.jgdms.api.codebase;

import java.io.IOException;
import java.io.InvalidObjectException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.PutArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;
import org.apache.river.api.security.AdvisoryPermissionParser;

/**
 * Immutable, analysis report produced by a
 * {@link BytecodeAnalysisEngine} for a single JAR file.
 *
 * <p>A {@code JarAnalysisReport} is the structured output of
 * {@link BytecodeAnalysisEngine#analyzeJar(AnalysisRequest)}.  It contains:
 * <ul>
 *   <li>the SHA-256 content hash of the analysed JAR (from the
 *       {@link AnalysisRequest}),</li>
 *   <li>a per-class {@link ClassAnalysisResult} map keyed by internal
 *       binary class name,</li>
 *   <li>a DER-encoded signature produced by the engine's private key over
 *       the canonical form of the above fields.</li>
 * </ul>
 *
 * <p><strong>Deriving a {@link VerdictType} from a report.</strong>
 * The {@link VerdictRegistry} derives the aggregate {@link VerdictType} from
 * the submitted report via {@link #deriveVerdictType()}.  The rules, their
 * precedence and the signals that are recorded but not yet aggregated are
 * stated in that method's javadoc, which is the single statement of the
 * mapping.  In outline, as built:
 * <ul>
 *   <li>a blocking, cyclic or declared-blocking class initialiser, an
 *       {@link AtomicSerialVerdict} violation, or any
 *       {@link ConstrainableProxyVerdict} other than {@code COMPLIANT} or
 *       {@code NA}
 *       → {@link VerdictType#NON_COMPLIANT};</li>
 *   <li>otherwise a {@link ClinitVerdict#NATIVE_OPACITY},
 *       {@link ClinitVerdict#BLOCKING_GUARDED} or
 *       {@link AtomicSerialVerdict#NOT_ANNOTATED} class, or a
 *       request for network access, or an unreadable line, in
 *       {@code META-INF/PERMISSIONS.LIST}
 *       → {@link VerdictType#INCONCLUSIVE};</li>
 *   <li>otherwise, every class on the allow-list → {@link VerdictType#COMPLIANT}.</li>
 * </ul>
 *
 * <p>Note: this report is submitted to the {@link VerdictRegistry} via
 * {@link VerdictRegistry#submitReport}, which accepts it directly and
 * verifies the engine signature.
 *
 * <p><strong>Serialization safety.</strong> All fields are validated
 * atomically before construction using the {@link AtomicSerial} protocol.
 *
 * @see BytecodeAnalysisEngine#analyzeJar
 * @see AnalysisRequest
 * @see ClassAnalysisResult
 * @since 3.1.1
 * @author Peter Firmstone
 * @author GitHub Copilot
 */
@AtomicSerial
public final class JarAnalysisReport {

    private static final String CONTENT_HASH         = "contentHash";
    private static final String CLASS_NAMES           = "classNames";
    private static final String CLASS_RESULTS         = "classResults";
    private static final String ENGINE_SIGNATURE      = "engineSignature";
    private static final String DECLARED_PERMISSIONS  = "declaredPermissions";
    private static final String CODEBASE_URLS         = "codebaseUrls";

    public static SerialForm[] serialForm() {
        return new SerialForm[] {
            new SerialForm(CONTENT_HASH,        String.class),
            new SerialForm(CLASS_NAMES,         String[].class),
            new SerialForm(CLASS_RESULTS,       ClassAnalysisResult[].class),
            new SerialForm(ENGINE_SIGNATURE,    byte[].class),
            new SerialForm(DECLARED_PERMISSIONS, String[].class),
            new SerialForm(CODEBASE_URLS,       String[].class)
        };
    }

    public static void serialize(PutArg arg, JarAnalysisReport r) throws IOException {
        arg.put(CONTENT_HASH,         r.contentHash);
        arg.put(CLASS_NAMES,          r.classNames.clone());
        arg.put(CLASS_RESULTS,        r.classResults.clone());
        arg.put(ENGINE_SIGNATURE,     r.engineSignature.clone());
        arg.put(DECLARED_PERMISSIONS, r.declaredPermissions.clone());
        arg.put(CODEBASE_URLS,        r.codebaseUrls.clone());
        arg.writeArgs();
    }

    private static boolean check(GetArg arg) throws IOException, ClassNotFoundException {
        String contentHash = (String) arg.get(CONTENT_HASH, null);
        if (contentHash == null || contentHash.isEmpty())
            throw new InvalidObjectException("contentHash must not be null or empty");
        String[] classNames = (String[]) arg.get(CLASS_NAMES, null);
        if (classNames == null)
            throw new InvalidObjectException("classNames must not be null");
        ClassAnalysisResult[] classResults =
                (ClassAnalysisResult[]) arg.get(CLASS_RESULTS, null);
        if (classResults == null)
            throw new InvalidObjectException("classResults must not be null");
        if (classNames.length != classResults.length)
            throw new InvalidObjectException(
                    "classNames.length != classResults.length");
        // The signature covers the classNames array, but consumers read the
        // results map, which keeps only the last of a repeated name: a repeat
        // would put two different structures behind one signature.
        Set<String> seen = new HashSet<String>(classNames.length * 2);
        for (String name : classNames) {
            if (name == null)
                throw new InvalidObjectException("classNames must not contain null");
            if (!seen.add(name))
                throw new InvalidObjectException(new StringBuilder()
                        .append("classNames must not contain a duplicate: ")
                        .append(name).toString());
        }
        for (ClassAnalysisResult cr : classResults) {
            if (cr == null)
                throw new InvalidObjectException("classResults must not contain null");
        }
        // classNames[i] is the signed name; a result naming another class
        // would carry an unsigned className.
        for (int i = 0; i < classNames.length; i++) {
            if (!classNames[i].equals(classResults[i].getClassName()))
                throw new InvalidObjectException(new StringBuilder()
                        .append("classNames[").append(i)
                        .append("] differs from classResults[").append(i)
                        .append("].className").toString());
        }
        byte[] sig = (byte[]) arg.get(ENGINE_SIGNATURE, null);
        if (sig == null || sig.length == 0)
            throw new InvalidObjectException("engineSignature must not be null or empty");
        // declaredPermissions may be absent (old reports) or null → treated as empty
        String[] dp = (String[]) arg.get(DECLARED_PERMISSIONS, null);
        if (dp != null) {
            for (String s : dp) {
                if (s == null)
                    throw new InvalidObjectException(
                            "declaredPermissions must not contain null elements");
            }
        }
        // codebaseUrls may be absent (old reports) or null → treated as empty
        String[] cu = (String[]) arg.get(CODEBASE_URLS, null);
        if (cu != null) {
            for (String s : cu) {
                if (s == null)
                    throw new InvalidObjectException(
                            "codebaseUrls must not contain null elements");
            }
        }
        return true;
    }

    /**
     * SHA-256 hex digest of the analysed JAR.
     *
     * @serial
     */
    private final String contentHash;

    /**
     * Internal binary class names ({@code /}-separated), in insertion order,
     * each distinct.
     * Parallel to {@link #classResults}; together they form the serialized
     * representation of the per-class results.
     *
     * @serial
     */
    private final String[] classNames;

    /**
     * Per-class analysis results, parallel to {@link #classNames}.
     *
     * @serial
     */
    private final ClassAnalysisResult[] classResults;

    /**
     * Per-class analysis results, keyed by internal binary class name
     * ({@code /}-separated), insertion order preserved.  Runtime-only view
     * derived from {@link #classNames}/{@link #classResults}; not serialized.
     */
    private final transient Map<String, ClassAnalysisResult> results;

    /**
     * DER-encoded signature produced by the engine's private key over the
     * canonical DER TBS content of this report (JGDMS-STD-006 &sect;7.4), as
     * computed by {@link #canonicalBytes()}.  The TBS covers every other field
     * of the report: {@link #contentHash}, all six fields of each
     * {@link ClassAnalysisResult} (name, the three verdicts, blocking call path,
     * cycle participants), {@link #declaredPermissions} and
     * {@link #codebaseUrls}.  Excluded from its own TBS.
     */
    private final byte[] engineSignature;

    /**
     * Lines read verbatim from {@code META-INF/PERMISSIONS.LIST} inside the
     * analysed JAR.  Each element is a trimmed, non-blank, non-comment line
     * from the file — typically a standard Java security policy permission
     * declaration (e.g.
     * {@code permission java.awt.AWTPermission "showWindowWithoutWarningBanner";}).
     *
     * <p>Empty when the JAR contains no {@code META-INF/PERMISSIONS.LIST} entry.
     * Never {@code null}.
     */
    private final String[] declaredPermissions;

    /**
     * The codebase URI(s) (RFC 3986 URI strings) from which the analysed JAR
     * was downloaded.  Carried for traceability and so the
     * {@link VerdictRegistry} can build a URL-to-hash index for reactive
     * condemnation of a content hash when a crash or carrier-pinning event is
     * later reported against one of these URLs.
     *
     * <p>May be empty when the origin is not tracked; never {@code null}, and
     * never contains {@code null} elements.
     */
    private final String[] codebaseUrls;

    /**
     * {@link AtomicSerial} deserialization constructor.
     *
     * @param arg the deserialization argument bag
     * @throws IOException            if validation fails
     * @throws ClassNotFoundException if a required class is not found
     */
    public JarAnalysisReport(GetArg arg) throws IOException, ClassNotFoundException {
        this(arg, check(arg));
    }

    private JarAnalysisReport(GetArg arg, boolean checked) throws IOException, ClassNotFoundException {
        contentHash      = (String) arg.get(CONTENT_HASH, null);
        classNames       = ((String[]) arg.get(CLASS_NAMES, null)).clone();
        classResults     = ((ClassAnalysisResult[]) arg.get(CLASS_RESULTS, null)).clone();
        results          = buildResults(classNames, classResults);
        engineSignature  = ((byte[]) arg.get(ENGINE_SIGNATURE, null)).clone();
        // declaredPermissions may be absent in older reports → treat as empty
        String[] dp = (String[]) arg.get(DECLARED_PERMISSIONS, null);
        declaredPermissions = (dp != null) ? dp.clone() : new String[0];
        // codebaseUrls may be absent in older reports → treat as empty
        String[] cu = (String[]) arg.get(CODEBASE_URLS, null);
        codebaseUrls = (cu != null) ? cu.clone() : new String[0];
    }

    /** Builds the unmodifiable insertion-ordered results map from the two
     *  parallel serialized arrays. */
    private static Map<String, ClassAnalysisResult> buildResults(
            String[] names, ClassAnalysisResult[] resultsArr) {
        Map<String, ClassAnalysisResult> map =
                new LinkedHashMap<String, ClassAnalysisResult>(names.length * 2);
        for (int i = 0; i < names.length; i++) {
            map.put(names[i], resultsArr[i]);
        }
        return Collections.unmodifiableMap(map);
    }

    /**
     * Constructs a {@code JarAnalysisReport} with no declared permissions.
     *
     * <p>Equivalent to calling the four-argument constructor with an empty
     * {@code declaredPermissions} array.
     *
     * @param contentHash     SHA-256 hex digest of the analysed JAR; must be
     *                        non-null and non-empty
     * @param results         per-class analysis results; must be non-null
     * @param engineSignature DER-encoded engine signature; must be non-null
     *                        and non-empty
     * @throws IllegalArgumentException if any argument fails a precondition
     * @throws NullPointerException     if any argument is {@code null}
     */
    public JarAnalysisReport(String contentHash,
                              Map<String, ClassAnalysisResult> results,
                              byte[] engineSignature) {
        this(contentHash, results, engineSignature, new String[0], new String[0]);
    }

    /**
     * Constructs a {@code JarAnalysisReport} with declared permissions and no
     * codebase URLs.
     *
     * <p>Backward-compatible convenience constructor; equivalent to calling the
     * five-argument constructor with an empty {@code codebaseUrls} array.
     *
     * @param contentHash          SHA-256 hex digest of the analysed JAR; must
     *                             be non-null and non-empty
     * @param results              per-class analysis results; must be non-null
     * @param engineSignature      DER-encoded engine signature; must be non-null
     *                             and non-empty
     * @param declaredPermissions  lines from {@code META-INF/PERMISSIONS.LIST};
     *                             must be non-null; individual elements must be
     *                             non-null
     * @throws IllegalArgumentException if any argument fails a precondition
     * @throws NullPointerException     if any argument is {@code null}
     */
    public JarAnalysisReport(String contentHash,
                              Map<String, ClassAnalysisResult> results,
                              byte[] engineSignature,
                              String[] declaredPermissions) {
        this(contentHash, results, engineSignature, declaredPermissions, new String[0]);
    }

    /**
     * Constructs a {@code JarAnalysisReport} with declared permissions and
     * codebase URLs.
     *
     * @param contentHash          SHA-256 hex digest of the analysed JAR; must
     *                             be non-null and non-empty
     * @param results              per-class analysis results; must be non-null,
     *                             and each key must equal its value's
     *                             {@link ClassAnalysisResult#getClassName()}
     * @param engineSignature      DER-encoded engine signature; must be non-null
     *                             and non-empty
     * @param declaredPermissions  lines from {@code META-INF/PERMISSIONS.LIST};
     *                             must be non-null; individual elements must be
     *                             non-null
     * @param codebaseUrls         RFC 3986 URI strings of the JAR's origin; must
     *                             be non-null; individual elements must be
     *                             non-null; may be empty
     * @throws IllegalArgumentException if any argument fails a precondition,
     *                                  including a result whose className
     *                                  differs from its key
     * @throws NullPointerException     if any argument, or a key or value of
     *                                  {@code results}, is {@code null}
     */
    public JarAnalysisReport(String contentHash,
                              Map<String, ClassAnalysisResult> results,
                              byte[] engineSignature,
                              String[] declaredPermissions,
                              String[] codebaseUrls) {
        if (contentHash == null)          throw new NullPointerException("contentHash");
        if (contentHash.isEmpty())        throw new IllegalArgumentException("contentHash must not be empty");
        if (results == null)              throw new NullPointerException("results");
        if (engineSignature == null)      throw new NullPointerException("engineSignature");
        if (engineSignature.length == 0)
            throw new IllegalArgumentException("engineSignature must not be empty");
        if (declaredPermissions == null)  throw new NullPointerException("declaredPermissions");
        for (int i = 0; i < declaredPermissions.length; i++) {
            if (declaredPermissions[i] == null)
                throw new NullPointerException(new StringBuilder()
                        .append("declaredPermissions[").append(i).append("]").toString());
        }
        if (codebaseUrls == null)         throw new NullPointerException("codebaseUrls");
        for (int i = 0; i < codebaseUrls.length; i++) {
            if (codebaseUrls[i] == null)
                throw new NullPointerException(new StringBuilder()
                        .append("codebaseUrls[").append(i).append("]").toString());
        }

        // Check the private copy: the caller's map may change after the check.
        Map<String, ClassAnalysisResult> ordered =
                new LinkedHashMap<String, ClassAnalysisResult>(results);
        for (Map.Entry<String, ClassAnalysisResult> e : ordered.entrySet()) {
            if (e.getKey() == null)   throw new NullPointerException("results key");
            if (e.getValue() == null) throw new NullPointerException("results value");
            // The key is the signed name; a result naming another class would
            // carry an unsigned className.
            if (!e.getKey().equals(e.getValue().getClassName()))
                throw new IllegalArgumentException(new StringBuilder()
                        .append("result className differs from its key: ")
                        .append(e.getKey()).toString());
        }

        this.contentHash          = contentHash;
        int size = ordered.size();
        this.classNames           = new String[size];
        this.classResults         = new ClassAnalysisResult[size];
        int i = 0;
        for (Map.Entry<String, ClassAnalysisResult> e : ordered.entrySet()) {
            this.classNames[i]   = e.getKey();
            this.classResults[i] = e.getValue();
            i++;
        }
        this.results              = Collections.unmodifiableMap(ordered);
        this.engineSignature      = engineSignature.clone();
        this.declaredPermissions  = declaredPermissions.clone();
        this.codebaseUrls         = codebaseUrls.clone();
    }

    /**
     * Returns the SHA-256 hex digest of the analysed JAR.  This is the
     * primary key in the {@link VerdictRegistry}.
     *
     * @return non-null, non-empty hex string
     */
    public String getContentHash() { return contentHash; }

    /**
     * Returns an unmodifiable map of per-class analysis results, keyed by
     * internal binary class name ({@code /}-separated).
     *
     * @return unmodifiable, never {@code null}
     */
    public Map<String, ClassAnalysisResult> getResults() { return results; }

    /**
     * Returns a copy of the DER-encoded engine signature.
     *
     * @return non-null, non-empty byte array
     */
    public byte[] getEngineSignature() { return engineSignature.clone(); }

    /**
     * Returns a copy of the permission declarations read from
     * {@code META-INF/PERMISSIONS.LIST} in the analysed JAR.
     *
     * <p>Each element is a trimmed, non-blank, non-comment line from that
     * file — typically a standard Java security policy permission declaration
     * (e.g.
     * {@code permission java.awt.AWTPermission "showWindowWithoutWarningBanner";}).
     *
     * <p>Returns an empty array when the JAR contains no
     * {@code META-INF/PERMISSIONS.LIST} entry.
     *
     * @return non-null copy of the declared-permission lines
     */
    public String[] getDeclaredPermissions() { return declaredPermissions.clone(); }

    /**
     * Returns a copy of the codebase URI strings (RFC 3986) from which the
     * analysed JAR was downloaded.
     *
     * <p>Returns an empty array when the origin is not tracked.
     *
     * @return non-null copy of the codebase URI strings; never contains
     *         {@code null} elements
     */
    public String[] getCodebaseUrls() { return codebaseUrls.clone(); }

    /**
     * Returns the exact bytes that the engine signs and the registry verifies
     * for this report — the single source of truth for the report's signed
     * <em>to-be-signed</em> (TBS) content (JGDMS-STD-006 &sect;7.4 / &sect;7.4.1).
     *
     * <p>The bytes are the <strong>canonical DER</strong> of the report's signed
     * fields, wrapped in a {@code SEQUENCE}, with the {@code engineSignature}
     * field excluded from its own TBS.  The field order is pinned by &sect;7.4
     * and is <em>order-significant</em>: the per-class results are emitted in the
     * report's stored (insertion) order — {@code classNames[i]} paired with
     * {@code classResults[i]} — and the permission and URL lists in their stored
     * order, matching the {@code SEQUENCE OF} wire form (never re-sorted):
     * <pre>
     *   SEQUENCE {
     *     UTF8String        contentHash,
     *     SEQUENCE OF SEQUENCE {          -- one per class, stored order
     *         UTF8String    className,                  -- classNames[i]
     *         UTF8String    clinitVerdict.name(),
     *         UTF8String    atomicVerdict.name(),
     *         UTF8String    constrainableProxyVerdict.name(),
     *         SEQUENCE OF UTF8String blockingCallPath,  -- stored order
     *         SEQUENCE OF UTF8String cycleParticipants  -- stored order
     *     },
     *     SEQUENCE OF UTF8String          declaredPermissions,   -- stored order
     *     SEQUENCE OF UTF8String          codebaseUrls           -- stored order
     *   }
     * </pre>
     *
     * <p>Every field a {@link ClassAnalysisResult} carries is signed, and an
     * enumeration is signed as the UTF8String of its constant name, never its
     * ordinal.  The per-class {@code className} is {@code classNames[i]}; a
     * result whose own className differs is refused at construction and on
     * deserialization, so no unsigned name is carried.
     *
     * <p>Both the analysis engine (when signing) and the
     * {@link VerdictRegistry} (when verifying) MUST use exactly these bytes, so
     * any change to a report field that affects the signed content is reflected
     * here and only here.  The signer encodes this once; the verifier
     * reconstructs it identically from the received fields and verifies the
     * signature against it without re-encoding (&sect;7.4.1).
     *
     * @return the canonical DER TBS byte representation of this report
     */
    public byte[] canonicalBytes() {
        List<byte[]> perClass = new ArrayList<byte[]>(classNames.length);
        for (int i = 0; i < classNames.length; i++) {
            ClassAnalysisResult cr = classResults[i];
            perClass.add(DerTbs.sequence(Arrays.asList(
                    DerTbs.utf8(classNames[i]),
                    DerTbs.utf8(cr.getClinitVerdict().name()),
                    DerTbs.utf8(cr.getAtomicVerdict().name()),
                    DerTbs.utf8(cr.getConstrainableProxyVerdict().name()),
                    utf8Sequence(cr.getBlockingCallPath()),
                    utf8Sequence(cr.getCycleParticipants()))));
        }
        return DerTbs.sequence(Arrays.asList(
                DerTbs.utf8(contentHash),
                DerTbs.sequence(perClass),
                utf8Sequence(Arrays.asList(declaredPermissions)),
                utf8Sequence(Arrays.asList(codebaseUrls))));
    }

    /** {@code SEQUENCE OF UTF8String} of {@code values}, in the given order. */
    private static byte[] utf8Sequence(List<String> values) {
        List<byte[]> encoded = new ArrayList<byte[]>(values.size());
        for (String value : values) {
            encoded.add(DerTbs.utf8(value));
        }
        return DerTbs.sequence(encoded);
    }

    /**
     * Derives the aggregate {@link VerdictType} from all per-class results.
     *
     * <p>The derivation rules are:
     * <ol>
     *   <li>Any {@link ClinitVerdict#BLOCKING}, {@link ClinitVerdict#CYCLE},
     *       or {@link ClinitVerdict#BLOCKING_DECLARED}
     *       → {@link VerdictType#NON_COMPLIANT}.
     *       {@code BLOCKING_DECLARED} is dangerous because the JAR's
     *       {@code META-INF/PERMISSIONS.LIST} declares the permission that
     *       guards the blocking path, signalling that the permission is
     *       intended to be granted; granting it enables virtual-thread
     *       carrier-pinning, a potential Denial of Service (DoS).</li>
     *   <li>Any {@link AtomicSerialVerdict} of {@code MISSING_CONSTRUCTOR},
     *       {@code VALIDATION_ORDER}, {@code MISSING_SERIAL_FORM},
     *       {@code MISSING_SERIALIZE}, or {@code UNTYPED_GET}
     *       → {@link VerdictType#NON_COMPLIANT}</li>
     *   <li>Any {@link ConstrainableProxyVerdict#JAVA_SERIALIZATION} — a smart
     *       proxy that implements {@code java.io.Serializable}, an unvalidated
     *       deserialization path with no legitimate use on the wire
     *       → {@link VerdictType#NON_COMPLIANT}</li>
     *   <li>Any {@link ClinitVerdict#NATIVE_OPACITY},
     *       {@link ClinitVerdict#BLOCKING_GUARDED}, or
     *       {@link AtomicSerialVerdict#NOT_ANNOTATED}
     *       → {@link VerdictType#INCONCLUSIVE} (unless a NON_COMPLIANT signal was
     *       already found). {@code BLOCKING_GUARDED} is inconclusive because
     *       the blocking path is only reachable when the caller holds the
     *       guarding permission; a policy that denies that permission prevents
     *       the block.</li>
     *   <li>The JAR's {@code META-INF/PERMISSIONS.LIST} requests network access
     *       of its own ({@link java.net.SocketPermission},
     *       {@link java.net.URLPermission}, {@link java.security.AllPermission}
     *       or {@code net.jini.security.GrantPermission}), or holds a line the
     *       class loader cannot read
     *       → {@link VerdictType#INCONCLUSIVE} (unless a NON_COMPLIANT signal was
     *       already found).  All JGDMS remote communication goes through JERI,
     *       whose endpoint (platform code) holds the {@code SocketPermission}
     *       under {@code doPrivileged}; a downloaded proxy JAR that asks to open
     *       its own socket is therefore talking to the network outside that
     *       machinery — <em>irrespective of whether it also ships a
     *       constrainable proxy</em>, because a proper proxy leaves the transport
     *       to JERI and would not need the permission itself.  This is not proof
     *       of malice (a <em>trusted</em> codebase may have a legitimate reason,
     *       e.g. an embedded-device integration), so it is not {@code NON_COMPLIANT};
     *       but it is not confirmed COMPLIANT either and needs a trust decision.</li>
     *   <li>Otherwise → {@link VerdictType#COMPLIANT}, which every class must
     *       earn: only {@link ClinitVerdict#CLEAN}, {@link AtomicSerialVerdict}
     *       {@code COMPLIANT}/{@code NA} and {@link ConstrainableProxyVerdict}
     *       {@code COMPLIANT}/{@code NA} are on the allow-list.  A
     *       {@link ConstrainableProxyVerdict} of {@code NON_CONSTRAINABLE},
     *       {@code SETCONSTRAINTS_MISSING}, {@code CONSTRAINTS_NOT_APPLIED} or
     *       {@code UNREADABLE} is {@link VerdictType#NON_COMPLIANT}
     *       (CL-ATOMICDER-0011; before that fix they were recorded but not
     *       aggregated, commit 199a11f69), and so is a constant added to any of
     *       the three enums later until it is placed on the list.</li>
     * </ol>
     *
     * @return the aggregate verdict; never {@code null}
     */
    public VerdictType deriveVerdictType() {
        boolean inconclusive = false;
        for (ClassAnalysisResult r : results.values()) {
            VerdictType perClass = worse(
                    worse(classify(r.getClinitVerdict()), classify(r.getAtomicVerdict())),
                    classify(r.getConstrainableProxyVerdict()));
            if (perClass == VerdictType.NON_COMPLIANT) {
                return VerdictType.NON_COMPLIANT;
            }
            if (perClass == VerdictType.INCONCLUSIVE) {
                inconclusive = true;
            }
        }
        // A JAR that asks to open its own network connection is talking to the
        // network outside JERI (which normally owns socket access).  Legitimate
        // for a trusted codebase, so not NON_COMPLIANT — but never confirmed COMPLIANT.
        if (requestsRawNetworkConnection()) {
            inconclusive = true;
        }
        return inconclusive ? VerdictType.INCONCLUSIVE : VerdictType.COMPLIANT;
    }

    /** The more restrictive of two verdicts: NON_COMPLIANT, then INCONCLUSIVE, then COMPLIANT. */
    private static VerdictType worse(VerdictType a, VerdictType b) {
        if (a == VerdictType.NON_COMPLIANT || b == VerdictType.NON_COMPLIANT) {
            return VerdictType.NON_COMPLIANT;
        }
        if (a == VerdictType.INCONCLUSIVE || b == VerdictType.INCONCLUSIVE) {
            return VerdictType.INCONCLUSIVE;
        }
        return VerdictType.COMPLIANT;
    }

    /**
     * The allow-list for {@link ClinitVerdict}: only {@code CLEAN} is safe.  A
     * constant not named here, including one added later, is NON_COMPLIANT
     * (CL-ATOMICDER-0011: fail closed, not "COMPLIANT unless a blocker is found").
     */
    private static VerdictType classify(ClinitVerdict v) {
        switch (v) {
            case CLEAN:
                return VerdictType.COMPLIANT;
            case NATIVE_OPACITY:
            case BLOCKING_GUARDED:
                return VerdictType.INCONCLUSIVE;
            default:
                return VerdictType.NON_COMPLIANT;
        }
    }

    /** The allow-list for {@link AtomicSerialVerdict}: {@code COMPLIANT} and {@code NA} only. */
    private static VerdictType classify(AtomicSerialVerdict v) {
        switch (v) {
            case COMPLIANT:
            case NA:
                return VerdictType.COMPLIANT;
            case NOT_ANNOTATED:
                return VerdictType.INCONCLUSIVE;
            default:
                return VerdictType.NON_COMPLIANT;
        }
    }

    /**
     * The allow-list for {@link ConstrainableProxyVerdict}: {@code COMPLIANT}
     * and {@code NA} only.  A proxy that is not constrainable, lacks
     * {@code setConstraints}, drops the constraints, is plain Java
     * serialization, or could not be read, can silently downgrade a client's
     * constraints, so the jar is refused.
     */
    private static VerdictType classify(ConstrainableProxyVerdict v) {
        switch (v) {
            case COMPLIANT:
            case NA:
                return VerdictType.COMPLIANT;
            default:
                return VerdictType.NON_COMPLIANT;
        }
    }

    /**
     * The permission types whose grant lets a proxy reach the network by
     * itself: a socket, an HTTP connection ({@code URLPermission}), everything,
     * or the right to grant permissions, which includes granting itself one of
     * the others.  All are final classes, so no subclass goes by another name.
     */
    private static final Set<String> NETWORK_PERMISSIONS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    "java.net.SocketPermission",
                    "java.net.URLPermission",
                    "java.security.AllPermission",
                    "net.jini.security.GrantPermission")));

    /**
     * Why one {@code META-INF/PERMISSIONS.LIST} line keeps its JAR from being
     * {@link VerdictType#COMPLIANT}, or {@code null} if it does not.  The line
     * is read with {@link AdvisoryPermissionParser}, the parser of the class
     * loader that requests these permissions.  Before round 5 the two checks
     * here and in the engine matched policy file syntax, which that parser does
     * not read, so no list a loader could use ever matched (measured,
     * 2026-12-23).
     *
     * <p>A line the parser cannot read is a reason: what it asks for is unknown,
     * and the loader drops the rest of that list when it reaches it.
     *
     * @param line one line of the list, as the engine recorded it
     * @return the reason, or {@code null}
     */
    public static String whyNotCompliant(String line) {
        if (!AdvisoryPermissionParser.isPermissionLine(line)) {
            return null;
        }
        final AdvisoryPermissionParser.Entry entry;
        try {
            entry = AdvisoryPermissionParser.parseEntry(line);
        } catch (IllegalArgumentException unreadable) {
            return "is not a permission the class loader can read";
        }
        return NETWORK_PERMISSIONS.contains(entry.getType())
                ? "requests network access of its own" : null;
    }

    /**
     * Whether any line of a {@code META-INF/PERMISSIONS.LIST} declares a
     * permission, or {@code java.security.AllPermission}, which includes it.
     *
     * @param lines     the recorded lines of the list
     * @param permEntry a permission class name, or {@code "className#value"} to
     *                  require one value of it: an action of a
     *                  {@code java.io.FilePermission}, otherwise the target name
     *                  (a {@code *} wildcard that covers it counts)
     * @return {@code true} if one does; a line that cannot be read declares
     *         nothing here (see {@link #whyNotCompliant})
     */
    public static boolean declaresPermission(String[] lines, String permEntry) {
        return !declaredAmong(lines, Collections.singleton(permEntry)).isEmpty();
    }

    /**
     * Which of {@code permEntries} the lines of a
     * {@code META-INF/PERMISSIONS.LIST} declare, each as
     * {@link #declaresPermission} takes it.  The list is read once however
     * many are asked for.
     *
     * @param lines       the recorded lines of the list
     * @param permEntries the permissions asked for
     * @return those the list declares
     */
    public static Set<String> declaredAmong(String[] lines, Collection<String> permEntries) {
        List<AdvisoryPermissionParser.Entry> entries =
                new ArrayList<AdvisoryPermissionParser.Entry>(lines.length);
        for (String line : lines) {
            if (!AdvisoryPermissionParser.isPermissionLine(line)) {
                continue;
            }
            try {
                entries.add(AdvisoryPermissionParser.parseEntry(line));
            } catch (IllegalArgumentException unreadable) {
                // declares nothing here
            }
        }
        Set<String> declared = new HashSet<String>();
        for (String permEntry : permEntries) {
            if (declares(entries, permEntry)) {
                declared.add(permEntry);
            }
        }
        return declared;
    }

    private static boolean declares(List<AdvisoryPermissionParser.Entry> entries, String permEntry) {
        int hash = permEntry.indexOf('#');
        String type = hash < 0 ? permEntry : permEntry.substring(0, hash);
        String value = hash < 0 ? null : permEntry.substring(hash + 1);
        for (AdvisoryPermissionParser.Entry entry : entries) {
            if ("java.security.AllPermission".equals(entry.getType())) {
                return true;
            }
            if (type.equals(entry.getType())
                    && (value == null || ("java.io.FilePermission".equals(type)
                            ? hasAction(entry.getActions(), value)
                            : covers(entry.getName(), value)))) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasAction(String actions, String wanted) {
        if (actions == null) {
            return false;
        }
        for (String action : actions.split(",")) {
            if (wanted.equalsIgnoreCase(action.trim())) {
                return true;
            }
        }
        return false;
    }

    /** As {@code java.security.BasicPermission} matches names: exactly, or by a trailing wildcard. */
    private static boolean covers(String name, String wanted) {
        if (name == null) {
            return false;
        }
        return name.equals(wanted) || "*".equals(name)
                || (name.endsWith(".*") && wanted.startsWith(name.substring(0, name.length() - 1)));
    }

    /**
     * Returns {@code true} if any {@code META-INF/PERMISSIONS.LIST} line asks
     * for network access of the JAR's own, or cannot be read.
     */
    private boolean requestsRawNetworkConnection() {
        for (String line : declaredPermissions) {
            if (whyNotCompliant(line) != null) return true;
        }
        return false;
    }

    @Override
    public String toString() {
        return new StringBuilder()
                .append("JarAnalysisReport{contentHash='").append(contentHash)
                .append("', classCount=").append(results.size())
                .append(", verdict=").append(deriveVerdictType())
                .append(", declaredPermissions=").append(declaredPermissions.length)
                .append(", codebaseUrls=").append(codebaseUrls.length)
                .append('}').toString();
    }
}
