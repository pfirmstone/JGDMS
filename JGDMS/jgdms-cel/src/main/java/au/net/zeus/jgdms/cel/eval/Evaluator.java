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
import au.net.zeus.jgdms.cel.ast.ExprNode.SelectorStep;
import au.net.zeus.jgdms.cel.math.CorrectlyRoundedMath;
import au.net.zeus.jgdms.cel.math.MathProvider;
import au.net.zeus.jgdms.cel.wire.FunctionRegistry;

import java.util.ArrayList;
import java.util.List;

/**
 * Tree-walking, total evaluator over the JGDMS-STD-011 AST (§6-§9). Bounded
 * and side-effect-free by construction (§3.2): every method here is either a
 * pure function of its arguments, or a read-only query against a {@link
 * CandidateProjection}.
 * <p>
 * This is the <b>reference implementation</b>: {@link CompiledExpression} must
 * reproduce its outcomes, its evaluation order and its exceptions, and the
 * differential test holds it to that. A change to a semantic rule is made here
 * and in {@code CelSemantics} first; the compiled evaluator follows, and the
 * differential test shows whether it did.
 * <p>
 * <b>Numeric implementation traps this class deliberately avoids</b> (each
 * named at its definition site in STD-011, restated here because getting any
 * one of them wrong silently breaks determinism, §9.1):
 * <ul>
 *   <li>{@code int} overflow: every checked path uses {@code Math.*Exact}
 *       or an explicit {@code Long.MIN_VALUE}/{@code -1} guard -- never a
 *       raw {@code +}/{@code -}/{@code *}/{@code /}/{@code %}/unary {@code -}
 *       on {@code long} (§4.3.1).</li>
 *   <li>{@code double} ordering/equality: implemented with primitive {@code
 *       ==}/{@code <}/{@code <=}/{@code >}/{@code >=}, never {@code
 *       Double.compare} or boxed {@code Double.equals} (§4.3.4) -- Java's
 *       primitive double operators already give exactly IEEE-754's NaN and
 *       signed-zero semantics, which is precisely why they, and not the
 *       total-order comparator, are correct here.</li>
 *   <li>{@code int}x{@code double} comparison: the exact algorithm of
 *       §4.3.3, never a lossy {@code (double) intValue} widening.</li>
 *   <li>String ordering: by Unicode code point (a lazy, {@code O(min)}
 *       lockstep {@code codePointAt} scan -- see {@link CelSemantics#compareCodePoints}),
 *       never {@code String#compareTo} (UTF-16 code-unit order) and never a
 *       full {@code codePoints().toArray()} materialisation (§4.4).</li>
 *   <li>{@code int(x: double)}: NaN/±Inf and out-of-range magnitude checked
 *       explicitly before narrowing, never a bare {@code (long) x} cast
 *       (§7.2 row 4's saturating-cast trap).</li>
 *   <li>{@code radians}/{@code degrees}: a single multiply by the pinned
 *       64-bit constant, never {@code Math.toRadians}/{@code toDegrees}
 *       (§7.3).</li>
 * </ul>
 */
public final class Evaluator {

    private final MathProvider mathProvider;

    /**
     * Per-candidate memo for {@code size(string)} code-point counts (B3 §4.4
     * lock-hold fix). {@link String#codePointCount} is inherently {@code
     * O(len)}; an admitted AST may reference {@code size(field)} for the same
     * field many times, and the {@link CandidateProjection} contract guarantees
     * a given {@code (className, fieldName)} query returns the identical value
     * (hence the identical {@code String} instance) throughout one evaluation,
     * so a mismatch-free identity memo computes each field's count at most once
     * per candidate rather than once per AST occurrence. Keyed by {@code String}
     * identity: two distinct {@code String} instances with equal content are
     * counted independently (correct -- the value is a pure function of content,
     * so the memo is referentially transparent and never changes a result).
     * <p>
     * An {@code Evaluator} is intended to be constructed per candidate
     * evaluation (the B3 confirm-window/fan-out usage does exactly this), which
     * bounds this map's lifetime and size to one candidate and keeps single-
     * threaded use; the map is not synchronised. Reusing one instance across
     * candidates stays correct but retains counts for every distinct field
     * {@code String} seen.
     */
    private final java.util.IdentityHashMap<String, Integer> sizeStringCache = new java.util.IdentityHashMap<>();

    /**
     * Test-observable count of how many times an {@code O(len)} {@code
     * codePointCount} scan was actually performed for {@code size(string)} --
     * one per distinct field {@code String}, not one per AST occurrence.
     * Package-private; not part of the public API.
     */
    private int sizeStringComputations = 0;

    int sizeStringComputationCountForTesting() {
        return sizeStringComputations;
    }

    /** An evaluator with no transcendental provider installed -- any {@code sin}/{@code cos}/... CALL throws. */
    public Evaluator() {
        this(MathProvider.none());
    }

    public Evaluator(MathProvider mathProvider) {
        if (mathProvider == null) throw new NullPointerException("mathProvider");
        this.mathProvider = mathProvider;
    }

    /**
     * Evaluates {@code node} against {@code candidate}, total: yields a
     * value or one of the closed eight errors (§9.1), never an escaping
     * exception for well-formed input -- <em>except</em> for a transcendental
     * {@code CALL} with no {@link MathProvider} installed, which is a
     * deployment/configuration failure the SOW requires to fail loudly
     * (an {@link IllegalStateException}), not to be laundered into a value
     * of the closed error set.
     */
    public EvalOutcome evaluate(ExprNode node, CandidateProjection candidate) {
        // D-355: STD-011 §8.1 item 2, "for the whole evaluation". Asked once,
        // here at the entry and not in the recursion: the compiled evaluator
        // asks once too, and the differential test requires the two call
        // traces to be identical. resolveFieldValue and evalHas still check
        // each nested projection they step into or end at.
        if (candidate.isUndecodable()) return EvalOutcome.error(CelError.CANDIDATE_UNDECODABLE);
        // D-354: a list's NaN elements are canonicalised once, here where the
        // result leaves, not where a field is loaded: no operator reads a NaN's
        // payload, and a scan per load was O(n) per field reference, which the
        // cost model does not charge (review 2026-12-23: 9.7 ms against 0.36 ms
        // for a 4,096-element field read 1,000 times).
        EvalOutcome outcome = evaluateNode(node, candidate);
        if (outcome instanceof EvalOutcome.Value v && v.value() instanceof CelValue.ListV list) {
            CelValue.ListV canonical = list.canonicalizedForResultBoundary();
            if (canonical != list) return EvalOutcome.of(canonical);
        }
        return outcome;
    }

