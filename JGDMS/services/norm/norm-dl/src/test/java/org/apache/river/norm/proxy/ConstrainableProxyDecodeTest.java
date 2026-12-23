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
package org.apache.river.norm.proxy;

import java.io.IOException;
import java.io.InvalidObjectException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.rmi.MarshalledObject;
import java.util.Collections;
import java.util.Objects;
import net.jini.constraint.BasicMethodConstraints;
import net.jini.core.constraint.ClientAuthentication;
import net.jini.core.constraint.Delegation;
import net.jini.core.constraint.Integrity;
import net.jini.core.constraint.InvocationConstraint;
import net.jini.core.constraint.InvocationConstraints;
import net.jini.core.constraint.MarshallingFormat;
import net.jini.core.constraint.MethodConstraints;
import net.jini.core.constraint.RemoteMethodControl;
import net.jini.core.event.RemoteEventListener;
import net.jini.core.lease.Lease;
import net.jini.id.Uuid;
import net.jini.id.UuidFactory;
import net.jini.io.MarshalledInstance;
import net.jini.lease.LeaseRenewalSet;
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
 * The constrainable norm proxies through the DER and the JOSS codec. Each check reads fields its
 * superclass declares, so each needs both the accepted and the refused case.
 */
public class ConstrainableProxyDecodeTest {

    private static final Uuid ID = UuidFactory.create(1L, 2L);
    private static final Uuid OTHER = UuidFactory.create(3L, 4L);
    private static final String NOT_CONSTRAINABLE = "does not implement RemoteMethodControl";

    private static NormServer server() {
        return stub(NormServer.class, null);
    }

    private static Lease lease() {
        return new ConstrainableLandlordLease(ID, stub(Landlord.class, null), OTHER, Long.MAX_VALUE, null);
    }

    private static NormProxy service() {
        return NormProxy.create(server(), ID);
    }

    private static SetProxy set() {
        return SetProxy.create(server(), ID, lease());
    }

    private static AdminProxy admin() {
        return AdminProxy.create(server(), ID);
    }

    @Test
    public void adminProxyRoundTrips() throws Exception {
        for (boolean der : DER_THEN_JOSS) {
            AdminProxy got = roundTrip(der, admin(), AdminProxy.ConstrainableAdminProxy.class);
            assertEquals(server(), got.server);
        }
        constrainedRoundTrips(admin(), AbstractProxy.class, "server");
    }

    @Test
    public void serviceProxyRoundTrips() throws Exception {
        for (boolean der : DER_THEN_JOSS) {
            NormProxy got = roundTrip(der, service(), NormProxy.ConstrainableNormProxy.class);
            assertEquals(server(), got.server);
            assertEquals(ID, got.uuid);
        }
        constrainedRoundTrips(service(), AbstractProxy.class, "server");
    }

    @Test
    public void setProxyRoundTrips() throws Exception {
        for (boolean der : DER_THEN_JOSS) {
            SetProxy got = roundTrip(der, set(), SetProxy.ConstrainableSetProxy.class);
            assertEquals(server(), got.server);
            assertEquals(server(), got.server2());
            assertSame(ConstrainableLandlordLease.class, got.ourLease.getClass());
        }
        constrainedRoundTrips(set(), AbstractProxy.class, "server");
    }

    @Test
    public void serverThatCannotBeConstrainedIsRefused() throws Exception {
        NormServer plain = plain(NormServer.class);
        refused(with(service(), AbstractProxy.class, "server", plain),
                "server must implement RemoteMethodControl");
        refused(with(set(), AbstractProxy.class, "server", plain), NOT_CONSTRAINABLE);
        refused(with(admin(), AbstractProxy.class, "server", plain),
                "server must implement RemoteMethodControl");
    }

    @Test
    public void absentServerOrLeaseIsRefused() throws Exception {
        refused(with(service(), AbstractProxy.class, "server", null),
                "server must implement RemoteMethodControl");
        refused(with(set(), AbstractProxy.class, "server", null), NOT_CONSTRAINABLE);
        refused(with(admin(), AbstractProxy.class, "server", null), "must be non-null");
        refused(with(set(), SetProxy.class, "ourLease", null),
                "ourLease is not a ConstrainableLandlordLease");
    }

    @Test
    public void constraintsTheServerStubDoesNotCarryAreRefused() throws Exception {
        refused(with(set(), SetProxy.ConstrainableSetProxy.class, "methodConstraints", INTEGRITY),
                "Inconsistent constraints on proxy");
    }

