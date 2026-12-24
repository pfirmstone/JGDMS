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

/**
 * {@link ListVNaNPayloadBoundaryTest} against {@link CompiledExpression}: the compiled evaluator has its own
 * result boundary ({@code CompiledExpression.box}), a separate line from the walker's
 * ({@code Evaluator.evaluate}), so D-354 needs these tests run against it too. Measured 2026-12-23: with the
 * {@code LIST} arm of {@code box} removed, tests (a), both (c2) and (d) fail in this class and pass in the
 * walker's; with the walker's boundary call removed it is the other way round.
 */
class CompiledListVNaNPayloadBoundaryTest extends ListVNaNPayloadBoundaryTest {

    @Override
    EvaluatorUnderTest.Factory evaluators() {
        return EvaluatorUnderTest.COMPILED;
    }
}
