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
package org.apache.river.fiddler.proxy;

import java.io.IOException;
import java.io.InvalidObjectException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.Objects;
import net.jini.constraint.BasicMethodConstraints;
import net.jini.core.constraint.Integrity;
import net.jini.core.constraint.InvocationConstraints;
import net.jini.core.constraint.MarshallingFormat;
import net.jini.core.constraint.MethodConstraints;
import net.jini.core.constraint.RemoteMethodControl;
import net.jini.core.event.EventRegistration;
import net.jini.core.lease.Lease;
import net.jini.id.Uuid;
import net.jini.id.UuidFactory;
import net.jini.io.MarshalledInstance;
import org.apache.river.api.io.AtomicMarshalledInstance;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.PutArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;
import org.apache.river.landlord.ConstrainableLandlordLease;
import org.apache.river.landlord.Landlord;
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
 * The four constrainable fiddler proxies through the DER and the JOSS codec. Each check reads
 * fields its superclass declares, so each needs both the accepted and the refused case.
 */
public class ConstrainableProxyDecodeTest {

    private static final Uuid ID = UuidFactory.create(1L, 2L);
    private static final Uuid REGISTRATION = UuidFactory.create(3L, 4L);
    private static final Uuid LEASE = UuidFactory.create(5L, 6L);
    private static final String NOT_CONSTRAINABLE = "does not implement RemoteMethodControl";
    private static final String NO_SERVER = "Proxy is null";
    private static final String INCONSISTENT = "Inconsistent constraints on proxy";

    private static Fiddler server() {
        return stub(Fiddler.class, null);
    }

    private static FiddlerProxy service() {
        return FiddlerProxy.createServiceProxy(server(), ID);
    }

    private static FiddlerAdminProxy admin() {
        return FiddlerAdminProxy.createAdminProxy(server(), ID);
    }

    private static FiddlerLease lease() {
        return FiddlerLease.createLease(server(), ID, REGISTRATION, LEASE, Long.MAX_VALUE);
    }

    private static EventRegistration event(Object source, FiddlerLease lease) {
        return new EventRegistration(1L, source, lease, 0L);
    }

    private static FiddlerRegistration registration() {
        return FiddlerRegistration.createRegistration(server(), REGISTRATION, event(service(), lease()));
    }

    @Test
    public void serviceProxyRoundTrips() throws Exception {
        for (boolean der : DER_THEN_JOSS) {
            FiddlerProxy got = roundTrip(der, service(), FiddlerProxy.ConstrainableFiddlerProxy.class);
            assertEquals(server(), got.server);
            assertEquals(ID, got.proxyID);
        }
    }

    @Test
    public void adminProxyRoundTrips() throws Exception {
        for (boolean der : DER_THEN_JOSS) {
            FiddlerAdminProxy got = roundTrip(der, admin(),
                    FiddlerAdminProxy.ConstrainableFiddlerAdminProxy.class);
            assertEquals(server(), got.server);
            assertEquals(ID, got.proxyID);
        }
    }

    @Test
    public void leaseRoundTrips() throws Exception {
        for (boolean der : DER_THEN_JOSS) {
            FiddlerLease got = roundTrip(der, lease(), FiddlerLease.ConstrainableFiddlerLease.class);
            assertEquals(server(), field(got, FiddlerLease.class, "server"));
            assertEquals(LEASE, field(got, FiddlerLease.class, "leaseID"));
        }
    }

    @Test
    public void registrationRoundTrips() throws Exception {
        for (boolean der : DER_THEN_JOSS) {
            FiddlerRegistration got = roundTrip(der, registration(),
                    FiddlerRegistration.ConstrainableFiddlerRegistration.class);
            EventRegistration events = (EventRegistration) field(got, FiddlerRegistration.class, "eventReg");
            assertSame(FiddlerProxy.ConstrainableFiddlerProxy.class, events.getSource().getClass());
            assertSame(FiddlerLease.ConstrainableFiddlerLease.class, events.getLease().getClass());
        }
    }

    @Test
    public void constrainedProxiesRoundTrip() throws Exception {
        constrainedRoundTrips(service(), FiddlerProxy.class, "server");
        constrainedRoundTrips(admin(), FiddlerAdminProxy.class, "server");
        constrainedRoundTrips(lease(), FiddlerLease.class, "server");
        constrainedRoundTrips(registration(), FiddlerRegistration.class, "server");
    }

