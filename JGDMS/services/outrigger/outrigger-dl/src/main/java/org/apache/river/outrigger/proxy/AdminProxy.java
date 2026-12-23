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
package org.apache.river.outrigger.proxy;

import java.io.IOException;
import java.io.InvalidObjectException;
import java.rmi.RemoteException;
import net.jini.core.constraint.MarshallingFormat;
import net.jini.core.discovery.LookupLocator;
import net.jini.core.entry.Entry;
import net.jini.core.transaction.Transaction;
import net.jini.core.transaction.TransactionException;
import net.jini.id.ReferentUuid;
import net.jini.id.ReferentUuids;
import net.jini.id.Uuid;
import net.jini.space.JavaSpace;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.PutArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;
import org.apache.river.admin.JavaSpaceAdmin;
import org.apache.river.admin.AdminIterator;

/**
 * <code>AdminProxy</code> objects are connected to particular
 * <code>OutriggerServerImpl</code>s to implement the
 * <code>JavaSpaceAdmin</code> interface for the server.
 *
 * @see JavaSpaceAdmin 
 */
@AtomicSerial
public abstract class AdminProxy implements JavaSpaceAdmin, ReferentUuid {

    /** Reference to the actual remote admin object. */
    final OutriggerAdmin          admin;

    /** The <code>Uuid</code> that identifies the space this proxy is for */
    final Uuid spaceUuid;

    /**
     * The marshalling format this space was born with (see
     * {@code SpaceProxy2#entryFormat}); templates built for the admin
     * {@code contents} iterator must marshal in this same single format,
     * uniform with every other entry/template for the space.
     * @serial
     */
    final MarshallingFormat entryFormat;

    public static SerialForm[] serialForm() {
        return new SerialForm[] {
            new SerialForm("admin", OutriggerAdmin.class),
            new SerialForm("spaceUuid", Uuid.class),
            new SerialForm("entryFormat", MarshallingFormat.class)
        };
    }

    public static void serialize(PutArg arg, AdminProxy o) throws IOException {
        arg.put("admin", o.admin);
        arg.put("spaceUuid", o.spaceUuid);
        arg.put("entryFormat", o.entryFormat);
        arg.writeArgs();
    }

    /**
     * Reads {@code admin} for the invariant check of a subclass. {@code GetArg} resolves a
     * name in the serial namespace of the class that calls it, so this read has to be made
     * in {@code AdminProxy}: made by a subclass it reads the subclass's own record, which our
     * writers never give this field but a peer can.
     */
    static OutriggerAdmin readAdmin(GetArg arg) throws IOException, ClassNotFoundException {
        return arg.get("admin", null, OutriggerAdmin.class);
    }

    private static final boolean DEBUG = false;

    /**
     * Create an <code>AdminProxy</code> for the given remote admin
     * objects.
     * @param admin reference to remote server for the space.
     * @param spaceUuid universal unique ID for the space.
     * @param entryFormat the marshalling format this space was born with.
     * @throws NullPointerException if <code>admin</code>,
     *         <code>spaceUuid</code> or <code>entryFormat</code> is
     *         <code>null</code>.
     */
    public AdminProxy(OutriggerAdmin admin, Uuid spaceUuid, MarshallingFormat entryFormat) {
	this(check(admin, spaceUuid, entryFormat), admin, spaceUuid, entryFormat);
    }

    AdminProxy(GetArg arg) throws IOException, ClassNotFoundException {
	this(serialCheck((OutriggerAdmin) arg.get("admin", null),
			(Uuid) arg.get("spaceUuid", null),
			resolveEntryFormat(arg)),
		(OutriggerAdmin) arg.get("admin", null),
		(Uuid) arg.get("spaceUuid", null),
		resolveEntryFormat(arg)
	);
    }

    /**
     * Sentinel distinguishing "the {@code entryFormat} field is absent from
     * this stream's persistent schema" from "the field is present and its
     * serialized value is {@code null}" -- {@link GetArg}'s type-checked
     * {@code get(name, val, type)} overload conflates both into the same
     * default-return path, so the untyped {@code get(name, Object)}
     * overload is used here with a private sentinel default instead, which
     * only substitutes on true absence.
     */
    private static final Object ENTRY_FORMAT_ABSENT = new Object();

