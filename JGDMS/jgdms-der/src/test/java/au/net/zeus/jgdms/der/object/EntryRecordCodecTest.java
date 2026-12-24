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

import au.net.zeus.jgdms.der.DerEncoder;
import au.net.zeus.jgdms.der.DerException;
import au.net.zeus.jgdms.der.DerWriter;
import au.net.zeus.jgdms.der.Tag;
import au.net.zeus.jgdms.der.entry.EntryRepV2Codec;
import au.net.zeus.jgdms.der.getarg.ResolutionContext;
import au.net.zeus.jgdms.der.schema.AtomicSerialFieldDef;
import au.net.zeus.jgdms.der.schema.AtomicSerialSchemaRecord;
import au.net.zeus.jgdms.der.schema.SchemaChain;
import au.net.zeus.jgdms.der.schema.SchemaGenerator;
import au.net.zeus.jgdms.der.stream.DerMarshalInputStream;
import au.net.zeus.jgdms.der.stream.DerMarshalOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InvalidObjectException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.Permission;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import net.jini.core.entry.Entry;
import net.jini.core.entry.EntryWireField;
import net.jini.core.entry.GetEntryArg;
import net.jini.core.entry.PutEntryArg;
import net.jini.core.entry.SerialEntry;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.PutArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;
import org.apache.river.api.io.DeSerializationPermission;
import org.apache.river.api.io.Resolve;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code [1]} record form of {@code @SerialEntry} classes, and what it
 * refuses (JGDMS-STD-005 RULE-2, JGDMS-STD-006 sec.3.10). Runtime tier: fast.
 * <p>
 * A forged record is a genuine payload of one class under schema records that
 * name another. Each forgery uses fixtures no other test initialises, so a
 * marker in {@link Ran} means this decode ran that code.
 */
public class EntryRecordCodecTest {

    private static final ClassLoader CL = EntryRecordCodecTest.class.getClassLoader();
    private static final ResolutionContext HERE = ResolutionContext.of(CL);

    /** Markers for fixture code that ran. Held apart, so reading it initialises no fixture. */
    public static final class Ran {
        static final Set<String> MARKS = ConcurrentHashMap.newKeySet();
    }

    @SerialEntry
    public static class Base implements Entry {
        public String name;
        public Integer count;

        public static EntryWireField[] entryForm() {
            return new EntryWireField[]{
                new EntryWireField("name", String.class),
                new EntryWireField("count", Integer.class)};
        }

        public static void serialize(PutEntryArg a, Base b) throws IOException {
            a.put("name", b.name);
            a.put("count", b.count);
            a.writeArgs();
        }

        public Base() {}

        public Base(String name, Integer count) {
            this.name = name;
            this.count = count;
        }

        public Base(GetEntryArg a) throws IOException {
            name = a.get("name", null, String.class);
            count = a.get("count", null, Integer.class);
        }
    }

    @SerialEntry
    public static class Sub extends Base {
        public String extra;

        public static EntryWireField[] entryForm() {
            return new EntryWireField[]{new EntryWireField("extra", String.class)};
        }

        public static void serialize(PutEntryArg a, Sub s) throws IOException {
            a.put("extra", s.extra);
            a.writeArgs();
        }

        public Sub() {}

        public Sub(String name, Integer count, String extra) {
            super(name, count);
            this.extra = extra;
        }

        public Sub(GetEntryArg a) throws IOException {
            super(a);
            extra = a.get("extra", null, String.class);
        }
    }

    /** Unannotated, with a public field of its own. */
    public static class Plain extends Base {
        public String more = "m";

        public Plain() {}
    }

    /** Unannotated, with no field of its own: only the leaf rule refuses it. */
    public static class Bare extends Base {
        public Bare() {}
    }

    /** Annotated, above an unannotated class whose public field would be lost. */
    @SerialEntry
    public static class AbovePlain extends Plain {
        public static EntryWireField[] entryForm() {
            return new EntryWireField[]{new EntryWireField("top", String.class)};
        }

        public static void serialize(PutEntryArg a, AbovePlain p) throws IOException {
            a.put("top", null);
            a.writeArgs();
        }

        public AbovePlain() {}

        public AbovePlain(GetEntryArg a) throws IOException {
        }
    }

    /** Declares the wire name {@code name} again. */
    @SerialEntry
    public static class Clash extends Base {
        public static EntryWireField[] entryForm() {
            return new EntryWireField[]{new EntryWireField("name", String.class)};
        }

        public static void serialize(PutEntryArg a, Clash c) throws IOException {
            a.put("name", c.name);
            a.writeArgs();
        }

        public Clash() {}

        public Clash(GetEntryArg a) throws IOException {
            super(a);
        }
    }

    @AtomicSerial
    public static class AtomicBase implements Entry {
        public String a;

        public static SerialForm[] serialForm() {
            return new SerialForm[]{new SerialForm("a", String.class)};
        }

        public static void serialize(PutArg arg, AtomicBase o) throws IOException {
            arg.put("a", o.a);
            arg.writeArgs();
        }

        public AtomicBase() {}

        public AtomicBase(GetArg arg) throws IOException, ClassNotFoundException {
            a = arg.get("a", null, String.class);
        }
    }

