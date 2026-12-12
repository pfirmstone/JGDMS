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
package org.apache.river.reggie.proxy;

import org.apache.river.proxy.MarshalledWrapper;
import org.apache.river.reggie.proxy.ClassMapper.EntryField;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.rmi.MarshalException;
import java.rmi.RemoteException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import net.jini.core.constraint.InvocationConstraints;
import net.jini.core.constraint.MarshallingFormat;
import net.jini.core.entry.Entry;
import net.jini.core.entry.EntryWireField;
import net.jini.core.entry.GetEntryArg;
import net.jini.core.entry.SerialEntry;
import net.jini.io.MarshalledInstance;
import org.apache.river.api.io.AtomicMarshalledInstance;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.PutArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;
import org.apache.river.api.io.Valid;

/**
 * An EntryRep contains the fields of an Entry packaged up for
 * transmission between client-side proxies and the registrar server.
 * Instances are never visible to clients, they are private to the
 * communication between the proxies and the server.
 * <p>
 * This class only has a bare minimum of methods, to minimize
 * the amount of code downloaded into clients.
 *
 * @author Sun Microsystems, Inc.
 *
 */
@AtomicSerial
public final class EntryRep implements Cloneable {

    public static SerialForm[] serialForm(){
        return new SerialForm[]{
            /** @serialField The Class of the Entry converted to EntryClass. */
            new SerialForm("eclass", EntryClass.class),
            /** @serialField The codebase of the entry class. */
            new SerialForm("codebase", String.class),
            /** @serialField The public fields of the Entry, each marshalled into
             * its own {@code MarshalledInstance} (born ATOMIC_DER when the
             * registrar/proxy is DER-configured, legacy JOSS otherwise -- see
             * {@code useDer}). Homogeneous element type, DER-schema-encodable
             * via the {@code array:@AtomicSerial} route (mirrors Outrigger's
             * {@code EntryRep.values}); a bare {@code Object[]} is not (rejected
             * by the DER SchemaGenerator as heterogeneous). Every field is
             * wrapped -- the previous immutable-known-types raw-storage
             * optimization is removed. The fields are in super- to subclass
             * order. */
            new SerialForm("fields", MarshalledInstance[].class)
        };
    }
    
    public static void serialize(PutArg arg, EntryRep er) throws IOException{
        arg.put("eclass", er.eclass);
        arg.put("codebase", er.codebase);
        synchronized (er.fields){
            arg.put("fields", er.fields.clone());
        }
        arg.writeArgs();
    }

    /**
     * The Class of the Entry converted to EntryClass.
     *
     * @serial
     */
    public final EntryClass eclass;
    /**
     * The codebase of the entry class.
     * 
     * @serial
     */
    public final String codebase;
    /**
     * The public fields of the Entry, each marshalled into its own
     * {@code MarshalledInstance} (born ATOMIC_DER or legacy JOSS -- see
     * {@link #marshal(Object, boolean)}).  The fields are in super- to
     * subclass order.
     *
     * @serial
     */
    private final MarshalledInstance[] fields; // Individual fields were mutated by RegistrarImpl

    transient List flds; // Reggie now uses flds to access fields.

    /**
     * {@code true} if the last time this object was unmarshalled, integrity
     * was being enforced -- sampled from the stream at GetArg construction
     * time (mirroring {@link EntryClass}/{@link ServiceType}), since a raw
     * {@code MarshalledInstance} (unlike {@code MarshalledWrapper}) does not
     * self-track integrity and needs it passed explicitly to {@code get()}.
     * Only meaningful -- and only ever consulted by {@link #get()} /
     * {@link #getViaSerialEntry(Class)} -- on an {@code EntryRep} that was
     * itself produced by real deserialization (always client-side); an
     * {@code EntryRep} built fresh from an {@code Entry}, or copied via
     * {@link #EntryRep(EntryRep, boolean)}, never has {@code get()} called on
     * it (the registrar only matches/relays), so the {@code false} default
     * is inert there.
     */
    private transient boolean integrity = false;

    public List fields(){
	return flds;
    }

