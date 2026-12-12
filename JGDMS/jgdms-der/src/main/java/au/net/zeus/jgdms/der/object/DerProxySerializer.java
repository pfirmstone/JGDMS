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

import au.net.zeus.jgdms.der.marshal.DerMarshalledInstance;

import java.io.IOException;
import java.io.InvalidObjectException;
import java.io.ObjectStreamException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.security.AccessController;
import java.security.PrivilegedAction;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.logging.Level;
import java.util.logging.Logger;

import net.jini.core.constraint.InvocationConstraints;
import net.jini.core.constraint.MarshallingFormat;
import net.jini.core.constraint.RemoteMethodControl;
import net.jini.export.CodebaseAccessor;
import net.jini.export.DynamicProxyCodebaseAccessor;
import net.jini.export.ProxyAccessor;
import net.jini.io.MarshalledInstance;
import net.jini.loader.ProxyCodebaseSpi;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.PutArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;
import org.apache.river.api.io.Resolve;
import org.apache.river.resource.Service;
import org.apache.river.resource.ServiceConfigurationError;

/**
 * DER-path counterpart of {@code org.apache.river.api.io.ProxySerializer}.
 *
 * <p>It substitutes a downloadable proxy (a {@link DynamicProxyCodebaseAccessor} — i.e. a
 * {@code java.lang.reflect.Proxy} — or a {@link ProxyAccessor} smart proxy) with a carrier
 * holding the proxy's {@link InvocationHandler} plus the real proxy wrapped as a (DER)
 * {@link MarshalledInstance}; on decode it {@code implements Resolve} so the DER decode
 * ({@code DerReplacer.resolve}) calls {@link #readResolve()}, which rebuilds a bootstrap
 * {@link CodebaseAccessor} proxy from the handler and (if needed) downloads the codebase via
 * {@link ProxyCodebaseSpi} before unmarshalling the real proxy — preserving
 * authenticate-before-download.
 *
 * <h2>Why the handler, not a bootstrap proxy (the DER/cross-language form)</h2>
 * <p>The platform {@code ProxySerializer} carries the bootstrap as an actual
 * {@code java.lang.reflect.Proxy} field, relying on Java Serialization's native proxy
 * encoding. The DER {@code @AtomicSerial} codec has no bare-{@code Proxy} field type — a
 * {@code Proxy} is a JVM convenience, not a wire concept — so this carrier instead holds the
 * proxy's {@code @AtomicSerial} {@link InvocationHandler} (the portable essence: endpoint +
 * constraints) and rebuilds the fixed-interface bootstrap {@code CodebaseAccessor} locally in
 * {@link #readResolve()} via {@link Proxy#newProxyInstance}. This is wire-equivalent to the
 * platform form (which serializes the bootstrap proxy as interface-list + handler anyway), it
 * keeps the carrier a pure {@code @AtomicSerial} record that any language (e.g. a Rust JERI
 * peer, which has no dynamic proxies) can read with its existing record machinery, and it
 * aligns with the bare-{@code Proxy} [8] invariant that the handler MUST be
 * {@code @AtomicSerial}.
 *
 * <p><b>Why it lives in jgdms-der, not jgdms-platform.</b> {@code ProxySerializer} is in the
 * local platform; reusing it would make DER proxy support depend on JGDMS platform 4.0,
 * defeating the goal of <em>downloading</em> DER into a JGDMS 3.X node. This class lives in
 * the downloadable {@code jgdms-der} module and reuses only the stable platform SPIs already
 * present in 3.X — {@link CodebaseAccessor} and {@link ProxyCodebaseSpi} (both present at
 * {@code jgdms-3.1.0}) — so it rides the {@code -dl} codebase and resolves using the 3.X
 * node's own local SPIs. It does <em>not</em> use the 4.0 {@code ProxySerializer} rework.
 *
 * <p><b>Why it lives in this package.</b> The {default, verifier} stream class loaders needed
 * for resolution are read DIRECTLY from the {@link DerGetArg} via package-private access —
 * mirroring how the platform {@code ProxySerializer} reaches {@code GetArgImpl.in}. Class
 * loaders are capabilities and must NOT be broadcast via {@code getObjectStreamContext()}
 * (which every object in the graph can read); hence the narrow same-package channel.
 */
