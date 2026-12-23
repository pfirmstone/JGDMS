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
import au.net.zeus.jgdms.cel.wire.FunctionRegistry.Name;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static au.net.zeus.jgdms.cel.CelError.ABSENT_FIELD;
import static au.net.zeus.jgdms.cel.CelError.DIVISION_BY_ZERO;
import static au.net.zeus.jgdms.cel.CelError.DOMAIN;
import static au.net.zeus.jgdms.cel.CelError.OVERFLOW;
import static au.net.zeus.jgdms.cel.CelError.TYPE_MISMATCH;
import static au.net.zeus.jgdms.cel.EvalOutcome.error;
import static au.net.zeus.jgdms.cel.eval.Ast.b;
import static au.net.zeus.jgdms.cel.eval.Ast.call;
import static au.net.zeus.jgdms.cel.eval.Ast.d;
import static au.net.zeus.jgdms.cel.eval.Ast.div;
import static au.net.zeus.jgdms.cel.eval.Ast.divByZero;
import static au.net.zeus.jgdms.cel.eval.Ast.f;
import static au.net.zeus.jgdms.cel.eval.Ast.i;
import static au.net.zeus.jgdms.cel.eval.Ast.list;
import static au.net.zeus.jgdms.cel.eval.Ast.s;
import static au.net.zeus.jgdms.cel.eval.Ast.sinOfOne;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Rules of JGDMS-STD-011 tested from its TEXT: each test states an expression, a candidate and the outcome the
 * standard requires, and names the passage. Nothing here was read off an evaluator. Line numbers are those of
 * {@code docs/JGDMS-STD-011-CEL-Filter-Expression-Format-v0.1-DRAFT.md} at trunk 66ab63b67.
 * <p>
 * Why this class exists. MEASURED 2026-11-14 (mutant pass, compiled evaluator at 331e7b305, 164 single-site
 * mutants, 20,000 differential cases each): 28 mutants failed the walker-against-compiled differential and no
 * other test. The differential compares the two evaluators with each other, so for those rules a fault the two
 * SHARED would have passed every test. These tests compare each evaluator with the standard instead; the
 * compiled evaluator runs them through {@code CompiledSpecDerivedRulesTest}.
 * <p>
 * MEASURED 2026-11-29 at f47a6e003 (src/main as trunk 66ab63b67), one fault at a time, these two classes only:
 * each of the 21 mutants a test here was written for failed its test in {@code CompiledSpecDerivedRulesTest}
 * and nothing in this class; the same 21 faults put by hand into the walker (20 edits of {@code Evaluator},
 * whose one argument loop stands for two of them) failed the same tests in this class and nothing in the other;
 * a lossy widening put into {@code CelSemantics.compareIntDoubleExact}, which both evaluators call, failed two
 * tests in BOTH classes. Three more of the 28 (NaN canonicalisation after unary minus and after {@code *}, NaN
 * on the left of an int ordering) fail tests added after the mutant pass, in {@code EvaluationOrderTest} and
 * {@code NumericEdgeCasesTest}, so they have no test here.
 * <p>
 * Four of the 28 have no test, because the standard pins no result that the fault changes:
 * <ul>
 * <li>{@code contains} evaluating its needle after the receiver's error: the needle MUST be a string literal
 *     (§6.6 line 971, §5.3.1 item 4 line 654), and evaluating a literal cannot be observed;</li>
 * <li>{@code x in field} resolving the list after the needle's error: {@code in} is not a strict construct
 *     (§9.3 lines 1328-1330), §6.5 line 959 pins the RESULT only (tested below), and the order of calls on the
 *     projection is outside the outcome (§6.9 lines 1039-1040);</li>
 * <li>how many times an undecodable candidate is asked whether it is undecodable: the outcome is the same, and
 *     §8.1 item 2 fixes the scope of {@code CANDIDATE_UNDECODABLE} (the whole evaluation, D-355, 2026-12-23)
 *     but not how often the projection is asked;</li>
 * <li>a function id outside the registry: the registry is closed and such an expression is rejected before
 *     evaluation (§7.1 lines 1056-1059), so it is not a well-formed expression (§9.1).</li>
 * </ul>
 * Two methods, named {@code implementation_...}, are NOT rules of the standard. They check that a strict construct
 * does not evaluate its later parts after an error (§9.3 lines 1327-1328), an implementation property of the JGDMS
 * evaluators that STD-011 does not require (ruling of the STD-011 owner Chisel, 2026-11-29, operator agreed; §9.3 against §6.9). They are not conformance
 * vectors and are never to be exported to conformance/vectors/eval.json. Of the 21 mutants above, 03d, 03f and
 * R09b are caught only by these two methods; the outcome methods beside them, which pin the first error, pass on
 * those three.
 * <p>
 * Runtime tier: fast.
 */
class SpecDerivedRulesTest {

