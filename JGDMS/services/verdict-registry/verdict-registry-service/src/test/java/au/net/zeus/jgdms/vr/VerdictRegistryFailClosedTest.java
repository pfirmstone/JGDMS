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

import au.net.zeus.jgdms.api.codebase.AtomicSerialVerdict;
import au.net.zeus.jgdms.api.codebase.ClassAnalysisResult;
import au.net.zeus.jgdms.api.codebase.ClinitVerdict;
import au.net.zeus.jgdms.api.codebase.ConstrainableProxyVerdict;
import au.net.zeus.jgdms.api.codebase.JarAnalysisReport;
import au.net.zeus.jgdms.api.codebase.RegistryVerdict;
import au.net.zeus.jgdms.api.codebase.VerdictEvent;
import au.net.zeus.jgdms.api.codebase.VerdictType;
import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPrivateKey;
import java.security.spec.AlgorithmParameterSpec;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import net.jini.core.event.RemoteEvent;
import net.jini.core.event.RemoteEventListener;
import net.jini.core.lease.Lease;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Regression tests for what the primary registry does when a COMPLIANT verdict
 * is retracted (CL-ATOMICDER-0023) and when it cannot sign a condemnation
 * (CL-ATOMICDER-0024).  Runtime tier: fast (RSA 1024, in-process events).
 */
public class VerdictRegistryFailClosedTest {

    private static final String SIG_ALGORITHM = "SHA256withRSA";
    private static final String HASH =
            "ab12cd34ef56ab12cd34ef56ab12cd34ef56ab12cd34ef56ab12cd34ef56ab12";
    private static final String[] URLS = { "http://example.com/a.jar" };

    private KeyPair registryKeys;
    private KeyPair engineKeys;
    private KeyPair phoenixKeys;
    private FlakyRsaKey flakyRegistryKey;

