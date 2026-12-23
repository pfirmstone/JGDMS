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
package org.apache.river.mercury.proxy;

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
import org.apache.river.landlord.LandlordLease;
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
 * The four constrainable mercury proxies through the DER and the JOSS codec. Each check reads
 * fields its superclass declares, so each needs both the accepted and the refused case.
 */
public class ConstrainableProxyDecodeTest {

    private static final Uuid ID = UuidFactory.create(1L, 2L);
    private static final Uuid OTHER = UuidFactory.create(3L, 4L);
    private static final String NOT_CONSTRAINABLE = "does not implement RemoteMethodControl";
    private static final String NOT_A_MAILBOX = "does not implement constrainable functionality";
    private static final String NO_SERVER = "Proxy is null";
    private static final String INCONSISTENT = "Inconsistent constraints on proxy";

    private static MailboxBackEnd server() {
        return stub(MailboxBackEnd.class, null);
    }

    private static Lease lease() {
        return new ConstrainableLandlordLease(ID, stub(Landlord.class, null), OTHER, Long.MAX_VALUE, null);
    }

    private static ListenerProxy listener() {
        return ListenerProxy.create(ID, server());
    }

    private static MailboxProxy service() {
        return MailboxProxy.create(server(), ID);
    }

    private static MailboxAdminProxy admin() {
        return MailboxAdminProxy.create(server(), ID);
    }

    private static Registration registration() {
        return Registration.create(ID, server(), lease());
    }

    @Test
    public void listenerProxyRoundTrips() throws Exception {
        for (boolean der : DER_THEN_JOSS) {
            ListenerProxy got = roundTrip(der, listener(), ListenerProxy.ConstrainableListenerProxy.class);
            assertEquals(server(), got.server);
            assertEquals(ID, got.registrationID);
        }
        constrainedRoundTrips(listener(), ListenerProxy.class, "server");
    }

    @Test
    public void mailboxProxyRoundTrips() throws Exception {
        for (boolean der : DER_THEN_JOSS) {
            MailboxProxy got = roundTrip(der, service(), MailboxProxy.ConstrainableMailboxProxy.class);
            assertEquals(server(), got.mailbox);
            assertEquals(ID, got.proxyID);
        }
        constrainedRoundTrips(service(), MailboxProxy.class, "mailbox");
    }

    @Test
    public void adminProxyRoundTrips() throws Exception {
        for (boolean der : DER_THEN_JOSS) {
            MailboxAdminProxy got = roundTrip(der, admin(),
                    MailboxAdminProxy.ConstrainableMailboxAdminProxy.class);
            assertEquals(server(), got.server);
            assertEquals(ID, got.proxyID);
        }
        constrainedRoundTrips(admin(), MailboxAdminProxy.class, "server");
    }

    @Test
    public void registrationRoundTrips() throws Exception {
        for (boolean der : DER_THEN_JOSS) {
            Registration got = roundTrip(der, registration(), Registration.ConstrainableRegistration.class);
            assertEquals(server(), got.mailbox);
            assertEquals(ID, got.registrationID);
            assertSame(ListenerProxy.ConstrainableListenerProxy.class, got.listener.getClass());
            assertSame(ConstrainableLandlordLease.class, got.lease.getClass());
        }
        constrainedRoundTrips(registration(), Registration.class, "mailbox");
    }

    @Test
    public void serverThatCannotBeConstrainedIsRefused() throws Exception {
        MailboxBackEnd plain = plain(MailboxBackEnd.class);
        refused(with(listener(), ListenerProxy.class, "server", plain), NOT_CONSTRAINABLE);
        refused(with(service(), MailboxProxy.class, "mailbox", plain), NOT_A_MAILBOX);
        refused(with(admin(), MailboxAdminProxy.class, "server", plain), NOT_CONSTRAINABLE);
        refused(with(registration(), Registration.class, "mailbox", plain), NOT_CONSTRAINABLE);
    }

    @Test
    public void absentServerIsRefused() throws Exception {
        refused(with(listener(), ListenerProxy.class, "server", null), NO_SERVER);
        refused(with(service(), MailboxProxy.class, "mailbox", null), NOT_A_MAILBOX);
        refused(with(admin(), MailboxAdminProxy.class, "server", null), NOT_CONSTRAINABLE);
        refused(with(registration(), Registration.class, "mailbox", null), NO_SERVER);
    }

