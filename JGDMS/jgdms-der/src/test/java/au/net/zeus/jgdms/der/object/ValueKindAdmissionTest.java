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

import au.net.zeus.jgdms.der.DerWriter;
import au.net.zeus.jgdms.der.Tag;
import au.net.zeus.jgdms.der.object.fixtures.EnumCollectionsHolder;
import au.net.zeus.jgdms.der.object.fixtures.EnumRecord;
import au.net.zeus.jgdms.der.object.fixtures.ForeignSerializer;
import au.net.zeus.jgdms.der.object.fixtures.InitEnum;
import au.net.zeus.jgdms.der.object.fixtures.InitProbe;
import au.net.zeus.jgdms.der.object.fixtures.IntBox;
import au.net.zeus.jgdms.der.object.fixtures.NestedSetHolder;
import au.net.zeus.jgdms.der.object.fixtures.NumberHolder;
import au.net.zeus.jgdms.der.object.fixtures.ProbeValue;
import au.net.zeus.jgdms.der.object.fixtures.RawSetRecord;
import au.net.zeus.jgdms.der.object.fixtures.Status;
import au.net.zeus.jgdms.der.object.fixtures.X500MapHolder;
import au.net.zeus.jgdms.der.object.fixtures.X500SetHolder;
import au.net.zeus.jgdms.der.schema.AtomicSerialFieldDef;
import au.net.zeus.jgdms.der.schema.AtomicSerialSchemaRecord;
import au.net.zeus.jgdms.der.schema.SchemaChain;
import au.net.zeus.jgdms.der.schema.SchemaGenerator;
import au.net.zeus.jgdms.der.serial.fixtures.X500Holder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import javax.security.auth.x500.X500Principal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The kind of value a peer transmits for a parameter is compared with the kind the receiver
 * declares, before anything is decoded ({@link ParameterAdmission}).
 *
 * <p>Each hostile test keeps the receiver's honest schema and changes the wire type of one
 * parameter. The decode must fail with the admission refusal, which names both wire types;
 * a failure anywhere later (a cast in the constructor, a typed read) is not a pass, because
 * by then the value has been decoded and any class it names has been loaded.
 */
class ValueKindAdmissionTest {

    /** Text that only {@link ParameterAdmission}'s refusal carries. */
    private static final String REFUSAL = "the receiver declares it as '";

    @BeforeEach
    void resetProbe() {
        ForeignSerializer.DECODE_CONSTRUCTED.set(false);
    }

    private static byte[] seq(byte[]... tlvs) {
        return DerWriter.writeSequence(List.of(tlvs));
    }

    private static byte[] foreignTlv() throws Exception {
        byte[] tlv = ObjectCodec.encodeNested(new ForeignSerializer(new ProbeValue()), "e", 0);
        assertFalse(ForeignSerializer.DECODE_CONSTRUCTED.get());
        return tlv;
    }

    /** The honest schema of {@code holder} with one parameter's wire type replaced. */
    private static SchemaChain.Result retyped(Class<?> holder, String field, String wireType)
            throws Exception {
        AtomicSerialSchemaRecord leaf = SchemaGenerator.generateChain(holder).chain().get(0);
        List<AtomicSerialFieldDef> fields = new ArrayList<>();
        boolean found = false;
        for (AtomicSerialFieldDef def : leaf.fields()) {
            if (def.wireName().equals(field)) {
                found = true;
                assertFalse(def.wireType().equals(wireType), "the test must change the wire type");
                fields.add(new AtomicSerialFieldDef(field, wireType));
            } else {
                fields.add(def);
            }
        }
        assertTrue(found, field);
        return SchemaChain.linkAndGetLeafDigest(
                List.of(new AtomicSerialSchemaRecord(leaf.className(), fields)));
    }

    private static String describe(Throwable t) {
        StringBuilder sb = new StringBuilder();
        for (Throwable c = t; c != null; c = c.getCause()) {
            sb.append(c.getClass().getName()).append(": ").append(c.getMessage()).append(" | ");
        }
        return sb.toString();
    }

    private static void assertRefused(Class<?> holder, SchemaChain.Result chain, byte[] wire) {
        Throwable t = assertThrows(Throwable.class,
                () -> ObjectCodec.decodeHierarchy(holder, chain, wire));
        assertTrue(describe(t).contains(REFUSAL),
                "the failure must be the admission refusal; threw " + describe(t));
        assertFalse(ForeignSerializer.DECODE_CONSTRUCTED.get(),
                "a foreign constructor ran; threw " + describe(t));
    }

    // ---- a scalar parameter ----------------------------------------------------------------

    /** The receiver declares an {@code int}; the peer sends an enum constant's name. */
    @Test
    void intSentAsAnEnumIsRefused() throws Exception {
        assertRefused(IntBox.class, retyped(IntBox.class, "v", "enum"),
                seq(seq(DerWriter.writeUtf8String("A"))));
    }

