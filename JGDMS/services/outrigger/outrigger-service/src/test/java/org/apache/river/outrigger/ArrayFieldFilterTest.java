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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.Arrays;
import java.util.Set;

import org.junit.Test;

import net.jini.core.entry.Entry;
import net.jini.space.FilterRejectedException;

import org.apache.river.outrigger.proxy.EntryRep;
import org.apache.river.outrigger.proxy.FilterEnvelope;

import au.net.zeus.jgdms.cel.authoring.CelEncoder;
import au.net.zeus.jgdms.cel.authoring.CelRecordBuilder;
import au.net.zeus.jgdms.cel.authoring.CelTextParser;
import au.net.zeus.jgdms.cel.verifier.DerSchemaChainView;
import au.net.zeus.jgdms.cel.verifier.SchemaView;
import au.net.zeus.jgdms.der.DerReader;
import au.net.zeus.jgdms.der.entry.EntryRepV2Codec;
import au.net.zeus.jgdms.der.getarg.DerFieldStore;

/**
 * Filters over array fields, from rule text through admission to the verdict on
 * a stored entry. An array whose bytes do not match its declared type must
 * exclude the entry, never match it.
 */
public class ArrayFieldFilterTest {

    public static class Tagged implements Entry {
        public String[] roles;
        public int[] ids;
        public long[] stamps;
        public double[] scores;
        public boolean[] flags;
        public short[] ranks;
        public float[] readings;
        public char[] grades;
        public Integer[] counts;
        public Double[] weights;
        public Tagged() {}
    }

    private static Tagged roles(String... values) {
        Tagged t = new Tagged();
        t.roles = values;
        return t;
    }

    private static boolean matches(String rule, Tagged candidate) throws Exception {
        EntryRep template = new EntryRep(new Tagged());
        SchemaView schema = new DerSchemaChainView(
                EntryRepV2Codec.decodeEntrySchemaChain(template.bodyBytes()).chain());
        byte[] envelope = FilterEnvelope.encode(CelEncoder.encode(
                CelRecordBuilder.predicate(CelTextParser.parse(rule, schema))));
        CompiledFilter filter = FilterAdmission.admit(envelope, template);
        return FilterEval.matches(FilterSet.of(filter), new EntryRep(candidate));
    }

    @Test
    public void findsAStringInAStringArray() throws Exception {
        assertTrue(matches("\"admin\" in roles", roles("ops", "admin")));
        assertFalse(matches("\"admin\" in roles", roles("ops", "administrator")));
        assertFalse(matches("\"admin\" in roles", roles()));
    }

    @Test
    public void findsIntegersAndBooleans() throws Exception {
        Tagged t = new Tagged();
        t.ids = new int[] { 3, 7 };
        t.stamps = new long[] { 1L << 60 };
        t.flags = new boolean[] { false };
        t.ranks = new short[] { -2 };
        assertTrue(matches("-2 in ranks", t));
        assertTrue(matches("7 in ids", t));
        assertFalse(matches("8 in ids", t));
        assertTrue(matches("1152921504606846976 in stamps", t));
        assertTrue(matches("false in flags", t));
        assertFalse(matches("true in flags", t));
    }

    @Test
    public void findsFloatingPointNumbers() throws Exception {
        Tagged t = new Tagged();
        t.scores = new double[] { 0.1, 2.5, 4.0 };
        t.readings = new float[] { 1.5f };
        assertTrue(matches("0.1 in scores", t));
        assertTrue(matches("2.5 in scores", t));
        assertFalse(matches("3.5 in scores", t));
        assertTrue("an int equals a double of the same value", matches("4 in scores", t));
        assertTrue(matches("1.5 in readings", t));
        assertFalse(matches("2.5 in readings", t));
    }

    /** CEL has only double: a float element is widened, not the literal narrowed. */
    @Test
    public void comparesAFloatElementAsTheDoubleItWidensTo() throws Exception {
        Tagged t = new Tagged();
        t.readings = new float[] { 0.1f };
        assertFalse(matches("0.1 in readings", t));
        assertTrue(matches("0.10000000149011612 in readings", t));
    }

    @Test
    public void findsValuesInBoxedArrays() throws Exception {
        Tagged t = new Tagged();
        t.counts = new Integer[] { 3, 7 };
        t.weights = new Double[] { 2.5 };
        assertTrue(matches("7 in counts", t));
        assertFalse(matches("8 in counts", t));
        assertTrue(matches("2.5 in weights", t));
    }

    @Test
    public void excludesABoxedArrayHoldingNull() throws Exception {
        Tagged t = new Tagged();
        t.counts = new Integer[] { 7, null };
        assertFalse(matches("7 in counts", t));
    }

