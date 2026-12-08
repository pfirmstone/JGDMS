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

package net.jini.jeri.ssl;

import java.security.Principal;
import javax.security.auth.x500.X500Principal;
import net.jini.core.constraint.Confidentiality;
import net.jini.core.constraint.ConstraintAlternatives;
import net.jini.core.constraint.Integrity;
import net.jini.core.constraint.InvocationConstraint;
import net.jini.core.constraint.InvocationConstraints;
import net.jini.core.constraint.QuantumSafeConfidentiality;
import org.junit.Assert;
import org.junit.Test;

/**
 * When a connection context admits QuantumSafeConfidentiality, through the
 * production entry point {@code ConnectionContext.getInstance}, and the
 * predicates of {@code Utilities} that it rests on.  A connection is quantum
 * safe when its key exchange was restricted to quantum safe groups (the
 * {@code quantumSafeKeyExchange} argument, which the endpoint makes true
 * before the handshake) and its suite has a 256-bit cipher.
 *
 * <p>Runtime tier: fast, in-process, no network.
 */
public class QuantumSafeConnectionContextTest {

    private static final String AES_256 = "TLS_AES_256_GCM_SHA384";
    private static final String CHACHA = "TLS_CHACHA20_POLY1305_SHA256";
    private static final String AES_128 = "TLS_AES_128_GCM_SHA256";
    private static final String CCM_128 = "TLS_AES_128_CCM_SHA256";
    private static final String CCM_8 = "TLS_AES_128_CCM_8_SHA256";
    /* Not negotiated any more, but still classed, for defence in depth. */
    private static final String TLS12_AES_256 =
        "TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384";

    private static final String[] ALL_SUITES = {
        AES_256, CHACHA, AES_128, CCM_128, CCM_8, TLS12_AES_256 };

    private static final Principal CLIENT = new X500Principal("CN=client");
    private static final Principal SERVER = new X500Principal("CN=server");

    private static final InvocationConstraints REQUIRED =
        new InvocationConstraints(QuantumSafeConfidentiality.YES, null);
    private static final InvocationConstraints PREFERRED =
        new InvocationConstraints(null, QuantumSafeConfidentiality.YES);

    private static ConnectionContext context(String suite,
                                             boolean upperLayerConstraints,
                                             boolean clientSide,
                                             boolean quantumSafeKeyExchange,
                                             InvocationConstraints constraints)
    {
        return ConnectionContext.getInstance(
            suite, CLIENT, SERVER, upperLayerConstraints, clientSide,
            quantumSafeKeyExchange, constraints);
    }

    @Test
    public void requiredIsAdmittedForTheTwo256BitSuites() {
        for (boolean clientSide : new boolean[] { true, false }) {
            for (String suite : new String[] { AES_256, CHACHA }) {
                ConnectionContext c =
                    context(suite, false, clientSide, true, REQUIRED);
                String what = suite + " clientSide=" + clientSide;
                Assert.assertNotNull(what, c);
                Assert.assertTrue(what, c.getQuantumSafeRequired());
                Assert.assertFalse(what, c.getIntegrityRequired());
            }
        }
    }

    @Test
    public void requiredIsRefusedForTheSuitesWithoutA256BitCipher() {
        for (boolean clientSide : new boolean[] { true, false }) {
            for (String suite : new String[] {
                     AES_128, CCM_128, CCM_8, TLS12_AES_256 })
            {
                Assert.assertNull(suite + " clientSide=" + clientSide,
                    context(suite, false, clientSide, true, REQUIRED));
            }
        }
    }

    /**
     * The suite is not enough: without the restriction of the groups nothing
     * says which group was negotiated, so no suite is admitted.
     */
    @Test
    public void requiredIsRefusedForEverySuiteWithoutAQuantumSafeKeyExchange() {
        for (boolean clientSide : new boolean[] { true, false }) {
            for (String suite : ALL_SUITES) {
                Assert.assertNull(suite + " clientSide=" + clientSide,
                    context(suite, false, clientSide, false, REQUIRED));
            }
        }
    }

    /**
     * The refusals above are about the constraint, not about the suites: the
     * same suites are admitted without it, or with Confidentiality.YES, which
     * a quantum safe connection also meets but which does not set the flag.
     */
    @Test
    public void aContextBuiltWithoutTheConstraintDoesNotClaimIt() {
        InvocationConstraints confidential =
            new InvocationConstraints(Confidentiality.YES, null);
        for (boolean quantumSafeKeyExchange : new boolean[] { true, false }) {
            for (InvocationConstraints constraints : new InvocationConstraints[] {
                     InvocationConstraints.EMPTY, confidential })
            {
                ConnectionContext c = context(
                    AES_256, false, true, quantumSafeKeyExchange, constraints);
                Assert.assertNotNull(c);
                Assert.assertFalse("a connection that was not asked for it "
                    + "does not claim it", c.getQuantumSafeRequired());
            }
        }
        Assert.assertNotNull("a TLS 1.2 name is admitted without the constraint",
            context(TLS12_AES_256, false, true, true, confidential));
        Assert.assertNotNull("so is a 128-bit suite",
            context(AES_128, false, true, true, confidential));
    }

