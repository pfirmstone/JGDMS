/*
 *  Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements.  See the NOTICE file distributed with
 *  this work for additional information regarding copyright ownership.
 *  The ASF licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.apache.river.api.net;

import java.io.Closeable;
import java.io.File;
import java.io.FilePermission;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.Cleaner;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.security.AccessController;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PrivilegedActionException;
import java.security.PrivilegedExceptionAction;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.jar.JarFile;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * A jar written to a private directory and opened at once, so that what is
 * read later is what was verified.
 *
 * <p>Two callers hold jar bytes they have judged and must then read as a
 * jar: the codebase class loader (the bytes hashed against a verdict) and the
 * bytecode analysis engine (the bytes about to be analysed).  A
 * {@link JarFile} needs a file.  Writing one to {@code java.io.tmpdir} and
 * reopening it by path later let a process that could write there swap the
 * bytes in between (Fable review 2026-12-14, finding 7), and left the copies
 * behind when {@code deleteOnExit} could not remove a file that was still open
 * (Opus review 2026-12-14, finding F6; Windows).  This class therefore
 * <ul>
 * <li>makes a new directory of its own, owner-only (POSIX permissions; an
 *     owner-only ACL, read back, where the file system has ACLs instead) and
 *     refuses to make the copy where it can do neither, then writes the jar
 *     there with {@code CREATE_NEW};</li>
 * <li>opens the {@link JarFile} immediately and keeps that handle: the owner
 *     reads through it and never reopens the path;</li>
 * <li>after opening the {@link JarFile}, reads the file at its path once more
 *     (a second open, not the {@link JarFile}'s own handle) and refuses the copy
 *     unless that holds the SHA-256 of the bytes it was given.  This is a check
 *     that the path holds what was written, not a binding of the held handle to
 *     those bytes: a file replaced by another and put back between the two opens
 *     would pass it.  What keeps others from replacing the file is the owner-only
 *     directory;</li>
 * <li>closes the handle, then deletes the file and the directory, on
 *     {@link #close()}, when the owner object is unreachable
 *     ({@link #closeWhenUnreachable}) and at JVM exit.</li>
 * </ul>
 *
 * <p><b>Permission to call.</b>  {@link #create} writes with this class's own
 * file permissions, so any caller could otherwise have the platform write a
 * file for it (Opus review 2026-12-14, round 2: a domain with no permission
 * wrote its own jar to the temporary directory and left twenty copies open).
 * With a SecurityManager installed the caller must hold
 * {@code RuntimePermission("createPrivateJarCopy")}, checked before anything is
 * written.  The two trusted callers (the codebase verification of
 * {@code PreferredProxyCodebaseProvider} and the bytecode analysis engine's
 * {@code JarAnalyzer}) call inside their own {@code doPrivileged}, so the
 * permission is theirs and not that of the code that asked them.
 *
 * <p><b>Permissions.</b>  Every file operation runs in {@code doPrivileged}
 * limited to this class's own protection domain and to the permissions that
 * operation needs, on the paths of this copy only.  The caller needs no
 * permission on the temporary directory, and code the caller loads from the
 * jar is never given any.  Under a SecurityManager this class's own domain
 * (the jar that holds this class) needs
 * <ul>
 * <li>{@code RuntimePermission "createPrivateJarCopy"}, as does every caller,</li>
 * <li>{@code PropertyPermission "java.io.tmpdir" "read"},</li>
 * <li>{@code FilePermission "${java.io.tmpdir}${/}-" "read,write,delete"},</li>
 * <li>{@code RuntimePermission "accessUserInformation"} (the owner of the
 *     directory, where the file system has ACLs),</li>
 * <li>{@code RuntimePermission "shutdownHooks"} and, on DirtyChai,
 *     {@code "createPlatformThread"} (the hook's thread), without which a copy
 *     not closed outlives the JVM,</li>
 * <li>for {@link #closeWhenUnreachable}, on DirtyChai,
 *     {@code RuntimePermission "createInnocuousThread"} and
 *     {@code "createPlatformThread"} (the cleaner's thread).</li>
 * </ul>
 * Measured 2026-12-23 on DirtyChai JDK 27 under a SecurityManager granting
 * this domain these and nothing else for the copy (Windows, so the ACL branch;
 * the POSIX branch was not run).  The list of a limited {@code doPrivileged}
 * narrows nothing on DirtyChai: there this class's domain keeps every
 * permission the policy grants it, and the lists record what each operation
 * needs.  {@code LimitedScopeListsTest} fails if one of them is wrong.
 *
 * <p><b>Limits.</b>  The directory keeps other users out; a process of the
 * same user can still write the file in place, as it can write this JVM's
 * memory.  The handle defeats replacing or re-linking the path, not an
 * in-place write.  A JVM killed without running its shutdown hooks leaves its
 * directory behind.
 */
