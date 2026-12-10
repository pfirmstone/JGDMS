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

package au.net.zeus.jgdms.cel.authoring;

import au.net.zeus.jgdms.cel.ast.ExprNode;
import au.net.zeus.jgdms.cel.ast.ExprNode.InListOperand;
import au.net.zeus.jgdms.cel.ast.ExprNode.SelectorStep;
import au.net.zeus.jgdms.cel.cost.CostExceededException;
import au.net.zeus.jgdms.cel.cost.CostModel;
import au.net.zeus.jgdms.cel.wire.CelCeilings;
import au.net.zeus.jgdms.cel.wire.FunctionRegistry;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.OptionalLong;
import java.util.function.IntFunction;
import java.util.stream.Collectors;

/**
 * Applies a verifier's static cost limit (JGDMS-STD-011 §10.5) while the author
 * still has the rule in hand, and says which part of the rule is expensive.
 * Without this an over-cost rule parses and encodes normally and is first
 * refused by whoever verifies it, with only the total.
 * <p>
 * This is a convenience for authors, not an enforcement point: a verifier
 * computes the cost again and never relies on the author having done so.
 * <p>
 * Every figure comes from {@link CostModel}, including the longest string that
 * would fit, so the cost table is not restated here. An author and a verifier
 * built from different versions of that class can still disagree.
 */
public final class CelCostCheck {

    private CelCostCheck() {}

    /** The most parts named in the message when only their sum is over the limit. */
    private static final int PARTS_NAMED = 3;

    /** The most characters of a string literal quoted in a message. */
    private static final int LITERAL_CHARS_SHOWN = 20;

    /**
     * Computes the static cost of {@code expression} and refuses it if a
     * verifier would.
     *
     * @param expression the expression to cost (must not be null)
     * @return the cost {@code C(E)}, at most {@link CelCeilings#MAX_EXPR_COST}
     * @throws NullPointerException if {@code expression} is null
     * @throws CelEncodeException if the cost exceeds the limit; the message
     *         gives the total and names the expensive part or parts
     */
    public static long check(ExprNode expression) throws CelEncodeException {
        if (expression == null) throw new NullPointerException("expression");
        try {
            return CostModel.computeCost(expression);
        } catch (CostExceededException e) {
            throw new CelEncodeException("filter is too expensive: " + e.getMessage()
                    + ". " + explain(expression));
        }
    }

    /** A comparison, membership test or string function; {@code cost} is empty if it is over the limit alone. */
    private record Part(ExprNode node, OptionalLong cost) {}

    private static String explain(ExprNode expression) {
        List<Part> parts = new ArrayList<>();
        collect(expression, parts);

        // collect() is post-order, so the first part over the limit has no such part inside it.
        for (Part p : parts) {
            if (p.cost().isEmpty()) return explainOne(p.node());
        }

        parts.sort(Comparator.comparingLong((Part p) -> p.cost().getAsLong()).reversed());
        List<Part> named = parts.subList(0, Math.min(PARTS_NAMED, parts.size()));
        StringBuilder out = new StringBuilder(
                "No single part is over the limit, but together they are. The most expensive: ");
        out.append(named.stream()
                .map(p -> describe(p.node()) + " (" + p.cost().getAsLong() + ")")
                .collect(Collectors.joining(", ")));
        out.append('.');
        if (named.stream().anyMatch(p -> isContains(p.node()))) {
            out.append(" contains() costs ").append(CelCeilings.MAX_SCALAR_BYTES)
               .append(" for each byte of its search string.");
        }
        if (named.stream().anyMatch(p -> comparesTwoNonLiterals(p.node()))) {
            out.append(" A comparison with no literal on either side is charged as two ")
               .append(CelCeilings.MAX_SCALAR_BYTES)
               .append("-byte strings, whatever the field types.");
        }
        return out.toString();
    }