    /**
     * Board-review fix (blocking): resolve the born {@link #entryFormat}
     * from a {@link GetArg} stream, treating an absent field (a proxy
     * serialized before this field existed, i.e. before DER support) as
     * implicit legacy {@link MarshallingFormat#JOSS} rather than rejecting
     * it (STD-006 sec.11.8 graceful degradation: an absent old-format
     * marker means implicit legacy JOSS, not a reject). A field that IS
     * present but whose serialized value is actually {@code null} is left
     * as {@code null} here -- that is corruption, and {@link #serialCheck}
     * (via {@link #check}) still rejects it.
     */
    private static MarshallingFormat resolveEntryFormat(GetArg arg)
	    throws IOException, ClassNotFoundException
    {
	Object raw = arg.get("entryFormat", ENTRY_FORMAT_ABSENT);
	if (raw == ENTRY_FORMAT_ABSENT) return MarshallingFormat.JOSS;
	if (raw == null || raw instanceof MarshallingFormat) return (MarshallingFormat) raw;
	throw new InvalidObjectException(new StringBuilder("entryFormat field is a ").append(raw.getClass().getName())
	        .append(", not assignable to MarshallingFormat").toString());
    }

    private AdminProxy(boolean check, OutriggerAdmin admin, Uuid spaceUuid, MarshallingFormat entryFormat){
	this.admin = admin;
	this.spaceUuid = spaceUuid;
	this.entryFormat = entryFormat;
    }

    private static boolean serialCheck(OutriggerAdmin admin, Uuid spaceUuid, MarshallingFormat entryFormat)
	    throws InvalidObjectException{
	try {
	    return check(admin, spaceUuid, entryFormat);
	} catch (NullPointerException ex){
	    InvalidObjectException e = new InvalidObjectException("Invariants not satisfied");
	    e.initCause(ex);
	    throw e;
	}
    }

    private static boolean check(OutriggerAdmin admin, Uuid spaceUuid, MarshallingFormat entryFormat){
	if (admin == null)
	    throw new NullPointerException("admin must be non-null");
	if (spaceUuid == null)
	    throw new NullPointerException("spaceUuid must be non-null");
	if (entryFormat == null)
	    throw new NullPointerException("entryFormat must be non-null");
	return true;
    }

    // inherit doc comment
    public JavaSpace space() throws RemoteException {
	return admin.space();
    }

    // inherit doc comment
    public AdminIterator contents(Entry tmpl, Transaction tr)
	throws TransactionException, RemoteException
    {
	return contents(tmpl, tr, USE_DEFAULT);
    }

    // inherit doc comment
    public AdminIterator contents(Entry tmpl, Transaction tr, int fetchSize)
	throws TransactionException, RemoteException
    {
	return new IteratorProxy(
            admin.contents(SpaceProxy2.repFor(tmpl, entryFormat), tr), admin, fetchSize);
    }

    // inherit doc comment
    public void destroy() throws RemoteException {
	admin.destroy();
    }

    //              JoinAdmin
    // --------------------------------------------------
    // inherit doc comment
    public Entry[] getLookupAttributes() throws RemoteException {
	return admin.getLookupAttributes();
    }

    // inherit doc comment
    public void addLookupAttributes(Entry[] attrSets) 
	throws RemoteException 
    {
	admin.addLookupAttributes(attrSets);
    }

    // inherit doc comment
    public void modifyLookupAttributes(Entry[] attrSetTemplates, 
				       Entry[] attrSets)
	throws RemoteException
    {
	admin.modifyLookupAttributes(attrSetTemplates, attrSets);
    }

    // inherit doc comment
    public String[] getLookupGroups() throws RemoteException {
	return admin.getLookupGroups();
    }

    // inherit doc comment
    public void addLookupGroups(String[] groups) throws RemoteException {
	admin.addLookupGroups(groups);
    }
    
    // inherit doc comment
    public void removeLookupGroups(String[] groups) 
	throws RemoteException 
    {
	admin.removeLookupGroups(groups);
    }

    // inherit doc comment
    public void setLookupGroups(String[] groups) throws RemoteException {
	admin.setLookupGroups(groups);
    }

    // inherit doc comment
    public LookupLocator[] getLookupLocators() throws RemoteException {
	return admin.getLookupLocators();
    }

    // inherit doc comment
    public void addLookupLocators(LookupLocator[] locators) 
	throws RemoteException
    {
	admin.addLookupLocators(locators);
    }

    // inherit doc comment
    public void removeLookupLocators(LookupLocator[] locators) 
	throws RemoteException
    {
	admin.removeLookupLocators(locators);
    }

    // inherit doc comment
    public void setLookupLocators(LookupLocator[] locators) 
	throws RemoteException
    {
	admin.setLookupLocators(locators);
    }

    public String toString() {
	return new StringBuilder().append(getClass().getName()).append(" for ").append(spaceUuid).append(" (through ")
	        .append(admin).append(")").toString();
    }

    public boolean equals(Object other) {
	return ReferentUuids.compare(this, other);
    }

    public int hashCode() {
	return spaceUuid.hashCode();
    }

    public Uuid getReferentUuid() {
	return spaceUuid;
    }
}
