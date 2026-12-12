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
package au.net.zeus.jgdms.der.object;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import au.net.zeus.jgdms.der.DerException;
import au.net.zeus.jgdms.der.DerWriter;
import au.net.zeus.jgdms.der.getarg.ResolutionContext;
import au.net.zeus.jgdms.der.object.fixtures.ForeignSerializer;
import au.net.zeus.jgdms.der.object.fixtures.NestedSetHolder;
import au.net.zeus.jgdms.der.object.fixtures.ProbeValue;
import au.net.zeus.jgdms.der.object.fixtures.X500SetHolder;
import au.net.zeus.jgdms.der.schema.AtomicSerialSchemaRecord;
import au.net.zeus.jgdms.der.schema.SchemaChain;
import au.net.zeus.jgdms.der.schema.SchemaGenerator;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.security.auth.x500.X500Principal;
import org.apache.river.api.io.AtomicSerial;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Bounds that hold below the first level: the declared element type of a nested collection,
 * the component class of a record array, the kind of a collection, and the rule that a
 * construct class carries {@code @AtomicSerial} itself.
 */
class NestedAndConstructClassAdmissionTest {

    private static final String DN = "CN=Alice,O=Acme,C=AU";

    /** Has a {@code (GetArg)} constructor but no annotation: never a construct class. */
    public static final class Unannotated {
        static final AtomicBoolean CONSTRUCTED = new AtomicBoolean(false);

        public Unannotated(AtomicSerial.GetArg arg) {
            CONSTRUCTED.set(true);
        }
    }

    @BeforeEach
    void reset() {
        ForeignSerializer.DECODE_CONSTRUCTED.set(false);
        Unannotated.CONSTRUCTED.set(false);
        UnannotatedLeaf.CONSTRUCTED.set(false);
        WrongTypeElement.CONSTRUCTED.set(false);
    }

    private static String messages(Throwable t) {
        StringBuilder sb = new StringBuilder();
        for (Throwable c = t; c != null; c = c.getCause()) {
            sb.append(c.getMessage()).append(" | ");
        }
        return sb.toString();
    }

    /** The payload of a NestedSetHolder whose one inner set holds the one element given. */
    private static byte[] nestedWire(byte[] elementTlv) {
        byte[] innerSet = DerWriter.writeSet(List.of(elementTlv));
        byte[] outerList = DerWriter.writeSequence(List.of(innerSet));
        return DerWriter.writeSequence(List.of(DerWriter.writeSequence(List.of(outerList))));
    }

    @Test
    void theDeclaredElementTypeBoundsAnElementTwoCollectionsDown() throws Exception {
        SchemaChain.Result chain = SchemaGenerator.generateChain(NestedSetHolder.class);

        // control: the hand-built layout is the real one
        NestedSetHolder ok = ObjectCodec.decodeHierarchy(NestedSetHolder.class, chain,
                nestedWire(ObjectCodec.encodeNested(new X500Principal(DN), "e", 0)));
        assertEquals(1, ok.groups().size());
        assertEquals(Set.of(new X500Principal(DN)), Set.copyOf(ok.groups().get(0)));

        // The element is a plain @AtomicSerial class that is admissible wherever its own type (or
        // Object) is declared, so nothing but the declared element type X500Principal refuses it
        // here; an unlisted @Serializer would be refused everywhere and prove nothing.
        byte[] wrong = ObjectCodec.encodeNested(new WrongTypeElement(), "e", 0);
        assertFalse(WrongTypeElement.CONSTRUCTED.get(), "encode must not trip the decode probe");
        IOException e = assertThrows(IOException.class, () ->
                ObjectCodec.decodeHierarchy(NestedSetHolder.class, chain, nestedWire(wrong)));
        assertTrue(messages(e).contains("admissible"), messages(e));
        assertFalse(WrongTypeElement.CONSTRUCTED.get(),
                "an element of the wrong class in the inner set of a List<Set<X500Principal>> must be "
                + "refused before its constructor runs");
    }

    @Test
    void controlTheWrongTypeElementIsConstructedWhereItsOwnTypeIsDeclared() throws Exception {
        byte[] wrong = ObjectCodec.encodeNested(new WrongTypeElement(), "e", 0);
        Object back = ObjectCodec.decodeNested(wrong, WrongTypeElement.class, 0, null,
                ResolutionContext.NONE);
        assertTrue(back instanceof WrongTypeElement, "control: the class is admissible in its own slot");
        assertTrue(WrongTypeElement.CONSTRUCTED.get(), "control: admitted, so constructed");
    }

