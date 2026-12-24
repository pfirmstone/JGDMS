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

import au.net.zeus.jgdms.cel.CelError;
import au.net.zeus.jgdms.cel.CelType;
import au.net.zeus.jgdms.cel.CelValue;
import au.net.zeus.jgdms.cel.EvalOutcome;
import au.net.zeus.jgdms.cel.ast.ExprNode;
import au.net.zeus.jgdms.cel.math.MathProvider;
import au.net.zeus.jgdms.cel.testsupport.FakeCandidateProjection;
import au.net.zeus.jgdms.cel.wire.FunctionRegistry.Name;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static au.net.zeus.jgdms.cel.eval.Ast.b;
import static au.net.zeus.jgdms.cel.eval.Ast.call;
import static au.net.zeus.jgdms.cel.eval.Ast.d;
import static au.net.zeus.jgdms.cel.eval.Ast.divByZero;
import static au.net.zeus.jgdms.cel.eval.Ast.f;
import static au.net.zeus.jgdms.cel.eval.Ast.i;
import static au.net.zeus.jgdms.cel.eval.Ast.list;
import static au.net.zeus.jgdms.cel.eval.Ast.q;
import static au.net.zeus.jgdms.cel.eval.Ast.s;
import static au.net.zeus.jgdms.cel.eval.Ast.sinOfOne;
import static au.net.zeus.jgdms.cel.testsupport.Msg.msg;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The paths D-354 and D-355 (2026-12-23) did not have a test for, written by the blind review of that
 * change: every node kind against an undecodable root, a Session carried across an undecodable record, and
 * a {@code list<double>} field reaching the result through a memo slot, a nested object and a qualified
 * reference. Each test runs the walker and the compiled evaluator with sharing on and off, because the two
 * fixes are separate lines in separate classes and the memo exists only with sharing on.
 * <p>
 * Runtime tier: fast (no I/O, a few dozen evaluations).
 */
class UndecodableAndListNaNPathsTest {

    /** One way of evaluating; a new compiled Session per call unless a test keeps one itself. */
    private interface Way {
        EvalOutcome evaluate(ExprNode node, CandidateProjection candidate);
    }

    private static Map<String, Way> ways() {
        Map<String, Way> ways = new LinkedHashMap<>();
        ways.put("walker", (node, candidate) -> new Evaluator(MathProvider.none()).evaluate(node, candidate));
        ways.put("compiled, sharing on", (node, candidate) ->
                CompiledExpression.compile(node, MathProvider.none(), true).newSession().evaluate(candidate));
        ways.put("compiled, sharing off", (node, candidate) ->
                CompiledExpression.compile(node, MathProvider.none(), false).newSession().evaluate(candidate));
        return ways;
    }

    /**
     * An undecodable root that fails the test if the evaluator asks it anything but {@code isUndecodable()}
     * ({@code CandidateProjection}: "every method below MUST NOT be called"), and counts how often it is asked.
     */
    private static final class StrictUndecodable implements CandidateProjection {
        int asked;

        @Override
        public boolean isUndecodable() {
            asked++;
            return true;
        }

        @Override
        public List<String> namespaceChain() {
            throw new AssertionError("namespaceChain() called on an undecodable candidate");
        }

        @Override
        public boolean declaresField(String className, String fieldName) {
            throw new AssertionError("declaresField() called on an undecodable candidate");
        }

        @Override
        public CelValue fieldValue(String className, String fieldName) {
            throw new AssertionError("fieldValue() called on an undecodable candidate");
        }
    }

    private static ExprNode.FieldRef path(String... names) {
        List<ExprNode.SelectorStep> steps = new ArrayList<>();
        for (String name : names) steps.add(new ExprNode.SelectorStep.Unqual(name));
        return new ExprNode.FieldRef(steps);
    }

    // ---------------------------------------------------------------- D-355