    /** The recursion behind {@link #evaluate}; the candidate is already known to be decodable at its root. */
    private EvalOutcome evaluateNode(ExprNode node, CandidateProjection candidate) {
        EvalOutcome outcome = switch (node) {
            case ExprNode.LitBool b -> EvalOutcome.of(new CelValue.BoolV(b.value()));
            case ExprNode.LitInt i -> EvalOutcome.of(new CelValue.IntV(i.value()));
            case ExprNode.LitDouble d -> EvalOutcome.of(new CelValue.DoubleV(d.value()));
            case ExprNode.LitString s -> EvalOutcome.of(new CelValue.StringV(s.value()));
            case ExprNode.LitBytes by -> EvalOutcome.of(new CelValue.BytesV(by.value()));
            case ExprNode.LitNull ignored -> EvalOutcome.of(CelValue.NullV.INSTANCE);
            case ExprNode.ListLit l -> evalListLit(l, candidate);
            case ExprNode.FieldRef f -> resolveFieldValue(f, candidate);
            case ExprNode.Has h -> evalHas(h, candidate);
            case ExprNode.Not n -> evalNot(n, candidate);
            case ExprNode.Neg n -> evalNeg(n, candidate);
            case ExprNode.And a -> evalAnd(a, candidate);
            case ExprNode.Or o -> evalOr(o, candidate);
            case ExprNode.Eq e -> evalEquality(e.left(), e.right(), candidate, true);
            case ExprNode.Ne e -> evalEquality(e.left(), e.right(), candidate, false);
            case ExprNode.Lt c -> evalOrdering(c.left(), c.right(), candidate, OrderOp.LT);
            case ExprNode.Le c -> evalOrdering(c.left(), c.right(), candidate, OrderOp.LE);
            case ExprNode.Gt c -> evalOrdering(c.left(), c.right(), candidate, OrderOp.GT);
            case ExprNode.Ge c -> evalOrdering(c.left(), c.right(), candidate, OrderOp.GE);
            case ExprNode.Add a -> evalArith(a.left(), a.right(), candidate, ArithOp.ADD);
            case ExprNode.Sub s -> evalArith(s.left(), s.right(), candidate, ArithOp.SUB);
            case ExprNode.Mul m -> evalArith(m.left(), m.right(), candidate, ArithOp.MUL);
            case ExprNode.Div d -> evalArith(d.left(), d.right(), candidate, ArithOp.DIV);
            case ExprNode.Mod m -> evalArith(m.left(), m.right(), candidate, ArithOp.MOD);
            case ExprNode.In in -> evalIn(in, candidate);
            case ExprNode.Cond c -> evalCond(c, candidate);
            case ExprNode.Call c -> evalCall(c, candidate);
        };
        return canonicalizeDoubleResult(outcome);
    }

    /**
     * STD-011 §4.3.4's NaN-canonicalization boundary, applied at every {@code
     * evaluateNode()} return (i.e. every AST node, not merely the outermost
     * call): a {@code DoubleV} carrying any NaN bit pattern is replaced with
     * the canonical quiet NaN ({@code 0x7FF8000000000000}) before the value
     * is handed back to the caller. This is safe to do this early -- not
     * only at the transform's final result -- because NaN payload bits are
     * unobservable by any operator this evaluator implements: IEEE {@code
     * ==}/ordering treat every NaN identically regardless of payload (§4.3.4),
     * and arithmetic on a NaN operand produces a NaN result whose exact
     * payload is unspecified anyway. Canonicalizing here closes every path a
     * non-canonical NaN payload (e.g. attacker-controlled bits from a
     * candidate field) could otherwise ride out to a DER-encoded result
     * unchanged -- for a scalar. A list's elements are canonicalised once,
     * in {@link #evaluate} where the result leaves (D-354), because this
     * method sees only a top-level {@code DoubleV}.
     */
    private static EvalOutcome canonicalizeDoubleResult(EvalOutcome outcome) {
        if (outcome instanceof EvalOutcome.Value v && v.value() instanceof CelValue.DoubleV d) {
            CelValue.DoubleV canonical = d.canonicalizedForResultBoundary();
            if (canonical != d) return EvalOutcome.of(canonical);
        }
        return outcome;
    }

    // ======================================================================
    // Field resolution (§8) and has() (§6.8)
    // ======================================================================

    private record ResolvedField(String className, String fieldName, boolean ambiguous, boolean absent) {
        static ResolvedField found(String c, String f) { return new ResolvedField(c, f, false, false); }
        static final ResolvedField AMBIGUOUS = new ResolvedField(null, null, true, false);
        static final ResolvedField ABSENT = new ResolvedField(null, null, false, true);
    }

    private static ResolvedField resolveStep(SelectorStep step, CandidateProjection current) {
        if (step instanceof SelectorStep.Qual q) {
            if (current.namespaceChain().contains(q.className()) && current.declaresField(q.className(), q.fieldName())) {
                return ResolvedField.found(q.className(), q.fieldName());
            }
            return ResolvedField.ABSENT;
        } else if (step instanceof SelectorStep.Unqual u) {
            String foundClass = null;
            int count = 0;
            for (String cls : current.namespaceChain()) {
                if (current.declaresField(cls, u.name())) {
                    count++;
                    if (foundClass == null) foundClass = cls;
                }
            }
            if (count == 0) return ResolvedField.ABSENT;
            if (count >= 2) return ResolvedField.AMBIGUOUS;
            return ResolvedField.found(foundClass, u.name());
        }
        throw new IllegalStateException("unreachable SelectorStep kind");
    }

