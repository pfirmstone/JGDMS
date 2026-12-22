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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.lang.reflect.Field;
import java.util.Arrays;
import net.jini.entry.AbstractEntry;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * {@link EntryRep#restore} of the match-any stand-in (CL-TURNSTILE-0009). A registration made with a null
 * template logs the stand-in, whose body is empty by construction and is not DER. Decoding it failed with
 * "Unexpected end of DER input", so one {@code notify(null, ...)} stopped a persistent space restarting
 * (MEASURED by review4-opus and review4-fable at 1f8bfa4ac).
 *
 * <p>Runtime tier: fast (no server, no I/O beyond memory).
 */
public class EntryRepRestoreTest {

    public static class Thing extends AbstractEntry {
        public String x;
        public Thing() { }
        public Thing(String x) { this.x = x; }
    }

    private static EntryRep storedAndRestored(EntryRep rep) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ObjectOutputStream out = new ObjectOutputStream(bytes);
        rep.store(out);
        out.flush();
        EntryRep restored = new EntryRep();
        restored.restore(new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray())));
        return restored;
    }

    @Test
    public void restoredMatchAnyStandInIsStillMatchAnyAndIsNotTheSameObject() throws Exception {
        EntryRep restored = storedAndRestored(EntryRep.matchAnyEntryRep());
        assertEquals(false, restored == EntryRep.matchAnyEntryRep());
        assertEquals(EntryRep.matchAnyClassName(), restored.classFor());
        assertEquals(true, restored.matches(new EntryRep(new Thing("a"))));
    }

    @Test
    public void emptyBodyUnderAnyOtherClassNameIsStillRefusedAtRestore() throws Exception {
        EntryRep notMatchAny = EntryRep.matchAnyEntryRep();
        EntryRep copy = storedAndRestored(notMatchAny);
        Field className = EntryRep.class.getDeclaredField("className");
        className.setAccessible(true);
        className.set(copy, Thing.class.getName());
        try {
            storedAndRestored(copy);
            fail("an empty body under another class name must not be restored");
        } catch (IOException expected) {
            // the DER decode refuses it, as before
        }
    }

    /**
     * An entry whose class name is the stand-in's but whose body is a real encoding is decoded at restore, and keeps
     * its slices; only an EMPTY body under that name is the stand-in (review5-sonnet F1: dropping the empty-body
     * test from the guard in {@link EntryRep#restore} passed every test). Without the test such an entry came
     * back with no slices, unlike the entry that was stored; a client can send one, since the unmarshal
     * constructor checks no class name.
     *
     * <p>Runtime tier: fast (no server, no I/O beyond memory).
     */
    @Test
    public void nonEmptyBodyUnderTheStandInsClassNameIsStillDecodedAtRestore() throws Exception {
        EntryRep rep = new EntryRep(new Thing("a"));
        Field className = EntryRep.class.getDeclaredField("className");
        className.setAccessible(true);
        className.set(rep, EntryRep.matchAnyClassName());
        assertEquals(1, rep.numFields());
        assertNotNull(rep.sliceBytes(0));
        EntryRep restored = storedAndRestored(rep);
        assertEquals(EntryRep.matchAnyClassName(), restored.classFor());
        assertEquals(rep.numFields(), restored.numFields());
        assertEquals(false, restored.isWildcard(0));
        assertTrue(Arrays.equals(rep.sliceBytes(0), restored.sliceBytes(0)));
    }
}
