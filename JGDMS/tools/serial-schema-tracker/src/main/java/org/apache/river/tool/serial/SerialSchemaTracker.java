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
package org.apache.river.tool.serial;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Tracks serialization-schema evolution across releases.
 *
 * <p>Two axes (see {@code docs/JGDMS-API-Compatibility-Accepted-Breaks.md}):
 * <ul>
 *   <li><b>Entry mode &mdash; GATE.</b> For {@code @SerialEntry} classes the
 *       64-bit registrar type hash is obtained from the <i>runtime</i>
 *       {@code org.apache.river.reggie.proxy.ClassMapper} (so it is
 *       bit-identical to the registrar, including the superclass-hash chain).
 *       A hash change between the golden file and the current build is a
 *       breaking change (stored entries become invisible &mdash; STD-005
 *       RULE-7) and fails the build under {@code --fail-on-change}.</li>
 *   <li><b>{@code @AtomicSerial} mode &mdash; CLASSIFIED.</b> ASM extracts the
 *       {@code serialForm()} / {@code entryForm()} (name,type) schema and
 *       field-level drift is classified by severity:
 *       <ul>
 *         <li><b>ADD &mdash; informative.</b> The {@code @AtomicSerial} schema
 *             is designed to evolve by field addition via defaulted
 *             {@code GetArg.get}; new fields read as absent/default from old
 *             streams.</li>
 *         <li><b>RETYPE &mdash; GATE.</b> Retyping an existing field breaks
 *             typed {@code GetArg.get} reads of streams written by earlier
 *             versions (the break class that forced the DerThrowableForm
 *             twin-class approach instead of retyping ThrowableSerializer
 *             in place). Fails the build under {@code --fail-on-change}.</li>
 *         <li><b>REMOVE &mdash; GATE.</b> Removing a field breaks readers
 *             that require it. Fails the build under
 *             {@code --fail-on-change}. (A field rename appears as
 *             REMOVE+ADD and therefore gates.)</li>
 *         <li><b>REORDER &mdash; informative.</b> Same (name,type) set in a
 *             different order; fields are read by name.</li>
 *       </ul>
 *       Whole-class disappearance from the scan stays informative: the tool
 *       cannot distinguish a deleted class from a module that simply was not
 *       built in this reactor run.</li>
 * </ul>
 *
 * <p><b>Override for intentional changes:</b> regenerate the golden file
 * ({@code check-serial-schema.sh --regenerate}, or run this tool in
 * {@code generate} mode) after a full build, and commit it together with the
 * change and its migration rationale.
 *
 * <p><b>Undeclared reads &mdash; GATE.</b> {@code GetArg} resolves a field name in the
 * serial namespace of the class whose code calls {@code get} or {@code defaulted}. A
 * class that reads a name its own {@code serialForm()} does not declare, a superclass
 * field for instance, therefore receives the default ({@code null}, {@code 0}) on every
 * decode: its invariant check then refuses every object, or passes without seeing the
 * value. Every such read in an {@code @AtomicSerial} class fails the gate. Not seen:
 * reads made by a class that is not itself {@code @AtomicSerial} (a helper handed the
 * {@code GetArg} resolves to its caller), and names that are not compile time constants,
 * which are listed as {@code ?} lines and do not fail.
 *
 * <p>Usage:
 * <pre>
 *   generate --golden &lt;file&gt; --scan &lt;classesDir&gt; [--scan &lt;dir&gt;]...
 *   check    --golden &lt;file&gt; --scan &lt;classesDir&gt; [--scan &lt;dir&gt;]... [--fail-on-change]
 *            [--allow-reads &lt;file&gt;]
 * </pre>
 * Run with the scanned classes <i>and</i> {@code reggie-dl} (plus their
 * dependencies) on the classpath; the Entry hash is computed reflectively.
 */
public final class SerialSchemaTracker {

    private static final String SERIAL_ENTRY  = "Lnet/jini/core/entry/SerialEntry;";
    private static final String ATOMIC_SERIAL = "Lorg/apache/river/api/io/AtomicSerial;";
    private static final String GET_ARG       = "org/apache/river/api/io/AtomicSerial$GetArg";
    private static final String GET_ARG_TYPE  = "Lorg/apache/river/api/io/AtomicSerial$GetArg;";
    private static final String RETURNS_GET_ARG = ")Lorg/apache/river/api/io/AtomicSerial$GetArg;";