    /** Value-reference resolution (§8.2-§8.4): an absent/null intermediate is {@code ABSENT_FIELD}; the final step's null value is returned as {@code NullV}, not an error (§4.6). */
    private EvalOutcome resolveFieldValue(ExprNode.FieldRef fieldRef, CandidateProjection root) {
        if (root.isUndecodable()) return EvalOutcome.error(CelError.CANDIDATE_UNDECODABLE);
        CandidateProjection current = root;
        List<SelectorStep> steps = fieldRef.steps();
        for (int i = 0; i < steps.size(); i++) {
            if (current.isUndecodable()) return EvalOutcome.error(CelError.CANDIDATE_UNDECODABLE);
            ResolvedField rf = resolveStep(steps.get(i), current);
            if (rf.ambiguous()) return EvalOutcome.error(CelError.AMBIGUOUS_FIELD);
            if (rf.absent()) return EvalOutcome.error(CelError.ABSENT_FIELD);
            CelValue value = current.fieldValue(rf.className(), rf.fieldName());
            boolean lastStep = (i == steps.size() - 1);
            if (lastStep) {
                if (isUndecodableObject(value)) return EvalOutcome.error(CelError.CANDIDATE_UNDECODABLE);
                return EvalOutcome.of(value);
            }
            if (value instanceof CelValue.NullV) {
                return EvalOutcome.error(CelError.ABSENT_FIELD); // §8.4: absent/null intermediate -> ABSENT_FIELD
            }
            if (!(value instanceof CelValue.ObjectV ov)) {
                return EvalOutcome.error(CelError.TYPE_MISMATCH); // §8.4: non-object intermediate -> TYPE_MISMATCH
            }
            current = ov.projection();
        }
        throw new IllegalStateException("unreachable: FieldRef.steps is non-empty");
    }

    /**
     * Whether a field's final value is an object whose own projection is undecodable. RL-JGDMS-0388: a
     * codec refusal anywhere in a candidate makes the whole candidate undecodable, so such an object is
     * CANDIDATE_UNDECODABLE when it is read or tested with {@code has}, not a value and not "present".
     * A projection should already report the refusal at its root (the CandidateProjection contract).
     * For one that does not, this check covers only the object a reference or {@code has} ends at, and
     * its error can still be absorbed: {@link CandidateProjection#isUndecodable} says what is missed.
     * The compiled evaluator asks the same question at the same point, so the call traces stay identical.
     */
    static boolean isUndecodableObject(CelValue value) {
        return value instanceof CelValue.ObjectV ov && ov.projection().isUndecodable();
    }

    /** {@code has(d)} per §6.8's full table. */
    private EvalOutcome evalHas(ExprNode.Has has, CandidateProjection root) {
        if (root.isUndecodable()) return EvalOutcome.error(CelError.CANDIDATE_UNDECODABLE);
        CandidateProjection current = root;
        List<SelectorStep> steps = has.target().steps();
        for (int i = 0; i < steps.size(); i++) {
            if (current.isUndecodable()) return EvalOutcome.error(CelError.CANDIDATE_UNDECODABLE);
            ResolvedField rf = resolveStep(steps.get(i), current);
            if (rf.ambiguous()) return EvalOutcome.error(CelError.AMBIGUOUS_FIELD);
            if (rf.absent()) return EvalOutcome.of(new CelValue.BoolV(false));
            CelValue value = current.fieldValue(rf.className(), rf.fieldName());
            boolean lastStep = (i == steps.size() - 1);
            if (lastStep) {
                if (isUndecodableObject(value)) return EvalOutcome.error(CelError.CANDIDATE_UNDECODABLE);
                return EvalOutcome.of(new CelValue.BoolV(!(value instanceof CelValue.NullV)));
            }
            if (value instanceof CelValue.NullV) {
                return EvalOutcome.of(new CelValue.BoolV(false)); // intermediate null -> false
            }
            if (!(value instanceof CelValue.ObjectV ov)) {
                return EvalOutcome.error(CelError.TYPE_MISMATCH); // intermediate non-object -> TYPE_MISMATCH
            }
            current = ov.projection();
        }
        throw new IllegalStateException("unreachable: FieldRef.steps is non-empty");
    }

    // ======================================================================
    // List literal (as a value; §4.7/§5.3.2 dynamic homogeneity check --
    // Appendix B §B.6.6 explicitly assigns this to evaluation-time, not T2)
    // ======================================================================

    private EvalOutcome evalListLit(ExprNode.ListLit listLit, CandidateProjection candidate) {
        List<CelValue> values = new ArrayList<>(listLit.elements().size());
        CelType commonType = null;
        for (ExprNode element : listLit.elements()) {
            EvalOutcome r = evaluateNode(element, candidate);
            if (r instanceof EvalOutcome.Error) return r; // strict construct (§9.3): first error, no further elements
            CelValue v = ((EvalOutcome.Value) r).value();
            CelType t = v.type();
            if (t != CelType.BOOL && t != CelType.INT && t != CelType.DOUBLE
                    && t != CelType.STRING && t != CelType.BYTES) {
                return EvalOutcome.error(CelError.TYPE_MISMATCH); // null/list/object: not admissible elements (§5.3.2)
            }
            if (commonType == null) {
                commonType = t;
            } else if (commonType != t) {
                return EvalOutcome.error(CelError.TYPE_MISMATCH); // heterogeneous
            }
            values.add(v);
        }
        return EvalOutcome.of(new CelValue.ListV(commonType, values));
    }

    // ======================================================================
    // Boolean operators (§6.4)
    // ======================================================================

