/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package au.net.zeus.jgdms.der.object;

import au.net.zeus.jgdms.der.DerException;
import au.net.zeus.jgdms.der.DerReader;
import au.net.zeus.jgdms.der.DerWriter;
import au.net.zeus.jgdms.der.Tag;
import au.net.zeus.jgdms.der.object.fixtures.AnyFieldRecord;
import au.net.zeus.jgdms.der.object.fixtures.Foo;
import au.net.zeus.jgdms.der.object.fixtures.Status;
import au.net.zeus.jgdms.der.schema.AtomicSerialFieldDef;
import au.net.zeus.jgdms.der.schema.AtomicSerialSchemaRecord;
import au.net.zeus.jgdms.der.schema.SchemaGenerator;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.SequencedMap;
import java.util.SequencedSet;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Field-position conformance tests for the {@code Any} form (STD-006 memo §2.1/§3/§4),
 * complementing {@link AnyElementCodecTest} (element position) -- SOW
 * {@code docs/SOW-RemoteEvent-Source-DER-Encoding.md}, "Concrete change" item 4.
 *
 * <p>A serial field declared exactly {@code Object.class} (the same declared shape as
 * {@code net.jini.core.event.RemoteEvent.source}) now resolves to the {@code "any"} wire-type
 * (previously a hard {@link DerException} at schema-generation time). These tests confirm:
 * <ol>
 *   <li>{@link SchemaGenerator#generate(Class)} really does resolve the field to {@code "any"}
 *       (not a hand-built schema -- the field-level rule itself, item 1);</li>
 *   <li>every closed-subset category round-trips through a real field (not just as a collection
 *       element);</li>
 *   <li>the four AnyCodec fences (a)-(d) apply identically at field position.</li>
 * </ol>
 */
class AnyFieldPositionConformanceTest {

    // =========================================================================
    // Item 1: SchemaGenerator really resolves an Object.class FIELD to "any".
    // =========================================================================

    @Test
    void schemaGenerator_objectTypedField_resolvesToAny() throws Exception {
        AtomicSerialSchemaRecord schema = SchemaGenerator.generate(AnyFieldRecord.class);
        assertEquals(1, schema.fields().size());
        assertEquals("value", schema.fields().get(0).wireName());
        assertEquals("any", schema.fields().get(0).wireType(),
                "a field declared exactly Object.class must resolve to the Any wire-type token");
    }

    // =========================================================================
    // Real end-to-end round trip (real schema, real DerFieldStore/DerGetArg dispatch).
    // =========================================================================

    private static byte[] encodeReal(Object value) throws DerException {
        AtomicSerialSchemaRecord schema = SchemaGenerator.generate(AnyFieldRecord.class);
        return ObjectCodec.encode(new AnyFieldRecord(value), AnyFieldRecord.class, schema);
    }

    private static Object decodeReal(byte[] bytes) throws Exception {
        AtomicSerialSchemaRecord schema = SchemaGenerator.generate(AnyFieldRecord.class);
        return ObjectCodec.decode(AnyFieldRecord.class, schema, bytes).getValue();
    }

    private static Object roundTripReal(Object value) throws Exception {
        return decodeReal(encodeReal(value));
    }

    @Test
    void roundTrip_integerScalar_viaRealSchema() throws Exception {
        assertEquals(42, roundTripReal(42), "Integer must round-trip via the [3] scalar arm");
    }

    @Test
    void roundTrip_stringScalar_viaRealSchema() throws Exception {
        assertEquals("hello", roundTripReal("hello"), "String must round-trip via the [8] scalar arm");
    }

    @Test
    void roundTrip_booleanAndLongScalars_viaRealSchema() throws Exception {
        assertEquals(Boolean.TRUE, roundTripReal(Boolean.TRUE));
        assertEquals(9_000_000_000L, roundTripReal(9_000_000_000L));
    }

    @Test
    void roundTrip_byteArrayScalar_viaRealSchema() throws Exception {
        byte[] in = {1, 2, 3};
        Object out = roundTripReal(in);
        assertArrayEquals(in, (byte[]) out);
    }

    @Test
    void roundTrip_nullValue_viaRealSchema() throws Exception {
        assertNull(roundTripReal(null));
    }

    @Test
    void roundTrip_atomicSerialObject_viaRealSchema() throws Exception {
        Foo in = new Foo(7, "seven");
        Object out = roundTripReal(in);
        assertEquals(in, out, "an @AtomicSerial value must round-trip through the [20] arm");
    }

    @Test
    void roundTrip_dynamicProxy_viaRealSchema() throws Exception {
        au.net.zeus.jgdms.der.object.fixtures.Greeter proxy =
                (au.net.zeus.jgdms.der.object.fixtures.Greeter) java.lang.reflect.Proxy.newProxyInstance(
                        au.net.zeus.jgdms.der.object.fixtures.Greeter.class.getClassLoader(),
                        new Class<?>[]{au.net.zeus.jgdms.der.object.fixtures.Greeter.class},
                        new au.net.zeus.jgdms.der.object.fixtures.GreeterHandler("hi"));
        Object out = roundTripReal(proxy);
        assertTrue(java.lang.reflect.Proxy.isProxyClass(out.getClass()),
                "a dynamic Proxy source must reconstruct as a Proxy (Any [20] wrapping a [8] record)");
        assertEquals("hi: world",
                ((au.net.zeus.jgdms.der.object.fixtures.Greeter) out).greet("world"),
                "the reconstructed proxy must actually dispatch through its decoded handler");
    }

    @Test
    void determinism_twoIndependentEncodes_byteIdentical() throws Exception {
        byte[] a = encodeReal(42);
        byte[] b = encodeReal(Integer.valueOf(42));
        assertArrayEquals(a, b, "two independent encodes of an equal Integer must be byte-identical");

        byte[] sa = encodeReal("same");
        byte[] sb = encodeReal(new String("same"));
        assertArrayEquals(sa, sb, "two independent encodes of an equal String must be byte-identical");
    }


    // =========================================================================
    // Fixed bytes: the field form written out by hand from X.690 and the Any tag registry, so that an
    // encoder and decoder that agree with each other but not with the wire form cannot pass.
    // =========================================================================

    private static byte[] hex(String octets) {
        return java.util.HexFormat.ofDelimiter(" ").parseHex(octets);
    }

    private static void assertFieldForm(String octets, Object value) throws Exception {
        assertArrayEquals(hex(octets), encodeReal(value));
        assertEquals(value, decodeReal(hex(octets)));
    }

    @Test
    void theFieldFormIsTheseBytes() throws Exception {
        // class SEQUENCE { [3] IMPLICIT INTEGER 42 }
        assertFieldForm("30 03 83 01 2A", 42);
        // class SEQUENCE { [8] IMPLICIT UTF8String "hi" }
        assertFieldForm("30 04 88 02 68 69", "hi");
        // class SEQUENCE { NULL }
        assertFieldForm("30 02 05 00", null);
        // class SEQUENCE { [31] EXPLICIT SEQUENCE OF { [3] 1 } }; tag 31 takes the high-tag-number form
        assertFieldForm("30 08 BF 1F 05 30 03 83 01 01", List.of(1));
    }

    // =========================================================================
    // What an Object field returns for a collection. Only the discipline and the map shape travel, and
    // no declared collection type puts the rest back. See the table in AnyCodec's javadoc and in
    // docs/der-type-model-and-element-rule.md section 8.4.
    // =========================================================================

    /** The narrowest interface a decoded container offers. */
    private static Class<?> shapeOf(Object decoded) {
        for (Class<?> shape : new Class<?>[] { SortedMap.class, SequencedMap.class, Map.class,
                SortedSet.class, SequencedSet.class, Set.class, List.class }) {
            if (shape.isInstance(decoded)) {
                return shape;
            }
        }
        return decoded.getClass();
    }

    private static void assertReadBack(Object written, Class<?> shape, boolean equal) throws Exception {
        String what = new StringBuilder(written.getClass().getSimpleName()).append(' ').append(written).toString();
        Object read = roundTripReal(written);
        assertEquals(shape, shapeOf(read), what);
        assertEquals(equal, written.equals(read), what);
    }

    @Test
    void collectionsReadBackFromAnObjectField() throws Exception {
        List<String> ab = List.of("a", "b");
        assertReadBack(new ArrayList<>(ab), List.class, true);
        assertReadBack(new LinkedList<>(ab), List.class, true);
        assertReadBack(new ArrayDeque<>(ab), List.class, false); // ArrayDeque has identity equality

        assertReadBack(new HashSet<>(ab), Set.class, true);
        Set<String> concurrentKeys = ConcurrentHashMap.newKeySet();
        concurrentKeys.addAll(ab);
        assertReadBack(concurrentKeys, Set.class, true);
        assertReadBack(new LinkedHashSet<>(ab), List.class, false);
        assertReadBack(new TreeSet<>(ab), List.class, false);
        assertReadBack(EnumSet.of(Status.ACTIVE, Status.CLOSED), List.class, false);

        assertReadBack(new HashMap<>(Map.of("k", 1)), Map.class, true);
        assertReadBack(new ConcurrentHashMap<>(Map.of("k", 1)), Map.class, true);
        assertReadBack(new LinkedHashMap<>(Map.of("k", 1)), SequencedMap.class, true);
        assertReadBack(new TreeMap<>(Map.of("k", 1)), SequencedMap.class, true); // not a SortedMap

        assertReadBack(new ArrayList<>(), List.class, true);
        assertReadBack(new HashSet<>(), Set.class, true);
        assertReadBack(new LinkedHashSet<>(), List.class, false);
        assertReadBack(new HashMap<>(), Set.class, false);
        assertReadBack(new LinkedHashMap<>(), List.class, false);
        assertReadBack(new TreeMap<>(), List.class, false);

        assertReadBack(new PriorityQueue<>(ab), Set.class, false);
        assertReadBack(new ConcurrentLinkedQueue<>(ab), Set.class, false);
        assertReadBack(new LinkedBlockingQueue<>(ab), Set.class, false);

        Map<String, String> distinct = Map.of("k", "a", "l", "b");
        assertReadBack(new HashMap<>(distinct).values(), Set.class, false);
        assertReadBack(new TreeMap<>(distinct).values(), Set.class, false);
        assertReadBack(Collections.unmodifiableCollection(ab), Set.class, false);
        assertReadBack(Collections.synchronizedCollection(new ArrayList<>(ab)), Set.class, false);
    }

    /**
     * A multiset (any {@code Collection} that is not a {@code List}, a {@code Set} or an
     * {@code ArrayDeque}) holding the same element twice is written and then refused: it travels under
     * the tag a set does, and is read with the set's strictly ascending rule. So is a list that holds
     * one. A known defect, pinned so that a change to it is seen.
     */
    @Test
    void aMultisetWithADuplicateIsWrittenButRefusedOnDecode() throws Exception {
        List<String> twice = List.of("a", "a");
        Map<String, String> same = Map.of("k", "a", "l", "a");
        for (Object multiset : new Object[] { new PriorityQueue<>(twice), new ConcurrentLinkedQueue<>(twice),
                new LinkedBlockingQueue<>(twice), new HashMap<>(same).values(), new TreeMap<>(same).values(),
                Collections.unmodifiableCollection(twice),
                Collections.synchronizedCollection(new ArrayList<>(twice)),
                List.of(new HashMap<>(same).values()) }) {
            byte[] written = encodeReal(multiset);
            IOException e = assertThrows(IOException.class, () -> decodeReal(written),
                    multiset.getClass().getSimpleName());
            assertTrue(messageChainContains(e, "strictly ascending"), e::toString);
        }
    }
    // =========================================================================
    // Hand-built-schema helpers for the adversarial fence tests (direct TLV control),
    // mirroring AnyElementCodecTest's pattern at field (not element) position.
    // =========================================================================

    private static AtomicSerialSchemaRecord fieldSchema() {
        return new AtomicSerialSchemaRecord(
                AnyFieldRecord.class.getName(), (byte[]) null,
                List.of(new AtomicSerialFieldDef("value", "any")));
    }

    /** Wraps a raw AnyElement TLV as the single field of an AnyFieldRecord private SEQUENCE. */
    private static byte[] wrapFieldRecordSequence(byte[] anyElementTlv) {
        return DerWriter.writeSequence(List.of(anyElementTlv));
    }

    private static Object decodeCrafted(byte[] anyElementTlv) throws Exception {
        byte[] payload = wrapFieldRecordSequence(anyElementTlv);
        return ObjectCodec.decode(AnyFieldRecord.class, fieldSchema(), payload).getValue();
    }

    private static void assertRejected(byte[] anyElementTlv, String what) {
        assertThrows(IOException.class, () -> decodeCrafted(anyElementTlv),
                new StringBuilder("field-position fence: ").append(what).append(" must be hard-rejected").toString());
    }

    // =========================================================================
    // FENCE (c) at field position: reserved / unregistered / mismatched-form tag -> reject.
    // =========================================================================

    @Test
    void fenceC_reservedGapTag_rejectedAtFieldPosition() {
        byte[] elem = DerWriter.writeTlv(new Tag(Tag.CLASS_CONTEXT, false, 15),
                DerWriter.writeInteger(BigInteger.valueOf(1)));
        assertRejected(elem, "reserved-gap tag [15]");
    }

    @Test
    void fenceC_tagAbove31_rejectedAtFieldPosition() {
        byte[] elem = DerWriter.writeTlv(new Tag(Tag.CLASS_CONTEXT, false, 40),
                DerWriter.writeInteger(BigInteger.valueOf(1)));
        assertRejected(elem, "tag [40] > [31]");
    }

    // =========================================================================
    // FENCE (c) at field position: constructed/primitive form mismatch -> reject.
    // =========================================================================

    @Test
    void fenceC_scalarTagWithConstructedForm_rejectedAtFieldPosition() {
        // A scalar arm ([3] int) MUST be primitive; a CONSTRUCTED [3] is a form mismatch.
        byte[] elem = DerWriter.writeTlv(new Tag(Tag.CLASS_CONTEXT, true, AnyCodec.TAG_INT),
                DerWriter.writeInteger(BigInteger.valueOf(1)));
        assertRejected(elem, "constructed scalar tag [3]");
    }

    @Test
    void fenceC_atomicObjectTagPrimitiveForm_rejectedAtFieldPosition() {
        // [20] atomicSerialObject MUST be EXPLICIT/constructed; a primitive [20] is a mismatch.
        byte[] elem = DerWriter.writeTlv(new Tag(Tag.CLASS_CONTEXT, false, AnyCodec.TAG_ATOMIC),
                new byte[]{0x01});
        assertRejected(elem, "primitive form of [20] atomicSerialObject");
    }

    // =========================================================================
    // FENCE (d) at field position: non-canonical (non-minimal) tag encoding -> reject.
    // =========================================================================

    @Test
    void fenceD_nonMinimalTagEncoding_rejectedAtFieldPosition() throws Exception {
        // Encode [3] int in the high-tag-number (long) form even though 3 fits the short form.
        byte[] intContent = contentOf(DerWriter.writeInteger(BigInteger.valueOf(1)));
        byte[] lengthAndValue = new byte[1 + intContent.length];
        lengthAndValue[0] = (byte) intContent.length;
        System.arraycopy(intContent, 0, lengthAndValue, 1, intContent.length);
        byte[] elem = new byte[2 + lengthAndValue.length];
        elem[0] = (byte) 0x9F; // context, primitive, high-tag-number flag
        elem[1] = (byte) 0x03; // tag number 3 in long form (non-minimal for < 31)
        System.arraycopy(lengthAndValue, 0, elem, 2, lengthAndValue.length);
        assertRejected(elem, "non-minimal high-tag-number encoding of [3]");
    }

    @Test
    void fenceC_canonicalCollectionTagOverWrongInnerDiscipline_rejectedAtFieldPosition() {
        // [30] canonicalCollection MUST wrap a SET OF (0x31); wrapping a SEQUENCE OF (0x30) is a
        // mismatched/lying encoding.
        byte[] innerSeqOf = DerWriter.writeSequence(List.of());
        byte[] elem = DerWriter.writeTlv(new Tag(Tag.CLASS_CONTEXT, true, AnyCodec.TAG_CANONICAL_COLL),
                innerSeqOf);
        assertRejected(elem, "[30] over a SEQUENCE OF");
    }

    // =========================================================================
    // FENCE (a) at field position: MAX_NESTING bound on a deeply-nested Any chain.
    // =========================================================================

    @Test
    void fenceA_deeplyNestedAnyField_rejectedBeforeStackOverflow() throws Exception {
        int depthLevels = ObjectCodec.MAX_NESTING + 40;
        byte[] node = wrapCanonicalCollection(DerWriter.writeSet(List.of()));
        for (int i = 0; i < depthLevels; i++) {
            byte[] setOfOne = DerWriter.writeSet(List.of(node));
            node = wrapCanonicalCollection(setOfOne);
        }
        // node IS the field's own AnyElement TLV (field position, not wrapped as a collection
        // element this time -- the field itself carries the deeply nested Any chain).
        byte[] deepNode = node;
        IOException ex = assertThrows(IOException.class, () -> decodeCrafted(deepNode),
                "a deeply-nested Any FIELD must be rejected by the MAX_NESTING guard, not by StackOverflow");
        assertTrue(messageChainContains(ex, "nesting"),
                new StringBuilder("rejection must be the depth-bound guard, got: ").append(ex).toString());
    }

    // =========================================================================
    // FENCE (b) at field position: malformed [20] atomicSerialObject body -> reject, never silent.
    // =========================================================================

    @Test
    void fenceB_malformedAtomicObjectBody_rejectedAtFieldPosition() {
        byte[] bogus = DerWriter.writeOctetString(new byte[]{0x01, 0x02});
        byte[] anyObj = DerWriter.writeTlv(new Tag(Tag.CLASS_CONTEXT, true, AnyCodec.TAG_ATOMIC), bogus);
        assertRejected(anyObj, "malformed [20] atomicSerialObject body");
    }

    // -------------------------------------------------------------------------
    // Helpers.
    // -------------------------------------------------------------------------

    private static byte[] wrapCanonicalCollection(byte[] setOfTlv) {
        return DerWriter.writeTlv(new Tag(Tag.CLASS_CONTEXT, true, AnyCodec.TAG_CANONICAL_COLL), setOfTlv);
    }

    private static byte[] contentOf(byte[] tlv) throws DerException {
        DerReader r = new DerReader(tlv);
        DerReader.TlvHeader hdr = r.readTlvHeader();
        return r.readRawContent(hdr.contentLength());
    }

    private static boolean messageChainContains(Throwable t, String needle) {
        String lc = needle.toLowerCase();
        for (Throwable c = t; c != null; c = c.getCause()) {
            String m = c.getMessage();
            if (m != null && m.toLowerCase().contains(lc)) {
                return true;
            }
            if (c.getCause() == c) break;
        }
        return false;
    }
}
