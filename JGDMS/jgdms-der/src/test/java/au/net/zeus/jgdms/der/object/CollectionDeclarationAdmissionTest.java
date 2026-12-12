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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import au.net.zeus.jgdms.der.schema.AtomicSerialFieldDef;
import au.net.zeus.jgdms.der.schema.AtomicSerialSchemaRecord;
import au.net.zeus.jgdms.der.schema.SchemaChain;
import au.net.zeus.jgdms.der.schema.SchemaGenerator;
import java.io.IOException;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.PutArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * CL-LATTICE-0042: a parameter the receiver declares exactly {@code java.util.Collection} names
 * no kind and admits a set, a list or a bag; a parameter declared {@code List} or {@code Set}
 * still refuses another kind; the element type is compared in every case. The sender's bytes are
 * what the sender's own holder writes, decoded under the sender's schema carrying the receiver's
 * class name (the way {@code WireRetypedFieldAdmissionTest} presents a peer's schema). Each
 * refusal asserts the message and that no element was constructed.
 */
class CollectionDeclarationAdmissionTest {

    /** The element both sides agree on; flagged so that a construction is observable. */
    @AtomicSerial
    public static final class Elem {
        static final AtomicBoolean DECODED = new AtomicBoolean(false);

        public static SerialForm[] serialForm() {
            return new SerialForm[] {new SerialForm("text", String.class)};
        }

        public static void serialize(PutArg arg, Elem e) throws IOException {
            arg.put("text", e.text);
            arg.writeArgs();
        }

        final String text;

        public Elem(String text) {
            this.text = text;
        }

        public Elem(GetArg arg) throws IOException, ClassNotFoundException {
            DECODED.set(true);
            this.text = (String) arg.get("text", null);
        }
    }

    /** An element class unrelated to {@link Elem}, also flagged. */
    @AtomicSerial
    public static final class OtherElem {
        static final AtomicBoolean DECODED = new AtomicBoolean(false);

        public static SerialForm[] serialForm() {
            return new SerialForm[] {new SerialForm("text", String.class)};
        }

        public static void serialize(PutArg arg, OtherElem e) throws IOException {
            arg.put("text", e.text);
            arg.writeArgs();
        }

        final String text;

        public OtherElem(String text) {
            this.text = text;
        }

        public OtherElem(GetArg arg) throws IOException, ClassNotFoundException {
            DECODED.set(true);
            this.text = (String) arg.get("text", null);
        }
    }

    @AtomicSerial
    public static final class ListOfElem {
        public static SerialForm[] serialForm() {
            return new SerialForm[] {new SerialForm("items", List.class, Elem.class)};
        }

        public static void serialize(PutArg arg, ListOfElem h) throws IOException {
            arg.put("items", h.items);
            arg.writeArgs();
        }

        final List<?> items;

        public ListOfElem(List<?> items) {
            this.items = items;
        }

        public ListOfElem(GetArg arg) throws IOException, ClassNotFoundException {
            this.items = arg.get("items", Collections.emptyList(), List.class);
        }
    }

    @AtomicSerial
    public static final class SetOfElem {
        public static SerialForm[] serialForm() {
            return new SerialForm[] {new SerialForm("items", Set.class, Elem.class)};
        }

        public static void serialize(PutArg arg, SetOfElem h) throws IOException {
            arg.put("items", h.items);
            arg.writeArgs();
        }

        final Set<?> items;

        public SetOfElem(Set<?> items) {
            this.items = items;
        }

        public SetOfElem(GetArg arg) throws IOException, ClassNotFoundException {
            this.items = arg.get("items", Collections.emptySet(), Set.class);
        }
    }

    @AtomicSerial
    public static final class CollectionOfElem {
        public static SerialForm[] serialForm() {
            return new SerialForm[] {new SerialForm("items", Collection.class, Elem.class)};
        }

        public static void serialize(PutArg arg, CollectionOfElem h) throws IOException {
            arg.put("items", h.items);
            arg.writeArgs();
        }

        final Collection<?> items;

        public CollectionOfElem(Collection<?> items) {
            this.items = items;
        }

        public CollectionOfElem(GetArg arg) throws IOException, ClassNotFoundException {
            this.items = arg.get("items", Collections.emptyList(), Collection.class);
        }
    }

    /** Senders whose element is something else. */
    @AtomicSerial
    public static final class ListOfOther {
        public static SerialForm[] serialForm() {
            return new SerialForm[] {new SerialForm("items", List.class, OtherElem.class)};
        }

        public static void serialize(PutArg arg, ListOfOther h) throws IOException {
            arg.put("items", h.items);
            arg.writeArgs();
        }

        final List<?> items;

        public ListOfOther(List<?> items) {
            this.items = items;
        }

        public ListOfOther(GetArg arg) throws IOException, ClassNotFoundException {
            this.items = arg.get("items", Collections.emptyList(), List.class);
        }
    }

    @AtomicSerial
    public static final class ListOfString {
        public static SerialForm[] serialForm() {
            return new SerialForm[] {new SerialForm("items", List.class, String.class)};
        }

        public static void serialize(PutArg arg, ListOfString h) throws IOException {
            arg.put("items", h.items);
            arg.writeArgs();
        }

        final List<?> items;

        public ListOfString(List<?> items) {
            this.items = items;
        }

        public ListOfString(GetArg arg) throws IOException, ClassNotFoundException {
            this.items = arg.get("items", Collections.emptyList(), List.class);
        }
    }

    @BeforeEach
    void reset() {
        Elem.DECODED.set(false);
        OtherElem.DECODED.set(false);
    }

    // ---- helpers ----------------------------------------------------------------------------

    private static String describe(Throwable t) {
        StringBuilder sb = new StringBuilder();
        for (Throwable c = t; c != null; c = c.getCause()) {
            sb.append(c.getClass().getName()).append(": ").append(c.getMessage()).append(" | ");
        }
        return sb.toString();
    }

    private static byte[] bytesOf(Object sender) throws Exception {
        return ObjectCodec.encodeHierarchy(sender, SchemaGenerator.generateChain(sender.getClass()));
    }

    /** The sender's wire type for {@code items}, carried under the receiver's class name. */
    private static SchemaChain.Result senderSchemaFor(Class<?> receiver, Class<?> sender) throws Exception {
        String sent = SchemaGenerator.generateChain(sender).chain().get(0).fields().get(0).wireType();
        return SchemaChain.linkAndGetLeafDigest(List.of(new AtomicSerialSchemaRecord(receiver.getName(),
                List.of(new AtomicSerialFieldDef("items", sent)))));
    }

    private static <T> T decode(Class<T> receiver, Class<?> sender, Object senderValue) throws Exception {
        byte[] bytes = bytesOf(senderValue);
        assertFalse(Elem.DECODED.get() || OtherElem.DECODED.get(), "encode must not trip the decode probes");
        return ObjectCodec.decodeHierarchy(receiver, senderSchemaFor(receiver, sender), bytes);
    }

    private static void assertRefused(Class<?> receiver, Class<?> sender, Object senderValue) throws Exception {
        byte[] bytes = bytesOf(senderValue);
        SchemaChain.Result chain = senderSchemaFor(receiver, sender);
        Throwable t = assertThrows(Throwable.class, () -> ObjectCodec.decodeHierarchy(receiver, chain, bytes),
                receiver.getSimpleName() + " receiving a " + sender.getSimpleName());
        assertTrue(describe(t).contains("not admissible"), describe(t));
        assertFalse(Elem.DECODED.get(), "no Elem may have been constructed");
        assertFalse(OtherElem.DECODED.get(), "no OtherElem may have been constructed");
    }

    // ---- a Collection declaration admits a list and a set -----------------------------------

    @Test
    void aListIsAdmittedWhereTheReceiverDeclaresACollection() throws Exception {
        CollectionOfElem back = decode(CollectionOfElem.class, ListOfElem.class,
                new ListOfElem(List.of(new Elem("a"))));
        assertEquals(1, back.items.size());
        assertTrue(Elem.DECODED.get(), "control: admitted, so constructed");
    }

    @Test
    void aSetIsAdmittedWhereTheReceiverDeclaresACollection() throws Exception {
        CollectionOfElem back = decode(CollectionOfElem.class, SetOfElem.class,
                new SetOfElem(Set.of(new Elem("a"))));
        assertEquals(1, back.items.size());
        assertTrue(Elem.DECODED.get(), "control: admitted, so constructed");
    }

    // ---- a Set (or List) declaration still refuses another kind -----------------------------

    @Test
    void aListIsRefusedWhereTheReceiverDeclaresASet() throws Exception {
        assertRefused(SetOfElem.class, ListOfElem.class, new ListOfElem(List.of(new Elem("a"))));
    }

    @Test
    void aSetIsRefusedWhereTheReceiverDeclaresAList() throws Exception {
        assertRefused(ListOfElem.class, SetOfElem.class, new SetOfElem(Set.of(new Elem("a"))));
    }

    @Test
    void controlAListIsAdmittedWhereTheReceiverDeclaresAList() throws Exception {
        ListOfElem back = decode(ListOfElem.class, ListOfElem.class, new ListOfElem(List.of(new Elem("a"))));
        assertEquals(1, back.items.size());
        assertTrue(Elem.DECODED.get(), "control: admitted, so constructed");
    }

    // ---- the element type is still compared -------------------------------------------------

    @Test
    void aListOfStringsIsRefusedWhereTheReceiverDeclaresACollectionOfElem() throws Exception {
        // the wire types differ at the element: java.lang.String against a nested record
        assertRefused(CollectionOfElem.class, ListOfString.class, new ListOfString(List.of("a")));
    }

    @Test
    void aListOfAnUnrelatedRecordIsRefusedWhereTheReceiverDeclaresACollectionOfElem() throws Exception {
        // the wire types agree (both a nested record): the run-time gate on the element class decides
        assertRefused(CollectionOfElem.class, ListOfOther.class, new ListOfOther(List.of(new OtherElem("a"))));
    }
}
