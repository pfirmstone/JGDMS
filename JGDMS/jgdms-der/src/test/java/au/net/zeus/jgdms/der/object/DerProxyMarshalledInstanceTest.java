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

// Same package as DerProxySerializer so the test can use its package-private constructor to
// build a carrier directly (production builds one via the substitution seam + a ProxyCodebaseSpi).
package au.net.zeus.jgdms.der.object;

import au.net.zeus.jgdms.der.DerInputLimits;
import au.net.zeus.jgdms.der.getarg.ResolutionContext;
import au.net.zeus.jgdms.der.marshal.DerMarshalledInstance;
import au.net.zeus.jgdms.der.stream.DerMarshalInputStream;
import au.net.zeus.jgdms.der.stream.DerMarshalOutputStream;
import net.jini.io.MarshalledInstance;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.PutArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end: a {@code java.lang.reflect.Proxy} travels inside a (DER) {@link MarshalledInstance}
 * with NO Java Object Serialization, both bare ([8]) and via the {@link DerProxySerializer}
 * carrier (whose {@code readResolve} reconstructs the proxy through the default no-download
 * {@code ProxyCodebaseSpi}).
 */
public class DerProxyMarshalledInstanceTest {

    /** A trivial remote-ish service interface. */
    public interface Greeter {
        String greet();
    }

    /**
     * An {@code @AtomicSerial} {@link InvocationHandler} -- the bare-{@code Proxy} [8] form and
     * the carrier both require the handler to be {@code @AtomicSerial} (it carries the portable
     * essence; in production it is a {@code BasicInvocationHandler} holding endpoint+constraints).
     */
    @AtomicSerial
    public static class FixedHandler implements InvocationHandler {
        private final String reply;

        public FixedHandler(String reply) {
            this.reply = reply;
        }

        public static SerialForm[] serialForm() {
            return new SerialForm[]{ new SerialForm("reply", String.class) };
        }

        public static void serialize(PutArg arg, FixedHandler h) throws IOException {
            arg.put("reply", h.reply);
            arg.writeArgs();
        }

        public FixedHandler(GetArg arg) throws IOException, ClassNotFoundException {
            this(arg.get("reply", null, String.class));
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            switch (method.getName()) {
                case "greet":    return reply;
                // CodebaseAccessor emulation for the rebuilt bootstrap proxy: advertise an EMPTY
                // codebase (nothing to download -- classes resolve locally), so a registered
                // ProxyCodebaseSpi (e.g. PreferredProxyCodebaseProvider) takes the no-download
                // path and simply unmarshals the serviceProxy with the parent loader.
                case "getClassAnnotation":         return "";
                case "getCertFactoryType":         return "X.509";
                case "getCertPathEncoding":        return "PkiPath";
                case "getEncodedCerts":            return new byte[0];
                case "getCodebaseDigestAlgorithm": return "";
                case "getCodebaseDigest":          return new byte[0];
                case "getDigestOffsets":           return new int[0];
                // RemoteMethodControl: no constraints.
                case "getConstraints":             return null;
                case "setConstraints":             return proxy;
                case "equals":   return proxy == (args == null ? null : args[0]);
                case "hashCode": return System.identityHashCode(proxy);
                case "toString": return "Greeter[" + reply + "]";
                default:         return null;
            }
        }
    }

    private Greeter newProxy(String reply) {
        ClassLoader cl = getClass().getClassLoader();
        return (Greeter) Proxy.newProxyInstance(cl, new Class<?>[]{Greeter.class}, new FixedHandler(reply));
    }

    /** A bare proxy stored with substitute=false round-trips through a DER MarshalledInstance ([8] form, no JOSS). */
    @Test
    public void bareProxyRoundTripsThroughMarshalledInstance() throws Exception {
        ClassLoader cl = getClass().getClassLoader();
        Greeter real = newProxy("hello");

        // substitute=false -> the proxy is stored BARE (interface names + @AtomicSerial handler),
        // schemaBytes left empty (object-stream form). No carrier, no Java Serialization.
        MarshalledInstance mi = new DerMarshalledInstance(real, Collections.emptyList(), false);

        Greeter back = mi.get(cl, false, cl, Collections.emptyList(), Greeter.class);
        assertNotNull(back);
        assertTrue(Proxy.isProxyClass(back.getClass()), "decoded value must be a java.lang.reflect.Proxy");
        assertEquals("hello", back.greet());
        assertTrue(back.getClass().getInterfaces().length == 1
                && back.getClass().getInterfaces()[0] == Greeter.class);
    }

