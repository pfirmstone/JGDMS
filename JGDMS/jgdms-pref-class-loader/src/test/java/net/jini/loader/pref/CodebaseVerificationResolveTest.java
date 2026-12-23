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
package net.jini.loader.pref;

import au.net.zeus.jgdms.api.codebase.RegistryVerdict;
import au.net.zeus.jgdms.api.codebase.VerdictRegistry;
import au.net.zeus.jgdms.api.codebase.VerdictType;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.JarURLConnection;
import java.net.ResponseCache;
import java.net.Socket;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.CodeSource;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Permission;
import java.security.Policy;
import java.security.Principal;
import java.security.Signature;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import net.jini.export.CodebaseAccessor;
import net.jini.io.MarshalledInstance;
import net.jini.core.constraint.RemoteMethodControl;
import org.apache.river.api.net.PrivateJarCopy;
import org.apache.river.api.net.Uri;
import org.apache.river.api.security.PermissionGrant;
import org.apache.river.api.security.RevocablePolicy;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * End-to-end tests of {@code PreferredProxyCodebaseProvider.resolve} against a
 * local HTTP server and a scripted verdict registry: what is verified is what
 * is loaded, and what is refused is neither loaded nor granted anything.
 *
 * <p>CL-ATOMICDER-0012 (a directory codebase gets no verdict yet is searched),
 * CL-ATOMICDER-0013 (a verified jar's {@code Class-Path} and {@code INDEX.LIST}
 * name jars with no verdict), CL-ATOMICDER-0015 (the jar is hashed from one
 * download and loaded from a second), CL-ATOMICDER-0022 (download permissions
 * are granted before the verdict check and kept when it refuses).
 *
 * <p>Runtime tier: moderate (a few seconds: RSA key generation, javac of two
 * tiny sources once, a loopback HTTP server per test).
 */
public class CodebaseVerificationResolveTest {

    static final String SIG_ALG = "SHA256withRSA";
    static KeyPair keys;
    private static File classesDir;

    private JarServer server;
    final Map<String, VerdictType> verdicts =
            new ConcurrentHashMap<String, VerdictType>();
    private Policy savedPolicy;
    private ResponseCache savedResponseCache;

    // ------------------------------------------------------------------
    // fixtures
    // ------------------------------------------------------------------

    /** The registry key pair and the compiled classes; shared with the forked-JVM tests of this package. */
    static synchronized void initFixtures() throws Exception {
        if (keys == null) {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
            kpg.initialize(2048);
            keys = kpg.generateKeyPair();
        }
        if (classesDir == null) {
            classesDir = compile();
        }
    }

    @Before
    public void setUp() throws Exception {
        initFixtures();
        server = new JarServer();
        VerdictRegistryHolder.set(registry());
        PreferredProxyCodebaseProvider.clearVerdictCache();
        PreferredProxyCodebaseProvider.setVerdictRetryBaseDelayMs(0L);
        PreferredProxyCodebaseProvider.setVerdictRegistryPublicKey(keys.getPublic(), SIG_ALG);
        savedPolicy = null;
        // DirtyChai installs a jar ResponseCache (java.security.DigestCodeSource$JarResponseCache)
        // that serves a second fetch of a URL from the first, which hides the double
        // download; a stock JDK has none.  Remove it so the test sees the stock behaviour.
        savedResponseCache = ResponseCache.getDefault();
        ResponseCache.setDefault(null);
    }

    @After
    public void tearDown() throws Exception {
        for (ClassLoader held : HELD) {
            if (held instanceof PreferredClassLoader) {
                ((PreferredClassLoader) held).close();
            }
        }
        HELD.clear();
        server.close();
        ResponseCache.setDefault(savedResponseCache);
        VerdictRegistryHolder.set(null);
        PreferredProxyCodebaseProvider.resetVerdictRetryBaseDelayMs();
        PreferredProxyCodebaseProvider.setVerdictRegistryPublicKey(null, null);
        PreferredProxyCodebaseProvider.clearVerdictCache();
        if (savedPolicy != null) {
            Policy.setPolicy(savedPolicy);
        }
    }