    @Before
    public void setUp() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(1024);
        registryKeys = kpg.generateKeyPair();
        engineKeys = kpg.generateKeyPair();
        phoenixKeys = kpg.generateKeyPair();
        flakyRegistryKey = new FlakyRsaKey((RSAPrivateKey) registryKeys.getPrivate());
    }

    /**
     * An RSA private key that works until {@code failing} is set, then has a
     * modulus no provider accepts, so Signature.initSign throws
     * InvalidKeyException: a transient signing failure.
     */
    private static final class FlakyRsaKey implements RSAPrivateKey {
        private final RSAPrivateKey real;
        volatile boolean failing;
        FlakyRsaKey(RSAPrivateKey real) { this.real = real; }
        public BigInteger getModulus() { return failing ? BigInteger.ONE : real.getModulus(); }
        public BigInteger getPrivateExponent() { return real.getPrivateExponent(); }
        public String getAlgorithm() { return "RSA"; }
        public String getFormat() { return null; }
        public byte[] getEncoded() { return null; }
        public AlgorithmParameterSpec getParams() { return null; }
    }

    private VerdictRegistryImpl newRegistry(java.security.PrivateKey signingKey) throws Exception {
        VerdictRegistryImpl registry = new VerdictRegistryImpl(
                signingKey, SIG_ALGORITHM, phoenixKeys.getPublic(), SIG_ALGORITHM);
        registry.registerAnalysisEngine("e1", engineKeys.getPublic(), SIG_ALGORITHM);
        registry.registerAnalysisEngine("e2", engineKeys.getPublic(), SIG_ALGORITHM);
        return registry;
    }

    /** A report from an engine: CLEAN clinit is COMPLIANT, BLOCKING is NON_COMPLIANT, NATIVE_OPACITY INCONCLUSIVE. */
    private JarAnalysisReport report(ClinitVerdict clinit) throws Exception {
        Map<String, ClassAnalysisResult> results = new LinkedHashMap<String, ClassAnalysisResult>();
        results.put("com/example/Foo", new ClassAnalysisResult(
                "com/example/Foo", clinit, AtomicSerialVerdict.COMPLIANT,
                ConstrainableProxyVerdict.NA,
                Collections.<String>emptyList(), Collections.<String>emptyList()));
        JarAnalysisReport unsigned = new JarAnalysisReport(
                HASH, results, new byte[]{ 0 }, new String[0], URLS);
        Signature sig = Signature.getInstance(SIG_ALGORITHM);
        sig.initSign(engineKeys.getPrivate());
        sig.update(unsigned.canonicalBytes());
        return new JarAnalysisReport(HASH, results, sig.sign(), new String[0], URLS);
    }

    // ------------------------------------------------------------------
    // CL-ATOMICDER-0024
    // ------------------------------------------------------------------

    /**
     * Engine e1 reports NON_COMPLIANT while the registry cannot sign; the
     * signing recovers; engine e2 then reports COMPLIANT, which alone meets
     * the quorum of 1.  The NON_COMPLIANT vote was recorded and blocks: the
     * registry must not publish COMPLIANT for the digest.
     */
    @Test
    public void aNonCompliantVoteBlocksEvenWhenItCouldNotBeSigned() throws Exception {
        VerdictRegistryImpl registry = newRegistry(flakyRegistryKey);

        flakyRegistryKey.failing = true;
        registry.submitReport("e1", report(ClinitVerdict.BLOCKING));
        assertNull("nothing could be signed", registry.getVerdictByHash(HASH));

        flakyRegistryKey.failing = false;
        registry.submitReport("e2", report(ClinitVerdict.CLEAN));

        RegistryVerdict served = registry.getVerdictByHash(HASH);
        assertNotNull("the condemnation is published once signing works", served);
        assertEquals("a later COMPLIANT quorum must not outvote a recorded NON_COMPLIANT",
                VerdictType.NON_COMPLIANT, served.getVerdict());
    }

    /** Control: with no signing failure the same two reports end NON_COMPLIANT. */
    @Test
    public void control_nonCompliantVoteBlocksWhenSigningWorks() throws Exception {
        VerdictRegistryImpl registry = newRegistry(registryKeys.getPrivate());
        registry.submitReport("e1", report(ClinitVerdict.BLOCKING));
        registry.submitReport("e2", report(ClinitVerdict.CLEAN));
        assertEquals(VerdictType.NON_COMPLIANT, registry.getVerdictByHash(HASH).getVerdict());
    }

    /** Control: with no NON_COMPLIANT vote, COMPLIANT still publishes under the flaky key. */
    @Test
    public void control_compliantStillPublishes() throws Exception {
        VerdictRegistryImpl registry = newRegistry(flakyRegistryKey);
        registry.submitReport("e2", report(ClinitVerdict.CLEAN));
        assertEquals(VerdictType.COMPLIANT, registry.getVerdictByHash(HASH).getVerdict());
    }

    // ------------------------------------------------------------------
    // CL-ATOMICDER-0023
    // ------------------------------------------------------------------

    /** Collects the verdict events a global listener receives. */
    private static final class Collector implements RemoteEventListener {
        final List<RegistryVerdict> verdicts = new CopyOnWriteArrayList<RegistryVerdict>();
        public void notify(RemoteEvent event) {
            verdicts.add(((VerdictEvent) event).getVerdict());
        }

        /** Waits up to 5 s for a verdict of {@code type}; returns it, or null. */
        RegistryVerdict await(VerdictType type) throws InterruptedException {
            long deadline = System.currentTimeMillis() + 5000L;
            while (System.currentTimeMillis() < deadline) {
                for (RegistryVerdict v : verdicts) {
                    if (v.getVerdict() == type) return v;
                }
                Thread.sleep(20L);
            }
            return null;
        }
    }

    private Collector listen(VerdictRegistryImpl registry) throws Exception {
        registry.setEventSource(registry);
        Collector collector = new Collector();
        registry.registerGlobalVerdictListener(collector, null, Lease.FOREVER);
        return collector;
    }

    private void assertRetraction(RegistryVerdict retraction) {
        assertNotNull("no event announced the retraction", retraction);
        assertTrue("the retraction names the digest",
                retraction.bindsContentHash(HASH));
        assertTrue("the retraction is signed by the registry",
                retraction.verifySignature(registryKeys.getPublic(), SIG_ALGORITHM));
    }

    /** Revoking the only engine that voted COMPLIANT retracts the verdict; replicas are told. */
    @Test
    public void revokingTheVotingEngineAnnouncesTheRetraction() throws Exception {
        VerdictRegistryImpl registry = newRegistry(registryKeys.getPrivate());
        Collector collector = listen(registry);
        registry.submitReport("e1", report(ClinitVerdict.CLEAN));
        assertNotNull("control: the COMPLIANT publication is announced",
                collector.await(VerdictType.COMPLIANT));

        registry.revokeAnalysisEngine("e1");

        assertNull("the primary serves nothing for the digest", registry.getVerdictByHash(HASH));
        assertRetraction(collector.await(VerdictType.INCONCLUSIVE));
    }

    /** The only COMPLIANT voter revises its vote to INCONCLUSIVE: no quorum, verdict retracted and announced. */
    @Test
    public void aRevisedVoteThatLosesTheQuorumAnnouncesTheRetraction() throws Exception {
        VerdictRegistryImpl registry = newRegistry(registryKeys.getPrivate());
        Collector collector = listen(registry);
        registry.submitReport("e1", report(ClinitVerdict.CLEAN));
        assertNotNull(collector.await(VerdictType.COMPLIANT));

        registry.submitReport("e1", report(ClinitVerdict.NATIVE_OPACITY));

        assertNull(registry.getVerdictByHash(HASH));
        assertRetraction(collector.await(VerdictType.INCONCLUSIVE));
    }

    /**
     * Control: a vote that does not change the published verdict (quorum 1, a
     * second COMPLIANT engine revoked while the first still votes) announces no
     * retraction.
     */
    @Test
    public void control_revokingAnEngineThatLeavesTheQuorumMetAnnouncesNoRetraction()
            throws Exception {
        VerdictRegistryImpl registry = newRegistry(registryKeys.getPrivate());
        Collector collector = listen(registry);
        registry.submitReport("e1", report(ClinitVerdict.CLEAN));
        registry.submitReport("e2", report(ClinitVerdict.CLEAN));
        assertNotNull(collector.await(VerdictType.COMPLIANT));

        registry.revokeAnalysisEngine("e2");

        assertEquals("the verdict is still served", VerdictType.COMPLIANT,
                registry.getVerdictByHash(HASH).getVerdict());
        Thread.sleep(300L);
        for (RegistryVerdict v : collector.verdicts) {
            if (v.getVerdict() == VerdictType.INCONCLUSIVE) {
                fail("a retraction was announced although the verdict stands");
            }
        }
    }
}
