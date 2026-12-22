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
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.security.Permission;
import java.security.Policy;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.List;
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

    /**
     * The same on a file system with ACLs and no POSIX view (Windows), where
     * the test above is skipped: every ALLOW entry of the directory and of the
     * jar in it names the owner.  Runtime tier: fast.
     */
    @Test
    public void theDirectoryIsOwnerOnlyWhereTheFileSystemHasAclsInstead() throws Exception {
        Assume.assumeFalse(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        Assume.assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("acl"));
        PrivateJarCopy copy = PrivateJarCopy.create(jar("a.txt", "x"), "jgdms-pjc-test-", false);
        try {
            UserPrincipal owner = Files.getOwner(copy.directory().toPath());
            for (File f : new File[]{ copy.directory(), copy.file() }) {
                List<AclEntry> acl = Files.getFileAttributeView(f.toPath(), AclFileAttributeView.class).getAcl();
                assertFalse(new StringBuilder("an ACL was set on ").append(f).toString(), acl.isEmpty());
                for (AclEntry entry : acl) {
                    if (entry.type() == AclEntryType.ALLOW) {
                        assertEquals(new StringBuilder("only the owner is allowed on ").append(f).toString(),
                                owner, entry.principal());
                    }
                }
            }
        } finally {
            copy.close();
        }
    }

    /** An {@link AclFileAttributeView} whose owner is {@code owner} and which answers as the test sets it up. */
    private static final class StubAclView implements AclFileAttributeView {
        final UserPrincipal owner = principal("owner");
        boolean setAclFails;
        UserPrincipal alsoAllowed;
        List<AclEntry> acl = new ArrayList<AclEntry>();

        static UserPrincipal principal(final String name) {
            return new UserPrincipal() {
                @Override
                public String getName() {
                    return name;
                }
            };
        }

        @Override
        public String name() {
            return "acl";
        }

        @Override
        public List<AclEntry> getAcl() {
            List<AclEntry> answer = new ArrayList<AclEntry>(acl);
            if (alsoAllowed != null) {
                answer.add(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(alsoAllowed)
                        .setPermissions(AclEntryPermission.WRITE_DATA).build());
            }
            return answer;
        }

        @Override
        public void setAcl(List<AclEntry> entries) throws IOException {
            if (setAclFails) {
                throw new IOException("setAcl refused by the file system");
            }
            acl = new ArrayList<AclEntry>(entries);
        }

        @Override
        public UserPrincipal getOwner() {
            return owner;
        }

        @Override
        public void setOwner(UserPrincipal newOwner) {
            throw new UnsupportedOperationException();
        }
    }

    /** The control for the three refusals below: a view that takes the ACL is accepted, with the owner alone. */
    @Test
    public void aDirectoryWhoseAclTakesTheOwnerAloneIsAccepted() throws Exception {
        StubAclView view = new StubAclView();
        PrivateJarCopy.restrictToOwner(view);
        assertEquals(1, view.acl.size());
        assertEquals(view.owner, view.acl.get(0).principal());
        assertEquals(AclEntryType.ALLOW, view.acl.get(0).type());
    }

    /**
     * A directory that cannot be made owner-only is refused, not used as it is
     * (Fable review 2026-12-14, round 2: the failure used to be logged at FINE
     * and the jar written all the same).  No ACL view at all.
     */
    @Test
    public void aDirectoryWithNoAclViewIsRefused() throws Exception {
        try {
            PrivateJarCopy.restrictToOwner(null);
            fail("a directory that cannot be restricted to its owner must be refused");
        } catch (IOException expected) {
            // refused
        }
    }

    /** As above: the file system refuses the ACL. */
    @Test
    public void aDirectoryWhoseAclCannotBeSetIsRefused() throws Exception {
        StubAclView view = new StubAclView();
        view.setAclFails = true;
        try {
            PrivateJarCopy.restrictToOwner(view);
            fail("a failed setAcl must refuse the directory");
        } catch (IOException expected) {
            // refused
        }
    }

    /** As above: setAcl returned, but what is read back still allows somebody else. */
    @Test
    public void aDirectoryWhoseAclStillAllowsSomebodyElseIsRefused() throws Exception {
        StubAclView view = new StubAclView();
        view.alsoAllowed = StubAclView.principal("somebody-else");
        try {
            PrivateJarCopy.restrictToOwner(view);
            fail("an ACL that still allows another principal must refuse the directory");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("somebody-else"));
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

    /**
     * The check on the written file: when the file read back does not hold the
     * SHA-256 of the bytes vouched for, the copy is refused and nothing is left
     * behind.  No caller can make this happen (the public method writes what it
     * hashes), so the package-private form supplies other bytes to write.  The
     * branch had no test: replacing the comparison with {@code false} survived
     * (Opus review 2026-12-14, round 2, T4).
     */
    @Test
    public void aFileThatDoesNotHoldTheVouchedForBytesIsRefusedAndRemoved() throws Exception {
        String saved = System.getProperty("java.io.tmpdir");
        File own = ownTmpdir();
        System.setProperty("java.io.tmpdir", own.getPath());
        try {
            PrivateJarCopy.create(jar("a.txt", "vouched"), jar("a.txt", "written"), "jgdms-pjc-mismatch-", false);
            fail("a copy that does not hold the vouched-for bytes was returned");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("does not hold the verified bytes"));
            assertNothingIn("the refused copy was removed", own);
        } finally {
            System.setProperty("java.io.tmpdir", saved);
            removeTree(own);
        }
    }

    /** The control: the same call with identical bytes gives a copy that reads back. */
    @Test
    public void aFileThatHoldsTheVouchedForBytesIsAccepted() throws Exception {
        byte[] bytes = jar("a.txt", "same");
        PrivateJarCopy copy = PrivateJarCopy.create(bytes, bytes, "jgdms-pjc-mismatch-", false);
        try {
            assertEquals("same", read(copy.jarFile(), "a.txt"));
        } finally {
            copy.close();
        }
    }

    /**
     * The jar is written with {@code CREATE_NEW}: a file already at the path is
     * an error and is left as it was.  The directory is new and owner-only, so no
     * caller can make a file appear in it first; with {@code CREATE} the mutant
     * survived (Opus review 2026-12-14, round 2, T6).  The test plants the file.
     */
    @Test
    public void theJarIsNeverWrittenOverAFileThatIsAlreadyThere() throws Exception {
        File dir = Files.createTempDirectory("jgdms-pjc-writenew-").toFile();
        File existing = new File(dir, "codebase.jar");
        try {
            Files.write(existing.toPath(), new byte[]{ 1, 2, 3 });
            try {
                PrivateJarCopy.writeNew(existing.toPath(), new byte[]{ 9 });
                fail("a file that was already there was overwritten");
            } catch (java.nio.file.FileAlreadyExistsException expected) {
                // refused
            }
            assertEquals("the planted file is as it was", 3, Files.readAllBytes(existing.toPath()).length);
            File fresh = new File(dir, "fresh.jar");
            PrivateJarCopy.writeNew(fresh.toPath(), new byte[]{ 9 });
            assertEquals("control: a path with nothing at it is written", 1, Files.readAllBytes(fresh.toPath()).length);
        } finally {
            for (File f : dir.listFiles()) {
                f.delete();
            }
            dir.delete();
        }
    }

    /**
     * A copy nobody closed, in a JVM that exits, is removed by the shutdown hook
     * ({@code installShutdownHook()} in {@code create}); with the call removed the
     * directories stayed (mutant, Opus review 2026-12-14, round 2, T6).
     */
    @Test
    public void aCopyThatIsNeverClosedIsRemovedWhenTheJvmExits() throws Exception {
        String output = ForkedJvm.run(ExitChild.class.getName());
        for (String line : output.split("\\R")) {
            if (line.startsWith("DIR ")) {
                File dir = new File(line.substring(4));
                assertFalse(new StringBuilder("the shutdown hook removed ").append(dir).toString(), dir.exists());
                return;
            }
        }
        fail(new StringBuilder("the child reported no directory\n").append(output).toString());
    }

    /** Makes a copy, reports its directory, and exits without closing it. */
    public static final class ExitChild {
        public static void main(String[] args) throws Exception {
            PrivateJarCopy copy = PrivateJarCopy.create(jar("a.txt", "exit"), "jgdms-pjc-exit-", false);
            if (!copy.directory().isDirectory()) {
                System.out.println("FAIL the copy has no directory");
                System.exit(1);
            }
            System.out.println(new StringBuilder("DIR ").append(copy.directory().getPath()).toString());
            System.exit(0);
        }
    }

    /*
     * A test that asks "was anything written?" asks it of a temporary directory
     * of its own.  In the shared one the answer depended on who else had written
     * there: one directory left by a killed run failed the permission test on
     * every later run (Opus and Fable reviews 2026-12-14, round 3).
     */
    private static File ownTmpdir() throws IOException {
        return Files.createTempDirectory("jgdms-pjc-own-").toFile();
    }

    private static void assertNothingIn(String claim, File directory) {
        String[] names = directory.list();
        assertTrue(new StringBuilder(claim).append(": ").append(directory).append(" cannot be listed").toString(),
                names != null);
        assertEquals(new StringBuilder(claim).append(", left in ").append(directory).append(": ")
                .append(java.util.Arrays.toString(names)).toString(), 0, names.length);
    }

    private static void removeTree(File file) {
        File[] children = file.listFiles();
        for (int i = 0; children != null && i < children.length; i++) {
            removeTree(children[i]);
        }
        file.delete();
    }

    /**
     * {@link PrivateJarCopy#create} itself writes with {@code CREATE_NEW}, not
     * only its package-private write method: a file that appears at the jar's
     * path between the making of the directory and the write is refused, not
     * written over.  Nothing but the same user could put one there, so a
     * SecurityManager plants it at the moment the write is checked.  A
     * {@code CREATE} write in {@code create} survived the round-3 tests (Fable
     * review 2026-12-14).
     */
    @Test
    public void createDoesNotWriteOverAFileThatAppearedInItsDirectory() throws Exception {
        File own = ownTmpdir();
        try {
            String output = ForkedJvm.run(FaultChild.class.getName(), "plant", own.getPath());
            assertTrue(output, output.contains("PLANTED"));
            assertTrue(output, output.contains("OK refused the planted file"));
            assertNothingIn("the refused copy was removed", own);
        } finally {
            removeTree(own);
        }
    }

    /**
     * A failure that is not an {@code IOException}, after the directory and the
     * jar are made, still removes them: the copy was never handed out, so no
     * caller, cleaner or shutdown hook ever would.  Removing the cleanup in
     * that {@code catch} survived the round-3 tests (Fable review 2026-12-14).
     */
    @Test
    public void aRefusalAfterTheJarIsWrittenLeavesNothingBehind() throws Exception {
        File own = ownTmpdir();
        try {
            String output = ForkedJvm.run(FaultChild.class.getName(), "refuse", own.getPath());
            assertTrue(output, output.contains("REFUSING the read of the written jar"));
            assertTrue(output, output.contains("OK the refusal reached the caller"));
            assertNothingIn("the jar and its directory were removed", own);
        } finally {
            removeTree(own);
        }
    }

    /**
     * An {@code Error} after the directory and the jar are made removes them
     * as well.  {@code create} cleaned up after an {@code IOException} and a
     * {@code RuntimeException} only, so an {@code Error} there (out of memory
     * while a large jar is opened is the likely one) left the jar in the
     * temporary directory with nothing to remove it: the copy is in no list the
     * shutdown hook or a cleaner knows (Fable review 2026-12-23; measured).
     */
    @Test
    public void anErrorAfterTheJarIsWrittenLeavesNothingBehind() throws Exception {
        File own = ownTmpdir();
        try {
            String output = ForkedJvm.run(FaultChild.class.getName(), "error", own.getPath());
            assertTrue(output, output.contains("THROWING an Error at the read of the written jar"));
            assertTrue(output, output.contains("OK the error reached the caller"));
            assertNothingIn("the jar and its directory were removed", own);
        } finally {
            removeTree(own);
        }
    }

    /**
     * Grants everything, and acts once on the jar of the copy being made:
     * "plant" puts a file there when its write is checked, "refuse" throws a
     * {@code SecurityException} and "error" an {@code Error} when its first read
     * is checked.
     */
    public static final class FaultChild {
        public static void main(String[] args) throws Exception {
            final boolean plant = "plant".equals(args[0]);
            final boolean error = "error".equals(args[0]);
            System.setProperty("java.io.tmpdir", args[1]);
            byte[] bytes = jar("a.txt", "fault");
            Policy.setPolicy(new Policy() {
                @Override
                public boolean implies(ProtectionDomain domain, Permission permission) {
                    return true;
                }
            });
            System.setSecurityManager(new SecurityManager() {
                private boolean acted;

                @Override
                public void checkPermission(Permission permission) {
                    super.checkPermission(permission);
                    if (acted || !(permission instanceof java.io.FilePermission)
                            || !permission.getName().endsWith("codebase.jar")
                            || !permission.getActions().contains(plant ? "write" : "read")) {
                        return;
                    }
                    acted = true;
                    if (error) {
                        System.out.println("THROWING an Error at the read of the written jar");
                        throw new InternalError("thrown by the test");
                    }
                    if (!plant) {
                        System.out.println("REFUSING the read of the written jar");
                        throw new SecurityException("refused by the test");
                    }
                    try {
                        Files.write(new File(permission.getName()).toPath(), new byte[]{ 1, 2, 3 });
                        System.out.println("PLANTED");
                    } catch (IOException e) {
                        throw new IllegalStateException(e);
                    }
                }
            });
            try {
                PrivateJarCopy.create(bytes, "jgdms-pjc-fault-", false).close();
                System.out.println("FAIL a copy was returned");
                System.exit(1);
            } catch (java.nio.file.FileAlreadyExistsException e) {
                System.out.println(plant ? "OK refused the planted file" : "FAIL nothing was planted");
            } catch (SecurityException e) {
                System.out.println(!plant && "refused by the test".equals(e.getMessage())
                        ? "OK the refusal reached the caller"
                        : new StringBuilder("FAIL refused: ").append(e.getMessage()).toString());
            } catch (InternalError e) {
                System.out.println(error && "thrown by the test".equals(e.getMessage())
                        ? "OK the error reached the caller"
                        : new StringBuilder("FAIL error: ").append(e.getMessage()).toString());
            }
            System.exit(0);
        }
    }

    /**
     * {@link PrivateJarCopy#create} is public in an exported package and writes
     * with this class's own file permissions, so a caller without
     * {@code RuntimePermission("createPrivateJarCopy")} is refused before
     * anything is written (Opus review 2026-12-14, round 2, T1: a domain with no
     * permission wrote its own jar to the temporary directory and left copies
     * open).  The caller's domain here is denied the one permission.
     */
    @Test
    public void aCallerWithoutThePermissionIsRefusedBeforeAnythingIsWritten() throws Exception {
        File own = ownTmpdir();
        try {
            String output = ForkedJvm.run(PermissionChild.class.getName(), "deny", own.getPath());
            assertTrue(output, output.contains("OK refused"));
            assertNothingIn("nothing was written", own);
        } finally {
            removeTree(own);
        }
    }

    /** The control: the same caller, granted the permission, gets its copy, so the refusal above is the check's. */
    @Test
    public void aCallerWithThePermissionIsServed() throws Exception {
        File own = ownTmpdir();
        try {
            String output = ForkedJvm.run(PermissionChild.class.getName(), "allow", own.getPath());
            assertTrue(output, output.contains("OK allowed"));
        } finally {
            removeTree(own);
        }
    }

    /** See {@link #aCallerWithoutThePermissionIsRefusedBeforeAnythingIsWritten}. */
    public static final class PermissionChild {
        public static void main(String[] args) throws Exception {
            final boolean deny = "deny".equals(args[0]);
            final String testClasses = PermissionChild.class.getProtectionDomain().getCodeSource()
                    .getLocation().toString();
            final String prefix = new StringBuilder("jgdms-pjc-perm-").append(args[0]).append('-').toString();
            System.setProperty("java.io.tmpdir", args[1]);
            Policy.setPolicy(new Policy() {
                @Override
                public boolean implies(ProtectionDomain domain, Permission permission) {
                    java.security.CodeSource source = domain.getCodeSource();
                    boolean callerDomain = source != null && source.getLocation() != null
                            && testClasses.equals(source.getLocation().toString());
                    return !(deny && callerDomain && permission instanceof RuntimePermission
                            && "createPrivateJarCopy".equals(permission.getName()));
                }
            });
            System.setSecurityManager(new SecurityManager());
            PrivateJarCopy copy = null;
            try {
                copy = PrivateJarCopy.create(jar("a.txt", "perm"), prefix, false);
            } catch (SecurityException e) {
                if (!deny) {
                    System.out.println("FAIL refused although allowed");
                    System.exit(1);
                }
                // The parent looks at what is left in this child's own temporary directory.
                System.out.println("OK refused");
                System.exit(0);
            }
            if (deny) {
                System.out.println("FAIL the call was not refused");
                copy.close();
                System.exit(1);
            }
            String text = read(copy.jarFile(), "a.txt");
            copy.close();
            System.out.println("perm".equals(text) ? "OK allowed" : "FAIL wrong bytes");
            System.exit("perm".equals(text) ? 0 : 1);
        }
    }
}
