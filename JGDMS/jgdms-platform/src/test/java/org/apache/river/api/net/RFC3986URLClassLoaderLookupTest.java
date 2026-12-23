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
package org.apache.river.api.net;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FilePermission;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.OpenOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.security.Permission;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.river.api.security.ForkedJvm;
import org.junit.Assume;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * A class lookup that failed against one that found nothing.  An element of the
 * search path that could not be opened was dropped for the life of the loader,
 * so what it holds read as absent, and the bytecode analysis takes an absent
 * super type for one that is not Serializable (review rounds 4 and 5).  Runtime
 * tier: fast.
 */
public class RFC3986URLClassLoaderLookupTest {

    /** The class put into the fixtures; defining it needs only {@code java.lang.Object}. */
    public static final class Present {
    }

    private static final String PRESENT = Present.class.getName();
    private static final String ENTRY = new StringBuilder(PRESENT.replace('.', '/')).append(".class").toString();

    private static byte[] presentBytes() throws IOException {
        try (InputStream in = RFC3986URLClassLoaderLookupTest.class.getClassLoader().getResourceAsStream(ENTRY)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            for (int n = in.read(buf); n > 0; n = in.read(buf)) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static File directory() throws IOException {
        File dir = Files.createTempDirectory("jgdms-lookup-test-").toFile();
        dir.deleteOnExit();
        return dir;
    }

    private static File jar(File dir, String name, String classPath) throws IOException {
        File file = new File(dir, name);
        file.deleteOnExit();
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        if (classPath != null) {
            manifest.getMainAttributes().put(Attributes.Name.CLASS_PATH, classPath);
        }
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(file.toPath()), manifest)) {
            out.putNextEntry(new JarEntry(ENTRY));
            out.write(presentBytes());
            out.closeEntry();
        }
        return file;
    }

    /** The exception of a lookup of a class that is in none of {@code urls}; its cause is what is asserted. */
    private static Throwable causeOfNotFound(RFC3986URLClassLoader loader, String name) {
        try {
            Class<?> found = loader.loadClass(name);
            fail(new StringBuilder("found ").append(found).toString());
        } catch (ClassNotFoundException expected) {
            return expected.getCause();
        }
        return null;
    }

    @Test
    public void aJarThatCannotBeOpenedIsReportedAsTheCause() throws Exception {
        File dir = directory();
        File broken = new File(dir, "broken.jar");
        broken.deleteOnExit();
        Files.write(broken.toPath(), "not a zip file".getBytes(StandardCharsets.US_ASCII));
        File good = jar(dir, "good.jar", null);
        try (RFC3986URLClassLoader loader = new RFC3986URLClassLoader(
                new URL[]{ broken.toURI().toURL(), good.toURI().toURL() }, null)) {
            assertNotNull("the rest of the path is still searched", loader.loadClass(PRESENT));
            Throwable cause = causeOfNotFound(loader, "p.NoSuchClass");
            assertTrue(String.valueOf(cause), cause instanceof IOException);
            assertTrue("and every time after", causeOfNotFound(loader, "p.NoSuchClass2") instanceof IOException);
        }
    }

    /** Ordinary class paths name jars that do not exist: those are absent, with no cause. */
    @Test
    public void jarsThatDoNotExistAreNotACause() throws Exception {
        File dir = directory();
        File good = jar(dir, "good.jar", "no-such.jar no-such-directory/other.jar");
        try (RFC3986URLClassLoader loader = new RFC3986URLClassLoader(new URL[]{
                new File(dir, "missing.jar").toURI().toURL(),
                new File(new File(dir, "missing-directory"), "x.jar").toURI().toURL(),
                new File(dir, "missing-classes/").toURI().toURL(),
                good.toURI().toURL() }, null)) {
            assertNotNull(loader.loadClass(PRESENT));
            assertNull(causeOfNotFound(loader, "p.NoSuchClass"));
        }
    }

    /** A class file that is there and cannot be read is not an absent class. */
    @Test
    public void aClassFileThatCannotBeReadIsReportedAsTheCause() throws Exception {
        File dir = directory();
        File file = new File(dir, "Locked.class");
        file.deleteOnExit();
        Files.write(file.toPath(), presentBytes());
        try (RandomAccessFile writer = new RandomAccessFile(file, "rw");
                FileLock lock = writer.getChannel().lock();
                RFC3986URLClassLoader loader = new RFC3986URLClassLoader(
                        new URL[]{ dir.toURI().toURL() }, null)) {
            boolean readable;
            try (InputStream in = new FileInputStream(file)) {
                readable = in.read() >= 0;
            } catch (IOException locked) {
                readable = false;
            }
            Assume.assumeFalse("a locked file is readable here (locks are advisory)", readable);
            Throwable cause = causeOfNotFound(loader, "Locked");
            assertTrue(String.valueOf(cause), cause instanceof IOException);
            assertNull("an absent class next to it", causeOfNotFound(loader, "NoSuchClass"));
        }
    }

