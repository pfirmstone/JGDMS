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
package org.apache.river.reggie.proxy;

import java.io.IOException;
import java.io.InvalidObjectException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Objects;
import net.jini.constraint.BasicMethodConstraints;
import net.jini.core.constraint.Integrity;
import net.jini.core.constraint.InvocationConstraints;
import net.jini.core.constraint.MarshallingFormat;
import net.jini.core.constraint.MethodConstraints;
import net.jini.core.constraint.RemoteMethodControl;
import net.jini.core.lease.Lease;
import net.jini.core.lookup.ServiceID;
import net.jini.id.Uuid;
import net.jini.id.UuidFactory;
import net.jini.io.MarshalledInstance;
import org.apache.river.api.io.AtomicMarshalledInstance;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.PutArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;
import org.apache.river.test.decoy.DecoyDelegate;
import org.apache.river.test.decoy.ReportedConstraints;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Reggie's constrainable proxies through the DER and the JOSS codec. The event lease and the
 * service registration read the {@code server} field a superclass declares; the admin and
 * registrar proxies check it after {@code super(arg)} has read it.
 */
public class ConstrainableProxyDecodeTest {

    private static final ServiceID REGISTRAR = new ServiceID(1L, 2L);
    private static final ServiceID SERVICE = new ServiceID(3L, 4L);
    private static final Uuid LEASE = UuidFactory.create(5L, 6L);
    private static final String NOT_CONSTRAINABLE = "does not implement RemoteMethodControl";
    private static final String NO_SERVER = "Proxy is null";
    private static final String INCONSISTENT = "Inconsistent constraints on proxy";

    private static Registrar server() {
        return stub(Registrar.class, null);
    }

    private static ConstrainableEventLease eventLease() {
        return new ConstrainableEventLease(server(), REGISTRAR, 7L, LEASE, Long.MAX_VALUE, null, true);
    }

    private static ConstrainableRegistration registration() {
        ServiceLease lease = ServiceLease.getInstance(server(), REGISTRAR, SERVICE, LEASE, Long.MAX_VALUE);
        return new ConstrainableRegistration(server(), lease, MarshallingFormat.ATOMIC_DER, null, true);
    }

    private static ConstrainableAdminProxy admin() {
        return new ConstrainableAdminProxy(server(), REGISTRAR, null);
    }

    private static ConstrainableRegistrarProxy registrar() {
        return new ConstrainableRegistrarProxy(server(), REGISTRAR, MarshallingFormat.ATOMIC_DER, null);
    }

    @Test
    public void adminProxyRoundTrips() throws Exception {
        for (boolean der : DER_THEN_JOSS) {
            ConstrainableAdminProxy got = roundTrip(der, admin(), ConstrainableAdminProxy.class);
            assertEquals(server(), got.server);
        }
        constrainedRoundTrips(admin(), AdminProxy.class, "server");
    }

    @Test
    public void registrarProxyRoundTrips() throws Exception {
        for (boolean der : DER_THEN_JOSS) {
            ConstrainableRegistrarProxy got = roundTrip(der, registrar(), ConstrainableRegistrarProxy.class);
            assertEquals(server(), got.server);
            assertEquals(MarshallingFormat.ATOMIC_DER, got.entryFormat);
        }
        constrainedRoundTrips(registrar(), RegistrarProxy.class, "server");
    }

    @Test
    public void eventLeaseRoundTrips() throws Exception {
        for (boolean der : DER_THEN_JOSS) {
            ConstrainableEventLease got = roundTrip(der, eventLease(), ConstrainableEventLease.class);
            assertEquals(server(), got.server);
            assertEquals(7L, got.eventID);
            assertEquals(LEASE, got.getReferentUuid());
        }
        constrainedRoundTrips(eventLease(), RegistrarLease.class, "server");
    }

