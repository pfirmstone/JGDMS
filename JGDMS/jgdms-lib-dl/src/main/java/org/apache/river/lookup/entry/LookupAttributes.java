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

package org.apache.river.lookup.entry;

import net.jini.core.entry.Entry;
import net.jini.core.entry.EntryWireField;
import net.jini.core.entry.GetEntryArg;
import net.jini.core.entry.PutEntryArg;
import net.jini.core.entry.SerialEntry;
import net.jini.lookup.entry.ServiceControlled;
import java.io.InvalidObjectException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.io.IOException;
import java.io.Serializable;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.jini.io.MarshalledInstance;

/**
 * Some simple utilities for manipulating lookup service attributes.
 * These are not high-performance operations; it is expected that
 * they are called relatively infrequently.
 *
 * @author Sun Microsystems, Inc.
 *
 */
public class LookupAttributes {

    private LookupAttributes() {}

    /** Comparator for sorting fields */
    private static final FieldComparator comparator = new FieldComparator();
    private static final Class[] noArg = new Class[0];

    /**
     * Returns a new array containing the elements of the 
     * <code>addAttrSets</code> parameter (that are not duplicates of
     * any of the elements already in the <code>attrSets</code> parameter)
     * added to the elements of <code>attrSets</code>. The parameter
     * arrays are not modified.
     * <p>
     * Note that attribute equality is defined in terms of 
     * <code>MarshalledObject.equals</code> on field values.  The 
     * parameter arrays are not modified.
     * <p>
     * Throws an <code>IllegalArgumentException</code> if any element of
     * <code>addAttrSets</code> is not an instance of a valid
     * <code>Entry</code> class (the class is not public, or does not have a
     * no-arg constructor, or has primitive public non-static non-final
     * fields).
     * @param attrSets original Entry attributes
     * @param addAttrSets Entry attributes to added if not already contained in attrSets
     * @return new array of Entry attributes, containing no duplicates.
     */
    public static Entry[] add(Entry[] attrSets, Entry[] addAttrSets) {
	return add(attrSets, addAttrSets, false);
    }

    /**
     * Returns a new array containing the elements of the 
     * <code>addAttrSets</code> parameter (that are not duplicates of
     * any of the elements already in the <code>attrSets</code> parameter)
     * added to the elements of <code>attrSets</code>. The parameter
     * arrays are not modified.
     * <p>
     * Note that attribute equality is defined in terms of 
     * <code>MarshalledInstance.equals</code> on field values.  The 
     * parameter arrays are not modified.
     * <p>
     * If the <code>checkSC</code> parameter is <code>true</code>,
     * then a <code>SecurityException</code> is thrown if any elements
     * of the <code>addAttrSets</code> parameter are instanceof 
     * <code>ServiceControlled</code>.
     * <p>
     * Throws an <code>IllegalArgumentException</code> if any element of
     * <code>addAttrSets</code> is not an instance of a valid
     * <code>Entry</code> class (the class is not public, or does not have a
     * no-arg constructor, or has primitive public non-static non-final
     * fields).
     * @param attrSets original Entry attributes
     * @param addAttrSets Entry attributes to added if not already contained in attrSets
     * @param checkSC if true checks for any elements of addAttrSets are instances
     * of ServiceControlled.
     * @return new array of Entry attributes, containing no duplicates.
     */
    public static Entry[] add(Entry[] attrSets,
			      Entry[] addAttrSets,
			      boolean checkSC)
    {
	check(addAttrSets, false);
	Entry[] newSets = concat(attrSets, addAttrSets);
	for (int i = newSets.length; --i >= attrSets.length; ) {
	    if (checkSC)
		check(newSets[i]);
	    if (isDup(newSets, i))
		newSets = delete(newSets, i);
	}
	return newSets;
    }