    /**
     * STD-011 §8.1 item 2, "for the whole evaluation": every node kind, including the ones that used to give
     * a different error ({@code 1/0}) or throw ({@code sin(1.0)} with no provider), is CANDIDATE_UNDECODABLE,
     * and the projection is asked {@code isUndecodable()} exactly once by every evaluator (the differential
     * test requires the walker's and the compiled call traces to be equal).
     */
    @Test
    void undecodableRoot_everyNodeKindIsCandidateUndecodable_andOnlyIsUndecodableIsAsked() {
        ExprNode fieldAboveZero = new ExprNode.Gt(f("x"), i(0));
        ExprNode[] shapes = {
            b(true), i(1), d(1.5), s("a"), new ExprNode.LitBytes(new byte[] {1}), new ExprNode.LitNull(),
            list(i(1), i(2)),
            f("x"), q("C", "x"), path("o", "x"),
            new ExprNode.Has(f("x")), new ExprNode.Has(path("o", "x")),
            new ExprNode.Not(b(false)), new ExprNode.Neg(i(1)),
            new ExprNode.And(b(false), fieldAboveZero), new ExprNode.Or(b(true), fieldAboveZero),
            new ExprNode.Eq(i(1), i(1)), new ExprNode.Ne(i(1), i(2)),
            new ExprNode.Lt(i(1), i(2)), new ExprNode.Le(i(1), i(2)),
            new ExprNode.Gt(i(2), i(1)), new ExprNode.Ge(i(2), i(1)),
            new ExprNode.Add(i(1), i(2)), new ExprNode.Sub(i(1), i(2)), new ExprNode.Mul(i(1), i(2)),
            divByZero(), new ExprNode.Mod(i(1), i(0)),
            new ExprNode.In(i(1), new ExprNode.InListOperand.LiteralList(list(i(1)))),
            new ExprNode.In(i(1), new ExprNode.InListOperand.FieldList(f("l"))),
            new ExprNode.Cond(b(true), i(1), f("x")),
            call(Name.SIZE_STRING, s("abc")),
            sinOfOne(),
            new ExprNode.Call(99, List.of())
        };
        for (Map.Entry<String, Way> way : ways().entrySet()) {
            for (ExprNode shape : shapes) {
                StrictUndecodable candidate = new StrictUndecodable();
                EvalOutcome outcome = way.getValue().evaluate(shape, candidate);
                String where = msg(way.getKey(), ": ", shape);
                EvalOutcome.Error error = assertInstanceOf(EvalOutcome.Error.class, outcome, where);
                assertEquals(CelError.CANDIDATE_UNDECODABLE, error.code(), where);
                assertEquals(1, candidate.asked, msg("isUndecodable() calls, ", where));
            }
        }
    }

    /**
     * The compiled entry check returns before the Session's epoch advances. A Session that has memoised a
     * value, then sees an undecodable record, must give the next decodable record its own value, not the
     * memoised one (STD-011 §9.6).
     */
    @Test
    void compiledSession_carriedAcrossAnUndecodableRecord_givesEachRecordItsOwnValue() {
        ExprNode sum = new ExprNode.Add(f("i"), f("i")); // f("i") has two in-edges: a memo slot with sharing on
        CandidateProjection one = FakeCandidateProjection.builder().field("C", "i", new CelValue.IntV(1)).build();
        CandidateProjection five = FakeCandidateProjection.builder().field("C", "i", new CelValue.IntV(5)).build();
        for (boolean share : new boolean[] {true, false}) {
            CompiledExpression.Session session =
                    CompiledExpression.compile(sum, MathProvider.none(), share).newSession();
            String where = msg("sharing ", share);
            assertEquals(EvalOutcome.of(new CelValue.IntV(2)), session.evaluate(one), where);
            assertEquals(EvalOutcome.error(CelError.CANDIDATE_UNDECODABLE),
                    session.evaluate(FakeCandidateProjection.undecodable()), where);
            assertEquals(EvalOutcome.of(new CelValue.IntV(10)), session.evaluate(five), where);
            assertEquals(EvalOutcome.error(CelError.CANDIDATE_UNDECODABLE),
                    session.evaluate(new StrictUndecodable()), where);
            assertEquals(EvalOutcome.of(new CelValue.IntV(2)), session.evaluate(one), where);
        }
    }

