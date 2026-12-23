package au.net.zeus.jgdms.api.codebase;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.apache.river.api.net.Uri;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

/**
 * Regression tests for {@link JarAnalysisReport#deriveVerdictType()} and the
 * signed-record TBS shapes.  CL-ATOMICDER-0011: only an explicitly safe
 * per-class verdict may derive COMPLIANT (allow-list); a constant that is not
 * on the list, including one added later, refuses.  Runtime tier: fast
 * (milliseconds).  Born as the Fable reviewer probe of 2026-11-29
 * (verdict-rename-2026-11-29), which asserted the defective behaviour; these
 * tests assert the fixed behaviour.
 */
public class JarAnalysisReportVerdictDerivationTest {

    private static final String HASH =
            "aabbccddeeff00112233445566778899aabbccddeeff00112233445566778899";
    private static final String SIG_ALG = "SHA256withRSA";

    private static JarAnalysisReport reportWith(ClinitVerdict cv,
                                                AtomicSerialVerdict av,
                                                ConstrainableProxyVerdict pv) {
        Map<String, ClassAnalysisResult> results =
                new LinkedHashMap<String, ClassAnalysisResult>();
        results.put("p/Proxy", new ClassAnalysisResult(
                "p/Proxy", cv, av, pv,
                Collections.<String>emptyList(),
                Collections.<String>emptyList()));
        return new JarAnalysisReport(HASH, results, new byte[]{ 0 },
                new String[0], new String[0]);
    }

    private static VerdictType derive(ClinitVerdict cv, AtomicSerialVerdict av,
                                      ConstrainableProxyVerdict pv) {
        return reportWith(cv, av, pv).deriveVerdictType();
    }

    /**
     * Every constrainable-proxy constant, the other two verdicts being safe:
     * only COMPLIANT and NA derive COMPLIANT.  The expected value is written
     * out per constant, so a new constant fails here until it is placed.
     */
    @Test
    public void everyConstrainableProxyVerdictHasExactlyTheExpectedAggregate() {
        for (ConstrainableProxyVerdict pv : ConstrainableProxyVerdict.values()) {
            VerdictType expected;
            switch (pv) {
                case COMPLIANT:
                case NA:
                    expected = VerdictType.COMPLIANT;
                    break;
                case NON_CONSTRAINABLE:
                case SETCONSTRAINTS_MISSING:
                case CONSTRAINTS_NOT_APPLIED:
                case JAVA_SERIALIZATION:
                case UNREADABLE:
                    expected = VerdictType.NON_COMPLIANT;
                    break;
                default:
                    throw new AssertionError(new StringBuilder("unplaced constant ")
                            .append(pv).toString());
            }
            assertEquals(new StringBuilder("proxy=").append(pv).toString(), expected,
                    derive(ClinitVerdict.CLEAN, AtomicSerialVerdict.COMPLIANT, pv));
        }
    }

    @Test
    public void everyAtomicSerialVerdictHasExactlyTheExpectedAggregate() {
        for (AtomicSerialVerdict av : AtomicSerialVerdict.values()) {
            VerdictType expected;
            switch (av) {
                case COMPLIANT:
                case NA:
                    expected = VerdictType.COMPLIANT;
                    break;
                case NOT_ANNOTATED:
                    expected = VerdictType.INCONCLUSIVE;
                    break;
                case MISSING_CONSTRUCTOR:
                case VALIDATION_ORDER:
                case MISSING_SERIAL_FORM:
                case MISSING_SERIALIZE:
                case UNTYPED_GET:
                    expected = VerdictType.NON_COMPLIANT;
                    break;
                default:
                    throw new AssertionError(new StringBuilder("unplaced constant ")
                            .append(av).toString());
            }
            assertEquals(new StringBuilder("atomic=").append(av).toString(), expected,
                    derive(ClinitVerdict.CLEAN, av, ConstrainableProxyVerdict.NA));
        }
    }