    private EvalOutcome evalNot(ExprNode.Not not, CandidateProjection candidate) {
        EvalOutcome r = evaluateNode(not.operand(), candidate);
        if (r instanceof EvalOutcome.Error) return r;
        CelValue v = ((EvalOutcome.Value) r).value();
        if (v instanceof CelValue.BoolV b) return EvalOutcome.of(new CelValue.BoolV(!b.value()));
        return EvalOutcome.error(CelError.TYPE_MISMATCH);
    }

    private static EvalOutcome coerceToBool(EvalOutcome outcome) {
        if (outcome instanceof EvalOutcome.Value v) {
            if (v.value() instanceof CelValue.BoolV) return outcome;
            return EvalOutcome.error(CelError.TYPE_MISMATCH); // "a non-bool value is first replaced by TYPE_MISMATCH at its own position"
        }
        return outcome;
    }

    /**
     * Both operands are always evaluated (a valid choice within §6.4's "MAY
     * short-circuit" permission -- purity makes the choice unobservable, and
     * always evaluating both avoids any risk of a subtly wrong short-circuit
     * implementation).
     */
    private EvalOutcome evalAnd(ExprNode.And and, CandidateProjection candidate) {
        EvalOutcome l = coerceToBool(evaluateNode(and.left(), candidate));
        EvalOutcome r = coerceToBool(evaluateNode(and.right(), candidate));
        if (l instanceof EvalOutcome.Value lv) {
            boolean lb = ((CelValue.BoolV) lv.value()).value();
            if (!lb) return EvalOutcome.of(new CelValue.BoolV(false)); // L=false is determining
            return r; // L=true: result is R verbatim (true/false/error e2)
        }
        // L = error e1
        if (r instanceof EvalOutcome.Value rv) {
            boolean rb = ((CelValue.BoolV) rv.value()).value();
            if (!rb) return EvalOutcome.of(new CelValue.BoolV(false)); // R=false is determining
            return l; // R=true: result is L's error e1
        }
        return l; // both error: left (e1) is pinned
    }

    private EvalOutcome evalOr(ExprNode.Or or, CandidateProjection candidate) {
        EvalOutcome l = coerceToBool(evaluateNode(or.left(), candidate));
        EvalOutcome r = coerceToBool(evaluateNode(or.right(), candidate));
        if (l instanceof EvalOutcome.Value lv) {
            boolean lb = ((CelValue.BoolV) lv.value()).value();
            if (lb) return EvalOutcome.of(new CelValue.BoolV(true)); // L=true is determining
            return r; // L=false: result is R verbatim
        }
        // L = error e1
        if (r instanceof EvalOutcome.Value rv) {
            boolean rb = ((CelValue.BoolV) rv.value()).value();
            if (rb) return EvalOutcome.of(new CelValue.BoolV(true)); // R=true is determining
            return l; // R=false: result is L's error e1
        }
        return l; // both error: left (e1) is pinned
    }

    // ======================================================================
    // Equality (§6.1) and ordering (§6.2), incl. exact int x double (§4.3.3)
    // and IEEE NaN/signed-zero handling (§4.3.4)
    // ======================================================================

    private enum EqResult { EQUAL, NOT_EQUAL, TYPE_MISMATCH }

    private static EqResult computeEquals(CelValue l, CelValue r) {
        if (l instanceof CelValue.NullV) {
            return (r instanceof CelValue.NullV) ? EqResult.EQUAL : EqResult.NOT_EQUAL;
        }
        if (r instanceof CelValue.NullV) {
            return EqResult.NOT_EQUAL;
        }
        if (l instanceof CelValue.BoolV lb && r instanceof CelValue.BoolV rb) {
            return lb.value() == rb.value() ? EqResult.EQUAL : EqResult.NOT_EQUAL;
        }
        if (l instanceof CelValue.IntV li && r instanceof CelValue.IntV ri) {
            return li.value() == ri.value() ? EqResult.EQUAL : EqResult.NOT_EQUAL;
        }
        if (l instanceof CelValue.DoubleV ld && r instanceof CelValue.DoubleV rd) {
            // Primitive == : IEEE-correct (NaN==NaN is false; -0.0==0.0 is true). Never Double.equals/compare.
            return ld.value() == rd.value() ? EqResult.EQUAL : EqResult.NOT_EQUAL;
        }
        if (l instanceof CelValue.IntV li2 && r instanceof CelValue.DoubleV rd2) {
            return CelSemantics.intDoubleEqual(li2.value(), rd2.value()) ? EqResult.EQUAL : EqResult.NOT_EQUAL;
        }
        if (l instanceof CelValue.DoubleV ld2 && r instanceof CelValue.IntV ri2) {
            return CelSemantics.intDoubleEqual(ri2.value(), ld2.value()) ? EqResult.EQUAL : EqResult.NOT_EQUAL;
        }
        if (l instanceof CelValue.StringV ls && r instanceof CelValue.StringV rs) {
            return ls.value().equals(rs.value()) ? EqResult.EQUAL : EqResult.NOT_EQUAL;
        }
        if (l instanceof CelValue.BytesV lby && r instanceof CelValue.BytesV rby) {
            return java.util.Arrays.equals(lby.value(), rby.value()) ? EqResult.EQUAL : EqResult.NOT_EQUAL;
        }
        return EqResult.TYPE_MISMATCH;
    }

    private EvalOutcome evalEquality(ExprNode leftNode, ExprNode rightNode, CandidateProjection candidate, boolean wantEqual) {
        EvalOutcome l = evaluateNode(leftNode, candidate);
        if (l instanceof EvalOutcome.Error) return l; // strict construct (§9.3)
        EvalOutcome r = evaluateNode(rightNode, candidate);
        if (r instanceof EvalOutcome.Error) return r;
        CelValue lv = ((EvalOutcome.Value) l).value();
        CelValue rv = ((EvalOutcome.Value) r).value();
        EqResult eq = computeEquals(lv, rv);
        if (eq == EqResult.TYPE_MISMATCH) return EvalOutcome.error(CelError.TYPE_MISMATCH);
        boolean equal = (eq == EqResult.EQUAL);
        return EvalOutcome.of(new CelValue.BoolV(wantEqual == equal)); // != is exactly !(==), incl. NaN
    }