    private static final EvalOutcome TRUE = EvalOutcome.of(new CelValue.BoolV(true));
    private static final EvalOutcome FALSE = EvalOutcome.of(new CelValue.BoolV(false));

    private static final CandidateProjection EMPTY = FakeCandidateProjection.builder().build();

    /**
     * One field of each expression type (§4.1). A candidate carries its own schema (§12.4 lines 1863-1868), so a
     * field an expression was written against as one type can arrive as another: that is how a well-formed
     * expression meets a wrong-typed operand at evaluation.
     */
    private static final CandidateProjection ONE_OF_EACH_TYPE = FakeCandidateProjection.builder()
            .field("C", "aBool", new CelValue.BoolV(true))
            .field("C", "anInt", new CelValue.IntV(3))
            .field("C", "aDouble", new CelValue.DoubleV(0.5))
            .field("C", "aString", new CelValue.StringV("abc"))
            .field("C", "someBytes", new CelValue.BytesV(new byte[] {1, 2}))
            .field("C", "aNull", CelValue.NullV.INSTANCE)
            .field("C", "aList", new CelValue.ListV(CelType.INT, List.of(new CelValue.IntV(1))))
            .field("C", "anObject", new CelValue.ObjectV(FakeCandidateProjection.builder().build()))
            .field("C", "names", new CelValue.ListV(CelType.STRING,
                    List.of(new CelValue.StringV("a"), new CelValue.StringV("b"))))
            .field("C", "positiveInfinity", new CelValue.DoubleV(Double.POSITIVE_INFINITY))
            .field("C", "negativeInfinity", new CelValue.DoubleV(Double.NEGATIVE_INFINITY))
            .field("C", "notANumber", new CelValue.DoubleV(Double.NaN))
            .build();

    private static final Map<CelType, ExprNode> FIELD_OF_TYPE = fieldOfEachType();

    private static Map<CelType, ExprNode> fieldOfEachType() {
        Map<CelType, ExprNode> fields = new EnumMap<>(CelType.class);
        fields.put(CelType.BOOL, f("aBool"));
        fields.put(CelType.INT, f("anInt"));
        fields.put(CelType.DOUBLE, f("aDouble"));
        fields.put(CelType.STRING, f("aString"));
        fields.put(CelType.BYTES, f("someBytes"));
        fields.put(CelType.NULL_T, f("aNull"));
        fields.put(CelType.LIST, f("aList"));
        fields.put(CelType.OBJECT, f("anObject"));
        return fields;
    }

    private static final List<BiFunction<ExprNode, ExprNode, ExprNode>> ARITHMETIC = List.of(
            ExprNode.Add::new, ExprNode.Sub::new, ExprNode.Mul::new, ExprNode.Div::new, ExprNode.Mod::new);

    private static final List<BiFunction<ExprNode, ExprNode, ExprNode>> ORDERING = List.of(
            ExprNode.Lt::new, ExprNode.Le::new, ExprNode.Gt::new, ExprNode.Ge::new);

    /** The tests are written once; the compiled-evaluator subclass overrides this to run them again. */
    EvaluatorUnderTest.Factory evaluators() {
        return EvaluatorUnderTest.WALKER;
    }

    /** A provider is installed. */
    private EvaluatorUnderTest provided;
    /**
     * No provider: {@code sin(1.0)} throws {@link IllegalStateException} if it is reached. An INSTRUMENT only,
     * for the two {@code implementation_} methods: an evaluator that cannot evaluate a registry function is
     * defective (§6.9 lines 1041-1044), so no outcome row of the standard runs on it. Each test that uses it
     * first shows that it does throw.
     */
    private EvaluatorUnderTest bare;

    @BeforeEach
    void createEvaluators() {
        provided = evaluators().create(MathProvider.nonConformantForTestingOnly());
        bare = evaluators().create(MathProvider.none());
    }

    private void expect(EvalOutcome expected, ExprNode expression) {
        expect(expected, expression, EMPTY);
    }

    private void expect(EvalOutcome expected, ExprNode expression, CandidateProjection candidate) {
        assertEquals(expected, provided.evaluate(expression, candidate), () -> String.valueOf(expression));
    }

    private void expectOrdering(ExprNode left, ExprNode right, boolean lt, boolean le, boolean gt, boolean ge) {
        expect(lt ? TRUE : FALSE, new ExprNode.Lt(left, right));
        expect(le ? TRUE : FALSE, new ExprNode.Le(left, right));
        expect(gt ? TRUE : FALSE, new ExprNode.Gt(left, right));
        expect(ge ? TRUE : FALSE, new ExprNode.Ge(left, right));
    }

    /** {@code !=} MUST equal {@code !(==)} in every case (§6.1 lines 887-888), so both are asked together. */
    private void expectEquality(boolean equal, ExprNode left, ExprNode right) {
        expect(equal ? TRUE : FALSE, new ExprNode.Eq(left, right));
        expect(equal ? FALSE : TRUE, new ExprNode.Ne(left, right));
    }

