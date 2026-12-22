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

import java.lang.reflect.Field;
import java.util.Arrays;
import net.jini.core.entry.Entry;
import net.jini.entry.AbstractEntry;
import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

/**
 * {@link EntryRep#matches} binds a template to its own class hash (CL-TURNSTILE-0008,
 * RL-JGDMS-0376): an entry of the template's class must carry the same class hash, an entry of a
 * subclass must carry the same hash at the position of the template's class in its superclass chain,
 * and a template whose class is not in the entry's chain matches nothing. A match-any template is
 * exempt. The field comparison is unchanged.
 *
 * <p>Runtime tier: fast (no server, no I/O).
 */
public class EntryRepMatchesTest {

    public static class Base extends AbstractEntry {
        public String x;
        public Base() { }
        public Base(String x) { this.x = x; }
    }

    public static class Mid extends Base {
        public String y;
        public Mid() { }
        public Mid(String x, String y) { super(x); this.y = y; }
    }

    /** The chain of a Leaf is [Mid, Base, AbstractEntry]: Base is at position 1. */
    public static class Leaf extends Mid {
        public String z;
        public Leaf() { }
        public Leaf(String x, String y, String z) { super(x, y); this.z = z; }
    }

    /** Unrelated to Base, Mid and Leaf. */
    public static class Other extends AbstractEntry {
        public String q;
        public Other() { }
        public Other(String q) { this.q = q; }
    }

    private static EntryRep rep(Entry entry) throws Exception {
        return new EntryRep(entry);
    }

    /** {@code entry}'s rep with its own class hash changed: another version of its class. */
    private static EntryRep otherLeafVersion(Entry entry) throws Exception {
        EntryRep rep = new EntryRep(entry);
        Field f = EntryRep.class.getDeclaredField("hash");
        f.setAccessible(true);
        f.setLong(rep, f.getLong(rep) ^ 1L);
        return rep;
    }

    /** {@code entry}'s rep with its hash changed at the given chain positions. */
    private static EntryRep otherVersionAt(Entry entry, int... positions) throws Exception {
        EntryRep rep = new EntryRep(entry);
        long[] hashes = rep.getHashes().clone();
        for (int k : positions) hashes[k] ^= 1L;
        Field f = EntryRep.class.getDeclaredField("hashes");
        f.setAccessible(true);
        f.set(rep, hashes);
        return rep;
    }

    @Test
    public void entryOfTheTemplatesClassMatchesWhenTheClassHashIsEqual() throws Exception {
        assertEquals(true, rep(new Mid()).matches(rep(new Mid("a", "b"))));
    }

    @Test
    public void entryOfTheTemplatesClassDoesNotMatchWhenTheClassHashDiffers() throws Exception {
        assertEquals(false, rep(new Mid()).matches(otherLeafVersion(new Mid("a", "b"))));
    }

    @Test
    public void subclassEntryMatchesASuperclassTemplateWhenTheHashAtItsPositionIsEqual() throws Exception {
        assertEquals(true, rep(new Base()).matches(rep(new Leaf("a", "b", "c"))));
        assertEquals(true, rep(new Mid()).matches(rep(new Leaf("a", "b", "c"))));
    }

    @Test
    public void subclassEntryDoesNotMatchWhenTheHashAtTheTemplatesPositionDiffers() throws Exception {
        // Base is at position 1 of a Leaf's chain, Mid at position 0.
        assertEquals(false, rep(new Base()).matches(otherVersionAt(new Leaf("a", "b", "c"), 1)));
        assertEquals(false, rep(new Mid()).matches(otherVersionAt(new Leaf("a", "b", "c"), 0)));
    }

    @Test
    public void onlyTheHashAtTheTemplatesPositionCounts() throws Exception {
        assertEquals(true, rep(new Base()).matches(otherVersionAt(new Leaf("a", "b", "c"), 0, 2)));
        assertEquals(true, rep(new Base()).matches(otherLeafVersion(new Leaf("a", "b", "c"))));
    }

    @Test
    public void templateWhoseClassIsNotInTheEntrysChainMatchesNothing() throws Exception {
        assertEquals(false, rep(new Other()).matches(rep(new Leaf("a", "b", "c"))));
        assertEquals(false, rep(new Leaf()).matches(rep(new Base("a"))));
        assertEquals(false, rep(new Leaf()).matches(rep(new Mid("a", "b"))));
    }

    @Test
    public void matchAnyTemplateMatchesEveryEntryOfEveryVersion() throws Exception {
        EntryRep any = EntryRep.matchAnyEntryRep();
        assertEquals(true, any.matches(rep(new Leaf("a", "b", "c"))));
        assertEquals(true, any.matches(otherLeafVersion(new Other("q"))));
        assertEquals(true, any.matches(otherVersionAt(new Leaf("a", "b", "c"), 0, 1, 2)));
    }