    /**
     * Returns a new array that contains copies of the attributes in the
     * <code>attrSets</code> parameter, modified according to the contents
     * of both the <code>attrSetTmpls</code> parameter and the 
     * <code>modAttrSets</code> parameter. The parameter arrays and
     * their <code>Entry</code> instances are not modified.
     * <p>
     * Throws an <code>IllegalArgumentException</code> if any element of
     * <code>attrSetTmpls</code> or <code>modAttrSets</code> is not an
     * instance of a valid <code>Entry</code> class (the class is not public,
     * or does not have a no-arg constructor, or has primitive public
     * non-static non-final fields).
     * @param attrSets Entry attributes
     * @param attrSetTmpls Entry attribute templates
     * @param modAttrSets Entry modified attributes
     * @return a new array of Entry attributes.
     */
    public static Entry[] modify(Entry[] attrSets,
				 Entry[] attrSetTmpls,
				 Entry[] modAttrSets)
    {
	return modify(attrSets, attrSetTmpls, modAttrSets, false);
    }

    /**
     * Returns a new array that contains copies of the attributes in the
     * <code>attrSets</code> parameter, modified according to the contents
     * of both the <code>attrSetTmpls</code> parameter and the 
     * <code>modAttrSets</code> parameter. The parameter arrays and
     * their <code>Entry</code> instances are not modified.
     * <p>
     * If the <code>checkSC</code> parameter is <code>true</code>, then a
     * <code>SecurityException</code> is thrown if any elements of the
     * <code>attrSets</code> parameter that would be deleted or modified
     * are instanceof <code>ServiceControlled</code>.
     * <p>
     * Throws an <code>IllegalArgumentException</code> if any element of
     * <code>attrSetTmpls</code> or <code>modAttrSets</code> is not an
     * instance of a valid <code>Entry</code> class (the class is not public,
     * or does not have a no-arg constructor, or has primitive public
     * non-static non-final fields).
     * @param attrSets Entry attributes
     * @param attrSetTmpls Entry attribute templates
     * @param modAttrSets Entry modified attributes
     * @param checkSC if true checks for any elements of addAttrSets are instances
     * of ServiceControlled.
     * @return a new array of Entry attributes.
     */
    public static Entry[] modify(Entry[] attrSets,
				 Entry[] attrSetTmpls,
				 Entry[] modAttrSets,
				 boolean checkSC)
    {
	if (attrSetTmpls.length != modAttrSets.length)
	    throw new IllegalArgumentException(
				       "attribute set length mismatch");
	for (int i = modAttrSets.length; --i >= 0; ) {
	    if (modAttrSets[i] != null &&
		!isAssignableFrom(modAttrSets[i].getClass(),
				  attrSetTmpls[i].getClass()))
		throw new IllegalArgumentException(
					   "attribute set type mismatch");
	}
	check(attrSetTmpls, false);
	check(modAttrSets, true);
	attrSets = (Entry[])attrSets.clone();
	for (int i = attrSets.length; --i >= 0; ) {
	    Entry pre = attrSets[i];
	    for (int j = attrSetTmpls.length; --j >= 0; ) {
		if (matches(attrSetTmpls[j], pre)) {
		    if (checkSC)
			check(pre);
		    Entry mods = modAttrSets[j];
		    if (mods == null) {
			attrSets = delete(attrSets, i);
			break;
		    } else {
			attrSets[i] = update(attrSets[i], mods);
		    }
		}
	    }
	}
	for (int i = attrSets.length; --i >= 0; ) {
	    if (isDup(attrSets, i))
		attrSets = delete(attrSets, i);
	}
	return attrSets;
    }

    /**
     * Test that two entries are the same type, with the same
     * field values. Attribute equality is defined in terms of
     * <code>MarshalledObject.equals</code> on field values.
     * The fields compared are those of {@link #fieldValues(Entry)}: the public
     * non-static, non-final, non-transient fields of each legacy class in the
     * entry's chain, and the wire fields of each
     * {@link SerialEntry @SerialEntry} class in it.
     * @param e1 an Entry
     * @param e2 A second Entry
     * @return true if Entries are the same type.
     */
    public static boolean equal(Entry e1, Entry e2) {
	if (!equal(e1.getClass(), e2.getClass()))
	    return false;
	Object[] vals1 = fieldValues(e1);
	Object[] vals2 = fieldValues(e2);
	if (vals2.length < vals1.length)
	    throw new IllegalArgumentException("type mismatch");
	for (int i = vals1.length; --i >= 0; ) {
	    if (!equal(vals1[i], vals2[i]))
		return false;
	}
	return true;
    }

