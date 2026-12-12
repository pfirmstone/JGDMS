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
package au.net.zeus.jgdms.der.marshal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import au.net.zeus.jgdms.der.object.ResolveAndCarrierBoundTest.Greeting;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import net.jini.io.MarshalledInstance;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * CL-LATTICE-0043: {@code MarshalledInstance.get()}, {@code get(boolean)} and the four-argument
 * {@code get} unmarshal with no type, and a DER instance refuses a record read that way before
 * its class is loaded; the typed getters are unchanged. A value whose class the bytes cannot
 * choose (a {@code String}) still reads untyped, and a JOSS instance is unaffected.
 */
class MarshalledInstanceNoTypeGetTest {

    @BeforeEach
    void reset() {
        Greeting.DECODED.set(false);
    }

    private static DerMarshalledInstance ofGreeting() throws IOException {
        DerMarshalledInstance mi = new DerMarshalledInstance(new Greeting("hi"), Collections.emptyList());
        assertFalse(Greeting.DECODED.get(), "encode must not trip the decode probe");
        return mi;
    }

    private static void assertRefusedUntyped(IOException e) {
        assertTrue(e.getMessage().contains("expects no particular type"), e.getMessage());
        assertFalse(Greeting.DECODED.get(), "the record's constructor must not have run");
    }

    @Test
    void getWithNoArgumentsRefusesARecordBeforeItsClassIsConstructed() throws Exception {
        DerMarshalledInstance mi = ofGreeting();
        assertRefusedUntyped(assertThrows(IOException.class, mi::get));
    }

    @Test
    void getWithOnlyTheIntegrityFlagRefusesARecordBeforeItsClassIsConstructed() throws Exception {
        DerMarshalledInstance mi = ofGreeting();
        assertRefusedUntyped(assertThrows(IOException.class, () -> mi.get(false)));
    }

    @Test
    void theFourArgumentGetRefusesARecordBeforeItsClassIsConstructed() throws Exception {
        DerMarshalledInstance mi = ofGreeting();
        assertRefusedUntyped(assertThrows(IOException.class, () -> mi.get(null, false, null, null)));
    }

    @Test
    void controlTheTypedGetReadsTheSameRecord() throws Exception {
        DerMarshalledInstance mi = ofGreeting();
        Greeting back = mi.get(false, Greeting.class);
        assertEquals("hi", back.text());
        assertTrue(Greeting.DECODED.get(), "control: admitted, so constructed");
    }

    /** A loader that records every name it is asked for, then delegates to the test's loader. */
    private static final class RecordingLoader extends ClassLoader {
        final List<String> asked = Collections.synchronizedList(new ArrayList<>());

        RecordingLoader() {
            super(MarshalledInstanceNoTypeGetTest.class.getClassLoader());
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            asked.add(name);
            return super.loadClass(name, resolve);
        }

        boolean wasAskedForGreeting() {
            synchronized (asked) {
                return asked.contains(Greeting.class.getName());
            }
        }
    }

    @Test
    void theUntypedGetRefusesARecordBeforeTheClassItNamesIsLoaded() throws Exception {
        DerMarshalledInstance mi = ofGreeting();
        RecordingLoader loader = new RecordingLoader();
        assertRefusedUntyped(assertThrows(IOException.class, () -> mi.get(loader, false, null, null)));
        assertFalse(loader.wasAskedForGreeting(),
                "the loader was asked for the class the record names; asked=" + loader.asked);
    }

    @Test
    void controlTheTypedGetAsksTheSameLoaderForTheClassTheRecordNames() throws Exception {
        DerMarshalledInstance mi = ofGreeting();
        RecordingLoader loader = new RecordingLoader();
        Greeting back = mi.get(loader, false, null, null, Greeting.class);
        assertEquals("hi", back.text());
        assertTrue(loader.wasAskedForGreeting(),
                "control: the recorder sees the load on this path; asked=" + loader.asked);
    }

    @Test
    void anUntypedGetOfAStringStillReturnsIt() throws Exception {
        DerMarshalledInstance mi = new DerMarshalledInstance("plain", Collections.emptyList());
        assertEquals("plain", mi.get());
        assertEquals("plain", mi.get(false));
    }

    @Test
    void anUntypedGetOfAJossInstanceStillWorks() throws Exception {
        MarshalledInstance joss = new MarshalledInstance("joss");
        assertEquals("joss", joss.get());
        assertEquals("joss", joss.get(false));
    }
}
