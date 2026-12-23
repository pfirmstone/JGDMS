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

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InvalidObjectException;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.jini.core.constraint.InvocationConstraints;
import net.jini.core.constraint.MarshallingFormat;
import net.jini.io.MarshalledInstance;
import org.apache.river.api.io.AtomicMarshalledInstance;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.AtomicSerial.PutArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;
import org.apache.river.api.io.MarshalDelegate;

/**
 * Writes, over both codecs, a stream our own writers never write: a subclass record with extra
 * fields named like fields a superclass declares. A check that reads such a name from the
 * subclass's own namespace is handed the peer's value, while the superclass constructor reads the
 * real one; measured on the proxies before 2026-12-23, which accepted a server stub that cannot be
 * constrained.
 * <p>
 * The package under test is loaded a second time, with a {@code MarshalDelegate} of the test's
 * that adds the fields when the leaf class is written. A {@code @Stateless} class has no record to
 * add to, so the second copy is defined without that annotation: a peer is not bound by it, and the
 * reading side keeps it. The reading side is the ordinary loader with
 * the ordinary delegate. A delegate has to be in the package it serves, so each package subclasses
 * this with an empty public class. The test class of the package supplies
 * {@code public static Case decoy(String row)}.
 */
public abstract class DecoyDelegate implements MarshalDelegate {

    /** An object to write and the fields its own class's record is to carry besides its own. */
    public static final class Case {
        final Object proxy;
        final Map<String, Object> values = new LinkedHashMap<String, Object>();
        final List<SerialForm> fields = new ArrayList<SerialForm>();

        public Case(Object proxy) {
            this.proxy = proxy;
        }

        public Case decoy(String name, Class<?> type, Object value) {
            fields.add(new SerialForm(name, type));
            values.put(name, value);
            return this;
        }
    }

    private static final String SERVICES =
            "META-INF/services/org.apache.river.api.io.MarshalDelegate";

    /* The case being written; the tests of one module run one at a time. */
    private static Case current;
    private static int written;

    @Override
    public Class<?>[] servedClasses() {
        return new Class<?>[] { current.proxy.getClass() };
    }

    @Override
    public SerialForm[] serialForm(Class<?> c) {
        List<SerialForm> all = new ArrayList<SerialForm>();
        if (declares(c, "serialForm")) {
            Collections.addAll(all, (SerialForm[]) call(c, "serialForm", new Class<?>[0]));
        }
        all.addAll(current.fields);
        return all.toArray(new SerialForm[all.size()]);
    }

    @Override
    public void serialize(Class<?> c, PutArg arg, Object o) throws IOException {
        for (Map.Entry<String, Object> e : current.values.entrySet()) {
            arg.put(e.getKey(), e.getValue());
        }
        written++;
        if (declares(c, "serialize", PutArg.class, c)) {
            call(c, "serialize", new Class<?>[] { PutArg.class, c }, arg, o);
        } else {
            arg.writeArgs();
        }
    }

    @Override
    public Object create(Class<?> c, AtomicSerial.GetArg arg) {
        throw new AssertionError("this delegate only writes");
    }

    private static boolean declares(Class<?> c, String name, Class<?>... types) {
        try {
            c.getDeclaredMethod(name, types);
            return true;
        } catch (NoSuchMethodException e) {
            return false;
        }
    }

