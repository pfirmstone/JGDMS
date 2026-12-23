/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package au.net.zeus.jgdms.der.object;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An {@code @AtomicSerial} event source arriving through the {@code Any} form is subject to
 * {@code DeSerializationPermission("ATOMIC")} like a typed field (design memo §4.3, fence (b)):
 * a source whose class is not permitted is refused on decode, before it is constructed. The
 * decoding is done by {@link AnySourcePermissionProbe} in a JVM of its own; the {@code GRANT}
 * run shows that the refusal comes from the permission and nothing else.
 */
class AnySourcePermissionTest {

    @TempDir
    Path temp;

    private List<String> probe(String mode) throws Exception {
        Path out = temp.resolve(mode);
        Process process = new ProcessBuilder(
                new File(System.getProperty("java.home"), "bin/java").getPath(),
                "-Djava.security.manager=allow",
                "-cp", System.getProperty("java.class.path"),
                AnySourcePermissionProbe.class.getName(), mode)
                .redirectErrorStream(true)
                .redirectOutput(out.toFile())
                .start();
        try {
            assertTrue(process.waitFor(120, TimeUnit.SECONDS), "probe did not end");
        } finally {
            process.destroyForcibly();
        }
        List<String> lines = Files.readAllLines(out, StandardCharsets.UTF_8);
        assertEquals(0, process.exitValue(), () -> String.join("\n", lines));
        Assumptions.assumeFalse(lines.contains("UNSUPPORTED"),
                "no security manager can be installed on this JVM");
        return lines.stream().filter(l -> l.contains(" constructed=")).toList();
    }

    @Test
    void permittedSourceIsDecoded() throws Exception {
        assertEquals(List.of("RemoteEvent DECODED constructed=1",
                "EventRegistration DECODED constructed=1"), probe("GRANT"));
    }

    @Test
    void sourceThatIsNotPermittedIsRefusedBeforeConstruction() throws Exception {
        assertEquals(List.of("RemoteEvent REFUSED constructed=0",
                "EventRegistration REFUSED constructed=0"), probe("DENY"));
    }
}
