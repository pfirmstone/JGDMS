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

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import au.net.zeus.jgdms.api.codebase.AnalysisException;
import au.net.zeus.jgdms.api.codebase.AnalysisRequest;
import au.net.zeus.jgdms.api.codebase.AtomicSerialVerdict;
import au.net.zeus.jgdms.api.codebase.JarAnalysisReport;
import au.net.zeus.jgdms.api.codebase.VerdictType;
import org.junit.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * A super type that is in neither the jar nor the JDK is asked of the engine's
 * own class loader (Opus and Fable reviews 2026-12-14, round 2, T2): a class that
 * is Serializable through a JGDMS platform type ({@code net.jini.core.entry.Entry}
 * extends {@code Serializable}) was NA, and its jar could derive COMPLIANT.
 * A super type the loader has and cannot link is no verdict at all; one it does
 * not have stays as it was (NA; open design question, STD-006 s5.5).
 *
 * <p>Runtime tier: fast (one RSA key; one JVM start for the linkage case).
 */
public class SupertypeResolutionTest {

    private static final String PKG = "au/net/zeus/jgdms/bae/test/";

    static byte[] shape(String name, String superName, String... interfaces) {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER,
                new StringBuilder(PKG).append(name).toString(), null, superName, interfaces);
        cw.visitEnd();
        return cw.toByteArray();
    }

    static byte[] jarOf(String name, byte[] classBytes) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (JarOutputStream jos = new JarOutputStream(baos)) {
            jos.putNextEntry(new JarEntry(new StringBuilder(PKG).append(name).append(".class").toString()));
            jos.write(classBytes);
            jos.closeEntry();
        }
        return baos.toByteArray();
    }

    static JarAnalyzer analyzer() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(1024);
        return new JarAnalyzer(kpg.generateKeyPair().getPrivate(), "SHA256withRSA");
    }

    /** End to end: a jar whose class implements {@code Entry} is NON_COMPLIANT, not COMPLIANT. */
    @Test
    public void aJarWhoseClassImplementsPlatformEntryIsNonCompliant() throws Exception {
        byte[] evil = shape("EvilEntry", "java/lang/Object", "net/jini/core/entry/Entry");
        JarAnalysisReport report = analyzer().analyze(new AnalysisRequest(jarOf("EvilEntry", evil), "abc123", null));
        assertEquals(AtomicSerialVerdict.MISSING_CONSTRUCTOR,
                report.getResults().get("au/net/zeus/jgdms/bae/test/EvilEntry").getAtomicVerdict());
        assertEquals(VerdictType.NON_COMPLIANT, report.deriveVerdictType());
    }

    /**
     * A super type the engine's loader finds and cannot link fails the analysis
     * (an {@code AnalysisException}); it is not "not Serializable".  The child
     * has a generated class {@code BrokenLinkage}, whose own super class does not
     * exist, on its class path, so the engine's real loader meets it.
     */
    @Test
    public void aSuperTypeTheEnginesLoaderCannotLinkFailsTheAnalysis() throws Exception {
        Path dir = Files.createTempDirectory("bae-t2-");
        try {
            File classFile = new File(new File(dir.toFile(), PKG), "BrokenLinkage.class");
            assertTrue(classFile.getParentFile().mkdirs());
            Files.write(classFile.toPath(), shape("BrokenLinkage", new StringBuilder(PKG).append("GoneBase").toString()));
            String output = ForkedJvm.runWithExtraClasspath(dir.toString(), Child.class.getName());
            assertTrue(output, output.contains("OK visitor failed"));
            assertTrue(output, output.contains("OK analysis failed"));
        } finally {
            deleteTree(dir.toFile());
        }
    }

    private static void deleteTree(File file) {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteTree(child);
            }
        }
        file.delete();
    }

    /** See {@link #aSuperTypeTheEnginesLoaderCannotLinkFailsTheAnalysis}. */
    public static final class Child {
        public static void main(String[] args) throws Exception {
            byte[] hostile = shape("Hostile", new StringBuilder(PKG).append("BrokenLinkage").toString());
            try {
                Class.forName("au.net.zeus.jgdms.bae.test.BrokenLinkage", false, Child.class.getClassLoader());
                System.out.println("FAIL the control class linked");
                System.exit(1);
            } catch (LinkageError control) {
                // the control: BrokenLinkage is found and cannot be linked
            }
            try {
                AtomicSerialVerdict verdict = AtomicSerialComplianceVisitor.analyze(hostile);
                System.out.println(new StringBuilder("FAIL the visitor answered ").append(verdict).toString());
                System.exit(1);
            } catch (AtomicSerialComplianceVisitor.UnresolvableSupertypeException expected) {
                System.out.println("OK visitor failed");
            }
            try {
                analyzer().analyze(new AnalysisRequest(jarOf("Hostile", hostile), "abc123", null));
                System.out.println("FAIL the analysis issued a report");
                System.exit(1);
            } catch (AnalysisException expected) {
                System.out.println("OK analysis failed");
            }
            System.exit(0);
        }
    }
}