    @Test
    public void serverThatCannotBeConstrainedIsRefused() throws Exception {
        Fiddler plain = plain(Fiddler.class);
        refused(with(service(), FiddlerProxy.class, "server", plain), NOT_CONSTRAINABLE);
        refused(with(admin(), FiddlerAdminProxy.class, "server", plain), NOT_CONSTRAINABLE);
        refused(with(lease(), FiddlerLease.class, "server", plain), NOT_CONSTRAINABLE);
        refused(with(registration(), FiddlerRegistration.class, "server", plain), NOT_CONSTRAINABLE);
    }

    @Test
    public void absentServerIsRefused() throws Exception {
        refused(with(service(), FiddlerProxy.class, "server", null), NO_SERVER);
        refused(with(admin(), FiddlerAdminProxy.class, "server", null), NO_SERVER);
        refused(with(lease(), FiddlerLease.class, "server", null), NO_SERVER);
        refused(with(registration(), FiddlerRegistration.class, "server", null), NO_SERVER);
    }

    @Test
    public void constraintsTheServerStubDoesNotCarryAreRefused() throws Exception {
        refused(with(service(), FiddlerProxy.ConstrainableFiddlerProxy.class,
                "methodConstraints", INTEGRITY), INCONSISTENT);
        refused(with(admin(), FiddlerAdminProxy.ConstrainableFiddlerAdminProxy.class,
                "methodConstraints", INTEGRITY), INCONSISTENT);
        refused(with(lease(), FiddlerLease.ConstrainableFiddlerLease.class,
                "methodConstraints", INTEGRITY), INCONSISTENT);
        refused(with(registration(), FiddlerRegistration.ConstrainableFiddlerRegistration.class,
                "methodConstraints", INTEGRITY), INCONSISTENT);
    }

    @Test
    public void registrationWithoutItsEventRegistrationIsRefused() throws Exception {
        refused(with(registration(), FiddlerRegistration.class, "eventReg", null),
                "eventReg field is null");
        refused(with(registration(), FiddlerRegistration.class, "eventReg", event("elsewhere", lease())),
                "eventReg source is not an instance");
    }

    /**
     * The subclass's source and lease checks are followed, in super(arg), by the same checks against
     * the abstract bases FiddlerProxy and FiddlerLease, each of which has the constrainable class as
     * its only subclass: removing a subclass check changes which message refuses, not what is
     * refused. This holds the lease case; the source case is above.
     */
    @Test
    public void registrationWithALeaseThatIsNotAFiddlerLeaseIsRefused() throws Exception {
        Lease other = new ConstrainableLandlordLease(ID, stub(Landlord.class, null), LEASE, Long.MAX_VALUE, null);
        refused(with(registration(), FiddlerRegistration.class, "eventReg",
                        new EventRegistration(1L, service(), other, 0L)),
                "eventReg lease is not an");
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
            { "service.server", NOT_CONSTRAINABLE },
            { "admin.server", NOT_CONSTRAINABLE },
            { "lease.server", NOT_CONSTRAINABLE },
            { "registration.server", NOT_CONSTRAINABLE },
            { "registration.eventReg", "eventReg source is not an instance" },
        });
    }

    /** A row of the decoy table, built in the second copy of this package. */
    public static DecoyDelegate.Case decoy(String row) throws Exception {
        if (row.equals("service.server")) {
            return decoyed(with(service(), FiddlerProxy.class, "server", plain(Fiddler.class)));
        }
        if (row.equals("admin.server")) {
            return decoyed(with(admin(), FiddlerAdminProxy.class, "server", plain(Fiddler.class)));
        }
        if (row.equals("lease.server")) {
            return decoyed(with(lease(), FiddlerLease.class, "server", plain(Fiddler.class)));
        }
        FiddlerRegistration registration = row.equals("registration.server")
                ? with(registration(), FiddlerRegistration.class, "server", plain(Fiddler.class))
                : with(registration(), FiddlerRegistration.class, "eventReg", event("elsewhere", lease()));
        return decoyed(registration).decoy("eventReg", EventRegistration.class, event(service(), lease()));
    }

    private static DecoyDelegate.Case decoyed(Object proxy) {
        return new DecoyDelegate.Case(proxy).decoy("server", Fiddler.class, server());
    }

    /** Every mapped method, with a truthful serialized field and with one claiming more. */
    @Test
    public void whatAProxyReportsIsWhatItsStubCarries() throws Exception {
        ReportedConstraints.assertTheStubsAreReported(service(), "server", "methodConstraints", "methodMapArray");
        ReportedConstraints.assertTheStubsAreReported(admin(), "server", "methodConstraints", "methodMapArray");
        ReportedConstraints.assertTheStubsAreReported(lease(), "server", "methodConstraints", "methodMapArray");
        ReportedConstraints.assertTheStubsAreReported(registration(), "server", "methodConstraints", "methodMapArray");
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
