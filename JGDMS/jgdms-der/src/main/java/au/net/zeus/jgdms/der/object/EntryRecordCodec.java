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
import au.net.zeus.jgdms.der.DerReader;
import au.net.zeus.jgdms.der.getarg.CollectionWireTypes;
import au.net.zeus.jgdms.der.getarg.DerFieldStore;
import au.net.zeus.jgdms.der.getarg.ResolutionContext;
import au.net.zeus.jgdms.der.schema.AtomicSerialFieldDef;
import au.net.zeus.jgdms.der.schema.AtomicSerialSchemaRecord;
import au.net.zeus.jgdms.der.schema.EntryClasses;
import au.net.zeus.jgdms.der.schema.SchemaGenerator;
import java.io.IOException;
import java.io.InvalidObjectException;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.jini.core.entry.EntryWireField;
import net.jini.core.entry.GetEntryArg;
import net.jini.core.entry.PutEntryArg;
import net.jini.io.context.DeserializationCompletion;

/**
 * The {@code [1]} record form of a {@code @SerialEntry} class: one private
 * SEQUENCE per class, as for {@code @AtomicSerial}, written by the class's
 * {@code serialize(PutEntryArg, T)} and rebuilt by its
 * {@code (GetEntryArg)} constructor (JGDMS-STD-006 sec.3.10).
 *
 * <p>This is not a {@code MarshalDelegate}. A {@code GetArg} has one namespace
 * per class and finds declared types from Java fields; a {@code GetEntryArg}
 * has one namespace for the hierarchy and its declared types come from
 * {@code entryForm()}, where a wire name need not be a field name.
 *
 * <p><b>Decode order, which is the security property:</b> permission on the
 * classes' domains, then {@code entryForm()}, then the sender's record shape and
 * wire types against it, then field values, then the constructor. Nothing later
 * in that list runs if something earlier refuses.
 */
final class EntryRecordCodec {

    private EntryRecordCodec() {
        throw new AssertionError("no instances");
    }

    /** Bound while encoding or decoding a space-entry field value; see {@link #refusing}. */
    private static final ScopedValue<Boolean> REFUSED = ScopedValue.newInstance();

    /**
     * Runs {@code op} with every entry record refused, at any depth. A space
     * entry's field slice never holds one (Entry record appendix A.9 item 12).
     */
    static <R> R refusing(ObjectCodec.DecodeOp<R> op)
            throws DerException, IOException, ClassNotFoundException {
        try {
            return ScopedValue.where(REFUSED, Boolean.TRUE).call(op::run);
        } catch (IOException | ClassNotFoundException | RuntimeException | Error e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("unexpected checked exception", e);
        }
    }

    private static void requireAllowed(Class<?> c) throws DerException {
        if (REFUSED.isBound()) {
            throw new DerException("Entry " + c.getName()
                    + " may not be held in a space entry field");
        }
    }

    private static final Object NOT_A_CONTAINER = new Object();

    /**
     * What the decoder builds for an empty collection or map field of the keyed type, or
     * {@link #NOT_A_CONTAINER}. The decoder itself answers, so there is no second table.
     */
    private static final ClassValue<Object> EMPTY_CONTAINER = new ClassValue<Object>() {
        @Override
        protected Object computeValue(Class<?> declared) {
            if (!java.util.Collection.class.isAssignableFrom(declared)
                    && !Map.class.isAssignableFrom(declared)) {
                return NOT_A_CONTAINER;
            }
            try {
                String token = SchemaGenerator.entryWireType(declared, declared);
                byte[] empty = {(byte) (CollectionWireTypes.isCanonicalise(token) ? 0x31 : 0x30), 0};
                return ObjectCodec.decodeCollection(empty, token, 0, null,
                        ResolutionContext.NONE, declared);
            } catch (IOException | ClassNotFoundException e) {
                throw new IllegalStateException(e);
            }
        }
    };

    // =========================================================================
    // Encode
    // =========================================================================

