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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import au.net.zeus.jgdms.der.getarg.CollectionWireTypes;
import au.net.zeus.jgdms.der.getarg.ResolutionContext;
import au.net.zeus.jgdms.der.schema.AtomicSerialFieldDef;
import au.net.zeus.jgdms.der.schema.AtomicSerialSchemaRecord;
import au.net.zeus.jgdms.der.schema.SchemaChain;
import au.net.zeus.jgdms.der.schema.SchemaGenerator;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.PutArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * CL-LATTICE-0040: a {@code java.lang.Class} value, or an array or a collection of them, is
 * admitted only where the receiver's own wire type for that position is exactly the same. An
 * open slot ({@code Object}) refuses a wire type that carries Class values at any depth. The
 * decoder would load every class the peer names, so each refusal asserts that the endpoint's
 * class loader was never asked for the named class; each control, with the receiver declaring
 * Class, shows the same loader IS asked for the same bytes.
 *
 * <p>The sender is a holder that declares Class; the bytes are what it writes. The receiver is
 * another holder, and the chain decoded with is the sender's schema under the receiver's class
 * name, as a peer's schema would be.
 */
class ClassValueAdmissionTest {

    /** The class every test sends the name of. */
    public static final class Named {
    }

    /** A loader that records every name it is asked for. */
    private static final class RecordingLoader extends ClassLoader {
        final List<String> asked = Collections.synchronizedList(new ArrayList<>());

        RecordingLoader() {
            super(ClassValueAdmissionTest.class.getClassLoader());
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            asked.add(name);
            return super.loadClass(name, resolve);
        }

        boolean wasAskedForNamed() {
            synchronized (asked) {
                return asked.contains(Named.class.getName());
            }
        }
    }

    private RecordingLoader loader;

    @BeforeEach
    void freshLoader() {
        loader = new RecordingLoader();
    }

    // ---- senders ----------------------------------------------------------------------------

    @AtomicSerial
    public static final class ClassHolder {
        public static SerialForm[] serialForm() {
            return new SerialForm[] {new SerialForm("v", Class.class)};
        }

        public static void serialize(PutArg arg, ClassHolder h) throws IOException {
            arg.put("v", h.v);
            arg.writeArgs();
        }

        final Class<?> v;

        public ClassHolder(Class<?> v) {
            this.v = v;
        }

        public ClassHolder(GetArg arg) throws IOException, ClassNotFoundException {
            this.v = arg.get("v", null, Class.class);
        }
    }

    @AtomicSerial
    public static final class ClassArrayHolder {
        public static SerialForm[] serialForm() {
            return new SerialForm[] {new SerialForm("v", Class[].class)};
        }

        public static void serialize(PutArg arg, ClassArrayHolder h) throws IOException {
            arg.put("v", h.v);
            arg.writeArgs();
        }

        final Class<?>[] v;

        public ClassArrayHolder(Class<?>[] v) {
            this.v = v;
        }

        public ClassArrayHolder(GetArg arg) throws IOException, ClassNotFoundException {
            this.v = arg.get("v", null, Class[].class);
        }
    }

    @AtomicSerial
    public static final class ClassListHolder {
        public static SerialForm[] serialForm() {
            return new SerialForm[] {new SerialForm("v", List.class, Class.class)};
        }

        public static void serialize(PutArg arg, ClassListHolder h) throws IOException {
            arg.put("v", h.v);
            arg.writeArgs();
        }

        final List<?> v;

        public ClassListHolder(List<?> v) {
            this.v = v;
        }

        public ClassListHolder(GetArg arg) throws IOException, ClassNotFoundException {
            this.v = arg.get("v", Collections.emptyList(), List.class);
        }
    }

    @AtomicSerial
    public static final class ClassValueMapHolder {
        public static SerialForm[] serialForm() {
            return new SerialForm[] {new SerialForm("v", Map.class, String.class, Class.class)};
        }

        public static void serialize(PutArg arg, ClassValueMapHolder h) throws IOException {
            arg.put("v", h.v);
            arg.writeArgs();
        }

