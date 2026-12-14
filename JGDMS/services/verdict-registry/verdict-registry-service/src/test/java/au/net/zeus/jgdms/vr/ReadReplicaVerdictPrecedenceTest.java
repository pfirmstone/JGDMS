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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.rmi.Remote;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import net.jini.core.lease.Lease;
import net.jini.export.Exporter;
import org.apache.river.api.net.Uri;
import org.junit.Before;
import org.junit.Test;
import au.net.zeus.jgdms.api.codebase.RegistryVerdict;
import au.net.zeus.jgdms.api.codebase.VerdictEvent;
import au.net.zeus.jgdms.api.codebase.VerdictRegistry;
import au.net.zeus.jgdms.api.codebase.VerdictType;

/**
 * Which verdict a {@link ReadReplicaVerdictRegistry} keeps when it is handed
 * two validly signed verdicts for one content hash.
 *
 * <p>Runtime tier: fast (one RSA-1024 key pair per test, no network, no
 * export).  The replica is never started: {@code notify} is called directly,
 * which is what a remote caller of the exported listener does.
 *
 * <p>The first four tests are the downgrade cases.  The last four are the
 * controls: they hold with and without the precedence rule, and show that the
 * rule does not work by refusing every update.
 */
public class ReadReplicaVerdictPrecedenceTest {

    private static final String SIG_ALGORITHM = "SHA256withRSA";

    private static final String HASH =
            "ab12cd34ef56ab12cd34ef56ab12cd34ef56ab12cd34ef56ab12cd34ef56ab12";

    private static final long T = 1_797_000_000_000L;

    private KeyPair registryKeys;
    private ReadReplicaVerdictRegistry replica;
    private long seqNum;

