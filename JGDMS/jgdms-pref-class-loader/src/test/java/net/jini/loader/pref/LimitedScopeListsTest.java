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
import java.io.File;
import java.net.URL;
import java.security.AccessController;
import java.security.Permission;
import java.security.Policy;
import java.security.PrivilegedAction;
import java.security.PrivilegedExceptionAction;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.apache.river.api.net.PrivateJarCopy;
import org.junit.Assume;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The permission lists of the limited {@code doPrivileged} blocks of the
 * verified-codebase path and of {@code PrivateJarCopy}.  DirtyChai builds the
 * domain of such a block with no class loader and asks the Policy about it by
 * code source, so under an ordinary policy a wrong list cannot be seen (measured
 * 2026-12-23).  Here the Policy grants a loader-less domain of the two modules
 * nothing, so inside those blocks only the listed permissions count, as on a
 * stock JDK.  A wrong name in a list makes the copy or the loader fail, or (the
 * shutdown hook and the deletion, which only log) leaves a directory behind.
 * Skipped on a JDK without that domain: there an unlisted permission passes on
 * to the callers, and the other tests of this package cover the lists.
 *
 * <p>Runtime tier: moderate (one JVM start, a javac of four tiny sources).
 */
public class LimitedScopeListsTest {

    @Test
    public void eachListHoldsWhatItsBlockNeeds() throws Exception {
        Assume.assumeTrue("needs DirtyChai's loader-less domain for a limited block", hasDomainIdentity());
        String output = VerifiedCopyUnderSecurityManagerTest.run(Child.class.getName(), "lists");
        assertTrue(output, output.contains("CONTROL refused"));
        assertTrue(output, output.contains(new StringBuilder(VerifiedCopyUnderSecurityManagerTest.LOADED)
                .append("A").toString()));
        assertTrue(output, output.contains("RESOURCE read"));
        int closed = 0;
        int left = 0;
        for (String line : output.split("\\R")) {
            if (line.startsWith("CLOSED ")) {
                closed++;
                assertFalse(new StringBuilder("close() did not delete ").append(line).append('\n')
                        .append(output).toString(), new File(line.substring(7)).exists());
            } else if (line.startsWith("LEFT ")) {
                left++;
                assertFalse(new StringBuilder("the shutdown hook did not delete ").append(line).append('\n')
                        .append(output).toString(), new File(line.substring(5)).exists());
            }
        }
        assertTrue(output, closed == 1 && left == 1);
    }

    private static boolean hasDomainIdentity() {
        try {
            Class.forName("java.security.DomainIdentity");
            return true;
        } catch (ClassNotFoundException stockJdk) {
            return false;
        }
    }

    /** See {@link #eachListHoldsWhatItsBlockNeeds}. */
    public static final class Child {
        public static void main(String[] args) throws Exception {
            CodebaseVerificationResolveTest.initFixtures();
            CodebaseVerificationResolveTest fixtures = new CodebaseVerificationResolveTest();
            byte[] jar = CodebaseVerificationResolveTest.jar("a", null, null);
            CodebaseVerificationResolveTest.JarServer server = new CodebaseVerificationResolveTest.JarServer();
            server.serve("/app.jar", jar);
            fixtures.verdicts.put(CodebaseVerificationResolveTest.sha256(jar), VerdictType.COMPLIANT);
            PreferredProxyCodebaseProvider.setVerdictRetryBaseDelayMs(0L);
            PreferredProxyCodebaseProvider.setVerdictRegistryPublicKey(
                    CodebaseVerificationResolveTest.keys.getPublic(), CodebaseVerificationResolveTest.SIG_ALG);
            final URL[] codebase = { new URL(server.url("/app.jar")) };

            // The two modules, and these test classes for the control below.
            final List<String> narrowed = Arrays.asList(location(PrivateJarCopy.class),
                    location(PreferredClassLoader.class), location(Child.class));
            Policy.setPolicy(new Policy() {
                @Override
                public boolean implies(ProtectionDomain domain, Permission permission) {
                    java.security.CodeSource source = domain.getCodeSource();
                    // A block with no list has such a domain too, with no permissions of
                    // its own; that one is left to the Policy as usual.
                    return !(domain.getClassLoader() == null && domain.getPermissions() != null
                            && source != null && source.getLocation() != null
                            && narrowed.contains(source.getLocation().toString()));
                }
            });
            System.setSecurityManager(new SecurityManager());
            AccessController.doPrivileged(new PrivilegedAction<Void>() {
                @Override
                public Void run() {
                    try {
                        AccessController.checkPermission(new RuntimePermission("jgdms.test.probe"));
                        System.out.println("CONTROL granted");
                    } catch (SecurityException refused) {
                        System.out.println("CONTROL refused");
                    }
                    return null;
                }
            }, null, new RuntimePermission("jgdms.test.other"));

            final PreferredProxyCodebaseProvider.VerifiedCodebase verified =
                    PreferredProxyCodebaseProvider.verifyCodebase(fixtures.registry(), codebase,
                            server.url("/app.jar"));
            PreferredClassLoader loader = AccessController.doPrivileged(
                    new PrivilegedExceptionAction<PreferredClassLoader>() {
                        @Override
                        public PreferredClassLoader run() {
                            return new PreferredClassLoader(codebase, Child.class.getClassLoader(), null, false,
                                    null, PreferredClassLoader.getLoaderAccessControlContext(codebase),
                                    null, verified.jarFiles);
                        }
                    });
            Class<?> marker = loader.loadClass("p.Marker");
            System.out.println(new StringBuilder(VerifiedCopyUnderSecurityManagerTest.LOADED)
                    .append(marker.getField("ORIGIN").get(null)).toString());
            URL resource = loader.getResource("p/Marker.class");
            if (resource.openStream().read() == 0xCA) {
                System.out.println("RESOURCE read");
            }
            for (PrivateJarCopy copy : verified.jarFiles.values()) {
                System.out.println(new StringBuilder("CLOSED ").append(copy.directory().getPath()).toString());
            }
            loader.close();
            PrivateJarCopy left = PrivateJarCopy.create(jar, "jgdms-lists-", false);
            System.out.println(new StringBuilder("LEFT ").append(left.directory().getPath()).toString());
            System.exit(0);
        }

        private static String location(Class<?> type) {
            return type.getProtectionDomain().getCodeSource().getLocation().toString();
        }
    }
}
