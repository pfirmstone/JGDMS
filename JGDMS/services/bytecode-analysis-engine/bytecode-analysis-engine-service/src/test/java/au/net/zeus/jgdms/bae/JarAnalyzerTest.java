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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.HashMap;
import java.util.Set;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.jar.JarFile;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import org.apache.river.api.net.RFC3986URLClassLoader;
import java.util.zip.ZipInputStream;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import au.net.zeus.jgdms.api.codebase.AnalysisException;
import au.net.zeus.jgdms.api.codebase.AnalysisRequest;
import au.net.zeus.jgdms.api.codebase.AtomicSerialVerdict;
import au.net.zeus.jgdms.api.codebase.ClassAnalysisResult;
import au.net.zeus.jgdms.api.codebase.ClinitVerdict;
import au.net.zeus.jgdms.api.codebase.ConstrainableProxyVerdict;
import au.net.zeus.jgdms.api.codebase.JarAnalysisReport;
import au.net.zeus.jgdms.api.codebase.VerdictType;
import org.objectweb.asm.Attribute;
import org.objectweb.asm.ByteVector;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;

/**
 * Unit tests for {@link JarAnalyzer}, focusing on the
 * {@code META-INF/PERMISSIONS.LIST} parsing feature.
 *
 * <p>Each test constructs a minimal in-memory JAR (using {@link JarOutputStream}
 * with ASM-generated class bytes) and verifies that
 * {@link JarAnalysisReport#getDeclaredPermissions()} returns the expected
 * content.
 *
 * @author Peter Firmstone
 * @author GitHub Copilot
 */
public class JarAnalyzerTest {

    private static final String SIG_ALGORITHM = "SHA256withRSA";
    private static final String HASH = "abc123";

    private JarAnalyzer analyzer;

    @Before
    public void setUp() throws NoSuchAlgorithmException {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(1024);
        KeyPair kp = kpg.generateKeyPair();
        analyzer = new JarAnalyzer(kp.getPrivate(), SIG_ALGORITHM);
    }

    // =========================================================================
    // Constructor guards
    // =========================================================================

    @Test(expected = NullPointerException.class)
    public void testConstructorNullPrivateKeyThrowsNPE() {
        new JarAnalyzer(null, SIG_ALGORITHM);
    }

    @Test(expected = NullPointerException.class)
    public void testConstructorNullAlgorithmThrowsNPE() throws NoSuchAlgorithmException {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(1024);
        new JarAnalyzer(kpg.generateKeyPair().getPrivate(), null);
    }

    // =========================================================================
    // PERMISSIONS.LIST — absent
    // =========================================================================

    /**
     * When the JAR contains no {@code META-INF/PERMISSIONS.LIST} entry, the
     * report's {@link JarAnalysisReport#getDeclaredPermissions()} must return
     * an empty array.
     */
    @Test
    public void testNoDeclaredPermissions_WhenPermissionsListAbsent()
            throws IOException, AnalysisException {
        byte[] jarBytes = buildJar(minimalClassBytes(), null);
        JarAnalysisReport report = analyzer.analyze(
                new AnalysisRequest(jarBytes, HASH, null));
        assertNotNull(report.getDeclaredPermissions());
        assertEquals(0, report.getDeclaredPermissions().length);
    }

    // =========================================================================
    // PERMISSIONS.LIST — present with permission lines
    // =========================================================================

    /**
     * When the JAR contains a {@code META-INF/PERMISSIONS.LIST} with two
     * permission declarations, both must appear in
     * {@link JarAnalysisReport#getDeclaredPermissions()}.
     */
    @Test
    public void testDeclaredPermissions_TwoLines()
            throws IOException, AnalysisException {
        String content =
                "permission java.awt.AWTPermission \"showWindowWithoutWarningBanner\";\npermission java.net.SocketPermission \"db.internal:5432\", \"connect\";\n";
        byte[] jarBytes = buildJar(minimalClassBytes(), content);
        JarAnalysisReport report = analyzer.analyze(
                new AnalysisRequest(jarBytes, HASH, null));
        String[] perms = report.getDeclaredPermissions();
        assertEquals(2, perms.length);
        assertEquals(
                "permission java.awt.AWTPermission \"showWindowWithoutWarningBanner\";",
                perms[0]);
        assertEquals(
                "permission java.net.SocketPermission \"db.internal:5432\", \"connect\";",
                perms[1]);
    }

    // =========================================================================
    // PERMISSIONS.LIST — blank lines and comments filtered
    // =========================================================================

    /**
     * Blank lines and lines starting with {@code #} must be silently
     * discarded; only non-blank, non-comment lines are returned.
     */
    @Test
    public void testDeclaredPermissions_BlankAndCommentLinesFiltered()
            throws IOException, AnalysisException {
        String content =
                "# This is a comment\n\n   \npermission javax.security.auth.AuthPermission \"getSubject\";\n# another comment\npermission java.lang.RuntimePermission \"createVirtualThread\";\n";
        byte[] jarBytes = buildJar(minimalClassBytes(), content);
        JarAnalysisReport report = analyzer.analyze(
                new AnalysisRequest(jarBytes, HASH, null));
        String[] perms = report.getDeclaredPermissions();
        assertEquals(2, perms.length);
        assertEquals(
                "permission javax.security.auth.AuthPermission \"getSubject\";",
                perms[0]);
        assertEquals(
                "permission java.lang.RuntimePermission \"createVirtualThread\";",
                perms[1]);
    }

    // =========================================================================
    // PERMISSIONS.LIST — empty file
    // =========================================================================

    /**
     * A {@code META-INF/PERMISSIONS.LIST} that contains only blank lines and
     * comments must yield an empty {@code declaredPermissions} array — as if
     * the file were absent.
     */
    @Test
    public void testDeclaredPermissions_EmptyPermissionsListFile()
            throws IOException, AnalysisException {
        String content = "# empty\n\n";
        byte[] jarBytes = buildJar(minimalClassBytes(), content);
        JarAnalysisReport report = analyzer.analyze(
                new AnalysisRequest(jarBytes, HASH, null));
        assertEquals(0, report.getDeclaredPermissions().length);
    }

    // =========================================================================
    // PERMISSIONS.LIST — verdict unaffected
    // =========================================================================

    /**
     * The presence of {@code META-INF/PERMISSIONS.LIST} must not change the
     * {@link VerdictType} derived from the class analysis — it is purely
     * informational.  A JAR with only a clean class should still be
     * {@link VerdictType#COMPLIANT} regardless of what the PERMISSIONS.LIST contains.
     */
    @Test
    public void testDeclaredPermissions_DoesNotAffectVerdict()
            throws IOException, AnalysisException {
        String content =
                "(java.awt.AWTPermission \"showWindowWithoutWarningBanner\")\n";
        byte[] jarBytes = buildJar(minimalClassBytes(), content);
        JarAnalysisReport report = analyzer.analyze(
                new AnalysisRequest(jarBytes, HASH, null));
        assertEquals(VerdictType.COMPLIANT, report.deriveVerdictType());
        assertEquals(1, report.getDeclaredPermissions().length);
    }

    // =========================================================================
    // PERMISSIONS.LIST — raw network connection without a constrainable proxy
    // =========================================================================

    /**
     * A JAR whose {@code PERMISSIONS.LIST} requests a raw
     * {@link java.net.SocketPermission} but contains no constrainable proxy is
     * talking to the network outside JERI.  It is not proof of malice (a trusted
     * codebase might legitimately do this), so the verdict is not
     * {@link VerdictType#NON_COMPLIANT} — but it is not confirmed COMPLIANT either, so it
     * must be {@link VerdictType#INCONCLUSIVE}.
     */
    @Test
    public void testSocketPermission_NoConstrainableProxy_isInconclusive()
            throws IOException, AnalysisException {
        String content =
                "(java.net.SocketPermission \"host:1234\" \"connect\")\n";
        byte[] jarBytes = buildJar(minimalClassBytes(), content);
        JarAnalysisReport report = analyzer.analyze(
                new AnalysisRequest(jarBytes, HASH, null));
        assertEquals(VerdictType.INCONCLUSIVE, report.deriveVerdictType());
    }

    /**
     * A {@link java.net.SocketPermission} request stays
     * {@link VerdictType#INCONCLUSIVE} <em>even when</em> the JAR contains a
     * constrainable proxy ({@link ConstrainableProxyVerdict#COMPLIANT}): JERI
     * normally owns socket access under {@code doPrivileged}, so a proper proxy
     * would leave the transport to JERI and not need the permission itself — the
     * request is anomalous regardless of the proxy.  Verified directly against
     * {@link JarAnalysisReport#deriveVerdictType()}.
     */
    @Test
    public void testSocketPermission_EvenWithConstrainableProxy_isInconclusive() {
        Map<String, ClassAnalysisResult> results =
                new LinkedHashMap<String, ClassAnalysisResult>();
        results.put("p/GoodProxy", new ClassAnalysisResult(
                "p/GoodProxy",
                ClinitVerdict.CLEAN,
                AtomicSerialVerdict.COMPLIANT,
                ConstrainableProxyVerdict.COMPLIANT,
                Collections.<String>emptyList(),
                Collections.<String>emptyList()));
        JarAnalysisReport report = new JarAnalysisReport(
                HASH, results, new byte[]{ 0 },
                new String[]{ "(java.net.SocketPermission \"*\" \"connect\")" },
                new String[0]);
        assertEquals(VerdictType.INCONCLUSIVE, report.deriveVerdictType());
    }

    /**
     * A smart proxy that uses java.io serialization
     * ({@link ConstrainableProxyVerdict#JAVA_SERIALIZATION}) escalates the whole
     * report to {@link VerdictType#NON_COMPLIANT} — an unvalidated deserialization
     * path with no legitimate use, stronger than the raw-network signal
     * (INCONCLUSIVE).  Verified directly against
     * {@link JarAnalysisReport#deriveVerdictType()}.
     */
    @Test
    public void testJavaSerializationProxy_isNonCompliant() {
        Map<String, ClassAnalysisResult> results =
                new LinkedHashMap<String, ClassAnalysisResult>();
        results.put("p/SerialProxy", new ClassAnalysisResult(
                "p/SerialProxy",
                ClinitVerdict.CLEAN,
                AtomicSerialVerdict.COMPLIANT,
                ConstrainableProxyVerdict.JAVA_SERIALIZATION,
                Collections.<String>emptyList(),
                Collections.<String>emptyList()));
        JarAnalysisReport report = new JarAnalysisReport(
                HASH, results, new byte[]{ 0 }, new String[0], new String[0]);
        assertEquals(VerdictType.NON_COMPLIANT, report.deriveVerdictType());
    }

