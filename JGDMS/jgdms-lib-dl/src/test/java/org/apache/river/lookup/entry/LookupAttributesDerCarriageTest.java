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
package org.apache.river.lookup.entry;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.rmi.Remote;
import java.net.URL;
import java.net.URLClassLoader;
import java.rmi.RemoteException;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import net.jini.admin.JoinAdmin;
import net.jini.core.constraint.InvocationConstraints;
import net.jini.core.constraint.MarshallingFormat;
import net.jini.core.discovery.LookupLocator;
import net.jini.core.entry.Entry;
import net.jini.core.entry.EntryWireField;
import net.jini.core.entry.GetEntryArg;
import net.jini.core.entry.PutEntryArg;
import net.jini.core.entry.SerialEntry;
import net.jini.export.Exporter;
import net.jini.io.MarshalledInstance;
import net.jini.jeri.AtomicDerILFactory;
import net.jini.jeri.BasicJeriExporter;
import net.jini.jeri.tcp.TcpServerEndpoint;
import net.jini.lookup.entry.Location;
import net.jini.lookup.entry.Name;
import net.jini.lookup.entry.ServiceInfo;
import net.jini.lookup.entry.Status;
import net.jini.lookup.entry.StatusType;
import net.jini.lookup.entry.UIDescriptor;
import net.jini.lookup.ui.attribute.AccessibleUI;
import net.jini.lookup.ui.attribute.RequiredPackages;
import net.jini.lookup.ui.attribute.UIFactoryTypes;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.PutArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;
import org.junit.Test;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Lookup attributes of shipped and application {@code @SerialEntry} classes are
 * carried in ATOMIC DER, stored and over a {@code JoinAdmin} remote call.
 * Runtime tier: fast.
 */
public class LookupAttributesDerCarriageTest {

    private static final ClassLoader CL =
            LookupAttributesDerCarriageTest.class.getClassLoader();

    /** An application's subclass of a shipped entry class. */
    @SerialEntry
    public static class Wing extends Location {
        public String wing;

        public static EntryWireField[] entryForm() {
            return new EntryWireField[]{new EntryWireField("wing", String.class)};
        }

        public static void serialize(PutEntryArg a, Wing w) throws IOException {
            a.put("wing", w.wing);
            a.writeArgs();
        }

        public Wing() {}

        public Wing(String floor, String room, String building, String wing) {
            super(floor, room, building);
            this.wing = wing;
        }

        public Wing(GetEntryArg a) throws IOException {
            super(a);
            wing = a.get("wing", null, String.class);
        }
    }

    /** Unannotated: it would lose {@code wing} if it travelled as a Location. */
    public static class PlainWing extends Location {
        public String wing = "w";

        public PlainWing() {}
    }

    @SerialEntry
    public static class Shift extends Status {
        public String shift;

        public static EntryWireField[] entryForm() {
            return new EntryWireField[]{new EntryWireField("shift", String.class)};
        }

        public static void serialize(PutEntryArg a, Shift s) throws IOException {
            a.put("shift", s.shift);
            a.writeArgs();
        }

        public Shift() {}

        public Shift(StatusType severity, String shift) {
            super(severity);
            this.shift = shift;
        }

        public Shift(GetEntryArg a) throws IOException {
            super(a);
            shift = a.get("shift", null, String.class);
        }
    }

    private static Entry[] defaults() {
        return new Entry[]{
            new ServiceInfo("n", "m", "v", "1", "model", "serial"),
            new BasicServiceType("JavaSpace")};
    }

    /** Stores as a service does, writes the wrapper out, reads it back and decodes. */
    private static Object stored(Object o) throws Exception {
        MarshalledInstance m = new MarshalledInstance(o, Collections.EMPTY_SET,
                new InvocationConstraints(MarshallingFormat.ATOMIC_DER, null));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ObjectOutputStream out = new ObjectOutputStream(bytes);
        out.writeObject(m);
        out.flush();
        m = (MarshalledInstance) new ObjectInputStream(
                new ByteArrayInputStream(bytes.toByteArray())).readObject();
        return m.get(CL, false, null, null);
    }