    private enum OrderOp { LT, LE, GT, GE }

    private EvalOutcome evalOrdering(ExprNode leftNode, ExprNode rightNode, CandidateProjection candidate, OrderOp op) {
        EvalOutcome l = evaluateNode(leftNode, candidate);
        if (l instanceof EvalOutcome.Error) return l;
        EvalOutcome r = evaluateNode(rightNode, candidate);
        if (r instanceof EvalOutcome.Error) return r;
        CelValue lv = ((EvalOutcome.Value) l).value();
        CelValue rv = ((EvalOutcome.Value) r).value();
        Boolean result = computeOrdering(lv, rv, op);
        if (result == null) return EvalOutcome.error(CelError.TYPE_MISMATCH);
        return EvalOutcome.of(new CelValue.BoolV(result));
    }

    private static Boolean computeOrdering(CelValue l, CelValue r, OrderOp op) {
        if (l instanceof CelValue.IntV li && r instanceof CelValue.IntV ri) {
            return applyOrder(Long.compare(li.value(), ri.value()), op);
        }
        if (l instanceof CelValue.DoubleV ld && r instanceof CelValue.DoubleV rd) {
            double a = ld.value(), b = rd.value();
            return switch (op) { // primitive comparisons: NaN yields false for every one, by IEEE definition
                case LT -> a < b;
                case LE -> a <= b;
                case GT -> a > b;
                case GE -> a >= b;
            };
        }
        if (l instanceof CelValue.IntV li2 && r instanceof CelValue.DoubleV rd2) {
            int c = CelSemantics.compareIntDoubleExact(li2.value(), rd2.value());
            if (c == CelSemantics.UNORDERED) return false; // rd2 is NaN
            return applyOrder(c, op);
        }
        if (l instanceof CelValue.DoubleV ld2 && r instanceof CelValue.IntV ri2) {
            int c = CelSemantics.compareIntDoubleExact(ri2.value(), ld2.value());
            if (c == CelSemantics.UNORDERED) return false; // ld2 is NaN
            return applyOrder(-c, op); // c is (int <=> double); we want (double <=> int)
        }
        if (l instanceof CelValue.StringV ls && r instanceof CelValue.StringV rs) {
            return applyOrder(CelSemantics.compareCodePoints(ls.value(), rs.value()), op);
        }
        if (l instanceof CelValue.BytesV lb && r instanceof CelValue.BytesV rb) {
            return applyOrder(CelSemantics.compareUnsignedBytes(lb.value(), rb.value()), op);
        }
        return null; // TYPE_MISMATCH: bool ordering, null, list, object, or any other unlisted pairing
    }

    private static boolean applyOrder(int cmp, OrderOp op) {
        return switch (op) {
            case LT -> cmp < 0;
            case LE -> cmp <= 0;
            case GT -> cmp > 0;
            case GE -> cmp >= 0;
        };
    }

    // ======================================================================
    // Arithmetic (§6.3, §4.3.1 checked int, §4.3.2 IEEE double)
    // ======================================================================

    private enum ArithOp { ADD, SUB, MUL, DIV, MOD }

    private EvalOutcome evalArith(ExprNode leftNode, ExprNode rightNode, CandidateProjection candidate, ArithOp op) {
        EvalOutcome l = evaluateNode(leftNode, candidate);
        if (l instanceof EvalOutcome.Error) return l;
        EvalOutcome r = evaluateNode(rightNode, candidate);
        if (r instanceof EvalOutcome.Error) return r;
        CelValue lv = ((EvalOutcome.Value) l).value();
        CelValue rv = ((EvalOutcome.Value) r).value();
        if (lv instanceof CelValue.IntV li && rv instanceof CelValue.IntV ri) {
            return intArith(li.value(), ri.value(), op);
        }
        if (lv instanceof CelValue.DoubleV ld && rv instanceof CelValue.DoubleV rd) {
            return doubleArith(ld.value(), rd.value(), op);
        }
        return EvalOutcome.error(CelError.TYPE_MISMATCH); // mixed int/double or non-numeric operands (§4.3.2)
    }

    private static EvalOutcome intArith(long a, long b, ArithOp op) {
        try {
            return switch (op) {
                case ADD -> EvalOutcome.of(new CelValue.IntV(Math.addExact(a, b)));
                case SUB -> EvalOutcome.of(new CelValue.IntV(Math.subtractExact(a, b)));
                case MUL -> EvalOutcome.of(new CelValue.IntV(Math.multiplyExact(a, b)));
                case DIV -> {
                    CelError guard = CelSemantics.intDivModError(a, b);
                    if (guard != null) yield EvalOutcome.error(guard);
                    yield EvalOutcome.of(new CelValue.IntV(a / b)); // truncates toward zero
                }
                case MOD -> {
                    CelError guard = CelSemantics.intDivModError(a, b);
                    if (guard != null) yield EvalOutcome.error(guard);
                    yield EvalOutcome.of(new CelValue.IntV(a % b));
                }
            };
        } catch (ArithmeticException e) {
            return EvalOutcome.error(CelError.OVERFLOW);
        }
    }

    private static EvalOutcome doubleArith(double a, double b, ArithOp op) {
        return switch (op) {
            case ADD -> EvalOutcome.of(new CelValue.DoubleV(a + b));
            case SUB -> EvalOutcome.of(new CelValue.DoubleV(a - b));
            case MUL -> EvalOutcome.of(new CelValue.DoubleV(a * b));
            case DIV -> EvalOutcome.of(new CelValue.DoubleV(a / b)); // IEEE-total: x/0.0 = +-Inf, 0.0/0.0 = NaN
            case MOD -> EvalOutcome.error(CelError.TYPE_MISMATCH); // "%" is not defined for double (§4.3.2)
        };
    }

