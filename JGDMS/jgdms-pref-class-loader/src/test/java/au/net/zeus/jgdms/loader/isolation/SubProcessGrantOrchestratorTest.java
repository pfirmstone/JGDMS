/*
 * Copyright 2026 The Apache Software Foundation.
 *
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
package au.net.zeus.jgdms.loader.isolation;

import au.net.zeus.jgdms.api.codebase.RegistryVerdict;
import au.net.zeus.jgdms.api.codebase.VerdictType;
import au.net.zeus.jgdms.api.policy.VerdictPermissionMapper;
import java.io.FilePermission;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.rmi.RemoteException;
import java.security.AllPermission;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Permission;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.PropertyPermission;
import java.util.Set;
import java.security.Principal;
import javax.security.auth.Subject;
import net.jini.security.GrantPermission;
import org.apache.river.api.net.Uri;
import org.apache.river.api.security.PermissionGrant;
import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Tests for {@link SubProcessGrantOrchestrator}: the caller-side wiring from
 * a known verdict to {@link VerdictPermissionMapper#computeSubProcessCeiling}
 * to {@link SubProcessAdminRegistry} to {@link PolicyAdmin#grant}.
 *
 * <p>Built against stubs written for this task (a recording {@link PolicyAdmin}
 * and a fixed {@link SubProcessAdministrable}), per
 * {@code SOW-Smart-Proxy-Isolation-Remaining-Work.md}'s T3 scope: prove the
 * wiring itself is correct, independent of the real {@code PolicyAdmin}
 * grant-application backend (T1) and the real wire-handoff "verdict becomes
 * known" trigger (T2), both still in progress elsewhere. One test
 * ({@link #realAdminGate_nonAdminCallerCannotBypass_viaOrchestrator()}) does
 * compose with the already-landed real {@link SubProcessPolicyAdmin}
 * authentication gate, to prove this class adds no bypass of it.
 *
 * <p><strong>Signature verification (2026-07-20, board second pass).</strong>
 * Every {@link RegistryVerdict} handed to {@link
 * SubProcessGrantOrchestrator#applyVerdictCeiling} is now genuinely signed
 * with {@link #registryKeys}' private key -- mirroring {@link
 * RegistryVerdictSignatureTest}'s own signing helper -- and every {@link
 * SubProcessGrantOrchestrator} constructed here is given {@link
 * #registryKeys}' public key, so every existing "correct end-to-end" test
 * below now also exercises the real signature-verification gate on its happy
 * path, not merely a structurally-valid-but-unverified object. The dedicated
 * forged-verdict tests near the bottom of this file are the actual
 * regression coverage for the gap a board reviewer found: an earlier version
 * of the anti-replay freshness check trusted {@link
 * RegistryVerdict#getTimestamp()} without ever verifying the signature it is
 * part of, so a forged verdict with a fabricated later timestamp and garbage
 * "signature" bytes (no private key involved) sailed straight through.
 */
public class SubProcessGrantOrchestratorTest {

    private static final String HASH =
            "aabbccddeeff00112233445566778899aabbccddeeff00112233445566778899";
    private static final String OTHER_HASH =
            "1122334455667788990011223344556677889900112233445566778899aabb";

    private static final String SIG_ALG = "SHA256withRSA";
    private static final Uri[] VERDICT_URLS =
            { newUri(new StringBuilder("urn:sha256:").append(HASH).toString()) };

    /** The verdict registry's own key pair -- every orchestrator here trusts its public half. */
    private static KeyPair registryKeys;
    /** A DIFFERENT key pair, standing in for an attacker/imposter registry. */
    private static KeyPair wrongKeys;