    // ---------------------------------------------------------------- D-354

    /** Quiet NaN with a payload, a negative quiet NaN, a signalling NaN, then the controls that must keep their bits. */
    private static final long[] INJECTED_BITS = {
        0x7FF8000000000001L, 0xFFF8000000000000L, 0x7FF0000000000001L,
        Double.doubleToRawLongBits(-0.0), Double.doubleToRawLongBits(Double.NEGATIVE_INFINITY),
        Double.doubleToRawLongBits(1.5)
    };

    private static final long[] SPEC_BITS = {
        CelValue.DoubleV.CANONICAL_NAN_BITS, CelValue.DoubleV.CANONICAL_NAN_BITS, CelValue.DoubleV.CANONICAL_NAN_BITS,
        Double.doubleToRawLongBits(-0.0), Double.doubleToRawLongBits(Double.NEGATIVE_INFINITY),
        Double.doubleToRawLongBits(1.5)
    };

    private static CelValue.ListV injectedList() {
        List<CelValue> elements = new ArrayList<>();
        for (long bits : INJECTED_BITS) elements.add(new CelValue.DoubleV(Double.longBitsToDouble(bits)));
        return new CelValue.ListV(CelType.DOUBLE, elements);
    }

    private static String hex(long[] bits) {
        StringBuilder sb = new StringBuilder();
        for (long v : bits) sb.append(String.format("0x%016X ", v));
        return sb.toString();
    }

    private static String hexOfResult(EvalOutcome outcome, String where) {
        CelValue.ListV list = assertInstanceOf(CelValue.ListV.class,
                assertInstanceOf(EvalOutcome.Value.class, outcome, where).value(), where);
        long[] bits = new long[list.elements().size()];
        for (int k = 0; k < bits.length; k++) {
            bits[k] = Double.doubleToRawLongBits(((CelValue.DoubleV) list.elements().get(k)).value());
        }
        return hex(bits);
    }

    /** The root holds {@code l}; so does the nested object {@code o}, as a separate list instance. */
    private static CandidateProjection candidateWithLists(CelValue.ListV rootList, CelValue.ListV nestedList) {
        CandidateProjection nested = FakeCandidateProjection.builder().field("N", "l", nestedList).build();
        return FakeCandidateProjection.builder()
                .field("C", "l", rootList)
                .field("C", "o", new CelValue.ObjectV(nested))
                .build();
    }

    /**
     * STD-011 §4.3.4 for the list shapes the D-354 tests do not build: a list that reaches the root through a
     * memo slot (the field is referenced three times, so with sharing on the result is a reload), after an
     * {@code in} over the same field, through a nested object's own projection, and by a qualified reference.
     * Raw bits throughout: record equality cannot see a NaN payload.
     */
    @Test
    void listDoubleField_isCanonicalThroughAMemoSlotANestedObjectAndAQualifiedReference() {
        ExprNode l = f("l");
        ExprNode sizeAboveZero = new ExprNode.Gt(call(Name.SIZE_LIST, l), i(0));
        ExprNode member = new ExprNode.In(d(1.5), new ExprNode.InListOperand.FieldList(f("l")));
        Map<String, ExprNode> shapes = new LinkedHashMap<>();
        shapes.put("size(l) > 0 ? l : l", new ExprNode.Cond(sizeAboveZero, l, l));
        shapes.put("1.5 in l ? l : [1.0]", new ExprNode.Cond(member, f("l"), list(d(1.0))));
        shapes.put("o.l", path("o", "l"));
        shapes.put("field(C, l)", q("C", "l"));
        for (Map.Entry<String, Way> way : ways().entrySet()) {
            for (Map.Entry<String, ExprNode> shape : shapes.entrySet()) {
                String where = msg(way.getKey(), ": ", shape.getKey());
                CandidateProjection candidate = candidateWithLists(injectedList(), injectedList());
                assertEquals(hex(SPEC_BITS), hexOfResult(way.getValue().evaluate(shape.getValue(), candidate), where),
                        where);
            }
        }
    }