    /** Tests that two <code>Entry[]</code> arrays are the same.
     * @param attrSet1 first Entry array.
     * @param attrSet2 second Entry array
     * @return true if both arrays contain the same number of elements with 
     * equal entries
     */
    public static boolean equal(Entry[] attrSet1, Entry[] attrSet2) {
	return contains(attrSet1, attrSet2) && contains(attrSet2, attrSet1);
    }

    /**
     * Test if the parameter <code>tmpl</code> is the same class as, or a
     * superclass of, the parameter <code>e</code>, and that every 
     * non-<code>null</code> field of <code>tmpl</code> is the
     * same as the corresponding field of <code>e</code>. Attribute equality
     * is defined in terms of <code>MarshalledObject.equals</code> on
     * field values. The fields compared are those of
     * {@link #fieldValues(Entry)}: the public non-static, non-final,
     * non-transient fields of each legacy class in the entry's chain, and the
     * wire fields of each {@link SerialEntry @SerialEntry} class in it.
     * @param tmpl Entry template.
     * @param e Entry to be checked for template matching.
     * @return true if Entry matches template.
     */
    public static boolean matches(Entry tmpl, Entry e) {
	if (!isAssignableFrom(tmpl.getClass(), e.getClass()))
	    return false;
	Object[] tvals = fieldValues(tmpl);
	Object[] evals = fieldValues(e);
	if (evals.length < tvals.length)
	    throw new IllegalArgumentException("type mismatch");
	for (int i = tvals.length; --i >= 0; ) {
	    Object val = tvals[i];
	    if (val != null && !equal(val, evals[i]))
		return false;
	}
	return true;
    }

    /**
     * Throws an <code>IllegalArgumentException</code> if any element of
     * the array is not an instance of a valid <code>Entry</code> class.
     * For legacy (non-{@link SerialEntry @SerialEntry}) classes, valid means:
     * the class is public, has a public no-arg constructor, and has no
     * primitive public non-static non-final fields.
     * For {@link SerialEntry @SerialEntry} classes, valid means: the class
     * is public and has a public {@code (GetEntryArg)} constructor.
     * <p>
     * If <code>nullOK</code> is <code>false</code>, and any element of the
     * array is <code>null</code>, a <code>NullPointerException</code>
     * is thrown.
     * @param attrs to be checked if valid Entry classes.
     * @param nullOK true if array can contain null elements.
     */
    public static void check(Entry[] attrs, boolean nullOK) {
	for (int i = attrs.length; --i >= 0; ) {
	    Entry e = attrs[i];
	    if (e == null ){
		if (nullOK) continue;
                throw new NullPointerException("null Entry not ok");
            }
	    Class c = e.getClass();
	    if (!Modifier.isPublic(c.getModifiers()))
		throw new IllegalArgumentException(
				entryMessage(c, " is not public"));
	    if (c.isAnnotationPresent(SerialEntry.class)) {
		// @SerialEntry classes use a (GetEntryArg) constructor instead
		// of a no-arg constructor.  Primitive fields are not permitted
		// in @SerialEntry either, but the field-scan below still applies.
		try {
		    Constructor ctor = c.getConstructor(GetEntryArg.class);
		    if (!Modifier.isPublic(ctor.getModifiers()))
			throw new IllegalArgumentException(entryMessage(c,
				" @SerialEntry (GetEntryArg) constructor is not public"));
		} catch (NoSuchMethodException ex) {
		    throw new IllegalArgumentException(entryMessage(c,
			    " is @SerialEntry but does not have a public (GetEntryArg) constructor"));
		}
		// For @SerialEntry, final fields are legitimate wire fields —
		// check only for primitives among ALL public non-static fields
		// (both final and non-final), excluding transient.
		Field[] fields = c.getFields();
		for (int j = fields.length; --j >= 0; ) {
		    int mods = fields[j].getModifiers();
		    if ((mods & (Modifier.STATIC | Modifier.TRANSIENT)) == 0
			    && fields[j].getType().isPrimitive())
			throw new IllegalArgumentException(
					entryMessage(c, " has a primitive field"));
		}
	    } else {
		try {
		    c.getConstructor(noArg);
		} catch (NoSuchMethodException ex) {
		    throw new IllegalArgumentException(entryMessage(c,
			    " does not have a public no-arg constructor"));
		}
		Field[] fields = c.getFields();
		for (int j = fields.length; --j >= 0; ) {
		    if ((fields[j].getModifiers() &
			 (Modifier.STATIC|Modifier.FINAL|Modifier.TRANSIENT)) == 0
			&&
			fields[j].getType().isPrimitive())
			throw new IllegalArgumentException(
					entryMessage(c, " has a primitive field"));
		}
	    }
	}
    }

