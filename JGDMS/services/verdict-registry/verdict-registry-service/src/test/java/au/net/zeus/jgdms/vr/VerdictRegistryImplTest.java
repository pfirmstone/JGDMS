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
package au.net.zeus.jgdms.vr;

import java.io.IOException;
import java.net.URISyntaxException;
import java.rmi.RemoteException;
import java.security.InvalidKeyException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.Signature;
import java.security.SignatureException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import net.jini.core.lease.UnknownLeaseException;
import net.jini.id.Uuid;
import net.jini.id.UuidFactory;
import au.net.zeus.jgdms.api.codebase.AtomicSerialVerdict;
import au.net.zeus.jgdms.api.codebase.ClassAnalysisResult;
import au.net.zeus.jgdms.api.codebase.ClinitVerdict;
import au.net.zeus.jgdms.api.codebase.ConstrainableProxyVerdict;
import au.net.zeus.jgdms.api.codebase.CrashReport;
import au.net.zeus.jgdms.api.codebase.JarAnalysisReport;
import au.net.zeus.jgdms.api.codebase.RegistryVerdict;
import au.net.zeus.jgdms.api.codebase.VerdictType;
import au.net.zeus.jgdms.api.telemetry.PinningReport;
import org.apache.river.api.net.Uri;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit tests for {@link VerdictRegistryImpl}.
 *
 * <p>Tests use real RSA key pairs (1024-bit) to exercise signature creation
 * and verification paths.
 *
 * <p>Covers:
 * <ul>
 *   <li>Constructor argument guards</li>
 *   <li>{@code registerAnalysisEngine} / {@code revokeAnalysisEngine} argument
 *       guards and behaviour</li>
 *   <li>{@code submitReport}: hash-keyed push model, quorum policy,
 *       crash/pinning condemnation</li>
 *   <li>{@code reportCrash}: argument guard, valid crash report → NON_COMPLIANT</li>
 *   <li>{@code getVerdict}: null/empty guards, no-verdict and verdict-present
 *       cases</li>
 *   <li>Lease management: {@code renewEventLease} and {@code cancelEventLease}
 *       argument guards and unknown-lease handling</li>
 *   <li>Quorum revocation: revoking an engine after the hash quorum was met
 *       retracts a stale COMPLIANT hash verdict</li>
 *   <li>{@code codebaseKey} — canonical key ordering</li>
 *   <li>{@code canonicalBytesForCrashReport} — determinism</li>
 * </ul>
 *
 * @author Peter Firmstone
 * @author GitHub Copilot
 */
public class VerdictRegistryImplTest {

    private static final String SIG_ALGORITHM = "SHA256withRSA";

    /** Registry key pair — used to sign {@link RegistryVerdict} objects. */
    private KeyPair registryKeyPair;
    /** Engine key pair — used to sign {@link JarAnalysisReport} objects. */
    private KeyPair engineKeyPair;
    /** Phoenix key pair — used to sign {@link CrashReport} objects. */
    private KeyPair phoenixKeyPair;

    /** The registry under test, with quorum = 1. */
    private VerdictRegistryImpl registry;

    /** A small set of codebase URIs used across many tests. */
    private Set<Uri> codebaseUrls;

    @Before
    public void setUp() throws NoSuchAlgorithmException, URISyntaxException {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(1024);
        registryKeyPair = kpg.generateKeyPair();
        engineKeyPair   = kpg.generateKeyPair();
        phoenixKeyPair  = kpg.generateKeyPair();

        registry = new VerdictRegistryImpl(
                registryKeyPair.getPrivate(), SIG_ALGORITHM,
                phoenixKeyPair.getPublic(),   SIG_ALGORITHM);

        codebaseUrls = new LinkedHashSet<Uri>();
        codebaseUrls.add(new Uri("http://example.com/a.jar"));
    }

    // =========================================================================
    // Constructor guards
    // =========================================================================

    @Test(expected = NullPointerException.class)
    public void testConstructorNullRegistryPrivateKeyThrowsNPE() {
        new VerdictRegistryImpl(
                null, SIG_ALGORITHM,
                phoenixKeyPair.getPublic(), SIG_ALGORITHM, 1);
    }

    @Test(expected = NullPointerException.class)
    public void testConstructorNullRegistrySigAlgorithmThrowsNPE() {
        new VerdictRegistryImpl(
                registryKeyPair.getPrivate(), null,
                phoenixKeyPair.getPublic(), SIG_ALGORITHM, 1);
    }

    @Test(expected = IllegalArgumentException.class)
    public void testConstructorEmptyRegistrySigAlgorithmThrowsIAE() {
        new VerdictRegistryImpl(
                registryKeyPair.getPrivate(), "",
                phoenixKeyPair.getPublic(), SIG_ALGORITHM, 1);
    }

    @Test(expected = NullPointerException.class)
    public void testConstructorNullPhoenixPublicKeyThrowsNPE() {
        new VerdictRegistryImpl(
                registryKeyPair.getPrivate(), SIG_ALGORITHM,
                null, SIG_ALGORITHM, 1);
    }

    @Test(expected = NullPointerException.class)
    public void testConstructorNullPhoenixSigAlgorithmThrowsNPE() {
        new VerdictRegistryImpl(
                registryKeyPair.getPrivate(), SIG_ALGORITHM,
                phoenixKeyPair.getPublic(), null, 1);
    }

    @Test(expected = IllegalArgumentException.class)
    public void testConstructorEmptyPhoenixSigAlgorithmThrowsIAE() {
        new VerdictRegistryImpl(
                registryKeyPair.getPrivate(), SIG_ALGORITHM,
                phoenixKeyPair.getPublic(), "", 1);
    }

    @Test(expected = IllegalArgumentException.class)
    public void testConstructorZeroQuorumThrowsIAE() {
        new VerdictRegistryImpl(
                registryKeyPair.getPrivate(), SIG_ALGORITHM,
                phoenixKeyPair.getPublic(), SIG_ALGORITHM, 0);
    }

    // =========================================================================
    // registerAnalysisEngine — argument guards
    // =========================================================================

    @Test(expected = NullPointerException.class)
    public void testRegisterNullEngineIdThrowsNPE() throws RemoteException {
        registry.registerAnalysisEngine(null, engineKeyPair.getPublic(), SIG_ALGORITHM);
    }

    @Test(expected = IllegalArgumentException.class)
    public void testRegisterEmptyEngineIdThrowsIAE() throws RemoteException {
        registry.registerAnalysisEngine("", engineKeyPair.getPublic(), SIG_ALGORITHM);
    }

    @Test(expected = NullPointerException.class)
    public void testRegisterNullEngineKeyThrowsNPE() throws RemoteException {
        registry.registerAnalysisEngine("e1", null, SIG_ALGORITHM);
    }

