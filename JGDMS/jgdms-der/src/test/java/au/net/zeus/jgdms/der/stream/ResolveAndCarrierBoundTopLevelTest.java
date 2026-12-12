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
package au.net.zeus.jgdms.der.stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import au.net.zeus.jgdms.der.DerWriter;
import au.net.zeus.jgdms.der.Tag;
import au.net.zeus.jgdms.der.getarg.ResolutionContext;
import au.net.zeus.jgdms.der.object.ResolveAndCarrierBoundTest.AnsweringHandler;
import au.net.zeus.jgdms.der.object.ResolveAndCarrierBoundTest.Greeting;
import au.net.zeus.jgdms.der.object.ResolveAndCarrierBoundTest.ResolvesToGreeting;
import au.net.zeus.jgdms.der.object.ResolveAndCarrierBoundTest.ResolvesToObject;
import au.net.zeus.jgdms.der.object.ResolveAndCarrierBoundTest.ResolvesToSerializable;
import au.net.zeus.jgdms.der.object.ResolveAndCarrierBoundTest.ResolvesToThrowable;
import au.net.zeus.jgdms.der.object.ResolveAndCarrierBoundTest.ResolvingHandler;
import au.net.zeus.jgdms.der.object.fixtures.ForeignSerializer;
import au.net.zeus.jgdms.der.object.fixtures.ProbeValue;
import au.net.zeus.jgdms.der.serial.DerReplacerTestSupport;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import net.jini.core.constraint.Integrity;
import net.jini.core.constraint.InvocationConstraint;
import org.apache.river.api.io.DerThrowableForm;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The top-level read half of the bounds on what a {@code Resolve} class, a proxy's handler, a
 * serializer, a {@code Class[]} and a collection may stand for. The fixtures are those of
 * {@code object.ResolveAndCarrierBoundTest}; the codec is package-private, hence this package.
 * Each refusal asserts the message and that the constructor flag stayed unset; each has a
 * control in which the flag is set.
 */
class ResolveAndCarrierBoundTopLevelTest {

    /** Used by the counted proxy read only, so that no earlier test has defined a class for it. */
    public interface Counted {
        String greet();
    }

    @BeforeEach
    void reset() {
        au.net.zeus.jgdms.der.object.ResolveAndCarrierBoundTest.resetFlags();
        ForeignSerializer.DECODE_CONSTRUCTED.set(false);
    }

    @AfterEach
    void unregister() {
        DerReplacerTestSupport.reset();
    }

    private static byte[] write(Object o) throws IOException {
        DerObjectStreamCodec c = new DerObjectStreamCodec();
        c.writeObject(o);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        c.drainTo(bos);
        return bos.toByteArray();
    }

    private static Object read(byte[] b, Class<?> expected) throws IOException, ClassNotFoundException {
        return read(b, expected, ResolutionContext.NONE);
    }

    private static Object read(byte[] b, Class<?> expected, ResolutionContext resolution)
            throws IOException, ClassNotFoundException {
        DerObjectStreamCodec c = new DerObjectStreamCodec();
        c.initReader(b, null, resolution);
        return c.readObject(expected);
    }

    private static DerMarshalInputStream publicStream(byte[] b) throws IOException {
        ClassLoader cl = ResolveAndCarrierBoundTopLevelTest.class.getClassLoader();
        return new DerMarshalInputStream(new ByteArrayInputStream(b), new ResolutionContext(cl, false, cl));
    }

    private static String messages(Throwable t) {
        StringBuilder sb = new StringBuilder();
        for (Throwable c = t; c != null; c = c.getCause()) {
            sb.append(c.getMessage()).append(" | ");
        }
        return sb.toString();
    }

    private static void assertRefusedAs(byte[] bytes, Class<?> expected, String fragment) {
        IOException e = assertThrows(IOException.class, () -> read(bytes, expected), expected.getName());
        assertTrue(messages(e).contains(fragment), messages(e));
    }

    private static String notAdmissibleWhere(Class<?> expected) {
        return "is not admissible where the reader expects " + expected.getName();
    }

    // ---- [1] a Resolve class declared to resolve to Object bounds nothing -------------------

