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
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URLConnection;
import java.net.URLStreamHandler;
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
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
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

    // ------------------------------------------------------------------
    // A class file in the jar does not answer for a type the client takes from elsewhere
    // (Fable review 2026-12-14, round 3)
    // ------------------------------------------------------------------

    /** A class file that declares {@code internalName} as its own name, whatever path it is stored under. */
    static byte[] shapeNamed(String internalName, int access, String superName, String... interfaces) {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V11, access, internalName, null, superName, interfaces);
        cw.visitEnd();
        return cw.toByteArray();
    }

    static byte[] jarOfEntries(String[] entryNames, byte[][] contents) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (JarOutputStream jos = new JarOutputStream(baos)) {
            for (int i = 0; i < entryNames.length; i++) {
                jos.putNextEntry(new JarEntry(entryNames[i]));
                jos.write(contents[i]);
                jos.closeEntry();
            }
        }
        return baos.toByteArray();
    }

    /**
     * The jar carries a class file that declares itself {@code java/util/ArrayList}
     * and is not Serializable.  No class loader but the JDK's defines
     * {@code java.*}, so at the client the subclass extends the real ArrayList and
     * is Serializable.  The jar's copy was taken as the answer and the JDK was
     * never asked: the subclass was NA and the jar COMPLIANT.
     */
    @Test
    public void aClassFileInTheJarNamedAsAJdkTypeDoesNotHideThatTheJdkTypeIsSerializable() throws Exception {
        byte[] gadget = shape("ListGadget", "java/util/ArrayList");
        byte[] decoy = shapeNamed("java/util/ArrayList", Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, "java/lang/Object");
        byte[] jar = jarOfEntries(
                new String[]{ "au/net/zeus/jgdms/bae/test/ListGadget.class", "java/util/ArrayList.class" },
                new byte[][]{ gadget, decoy });
        JarAnalysisReport report = analyzer().analyze(new AnalysisRequest(jar, "abc123", null));
        assertEquals(AtomicSerialVerdict.MISSING_CONSTRUCTOR,
                report.getResults().get("au/net/zeus/jgdms/bae/test/ListGadget").getAtomicVerdict());
        assertEquals(VerdictType.NON_COMPLIANT, report.deriveVerdictType());
    }

    /**
     * As above for a JGDMS platform type, with the class file stored under a path
     * that is not its name (so no loader could ever define it from this jar): it
     * declares itself {@code net/jini/core/entry/Entry}, an interface that extends
     * nothing.  The client's loader asks its parent first and gets the real
     * {@code Entry}, which extends {@code Serializable}.
     */
    @Test
    public void aClassFileInTheJarNamedAsAPlatformTypeDoesNotHideThatThePlatformTypeIsSerializable() throws Exception {
        byte[] gadget = shape("EntryGadget", "java/lang/Object", "net/jini/core/entry/Entry");
        byte[] decoy = shapeNamed("net/jini/core/entry/Entry",
                Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT, "java/lang/Object");
        byte[] jar = jarOfEntries(
                new String[]{ "au/net/zeus/jgdms/bae/test/EntryGadget.class", "au/net/zeus/jgdms/bae/test/Decoy.class" },
                new byte[][]{ gadget, decoy });
        JarAnalysisReport report = analyzer().analyze(new AnalysisRequest(jar, "abc123", null));
        assertEquals(AtomicSerialVerdict.MISSING_CONSTRUCTOR,
                report.getResults().get("au/net/zeus/jgdms/bae/test/EntryGadget").getAtomicVerdict());
        assertEquals(VerdictType.NON_COMPLIANT, report.deriveVerdictType());
    }

    /**
     * As above with the stub stored at the path of the type it is named as, where
     * a loader that prefers it would find it (Opus review 2026-12-14, round 3).
     * Which copy the client takes is not knowable to the engine, so the
     * platform's Serializable one still decides.
     */
    @Test
    public void aStubOfAPlatformTypeAtItsOwnPathDoesNotHideThatItIsSerializable() throws Exception {
        byte[] gadget = shape("OwnPathGadget", "java/lang/Object", "net/jini/core/entry/Entry");
        byte[] stub = shapeNamed("net/jini/core/entry/Entry",
                Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT, "java/lang/Object");
        byte[] jar = jarOfEntries(
                new String[]{ "au/net/zeus/jgdms/bae/test/OwnPathGadget.class", "net/jini/core/entry/Entry.class" },
                new byte[][]{ gadget, stub });
        JarAnalysisReport report = analyzer().analyze(new AnalysisRequest(jar, "abc123", null));
        assertEquals(AtomicSerialVerdict.MISSING_CONSTRUCTOR,
                report.getResults().get("au/net/zeus/jgdms/bae/test/OwnPathGadget").getAtomicVerdict());
        assertEquals(VerdictType.NON_COMPLIANT, report.deriveVerdictType());
    }

    /**
     * The control: a super class that only the jar has, and that is not
     * Serializable, still leaves its subclass NA and the jar COMPLIANT, so the two
     * refusals above are the hidden type's and not a refusal of every jar that
     * has a class hierarchy of its own.
     */
    @Test
    public void aSuperClassOnlyTheJarHasThatIsNotSerializableStaysNA() throws Exception {
        byte[] sub = shape("PlainSub", "au/net/zeus/jgdms/bae/test/JarOnlyBase");
        byte[] base = shape("JarOnlyBase", "java/lang/Object");
        byte[] jar = jarOfEntries(
                new String[]{ "au/net/zeus/jgdms/bae/test/PlainSub.class", "au/net/zeus/jgdms/bae/test/JarOnlyBase.class" },
                new byte[][]{ sub, base });
        JarAnalysisReport report = analyzer().analyze(new AnalysisRequest(jar, "abc123", null));
        assertEquals(AtomicSerialVerdict.NA,
                report.getResults().get("au/net/zeus/jgdms/bae/test/PlainSub").getAtomicVerdict());
        assertEquals(VerdictType.COMPLIANT, report.deriveVerdictType());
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

    /**
     * A lookup that failed is not an answer.  {@code URLClassLoader} reports a
     * class it has and cannot read as a {@code ClassNotFoundException} carrying
     * the {@code IOException}; that was taken for "there is no such class", so a
     * read fault on the engine's host made a Serializable super type NA and the
     * jar COMPLIANT (Opus review 2026-12-14, round 3).  The fixture is the real
     * JDK loader over a resource that opens and cannot be read.
     */
    @Test
    public void aClassTheLoaderHasAndCannotReadIsNotTakenForAbsent() throws Exception {
        URLStreamHandler faulty = new URLStreamHandler() {
            @Override
            protected URLConnection openConnection(final URL url) {
                return new URLConnection(url) {
                    @Override
                    public void connect() {
                    }

                    @Override
                    public InputStream getInputStream() throws IOException {
                        if (!url.getPath().endsWith("/Unreadable.class")) {
                            throw new FileNotFoundException(url.toString());
                        }
                        return new InputStream() {
                            @Override
                            public int read() throws IOException {
                                throw new IOException("read fault");
                            }
                        };
                    }
                };
            }
        };
        URLClassLoader loader = new URLClassLoader(
                new URL[]{ new URL("jgdmsfault", null, -1, "/classes/", faulty) }, null);
        try {
            try {
                Class.forName("fault.Unreadable", false, loader);
                fail("the fixture did not fail");
            } catch (ClassNotFoundException e) {
                assertTrue(String.valueOf(e.getCause()),
                        e.getCause() instanceof IOException);
            }
            try {
                Class<?> answer = AtomicSerialComplianceVisitor.loadOrNull("fault.Unreadable", loader);
                fail(new StringBuilder("a class that could not be read was answered with ").append(answer).toString());
            } catch (AtomicSerialComplianceVisitor.UnresolvableSupertypeException expected) {
                // no answer, so no verdict
            }
            assertNull("the control: a name the same loader does not have is absent",
                    AtomicSerialComplianceVisitor.loadOrNull("fault.Absent", loader));
        } finally {
            loader.close();
        }
    }

    /**
     * The same for the loader the engine has when it is deployed.  The service
     * starter gives a service an {@code ExportClassLoader}, which is JGDMS's own
     * {@code RFC3986URLClassLoader}, and that loader reported a jar entry it had
     * and could not read as a bare {@code ClassNotFoundException}: the rule above
     * read that as "there is no such class", so the test above passed while the
     * deployed engine still answered NA (Fable review 2026-12-23; measured).  The
     * fixture is that loader over a jar whose class entry is there and does not
     * inflate.
     */
    @Test
    public void aClassTheServiceLoaderHasAndCannotReadIsNotTakenForAbsent() throws Exception {
        String entryName = "fault/Unreadable.class";
        File jar = Files.createTempFile("bae-unreadable-", ".jar").toFile();
        Files.write(jar.toPath(), jarWithAnEntryThatDoesNotInflate(entryName));
        try (java.util.jar.JarFile control = new java.util.jar.JarFile(jar)) {
            InputStream in = control.getInputStream(control.getJarEntry(entryName));
            try {
                in.read(new byte[64]);
                fail("control: the fixture's entry can be read");
            } catch (IOException expected) {
                // the entry is there and does not inflate
            } finally {
                in.close();
            }
        }
        org.apache.river.api.net.RFC3986URLClassLoader loader = new org.apache.river.api.net.RFC3986URLClassLoader(
                new URL[]{ jar.toURI().toURL() }, null);
        try {
            try {
                Class<?> answer = AtomicSerialComplianceVisitor.loadOrNull("fault.Unreadable", loader);
                fail(new StringBuilder("a class the service loader has and could not read was taken for absent, answer: ")
                        .append(answer).toString());
            } catch (AtomicSerialComplianceVisitor.UnresolvableSupertypeException expected) {
                assertTrue(String.valueOf(expected.getCause().getCause()),
                        expected.getCause().getCause() instanceof IOException);
            }
            assertNull("the control: a name the same loader does not have is absent",
                    AtomicSerialComplianceVisitor.loadOrNull("fault.Absent", loader));
        } finally {
            loader.close();
            jar.delete();
        }
    }

    /**
     * The same when that loader cannot open a jar of its path at all: it dropped
     * the jar and every type in it read as absent (review rounds 4 and 5).
     * Runtime tier: fast.
     */
    @Test
    public void aTypeInAJarTheServiceLoaderCannotOpenIsNotTakenForAbsent() throws Exception {
        File jar = Files.createTempFile("bae-unopenable-", ".jar").toFile();
        Files.write(jar.toPath(), new byte[]{ 'n', 'o', 't', ' ', 'z', 'i', 'p' });
        org.apache.river.api.net.RFC3986URLClassLoader loader = new org.apache.river.api.net.RFC3986URLClassLoader(
                new URL[]{ jar.toURI().toURL() }, null);
        try {
            Class<?> answer = AtomicSerialComplianceVisitor.loadOrNull("fault.Anything", loader);
            fail(new StringBuilder("a type the service loader could not look for was taken for absent, answer: ")
                    .append(answer).toString());
        } catch (AtomicSerialComplianceVisitor.UnresolvableSupertypeException expected) {
            assertTrue(String.valueOf(expected.getCause().getCause()),
                    expected.getCause().getCause() instanceof IOException);
        } finally {
            loader.close();
            jar.delete();
        }
    }

    /**
     * A loader whose {@code ClassNotFoundException} is its own cause: the walk
     * of the causes ends, and the type is not taken for absent (Fable r4 M2:
     * without the cycle guard nothing failed).  Runtime tier: fast.
     */
    @Test(timeout = 10000)
    public void aCyclicCauseChainEndsTheWalk() {
        ClassLoader loader = new ClassLoader(null) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                throw new ClassNotFoundException(name) {
                    private static final long serialVersionUID = 1L;

                    @Override
                    public synchronized Throwable getCause() {
                        return this;
                    }
                };
            }
        };
        try {
            Class<?> answer = AtomicSerialComplianceVisitor.loadOrNull("fault.Cyclic", loader);
            fail(new StringBuilder("taken for absent, answer: ").append(answer).toString());
        } catch (AtomicSerialComplianceVisitor.UnresolvableSupertypeException expected) {
            // no answer
        }
    }

    /** A jar of one entry whose compressed data no inflater accepts. */
    private static byte[] jarWithAnEntryThatDoesNotInflate(String entryName) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (JarOutputStream jos = new JarOutputStream(bytes)) {
            jos.putNextEntry(new JarEntry(entryName));
            jos.write(new byte[512]);
            jos.closeEntry();
        }
        byte[] jar = bytes.toByteArray();
        // The entry's data follows its local header: 30 bytes, the name, the extra field.
        int nameLength = (jar[26] & 0xFF) | ((jar[27] & 0xFF) << 8);
        int extraLength = (jar[28] & 0xFF) | ((jar[29] & 0xFF) << 8);
        // A final block of the reserved block type 3.
        jar[30 + nameLength + extraLength] = 0x07;
        return jar;
    }

    /**
     * A cause does not by itself mean failure: a delegating loader may wrap one
     * "no such class" in another (JGDMS's OSGi {@code BundleDelegatingClassLoader}
     * does, for every name nobody has).  Absence is a chain of nothing but
     * {@code ClassNotFoundException}; anything else in it is a failed lookup.
     */
    @Test
    public void anAbsenceWrappedInAnAbsenceIsStillAbsence() throws Exception {
        ClassLoader wrapping = new ClassLoader(null) {
            @Override
            protected Class<?> findClass(String name) throws ClassNotFoundException {
                ClassNotFoundException inner = name.endsWith("Failed")
                        ? new ClassNotFoundException(name, new IOException("read fault"))
                        : new ClassNotFoundException(name);
                throw new ClassNotFoundException(name, inner);
            }
        };
        assertNull(AtomicSerialComplianceVisitor.loadOrNull("wrapped.Absent", wrapping));
        try {
            AtomicSerialComplianceVisitor.loadOrNull("wrapped.Failed", wrapping);
            fail("an I/O failure under two ClassNotFoundExceptions was taken for absence");
        } catch (AtomicSerialComplianceVisitor.UnresolvableSupertypeException expected) {
            // no answer
        }
    }

    /**
     * The loaders the engine asks give no cause for a name they do not have, so
     * the rule above refuses no jar on their account.
     */
    @Test
    public void theJdkLoadersSayPlainlyThatAClassIsAbsent() throws Exception {
        ClassLoader application = ClassLoader.getSystemClassLoader();
        ClassLoader[] loaders = { application, application.getParent(), null,
            AtomicSerialComplianceVisitor.class.getClassLoader() };
        for (ClassLoader loader : loaders) {
            assertNull(AtomicSerialComplianceVisitor.loadOrNull("zz.jgdms.Absent", loader));
            assertNull(AtomicSerialComplianceVisitor.loadOrNull("java.zz.Absent", loader));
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

    // ------------------------------------------------------------------
    // What a jar's super type names may cost the engine (Fable review 2026-12-14, round 3)
    // ------------------------------------------------------------------

    private static String[] absentNames(int count) {
        String[] names = new String[count];
        for (int i = 0; i < count; i++) {
            names[i] = new StringBuilder("zz/jgdmsbudget/N").append(i).toString();
        }
        return names;
    }

    /**
     * A jar whose classes name more distinct super types than the budget gets no
     * verdict.  Each name nobody has costs a failed class load and an entry the
     * class loaders keep for good (measured: see
     * {@code AtomicSerialComplianceVisitor.MAX_SUPERTYPE_NAMES_ASKED}); nothing
     * bounded how many a jar could name, and this jar got a report.  Runtime
     * tier: moderate (the budget's worth of failed class loads, about 2 s).
     */
    @Test
    public void aJarNamingMoreDistinctSuperTypesThanTheBudgetGetsNoVerdict() throws Exception {
        byte[] wide = shape("TooWide", "java/lang/Object",
                absentNames(AtomicSerialComplianceVisitor.MAX_SUPERTYPE_NAMES_ASKED + 1));
        try {
            JarAnalysisReport report = analyzer().analyze(new AnalysisRequest(jarOf("TooWide", wide), "abc123", null));
            fail(new StringBuilder("a jar over the super type budget got a report: ")
                    .append(report.deriveVerdictType()).toString());
        } catch (AnalysisException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("distinct super types"));
        }
    }

    /**
     * The control: the budget counts distinct names in the jar, not questions.
     * Two classes that name the same 15,000 absent interfaces ask 30,000
     * questions about 15,000 names, which is under the budget: the jar gets its
     * report, so the refusal above is the budget's and a name is asked once.
     */
    @Test
    public void theSuperTypeBudgetCountsDistinctNamesNotQuestions() throws Exception {
        int shared = AtomicSerialComplianceVisitor.MAX_SUPERTYPE_NAMES_ASKED * 3 / 4;
        byte[] one = shape("WideOne", "java/lang/Object", absentNames(shared));
        byte[] two = shape("WideTwo", "java/lang/Object", absentNames(shared));
        byte[] jar = jarOfEntries(
                new String[]{ "au/net/zeus/jgdms/bae/test/WideOne.class", "au/net/zeus/jgdms/bae/test/WideTwo.class" },
                new byte[][]{ one, two });
        JarAnalysisReport report = analyzer().analyze(new AnalysisRequest(jar, "abc123", null));
        assertEquals(AtomicSerialVerdict.NA,
                report.getResults().get("au/net/zeus/jgdms/bae/test/WideTwo").getAtomicVerdict());
        assertEquals(VerdictType.COMPLIANT, report.deriveVerdictType());
    }

    // ------------------------------------------------------------------
    // Which loader is asked, and that asking runs no code (Fable review 2026-12-14, round 3)
    // ------------------------------------------------------------------

    /** Set by the static initialiser of the generated class {@code InitProbe}. */
    static final String INIT_PROPERTY = "jgdms.bae.test.initProbeInitialised";

    private static void writeClass(Path dir, String internalName, byte[] classBytes) throws Exception {
        File classFile = new File(dir.toFile(), new StringBuilder(internalName).append(".class").toString());
        classFile.getParentFile().mkdirs();
        Files.write(classFile.toPath(), classBytes);
    }

    /** A Serializable class whose static initialiser sets {@link #INIT_PROPERTY}. */
    private static byte[] initProbe() {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER,
                "au/net/zeus/jgdms/bae/test/InitProbe", null, "java/lang/Object",
                new String[]{ "java/io/Serializable" });
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
        mv.visitCode();
        mv.visitLdcInsn(INIT_PROPERTY);
        mv.visitLdcInsn("true");
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/System", "setProperty",
                "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;", false);
        mv.visitInsn(Opcodes.POP);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(2, 0);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    /**
     * A {@code javax.*} super type is not always the JDK's: an extension on the
     * class path ({@code javax.jms}, {@code javax.servlet}, ...) is in the
     * engine's loader and not in the platform loader.  Such a name was asked of
     * the platform loader only, came back absent, and the class was NA although
     * the engine could have decided it.  The child has a generated Serializable
     * class {@code javax.jgdmstest.SerialBase} on its class path.
     */
    @Test
    public void aJavaxSuperTypeTheJdkDoesNotHaveIsAskedOfTheEnginesLoader() throws Exception {
        Path dir = Files.createTempDirectory("bae-r3-javax-");
        try {
            writeClass(dir, "javax/jgdmstest/SerialBase", shapeNamed("javax/jgdmstest/SerialBase",
                    Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, "java/lang/Object", "java/io/Serializable"));
            String output = ForkedJvm.runWithExtraClasspath(dir.toString(), LoaderChild.class.getName(), "javax");
            assertTrue(output, output.contains("OK javax type decided"));
            assertTrue(output, output.contains("OK jar refused"));
            assertTrue(output, output.contains("OK absent javax type undecided"));
        } finally {
            deleteTree(dir.toFile());
        }
    }

    /**
     * The super type's name comes from the jar under analysis, and the class it
     * names is one of the engine's own class path.  It is loaded to be asked and
     * must never be initialised: its static initialiser would run in the engine,
     * chosen by whoever wrote the jar.  With {@code Class.forName(name, true,
     * loader)} no test failed (mutant R8, r3/logs/mut_R8.log: 93 run, 0 failed).
     */
    @Test
    public void aSuperTypeIsAskedWithoutBeingInitialised() throws Exception {
        Path dir = Files.createTempDirectory("bae-r3-init-");
        try {
            writeClass(dir, "au/net/zeus/jgdms/bae/test/InitProbe", initProbe());
            String output = ForkedJvm.runWithExtraClasspath(dir.toString(), LoaderChild.class.getName(), "init");
            assertTrue(output, output.contains("OK probe decided"));
            assertTrue(output, output.contains("OK not initialised"));
            assertTrue(output, output.contains("OK control initialises"));
        } finally {
            deleteTree(dir.toFile());
        }
    }

    /** See {@link #aJavaxSuperTypeTheJdkDoesNotHaveIsAskedOfTheEnginesLoader} and {@link #aSuperTypeIsAskedWithoutBeingInitialised}. */
    public static final class LoaderChild {
        public static void main(String[] args) throws Exception {
            ClassLoader engineLoader = AtomicSerialComplianceVisitor.class.getClassLoader();
            if ("javax".equals(args[0])) {
                // the control: the fixture is on the engine's class path and is Serializable
                Class<?> base = Class.forName("javax.jgdmstest.SerialBase", false, engineLoader);
                if (!java.io.Serializable.class.isAssignableFrom(base)) {
                    System.out.println("FAIL the fixture is not Serializable");
                    System.exit(1);
                }
                byte[] hostile = shape("JavaxHostile", "javax/jgdmstest/SerialBase");
                AtomicSerialVerdict verdict = AtomicSerialComplianceVisitor.analyze(hostile);
                System.out.println(verdict == AtomicSerialVerdict.MISSING_CONSTRUCTOR ? "OK javax type decided"
                        : new StringBuilder("FAIL the subclass of a Serializable javax type is ").append(verdict).toString());
                JarAnalysisReport report = analyzer().analyze(
                        new AnalysisRequest(jarOf("JavaxHostile", hostile), "abc123", null));
                System.out.println(report.deriveVerdictType() == VerdictType.NON_COMPLIANT ? "OK jar refused"
                        : new StringBuilder("FAIL the jar derives ").append(report.deriveVerdictType()).toString());
                // the control: a javax name nobody has is still undecided, so not every javax name is flagged
                AtomicSerialVerdict absent = AtomicSerialComplianceVisitor.analyze(
                        shape("JavaxAbsent", "javax/jgdmstest/Absent"));
                System.out.println(absent == AtomicSerialVerdict.NA ? "OK absent javax type undecided"
                        : new StringBuilder("FAIL an absent javax type gave ").append(absent).toString());
            } else {
                AtomicSerialVerdict verdict = AtomicSerialComplianceVisitor.analyze(
                        shape("InitHostile", "au/net/zeus/jgdms/bae/test/InitProbe"));
                // MISSING_CONSTRUCTOR shows the probe class was found, loaded and asked
                System.out.println(verdict == AtomicSerialVerdict.MISSING_CONSTRUCTOR ? "OK probe decided"
                        : new StringBuilder("FAIL the subclass of the probe is ").append(verdict).toString());
                System.out.println(System.getProperty(INIT_PROPERTY) == null ? "OK not initialised"
                        : "FAIL the super type was initialised by the analysis");
                // the control: initialising the probe does set the property, so the line above can fail
                Class.forName("au.net.zeus.jgdms.bae.test.InitProbe", true, engineLoader);
                System.out.println("true".equals(System.getProperty(INIT_PROPERTY)) ? "OK control initialises"
                        : "FAIL the control did not initialise the probe");
            }
            System.exit(0);
        }
    }
}