@AtomicSerial
class DerProxySerializer implements Resolve {

    private static final String HANDLER       = "handler";
    private static final String SERVICE_PROXY = "serviceProxy";

    private static final Logger LOGGER = Logger.getLogger("au.net.zeus.jgdms.der.object");

    /**
     * The bootstrap proxy is rebuilt with exactly these interfaces so additional interfaces
     * of the real proxy (which may not be available before the codebase is downloaded) are
     * not required to reconstruct it. Mirrors {@code ProxySerializer.BOOTSTRAP_PROXY_INTERFACES}.
     */
    private static final Class<?>[] BOOTSTRAP_PROXY_INTERFACES = {
        CodebaseAccessor.class, RemoteMethodControl.class
    };

    public static SerialForm[] serialForm() {
        return new SerialForm[]{
            new SerialForm(HANDLER, InvocationHandler.class),
            new SerialForm(SERVICE_PROXY, MarshalledInstance.class)
        };
    }

    public static void serialize(PutArg arg, DerProxySerializer ps) throws IOException {
        arg.put(HANDLER, ps.handler);
        arg.put(SERVICE_PROXY, ps.serviceProxy);
        arg.writeArgs();
    }

    /**
     * The real proxy's {@code @AtomicSerial} {@link InvocationHandler} (the bootstrap proxy is
     * rebuilt from it in {@link #readResolve()}); carries the endpoint + constraints that
     * authenticate-before-download needs.
     */
    private final InvocationHandler handler;
    private final MarshalledInstance serviceProxy;
    private final transient Collection<?> context;
    private final transient ClassLoader defaultLoader;
    private final transient ClassLoader verifierLoader;

    DerProxySerializer(InvocationHandler handler, MarshalledInstance serviceProxy,
                       Collection<?> context, ClassLoader defaultLoader, ClassLoader verifierLoader)
            throws InvalidObjectException {
        this.handler = checkHandler(handler);
        this.serviceProxy = notNull(serviceProxy, SERVICE_PROXY);
        this.context = context;
        this.defaultLoader = defaultLoader;
        this.verifierLoader = verifierLoader;
    }

    /**
     * {@code @AtomicSerial} decode constructor. The {default, verifier} loaders are read
     * DIRECTLY from {@link DerGetArg} (package-private) rather than from the JOSS-only
     * {@code @ReadInput} back-door or the broadcast {@code getObjectStreamContext()}; they are
     * {@code null} when the decode carries no loaders, in which case the default
     * {@link ProxyCodebaseSpi} unmarshals locally without a codebase download.
     */
    public DerProxySerializer(GetArg arg) throws IOException, ClassNotFoundException {
        this(
            arg.get(HANDLER, null, InvocationHandler.class),
            arg.get(SERVICE_PROXY, null, MarshalledInstance.class),
            withRequiredFormat(arg.getObjectStreamContext(),
                    arg instanceof DerGetArg ? ((DerGetArg) arg).streamRequiredPayloadFormat() : null),
            arg instanceof DerGetArg ? ((DerGetArg) arg).streamDefaultLoader() : null,
            arg instanceof DerGetArg ? ((DerGetArg) arg).streamVerifierLoader() : null
        );
    }

    /**
     * The decode context, plus the call's required {@code MarshallingFormat} as an
     * {@link InvocationConstraints} element when one applies, so that
     * {@code MarshalledInstance.get} checks the wire's payload format against it before decoding
     * the nested smart proxy. Without a required format the context is returned unchanged.
     */
    private static Collection<?> withRequiredFormat(Collection<?> context, String requiredFormat) {
        if (requiredFormat == null) return context;
        java.util.ArrayList<Object> ctx = new java.util.ArrayList<>();
        if (context != null) ctx.addAll(context);
        ctx.add(new InvocationConstraints(new MarshallingFormat(requiredFormat), null));
        return ctx;
    }

    /**
     * Refuses. The carrier resolves to a proxy whose class the peer chooses, so it is resolved
     * only with the type its slot declares: {@link #readResolve(Class)}, reached through
     * {@link ObjectCodec#resolveAs}. A caller that resolves it with no type would unmarshal
     * the carried proxy with nothing bounding its class.
     */
    @Override
    public Object readResolve() throws ObjectStreamException {
        throw new InvalidObjectException("DerProxySerializer: a proxy carrier is resolved only "
                + "with the type its slot declares -- refused");
    }