    private static String explainOne(ExprNode node) {
        String subject = describe(node) + " is over the limit by itself";
        if (isContains(node)) {
            ExprNode.Call call = (ExprNode.Call) node;
            ExprNode receiver = call.arguments().get(0);
            ExprNode needle = call.arguments().get(1);
            if (needle instanceof ExprNode.LitString s) {
                int longest = longestThatFits(utf8Length(s.value()), n -> new ExprNode.Call(
                        call.functionId(), List.of(receiver, new ExprNode.LitString("a".repeat(n)))));
                if (longest >= 0) {
                    return subject + ": the search string of contains() can be at most " + longest
                            + " bytes, and this one is " + utf8Length(s.value()) + ".";
                }
            }
        }
        if (node instanceof ExprNode.In in && in.listOperand() instanceof InListOperand.FieldList list) {
            if (in.needle() instanceof ExprNode.LitString s) {
                int longest = longestThatFits(utf8Length(s.value()),
                        n -> new ExprNode.In(new ExprNode.LitString("a".repeat(n)), list));
                if (longest >= 0) {
                    return subject + ": a string looked for in a list field can be at most " + longest
                            + " bytes, and this one is " + utf8Length(s.value()) + ".";
                }
            } else if (!(in.needle() instanceof ExprNode.LitBytes)) {
                return subject + ": looking in a list field for a value that is not a literal "
                        + "always is, whatever the field types.";
            }
        }
        return subject + ".";
    }

    /**
     * The largest literal length below {@code tooLong} for which the rebuilt
     * node is within the limit, or -1 if even an empty literal is not.
     */
    private static int longestThatFits(int tooLong, IntFunction<ExprNode> withLength) {
        int fits = -1;
        int fails = tooLong;
        while (fails - fits > 1) {
            int mid = fits + (fails - fits) / 2;
            if (cost(withLength.apply(mid)).isPresent()) {
                fits = mid;
            } else {
                fails = mid;
            }
        }
        return fits;
    }

    private static OptionalLong cost(ExprNode node) {
        try {
            return OptionalLong.of(CostModel.computeCost(node));
        } catch (CostExceededException e) {
            return OptionalLong.empty();
        }
    }

    private static void collect(ExprNode node, List<Part> into) {
        for (ExprNode child : children(node)) {
            collect(child, into);
        }
        if (isComparison(node) || node instanceof ExprNode.In || isStringFunction(node)) {
            into.add(new Part(node, cost(node)));
        }
    }

    private static List<ExprNode> children(ExprNode node) {
        return switch (node) {
            case ExprNode.LitBool n -> List.of();
            case ExprNode.LitInt n -> List.of();
            case ExprNode.LitDouble n -> List.of();
            case ExprNode.LitString n -> List.of();
            case ExprNode.LitBytes n -> List.of();
            case ExprNode.LitNull n -> List.of();
            case ExprNode.FieldRef n -> List.of();
            case ExprNode.Has n -> List.of();
            case ExprNode.ListLit n -> n.elements();
            case ExprNode.Not n -> List.of(n.operand());
            case ExprNode.Neg n -> List.of(n.operand());
            case ExprNode.And n -> List.of(n.left(), n.right());
            case ExprNode.Or n -> List.of(n.left(), n.right());
            case ExprNode.Eq n -> List.of(n.left(), n.right());
            case ExprNode.Ne n -> List.of(n.left(), n.right());
            case ExprNode.Lt n -> List.of(n.left(), n.right());
            case ExprNode.Le n -> List.of(n.left(), n.right());
            case ExprNode.Gt n -> List.of(n.left(), n.right());
            case ExprNode.Ge n -> List.of(n.left(), n.right());
            case ExprNode.Add n -> List.of(n.left(), n.right());
            case ExprNode.Sub n -> List.of(n.left(), n.right());
            case ExprNode.Mul n -> List.of(n.left(), n.right());
            case ExprNode.Div n -> List.of(n.left(), n.right());
            case ExprNode.Mod n -> List.of(n.left(), n.right());
            case ExprNode.In n -> List.of(n.needle());
            case ExprNode.Cond n -> List.of(n.condition(), n.thenBranch(), n.elseBranch());
            case ExprNode.Call n -> n.arguments();
        };
    }

