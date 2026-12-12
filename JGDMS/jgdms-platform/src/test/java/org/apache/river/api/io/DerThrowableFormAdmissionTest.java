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

package org.apache.river.api.io;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.InvalidObjectException;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.security.Permission;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Before;
import org.junit.Test;

/**
 * {@link DerThrowableForm#toThrowable} resolves and checks the class of every node of a carried
 * fault before it constructs any, and asks the {@code DeSerializationPermission("ATOMIC")} gate
 * of those classes first. Each refusal is proved by a constructor flag that stays unset, and
 * each has a control in which the same tree is built and the flag is set.
 */
public class DerThrowableFormAdmissionTest {

    /** A throwable whose public {@code (String, Throwable)} constructor records that it ran. */
    public static final class FlaggedException extends Exception {
        static final AtomicBoolean CONSTRUCTED = new AtomicBoolean(false);

        public FlaggedException(String message, Throwable cause) {
            super(message, cause);
            CONSTRUCTED.set(true);
        }
    }

    @Before
    public void reset() {
        FlaggedException.CONSTRUCTED.set(false);
    }

    /** Reflectively invokes the private canonical constructor of {@code DerThrowableForm}. */
    private static DerThrowableForm node(String className, String message, Object stack,
            DerThrowableForm[] suppressed, DerThrowableForm cause) throws Exception {
        Class<?> stes = StackTraceElementSerializer.class;
        Constructor<DerThrowableForm> c = DerThrowableForm.class.getDeclaredConstructor(
                String.class, String.class, Array.newInstance(stes, 0).getClass(),
                DerThrowableForm[].class, DerThrowableForm.class);
        c.setAccessible(true);
        return c.newInstance(className, message,
                stack != null ? stack : Array.newInstance(stes, 0), suppressed, cause);
    }

    private static Object stackOf(DerThrowableForm f) throws Exception {
        Field stack = DerThrowableForm.class.getDeclaredField("stack");
        stack.setAccessible(true);
        return stack.get(f);
    }

    /**
     * A capture of {@code IllegalStateException("x", FlaggedException("y"))}, rebuilt so that the
     * root names {@link FlaggedException} and the cause names {@code causeClass}.
     */
    private static DerThrowableForm tree(String causeClass) throws Exception {
        DerThrowableForm captured = DerThrowableForm.capture(
                new IllegalStateException("x", new FlaggedException("y", null)));
        // capturing built a FlaggedException; the probe starts after it
        FlaggedException.CONSTRUCTED.set(false);
        DerThrowableForm cause = captured.cause();
        DerThrowableForm badCause = node(causeClass, cause.message(), stackOf(cause),
                cause.suppressed(), null);
        return node(FlaggedException.class.getName(), captured.message(), stackOf(captured),
                captured.suppressed(), badCause);
    }

    @Test
    public void aNodeThatIsNotAThrowableRefusesTheWholeTreeBeforeAnyNodeIsConstructed()
            throws Exception {
        DerThrowableForm hostile = tree("java.util.HashMap");
        try {
            hostile.toThrowable(DerThrowableFormAdmissionTest.class.getClassLoader());
            fail("a cause node naming java.util.HashMap must be refused");
        } catch (InvalidObjectException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("not a Throwable"));
            assertTrue(expected.getMessage(), expected.getMessage().contains("java.util.HashMap"));
        }
        assertFalse("the root's constructor must not have run: no node is built before every class is checked",
                FlaggedException.CONSTRUCTED.get());
    }

    @Test
    public void controlTheSameTreeWithAThrowableCauseIsBuilt() throws Exception {
        DerThrowableForm good = tree(FlaggedException.class.getName());
        Throwable built = good.toThrowable(DerThrowableFormAdmissionTest.class.getClassLoader());
        assertTrue("the control must construct the flagged node", FlaggedException.CONSTRUCTED.get());
        assertTrue(built instanceof FlaggedException);
        assertTrue(built.getCause() instanceof FlaggedException);
    }

    /** A flagged root whose one SUPPRESSED node names {@code suppressedClass}. */
    private static DerThrowableForm treeWithSuppressed(String suppressedClass) throws Exception {
        Object noStack = Array.newInstance(StackTraceElementSerializer.class, 0);
        DerThrowableForm suppressed = node(suppressedClass, "s", noStack, new DerThrowableForm[0], null);
        return node(FlaggedException.class.getName(), "root", noStack,
                new DerThrowableForm[] {suppressed}, null);
    }

    @Test
    public void aSuppressedNodeThatIsNotAThrowableRefusesTheWholeTreeBeforeAnyNodeIsConstructed()
            throws Exception {
        DerThrowableForm hostile = treeWithSuppressed("java.util.HashMap");
        try {
            hostile.toThrowable(DerThrowableFormAdmissionTest.class.getClassLoader());
            fail("a suppressed node naming java.util.HashMap must be refused");
        } catch (InvalidObjectException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("not a Throwable"));
            assertTrue(expected.getMessage(), expected.getMessage().contains("java.util.HashMap"));
        }
        assertFalse("the root's constructor must not have run: no node is built before every class is checked",
                FlaggedException.CONSTRUCTED.get());
    }

    @Test
    public void controlTheSameTreeWithAThrowableSuppressedNodeIsBuilt() throws Exception {
        DerThrowableForm good = treeWithSuppressed("java.lang.IllegalStateException");
        Throwable built = good.toThrowable(DerThrowableFormAdmissionTest.class.getClassLoader());
        assertTrue("the control must construct the flagged root", FlaggedException.CONSTRUCTED.get());
        assertEquals(1, built.getSuppressed().length);
        assertTrue(built.getSuppressed()[0] instanceof IllegalStateException);
    }

    /** A manager that refuses a permission named ATOMIC, and records what it was asked. */
    private static final class RefusingManager extends SecurityManager {
        final List<Permission> asked = new ArrayList<Permission>();

        @Override
        public void checkPermission(Permission perm) {
            // everything not routed through the context form is allowed
        }

        @Override
        public void checkPermission(Permission perm, Object context) {
            asked.add(perm);
            if ("ATOMIC".equals(perm.getName())) {
                throw new SecurityException("refused: " + perm);
            }
        }
    }

    @Test
    public void theAtomicPermissionIsAskedAndARefusalPropagates() {
        RefusingManager sm = new RefusingManager();
        try {
            DerThrowableForm.checkAtomicPermitted(
                    Collections.<Class<?>>singletonList(FlaggedException.class), sm);
            fail("a manager that refuses ATOMIC must make the check throw");
        } catch (SecurityException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("ATOMIC"));
        }
        assertEquals(1, sm.asked.size());
        assertTrue(sm.asked.get(0) instanceof DeSerializationPermission);
    }

    @Test
    public void withoutASecurityManagerTheCheckReturns() {
        DerThrowableForm.checkAtomicPermitted(
                Collections.<Class<?>>singletonList(FlaggedException.class), null);
    }

    @Test
    public void aManagerThatAllowsAtomicLetsTheCheckReturn() {
        SecurityManager allowing = new SecurityManager() {
            @Override
            public void checkPermission(Permission perm) {
            }

            @Override
            public void checkPermission(Permission perm, Object context) {
            }
        };
        DerThrowableForm.checkAtomicPermitted(
                Collections.<Class<?>>singletonList(FlaggedException.class), allowing);
    }
}