    @Test
    void aResolveClassDeclaredToReturnObjectIsRefusedWhereAnythingElseIsExpected() throws Exception {
        byte[] bytes = write(new ResolvesToObject("a"));
        assertFalse(ResolvesToObject.DECODED.get(), "encode must not trip the decode probe");
        for (Class<?> expected : new Class<?>[] {String.class, Runnable.class, Object[].class}) {
            assertRefusedAs(bytes, expected, notAdmissibleWhere(expected));
            assertFalse(ResolvesToObject.DECODED.get(), "the constructor must not have run for " + expected);
        }
    }

    @Test
    void controlAResolveClassDeclaredToReturnObjectIsAdmittedAsObjectAndResolved() throws Exception {
        Object back = read(write(new ResolvesToObject("a")), Object.class);
        assertTrue(ResolvesToObject.DECODED.get());
        assertEquals("resolved:a", back);
    }

    // ---- [2] a covariant readResolve bounds the class ---------------------------------------

    @Test
    void aCovariantResolveClassIsAdmittedWhereItsReturnTypeFitsAndRefusedElsewhere() throws Exception {
        byte[] bytes = write(new ResolvesToGreeting("g"));
        // control
        Object back = read(bytes, Greeting.class);
        assertInstanceOf(Greeting.class, back);
        assertEquals("g", ((Greeting) back).text());
        assertTrue(ResolvesToGreeting.DECODED.get(), "control: admitted, so constructed");

        ResolvesToGreeting.DECODED.set(false);
        for (Class<?> expected : new Class<?>[] {Runnable.class, String.class}) {
            assertRefusedAs(bytes, expected, notAdmissibleWhere(expected));
            assertFalse(ResolvesToGreeting.DECODED.get(), "the constructor must not have run for " + expected);
        }
    }

    // ---- [3] Serializable bounds nothing ----------------------------------------------------

    @Test
    void aResolveClassDeclaredToReturnSerializableIsRefusedWhereSerializableIsExpected() throws Exception {
        byte[] bytes = write(new ResolvesToSerializable("s"));
        assertRefusedAs(bytes, java.io.Serializable.class, notAdmissibleWhere(java.io.Serializable.class));
        assertFalse(ResolvesToSerializable.DECODED.get());
        // control: admitted as Object, so the flag is observable
        assertEquals("serializable:s", read(bytes, Object.class));
        assertTrue(ResolvesToSerializable.DECODED.get());
    }

    // ---- [4] a plain @AtomicSerial class is not a Serializable ------------------------------

    @Test
    void aPlainAtomicSerialClassRoundTripsAsItselfAndIsNotASerializable() throws Exception {
        byte[] bytes = write(new Greeting("plain"));
        assertRefusedAs(bytes, java.io.Serializable.class, notAdmissibleWhere(java.io.Serializable.class));
        assertFalse(Greeting.DECODED.get());
        Object back = read(bytes, Greeting.class);
        assertEquals("plain", ((Greeting) back).text());
        assertTrue(Greeting.DECODED.get());
    }

    // ---- [5] a constraint constant is itself ------------------------------------------------

    @Test
    void aConstraintConstantIsReadAsTheSameInstance() throws Exception {
        assertSame(Integrity.YES, read(write(Integrity.YES), InvocationConstraint.class));
    }

    // ---- [6] the handler of an [8] proxy is strict, top-level -------------------------------

    private static final Tag CTX_PROXY = new Tag(Tag.CLASS_CONTEXT, true, 8);

    /** A top-level {@code [8]} proxy item of {@code iface} whose handler record is {@code handler}'s. */
    private static byte[] proxyItem(Class<?> iface, Object handler) throws Exception {
        return proxyItem(new String[] {iface.getName()}, handler);
    }

    /** As above, naming {@code names} (which need not all resolve). */
    private static byte[] proxyItem(String[] names, Object handler) throws Exception {
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        content.write(DerWriter.writeInteger(names.length));
        for (String name : names) {
            content.write(DerWriter.writeUtf8String(name));
        }
        // the handler's record in the canonical form the [8] interior carries (outside the stream's
        // schema dedup): the item a stream-less codec writes
        DerObjectStreamCodec canonical = new DerObjectStreamCodec(false);
        canonical.writeObject(handler);
        ByteArrayOutputStream handlerItem = new ByteArrayOutputStream();
        canonical.drainTo(handlerItem);
        content.write(handlerItem.toByteArray());
        byte[] item = DerWriter.writeTlv(CTX_PROXY, content.toByteArray());
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        stream.write(new byte[] {(byte) 0x8F, 0x01, 0x01}); // the stream-format version octet
        stream.write(item);
        return stream.toByteArray();
    }