public final class PrivateJarCopy implements Closeable {

    private static final Logger logger = Logger.getLogger(PrivateJarCopy.class.getName());

    /** Copies not yet closed, for the shutdown hook. */
    private static final Set<State> LIVE = ConcurrentHashMap.newKeySet();
    private static final AtomicBoolean HOOK_INSTALLED = new AtomicBoolean();
    private static final Object CLEANER_LOCK = new Object();
    private static Cleaner cleaner;

    private final State state;
    private final AtomicBoolean registered = new AtomicBoolean();

    private PrivateJarCopy(State state) {
        this.state = state;
    }

    /**
     * Writes {@code jarBytes} to a new private directory and opens them.
     *
     * @param jarBytes the verified bytes; not retained
     * @param namePrefix the start of the directory's name, so an operator can
     *        tell whose it is: 1 to 64 characters, each an ASCII letter, a
     *        digit, {@code '-'} or {@code '_'}
     * @param verifySignatures whether the opened {@link JarFile} checks the
     *        signatures of a signed jar when an entry is read (the class
     *        loader does; an analysis that only reads the entries does not)
     * @throws IOException if the copy cannot be written or opened, or a second
     *         read of the file at its path does not give the SHA-256 of
     *         {@code jarBytes} (see the class description: this is not a
     *         binding of the opened handle)
     * @throws IllegalArgumentException if {@code namePrefix} is not as above
     * @throws SecurityException if a SecurityManager is installed and the
     *         caller lacks {@code RuntimePermission("createPrivateJarCopy")}
     */
    public static PrivateJarCopy create(final byte[] jarBytes, String namePrefix,
            final boolean verifySignatures) throws IOException {
        return create(jarBytes, jarBytes, namePrefix, verifySignatures);
    }

    /**
     * As {@link #create(byte[], String, boolean)}, keeping the date of the jar
     * the bytes were read from, so that whoever serves the copy under the
     * original URL can give the date that URL would.
     *
     * @param sourceLastModified the source's last modification time as
     *        {@link java.net.URLConnection#getLastModified()} counts it, or
     *        {@code 0} if the source gave none
     */
    public static PrivateJarCopy create(byte[] jarBytes, String namePrefix,
            boolean verifySignatures, long sourceLastModified) throws IOException {
        PrivateJarCopy copy = create(jarBytes, namePrefix, verifySignatures);
        copy.state.sourceLastModified = sourceLastModified;
        return copy;
    }

    /** The date given to {@link #create}, {@code 0} if none was. */
    public long sourceLastModified() {
        return state.sourceLastModified;
    }

