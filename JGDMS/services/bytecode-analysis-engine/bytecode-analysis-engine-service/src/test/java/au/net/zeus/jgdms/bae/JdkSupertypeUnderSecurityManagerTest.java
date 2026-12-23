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

import java.security.AccessControlContext;
import java.security.AccessController;
import java.security.CodeSource;
import java.security.Permission;
import java.security.Permissions;
import java.security.Policy;
import java.security.PrivilegedAction;
import java.security.PrivilegedExceptionAction;
import java.security.ProtectionDomain;
import java.util.Arrays;
import java.util.List;
import org.apache.river.api.net.PrivateJarCopy;
import org.junit.Assume;
import org.junit.Test;
import au.net.zeus.jgdms.api.codebase.AnalysisRequest;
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

    /**
     * A caller that holds no permission at all gets the whole analysis, and the
     * engine's {@code doPrivileged} blocks lend it no more than they list on a
     * JDK whose limited {@code doPrivileged} narrows: the private copy lists
     * {@code createPrivateJarCopy}, the super type lookup
     * {@code getClassLoader}.  A jar that names a super type in a restricted
     * package is then decided by the caller's right to that package, not the
     * engine's, and a refusal fails the analysis.
     *
     * <p>DirtyChai's limited {@code doPrivileged} does not narrow (see
     * {@code VerifiedCopyUnderSecurityManagerTest} in jgdms-pref-class-loader),
     * so there the restricted name is answered in the engine's domain.  The
     * child measures which kind of JDK it runs on; on DirtyChai this test shows
     * only that the lists are enough for the analysis, under a Policy that
     * grants the engine everything.  {@link #eachListHoldsWhatItsBlockNeeds}
     * is the one that fails for a wrong list there.
     */
    @Test
    public void theEngineLendsNoMoreThanItsPrivilegedScopesList() throws Exception {
        String output = ForkedJvm.run(Child.class.getName(), "nobody");
        boolean narrows = output.contains("NARROWS true");
        assertTrue(output, output.contains("CONTROL refused"));
        assertTrue(output, output.contains("JAR NON_COMPLIANT"));
        assertTrue(output, output.contains("FLAGGED 3"));
        assertTrue(output, output.contains(narrows ? "PROBE refused" : "PROBE granted"));
        assertTrue(output, output.contains(narrows ? "RESTRICTED refused" : "RESTRICTED answered NA"));
    }

    /**
     * A wrong name in either of the engine's limited {@code doPrivileged} lists
     * fails the analysis.  DirtyChai builds the domain of such a block with no
     * class loader and asks the Policy about it by code source, so an ordinary
     * policy hides a wrong list; this child's Policy grants such a domain of the
     * engine's and the platform's classes nothing, so only the list counts.
     */
    @Test
    public void eachListHoldsWhatItsBlockNeeds() throws Exception {
        // Elsewhere an unlisted permission passes on to the callers; the cases above cover that.
        boolean domainIdentity = true;
        try {
            Class.forName("java.security.DomainIdentity");
        } catch (ClassNotFoundException stockJdk) {
            domainIdentity = false;
        }
        Assume.assumeTrue("needs DirtyChai's loader-less domain for a limited block", domainIdentity);
        String output = ForkedJvm.run(Child.class.getName(), "lists");
        assertTrue(output, output.contains("CONTROL refused"));
        assertTrue(output, output.contains("JAR NON_COMPLIANT"));
        assertTrue(output, output.contains("FLAGGED 3"));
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
     * Makes, at each check for {@code createPrivateJarCopy}, a second check for
     * the probe permission with the same stack.
     */
    static final class ScopeProbe extends SecurityManager {
        @Override
        public void checkPermission(Permission permission) {
            super.checkPermission(permission);
            if (permission instanceof RuntimePermission && "createPrivateJarCopy".equals(permission.getName())) {
                try {
                    AccessController.checkPermission(new RuntimePermission("jgdms.test.probe"));
                    System.out.println("PROBE granted");
                } catch (SecurityException refused) {
                    System.out.println("PROBE refused");
                }
            }
        }
    }

    /**
     * Installs a SecurityManager whose Policy grants everything, except
     * {@code RuntimePermission("getClassLoader")} to the domain of these test
     * classes and, in "engine-denied" mode, to the engine's domain as well.
     */
    public static final class Child {
        public static void main(String[] args) throws Exception {
            if ("nobody".equals(args[0])) {
                nobody();
            }
            if ("lists".equals(args[0])) {
                lists();
            }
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

        /** Analyses for a caller that holds no permission; does not return. */
        private static void nobody() throws Exception {
            final JarAnalyzer analyzer = SupertypeResolutionTest.analyzer();
            final byte[][] flagged = {
                hostileException(),
                SupertypeResolutionTest.shape("HostileSql", "java/sql/SQLException"),
                SupertypeResolutionTest.shape("HostileEntry", "java/lang/Object", "net/jini/core/entry/Entry")
            };
            final AnalysisRequest request = new AnalysisRequest(
                    SupertypeResolutionTest.jarOf("HostileEntry", flagged[2]), "abc123", null);
            final byte[] restricted = SupertypeResolutionTest.shape("Restricted", "jdk/internal/misc/Unsafe");
            // DirtyChai asks the Policy about every domain, one built with fixed
            // permissions included, so the Policy is what has to refuse this one.
            final ProtectionDomain holdsNothing = new ProtectionDomain(null, new Permissions());
            Policy.setPolicy(new Policy() {
                @Override
                public boolean implies(ProtectionDomain domain, Permission permission) {
                    return domain != holdsNothing;
                }
            });
            System.setSecurityManager(new SecurityManager());
            AccessControlContext nobody = new AccessControlContext(new ProtectionDomain[]{ holdsNothing });
            AccessController.doPrivileged(new PrivilegedAction<Void>() {
                @Override
                public Void run() {
                    System.out.println(refused("jgdms.test.probe") ? "CONTROL refused" : "CONTROL granted");
                    // Does a list naming another permission hand this check on to the caller?
                    AccessController.doPrivileged(new PrivilegedAction<Void>() {
                        @Override
                        public Void run() {
                            System.out.println(new StringBuilder("NARROWS ")
                                    .append(refused("jgdms.test.probe")).toString());
                            return null;
                        }
                    }, null, new RuntimePermission("jgdms.test.other"));
                    return null;
                }
            }, nobody);
            System.setSecurityManager(new ScopeProbe());
            AccessController.doPrivileged(new PrivilegedExceptionAction<Void>() {
                @Override
                public Void run() throws Exception {
                    System.out.println(new StringBuilder("JAR ")
                            .append(analyzer.analyze(request).deriveVerdictType()).toString());
                    int count = 0;
                    for (byte[] classBytes : flagged) {
                        if (AtomicSerialComplianceVisitor.analyze(classBytes) == AtomicSerialVerdict.MISSING_CONSTRUCTOR) {
                            count++;
                        }
                    }
                    System.out.println(new StringBuilder("FLAGGED ").append(count).toString());
                    try {
                        System.out.println(new StringBuilder("RESTRICTED answered ")
                                .append(AtomicSerialComplianceVisitor.analyze(restricted)).toString());
                    } catch (SecurityException expected) {
                        System.out.println("RESTRICTED refused");
                    }
                    return null;
                }
            }, nobody);
            System.exit(0);
        }

        /** See {@link JdkSupertypeUnderSecurityManagerTest#eachListHoldsWhatItsBlockNeeds}; does not return. */
        private static void lists() throws Exception {
            final JarAnalyzer analyzer = SupertypeResolutionTest.analyzer();
            final byte[][] flagged = {
                hostileException(),
                SupertypeResolutionTest.shape("HostileSql", "java/sql/SQLException"),
                SupertypeResolutionTest.shape("HostileEntry", "java/lang/Object", "net/jini/core/entry/Entry")
            };
            final AnalysisRequest request = new AnalysisRequest(
                    SupertypeResolutionTest.jarOf("HostileEntry", flagged[2]), "abc123", null);
            // The engine, the platform classes it calls, and these tests for the control.
            final List<String> narrowed = Arrays.asList(location(JarAnalyzer.class),
                    location(PrivateJarCopy.class), location(Child.class));
            Policy.setPolicy(new Policy() {
                @Override
                public boolean implies(ProtectionDomain domain, Permission permission) {
                    CodeSource source = domain.getCodeSource();
                    // A block with no list has a loader-less domain too, with no
                    // permissions of its own; that one is left to the Policy.
                    return !(domain.getClassLoader() == null && domain.getPermissions() != null
                            && source != null && source.getLocation() != null
                            && narrowed.contains(source.getLocation().toString()));
                }
            });
            System.setSecurityManager(new SecurityManager());
            AccessController.doPrivileged(new PrivilegedAction<Void>() {
                @Override
                public Void run() {
                    System.out.println(refused("jgdms.test.probe") ? "CONTROL refused" : "CONTROL granted");
                    return null;
                }
            }, null, new RuntimePermission("jgdms.test.other"));
            System.out.println(new StringBuilder("JAR ")
                    .append(analyzer.analyze(request).deriveVerdictType()).toString());
            int count = 0;
            for (byte[] classBytes : flagged) {
                if (AtomicSerialComplianceVisitor.analyze(classBytes) == AtomicSerialVerdict.MISSING_CONSTRUCTOR) {
                    count++;
                }
            }
            System.out.println(new StringBuilder("FLAGGED ").append(count).toString());
            System.exit(0);
        }

        private static boolean refused(String runtimePermission) {
            try {
                AccessController.checkPermission(new RuntimePermission(runtimePermission));
                return false;
            } catch (SecurityException expected) {
                return true;
            }
        }

        private static String location(Class<?> type) {
            return type.getProtectionDomain().getCodeSource().getLocation().toString();
        }
    }
}
