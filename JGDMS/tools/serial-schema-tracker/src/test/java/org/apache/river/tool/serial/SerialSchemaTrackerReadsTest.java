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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InvalidObjectException;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import net.jini.core.entry.Entry;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;
import org.apache.river.api.io.AtomicSerial.Stateless;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * The gate on a {@code GetArg} read of a name the reading class does not declare. The fixtures
 * have the shapes of the constrainable proxies, before and after their reads were moved.
 */
public class SerialSchemaTrackerReadsTest {

    private static final String PREFIX = new StringBuilder().append(SerialSchemaTrackerReadsTest.class.getName()).append("$").toString();

    @Rule
    public final TemporaryFolder dir = new TemporaryFolder();

    @AtomicSerial
    static class Base {
        public static SerialForm[] serialForm() {
            return new SerialForm[] { new SerialForm("server", Object.class) };
        }

        static Object readServer(GetArg arg) throws IOException, ClassNotFoundException {
            return arg.get("server", null, Object.class);
        }
    }

    /** The defect: the read resolves in this class, which declares only "constraints". */
    @AtomicSerial
    static class ReadsSuperclassField extends Base {
        private static final String CONSTRAINTS = "constraints";

        public static SerialForm[] serialForm() {
            return new SerialForm[] { new SerialForm(CONSTRAINTS, Object.class) };
        }

        static void check(GetArg arg) throws IOException, ClassNotFoundException {
            arg.get(CONSTRAINTS, null);
            arg.get("server", null);
        }
    }

    /** The same defect in a class with no serial fields of its own, by every read method. */
    @AtomicSerial
    @Stateless
    static class StatelessReads extends Base {
        static void check(GetArg arg) throws IOException, ClassNotFoundException {
            arg.get("server", null, Object.class);
            arg.defaulted("other");
            arg.validateInvariants(new String[] { "first", "second" },
                    new Class[] { Object.class, Object.class }, new boolean[] { false, false });
        }
    }

    /** The fix. */
    @AtomicSerial
    static class AsksTheSuperclass extends Base {
        public static SerialForm[] serialForm() {
            return new SerialForm[] { new SerialForm("constraints", Object.class) };
        }

        static void check(GetArg arg) throws IOException, ClassNotFoundException {
            Base.readServer(arg);
            arg.get("constraints", null);
        }
    }

    /** A read chained on a call that returns the {@code GetArg}, as {@code validateInvariants} does. */
    @AtomicSerial
    @Stateless
    static class ChainedRead extends Base {
        static GetArg check(GetArg arg) throws IOException, ClassNotFoundException {
            arg.validateInvariants(new String[] { "first" }, new Class[] { Object.class },
                    new boolean[] { false }).get("chained", null);
            check(arg).get("returned", null);
            return arg;
        }
    }

    /** A constant passed elsewhere must not be taken for the name of a later read. */
    @AtomicSerial
    static class ComputedNameAfterAConstant extends Base {
        static void check(GetArg arg, String name) throws IOException, ClassNotFoundException {
            name.concat("unrelated");
            arg.get(name, null);
        }
    }

    @AtomicSerial
    static class ComputedName extends Base {
        static void check(GetArg arg, String name) throws IOException, ClassNotFoundException {
            arg.get(name, null);
        }
    }

    public static class Unannotated implements Entry {}

    public static class BelowUnannotated extends Unannotated {}

    public interface UnannotatedInterface extends Entry {}

