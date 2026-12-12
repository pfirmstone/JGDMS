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

import au.net.zeus.jgdms.der.DerException;
import au.net.zeus.jgdms.der.getarg.DerFieldStore;
import au.net.zeus.jgdms.der.getarg.ResolutionContext;
import net.jini.io.context.DeserializationCompletion;
import org.apache.river.api.io.AtomicSerial;

import java.io.IOException;
import java.io.InvalidObjectException;
import java.lang.reflect.Type;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * A real {@link AtomicSerial.GetArg} implementation backed by a
 * {@code Map<Class<?>, DerFieldStore>} -- one {@link DerFieldStore} per
 * {@code @AtomicSerial} class in the hierarchy (exactly one entry for Phase 4.1;
 * the map structure is ready for Phase 4.3 hierarchy support).
 *
 * <h2>Caller dispatch and idempotency (shared base)</h2>
 * <p>
 * As of Inc2, caller resolution, per-{@code (caller, field)} memoization and all
 * the typed {@code get} accessors live in the {@link AtomicSerial.GetArg} base
 * (which resolves the caller via {@code StackWalker} and makes the {@code get}
 * overloads {@code final} and idempotent). This class supplies only:
 * <ul>
 *   <li>{@link #lookup(Class, String)} -- the untyped value hook, called at most
 *       once per {@code (caller, name)} by the memoizing base. Lazily-decoded
 *       nested {@code @AtomicSerial} / {@code @AtomicSerial[]} fields are decoded
 *       HERE (so the cumulative {@code MAX_NESTING} depth guard is threaded), and
 *       the decoded value is then memoized by the base (decode-once);</li>
 *   <li>{@link #isDefaulted(Class, String)} -- the decode-free presence hook;</li>
 *   <li>{@code serialClasses()} and {@code getObjectStreamContext()} (returns the
 *       decode-unit context, or an empty list).</li>
 * </ul>
 * Because the base memoizes the first value returned per field, a hostile or
 * replayed {@code GetArg} cannot return one value to a class's
 * {@code check(GetArg)} and a different value to its {@code (GetArg)} constructor.
 *
 * <h2>check-before-construction contract</h2>
 * <p>
 * The {@code @AtomicSerial} pattern requires that every {@code (GetArg)}
 * constructor's first statement is a call to a static {@code check(GetArg)} method.
 * {@code check} reads and validates field values via {@code arg.get(...)}, throwing
 * {@link InvalidObjectException} on invariant violation BEFORE the object is
 * constructed. Because {@link ObjectCodec} drives construction by reflectively
 * invoking the {@code (GetArg)} constructor and propagating
 * {@link java.lang.reflect.InvocationTargetException}, a failing {@code check}
 * unwinds completely: NO object is returned and no partially-constructed instance
 * escapes.
 */
public final class DerGetArg extends AtomicSerial.GetArg {

    /**
     * One entry per {@code @AtomicSerial} class in the hierarchy.
     * Insertion order is superclass-first, leaf-last (matches {@code serialClasses()}).
     * For Phase 4.1 there is exactly one entry.
     */
    private final Map<Class<?>, DerFieldStore> storeMap;

    /**
     * Nesting depth (0 at top level) of the object being constructed. Threaded into
     * {@link ObjectCodec#decodeNested} so the {@code MAX_NESTING} DoS guard is
     * CUMULATIVE across the construction-driven recursion: a nested {@code @AtomicSerial}
     * field is decoded when this object's {@code (GetArg)} constructor calls
     * {@code arg.get(...)}, so without threading the depth the guard would reset to 0 at
     * every level and never trip (a hostile deeply-nested payload would overflow the stack).
     */
    private final int depth;

    /**
     * Per-decode-unit completion sink, exposed through {@link #getObjectStreamContext()}
     * as a {@link DeserializationCompletion} context element so a decoded DGC live
     * reference can register its batched {@code dirty}. {@code null} when there is no
     * decode-unit context (e.g. a standalone object decode). The same instance is threaded
     * to every nested {@code DerGetArg} of the decode unit, so nested DGC refs batch with
     * the outer refs.
     */
    private final DeserializationCompletion decodeUnit;

    /**
     * The endpoint-assigned {@link ResolutionContext} (default/verifier loaders + integrity
     * settings) used to resolve nested classes against the receiving endpoint's loader rather
     * than the thread-context loader (the Warres failure). A {@code ClassLoader} is a capability:
     * this field is {@code private}, reached only through the PACKAGE-PRIVATE accessors below by
     * trusted same-package resolution code ({@link ObjectCodec}, {@link DerProxySerializer}), and
     * is deliberately NEVER exposed via {@link #getObjectStreamContext()} -- broadcasting it to
     * every object in the decode graph would let a hostile object grab the loader and escalate.
     * Never {@code null} ({@link ResolutionContext#NONE} for a standalone decode).
     */
    private final ResolutionContext resolution;

    /**
     * Values INJECTED into this top-level {@code GetArg} by trusted decode code
     * ({@link ObjectCodec#decodeProxy}), keyed by a well-known injection key such as
     * {@link RawWireFormRetaining#RAW_FORM_KEY}. Read ONLY through {@link #getInjected(String)};
     * NEVER through the wire-field {@link #lookup(Class, String) lookup}/{@code get} path -- the
     * two channels are strictly disjoint (DC-1 WIRE-DISJOINT). This map is populated purely from
     * the receiver's local decode intent (never from the transmitted schema/data, never
     * auto-filled from ambient context -- DC-2 Model A), and is threaded to the ONE target frame
     * only: every nested {@code DerGetArg} built during this object's field decode is constructed
     * with an EMPTY injected map (DC-3 SCOPED), so an injected value never propagates into a
     * nested-object decode frame. Never {@code null} ({@link Collections#emptyMap()} when nothing
     * is injected -- the common case).
     */
    private final Map<String, Object> injected;

    /** Empty injected map shared by every non-injecting {@code DerGetArg} (DC-3: nested frames). */
    static final Map<String, Object> NO_INJECTION = Collections.emptyMap();

    /**
     * Constructs a {@code DerGetArg} at nesting depth 0 (top-level decode).
     *
     * @param storeMap ordered map of class -> DerFieldStore (must not be {@code null};
     *                 must not be empty; for Phase 4.1 has exactly one entry)
     * @throws NullPointerException if {@code storeMap} is {@code null} or empty
     */
    public DerGetArg(Map<Class<?>, DerFieldStore> storeMap) {
        this(storeMap, 0, null);
    }

    /**
     * Constructs a {@code DerGetArg} at the given nesting depth (used by
     * {@link ObjectCodec} when decoding a nested {@code @AtomicSerial} object so the
     * {@code MAX_NESTING} guard accumulates across nesting levels).
     *
     * @param storeMap ordered map of class -> DerFieldStore (must not be {@code null}/empty)
     * @param depth    the nesting depth of the object being constructed
     * @throws NullPointerException if {@code storeMap} is {@code null} or empty
     */
    public DerGetArg(Map<Class<?>, DerFieldStore> storeMap, int depth) {
        this(storeMap, depth, null);
    }

    /**
     * Constructs a {@code DerGetArg} at the given nesting depth with a decode-unit
     * completion token (threaded by {@link ObjectCodec} on the JERI/DER stream path so a
     * decoded DGC live reference can register its batched {@code dirty}).
     *
     * @param storeMap   ordered map of class -> DerFieldStore (must not be {@code null}/empty)
     * @param depth      the nesting depth of the object being constructed
     * @param decodeUnit the per-decode-unit completion sink, or {@code null}
     * @throws NullPointerException if {@code storeMap} is {@code null} or empty
     */
    public DerGetArg(Map<Class<?>, DerFieldStore> storeMap, int depth,
                     DeserializationCompletion decodeUnit) {
        this(storeMap, depth, decodeUnit, ResolutionContext.NONE);
    }

    /**
     * Canonical constructor, additionally carrying the endpoint-assigned {@link ResolutionContext}
     * for trusted same-package class resolution ({@link ObjectCodec} nested decode,
     * {@link DerProxySerializer}). Package-private: only {@link ObjectCodec} (same package) threads
     * it in, so objects in the decode graph cannot reach the loaders it holds.
     *
     * @param storeMap   ordered map of class -> DerFieldStore (must not be null/empty)
     * @param depth      the nesting depth of the object being constructed
     * @param decodeUnit the per-decode-unit completion sink, or {@code null}
     * @param resolution the endpoint-assigned resolution context (must not be {@code null};
     *                   {@link ResolutionContext#NONE} for a standalone decode)
     */
    DerGetArg(Map<Class<?>, DerFieldStore> storeMap, int depth,
              DeserializationCompletion decodeUnit,
              ResolutionContext resolution) {
        this(storeMap, depth, decodeUnit, resolution, NO_INJECTION);
    }

    /**
     * Canonical constructor additionally carrying the trusted decode-code {@code injected} map
     * (see {@link #injected}). Package-private: only {@link ObjectCodec} threads it in, and only
     * into the ONE target frame -- nested frames use {@link #NO_INJECTION}.
     *
     * @param storeMap   ordered map of class -> DerFieldStore (must not be null/empty)
     * @param depth      the nesting depth of the object being constructed
     * @param decodeUnit the per-decode-unit completion sink, or {@code null}
     * @param resolution the endpoint-assigned resolution context (must not be {@code null})
     * @param injected   the trusted-decoder-populated injection map (must not be {@code null};
     *                   {@link #NO_INJECTION} when nothing is injected)
     */
    DerGetArg(Map<Class<?>, DerFieldStore> storeMap, int depth,
              DeserializationCompletion decodeUnit,
              ResolutionContext resolution,
              Map<String, Object> injected) {
        super(); // As of Inc2 step 6 the protected GetArg() constructor is a no-op
                 // (the SerializablePermission "enableSubclassImplementation" /
                 // Check.check() guard was dropped: idempotency of the final memoizing
                 // get() accessors makes check-then-construct sound even against an
                 // untrusted GetArg, so the subclass-construction permission is no
                 // longer required).
        Objects.requireNonNull(storeMap, "storeMap");
        if (storeMap.isEmpty()) {
            throw new IllegalArgumentException("storeMap must not be empty");
        }
        // Defensive copy preserving insertion order
        this.storeMap = Collections.unmodifiableMap(new LinkedHashMap<>(storeMap));
        this.depth = depth;
        this.decodeUnit = decodeUnit;
        this.resolution = Objects.requireNonNull(resolution, "resolution");
        this.injected = Objects.requireNonNull(injected, "injected");
    }

    /**
     * Package-private: the endpoint-assigned resolution context, reached DIRECTLY by trusted
     * same-package code ({@link ObjectCodec} for nested decode). Not on the public {@code GetArg}
     * surface and not broadcast via {@link #getObjectStreamContext()} -- it holds capabilities.
     */
    ResolutionContext resolution() {
        return resolution;
    }

    /**
     * Package-private: the stream's default class loader, reached DIRECTLY by trusted same-package
     * resolution code ({@link DerProxySerializer}, which hands it to {@code ProxyCodebaseSpi.resolve}).
     * Not on the public {@code GetArg} surface and not broadcast via {@link #getObjectStreamContext()}.
     */
    ClassLoader streamDefaultLoader() {
        return resolution.defaultLoader();
    }

    /**
     * Package-private: the payload format every nested {@code MarshalledInstance} in this decode
     * must carry: always DER, whatever {@link ResolutionContext#requiredPayloadFormat()} names.
     * The format an instance names is the peer's choice, and an instance in another format
     * would later be decoded by that format's codec (for JOSS, a
     * {@code java.io.ObjectInputStream}) with none of this decoder's admission rules; no
     * context may relax that.
     */
    String streamRequiredPayloadFormat() {
        return au.net.zeus.jgdms.der.marshal.MarshalledInstanceRecord.PAYLOAD_FORMAT;
    }

    /** The format every nested {@code MarshalledInstance} must carry; see {@link #streamRequiredPayloadFormat()}. */
    @Override
    public String requiredPayloadFormat() {
        return streamRequiredPayloadFormat();
    }

    /** Package-private: the stream's verifier class loader (see {@link #streamDefaultLoader()}). */
    ClassLoader streamVerifierLoader() {
        return resolution.verifierLoader();
    }

    // =========================================================================
    // AtomicSerial.GetArg base hooks
    // =========================================================================

    /**
     * Resolves the {@link DerFieldStore} for the already-resolved
     * {@code callerClass} (the base performs caller resolution against
     * {@link #serialClasses()}, which is exactly {@code storeMap.keySet()}, so a
     * missing entry indicates a programming error rather than an attacker-driven
     * mismatch).
     */
    private DerFieldStore store(Class<?> callerClass) throws InvalidObjectException {
        DerFieldStore store = storeMap.get(callerClass);
        if (store == null) {
            throw new InvalidObjectException(
                    "DerGetArg: no field store for caller class " + callerClass.getName()
                    + "; registered classes: " + storeMap.keySet());
        }
        return store;
    }

    /**
     * Untyped value hook. Returns the boxed parameter value, or {@link #ABSENT} when the
     * parameter is absent/defaulted. Nested {@code @AtomicSerial} and {@code @AtomicSerial[]}
     * parameters are decoded here (depth-threaded); the base memoizes the result so the decode
     * happens exactly once per parameter.
     *
     * <p>The authority for what a name is, and what it may hold, is the calling class's own
     * serial form ({@link au.net.zeus.jgdms.der.schema.SchemaGenerator#parameter}). Its entries
     * are parameters, like the parameters of a constructor, in a namespace private to the
     * class; they are the serialization contract. No Java field is ever read: a field's type
     * may change, or the field may be refactored away, without changing the contract.
     *
     * <p>A name the class does not declare is not one of its parameters. Whatever the
     * transmitted schema carries under it is not decoded and nothing is constructed from it:
     * the read returns the default, and the bytes are available from
     * {@code GetArg.undeclared(name)} for the class to inspect.
     */
    @Override
    protected Object lookup(Class<?> callerClass, String name) throws IOException {
        DerFieldStore store = store(callerClass);
        AtomicSerial.SerialForm parameter =
                au.net.zeus.jgdms.der.schema.SchemaGenerator.parameter(callerClass, name);
        if (parameter == null || store.isUndeclared(name)) {
            return ABSENT;
        }
        Class<?> bound = parameter.getType();
        // Collection/Map parameter (STD-006 §3.8): decode lazily, threading depth so nested
        // @AtomicSerial / nested-collection elements share the cumulative MAX_NESTING guard.
        if (store.isCollection(name)) {
            try {
                // The element bound means nothing unless the parameter is this kind of
                // container: refuse a re-declared kind first.
                String wireType = store.collectionWireType(name);
                requireParameterAdmitsShape(callerClass, name, bound,
                                            ObjectCodec.WireShape.of(wireType));
                // The DECLARED element type(s), from the parameter's own type arguments, are
                // threaded into the per-element pre-construction admission gate (security
                // review R2 F1): a Collection<Concrete>/Map<K,V> element rejects a foreign
                // wire-named serializer before its ctor runs. A parameter declared as a
                // supertype (Object, Iterable) has no type arguments: elements at Object.class.
                Type[] elem = elementBounds(parameter);
                return ObjectCodec.decodeCollection(
                        store.rawCollection(name),
                        wireType,
                        depth, decodeUnit, resolution,
                        bound,
                        elem[0], elem[1]);
            } catch (DerException e) {
                throw nested("failed to decode collection parameter", name, e);
            } catch (ClassNotFoundException e) {
                throw nested("class not found decoding collection parameter", name, e);
            }
        }
        // Nested @AtomicSerial[] array parameter: decode lazily (STD-008 sec.17.2).
        // Check BEFORE isNested (different wrapper type); depth is threaded so the
        // cumulative MAX_NESTING guard applies per element.
        if (store.isNestedArray(name)) {
            try {
                // The parameter's DECLARED component type is the per-element pre-construction
                // admission bound (security review R2). The WIRE component class name still
                // drives array allocation; the declared component type gates which wire-named
                // leaf each element may reconstruct. A parameter that is not an array is
                // refused before any element is decoded; one declared as a supertype of
                // arrays (Object) bounds its elements at Object.class.
                requireParameterAdmitsShape(callerClass, name, bound,
                                            ObjectCodec.WireShape.ARRAY);
                Class<?> expectedComponent =
                        bound.isArray() ? bound.getComponentType() : Object.class;
                return ObjectCodec.decodeNestedArray(
                        store.rawNestedArray(name),
                        store.nestedArrayComponentClassName(name),
                        expectedComponent,
                        depth, decodeUnit, resolution);
            } catch (DerException e) {
                throw nested("failed to decode nested @AtomicSerial[] parameter", name, e);
            } catch (ClassNotFoundException e) {
                throw nested("class not found decoding nested array parameter", name, e);
            }
        }
        // Nested @AtomicSerial parameter: decode lazily (STD-008 sec.16). The store
        // holds the raw TLV bytes; ObjectCodec.decodeNested does the actual decode
        // here in der.object so that der.getarg stays cycle-free.
        if (store.isNested(name)) {
            try {
                // The parameter's DECLARED type is the pre-construction admission bound
                // (security review R2): a concrete/narrowly-typed parameter (e.g. an
                // X500Principal) rejects a foreign wire-named @AtomicSerial/serializer BEFORE
                // its ctor runs, while a legitimate @Serializer/Resolve substitution still
                // decodes. A genuinely Object/broad-interface parameter is the documented
                // residual. A parameter declared as a container must not arrive as a single
                // record: a wire-named collection class would pass clause 1 and carry
                // unbounded elements of its own.
                requireParameterAdmitsShape(callerClass, name, bound,
                                            ObjectCodec.WireShape.RECORD);
                return ObjectCodec.decodeNested(store.rawNested(name), bound,
                                                depth, decodeUnit, resolution);
            } catch (DerException e) {
                throw nested("failed to decode nested @AtomicSerial parameter", name, e);
            } catch (ClassNotFoundException e) {
                throw nested("class not found decoding nested parameter", name, e);
            }
        }
        // Plain parameter: ABSENT (decode-free) when absent/defaulted, else the decoded
        // value. defaulted() already treats a null map value as absent, so a present
        // non-nested value is never null here.
        if (store.defaulted(name)) {
            return ABSENT;
        }
        // An enum arrives as its constant's name; its class is the one this parameter declares.
        return au.net.zeus.jgdms.der.getarg.EnumName.resolveDeclared(
                store.get(name, null), bound,
                "parameter '" + name + "' of " + callerClass.getName());
    }

    /**
     * Decode free presence hook. A name the calling class does not declare is not one of its
     * parameters, so it is always defaulted.
     *
     * @return true if defaulted.
     */
    protected boolean isDefaulted(Class<?> callerClass, String name) throws IOException {
        return au.net.zeus.jgdms.der.schema.SchemaGenerator.parameter(callerClass, name) == null
                || store(callerClass).defaulted(name);
    }

    /**
     * The complete DER TLV the transmitted schema carries under {@code name} for
     * {@code callerClass} when the class does not declare a parameter of that name, or
     * {@code null}. The bytes were never decoded.
     */
    @Override
    protected byte[] undeclaredBytes(Class<?> callerClass, String name) throws IOException {
        return store(callerClass).rawUndeclared(name);
    }

    /**
     * Returns a value injected by trusted decode code, or {@code null} if none.
     *
     * <p><b>DC-1 (WIRE-DISJOINT).</b> This reads ONLY the {@link #injected} map, which is
     * populated exclusively by {@link ObjectCodec#decodeProxy} from the receiver's local decode
     * intent -- NEVER the positional wire {@link DerFieldStore} consulted by {@link #lookup}. A
     * hostile peer that transmits a schema declaring a real wire field named identically to an
     * injection key has that field land in the {@code DerFieldStore} (reachable only via
     * {@code get}) and IGNORED here: {@code getInjected} never consults {@code storeMap}. The
     * transmitted schema/data can therefore neither populate nor influence what this returns.
     */
    @Override
    public Object getInjected(String name) {
        return injected.get(name);
    }

    /**
     * Refuses, before anything inside it is decoded, a wire shape that the declared parameter
     * type cannot hold.
     *
     * <p>Decode always uses the schema that travelled with the data, so the peer chooses the
     * wire type of every parameter. That schema is the sender's contract and no exception is
     * made for it; the receiver compares it with its own. The kind of a parameter is part of
     * the class's contract: a parameter may be added, dropped or re-declared as a supertype,
     * but an array may not become a list, nor a single value a container. A peer that sends a
     * different kind is in breach of the contract, and this is where the decoder says so.
     * Without the check, an {@code X500Principal} parameter sent as a list, a map or an array
     * has no declared element type, its elements are bounded only by {@code Object}, and every
     * wire-named element is constructed before the constructor's own type check sees the
     * container. In the other direction, a {@code Set} parameter sent as one nested record
     * would let the peer name a general-purpose {@code @AtomicSerial} collection class, which
     * the gate admits because it is a {@code Set}, carrying unbounded elements of its own.
     *
     * <p>A parameter declared as a supertype that can hold the shape ({@code Object},
     * {@code Collection} for a list) admits it: that is the residual the gate documents for
     * broadly-typed slots, and the constructor is expected to check what it receives.
     *
     * @param bound the declared parameter type
     */
    private static void requireParameterAdmitsShape(Class<?> callerClass, String name,
                                                    Class<?> bound,
                                                    ObjectCodec.WireShape wireShape)
            throws InvalidObjectException {
        if (ObjectCodec.slotAdmitsShape(bound, wireShape)) {
            return;
        }
        throw new InvalidObjectException(
                "DerGetArg: the transmitted schema declares parameter '" + name + "' of "
                + callerClass.getName() + " as a " + wireShape + ", which is not admissible: "
                + "the receiver declares it as " + bound.getName()
                + " (fail-closed before anything inside it is constructed)");
    }

    /**
     * The admission bounds for the elements of a collection or map parameter, taken from the
     * type arguments its serial-form entry declares. Returns {@code [keyType, valueType]}:
     * <ul>
     *   <li>a {@code Map} parameter with two type arguments &rarr;
     *       {@code [K, V]};</li>
     *   <li>a {@code Collection} parameter with one type argument &rarr;
     *       {@code [Object.class, E]};</li>
     *   <li>a parameter with no type arguments (one declared as a supertype such as
     *       {@code Object}) &rarr; {@code [Object.class, Object.class]}.</li>
     * </ul>
     * An {@code Object.class} argument is the explicit declaration of an element of any type.
     * The types are handed on whole, so an element that is itself a collection or map carries
     * its own type arguments to the decoder.
     */
    private static Type[] elementBounds(AtomicSerial.SerialForm parameter) {
        Type[] args = parameter.getTypeArguments();
        if (args.length == 2 && Map.class.isAssignableFrom(parameter.getType())) {
            return new Type[] { args[0], args[1] };
        }
        if (args.length == 1 && Collection.class.isAssignableFrom(parameter.getType())) {
            return new Type[] { Object.class, args[0] };
        }
        return new Type[] { Object.class, Object.class };
    }

    private static InvalidObjectException nested(String what, String name, Throwable cause) {
        InvalidObjectException ioe = new InvalidObjectException(
                "DerGetArg: " + what + " '" + name + "': " + cause.getMessage());
        ioe.initCause(cause);
        return ioe;
    }

    // =========================================================================
    // AtomicSerial.GetArg metadata methods
    // =========================================================================

    /**
     * Returns the set of {@code @AtomicSerial} classes whose field stores are held
     * by this {@code DerGetArg}, in insertion order (superclass-first, leaf-last).
     *
     * @return array of registered classes
     */
    @Override
    public Class[] serialClasses() {
        return storeMap.keySet().toArray(new Class[0]);
    }

    /**
     * Returns the decode-unit context for this object stream.
     *
     * <p>When this {@code DerGetArg} was constructed with a decode-unit completion token
     * (the JERI/DER stream path), the returned collection holds a single
     * {@link DeserializationCompletion} element: a decoded DGC live reference (e.g.
     * {@code net.jini.jeri.BasicObjectEndpoint}) registers its batched {@code dirty}
     * callback on it, to be fired when the decode unit completes and before the stream is
     * acknowledged. Otherwise the collection is empty.
     */
    @Override
    public Collection getObjectStreamContext() {
        return decodeUnit == null
                ? Collections.emptyList()
                : Collections.singletonList(decodeUnit);
    }
}