    /**
     * ±Inf and NaN are made by arithmetic (§4.3.2 lines 388-389) or come from a field (§7.1 lines 1069-1070),
     * never from a literal: a non-finite {@code LIT_DOUBLE} is rejected at decode (Appendix B §B.5 item 5).
     */
    private static ExprNode positiveInfinity() {
        return div(d(1.0), d(0.0));
    }

    private static ExprNode negativeInfinity() {
        return div(d(-1.0), d(0.0));
    }

    private static ExprNode notANumber() {
        return div(d(0.0), d(0.0));
    }

    private static ExprNode bytes(int... octets) {
        byte[] value = new byte[octets.length];
        for (int k = 0; k < octets.length; k++) value[k] = (byte) octets[k];
        return new ExprNode.LitBytes(value);
    }

    private static ExprNode in(ExprNode needle, ExprNode... elements) {
        return new ExprNode.In(needle, new ExprNode.InListOperand.LiteralList(list(elements)));
    }

    private static ExprNode inField(ExprNode needle, String field) {
        return new ExprNode.In(needle, new ExprNode.InListOperand.FieldList(f(field)));
    }

    // ======================================================================
    // Comparison of a double with an int, the double on the left (§4.3.3, §6.1, §6.2)
    // ======================================================================

    /**
     * §4.3.3 (lines 403-407): comparison is defined between {@code int} and {@code double} "in either order"
     * and MUST compare exact mathematical values, never by converting the int to binary64. Lines 414-415 give
     * the two cases with the int on the left; these are the same values with the double on the left. 2^53 + 1
     * has no binary64 image, and 2^63 - 1 converts to 2^63.
     */
    @Test
    void doubleAgainstInt_orderingComparesExactValues() {
        expectOrdering(d(9007199254740992.0), i(9007199254740993L), true, true, false, false);
        expectOrdering(d(-9007199254740992.0), i(-9007199254740993L), false, false, true, true);
        expectOrdering(d(9223372036854775808.0), i(Long.MAX_VALUE), false, false, true, true);
        // -2^63 is exactly an int: equal, so neither side is smaller.
        expectOrdering(d(-9223372036854775808.0), i(Long.MIN_VALUE), false, true, false, true);
    }

    /**
     * §6.2 (lines 892-893) with §4.3.3 (lines 403-404, "in either order"): {@code double < int} asks whether the
     * DOUBLE is the smaller. Every value here has an exact binary64 image, so only the operand order is in
     * question. Two rows rest on more than the order rule:
     * <ul>
     * <li>{@code -0.0} against {@code 0}: §4.3.3's exact-value rule (lines 403-407). The exact mathematical value
     *     of {@code -0.0} is 0, so the two are equal and zero's sign orders nothing;</li>
     * <li>+Inf and -Inf against an int: "exact mathematical value" does not define an infinity, so these rows
     *     rest on §4.3.3's note (lines 409-411) that "the property is normative": beyond the int64 range the int
     *     is the smaller or the larger.</li>
     * </ul>
     */
    @Test
    void doubleAgainstInt_orderingKeepsTheOperandOrder() {
        expectOrdering(d(1.5), i(2), true, true, false, false);
        expectOrdering(d(2.5), i(2), false, false, true, true);
        expectOrdering(d(2.0), i(2), false, true, false, true);
        expectOrdering(d(-0.0), i(0), false, true, false, true);
        expectOrdering(positiveInfinity(), i(Long.MAX_VALUE), false, false, true, true);
        expectOrdering(negativeInfinity(), i(Long.MIN_VALUE), true, true, false, false);
    }

    /**
     * §4.3.3 (lines 403-407) and §6.1 (lines 881-883): {@code ==} and {@code !=} between a double and an int,
     * in either order, by exact mathematical value.
     */
    @Test
    void doubleAgainstInt_equalityComparesExactValues() {
        expectEquality(false, d(9007199254740992.0), i(9007199254740993L));
        expectEquality(false, d(9223372036854775808.0), i(Long.MAX_VALUE));
        expectEquality(true, d(-9223372036854775808.0), i(Long.MIN_VALUE));
        expectEquality(true, d(1000000.0), i(1000000));
        expectEquality(false, d(3.5), i(3));
        expectEquality(true, d(-0.0), i(0));
    }

    // ======================================================================
    // Ordering (§6.2)
    // ======================================================================

    /** §6.2 (lines 895-896): {@code bool} ordering is {@code TYPE_MISMATCH}, a stated divergence from CEL. */
    @Test
    void boolOperands_haveNoOrdering() {
        for (BiFunction<ExprNode, ExprNode, ExprNode> op : ORDERING) {
            expect(error(TYPE_MISMATCH), op.apply(b(false), b(true)));
            expect(error(TYPE_MISMATCH), op.apply(b(true), b(false)));
            expect(error(TYPE_MISMATCH), op.apply(b(true), b(true)));
            expect(error(TYPE_MISMATCH), op.apply(f("aBool"), b(false)), ONE_OF_EACH_TYPE);
        }
    }

