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
package au.net.zeus.jgdms.der.entry;

import au.net.zeus.jgdms.der.DerEncoder;
import au.net.zeus.jgdms.der.Tag;
import au.net.zeus.jgdms.der.stream.DerMarshalOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.HashMap;
import net.jini.core.entry.Entry;
import net.jini.core.entry.EntryWireField;
import net.jini.core.entry.GetEntryArg;
import net.jini.core.entry.PutEntryArg;
import net.jini.core.entry.SerialEntry;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.PutArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A space entry's field value never holds a {@code @SerialEntry} entry (Entry
 * record appendix, A.4.2 and A.9 item 12). Runtime tier: fast.
 */
public class EntryRepV2EntryValueTest {

    static volatile boolean noteBuiltByDecoder;

    @SerialEntry
    public static class Note implements Entry {
        public String text;

        public static EntryWireField[] entryForm() {
            return new EntryWireField[]{new EntryWireField("text", String.class)};
        }

        public static void serialize(PutEntryArg a, Note n) throws IOException {
            a.put("text", n.text);
            a.writeArgs();
        }

        public Note() {}

        public Note(String text) {
            this.text = text;
        }

        public Note(GetEntryArg a) throws IOException {
            text = a.get("text", null, String.class);
            noteBuiltByDecoder = true;
        }
    }

    @AtomicSerial
    public static class Holder {
        public final Note note;

        public static SerialForm[] serialForm() {
            return new SerialForm[]{new SerialForm("note", Note.class)};
        }

        public static void serialize(PutArg arg, Holder h) throws IOException {
            arg.put("note", h.note);
            arg.writeArgs();
        }

        public Holder(Note note) {
            this.note = note;
        }

        public Holder(GetArg arg) throws IOException, ClassNotFoundException {
            this(arg.get("note", null, Note.class));
        }
    }

    @Test
    public void entriesAndEntryArraysAreRefusedAsFieldValues() throws Exception {
        assertNotNull(EntryRepV2Codec.encodeFieldSlice("control"));
        assertThrows(IOException.class,
                () -> EntryRepV2Codec.encodeFieldSlice(new Note("n")));
        assertThrows(IOException.class,
                () -> EntryRepV2Codec.encodeFieldSlice(new Note[]{new Note("n")}));
        assertThrows(IOException.class,
                () -> EntryRepV2Codec.encodeFieldSlice(new Note[0]));
        assertThrows(IOException.class,
                () -> EntryRepV2Codec.encodeFieldSlice(new Entry[]{new Note("n")}));
    }

    @Test
    public void entryInsideAValueIsRefused() throws Exception {
        assertNotNull(EntryRepV2Codec.encodeFieldSlice(new Holder((Note) null)));
        assertThrows(IOException.class,
                () -> EntryRepV2Codec.encodeFieldSlice(new Holder(new Note("n"))));
    }

    @Test
    public void forgedSliceHoldingAnEntryBuildsNothing() throws Exception {
        ByteArrayOutputStream item = new ByteArrayOutputStream();
        DerMarshalOutputStream out = DerMarshalOutputStream.recordLevelCapture(item);
        out.writeObject(new Note("n"));
        out.flush();
        // value [1] { valueSchemaDigest (empty), payload }
        byte[] slice = DerEncoder.create()
                .begin(new Tag(Tag.CLASS_CONTEXT, true, 1))
                .octets(new byte[0]).octets(item.toByteArray())
                .end().toByteArray();
        noteBuiltByDecoder = false;
        assertThrows(IOException.class,
                () -> EntryRepV2Codec.decodeFieldValue(slice, Object.class, new HashMap<>()));
        assertFalse(noteBuiltByDecoder, "a space-entry slice built a lookup entry");
    }
}