    /** The same, with one compiled Session over two records, so the second record's result comes after a memo was valid. */
    @Test
    void listDoubleField_isCanonicalOnEveryRecordOfOneSession() {
        ExprNode l = f("l");
        ExprNode shape = new ExprNode.Cond(new ExprNode.Gt(call(Name.SIZE_LIST, l), i(0)), l, l);
        for (boolean share : new boolean[] {true, false}) {
            CompiledExpression.Session session =
                    CompiledExpression.compile(shape, MathProvider.none(), share).newSession();
            for (int record = 0; record < 3; record++) {
                String where = msg("sharing ", share, ", record ", record);
                CandidateProjection candidate = candidateWithLists(injectedList(), injectedList());
                assertEquals(hex(SPEC_BITS), hexOfResult(session.evaluate(candidate), where), where);
            }
        }
    }

    /**
     * What canonicalising must NOT do: a list with nothing to change comes back as the projection's own
     * instance (an empty list and a list of ordinary doubles), and the projection's own list is never written
     * to (it still holds the injected payloads after the evaluation that returned a canonical copy).
     */
    @Test
    void canonicalising_keepsAnUnchangedListsInstance_andNeverWritesToTheProjectionsList() {
        CelValue.ListV empty = new CelValue.ListV(CelType.DOUBLE, List.of());
        CelValue.ListV ordinary = new CelValue.ListV(CelType.DOUBLE,
                List.of(new CelValue.DoubleV(-0.0), new CelValue.DoubleV(Double.NaN), new CelValue.DoubleV(2.5)));
        for (Map.Entry<String, Way> way : ways().entrySet()) {
            for (CelValue.ListV clean : new CelValue.ListV[] {empty, ordinary}) {
                CandidateProjection candidate = candidateWithLists(clean, clean);
                assertSame(clean, assertInstanceOf(EvalOutcome.Value.class,
                        way.getValue().evaluate(f("l"), candidate)).value(), way.getKey());
            }
            CelValue.ListV injected = injectedList();
            CandidateProjection candidate = candidateWithLists(injected, injectedList());
            String where = way.getKey();
            assertEquals(hex(SPEC_BITS), hexOfResult(way.getValue().evaluate(f("l"), candidate), where), where);
            long[] after = new long[INJECTED_BITS.length];
            for (int k = 0; k < after.length; k++) {
                after[k] = Double.doubleToRawLongBits(((CelValue.DoubleV) injected.elements().get(k)).value());
            }
            assertEquals(hex(INJECTED_BITS), hex(after), msg(where, ": the projection's own list after evaluation"));
        }
    }

    // ---------------------------------------------------------------- D-354: what the result boundary rests on

    /** The list {@code l}, the same payload NaN as a scalar {@code n}, and a nested object {@code o} holding {@code l}. */
    private static CandidateProjection candidateWithListAndScalarNaN(CelValue.ListV list) {
        CandidateProjection nested = FakeCandidateProjection.builder().field("N", "l", list).build();
        return FakeCandidateProjection.builder()
                .field("C", "l", list)
                .field("C", "n", new CelValue.DoubleV(Double.longBitsToDouble(INJECTED_BITS[0])))
                .field("C", "o", new CelValue.ObjectV(nested))
                .build();
    }

