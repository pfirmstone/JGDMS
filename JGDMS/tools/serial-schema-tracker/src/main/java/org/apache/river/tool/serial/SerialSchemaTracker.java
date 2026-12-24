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
import java.util.Collections;
import java.util.HashMap;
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
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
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
 *       RULE-7) and fails the build under {@code --fail-on-change}. So does a
 *       class that gains or loses {@code @SerialEntry}: the annotation changes
 *       how the registrar hashes it. So that a gain can be told from a new
 *       class, the golden file also lists (as {@code PLAIN}) every public
 *       {@code Entry} class that carries neither annotation.</li>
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
 * value. Every such read in an {@code @AtomicSerial} class fails the gate, and so does a read
 * whose name is not a constant where it is read (a variable, a call, a non-constant field): the
 * gate cannot check it. So does any read in a class whose {@code serialForm()} takes its array
 * from elsewhere, since the declared names cannot be seen. Not seen: reads made by a class that
 * is not itself {@code @AtomicSerial}, a nested one included (a helper handed the
 * {@code GetArg} resolves to its caller).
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
    private static final String SERIAL_FORMS  = "[Lorg/apache/river/api/io/AtomicSerial$SerialForm;";
    private static final String RETURNS_SERIAL_FORMS = ")[Lorg/apache/river/api/io/AtomicSerial$SerialForm;";
    private static final String ENTRY = "net/jini/core/entry/Entry";

    /** PLAIN: a public Entry class with neither annotation; only its name is recorded. */
    enum Kind { ENTRY, ATOMIC, PLAIN }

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
        /** Set when there are reads and {@code serialForm()} does not build its own array. */
        boolean formElsewhere;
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
        /** {@code serialForm()} hands out an array it does not build. */
        boolean arrayFromElsewhere;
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
            if (ef) return new FormReader(fields, null, null);
            if (sf) return new FormReader(fields, formNames, this);
            return new ReadCollector(name, reads);
        }

        /** Adds the reads of names absent from {@code serialForm()} to {@code schema}. */
        void reportReads(Schema schema) {
            if (arrayFromElsewhere && !reads.isEmpty()) {
                schema.formElsewhere = true;
                return;
            }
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

    /** A value on the operand stack, as far as the read names need it. */
    static final class Value {
        final int size;
        /** The constants it can be, or {@code null} when it is not known to be a constant. */
        final Set<String> constants;
        /** For an array created in this method, what was stored in it. */
        final List<Value> elements;

        Value(int size, Set<String> constants, List<Value> elements) {
            this.size = size;
            this.constants = constants;
            this.elements = elements;
        }
    }

    private static final Value ONE = new Value(1, null, null);
    private static final Value TWO = new Value(2, null, null);

    /**
     * Records the field names a method passes to {@code GetArg}, by following the operand stack:
     * the name is whatever the stack holds in the name position at the call, whichever calls,
     * allocations or branches built the other arguments. A name is taken from nowhere else, so a
     * read is never attributed to a constant that was passed to something else. The two arms of a
     * ternary are joined, so both its names are checked. Local variables are not followed: a name
     * held in one is reported as not constant.
     */
    static final class ReadCollector extends MethodVisitor {
        private final String method;
        private final List<String[]> out;
        private List<Value> stack = new ArrayList<Value>();
        private boolean reachable = true;
        private final Map<Label, List<Value>> atLabel = new HashMap<Label, List<Value>>();

        ReadCollector(String method, List<String[]> out) {
            super(Opcodes.ASM9);
            this.method = method;
            this.out = out;
        }

        private void push(Value v) { stack.add(v); }

        private void push(int size) {
            if (size > 0) push(size == 2 ? TWO : ONE);
        }

        private Value pop() { return stack.isEmpty() ? ONE : stack.remove(stack.size() - 1); }

        private void pop(int values) {
            for (int i = 0; i < values; i++) pop();
        }

        private void end() {
            stack.clear();
            reachable = false;
        }

        private void jumpTo(Label label) {
            List<Value> there = atLabel.get(label);
            if (there == null) atLabel.put(label, new ArrayList<Value>(stack));
            else join(there, stack);
        }

        private static void join(List<Value> into, List<Value> from) {
            for (int i = 0; i < into.size() && i < from.size(); i++) {
                Value a = into.get(i), b = from.get(i);
                if (a == b) continue;
                if (a.constants != null && b.constants != null) {
                    Set<String> both = new LinkedHashSet<String>(a.constants);
                    both.addAll(b.constants);
                    into.set(i, new Value(a.size, both, null));
                } else {
                    into.set(i, a.size == 2 ? TWO : ONE);
                }
            }
        }

        @Override public void visitTryCatchBlock(Label start, Label end, Label handler, String type) {
            atLabel.put(handler, new ArrayList<Value>(Collections.singletonList(ONE)));
        }

        @Override public void visitLabel(Label label) {
            List<Value> there = atLabel.get(label);
            if (there != null) {
                if (reachable) join(there, stack);
                stack = new ArrayList<Value>(there);
            } else if (!reachable) {
                stack.clear();
            }
            reachable = true;
        }

        @Override public void visitJumpInsn(int op, Label label) {
            if (op >= Opcodes.IF_ICMPEQ && op <= Opcodes.IF_ACMPNE) pop(2);
            else if (op != Opcodes.GOTO && op != Opcodes.JSR) pop(1);
            jumpTo(label);
            if (op == Opcodes.GOTO) end();
        }

        @Override public void visitTableSwitchInsn(int min, int max, Label dflt, Label... labels) {
            switchTo(dflt, labels);
        }

        @Override public void visitLookupSwitchInsn(Label dflt, int[] keys, Label[] labels) {
            switchTo(dflt, labels);
        }

        private void switchTo(Label dflt, Label[] labels) {
            pop(1);
            jumpTo(dflt);
            for (Label label : labels) jumpTo(label);
            end();
        }

        @Override public void visitInsn(int op) {
            if (op >= Opcodes.IRETURN && op <= Opcodes.RETURN || op == Opcodes.ATHROW) {
                end();
            } else if (op >= Opcodes.ACONST_NULL && op <= Opcodes.DCONST_1) {
                boolean wide = op == Opcodes.LCONST_0 || op == Opcodes.LCONST_1
                        || op == Opcodes.DCONST_0 || op == Opcodes.DCONST_1;
                push(wide ? 2 : 1);
            } else if (op >= Opcodes.IALOAD && op <= Opcodes.SALOAD) {
                pop(2);
                push(op == Opcodes.LALOAD || op == Opcodes.DALOAD ? 2 : 1);
            } else if (op >= Opcodes.IASTORE && op <= Opcodes.SASTORE) {
                Value stored = pop();
                pop();
                Value array = pop();
                if (array.elements != null) array.elements.add(stored);
            } else if (op >= Opcodes.DUP && op <= Opcodes.DUP2_X2) {
                duplicate(op);
            } else if (op == Opcodes.POP) {
                pop(1);
            } else if (op == Opcodes.POP2) {
                if (pop().size == 1) pop();
            } else if (op == Opcodes.SWAP) {
                Value a = pop(), b = pop();
                push(a);
                push(b);
            } else if (op >= Opcodes.IADD && op <= Opcodes.DREM
                    || op >= Opcodes.ISHL && op <= Opcodes.LXOR) {
                int size = stack.size() > 1 ? stack.get(stack.size() - 2).size : 1;
                pop(2);
                push(size);
            } else if (op >= Opcodes.I2L && op <= Opcodes.I2S) {
                pop(1);
                push(op == Opcodes.I2L || op == Opcodes.I2D || op == Opcodes.F2L || op == Opcodes.F2D
                        || op == Opcodes.L2D || op == Opcodes.D2L ? 2 : 1);
            } else if (op >= Opcodes.LCMP && op <= Opcodes.DCMPG) {
                pop(2);
                push(1);
            } else if (op == Opcodes.MONITORENTER || op == Opcodes.MONITOREXIT) {
                pop(1);
            }
            // negations, ARRAYLENGTH and NOP leave the stack's shape as it is
        }

        /** DUP to DUP2_X2: copy the top one or two words and insert them further down. */
        private void duplicate(int op) {
            int words = op <= Opcodes.DUP_X2 ? 1 : 2;
            int skip = op <= Opcodes.DUP_X2 ? op - Opcodes.DUP : op - Opcodes.DUP2;
            List<Value> top = new ArrayList<Value>();
            for (int w = 0; w < words && !stack.isEmpty(); ) {
                Value v = pop();
                top.add(0, v);
                w += v.size;
            }
            List<Value> under = new ArrayList<Value>();
            for (int w = 0; w < skip && !stack.isEmpty(); ) {
                Value v = pop();
                under.add(0, v);
                w += v.size;
            }
            stack.addAll(top);
            stack.addAll(under);
            stack.addAll(top);
        }

        @Override public void visitIntInsn(int op, int operand) {
            if (op == Opcodes.NEWARRAY) pop(1);
            push(1);
        }

        @Override public void visitVarInsn(int op, int var) {
            if (op >= Opcodes.ISTORE && op <= Opcodes.ASTORE) pop(1);
            else if (op != Opcodes.RET) push(op == Opcodes.LLOAD || op == Opcodes.DLOAD ? 2 : 1);
        }

        @Override public void visitTypeInsn(int op, String type) {
            if (op == Opcodes.NEW) {
                push(1);
            } else if (op == Opcodes.ANEWARRAY) {
                pop(1);
                push(new Value(1, null, new ArrayList<Value>()));
            } else if (op == Opcodes.INSTANCEOF) {
                pop(1);
                push(1);
            }
        }

        @Override public void visitMultiANewArrayInsn(String desc, int dimensions) {
            pop(dimensions);
            push(1);
        }

        @Override public void visitFieldInsn(int op, String owner, String name, String desc) {
            if (op == Opcodes.PUTSTATIC || op == Opcodes.PUTFIELD) pop(1);
            if (op == Opcodes.PUTFIELD || op == Opcodes.GETFIELD) pop(1);
            if (op == Opcodes.GETSTATIC || op == Opcodes.GETFIELD) push(Type.getType(desc).getSize());
        }

        @Override public void visitLdcInsn(Object cst) {
            if (cst instanceof String) push(new Value(1, Collections.singleton((String) cst), null));
            else push(cst instanceof Long || cst instanceof Double ? 2 : 1);
        }

        @Override public void visitInvokeDynamicInsn(String name, String desc, Handle handle, Object... args) {
            pop(Type.getArgumentTypes(desc).length);
            push(Type.getReturnType(desc).getSize());
        }

        @Override public void visitMethodInsn(int op, String owner, String name, String desc, boolean itf) {
            Value first = null;
            for (int i = Type.getArgumentTypes(desc).length; i > 0; i--) first = pop();
            if (op != Opcodes.INVOKESTATIC) pop();
            push(Type.getReturnType(desc).getSize());
            if (!GET_ARG.equals(owner) || first == null) return;
            if ("validateInvariants".equals(name)) {
                if (first.elements == null) {
                    out.add(new String[]{method, null});
                } else {
                    for (Value element : first.elements) read(element);
                }
            } else if (("get".equals(name) || "defaulted".equals(name))
                    && desc.startsWith("(Ljava/lang/String;")) {
                read(first);
            }
        }

        private void read(Value name) {
            if (name.constants == null) {
                out.add(new String[]{method, null});
            } else {
                for (String constant : name.constants) out.add(new String[]{method, constant});
            }
        }
    }

    /** Captures (name,type) pairs from {@code new EntryWireField(..)/new SerialForm(..)}. */
    static final class FormReader extends MethodVisitor {
        final List<String> out;
        final Set<String> names;
        String pendName, pendType;
        private final Scan scan;
        FormReader(List<String> out, Set<String> names, Scan scan) {
            super(Opcodes.ASM9); this.out = out; this.names = names; this.scan = scan;
        }
        @Override public void visitLdcInsn(Object cst) {
            if (names != null && cst instanceof String) names.add((String) cst);
            if (cst instanceof String)      pendName = (String) cst;
            else if (cst instanceof Type)   pendType = typeName((Type) cst);
        }
        @Override public void visitFieldInsn(int op, String owner, String name, String desc) {
            if (op == Opcodes.GETSTATIC && "TYPE".equals(name)) pendType = primName(owner);
            if (scan != null && SERIAL_FORMS.equals(desc)) scan.arrayFromElsewhere = true;
        }
        @Override public void visitMethodInsn(int op, String owner, String name, String desc, boolean itf) {
            if (scan != null && desc.endsWith(RETURNS_SERIAL_FORMS)) scan.arrayFromElsewhere = true;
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

    /** Whether {@code name} is {@code Entry} or has it as a supertype among the scanned classes. */
    private static boolean isEntryType(String name, Map<String, String[]> supertypes) {
        if (ENTRY.equals(name)) return true;
        String[] above = name == null ? null : supertypes.get(name);
        if (above == null) return false;
        for (String supertype : above) {
            if (isEntryType(supertype, supertypes)) return true;
        }
        return false;
    }

    static Map<String, Schema> scan(List<Path> dirs) throws IOException {
        Map<String, Schema> out = new TreeMap<String, Schema>();
        Map<String, String[]> supertypes = new HashMap<String, String[]>();
        List<String> unannotated = new ArrayList<String>();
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
                String[] above = new String[cr.getInterfaces().length + 1];
                above[0] = cr.getSuperName();
                System.arraycopy(cr.getInterfaces(), 0, above, 1, cr.getInterfaces().length);
                supertypes.put(cr.getClassName(), above);
                if (!s.isEntry && !s.isAtomic) {
                    if ((cr.getAccess() & (Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE))
                            == Opcodes.ACC_PUBLIC) {
                        unannotated.add(cr.getClassName());
                    }
                    continue;
                }
                Schema sch = new Schema(cr.getClassName().replace('/', '.'));
                sch.kind = s.isEntry ? Kind.ENTRY : Kind.ATOMIC;
                sch.fields.addAll(s.fields);
                if (s.isAtomic) s.reportReads(sch);
                out.put(sch.fqcn, sch);
            }
        }
        for (String name : unannotated) {
            if (!isEntryType(name, supertypes)) continue;
            Schema sch = new Schema(name.replace('/', '.'));
            sch.kind = Kind.PLAIN;
            out.put(sch.fqcn, sch);
        }
        return out;
    }

    /**
     * The gate line for a class the golden file lists that has since gained or
     * lost {@code @SerialEntry}, or {@code null} if it has done neither.
     */
    static String entryAnnotationChange(String goldenLine, Schema now) {
        boolean was = goldenLine.startsWith("ENTRY");
        boolean is = now.kind == Kind.ENTRY;
        if (was == is) return null;
        return new StringBuilder("  ! HASH    ").append(now.fqcn)
                .append(is ? "  gained @SerialEntry: hash changed" : "  lost @SerialEntry: hash changed")
                .append("  *** BREAKING (stored entries invisible)").toString();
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
        if (s.kind == Kind.PLAIN) {
            return new StringBuilder("PLAIN  ").append(s.fqcn).append("  -  | ").toString();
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
     * Prints every undeclared and every unresolved read, and every class whose names it could not see.
     *
     * @param allowed accepted reads, each {@code class.method: name}
     * @return the number of gate failures among them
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
                        .append("  *** BROKEN (not in this class's serialForm(): only a peer writes it)")
                        .toString());
                undeclared++;
            }
            for (String method : s.unresolvedReads) {
                System.out.println(new StringBuilder("  ! READNAME   ").append(s.fqcn).append('.').append(method)
                        .append("  *** BROKEN (the name read is not a constant here, so it cannot be checked: ")
                        .append("pass the name itself to GetArg)").toString());
                undeclared++;
            }
            if (s.formElsewhere) {
                System.out.println(new StringBuilder("  ! SERIALFORM ").append(s.fqcn)
                        .append("  *** BROKEN (serialForm() returns an array held elsewhere, so the declared ")
                        .append("names cannot be seen: build the SerialForm array inside serialForm())")
                        .toString());
                undeclared++;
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
            int entries = 0, atomic = 0, plain = 0;
            for (Schema s : cur.values()) {
                if (s.kind == Kind.ENTRY) entries++; else if (s.kind == Kind.ATOMIC) atomic++; else plain++;
            }
            System.out.println(new StringBuilder("Wrote ").append(golden).append(": ").append(entries)
                    .append(" @SerialEntry, ").append(atomic).append(" @AtomicSerial, ").append(plain)
                    .append(" unannotated Entry.").toString());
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
            String annotationChange = o == null || c == null ? null : entryAnnotationChange(o, c);
            boolean plain = c != null ? c.kind == Kind.PLAIN : o.startsWith("PLAIN");
            if (annotationChange != null) {
                System.out.println(annotationChange);
                gateFailures++;
            } else if (plain && (o == null || c == null || o.startsWith("PLAIN"))) {
                continue; // recorded only so that a later gain is recognised
            } else if (plain) {
                System.out.println(new StringBuilder("  - REMOVED ").append(fqcn)
                        .append("  (informative - no longer @AtomicSerial)").toString());
            } else if (o == null) {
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
        if (gateFailures > 0 && !failOnChange) {
            System.out.println("GATE: NOT ENFORCED (breaking changes above; --fail-on-change was not given)");
            System.exit(0);
        }
        if (gateFailures > 0) {
            System.out.println("GATE: FAIL");
            System.out.println("If a breaking schema change above is intentional, regenerate the golden from a FULL build");
            System.out.println("(check-serial-schema.sh --regenerate) and commit it with the migration rationale.");
            System.out.println("An UNDECLARED read is a defect: read the field in the class that declares it.");
            System.out.println("READNAME and SERIALFORM lines say what the gate could not check; change the code so it can.");
            System.exit(1);
        }
        System.out.println("GATE: PASS");
        System.exit(0);
    }

    private SerialSchemaTracker() {}
}
