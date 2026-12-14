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
package au.net.zeus.jgdms.api.codebase;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

/**
 * CL-ATOMICDER-0026: {@code String.getBytes(UTF_8)} encodes an unpaired
 * surrogate as {@code '?'}, so two different strings signed to the same TBS
 * bytes.  {@link DerTbs#utf8(String)} must refuse such a string.  Runtime
 * tier: fast (milliseconds).
 */
public class DerTbsTest {

    private static void assertRefused(String value) {
        try {
            byte[] encoded = DerTbs.utf8(value);
            fail(new StringBuilder("an unpaired surrogate was encoded as ")
                    .append(Arrays.toString(encoded)).toString());
        } catch (IllegalArgumentException expected) {
            // refused
        }
    }

    @Test
    public void unpairedHighSurrogateIsRefused() {
        assertRefused("a\uD800b");
    }

    @Test
    public void unpairedLowSurrogateIsRefused() {
        assertRefused("a\uDC00b");
    }

    @Test
    public void reversedSurrogatePairIsRefused() {
        assertRefused("\uDC00\uD800");
    }

    @Test
    public void trailingHighSurrogateIsRefused() {
        assertRefused("abc\uD800");
    }

    /** The surrogate string and the '?' string must not both be signable to the same bytes. */
    @Test
    public void aSurrogateAndAQuestionMarkDoNotSignToTheSameBytes() {
        byte[] question = DerTbs.utf8("a?b");
        assertRefused("a\uD800b");
        assertEquals(5, question.length);
    }

    @Test
    public void aWellFormedSupplementaryPairEncodesAsFourUtf8Octets() {
        String clef = new String(Character.toChars(0x1D11E));
        byte[] encoded = DerTbs.utf8(clef);
        assertEquals(0x0C, encoded[0]);
        assertEquals(4, encoded[1]);
        assertArrayEquals(clef.getBytes(StandardCharsets.UTF_8),
                Arrays.copyOfRange(encoded, 2, encoded.length));
    }

    @Test
    public void emptyStringStillEncodes() {
        assertArrayEquals(new byte[]{ 0x0C, 0x00 }, DerTbs.utf8(""));
    }
}