    /**
     * Honouring a preference on the client would mean offering only the
     * quantum safe group, which refuses every server with classical groups,
     * so the client does not: nothing is counted, nothing is claimed, and the
     * context is not made unsupported.
     */
    @Test
    public void aClientPreferenceIsNotCountedAndNotClaimed() {
        for (boolean quantumSafeKeyExchange : new boolean[] { true, false }) {
            /* The strong suites only: a weak one is refused whatever is preferred. */
            for (String suite : new String[] { AES_256, CHACHA, AES_128, CCM_128 }) {
                ConnectionContext c = context(
                    suite, false, true, quantumSafeKeyExchange, PREFERRED);
                String what = suite + " qs=" + quantumSafeKeyExchange;
                Assert.assertNotNull(what, c);
                Assert.assertFalse(what, c.getQuantumSafeRequired());
                Assert.assertEquals(what, 0, c.getPreferences());
            }
        }
    }

    /**
     * A server's groups are fixed before any client connects, so it can honour
     * the preference: counted when it holds, and not counted when it does not.
     */
    @Test
    public void aServerPreferenceIsCountedWhenItHolds() {
        ConnectionContext holds = context(AES_256, false, false, true, PREFERRED);
        Assert.assertNotNull(holds);
        Assert.assertEquals(1, holds.getPreferences());
        Assert.assertFalse("a preference is not a requirement",
                           holds.getQuantumSafeRequired());

        ConnectionContext chacha = context(CHACHA, false, false, true, PREFERRED);
        Assert.assertEquals(1, chacha.getPreferences());

        ConnectionContext classicalGroups =
            context(AES_256, false, false, false, PREFERRED);
        Assert.assertNotNull("an unmet preference does not refuse", classicalGroups);
        Assert.assertEquals(0, classicalGroups.getPreferences());

        ConnectionContext shortCipher =
            context(AES_128, false, false, true, PREFERRED);
        Assert.assertNotNull(shortCipher);
        Assert.assertEquals(0, shortCipher.getPreferences());
    }

    /**
     * Integrity is carried up to the invocation layer, and the pass with the
     * upper layer constraints carries both; the pass without them refuses
     * Integrity, so the combination is admitted only on the first.
     */
    @Test
    public void withUpperLayerConstraintsItIsCarriedWithIntegrity() {
        InvocationConstraints both = new InvocationConstraints(
            new InvocationConstraint[] {
                QuantumSafeConfidentiality.YES, Integrity.YES }, null);
        for (boolean clientSide : new boolean[] { true, false }) {
            ConnectionContext upper =
                context(AES_256, true, clientSide, true, both);
            Assert.assertNotNull(upper);
            Assert.assertTrue(upper.getIntegrityRequired());
            Assert.assertTrue(upper.getQuantumSafeRequired());
            Assert.assertNull("the pass without the upper layer refuses Integrity",
                context(AES_256, false, clientSide, true, both));
            Assert.assertNull("and the 128-bit suite is refused on the upper pass too",
                context(AES_128, true, clientSide, true, both));
        }
    }

    /**
     * The transport meets it in full and never defers it, so a lone
     * requirement does not make the upper layer pass usable, as a lone
     * Integrity does.
     */
    @Test
    public void aLoneRequirementIsUsableOnlyOnThePassWithoutTheUpperLayer() {
        Assert.assertNull(context(AES_256, true, true, true, REQUIRED));
        Assert.assertNotNull(context(AES_256, false, true, true, REQUIRED));
    }

    @Test
    public void combinedWithAWeakRequirementItIsRefusedForEverySuite() {
        InvocationConstraints weakAndQuantumSafe = new InvocationConstraints(
            new InvocationConstraint[] {
                QuantumSafeConfidentiality.YES, ConfidentialityStrength.WEAK },
            null);
        for (boolean clientSide : new boolean[] { true, false }) {
            for (String suite : ALL_SUITES) {
                Assert.assertNull(suite + " clientSide=" + clientSide,
                    context(suite, false, clientSide, true, weakAndQuantumSafe));
            }
        }
        InvocationConstraints weakAlone = new InvocationConstraints(
            ConfidentialityStrength.WEAK, null);
        Assert.assertNotNull("WEAK admits the weak suite by itself",
            context(CCM_8, false, true, true, weakAlone));
    }

    /**
     * ConstraintAlternatives needs two different elements and holds one type,
     * so it cannot hold QuantumSafeConfidentiality alone; alternatives that
     * hold it with another type are refused as a requirement (fail closed), and
     * skipped as a preference.
     */
    @Test
    public void alternativesThatHoldItAreRefused() {
        InvocationConstraint either = new ConstraintAlternatives(
            new InvocationConstraint[] {
                QuantumSafeConfidentiality.YES, Confidentiality.YES });
        InvocationConstraints required = new InvocationConstraints(either, null);
        InvocationConstraints preferred = new InvocationConstraints(null, either);
        for (boolean clientSide : new boolean[] { true, false }) {
            Assert.assertNull("as a requirement, clientSide=" + clientSide,
                context(AES_256, false, clientSide, true, required));
            ConnectionContext c =
                context(AES_256, false, clientSide, true, preferred);
            Assert.assertNotNull("as a preference, clientSide=" + clientSide, c);
            Assert.assertFalse(c.getQuantumSafeRequired());
            Assert.assertEquals(0, c.getPreferences());
        }
    }