    /** The text of an {@code IllegalArgumentException} from {@link #check}. */
    private static String entryMessage(Class<?> c, String problem) {
	return new StringBuilder("entry class ").append(c.getName())
		.append(problem).toString();
    }

    /** 
     * Throws a <code>SecurityException</code> if parameter <code>e</code>
     * is instanceof <code>ServiceControlled</code>.
     */
    private static void check(Entry e) {
	if (e instanceof ServiceControlled)
	    throw new SecurityException
               ("attempt to add or modify a ServiceControlled attribute set");
    }

    /**
     * Test if the set at the given <code>index</code> is equal to any
     * other set earlier in the <code>Entry[]</code> array parameter.
     */
    private static boolean isDup(Entry[] attrs, int index) {
	Entry set = attrs[index];
	for (int i = index; --i >= 0; ) {
	    if (equal(set, attrs[i]))
		return true;
	}
	return false;
    }

    /**
     * Return a new entry that, for each non-<code>null</code> field of
     * the parameter <code>mods</code>, has the same field value as
     * <code>mods</code>, else the same field value as the parameter 
     * <code>e</code>.
     * <p>
     * For {@link SerialEntry @SerialEntry} entries, the new instance is
     * constructed via a serialize/merge/deserialize round-trip using the
     * class's {@code serialize()} and {@code (GetEntryArg)} constructor.
     */
    private static Entry update(Entry e, Entry mods) {
	Class<?> cls = e.getClass();
	if (cls.isAnnotationPresent(SerialEntry.class)) {
	    return updateSerialEntry(cls, e, mods);
	}
	try {
	    Entry ec = (Entry)e.getClass().getDeclaredConstructor().newInstance();
	    Field[] mfields = getFields(mods);
	    Field[] efields = getFields(e, mods, mfields);
	    for (int i = efields.length; --i >= 0; ) {
		efields[i].set(ec, efields[i].get(e));
	    }
	    for (int i = mfields.length; --i >= 0; ) {
		Object val = mfields[i].get(mods);
		if (val != null)
		    efields[i].set(ec, val);
	    }
	    return ec;
	} catch (InstantiationException ex) {
	    throw new IllegalArgumentException(
				       "unexpected InstantiationException");
	} catch (IllegalAccessException ex) {
	    throw new IllegalArgumentException(
				       "unexpected IllegalAccessException");
	} catch (NoSuchMethodException ex) {
            throw new IllegalArgumentException(
				       "unexpected NoSuchMethodException");
        } catch (InvocationTargetException ex) {
            throw new IllegalArgumentException(
				       "unexpected IllegalArgumentException");
        } 
    }

    /**
     * Merges two {@link SerialEntry @SerialEntry} instances of the same class
     * by serializing both, applying non-null values from {@code mods} on top
     * of {@code base}, then constructing the result via the
     * {@code (GetEntryArg)} constructor.
     */
    private static Entry updateSerialEntry(Class<?> cls, Entry base, Entry mods) {
	try {
	    Map<String, Object> baseVals = chainWireValues(base);
	    Map<String, Object> modsVals = chainWireValues(mods);

	    // Merge: non-null values in mods override base values
	    for (Map.Entry<String, Object> entry : modsVals.entrySet()) {
		if (entry.getValue() != null)
		    baseVals.put(entry.getKey(), entry.getValue());
	    }

	    // Construct the merged entry
	    Constructor<?> ctor = cls.getConstructor(GetEntryArg.class);
	    return (Entry) ctor.newInstance(new SimpleSerialGetArg(baseVals));
	} catch (InvocationTargetException ex) {
	    Throwable cause = ex.getCause();
	    StringBuilder msg = new StringBuilder("Exception updating @SerialEntry ");
	    msg.append(cls.getName()).append(": ").append(cause);
	    throw new IllegalArgumentException(msg.toString(), cause);
	} catch (Exception ex) {
	    StringBuilder msg = new StringBuilder("Cannot update @SerialEntry ");
	    msg.append(cls.getName());
	    throw new IllegalArgumentException(msg.toString(), ex);
	}
    }