    enum Kind { ENTRY, ATOMIC }

    static final class Schema {
        final String fqcn;
        Kind kind;
        final List<String> fields = new ArrayList<String>();
        long hash;
        boolean hasHash;
        String note = "";
        /** {@code method: name} for each read of a name this class does not declare. */
        final List<String> undeclaredReads = new ArrayList<String>();
        /** Methods holding a read whose name is not a compile time constant. */
        final List<String> unresolvedReads = new ArrayList<String>();
        Schema(String fqcn) { this.fqcn = fqcn; }
    }

    // ---------------------------------------------------------------- ASM scan

    static final class Scan extends ClassVisitor {
        boolean isEntry, isAtomic;
        final List<String> fields = new ArrayList<String>();
        /** Every string constant in {@code serialForm()}: the names this class declares. */
        final Set<String> formNames = new LinkedHashSet<String>();
        /** {method, name} for each {@code GetArg} read; a {@code null} name is not constant. */
        final List<String[]> reads = new ArrayList<String[]>();
        Scan() { super(Opcodes.ASM9); }
        @Override public AnnotationVisitor visitAnnotation(String desc, boolean visible) {
            if (SERIAL_ENTRY.equals(desc))       isEntry = true;
            else if (ATOMIC_SERIAL.equals(desc)) isAtomic = true;
            return null;
        }
        @Override public MethodVisitor visitMethod(int a, String name, String desc,
                                                   String sig, String[] ex) {
            boolean ef = "entryForm".equals(name)  && desc.endsWith("Lnet/jini/core/entry/EntryWireField;");
            boolean sf = "serialForm".equals(name) && desc.contains("SerialForm;");
            if (ef) return new FormReader(fields, null);
            if (sf) return new FormReader(fields, formNames);
            return new ReadCollector(name, reads);
        }

        /** Adds the reads of names absent from {@code serialForm()} to {@code schema}. */
        void reportReads(Schema schema) {
            for (String[] read : reads) {
                if (read[1] == null) {
                    schema.unresolvedReads.add(read[0]);
                } else if (!formNames.contains(read[1])) {
                    schema.undeclaredReads.add(new StringBuilder(read[0]).append(": ")
                            .append(read[1]).toString());
                }
            }
        }
    }

    /**
     * Records the field names a method passes to {@code GetArg}. A constant name is the
     * {@code LDC} that directly follows the instruction pushing the {@code GetArg} reference: a
     * local load, or a call or field read yielding a {@code GetArg}. For
     * {@code validateInvariants} it is each string stored into the names array. A variable in
     * the name position discards the constant seen before, so a read is never attributed to an
     * earlier one.
     */
    static final class ReadCollector extends MethodVisitor {
        private final String method;
        private final List<String[]> out;
        private final List<String> arrayNames = new ArrayList<String>();
        private boolean afterLoad, inElement;
        private String pending;

        ReadCollector(String method, List<String[]> out) {
            super(Opcodes.ASM9);
            this.method = method;
            this.out = out;
        }

        private void other() { afterLoad = false; inElement = false; }

        @Override public void visitVarInsn(int op, int var) {
            if (afterLoad && op == Opcodes.ALOAD) pending = null;
            other();
            afterLoad = op == Opcodes.ALOAD;
        }
        @Override public void visitInsn(int op) {
            boolean constantIndex = op >= Opcodes.ICONST_0 && op <= Opcodes.ICONST_5;
            afterLoad = false;
            inElement = op == Opcodes.DUP || (inElement && constantIndex);
        }
        @Override public void visitIntInsn(int op, int operand) { afterLoad = false; }
        @Override public void visitFieldInsn(int op, String owner, String name, String desc) {
            if (afterLoad && op == Opcodes.GETSTATIC) pending = null;
            other();
            afterLoad = desc.equals(GET_ARG_TYPE);
        }
        @Override public void visitTypeInsn(int op, String type) { other(); }
        @Override public void visitLdcInsn(Object cst) {
            if (cst instanceof String) {
                if (afterLoad) pending = (String) cst;
                if (inElement) arrayNames.add((String) cst);
            }
            other();
        }
        @Override public void visitMethodInsn(int op, String owner, String name, String desc, boolean itf) {
            other();
            afterLoad = desc.endsWith(RETURNS_GET_ARG);
            if (!GET_ARG.equals(owner)) return;
            if ("validateInvariants".equals(name)) {
                for (String field : arrayNames) out.add(new String[]{method, field});
                arrayNames.clear();
            } else if (("get".equals(name) || "defaulted".equals(name))
                    && desc.startsWith("(Ljava/lang/String;")) {
                out.add(new String[]{method, pending});
                pending = null;
            }
        }
    }

