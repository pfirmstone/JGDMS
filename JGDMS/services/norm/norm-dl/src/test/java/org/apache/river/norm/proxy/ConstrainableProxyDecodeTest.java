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
