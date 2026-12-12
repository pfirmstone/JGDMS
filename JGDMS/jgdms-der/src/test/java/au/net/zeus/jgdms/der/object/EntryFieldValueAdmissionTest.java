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
// Same package as DerProxySerializer so the test can build a carrier to put in an entry field slice.
package au.net.zeus.jgdms.der.object;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import au.net.zeus.jgdms.der.entry.EntryRepV2Codec;
import au.net.zeus.jgdms.der.object.DerProxyMarshalledInstanceTest.FixedHandler;
import au.net.zeus.jgdms.der.marshal.DerMarshalledInstance;
import au.net.zeus.jgdms.der.DerEncoder;
import au.net.zeus.jgdms.der.DerReader;
import au.net.zeus.jgdms.der.Tag;
import au.net.zeus.jgdms.der.stream.DerMarshalOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.PutArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;
import org.junit.jupiter.api.BeforeEach;
import java.util.HexFormat;
import java.util.Map;
import net.jini.core.constraint.Integrity;
import net.jini.core.constraint.InvocationConstraint;
import org.junit.jupiter.api.Test;

/**
 * CL-LATTICE-0039: {@code EntryRepV2Codec.decodeFieldValue} reads an {@code @AtomicSerial} field
 * value through {@code ObjectCodec.resolveAs} against the field's declared type, so a constraint
 * that resolves to its singleton still does, and refuses the proxy carrier by class name before
 * the carrier's class is loaded.
 */
class EntryFieldValueAdmissionTest {

    /** An interface a flagged record implements, to be a declared field type. */
    public interface Marker {}

    /** A constant to travel as an enum field value. */
    public enum Colour { RED, GREEN }

    /** An {@code @AtomicSerial} class whose constructor sets {@link #BUILT}: construction is observable. */
    @AtomicSerial
    public static final class Flagged implements Marker {
        static final AtomicBoolean BUILT = new AtomicBoolean(false);

        public static SerialForm[] serialForm() {
            return new SerialForm[] {new SerialForm("v", String.class)};
        }

        public static void serialize(PutArg arg, Flagged f) throws IOException {
            arg.put("v", f.v);
            arg.writeArgs();
        }

        final String v;

        public Flagged(String v) {
            this.v = v;
        }

        public Flagged(GetArg arg) throws IOException, ClassNotFoundException {
            this.v = arg.get("v", null, String.class);
            BUILT.set(true);
        }
    }

    @BeforeEach
    void reset() {
        Flagged.BUILT.set(false);
    }

    private static final Tag RECORD_ITEM = new Tag(Tag.CLASS_CONTEXT, true, 1);

