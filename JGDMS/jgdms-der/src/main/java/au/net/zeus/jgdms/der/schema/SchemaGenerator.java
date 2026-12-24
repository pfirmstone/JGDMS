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

package au.net.zeus.jgdms.der.schema;

import au.net.zeus.jgdms.der.DerException;
import au.net.zeus.jgdms.der.getarg.CollectionWireTypes;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.MarshalDelegate;
import org.apache.river.api.io.MarshalDelegates;

import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Collections;

/**
 * Generates an {@link AtomicSerialSchemaRecord} from a single Object-rooted
 * {@code @AtomicSerial} class (Phase 4.2 -- no hierarchy, no parent hash) or a
 * complete linked chain from a leaf class through all {@code @AtomicSerial}
 * ancestors (Phase 4.3 -- see {@link #generateChain(Class)}).
 *
 * <h2>Usage -- single class</h2>
 * <pre>{@code
 * AtomicSerialSchemaRecord record = SchemaGenerator.generate(MyClass.class);
 * }</pre>
 *
 * <h2>Usage -- hierarchy chain (Phase 4.3)</h2>
 * <pre>{@code
 * SchemaChain.Result result = SchemaGenerator.generateChain(LeafClass.class);
 * // result.chain() is leaf-first, root-last; each record's parentSchemaHash
 * // points to its parent's digest.
 * }</pre>
 *
 * <h2>Type mapping (Java type -> wireType string)</h2>
 * <table border="1">
 *   <caption>Supported type mappings</caption>
 *   <tr><th>Java type</th><th>wireType string</th><th>DER encoding</th></tr>
 *   <tr><td>{@code boolean} / {@link Boolean}</td><td>{@code "boolean"}</td><td>BOOLEAN</td></tr>
 *   <tr><td>{@code byte} / {@link Byte}</td><td>{@code "byte"}</td><td>INTEGER</td></tr>
 *   <tr><td>{@code short} / {@link Short}</td><td>{@code "short"}</td><td>INTEGER</td></tr>
 *   <tr><td>{@code int} / {@link Integer}</td><td>{@code "int"}</td><td>INTEGER</td></tr>
 *   <tr><td>{@code long} / {@link Long}</td><td>{@code "long"}</td><td>INTEGER</td></tr>
 *   <tr><td>{@link String}</td><td>{@code "java.lang.String"}</td><td>UTF8String</td></tr>
 *   <tr><td>{@code byte[]}</td><td>{@code "byte[]"}</td><td>OCTET STRING</td></tr>
 * </table>
 *
 * <h2>Unsupported types</h2>
 * <p>Any type not in the table above (including {@code char}, {@code float},
 * {@code double}, and any Object type other than {@link String} and {@code byte[]})
 * causes {@link DerException} to be thrown naming the unsupported type.
 * {@code float}, {@code double}, {@code char} are supported as of STD-008 sec.17.3
 * (S7.6 deferral lifted) with strict canonical encodings -- see
 * {@code ObjectCodec.encodeValue} and {@code WireTypes.decode}.
 *
 * <h2>Determinism</h2>
 * <p>
 * Re-generating from the same class always produces a byte-identical schema record
 * (and therefore an identical {@link AtomicSerialSchemaRecord#schemaDigest()}).
 * Field order comes from {@code serialForm()} order; no maps or sets are used
 * in the field-definition path.
 *
 * <h2>Root class requirement ({@link #generate})</h2>
 * <p>
 * {@link #generate(Class)} is for classes whose direct parent is {@code Object} (no
 * {@code parentSchemaHash} field). Use {@link #generateChain(Class)} for hierarchy support.
 */
public final class SchemaGenerator {

    /**
     * The wire type of an array of each boxed type (STD-008 sec.17.2). The names say
     * what the array holds, not which Java class holds it.
     */
    private static final Map<Class<?>, String> BOXED_ARRAY_TYPES = Map.of(
            Boolean.class, "array:nullable:boolean",
            Byte.class, "array:nullable:byte",
            Short.class, "array:nullable:short",
            Integer.class, "array:nullable:int",
            Long.class, "array:nullable:long",
            Float.class, "array:nullable:float",
            Double.class, "array:nullable:double",
            Character.class, "array:nullable:char");

    private SchemaGenerator() {
        throw new AssertionError("no instances");
    }

