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
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.security.AccessController;
import java.security.PrivilegedAction;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.jini.core.entry.Entry;
import net.jini.core.entry.EntryWireField;
import net.jini.core.entry.SerialEntry;
import org.apache.river.api.io.AtomicSerial;

/**
 * Which classes of a {@code @SerialEntry} lookup or space entry write a private
 * SEQUENCE in the DER {@code [1]} record, and whether an entry class may travel
 * at all (JGDMS-STD-005 RULE-2, JGDMS-STD-006 sec.3.10).
 *
 * <p><b>Contract.</b> An entry travels whole or not at all. The sec.3.10 rule
 * that drops a non-{@code @AtomicSerial} subclass to its annotated superclass
 * does not apply to an entry hierarchy ({@link #isEntryHierarchy}): dropping
 * would change what the entry matches, silently.
 *
 * <p>{@link #isEntryLevel}, {@link #contributes}, {@link #isEntryHierarchy} and
 * {@link #levels} read annotations only and run no code of the class. The
 * decoder relies on that to check {@code DeSerializationPermission} before
 * {@link #wireFields} or {@link #requireWhole} call {@code entryForm()}.
 */
public final class EntryClasses {

    private EntryClasses() {
        throw new AssertionError("no instances");
    }

    /**
     * Whether this one class writes a private SEQUENCE from its
     * {@code entryForm()}. A class that is also {@code @AtomicSerial} does not:
     * {@code @AtomicSerial} wins, so no class writes both kinds of SEQUENCE.
     *
     * @param c the class
     * @return true for an {@link Entry} annotated {@code @SerialEntry} and not {@code @AtomicSerial}
     */
    public static boolean isEntryLevel(Class<?> c) {
        return Entry.class.isAssignableFrom(c)
                && c.isAnnotationPresent(SerialEntry.class)
                && !c.isAnnotationPresent(AtomicSerial.class);
    }

    /**
     * Whether this one class writes a private SEQUENCE, of either kind.
     *
     * @param c the class
     * @return true for an {@code @AtomicSerial} class or an entry level
     */
    public static boolean contributes(Class<?> c) {
        return c.isAnnotationPresent(AtomicSerial.class) || isEntryLevel(c);
    }