    /**
     * §6.2 (line 892) over the whole of {@code int} (§4.1 line 300, -2^63 to 2^63 - 1). The difference of two
     * ints can lie outside that range, so its sign does not order them at the extremes.
     */
    @Test
    void intOrdering_holdsAtTheExtremesOfInt64() {
        expectOrdering(i(Long.MIN_VALUE), i(1), true, true, false, false);
        expectOrdering(i(Long.MAX_VALUE), i(-1), false, false, true, true);
        expectOrdering(i(Long.MIN_VALUE), i(Long.MAX_VALUE), true, true, false, false);
        expectOrdering(i(Long.MAX_VALUE), i(Long.MIN_VALUE), false, false, true, true);
        expectOrdering(i(Long.MIN_VALUE), i(Long.MIN_VALUE), false, true, false, true);
    }

    // ======================================================================
    // Arithmetic (§4.3.2, §6.3)
    // ======================================================================

    /**
     * §4.3.2 (lines 394-395): {@code %} is not defined for {@code double}; {@code double % double} is
     * {@code TYPE_MISMATCH}. §11.1's MOD row (line 1662) says the same: int with int only. Not a NaN, and not
     * {@code DIVISION_BY_ZERO} for a zero divisor.
     */
    @Test
    void remainderOfTwoDoubles_isATypeMismatch() {
        expect(error(TYPE_MISMATCH), new ExprNode.Mod(d(5.5), d(2.0)));
        expect(error(TYPE_MISMATCH), new ExprNode.Mod(d(6.0), d(3.0)));
        expect(error(TYPE_MISMATCH), new ExprNode.Mod(d(1.0), d(0.0)));
        expect(error(TYPE_MISMATCH), new ExprNode.Mod(f("aDouble"), f("aDouble")), ONE_OF_EACH_TYPE);
    }

    /**
     * §4.3.2 (lines 397-399) and §6.3 (line 901): there is no implicit conversion in arithmetic; an int with a
     * double is {@code TYPE_MISMATCH}, in either order, for every arithmetic operator.
     */
    @Test
    void arithmeticOnAnIntAndADouble_isATypeMismatch() {
        for (BiFunction<ExprNode, ExprNode, ExprNode> op : ARITHMETIC) {
            expect(error(TYPE_MISMATCH), op.apply(i(6), d(3.0)));
            expect(error(TYPE_MISMATCH), op.apply(d(6.0), i(3)));
            expect(error(TYPE_MISMATCH), op.apply(f("anInt"), f("aDouble")), ONE_OF_EACH_TYPE);
            expect(error(TYPE_MISMATCH), op.apply(f("aDouble"), f("anInt")), ONE_OF_EACH_TYPE);
        }
    }

    /**
     * §6.3 (lines 900-901) and §11.1's NEG row (line 1656): unary minus is defined for {@code int} and
     * {@code double} only, so any other operand has a type outside the operator's definition (§9.2 line 1308).
     */
    @Test
    void unaryMinusOnANonNumericOperand_isATypeMismatch() {
        expect(EvalOutcome.of(new CelValue.IntV(-3)), new ExprNode.Neg(f("anInt")), ONE_OF_EACH_TYPE);
        expect(EvalOutcome.of(new CelValue.DoubleV(-0.5)), new ExprNode.Neg(f("aDouble")), ONE_OF_EACH_TYPE);
        expect(error(TYPE_MISMATCH), new ExprNode.Neg(b(true)));
        expect(error(TYPE_MISMATCH), new ExprNode.Neg(s("a")));
        expect(error(TYPE_MISMATCH), new ExprNode.Neg(bytes(1)));
        expect(error(TYPE_MISMATCH), new ExprNode.Neg(new ExprNode.LitNull()));
        for (Map.Entry<CelType, ExprNode> field : FIELD_OF_TYPE.entrySet()) {
            if (field.getKey() == CelType.INT || field.getKey() == CelType.DOUBLE) continue;
            expect(error(TYPE_MISMATCH), new ExprNode.Neg(field.getValue()), ONE_OF_EACH_TYPE);
        }
    }

    // ======================================================================
    // && and || with a non-bool operand (§6.4)
    // ======================================================================

    /** Values that are not a {@code bool}; 0, 1 and "true" are here because other languages read them as one. */
    private static List<ExprNode> nonBools() {
        return List.of(i(0), i(1), d(0.0), s("true"), new ExprNode.LitNull(), f("anInt"), f("aList"));
    }