    /**
     * Generates an {@link AtomicSerialSchemaRecord} for a single Object-rooted
     * {@code @AtomicSerial} class.
     *
     * <p>Invokes {@code declaringClass.serialForm()} reflectively to obtain the
     * ordered field list. Each {@link AtomicSerial.SerialForm} entry is mapped to
     * an {@link AtomicSerialFieldDef} using the type mapping table above.
     *
     * @param atomicSerialClass the {@code @AtomicSerial} class to generate for;
     *                          must have a {@code public static SerialForm[] serialForm()}
     *                          method; must extend {@code Object} directly (for Phase 4.1/4.2)
     * @return an {@link AtomicSerialSchemaRecord} for the class, with no parent hash
     * @throws DerException         if {@code serialForm()} cannot be invoked, returns
     *                              {@code null}, or contains a field with an unsupported type
     * @throws NullPointerException if {@code atomicSerialClass} is {@code null}
     */
    public static AtomicSerialSchemaRecord generate(Class<?> atomicSerialClass)
            throws DerException {
        Objects.requireNonNull(atomicSerialClass, "atomicSerialClass");

        // A @Stateless @AtomicSerial class (e.g. a trivial preferred-class subclass such as
        // net.jini.id.UuidFactory$Impl, or a no-extra-state Throwable like LeaseException)
        // "has no arguments, Objects or data to write to the stream" and, per the annotation
        // contract, implements neither serialize(PutArg) nor serialForm(). It contributes an
        // empty namespace (no fields); the codec must not require serialForm() from it.
        AtomicSerial.SerialForm[] serialForm =
                atomicSerialClass.isAnnotationPresent(AtomicSerial.Stateless.class)
                        ? new AtomicSerial.SerialForm[0]
                        : invokeSerialForm(atomicSerialClass);

        List<AtomicSerialFieldDef> fields = new ArrayList<>(serialForm.length);
        for (AtomicSerial.SerialForm sf : serialForm) {
            String wireName = sf.getName();   // ObjectStreamField.getName()
            // Collection/Map parameters get their element/key/value wire-type(s) by the
            // element-derivation RULE (memo §3) over the type arguments the SerialForm entry
            // declares. No Java field is read: the serial form is the contract.
            String wireType = deriveFieldWireType(sf, atomicSerialClass);
            fields.add(new AtomicSerialFieldDef(wireName, wireType));
        }

        // Root record: no parentSchemaHash (parent is Object)
        return new AtomicSerialSchemaRecord(
                atomicSerialClass.getName(),
                (byte[]) null,
                fields);
    }

    /**
     * Generates a fully-linked {@link SchemaChain.Result} for a leaf class and
     * all of its {@code @AtomicSerial} ancestors up to (but not including)
     * {@code Object}.
     *
     * <h2>Walk order</h2>
     * <p>The method walks the superclass chain from {@code leafClass} up to
     * {@code Object}, collecting each class that is annotated with
     * {@code @AtomicSerial}. In Phase 4.3 every class in the hierarchy is
     * {@code @AtomicSerial}, so the collected list is: leaf, ..., root (the
     * first {@code @AtomicSerial} class below {@code Object}).
     *
     * <p>The collected list (leaf-first) is passed to
     * {@link SchemaChain#linkAndGetLeafDigest(List)} which processes it
     * root-to-leaf, setting each record's {@code parentSchemaHash} to the digest
     * of the next record up the chain. The result is:
     * <ul>
     *   <li>The root record has no {@code parentSchemaHash} (parent is {@code Object}).</li>
     *   <li>Each child record's {@code parentSchemaHash} = SHA-256 of its parent record.</li>
     *   <li>The leaf digest therefore commits the entire ancestor chain.</li>
     * </ul>
     *
     * <h2>Returned chain order</h2>
     * <p>The {@link SchemaChain.Result#chain()} list is <b>leaf-first, root-last</b>,
     * matching the input convention of {@link SchemaChain#linkAndGetLeafDigest}.
     * {@link au.net.zeus.jgdms.der.object.ObjectCodec#encodeHierarchy} and
     * {@code decodeHierarchy} both work with <b>superclass-first (root-first)</b> order
     * for the on-wire SEQUENCE arrangement; callers must reverse the chain if needed.
     *
     * @param leafClass the leaf {@code @AtomicSerial} class to generate for
     * @return a fully-linked chain, leaf-first
     * @throws DerException         if any class in the hierarchy lacks a
     *                              {@code serialForm()} or contains an unsupported type
     * @throws NullPointerException if {@code leafClass} is {@code null}
     */
    public static SchemaChain.Result generateChain(Class<?> leafClass) throws DerException {
        Objects.requireNonNull(leafClass, "leafClass");
        // The schema chain is a pure, immutable function of the class (its hierarchy + each class's
        // static serialForm()), so memoise it per class: this removes the per-object reflection
        // (serialForm) and SHA-256 (schema digests) cost from the marshalling hot path. Failures
        // are deterministic per class and are cached too (as the message) and re-thrown fresh.
        Object v = CHAIN_CACHE.get(leafClass);
        if (v instanceof CachedChain c) {
            return c.result;
        }
        throw new DerException((String) v);
    }

    /**
     * Each class's own serial-form parameters by name, memoised per class. A class whose
     * {@code serialForm()} cannot be read ({@link DerException}) declares no parameters. Any
     * other failure propagates and is not cached.
     */
    /** Per class: its parameter map, or the {@link DerException} that reading it raised. */
    private static final ClassValue<Object> PARAMETERS = new ClassValue<>() {
        @Override
        protected Object computeValue(Class<?> type) {
            // Only a class that declares no serialForm() of its own declares no parameters: a
            // @Stateless class, or a subclass that adds nothing. An inherited serialForm() is
            // the ancestor's contract, in the ancestor's namespace, not this class's.
            if (type.isAnnotationPresent(AtomicSerial.Stateless.class) || !declaresSerialForm(type)) {
                return Collections.emptyMap();
            }
            // A serialForm() that exists but cannot be read is NOT "declares nothing": that
            // would build the object from defaults. It is refused (fail closed).
            try {
                Map<String, AtomicSerial.SerialForm> byName = new java.util.HashMap<>();
                for (AtomicSerial.SerialForm sf : invokeSerialForm(type)) {
                    requireDeclaredTypeArguments(sf, type);
                    byName.put(sf.getName(), sf);
                }
                return Collections.unmodifiableMap(byName);
            } catch (DerException e) {
                return e;
            }
        }
    };

