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

package net.jini.core.constraint;

import java.io.IOException;
import java.io.InvalidObjectException;
import java.io.ObjectStreamException;
import java.io.Serializable;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.Resolve;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.PutArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;

/**
 * Represents a constraint that the confidentiality of message contents must
 * hold against an adversary who records the exchange now and later has a
 * cryptographically relevant quantum computer.
 * <p>
 * That is, the session keys that protect the messages are established by a key
 * exchange that includes a post-quantum key encapsulation mechanism, so that
 * the recorded exchange does not reveal them, and the cipher that encrypts the
 * messages has a 256-bit key. The constraint does not concern authentication:
 * the signatures of the certificates that identify the peers are not covered.
 * <p>
 * A connection that satisfies this constraint encrypts, so it also satisfies
 * {@link Confidentiality#YES}. A transport that cannot guarantee both parts
 * must not claim to support the constraint: a requirement for it then fails
 * with an unsupported constraint exception, and is never met by a connection
 * that is merely encrypted.
 * <p>
 * There is no <code>NO</code> instance, because "must not be quantum safe"
 * means nothing. Deserialization of this class produces only {@link #YES},
 * so decoded instances are comparable with <code>==</code>: a serialized
 * form whose field is <code>false</code> is rejected, and so is a Java
 * serialization stream whose field is absent, which reads as
 * <code>false</code>; an atomic stream whose field is absent reads as
 * <code>YES</code>. The transports compare with
 * <code>==</code>, so any other instance satisfies nothing.
 * <p>
 * <b>TLS.</b> A TLS connection satisfies this constraint when all of the
 * following hold. The rule is stated in terms of the protocol, with the code
 * points of the IANA TLS registries, so that an implementation in any
 * language can meet it:
 * <ul>
 * <li>The protocol is TLS 1.3.
 * <li>The cipher suite is <code>TLS_AES_256_GCM_SHA384</code> (0x1302) or
 * <code>TLS_CHACHA20_POLY1305_SHA256</code> (0x1303).
 * <li>The handshake of this connection performed a key exchange in the group
 * <code>X25519MLKEM768</code> (0x11EC), the hybrid of X25519 and ML-KEM-768,
 * and the traffic keys depend on its shared secret. This holds for a resumed
 * session too: resumption must use the mode <code>psk_dhe_ke</code> with
 * that group, so that a key exchange is made afresh, and a resumption from
 * the pre-shared key alone (<code>psk_ke</code>) does not satisfy the
 * constraint, whatever session the key came from.
 * <li>No message covered by the constraint is sent or accepted as 0-RTT early
 * data, which is protected by a key derived from an earlier session alone.
 * </ul>
 * A pre-shared key established out of band is no exception: it too must be
 * combined with a key exchange in that group.
 * <p>
 * An implementation that can read the group its handshake negotiated may
 * check it afterwards, provided it does so before any message covered by the
 * constraint is given to TLS to send, since a TLS library may send what was
 * written before the handshake finished as soon as it finishes. One that
 * cannot must make the outcome certain
 * beforehand, by enabling no group but the one above for that handshake and
 * by neither offering nor accepting <code>psk_ke</code> or early data.
 * <p>
 * The TLS endpoints of <code>net.jini.jeri.ssl</code> take the second course,
 * because the public JSSE API does not report the negotiated group, and they
 * claim the constraint only on the SunJSSE provider, which honours the
 * restriction of the groups, resumes with <code>psk_dhe_ke</code> only and
 * sends no early data (as read in the source of a JDK 27 build on
 * 2026-12-07; the first also shown by handshakes). A client endpoint
 * supports the constraint as a requirement whenever that provider has the
 * group, and not as a preference. A server endpoint supports it only when
 * the groups it negotiates are all quantum safe; see
 * <code>net.jini.jeri.ssl.SslServerEndpoint</code>.
 *
 * @since 4.0
 */
@AtomicSerial
public final class QuantumSafeConfidentiality
				implements InvocationConstraint, Serializable, Resolve
{
    private static final long serialVersionUID = -4259127033860317645L;

    public static SerialForm[] serialForm(){
        return new SerialForm[]{
            new SerialForm("val", Boolean.TYPE)
        };
    }

    public static void serialize(PutArg arg, QuantumSafeConfidentiality c) throws IOException{
        arg.put("val", c.val);
        arg.writeArgs();
    }

    /**
     * Transmit message contents so that they stay confidential against an
     * adversary who records the exchange now and later has a cryptographically
     * relevant quantum computer.
     */
    public static final QuantumSafeConfidentiality YES =
	    new QuantumSafeConfidentiality(true);

    /**
     * Always <code>true</code>; kept as a field so that the serialized form of
     * this class has the same shape as that of its neighbours, and so that a
     * stream that encodes anything else can be told apart and refused.
     *
     * @serial
     */
    private final boolean val;

    /**
     * Simple constructor.
     *
     * @param val <code>true</code> for <code>YES</code>
     */
    private QuantumSafeConfidentiality(boolean val) {
	this.val = val;
    }

    /**
     * AtomicSerial constructor.
     * <p>
     * A field that is absent reads as <code>true</code>, which is the one
     * valid encoding.
     *
     * @param arg atomic deserialization parameter
     * @throws IOException if there are I/O errors while reading from GetArg's
     *         underlying <code>InputStream</code>
     * @throws InvalidObjectException if the field is <code>false</code>
     */
    public QuantumSafeConfidentiality(GetArg arg)
	    throws IOException, ClassNotFoundException
    {
	this(requireTrue(arg.get("val", true)));
    }

    /**
     * Refuses the one value that would otherwise make a second instance with
     * a meaning that no transport could honour.
     */
    private static boolean requireTrue(boolean val) throws InvalidObjectException {
	if (!val) {
	    throw new InvalidObjectException(
		"QuantumSafeConfidentiality has only the value YES");
	}
	return val;
    }

    /**
     * Returns a string representation of this object.
     */
    @Override
    public String toString() {
	return "QuantumSafeConfidentiality.YES";
    }

    /**
     * Canonicalize so that <code>==</code> can be used.
     *
     * @return {@link #YES}
     * @throws InvalidObjectException if this instance is not <code>YES</code>
     */
    public Object readResolve() throws ObjectStreamException {
	requireTrue(val);
	return YES;
    }
}
