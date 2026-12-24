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
import java.io.InvalidObjectException;
import java.rmi.MarshalledObject;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import net.jini.config.ConfigurationException;
import net.jini.core.entry.Entry;
import net.jini.core.entry.EntryWireField;
import net.jini.core.entry.GetEntryArg;
import net.jini.core.entry.PutEntryArg;
import net.jini.core.entry.SerialEntry;
import net.jini.io.MarshalledInstance;
import net.jini.lookup.entry.Location;
import net.jini.lookup.entry.Name;
import net.jini.lookup.entry.ServiceControlled;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.PutArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;
import org.junit.Test;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * What {@link PersistedAttributes} does with an attribute it cannot store or
 * read. Runtime tier: fast.
 */
public class PersistedAttributesTest {

    private static final ClassLoader CL = PersistedAttributesTest.class.getClassLoader();

    /** An unannotated subclass of a shipped entry: it has no stored form. */
    public static class PlainLocation extends Location {
        public String wing = "w";

        public PlainLocation() {}
    }

    /** An unannotated {@code ServiceControlled} attribute: it has no stored form. */
    public static class PlainControlled extends Location implements ServiceControlled {
        public PlainControlled() {}
    }

    /** It is written, and its constructor refuses what was written. */
    @SerialEntry
    public static class Unreadable implements Entry {
        public String failure;

        public static EntryWireField[] entryForm() {
            return new EntryWireField[]{new EntryWireField("failure", String.class)};
        }

        public static void serialize(PutEntryArg a, Unreadable u) throws IOException {
            a.put("failure", u.failure);
            a.writeArgs();
        }

        public Unreadable() {}

        public Unreadable(String failure) {
            this.failure = failure;
        }

        public Unreadable(GetEntryArg a) throws IOException {
            String how = a.get("failure", null, String.class);
            if ("linkage".equals(how)) throw new NoClassDefFoundError("simulated");
            if ("security".equals(how)) throw new SecurityException("simulated: denied");
            if ("machine".equals(how)) throw new InternalError("simulated");
            throw new InvalidObjectException("simulated: refused");
        }
    }

    /** As {@link Unreadable}, and {@code ServiceControlled}. */
    @SerialEntry
    public static class UnreadableControlled implements Entry, ServiceControlled {
        public static EntryWireField[] entryForm() {
            return new EntryWireField[0];
        }

        public static void serialize(PutEntryArg a, UnreadableControlled u) throws IOException {
            a.writeArgs();
        }

        public UnreadableControlled() {}

        public UnreadableControlled(GetEntryArg a) throws IOException {
            throw new InvalidObjectException("simulated: refused");
        }
    }

    /** An {@code @AtomicSerial} entry. */
    @AtomicSerial
    public static class AtomicEntry implements Entry {
        public String name;

        public static SerialForm[] serialForm() {
            return new SerialForm[]{new SerialForm("name", String.class)};
        }

        public static void serialize(PutArg arg, AtomicEntry e) throws IOException {
            arg.put("name", e.name);
            arg.writeArgs();
        }

        public AtomicEntry() {}

        public AtomicEntry(GetArg arg) throws IOException, ClassNotFoundException {
            name = arg.get("name", null, String.class);
        }
    }

    /** Unannotated: it is encoded as an {@link AtomicEntry}, without {@code extra}. */
    public static class BelowAtomicEntry extends AtomicEntry {
        public String extra = "x";

        public BelowAtomicEntry() {}
    }

    /** A stored form whose read ends in {@code fault}. */
    private static final class Failing extends MarshalledInstance {
        private static final long serialVersionUID = 1L;
        private final transient Throwable fault;

        Failing(Throwable fault) throws IOException {
            super("stand-in");
            this.fault = fault;
        }

        @Override
        public Object get(ClassLoader defaultLoader, boolean verifyCodebaseIntegrity,
                          ClassLoader verifierLoader, Collection context)
                throws IOException, ClassNotFoundException {
            if (fault instanceof Error) throw (Error) fault;
            if (fault instanceof RuntimeException) throw (RuntimeException) fault;
            if (fault instanceof IOException) throw (IOException) fault;
            throw (ClassNotFoundException) fault;
        }
    }