    private static boolean declaresSerialForm(Class<?> type) {
        try {
            type.getDeclaredMethod("serialForm");
            return true;
        } catch (NoSuchMethodException e) {
            return false;
        }
    }

    /**
     * The parameters the receiver's OWN {@code serialForm()} declares for {@code declaring},
     * by name. Empty for a class that declares no {@code serialForm()} of its own.
     *
     * @throws DerException if the class declares a {@code serialForm()} that cannot be read,
     *         or a collection or map parameter without its type arguments
     */
    @SuppressWarnings("unchecked")
    public static Map<String, AtomicSerial.SerialForm> parameters(Class<?> declaring)
            throws DerException {
        Objects.requireNonNull(declaring, "declaring");
        Object v = PARAMETERS.get(declaring);
        if (v instanceof DerException e) {
            DerException de = new DerException(e.getMessage());
            de.initCause(e);
            throw de;
        }
        return (Map<String, AtomicSerial.SerialForm>) v;
    }

    /**
     * The parameter the receiver's OWN {@code serialForm()} declares under {@code name} for
     * {@code declaring}, or {@code null} when that class declares no such parameter.
     *
     * <p>The serial form is the class's serialization contract: its entries are parameters,
     * like the parameters of a constructor, in a namespace private to the declaring class.
     * They are not fields. The class's Java fields may change type, or be refactored away,
     * without changing the contract; a parameter may be added, dropped, or re-declared as a
     * supertype, but its kind may not change (an array may not become a list). A decoder
     * therefore takes a parameter's type, and a collection's element types, from here and
     * never from a Java field that happens to share its name. A name that is not declared
     * here is not a parameter of the class at all.
     *
     * @param declaring the class whose own serial form is consulted (not its ancestors')
     * @param name      the parameter name
     * @return the declared parameter, or {@code null}
     * @throws DerException as {@link #parameters(Class)}
     */
    public static AtomicSerial.SerialForm parameter(Class<?> declaring, String name)
            throws DerException {
        return parameters(declaring).get(name);
    }

    /**
     * The canonical encoding of {@link #generateChain(Class)}'s chain: the concatenation of
     * each record's {@link AtomicSerialSchemaRecord#encode()} in leaf-first order (STD-006
     * S7.8 "Schema chain encoding"). It is a pure function of the chain, so it is memoised
     * per class beside the chain itself and re-encoding it per marshalled object is avoided.
     * Each call returns a fresh copy; the cached array is never exposed.
     *
     * @param leafClass the leaf {@code @AtomicSerial} class
     * @return a fresh copy of the encoded chain bytes
     * @throws DerException         under the same conditions as {@link #generateChain(Class)}
     * @throws NullPointerException if {@code leafClass} is {@code null}
     */
    public static byte[] generateChainBytes(Class<?> leafClass) throws DerException {
        Objects.requireNonNull(leafClass, "leafClass");
        Object v = CHAIN_CACHE.get(leafClass);
        if (v instanceof CachedChain c) {
            return c.chainBytes().clone();
        }
        throw new DerException((String) v);
    }

    /**
     * Whether {@code candidate} is byte-for-byte the canonical chain encoding that this
     * node generates for {@code leafClass}. The comparison is AGAINST the cached, locally
     * generated value; {@code candidate} (which may have come from the wire) is never stored.
     * A class with no usable chain (not {@code @AtomicSerial}, bad {@code serialForm()}) is
     * simply "not equal", so callers fall back to the full decode path.
     *
     * @param leafClass the locally resolved leaf class
     * @param candidate the bytes to compare (not retained, not modified)
     * @return {@code true} only if {@code candidate} equals the local canonical chain bytes
     * @throws NullPointerException if either argument is {@code null}
     */
    public static boolean chainBytesEqual(Class<?> leafClass, byte[] candidate) {
        Objects.requireNonNull(leafClass, "leafClass");
        Objects.requireNonNull(candidate, "candidate");
        Object v = CHAIN_CACHE.get(leafClass);
        return v instanceof CachedChain c && Arrays.equals(c.chainBytes(), candidate);
    }

    /**
     * A locally generated chain that has been through the single chain-decode path
     * ({@link SchemaChain#decodeChain}: chain ceilings, Merkle cross-check, completeness),
     * with its leaf digest. Handed out only by {@link #verifiedLocalChain}.
     *
     * @param records    the verified records, leaf-first (immutable)
     * @param leafDigest SHA-256 over the leaf record (a fresh copy per hand-out)
     */
    public record VerifiedChain(List<AtomicSerialSchemaRecord> records, byte[] leafDigest) {}