    /**
     * The body of {@link #create(byte[], String, boolean)}, with the bytes that
     * are vouched for ({@code expectedBytes}, hashed) separate from the bytes
     * written.  They are the same for every caller; a test supplies different
     * ones to show that the check on the written file refuses (T4, round 3).
     * It checks the same permission, so it opens nothing the public method does not.
     */
    static PrivateJarCopy create(final byte[] expectedBytes, final byte[] writtenBytes,
            String namePrefix, final boolean verifySignatures) throws IOException {
        SecurityManager sm = System.getSecurityManager();
        if (sm != null) {
            sm.checkPermission(new RuntimePermission("createPrivateJarCopy"));
        }
        checkNamePrefix(namePrefix);
        File base = new File(tmpdir());
        String name = new StringBuilder(namePrefix).append(randomSuffix()).toString();
        final State state = new State(new File(base, name));
        try {
            String dirPath = state.dir.getPath();
            AccessController.doPrivileged(new PrivilegedExceptionAction<Void>() {
                @Override
                public Void run() throws IOException {
                    state.write(expectedBytes, writtenBytes, verifySignatures);
                    return null;
                }
            }, null,
                    new FilePermission(dirPath, "read,write,delete"),
                    new FilePermission(new StringBuilder(dirPath).append(File.separatorChar)
                            .append('-').toString(), "read,write,delete"),
                    new RuntimePermission("accessUserInformation"));
        } catch (PrivilegedActionException e) {
            state.run();
            throw asIOException(e.getException());
        } catch (RuntimeException | Error e) {
            // An Error as well (Fable review 2026-12-23): the copy was never
            // handed out, so nothing else would remove what was written.
            state.run();
            throw e;
        }
        LIVE.add(state);
        installShutdownHook();
        return new PrivateJarCopy(state);
    }

    /**
     * The held, open jar.  Its {@link JarFile#close()} does nothing;
     * {@link #close()} of this copy closes it.
     *
     * @throws IllegalStateException if this copy has been closed
     */
    public JarFile jarFile() {
        JarFile jar = state.jar;
        if (state.done.get() || jar == null) {
            throw new IllegalStateException("The private jar copy is closed");
        }
        return jar;
    }

    /**
     * The SHA-256 of the bytes given to {@link #create}: what a caller verified,
     * and what the copy was checked to hold.
     *
     * @return a new array of 32 bytes
     */
    public byte[] sha256() {
        return state.verifiedHash.clone();
    }

    /** The file of the copy, for diagnostics; do not reopen it. */
    public File file() {
        return state.file;
    }

    /** The private directory of the copy. */
    public File directory() {
        return state.dir;
    }

    /** Closes the jar and deletes the file and the directory.  Idempotent. */
    @Override
    public void close() {
        state.run();
    }

    /**
     * Closes this copy when {@code owner} becomes unreachable, unless it was
     * closed first.  {@code owner} is the object that reads the jar (the class
     * loader); this copy must not be reachable only through it in a way that
     * keeps it alive, which it is not: the cleaning action holds the file and
     * the handle, never {@code owner}.
     *
     * @throws IllegalStateException if called twice
     */
    public void closeWhenUnreachable(final Object owner) {
        if (!registered.compareAndSet(false, true)) {
            throw new IllegalStateException("closeWhenUnreachable was already called");
        }
        Cleaner c;
        synchronized (CLEANER_LOCK) {
            if (cleaner == null) {
                cleaner = AccessController.doPrivileged(new java.security.PrivilegedAction<Cleaner>() {
                    @Override
                    public Cleaner run() {
                        return Cleaner.create();
                    }
                }, null, new RuntimePermission("modifyThread"),
                        // DirtyChai checks these when the cleaner starts its thread.
                        new RuntimePermission("createPlatformThread"),
                        new RuntimePermission("createInnocuousThread"));
            }
            c = cleaner;
        }
        c.register(owner, state);
    }

    // ------------------------------------------------------------------

    /** Longest directory-name prefix {@link #create} accepts. */
    static final int MAX_PREFIX_LENGTH = 64;

    /**
     * {@link #create} is public and makes the directory with this class's own
     * file permissions, so the prefix is the one part of the path that a caller
     * holding no {@code FilePermission} chooses.  A separator or {@code ..} in it
     * placed the directory, and a file of the caller's bytes, wherever this
     * class's domain may write (Fable review 2026-12-14, round 2: measured,
     * {@code "../x-"} made the copy beside {@code java.io.tmpdir}).  Only
     * characters that cannot name another directory are accepted.
     */
    private static void checkNamePrefix(String namePrefix) {
        if (namePrefix == null) {
            throw new NullPointerException("namePrefix");
        }
        int length = namePrefix.length();
        if (length == 0 || length > MAX_PREFIX_LENGTH) {
            throw new IllegalArgumentException(new StringBuilder("namePrefix must have 1 to ")
                    .append(MAX_PREFIX_LENGTH).append(" characters").toString());
        }
        for (int i = 0; i < length; i++) {
            char c = namePrefix.charAt(i);
            boolean allowed = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_';
            if (!allowed) {
                throw new IllegalArgumentException(
                        "namePrefix may hold only ASCII letters, digits, '-' and '_'");
            }
        }
    }

