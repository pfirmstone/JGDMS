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
import au.net.zeus.jgdms.der.inspect.EndpointLocator;
import au.net.zeus.jgdms.der.object.fixtures.AnyFieldRecord;
import au.net.zeus.jgdms.der.schema.AtomicSerialFieldDef;
import au.net.zeus.jgdms.der.schema.AtomicSerialSchemaRecord;
import au.net.zeus.jgdms.der.schema.SchemaGenerator;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.Replace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.io.IOException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A null {@code Any} value has one encoding, the bare DER NULL. A NULL inside the {@code [20]}
 * record wrapper is refused: read as null it is a second encoding of the same value, and the
 * strictly ascending check of a {@code set:} or {@code map:} compares encodings, so it would let
 * a set hold null twice and a map hold the null key twice.
 *
 * <p>The bytes are written by hand from X.690 and the {@code Any} tag registry; the encoder writes
 * none of the refused forms. Each refusal has a control beside it that decodes.
 */
class AnyNullHasOneEncodingTest {

    /** A record with no serial fields. */
    @AtomicSerial
    public static final class Stateless {
        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[0];
        }

        public static void serialize(AtomicSerial.PutArg arg, Stateless s) throws IOException {
            arg.writeArgs();
        }

        Stateless() {
        }

        public Stateless(AtomicSerial.GetArg arg) {
        }
    }

    /** Holds a {@link Stateless} in a field of that type. */
    @AtomicSerial
    public static final class Typed {
        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] { new AtomicSerial.SerialForm("value", Stateless.class) };
        }

        public static void serialize(AtomicSerial.PutArg arg, Typed t) throws IOException {
            arg.put("value", t.value);
            arg.writeArgs();
        }

        private final Stateless value;

        Typed(Stateless value) {
            this.value = value;
        }

        public Typed(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            value = arg.get("value", null, Stateless.class);
        }
    }

    /** Not {@code @AtomicSerial}, and its replacement is null. */
    static final class Vanishing implements Runnable, Replace {
        @Override
        public Object writeReplace() {
            return null;
        }

        @Override
        public void run() {
        }
    }

    /** Holds a {@link Vanishing} in a field typed as an interface, which travels as a nested record. */
    @AtomicSerial
    public static final class Slot {
        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] { new AtomicSerial.SerialForm("value", Runnable.class) };
        }

        public static void serialize(AtomicSerial.PutArg arg, Slot s) throws IOException {
            arg.put("value", s.value);
            arg.writeArgs();
        }

        private final Runnable value;

        Slot(Runnable value) {
            this.value = value;
        }

        public Slot(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            value = arg.get("value", null, Runnable.class);
        }
    }

    private static byte[] hex(String octets) {
        return HexFormat.ofDelimiter(" ").parseHex(octets);
    }

    /** Walks, with the class-free locator, a nested record whose one field is sent as {@code wireType}. */
    private static void locate(String wireType, String fieldOctets) throws IOException {
        AtomicSerialSchemaRecord schema = new AtomicSerialSchemaRecord(AnyFieldRecord.class.getName(),
                (byte[]) null, List.of(new AtomicSerialFieldDef("value", wireType)));
        byte[] payload = DerWriter.writeSequence(List.of(DerWriter.writeSequence(List.of(hex(fieldOctets)))));
        byte[] record = DerWriter.writeSequence(List.of(
                DerWriter.writeOctetString(schema.encode()), DerWriter.writeOctetString(payload)));
        new EndpointLocator().locateNestedField(record, 0, record.length, "$");
    }

    private static void assertLocatorRefuses(String because, String wireType, String fieldOctets) {
        DerException e = assertThrows(DerException.class, () -> locate(wireType, fieldOctets));
        assertTrue(e.getMessage().contains(because), e::getMessage);
    }

    /** Decodes an {@code AnyFieldRecord} whose one field is sent as {@code wireType}. */
    private static Object decode(String wireType, String fieldOctets) throws Exception {
        AtomicSerialSchemaRecord schema = new AtomicSerialSchemaRecord(AnyFieldRecord.class.getName(),
                (byte[]) null, List.of(new AtomicSerialFieldDef("value", wireType)));
        return ObjectCodec.decode(AnyFieldRecord.class, schema,
                DerWriter.writeSequence(List.of(hex(fieldOctets)))).getValue();
    }

    private static void assertRefused(String wireType, String fieldOctets) {
        IOException e = assertThrows(IOException.class, () -> decode(wireType, fieldOctets));
        boolean named = false;
        for (Throwable c = e; c != null && !named; c = c.getCause() == c ? null : c.getCause()) {
            named = c.getMessage() != null && c.getMessage().contains("must not wrap NULL");
        }
        assertTrue(named, e::toString);
    }

    /** The {@code [20]} wrapper never holds NULL for want of state: a record with no fields is still a SEQUENCE. */
    @Test
    void aStatelessRecordIsASequenceUnderAnyAndInATypedField() throws Exception {
        AtomicSerialSchemaRecord typedSchema = SchemaGenerator.generate(Typed.class);
        byte[] typed = ObjectCodec.encode(new Typed(new Stateless()), Typed.class, typedSchema);
        DerReader fields = new DerReader(typed).readSequence();
        int start = fields.position();
        byte[] record = Arrays.copyOfRange(typed, start, fields.skipTlv());
        assertEquals(0x30, record[0]);

        AtomicSerialSchemaRecord anySchema = SchemaGenerator.generate(AnyFieldRecord.class);
        byte[] any = ObjectCodec.encode(new AnyFieldRecord(new Stateless()), AnyFieldRecord.class, anySchema);
        assertArrayEquals(DerWriter.writeSequence(List.of(
                DerWriter.writeTlv(new Tag(Tag.CLASS_CONTEXT, true, 20), record))), any);

        assertInstanceOf(Stateless.class, ObjectCodec.decode(Typed.class, typedSchema, typed).value);
        assertInstanceOf(Stateless.class, ObjectCodec.decode(AnyFieldRecord.class, anySchema, any).getValue());
    }

    /** NULL in a field typed as a record class still means a null field. */
    @Test
    void aNullInATypedRecordFieldReadsNull() throws Exception {
        AtomicSerialSchemaRecord schema = SchemaGenerator.generate(Typed.class);
        byte[] encoded = ObjectCodec.encode(new Typed((Stateless) null), Typed.class, schema);
        assertArrayEquals(hex("30 02 05 00"), encoded);
        assertNull(ObjectCodec.decode(Typed.class, schema, encoded).value);
    }

    @Test
    void aNullInAnObjectFieldIsTheBareNull() throws Exception {
        assertNull(decode("any", "05 00"));
        // [20] EXPLICIT { NULL }
        assertRefused("any", "B4 02 05 00");
    }

    @Test
    void aSetCannotHoldNullTwice() throws Exception {
        // controls: SET OF { NULL } and SET OF { NULL, [3] 1 }
        assertEquals(1, ((Set<?>) decode("set:any", "31 02 05 00")).size());
        assertEquals(2, ((Set<?>) decode("set:any", "31 05 05 00 83 01 01")).size());
        // SET OF { NULL, [20] { NULL } }: ascending octets, one value twice
        assertRefused("set:any", "31 06 05 00 B4 02 05 00");
    }

    @Test
    void aMapCannotHoldTheNullKeyTwice() throws Exception {
        // control: SET OF { SEQUENCE { NULL, [3] 1 } }
        assertEquals(1, ((Map<?, ?>) decode("map:{any}{any}", "31 07 30 05 05 00 83 01 01")).size());
        // SET OF { SEQUENCE { NULL, [3] 1 }, SEQUENCE { [20] { NULL }, [3] 2 } }: keys ascending
        assertRefused("map:{any}{any}", "31 10 30 05 05 00 83 01 01 30 07 B4 02 05 00 83 01 02");
    }

    /** {@code EndpointLocator} is the third reader of {@code any}: it refuses the same form. */
    @Test
    void theLocatorRefusesAWrappedNull() throws Exception {
        locate("any", "05 00");
        locate("set:any", "31 05 05 00 83 01 01");
        String wrapped = "must not wrap NULL";
        assertLocatorRefuses(wrapped, "any", "B4 02 05 00");
        assertLocatorRefuses(wrapped, "set:any", "31 06 05 00 B4 02 05 00");
        assertLocatorRefuses(wrapped, "map:{any}{any}", "31 10 30 05 05 00 83 01 01 30 07 B4 02 05 00 83 01 02");
        // its other checks are as before: null twice in the one form, and a non-minimal INTEGER
        assertLocatorRefuses("octet order", "set:any", "31 04 05 00 05 00");
        assertLocatorRefuses("Non-canonical INTEGER", "any", "83 02 00 01");
    }

    /**
     * {@code [30]} and {@code [31]} never hold NULL either. In a field typed as a collection NULL is a null collection, so
     * reading the wrapped value as that would give null a second form again.
     */
    @Test
    void aCollectionWrapperNeverHoldsNull() {
        for (String wrapped : new String[] { "BE 02 05 00", "BF 1F 02 05 00" }) {
            IOException e = assertThrows(IOException.class, () -> decode("any", wrapped), wrapped);
            assertTrue(e.getMessage().contains("inner tag must be"), e::toString);
            assertLocatorRefuses("Any collection", "any", wrapped);
        }
        // as set elements, after the bare NULL
        assertThrows(IOException.class, () -> decode("set:any", "31 06 05 00 BE 02 05 00"));
        assertThrows(IOException.class, () -> decode("set:any", "31 07 05 00 BF 1F 02 05 00"));
    }

    /** Written as NULL it would be {@code [20] { NULL }} at an {@code any} position, and a silent null in a typed field. */
    @Test
    void aWriteReplaceThatGivesNullIsRefusedOnEncode() throws Exception {
        AtomicSerialSchemaRecord anySchema = SchemaGenerator.generate(AnyFieldRecord.class);
        assertRefusedOnEncode(() ->
                ObjectCodec.encode(new AnyFieldRecord(new Vanishing()), AnyFieldRecord.class, anySchema));
        AtomicSerialSchemaRecord typedSchema = SchemaGenerator.generate(Slot.class);
        assertRefusedOnEncode(() -> ObjectCodec.encode(new Slot(new Vanishing()), Slot.class, typedSchema));
    }

    private static void assertRefusedOnEncode(Executable encode) {
        DerException e = assertThrows(DerException.class, encode);
        assertTrue(e.getMessage().contains(Vanishing.class.getName()) && e.getMessage().contains("gave null"),
                e::getMessage);
    }
}