    @Test(expected = NullPointerException.class)
    public void testRegisterNullSigAlgorithmThrowsNPE() throws RemoteException {
        registry.registerAnalysisEngine("e1", engineKeyPair.getPublic(), null);
    }

    @Test(expected = IllegalArgumentException.class)
    public void testRegisterEmptySigAlgorithmThrowsIAE() throws RemoteException {
        registry.registerAnalysisEngine("e1", engineKeyPair.getPublic(), "");
    }

    // =========================================================================
    // revokeAnalysisEngine — argument guards
    // =========================================================================

    @Test(expected = NullPointerException.class)
    public void testRevokeNullEngineIdThrowsNPE() throws RemoteException {
        registry.revokeAnalysisEngine(null);
    }

    @Test(expected = IllegalArgumentException.class)
    public void testRevokeEmptyEngineIdThrowsIAE() throws RemoteException {
        registry.revokeAnalysisEngine("");
    }

    @Test
    public void testRevokeUnknownEngineIsIgnored() throws RemoteException {
        // Should not throw; simply logs a warning.
        registry.revokeAnalysisEngine("no-such-engine");
    }

    // =========================================================================
    // getVerdict — argument guards and "no verdict yet"
    // =========================================================================

    @Test(expected = NullPointerException.class)
    public void testGetVerdictNullThrowsNPE() throws RemoteException {
        registry.getVerdict(null);
    }

    @Test(expected = IllegalArgumentException.class)
    public void testGetVerdictEmptySetThrowsIAE() throws RemoteException {
        registry.getVerdict(Collections.<Uri>emptySet());
    }

    @Test
    public void testGetVerdictNoVerdictYetReturnsNull() throws RemoteException {
        assertNull("No verdict has been submitted yet",
                registry.getVerdict(codebaseUrls));
    }

    // =========================================================================
    // submitReport — unregistered engine is discarded
    // =========================================================================

    @Test
    public void testSubmitReportFromUnregisteredEngineIsDiscarded()
            throws Exception {
        String hash = hash64("ff00");
        JarAnalysisReport report = buildSignedReport(
                hash, VerdictType.COMPLIANT, new String[0],
                new String[]{"http://example.com/a.jar"}, engineKeyPair);
        registry.submitReport("unregistered", report);
        assertNull("Unregistered engine report must be discarded",
                registry.getVerdictByHash(hash));
    }

    // =========================================================================
    // submitReport — NON_COMPLIANT report publishes immediately (quorum = 1)
    // =========================================================================

    @Test
    public void testSubmitNonCompliantReportPublishesImmediately()
            throws Exception {
        registry.registerAnalysisEngine(
                "e1", engineKeyPair.getPublic(), SIG_ALGORITHM);

        String hash = hash64("ff11");
        JarAnalysisReport report = buildSignedReport(
                hash, VerdictType.NON_COMPLIANT, new String[0],
                new String[]{"http://example.com/a.jar"}, engineKeyPair);
        registry.submitReport("e1", report);

        RegistryVerdict rv = registry.getVerdictByHash(hash);
        assertNotNull("A NON_COMPLIANT RegistryVerdict must be published", rv);
        assertEquals(VerdictType.NON_COMPLIANT, rv.getVerdict());
    }

    // =========================================================================
    // submitReport — invalid signature is discarded
    // =========================================================================

    @Test
    public void testSubmitReportWithBadSignatureIsDiscarded()
            throws Exception {
        registry.registerAnalysisEngine(
                "e1", engineKeyPair.getPublic(), SIG_ALGORITHM);

        // Build a report but sign it with the wrong key
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(1024);
        KeyPair wrongKey = kpg.generateKeyPair();
        String hash = hash64("ff22");
        JarAnalysisReport report = buildSignedReport(
                hash, VerdictType.COMPLIANT, new String[0],
                new String[]{"http://example.com/a.jar"}, wrongKey);
        registry.submitReport("e1", report);

        assertNull("Report with bad signature must be discarded",
                registry.getVerdictByHash(hash));
    }

    // =========================================================================
    // submitReport — quorum = 2 (hash-keyed)
    // =========================================================================

    @Test
    public void testHashQuorumOfTwoRequiresTwoCompliantReports() throws Exception {
        VerdictRegistryImpl twoRegistry = new VerdictRegistryImpl(
                registryKeyPair.getPrivate(), SIG_ALGORITHM,
                phoenixKeyPair.getPublic(),   SIG_ALGORITHM, 2);

        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(1024);
        KeyPair engine2Key = kpg.generateKeyPair();

        twoRegistry.registerAnalysisEngine("e1", engineKeyPair.getPublic(), SIG_ALGORITHM);
        twoRegistry.registerAnalysisEngine("e2", engine2Key.getPublic(), SIG_ALGORITHM);

        String hash = hash64("ff33");
        String[] urls = { "http://example.com/a.jar" };

        // First report — quorum not yet met
        twoRegistry.submitReport("e1",
                buildSignedReport(hash, VerdictType.COMPLIANT, new String[0], urls, engineKeyPair));
        assertNull("Single report must not meet quorum of 2",
                twoRegistry.getVerdictByHash(hash));

        // Second report — quorum met
        twoRegistry.submitReport("e2",
                buildSignedReport(hash, VerdictType.COMPLIANT, new String[0], urls, engine2Key));
        RegistryVerdict rv = twoRegistry.getVerdictByHash(hash);
        assertNotNull("Two COMPLIANT reports must meet quorum of 2", rv);
        assertEquals(VerdictType.COMPLIANT, rv.getVerdict());
    }

    // =========================================================================
    // revokeAnalysisEngine — hash vote is removed; stale COMPLIANT hash verdict is
    // retracted when the quorum is no longer met
    // =========================================================================

    @Test
    public void testRevokingVotingEngineRetractsCompliantHashVerdict() throws Exception {
        VerdictRegistryImpl twoRegistry = new VerdictRegistryImpl(
                registryKeyPair.getPrivate(), SIG_ALGORITHM,
                phoenixKeyPair.getPublic(),   SIG_ALGORITHM, 2);

        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(1024);
        KeyPair engine2Key = kpg.generateKeyPair();

        twoRegistry.registerAnalysisEngine("e1", engineKeyPair.getPublic(), SIG_ALGORITHM);
        twoRegistry.registerAnalysisEngine("e2", engine2Key.getPublic(), SIG_ALGORITHM);

        String hash = hash64("ff44");
        String[] urls = { "http://example.com/a.jar" };

        // Two COMPLIANT reports → hash quorum met
        twoRegistry.submitReport("e1",
                buildSignedReport(hash, VerdictType.COMPLIANT, new String[0], urls, engineKeyPair));
        twoRegistry.submitReport("e2",
                buildSignedReport(hash, VerdictType.COMPLIANT, new String[0], urls, engine2Key));
        assertNotNull(twoRegistry.getVerdictByHash(hash));

        // Revoke one engine — quorum no longer met; hash verdict retracted
        twoRegistry.revokeAnalysisEngine("e1");
        assertNull("Revoking a voting engine must retract a stale COMPLIANT hash verdict",
                twoRegistry.getVerdictByHash(hash));
    }

