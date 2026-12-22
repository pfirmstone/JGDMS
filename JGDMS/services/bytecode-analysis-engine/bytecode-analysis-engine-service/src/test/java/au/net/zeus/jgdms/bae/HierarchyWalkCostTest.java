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
package au.net.zeus.jgdms.bae;

import au.net.zeus.jgdms.api.codebase.AtomicSerialVerdict;
import au.net.zeus.jgdms.api.codebase.ConstrainableProxyVerdict;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * A jar of one long chain of classes, each declaring many interfaces.  Each
 * walk of the hierarchy started again from every class, which held the engine
 * for minutes inside every cap (review round 4; 53 s for 1,000 classes and
 * 1,000 interfaces, measured 2026-12-23).  The steps are counted rather than
 * timed: a walk that keeps its answers follows each class of the jar once, one
 * that does not follows about half the square of their number.  Runtime tier:
 * fast.
 */
public class HierarchyWalkCostTest {

    private static final int CLASSES = 200;
    private static final int INTERFACES = 20;

    /** Class {@code x/C<i>} extends {@code x/C<i-1>}; {@code C0} extends {@code Object}. */
    private static Map<String, byte[]> chain(boolean serializableRoot) {
        Map<String, byte[]> classes = new LinkedHashMap<String, byte[]>();
        for (int i = 0; i < CLASSES; i++) {
            String[] interfaces = new String[i == 0 && serializableRoot ? INTERFACES + 1 : INTERFACES];
            for (int k = 0; k < INTERFACES; k++) {
                interfaces[k] = new StringBuilder("x/I").append(k).toString();
            }
            if (interfaces.length > INTERFACES) {
                interfaces[INTERFACES] = "java/io/Serializable";
            }
            String name = new StringBuilder("x/C").append(i).toString();
            ClassWriter cw = new ClassWriter(0);
            cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, name, null,
                    i == 0 ? "java/lang/Object" : new StringBuilder("x/C").append(i - 1).toString(), interfaces);
            cw.visitEnd();
            classes.put(name, cw.toByteArray());
        }
        return classes;
    }

    @Test
    public void theSerializableWalkKeepsItsAnswers() {
        for (boolean serializable : new boolean[]{ false, true }) {
            Map<String, byte[]> classes = chain(serializable);
            AtomicSerialComplianceVisitor.JarShapes shapes = AtomicSerialComplianceVisitor.shapesOf(classes);
            AtomicSerialVerdict expected = serializable
                    ? AtomicSerialVerdict.MISSING_CONSTRUCTOR : AtomicSerialVerdict.NA;
            for (Map.Entry<String, byte[]> e : classes.entrySet()) {
                assertEquals(e.getKey(), expected, AtomicSerialComplianceVisitor.analyze(e.getValue(), shapes));
            }
            assertTrue(String.valueOf(shapes.followed), shapes.followed > 0 && shapes.followed <= CLASSES);
        }
    }

    @Test
    public void theProxyWalksKeepTheirAnswers() {
        Map<String, ConstrainableProxyComplianceVisitor.ProxyClassFacts> facts =
                new HashMap<String, ConstrainableProxyComplianceVisitor.ProxyClassFacts>();
        Map<String, byte[]> classes = chain(false);
        for (Map.Entry<String, byte[]> e : classes.entrySet()) {
            facts.put(e.getKey(), ConstrainableProxyComplianceVisitor.extract(e.getValue()));
        }
        ConstrainableProxyComplianceVisitor.Walks walks = new ConstrainableProxyComplianceVisitor.Walks();
        for (String name : classes.keySet()) {
            assertEquals(name, ConstrainableProxyVerdict.NA,
                    ConstrainableProxyComplianceVisitor.verdict(facts.get(name), facts, walks));
        }
        // Two questions are asked of this chain: is it atomic, is it Serializable.
        assertTrue(String.valueOf(walks.followed), walks.followed > 0 && walks.followed <= 2 * CLASSES);
    }
}
