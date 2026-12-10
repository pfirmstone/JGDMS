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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import au.net.zeus.jgdms.cel.ast.ExprNode;
import au.net.zeus.jgdms.cel.verifier.CelVerifier;
import au.net.zeus.jgdms.cel.verifier.VerificationResult;

/**
 * {@link CelCostCheck} must refuse exactly what {@link CelVerifier} refuses on
 * cost, and the longest length it quotes must be one that really is accepted.
 */
public class CelCostCheckTest {

    private static String quoted(int length) {
        return "\"" + "a".repeat(length) + "\"";
    }

    /** {@code n} comparisons of two fields, joined by {@code &&}. */
    private static String fieldComparisons(int n) {
        List<String> terms = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            terms.add("lo" + i + " < hi" + i);
        }
        return String.join(" && ", terms);
    }

    private static String refusal(String rule) throws CelParseException {
        ExprNode node = CelTextParser.parse(rule);
        return assertThrows(CelEncodeException.class, () -> CelCostCheck.check(node)).getMessage();
    }

    private static void assertSays(String message, String expected) {
        assertTrue(message.contains(expected), "expected \"" + expected + "\" in: " + message);
    }

    @Test
    public void agreesWithTheVerifierOnBothSidesOfTheLimit() throws Exception {
        List<String> rules = List.of(
                "name.contains(" + quoted(15) + ")",
                "name.contains(" + quoted(16) + ")",
                "name.contains(\"abcdefgh\") || title.contains(\"abcdefgh\")",
                "name.startsWith(" + quoted(100) + ")",
                "status == \"ACTIVE\"",
                fieldComparisons(15),
                fieldComparisons(16),
                quoted(14) + " in roles",
                quoted(15) + " in roles",
                "owner in members",
                "7 in ids",
                "state in [\"NEW\", \"ACTIVE\"]");
        int accepted = 0;
        for (String rule : rules) {
            ExprNode node = CelTextParser.parse(rule);
            VerificationResult server =
                    CelVerifier.verify(CelEncoder.encode(CelRecordBuilder.predicate(node)));
            if (server.accepted()) {
                accepted++;
                assertEquals(server.cost().getAsLong(), CelCostCheck.check(node), rule);
            } else {
                assertEquals(VerificationResult.Reason.COST_EXCEEDED, server.reason(), rule);
                assertThrows(CelEncodeException.class, () -> CelCostCheck.check(node), rule);
            }
        }
        // Guards the comparison above against a list that only exercises one side.
        assertEquals(7, accepted);
    }

    @Test
    public void namesTheLongestSearchStringContainsAllows() throws Exception {
        String message = refusal("name.contains(\"abcdefghijklmnop\")");
        assertSays(message, "exceeds maxExprCost");
        assertSays(message, "name.contains(\"abcdefghijklmnop\") is over the limit by itself");
        assertSays(message, "at most 15 bytes, and this one is 16");
        CelCostCheck.check(CelTextParser.parse("name.contains(" + quoted(15) + ")"));
    }

    @Test
    public void countsTheSearchStringInUtf8Bytes() throws Exception {
        // Eight two-byte characters.
        assertSays(refusal("name.contains(\"" + "é".repeat(8) + "\")"),
                "at most 15 bytes, and this one is 16");
    }

    @Test
    public void namesTheLongestStringThatCanBeLookedForInAListField() throws Exception {
        String message = refusal("\"administrator-role\" in roles");
        assertSays(message, "\"administrator-role\" in roles is over the limit by itself");
        assertSays(message, "at most 14 bytes, and this one is 18");
        CelCostCheck.check(CelTextParser.parse(quoted(14) + " in roles"));
    }

    @Test
    public void saysAFieldCannotBeLookedForInAListField() throws Exception {
        String message = refusal("active == true && owner in members");
        assertSays(message, "owner in members is over the limit by itself");
        assertSays(message, "not a literal");
    }

    @Test
    public void namesTheDearestPartsWhenOnlyTheSumIsOver() throws Exception {
        String message = refusal(fieldComparisons(16));
        assertSays(message, "No single part is over the limit");
        assertSays(message, "lo0 < hi0 (65539)");
        assertSays(message, "whatever the field types");
    }

    @Test
    public void explainsContainsWhenSeveralAddUp() throws Exception {
        String message = refusal("name.contains(\"abcdefgh\") || title.contains(\"abcdefgh\")");
        assertSays(message, "No single part is over the limit");
        assertSays(message, "name.contains(\"abcdefgh\")");
        assertSays(message, "title.contains(\"abcdefgh\")");
        assertSays(message, "for each byte of its search string");
    }

    @Test
    public void findsTheExpensivePartInsideALargerExpression() throws Exception {
        assertSays(refusal("!(status == \"X\" || (flag ? name.contains(\"abcdefghijklmnop\") : false))"),
                "name.contains(\"abcdefghijklmnop\") is over the limit by itself");
    }
}