    private static <T> T roundTrip(T entry) throws Exception {
        @SuppressWarnings("unchecked")
        T back = (T) stored(entry);
        assertEquals(entry.getClass(), back.getClass());
        assertEquals(entry, back);
        return back;
    }

    @Test
    public void defaultAttributesAndNameRoundTrip() throws Exception {
        for (Entry e : defaults()) roundTrip(e);
        roundTrip(new Name("x"));
        roundTrip(new Name((String) null));
        assertArrayEquals(defaults(), (Entry[]) stored(defaults()));
    }

    @Test
    public void applicationSubclassKeepsInheritedFields() throws Exception {
        Wing back = roundTrip(new Wing("1", "2", "3", "4"));
        assertArrayEquals(new String[]{"1", "2", "3", "4"},
                new String[]{back.floor, back.room, back.building, back.wing});
    }

    @Test
    public void modifyingASubclassKeepsTheFieldsItInherits() {
        Entry[] modified = LookupAttributes.modify(
                new Entry[]{new Wing("1", "2", "3", "4")},
                new Entry[]{new Wing(null, null, null, "4")},
                new Entry[]{new Wing(null, "7", null, "5")});
        Wing wing = (Wing) modified[0];
        assertArrayEquals(new String[]{"1", "7", "3", "5"},
                new String[]{wing.floor, wing.room, wing.building, wing.wing});
    }

    @Test
    public void unannotatedSubclassIsRefused() {
        assertThrows(IOException.class, () -> stored(new PlainWing()));
        assertThrows(IOException.class, () -> stored(new Entry[]{new PlainWing()}));
    }

    @Test
    public void statusSubclassKeepsItsCanonicalSeverity() throws Exception {
        Shift back = (Shift) stored(new Shift(StatusType.WARNING, "night"));
        assertSame(StatusType.WARNING, back.severity);
        assertEquals("night", back.shift);
        assertNull(((Shift) stored(new Shift(null, null))).severity);
    }

    @Test
    public void uiDescriptorCarriesAMarshalledInstanceFactory() throws Exception {
        UIDescriptor ui = new UIDescriptor("role", "toolkit", Collections.emptySet(),
                new MarshalledInstance("the factory"));
        UIDescriptor back = (UIDescriptor) stored(ui);
        assertEquals("role", back.role);
        assertEquals("the factory", back.getUIFactory(CL));
    }

    /** A UI factory that records the thread's context loader while it is rebuilt. */
    @AtomicSerial
    public static class Factory implements java.io.Serializable {
        private static final long serialVersionUID = 1L;
        static volatile ClassLoader contextWhileRead;

        public static SerialForm[] serialForm() {
            return new SerialForm[0];
        }

        public static void serialize(PutArg arg, Factory f) throws IOException {
            arg.writeArgs();
        }

        public Factory() {}

        public Factory(GetArg arg) throws IOException, ClassNotFoundException {
            contextWhileRead = Thread.currentThread().getContextClassLoader();
        }
    }

    private static MarshalledInstance der(Object o) throws IOException {
        return new MarshalledInstance(o, Collections.EMPTY_SET,
                new InvocationConstraints(MarshallingFormat.ATOMIC_DER, null));
    }

    /** A descriptor as an application makes one: with the UI attributes its javadoc asks for. */
    private static UIDescriptor descriptor() throws IOException {
        Set<Object> attributes = new HashSet<>();
        attributes.add(new UIFactoryTypes(Collections.singleton("x.FrameFactory")));
        attributes.add(new RequiredPackages(Collections.singletonMap("x", "1.2")));
        attributes.add(new AccessibleUI());
        return new UIDescriptor("role", "toolkit", attributes, der(new Factory()));
    }