    /**
     * CL-ATOMICDER-0020: a jar holding a {@code Serializable} class with no
     * {@code @AtomicSerial} annotation and no {@code (GetArg)} constructor must
     * derive {@link VerdictType#NON_COMPLIANT} through the whole analyser, not
     * COMPLIANT (it used to receive {@code AtomicSerialVerdict.NA}).
     */
    @Test
    public void testPlainSerializableClass_jarIsNonCompliant()
            throws IOException, AnalysisException {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V11,
                 Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER,
                 "au/net/zeus/jgdms/bae/test/MinimalClass",
                 null, "java/lang/Object", new String[]{ "java/io/Serializable" });
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(1, 1);
        mv.visitEnd();
        cw.visitEnd();
        byte[] jarBytes = buildJar(cw.toByteArray(), null);
        JarAnalysisReport report = analyzer.analyze(
                new AnalysisRequest(jarBytes, HASH, null));
        assertEquals(AtomicSerialVerdict.MISSING_CONSTRUCTOR,
                report.getResults().get("au/net/zeus/jgdms/bae/test/MinimalClass")
                        .getAtomicVerdict());
        assertEquals(VerdictType.NON_COMPLIANT, report.deriveVerdictType());
    }

    // =========================================================================
    // Fable review 2026-12-14: the analysis covers the classes the loader loads
    // =========================================================================

    /** A class that implements java.io.Serializable and nothing else: MISSING_CONSTRUCTOR. */
    private static byte[] plainSerializableClassBytes(String internalName) {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, internalName,
                 null, "java/lang/Object", new String[]{ "java/io/Serializable" });
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(1, 1);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    /**
     * A subclass of a Serializable class of the same jar is analysed as
     * Serializable: it used to get NA because only an interface declared on the
     * class itself was seen (Fable F4 / Opus 6).  Runtime tier: fast.
     */
    @Test
    public void testSubclassOfSerializableClassInTheJarIsFlaggedEndToEnd() throws Exception {
        String base = "au/net/zeus/jgdms/bae/test/InhBase";
        String sub = "au/net/zeus/jgdms/bae/test/InhSub";
        ClassWriter sw = new ClassWriter(0);
        sw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, sub, null, base, null);
        sw.visitEnd();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        JarOutputStream jos = new JarOutputStream(bytes);
        jos.putNextEntry(new JarEntry(new StringBuilder(base).append(".class").toString()));
        jos.write(plainSerializableClassBytes(base));
        jos.closeEntry();
        jos.putNextEntry(new JarEntry(new StringBuilder(sub).append(".class").toString()));
        jos.write(sw.toByteArray());
        jos.closeEntry();
        jos.close();
        JarAnalysisReport report = analyzer.analyze(new AnalysisRequest(bytes.toByteArray(), HASH, null));
        assertEquals(AtomicSerialVerdict.MISSING_CONSTRUCTOR, report.getResults().get(base).getAtomicVerdict());
        assertEquals("the subclass inherits Serializable from the class in the jar",
                AtomicSerialVerdict.MISSING_CONSTRUCTOR, report.getResults().get(sub).getAtomicVerdict());
        assertEquals(VerdictType.NON_COMPLIANT, report.deriveVerdictType());
    }

    /**
     * The class the loader would load, a plain Serializable one stored at its
     * own path, is followed by a benign class file that declares the SAME class
     * name and is stored at another path, where no loader looks.  Results are
     * keyed by the declared name, so the decoy used to replace the real class
     * and the jar derived COMPLIANT.  Runtime tier: fast.
     */
    @Test
    public void testClassHiddenBehindADecoyDeclaringTheSameName_jarIsNonCompliant()
            throws IOException, AnalysisException {
        String name = "au/net/zeus/jgdms/bae/test/MinimalClass";
        assertEquals("control: the decoy alone is COMPLIANT", VerdictType.COMPLIANT,
                analyzer.analyze(new AnalysisRequest(buildJar(minimalClassBytes(), null), HASH, null))
                        .deriveVerdictType());
        assertEquals("control: the real class alone is NON_COMPLIANT", VerdictType.NON_COMPLIANT,
                analyzer.analyze(new AnalysisRequest(
                        buildJar(plainSerializableClassBytes(name), null), HASH, null))
                        .deriveVerdictType());

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (JarOutputStream jos = new JarOutputStream(baos)) {
            jos.putNextEntry(new JarEntry("au/net/zeus/jgdms/bae/test/MinimalClass.class"));
            jos.write(plainSerializableClassBytes(name));
            jos.closeEntry();
            jos.putNextEntry(new JarEntry("zz/Decoy.class"));
            jos.write(minimalClassBytes());
            jos.closeEntry();
        }
        JarAnalysisReport report = analyzer.analyze(
                new AnalysisRequest(baos.toByteArray(), HASH, null));
        assertEquals("a decoy entry must not stand in for the class the loader loads",
                VerdictType.NON_COMPLIANT, report.deriveVerdictType());
    }

    /**
     * A benign jar with a second jar appended.  A reader that walks the local
     * headers from the start (ZipInputStream) sees only the benign jar's class;
     * a reader of the central directory at the end (JarFile, which the class
     * loader uses) sees only the appended jar's class.  Both views are checked
     * here first, so the fixture is known to split them.  The analysis must
     * cover what the loader loads.  Runtime tier: fast.
     */
    @Test
    public void testAnalysisCoversTheCentralDirectoryViewTheLoaderUses()
            throws IOException, AnalysisException {
        String hidden = "au/net/zeus/jgdms/bae/test/Hidden";
        byte[] benignJar = buildJar(minimalClassBytes(), null);
        byte[] hiddenJar = buildJar(plainSerializableClassBytes(hidden),
                "au/net/zeus/jgdms/bae/test/Hidden.class", null);
        byte[] both = new byte[benignJar.length + hiddenJar.length];
        System.arraycopy(benignJar, 0, both, 0, benignJar.length);
        System.arraycopy(hiddenJar, 0, both, benignJar.length, hiddenJar.length);

        List<String> streamView = new ArrayList<String>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(both))) {
            for (ZipEntry e = zis.getNextEntry(); e != null; e = zis.getNextEntry()) {
                if (e.getName().endsWith(".class")) streamView.add(e.getName());
            }
        }
        List<String> loaderView = new ArrayList<String>();
        File file = Files.createTempFile("jgdms-bae-test-", ".jar").toFile();
        try {
            Files.write(file.toPath(), both);
            try (JarFile jar = new JarFile(file)) {
                for (Enumeration<JarEntry> en = jar.entries(); en.hasMoreElements();) {
                    String entryName = en.nextElement().getName();
                    if (entryName.endsWith(".class")) loaderView.add(entryName);
                }
            }
        } finally {
            file.delete();
        }
        assertEquals("control: the stream view is the benign jar",
                Collections.singletonList("au/net/zeus/jgdms/bae/test/MinimalClass.class"),
                streamView);
        assertEquals("control: the loader's view is the appended jar",
                Collections.singletonList("au/net/zeus/jgdms/bae/test/Hidden.class"),
                loaderView);

        JarAnalysisReport report = analyzer.analyze(new AnalysisRequest(both, HASH, null));
        assertNotNull("the class the loader would load was analysed",
                report.getResults().get(hidden));
        assertEquals(AtomicSerialVerdict.MISSING_CONSTRUCTOR,
                report.getResults().get(hidden).getAtomicVerdict());
        assertEquals(VerdictType.NON_COMPLIANT, report.deriveVerdictType());
    }

    // =========================================================================
    // Fable review 2026-12-23: an entry stored under a directory name
    // =========================================================================

    /** The bytes {@code JarFile.getJarEntry(name)} leads to, as a class loader reads them; {@code null} if no entry. */
    private static byte[] asTheLoaderReads(byte[] jarBytes, String name) throws IOException {
        File file = Files.createTempFile("jgdms-bae-test-", ".jar").toFile();
        try {
            Files.write(file.toPath(), jarBytes);
            try (JarFile jar = new JarFile(file)) {
                JarEntry entry = jar.getJarEntry(name);
                if (entry == null) {
                    return null;
                }
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                try (java.io.InputStream in = jar.getInputStream(entry)) {
                    byte[] buf = new byte[4096];
                    for (int n = in.read(buf); n > 0; n = in.read(buf)) {
                        out.write(buf, 0, n);
                    }
                }
                return out.toByteArray();
            }
        } finally {
            file.delete();
        }
    }

    /**
     * A class stored in an entry named as a directory, {@code .../Hidden.class/}.
     * {@code JarFile.getJarEntry(".../Hidden.class")} answers with that entry
     * when the jar has none of the exact name, and its stream gives the data, so
     * a class loader that looks the class up by its path defines it.  The
     * analysis took only names ending in {@code .class} for classes: the hidden
     * class was read past unanalysed and the jar derived COMPLIANT (Fable review
     * 2026-12-23; measured on DirtyChai JDK 27).  The loader's view is checked
     * first, so the fixture is known to hide the class.  Runtime tier: fast.
     */
    @Test
    public void testClassStoredUnderADirectoryName_jarIsNotCompliant() throws Exception {
        String hidden = "au/net/zeus/jgdms/bae/test/Hidden";
        String path = new StringBuilder(hidden).append(".class").toString();
        byte[] hiddenClass = plainSerializableClassBytes(hidden);
        Map<String, byte[]> entries = new LinkedHashMap<String, byte[]>();
        entries.put("au/net/zeus/jgdms/bae/test/MinimalClass.class", minimalClassBytes());
        entries.put(new StringBuilder(path).append('/').toString(), hiddenClass);
        byte[] jar = jarOfClasses(entries);

        assertEquals("control: at its own path the class makes the jar NON_COMPLIANT", VerdictType.NON_COMPLIANT,
                analyzer.analyze(new AnalysisRequest(buildJar(hiddenClass, path, null), HASH, null))
                        .deriveVerdictType());
        assertArrayEquals("control: a loader asking for the class's path is given the hidden class",
                hiddenClass, asTheLoaderReads(jar, path));

        JarAnalysisReport report = analyzer.analyze(new AnalysisRequest(jar, HASH, null));
        assertEquals("a class the loader can define was not analysed",
                VerdictType.NON_COMPLIANT, report.deriveVerdictType());
    }

    /**
     * The same for {@code META-INF/PERMISSIONS.LIST/}: the client's loader reads
     * the advisory permissions through {@code getJarEntry}, so it reads this
     * entry, and the analysis, which matched the exact name, reported no
     * declared permissions; a declared {@code SocketPermission} then did not make
     * the jar INCONCLUSIVE.  Runtime tier: fast.
     */
    @Test
    public void testPermissionsListStoredUnderADirectoryName_jarIsNotCompliant() throws Exception {
        String list = "(java.net.SocketPermission \"*\" \"connect\")\n";
        byte[] listBytes = list.getBytes(StandardCharsets.UTF_8);
        Map<String, byte[]> entries = new LinkedHashMap<String, byte[]>();
        entries.put("au/net/zeus/jgdms/bae/test/MinimalClass.class", minimalClassBytes());
        entries.put("META-INF/PERMISSIONS.LIST/", listBytes);
        byte[] jar = jarOfClasses(entries);

        assertEquals("control: under its own name the list makes the jar INCONCLUSIVE", VerdictType.INCONCLUSIVE,
                analyzer.analyze(new AnalysisRequest(buildJar(minimalClassBytes(), list), HASH, null))
                        .deriveVerdictType());
        assertArrayEquals("control: a loader asking for the list is given the hidden one",
                listBytes, asTheLoaderReads(jar, "META-INF/PERMISSIONS.LIST"));

        JarAnalysisReport report = analyzer.analyze(new AnalysisRequest(jar, HASH, null));
        assertEquals("permissions the loader reads were not seen by the analysis",
                VerdictType.NON_COMPLIANT, report.deriveVerdictType());
    }

    /** The control: an ordinary directory entry, which holds no data, changes nothing. */
    @Test
    public void testEmptyDirectoryEntries_areIgnored() throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<String, byte[]>();
        entries.put("au/", new byte[0]);
        entries.put("au/net/zeus/jgdms/bae/test/", new byte[0]);
        entries.put("au/net/zeus/jgdms/bae/test/MinimalClass.class", minimalClassBytes());
        JarAnalysisReport report = analyzer.analyze(new AnalysisRequest(jarOfClasses(entries), HASH, null));
        assertEquals(1, report.getResults().size());
        assertEquals(VerdictType.COMPLIANT, report.deriveVerdictType());
    }

    // =========================================================================
    // PERMISSIONS.LIST — signature covers declared permissions
    // =========================================================================

    /**
     * The engine signature must differ between a JAR with no
     * {@code META-INF/PERMISSIONS.LIST} and a JAR with one, because the
     * declared permissions are included in the canonical signed bytes.
     */
    @Test
    public void testSignatureDiffersWithAndWithoutPermissionsList()
            throws IOException, AnalysisException {
        byte[] classBytes = minimalClassBytes();
        byte[] jarNoList  = buildJar(classBytes, null);
        byte[] jarWithList = buildJar(classBytes,
                "permission java.awt.AWTPermission \"showWindowWithoutWarningBanner\";\n");

        JarAnalysisReport reportA = analyzer.analyze(
                new AnalysisRequest(jarNoList,  HASH, null));
        JarAnalysisReport reportB = analyzer.analyze(
                new AnalysisRequest(jarWithList, HASH, null));

        // Signatures must differ because the canonical form covers
        // declaredPermissions.
        byte[] sigA = reportA.getEngineSignature();
        byte[] sigB = reportB.getEngineSignature();
        // It is astronomically unlikely they are identical with different inputs
        // (different permission content) — assert they differ.
        boolean same = Arrays.equals(sigA, sigB);
        assertEquals("Signature must differ when PERMISSIONS.LIST content differs",
                false, same);
    }

    // =========================================================================
    // getDeclaredPermissions — returns a defensive copy
    // =========================================================================

    /**
     * Each call to {@link JarAnalysisReport#getDeclaredPermissions()} must
     * return a fresh array; mutating the returned array must not affect
     * subsequent calls.
     */
    @Test
    public void testGetDeclaredPermissions_ReturnsCopy()
            throws IOException, AnalysisException {
        String content = "permission java.awt.AWTPermission \"all\";\n";
        byte[] jarBytes = buildJar(minimalClassBytes(), content);
        JarAnalysisReport report = analyzer.analyze(
                new AnalysisRequest(jarBytes, HASH, null));
        String[] first = report.getDeclaredPermissions();
        first[0] = "mutated";
        String[] second = report.getDeclaredPermissions();
        assertEquals(
                "permission java.awt.AWTPermission \"all\";",
                second[0]);
    }

    // =========================================================================
    // Decompression caps (Fix 3)
    // =========================================================================

    /**
     * A single {@code .class} entry whose uncompressed size exceeds the
     * per-entry decompression cap (64 MiB) must abort the whole
     * {@code analyze()} call with an {@link AnalysisException} — not be
     * silently truncated or skipped.  All-zero content compresses to a tiny
     * DEFLATE size, so the JAR bytes themselves stay small even though the
     * entry claims to decompress far past the cap.
     */
    @Test
    public void testAnalyze_OversizedClassEntry_RejectedAsAnalysisException()
            throws IOException {
        byte[] jarBytes = buildJarWithOversizedEntry(
                "au/net/zeus/jgdms/bae/test/Big.class");
        try {
            analyzer.analyze(new AnalysisRequest(jarBytes, HASH, null));
            fail("Expected AnalysisException for an oversized .class entry");
        } catch (AnalysisException expected) {
            // expected — per-entry decompression cap enforced
        }
    }

    /**
     * Bypass 1/2 regression: an oversized entry that is <em>not</em> a
     * {@code .class} file (and is therefore only drained, never handed to
     * the ASM visitors) must still be rejected.  Before the fix, entries
     * skipped via {@code continue} were inflated-and-discarded with no size
     * check at all by the next {@code getNextEntry()} call — an
     * unbounded-CPU-time bypass even though the bytes were immediately
     * thrown away.
     */
    @Test
    public void testAnalyze_OversizedNonClassEntry_RejectedAsAnalysisException()
            throws IOException {
        byte[] jarBytes = buildJarWithOversizedEntry("resources/data.bin");
        try {
            analyzer.analyze(new AnalysisRequest(jarBytes, HASH, null));
            fail("Expected AnalysisException for an oversized skipped entry");
        } catch (AnalysisException expected) {
            // expected — drained entries are capped too (Bypass 2 closed)
        }
    }

    /**
     * Bypass 1 regression: switching from {@code JarInputStream} (which
     * eagerly inflates {@code META-INF/MANIFEST.MF} inside its constructor,
     * before any cap can fire) to {@code ZipInputStream} means the manifest
     * is just another entry, subject to the same caps as everything else.
     * An oversized manifest must be rejected exactly like any other
     * oversized entry.
     */
    @Test
    public void testAnalyze_OversizedManifest_RejectedAsAnalysisException()
            throws IOException {
        byte[] jarBytes = buildJarWithOversizedEntry("META-INF/MANIFEST.MF");
        try {
            analyzer.analyze(new AnalysisRequest(jarBytes, HASH, null));
            fail("Expected AnalysisException for an oversized manifest entry");
        } catch (AnalysisException expected) {
            // expected — Bypass 1 closed: the manifest is no longer eagerly
            // (and unboundedly) parsed before caps can apply
        }
    }

    /**
     * A JAR with more entries than {@code MAX_ENTRIES} (10,000) must be
     * rejected, independent of any individual entry's size.
     */
    @Test
    public void testAnalyze_TooManyEntries_RejectedAsAnalysisException()
            throws IOException {
        byte[] jarBytes = buildJarWithManyEntries(10_001);
        try {
            analyzer.analyze(new AnalysisRequest(jarBytes, HASH, null));
            fail("Expected AnalysisException for too many JAR entries");
        } catch (AnalysisException expected) {
            // expected — MAX_ENTRIES cap enforced
        }
    }

    /**
     * A small, normal JAR (well under every cap) must continue to analyze
     * successfully — the caps must not false-positive on ordinary input.
     */
    @Test
    public void testAnalyze_SmallNormalJar_NotAffectedByCaps()
            throws IOException, AnalysisException {
        byte[] jarBytes = buildJar(minimalClassBytes(), null);
        JarAnalysisReport report = analyzer.analyze(
                new AnalysisRequest(jarBytes, HASH, null));
        assertNotNull(report);
        assertEquals(VerdictType.COMPLIANT, report.deriveVerdictType());
    }

    /** Builds a JAR with a single entry whose uncompressed size is ~65 MiB
     * (all zeros, so it compresses to a tiny DEFLATE size) — 1 MiB over the
     * 64 MiB per-entry cap. */
    private static byte[] buildJarWithOversizedEntry(String entryName) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (JarOutputStream jos = new JarOutputStream(baos)) {
            JarEntry entry = new JarEntry(entryName);
            jos.putNextEntry(entry);
            byte[] chunk = new byte[1024 * 1024]; // 1 MiB of zeros
            for (int i = 0; i < 65; i++) { // 65 MiB > 64 MiB per-entry cap
                jos.write(chunk);
            }
            jos.closeEntry();
        }
        return baos.toByteArray();
    }

    /** Builds a JAR with {@code count} tiny empty entries. */
    private static byte[] buildJarWithManyEntries(int count) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (JarOutputStream jos = new JarOutputStream(baos)) {
            for (int i = 0; i < count; i++) {
                JarEntry entry = new JarEntry(new StringBuilder("e").append(i).append(".txt").toString());
                jos.putNextEntry(entry);
                jos.closeEntry();
            }
        }
        return baos.toByteArray();
    }

    // =========================================================================
    // BLOCKING_DECLARED — guarded blocking sink + permission declared
    // =========================================================================


    /**
     * The list is read once, when the sink policy is made: the search asks of
     * every guarded sink it reaches, and the list's length is the jar author's
     * to choose.  Runtime tier: fast.
     */
    @Test
    public void testSinkPolicy_readsThePermissionListOnceWhenItIsMade() {
        String[] list = { "(java.net.SocketPermission \"example.com\" \"connect\")" };
        ClinitBlockingVisitor.SinkPolicy policy = JarAnalyzer.sinkPolicy(list);
        list[0] = "(java.io.FilePermission \"x\" \"read\")";
        MethodKey connect = new MethodKey("java/net/Socket", "connect", "(Ljava/net/SocketAddress;)V");
        assertEquals(ClinitVerdict.BLOCKING_DECLARED, policy.sinkVerdict(connect, true));
        assertEquals("no guard on the way", ClinitVerdict.BLOCKING, policy.sinkVerdict(connect, false));
        assertEquals("not declared", ClinitVerdict.BLOCKING_GUARDED, policy.sinkVerdict(
                new MethodKey("java/lang/System", "load", "(Ljava/lang/String;)V"), true));
    }
    /**
     * When a class's {@code <clinit>} contains a permission guard (e.g.
     * {@code SecurityManager.checkPermission}) before a blocking
     * {@code Socket.connect} call, <em>and</em> the JAR's
     * {@code PERMISSIONS.LIST} declares {@code java.net.SocketPermission},
     * the per-class verdict must be
     * {@link ClinitVerdict#BLOCKING_DECLARED} and the aggregate
     * {@link VerdictType} must be {@link VerdictType#NON_COMPLIANT}.
     *
     * <p>The rationale: the declaration signals that the developer intends
     * {@code SocketPermission} to be granted.  Granting it allows the JDK's
     * internal {@code SecurityManager.checkConnect()} to pass, enabling the
     * blocking {@code Socket.connect} to execute during {@code <clinit>} and
     * pin the virtual-thread carrier — a potential Denial of Service (DoS).
     */
    @Test
    public void testBlockingDeclared_SocketConnectGuarded_SocketPermDeclared_isNonCompliant()
            throws IOException, AnalysisException {
        byte[] classBytes = buildGuardedClinitCallingMethod(
                "java/net/Socket", "connect",
                "(Ljava/net/SocketAddress;)V",
                Opcodes.INVOKEVIRTUAL);
        String permContent =
                "(java.net.SocketPermission \"*\" \"connect\")\n";
        byte[] jarBytes = buildJar(classBytes,
                "au/net/zeus/jgdms/bae/test/Synthetic.class", permContent);
        JarAnalysisReport report = analyzer.analyze(
                new AnalysisRequest(jarBytes, HASH, null));

        ClassAnalysisResult car =
                report.getResults().get("au/net/zeus/jgdms/bae/test/Synthetic");
        assertNotNull("Expected result for Synthetic class", car);
        assertEquals(ClinitVerdict.BLOCKING_DECLARED, car.getClinitVerdict());
        assertEquals(VerdictType.NON_COMPLIANT, report.deriveVerdictType());
    }

    /**
     * When a class's {@code <clinit>} is {@link ClinitVerdict#BLOCKING_GUARDED}
     * for {@code Socket.connect} but the JAR declares <em>no</em>
     * {@code META-INF/PERMISSIONS.LIST}, the verdict must remain
     * {@link ClinitVerdict#BLOCKING_GUARDED} and the aggregate type must be
     * {@link VerdictType#INCONCLUSIVE}.
     */
    @Test
    public void testBlockingGuarded_SocketConnectGuarded_NoPermDeclared_isInconclusive()
            throws IOException, AnalysisException {
        byte[] classBytes = buildGuardedClinitCallingMethod(
                "java/net/Socket", "connect",
                "(Ljava/net/SocketAddress;)V",
                Opcodes.INVOKEVIRTUAL);
        byte[] jarBytes = buildJar(classBytes,
                "au/net/zeus/jgdms/bae/test/Synthetic.class", null);
        JarAnalysisReport report = analyzer.analyze(
                new AnalysisRequest(jarBytes, HASH, null));

        ClassAnalysisResult car =
                report.getResults().get("au/net/zeus/jgdms/bae/test/Synthetic");
        assertNotNull("Expected result for Synthetic class", car);
        assertEquals(ClinitVerdict.BLOCKING_GUARDED, car.getClinitVerdict());
        assertEquals(VerdictType.INCONCLUSIVE, report.deriveVerdictType());
    }

    /**
     * {@code Thread.sleep} has no JDK-internal per-call
     * {@code SecurityManager.checkXxx()}, so it has no entry in
     * {@link BlockingSinkRegistry#SINK_TO_PERMISSION_CLASS}.  Even if a
     * {@code RuntimePermission} is declared in {@code PERMISSIONS.LIST}, the
     * verdict must remain {@link ClinitVerdict#BLOCKING_GUARDED} (not
     * {@code BLOCKING_DECLARED}) and the aggregate type
     * {@link VerdictType#INCONCLUSIVE}.
     */
    @Test
    public void testBlockingGuarded_ThreadSleepGuarded_AnyPermDeclared_staysInconclusive()
            throws IOException, AnalysisException {
        byte[] classBytes = buildGuardedClinitCallingMethod(
                "java/lang/Thread", "sleep", "(J)V",
                Opcodes.INVOKESTATIC);
        String permContent =
                "(java.lang.RuntimePermission \"modifyThread\")\n";
        byte[] jarBytes = buildJar(classBytes,
                "au/net/zeus/jgdms/bae/test/Synthetic.class", permContent);
        JarAnalysisReport report = analyzer.analyze(
                new AnalysisRequest(jarBytes, HASH, null));

        ClassAnalysisResult car =
                report.getResults().get("au/net/zeus/jgdms/bae/test/Synthetic");
        assertNotNull("Expected result for Synthetic class", car);
        assertEquals(ClinitVerdict.BLOCKING_GUARDED, car.getClinitVerdict());
        assertEquals(VerdictType.INCONCLUSIVE, report.deriveVerdictType());
    }

    // =========================================================================
    // Private helpers
    // =========================================================================

    // =========================================================================
    // Class files with no super class: module descriptors, and claims to be one
    // =========================================================================

    /** A class file with no members but what is asked for; {@code superName} may be {@code null}. */
    private static byte[] bare(int access, String name, String superName, boolean withMethod,
                               String... interfaces) {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V11, access, name, null, superName, interfaces);
        if (withMethod) {
            cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "m", "()V", null, null).visitEnd();
        }
        cw.visitEnd();
        return cw.toByteArray();
    }

    /** A jar of the given class files, each at the path of the entry name given. */
    // =========================================================================
    // Round 5 V0: a parse failure replaced in the results by a class that only
    // declares its name
    // =========================================================================

    /**
     * A Serializable class the JVM defines and the analysis cannot index: a
     * {@code RuntimeVisibleAnnotations} attribute that claims more annotations
     * than it holds.  The JVM does not read annotations when it defines a class;
     * ASM does.
     */
    private static byte[] unindexableSerializableClass(String internalName) {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, internalName,
                 null, "java/lang/Object", new String[]{ "java/io/Serializable" });
        cw.visitAttribute(new Attribute("RuntimeVisibleAnnotations") {
            @Override
            protected ByteVector write(ClassWriter writer, byte[] code, int codeLength,
                                       int maxStack, int maxLocals) {
                return new ByteVector().putShort(0xFFFF);
            }
        });
        cw.visitEnd();
        return cw.toByteArray();
    }

    /** Whether a class loader over {@code jarBytes} defines {@code binaryName} as a Serializable class. */
    private static boolean aLoaderDefinesItAsSerializable(byte[] jarBytes, String binaryName) throws Exception {
        File file = Files.createTempFile("jgdms-bae-test-", ".jar").toFile();
        try {
            Files.write(file.toPath(), jarBytes);
            try (URLClassLoader loader = new URLClassLoader(new URL[]{ file.toURI().toURL() }, null)) {
                return java.io.Serializable.class.isAssignableFrom(
                        Class.forName(binaryName, false, loader));
            }
        } finally {
            file.delete();
        }
    }

    /**
     * The analysis fails a class it cannot index under the name of its entry,
     * and each indexed class is reported under the name its own bytes declare.
     * A second, benign entry that declares the failed class's name replaced the
     * failure, so the jar derived COMPLIANT while the client's loader defines
     * the class that was never analysed.  Both names here are legal: the
     * default package.  Runtime tier: fast.
     */
    @Test
    public void testUnindexableClass_isNotReplacedByAClassDeclaringItsName() throws Exception {
        assertDecoyDoesNotHide("Hidden.class", "Hidden", "Hidden");
    }

    /**
     * The same in a package, where the failure is recorded under the dotted
     * name, which a class file may declare although no loader could define it.
     * Runtime tier: fast.
     */
    @Test
    public void testUnindexableClassInAPackage_isNotReplacedByADottedName() throws Exception {
        assertDecoyDoesNotHide("au/net/zeus/jgdms/bae/test/Hidden.class",
                "au/net/zeus/jgdms/bae/test/Hidden", "au.net.zeus.jgdms.bae.test.Hidden");
    }

    private void assertDecoyDoesNotHide(String hiddenEntry, String hiddenName, String decoyName) throws Exception {
        byte[] hidden = unindexableSerializableClass(hiddenName);
        Map<String, byte[]> entries = new LinkedHashMap<String, byte[]>();
        entries.put(hiddenEntry, hidden);
        entries.put("x/Decoy.class", bare(Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, decoyName,
                "java/lang/Object", false));
        byte[] jar = jarOfClasses(entries);

        assertFalse("control: the analysis cannot index the class", ClinitBlockingVisitor.indexClass(
                hidden, new HashMap<MethodKey, Set<MethodKey>>(), new HashMap<MethodKey, Boolean>(), new String[1]));
        assertTrue("control: a class loader defines it", aLoaderDefinesItAsSerializable(
                jar, hiddenName.replace('/', '.')));
        assertEquals("control: alone, the class is refused", VerdictType.NON_COMPLIANT,
                analyzer.analyze(new AnalysisRequest(jarOfClasses(Collections.singletonMap(hiddenEntry, hidden)),
                        HASH, null)).deriveVerdictType());

        JarAnalysisReport report = analyzer.analyze(new AnalysisRequest(jar, HASH, null));
        assertEquals(new StringBuilder("a class the loader defines was never analysed: ")
                        .append(report.getResults().keySet()).toString(),
                VerdictType.NON_COMPLIANT, report.deriveVerdictType());
    }

    /**
     * The call graph is keyed by {@code owner/name/descriptor}.  A class file
     * whose method name holds a slash, which a JVM refuses and ASM reads, forges
     * another class's key: indexed after it, it replaced that class's blocking
     * {@code <clinit>} with an empty one and the jar derived COMPLIANT.  Runtime
     * tier: fast.
     */
    @Test
    public void testForgedMethodName_doesNotReplaceAnotherClassesInitialiser() throws Exception {
        String victim = "v/Victim";
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, victim, null, "java/lang/Object", null);
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
        mv.visitCode();
        mv.visitLdcInsn(Long.valueOf(1000L));
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Thread", "sleep", "(J)V", false);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(2, 0);
        mv.visitEnd();
        cw.visitEnd();
        byte[] blocking = cw.toByteArray();

        ClassWriter forged = new ClassWriter(0);
        forged.visit(Opcodes.V11, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, "v", null, "java/lang/Object", null);
        mv = forged.visitMethod(Opcodes.ACC_STATIC, "Victim/<clinit>", "()V", null, null);
        mv.visitCode();
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        forged.visitEnd();

        Map<String, byte[]> entries = new LinkedHashMap<String, byte[]>();
        entries.put("v/Victim.class", blocking);
        entries.put("x/Forged.class", forged.toByteArray());
        assertEquals("control: alone the class is refused", VerdictType.NON_COMPLIANT,
                analyzer.analyze(new AnalysisRequest(jarOfClasses(Collections.singletonMap("v/Victim.class",
                        blocking)), HASH, null)).deriveVerdictType());

        for (int order = 0; order < 2; order++) {
            JarAnalysisReport report = analyzer.analyze(new AnalysisRequest(jarOfClasses(entries), HASH, null));
            assertEquals(new StringBuilder("another entry replaced the analysis of the blocking initialiser, order ")
                            .append(order).toString(),
                    VerdictType.NON_COMPLIANT, report.deriveVerdictType());
            byte[] first = entries.remove("v/Victim.class");
            entries.put("v/Victim.class", first);
        }
    }

    // =========================================================================
    // Round 5 V0: whatever a loader can define from a jar, the verdict covers
    // =========================================================================

    /** One entry of a zip written field by field, so that its headers can disagree. */
    private static final class RawEntry {
        final String centralName;
        final String localName;
        final byte[] data;
        final boolean deflated;
        /** The uncompressed size the headers claim. */
        final long claimedSize;

        RawEntry(String centralName, String localName, byte[] data, boolean deflated, long claimedSize) {
            this.centralName = centralName;
            this.localName = localName;
            this.data = data;
            this.deflated = deflated;
            this.claimedSize = claimedSize;
        }

        RawEntry(String name, byte[] data) {
            this(name, name, data, false, data.length);
        }
    }

    private static void le(ByteArrayOutputStream out, long value, int bytes) {
        for (int i = 0; i < bytes; i++) {
            out.write((int) (value >>> (8 * i)) & 0xff);
        }
    }

    /** A zip holding exactly {@code entries}, duplicate names included. */
    private static byte[] rawZip(RawEntry... entries) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream central = new ByteArrayOutputStream();
        for (RawEntry entry : entries) {
            byte[] stored = entry.data;
            if (entry.deflated) {
                Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
                deflater.setInput(entry.data);
                deflater.finish();
                ByteArrayOutputStream packed = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                while (!deflater.finished()) {
                    packed.write(buf, 0, deflater.deflate(buf));
                }
                deflater.end();
                stored = packed.toByteArray();
            }
            CRC32 crc = new CRC32();
            crc.update(entry.data);
            byte[] local = entry.localName.getBytes(StandardCharsets.UTF_8);
            byte[] name = entry.centralName.getBytes(StandardCharsets.UTF_8);
            long offset = out.size();
            le(out, 0x04034b50L, 4);
            le(out, 20, 2);
            le(out, 0x800, 2);
            le(out, entry.deflated ? 8 : 0, 2);
            le(out, 0, 4);
            le(out, crc.getValue(), 4);
            le(out, stored.length, 4);
            le(out, entry.claimedSize, 4);
            le(out, local.length, 2);
            le(out, 0, 2);
            out.write(local);
            out.write(stored);
            le(central, 0x02014b50L, 4);
            le(central, 20, 2);
            le(central, 20, 2);
            le(central, 0x800, 2);
            le(central, entry.deflated ? 8 : 0, 2);
            le(central, 0, 4);
            le(central, crc.getValue(), 4);
            le(central, stored.length, 4);
            le(central, entry.claimedSize, 4);
            le(central, name.length, 2);
            le(central, 0, 12);
            le(central, offset, 4);
            central.write(name);
        }
        long directoryAt = out.size();
        out.write(central.toByteArray());
        le(out, 0x06054b50L, 4);
        le(out, 0, 4);
        le(out, entries.length, 2);
        le(out, entries.length, 2);
        le(out, central.size(), 4);
        le(out, directoryAt, 4);
        le(out, 0, 2);
        return out.toByteArray();
    }

    /**
     * Whether the loader the client builds its verified codebases on
     * ({@code RFC3986URLClassLoader}, over a jar file) defines
     * {@code binaryName} as a Serializable class.
     */
    private static boolean theJgdmsLoaderDefines(byte[] jarBytes, String binaryName) throws Exception {
        File file = Files.createTempFile("jgdms-bae-test-", ".jar").toFile();
        file.deleteOnExit();
        Files.write(file.toPath(), jarBytes);
        try (RFC3986URLClassLoader loader = new RFC3986URLClassLoader(
                new URL[]{ file.toURI().toURL() }, null)) {
            return java.io.Serializable.class.isAssignableFrom(Class.forName(binaryName, false, loader));
        } catch (ClassNotFoundException | LinkageError notDefined) {
            return false;
        } finally {
            file.delete();
        }
    }

    /** Asserts that {@code jar} is not COMPLIANT if the loader defines any of {@code names}; returns whether it did. */
    private boolean assertCoveredIfDefined(String what, byte[] jar, String... names) throws Exception {
        boolean defined = false;
        for (String name : names) {
            defined |= theJgdmsLoaderDefines(jar, name);
        }
        if (defined) {
            VerdictType verdict;
            try {
                verdict = analyzer.analyze(new AnalysisRequest(jar, HASH, null)).deriveVerdictType();
            } catch (AnalysisException noVerdict) {
                return true;
            }
            assertEquals(what, VerdictType.NON_COMPLIANT, verdict);
        }
        return defined;
    }

    /**
     * Entry names that are not the plain path of a class: separators, relative
     * and absolute forms, case, versioned paths, a directory name.  For each, a
     * Serializable class that the analysis refuses at its own path.  Runtime
     * tier: fast.
     */
    @Test
    public void testNoEntryNameHidesAClassTheLoaderDefines() throws Exception {
        String[] entryNames = {
            "p/Evil.class", "p\\Evil.class", "/p/Evil.class", "./p/Evil.class", "p//Evil.class",
            "q/../p/Evil.class", "p/evil.class", "p/Evil.CLASS", "META-INF/versions/9/p/Evil.class",
            "p/Evil.class/"
        };
        int definable = 0;
        for (String entryName : entryNames) {
            String derived = entryName.endsWith("/") ? entryName.substring(0, entryName.length() - 1) : entryName;
            derived = derived.toLowerCase(java.util.Locale.ROOT).endsWith(".class")
                    ? derived.substring(0, derived.length() - ".class".length()) : derived;
            for (String declared : new String[]{ "p/Evil", derived }) {
                byte[] jar = rawZip(new RawEntry("ok/Benign.class", bare(Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER,
                                "ok/Benign", "java/lang/Object", false)),
                        new RawEntry(entryName, plainSerializableClassBytes(declared)));
                if (assertCoveredIfDefined(entryName, jar, declared.replace('/', '.'))) {
                    definable++;
                }
            }
        }
        assertTrue("control: some of these names the loader does define", definable >= 3);
    }

    /**
     * Zip structures that two readers could take differently: two entries of
     * one name, a local header naming another file than the central directory,
     * a claimed size that is not the size of the data.  Runtime tier: fast.
     */
    @Test
    public void testNoZipStructureHidesAClassTheLoaderDefines() throws Exception {
        byte[] evil = plainSerializableClassBytes("p/Evil");
        byte[] benign = bare(Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, "p/Evil", "java/lang/Object", false);
        byte[] other = bare(Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, "ok/Benign", "java/lang/Object", false);
        String path = "p/Evil.class";
        Map<String, byte[]> jars = new LinkedHashMap<String, byte[]>();
        jars.put("control", rawZip(new RawEntry(path, evil)));
        jars.put("duplicate name, benign first", rawZip(new RawEntry(path, benign), new RawEntry(path, evil)));
        jars.put("duplicate name, benign last", rawZip(new RawEntry(path, evil), new RawEntry(path, benign)));
        jars.put("duplicate name, first declares another class",
                rawZip(new RawEntry(path, other), new RawEntry(path, evil)));
        jars.put("local header names another file",
                rawZip(new RawEntry("ok/B.class", other), new RawEntry(path, "r.txt", evil, false, evil.length)));
        jars.put("central directory names another file",
                rawZip(new RawEntry("ok/B.class", other), new RawEntry("r.txt", path, evil, false, evil.length)));
        jars.put("deflated directory entry claiming no data", rawZip(new RawEntry("ok/B.class", other),
                new RawEntry("p/Evil.class/", "p/Evil.class/", evil, true, 0)));
        jars.put("class claiming no data", rawZip(new RawEntry("ok/B.class", other),
                new RawEntry(path, path, evil, true, 0)));
        for (Map.Entry<String, byte[]> jar : jars.entrySet()) {
            boolean defined = assertCoveredIfDefined(jar.getKey(), jar.getValue(), "p.Evil");
            if ("control".equals(jar.getKey())) {
                assertTrue("control: the loader defines from a zip written here", defined);
            }
        }
    }

    /**
     * Whether a directory-named entry holds data is decided by reading it.  The
     * size in its headers is written by the jar's author: a deflated entry
     * that claims no data still gives its data to whoever reads it.  A check
     * of the claimed size passed every round 5 test, because the loader no
     * longer defines from such an entry (Fable review round 5, 2026-12-23:
     * mutant A3 survived).  Verdicts signed for a jar stay valid for every
     * loader that reads it, so the engine's own answer is asserted.  Runtime
     * tier: fast.
     */
    @Test
    public void testDirectoryEntryWithDataThatClaimsNone_jarIsNotCompliant() throws Exception {
        byte[] evil = plainSerializableClassBytes("p/Evil");
        byte[] other = bare(Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, "ok/Benign", "java/lang/Object", false);
        byte[] jar = rawZip(new RawEntry("ok/B.class", other),
                new RawEntry("p/Evil.class/", "p/Evil.class/", evil, true, 0));
        assertArrayEquals("control: the entry gives its data although it claims none",
                evil, asTheLoaderReads(jar, "p/Evil.class"));
        assertEquals(VerdictType.NON_COMPLIANT,
                analyzer.analyze(new AnalysisRequest(jar, HASH, null)).deriveVerdictType());
    }

    // =========================================================================
    // Fable review round 5: a class gets the worst its initialiser reaches, not
    // the first thing the search finds; and the search is bounded
    // =========================================================================

    private static final String ROUTES = "au/net/zeus/jgdms/bae/test/Routes";

    /** Adds {@code static void name()} that calls {@code AccessController.checkPermission} if {@code guard}, then what {@code then} writes. */
    private static void route(ClassWriter cw, String name, boolean guard, String... calls) {
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_STATIC, name, "()V", null, null);
        mv.visitCode();
        if (guard) {
            mv.visitInsn(Opcodes.ACONST_NULL);
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/security/AccessController", "checkPermission",
                    "(Ljava/security/Permission;)V", false);
        }
        for (String call : calls) {
            if ("sleep".equals(call)) {
                mv.visitLdcInsn(Long.valueOf(1L));
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Thread", "sleep", "(J)V", false);
            } else if ("connect".equals(call)) {
                mv.visitInsn(Opcodes.ACONST_NULL);
                mv.visitInsn(Opcodes.ACONST_NULL);
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/net/Socket", "connect",
                        "(Ljava/net/SocketAddress;)V", false);
            } else {
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, ROUTES, call, "()V", false);
            }
        }
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(2, 0);
        mv.visitEnd();
    }

    private ClassAnalysisResult routes(ClassWriter cw, String list) throws Exception {
        cw.visitEnd();
        JarAnalysisReport report = analyzer.analyze(new AnalysisRequest(
                buildJar(cw.toByteArray(), "au/net/zeus/jgdms/bae/test/Routes.class", list), HASH, null));
        return report.getResults().get(ROUTES);
    }

    private static ClassWriter routesClass() {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, ROUTES, null, "java/lang/Object", null);
        return cw;
    }

    /**
     * The initialiser calls a native method of its own class and a helper that
     * sleeps.  The search returned the first hit, the native call one hop
     * away, so the class was NATIVE_OPACITY and the jar INCONCLUSIVE with an
     * unguarded {@code Thread.sleep} two hops away.  Runtime tier: fast.
     */
    @Test
    public void testUnguardedSleepBehindAnOpaqueNativeCall_isBlocking() throws Exception {
        ClassWriter cw = routesClass();
        cw.visitMethod(Opcodes.ACC_STATIC | Opcodes.ACC_NATIVE, "n", "()V", null, null).visitEnd();
        route(cw, "h", false, "sleep");
        route(cw, "<clinit>", false, "n", "h");
        assertEquals(ClinitVerdict.BLOCKING, routes(cw, null).getClinitVerdict());

        ClassWriter control = routesClass();
        control.visitMethod(Opcodes.ACC_STATIC | Opcodes.ACC_NATIVE, "n", "()V", null, null).visitEnd();
        route(control, "<clinit>", false, "n");
        assertEquals("control: the native call alone", ClinitVerdict.NATIVE_OPACITY,
                routes(control, null).getClinitVerdict());
    }

    /**
     * Two routes to one {@code Thread.sleep}: a short one through a method
     * that calls a permission guard, and a longer one that passes none.  The
     * search keeps the first path to a method, so the class was
     * BLOCKING_GUARDED.  Runtime tier: fast.
     */
    @Test
    public void testUnguardedRouteBehindAGuardedOne_isBlocking() throws Exception {
        ClassWriter cw = routesClass();
        route(cw, "a", true, "sleep");
        route(cw, "b", false, "c");
        route(cw, "c", false, "sleep");
        route(cw, "<clinit>", false, "a", "b");
        assertEquals(ClinitVerdict.BLOCKING, routes(cw, null).getClinitVerdict());

        ClassWriter control = routesClass();
        route(control, "a", true, "sleep");
        route(control, "<clinit>", false, "a");
        assertEquals("control: the guarded route alone", ClinitVerdict.BLOCKING_GUARDED,
                routes(control, null).getClinitVerdict());
    }

    /**
     * The opaque native call is found first, the guarded route next, and the
     * unguarded route to the same sink is a hop longer.  A class that is only
     * NATIVE_OPACITY is searched again too.  Runtime tier: fast.
     */
    @Test
    public void testUnguardedRouteBehindAnOpaqueCallAndAGuardedOne_isBlocking() throws Exception {
        ClassWriter cw = routesClass();
        cw.visitMethod(Opcodes.ACC_STATIC | Opcodes.ACC_NATIVE, "n", "()V", null, null).visitEnd();
        route(cw, "a", true, "sleep");
        route(cw, "b", false, "c");
        route(cw, "c", false, "sleep");
        route(cw, "<clinit>", false, "n", "a", "b");
        assertEquals(ClinitVerdict.BLOCKING, routes(cw, null).getClinitVerdict());

        ClassWriter control = routesClass();
        control.visitMethod(Opcodes.ACC_STATIC | Opcodes.ACC_NATIVE, "n", "()V", null, null).visitEnd();
        route(control, "a", true, "sleep");
        route(control, "<clinit>", false, "n", "a");
        assertEquals("control: no unguarded route", ClinitVerdict.NATIVE_OPACITY,
                routes(control, null).getClinitVerdict());
    }

    /**
     * The list's lines are the jar author's to choose, so only the first few
     * that refuse the jar are logged, then their number.  Runtime tier: fast.
     */
    @Test
    public void testLinesThatRefuseAJarAreLoggedUpToALimit() throws Exception {
        StringBuilder list = new StringBuilder();
        for (int i = 0; i < 50; i++) {
            list.append("not a permission line ").append(i).append('\n');
        }
        final List<LogRecord> records = new ArrayList<LogRecord>();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record.getLevel() == Level.WARNING && record.getMessage().contains("PERMISSIONS.LIST")) {
                    records.add(record);
                }
            }

            @Override
            public void flush() { }

            @Override
            public void close() { }
        };
        Logger logger = Logger.getLogger(JarAnalyzer.class.getName());
        logger.addHandler(handler);
        try {
            verdictWithList(list.toString());
        } finally {
            logger.removeHandler(handler);
        }
        assertEquals(JarAnalyzer.MAX_LINE_WARNINGS + 1, records.size());
        assertEquals(Integer.valueOf(50 - JarAnalyzer.MAX_LINE_WARNINGS),
                records.get(records.size() - 1).getParameters()[1]);
    }

    /** The analyzer the engine makes is bounded by the class's own constant.  Runtime tier: fast. */
    @Test
    public void testTheTwoArgumentConstructorBoundsTheSearches() {
        assertEquals(ClinitBlockingVisitor.MAX_EDGES_EXAMINED, analyzer.maxEdgesExamined);
    }

    /**
     * A guarded {@code Thread.sleep}, which no permission of the list guards,
     * one hop nearer than a guarded {@code Socket.connect}, whose
     * {@code SocketPermission} the list declares.  Only the first sink was
     * compared with the list, so the class stayed BLOCKING_GUARDED.  Runtime
     * tier: fast.
     */
    @Test
    public void testDeclaredGuardedSinkBehindAnotherGuardedSink_isBlockingDeclared() throws Exception {
        String list = "(java.net.SocketPermission \"*\" \"connect\")\n";
        ClassWriter cw = routesClass();
        route(cw, "a", true, "sleep");
        route(cw, "b", false, "c");
        route(cw, "c", true, "connect");
        route(cw, "<clinit>", false, "a", "b");
        assertEquals(ClinitVerdict.BLOCKING_DECLARED, routes(cw, list).getClinitVerdict());

        ClassWriter control = routesClass();
        route(control, "a", true, "sleep");
        route(control, "<clinit>", false, "a");
        assertEquals("control: the sleep alone, with the same list", ClinitVerdict.BLOCKING_GUARDED,
                routes(control, list).getClinitVerdict());
    }

    /**
     * A guard counts wherever it is on the path from the initialiser to the
     * sink, not only in the method that calls the sink.  Runtime tier: fast.
     */
    @Test
    public void testGuardTwoMethodsAboveTheSink_isBlockingGuarded() throws Exception {
        ClassWriter cw = routesClass();
        route(cw, "a", true, "b");
        route(cw, "b", false, "c");
        route(cw, "c", false, "sleep");
        route(cw, "<clinit>", false, "a");
        assertEquals(ClinitVerdict.BLOCKING_GUARDED, routes(cw, null).getClinitVerdict());

        ClassWriter control = routesClass();
        route(control, "a", false, "b");
        route(control, "b", false, "c");
        route(control, "c", false, "sleep");
        route(control, "<clinit>", false, "a");
        assertEquals("control: the same path with no guard", ClinitVerdict.BLOCKING,
                routes(control, null).getClinitVerdict());
    }

    /**
     * {@code SocketChannel.connect} is guarded by one of two permissions,
     * depending on the address, so a list that declares either one declares
     * the sink.  Runtime tier: fast.
     */
    @Test
    public void testSinkWithTwoPermissions_declaringEitherIsEnough() {
        MethodKey connect = new MethodKey("java/nio/channels/SocketChannel", "connect",
                "(Ljava/net/SocketAddress;)Z");
        String[] declarations = {
            "(java.net.SocketPermission \"example.com\" \"connect\")",
            "(java.net.NetPermission \"accessUnixDomainSocket\")" };
        for (String declaration : declarations) {
            assertEquals(declaration, ClinitVerdict.BLOCKING_DECLARED,
                    JarAnalyzer.sinkPolicy(new String[]{ declaration }).sinkVerdict(connect, true));
        }
        assertEquals("control: neither", ClinitVerdict.BLOCKING_GUARDED, JarAnalyzer.sinkPolicy(
                new String[]{ "(java.lang.RuntimePermission \"getenv\")" }).sinkVerdict(connect, true));
    }

    /**
     * A line of the list that cannot be read declares nothing; the lines after
     * it are still read.  Runtime tier: fast.
     */
    @Test
    public void testDeclarationAfterAnUnreadableLine_isStillRead() {
        MethodKey connect = new MethodKey("java/net/Socket", "connect", "(Ljava/net/SocketAddress;)V");
        String unreadable = "(java.net.SocketPermission";
        assertEquals("control: the unreadable line declares nothing", ClinitVerdict.BLOCKING_GUARDED,
                JarAnalyzer.sinkPolicy(new String[]{ unreadable }).sinkVerdict(connect, true));
        assertEquals(ClinitVerdict.BLOCKING_DECLARED, JarAnalyzer.sinkPolicy(new String[]{
            unreadable, "(java.net.SocketPermission \"*\" \"connect\")" }).sinkVerdict(connect, true));
    }

    /**
     * The searches of one jar examine a bounded number of call-graph edges:
     * here 40 methods that each call all 40, reached from 30 initialisers,
     * which is 48,030 edges (30 times 1 + 40 * 40).  Past the bound there is
     * no verdict.
     * Runtime tier: fast.
     */
    @Test
    public void testReachabilitySearchesOfOneJar_areBounded() throws Exception {
        int methods = 40;
        ClassWriter dense = new ClassWriter(0);
        dense.visit(Opcodes.V11, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, "d/Dense", null, "java/lang/Object", null);
        for (int i = 0; i < methods; i++) {
            MethodVisitor mv = dense.visitMethod(Opcodes.ACC_STATIC,
                    new StringBuilder("m").append(i).toString(), "()V", null, null);
            mv.visitCode();
            for (int j = 0; j < methods; j++) {
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, "d/Dense",
                        new StringBuilder("m").append(j).toString(), "()V", false);
            }
            mv.visitInsn(Opcodes.RETURN);
            mv.visitMaxs(0, 0);
            mv.visitEnd();
        }
        dense.visitEnd();
        Map<String, byte[]> entries = new LinkedHashMap<String, byte[]>();
        entries.put("d/Dense.class", dense.toByteArray());
        for (int i = 0; i < 30; i++) {
            String name = new StringBuilder("r/R").append(i).toString();
            ClassWriter root = new ClassWriter(0);
            root.visit(Opcodes.V11, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, name, null, "java/lang/Object", null);
            MethodVisitor mv = root.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
            mv.visitCode();
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, "d/Dense", "m0", "()V", false);
            mv.visitInsn(Opcodes.RETURN);
            mv.visitMaxs(0, 0);
            mv.visitEnd();
            root.visitEnd();
            entries.put(new StringBuilder(name).append(".class").toString(), root.toByteArray());
        }
        byte[] jar = jarOfClasses(entries);
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        java.security.PrivateKey key = kpg.generateKeyPair().getPrivate();

        assertEquals("control: within the bound the jar has a verdict", VerdictType.COMPLIANT,
                new JarAnalyzer(key, SIG_ALGORITHM, 48030L).analyze(new AnalysisRequest(jar, HASH, null))
                        .deriveVerdictType());
        try {
            VerdictType verdict = new JarAnalyzer(key, SIG_ALGORITHM, 48029L)
                    .analyze(new AnalysisRequest(jar, HASH, null)).deriveVerdictType();
            fail(new StringBuilder("one edge past the bound, and a verdict: ").append(verdict).toString());
        } catch (AnalysisException noVerdict) {
            assertTrue(noVerdict.getMessage(), noVerdict.getMessage().contains("budget"));
        }
    }

    /** A string of {@code length} characters that ends in the two digits of {@code index}. */
    private static String paddedName(int length, int index) {
        StringBuilder name = new StringBuilder(length);
        for (int i = 2; i < length; i++) {
            name.append('n');
        }
        return name.append(index / 10).append(index % 10).toString();
    }

    /**
     * Looking a method up costs time that grows with the length of its names,
     * so an edge to a method of long names counts as more than one: one more
     * for every 64 characters of {@code owner/name/descriptor}.  The graph of
     * the test above, with method names of 116 characters: the joined form of
     * each method has 128, every edge counts as 3, and the 48,030 edges are
     * 144,090.  Counted as one each, the searches within the bound took hours
     * where the names are long (measured, review of 2026-12-23).
     * Runtime tier: fast.
     */
    @Test
    public void testReachabilitySearchesOfOneJar_countAnEdgeOfLongNamesAsMore() throws Exception {
        int methods = 40;
        ClassWriter dense = new ClassWriter(0);
        dense.visit(Opcodes.V11, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, "d/Dense", null, "java/lang/Object", null);
        for (int i = 0; i < methods; i++) {
            MethodVisitor mv = dense.visitMethod(Opcodes.ACC_STATIC, paddedName(116, i), "()V", null, null);
            mv.visitCode();
            for (int j = 0; j < methods; j++) {
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, "d/Dense", paddedName(116, j), "()V", false);
            }
            mv.visitInsn(Opcodes.RETURN);
            mv.visitMaxs(0, 0);
            mv.visitEnd();
        }
        dense.visitEnd();
        Map<String, byte[]> entries = new LinkedHashMap<String, byte[]>();
        entries.put("d/Dense.class", dense.toByteArray());
        for (int i = 0; i < 30; i++) {
            String name = new StringBuilder("r/R").append(i).toString();
            ClassWriter root = new ClassWriter(0);
            root.visit(Opcodes.V11, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, name, null, "java/lang/Object", null);
            MethodVisitor mv = root.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
            mv.visitCode();
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, "d/Dense", paddedName(116, 0), "()V", false);
            mv.visitInsn(Opcodes.RETURN);
            mv.visitMaxs(0, 0);
            mv.visitEnd();
            root.visitEnd();
            entries.put(new StringBuilder(name).append(".class").toString(), root.toByteArray());
        }
        byte[] jar = jarOfClasses(entries);
        assertEquals("control: the joined form has 128 characters", 128,
                new MethodKey("d/Dense", paddedName(116, 0), "()V").toString().length());
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        java.security.PrivateKey key = kpg.generateKeyPair().getPrivate();

        assertEquals("control: within the bound the jar has a verdict", VerdictType.COMPLIANT,
                new JarAnalyzer(key, SIG_ALGORITHM, 144090L).analyze(new AnalysisRequest(jar, HASH, null))
                        .deriveVerdictType());
        try {
            VerdictType verdict = new JarAnalyzer(key, SIG_ALGORITHM, 144089L)
                    .analyze(new AnalysisRequest(jar, HASH, null)).deriveVerdictType();
            fail(new StringBuilder("one past the bound, and a verdict: ").append(verdict).toString());
        } catch (AnalysisException noVerdict) {
            assertTrue(noVerdict.getMessage(), noVerdict.getMessage().contains("budget"));
        }
    }

    /** A class of one method that calls, 100 times, one method whose name has {@code nameLength} characters. */
    private static byte[] jarOfOneHundredCalls(int nameLength) throws IOException {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, "i/I", null, "java/lang/Object", null);
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_STATIC, "m", "()V", null, null);
        mv.visitCode();
        for (int j = 0; j < 100; j++) {
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, "x/X", paddedName(nameLength, 0), "()V", false);
        }
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        cw.visitEnd();
        return jarOfClasses(Collections.singletonMap("i/I.class", cw.toByteArray()));
    }

    /**
     * The methods and calls that the classes of one jar declare are bounded,
     * and one of long names counts as more, as an edge does: every call is
     * entered in the call graph, a class file repeats a call at three bytes a
     * time, and no cap on the jar's size bounds the calls times the length of
     * their names.  Here one method (1) and 100 calls of a method whose
     * joined form has 128 characters (3 each): 301.  Past the bound there is
     * no verdict.  Runtime tier: fast.
     */
    @Test
    public void testMethodsAndCallsOfOneJar_areBoundedAndLongNamesCountAsMore() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        java.security.PrivateKey key = kpg.generateKeyPair().getPrivate();
        long edges = ClinitBlockingVisitor.MAX_EDGES_EXAMINED;
        byte[] longNames = jarOfOneHundredCalls(120);
        assertEquals("control: the joined form has 128 characters", 128,
                new MethodKey("x/X", paddedName(120, 0), "()V").toString().length());

        assertEquals("control: within the bound the jar has a verdict", VerdictType.COMPLIANT,
                new JarAnalyzer(key, SIG_ALGORITHM, edges, 301L).analyze(new AnalysisRequest(longNames, HASH, null))
                        .deriveVerdictType());
        try {
            VerdictType verdict = new JarAnalyzer(key, SIG_ALGORITHM, edges, 300L)
                    .analyze(new AnalysisRequest(longNames, HASH, null)).deriveVerdictType();
            fail(new StringBuilder("one past the bound, and a verdict: ").append(verdict).toString());
        } catch (AnalysisException noVerdict) {
            assertTrue(noVerdict.getMessage(), noVerdict.getMessage().contains("declare more methods and calls"));
        }
        // The same calls of a short name count as one each: 101.
        byte[] shortNames = jarOfOneHundredCalls(2);
        assertEquals(VerdictType.COMPLIANT,
                new JarAnalyzer(key, SIG_ALGORITHM, edges, 101L).analyze(new AnalysisRequest(shortNames, HASH, null))
                        .deriveVerdictType());
        try {
            VerdictType verdict = new JarAnalyzer(key, SIG_ALGORITHM, edges, 100L)
                    .analyze(new AnalysisRequest(shortNames, HASH, null)).deriveVerdictType();
            fail(new StringBuilder("one past the bound, and a verdict: ").append(verdict).toString());
        } catch (AnalysisException noVerdict) {
            assertTrue(noVerdict.getMessage(), noVerdict.getMessage().contains("declare more methods and calls"));
        }
    }

    // =========================================================================
    // Round 5 V1: the list is read as the class loader reads it
    // =========================================================================

    private VerdictType verdictWithList(String list) throws IOException, AnalysisException {
        return analyzer.analyze(new AnalysisRequest(buildJar(minimalClassBytes(), list), HASH, null))
                .deriveVerdictType();
    }

    /**
     * Each request for network access in the form the class loader parses, which
     * the checks did not match before round 5 (they wanted policy file syntax,
     * which the loader cannot read).  Runtime tier: fast.
     */
    @Test
    public void testNetworkRequestsInTheLoadersSyntax_areInconclusive() throws Exception {
        String[] lists = {
            "(java.net.SocketPermission \"*\" \"connect,resolve\")\n",
            "  ( java.net.SocketPermission \"*\" \"connect\" )  \n",
            "(java.net.SocketPermission \"*\" \"no-such-action\")\n",
            "(java.net.URLPermission \"http://example.org/-\" \"GET:\")\n",
            "(java.security.AllPermission)\n",
            "(net.jini.security.GrantPermission \"java.net.SocketPermission \\\"*\\\", \\\"connect\\\"\")\n",
            "(java.awt.AWTPermission \"x\")\n(java.net.SocketPermission \"h:1\" \"connect\")\n"
        };
        for (String list : lists) {
            assertEquals(list, VerdictType.INCONCLUSIVE, verdictWithList(list));
        }
    }

    /**
     * A line the loader's parser cannot read: what it asks for is unknown.
     * Policy file syntax and a byte order mark are two such lines.  Runtime
     * tier: fast.
     */
    @Test
    public void testAListLineTheLoaderCannotRead_isInconclusive() throws Exception {
        String[] lists = {
            "permission java.net.SocketPermission \"*\", \"connect\";\n",
            "permission java.awt.AWTPermission \"x\";\n",
            "(java.awt.AWTPermission \"x\"\n",
            "\uFEFF(java.awt.AWTPermission \"x\")\n",
            "(java.awt.AWTPermission \"x\") // trailing words\n"
        };
        for (String list : lists) {
            assertEquals(list, VerdictType.INCONCLUSIVE, verdictWithList(list));
        }
    }

    /** Comments of both kinds the loader skips, and permissions with no network access.  Runtime tier: fast. */
    @Test
    public void testCommentsAndPermissionsWithoutNetworkAccess_areCompliant() throws Exception {
        assertEquals(VerdictType.COMPLIANT, verdictWithList(new StringBuilder()
                .append("// (java.net.SocketPermission \"*\" \"connect\")\n")
                .append("  # permission java.security.AllPermission;\n\n")
                .append("(java.lang.RuntimePermission \"accessClassInPackage.com.sun.proxy\" \"\")\n")
                .append("(org.apache.river.api.io.DeSerializationPermission \"ATOMIC\")\n").toString()));
    }

    /**
     * Every {@code META-INF/PERMISSIONS.LIST} of this source tree, in a jar with
     * one clean class, is COMPLIANT, as it was before round 5.  Runtime tier:
     * fast (a walk of the tree).
     */
    @Test
    public void testThePermissionListsOfThisSourceTree_areCompliant() throws Exception {
        File root = new File("../../../..").getCanonicalFile();
        assertTrue(String.valueOf(root), new File(root, "qa").isDirectory());
        final List<Path> lists = new ArrayList<Path>();
        Files.walkFileTree(root.toPath(), new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                String name = dir.getFileName() == null ? "" : dir.getFileName().toString();
                return "target".equals(name) || "dist".equals(name) || ".git".equals(name)
                        ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (file.endsWith("META-INF/PERMISSIONS.LIST")) {
                    lists.add(file);
                }
                return FileVisitResult.CONTINUE;
            }
        });
        assertTrue(String.valueOf(lists), lists.size() >= 18);
        for (Path list : lists) {
            String content = new String(Files.readAllBytes(list), StandardCharsets.UTF_8);
            assertEquals(list.toString(), VerdictType.COMPLIANT, verdictWithList(content));
        }
    }

    /**
     * Two entries declaring one class refuse the jar in either order.  The
     * earlier test puts the benign one second; with "the first entry wins" that
     * one passed, and a benign class file FIRST hid the one at the class's own
     * path (Opus r4 S1).  Runtime tier: fast.
     */
    @Test
    public void testDuplicateClass_theBenignEntryFirst_jarIsNotCompliant() throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<String, byte[]>();
        entries.put("x/Decoy.class", bare(Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, "p/Evil",
                "java/lang/Object", false));
        entries.put("p/Evil.class", plainSerializableClassBytes("p/Evil"));
        assertEquals(VerdictType.NON_COMPLIANT, analyzer.analyze(
                new AnalysisRequest(jarOfClasses(entries), HASH, null)).deriveVerdictType());
    }

    private static byte[] jarOfClasses(Map<String, byte[]> entries) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (JarOutputStream jos = new JarOutputStream(baos)) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                jos.putNextEntry(new JarEntry(e.getKey()));
                jos.write(e.getValue());
                jos.closeEntry();
            }
        }
        return baos.toByteArray();
    }

    /**
     * A modular jar, as javac makes one, is analysed like any other: its
     * {@code module-info} has no super class, which threw a
     * {@code NullPointerException} out of the analysis, so a modular codebase
     * got no verdict at all (Fable review 2026-12-14, round 3).
     */
    @Test
    public void testModularJar_isAnalysedNormally() throws Exception {
        File dir = Files.createTempDirectory("bae-module-").toFile();
        File moduleSource = new File(dir, "module-info.java");
        File packageDir = new File(dir, "p");
        File classSource = new File(packageDir, "Plain.java");
        File out = new File(dir, "out");
        File moduleClass = new File(out, "module-info.class");
        File plainClass = new File(new File(out, "p"), "Plain.class");
        try {
            packageDir.mkdirs();
            Files.write(moduleSource.toPath(), "module jgdms.test.m { }".getBytes(StandardCharsets.UTF_8));
            Files.write(classSource.toPath(), "package p; public class Plain { }".getBytes(StandardCharsets.UTF_8));
            assertEquals("javac", 0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null,
                    "--release", "11", "-d", out.getPath(), moduleSource.getPath(), classSource.getPath()));
            Map<String, byte[]> entries = new LinkedHashMap<String, byte[]>();
            entries.put("module-info.class", Files.readAllBytes(moduleClass.toPath()));
            entries.put("p/Plain.class", Files.readAllBytes(plainClass.toPath()));

            JarAnalysisReport report = analyzer.analyze(new AnalysisRequest(jarOfClasses(entries), HASH, null));

            assertEquals(AtomicSerialVerdict.NA, report.getResults().get("module-info").getAtomicVerdict());
            assertEquals(AtomicSerialVerdict.NA, report.getResults().get("p/Plain").getAtomicVerdict());
            assertEquals(VerdictType.COMPLIANT, report.deriveVerdictType());
        } finally {
            for (File f : new File[]{ moduleClass, plainClass, new File(out, "p"), out, classSource,
                    packageDir, moduleSource, dir }) {
                f.delete();
            }
        }
    }

    /**
     * A class is not a module descriptor for being named {@code module-info}: a
     * loader can define one that lacks the module flag, so it is analysed like
     * any class.
     */
    @Test
    public void testClassNamedModuleInfoWithoutTheModuleFlag_isAnalysed() throws Exception {
        byte[] impostor = bare(Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, "module-info", "java/lang/Object",
                false, "java/io/Serializable");
        JarAnalysisReport report = analyzer.analyze(new AnalysisRequest(
                buildJar(impostor, "module-info.class", null), HASH, null));
        assertEquals(AtomicSerialVerdict.MISSING_CONSTRUCTOR,
                     report.getResults().get("module-info").getAtomicVerdict());
        assertEquals(VerdictType.NON_COMPLIANT, report.deriveVerdictType());
    }

    /**
     * A class file that has the module flag or no super class and is not a
     * module descriptor cannot be verified: it gets the verdict of a class that
     * cannot be parsed.  Each case differs from a descriptor in one thing.
     */
    @Test
    public void testMalformedModuleDescriptorAndRootlessClass_areRefused() throws Exception {
        String[] what = { "module flag and a super class", "module flag and an interface",
            "module flag and a method", "module flag and another name", "no super class" };
        byte[][] cases = {
            bare(Opcodes.ACC_MODULE, "module-info", "java/lang/Object", false),
            bare(Opcodes.ACC_MODULE, "module-info", null, false, "java/io/Serializable"),
            bare(Opcodes.ACC_MODULE, "module-info", null, true),
            bare(Opcodes.ACC_MODULE, "p/NotADescriptor", null, false),
            bare(Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, "p/Rootless", null, false)
        };
        for (int i = 0; i < cases.length; i++) {
            assertEquals(what[i], AtomicSerialVerdict.MISSING_CONSTRUCTOR,
                         AtomicSerialComplianceVisitor.analyze(cases[i]));
        }
    }

    /**
     * {@code java/lang/Object} is the one class with no super class; a jar's copy
     * of it, and a class whose walk up the jar's hierarchy passes a class with no
     * super class, are analysed without failing.
     */
    @Test
    public void testNullSuperClassInTheHierarchy_isWalked() throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<String, byte[]>();
        entries.put("java/lang/Object.class",
                bare(Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, "java/lang/Object", null, false));
        entries.put("p/Rootless.class", bare(Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, "p/Rootless", null, false));
        entries.put("p/Child.class",
                bare(Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, "p/Child", "p/Rootless", false));

        JarAnalysisReport report = analyzer.analyze(new AnalysisRequest(jarOfClasses(entries), HASH, null));

        assertEquals(AtomicSerialVerdict.NA, report.getResults().get("java/lang/Object").getAtomicVerdict());
        assertEquals(AtomicSerialVerdict.MISSING_CONSTRUCTOR,
                     report.getResults().get("p/Rootless").getAtomicVerdict());
        assertEquals(AtomicSerialVerdict.NA, report.getResults().get("p/Child").getAtomicVerdict());
        assertEquals(VerdictType.NON_COMPLIANT, report.deriveVerdictType());
    }

    /**
     * Builds a minimal, structurally valid class file using ASM.
     * The class has no fields, no methods other than an implicit default
     * constructor supplied by the JVM, and no {@code <clinit>}.
     */
    static byte[] minimalClassBytes() {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V11,
                 Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER,
                 "au/net/zeus/jgdms/bae/test/MinimalClass",
                 null, "java/lang/Object", null);
        // Default constructor
        MethodVisitor mv = cw.visitMethod(
                Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL,
                "java/lang/Object", "<init>", "()V", false);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(1, 1);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    /**
     * Builds an in-memory JAR containing the supplied class bytes under the
     * entry {@code au/net/zeus/jgdms/bae/test/MinimalClass.class}, and
     * optionally a {@code META-INF/PERMISSIONS.LIST} entry.
     *
     * @param classBytes        bytes of the compiled class to include
     * @param permissionsContent text content of PERMISSIONS.LIST, or
     *                           {@code null} to omit the entry
     * @return raw JAR bytes
     */
    static byte[] buildJar(byte[] classBytes, String permissionsContent)
            throws IOException {
        return buildJar(classBytes,
                "au/net/zeus/jgdms/bae/test/MinimalClass.class",
                permissionsContent);
    }

    /**
     * Builds an in-memory JAR containing the supplied class bytes under the
     * given entry name, and optionally a {@code META-INF/PERMISSIONS.LIST}
     * entry.
     *
     * @param classBytes        bytes of the compiled class to include
     * @param classEntryName    JAR entry name for the class (e.g.
     *                          {@code "com/example/Foo.class"})
     * @param permissionsContent text content of PERMISSIONS.LIST, or
     *                           {@code null} to omit the entry
     * @return raw JAR bytes
     */
    private static byte[] buildJar(byte[] classBytes,
                                   String classEntryName,
                                   String permissionsContent)
            throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (JarOutputStream jos = new JarOutputStream(baos)) {
            if (permissionsContent != null) {
                JarEntry plEntry = new JarEntry("META-INF/PERMISSIONS.LIST");
                jos.putNextEntry(plEntry);
                jos.write(permissionsContent.getBytes(StandardCharsets.UTF_8));
                jos.closeEntry();
            }
            JarEntry classEntry = new JarEntry(classEntryName);
            jos.putNextEntry(classEntry);
            jos.write(classBytes);
            jos.closeEntry();
        }
        return baos.toByteArray();
    }

    /**
     * Builds a class named {@code au/net/zeus/jgdms/bae/test/Synthetic} whose
     * {@code <clinit>} calls {@code SecurityManager.checkPermission} (a
     * permission guard) and then calls the specified blocking method.
     *
     * <p>The generated bytecode is structurally equivalent to:
     * <pre>
     *   static {
     *       new SecurityManager().checkPermission(new RuntimePermission("test"));
     *       blockingMethod(...);
     *   }
     * </pre>
     *
     * <p>The bytecode is intentionally minimal (arguments are omitted) because
     * it is analysed statically — not executed.
     */
    private static byte[] buildGuardedClinitCallingMethod(
            String blockingOwner, String blockingName, String blockingDescriptor,
            int invokeOpcode) {

        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        cw.visit(Opcodes.V11,
                 Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER,
                 "au/net/zeus/jgdms/bae/test/Synthetic",
                 null, "java/lang/Object", null);

        MethodVisitor mv = cw.visitMethod(
                Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
        mv.visitCode();

        // Emit: new SecurityManager().checkPermission(new RuntimePermission("test"))
        mv.visitTypeInsn(Opcodes.NEW, "java/lang/SecurityManager");
        mv.visitInsn(Opcodes.DUP);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL,
                "java/lang/SecurityManager", "<init>", "()V", false);
        mv.visitTypeInsn(Opcodes.NEW, "java/lang/RuntimePermission");
        mv.visitInsn(Opcodes.DUP);
        mv.visitLdcInsn("test");
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL,
                "java/lang/RuntimePermission", "<init>",
                "(Ljava/lang/String;)V", false);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL,
                "java/lang/SecurityManager", "checkPermission",
                "(Ljava/security/Permission;)V", false);

        // Emit the blocking call
        mv.visitMethodInsn(invokeOpcode,
                blockingOwner, blockingName, blockingDescriptor, false);

        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(4, 0);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    // =========================================================================
    // R3: the jar is written to a private directory by the shared helper
    // =========================================================================

    /** Entries of java.io.tmpdir that the engine's copy would leave. */
    private static List<String> engineCopies() {
        String[] names = new File(System.getProperty("java.io.tmpdir")).list();
        List<String> found = new ArrayList<String>();
        if (names != null) {
            for (String name : names) {
                if (name.startsWith("jgdms-bae-")) found.add(name);
            }
        }
        return found;
    }

    /**
     * Analysis needs a file (the loader reads the central directory, see
     * {@link JarAnalyzer#analyze}); the engine writes it through
     * {@code PrivateJarCopy}, whose own domain holds the file permissions
     * (Fable review 2026-12-14, R3).  The child denies every
     * {@code FilePermission} to the engine's domain and to the test's, so this
     * fails if the engine touches the temporary directory itself.  The test's
     * domain is also denied {@code RuntimePermission("createPrivateJarCopy")},
     * so the analysis fails if the engine does not make the copy in its own
     * {@code doPrivileged}.  Nothing is left behind.  Runtime tier: moderate
     * (one JVM start).
     */
    @Test
    public void theEngineNeedsNoFilePermissionToAnalyseAJarUnderASecurityManager() throws Exception {
        List<String> before = engineCopies();
        String output = ForkedJvm.run(SmChild.class.getName());
        org.junit.Assert.assertTrue(output, output.contains("OK"));
        List<String> after = engineCopies();
        after.removeAll(before);
        org.junit.Assert.assertTrue(new StringBuilder("no copy of the jar is left behind: ")
                .append(after).toString(), after.isEmpty());
    }

    /**
     * The engine closes its copy of the jar when the analysis is over.  The
     * check above runs after the child JVM has exited, when the copy's shutdown
     * hook has removed whatever was left, so an engine that never called
     * {@code close()} passed it (mutant, Opus review 2026-12-14, round 2, T6).
     * The child looks inside its own JVM, before it exits.
     */
    @Test
    public void theEngineClosesItsCopyWhenTheAnalysisIsOver() throws Exception {
        String output = ForkedJvm.run(CloseChild.class.getName());
        org.junit.Assert.assertTrue(output, output.contains("OK none left"));
    }

    /** Analyses a jar and lists the engine's copies still present before the JVM exits. */
    public static final class CloseChild {
        public static void main(String[] args) throws Exception {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
            kpg.initialize(1024);
            JarAnalyzer analyzer = new JarAnalyzer(kpg.generateKeyPair().getPrivate(), SIG_ALGORITHM);
            byte[] jarBytes = buildJar(minimalClassBytes(), null);
            List<String> before = engineCopies();
            JarAnalysisReport report = analyzer.analyze(new AnalysisRequest(jarBytes, HASH, null));
            if (report.getResults().isEmpty()) {
                System.out.println("FAIL no class was analysed");
                System.exit(1);
            }
            List<String> left = engineCopies();
            left.removeAll(before);
            System.out.println(left.isEmpty() ? "OK none left"
                    : new StringBuilder("FAIL copies left before the JVM exits: ").append(left).toString());
            System.exit(left.isEmpty() ? 0 : 1);
        }
    }

    /** Analyses a jar with a SecurityManager whose Policy denies FilePermission to the engine and test domains. */
    public static final class SmChild {
        public static void main(String[] args) throws Exception {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
            kpg.initialize(1024);
            final JarAnalyzer analyzer = new JarAnalyzer(kpg.generateKeyPair().getPrivate(), SIG_ALGORITHM);
            byte[] jarBytes = buildJar(minimalClassBytes(), null);
            final String engine = JarAnalyzer.class.getProtectionDomain().getCodeSource().getLocation().toString();
            final String tests = SmChild.class.getProtectionDomain().getCodeSource().getLocation().toString();
            java.security.Policy.setPolicy(new java.security.Policy() {
                @Override
                public boolean implies(java.security.ProtectionDomain domain, java.security.Permission permission) {
                    java.security.CodeSource source = domain.getCodeSource();
                    String where = source == null || source.getLocation() == null
                            ? "" : source.getLocation().toString();
                    boolean denied = where.equals(engine) || where.equals(tests);
                    // The caller (this test) holds no permission to create a private jar copy:
                    // the engine's own doPrivileged supplies the engine's (T1, round 3).
                    boolean callerWithoutCopyPermission = where.equals(tests)
                            && permission instanceof RuntimePermission
                            && "createPrivateJarCopy".equals(permission.getName());
                    return !(denied && permission instanceof java.io.FilePermission)
                            && !callerWithoutCopyPermission;
                }
            });
            System.setSecurityManager(new SecurityManager());
            JarAnalysisReport report = analyzer.analyze(new AnalysisRequest(jarBytes, HASH, null));
            if (report.getResults().isEmpty()) {
                System.out.println("FAIL no class was analysed");
                System.exit(1);
            }
            System.out.println("OK");
            System.exit(0);
        }
    }
}
