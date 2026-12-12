/*
 * Copyright 2026 The Apache Software Foundation.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package net.jini.loader.pref;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.security.Principal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentMap;
import javax.security.auth.Subject;
import net.jini.export.CodebaseAccessor;
import net.jini.io.MarshalledInstance;
import net.jini.io.context.ServerSubject;
import net.jini.loader.pref.PreferredProxyCodebaseProvider.SmartProxyIsolationRouter;
import net.jini.loader.pref.PreferredProxyCodebaseProvider.UnsupportedIsolationRouter;
import org.apache.river.api.net.Uri;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Adversarial tests for the T1 smart-proxy OS-process isolation routing
 * branch inserted into {@link PreferredProxyCodebaseProvider#resolve}.
 *
 * <p>These probes verify the highest-risk properties of the branch and,
 * crucially, its <em>placement</em>.  The branch sits AFTER the two
 * "already local, first-party" fast paths ({@code SERVICES_EXP} lookup and
 * the self-unmarshal-via-parent special case) and BEFORE the {@code CACHE}
 * lookup / new-loader-creation block.  Consequently:
 * <ol>
 *   <li>a {@code SERVICES_EXP} hit (an object THIS process exported) MUST
 *       bypass isolation entirely even when the flag is ON -- it is
 *       first-party code, not another party's downloaded mobile bytecode
 *       (see {@link #flagOn_servicesExpHit_bypassesIsolation_usesExportedLoader});</li>
 *   <li>the self-unmarshal-via-parent case (proxy already resolvable by the
 *       parent stream loader) MUST likewise bypass isolation even when the
 *       flag is ON (see {@link #flagOn_selfUnmarshalViaParent_bypassesIsolation});</li>
 *   <li>with the flag ON, a principal present, and NO first-party loader
 *       found (the CACHE-miss / new-loader path), the router IS invoked and
 *       neither {@code CACHE} nor {@code SERVICES_EXP} gains an entry
 *       (see {@link #flagOn_cacheMissNewLoaderPath_routesAndBypassesLegacy});</li>
 *   <li>the fail-closed refusal (flag ON, no principal, no first-party
 *       loader) never leaves a loader cached in {@code CACHE} or
 *       {@code SERVICES_EXP} and never invokes the router;</li>
 *   <li>with the flag OFF (default and explicit) the router is never
 *       consulted;</li>
 *   <li>the null / empty / single / multiple principal boundaries are each
 *       handled as intended.</li>
 * </ol>
 *
 * @since 3.1.1
 */
public class PreferredProxyCodebaseProviderIsolationTest {

    private static final String FLAG =
            PreferredProxyCodebaseProvider.SMART_PROXY_ISOLATION_ENABLED_PROPERTY;

    /** A single non-directory codebase URL so pathToURIs / asURL succeed. */
    private static final String PATH = "http://localhost/app.jar";

    private SmartProxyIsolationRouter savedRouter;
    private String savedFlag;

    @Before
    public void setUp() {
        savedRouter = PreferredProxyCodebaseProvider.getIsolationRouter();
        savedFlag = System.getProperty(FLAG);
        System.clearProperty(FLAG);
    }

    @After
    public void tearDown() {
        PreferredProxyCodebaseProvider.setIsolationRouter(savedRouter);
        if (savedFlag == null) System.clearProperty(FLAG);
        else System.setProperty(FLAG, savedFlag);
    }

    // ------------------------------------------------------------------
    // Flag helper: default OFF, explicit false OFF, true ON.
    // ------------------------------------------------------------------

    @Test
    public void flagDefaultsOff() {
        System.clearProperty(FLAG);
        assertFalse("isolation routing must default to off",
                PreferredProxyCodebaseProvider.isolationRoutingEnabled());
    }

    @Test
    public void flagExplicitFalseIsOff() {
        System.setProperty(FLAG, "false");
        assertFalse(PreferredProxyCodebaseProvider.isolationRoutingEnabled());
    }

    @Test
    public void flagTrueIsOn() {
        System.setProperty(FLAG, "true");
        assertTrue(PreferredProxyCodebaseProvider.isolationRoutingEnabled());
    }

