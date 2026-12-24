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
package org.apache.river.system;

import java.io.IOException;
import java.io.InvalidObjectException;
import java.rmi.MarshalledObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.jini.config.ConfigurationException;
import net.jini.core.constraint.InvocationConstraints;
import net.jini.core.constraint.MarshallingFormat;
import net.jini.core.entry.Entry;
import net.jini.io.MarshalledInstance;
import net.jini.lookup.entry.ServiceControlled;

/**
 * The stored form of a service's lookup attributes: one ATOMIC DER
 * {@code MarshalledInstance} per attribute, so that an attribute whose class has
 * been lost does not take the others with it. Each service keeps its own log and
 * snapshot framing around these.
 *
 * <p><b>Contract.</b> A stored attribute that cannot be read is not published,
 * and is not discarded: the reader hands its stored form back to the service,
 * which writes it into every later snapshot, so that a later start can read it.
 * That holds for every failure but a {@code VirtualMachineError}, because a
 * missing jar or a policy that denies {@code DeSerializationPermission} is put
 * right by an administrator, and the next snapshot must not have destroyed the
 * attribute first. An attribute that can be read but not stored again is treated
 * the same way: an older release stored any {@code Serializable} attribute, and the
 * next snapshot would leave out one that has no DER form. Every attribute left
 * unpublished or unstored is logged at {@code WARNING} with the cause. Stored
 * attributes are read with the class loader the caller names, never the
 * thread-context loader.
 */
public final class PersistedAttributes {

    private PersistedAttributes() {
        throw new AssertionError("no instances");
    }

    /**
     * Refuses a configured attribute that this service could not store and read
     * back as an instance of the same class: published now, it would be missing or
     * changed after the next start, or could not be sent to an administrator.
     *
     * @param attributes the configured attributes, or {@code null} for none
     * @param loader     the loader of the service that will read them back
     * @throws ConfigurationException naming the class of the first attribute
     *         that cannot be stored and read back as its own class
     */
    public static void requireConfigured(Entry[] attributes, ClassLoader loader)
            throws ConfigurationException {
        if (attributes == null) return;
        for (Entry attribute : attributes) {
            if (attribute == null) continue;
            try {
                requireReadBack(attribute, loader);
            } catch (VirtualMachineError e) {
                throw e;
            } catch (Throwable e) {
                throw new ConfigurationException("initialLookupAttributes: the attribute of class "
                        + attribute.getClass().getName() + " cannot be stored and read back: "
                        + e.getMessage(), e);
            }
        }
    }

    /**
     * Refuses an administrative change that holds an attribute this service could
     * not store and read back as an instance of the same class. Call it before the
     * live attributes change, with the attributes to be added or the modification
     * sets; templates are not stored. A {@code null} element (a deletion) and a
     * {@code null} array pass.
     *
     * @param attributes the attributes about to be added, or used as modifications
     * @param loader     the loader of the service that will read them back
     * @throws SecurityException if a {@code ServiceControlled} element cannot be stored
     *         and read back, or reading an element back is denied
     * @throws IllegalArgumentException naming the class of the first other attribute
     *         that cannot be stored and read back
     */
    public static void requireStorable(Entry[] attributes, ClassLoader loader) {
        if (attributes == null) return;
        for (Entry attribute : attributes) {
            if (attribute == null) continue;
            try {
                requireReadBack(attribute, loader);
            } catch (SecurityException | VirtualMachineError e) {
                throw e;
            } catch (Throwable e) {
                String message = "lookup attribute of class " + attribute.getClass().getName()
                        + " cannot be stored and read back: " + e.getMessage();
                // JoinAdmin answers a ServiceControlled attribute with SecurityException, and
                // this check runs before the one in JoinManager that would.
                if (attribute instanceof ServiceControlled) {
                    throw new SecurityException(message, e);
                }
                throw new IllegalArgumentException(message, e);
            }
        }
    }

    /**
     * The stored forms of {@code attributes}, in order, followed by those of the
     * attributes that could not be read. A live attribute that cannot be encoded
     * is left out.
     *
     * @param attributes the live attributes, or {@code null} for none
     * @param unread     stored forms the last read handed back
     * @param logger     where a left-out attribute is reported
     * @return the stored forms
     */
    public static MarshalledInstance[] marshal(Entry[] attributes,
                                               List<MarshalledInstance> unread,
                                               Logger logger) {
        Objects.requireNonNull(unread, "unread");
        List<MarshalledInstance> result = new ArrayList<>();
        if (attributes != null) {
            for (Entry attribute : attributes) {
                try {
                    result.add(stored(attribute));
                } catch (IOException | RuntimeException | LinkageError e) {
                    logger.log(Level.WARNING, "Lookup attribute not stored, it will be lost at"
                            + " restart: " + (attribute == null ? "null"
                                    : attribute.getClass().getName()), e);
                }
            }
        }
        result.addAll(unread);
        return result.toArray(new MarshalledInstance[0]);
    }