    /** Client constraints a peer could put in the serialized field: they hand the caller's identity on. */
    private static final MethodConstraints DELEGATING = new BasicMethodConstraints(
            new InvocationConstraints(
                    new InvocationConstraint[] { ClientAuthentication.YES, Delegation.YES }, null));

    /**
     * {@code renewFor(Lease, long)} and the two clear methods go out through the second server
     * stub. When the first stub already carries constraints the serialized field is checked against
     * nothing, so it must not decide what the second stub carries: each of those calls has to be
     * made under the constraints the proxy reports for it, which are the first stub's.
     */
    @Test
    public void secondServerStubCarriesWhatTheProxyReports() throws Exception {
        Method renew = LeaseRenewalSet.class.getMethod("renewFor", Lease.class, long.class);
        Method serverRenew = NormServer.class.getMethod("renewFor",
                Uuid.class, Lease.class, long.class, long.class);
        Method clear = LeaseRenewalSet.class.getMethod("clearRenewalFailureListener");
        Method serverClear = NormServer.class.getMethod("setRenewalFailureListener",
                Uuid.class, RemoteEventListener.class, MarshalledObject.class);
        for (boolean der : DER_THEN_JOSS) {
            SetProxy sent = with((SetProxy) ((RemoteMethodControl) set()).setConstraints(INTEGRITY),
                    SetProxy.ConstrainableSetProxy.class, "methodConstraints", DELEGATING);
            SetProxy got = roundTrip(der, sent, SetProxy.ConstrainableSetProxy.class);
            MethodConstraints reported = ((RemoteMethodControl) got).getConstraints();
            MethodConstraints second = ((RemoteMethodControl) got.server2()).getConstraints();
            assertNotNull(codec(der), second);
            assertEquals(codec(der), reported.getConstraints(renew), second.getConstraints(serverRenew));
            assertEquals(codec(der), reported.getConstraints(clear), second.getConstraints(serverClear));
            assertEquals(codec(der), INTEGRITY.getConstraints(renew), second.getConstraints(serverRenew));
            assertEquals(codec(der), INTEGRITY.getConstraints(clear), second.getConstraints(serverClear));
        }
    }

    /**
     * A lease of the wrong class that is not null. With only the null case tested, the class check
     * could be weakened to a null test and nothing failed (mutant run, 2026-12-23).
     */
    @Test
    public void leaseThatCannotBeConstrainedIsRefused() throws Exception {
        refused(with(set(), SetProxy.class, "ourLease",
                        new LandlordLease(ID, stub(Landlord.class, null), OTHER, Long.MAX_VALUE)),
                "ourLease is not a ConstrainableLandlordLease");
    }

    /**
     * A client's constraints have to survive being passed on twice: the second decode builds its
     * second stub from what the first one reported. Before 2026-12-23 the first decode stopped
     * reporting them for the three methods of the second stub, and after the second those calls
     * went out without them.
     */
    @Test
    public void constraintsAreStillReportedAndSentAfterTwoTrips() throws Exception {
        for (boolean der : DER_THEN_JOSS) {
            SetProxy sent = constrained(set(), INTEGRITY);
            SetProxy once = roundTrip(der, sent, SetProxy.ConstrainableSetProxy.class);
            SetProxy twice = roundTrip(der, once, SetProxy.ConstrainableSetProxy.class);
            for (SetProxy got : new SetProxy[] { once, twice }) {
                assertSentAsReported(codec(der), got, INTEGRITY);
                assertEquals(codec(der), stubConstraints(sent.server2()), stubConstraints(got.server2()));
            }
        }
    }

    /**
     * renewFor(Lease, long) and renewFor(Lease, long, long) are one server method. Constraints a
     * client sets on the shorter one alone go with it and not with the longer one. A decoded proxy
     * holds one value for the server method, the longer one's: the difference is lost on the way
     * (accepted 2026-12-23, so that a peer cannot choose what the second stub carries), and what is
     * reported is still what is sent.
     */
    @Test
    public void constraintsSetOnTheShorterRenewForGoWithItAlone() throws Exception {
        MethodConstraints shorter = new BasicMethodConstraints(new BasicMethodConstraints.MethodDesc[] {
            new BasicMethodConstraints.MethodDesc("renewFor", new Class[] { Lease.class, long.class },
                    new InvocationConstraints(Integrity.YES, null)) });
        SetProxy sent = constrained(set(), shorter);
        assertSentAsReported("as set", sent, shorter);
        sent.renewFor(lease(), 1L, 1L);
        assertEquals(InvocationConstraints.EMPTY, StubHandler.sent);
        for (boolean der : DER_THEN_JOSS) {
            SetProxy got = roundTrip(der, sent, SetProxy.ConstrainableSetProxy.class);
            assertSentAsReported(codec(der), got, new BasicMethodConstraints(InvocationConstraints.EMPTY));
        }
    }