    /** An array of {@code int}... sent as an array of enum names, and the reverse kind change. */
    @Test
    void intSentAsAnEnumArrayIsRefused() throws Exception {
        assertRefused(IntBox.class, retyped(IntBox.class, "v", "array:enum"),
                seq(seq(seq(DerWriter.writeUtf8String("A")))));
    }

    /**
     * A wire type that names an enum class ({@code enum:<class>}, the form before the class
     * name was dropped) is refused, and the class it names is not initialised.
     */
    @Test
    void wireTypeNamingAnEnumClassIsRefusedAndTheClassIsNotInitialised() throws Exception {
        assertFalse(InitProbe.initEnumInitialised, "precondition: InitEnum not initialised");
        assertRefused(IntBox.class,
                retyped(IntBox.class, "v", "enum:" + InitEnum.class.getName()),
                seq(seq(DerWriter.writeUtf8String("A"))));
        assertFalse(InitProbe.initEnumInitialised,
                "an enum class named only by the peer must not be initialised");
    }

    @Test
    void intSentAsAClassNameIsRefused() throws Exception {
        assertRefused(IntBox.class, retyped(IntBox.class, "v", "java.lang.Class"),
                seq(seq(DerWriter.writeUtf8String(InitEnum.class.getName()))));
    }

    @Test
    void intSentAsARecordIsRefusedBeforeConstruction() throws Exception {
        assertRefused(IntBox.class, retyped(IntBox.class, "v", "@AtomicSerial"),
                seq(seq(foreignTlv())));
    }

    @Test
    void intSentAsALongIsRefused() throws Exception {
        assertRefused(IntBox.class, retyped(IntBox.class, "v", "long"),
                seq(seq(DerWriter.writeInteger(7))));
    }

    @Test
    void intSentAsAnyIsRefusedBeforeConstruction() throws Exception {
        byte[] any = DerWriter.writeTlv(
                new Tag(Tag.CLASS_CONTEXT, true, AnyCodec.TAG_ATOMIC), foreignTlv());
        assertRefused(IntBox.class, retyped(IntBox.class, "v", "any"), seq(seq(any)));
    }

    /** The spelling {@code java.lang.Integer} is the same wire type as {@code int}. */
    @Test
    void controlTheBoxedSpellingOfTheSameTypeDecodes() throws Exception {
        IntBox back = ObjectCodec.decodeHierarchy(IntBox.class,
                retyped(IntBox.class, "v", "java.lang.Integer"),
                seq(seq(DerWriter.writeInteger(7))));
        assertEquals(7, back.getV());
    }

    // ---- a parameter widened to a supertype ------------------------------------------------

    /** A receiver that declares {@code Number} still accepts the {@code int} an older peer sends. */
    @Test
    void controlAnIntDecodesIntoAParameterDeclaredAsNumber() throws Exception {
        NumberHolder back = ObjectCodec.decodeHierarchy(NumberHolder.class,
                retyped(NumberHolder.class, "n", "int"), seq(seq(DerWriter.writeInteger(7))));
        assertEquals(Integer.valueOf(7), back.n());
    }

    @Test
    void stringSentForAParameterDeclaredAsNumberIsRefused() throws Exception {
        assertRefused(NumberHolder.class, retyped(NumberHolder.class, "n", "java.lang.String"),
                seq(seq(DerWriter.writeUtf8String("7"))));
    }

    // ---- a record parameter ----------------------------------------------------------------

    @Test
    void principalSentAsAStringIsRefused() throws Exception {
        assertRefused(X500Holder.class, retyped(X500Holder.class, "name", "java.lang.String"),
                seq(seq(DerWriter.writeUtf8String("CN=Mallory"))));
    }

    // ---- an enum parameter -----------------------------------------------------------------

    /**
     * The receiver declares an open element ({@code Set<Object>}). It declares no enum class,
     * so an enum element has no class to come from: refused, here, before decoding.
     */
    @Test
    void enumSentIntoAnOpenElementSlotIsRefused() throws Exception {
        String honest = SchemaGenerator.generateChain(RawSetRecord.class)
                .chain().get(0).fields().get(0).wireType();
        assertTrue(honest.endsWith("any"), honest);
        String hostile = honest.substring(0, honest.length() - "any".length()) + "enum";
        assertRefused(RawSetRecord.class, retyped(RawSetRecord.class, "items", hostile),
                seq(seq(DerWriter.writeSet(List.of(DerWriter.writeUtf8String("A"))))));
    }

    /** Control: an enum parameter round-trips, and the constant is the receiver's own class's. */
    @Test
    void controlAnEnumParameterDecodesToTheReceiversOwnEnum() throws Exception {
        SchemaChain.Result chain = SchemaGenerator.generateChain(EnumRecord.class);
        assertEquals("enum", chain.chain().get(0).fields().stream()
                .filter(d -> d.wireName().equals("status")).findFirst().orElseThrow().wireType());
        EnumRecord back = ObjectCodec.decodeHierarchy(EnumRecord.class, chain,
                ObjectCodec.encodeHierarchy(new EnumRecord("x", Status.ACTIVE), chain));
        assertEquals(new EnumRecord("x", Status.ACTIVE), back);
    }

