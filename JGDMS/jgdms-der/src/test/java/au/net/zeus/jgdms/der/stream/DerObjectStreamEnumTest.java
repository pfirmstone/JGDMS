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

package au.net.zeus.jgdms.der.stream;

import au.net.zeus.jgdms.der.DerWriter;
import au.net.zeus.jgdms.der.Tag;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Object-stream transport of top-level enum values over DER (STD-008 sec.15.2 context
 * tag {@code [7]} / sec.17.1). Verifies the {@code [7]} framing, round-trip (including the
 * constant-body {@code getDeclaringClass()} gotcha), and fail-secure rejection of an
 * unknown constant.
 *
 * <p>In package {@code au.net.zeus.jgdms.der.stream} to reach the package-private
 * {@link DerObjectStreamCodec}.
 */
class DerObjectStreamEnumTest {

    enum Color { RED, GREEN, BLUE }

    /** Constants with bodies: {@code Op.ADD.getClass()} is {@code Op$1}, not {@code Op}. */
    enum Op {
        ADD { int apply(int a, int b) { return a + b; } },
        MUL { int apply(int a, int b) { return a * b; } };
        abstract int apply(int a, int b);
    }

    private static byte[] write(Object o) throws IOException {
        DerObjectStreamCodec c = new DerObjectStreamCodec();
        c.writeObject(o);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        c.drainTo(bos);
        return bos.toByteArray();
    }

    private static Object read(byte[] b) throws IOException, ClassNotFoundException {
        DerObjectStreamCodec c = new DerObjectStreamCodec();
        c.initReader(b);
        return c.readObject();
    }

    /** A read by a reader that expects {@code expected}, as a remote call's parameter type is. */
    private static Object read(byte[] b, Class<?> expected) throws IOException, ClassNotFoundException {
        DerObjectStreamCodec c = new DerObjectStreamCodec();
        c.initReader(b);
        return c.readObject(expected);
    }

    /** A {@code [7]} item naming {@code className} and {@code constant}, after the version octet. */
    private static byte[] enumStream(String className, String constant) throws Exception {
        byte[] cls  = DerWriter.writeUtf8String(className);
        byte[] name = DerWriter.writeUtf8String(constant);
        byte[] content = new byte[cls.length + name.length];
        System.arraycopy(cls, 0, content, 0, cls.length);
        System.arraycopy(name, 0, content, cls.length, name.length);
        byte[] item = DerWriter.writeTlv(new Tag(Tag.CLASS_CONTEXT, true, 7), content);
        byte[] stream = new byte[3 + item.length];
        stream[0] = (byte) 0x8F;
        stream[1] = 1;
        stream[2] = 1;
        System.arraycopy(item, 0, stream, 3, item.length);
        return stream;
    }

    private static String refusal(byte[] b, Class<?> expected) {
        IOException e = assertThrows(IOException.class, () -> read(b, expected));
        return String.valueOf(e.getMessage());
    }

    /** A reader that expects no type is refused the enum: nothing bounds the class named. */
    @Test
    void enumReadWithNoExpectedTypeIsRefused() throws Exception {
        IOException e = assertThrows(IOException.class, () -> read(write(Color.RED)));
        assertTrue(e.getMessage().contains("expects no particular type"), e.getMessage());
    }

    /** A type every enum satisfies bounds nothing, so it admits no enum. */
    @Test
    void enumReadExpectingATypeEveryEnumSatisfiesIsRefused() throws Exception {
        for (Class<?> open : new Class<?>[] {Object.class, Enum.class, Comparable.class,
                java.io.Serializable.class}) {
            assertTrue(refusal(write(Color.RED), open).contains("a type every enum satisfies"),
                    open.getName());
        }
    }

    /**
     * A reader that expects one enum is refused another, and the comparison is of names: the
     * class named here does not exist, and the refusal is still the name mismatch, not a
     * failed load.
     */
    @Test
    void enumReadExpectingAnotherEnumIsRefusedWithoutLoadingTheNamedClass() throws Exception {
        assertTrue(refusal(write(Color.RED), Op.class).contains("refused before any class is loaded"));
        String m = refusal(enumStream("no.such.pkg.NoSuchEnum", "RED"), Color.class);
        assertTrue(m.contains("refused before any class is loaded"), m);
        assertFalse(m.contains("cannot load class"), m);
    }

