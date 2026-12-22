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
package au.net.zeus.jgdms.proxy;

import au.net.zeus.jgdms.der.stream.DerMarshalInputStream;
import au.net.zeus.jgdms.der.stream.DerMarshalOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInput;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import net.jini.admin.Administrable;
import net.jini.admin.JoinAdmin;
import net.jini.core.constraint.InvocationConstraints;
import net.jini.core.constraint.MarshallingFormat;
import net.jini.core.event.EventRegistration;
import net.jini.core.event.RemoteEventListener;
import net.jini.core.lease.Lease;
import net.jini.export.CodebaseAccessor;
import net.jini.lookup.ServiceAttributesAccessor;
import net.jini.lookup.ServiceIDAccessor;
import net.jini.lookup.ServiceProxyAccessor;
import net.jini.id.Uuid;
import net.jini.id.UuidFactory;
import net.jini.io.MarshalledInstance;
import net.jini.lease.ExpirationWarningEvent;
import net.jini.lease.LeaseRenewalSet;
import org.apache.river.admin.DestroyAdmin;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.PutArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;
import org.apache.river.api.io.AtomicSerial.Stateless;
import org.apache.river.lease.BasicRenewalFailureEvent;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * The classes of this module that carry a value in a serial field declared {@code Object}, sent
 * through a DER object stream, which is how a remote call carries them.
 */
public class ObjectFieldDerStreamRoundTripTest {

