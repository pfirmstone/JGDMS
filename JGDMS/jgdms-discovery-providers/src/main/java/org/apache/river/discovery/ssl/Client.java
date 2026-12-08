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

import java.security.AccessController;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PrivilegedAction;
import javax.net.SocketFactory;
import net.jini.core.constraint.InvocationConstraints;
import net.jini.io.UnsupportedConstraintException;
import net.jini.jeri.Endpoint;
import net.jini.jeri.ssl.SslEndpoint;
import org.apache.river.discovery.internal.EndpointBasedClient;
import org.apache.river.jeri.internal.EndpointInternals;
import org.apache.river.jeri.internal.SslEndpointInternalsAccess;
import org.apache.river.discovery.internal.UnicastClient;
import org.osgi.annotation.bundle.Capability;
import org.osgi.annotation.bundle.Requirement;
import java.util.Iterator;
import java.util.Set;
import net.jini.core.constraint.InvocationConstraint;
import net.jini.core.constraint.QuantumSafeConfidentiality;
import net.jini.jeri.ssl.ConfidentialityStrength;

/**
 * Implements the client side of the <code>net.jini.discovery.ssl</code>
 * unicast discovery format.
 *
 * @author Sun Microsystems, Inc.
 * @since 2.0
 */
@Requirement(
	namespace="osgi.extender",
	filter="(osgi.extender=osgi.serviceloader.registrar)")
@Capability(
	namespace="osgi.serviceloader",
	name="org.apache.river.discovery.DiscoveryFormatProvider")
public class Client extends UnicastClient {
    
    public Client() {
	super(new ClientImpl());
    }

    private static final class ClientImpl extends EndpointBasedClient {

	private static EndpointInternals epi = 
	    AccessController.doPrivileged(new PrivilegedAction<EndpointInternals>() {
		public EndpointInternals run() {
		    return SslEndpointInternalsAccess.get();
		}
	    });
	
	/**
	 * Creates a new instance.
	 */
	ClientImpl() {
	    super("net.jini.discovery.ssl", epi);
	}

	// documentation inherited from EndpointBasedClient
	protected Endpoint getEndpoint(SocketFactory factory,
				       InvocationConstraints constraints)
	    throws UnsupportedConstraintException
	{
	    checkConstraints(constraints);
	    SslEndpoint endpoint = SslEndpoint.getInstance("ignored", 1, factory);
	    endpoint.checkConstraints(constraints);
	    return endpoint;
	}

	@Override
	protected MessageDigest handshakeHashAlgorithm() {
	    try {
		return MessageDigest.getInstance("SHA-1");
	    } catch (NoSuchAlgorithmException ex) {
		throw new AssertionError(ex);
	    }
	}
	
	/*
	 * QuantumSafeConfidentiality is refused with STRONG.  The SHA-1 hash
	 * guards the negotiation of the format against downgrade, not the
	 * confidentiality of the channel, so the connection itself could meet
	 * the constraint; but a caller who asks for the stronger of the two
	 * must not be served by a format that is refused for the weaker.  The
	 * formats of this package's sha224, sha256, sha384 and sha512
	 * subpackages, which hash with SHA-2, and net.jini.discovery.https,
	 * which has no such hash, accept it.
	 */
	private void checkConstraints(InvocationConstraints constraints) throws UnsupportedConstraintException{
	    Set<InvocationConstraint> required = constraints.requirements();
	    Iterator<InvocationConstraint> itReq = required.iterator();
	    while (itReq.hasNext()){
		InvocationConstraint c = itReq.next();
		if (c == ConfidentialityStrength.STRONG
			|| c instanceof QuantumSafeConfidentiality)
		    throw new UnsupportedConstraintException("SHA-1 is weak " + c);
	    }
	    Set<InvocationConstraint> pref = constraints.preferences();
	    Iterator<InvocationConstraint> itPref = pref.iterator();
	    while (itPref.hasNext()){
		InvocationConstraint c = itPref.next();
		if (c == ConfidentialityStrength.STRONG
			|| c instanceof QuantumSafeConfidentiality)
		    throw new UnsupportedConstraintException("SHA-1 is weak " + c);
	    }
	}
    }
}