    /** The public stream applies the type it is given BEFORE the item is decoded. */
    @Test
    void publicStreamTypedReadAdmitsTheEnumAndUntypedReadRefusesIt() throws Exception {
        byte[] b = write(Color.BLUE);
        try (DerMarshalInputStream in = new DerMarshalInputStream(new java.io.ByteArrayInputStream(b))) {
            assertEquals(Color.BLUE, in.readObject(Color.class));
        }
        try (DerMarshalInputStream in = new DerMarshalInputStream(new java.io.ByteArrayInputStream(b))) {
            assertThrows(IOException.class, in::readObject);
        }
        try (DerMarshalInputStream in = new DerMarshalInputStream(new java.io.ByteArrayInputStream(b))) {
            assertThrows(IOException.class, () -> in.readObject(Object.class));
        }
    }

    /** A supertype that bounds something: not every enum is one. */
    interface Shade { }

    enum Tint implements Shade { PALE, DEEP }

    /**
     * The public stream passes a supertype down too: an enum assignable to the interface the
     * reader expects is admitted, and one that is not assignable is refused.
     */
    @Test
    void publicStreamTypedReadUnderASupertypeAdmitsAnAssignableEnumOnly() throws Exception {
        try (DerMarshalInputStream in = new DerMarshalInputStream(
                new java.io.ByteArrayInputStream(write(Tint.DEEP)))) {
            assertEquals(Tint.DEEP, in.readObject(Shade.class));
        }
        try (DerMarshalInputStream in = new DerMarshalInputStream(
                new java.io.ByteArrayInputStream(write(Color.RED)))) {
            assertThrows(IOException.class, () -> in.readObject(Shade.class));
        }
    }

    /** The {@code [9]} enum array names its component class; the same rule bounds it. */
    @Test
    void enumArrayIsBoundedByTheExpectedArrayType() throws Exception {
        byte[] b = write(new Color[] {Color.RED, null, Color.BLUE});
        assertArrayEquals(new Color[] {Color.RED, null, Color.BLUE}, (Color[]) read(b, Color[].class));
        assertThrows(IOException.class, () -> read(b));
        assertThrows(IOException.class, () -> read(b, Object.class));
        assertThrows(IOException.class, () -> read(b, Object[].class));
        assertThrows(IOException.class, () -> read(b, Op[].class));
        assertThrows(IOException.class, () -> read(b, Color.class));
    }

    @Test
    void simpleEnum_roundTripsViaTag7() throws Exception {
        for (Color col : Color.values()) {
            byte[] b = write(col);
            // b[0..2] is the mandatory [15] stream-format version octet (8F 01 01);
            // the enum item's tag follows it.
            assertEquals((byte) 0x8F, b[0], "stream must begin with the version octet");
            assertEquals((byte) 0xA7, b[3],
                    "enum must use the constructed context tag [7] (0xA7)");
            assertEquals(col, read(b, Color.class), "enum constant must round-trip");
        }
    }

    /** The getDeclaringClass() gotcha: a constant-body enum must still round-trip. */
    @Test
    void constantBodyEnum_roundTrips() throws Exception {
        for (Op op : Op.values()) {
            assertEquals(op, read(write(op), Op.class),
                    "constant-body enum must round-trip (declaring class, not Op$N)");
        }
    }

    /** Encoding the same constant twice is byte-identical (value, deterministic). */
    @Test
    void enumEncodingIsDeterministic() throws Exception {
        assertArrayEquals(write(Color.GREEN), write(Color.GREEN),
                "same enum constant must encode to identical bytes");
    }

    @Test
    void unknownConstant_rejectedFailSecure() throws Exception {
        // A [7] item naming a real enum class but a non-existent constant, read by a reader
        // that expects that enum: the refusal is the unknown constant, nothing earlier.
        String m = refusal(enumStream(Color.class.getName(), "MAUVE"), Color.class);
        assertTrue(m.contains("unknown enum constant"), m);
    }

    @Test
    void nullStillRoundTrips() throws Exception {
        assertNull(read(write(null)), "null must still encode as [0] and decode to null");
    }
}
