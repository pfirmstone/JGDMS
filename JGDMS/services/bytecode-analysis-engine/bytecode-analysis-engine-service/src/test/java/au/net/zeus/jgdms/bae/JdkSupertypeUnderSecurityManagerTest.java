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

import java.security.CodeSource;
import java.security.Permission;
import java.security.Policy;
import java.security.ProtectionDomain;
import org.junit.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import au.net.zeus.jgdms.api.codebase.AtomicSerialVerdict;

import static org.junit.Assert.assertTrue;

/**
 * Serializable by inheritance from a JDK type, with a SecurityManager
 * installed (Fable review 2026-12-14, round 2).  Asking the JDK for the super
 * class needs {@code RuntimePermission("getClassLoader")}.  The engine used to
 * ask with every caller on the stack and to read a refusal as "not
 * Serializable", so under a SecurityManager a hostile exception class got NA
 * and its jar could derive COMPLIANT; the tests without a SecurityManager
 * never saw it.  Each case runs in its own JVM, since DirtyChai cannot
 * uninstall a SecurityManager.
 *
 * <p>Runtime tier: fast (two JVM starts).
 */
public class JdkSupertypeUnderSecurityManagerTest {

    /**
     * The caller of the engine holds no {@code getClassLoader}; the engine
     * does.  The class is flagged: the engine asks in its own domain.
     */
    @Test
    public void theCallerNeedsNoPermissionForTheEngineToSeeAJdkSuperclass() throws Exception {
        String output = ForkedJvm.run(Child.class.getName(), "caller-denied");
        assertTrue(output, output.contains("OK flagged"));
    }

    /**
     * The engine's own domain holds no {@code getClassLoader} either.  The
     * question cannot be answered, and the one answer that must not come back
     * is NA: either the analysis fails or the class is flagged.
     */
    @Test
    public void anEngineThatMayNotAskTheJdkDoesNotAnswerNA() throws Exception {
        String output = ForkedJvm.run(Child.class.getName(), "engine-denied");
        assertTrue(output, output.contains("OK refused") || output.contains("OK flagged"));
    }

    /** {@code class HostileException extends java.lang.Exception}, no members. */
    static byte[] hostileException() {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER,
                "au/net/zeus/jgdms/bae/test/HostileException", null, "java/lang/Exception", null);
        cw.visitEnd();
        return cw.toByteArray();
    }

    /**
     * Installs a SecurityManager whose Policy grants everything, except
     * {@code RuntimePermission("getClassLoader")} to the domain of these test
     * classes and, in "engine-denied" mode, to the engine's domain as well.
     */
    public static final class Child {
        public static void main(String[] args) {
            final boolean engineDenied = "engine-denied".equals(args[0]);
            final String engine = location(AtomicSerialComplianceVisitor.class);
            final String tests = location(Child.class);
            if (engine.equals(tests)) {
                System.out.println("FAIL the engine and the tests share one code source: the test cannot tell them apart");
                System.exit(1);
            }
            byte[] hostile = hostileException();
            Policy.setPolicy(new Policy() {
                @Override
                public boolean implies(ProtectionDomain domain, Permission permission) {
                    CodeSource source = domain.getCodeSource();
                    String where = source == null || source.getLocation() == null
                            ? "" : source.getLocation().toString();
                    boolean denied = where.equals(tests) || (engineDenied && where.equals(engine));
                    return !(denied && permission instanceof RuntimePermission
                            && "getClassLoader".equals(permission.getName()));
                }
            });
            System.setSecurityManager(new SecurityManager());
            try {
                System.getSecurityManager().checkPermission(new RuntimePermission("getClassLoader"));
                System.out.println("FAIL the caller was not denied getClassLoader");
                System.exit(1);
            } catch (SecurityException expected) {
                // the control: this (calling) domain does not hold the permission
            }
            AtomicSerialVerdict verdict;
            try {
                verdict = AtomicSerialComplianceVisitor.analyze(hostile);
            } catch (SecurityException refused) {
                System.out.println(engineDenied
                        ? "OK refused" : "FAIL refused although the engine holds the permission");
                System.exit(engineDenied ? 0 : 1);
                return;
            }
            if (verdict == AtomicSerialVerdict.MISSING_CONSTRUCTOR) {
                System.out.println("OK flagged");
                System.exit(0);
            }
            System.out.println(new StringBuilder("FAIL a subclass of java.lang.Exception got ")
                    .append(verdict).toString());
            System.exit(1);
        }

        private static String location(Class<?> type) {
            return type.getProtectionDomain().getCodeSource().getLocation().toString();
        }
    }
}
