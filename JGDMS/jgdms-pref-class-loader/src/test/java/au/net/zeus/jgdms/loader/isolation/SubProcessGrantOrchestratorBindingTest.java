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
package au.net.zeus.jgdms.loader.isolation;

import au.net.zeus.jgdms.api.codebase.RegistryVerdict;
import au.net.zeus.jgdms.api.codebase.VerdictType;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Permission;
import java.security.Principal;
import java.security.Signature;
import java.util.PropertyPermission;
import net.jini.security.GrantPermission;
import org.apache.river.api.net.Uri;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

/**
 * CL-ATOMICDER-0014: {@code applyVerdictCeiling} verified a verdict's signature
 * but never checked that the verdict names the content hash the ceiling is
 * pushed for, so a genuinely signed COMPLIANT verdict for jar A produced a
 * grant scoped to jar B.  The ceiling is applied only to the hash the verdict
 * binds, compared exactly.  Runtime tier: fast (RSA 2048 key generation).
 *
 * <p>Born as the Fable reviewer probe of 2026-11-29 (verdict-rename-2026-11-29),
 * whose {@code defectPresent_} test asserted the defective behaviour.
 */
public class SubProcessGrantOrchestratorBindingTest {

    private static final String HASH_A =
            "aabbccddeeff00112233445566778899aabbccddeeff00112233445566778899";
    private static final String HASH_B =
            "1122334455667788990011223344556677889900112233445566778899aabb";
    private static final String SIG_ALG = "SHA256withRSA";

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

    private static RegistryVerdict signedHashVerdict(KeyPair keys, String urnHash,
                                                     VerdictType type, long ts)
            throws Exception {
        Uri[] urls = new Uri[]{ new Uri(new StringBuilder("urn:sha256:").append(urnHash).toString()) };
        Signature sig = Signature.getInstance(SIG_ALG);
        sig.initSign(keys.getPrivate());
        sig.update(RegistryVerdict.signedContent(
                new String[]{ urls[0].toString() }, type, ts));
        return new RegistryVerdict(urls, type, ts, sig.sign());
    }

    private static final class Fixture {
        final KeyPair keys;
        final KeyPair other;
        final IsolationPoolingKey target;
        final SubProcessGrantOrchestratorTest.RecordingPolicyAdmin recording =
                new SubProcessGrantOrchestratorTest.RecordingPolicyAdmin();
        final SubProcessGrantOrchestrator orchestrator;

        Fixture() throws Exception {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
            kpg.initialize(2048);
            keys = kpg.generateKeyPair();
            other = kpg.generateKeyPair();
            SubProcessAdminRegistry registry = new SubProcessAdminRegistry();
            target = IsolationPoolingKey.derive(
                    new Principal[]{ principal("spiffe://example/workload/target") });
            registry.register(target,
                    new SubProcessGrantOrchestratorTest.FixedSubProcessAdministrable(recording));
            orchestrator = new SubProcessGrantOrchestrator(registry, keys.getPublic(), SIG_ALG);
        }
    }

    private static final Permission NEED = new PropertyPermission("java.version", "read");

    /**
     * A genuinely signed COMPLIANT verdict whose only key is urn:sha256:HASH_A,
     * applied with contentHash = HASH_B (which has no verdict here), is refused
     * and pushes nothing.
     */
    @Test
    public void aVerdictForAnotherHashIsRefused_andPushesNothing() throws Exception {
        Fixture f = new Fixture();
        RegistryVerdict verdictForA = signedHashVerdict(f.keys, HASH_A, VerdictType.COMPLIANT, 42L);
        try {
            f.orchestrator.applyVerdictCeiling(f.target, verdictForA, HASH_B,
                    new Permission[]{ NEED }, new GrantPermission(NEED), false);
            fail("a ceiling was computed for a hash the verdict does not name");
        } catch (SecurityException expected) {
            assertEquals("nothing was granted to the target", 0, f.recording.grants.size());
        }
    }

    /** The upper-case spelling of the right digest does not bind (exact comparison). */
    @Test
    public void aVerdictForTheUpperCaseSpellingIsRefused() throws Exception {
        Fixture f = new Fixture();
        RegistryVerdict verdict = signedHashVerdict(f.keys, HASH_A.toUpperCase(java.util.Locale.ROOT),
                VerdictType.COMPLIANT, 42L);
        try {
            f.orchestrator.applyVerdictCeiling(f.target, verdict, HASH_A,
                    new Permission[]{ NEED }, new GrantPermission(NEED), false);
            fail("the upper-case spelling of a digest is a different key");
        } catch (SecurityException expected) {
            assertEquals(0, f.recording.grants.size());
        }
    }

    /** Control: the same verdict applied to the hash it names still pushes the ceiling. */
    @Test
    public void aVerdictForTheNamedHashStillPushesItsCeiling() throws Exception {
        Fixture f = new Fixture();
        RegistryVerdict verdictForA = signedHashVerdict(f.keys, HASH_A, VerdictType.COMPLIANT, 42L);
        Permission[] ceiling = f.orchestrator.applyVerdictCeiling(f.target, verdictForA, HASH_A,
                new Permission[]{ NEED }, new GrantPermission(NEED), false);
        assertEquals(1, ceiling.length);
        assertEquals(1, f.recording.grants.size());
    }

    /** Control: the signature gate itself is live (a wrong-key verdict is refused). */
    @Test
    public void aWrongKeyVerdictIsRefused() throws Exception {
        Fixture f = new Fixture();
        try {
            f.orchestrator.applyVerdictCeiling(f.target,
                    signedHashVerdict(f.other, HASH_A, VerdictType.COMPLIANT, 42L), HASH_A,
                    new Permission[]{ NEED }, new GrantPermission(NEED), false);
            fail("a verdict signed by another key must be refused");
        } catch (SecurityException expected) {
            assertEquals(0, f.recording.grants.size());
        }
    }
}