        final Map<?, ?> v;

        public ClassValueMapHolder(Map<?, ?> v) {
            this.v = v;
        }

        public ClassValueMapHolder(GetArg arg) throws IOException, ClassNotFoundException {
            this.v = arg.get("v", Collections.emptyMap(), Map.class);
        }
    }

    @AtomicSerial
    public static final class ClassKeyMapHolder {
        public static SerialForm[] serialForm() {
            return new SerialForm[] {new SerialForm("v", Map.class, Class.class, String.class)};
        }

        public static void serialize(PutArg arg, ClassKeyMapHolder h) throws IOException {
            arg.put("v", h.v);
            arg.writeArgs();
        }

        final Map<?, ?> v;

        public ClassKeyMapHolder(Map<?, ?> v) {
            this.v = v;
        }

        public ClassKeyMapHolder(GetArg arg) throws IOException, ClassNotFoundException {
            this.v = arg.get("v", Collections.emptyMap(), Map.class);
        }
    }

    @AtomicSerial
    public static final class StringMapHolder {
        public static SerialForm[] serialForm() {
            return new SerialForm[] {new SerialForm("v", Map.class, String.class, String.class)};
        }

        public static void serialize(PutArg arg, StringMapHolder h) throws IOException {
            arg.put("v", h.v);
            arg.writeArgs();
        }

        final Map<?, ?> v;

        public StringMapHolder(Map<?, ?> v) {
            this.v = v;
        }

        public StringMapHolder(GetArg arg) throws IOException, ClassNotFoundException {
            this.v = arg.get("v", Collections.emptyMap(), Map.class);
        }
    }

    // ---- receivers that declare something other than Class ----------------------------------

    @AtomicSerial
    public static final class ObjectHolder {
        public static SerialForm[] serialForm() {
            return new SerialForm[] {new SerialForm("v", Object.class)};
        }

        public static void serialize(PutArg arg, ObjectHolder h) throws IOException {
            arg.put("v", h.v);
            arg.writeArgs();
        }

        final Object v;

        public ObjectHolder(Object v) {
            this.v = v;
        }

        public ObjectHolder(GetArg arg) throws IOException, ClassNotFoundException {
            this.v = arg.get("v", null);
        }
    }

    @AtomicSerial
    public static final class ObjectListHolder {
        public static SerialForm[] serialForm() {
            return new SerialForm[] {new SerialForm("v", List.class, Object.class)};
        }

        public static void serialize(PutArg arg, ObjectListHolder h) throws IOException {
            arg.put("v", h.v);
            arg.writeArgs();
        }

        final List<?> v;

        public ObjectListHolder(List<?> v) {
            this.v = v;
        }

        public ObjectListHolder(GetArg arg) throws IOException, ClassNotFoundException {
            this.v = arg.get("v", Collections.emptyList(), List.class);
        }
    }

    // ---- helpers ----------------------------------------------------------------------------

    private static String describe(Throwable t) {
        StringBuilder sb = new StringBuilder();
        for (Throwable c = t; c != null; c = c.getCause()) {
            sb.append(c.getClass().getName()).append(": ").append(c.getMessage()).append(" | ");
        }
        return sb.toString();
    }

    /** The sender's own bytes, under the sender's own honest chain. */
    private static byte[] bytesOf(Object sender) throws Exception {
        return ObjectCodec.encodeHierarchy(sender, SchemaGenerator.generateChain(sender.getClass()));
    }

    /** The sender's wire type for its one parameter {@code v}. */
    private static String wireTypeOf(Class<?> sender) throws Exception {
        return SchemaGenerator.generateChain(sender).chain().get(0).fields().get(0).wireType();
    }

    /** The receiver's class name carrying the sender's wire type for {@code v}. */
    private static SchemaChain.Result senderSchemaForReceiver(Class<?> receiver, String sentWireType)
            throws Exception {
        AtomicSerialSchemaRecord hostile = new AtomicSerialSchemaRecord(receiver.getName(),
                List.of(new AtomicSerialFieldDef("v", sentWireType)));
        return SchemaChain.linkAndGetLeafDigest(List.of(hostile));
    }