    /**
     * §6.4 (lines 912-914): each operand's result is "a bool or an error; a non-bool value is first replaced by
     * TYPE_MISMATCH at its own position"; then the {@code &&} matrix (lines 916-920) applies, with the left
     * error reported when both are errors (lines 930-931). One row per cell the non-bool can occupy.
     */
    @Test
    void and_aNonBoolOperandIsATypeMismatchAtItsOwnPosition() {
        for (ExprNode x : nonBools()) {
            expect(error(TYPE_MISMATCH), new ExprNode.And(x, b(true)), ONE_OF_EACH_TYPE);
            expect(FALSE, new ExprNode.And(x, b(false)), ONE_OF_EACH_TYPE);
            expect(error(TYPE_MISMATCH), new ExprNode.And(x, divByZero()), ONE_OF_EACH_TYPE);
            expect(error(TYPE_MISMATCH), new ExprNode.And(b(true), x), ONE_OF_EACH_TYPE);
            expect(FALSE, new ExprNode.And(b(false), x), ONE_OF_EACH_TYPE);
            expect(error(DIVISION_BY_ZERO), new ExprNode.And(divByZero(), x), ONE_OF_EACH_TYPE);
            expect(error(TYPE_MISMATCH), new ExprNode.And(x, x), ONE_OF_EACH_TYPE);
        }
    }

    /** As the test above, for the {@code ||} matrix (§6.4 lines 922-926). */
    @Test
    void or_aNonBoolOperandIsATypeMismatchAtItsOwnPosition() {
        for (ExprNode x : nonBools()) {
            expect(TRUE, new ExprNode.Or(x, b(true)), ONE_OF_EACH_TYPE);
            expect(error(TYPE_MISMATCH), new ExprNode.Or(x, b(false)), ONE_OF_EACH_TYPE);
            expect(error(TYPE_MISMATCH), new ExprNode.Or(x, divByZero()), ONE_OF_EACH_TYPE);
            expect(TRUE, new ExprNode.Or(b(true), x), ONE_OF_EACH_TYPE);
            expect(error(TYPE_MISMATCH), new ExprNode.Or(b(false), x), ONE_OF_EACH_TYPE);
            expect(error(DIVISION_BY_ZERO), new ExprNode.Or(divByZero(), x), ONE_OF_EACH_TYPE);
            expect(error(TYPE_MISMATCH), new ExprNode.Or(x, x), ONE_OF_EACH_TYPE);
        }
    }

    // ======================================================================
    // Strict constructs (§9.3): the first error is the result
    // ======================================================================

    /**
     * Every two-argument registry function except {@code contains}, whose second part is a literal (class
     * comment), grouped by argument type: the groups share their rows in the outcome method and in the
     * implementation method below.
     */
    private static final Name[] TWO_INT_FUNCTIONS = {Name.MIN_INT, Name.MAX_INT};
    private static final Name[] TWO_DOUBLE_FUNCTIONS = {Name.MIN_DOUBLE, Name.MAX_DOUBLE, Name.ATAN2};
    private static final Name[] TWO_STRING_FUNCTIONS = {Name.STARTS_WITH, Name.ENDS_WITH};

    /**
     * The provider-less evaluator's outcome for {@code expression} over the empty candidate. For the
     * {@code implementation_} methods only (field {@code bare}).
     */
    private void expectWithoutProvider(EvalOutcome expected, ExprNode expression) {
        assertEquals(expected, bare.evaluate(expression, EMPTY), () -> String.valueOf(expression));
    }

    /** The instrument's control: {@code expression} does reach its {@code sin(1.0)}, and that does throw. */
    private void expectSinReached(ExprNode expression) {
        assertThrows(IllegalStateException.class, () -> bare.evaluate(expression, EMPTY),
                () -> String.valueOf(expression));
    }

    /**
     * §9.3 (lines 1325-1328): a function call is a strict construct, which "yields the first
     * (leftmost-innermost) error among its parts". The outcome only, on the evaluator with its provider and with
     * no instrument, so that every row can fail on its own. Each row is well typed, with an error in both
     * arguments: the first argument's error is the result, whichever of the two errors is the first argument's.
     * Whether the second argument is evaluated is not asked here
     * ({@code implementation_twoArgumentCall_doesNotEvaluateTheSecondAfterAnError}).
     */
    @Test
    void twoArgumentCall_yieldsItsFirstArgumentsError() {
        ExprNode overflow = new ExprNode.Add(i(Long.MAX_VALUE), i(1));
        for (Name fn : TWO_INT_FUNCTIONS) {
            expect(error(DIVISION_BY_ZERO), call(fn, divByZero(), overflow));
            expect(error(OVERFLOW), call(fn, overflow, divByZero()));
        }

        ExprNode doubleOfDivByZero = call(Name.DOUBLE_OF_INT, divByZero());
        ExprNode sqrtOfMinusOne = call(Name.SQRT, d(-1.0));
        for (Name fn : TWO_DOUBLE_FUNCTIONS) {
            expect(error(DIVISION_BY_ZERO), call(fn, doubleOfDivByZero, sqrtOfMinusOne));
            expect(error(DOMAIN), call(fn, sqrtOfMinusOne, doubleOfDivByZero));
        }

        ExprNode stringOfDivByZero = new ExprNode.Cond(new ExprNode.Gt(divByZero(), i(0)), s("a"), s("b"));
        for (Name fn : TWO_STRING_FUNCTIONS) {
            expect(error(ABSENT_FIELD), call(fn, f("missing"), stringOfDivByZero));
            expect(error(DIVISION_BY_ZERO), call(fn, stringOfDivByZero, f("missing")));
        }
    }

