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
package au.net.zeus.jgdms.der.object;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * The decoder under a REAL installed {@link SecurityManager}, which is how JGDMS is deployed.
 * A class that fits its slot but whose code is denied {@code DeSerializationPermission("ATOMIC")}
 * must be refused, and refused before its static initialiser runs.
 *
 * <p>A manager cannot be removed from a DirtyChai JVM once installed, so each case runs
 * {@link UnderSecurityManagerChild} in a JVM of its own and reads what it prints.
 */
class DecodeUnderSecurityManagerTest {

    /** The child's {@code CASE} lines by case name, each as {@code outcome=... init=...}. */
    private static Map<String, String> runChild(String mode, int expectedLines) throws Exception {
        String java = System.getProperty("java.home") + File.separator + "bin" + File.separator + "java";
        String cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        ProcessBuilder pb = new ProcessBuilder(java, "-Djava.security.manager=allow",
                UnderSecurityManagerChild.class.getName(), mode);
        pb.environment().put("CLASSPATH", cp);
        pb.redirectErrorStream(true);
        Process p = pb.start();
        List<String> lines = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            for (String line = r.readLine(); line != null; line = r.readLine()) {
                lines.add(line);
            }
        }
        assertTrue(p.waitFor(120, TimeUnit.SECONDS), "the child JVM must finish");
        String all = String.join("\n", lines);
        System.out.println("child " + mode + ":\n" + all);
        assertEquals(0, p.exitValue(), all);
        assertTrue(lines.contains("DONE"), all);
        assertTrue(lines.contains("MANAGER installed=true mode=" + mode
                + " probesInitialisedBeforeDecode=false"), all);
        Map<String, String> cases = new LinkedHashMap<>();
        for (String line : lines) {
            // "CASE <name> <rest>" is keyed by the name, "CONTROL <name> <rest>" by "control:<name>".
            String prefix = line.startsWith("CASE ") ? "CASE " : line.startsWith("CONTROL ") ? "CONTROL " : null;
            if (prefix != null) {
                int sp = line.indexOf(' ', prefix.length());
                String key = line.substring(prefix.length(), sp);
                cases.put("CONTROL ".equals(prefix) ? "control:" + key : key, line.substring(sp + 1));
            }
        }
        assertEquals(expectedLines, cases.size(), all);
        return cases;
    }

    /** The child's output as one string, for assertion messages. */
    private static String show(Map<String, String> cases) {
        return cases.toString();
    }

    /** Each probe, initialised on purpose after its case, flips its flag: the flags can move. */
    private static void assertControlsFlip(Map<String, String> cases) {
        for (String name : new String[] {"arrayempty", "classvalue", "classarray", "resolve"}) {
            assertEquals("init=true", cases.get("control:" + name), show(cases));
        }
    }

    /**
     * The cases no permission governs: the same result in every mode, whatever is denied. A
     * class is loaded and named, and not initialised, so none of them can have its static
     * initialiser run by the peer that names it.
     */
    private static void assertNoPermissionCases(Map<String, String> cases) {
        String all = show(cases);
        // (c) an empty array of a class that fits the declared component type: no element is
        // constructed, so no ATOMIC check is asked for, and the component class is not initialised.
        assertEquals("outcome=ok:ProbArrayEmpty[] init=false", cases.get("arrayempty"), all);
        // (d) a java.lang.Class value, and a Class[] element, the receiver declared Class
        assertEquals("outcome=ok:Class init=false", cases.get("classvalue"), all);
        assertEquals("outcome=ok:Class[] init=false", cases.get("classarray"), all);
        // (f) interface names resolved for a proxy
        String resolve = cases.get("resolve");
        assertTrue(resolve.startsWith("outcome=ok:") && resolve.endsWith(" init=false"), all);
        assertControlsFlip(cases);
    }

    @Test
    void aClassDeniedThePermissionIsRefusedAndNotInitialised() throws Exception {
        Map<String, String> cases = runChild("deny", 14);
        String all = show(cases);
        assertEquals("outcome=security init=false", cases.get("nested"),
                "a nested record whose class is denied ATOMIC: " + all);
        assertEquals("outcome=security init=false", cases.get("stream"),
                "an object-stream record whose class is denied ATOMIC: " + all);
        assertEquals("outcome=security init=false", cases.get("enum"),
                "a named enum whose class is denied ATOMIC: " + all);
        assertEquals("outcome=security init=false", cases.get("top"),
                "a top-level class that fits its slot and is denied ATOMIC: " + all);
        assertEquals("outcome=security init=false", cases.get("marshal"),
                "a MarshalledInstance root that fits and is denied ATOMIC: " + all);
        assertEquals("outcome=security init=false", cases.get("arrayelem"),
                "an array element whose class fits the component type and is denied ATOMIC: " + all);
        assertNoPermissionCases(cases);
    }

    /** Control: the same bytes and the same manager, with the permission granted. */
    @Test
    void controlTheSameClassesGrantedThePermissionAreDecoded() throws Exception {
        Map<String, String> cases = runChild("grant", 16);
        String all = show(cases);
        assertEquals("outcome=ok:ProbNN init=true", cases.get("nested"), all);
        assertEquals("outcome=ok:ProbSS init=true", cases.get("stream"), all);
        // Admitting a named enum class does not initialise it; resolving a constant does.
        assertEquals("outcome=ok:Class init=false", cases.get("enum"), all);
        assertEquals("outcome=ok:ProbTop init=true", cases.get("top"), all);
        assertEquals("outcome=ok:ProbMarshal init=true", cases.get("marshal"), all);
        assertEquals("outcome=ok:ProbAE[] init=true", cases.get("arrayelem"), all);
        assertProxyDecoded(cases, "proxy");
        assertProxyDecoded(cases, "proxynested");
        assertNoPermissionCases(cases);
    }

    /** A decoded proxy: its handler was constructed, and its interface was loaded and not initialised. */
    private static void assertProxyDecoded(Map<String, String> cases, String name) {
        String line = cases.get(name);
        assertTrue(line.startsWith("outcome=ok:$Proxy") && line.endsWith(" init=true iface=false"),
                name + ": " + show(cases));
    }

    /**
     * The PROXY permission is checked against the interfaces' domains, before the proxy class is
     * defined and so before the handler is constructed: neither the interface nor the handler
     * class is initialised. ATOMIC is granted, so only PROXY refuses.
     */
    @Test
    void aProxyDeniedThePermissionIsRefusedBeforeInterfaceOrHandlerIsInitialised() throws Exception {
        Map<String, String> cases = runChild("denyproxy", 10);
        String all = show(cases);
        assertEquals("outcome=security init=false iface=false", cases.get("proxy"),
                "an object-stream proxy whose interface is denied PROXY: " + all);
        assertEquals("outcome=security init=false iface=false", cases.get("proxynested"),
                "a proxy nested in a record whose interface is denied PROXY: " + all);
        assertNoPermissionCases(cases);
    }
}