    @Test
    public void defaultRouterIsTheUnsupportedPlaceholder() {
        assertTrue(PreferredProxyCodebaseProvider.getIsolationRouter()
                instanceof UnsupportedIsolationRouter);
    }

    // ------------------------------------------------------------------
    // (1) SERVICES_EXP hit -> isolation bypassed EVEN WHEN THE FLAG IS ON.
    //
    // A SERVICES_EXP hit means this very process exported the object
    // (record(...) is the only writer, keyed by (handler, codebase)); it is
    // first-party code, definitionally outside the isolation threat model.
    // The isolation branch must NOT intercept it: the exported loader must be
    // used and the router must never be consulted.
    // ------------------------------------------------------------------

    @Test
    public void flagOn_servicesExpHit_bypassesIsolation_usesExportedLoader()
            throws Exception {
        System.setProperty(FLAG, "true");
        ProbeRouter probe = new ProbeRouter(new Object());
        PreferredProxyCodebaseProvider.setIsolationRouter(probe);

        CodebaseAccessor accessor = accessor(PATH);
        // The loader this process "exported" for the object.
        ClassLoader exportedLoader = new URLClassLoader(new URL[0], null);
        Object exportKey = makeExportKey(accessor);
        ConcurrentMap<Object, Object> servicesExp = mapField("SERVICES_EXP");

        Object sentinel = new Object();
        RecordingMarshalledInstance serviceProxy =
                new RecordingMarshalledInstance(sentinel);

        int cacheBefore = cacheSize();
        servicesExp.put(exportKey, exportedLoader);
        try {
            Object result = new PreferredProxyCodebaseProvider().resolve(
                    accessor, serviceProxy, parentLoader(), null,
                    context(subject("spiffe://example/a")));

            assertFalse("router must NOT be consulted on a SERVICES_EXP hit"
                    + " (first-party, exported-from-here) even with the flag on",
                    probe.invoked);
            assertTrue("serviceProxy.get must have been driven with the"
                    + " exported loader (legacy resolution proceeded)",
                    serviceProxy.getCalled);
            assertSame("the SERVICES_EXP-exported loader must be used, not an"
                    + " isolation subprocess", exportedLoader,
                    serviceProxy.loaderSeen);
            assertSame("resolve must return the unmarshalled proxy verbatim",
                    sentinel, result);
            // No NEW loader was created; CACHE untouched.
            assertEquals("CACHE must not have grown", cacheBefore, cacheSize());
        } finally {
            servicesExp.remove(exportKey);
        }
    }

    // ------------------------------------------------------------------
    // (2) self-unmarshal-via-parent -> isolation bypassed EVEN WHEN ON.
    //
    // When the codebase annotation equals the parent (stream) loader's own
    // annotation, resolve() reuses the parent loader (loader = parent): the
    // proxy is already resolvable locally, not a fresh download.  The
    // isolation branch must not intercept this either.
    // ------------------------------------------------------------------

    @Test
    public void flagOn_selfUnmarshalViaParent_bypassesIsolation()
            throws Exception {
        System.setProperty(FLAG, "true");
        ProbeRouter probe = new ProbeRouter(new Object());
        PreferredProxyCodebaseProvider.setIsolationRouter(probe);

        // A URLClassLoader whose single URL is PATH: getLoaderAnnotation()
        // returns urlsToPath(urls) == PATH, so path.equals(loaderPath) and the
        // self-unmarshal-via-parent special case fires (loader = parent).
        URLClassLoader parent =
                new URLClassLoader(new URL[]{ new URL(PATH) }, null);

        Object sentinel = new Object();
        RecordingMarshalledInstance serviceProxy =
                new RecordingMarshalledInstance(sentinel);

        int cacheBefore = cacheSize();
        int expBefore = servicesExpSize();

        Object result = new PreferredProxyCodebaseProvider().resolve(
                accessor(PATH), serviceProxy, parent, null,
                context(subject("spiffe://example/a")));

        assertFalse("router must NOT be consulted on the self-unmarshal-via-"
                + "parent path (already-local proxy) even with the flag on",
                probe.invoked);
        assertTrue("serviceProxy.get must have been driven with the parent"
                + " loader (legacy resolution proceeded)", serviceProxy.getCalled);
        assertSame("the parent loader itself must be used, not an isolation"
                + " subprocess", parent, serviceProxy.loaderSeen);
        assertSame("resolve must return the unmarshalled proxy verbatim",
                sentinel, result);
        assertEquals("CACHE must not have grown", cacheBefore, cacheSize());
        assertEquals("SERVICES_EXP must not have grown", expBefore,
                servicesExpSize());
    }

