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
// Same package as DerProxySerializer so the test can build a carrier and call readResolve(Class).
package au.net.zeus.jgdms.der.object;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import au.net.zeus.jgdms.der.getarg.ResolutionContext;
import au.net.zeus.jgdms.der.marshal.DerMarshalledInstance;
import au.net.zeus.jgdms.der.object.DerProxyMarshalledInstanceTest.FixedHandler;
import au.net.zeus.jgdms.der.object.DerProxyMarshalledInstanceTest.Greeter;
import au.net.zeus.jgdms.der.stream.DerMarshalInputStream;
import au.net.zeus.jgdms.der.stream.DerMarshalOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InvalidObjectException;
import java.io.ObjectInputStream;
import java.io.Serializable;
import au.net.zeus.jgdms.der.marshal.DerMarshalFactory;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import net.jini.io.MarshalFactory;
import org.apache.river.api.io.AtomicMarshalledInstance;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;
import net.jini.io.MarshalledInstance;
import net.jini.io.UnsupportedConstraintException;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.PutArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * CL-LATTICE-0038, no JOSS inside DER: a {@code MarshalledInstance} nested in a DER decode must
 * carry the DER payload format whatever the {@link ResolutionContext} says, an instance of null
 * is exempt, and a proxy carrier refuses an inner instance that is not DER. Each refusal asserts
 * the exception and that nothing was built or read; each has a control that differs only in the
 * payload format (or, for null, in being null).
 */
class NoJossInsideDerTest {

    /** A JOSS payload class: its {@code readObject} sets a flag, so a JOSS read is observable. */
    public static final class JossPayload implements Serializable {
        private static final long serialVersionUID = 1L;
        static final AtomicBoolean READ = new AtomicBoolean(false);

        private void readObject(ObjectInputStream in) throws IOException, ClassNotFoundException {
            in.defaultReadObject();
            READ.set(true);
        }
    }

    /** A record with a {@code MarshalledInstance} parameter; {@link #BUILT} is set once the parameter was read. */
    @AtomicSerial
    public static final class MiHolder {
        static final AtomicBoolean BUILT = new AtomicBoolean(false);

        public static SerialForm[] serialForm() {
            return new SerialForm[] {new SerialForm("mi", MarshalledInstance.class)};
        }

        public static void serialize(PutArg arg, MiHolder h) throws IOException {
            arg.put("mi", h.mi);
            arg.writeArgs();
        }

        final MarshalledInstance mi;

        public MiHolder(MarshalledInstance mi) {
            this.mi = mi;
        }

        public MiHolder(GetArg arg) throws IOException, ClassNotFoundException {
            this.mi = arg.get("mi", null, MarshalledInstance.class);
            BUILT.set(true);
        }
    }

    /**
     * A test subclass of {@code MarshalledInstance} that overrides {@code getMarshalFactory()}
     * with a factory that notes it was asked. It is its own {@code @AtomicSerial} leaf, so it
     * travels and decodes as itself.
     */
    @AtomicSerial
    public static final class OverridingMi extends MarshalledInstance {
        static final AtomicBoolean FACTORY_ASKED = new AtomicBoolean(false);

        public static SerialForm[] serialForm() {
            return new SerialForm[0];
        }

        public static void serialize(PutArg arg, OverridingMi m) throws IOException {
            arg.writeArgs();
        }

        public OverridingMi(Object o) throws IOException {
            super(o, Collections.emptySet(), new DerMarshalFactory(true));
        }

        public OverridingMi(GetArg arg) throws IOException, ClassNotFoundException {
            super(arg);
        }

        @Override
        protected MarshalFactory getMarshalFactory() {
            FACTORY_ASKED.set(true);
            return new DerMarshalFactory(true);
        }
    }

    /**
     * What an {@code AtomicMarshalledInstance} can hold (its stream wants {@code @AtomicSerial}):
     * its (GetArg) constructor sets {@link JossPayload#READ}, so a read of the bytes is observable.
     */
    @AtomicSerial
    public static final class AtomicJossPayload {
        public static SerialForm[] serialForm() {
            return new SerialForm[0];
        }

        public static void serialize(PutArg arg, AtomicJossPayload p) throws IOException {
            arg.writeArgs();
        }

        public AtomicJossPayload() {
        }

        public AtomicJossPayload(GetArg arg) throws IOException {
            JossPayload.READ.set(true);
        }
    }

    private static final String DER_LABEL = "JGDMS-STD-006/ATOMIC-DER";

    @SuppressWarnings("deprecation")
    private static AtomicMarshalledInstance atomicOverJoss() throws IOException {
        AtomicMarshalledInstance ami = new AtomicMarshalledInstance(new AtomicJossPayload());
        assertFalse(JossPayload.READ.get(), "building the instance must not read the payload");
        return ami;
    }

    @BeforeEach
    void reset() {
        OverridingMi.FACTORY_ASKED.set(false);
        JossPayload.READ.set(false);
        MiHolder.BUILT.set(false);
    }