    private <T> T decode(Class<T> receiver, SchemaChain.Result chain, byte[] bytes) throws Exception {
        return ObjectCodec.decodeHierarchy(receiver, chain, bytes, null, ResolutionContext.of(loader));
    }

    private void assertRefused(Class<?> receiver, Class<?> sender, Object senderValue) throws Exception {
        byte[] bytes = bytesOf(senderValue);
        SchemaChain.Result chain = senderSchemaForReceiver(receiver, wireTypeOf(sender));
        assertFalse(loader.wasAskedForNamed(), "encode must not load the named class through the endpoint loader");
        Throwable t = assertThrows(Throwable.class, () -> decode(receiver, chain, bytes),
                receiver.getSimpleName() + " receiving " + wireTypeOf(sender));
        assertTrue(describe(t).contains("the transmitted schema declares")
                && describe(t).contains("parameter 'v'") && describe(t).contains("java.lang.Class'"), describe(t));
        assertFalse(describe(t).contains("cannot be derived"),
                "refused by the comparison, not because the receiver's own type was underivable: " + describe(t));
        assertFalse(loader.wasAskedForNamed(),
                "the endpoint loader was asked for the class the peer named; asked=" + loader.asked);
    }

    // ---- Class into an open slot ------------------------------------------------------------

    @Test
    void aClassValueIsRefusedWhereTheReceiverDeclaresObject() throws Exception {
        assertRefused(ObjectHolder.class, ClassHolder.class, new ClassHolder(Named.class));
    }

    @Test
    void controlAClassValueIsLoadedWhereTheReceiverDeclaresClass() throws Exception {
        byte[] bytes = bytesOf(new ClassHolder(Named.class));
        ClassHolder back = decode(ClassHolder.class, SchemaGenerator.generateChain(ClassHolder.class), bytes);
        assertEquals(Named.class, back.v);
        assertTrue(loader.wasAskedForNamed(), "control: the endpoint loader is asked when Class is declared");
    }

    // ---- Class[] into an open slot ----------------------------------------------------------

    @Test
    void aClassArrayIsRefusedWhereTheReceiverDeclaresObject() throws Exception {
        assertRefused(ObjectHolder.class, ClassArrayHolder.class, new ClassArrayHolder(new Class<?>[] {Named.class}));
    }

    @Test
    void controlAClassArrayIsLoadedWhereTheReceiverDeclaresClassArray() throws Exception {
        byte[] bytes = bytesOf(new ClassArrayHolder(new Class<?>[] {Named.class}));
        ClassArrayHolder back = decode(ClassArrayHolder.class,
                SchemaGenerator.generateChain(ClassArrayHolder.class), bytes);
        assertArrayEquals(new Class<?>[] {Named.class}, back.v);
        assertTrue(loader.wasAskedForNamed(), "control: the endpoint loader is asked when Class[] is declared");
    }

    // ---- list:java.lang.Class into Object and into List<Object> -----------------------------

    @Test
    void aListOfClassesIsRefusedWhereTheReceiverDeclaresObject() throws Exception {
        assertRefused(ObjectHolder.class, ClassListHolder.class, new ClassListHolder(List.of(Named.class)));
    }

    @Test
    void aListOfClassesIsRefusedWhereTheReceiverDeclaresAListOfObject() throws Exception {
        assertRefused(ObjectListHolder.class, ClassListHolder.class, new ClassListHolder(List.of(Named.class)));
    }

    @Test
    void controlAListOfClassesIsLoadedWhereTheReceiverDeclaresAListOfClass() throws Exception {
        byte[] bytes = bytesOf(new ClassListHolder(List.of(Named.class)));
        ClassListHolder back = decode(ClassListHolder.class,
                SchemaGenerator.generateChain(ClassListHolder.class), bytes);
        assertEquals(List.of(Named.class), back.v);
        assertTrue(loader.wasAskedForNamed(), "control: the endpoint loader is asked when List<Class> is declared");
    }

