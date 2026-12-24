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

package au.net.zeus.jgdms.der.object;

import au.net.zeus.jgdms.der.DerException;
import au.net.zeus.jgdms.der.DerWriter;
import au.net.zeus.jgdms.der.getarg.DerFieldStore;
import au.net.zeus.jgdms.der.getarg.ResolutionContext;
import au.net.zeus.jgdms.der.schema.SchemaChain;
import au.net.zeus.jgdms.der.schema.SchemaGenerator;
import org.apache.river.api.io.AtomicSerial;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * {@code float[]} and {@code double[]} values (JGDMS-STD-008 sec.17.5): what the
 * encoder writes the decoder reads back, and each element is held to the same
 * canonical form as a single {@code float} or {@code double}
 * (JGDMS-STD-006 sec.7.6.2).
 */
class FloatingPointArrayTest {

    @AtomicSerial
    public static final class Readings {
        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {
                new AtomicSerial.SerialForm("floats", float[].class),
                new AtomicSerial.SerialForm("doubles", double[].class),
                new AtomicSerial.SerialForm("series", List.class, float[].class),
            };
        }
        public static void serialize(AtomicSerial.PutArg arg, Readings r) throws IOException {
            arg.put("floats", r.floats);
            arg.put("doubles", r.doubles);
            arg.put("series", r.series);
            arg.writeArgs();
        }
        final float[] floats;
        final double[] doubles;
        final List<float[]> series;

        Readings(float[] floats, double[] doubles, List<float[]> series) {
            this.floats = floats;
            this.doubles = doubles;
            this.series = series;
        }

        @SuppressWarnings("unchecked")
        public Readings(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            floats = arg.get("floats", null, float[].class);
            doubles = arg.get("doubles", null, double[].class);
            series = arg.get("series", null, List.class);
        }
    }

    private static Readings roundTrip(float[] floats, double[] doubles) throws Exception {
        return roundTrip(new Readings(floats, doubles, null));
    }

    private static Readings roundTrip(Readings readings) throws Exception {
        SchemaChain.Result chain = SchemaGenerator.generateChain(Readings.class);
        byte[] encoded = ObjectCodec.encodeHierarchy(readings, chain);
        return ObjectCodec.decodeHierarchy(Readings.class, chain, encoded);
    }

    @Test
    void arraysInsideACollectionRoundTrip() throws Exception {
        Readings decoded = roundTrip(new Readings(null, null,
                List.of(new float[] { 1.5f, -2.0f }, new float[0])));
        assertEquals(2, decoded.series.size());
        assertArrayEquals(new float[] { 1.5f, -2.0f }, decoded.series.get(0));
        assertArrayEquals(new float[0], decoded.series.get(1));
    }

    @Test
    void fieldsRoundTrip() throws Exception {
        float[] floats = { 0.0f, 1.5f, -0.1f, Float.MIN_VALUE, Float.MAX_VALUE,
                Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN };
        double[] doubles = { 0.0, 1.5, -0.1, Double.MIN_VALUE, Double.MAX_VALUE,
                Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NaN };
        Readings decoded = roundTrip(floats, doubles);
        assertArrayEquals(floats, decoded.floats);
        assertArrayEquals(doubles, decoded.doubles);
    }

    @Test
    void emptyAndNullStayDistinct() throws Exception {
        Readings empty = roundTrip(new float[0], new double[0]);
        assertArrayEquals(new float[0], empty.floats);
        assertArrayEquals(new double[0], empty.doubles);
        Readings none = roundTrip(null, null);
        assertNull(none.floats);
        assertNull(none.doubles);
    }

    /** The return-value and argument form, {@code [9]}, uses the same decoder. */
    @Test
    void topLevelArraysDecode() throws Exception {
        assertArrayEquals(new float[] { 1.5f }, (float[]) decodeElements("array:float",
                DerWriter.writeOctetString(new byte[] { 0x3F, (byte) 0xC0, 0, 0 })));
        assertArrayEquals(new double[] { 1.5 }, (double[]) decodeElements("array:double",
                DerWriter.writeOctetString(new byte[] { 0x3F, (byte) 0xF8, 0, 0, 0, 0, 0, 0 })));
    }

    @Test
    void refusesElementsThatAreNotCanonical() {
        byte[][] badFloats = {
            { (byte) 0x80, 0, 0, 0 },                    // -0.0
            { 0x7F, (byte) 0xC0, 0, 1 },                 // a second NaN
            { 0, 0, 0 },                                 // too short
            { 0, 0, 0, 0, 0 },                           // too long
        };
        for (byte[] bad : badFloats) {
            assertThrows(DerException.class,
                    () -> decodeElements("array:float", DerWriter.writeOctetString(bad)));
        }
        byte[][] badDoubles = {
            { (byte) 0x80, 0, 0, 0, 0, 0, 0, 0 },        // -0.0
            { 0x7F, (byte) 0xF8, 0, 0, 0, 0, 0, 1 },     // a second NaN
            { 0, 0, 0, 0 },                              // a float's width
        };
        for (byte[] bad : badDoubles) {
            assertThrows(DerException.class,
                    () -> decodeElements("array:double", DerWriter.writeOctetString(bad)));
        }
        assertThrows(DerException.class,
                () -> decodeElements("array:double", DerWriter.writeInteger(1)));
    }

    private static Object decodeElements(String wireType, byte[] element) throws DerException {
        return DerFieldStore.decodePrimitiveArray(
                DerWriter.writeSequence(List.of(element)), wireType, ResolutionContext.NONE);
    }
}