    @Test
    void aHandlerThatIsAResolveClassIsRefusedBeforeItIsConstructedTopLevel() throws Exception {
        byte[] hostile = proxyItem(au.net.zeus.jgdms.der.object.ResolveAndCarrierBoundTest.Greeter.class,
                new ResolvingHandler("a"));
        assertRefusedAs(hostile, au.net.zeus.jgdms.der.object.ResolveAndCarrierBoundTest.Greeter.class,
                notAdmissibleWhere(java.lang.reflect.InvocationHandler.class));
        assertFalse(ResolvingHandler.DECODED.get(), "the handler's constructor must not have run");
    }

    @Test
    void controlAnInvocationHandlerIsBuiltTopLevel() throws Exception {
        byte[] honest = proxyItem(au.net.zeus.jgdms.der.object.ResolveAndCarrierBoundTest.Greeter.class,
                new AnsweringHandler("hi"));
        Object back = read(honest, au.net.zeus.jgdms.der.object.ResolveAndCarrierBoundTest.Greeter.class);
        assertTrue(AnsweringHandler.DECODED.get(), "control: admitted, so constructed");
        assertEquals("hi", ((au.net.zeus.jgdms.der.object.ResolveAndCarrierBoundTest.Greeter) back).greet());
    }

    // ---- [M5] the handler of a NARROWED [8] proxy (the injected branch) is strict, too ------

    private static final String[] GREETER_AND_A_NAME_THAT_DOES_NOT_RESOLVE = {
        au.net.zeus.jgdms.der.object.ResolveAndCarrierBoundTest.Greeter.class.getName(),
        "au.net.zeus.jgdms.der.object.NoSuchInterface"
    };

    @Test
    void aNarrowedProxysHandlerThatIsAResolveClassIsRefusedBeforeItIsConstructed() throws Exception {
        byte[] hostile = proxyItem(GREETER_AND_A_NAME_THAT_DOES_NOT_RESOLVE, new ResolvingHandler("a"));
        assertRefusedAs(hostile, au.net.zeus.jgdms.der.object.ResolveAndCarrierBoundTest.Greeter.class,
                notAdmissibleWhere(java.lang.reflect.InvocationHandler.class));
        assertFalse(ResolvingHandler.DECODED.get(), "the handler's constructor must not have run");
    }

    @Test
    void controlANarrowedProxysInvocationHandlerIsBuilt() throws Exception {
        byte[] honest = proxyItem(GREETER_AND_A_NAME_THAT_DOES_NOT_RESOLVE, new AnsweringHandler("hi"));
        Object back = read(honest, au.net.zeus.jgdms.der.object.ResolveAndCarrierBoundTest.Greeter.class);
        assertTrue(AnsweringHandler.DECODED.get(), "control: admitted, so constructed");
        assertEquals("hi", ((au.net.zeus.jgdms.der.object.ResolveAndCarrierBoundTest.Greeter) back).greet());
    }

    // ---- [7] the fault read is strict -------------------------------------------------------

    @Test
    void theFaultReadIsStrictWhereTheTypedReadOfAThrowableIsNot() throws Exception {
        byte[] bytes = write(new ResolvesToThrowable("t"));
        // control: the typed read admits a Resolve class declared to resolve to a Throwable
        Object typed = publicStream(bytes).readObject(Throwable.class);
        assertInstanceOf(Throwable.class, typed);
        assertTrue(ResolvesToThrowable.DECODED.get(), "control: admitted, so constructed");

        ResolvesToThrowable.DECODED.set(false);
        IOException e = assertThrows(IOException.class, () -> publicStream(bytes).readFault());
        assertTrue(messages(e).contains(notAdmissibleWhere(Throwable.class)), messages(e));
        assertFalse(ResolvesToThrowable.DECODED.get(),
                "the fault read must refuse before the constructor runs");
    }

