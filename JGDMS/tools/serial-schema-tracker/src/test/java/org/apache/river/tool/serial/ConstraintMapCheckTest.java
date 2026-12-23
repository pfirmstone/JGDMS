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
package org.apache.river.tool.serial;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.rmi.Remote;
import java.rmi.RemoteException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** The verdicts of {@link ConstraintMapCheck} on small fixture proxies. */
public class ConstraintMapCheckTest {

    public interface Server extends Remote {
        void a() throws RemoteException;

        void b() throws RemoteException;
    }

    static Method[] map(String... names) {
        Method[] map = new Method[names.length * 2];
        try {
            for (int i = 0; i < names.length; i++) {
                map[2 * i] = map[2 * i + 1] = Server.class.getMethod(names[i]);
            }
        } catch (NoSuchMethodException e) {
            throw new AssertionError(e);
        }
        return map;
    }

    static class Calls {
        Server server;

        void a() throws RemoteException {
            server.a();
        }

        void b() throws RemoteException {
            server.b();
        }
    }

    static class Complete extends Calls {
        static final Method[] MAP = map("a", "b");
    }

    static class Missing extends Calls {
        static final Method[] MAP = map("a");
    }

    /** Makes its second call through a class it creates, as a lease map does. */
    static class Batch {
        Server server;

        void run() throws RemoteException {
            server.b();
        }
    }

    static class Batching {
        Server server;

        void single() throws RemoteException {
            server.a();
        }

        Object batch() {
            return new Batch();
        }
    }

    static class UnmappedBatch extends Batching {
        static final Method[] MAP = map("a");
    }

    /** Overrides the method that would have created the batch, so b() is dead. */
    static class NoBatch extends Batching {
        static final Method[] MAP = map("a");

        @Override
        Object batch() {
            return null;
        }
    }

    /** Still reaches the overridden method, so b() is live. */
    static class SuperBatch extends Batching {
        static final Method[] MAP = map("a");

        @Override
        Object batch() {
            return super.batch();
        }
    }

    static class Reference {
        static final Method[] MAP = map("a");
        Server server;

        interface Action {
            void run() throws RemoteException;
        }

        Action a() {
            return server::a;
        }

        Action b() {
            return server::b;
        }
    }

    static class Silent {
        static final Method[] MAP = map("a");
        Server server;
    }

    /** A map with no stub field anywhere to check it against. */
    static class Orphan {
        static final Method[] MAP = map("a");
    }

    /** Builds another instance of its own base only to validate, as a decode check does. */
    static class Validating extends Batching {
        static final Method[] MAP = map("a");

        @Override
        Object batch() {
            return null;
        }

        static Batching validator() {
            return new Batching() {
            };
        }
    }

    public interface Other {
        void b();
    }

    /** Names b() on another interface; constraints are matched by signature. */
    static class Elsewhere extends Calls {
        static final Method[] MAP = elsewhere();

        private static Method[] elsewhere() {
            try {
                Method a = Server.class.getMethod("a");
                Method b = Other.class.getMethod("b");
                return new Method[] {a, a, b, b};
            } catch (NoSuchMethodException e) {
                throw new AssertionError(e);
            }
        }
    }

    private static List<String> failures(Class<?>... fixtures) throws IOException {
        List<byte[]> bytes = new ArrayList<byte[]>();
        for (Class<?> c : fixtures) {
            String name = c.getName();
            name = name.substring(name.lastIndexOf('.') + 1);
            try (InputStream in = c.getResourceAsStream(
                    new StringBuilder(name).append(".class").toString())) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                for (int n = in.read(buffer); n > 0; n = in.read(buffer)) {
                    out.write(buffer, 0, n);
                }
                bytes.add(out.toByteArray());
            }
        }
        return ConstraintMapCheck.check(bytes, ConstraintMapCheckTest.class.getClassLoader())
                .failures;
    }

    private static String unmapped(Class<?> proxy, String calls) {
        return new StringBuilder(proxy.getName())
                .append(" calls server methods that no method map names: ")
                .append(calls).toString();
    }

    @Test
    public void acceptsACompleteMap() throws IOException {
        assertEquals(Collections.emptyList(), failures(Complete.class, Calls.class));
    }

    @Test
    public void reportsAnUnmappedCall() throws IOException {
        assertEquals(Arrays.asList(unmapped(Missing.class, "[b()]")),
                failures(Missing.class, Calls.class));
    }

    @Test
    public void followsAClassTheProxyCreates() throws IOException {
        assertEquals(Arrays.asList(unmapped(UnmappedBatch.class, "[b()]")),
                failures(UnmappedBatch.class, Batching.class, Batch.class));
        assertEquals(Arrays.asList(unmapped(SuperBatch.class, "[b()]")),
                failures(SuperBatch.class, Batching.class, Batch.class));
    }

    @Test
    public void ignoresAnOverriddenMethod() throws IOException {
        assertEquals(Collections.emptyList(),
                failures(NoBatch.class, Batching.class, Batch.class));
    }

    @Test
    public void ignoresAValidatorOfItsOwnBase() throws IOException {
        Class<?> anonymous = Validating.validator().getClass();
        assertEquals(Collections.emptyList(),
                failures(Validating.class, anonymous, Batching.class, Batch.class));
    }

    @Test
    public void matchesAMappedMethodBySignature() throws IOException {
        assertEquals(Collections.emptyList(), failures(Elsewhere.class, Calls.class));
    }

    @Test
    public void seesMethodReferences() throws IOException {
        assertEquals(Arrays.asList(unmapped(Reference.class, "[b()]")),
                failures(Reference.class));
    }

    @Test
    public void failsWhenItWouldPassBySeeingNothing() throws IOException {
        assertEquals(Arrays.asList(
                "no constrainable proxy found: nothing was checked"),
                failures());
        assertEquals(Arrays.asList(new StringBuilder(Silent.class.getName())
                .append(" has a method map and no server call was found").toString()),
                failures(Silent.class));
        assertEquals(Arrays.asList(new StringBuilder("method map ")
                .append(Orphan.class.getName())
                .append(".MAP belongs to no proxy this check can see").toString()),
                failures(Orphan.class, Complete.class, Calls.class));
    }
}
