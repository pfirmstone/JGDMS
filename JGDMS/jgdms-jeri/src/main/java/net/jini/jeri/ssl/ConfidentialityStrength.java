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

import java.io.IOException;
import java.io.Serializable;
import net.jini.core.constraint.Confidentiality;
import net.jini.core.constraint.InvocationConstraint;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.Resolve;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.PutArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;

/**
 * Represents a constraint that, if confidentiality of message contents is
 * ensured, the specified strength of confidentiality be used. <p>
 *
 * The use of an instance of this constraint does not directly imply a {@link
 * Confidentiality#YES} constraint; that must be specified separately to ensure
 * that confidentiality is actually ensured. <p>
 *
 * The endpoints in this package are strong by default.  A cipher suite that
 * does not meet {@link #STRONG} is acceptable for a remote call only when
 * the requirements include {@link #WEAK}, either directly or as one of a set
 * of alternatives.  This is decided for each remote call from its
 * constraints; the TLS handshake itself may select any supported suite that
 * both peers enable.
 * Constraints that require {@link Confidentiality#YES} alone, or that say
 * nothing about confidentiality, are met only by a suite that meets
 * <code>STRONG</code>, and a preference for <code>WEAK</code> does not admit
 * a weaker suite. <p>
 *
 * The endpoints in this package negotiate TLS 1.3 only, so only TLS 1.3
 * cipher suites are supported. <p>
 *
 * Serialization for this class is guaranteed to produce instances that are
 * comparable with <code>==</code>.  For future security, this may be converted
 * to an enum, which is a breaking change, in order to honor the preceding statement.<p>
 *
 * This constraint is supported by the endpoints defined in this package. <p>
 *
 * The {@link SslTrustVerifier} trust verifier may be used for establishing
 * trust in remote proxies that use instances of this class.
 *
 * 
 * @see SslEndpoint
 * @see SslServerEndpoint
 * @see HttpsEndpoint
 * @see HttpsServerEndpoint
 * @see SslTrustVerifier
 * @since 2.0
 */
@AtomicSerial
public final class ConfidentialityStrength
    implements InvocationConstraint, Serializable, Resolve
{
    /* -- Fields -- */

    private static final long serialVersionUID = -5413316999614306469L;
    
    public static SerialForm[] serialForm(){
        return new SerialForm[]{
            new SerialForm("value", Boolean.TYPE)
        };
    }
    
    public static void serialize(PutArg arg, ConfidentialityStrength cs) 
            throws IOException{
        arg.put("value", cs.value);
        arg.writeArgs();
    }

    /**
     * RFC 9325 (which replaces RFC 7525) current best practice, if
     * confidentiality of message contents is ensured, then use strong
     * confidentiality for message contents. <p>
     * STRONG confidentiality isn't possible, unless both client and server
     * are authenticated.
     * <p>
     * Guidance:
     * <ul>
     * <li> Keys used for strong encryption must not be shared by WEAK encryption connections.
     * <li> Public Keys lengths used must follow the guidance of RFC 9325.
     * </ul>
     *
     * For the endpoints in this package, this constraint is supported by
     * TLS 1.3 cipher suites with the following cipher algorithms:
     *
     * <ul>
     * <li> AES_128_GCM
     * <li> AES_256_GCM
     * <li> CHACHA20_POLY1305
     * <li> AES_128_CCM
     * </ul>
     *
     * Key exchange in TLS 1.3 is ephemeral, with forward secrecy, in every
     * mode but resumption from a pre-shared key alone (psk_ke), which the
     * default JSSE provider neither offers nor accepts.
     */
    public static final ConfidentialityStrength STRONG =
	new ConfidentialityStrength(true);

    /**
     * If confidentiality of message contents is ensured, then use weak
     * confidentiality for message contents. <p>
     * As a requirement this demands a suite that does not meet
     * {@link #STRONG}; it is not a lower bound that a strong suite also
     * satisfies.  It should not be used unless a peer can do no better.
     * <p>
     * For the endpoints in this package, this constraint is supported by
     * TLS 1.3 cipher suites with the following cipher algorithm, which the
     * JSSE provider must supply; the default provider does not, and there
     * this constraint cannot be met:
     *
     * <ul>
     * <li> AES_128_CCM_8 (authentication tag truncated to 64 bits)
     * </ul>
     *
     * The AES_128_CBC, AES_256_CBC, 3DES_EDE_CBC and RC4_128 suites that
     * earlier versions listed here, and that Apache River and Jini classed
     * as STRONG, belong to TLS 1.2 and earlier and are no longer supported.
     */
    public static final ConfidentialityStrength WEAK =
	new ConfidentialityStrength(false);

    /**
     * <code>true</code> for <code>STRONG</code>, <code>false</code> for
     * <code>WEAK</code>
     *
     * @serial
     */
    private final boolean value;

    /* -- Methods -- */
    
    public ConfidentialityStrength(GetArg arg) throws IOException, ClassNotFoundException{
	this(arg.get("value", true));
    }

    /**
     * Simple constructor.
     *
     * @param value <code>true</code> for <code>STRONG</code>, <code>false</code>
     *	      for <code>WEAK</code>
     */
    private ConfidentialityStrength(boolean value) {
	this.value = value;
    }

    /** Returns a string representation of this object. */
    @Override
    public String toString() {
	return value
	    ? "ConfidentialityStrength.STRONG"
	    : "ConfidentialityStrength.WEAK"; 
    }

    /** Canonicalize so that <code>==</code> can be used. */
    public Object readResolve() {
	return value ? STRONG : WEAK;
    }
}