    /**
     * If {@code candidate} is byte-for-byte the canonical chain this node generates for
     * {@code leafClass}, returns that chain verified through {@link SchemaChain#decodeChain}
     * (done once per class and cached with it; the cached value is derived only from the
     * locally generated bytes, never from {@code candidate}). Otherwise returns {@code null}
     * and the caller verifies {@code candidate} itself. This lets the ENCODE direction skip
     * re-parsing and re-hashing a chain it generated moments earlier, without weakening the
     * loud local failure on a chain that would breach a ceiling: an unverifiable local chain
     * throws here every time (failures are not cached).
     *
     * @param leafClass the leaf class the chain is expected to describe
     * @param candidate the chain bytes to compare (not retained, not modified)
     * @param context   caller name for the error-message prefix on verification failure
     * @return the verified chain, or {@code null} if {@code candidate} is not the local chain
     * @throws DerException         if the local chain itself fails verification
     * @throws NullPointerException if any argument is {@code null}
     */
    public static VerifiedChain verifiedLocalChain(Class<?> leafClass, byte[] candidate,
                                                   String context) throws DerException {
        Objects.requireNonNull(leafClass, "leafClass");
        Objects.requireNonNull(candidate, "candidate");
        Objects.requireNonNull(context, "context");
        Object v = CHAIN_CACHE.get(leafClass);
        if (!(v instanceof CachedChain c) || !Arrays.equals(c.chainBytes(), candidate)) {
            return null;
        }
        VerifiedChain vc = c.verified;
        if (vc == null) {
            List<AtomicSerialSchemaRecord> records =
                    List.copyOf(SchemaChain.decodeChain(c.chainBytes(), context));
            vc = new VerifiedChain(records, c.result.leafDigest().clone());
            c.verified = vc;
        }
        return new VerifiedChain(vc.records(), vc.leafDigest().clone());
    }

    /**
     * A memoised chain plus (lazily) its canonical encoding and its verified parse.
     * Holds only values generated locally from the class; nothing received from the wire
     * is ever stored here.
     */
    private static final class CachedChain {
        final SchemaChain.Result result;
        private volatile byte[] chainBytes;
        volatile VerifiedChain verified;

        CachedChain(SchemaChain.Result result) { this.result = result; }

        byte[] chainBytes() {
            byte[] b = chainBytes;
            if (b == null) {
                java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
                for (AtomicSerialSchemaRecord record : result.chain()) {
                    byte[] encoded = record.encode();
                    buf.write(encoded, 0, encoded.length);
                }
                b = buf.toByteArray();
                chainBytes = b;
            }
            return b;
        }
    }

    /** Memoised {@link #generateChain}: a {@link CachedChain} on success, the failure message otherwise. */
    private static final ClassValue<Object> CHAIN_CACHE = new ClassValue<Object>() {
        @Override
        protected Object computeValue(Class<?> type) {
            try {
                return new CachedChain(generateChainUncached(type));
            } catch (DerException e) {
                return e.getMessage() != null ? e.getMessage() : e.toString();
            }
        }
    };