    @SerialEntry
    public static class Mixed extends AtomicBase {
        public static EntryWireField[] entryForm() {
            return new EntryWireField[]{new EntryWireField("m", String.class)};
        }

        public static void serialize(PutEntryArg a, Mixed m) throws IOException {
            a.put("m", null);
            a.writeArgs();
        }

        public Mixed() {}

        public Mixed(GetEntryArg a) throws IOException {
        }
    }

    @SerialEntry
    public static class Noted implements Entry {
        public String note;
        public transient boolean noteDefaulted;

        public static EntryWireField[] entryForm() {
            return new EntryWireField[]{new EntryWireField("note", String.class)};
        }

        public static void serialize(PutEntryArg a, Noted n) throws IOException {
            a.put("note", n.note);
            a.writeArgs();
        }

        public Noted() {}

        public Noted(GetEntryArg a) throws IOException {
            noteDefaulted = a.defaulted("note");
            note = a.get("note", "unset", String.class);
        }
    }

    /** As a sender, a record with a wire field {@link Noted} does not declare. */
    @SerialEntry
    public static class Other implements Entry {
        public String other = "o";

        public static EntryWireField[] entryForm() {
            return new EntryWireField[]{new EntryWireField("other", String.class)};
        }

        public static void serialize(PutEntryArg a, Other o) throws IOException {
            a.put("other", o.other);
            a.writeArgs();
        }

        public Other() {}

        public Other(GetEntryArg a) throws IOException {
        }
    }

    @SerialEntry
    public static class Link implements Entry {
        public Link next;

        public static EntryWireField[] entryForm() {
            return new EntryWireField[]{new EntryWireField("next", Link.class)};
        }

        public static void serialize(PutEntryArg a, Link l) throws IOException {
            a.put("next", l.next);
            a.writeArgs();
        }

        public Link() {}

        public Link(Link next) {
            this.next = next;
        }

        public Link(GetEntryArg a) throws IOException {
            next = a.get("next", null, Link.class);
        }
    }

    public interface Payload {}

    @AtomicSerial
    public static class Wanted implements Payload {
        public static SerialForm[] serialForm() {
            return new SerialForm[0];
        }

        public static void serialize(PutArg arg, Wanted w) throws IOException {
            arg.writeArgs();
        }

        public Wanted() {}

        public Wanted(GetArg arg) throws IOException, ClassNotFoundException {
        }
    }

    @AtomicSerial
    public static class Foreign implements Payload {
        public static SerialForm[] serialForm() {
            return new SerialForm[0];
        }

        public static void serialize(PutArg arg, Foreign f) throws IOException {
            arg.writeArgs();
        }

        public Foreign() {}

        public Foreign(GetArg arg) throws IOException, ClassNotFoundException {
            Ran.MARKS.add("Foreign");
        }
    }

    /** Sender: wire field {@code owner}, holding any {@link Payload}. */
    @SerialEntry
    public static class Carrier implements Entry {
        public Payload load;

        public static EntryWireField[] entryForm() {
            return new EntryWireField[]{new EntryWireField("owner", Payload.class)};
        }

        public static void serialize(PutEntryArg a, Carrier c) throws IOException {
            a.put("owner", c.load);
            a.writeArgs();
        }

        public Carrier() {}

        public Carrier(Payload load) {
            this.load = load;
        }

        public Carrier(GetEntryArg a) throws IOException {
            load = a.get("owner", null, Payload.class);
        }
    }

    /**
     * Receiver: the wire name {@code owner} is not a Java field name, and the Java
     * field that holds it is typed {@code Object}. Only {@code entryForm()} says
     * that it is a {@link Wanted}.
     */
    @SerialEntry
    public static class Keeper implements Entry {
        public Object holder;

        public static EntryWireField[] entryForm() {
            return new EntryWireField[]{new EntryWireField("owner", Wanted.class)};
        }

        public static void serialize(PutEntryArg a, Keeper k) throws IOException {
            a.put("owner", k.holder);
            a.writeArgs();
        }

        public Keeper() {}

        public Keeper(GetEntryArg a) throws IOException {
            holder = a.get("owner", null, Wanted.class);
        }
    }

    public enum Stray {
        RED;

        static {
            Ran.MARKS.add("Stray");
        }
    }

    public enum Ignored {
        RED;

        static {
            Ran.MARKS.add("Ignored");
        }
    }

    @SerialEntry
    public static class Labelled implements Entry {
        public String label;

        public static EntryWireField[] entryForm() {
            return new EntryWireField[]{new EntryWireField("label", String.class)};
        }

        public static void serialize(PutEntryArg a, Labelled l) throws IOException {
            a.put("label", l.label);
            a.writeArgs();
        }

        public Labelled() {}

        public Labelled(String label) {
            this.label = label;
        }

        public Labelled(GetEntryArg a) throws IOException {
            label = a.get("label", null, String.class);
        }
    }

    @SerialEntry
    public static class Guarded implements Entry {
        public String label;

        public static EntryWireField[] entryForm() {
            Ran.MARKS.add("Guarded.entryForm");
            return new EntryWireField[]{new EntryWireField("label", String.class)};
        }

        public static void serialize(PutEntryArg a, Guarded g) throws IOException {
            a.put("label", g.label);
            a.writeArgs();
        }

