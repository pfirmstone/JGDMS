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
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;

import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;
import org.apache.river.api.io.AtomicSerial.Stateless;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;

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
                scan(ChainedRead.class).get(PREFIX + "ChainedRead").undeclaredReads);
    }

    @Test
    public void aVariableNameIsNotTakenForAnEarlierConstant() throws Exception {
        SerialSchemaTracker.Schema found = scan(ComputedNameAfterAConstant.class)
                .get(PREFIX + "ComputedNameAfterAConstant");
        assertEquals(Collections.<String>emptyList(), found.undeclaredReads);
        assertEquals(Arrays.asList("check"), found.unresolvedReads);
    }

    @Test
    public void readingThroughTheDeclaringClassPasses() throws Exception {
        assertEquals(0, SerialSchemaTracker.printReads(scan(Base.class, AsksTheSuperclass.class),
                Collections.<String>emptySet()));
    }

    @Test
    public void aComputedNameIsListedAndDoesNotFail() throws Exception {
        Map<String, SerialSchemaTracker.Schema> found = scan(ComputedName.class);
        assertEquals(Arrays.asList("check"), found.get(new StringBuilder().append(PREFIX).append("ComputedName").toString()).unresolvedReads);
        assertEquals(0, SerialSchemaTracker.printReads(found, Collections.<String>emptySet()));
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
}
