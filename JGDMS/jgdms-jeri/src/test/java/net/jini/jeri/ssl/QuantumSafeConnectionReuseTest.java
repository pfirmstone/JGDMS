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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import javax.net.SocketFactory;
import net.jini.core.constraint.ClientAuthentication;
import net.jini.core.constraint.Confidentiality;
import net.jini.core.constraint.Integrity;
import net.jini.core.constraint.InvocationConstraint;
import net.jini.core.constraint.InvocationConstraints;
import net.jini.core.constraint.QuantumSafeConfidentiality;
import net.jini.core.constraint.ServerAuthentication;
import net.jini.jeri.OutboundRequestIterator;
import net.jini.jeri.connection.OutboundRequestHandle;
import org.apache.river.jeri.internal.SslEndpointInternalsAccess;
import org.apache.river.jeri.internal.connection.ConnManager;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * A connection made without the restriction of its named groups is never
 * reused for a call that requires QuantumSafeConfidentiality, because nothing
 * shows which group it negotiated.
 *
 * <p>A call-level outcome cannot show this: a client that restricted its groups
 * succeeds against a server at its default groups whether or not it reused an
 * unrestricted connection.  So the test drives the production decision itself,
 * {@code SslConnection.useFor} and the selection of {@code
 * SslEndpointImpl.connect(handle, active, idle)} that calls it, on real
 * connections that really handshook with a real server.  The call contexts
 * are the ones the production {@code Endpoint.newRequest} builds, taken from
 * the connection manager seam that the discovery providers use; the control
 * context is a copy of the requiring one in every field but the flag, so the
 * flag is the only difference under test, and the control's own answer (true)
 * is asserted first so that a false answer for the other cannot be about
 * anything else.
 *
 * <p>Runtime tier: two loopback handshakes per path, a second or so each.
 */
public class QuantumSafeConnectionReuseTest {

    private static final InvocationConstraint[] QUANTUM_SAFE = {
        ClientAuthentication.YES, ServerAuthentication.YES,
        Integrity.YES, Confidentiality.YES, QuantumSafeConfidentiality.YES };

    @BeforeClass
    public static void setUpClass() throws Exception {
        S0Fixture.setUp();
    }

    @AfterClass
    public static void tearDownClass() throws Exception {
        S0Fixture.tearDown();
    }

    /** Keeps the handle that the production newRequest builds. */
    private static final class Capture implements ConnManager {
        OutboundRequestHandle handle;

        @Override
        public OutboundRequestIterator newRequest(OutboundRequestHandle handle) {
            this.handle = handle;
            return null;
        }
    }

    /** The call context that the endpoint makes for the constraints, as the client. */
    private static CallContext callContext(SslEndpoint ep, Capture capture)
        throws Exception
    {
        capture.handle = null;
        javax.security.auth.Subject.callAs(S0Fixture.client.subject,
            (Callable<Object>) () -> ep.newRequest(
                new InvocationConstraints(QUANTUM_SAFE, null)));
        Assert.assertNotNull("the endpoint did not build a call context",
                             capture.handle);
        return (CallContext) capture.handle;
    }

    /** A copy of the context that differs in the flag and in nothing else. */
    private static CallContext withFlag(CallContext c, boolean quantumSafeRequired) {
        return new CallContext(
            c.endpoint, c.endpointImpl, c.clientSubject, c.clientAuthRequired,
            c.clientPrincipals, c.serverPrincipals, Arrays.asList(c.cipherSuites),
            c.integrityRequired, c.integrityPreferred, c.atomicityRequired,
            c.atomicityPreferred, quantumSafeRequired, c.marshallingRequired,
            c.marshallingPreferred, c.connectionTime);
    }

    private static SslConnection connect(SslEndpointImpl impl, CallContext c)
        throws Exception
    {
        return (SslConnection) javax.security.auth.Subject.callAs(
            S0Fixture.client.subject,
            (Callable<Object>) () -> impl.connect(c));
    }

    private void checkReuse(SocketFactory socketFactory) throws Exception {
        String what = socketFactory == null ? "SSLEngine path" : "SSLSocket path";
        try (S0Fixture.Listener l = S0Fixture.listen()) {
            SslEndpoint ep = socketFactory == null
                ? SslEndpoint.getInstance("localhost", l.port)
                : SslEndpoint.getInstance("localhost", l.port, socketFactory);
            Capture capture = new Capture();
            SslEndpointInternalsAccess.get()
                .setConnManagerFactory(ep, endpoint -> capture);

            CallContext requiring = callContext(ep, capture);
            Assert.assertTrue(what, requiring.quantumSafeRequired);
            CallContext control = withFlag(requiring, false);
            Assert.assertFalse(what, control.quantumSafeRequired);
            SslEndpointImpl impl = ep.impl;

            SslConnection unrestricted = connect(impl, control);
            SslConnection restricted = null;
            try {
                Assert.assertFalse(what + ": made for the control",
                                   unrestricted.quantumSafeKeyExchange);
                /* The precondition that makes the next assertion about the flag. */
                Assert.assertTrue(what + ": the control context is served by it",
                                  unrestricted.useFor(control));
                Assert.assertFalse(what + ": an unrestricted connection must not "
                    + "serve the requirement", unrestricted.useFor(requiring));

                /* The same decision, as the endpoint takes it. */
                Assert.assertSame(what, unrestricted, impl.connect(control,
                    Collections.singletonList(unrestricted),
                    Collections.emptyList()));
                Assert.assertNull(what + ": the endpoint must not choose it",
                    impl.connect(requiring,
                        Collections.singletonList(unrestricted),
                        Collections.emptyList()));

                restricted = connect(impl, requiring);
                Assert.assertTrue(what, restricted.quantumSafeKeyExchange);
                Assert.assertTrue(what + ": serves the requirement",
                                  restricted.useFor(requiring));
                Assert.assertTrue(what + ": may serve a call that does not require it",
                                  restricted.useFor(control));
                List<SslConnection> both = new ArrayList<>();
                both.add(unrestricted);
                both.add(restricted);
                Assert.assertSame(what + ": the endpoint skips the unrestricted "
                    + "one and chooses the restricted one", restricted,
                    impl.connect(requiring, both, Collections.emptyList()));
            } finally {
                unrestricted.close();
                if (restricted != null) {
                    restricted.close();
                }
            }
            if (restricted != null) {
                Assert.assertFalse(what + ": a closed connection keeps no claim",
                                   restricted.quantumSafeKeyExchange);
                Assert.assertFalse(what + ": and does not serve the requirement",
                                   restricted.useFor(requiring));
            }
        }
    }

    @Test(timeout = 120000)
    public void anUnrestrictedConnectionIsNotReusedOnTheEnginePath() throws Exception {
        checkReuse(null);
    }

    @Test(timeout = 120000)
    public void anUnrestrictedConnectionIsNotReusedOnTheSocketPath() throws Exception {
        checkReuse(SocketFactory.getDefault());
    }
}