    /**
     * The values one entry level puts, keyed by wire name.
     *
     * @param instance the entry
     * @param level    the class whose {@code serialize} runs
     */
    static Map<String, Object> values(Object instance, Class<?> level) throws DerException {
        requireAllowed(instance.getClass());
        EntryWireField[] form = EntryClasses.wireFields(level);
        // Refuse here what decode() could never rebuild: a caller takes a successful encode as
        // proof that the entry can be stored.
        if (level == instance.getClass()) {
            try {
                level.getConstructor(GetEntryArg.class);
            } catch (NoSuchMethodException e) {
                throw new DerException("Entry class " + level.getName()
                        + " declares no public (GetEntryArg) constructor", e);
            }
        }
        for (EntryWireField f : form) {
            Object empty = EMPTY_CONTAINER.get(f.getType());
            if (empty != NOT_A_CONTAINER && !f.getType().isInstance(empty)) {
                throw new DerException("Entry class " + level.getName() + " declares wire field '"
                        + f.getName() + "' as " + f.getType().getName() + ", which is read back as a "
                        + empty.getClass().getName() + ": declare an interface that is");
            }
        }
        Map<String, Object> values = new LinkedHashMap<>();
        PutEntryArg put = new PutEntryArg() {
            @Override
            public void put(String name, Object value) {
                values.put(Objects.requireNonNull(name, "name"), value);
            }

            @Override
            public void writeArgs() {
            }
        };
        try {
            Method serialize = level.getMethod("serialize", PutEntryArg.class, level);
            if (!Modifier.isStatic(serialize.getModifiers())) {
                throw new DerException(
                        "serialize(PutEntryArg, T) of " + level.getName() + " is not static");
            }
            serialize.invoke(null, put, instance);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof Error err) throw err;
            throw new DerException("serialize(PutEntryArg) of " + level.getName()
                    + " failed: " + e.getCause(), e.getCause());
        } catch (NoSuchMethodException | IllegalAccessException e) {
            throw new DerException("Entry class " + level.getName()
                    + " declares no public static serialize(PutEntryArg, "
                    + level.getSimpleName() + ")", e);
        }
        for (EntryWireField f : form) {
            Object value = values.get(f.getName());
            if (value != null && !f.getType().isInstance(value)) {
                throw new DerException("Entry " + level.getName() + " put a "
                        + value.getClass().getName() + " for wire field '" + f.getName()
                        + "' declared " + f.getType().getName());
            }
        }
        return values;
    }

    // =========================================================================
    // Decode
    // =========================================================================

    /**
     * Rebuilds an entry from its record.
     *
     * @param leaf      the wire-named class, already loaded through {@code resolution} and
     *                  already admitted into the receiving slot
     * @param leafFirst the sender's schema records, leaf first
     * @param payload   the hierarchy SEQUENCE
     * @param depth     nesting depth of this object
     * @param sm        the security manager, or {@code null}
     * @return the entry
     * @throws SecurityException if {@code sm} denies {@code DeSerializationPermission("ATOMIC")}
     * @throws IOException       for every other refusal
     */
    @SuppressWarnings("removal") // SecurityManager is the permission gate's mechanism
    static Object decode(Class<?> leaf, List<AtomicSerialSchemaRecord> leafFirst, byte[] payload,
                         int depth, DeserializationCompletion decodeUnit,
                         ResolutionContext resolution, SecurityManager sm)
            throws IOException, ClassNotFoundException {
        requireAllowed(leaf);
        // Annotations only: no code of these classes has run yet.
        ObjectCodec.checkAtomicDeSerializationPermitted(EntryClasses.levels(leaf), sm);
        // First point at which entryForm() may run.
        Map<String, Class<?>> declared = EntryClasses.requireWhole(leaf);

        Class<?>[] recordClass = levelsNamedBy(leaf, leafFirst);
        checkWireTypes(leaf, leafFirst, recordClass, declared);

        DerReader outer = new DerReader(payload);
        DerReader outerSeq = outer.readSequence();
        if (outer.hasMore()) {
            throw new DerException("Entry record: trailing bytes after outer SEQUENCE");
        }
        Map<String, DerFieldStore> holder = new HashMap<>();
        for (int i = recordClass.length - 1; i >= 0; i--) { // superclass first on the wire
            AtomicSerialSchemaRecord record = leafFirst.get(i);
            DerFieldStore store = DerFieldStore.resolvingOnly(
                    record, outerSeq, resolution, declared.keySet());
            for (AtomicSerialFieldDef def : record.fields()) {
                holder.put(def.wireName(), store);
            }
        }
        if (outerSeq.hasMore()) {
            throw new DerException("Entry record: more SEQUENCEs than schema records");
        }

        // Holds only the fields the record carries, so a stored null and an absent field differ.
        Map<String, Object> values = new HashMap<>();
        for (Map.Entry<String, Class<?>> field : declared.entrySet()) {
            String name = field.getKey();
            DerFieldStore store = holder.get(name);
            if (store == null) continue;
            Class<?> type = field.getValue();
            Object value = slot(store, name, type, depth, decodeUnit, resolution);
            if (value != null && !type.isInstance(value)) {
                throw new InvalidObjectException("Entry " + leaf.getName() + ": wire field '"
                        + name + "' is a " + value.getClass().getName() + ", not a "
                        + type.getName());
            }
            values.put(name, value);
        }
        return construct(leaf, values);
    }

    /**
     * The local class each record names: an entry level of {@code leaf}, each a strict
     * superclass of the one before. No class is loaded by a record's name, so a record
     * cannot bring one in.
     */
    private static Class<?>[] levelsNamedBy(Class<?> leaf,
                                            List<AtomicSerialSchemaRecord> leafFirst)
            throws DerException {
        Class<?>[] named = new Class<?>[leafFirst.size()];
        Class<?> next = leaf;
        for (int i = 0; i < named.length; i++) {
            String name = leafFirst.get(i).className();
            Class<?> c = next;
            while (c != null && !(EntryClasses.isEntryLevel(c) && c.getName().equals(name))) {
                c = c.getSuperclass();
            }
            if (c == null || (i == 0 && c != leaf)) {
                throw new DerException("Entry record: '" + name + "' is not a @SerialEntry"
                        + " class of " + leaf.getName() + " in hierarchy order");
            }
            named[i] = c;
            next = c.getSuperclass();
        }
        return named;
    }

    /**
     * Refuses a wire name carried twice, a declared field carried by the record of a
     * class that does not declare it, and a declared field whose sender wire type
     * differs from the one the local {@code entryForm()} produces. This runs before any
     * field is decoded, because decoding an enum or a nested value builds objects.
     *
     * <p>The second refusal keeps a declared field in its own class's record. The
     * {@code GetEntryArg} namespace is the whole hierarchy, so without it the same entry
     * could be sent with a field in any class's SEQUENCE, or with a class's record left
     * out and its fields carried by another: bytes no encoder writes (MEASURED
     * 2026-12-23, {@code EntryRecordCanonicalFormTest}, both forms decoded before this
     * check). It does not give an entry one record form. Decode also accepts a record or
     * a field left out, which then defaults; the fields of one record in another order,
     * schema and payload together; and a field the receiver does not declare, which is
     * ignored wherever it is carried (measured 2026-12-23, second-round review).
     *
     * @param recordClass the local class each record names, from {@link #levelsNamedBy}
     */
    private static void checkWireTypes(Class<?> leaf, List<AtomicSerialSchemaRecord> leafFirst,
                                       Class<?>[] recordClass, Map<String, Class<?>> declared)
            throws DerException {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < recordClass.length; i++) {
            Set<String> own = new HashSet<>();
            for (EntryWireField f : EntryClasses.wireFields(recordClass[i])) {
                own.add(f.getName());
            }
            for (AtomicSerialFieldDef def : leafFirst.get(i).fields()) {
                String name = def.wireName();
                if (!seen.add(name)) {
                    throw new DerException("Entry record: wire field '" + name + "' twice");
                }
                Class<?> type = declared.get(name);
                if (type == null) continue;
                if (!own.contains(name)) {
                    throw new DerException("Entry " + leaf.getName() + ": wire field '" + name
                            + "' is carried by the record of " + recordClass[i].getName()
                            + ", which does not declare it");
                }
                if (!SchemaGenerator.entryWireType(type, leaf).equals(def.wireType())) {
                    throw new DerException("Entry " + leaf.getName() + ": wire field '" + name
                            + "' is declared " + type.getName() + " but the record says '"
                            + def.wireType() + "'");
                }
            }
        }
    }

    /** Decodes one field, admitting nested objects against the {@code entryForm()} type. */
    private static Object slot(DerFieldStore store, String name, Class<?> type, int depth,
                               DeserializationCompletion decodeUnit,
                               ResolutionContext resolution)
            throws IOException, ClassNotFoundException {
        if (store.isCollection(name)) {
            return ObjectCodec.decodeCollection(store.rawCollection(name),
                    store.collectionWireType(name), depth, decodeUnit, resolution, type,
                    Object.class, Object.class);
        }
        if (store.isNestedArray(name)) {
            return ObjectCodec.decodeNestedArray(store.rawNestedArray(name),
                    store.nestedArrayComponentClassName(name), type.getComponentType(), depth,
                    decodeUnit, resolution);
        }
        if (store.isNested(name)) {
            return ObjectCodec.decodeNested(store.rawNested(name), type, depth, decodeUnit,
                    resolution);
        }
        return store.get(name, (Object) null);
    }

    private static Object construct(Class<?> leaf, Map<String, Object> values)
            throws IOException {
        Throwable cause;
        try {
            Constructor<?> ctor = leaf.getConstructor(GetEntryArg.class);
            return ctor.newInstance(new Values(values));
        } catch (InvocationTargetException e) {
            cause = e.getCause();
            if (cause instanceof IOException io) throw io;
            if (cause instanceof Error err) throw err;
        } catch (NoSuchMethodException | IllegalAccessException | InstantiationException e) {
            cause = e;
        }
        // An unchecked exception from the constructor's own checks leaves as a checked one.
        InvalidObjectException refused = new InvalidObjectException(
                "Construction of entry " + leaf.getName() + " failed: " + cause);
        refused.initCause(cause);
        throw refused;
    }

    /** The {@code GetEntryArg} over the fields a record carried. */
    private static final class Values extends GetEntryArg {
        private final Map<String, Object> values;

        Values(Map<String, Object> values) {
            this.values = values;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T get(String name, T defaultValue, Class<T> type) throws IOException {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(type, "type");
            if (!values.containsKey(name)) return defaultValue;
            Object value = values.get(name);
            if (value != null && !type.isInstance(value)) {
                throw new InvalidObjectException("Entry field '" + name + "' is a "
                        + value.getClass().getName() + ", not a " + type.getName());
            }
            return (T) value;
        }

        @Override
        public boolean defaulted(String name) {
            return !values.containsKey(Objects.requireNonNull(name, "name"));
        }
    }
}
