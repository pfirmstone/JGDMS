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
package net.jini.loader.pref;

import au.net.zeus.jgdms.api.codebase.RegistryVerdict;
import au.net.zeus.jgdms.api.codebase.VerdictRegistry;
import au.net.zeus.jgdms.api.codebase.VerdictType;
import java.io.IOException;
import java.io.InvalidObjectException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.rmi.ConnectIOException;
import java.rmi.UnmarshalException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import org.apache.river.api.net.Uri;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Regression tests for the client's verdict path: what the client does when
 * the registry's answer is undecodable, withdrawn or unreachable.  Each
 * fixed behaviour is a refusal.  Runtime tier: fast (RSA 2048 key generation
 * once per class, otherwise milliseconds).
 *
 * <p>Born as the Fable reviewer probe of 2026-11-29 (verdict-rename-2026-11-29),
 * whose {@code defectPresent_} tests asserted the defective behaviour; these
 * assert the fixed behaviour.
 */
public class VerdictPathFailClosedTest {

    private static final String PATH = "http://host/app.jar";
    private static final String HASH =
            "aabbccddeeff00112233445566778899aabbccddeeff00112233445566778899";
    private static final String SIG_ALG = "SHA256withRSA";
    private static KeyPair keys;

    /** What the scripted registry does on each successive getVerdictByHash call. */
    private interface Step {
        RegistryVerdict answer() throws java.rmi.RemoteException;
    }

    /** Answers its steps in order; the last step repeats. */
    private static VerdictRegistry scripted(final Step... steps) {
        final int[] call = new int[1];
        return (VerdictRegistry) Proxy.newProxyInstance(
                VerdictRegistry.class.getClassLoader(),
                new Class<?>[]{ VerdictRegistry.class },
                new InvocationHandler() {
                    public Object invoke(Object proxy, Method method, Object[] args)
                            throws Throwable {
                        if (!"getVerdictByHash".equals(method.getName())) {
                            throw new UnsupportedOperationException(method.getName());
                        }
                        int i = Math.min(call[0]++, steps.length - 1);
                        return steps[i].answer();
                    }
                });
    }

    private static RegistryVerdict signed(VerdictType type) throws Exception {
        Uri[] urls = new Uri[]{ new Uri(new StringBuilder("urn:sha256:").append(HASH).toString()) };
        long ts = System.currentTimeMillis();
        Signature sig = Signature.getInstance(SIG_ALG);
        sig.initSign(keys.getPrivate());
        sig.update(RegistryVerdict.signedContent(new String[]{ urls[0].toString() }, type, ts));
        return new RegistryVerdict(urls, type, ts, sig.sign());
    }

    @Before
    public void setUp() throws Exception {
        if (keys == null) {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
            kpg.initialize(2048);
            keys = kpg.generateKeyPair();
        }
        VerdictRegistryHolder.set(null);
        PreferredProxyCodebaseProvider.clearVerdictCache();
        PreferredProxyCodebaseProvider.setVerdictRetryBaseDelayMs(0L);
        PreferredProxyCodebaseProvider.setVerdictRegistryPublicKey(keys.getPublic(), SIG_ALG);
    }

    @After
    public void tearDown() {
        VerdictRegistryHolder.set(null);
        PreferredProxyCodebaseProvider.resetVerdictRetryBaseDelayMs();
        PreferredProxyCodebaseProvider.resetInconclusiveStrictMode();
        PreferredProxyCodebaseProvider.setVerdictRegistryPublicKey(null, null);
        PreferredProxyCodebaseProvider.clearVerdictCache();
    }

    private static boolean admitted(VerdictRegistry vr) {
        try {
            PreferredProxyCodebaseProvider.checkVerdictForJar(vr, HASH, PATH);
            return true;
        } catch (IOException refused) {
            return false;
        }
    }

