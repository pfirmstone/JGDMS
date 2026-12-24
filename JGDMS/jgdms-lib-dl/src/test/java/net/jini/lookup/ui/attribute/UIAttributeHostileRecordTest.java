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
package net.jini.lookup.ui.attribute;

import java.io.IOException;
import java.io.InvalidObjectException;
import java.lang.reflect.Field;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import net.jini.core.constraint.InvocationConstraints;
import net.jini.core.constraint.MarshallingFormat;
import net.jini.io.MarshalledInstance;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * A sender chooses the bytes the {@code (GetArg)} constructors of these
 * {@code @AtomicSerial} classes read, so each must refuse, as an
 * {@code InvalidObjectException}, what its public constructor refuses. Each
 * forged record is what the production encoder writes for an object whose
 * private field was set by reflection; a record declaring another wire type for
 * the field is not built here. Runtime tier: fast.
 */
public class UIAttributeHostileRecordTest {

    private static final ClassLoader CL = UIAttributeHostileRecordTest.class.getClassLoader();

    private static MarshalledInstance der(Object o) throws IOException {
        return new MarshalledInstance(o, Collections.EMPTY_SET,
                new InvocationConstraints(MarshallingFormat.ATOMIC_DER, null));
    }

    private static <T> T forged(T victim, String field, Object value) throws Exception {
        Field f = victim.getClass().getDeclaredField(field);
        f.setAccessible(true);
        f.set(victim, value);
        return victim;
    }

    private static void refusedOnRead(String what, Object forged) throws Exception {
        MarshalledInstance stored = der(forged);
        try {
            Object back = stored.get(CL, false, null, null);
            fail(what + ": the forged record was built as " + back);
        } catch (InvalidObjectException expected) {
        } catch (RuntimeException e) {
            throw new AssertionError(what + ": an unchecked " + e.getClass().getName()
                    + " left the decode", e);
        }
    }

    private static Set<Object> setOf(Object... elements) {
        Set<Object> set = new HashSet<>();
        Collections.addAll(set, elements);
        return set;
    }

    /** Control: valid values travel, and come back unmodifiable. */
    @Test
    public void validValuesTravelAndComeBackUnmodifiable() throws Exception {
        UIFactoryTypes types = (UIFactoryTypes) der(
                new UIFactoryTypes(setOf("x.FrameFactory", "y.PanelFactory")))
                .get(CL, false, null, null);
        assertEquals(setOf("x.FrameFactory", "y.PanelFactory"), types.getTypeNames());
        assertThrows(UnsupportedOperationException.class, () -> types.getTypeNames().add("z"));
        Iterator<?> it = types.iterator();
        it.next();
        assertThrows(RuntimeException.class, it::remove);

        Map<String, String> packages = new HashMap<>();
        packages.put("x", "1.2");
        RequiredPackages required = (RequiredPackages) der(new RequiredPackages(packages))
                .get(CL, false, null, null);
        assertEquals(packages, required.getRequiredPackages());
        assertThrows(UnsupportedOperationException.class,
                () -> required.getRequiredPackages().put("y", "2"));

        assertNotNull(der(new AccessibleUI()).get(CL, false, null, null));
        Locales none = (Locales) der(new Locales(Collections.emptySet()))
                .get(CL, false, null, null);
        assertTrue(none.getLocales().isEmpty());
    }

    @Test
    public void forgedUIFactoryTypesAreRefused() throws Exception {
        refusedOnRead("UIFactoryTypes null set",
                forged(new UIFactoryTypes(setOf("x")), "typeNames", null));
        refusedOnRead("UIFactoryTypes Integer element",
                forged(new UIFactoryTypes(setOf("x")), "typeNames", setOf("x", 7)));
        refusedOnRead("UIFactoryTypes null element",
                forged(new UIFactoryTypes(setOf("x")), "typeNames", setOf("x", null)));
        refusedOnRead("UIFactoryTypes object element",
                forged(new UIFactoryTypes(setOf("x")), "typeNames",
                        setOf(new UIFactoryTypes(setOf("y")))));
    }

    @Test
    public void forgedRequiredPackagesAreRefused() throws Exception {
        Map<String, String> one = Collections.singletonMap("x", "1");
        refusedOnRead("RequiredPackages null map",
                forged(new RequiredPackages(one), "requiredPackages", null));
        Map<Object, Object> badKey = new HashMap<>();
        badKey.put(7, "1");
        refusedOnRead("RequiredPackages Integer key",
                forged(new RequiredPackages(one), "requiredPackages", badKey));
        Map<Object, Object> badValue = new HashMap<>();
        badValue.put("x", 7);
        refusedOnRead("RequiredPackages Integer value",
                forged(new RequiredPackages(one), "requiredPackages", badValue));
        Map<Object, Object> nullValue = new HashMap<>();
        nullValue.put("x", null);
        refusedOnRead("RequiredPackages null value",
                forged(new RequiredPackages(one), "requiredPackages", nullValue));
    }

    @Test
    public void forgedLocalesAreRefused() throws Exception {
        refusedOnRead("Locales null set",
                forged(new Locales(Collections.emptySet()), "supportedLocales", null));
        refusedOnRead("Locales String element",
                forged(new Locales(Collections.emptySet()), "supportedLocales", setOf("en")));
    }
}