    private EvalOutcome evalNeg(ExprNode.Neg neg, CandidateProjection candidate) {
        EvalOutcome r = evaluateNode(neg.operand(), candidate);
        if (r instanceof EvalOutcome.Error) return r;
        CelValue v = ((EvalOutcome.Value) r).value();
        if (v instanceof CelValue.IntV iv) {
            try {
                return EvalOutcome.of(new CelValue.IntV(Math.negateExact(iv.value())));
            } catch (ArithmeticException e) {
                return EvalOutcome.error(CelError.OVERFLOW); // negate(-2^63)
            }
        }
        if (v instanceof CelValue.DoubleV dv) {
            return EvalOutcome.of(new CelValue.DoubleV(-dv.value())); // IEEE unary minus: total, preserves signed zero
        }
        return EvalOutcome.error(CelError.TYPE_MISMATCH);
    }

    // ======================================================================
    // Membership (§6.5)
    // ======================================================================

    private EvalOutcome evalIn(ExprNode.In in, CandidateProjection candidate) {
        EvalOutcome needleR = evaluateNode(in.needle(), candidate);
        if (needleR instanceof EvalOutcome.Error) return needleR;
        CelValue needle = ((EvalOutcome.Value) needleR).value();

        if (in.listOperand() instanceof ExprNode.InListOperand.LiteralList ll) {
            return scanMembershipExpressions(needle, ll.list().elements(), candidate);
        } else if (in.listOperand() instanceof ExprNode.InListOperand.FieldList fl) {
            EvalOutcome listR = resolveFieldValue(fl.field(), candidate);
            if (listR instanceof EvalOutcome.Error) return listR;
            CelValue listVal = ((EvalOutcome.Value) listR).value();
            if (!(listVal instanceof CelValue.ListV lv)) {
                return EvalOutcome.error(CelError.TYPE_MISMATCH); // "L must be a list<T> ... anything else is TYPE_MISMATCH"
            }
            return scanMembershipValues(needle, lv.elements());
        }
        throw new IllegalStateException("unreachable InListOperand kind");
    }

    private EvalOutcome scanMembershipExpressions(CelValue needle, List<ExprNode> elementNodes, CandidateProjection candidate) {
        CelError firstError = null;
        for (ExprNode elementNode : elementNodes) {
            EvalOutcome er = evaluateNode(elementNode, candidate);
            if (er instanceof EvalOutcome.Error ee) {
                if (firstError == null) firstError = ee.code();
                continue;
            }
            CelValue elementValue = ((EvalOutcome.Value) er).value();
            EqResult eq = computeEquals(needle, elementValue);
            if (eq == EqResult.EQUAL) return EvalOutcome.of(new CelValue.BoolV(true));
            if (eq == EqResult.TYPE_MISMATCH && firstError == null) firstError = CelError.TYPE_MISMATCH;
        }
        return firstError != null ? EvalOutcome.error(firstError) : EvalOutcome.of(new CelValue.BoolV(false));
    }

    private EvalOutcome scanMembershipValues(CelValue needle, List<CelValue> elements) {
        CelError firstError = null;
        for (CelValue elementValue : elements) {
            EqResult eq = computeEquals(needle, elementValue);
            if (eq == EqResult.EQUAL) return EvalOutcome.of(new CelValue.BoolV(true));
            if (eq == EqResult.TYPE_MISMATCH && firstError == null) firstError = CelError.TYPE_MISMATCH;
        }
        return firstError != null ? EvalOutcome.error(firstError) : EvalOutcome.of(new CelValue.BoolV(false));
    }

    // ======================================================================
    // Conditional (§6.7)
    // ======================================================================

    private EvalOutcome evalCond(ExprNode.Cond cond, CandidateProjection candidate) {
        EvalOutcome c = evaluateNode(cond.condition(), candidate);
        if (c instanceof EvalOutcome.Error) return c;
        CelValue cv = ((EvalOutcome.Value) c).value();
        if (!(cv instanceof CelValue.BoolV bv)) return EvalOutcome.error(CelError.TYPE_MISMATCH);
        return bv.value() ? evaluateNode(cond.thenBranch(), candidate) : evaluateNode(cond.elseBranch(), candidate);
    }

    // ======================================================================
    // Platform function calls (§7)
    // ======================================================================

    private EvalOutcome evalCall(ExprNode.Call call, CandidateProjection candidate) {
        List<CelValue> args = new ArrayList<>(call.arguments().size());
        for (ExprNode argNode : call.arguments()) {
            EvalOutcome r = evaluateNode(argNode, candidate);
            if (r instanceof EvalOutcome.Error) return r; // strict construct (§9.3)
            args.add(((EvalOutcome.Value) r).value());
        }
        FunctionRegistry.Entry entry = FunctionRegistry.byId(call.functionId());
        if (entry == null) {
            // Unreachable for a decoder-produced AST (the decoder already validated the
            // id); defensive only, in case an AST is constructed by hand (e.g. in tests).
            return EvalOutcome.error(CelError.TYPE_MISMATCH);
        }
        return switch (entry.name()) {
            case SIZE_STRING -> callSizeString(args.get(0));
            case SIZE_BYTES -> callSizeBytes(args.get(0));
            case SIZE_LIST -> callSizeList(args.get(0));
            case INT_OF_DOUBLE -> callIntOfDouble(args.get(0));
            case DOUBLE_OF_INT -> callDoubleOfInt(args.get(0));
            case ABS_INT -> callAbsInt(args.get(0));
            case ABS_DOUBLE -> callAbsDouble(args.get(0));
            case MIN_INT -> callMinInt(args.get(0), args.get(1));
            case MIN_DOUBLE -> callMinDouble(args.get(0), args.get(1));
            case MAX_INT -> callMaxInt(args.get(0), args.get(1));
            case MAX_DOUBLE -> callMaxDouble(args.get(0), args.get(1));
            case SQRT -> callSqrt(args.get(0));
            case RADIANS -> callRadians(args.get(0));
            case DEGREES -> callDegrees(args.get(0));
            case SIN -> callTranscendental(args.get(0), UnaryTrigFn.SIN);
            case COS -> callTranscendental(args.get(0), UnaryTrigFn.COS);
            case TAN -> callTranscendental(args.get(0), UnaryTrigFn.TAN);
            case ASIN -> callAsinAcos(args.get(0), InverseTrigFn.ASIN);
            case ACOS -> callAsinAcos(args.get(0), InverseTrigFn.ACOS);
            case ATAN -> callTranscendental(args.get(0), UnaryTrigFn.ATAN);
            case ATAN2 -> callAtan2(args.get(0), args.get(1));
            case CONTAINS -> callContains(args.get(0), args.get(1));
            case STARTS_WITH -> callStartsWith(args.get(0), args.get(1));
            case ENDS_WITH -> callEndsWith(args.get(0), args.get(1));
        };
    }