    /**
     * CL-ATOMICDER-0016 and CL-ATOMICDER-0021: the registry ANSWERS, but the
     * reply cannot be decoded (JERI wraps that in
     * java.rmi.UnmarshalException: "exception unmarshalling response"), as
     * happens for a verdict constant this client does not know.  That is a
     * refusal, not "registry unreachable": the cached COMPLIANT verdict must
     * not be admitted.
     */
    @Test
    public void undecodableReply_refusesAndDoesNotAdmitTheCachedCompliant() throws Exception {
        final RegistryVerdict compliant = signed(VerdictType.COMPLIANT);
        VerdictRegistry vr = scripted(
                new Step() { public RegistryVerdict answer() { return compliant; } },
                new Step() { public RegistryVerdict answer() throws java.rmi.RemoteException {
                    throw new UnmarshalException("exception unmarshalling response",
                            new InvalidObjectException(
                                    "enum constant CONDEMNED does not exist in VerdictType"));
                } });

        assertTrue("first lookup: genuine COMPLIANT admitted", admitted(vr));
        assertFalse("an undecodable reply must refuse, not fall back to the cache",
                admitted(vr));
    }

    /**
     * CL-ATOMICDER-0021: a decode failure from the primary registry is a
     * refusal and does not fail over to the next replica's (possibly older)
     * answer.
     */
    @Test
    public void undecodableReplyFromThePrimary_doesNotFailOverToAReplica() throws Exception {
        final RegistryVerdict compliant = signed(VerdictType.COMPLIANT);
        VerdictRegistry primary = scripted(
                new Step() { public RegistryVerdict answer() throws java.rmi.RemoteException {
                    throw new UnmarshalException("exception unmarshalling response",
                            new InvalidObjectException("unknown verdict constant"));
                } });
        final int[] replicaCalls = new int[1];
        VerdictRegistry replica = scripted(
                new Step() { public RegistryVerdict answer() {
                    replicaCalls[0]++;
                    return compliant;
                } });
        VerdictRegistryHolder.setInstances(new VerdictRegistry[]{ primary, replica });
        assertFalse("the replica's COMPLIANT answer must not be taken", admitted(primary));
        assertEquals("the replica must not have been asked", 0, replicaCalls[0]);
    }

    /**
     * Control for the failover: a plain outage on the primary still fails over
     * to the replica, so the test above is not refusing for an unrelated reason.
     */
    @Test
    public void connectFailureOnThePrimary_stillFailsOverToAReplica() throws Exception {
        final RegistryVerdict compliant = signed(VerdictType.COMPLIANT);
        VerdictRegistry primary = scripted(
                new Step() { public RegistryVerdict answer() throws java.rmi.RemoteException {
                    throw new ConnectIOException("simulated outage");
                } });
        VerdictRegistry replica = scripted(
                new Step() { public RegistryVerdict answer() { return compliant; } });
        VerdictRegistryHolder.setInstances(new VerdictRegistry[]{ primary, replica });
        assertTrue(admitted(primary));
    }