    /**
     * Rebuilds the bootstrap proxy and has the provider unmarshal the carried proxy as an
     * {@code expected}: that type bounds the class the carried {@link MarshalledInstance}
     * names before it is constructed (a typed {@code get}).
     *
     * @param expected the type the slot declares, never {@code null}; {@code Object} bounds
     *                 nothing
     */
    Object readResolve(Class<?> expected) throws ObjectStreamException {
        java.util.Objects.requireNonNull(expected, "expected");
        // The carried proxy is unmarshalled by the codec its instance names. Only DER applies
        // this decoder's admission rules, so an instance in any other format is refused here
        // whatever context it was decoded in.
        if (!serviceProxy.isNull()
                && !MarshallingFormat.ATOMIC_DER.getFormat().equals(serviceProxy.getPayloadFormat())) {
            throw new InvalidObjectException("DerProxySerializer: the carried proxy is marshalled as "
                    + serviceProxy.getPayloadFormat() + ", not Atomic DER -- refused");
        }
        try {
            // serviceProxy.get(...) (via the provider) requires a non-null context; the decoded
            // carrier's context may be null (DerGetArg.getObjectStreamContext() carries only the
            // optional decode-unit token). Default to an empty context for the local unmarshal.
            Collection<?> ctx = (context != null) ? context : Collections.emptyList();
            CodebaseAccessor bootstrap = (CodebaseAccessor) Proxy.newProxyInstance(
                    bootstrapLoader(defaultLoader), BOOTSTRAP_PROXY_INTERFACES, handler);
            return getProvider(defaultLoader)
                    .resolve(bootstrap, serviceProxy, defaultLoader, verifierLoader, ctx, expected);
        } catch (IOException | ClassNotFoundException | RuntimeException e) {
            InvalidObjectException ioe = new InvalidObjectException("DER proxy resolution failed: " + e);
            ioe.initCause(e);
            throw ioe;
        }
    }

    /** Substitutes a downloadable {@code java.lang.reflect.Proxy}; returns {@code proxy} unchanged if not applicable. */
    public static Object create(DynamicProxyCodebaseAccessor proxy, ClassLoader streamLoader, Collection<?> context)
            throws IOException {
        Class<?> proxyClass = proxy.getClass();
        if (proxy instanceof RemoteMethodControl
                && Proxy.isProxyClass(proxyClass)
                && getProvider(streamLoader).substitute(proxyClass, streamLoader)) {
            return new DerProxySerializer(
                    Proxy.getInvocationHandler(proxy),
                    new DerMarshalledInstance(proxy, asColl(context), false),
                    context, null, null);
        }
        return proxy;
    }

    /** Substitutes a downloadable smart proxy ({@link ProxyAccessor}); returns {@code svc} unchanged if not applicable. */
    public static Object create(ProxyAccessor svc, ClassLoader streamLoader, Collection<?> context)
            throws IOException {
        Object proxy = svc.getProxy();
        Class<?> proxyClass = proxy != null ? proxy.getClass() : null;
        if (proxyClass == null) {
            LOGGER.log(Level.FINE, "Proxy was null for {0}", svc.getClass());
        }
        if (proxy instanceof RemoteMethodControl
                && proxy instanceof CodebaseAccessor
                && getProvider(streamLoader).substitute(proxyClass, streamLoader)) {
            return new DerProxySerializer(
                    Proxy.getInvocationHandler(proxy),
                    new DerMarshalledInstance(svc, asColl(context), false),
                    context, null, null);
        }
        return svc;
    }

