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
package au.net.zeus.jgdms.der.object;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import au.net.zeus.jgdms.der.getarg.ResolutionContext;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.river.api.io.AtomicSerial;
import org.junit.jupiter.api.Test;

/**
 * CL-LATTICE-0049: a class the peer names, and the decoder refuses, must not have had its
 * static initialiser run. A library on the receiver's class path may do something in a static
 * initialiser, so naming a class must not be enough to run it.
 *
 * <p>Encoding an instance initialises its class, which would hide the effect under test. Each
 * case therefore encodes a twin whose name has the same length and rewrites the name in the
 * bytes, so the probe class is first touched by the decoder.
 */
class RefusedClassIsNotInitialisedTest {

    /** Written by the probes' static initialisers. Kept outside them so reading it loads no probe. */
    static final class InitLog {
        static final AtomicBoolean FITS_NOWHERE = new AtomicBoolean(false);
        static final AtomicBoolean NOT_ATOMIC = new AtomicBoolean(false);

        private InitLog() {
        }
    }

    public interface Unrelated {
    }

    /** Encoded in place of {@link ProbAA}: same serial form, name of the same length. */
    @AtomicSerial
    public static final class TwinAA {
        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {new AtomicSerial.SerialForm("text", String.class)};
        }

        public static void serialize(AtomicSerial.PutArg arg, TwinAA o) throws IOException {
            arg.put("text", o.text);
            arg.writeArgs();
        }

        private final String text;

        public TwinAA(String text) {
            this.text = text;
        }

        public TwinAA(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            this.text = (String) arg.get("text", null);
        }
    }

    /** An {@code @AtomicSerial} class with a static initialiser. */
    @AtomicSerial
    public static final class ProbAA {
        static {
            InitLog.FITS_NOWHERE.set(true);
        }

        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {new AtomicSerial.SerialForm("text", String.class)};
        }

        public static void serialize(AtomicSerial.PutArg arg, ProbAA o) throws IOException {
            arg.put("text", o.text);
            arg.writeArgs();
        }

        private final String text;

        public ProbAA(String text) {
            this.text = text;
        }

        public ProbAA(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            this.text = (String) arg.get("text", null);
        }
    }

    /** Encoded in place of {@link ProbBB}. */
    @AtomicSerial
    public static final class TwinBB {
        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {new AtomicSerial.SerialForm("text", String.class)};
        }

        public static void serialize(AtomicSerial.PutArg arg, TwinBB o) throws IOException {
            arg.put("text", o.text);
            arg.writeArgs();
        }

        private final String text;

        public TwinBB(String text) {
            this.text = text;
        }

        public TwinBB(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            this.text = (String) arg.get("text", null);
        }
    }

    /** A class-path class that is not {@code @AtomicSerial} at all, with a static initialiser. */
    public static final class ProbBB {
        static {
            InitLog.NOT_ATOMIC.set(true);
        }

        private ProbBB() {
        }
    }

    private static final String OUTER = RefusedClassIsNotInitialisedTest.class.getName();

    /** The twin's bytes with every occurrence of its class name replaced by the probe's. */
    private static byte[] renamed(byte[] bytes, String twin, String probe) {
        byte[] from = (OUTER + "$" + twin).getBytes(StandardCharsets.UTF_8);
        byte[] to = (OUTER + "$" + probe).getBytes(StandardCharsets.UTF_8);
        assertTrue(from.length == to.length, "the two names must be the same length");
        byte[] out = bytes.clone();
        int replaced = 0;
        for (int i = 0; i + from.length <= out.length; i++) {
            boolean match = true;
            for (int j = 0; j < from.length && match; j++) {
                match = out[i + j] == from[j];
            }
            if (match) {
                System.arraycopy(to, 0, out, i, to.length);
                replaced++;
            }
        }
        assertTrue(replaced > 0, "the encoding must carry the class name");
        return out;
    }

    private static Object decodeInto(byte[] bytes, Class<?> slot) throws Exception {
        return ObjectCodec.decodeNested(bytes, slot, 0, null, ResolutionContext.NONE);
    }

    private static String messages(Throwable t) {
        StringBuilder sb = new StringBuilder();
        for (Throwable c = t; c != null; c = c.getCause()) {
            sb.append(c.getMessage()).append(" | ");
        }
        return sb.toString();
    }

    @Test
    void aClassRefusedForItsSlotIsNotInitialised() throws Exception {
        byte[] bytes = renamed(ObjectCodec.encodeNested(new TwinAA("x"), "s", 0), "TwinAA", "ProbAA");
        assertFalse(InitLog.FITS_NOWHERE.get(), "building the bytes must not initialise the probe");

        Throwable t = assertThrows(Throwable.class, () -> decodeInto(bytes, Unrelated.class));
        assertTrue(messages(t).contains("is not admissible into a nested slot declared '"
                + Unrelated.class.getName() + "'"), messages(t));
        assertFalse(InitLog.FITS_NOWHERE.get(),
                "a class refused for its slot must not have its static initialiser run");

        // Control, same bytes: admitted in a slot that bounds nothing, so the probe does record
        // an initialisation and the renamed bytes are a valid encoding.
        Object back = decodeInto(bytes, Object.class);
        assertTrue(back instanceof ProbAA, "control: the renamed bytes decode as the probe");
        assertTrue(InitLog.FITS_NOWHERE.get(), "control: an admitted class is initialised");
    }

    @Test
    void aClassThatIsNotAtomicSerialIsRefusedWithoutBeingInitialised() throws Exception {
        byte[] bytes = renamed(ObjectCodec.encodeNested(new TwinBB("x"), "s", 0), "TwinBB", "ProbBB");
        assertFalse(InitLog.NOT_ATOMIC.get(), "building the bytes must not initialise the probe");

        // The widest slot there is: nothing about the declaration refuses the class.
        assertThrows(Throwable.class, () -> decodeInto(bytes, Object.class));
        assertFalse(InitLog.NOT_ATOMIC.get(),
                "a class that cannot be decoded must not have its static initialiser run");

        // Control: the probe does record an initialisation when the class is initialised.
        Class.forName(OUTER + "$ProbBB", true, RefusedClassIsNotInitialisedTest.class.getClassLoader());
        assertTrue(InitLog.NOT_ATOMIC.get(), "control: initialising the probe sets the flag");
    }
}