    /**
     * CL-ATOMICDER-0016: the registry withdraws the verdict (answers null),
     * then becomes unreachable.  The null answer refuses at once, and must also
     * evict the cached COMPLIANT verdict, so the outage that follows refuses.
     */
    @Test
    public void nullAnswerEvictsTheCache_soALaterOutageRefuses() throws Exception {
        final RegistryVerdict compliant = signed(VerdictType.COMPLIANT);
        VerdictRegistry vr = scripted(
                new Step() { public RegistryVerdict answer() { return compliant; } },
                new Step() { public RegistryVerdict answer() { return null; } },
                new Step() { public RegistryVerdict answer() throws java.rmi.RemoteException {
                    throw new ConnectIOException("simulated outage");
                } });

        assertTrue(admitted(vr));
        try {
            PreferredProxyCodebaseProvider.checkVerdictForJar(vr, HASH, PATH);
            fail("control: a null answer must refuse");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("No verdict available"));
        }
        assertFalse("the withdrawn verdict was served from the cache", admitted(vr));
    }

    /**
     * Control: a plain outage after a COMPLIANT answer still serves the cache
     * within its TTL, so the refusals above are not an effect of a cache that
     * never serves.
     */
    @Test
    public void outageAfterAComplaintAnswer_stillServesTheCacheWithinTheTtl() throws Exception {
        final RegistryVerdict compliant = signed(VerdictType.COMPLIANT);
        VerdictRegistry vr = scripted(
                new Step() { public RegistryVerdict answer() { return compliant; } },
                new Step() { public RegistryVerdict answer() throws java.rmi.RemoteException {
                    throw new ConnectIOException("simulated outage");
                } });
        assertTrue(admitted(vr));
        assertTrue(admitted(vr));
    }

    /**
     * CL-ATOMICDER-0017: strict mode is on and no SecurityManager is installed.
     * With no SecurityManager the INCONCLUSIVEPermit demand cannot be made, and
     * the old code skipped it and admitted the INCONCLUSIVE jar.  Strict mode
     * must refuse.  Skipped (not failed) when this JVM has a SecurityManager;
     * {@link #strictModeWithNoSecurityManager_refusesInconclusive_direct} makes
     * the same check without depending on the JVM's state.
     */
    @Test
    public void strictModeWithoutSecurityManager_refusesInconclusive() throws Exception {
        org.junit.Assume.assumeTrue("needs a JVM with no SecurityManager",
                System.getSecurityManager() == null);
        PreferredProxyCodebaseProvider.setInconclusiveStrictMode(true);
        try {
            PreferredProxyCodebaseProvider.admitVerdictType(
                    VerdictType.INCONCLUSIVE, HASH, PATH);
            fail("strict mode admitted INCONCLUSIVE with no permit check");
        } catch (IOException refused) {
            assertTrue(refused.getMessage().toLowerCase().contains("strict"));
        }
    }

    /** The same refusal, made on the demand itself so no JVM state can skip it. */
    @Test
    public void strictModeWithNoSecurityManager_refusesInconclusive_direct() {
        try {
            PreferredProxyCodebaseProvider.requireInconclusivePermit(null, HASH, PATH);
            fail("no SecurityManager: the permit cannot be demanded, so strict mode must refuse");
        } catch (IOException refused) {
            assertTrue(refused.getMessage().contains(HASH));
            assertTrue(refused.getMessage().toLowerCase().contains("strict"));
        }
    }

    /**
     * Control: with strict mode off, INCONCLUSIVE is still tolerated (the
     * documented opt-out), so the refusal above comes from strict mode.
     */
    @Test
    public void nonStrictModeStillToleratesInconclusive() throws Exception {
        PreferredProxyCodebaseProvider.setInconclusiveStrictMode(false);
        assertTrue(PreferredProxyCodebaseProvider.admitVerdictType(
                VerdictType.INCONCLUSIVE, HASH, PATH));
    }

    /**
     * Control: a COMPLIANT verdict needs no permit, in strict mode with no
     * SecurityManager.
     */
    @Test
    public void strictModeStillAdmitsCompliant() throws Exception {
        PreferredProxyCodebaseProvider.setInconclusiveStrictMode(true);
        assertFalse(PreferredProxyCodebaseProvider.admitVerdictType(
                VerdictType.COMPLIANT, HASH, PATH));
    }

    /**
     * Control: a NON_COMPLIANT answer replaces the cache entry, so an outage
     * after it refuses.
     */
    @Test
    public void nonCompliantAnswerReplacesCache() throws Exception {
        final RegistryVerdict compliant = signed(VerdictType.COMPLIANT);
        final RegistryVerdict nonCompliant = signed(VerdictType.NON_COMPLIANT);
        VerdictRegistry vr = scripted(
                new Step() { public RegistryVerdict answer() { return compliant; } },
                new Step() { public RegistryVerdict answer() { return nonCompliant; } },
                new Step() { public RegistryVerdict answer() throws java.rmi.RemoteException {
                    throw new ConnectIOException("simulated outage");
                } });
        assertTrue(admitted(vr));
        for (int i = 0; i < 2; i++) {
            try {
                PreferredProxyCodebaseProvider.checkVerdictForJar(vr, HASH, PATH);
                fail("NON_COMPLIANT must refuse, live or cached");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("NON_COMPLIANT"));
            }
        }
    }
}
