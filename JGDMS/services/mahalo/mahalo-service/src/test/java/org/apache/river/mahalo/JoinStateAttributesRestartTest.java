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
package org.apache.river.mahalo;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InvalidObjectException;
import java.io.ObjectInput;
import java.io.ObjectInputStream;
import java.io.ObjectOutput;
import java.io.ObjectOutputStream;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import net.jini.config.Configuration;
import net.jini.config.ConfigurationException;
import net.jini.config.ConfigurationProvider;
import net.jini.core.entry.Entry;
import net.jini.core.entry.EntryWireField;
import net.jini.core.entry.GetEntryArg;
import net.jini.core.entry.PutEntryArg;
import net.jini.core.entry.SerialEntry;
import net.jini.core.lookup.ServiceID;
import net.jini.entry.AbstractEntry;
import net.jini.id.UuidFactory;
import net.jini.lookup.entry.Location;
import net.jini.lookup.entry.Name;
import net.jini.lookup.entry.ServiceControlled;
import net.jini.lookup.entry.ServiceInfo;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.PutArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;
import org.apache.river.lookup.entry.BasicServiceType;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * The join state's attributes survive a write and a read, for the classes a
 * service really publishes and not only {@code @AtomicSerial} fixtures, and an
 * attribute that cannot be read at one start is kept for a later one. Runtime
 * tier: fast.
 */
public class JoinStateAttributesRestartTest {

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    /** What the configuration returns for {@code initialLookupAttributes}. */
    private static volatile Entry[] configured = new Entry[0];

    public static Entry[] configured() {
        return configured.clone();
    }

    /** An unannotated {@code ServiceControlled} attribute: it has no DER form. */
    public static class PlainControlled extends Location implements ServiceControlled {
        public PlainControlled() {}
    }

    /** Unannotated: it has no DER form. */
    public static class PlainWing extends Location {
        public String wing = "w";

        public PlainWing() {}
    }

    /** Cannot be read while {@link #broken}, as when a jar is missing for one start. */
    @SerialEntry
    public static class Flaky extends AbstractEntry {
        private static final long serialVersionUID = 1L;
        static volatile boolean broken;
        public String v;

        public static EntryWireField[] entryForm() {
            return new EntryWireField[]{new EntryWireField("v", String.class)};
        }

        public static void serialize(PutEntryArg a, Flaky f) throws IOException {
            a.put("v", f.v);
            a.writeArgs();
        }

        public Flaky() {}

        public Flaky(String v) {
            this.v = v;
        }

        public Flaky(GetEntryArg a) throws IOException {
            if (broken) throw new NoClassDefFoundError("simulated: a jar is missing");
            v = a.get("v", null, String.class);
            if (v == null) throw new InvalidObjectException("v is null");
        }
    }

    private Configuration config() throws Exception {
        File file = tmp.newFile();
        Files.write(file.toPath(), ("import " + JoinStateAttributesRestartTest.class.getName() + ";\n"
                + "org.apache.river.mahalo {\n"
                + "  initialLookupGroups = new String[]{};\n"
                + "  initialLookupAttributes = JoinStateAttributesRestartTest.configured();\n"
                + "}\n").getBytes(StandardCharsets.UTF_8));
        return ConfigurationProvider.getInstance(new String[]{file.getAbsolutePath()},
                JoinStateAttributesRestartTest.class.getClassLoader());
    }

    /** Starts a join state as the service does: recovery, then {@code startManager}. */
    private JoinStateManager start(File store) throws Exception {
        JoinStateManager manager = new JoinStateManager(store.getAbsolutePath());
        manager.recover();
        if (manager.getServiceUuid() == null) {
            manager.setServiceUuid(UuidFactory.generate());
        }
        manager.startManager(config(), new ServiceStandIn(), new ServiceID(1L, 2L),
                new Entry[]{new Name("base")});
        return manager;
    }

    /** The store as a stopped service leaves it, in a directory of its own. */
    private File copy(File store) throws IOException {
        File to = tmp.newFolder();
        for (File file : store.listFiles()) {
            Files.copy(file.toPath(), new File(to, file.getName()).toPath());
        }
        return to;
    }

    /** A stand-in for the service's proxy: a join manager accepts only an { } one. */
    @AtomicSerial
    public static class ServiceStandIn {
        public static SerialForm[] serialForm() {
            return new SerialForm[0];
        }

        public static void serialize(PutArg arg, ServiceStandIn s) throws IOException {
            arg.writeArgs();
        }

        public ServiceStandIn() {}

