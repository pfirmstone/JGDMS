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

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.Test;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * RL-JGDMS-0358: no {@code +} string concatenation in the Java files the
 * fail-closed branch modifies.  The ban is kept by a build check, not by
 * reviewer vigilance, so this test pins the leftovers that a review found in
 * the two class loaders (the sources are read, since {@code a + b} and a
 * {@code StringBuilder} compile to the same bytecode).
 *
 * <p>Runtime tier: fast.
 */
public class NoStringConcatenationGuardTest {

    /** The module directory: surefire's {@code basedir}, else the working directory. */
    private static File moduleDir() {
        String basedir = System.getProperty("basedir");
        return new File(basedir != null ? basedir : System.getProperty("user.dir"));
    }

    private static void assertNone(File file, String... forbidden) throws IOException {
        assertTrue(new StringBuilder("source not found: ").append(file).toString(), file.isFile());
        List<String> lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            String code = line.trim();
            if (code.startsWith("//") || code.startsWith("*") || code.startsWith("/*")) {
                continue;
            }
            for (String regex : forbidden) {
                if (Pattern.compile(regex).matcher(line).find()) {
                    fail(new StringBuilder(file.getName()).append(':').append(i + 1)
                            .append(" concatenates strings with '+': ").append(line.trim()).toString());
                }
            }
        }
    }

    /** RFC3986URLClassLoader: prefixName + name, prefix + name, decode(prefix) + name. */
    @Test
    public void rfc3986ClassLoaderHasNoStringPlus() throws Exception {
        File file = new File(moduleDir(),
                "../jgdms-platform/src/main/java/org/apache/river/api/net/RFC3986URLClassLoader.java");
        assertNone(file,
                "\\bprefixName \\+ name\\b",
                "\\bprefix \\+ name\\b",
                "\"UTF-8\"\\) \\+ name\\b");
    }

    /** PreferredClassLoader: {@code path += "-"}. */
    @Test
    public void preferredClassLoaderHasNoStringPlusEquals() throws Exception {
        File file = new File(moduleDir(),
                "src/main/java/net/jini/loader/pref/PreferredClassLoader.java");
        assertNone(file, "\\bpath \\+= ");
    }
}