    /**
     * Returns the field values of an entry, in the order in which
     * {@link #equal(Entry, Entry)} and {@link #matches(Entry, Entry)} compare
     * them.
     * <p>
     * A chain of classes with no {@link SerialEntry @SerialEntry} class is a
     * legacy entry: its public non-static non-transient non-final fields (see
     * {@link #getFields(Entry)}).
     * <p>
     * Otherwise the chain is walked superclass first and each class
     * contributes its own fields, so that a template of a superclass lines up
     * with an entry of a subclass whichever kind each level is. A
     * {@code @SerialEntry} class contributes its wire fields: JGDMS-STD-005
     * has it declare its own in {@code entryForm()} and read their values in
     * {@code serialize()}, whatever the Java field visibility, so a record or
     * any class with private fields is compared on its values and not as "no
     * fields, always equal". A legacy class contributes the fields it
     * declares from {@link #getFields(Entry)}, alphabetically as for a legacy
     * entry. (A legacy subclass of a {@code @SerialEntry} class such as
     * {@code Location}, whose wire order is not alphabetical, would otherwise
     * not line up with a template of {@code Location}.)
     */
    private static Object[] fieldValues(Entry e) {
	List<Class<?>> chain = new ArrayList<Class<?>>();
	boolean wire = false;
	for (Class<?> c = e.getClass(); c != null && c != Object.class;
	     c = c.getSuperclass())
	{
	    chain.add(0, c);
	    wire |= c.isAnnotationPresent(SerialEntry.class);
	}
	if (!wire)
	    return publicFieldValues(e);
	Field[] pub = getFields(e);
	List<Object> vals = new ArrayList<Object>();
	try {
	    for (Class<?> level : chain) {
		if (level.isAnnotationPresent(SerialEntry.class)) {
		    EntryWireField[] wireFields = wireForm(level);
		    Map<String, Object> byName = wireValues(level, wireFields, e);
		    for (EntryWireField f : wireFields)
			vals.add(byName.get(f.getName()));
		} else {
		    for (Field f : pub) {
			if (f.getDeclaringClass() == level)
			    vals.add(f.get(e));
		    }
		}
	    }
	} catch (InvocationTargetException ex) {
	    StringBuilder msg = new StringBuilder("Exception reading @SerialEntry ");
	    msg.append(e.getClass().getName()).append(": ").append(ex.getCause());
	    throw new IllegalArgumentException(msg.toString(), ex.getCause());
	} catch (Exception ex) {
	    StringBuilder msg = new StringBuilder("Cannot read @SerialEntry ");
	    msg.append(e.getClass().getName());
	    throw new IllegalArgumentException(msg.toString(), ex);
	}
	return vals.toArray();
    }

    /** The values of the fields listed by {@link #getFields(Entry)}. */
    private static Object[] publicFieldValues(Entry e) {
	Field[] fields = getFields(e);
	Object[] vals = new Object[fields.length];
	try {
	    for (int i = 0; i < fields.length; i++)
		vals[i] = fields[i].get(e);
	} catch (IllegalAccessException ex) {
	    throw new IllegalArgumentException(
				       "unexpected IllegalAccessException");
	}
	return vals;
    }

    /** The wire values of every {@code @SerialEntry} class in the chain of {@code e}, by wire name. */
    private static Map<String, Object> chainWireValues(Entry e) throws Exception {
	Map<String, Object> all = new LinkedHashMap<String, Object>();
	for (Class<?> c = e.getClass(); c != null; c = c.getSuperclass()) {
	    if (c.isAnnotationPresent(SerialEntry.class))
		all.putAll(wireValues(c, wireForm(c), e));
	}
	return all;
    }

    /** The static {@code entryForm()} of a {@code @SerialEntry} class. */
    private static EntryWireField[] wireForm(Class<?> cls) throws Exception {
	return (EntryWireField[]) cls.getMethod("entryForm").invoke(null);
    }

    /**
     * Calls the static {@code serialize(PutEntryArg, T)} of the
     * {@code @SerialEntry} class {@code cls} on {@code e}, which may be an
     * instance of a subclass, and returns the values it put, by wire name.
     */
    private static Map<String, Object> wireValues(Class<?> cls,
	    EntryWireField[] wireFields, Entry e) throws Exception
    {
	SimpleSerialPutArg put = new SimpleSerialPutArg(wireFields);
	cls.getMethod("serialize", PutEntryArg.class, cls).invoke(null, put, e);
	return put.map;
    }

