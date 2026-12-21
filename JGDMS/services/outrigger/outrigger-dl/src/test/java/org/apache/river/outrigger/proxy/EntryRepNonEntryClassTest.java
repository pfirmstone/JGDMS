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
package org.apache.river.outrigger.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

import net.jini.core.entry.Entry;
import net.jini.core.entry.EntryWireField;
import net.jini.core.entry.GetEntryArg;
import net.jini.core.entry.SerialEntry;
import net.jini.core.entry.UnusableEntryException;

import org.junit.Test;

/**
 * The class name and class hash of an <code>EntryRep</code> are chosen by
 * whoever wrote the entry, and the client that reads or takes it turns the
 * name into a class. A name that is not an entry class must be refused before
 * anything of that class is run.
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

    /** Public, with a public no-arg constructor, and not an entry. */
    public static class NotAnEntry {
        public String name;
        public NotAnEntry() { constructed.incrementAndGet(); }
    }

    private static void set(EntryRep rep, String field, Object value) throws Exception {
        Field f = EntryRep.class.getDeclaredField(field);
        f.setAccessible(true);
        f.set(rep, value);
    }

    /** The hash a writer would send for the class; it is computed from public names only. */
    private static Long hashOf(Class<?> c) throws Exception {
        Method m = EntryRep.class.getDeclaredMethod("findHash", Class.class, boolean.class);
        m.setAccessible(true);
        return (Long) m.invoke(null, c, Boolean.TRUE);
    }

    /** A rep as a client receives it: the class is not yet resolved. */
    private static EntryRep received(Item item) throws Exception {
        EntryRep rep = new EntryRep(item);
        set(rep, "realClass", null);
        return rep;
    }

    @Test
    public void aClassThatIsNotAnEntryIsNeverConstructed() throws Exception {
        EntryRep rep = received(new Item("x"));
        set(rep, "className", NotAnEntry.class.getName());
        set(rep, "hash", hashOf(NotAnEntry.class));
        constructed.set(0);
        try {
            rep.entry();
            fail("a class that is not an Entry was returned as one");
        } catch (UnusableEntryException expected) {
            // refused
        }
        assertEquals("the writer's class was instantiated before it was refused",
                0, constructed.get());
    }

    static final AtomicInteger entryFormRuns = new AtomicInteger();

    /**
     * Not an entry, but marked so that <code>findHash</code> calls its
     * <code>entryForm()</code>, which is writer code.
     */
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
     * The refusal comes before the class hash is worked out, because the
     * hash of a <code>@SerialEntry</code> class runs its
     * <code>entryForm()</code>. The hash is the writer's choice and is not
     * computed here, so it is first computed inside <code>entry()</code>, and
     * only if the check is after it.
     */
    @Test
    public void aSerialEntryClassThatIsNotAnEntryRunsNoWriterCode() throws Exception {
        EntryRep rep = received(new Item("x"));
        set(rep, "className", NotAnEntrySerial.class.getName());
        set(rep, "hash", Long.valueOf(0L));
        constructed.set(0);
        entryFormRuns.set(0);
        try {
            rep.entry();
            fail("a class that is not an Entry was returned as one");
        } catch (UnusableEntryException expected) {
            // refused
        }
        assertEquals("the writer's entryForm() ran before the refusal",
                0, entryFormRuns.get());
        assertEquals("the writer's class was instantiated before it was refused",
                0, constructed.get());
    }

    /**
     * The first refusal leaves the refused class cached in the rep, so the
     * check must not depend on the class still having to be resolved.
     */
    @Test
    public void aSecondCallStillRefusesWithoutConstructing() throws Exception {
        EntryRep rep = received(new Item("x"));
        set(rep, "className", NotAnEntry.class.getName());
        set(rep, "hash", hashOf(NotAnEntry.class));
        constructed.set(0);
        for (int i = 0; i < 2; i++) {
            try {
                rep.entry();
                fail("a class that is not an Entry was returned as one on call " + i);
            } catch (UnusableEntryException expected) {
                // refused
            }
        }
        assertEquals("the writer's class was instantiated on a later call",
                0, constructed.get());
    }

    /** The control: a rep whose class is resolved by name still unmarshals. */
    @Test
    public void anEntryClassResolvedByNameStillUnmarshals() throws Exception {
        Entry e = received(new Item("x")).entry();
        assertTrue(e instanceof Item);
        assertEquals("x", ((Item) e).name);
    }
}