    /**
     * A {@link DerProxySerializer} carrier (handler + bare serviceProxy) round-trips through a DER
     * MarshalledInstance and, on decode, the root readResolve reconstructs the proxy via the
     * default no-download {@code ProxyCodebaseSpi} (which simply unmarshals the serviceProxy).
     */
    @Test
    public void carrierRoundTripsAndReadResolves() throws Exception {
        ClassLoader cl = getClass().getClassLoader();
        Greeter real = newProxy("hello");

        // serviceProxy wraps the real proxy bare (substitute=false), as DerProxySerializer.create does.
        MarshalledInstance serviceProxy = new DerMarshalledInstance(real, Collections.emptyList(), false);
        DerProxySerializer carrier = new DerProxySerializer(
                new FixedHandler("bootstrap"), serviceProxy, Collections.emptyList(), null, null);

        // Encode the carrier as a normal MarshalledInstance's content; decode with the typed get
        // naming the interface the carrier resolves to (CL-LATTICE-0043: the no-type get refuses
        // a record). DerMarshalInstanceInput applies readResolve to the root ->
        // default provider resolve -> serviceProxy.get() (local unmarshal) -> the real proxy.
        MarshalledInstance outer = new DerMarshalledInstance(carrier, Collections.emptyList());
        Object resolved = outer.get(cl, false, cl, Collections.emptyList(), Greeter.class);

        assertTrue(resolved instanceof Greeter,
                "carrier must readResolve to the Greeter proxy, got "
                + (resolved == null ? "null" : resolved.getClass().getName()));
        assertEquals("hello", ((Greeter) resolved).greet());
    }

    /**
     * A TYPED {@code get(ServiceInterface.class)} of a carrier resolves to the proxy and returns it
     * as that interface -- the carrier's own class ({@code DerProxySerializer}) is not assignable to
     * the interface, so this exercises the polymorphic-receiver path (decode-then-resolve-then-check).
     */
    @Test
    public void carrierTypedGetResolvesToProxyInterface() throws Exception {
        ClassLoader cl = getClass().getClassLoader();
        Greeter real = newProxy("typed");
        MarshalledInstance serviceProxy = new DerMarshalledInstance(real, Collections.emptyList(), false);
        DerProxySerializer carrier = new DerProxySerializer(
                new FixedHandler("bootstrap"), serviceProxy, Collections.emptyList(), null, null);
        MarshalledInstance outer = new DerMarshalledInstance(carrier, Collections.emptyList());

        // The read goes through a loader that exposes the recording provider, so that the type the
        // carrier hands the provider can be observed (the provider is found via the endpoint loader).
        java.io.File svc = java.io.File.createTempFile("ProxyCodebaseSpi-", ".services");
        svc.deleteOnExit();
        java.nio.file.Files.write(svc.toPath(),
                (au.net.zeus.jgdms.der.marshal.CapturingProxyCodebaseProvider.class.getName() + "\n")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        java.net.URL svcUrl = svc.toURI().toURL();
        ClassLoader endpoint = new ClassLoader(cl) {
            @Override
            public java.util.Enumeration<java.net.URL> getResources(String name) throws IOException {
                if ("META-INF/services/net.jini.loader.ProxyCodebaseSpi".equals(name)) {
                    return Collections.enumeration(Collections.singletonList(svcUrl));
                }
                return super.getResources(name);
            }
        };
        au.net.zeus.jgdms.der.marshal.CapturingProxyCodebaseProvider.lastResolveType = null;

        // Typed get naming the RESOLVED interface (Greeter), not Object.class.
        Greeter back = outer.get(endpoint, false, endpoint, Collections.emptyList(), Greeter.class);
        assertEquals("typed", back.greet());
        assertEquals(Greeter.class,
                au.net.zeus.jgdms.der.marshal.CapturingProxyCodebaseProvider.lastResolveType,
                "the carrier must hand the provider the type the read was made with");
    }

    /** The carrier's no-argument {@code readResolve()} always refuses: it resolves only with a slot's type. */
    @Test
    public void carrierResolvedWithNoTypeIsRefused() throws Exception {
        MarshalledInstance serviceProxy = new DerMarshalledInstance(newProxy("x"), Collections.emptyList(), false);
        DerProxySerializer carrier = new DerProxySerializer(
                new FixedHandler("bootstrap"), serviceProxy, Collections.emptyList(), null, null);
        java.io.InvalidObjectException e = assertThrows(java.io.InvalidObjectException.class, carrier::readResolve);
        assertTrue(e.getMessage().contains("resolved only with the type its slot declares"), e.getMessage());
    }

    /**
     * Class resolution uses the endpoint-assigned {@code defaultLoader}, NOT the thread-context
     * loader (the Warres discipline -- blog post 7). A recording endpoint loader must be consulted
     * to resolve both the proxy interface ([8]) and the {@code @AtomicSerial} handler ([1]); the
     * old thread-context-loader code (the endpoint loader's parent here) would never touch it.
     */
    @Test
    public void resolvesAgainstEndpointLoaderNotThreadContext() throws Exception {
        java.util.List<String> asked = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        ClassLoader endpoint = new ClassLoader(getClass().getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.startsWith(DerProxyMarshalledInstanceTest.class.getName())) {
                    asked.add(name);
                }
                return super.loadClass(name, resolve);
            }
        };
        Greeter real = newProxy("endpoint");
        MarshalledInstance mi = new DerMarshalledInstance(real, Collections.emptyList(), false);

