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

package net.jini.jeri;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.net.URL;
import java.security.AccessControlContext;
import java.security.CodeSource;
import java.security.DomainCombiner;
import java.security.ProtectionDomain;
import java.security.cert.Certificate;
import java.util.HashSet;
import java.util.Set;
import javax.security.auth.Subject;
import net.jini.security.Security;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

/**
 * Verifies that {@link RemoteContextCodec#marshal} captures every reducing domain of
 * the sender's context.  The capture runs through a {@code DomainCombiner} that only
 * {@code AccessController.getContext()} drives, so if the combiner were not invoked
 * the codec would send no domains and the remote call would run unreduced.
 *
 * <p>Run both without a SecurityManager (the default build) and with one
 * ({@code -Pdirtychai}), which is the only configuration production marshals in
 * ({@code BasicInvocationHandler} marshals a context only when one is installed).
 * Locations are compared as sets: {@code AccessControlContext} deduplicates its
 * domains through a {@code HashSet}, so their order is not a contract.
 */
public class RemoteContextCodecExtractDomainsTest {

    private static final String A = "http://host/a.jar";
    private static final String B = "http://host/b.jar";
    private static final String C = "http://host/c.jar";

    @Test
    public void everyReducingDomainIsCaptured() throws Exception {
        Assert.assertEquals(expected(A, B), locations(roundTrip(context(A, B))));
    }

    /**
     * The context cache exists only once a SecurityManager is installed, and the
     * codec's wrapping context is a cache key; a cache hit that returned a context
     * holding an earlier capture's combiner would leave the later capture empty.
     * The same context instance is marshalled twice, then a different one.
     */
    @Test
    public void sameContextIsCapturedEveryTime() throws Exception {
        Assume.assumeTrue("the context cache exists only under a SecurityManager",
                System.getSecurityManager() != null);
        AccessControlContext acc = context(A, B);
        DomainCombiner probe = new NoOpCombiner();
        Assert.assertSame("positive control: the context cache is live",
                Security.create(acc, probe), Security.create(acc, probe));
        Assert.assertEquals("first capture", expected(A, B), locations(roundTrip(acc)));
        Assert.assertEquals("second capture of the same context", expected(A, B),
                locations(roundTrip(acc)));
        Assert.assertEquals("capture of a different context", expected(C),
                locations(roundTrip(context(C))));
    }

    /**
     * The given locations, plus this codec's own codebase when a SecurityManager is
     * installed: DirtyChai's {@code doPrivileged} appends the caller's domain to
     * limit the privileged context, and the codec sends it as a reducer.
     */
    private static Set<String> expected(String... urls) {
        Set<String> s = new HashSet<String>();
        for (String u : urls) s.add(u);
        if (System.getSecurityManager() != null) {
            s.add(RemoteContextCodec.class.getProtectionDomain().getCodeSource()
                    .getLocation().toExternalForm());
        }
        return s;
    }

    private static Set<String> locations(ProtectionDomain[] domains) {
        Set<String> s = new HashSet<String>();
        for (ProtectionDomain pd : domains) {
            CodeSource cs = pd.getCodeSource();
            URL loc = cs == null ? null : cs.getLocation();
            s.add(loc == null ? null : loc.toExternalForm());
        }
        Assert.assertEquals("no location sent twice", domains.length, s.size());
        return s;
    }

    private static AccessControlContext context(String... urls) throws Exception {
        ProtectionDomain[] pds = new ProtectionDomain[urls.length];
        for (int i = 0; i < urls.length; i++) {
            pds[i] = new ProtectionDomain(
                    new CodeSource(new URL(urls[i]), (Certificate[]) null), null);
        }
        return new AccessControlContext(pds);
    }

    private static ProtectionDomain[] roundTrip(AccessControlContext acc)
            throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            RemoteContextCodec.marshal(out, acc);
        }
        ObjectInputStream in =
                new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()));
        return RemoteContextCodec.unmarshal(in, new Subject());
    }

    private static final class NoOpCombiner implements DomainCombiner {
        public ProtectionDomain[] combine(ProtectionDomain[] current,
                                          ProtectionDomain[] assigned) {
            return current;
        }
    }
}
