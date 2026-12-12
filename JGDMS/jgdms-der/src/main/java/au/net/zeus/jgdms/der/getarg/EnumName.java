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

package au.net.zeus.jgdms.der.getarg;

import au.net.zeus.jgdms.der.DerException;
import java.lang.reflect.Array;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * An enum value as it is carried on the wire: the constant's name, and nothing else. The wire
 * type of an enum is {@code "enum"}; it names no class. The enum's class is the one the
 * RECEIVER declares for the value (a parameter's type, a collection's element type, an array's
 * component type), so a peer can never cause a class of its choosing to be loaded or
 * initialised by sending an enum. Decoding produces an {@code EnumName}; {@link #resolve}
 * turns it into a constant where the receiver's declaration is known.
 *
 * <p>A wire-null enum decodes to {@code null}, not to an {@code EnumName}.
 *
 * @param constantName the constant's name as carried in the payload (never {@code null})
 */
public record EnumName(String constantName) {

    public EnumName {
        Objects.requireNonNull(constantName, "constantName");
    }

    /**
     * The constant of {@code declared} with this name.
     *
     * @param declared the type the receiver declares for the value
     * @param what     what the value is, for the message
     * @throws DerException if {@code declared} is not an enum class (the receiver declares no
     *                      enum here, so there is no class to take the constant from), or the
     *                      enum declares no constant of this name (fail closed: no default)
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public Enum<?> resolve(Class<?> declared, String what) throws DerException {
        if (declared == null || !declared.isEnum()) {
            throw new DerException("EnumName: an enum was sent for " + what + ", which the "
                    + "receiver declares as " + (declared == null ? "nothing" : declared.getName())
                    + ", not an enum -- an enum's class comes from the receiver's declaration, "
                    + "never from the wire; refused");
        }
        try {
            return Enum.valueOf((Class<? extends Enum>) declared, constantName);
        } catch (IllegalArgumentException e) {
            DerException de = new DerException("EnumName: unknown enum constant '" + constantName
                    + "' for " + declared.getName() + " (" + what + ") -- "
                    + "fail-secure: removed constants are rejected on decode");
            de.initCause(e);
            throw de;
        }
    }

    /**
     * A typed array of the constants named, for an enum component class.
     *
     * @param names     the names as decoded (elements may be {@code null}), or {@code null}
     * @param component the enum class of the array's components
     */
    public static Object resolveArray(EnumName[] names, Class<?> component, String what)
            throws DerException {
        if (names == null) {
            return null;
        }
        if (component == null || !component.isEnum()) {
            throw new DerException("EnumName: an enum array was sent for " + what + ", whose "
                    + "component the receiver declares as "
                    + (component == null ? "nothing" : component.getName())
                    + ", not an enum -- refused");
        }
        Object array = Array.newInstance(component, names.length);
        for (int i = 0; i < names.length; i++) {
            if (names[i] != null) {
                Array.set(array, i, names[i].resolve(component, what));
            }
        }
        return array;
    }

    /**
     * The enum class for a value whose class a peer NAMED, admitted against what the receiver
     * expects there. The forms that name an enum's class are the {@code [7]} item, the
     * {@code [9]} enum array token and the enum leaf in a record slot declared as a supertype;
     * a field's wire type never names one.
     * <ol>
     * <li>No expected type: refused. Nothing bounds the name.</li>
     * <li>The expected type is an enum: the name must equal its name, compared as text. No
     *     class is loaded; the peer chooses nothing.</li>
     * <li>The expected type is one every enum satisfies ({@code Object}, {@code Enum},
     *     {@code Comparable}, {@code Serializable}): refused. It bounds nothing.</li>
     * <li>Otherwise the named class is loaded, must be an enum assignable to the expected type,
     *     and its protection domain must hold {@code DeSerializationPermission("ATOMIC")},
     *     all before a constant is resolved (resolving one initialises the class).</li>
     * </ol>
     *
     * @param className the class name the peer sent
     * @param expected  the type the receiver expects for the value, or {@code null} for none
     * @param res       the endpoint's resolution context
     * @param what      what the value is, for the message
     * @return the enum class to take the constant from
     * @throws DerException      if the name is refused by the rules above
     * @throws SecurityException if the named class's domain lacks the ATOMIC permission
     */
    public static Class<?> admitNamedClass(String className, Class<?> expected,
                                           ResolutionContext res, String what)
            throws DerException {
        return admitNamedClass(className, expected, res, what,
                au.net.zeus.jgdms.der.object.ObjectCodec::checkNamedEnumPermitted);
    }

    /** {@link #admitNamedClass(String, Class, ResolutionContext, String)} with the gate passed in, for tests. */
    static Class<?> admitNamedClass(String className, Class<?> expected, ResolutionContext res,
                                    String what, Consumer<Class<?>> permissionGate)
            throws DerException {
        Objects.requireNonNull(className, "className");
        if (expected == null) {
            throw new DerException("EnumName: an enum naming class '" + className + "' was sent "
                    + "for " + what + ", where the receiver expects no particular type -- "
                    + "nothing bounds the class a peer names; refused");
        }
        if (expected.isEnum()) {
            if (!expected.getName().equals(className)) {
                throw new DerException("EnumName: an enum naming class '" + className + "' was "
                        + "sent for " + what + ", which the receiver declares as "
                        + expected.getName() + " -- refused before any class is loaded");
            }
            return expected;
        }
        if (expected.isAssignableFrom(Enum.class)) {
            throw new DerException("EnumName: an enum naming class '" + className + "' was sent "
                    + "for " + what + ", which the receiver declares as " + expected.getName()
                    + ", a type every enum satisfies -- it bounds nothing; refused before any "
                    + "class is loaded");
        }
        Class<?> named = WireTypes.loadClass(className, res);
        if (!named.isEnum()) {
            throw new DerException("EnumName: class '" + className + "' named for " + what
                    + " is not an enum -- refused");
        }
        if (!expected.isAssignableFrom(named)) {
            throw new DerException("EnumName: enum class '" + className + "' named for " + what
                    + " is not assignable to " + expected.getName()
                    + ", which the receiver declares -- refused before resolution");
        }
        permissionGate.accept(named);
        return named;
    }

    /** The constant a peer named by class and name, admitted by {@link #admitNamedClass}. */
    public static Enum<?> resolveNamed(String className, String constantName, Class<?> expected,
                                       ResolutionContext res, String what) throws DerException {
        Class<?> admitted = admitNamedClass(className, expected, res, what);
        return new EnumName(constantName).resolve(admitted, what);
    }

    /**
     * {@code value} with any enum name in it turned into the constant the receiver declares:
     * an {@code EnumName} against {@code declared}, an {@code EnumName[]} against the
     * component type of {@code declared}. Any other value is returned unchanged.
     */
    public static Object resolveDeclared(Object value, Class<?> declared, String what)
            throws DerException {
        if (value instanceof EnumName name) {
            return name.resolve(declared, what);
        }
        if (value instanceof EnumName[] names) {
            return resolveArray(names,
                    declared != null && declared.isArray() ? declared.getComponentType() : null,
                    what);
        }
        return value;
    }
}
