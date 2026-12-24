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

package au.net.zeus.jgdms.der.entry;

import au.net.zeus.jgdms.der.DerEncoder;
import au.net.zeus.jgdms.der.Tag;
import au.net.zeus.jgdms.der.object.ObjectCodec;
import au.net.zeus.jgdms.der.schema.SchemaChain;
import au.net.zeus.jgdms.der.schema.SchemaGenerator;
import au.net.zeus.jgdms.der.stream.DerMarshalOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import net.jini.core.entry.Entry;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.PutArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * What a space entry's field value may hold where entries are concerned
 * (Entry record appendix, A.4.2 and A.9 item 12). An {@code @AtomicSerial}
 * class that implements {@code Entry}, and an array of them, is an ordinary
 * value. A {@code @SerialEntry} entry is not, on encode or on decode. Runtime
 * tier: fast.
 */
public class EntryRepV2AtomicEntryValueTest {

    /** An entry with a schema of its own; not a {@code @SerialEntry} level. */
    @AtomicSerial
    public static class AtomicEntry implements Entry {
        public final String text;

        public static SerialForm[] serialForm() {
            return new SerialForm[]{new SerialForm("text", String.class)};
        }

        public static void serialize(PutArg arg, AtomicEntry n) throws IOException {
            arg.put("text", n.text);
            arg.writeArgs();
        }

        public AtomicEntry(String text) {
            this.text = text;
        }

        public AtomicEntry(GetArg arg) throws IOException, ClassNotFoundException {
            this(arg.get("text", null, String.class));
        }
    }

    private static final Tag VALUE = new Tag(Tag.CLASS_CONTEXT, true, 1);

    private static Object roundTrip(Object value) throws Exception {
        EntryRepV2Codec.Slice slice = EntryRepV2Codec.encodeFieldSlice(value);
        Map<String, byte[]> table = new HashMap<>();
        if (slice.chainBytes() != null) {
            table.put(hex(slice.valueSchemaDigest()), slice.chainBytes());
        }
        return EntryRepV2Codec.decodeFieldValue(slice.sliceBytes(), Object.class, table);
    }

    private static String hex(byte[] bytes) {
        StringBuilder hex = new StringBuilder();
        for (byte b : bytes) hex.append(String.format("%02x", b));
        return hex.toString();
    }

    @Test
    public void atomicSerialEntriesAndArraysOfThemTravel() throws Exception {
        assertEquals("a", ((AtomicEntry) roundTrip(new AtomicEntry("a"))).text);
        AtomicEntry[] typed = (AtomicEntry[]) roundTrip(
                new AtomicEntry[]{new AtomicEntry("b"), null});
        assertEquals("b", typed[0].text);
        Entry[] mixed = (Entry[]) roundTrip(new Entry[]{new AtomicEntry("c")});
        assertEquals("c", ((AtomicEntry) mixed[0]).text);
    }

    /** value [1] { empty digest, item }: encode refuses the empty array, so decode must. */
    @Test
    public void forgedSliceHoldingAnEmptySerialEntryArrayIsRefused() throws Exception {
        ByteArrayOutputStream item = new ByteArrayOutputStream();
        DerMarshalOutputStream out = DerMarshalOutputStream.recordLevelCapture(item);
        out.writeObject(new EntryRepV2EntryValueTest.Note[0]);
        out.flush();
        byte[] slice = DerEncoder.create().begin(VALUE)
                .octets(new byte[0]).octets(item.toByteArray())
                .end().toByteArray();
        assertThrows(IOException.class,
                () -> EntryRepV2Codec.encodeFieldSlice(new EntryRepV2EntryValueTest.Note[0]));
        assertThrows(IOException.class,
                () -> EntryRepV2Codec.decodeFieldValue(slice, Object.class, new HashMap<>()));
    }

    /** value [1] { 32-byte digest, hierarchy payload } with the chain in the schema table. */
    @Test
    public void forgedSchemaSeparatedSliceHoldingASerialEntryBuildsNothing() throws Exception {
        SchemaChain.Result chain =
                SchemaGenerator.generateChain(EntryRepV2EntryValueTest.Note.class);
        byte[] payload = ObjectCodec.encodeHierarchy(
                new EntryRepV2EntryValueTest.Note("n"), chain);
        byte[] digest = chain.leafDigest();
        byte[] slice = DerEncoder.create().begin(VALUE)
                .octets(digest).octets(payload)
                .end().toByteArray();
        Map<String, byte[]> table = new HashMap<>();
        table.put(hex(digest),
                SchemaGenerator.generateChainBytes(EntryRepV2EntryValueTest.Note.class));
        EntryRepV2EntryValueTest.noteBuiltByDecoder = false;
        assertThrows(IOException.class,
                () -> EntryRepV2Codec.decodeFieldValue(slice, Object.class, table));
        assertFalse(EntryRepV2EntryValueTest.noteBuiltByDecoder,
                "a space-entry slice built a lookup entry");
    }
}
