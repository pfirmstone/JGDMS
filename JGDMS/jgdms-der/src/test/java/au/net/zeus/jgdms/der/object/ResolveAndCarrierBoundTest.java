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
package au.net.zeus.jgdms.der.object;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import au.net.zeus.jgdms.der.DerWriter;
import au.net.zeus.jgdms.der.Tag;
import au.net.zeus.jgdms.der.getarg.ResolutionContext;
import au.net.zeus.jgdms.der.marshal.DerMarshalledInstance;
import au.net.zeus.jgdms.der.object.fixtures.Foo;
import au.net.zeus.jgdms.der.object.fixtures.ForeignSerializer;
import au.net.zeus.jgdms.der.object.fixtures.ProbeValue;
import au.net.zeus.jgdms.der.object.fixtures.SimpleRecord;
import au.net.zeus.jgdms.der.serial.DerReplacerTestSupport;
import net.jini.io.MarshalledInstance;
import org.junit.jupiter.api.AfterEach;
import au.net.zeus.jgdms.der.schema.AtomicSerialSchemaRecord;
import au.net.zeus.jgdms.der.schema.SchemaGenerator;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectStreamException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.Resolve;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * What a {@code Resolve} class, a proxy carrier, a proxy's handler, a record array and the legacy
 * single-class decode may stand for, below the first level (the nested, {@code ObjectCodec} half
 * of the bounds; the top-level read half is {@code stream.ResolveAndCarrierBoundTopLevelTest},
 * which shares the fixtures declared here). Each refusal asserts the message and that the
 * constructor flag stayed unset; each has a control in which the flag is set.
 */
public class ResolveAndCarrierBoundTest {

    // ---- fixtures: public static, @AtomicSerial, none implements Serializable ---------------

    public interface Greeter {
        String greet();
    }

    /** {@code readResolve()} is declared to return {@code Object}: that bounds nothing. */
    @AtomicSerial
    public static final class ResolvesToObject implements Resolve {
        public static final AtomicBoolean DECODED = new AtomicBoolean(false);

        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {new AtomicSerial.SerialForm("text", String.class)};
        }

        public static void serialize(AtomicSerial.PutArg arg, ResolvesToObject o) throws IOException {
            arg.put("text", o.text);
            arg.writeArgs();
        }

        private final String text;

        public ResolvesToObject(String text) {
            this.text = text;
        }

        public ResolvesToObject(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            DECODED.set(true);
            this.text = (String) arg.get("text", null);
        }