    // =========================================================================
    // reportCrash — argument guard
    // =========================================================================

    @Test(expected = NullPointerException.class)
    public void testReportCrashNullThrowsNPE() throws RemoteException {
        registry.reportCrash(null);
    }

    // =========================================================================
    // reportCrash — valid crash report publishes NON_COMPLIANT
    // =========================================================================

    @Test
    public void testReportCrashWithValidSignaturePublishesNonCompliant()
            throws Exception {
        CrashReport report = buildCrashReport(codebaseUrls, phoenixKeyPair);
        registry.reportCrash(report);

        RegistryVerdict rv = registry.getVerdict(codebaseUrls);
        assertNotNull("CrashReport must publish a NON_COMPLIANT verdict", rv);
        assertEquals(VerdictType.NON_COMPLIANT, rv.getVerdict());
    }

    // =========================================================================
    // reportCrash — invalid Phoenix signature is discarded
    // =========================================================================

    @Test
    public void testReportCrashWithBadSignatureIsDiscarded() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(1024);
        KeyPair wrongKey = kpg.generateKeyPair();
        CrashReport report = buildCrashReport(codebaseUrls, wrongKey);
        registry.reportCrash(report);
        assertNull("CrashReport with bad Phoenix signature must be discarded",
                registry.getVerdict(codebaseUrls));
    }

    // =========================================================================
    // Lease management — renewEventLease guards
    // =========================================================================

    @Test(expected = NullPointerException.class)
    public void testRenewLeaseNullIdThrowsNPE()
            throws UnknownLeaseException, RemoteException {
        registry.renewEventLease(null, 60_000L);
    }

    @Test(expected = UnknownLeaseException.class)
    public void testRenewLeaseUnknownIdThrowsULE()
            throws UnknownLeaseException, RemoteException {
        registry.renewEventLease(UuidFactory.generate(), 60_000L);
    }

    // =========================================================================
    // Lease management — cancelEventLease guards
    // =========================================================================

    @Test(expected = NullPointerException.class)
    public void testCancelLeaseNullIdThrowsNPE()
            throws UnknownLeaseException, RemoteException {
        registry.cancelEventLease(null);
    }

    @Test(expected = UnknownLeaseException.class)
    public void testCancelLeaseUnknownIdThrowsULE()
            throws UnknownLeaseException, RemoteException {
        registry.cancelEventLease(UuidFactory.generate());
    }

    // =========================================================================
    // submitReport — null engineId / null report guard
    // =========================================================================

    @Test(expected = NullPointerException.class)
    public void testSubmitReportNullEngineIdThrowsNPE() throws RemoteException {
        registry.submitReport(null, null);
    }

    @Test(expected = IllegalArgumentException.class)
    public void testSubmitReportEmptyEngineIdThrowsIAE() throws RemoteException {
        registry.submitReport("", null);
    }

    @Test(expected = NullPointerException.class)
    public void testSubmitReportNullReportThrowsNPE() throws RemoteException {
        registry.submitReport("e1", null);
    }

    // =========================================================================
    // codebaseKey — ordering is deterministic regardless of insertion order
    // =========================================================================

    @Test
    public void testCodebaseKeyIsDeterministicRegardlessOfOrder()
            throws URISyntaxException {
        Uri ua = new Uri("http://example.com/a.jar");
        Uri ub = new Uri("http://example.com/b.jar");

        Set<Uri> ab = new LinkedHashSet<Uri>();
        ab.add(ua); ab.add(ub);

        Set<Uri> ba = new LinkedHashSet<Uri>();
        ba.add(ub); ba.add(ua);

        assertEquals("codebaseKey must be insertion-order independent",
                VerdictRegistryImpl.codebaseKey(ab),
                VerdictRegistryImpl.codebaseKey(ba));
    }

    // =========================================================================
    // canonicalBytesForCrashReport — determinism
    // =========================================================================

    @Test
    public void testCanonicalBytesForCrashReportDeterministic() throws Exception {
        CrashReport report = buildCrashReport(codebaseUrls, phoenixKeyPair);
        byte[] b1 = VerdictRegistryImpl.canonicalBytesForCrashReport(report);
        byte[] b2 = VerdictRegistryImpl.canonicalBytesForCrashReport(report);
        assertTrue("canonicalBytesForCrashReport must be deterministic",
                java.util.Arrays.equals(b1, b2));
    }

    // =========================================================================
    // submitReport — #1: report with declared permissions AND codebase URLs is
    // accepted (signature verified over JarAnalysisReport.canonicalBytes())
    // =========================================================================

    @Test
    public void testSubmitReportWithPermsAndUrlsIsAccepted() throws Exception {
        registry.registerAnalysisEngine(
                "e1", engineKeyPair.getPublic(), SIG_ALGORITHM);

        String hash = hash64("aa11");
        // Two declared permissions + URLs, exercising signature verification over
        // canonicalBytes().  Deliberately NOT a network permission: a
        // SocketPermission would derive INCONCLUSIVE (JGDMS proxies leave the
        // transport to JERI), which is neither published COMPLIANT nor NON_COMPLIANT.
        // In the form the class loader reads: a line it cannot read, policy file
        // syntax included, derives INCONCLUSIVE too (round 5).
        String[] perms = {
            "(java.util.PropertyPermission \"*\" \"read\")",
            "(java.io.FilePermission \"/tmp/-\" \"read\")"
        };
        String[] urls = { "http://example.com/lib.jar" };
        JarAnalysisReport report = buildSignedReport(
                hash, VerdictType.COMPLIANT, perms, urls, engineKeyPair);

        registry.submitReport("e1", report);

        RegistryVerdict rv = registry.getVerdictByHash(hash);
        assertNotNull("Report with perms+urls must be accepted and published", rv);
        assertEquals(VerdictType.COMPLIANT, rv.getVerdict());
    }

    // =========================================================================
    // submitReport — #2: reportPinning for a URL flips the hash to NON_COMPLIANT
    // =========================================================================

    @Test
    public void testReportPinningCondemnsKnownHash() throws Exception {
        registry.registerAnalysisEngine(
                "e1", engineKeyPair.getPublic(), SIG_ALGORITHM);

        String hash = hash64("bb22");
        String url  = "http://example.com/pinning.jar";
        JarAnalysisReport report = buildSignedReport(
                hash, VerdictType.COMPLIANT, new String[0], new String[]{url}, engineKeyPair);
        registry.submitReport("e1", report);
        assertEquals(VerdictType.COMPLIANT, registry.getVerdictByHash(hash).getVerdict());

        Set<Uri> urls = new LinkedHashSet<Uri>();
        urls.add(new Uri(url));
        registry.reportPinning(new PinningReport(
                urls.toArray(new Uri[0]), 1_000_000L, 5L, 0L, 1L));

        RegistryVerdict rv = registry.getVerdictByHash(hash);
        assertNotNull(rv);
        assertEquals("Pinning report must condemn the known content hash",
                VerdictType.NON_COMPLIANT, rv.getVerdict());
    }

    @Test
    public void testReportCrashCondemnsKnownHash() throws Exception {
        registry.registerAnalysisEngine(
                "e1", engineKeyPair.getPublic(), SIG_ALGORITHM);

        String hash = hash64("cc33");
        String url  = "http://example.com/crash.jar";
        JarAnalysisReport report = buildSignedReport(
                hash, VerdictType.COMPLIANT, new String[0], new String[]{url}, engineKeyPair);
        registry.submitReport("e1", report);

        Set<Uri> urls = new LinkedHashSet<Uri>();
        urls.add(new Uri(url));
        registry.reportCrash(buildCrashReport(urls, phoenixKeyPair));

        RegistryVerdict rv = registry.getVerdictByHash(hash);
        assertNotNull(rv);
        assertEquals("Crash report must condemn the known content hash",
                VerdictType.NON_COMPLIANT, rv.getVerdict());
    }

    // =========================================================================
    // submitReport — #2: pending-ordering — crash for {u} BEFORE the report;
    // a later report for H/{u} ends NON_COMPLIANT
    // =========================================================================

    @Test
    public void testPendingCondemnationFlipsLaterReport() throws Exception {
        registry.registerAnalysisEngine(
                "e1", engineKeyPair.getPublic(), SIG_ALGORITHM);

        String hash = hash64("dd44");
        String url  = "http://example.com/pending.jar";

        // Crash arrives first — no hash known yet for this URL → pending.
        Set<Uri> urls = new LinkedHashSet<Uri>();
        urls.add(new Uri(url));
        registry.reportCrash(buildCrashReport(urls, phoenixKeyPair));
        assertNull("No report yet — hash verdict must be absent",
                registry.getVerdictByHash(hash));

        // Now the COMPLIANT report for the same URL arrives — must be forced NON_COMPLIANT.
        JarAnalysisReport report = buildSignedReport(
                hash, VerdictType.COMPLIANT, new String[0], new String[]{url}, engineKeyPair);
        registry.submitReport("e1", report);

        RegistryVerdict rv = registry.getVerdictByHash(hash);
        assertNotNull(rv);
        assertEquals("A pending URL condemnation must force the later report NON_COMPLIANT",
                VerdictType.NON_COMPLIANT, rv.getVerdict());
    }

    // =========================================================================
    // #6: hash-keyed published verdict survives a simulated restart
    // =========================================================================

    @Test
    public void testHashVerdictSurvivesRestart() throws Exception {
        java.nio.file.Path logDir =
                java.nio.file.Files.createTempDirectory("vr-test-hash-persist-");
        java.nio.file.Path restartDir = null;
        try {
            VerdictRegistryImpl boot1 = new VerdictRegistryImpl(
                    registryKeyPair.getPrivate(), SIG_ALGORITHM,
                    phoenixKeyPair.getPublic(),   SIG_ALGORITHM, 1,
                    logDir.toString());
            boot1.registerAnalysisEngine("e1", engineKeyPair.getPublic(), SIG_ALGORITHM);

            String hash = hash64("ee55");
            String[] urls = { "http://example.com/persist.jar" };
            JarAnalysisReport report = buildSignedReport(
                    hash, VerdictType.COMPLIANT, new String[0], urls, engineKeyPair);
            boot1.submitReport("e1", report);
            assertNotNull("Pre-restart hash verdict must exist",
                    boot1.getVerdictByHash(hash));

            // Simulate a restart by recovering from a copy of boot1's log
            // directory.  (A copy is used rather than the same directory because
            // boot1 keeps OS file handles open within this single JVM, which on
            // Windows blocks boot2's snapshot consolidation from deleting the
            // old log file.  The copy faithfully exercises the recovery path.)
            restartDir = java.nio.file.Files.createTempDirectory("vr-test-hash-restart-");
            for (java.nio.file.Path src : (Iterable<java.nio.file.Path>)
                    java.nio.file.Files.list(logDir)::iterator) {
                java.nio.file.Files.copy(src,
                        restartDir.resolve(src.getFileName()),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }

            VerdictRegistryImpl boot2 = new VerdictRegistryImpl(
                    registryKeyPair.getPrivate(), SIG_ALGORITHM,
                    phoenixKeyPair.getPublic(),   SIG_ALGORITHM, 1,
                    restartDir.toString());
            RegistryVerdict recovered = boot2.getVerdictByHash(hash);
            assertNotNull("Hash verdict must survive restart", recovered);
            assertEquals(VerdictType.COMPLIANT, recovered.getVerdict());
        } finally {
            deleteDirectory(logDir);
            deleteDirectory(restartDir);
        }
    }

    // =========================================================================
    // submitReport — engine-signature coverage of the per-class results
    // (RL-JGDMS-0197).  CodebaseDownloaderImpl relays the engine's report to
    // submitReport, so the engine signature is the only thing binding the
    // per-class fields to the engine.  Each test re-presents a genuine engine
    // signature over a report with ONE ClassAnalysisResult field altered: the
    // registry must discard the forgery, then accept the genuine report (the
    // in-test control that a discard is caused by the alteration, not by a
    // registry that rejects everything).
    // =========================================================================

    private static final String RELAY_URL = "http://example.com/relayed.jar";

    @Test
    public void testSubmitReportForgedProxyVerdictNonCompliantToCompliantIsDiscarded()
            throws Exception {
        registry.registerAnalysisEngine("e1", engineKeyPair.getPublic(), SIG_ALGORITHM);
        String hash = hash64("f1f1");
        JarAnalysisReport genuine = signReport(hash, oneClass(
                ConstrainableProxyVerdict.JAVA_SERIALIZATION,
                Collections.<String>emptyList(), Collections.<String>emptyList()),
                engineKeyPair);
        JarAnalysisReport forged = withSignature(hash, oneClass(
                ConstrainableProxyVerdict.NA,
                Collections.<String>emptyList(), Collections.<String>emptyList()),
                genuine.getEngineSignature());
        // The altered field decides the verdict: the forgery is not vacuous.
        assertEquals(VerdictType.NON_COMPLIANT, genuine.deriveVerdictType());
        assertEquals(VerdictType.COMPLIANT, forged.deriveVerdictType());

        assertDiscardedThenGenuineAccepted(hash, forged, genuine, VerdictType.NON_COMPLIANT);
    }

    @Test
    public void testSubmitReportForgedProxyVerdictCompliantToNonCompliantIsDiscarded()
            throws Exception {
        registry.registerAnalysisEngine("e1", engineKeyPair.getPublic(), SIG_ALGORITHM);
        String hash = hash64("f2f2");
        JarAnalysisReport genuine = signReport(hash, oneClass(
                ConstrainableProxyVerdict.NA,
                Collections.<String>emptyList(), Collections.<String>emptyList()),
                engineKeyPair);
        JarAnalysisReport forged = withSignature(hash, oneClass(
                ConstrainableProxyVerdict.JAVA_SERIALIZATION,
                Collections.<String>emptyList(), Collections.<String>emptyList()),
                genuine.getEngineSignature());
        assertEquals(VerdictType.COMPLIANT, genuine.deriveVerdictType());
        assertEquals(VerdictType.NON_COMPLIANT, forged.deriveVerdictType());

        assertDiscardedThenGenuineAccepted(hash, forged, genuine, VerdictType.COMPLIANT);
    }

    @Test
    public void testSubmitReportForgedBlockingCallPathIsDiscarded() throws Exception {
        registry.registerAnalysisEngine("e1", engineKeyPair.getPublic(), SIG_ALGORITHM);
        String hash = hash64("f3f3");
        JarAnalysisReport genuine = signReport(hash, oneClass(
                ConstrainableProxyVerdict.NA,
                Collections.singletonList("a/B/c()V"), Collections.<String>emptyList()),
                engineKeyPair);
        JarAnalysisReport forged = withSignature(hash, oneClass(
                ConstrainableProxyVerdict.NA,
                Collections.singletonList("evil/X/y()V"), Collections.<String>emptyList()),
                genuine.getEngineSignature());
        // blockingCallPath does not feed deriveVerdictType today.
        assertEquals(VerdictType.COMPLIANT, genuine.deriveVerdictType());
        assertEquals(VerdictType.COMPLIANT, forged.deriveVerdictType());

        assertDiscardedThenGenuineAccepted(hash, forged, genuine, VerdictType.COMPLIANT);
    }

    @Test
    public void testSubmitReportForgedCycleParticipantsIsDiscarded() throws Exception {
        registry.registerAnalysisEngine("e1", engineKeyPair.getPublic(), SIG_ALGORITHM);
        String hash = hash64("f4f4");
        JarAnalysisReport genuine = signReport(hash, oneClass(
                ConstrainableProxyVerdict.NA,
                Collections.<String>emptyList(), Collections.singletonList("a/B")),
                engineKeyPair);
        JarAnalysisReport forged = withSignature(hash, oneClass(
                ConstrainableProxyVerdict.NA,
                Collections.<String>emptyList(), Collections.singletonList("evil/X")),
                genuine.getEngineSignature());
        // cycleParticipants does not feed deriveVerdictType today.
        assertEquals(VerdictType.COMPLIANT, genuine.deriveVerdictType());
        assertEquals(VerdictType.COMPLIANT, forged.deriveVerdictType());

        assertDiscardedThenGenuineAccepted(hash, forged, genuine, VerdictType.COMPLIANT);
    }

    /**
     * Submits {@code forged} and requires that no verdict is published for
     * {@code hash}; then submits {@code genuine} and requires {@code expected}.
     */
    private void assertDiscardedThenGenuineAccepted(String hash,
                                                    JarAnalysisReport forged,
                                                    JarAnalysisReport genuine,
                                                    VerdictType expected)
            throws Exception {
        registry.submitReport("e1", forged);
        RegistryVerdict afterForged = registry.getVerdictByHash(hash);
        assertNull(new StringBuilder()
                .append("forged report verified and published: ")
                .append(afterForged).toString(), afterForged);

        registry.submitReport("e1", genuine);
        RegistryVerdict afterGenuine = registry.getVerdictByHash(hash);
        assertNotNull("genuine engine-signed report must be accepted", afterGenuine);
        assertEquals(expected, afterGenuine.getVerdict());
    }

    /** One CLEAN/COMPLIANT class whose remaining per-class fields are given. */
    private static Map<String, ClassAnalysisResult> oneClass(
            ConstrainableProxyVerdict proxyVerdict,
            java.util.List<String> blockingCallPath,
            java.util.List<String> cycleParticipants) {
        Map<String, ClassAnalysisResult> results =
                new LinkedHashMap<String, ClassAnalysisResult>();
        results.put("com/example/Foo", new ClassAnalysisResult(
                "com/example/Foo", ClinitVerdict.CLEAN, AtomicSerialVerdict.COMPLIANT,
                proxyVerdict, blockingCallPath, cycleParticipants));
        return results;
    }

    /** The relay's forgery: {@code results} carrying a captured signature. */
    private static JarAnalysisReport withSignature(String contentHash,
            Map<String, ClassAnalysisResult> results, byte[] signature) {
        return new JarAnalysisReport(contentHash, results, signature,
                new String[0], new String[]{ RELAY_URL });
    }

    /**
     * Engine-signs {@code results} the way {@code JarAnalyzer} does: over
     * {@link JarAnalysisReport#canonicalBytes()} of a placeholder-signature report.
     */
    private static JarAnalysisReport signReport(String contentHash,
            Map<String, ClassAnalysisResult> results, KeyPair signingKey)
            throws NoSuchAlgorithmException, InvalidKeyException, SignatureException {
        return signReport(contentHash, results, new String[0],
                new String[]{ RELAY_URL }, signingKey);
    }

    private static JarAnalysisReport signReport(String contentHash,
                                                Map<String, ClassAnalysisResult> results,
                                                String[] declaredPermissions,
                                                String[] codebaseUrls,
                                                KeyPair signingKey)
            throws NoSuchAlgorithmException, InvalidKeyException, SignatureException {
        JarAnalysisReport unsigned = new JarAnalysisReport(
                contentHash, results, new byte[]{0},
                declaredPermissions, codebaseUrls);
        byte[] sig = rsaSign(signingKey, unsigned.canonicalBytes());
        return new JarAnalysisReport(
                contentHash, results, sig, declaredPermissions, codebaseUrls);
    }

    // =========================================================================
    // Private helpers
    // =========================================================================

    /**
     * Builds a {@link JarAnalysisReport} for {@code contentHash} that derives to
     * {@code wanted}, with the supplied declared permissions and codebase URLs,
     * signed over {@link JarAnalysisReport#canonicalBytes()} with the supplied
     * key pair.
     */
    private static JarAnalysisReport buildSignedReport(String contentHash,
                                                       VerdictType wanted,
                                                       String[] declaredPermissions,
                                                       String[] codebaseUrls,
                                                       KeyPair signingKey)
            throws NoSuchAlgorithmException, InvalidKeyException, SignatureException {
        Map<String, ClassAnalysisResult> results =
                new LinkedHashMap<String, ClassAnalysisResult>();
        ClinitVerdict cv = (wanted == VerdictType.NON_COMPLIANT)
                ? ClinitVerdict.BLOCKING : ClinitVerdict.CLEAN;
        results.put("com/example/Foo", new ClassAnalysisResult(
                "com/example/Foo", cv, AtomicSerialVerdict.COMPLIANT,
                ConstrainableProxyVerdict.NA,
                Collections.<String>emptyList(),
                Collections.<String>emptyList()));
        return signReport(contentHash, results, declaredPermissions, codebaseUrls,
                signingKey);
    }

    /**
     * Builds a {@link CrashReport} for {@code codebaseUrls}, signed with
     * the supplied key pair.
     */
    private static CrashReport buildCrashReport(Set<Uri> codebaseUrls,
                                                 KeyPair signingKey)
            throws Exception {
        Uri[] sorted = sortedUris(codebaseUrls);
        int    exitCode    = 1;
        long   incarnation = 0L;
        String stderr      = "crash";

        // Sign the single-source-of-truth canonical DER TBS (STD-006 §7.4),
        // over the SAME URL order the report is constructed with.
        String[] urlStrings = new String[sorted.length];
        for (int i = 0; i < sorted.length; i++) {
            urlStrings[i] = sorted[i].toString();
        }
        byte[] sig = rsaSign(signingKey,
                CrashReport.signedContent(urlStrings, exitCode, incarnation, stderr));
        return new CrashReport(sorted, exitCode, incarnation, stderr, sig);
    }

    private static Uri[] sortedUris(Set<Uri> uris) {
        Uri[] arr = uris.toArray(new Uri[0]);
        java.util.Arrays.sort(arr, new java.util.Comparator<Uri>() {
            @Override public int compare(Uri a, Uri b) {
                return a.toString().compareTo(b.toString());
            }
        });
        return arr;
    }

    private static byte[] rsaSign(KeyPair kp, byte[] data)
            throws NoSuchAlgorithmException, InvalidKeyException, SignatureException {
        Signature sig = Signature.getInstance(SIG_ALGORITHM);
        sig.initSign(kp.getPrivate());
        sig.update(data);
        return sig.sign();
    }

    // =========================================================================
    // Persistence — log corruption detection
    // =========================================================================

    /**
     * Verifies that a corrupted log file causes {@link VerdictRegistryImpl} to
     * throw an {@link java.io.IOException} rather than silently swallowing the
     * problem.
     */
    @Test
    public void testVerdictRegistry_LogCorruption_Detected() throws Exception {
        java.nio.file.Path logDir = java.nio.file.Files.createTempDirectory("vr-test-corrupt-");
        try {
            // Boot 1: write some state.
            VerdictRegistryImpl boot1 = new VerdictRegistryImpl(
                    registryKeyPair.getPrivate(), SIG_ALGORITHM,
                    phoenixKeyPair.getPublic(),   SIG_ALGORITHM, 1,
                    logDir.toString());
            boot1.registerAnalysisEngine("e1", engineKeyPair.getPublic(), SIG_ALGORITHM);
            boot1.submitReport("e1", buildSignedReport(
                    hash64("abcd"), VerdictType.COMPLIANT, new String[0],
                    new String[]{"http://example.com/a.jar"}, engineKeyPair));

            // Corrupt the snapshot file to simulate a partially-written disk.
            // ReliableLog names it "Snapshot.<n>".  Until 2026-12-13 this
            // loop looked for "snapshot." (lower case), matched no file, and
            // the test then accepted a clean start as well as an
            // IOException, so it could not fail (Fable review F8).
            java.io.File[] files = logDir.toFile().listFiles();
            assertNotNull("Log directory must contain files", files);
            int corrupted = 0;
            for (java.io.File f : files) {
                if (f.getName().startsWith("Snapshot.")) {
                    // Overwrite the snapshot with garbage bytes.
                    try (java.io.FileOutputStream fos = new java.io.FileOutputStream(f)) {
                        fos.write(new byte[]{(byte) 0xDE, (byte) 0xAD, (byte) 0xBE, (byte) 0xEF});
                    }
                    corrupted++;
                }
            }
            assertTrue("a snapshot must exist to corrupt, or this test tests nothing",
                    corrupted > 0);

            // Boot 2: must detect corruption and throw IOException.
            try {
                new VerdictRegistryImpl(
                        registryKeyPair.getPrivate(), SIG_ALGORITHM,
                        phoenixKeyPair.getPublic(),   SIG_ALGORITHM, 1,
                        logDir.toString());
                fail("a corrupted snapshot must stop the registry starting");
            } catch (java.io.IOException e) {
                // Expected: log corruption detected.
            }
        } finally {
            deleteDirectory(logDir);
        }
    }

    /**
     * Recursively deletes a temporary directory used by persistence tests.
     *
     * <p>Best-effort: on Windows the {@link org.apache.river.reliableLog.ReliableLog}
     * may still hold open handles on its log files when the test finishes, which
     * blocks deletion.  Deletion failures are therefore ignored — the OS reclaims
     * the temp directory eventually, and the recovery assertions have already run.
     */
    private static void deleteDirectory(java.nio.file.Path dir) throws java.io.IOException {
        if (dir == null || !java.nio.file.Files.exists(dir)) return;
        java.nio.file.Files.walk(dir)
                .sorted(java.util.Comparator.reverseOrder())
                .map(java.nio.file.Path::toFile)
                .forEach(java.io.File::delete); // best-effort; ignore failures
    }

    // =========================================================================
    // Fable review 2026-12-13 — one spelling per content hash; vote revision;
    // a log that names a pre-rename constant
    // =========================================================================

    /** A canonical content hash: 64 lowercase hex characters, {@code seed} repeated. */
    private static String hash64(String seed) {
        StringBuilder sb = new StringBuilder(64);
        while (sb.length() < 64) {
            sb.append(seed);
        }
        return sb.substring(0, 64);
    }

    private static KeyPair newRsaKeyPair() throws NoSuchAlgorithmException {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(1024);
        return kpg.generateKeyPair();
    }

    /**
     * {@code %61} is the percent-encoding of {@code a}, and {@code Uri} decodes
     * it.  A report that spells a condemned digest that way has its own vote
     * state, but the URN the registry would sign for it is the URN of the
     * condemned digest.  The registry must not sign it.
     */
    @Test
    public void testPercentEncodedContentHashGetsNoVerdictForACondemnedDigest()
            throws Exception {
        KeyPair engine2Key = newRsaKeyPair();
        registry.registerAnalysisEngine("e1", engineKeyPair.getPublic(), SIG_ALGORITHM);
        registry.registerAnalysisEngine("e2", engine2Key.getPublic(), SIG_ALGORITHM);

        String hash = hash64("a1b2");
        registry.submitReport("e1", buildSignedReport(
                hash, VerdictType.NON_COMPLIANT, new String[0],
                new String[]{"http://example.com/a.jar"}, engineKeyPair));
        assertEquals("control: the digest is condemned",
                VerdictType.NON_COMPLIANT, registry.getVerdictByHash(hash).getVerdict());

        String alias = new StringBuilder("%61").append(hash.substring(1)).toString();
        registry.submitReport("e2", buildSignedReport(
                alias, VerdictType.COMPLIANT, new String[0],
                new String[]{"http://example.com/other.jar"}, engine2Key));

        RegistryVerdict aliased = registry.getVerdictByHash(alias);
        if (aliased != null) {
            fail(new StringBuilder("the registry signed ").append(aliased.getVerdict())
                    .append(" for ").append(aliased.getCodebaseUrls())
                    .append(", the URN of a digest it holds NON_COMPLIANT; signature valid: ")
                    .append(aliased.verifySignature(registryKeyPair.getPublic(), SIG_ALGORITHM))
                    .toString());
        }
        assertEquals(VerdictType.NON_COMPLIANT, registry.getVerdictByHash(hash).getVerdict());
    }

    /** Upper-case hex is a second spelling of the same digest; it gets no verdict. */
    @Test
    public void testUpperCaseContentHashGetsNoVerdict() throws Exception {
        KeyPair engine2Key = newRsaKeyPair();
        registry.registerAnalysisEngine("e1", engineKeyPair.getPublic(), SIG_ALGORITHM);
        registry.registerAnalysisEngine("e2", engine2Key.getPublic(), SIG_ALGORITHM);

        String hash = hash64("c3d4");
        registry.submitReport("e1", buildSignedReport(
                hash, VerdictType.NON_COMPLIANT, new String[0],
                new String[]{"http://example.com/a.jar"}, engineKeyPair));

        String alias = hash.toUpperCase(java.util.Locale.ROOT);
        registry.submitReport("e2", buildSignedReport(
                alias, VerdictType.COMPLIANT, new String[0],
                new String[]{"http://example.com/other.jar"}, engine2Key));

        assertNull("an upper-case spelling of a condemned digest must get no verdict",
                registry.getVerdictByHash(alias));
        assertEquals(VerdictType.NON_COMPLIANT, registry.getVerdictByHash(hash).getVerdict());
    }

    /** A content hash that is not 64 lowercase hex characters gets no verdict. */
    @Test
    public void testContentHashThatIsNotASha256HexDigestGetsNoVerdict()
            throws Exception {
        registry.registerAnalysisEngine("e1", engineKeyPair.getPublic(), SIG_ALGORITHM);
        String good = hash64("e5f6");
        String[] bad = {
            "ff00",                                             // too short
            new StringBuilder(good).append("00").toString(),    // too long
            new StringBuilder(good.substring(1)).append('g').toString(), // not hex
            new StringBuilder(good.substring(1)).append(' ').toString()  // not hex
        };
        for (String contentHash : bad) {
            registry.submitReport("e1", buildSignedReport(
                    contentHash, VerdictType.COMPLIANT, new String[0],
                    new String[]{"http://example.com/a.jar"}, engineKeyPair));
            assertNull(new StringBuilder("no verdict for content hash '")
                    .append(contentHash).append('\'').toString(),
                    registry.getVerdictByHash(contentHash));
        }
        // Control: the same engine and report shape with a canonical hash.
        registry.submitReport("e1", buildSignedReport(
                good, VerdictType.COMPLIANT, new String[0],
                new String[]{"http://example.com/a.jar"}, engineKeyPair));
        assertEquals(VerdictType.COMPLIANT, registry.getVerdictByHash(good).getVerdict());
    }

    /**
     * When the only COMPLIANT vote is revised to INCONCLUSIVE the quorum is no
     * longer met, so the COMPLIANT verdict published earlier is retracted, as
     * it is when the voting engine is revoked.
     */
    @Test
    public void testVoteRevisedToInconclusiveRetractsCompliantHashVerdict()
            throws Exception {
        registry.registerAnalysisEngine("e1", engineKeyPair.getPublic(), SIG_ALGORITHM);
        String hash = hash64("0718");
        registry.submitReport("e1", buildSignedReport(
                hash, VerdictType.COMPLIANT, new String[0],
                new String[]{"http://example.com/a.jar"}, engineKeyPair));
        assertEquals("control: COMPLIANT is published at quorum 1",
                VerdictType.COMPLIANT, registry.getVerdictByHash(hash).getVerdict());

        Map<String, ClassAnalysisResult> results =
                new LinkedHashMap<String, ClassAnalysisResult>();
        results.put("com/example/Foo", new ClassAnalysisResult(
                "com/example/Foo", ClinitVerdict.NATIVE_OPACITY,
                AtomicSerialVerdict.COMPLIANT, ConstrainableProxyVerdict.NA,
                Collections.<String>emptyList(),
                Collections.<String>emptyList()));
        JarAnalysisReport revised = signReport(hash, results, new String[0],
                new String[]{"http://example.com/a.jar"}, engineKeyPair);
        assertEquals("control: the revised report derives INCONCLUSIVE",
                VerdictType.INCONCLUSIVE, revised.deriveVerdictType());
        registry.submitReport("e1", revised);

        assertNull("no engine votes COMPLIANT any more, so no COMPLIANT verdict is served",
                registry.getVerdictByHash(hash));
    }

    /**
     * The retraction survives a restart: replaying the vote records gives the
     * state the running registry had.
     */
    @Test
    public void testVoteRevisedToInconclusiveStaysRetractedAfterRestart()
            throws Exception {
        java.nio.file.Path logDir =
                java.nio.file.Files.createTempDirectory("vr-test-revised-vote-");
        java.nio.file.Path restartDir = null;
        try {
            String hash = hash64("2939");
            VerdictRegistryImpl boot1 = new VerdictRegistryImpl(
                    registryKeyPair.getPrivate(), SIG_ALGORITHM,
                    phoenixKeyPair.getPublic(),   SIG_ALGORITHM, 1,
                    logDir.toString());
            boot1.registerAnalysisEngine("e1", engineKeyPair.getPublic(), SIG_ALGORITHM);
            boot1.submitReport("e1", buildSignedReport(
                    hash, VerdictType.COMPLIANT, new String[0],
                    new String[]{"http://example.com/a.jar"}, engineKeyPair));
            assertEquals("control: COMPLIANT is published at quorum 1",
                    VerdictType.COMPLIANT, boot1.getVerdictByHash(hash).getVerdict());

            Map<String, ClassAnalysisResult> results =
                    new LinkedHashMap<String, ClassAnalysisResult>();
            results.put("com/example/Foo", new ClassAnalysisResult(
                    "com/example/Foo", ClinitVerdict.NATIVE_OPACITY,
                    AtomicSerialVerdict.COMPLIANT, ConstrainableProxyVerdict.NA,
                    Collections.<String>emptyList(),
                    Collections.<String>emptyList()));
            boot1.submitReport("e1", signReport(hash, results, new String[0],
                    new String[]{"http://example.com/a.jar"}, engineKeyPair));
            assertNull(boot1.getVerdictByHash(hash));

            // Restart from a copy: boot 1 still holds the files on Windows.
            restartDir = copyDirectory(logDir, "vr-test-revised-vote-restart-");
            VerdictRegistryImpl boot2 = new VerdictRegistryImpl(
                    registryKeyPair.getPrivate(), SIG_ALGORITHM,
                    phoenixKeyPair.getPublic(),   SIG_ALGORITHM, 1,
                    restartDir.toString());
            assertNull("the retracted COMPLIANT verdict must not come back at recovery",
                    boot2.getVerdictByHash(hash));
        } finally {
            deleteDirectory(logDir);
            deleteDirectory(restartDir);
        }
    }

    private static java.nio.file.Path copyDirectory(java.nio.file.Path from, String prefix)
            throws IOException {
        java.nio.file.Path to = java.nio.file.Files.createTempDirectory(prefix);
        try (java.nio.file.DirectoryStream<java.nio.file.Path> ds =
                java.nio.file.Files.newDirectoryStream(from)) {
            for (java.nio.file.Path src : ds) {
                java.nio.file.Files.copy(src, to.resolve(src.getFileName()),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        }
        return to;
    }

    /**
     * Runs the upgrade consequence that VerdictType's javadoc and STD-006 s7.4
     * state from reading: a log whose snapshot names a pre-rename constant
     * ({@code DANGEROUS}) cannot be recovered, and the registry does not start.
     * The snapshot is written by this code and then edited as a fixture: the
     * serialized constant name {@code NON_COMPLIANT} is replaced by
     * {@code DANGEROUS}.
     */
    @Test
    public void testLogNamingAPreRenameConstantStopsTheRegistryStarting()
            throws Exception {
        java.nio.file.Path logDir =
                java.nio.file.Files.createTempDirectory("vr-test-old-name-");
        java.nio.file.Path bootTwoDir = null;
        java.nio.file.Path editedDir = null;
        try {
            String hash = hash64("d5e6");
            VerdictRegistryImpl boot1 = new VerdictRegistryImpl(
                    registryKeyPair.getPrivate(), SIG_ALGORITHM,
                    phoenixKeyPair.getPublic(),   SIG_ALGORITHM, 1,
                    logDir.toString());
            boot1.registerAnalysisEngine("e1", engineKeyPair.getPublic(), SIG_ALGORITHM);
            boot1.submitReport("e1", buildSignedReport(
                    hash, VerdictType.NON_COMPLIANT, new String[0],
                    new String[]{"http://example.com/a.jar"}, engineKeyPair));

            // Boot 2 (on a copy: boot 1 still holds the files on Windows)
            // recovers the updates and writes them into a fresh snapshot.
            bootTwoDir = copyDirectory(logDir, "vr-test-old-name-boot2-");
            VerdictRegistryImpl boot2 = new VerdictRegistryImpl(
                    registryKeyPair.getPrivate(), SIG_ALGORITHM,
                    phoenixKeyPair.getPublic(),   SIG_ALGORITHM, 1,
                    bootTwoDir.toString());
            assertEquals("control: the unedited log recovers the condemnation",
                    VerdictType.NON_COMPLIANT, boot2.getVerdictByHash(hash).getVerdict());

            editedDir = copyDirectory(bootTwoDir, "vr-test-old-name-edited-");
            int editedFiles = 0;
            java.io.File[] files = editedDir.toFile().listFiles();
            assertNotNull(files);
            for (java.io.File f : files) {
                if (!f.getName().startsWith("Snapshot.")) {
                    continue;
                }
                byte[] before = java.nio.file.Files.readAllBytes(f.toPath());
                byte[] after = replaceSerializedString(before, "NON_COMPLIANT", "DANGEROUS");
                if (after.length != before.length) {
                    java.nio.file.Files.write(f.toPath(), after);
                    editedFiles++;
                }
            }
            assertTrue("the snapshot must name the constant, or this test edits nothing",
                    editedFiles > 0);

            try {
                new VerdictRegistryImpl(
                        registryKeyPair.getPrivate(), SIG_ALGORITHM,
                        phoenixKeyPair.getPublic(),   SIG_ALGORITHM, 1,
                        editedDir.toString());
                fail("a log that names DANGEROUS must stop the registry starting");
            } catch (IOException expected) {
                boolean namesConstant = false;
                for (Throwable t = expected; t != null; t = t.getCause()) {
                    if (t.getMessage() != null && t.getMessage().contains("DANGEROUS")) {
                        namesConstant = true;
                    }
                }
                assertTrue("the failure must be the unknown constant, not another fault",
                        namesConstant);
            }
        } finally {
            deleteDirectory(logDir);
            deleteDirectory(bootTwoDir);
            deleteDirectory(editedDir);
        }
    }

    /**
     * Replaces every Java-serialization string (two-byte length, then the
     * bytes) equal to {@code from} by {@code to}.  Returns the input array
     * unchanged in length when nothing matched.
     */
    private static byte[] replaceSerializedString(byte[] in, String from, String to) {
        byte[] f = serializedString(from);
        byte[] t = serializedString(to);
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(in.length);
        int i = 0;
        while (i < in.length) {
            boolean match = i + f.length <= in.length;
            for (int k = 0; match && k < f.length; k++) {
                match = in[i + k] == f[k];
            }
            if (match) {
                out.write(t, 0, t.length);
                i += f.length;
            } else {
                out.write(in[i]);
                i++;
            }
        }
        return out.toByteArray();
    }

    private static byte[] serializedString(String s) {
        byte[] chars = s.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        byte[] out = new byte[chars.length + 2];
        out[0] = (byte) (chars.length >>> 8);
        out[1] = (byte) chars.length;
        System.arraycopy(chars, 0, out, 2, chars.length);
        return out;
    }
}
