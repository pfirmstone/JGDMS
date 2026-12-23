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
package org.apache.river.outrigger.proxy;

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
import net.jini.core.transaction.server.TransactionParticipant;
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
 * The three constrainable outrigger proxies through the DER and the JOSS codec. Each check reads
 * a field its superclass declares, so each needs both the accepted and the refused case.
 */
public class ConstrainableProxyDecodeTest {

    private static final Uuid ID = UuidFactory.create(1L, 2L);
    private static final String NOT_CONSTRAINABLE = "does not implement RemoteMethodControl";
    private static final String NO_SERVER = "Proxy is null";
    private static final String INCONSISTENT = "Inconsistent constraints on proxy";

    private static ConstrainableSpaceProxy2 space() {
        return new ConstrainableSpaceProxy2(stub(OutriggerServer.class, null), ID, 100L,
                MarshallingFormat.ATOMIC_DER, null);
    }

    private static ConstrainableAdminProxy admin() {
        return new ConstrainableAdminProxy(stub(OutriggerAdmin.class, null), ID,
                MarshallingFormat.ATOMIC_DER, null);
    }

    private static ConstrainableParticipantProxy participant() {
        return new ConstrainableParticipantProxy(stub(TransactionParticipant.class, null), ID, null);
    }

    @Test
    public void spaceProxyRoundTrips() throws Exception {
        for (boolean der : DER_THEN_JOSS) {
            ConstrainableSpaceProxy2 got = roundTrip(der, space(), ConstrainableSpaceProxy2.class);
            assertEquals(stub(OutriggerServer.class, null), got.space);
            assertEquals(ID, got.spaceUuid);
        }
        constrainedRoundTrips(space(), SpaceProxy2.class, "space");
    }

    @Test
    public void adminProxyRoundTrips() throws Exception {
        for (boolean der : DER_THEN_JOSS) {
            ConstrainableAdminProxy got = roundTrip(der, admin(), ConstrainableAdminProxy.class);
            assertEquals(stub(OutriggerAdmin.class, null), got.admin);
            assertEquals(ID, got.spaceUuid);
        }
        constrainedRoundTrips(admin(), AdminProxy.class, "admin");
    }

    @Test
    public void participantProxyRoundTrips() throws Exception {
        for (boolean der : DER_THEN_JOSS) {
            ConstrainableParticipantProxy got = roundTrip(der, participant(),
                    ConstrainableParticipantProxy.class);
            assertEquals(stub(TransactionParticipant.class, null), got.space);
            assertEquals(ID, got.spaceUuid);
        }
        constrainedRoundTrips(participant(), ParticipantProxy.class, "space");
    }

    @Test
    public void serverThatCannotBeConstrainedIsRefused() throws Exception {
        refused(with(space(), SpaceProxy2.class, "space", plain(OutriggerServer.class)), NOT_CONSTRAINABLE);
        refused(with(admin(), AdminProxy.class, "admin", plain(OutriggerAdmin.class)), NOT_CONSTRAINABLE);
        refused(with(participant(), ParticipantProxy.class, "space", plain(TransactionParticipant.class)),
                "space does not implement RemoteMethodControl");
    }

    @Test
    public void absentServerIsRefused() throws Exception {
        refused(with(space(), SpaceProxy2.class, "space", null), NO_SERVER);
        refused(with(admin(), AdminProxy.class, "admin", null), NO_SERVER);
        refused(with(participant(), ParticipantProxy.class, "space", null),
                "space does not implement RemoteMethodControl");
    }

    @Test
    public void constraintsTheServerStubDoesNotCarryAreRefused() throws Exception {
        refused(with(space(), ConstrainableSpaceProxy2.class, "methodConstraints", INTEGRITY), INCONSISTENT);
        refused(with(admin(), ConstrainableAdminProxy.class, "methodConstraints", INTEGRITY), INCONSISTENT);
    }

    /**
     * JavaSpace05.contents is mapped to the server's contents and nextBatch. A stub that constrains
     * the two differently leaves nothing to report for the client method: the proxy is refused, and
     * not with the IllegalArgumentException of BasicMethodConstraints.
     */
    @Test
    public void stubWithDifferentConstraintsOnPairedServerMethodsIsRefused() throws Exception {
        MethodConstraints uneven = new BasicMethodConstraints(new BasicMethodConstraints.MethodDesc[] {
            new BasicMethodConstraints.MethodDesc("nextBatch", new InvocationConstraints(Integrity.YES, null)),
            new BasicMethodConstraints.MethodDesc(InvocationConstraints.EMPTY) });
        refused(with(space(), SpaceProxy2.class, "space", stub(OutriggerServer.class, uneven)), INCONSISTENT);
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
            { "space.space", NOT_CONSTRAINABLE },
            { "admin.admin", NOT_CONSTRAINABLE },
            { "participant.space", "space does not implement RemoteMethodControl" },
        });
    }

    /** A row of the decoy table, built in the second copy of this package. */
    public static DecoyDelegate.Case decoy(String row) throws Exception {
        if (row.equals("space.space")) {
            return new DecoyDelegate.Case(with(space(), SpaceProxy2.class, "space", plain(OutriggerServer.class)))
                    .decoy("space", OutriggerServer.class, stub(OutriggerServer.class, null));
        }
        if (row.equals("admin.admin")) {
            return new DecoyDelegate.Case(with(admin(), AdminProxy.class, "admin", plain(OutriggerAdmin.class)))
                    .decoy("admin", OutriggerAdmin.class, stub(OutriggerAdmin.class, null));
        }
        return new DecoyDelegate.Case(
                with(participant(), ParticipantProxy.class, "space", plain(TransactionParticipant.class)))
                .decoy("space", TransactionParticipant.class, stub(TransactionParticipant.class, null));
    }

    /** Every mapped method, with a truthful serialized field and with one claiming more. */
    @Test
    public void whatAProxyReportsIsWhatItsStubCarries() throws Exception {
        ReportedConstraints.assertTheStubsAreReported(space(), "space", "methodConstraints", "methodMapArray");
        ReportedConstraints.assertTheStubsAreReported(admin(), "admin", "methodConstraints", "methodMapArray");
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
