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
package au.net.zeus.jgdms.vr;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Assume;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * CL-ATOMICDER-0019: {@code deploy/config/host3-registry.config} set a key,
 * {@code quorumThreshold}, that nothing reads, so the deployed registry ran with
 * the default quorum of 1 whatever {@code JGDMS_VR_QUORUM} said.  The registry
 * reads {@code quorumMinimum} ({@code ActivatableVerdictRegistryImpl}).
 *
 * <p>This reads the file as text, not through {@code ConfigurationFile}: measured
 * on this branch, {@code ConfigurationFile} cannot parse the shipped file at all
 * (line 29, the chained call {@code System.getenv().getOrDefault}), so the file
 * is not loaded by that parser; which parser the deployment uses is not settled
 * here.  Runtime tier: fast.  Skipped when the module is built outside the
 * repository checkout, where {@code deploy/} does not exist.
 */
public class DeployConfigQuorumTest {

    private static File findDeployConfig() {
        for (File dir = new File(System.getProperty("user.dir")).getAbsoluteFile();
                dir != null; dir = dir.getParentFile()) {
            File candidate = new File(dir, "deploy/config/host3-registry.config");
            if (candidate.isFile()) {
                return candidate;
            }
        }
        return null;
    }

    /** The configuration text outside comments. */
    private static String code() throws Exception {
        File file = findDeployConfig();
        Assume.assumeNotNull("needs the repository's deploy/ directory", file);
        String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        return text.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("(?m)//.*$", "");
    }

    /** The registry reads quorumMinimum; the file must set that key. */
    @Test
    public void theShippedConfigAssignsQuorumMinimum() throws Exception {
        Matcher m = Pattern.compile("(?m)^\\s*quorumMinimum\\s*=").matcher(code());
        assertTrue("host3-registry.config must assign quorumMinimum, the key "
                + "ActivatableVerdictRegistryImpl reads", m.find());
    }

    /** quorumThreshold is read by nothing: setting it silently leaves the quorum at 1. */
    @Test
    public void theShippedConfigDoesNotAssignAKeyNothingReads() throws Exception {
        Matcher m = Pattern.compile("(?m)^\\s*quorumThreshold\\s*=").matcher(code());
        assertFalse("quorumThreshold is read by nothing", m.find());
    }
}