    /** For a remote directory of classes: 404 is absence, any other failure is a cause. */
    @Test
    public void aRemoteDirectoryThatFailsIsACauseAndA404IsNot() throws Exception {
        try (final ServerSocket server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            Thread thread = new Thread(new Runnable() {
                @Override
                public void run() {
                    while (!server.isClosed()) {
                        try (Socket socket = server.accept()) {
                            InputStream in = socket.getInputStream();
                            byte[] request = new byte[4096];
                            int n = in.read(request);
                            String head = new String(request, 0, Math.max(n, 0), StandardCharsets.US_ASCII);
                            String status = head.contains("Broken") ? "500 Server Error" : "404 Not Found";
                            OutputStream out = socket.getOutputStream();
                            out.write(new StringBuilder("HTTP/1.1 ").append(status)
                                    .append("\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                                    .toString().getBytes(StandardCharsets.US_ASCII));
                            out.flush();
                        } catch (IOException closed) {
                            return;
                        }
                    }
                }
            });
            thread.setDaemon(true);
            thread.start();
            URL url = new URL(new StringBuilder("http://127.0.0.1:").append(server.getLocalPort())
                    .append("/classes/").toString());
            try (RFC3986URLClassLoader loader = new RFC3986URLClassLoader(new URL[]{ url }, null)) {
                assertNull(causeOfNotFound(loader, "p.Absent"));
                assertTrue(causeOfNotFound(loader, "p.Broken") instanceof IOException);
            }
        }
    }

    /**
     * Java reports a file it may not open as {@code FileNotFoundException}, the
     * exception of an absent jar.  The name holds characters a URL escapes.
     * Skipped where a file cannot be closed to readers (a privileged user).
     */
    @Test
    public void aJarThatIsThereAndWillNotOpenIsReportedAsTheCause() throws Exception {
        File held = jar(directory(), "held jar+1.jar", null);
        URL url = held.toURI().toURL();
        try (Closeable closed = closedToReaders(held);
                RFC3986URLClassLoader loader = new RFC3986URLClassLoader(new URL[]{ url }, null)) {
            Assume.assumeFalse("the jar can still be opened here", opens(held));
            Throwable cause = causeOfNotFound(loader, PRESENT);
            assertTrue(String.valueOf(cause), cause instanceof IOException);
        }
    }

    /** The same for a class file of a directory of the search path. */
    @Test
    public void aClassFileThatIsThereAndWillNotOpenIsReportedAsTheCause() throws Exception {
        File dir = directory();
        File file = new File(dir, "Held.class");
        file.deleteOnExit();
        Files.write(file.toPath(), presentBytes());
        try (Closeable closed = closedToReaders(file);
                RFC3986URLClassLoader loader = new RFC3986URLClassLoader(
                        new URL[]{ dir.toURI().toURL() }, null)) {
            Assume.assumeFalse("the file can still be opened here", opens(file));
            Throwable cause = causeOfNotFound(loader, "Held");
            assertTrue(String.valueOf(cause), cause instanceof IOException);
        }
    }

    /**
     * A class directory's path is escaped as a URL is, not as form data: a
     * {@code +} in it is a {@code +}, and {@code %41} in a name is three
     * characters of the name.
     */
    @Test
    public void aClassDirectoryWhoseNameHoldsASpaceAPlusAndAPercentGivesItsContents() throws Exception {
        File dir = new File(directory(), "a b+c%41");
        File classFile = new File(dir, ENTRY);
        assertTrue(classFile.getParentFile().mkdirs());
        Files.write(classFile.toPath(), presentBytes());
        byte[] content = "a resource".getBytes(StandardCharsets.US_ASCII);
        String resource = "r +%41.txt";
        Files.write(new File(dir, resource).toPath(), content);
        try (RFC3986URLClassLoader loader = new RFC3986URLClassLoader(
                new URL[]{ dir.toURI().toURL() }, null)) {
            assertEquals(PRESENT, loader.loadClass(PRESENT).getName());
            URL found = loader.getResource(resource);
            assertNotNull(found);
            try (InputStream in = found.openStream()) {
                byte[] read = new byte[content.length + 1];
                int n = in.read(read);
                assertEquals("a resource", new String(read, 0, n, StandardCharsets.US_ASCII));
            }
        }
    }

    /** A class name is no part of the directory's URL, so it is not decoded as one. */
    @Test
    public void aClassNameIsNotDecodedWithTheDirectorysUrl() throws Exception {
        File dir = directory();
        File other = new File(dir, "QA.class");
        other.deleteOnExit();
        Files.write(other.toPath(), "not a class file".getBytes(StandardCharsets.US_ASCII));
        try (RFC3986URLClassLoader loader = new RFC3986URLClassLoader(
                new URL[]{ dir.toURI().toURL() }, null)) {
            assertNull("QA.class is not Q%41", causeOfNotFound(loader, "Q%41"));
        }
    }

    /** Which {@code file:} URLs name a file that is there: escapes, host forms and UNC names. */
    @Test
    public void aFileUrlIsReadAsTheJarHandlerReadsIt() throws Exception {
        File there = jar(directory(), "a b+c%41#.jar", null);
        URL url = there.toURI().toURL();
        assertTrue(url.toString(), RFC3986URLClassLoader.isFileThatIsThere(url));
        assertTrue(RFC3986URLClassLoader.isFileThatIsThere(new URL("file", "localhost", url.getFile())));
        assertFalse(RFC3986URLClassLoader.isFileThatIsThere(new File(there.getParentFile(), "no.jar").toURI().toURL()));
        assertFalse("a directory is no jar",
                RFC3986URLClassLoader.isFileThatIsThere(there.getParentFile().toURI().toURL()));
        assertFalse(RFC3986URLClassLoader.isFileThatIsThere(new URL("http://localhost/x.jar")));
        assertFalse(RFC3986URLClassLoader.isFileThatIsThere(null));
    }

    /** A host other than the local name is a UNC name.  Needs the Windows administrative share. */
    @Test
    public void aFileUrlWithAHostIsReadAsAUncName() throws Exception {
        File there = jar(directory(), "shared.jar", null);
        String path = there.getAbsolutePath();
        Assume.assumeTrue(path.length() > 2 && path.charAt(1) == ':');
        String share = new StringBuilder("/").append(path.charAt(0)).append('$')
                .append(path.substring(2).replace('\\', '/')).toString();
        Assume.assumeTrue(new File(new StringBuilder("//127.0.0.1").append(share).toString()).isFile());
        assertTrue(RFC3986URLClassLoader.isFileThatIsThere(new URL("file", "127.0.0.1", share)));
    }

    /**
     * A jar holding only {@code META-INF/INDEX.LIST}, which sends the package of
     * {@link Present} to each of {@code jars} in turn.
     */
    private static File indexJar(File dir, String... jars) throws IOException {
        return indexJarNamed(dir, "indexed.jar", jars);
    }

    private static File indexJarNamed(File dir, String name, String... jars) throws IOException {
        String pkg = ENTRY.substring(0, ENTRY.lastIndexOf('/'));
        StringBuilder index = new StringBuilder("JarIndex-Version: 1.0\n\n");
        for (String jar : jars) {
            index.append(jar).append('\n').append(pkg).append("\n\n");
        }
        File file = new File(dir, name);
        file.deleteOnExit();
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(file.toPath()))) {
            out.putNextEntry(new JarEntry("META-INF/INDEX.LIST"));
            out.write(index.toString().getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        return file;
    }

    /** A name in the package the index sends on, which no jar holds. */
    private static final String ABSENT = new StringBuilder(
            PRESENT.substring(0, PRESENT.lastIndexOf('.'))).append(".NoSuchClass").toString();

    /**
     * A jar that an index names and that will not open is treated as one of the
     * search path: not tried again, so the jar stays unread after it is free,
     * every later lookup is given the failure, and there is one warning however
     * many lookups and index jars name it, the search path naming it as well.
     */
    @Test
    public void aJarOfTheIndexThatWillNotOpenIsNotTriedAgain() throws Exception {
        File dir = directory();
        File held = jar(dir, "held.jar", null);
        URL[] path = {
            indexJarNamed(dir, "first.jar", "held.jar").toURI().toURL(),
            indexJarNamed(dir, "second.jar", "held.jar").toURI().toURL(),
            held.toURI().toURL() };
        final AtomicInteger warnings = new AtomicInteger();
        Handler counter = new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record.getMessage().contains("cannot be opened")) {
                    warnings.incrementAndGet();
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        Logger log = Logger.getLogger(RFC3986URLClassLoader.class.getName());
        log.addHandler(counter);
        try (final RFC3986URLClassLoader loader = new RFC3986URLClassLoader(path, null)) {
            try (Closeable closed = closedToReaders(held)) {
                Assume.assumeFalse("the jar can still be opened here", opens(held));
                final Queue<Object> outcomes = new ConcurrentLinkedQueue<Object>();
                Thread[] threads = new Thread[8];
                for (int i = 0; i < threads.length; i++) {
                    threads[i] = new Thread(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                outcomes.add(loader.loadClass(PRESENT));
                            } catch (ClassNotFoundException expected) {
                                outcomes.add(String.valueOf(expected.getCause() instanceof IOException));
                            }
                        }
                    });
                }
                for (Thread thread : threads) {
                    thread.start();
                }
                for (Thread thread : threads) {
                    thread.join();
                }
                assertEquals(Collections.nCopies(threads.length, "true"), new ArrayList<Object>(outcomes));
            }
            assertTrue("control: the jar is free again", opens(held));
            assertTrue("still not read", causeOfNotFound(loader, PRESENT) instanceof IOException);
            assertTrue("and every absence after it says why",
                    causeOfNotFound(loader, ABSENT) instanceof IOException);
            assertEquals("one warning for the jar", 1, warnings.get());
            try (RFC3986URLClassLoader another = new RFC3986URLClassLoader(path, null)) {
                assertEquals("control: a new loader reads it", PRESENT, another.loadClass(PRESENT).getName());
            }
            loader.close();
            assertTrue("after close too", causeOfNotFound(loader, ABSENT) instanceof IOException);
        } finally {
            log.removeHandler(counter);
        }
    }

    /**
     * A jar that an index names and that is not there is an ordinary absence,
     * and is not remembered: one that appears later is found.
     */
    @Test
    public void aJarOfTheIndexThatIsNotThereIsAskedForAgain() throws Exception {
        File dir = directory();
        try (RFC3986URLClassLoader loader = new RFC3986URLClassLoader(
                new URL[]{ indexJar(dir, "later.jar").toURI().toURL() }, null)) {
            assertNull(causeOfNotFound(loader, PRESENT));
            jar(dir, "later.jar", null);
            assertEquals(PRESENT, loader.loadClass(PRESENT).getName());
        }
    }

    /**
     * A jar that an index names and that is fetched over the network is asked
     * for again after a failure: a server error may pass.
     */
    @Test
    public void aJarOfTheIndexFetchedOverTheNetworkIsAskedForAgainAfterAFailure() throws Exception {
        File dir = directory();
        final byte[] index = Files.readAllBytes(indexJar(dir, "served.jar").toPath());
        final byte[] served = Files.readAllBytes(jar(dir, "served.jar", null).toPath());
        final AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/lib/", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                boolean named = exchange.getRequestURI().getPath().endsWith("/served.jar");
                if (named && requests.incrementAndGet() == 1) {
                    exchange.sendResponseHeaders(503, -1);
                } else {
                    byte[] body = named ? served : index;
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
                exchange.close();
            }
        });
        server.start();
        try {
            URL url = new URL(new StringBuilder("http://127.0.0.1:").append(server.getAddress().getPort())
                    .append("/lib/indexed.jar").toString());
            try (RFC3986URLClassLoader loader = new RFC3986URLClassLoader(new URL[]{ url }, null)) {
                Throwable cause = causeOfNotFound(loader, PRESENT);
                assertTrue(String.valueOf(cause), String.valueOf(cause).contains("503"));
                assertEquals(PRESENT, loader.loadClass(PRESENT).getName());
                assertEquals("control: the server was asked twice", 2, requests.get());
            }
        } finally {
            server.stop(0);
        }
    }

    /** The refusal of {@link #aJarTheLoaderMayNotOpenIsReportedAsTheCauseAfterwards} for a jar an index names. */
    @Test
    public void aJarOfTheIndexTheLoaderMayNotOpenIsNotTriedAgain() throws Exception {
        File dir = directory();
        jar(dir, "refused.jar", null);
        String output = ForkedJvm.run(RefusedChild.class.getName(),
                indexJar(dir, "refused.jar").getPath());
        assertTrue(output, output.contains("OK the refusal is the cause of the later lookup"));
    }

    /** A jar that opens and lists {@link Present}, whose data cannot be inflated. */
    private static File unreadableJar(File dir, String name) throws IOException {
        // the class is the last local entry
        return corruptLastEntry(jar(dir, name, null));
    }

    /** Makes the data of the last entry of {@code file} impossible to inflate; the jar still opens and lists it. */
    private static File corruptLastEntry(File file) throws IOException {
        return corruptLastEntry(file, new byte[]{ 0x07 }); // no such deflate block type
    }

    /** Writes {@code start} over the first bytes of the data of the last entry of {@code file}. */
    private static File corruptLastEntry(File file, byte[] start) throws IOException {
        byte[] bytes = Files.readAllBytes(file.toPath());
        // the data follows the 30 byte header, the name and the extra field
        int header = lastLocalHeader(bytes);
        int data = header + 30 + littleEndian(bytes, header + 26) + littleEndian(bytes, header + 28);
        System.arraycopy(start, 0, bytes, data, start.length);
        Files.write(file.toPath(), bytes);
        return file;
    }

    private static int lastLocalHeader(byte[] zip) {
        for (int i = zip.length - 30; i >= 0; i--) {
            if (zip[i] == 'P' && zip[i + 1] == 'K' && zip[i + 2] == 3 && zip[i + 3] == 4) {
                return i;
            }
        }
        throw new AssertionError("no local header");
    }

    private static int littleEndian(byte[] bytes, int at) {
        return (bytes[at] & 0xFF) | ((bytes[at + 1] & 0xFF) << 8);
    }

    @Test
    public void theIndexIsAskedPastAJarThatCannotGiveTheClass() throws Exception {
        File dir = directory();
        unreadableJar(dir, "bad.jar");
        jar(dir, "good.jar", null);
        File main = indexJar(dir, "bad.jar", "good.jar");
        try (RFC3986URLClassLoader loader = new RFC3986URLClassLoader(
                new URL[]{ main.toURI().toURL() }, null)) {
            assertEquals(PRESENT, loader.loadClass(PRESENT).getName());
        }
    }

    @Test
    public void aClassOnlyAnUnreadableJarOfTheIndexHasIsReportedWithItsCause() throws Exception {
        File dir = directory();
        unreadableJar(dir, "bad.jar");
        jar(dir, "other.jar", null).delete();
        File main = indexJar(dir, "bad.jar", "other.jar");
        try (RFC3986URLClassLoader loader = new RFC3986URLClassLoader(
                new URL[]{ main.toURI().toURL() }, null)) {
            Throwable cause = causeOfNotFound(loader, PRESENT);
            assertTrue(String.valueOf(cause), cause instanceof IOException);
        }
    }

    /** Where several jars of the index fail, the failure reported is that of the first. */
    @Test
    public void theFirstFailureOfTheIndexIsTheOneReported() throws Exception {
        File dir = directory();
        unreadableJar(dir, "first.jar");
        // a stored block whose two lengths disagree: a failure with another message
        corruptLastEntry(jar(dir, "second.jar", null), new byte[]{ 0x01, 0, 0, 0, 0 });
        try (RFC3986URLClassLoader loader = new RFC3986URLClassLoader(
                new URL[]{ indexJar(dir, "second.jar").toURI().toURL() }, null)) {
            Throwable alone = causeOfNotFound(loader, PRESENT);
            assertTrue(String.valueOf(alone), String.valueOf(alone).contains("stored block"));
        }
        try (RFC3986URLClassLoader loader = new RFC3986URLClassLoader(
                new URL[]{ indexJar(dir, "first.jar", "second.jar").toURI().toURL() }, null)) {
            Throwable cause = causeOfNotFound(loader, PRESENT);
            assertTrue(String.valueOf(cause), String.valueOf(cause).contains("invalid block type"));
        }
    }

    /**
     * A jar whose manifest cannot be read may name other jars in its
     * {@code Class-Path}; they are not searched, so a class nobody found is not
     * known to be absent.
     */
    @Test
    public void aJarWhoseManifestCannotBeReadIsReportedAsTheCause() throws Exception {
        File file = new File(directory(), "manifest-unread.jar");
        file.deleteOnExit();
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(file.toPath()))) {
            out.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            // the second header has no colon
            out.write("Manifest-Version: 1.0\r\nClass-Path other.jar\r\n\r\n".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        try (JarFile control = new JarFile(file)) {
            control.getManifest();
            fail("control: the manifest was read");
        } catch (IOException expected) {
            // the control: the jar opens and its manifest does not read
        }
        try (RFC3986URLClassLoader loader = new RFC3986URLClassLoader(
                new URL[]{ file.toURI().toURL() }, null)) {
            Throwable cause = causeOfNotFound(loader, "p.NoSuchClass");
            assertTrue(String.valueOf(cause), cause instanceof IOException);
        }
    }

    /** The same for a jar whose index cannot be read: the jar it sends the package to is not searched. */
    @Test
    public void aJarWhoseIndexCannotBeReadIsReportedAsTheCause() throws Exception {
        File dir = directory();
        jar(dir, "good.jar", null);
        File main = corruptLastEntry(indexJar(dir, "good.jar"));
        try (RFC3986URLClassLoader loader = new RFC3986URLClassLoader(
                new URL[]{ main.toURI().toURL() }, null)) {
            Throwable cause = causeOfNotFound(loader, PRESENT);
            assertTrue(String.valueOf(cause), cause instanceof IOException);
        }
    }

    /**
     * A jar of the search path that a SecurityManager does not let the loader
     * open is not searched again.  The lookup that met the refusal is given
     * it; the lookups after it are told by their cause.  Run in a JVM of its
     * own, because a SecurityManager cannot be taken out again.
     */
    @Test
    public void aJarTheLoaderMayNotOpenIsReportedAsTheCauseAfterwards() throws Exception {
        File refused = jar(directory(), "refused.jar", null);
        String output = ForkedJvm.run(RefusedChild.class.getName(), refused.getPath());
        assertTrue(output, output.contains("OK the refusal is the cause of the later lookup"));
    }

    /** See {@link #aJarTheLoaderMayNotOpenIsReportedAsTheCauseAfterwards}. */
    public static final class RefusedChild {
        public static void main(String[] args) throws Exception {
            URL url = new File(args[0]).toURI().toURL();
            System.setSecurityManager(new SecurityManager() {
                @Override
                public void checkPermission(Permission permission) {
                    if (permission instanceof FilePermission && permission.getName().endsWith("refused.jar")
                            && permission.getActions().contains("read")) {
                        throw new SecurityException("the test refuses refused.jar");
                    }
                }

                @Override
                public void checkPermission(Permission permission, Object context) {
                    checkPermission(permission);
                }
            });
            RFC3986URLClassLoader loader = new RFC3986URLClassLoader(new URL[]{ url }, null);
            try {
                loader.loadClass(ABSENT);
                System.out.println("FAIL a class nobody has was found");
                System.exit(1);
            } catch (SecurityException first) {
                // the control: the jar was refused, and this lookup was given the refusal
            } catch (ClassNotFoundException first) {
                System.out.println("FAIL control: the first lookup was not given the refusal");
                System.exit(1);
            }
            try {
                loader.loadClass(new StringBuilder(ABSENT).append('2').toString());
                System.out.println("FAIL a class nobody has was found");
                System.exit(1);
            } catch (ClassNotFoundException later) {
                if (later.getCause() == null) {
                    System.out.println("FAIL the jar that was refused reads as absent");
                    System.exit(1);
                }
            }
            System.out.println("OK the refusal is the cause of the later lookup");
            System.exit(0);
        }
    }

    private static boolean opens(File file) {
        try (InputStream in = new FileInputStream(file)) {
            return true;
        } catch (IOException refused) {
            return false;
        }
    }

    /** Keeps {@code file} from being opened until the result is closed. */
    private static Closeable closedToReaders(final File file) throws Exception {
        if (File.separatorChar == '\\') {
            OpenOption noShare = (OpenOption) Class.forName("com.sun.nio.file.ExtendedOpenOption")
                    .getField("NOSHARE_READ").get(null);
            return Files.newByteChannel(file.toPath(), StandardOpenOption.READ, noShare);
        }
        final Set<PosixFilePermission> before = Files.getPosixFilePermissions(file.toPath());
        Files.setPosixFilePermissions(file.toPath(), EnumSet.noneOf(PosixFilePermission.class));
        return new Closeable() {
            @Override
            public void close() throws IOException {
                Files.setPosixFilePermissions(file.toPath(), before);
            }
        };
    }

    @Test
    public void aClassThatIsThereLoads() throws Exception {
        File good = jar(directory(), "good.jar", null);
        try (RFC3986URLClassLoader loader = new RFC3986URLClassLoader(
                new URL[]{ good.toURI().toURL() }, null)) {
            assertEquals(PRESENT, loader.loadClass(PRESENT).getName());
        }
    }
}
