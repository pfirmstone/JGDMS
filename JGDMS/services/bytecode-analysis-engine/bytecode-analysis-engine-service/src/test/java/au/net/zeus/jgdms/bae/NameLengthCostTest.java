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

import au.net.zeus.jgdms.api.codebase.AnalysisRequest;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * What an analysis costs must not grow with the length of the names in a
 * class file times the number of places that use them: a class file names one
 * long string from any number of methods and calls at a few bytes each.
 *
 * <p>The cost is read as the bytes the analysing thread allocates in
 * {@code JarAnalyzer.analyze}, which the JVM counts exactly; it is not timed.
 * Each jar here made the thread allocate more than 110 MB before the review of
 * 2026-12-23, and a few MB after it.  The bound of 32 MB is between the two on
 * purpose.  A JVM that does not count a thread's allocations skips these
 * tests.  Runtime tier: fast.
 */
public class NameLengthCostTest {

    private static final int LONG = 60000;
    private static final int USES = 2000;
    private static final long BOUND = 32L << 20;

    private static PrivateKey key;

    @BeforeClass
    public static void makeKey() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(1024);
        key = kpg.generateKeyPair().getPrivate();
    }

    private static String repeat(char c, int n) {
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) {
            sb.append(c);
        }
        return sb.toString();
    }

    private static String numbered(String prefix, int i) {
        return new StringBuilder(prefix).append(i).toString();
    }

    /** The bytes the calling thread has allocated so far, or -1 where the JVM does not say. */
    private static long allocated() {
        try {
            Object bean = ManagementFactory.getThreadMXBean();
            return ((Long) Class.forName("com.sun.management.ThreadMXBean")
                    .getMethod("getThreadAllocatedBytes", long.class)
                    .invoke(bean, Long.valueOf(Thread.currentThread().getId()))).longValue();
        } catch (Exception notCounted) {
            return -1;
        }
    }

    private static byte[] jarOf(String className, byte[] classBytes) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        JarOutputStream jos = new JarOutputStream(baos);
        jos.putNextEntry(new JarEntry(new StringBuilder(className).append(".class").toString()));
        jos.write(classBytes);
        jos.closeEntry();
        jos.close();
        return baos.toByteArray();
    }

    /** Analyses a jar of the one class and returns what the analysing thread allocated meanwhile. */
    static long allocatedByAnalysing(String className, byte[] classBytes) throws Exception {
        byte[] jar = jarOf(className, classBytes);
        JarAnalyzer analyzer = new JarAnalyzer(key, "SHA256withRSA");
        // Once before, so that what the first analysis of a JVM loads is not counted.
        analyzer.analyze(new AnalysisRequest(jarOf("w/Warm", emptyClass("w/Warm")), "abc123", null));
        long before = allocated();
        Assume.assumeTrue("this JVM does not count a thread's allocations", before >= 0);
        analyzer.analyze(new AnalysisRequest(jar, "abc123", null));
        return allocated() - before;
    }

    private static byte[] emptyClass(String name) {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, name, null, "java/lang/Object", null);
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static void assertBounded(String what, long allocated) {
        assertTrue(new StringBuilder(what).append(": the analysis allocated ").append(allocated >> 20)
                .append(" MB").toString(), allocated < BOUND);
    }

    /** One method that calls, 2,000 times, one method of a class whose name has 60,000 characters. */
    @Test
    public void manyCallsOfOneLongName() throws Exception {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, "b/B", null, "java/lang/Object", null);
        String owner = new StringBuilder("x/").append(repeat('y', LONG)).toString();
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_STATIC, "m", "()V", null, null);
        mv.visitCode();
        for (int j = 0; j < USES; j++) {
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, owner, "t", "()V", false);
        }
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        cw.visitEnd();
        assertBounded("2,000 calls of one long name", allocatedByAnalysing("b/B", cw.toByteArray()));
    }

    /** 2,000 methods that share one descriptor of 60,000 characters. */
    @Test
    public void manyMethodsOfOneLongDescriptor() throws Exception {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER | Opcodes.ACC_ABSTRACT, "a/A", null,
                "java/lang/Object", null);
        String descriptor = new StringBuilder("(L").append(repeat('x', LONG)).append(";)V").toString();
        for (int i = 0; i < USES; i++) {
            cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, numbered("m", i), descriptor, null, null)
                    .visitEnd();
        }
        cw.visitEnd();
        assertBounded("2,000 methods of one long descriptor", allocatedByAnalysing("a/A", cw.toByteArray()));
    }

    /**
     * An initialiser that calls 2,000 methods of a class whose name has 60,000
     * characters: the search from it asks of each whether it is a sink.
     */
    @Test
    public void aSearchThatReachesManyMethodsOfOneLongName() throws Exception {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, "s/S", null, "java/lang/Object", null);
        String owner = new StringBuilder("x/").append(repeat('y', LONG)).toString();
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
        mv.visitCode();
        for (int j = 0; j < USES; j++) {
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, owner, numbered("t", j), "()V", false);
        }
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        cw.visitEnd();
        assertBounded("a search that reaches 2,000 methods of one long name",
                allocatedByAnalysing("s/S", cw.toByteArray()));
    }

    private static final String GET_ARG = "Lorg/apache/river/api/io/AtomicSerial$GetArg;";

    /**
     * 2,000 static methods that take a {@code GetArg} and share one descriptor
     * of 60,000 characters: each is a check-method candidate, kept by name and
     * descriptor.
     */
    @Test
    public void manyCheckMethodCandidatesOfOneLongDescriptor() throws Exception {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, "c/C", null, "java/lang/Object", null);
        String descriptor = new StringBuilder("(").append(GET_ARG).append("L").append(repeat('x', LONG))
                .append(";)V").toString();
        for (int i = 0; i < USES; i++) {
            cw.visitMethod(Opcodes.ACC_STATIC | Opcodes.ACC_NATIVE, numbered("m", i), descriptor, null, null)
                    .visitEnd();
        }
        cw.visitEnd();
        assertBounded("2,000 check-method candidates of one long descriptor",
                allocatedByAnalysing("c/C", cw.toByteArray()));
    }

    /** A {@code (GetArg)} constructor that calls one static method 2,000 times before {@code super()}. */
    private static byte[] constructorOfManyCalls(String name, String descriptor) {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, "e/E", null, "java/lang/Object", null);
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>",
                new StringBuilder("(").append(GET_ARG).append(")V").toString(), null, null);
        mv.visitCode();
        for (int j = 0; j < USES; j++) {
            mv.visitVarInsn(Opcodes.ALOAD, 1);
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, "e/E", name, descriptor, false);
        }
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(2, 2);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    /** The static method's name has 60,000 characters: each call is a candidate, kept by name and descriptor. */
    @Test
    public void aConstructorOfManyCallsOfOneLongName() throws Exception {
        assertBounded("a constructor of 2,000 calls of one long name", allocatedByAnalysing("e/E",
                constructorOfManyCalls(repeat('n', LONG),
                        new StringBuilder("(").append(GET_ARG).append(")V").toString())));
    }

    /** The static method's descriptor has 60,000 arguments: each call counts them. */
    @Test
    public void aConstructorOfManyCallsOfOneLongDescriptor() throws Exception {
        assertBounded("a constructor of 2,000 calls of one long descriptor", allocatedByAnalysing("e/E",
                constructorOfManyCalls("check",
                        new StringBuilder("(").append(GET_ARG).append(repeat('I', LONG)).append(")V").toString())));
    }

    /**
     * A key that holds no joined copy must still hash, compare and order as
     * its joined form does, and then by owner and name: every pair of keys
     * whose parts come from a small set chosen so that parts of one key are
     * prefixes of another's and slashes fall inside parts.  This holds before
     * and after the change; it is here to hold the rewrite to it.
     */
    @Test
    public void aKeyHashesAndOrdersAsItsJoinedForm() {
        String[] parts = { "", "a", "/", "b", "aa", "a/", "/a", "//", "ab", "a/b" };
        List<MethodKey> keys = new ArrayList<MethodKey>();
        for (String owner : parts) {
            for (String name : parts) {
                for (String descriptor : parts) {
                    keys.add(new MethodKey(owner, name, descriptor));
                }
            }
        }
        for (MethodKey first : keys) {
            String joined = new StringBuilder(first.owner).append('/').append(first.name).append('/')
                    .append(first.descriptor).toString();
            assertEquals(joined, first.toString());
            assertEquals(joined, joined.hashCode(), first.hashCode());
            for (MethodKey second : keys) {
                int expected = joined.compareTo(second.toString());
                if (expected == 0) {
                    expected = first.owner.compareTo(second.owner);
                }
                if (expected == 0) {
                    expected = first.name.compareTo(second.name);
                }
                int order = first.compareTo(second);
                if (Integer.signum(expected) != Integer.signum(order) || (order == 0) != first.equals(second)) {
                    org.junit.Assert.fail(new StringBuilder("[").append(first.owner).append("] [").append(first.name)
                            .append("] [").append(first.descriptor).append("] against [").append(second.owner)
                            .append("] [").append(second.name).append("] [").append(second.descriptor)
                            .append("]: ").append(order).append(", expected the sign of ").append(expected)
                            .toString());
                }
            }
        }
    }

    /** The hash code of the joined form, for parts of many lengths. */
    @Test
    public void aKeyOfLongPartsHashesAsItsJoinedForm() {
        Random random = new Random(20261223L);
        int[] lengths = { 0, 1, 2, 31, 32, 33, 255, 1000, 65535 };
        for (int ownerLength : lengths) {
            for (int nameLength : lengths) {
                for (int descriptorLength : lengths) {
                    String owner = randomString(random, ownerLength);
                    String name = randomString(random, nameLength);
                    String descriptor = randomString(random, descriptorLength);
                    String joined = new StringBuilder(owner).append('/').append(name).append('/').append(descriptor)
                            .toString();
                    assertEquals(joined.hashCode(), new MethodKey(owner, name, descriptor).hashCode());
                }
            }
        }
    }

    private static String randomString(Random random, int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append((char) ('!' + random.nextInt(90)));
        }
        return sb.toString();
    }
}
