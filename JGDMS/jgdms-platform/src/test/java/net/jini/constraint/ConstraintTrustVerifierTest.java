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

package net.jini.constraint;

import java.rmi.RemoteException;
import java.util.Collection;
import java.util.Collections;
import net.jini.core.constraint.Confidentiality;
import net.jini.core.constraint.InvocationConstraint;
import net.jini.core.constraint.InvocationConstraints;
import net.jini.core.constraint.QuantumSafeConfidentiality;
import net.jini.security.TrustVerifier;
import org.junit.Test;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Which constraints {@link ConstraintTrustVerifier} vouches for.  A proxy that
 * carries a constraint the verifier does not know is not trusted, so the new
 * QuantumSafeConfidentiality has to be on its list for a client to accept a
 * proxy that requires it.
 *
 * <p>Runtime tier: fast, in-process.
 */
public class ConstraintTrustVerifierTest {

    /** A context that trusts what the verifier trusts, as the verifier chain does. */
    private static final class VerifierContext implements TrustVerifier.Context {
	private final ConstraintTrustVerifier verifier = new ConstraintTrustVerifier();

	@Override
	public boolean isTrustedObject(Object obj) throws RemoteException {
	    return verifier.isTrustedObject(obj, this);
	}

	@Override
	public ClassLoader getClassLoader() {
	    return ConstraintTrustVerifierTest.class.getClassLoader();
	}

	@Override
	public Collection getCallerContext() {
	    return Collections.emptyList();
	}
    }

    private final TrustVerifier.Context ctx = new VerifierContext();

    private boolean trusted(Object o) throws RemoteException {
	return new ConstraintTrustVerifier().isTrustedObject(o, ctx);
    }

    @Test
    public void trustsQuantumSafeConfidentiality() throws Exception {
	assertTrue(trusted(QuantumSafeConfidentiality.YES));
    }

    @Test
    public void trustsItInsideConstraintsAndMethodConstraints() throws Exception {
	InvocationConstraints required =
	    new InvocationConstraints(QuantumSafeConfidentiality.YES, null);
	InvocationConstraints preferred =
	    new InvocationConstraints(null, QuantumSafeConfidentiality.YES);
	assertTrue(trusted(required));
	assertTrue(trusted(preferred));
	assertTrue(trusted(new BasicMethodConstraints(required)));
    }

    /** A constraint of a class that no verifier has heard of. */
    private static final class Unlisted implements InvocationConstraint {
    }

    /** The verifier is a list, not a blanket: what it does not name is refused. */
    @Test
    public void stillRefusesAConstraintItDoesNotName() throws Exception {
	assertTrue(trusted(Confidentiality.YES));
	assertFalse(trusted(new Unlisted()));
	assertFalse(trusted(new InvocationConstraints(new Unlisted(),
						      QuantumSafeConfidentiality.YES)));
    }
}