    /**
     * The golden file has to know a class before it can say that the class has
     * since gained {@code @SerialEntry}, and with it another registrar hash.
     */
    @Test
    public void aClassThatGainsSerialEntryIsReportedAsAHashChange() throws Exception {
        Map<String, SerialSchemaTracker.Schema> found =
                scan(Unannotated.class, BelowUnannotated.class, UnannotatedInterface.class);
        assertEquals("interfaces are not entry classes", 2, found.size());
        SerialSchemaTracker.Schema now = found.get(BelowUnannotated.class.getName());
        assertEquals(SerialSchemaTracker.Kind.PLAIN, now.kind);
        String recorded = SerialSchemaTracker.line(now);
        assertNull(SerialSchemaTracker.entryAnnotationChange(recorded, now));

        now.kind = SerialSchemaTracker.Kind.ENTRY;
        assertTrue(SerialSchemaTracker.entryAnnotationChange(recorded, now)
                .contains("gained @SerialEntry: hash changed"));

        String annotated = SerialSchemaTracker.line(now);
        now.kind = SerialSchemaTracker.Kind.PLAIN;
        assertTrue(SerialSchemaTracker.entryAnnotationChange(annotated, now)
                .contains("lost @SerialEntry: hash changed"));
    }

    private Map<String, SerialSchemaTracker.Schema> scan(Class<?>... classes) throws Exception {
        Path out = dir.getRoot().toPath();
        Path compiled = Paths.get(SerialSchemaTrackerReadsTest.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        for (Class<?> c : classes) {
            String file = new StringBuilder(c.getName().replace('.', '/')).append(".class").toString();
            Path target = out.resolve(file);
            Files.createDirectories(target.getParent());
            Files.copy(compiled.resolve(file), target, StandardCopyOption.REPLACE_EXISTING);
        }
        return SerialSchemaTracker.scan(Collections.singletonList(out));
    }

    @Test
    public void aSubclassReadingASuperclassFieldIsReported() throws Exception {
        Map<String, SerialSchemaTracker.Schema> found = scan(Base.class, ReadsSuperclassField.class);
        assertEquals(Arrays.asList("check: server"),
                found.get(new StringBuilder().append(PREFIX).append("ReadsSuperclassField").toString()).undeclaredReads);
        assertEquals(1, SerialSchemaTracker.printReads(found, Collections.<String>emptySet()));
    }

    @Test
    public void everyReadMethodIsSeen() throws Exception {
        assertEquals(Arrays.asList("check: server", "check: other", "check: first", "check: second"),
                scan(StatelessReads.class).get(new StringBuilder().append(PREFIX).append("StatelessReads").toString()).undeclaredReads);
    }

    @Test
    public void chainedReadsAreSeen() throws Exception {
        assertEquals(Arrays.asList("check: first", "check: chained", "check: returned"),
                found(ChainedRead.class).undeclaredReads);
    }

    @Test
    public void aVariableNameIsNotTakenForAnEarlierConstant() throws Exception {
        SerialSchemaTracker.Schema found = found(ComputedNameAfterAConstant.class);
        assertEquals(Collections.<String>emptyList(), found.undeclaredReads);
        assertEquals(Arrays.asList("check"), found.unresolvedReads);
    }

    @Test
    public void readingThroughTheDeclaringClassPasses() throws Exception {
        assertEquals(0, SerialSchemaTracker.printReads(scan(Base.class, AsksTheSuperclass.class),
                Collections.<String>emptySet()));
    }

    @Test
    public void aComputedNameFailsTheGate() throws Exception {
        Map<String, SerialSchemaTracker.Schema> found = scan(ComputedName.class);
        assertEquals(Arrays.asList("check"), found.get(new StringBuilder().append(PREFIX).append("ComputedName").toString()).unresolvedReads);
        assertEquals(1, SerialSchemaTracker.printReads(found, Collections.<String>emptySet()));
    }

    @Test
    public void anAllowedSiteDoesNotCountAndAllowsNoOther() throws Exception {
        Path list = dir.newFile("allow.txt").toPath();
        Files.write(list, Arrays.asList("# reason", "",
                new StringBuilder().append(PREFIX)
                        .append("ReadsSuperclassField.check: server   # accepted").toString()));
        assertEquals(new HashSet<String>(Arrays.asList(new StringBuilder().append(PREFIX).append("ReadsSuperclassField.check: server").toString())),
                SerialSchemaTracker.readAllowed(list));
        assertEquals(4, SerialSchemaTracker.printReads(
                scan(Base.class, ReadsSuperclassField.class, StatelessReads.class),
                SerialSchemaTracker.readAllowed(list)));
    }

    // ---- shapes the reviews of 2026-12-23 listed ----

    /** Healthy: a constant in the default's expression is not the name. */
    @AtomicSerial
    static class DefaultHoldsAConstant {
        public static SerialForm[] serialForm() {
            return new SerialForm[] { new SerialForm("declared", String.class) };
        }

        static void check(GetArg arg, String prefix, Map<String, String> defaults)
                throws IOException, ClassNotFoundException {
            arg.get("declared", prefix.concat("-default"), String.class);
            arg.get("declared", defaults.get("fallback"));
        }
    }

    /** Healthy: a literal given to an exception before validateInvariants is not one of its names. */
    @AtomicSerial
    static class ThrowsBeforeValidate {
        public static SerialForm[] serialForm() {
            return new SerialForm[] { new SerialForm("first", Object.class) };
        }

        static GetArg check(GetArg arg) throws IOException {
            if (arg == null) throw new InvalidObjectException("no argument");
            return arg.validateInvariants(new String[] { "first" }, new Class[] { Object.class },
                    new boolean[] { false });
        }
    }

    /** Healthy: both arms of the ternary are declared. */
    @AtomicSerial
    static class TernaryOfDeclaredNames {
        public static SerialForm[] serialForm() {
            return new SerialForm[] { new SerialForm("a", Object.class), new SerialForm("b", Object.class) };
        }

        static void check(GetArg arg, StringBuilder sb, boolean first) throws IOException, ClassNotFoundException {
            sb.append("reading");
            arg.get(first ? "a" : "b", null);
        }
    }

    @AtomicSerial
    static class TernaryNamingASuperclassField extends Base {
        static void check(GetArg arg, boolean first) throws IOException, ClassNotFoundException {
            arg.get(first ? "server" : "other", null);
        }
    }

    @AtomicSerial
    static class CastReceiver extends Base {
        static void check(Object arg) throws IOException, ClassNotFoundException {
            ((GetArg) arg).get("server", null);
        }
    }

    @AtomicSerial
    static class ReadInALambda extends Base {
        interface Read {
            Object read() throws IOException, ClassNotFoundException;
        }

        static void check(GetArg arg) throws IOException, ClassNotFoundException {
            Read r = () -> arg.get("server", null);
            r.read();
        }
    }

    /** The default's call takes a name the class does declare. */
    @AtomicSerial
    static class HiddenBehindTheDefault extends Base {
        public static SerialForm[] serialForm() {
            return new SerialForm[] { new SerialForm("constraints", Object.class) };
        }

        static void check(GetArg arg, Map<String, Object> defaults) throws IOException, ClassNotFoundException {
            arg.get("server", defaults.get("constraints"));
        }
    }

    static String pick() {
        return "constraints";
    }

    @AtomicSerial
    static class NameFromACall extends Base {
        static void check(GetArg arg, StringBuilder sb) throws IOException, ClassNotFoundException {
            sb.append("reading");
            arg.get(pick(), null);
        }
    }

    @AtomicSerial
    static class NamePassedToAHelper extends Base {
        static Object read(GetArg arg, String name) throws IOException, ClassNotFoundException {
            return arg.get(name, null);
        }

        static void check(GetArg arg) throws IOException, ClassNotFoundException {
            read(arg, "server");
        }
    }

    @AtomicSerial
    static class NameInANonConstantField extends Base {
        private static final String SERVER = new String("server");

        static void check(GetArg arg) throws IOException, ClassNotFoundException {
            arg.get(SERVER, null);
        }
    }

    @AtomicSerial
    static class FormHeldInAnArray {
        private static final SerialForm[] FORM = { new SerialForm("constraints", Object.class) };

        public static SerialForm[] serialForm() {
            return FORM.clone();
        }

        static void check(GetArg arg) throws IOException, ClassNotFoundException {
            arg.get("constraints", null);
        }
    }

    /** Documented miss: the helper is not {@code @AtomicSerial}; its read resolves to its caller. */
    @AtomicSerial
    static class ReadsInAHelperClass extends Base {
        static class Checks {
            static Object check(GetArg arg) throws IOException, ClassNotFoundException {
                return arg.get("server", null);
            }
        }

        static void check(GetArg arg) throws IOException, ClassNotFoundException {
            Checks.check(arg);
        }
    }

    private SerialSchemaTracker.Schema found(Class<?> c) throws Exception {
        return scan(c).get(new StringBuilder(PREFIX).append(c.getSimpleName()).toString());
    }

    private void expect(Class<?> c, String undeclared, String unresolved) throws Exception {
        SerialSchemaTracker.Schema s = found(c);
        assertEquals(c.getSimpleName(), undeclared, s.undeclaredReads.toString());
        assertEquals(c.getSimpleName(), unresolved, s.unresolvedReads.toString());
    }

    @Test
    public void healthyShapesPass() throws Exception {
        for (Class<?> c : new Class<?>[] { DefaultHoldsAConstant.class, ThrowsBeforeValidate.class,
                TernaryOfDeclaredNames.class }) {
            expect(c, "[]", "[]");
        }
    }

    @Test
    public void undeclaredReadsAreSeenWhateverSurroundsThem() throws Exception {
        expect(TernaryNamingASuperclassField.class, "[check: server, check: other]", "[]");
        expect(CastReceiver.class, "[check: server]", "[]");
        expect(ReadInALambda.class, "[lambda$check$0: server]", "[]");
        expect(HiddenBehindTheDefault.class, "[check: server]", "[]");
    }

    @Test
    public void aNameThatIsNotAConstantIsAFailureAndNoOtherNameStandsForIt() throws Exception {
        expect(NameFromACall.class, "[]", "[check]");
        expect(NamePassedToAHelper.class, "[]", "[read]");
        expect(NameInANonConstantField.class, "[]", "[check]");
    }

    @Test
    public void aFormHeldElsewhereIsSaidToBeSo() throws Exception {
        Map<String, SerialSchemaTracker.Schema> classes = scan(FormHeldInAnArray.class);
        SerialSchemaTracker.Schema s =
                classes.get(new StringBuilder(PREFIX).append("FormHeldInAnArray").toString());
        assertTrue(s.formElsewhere);
        assertEquals(Collections.<String>emptyList(), s.undeclaredReads);
        assertEquals(1, SerialSchemaTracker.printReads(classes, Collections.<String>emptySet()));
    }

    @Test
    public void aReadInAHelperClassIsNotSeen() throws Exception {
        expect(ReadsInAHelperClass.class, "[]", "[]");
    }

    /** The tool in its own JVM, since it ends by {@code System.exit}. */
    private String run(int expectedExit, String... options) throws Exception {
        scan(Base.class, ReadsSuperclassField.class);
        List<String> command = new ArrayList<String>(Arrays.asList(
                new StringBuilder(System.getProperty("java.home")).append(File.separator).append("bin")
                        .append(File.separator).append("java").toString(),
                "-cp", System.getProperty("java.class.path"), SerialSchemaTracker.class.getName(), "check",
                "--golden", dir.getRoot().toPath().resolve("absent.golden").toString(),
                "--scan", dir.getRoot().toString()));
        command.addAll(Arrays.asList(options));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (InputStream in = process.getInputStream()) {
            byte[] buffer = new byte[4096];
            for (int n; (n = in.read(buffer)) > 0; ) bytes.write(buffer, 0, n);
        }
        String output = new String(bytes.toByteArray(), StandardCharsets.UTF_8);
        assertEquals(output, expectedExit, process.waitFor());
        return output;
    }

    @Test
    public void breakingLinesAreNeverFollowedByPass() throws Exception {
        String unenforced = run(0);
        assertFalse(unenforced, unenforced.contains("GATE: PASS"));
        assertTrue(unenforced, unenforced.contains("GATE: NOT ENFORCED"));
        assertTrue(run(1, "--fail-on-change").contains("GATE: FAIL"));
    }
}