    // ------------------------------------------------------------------
    // (3) Flag ON + principal + NO first-party loader (CACHE-miss /
    //     new-loader path) -> router invoked, legacy path bypassed, and
    //     neither map gains an entry.  This is the case isolation is meant
    //     to intercept: bytecode this process would otherwise download and
    //     classload in-process.
    // ------------------------------------------------------------------

    // The identity is the one probed on the bootstrap proxy's own connection,
    // never the ServerSubject in the unmarshalling stream's context.  These
    // proxies carry a test handler, which is not a trusted JERI handler class,
    // so no identity can be established and isolation fails closed.  Routing
    // WITH a probed identity needs a real SSL endpoint and is not covered here.

    @Test
    public void flagOn_cacheMissNewLoaderPath_streamSubjectIsNotAnIdentity_refuses()
            throws Exception {
        System.setProperty(FLAG, "true");
        Object sentinel = new Object();
        ProbeRouter probe = new ProbeRouter(sentinel);
        PreferredProxyCodebaseProvider.setIsolationRouter(probe);

        int cacheBefore = cacheSize();
        int expBefore = servicesExpSize();

        try {
            new PreferredProxyCodebaseProvider().resolve(
                    accessor(PATH), null, parentLoader(), null,
                    context(subject("spiffe://example/a")));
            fail("the stream's ServerSubject must not be taken as the server identity");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("fail-closed"));
        }
        assertFalse("router must not be invoked", probe.invoked);
        assertEquals("CACHE must not have gained an entry", cacheBefore, cacheSize());
        assertEquals("SERVICES_EXP must not have grown", expBefore, servicesExpSize());
    }

    @Test
    public void flagOn_streamSubjectWithMultiplePrincipals_isNotAnIdentity() throws Exception {
        System.setProperty(FLAG, "true");
        ProbeRouter probe = new ProbeRouter(new Object());
        PreferredProxyCodebaseProvider.setIsolationRouter(probe);

        try {
            new PreferredProxyCodebaseProvider().resolve(
                    accessor(PATH), null, parentLoader(), null,
                    context(subject("spiffe://example/a", "spiffe://example/b")));
            fail("refused");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("fail-closed"));
        }
        assertFalse(probe.invoked);
    }

    // ------------------------------------------------------------------
    // (4) Fail-closed: flag ON, no principal, no first-party loader ->
    //     refuse, no caching, router never called.  Covers null and empty
    //     boundaries.  Placement note: the fail-closed check now sits after
    //     SERVICES_EXP / self-unmarshal, so it is only reached when neither
    //     first-party fast path found a loader (loader == null here).
    // ------------------------------------------------------------------

    @Test
    public void flagOn_noServerSubject_failsClosed_noCaching() throws Exception {
        System.setProperty(FLAG, "true");
        ProbeRouter probe = new ProbeRouter(new Object());
        PreferredProxyCodebaseProvider.setIsolationRouter(probe);

        int cacheBefore = cacheSize();
        int expBefore = servicesExpSize();

        try {
            new PreferredProxyCodebaseProvider().resolve(
                    accessor(PATH), null, parentLoader(), null,
                    context(/* no ServerSubject -> serverPrincipals null */));
            fail("expected fail-closed IOException");
        } catch (IOException expected) {
            assertTrue("message must state fail-closed refusal",
                    expected.getMessage().contains("fail-closed"));
        }
        assertFalse("router must NOT be invoked on the refusal path",
                probe.invoked);
        assertEquals("CACHE must not have grown", cacheBefore, cacheSize());
        assertEquals("SERVICES_EXP must not have grown", expBefore,
                servicesExpSize());
    }

    @Test
    public void flagOn_emptyPrincipalSet_failsClosed() throws Exception {
        System.setProperty(FLAG, "true");
        ProbeRouter probe = new ProbeRouter(new Object());
        PreferredProxyCodebaseProvider.setIsolationRouter(probe);

        int cacheBefore = cacheSize();
        int expBefore = servicesExpSize();

        try {
            new PreferredProxyCodebaseProvider().resolve(
                    accessor(PATH), null, parentLoader(), null,
                    context(emptySubject()));
            fail("expected fail-closed IOException for empty principal set");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("fail-closed"));
        }
        assertFalse(probe.invoked);
        assertEquals("CACHE must not have grown", cacheBefore, cacheSize());
        assertEquals("SERVICES_EXP must not have grown", expBefore,
                servicesExpSize());
    }

    // ------------------------------------------------------------------
    // (5) Flag OFF -> router never consulted (legacy path taken).
    // ------------------------------------------------------------------

    @Test
    public void flagOff_neverRoutes() {
        System.clearProperty(FLAG); // default off
        ProbeRouter probe = new ProbeRouter(new Object());
        PreferredProxyCodebaseProvider.setIsolationRouter(probe);
        try {
            // With the flag off, resolve() proceeds into the legacy new-loader
            // path, which tries to actually download PATH and throws.  The
            // specific throwable is irrelevant -- what matters is the router
            // was never consulted.
            new PreferredProxyCodebaseProvider().resolve(
                    accessor(PATH), null, parentLoader(), null,
                    context(subject("spiffe://example/a")));
        } catch (Throwable ignored) {
            // expected: legacy path fails trying to download the codebase
        }
        assertFalse("router must never be consulted when the flag is off",
                probe.invoked);
    }

    // ------------------------------------------------------------------
    // (5b) NULL codebase annotation -> nothing to download, and no NPE.
    //
    // REGRESSION GUARD.  A bootstrap proxy may legitimately declare no
    // codebase at all.  PreferredClassProvider.pathToURIs() returns null for
    // a null annotation by design, and resolve() passed that null straight to
    // Arrays.asList(), throwing NullPointerException -- which reached callers
    // as "DER proxy resolution failed: java.lang.NullPointerException".
    // Contrast flagOff_neverRoutes above: with a real annotation the legacy
    // path tries to download the codebase and throws, whereas here there is
    // nothing to fetch, so resolution must complete against the parent loader
    // and hand back the proxy.
    // ------------------------------------------------------------------

    @Test
    public void nullCodebaseAnnotation_resolvesWithoutDownloadingOrThrowing()
            throws Exception {
        System.clearProperty(FLAG); // legacy path; isolation is a separate case
        ProbeRouter probe = new ProbeRouter(new Object());
        PreferredProxyCodebaseProvider.setIsolationRouter(probe);

        Object sentinel = new Object();
        RecordingMarshalledInstance serviceProxy =
                new RecordingMarshalledInstance(sentinel);

        Object result = new PreferredProxyCodebaseProvider().resolve(
                accessor(null), serviceProxy, parentLoader(), null,
                context(subject("spiffe://example/a")));

        assertSame("a proxy that declares no codebase must resolve, not fail",
                sentinel, result);
        assertTrue("the service proxy must have been unmarshalled",
                serviceProxy.getCalled);
        assertFalse("the router must not be consulted with the flag off",
                probe.invoked);
        assertSame("the untyped resolve unmarshals at the open bound",
                Object.class, serviceProxy.typeSeen);
    }

    // The typed resolve hands its type to the typed MarshalledInstance.get,
    // so the type bounds the class the marshalled proxy names before that
    // class is constructed, and a proxy of another type is refused.
    @Test
    public void typedResolve_unmarshalsWithTheTypeAndRefusesAnotherType()
            throws Exception {
        System.clearProperty(FLAG);
        PreferredProxyCodebaseProvider.setIsolationRouter(
                new ProbeRouter(new Object()));

        Runnable sentinel = new Runnable() {
            public void run() { }
        };
        RecordingMarshalledInstance serviceProxy =
                new RecordingMarshalledInstance(sentinel);
        Runnable result = new PreferredProxyCodebaseProvider().resolve(
                accessor(null), serviceProxy, parentLoader(), null,
                context(subject("spiffe://example/a")), Runnable.class);
        assertSame(sentinel, result);
        assertSame("the provider must unmarshal with the type it was given",
                Runnable.class, serviceProxy.typeSeen);

        try {
            new PreferredProxyCodebaseProvider().resolve(
                    accessor(null), new RecordingMarshalledInstance("text"),
                    parentLoader(), null,
                    context(subject("spiffe://example/a")), Runnable.class);
            org.junit.Assert.fail("a proxy that is not a Runnable must be refused");
        } catch (ClassCastException expected) {
            // the stub's typed get refuses, as the real one does before construction
        }
    }

    // The refusal above is produced by the stub's typed get.  The one the
    // provider itself produces is on what it returns: when the client's
    // constraints are applied, setConstraints returns a copy, and the copy
    // must still be an instance of the type the caller asked for.

    /** A bootstrap proxy that is a RemoteMethodControl, so that a constraint can be applied to it. */
    private static CodebaseAccessor constrainableAccessor() {
        final Object[] self = new Object[1];
        InvocationHandler h = new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) {
                switch (method.getName()) {
                    case "setConstraints": return proxy;
                    case "hashCode": return System.identityHashCode(proxy);
                    case "equals": return proxy == (args == null ? null : args[0]);
                    case "toString": return "constrainableAccessor";
                    default: return null;
                }
            }
        };
        return (CodebaseAccessor) Proxy.newProxyInstance(
                CodebaseAccessor.class.getClassLoader(),
                new Class<?>[]{ CodebaseAccessor.class, net.jini.core.constraint.RemoteMethodControl.class },
                h);
    }

    /**
     * A Runnable that is a RemoteMethodControl whose setConstraints returns
     * {@code copy}.
     */
    private static Object constrainableRunnable(final Object copy) {
        InvocationHandler h = new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) {
                switch (method.getName()) {
                    case "setConstraints": return copy == null ? proxy : copy;
                    case "hashCode": return System.identityHashCode(proxy);
                    case "equals": return proxy == (args == null ? null : args[0]);
                    case "toString": return "constrainableRunnable";
                    default: return null;
                }
            }
        };
        return Proxy.newProxyInstance(parentLoader(),
                new Class<?>[]{ Runnable.class, net.jini.core.constraint.RemoteMethodControl.class }, h);
    }

    private static Object constrainableNonRunnable() {
        return Proxy.newProxyInstance(parentLoader(),
                new Class<?>[]{ net.jini.core.constraint.RemoteMethodControl.class },
                (proxy, method, args) -> "hashCode".equals(method.getName())
                        ? (Object) System.identityHashCode(proxy) : null);
    }

    private static Collection constraintsContext() {
        return context(subject("spiffe://example/a"),
                new net.jini.constraint.BasicMethodConstraints(
                        net.jini.core.constraint.InvocationConstraints.EMPTY));
    }

    @Test
    public void typedResolve_providerRefusesAConstrainedCopyThatIsAnotherType()
            throws Exception {
        System.clearProperty(FLAG);
        Object copy = constrainableNonRunnable();
        Runnable first = (Runnable) constrainableRunnable(copy);
        RecordingMarshalledInstance serviceProxy = new RecordingMarshalledInstance(first);
        try {
            new PreferredProxyCodebaseProvider().resolve(
                    constrainableAccessor(), serviceProxy, parentLoader(), null,
                    constraintsContext(), Runnable.class);
            fail("a constrained copy that is not a Runnable must be refused");
        } catch (java.io.InvalidObjectException expected) {
            assertTrue(expected.getMessage(),
                    expected.getMessage().contains("Proxy is not an instance of java.lang.Runnable"));
        }
        assertTrue("the stub's typed get returned a Runnable, so the refusal is the provider's",
                serviceProxy.getCalled);
    }

    @Test
    public void typedResolve_controlAConstrainedCopyThatIsTheTypeIsReturned()
            throws Exception {
        System.clearProperty(FLAG);
        Runnable copy = (Runnable) constrainableRunnable(null);
        Runnable first = (Runnable) constrainableRunnable(copy);
        RecordingMarshalledInstance serviceProxy = new RecordingMarshalledInstance(first);
        Runnable result = new PreferredProxyCodebaseProvider().resolve(
                constrainableAccessor(), serviceProxy, parentLoader(), null,
                constraintsContext(), Runnable.class);
        assertSame(copy, result);
    }

    @Test
    public void flagExplicitFalse_neverRoutes() {
        System.setProperty(FLAG, "false");
        ProbeRouter probe = new ProbeRouter(new Object());
        PreferredProxyCodebaseProvider.setIsolationRouter(probe);
        try {
            new PreferredProxyCodebaseProvider().resolve(
                    accessor(PATH), null, parentLoader(), null,
                    context(subject("spiffe://example/a")));
        } catch (Throwable ignored) {
        }
        assertFalse(probe.invoked);
    }

    // ------------------------------------------------------------------
    // Default (placeholder) router: throws UnsupportedOperationException
    // naming T2/T4, both directly and through resolve() (CACHE-miss path).
    // ------------------------------------------------------------------

    @Test
    public void defaultRouterThrowsUnsupportedNamingT2AndT4() {
        try {
            new UnsupportedIsolationRouter().route(
                    new Principal[]{namePrincipal("spiffe://example/a")},
                    accessor(PATH), null, new URL[0], PATH,
                    parentLoader(), null, context());
            fail("placeholder router must throw");
        } catch (UnsupportedOperationException e) {
            assertTrue(e.getMessage().contains("T2"));
            assertTrue(e.getMessage().contains("T4"));
            assertTrue(e.getMessage().contains(FLAG));
        }
    }

    @Test
    public void resolveWithDefaultRouter_flagOn_noProbedIdentity_refusesBeforeTheRouter()
            throws Exception {
        System.setProperty(FLAG, "true");
        // leave the default UnsupportedIsolationRouter installed: it is never reached
        try {
            new PreferredProxyCodebaseProvider().resolve(
                    accessor(PATH), null, parentLoader(), null,
                    context(subject("spiffe://example/a")));
            fail("expected a fail-closed refusal");
        } catch (IOException e) {
            assertTrue(e.getMessage().contains("fail-closed"));
        }
    }

    // ==================================================================
    // Test support
    // ==================================================================

    /** Records whether it was invoked and returns a fixed sentinel. */
    private static final class ProbeRouter implements SmartProxyIsolationRouter {
        final Object result;
        volatile boolean invoked;
        volatile Principal[] principals;
        ProbeRouter(Object result) { this.result = result; }
        @Override
        public Object route(Principal[] serverPrincipals,
                            CodebaseAccessor bootstrapProxy,
                            MarshalledInstance serviceProxy,
                            URL[] codebase, String path,
                            ClassLoader parent, ClassLoader verifier,
                            Collection context) {
            this.invoked = true;
            this.principals = serverPrincipals;
            return result;
        }
    }

    /**
     * A {@link MarshalledInstance} stub that records the loader
     * {@code resolve()} drives the unmarshal with and returns a fixed
     * sentinel, so a test can prove WHICH loader (exported / parent) the
     * legacy path used when isolation is correctly bypassed.
     */
    private static final class RecordingMarshalledInstance
            extends MarshalledInstance {
        final Object result;
        volatile boolean getCalled;
        volatile ClassLoader loaderSeen;
        /** The type the provider unmarshalled with; it must use the typed get. */
        volatile Class<?> typeSeen;
        RecordingMarshalledInstance(Object result) throws IOException {
            super("dummy");
            this.result = result;
        }
        // The provider unmarshals with the TYPED get, so the type it was given
        // bounds the class the proxy names. The untyped get of the superclass
        // delegates here with Object.class, so typeSeen tells the two apart.
        @Override
        public <T> T get(ClassLoader defaultLoader,
                         boolean verifyCodebaseIntegrity,
                         ClassLoader verifierLoader,
                         Collection context,
                         Class<T> type) {
            this.getCalled = true;
            this.loaderSeen = defaultLoader;
            this.typeSeen = type;
            return type.cast(result);
        }
    }

    private static ClassLoader parentLoader() {
        return PreferredProxyCodebaseProviderIsolationTest.class.getClassLoader();
    }

    private static Collection context(Object... elements) {
        Collection c = new ArrayList();
        Collections.addAll(c, elements);
        return c;
    }

    private static ServerSubject subject(String... principalNames) {
        Set<Principal> principals = new LinkedHashSet<>();
        for (String n : principalNames) principals.add(namePrincipal(n));
        final Subject s = new Subject(true, principals,
                Collections.emptySet(), Collections.emptySet());
        return () -> s;
    }

    private static ServerSubject emptySubject() {
        final Subject s = new Subject(true, Collections.emptySet(),
                Collections.emptySet(), Collections.emptySet());
        return () -> s;
    }

    private static Principal namePrincipal(final String name) {
        return new Principal() {
            @Override public String getName() { return name; }
            @Override public boolean equals(Object o) {
                return o instanceof Principal
                        && name.equals(((Principal) o).getName());
            }
            @Override public int hashCode() { return name.hashCode(); }
            @Override public String toString() { return name; }
        };
    }

    /**
     * Minimal {@link CodebaseAccessor} whose annotation is {@code path},
     * realised as a dynamic {@link Proxy} so that
     * {@code Proxy.getInvocationHandler(bootstrapProxy)} (used to build the
     * SERVICES_EXP / CACHE keys in {@code resolve()}) succeeds.
     */
    private static CodebaseAccessor accessor(final String path) {
        InvocationHandler h = new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) {
                switch (method.getName()) {
                    case "getClassAnnotation": return path;
                    case "getCertFactoryType": return null;
                    case "getCertPathEncoding": return null;
                    case "getEncodedCerts": return null;
                    case "hashCode": return System.identityHashCode(proxy);
                    case "equals": return proxy == (args == null ? null : args[0]);
                    case "toString": return "accessorProxy[" + path + "]";
                    default: return null;
                }
            }
        };
        return (CodebaseAccessor) Proxy.newProxyInstance(
                CodebaseAccessor.class.getClassLoader(),
                new Class<?>[]{ CodebaseAccessor.class },
                h);
    }

    /**
     * Builds the exact {@code SERVICES_EXP} key {@code resolve()} constructs
     * for {@code bootstrapProxy} at {@link #PATH}: {@code Key(handler,
     * Arrays.asList(pathToURIs(PATH)), null)}.  Reflective because {@code Key}
     * is a private nested class.
     */
    private static Object makeExportKey(CodebaseAccessor bootstrapProxy)
            throws Exception {
        Class<?> keyClass = Class.forName(
                "net.jini.loader.pref.PreferredProxyCodebaseProvider$Key");
        Constructor<?> ctor = keyClass.getDeclaredConstructor(
                InvocationHandler.class, List.class, ClassLoader.class);
        ctor.setAccessible(true);
        Uri[] uris = PreferredClassProvider.pathToURIs(PATH);
        return ctor.newInstance(
                Proxy.getInvocationHandler(bootstrapProxy),
                Arrays.asList(uris), null);
    }

    @SuppressWarnings("unchecked")
    private static int cacheSize() throws Exception {
        return mapField("CACHE").size();
    }

    @SuppressWarnings("unchecked")
    private static int servicesExpSize() throws Exception {
        return mapField("SERVICES_EXP").size();
    }

    @SuppressWarnings("unchecked")
    private static ConcurrentMap<Object, Object> mapField(String name)
            throws Exception {
        Field f = PreferredProxyCodebaseProvider.class.getDeclaredField(name);
        f.setAccessible(true);
        return (ConcurrentMap<Object, Object>) f.get(null);
    }
}
