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

package au.net.zeus.jgdms.der.stream;

import au.net.zeus.jgdms.der.DerException;
import au.net.zeus.jgdms.der.DerInputLimits;
import au.net.zeus.jgdms.der.DerWriter;
import au.net.zeus.jgdms.der.entry.EntryRepV2Codec;
import au.net.zeus.jgdms.der.getarg.DerFieldStore;
import au.net.zeus.jgdms.der.getarg.ResolutionContext;
import au.net.zeus.jgdms.der.object.ObjectCodec;
import au.net.zeus.jgdms.der.schema.SchemaChain;
import au.net.zeus.jgdms.der.schema.SchemaGenerator;
import org.apache.river.api.io.AtomicSerial;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Arrays of boxed values ({@code Integer[]} and its kin). Their wire type is
 * {@code array:nullable:} and the primitive name, so the receiver rebuilds the
 * array type that was sent, and an element may be null. The name says nothing
 * about Java, for the sake of other languages. A primitive array keeps its own
 * wire type.
 */
class BoxedArrayTest {

    /** One array of every boxed type, each holding a null. */
    private static Object[][] samples() {
        return new Object[][] {
            new Boolean[] { true, null, false },
            new Byte[] { Byte.MIN_VALUE, null, Byte.MAX_VALUE },
            new Short[] { Short.MIN_VALUE, null, Short.MAX_VALUE },
            new Integer[] { Integer.MIN_VALUE, null, Integer.MAX_VALUE },
            new Long[] { Long.MIN_VALUE, null, Long.MAX_VALUE },
            new Float[] { -1.5f, null, Float.NaN },
            new Double[] { -1.5, null, Double.NaN },
            new Character[] { 'a', null, 'z' },
        };
    }

    @AtomicSerial
    public static final class Holder {
        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {
                new AtomicSerial.SerialForm("booleans", Boolean[].class),
                new AtomicSerial.SerialForm("bytes", Byte[].class),
                new AtomicSerial.SerialForm("shorts", Short[].class),
                new AtomicSerial.SerialForm("ints", Integer[].class),
                new AtomicSerial.SerialForm("longs", Long[].class),
                new AtomicSerial.SerialForm("floats", Float[].class),
                new AtomicSerial.SerialForm("doubles", Double[].class),
                new AtomicSerial.SerialForm("chars", Character[].class),
                new AtomicSerial.SerialForm("series", List.class, Integer[].class),
            };
        }
        public static void serialize(AtomicSerial.PutArg arg, Holder h) throws IOException {
            arg.put("booleans", h.booleans);
            arg.put("bytes", h.bytes);
            arg.put("shorts", h.shorts);
            arg.put("ints", h.ints);
            arg.put("longs", h.longs);
            arg.put("floats", h.floats);
            arg.put("doubles", h.doubles);
            arg.put("chars", h.chars);
            arg.put("series", h.series);
            arg.writeArgs();
        }
        final Boolean[] booleans;
        final Byte[] bytes;
        final Short[] shorts;
        final Integer[] ints;
        final Long[] longs;
        final Float[] floats;
        final Double[] doubles;
        final Character[] chars;
        final List<Integer[]> series;

        Holder(Object[][] a, List<Integer[]> series) {
            booleans = a == null ? null : (Boolean[]) a[0];
            bytes = a == null ? null : (Byte[]) a[1];
            shorts = a == null ? null : (Short[]) a[2];
            ints = a == null ? null : (Integer[]) a[3];
            longs = a == null ? null : (Long[]) a[4];
            floats = a == null ? null : (Float[]) a[5];
            doubles = a == null ? null : (Double[]) a[6];
            chars = a == null ? null : (Character[]) a[7];
            this.series = series;
        }

        @SuppressWarnings("unchecked")
        public Holder(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            booleans = arg.get("booleans", null, Boolean[].class);
            bytes = arg.get("bytes", null, Byte[].class);
            shorts = arg.get("shorts", null, Short[].class);
            ints = arg.get("ints", null, Integer[].class);
            longs = arg.get("longs", null, Long[].class);
            floats = arg.get("floats", null, Float[].class);
            doubles = arg.get("doubles", null, Double[].class);
            chars = arg.get("chars", null, Character[].class);
            series = arg.get("series", null, List.class);
        }