    /**
     * IMPLEMENTATION CHECK. An implementation property of the JGDMS evaluators, not required by STD-011 (ruling of
     * the STD-011 owner Chisel, 2026-11-29, operator agreed; §9.3 against §6.9): the standard's "does not evaluate further parts" (§9.3 lines
     * 1327-1328) describes how an evaluator may work. Evaluation is pure and total, the cost bound charges every
     * child, and only the leftmost error is pinned, so no outcome of a conformant evaluator depends on it. Not a
     * conformance vector; never to be exported to conformance/vectors/eval.json.
     * <p>
     * The instrument is the evaluator without a provider ({@code bare}). For every function of the outcome method:
     * the control, a well-typed call that does reach {@code sin(1.0)} and throws; then a first argument that
     * errors, with a second that would throw if it were evaluated.
     */
    @Tag("implementation")
    @Test
    void implementation_twoArgumentCall_doesNotEvaluateTheSecondAfterAnError() {
        ExprNode intThatReachesSin = call(Name.INT_OF_DOUBLE, sinOfOne());
        for (Name fn : TWO_INT_FUNCTIONS) {
            expectSinReached(call(fn, i(1), intThatReachesSin));
            expectWithoutProvider(error(DIVISION_BY_ZERO), call(fn, divByZero(), intThatReachesSin));
        }

        ExprNode doubleOfDivByZero = call(Name.DOUBLE_OF_INT, divByZero());
        for (Name fn : TWO_DOUBLE_FUNCTIONS) {
            expectSinReached(call(fn, d(1.0), sinOfOne()));
            expectWithoutProvider(error(DIVISION_BY_ZERO), call(fn, doubleOfDivByZero, sinOfOne()));
        }

        ExprNode stringThatReachesSin = new ExprNode.Cond(new ExprNode.Gt(sinOfOne(), d(0.0)), s("a"), s("b"));
        for (Name fn : TWO_STRING_FUNCTIONS) {
            expectSinReached(call(fn, s("abc"), stringThatReachesSin));
            expectWithoutProvider(error(ABSENT_FIELD), call(fn, f("missing"), stringThatReachesSin));
        }
    }

    /**
     * §9.3 (lines 1325-1328): a list literal is a strict construct too; the outcome only, as for a call: with an
     * error in both elements, the first element's error is the result. An error in a later element, after
     * an element that is a value, is still the result (the first error, not only an error in element 0).
     */
    @Test
    void listLiteral_yieldsItsFirstElementsError() {
        ExprNode overflow = new ExprNode.Add(i(Long.MAX_VALUE), i(1));
        expect(error(DIVISION_BY_ZERO), list(divByZero(), overflow));
        expect(error(OVERFLOW), list(overflow, divByZero()));
        expect(error(DIVISION_BY_ZERO), list(i(1), divByZero(), i(2)));
    }

    /**
     * IMPLEMENTATION CHECK. An implementation property of the JGDMS evaluators, not required by STD-011 (ruling of
     * the STD-011 owner Chisel, 2026-11-29, operator agreed; §9.3 against §6.9); see the call's method above. Not a conformance vector; never to be
     * exported to conformance/vectors/eval.json. The control first, then an element that errors, first and then in
     * the middle, with a later element that would throw if it were evaluated.
     */
    @Tag("implementation")
    @Test
    void implementation_listLiteral_doesNotEvaluateLaterElementsAfterAnError() {
        ExprNode intThatReachesSin = call(Name.INT_OF_DOUBLE, sinOfOne());
        expectSinReached(list(i(1), intThatReachesSin));
        expectWithoutProvider(error(DIVISION_BY_ZERO), list(divByZero(), intThatReachesSin));
        expectWithoutProvider(error(DIVISION_BY_ZERO), list(i(1), divByZero(), intThatReachesSin));
    }

    // ======================================================================
    // Membership (§6.5)
    // ======================================================================