    private static Object call(Class<?> c, String name, Class<?>[] types, Object... args) {
        try {
            Method m = c.getDeclaredMethod(name, types);
            m.setAccessible(true);
            return m.invoke(null, args);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    /**
     * Builds every row's hostile stream over DER and over JOSS and requires each to be refused
     * with an {@link InvalidObjectException} giving the row's reason. All rows are tried, and the
     * failure lists every one that was not.
     *
     * @param test     the test class of the package, supplying {@code decoy(String)}
     * @param delegate the package's subclass of this class
     * @param rows     pairs of row name and expected reason
     */
    public static void assertRefused(Class<?> test, Class<? extends DecoyDelegate> delegate,
            String[][] rows) throws Exception {
        StringBuilder wrong = new StringBuilder();
        for (String[] row : rows) {
            for (boolean der : new boolean[] { true, false }) {
                MarshalledInstance wire = write(der, test, delegate, row[0]);
                String outcome;
                try {
                    Object built = wire.get(false);
                    outcome = new StringBuilder("built ").append(built.getClass().getName()).toString();
                } catch (InvalidObjectException refused) {
                    outcome = reason(refused, row[1]);
                } catch (Exception other) {
                    outcome = other.toString();
                }
                if (outcome != null) {
                    wrong.append('\n').append(row[0]).append(der ? " DER: " : " JOSS: ").append(outcome);
                }
            }
        }
        if (wrong.length() > 0) throw new AssertionError(wrong.toString());
    }

    /** Null if the chain gives the reason, else what it gave. */
    private static String reason(Throwable refusal, String expected) {
        for (Throwable t = refusal; t != null; t = t.getCause()) {
            if (String.valueOf(t.getMessage()).contains(expected)) return null;
        }
        return refusal.toString();
    }

    private static MarshalledInstance write(boolean der, Class<?> test,
            Class<? extends DecoyDelegate> delegate, String row) throws Exception {
        /* A new copy each time: descriptors and delegates are cached per class. */
        Class<?> again = new SecondCopy(delegate).loadClass(test.getName());
        current = (Case) again.getMethod("decoy", String.class).invoke(null, row);
        written = 0;
        try {
            MarshalledInstance wire = der
                    ? new MarshalledInstance(current.proxy, Collections.emptyList(),
                            new InvocationConstraints(MarshallingFormat.ATOMIC_DER, null))
                    : new AtomicMarshalledInstance(current.proxy);
            if (written == 0) {
                throw new AssertionError(new StringBuilder(row)
                        .append(": the decoy was not written, so nothing was tested").toString());
            }
            return wire;
        } finally {
            current = null;
        }
    }

    /** Defines its own copy of the delegate's package and leaves everything else to the parent. */
    private static final class SecondCopy extends ClassLoader {
        private final String prefix;
        private final String delegate;

        SecondCopy(Class<?> delegate) {
            super(delegate.getClassLoader());
            this.delegate = delegate.getName();
            prefix = this.delegate.substring(0, this.delegate.lastIndexOf('.') + 1);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith(prefix) || name.indexOf('.', prefix.length()) >= 0) {
                return super.loadClass(name, resolve);
            }
            synchronized (getClassLoadingLock(name)) {
                Class<?> c = findLoadedClass(name);
                if (c != null) return c;
                String file = new StringBuilder(name.replace('.', '/')).append(".class").toString();
                try (InputStream in = getParent().getResourceAsStream(file)) {
                    if (in == null) throw new ClassNotFoundException(name);
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    byte[] buffer = new byte[4096];
                    for (int n; (n = in.read(buffer)) > 0; ) bytes.write(buffer, 0, n);
                    byte[] code = withoutStateless(bytes.toByteArray());
                    return defineClass(name, code, 0, code.length);
                } catch (IOException e) {
                    throw new ClassNotFoundException(name, e);
                }
            }
        }

        /** Misspells the annotation's type in the constant pool: an unknown annotation is ignored. */
        private static byte[] withoutStateless(byte[] code) {
            byte[] name = "AtomicSerial$Stateless;".getBytes(StandardCharsets.US_ASCII);
            String text = new String(code, StandardCharsets.ISO_8859_1);
            int at = text.indexOf(new String(name, StandardCharsets.US_ASCII));
            if (at >= 0) code[at + name.length - 2] = '_';
            return code;
        }

        /** Lists this loader's delegate ahead of the generated one. */
        @Override
        public Enumeration<URL> getResources(String name) throws IOException {
            Enumeration<URL> real = super.getResources(name);
            if (!SERVICES.equals(name)) return real;
            File listing = File.createTempFile("decoy-delegate", ".services");
            listing.deleteOnExit();
            try (OutputStream out = new FileOutputStream(listing)) {
                out.write(delegate.getBytes(StandardCharsets.UTF_8));
            }
            List<URL> all = new ArrayList<URL>();
            all.add(listing.toURI().toURL());
            all.addAll(Collections.list(real));
            return Collections.enumeration(all);
        }
    }
}