    /**
     * Reads one stored attribute into {@code into}. If it cannot be read, or cannot
     * be stored again, nothing is added to {@code into}, and its stored form is added
     * to {@code unread}.
     *
     * @param stored a {@code MarshalledInstance}, or a {@code java.rmi.MarshalledObject}
     *               written by an older release
     * @param loader the loader of the service that owns the attributes
     * @param logger where an unreadable attribute is reported
     * @param into   receives the attribute, which is {@code null} if {@code null} was stored
     * @param unread receives the stored form of an attribute that cannot be read
     * @return false if the attribute could not be read
     */
    public static boolean read(Object stored, ClassLoader loader, Logger logger,
                               List<Entry> into, List<MarshalledInstance> unread) {
        return readOne(stored, loader, logger, into, Objects.requireNonNull(unread, "unread"));
    }

    /**
     * Reads stored attributes, setting aside each one that cannot be read.
     *
     * @param stored the stored forms, or {@code null} for none
     * @param loader the loader of the service that owns the attributes
     * @param logger where an unreadable attribute is reported
     * @param unread receives the stored forms of the attributes that cannot be read
     * @return the attributes that could be read
     */
    public static Entry[] unmarshal(Object[] stored, ClassLoader loader, Logger logger,
                                    List<MarshalledInstance> unread) {
        if (stored == null) return new Entry[0];
        List<Entry> result = new ArrayList<>(stored.length);
        for (Object element : stored) {
            read(element, loader, logger, result, unread);
        }
        return result.toArray(new Entry[0]);
    }

    /**
     * Reads stored values whose positions matter, as the templates and the
     * modifications of a change logged by an older release do. They are not
     * attributes, so none is set aside to be written back.
     *
     * @return all of them in order, or {@code null} if any could not be read
     */
    public static Entry[] unmarshalAll(Object[] stored, ClassLoader loader, Logger logger) {
        if (stored == null) return new Entry[0];
        List<Entry> result = new ArrayList<>(stored.length);
        for (Object element : stored) {
            if (!readOne(element, loader, logger, result, null)) return null;
        }
        return result.toArray(new Entry[0]);
    }

    private static boolean readOne(Object stored, ClassLoader loader, Logger logger,
                                   List<Entry> into, List<MarshalledInstance> unread) {
        MarshalledInstance instance = null;
        try {
            instance = (stored instanceof MarshalledInstance)
                    ? (MarshalledInstance) stored
                    : new MarshalledInstance((MarshalledObject<?>) stored);
            Entry attribute = (Entry) instance.get(loader, false, null, null);
            // Published, it would be left out of the next snapshot, and its stored form lost.
            if (unread != null && attribute != null) requireReadBack(attribute, loader);
            into.add(attribute);
            return true;
        } catch (VirtualMachineError e) {
            throw e;
        } catch (Throwable e) {
            // instance is null only for something no release writes, which has no stored
            // form to hand back.
            boolean kept = unread != null && instance != null;
            if (kept) unread.add(instance);
            logger.log(Level.WARNING, kept
                    ? "Stored lookup attribute cannot be read, or not stored again; it is not"
                      + " published, and is kept in the store"
                    : "Stored lookup attribute value cannot be read", e);
            return false;
        }
    }

    /**
     * Refuses an attribute that has no stored form, or whose stored form is read back
     * as another class. Decoding without complaint is not enough: an unannotated
     * subclass of an {@code @AtomicSerial} entry class is encoded as that superclass
     * (JGDMS-STD-006 sec.3.10), so it would be one class now and another after a
     * restart. Classes are compared by name, as a lookup service compares them: the
     * loader named here need not be the one that defined the attribute's class.
     */
    private static void requireReadBack(Entry attribute, ClassLoader loader)
            throws IOException, ClassNotFoundException {
        Object back = stored(attribute).get(loader, false, null, null);
        String readAs = back == null ? null : back.getClass().getName();
        if (!attribute.getClass().getName().equals(readAs)) {
            throw new InvalidObjectException("it is read back as " + readAs);
        }
    }

    private static MarshalledInstance stored(Entry attribute) throws IOException {
        return new MarshalledInstance(attribute, Collections.EMPTY_SET,
                new InvocationConstraints(MarshallingFormat.ATOMIC_DER, null));
    }
}