    private static SetProxy constrained(SetProxy proxy, MethodConstraints constraints) {
        return (SetProxy) ((RemoteMethodControl) proxy).setConstraints(constraints);
    }

    private static MethodConstraints stubConstraints(NormServer server) {
        return ((RemoteMethodControl) server).getConstraints();
    }

    /** Makes each call that goes through the second stub and sees what it went out under. */
    private static void assertSentAsReported(String label, SetProxy proxy, MethodConstraints expected)
            throws Exception {
        MethodConstraints reported = ((RemoteMethodControl) proxy).getConstraints();
        Method renew = LeaseRenewalSet.class.getMethod("renewFor", Lease.class, long.class);
        proxy.renewFor(lease(), 1L);
        assertEquals(label, expected.getConstraints(renew), reported.getConstraints(renew));
        assertEquals(label, reported.getConstraints(renew), StubHandler.sent);
        Method clearExpiration = LeaseRenewalSet.class.getMethod("clearExpirationWarningListener");
        proxy.clearExpirationWarningListener();
        assertEquals(label, expected.getConstraints(clearExpiration), reported.getConstraints(clearExpiration));
        assertEquals(label, reported.getConstraints(clearExpiration), StubHandler.sent);
        Method clearFailure = LeaseRenewalSet.class.getMethod("clearRenewalFailureListener");
        proxy.clearRenewalFailureListener();
        assertEquals(label, expected.getConstraints(clearFailure), reported.getConstraints(clearFailure));
        assertEquals(label, reported.getConstraints(clearFailure), StubHandler.sent);
    }

    /**
     * A stub of the wrong interface where the server belongs is refused as invalid, not with the
     * ClassCastException of an untyped read, which a caller catching IOException would not see.
     */
    @Test
    public void stubOfAnotherInterfaceIsRefused() throws Exception {
        refusedWithStubOfAnotherInterface(admin());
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
            { "service.server", "server must implement RemoteMethodControl" },
            { "set.server", NOT_CONSTRAINABLE },
            { "set.ourLease", "ourLease is not a ConstrainableLandlordLease" },
        });
    }

    /** A row of the decoy table, built in the second copy of this package. */
    public static DecoyDelegate.Case decoy(String row) throws Exception {
        if (row.equals("service.server")) {
            return new DecoyDelegate.Case(with(service(), AbstractProxy.class, "server", plain(NormServer.class)))
                    .decoy("server", NormServer.class, server());
        }
        SetProxy set = set();
        if (row.equals("set.server")) {
            with(set, AbstractProxy.class, "server", plain(NormServer.class));
        } else {
            with(set, SetProxy.class, "ourLease",
                    new LandlordLease(ID, stub(Landlord.class, null), OTHER, Long.MAX_VALUE));
        }
        return new DecoyDelegate.Case(set)
                .decoy("server", NormServer.class, server())
                .decoy("ourLease", Lease.class, lease());
    }

    /** Every mapped method, with a truthful serialized field and with one claiming more. */
    @Test
    public void whatAProxyReportsIsWhatItsStubCarries() throws Exception {
        ReportedConstraints.assertTheStubsAreReported(set(), "server", "methodConstraints", "methodMap1And2");
        ReportedConstraints.assertTheStubsAreReported(set(), "server2", "methodConstraints", "methodMap2");
    }

    // ---- harness: the two real codecs, stand-in server stubs, hostile field values ----

    /** Handler of a stand-in server stub. An exported JERI stub is likewise a dynamic proxy. */
    @AtomicSerial
    public static final class StubHandler implements InvocationHandler {
        /** What the last call to a server method went out under. */
        static InvocationConstraints sent;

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
            if (name.equals("renewFor") || name.equals("setExpirationWarningListener")
                    || name.equals("setRenewalFailureListener")) {
                sent = constraints == null ? InvocationConstraints.EMPTY : constraints.getConstraints(method);
                return null;
            }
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
        String declared = NormServer.class.getName();
        String other = NotAServer.class.getName();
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

/** Stands where a server interface belongs; its name is as long as {@code NormServer}. */
interface NotAServer {
}