    @Test
    public void contextsThatDifferInTheClaimAreNotEqual() {
        ConnectionContext required = context(AES_256, false, true, true, REQUIRED);
        ConnectionContext none =
            context(AES_256, false, true, true, InvocationConstraints.EMPTY);
        Assert.assertNotEquals(required, none);
        Assert.assertEquals(required, context(AES_256, false, true, true, REQUIRED));
        Assert.assertEquals(required.hashCode(),
            context(AES_256, false, true, true, REQUIRED).hashCode());
        ConnectionContext withoutKeyExchange =
            context(AES_256, false, true, false, InvocationConstraints.EMPTY);
        Assert.assertNotEquals("the claim about the key exchange is part of the "
            + "context", none, withoutKeyExchange);
    }

    /* -- Utilities -- */

    @Test
    public void hasQuantumSafeCipher() {
        Assert.assertTrue(Utilities.hasQuantumSafeCipher(AES_256));
        Assert.assertTrue(Utilities.hasQuantumSafeCipher(CHACHA));
        Assert.assertFalse(Utilities.hasQuantumSafeCipher(AES_128));
        Assert.assertFalse(Utilities.hasQuantumSafeCipher(CCM_128));
        Assert.assertFalse(Utilities.hasQuantumSafeCipher(CCM_8));
        Assert.assertFalse("TLS 1.2 is never negotiated, so never claimed",
            Utilities.hasQuantumSafeCipher(TLS12_AES_256));
        Assert.assertFalse("TLS 1.2 ChaCha is no more claimed",
            Utilities.hasQuantumSafeCipher(
                "TLS_ECDHE_RSA_WITH_CHACHA20_POLY1305_SHA256"));
        Assert.assertFalse(Utilities.hasQuantumSafeCipher(null));
        Assert.assertFalse(Utilities.hasQuantumSafeCipher(""));
        Assert.assertFalse("not a suite this provider has classified",
            Utilities.hasQuantumSafeCipher("TLS_AES_256_FOO_SHA384"));
    }

    @Test
    public void quantumSafeNamedGroup() {
        Assert.assertTrue(Utilities.quantumSafeNamedGroup("X25519MLKEM768"));
        Assert.assertTrue("the case is ignored, as for the server property",
            Utilities.quantumSafeNamedGroup("x25519mlkem768"));
        for (String classical : new String[] {
                 "x25519", "secp256r1", "secp384r1", "secp521r1", "ffdhe2048",
                 "x25519mlkem", "", " X25519MLKEM768" })
        {
            Assert.assertFalse(classical,
                Utilities.quantumSafeNamedGroup(classical));
        }
        Assert.assertFalse(Utilities.quantumSafeNamedGroup(null));
    }

    @Test
    public void quantumSafeOnly() {
        Assert.assertTrue(Utilities.quantumSafeOnly(
            new String[] { "X25519MLKEM768" }));
        Assert.assertTrue(Utilities.quantumSafeOnly(
            new String[] { "x25519mlkem768", "X25519MLKEM768" }));
        Assert.assertFalse("one classical group is enough for a client to "
            + "choose it", Utilities.quantumSafeOnly(
                new String[] { "X25519MLKEM768", "x25519" }));
        Assert.assertFalse(Utilities.quantumSafeOnly(new String[] { "x25519" }));
        Assert.assertFalse("an empty list pins nothing",
            Utilities.quantumSafeOnly(new String[0]));
        Assert.assertFalse("null is not pinned",
            Utilities.quantumSafeOnly(null));
    }

    @Test
    public void quantumSafeNamedGroupsKeepsTheSpellingOfJsse() {
        Assert.assertArrayEquals(new String[] { "X25519MLKEM768" },
            Utilities.quantumSafeNamedGroups(
                new String[] { "x25519", "X25519MLKEM768", "secp256r1" }));
        Assert.assertArrayEquals(new String[] { "x25519mlkem768" },
            Utilities.quantumSafeNamedGroups(
                new String[] { "x25519", "x25519mlkem768" }));
        Assert.assertEquals(0, Utilities.quantumSafeNamedGroups(
            new String[] { "x25519", "secp256r1" }).length);
        Assert.assertEquals("unknown groups give none, so that the claim is "
            + "never made for a restriction that cannot be made",
            0, Utilities.quantumSafeNamedGroups(null).length);
    }

    /** What the JSSE provider under test supports: the group is the one the design rests on. */
    @Test
    public void theProviderUnderTestSupportsTheGroup() throws Exception {
        javax.net.ssl.SSLContext context =
            javax.net.ssl.SSLContext.getInstance("TLSv1.3");
        context.init(null, null, null);
        Assert.assertArrayEquals(Utilities.QUANTUM_SAFE_NAMED_GROUPS,
            Utilities.quantumSafeNamedGroups(Utilities.jsseNamedGroups(context)));
    }
}