    @Test
    public void uiDescriptorWithUIAttributesTravelsStoredAndOverJoinAdmin() throws Exception {
        UIDescriptor back = (UIDescriptor) stored(descriptor());
        assertEquals(descriptor(), back);
        assertEquals(descriptor().attributes, back.attributes);

        Exporter exporter = new BasicJeriExporter(TcpServerEndpoint.getInstance(0),
                new AtomicDerILFactory(null, null, CL), false, true);
        JoinAdmin admin = (JoinAdmin) exporter.export(new AdminImpl());
        try {
            admin.addLookupAttributes(new Entry[]{descriptor()});
            Entry[] added = admin.getLookupAttributes();
            assertEquals(descriptor(), added[added.length - 1]);
        } finally {
            exporter.unexport(true);
        }
    }

    /** The loader is passed to the unmarshalling; the thread's context loader is left alone. */
    @Test
    public void getUIFactoryNamesItsLoaderAndLeavesTheContextLoaderAlone() throws Exception {
        UIDescriptor ui = descriptor();
        Thread current = Thread.currentThread();
        ClassLoader original = current.getContextClassLoader();
        try (URLClassLoader other =
                new URLClassLoader(new URL[0], null)) {
            current.setContextClassLoader(other);
            Factory.contextWhileRead = null;
            assertTrue(ui.getUIFactory(CL) instanceof Factory);
            assertSame(other, Factory.contextWhileRead);
        } finally {
            current.setContextClassLoader(original);
        }
    }

    public interface Admin extends Remote, JoinAdmin {}

    /** The attribute half of a service's {@code JoinAdmin}. */
    public static class AdminImpl implements Admin {
        private volatile Entry[] attributes = defaults();

        public Entry[] getLookupAttributes() {
            return attributes;
        }

        public void addLookupAttributes(Entry[] add) {
            attributes = LookupAttributes.add(attributes, add);
        }

        public void modifyLookupAttributes(Entry[] templates, Entry[] mods) {
            attributes = LookupAttributes.modify(attributes, templates, mods);
        }

        public String[] getLookupGroups() {
            return new String[0];
        }

        public void addLookupGroups(String[] groups) {}

        public void removeLookupGroups(String[] groups) {}

        public void setLookupGroups(String[] groups) {}

        public LookupLocator[] getLookupLocators() {
            return new LookupLocator[0];
        }

        public void addLookupLocators(LookupLocator[] locators) throws RemoteException {}

        public void removeLookupLocators(LookupLocator[] locators) throws RemoteException {}

        public void setLookupLocators(LookupLocator[] locators) throws RemoteException {}
    }

    @Test
    public void joinAdminGetAddModifyDeleteOverAtomicDer() throws Exception {
        Exporter exporter = new BasicJeriExporter(TcpServerEndpoint.getInstance(0),
                new AtomicDerILFactory(null, null, CL), false, true);
        AdminImpl impl = new AdminImpl();
        JoinAdmin admin = (JoinAdmin) exporter.export(impl);
        try {
            assertArrayEquals(defaults(), admin.getLookupAttributes());

            Wing wing = new Wing("1", "2", "3", "4");
            admin.addLookupAttributes(new Entry[]{new Name("a"), wing});
            Entry[] added = admin.getLookupAttributes();
            assertEquals(4, added.length);
            assertEquals("1", ((Wing) added[3]).floor);
            assertEquals("4", ((Wing) added[3]).wing);

            // Rename the Name; the Location template deletes its subclass.
            admin.modifyLookupAttributes(
                    new Entry[]{new Name((String) null), new Location("1", null, null)},
                    new Entry[]{new Name("b"), null});
            Entry[] modified = admin.getLookupAttributes();
            assertEquals(3, modified.length);
            assertEquals(new Name("b"), modified[2]);
        } finally {
            exporter.unexport(true);
        }
    }
}