    @Test
    public void constraintsTheServerStubDoesNotCarryAreRefused() throws Exception {
        refused(with(listener(), ListenerProxy.ConstrainableListenerProxy.class,
                "methodConstraints", INTEGRITY), INCONSISTENT);
        refused(with(registration(), Registration.ConstrainableRegistration.class,
                "methodConstraints", INTEGRITY), INCONSISTENT);
    }

    @Test
    public void registrationWithAWrongOrAbsentPartIsRefused() throws Exception {
        refused(with(registration(), Registration.class, "lease", null),
                "lease is not an instance of ConstrainableLandlordLease");
        refused(with(registration(), Registration.class, "lease",
                        new LandlordLease(ID, stub(Landlord.class, null), OTHER, Long.MAX_VALUE)),
                "lease is not an instance of ConstrainableLandlordLease");
        refused(with(registration(), Registration.class, "listener", null),
                "listener is not an instance of");
        refused(with(registration(), Registration.class, "listener",
                        ListenerProxy.create(OTHER, server())),
                "listener ID is not equal to proxy ID");
        refused(with(registration(), Registration.class, "registrationID", null),
                "registrationID field is null");
    }

    /**
     * getRemoteEvents() is mapped to the server's getRemoteEvents and getNextBatch. A stub that
     * constrains the two differently leaves nothing to report for the client method: the proxy is
     * refused, and not with the IllegalArgumentException of BasicMethodConstraints.
     */
    @Test
    public void stubWithDifferentConstraintsOnPairedServerMethodsIsRefused() throws Exception {
        MethodConstraints uneven = new BasicMethodConstraints(new BasicMethodConstraints.MethodDesc[] {
            new BasicMethodConstraints.MethodDesc("getNextBatch", new InvocationConstraints(Integrity.YES, null)),
            new BasicMethodConstraints.MethodDesc(InvocationConstraints.EMPTY) });
        refused(with(registration(), Registration.class, "mailbox", stub(MailboxBackEnd.class, uneven)),
                INCONSISTENT);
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
            { "listener.server", NOT_CONSTRAINABLE },
            { "mailbox.mailbox", NOT_A_MAILBOX },
            { "admin.server", NOT_CONSTRAINABLE },
            { "registration.mailbox", NOT_CONSTRAINABLE },
            { "registration.lease", "lease is not an instance of ConstrainableLandlordLease" },
            { "registration.listener", "listener ID is not equal to proxy ID" },
            { "registration.registrationID", "registrationID field is null" },
        });
    }

    /** A row of the decoy table, built in the second copy of this package. */
    public static DecoyDelegate.Case decoy(String row) throws Exception {
        MailboxBackEnd plain = plain(MailboxBackEnd.class);
        if (row.equals("listener.server")) {
            return new DecoyDelegate.Case(with(listener(), ListenerProxy.class, "server", plain))
                    .decoy("server", MailboxBackEnd.class, server());
        }
        if (row.equals("mailbox.mailbox")) {
            return new DecoyDelegate.Case(with(service(), MailboxProxy.class, "mailbox", plain))
                    .decoy("mailbox", MailboxBackEnd.class, server());
        }
        if (row.equals("admin.server")) {
            return new DecoyDelegate.Case(with(admin(), MailboxAdminProxy.class, "server", plain))
                    .decoy("server", MailboxBackEnd.class, server());
        }
        Registration registration = registration();
        if (row.equals("registration.mailbox")) {
            with(registration, Registration.class, "mailbox", plain);
        } else if (row.equals("registration.lease")) {
            with(registration, Registration.class, "lease",
                    new LandlordLease(ID, stub(Landlord.class, null), OTHER, Long.MAX_VALUE));
        } else if (row.equals("registration.listener")) {
            with(registration, Registration.class, "listener", ListenerProxy.create(OTHER, server()));
        } else {
            with(registration, Registration.class, "registrationID", null);
        }
        return new DecoyDelegate.Case(registration)
                .decoy("mailbox", MailboxBackEnd.class, server())
                .decoy("lease", Lease.class, lease())
                .decoy("listener", ListenerProxy.class, listener())
                .decoy("registrationID", Uuid.class, ID);
    }

    /** Every mapped method, with a truthful serialized field and with one claiming more. */
    @Test
    public void whatAProxyReportsIsWhatItsStubCarries() throws Exception {
        ReportedConstraints.assertTheStubsAreReported(listener(), "server", "methodConstraints", "methodMap1");
        ReportedConstraints.assertTheStubsAreReported(registration(), "mailbox", "methodConstraints", "methodMap1");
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