    /** Captures (name,type) pairs from {@code new EntryWireField(..)/new SerialForm(..)}. */
    static final class FormReader extends MethodVisitor {
        final List<String> out;
        final Set<String> names;
        String pendName, pendType;
        FormReader(List<String> out, Set<String> names) { super(Opcodes.ASM9); this.out = out; this.names = names; }
        @Override public void visitLdcInsn(Object cst) {
            if (names != null && cst instanceof String) names.add((String) cst);
            if (cst instanceof String)      pendName = (String) cst;
            else if (cst instanceof Type)   pendType = typeName((Type) cst);
        }
        @Override public void visitFieldInsn(int op, String owner, String name, String desc) {
            if (op == Opcodes.GETSTATIC && "TYPE".equals(name)) pendType = primName(owner);
        }
        @Override public void visitMethodInsn(int op, String owner, String name, String desc, boolean itf) {
            if (op == Opcodes.INVOKESPECIAL && "<init>".equals(name)
                    && (owner.endsWith("EntryWireField") || owner.endsWith("SerialForm"))) {
                if (pendName != null) out.add(new StringBuilder().append(pendName).append(":")
                        .append((pendType == null ? "?" : pendType)).toString());
                pendName = null; pendType = null;
            }
        }
    }

    static String typeName(Type t) {
        if (t.getSort() == Type.ARRAY) return t.getDescriptor().replace('/', '.'); // Class.getName() form
        return t.getClassName();
    }
    static String primName(String wrapperOwner) {
        switch (wrapperOwner) {
            case "java/lang/Integer":   return "int";
            case "java/lang/Long":      return "long";
            case "java/lang/Boolean":   return "boolean";
            case "java/lang/Byte":      return "byte";
            case "java/lang/Character": return "char";
            case "java/lang/Short":     return "short";
            case "java/lang/Float":     return "float";
            case "java/lang/Double":    return "double";
            case "java/lang/Void":      return "void";
            default:                    return "?";
        }
    }

    // ----------------------------------------------- registrar hash (runtime)

    private static Method toEntryClassBase;
    private static Field eclassField, hashField;

    /** The registrar's 64-bit @SerialEntry type hash, via runtime ClassMapper. */
    static long registrarHash(Class<?> c) throws Exception {
        if (toEntryClassBase == null) {
            Class<?> cm = Class.forName("org.apache.river.reggie.proxy.ClassMapper");
            toEntryClassBase = cm.getDeclaredMethod("toEntryClassBase", Class.class);
            toEntryClassBase.setAccessible(true);
        }
        Object ecb = toEntryClassBase.invoke(null, c);
        if (eclassField == null) {
            eclassField = ecb.getClass().getDeclaredField("eclass");
            eclassField.setAccessible(true);
        }
        Object ec = eclassField.get(ecb);
        if (hashField == null) {
            hashField = ec.getClass().getDeclaredField("hash");
            hashField.setAccessible(true);
        }
        return hashField.getLong(ec);
    }

    // ------------------------------------------------- field-drift classifier

    enum ChangeKind { ADD, RETYPE, REMOVE, REORDER }

    static final class FieldChange {
        final ChangeKind kind;
        final String name;      // null for REORDER
        final String oldType;   // null for ADD/REORDER
        final String newType;   // null for REMOVE/REORDER
        FieldChange(ChangeKind kind, String name, String oldType, String newType) {
            this.kind = kind; this.name = name; this.oldType = oldType; this.newType = newType;
        }
        /** RETYPE and REMOVE break reads of streams written by earlier versions. */
        boolean breaking() { return kind == ChangeKind.RETYPE || kind == ChangeKind.REMOVE; }
    }

    /** Parses a comma-separated "name:type, name:type" field list, preserving order. */
    static Map<String, String> parseFields(String s) {
        Map<String, String> m = new LinkedHashMap<String, String>();
        for (String f : s.split(",")) {
            f = f.trim();
            if (f.isEmpty()) continue;
            int i = f.indexOf(':');
            m.put(i < 0 ? f : f.substring(0, i), i < 0 ? "?" : f.substring(i + 1));
        }
        return m;
    }