    /**
     * Control: enum elements and enum map values decode to constants of the declared type
     * argument, and each element really is one (not a name left unresolved).
     */
    @Test
    void controlEnumElementsAndMapValuesDecodeToTheDeclaredEnum() throws Exception {
        SchemaChain.Result chain = SchemaGenerator.generateChain(EnumCollectionsHolder.class);
        Status a = Status.values()[0];
        Status b = Status.values()[1];
        EnumCollectionsHolder back = ObjectCodec.decodeHierarchy(EnumCollectionsHolder.class, chain,
                ObjectCodec.encodeHierarchy(
                        new EnumCollectionsHolder(Set.of(a, b), java.util.Map.of("k", b)), chain));
        assertEquals(Set.of(a, b), back.states());
        assertEquals(java.util.Map.of("k", b), back.byName());
        for (Object element : back.states()) {
            assertTrue(element instanceof Status, String.valueOf(element.getClass()));
        }
    }

    /**
     * The class-free validation that whole-stream admission runs accepts {@code enum} and
     * refuses a wire type that names an enum class: it is not a wire type.
     */
    @Test
    void classFreeValidationRefusesAWireTypeNamingAnEnumClass() throws Exception {
        byte[] name = DerWriter.writeUtf8String("A");
        au.net.zeus.jgdms.der.getarg.DerFieldStore.validateValueClassFree(
                new au.net.zeus.jgdms.der.DerReader(name), "enum");
        assertThrows(au.net.zeus.jgdms.der.DerException.class,
                () -> au.net.zeus.jgdms.der.getarg.DerFieldStore.validateValueClassFree(
                        new au.net.zeus.jgdms.der.DerReader(name),
                        "enum:" + InitEnum.class.getName()));
    }

    @Test
    void enumParameterSentWithAWireTypeNamingAClassIsRefused() throws Exception {
        assertRefused(EnumRecord.class,
                retyped(EnumRecord.class, "status", "enum:" + InitEnum.class.getName()),
                seq(seq(DerWriter.writeUtf8String("x"), DerWriter.writeUtf8String("A"))));
    }

    // ---- elements, keys and values ---------------------------------------------------------

    @Test
    void setOfPrincipalsSentAsASetOfStringsIsRefused() throws Exception {
        assertRefused(X500SetHolder.class,
                retyped(X500SetHolder.class, "principals", "set:java.lang.String"),
                seq(seq(DerWriter.writeSet(List.of(DerWriter.writeUtf8String("CN=Mallory"))))));
    }

    @Test
    void mapWithStringKeysSentWithIntKeysIsRefused() throws Exception {
        String honest = SchemaGenerator.generateChain(X500MapHolder.class)
                .chain().get(0).fields().get(0).wireType();
        assertTrue(honest.contains("{java.lang.String}"), honest);
        assertRefused(X500MapHolder.class,
                retyped(X500MapHolder.class, "byName",
                        honest.replace("{java.lang.String}", "{int}")),
                seq(seq(seq())));
    }

    @Test
    void mapValuesSentAsStringsAreRefused() throws Exception {
        String honest = SchemaGenerator.generateChain(X500MapHolder.class)
                .chain().get(0).fields().get(0).wireType();
        assertTrue(honest.endsWith("{@AtomicSerial}"), honest);
        assertRefused(X500MapHolder.class,
                retyped(X500MapHolder.class, "byName",
                        honest.replace("{@AtomicSerial}", "{java.lang.String}")),
                seq(seq(seq())));
    }

    /** The element type two levels down: a list of sets of principals sent as sets of strings. */
    @Test
    void elementTypeTwoLevelsDownIsCompared() throws Exception {
        String honest = SchemaGenerator.generateChain(NestedSetHolder.class)
                .chain().get(0).fields().get(0).wireType();
        assertTrue(honest.endsWith("@AtomicSerial"), honest);
        String hostile = honest.substring(0, honest.length() - "@AtomicSerial".length())
                + "java.lang.String";
        assertRefused(NestedSetHolder.class, retyped(NestedSetHolder.class, "groups", hostile),
                seq(seq(seq(DerWriter.writeSet(List.of(DerWriter.writeUtf8String("CN=Mallory")))))));
    }

    /** Control: the honest two-level schema decodes. */
    @Test
    void controlNestedSetsOfPrincipalsRoundTrip() throws Exception {
        SchemaChain.Result chain = SchemaGenerator.generateChain(NestedSetHolder.class);
        X500Principal p = new X500Principal("CN=Alice,O=Acme,C=AU");
        NestedSetHolder back = ObjectCodec.decodeHierarchy(NestedSetHolder.class, chain,
                ObjectCodec.encodeHierarchy(new NestedSetHolder(List.of(Set.of(p))), chain));
        assertEquals(List.of(Set.of(p)), back.groups());
    }
}