        public ServiceStandIn(GetArg arg) {}
    }

    private static List<Entry> live(JoinStateManager manager) {
        return Arrays.asList(manager.getLookupAttributes());
    }

    @Test
    public void attributeUnreadableAtOneStartIsBackAtTheThird() throws Exception {
        File store = tmp.newFolder();
        JoinStateManager first = start(store);
        first.addLookupAttributes(new Entry[]{new Flaky("f"), new Name("keep")});
        first.stop();

        File secondStore = copy(store);
        Flaky.broken = true;
        try {
            JoinStateManager second = start(secondStore);
            assertFalse(live(second).contains(new Flaky("f")));
            assertTrue(live(second).contains(new Name("keep")));
            second.addLookupAttributes(new Entry[]{new Name("during")});
            second.stop();
        } finally {
            Flaky.broken = false;
        }

        JoinStateManager third = start(copy(secondStore));
        try {
            assertEquals(1, Collections.frequency(live(third), new Flaky("f")));
            assertTrue(live(third).containsAll(Arrays.asList(
                    new Name("base"), new Name("keep"), new Name("during"))));
        } finally {
            third.stop();
        }
    }

    @Test
    public void attributeTheServiceCouldNotReadBackIsRefused() throws Exception {
        JoinStateManager service = start(tmp.newFolder());
        List<Entry> before = live(service);
        // No DER form at all, and a form this service cannot read back.
        assertThrows(IllegalArgumentException.class,
                () -> service.addLookupAttributes(new Entry[]{new PlainWing()}));
        assertThrows(IllegalArgumentException.class,
                () -> service.addLookupAttributes(new Entry[]{new Flaky((String) null)}));
        assertThrows(SecurityException.class,
                () -> service.addLookupAttributes(new Entry[]{new PlainControlled()}));
        // Matches nothing, so only the check on the modification sets can refuse it.
        assertThrows(IllegalArgumentException.class, () -> service.modifyLookupAttributes(
                new Entry[]{new PlainWing()}, new Entry[]{new PlainWing()}));
        assertEquals(before, live(service));
        service.stop();
    }

    @Test
    public void configuredAttributeWithoutADerFormStopsTheStart() throws Exception {
        configured = new Entry[]{new PlainWing()};
        try {
            File store = tmp.newFolder();
            ConfigurationException refused = assertThrows(ConfigurationException.class,
                    () -> start(store));
            assertTrue(refused.getMessage(),
                    refused.getMessage().contains(PlainWing.class.getName()));
        } finally {
            configured = new Entry[0];
        }
    }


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

    private static Entry[] attributes() {
        return new Entry[]{
            new ServiceInfo("n", "m", "v", "1", "model", "serial"),
            new BasicServiceType("TransactionManager"),
            new Name("x"),
            new Wing("1", "2", "3", "4")};
    }

    private static byte[] write(Entry[] attributes) throws Exception {
        Method m = JoinStateManager.class.getDeclaredMethod(
                "writeAttributes", Entry[].class, List.class, ObjectOutput.class);
        m.setAccessible(true);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ObjectOutputStream out = new ObjectOutputStream(bytes);
        m.invoke(null, attributes, new ArrayList<>(), out);
        out.flush();
        return bytes.toByteArray();
    }

    private static Entry[] read(byte[] bytes) throws Exception {
        Method m = JoinStateManager.class.getDeclaredMethod(
                "readAttributes", ObjectInput.class, List.class);
        m.setAccessible(true);
        return (Entry[]) m.invoke(null,
                new ObjectInputStream(new ByteArrayInputStream(bytes)), new ArrayList<>());
    }

    private static void assertRecovered(Entry[] recovered) {
        assertArrayEquals(attributes(), recovered);
        assertEquals("1", ((Wing) recovered[3]).floor);
        assertEquals("4", ((Wing) recovered[3]).wing);
    }

    @Test
    public void attributesSurviveWriteAndRead() throws Exception {
        assertRecovered(read(write(attributes())));
    }

    /** The read names its class loader: a context loader that sees nothing changes nothing. */
    @Test
    public void readDoesNotUseTheContextLoader() throws Exception {
        byte[] bytes = write(attributes());
        read(bytes);
        Thread current = Thread.currentThread();
        ClassLoader original = current.getContextClassLoader();
        try (URLClassLoader blind =
                new URLClassLoader(new URL[0], ClassLoader.getPlatformClassLoader())) {
            current.setContextClassLoader(blind);
            assertRecovered(read(bytes));
        } finally {
            current.setContextClassLoader(original);
        }
    }
}