    @Test
    void theFaultReadRefusesAResolveClassAndTakesTheCarrier() throws Exception {
        byte[] hostile = write(new ResolvesToObject("a"));
        IOException e = assertThrows(IOException.class, () -> publicStream(hostile).readFault());
        assertTrue(messages(e).contains(notAdmissibleWhere(Throwable.class)), messages(e));
        assertFalse(ResolvesToObject.DECODED.get(), "the record's constructor must not have run");

        // control: the carrier
        Object carrier = publicStream(write(DerThrowableForm.capture(new IllegalStateException("x")))).readFault();
        assertInstanceOf(DerThrowableForm.class, carrier);
    }

    // ---- [9] a serializer the registry does not list stands for nothing ---------------------

    private static ForeignSerializer foreign() {
        return new ForeignSerializer(new ProbeValue());
    }

    @Test
    void anUnregisteredSerializerIsRefusedWhereItWouldStandForAnotherType() throws Exception {
        byte[] bytes = write(foreign());
        assertRefusedAs(bytes, ProbeValue.class, notAdmissibleWhere(ProbeValue.class));
        assertFalse(ForeignSerializer.DECODE_CONSTRUCTED.get(), "the serializer's constructor must not have run");
    }

    @Test
    void controlARegisteredSerializerIsAdmittedWhereItStandsForTheType() throws Exception {
        byte[] bytes = write(foreign());
        DerReplacerTestSupport.register(ProbeValue.class, ForeignSerializer.class);
        assertInstanceOf(ProbeValue.class, read(bytes, ProbeValue.class));
        assertTrue(ForeignSerializer.DECODE_CONSTRUCTED.get());
    }

    @Test
    void anUnregisteredSerializerIsAdmittedAsItselfThenItsResolvedValueMustBeOneToo() throws Exception {
        byte[] bytes = write(foreign());
        // admitted by the "very class" rule: the constructor runs; resolveAs then requires an
        // instance of ForeignSerializer, and readResolve() returns a ProbeValue
        Throwable t = assertThrows(Throwable.class, () -> read(bytes, ForeignSerializer.class));
        assertTrue(ForeignSerializer.DECODE_CONSTRUCTED.get(), "admitted as itself, so constructed");
        assertTrue(messages(t).contains("resolved to " + ProbeValue.class.getName()
                + ", which is not a " + ForeignSerializer.class.getName()), messages(t));
    }

    @Test
    void anUnlistedSerializerIsRefusedAsObjectTopLevelAndAdmittedOnceRegistered() throws Exception {
        byte[] bytes = write(foreign());
        assertRefusedAs(bytes, Object.class, notAdmissibleWhere(Object.class));
        assertFalse(ForeignSerializer.DECODE_CONSTRUCTED.get(), "the serializer's constructor must not have run");
        DerReplacerTestSupport.register(ProbeValue.class, ForeignSerializer.class);
        assertInstanceOf(ProbeValue.class, read(bytes, Object.class));
        assertTrue(ForeignSerializer.DECODE_CONSTRUCTED.get(), "control: registered, so admitted and constructed");
    }

    // ---- [10] a top-level Class[]is admitted only as exactly Class[] -----------------------

    @Test
    void aTopLevelClassArrayIsAdmittedOnlyWhereExactlyThatArrayIsExpected() throws Exception {
        byte[] bytes = write(new Class<?>[] {String.class});
        for (Class<?> expected : new Class<?>[] {Object[].class, Object.class, java.io.Serializable.class}) {
            assertRefusedAs(bytes, expected, "admitted only where exactly");
        }
        IOException untyped = assertThrows(IOException.class, () -> read(bytes, null));
        assertTrue(messages(untyped).contains("admitted only where exactly"), messages(untyped));
        assertArrayEquals(new Class<?>[] {String.class}, (Class<?>[]) read(bytes, Class[].class));
    }

    // ---- [12] a top-level collection is refused where it is another kind --------------------

    private static byte[] collectionBytes(Object coll, String token) throws IOException {
        DerObjectStreamCodec w = new DerObjectStreamCodec();
        w.writeCollection(coll, token);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        w.drainTo(bos);
        return bos.toByteArray();
    }