    @Test
    public void fieldValuesStillDecideWhenTheClassVersionAgrees() throws Exception {
        assertEquals(true, rep(new Mid("a", null)).matches(rep(new Mid("a", "b"))));
        assertEquals(false, rep(new Mid("a", null)).matches(rep(new Mid("z", "b"))));
        assertEquals(true, rep(new Base("a")).matches(rep(new Leaf("a", "b", "c"))));
        assertEquals(false, rep(new Base("a")).matches(rep(new Leaf("z", "b", "c"))));
    }

    /**
     * No fields and no superclass but Object: the legacy class hash is the digest of nothing, which is
     * also the hash of the match-any stand-in, and neither has a field slice. MEASURED 2026-12-21 at
     * 1f8bfa4ac: both hashes 957977401221134810, so {@code matchAnyRep.equals} was true of a Marker
     * template and it skipped the class-version check (review4-fable F1).
     */
    public static class Marker implements Entry {
        public Marker() { }
    }

    public static class MarkerSub extends Marker {
        public String v;
        public MarkerSub() { }
        public MarkerSub(String v) { this.v = v; }
    }

    @Test
    public void fieldlessTemplateMatchesItsOwnVersion() throws Exception {
        assertEquals(true, rep(new Marker()).matches(rep(new Marker())));
        assertEquals(true, rep(new Marker()).matches(rep(new MarkerSub("v"))));
    }

    @Test
    public void fieldlessTemplateIsNotTakenForMatchAny() throws Exception {
        // Another version of Marker itself, of Marker under a subclass, and an unrelated class.
        assertEquals(false, rep(new Marker()).matches(otherLeafVersion(new Marker())));
        assertEquals(false, rep(new Marker()).matches(otherVersionAt(new MarkerSub("v"), 0)));
        assertEquals(false, rep(new Marker()).matches(rep(new Other("q"))));
    }

    /** A candidate as {@code restore} can leave it: built with the recovery constructor, fields set directly. */
    private static EntryRep bare(String className, String[] superclasses, long[] hashes) throws Exception {
        EntryRep rep = new EntryRep();
        setField(rep, "className", className);
        setField(rep, "superclasses", superclasses);
        setField(rep, "hashes", hashes);
        return rep;
    }

    private static void setField(EntryRep rep, String name, Object value) throws Exception {
        Field f = EntryRep.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(rep, value);
    }

    /**
     * Nothing checks a rep restored from the log the way the wire constructor checks one off the wire, so
     * the chain arrays can be null or of unequal length there. Such a candidate is refused, not matched and
     * not an error. (review4-fable: with either guard removed no test failed.)
     */
    @Test
    public void candidateWithoutChainArraysOrWithTooFewHashesIsRefused() throws Exception {
        EntryRep allWildcards = rep(new Base());
        assertEquals(false, allWildcards.matches(bare("x.Sub", null, null)));
        assertEquals(false, allWildcards.matches(bare("x.Sub", new String[] { Base.class.getName() }, null)));
        assertEquals(false, allWildcards.matches(bare("x.Sub", new String[] { Base.class.getName() }, new long[0])));
    }

    /**
     * CL-TURNSTILE-0011: {@code shareWith} shares generic data to save memory and must never change what an
     * entry says about its class. A second entry of the same class name whose chain or hash differs from the
     * first one's keeps its own chain and hash; one with an identical chain is unchanged.
     */
    @Test
    public void shareWithChangesNothingUnlessClassNameHashAndChainAreIdentical() throws Exception {
        EntryRep first = rep(new Leaf("a", "b", "c"));

        EntryRep same = rep(new Leaf("x", "y", "z"));
        same.shareWith(first);
        assertArrayEquals(first.getHashes(), same.getHashes());
        assertArrayEquals(first.superclasses(), same.superclasses());

        EntryRep otherChain = otherVersionAt(new Leaf("x", "y", "z"), 1);
        long[] ownHashes = otherChain.getHashes();
        otherChain.shareWith(first);
        assertArrayEquals(ownHashes, otherChain.getHashes());
        assertEquals(false, Arrays.equals(first.getHashes(), otherChain.getHashes()));

        // Same class hash, same chain hashes, one superclass NAME different: the names are the writer's own.
        EntryRep otherNames = rep(new Leaf("x", "y", "z"));
        String[] names = otherNames.superclasses();
        names[0] = "some.other.Mid";
        Field namesField = EntryRep.class.getDeclaredField("superclasses");
        namesField.setAccessible(true);
        namesField.set(otherNames, names);
        otherNames.shareWith(first);
        assertArrayEquals(names, otherNames.superclasses());

        EntryRep otherHash = otherLeafVersion(new Leaf("x", "y", "z"));
        long hashBefore = otherHash.getHash();
        otherHash.shareWith(first);
        assertEquals(hashBefore, otherHash.getHash());

        EntryRep otherClass = rep(new Mid("x", "y"));
        String[] midNames = otherClass.superclasses();
        otherClass.shareWith(first);
        assertEquals(Mid.class.getName(), otherClass.classFor());
        assertArrayEquals(midNames, otherClass.superclasses());
    }
}