    /**
     * Classifies drift between two field lists. Fields are matched by name:
     * present-in-old-only is REMOVE, present-in-new-only is ADD, same name
     * with a different type is RETYPE (a rename therefore classifies as
     * REMOVE+ADD, which gates). If the (name,type) sets are identical but the
     * order differs, the single result is REORDER.
     */
    static List<FieldChange> diffFields(String oldFields, String newFields) {
        Map<String, String> o = parseFields(oldFields);
        Map<String, String> n = parseFields(newFields);
        List<FieldChange> out = new ArrayList<FieldChange>();
        for (Map.Entry<String, String> e : o.entrySet()) {
            String nt = n.get(e.getKey());
            if (nt == null) {
                out.add(new FieldChange(ChangeKind.REMOVE, e.getKey(), e.getValue(), null));
            } else if (!nt.equals(e.getValue())) {
                out.add(new FieldChange(ChangeKind.RETYPE, e.getKey(), e.getValue(), nt));
            }
        }
        for (Map.Entry<String, String> e : n.entrySet()) {
            if (!o.containsKey(e.getKey())) {
                out.add(new FieldChange(ChangeKind.ADD, e.getKey(), null, e.getValue()));
            }
        }
        if (out.isEmpty() && !o.toString().equals(n.toString())) {
            out.add(new FieldChange(ChangeKind.REORDER, null, null, null));
        }
        return out;
    }

    // ----------------------------------------------------------------- driver

    /**
     * Caps the class-file major version so an older ASM can parse newer JDK
     * bytecode. Safe here: we read only annotations and constant operands,
     * which are version-independent. (JDK 25 = major 69; ASM 9.7.1 reads <= 67.)
     */
    static void capClassVersion(byte[] b) {
        if (b.length < 8) return;
        int major = ((b[6] & 0xFF) << 8) | (b[7] & 0xFF);
        if (major > 67) { b[6] = 0; b[7] = 52; }   // present as Java 8 for parsing
    }

    static Map<String, Schema> scan(List<Path> dirs) throws IOException {
        Map<String, Schema> out = new TreeMap<String, Schema>();
        for (Path dir : dirs) {
            if (!Files.isDirectory(dir)) continue;
            final List<Path> classFiles = new ArrayList<Path>();
            Files.walk(dir).filter(p -> p.toString().endsWith(".class")).forEach(classFiles::add);
            for (Path p : classFiles) {
                byte[] b = Files.readAllBytes(p);
                capClassVersion(b);   // tolerate JDK-newer-than-ASM bytecode (we read only structure)
                ClassReader cr;
                try {
                    cr = new ClassReader(b);
                } catch (RuntimeException e) {
                    System.err.println(new StringBuilder("  (skip unreadable ").append(p).append(": ").append(e.getMessage())
                            .append(")").toString());
                    continue;
                }
                Scan s = new Scan();
                // Keep method code (no SKIP_CODE): FormReader needs the instruction stream.
                cr.accept(s, ClassReader.SKIP_FRAMES | ClassReader.SKIP_DEBUG);
                if (!s.isEntry && !s.isAtomic) continue;
                Schema sch = new Schema(cr.getClassName().replace('/', '.'));
                sch.kind = s.isEntry ? Kind.ENTRY : Kind.ATOMIC;
                sch.fields.addAll(s.fields);
                if (s.isAtomic) s.reportReads(sch);
                out.put(sch.fqcn, sch);
            }
        }
        return out;
    }

    static void resolveHashes(Map<String, Schema> m) {
        for (Schema s : m.values()) {
            if (s.kind != Kind.ENTRY) continue;
            try {
                s.hash = registrarHash(Class.forName(s.fqcn));
                s.hasHash = true;
            } catch (Throwable t) {
                s.note = new StringBuilder("no-registrar-hash (").append(rootMsg(t)).append(")").toString();
            }
        }
    }

    static String rootMsg(Throwable t) {
        Throwable r = t;
        while (r.getCause() != null) r = r.getCause();
        StringBuilder sb = new StringBuilder(r.getClass().getSimpleName());
        if (r.getMessage() != null) sb.append(": ").append(r.getMessage());
        return sb.toString();
    }

    static String line(Schema s) {
        String fields = String.join(", ", s.fields);
        if (s.kind == Kind.ENTRY) {
            return new StringBuilder("ENTRY  ").append(s.fqcn).append("  ")
                    .append((s.hasHash ? Long.toString(s.hash) : "?")).append("  | ").append(fields).toString();
        }
        return new StringBuilder("ATOMIC ").append(s.fqcn).append("  -  | ").append(fields).toString();
    }