    private static Object overDer(Object value) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DerMarshalOutputStream out = new DerMarshalOutputStream(bytes)) {
            out.writeObject(value);
        }
        try (DerMarshalInputStream in = new DerMarshalInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            return ((ObjectInput) in).readObject();
        }
    }

    private static MarshalledInstance der(Object value) throws IOException {
        return new MarshalledInstance(value, Collections.emptyList(),
                new InvocationConstraints(MarshallingFormat.ATOMIC_DER, null));
    }

    // ── fixtures ────────────────────────────────────────────────────────────

    /** Stands for the handler of an exported service stub. */
    @AtomicSerial
    public static final class StubHandler implements InvocationHandler {
        public static SerialForm[] serialForm() {
            return new SerialForm[] { new SerialForm("name", String.class) };
        }

        public static void serialize(PutArg arg, StubHandler h) throws IOException {
            arg.put("name", h.name);
            arg.writeArgs();
        }

        final String name;

        StubHandler(String name) {
            this.name = name;
        }

        public StubHandler(GetArg arg) throws IOException, ClassNotFoundException {
            this(arg.get("name", null, String.class));
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            throw new UnsupportedOperationException(method.getName());
        }
    }

    /** A smart proxy adding nothing to {@link AbstractSmartProxy}. */
    @AtomicSerial
    @Stateless
    public static final class Smart extends AbstractSmartProxy {
        Smart(Object server, Uuid proxyID) {
            super(server, proxyID);
        }

        public Smart(GetArg arg) throws IOException, ClassNotFoundException {
            super(arg);
        }
    }

    @AtomicSerial
    public static final class RenewalSet implements LeaseRenewalSet {
        public static SerialForm[] serialForm() {
            return new SerialForm[] { new SerialForm("name", String.class) };
        }

        public static void serialize(PutArg arg, RenewalSet s) throws IOException {
            arg.put("name", s.name);
            arg.writeArgs();
        }

        final String name;

        RenewalSet(String name) {
            this.name = name;
        }

        public RenewalSet(GetArg arg) throws IOException, ClassNotFoundException {
            this(arg.get("name", null, String.class));
        }

        @Override public Lease getRenewalSetLease() { throw new UnsupportedOperationException(); }
        @Override public void renewFor(Lease l, long d, long r) { throw new UnsupportedOperationException(); }
        @Override public void renewFor(Lease l, long d) { throw new UnsupportedOperationException(); }
        @Override public Lease remove(Lease l) { throw new UnsupportedOperationException(); }
        @Override public Lease[] getLeases() { throw new UnsupportedOperationException(); }
        @Override public EventRegistration setExpirationWarningListener(
                RemoteEventListener l, long m, java.rmi.MarshalledObject h) { throw new UnsupportedOperationException(); }
        @Override public void clearExpirationWarningListener() { throw new UnsupportedOperationException(); }
        @Override public EventRegistration setRenewalFailureListener(
                RemoteEventListener l, java.rmi.MarshalledObject h) { throw new UnsupportedOperationException(); }
        @Override public void clearRenewalFailureListener() { throw new UnsupportedOperationException(); }
    }

    @AtomicSerial
    public static final class NamedLease implements Lease {
        public static SerialForm[] serialForm() {
            return new SerialForm[] { new SerialForm("name", String.class) };
        }

        public static void serialize(PutArg arg, NamedLease l) throws IOException {
            arg.put("name", l.name);
            arg.writeArgs();
        }

        final String name;

        NamedLease(String name) {
            this.name = name;
        }

        public NamedLease(GetArg arg) throws IOException, ClassNotFoundException {
            this(arg.get("name", null, String.class));
        }

        @Override public long getExpiration() { throw new UnsupportedOperationException(); }
        @Override public void cancel() { throw new UnsupportedOperationException(); }
        @Override public void renew(long duration) { throw new UnsupportedOperationException(); }
        @Override public void setSerialFormat(int format) { throw new UnsupportedOperationException(); }
        @Override public int getSerialFormat() { throw new UnsupportedOperationException(); }
        @Override public net.jini.core.lease.LeaseMap<? extends Lease, Long> createLeaseMap(long duration) {
            throw new UnsupportedOperationException();
        }
        @Override public boolean canBatch(Lease lease) { throw new UnsupportedOperationException(); }
    }

    // ── AbstractSmartProxy.server ───────────────────────────────────────────

    @Test
    public void smartProxyKeepsItsServerStub() throws Exception {
        Object server = Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {
                Administrable.class, CodebaseAccessor.class, ServiceProxyAccessor.class,
                ServiceAttributesAccessor.class, ServiceIDAccessor.class, JoinAdmin.class, DestroyAdmin.class },
                new StubHandler("backend"));
        Uuid id = UuidFactory.generate();

        Smart decoded = (Smart) overDer(new Smart(server, id));

        assertEquals(id, decoded.getReferentUuid());
        Object stub = decoded.getProxy();
        assertTrue(stub instanceof DestroyAdmin);
        assertEquals("backend", ((StubHandler) Proxy.getInvocationHandler(stub)).name);
    }

    // ── the two lease-renewal events, whose source is read back from the Any field ──

    @Test
    public void expirationWarningEventRoundTrips() throws Exception {
        ExpirationWarningEvent decoded = (ExpirationWarningEvent) overDer(
                new ExpirationWarningEvent(new RenewalSet("set"), 5L, der("handback")));

        assertEquals("set", ((RenewalSet) decoded.getSource()).name);
        assertEquals(LeaseRenewalSet.EXPIRATION_WARNING_EVENT_ID, decoded.getID());
        assertEquals(5L, decoded.getSequenceNumber());
        assertEquals("handback", decoded.getRegistrationInstance().get(false));
    }

    @Test
    public void renewalFailureEventRoundTrips() throws Exception {
        BasicRenewalFailureEvent decoded = (BasicRenewalFailureEvent) overDer(
                new BasicRenewalFailureEvent(new RenewalSet("set"), 6L, der("handback"),
                        der(new NamedLease("lost")), null));

        assertEquals("set", ((RenewalSet) decoded.getSource()).name);
        assertEquals(LeaseRenewalSet.RENEWAL_FAILURE_EVENT_ID, decoded.getID());
        assertEquals(6L, decoded.getSequenceNumber());
        assertEquals("handback", decoded.getRegistrationInstance().get(false));
        assertEquals("lost", ((NamedLease) decoded.getLease()).name);
        assertNull(decoded.getThrowable());
    }
}
