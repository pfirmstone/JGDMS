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

import au.net.zeus.jgdms.der.DerWriter;
import au.net.zeus.jgdms.der.object.fixtures.AnyFieldRecord;
import au.net.zeus.jgdms.der.schema.AtomicSerialFieldDef;
import au.net.zeus.jgdms.der.schema.AtomicSerialSchemaRecord;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A null {@code Any} value has one encoding, the bare DER NULL. A NULL inside the {@code [20]}
 * record wrapper is refused: read as null it is a second encoding of the same value, and the
 * strictly ascending check of a {@code set:} or {@code map:} compares encodings, so it would let
 * a set hold null twice and a map hold the null key twice.
 *
 * <p>The bytes are written by hand from X.690 and the {@code Any} tag registry; the encoder writes
 * none of the refused forms. Each refusal has a control beside it that decodes.
 */
class AnyNullHasOneEncodingTest {

    private static byte[] hex(String octets) {
        return HexFormat.ofDelimiter(" ").parseHex(octets);
    }

    /** Decodes an {@code AnyFieldRecord} whose one field is sent as {@code wireType}. */
    private static Object decode(String wireType, String fieldOctets) throws Exception {
        AtomicSerialSchemaRecord schema = new AtomicSerialSchemaRecord(AnyFieldRecord.class.getName(),
                (byte[]) null, List.of(new AtomicSerialFieldDef("value", wireType)));
        return ObjectCodec.decode(AnyFieldRecord.class, schema,
                DerWriter.writeSequence(List.of(hex(fieldOctets)))).getValue();
    }

    private static void assertRefused(String wireType, String fieldOctets) {
        IOException e = assertThrows(IOException.class, () -> decode(wireType, fieldOctets));
        boolean named = false;
        for (Throwable c = e; c != null && !named; c = c.getCause() == c ? null : c.getCause()) {
            named = c.getMessage() != null && c.getMessage().contains("must not wrap NULL");
        }
        assertTrue(named, e::toString);
    }

    @Test
    void aNullInAnObjectFieldIsTheBareNull() throws Exception {
        assertNull(decode("any", "05 00"));
        // [20] EXPLICIT { NULL }
        assertRefused("any", "B4 02 05 00");
    }

    @Test
    void aSetCannotHoldNullTwice() throws Exception {
        // controls: SET OF { NULL } and SET OF { NULL, [3] 1 }
        assertEquals(1, ((Set<?>) decode("set:any", "31 02 05 00")).size());
        assertEquals(2, ((Set<?>) decode("set:any", "31 05 05 00 83 01 01")).size());
        // SET OF { NULL, [20] { NULL } }: ascending octets, one value twice
        assertRefused("set:any", "31 06 05 00 B4 02 05 00");
    }

    @Test
    void aMapCannotHoldTheNullKeyTwice() throws Exception {
        // control: SET OF { SEQUENCE { NULL, [3] 1 } }
        assertEquals(1, ((Map<?, ?>) decode("map:{any}{any}", "31 07 30 05 05 00 83 01 01")).size());
        // SET OF { SEQUENCE { NULL, [3] 1 }, SEQUENCE { [20] { NULL }, [3] 2 } }: keys ascending
        assertRefused("map:{any}{any}", "31 10 30 05 05 00 83 01 01 30 07 B4 02 05 00 83 01 02");
    }
}