    @Test
    public void everyClinitVerdictHasExactlyTheExpectedAggregate() {
        for (ClinitVerdict cv : ClinitVerdict.values()) {
            VerdictType expected;
            switch (cv) {
                case CLEAN:
                    expected = VerdictType.COMPLIANT;
                    break;
                case NATIVE_OPACITY:
                case BLOCKING_GUARDED:
                    expected = VerdictType.INCONCLUSIVE;
                    break;
                case BLOCKING:
                case BLOCKING_DECLARED:
                case CYCLE:
                    expected = VerdictType.NON_COMPLIANT;
                    break;
                default:
                    throw new AssertionError(new StringBuilder("unplaced constant ")
                            .append(cv).toString());
            }
            assertEquals(new StringBuilder("clinit=").append(cv).toString(), expected,
                    derive(cv, AtomicSerialVerdict.NA, ConstrainableProxyVerdict.NA));
        }
    }

    /** A proxy whose setConstraints silently drops constraints is refused. */
    @Test
    public void constraintsNotApplied_aggregatesNonCompliant() {
        assertEquals(VerdictType.NON_COMPLIANT, derive(ClinitVerdict.CLEAN,
                AtomicSerialVerdict.COMPLIANT,
                ConstrainableProxyVerdict.CONSTRAINTS_NOT_APPLIED));
    }

    @Test
    public void nonConstrainable_aggregatesNonCompliant() {
        assertEquals(VerdictType.NON_COMPLIANT, derive(ClinitVerdict.CLEAN,
                AtomicSerialVerdict.COMPLIANT,
                ConstrainableProxyVerdict.NON_CONSTRAINABLE));
    }

    @Test
    public void setConstraintsMissing_aggregatesNonCompliant() {
        assertEquals(VerdictType.NON_COMPLIANT, derive(ClinitVerdict.CLEAN,
                AtomicSerialVerdict.COMPLIANT,
                ConstrainableProxyVerdict.SETCONSTRAINTS_MISSING));
    }

    /** UNREADABLE alone (clean clinit, compliant atomic) is refused. */
    @Test
    public void unreadableProxyVerdictAlone_aggregatesNonCompliant() {
        assertEquals(VerdictType.NON_COMPLIANT, derive(ClinitVerdict.CLEAN,
                AtomicSerialVerdict.COMPLIANT,
                ConstrainableProxyVerdict.UNREADABLE));
    }

    /**
     * One unsafe class among safe ones refuses the jar, and an unsafe class
     * outranks an INCONCLUSIVE one regardless of order.
     */
    @Test
    public void oneUnsafeClassAmongSafeOnesRefusesTheJar() {
        for (boolean unsafeFirst : new boolean[]{ true, false }) {
            Map<String, ClassAnalysisResult> results =
                    new LinkedHashMap<String, ClassAnalysisResult>();
            ClassAnalysisResult safe = result("p/Safe", ClinitVerdict.CLEAN,
                    AtomicSerialVerdict.COMPLIANT, ConstrainableProxyVerdict.COMPLIANT);
            ClassAnalysisResult inconclusive = result("p/Maybe", ClinitVerdict.NATIVE_OPACITY,
                    AtomicSerialVerdict.NA, ConstrainableProxyVerdict.NA);
            ClassAnalysisResult unsafe = result("p/Bad", ClinitVerdict.CLEAN,
                    AtomicSerialVerdict.NA, ConstrainableProxyVerdict.NON_CONSTRAINABLE);
            ClassAnalysisResult[] order = unsafeFirst
                    ? new ClassAnalysisResult[]{ unsafe, inconclusive, safe }
                    : new ClassAnalysisResult[]{ safe, inconclusive, unsafe };
            for (ClassAnalysisResult r : order) {
                results.put(r.getClassName(), r);
            }
            JarAnalysisReport report = new JarAnalysisReport(HASH, results,
                    new byte[]{ 0 }, new String[0], new String[0]);
            assertEquals(VerdictType.NON_COMPLIANT, report.deriveVerdictType());
        }
    }

    private static ClassAnalysisResult result(String name, ClinitVerdict cv,
                                              AtomicSerialVerdict av,
                                              ConstrainableProxyVerdict pv) {
        return new ClassAnalysisResult(name, cv, av, pv,
                Collections.<String>emptyList(), Collections.<String>emptyList());
    }

