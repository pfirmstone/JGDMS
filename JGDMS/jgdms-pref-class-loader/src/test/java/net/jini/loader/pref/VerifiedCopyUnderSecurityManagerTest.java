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

import au.net.zeus.jgdms.api.codebase.VerdictType;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.AccessController;
import java.security.Permission;
import java.security.Policy;
import java.security.PrivilegedExceptionAction;
import java.security.ProtectionDomain;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * The verified copy of a codebase jar under a SecurityManager.  The loader
 * opens the copy while a class is being loaded, inside
 * {@code doPrivileged(..., creationContext)}: the protection domain of the
 * remote codebase, which holds no permission on the temporary file
 * (Opus review 2026-12-14, finding R1: every codebase failed once a registry
 * was set).  The code of the codebase is never granted access to the
 * temporary directory; the loader's own domain opens the copy.
 *
 * <p>DirtyChai refuses {@code System.setSecurityManager(null)}, so a
 * SecurityManager cannot be removed again after a test: each case runs in its
 * own JVM ({@link Child}) and this class judges its output.
 *
 * <p>Runtime tier: moderate (one JVM start, RSA key generation and a javac of
 * four tiny sources per child).
 */
public class VerifiedCopyUnderSecurityManagerTest {

    /** What a child prints when the class loaded; followed by the class's ORIGIN. */
    static final String LOADED = "LOADED:";

    /**
     * Runs {@code mode} in a JVM that installs a SecurityManager, and returns
     * its combined output.  The JVM's exit value must be 0.
     */
    static String runChild(String mode) throws Exception {
        String javaBin = new StringBuilder(System.getProperty("java.home"))
                .append(File.separator).append("bin").append(File.separator).append("java").toString();
        ProcessBuilder pb = new ProcessBuilder(
                javaBin,
                "-cp", System.getProperty("java.class.path"),
                "-Djava.security.manager=allow",
                new StringBuilder("-Djava.io.tmpdir=").append(System.getProperty("java.io.tmpdir")).toString(),
                Child.class.getName(),
                mode);
        pb.redirectErrorStream(true);
        Process proc = pb.start();
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        InputStream in = proc.getInputStream();
        for (int n = in.read(buf); n >= 0; n = in.read(buf)) {
            captured.write(buf, 0, n);
        }
        String output = new String(captured.toByteArray(), StandardCharsets.UTF_8);
        if (!proc.waitFor(120, TimeUnit.SECONDS)) {
            proc.destroyForcibly();
            fail(new StringBuilder("child did not finish in 120 s\n").append(output).toString());
        }
        assertEquals(new StringBuilder("child exit value\n--- child output ---\n").append(output).toString(),
                0, proc.exitValue());
        return output;
    }

    /**
     * A codebase verified against a COMPLIANT verdict loads its class under a
     * SecurityManager although the remote codebase's domain has no
     * {@code FilePermission} on the verified copy, and its caller holds no
     * {@code RuntimePermission("createPrivateJarCopy")} (the provider's own
     * {@code doPrivileged} supplies it).
     */
    @Test
    public void aVerifiedCodebaseLoadsUnderASecurityManagerWithoutGrantingTheCodebaseTmpdirAccess()
            throws Exception {
        String output = runChild("load");
        assertTrue(new StringBuilder("the class of the verified jar loaded\n--- child output ---\n")
                .append(output).toString(), output.contains(new StringBuilder(LOADED).append("A").toString()));
    }

    /**
     * Runs in its own JVM.  Everything that needs no permission check (the
     * fixtures, the loopback server) is built first; then a SecurityManager is
     * installed whose Policy grants every permission to every domain except
     * that a domain whose code source is an http URL (the remote codebase) is
     * granted no {@link java.io.FilePermission}.
     */
    public static final class Child {
        public static void main(String[] args) throws Exception {
            CodebaseVerificationResolveTest.initFixtures();
            CodebaseVerificationResolveTest fixtures = new CodebaseVerificationResolveTest();
            byte[] jar = CodebaseVerificationResolveTest.jar("a", null, null);
            CodebaseVerificationResolveTest.JarServer server =
                    new CodebaseVerificationResolveTest.JarServer();
            server.serve("/app.jar", jar);
            fixtures.verdicts.put(CodebaseVerificationResolveTest.sha256(jar), VerdictType.COMPLIANT);
            PreferredProxyCodebaseProvider.setVerdictRetryBaseDelayMs(0L);
            PreferredProxyCodebaseProvider.setVerdictRegistryPublicKey(
                    CodebaseVerificationResolveTest.keys.getPublic(),
                    CodebaseVerificationResolveTest.SIG_ALG);
            final URL[] codebase = { new URL(server.url("/app.jar")) };
            String path = server.url("/app.jar");

            final String testClasses = Child.class.getProtectionDomain().getCodeSource().getLocation().toString();
            Policy.setPolicy(new Policy() {
                @Override
                public boolean implies(ProtectionDomain domain, Permission permission) {
                    java.security.CodeSource source = domain.getCodeSource();
                    URL location = source == null ? null : source.getLocation();
                    boolean remote = location != null && "http".equals(location.getProtocol());
                    // This test (the caller of verifyCodebase) holds no permission to create a
                    // private jar copy: the provider's own doPrivileged supplies the provider's (T1, round 3).
                    boolean callerWithoutCopyPermission = location != null
                            && testClasses.equals(location.toString())
                            && permission instanceof RuntimePermission
                            && "createPrivateJarCopy".equals(permission.getName());
                    return !(remote && permission instanceof java.io.FilePermission)
                            && !callerWithoutCopyPermission;
                }
            });
            System.setSecurityManager(new SecurityManager());

            PreferredProxyCodebaseProvider.VerifiedCodebase verified =
                    PreferredProxyCodebaseProvider.verifyCodebase(fixtures.registry(), codebase, path);
            final PreferredProxyCodebaseProvider.VerifiedCodebase finalVerified = verified;
            ClassLoader loader = AccessController.doPrivileged(new PrivilegedExceptionAction<ClassLoader>() {
                @Override
                public ClassLoader run() {
                    return new PreferredClassLoader(codebase,
                            Child.class.getClassLoader(), null, false, null,
                            PreferredClassLoader.getLoaderAccessControlContext(codebase),
                            null, finalVerified.jarFiles);
                }
            });
            Class<?> marker = loader.loadClass("p.Marker");
            Object origin = AccessController.doPrivileged(new PrivilegedExceptionAction<Object>() {
                @Override
                public Object run() throws Exception {
                    return marker.getField("ORIGIN").get(null);
                }
            });
            System.out.println(new StringBuilder(LOADED).append(origin).toString());
            System.exit(0);
        }
    }
}
