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
// Same package as DerObjectStreamCodec, whose writeCollection and reader are package-private.
package au.net.zeus.jgdms.der.stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import au.net.zeus.jgdms.der.getarg.ResolutionContext;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * CL-LATTICE-0040, the top-level half: a {@code [16]} collection whose token carries Class
 * values is refused for every expected type, before any class is loaded, because a top-level
 * read carries no element type that could say Class is expected. The control reads a
 * {@code list:java.lang.String} the same three ways.
 */
class TopLevelClassCollectionTest {

    /** The class the item names; it is on no declaration of any reader. */
    public static final class Named {
    }

    private static final class RecordingLoader extends ClassLoader {
        final List<String> asked = Collections.synchronizedList(new ArrayList<>());

        RecordingLoader() {
            super(TopLevelClassCollectionTest.class.getClassLoader());
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            asked.add(name);
            return super.loadClass(name, resolve);
        }

        boolean wasAskedForNamed() {
            synchronized (asked) {
                return asked.contains(Named.class.getName());
            }
        }
    }

    private RecordingLoader loader;

    @BeforeEach
    void freshLoader() {
        loader = new RecordingLoader();
    }

    private static byte[] collectionBytes(Object coll, String token) throws IOException {
        DerObjectStreamCodec w = new DerObjectStreamCodec();
        w.writeCollection(coll, token);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        w.drainTo(bos);
        return bos.toByteArray();
    }

    private Object read(byte[] b, Class<?> expected) throws IOException, ClassNotFoundException {
        DerObjectStreamCodec c = new DerObjectStreamCodec();
        c.initReader(b, null, ResolutionContext.of(loader));
        return c.readObject(expected);
    }

    private static String messages(Throwable t) {
        StringBuilder sb = new StringBuilder();
        for (Throwable c = t; c != null; c = c.getCause()) {
            sb.append(c.getMessage()).append(" | ");
        }
        return sb.toString();
    }

    @Test
    void aTopLevelListOfClassesIsRefusedForEveryExpectedTypeAndNothingIsLoaded() throws Exception {
        byte[] bytes = collectionBytes(List.of(Named.class), "list:java.lang.Class");
        assertFalse(loader.wasAskedForNamed(), "writing must not ask the endpoint loader");
        for (Class<?> expected : new Class<?>[] {List.class, Collection.class, Object.class}) {
            IOException e = assertThrows(IOException.class, () -> read(bytes, expected), expected.getName());
            assertTrue(messages(e).contains("carries java.lang.Class values"), messages(e));
            assertFalse(loader.wasAskedForNamed(),
                    "the endpoint loader was asked for the named class when reading as " + expected
                    + "; asked=" + loader.asked);
        }
    }

    @Test
    void aTopLevelMapWithClassValuesIsRefusedForMapAndObjectAndNothingIsLoaded() throws Exception {
        assertMapRefused(Map.of("k", Named.class), "map:{java.lang.String}{java.lang.Class}");
    }

    @Test
    void aTopLevelMapWithClassKeysIsRefusedForMapAndObjectAndNothingIsLoaded() throws Exception {
        assertMapRefused(Map.of(Named.class, "v"), "map:{java.lang.Class}{java.lang.String}");
    }

    private void assertMapRefused(Map<?, ?> map, String token) throws Exception {
        byte[] bytes = collectionBytes(map, token);
        assertFalse(loader.wasAskedForNamed(), "writing must not ask the endpoint loader");
        for (Class<?> expected : new Class<?>[] {Map.class, Object.class}) {
            IOException e = assertThrows(IOException.class, () -> read(bytes, expected), expected.getName());
            assertTrue(messages(e).contains("carries java.lang.Class values"), messages(e));
            assertFalse(loader.wasAskedForNamed(),
                    "the endpoint loader was asked for the named class when reading as " + expected
                    + "; asked=" + loader.asked);
        }
    }

    @Test
    void controlATopLevelMapOfStringsIsReadForMapAndObject() throws Exception {
        Map<String, String> sent = Map.of("k", Named.class.getName());
        byte[] bytes = collectionBytes(sent, "map:{java.lang.String}{java.lang.String}");
        for (Class<?> expected : new Class<?>[] {Map.class, Object.class}) {
            Object back = read(bytes, expected);
            assertInstanceOf(Map.class, back, expected.getName());
            assertEquals(sent, back, expected.getName());
        }
        assertFalse(loader.wasAskedForNamed(), "a String is a name, not a class: nothing is loaded");
    }

    @Test
    void controlATopLevelListOfStringsIsReadForTheSameThreeExpectedTypes() throws Exception {
        byte[] bytes = collectionBytes(List.of(Named.class.getName()), "list:java.lang.String");
        for (Class<?> expected : new Class<?>[] {List.class, Collection.class, Object.class}) {
            Object back = read(bytes, expected);
            assertInstanceOf(List.class, back, expected.getName());
            assertEquals(List.of(Named.class.getName()), back, expected.getName());
        }
        assertFalse(loader.wasAskedForNamed(), "a String is a name, not a class: nothing is loaded");
    }
}