    private final List<LogRecord> logged = new ArrayList<>();

    private Logger logger() {
        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                logged.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        return logger;
    }

    private long warnings() {
        return logged.stream()
                .filter(r -> r.getLevel() == Level.WARNING && r.getThrown() != null)
                .count();
    }

    private static MarshalledInstance[] marshal(Logger logger, Entry... attributes) {
        return PersistedAttributes.marshal(attributes, new ArrayList<>(), logger);
    }

    @Test
    public void unstorableAttributeIsLeftOutWithAWarning() {
        Logger logger = logger();
        MarshalledInstance[] stored =
                marshal(logger, new Name("a"), new PlainLocation(), new Name("b"));
        assertEquals(2, stored.length);
        assertEquals(1, warnings());
        assertArrayEquals(new Entry[]{new Name("a"), new Name("b")},
                PersistedAttributes.unmarshal(stored, CL, logger, new ArrayList<>()));
    }

    /**
     * Whatever the failure, the stored form comes back to the caller, and the
     * next store holds it.
     */
    @Test
    public void everyUnreadableAttributeIsHandedBackAndStoredAgain() throws Exception {
        Logger logger = logger();
        MarshalledInstance good = marshal(logger, new Name("a"))[0];
        MarshalledInstance[] bad = {
            new Failing(new InvalidObjectException("bad record")),
            new Failing(new ClassNotFoundException("absent")),
            new Failing(new SecurityException("denied")),
            new Failing(new IllegalStateException("no provider")),
            new Failing(new NoClassDefFoundError("missing jar")),
            new Failing(new AssertionError("anything else"))};
        Object[] store = new Object[bad.length + 1];
        System.arraycopy(bad, 0, store, 0, bad.length);
        store[bad.length] = good;

        List<MarshalledInstance> unread = new ArrayList<>();
        assertArrayEquals(new Entry[]{new Name("a")},
                PersistedAttributes.unmarshal(store, CL, logger, unread));
        assertEquals(bad.length, unread.size());
        assertEquals(bad.length, warnings());

        MarshalledInstance[] again =
                PersistedAttributes.marshal(new Entry[]{new Name("a")}, unread, logger);
        assertEquals(bad.length + 1, again.length);
        for (int i = 0; i < bad.length; i++) assertSame(bad[i], again[i + 1]);
    }

    /** A wrapper written by an older release is kept in the current wrapper. */
    @Test
    @SuppressWarnings("deprecation")
    public void unreadableLegacyWrapperIsKept() throws Exception {
        List<MarshalledInstance> unread = new ArrayList<>();
        List<Entry> into = new ArrayList<>();
        assertFalse(PersistedAttributes.read(
                new MarshalledObject<>("not an entry"), CL, logger(), into, unread));
        assertTrue(into.isEmpty());
        assertEquals(1, unread.size());
    }

    @Test
    public void aVirtualMachineErrorPropagates() throws Exception {
        Failing store = new Failing(new OutOfMemoryError("simulated"));
        List<MarshalledInstance> unread = new ArrayList<>();
        assertThrows(OutOfMemoryError.class, () -> PersistedAttributes.read(
                store, CL, logger(), new ArrayList<>(), unread));
        assertTrue(unread.isEmpty());
        assertThrows(InternalError.class, () -> PersistedAttributes.requireStorable(
                new Entry[]{new Unreadable("machine")}, CL));
    }

    @Test
    public void positionalReadKeepsNullAndRefusesAGap() {
        Logger logger = logger();
        MarshalledInstance[] stored = marshal(logger, null, new Name("a"));
        Entry[] all = PersistedAttributes.unmarshalAll(stored, CL, logger);
        assertNotNull(all);
        assertEquals(2, all.length);
        assertNull(all[0]);
        assertNull(PersistedAttributes.unmarshalAll(
                new Object[]{stored[0], "not a wrapper"}, CL, logger));
    }

