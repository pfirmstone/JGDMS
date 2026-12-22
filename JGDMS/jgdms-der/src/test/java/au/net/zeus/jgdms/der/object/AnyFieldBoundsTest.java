/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package au.net.zeus.jgdms.der.object;

import au.net.zeus.jgdms.der.DerException;
import au.net.zeus.jgdms.der.DerReader;
import au.net.zeus.jgdms.der.DerWriter;
import au.net.zeus.jgdms.der.Tag;
import au.net.zeus.jgdms.der.getarg.ResolutionContext;
import au.net.zeus.jgdms.der.object.fixtures.AnyFieldRecord;
import au.net.zeus.jgdms.der.object.fixtures.Greeter;
import au.net.zeus.jgdms.der.object.fixtures.GreeterHandler;
import au.net.zeus.jgdms.der.object.fixtures.NestedValue;
import au.net.zeus.jgdms.der.object.fixtures.OuterWithNested;
import au.net.zeus.jgdms.der.object.fixtures.Status;
import au.net.zeus.jgdms.der.schema.AtomicSerialFieldDef;
import au.net.zeus.jgdms.der.schema.AtomicSerialSchemaRecord;
import au.net.zeus.jgdms.der.schema.SchemaChain;
import au.net.zeus.jgdms.der.schema.SchemaGenerator;
import org.apache.river.api.io.AtomicSerial;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The bounds a field-position {@code Any} value is held to when it is decoded late, from the raw
 * bytes {@code DerFieldStore} kept: the declared type of the receiving field, the cumulative
 * nesting depth of the record being built, the element cap and the single-TLV rule.
 *
 * <p>The transmitted schema chooses every wire type, so a peer may send {@code any} for a field
 * the receiver declares narrowly. Each refusal here has a control beside it that decodes, so a
 * refusal cannot come from the test's own framing.
 */
class AnyFieldBoundsTest {

