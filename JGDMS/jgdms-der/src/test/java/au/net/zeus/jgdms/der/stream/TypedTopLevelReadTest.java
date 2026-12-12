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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import au.net.zeus.jgdms.der.getarg.ResolutionContext;
import au.net.zeus.jgdms.der.marshal.DerMarshalledInstance;
import au.net.zeus.jgdms.der.object.fixtures.ForeignSerializer;
import au.net.zeus.jgdms.der.object.fixtures.ProbeValue;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import au.net.zeus.jgdms.der.serial.DerReplacerTestSupport;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.DerThrowableForm;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A top-level read bounds every class the item names by the type the reader expects, before
 * that class is constructed; a read that expects no type refuses such an item
 * (RL-JGDMS-0311). Each refusal is proved by a constructor flag that stays unset.
 */
class TypedTopLevelReadTest {

    public interface Greeter {
        String greet();
    }

    /** A handler whose decode-side constructor records that it ran. */
    @AtomicSerial
    public static final class FlaggedHandler implements InvocationHandler {
        static final AtomicBoolean DECODED = new AtomicBoolean(false);

        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {new AtomicSerial.SerialForm("answer", String.class)};
        }

        public static void serialize(AtomicSerial.PutArg arg, FlaggedHandler h) throws IOException {
            arg.put("answer", h.answer);
            arg.writeArgs();
        }

        private final String answer;

        public FlaggedHandler(String answer) {
            this.answer = answer;
        }