    @Before
    public void setUp() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(1024);
        registryKeys = kpg.generateKeyPair();
        replica = new ReadReplicaVerdictRegistry(
                unusedPrimary(), registryKeys.getPublic(), SIG_ALGORITHM,
                new NeverExported(), Lease.FOREVER);
    }

    // ---------------------------------------------------------------------
    // Downgrade cases
    // ---------------------------------------------------------------------

    /**
     * A COMPLIANT verdict the registry signed before it condemned the digest
     * is still validly signed.  Presented to the replica after the
     * NON_COMPLIANT verdict (a replay, or the two events arriving out of
     * order), it must not put the digest back to COMPLIANT.
     */
    @Test
    public void olderCompliantArrivingAfterNonCompliantDoesNotReplaceIt()
            throws Exception {
        deliver(signed(VerdictType.NON_COMPLIANT, T, registryKeys.getPrivate()));
        deliver(signed(VerdictType.COMPLIANT, T - 60_000L, registryKeys.getPrivate()));

        RegistryVerdict kept = replica.getVerdictByHash(HASH);
        assertNotNull(kept);
        assertEquals("a condemned digest must stay NON_COMPLIANT on the replica",
                VerdictType.NON_COMPLIANT, kept.getVerdict());
    }

    /**
     * The primary keeps NON_COMPLIANT permanently for a content hash, so a
     * later COMPLIANT for the same hash is never the primary's current
     * state.  The replica keeps the condemnation.
     */
    @Test
    public void laterCompliantDoesNotReplaceNonCompliant() throws Exception {
        deliver(signed(VerdictType.NON_COMPLIANT, T, registryKeys.getPrivate()));
        deliver(signed(VerdictType.COMPLIANT, T + 60_000L, registryKeys.getPrivate()));

        assertEquals(VerdictType.NON_COMPLIANT,
                replica.getVerdictByHash(HASH).getVerdict());
    }

    /** An older COMPLIANT must not replace a newer COMPLIANT (stale timestamp). */
    @Test
    public void olderCompliantDoesNotReplaceNewerCompliant() throws Exception {
        deliver(signed(VerdictType.COMPLIANT, T, registryKeys.getPrivate()));
        deliver(signed(VerdictType.COMPLIANT, T - 60_000L, registryKeys.getPrivate()));

        assertEquals("the newer verdict is the one kept",
                T, replica.getVerdictByHash(HASH).getTimestamp());
    }

    /** The same rule on the URL-keyed store, where condemnations by URL live. */
    @Test
    public void urlKeyedCompliantDoesNotReplaceNonCompliant() throws Exception {
        Uri[] urls = new Uri[]{ new Uri("http://example.com/a.jar") };
        deliver(signed(urls, VerdictType.NON_COMPLIANT, T, registryKeys.getPrivate()));
        deliver(signed(urls, VerdictType.COMPLIANT, T + 60_000L, registryKeys.getPrivate()));

        java.util.Set<Uri> key = new java.util.LinkedHashSet<Uri>();
        key.add(urls[0]);
        assertEquals(VerdictType.NON_COMPLIANT, replica.getVerdict(key).getVerdict());
    }

    // ---------------------------------------------------------------------
    // Controls: true with and without the precedence rule
    // ---------------------------------------------------------------------

    @Test
    public void nonCompliantReplacesCompliant() throws Exception {
        deliver(signed(VerdictType.COMPLIANT, T, registryKeys.getPrivate()));
        deliver(signed(VerdictType.NON_COMPLIANT, T + 1L, registryKeys.getPrivate()));

        assertEquals(VerdictType.NON_COMPLIANT,
                replica.getVerdictByHash(HASH).getVerdict());
    }

    /** A condemnation that arrives late still condemns, whatever its timestamp. */
    @Test
    public void olderNonCompliantArrivingAfterCompliantStillCondemns()
            throws Exception {
        deliver(signed(VerdictType.COMPLIANT, T, registryKeys.getPrivate()));
        deliver(signed(VerdictType.NON_COMPLIANT, T - 60_000L, registryKeys.getPrivate()));

        assertEquals(VerdictType.NON_COMPLIANT,
                replica.getVerdictByHash(HASH).getVerdict());
    }

    /**
     * CL-ATOMICDER-0023: the primary retracts a COMPLIANT verdict by announcing a
     * registry-signed INCONCLUSIVE one.  Signed in the same millisecond as the
     * COMPLIANT, it must still replace it, in either arrival order.
     */
    @Test
    public void aRetractionSignedInTheSameMillisecondReplacesCompliantInEitherOrder()
            throws Exception {
        deliver(signed(VerdictType.COMPLIANT, T, registryKeys.getPrivate()));
        deliver(signed(VerdictType.INCONCLUSIVE, T, registryKeys.getPrivate()));
        assertEquals(VerdictType.INCONCLUSIVE, replica.getVerdictByHash(HASH).getVerdict());

        setUp();
        deliver(signed(VerdictType.INCONCLUSIVE, T, registryKeys.getPrivate()));
        deliver(signed(VerdictType.COMPLIANT, T, registryKeys.getPrivate()));
        assertEquals(VerdictType.INCONCLUSIVE, replica.getVerdictByHash(HASH).getVerdict());
    }

    /** A later retraction replaces COMPLIANT; an older one does not. */
    @Test
    public void aRetractionReplacesAnEarlierCompliantButNotALaterOne() throws Exception {
        deliver(signed(VerdictType.COMPLIANT, T, registryKeys.getPrivate()));
        deliver(signed(VerdictType.INCONCLUSIVE, T + 1_000L, registryKeys.getPrivate()));
        assertEquals(VerdictType.INCONCLUSIVE, replica.getVerdictByHash(HASH).getVerdict());

        setUp();
        deliver(signed(VerdictType.COMPLIANT, T + 1_000L, registryKeys.getPrivate()));
        deliver(signed(VerdictType.INCONCLUSIVE, T, registryKeys.getPrivate()));
        assertEquals("a COMPLIANT signed after the retraction is the newer fact",
                VerdictType.COMPLIANT, replica.getVerdictByHash(HASH).getVerdict());
    }

    @Test
    public void newerCompliantReplacesOlderCompliant() throws Exception {
        deliver(signed(VerdictType.COMPLIANT, T, registryKeys.getPrivate()));
        deliver(signed(VerdictType.COMPLIANT, T + 60_000L, registryKeys.getPrivate()));

        assertEquals(T + 60_000L, replica.getVerdictByHash(HASH).getTimestamp());
    }

    @Test
    public void verdictSignedByAnotherKeyIsNotStored() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(1024);
        KeyPair attacker = kpg.generateKeyPair();
        deliver(signed(VerdictType.COMPLIANT, T, attacker.getPrivate()));

        assertNull(replica.getVerdictByHash(HASH));
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    private void deliver(RegistryVerdict verdict) throws Exception {
        replica.notify(new VerdictEvent("primary", 1L, seqNum++, null, verdict));
    }

    private static RegistryVerdict signed(VerdictType type, long timestamp,
                                          PrivateKey key) throws Exception {
        Uri[] urls = new Uri[]{ new Uri(
                new StringBuilder("urn:sha256:").append(HASH).toString()) };
        return signed(urls, type, timestamp, key);
    }

    private static RegistryVerdict signed(Uri[] urls, VerdictType type,
                                          long timestamp, PrivateKey key)
            throws Exception {
        String[] strings = new String[urls.length];
        for (int i = 0; i < urls.length; i++) {
            strings[i] = urls[i].toString();
        }
        Signature sig = Signature.getInstance(SIG_ALGORITHM);
        sig.initSign(key);
        sig.update(RegistryVerdict.signedContent(strings, type, timestamp));
        return new RegistryVerdict(urls, type, timestamp, sig.sign());
    }

    /** The replica under test is never started, so the primary is never called. */
    private static VerdictRegistry unusedPrimary() {
        return (VerdictRegistry) Proxy.newProxyInstance(
                VerdictRegistry.class.getClassLoader(),
                new Class<?>[]{ VerdictRegistry.class },
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        throw new UnsupportedOperationException(method.getName());
                    }
                });
    }

    private static final class NeverExported implements Exporter {
        @Override
        public Remote export(Remote impl) {
            throw new UnsupportedOperationException("export");
        }
        @Override
        public boolean unexport(boolean force) {
            return true;
        }
    }
}