    // ---- a map that carries Class as its value or its key, into an open slot ----------------

    private void assertMapRefused(Class<?> sender, Object senderValue, String expectedToken) throws Exception {
        assertEquals(expectedToken, wireTypeOf(sender));
        byte[] bytes = bytesOf(senderValue);
        SchemaChain.Result chain = senderSchemaForReceiver(ObjectHolder.class, expectedToken);
        Throwable t = assertThrows(Throwable.class, () -> decode(ObjectHolder.class, chain, bytes), expectedToken);
        assertTrue(describe(t).contains("the transmitted schema declares")
                && describe(t).contains("parameter 'v'") && describe(t).contains(expectedToken), describe(t));
        assertFalse(describe(t).contains("cannot be derived"), describe(t));
        assertFalse(loader.wasAskedForNamed(),
                "the endpoint loader was asked for the class the peer named; asked=" + loader.asked);
    }

    @Test
    void aMapWithClassValuesIsRefusedWhereTheReceiverDeclaresObject() throws Exception {
        assertMapRefused(ClassValueMapHolder.class,
                new ClassValueMapHolder(Map.of("k", Named.class)), "map:{java.lang.String}{java.lang.Class}");
    }

    @Test
    void aMapWithClassKeysIsRefusedWhereTheReceiverDeclaresObject() throws Exception {
        assertMapRefused(ClassKeyMapHolder.class,
                new ClassKeyMapHolder(Map.of(Named.class, "v")), "map:{java.lang.Class}{java.lang.String}");
    }

    @Test
    void controlAMapOfStringsIsReadWhereTheReceiverDeclaresObject() throws Exception {
        String token = "map:{java.lang.String}{java.lang.String}";
        assertEquals(token, wireTypeOf(StringMapHolder.class));
        byte[] bytes = bytesOf(new StringMapHolder(Map.of("k", Named.class.getName())));
        ObjectHolder back = decode(ObjectHolder.class, senderSchemaForReceiver(ObjectHolder.class, token), bytes);
        assertEquals(Map.of("k", Named.class.getName()), back.v);
        assertFalse(loader.wasAskedForNamed(), "a String is a name, not a class: nothing is loaded");
    }

    // ---- ParameterAdmission.mentionsClassValue, directly ------------------------------------

    @Test
    void mentionsClassValueFindsClassInAnyLeafPosition() {
        for (String t : new String[] {"java.lang.Class", "array:java.lang.Class", "list:java.lang.Class",
                "map:{java.lang.String}{java.lang.Class}", "map:{java.lang.Class}{int}",
                "map:{java.lang.String}{list:array:java.lang.Class}"}) {
            assertTrue(ParameterAdmission.mentionsClassValue(t), t);
        }
    }

    @Test
    void mentionsClassValueIgnoresOtherTypes() {
        for (String t : new String[] {"java.lang.String", "list:java.lang.String", "map:{java.lang.String}{int}",
                "list:java.lang.ClassLoader", "list:xjava.lang.Class"}) {
            assertFalse(ParameterAdmission.mentionsClassValue(t), t);
        }
    }

    /** The receiver's own wire types are what the sender's are compared with: pin them. */
    @Test
    void theFixturesDeclareTheWireTypesTheTestsRelyOn() throws Exception {
        assertEquals("java.lang.Class", wireTypeOf(ClassHolder.class));
        assertEquals("array:java.lang.Class", wireTypeOf(ClassArrayHolder.class));
        assertEquals(CollectionWireTypes.listToken("java.lang.Class"), wireTypeOf(ClassListHolder.class));
        // the receivers that declare Object have no derivable wire type (the generator refuses
        // an Object parameter); ParameterAdmission treats their slot as open
        assertThrows(au.net.zeus.jgdms.der.DerException.class, () -> wireTypeOf(ObjectHolder.class));
    }
}