    @Test
    public void unstorableChangeIsRefusedByName() {
        PersistedAttributes.requireStorable(new Entry[]{null, new Name("a")}, CL);
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> PersistedAttributes.requireStorable(
                        new Entry[]{new PlainLocation()}, CL));
        assertTrue(refused.getMessage().contains(PlainLocation.class.getName()));
    }

    /** Encoding it is not enough: it has to be read back. */
    @Test
    public void changeThatCannotBeReadBackIsRefused() {
        for (String how : new String[]{"refused", "linkage", "security"}) {
            IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                    () -> PersistedAttributes.requireStorable(
                            new Entry[]{new Unreadable(how)}, CL));
            assertTrue(refused.getMessage().contains(Unreadable.class.getName()));
        }
    }

    /** A denial while reading back reaches the administrator as what it is. */
    @Test
    public void deniedReadBackStaysASecurityException() {
        ClassLoader denying = new ClassLoader(CL) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve)
                    throws ClassNotFoundException {
                if (name.equals(Name.class.getName())) {
                    throw new SecurityException("simulated: denied");
                }
                return super.loadClass(name, resolve);
            }
        };
        assertThrows(SecurityException.class, () -> PersistedAttributes.requireStorable(
                new Entry[]{new Name("a")}, denying));
    }

    @Test
    public void unstorableServiceControlledAttributeIsStillASecurityException() {
        assertThrows(SecurityException.class, () -> PersistedAttributes.requireStorable(
                new Entry[]{new PlainControlled()}, CL));
        assertThrows(SecurityException.class, () -> PersistedAttributes.requireStorable(
                new Entry[]{new UnreadableControlled()}, CL));
    }

    @Test
    public void configuredAttributeWithoutADerFormIsRefusedByName() throws Exception {
        PersistedAttributes.requireConfigured(null, CL);
        PersistedAttributes.requireConfigured(new Entry[]{new Name("a")}, CL);
        ConfigurationException refused = assertThrows(ConfigurationException.class,
                () -> PersistedAttributes.requireConfigured(
                        new Entry[]{new Name("a"), new PlainLocation()}, CL));
        assertTrue(refused.getMessage().contains(PlainLocation.class.getName()));
    }

    /** Accepted, it would be published now and missing after the next start. */
    @Test
    public void configuredAttributeThatCannotBeReadBackIsRefusedByName() {
        for (String how : new String[]{"refused", "linkage"}) {
            ConfigurationException refused = assertThrows(ConfigurationException.class,
                    () -> PersistedAttributes.requireConfigured(
                            new Entry[]{new Unreadable(how)}, CL));
            assertTrue(refused.getMessage().contains(Unreadable.class.getName()));
        }
    }

    /**
     * An older release stored any Serializable attribute. One with no DER form can still be
     * read, but the next snapshot cannot hold it, so its stored form must be kept.
     */
    @Test
    public void attributeThatCannotBeStoredAgainIsHandedBack() throws Exception {
        Logger logger = logger();
        MarshalledInstance old = new MarshalledInstance(new PlainLocation());
        assertTrue("control: it can be read", old.get(CL, false, null, null) instanceof PlainLocation);
        List<MarshalledInstance> unread = new ArrayList<>();
        Entry[] read = PersistedAttributes.unmarshal(
                new Object[]{old, new MarshalledInstance(new Name("a"))}, CL, logger, unread);
        assertArrayEquals("the JOSS form of a class that has a DER form is published",
                new Entry[]{new Name("a")}, read);
        assertEquals(1, unread.size());
        assertSame(old, unread.get(0));
        assertEquals(1, warnings());
        assertEquals(2, PersistedAttributes.marshal(read, unread, logger).length);
    }

    /** It would come back at the next start as its superclass, without its own fields. */
    @Test
    public void attributeThatComesBackAsItsSuperclassIsRefused() throws Exception {
        PersistedAttributes.requireStorable(new Entry[]{new AtomicEntry()}, CL);
        assertThrows(IllegalArgumentException.class, () -> PersistedAttributes.requireStorable(
                new Entry[]{new BelowAtomicEntry()}, CL));
        assertThrows(ConfigurationException.class, () -> PersistedAttributes.requireConfigured(
                new Entry[]{new BelowAtomicEntry()}, CL));
    }
}