    /** Compiles p.Marker (ORIGIN = "A" and "B" variants), p.Extra and p2.Extra2 into a temp tree. */
    private static File compile() throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        Assume.assumeNotNull("needs a JDK with a compiler", compiler);
        File root = Files.createTempDirectory("jgdms-codebase-test-").toFile();
        String[][] sources = {
            {"a/p/Marker.java", "package p; public class Marker { public static final String ORIGIN = \"A\"; }"},
            {"b/p/Marker.java", "package p; public class Marker { public static final String ORIGIN = \"B\"; }"},
            {"e/p/Extra.java", "package p; public class Extra { }"},
            {"e/p2/Extra2.java", "package p2; public class Extra2 { }"},
        };
        List<String> args = new ArrayList<String>();
        for (String[] source : sources) {
            File file = new File(root, new StringBuilder("src/").append(source[0]).toString());
            file.getParentFile().mkdirs();
            Files.write(file.toPath(), source[1].getBytes(StandardCharsets.UTF_8));
        }
        for (String variant : new String[]{ "a", "b", "e" }) {
            File out = new File(root, new StringBuilder("classes/").append(variant).toString());
            out.mkdirs();
            args.clear();
            args.add("-d");
            args.add(out.getPath());
            collectJava(new File(root, new StringBuilder("src/").append(variant).toString()), args);
            assertEquals(0, compiler.run(null, null, null, args.toArray(new String[0])));
        }
        return new File(root, "classes");
    }

    private static void collectJava(File dir, List<String> into) {
        for (File f : dir.listFiles()) {
            if (f.isDirectory()) collectJava(f, into);
            else if (f.getName().endsWith(".java")) into.add(f.getPath());
        }
    }

    /** A jar of the classes under {@code classes/<variant>}, plus the given extra entries. */
    static byte[] jar(String variant, Manifest manifest, String indexList) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        JarOutputStream jos = manifest != null
                ? new JarOutputStream(bytes, manifest) : new JarOutputStream(bytes);
        File root = new File(classesDir, variant);
        addClasses(jos, root, root);
        if (indexList != null) {
            jos.putNextEntry(new JarEntry("META-INF/INDEX.LIST"));
            jos.write(indexList.getBytes(StandardCharsets.UTF_8));
            jos.closeEntry();
        }
        jos.close();
        return bytes.toByteArray();
    }

    private static void addClasses(JarOutputStream jos, File root, File dir) throws IOException {
        for (File f : dir.listFiles()) {
            if (f.isDirectory()) {
                addClasses(jos, root, f);
            } else {
                String name = root.toPath().relativize(f.toPath()).toString().replace('\\', '/');
                jos.putNextEntry(new JarEntry(name));
                jos.write(Files.readAllBytes(f.toPath()));
                jos.closeEntry();
            }
        }
    }

    private static Manifest manifestWithClassPath(String classPath) {
        Manifest m = new Manifest();
        m.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        m.getMainAttributes().put(Attributes.Name.CLASS_PATH, classPath);
        return m;
    }

    static String sha256(byte[] bytes) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder sb = new StringBuilder();
        for (byte b : d) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    /** Answers getVerdictByHash from {@link #verdicts}: a signed verdict, or null. */
    VerdictRegistry registry() {
        return (VerdictRegistry) Proxy.newProxyInstance(
                VerdictRegistry.class.getClassLoader(),
                new Class<?>[]{ VerdictRegistry.class },
                new InvocationHandler() {
                    public Object invoke(Object proxy, Method method, Object[] args)
                            throws Throwable {
                        if (!"getVerdictByHash".equals(method.getName())) {
                            throw new UnsupportedOperationException(method.getName());
                        }
                        String hash = (String) args[0];
                        VerdictType type = verdicts.get(hash);
                        return type == null ? null : signed(hash, type);
                    }
                });
    }

    private static RegistryVerdict signed(String hash, VerdictType type) throws Exception {
        Uri[] urls = new Uri[]{ new Uri(new StringBuilder("urn:sha256:").append(hash).toString()) };
        long ts = System.currentTimeMillis();
        Signature sig = Signature.getInstance(SIG_ALG);
        sig.initSign(keys.getPrivate());
        sig.update(RegistryVerdict.signedContent(new String[]{ urls[0].toString() }, type, ts));
        return new RegistryVerdict(urls, type, ts, sig.sign());
    }

    private static CodebaseAccessor accessor(final String path) {
        InvocationHandler h = new InvocationHandler() {
            public Object invoke(Object proxy, Method method, Object[] args) {
                switch (method.getName()) {
                    case "getClassAnnotation": return path;
                    case "setConstraints": return proxy;
                    case "hashCode": return System.identityHashCode(proxy);
                    case "equals": return proxy == (args == null ? null : args[0]);
                    case "toString": return "accessorProxy";
                    default: return null;
                }
            }
        };
        return (CodebaseAccessor) Proxy.newProxyInstance(
                CodebaseAccessor.class.getClassLoader(),
                new Class<?>[]{ CodebaseAccessor.class, RemoteMethodControl.class }, h);
    }

    /**
     * The service proxy of {@link #resolve}: records the loader that
     * {@code resolve} unmarshals it with.
     */
    static final class LoaderCapture extends MarshalledInstance {
        private static final long serialVersionUID = 1L;
        volatile ClassLoader loader;

        LoaderCapture() throws IOException {
            super("service");
        }

        @Override
        public Object get(ClassLoader defaultLoader, boolean verifyCodebaseIntegrity,
                ClassLoader verifierLoader, Collection context) {
            loader = defaultLoader;
            return "service";
        }
    }

    /**
     * The loaders {@link #resolve} built, held strongly until the test ends.
     * {@code PreferredProxyCodebaseProvider.CACHE} holds its loaders weakly, and a
     * loader that becomes unreachable has its verified copies removed by the
     * cleaner.  The tests looked at the copies, or called {@link #loaderFor}, some
     * time after resolve() returned, and a collection in between removed the copy
     * first ("resolve() wrote one verified copy expected:<1> but was:<0>", about
     * 5 runs in 10 under load).  The loader is captured inside resolve(), where it
     * is still reachable, so every test holds it from the moment it exists.
     */
    private static final List<ClassLoader> HELD =
            Collections.synchronizedList(new ArrayList<ClassLoader>());

    /** resolve() as the unmarshalling stream calls it; the loader it built is held until tearDown. */
    private static Object resolve(String path) throws Exception {
        LoaderCapture capture = new LoaderCapture();
        Object proxy = resolveInto(path, capture);
        if (capture.loader != null) {
            HELD.add(capture.loader);
        }
        return proxy;
    }

    /** resolve() with {@code capture} as the service proxy: the caller decides how long the loader is held. */
    private static Object resolveInto(String path, LoaderCapture capture) throws Exception {
        Collection context = new ArrayList();
        return new PreferredProxyCodebaseProvider().resolve(accessor(path), capture,
                CodebaseVerificationResolveTest.class.getClassLoader(), null, context);
    }

    /** resolve() for a given bootstrap proxy, so two calls can share one loader cache key. */
    private static Object resolveWith(CodebaseAccessor bootstrap) throws Exception {
        Collection context = new ArrayList();
        return new PreferredProxyCodebaseProvider().resolve(bootstrap,
                new MarshalledInstance("service"),
                CodebaseVerificationResolveTest.class.getClassLoader(), null, context);
    }

    /** As {@link #resolveWith(CodebaseAccessor)}, with the loader recorded in {@code capture}. */
    private static Object resolveWith(CodebaseAccessor bootstrap, LoaderCapture capture) throws Exception {
        Collection context = new ArrayList();
        return new PreferredProxyCodebaseProvider().resolve(bootstrap, capture,
                CodebaseVerificationResolveTest.class.getClassLoader(), null, context);
    }

    /** The loader resolve() built for the codebase whose first URL is {@code firstUrl}. */
    private static ClassLoader loaderFor(String firstUrl) {
        for (ClassLoader loader : PreferredProxyCodebaseProvider.CACHE.values()) {
            if (loader instanceof PreferredClassLoader) {
                URL[] urls = ((PreferredClassLoader) loader).getURLs();
                if (urls.length > 0 && urls[0].toString().equals(firstUrl)) {
                    return loader;
                }
            }
        }
        return null;
    }

    private static String origin(ClassLoader loader) throws Exception {
        return (String) loader.loadClass("p.Marker").getField("ORIGIN").get(null);
    }

    // ------------------------------------------------------------------
    // CL-ATOMICDER-0015: load the bytes that were hashed
    // ------------------------------------------------------------------

    /**
     * The server answers the first download with jar A, the one the registry
     * calls COMPLIANT, and every later download with jar B.  The jar is
     * downloaded once by resolve() and the loader serves A.
     */
    @Test
    public void theLoaderServesTheBytesThatWereHashed_notASecondDownload() throws Exception {
        byte[] jarA = jar("a", null, null);
        byte[] jarB = jar("b", null, null);
        server.serve("/app.jar", jarA, jarB);
        verdicts.put(sha256(jarA), VerdictType.COMPLIANT);
        String url = server.url("/app.jar");

        assertEquals("service", resolve(url));

        // Counted before any class is defined: defining a class on DirtyChai fetches the
        // code source URL once more to digest it (DigestCodeSource.computeDigest), which
        // is a platform step, not the loader reading its jar.
        assertEquals("resolve() downloads the jar once: hashed and loaded from the same fetch",
                1, server.gets("/app.jar"));

        ClassLoader loader = loaderFor(url);
        assertNotNull("resolve() built a loader", loader);
        if (platformDigestsCodeSources()) {
            // The class bytes are the verified A, and the platform's own read
            // for the digest is answered with B, so the class is refused.
            assertRefusedForItsDigest(loader, "p.Marker");
            // resolve()'s download, then one platform read for each of the two attempts
            assertEquals("and none by the loader", 3, server.gets("/app.jar"));
        } else {
            assertEquals("the loader serves the verified bytes, not a second download",
                    "A", origin(loader));
            assertEquals(1, server.gets("/app.jar"));
        }
    }

    // ------------------------------------------------------------------
    // Round 5 V3: the code source digest is of the verified bytes
    // ------------------------------------------------------------------

    private static boolean platformDigestsCodeSources() {
        try {
            Class.forName("java.security.DigestCodeSource");
            return true;
        } catch (ClassNotFoundException stockJdk) {
            return false;
        }
    }

    private static void assertRefusedForItsDigest(ClassLoader loader, String name) throws Exception {
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                Class<?> defined = loader.loadClass(name);
                fail(new StringBuilder("defined under a digest of another jar: ").append(defined).toString());
            } catch (IllegalStateException refused) {
                assertTrue(refused.getMessage(), refused.getMessage().contains("digest"));
            }
        }
    }

    /**
     * On DirtyChai the protection domain's digest is computed from a second read
     * of the URL, and policy grants key on it.  A server that answers that read
     * with a jar the client trusts gave the verified jar's class that jar's
     * grants (measured 2026-12-23).  The class is refused, whichever way the
     * second answer differs; an honest server's class carries the digest of the
     * verified bytes.
     */
    @Test
    public void aClassIsNotDefinedUnderTheDigestOfAnotherJar() throws Exception {
        Assume.assumeTrue("needs DigestCodeSource", platformDigestsCodeSources());
        byte[] jarA = jar("a", null, null);
        byte[] jarB = jar("b", null, null);
        verdicts.put(sha256(jarA), VerdictType.COMPLIANT);

        server.serve("/swapped.jar", jarA, jarB);
        String url = server.url("/swapped.jar");
        resolve(url);
        assertRefusedForItsDigest(loaderFor(url), "p.Marker");

        server.serve("/honest.jar", jarA);
        url = server.url("/honest.jar");
        resolve(url);
        CodeSource source = loaderFor(url).loadClass("p.Marker").getProtectionDomain().getCodeSource();
        byte[] digest = (byte[]) source.getClass().getMethod("getDigest").invoke(source);
        StringBuilder hex = new StringBuilder();
        for (byte b : digest) {
            hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        assertEquals(sha256(jarA), hex.toString());
    }

    // ------------------------------------------------------------------
    // Round 5 V2: resources come from the verified copy too
    // ------------------------------------------------------------------

    private static String text(InputStream in) throws IOException {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            for (int n = in.read(buf); n > 0; n = in.read(buf)) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            in.close();
        }
    }

    private static byte[] jarWithResources(String variant, String first, String second) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        JarOutputStream jos = new JarOutputStream(bytes);
        File root = new File(classesDir, variant);
        addClasses(jos, root, root);
        String[][] entries = {{ "r.txt", first }, { "d/r 2.txt", second }};
        for (String[] entry : entries) {
            jos.putNextEntry(new JarEntry(entry[0]));
            jos.write(entry[1].getBytes(StandardCharsets.UTF_8));
            jos.closeEntry();
        }
        jos.close();
        return bytes.toByteArray();
    }

    private static void assertNotOpened(URL url) {
        try {
            url.openStream().close();
            fail(new StringBuilder("opened: ").append(url).toString());
        } catch (IOException expected) {
        }
    }

    /**
     * The server answers the first download with the verified jar and every
     * later one with another.  Each way of reading a resource gives the
     * verified bytes, under the URL the remote jar would have, with one
     * download.  Before round 5 the JDK's {@code jar:} handler downloaded the
     * jar again and the second answer was served.
     */
    @Test
    public void resourcesAreServedFromTheVerifiedCopy() throws Exception {
        byte[] app = jarWithResources("a", "verified", "second");
        byte[] swapped = jarWithResources("b", "SWAPPED", "SWAPPED");
        server.serve("/app.jar", app);
        verdicts.put(sha256(app), VerdictType.COMPLIANT);
        String url = server.url("/app.jar");
        resolve(url);
        ClassLoader loader = loaderFor(url);
        assertEquals("A", origin(loader));
        // From here every request is answered with the other jar, and counted again from none.
        server.serve("/app.jar", swapped);

        URL resource = loader.getResource("r.txt");
        assertEquals(new StringBuilder("jar:").append(url).append("!/r.txt").toString(), resource.toString());
        assertEquals("verified", text(resource.openStream()));
        assertEquals("verified", text(loader.getResourceAsStream("r.txt")));
        List<URL> all = Collections.list(loader.getResources("r.txt"));
        assertEquals(1, all.size());
        assertEquals("verified", text(all.get(0).openStream()));
        assertEquals("a name that needs quoting", "second", text(loader.getResourceAsStream("d/r 2.txt")));
        assertEquals("a relative reference", "second", text(new URL(resource, "d/r%202.txt").openStream()));
        assertEquals("a reference from the jar's root", "second",
                text(new URL(resource, "/d/r%202.txt").openStream()));
        assertNotOpened(new URL(resource, "../other.jar!/r.txt"));
        assertNotOpened(new URL(resource, "no-such-entry"));

        JarURLConnection connection = (JarURLConnection) resource.openConnection();
        assertEquals(url, connection.getJarFileURL().toString());
        assertEquals("r.txt", connection.getEntryName());
        assertEquals("verified".length(), connection.getContentLength());
        connection.getJarFile().close();
        assertEquals("not one download for any of it", 0, server.gets("/app.jar"));
        assertEquals("a caller closing the jar it was given does not close it for the loader",
                "second", text(loader.getResourceAsStream("d/r 2.txt")));
        assertEquals("verified", text(resource.openStream()));

        URL whole = new URL(resource, "/");
        ((PreferredClassLoader) loader).close();
        assertNotOpened(resource);
        // a URL naming the whole jar has no entry to look up, and must still ask for the jar
        URLConnection ofTheJar = whole.openConnection();
        try {
            ofTheJar.connect();
            fail("connected to the jar of a closed loader");
        } catch (IOException expected) {
        }
    }

    /**
     * A resource connection of a verified jar answers as the JDK's {@code jar:}
     * connection to the same URL: {@code connect()} fails for an entry the jar
     * has not, and the date is the jar's.
     */
    @Test
    public void aResourceConnectionAnswersAsTheJarConnectionOfTheJdk() throws Exception {
        assertConnectionAsTheJdks("/dated.jar", "a", "Tue, 15 Nov 1994 12:45:26 GMT", 784903526000L);
        assertConnectionAsTheJdks("/undated.jar", "b", null, 0L);
    }

    private void assertConnectionAsTheJdks(String path, String origin, String lastModified, long date)
            throws Exception {
        byte[] app = jarWithResources(origin, "verified", "second");
        server.serve(path, app);
        server.lastModified = lastModified;
        verdicts.put(sha256(app), VerdictType.COMPLIANT);
        String url = server.url(path);
        resolve(url);
        URL resource = loaderFor(url).getResource("r.txt");
        String jar = new StringBuilder("jar:").append(url).append("!/").toString();

        for (URL present : new URL[]{ new URL(jar.concat("r.txt")), resource }) {
            URLConnection connection = present.openConnection();
            connection.setUseCaches(false);
            connection.connect();
            assertEquals(present.toString(), date, connection.getLastModified());
            connection.getInputStream().close();
        }
        // a URL that names the whole jar, resolved from a resource so that this loader serves it
        URL whole = new URL(resource, "/");
        assertEquals("control: no entry named", jar, whole.toExternalForm());
        URLConnection ofTheJar = whole.openConnection();
        ofTheJar.setUseCaches(false);
        ofTheJar.connect();
        assertEquals(date, ofTheJar.getLastModified());
        for (URL absent : new URL[]{ new URL(jar.concat("no-such-entry")), new URL(resource, "no-such-entry") }) {
            URLConnection connection = absent.openConnection();
            connection.setUseCaches(false);
            try {
                connection.connect();
                fail(new StringBuilder("connected to ").append(absent).toString());
            } catch (FileNotFoundException expected) {
            }
        }
    }

    /** A 203 or any other answer than 200 is not a download of the codebase. */
    @Test
    public void aCodebaseAnsweredWithAStatusOtherThan200IsRefused() throws Exception {
        byte[] app = jar("a", null, null);
        verdicts.put(sha256(app), VerdictType.COMPLIANT);
        for (String status : new String[]{ "203 Non-Authoritative Information", "206 Partial Content" }) {
            String path = new StringBuilder("/").append(status.substring(0, 3)).append(".jar").toString();
            server.serve(path, app);
            server.status = status;
            try {
                resolve(server.url(path));
                fail(new StringBuilder("accepted a jar answered ").append(status).toString());
            } catch (IOException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains(status.substring(0, 3)));
            }
            assertNull("no loader", loaderFor(server.url(path)));
        }
    }

    // ------------------------------------------------------------------
    // Round 5 V7: behaviour that nothing failed for (surviving mutants of review round 4)
    // ------------------------------------------------------------------

    /**
     * A jar of the search path for which there is no verified copy is refused,
     * not downloaded: with the refusal replaced by the superclass's download,
     * every test stayed green (Opus r4 S7, Fable r4 M12).
     */
    @Test
    public void aJarWithNoVerifiedCopyIsNotDownloaded() throws Exception {
        byte[] app = jar("a", null, null);
        byte[] extra = jar("e", null, null);
        server.serve("/app.jar", app);
        server.serve("/extra.jar", extra);
        final URL[] urls = { new URL(server.url("/app.jar")), new URL(server.url("/extra.jar")) };
        final PrivateJarCopy copy = PrivateJarCopy.create(app, "jgdms-verified-", true);
        PreferredClassLoader loader = new PreferredClassLoader(urls, getClass().getClassLoader(), null, false,
                null, PreferredClassLoader.getLoaderAccessControlContext(urls), null,
                Collections.singletonMap(urls[0].toExternalForm(), copy));
        HELD.add(loader);
        assertEquals("control: the jar with a copy is served", "A", origin(loader));
        try {
            Class<?> loaded = loader.loadClass("p2.Extra2");
            fail(new StringBuilder("loaded from a jar with no verified copy: ").append(loaded).toString());
        } catch (ClassNotFoundException expected) {
            // refused
        }
        assertNull("nor its resources", loader.getResource("p2/Extra2.class"));
        assertEquals("never downloaded", 0, server.gets("/extra.jar"));
    }

    /**
     * The loser of the race for the loader cache saw INCONCLUSIVE: the cached
     * loader, which another call verified COMPLIANT, is marked inconclusive
     * (Fable r4 M11: not passing the mark on left every test green).
     */
    @Test
    public void theLosersInconclusiveVerdictIsPassedOnToTheCachedLoader() throws Exception {
        byte[] app = jar("a", null, null);
        server.serve("/app.jar", app);
        final String url = server.url("/app.jar");
        final String hash = sha256(app);
        final AtomicBoolean raced = new AtomicBoolean();
        final CodebaseAccessor bootstrap = accessor(url);
        final VerdictRegistry answering = registry();
        VerdictRegistry racing = (VerdictRegistry) Proxy.newProxyInstance(
                VerdictRegistry.class.getClassLoader(),
                new Class<?>[]{ VerdictRegistry.class },
                new InvocationHandler() {
                    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                        if (!"getVerdictByHash".equals(method.getName())) {
                            throw new UnsupportedOperationException(method.getName());
                        }
                        if (raced.compareAndSet(false, true)) {
                            verdicts.put(hash, VerdictType.COMPLIANT);
                            assertEquals("service", resolveWith(bootstrap));
                            verdicts.put(hash, VerdictType.INCONCLUSIVE);
                        }
                        return answering.getVerdictByHash((String) args[0]);
                    }
                });
        PreferredProxyCodebaseProvider.setInconclusiveStrictMode(false);
        try {
            VerdictRegistryHolder.set(racing);
            assertEquals("service", resolveWith(bootstrap));
            assertTrue("control: the other resolve() ran inside this one", raced.get());
            Class<?> marker = loaderFor(url).loadClass("p.Marker");
            assertEquals("not verified", verifiedCheck(marker, url));
        } finally {
            PreferredProxyCodebaseProvider.resetInconclusiveStrictMode();
        }
    }

    /**
     * A list entry over the size limit is not read, and a codebase whose
     * preferred list cannot be read loads nothing (Fable r4 M27: with the limit
     * removed every test stayed green).
     */
    @Test
    public void anOversizedPreferredListInAVerifiedJarIsRefused() throws Exception {
        byte[] line = "# padding padding padding padding padding padding padding padding\n"
                .getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream list = new ByteArrayOutputStream();
        list.write("PreferredResources-Version: 1.0\nPreferred: false\n".getBytes(StandardCharsets.UTF_8));
        while (list.size() <= 4 * 1024 * 1024) {
            list.write(line);
        }
        byte[] app = jarWithEntry("a", "META-INF/PREFERRED.LIST", list.toByteArray());
        server.serve("/app.jar", app);
        verdicts.put(sha256(app), VerdictType.COMPLIANT);
        String url = server.url("/app.jar");
        resolve(url);
        try {
            Class<?> loaded = loaderFor(url).loadClass("p.Marker");
            fail(new StringBuilder("loaded with a preferred list that was not read: ").append(loaded).toString());
        } catch (ClassNotFoundException expected) {
            assertTrue(String.valueOf(expected.getCause()),
                    String.valueOf(expected.getCause()).contains("exceeds"));
        }
    }

    // ------------------------------------------------------------------
    // Fable review 2026-12-23: an entry stored under a directory name
    // ------------------------------------------------------------------

    /** The jar of {@code classes/<variant>} with one more entry of the given name and data. */
    private static byte[] jarWithEntry(String variant, String entryName, byte[] data) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        JarOutputStream jos = new JarOutputStream(bytes);
        File root = new File(classesDir, variant);
        addClasses(jos, root, root);
        jos.putNextEntry(new JarEntry(entryName));
        jos.write(data);
        jos.closeEntry();
        jos.close();
        return bytes.toByteArray();
    }

    /**
     * A class file stored in an entry named as a directory,
     * {@code p/Marker.class/}, is not a class of the jar.
     * {@code JarFile.getJarEntry("p/Marker.class")} answers with that entry when
     * no entry has the exact name, and the loader defined the class from it,
     * while the bytecode analysis, which takes the names ending in
     * {@code .class} for classes, never saw it: a jar with a COMPLIANT verdict
     * loaded a class nobody analysed (Fable review 2026-12-23, measured).
     */
    @Test
    public void aClassStoredUnderADirectoryNameIsNotDefined() throws Exception {
        byte[] hidden = Files.readAllBytes(new File(classesDir, "a/p/Marker.class").toPath());
        byte[] app = jarWithEntry("e", "p/Marker.class/", hidden);
        server.serve("/app.jar", app);
        verdicts.put(sha256(app), VerdictType.COMPLIANT);
        String url = server.url("/app.jar");

        assertEquals("service", resolve(url));
        ClassLoader loader = loaderFor(url);
        assertNotNull("resolve() built a loader", loader);
        assertEquals("control: the loader serves the jar's ordinary classes",
                "p.Extra", loader.loadClass("p.Extra").getName());
        try {
            Class<?> defined = loader.loadClass("p.Marker");
            fail(new StringBuilder("a class was defined from a directory entry: ").append(defined)
                    .append(", ORIGIN ").append(defined.getField("ORIGIN").get(null)).toString());
        } catch (ClassNotFoundException expected) {
            // the jar has no entry named p/Marker.class
        }
    }

    /**
     * The same for the preferred list: {@code META-INF/PREFERRED.LIST/} is not
     * the jar's preferred list.  With the list read from that entry every class
     * of the jar was preferred, so the jar's {@code p.Marker} (A) was defined
     * where the parent's (B) should have been.
     */
    @Test
    public void aPreferredListStoredUnderADirectoryNameIsNotRead() throws Exception {
        byte[] list = "PreferredResources-Version: 1.0\nPreferred: true\n".getBytes(StandardCharsets.UTF_8);
        byte[] app = jarWithEntry("a", "META-INF/PREFERRED.LIST/", list);
        URL url = new URL("http://localhost:1/app.jar");
        java.net.URLClassLoader parent = new java.net.URLClassLoader(
                new URL[]{ new File(classesDir, "b").toURI().toURL() }, null);
        org.apache.river.api.net.PrivateJarCopy copy =
                org.apache.river.api.net.PrivateJarCopy.create(app, "jgdms-verified-", true);
        PreferredClassLoader loader = new PreferredClassLoader(new URL[]{ url }, parent, null, false, null,
                null, null, Collections.singletonMap(url.toExternalForm(), copy));
        try {
            assertEquals("control: the parent has its own p.Marker", "B", origin(parent));
            assertEquals("a list in a directory entry made the jar's classes preferred", "B", origin(loader));
        } finally {
            loader.close();
            parent.close();
        }
    }

    // ------------------------------------------------------------------
    // Fable review round 5: a line of PERMISSIONS.LIST names any class
    // ------------------------------------------------------------------

    /** What ran of {@link ListTripwire}: 100 for its static initialiser, 1 for each constructor call. */
    static final AtomicInteger LIST_TRIPWIRE = new AtomicInteger();

    /** A class of the client's own class path that is not a Permission. */
    public static final class ListTripwire {
        static {
            LIST_TRIPWIRE.addAndGet(100);
        }

        public ListTripwire(String name) {
            LIST_TRIPWIRE.incrementAndGet();
        }
    }

    /**
     * The codebase writes its PERMISSIONS.LIST, and the type of a line is any
     * class name.  The loader that resolve() builds on a COMPLIANT jar read the
     * list and ran the constructor of the named class of the client's own
     * class path, with the line's argument, inside the loader's doPrivileged.
     * The bytecode analysis reads the type as a name only, so such a list is
     * COMPLIANT to it (both measured, Fable review round 5, 2026-12-23).
     * Runtime tier: fast.
     */
    @Test
    public void aListLineNamingAClassThatIsNotAPermissionRunsNoneOfItsCode() throws Exception {
        byte[] list = new StringBuilder("(").append(ListTripwire.class.getName())
                .append(" \"argument\")\n").toString().getBytes(StandardCharsets.UTF_8);
        byte[] app = jarWithEntry("e", "META-INF/PERMISSIONS.LIST", list);
        server.serve("/app.jar", app);
        verdicts.put(sha256(app), VerdictType.COMPLIANT);
        String url = server.url("/app.jar");

        assertEquals("service", resolve(url));
        assertNotNull("control: resolve() built a loader", loaderFor(url));
        assertEquals("code of a class named in PERMISSIONS.LIST ran", 0, LIST_TRIPWIRE.get());
    }

    // ------------------------------------------------------------------
    // Opus F6 / Fable 7: the verified copy is private, held and removed
    // ------------------------------------------------------------------

    /** The entries of java.io.tmpdir that a verified copy creates (file or directory). */
    private static List<File> verifiedCopyEntries() {
        File[] all = new File(System.getProperty("java.io.tmpdir")).listFiles();
        List<File> found = new ArrayList<File>();
        if (all != null) {
            for (File f : all) {
                if (f.getName().startsWith("jgdms-verified-")) {
                    found.add(f);
                }
            }
        }
        return found;
    }

    /** The jar files at or under {@code entry}. */
    private static void collectJars(File entry, List<File> into) {
        if (entry.isDirectory()) {
            File[] children = entry.listFiles();
            if (children != null) {
                for (File c : children) collectJars(c, into);
            }
        } else if (entry.getName().endsWith(".jar")) {
            into.add(entry);
        }
    }

    /**
     * Closing the loader removes the verified copies it was built on.  Before
     * the fix the copies stayed in the shared temporary directory until JVM
     * exit, where {@code deleteOnExit} cannot remove a file that is still open
     * on Windows: the copies accumulated across JVM runs (Opus F6, measured).
     */
    @Test
    public void closingTheLoaderRemovesTheVerifiedCopies() throws Exception {
        byte[] jarA = jar("a", null, null);
        server.serve("/app.jar", jarA);
        verdicts.put(sha256(jarA), VerdictType.COMPLIANT);
        String url = server.url("/app.jar");
        List<File> before = verifiedCopyEntries();

        assertEquals("service", resolve(url));
        List<File> created = verifiedCopyEntries();
        created.removeAll(before);
        List<File> jars = new ArrayList<File>();
        for (File entry : created) collectJars(entry, jars);
        assertEquals("resolve() wrote one verified copy", 1, jars.size());

        PreferredClassLoader loader = (PreferredClassLoader) loaderFor(url);
        assertNotNull(loader);
        assertEquals("the copy is readable while the loader is open", "A", origin(loader));
        loader.close();

        List<File> after = verifiedCopyEntries();
        after.removeAll(before);
        assertTrue(new StringBuilder("the loader's close removed its verified copies, left: ")
                .append(after).toString(), after.isEmpty());
    }

    /**
     * A copy replaced after verification is not used.  The loader holds the
     * jar it opened when it verified it and never reopens the path, so the
     * bytes that load are the bytes that were hashed.  Before the fix the loader
     * reopened the path when the first class was loaded, in a temporary
     * directory every local user can write.  Where the platform refuses the
     * swap (Windows will not delete a file that is open) the copy is not
     * replaced and the assertion holds all the same.
     */
    @Test
    public void aCopyReplacedAfterVerificationIsNotUsed() throws Exception {
        byte[] jarA = jar("a", null, null);
        byte[] jarB = jar("b", null, null);
        server.serve("/app.jar", jarA);
        verdicts.put(sha256(jarA), VerdictType.COMPLIANT);
        String url = server.url("/app.jar");
        List<File> before = verifiedCopyEntries();

        assertEquals("service", resolve(url));
        List<File> created = verifiedCopyEntries();
        created.removeAll(before);
        List<File> jars = new ArrayList<File>();
        for (File entry : created) collectJars(entry, jars);
        assertEquals("resolve() wrote one verified copy", 1, jars.size());

        File copy = jars.get(0);
        try {
            Files.delete(copy.toPath());
            Files.write(copy.toPath(), jarB);
        } catch (IOException refused) {
            // the platform refused to replace an open file: nothing was swapped
        }
        ClassLoader loader = loaderFor(url);
        assertNotNull(loader);
        assertEquals("the loader serves the bytes that were verified, not the replaced file",
                "A", origin(loader));
    }

    // ------------------------------------------------------------------
    // CL-ATOMICDER-0013: no jar is loaded that has no verdict
    // ------------------------------------------------------------------

    /** A verified jar's manifest Class-Path names extra.jar, which has no verdict. */
    @Test
    public void aJarNamedByTheManifestClassPathIsNotLoadedOrDownloaded() throws Exception {
        byte[] app = jar("a", manifestWithClassPath("extra.jar"), null);
        byte[] extra = jar("e", null, null);
        server.serve("/app.jar", app);
        server.serve("/extra.jar", extra);
        verdicts.put(sha256(app), VerdictType.COMPLIANT);
        String url = server.url("/app.jar");

        assertEquals("service", resolve(url));
        ClassLoader loader = loaderFor(url);
        assertNotNull(loader);
        assertEquals("A", origin(loader));
        try {
            loader.loadClass("p.Extra");
            fail("p.Extra comes from extra.jar, which has no verdict, and must not load");
        } catch (ClassNotFoundException expected) {
            // refused
        }
        assertEquals("extra.jar was never downloaded", 0, server.gets("/extra.jar"));
    }

    /** The same through META-INF/INDEX.LIST. */
    @Test
    public void aJarNamedByIndexListIsNotLoadedOrDownloaded() throws Exception {
        String index = "JarIndex-Version: 1.0\n\napp.jar\np\n\nextra.jar\np2\n";
        byte[] app = jar("a", null, index);
        byte[] extra = jar("e", null, null);
        server.serve("/lib/app.jar", app);
        server.serve("/lib/extra.jar", extra);
        verdicts.put(sha256(app), VerdictType.COMPLIANT);
        String url = server.url("/lib/app.jar");

        assertEquals("service", resolve(url));
        ClassLoader loader = loaderFor(url);
        assertNotNull(loader);
        try {
            loader.loadClass("p2.Extra2");
            fail("p2.Extra2 comes from extra.jar, which has no verdict, and must not load");
        } catch (ClassNotFoundException expected) {
            // refused
        }
        assertEquals("extra.jar was never downloaded", 0, server.gets("/lib/extra.jar"));
    }

    // ------------------------------------------------------------------
    // CL-ATOMICDER-0012: a directory codebase is refused
    // ------------------------------------------------------------------

    @Test
    public void aDirectoryCodebaseAlongsideAVerifiedJarIsRefused() throws Exception {
        byte[] app = jar("a", null, null);
        server.serve("/app.jar", app);
        verdicts.put(sha256(app), VerdictType.COMPLIANT);
        for (String directory : new String[]{ "/classes/", "/app.jar?x=/" }) {
            String path = new StringBuilder(server.url("/app.jar")).append(' ')
                    .append(server.url(directory)).toString();
            try {
                resolve(path);
                fail(new StringBuilder("a codebase with a directory URL was admitted: ")
                        .append(directory).toString());
            } catch (IOException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("directory"));
            }
        }
    }

    /**
     * The same URL twice in one annotation ("http://h/a.jar http://h/a.jar") is
     * refused before anything is downloaded.  The verified copies are keyed by
     * the URL, so the second copy replaced the first in the map and the first
     * stayed open and undeleted, held by nothing that would ever close it (Opus
     * review 2026-12-14, round 2, T3).  Runtime tier: fast.
     */
    @Test
    public void aCodebaseNamingOneJarTwiceIsRefusedBeforeAnythingIsWritten() throws Exception {
        byte[] app = jar("a", null, null);
        server.serve("/app.jar", app);
        verdicts.put(sha256(app), VerdictType.COMPLIANT);
        String twice = new StringBuilder(server.url("/app.jar")).append(' ')
                .append(server.url("/app.jar")).toString();
        List<File> before = verifiedCopyEntries();
        try {
            resolve(twice);
            fail("a codebase naming one jar twice was admitted");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("more than once"));
        }
        assertEquals("refused before the jar was downloaded", 0, server.gets("/app.jar"));
        List<File> after = verifiedCopyEntries();
        after.removeAll(before);
        assertTrue(new StringBuilder("no verified copy was left behind: ").append(after).toString(),
                after.isEmpty());
    }

    /** The control: one jar named once is admitted, so the refusal above is the duplicate's. */
    @Test
    public void aCodebaseNamingOneJarOnceIsAdmitted() throws Exception {
        byte[] app = jar("a", null, null);
        server.serve("/app.jar", app);
        verdicts.put(sha256(app), VerdictType.COMPLIANT);
        assertEquals("service", resolve(server.url("/app.jar")));
    }

    // ------------------------------------------------------------------
    // Fable F9: no registry is an explicit, logged opt-out
    // ------------------------------------------------------------------

    /**
     * With no VerdictRegistry the gate is off, as built (nothing calls
     * setVerdictRegistry).  That must be stated: one WARNING per JVM, on the
     * first codebase loaded that way.  The default is NOT changed to refuse-all
     * (operator decision pending), so the codebases still load.
     */
    @Test
    public void noRegistry_isLoggedAtWarningOnce_andStillLoads() throws Exception {
        VerdictRegistryHolder.set(null);
        PreferredProxyCodebaseProvider.resetNoVerdictRegistryWarning();
        byte[] app1 = jar("a", null, null);
        byte[] app2 = jar("b", null, null);
        server.serve("/one.jar", app1);
        server.serve("/two.jar", app2);

        final List<String> warnings = new ArrayList<String>();
        java.util.logging.Handler handler = new java.util.logging.Handler() {
            public void publish(java.util.logging.LogRecord r) {
                if (r.getLevel().intValue() >= java.util.logging.Level.WARNING.intValue()
                        && r.getMessage().contains("No VerdictRegistry is configured")) {
                    warnings.add(r.getMessage());
                }
            }
            public void flush() { }
            public void close() { }
        };
        java.util.logging.Logger log = java.util.logging.Logger.getLogger(
                PreferredProxyCodebaseProvider.class.getName());
        log.addHandler(handler);
        try {
            assertEquals("service", resolve(server.url("/one.jar")));
            assertEquals("service", resolve(server.url("/two.jar")));
        } finally {
            log.removeHandler(handler);
        }
        assertEquals("one WARNING, not none and not one per codebase", 1, warnings.size());
        assertNotNull("the codebase still loaded: the opt-out is not a refusal",
                loaderFor(server.url("/two.jar")));
    }

    // ------------------------------------------------------------------
    // Fable F7: only a loader the provider verified is "verified code"
    // ------------------------------------------------------------------

    /** What Security.grant(Class, CodeSource[], ...) says about {@code clazz}'s loader. */
    private static String verifiedCheck(Class<?> clazz, String jarUrl) throws Exception {
        Policy original = Policy.getPolicy();
        try {
            Policy.setPolicy(new net.jini.security.policy.DynamicPolicyProvider(new Policy() { }));
            net.jini.security.Security.grant(clazz,
                    new java.security.CodeSource[]{
                        new java.security.CodeSource(new URL(jarUrl),
                                (java.security.cert.Certificate[]) null) },
                    null, new Permission[]{ new RuntimePermission("codebase-test") });
            return "granted";
        } catch (IllegalStateException refused) {
            return "not verified";
        } catch (IllegalArgumentException noDigestOnThisJvm) {
            return "past the verified check";
        } finally {
            Policy.setPolicy(original);
        }
    }

    @Test
    public void aLoaderWhoseJarsAllHaveCompliantVerdictsIsMarkedVerified() throws Exception {
        byte[] app = jar("a", null, null);
        server.serve("/app.jar", app);
        verdicts.put(sha256(app), VerdictType.COMPLIANT);
        String url = server.url("/app.jar");
        assertEquals("service", resolve(url));
        Class<?> marker = loaderFor(url).loadClass("p.Marker");
        assertTrue(verifiedCheck(marker, url), !"not verified".equals(verifiedCheck(marker, url)));
    }

    /**
     * One INCONCLUSIVE jar makes the whole codebase not verified, wherever it
     * stands in the path.  With the jar that drew INCONCLUSIVE first and a
     * COMPLIANT one after it, a mutant that let the last jar's verdict decide
     * left every test green and marked this loader verified (Fable review
     * 2026-12-23).  Strict mode is off, so the INCONCLUSIVE jar is admitted.
     */
    @Test
    public void aCodebaseWithOneInconclusiveJarIsNotVerified_whicheverJarItIs() throws Exception {
        byte[] app = jar("a", null, null);
        byte[] extra = jar("e", null, null);
        PreferredProxyCodebaseProvider.setInconclusiveStrictMode(false);
        try {
            for (int inconclusiveIndex = 0; inconclusiveIndex < 2; inconclusiveIndex++) {
                String appPath = new StringBuilder("/app").append(inconclusiveIndex).append(".jar").toString();
                String extraPath = new StringBuilder("/extra").append(inconclusiveIndex).append(".jar").toString();
                server.serve(appPath, app);
                server.serve(extraPath, extra);
                verdicts.put(sha256(app), inconclusiveIndex == 0 ? VerdictType.INCONCLUSIVE : VerdictType.COMPLIANT);
                verdicts.put(sha256(extra), inconclusiveIndex == 1 ? VerdictType.INCONCLUSIVE : VerdictType.COMPLIANT);
                String url = server.url(appPath);
                assertEquals("service", resolve(new StringBuilder(url).append(' ')
                        .append(server.url(extraPath)).toString()));
                Class<?> marker = loaderFor(url).loadClass("p.Marker");
                assertEquals(new StringBuilder("the INCONCLUSIVE jar is number ").append(inconclusiveIndex).toString(),
                        "not verified", verifiedCheck(marker, url));
            }
        } finally {
            PreferredProxyCodebaseProvider.resetInconclusiveStrictMode();
        }
    }

    @Test
    public void aLoaderBuiltWithNoVerdictCheckIsNotVerified() throws Exception {
        VerdictRegistryHolder.set(null);
        byte[] app = jar("a", null, null);
        server.serve("/app.jar", app);
        String url = server.url("/app.jar");
        assertEquals("service", resolve(url));
        Class<?> marker = loaderFor(url).loadClass("p.Marker");
        assertEquals("not verified", verifiedCheck(marker, url));
    }

    /**
     * Two resolve() calls build a loader for one codebase at once.  The first
     * saw no registry (the boot window) and wins the loader cache with a loader
     * that downloads its own jar; the second verified the codebase COMPLIANT
     * and finds the first one's loader already cached.  Its COMPLIANT result is
     * about bytes that loader does not serve, so the cached loader must stay
     * unmarked.  The race is made deterministic: the registry stub runs the
     * no-registry resolve() while the verifying one waits for its verdict.
     * Before the fix (Fable review 2026-12-14) the verifying call marked the
     * other builder's loader verified.
     */
    @Test
    public void aCompliantResultDoesNotMarkALoaderAnotherCallBuiltUnverified() throws Exception {
        byte[] app = jar("a", null, null);
        server.serve("/app.jar", app);
        final String url = server.url("/app.jar");
        verdicts.put(sha256(app), VerdictType.COMPLIANT);
        final VerdictRegistry answering = registry();
        final AtomicBoolean raced = new AtomicBoolean();
        // ONE bootstrap proxy for both calls: the loader cache key includes the
        // proxy's invocation handler, so two proxies would get two cache
        // entries and the second call would never meet the first one's loader.
        final CodebaseAccessor bootstrap = accessor(url);
        VerdictRegistry racing = (VerdictRegistry) Proxy.newProxyInstance(
                VerdictRegistry.class.getClassLoader(),
                new Class<?>[]{ VerdictRegistry.class },
                new InvocationHandler() {
                    public Object invoke(Object proxy, Method method, Object[] args)
                            throws Throwable {
                        if (!"getVerdictByHash".equals(method.getName())) {
                            throw new UnsupportedOperationException(method.getName());
                        }
                        if (raced.compareAndSet(false, true)) {
                            VerdictRegistryHolder.set(null);
                            try {
                                assertEquals("service", resolveWith(bootstrap));
                            } finally {
                                VerdictRegistryHolder.set((VerdictRegistry) proxy);
                            }
                        }
                        return answering.getVerdictByHash((String) args[0]);
                    }
                });
        VerdictRegistryHolder.set(racing);

        assertEquals("service", resolveWith(bootstrap));

        assertTrue("control: the no-registry resolve() ran inside the verifying one", raced.get());
        int cached = 0;
        for (ClassLoader l : PreferredProxyCodebaseProvider.CACHE.values()) {
            if (l instanceof PreferredClassLoader) {
                URL[] urls = ((PreferredClassLoader) l).getURLs();
                if (urls.length > 0 && urls[0].toString().equals(url)) {
                    cached++;
                }
            }
        }
        assertEquals("control: both calls met in ONE cache entry", 1, cached);
        Class<?> marker = loaderFor(url).loadClass("p.Marker");
        assertEquals("the cached loader was built with no verdict check",
                "not verified", verifiedCheck(marker, url));
    }

    /**
     * Two verifying resolve() calls build a loader for one codebase at once; the
     * one that finds the other's loader already cached never uses its own, and
     * removes its verified copy there and then.  Without that the copy stays
     * until the unused loader happens to be collected (the mutant survived the
     * round-3 tests, Opus review 2026-12-14).  The race is made deterministic as
     * above, and the copies are counted as soon as the loser returns: a
     * collection landing in between could hide a missing discard, never fail a
     * correct one.
     */
    @Test
    public void theLoserOfTheLoaderRaceRemovesItsVerifiedCopyAtOnce() throws Exception {
        String savedTmp = System.getProperty("java.io.tmpdir");
        File ownTmp = Files.createTempDirectory("jgdms-race-test-").toFile();
        final LoaderCapture winner = new LoaderCapture();
        final LoaderCapture loser = new LoaderCapture();
        System.setProperty("java.io.tmpdir", ownTmp.getPath());
        try {
            byte[] app = jar("a", null, null);
            server.serve("/app.jar", app);
            String url = server.url("/app.jar");
            verdicts.put(sha256(app), VerdictType.COMPLIANT);
            final VerdictRegistry answering = registry();
            final AtomicBoolean raced = new AtomicBoolean();
            final CodebaseAccessor bootstrap = accessor(url);
            VerdictRegistry racing = (VerdictRegistry) Proxy.newProxyInstance(
                    VerdictRegistry.class.getClassLoader(),
                    new Class<?>[]{ VerdictRegistry.class },
                    new InvocationHandler() {
                        public Object invoke(Object proxy, Method method, Object[] args)
                                throws Throwable {
                            if (!"getVerdictByHash".equals(method.getName())) {
                                throw new UnsupportedOperationException(method.getName());
                            }
                            if (raced.compareAndSet(false, true)) {
                                assertEquals("service", resolveWith(bootstrap, winner));
                            }
                            return answering.getVerdictByHash((String) args[0]);
                        }
                    });
            VerdictRegistryHolder.set(racing);

            assertEquals("service", resolveWith(bootstrap, loser));
            List<File> copies = verifiedCopyEntries();

            assertTrue("control: the second resolve() ran inside the first", raced.get());
            assertEquals("control: both calls downloaded, so both made a verified copy",
                    2, server.gets("/app.jar"));
            assertTrue("control: the outer call was handed the loader the inner one built",
                    winner.loader != null && winner.loader == loser.loader);
            assertEquals(new StringBuilder("only the cached loader's copy is left: ").append(copies).toString(),
                    1, copies.size());
            assertEquals("the copy that is left is the cached loader's", "A", origin(winner.loader));
        } finally {
            if (winner.loader instanceof PreferredClassLoader) {
                ((PreferredClassLoader) winner.loader).close();
            }
            System.setProperty("java.io.tmpdir", savedTmp);
            ownTmp.delete();
        }
    }

    /**
     * An {@code Error} while a later jar of the codebase is verified removes
     * the copies already made for the earlier jars.  They were discarded after
     * an {@code IOException} or a {@code RuntimeException} only, so after an
     * {@code Error} the first jar's copy stayed open and on disk until the JVM
     * exited: no loader owned it, so no close and no cleaner would reach it
     * (Fable review 2026-12-23; measured).
     */
    @Test
    public void anErrorWhileALaterJarIsVerifiedRemovesTheEarlierCopies() throws Exception {
        String savedTmp = System.getProperty("java.io.tmpdir");
        File ownTmp = Files.createTempDirectory("jgdms-error-test-").toFile();
        System.setProperty("java.io.tmpdir", ownTmp.getPath());
        try {
            byte[] first = jar("a", null, null);
            byte[] second = jar("e", null, null);
            server.serve("/first.jar", first);
            server.serve("/second.jar", second);
            verdicts.put(sha256(first), VerdictType.COMPLIANT);
            final String secondHash = sha256(second);
            final VerdictRegistry answering = registry();
            VerdictRegistryHolder.set((VerdictRegistry) Proxy.newProxyInstance(
                    VerdictRegistry.class.getClassLoader(),
                    new Class<?>[]{ VerdictRegistry.class },
                    new InvocationHandler() {
                        public Object invoke(Object proxy, Method method, Object[] args)
                                throws Throwable {
                            if (!"getVerdictByHash".equals(method.getName())) {
                                throw new UnsupportedOperationException(method.getName());
                            }
                            if (secondHash.equals(args[0])) {
                                throw new InternalError("thrown by the test");
                            }
                            return answering.getVerdictByHash((String) args[0]);
                        }
                    }));
            try {
                resolve(new StringBuilder(server.url("/first.jar")).append(' ')
                        .append(server.url("/second.jar")).toString());
                fail("the error did not reach the caller");
            } catch (InternalError expected) {
                assertEquals("thrown by the test", expected.getMessage());
            }
            assertEquals("control: the first jar was downloaded, so its copy was made",
                    1, server.gets("/first.jar"));
            List<File> left = verifiedCopyEntries();
            assertEquals(new StringBuilder("the first jar's verified copy was removed, left: ")
                    .append(left).toString(), 0, left.size());
        } finally {
            System.setProperty("java.io.tmpdir", savedTmp);
            ownTmp.delete();
        }
    }

    /**
     * A verified jar's manifest Class-Path names a DIRECTORY.  A directory is
     * searched class by class over the network and has no jar to open, so the
     * "no verified copy" refusal in openJarFile never sees it: only not
     * following the Class-Path keeps it out.  The jar-valued Class-Path test
     * above passes whether or not the Class-Path is followed (mutant M16 of the
     * Fable review 2026-12-14 survived it); this one does not.
     */
    @Test
    public void aDirectoryNamedByTheManifestClassPathIsNotSearched() throws Exception {
        byte[] app = jar("a", manifestWithClassPath("extra/"), null);
        byte[] extraClass = Files.readAllBytes(
                new File(classesDir, "e/p2/Extra2.class").toPath());
        server.serve("/app.jar", app);
        server.serve("/extra/p2/Extra2.class", extraClass);
        verdicts.put(sha256(app), VerdictType.COMPLIANT);
        String url = server.url("/app.jar");

        assertEquals("service", resolve(url));
        ClassLoader loader = loaderFor(url);
        assertNotNull(loader);
        assertEquals("A", origin(loader));
        try {
            loader.loadClass("p2.Extra2");
            fail("p2.Extra2 comes from a directory no verdict covers, and must not load");
        } catch (ClassNotFoundException expected) {
            // refused
        }
        assertEquals("the directory was never searched",
                0, server.gets("/extra/p2/Extra2.class"));
    }

    // ------------------------------------------------------------------
    // CL-ATOMICDER-0022: nothing is granted before the verdict, or after a refusal
    // ------------------------------------------------------------------

    /** Records every PermissionGrant handed to it. */
    private static final class RecordingPolicy extends Policy implements RevocablePolicy {
        final List<PermissionGrant> grants = new ArrayList<PermissionGrant>();
        /** When set, grant(PermissionGrant) throws it: a failure after the codebase was verified. */
        volatile RuntimeException failure;
        public boolean grant(PermissionGrant p) {
            if (failure != null) throw failure;
            grants.add(p);
            return true;
        }
        public boolean revokeSupported() { return true; }
        public boolean grantSupported() { return true; }
        public void grant(Class cl, Principal[] principals, Permission[] permissions) { }
        public Permission[] getGrants(Class cl, Principal[] principals) { return new Permission[0]; }
    }

    private RecordingPolicy installRecordingPolicy() {
        RecordingPolicy policy = new RecordingPolicy();
        try {
            savedPolicy = Policy.getPolicy();
            Policy.setPolicy(policy);
        } catch (RuntimeException unsupported) {
            Assume.assumeNoException("cannot install a Policy here", unsupported);
        }
        return policy;
    }

    @Test
    public void aRefusedCodebaseIsGrantedNothing() throws Exception {
        RecordingPolicy policy = installRecordingPolicy();
        byte[] app = jar("a", null, null);
        server.serve("/app.jar", app);
        verdicts.put(sha256(app), VerdictType.NON_COMPLIANT);
        try {
            resolve(server.url("/app.jar"));
            fail("a NON_COMPLIANT jar must be refused");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("NON_COMPLIANT"));
        }
        assertEquals("no DownloadPermission or URLPermission was granted for a refused codebase",
                0, policy.grants.size());
    }

    /** Control: the harness does see grants, so the zero above is not an artefact. */
    @Test
    public void anAdmittedCodebaseIsGrantedDownloadAndUrlPermission() throws Exception {
        RecordingPolicy policy = installRecordingPolicy();
        byte[] app = jar("a", null, null);
        server.serve("/app.jar", app);
        verdicts.put(sha256(app), VerdictType.COMPLIANT);
        assertEquals("service", resolve(server.url("/app.jar")));
        assertEquals(2, policy.grants.size());
    }

    // ------------------------------------------------------------------
    // T6 (round 3): the verified copies are removed on every path that does not use them
    // ------------------------------------------------------------------

    private static boolean anyExists(List<File> files) {
        for (File f : files) {
            if (f.exists()) return true;
        }
        return false;
    }

    /**
     * A loader that is no longer reachable has its verified copies removed by
     * the cleaner ({@code copy.closeWhenUnreachable(this)} in the
     * {@code PreferredClassLoader} constructor).  With that call removed the
     * copies stayed until JVM exit and no test failed (mutant, Opus review
     * 2026-12-14, round 2).  Runtime tier: moderate (waits for collections,
     * normally well under a second).
     */
    @Test
    public void aLoaderThatBecomesUnreachableHasItsVerifiedCopiesRemoved() throws Exception {
        byte[] app = jar("a", null, null);
        server.serve("/app.jar", app);
        verdicts.put(sha256(app), VerdictType.COMPLIANT);
        List<File> before = verifiedCopyEntries();

        LoaderCapture capture = new LoaderCapture();
        assertEquals("service", resolveInto(server.url("/app.jar"), capture));
        List<File> created = verifiedCopyEntries();
        created.removeAll(before);
        assertFalse("while the loader is held its copy exists", created.isEmpty());

        capture.loader = null;
        for (int i = 0; i < 200 && anyExists(created); i++) {
            System.gc();
            Thread.sleep(50);
        }
        assertFalse(new StringBuilder("the copy of an unreachable loader was removed by the cleaner, left: ")
                .append(created).toString(), anyExists(created));
    }

    /**
     * The first jar is verified and copied, the second is refused by its verdict:
     * the copy of the first is removed (the {@code IOException} path of
     * {@code verifyCodebase}).
     */
    @Test
    public void aRefusedSecondJarRemovesTheCopyOfTheFirst() throws Exception {
        byte[] good = jar("a", null, null);
        byte[] bad = jar("b", null, null);
        server.serve("/good.jar", good);
        server.serve("/bad.jar", bad);
        verdicts.put(sha256(good), VerdictType.COMPLIANT);
        verdicts.put(sha256(bad), VerdictType.NON_COMPLIANT);
        List<File> before = verifiedCopyEntries();
        URL[] codebase = { new URL(server.url("/good.jar")), new URL(server.url("/bad.jar")) };
        try {
            PreferredProxyCodebaseProvider.verifyCodebase(registry(), codebase, "test codebase");
            fail("a NON_COMPLIANT second jar must be refused");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("NON_COMPLIANT"));
        }
        List<File> after = verifiedCopyEntries();
        after.removeAll(before);
        assertTrue(new StringBuilder("the copy of the first jar was removed, left: ").append(after).toString(),
                after.isEmpty());
    }

    /** As above, for a {@code RuntimeException} from the second jar's URL (the other catch of {@code verifyCodebase}). */
    @Test
    public void aFailingSecondUrlRemovesTheCopyOfTheFirst() throws Exception {
        byte[] good = jar("a", null, null);
        server.serve("/good.jar", good);
        verdicts.put(sha256(good), VerdictType.COMPLIANT);
        List<File> before = verifiedCopyEntries();
        java.net.URLStreamHandler failing = new java.net.URLStreamHandler() {
            @Override
            protected java.net.URLConnection openConnection(URL u) {
                throw new IllegalStateException("the second URL fails");
            }
        };
        URL[] codebase = { new URL(server.url("/good.jar")), new URL(null, "boom://host/second.jar", failing) };
        try {
            PreferredProxyCodebaseProvider.verifyCodebase(registry(), codebase, "test codebase");
            fail("the second URL must fail");
        } catch (IllegalStateException expected) {
            // the failure propagates
        }
        List<File> after = verifiedCopyEntries();
        after.removeAll(before);
        assertTrue(new StringBuilder("the copy of the first jar was removed, left: ").append(after).toString(),
                after.isEmpty());
    }

    /**
     * A failure after the codebase was verified and copied, before a loader
     * owns the copies (here the policy fails the download grant), removes them:
     * the {@code finally} block of {@code resolve}.
     */
    @Test
    public void aFailureAfterVerificationRemovesTheCopies() throws Exception {
        RecordingPolicy policy = installRecordingPolicy();
        policy.failure = new IllegalStateException("the policy failed the grant");
        byte[] app = jar("a", null, null);
        server.serve("/app.jar", app);
        verdicts.put(sha256(app), VerdictType.COMPLIANT);
        List<File> before = verifiedCopyEntries();
        try {
            resolve(server.url("/app.jar"));
            fail("the failing grant must fail resolve()");
        } catch (IllegalStateException expected) {
            assertEquals("the policy failed the grant", expected.getMessage());
        }
        List<File> after = verifiedCopyEntries();
        after.removeAll(before);
        assertTrue(new StringBuilder("the verified copies were removed, left: ").append(after).toString(),
                after.isEmpty());
    }

    // ------------------------------------------------------------------
    // a minimal loopback HTTP server
    // ------------------------------------------------------------------

    /**
     * Serves, per path, a list of bodies: the n-th GET gets the n-th body, the
     * last repeating.  Counts GETs per path.
     */
    static final class JarServer implements Closeable {
        private final ServerSocket socket;
        private final Map<String, List<byte[]>> bodies = new ConcurrentHashMap<String, List<byte[]>>();
        private final Map<String, AtomicInteger> gets = new ConcurrentHashMap<String, AtomicInteger>();
        /** The status line of every answer that has a body. */
        volatile String status = "200 OK";
        /** The Last-Modified of every answer that has a body, or null for none. */
        volatile String lastModified;

        JarServer() throws IOException {
            socket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            Thread t = new Thread(new Runnable() {
                public void run() {
                    while (!socket.isClosed()) {
                        try {
                            handle(socket.accept());
                        } catch (IOException e) {
                            return;
                        }
                    }
                }
            }, "codebase-test-http");
            t.setDaemon(true);
            t.start();
        }

        void serve(String path, byte[]... responses) {
            bodies.put(path, Arrays.asList(responses));
            gets.put(path, new AtomicInteger());
        }

        int gets(String path) {
            AtomicInteger n = gets.get(path);
            return n == null ? 0 : n.get();
        }

        String url(String path) {
            return new StringBuilder("http://127.0.0.1:").append(socket.getLocalPort())
                    .append(path).toString();
        }

        private void handle(Socket s) throws IOException {
            try {
                InputStream in = s.getInputStream();
                StringBuilder head = new StringBuilder();
                int c;
                while ((c = in.read()) >= 0) {
                    head.append((char) c);
                    int n = head.length();
                    if (n >= 4 && head.charAt(n - 1) == '\n' && head.charAt(n - 2) == '\r'
                            && head.charAt(n - 3) == '\n' && head.charAt(n - 4) == '\r') {
                        break;
                    }
                }
                String[] request = head.toString().split("\r\n")[0].split(" ");
                String method = request[0];
                String path = request[1];
                int q = path.indexOf('?');
                String key = q < 0 ? path : path.substring(0, q);
                List<byte[]> list = bodies.get(key);
                OutputStream out = s.getOutputStream();
                if (list == null) {
                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                            .getBytes(StandardCharsets.US_ASCII));
                } else {
                    int n = "GET".equals(method) ? gets.get(key).getAndIncrement() : 0;
                    byte[] body = list.get(Math.min(n, list.size() - 1));
                    out.write(new StringBuilder("HTTP/1.1 ").append(status)
                            .append("\r\nContent-Type: application/java-archive\r\n")
                            .append(lastModified == null ? ""
                                    : new StringBuilder("Last-Modified: ").append(lastModified).append("\r\n").toString())
                            .append("Content-Length: ").append(body.length)
                            .append("\r\nConnection: close\r\n\r\n").toString()
                            .getBytes(StandardCharsets.US_ASCII));
                    if ("GET".equals(method)) out.write(body);
                }
                out.flush();
            } finally {
                s.close();
            }
        }

        public void close() throws IOException {
            socket.close();
        }
    }
}