    /** The object-stream item bytes of {@code o} exactly as the codec's self-describing form writes them. */
    private static byte[] objectStreamItem(Object o) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DerMarshalOutputStream out = DerMarshalOutputStream.recordLevelCapture(bos);
        out.writeObject(o);
        out.flush();
        return bos.toByteArray();
    }

    /** A slice with an EMPTY digest around {@code payload}: the self-describing form. */
    private static byte[] emptyDigestSlice(byte[] payload) {
        return DerEncoder.create()
                .begin(new Tag(Tag.CLASS_CONTEXT, true, 1)).octets(new byte[0]).octets(payload).end()
                .toByteArray();
    }

    private static Map<String, byte[]> tableOf(EntryRepV2Codec.Slice slice) {
        return Map.of(HexFormat.of().formatHex(slice.valueSchemaDigest()), slice.chainBytes());
    }

    @Test
    void aConstraintFieldResolvesToItsSingleton() throws Exception {
        EntryRepV2Codec.Slice slice = EntryRepV2Codec.encodeFieldSlice(Integrity.YES);
        assertTrue(slice.chainBytes() != null, "the fixture travels as an @AtomicSerial value");
        Object decoded = EntryRepV2Codec.decodeFieldValue(slice.sliceBytes(), InvocationConstraint.class,
                tableOf(slice));
        assertSame(Integrity.YES, decoded);
    }

    @Test
    void aSliceWhoseChainNamesTheProxyCarrierIsRefusedByName() throws Exception {
        FixedHandler handler = new FixedHandler("bootstrap");
        DerProxySerializer carrier = new DerProxySerializer(handler,
                new DerMarshalledInstance("inner", Collections.emptyList(), false),
                Collections.emptyList(), null, null);
        EntryRepV2Codec.Slice slice = EntryRepV2Codec.encodeFieldSlice(carrier);
        assertTrue(slice.chainBytes() != null, "the carrier travels as an @AtomicSerial value");
        IOException e = assertThrows(IOException.class, () -> EntryRepV2Codec.decodeFieldValue(
                slice.sliceBytes(), InvocationConstraint.class, tableOf(slice)));
        assertTrue(e.getMessage().contains("proxy carrier"), e.getMessage());
    }

    @Test
    void aRecordInTheSelfDescribingFormIsRefusedBeforeConstruction() throws Exception {
        byte[] payload = objectStreamItem(new Flagged("x"));
        assertFalse(Flagged.BUILT.get(), "encode must not trip the construction flag");
        assertEquals(RECORD_ITEM, new DerReader(payload).peekTag(), "the fixture is a [1] record item");
        byte[] slice = emptyDigestSlice(payload);
        IOException e = assertThrows(IOException.class,
                () -> EntryRepV2Codec.decodeFieldValue(slice, Object.class, Collections.emptyMap()));
        assertTrue(e.getMessage().contains("self-describing form"), e.getMessage());
        assertFalse(Flagged.BUILT.get(), "the record must not have been constructed");
    }

    @Test
    void aRecordInTheSelfDescribingFormIsRefusedInAnInterfaceTypedField() throws Exception {
        byte[] slice = emptyDigestSlice(objectStreamItem(new Flagged("x")));
        IOException e = assertThrows(IOException.class,
                () -> EntryRepV2Codec.decodeFieldValue(slice, Marker.class, Collections.emptyMap()));
        assertTrue(e.getMessage().contains("self-describing form"), e.getMessage());
        assertFalse(Flagged.BUILT.get(), "the record must not have been constructed");
    }

    @Test
    void aProxyCarrierRecordInTheSelfDescribingFormIsRefusedBeforeConstruction() throws Exception {
        DerProxySerializer carrier = new DerProxySerializer(new FixedHandler("bootstrap"),
                new DerMarshalledInstance("inner", Collections.emptyList(), false),
                Collections.emptyList(), null, null);
        byte[] payload = objectStreamItem(carrier);
        assertEquals(RECORD_ITEM, new DerReader(payload).peekTag(), "the carrier is a [1] record item");
        byte[] slice = emptyDigestSlice(payload);
        IOException e = assertThrows(IOException.class,
                () -> EntryRepV2Codec.decodeFieldValue(slice, Object.class, Collections.emptyMap()));
        assertTrue(e.getMessage().contains("self-describing form"), e.getMessage());
    }

    @Test
    void controlAStringInTheEmptyDigestFormStillDecodes() throws Exception {
        EntryRepV2Codec.Slice slice = EntryRepV2Codec.encodeFieldSlice("hello");
        assertEquals(0, slice.valueSchemaDigest().length, "a String travels with an empty digest");
        assertEquals("hello", EntryRepV2Codec.decodeFieldValue(slice.sliceBytes(), Object.class,
                Collections.emptyMap()));
    }

    @Test
    void controlAnEnumConstantInTheEmptyDigestFormStillDecodes() throws Exception {
        EntryRepV2Codec.Slice slice = EntryRepV2Codec.encodeFieldSlice(Colour.GREEN);
        assertEquals(0, slice.valueSchemaDigest().length, "an enum travels with an empty digest");
        assertSame(Colour.GREEN, EntryRepV2Codec.decodeFieldValue(slice.sliceBytes(), Colour.class,
                Collections.emptyMap()));
    }

    @Test
    void theCarrierIsRefusedWhateverTheFieldIsDeclared() throws Exception {
        DerProxySerializer carrier = new DerProxySerializer(new FixedHandler("bootstrap"),
                new DerMarshalledInstance("inner", Collections.emptyList(), false),
                Collections.emptyList(), null, null);
        EntryRepV2Codec.Slice slice = EntryRepV2Codec.encodeFieldSlice(carrier);
        for (Class<?> declared : new Class<?>[] {Object.class, null}) {
            IOException e = assertThrows(IOException.class, () -> EntryRepV2Codec.decodeFieldValue(
                    slice.sliceBytes(), declared, tableOf(slice)), String.valueOf(declared));
            assertTrue(e.getMessage().contains("proxy carrier"), e.getMessage());
        }
    }
}