    private static final ClassValue<Boolean> ENTRY_HIERARCHY = new ClassValue<Boolean>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
                if (isEntryLevel(c)) return Boolean.TRUE;
                if (c.isAnnotationPresent(AtomicSerial.class)) {
                    // The nearest annotated class rules, so an @AtomicSerial class keeps its
                    // sec.3.10 form whatever it extends. Below a class that is also @SerialEntry
                    // an unannotated subclass is still an entry that must not be cut down.
                    return c != type && c.isAnnotationPresent(SerialEntry.class)
                            && Entry.class.isAssignableFrom(c);
                }
            }
            return Boolean.FALSE;
        }
    };

    /**
     * Whether the entry rules govern the whole value. The nearest annotated class
     * of {@code leaf}'s hierarchy decides: an entry level, or a class carrying both
     * annotations below which {@code leaf} is unannotated. An {@code @AtomicSerial}
     * class otherwise keeps its own form whatever it extends.
     *
     * @param leaf the runtime or wire-named class
     * @return true if the entry rules apply
     */
    public static boolean isEntryHierarchy(Class<?> leaf) {
        return ENTRY_HIERARCHY.get(leaf);
    }

    /**
     * The classes of {@code leaf}'s hierarchy that write a private SEQUENCE,
     * superclass first.
     *
     * @param leaf the leaf class
     * @return the contributing classes
     */
    public static List<Class<?>> levels(Class<?> leaf) {
        List<Class<?>> levels = new ArrayList<>();
        for (Class<?> c = leaf; c != null && c != Object.class; c = c.getSuperclass()) {
            if (contributes(c)) levels.add(c);
        }
        Collections.reverse(levels);
        return levels;
    }

    /** Value: the checked {@code EntryWireField[]}, or the failure message. */
    private static final ClassValue<Object> WIRE_FIELDS = new ClassValue<Object>() {
        @Override
        protected Object computeValue(Class<?> type) {
            try {
                return readWireFields(type);
            } catch (DerException e) {
                return e.getMessage();
            }
        }
    };

    /**
     * The checked wire fields of one entry level, as its {@code entryForm()}
     * declares them.
     *
     * @param level a class for which {@link #isEntryLevel} is true
     * @return a fresh copy of the fields
     * @throws DerException if the class is not public, or {@code entryForm()} is
     *                      missing, fails, returns null or a null element, or
     *                      declares a primitive type
     */
    public static EntryWireField[] wireFields(Class<?> level) throws DerException {
        Object v = WIRE_FIELDS.get(level);
        if (v instanceof EntryWireField[] fields) {
            return fields.clone();
        }
        throw new DerException((String) v);
    }

    private static EntryWireField[] readWireFields(Class<?> level) throws DerException {
        if (!Modifier.isPublic(level.getModifiers())) {
            throw new DerException("Entry class " + level.getName()
                    + " is @SerialEntry but not public");
        }
        Object result;
        try {
            Method m = level.getMethod("entryForm");
            if (m.getDeclaringClass() != level || !Modifier.isStatic(m.getModifiers())) {
                throw new DerException("Entry class " + level.getName()
                        + " is @SerialEntry but declares no public static entryForm()");
            }
            result = m.invoke(null);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof Error err) throw err;
            throw new DerException("entryForm() of " + level.getName() + " failed: "
                    + e.getCause(), e.getCause());
        } catch (NoSuchMethodException | IllegalAccessException e) {
            throw new DerException("Entry class " + level.getName()
                    + " is @SerialEntry but declares no public static entryForm()", e);
        }
        if (!(result instanceof EntryWireField[] declared)) {
            throw new DerException("entryForm() of " + level.getName()
                    + " did not return an EntryWireField[]");
        }
        EntryWireField[] fields = declared.clone();
        for (EntryWireField f : fields) {
            if (f == null || f.getType().isPrimitive()) {
                throw new DerException("entryForm() of " + level.getName()
                        + " declares a null field or a primitive type");
            }
        }
        return fields;
    }

    /** Value: the merged name-to-type map, or the failure message. */
    private static final ClassValue<Object> WHOLE = new ClassValue<Object>() {
        @Override
        protected Object computeValue(Class<?> type) {
            try {
                return checkWhole(type);
            } catch (DerException e) {
                return e.getMessage();
            }
        }
    };

    /**
     * Checks that the entry class {@code leaf} may travel whole, and returns the
     * single wire namespace a {@code GetEntryArg} sees for it.
     *
     * <p>Refused: a leaf that is not itself annotated; a public instance field
     * declared by a class that is not annotated; {@code @AtomicSerial} and
     * {@code @SerialEntry} levels mixed in one hierarchy; a wire name declared
     * twice.
     *
     * @param leaf a class for which {@link #isEntryHierarchy} is true
     * @return wire name to declared type, superclass fields first (unmodifiable)
     * @throws DerException if the class may not travel
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Class<?>> requireWhole(Class<?> leaf) throws DerException {
        Objects.requireNonNull(leaf, "leaf");
        Object v = WHOLE.get(leaf);
        if (v instanceof Map<?, ?> map) {
            return (Map<String, Class<?>>) map;
        }
        throw new DerException((String) v);
    }

    @SuppressWarnings("removal")
    private static Map<String, Class<?>> checkWhole(Class<?> leaf) throws DerException {
        String name = leaf.getName();
        if (!contributes(leaf)) {
            throw new DerException("Entry " + name + " is not @SerialEntry: an entry is never"
                    + " encoded as its annotated superclass");
        }
        Field[] publicFields = AccessController.doPrivileged(
                (PrivilegedAction<Field[]>) leaf::getFields);
        for (Field f : publicFields) {
            int m = f.getModifiers();
            if (Modifier.isStatic(m) || Modifier.isTransient(m)) continue;
            if (!contributes(f.getDeclaringClass())) {
                throw new DerException("Entry " + name + ": class "
                        + f.getDeclaringClass().getName() + " has entry field '" + f.getName()
                        + "' but is not @SerialEntry");
            }
        }
        Map<String, Class<?>> names = new LinkedHashMap<>();
        for (Class<?> level : levels(leaf)) {
            if (!isEntryLevel(level)) {
                throw new DerException("Entry " + name + " mixes @AtomicSerial ("
                        + level.getName() + ") and @SerialEntry in one hierarchy");
            }
            for (EntryWireField f : wireFields(level)) {
                if (names.put(f.getName(), f.getType()) != null) {
                    throw new DerException("Entry " + name + " declares wire field '"
                            + f.getName() + "' twice in its hierarchy");
                }
            }
        }
        return Collections.unmodifiableMap(names);
    }
}
