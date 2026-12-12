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
import au.net.zeus.jgdms.der.getarg.CollectionWireTypes;
import au.net.zeus.jgdms.der.schema.SchemaGenerator;
import org.apache.river.api.io.AtomicSerial;

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.WildcardType;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Compares the wire type a peer TRANSMITTED for a parameter with the wire type the receiver
 * itself derives for that parameter from its own {@code serialForm()}, before anything sent
 * under the parameter is decoded.
 *
 * <p>The transmitted schema chooses every wire type, so without this comparison a peer can
 * send a parameter as a kind the receiver never declared: an enum or {@code Class} name where
 * the receiver declares a number (the decoder would load and initialise the named class), a
 * record where the receiver declares a scalar, a set of strings where the receiver declares a
 * set of principals. The rule, applied at every nesting level of a collection or map:
 * <ul>
 *   <li>the same wire type is always admitted;</li>
 *   <li>a slot the receiver itself declares open ({@code any}: an {@code Object} element or
 *       parameter) admits anything; it is bounded only by the run-time gate;</li>
 *   <li>a collection is admitted only into a collection of the same kind (a set, a list and a
 *       bag are three kinds) and a map only into a map, and their element, key and value
 *       types are compared in turn;</li>
 *   <li>a nested record is admitted only where the receiver's own wire type is a nested
 *       record (its class is then bounded by the run-time gate on the declared type);</li>
 *   <li>any other value (a scalar, {@code String}, {@code byte[]}, {@code Class}, an array of
 *       those) is admitted only if the Java class it decodes to is assignable to the declared
 *       type, so a parameter may be widened to a supertype and nothing else;</li>
 *   <li>an enum, an enum array and a transmitted {@code any} are admitted only on an exact
 *       match: nothing is loaded to find out what a peer-named class is.</li>
 * </ul>
 * Arrays of {@code @AtomicSerial} records are left to {@link ObjectCodec#slotAdmitsShape} and
 * the run-time gate on the component class.
 */
final class ParameterAdmission {

    private static final String RECORD = "@AtomicSerial";
    private static final String RECORD_ARRAY = "array:@AtomicSerial:";

    private ParameterAdmission() { }

    /** Per class: parameter name to its local wire type, or to the DerException deriving it raised. */
    private static final ClassValue<Map<String, Object>> LOCAL = new ClassValue<>() {
        @Override
        protected Map<String, Object> computeValue(Class<?> type) {
            Map<String, Object> byName = new HashMap<>();
            Map<String, AtomicSerial.SerialForm> parameters;
            try {
                parameters = SchemaGenerator.parameters(type);
            } catch (DerException e) {
                return Collections.emptyMap(); // parameters(type) is re-asked, and throws, in require
            }
            for (AtomicSerial.SerialForm sf : parameters.values()) {
                Object local;
                if (sf.getType() == Object.class) {
                    local = SchemaGenerator.ANY; // the receiver declares an open slot
                } else {
                    try {
                        local = SchemaGenerator.deriveFieldWireType(sf, type);
                    } catch (DerException e) {
                        local = e;
                    }
                }
                byName.put(sf.getName(), local);
            }
            return Collections.unmodifiableMap(byName);
        }
    };

    /**
     * Refuses {@code sentWireType} for {@code parameter} of {@code declaring} unless the rule
     * in the class comment admits it.
     *
     * @throws DerException if it is not admissible, or the receiver's own wire type for the
     *                      parameter cannot be derived (fail closed)
     */
    static void require(AtomicSerial.SerialForm parameter, Class<?> declaring, String sentWireType)
            throws DerException {
        Object local = LOCAL.get(declaring).get(parameter.getName());
        if (local instanceof String l && l.equals(sentWireType)) {
            return; // the common case: sender and receiver agree
        }
        String what = "parameter '" + parameter.getName() + "' of " + declaring.getName();
        if (local instanceof DerException e) {
            DerException de = new DerException("ObjectCodec: the receiver's own wire type for "
                    + what + " cannot be derived, so nothing is admissible for it -- refused "
                    + "before construction: " + e.getMessage());
            de.initCause(e);
            throw de;
        }
        if (local == null) {
            throw new DerException("ObjectCodec: " + what + " has no local wire type -- not "
                    + "admissible, refused before construction");
        }
        require(parameter.getGenericType(), (String) local, sentWireType, what);
    }

    private static void require(Type declared, String local, String sent, String what)
            throws DerException {
        String l = canonical(local);
        String s = canonical(sent);
        if (s.startsWith("enum") || s.startsWith("array:enum")) {
            // An enum's class is the one the receiver declares, so an enum is admitted only
            // where the receiver itself declares an enum. That holds for an open slot too:
            // it declares no enum class, and a class the peer names is never loaded.
            if (!s.equals(l) || !("enum".equals(s) || "array:enum".equals(s))) {
                throw refused(what, local, sent);
            }
            return;
        }
        if (isClassValue(s)) {
            // A Class value (or an array of them) makes the decoder load every class the peer
            // names. It is admitted only where the receiver itself declares exactly that, and
            // never in an open slot or a slot of a wider type.
            if (!s.equals(l)) {
                throw refused(what, local, sent);
            }
            return;
        }
        if (SchemaGenerator.ANY.equals(local)) {
            // An open slot admits a collection, but not one that carries Class values at any
            // depth: no declaration of the receiver's says Class there.
            if (mentionsClassValue(s)) {
                throw refused(what, local, sent);
            }
            return;
        }
        if (CollectionWireTypes.isCollection(s)) {
            boolean map = CollectionWireTypes.isMap(s);
            if (!CollectionWireTypes.isCollection(l) || CollectionWireTypes.isMap(l) != map) {
                throw refused(what, local, sent);
            }
            // A set, a list and a bag are different kinds: one is not admitted for another.
            // A parameter declared as java.util.Collection itself names no kind and admits
            // each (a sender's List<X> may be re-declared Collection<X> by the receiver).
            if (!map && collectionKind(l) != collectionKind(s)
                    && rawClass(declared) != java.util.Collection.class) {
                throw refused(what, local, sent);
            }
            if (map) {
                String[] sentKv = CollectionWireTypes.mapKeyValueWireTypes(s);
                String[] localKv = CollectionWireTypes.mapKeyValueWireTypes(l);
                require(typeArgument(declared, 0), localKv[0], sentKv[0], "a key of " + what);
                require(typeArgument(declared, 1), localKv[1], sentKv[1], "a value of " + what);
            } else {
                require(typeArgument(declared, 0), CollectionWireTypes.elementWireType(l),
                        CollectionWireTypes.elementWireType(s), "an element of " + what);
            }
            return;
        }
        if (s.startsWith(RECORD_ARRAY)) {
            return; // slotAdmitsShape and the run-time gate on the component class
        }
        if (s.equals(l)) {
            return;
        }
        if (RECORD.equals(s) || SchemaGenerator.ANY.equals(s)) {
            throw refused(what, local, sent);
        }
        Class<?> value = valueClass(s);
        Class<?> raw = rawClass(declared);
        if (value == null || raw == null || !box(raw).isAssignableFrom(value)) {
            throw refused(what, local, sent);
        }
    }

    private static final String CLASS_VALUE = "java.lang.Class";
    private static final String ARRAY = "array:";

    /** Whether the wire type is {@code java.lang.Class} or an array, of any dimension, of it. */
    static boolean isClassValue(String wireType) {
        if (!wireType.endsWith(CLASS_VALUE)) {
            return false;
        }
        int prefix = wireType.length() - CLASS_VALUE.length();
        if (prefix % ARRAY.length() != 0) {
            return false;
        }
        for (int i = 0; i < prefix; i += ARRAY.length()) {
            if (!wireType.startsWith(ARRAY, i)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether a value of this wire type carries a {@code Class} value at any depth: itself, an
     * array of them, or a collection or map whose element, key or value type does.
     *
     * <p>The token is the peer's, and may nest far deeper than any value is decoded, so this
     * is one pass over its characters with no recursion. In the token grammar a leaf type
     * starts the token or follows {@code ':'} or <code>'{'</code>, and ends the token or is
     * followed by <code>'}'</code>; {@code java.lang.Class} in a leaf position is what is
     * looked for. A class NAMED {@code java.lang.Class} in another leaf position (a record
     * array's component) also matches, which only refuses more.
     */
    static boolean mentionsClassValue(String wireType) {
        int from = 0;
        int at;
        while ((at = wireType.indexOf(CLASS_VALUE, from)) >= 0) {
            int end = at + CLASS_VALUE.length();
            boolean leafStart = at == 0 || wireType.charAt(at - 1) == ':'
                    || wireType.charAt(at - 1) == '{';
            boolean leafEnd = end == wireType.length() || wireType.charAt(end) == '}';
            if (leafStart && leafEnd) {
                return true;
            }
            from = at + 1;
        }
        return false;
    }

    /** 0 for a set ({@code set:}, {@code orderedset:}), 1 for a bag, 2 for a list. */
    private static int collectionKind(String collectionWireType) {
        if (CollectionWireTypes.isSetKind(collectionWireType)) {
            return 0;
        }
        return CollectionWireTypes.isMultiset(collectionWireType) ? 1 : 2;
    }

    private static DerException refused(String what, String local, String sent) {
        return new DerException("ObjectCodec: the transmitted schema declares " + what + " as '"
                + sent + "', which is not admissible: the receiver declares it as '" + local
                + "' -- incompatible with the receiver's contract, refused before construction");
    }

    /** The one spelling of a wire type that has two. */
    private static String canonical(String wireType) {
        return switch (wireType) {
            case "java.lang.Boolean" -> "boolean";
            case "java.lang.Byte" -> "byte";
            case "java.lang.Short" -> "short";
            case "java.lang.Integer" -> "int";
            case "java.lang.Long" -> "long";
            case "java.lang.Float" -> "float";
            case "java.lang.Double" -> "double";
            case "java.lang.Character" -> "char";
            case "[B" -> "byte[]";
            default -> wireType;
        };
    }

    /**
     * The Java class a value of this (canonical) wire type decodes to, or {@code null} for a
     * wire type whose class only the peer names (an enum, an enum array) or that is unknown.
     */
    private static Class<?> valueClass(String wireType) {
        return switch (wireType) {
            case "boolean" -> Boolean.class;
            case "byte" -> Byte.class;
            case "short" -> Short.class;
            case "int" -> Integer.class;
            case "long" -> Long.class;
            case "float" -> Float.class;
            case "double" -> Double.class;
            case "char" -> Character.class;
            case "java.lang.String" -> String.class;
            case "java.lang.Class" -> Class.class;
            case "byte[]" -> byte[].class;
            case "array:boolean" -> boolean[].class;
            case "array:short" -> short[].class;
            case "array:int" -> int[].class;
            case "array:long" -> long[].class;
            case "array:float" -> float[].class;
            case "array:double" -> double[].class;
            case "array:char" -> char[].class;
            case "array:java.lang.String" -> String[].class;
            case "array:java.lang.Class" -> Class[].class;
            default -> null;
        };
    }

    private static Class<?> box(Class<?> c) {
        if (!c.isPrimitive()) return c;
        if (c == boolean.class) return Boolean.class;
        if (c == byte.class) return Byte.class;
        if (c == short.class) return Short.class;
        if (c == int.class) return Integer.class;
        if (c == long.class) return Long.class;
        if (c == float.class) return Float.class;
        if (c == double.class) return Double.class;
        if (c == char.class) return Character.class;
        return c;
    }

    private static Class<?> rawClass(Type t) {
        if (t instanceof Class<?> c) return c;
        if (t instanceof ParameterizedType pt && pt.getRawType() instanceof Class<?> c) return c;
        if (t instanceof WildcardType wt && wt.getLowerBounds().length == 0
                && wt.getUpperBounds().length == 1) {
            return rawClass(wt.getUpperBounds()[0]);
        }
        return null;
    }

    private static Type typeArgument(Type t, int index) {
        if (t instanceof WildcardType wt && wt.getLowerBounds().length == 0
                && wt.getUpperBounds().length == 1) {
            t = wt.getUpperBounds()[0];
        }
        if (t instanceof ParameterizedType pt && pt.getActualTypeArguments().length > index) {
            return pt.getActualTypeArguments()[index];
        }
        return null;
    }
}
