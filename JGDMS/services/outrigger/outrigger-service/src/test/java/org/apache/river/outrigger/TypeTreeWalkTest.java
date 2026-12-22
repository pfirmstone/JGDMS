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
package org.apache.river.outrigger;

import static org.junit.Assert.assertEquals;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.apache.river.outrigger.proxy.EntryRep;
import org.junit.Test;

/**
 * {@link TypeTree#subTypes} over class names that do not form a tree. The names are the client's (the chain
 * of every stored entry and of every registered template), so a rep can name a class twice, two reps can name
 * each other, and a chain can be as long as its message. The walk must end, and must return each name once.
 * Before review4-fable (2026-12-21) the walk recursed along the names and threw StackOverflowError on each of
 * these shapes.
 *
 * <p>Runtime tier: fast (no server, no I/O).
 */
public class TypeTreeWalkTest {

    /** A rep carrying only the class names the type tree reads. */
    private static EntryRep named(String className, String... superclasses) throws Exception {
        EntryRep rep = new EntryRep();
        set(rep, "className", className);
        set(rep, "superclasses", superclasses);
        return rep;
    }

    private static void set(EntryRep rep, String field, Object value) throws Exception {
        Field f = EntryRep.class.getDeclaredField(field);
        f.setAccessible(true);
        f.set(rep, value);
    }

    /** Every name the walk returns, in the order returned (duplicates kept). */
    private static List<String> walk(TypeTree tree, String from) {
        List<String> names = new ArrayList<String>();
        for (Iterator<String> i = tree.subTypes(from); i.hasNext(); ) names.add(i.next());
        return names;
    }

    private static Set<String> setOf(String... names) {
        return new TreeSet<String>(Arrays.asList(names));
    }

    private static void assertWalk(TypeTree tree, String from, String... expected) {
        List<String> walked = walk(tree, from);
        assertEquals(setOf(expected), new TreeSet<String>(walked));
        assertEquals("each name once", expected.length, walked.size());
    }

    @Test(timeout = 10000L)
    public void honestChainsAreWalkedFromAnyClassAndFromMatchAny() throws Exception {
        TypeTree tree = new TypeTree();
        tree.addTypes(named("p.Leaf", "p.Mid", "p.Base"));
        tree.addTypes(named("p.Other"));
        assertWalk(tree, "p.Base", "p.Base", "p.Mid", "p.Leaf");
        assertWalk(tree, "p.Mid", "p.Mid", "p.Leaf");
        assertWalk(tree, "p.Leaf", "p.Leaf");
        assertWalk(tree, EntryRep.matchAnyClassName(), "p.Base", "p.Mid", "p.Leaf", "p.Other");
    }

    @Test(timeout = 10000L)
    public void repNamingItsOwnClassAsItsSuperclassEndsTheWalk() throws Exception {
        TypeTree tree = new TypeTree();
        tree.addTypes(named("p.A", "p.A"));
        assertWalk(tree, "p.A", "p.A");
        assertWalk(tree, EntryRep.matchAnyClassName(), "p.A");
    }

    @Test(timeout = 10000L)
    public void repNamingASuperclassTwiceEndsTheWalk() throws Exception {
        TypeTree tree = new TypeTree();
        tree.addTypes(named("p.Sub", "p.Base", "p.Base"));
        assertWalk(tree, "p.Base", "p.Base", "p.Sub");
        assertWalk(tree, EntryRep.matchAnyClassName(), "p.Base", "p.Sub");
    }

    @Test(timeout = 10000L)
    public void twoRepsNamingEachOtherEndTheWalk() throws Exception {
        TypeTree tree = new TypeTree();
        tree.addTypes(named("p.A", "p.B"));
        tree.addTypes(named("p.B", "p.A"));
        assertWalk(tree, "p.A", "p.A", "p.B");
        assertWalk(tree, "p.B", "p.A", "p.B");
        assertWalk(tree, EntryRep.matchAnyClassName(), "p.A", "p.B");
    }

    /** 200000 names: far deeper than a thread stack holds as recursive calls. */
    @Test(timeout = 60000L)
    public void veryLongChainIsWalkedWithoutRecursion() throws Exception {
        int length = 200000;
        String[] chain = new String[length];
        for (int i = 0; i < length; i++) chain[i] = new StringBuilder("p.Deep").append(i).toString();
        TypeTree tree = new TypeTree();
        tree.addTypes(named("p.Leaf", chain));
        assertEquals(length + 1, walk(tree, EntryRep.matchAnyClassName()).size());
        assertEquals(length + 1, walk(tree, chain[length - 1]).size());
    }
}
