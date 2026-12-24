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
import au.net.zeus.jgdms.der.getarg.ResolutionContext;
import au.net.zeus.jgdms.der.object.EntryRecordCodecTest.Base;
import au.net.zeus.jgdms.der.object.EntryRecordCodecTest.Sub;
import au.net.zeus.jgdms.der.schema.AtomicSerialFieldDef;
import au.net.zeus.jgdms.der.schema.AtomicSerialSchemaRecord;
import au.net.zeus.jgdms.der.schema.SchemaChain;
import au.net.zeus.jgdms.der.schema.SchemaGenerator;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.jini.core.entry.Entry;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A declared field travels only in its own class's record (JGDMS-STD-006
 * sec.3.10, board guidance G1; from the second-round review, 2026-12-23). The
 * encoder writes each wire field in the SEQUENCE of the class whose
 * {@code entryForm()} declares it. A decoder that also accepts the field in
 * another class's SEQUENCE, or a chain that leaves a class out and carries its
 * fields elsewhere, accepts bytes no encoder writes. This is not a canonical
 * form: decode accepts some other forms of the same entry. Runtime tier: fast.
 */
public class EntryRecordCanonicalFormTest {

    private static final ResolutionContext HERE =
            ResolutionContext.of(EntryRecordCanonicalFormTest.class.getClassLoader());

    /** The child TLVs of one SEQUENCE TLV, each as its own byte array. */
    private static List<byte[]> children(byte[] sequenceTlv) throws DerException {
        DerReader outer = new DerReader(sequenceTlv);
        DerReader.TlvHeader header = outer.readTlvHeader();
        byte[] content = outer.readRawContent(header.contentLength());
        List<byte[]> out = new ArrayList<>();
        DerReader r = new DerReader(content);
        while (r.hasMore()) {
            int start = r.position();
            r.skipTlv();
            out.add(Arrays.copyOfRange(content, start, r.position()));
        }
        return out;
    }

    private static AtomicSerialSchemaRecord record(Class<?> named,
                                                   List<AtomicSerialFieldDef> fields) {
        return new AtomicSerialSchemaRecord(named.getName(), (byte[]) null, fields);
    }

    private static SchemaChain.Result chainOf(AtomicSerialSchemaRecord... leafFirst)
            throws DerException {
        return SchemaChain.linkAndGetLeafDigest(new ArrayList<>(Arrays.asList(leafFirst)));
    }

    private static Object decode(SchemaChain.Result chain, byte[] payload) throws Exception {
        return ObjectCodec.decodeHierarchy(Entry.class, chain, payload, null, HERE);
    }

    @Test
    public void fieldCarriedInAnotherLevelsRecordIsRefused() throws Exception {
        SchemaChain.Result real = SchemaGenerator.generateChain(Sub.class);
        byte[] payload = ObjectCodec.encodeHierarchy(new Sub("n", 3, "x"), real);
        List<byte[]> levels = children(payload);           // Base's SEQUENCE, then Sub's
        List<byte[]> baseFields = children(levels.get(0)); // name, count
        List<byte[]> subFields = children(levels.get(1));  // extra

        // Control: the pieces put back as the encoder wrote them are the encoder's bytes,
        // and they decode.
        byte[] rebuilt = DerWriter.writeSequence(List.of(
                DerWriter.writeSequence(baseFields), DerWriter.writeSequence(subFields)));
        assertArrayEquals(payload, rebuilt, "control: the split and rebuild is exact");
        assertTrue(decode(real, payload) instanceof Sub, "control: the encoder's record decodes");

        // Forgery: Sub's record carries all three fields, Base's record carries none.
        List<AtomicSerialFieldDef> all = new ArrayList<>(real.chain().get(0).fields());
        all.addAll(real.chain().get(1).fields());
        SchemaChain.Result forged = chainOf(record(Sub.class, all), record(Base.class, List.of()));
        List<byte[]> allFields = new ArrayList<>(subFields);
        allFields.addAll(baseFields);
        byte[] forgedPayload = DerWriter.writeSequence(List.of(
                DerWriter.writeSequence(List.<byte[]>of()), DerWriter.writeSequence(allFields)));

        assertThrows(IOException.class, () -> decode(forged, forgedPayload),
                "a second byte form of the same Sub value was accepted");
    }

    @Test
    public void chainThatLeavesOutALevelButCarriesItsFieldsIsRefused() throws Exception {
        SchemaChain.Result real = SchemaGenerator.generateChain(Sub.class);
        byte[] payload = ObjectCodec.encodeHierarchy(new Sub("n", 3, "x"), real);
        List<byte[]> levels = children(payload);
        List<byte[]> allFields = new ArrayList<>(children(levels.get(1)));
        allFields.addAll(children(levels.get(0)));

        // Forgery: one record, naming Sub, carrying Base's fields as well; no Base record.
        List<AtomicSerialFieldDef> all = new ArrayList<>(real.chain().get(0).fields());
        all.addAll(real.chain().get(1).fields());
        SchemaChain.Result forged = chainOf(record(Sub.class, all));
        byte[] forgedPayload = DerWriter.writeSequence(List.of(DerWriter.writeSequence(allFields)));

        assertThrows(IOException.class, () -> decode(forged, forgedPayload),
                "a one-record form of a two-level entry was accepted");
    }

    /** What stays accepted: a record that lacks a level, and so lacks that level's fields. */
    @Test
    public void control_recordWithoutALevelStillDecodesWithThatLevelDefaulted() throws Exception {
        SchemaChain.Result real = SchemaGenerator.generateChain(Sub.class);
        byte[] payload = ObjectCodec.encodeHierarchy(new Sub("n", 3, "x"), real);
        List<byte[]> subFields = children(children(payload).get(1));
        SchemaChain.Result leafOnly = chainOf(record(Sub.class, real.chain().get(0).fields()));
        byte[] leafOnlyPayload =
                DerWriter.writeSequence(List.of(DerWriter.writeSequence(subFields)));
        Sub back = (Sub) decode(leafOnly, leafOnlyPayload);
        assertArrayEquals(new Object[]{null, null, "x"},
                new Object[]{back.name, back.count, back.extra});
    }
}