        Object[][] arrays() {
            return new Object[][] { booleans, bytes, shorts, ints, longs, floats, doubles, chars };
        }
    }

    private static Holder roundTrip(Holder holder) throws Exception {
        SchemaChain.Result chain = SchemaGenerator.generateChain(Holder.class);
        byte[] encoded = ObjectCodec.encodeHierarchy(holder, chain);
        return ObjectCodec.decodeHierarchy(Holder.class, chain, encoded);
    }

    @Test
    void theWireTypeSaysWhetherAnArrayIsBoxed() throws Exception {
        String[] names = { "boolean", "byte", "short", "int", "long", "float", "double", "char" };
        Object[][] samples = samples();
        for (int i = 0; i < samples.length; i++) {
            assertEquals("array:nullable:" + names[i],
                    SchemaGenerator.toWireType(samples[i].getClass(), BoxedArrayTest.class));
        }
        assertEquals("array:int", SchemaGenerator.toWireType(int[].class, BoxedArrayTest.class));
        assertEquals("int", SchemaGenerator.toWireType(Integer.class, BoxedArrayTest.class));
    }

    @Test
    void fieldsRoundTripWithTheirNulls() throws Exception {
        Object[][] sent = samples();
        Object[][] received = roundTrip(new Holder(sent, null)).arrays();
        for (int i = 0; i < sent.length; i++) {
            assertEquals(sent[i].getClass(), received[i].getClass());
            assertArrayEquals(sent[i], received[i]);
        }
    }

    @Test
    void emptyAndNullStayDistinct() throws Exception {
        Object[][] empty = { new Boolean[0], new Byte[0], new Short[0], new Integer[0], new Long[0],
                new Float[0], new Double[0], new Character[0] };
        Object[][] received = roundTrip(new Holder(empty, null)).arrays();
        for (int i = 0; i < empty.length; i++) {
            assertEquals(empty[i].getClass(), received[i].getClass());
            assertEquals(0, received[i].length);
        }
        for (Object[] array : roundTrip(new Holder((Object[][]) null, null)).arrays()) {
            assertNull(array);
        }
    }

    @Test
    void arraysInsideACollectionRoundTrip() throws Exception {
        Holder decoded = roundTrip(new Holder((Object[][]) null,
                List.of(new Integer[] { 1, null }, new Integer[0])));
        assertArrayEquals(new Integer[] { 1, null }, decoded.series.get(0));
        assertArrayEquals(new Integer[0], decoded.series.get(1));
    }

    /** As a method argument or return value. */
    @Test
    void arraysSentOnAStreamArriveAsTheTypeSent() throws Exception {
        for (Object[] sent : samples()) {
            DerObjectStreamCodec out = new DerObjectStreamCodec();
            out.writeObject(sent);
            ByteArrayOutputStream wire = new ByteArrayOutputStream();
            out.drainTo(wire);
            DerObjectStreamCodec in = new DerObjectStreamCodec();
            in.initReader(wire.toByteArray());
            Object received = in.readObject();
            assertEquals(sent.getClass(), received.getClass());
            assertArrayEquals(sent, (Object[]) received);
        }
    }

    /**
     * A received stream is first checked whole, then decoded, and each step has its
     * own rule for a null element. Both must accept every boxed array.
     */
    @Test
    void theStreamCheckAcceptsWhatDecodingBuilds() throws Exception {
        Object[][] arrays = samples();
        DerObjectStreamCodec out = new DerObjectStreamCodec();
        for (Object[] array : arrays) {
            out.writeObject(array);
        }
        out.writeObject(new Holder(samples(), List.<Integer[]>of(new Integer[] { 1, null })));
        try (DerMarshalInputStream in = open(drain(out), DerStreamPolicy.BUILT_IN)) {
            for (Object[] array : arrays) {
                assertArrayEquals(array, (Object[]) in.readObject());
            }
            // Typed read: an untyped read refuses a record, because nothing would bound its class.
            Holder holder = in.readObject(Holder.class);
            Object[][] fields = holder.arrays();
            for (int i = 0; i < arrays.length; i++) {
                assertArrayEquals(arrays[i], fields[i]);
            }
            assertArrayEquals(new Integer[] { 1, null }, holder.series.get(0));
        }
    }

    /** Each element of a boxed array counts against the stream's element budget. */
    @Test
    void elementsCountAgainstTheElementBudget() throws Exception {
        DerObjectStreamCodec out = new DerObjectStreamCodec();
        out.writeObject(new Integer[] { 1, null, 3, 4 });
        out.writeObject(new Holder(new Object[][] {
                null, null, null, new Integer[] { 5, null }, null, null, null, null }, null));
        byte[] stream = drain(out);
        try (DerMarshalInputStream in = open(stream, DerStreamPolicy.BUILT_IN.withMaxElements(6))) {
            assertEquals(6, in.admissionTally().elements());
        }
        IOException refused = assertThrows(IOException.class,
                () -> open(stream, DerStreamPolicy.BUILT_IN.withMaxElements(5)));
        assertTrue(refused.toString().contains("maxElements (5)"), refused.toString());
    }

    private static byte[] drain(DerObjectStreamCodec out) throws IOException {
        ByteArrayOutputStream wire = new ByteArrayOutputStream();
        out.drainTo(wire);
        return wire.toByteArray();
    }

    private static DerMarshalInputStream open(byte[] stream, DerStreamPolicy policy) throws IOException {
        ClassLoader loader = BoxedArrayTest.class.getClassLoader();
        return new DerMarshalInputStream(new ByteArrayInputStream(stream),
                new ResolutionContext(loader, false, loader), DerInputLimits.DEFAULT, policy);
    }

    @Test
    void entryFieldValuesRoundTrip() throws Exception {
        for (Object[] sent : samples()) {
            byte[] slice = EntryRepV2Codec.encodeFieldSlice(sent).sliceBytes();
            Object received = EntryRepV2Codec.decodeFieldValue(slice, sent.getClass(), Map.of());
            assertArrayEquals(sent, (Object[]) received);
        }
    }

    @Test
    void refusesAnElementOfTheWrongKind() {
        assertThrows(DerException.class,
                () -> decodeElement("nullable:int", DerWriter.writeUtf8String("1")));
        assertThrows(DerException.class,
                () -> decodeElement("nullable:byte", DerWriter.writeInteger(128)));
        assertThrows(DerException.class,
                () -> decodeElement("nullable:char", DerWriter.writeInteger(0xD800)));
    }

    /** One spelling for each type: a Java class name is not another one. */
    @Test
    void refusesTheJavaClassNameAsAnElementType() {
        for (String name : new String[] { "java.lang.Integer", "java.lang.Float", "nullable:java.lang.String" }) {
            assertThrows(DerException.class,
                    () -> decodeElement(name, DerWriter.writeInteger(1)), name);
        }
    }

    private static Object decodeElement(String component, byte[] element) throws DerException {
        return DerFieldStore.decodePrimitiveArray(DerWriter.writeSequence(List.of(element)),
                "array:" + component, ResolutionContext.NONE);
    }
}
