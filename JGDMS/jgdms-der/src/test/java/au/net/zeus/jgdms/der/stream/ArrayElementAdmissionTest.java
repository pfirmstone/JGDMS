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
package au.net.zeus.jgdms.der.stream;

import au.net.zeus.jgdms.der.getarg.ResolutionContext;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.PutArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An element of a top-level array item is admitted against the array's own
 * component class before it is built.
 * <p>
 * Invariant (STD-008 section 16.2, the pre-construction admission gate): a
 * class the sender names is constructed only where the receiving slot can hold
 * it. The slot of an array element is the array, whose component class is on
 * the wire. Before 2026-12-23 a top-level array admitted every element against
 * {@code Object}, so an element of any {@code @AtomicSerial} class was built,
 * and the mismatch then left the decoder as an unchecked
 * {@code IllegalArgumentException} from {@code Array.set}.
 * <p>
 * The forged stream is a genuine {@code BravoRec[]} whose component class
 * name alone is replaced by the equally long {@code AlphaRec}. Runtime tier: fast.
 */
public class ArrayElementAdmissionTest {

    private static final ClassLoader CL = ArrayElementAdmissionTest.class.getClassLoader();

    @AtomicSerial
    public static class AlphaRec {
        public static SerialForm[] serialForm() {
            return new SerialForm[]{ new SerialForm("value", String.class) };
        }
        public static void serialize(PutArg arg, AlphaRec a) throws IOException {
            arg.put("value", a.value);
            arg.writeArgs();
        }
        final String value;
        public AlphaRec(String value) { this.value = value; }
        public AlphaRec(GetArg arg) throws IOException, ClassNotFoundException {
            this(arg.get("value", null, String.class));
        }
    }

    /** Set when the decoder builds a {@link BravoRec}. */
    static volatile boolean bravoBuiltByDecoder;

    @AtomicSerial
    public static class BravoRec {
        public static SerialForm[] serialForm() {
            return new SerialForm[]{ new SerialForm("value", String.class) };
        }
        public static void serialize(PutArg arg, BravoRec b) throws IOException {
            arg.put("value", b.value);
            arg.writeArgs();
        }
        final String value;
        public BravoRec(String value) { this.value = value; }
        public BravoRec(GetArg arg) throws IOException, ClassNotFoundException {
            this(arg.get("value", null, String.class));
            bravoBuiltByDecoder = true;
        }
    }

    private static byte[] streamOf(Object o) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DerMarshalOutputStream out = new DerMarshalOutputStream(bos, Collections.emptyList(), CL);
        out.writeObject(o);
        out.flush();
        out.close();
        return bos.toByteArray();
    }

    private static Object readStream(byte[] bytes) throws Exception {
        DerMarshalInputStream in = new DerMarshalInputStream(
                new ByteArrayInputStream(bytes), ResolutionContext.of(CL));
        return in.readObject(Object.class);
    }

    /** Replaces the first occurrence of {@code from} with the equally long {@code to}. */
    private static byte[] forgeFirst(byte[] bytes, String from, String to) {
        byte[] f = from.getBytes(StandardCharsets.UTF_8);
        byte[] t = to.getBytes(StandardCharsets.UTF_8);
        assertEquals(f.length, t.length, "a forgery must not change any length");
        byte[] out = bytes.clone();
        for (int i = 0; i + f.length <= out.length; i++) {
            boolean match = true;
            for (int j = 0; j < f.length && match; j++) match = out[i + j] == f[j];
            if (match) {
                System.arraycopy(t, 0, out, i, t.length);
                return out;
            }
        }
        throw new AssertionError("the forgery must hit: " + from);
    }

    @Test
    public void control_theUnforgedArrayDecodes() throws Exception {
        Object back = readStream(streamOf(new BravoRec[]{ new BravoRec("b") }));
        assertTrue(back instanceof BravoRec[]);
        assertEquals("b", ((BravoRec[]) back)[0].value);
    }

    @Test
    public void elementOfAnotherClass_isRefusedBeforeItIsBuilt_withAnIOException() throws Exception {
        byte[] forged = forgeFirst(streamOf(new BravoRec[]{ new BravoRec("b") }),
                "$BravoRec", "$AlphaRec");
        bravoBuiltByDecoder = false;
        // IOException, not a RuntimeException: the caller's unmarshalling failure path must see it.
        assertThrows(IOException.class, () -> readStream(forged));
        assertFalse(bravoBuiltByDecoder,
                "a BravoRec was built for an array that says its component is AlphaRec");
    }
}