    static void writeGolden(Path f, Map<String, Schema> m) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("# JGDMS serial-schema golden file. ENTRY hash is the registrar type hash (STD-005 RULE-7).\n");
        for (Schema s : m.values()) sb.append(line(s)).append('\n');
        Files.write(f, sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    static Map<String, String> readGolden(Path f) throws IOException {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (!Files.exists(f)) return out;
        for (String ln : Files.readAllLines(f, StandardCharsets.UTF_8)) {
            if (ln.startsWith("#") || ln.trim().isEmpty()) continue;
            String[] t = ln.trim().split("\\s+", 4);   // KIND fqcn hash | fields...
            if (t.length >= 3) out.put(t[1], ln.trim());
        }
        return out;
    }

    static String hashOf(String goldenLine) {
        String[] t = goldenLine.split("\\s+", 4);
        return t.length >= 3 ? t[2] : "?";
    }

    /**
     * Prints every undeclared and every unresolved read.
     *
     * @param allowed accepted reads, each {@code class.method: name}
     * @return the number of undeclared reads that are not accepted
     */
    static int printReads(Map<String, Schema> m, Set<String> allowed) {
        int undeclared = 0;
        for (Schema s : m.values()) {
            for (String read : s.undeclaredReads) {
                String site = new StringBuilder(s.fqcn).append('.').append(read).toString();
                if (allowed.contains(site)) {
                    System.out.println(new StringBuilder("  = ALLOWED   ").append(site).toString());
                    continue;
                }
                System.out.println(new StringBuilder("  ! UNDECLARED ").append(site)
                        .append("  *** BROKEN (not in this class's serialForm(): always reads as absent)")
                        .toString());
                undeclared++;
            }
            for (String method : s.unresolvedReads) {
                System.out.println(new StringBuilder("  ? READNAME   ").append(s.fqcn).append('.').append(method)
                        .append("  (name is not a constant: not checked)").toString());
            }
        }
        return undeclared;
    }

    /** The accepted reads: one per line, {@code #} starting a comment. */
    static Set<String> readAllowed(Path f) throws IOException {
        Set<String> out = new LinkedHashSet<String>();
        for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
            int comment = line.indexOf('#');
            String site = (comment < 0 ? line : line.substring(0, comment)).trim();
            if (!site.isEmpty()) out.add(site);
        }
        return out;
    }

