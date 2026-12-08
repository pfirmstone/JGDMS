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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InvalidObjectException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.lang.reflect.Field;
import java.util.Collection;
import java.util.Collections;
import net.jini.io.MarshalledInstance;
import org.apache.river.api.io.AtomicMarshalledInstance;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * The one value of QuantumSafeConfidentiality survives the atomic codec as the
 * same instance, and a stream that carries anything else is refused.  The DER
 * codec is not on this module's test classpath; its round trip is in
 * {@code ProxyPartsAtomicAuditTest} of jgdms-jeri.
 *
 * <p>Runtime tier: fast, in-process, no network.
 */
public class QuantumSafeConfidentialityTest {

    /** A GetArg that carries the one boolean field of the class, or none. */
    private static final class ValArg extends GetArg {
	private final Boolean val;

	/** @param val the value of the field "val", or null for a stream without it */
	ValArg(Boolean val) {
	    super();
	    this.val = val;
	}

	@Override
	protected Object lookup(Class<?> callerClass, String name) {
	    return val == null ? ABSENT : val;
	}

	@Override
	protected boolean isDefaulted(Class<?> callerClass, String name) {
	    return val == null;
	}

	@Override
	public Class[] serialClasses() {
	    return new Class[] { QuantumSafeConfidentiality.class };
	}

	@Override
	public Collection getObjectStreamContext() {
	    return Collections.emptyList();
	}
    }

    /**
     * An instance whose field is false, which the class itself cannot make: the
     * only way a second value can reach a stream is a sender that is not this
     * class.  Built by reflection so that the real encoder writes it.
     */
    private static QuantumSafeConfidentiality falseInstance() throws Exception {
	QuantumSafeConfidentiality bad =
	    new QuantumSafeConfidentiality(new ValArg(Boolean.TRUE));
	Field val = QuantumSafeConfidentiality.class.getDeclaredField("val");
	val.setAccessible(true);
	val.setBoolean(bad, false);
	return bad;
    }

    private static boolean hasInvalidObject(Throwable t) {
	for (Throwable c = t; c != null; c = c.getCause()) {
	    if (c instanceof InvalidObjectException) {
		return true;
	    }
	}
	return false;
    }

    @Test
    public void atomicRoundTripReturnsTheSameInstance() throws Exception {
	QuantumSafeConfidentiality copy =
	    new AtomicMarshalledInstance(QuantumSafeConfidentiality.YES)
		.get(false, QuantumSafeConfidentiality.class);
	assertSame(QuantumSafeConfidentiality.YES, copy);
    }

    /** The wrapper that carries the constraint inside the other instance types. */
    @Test
    public void marshalledInstanceRoundTripReturnsTheSameInstance() throws Exception {
	Object copy = new MarshalledInstance(QuantumSafeConfidentiality.YES).get(false);
	assertSame(QuantumSafeConfidentiality.YES, copy);
    }

    @Test
    public void javaSerializationRoundTripReturnsTheSameInstance() throws Exception {
	ByteArrayOutputStream bos = new ByteArrayOutputStream();
	try (ObjectOutputStream out = new ObjectOutputStream(bos)) {
	    out.writeObject(QuantumSafeConfidentiality.YES);
	}
	try (ObjectInputStream in = new ObjectInputStream(
		new ByteArrayInputStream(bos.toByteArray())))
	{
	    assertSame(QuantumSafeConfidentiality.YES, in.readObject());
	}
    }

    /** A stream that carries val=false, written by the real atomic encoder. */
    @Test
    public void atomicStreamWithValFalseIsRefused() throws Exception {
	QuantumSafeConfidentiality bad = falseInstance();
	try {
	    Object copy = new AtomicMarshalledInstance(bad)
		.get(false, QuantumSafeConfidentiality.class);
	    fail("a stream with val=false was decoded as " + copy);
	} catch (Exception expected) {
	    assertTrue("refused for the wrong reason: " + expected,
		       hasInvalidObject(expected));
	}
    }

    /** The same refusal on the Java serialization path, through readResolve. */
    @Test
    public void javaSerializationStreamWithValFalseIsRefused() throws Exception {
	ByteArrayOutputStream bos = new ByteArrayOutputStream();
	try (ObjectOutputStream out = new ObjectOutputStream(bos)) {
	    out.writeObject(falseInstance());
	}
	try (ObjectInputStream in = new ObjectInputStream(
		new ByteArrayInputStream(bos.toByteArray())))
	{
	    Object copy = in.readObject();
	    fail("a stream with val=false was decoded as " + copy);
	} catch (InvalidObjectException expected) {
	    // the class has only the value YES
	}
    }

    @Test
    public void atomicConstructorRefusesFalse() throws Exception {
	try {
	    new QuantumSafeConfidentiality(new ValArg(Boolean.FALSE));
	    fail("val=false must be refused");
	} catch (InvalidObjectException expected) {
	    // the class has only the value YES
	}
    }

    /** One valid encoding: a stream without the field reads as YES. */
    @Test
    public void absentFieldDecodesToTheOneValue() throws Exception {
	assertSame(QuantumSafeConfidentiality.YES,
		   new QuantumSafeConfidentiality(new ValArg(null)).readResolve());
	assertSame(QuantumSafeConfidentiality.YES,
		   new QuantumSafeConfidentiality(new ValArg(Boolean.TRUE)).readResolve());
    }

    /** A second instance, whatever made it, is never resolved to YES. */
    @Test
    public void readResolveRefusesAnInstanceThatIsNotYes() throws Exception {
	try {
	    falseInstance().readResolve();
	    fail("an instance with val=false must not resolve to YES");
	} catch (InvalidObjectException expected) {
	    // the class has only the value YES
	}
    }

    /**
     * The constraint is its own type, so a transport that does not know it
     * cannot mistake it for Confidentiality, which every encrypting suite meets.
     */
    @Test
    public void isNotConfidentialityAndIsAnInvocationConstraint() {
	InvocationConstraint c = QuantumSafeConfidentiality.YES;
	assertFalse(c instanceof Confidentiality);
	assertNotEquals(Confidentiality.YES, c);
	assertEquals("QuantumSafeConfidentiality.YES", c.toString());
    }

    @Test
    public void usableAsRequirementAndPreference() {
	InvocationConstraints required =
	    new InvocationConstraints(QuantumSafeConfidentiality.YES, null);
	assertTrue(required.requirements().contains(QuantumSafeConfidentiality.YES));
	InvocationConstraints preferred =
	    new InvocationConstraints(null, QuantumSafeConfidentiality.YES);
	assertTrue(preferred.preferences().contains(QuantumSafeConfidentiality.YES));
    }
}
