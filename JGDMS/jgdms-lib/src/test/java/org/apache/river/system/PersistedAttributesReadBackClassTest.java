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
package org.apache.river.system;

import java.io.IOException;
import net.jini.config.ConfigurationException;
import net.jini.core.entry.Entry;
import net.jini.lookup.entry.Location;
import net.jini.lookup.entry.Name;
import net.jini.lookup.entry.ServiceControlled;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.PutArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;
import org.junit.Test;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * {@link PersistedAttributes#requireStorable} and
 * {@link PersistedAttributes#requireConfigured} refuse an attribute that is
 * stored and read back as an instance of another class. An unannotated
 * subclass of an {@code @AtomicSerial} entry class is such an attribute: it is
 * written as that superclass (JGDMS-STD-006 sec.3.10), so the service would
 * publish one class now and another after a restart. Runtime tier: fast.
 */
public class PersistedAttributesReadBackClassTest {

    private static final ClassLoader CL =
            PersistedAttributesReadBackClassTest.class.getClassLoader();

    /** An entry that travels in its {@code @AtomicSerial} form. */
    @AtomicSerial
    public static class AtomicAttr implements Entry {
        private static final long serialVersionUID = 1L;
        public String name;

        public static SerialForm[] serialForm() {
            return new SerialForm[]{new SerialForm("name", String.class)};
        }

        public static void serialize(PutArg arg, AtomicAttr a) throws IOException {
            arg.put("name", a.name);
            arg.writeArgs();
        }

        public AtomicAttr() {}

        public AtomicAttr(String name) {
            this.name = name;
        }

        public AtomicAttr(GetArg arg) throws IOException, ClassNotFoundException {
            this(arg.get("name", null, String.class));
        }
    }

    /** Unannotated: its own field has no wire form. */
    public static class SubAttr extends AtomicAttr {
        private static final long serialVersionUID = 1L;
        public String extra = "x";

        public SubAttr() {
            super("n");
        }
    }

    /** As {@link SubAttr}, and {@code ServiceControlled}. */
    public static class ControlledSubAttr extends AtomicAttr implements ServiceControlled {
        private static final long serialVersionUID = 1L;

        public ControlledSubAttr() {
            super("n");
        }
    }

    /** An {@code @AtomicSerial} class over a shipped {@code @SerialEntry} class. */
    @AtomicSerial
    public static class AtomicLocation extends Location {
        private static final long serialVersionUID = 1L;

        public static SerialForm[] serialForm() {
            return new SerialForm[]{new SerialForm("floor", String.class)};
        }

        public static void serialize(PutArg arg, AtomicLocation a) throws IOException {
            arg.put("floor", a.floor);
            arg.writeArgs();
        }

        public AtomicLocation() {}

        public AtomicLocation(GetArg arg) throws IOException, ClassNotFoundException {
            floor = arg.get("floor", null, String.class);
        }
    }

    /** Unannotated subclass of it. */
    public static class Annex extends AtomicLocation {
        private static final long serialVersionUID = 1L;
        public String annex = "east";

        public Annex() {}
    }

    @Test
    public void anAttributeReadBackAsItsSuperclassIsRefusedNamingBothClasses() {
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> PersistedAttributes.requireStorable(new Entry[]{new SubAttr()}, CL));
        assertTrue(refused.getMessage(), refused.getMessage().contains(SubAttr.class.getName()));
        assertTrue(refused.getMessage(),
                refused.getMessage().contains("read back as " + AtomicAttr.class.getName()));
    }

    @Test
    public void theSameBelowAnAtomicSerialClassOverAnEntryClass() {
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> PersistedAttributes.requireStorable(new Entry[]{new Annex()}, CL));
        assertTrue(refused.getMessage(),
                refused.getMessage().contains("read back as " + AtomicLocation.class.getName()));
    }

    /** JoinAdmin answers a ServiceControlled attribute with SecurityException. */
    @Test
    public void aServiceControlledOneIsStillASecurityException() {
        assertThrows(SecurityException.class, () -> PersistedAttributes.requireStorable(
                new Entry[]{new ControlledSubAttr()}, CL));
    }

    /** Configured, it would be published at the first start and changed at the second. */
    @Test
    public void aConfiguredOneStopsTheStartNamingBothClasses() {
        ConfigurationException refused = assertThrows(ConfigurationException.class,
                () -> PersistedAttributes.requireConfigured(
                        new Entry[]{new Name("a"), new Annex()}, CL));
        assertTrue(refused.getMessage(), refused.getMessage().contains(Annex.class.getName()));
        assertTrue(refused.getMessage(),
                refused.getMessage().contains("read back as " + AtomicLocation.class.getName()));
    }

    /** Control: the annotated classes themselves, and a deletion, pass. */
    @Test
    public void attributesReadBackAsTheirOwnClassAreAccepted() throws Exception {
        AtomicLocation location = new AtomicLocation();
        location.floor = "1";
        Entry[] attributes = {new AtomicAttr("n"), location, new Name("a"), null};
        PersistedAttributes.requireStorable(attributes, CL);
        PersistedAttributes.requireConfigured(attributes, CL);
    }
}