    @Test
    public void registrationRoundTrips() throws Exception {
        for (boolean der : DER_THEN_JOSS) {
            ConstrainableRegistration got = roundTrip(der, registration(), ConstrainableRegistration.class);
            assertEquals(server(), got.server);
            assertEquals(MarshallingFormat.ATOMIC_DER, got.entryFormat);
            Lease lease = got.getLease();
            assertSame(ConstrainableServiceLease.class, lease.getClass());
        }
        constrainedRoundTrips(registration(), Registration.class, "server");
    }

    @Test
    public void serverThatCannotBeConstrainedIsRefused() throws Exception {
        Registrar plain = plain(Registrar.class);
        refused(with(eventLease(), RegistrarLease.class, "server", plain), NOT_CONSTRAINABLE);
        refused(with(registration(), Registration.class, "server", plain), NOT_CONSTRAINABLE);
        refused(with(admin(), AdminProxy.class, "server", plain), NOT_CONSTRAINABLE);
        refused(with(registrar(), RegistrarProxy.class, "server", plain), NOT_CONSTRAINABLE);
    }

    @Test
    public void absentServerIsRefused() throws Exception {
        refused(with(eventLease(), RegistrarLease.class, "server", null), NO_SERVER);
        refused(with(registration(), Registration.class, "server", null), NO_SERVER);
        refused(with(admin(), AdminProxy.class, "server", null), "null server");
        refused(with(registrar(), RegistrarProxy.class, "server", null), "null server");
    }

    @Test
    public void constraintsTheServerStubDoesNotCarryAreRefused() throws Exception {
        refused(with(eventLease(), ConstrainableEventLease.class, "constraints", INTEGRITY), INCONSISTENT);
        refused(with(registration(), ConstrainableRegistration.class, "constraints", INTEGRITY),
                INCONSISTENT);
        refused(with(admin(), ConstrainableAdminProxy.class, "constraints", INTEGRITY), INCONSISTENT);
        refused(with(registrar(), ConstrainableRegistrarProxy.class, "constraints", INTEGRITY),
                INCONSISTENT);
    }

    /**
     * A stub of the wrong interface where the server belongs is refused as invalid, not with the
     * ClassCastException of an untyped read, which a caller catching IOException would not see.
     */
    @Test
    public void adminStubOfAnotherInterfaceIsRefused() throws Exception {
        refusedWithStubOfAnotherInterface(admin());
    }

    @Test
    public void registrarStubOfAnotherInterfaceIsRefused() throws Exception {
        refusedWithStubOfAnotherInterface(registrar());
    }

    @Test
    public void serviceLeaseStubOfAnotherInterfaceIsRefused() throws Exception {
        refusedWithStubOfAnotherInterface(
                ServiceLease.getInstance(server(), REGISTRAR, SERVICE, LEASE, Long.MAX_VALUE));
    }

    /**
     * A peer's subclass record may carry a field with the name of one a superclass declares.
     * Each row makes one real field bad and gives every name the check reads a good decoy: the
     * proxy must be refused for the real field.
     */
    @Test
    public void aDecoyFieldInTheSubclassRecordIsNotWhatIsChecked() throws Exception {
        DecoyDelegate.assertRefused(ConstrainableProxyDecodeTest.class, DecoyMarshalDelegate.class,
                new String[][] {
            { "eventLease.server", NOT_CONSTRAINABLE },
            { "registration.server", NOT_CONSTRAINABLE },
        });
    }

    /** A row of the decoy table, built in the second copy of this package. */
    public static DecoyDelegate.Case decoy(String row) throws Exception {
        Object proxy = row.equals("eventLease.server")
                ? with(eventLease(), RegistrarLease.class, "server", plain(Registrar.class))
                : with(registration(), Registration.class, "server", plain(Registrar.class));
        return new DecoyDelegate.Case(proxy).decoy("server", Registrar.class, server());
    }