    public static void main(String[] args) throws Exception {
        String mode = args.length > 0 ? args[0] : "";
        Path golden = null;
        List<Path> scan = new ArrayList<Path>();
        boolean failOnChange = false;
        Set<String> allowedReads = new LinkedHashSet<String>();
        for (int i = 1; i < args.length; i++) {
            switch (args[i]) {
                case "--golden":        golden = Paths.get(args[++i]); break;
                case "--scan":          scan.add(Paths.get(args[++i])); break;
                case "--fail-on-change": failOnChange = true; break;
                case "--allow-reads":    allowedReads.addAll(readAllowed(Paths.get(args[++i]))); break;
                default: System.err.println(new StringBuilder("unknown arg: ").append(args[i]).toString()); System.exit(2);
            }
        }
        if (golden == null || scan.isEmpty() || (!"generate".equals(mode) && !"check".equals(mode))) {
            System.err.println(new StringBuilder("usage: (generate|check) --golden <file> --scan <dir> [--scan <dir>]... ")
                    .append("[--fail-on-change] [--allow-reads <file>]").toString());
            System.exit(2);
        }

        Map<String, Schema> cur = scan(scan);
        resolveHashes(cur);
        int undeclared = printReads(cur, allowedReads);

        if ("generate".equals(mode)) {
            writeGolden(golden, cur);
            int entries = 0, atomic = 0;
            for (Schema s : cur.values()) { if (s.kind == Kind.ENTRY) entries++; else atomic++; }
            System.out.println(new StringBuilder("Wrote ").append(golden).append(": ").append(entries)
                    .append(" @SerialEntry, ").append(atomic).append(" @AtomicSerial.").toString());
            System.exit(0);
        }

        // check
        Map<String, String> old = readGolden(golden);
        TreeSet<String> all = new TreeSet<String>();
        all.addAll(old.keySet());
        for (String k : cur.keySet()) all.add(k);

        int gateFailures = undeclared, infoChanges = 0;
        for (String fqcn : all) {
            String o = old.get(fqcn);
            Schema c = cur.get(fqcn);
            boolean isEntry = (c != null && c.kind == Kind.ENTRY) || (o != null && o.startsWith("ENTRY"));
            if (o == null) {
                System.out.println(new StringBuilder("  + ADDED   ").append(fqcn)
                        .append((isEntry ? " (new @SerialEntry — ok)" : " (new @AtomicSerial)")).toString());
            } else if (c == null) {
                System.out.println(new StringBuilder("  - REMOVED ").append(fqcn)
                        .append((isEntry ? "  *** ENTRY removed"
                        : "  (informative - class deleted or module not built)"))
                        .toString());
                if (isEntry) gateFailures++;
            } else {
                String oldHash = hashOf(o);
                String newHash = c.hasHash ? Long.toString(c.hash) : "?";
                String oldFields = o.contains("|") ? o.substring(o.indexOf('|') + 1).trim() : "";
                String newFields = String.join(", ", c.fields);
                if (c.kind == Kind.ENTRY && !oldHash.equals(newHash)) {
                    System.out.println(new StringBuilder("  ! HASH    ").append(fqcn).append("  ").append(oldHash)
                            .append(" -> ").append(newHash).append("  *** BREAKING (stored entries invisible)  [")
                            .append(oldFields).append(" -> ").append(newFields).append("]").toString());
                    gateFailures++;
                } else if (!oldFields.equals(newFields)) {
                    List<FieldChange> changes = diffFields(oldFields, newFields);
                    if (c.kind == Kind.ENTRY || changes.isEmpty()) {
                        // ENTRY wire compatibility is governed by the hash (unchanged here).
                        System.out.println(new StringBuilder("  ~ SCHEMA  ").append(fqcn).append("  [").append(oldFields)
                                .append(" -> ").append(newFields).append("]  (informative)").toString());
                        infoChanges++;
                    } else {
                        boolean breaking = false;
                        for (FieldChange fc : changes) if (fc.breaking()) breaking = true;
                        System.out.println(new StringBuilder(breaking ? "  ! SCHEMA  " : "  ~ SCHEMA  ").append(fqcn).toString());
                        for (FieldChange fc : changes) {
                            switch (fc.kind) {
                                case ADD:
                                    System.out.println(new StringBuilder("      + ADD     ").append(fc.name).append(":")
                                            .append(fc.newType)
                                            .append("  (informative - evolves via defaulted GetArg.get)")
                                            .toString());
                                    break;
                                case RETYPE:
                                    System.out.println(new StringBuilder("      ! RETYPE  ").append(fc.name).append("  ")
                                            .append(fc.oldType).append(" -> ").append(fc.newType)
                                            .append("  *** BREAKING (typed GetArg.get of old streams fails)")
                                            .toString());
                                    gateFailures++;
                                    break;
                                case REMOVE:
                                    System.out.println(new StringBuilder("      ! REMOVE  ").append(fc.name).append(":")
                                            .append(fc.oldType)
                                            .append("  *** BREAKING (readers requiring the field break)")
                                            .toString());
                                    gateFailures++;
                                    break;
                                case REORDER:
                                    System.out.println("      ~ REORDER  (informative - fields are read by name)");
                                    break;
                            }
                        }
                        if (!breaking) infoChanges++;
                    }
                }
            }
        }
        for (Schema s : cur.values()) if (s.kind == Kind.ENTRY && !s.hasHash)
            System.out.println(new StringBuilder("  ? NOHASH  ").append(s.fqcn).append("  ").append(s.note).toString());

        System.out.println();
        System.out.println(new StringBuilder("Summary: ").append(gateFailures).append(" breaking (gate), ")
                .append(infoChanges).append(" informative schema change(s).").toString());
        if (gateFailures > 0 && failOnChange) {
            System.out.println("GATE: FAIL");
            System.out.println("If a breaking schema change above is intentional, regenerate the golden from a FULL build");
            System.out.println("(check-serial-schema.sh --regenerate) and commit it with the migration rationale.");
            System.out.println("An UNDECLARED read is a defect: read the field in the class that declares it.");
            System.exit(1);
        }
        System.out.println("GATE: PASS");
        System.exit(0);
    }

    private SerialSchemaTracker() {}
}