        @Override
        public Object readResolve() throws ObjectStreamException {
            return "resolved:" + text;
        }
    }

    /** A plain {@code @AtomicSerial} value with one String. */
    @AtomicSerial
    public static final class Greeting {
        public static final AtomicBoolean DECODED = new AtomicBoolean(false);

        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {new AtomicSerial.SerialForm("text", String.class)};
        }

        public static void serialize(AtomicSerial.PutArg arg, Greeting o) throws IOException {
            arg.put("text", o.text);
            arg.writeArgs();
        }

        private final String text;

        public Greeting(String text) {
            this.text = text;
        }

        public Greeting(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            DECODED.set(true);
            this.text = (String) arg.get("text", null);
        }

        public String text() {
            return text;
        }
    }

    /** {@code readResolve()} is declared covariantly: it bounds the class to {@link Greeting}. */
    @AtomicSerial
    public static final class ResolvesToGreeting implements Resolve {
        public static final AtomicBoolean DECODED = new AtomicBoolean(false);

        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {new AtomicSerial.SerialForm("text", String.class)};
        }

        public static void serialize(AtomicSerial.PutArg arg, ResolvesToGreeting o) throws IOException {
            arg.put("text", o.text);
            arg.writeArgs();
        }

        private final String text;

        public ResolvesToGreeting(String text) {
            this.text = text;
        }

        public ResolvesToGreeting(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            DECODED.set(true);
            this.text = (String) arg.get("text", null);
        }

        @Override
        public Greeting readResolve() throws ObjectStreamException {
            return new Greeting(text);
        }
    }

    /** {@code readResolve()} is declared to return {@code Serializable}: that bounds nothing either. */
    @AtomicSerial
    public static final class ResolvesToSerializable implements Resolve {
        public static final AtomicBoolean DECODED = new AtomicBoolean(false);

        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {new AtomicSerial.SerialForm("text", String.class)};
        }

        public static void serialize(AtomicSerial.PutArg arg, ResolvesToSerializable o) throws IOException {
            arg.put("text", o.text);
            arg.writeArgs();
        }

        private final String text;

        public ResolvesToSerializable(String text) {
            this.text = text;
        }

        public ResolvesToSerializable(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            DECODED.set(true);
            this.text = (String) arg.get("text", null);
        }

        @Override
        public java.io.Serializable readResolve() throws ObjectStreamException {
            return "serializable:" + text;
        }
    }

    /** {@code readResolve()} is declared to return {@code Throwable}: bounds the class to a fault. */
    @AtomicSerial
    public static final class ResolvesToThrowable implements Resolve {
        public static final AtomicBoolean DECODED = new AtomicBoolean(false);

        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {new AtomicSerial.SerialForm("text", String.class)};
        }

        public static void serialize(AtomicSerial.PutArg arg, ResolvesToThrowable o) throws IOException {
            arg.put("text", o.text);
            arg.writeArgs();
        }

        private final String text;

        public ResolvesToThrowable(String text) {
            this.text = text;
        }

        public ResolvesToThrowable(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            DECODED.set(true);
            this.text = (String) arg.get("text", null);
        }

        @Override
        public Throwable readResolve() throws ObjectStreamException {
            return new IllegalStateException("resolved:" + text);
        }
    }

    /** A real handler; its decode-side constructor records that it ran. */
    @AtomicSerial
    public static final class AnsweringHandler implements InvocationHandler {
        public static final AtomicBoolean DECODED = new AtomicBoolean(false);

        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {new AtomicSerial.SerialForm("answer", String.class)};
        }

        public static void serialize(AtomicSerial.PutArg arg, AnsweringHandler h) throws IOException {
            arg.put("answer", h.answer);
            arg.writeArgs();
        }

        private final String answer;

        public AnsweringHandler(String answer) {
            this.answer = answer;
        }

        public AnsweringHandler(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            DECODED.set(true);
            this.answer = (String) arg.get("answer", null);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            return "greet".equals(method.getName()) ? answer : null;
        }
    }

    /** NOT an {@code InvocationHandler}: a {@code Resolve} class that resolves to one. */
    @AtomicSerial
    public static final class ResolvingHandler implements Resolve {
        public static final AtomicBoolean DECODED = new AtomicBoolean(false);

        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {new AtomicSerial.SerialForm("answer", String.class)};
        }

        public static void serialize(AtomicSerial.PutArg arg, ResolvingHandler h) throws IOException {
            arg.put("answer", h.answer);
            arg.writeArgs();
        }

        private final String answer;

        public ResolvingHandler(String answer) {
            this.answer = answer;
        }

        public ResolvingHandler(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            DECODED.set(true);
            this.answer = (String) arg.get("answer", null);
        }

        @Override
        public InvocationHandler readResolve() throws ObjectStreamException {
            return new AnsweringHandler(answer);
        }
    }

    /** Has a {@code (GetArg)} constructor but no annotation of its own. */
    public static final class NotAnnotated {
        public static final AtomicBoolean DECODED = new AtomicBoolean(false);

        public NotAnnotated(AtomicSerial.GetArg arg) {
            DECODED.set(true);
        }
    }

    /** Resets every flag the tests of both halves read. */
    public static void resetFlags() {
        ResolvesToObject.DECODED.set(false);
        Greeting.DECODED.set(false);
        ResolvesToGreeting.DECODED.set(false);
        ResolvesToSerializable.DECODED.set(false);
        ResolvesToThrowable.DECODED.set(false);
        AnsweringHandler.DECODED.set(false);
        ResolvingHandler.DECODED.set(false);
        NotAnnotated.DECODED.set(false);
    }

    @BeforeEach
    void reset() {
        resetFlags();
        ForeignSerializer.DECODE_CONSTRUCTED.set(false);
    }

    @AfterEach
    void unregister() {
        DerReplacerTestSupport.reset();
    }

    private static String messages(Throwable t) {
        StringBuilder sb = new StringBuilder();
        for (Throwable c = t; c != null; c = c.getCause()) {
            sb.append(c.getMessage()).append(" | ");
        }
        return sb.toString();
    }

    // ---- [6] a proxy's handler slot is strict, nested ---------------------------------------

    private static final Tag CTX_PROXY = new Tag(Tag.CLASS_CONTEXT, true, 8);

    /** A nested {@code [8]} proxy of {@link Greeter} whose handler record is {@code handler}'s. */
    private static byte[] nestedProxyTlv(Object handler) throws Exception {
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        content.write(DerWriter.writeInteger(1));
        content.write(DerWriter.writeUtf8String(
                au.net.zeus.jgdms.der.object.fixtures.Greeter.class.getName()));
        content.write(ObjectCodec.encodeNested(handler, "handler", 1));
        return DerWriter.writeTlv(CTX_PROXY, content.toByteArray());
    }

    @Test
    void aHandlerThatIsAResolveClassIsRefusedBeforeItIsConstructedNested() throws Exception {
        byte[] hostile = nestedProxyTlv(new ResolvingHandler("a"));
        assertFalse(ResolvingHandler.DECODED.get(), "encode must not trip the decode probe");
        Throwable t = assertThrows(Throwable.class, () -> ObjectCodec.decodeNested(hostile,
                au.net.zeus.jgdms.der.object.fixtures.Greeter.class, 0, null, ResolutionContext.NONE));
        assertTrue(messages(t).contains("is not admissible into a nested slot declared "
                + "'java.lang.reflect.InvocationHandler'"), messages(t));
        assertFalse(ResolvingHandler.DECODED.get(), "the handler's constructor must not have run");
    }

    @Test
    void controlAHandlerThatIsAnInvocationHandlerIsBuiltNested() throws Exception {
        byte[] honest = nestedProxyTlv(new AnsweringHandler("a"));
        Object back = ObjectCodec.decodeNested(honest,
                au.net.zeus.jgdms.der.object.fixtures.Greeter.class, 0, null, ResolutionContext.NONE);
        assertTrue(Proxy.isProxyClass(back.getClass()));
        assertTrue(AnsweringHandler.DECODED.get(), "control: the handler is built when it is admitted");
    }

    // ---- [11] the legacy single-class decode -------------------------------------------------

    @Test
    void theLegacyDecodeRefusesAClassWithoutTheAnnotation() throws Exception {
        AtomicSerialSchemaRecord schema =
                new AtomicSerialSchemaRecord(NotAnnotated.class.getName(), (byte[]) null, List.of());
        byte[] payload = DerWriter.writeSequence(List.of());
        Throwable t = assertThrows(Throwable.class, () -> ObjectCodec.decode(NotAnnotated.class, schema, payload));
        assertTrue(messages(t).contains("is not annotated @AtomicSerial"), messages(t));
        assertFalse(NotAnnotated.DECODED.get(), "the constructor must not have run");
    }

    @Test
    void theLegacyDecodeRefusesASchemaRecordForAnotherClass() throws Exception {
        AtomicSerialSchemaRecord other = SchemaGenerator.generate(SimpleRecord.class);
        byte[] payload = DerWriter.writeSequence(List.of());
        Throwable t = assertThrows(Throwable.class, () -> ObjectCodec.decode(Greeting.class, other, payload));
        assertTrue(messages(t).contains("the schema record is for class"), messages(t));
        assertFalse(Greeting.DECODED.get(), "the constructor must not have run");
    }

    @Test
    void controlTheLegacyDecodeOfAMatchingClassConstructsIt() throws Exception {
        AtomicSerialSchemaRecord schema = SchemaGenerator.generate(Greeting.class);
        byte[] der = ObjectCodec.encode(new Greeting("hi"), Greeting.class, schema);
        assertFalse(Greeting.DECODED.get());
        Greeting back = ObjectCodec.decode(Greeting.class, schema, der);
        assertEquals("hi", back.text());
        assertTrue(Greeting.DECODED.get());
    }

    // ---- [13] a record array's elements are bounded by the wire-named component class -----

    private static byte[] arrayOf(Object... elements) throws Exception {
        java.util.List<byte[]> tlvs = new java.util.ArrayList<>();
        for (Object e : elements) {
            tlvs.add(ObjectCodec.encodeNested(e, "e", 0));
        }
        return DerWriter.writeSequence(tlvs);
    }

    @Test
    void anElementOfAnotherClassIsRefusedInAnArrayWhoseComponentIsNamedOnTheWire() throws Exception {
        byte[] forged = arrayOf(new Greeting("not a Foo"), new Foo(1, "a"));
        // read as Object[]: the declared component type bounds nothing, the wire-named one does
        Throwable t = assertThrows(Throwable.class, () -> ObjectCodec.decodeNestedArray(forged,
                Foo.class.getName(), Object.class, 0, null, ResolutionContext.NONE));
        assertTrue(messages(t).contains("is not admissible into a nested slot declared '"
                + Foo.class.getName() + "'"), messages(t));
        assertFalse(Greeting.DECODED.get(), "the foreign element's constructor must not have run");
    }

    @Test
    void controlAnArrayOfItsOwnComponentClassIsBuilt() throws Exception {
        byte[] honest = arrayOf(new Greeting("a"), new Greeting("b"));
        Object back = ObjectCodec.decodeNestedArray(honest, Greeting.class.getName(), Object.class, 0, null,
                ResolutionContext.NONE);
        assertInstanceOf(Greeting[].class, back);
        assertEquals(2, ((Greeting[]) back).length);
        assertTrue(Greeting.DECODED.get(), "control: the element constructor runs when admitted");
    }

    // ---- [M7] an unlisted serializer is admitted only as the very class, nested -------------

    private static ForeignSerializer foreign() {
        return new ForeignSerializer(new ProbeValue());
    }

    @Test
    void anUnlistedSerializerIsRefusedInAnObjectSlotNested() throws Exception {
        byte[] bytes = ObjectCodec.encodeNested(foreign(), "f", 0);
        assertFalse(ForeignSerializer.DECODE_CONSTRUCTED.get(), "encode must not trip the decode probe");
        Throwable t = assertThrows(Throwable.class,
                () -> ObjectCodec.decodeNested(bytes, Object.class, 0, null, ResolutionContext.NONE));
        assertTrue(messages(t).contains("is not admissible into a nested slot declared 'java.lang.Object'"),
                messages(t));
        assertFalse(ForeignSerializer.DECODE_CONSTRUCTED.get(), "the serializer's constructor must not have run");
    }

    @Test
    void controlARegisteredSerializerIsAdmittedInAnObjectSlotNested() throws Exception {
        byte[] bytes = ObjectCodec.encodeNested(foreign(), "f", 0);
        DerReplacerTestSupport.register(ProbeValue.class, ForeignSerializer.class);
        Object back = ObjectCodec.decodeNested(bytes, Object.class, 0, null, ResolutionContext.NONE);
        assertInstanceOf(ProbeValue.class, back);
        assertTrue(ForeignSerializer.DECODE_CONSTRUCTED.get(), "control: admitted, so constructed");
    }

    // ---- [M12, M23] a proxy carrier's inner record is read with the slot's type ------------

    private static DerProxySerializer carrierOver(Object inner, ClassLoader loader) throws Exception {
        MarshalledInstance svc = new DerMarshalledInstance(inner, Collections.emptyList(), false);
        return new DerProxySerializer(new DerProxyMarshalledInstanceTest.FixedHandler("bootstrap"), svc,
                Collections.emptyList(), loader, loader);
    }

    @Test
    void theDefaultProviderUnmarshalsTheCarriedRecordWithTheSlotsType() throws Exception {
        ClassLoader cl = getClass().getClassLoader();
        // the carried record is not a Greeter: the typed get refuses it before it is constructed
        Throwable t = assertThrows(Throwable.class,
                () -> ObjectCodec.resolveAs(carrierOver(new Greeting("inner"), cl), Greeter.class, "test"));
        assertTrue(messages(t).contains("DER proxy resolution failed"), messages(t));
        assertFalse(Greeting.DECODED.get(), "the carried record's constructor must not have run");
    }

    @Test
    void controlTheDefaultProviderConstructsTheCarriedRecordWhereNothingBoundsIt() throws Exception {
        ClassLoader cl = getClass().getClassLoader();
        Object back = ObjectCodec.resolveAs(carrierOver(new Greeting("inner"), cl), Object.class, "test");
        assertInstanceOf(Greeting.class, back);
        assertTrue(Greeting.DECODED.get(), "control: admitted as Object, so constructed");
    }

    @Test
    void aNestedCarrierIsResolvedWithItsSlotsType() throws Exception {
        ClassLoader cl = getClass().getClassLoader();
        byte[] bytes = ObjectCodec.encodeNested(carrierOver(new Greeting("inner"), cl), "c", 0);
        assertFalse(Greeting.DECODED.get(), "encode must not trip the decode probe");
        Throwable t = assertThrows(Throwable.class, () -> ObjectCodec.decodeNested(bytes, Greeter.class, 0,
                null, ResolutionContext.of(cl)));
        assertTrue(messages(t).contains("DER proxy resolution failed"), messages(t));
        assertFalse(Greeting.DECODED.get(), "the carried record's constructor must not have run");
    }

    @Test
    void controlANestedCarrierInAnObjectSlotConstructsTheCarriedRecord() throws Exception {
        ClassLoader cl = getClass().getClassLoader();
        byte[] bytes = ObjectCodec.encodeNested(carrierOver(new Greeting("inner"), cl), "c", 0);
        Object back = ObjectCodec.decodeNested(bytes, Object.class, 0, null, ResolutionContext.of(cl));
        assertInstanceOf(Greeting.class, back);
        assertTrue(Greeting.DECODED.get(), "control: admitted as Object, so constructed");
    }

    @Test
    void aNestedCarrierHandsTheProviderItsSlotsType() throws Exception {
        ClassLoader cl = getClass().getClassLoader();
        java.io.File svc = java.io.File.createTempFile("ProxyCodebaseSpi-", ".services");
        svc.deleteOnExit();
        java.nio.file.Files.write(svc.toPath(),
                (au.net.zeus.jgdms.der.marshal.CapturingProxyCodebaseProvider.class.getName() + "\n")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        java.net.URL svcUrl = svc.toURI().toURL();
        ClassLoader endpoint = new ClassLoader(cl) {
            @Override
            public java.util.Enumeration<java.net.URL> getResources(String name) throws IOException {
                if ("META-INF/services/net.jini.loader.ProxyCodebaseSpi".equals(name)) {
                    return java.util.Collections.enumeration(java.util.Collections.singletonList(svcUrl));
                }
                return super.getResources(name);
            }
        };
        Object real = Proxy.newProxyInstance(cl,
                new Class<?>[] {DerProxyMarshalledInstanceTest.Greeter.class},
                new DerProxyMarshalledInstanceTest.FixedHandler("nested"));
        byte[] bytes = ObjectCodec.encodeNested(carrierOver(real, cl), "c", 0);
        au.net.zeus.jgdms.der.marshal.CapturingProxyCodebaseProvider.lastResolveType = null;
        Object back = ObjectCodec.decodeNested(bytes, DerProxyMarshalledInstanceTest.Greeter.class, 0, null,
                ResolutionContext.of(endpoint));
        assertEquals("nested", ((DerProxyMarshalledInstanceTest.Greeter) back).greet());
        assertEquals(DerProxyMarshalledInstanceTest.Greeter.class,
                au.net.zeus.jgdms.der.marshal.CapturingProxyCodebaseProvider.lastResolveType,
                "a nested carrier must hand the provider its slot's type");
    }

    // ---- [M21] the PROXY permission gate runs before the proxy class is defined -------------

    /** Used by the gate tests only, so that no earlier test has defined a proxy class for it. */
    public interface GatedRefused {
    }

    /** Used by the gate control only. */
    public interface GatedAllowed {
    }

    /** The number in the name of a proxy class defined in a fresh loader: the JDK's global counter. */
    private static int proxyCounter() {
        ClassLoader fresh = new ClassLoader(ResolveAndCarrierBoundTest.class.getClassLoader()) { };
        Object probe = Proxy.newProxyInstance(fresh, new Class<?>[] {Runnable.class}, (p, m, a) -> null);
        String name = probe.getClass().getName();
        return Integer.parseInt(name.substring(name.lastIndexOf("$Proxy") + "$Proxy".length()));
    }

    @Test
    void aGateThatRefusesStopsTheProxyBeforeItsClassIsDefined() throws Exception {
        ClassLoader endpoint = new ClassLoader(getClass().getClassLoader()) { };
        List<Class<?>[]> seen = new java.util.ArrayList<>();
        int before = proxyCounter();
        SecurityException e = assertThrows(SecurityException.class, () -> ProxyWireSupport.resolveTolerant(
                new String[] {GatedRefused.class.getName()}, ResolutionContext.of(endpoint), Object.class,
                interfaces -> {
                    seen.add(interfaces);
                    throw new SecurityException("gate refused");
                }));
        int after = proxyCounter();
        assertEquals("gate refused", e.getMessage());
        assertEquals(1, seen.size(), "the gate is asked exactly once");
        org.junit.jupiter.api.Assertions.assertArrayEquals(new Class<?>[] {GatedRefused.class}, seen.get(0));
        assertEquals(before + 1, after, "no proxy class may have been defined between the two probes");
    }

    @Test
    void controlAGateThatAllowsLetsTheProxyClassBeDefined() throws Exception {
        ClassLoader endpoint = new ClassLoader(getClass().getClassLoader()) { };
        List<Class<?>[]> seen = new java.util.ArrayList<>();
        int before = proxyCounter();
        ProxyWireSupport.Resolved resolved = ProxyWireSupport.resolveTolerant(
                new String[] {GatedAllowed.class.getName()}, ResolutionContext.of(endpoint), Object.class,
                seen::add);
        int after = proxyCounter();
        assertEquals(1, seen.size());
        assertTrue(Proxy.isProxyClass(resolved.proxyClass));
        assertTrue(after >= before + 2, "control: a proxy class is defined when the gate allows");
    }
}