    /**
     * The premise of canonicalising a list only where the result leaves (STD-011 §4.3.4: "NaN payloads are
     * never observable inside evaluation"): every construct that can be handed a list gives the same outcome
     * for a list holding NaN payloads as for the same list with canonical NaNs. The differential test cannot
     * show this: it compares the two evaluators with each other, so a payload that both read the same way
     * passes it. None of these outcomes is a double or a list, so {@code equals} is a sound comparison here.
     * A construct added later that reads a list element (indexing, list equality) belongs in this table.
     * Second review of D-354, 2026-12-23.
     */
    @Test
    void noConstructHandedAList_tellsANaNPayloadFromTheCanonicalNaN() {
        ExprNode l = f("l");
        ExprNode.InListOperand inL = new ExprNode.InListOperand.FieldList(f("l"));
        Map<String, ExprNode> shapes = new LinkedHashMap<>();
        shapes.put("NaN in l", new ExprNode.In(d(Double.NaN), inL));
        shapes.put("n in l", new ExprNode.In(f("n"), inL));
        shapes.put("1.5 in l", new ExprNode.In(d(1.5), inL));
        shapes.put("0.0 in l", new ExprNode.In(d(0.0), inL));
        shapes.put("1 in l", new ExprNode.In(i(1), inL));
        shapes.put("'a' in l", new ExprNode.In(s("a"), inL));
        shapes.put("null in l", new ExprNode.In(new ExprNode.LitNull(), inL));
        shapes.put("1.5 in o.l", new ExprNode.In(d(1.5), new ExprNode.InListOperand.FieldList(path("o", "l"))));
        shapes.put("size(l)", call(Name.SIZE_LIST, l));
        shapes.put("size(l) + size(l)", new ExprNode.Add(call(Name.SIZE_LIST, l), call(Name.SIZE_LIST, l)));
        shapes.put("has(l)", new ExprNode.Has(f("l")));
        shapes.put("l == null", new ExprNode.Eq(l, new ExprNode.LitNull()));
        shapes.put("l != null", new ExprNode.Ne(l, new ExprNode.LitNull()));
        shapes.put("l == l", new ExprNode.Eq(l, l));
        shapes.put("l != l", new ExprNode.Ne(l, l));
        shapes.put("l < l", new ExprNode.Lt(l, l));
        shapes.put("l + l", new ExprNode.Add(l, l));
        shapes.put("-l", new ExprNode.Neg(l));
        shapes.put("!l", new ExprNode.Not(l));
        shapes.put("l && true", new ExprNode.And(l, b(true)));
        shapes.put("true || l", new ExprNode.Or(b(true), l));
        shapes.put("l ? 1 : 2", new ExprNode.Cond(l, i(1), i(2)));
        shapes.put("[l]", list(l));
        shapes.put("l.x", path("l", "x"));
        shapes.put("size(string) of l", call(Name.SIZE_STRING, l));
        shapes.put("abs(l)", call(Name.ABS_DOUBLE, l));
        for (Map.Entry<String, Way> way : ways().entrySet()) {
            for (Map.Entry<String, ExprNode> shape : shapes.entrySet()) {
                String where = msg(way.getKey(), ": ", shape.getKey());
                EvalOutcome withPayloads = way.getValue().evaluate(shape.getValue(),
                        candidateWithListAndScalarNaN(injectedList()));
                CelValue.ListV canonical = injectedList().canonicalizedForResultBoundary();
                EvalOutcome withCanonical = way.getValue().evaluate(shape.getValue(),
                        candidateWithListAndScalarNaN(canonical));
                assertEquals(withCanonical, withPayloads, where);
            }
            // Controls: the table is not all errors, and the scans it compares can say true and false.
            CandidateProjection candidate = candidateWithListAndScalarNaN(injectedList());
            String where = way.getKey();
            assertEquals(EvalOutcome.of(new CelValue.BoolV(true)),
                    way.getValue().evaluate(shapes.get("1.5 in l"), candidate), where);
            assertEquals(EvalOutcome.of(new CelValue.BoolV(false)),
                    way.getValue().evaluate(shapes.get("NaN in l"), candidate), where);
            assertEquals(EvalOutcome.of(new CelValue.BoolV(false)),
                    way.getValue().evaluate(shapes.get("n in l"), candidate), where);
            assertEquals(EvalOutcome.of(new CelValue.IntV(INJECTED_BITS.length)),
                    way.getValue().evaluate(shapes.get("size(l)"), candidate), where);
        }
    }

