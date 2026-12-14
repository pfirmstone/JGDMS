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
package au.net.zeus.jgdms.der.getarg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import au.net.zeus.jgdms.der.DerException;
import au.net.zeus.jgdms.der.DerReader;
import au.net.zeus.jgdms.der.DerWriter;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/**
 * A class the peer names, at the two class-by-name sites of {@code der.getarg}, must not have its
 * static initialiser run by being named. The names are passed as text, and each probe is reached
 * only through its class literal or its name, so nothing here initialises one before the
 * assertion. Each probe has its own flag and is used by one test, since a class initialises once
 * per JVM.
 *
 * <ul>
 *   <li>{@link EnumName#admitNamedClass} ({@code WireTypes.loadClass} in {@code EnumName}): the
 *       enum a peer names where the receiver declares a supertype. Refused when the class is not
 *       an enum, and when it is an enum that does not fit the declared type.</li>
 *   <li>{@code WireTypes.decode} of a {@code java.lang.Class} value, and of an array of them
 *       ({@code resolveClass}): there is no refusal at that site. The receiver declared Class, so
 *       the value is admitted; the proof is that loading it does not initialise it.</li>
 * </ul>
 */
class NamedClassIsNotInitialisedTest {

    /** Written by the probes' static initialisers. Kept outside them so reading it loads no probe. */
    static final class InitLog {
        static final AtomicBoolean ENUM_NOT_AN_ENUM = new AtomicBoolean(false);
        static final AtomicBoolean ENUM_NOT_ASSIGNABLE = new AtomicBoolean(false);
        static final AtomicBoolean CLASS_VALUE = new AtomicBoolean(false);
        static final AtomicBoolean CLASS_ARRAY_ELEMENT = new AtomicBoolean(false);

        private InitLog() {
        }
    }

    /** A supertype that bounds something: not every enum is one. */
    interface Marker {
    }

    /** Named where an enum is required; it is not an enum. */
    public static final class ProbNotEnum {
        static {
            InitLog.ENUM_NOT_AN_ENUM.set(true);
        }
    }

    /** An enum that is not a {@link Marker}. */
    public enum ProbEnumUnrelated {
        A;

        static {
            InitLog.ENUM_NOT_ASSIGNABLE.set(true);
        }
    }

    public static final class ProbClassValue {
        static {
            InitLog.CLASS_VALUE.set(true);
        }
    }

    public static final class ProbClassElement {
        static {
            InitLog.CLASS_ARRAY_ELEMENT.set(true);
        }
    }

    private static final ClassLoader LOADER = NamedClassIsNotInitialisedTest.class.getClassLoader();

    private static void initialise(Class<?> probe) throws ClassNotFoundException {
        Class.forName(probe.getName(), true, LOADER);
    }

    @Test
    void aNamedClassThatIsNotAnEnumIsRefusedWithoutBeingInitialised() throws Exception {
        String name = ProbNotEnum.class.getName();
        assertFalse(InitLog.ENUM_NOT_AN_ENUM.get(), "precondition: the probe is not initialised");

        DerException e = assertThrows(DerException.class, () -> EnumName.admitNamedClass(
                name, Marker.class, ResolutionContext.NONE, "a test value", c -> { }));
        assertTrue(e.getMessage().contains("class '" + name + "' named for a test value is not an enum"),
                e.getMessage());
        assertFalse(InitLog.ENUM_NOT_AN_ENUM.get(),
                "a named class refused as not an enum must not have its static initialiser run");

        // Control: the probe does record an initialisation when the class is initialised.
        initialise(ProbNotEnum.class);
        assertTrue(InitLog.ENUM_NOT_AN_ENUM.get(), "control: initialising the probe sets the flag");
    }

    @Test
    void aNamedEnumThatDoesNotFitTheDeclaredTypeIsRefusedWithoutBeingInitialised() throws Exception {
        String name = ProbEnumUnrelated.class.getName();
        assertFalse(InitLog.ENUM_NOT_ASSIGNABLE.get(), "precondition: the probe is not initialised");

        DerException e = assertThrows(DerException.class, () -> EnumName.admitNamedClass(
                name, Marker.class, ResolutionContext.NONE, "a test value", c -> { }));
        assertTrue(e.getMessage().contains("enum class '" + name + "' named for a test value is not "
                + "assignable to " + Marker.class.getName()), e.getMessage());
        assertFalse(InitLog.ENUM_NOT_ASSIGNABLE.get(),
                "a named enum refused for the declared type must not have its static initialiser run");

        // Control: resolving a constant is what initialises an enum; it flips the flag.
        assertSame(ProbEnumUnrelated.A, new EnumName("A").resolve(ProbEnumUnrelated.class, "a test value"));
        assertTrue(InitLog.ENUM_NOT_ASSIGNABLE.get(), "control: resolving a constant initialises the enum");
    }

    @Test
    void aClassValueTheReceiverDeclaresIsLoadedWithoutBeingInitialised() throws Exception {
        assertFalse(InitLog.CLASS_VALUE.get(), "precondition: the probe is not initialised");
        byte[] wire = DerWriter.writeUtf8String(ProbClassValue.class.getName());

        Object decoded = WireTypes.decode(new DerReader(wire), "java.lang.Class", ResolutionContext.NONE);
        assertSame(ProbClassValue.class, decoded, "a Class value the receiver declares is admitted");
        assertFalse(InitLog.CLASS_VALUE.get(),
                "loading a Class value by name must not run the class's static initialiser");

        // Control: the probe does record an initialisation when the class is initialised.
        initialise(ProbClassValue.class);
        assertTrue(InitLog.CLASS_VALUE.get(), "control: initialising the probe sets the flag");
    }

    @Test
    void aClassArrayElementTheReceiverDeclaresIsLoadedWithoutBeingInitialised() throws Exception {
        assertFalse(InitLog.CLASS_ARRAY_ELEMENT.get(), "precondition: the probe is not initialised");
        byte[] wire = DerWriter.writeSequence(List.of(
                DerWriter.writeUtf8String(ProbClassElement.class.getName())));

        Object decoded = WireTypes.decode(new DerReader(wire), "array:java.lang.Class", ResolutionContext.NONE);
        Class<?>[] classes = (Class<?>[]) decoded;
        assertEquals(1, classes.length);
        assertSame(ProbClassElement.class, classes[0], "a Class[] the receiver declares is admitted");
        assertFalse(InitLog.CLASS_ARRAY_ELEMENT.get(),
                "loading a Class array element by name must not run the class's static initialiser");

        initialise(ProbClassElement.class);
        assertTrue(InitLog.CLASS_ARRAY_ELEMENT.get(), "control: initialising the probe sets the flag");
    }
}