    private EvalOutcome callSizeString(CelValue v) {
        if (!(v instanceof CelValue.StringV s)) return EvalOutcome.error(CelError.TYPE_MISMATCH);
        String str = s.value();
        Integer count = sizeStringCache.get(str);
        if (count == null) {
            sizeStringComputations++;
            count = str.codePointCount(0, str.length()); // O(len), computed at most once per field per candidate
            sizeStringCache.put(str, count);
        }
        return EvalOutcome.of(new CelValue.IntV(count.longValue())); // identical value to the former unmemoized codePointCount
    }

    private static EvalOutcome callSizeBytes(CelValue v) {
        if (!(v instanceof CelValue.BytesV b)) return EvalOutcome.error(CelError.TYPE_MISMATCH);
        return EvalOutcome.of(new CelValue.IntV(b.value().length));
    }

    private static EvalOutcome callSizeList(CelValue v) {
        if (!(v instanceof CelValue.ListV l)) return EvalOutcome.error(CelError.TYPE_MISMATCH);
        return EvalOutcome.of(new CelValue.IntV(l.elements().size()));
    }

    private static EvalOutcome callIntOfDouble(CelValue v) {
        if (!(v instanceof CelValue.DoubleV d)) return EvalOutcome.error(CelError.TYPE_MISMATCH);
        double x = d.value();
        CelError guard = CelSemantics.intOfDoubleError(x);
        if (guard != null) return EvalOutcome.error(guard);
        return EvalOutcome.of(new CelValue.IntV(CelSemantics.intOfDoubleValue(x)));
    }

    private static EvalOutcome callDoubleOfInt(CelValue v) {
        if (!(v instanceof CelValue.IntV i)) return EvalOutcome.error(CelError.TYPE_MISMATCH);
        return EvalOutcome.of(new CelValue.DoubleV((double) i.value())); // round-to-nearest-even, total
    }

    private static EvalOutcome callAbsInt(CelValue v) {
        if (!(v instanceof CelValue.IntV i)) return EvalOutcome.error(CelError.TYPE_MISMATCH);
        try {
            return EvalOutcome.of(new CelValue.IntV(Math.absExact(i.value())));
        } catch (ArithmeticException e) {
            return EvalOutcome.error(CelError.OVERFLOW); // abs(-2^63)
        }
    }

    private static EvalOutcome callAbsDouble(CelValue v) {
        if (!(v instanceof CelValue.DoubleV d)) return EvalOutcome.error(CelError.TYPE_MISMATCH);
        return EvalOutcome.of(new CelValue.DoubleV(Math.abs(d.value()))); // total: NaN stays NaN, abs(+-Inf) = +Inf
    }

    private static EvalOutcome callMinInt(CelValue a, CelValue b) {
        if (!(a instanceof CelValue.IntV ai) || !(b instanceof CelValue.IntV bi)) return EvalOutcome.error(CelError.TYPE_MISMATCH);
        return EvalOutcome.of(new CelValue.IntV(Math.min(ai.value(), bi.value())));
    }

    private static EvalOutcome callMaxInt(CelValue a, CelValue b) {
        if (!(a instanceof CelValue.IntV ai) || !(b instanceof CelValue.IntV bi)) return EvalOutcome.error(CelError.TYPE_MISMATCH);
        return EvalOutcome.of(new CelValue.IntV(Math.max(ai.value(), bi.value())));
    }

    private static EvalOutcome callMinDouble(CelValue a, CelValue b) {
        if (!(a instanceof CelValue.DoubleV ad) || !(b instanceof CelValue.DoubleV bd)) return EvalOutcome.error(CelError.TYPE_MISMATCH);
        if (Double.isNaN(ad.value()) || Double.isNaN(bd.value())) return EvalOutcome.error(CelError.DOMAIN);
        // java.lang.Math.min(double,double) is specified to return -0.0 for min(-0.0, 0.0) -- matches §7.2 row 8 exactly.
        return EvalOutcome.of(new CelValue.DoubleV(Math.min(ad.value(), bd.value())));
    }

    private static EvalOutcome callMaxDouble(CelValue a, CelValue b) {
        if (!(a instanceof CelValue.DoubleV ad) || !(b instanceof CelValue.DoubleV bd)) return EvalOutcome.error(CelError.TYPE_MISMATCH);
        if (Double.isNaN(ad.value()) || Double.isNaN(bd.value())) return EvalOutcome.error(CelError.DOMAIN);
        return EvalOutcome.of(new CelValue.DoubleV(Math.max(ad.value(), bd.value())));
    }

