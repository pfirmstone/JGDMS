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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * {@code char[]} values (JGDMS-STD-008 sec.17.5): what the encoder writes the
 * decoder reads back, and each element is held to the same range as a single
 * {@code char} (JGDMS-STD-006 sec.7.6.2.2), which excludes surrogates.
 */
class CharArrayTest {

    @AtomicSerial
    public static final class Letters {
        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {
                new AtomicSerial.SerialForm("letters", char[].class),
            };
        }
        public static void serialize(AtomicSerial.PutArg arg, Letters l) throws IOException {
            arg.put("letters", l.letters);
            arg.writeArgs();
        }
        final char[] letters;

        Letters(char[] letters) {
            this.letters = letters;
        }

        public Letters(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            letters = arg.get("letters", null, char[].class);
        }
    }

    private static char[] roundTrip(char[] letters) throws Exception {
        SchemaChain.Result chain = SchemaGenerator.generateChain(Letters.class);
        byte[] encoded = ObjectCodec.encodeHierarchy(new Letters(letters), chain);
        return ObjectCodec.decodeHierarchy(Letters.class, chain, encoded).letters;
    }

    @Test
    void fieldRoundTrips() throws Exception {
        char[] letters = { 'a', 'Z', 0, 0x7F, 0x80, 0xD7FF, 0xE000, 0xFFFF };
        assertArrayEquals(letters, roundTrip(letters));
    }

    @Test
    void emptyAndNullStayDistinct() throws Exception {
        assertArrayEquals(new char[0], roundTrip(new char[0]));
        assertNull(roundTrip(null));
    }

    /** The return-value and argument form, {@code [9]}, uses the same decoder. */
    @Test
    void topLevelArrayDecodes() throws Exception {
        assertArrayEquals(new char[] { 'A' }, (char[]) decodeElement(DerWriter.writeInteger('A')));
    }

    @Test
    void refusesElementsThatAreNotACharacter() {
        for (int bad : new int[] { -1, 0xD800, 0xDFFF, 0x10000 }) {
            assertThrows(DerException.class, () -> decodeElement(DerWriter.writeInteger(bad)));
        }
        assertThrows(DerException.class, () -> decodeElement(DerWriter.writeUtf8String("A")));
    }

    /** A character outside the BMP takes two chars, which belongs in a String. */
    @Test
    void refusesToEncodeASurrogate() {
        assertThrows(DerException.class, () -> roundTrip(Character.toChars(0x1F600)));
    }

    private static Object decodeElement(byte[] element) throws DerException {
        return DerFieldStore.decodePrimitiveArray(
                DerWriter.writeSequence(List.of(element)), "array:char", ResolutionContext.NONE);
    }
}