    private static boolean isComparison(ExprNode node) {
        return comparisonOperator(node) != null;
    }

    private static String comparisonOperator(ExprNode node) {
        if (node instanceof ExprNode.Eq) return "==";
        if (node instanceof ExprNode.Ne) return "!=";
        if (node instanceof ExprNode.Lt) return "<";
        if (node instanceof ExprNode.Le) return "<=";
        if (node instanceof ExprNode.Gt) return ">";
        if (node instanceof ExprNode.Ge) return ">=";
        return null;
    }

    private static boolean comparesTwoNonLiterals(ExprNode node) {
        if (!isComparison(node)) return false;
        List<ExprNode> operands = children(node);
        return operands.stream().noneMatch(CelCostCheck::isLiteral);
    }

    private static boolean isLiteral(ExprNode node) {
        return node instanceof ExprNode.LitBool || node instanceof ExprNode.LitInt
                || node instanceof ExprNode.LitDouble || node instanceof ExprNode.LitString
                || node instanceof ExprNode.LitBytes || node instanceof ExprNode.LitNull;
    }

    private static boolean isContains(ExprNode node) {
        return node instanceof ExprNode.Call c && c.functionId() == FunctionRegistry.CONTAINS_ID;
    }

    private static boolean isStringFunction(ExprNode node) {
        return node instanceof ExprNode.Call c
                && (c.functionId() == FunctionRegistry.CONTAINS_ID
                    || c.functionId() == FunctionRegistry.STARTS_WITH_ID
                    || c.functionId() == FunctionRegistry.ENDS_WITH_ID);
    }

    /** Rule-like text for a message. Not canonical, and not meant to be parsed. */
    private static String describe(ExprNode node) {
        String operator = comparisonOperator(node);
        if (operator != null) {
            List<ExprNode> operands = children(node);
            return describe(operands.get(0)) + " " + operator + " " + describe(operands.get(1));
        }
        if (isStringFunction(node)) {
            ExprNode.Call call = (ExprNode.Call) node;
            String name = switch (call.functionId()) {
                case FunctionRegistry.CONTAINS_ID -> "contains";
                case FunctionRegistry.STARTS_WITH_ID -> "startsWith";
                default -> "endsWith";
            };
            return describe(call.arguments().get(0)) + "." + name
                    + "(" + describe(call.arguments().get(1)) + ")";
        }
        if (node instanceof ExprNode.In in) {
            String list = in.listOperand() instanceof InListOperand.FieldList f
                    ? describe(f.field())
                    : "[...]";
            return describe(in.needle()) + " in " + list;
        }
        if (node instanceof ExprNode.FieldRef f) {
            return f.steps().stream().map(CelCostCheck::describe).collect(Collectors.joining("."));
        }
        if (node instanceof ExprNode.LitString s) {
            String v = s.value();
            if (v.codePointCount(0, v.length()) > LITERAL_CHARS_SHOWN) {
                v = v.substring(0, v.offsetByCodePoints(0, LITERAL_CHARS_SHOWN)) + "...";
            }
            return "\"" + v + "\"";
        }
        if (node instanceof ExprNode.LitInt i) return Long.toString(i.value());
        if (node instanceof ExprNode.LitDouble d) return Double.toString(d.value());
        if (node instanceof ExprNode.LitBool b) return Boolean.toString(b.value());
        if (node instanceof ExprNode.LitNull) return "null";
        return "(...)";
    }

    private static String describe(SelectorStep step) {
        return switch (step) {
            case SelectorStep.Unqual u -> u.name();
            case SelectorStep.Qual q -> "field(\"" + q.className() + "\", \"" + q.fieldName() + "\")";
        };
    }

    private static int utf8Length(String s) {
        return s.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }
}