    private static EvalOutcome callSqrt(CelValue v) {
        if (!(v instanceof CelValue.DoubleV d)) return EvalOutcome.error(CelError.TYPE_MISMATCH);
        double x = d.value();
        if (!Double.isFinite(x)) return EvalOutcome.error(CelError.DOMAIN);
        if (x < 0.0) return EvalOutcome.error(CelError.DOMAIN); // -0.0 < 0.0 is false, so sqrt(-0.0) proceeds
        return EvalOutcome.of(new CelValue.DoubleV(Math.sqrt(x))); // IEEE-mandated correctly rounded
    }

    private static EvalOutcome callRadians(CelValue v) {
        if (!(v instanceof CelValue.DoubleV d)) return EvalOutcome.error(CelError.TYPE_MISMATCH);
        double x = d.value();
        if (!Double.isFinite(x)) return EvalOutcome.error(CelError.DOMAIN);
        return EvalOutcome.of(new CelValue.DoubleV(CelSemantics.radians(x))); // pinned single multiply, never Math.toRadians
    }

    private static EvalOutcome callDegrees(CelValue v) {
        if (!(v instanceof CelValue.DoubleV d)) return EvalOutcome.error(CelError.TYPE_MISMATCH);
        double x = d.value();
        if (!Double.isFinite(x)) return EvalOutcome.error(CelError.DOMAIN);
        return EvalOutcome.of(new CelValue.DoubleV(CelSemantics.degrees(x))); // pinned single multiply, never Math.toDegrees
    }

    private enum UnaryTrigFn { SIN, COS, TAN, ATAN }

    private enum InverseTrigFn { ASIN, ACOS }

    /**
     * {@code sin}/{@code cos}/{@code tan}/{@code atan}: the CelValue's own
     * finite-domain check (§7.2 row 12/14: finite-only) runs BEFORE {@link
     * MathProvider#get()} is consulted, deliberately -- unlike a bound method
     * reference (e.g. {@code mathProvider.get()::sin}), whose receiver
     * expression is evaluated eagerly by the JVM at the point the reference
     * is formed, fetching the provider before this method's domain check
     * ever runs. That ordering made a DOMAIN-bound call (there is none for
     * these four finite-only unary functions once TYPE_MISMATCH is excluded,
     * but the analogous {@link #callAsinAcos} case genuinely has one) fail
     * with {@code MathProvider.get()}'s {@code IllegalStateException} instead
     * of returning {@code DOMAIN} when no provider is installed. Mirrors
     * {@link #callAtan2}, which already got this ordering right.
     */
    private EvalOutcome callTranscendental(CelValue v, UnaryTrigFn fn) {
        if (!(v instanceof CelValue.DoubleV d)) return EvalOutcome.error(CelError.TYPE_MISMATCH);
        double x = d.value();
        if (!Double.isFinite(x)) return EvalOutcome.error(CelError.DOMAIN);
        CorrectlyRoundedMath m = mathProvider.get();
        double result = switch (fn) {
            case SIN -> m.sin(x);
            case COS -> m.cos(x);
            case TAN -> m.tan(x);
            case ATAN -> m.atan(x);
        };
        return EvalOutcome.of(new CelValue.DoubleV(result));
    }

    /**
     * {@code asin}/{@code acos}: both the finite-domain check AND the
     * {@code |x| > 1} range check (§7.2 row 13) run before {@link
     * MathProvider#get()} is consulted -- see {@link #callTranscendental}'s
     * javadoc for why this ordering matters. {@code asin(1.5)}/{@code
     * acos(-1.5)} MUST yield {@code DOMAIN} even with no conformant provider
     * installed at all.
     */
    private EvalOutcome callAsinAcos(CelValue v, InverseTrigFn fn) {
        if (!(v instanceof CelValue.DoubleV d)) return EvalOutcome.error(CelError.TYPE_MISMATCH);
        double x = d.value();
        if (!Double.isFinite(x)) return EvalOutcome.error(CelError.DOMAIN);
        if (Math.abs(x) > 1.0) return EvalOutcome.error(CelError.DOMAIN);
        CorrectlyRoundedMath m = mathProvider.get();
        double result = (fn == InverseTrigFn.ASIN) ? m.asin(x) : m.acos(x);
        return EvalOutcome.of(new CelValue.DoubleV(result));
    }

    private EvalOutcome callAtan2(CelValue y, CelValue x) {
        if (!(y instanceof CelValue.DoubleV yd) || !(x instanceof CelValue.DoubleV xd)) return EvalOutcome.error(CelError.TYPE_MISMATCH);
        double yv = yd.value();
        double xv = xd.value();
        if (!Double.isFinite(yv) || !Double.isFinite(xv)) return EvalOutcome.error(CelError.DOMAIN);
        return EvalOutcome.of(new CelValue.DoubleV(mathProvider.get().atan2(yv, xv)));
    }

    private static EvalOutcome callContains(CelValue receiver, CelValue needle) {
        if (!(receiver instanceof CelValue.StringV s) || !(needle instanceof CelValue.StringV n)) {
            return EvalOutcome.error(CelError.TYPE_MISMATCH);
        }
        // Both operands are validated well-formed (no lone surrogates), so a UTF-16
        // char-sequence substring test coincides exactly with a code-point-sequence
        // one (§4.4); String#contains also correctly reports true for an empty needle.
        return EvalOutcome.of(new CelValue.BoolV(s.value().contains(n.value())));
    }

    private static EvalOutcome callStartsWith(CelValue receiver, CelValue prefix) {
        if (!(receiver instanceof CelValue.StringV s) || !(prefix instanceof CelValue.StringV p)) {
            return EvalOutcome.error(CelError.TYPE_MISMATCH);
        }
        return EvalOutcome.of(new CelValue.BoolV(s.value().startsWith(p.value())));
    }

    private static EvalOutcome callEndsWith(CelValue receiver, CelValue suffix) {
        if (!(receiver instanceof CelValue.StringV s) || !(suffix instanceof CelValue.StringV suf)) {
            return EvalOutcome.error(CelError.TYPE_MISMATCH);
        }
        return EvalOutcome.of(new CelValue.BoolV(s.value().endsWith(suf.value())));
    }
}
