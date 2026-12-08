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

package org.apache.river.discovery.ssl;

import net.jini.core.constraint.InvocationConstraint;
import net.jini.core.constraint.InvocationConstraints;
import net.jini.core.constraint.QuantumSafeConfidentiality;
import net.jini.io.UnsupportedConstraintException;
import net.jini.jeri.ssl.ConfidentialityStrength;
import org.junit.Assert;
import org.junit.Test;

/**
 * The net.jini.discovery.ssl format hashes its handshake with SHA-1, and so
 * refuses ConfidentialityStrength.STRONG.  It must refuse
 * QuantumSafeConfidentiality with it, on both sides, as a requirement and as
 * a preference: a caller who asks for the stronger of the two is not to be
 * served by a format that is refused for the weaker.
 */
public class QuantumSafeDiscoveryRefusalTest {

    private static InvocationConstraints required(InvocationConstraint c) {
	return new InvocationConstraints(c, null);
    }

    private static InvocationConstraints preferred(InvocationConstraint c) {
	return new InvocationConstraints(null, c);
    }

    private static void assertClientRefuses(InvocationConstraints constraints) {
	try {
	    new Client().checkUnicastDiscoveryConstraints(constraints);
	    Assert.fail("client accepted " + constraints);
	} catch (UnsupportedConstraintException expected) {
	    Assert.assertTrue(expected.getMessage(),
		expected.getMessage().contains("SHA-1"));
	}
    }

    private static void assertServerRefuses(InvocationConstraints constraints) {
	try {
	    new Server().checkUnicastDiscoveryConstraints(constraints);
	    Assert.fail("server accepted " + constraints);
	} catch (UnsupportedConstraintException expected) {
	    Assert.assertTrue(expected.getMessage(),
		expected.getMessage().contains("SHA-1"));
	}
    }

    @Test
    public void clientRefusesQuantumSafeConfidentiality() {
	assertClientRefuses(required(QuantumSafeConfidentiality.YES));
	assertClientRefuses(preferred(QuantumSafeConfidentiality.YES));
    }

    @Test
    public void serverRefusesQuantumSafeConfidentiality() {
	assertServerRefuses(required(QuantumSafeConfidentiality.YES));
	assertServerRefuses(preferred(QuantumSafeConfidentiality.YES));
    }

    /** The refusal it is modelled on, so the two cannot drift apart unseen. */
    @Test
    public void bothStillRefuseStrong() {
	assertClientRefuses(required(ConfidentialityStrength.STRONG));
	assertServerRefuses(required(ConfidentialityStrength.STRONG));
    }
}
