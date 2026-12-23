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

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URL;

import net.jini.core.entry.Entry;
import net.jini.core.entry.UnusableEntryException;

import org.junit.Test;

/**
 * The class name of an <code>EntryRep</code> is chosen by whoever wrote the
 * entry. A name that fails to link in the reader must leave
 * <code>entry()</code> as an <code>UnusableEntryException</code>, the one
 * failure its callers are written to handle, and not as an
 * <code>Error</code>.
 *
 * <p>Runtime tier: fast.
 */
public class EntryRepUnlinkableClassTest {

    public static class Item implements Entry {
        public String name;
        public Item() {}
        public Item(String name) { this.name = name; }
    }

    /** An entry class that cannot be initialized. */
    public static class BadInit implements Entry {
        static {
            if (true) throw new IllegalStateException("static initializer fails");
        }
        public String name;
        public BadInit() {}
    }

    private static void set(EntryRep rep, String field, Object value) throws Exception {
        Field f = EntryRep.class.getDeclaredField(field);
        f.setAccessible(true);
        f.set(rep, value);
    }

    /** Computed from public names only; does not initialize the class. */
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

    /**
     * Twice, because the second attempt fails differently: the first gives
     * ExceptionInInitializerError and every later one NoClassDefFoundError.
     */
    @Test
    public void anEntryClassThatCannotBeInitializedIsUnusable() throws Exception {
        EntryRep rep = received(new Item("x"));
        set(rep, "className", BadInit.class.getName());
        set(rep, "hash", hashOf(BadInit.class));
        for (int i = 0; i < 2; i++) {
            try {
                rep.entry();
                fail("an entry class that cannot be initialized was returned on call " + i);
            } catch (UnusableEntryException expected) {
                assertTrue("call " + i + ": the cause is kept",
                        expected.nestedExceptions != null
                        && expected.nestedExceptions.length == 1
                        && expected.nestedExceptions[0] instanceof LinkageError);
            }
        }
    }

    /**
     * A name that differs only in case from a class in a classpath directory
     * finds that class's file where file names are not case sensitive, and
     * defining it under the wrong name is a NoClassDefFoundError. Skipped
     * where the wrong-case file is not found (a case-sensitive file system,
     * or test classes in a jar): there the name is a ClassNotFoundException,
     * which was always handled.
     */
    @Test
    public void aNameThatDiffersOnlyInCaseIsUnusable() throws Exception {
        String name = Item.class.getName();
        String wrong = name.substring(0, name.length() - "Item".length()) + "item";
        URL right = Item.class.getResource("EntryRepUnlinkableClassTest$Item.class");
        assumeTrue(right != null && "file".equals(right.getProtocol()));
        File wrongFile = new File(new File(right.toURI()).getParentFile(),
                "EntryRepUnlinkableClassTest$item.class");
        assumeTrue("file names are case sensitive here", wrongFile.exists());

        EntryRep rep = received(new Item("x"));
        set(rep, "className", wrong);
        try {
            rep.entry();
            fail("a class was returned for a name that is not its own");
        } catch (UnusableEntryException expected) {
            // refused
        }
    }
}