        public FlaggedHandler(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            DECODED.set(true);
            this.answer = (String) arg.get("answer", null);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            return "greet".equals(method.getName()) ? answer : null;
        }
    }

    @BeforeEach
    void reset() {
        ForeignSerializer.DECODE_CONSTRUCTED.set(false);
        FlaggedHandler.DECODED.set(false);
        // ForeignSerializer stands for ProbeValue: an unregistered @Serializer is admitted only
        // where the reader expects that very class, so it is registered for these tests.
        DerReplacerTestSupport.register(ProbeValue.class, ForeignSerializer.class);
    }

    @AfterEach
    void unregister() {
        DerReplacerTestSupport.reset();
    }

    /** Collects every name a loader is asked for. */
    private static final class RecordingLoader extends ClassLoader {
        final List<String> asked = Collections.synchronizedList(new ArrayList<>());

        RecordingLoader(ClassLoader parent) {
            super(parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            asked.add(name);
            return super.loadClass(name, resolve);
        }
    }

    private static byte[] write(Object o) throws IOException {
        DerObjectStreamCodec c = new DerObjectStreamCodec();
        c.writeObject(o);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        c.drainTo(bos);
        return bos.toByteArray();
    }

    private static Object read(byte[] b, Class<?> expected) throws IOException, ClassNotFoundException {
        DerObjectStreamCodec c = new DerObjectStreamCodec();
        c.initReader(b);
        return c.readObject(expected);
    }

    private static DerMarshalInputStream publicStream(byte[] b) throws IOException {
        ClassLoader cl = TypedTopLevelReadTest.class.getClassLoader();
        return new DerMarshalInputStream(new ByteArrayInputStream(b), new ResolutionContext(cl, false, cl));
    }

    private static String messages(Throwable t) {
        StringBuilder sb = new StringBuilder();
        for (Throwable c = t; c != null; c = c.getCause()) {
            sb.append(c.getMessage()).append(" | ");
        }
        return sb.toString();
    }

    private static ForeignSerializer foreign() {
        ForeignSerializer f = new ForeignSerializer(new ProbeValue());
        assertFalse(ForeignSerializer.DECODE_CONSTRUCTED.get(), "the encode-side constructor must not set the flag");
        return f;
    }

    // ---- [1] record -------------------------------------------------------------------------

    @Test
    void aRecordTheExpectedTypeDoesNotAdmitIsRefusedBeforeItIsConstructed() throws Exception {
        byte[] bytes = write(foreign());
        IOException e = assertThrows(IOException.class, () -> read(bytes, String.class));
        assertTrue(messages(e).contains("is not admissible where the reader expects java.lang.String"), messages(e));
        assertFalse(ForeignSerializer.DECODE_CONSTRUCTED.get(), "the record's constructor must not have run");
    }

    @Test
    void aRecordIsReadWhereTheExpectedTypeAdmitsIt() throws Exception {
        // control: the same bytes, read as the type the serializer stands for
        assertInstanceOf(ProbeValue.class, read(write(foreign()), ProbeValue.class));
        assertTrue(ForeignSerializer.DECODE_CONSTRUCTED.get());
    }

    @Test
    void anUntypedReadRefusesARecordBeforeItsClassIsLoaded() throws Exception {
        byte[] bytes = write(foreign());
        // "before the class is loaded" is observed: the loader the read resolves against is asked
        // for every class name, and the record's class is never among them.
        RecordingLoader loader = new RecordingLoader(getClass().getClassLoader());
        IOException e = assertThrows(IOException.class, () -> {
            DerObjectStreamCodec c = new DerObjectStreamCodec();
            c.initReader(bytes, null, ResolutionContext.of(loader));
            c.readObject(null);
        });
        assertTrue(messages(e).contains("expects no particular type"), messages(e));
        assertTrue(messages(e).contains("refused before the class is loaded"), messages(e));
        assertFalse(ForeignSerializer.DECODE_CONSTRUCTED.get());
        assertFalse(loader.asked.contains(ForeignSerializer.class.getName()),
                "the record's class was requested from the loader: " + loader.asked);

        // control: a typed read through the same kind of loader does ask for that class
        RecordingLoader typedLoader = new RecordingLoader(getClass().getClassLoader());
        DerObjectStreamCodec typed = new DerObjectStreamCodec();
        typed.initReader(bytes, null, ResolutionContext.of(typedLoader));
        assertInstanceOf(ProbeValue.class, typed.readObject(ProbeValue.class));
        assertTrue(typedLoader.asked.contains(ForeignSerializer.class.getName()), typedLoader.asked.toString());
    }

    @Test
    void thePublicStreamsUntypedReadRefusesARecordAndItsTypedReadBoundsIt() throws Exception {
        byte[] bytes = write(foreign());
        assertThrows(IOException.class, () -> publicStream(bytes).readObject());
        assertThrows(IOException.class, () -> publicStream(bytes).readObject(String.class));
        assertFalse(ForeignSerializer.DECODE_CONSTRUCTED.get());
        assertInstanceOf(ProbeValue.class, publicStream(bytes).readObject(ProbeValue.class));
    }

    @Test
    void anUntypedReadStillReadsAStringAndBytes() throws Exception {
        assertInstanceOf(String.class, read(write("x"), null));
        assertInstanceOf(byte[].class, read(write(new byte[] {1}), null));
        assertInstanceOf(int[].class, read(write(new int[] {1}), null));
    }

    // ---- [9] record array -------------------------------------------------------------------

    @Test
    void aRecordArrayIsBoundedByTheExpectedComponentType() throws Exception {
        byte[] bytes = write(new ForeignSerializer[] {foreign()});
        IOException typed = assertThrows(IOException.class, () -> read(bytes, String[].class));
        assertTrue(messages(typed).contains("not assignable to the declared component type"), messages(typed));
        IOException notAnArray = assertThrows(IOException.class, () -> read(bytes, String.class));
        assertTrue(messages(notAnArray).contains("is not admissible where the reader expects java.lang.String"),
                messages(notAnArray));
        IOException untyped = assertThrows(IOException.class, () -> read(bytes, null));
        assertTrue(messages(untyped).contains("expects no particular type"), messages(untyped));
        assertFalse(ForeignSerializer.DECODE_CONSTRUCTED.get(), "no element may have been constructed");
    }

    // ---- [16] collection --------------------------------------------------------------------

    @Test
    void aCollectionIsRefusedUntypedAndWhereTheExpectedTypeCannotHoldIt() throws Exception {
        DerObjectStreamCodec w = new DerObjectStreamCodec();
        w.writeCollection(List.of(foreign()), "list:@AtomicSerial");
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        w.drainTo(bos);
        byte[] bytes = bos.toByteArray();
        IOException untyped = assertThrows(IOException.class, () -> read(bytes, null));
        assertTrue(messages(untyped).contains("expects no particular type"), messages(untyped));
        IOException wrongKind = assertThrows(IOException.class, () -> read(bytes, Map.class));
        assertTrue(messages(wrongKind).contains("shape is not admissible"), messages(wrongKind));
        assertFalse(ForeignSerializer.DECODE_CONSTRUCTED.get(), "no element may have been constructed");
    }

    // ---- [8] proxy --------------------------------------------------------------------------

    private static byte[] proxyBytes() throws IOException {
        Object proxy = Proxy.newProxyInstance(TypedTopLevelReadTest.class.getClassLoader(),
                new Class<?>[] {Greeter.class}, new FlaggedHandler("hello"));
        return write(proxy);
    }

    @Test
    void aProxyTheExpectedTypeDoesNotAdmitIsRefusedBeforeItsHandlerIsConstructed() throws Exception {
        byte[] bytes = proxyBytes();
        IOException typed = assertThrows(IOException.class, () -> read(bytes, Runnable.class));
        assertTrue(messages(typed).contains("is not admissible where java.lang.Runnable is expected"),
                messages(typed));
        IOException untyped = assertThrows(IOException.class, () -> read(bytes, null));
        assertTrue(messages(untyped).contains("expects no particular type"), messages(untyped));
        assertFalse(FlaggedHandler.DECODED.get(), "the handler's constructor must not have run");
    }

    @Test
    void aProxyIsReadWhereTheExpectedTypeAdmitsIt() throws Exception {
        Object back = read(proxyBytes(), Greeter.class);
        assertTrue(FlaggedHandler.DECODED.get());
        assertTrue("hello".equals(((Greeter) back).greet()));
    }

    // ---- MarshalledInstance root ------------------------------------------------------------

    @Test
    void aMarshalledInstanceRootIsBoundedByTheRequestedTypeBeforeItIsConstructed() throws Exception {
        ClassLoader cl = getClass().getClassLoader();
        DerMarshalledInstance mi = new DerMarshalledInstance(foreign(), Collections.emptyList(), false);
        IOException e = assertThrows(IOException.class,
                () -> mi.get(cl, false, cl, Collections.emptyList(), String.class));
        assertTrue(messages(e).contains("a MarshalledInstance root names class"), messages(e));
        assertFalse(ForeignSerializer.DECODE_CONSTRUCTED.get(), "the root's constructor must not have run");
        // control: the type the serializer stands for
        assertInstanceOf(ProbeValue.class, mi.get(cl, false, cl, Collections.emptyList(), ProbeValue.class));
    }

    // ---- fault ------------------------------------------------------------------------------

    @Test
    void theFaultReadTakesTheCarrierAndRefusesAnyOtherRecord() throws Exception {
        byte[] carrier = write(DerThrowableForm.capture(new IllegalStateException("x")));
        assertInstanceOf(DerThrowableForm.class, publicStream(carrier).readFault());

        byte[] other = write(foreign());
        IOException e = assertThrows(IOException.class, () -> publicStream(other).readFault());
        assertTrue(messages(e).contains("is not admissible where the reader expects java.lang.Throwable"),
                messages(e));
        assertFalse(ForeignSerializer.DECODE_CONSTRUCTED.get());
    }

    @Test
    void aTypedReadOfAThrowableDoesNotTakeTheCarrier() throws Exception {
        // only readFault() admits the carrier; the codec's own typed read (not the public stream's
        // post-check) must itself refuse it, with the gate's message
        byte[] carrier = write(DerThrowableForm.capture(new IllegalStateException("x")));
        IOException e = assertThrows(IOException.class, () -> read(carrier, Throwable.class));
        assertTrue(messages(e).contains("is not admissible where the reader expects java.lang.Throwable"),
                messages(e));
        // control: where the reader expects the carrier's own class, the same bytes are read
        assertInstanceOf(DerThrowableForm.class, read(carrier, DerThrowableForm.class));
    }
}