    /**
     * §6.5 (lines 949-957) under §6.1 equality: a needle equal to no element is not a member. String equality
     * is code-point-sequence equality (§4.4 line 451) and bytes equality is octet-sequence equality (§4.5
     * line 469), so two different strings, or two different octet sequences, are never equal.
     */
    @Test
    void in_aStringOrBytesNeedleEqualToNoElement_isNotAMember() {
        expect(FALSE, in(s("x"), s("a"), s("b")));
        expect(FALSE, in(s("ab"), s("a"), s("b"), s("abc")));
        expect(TRUE, in(s("b"), s("a"), s("b")));
        expect(FALSE, in(bytes(1), bytes(2), bytes(3)));
        expect(FALSE, in(bytes(1, 2), bytes(1), bytes(2), bytes(1, 2, 3)));
        expect(TRUE, in(bytes(3), bytes(2), bytes(3)));
        expect(FALSE, inField(s("x"), "names"), ONE_OF_EACH_TYPE);
        expect(TRUE, inField(s("b"), "names"), ONE_OF_EACH_TYPE);
    }

    /**
     * §6.5 (line 959): "If x itself evaluates to an error, the result is that error", whatever the list operand
     * would have given: an absent field, a field that is not a list, an element that errors.
     * <p>
     * The first row is the control for the other half: the needle is fine and the list operand is an error, so
     * the result is the list operand's own error. §6.5, as amended at b07999a0f (branch
     * docs/std011-freeze-tidy-2026-11-29), pins it: "Otherwise, if {@code L} evaluates to an error (for example
     * {@code ABSENT_FIELD} for a list field the candidate does not declare, §4.6), the result is {@code L}'s
     * error". At trunk 66ab63b67 that outcome was not stated in §6.5 (review finding F3).
     */
    @Test
    void in_aNeedleErrorIsTheResult_whateverTheListOperandWouldGive() {
        expect(error(ABSENT_FIELD), inField(i(1), "missing"), ONE_OF_EACH_TYPE);
        expect(error(DIVISION_BY_ZERO), inField(divByZero(), "missing"), ONE_OF_EACH_TYPE);
        expect(error(TYPE_MISMATCH), inField(i(1), "anInt"), ONE_OF_EACH_TYPE);
        expect(error(DIVISION_BY_ZERO), inField(divByZero(), "anInt"), ONE_OF_EACH_TYPE);
        expect(error(OVERFLOW), in(i(1), new ExprNode.Add(i(Long.MAX_VALUE), i(1))));
        expect(error(DIVISION_BY_ZERO), in(divByZero(), new ExprNode.Add(i(Long.MAX_VALUE), i(1))));
    }

    // ======================================================================
    // Platform functions (§6.6, §7)
    // ======================================================================

    /**
     * §7.1 (lines 1066-1068) and §7.2 row 9 (line 1091): {@code sqrt} is finite-only, so a NaN or ±Inf argument
     * is {@code DOMAIN}. +Inf and NaN are not below zero: the {@code x < 0} rule of the same row does not
     * cover them.
     */
    @Test
    void sqrtOfANonFiniteArgument_isADomainError() {
        expect(error(DOMAIN), call(Name.SQRT, positiveInfinity()));
        expect(error(DOMAIN), call(Name.SQRT, negativeInfinity()));
        expect(error(DOMAIN), call(Name.SQRT, notANumber()));
        expect(error(DOMAIN), call(Name.SQRT, f("positiveInfinity")), ONE_OF_EACH_TYPE);
        expect(error(DOMAIN), call(Name.SQRT, f("negativeInfinity")), ONE_OF_EACH_TYPE);
        expect(error(DOMAIN), call(Name.SQRT, f("notANumber")), ONE_OF_EACH_TYPE);
    }

    /**
     * §6.6 (lines 963-968): three different questions about one string. "bcd" is inside "abcde" and is neither
     * its start nor its end; "ace" is a subsequence that is not contiguous; the empty string and the whole
     * string satisfy all three.
     */
    @Test
    void startsWithEndsWithAndContains_answerDifferentQuestions() {
        ExprNode text = s("abcde");
        expect(TRUE, call(Name.STARTS_WITH, text, s("abc")));
        expect(FALSE, call(Name.STARTS_WITH, text, s("bcd")));
        expect(FALSE, call(Name.STARTS_WITH, text, s("cde")));
        expect(FALSE, call(Name.ENDS_WITH, text, s("abc")));
        expect(FALSE, call(Name.ENDS_WITH, text, s("bcd")));
        expect(TRUE, call(Name.ENDS_WITH, text, s("cde")));
        expect(TRUE, call(Name.CONTAINS, text, s("abc")));
        expect(TRUE, call(Name.CONTAINS, text, s("bcd")));
        expect(TRUE, call(Name.CONTAINS, text, s("cde")));
        expect(FALSE, call(Name.CONTAINS, text, s("ace")));
        for (Name fn : new Name[] {Name.STARTS_WITH, Name.ENDS_WITH, Name.CONTAINS}) {
            expect(TRUE, call(fn, text, s("")));
            expect(TRUE, call(fn, text, s("abcde")));
            expect(FALSE, call(fn, text, s("abcdef")));
        }
    }