    @BeforeClass
    public static void generateKeys() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        registryKeys = kpg.generateKeyPair();
        wrongKeys = kpg.generateKeyPair();
    }

    private static Uri newUri(String s) {
        try {
            return new Uri(s);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    /** The registry's authoritative canonical DER TBS (order-significant), same source of truth
     *  {@link RegistryVerdict#verifySignature} itself reconstructs from. */
    private static byte[] canonicalBytes(VerdictType type, long timestamp) {
        String[] urlStrings = new String[VERDICT_URLS.length];
        for (int i = 0; i < VERDICT_URLS.length; i++) {
            urlStrings[i] = VERDICT_URLS[i].toString();
        }
        return RegistryVerdict.signedContent(urlStrings, type, timestamp);
    }

    private static byte[] sign(PrivateKey key, byte[] data) {
        try {
            Signature sig = Signature.getInstance(SIG_ALG);
            sig.initSign(key);
            sig.update(data);
            return sig.sign();
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    /** A genuinely, correctly signed verdict -- what a real {@code VerdictRegistry} would issue. */
    private static RegistryVerdict verdict(VerdictType t) {
        return verdictAt(t, 1L);
    }

    /**
     * A genuinely signed COMPLIANT verdict whose content address is
     * {@code urn:sha256:<hash>}: since CL-ATOMICDER-0014 the orchestrator
     * applies a verdict only to the hash it names, so a test that applies a
     * ceiling to a second jar needs a verdict for that jar.
     */
    private static RegistryVerdict verdictForHashAt(String hash, long timestamp) {
        try {
            Uri[] urls = { newUri(new StringBuilder("urn:sha256:").append(hash).toString()) };
            byte[] signature = sign(registryKeys.getPrivate(), RegistryVerdict.signedContent(
                    new String[]{ urls[0].toString() }, VerdictType.COMPLIANT, timestamp));
            return new RegistryVerdict(urls, VerdictType.COMPLIANT, timestamp, signature);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static RegistryVerdict verdictAt(VerdictType t, long timestamp) {
        try {
            byte[] signature = sign(registryKeys.getPrivate(), canonicalBytes(t, timestamp));
            return new RegistryVerdict(VERDICT_URLS, t, timestamp, signature);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    /**
     * A FORGED verdict: structurally well-formed (passes {@code
     * RegistryVerdict}'s own {@code check(GetArg)}), carries whatever
     * timestamp the forger wants, but the "signature" bytes are not produced
     * by any private key at all -- exactly the board reviewer's probe shape
     * (arbitrary garbage bytes, same length ballpark as a real RSA signature
     * so it isn't rejected purely on size).
     */
    private static RegistryVerdict forgedVerdictAt(VerdictType t, long timestamp) {
        byte[] garbage = new byte[256];
        Arrays.fill(garbage, (byte) 0x5A);
        // Perturb it so it isn't a suspiciously-uniform block; still not a
        // real signature over anything, and still not derived from any key.
        garbage[0] = (byte) (timestamp & 0xFF);
        garbage[1] = (byte) t.ordinal();
        return new RegistryVerdict(VERDICT_URLS, t, timestamp, garbage);
    }

    /** A verdict genuinely signed, but by the WRONG private key (an imposter registry). */
    private static RegistryVerdict wrongKeySignedVerdictAt(VerdictType t, long timestamp) {
        byte[] signature = sign(wrongKeys.getPrivate(), canonicalBytes(t, timestamp));
        return new RegistryVerdict(VERDICT_URLS, t, timestamp, signature);
    }

    private static SubProcessGrantOrchestrator orchestrator(SubProcessAdminRegistry registry) {
        return new SubProcessGrantOrchestrator(registry, registryKeys.getPublic(), SIG_ALG);
    }

    private static Set<Permission> set(Permission[] p) {
        return new HashSet<Permission>(Arrays.asList(p));
    }

    private static IsolationPoolingKey key(String spiffeId) {
        try {
            return IsolationPoolingKey.derive(new Principal[]{ principal(spiffeId) });
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static Principal principal(final String n) {
        return new Principal() {
            public String getName() { return n; }
            public boolean equals(Object o) {
                return o instanceof Principal && n.equals(((Principal) o).getName());
            }
            public int hashCode() { return n.hashCode(); }
            public String toString() { return n; }
        };
    }

    /** Stub {@link PolicyAdmin} written for this task: records every grant. */
    static final class RecordingPolicyAdmin implements PolicyAdmin {
        final List<PermissionGrant> grants = new ArrayList<PermissionGrant>();
        public void grant(PermissionGrant g) { grants.add(g); }
        public void refresh() { }
        public PermissionGrant[] getGrants() {
            return grants.toArray(new PermissionGrant[grants.size()]);
        }
    }

    /**
     * Stub {@link SubProcessAdministrable} written for this task: hands back a
     * fixed {@link PolicyAdmin} unconditionally (no authentication gate of its
     * own -- deliberately, so these tests isolate the orchestrator's own
     * wiring from T2's real authentication mechanism, which is exercised
     * separately in {@link #realAdminGate_nonAdminCallerCannotBypass_viaOrchestrator()}).
     */
    static final class FixedSubProcessAdministrable implements SubProcessAdministrable {
        private final PolicyAdmin policyAdmin;
        FixedSubProcessAdministrable(PolicyAdmin policyAdmin) {
            this.policyAdmin = policyAdmin;
        }
        public PolicyAdmin getSubProcessPolicyAdmin() throws RemoteException {
            return policyAdmin;
        }
    }

    // ------------------------------------------------------ construction

    @Test(expected = NullPointerException.class)
    public void constructor_nullRegistry_rejected() {
        new SubProcessGrantOrchestrator(null, registryKeys.getPublic(), SIG_ALG);
    }

    @Test(expected = NullPointerException.class)
    public void constructor_nullPublicKey_rejected() {
        new SubProcessGrantOrchestrator(new SubProcessAdminRegistry(), null, SIG_ALG);
    }

    @Test(expected = NullPointerException.class)
    public void constructor_nullSigAlgorithm_rejected() {
        new SubProcessGrantOrchestrator(
                new SubProcessAdminRegistry(), registryKeys.getPublic(), null);
    }

    @Test(expected = IllegalArgumentException.class)
    public void constructor_emptySigAlgorithm_rejected() {
        new SubProcessGrantOrchestrator(
                new SubProcessAdminRegistry(), registryKeys.getPublic(), "   ");
    }

    @Test(expected = NullPointerException.class)
    public void applyVerdictCeiling_nullTargetKey_rejected() throws Exception {
        SubProcessGrantOrchestrator o = orchestrator(new SubProcessAdminRegistry());
        o.applyVerdictCeiling(null, verdict(VerdictType.COMPLIANT), HASH,
                new Permission[0], new GrantPermission(new AllPermission()), false);
    }

    @Test(expected = NullPointerException.class)
    public void applyVerdictCeiling_nullVerdict_rejected() throws Exception {
        SubProcessGrantOrchestrator o = orchestrator(new SubProcessAdminRegistry());
        o.applyVerdictCeiling(key("spiffe://example/workload/target"), null, HASH,
                new Permission[0], new GrantPermission(new AllPermission()), false);
    }

    // ------------------------------------------------ correct end-to-end

    @Test
    public void compliantVerdict_pushesExactMapperCeiling_toRegisteredTarget()
            throws Exception {
        Permission need = new PropertyPermission("java.version", "read");
        GrantPermission caller = new GrantPermission(need);
        Permission[] declaredNeeds = new Permission[]{ need };

        // Independently-derived oracle: what the (already-tested) mapper
        // itself would compute, so this test does not just re-implement the
        // mapper's own expectations.
        Permission[] expected = VerdictPermissionMapper.computeSubProcessCeiling(
                verdict(VerdictType.COMPLIANT), HASH, declaredNeeds, caller, false);
        assertTrue("test sanity: expect a non-empty ceiling", expected.length > 0);

        SubProcessAdminRegistry registry = new SubProcessAdminRegistry();
        IsolationPoolingKey target = key("spiffe://example/workload/target");
        RecordingPolicyAdmin recording = new RecordingPolicyAdmin();
        registry.register(target, new FixedSubProcessAdministrable(recording));

        SubProcessGrantOrchestrator orchestrator = orchestrator(registry);
        Permission[] returned = orchestrator.applyVerdictCeiling(
                target, verdict(VerdictType.COMPLIANT), HASH, declaredNeeds, caller, false);

        assertEquals("returned ceiling must be exactly the mapper's own output",
                set(expected), set(returned));

        assertEquals("exactly one grant must have been pushed",
                1, recording.grants.size());
        PermissionGrant pushed = recording.grants.get(0);
        assertEquals("the pushed grant's permissions must be exactly the"
                + " mapper's ceiling -- no additional judgment at this layer",
                set(expected), new HashSet<Permission>(pushed.getPermissions()));
    }

    @Test
    public void craftedBroadDeclaredNeeds_stillClampedToCallerGrant_endToEnd()
            throws Exception {
        // Mirrors VerdictPermissionMapperTest's key adversarial probe, but
        // exercised through the full orchestrator wiring: nothing added
        // between the mapper's output and what actually gets pushed.
        GrantPermission caller =
                new GrantPermission(new PropertyPermission("java.version", "read"));
        Permission[] declared = new Permission[]{
            new FilePermission("/", "read,write,execute,delete"),
            new AllPermission(),
            new PropertyPermission("java.version", "read")
        };

        SubProcessAdminRegistry registry = new SubProcessAdminRegistry();
        IsolationPoolingKey target = key("spiffe://example/workload/target");
        RecordingPolicyAdmin recording = new RecordingPolicyAdmin();
        registry.register(target, new FixedSubProcessAdministrable(recording));

        SubProcessGrantOrchestrator orchestrator = orchestrator(registry);
        Permission[] returned = orchestrator.applyVerdictCeiling(
                target, verdict(VerdictType.COMPLIANT), HASH, declared, caller, false);

        Set<Permission> expected = set(new Permission[]{
            new PropertyPermission("java.version", "read") });
        assertEquals(expected, set(returned));
        assertEquals(expected,
                new HashSet<Permission>(recording.grants.get(0).getPermissions()));
        for (Permission p : returned) {
            assertFalse(p instanceof AllPermission);
            assertFalse(p instanceof FilePermission);
        }
    }

    @Test
    public void inconclusiveNoTolerance_pushesEmptyCeilingVerbatim()
            throws Exception {
        // Even a zero-permission ceiling is pushed as-is (never silently
        // "upgraded" or skipped in a way that would hide what the mapper
        // actually decided).
        GrantPermission caller = new GrantPermission(new AllPermission());
        Permission[] declared = new Permission[]{
            new PropertyPermission("java.version", "read") };

        SubProcessAdminRegistry registry = new SubProcessAdminRegistry();
        IsolationPoolingKey target = key("spiffe://example/workload/target");
        RecordingPolicyAdmin recording = new RecordingPolicyAdmin();
        registry.register(target, new FixedSubProcessAdministrable(recording));

        SubProcessGrantOrchestrator orchestrator = orchestrator(registry);
        Permission[] returned = orchestrator.applyVerdictCeiling(
                target, verdict(VerdictType.INCONCLUSIVE), HASH, declared, caller,
                /* inconclusiveToleranceGranted */ false);

        assertEquals(0, returned.length);
        assertEquals(1, recording.grants.size());
        assertEquals(0, recording.grants.get(0).getPermissions().size());
    }

    @Test(expected = IllegalStateException.class)
    public void nonCompliantVerdict_failsFast_neverReachesGrant() throws Exception {
        SubProcessAdminRegistry registry = new SubProcessAdminRegistry();
        IsolationPoolingKey target = key("spiffe://example/workload/target");
        RecordingPolicyAdmin recording = new RecordingPolicyAdmin();
        registry.register(target, new FixedSubProcessAdministrable(recording));

        SubProcessGrantOrchestrator orchestrator = orchestrator(registry);
        try {
            orchestrator.applyVerdictCeiling(
                    target, verdict(VerdictType.NON_COMPLIANT), HASH,
                    new Permission[]{ new PropertyPermission("java.version", "read") },
                    new GrantPermission(new AllPermission()), true);
        } finally {
            assertEquals("a NON_COMPLIANT verdict must never reach PolicyAdmin.grant",
                    0, recording.grants.size());
        }
    }

    // ------------------------------------------------- canonical-key-only

    @Test(expected = IllegalStateException.class)
    public void unregisteredKey_failsClosed_neverGuessesAnotherTarget()
            throws Exception {
        SubProcessAdminRegistry registry = new SubProcessAdminRegistry();
        // Register a DIFFERENT key only.
        registry.register(key("spiffe://example/workload/other"),
                new FixedSubProcessAdministrable(new RecordingPolicyAdmin()));

        SubProcessGrantOrchestrator orchestrator = orchestrator(registry);
        orchestrator.applyVerdictCeiling(
                key("spiffe://example/workload/unregistered"),
                verdict(VerdictType.COMPLIANT), HASH,
                new Permission[]{ new PropertyPermission("java.version", "read") },
                new GrantPermission(new AllPermission()), false);
    }

    @Test
    public void wrongKey_neverReachesTheOtherSubprocessesGrant() throws Exception {
        // Two distinct subprocesses registered; targeting one must never
        // touch the other's PolicyAdmin -- the canonical key is the only
        // routing signal.
        SubProcessAdminRegistry registry = new SubProcessAdminRegistry();
        IsolationPoolingKey keyA = key("spiffe://example/workload/a");
        IsolationPoolingKey keyB = key("spiffe://example/workload/b");
        RecordingPolicyAdmin recordingA = new RecordingPolicyAdmin();
        RecordingPolicyAdmin recordingB = new RecordingPolicyAdmin();
        registry.register(keyA, new FixedSubProcessAdministrable(recordingA));
        registry.register(keyB, new FixedSubProcessAdministrable(recordingB));

        SubProcessGrantOrchestrator orchestrator = orchestrator(registry);
        orchestrator.applyVerdictCeiling(
                keyA, verdict(VerdictType.COMPLIANT), HASH,
                new Permission[]{ new PropertyPermission("java.version", "read") },
                new GrantPermission(new PropertyPermission("java.version", "read")),
                false);

        assertEquals("the targeted subprocess must receive the grant",
                1, recordingA.grants.size());
        assertEquals("a non-targeted subprocess must receive nothing",
                0, recordingB.grants.size());
    }

    /**
     * Self-probe (mirrors the task's own "self-test before you call it done"
     * requirement): the only public entry point capable of reaching a
     * {@link PolicyAdmin#grant} is {@code applyVerdictCeiling(IsolationPoolingKey,
     * ...)}. There must be no sibling public method accepting a raw
     * {@code String}/{@code Object} id, a {@link PolicyAdmin}, or a
     * {@link SubProcessAdministrable} directly -- any such overload would be
     * exactly the spoofable target-id shortcut
     * {@code SOW-Smart-Proxy-Isolation-Remaining-Work.md} &sect;2 rules out.
     * A future edit that adds such an overload fails this test.
     */
    @Test
    public void selfProbe_noAlternatePublicRouteToGrant_bypassingTheCanonicalKey() {
        Method[] methods = SubProcessGrantOrchestrator.class.getDeclaredMethods();
        List<Method> publicNonStatic = new ArrayList<Method>();
        for (Method m : methods) {
            if (Modifier.isPublic(m.getModifiers())) {
                publicNonStatic.add(m);
            }
        }
        assertEquals("exactly one public method is expected on this class"
                + " (the canonical-key-only entry point); a second public"
                + " method is a candidate spoofable-target-id bypass and must"
                + " be justified explicitly, not added incidentally: "
                + publicNonStatic,
                1, publicNonStatic.size());
        Method only = publicNonStatic.get(0);
        assertEquals("applyVerdictCeiling", only.getName());
        Class<?>[] params = only.getParameterTypes();
        assertEquals("routing must be through the canonical pooling key,"
                + " the first parameter", IsolationPoolingKey.class, params[0]);
        // The remaining parameters (verdict, contentHash, declaredNeeds,
        // callerGrantCeiling, inconclusiveToleranceGranted) feed the mapper's
        // OWN documented inputs -- contentHash is a String, but it identifies
        // the JAR the ceiling is being computed/scoped for, never a
        // subprocess/routing target, so a String parameter here is not itself
        // a violation. What must never appear is a parameter that could
        // substitute for -- or shortcut around -- the canonical-key lookup.
        for (int i = 1; i < params.length; i++) {
            assertNotEquals("no parameter after the canonical key may itself"
                    + " be a target-identifying handle",
                    PolicyAdmin.class, params[i]);
            assertNotEquals(SubProcessAdministrable.class, params[i]);
            assertNotEquals(SubProcessHandle.class, params[i]);
        }
    }

    // --------------------------------------- composes with the real T2 gate

    /** Injectable caller identity, mirroring {@code IsolationSecurityCriticalTest}. */
    static final class Caller implements AdminPrincipalAuthenticator.CallerIdentity {
        volatile Subject subject;
        public Subject current() { return subject; }
    }

    private static Subject subjectWith(Principal... ps) {
        Set<Principal> set = new LinkedHashSet<Principal>(Arrays.asList(ps));
        return new Subject(true, set, Collections.<Object>emptySet(),
                Collections.<Object>emptySet());
    }

    /**
     * Composes {@link SubProcessGrantOrchestrator} with the real, already-
     * landed {@link SubProcessPolicyAdmin} authentication gate (not a stub) to
     * prove the orchestrator adds no bypass of it: an unauthenticated caller
     * must be refused by the real gate exactly as it would be if invoked
     * directly, and the underlying backing must see zero grant calls.
     */
    @Test
    public void realAdminGate_nonAdminCallerCannotBypass_viaOrchestrator()
            throws Exception {
        // 2026-07-20 board finding fix: AdminPrincipalAuthenticator now
        // requires an installed SecurityManager before it will trust ANY
        // ambient Subject -- without one it refuses even a genuinely
        // authenticated admin (see IsolationSecurityCriticalTest for that
        // dedicated coverage). This test is about the orchestrator adding no
        // bypass of the real gate, not about the SecurityManager-presence
        // check itself, so a permissive SecurityManager is installed for the
        // duration of the test.
        SecurityManager previous = System.getSecurityManager();
        try {
            System.setSecurityManager(new SecurityManager() {
                @Override public void checkPermission(Permission perm) { }
                @Override public void checkPermission(Permission perm, Object ctx) { }
            });
        } catch (UnsupportedOperationException noAllowFlag) {
            Assume.assumeNoException(
                    "needs -Djava.security.manager=allow", noAllowFlag);
            return;
        }
        try {
            Principal admin = principal("spiffe://ctrl/admin");
            RecordingPolicyAdmin backing = new RecordingPolicyAdmin();
            Caller caller = new Caller(); // unauthenticated: subject == null

            SubProcessPolicyAdmin realAdminSurface =
                    new SubProcessPolicyAdmin(admin, backing, caller);

            SubProcessAdminRegistry registry = new SubProcessAdminRegistry();
            IsolationPoolingKey target = key("spiffe://example/workload/target");
            registry.register(target, realAdminSurface);

            SubProcessGrantOrchestrator orchestrator = orchestrator(registry);

            try {
                orchestrator.applyVerdictCeiling(
                        target, verdict(VerdictType.COMPLIANT), HASH,
                        new Permission[]{ new PropertyPermission("java.version", "read") },
                        new GrantPermission(new PropertyPermission("java.version", "read")),
                        false);
                fail("an unauthenticated caller must be refused by the real T2"
                        + " admin gate; the orchestrator must not bypass it");
            } catch (SecurityException expected) {
                // good: the real gate's own fail-closed check fired, unchanged.
            }
            assertEquals("no grant may reach the backing without authenticating"
                    + " as the admin principal",
                    0, backing.grants.size());

            // Now authenticate as the real admin principal and confirm the same
            // orchestrator call succeeds end-to-end through the real gate.
            caller.subject = subjectWith(admin);
            Permission[] returned = orchestrator.applyVerdictCeiling(
                    target, verdict(VerdictType.COMPLIANT), HASH,
                    new Permission[]{ new PropertyPermission("java.version", "read") },
                    new GrantPermission(new PropertyPermission("java.version", "read")),
                    false);
            assertEquals(1, returned.length);
            assertEquals(1, backing.grants.size());
        } finally {
            // Some JDKs (e.g. the DirtyChai build) refuse to revert an
            // installed SecurityManager back to null once one has been set.
            if (previous != null) {
                System.setSecurityManager(previous);
            }
        }
    }

    // ---------------------------------------------------- digest scoping

    @Test
    public void differentContentHash_producesIndependentlyScopedGrants()
            throws Exception {
        // Two verdicts for two different JARs pushed to the same subprocess
        // must not be conflated into one shared-scope grant; each push is
        // scoped to its own contentHash.
        SubProcessAdminRegistry registry = new SubProcessAdminRegistry();
        IsolationPoolingKey target = key("spiffe://example/workload/target");
        RecordingPolicyAdmin recording = new RecordingPolicyAdmin();
        registry.register(target, new FixedSubProcessAdministrable(recording));
        SubProcessGrantOrchestrator orchestrator = orchestrator(registry);

        GrantPermission caller =
                new GrantPermission(new PropertyPermission("java.version", "read"));
        Permission[] declared = new Permission[]{
            new PropertyPermission("java.version", "read") };

        orchestrator.applyVerdictCeiling(
                target, verdict(VerdictType.COMPLIANT), HASH, declared, caller, false);
        orchestrator.applyVerdictCeiling(
                target, verdictForHashAt(OTHER_HASH, 1L), OTHER_HASH, declared, caller, false);

        assertEquals(2, recording.grants.size());
        // Distinct digest-scoped grants are not equal to one another even
        // though their permission sets are identical.
        assertNotEquals("grants scoped to different content hashes must not"
                + " be treated as the same grant",
                recording.grants.get(0), recording.grants.get(1));
    }

    // ------------------------------------- anti-replay / freshness gate
    // (2026-07-20 T4 adversarial-pass Finding 2)

    /**
     * <strong>Finding 2 reproduction / closure.</strong> A board reviewer
     * proved that resubmitting a byte-for-byte identical {@code
     * applyVerdictCeiling} call -- same target, same verdict, same
     * contentHash -- silently reinstated a ceiling after it had already,
     * correctly, expired. This test doesn't need a real lease/TTL to prove
     * the point: it proves the narrower, sufficient claim that the SAME
     * verdict object (hence the same signed timestamp) applied twice to the
     * SAME (targetKey, contentHash) pair is refused the second time --
     * exactly what stops a resend of old, already-processed verdict bytes
     * from ever reaching {@link PolicyAdmin#grant} again.
     */
    @Test
    public void replayedIdenticalVerdict_sameTargetAndHash_refusedSecondTime()
            throws Exception {
        SubProcessAdminRegistry registry = new SubProcessAdminRegistry();
        IsolationPoolingKey target = key("spiffe://example/workload/target");
        RecordingPolicyAdmin recording = new RecordingPolicyAdmin();
        registry.register(target, new FixedSubProcessAdministrable(recording));
        SubProcessGrantOrchestrator orchestrator = orchestrator(registry);

        GrantPermission caller =
                new GrantPermission(new PropertyPermission("java.version", "read"));
        Permission[] declared = new Permission[]{
            new PropertyPermission("java.version", "read") };
        RegistryVerdict v = verdictAt(VerdictType.COMPLIANT, 1_000L);

        // First application: genuinely new (no prior generation recorded for
        // this target+hash) -- must succeed.
        orchestrator.applyVerdictCeiling(target, v, HASH, declared, caller, false);
        assertEquals(1, recording.grants.size());

        // Byte-for-byte identical resubmission (same verdict object, same
        // timestamp, same target, same contentHash): must be refused, fail
        // closed, and must never reach PolicyAdmin.grant a second time.
        try {
            orchestrator.applyVerdictCeiling(target, v, HASH, declared, caller, false);
            fail("a replayed/identical verdict re-application must be refused");
        } catch (SecurityException expected) {
            // correct: fail-closed anti-replay guard.
        }
        assertEquals("the replayed call must never have reached PolicyAdmin.grant",
                1, recording.grants.size());
    }

    /**
     * A genuinely fresher re-verdict (a strictly later signed timestamp) for
     * the exact same target+contentHash pair must be accepted, not confused
     * with a replay -- this is the "re-verdict" case Finding 1's supersession
     * fix (at T1) depends on actually being able to reach {@code
     * PolicyAdmin.grant} in the first place.
     */
    @Test
    public void freshRVerdict_laterTimestamp_sameTargetAndHash_isAccepted()
            throws Exception {
        SubProcessAdminRegistry registry = new SubProcessAdminRegistry();
        IsolationPoolingKey target = key("spiffe://example/workload/target");
        RecordingPolicyAdmin recording = new RecordingPolicyAdmin();
        registry.register(target, new FixedSubProcessAdministrable(recording));
        SubProcessGrantOrchestrator orchestrator = orchestrator(registry);

        GrantPermission caller =
                new GrantPermission(new PropertyPermission("java.version", "read"));
        Permission[] declared = new Permission[]{
            new PropertyPermission("java.version", "read") };

        orchestrator.applyVerdictCeiling(
                target, verdictAt(VerdictType.COMPLIANT, 1_000L), HASH, declared, caller, false);
        // Strictly later timestamp: a genuine re-verdict, not a replay.
        orchestrator.applyVerdictCeiling(
                target, verdictAt(VerdictType.COMPLIANT, 2_000L), HASH, declared, caller, false);

        assertEquals("a strictly-fresher re-verdict for the same target+hash"
                + " must be accepted, not treated as a replay",
                2, recording.grants.size());
    }

    /**
     * An older (or equal) timestamp for the same target+hash must be refused
     * even when it did NOT arrive from a literal byte-for-byte resend of a
     * previous call's arguments -- staleness, not merely object identity, is
     * the guard.
     */
    @Test(expected = SecurityException.class)
    public void staleVerdict_earlierTimestamp_sameTargetAndHash_isRefused()
            throws Exception {
        SubProcessAdminRegistry registry = new SubProcessAdminRegistry();
        IsolationPoolingKey target = key("spiffe://example/workload/target");
        RecordingPolicyAdmin recording = new RecordingPolicyAdmin();
        registry.register(target, new FixedSubProcessAdministrable(recording));
        SubProcessGrantOrchestrator orchestrator = orchestrator(registry);

        GrantPermission caller =
                new GrantPermission(new PropertyPermission("java.version", "read"));
        Permission[] declared = new Permission[]{
            new PropertyPermission("java.version", "read") };

        orchestrator.applyVerdictCeiling(
                target, verdictAt(VerdictType.COMPLIANT, 5_000L), HASH, declared, caller, false);
        // An OLDER timestamp than what's already been applied: refused.
        orchestrator.applyVerdictCeiling(
                target, verdictAt(VerdictType.COMPLIANT, 4_000L), HASH, declared, caller, false);
    }

    /**
     * A first-time application for a given target+contentHash pair must
     * never be rejected merely because SOME other (target, contentHash) pair
     * already has a recorded generation -- the freshness gate is scoped
     * exactly to the pair, not global. Also confirms two DIFFERENT targets
     * legitimately applying the identical verdict (identical timestamp) to
     * two different subprocesses -- a plausible "same JAR pooled twice" case
     * -- never falsely contend with one another.
     */
    @Test
    public void firstTimeGrant_neverRejected_evenAfterUnrelatedPairRecorded()
            throws Exception {
        SubProcessAdminRegistry registry = new SubProcessAdminRegistry();
        IsolationPoolingKey targetA = key("spiffe://example/workload/a");
        IsolationPoolingKey targetB = key("spiffe://example/workload/b");
        RecordingPolicyAdmin recordingA = new RecordingPolicyAdmin();
        RecordingPolicyAdmin recordingB = new RecordingPolicyAdmin();
        registry.register(targetA, new FixedSubProcessAdministrable(recordingA));
        registry.register(targetB, new FixedSubProcessAdministrable(recordingB));
        SubProcessGrantOrchestrator orchestrator = orchestrator(registry);

        GrantPermission caller =
                new GrantPermission(new PropertyPermission("java.version", "read"));
        Permission[] declared = new Permission[]{
            new PropertyPermission("java.version", "read") };
        RegistryVerdict sameVerdict = verdictAt(VerdictType.COMPLIANT, 42L);

        // Record a generation for (targetA, HASH).
        orchestrator.applyVerdictCeiling(targetA, sameVerdict, HASH, declared, caller, false);
        assertEquals(1, recordingA.grants.size());

        // A DIFFERENT target, same verdict/timestamp, same contentHash: this
        // is target B's OWN first-time application, not a replay against B.
        orchestrator.applyVerdictCeiling(targetB, sameVerdict, HASH, declared, caller, false);
        assertEquals("a different target's first-time application must never"
                + " be rejected because of an unrelated target's recorded"
                + " generation", 1, recordingB.grants.size());

        // Likewise, the SAME target but a DIFFERENT contentHash: target A's
        // own first-time application for that other JAR.
        orchestrator.applyVerdictCeiling(targetA, verdictForHashAt(OTHER_HASH, 42L), OTHER_HASH,
                declared, caller, false);
        assertEquals("a different contentHash on the SAME target must never"
                + " be rejected because of an unrelated contentHash's"
                + " recorded generation", 2, recordingA.grants.size());
    }

    /**
     * A call refused further downstream (here: an unregistered target) must
     * NOT consume the freshness slot -- a legitimate retry of the identical
     * verdict, once the precondition is fixed, must still succeed.
     */
    @Test
    public void refusedAttempt_neverConsumesFreshnessSlot_legitimateRetrySucceeds()
            throws Exception {
        SubProcessAdminRegistry registry = new SubProcessAdminRegistry();
        IsolationPoolingKey target = key("spiffe://example/workload/target");
        SubProcessGrantOrchestrator orchestrator = orchestrator(registry);

        GrantPermission caller =
                new GrantPermission(new PropertyPermission("java.version", "read"));
        Permission[] declared = new Permission[]{
            new PropertyPermission("java.version", "read") };
        RegistryVerdict v = verdictAt(VerdictType.COMPLIANT, 7L);

        // First attempt: target not registered yet -- fails closed, upstream
        // of the freshness gate's own downstream effects.
        try {
            orchestrator.applyVerdictCeiling(target, v, HASH, declared, caller, false);
            fail("expected IllegalStateException: target not yet registered");
        } catch (IllegalStateException expected) {
            // correct
        }

        // Now register the target and retry with the SAME verdict object --
        // must succeed: the earlier failed attempt must not have consumed
        // the freshness slot for (target, HASH).
        RecordingPolicyAdmin recording = new RecordingPolicyAdmin();
        registry.register(target, new FixedSubProcessAdministrable(recording));
        orchestrator.applyVerdictCeiling(target, v, HASH, declared, caller, false);
        assertEquals("a legitimate retry of the same verdict after an upstream"
                + " failure must not be mistaken for a replay",
                1, recording.grants.size());
    }

    // ------------------------------------- forged-signature rejection
    // (2026-07-20 board second pass: the actual reported gap)

    /**
     * <strong>The exact scenario the board reviewer proved.</strong> A
     * genuine verdict is applied at t=1000 (succeeds). The reviewer then
     * built a FORGED verdict using the same public {@link RegistryVerdict}
     * constructor this test suite's own {@link #verdictAt} helper uses: a
     * later timestamp (t=1001) and fresh garbage "signature" bytes, with no
     * private key involved anywhere. Before the fix, this sailed through the
     * freshness gate exactly as if it were a legitimate fresher re-verdict,
     * because nothing in the call chain verified the signature before
     * trusting {@code getTimestamp()}. After the fix, signature verification
     * runs first and refuses it -- the forged verdict must never reach {@link
     * PolicyAdmin#grant}, regardless of how favorable its (fabricated)
     * timestamp looks to the freshness check.
     */
    @Test
    public void forgedVerdict_laterTimestamp_garbageSignature_isRefused_evenThoughFresher()
            throws Exception {
        SubProcessAdminRegistry registry = new SubProcessAdminRegistry();
        IsolationPoolingKey target = key("spiffe://example/workload/target");
        RecordingPolicyAdmin recording = new RecordingPolicyAdmin();
        registry.register(target, new FixedSubProcessAdministrable(recording));
        SubProcessGrantOrchestrator orchestrator = orchestrator(registry);

        GrantPermission caller =
                new GrantPermission(new PropertyPermission("java.version", "read"));
        Permission[] declared = new Permission[]{
            new PropertyPermission("java.version", "read") };

        // Genuine verdict at t=1000: succeeds.
        orchestrator.applyVerdictCeiling(
                target, verdictAt(VerdictType.COMPLIANT, 1_000L), HASH, declared, caller, false);
        assertEquals(1, recording.grants.size());

        // Forged verdict at t=1001 -- fresher than the recorded generation,
        // which is exactly why the freshness check ALONE would have let it
        // through; the signature-verification gate must catch it instead.
        RegistryVerdict forged = forgedVerdictAt(VerdictType.COMPLIANT, 1_001L);
        assertFalse("test sanity: the forged verdict's signature must not"
                + " actually verify",
                forged.verifySignature(registryKeys.getPublic(), SIG_ALG));

        try {
            orchestrator.applyVerdictCeiling(target, forged, HASH, declared, caller, false);
            fail("a forged verdict (garbage signature, no private key) must be"
                    + " refused regardless of how fresh its fabricated"
                    + " timestamp looks");
        } catch (SecurityException expected) {
            // correct: fail-closed signature-verification guard.
        }
        assertEquals("the forged verdict must never have reached PolicyAdmin.grant"
                + " -- it must not silently reinstate/advance the ceiling",
                1, recording.grants.size());
    }

    /**
     * The signature gate is unconditional, not merely "kicks in on a
     * second/replay attempt": even a FIRST-EVER application for a target and
     * contentHash pair (no prior recorded generation at all) must be refused
     * if the verdict's signature doesn't verify. This proves signature
     * verification is checked before, and independent of, the freshness
     * comparison -- not a side effect of it.
     */
    @Test
    public void forgedVerdict_asFirstEverApplication_isRefused() throws Exception {
        SubProcessAdminRegistry registry = new SubProcessAdminRegistry();
        IsolationPoolingKey target = key("spiffe://example/workload/target");
        RecordingPolicyAdmin recording = new RecordingPolicyAdmin();
        registry.register(target, new FixedSubProcessAdministrable(recording));
        SubProcessGrantOrchestrator orchestrator = orchestrator(registry);

        GrantPermission caller =
                new GrantPermission(new PropertyPermission("java.version", "read"));
        Permission[] declared = new Permission[]{
            new PropertyPermission("java.version", "read") };

        try {
            orchestrator.applyVerdictCeiling(
                    target, forgedVerdictAt(VerdictType.COMPLIANT, 1L), HASH, declared, caller, false);
            fail("a forged verdict must be refused even as a first-ever"
                    + " application, with no prior generation to compare against");
        } catch (SecurityException expected) {
            // correct
        }
        assertEquals(0, recording.grants.size());
    }

    /**
     * Belt-and-suspenders: a verdict genuinely signed, but by the WRONG
     * private key (an imposter registry, not a garbage-bytes forger), must
     * also be refused -- {@code verifySignature} is checked against THIS
     * orchestrator's own configured public key, not merely "some signature
     * that parses".
     */
    @Test
    public void verdictSignedByWrongKey_isRefused() throws Exception {
        SubProcessAdminRegistry registry = new SubProcessAdminRegistry();
        IsolationPoolingKey target = key("spiffe://example/workload/target");
        RecordingPolicyAdmin recording = new RecordingPolicyAdmin();
        registry.register(target, new FixedSubProcessAdministrable(recording));
        SubProcessGrantOrchestrator orchestrator = orchestrator(registry);

        GrantPermission caller =
                new GrantPermission(new PropertyPermission("java.version", "read"));
        Permission[] declared = new Permission[]{
            new PropertyPermission("java.version", "read") };

        RegistryVerdict wrongKeySigned = wrongKeySignedVerdictAt(VerdictType.COMPLIANT, 1L);
        assertFalse("test sanity: a genuine signature from the WRONG key must"
                + " not verify against the registry's real public key",
                wrongKeySigned.verifySignature(registryKeys.getPublic(), SIG_ALG));

        try {
            orchestrator.applyVerdictCeiling(target, wrongKeySigned, HASH, declared, caller, false);
            fail("a verdict signed by a key other than the configured registry"
                    + " key must be refused");
        } catch (SecurityException expected) {
            // correct
        }
        assertEquals(0, recording.grants.size());
    }
}