    private static boolean check(GetArg arg)
	    throws IOException, ClassNotFoundException{
	EntryClass eclass = Valid.notNull(
	    arg.get("eclass", null, EntryClass.class),
	    "eclass cannot be null"
	);
	String codebase = arg.get("codebase", null, String.class);
	MarshalledInstance [] fields = Valid.notNull(
	    arg.get("fields", null, MarshalledInstance[].class),
	    "fields array cannot be null"
	);
	return true;
    }

    EntryRep(GetArg arg) throws IOException, ClassNotFoundException{
	this(arg, check(arg));
    }

    private EntryRep(GetArg arg, boolean check)
	    throws IOException, ClassNotFoundException{
	eclass = arg.get("eclass", null, EntryClass.class);
	codebase = arg.get("codebase", null, String.class);
	fields = Valid.copy(arg.get("fields", null, MarshalledInstance[].class));
	flds = Collections.synchronizedList(Arrays.asList(fields != null ? fields : new MarshalledInstance[0]));
	integrity = MarshalledWrapper.integrityEnforced(arg);
    }

    /**
     * For clone and Reggie
     */
    public EntryRep(EntryRep copy, boolean replaceEntryClass){
	eclass = replaceEntryClass ? copy.eclass.getReplacement(): copy.eclass;
	codebase = copy.codebase;
	synchronized (copy.fields){
	    fields = copy.fields.clone();
	}
	flds = Collections.synchronizedList(Arrays.asList(fields != null ? fields : new MarshalledInstance[0]));
    }
    
    /**
     * Converts an Entry to an EntryRep.  Any exception that results
     * is bundled up into a MarshalException.
     *
     * @param useDer if {@code true}, marshallable fields are wrapped via DER
     *     ({@code MarshalledInstance} + {@code MarshallingFormat.ATOMIC_DER});
     *     if {@code false}, the legacy JOSS {@code AtomicMarshalledInstance}
     *     form is used (unchanged pre-existing behavior). Callers derive
     *     this from the relevant proxy/registration's own immutable, born
     *     {@code entryFormat} field (e.g. {@code RegistrarProxy.useDer()}),
     *     never from {@code getConstraints()}.
     */
    private EntryRep(Entry entry, boolean needCodebase, boolean useDer) throws RemoteException {
	EntryClassBase ecb = ClassMapper.toEntryClassBase(entry.getClass());
	eclass = ecb.eclass;
	codebase = needCodebase ? ecb.codebase : null;
	try {
	    fields = fields(entry, useDer);
	} catch (IOException e) {
	    throw new MarshalException("error marshalling arguments", e);
	} catch (IllegalAccessException e) {
	    throw new MarshalException("error marshalling arguments", e);
	}
	flds = Collections.synchronizedList(Arrays.asList(fields != null ? fields : new MarshalledInstance[0]));
    }

    /**
     * Marshals every usable field of {@code entry} into its own
     * {@code MarshalledInstance}, mirroring Outrigger's
     * {@code EntryRep.values} (board-reviewed, commit {@code 5899a7f9e}).
     * Every field is wrapped -- unlike the pre-A3-rework scheme, there is no
     * raw-storage optimization for known-immutable types (String, boxed
     * scalars, ...): a bare {@code Object[]} of mixed raw/wrapped elements
     * is not DER-schema-encodable (rejected by the SchemaGenerator as
     * heterogeneous), while a homogeneous {@code MarshalledInstance[]} is,
     * via the existing {@code array:@AtomicSerial} route. Byte-comparison
     * matching ({@link #equals(Object)}/{@link #matchEntry(EntryRep)}) stays
     * correct because DER (and the JOSS {@code AtomicMarshalledInstance}
     * form used when {@code useDer} is {@code false}) are both canonical:
     * equal values marshal to identical bytes.
     */
    private static MarshalledInstance[] fields(Entry entry, boolean useDer)
            throws IOException, IllegalArgumentException, IllegalAccessException {
        Class<?> cls = entry.getClass();
        if (cls.isAnnotationPresent(SerialEntry.class)) {
            return fieldsViaSerialEntry(cls, entry, useDer);
        }
        EntryField[] efields = ClassMapper.getFields(cls);
        MarshalledInstance[] fields = new MarshalledInstance[efields.length];
        for (int i = efields.length; --i >= 0; ) {
            EntryField f = efields[i];
            Object val = f.field.get(entry);
            if (val != null) {
                fields[i] = marshal(val, useDer);
            }
        }
        return fields;
    }