    @Test
    void aListIsRefusedWhereASetIsExpectedAndAdmittedWhereAListOrACollectionIs() throws Exception {
        byte[] bytes = collectionBytes(List.of(new Greeting("e")), "list:@AtomicSerial");
        assertRefusedAs(bytes, Set.class, "is not the kind the reader expects");
        assertFalse(Greeting.DECODED.get(), "no element may have been constructed");
        for (Class<?> expected : new Class<?>[] {List.class, Collection.class}) {
            Greeting.DECODED.set(false);
            assertInstanceOf(List.class, read(bytes, expected));
            assertTrue(Greeting.DECODED.get(), "control: admitted as " + expected);
        }
    }

    @Test
    void aSetIsRefusedWhereAListIsExpectedAndAdmittedWhereASetIs() throws Exception {
        byte[] bytes = collectionBytes(Set.of(new Greeting("e")), "set:@AtomicSerial");
        assertRefusedAs(bytes, List.class, "is not the kind the reader expects");
        assertFalse(Greeting.DECODED.get(), "no element may have been constructed");
        assertInstanceOf(Set.class, read(bytes, Set.class));
        assertTrue(Greeting.DECODED.get(), "control: admitted as a Set");
    }

    @Test
    void aBagIsRefusedWhereASetOrAListIsExpectedAndAdmittedWhereACollectionIs() throws Exception {
        byte[] bytes = collectionBytes(List.of(new Greeting("e")), "bag:@AtomicSerial");
        for (Class<?> expected : new Class<?>[] {Set.class, List.class}) {
            assertRefusedAs(bytes, expected, "is not the kind the reader expects");
            assertFalse(Greeting.DECODED.get(), "no element may have been constructed for " + expected);
        }
        assertInstanceOf(Collection.class, read(bytes, Collection.class));
        assertTrue(Greeting.DECODED.get(), "control: admitted as a Collection");
    }

    // ---- [14] an [8] proxy the reader cannot hold defines no proxy class --------------------

    /** The number in the name of a proxy class defined in a fresh loader: the JDK's global counter. */
    private static int proxyCounter() {
        ClassLoader fresh = new ClassLoader(ResolveAndCarrierBoundTopLevelTest.class.getClassLoader()) { };
        Object probe = Proxy.newProxyInstance(fresh, new Class<?>[] {Runnable.class}, (p, m, a) -> null);
        String name = probe.getClass().getName();
        return Integer.parseInt(name.substring(name.lastIndexOf("$Proxy") + "$Proxy".length()));
    }

    @Test
    void aProxyTheReaderCannotHoldIsRefusedBeforeItsClassIsDefined() throws Exception {
        // ResolutionContext is a final record, so its loadProxyClass cannot be counted; what is
        // observable is the JDK's own counter of proxy classes defined, probed before and after.
        byte[] bytes = proxyItem(Counted.class, new AnsweringHandler("x"));
        ClassLoader endpoint = new ClassLoader(getClass().getClassLoader()) { };
        int before = proxyCounter();
        IOException e = assertThrows(IOException.class,
                () -> read(bytes, String.class, ResolutionContext.of(endpoint)));
        int after = proxyCounter();
        assertTrue(messages(e).contains("is not admissible where java.lang.String is expected"), messages(e));
        assertEquals(before + 1, after, "no proxy class may have been defined between the two probes");
        assertFalse(AnsweringHandler.DECODED.get(), "the handler's constructor must not have run");
    }

    @Test
    void controlAProxyTheReaderCanHoldDefinesItsClass() throws Exception {
        byte[] bytes = proxyItem(Counted.class, new AnsweringHandler("x"));
        ClassLoader endpoint = new ClassLoader(getClass().getClassLoader()) { };
        int before = proxyCounter();
        Object back = read(bytes, Counted.class, ResolutionContext.of(endpoint));
        int after = proxyCounter();
        assertEquals("x", ((Counted) back).greet());
        assertTrue(after >= before + 2, "control: a proxy class is defined when the proxy is admitted");
        assertTrue(AnsweringHandler.DECODED.get());
    }

    @Test
    void aNameThatIsAClassAndNotAnInterfaceIsRefused() throws Exception {
        byte[] bytes = proxyItem(String.class, new AnsweringHandler("x"));
        IOException e = assertThrows(IOException.class, () -> read(bytes, Object.class));
        assertTrue(messages(e).contains("is not an interface"), messages(e));
        assertFalse(AnsweringHandler.DECODED.get(), "the handler's constructor must not have run");
    }

}