    private static SchemaChain.Result generateChainUncached(Class<?> leafClass) throws DerException {
        // Walk from leaf up to Object, collecting @AtomicSerial classes (leaf-first)
        List<AtomicSerialSchemaRecord> rawRecords = new ArrayList<>();
        Class<?> current = leafClass;
        while (current != null && current != Object.class) {
            if (current.isAnnotationPresent(AtomicSerial.class)) {
                // Generate this class's schema record (no parentSchemaHash yet --
                // SchemaChain.linkAndGetLeafDigest will set them)
                rawRecords.add(generate(current));
            }
            current = current.getSuperclass();
        }

        if (rawRecords.isEmpty()) {
            throw new DerException(
                    "SchemaGenerator.generateChain: no @AtomicSerial classes found "
                    + "in hierarchy rooted at " + leafClass.getName());
        }

        // rawRecords is leaf-first; SchemaChain.linkAndGetLeafDigest expects leaf-first
        return SchemaChain.linkAndGetLeafDigest(rawRecords);
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    /**
     * Invokes {@code serialForm()} reflectively on {@code clazz}.
     *
     * @throws DerException if the method cannot be found, invoked, or returns null
     */
    private static AtomicSerial.SerialForm[] invokeSerialForm(Class<?> clazz)
            throws DerException {
        MarshalDelegate delegate = MarshalDelegates.delegateFor(clazz);
        if (delegate != null) {
            // In-package dispatch: the class's own serialForm() with no reflection
            // into its package-private members; reflection below is the fallback.
            AtomicSerial.SerialForm[] forms = delegate.serialForm(clazz);
            if (forms == null) {
                throw new DerException(
                        "SchemaGenerator: serialForm() on " + clazz.getName()
                        + " returned null");
            }
            return forms;
        }
        Method method;
        try {
            method = clazz.getMethod("serialForm");
        } catch (NoSuchMethodException ex) {
            throw new DerException(
                    "SchemaGenerator: class " + clazz.getName()
                    + " has no public static serialForm() method");
        }
        String sv = MarshalDelegates.strictBlockClass(clazz, "serialForm()");
        if (sv != null) throw new DerException(sv);
        try {
            Object result = method.invoke(null);
            if (result == null) {
                throw new DerException(
                        "SchemaGenerator: serialForm() on " + clazz.getName()
                        + " returned null");
            }
            return (AtomicSerial.SerialForm[]) result;
        } catch (java.lang.reflect.InvocationTargetException ex) {
            Throwable cause = ex.getCause();
            DerException de = new DerException(
                    "SchemaGenerator: serialForm() on " + clazz.getName()
                    + " threw " + cause);
            de.initCause(cause);
            throw de;
        } catch (IllegalAccessException ex) {
            throw new DerException(
                    "SchemaGenerator: cannot invoke serialForm() on "
                    + clazz.getName(), ex);
        }
    }

    /**
     * Maps a Java {@link Class} to its canonical wireType string.
     *
     * <h3>Type mapping (extended for B1 inc-3)</h3>
     * <table border="1">
     *   <caption>Supported type mappings</caption>
     *   <tr><th>Java type</th><th>wireType string</th></tr>
     *   <tr><td>{@code boolean}/{@link Boolean}</td><td>{@code "boolean"}</td></tr>
     *   <tr><td>{@code byte}/{@link Byte}</td><td>{@code "byte"}</td></tr>
     *   <tr><td>{@code short}/{@link Short}</td><td>{@code "short"}</td></tr>
     *   <tr><td>{@code int}/{@link Integer}</td><td>{@code "int"}</td></tr>
     *   <tr><td>{@code long}/{@link Long}</td><td>{@code "long"}</td></tr>
     *   <tr><td>{@link String}</td><td>{@code "java.lang.String"}</td></tr>
     *   <tr><td>{@code byte[]}</td><td>{@code "byte[]"} (UNCHANGED -- OCTET STRING)</td></tr>
     *   <tr><td>{@code @AtomicSerial} type</td><td>{@code "@AtomicSerial"}</td></tr>
     *   <tr><td>any enum type</td><td>{@code "enum"} (the constant's name; no class name)</td></tr>
     *   <tr><td>{@code T[]} (not {@code byte[]})</td>
     *       <td>{@code "array:<componentWireType>"} for single-dim arrays;
     *           multi-dim rejected with {@link DerException}</td></tr>
     *   <tr><td>an array of a boxed type, e.g. {@code Integer[]} or {@code Byte[]}</td>
     *       <td>{@code "array:nullable:<primitive name>"}, e.g.
     *           {@code "array:nullable:int"} for {@code Integer[]}</td></tr>
     * </table>
     *
     * @param javaType  the type reported by {@code SerialForm.getType()}
     * @param declaring the declaring class (for error messages)
     * @return the wireType string
     * @throws DerException if the type is unsupported or multi-dimensional
     */
    public static String toWireType(Class<?> javaType, Class<?> declaring)
            throws DerException {
        if (javaType == boolean.class || javaType == Boolean.class) return "boolean";
        if (javaType == byte.class    || javaType == Byte.class)    return "byte";
        if (javaType == short.class   || javaType == Short.class)   return "short";
        if (javaType == int.class     || javaType == Integer.class) return "int";
        if (javaType == long.class    || javaType == Long.class)    return "long";
        if (javaType == String.class)                               return "java.lang.String";
        if (javaType == Class.class)                                return "java.lang.Class";

        // byte[] is UNCHANGED: OCTET STRING, NOT promoted to "array:byte".
        // This preserves the existing compact encoding and back-compat (STD-008 sec.17.2).
        if (javaType == byte[].class)                               return "byte[]";

        // Nested @AtomicSerial object field (STD-008 sec.16): the runtime class
        // travels in the embedded schema so the marker need not name the class.
        if (javaType.isAnnotationPresent(AtomicSerial.class))       return "@AtomicSerial";

        // Enum fields (STD-008 sec.17.1): encode by NAME for version-stability.
        // Must be checked BEFORE the array check since enum types are not arrays.
        // The wire type names no class: the receiver takes it from its own declaration.
        if (javaType.isEnum()) return "enum";

        // Array fields (STD-008 sec.17.2): one level of array only.
        // byte[] is handled above (OCTET STRING); reaching here means component != byte.
        if (javaType.isArray()) {
            Class<?> componentType = javaType.getComponentType();
            // Integer[] and int[] are different types to the receiver, and only
            // Integer[] can hold null.
            String boxedArray = BOXED_ARRAY_TYPES.get(componentType);
            if (boxedArray != null) {
                return boxedArray;
            }
            String componentWireType = toWireType(componentType, declaring);
            // Reject multi-dimensional arrays (array-of-array)
            if (componentWireType.startsWith("array:")) {
                throw new DerException(
                        "SchemaGenerator: multi-dimensional arrays are not yet supported"
                        + " (type " + javaType.getName() + " in class "
                        + declaring.getName() + "); inc-3 supports one level only");
            }
            // Reject array:byte (ambiguous with the byte[] -> OCTET STRING mapping above).
            // This path is actually unreachable because byte.class produces "byte" and
            // byte[].class is handled before the isArray() check -- but guard it explicitly
            // for fail-secure clarity.
            if (componentWireType.equals("byte")) {
                throw new DerException(
                        "SchemaGenerator: array:byte is not supported (ambiguous with the"
                        + " byte[] -> OCTET STRING mapping) in class "
                        + declaring.getName()
                        + "; use byte[] directly for octet strings");
            }
            // For @AtomicSerial component arrays, embed the component class name so
            // the decode side can instantiate the correct array type without the field's
            // declared Java type (which is not available from the schema alone).
            if (componentWireType.equals("@AtomicSerial")) {
                return "array:@AtomicSerial:" + componentType.getName();
            }
            return "array:" + componentWireType;
        }

        // STD-008 sec.17.3 lifted the S7.6 deferral with strict canonicalization
        // (Entry-matching determinism: the wire MUST be byte-identical for the same value
        // across all senders -- encoder canonicalizes; decoder rejects non-canonical).
        if (javaType == float.class  || javaType == Float.class)     return "float";
        if (javaType == double.class || javaType == Double.class)    return "double";
        if (javaType == char.class   || javaType == Character.class) return "char";

        // A non-@AtomicSerial type with a registered DER replacement serializer
        // (e.g. java.security.AccessControlContext) is admitted as a nested
        // @AtomicSerial: the serializer (which IS @AtomicSerial) is substituted at
        // encode time and its schema travels in the embedded record.
        if (au.net.zeus.jgdms.der.serial.DerReplacer.isRegistered(javaType)) {
            return "@AtomicSerial";
        }

        // A field declared as an interface or abstract class is a polymorphic slot: it
        // cannot itself be the runtime type, and its runtime value's concrete
        // @AtomicSerial class travels in the embedded schema -- exactly as for a nested
        // @AtomicSerial field (the marker need not name a class). It is encoded as
        // "@AtomicSerial": encodeNested uses value.getClass(), and at decode the embedded
        // chain supplies the concrete class while the declared interface/abstract type is
        // used only for the constructor's assignability check. The runtime value MUST be
        // @AtomicSerial (or carry a registered serializer), else encodeNested fails fast.
        // (A CONCRETE non-@AtomicSerial type is a single fixed type, not a polymorphic
        // slot, so it is still rejected below.) This is what lets a live remote reference
        // -- e.g. net.jini.jeri.BasicObjectEndpoint, whose 'ep' field is declared as the
        // Endpoint interface -- travel on the DER wire (JGDMS-STD-008 sec.16).
        if (javaType.isInterface()
                || java.lang.reflect.Modifier.isAbstract(javaType.getModifiers())) {
            return "@AtomicSerial";
        }

        // Any other type -- not guessed, clear error
        throw new DerException(
                "SchemaGenerator: unsupported serial field type " + javaType.getName()
                + " in class " + declaring.getName()
                + ". Supported types: boolean, byte, short, int, long, "
                + "java.lang.String, byte[], @AtomicSerial, enum types, single-dim arrays");
    }

    // =========================================================================
    // Element-derivation RULE (memo §3, §8.3 -- Option A, zero SerialForm API change)
    // =========================================================================

    /**
     * The {@code Any} element wire-type token (memo §4): the rule's total, well-defined outcome for
     * a genuinely unresolvable declared element type (a raw collection, {@code Set<?>},
     * {@code Set<Object>}, {@code Set<? super X>}, or a type-variable {@code Set<T>}; E10--E14).
     * Kept as a constant here so {@code toWireType(Type,...)} and the {@code ObjectCodec}/{@code AnyCodec}
     * decode path agree on the exact token string.
     */
    public static final String ANY = "any";

    /**
     * Derives one serial-form parameter's wire-type, from the parameter's own declaration and
     * nothing else. For a {@code Collection}/{@code Map} parameter this applies the
     * element-derivation RULE (memo §3) over the type arguments the {@code SerialForm} entry
     * declares; for every other parameter it uses the raw-{@link Class} mapping
     * {@link #toWireType(Class, Class)}.
     *
     * <p>The serial form is the class's serialization contract. Its entries are parameters,
     * not fields, so the generator never reads a Java field: a field's type may change, or the
     * field may be refactored away, without changing the contract. A collection or map
     * parameter must therefore declare its type arguments (one for a collection, two for a
     * map); a parameter that does not is refused, because its element type would otherwise have
     * to be guessed. {@code Object.class} is the explicit declaration of an element of any
     * type and resolves to {@link #ANY}.
     *
     * @param sf        the serial-form parameter (name, raw type, type arguments)
     * @param declaring the declaring {@code @AtomicSerial} class (diagnostics only)
     * @return the parameter's wire-type token
     * @throws DerException if the raw type is unsupported, or a collection or map parameter
     *                      does not declare the right number of type arguments
     */
    public static String deriveFieldWireType(AtomicSerial.SerialForm sf, Class<?> declaring)
            throws DerException {
        Class<?> raw = sf.getType();
        if (!Map.class.isAssignableFrom(raw) && !Collection.class.isAssignableFrom(raw)) {
            return toWireType(raw, declaring);
        }
        requireDeclaredTypeArguments(sf, declaring);
        return toWireType(sf.getGenericType(), declaring);
    }

    /**
     * Refuses a collection or map parameter that does not declare its type arguments in full:
     * one for a collection, two for a map, and the same again for every collection or map
     * among those arguments (written with {@code SerialForm.typeOf}). Nothing falls back to
     * an element of any type; {@code Object.class} is how that is declared.
     */
    static void requireDeclaredTypeArguments(AtomicSerial.SerialForm sf, Class<?> declaring)
            throws DerException {
        Class<?> raw = sf.getType();
        boolean map = Map.class.isAssignableFrom(raw);
        if (!map && !Collection.class.isAssignableFrom(raw)) {
            return;
        }
        int expected = map ? 2 : 1;
        if (sf.getTypeArguments().length != expected) {
            throw new DerException(
                    "SchemaGenerator: parameter '" + sf.getName() + "' of " + declaring.getName()
                    + " is a " + raw.getName() + " and must declare " + expected
                    + " type argument(s) in its SerialForm entry, e.g. new SerialForm(\""
                    + sf.getName() + "\", " + raw.getSimpleName() + ".class, "
                    + (map ? "Key.class, Value.class" : "Element.class")
                    + "); it declares " + sf.getTypeArguments().length
                    + ". Use Object.class for an element of any type.");
        }
        for (Type argument : sf.getTypeArguments()) {
            requireFullyDeclared(argument, sf, declaring);
        }
    }

    private static void requireFullyDeclared(Type t, AtomicSerial.SerialForm sf, Class<?> declaring)
            throws DerException {
        Class<?> raw = t instanceof Class<?> c ? c
                : t instanceof ParameterizedType pt && pt.getRawType() instanceof Class<?> rc ? rc : null;
        if (raw == null) {
            return;
        }
        boolean map = Map.class.isAssignableFrom(raw);
        if (!map && !Collection.class.isAssignableFrom(raw)) {
            return;
        }
        Type[] args = t instanceof ParameterizedType pt ? pt.getActualTypeArguments() : new Type[0];
        if (args.length != (map ? 2 : 1)) {
            throw new DerException(
                    "SchemaGenerator: parameter '" + sf.getName() + "' of " + declaring.getName()
                    + " has a type argument " + raw.getName() + " with " + args.length
                    + " type argument(s) of its own; a nested collection or map must declare "
                    + (map ? 2 : 1) + ", written with SerialForm.typeOf(" + raw.getSimpleName()
                    + ".class, ...). Use Object.class for an element of any type.");
        }
        for (Type argument : args) {
            requireFullyDeclared(argument, sf, declaring);
        }
    }

    /**
     * Maps a declared generic {@link Type} to its wire-type by the element-derivation RULE (memo §3),
     * applied recursively. This is the {@code Type}-aware sibling of {@link #toWireType(Class, Class)}:
     * <ul>
     *   <li>a {@link ParameterizedType} for a {@code Collection}/{@code Map} -> the collection token
     *       with element/key/value derived by {@code rule} on the type arguments (map K,V independent);</li>
     *   <li>a {@link ParameterizedType} for a non-collection generic type (e.g. a generic
     *       {@code @AtomicSerial}) -> {@code rule} on its raw {@link Class};</li>
     *   <li>a plain {@link Class} -> {@link #toWireType(Class, Class)} (scalar / {@code @AtomicSerial}
     *       / enum / array / interface-abstract slot);</li>
     *   <li>a {@link GenericArrayType} -> {@code array:<comp>} with the component derived by rule;</li>
     *   <li>a {@link WildcardType} {@code ? extends B} with concrete upper bound {@code B} -> {@code rule(B)};</li>
     *   <li>anything unresolvable (raw collection, {@code ?}/{@code ? extends Object}, {@code Object},
     *       {@code ? super X}, {@link TypeVariable}) -> {@link #ANY}.</li>
     * </ul>
     *
     * @param t         the declared generic type
     * @param declaring the declaring class (diagnostics / array-component recursion)
     * @return the wire-type token
     * @throws DerException if a resolvable non-collection component type is unsupported
     */
    public static String toWireType(Type t, Class<?> declaring) throws DerException {
        if (t instanceof Class<?> c) {
            // A raw Collection/Map Class (e.g. field `Set tags;`) has no element type -> Any.
            if (Collection.class.isAssignableFrom(c) || Map.class.isAssignableFrom(c)) {
                return collectionTokenFor(c, ANY, ANY);
            }
            return toWireType(c, declaring);
        }
        if (t instanceof ParameterizedType pt) {
            Type rawType = pt.getRawType();
            if (rawType instanceof Class<?> rawClass
                    && (Collection.class.isAssignableFrom(rawClass)
                        || Map.class.isAssignableFrom(rawClass))) {
                Type[] args = pt.getActualTypeArguments();
                if (Map.class.isAssignableFrom(rawClass)) {
                    // Map<K,V>: K and V resolved INDEPENDENTLY by rule (memo §3).
                    String keyWT = ruleForElement(args.length > 0 ? args[0] : null, declaring);
                    String valWT = ruleForElement(args.length > 1 ? args[1] : null, declaring);
                    return CollectionWireTypes.mapToken(rawClass, keyWT, valWT);
                }
                // Set/List/Collection<E>: single element E resolved by rule.
                String elemWT = ruleForElement(args.length > 0 ? args[0] : null, declaring);
                return CollectionWireTypes.setToken(rawClass, elemWT);
            }
            // A non-collection parameterised type (e.g. a generic @AtomicSerial): map its raw class.
            if (rawType instanceof Class<?> rawClass) {
                return toWireType(rawClass, declaring);
            }
            return ANY;
        }
        if (t instanceof GenericArrayType gat) {
            // A generic array component (e.g. Set<Foo>[]) reflects here; recurse into the component.
            String comp = ruleForElement(gat.getGenericComponentType(), declaring);
            if (ANY.equals(comp)) {
                return ANY; // an array of unresolvable elements is itself unresolvable -> Any
            }
            return "array:" + comp;
        }
        if (t instanceof WildcardType wt) {
            Type upper = resolvableUpperBound(wt);
            if (upper == null) {
                return ANY; // ? / ? extends Object / ? super X -> no usable structural type
            }
            return toWireType(upper, declaring);
        }
        // TypeVariable (Set<T> in a generic @AtomicSerial class) -> honest boundary, Any (memo §8.1).
        return ANY;
    }

    /**
     * Resolves ONE element / key / value / component {@link Type} to its wire-type by the rule
     * (memo §3), returning {@link #ANY} for anything unresolvable. A {@code null} argument (a
     * defensively-missing type argument) resolves to {@code Any}.
     */
    private static String ruleForElement(Type element, Class<?> declaring) throws DerException {
        if (element == null) {
            return ANY;
        }
        // An Object element (Set<Object>, List<Object>, Map<Object,..>) has no closed-subset
        // structural type -- it is excluded (memo §2.1) and resolves to Any (E12), NOT to a hard
        // error. (Object is a concrete non-@AtomicSerial class, which toWireType(Class) rejects, so
        // it must be intercepted here.)
        if (element == Object.class) {
            return ANY;
        }
        return toWireType(element, declaring);
    }

    /**
     * Returns the single concrete upper bound of {@code ? extends B} when {@code B != Object}
     * (memo §3.2 -- the structural element type is the upper bound); otherwise {@code null} for
     * {@code ?}, {@code ? extends Object}, or {@code ? super X} (a lower-bounded wildcard's static
     * upper bound is {@code Object}, so it yields no usable type -- memo §3.4 E13).
     */
    private static Type resolvableUpperBound(WildcardType wt) {
        if (wt.getLowerBounds().length > 0) {
            return null; // ? super X -- upper bound is Object, no element type (E13)
        }
        Type[] upper = wt.getUpperBounds();
        if (upper.length != 1) {
            return null;
        }
        Type b = upper[0];
        if (b instanceof Class<?> c && c == Object.class) {
            return null; // ? / ? extends Object (E11)
        }
        // A nested wildcard/parameterized/typevar upper bound is handled by the recursive rule.
        return b;
    }

    /**
     * Builds a collection/map token from a raw collection {@link Class} and already-derived
     * element (or key/value) wire-types, choosing the ordering discipline by the declared class
     * (memo §3.8, {@link CollectionWireTypes#disciplineFor}). Used for the raw-collection {@code Any}
     * fallback (E10) and by the parameterised path.
     */
    private static String collectionTokenFor(Class<?> rawClass, String keyOrElem, String val) {
        if (Map.class.isAssignableFrom(rawClass)) {
            return CollectionWireTypes.mapToken(rawClass, keyOrElem, val);
        }
        return CollectionWireTypes.setToken(rawClass, keyOrElem);
    }

    // =========================================================================
    // Collection / Map field wire-type builders (STD-006 §3.8)
    // =========================================================================
    //
    // The element type is derived BY RULE from the declared generic signature
    // (Field.getGenericType(), memo §3), reaching Any (memo §4) only when the declaration is
    // genuinely unresolvable (E10-E14). The ORDERING DISCIPLINE is a pure function of the declared
    // collection class (HashSet vs LinkedHashSet vs TreeSet ...) via CollectionWireTypes.disciplineFor.
    // These explicit builders remain for callers that supply the element/key/value wire-type(s)
    // directly (e.g. tests and hand-built schemas); the discipline is derived, not chosen, so it is
    // digest-stable and the decoder agrees.

    /**
     * Builds a {@code Collection}/{@code Set} field wire-type token for the given declared
     * collection class and element wire-type, deriving the ordering discipline (preserve vs
     * canonicalise) from the declared class per STD-006 §3.8.
     *
     * @param declaredCollectionClass the declared collection class (e.g. {@code HashSet.class},
     *                                {@code LinkedHashSet.class}, {@code TreeSet.class})
     * @param elementWireType         the element wire-type (e.g. {@code "int"},
     *                                {@code "java.lang.String"}, {@code "@AtomicSerial"},
     *                                or a nested collection token)
     * @return {@code "set:"}/{@code "orderedset:"}/{@code "list:"} + elementWireType
     * @throws IllegalArgumentException if the class is not a {@code Collection} type
     */
    public static String collectionWireType(Class<?> declaredCollectionClass,
                                            String elementWireType) {
        return CollectionWireTypes.setToken(declaredCollectionClass, elementWireType);
    }

    /**
     * Builds a {@code Map} field wire-type token for the given declared map class and
     * key/value wire-types, deriving the ordering discipline from the declared class per
     * STD-006 §3.8.
     *
     * @param declaredMapClass the declared map class (e.g. {@code HashMap.class},
     *                         {@code LinkedHashMap.class}, {@code TreeMap.class})
     * @param keyWireType      the key wire-type
     * @param valueWireType    the value wire-type
     * @return {@code "map:{key}{val}"} (canonicalise) or {@code "orderedmap:{key}{val}"} (preserve)
     * @throws IllegalArgumentException if the class is not a {@code Map} type
     */
    public static String mapWireType(Class<?> declaredMapClass,
                                     String keyWireType, String valueWireType) {
        return CollectionWireTypes.mapToken(declaredMapClass, keyWireType, valueWireType);
    }
}
