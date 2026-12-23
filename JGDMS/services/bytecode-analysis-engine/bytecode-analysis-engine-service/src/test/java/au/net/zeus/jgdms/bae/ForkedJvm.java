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

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

/**
 * Runs a {@code main} in a JVM of its own, with the test's class path and
 * {@code -Djava.security.manager=allow}.  DirtyChai refuses
 * {@code System.setSecurityManager(null)}, so a test that installs a
 * SecurityManager must not do it in the JVM that runs the other tests.
 */
final class ForkedJvm {

    private ForkedJvm() {
    }

    /**
     * Runs {@code mainClass} with {@code args}; fails the calling test unless
     * the child exits 0 within 120 s.
     *
     * @return the child's combined standard output and error
     */
    static String run(String mainClass, String... args) throws Exception {
        return runWithExtraClasspath(null, mainClass, args);
    }

    /**
     * As {@link #run}, with {@code extraClasspath} (a directory, or {@code null})
     * added to the child's class path: the child's application class loader, which
     * is the engine's, then finds classes the test generated.
     */
    static String runWithExtraClasspath(String extraClasspath, String mainClass, String... args)
            throws Exception {
        String classPath = extraClasspath == null ? System.getProperty("java.class.path")
                : new StringBuilder(System.getProperty("java.class.path")).append(File.pathSeparatorChar)
                        .append(extraClasspath).toString();
        String javaBin = new StringBuilder(System.getProperty("java.home"))
                .append(File.separator).append("bin").append(File.separator).append("java").toString();
        java.util.List<String> command = new java.util.ArrayList<String>();
        command.add(javaBin);
        command.add("-cp");
        command.add(classPath);
        command.add("-Djava.security.manager=allow");
        command.add(new StringBuilder("-Djava.io.tmpdir=").append(System.getProperty("java.io.tmpdir")).toString());
        command.add(mainClass);
        for (String arg : args) {
            command.add(arg);
        }
        ProcessBuilder pb = new ProcessBuilder(command);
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
}