    /**
     * Marshals {@code val} either via DER ({@code useDer == true}) or the legacy
     * JOSS {@code AtomicMarshalledInstance} form ({@code useDer == false}).
     */
    private static MarshalledInstance marshal(Object val, boolean useDer) throws IOException {
        return useDer
            ? new MarshalledInstance(val, Collections.EMPTY_SET,
                new InvocationConstraints(MarshallingFormat.ATOMIC_DER, null))
            : new AtomicMarshalledInstance(val);
    }

    /**
     * Serialises an {@code @SerialEntry} instance by invoking its static
     * {@code serialize(PutEntryArg, T)} method and collecting the results,
     * marshalling every non-null wire-field value into its own
     * {@code MarshalledInstance} (see {@link #fields(Entry, boolean)}).
     */
    private static MarshalledInstance[] fieldsViaSerialEntry(Class<?> cls, Entry entry, boolean useDer)
            throws IOException {
        try {
            Method entryFormMethod = cls.getMethod("entryForm");
            EntryWireField[] wireFields = (EntryWireField[]) entryFormMethod.invoke(null);
            PutEntryArgImpl putArg = new PutEntryArgImpl(wireFields);
            Method serializeMethod = cls.getMethod("serialize",
                    net.jini.core.entry.PutEntryArg.class, cls);
            serializeMethod.invoke(null, putArg, entry);
            Object[] rawValues = putArg.getResult();
            MarshalledInstance[] fields = new MarshalledInstance[wireFields.length];
            for (int i = 0; i < wireFields.length; i++) {
                Object val = rawValues[i];
                if (val != null) {
                    fields[i] = marshal(val, useDer);
                }
            }
            return fields;
        } catch (NoSuchMethodException e) {
            throw new MarshalException(
                cls.getName() + " is @SerialEntry but missing required static method", e);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof IOException) throw (IOException) cause;
            throw new MarshalException(
                "Exception during " + cls.getName() + ".serialize()", e);
        } catch (IllegalAccessException e) {
            throw new MarshalException(
                "Cannot access serialize() on " + cls.getName(), e);
        }
    }

    /**
     * Convert back to an Entry.  If the Entry cannot be constructed,
     * null is returned.  If a field cannot be unmarshalled, it is set
     * to null.
     * @return The Entry this EntryRep represents.
     */
    public Entry get() {
	try {
	    Class clazz = eclass.toClass(codebase);
	    if (clazz.isAnnotationPresent(SerialEntry.class)) {
		return getViaSerialEntry(clazz);
	    }
	    EntryField[] efields = ClassMapper.getFields(clazz);
	    Entry entry = (Entry)clazz.getDeclaredConstructor().newInstance();
	    for (int i = efields.length; --i >= 0; ) {
		Object val = flds.get(i);
		EntryField f = efields[i];
		Field rf = f.field;
		try {
		    if (val != null)
			// The entry's own field type bounds the class the bytes name.
			val = ((MarshalledInstance) val).get(integrity, rf.getType());
		    rf.set(entry, val);
		} catch (Throwable e) {
		    if (e instanceof IllegalArgumentException) {
			// fix 4872566: work around empty exception message
			String msg = "unable to assign " +
			    ((val != null) ?
				"value of type " + val.getClass().getName() :
				"null") +
			    " to field " + rf.getDeclaringClass().getName() +
			    "." + rf.getName() + " of type " +
			    rf.getType().getName();
			e = new ClassCastException(msg).initCause(e);
		    }
		    RegistrarProxy.handleException(e);
		}
	    }
	    return entry;
	} catch (Throwable e) {
	    RegistrarProxy.handleException(e);
	}
	return null;
    }

    /**
     * Deserialises a {@code @SerialEntry} entry via its {@code (GetEntryArg)}
     * constructor, first unmarshalling any {@link MarshalledInstance} values
     * back to their original objects.
     */
    private Entry getViaSerialEntry(Class clazz) {
	try {
	    Method entryFormMethod = clazz.getMethod("entryForm");
	    EntryWireField[] wireFields = (EntryWireField[]) entryFormMethod.invoke(null);
	    // Unmarshal wrapped values back to their original types
	    Object[] rawValues = new Object[wireFields.length];
	    for (int i = 0; i < wireFields.length && i < flds.size(); i++) {
		Object val = flds.get(i);
		if (val instanceof MarshalledInstance) {
		    try {
			// The declared wire field type bounds the class the bytes
			// name; a primitive is carried boxed, so it bounds nothing.
			Class<?> bound = wireFields[i].getType();
			if (bound.isPrimitive()) bound = Object.class;
			val = ((MarshalledInstance) val).get(integrity, bound);
		    } catch (Throwable e) {
			RegistrarProxy.handleException(e);
			val = null;
		    }
		}
		rawValues[i] = val;
	    }
	    GetEntryArg getArg = new GetEntryArgImpl(wireFields, rawValues);
	    Constructor ctor = clazz.getConstructor(GetEntryArg.class);
	    return (Entry) ctor.newInstance(getArg);
	} catch (Throwable e) {
	    RegistrarProxy.handleException(e);
	}
	return null;
    }

    /**
     * We don't need this in the client or the server, but since we
     * redefine equals we provide a minimal hashCode that works.
     */
    public int hashCode() {
	return eclass.hashCode();
    }

    /**
     * EntryReps are equal if they have the same class and the fields
     * are pairwise equal.  This is really only needed in the server,
     * but it's very convenient to have here.
     */
    public boolean equals(Object obj) {
	if (obj instanceof EntryRep) {
	    EntryRep entry = (EntryRep)obj;
	    if (!eclass.equals(entry.eclass) ||
		flds.size() != entry.flds.size())
		return false;
	    for (int i = flds.size(); --i >= 0; ) {
		if ((flds.get(i) == null && entry.flds.get(i) != null) ||
		    (flds.get(i) != null && !flds.get(i).equals(entry.flds.get(i))))
		    return false;
	    }	    
	    return true;
	}
	return false;
    }

    /**
     * Test if an entry matches a template.  
     */
    public boolean matchEntry(EntryRep tmpl) {
	if (!tmpl.eclass.isAssignableFrom(eclass) ||
	    tmpl.flds.size() > flds.size())
	    return false;
	for (int i = tmpl.flds.size(); --i >= 0; ) {
	    if (tmpl.flds.get(i) != null &&
		!tmpl.flds.get(i).equals(flds.get(i)))
		return false;
	}
	return true;
    }

    /**
     * Deep clone (which just means cloning the fields array too).
     * This is really only needed in the server, but it's very
     * convenient to have here.
     */
    @Override
    public Object clone() {
	return new EntryRep(this, false);
	}

    /**
     * Converts an array of Entry to an array of EntryRep.  If needCodebase
     * is false, then the codebase of every EntryRep will be null.
     *
     * @param useDer whether to marshal fields via DER instead of the legacy
     *     JOSS form; callers derive this from the relevant proxy/
     *     registration's own immutable, born {@code entryFormat} field.
     */
    public static EntryRep[] toEntryRep(Entry[] entries, boolean needCodebase, boolean useDer)
	throws RemoteException
    {
	EntryRep[] reps = null;
	if (entries != null) {
	    reps = new EntryRep[entries.length];
	    for (int i = entries.length; --i >= 0; ) {
		if (entries[i] != null) {
		    reps[i] = new EntryRep(entries[i], needCodebase, useDer);
		}
	    }
	}
	return reps;
    }

    /** Converts an array of EntryRep to an array of Entry. */
    public static Entry[] toEntry(EntryRep[] reps) {
	Entry[] entries = null;
	if (reps != null) {
	    entries = new Entry[reps.length];
	    for (int i = reps.length; --i >= 0; ) {
		entries[i] = reps[i].get();
	    }
	}
	return entries;
    }
}