    /**
     * One registry function: its wire id and signature. Written out from §7.2 (lines 1083-1097) and Appendix B
     * §B.8.3 (that appendix's lines 986-1009, one id per name and operand-type signature), and NOT read from
     * {@code FunctionRegistry}: a table read from the code under test agrees with it whatever it says.
     */
    private record Signature(int id, String text, CelType result, CelType... parameters) {}

    private static final int CONTAINS_ID = 22;

    private static final List<Signature> SIGNATURES = List.of(
            new Signature(1, "size(string)", CelType.INT, CelType.STRING),
            new Signature(2, "size(bytes)", CelType.INT, CelType.BYTES),
            new Signature(3, "size(list)", CelType.INT, CelType.LIST),
            new Signature(4, "int(double)", CelType.INT, CelType.DOUBLE),
            new Signature(5, "double(int)", CelType.DOUBLE, CelType.INT),
            new Signature(6, "abs(int)", CelType.INT, CelType.INT),
            new Signature(7, "abs(double)", CelType.DOUBLE, CelType.DOUBLE),
            new Signature(8, "min(int, int)", CelType.INT, CelType.INT, CelType.INT),
            new Signature(9, "min(double, double)", CelType.DOUBLE, CelType.DOUBLE, CelType.DOUBLE),
            new Signature(10, "max(int, int)", CelType.INT, CelType.INT, CelType.INT),
            new Signature(11, "max(double, double)", CelType.DOUBLE, CelType.DOUBLE, CelType.DOUBLE),
            new Signature(12, "sqrt(double)", CelType.DOUBLE, CelType.DOUBLE),
            new Signature(13, "radians(double)", CelType.DOUBLE, CelType.DOUBLE),
            new Signature(14, "degrees(double)", CelType.DOUBLE, CelType.DOUBLE),
            new Signature(15, "sin(double)", CelType.DOUBLE, CelType.DOUBLE),
            new Signature(16, "cos(double)", CelType.DOUBLE, CelType.DOUBLE),
            new Signature(17, "tan(double)", CelType.DOUBLE, CelType.DOUBLE),
            new Signature(18, "asin(double)", CelType.DOUBLE, CelType.DOUBLE),
            new Signature(19, "acos(double)", CelType.DOUBLE, CelType.DOUBLE),
            new Signature(20, "atan(double)", CelType.DOUBLE, CelType.DOUBLE),
            new Signature(21, "atan2(double, double)", CelType.DOUBLE, CelType.DOUBLE, CelType.DOUBLE),
            new Signature(CONTAINS_ID, "contains(string, string)", CelType.BOOL, CelType.STRING, CelType.STRING),
            new Signature(23, "startsWith(string, string)", CelType.BOOL, CelType.STRING, CelType.STRING),
            new Signature(24, "endsWith(string, string)", CelType.BOOL, CelType.STRING, CelType.STRING));

    /**
     * §9.2 (line 1308): {@code TYPE_MISMATCH} when "an operand/argument/receiver has a type outside the
     * operator's or function's definition"; §6.6 (line 970) repeats it for the string methods, and §4.6
     * (lines 493-494) for {@code null}. The check is dynamic, always (§11.2 lines 1707-1708, §12.4 lines
     * 1863-1868). Every function, every argument position, every other type, the other argument well typed.
     * <p>
     * First, per function, the well-typed call gives a value of the signature's result type: otherwise a
     * {@code TYPE_MISMATCH} below could come from the argument that was meant to be right.
     */
    @Test
    void everyRegistryFunction_rejectsAnArgumentOfATypeOutsideItsSignature() {
        for (Signature fn : SIGNATURES) {
            ExprNode[] wellTyped = new ExprNode[fn.parameters().length];
            for (int p = 0; p < wellTyped.length; p++) wellTyped[p] = FIELD_OF_TYPE.get(fn.parameters()[p]);
            // contains: the needle is a string literal in every well-formed expression (§6.6 line 971).
            if (fn.id() == CONTAINS_ID) wellTyped[1] = s("b");

            EvalOutcome.Value control = assertInstanceOf(EvalOutcome.Value.class,
                    provided.evaluate(new ExprNode.Call(fn.id(), List.of(wellTyped)), ONE_OF_EACH_TYPE), fn.text());
            assertEquals(fn.result(), control.value().type(), fn.text());

            for (int p = 0; p < wellTyped.length; p++) {
                if (fn.id() == CONTAINS_ID && p == 1) continue;
                for (Map.Entry<CelType, ExprNode> other : FIELD_OF_TYPE.entrySet()) {
                    if (other.getKey() == fn.parameters()[p]) continue;
                    ExprNode[] arguments = wellTyped.clone();
                    arguments[p] = other.getValue();
                    String label = new StringBuilder(fn.text()).append(", argument ").append(p + 1)
                            .append(" given a ").append(other.getKey()).toString();
                    assertEquals(error(TYPE_MISMATCH),
                            provided.evaluate(new ExprNode.Call(fn.id(), List.of(arguments)), ONE_OF_EACH_TYPE), label);
                }
            }
        }
    }
}
