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

package au.net.zeus.jgdms.der.getarg;

import au.net.zeus.jgdms.der.DerException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link EnumName#admitNamedClass}: the rule for an enum whose class a peer NAMES. The order is
 * what is tested: which refusals come before any class is loaded, and that the permission gate
 * is asked before the named class is initialised.
 */
class NamedEnumAdmissionTest {

    /** A supertype that bounds something: not every enum is one. */
    interface Marker { }

    /** Written by the static initialisers below; reading it initialises only this holder. */
    static final class Probe {
        static volatile boolean gatedInitialised;
        static volatile boolean deniedInitialised;
        private Probe() { }
    }

    /** Assignable to {@link Marker}; used only by the test that the gate precedes initialisation. */
    enum Gated implements Marker {
        A;
        static { Probe.gatedInitialised = true; }
    }

    /** Assignable to {@link Marker}; used only by the test of a denying gate. */
    enum Denied implements Marker {
        A;
        static { Probe.deniedInitialised = true; }
    }

    enum Plain implements Marker { P, Q }

    enum Unrelated { X }

    private static final String ABSENT = "no.such.pkg.NoSuchEnum";

    private static String refused(String className, Class<?> expected, List<Class<?>> asked) {
        DerException e = assertThrows(DerException.class, () -> EnumName.admitNamedClass(
                className, expected, ResolutionContext.NONE, "a test value", asked::add));
        return e.getMessage();
    }

    @Test
    void noExpectedTypeIsRefusedBeforeAnyLoadAndTheGateIsNotAsked() {
        List<Class<?>> asked = new ArrayList<>();
        String m = refused(ABSENT, null, asked);
        assertTrue(m.contains("expects no particular type"), m);
        assertTrue(asked.isEmpty());
    }

    @Test
    void expectedEnumAdmitsOnlyItsOwnNameAndLoadsNothing() throws Exception {
        List<Class<?>> asked = new ArrayList<>();
        assertSame(Plain.class, EnumName.admitNamedClass(Plain.class.getName(), Plain.class,
                ResolutionContext.NONE, "a test value", asked::add));
        // An absent class is refused as a name mismatch: the name was never loaded.
        String m = refused(ABSENT, Plain.class, asked);
        assertTrue(m.contains("refused before any class is loaded"), m);
        assertTrue(refused(Unrelated.class.getName(), Plain.class, asked)
                .contains("refused before any class is loaded"));
        // The receiver's own declaration is not a class a peer chose: the gate is not asked.
        assertTrue(asked.isEmpty());
    }

    @Test
    void aTypeEveryEnumSatisfiesIsRefusedBeforeAnyLoad() {
        List<Class<?>> asked = new ArrayList<>();
        for (Class<?> open : new Class<?>[] {Object.class, Enum.class, Comparable.class,
                java.io.Serializable.class}) {
            String m = refused(ABSENT, open, asked);
            assertTrue(m.contains("a type every enum satisfies"), open + ": " + m);
            assertTrue(m.contains("refused before any class is loaded"), m);
        }
        assertTrue(asked.isEmpty());
    }

    @Test
    void underASupertypeTheNamedClassMustBeAnEnumAssignableToIt() {
        List<Class<?>> asked = new ArrayList<>();
        assertTrue(refused(ABSENT, Marker.class, asked).contains("cannot load class"));
        assertTrue(refused(NamedEnumAdmissionTest.class.getName(), Marker.class, asked)
                .contains("is not an enum"));
        assertTrue(refused(Unrelated.class.getName(), Marker.class, asked)
                .contains("is not assignable to"));
        assertTrue(asked.isEmpty(), "the gate is asked only about a class that passed the bound");
    }

    @Test
    void underASupertypeTheGateIsAskedAboutTheNamedClassBeforeItIsInitialised() throws Exception {
        assertFalse(Probe.gatedInitialised, "precondition: Gated not initialised");
        List<Class<?>> asked = new ArrayList<>();
        Class<?> admitted = EnumName.admitNamedClass(Gated.class.getName(), Marker.class,
                ResolutionContext.NONE, "a test value", c -> {
                    assertFalse(Probe.gatedInitialised, "the gate runs before initialisation");
                    asked.add(c);
                });
        assertSame(Gated.class, admitted);
        assertEquals(List.of(Gated.class), asked);
        assertFalse(Probe.gatedInitialised, "admission alone initialises nothing");
    }

    @Test
    void aDenyingGateStopsTheNamedClassBeforeItIsInitialised() {
        assertFalse(Probe.deniedInitialised, "precondition: Denied not initialised");
        assertThrows(SecurityException.class, () -> EnumName.admitNamedClass(
                Denied.class.getName(), Marker.class, ResolutionContext.NONE, "a test value",
                c -> { throw new SecurityException("denied " + c.getName()); }));
        assertFalse(Probe.deniedInitialised, "a denied class is never initialised");
    }

    /** Control: under a supertype that bounds it, a named enum resolves to its constant. */
    @Test
    void controlANamedEnumUnderItsSupertypeResolves() throws Exception {
        assertSame(Plain.Q, EnumName.resolveNamed(Plain.class.getName(), "Q", Marker.class,
                ResolutionContext.NONE, "a test value"));
        DerException e = assertThrows(DerException.class, () -> EnumName.resolveNamed(
                Plain.class.getName(), "NOPE", Marker.class, ResolutionContext.NONE, "a test value"));
        assertTrue(e.getMessage().contains("unknown enum constant"), e.getMessage());
    }
}