    /** 
     * Returns <code>true</code> if the two input objects are the same in
     * <code>MarshalledInstance</code> form, <code>false</code> otherwise.
     */
    private static boolean equal(Object o1, Object o2) {
	if (o1 == o2)
	    return true;
	if (o1 == null || o2 == null)
	    return false;
	Class c = o1.getClass();
	if (c == String.class ||
	    c == Integer.class ||
	    c == Boolean.class ||
	    c == Character.class ||
	    c == Long.class ||
	    c == Float.class ||
	    c == Double.class ||
	    c == Byte.class ||
	    c == Short.class)
	    return o1.equals(o2);
	try {
	    return new MarshalledInstance(o1).equals(new MarshalledInstance(o2));
	} catch (IOException ex) {
	    throw new IllegalArgumentException("unexpected IOException");
	}
    }

    /**
     * Tests if two classes are equal, using the class equivalence
     * semantics of the lookup service: same name.
     */
    private static boolean equal(Class c1, Class c2) {
	return c1.equals(c2) || c1.getName().equals(c2.getName());
    }

    /**
     * Tests if class <code>c1</code> is equal to, or a superclass of,
     * class <code>c2</code>, using the class equivalence semantics of
     * the lookup service: same name.
     */
    private static boolean isAssignableFrom(Class c1, Class c2) {
	if (c1.isAssignableFrom(c2))
	    return true;
	String n1 = c1.getName();
	for (Class sup = c2; sup != null; sup = sup.getSuperclass()) {
	    if (n1.equals(sup.getName()))
		return true;
	}
	return false;
    }

    /**
     * Returns the public non-static non-transient non-final fields of a
     * legacy entry, in super to subclass order, sorted alphabetically within
     * a given class. A {@link SerialEntry @SerialEntry} class in the chain
     * contributes its wire fields instead of its public fields, see
     * {@link #fieldValues(Entry)}.
     */
    private static Field[] getFields(Entry e) {
	final int SKIP_MODIFIERS =
		Modifier.STATIC | Modifier.FINAL | Modifier.TRANSIENT;
	Field[] fields = e.getClass().getFields();
	Arrays.sort(fields, comparator);
	int len = 0;
	for (int i = 0; i < fields.length; i++) {
	    if ((fields[i].getModifiers() & SKIP_MODIFIERS) == 0)
		fields[len++] = fields[i];
	}
	if (len < fields.length) {
	    Field[] nfields = new Field[len];
	    System.arraycopy(fields, 0, nfields, 0, len);
	    fields = nfields;
	}
	return fields;
    }

    /** Comparator for sorting fields. */
    private static class FieldComparator implements Comparator, Serializable {
        private static final long serialVersionUID = 1L;
	public FieldComparator() {}

	/**
	 * Sorts superclass fields before subclass fields, and sorts
	 * fields alphabetically within a given class.
	 */
	public int compare(Object o1, Object o2) {
	    Field f1 = (Field)o1;
	    Field f2 = (Field)o2;
	    if (f1 == f2)
		return 0;
	    if (f1.getDeclaringClass() == f2.getDeclaringClass())
		return f1.getName().compareTo(f2.getName());
	    if (f1.getDeclaringClass().isAssignableFrom(
						     f2.getDeclaringClass()))
		return -1;
	    return 1;
	}
    }

    /**
     * Returns the public fields of the parameter <code>e</code>.  If 
     * <code>e</code> and parameter <code>oe</code> have the same class,
     * then returns parameter <code>ofields</code>, otherwise ensures that
     * <code>e</code> has at least as many fields as does parameter
     * <code>ofields</code>.
     */
    private static Field[] getFields(Entry e, Entry oe, Field[] ofields) {
	if (e.getClass().equals(oe.getClass()))
	    return ofields;
	Field[] fields = getFields(e);
	if (fields.length < ofields.length)
	    throw new IllegalArgumentException("type mismatch");
	return fields;
    }

