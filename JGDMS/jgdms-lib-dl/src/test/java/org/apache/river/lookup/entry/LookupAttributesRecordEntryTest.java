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
import net.jini.lookup.entry.Comment;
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
