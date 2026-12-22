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

package net.jini.security;

import java.security.Permission;
import java.security.Policy;
import java.security.ProtectionDomain;
import org.apache.river.api.security.ForkedJvm;
import org.junit.Test;

import static org.junit.Assert.assertTrue;

/**
 * Marking a class loader verified is what lets {@code Security.grant} treat its
 * code as verified, so it needs {@code RuntimePermission("markVerifiedProxyClassLoader")}
 * (Fable F7).  A test that never installs a SecurityManager cannot see that
 * check: removing it left every test green (mutant, Fable review 2026-12-14).
 * The cases run in forked JVMs, since DirtyChai cannot uninstall a SecurityManager.
 *
 * <p>Runtime tier: fast (two JVM starts).
 */
public class SecurityMarkVerifiedProxyLoaderTest {

    /** Without the permission the caller is refused. */
    @Test
    public void markingWithoutThePermissionIsRefused() throws Exception {
        String output = ForkedJvm.run(Child.class.getName(), "deny");
        assertTrue(output, output.contains("OK refused"));
    }

    /** The control: with the permission granted the same call succeeds, so the refusal above is the check's. */
    @Test
    public void markingWithThePermissionIsAllowed() throws Exception {
        String output = ForkedJvm.run(Child.class.getName(), "allow");
        assertTrue(output, output.contains("OK allowed"));
    }

    /**
     * A class with no class loader was marked by nobody, so it is not verified
     * code (Fable r4 M22: letting it through left every test green).  No
     * SecurityManager: the refusal is not a permission check.
     */
    @Test
    public void aClassWithNoClassLoaderIsNotVerifiedCode() throws Exception {
        Policy original = Policy.getPolicy();
        try {
            Policy.setPolicy(new net.jini.security.policy.DynamicPolicyProvider(new Policy() { }));
            Security.grant(String.class,
                    new java.security.CodeSource[]{ new java.security.CodeSource(
                            new java.net.URL("http://localhost/a.jar"), (java.security.cert.Certificate[]) null) },
                    null, new Permission[]{ new RuntimePermission("codebase-test") });
            org.junit.Assert.fail("a class with no loader was granted as verified code");
        } catch (IllegalStateException refused) {
            assertTrue(refused.getMessage(), refused.getMessage().contains("not verified"));
        } finally {
            Policy.setPolicy(original);
        }
    }

    /** Installs a SecurityManager whose Policy grants all but, in "deny" mode, the one permission. */
    public static final class Child {
        public static void main(String[] args) {
            final boolean deny = "deny".equals(args[0]);
            Policy.setPolicy(new Policy() {
                @Override
                public boolean implies(ProtectionDomain domain, Permission permission) {
                    return !(deny && permission instanceof RuntimePermission
                            && "markVerifiedProxyClassLoader".equals(permission.getName()));
                }
            });
            System.setSecurityManager(new SecurityManager());
            try {
                Security.markVerifiedProxyClassLoader(new ClassLoader() { });
            } catch (SecurityException e) {
                System.out.println(deny ? "OK refused" : "FAIL refused although allowed");
                System.exit(deny ? 0 : 1);
            }
            System.out.println(deny ? "FAIL the call was not refused" : "OK allowed");
            System.exit(deny ? 1 : 0);
        }
    }
}