    /**
     * Characterisation, not an endorsement: a report over zero classes has
     * nothing to run and derives COMPLIANT.  Pinned so a change is deliberate.
     */
    @Test
    public void emptyReport_derivesCompliant_characterisation() {
        JarAnalysisReport empty = new JarAnalysisReport(HASH,
                new LinkedHashMap<String, ClassAnalysisResult>(), new byte[]{ 0 },
                new String[0], new String[0]);
        assertEquals(VerdictType.COMPLIANT, empty.deriveVerdictType());
    }

    /**
     * A signature made over the pre-rename TBS (verdict string "SAFE") must not
     * verify when the record is presented as COMPLIANT.  The control half signs
     * a hand-built TBS carrying "COMPLIANT" and must verify, which shows the
     * hand-built TBS is the shape the verifier reconstructs (the probe is not
     * refusing for an unrelated reason).
     */
    @Test
    public void healthy_oldNameSignatureDoesNotVerify_andControlDoes() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        KeyPair keys = kpg.generateKeyPair();
        String url = new StringBuilder("urn:sha256:").append(HASH).toString();
        long ts = 1764374400000L;

        byte[] oldNameTbs = handBuiltTbs(url, "SAFE", ts);
        byte[] newNameTbs = handBuiltTbs(url, "COMPLIANT", ts);
        assertFalse(Arrays.equals(oldNameTbs, newNameTbs));

        Uri[] urls = new Uri[]{ new Uri(url) };
        RegistryVerdict presentedAsCompliant = new RegistryVerdict(
                urls, VerdictType.COMPLIANT, ts, sign(keys, oldNameTbs));
        assertFalse("a signature over the old name SAFE must not verify as COMPLIANT",
                presentedAsCompliant.verifySignature(keys.getPublic(), SIG_ALG));

