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
package net.jini.jeri.uds;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

/**
 * Builds a socket path too long for the listener to stage beside, so it
 * binds in place: the second bind site.
 */
final class DeepSocketPath {

    /**
     * Length of the returned socket path.  The listener stages at
     * {@code <parent>/.uds-<hex>/s} and binds in place when that exceeds
     * {@code UdsServerEndpoint.MAX_STAGED_PATH_BYTES} (100).  The parent of a
     * 99-character {@code .../s.sock} is at least 92 characters, so the
     * staged path is at least 92 + 9 = 101 whatever the hex suffix.  At 95,
     * as before, staging was refused only when the random suffix had five
     * or more digits (all but 2^-24 of runs), so nothing showed which path
     * a test exercised.
     */
    private static final int LENGTH = 99;

    private DeepSocketPath() {
    }

    /**
     * Returns {@code base/x.../x.../s.sock}, 99 or 100 characters long,
     * creating the directories between.
     *
     * <p>Each directory is created {@code rwx------}.  The listener refuses a
     * group-writable parent without the sticky bit
     * ({@code UdsServerEndpoint.LE.validateParentDirectory}), and a plain
     * {@code createDirectory} takes its mode from the umask.  Measured
     * 2026-12-22 on Ubuntu, JGDMS trunk 154aab32e: under the user-private
     * group umask {@code 0002} the directories came out {@code rwxrwxr-x}
     * and both in-place bind tests failed; under {@code 0022} they passed.
     */
    static Path tooLongToStage(Path base) throws IOException {
        String leaf = "s.sock";
        Path d = base;
        while (d.resolve(leaf).toString().length() < LENGTH) {
            int room = LENGTH - d.resolve(leaf).toString().length() - 1;
            d = d.resolve("x".repeat(Math.max(1, Math.min(room, 20))));
            Files.createDirectory(d, PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString("rwx------")));
        }
        return d.resolve(leaf);
    }
}
