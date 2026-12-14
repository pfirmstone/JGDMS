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
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.Permission;
import java.security.Policy;
import java.security.ProtectionDomain;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import org.apache.river.api.security.ForkedJvm;
import org.junit.Assume;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * {@link PrivateJarCopy}: a verified jar kept in a private directory, held
 * open, and removed when it is closed, unreachable or the JVM exits (Opus F6,
 * Fable 7, R3).  Runtime tier: fast (one forked JVM start for the SecurityManager case).
 */
public class PrivateJarCopyTest {

    static byte[] jar(String entry, String content) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        JarOutputStream jos = new JarOutputStream(bytes);
        jos.putNextEntry(new JarEntry(entry));
        jos.write(content.getBytes("UTF-8"));
        jos.closeEntry();
        jos.close();
        return bytes.toByteArray();
    }

    static String read(JarFile jar, String entry) throws IOException {
        InputStream in = jar.getInputStream(jar.getJarEntry(entry));
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[256];
            for (int n = in.read(buf); n >= 0; n = in.read(buf)) {
                out.write(buf, 0, n);
            }
            return out.toString("UTF-8");
        } finally {
            in.close();
        }
    }

    @Test
    public void theCopyIsReadThroughTheHandleHeldSinceItWasCreated() throws Exception {
        PrivateJarCopy copy = PrivateJarCopy.create(jar("a.txt", "verified"), "jgdms-pjc-test-", true);
        try {
            assertEquals("verified", read(copy.jarFile(), "a.txt"));
            assertTrue(copy.file().isFile());
            assertEquals("the copy lives in a directory of its own", copy.directory(), copy.file().getParentFile());
            // A replaced path is not read: the handle is.  Where the platform refuses to
            // replace an open file nothing was replaced and the read holds all the same.
            try {
                Files.delete(copy.file().toPath());
                Files.write(copy.file().toPath(), jar("a.txt", "swapped"));
            } catch (IOException refused) {
                // nothing swapped
            }
            assertEquals("verified", read(copy.jarFile(), "a.txt"));
        } finally {
            copy.close();
        }
    }

    @Test
    public void closeRemovesTheFileAndTheDirectoryAndIsIdempotent() throws Exception {
        PrivateJarCopy copy = PrivateJarCopy.create(jar("a.txt", "x"), "jgdms-pjc-test-", false);
        File file = copy.file();
        File dir = copy.directory();
        assertTrue(file.isFile() && dir.isDirectory());
        copy.close();
        assertFalse("the file is removed", file.exists());
        assertFalse("the directory is removed", dir.exists());
        copy.close();
        try {
            copy.jarFile();
            fail("a closed copy hands out no jar");
        } catch (IllegalStateException expected) {
            // refused
        }
    }

    @Test
    public void theDirectoryIsOwnerOnlyWhereThePlatformHasPosixPermissions() throws Exception {
        Assume.assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        PrivateJarCopy copy = PrivateJarCopy.create(jar("a.txt", "x"), "jgdms-pjc-test-", false);
        try {
            assertEquals("rwx------",
                    PosixFilePermissions.toString(Files.getPosixFilePermissions(copy.directory().toPath())));
        } finally {
            copy.close();
        }
    }

    @Test
    public void anUnreachableOwnerGivesTheCopyUp() throws Exception {
        PrivateJarCopy copy = PrivateJarCopy.create(jar("a.txt", "x"), "jgdms-pjc-test-", false);
        File dir = copy.directory();
        Object owner = new Object();
        copy.closeWhenUnreachable(owner);
        owner = null;
        long deadline = System.currentTimeMillis() + 20000L;
        while (dir.exists() && System.currentTimeMillis() < deadline) {
            System.gc();
            Thread.sleep(50L);
        }
        assertFalse("the copy was removed after its owner became unreachable", dir.exists());
    }

    @Test
    public void anUnusableTemporaryDirectoryRefusesTheCopy() throws Exception {
        String saved = System.getProperty("java.io.tmpdir");
        File missing = new File(new File(saved), "jgdms-pjc-no-such-dir");
        System.setProperty("java.io.tmpdir", missing.getPath());
        try {
            PrivateJarCopy.create(jar("a.txt", "x"), "jgdms-pjc-test-", false);
            fail("no copy may be made where the directory cannot be created");
        } catch (IOException expected) {
            // refused
        } finally {
            System.setProperty("java.io.tmpdir", saved);
        }
    }

    /**
     * create() is public and writes with this class's own file permissions, so
     * a caller holding none must not be able to choose where the copy goes: a
     * prefix with {@code ..} or a separator is refused, and so is an empty one
     * (Fable review 2026-12-14, round 2).  Before the check {@code "../x-"}
     * made the directory beside java.io.tmpdir.  Runtime tier: fast.
     */
    @Test
    public void aPrefixThatCouldNameAnotherDirectoryIsRefused() throws Exception {
        String[] hostile = {
            "../jgdms-pjc-escape-",
            "..\\jgdms-pjc-escape-",
            "sub/jgdms-pjc-",
            "jgdms.pjc.",
            "c:jgdms-pjc-",
            ""
        };
        for (String prefix : hostile) {
            PrivateJarCopy made = null;
            try {
                made = PrivateJarCopy.create(jar("a.txt", "x"), prefix, false);
            } catch (IllegalArgumentException expected) {
                continue;
            } catch (IOException notRefusedAsAnArgument) {
                fail(new StringBuilder("prefix '").append(prefix)
                        .append("' reached the file system: ").append(notRefusedAsAnArgument).toString());
            }
            File where = made.directory();
            made.close();
            fail(new StringBuilder("prefix '").append(prefix).append("' was accepted and the copy made at ")
                    .append(where).toString());
        }
        File tmp = new File(System.getProperty("java.io.tmpdir")).getCanonicalFile();
        PrivateJarCopy copy = PrivateJarCopy.create(jar("a.txt", "x"), "jgdms-pjc_Test-1-", false);
        try {
            assertEquals("control: an ordinary prefix makes the copy directly in java.io.tmpdir",
                    tmp, copy.directory().getCanonicalFile().getParentFile());
        } finally {
            copy.close();
        }
    }

    /**
     * Under a SecurityManager the caller needs no permission on the temporary
     * directory: the copy is made and removed in this class's own domain,
     * limited to that copy's paths.  The child denies every FilePermission to
     * the domain of its own (test) classes and to nothing else.
     */
    @Test
    public void theCallerNeedsNoFilePermissionUnderASecurityManager() throws Exception {
        String output = ForkedJvm.run(Child.class.getName());
        assertTrue(output, output.contains("OK"));
        for (String line : output.split("\\R")) {
            if (line.startsWith("DIR ")) {
                assertFalse("the copy made under the SecurityManager was removed by close()",
                        new File(line.substring(4)).exists());
                return;
            }
        }
        fail(new StringBuilder("the child reported no directory\n").append(output).toString());
    }

    /** See {@link #theCallerNeedsNoFilePermissionUnderASecurityManager}. */
    public static final class Child {
        public static void main(String[] args) throws Exception {
            final String testClasses = Child.class.getProtectionDomain().getCodeSource().getLocation().toString();
            byte[] bytes = jar("a.txt", "under-sm");
            Policy.setPolicy(new Policy() {
                @Override
                public boolean implies(ProtectionDomain domain, Permission permission) {
                    java.security.CodeSource source = domain.getCodeSource();
                    boolean callerDomain = source != null && source.getLocation() != null
                            && testClasses.equals(source.getLocation().toString());
                    return !(callerDomain && permission instanceof java.io.FilePermission);
                }
            });
            System.setSecurityManager(new SecurityManager());
            try {
                new java.io.File(System.getProperty("java.io.tmpdir")).list();
                System.out.println("FAIL the caller was not denied FilePermission");
                System.exit(1);
            } catch (SecurityException expected) {
                // the control: the caller's own domain has no file access
            }
            PrivateJarCopy copy = PrivateJarCopy.create(bytes, "jgdms-pjc-sm-", true);
            if (!"under-sm".equals(read(copy.jarFile(), "a.txt"))) {
                System.out.println("FAIL wrong bytes");
                System.exit(1);
            }
            // The caller cannot look at the file system, so the parent checks that the directory is gone.
            System.out.println(new StringBuilder("DIR ").append(copy.directory().getPath()).toString());
            copy.close();
            System.out.println("OK");
            System.exit(0);
        }
    }
}
