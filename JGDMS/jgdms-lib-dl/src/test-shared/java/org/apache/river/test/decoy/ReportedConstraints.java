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
package org.apache.river.test.decoy;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import net.jini.constraint.BasicMethodConstraints;
import net.jini.core.constraint.Integrity;
import net.jini.core.constraint.InvocationConstraints;
import net.jini.core.constraint.MarshallingFormat;
import net.jini.core.constraint.MethodConstraints;
import net.jini.core.constraint.RemoteMethodControl;
import net.jini.io.MarshalledInstance;
import org.apache.river.api.io.AtomicMarshalledInstance;

/**
 * A constrainable proxy that has been through a codec must report, for every method it maps, what
 * its server stub carries: that is what a call goes out under. Its serialized constraints are the
 * peer's claim.
 */
public final class ReportedConstraints {

    private ReportedConstraints() { }

    /**
     * Two streams over DER and over JOSS: a proxy the client constrained, and one whose stub
     * carries empty constraints while the serialized field claims integrity. The second is the one
     * a check that reports the field instead of the stub fails.
     *
     * @param proxy            a constrainable proxy
     * @param stubField        the field holding the server stub
     * @param constraintsField the proxy's serialized client constraints
     * @param mapName          the static map of client and server method pairs
     */
    public static void assertTheStubsAreReported(Object proxy, String stubField,
            String constraintsField, String mapName) throws Exception {
        MethodConstraints integrity = new BasicMethodConstraints(
                new InvocationConstraints(Integrity.YES, null));
        Object constrained = ((RemoteMethodControl) proxy).setConstraints(integrity);
        Object inflated = ((RemoteMethodControl) proxy).setConstraints(
                new BasicMethodConstraints(InvocationConstraints.EMPTY));
        field(inflated.getClass(), constraintsField).set(inflated, integrity);
        for (Object sent : new Object[] { constrained, inflated }) {
            for (boolean der : new boolean[] { true, false }) {
                MarshalledInstance wire = der
                        ? new MarshalledInstance(sent, Collections.emptyList(),
                                new InvocationConstraints(MarshallingFormat.ATOMIC_DER, null))
                        : new AtomicMarshalledInstance(sent);
                compare(new StringBuilder(sent.getClass().getSimpleName())
                                .append(sent == inflated ? " inflated field" : " constrained")
                                .append(der ? " DER " : " JOSS ").toString(),
                        wire.get(false), stubField, mapName);
            }
        }
    }

    private static void compare(String label, Object got, String stubField, String mapName)
            throws Exception {
        Method[] map = (Method[]) field(got.getClass(), mapName).get(null);
        MethodConstraints reported = ((RemoteMethodControl) got).getConstraints();
        MethodConstraints carried =
                ((RemoteMethodControl) field(got.getClass(), stubField).get(got)).getConstraints();
        for (int i = 0; i < map.length; i += 2) {
            InvocationConstraints held = of(carried, map[i + 1]);
            InvocationConstraints claimed = of(reported, map[i]);
            if (!held.equals(claimed)) {
                throw new AssertionError(new StringBuilder(label).append(map[i].getName())
                        .append(": reports ").append(claimed).append(", stub carries ").append(held)
                        .toString());
            }
        }
    }

    private static InvocationConstraints of(MethodConstraints c, Method method) {
        return c == null ? InvocationConstraints.EMPTY : c.getConstraints(method);
    }

    /** The named field, declared by the class or an ancestor. */
    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ancestor) {
                // declared further up
            }
        }
        throw new NoSuchFieldException(name);
    }
}