    /** A record no narrowly typed field of these fixtures declares; counts its reconstructions. */
    @AtomicSerial
    public static final class Witness {
        static final AtomicInteger BUILT = new AtomicInteger();

        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] { new AtomicSerial.SerialForm("n", int.class) };
        }

        public static void serialize(AtomicSerial.PutArg arg, Witness w) throws IOException {
            arg.put("n", w.n);
            arg.writeArgs();
        }

        private final int n;

        public Witness(int n) {
            this.n = n;
        }

        public Witness(AtomicSerial.GetArg arg) throws IOException {
            BUILT.incrementAndGet();
            n = arg.get("n", 0);
        }
    }

    private static final Tag ANY_RECORD = new Tag(Tag.CLASS_CONTEXT, true, AnyCodec.TAG_ATOMIC);
    private static final Tag ANY_LIST = new Tag(Tag.CLASS_CONTEXT, true, AnyCodec.TAG_ORDERED_COLL);

    @BeforeEach
    void reset() {
        Witness.BUILT.set(0);
    }

    /** Decodes an {@code OuterWithNested} whose {@code inner} field is sent as {@code innerWireType}. */
    private static OuterWithNested decodeOuter(String innerWireType, byte[] innerTlv) throws Exception {
        AtomicSerialSchemaRecord schema = new AtomicSerialSchemaRecord(
                OuterWithNested.class.getName(), (byte[]) null,
                List.of(new AtomicSerialFieldDef("tag", "java.lang.String"),
                        new AtomicSerialFieldDef("inner", innerWireType)));
        byte[] payload = DerWriter.writeSequence(List.of(DerWriter.writeUtf8String("t"), innerTlv));
        return ObjectCodec.decode(OuterWithNested.class, schema, payload);
    }

    /** Decodes an {@code AnyFieldRecord} whose one field is the given {@code AnyElement} TLV. */
    private static Object decodeOpenSlot(byte[] anyTlv) throws Exception {
        return ObjectCodec.decode(AnyFieldRecord.class, SchemaGenerator.generate(AnyFieldRecord.class),
                DerWriter.writeSequence(List.of(anyTlv))).getValue();
    }

    private static boolean chainContains(Throwable t, String needle) {
        for (Throwable c = t; c != null; c = c.getCause() == c ? null : c.getCause()) {
            if (c.getMessage() != null && c.getMessage().contains(needle)) {
                return true;
            }
        }
        return false;
    }

    @Test
    void aRecordSentAsAnyIsBoundedByTheDeclaredTypeOfTheField() throws Exception {
        byte[] foreign = AnyCodec.encode(new Witness(1), "inner", 0);

        // controls: the same bytes decode in an open slot, and the framing decodes the declared class
        assertTrue(decodeOpenSlot(foreign) instanceof Witness);
        assertEquals(1, Witness.BUILT.get());
        assertEquals(new NestedValue(5, "five"), decodeOuter("@AtomicSerial",
                ObjectCodec.encodeNested(new NestedValue(5, "five"), "inner", 0)).getInner());

        Witness.BUILT.set(0);
        assertThrows(IOException.class, () -> decodeOuter("any", foreign));
        assertEquals(0, Witness.BUILT.get(), "refused before the foreign class is constructed");
    }

    /**
     * {@code depth} records, each held in the {@code Object} field of the one outside it, the
     * innermost holding {@code leafAny}. Built by hand, so it can exceed what the encoder writes.
     */
    private static byte[] recordsNestedInOpenSlots(int depth, byte[] leafAny) throws Exception {
        DerReader one = new DerReader(ObjectCodec.encodeNested(new AnyFieldRecord("x"), "value", 0))
                .readSequence();
        byte[] chain = one.readOctetString();
        byte[] any = leafAny;
        for (int i = 0; i < depth; i++) {
            byte[] hierarchy = DerWriter.writeSequence(List.of(DerWriter.writeSequence(List.of(any))));
            byte[] record = DerWriter.writeSequence(
                    List.of(DerWriter.writeOctetString(chain), DerWriter.writeOctetString(hierarchy)));
            any = DerWriter.writeTlv(ANY_RECORD, record);
        }
        return any;
    }

    @Test
    void recordsNestedThroughObjectFieldsShareOneDepthBudget() throws Exception {
        // control: the hand-built framing is what the decoder reads
        byte[] leaf = AnyCodec.encode("leaf", "value", 0);
        Object two = decodeOpenSlot(recordsNestedInOpenSlots(2, leaf));
        assertEquals("leaf", ((AnyFieldRecord) ((AnyFieldRecord) two).getValue()).getValue());

        for (int depth : new int[] { ObjectCodec.MAX_NESTING + 40, 1500 }) {
            byte[] deep = recordsNestedInOpenSlots(depth, leaf);
            IOException e = assertThrows(IOException.class, () -> decodeOpenSlot(deep),
                    () -> new StringBuilder("depth ").append(depth).toString());
            assertTrue(chainContains(e, "MAX_NESTING"), e::toString);
        }
    }

    /**
     * The encoder refuses exactly what the decoder refuses. {@code deepest} is the most records that
     * fit between the outermost record and the leaf: each costs two of {@code MAX_NESTING} (16), and
     * the leaf itself costs none (a scalar), one (a collection or an enum constant), two (a record)
     * or three (a proxy and its handler). A leaf that costs an odd number is put inside a list as
     * well, so that it is tried with the budget exactly spent: an enum constant or a proxy charged
     * one level too many would still fit on its own.
     *
     * <p>A record inside a list or a map is tried too. The collection's own level is charged by a
     * different line of the encoder than the record's, and the leaves named so far do not see that
     * line: with the collection level dropped from the encoder (measured 2026-12-23, delta review
     * mutant DV2), an empty list, a list of an enum constant and a list of a proxy are all still
     * refused one record too deep, while a list of a record is written and then refused by the
     * decoder.
     *
     * <p>So are two values that are not what their class suggests: a {@code URI}, which travels as
     * the record of its serializer, and an enum constant with a body, whose class is not itself an
     * enum class.
     */
    @Test
    void theEncoderWritesToTheSameDepthTheDecoderReads() throws Exception {
        Object greeter = Proxy.newProxyInstance(Greeter.class.getClassLoader(),
                new Class<?>[] { Greeter.class }, new GreeterHandler("hi"));
        assertDepthLimit("leaf", 8, v -> assertEquals("leaf", v));
        assertDepthLimit(List.of(), 7, v -> assertEquals(0, ((List<?>) v).size()));
        assertDepthLimit(Status.ACTIVE, 7, v -> assertEquals(Status.ACTIVE, v));
        assertDepthLimit(List.of(Status.ACTIVE), 7, v -> assertEquals(Status.ACTIVE, ((List<?>) v).get(0)));
        assertDepthLimit(new NestedValue(5, "five"), 7, v -> assertEquals(new NestedValue(5, "five"), v));
        assertDepthLimit(greeter, 6, v -> assertEquals("hi: x", ((Greeter) v).greet("x")));
        assertDepthLimit(List.of(greeter), 6,
                v -> assertEquals("hi: x", ((Greeter) ((List<?>) v).get(0)).greet("x")));
        assertDepthLimit(List.of(new NestedValue(5, "five")), 6,
                v -> assertEquals(new NestedValue(5, "five"), ((List<?>) v).get(0)));
        assertDepthLimit(Map.of("k", new NestedValue(5, "five")), 6,
                v -> assertEquals(new NestedValue(5, "five"), ((Map<?, ?>) v).get("k")));
        assertDepthLimit(List.of(URI.create("http://x/")), 6,
                v -> assertEquals(URI.create("http://x/"), ((List<?>) v).get(0)));
        assertDepthLimit(List.of(Bodied.ONE), 7, v -> assertEquals(Bodied.ONE, ((List<?>) v).get(0)));
    }

    /** A constant with a body is an instance of an anonymous subclass of its enum. */
    public enum Bodied {
        ONE { }
    }

    private interface LeafCheck {
        void check(Object decodedLeaf) throws Exception;
    }

    private static void assertDepthLimit(Object leaf, int deepest, LeafCheck expected) throws Exception {
        String what = new StringBuilder("leaf ").append(leaf.getClass().getSimpleName()).toString();
        SchemaChain.Result chain = SchemaGenerator.generateChain(AnyFieldRecord.class);
        AnyFieldRecord record = new AnyFieldRecord(leaf);
        for (int i = 0; i < deepest; i++) {
            record = new AnyFieldRecord(record);
        }
        Object v = ObjectCodec.decodeHierarchy(AnyFieldRecord.class, chain,
                ObjectCodec.encodeHierarchy(record, chain)).getValue();
        for (int i = 0; i < deepest; i++) {
            v = ((AnyFieldRecord) v).getValue();
        }
        expected.check(v);

        AnyFieldRecord oneTooMany = new AnyFieldRecord(record);
        DerException encode = assertThrows(DerException.class,
                () -> ObjectCodec.encodeHierarchy(oneTooMany, chain), what);
        assertTrue(chainContains(encode, "MAX_NESTING"), encode::toString);

        // the decoder's own limit, from bytes the encoder is not asked to write
        byte[] leafAny = AnyCodec.encode(leaf, "value", 0);
        decodeOpenSlot(recordsNestedInOpenSlots(deepest, leafAny));
        byte[] over = recordsNestedInOpenSlots(deepest + 1, leafAny);
        IOException decode = assertThrows(IOException.class, () -> decodeOpenSlot(over), what);
        assertTrue(chainContains(decode, "MAX_NESTING"), decode::toString);
    }

    private static byte[] anyListOfInts(int count) throws Exception {
        List<byte[]> elements = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            elements.add(AnyCodec.encode(Integer.valueOf(i), "value", 0));
        }
        return DerWriter.writeTlv(ANY_LIST, DerWriter.writeSequence(elements));
    }

    @Test
    void anAnyCollectionInAFieldIsHeldToTheElementCap() throws Exception {
        assertEquals(ObjectCodec.MAX_COLLECTION,
                ((List<?>) decodeOpenSlot(anyListOfInts(ObjectCodec.MAX_COLLECTION))).size());
        byte[] over = anyListOfInts(ObjectCodec.MAX_COLLECTION + 1);
        IOException e = assertThrows(IOException.class, () -> decodeOpenSlot(over));
        assertTrue(chainContains(e, "maxCollection"), e::toString);
    }

    @Test
    void aSecondTlvInsideTheRecordWrapperIsRefused() throws Exception {
        byte[] record = ObjectCodec.encodeNested(new AnyFieldRecord("x"), "value", 0);
        // control: the wrapper with the record alone decodes
        assertEquals("x", ((AnyFieldRecord) decodeOpenSlot(DerWriter.writeTlv(ANY_RECORD, record))).getValue());

        byte[] two = new byte[record.length + 2];
        System.arraycopy(record, 0, two, 0, record.length);
        two[record.length] = 0x05; // a DER NULL after the record
        IOException e = assertThrows(IOException.class,
                () -> decodeOpenSlot(DerWriter.writeTlv(ANY_RECORD, two)));
        assertTrue(chainContains(e, "trailing"), e::toString);
    }

    /** Defines its own copy of one class, so that where a class was loaded from shows. */
    private static final class OwnCopyLoader extends ClassLoader {
        private final String own;

        OwnCopyLoader(Class<?> own) {
            super(own.getClassLoader());
            this.own = own.getName();
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!own.equals(name)) {
                return super.loadClass(name, resolve);
            }
            Class<?> copy = findLoadedClass(name);
            if (copy != null) {
                return copy;
            }
            String file = new StringBuilder(name.replace('.', '/')).append(".class").toString();
            try (InputStream in = getParent().getResourceAsStream(file)) {
                byte[] b = in.readAllBytes();
                return defineClass(name, b, 0, b.length);
            } catch (IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }
    }

    /** The late decode resolves class names against the endpoint's loader, not the system loader. */
    @Test
    void aRecordInAnObjectFieldIsLoadedThroughTheResolutionContext() throws Exception {
        ClassLoader endpoint = new OwnCopyLoader(NestedValue.class);
        SchemaChain.Result chain = SchemaGenerator.generateChain(AnyFieldRecord.class);
        byte[] bytes = ObjectCodec.encodeHierarchy(new AnyFieldRecord(new NestedValue(5, "five")), chain);

        Object held = ObjectCodec.decodeHierarchy(AnyFieldRecord.class, chain, bytes, null,
                new ResolutionContext(endpoint, false, endpoint)).getValue();

        assertEquals(NestedValue.class.getName(), held.getClass().getName());
        assertSame(endpoint, held.getClass().getClassLoader());
    }
}