    /**
     * Gives the directory an ACL of its owner alone, for a file system that has
     * ACLs and no POSIX view (Windows), and reads the ACL back.
     *
     * <p>A directory that cannot be made owner-only is REFUSED.  This was best
     * effort: no ACL view, or a failed {@code setAcl}, was logged at FINE and the
     * jar was written to a directory other users could still write, although
     * the hash check and the held handle only keep their promise when nobody
     * else can replace the file between the write and the open (Fable review
     * 2026-12-14, round 2).  Consequence: with {@code java.io.tmpdir} on a file
     * system that has neither POSIX permissions nor ACLs, no copy is made and
     * the caller refuses the codebase.
     *
     * @param view the ACL view of the directory just created, or {@code null}
     *        if the file system has none
     * @throws IOException if there is no view, the ACL cannot be set, or what
     *         is read back allows anybody but the owner
     */
    static void restrictToOwner(AclFileAttributeView view) throws IOException {
        if (view == null) {
            throw new IOException(
                    "The private jar directory cannot be made owner-only: no POSIX permissions and no ACLs");
        }
        UserPrincipal owner = view.getOwner();
        AclEntry entry = AclEntry.newBuilder()
                .setType(AclEntryType.ALLOW)
                .setPrincipal(owner)
                .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                .setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT)
                .build();
        view.setAcl(Collections.singletonList(entry));
        for (AclEntry set : view.getAcl()) {
            if (set.type() == AclEntryType.ALLOW && !owner.equals(set.principal())) {
                throw new IOException(new StringBuilder(
                        "The private jar directory is not owner-only: its ACL still allows ")
                        .append(set.principal().getName()).toString());
            }
        }
    }

    /**
     * Creates {@code file} and writes {@code bytes}; a file or link already at the
     * path is an error, never followed or overwritten ({@code CREATE_NEW}).
     */
    static void writeNew(Path file, byte[] bytes) throws IOException {
        Files.write(file, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    private static String tmpdir() {
        return AccessController.doPrivileged(new java.security.PrivilegedAction<String>() {
            @Override
            public String run() {
                return System.getProperty("java.io.tmpdir");
            }
        }, null, new java.util.PropertyPermission("java.io.tmpdir", "read"));
    }

    private static String randomSuffix() {
        // An unpredictable name makes a pre-created directory a refusal (createDirectory
        // fails on an existing path), not a way to choose where the copy goes.
        byte[] bytes = new byte[12];
        new SecureRandom().nextBytes(bytes);
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private static IOException asIOException(Exception e) {
        return e instanceof IOException ? (IOException) e : new IOException(e);
    }

    private static void installShutdownHook() {
        if (!HOOK_INSTALLED.compareAndSet(false, true)) {
            return;
        }
        try {
            AccessController.doPrivileged(new java.security.PrivilegedAction<Void>() {
                @Override
                public Void run() {
                    Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
                        @Override
                        public void run() {
                            for (State s : LIVE.toArray(new State[0])) {
                                s.run();
                            }
                        }
                    }, "PrivateJarCopy-shutdown"));
                    return null;
                }
            }, null, new RuntimePermission("shutdownHooks"),
                    // DirtyChai checks this when the hook's Thread is made.
                    new RuntimePermission("createPlatformThread"));
        } catch (RuntimeException e) {
            // The JVM is already shutting down, or no permission: the copies are still
            // closed by close() and by the cleaner.
            logger.log(Level.WARNING, "Cannot install the shutdown hook that removes private jar copies", e);
        }
    }

    /**
     * The held jar.  It is handed to whoever reads a resource of a verified
     * codebase through a {@code JarURLConnection}, and such a caller may close
     * the jar it was given; that must not close it for the class loader, so
     * only the copy releases it.
     */
    private static final class HeldJarFile extends JarFile {

        HeldJarFile(File file, boolean verifySignatures) throws IOException {
            super(file, verifySignatures);
        }

        @Override
        public void close() {
            // see release()
        }

        void release() throws IOException {
            super.close();
        }
    }

    /**
     * What there is to clean up: held apart from {@link PrivateJarCopy} so the
     * cleaner's reference to it never reaches the owner of the copy.
     */
    private static final class State implements Runnable {
        final File dir;
        final File file;
        final AtomicBoolean done = new AtomicBoolean();
        volatile HeldJarFile jar;
        /** SHA-256 of the bytes this copy was made to hold. */
        volatile byte[] verifiedHash;
        volatile long sourceLastModified;
        /** Set once this copy made the directory: nothing is deleted from a directory somebody else made. */
        volatile boolean dirCreated;

        State(File dir) {
            this.dir = dir;
            this.file = new File(dir, "codebase.jar");
        }

        /**
         * Creates the private directory, writes {@code writtenBytes}, opens the jar, and
         * checks that a second read of the file holds the hash of {@code expectedBytes}.
         */
        void write(byte[] expectedBytes, byte[] writtenBytes, boolean verifySignatures) throws IOException {
            byte[] expected = sha256(expectedBytes);
            verifiedHash = expected;
            Path directory = dir.toPath();
            if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
                FileAttribute<Set<PosixFilePermission>> ownerOnly =
                        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"));
                Files.createDirectory(directory, ownerOnly);
                dirCreated = true;
            } else {
                Files.createDirectory(directory);
                dirCreated = true;
                restrictToOwner(Files.getFileAttributeView(directory, AclFileAttributeView.class));
            }
            writeNew(file.toPath(), writtenBytes);
            jar = new HeldJarFile(file, verifySignatures);
            // A second open of the path, not the JarFile's handle (see the class description).
            byte[] actual = sha256(file.toPath());
            if (!Arrays.equals(expected, actual)) {
                throw new IOException("The private copy of the jar does not hold the verified bytes");
            }
        }

        private static byte[] sha256(byte[] bytes) throws IOException {
            return newDigest().digest(bytes);
        }

        private static byte[] sha256(Path path) throws IOException {
            MessageDigest digest = newDigest();
            try (InputStream in = Files.newInputStream(path)) {
                byte[] buf = new byte[8192];
                for (int n = in.read(buf); n >= 0; n = in.read(buf)) {
                    digest.update(buf, 0, n);
                }
            }
            return digest.digest();
        }

        private static MessageDigest newDigest() throws IOException {
            try {
                return MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException e) {
                throw new IOException("SHA-256 is not available", e);
            }
        }

        /** Closes the jar, then removes the file and the directory.  Idempotent. */
        @Override
        public void run() {
            if (!done.compareAndSet(false, true)) {
                return;
            }
            LIVE.remove(this);
            HeldJarFile held = jar;
            if (held != null) {
                try {
                    held.release();
                } catch (IOException e) {
                    logger.log(Level.FINE, "Cannot close the private jar copy", e);
                }
            }
            try {
                AccessController.doPrivileged(new PrivilegedExceptionAction<Void>() {
                    @Override
                    public Void run() throws IOException {
                        if (dirCreated) {
                            Files.deleteIfExists(file.toPath());
                            Files.deleteIfExists(dir.toPath());
                        }
                        return null;
                    }
                }, null,
                        new FilePermission(file.getPath(), "delete"),
                        new FilePermission(dir.getPath(), "delete"));
            } catch (PrivilegedActionException | RuntimeException e) {
                logger.log(Level.WARNING, new StringBuilder("Cannot delete the private jar copy ")
                        .append(dir).toString(), e);
            }
        }
    }
}
