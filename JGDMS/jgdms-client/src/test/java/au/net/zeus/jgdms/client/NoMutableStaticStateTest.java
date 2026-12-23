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

package au.net.zeus.jgdms.client;

import java.io.IOException;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Invariant: no class in this module has mutable static state.
 *
 * <p>The check is by declared type, so it fails closed: a static field of a
 * type not listed in {@link #immutable} is reported even if the object is
 * unmodifiable. It cannot see configuration read once into a final String.
 */
public class NoMutableStaticStateTest {

    @Test
    public void moduleClassesHaveNone() throws Exception {
        Path base = Paths.get(System.getProperty("basedir", "."));
        Path classes = base.resolve("target").resolve("classes");
        List<String> names = classNames(classes);

        // A scan that looks in the wrong place would pass forever.
        if (hasSourceWithTypes(base.resolve("src").resolve("main").resolve("java"))) {
            assertFalse("no compiled classes under " + classes, names.isEmpty());
        }

        List<String> found = new ArrayList<>();
        for (String name : names) {
            found.addAll(violations(Class.forName(name, false, getClass().getClassLoader())));
        }
        assertEquals(Collections.emptyList(), found);
    }

    @Test
    public void reportsNonFinalStaticField() {
        assertOneViolation(NonFinal.class, "counter");
    }

    @Test
    public void reportsFinalReferenceToMutableObject() {
        assertOneViolation(FinalArray.class, "values");
        assertOneViolation(FinalMap.class, "cache");
        assertOneViolation(FinalLock.class, "lock");
    }

    @Test
    public void reportsStaticSynchronizedMethod() {
        assertOneViolation(StaticLock.class, "once");
    }

    @Test
    public void reportsEnumWithMutableField() {
        assertFalse(violations(MutableEnum.class).isEmpty());
        assertOneViolation(HoldsMutableEnum.class, "mode");
    }

    @Test
    public void acceptsConstants() {
        assertEquals(Collections.emptyList(), violations(Constants.class));
        assertEquals(Collections.emptyList(), violations(Unit.class));
    }

    private static void assertOneViolation(Class<?> type, String member) {
        List<String> found = violations(type);
        assertEquals(found.toString(), 1, found.size());
        assertTrue(found.toString(), found.get(0).contains("." + member + " "));
    }

    static List<String> violations(Class<?> type) {
        List<String> found = new ArrayList<>();
        for (Field f : type.getDeclaredFields()) {
            if (f.isSynthetic() || !Modifier.isStatic(f.getModifiers())) continue;
            String where = type.getName() + "." + f.getName() + " ";
            if (!Modifier.isFinal(f.getModifiers())) {
                found.add(where + "is static and not final");
            } else if (!immutable(f.getType(), new HashSet<>())) {
                found.add(where + "is static and of mutable type " + f.getType().getName());
            }
        }
        for (Method m : type.getDeclaredMethods()) {
            int mod = m.getModifiers();
            if (Modifier.isStatic(mod) && Modifier.isSynchronized(mod)) {
                found.add(type.getName() + "." + m.getName() + " is a static lock");
            }
        }
        return found;
    }

    private static boolean immutable(Class<?> type, Set<Class<?>> seen) {
        if (type.isPrimitive()) return true;
        if (type == String.class || type == Class.class
                || type == Boolean.class || type == Character.class
                || type == Byte.class || type == Short.class
                || type == Integer.class || type == Long.class
                || type == Float.class || type == Double.class) {
            return true;
        }
        // Loggers are global and guarded by LoggingPermission.
        if (type == System.Logger.class || type == java.util.logging.Logger.class) return true;
        if (!type.isEnum()) return false;
        if (!seen.add(type)) return true;
        for (Field f : type.getDeclaredFields()) {
            if (f.isSynthetic() || Modifier.isStatic(f.getModifiers())) continue;
            if (!Modifier.isFinal(f.getModifiers()) || !immutable(f.getType(), seen)) {
                return false;
            }
        }
        return true;
    }

    private static List<String> classNames(Path root) throws IOException {
        List<String> names = new ArrayList<>();
        if (!Files.isDirectory(root)) return names;
        try (Stream<Path> files = Files.walk(root)) {
            files.map(p -> root.relativize(p).toString())
                    .filter(p -> p.endsWith(".class"))
                    .filter(p -> !p.endsWith("module-info.class")
                            && !p.endsWith("package-info.class"))
                    .forEach(p -> names.add(p.substring(0, p.length() - 6)
                            .replace(File.separatorChar, '.')));
        }
        return names;
    }

    private static boolean hasSourceWithTypes(Path root) throws IOException {
        if (!Files.isDirectory(root)) return false;
        try (Stream<Path> files = Files.walk(root)) {
            return files.map(p -> p.getFileName().toString())
                    .anyMatch(n -> n.endsWith(".java")
                            && !n.equals("package-info.java")
                            && !n.equals("module-info.java"));
        }
    }

    static class NonFinal {
        static int counter;
    }

    static class FinalArray {
        static final int[] values = new int[1];
    }

    static class FinalMap {
        static final Map<String, String> cache = new HashMap<>();
    }

    static class FinalLock {
        static final Object lock = new Object();
    }

    static class StaticLock {
        static synchronized void once() {
        }
    }

    enum MutableEnum {
        ONE;
        int uses;
    }

    static class HoldsMutableEnum {
        static final MutableEnum mode = MutableEnum.ONE;
    }

    enum Unit {
        SECONDS("s");
        private final String symbol;

        Unit(String symbol) {
            this.symbol = symbol;
        }
    }

    static class Constants {
        static final long LIMIT = 1L;
        static final String NAME = "client";
        static final Unit UNIT = Unit.SECONDS;
        static final System.Logger LOG = System.getLogger("au.net.zeus.jgdms.client");
    }
}