    /** A plain flagged {@code @AtomicSerial} class, unrelated to {@code X500Principal}. */
    @AtomicSerial
    public static final class WrongTypeElement {
        static final AtomicBoolean CONSTRUCTED = new AtomicBoolean(false);

        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[0];
        }

        public static void serialize(AtomicSerial.PutArg arg, WrongTypeElement o) throws IOException {
            arg.writeArgs();
        }

        public WrongTypeElement() {
        }

        public WrongTypeElement(AtomicSerial.GetArg arg) throws IOException {
            CONSTRUCTED.set(true);
        }
    }

    @Test
    void aConstructClassWithoutTheAnnotationIsRefusedBeforeItsConstructorRuns() throws Exception {
        SchemaChain.Result chain = SchemaChain.linkAndGetLeafDigest(List.of(
                new AtomicSerialSchemaRecord(Unannotated.class.getName(), (byte[]) null, List.of())));
        byte[] payload = DerWriter.writeSequence(List.of(DerWriter.writeSequence(List.of())));
        DerException e = assertThrows(DerException.class, () ->
                ObjectCodec.decodeHierarchy(Object.class, chain, payload));
        assertTrue(e.getMessage().contains("is not annotated @AtomicSerial"), e.getMessage());
        assertFalse(Unannotated.CONSTRUCTED.get());
    }

    /** An annotated base: the annotation is not inherited, so a subclass of it is not annotated. */
    @AtomicSerial
    public static class AnnotatedBase {
        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[0];
        }

        public AnnotatedBase(AtomicSerial.GetArg arg) {
        }
    }

    /** No annotation of its own, but a public {@code (GetArg)} constructor that records that it ran. */
    public static final class UnannotatedLeaf extends AnnotatedBase {
        static final AtomicBoolean CONSTRUCTED = new AtomicBoolean(false);

        private static AtomicSerial.GetArg ran(AtomicSerial.GetArg arg) {
            CONSTRUCTED.set(true);
            return arg;
        }

        public UnannotatedLeaf(AtomicSerial.GetArg arg) {
            super(ran(arg));
        }
    }

    @Test
    void anUnannotatedSubclassOfAnAnnotatedBaseIsRefusedBeforeItsConstructorRuns() throws Exception {
        // the case the check closes: the leaf passes the slot's type bound (it is a subclass of the
        // base the slot declares), and its superclass is annotated, so only the leaf's own
        // annotation stands between the wire and its constructor
        SchemaChain.Result chain = SchemaChain.linkAndGetLeafDigest(List.of(
                new AtomicSerialSchemaRecord(UnannotatedLeaf.class.getName(), (byte[]) null, List.of())));
        byte[] payload = DerWriter.writeSequence(List.of(DerWriter.writeSequence(List.of())));
        DerException e = assertThrows(DerException.class, () ->
                ObjectCodec.decodeHierarchy(AnnotatedBase.class, chain, payload));
        assertTrue(e.getMessage().contains("is not annotated @AtomicSerial"), e.getMessage());
        assertFalse(UnannotatedLeaf.CONSTRUCTED.get());
    }

    /** Set by {@link OutsideProbe}'s static initialiser; held here so reading it initialises nothing. */
    static final AtomicBoolean OUTSIDE_INITIALISED = new AtomicBoolean(false);

    /** An {@code @AtomicSerial} class the receiver has, outside every hierarchy under test. */
    @AtomicSerial
    public static final class OutsideProbe {
        static {
            OUTSIDE_INITIALISED.set(true);
        }

        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[0];
        }

        public OutsideProbe(AtomicSerial.GetArg arg) {
        }
    }

    @Test
    void aChainNamedClassOutsideTheHierarchyIsSkippedAndNeverInitialised() throws Exception {
        AtomicSerialSchemaRecord honest =
                SchemaGenerator.generateChain(X500SetHolder.class).chain().get(0);
        // leaf-first: the holder, then a record for a class that is not its superclass
        SchemaChain.Result chain = SchemaChain.linkAndGetLeafDigest(List.of(
                new AtomicSerialSchemaRecord(X500SetHolder.class.getName(), (byte[]) null, honest.fields()),
                new AtomicSerialSchemaRecord(OutsideProbe.class.getName(), (byte[]) null, List.of())));
        byte[] set = DerWriter.writeSet(List.of(ObjectCodec.encodeNested(new X500Principal(DN), "e", 0)));
        // root-first payload: the outside class's record, then the holder's
        byte[] payload = DerWriter.writeSequence(List.of(
                DerWriter.writeSequence(List.of()),
                DerWriter.writeSequence(List.of(set))));

        X500SetHolder back = ObjectCodec.decodeHierarchy(X500SetHolder.class, chain, payload);
        assertEquals(Set.of(new X500Principal(DN)), back.principals(), "the holder's own record is read");
        assertFalse(OUTSIDE_INITIALISED.get(),
                "a class the chain names outside the hierarchy must not be initialised");
    }

    @Test
    void aRecordArraysWireNamedComponentClassIsBoundedBeforeAllocation() {
        byte[] emptyArray = DerWriter.writeSequence(List.of());
        DerException e = assertThrows(DerException.class, () ->
                ObjectCodec.decodeNestedArray(emptyArray, ForeignSerializer.class.getName(),
                        String.class, 0, null, ResolutionContext.NONE));
        assertTrue(e.getMessage().contains("not assignable to the declared component type"), e.getMessage());
    }

    @Test
    void aSetAListAndABagAreDifferentKinds() throws Exception {
        AtomicSerial.SerialForm principals =
                SchemaGenerator.parameters(X500SetHolder.class).get("principals");
        String local = SchemaGenerator.deriveFieldWireType(principals, X500SetHolder.class);
        assertEquals("set:@AtomicSerial", local, "the fixture declares a set");

        assertDoesNotThrow(() -> ParameterAdmission.require(principals, X500SetHolder.class, local));
        assertDoesNotThrow(() ->
                ParameterAdmission.require(principals, X500SetHolder.class, "orderedset:@AtomicSerial"));
        for (String other : new String[] {"list:@AtomicSerial", "bag:@AtomicSerial"}) {
            DerException e = assertThrows(DerException.class, () ->
                    ParameterAdmission.require(principals, X500SetHolder.class, other), other);
            assertTrue(e.getMessage().contains("not admissible"), e.getMessage());
        }

        // a parameter declared as a list, and one declared as a bag (a Collection)
        AtomicSerial.SerialForm listParam = SchemaGenerator.parameters(ListDeclared.class).get("items");
        assertEquals("list:@AtomicSerial", SchemaGenerator.deriveFieldWireType(listParam, ListDeclared.class));
        assertDoesNotThrow(() -> ParameterAdmission.require(listParam, ListDeclared.class, "list:@AtomicSerial"));
        for (String other : new String[] {"set:@AtomicSerial", "bag:@AtomicSerial"}) {
            DerException e = assertThrows(DerException.class, () ->
                    ParameterAdmission.require(listParam, ListDeclared.class, other), "list refuses " + other);
            assertTrue(e.getMessage().contains("not admissible"), e.getMessage());
        }

        AtomicSerial.SerialForm bagParam = SchemaGenerator.parameters(BagDeclared.class).get("items");
        assertEquals("bag:@AtomicSerial", SchemaGenerator.deriveFieldWireType(bagParam, BagDeclared.class));
        assertDoesNotThrow(() -> ParameterAdmission.require(bagParam, BagDeclared.class, "bag:@AtomicSerial"));
        // CL-LATTICE-0042: a parameter declared exactly java.util.Collection admits a set, a list
        // or a bag (it used to refuse the set and the list); the element type is still compared.
        for (String other : new String[] {"set:@AtomicSerial", "list:@AtomicSerial"}) {
            assertDoesNotThrow(() -> ParameterAdmission.require(bagParam, BagDeclared.class, other),
                    "a Collection declaration admits " + other);
        }
        DerException e = assertThrows(DerException.class, () ->
                ParameterAdmission.require(bagParam, BagDeclared.class, "list:java.lang.String"),
                "a Collection declaration still compares the element type");
        assertTrue(e.getMessage().contains("not admissible"), e.getMessage());
    }

    /** A parameter declared as a {@code List}: the receiver's own kind is a list. */
    @AtomicSerial
    public static final class ListDeclared {
        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {
                new AtomicSerial.SerialForm("items", List.class, X500Principal.class)};
        }

        public ListDeclared(AtomicSerial.GetArg arg) {
        }
    }

    /** A parameter declared as a {@code Collection}: the receiver's own kind is a bag. */
    @AtomicSerial
    public static final class BagDeclared {
        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {
                new AtomicSerial.SerialForm("items", java.util.Collection.class, X500Principal.class)};
        }

        public BagDeclared(AtomicSerial.GetArg arg) {
        }
    }
}
