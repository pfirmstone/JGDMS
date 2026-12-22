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
package org.apache.river.reggie.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicInteger;

import net.jini.core.entry.Entry;
import net.jini.core.entry.EntryWireField;
import net.jini.core.entry.GetEntryArg;
import net.jini.core.entry.SerialEntry;

import org.junit.Test;

/**
 * The class name and class hash of an attribute's <code>EntryRep</code> are
 * chosen by whoever registered the attribute, and the client that looks the
 * service up turns the name into a class. A name that is not an entry class
 * must be refused before anything of that class is run. The same invariant
 * as Outrigger's test of the same name.
 *
 * <p>Runtime tier: fast.
 */
public class EntryRepNonEntryClassTest {

    public static class Item implements Entry {
        public String name;
        public Item() {}
        public Item(String name) { this.name = name; }
    }

    static final AtomicInteger constructed = new AtomicInteger();

    /** Public, with a public no-arg constructor and Item's one field, and not an entry. */
    public static class NotAnEntry {
        public String name;
        public NotAnEntry() { constructed.incrementAndGet(); }
    }

    static final AtomicInteger entryFormRuns = new AtomicInteger();

    /** Not an entry, but marked so that its <code>entryForm()</code> is called for its hash. */
    @SerialEntry
    public static class NotAnEntrySerial {
        public NotAnEntrySerial() { constructed.incrementAndGet(); }
        public NotAnEntrySerial(GetEntryArg arg) { constructed.incrementAndGet(); }
        public static EntryWireField[] entryForm() {
            entryFormRuns.incrementAndGet();
            return new EntryWireField[] { new EntryWireField("name", String.class) };
        }
    }

    /**
     * A rep as a client receives it, naming <code>named</code> as its class
     * with the hash that class has here. The descriptor is built directly,
     * as the registrant's JVM would, so nothing is cached for the class in
     * this JVM's <code>ClassMapper</code>.
     */
    private static EntryRep received(Class<?> named) throws Exception {
        EntryRep rep = EntryRep.toEntryRep(new Entry[] { new Item("x") }, false, true)[0];
        EntryClass forged = new EntryClass(named, new EntryClass(Object.class, null));
        Field f = EntryRep.class.getDeclaredField("eclass");
        f.setAccessible(true);
        f.set(rep, forged);
        assertEquals(named.getName(), rep.eclass.getName());
        return rep;
    }

    @Test
    public void aClassThatIsNotAnEntryIsNeverConstructed() throws Exception {
        EntryRep rep = received(NotAnEntry.class);
        constructed.set(0);
        assertNull("a class that is not an Entry was returned as one", rep.get());
        assertEquals("the registrant's class was instantiated before it was refused",
                0, constructed.get());
    }

    /**
     * The refusal comes before the local class hash is worked out, because
     * the hash of a <code>@SerialEntry</code> class runs its
     * <code>entryForm()</code>. Building the forged descriptor runs it once
     * here, as it would in the registrant's JVM, so the count starts again
     * afterwards.
     */
    @Test
    public void aSerialEntryClassThatIsNotAnEntryRunsNoRegistrantCode() throws Exception {
        EntryRep rep = received(NotAnEntrySerial.class);
        constructed.set(0);
        entryFormRuns.set(0);
        assertNull("a class that is not an Entry was returned as one", rep.get());
        assertEquals("the registrant's entryForm() ran before the refusal",
                0, entryFormRuns.get());
        assertEquals("the registrant's class was instantiated before it was refused",
                0, constructed.get());
    }

    /** The control: a rep naming an entry class through the same route still unmarshals. */
    @Test
    public void anEntryClassResolvedByNameStillUnmarshals() throws Exception {
        Entry e = received(Item.class).get();
        assertTrue(e instanceof Item);
        assertEquals("x", ((Item) e).name);
    }
}
