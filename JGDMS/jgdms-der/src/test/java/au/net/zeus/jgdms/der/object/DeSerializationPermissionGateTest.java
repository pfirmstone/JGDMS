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

import au.net.zeus.jgdms.der.DerReader;
import au.net.zeus.jgdms.der.DerWriter;
import au.net.zeus.jgdms.der.getarg.ResolutionContext;
import au.net.zeus.jgdms.der.object.fixtures.Bar;
import au.net.zeus.jgdms.der.object.fixtures.InitProbe;
import au.net.zeus.jgdms.der.object.fixtures.InitRecorder;
import au.net.zeus.jgdms.der.object.fixtures.LeafOverPlainBase;
import au.net.zeus.jgdms.der.object.fixtures.NestedValue;
import au.net.zeus.jgdms.der.object.fixtures.PlainBase;
import au.net.zeus.jgdms.der.schema.AtomicSerialFieldDef;
import au.net.zeus.jgdms.der.schema.AtomicSerialSchemaRecord;
import org.apache.river.api.io.DeSerializationPermission;
import org.junit.jupiter.api.Test;

import java.security.Permission;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for the {@code DeSerializationPermission("ATOMIC")} gate added to
 * {@link ObjectCodec} (STD-008): before an {@code @AtomicSerial (GetArg)}
 * constructor runs, the classes being decoded must hold the permission.
 *
 * <p>These unit tests drive the package-private
 * {@link ObjectCodec#checkAtomicDeSerializationPermitted(java.util.Collection, SecurityManager)}
 * seam with a manager passed in directly (no process-wide install). Coverage with a
 * REAL installed {@link SecurityManager} belongs in the qa / jtreg integration suites:
 * a shared unit-test JVM cannot safely install one (DirtyChai forbids uninstalling a
 * SecurityManager once set, so it would leak into sibling tests).
 */
@SuppressWarnings("removal") // SecurityManager is deprecated for removal but is the gate's mechanism
class DeSerializationPermissionGateTest {

    /** A SecurityManager that denies only DeSerializationPermission("ATOMIC"). */
    private static final class DenyAtomicSM extends SecurityManager {
        volatile boolean sawAtomicCheck = false;

        private boolean isAtomic(Permission p) {
            return p instanceof DeSerializationPermission && "ATOMIC".equals(p.getName());
        }

        @Override
        public void checkPermission(Permission perm) {
            if (isAtomic(perm)) {
                throw new SecurityException("test: ATOMIC de-serialization denied");
            }
            // everything else is allowed
        }

        @Override
        public void checkPermission(Permission perm, Object context) {
            if (isAtomic(perm)) {
                sawAtomicCheck = true;
                throw new SecurityException("test: ATOMIC de-serialization denied");
            }
        }
    }

    /** A SecurityManager that permits everything but records the ATOMIC check. */
    private static final class PermitAllSM extends SecurityManager {
        volatile boolean sawAtomicCheck = false;

        @Override
        public void checkPermission(Permission perm) {
            // allow all
        }

        @Override
        public void checkPermission(Permission perm, Object context) {
            if (perm instanceof DeSerializationPermission && "ATOMIC".equals(perm.getName())) {
                sawAtomicCheck = true;
            }
            // allow all
        }
    }

    @Test
    void nullSecurityManager_isNoOp() {
        assertDoesNotThrow(() ->
                ObjectCodec.checkAtomicDeSerializationPermitted(
                        List.of(NestedValue.class), null));
    }

    @Test
    void denyingManager_throwsSecurityException() {
        DenyAtomicSM sm = new DenyAtomicSM();
        assertThrows(SecurityException.class, () ->
                ObjectCodec.checkAtomicDeSerializationPermitted(
                        List.of(NestedValue.class), sm));
        assertTrue(sm.sawAtomicCheck, "the gate must check ATOMIC against the class domains");
    }

    @Test
    void permittingManager_passesAndChecksAtomic() {
        PermitAllSM sm = new PermitAllSM();
        assertDoesNotThrow(() ->
                ObjectCodec.checkAtomicDeSerializationPermitted(
                        List.of(NestedValue.class), sm));
        assertTrue(sm.sawAtomicCheck,
                "even when permitted, the gate must actually perform the ATOMIC check");
    }

    /**
     * A class the gate refuses must not be initialised by the decoder. The receiver's
     * parameters come from the static {@code serialForm()}, and calling it runs the class's
     * static initialiser, so the gate has to come first. The second half is the control: with
     * the permission granted the same call does initialise the class, which shows the first
     * half could have seen it.
     */
    @Test
    void refusedClassIsNotInitialised() throws Exception {
        List<AtomicSerialSchemaRecord> records = List.of(new AtomicSerialSchemaRecord(
                InitRecorder.class.getName(),
                List.of(new AtomicSerialFieldDef("extra", "@AtomicSerial"))));
        byte[] emptySeq = DerWriter.writeSequence(List.of());
        byte[] wire = DerWriter.writeSequence(List.of(DerWriter.writeSequence(List.of(emptySeq))));

        assertFalse(InitProbe.initRecorderInitialised,
                "precondition: nothing has initialised InitRecorder yet");
        assertThrows(SecurityException.class, () -> ObjectCodec.buildStores(
                records, new DerReader(wire).readSequence(), InitRecorder.class,
                ResolutionContext.NONE, new DenyAtomicSM()));
        assertFalse(InitProbe.initRecorderInitialised,
                "a class refused by the ATOMIC gate must not have its static initialiser run");

        ObjectCodec.buildStores(records, new DerReader(wire).readSequence(),
                InitRecorder.class, ResolutionContext.NONE, new PermitAllSM());
        assertTrue(InitProbe.initRecorderInitialised,
                "control: once permitted, reading the class's serial form initialises it");
    }

    /**
     * The gate a caller runs before reading a class's local schema covers the class and its
     * {@code @AtomicSerial} superclasses, and asks nothing about a class that has none (it
     * has no serial form to read).
     */
    @Test
    void gateBeforeLocalSchema_asksAboutAnnotatedClassesOnly() {
        DenyAtomicSM deny = new DenyAtomicSM();
        assertThrows(SecurityException.class, () ->
                ObjectCodec.checkPermittedBeforeLocalSchema(LeafOverPlainBase.class, deny));
        assertTrue(deny.sawAtomicCheck);

        // Bar is not annotated; its superclass Foo is, and Foo's serialForm() is what a
        // chain generation for Bar reads.
        DenyAtomicSM viaSuperclass = new DenyAtomicSM();
        assertThrows(SecurityException.class, () ->
                ObjectCodec.checkPermittedBeforeLocalSchema(Bar.class, viaSuperclass));
        assertTrue(viaSuperclass.sawAtomicCheck);

        DenyAtomicSM unasked = new DenyAtomicSM();
        assertDoesNotThrow(() ->
                ObjectCodec.checkPermittedBeforeLocalSchema(PlainBase.class, unasked));
        assertFalse(unasked.sawAtomicCheck, "a class with no @AtomicSerial class in its chain is not asked about");

        assertDoesNotThrow(() ->
                ObjectCodec.checkPermittedBeforeLocalSchema(LeafOverPlainBase.class, null));
    }

    /** The gate for an enum class a peer named asks ATOMIC about that class's domain. */
    @Test
    void gateForANamedEnum_asksAtomic() {
        DenyAtomicSM deny = new DenyAtomicSM();
        assertThrows(SecurityException.class, () ->
                ObjectCodec.checkNamedEnumPermitted(java.util.concurrent.TimeUnit.class, deny));
        assertTrue(deny.sawAtomicCheck);
        assertDoesNotThrow(() ->
                ObjectCodec.checkNamedEnumPermitted(java.util.concurrent.TimeUnit.class, null));
    }

    // NOTE: the end-to-end test that installs a REAL process-wide SecurityManager lives in
    // the qa / jtreg integration suites, not here. On DirtyChai a SecurityManager cannot be
    // uninstalled once set (System.setSecurityManager(null) is refused), so installing one in
    // a shared unit-test JVM leaks the manager into sibling tests. The gate's behaviour under
    // a real manager is covered there; the seam tests above exercise the gate logic directly.
}
