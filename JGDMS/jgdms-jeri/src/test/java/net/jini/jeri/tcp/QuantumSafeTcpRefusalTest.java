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

package net.jini.jeri.tcp;

import java.io.IOException;
import net.jini.core.constraint.Confidentiality;
import net.jini.core.constraint.InvocationConstraint;
import net.jini.core.constraint.InvocationConstraints;
import net.jini.core.constraint.QuantumSafeConfidentiality;
import net.jini.io.UnsupportedConstraintException;
import net.jini.jeri.OutboundRequestIterator;
import org.junit.Assert;
import org.junit.Test;

/**
 * The plaintext tcp transport cannot keep anything confidential, so a
 * requirement for QuantumSafeConfidentiality is refused with an
 * UnsupportedConstraintException, as for Confidentiality.YES, and never taken
 * for met.  A preference is dropped, as every unsupported preference is.
 *
 * <p>Runtime tier: fast; the client check connects to a closed loopback port
 * only for the control that is not refused.
 */
public class QuantumSafeTcpRefusalTest {

    private static final InvocationConstraints REQUIRED =
        new InvocationConstraints(QuantumSafeConfidentiality.YES, null);
    private static final InvocationConstraints PREFERRED =
        new InvocationConstraints(null, QuantumSafeConfidentiality.YES);

    @Test
    public void theServerEndpointRefusesTheRequirement() throws Exception {
        TcpServerEndpoint se = TcpServerEndpoint.getInstance(0);
        try {
            se.checkConstraints(REQUIRED);
            Assert.fail("a plaintext server cannot meet QuantumSafeConfidentiality");
        } catch (UnsupportedConstraintException expected) {
            Assert.assertTrue(expected.getMessage(),
                expected.getMessage().contains("QuantumSafeConfidentiality"));
        }
        try {
            se.checkConstraints(new InvocationConstraints(
                new InvocationConstraint[] {
                    Confidentiality.NO, QuantumSafeConfidentiality.YES },
                null));
            Assert.fail("one constraint that is met does not excuse the other");
        } catch (UnsupportedConstraintException expected) {
            // refused
        }
    }

    /** The refusal is about the constraint: what tcp does support is still accepted. */
    @Test
    public void theServerEndpointStillAcceptsWhatItSupports() throws Exception {
        TcpServerEndpoint se = TcpServerEndpoint.getInstance(0);
        Assert.assertNotNull(se.checkConstraints(
            new InvocationConstraints(Confidentiality.NO, null)));
        Assert.assertNotNull("a preference that cannot be met is dropped",
            se.checkConstraints(PREFERRED));
    }

    @Test
    public void theClientEndpointRefusesTheRequirement() throws Exception {
        TcpEndpoint ep = TcpEndpoint.getInstance("127.0.0.1", 1);
        OutboundRequestIterator it = ep.newRequest(REQUIRED);
        Assert.assertTrue(it.hasNext());
        try {
            it.next();
            Assert.fail("a plaintext client cannot meet QuantumSafeConfidentiality");
        } catch (UnsupportedConstraintException expected) {
            // refused before any connection is attempted
        }
    }

    /**
     * The control for the refusal above: the same endpoint, with a constraint
     * that tcp supports, gets as far as connecting, so what was refused was the
     * constraint and not the endpoint.
     */
    @Test
    public void theClientEndpointGetsAsFarAsConnectingWithoutTheRequirement()
        throws Exception
    {
        TcpEndpoint ep = TcpEndpoint.getInstance("127.0.0.1", 1);
        for (InvocationConstraints constraints : new InvocationConstraints[] {
                 new InvocationConstraints(Confidentiality.NO, null), PREFERRED })
        {
            OutboundRequestIterator it = ep.newRequest(constraints);
            Assert.assertTrue(it.hasNext());
            try {
                it.next();
                Assert.fail("nothing listens on port 1");
            } catch (UnsupportedConstraintException refused) {
                Assert.fail("tcp must not refuse " + constraints + ": " + refused);
            } catch (IOException connectFailed) {
                // got as far as connecting
            }
        }
    }
}