    /** Return a concatenation of the two arrays. */
    private static Entry[] concat(Entry[] attrs1, Entry[] attrs2) {
	Entry[] nattrs = new Entry[attrs1.length + attrs2.length];
	System.arraycopy(attrs1, 0, nattrs, 0, attrs1.length);
	System.arraycopy(attrs2, 0, nattrs, attrs1.length, attrs2.length);
	return nattrs;
    }

    /** Return a new array containing all but the given element. */
    private static Entry[] delete(Entry[] attrs, int i) {
	int len = attrs.length - 1;
	Entry[] nattrs = new Entry[len];
	System.arraycopy(attrs, 0, nattrs, 0, i);
	System.arraycopy(attrs, i + 1, nattrs, i, len - i);
	return nattrs;
    }

    /** 
     * Returns <code>true</code> if the <code>Entry</code> parameter
     * <code>e</code> is an element of the <code>Entry[]</code> array
     * parameter <code>eSet</code>; returns <code>false</code> otherwise.
     */
    private static boolean contains(Entry[] eSet, Entry e) {
	for(int i=0; i<eSet.length; i++) {
	    if(equal(eSet[i], e))
	       return true;
	}
	return false;
    }

    /** 
     * Returns <code>true</code> if the <code>Entry[]</code> array parameter 
     * <code>eSet1</code> contains the <code>Entry[]</code> array parameter 
     * <code>eSet2</code>; returns <code>false</code> otherwise. That is, 
     * this method determines if <code>eSet2</code> is a subset of
     * <code>eSet1</code>.
     */
    private static boolean contains(Entry[] eSet1, Entry[] eSet2) {
	int len1=0, len2=0;
	if(eSet1 != null)
	    len1 = eSet1.length;
	if(eSet2 != null)
	    len2 = eSet2.length;

	if(len1 < len2)
	    return false;
	for(int i=0; i<len2; i++) {
	    if(!contains(eSet1, eSet2[i]))
	       return false;
	}
	return true;
    }

    // ── Private helpers for @SerialEntry round-trip in update() ─────────────

    /**
     * Minimal {@link PutEntryArg} implementation used by
     * {@link #updateSerialEntry} to collect field values by wire name.
     */
    private static final class SimpleSerialPutArg extends PutEntryArg {
	final Map<String, Object> map;
	private boolean committed = false;

	SimpleSerialPutArg(EntryWireField[] wireFields) {
	    map = new LinkedHashMap<>(Math.max(wireFields.length * 4 / 3 + 1, 8));
	}

	@Override
	public void put(String name, Object value) throws IOException {
	    if (name == null) throw new NullPointerException("name must not be null");
	    if (committed) throw new IllegalStateException("writeArgs() already called");
	    map.put(name, value);
	}

	@Override
	public void writeArgs() throws IOException {
	    if (committed) throw new IllegalStateException("writeArgs() already called");
	    committed = true;
	}
    }

    /**
     * Minimal {@link GetEntryArg} implementation used by
     * {@link #updateSerialEntry} to pass merged field values to the
     * {@code (GetEntryArg)} constructor.
     */
    private static final class SimpleSerialGetArg extends GetEntryArg {
	private final Map<String, Object> values;

	SimpleSerialGetArg(Map<String, Object> values) {
	    this.values = values;
	}

	@Override
	@SuppressWarnings("unchecked")
	public <T> T get(String name, T defaultValue, Class<T> type) throws IOException {
	    if (name == null) throw new NullPointerException("name must not be null");
	    if (type == null) throw new NullPointerException("type must not be null");
	    if (!values.containsKey(name)) return defaultValue;
	    Object val = values.get(name);
	    if (val == null) return null;
	    if (!type.isInstance(val)) {
		StringBuilder msg = new StringBuilder("Field \"");
		msg.append(name).append("\": expected ").append(type.getName())
		   .append(" but was ").append(val.getClass().getName());
		InvalidObjectException ex = new InvalidObjectException(msg.toString());
		msg.setLength(0);
		msg.append("Cannot cast ").append(val.getClass().getName())
		   .append(" to ").append(type.getName());
		ex.initCause(new ClassCastException(msg.toString()));
		throw ex;
	    }
	    return type.cast(val);
	}

	@Override
	public boolean defaulted(String name) {
	    if (name == null) throw new NullPointerException("name must not be null");
	    return !values.containsKey(name);
	}
    }
}