    /** Every mapped method, with a truthful serialized field and with one claiming more. */
    @Test
    public void whatAProxyReportsIsWhatItsStubCarries() throws Exception {
        ReportedConstraints.assertTheStubsAreReported(eventLease(), "server", "constraints", "methodMappings");
        ReportedConstraints.assertTheStubsAreReported(registration(), "server", "constraints", "methodMappings");
        ReportedConstraints.assertTheStubsAreReported(admin(), "server", "constraints", "methodMappings");
        ReportedConstraints.assertTheStubsAreReported(registrar(), "server", "constraints", "methodMappings");
        ReportedConstraints.assertTheStubsAreReported(
                ServiceLease.getInstance(server(), REGISTRAR, SERVICE, LEASE, Long.MAX_VALUE),
                "server", "constraints", "methodMappings");
    }

    // ---- harness: the two real codecs, stand-in server stubs, hostile field values ----

    /** Handler of a stand-in server stub. An exported JERI stub is likewise a dynamic proxy. */
    @AtomicSerial
    public static final class StubHandler implements InvocationHandler {
        public static SerialForm[] serialForm() {
            return new SerialForm[] { new SerialForm("constraints", MethodConstraints.class) };
        }

        public static void serialize(PutArg arg, StubHandler h) throws IOException {
            arg.put("constraints", h.constraints);
            arg.writeArgs();
        }

        private final MethodConstraints constraints;

        StubHandler(MethodConstraints constraints) {
            this.constraints = constraints;
        }

        public StubHandler(GetArg arg) throws IOException, ClassNotFoundException {
            this(arg.get("constraints", null, MethodConstraints.class));
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if (name.equals("getConstraints")) return constraints;
            if (name.equals("setConstraints")) {
                return newStub(proxy.getClass().getInterfaces(), (MethodConstraints) args[0]);
            }
            if (name.equals("equals")) {
                return args[0] != null && args[0].getClass() == proxy.getClass()
                        && Objects.equals(constraints,
                                ((StubHandler) Proxy.getInvocationHandler(args[0])).constraints);
            }
            if (name.equals("hashCode")) return proxy.getClass().hashCode();
            if (name.equals("toString")) return "stub";
            throw new UnsupportedOperationException(name);
        }
    }

    private static Object newStub(Class<?>[] interfaces, MethodConstraints constraints) {
        return Proxy.newProxyInstance(StubHandler.class.getClassLoader(), interfaces,
                new StubHandler(constraints));
    }

    /** A constrainable stub of a server interface. */
    static <T> T stub(Class<T> server, MethodConstraints constraints) {
        return server.cast(newStub(new Class<?>[] { server, RemoteMethodControl.class }, constraints));
    }

    /** A stub of a server interface that cannot be constrained. */
    static <T> T plain(Class<T> server) {
        return server.cast(newStub(new Class<?>[] { server }, null));
    }

    private static final boolean[] DER_THEN_JOSS = { true, false };

    static final MethodConstraints INTEGRITY = new BasicMethodConstraints(
            new InvocationConstraints(Integrity.YES, null));

    static MarshalledInstance encode(boolean der, Object value) throws IOException {
        return der
                ? new MarshalledInstance(value, Collections.emptyList(),
                        new InvocationConstraints(MarshallingFormat.ATOMIC_DER, null))
                : new AtomicMarshalledInstance(value);
    }

    static <T> T roundTrip(boolean der, T value, Class<?> expected) throws Exception {
        Object copy = encode(der, value).get(false);
        assertSame(codec(der), expected, copy.getClass());
        @SuppressWarnings("unchecked")
        T result = (T) copy;
        return result;
    }

    static String codec(boolean der) {
        return der ? "DER" : "JOSS";
    }