    @Test
    public void refusesAnArrayItCannotRead() throws Exception {
        assertRefused("\"a\" in grades");
    }

    /**
     * The decoder and the type checker each list the arrays that can be searched.
     * An array the decoder reads but the checker cannot type, or the reverse,
     * admits filters that then match nothing.
     */
    @Test
    public void theDecoderAndTheTypeCheckerAgreeOnSearchableArrays() {
        for (String element : new String[] { "boolean", "byte", "char", "short", "int", "long",
                "float", "double", "java.lang.Boolean", "java.lang.Byte", "java.lang.Character",
                "java.lang.Short", "java.lang.Integer", "java.lang.Long", "java.lang.Float",
                "java.lang.Double", "java.lang.String", "java.lang.Class", "enum:a.B",
                "nullable:boolean", "nullable:byte", "nullable:char", "nullable:short",
                "nullable:int", "nullable:long", "nullable:float", "nullable:double",
                "@AtomicSerial:a.B" }) {
            String wireType = "array:" + element;
            assertEquals(wireType, DerFieldStore.isScalarArrayWireType(wireType),
                    DerSchemaChainView.arrayElementType(wireType).isPresent());
        }
    }

    /** Without this the filter is admitted and silently matches nothing. */
    @Test
    public void refusesSearchingForTheWrongType() throws Exception {
        assertRefused("1 in roles");
        assertRefused("\"x\" in ids");
        assertRefused("\"x\" in flags");
        assertRefused("\"x\" in scores");
    }

    private static void assertRefused(String rule) throws Exception {
        try {
            matches(rule, new Tagged());
            fail("admitted: " + rule);
        } catch (FilterRejectedException e) {
            assertEquals(rule, FilterRejectedException.Reason.FILTER_TYPE_MISMATCH, e.reason());
        }
    }

    @Test
    public void readsAnArrayAtTheElementLimitAndNoLonger() throws Exception {
        Tagged t = new Tagged();
        t.ids = new int[EntryProjection.MAX_PROJECTED_ARRAY_ELEMENTS];
        t.ids[t.ids.length - 1] = 7;
        assertTrue(matches("7 in ids", t));

        t.ids = new int[EntryProjection.MAX_PROJECTED_ARRAY_ELEMENTS + 1];
        t.ids[0] = 7;
        assertFalse(matches("7 in ids", t));
        assertFalse("any reference to it excludes the entry", matches("has(ids)", t));
    }

    @Test
    public void excludesAnArrayFollowedByExtraBytes() throws Exception {
        byte[] slice = EntryRepV2Codec.encodeFieldSlice(new int[] { 1 }).sliceBytes();
        DerReader value = new DerReader(slice);
        value.readTlvHeader();
        value.readOctetString(); // the empty schema digest
        byte[] payload = value.readOctetString();
        assertTrue(EntryRepV2Codec.decodeScalarArraySliceValueClassFree("array:int", payload, 1)
                instanceof int[]);
        assertSame(EntryRepV2Codec.NON_SCALAR_SLICE,
                EntryRepV2Codec.decodeScalarArraySliceValueClassFree(
                        "array:int", Arrays.copyOf(payload, payload.length + 1), 1));
    }

    @Test
    public void countsElements() throws Exception {
        assertTrue(matches("size(roles) == 2", roles("a", "b")));
        assertFalse(matches("size(roles) == 2", roles("a")));
    }

    @Test
    public void tellsAnUnsetArrayFromAnEmptyOne() throws Exception {
        assertTrue(matches("!has(roles)", new Tagged()));
        assertTrue(matches("has(roles)", roles()));
        assertFalse(matches("\"admin\" in roles", new Tagged()));
    }

    @Test
    public void excludesAnArrayHoldingNull() throws Exception {
        assertFalse(matches("\"admin\" in roles", roles("admin", null)));
    }

    @Test
    public void excludesAnArrayOverTheByteBudget() throws Exception {
        String large = "x".repeat(EntryProjection.MAX_PROJECTION_DECODE_BYTES);
        assertFalse(matches("\"admin\" in roles", roles("admin", large)));
    }

    /** An entry writer chooses the bytes independently of the declared type. */
    @Test
    public void excludesBytesThatAreNotTheDeclaredArrayType() throws Exception {
        for (Object wrong : new Object[] { new String[] { "x" }, new long[] { 1 }, "x", 1 }) {
            byte[] body = EntryRepV2Codec.encodeSerialEntry("Ghost", new String[] { "a" },
                    new Class<?>[] { int[].class }, new Object[] { wrong }).body();
            assertTrue("declared int[], holds " + wrong.getClass().getSimpleName(),
                    EntryProjection.projectFields(body, Set.of("a")).isUndecodable());
        }
    }
}