    private static byte[] encode(Object o) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DerMarshalOutputStream out = new DerMarshalOutputStream(bos, Collections.emptyList(),
                NoJossInsideDerTest.class.getClassLoader());
        out.writeObject(o);
        out.flush();
        return bos.toByteArray();
    }

    private static <T> T decodeWithNoFormatNamed(byte[] bytes, Class<T> type) throws Exception {
        return type.cast(new DerMarshalInputStream(new ByteArrayInputStream(bytes),
                ResolutionContext.NONE).readObject(type));
    }

    private static boolean chainHas(Throwable t, Class<? extends Throwable> type) {
        for (; t != null; t = t.getCause()) {
            if (type.isInstance(t)) {
                return true;
            }
        }
        return false;
    }

    // ---- 1. a record with a MarshalledInstance parameter ------------------------------------

    @Test
    void aJossInstanceInARecordIsRefusedWhenTheRecordIsDecodedWithNoFormatNamed() throws Exception {
        byte[] bytes = encode(new MiHolder(new MarshalledInstance(new JossPayload())));
        assertFalse(MiHolder.BUILT.get(), "encode must not trip the decode probe");
        Exception e = assertThrows(Exception.class, () -> decodeWithNoFormatNamed(bytes, MiHolder.class));
        assertTrue(chainHas(e, UnsupportedConstraintException.class),
                "expected an UnsupportedConstraintException in the chain of " + e);
        assertFalse(MiHolder.BUILT.get(), "the record must not have been built");
        assertFalse(JossPayload.READ.get(), "no JOSS object may have been read");
    }

    @Test
    void controlADerInstanceInARecordIsAcceptedWithNoFormatNamed() throws Exception {
        byte[] bytes = encode(new MiHolder(new DerMarshalledInstance("der-payload", Collections.emptyList(), false)));
        MiHolder back = decodeWithNoFormatNamed(bytes, MiHolder.class);
        assertTrue(MiHolder.BUILT.get(), "control: admitted, so built");
        assertEquals("der-payload", back.mi.get(false));
    }

    @Test
    void anInstanceOfNullInARecordIsAcceptedWithNoFormatNamed() throws Exception {
        // a MarshalledInstance that wraps null has no payload bytes, so it has no format to check
        MarshalledInstance wrapsNull = new MarshalledInstance((Object) null);
        assertTrue(wrapsNull.isNull(), "the fixture wraps null");
        byte[] bytes = encode(new MiHolder(wrapsNull));
        MiHolder back = decodeWithNoFormatNamed(bytes, MiHolder.class);
        assertTrue(MiHolder.BUILT.get(), "the record is built");
        assertNotNull(back.mi);
        assertTrue(back.mi.isNull());
        assertNull(back.mi.get(false));
    }

    // ---- 1b. AtomicMarshalledInstance: always JOSS, whatever it is labelled -------------------

    @Test
    void anAtomicMarshalledInstanceLabelledDerButHoldingJossBytesIsRefusedInADecode() throws Exception {
        AtomicMarshalledInstance liar = atomicOverJoss();
        Field label = MarshalledInstance.class.getDeclaredField("payloadFormat");
        label.setAccessible(true);
        assertEquals("JOSS", label.get(liar), "the honest label before the lie");
        label.set(liar, DER_LABEL);
        assertEquals(DER_LABEL, liar.getPayloadFormat(), "the label now lies");
        byte[] bytes = encode(new MiHolder(liar));
        assertFalse(JossPayload.READ.get(), "encode must not read the payload");
        Exception e = null;
        MiHolder accepted = null;
        try {
            accepted = decodeWithNoFormatNamed(bytes, MiHolder.class);
        } catch (Exception refused) {
            e = refused;
        }
        if (e == null) {
            // the hole: the decode admitted the lie; a later get shows what reads the bytes
            try {
                accepted.mi.get(false);
            } catch (Exception ignored) {
                // only the flag matters here
            }
            fail("the decode admitted a Java-serialization instance labelled DER; a later get "
                    + (JossPayload.READ.get() ? "READ it with Java Object Serialization"
                                              : "did not read it with Java Object Serialization"));
        }
        assertTrue(String.valueOf(e.getMessage()).contains("AtomicMarshalledInstance is Java Object Serialization")
                        || chainMessageHas(e, "AtomicMarshalledInstance is Java Object Serialization"),
                "expected the AtomicMarshalledInstance refusal in " + e);
        assertFalse(MiHolder.BUILT.get(), "the record must not have been built");
        assertFalse(JossPayload.READ.get(), "no JOSS object may have been read");
    }

    @Test
    void anAtomicMarshalledInstanceWithItsHonestJossLabelIsRefusedInADecode() throws Exception {
        byte[] bytes = encode(new MiHolder(atomicOverJoss()));
        assertThrows(Exception.class, () -> decodeWithNoFormatNamed(bytes, MiHolder.class));
        assertFalse(MiHolder.BUILT.get(), "the record must not have been built");
        assertFalse(JossPayload.READ.get(), "no JOSS object may have been read");
    }

    private static boolean chainMessageHas(Throwable t, String text) {
        for (; t != null; t = t.getCause()) {
            if (t.getMessage() != null && t.getMessage().contains(text)) {
                return true;
            }
        }
        return false;
    }

    // ---- 1c. the codec comes from the required format, never from a subclass override ---------

    @Test
    void aDecodedInstanceNeverAsksASubclassForItsMarshalFactory() throws Exception {
        byte[] bytes = encode(new MiHolder(new OverridingMi("der-payload")));
        assertFalse(OverridingMi.FACTORY_ASKED.get(), "encoding goes through the constructor's factory");
        MiHolder back = decodeWithNoFormatNamed(bytes, MiHolder.class);
        assertTrue(back.mi instanceof OverridingMi, "the subclass decoded as itself: " + back.mi.getClass());
        assertEquals("der-payload", back.mi.get(false, String.class));
        assertFalse(OverridingMi.FACTORY_ASKED.get(),
                "a decoded instance picks its codec from the required format, not from the override");
    }

    @Test
    void controlALocalSubclassInstanceDoesUseItsOwnMarshalFactory() throws Exception {
        OverridingMi local = new OverridingMi("der-payload");
        assertEquals("der-payload", local.get(false, String.class));
        assertTrue(OverridingMi.FACTORY_ASKED.get(), "outside a decode the override is live");
    }

    // ---- 1d. another format named by the context does not relax DER -----------------------------

    @Test
    void aContextNamingJossStillRefusesAJossInstance() throws Exception {
        byte[] bytes = encode(new MiHolder(new MarshalledInstance(new JossPayload())));
        ResolutionContext joss = ResolutionContext.NONE.withRequiredPayloadFormat("JOSS");
        Exception e = assertThrows(Exception.class, () -> new DerMarshalInputStream(
                new ByteArrayInputStream(bytes), joss).readObject(MiHolder.class));
        assertTrue(chainHas(e, UnsupportedConstraintException.class),
                "expected an UnsupportedConstraintException in the chain of " + e);
        assertFalse(MiHolder.BUILT.get(), "the record must not have been built");
        assertFalse(JossPayload.READ.get(), "no JOSS object may have been read");
    }

    // ---- 2. a proxy carrier whose inner instance is JOSS ------------------------------------

    private static DerProxySerializer carrierOver(MarshalledInstance inner) throws Exception {
        return new DerProxySerializer(new FixedHandler("bootstrap"), inner, Collections.emptyList(), null, null);
    }

    @Test
    void aCarrierWhoseInnerInstanceIsJossIsRefusedWhenItIsResolved() throws Exception {
        DerProxySerializer carrier = carrierOver(new MarshalledInstance(new JossPayload()));
        InvalidObjectException e = assertThrows(InvalidObjectException.class,
                () -> carrier.readResolve(Greeter.class));
        assertTrue(e.getMessage().contains("not Atomic DER"), e.getMessage());
        assertFalse(JossPayload.READ.get(), "the JOSS payload must not have been read");
    }

    @Test
    void controlACarrierWhoseInnerInstanceIsDerIsResolved() throws Exception {
        Greeter real = (Greeter) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {Greeter.class}, new FixedHandler("hello"));
        DerProxySerializer carrier = carrierOver(new DerMarshalledInstance(real, Collections.emptyList(), false));
        Object back = carrier.readResolve(Greeter.class);
        assertEquals("hello", ((Greeter) back).greet());
    }

    /**
     * On the wire the carrier's {@code serviceProxy} parameter is a {@code MarshalledInstance}, so
     * the rule of test 1 refuses a JOSS inner instance when the carrier record is decoded, before
     * {@code readResolve(Class)} is reached: the refusal above is what stands behind it when a
     * carrier is built in memory.
     */
    @Test
    void aCarrierWhoseInnerInstanceIsJossIsRefusedOnTheWireInAnInterfaceSlot() throws Exception {
        byte[] bytes = encode(carrierOver(new MarshalledInstance(new JossPayload())));
        ClassLoader cl = getClass().getClassLoader();
        Exception e = assertThrows(Exception.class, () -> new DerMarshalInputStream(
                new ByteArrayInputStream(bytes), ResolutionContext.of(cl)).readObject(Greeter.class));
        assertTrue(chainHas(e, UnsupportedConstraintException.class),
                "expected an UnsupportedConstraintException in the chain of " + e);
        assertFalse(JossPayload.READ.get(), "the JOSS payload must not have been read");
    }

    @Test
    void controlACarrierWhoseInnerInstanceIsDerResolvesOnTheWireInAnInterfaceSlot() throws Exception {
        Greeter real = (Greeter) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {Greeter.class}, new FixedHandler("wire"));
        byte[] bytes = encode(carrierOver(new DerMarshalledInstance(real, Collections.emptyList(), false)));
        ClassLoader cl = getClass().getClassLoader();
        Object back = new DerMarshalInputStream(new ByteArrayInputStream(bytes),
                ResolutionContext.of(cl)).readObject(Greeter.class);
        assertEquals("wire", ((Greeter) back).greet());
    }
}
