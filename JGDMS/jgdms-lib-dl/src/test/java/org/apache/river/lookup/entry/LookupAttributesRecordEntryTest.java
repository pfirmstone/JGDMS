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

package org.apache.river.lookup.entry;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import net.jini.core.entry.Entry;
import net.jini.core.entry.EntryWireField;
import net.jini.core.entry.GetEntryArg;
import net.jini.core.entry.PutEntryArg;
import net.jini.core.entry.SerialEntry;
import net.jini.entry.AbstractEntry;
import net.jini.lookup.entry.Comment;
import net.jini.lookup.entry.Location;
import net.jini.lookup.entry.Name;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/**
 * {@link LookupAttributes} on {@link SerialEntry @SerialEntry} entries whose
 * fields are NOT public (finding F1, claim CL-TURNSTILE-0001).
 *
 * <p>STD-005 defines an entry's fields as its {@code entryForm()} wire fields,
 * read through {@code serialize()}. A record, or any class with private
 * fields, has no public fields, so a comparison over
 * {@code getClass().getFields()} sees nothing and every instance of the class
 * equals every other.
 *
 * <p>Runtime tier: fast (the record test compiles one small source with the
 * JDK compiler, under a second).
 */
public class LookupAttributesRecordEntryTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    // ── Fixtures: Java 8 classes with the shape of a record (private fields) ──

    /** One wire field, held privately: no public fields at all. */
    @SerialEntry
    public static final class Hidden implements Entry {
        private final String name;
        private final Integer rank;

        public Hidden(String name, Integer rank) {
            this.name = name;
            this.rank = rank;
        }

        public Hidden(GetEntryArg arg) throws IOException {
            this(arg.get("name", null, String.class),
                 arg.get("rank", null, Integer.class));
        }

        public static EntryWireField[] entryForm() {
            return new EntryWireField[] {
                new EntryWireField("name", String.class),
                new EntryWireField("rank", Integer.class)
            };
        }

        public static void serialize(PutEntryArg arg, Hidden h) throws IOException {
            arg.put("name", h.name);
            arg.put("rank", h.rank);
            arg.writeArgs();
        }

        String name() { return name; }
        Integer rank() { return rank; }
    }

    /** Superclass of a two-level @SerialEntry chain; private field. */
    @SerialEntry
    public static class HiddenBase implements Entry {
        private final String base;

        public HiddenBase(String base) { this.base = base; }

        public HiddenBase(GetEntryArg arg) throws IOException {
            this(arg.get("base", null, String.class));
        }

        public static EntryWireField[] entryForm() {
            return new EntryWireField[] { new EntryWireField("base", String.class) };
        }

        public static void serialize(PutEntryArg arg, HiddenBase h) throws IOException {
            arg.put("base", h.base);
            arg.writeArgs();
        }
    }

    /** Subclass adding one wire field of its own; entryForm() lists its own only. */
    @SerialEntry
    public static class HiddenSub extends HiddenBase {
        private final String extra;

        public HiddenSub(String base, String extra) {
            super(base);
            this.extra = extra;
        }

        public HiddenSub(GetEntryArg arg) throws IOException {
            this(arg.get("base", null, String.class),
                 arg.get("extra", null, String.class));
        }

        public static EntryWireField[] entryForm() {
            return new EntryWireField[] { new EntryWireField("extra", String.class) };
        }

        public static void serialize(PutEntryArg arg, HiddenSub h) throws IOException {
            arg.put("extra", h.extra);
            arg.writeArgs();
        }
    }

    private static Entry[] arr(Entry... e) { return e; }

    // ── add ────────────────────────────────────────────────────────────────

    @Test
    public void addKeepsTwoDifferentPrivateFieldEntries() {
        Entry a = new Hidden("a", 1);
        Entry b = new Hidden("b", 1);
        Entry[] r = LookupAttributes.add(arr(a), arr(b));
        assertEquals("two different entries of one class are both kept", 2, r.length);
    }

    @Test
    public void addKeepsEntriesDifferingOnlyInTheSecondWireField() {
        Entry[] r = LookupAttributes.add(arr(new Hidden("a", 1)), arr(new Hidden("a", 2)));
        assertEquals(2, r.length);
    }

    @Test
    public void addDropsAnIdenticalPrivateFieldEntry() {
        Entry[] r = LookupAttributes.add(arr(new Hidden("a", 1)), arr(new Hidden("a", 1)));
        assertEquals("an equal entry is still a duplicate", 1, r.length);
    }

    // ── equal / matches ────────────────────────────────────────────────────

    @Test
    public void equalSeparatesDifferentValues() {
        assertFalse(LookupAttributes.equal(new Hidden("a", 1), new Hidden("b", 1)));
        assertFalse(LookupAttributes.equal(new Hidden("a", 1), new Hidden("a", 2)));
        assertFalse(LookupAttributes.equal(new Hidden("a", null), new Hidden("a", 1)));
    }

    @Test
    public void equalAcceptsSameValues() {
        assertTrue(LookupAttributes.equal(new Hidden("a", 1), new Hidden("a", 1)));
        assertTrue(LookupAttributes.equal(new Hidden("a", null), new Hidden("a", null)));
    }

    @Test
    public void equalArraysSeparateDifferentValues() {
        assertFalse(LookupAttributes.equal(arr(new Hidden("a", 1)), arr(new Hidden("b", 1))));
        assertTrue(LookupAttributes.equal(arr(new Hidden("a", 1)), arr(new Hidden("a", 1))));
    }

    @Test
    public void matchesUsesWireValuesAndNullIsWildcard() {
        Entry stored = new Hidden("a", 1);
        assertTrue(LookupAttributes.matches(new Hidden(null, null), stored));
        assertTrue(LookupAttributes.matches(new Hidden("a", null), stored));
        assertTrue(LookupAttributes.matches(new Hidden(null, 1), stored));
        assertFalse(LookupAttributes.matches(new Hidden("b", null), stored));
        assertFalse(LookupAttributes.matches(new Hidden(null, 2), stored));
    }

    // ── modify / delete ────────────────────────────────────────────────────

    @Test
    public void modifyChangesOnlyTheMatchingEntry() {
        Entry a = new Hidden("a", 1);
        Entry b = new Hidden("b", 1);
        Entry[] r = LookupAttributes.modify(arr(a, b),
                arr(new Hidden("a", null)), arr(new Hidden(null, 9)));
        assertEquals(2, r.length);
        Hidden r0 = (Hidden) r[0];
        Hidden r1 = (Hidden) r[1];
        assertEquals("a", r0.name());
        assertEquals("the matching entry takes the new rank", Integer.valueOf(9), r0.rank());
        assertEquals("b", r1.name());
        assertEquals("the other entry is untouched", Integer.valueOf(1), r1.rank());
    }

    @Test
    public void deleteRemovesOnlyTheMatchingEntry() {
        Entry a = new Hidden("a", 1);
        Entry b = new Hidden("b", 1);
        Entry[] r = LookupAttributes.modify(arr(a, b), arr(new Hidden("a", null)), new Entry[] { null });
        assertEquals(1, r.length);
        assertEquals("b", ((Hidden) r[0]).name());
    }

    @Test
    public void modifyOfNoMatchLeavesBothEntries() {
        Entry[] r = LookupAttributes.modify(arr(new Hidden("a", 1), new Hidden("b", 1)),
                arr(new Hidden("zzz", null)), new Entry[] { null });
        assertEquals(2, r.length);
    }

    // ── superclass chain: wire fields of every @SerialEntry level, super first ──

    @Test
    public void subclassEntriesDifferingInTheSuperclassFieldAreNotEqual() {
        assertFalse(LookupAttributes.equal(new HiddenSub("x", "e"), new HiddenSub("y", "e")));
        assertFalse(LookupAttributes.equal(new HiddenSub("x", "e"), new HiddenSub("x", "f")));
        assertTrue(LookupAttributes.equal(new HiddenSub("x", "e"), new HiddenSub("x", "e")));
    }

    @Test
    public void superclassTemplateMatchesOnTheSuperclassFieldOnly() {
        Entry stored = new HiddenSub("x", "e");
        assertTrue(LookupAttributes.matches(new HiddenBase("x"), stored));
        assertFalse(LookupAttributes.matches(new HiddenBase("y"), stored));
        assertTrue(LookupAttributes.matches(new HiddenBase((String) null), stored));
    }

    // ── classic AbstractEntry classes: unchanged ───────────────────────────

    @Test
    public void classicNamesStillDeduplicateAndSeparate() {
        Entry[] r = LookupAttributes.add(arr(new Name("a")), arr(new Name("b"), new Name("a")));
        assertEquals(2, r.length);
        assertTrue(LookupAttributes.equal(new Name("a"), new Name("a")));
        assertFalse(LookupAttributes.equal(new Name("a"), new Name("b")));
        assertFalse(LookupAttributes.equal(new Name("a"), new Name((String) null)));
        assertTrue(LookupAttributes.matches(new Name(), new Name("a")));
        assertTrue(LookupAttributes.matches(new Name("a"), new Name("a")));
        assertFalse(LookupAttributes.matches(new Name("b"), new Name("a")));
    }

    @Test
    public void classicNamesAndCommentsModifyAndDeleteOnlyTheirOwnClass() {
        Entry[] stored = arr(new Name("a"), new Name("b"), new Comment("a"));
        Entry[] modified = LookupAttributes.modify(stored, arr(new Name("a")), arr(new Name("c")));
        assertEquals(3, modified.length);
        assertEquals("c", ((Name) modified[0]).name);
        assertEquals("b", ((Name) modified[1]).name);
        assertEquals("a", ((Comment) modified[2]).comment);
        Entry[] deleted = LookupAttributes.modify(stored, arr(new Name("b")), new Entry[] { null });
        assertEquals(2, deleted.length);
        assertEquals("a", ((Name) deleted[0]).name);
        assertEquals("a", ((Comment) deleted[1]).comment);
    }

    // ── mixed chains: @SerialEntry and legacy levels in one class chain ─────
    // Review F1 (Opus, 2026-12-13): each level contributes its own fields,
    // an annotated level its wire fields in entryForm() order, a legacy level
    // its public non-static non-final non-transient fields alphabetically,
    // so a template of a superclass lines up with an entry of a subclass.

    /** Legacy (not annotated) subclass of the @SerialEntry class Location. */
    public static class SubLocation extends Location {
        public String wing;

        public SubLocation() {}

        public SubLocation(String floor, String room, String building, String wing) {
            super(floor, room, building);
            this.wing = wing;
        }
    }

    /** Legacy superclass with a public field. */
    public static class LegacyBase extends AbstractEntry {
        public String a;

        public LegacyBase() {}
    }

    /** @SerialEntry subclass of a legacy superclass; entryForm() lists its own field only. */
    @SerialEntry
    public static class AnnSub extends LegacyBase {
        public String b;

        public AnnSub() {}

        public AnnSub(String a, String b) {
            this.a = a;
            this.b = b;
        }

        public AnnSub(GetEntryArg arg) throws IOException {
            this.b = arg.get("b", null, String.class);
        }

        public static EntryWireField[] entryForm() {
            return new EntryWireField[] { new EntryWireField("b", String.class) };
        }

        public static void serialize(PutEntryArg arg, AnnSub s) throws IOException {
            arg.put("b", s.b);
            arg.writeArgs();
        }
    }

    /** Legacy entry with a final public field, which is not compared. */
    public static class WithFinal extends AbstractEntry {
        public String v;
        public final String fixed;

        public WithFinal(String v, String fixed) {
            this.v = v;
            this.fixed = fixed;
        }
    }

    /** Root of a deep mixed chain: @SerialEntry, one private wire field. */
    @SerialEntry
    public static class DeepRoot implements Entry {
        private String x;

        public DeepRoot() {}

        public DeepRoot(String x) { this.x = x; }

        public DeepRoot(GetEntryArg arg) throws IOException {
            this.x = arg.get("x", null, String.class);
        }

        public static EntryWireField[] entryForm() {
            return new EntryWireField[] { new EntryWireField("x", String.class) };
        }

        public static void serialize(PutEntryArg arg, DeepRoot r) throws IOException {
            arg.put("x", r.x);
            arg.writeArgs();
        }
    }

    /** Middle of the deep chain: legacy, one public field. */
    public static class DeepMid extends DeepRoot {
        public String y;

        public DeepMid() {}

        public DeepMid(String x, String y) {
            super(x);
            this.y = y;
        }
    }

    /** Leaf of the deep chain: @SerialEntry again, one private wire field. */
    @SerialEntry
    public static class DeepLeaf extends DeepMid {
        private String z;

        public DeepLeaf() {}

        public DeepLeaf(String x, String y, String z) {
            super(x, y);
            this.z = z;
        }

        public DeepLeaf(GetEntryArg arg) throws IOException {
            this.z = arg.get("z", null, String.class);
        }

        public static EntryWireField[] entryForm() {
            return new EntryWireField[] { new EntryWireField("z", String.class) };
        }

        public static void serialize(PutEntryArg arg, DeepLeaf l) throws IOException {
            arg.put("z", l.z);
            arg.writeArgs();
        }
    }

    /** @SerialEntry with a public Java field that is NOT in entryForm(): STD-005 says it is computed. */
    @SerialEntry
    public static class ComputedEntry implements Entry {
        public String w;
        public String note;

        public ComputedEntry() {}

        public ComputedEntry(String w, String note) {
            this.w = w;
            this.note = note;
        }

        public ComputedEntry(GetEntryArg arg) throws IOException {
            this.w = arg.get("w", null, String.class);
            this.note = "derived";
        }

        public static EntryWireField[] entryForm() {
            return new EntryWireField[] { new EntryWireField("w", String.class) };
        }

        public static void serialize(PutEntryArg arg, ComputedEntry c) throws IOException {
            arg.put("w", c.w);
            arg.writeArgs();
        }
    }

    // Reviewer probes q1 and q2 (Opus review round 2, 2026-12-13), committed as tests.

    @Test
    public void legacyMiddleTemplateMatchesADeepMixedChainEntry() {
        Entry deep = new DeepLeaf("X", "Y", "Z");
        assertTrue(LookupAttributes.matches(new DeepMid(null, "Y"), deep));
        assertFalse(LookupAttributes.matches(new DeepMid(null, "N"), deep));
        assertTrue(LookupAttributes.matches(new DeepMid("X", null), deep));
        assertFalse(LookupAttributes.matches(new DeepMid("Q", null), deep));
    }

    @Test
    public void rootTemplateMatchesADeepMixedChainEntry() {
        Entry deep = new DeepLeaf("X", "Y", "Z");
        assertTrue(LookupAttributes.matches(new DeepRoot("X"), deep));
        assertFalse(LookupAttributes.matches(new DeepRoot("Q"), deep));
        assertTrue(LookupAttributes.matches(new DeepRoot((String) null), deep));
    }

    @Test
    public void equalSeesEveryLevelOfADeepMixedChain() {
        Entry deep = new DeepLeaf("X", "Y", "Z");
        assertTrue(LookupAttributes.equal(deep, new DeepLeaf("X", "Y", "Z")));
        assertFalse(LookupAttributes.equal(deep, new DeepLeaf("X", "Y", "Z2")));
        assertFalse(LookupAttributes.equal(deep, new DeepLeaf("X", "Y2", "Z")));
        assertFalse(LookupAttributes.equal(deep, new DeepLeaf("X2", "Y", "Z")));
    }

    @Test
    public void leafTemplateMatchesADeepMixedChainEntryOnEachLevel() {
        Entry deep = new DeepLeaf("X", "Y", "Z");
        assertTrue(LookupAttributes.matches(new DeepLeaf(null, null, "Z"), deep));
        assertFalse(LookupAttributes.matches(new DeepLeaf(null, null, "Q"), deep));
        assertTrue(LookupAttributes.matches(new DeepLeaf(null, "Y", null), deep));
        assertFalse(LookupAttributes.matches(new DeepLeaf(null, "N", null), deep));
    }

    @Test
    public void publicFieldOutsideEntryFormIsNotCompared() {
        assertTrue(LookupAttributes.equal(new ComputedEntry("w", "n1"), new ComputedEntry("w", "n2")));
        assertTrue(LookupAttributes.matches(new ComputedEntry(null, "n1"), new ComputedEntry("w", "n2")));
        assertFalse(LookupAttributes.equal(new ComputedEntry("w", "n1"), new ComputedEntry("v", "n1")));
    }

    @Test
    public void locationFloorTemplateMatchesALegacySubclassOfLocation() {
        // Location's entryForm() order is floor, room, building (not alphabetical).
        assertTrue(LookupAttributes.matches(new Location("1", null, null),
                new SubLocation("1", "101", "A", "W")));
        assertFalse(LookupAttributes.matches(new Location("2", null, null),
                new SubLocation("1", "101", "A", "W")));
    }

    @Test
    public void fullLocationTemplateMatchesALegacySubclassOfLocation() {
        assertTrue(LookupAttributes.matches(new Location("1", "101", "A"),
                new SubLocation("1", "101", "A", "W")));
    }

    @Test
    public void buildingTemplateDoesNotMatchTheRoomValueOfALegacySubclass() {
        assertFalse(LookupAttributes.matches(new Location(null, null, "101"),
                new SubLocation("1", "101", "A", "W")));
        assertTrue(LookupAttributes.matches(new Location(null, null, "A"),
                new SubLocation("1", "101", "A", "W")));
    }

    @Test
    public void deleteByLocationTemplateRemovesALegacySubclassOfLocation() {
        Entry[] r = LookupAttributes.modify(
                arr(new SubLocation("1", "101", "A", "W")),
                arr(new Location(null, null, "A")),
                new Entry[] { null });
        assertEquals(0, r.length);
    }

    @Test
    public void legacySubclassOfLocationIsComparedOnItsOwnFieldToo() {
        assertTrue(LookupAttributes.equal(new SubLocation("1", "101", "A", "W"),
                new SubLocation("1", "101", "A", "W")));
        assertFalse(LookupAttributes.equal(new SubLocation("1", "101", "A", "W"),
                new SubLocation("1", "101", "A", "X")));
        assertFalse(LookupAttributes.equal(new SubLocation("1", "101", "A", "W"),
                new SubLocation("2", "101", "A", "W")));
    }

    @Test
    public void entriesDifferingOnlyInTheLegacySuperclassFieldAreNotEqual() {
        assertFalse(LookupAttributes.equal(new AnnSub("x", "b"), new AnnSub("y", "b")));
        assertTrue(LookupAttributes.equal(new AnnSub("x", "b"), new AnnSub("x", "b")));
        Entry[] r = LookupAttributes.add(arr(new AnnSub("x", "b")), arr(new AnnSub("y", "b")));
        assertEquals("add keeps both: they differ in the inherited field", 2, r.length);
    }

    @Test
    public void legacySuperclassTemplateMatchesOnItsOwnFieldNotTheWireField() {
        LegacyBase tmpl = new LegacyBase();
        tmpl.a = "x";
        assertTrue(LookupAttributes.matches(tmpl, new AnnSub("x", "q")));
        assertFalse(LookupAttributes.matches(tmpl, new AnnSub("q", "x")));
    }

    @Test
    public void sameClassLocationKeepsItsFieldOrderForEqualAndMatches() {
        assertTrue(LookupAttributes.equal(new Location("1", "2", "3"), new Location("1", "2", "3")));
        assertFalse(LookupAttributes.equal(new Location("1", "2", "3"), new Location("1", "2", "4")));
        assertTrue(LookupAttributes.matches(new Location(null, "2", null), new Location("1", "2", "3")));
        assertFalse(LookupAttributes.matches(new Location(null, "3", null), new Location("1", "2", "3")));
    }

    @Test
    public void legacyFinalFieldIsNotCompared() {
        assertTrue(LookupAttributes.equal(new WithFinal("v", "f1"), new WithFinal("v", "f2")));
        assertFalse(LookupAttributes.equal(new WithFinal("v", "f1"), new WithFinal("w", "f1")));
        assertTrue(LookupAttributes.matches(new WithFinal("v", "f1"), new WithFinal("v", "f2")));
    }

    // ── check(): the exception texts (built with StringBuilder, unchanged) ──

    static class NotPublicEntry extends AbstractEntry {
        public NotPublicEntry() {}
    }

    /** Legacy entry with a primitive public non-final field. */
    public static class PrimitiveEntry extends AbstractEntry {
        public int count;

        public PrimitiveEntry() {}
    }

    /** Legacy entry with no public no-arg constructor. */
    public static class NoDefaultCtorEntry extends AbstractEntry {
        public String s;

        public NoDefaultCtorEntry(String s) {
            this.s = s;
        }
    }

    private static String checkMessage(Entry e) {
        try {
            LookupAttributes.check(arr(e), false);
        } catch (IllegalArgumentException ex) {
            return ex.getMessage();
        }
        fail("check accepted " + e.getClass().getName());
        return null;
    }

    @Test
    public void checkMessagesNameTheClassAndTheProblem() {
        assertEquals("entry class " + NotPublicEntry.class.getName() + " is not public",
                checkMessage(new NotPublicEntry()));
        assertEquals("entry class " + PrimitiveEntry.class.getName() + " has a primitive field",
                checkMessage(new PrimitiveEntry()));
        assertEquals("entry class " + NoDefaultCtorEntry.class.getName()
                + " does not have a public no-arg constructor",
                checkMessage(new NoDefaultCtorEntry("x")));
    }

    // ── a real record (needs a JDK that compiles records) ──────────────────

    private static final String REC_SOURCE = new StringBuilder()
        .append("import net.jini.core.entry.*;\n")
        .append("import java.io.IOException;\n")
        .append("@SerialEntry public record Rec(String name) implements Entry {\n")
        .append("  public Rec(GetEntryArg arg) throws IOException {\n")
        .append("    this(arg.get(\"name\", null, String.class));\n")
        .append("  }\n")
        .append("  public static EntryWireField[] entryForm() {\n")
        .append("    return new EntryWireField[] { new EntryWireField(\"name\", String.class) };\n")
        .append("  }\n")
        .append("  public static void serialize(PutEntryArg arg, Rec r) throws IOException {\n")
        .append("    arg.put(\"name\", r.name());\n")
        .append("    arg.writeArgs();\n")
        .append("  }\n")
        .append("}\n").toString();

    private Class<?> compileRecord() throws Exception {
        String spec = System.getProperty("java.specification.version");
        int major = spec.startsWith("1.") ? Integer.parseInt(spec.substring(2)) : Integer.parseInt(spec);
        JavaCompiler jc = ToolProvider.getSystemJavaCompiler();
        Assume.assumeTrue("records need Java 16+ and a JDK compiler", major >= 16 && jc != null);
        Path src = tmp.newFolder("src").toPath();
        Path out = tmp.newFolder("out").toPath();
        Path file = src.resolve("Rec.java");
        Files.write(file, REC_SOURCE.getBytes(StandardCharsets.UTF_8));
        String cp = Paths.get(Entry.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int rc = jc.run(null, null, err, "-proc:none", "-nowarn", "-d", out.toString(),
                "-cp", cp, file.toString());
        if (rc != 0) fail(err.toString());
        URLClassLoader l = new URLClassLoader(new URL[] { out.toUri().toURL() },
                LookupAttributesRecordEntryTest.class.getClassLoader());
        return l.loadClass("Rec");
    }

    private static Entry rec(Class<?> c, String name) throws Exception {
        return (Entry) c.getConstructor(String.class).newInstance(name);
    }

    @Test
    public void realRecordsAreDistinguishedByAdd() throws Exception {
        Class<?> c = compileRecord();
        assertTrue("fixture really is a record with no public fields",
                "java.lang.Record".equals(c.getSuperclass().getName()) && c.getFields().length == 0);
        Entry[] r = LookupAttributes.add(arr(rec(c, "a")), arr(rec(c, "b"), rec(c, "a")));
        assertEquals(2, r.length);
    }

    @Test
    public void realRecordsAreDistinguishedByEqualMatchesModifyDelete() throws Exception {
        Class<?> c = compileRecord();
        Entry a = rec(c, "a");
        Entry b = rec(c, "b");
        assertFalse(LookupAttributes.equal(a, b));
        assertTrue(LookupAttributes.equal(a, rec(c, "a")));
        assertTrue(LookupAttributes.matches(rec(c, null), b));
        assertFalse(LookupAttributes.matches(rec(c, "a"), b));
        Entry[] modified = LookupAttributes.modify(arr(a, b), arr(rec(c, "a")), arr(rec(c, "z")));
        assertEquals(rec(c, "z"), modified[0]);
        assertEquals(rec(c, "b"), modified[1]);
        Entry[] deleted = LookupAttributes.modify(arr(a, b), arr(rec(c, "a")), new Entry[] { null });
        assertEquals(1, deleted.length);
        assertEquals(rec(c, "b"), deleted[0]);
    }
}