    /**
     * The registered {@link ProxyCodebaseSpi}, or a default that performs no codebase
     * download/substitution (it simply unmarshals the serviceProxy locally). Identical policy
     * to {@code ProxySerializer.getProvider}, but reached from the downloadable module.
     */
    private static ProxyCodebaseSpi getProvider(final ClassLoader loader) {
        final ProxyCodebaseSpi result;
        try {
            result = AccessController.doPrivileged((PrivilegedAction<ProxyCodebaseSpi>) () -> {
                Iterator<ProxyCodebaseSpi> it = Service.providers(ProxyCodebaseSpi.class, loader);
                // FAIL-LOUD: the no-op fallback below is intended ONLY for a genuinely empty
                // iterator (no provider declared). A provider that IS declared in
                // META-INF/services but cannot be loaded/instantiated makes hasNext() true and
                // next() throw ServiceConfigurationError; that error is deliberately allowed to
                // propagate. Catching it and returning the no-op provider would marshal a smart
                // proxy WITHOUT codebase substitution -- a silent capability downgrade, worse
                // than failing closed.
                return it.hasNext() ? it.next() : null;
            });
        } catch (ServiceConfigurationError e) {
            // Preserve fail-closed; enrich the diagnostic so a real misconfiguration is
            // unambiguous -- name the SPI, the loader actually used for the lookup, and (via the
            // wrapped cause) the offending provider. Do NOT downgrade to the no-op provider.
            ServiceConfigurationError wrapped = new ServiceConfigurationError(
                    "DER proxy substitution: a " + ProxyCodebaseSpi.class.getName()
                    + " provider is declared in META-INF/services but could not be loaded or"
                    + " instantiated using loader [" + describeLoader(loader) + "]. Refusing to"
                    + " fall back to the no-substitution provider (that would silently drop"
                    + " codebase substitution and downgrade the proxy's capability). Cause: "
                    + e.getMessage());
            wrapped.initCause(e);
            throw wrapped;
        }
        if (result != null) return result;
        return new ProxyCodebaseSpi() {
            @Override
            public Object resolve(CodebaseAccessor bootstrapProxy, MarshalledInstance smartProxy,
                                  ClassLoader parentLoader, ClassLoader verifierLoader, Collection context)
                    throws IOException, ClassNotFoundException {
                return smartProxy.get(parentLoader, true, verifierLoader, context);
            }
            @Override
            public <T> T resolve(CodebaseAccessor bootstrapProxy, MarshalledInstance smartProxy,
                                 ClassLoader parentLoader, ClassLoader verifierLoader,
                                 Collection context, Class<T> type)
                    throws IOException, ClassNotFoundException {
                return smartProxy.get(parentLoader, true, verifierLoader, context, type);
            }
            @Override
            public boolean substitute(Class serviceClass, ClassLoader streamLoader) {
                return false;
            }
        };
    }

    /**
     * Renders a class loader for a diagnostic message. Names {@code null} explicitly as the
     * system-class-loader lookup (per the {@link Service} null-loader contract) so the message is
     * unambiguous about which loader failed to load the declared provider.
     */
    private static String describeLoader(final ClassLoader loader) {
        if (loader == null) {
            return "null (system class loader per Service null-loader contract)";
        }
        return AccessController.doPrivileged((PrivilegedAction<String>) () -> {
            String cls = loader.getClass().getName();
            return cls + "@" + Integer.toHexString(System.identityHashCode(loader));
        });
    }

    /** Loader used to rebuild the bootstrap proxy; falls back to this class's loader (has the bootstrap interfaces). */
    private static ClassLoader bootstrapLoader(final ClassLoader defaultLoader) {
        if (defaultLoader != null) return defaultLoader;
        return AccessController.doPrivileged(
                (PrivilegedAction<ClassLoader>) DerProxySerializer.class::getClassLoader);
    }

    @SuppressWarnings("unchecked")
    private static Collection<Object> asColl(Collection<?> c) {
        return (Collection<Object>) c;
    }

    private static <T> T notNull(T o, String name) throws InvalidObjectException {
        if (o == null) throw new InvalidObjectException(name + " cannot be null");
        return o;
    }

    /**
     * The handler must be {@code @AtomicSerial} so it can travel on the DER wire and so the
     * rebuilt bootstrap proxy is reconstructable on the receiver (mirrors the bare-{@code Proxy}
     * [8] invariant). Equivalent to the platform {@code ProxySerializer}'s "InvocationHandler
     * must be available locally" requirement (currently a {@code BasicInvocationHandler}).
     */
    private static InvocationHandler checkHandler(InvocationHandler h) throws InvalidObjectException {
        if (h == null) throw new InvalidObjectException("handler cannot be null");
        if (!h.getClass().isAnnotationPresent(AtomicSerial.class)) {
            throw new InvalidObjectException(
                    "bootstrap InvocationHandler " + h.getClass().getName() + " must be @AtomicSerial");
        }
        return h;
    }
}
