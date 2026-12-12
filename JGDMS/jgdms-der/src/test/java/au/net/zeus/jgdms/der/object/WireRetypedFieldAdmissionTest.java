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

import java.util.List;
import java.util.Set;
import javax.security.auth.x500.X500Principal;

import au.net.zeus.jgdms.der.DerWriter;
import au.net.zeus.jgdms.der.Tag;
import au.net.zeus.jgdms.der.getarg.CollectionWireTypes;
import au.net.zeus.jgdms.der.object.fixtures.ForeignSerializer;
import au.net.zeus.jgdms.der.object.fixtures.NoTypeArguments;
import au.net.zeus.jgdms.der.object.fixtures.ParameterContractHolder;
import au.net.zeus.jgdms.der.object.fixtures.ProbeValue;
import au.net.zeus.jgdms.der.object.fixtures.UndeclaredReader;
import au.net.zeus.jgdms.der.object.fixtures.X500SetHolder;
import au.net.zeus.jgdms.der.schema.AtomicSerialFieldDef;
import au.net.zeus.jgdms.der.schema.AtomicSerialSchemaRecord;
import au.net.zeus.jgdms.der.schema.SchemaChain;
import au.net.zeus.jgdms.der.schema.SchemaGenerator;
import au.net.zeus.jgdms.der.serial.fixtures.X500Holder;
import org.apache.river.api.io.AtomicSerial;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The decode-admission gate when the TRANSMITTED schema gives a field a different container
 * shape from the one the receiver declares.
 *
 * <p>Decode always uses the schema that travelled with the data, so a peer chooses the wire
 * type of every field. The per-element admission bound comes from the receiver's declared
 * container type, so a re-declared shape used to leave the elements bounded only by
 * {@code Object}: their constructors ran before the caller's typed read refused the container.
 * Each hostile test sends such a schema with a {@link ForeignSerializer} record inside it,
 * decodes through the full {@code decodeHierarchy -> DerFieldStore -> DerGetArg.lookup} path,
 * and requires that {@link ForeignSerializer#DECODE_CONSTRUCTED} is still {@code false} and
 * that the failure is the admission refusal.
 *
 * <p>The control tests use the honest schemas and the same hand-built layouts. They show that
 * the layouts are right and that the probe flag separates the two outcomes on this path.
 */
class WireRetypedFieldAdmissionTest {

    private static final String DN = "CN=Alice,O=Acme,C=AU";
    private static final String NESTED = "@AtomicSerial";

    @BeforeEach
    void resetProbe() {
        ForeignSerializer.DECODE_CONSTRUCTED.set(false);
    }

    // ---- wire builders ---------------------------------------------------------------------

    private static byte[] foreignTlv() throws Exception {
        byte[] tlv = ObjectCodec.encodeNested(new ForeignSerializer(new ProbeValue()), "e", 0);
        assertFalse(ForeignSerializer.DECODE_CONSTRUCTED.get(),
                "encode-side ctor must not trip the decode probe");
        return tlv;
    }

    private static byte[] legitTlv() throws Exception {
        return ObjectCodec.encodeNested(new X500Principal(DN), "e", 0);
    }

    private static byte[] seq(byte[]... tlvs) {
        return DerWriter.writeSequence(List.of(tlvs));
    }

    /** An Any {@code atomicSerialObject}: [20] EXPLICIT over a nested record. */
    private static byte[] anyObject(byte[] nestedTlv) {
        return DerWriter.writeTlv(new Tag(Tag.CLASS_CONTEXT, true, AnyCodec.TAG_ATOMIC), nestedTlv);
    }

    /** An Any ordered collection: [31] EXPLICIT over a SEQUENCE OF Any elements. */
    private static byte[] anyOrderedCollection(byte[]... anyElements) {
        return DerWriter.writeTlv(new Tag(Tag.CLASS_CONTEXT, true, AnyCodec.TAG_ORDERED_COLL),
                seq(anyElements));
    }

    /** outer SEQUENCE { per-class SEQUENCE { the one field TLV } }. */
    private static byte[] holderWire(byte[] fieldTlv) {
        return seq(seq(fieldTlv));
    }

    /** The honest one-field schema of {@code holder} with only the field's wire type replaced. */
    private static SchemaChain.Result retypedChain(Class<?> holder, String field, String wireType)
            throws Exception {
        SchemaChain.Result honest = SchemaGenerator.generateChain(holder);
        assertEquals(1, honest.chain().size(), "one-record chain");
        AtomicSerialSchemaRecord leaf = honest.chain().get(0);
        assertEquals(1, leaf.fields().size());
        assertEquals(field, leaf.fields().get(0).wireName());
        AtomicSerialSchemaRecord hostile = new AtomicSerialSchemaRecord(
                leaf.className(), List.of(new AtomicSerialFieldDef(field, wireType)));
        return SchemaChain.linkAndGetLeafDigest(List.of(hostile));
    }

    private static String describe(Throwable t) {
        StringBuilder sb = new StringBuilder();
        for (Throwable c = t; c != null; c = c.getCause()) {
            sb.append(c.getClass().getName()).append(": ").append(c.getMessage()).append(" | ");
        }
        return sb.toString();
    }

    /** Decodes and requires an admission refusal with the foreign constructor not run. */
    private static void assertRefusedBeforeConstruction(Class<?> holder, SchemaChain.Result chain,
                                                        byte[] wire, String what) {
        Throwable t = assertThrows(Throwable.class,
                () -> ObjectCodec.decodeHierarchy(holder, chain, wire));
        assertFalse(ForeignSerializer.DECODE_CONSTRUCTED.get(),
                what + ": the foreign serializer's ctor RAN before the decode failed; threw "
                + describe(t));
        assertTrue(describe(t).contains("admissible"),
                what + ": the failure must be the admission refusal, not a structural parse "
                + "error; threw " + describe(t));
    }

    // ---- controls: honest schemas, same layouts --------------------------------------------

    @Test
    void controlHonestSchemaLegitPrincipalDecodes() throws Exception {
        SchemaChain.Result chain = SchemaGenerator.generateChain(X500Holder.class);
        X500Principal p = new X500Principal(DN);
        X500Holder back = ObjectCodec.decodeHierarchy(X500Holder.class, chain,
                holderWire(ObjectCodec.encodeNested(p, "name", 0)));
        assertEquals(p, back.name(), "hand-built layout must decode with the honest schema");
    }

    @Test
    void controlHonestSchemaForeignSerializerRefusedBeforeConstruction() throws Exception {
        assertRefusedBeforeConstruction(X500Holder.class,
                SchemaGenerator.generateChain(X500Holder.class),
                holderWire(foreignTlv()), "honest schema");
    }

    @Test
    void controlHonestSetSchemaLegitPrincipalDecodes() throws Exception {
        SchemaChain.Result chain = SchemaGenerator.generateChain(X500SetHolder.class);
        X500SetHolder back = ObjectCodec.decodeHierarchy(X500SetHolder.class, chain,
                holderWire(DerWriter.writeSet(List.of(legitTlv()))));
        assertEquals(Set.of(new X500Principal(DN)), back.principals());
    }

    /**
     * A list is a shape a {@code Set<X500Principal>} field admits, so this re-typed schema gets
     * past the container check and is refused by the per-element gate instead. It shows that
     * the container check does not refuse every re-typed schema.
     */
    @Test
    void controlSetSentAsListIsRefusedByTheElementGate() throws Exception {
        SchemaChain.Result chain = retypedChain(X500SetHolder.class, "principals",
                CollectionWireTypes.listToken(NESTED));
        Throwable t = assertThrows(Throwable.class,
                () -> ObjectCodec.decodeHierarchy(X500SetHolder.class, chain,
                        holderWire(seq(foreignTlv()))));
        assertFalse(ForeignSerializer.DECODE_CONSTRUCTED.get(),
                "Set<X500Principal> sent as a list: the element gate refuses the foreign element");
        assertTrue(describe(t).contains("admissible"), describe(t));
    }

    // ---- hostile: a concretely-typed field re-declared as a container ----------------------

    @Test
    void principalFieldSentAsListMustNotConstructElements() throws Exception {
        assertRefusedBeforeConstruction(X500Holder.class,
                retypedChain(X500Holder.class, "name", CollectionWireTypes.listToken(NESTED)),
                holderWire(seq(foreignTlv())),
                "X500Principal field sent as list:@AtomicSerial");
    }

    @Test
    void principalFieldSentAsObjectArrayMustNotConstructElements() throws Exception {
        assertRefusedBeforeConstruction(X500Holder.class,
                retypedChain(X500Holder.class, "name", "array:@AtomicSerial:java.lang.Object"),
                holderWire(seq(foreignTlv())),
                "X500Principal field sent as array:@AtomicSerial:java.lang.Object");
    }

    @Test
    void principalFieldSentAsMapMustNotConstructKeys() throws Exception {
        assertRefusedBeforeConstruction(X500Holder.class,
                retypedChain(X500Holder.class, "name",
                        CollectionWireTypes.orderedMapToken(NESTED, NESTED)),
                holderWire(seq(seq(foreignTlv(), legitTlv()))),
                "X500Principal field sent as orderedmap:");
    }

    @Test
    void principalFieldSentAsListOfAnyMustNotConstructElements() throws Exception {
        assertRefusedBeforeConstruction(X500Holder.class,
                retypedChain(X500Holder.class, "name", CollectionWireTypes.listToken("any")),
                holderWire(seq(anyObject(foreignTlv()))),
                "X500Principal field sent as list:any");
    }

    // ---- hostile: a Set<X500Principal> field re-declared with a wider element shape --------

    @Test
    void principalSetSentAsMapMustNotConstructKeys() throws Exception {
        // The declared element type bounds VALUES; a map's keys had no bound at all.
        assertRefusedBeforeConstruction(X500SetHolder.class,
                retypedChain(X500SetHolder.class, "principals",
                        CollectionWireTypes.orderedMapToken(NESTED, NESTED)),
                holderWire(seq(seq(foreignTlv(), legitTlv()))),
                "Set<X500Principal> sent as orderedmap:");
    }

    @Test
    void principalSetSentWithAnyElementsMustNotConstructForeignObject() throws Exception {
        assertRefusedBeforeConstruction(X500SetHolder.class,
                retypedChain(X500SetHolder.class, "principals",
                        CollectionWireTypes.listToken("any")),
                holderWire(seq(anyObject(foreignTlv()))),
                "Set<X500Principal> sent as list:any with an Any object");
    }

    @Test
    void principalSetSentWithAnyCollectionElementMustNotConstructInnerObject() throws Exception {
        assertRefusedBeforeConstruction(X500SetHolder.class,
                retypedChain(X500SetHolder.class, "principals",
                        CollectionWireTypes.listToken("any")),
                holderWire(seq(anyOrderedCollection(anyObject(foreignTlv())))),
                "Set<X500Principal> sent as list:any with an Any collection");
    }

    @Test
    void principalSetSentWithNestedListElementsMustNotConstructInnerObject() throws Exception {
        assertRefusedBeforeConstruction(X500SetHolder.class,
                retypedChain(X500SetHolder.class, "principals",
                        CollectionWireTypes.listToken(CollectionWireTypes.listToken(NESTED))),
                holderWire(seq(seq(foreignTlv()))),
                "Set<X500Principal> sent as list:list:@AtomicSerial");
    }

    /**
     * The reverse direction: a field the receiver declares as a collection, sent as ONE nested
     * record. A wire-named general-purpose collection class would pass clause 1 of the gate
     * (it is a Set) and carry unbounded elements of its own, so the shape is refused before the
     * record is looked at. The refusal must come from the shape check, which is the only one
     * that names the transmitted schema.
     */
    @Test
    void principalSetSentAsSingleNestedRecordIsRefusedByTheShapeCheck() throws Exception {
        SchemaChain.Result chain = retypedChain(X500SetHolder.class, "principals", NESTED);
        Throwable t = assertThrows(Throwable.class,
                () -> ObjectCodec.decodeHierarchy(X500SetHolder.class, chain,
                        holderWire(foreignTlv())));
        assertFalse(ForeignSerializer.DECODE_CONSTRUCTED.get(), describe(t));
        assertTrue(describe(t).contains("transmitted schema declares parameter 'principals'"),
                "must be refused by the container-shape check; threw " + describe(t));
    }

    @Test
    void principalFieldSentAsListIsRefusedByTheShapeCheck() throws Exception {
        SchemaChain.Result chain = retypedChain(X500Holder.class, "name",
                CollectionWireTypes.listToken(NESTED));
        Throwable t = assertThrows(Throwable.class,
                () -> ObjectCodec.decodeHierarchy(X500Holder.class, chain,
                        holderWire(seq(legitTlv()))));
        assertTrue(describe(t).contains("transmitted schema declares parameter 'name'"),
                "a legitimate element in a re-declared container is refused by the "
                + "container-shape check, not by a later cast; threw " + describe(t));
    }

    // ---- the serial-form parameter, not the Java field, is the contract ---------------------

    private static final String DN2 = "CN=Bob,C=AU";

    @Test
    void parametersDecodeWhateverTheJavaFieldsAre() throws Exception {
        // Parameter "who" is an X500Principal while the Java field "who" is a List<String>;
        // parameter "other" has no Java field. Bounding by the field would refuse "who".
        ParameterContractHolder in = new ParameterContractHolder(
                new X500Principal(DN).getName(), new X500Principal(DN2).getName());
        SchemaChain.Result chain = SchemaGenerator.generateChain(ParameterContractHolder.class);
        ParameterContractHolder back = ObjectCodec.decodeHierarchy(ParameterContractHolder.class,
                chain, ObjectCodec.encodeHierarchy(in, chain));
        assertEquals(in.who(), back.who());
        assertEquals(in.other(), back.other());
    }

    @Test
    void parameterWithADifferentlyTypedJavaFieldIsBoundedByTheParameterType() throws Exception {
        assertRefusedBeforeConstruction(ParameterContractHolder.class,
                SchemaGenerator.generateChain(ParameterContractHolder.class),
                seq(seq(foreignTlv(), legitTlv())),
                "X500Principal parameter whose Java field is a List");
    }

    @Test
    void parameterWithNoJavaFieldIsBoundedByTheParameterType() throws Exception {
        assertRefusedBeforeConstruction(ParameterContractHolder.class,
                SchemaGenerator.generateChain(ParameterContractHolder.class),
                seq(seq(legitTlv(), foreignTlv())),
                "X500Principal parameter with no Java field");
    }

    @Test
    void parameterSentAsAListIsRefusedEvenThoughTheJavaFieldIsAList() throws Exception {
        // The Java field "who" is a List, but the parameter is an X500Principal: a list on the
        // wire breaches the contract whatever the field is.
        SchemaChain.Result honest = SchemaGenerator.generateChain(ParameterContractHolder.class);
        AtomicSerialSchemaRecord hostile = new AtomicSerialSchemaRecord(
                honest.chain().get(0).className(), List.of(
                        new AtomicSerialFieldDef("who", CollectionWireTypes.listToken(NESTED)),
                        new AtomicSerialFieldDef("other", NESTED)));
        SchemaChain.Result chain = SchemaChain.linkAndGetLeafDigest(List.of(hostile));
        Throwable t = assertThrows(Throwable.class,
                () -> ObjectCodec.decodeHierarchy(ParameterContractHolder.class, chain,
                        seq(seq(seq(foreignTlv()), legitTlv()))));
        assertFalse(ForeignSerializer.DECODE_CONSTRUCTED.get(), describe(t));
        assertTrue(describe(t).contains("transmitted schema declares parameter 'who'"),
                describe(t));
    }

    // ---- a name the class does not declare is not a parameter ------------------------------

    @Test
    void undeclaredNameIsNotDecodedAndItsBytesAreAvailable() throws Exception {
        // The receiver declares no parameters; the peer's schema carries "extra" as a nested
        // record naming a foreign serializer. Nothing may be decoded or constructed from it.
        byte[] sent = foreignTlv();
        AtomicSerialSchemaRecord peer = new AtomicSerialSchemaRecord(
                UndeclaredReader.class.getName(),
                List.of(new AtomicSerialFieldDef("extra", NESTED)));
        SchemaChain.Result chain = SchemaChain.linkAndGetLeafDigest(List.of(peer));
        UndeclaredReader back = ObjectCodec.decodeHierarchy(UndeclaredReader.class, chain,
                seq(seq(sent)));
        assertFalse(ForeignSerializer.DECODE_CONSTRUCTED.get(),
                "an undeclared name must not be decoded");
        assertEquals(null, back.value(), "get() of an undeclared name returns the default");
        assertTrue(back.defaulted(), "an undeclared name is defaulted");
        assertTrue(java.util.Arrays.equals(sent, back.bytes()),
                "the DER bytes sent under an undeclared name are available unchanged");
    }

    @Test
    void undeclaredBytesAreNullWhenNothingWasSent() throws Exception {
        SchemaChain.Result chain = SchemaGenerator.generateChain(UndeclaredReader.class);
        UndeclaredReader back = ObjectCodec.decodeHierarchy(UndeclaredReader.class, chain,
                ObjectCodec.encodeHierarchy(new UndeclaredReader(), chain));
        assertEquals(null, back.bytes());
        assertTrue(back.defaulted());
    }

    // ---- a chain record for a class outside the receiver's hierarchy is not a caller -------

    /**
     * The peer adds a record naming the GetArg base class itself, which is on the stack of
     * every read. Were that class registered as a caller, every read would resolve to it, a
     * namespace the receiver declares nothing for. The record's SEQUENCE is consumed and
     * ignored: the holder decodes from its own record and nothing foreign is constructed.
     */
    @Test
    void recordForAClassOutsideTheHierarchyIsIgnored() throws Exception {
        SchemaChain.Result honest = SchemaGenerator.generateChain(X500Holder.class);
        AtomicSerialSchemaRecord leaf = new AtomicSerialSchemaRecord(
                honest.chain().get(0).className(), honest.chain().get(0).fields());
        AtomicSerialSchemaRecord stranger = new AtomicSerialSchemaRecord(
                org.apache.river.api.io.AtomicSerial.GetArg.class.getName(),
                List.of(new AtomicSerialFieldDef("name", NESTED)));
        // Chain is leaf-first; the wire is root-first: the stranger's SEQUENCE, then the leaf's.
        SchemaChain.Result chain = SchemaChain.linkAndGetLeafDigest(List.of(leaf, stranger));
        X500Principal p = new X500Principal(DN);
        X500Holder back = ObjectCodec.decodeHierarchy(X500Holder.class, chain,
                seq(seq(foreignTlv()), seq(ObjectCodec.encodeNested(p, "name", 0))));
        assertFalse(ForeignSerializer.DECODE_CONSTRUCTED.get(),
                "a record for a class outside the hierarchy must not be read");
        assertEquals(p, back.name());
    }

    // ---- the schema generator takes element types from the serial form only ----------------

    @Test
    void collectionParameterWithoutTypeArgumentsIsRefusedByTheGenerator() {
        Throwable t = assertThrows(au.net.zeus.jgdms.der.DerException.class,
                () -> SchemaGenerator.generate(NoTypeArguments.class));
        assertTrue(describe(t).contains("must declare 1 type argument"), describe(t));
    }

    @Test
    void typeArgumentsComeFromTheSerialFormNotFromAField() throws Exception {
        // ParameterContractHolder-style independence for collections: the wire element type
        // of X500SetHolder is what its SerialForm entry declares.
        AtomicSerialSchemaRecord rec = SchemaGenerator.generate(X500SetHolder.class);
        assertEquals(CollectionWireTypes.setToken(Set.class, NESTED),
                rec.fields().get(0).wireType());
    }

    // ---- legitimate: Any still decodes where the receiver's element type is open -----------

    @Test
    void anyObjectStillDecodesInAnOpenSlot() throws Exception {
        // Registered for this test: an unregistered @Serializer is admitted only where the slot
        // names that very class.
        Object decoded;
        au.net.zeus.jgdms.der.serial.DerReplacerTestSupport.register(ProbeValue.class, ForeignSerializer.class);
        try {
            decoded = ObjectCodec.decodeCollection(seq(anyObject(foreignTlv())),
                    CollectionWireTypes.listToken("any"), 0);
        } finally {
            au.net.zeus.jgdms.der.serial.DerReplacerTestSupport.reset();
        }
        assertTrue(ForeignSerializer.DECODE_CONSTRUCTED.get(),
                "an Object-bounded Any element is the documented residual and still decodes");
        assertEquals(1, ((List<?>) decoded).size());
    }
}