        public Guarded() {}

        public Guarded(GetEntryArg a) throws IOException {
            Ran.MARKS.add("Guarded");
            label = a.get("label", null, String.class);
        }
    }

    // ---- helpers ----

    private static byte[] stream(Object o) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DerMarshalOutputStream out = new DerMarshalOutputStream(bos, Collections.emptyList(), CL);
        out.writeObject(o);
        out.flush();
        out.close();
        return bos.toByteArray();
    }

    private static Object read(byte[] bytes) throws Exception {
        return new DerMarshalInputStream(new ByteArrayInputStream(bytes), HERE)
                .readObject(Object.class);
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

    /** The payload of the one-level entry {@code sent}, under a record naming {@code as}. */
    private static Object decodeAs(Class<?> as, Entry sent) throws Exception {
        SchemaChain.Result real = SchemaGenerator.generateChain(sent.getClass());
        byte[] payload = ObjectCodec.encodeHierarchy(sent, real);
        return decode(chainOf(record(as, real.chain().get(0).fields())), payload);
    }

    // ---- round trip ----

    @Test
    public void inheritedFieldsSurviveAndArraysCarryNull() throws Exception {
        Object back = read(stream(new Entry[]{new Sub("n", 3, "x"), null}));
        Entry[] entries = (Entry[]) back;
        assertEquals(2, entries.length);
        assertNull(entries[1]);
        Sub sub = (Sub) entries[0];
        assertArrayEquals(new Object[]{"n", 3, "x"},
                new Object[]{sub.name, sub.count, sub.extra});
    }

    @Test
    public void storedNullIsNotAnAbsentField() throws Exception {
        Noted stored = (Noted) decodeAs(Noted.class, new Noted());
        assertNull(stored.note);
        assertFalse(stored.noteDefaulted);

        Noted absent = (Noted) decodeAs(Noted.class, new Other());
        assertEquals("unset", absent.note);
        assertTrue(absent.noteDefaulted);
    }

    // ---- refusals ----

    @Test
    public void unannotatedSubclassIsNeverEncodedAsItsSuperclass() {
        assertThrows(DerException.class, () -> SchemaGenerator.generateChain(Plain.class));
        assertThrows(DerException.class, () -> SchemaGenerator.generateChain(Bare.class));
        assertThrows(IOException.class, () -> stream(new Plain()));
        assertThrows(IOException.class, () -> stream(new Bare()));
        assertThrows(IOException.class, () -> stream(new Entry[]{new Bare()}));
    }

    @Test
    public void publicFieldOfAnUnannotatedMiddleClassIsNotDropped() {
        DerException refused = assertThrows(DerException.class,
                () -> SchemaGenerator.generateChain(AbovePlain.class));
        assertTrue(refused.getMessage().contains("'more'"), refused.getMessage());
    }

    @Test
    public void mixedHierarchyAndRepeatedWireNameAreRefused() {
        DerException mixed = assertThrows(DerException.class,
                () -> SchemaGenerator.generateChain(Mixed.class));
        assertTrue(mixed.getMessage().contains("mixes"), mixed.getMessage());
        DerException clash = assertThrows(DerException.class,
                () -> SchemaGenerator.generateChain(Clash.class));
        assertTrue(clash.getMessage().contains("twice"), clash.getMessage());
        assertThrows(IOException.class, () -> stream(new Mixed()));
        assertThrows(IOException.class, () -> stream(new Clash()));
    }

    @Test
    public void nestingPastTheLimitIsRefusedOnEncode() {
        Link link = null;
        for (int i = 0; i < ObjectCodec.MAX_NESTING * 2; i++) link = new Link(link);
        Link deep = link;
        assertThrows(IOException.class, () -> stream(deep));
    }

    @Test
    public void nestingPastTheLimitIsRefusedOnDecode() throws Exception {
        SchemaChain.Result chain = SchemaGenerator.generateChain(Link.class);
        byte[] chainBytes = SchemaGenerator.generateChainBytes(Link.class);
        assertTrue(decode(chain, deepPayload(chainBytes, 2)) instanceof Link);
        assertThrows(IOException.class,
                () -> decode(chain, deepPayload(chainBytes, ObjectCodec.MAX_NESTING * 2)));
    }

    /** A {@link Link} payload holding {@code levels} nested records, built by hand. */
    private static byte[] deepPayload(byte[] chainBytes, int levels) {
        byte[] nested = {0x05, 0x00};
        byte[] payload = null;
        for (int i = 0; i <= levels; i++) {
            payload = DerWriter.writeSequence(List.of(DerWriter.writeSequence(List.of(nested))));
            nested = DerWriter.writeSequence(List.of(
                    DerWriter.writeOctetString(chainBytes),
                    DerWriter.writeOctetString(payload)));
        }
        return payload;
    }

    // ---- nothing is built before its declared type is checked ----

    @Test
    public void nestedValueIsAdmittedAgainstTheEntryFormType() throws Exception {
        assertTrue(((Keeper) decodeAs(Keeper.class, new Carrier(new Wanted()))).holder
                instanceof Wanted);
        assertThrows(IOException.class,
                () -> decodeAs(Keeper.class, new Carrier(new Foreign())));
        assertFalse(Ran.MARKS.contains("Foreign"), "a Foreign was built for a Wanted slot");
    }

    @Test
    public void senderWireTypeCannotBringInAnEnum() throws Exception {
        SchemaChain.Result real = SchemaGenerator.generateChain(Labelled.class);
        byte[] payload = ObjectCodec.encodeHierarchy(new Labelled("RED"), real);
        SchemaChain.Result forged = chainOf(record(Labelled.class,
                List.of(new AtomicSerialFieldDef("label", "enum:" + Stray.class.getName()))));
        assertThrows(IOException.class, () -> decode(forged, payload));
        assertFalse(Ran.MARKS.contains("Stray"), "an enum was initialised for a String field");
    }

    @Test
    public void undeclaredStoredFieldIsIgnoredWithoutLoadingItsClass() throws Exception {
        SchemaChain.Result real = SchemaGenerator.generateChain(Labelled.class);
        byte[] payload = ObjectCodec.encodeHierarchy(new Labelled("RED"), real);
        // Noted declares "note" only, so "label" here is a field it does not declare.
        SchemaChain.Result forged = chainOf(record(Noted.class,
                List.of(new AtomicSerialFieldDef("label", "enum:" + Ignored.class.getName()))));
        Noted noted = (Noted) decode(forged, payload);
        assertTrue(noted.noteDefaulted);
        assertFalse(Ran.MARKS.contains("Ignored"), "an undeclared field initialised a class");
    }

    @Test
    public void recordNamingAClassOutsideTheHierarchyIsRefused() throws Exception {
        SchemaChain.Result real = SchemaGenerator.generateChain(Sub.class);
        byte[] payload = ObjectCodec.encodeHierarchy(new Sub("n", 1, "x"), real);
        assertTrue(decode(real, payload) instanceof Sub);
        SchemaChain.Result forged = chainOf(
                record(Sub.class, real.chain().get(0).fields()),
                record(Noted.class, real.chain().get(1).fields()));
        assertThrows(IOException.class, () -> decode(forged, payload));
    }

    // ---- the permission gate ----

    /** Denies only {@code DeSerializationPermission("ATOMIC")}; never installed. */
    @SuppressWarnings("removal")
    private static final class DenyAtomic extends SecurityManager {
        @Override
        public void checkPermission(Permission perm) {
        }

        @Override
        public void checkPermission(Permission perm, Object context) {
            if (perm instanceof DeSerializationPermission && "ATOMIC".equals(perm.getName())) {
                throw new SecurityException("test: denied");
            }
        }
    }

    /**
     * Drives the decode with a manager passed in, as
     * {@link DeSerializationPermissionGateTest} does and for its reason: a
     * manager installed in this shared JVM cannot be removed.
     */
    @SuppressWarnings("removal")
    @Test
    public void deniedPermissionStopsBeforeEntryFormAndConstructor() throws Exception {
        // The payload and records come from Labelled, so Guarded has run nothing yet.
        SchemaChain.Result real = SchemaGenerator.generateChain(Labelled.class);
        byte[] payload = ObjectCodec.encodeHierarchy(new Labelled("l"), real);
        List<AtomicSerialSchemaRecord> records =
                chainOf(record(Guarded.class, real.chain().get(0).fields())).chain();

        assertThrows(SecurityException.class, () -> EntryRecordCodec.decode(
                Guarded.class, records, payload, 0, null, HERE, new DenyAtomic()));
        assertFalse(Ran.MARKS.contains("Guarded.entryForm"), "entryForm() ran before the gate");
        assertFalse(Ran.MARKS.contains("Guarded"), "the constructor ran before the gate");

        Object built = EntryRecordCodec.decode(
                Guarded.class, records, payload, 0, null, HERE, null);
        assertEquals("l", ((Guarded) built).label);
        assertTrue(Ran.MARKS.contains("Guarded"), "control: the constructor marks itself");
    }

    // ---- what encodes can be read back ----

    @SerialEntry
    public static class HeldSet implements Entry {
        public Set<String> v;
        public static EntryWireField[] entryForm() {
            return new EntryWireField[]{new EntryWireField("v", Set.class)};
        }
        public static void serialize(PutEntryArg a, HeldSet h) throws IOException {
            a.put("v", h.v);
            a.writeArgs();
        }
        public HeldSet() {}
        @SuppressWarnings("unchecked")
        public HeldSet(GetEntryArg a) throws IOException {
            v = a.get("v", null, Set.class);
        }
    }

    @SerialEntry
    public static class HeldHashSet implements Entry {
        public HashSet<String> v = new HashSet<>(List.of("a"));
        public static EntryWireField[] entryForm() {
            return new EntryWireField[]{new EntryWireField("v", HashSet.class)};
        }
        public static void serialize(PutEntryArg a, HeldHashSet h) throws IOException {
            a.put("v", h.v);
            a.writeArgs();
        }
        public HeldHashSet() {}
        @SuppressWarnings("unchecked")
        public HeldHashSet(GetEntryArg a) throws IOException {
            v = a.get("v", null, HashSet.class);
        }
    }

    @SerialEntry
    public static class HeldArrayList implements Entry {
        public ArrayList<String> v = new ArrayList<>(List.of("a"));
        public static EntryWireField[] entryForm() {
            return new EntryWireField[]{new EntryWireField("v", ArrayList.class)};
        }
        public static void serialize(PutEntryArg a, HeldArrayList h) throws IOException {
            a.put("v", h.v);
            a.writeArgs();
        }
        public HeldArrayList() {}
        @SuppressWarnings("unchecked")
        public HeldArrayList(GetEntryArg a) throws IOException {
            v = a.get("v", null, ArrayList.class);
        }
    }

    @SerialEntry
    public static class HeldTreeMap implements Entry {
        public TreeMap<String, String> v = new TreeMap<>();
        public static EntryWireField[] entryForm() {
            return new EntryWireField[]{new EntryWireField("v", TreeMap.class)};
        }
        public static void serialize(PutEntryArg a, HeldTreeMap h) throws IOException {
            a.put("v", h.v);
            a.writeArgs();
        }
        public HeldTreeMap() {}
        @SuppressWarnings("unchecked")
        public HeldTreeMap(GetEntryArg a) throws IOException {
            v = a.get("v", null, TreeMap.class);
        }
    }

    @SerialEntry
    public static class HeldQueue implements Entry {
        public Queue<String> v = new ArrayDeque<>();
        public static EntryWireField[] entryForm() {
            return new EntryWireField[]{new EntryWireField("v", Queue.class)};
        }
        public static void serialize(PutEntryArg a, HeldQueue h) throws IOException {
            a.put("v", h.v);
            a.writeArgs();
        }
        public HeldQueue() {}
        @SuppressWarnings("unchecked")
        public HeldQueue(GetEntryArg a) throws IOException {
            v = a.get("v", null, Queue.class);
        }
    }

    /** No {@code (GetEntryArg)} constructor at all. */
    @SerialEntry
    public static class NoEntryConstructor implements Entry {
        public static EntryWireField[] entryForm() {
            return new EntryWireField[0];
        }
        public static void serialize(PutEntryArg a, NoEntryConstructor n) throws IOException {
            a.writeArgs();
        }
        public NoEntryConstructor() {}
    }

    /** A {@code (GetEntryArg)} constructor the decoder cannot call. */
    @SerialEntry
    public static class HiddenEntryConstructor implements Entry {
        public static EntryWireField[] entryForm() {
            return new EntryWireField[0];
        }
        public static void serialize(PutEntryArg a, HiddenEntryConstructor h) throws IOException {
            a.writeArgs();
        }
        public HiddenEntryConstructor() {}
        HiddenEntryConstructor(GetEntryArg a) {}
    }

    @Test
    public void anEntryThatCouldNeverBeReadBackIsRefusedOnEncode() throws Exception {
        for (Entry entry : new Entry[]{new HeldHashSet(), new HeldArrayList(), new HeldTreeMap(),
                new HeldQueue(), new NoEntryConstructor(), new HiddenEntryConstructor()}) {
            assertThrows(IOException.class, () -> stream(entry), entry.getClass().getSimpleName());
        }
        HeldSet set = new HeldSet();
        set.v = Set.of("a");
        assertEquals(Set.of("a"), ((HeldSet) read(stream(set))).v,
                "control: a field declared as the interface travels");
    }

    /** An {@code @AtomicSerial} field declared Object travels as {@code any}; an entry's does not. */
    @SerialEntry
    public static class ObjectField implements Entry {
        public Object value;
        public static EntryWireField[] entryForm() {
            return new EntryWireField[]{new EntryWireField("value", Object.class)};
        }
        public static void serialize(PutEntryArg a, ObjectField f) throws IOException {
            a.put("value", f.value);
            a.writeArgs();
        }
        public ObjectField() {}
        public ObjectField(GetEntryArg a) throws IOException {
            value = a.get("value", null, Object.class);
        }
    }

    @Test
    public void anEntryFieldDeclaredObjectStaysRefused() {
        assertThrows(DerException.class, () -> SchemaGenerator.generateChain(ObjectField.class));
        assertThrows(IOException.class, () -> stream(new ObjectField()));
    }

    // ---- which annotation rules ----

    /** An application class made DER-capable over an entry class, before entries had a form. */
    @AtomicSerial
    public static class AtomicOverEntry extends Base {
        public static SerialForm[] serialForm() {
            return new SerialForm[]{new SerialForm("name", String.class)};
        }
        public static void serialize(PutArg arg, AtomicOverEntry o) throws IOException {
            arg.put("name", o.name);
            arg.writeArgs();
        }
        public AtomicOverEntry(String name) {
            super(name, null);
        }
        public AtomicOverEntry(GetArg arg) throws IOException, ClassNotFoundException {
            this(arg.get("name", null, String.class));
        }
    }

    /** Both annotations: {@code @AtomicSerial} gives the DER form. */
    @AtomicSerial
    @SerialEntry
    public static class Both implements Entry {
        public String name;
        public static SerialForm[] serialForm() {
            return new SerialForm[]{new SerialForm("name", String.class)};
        }
        public static void serialize(PutArg arg, Both b) throws IOException {
            arg.put("name", b.name);
            arg.writeArgs();
        }
        public static EntryWireField[] entryForm() {
            return new EntryWireField[]{new EntryWireField("name", String.class)};
        }
        public static void serialize(PutEntryArg a, Both b) throws IOException {
            a.put("name", b.name);
            a.writeArgs();
        }
        public Both() {}
        public Both(String name) {
            this.name = name;
        }
        public Both(GetArg arg) throws IOException, ClassNotFoundException {
            this(arg.get("name", null, String.class));
        }
        public Both(GetEntryArg a) throws IOException {
            this(a.get("name", null, String.class));
        }
    }

    public static class PlainUnderBoth extends Both {
        public String mine = "mine";
    }

    @Test
    public void atomicSerialClassOverAnEntryClassStillTravels() throws Exception {
        assertEquals("a", ((AtomicOverEntry) read(stream(new AtomicOverEntry("a")))).name);
        Entry[] back = (Entry[]) read(stream(new Entry[]{new AtomicOverEntry("b")}));
        assertEquals("b", ((AtomicOverEntry) back[0]).name);
    }

    @Test
    public void unannotatedSubclassOfAClassWithBothAnnotationsIsRefused() throws Exception {
        assertThrows(IOException.class, () -> stream(new PlainUnderBoth()));
        assertThrows(IOException.class, () -> stream(new Entry[]{new PlainUnderBoth()}));
        assertEquals("c", ((Both) read(stream(new Both("c")))).name, "control");
    }

    // ---- an enum only the entry's own loader can see ----

    public enum OwnColour { RED }

    @SerialEntry
    public static class Coloured implements Entry {
        public OwnColour colour = OwnColour.RED;
        public static EntryWireField[] entryForm() {
            return new EntryWireField[]{new EntryWireField("colour", OwnColour.class)};
        }
        public static void serialize(PutEntryArg a, Coloured c) throws IOException {
            a.put("colour", c.colour);
            a.writeArgs();
        }
        public Coloured() {}
        public Coloured(GetEntryArg a) throws IOException {
            colour = a.get("colour", null, OwnColour.class);
        }
    }

    /** Defines its own copies of {@link Coloured} and {@link OwnColour}. */
    private static final class OwnCopies extends URLClassLoader {
        OwnCopies(URL[] urls) {
            super(urls, CL);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.startsWith(EntryRecordCodecTest.class.getName() + "$Coloured")
                    || name.equals(EntryRecordCodecTest.class.getName() + "$OwnColour")) {
                synchronized (getClassLoadingLock(name)) {
                    Class<?> loaded = findLoadedClass(name);
                    return loaded != null ? loaded : findClass(name);
                }
            }
            return super.loadClass(name, resolve);
        }
    }

    @Test
    public void enumOfAClassOnlyItsOwnLoaderSeesIsWritten() throws Exception {
        URL here = EntryRecordCodecTest.class.getProtectionDomain().getCodeSource().getLocation();
        try (OwnCopies own = new OwnCopies(new URL[]{here})) {
            Object entry = own.loadClass(Coloured.class.getName()).getConstructor().newInstance();
            assertTrue(entry.getClass() != Coloured.class, "control: a second copy of the class");
            assertTrue(stream(entry).length > 0);
        }
    }

    // ---- one byte form ----

    /** A definite-length TLV, assembled here so the expected bytes do not come from the codec. */
    private static byte[] tlv(int tag, byte[]... parts) {
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        for (byte[] part : parts) content.write(part, 0, part.length);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        int length = content.size();
        if (length > 0xff) throw new IllegalStateException("fixture longer than expected");
        if (length > 0x7f) out.write(0x81);
        out.write(length);
        out.write(content.toByteArray(), 0, length);
        return out.toByteArray();
    }

    private static byte[] utf8(String s) {
        return tlv(0x0c, s.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] fieldDef(String name, String wireType) {
        return tlv(0x30, utf8(name), utf8(wireType));
    }

    /** JGDMS-STD-006: the schema chain, its parent digest and the payload of a two-level entry. */
    @Test
    public void theBytesOfATwoLevelEntryAreFixed() throws Exception {
        byte[] baseRecord = tlv(0x30, utf8(Base.class.getName()), tlv(0x30,
                fieldDef("name", "java.lang.String"), fieldDef("count", "int")));
        byte[] subRecord = tlv(0x30, utf8(Sub.class.getName()),
                tlv(0x04, MessageDigest.getInstance("SHA-256").digest(baseRecord)),
                tlv(0x30, fieldDef("extra", "java.lang.String")));
        byte[] payload = tlv(0x30,
                tlv(0x30, utf8("n"), tlv(0x02, new byte[]{3})), // Base first
                tlv(0x30, utf8("x")));

        SchemaChain.Result chain = SchemaGenerator.generateChain(Sub.class);
        assertArrayEquals(join(subRecord, baseRecord),
                SchemaGenerator.generateChainBytes(Sub.class), "schema chain, leaf first");
        assertArrayEquals(payload,
                ObjectCodec.encodeHierarchy(new Sub("n", 3, "x"), chain), "payload");
    }

    private static byte[] join(byte[] a, byte[] b) {
        byte[] both = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, both, a.length, b.length);
        return both;
    }

    /** Declares its wire fields in an order that is neither alphabetical nor the Java order. */
    @SerialEntry
    public static class Ordered implements Entry {
        public static EntryWireField[] entryForm() {
            return new EntryWireField[]{
                new EntryWireField("b", String.class),
                new EntryWireField("a", Integer.class)};
        }
        public static void serialize(PutEntryArg a, Ordered o) throws IOException {
            a.put("a", 3);
            a.put("b", "x");
            a.writeArgs();
        }
        public Ordered() {}
        public Ordered(GetEntryArg a) {}
    }

    @Test
    public void fieldsAreWrittenInEntryFormOrder() throws Exception {
        byte[] record = tlv(0x30, utf8(Ordered.class.getName()), tlv(0x30,
                fieldDef("b", "java.lang.String"), fieldDef("a", "int")));
        assertArrayEquals(record, SchemaGenerator.generateChainBytes(Ordered.class));
        assertArrayEquals(tlv(0x30, tlv(0x30, utf8("x"), tlv(0x02, new byte[]{3}))),
                ObjectCodec.encodeHierarchy(new Ordered(),
                        SchemaGenerator.generateChain(Ordered.class)));
    }

    /** Each of these is a second encoding of an entry, or one that drops a value. */
    @Test
    public void aRecordWithSurplusOrRepeatedPartsIsRefused() throws Exception {
        SchemaChain.Result real = SchemaGenerator.generateChain(Sub.class);
        byte[] base = tlv(0x30, utf8("n"), tlv(0x02, new byte[]{3}));
        byte[] sub = tlv(0x30, utf8("x"));
        byte[] payload = tlv(0x30, base, sub);
        assertTrue(decode(real, payload) instanceof Sub, "control");

        assertThrows(IOException.class, () -> decode(real, tlv(0x30, base, sub, sub)),
                "a class SEQUENCE with no schema record");
        assertThrows(IOException.class,
                () -> decode(real, Arrays.copyOf(payload, payload.length + 1)),
                "a byte after the record");

        List<AtomicSerialFieldDef> twice = new ArrayList<>(real.chain().get(1).fields());
        twice.add(twice.get(0));
        SchemaChain.Result forged = chainOf(
                record(Sub.class, real.chain().get(0).fields()), record(Base.class, twice));
        byte[] twoNames = tlv(0x30,
                tlv(0x30, utf8("n"), tlv(0x02, new byte[]{3}), utf8("m")), sub);
        assertThrows(IOException.class, () -> decode(forged, twoNames),
                "one wire name carried twice");
    }

    // ---- declared types ----

    /** Puts and asks for whatever its {@code Object} field holds, under declared types. */
    @SerialEntry
    public static class Misput implements Entry {
        public Object set;
        public Object wanted;

        public static EntryWireField[] entryForm() {
            return new EntryWireField[]{
                new EntryWireField("set", Set.class),
                new EntryWireField("wanted", Wanted.class)};
        }

        public static void serialize(PutEntryArg a, Misput m) throws IOException {
            a.put("set", m.set);
            a.put("wanted", m.wanted);
            a.writeArgs();
        }

        public Misput() {}

        public Misput(Object set, Object wanted) {
            this.set = set;
            this.wanted = wanted;
        }

        public Misput(GetEntryArg a) throws IOException {
            this(a.get("set", null, Set.class), a.get("wanted", null, Wanted.class));
        }
    }

    @Test
    public void aValueOfAnotherTypeThanDeclaredIsRefusedOnEncode() throws Exception {
        stream(new Misput(Collections.singleton("a"), new Wanted()));
        assertThrows(IOException.class, () -> stream(new Misput(List.of("a"), null)),
                "a List for a Set");
        assertThrows(IOException.class, () -> stream(new Misput(null, new Foreign())),
                "a Foreign for a Wanted");
    }

    /** Declares {@code HashSet}, which no decoder builds, and never asks for the field. */
    @SerialEntry
    public static class Unasked implements Entry {
        public static EntryWireField[] entryForm() {
            return new EntryWireField[]{new EntryWireField("v", HashSet.class)};
        }

        public static void serialize(PutEntryArg a, Unasked u) throws IOException {
            a.put("v", null);
            a.writeArgs();
        }

        public Unasked() {}

        public Unasked(GetEntryArg a) throws IOException {
        }
    }

    /** Only a sender whose class differs reaches this: the encoder above never writes it. */
    @Test
    public void aDecodedValueOfAnotherTypeThanDeclaredIsRefused() throws Exception {
        HeldSet sent = new HeldSet();
        sent.v = Collections.singleton("a");
        InvalidObjectException refused = assertThrows(InvalidObjectException.class,
                () -> decodeAs(Unasked.class, sent));
        assertTrue(refused.getMessage().contains("wire field 'v' is a"), refused.getMessage());
    }

    /** Asks for its {@code String} field as an {@code Integer}, and keeps the answer untyped. */
    @SerialEntry
    public static class WrongAsk implements Entry {
        public Object label;

        public static EntryWireField[] entryForm() {
            return new EntryWireField[]{new EntryWireField("label", String.class)};
        }

        public static void serialize(PutEntryArg a, WrongAsk w) throws IOException {
            a.put("label", w.label);
            a.writeArgs();
        }

        public WrongAsk() {}

        public WrongAsk(GetEntryArg a) throws IOException {
            label = a.get("label", null, Integer.class);
        }
    }

    @Test
    public void askingForAFieldAsAnotherTypeIsRefused() throws Exception {
        InvalidObjectException refused = assertThrows(InvalidObjectException.class,
                () -> decodeAs(WrongAsk.class, new Labelled("x")));
        assertTrue(refused.getMessage().contains("Entry field 'label' is a"),
                refused.getMessage());
    }

    // ---- which form, which slot ----

    /** Both annotations, with different wire names, so the form that was written shows. */
    @AtomicSerial
    @SerialEntry
    public static class Dual implements Entry {
        public String name;

        public static SerialForm[] serialForm() {
            return new SerialForm[]{new SerialForm("atomic", String.class)};
        }

        public static void serialize(PutArg arg, Dual d) throws IOException {
            arg.put("atomic", d.name);
            arg.writeArgs();
        }

        public static EntryWireField[] entryForm() {
            return new EntryWireField[]{new EntryWireField("entry", String.class)};
        }

        public static void serialize(PutEntryArg a, Dual d) throws IOException {
            a.put("entry", d.name);
            a.writeArgs();
        }

        public Dual() {}

        public Dual(String name) {
            this.name = name;
        }

        public Dual(GetArg arg) throws IOException, ClassNotFoundException {
            this(arg.get("atomic", null, String.class));
        }

        public Dual(GetEntryArg a) throws IOException {
            this(a.get("entry", null, String.class));
        }
    }

    @Test
    public void atomicSerialGivesTheFormOfAClassWithBothAnnotations() throws Exception {
        SchemaChain.Result chain = SchemaGenerator.generateChain(Dual.class);
        assertEquals("atomic", chain.chain().get(0).fields().get(0).wireName());
        assertEquals("n", ((Dual) read(stream(new Dual("n")))).name);
    }

    /** A {@code Resolve} class may stand for another type; an entry may not. */
    @SerialEntry
    public static class Standing implements Entry, Resolve {
        public static EntryWireField[] entryForm() {
            return new EntryWireField[]{new EntryWireField("label", String.class)};
        }

        public static void serialize(PutEntryArg a, Standing s) throws IOException {
            a.put("label", "l");
            a.writeArgs();
        }

        public Standing() {}

        public Standing(GetEntryArg a) throws IOException {
            Ran.MARKS.add("Standing");
        }

        @Override
        public Object readResolve() {
            return "substituted";
        }
    }

    @Test
    public void anEntryIsNotBuiltAsASubstituteForAnotherType() throws Exception {
        SchemaChain.Result chain = SchemaGenerator.generateChain(Standing.class);
        byte[] payload = ObjectCodec.encodeHierarchy(new Standing(), chain);
        assertThrows(IOException.class, () -> ObjectCodec.decodeHierarchy(
                String.class, chain, payload, null, HERE));
        assertFalse(Ran.MARKS.contains("Standing"), "an entry was built for a String slot");
        assertTrue(decode(chain, payload) instanceof Standing, "control");
        assertTrue(Ran.MARKS.contains("Standing"), "control: the constructor marks itself");
    }

    // ---- nothing of a refused class runs ----

    /** No test but the one below initialises or generates a schema for this class. */
    @SerialEntry
    public static class Unopened implements Entry {
        public static EntryWireField[] entryForm() {
            Ran.MARKS.add("Unopened.entryForm");
            return new EntryWireField[]{new EntryWireField("label", String.class)};
        }

        public static void serialize(PutEntryArg a, Unopened u) throws IOException {
            a.put("label", null);
            a.writeArgs();
        }

        public Unopened() {}

        public Unopened(GetEntryArg a) throws IOException {
        }
    }

    /**
     * The decoder's refusals, the permission check among them, come before the local
     * schema is generated, which would run {@code entryForm()}. The refusal used here is
     * the space-entry one, through the production slice decode, because a
     * {@code SecurityManager} installed in this shared JVM cannot be removed.
     */
    @Test
    public void aRefusedDecodeForAnEntrySlotDoesNotRunEntryForm() throws Exception {
        SchemaChain.Result real = SchemaGenerator.generateChain(Labelled.class);
        byte[] payload = ObjectCodec.encodeHierarchy(new Labelled("l"), real);
        SchemaChain.Result forged =
                chainOf(record(Unopened.class, real.chain().get(0).fields()));
        byte[] digest = forged.leafDigest();
        byte[] slice = DerEncoder.create()
                .begin(new Tag(Tag.CLASS_CONTEXT, true, 1)).octets(digest).octets(payload).end()
                .toByteArray();
        Map<String, byte[]> schemaTable = Map.of(HexFormat.of().formatHex(digest),
                forged.chain().get(0).encode());

        assertThrows(IOException.class, () -> EntryRepV2Codec.decodeFieldValue(
                slice, Unopened.class, schemaTable));
        assertFalse(Ran.MARKS.contains("Unopened.entryForm"),
                "entryForm() ran for a refused decode");

        SchemaGenerator.generateChain(Unopened.class);
        assertTrue(Ran.MARKS.contains("Unopened.entryForm"), "control: entryForm() marks itself");
    }
}