        RegistryVerdict control = new RegistryVerdict(
                urls, VerdictType.COMPLIANT, ts, sign(keys, newNameTbs));
        assertTrue("control: hand-built TBS with the new name verifies",
                control.verifySignature(keys.getPublic(), SIG_ALG));
    }

    /**
     * The three signed SCAP records differ in DER shape before any verdict name
     * is reached, so a per-class "COMPLIANT" (AtomicSerialVerdict or
     * ConstrainableProxyVerdict) inside a JarAnalysisReport TBS, or a
     * CrashReport TBS, cannot be read as a RegistryVerdict TBS.
     */
    @Test
    public void healthy_recordTbsShapesAreDistinct() {
        String url = "http://a/x.jar";
        byte[] verdictTbs = RegistryVerdict.signedContent(
                new String[]{ url }, VerdictType.COMPLIANT, 1L);
        byte[] crashTbs = CrashReport.signedContent(new String[]{ url }, 1, 1L, "COMPLIANT");
        byte[] reportTbs = reportWith(ClinitVerdict.CLEAN, AtomicSerialVerdict.COMPLIANT,
                ConstrainableProxyVerdict.COMPLIANT).canonicalBytes();

        // RegistryVerdict: SEQUENCE { SEQUENCE OF, UTF8String, INTEGER }
        // CrashReport:     SEQUENCE { SEQUENCE OF, INTEGER, INTEGER, UTF8String }
        // The URL list is identical, so the two share a prefix up to the tag
        // that follows it: 0x0C for the verdict, 0x02 for the crash report.
        int afterUrls = firstElementEnd(verdictTbs);
        assertEquals(afterUrls, firstElementEnd(crashTbs));
        assertEquals(0x0C, verdictTbs[afterUrls] & 0xFF);
        assertEquals(0x02, crashTbs[afterUrls] & 0xFF);

        // JarAnalysisReport: SEQUENCE { UTF8String contentHash, ... }: the first
        // element is a UTF8String where a RegistryVerdict has a SEQUENCE.
        assertEquals(0x30, verdictTbs[contentStart(verdictTbs)] & 0xFF);
        assertEquals(0x0C, reportTbs[contentStart(reportTbs)] & 0xFF);
        assertNotEquals(verdictTbs[contentStart(verdictTbs)], reportTbs[contentStart(reportTbs)]);
    }

    private static byte[] handBuiltTbs(String url, String verdictName, long ts) {
        return DerTbs.sequence(Arrays.asList(
                DerTbs.sequence(Collections.singletonList(DerTbs.utf8(url))),
                DerTbs.utf8(verdictName),
                DerTbs.integer(ts)));
    }

    private static byte[] sign(KeyPair keys, byte[] tbs) throws Exception {
        Signature sig = Signature.getInstance(SIG_ALG);
        sig.initSign(keys.getPrivate());
        sig.update(tbs);
        return sig.sign();
    }

    /** Offset of the first content octet of the outer SEQUENCE. */
    // Round 5 V1: the two questions asked of a PERMISSIONS.LIST, in the class loader's syntax

    private static boolean declares(String line, String permEntry) {
        return JarAnalysisReport.declaresPermission(new String[]{ line }, permEntry);
    }

    @Test
    public void aDeclaredPermissionMatchesByTypeTargetOrAction() {
        String thread = "java.lang.RuntimePermission#createVirtualThread";
        assertTrue(declares("(java.lang.RuntimePermission \"createVirtualThread\")", thread));
        assertTrue(declares("(java.lang.RuntimePermission \"*\")", thread));
        assertFalse(declares("(java.lang.RuntimePermission \"modifyThread\")", thread));
        assertFalse(declares("(java.lang.RuntimePermission)", thread));
        assertTrue(declares("(java.lang.RuntimePermission \"accessClassInPackage.*\")",
                "java.lang.RuntimePermission#accessClassInPackage.a"));
        assertFalse(declares("(java.lang.RuntimePermission \"accessClassInPackage.*\")", thread));
        String execute = "java.io.FilePermission#execute";
        assertTrue(declares("(java.io.FilePermission \"/bin/x\" \"read, Execute\")", execute));
        assertFalse(declares("(java.io.FilePermission \"execute\" \"read\")", execute));
        assertFalse(declares("(java.io.FilePermission \"*\" \"read\")", execute));
        assertTrue(declares("(java.net.SocketPermission \"*\" \"connect\")", "java.net.SocketPermission"));
        assertFalse(declares("(java.net.NetPermission \"x\")", "java.net.SocketPermission"));
        assertTrue("AllPermission includes it", declares("(java.security.AllPermission)", thread));
        assertFalse("a comment", declares("# (java.security.AllPermission)", thread));
        assertFalse("a comment", declares("// (java.security.AllPermission)", thread));
        assertFalse("policy syntax, which the loader cannot read",
                declares("permission java.net.SocketPermission \"*\";", "java.net.SocketPermission"));
    }

    @Test
    public void aLineThatCannotBeReadTakesNothingFromTheLinesBeforeIt() {
        String connect = "java.net.SocketPermission";
        String readable = "(java.net.SocketPermission \"*\" \"connect\")";
        String unreadable = "(java.net.SocketPermission";
        assertFalse("control: the unreadable line declares nothing", declares(unreadable, connect));
        assertTrue(JarAnalysisReport.declaresPermission(new String[]{ readable, unreadable }, connect));
    }

    private static int contentStart(byte[] tlv) {
        int lenOctet = tlv[1] & 0xFF;
        return lenOctet < 0x80 ? 2 : 2 + (lenOctet & 0x7F);
    }

    /** Offset just past the first element inside the outer SEQUENCE. */
    private static int firstElementEnd(byte[] tlv) {
        int start = contentStart(tlv);
        int lenOctet = tlv[start + 1] & 0xFF;
        if (lenOctet < 0x80) {
            return start + 2 + lenOctet;
        }
        int n = lenOctet & 0x7F;
        int len = 0;
        for (int i = 0; i < n; i++) {
            len = (len << 8) | (tlv[start + 2 + i] & 0xFF);
        }
        return start + 2 + n + len;
    }
}