    /**
     * A proxy a client has constrained carries the constraints on its server stub. Both codecs
     * must accept it and hand back the same constraints.
     */
    static void constrainedRoundTrips(Object proxy, Class<?> declaring, String serverField)
            throws Exception {
        Object sent = ((RemoteMethodControl) proxy).setConstraints(INTEGRITY);
        RemoteMethodControl server = (RemoteMethodControl) field(sent, declaring, serverField);
        assertNotNull(server.getConstraints());
        for (boolean der : DER_THEN_JOSS) {
            Object got = roundTrip(der, sent, sent.getClass());
            assertEquals(codec(der), server.getConstraints(),
                    ((RemoteMethodControl) field(got, declaring, serverField)).getConstraints());
            assertNotNull(codec(der), ((RemoteMethodControl) got).getConstraints());
        }
    }

    static Object field(Object target, Class<?> declaring, String name) throws Exception {
        Field f = declaring.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    /** Gives a validly constructed object a field value no constructor would accept. */
    static <T> T with(T target, Class<?> declaring, String name, Object value) throws Exception {
        Field f = declaring.getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
        return target;
    }

    /**
     * Both codecs must refuse a stream whose server stub is a proxy of another interface than the
     * field declares. No writer of ours makes one, so the encoded bytes are edited: each codec
     * spells the stub's interface with dots in one place only, its proxy class list.
     */
    static void refusedWithStubOfAnotherInterface(Object proxy) throws Exception {
        String declared = Registrar.class.getName();
        String other = NotServer.class.getName();
        assertEquals(declared.length(), other.length());
        for (boolean der : DER_THEN_JOSS) {
            MarshalledInstance wire = encode(der, proxy);
            Field payload = MarshalledInstance.class.getDeclaredField("payloadBytes");
            payload.setAccessible(true);
            byte[] bytes = (byte[]) payload.get(wire);
            String spelled = new String(bytes, StandardCharsets.ISO_8859_1);
            int found = 0;
            for (int i = spelled.indexOf(declared); i >= 0; i = spelled.indexOf(declared, i + 1)) {
                if (Character.isLetterOrDigit(spelled.charAt(i + declared.length()))) continue;
                System.arraycopy(other.getBytes(StandardCharsets.ISO_8859_1), 0, bytes, i, other.length());
                found++;
            }
            assertEquals(codec(der), 1, found);
            try {
                Object built = wire.get(false);
                fail(new StringBuilder(codec(der)).append(" built ").append(built.getClass().getName())
                        .toString());
            } catch (InvalidObjectException expected) {
                StringBuilder seen = new StringBuilder(codec(der));
                boolean refusedByName = false;
                for (Throwable t = expected; t != null; t = t.getCause()) {
                    seen.append(" | ").append(t);
                    refusedByName |= String.valueOf(t.getMessage())
                            .contains("Input validation failed for field: server");
                }
                assertTrue(seen.toString(), refusedByName);
            }
        }
    }

    /**
     * Both codecs must carry {@code hostile} and both must refuse to build it: with an
     * {@link InvalidObjectException}, giving {@code reason}, and with no {@link NullPointerException}
     * or {@link ClassCastException} anywhere behind it.
     */
    static void refused(Object hostile, String reason) throws Exception {
        for (boolean der : DER_THEN_JOSS) {
            MarshalledInstance wire = encode(der, hostile);
            try {
                Object built = wire.get(false);
                fail(new StringBuilder(codec(der)).append(" built ").append(built.getClass().getName())
                        .toString());
            } catch (InvalidObjectException expected) {
                StringBuilder seen = new StringBuilder(codec(der));
                boolean found = false;
                for (Throwable t = expected; t != null; t = t.getCause()) {
                    seen.append(" | ").append(t);
                    assertFalse(seen.toString(),
                            t instanceof NullPointerException || t instanceof ClassCastException);
                    found |= t instanceof InvalidObjectException
                            && String.valueOf(t.getMessage()).contains(reason);
                }
                assertTrue(seen.toString(), found);
            }
        }
    }
}

/** Stands where a server interface belongs; its name is as long as {@code Registrar}. */
interface NotServer {
}