    /**
     * A list cannot be an element of a {@code ListV}: the constructor refuses it, so the one-level
     * result-boundary scan sees every double a list holds directly (STD-011 owner's decision, Chisel,
     * 2026-12-24: a list nested in a list is refused at projection). An object element is accepted (§4.7
     * projects a collection of objects for {@code has()}). Until then this test recorded a nested list
     * leaving with its inner payload unscanned.
     */
    @Test
    void listInsideAList_isRefusedByTheConstructor_anObjectElementIsNot() {
        CelValue.ListV inner = new CelValue.ListV(CelType.DOUBLE,
                List.of(new CelValue.DoubleV(Double.longBitsToDouble(INJECTED_BITS[0]))));
        assertThrows(IllegalArgumentException.class,
                () -> new CelValue.ListV(CelType.DOUBLE, List.of(new CelValue.DoubleV(1.0), inner)));
        CelValue.ObjectV object = new CelValue.ObjectV(FakeCandidateProjection.builder().build());
        assertSame(object, new CelValue.ListV(CelType.OBJECT, List.of(object)).elements().get(0));
        // Scalars, including a mismatched scalar the tag does not describe, are still accepted.
        new CelValue.ListV(CelType.INT, List.of(new CelValue.IntV(1), new CelValue.DoubleV(2.0)));
    }

    /**
     * DECIDED BEHAVIOUR (STD-011 owner's decision, Chisel, 2026-12-24, with the operator's support): the
     * evaluator's check at a nested object is a second line with holes. Its CANDIDATE_UNDECODABLE is absorbed
     * like any other error, and a refusal one level below the object a reference ends at is not seen. The
     * projection MUST report the refusal at its root, which has neither hole, because that answer refuses the
     * whole evaluation. Making the evaluator refuse the whole evaluation instead was rejected: the outcome
     * would depend on §6.4's optional short-circuit (found by the blind review, 2026-12-24).
     */
    @Test
    void undecodableNestedObject_isRefusedOnlyWhereAReferenceEndsAtIt_andTheErrorIsAbsorbed() {
        CelValue.ObjectV refused = new CelValue.ObjectV(FakeCandidateProjection.undecodable());
        CandidateProjection candidate = FakeCandidateProjection.builder()
                .field("C", "x", new CelValue.IntV(1))
                .field("C", "o", refused)
                .field("C", "outer", new CelValue.ObjectV(
                        FakeCandidateProjection.builder().field("N", "p", refused).build()))
                .build();
        ExprNode has = new ExprNode.Has(f("o"));
        EvalOutcome undecodable = EvalOutcome.error(CelError.CANDIDATE_UNDECODABLE);
        EvalOutcome isTrue = EvalOutcome.of(new CelValue.BoolV(true));
        for (Map.Entry<String, Way> way : ways().entrySet()) {
            String where = way.getKey();
            Way e = way.getValue();
            // The check itself, all three ways, a qualified reference and a field-list operand included.
            assertEquals(undecodable, e.evaluate(has, candidate), where);
            assertEquals(undecodable, e.evaluate(q("C", "o"), candidate), where);
            assertEquals(undecodable, e.evaluate(new ExprNode.In(i(1),
                    new ExprNode.InListOperand.FieldList(f("o"))), candidate), where);
            // Absorbed: the candidate still matches.
            assertEquals(isTrue, e.evaluate(new ExprNode.Or(has, b(true)), candidate), where);
            assertEquals(isTrue, e.evaluate(new ExprNode.Or(new ExprNode.Eq(f("x"), i(1)), has), candidate), where);
            assertEquals(EvalOutcome.of(new CelValue.IntV(1)),
                    e.evaluate(new ExprNode.Cond(b(true), i(1), f("o")), candidate), where);
            assertEquals(isTrue, e.evaluate(new ExprNode.In(i(1),
                    new ExprNode.InListOperand.LiteralList(list(f("o"), i(1)))), candidate), where);
            // Not seen: the refusal is one level below the object the reference ends at.
            assertEquals(isTrue, e.evaluate(new ExprNode.Has(f("outer")), candidate), where);
            // Not seen: no reference reaches it.
            assertEquals(isTrue, e.evaluate(new ExprNode.Eq(f("x"), i(1)), candidate), where);
        }
    }
}