        // Pass the recording loader as the endpoint defaultLoader; resolution must go through it.
        Greeter back = mi.get(endpoint, false, endpoint, Collections.emptyList(), Greeter.class);
        assertEquals("endpoint", back.greet());

        assertTrue(asked.stream().anyMatch(n -> n.contains("Greeter")),
                "endpoint loader must resolve the proxy interface (not the TCCL); asked=" + asked);
        assertTrue(asked.stream().anyMatch(n -> n.contains("FixedHandler")),
                "endpoint loader must resolve the @AtomicSerial handler (not the TCCL); asked=" + asked);
    }

    /**
     * The JERI invocation-arg path: a proxy written through the SUBSTITUTING DerMarshalOutputStream
     * (the object-stream codec's write seam) round-trips and resolves against the endpoint loader.
     * With no registered ProxyCodebaseSpi that substitutes, the proxy travels bare ([8]); the
     * substitution wiring (substituting ctor + endpoint-loader read) is exercised end-to-end.
     */
    @Test
    public void proxyRoundTripsThroughSubstitutingObjectStream() throws Exception {
        ClassLoader cl = getClass().getClassLoader();
        Greeter real = newProxy("argstream");

        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        DerMarshalOutputStream out = new DerMarshalOutputStream(bos, Collections.emptyList(), cl);
        out.writeObject(real);
        out.flush();

        DerMarshalInputStream in = new DerMarshalInputStream(
                new java.io.ByteArrayInputStream(bos.toByteArray()), ResolutionContext.of(cl));
        Object back = in.readObject(Greeter.class);
        assertTrue(back instanceof Greeter, "expected Greeter proxy, got " + (back == null ? "null" : back.getClass()));
        assertEquals("argstream", ((Greeter) back).greet());
    }

    /**
     * DoS guard: a deeply nested chain of carriers (each {@code DerProxySerializer}'s serviceProxy is
     * a MarshalledInstance whose content is the next carrier, so readResolve -> serviceProxy.get()
     * recurses across streams) must fail with a bounded exception, NOT a {@code StackOverflowError}.
     */
    @Test
    public void deeplyNestedCarriersFailCleanlyNotStackOverflow() throws Exception {
        ClassLoader cl = getClass().getClassLoader();
        Object content = newProxy("deep"); // innermost real proxy
        int levels = DerInputLimits.DEFAULT.maxMarshalledInstanceNesting() + 8;
        for (int i = 0; i < levels; i++) {
            MarshalledInstance svc = new DerMarshalledInstance(content, Collections.emptyList(), false);
            content = new DerProxySerializer(new FixedHandler("h" + i), svc, Collections.emptyList(), null, null);
        }
        MarshalledInstance outer = new DerMarshalledInstance(content, Collections.emptyList());

        // The depth-limit InvalidObjectException (an IOException), re-wrapped up the readResolve chain;
        // assertThrows(IOException) fails if a StackOverflowError (an Error) escapes instead.
        // Typed, so the refusal comes from the nesting bound and not from the no-type get.
        java.io.IOException e = assertThrows(java.io.IOException.class,
                () -> outer.get(cl, false, cl, Collections.emptyList(), Greeter.class));
        assertTrue(e.getMessage() == null || !e.getMessage().contains("expects no particular type"), e.getMessage());
    }

    /** The handler must be @AtomicSerial: a carrier built from a non-@AtomicSerial handler is rejected. */
    @Test
    public void nonAtomicHandlerRejected() throws Exception {
        InvocationHandler plain = (proxy, method, args) -> null; // lambda: not @AtomicSerial
        MarshalledInstance svc = new DerMarshalledInstance("x", Collections.emptyList());
        boolean threw = false;
        try {
            new DerProxySerializer(plain, svc, Collections.emptyList(), null, null);
        } catch (java.io.InvalidObjectException expected) {
            threw = true;
        }
        assertTrue(threw, "non-@AtomicSerial handler must be rejected by the carrier");
    }
}
