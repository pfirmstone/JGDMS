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

package au.net.zeus.jgdms.cel.eval;

import au.net.zeus.jgdms.cel.CelType;
import au.net.zeus.jgdms.cel.CelValue;
import au.net.zeus.jgdms.cel.EvalOutcome;
import au.net.zeus.jgdms.cel.ast.ExprNode;
import au.net.zeus.jgdms.cel.math.MathProvider;
import au.net.zeus.jgdms.cel.testsupport.FakeCandidateProjection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Probes whether a non-canonical NaN payload inside a {@code list<double>}
 * <em>field value</em> escapes {@link Evaluator#evaluate} (tier: fast unit,
 * no I/O).
 * <p>
 * <b>Why this test exists (2026-11-14).</b> {@code Evaluator.evaluate}
 * canonicalises a top-level {@link CelValue.DoubleV} NaN at every node
 * ({@code canonicalizeDoubleResult}), but it inspects only a result that is
 * itself a {@code DoubleV}. A {@link CelValue.ListV} returned unchanged by a
 * {@code FieldRef} (and by a {@code Cond} branch that is one) carries its
 * {@code DoubleV} elements through untouched. A list built by a {@code
 * ListLit} is different: {@code evalListLit} calls {@code evaluate} (now
 * {@code evaluateNode}) per element, so each element is canonicalised on the
 * way in.
 * <p>
 * <b>Fixed by D-354 (2026-12-23).</b> Both evaluators now canonicalise a
 * list's elements once, on the value the evaluation returns; the paragraph
 * above records the state this probe found.
 * <p>
 * <b>What the spec requires (JGDMS-STD-011 v0.1-DRAFT).</b>
 * <ul>
 * <li>§4.3.4: "At every boundary where a double leaves the evaluator -- a
 * transform result being DER-encoded ... a NaN MUST be canonicalized to the
 * quiet NaN with bit pattern 0x7FF8000000000000." Non-NaN values, "including
 * -0.0 and +-Inf", are emitted "with their exact bit pattern".</li>
 * <li>§4.7: a {@code list<T>} may be delivered "as a whole" as a transform
 * result; §9.5 (and the worked {@code list<double>} transform) make
 * {@code list<double>} an admissible declared result type.</li>
 * <li>§9.1: two conformant evaluators MUST yield "the same value bit-for-bit
 * (§4.3.4 canonicalization included)".</li>
 * </ul>
 * <b>Reading applied, HYPOTHESIS-grade.</b> The spec never writes the words
 * "list element". These tests assert that the §4.3.4 rule covers a double that
 * leaves the evaluator <em>inside</em> a list result, because (i) the rule
 * says "a double", with no list exemption, and (ii) without it the §9.1
 * bit-for-bit clause fails between an evaluator that canonicalises list
 * elements and one that does not. If the spec editors rule the other way, the
 * (a)/(c2) assertions below are the ones to invert; nothing else changes.
 * <p>
 * <b>Why raw bits.</b> {@code DoubleV}'s record {@code equals} compares with
 * {@code Double.compare}, which treats every NaN as equal to every other NaN,
 * so {@code assertEquals(ListV, ListV)} cannot see a payload leak. Every
 * assertion here reads {@code Double.doubleToRawLongBits} instead
 * ({@link #recordEqualsCannotSeeNaNPayload} pins that).
 */
class ListVNaNPayloadBoundaryTest {

    /** The tests are written once; the compiled-evaluator subclass overrides this to run them again. */
    EvaluatorUnderTest.Factory evaluators() {
        return EvaluatorUnderTest.WALKER;
    }

    private EvaluatorUnderTest evaluator;

    @BeforeEach
    void createEvaluator() {
        evaluator = evaluators().create(MathProvider.none());
    }
    private static final String CLS = "C";

    /** Quiet NaN with payload bit 0 set: non-canonical, sign clear. */
    private static final long NAN_PAYLOAD_BITS = 0x7FF8000000000001L;
    /** Quiet NaN, payload zero, sign SET: non-canonical only by its sign bit. */
    private static final long NAN_NEGATIVE_BITS = 0xFFF8000000000000L;
    private static final long CANONICAL_NAN_BITS = CelValue.DoubleV.CANONICAL_NAN_BITS;
    private static final long NEG_ZERO_BITS = Double.doubleToRawLongBits(-0.0);
    private static final long POS_INF_BITS = Double.doubleToRawLongBits(Double.POSITIVE_INFINITY);
    private static final long ONE_AND_HALF_BITS = Double.doubleToRawLongBits(1.5);

    /** The candidate field's list, in element order. Non-NaN elements are the anti-vacuous controls. */
    private static final long[] INJECTED_BITS = {
        NAN_PAYLOAD_BITS, NAN_NEGATIVE_BITS, NEG_ZERO_BITS, POS_INF_BITS, ONE_AND_HALF_BITS
    };

    /** What §4.3.4 requires the same list to look like once it has left the evaluator. */
    private static final long[] SPEC_BITS = {
        CANONICAL_NAN_BITS, CANONICAL_NAN_BITS, NEG_ZERO_BITS, POS_INF_BITS, ONE_AND_HALF_BITS
    };

    private static final String[] SCALAR_FIELDS = {"n1", "n2", "nz", "inf", "x"};

    private static CelValue.DoubleV doubleV(long bits) {
        return new CelValue.DoubleV(Double.longBitsToDouble(bits));
    }

    /** One candidate holding the list field {@code list} and, element for element, the scalar fields {@code n1 n2 nz inf x}. */
    private static CandidateProjection candidate() {
        FakeCandidateProjection.Builder builder = FakeCandidateProjection.builder();
        List<CelValue> elements = new ArrayList<>(INJECTED_BITS.length);
        for (int i = 0; i < INJECTED_BITS.length; i++) {
            CelValue.DoubleV v = doubleV(INJECTED_BITS[i]);
            elements.add(v);
            builder.field(CLS, SCALAR_FIELDS[i], v);
        }
        builder.field(CLS, "list", new CelValue.ListV(CelType.DOUBLE, elements));
        return builder.build();
    }

    private static ExprNode.FieldRef ref(String name) {
        return new ExprNode.FieldRef(List.of(new ExprNode.SelectorStep.Unqual(name)));
    }

    private static CelValue valueOf(EvalOutcome outcome) {
        EvalOutcome.Value v = assertInstanceOf(EvalOutcome.Value.class, outcome);
        return v.value();
    }

    private static String hexList(long[] bits) {
        StringBuilder sb = new StringBuilder();
        sb.append('[');
        for (int i = 0; i < bits.length; i++) {
            if (i > 0) sb.append(", ");
            sb.append(String.format("0x%016X", bits[i]));
        }
        sb.append(']');
        return sb.toString();
    }

    private static long[] rawBitsOfDoubleList(CelValue value) {
        CelValue.ListV list = assertInstanceOf(CelValue.ListV.class, value);
        assertEquals(CelType.DOUBLE, list.elementType(), "result list elementType");
        long[] bits = new long[list.elements().size()];
        for (int i = 0; i < bits.length; i++) {
            CelValue.DoubleV d = assertInstanceOf(CelValue.DoubleV.class, list.elements().get(i));
            bits[i] = Double.doubleToRawLongBits(d.value());
        }
        return bits;
    }

    // ---------------------------------------------------------------- sanity (guards every other result)

    /**
     * Anti-vacuous guard: if the JVM or {@code List.copyOf} altered a payload
     * before the evaluator ever saw it, the (a)/(c2) FAIL below would be an
     * artefact, and a PASS would be vacuous.
     */
    @Test
    void sanity_injectedPayloadsAreNonCanonicalNaNAndSurviveListVConstruction() {
        CandidateProjection candidate = candidate();
        long[] stored = rawBitsOfDoubleList(candidate.fieldValue(CLS, "list"));
        assertEquals(hexList(INJECTED_BITS), hexList(stored), "payloads as stored in the candidate's ListV");

        assertTrue(Double.isNaN(Double.longBitsToDouble(NAN_PAYLOAD_BITS)), "0x7FF8000000000001 is a NaN");
        assertTrue(Double.isNaN(Double.longBitsToDouble(NAN_NEGATIVE_BITS)), "0xFFF8000000000000 is a NaN");
        assertNotEquals(CANONICAL_NAN_BITS, NAN_PAYLOAD_BITS, "payload NaN is not the canonical bit pattern");
        assertNotEquals(CANONICAL_NAN_BITS, NAN_NEGATIVE_BITS, "negative NaN is not the canonical bit pattern");
        assertEquals(0x7FF8000000000000L, CANONICAL_NAN_BITS, "STD-011 §4.3.4 canonical quiet NaN");
    }

    /**
     * Why every assertion in this class reads raw bits: record equality on a
     * double component is blind to NaN payload and sign. {@code CelValue}'s
     * class javadoc said the opposite ("NaN payloads and signed zero are
     * distinguished") until D-354 corrected it on 2026-12-23; this test pins
     * what the code does, MEASURED.
     */
    @Test
    void recordEqualsCannotSeeNaNPayload() {
        assertEquals(doubleV(CANONICAL_NAN_BITS), doubleV(NAN_PAYLOAD_BITS));
        assertEquals(doubleV(CANONICAL_NAN_BITS), doubleV(NAN_NEGATIVE_BITS));
        assertEquals(new CelValue.ListV(CelType.DOUBLE, List.of(doubleV(CANONICAL_NAN_BITS))),
                new CelValue.ListV(CelType.DOUBLE, List.of(doubleV(NAN_PAYLOAD_BITS))));
    }

    // ---------------------------------------------------------------- (a) root FieldRef -> list<double> field

    /**
     * (a) §4.3.4 + §4.7 + §9.5 (reading above): a list<double> field returned
     * whole as a transform result MUST carry canonical NaN elements and
     * bit-exact -0.0, +Inf, 1.5.
     */
    @Test
    void a_rootFieldRefToListDouble_elementsCanonicalAtResultBoundary() {
        long[] actual = rawBitsOfDoubleList(valueOf(evaluator.evaluate(ref("list"), candidate())));
        assertEquals(hexList(SPEC_BITS), hexList(actual),
                "FieldRef(list<double>) result elements (raw bits), STD-011 §4.3.4");
    }

    // ---------------------------------------------------------------- (b) ListLit of FieldRefs

    /**
     * (b) Same values via a list literal of scalar field refs: {@code
     * evalListLit} evaluates each element through {@code evaluateNode}, so
     * §4.3.4 is met element by element, before the list exists.
     */
    @Test
    void b_listLitOfDoubleFieldRefs_elementsCanonicalAtResultBoundary() {
        List<ExprNode> elementNodes = new ArrayList<>(SCALAR_FIELDS.length);
        for (String name : SCALAR_FIELDS) {
            elementNodes.add(ref(name));
        }
        long[] actual = rawBitsOfDoubleList(valueOf(evaluator.evaluate(new ExprNode.ListLit(elementNodes), candidate())));
        assertEquals(hexList(SPEC_BITS), hexList(actual),
                "ListLit of double FieldRefs result elements (raw bits), STD-011 §4.3.4");
    }

    // ---------------------------------------------------------------- (c) membership and Cond

    /**
     * (c1) §6.5/§4.3.4: {@code in} yields a {@code bool}; no double leaves the
     * evaluator, so no payload can ride out. Pins the verdicts: NaN is never a
     * member (NaN == x is false for every x, including NaN), 1.5 is.
     */
    @Test
    void c1_membershipInFieldListYieldsBoolAndNaNNeverMatches() {
        CandidateProjection candidate = candidate();
        ExprNode.InListOperand fieldList = new ExprNode.InListOperand.FieldList(ref("list"));

        CelValue nanNeedle = valueOf(evaluator.evaluate(
                new ExprNode.In(new ExprNode.LitDouble(Double.NaN), fieldList), candidate));
        assertEquals(new CelValue.BoolV(false), nanNeedle, "literal NaN in list holding NaN elements");

        CelValue payloadNeedle = valueOf(evaluator.evaluate(new ExprNode.In(ref("n1"), fieldList), candidate));
        assertEquals(new CelValue.BoolV(false), payloadNeedle,
                "the very same payload NaN, read from field n1, is still not a member of the list holding it");

        CelValue hit = valueOf(evaluator.evaluate(new ExprNode.In(new ExprNode.LitDouble(1.5), fieldList), candidate));
        assertEquals(new CelValue.BoolV(true), hit, "1.5 is a member (control: the scan runs and can say true)");
    }

    /** (c2) {@code Cond} whose taken THEN branch is the list field: same §4.3.4 requirement as (a). */
    @Test
    void c2_condThenBranchFieldList_elementsCanonicalAtResultBoundary() {
        ExprNode cond = new ExprNode.Cond(
                new ExprNode.LitBool(true), ref("list"), new ExprNode.ListLit(List.of(new ExprNode.LitDouble(1.0))));
        long[] actual = rawBitsOfDoubleList(valueOf(evaluator.evaluate(cond, candidate())));
        assertEquals(hexList(SPEC_BITS), hexList(actual),
                "Cond(true, listField, ...) result elements (raw bits), STD-011 §4.3.4");
    }

    /** (c2) {@code Cond} whose taken ELSE branch is the list field. */
    @Test
    void c2_condElseBranchFieldList_elementsCanonicalAtResultBoundary() {
        ExprNode cond = new ExprNode.Cond(
                new ExprNode.LitBool(false), new ExprNode.ListLit(List.of(new ExprNode.LitDouble(1.0))), ref("list"));
        long[] actual = rawBitsOfDoubleList(valueOf(evaluator.evaluate(cond, candidate())));
        assertEquals(hexList(SPEC_BITS), hexList(actual),
                "Cond(false, ..., listField) result elements (raw bits), STD-011 §4.3.4");
    }

    // ---------------------------------------------------------------- (d) a list whose tag and elements disagree

    /**
     * (d) {@code ListV}'s constructor does not check that the elements match {@code elementType} (the
     * projection is trusted to, §5.3.2), so the canonicalisation must look at each element, not at the tag:
     * a NaN payload in a list tagged {@code int} is still "a double" leaving the evaluator (§4.3.4). The
     * {@code int} element is the control and must come back unchanged.
     */
    @Test
    void d_listTaggedIntHoldingADouble_theDoubleIsCanonicalAtResultBoundary() {
        CelValue.ListV mixed = new CelValue.ListV(CelType.INT,
                List.of(new CelValue.IntV(7), doubleV(NAN_PAYLOAD_BITS), doubleV(NAN_NEGATIVE_BITS)));
        CandidateProjection candidate = FakeCandidateProjection.builder().field(CLS, "mixed", mixed).build();
        CelValue.ListV result = assertInstanceOf(CelValue.ListV.class,
                valueOf(evaluator.evaluate(ref("mixed"), candidate)));
        assertEquals(CelType.INT, result.elementType(), "the tag is kept as the projection gave it");
        assertEquals(new CelValue.IntV(7), result.elements().get(0), "the int element");
        long[] actual = {
            Double.doubleToRawLongBits(assertInstanceOf(CelValue.DoubleV.class, result.elements().get(1)).value()),
            Double.doubleToRawLongBits(assertInstanceOf(CelValue.DoubleV.class, result.elements().get(2)).value())
        };
        assertEquals(hexList(new long[] {CANONICAL_NAN_BITS, CANONICAL_NAN_BITS}), hexList(actual),
                "doubles inside a list tagged int (raw bits), STD-011 §4.3.4");
    }
}
