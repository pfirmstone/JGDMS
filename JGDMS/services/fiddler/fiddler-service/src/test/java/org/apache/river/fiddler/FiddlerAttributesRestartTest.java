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
package org.apache.river.fiddler;

import java.io.File;
import java.io.IOException;
import java.io.InvalidObjectException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;
import net.jini.admin.JoinAdmin;
import net.jini.config.ConfigurationException;
import net.jini.core.entry.Entry;
import net.jini.core.entry.EntryWireField;
import net.jini.core.entry.GetEntryArg;
import net.jini.core.entry.PutEntryArg;
import net.jini.core.entry.SerialEntry;
import net.jini.entry.AbstractEntry;
import net.jini.io.MarshalledInstance;
import net.jini.lookup.entry.Location;
import net.jini.lookup.entry.Name;
import net.jini.lookup.entry.ServiceControlled;
import net.jini.lookup.entry.ServiceInfo;
import org.apache.river.admin.DestroyAdmin;
import org.apache.river.api.util.Startable;
import org.apache.river.lookup.entry.BasicServiceType;
import org.apache.river.start.lifecycle.LifeCycle;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * The stored lookup attributes survive a write and a read, for the classes a
 * service really publishes and not only {@code @AtomicSerial} fixtures, and a
 * persistent service keeps an attribute it cannot read at one start. Runtime
 * tier: a few seconds; it starts services, each listening on a TCP port.
 */
public class FiddlerAttributesRestartTest {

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

    private final List<Object> started = new ArrayList<>();

    /** Starts the persistent service on {@code store}, with its default exporter. */
    private JoinAdmin boot(File store) throws Exception {
        File file = tmp.newFile();
        Files.write(file.toPath(), ("import " + FiddlerAttributesRestartTest.class.getName() + ";\n"
                + "org.apache.river.fiddler {\n"
                + "  persistenceDirectory = \"" + store.getAbsolutePath().replace('\\', '/') + "\";\n"
                + "  initialLookupGroups = new String[]{};\n"
                + "  initialLookupAttributes = FiddlerAttributesRestartTest.configured();\n"
                + "}\n").getBytes(StandardCharsets.UTF_8));
        Constructor<?> constructor =
                NonActivatableFiddlerImpl.class.getDeclaredConstructor(String[].class, LifeCycle.class);
        constructor.setAccessible(true);
        Object service = constructor.newInstance(new String[]{file.getAbsolutePath()}, null);
        ((Startable) service).start();
        started.add(service);
        return (JoinAdmin) service;
    }

    /** The store as it is on disk, the service still up, as a crash leaves it. */
    private File copy(File store) throws IOException {
        File to = tmp.newFolder();
        try (Stream<Path> all = Files.walk(store.toPath())) {
            for (Path path : (Iterable<Path>) all::iterator) {
                Path target = to.toPath().resolve(store.toPath().relativize(path));
                if (Files.isDirectory(path)) {
                    Files.createDirectories(target);
                } else if (!path.getFileName().toString().endsWith(".lck")) {
                    Files.copy(path, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
        return to;
    }

    private static List<Entry> live(JoinAdmin service) throws Exception {
        return Arrays.asList(service.getLookupAttributes());
    }

    @After
    public void destroyServices() throws InterruptedException {
        Flaky.broken = false;
        for (Object service : started) {
            Thread destroy = new Thread(() -> {
                try {
                    ((DestroyAdmin) service).destroy();
                } catch (Exception e) {
                    System.err.println("destroy failed: " + e);
                }
            });
            destroy.setDaemon(true);
            destroy.start();
            destroy.join(5000);
        }
    }

    /**
     * The first restart replays the logged changes. The template of the
     * modification cannot be read back, so only a log of the resulting set
     * gives the second service what was live in the first.
     */
    @Test
    public void attributeUnreadableAtOneStartIsBackAtTheThird() throws Exception {
        File store = tmp.newFolder();
        JoinAdmin first = boot(store);
        first.addLookupAttributes(new Entry[]{new Flaky("old"), new Name("keep")});
        first.modifyLookupAttributes(
                new Entry[]{new Flaky((String) null)}, new Entry[]{new Flaky("f")});

        File secondStore = copy(store);
        Flaky.broken = true;
        JoinAdmin second = boot(secondStore);
        assertFalse(live(second).contains(new Flaky("f")));
        assertTrue(live(second).contains(new Name("keep")));
        // What the second start wrote: its snapshot, and then also a logged change.
        File snapshotOnly = copy(secondStore);
        second.addLookupAttributes(new Entry[]{new Name("during")});
        File thirdStore = copy(secondStore);
        Flaky.broken = false;

        assertEquals(1, Collections.frequency(live(boot(snapshotOnly)), new Flaky("f")));
        JoinAdmin third = boot(thirdStore);
        assertEquals(1, Collections.frequency(live(third), new Flaky("f")));
        assertFalse(live(third).contains(new Flaky("old")));
        assertTrue(live(third).containsAll(Arrays.asList(
                new Name("keep"), new Name("during"))));
    }

    @Test
    public void attributeTheServiceCouldNotReadBackIsRefused() throws Exception {
        JoinAdmin service = boot(tmp.newFolder());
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
    }

    @Test
    public void configuredAttributeWithoutADerFormStopsTheStart() throws Exception {
        configured = new Entry[]{new PlainWing()};
        try {
            File store = tmp.newFolder();
            Exception failed = assertThrows(Exception.class, () -> boot(store));
            Throwable cause = failed;
            while (cause != null && !(cause instanceof ConfigurationException)) {
                cause = cause.getCause();
            }
            assertNotNull(String.valueOf(failed), cause);
            assertTrue(cause.getMessage(),
                    cause.getMessage().contains(PlainWing.class.getName()));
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
            new BasicServiceType("LookupDiscoveryService"),
            new Name("x"),
            new Wing("1", "2", "3", "4")};
    }

    private static MarshalledInstance[] write(Entry[] attributes) throws Exception {
        Method m = FiddlerImpl.class.getDeclaredMethod(
                "marshalAttributes", FiddlerImpl.class, Entry[].class, List.class);
        m.setAccessible(true);
        return (MarshalledInstance[]) m.invoke(null, null, attributes, new ArrayList<>());
    }

    private static Entry[] read(Object[] stored) throws Exception {
        Method m = FiddlerImpl.class.getDeclaredMethod(
                "unmarshalAttributes", FiddlerImpl.class, Object[].class, List.class);
        m.setAccessible(true);
        return (Entry[]) m.invoke(null, null, stored, new ArrayList<>());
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
        MarshalledInstance[] stored = write(attributes());
        read(stored);
        Thread current = Thread.currentThread();
        ClassLoader original = current.getContextClassLoader();
        try (URLClassLoader blind =
                new URLClassLoader(new URL[0], ClassLoader.getPlatformClassLoader())) {
            current.setContextClassLoader(blind);
            assertRecovered(read(stored));
        } finally {
            current.setContextClassLoader(original);
        }
    }
}
