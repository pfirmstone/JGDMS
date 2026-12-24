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
package org.apache.river.outrigger;

import java.util.HashMap;
import java.util.Hashtable;
import java.util.Iterator;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

import net.jini.core.entry.UnusableEntryException;
import net.jini.core.transaction.CannotJoinException;
import net.jini.core.transaction.server.TransactionConstants;
import net.jini.id.Uuid;
import org.apache.river.outrigger.proxy.EntryRep;

/**
 * <code>EntryHolder</code>s hold all the entries of a exact given
 * class. <code>OutriggerServerImpl</code> has one
 * <code>EntryHolder</code> for each entry class it knows about. A
 * simple implementation is used that simply stores the entries in a
 * list.
 *
 * @author Sun Microsystems, Inc.
 */
class EntryHolder implements TransactionConstants {
    /** The list that holds the handles */
//    private final FastList<EntryHandle> contents = new FastList<EntryHandle>();
    
    private final Queue<EntryHandle> content = new ConcurrentLinkedQueue<EntryHandle>();

    /**
     * Per-field hash-bucket index over {@link #content}, used to pick the
     * most-selective constrained field for a template query instead of scanning
     * the whole queue.  Kept in step with {@code content} in {@link #add} and
     * {@link #remove}.  A pure candidate filter -- {@link EntryRep#matches} below
     * remains the arbiter of a match.
     */
    private final EntryFieldIndex index = new EntryFieldIndex();

    /**
     * The map of cookies to handles, shared with the
     * <code>EntryHolderSet</code> and every other
     * <code>EntryHolder</code>.  
     */
    private final ConcurrentMap<Uuid, EntryHandle> idMap;

    /** The server we are working for */
    private final OutriggerServerImpl space;

    /** Logger for logging information about entry matching */
    private static final Logger matchingLogger = 
	Logger.getLogger(OutriggerServerImpl.matchingLoggerName);

    /** Logger for logging information about iterators */
    private static final Logger iteratorLogger =
	Logger.getLogger(OutriggerServerImpl.iteratorLoggerName);

    /**
     * Create a new <code>EntryHolder</code> with the shared
     * <code>idMap</code>, and which will hold classes of the given
     * <code>className</code>.  The <code>idMap</code> is shared with
     * <code>EntryHolderSet</code> so that there is one table that can
     * map ID to <code>EntryRep</code>
     */
    EntryHolder(OutriggerServerImpl space, ConcurrentMap<Uuid,EntryHandle> idMap) {
	this.space = space;
	this.idMap = idMap;
    }
    
    EntryHandle newEntryHandle(EntryRep rep, TransactableMgr mgr){
        return new EntryHandle(rep, mgr, this, content);
    }

    /**
     * Return an <code>EntryHandle</code> object that matches the given
     * template, or <code>null</code> if none does. Optionally
     * removes (perhaps provisionally) the found entry.
     *
     * @param tmpl	The template to match against
     * @param txn       If non-null the transaction (represented as
     *                  a <code>TransactableMgr</code> to perform
     *                  the operation under. May be <code>null</code>
     *                  if the operation is not to be done under
     *                  a transaction.
     * @param takeIt	<code>true</code> if <code>hasMatch</code> should
     *			remove the matching entry.
     * @param conflictSet If non-null the <code>TransactableMgr</code>
     *                  objects of any transactions that prevent 
     *                  a non-null value from being retured will
     *                  be added to <code>conflictSet</code>. May
     *                  be <code>null</code> in which case
     *                  conflicting transaction will not be recorded.
     *                  This method assumes that any concurrent access
     *                  is being arbitrated by the set or by the caller.
     * @param lockedEntrySet If non-null the ID of any entries that
     *                  can't be retured because of conflicting
     *                  transaction will be added to
     *                  <code>lockedEntrySet</code>. May be
     *                  <code>null</code> in which case unavailable
     *                  entries will not be recorded.  This method 
     *                  assumes that any concurrent access is being
     *                  arbitrated by the set or by the caller.
     * @param provisionallyRemovedEntrySet If the entry can not be
     *              read/taken because it has been provisionally
     *              removed then its handle will be placed in the
     *              passed <code>WeakHashMap</code> as a key (with
     *              null as the value).  May be <code>null</code> in
     *              which case provisionally removed entries will not
     *              be recorded. This method assumes that any
     *              concurrent access is being arbitrated by the set
     *              or by the caller.
     * @throws CannotJoinException if a match is found and
     *         the operation is to be performed under a transaction,
     *         but the transaction is no longer active.
     * @see #attemptCapture 
     */
    EntryHandle hasMatch(EntryRep tmpl, TransactableMgr txn, boolean takeIt,
            Set conflictSet, Set lockedEntrySet,
            Set provisionallyRemovedEntrySet)
            throws CannotJoinException {
        return hasMatch(tmpl, txn, takeIt, conflictSet, lockedEntrySet,
                provisionallyRemovedEntrySet, FilterSet.EMPTY);
    }

    /**
     * As {@link #hasMatch(EntryRep, TransactableMgr, boolean, Set, Set, Set)},
     * but additionally gating each byte-matched candidate on the query's
     * server-side CEL {@code filters} (SOW Part&nbsp;B, unit&nbsp;B3, site&nbsp;A).
     * The filter runs without the candidate's lock, only on an entry this
     * operation can see, and a candidate is captured only if it passed and is
     * still available (see {@code confirmAvailabilityWithTxn}); {@code tmpl}'s
     * own {@code entrySchemaDigest} is the byte-matched template digest passed
     * to the evaluation core.
     * {@code FilterSet.EMPTY} is a no-op (unfiltered scan unchanged).
     */
    EntryHandle hasMatch(EntryRep tmpl, TransactableMgr txn, boolean takeIt,
            Set conflictSet, Set lockedEntrySet,
            Set provisionallyRemovedEntrySet, FilterSet filters)
            throws CannotJoinException {
        matchingLogger.entering("EntryHolder", "hasMatch");
        final byte[] matchedTemplateDigest =
                (filters == null || filters.isEmpty()) ? null : tmpl.entrySchemaDigest();
        DescCache descs = null;
        long startTime = 0;

        /*
         * Use the per-field index to narrow the scan. earlyAbort means a
         * constrained field hashed to an empty bucket, so nothing can match.
         * A null candidate set means the template constrained no indexable
         * field (a pure wildcard) -- fall back to scanning all of content.
         * Otherwise we only scan the most-selective field's bucket; the
         * quick-reject and full matches() below still confirm every candidate.
         */
        final EntryFieldIndex.CandidateSet cs = index.candidates(tmpl);
        if (cs.earlyAbort)
            return null;
        final Iterable<EntryHandle> candidates =
            (cs.candidates != null) ? cs.candidates : content;

        for (EntryHandle handle : candidates) {

            final EntryRep rep = handle.rep();

            if (startTime == 0) {
                // First time through
                descs = new DescCache(tmpl, rep.classFor(), rep.numFields());
                startTime = System.currentTimeMillis();
            }

            if (handle.removed())
                continue;

            // Quick reject -- see the if handle mask is incompatible. The
            // descriptor is the one for THIS candidate's field count, the count
            // its hash was packed with.
            final EntryHandleTmplDesc desc = descs.forCount(rep.numFields());
            if ((handle.hash() & desc.mask) != desc.hash)
                continue;

            if (!tmpl.matches(rep))
                continue;

            final Capture capture = confirmAvailabilityWithTxn(rep, handle,
                    txn, takeIt, startTime, conflictSet, lockedEntrySet,
                    provisionallyRemovedEntrySet, filters, matchedTemplateDigest);

            if (capture == Capture.CAPTURED)
                return handle;
        }

        return null;
    }

    /**
     * Quick-reject descriptors of one template for the entries of one scan, computed per
     * candidate field count and cached by that count.
     * <p>
     * A handle's hash packs its fields {@code 64 / numFields} bits apart, using the
     * handle's own field count, so the descriptor that is compared with it must use that
     * same count. All reps filed under one class are assumed to have one field count, but
     * the class identity of a rep is client-supplied and not bound to its body (board
     * review 2026-11-20, F1), so a holder can hold more than one. A descriptor built for
     * the first candidate's count rejects true matches among candidates of another count:
     * a loud failure turned into a silent miss. A consistent holder computes the
     * descriptor once and pays one integer comparison per candidate.
     */
    private final class DescCache {
	private final EntryRep tmpl;
	private final String className;
	private final int firstCount;
	private final EntryHandleTmplDesc firstDesc;
	/** Descriptors for the other counts seen; guarded by this. */
	private Map<Integer, EntryHandleTmplDesc> others;

	DescCache(EntryRep tmpl, String className, int firstCount) {
	    this.tmpl = tmpl;
	    this.className = className;
	    this.firstCount = firstCount;
	    this.firstDesc = EntryHandle.descFor(tmpl, firstCount);
	}

	EntryHandleTmplDesc forCount(int numFields) {
	    return (numFields == firstCount) ? firstDesc : other(numFields);
	}

	private synchronized EntryHandleTmplDesc other(int numFields) {
	    if (others == null) others = new HashMap<Integer, EntryHandleTmplDesc>();
	    EntryHandleTmplDesc desc = others.get(Integer.valueOf(numFields));
	    if (desc == null) {
		desc = EntryHandle.descFor(tmpl, numFields);
		others.put(Integer.valueOf(numFields), desc);
		noteMixedFieldCounts(className, firstCount, numFields);
	    }
	    return desc;
	}
    }

    /** Scans that met a second field count among the entries of one holder. */
    private static final AtomicLong MIXED_FIELD_COUNT_SCANS = new AtomicLong();

    /** Set once this holder has logged that it holds more than one field count. */
    private final AtomicBoolean mixedFieldCountsLogged = new AtomicBoolean();

    /**
     * @return the number of scans, in every holder of this VM, that met a second field
     *         count among the entries of one holder. Always zero unless an entry's
     *         class identity was forged.
     */
    static long mixedFieldCountScans() {
	return MIXED_FIELD_COUNT_SCANS.get();
    }

    /**
     * A second field count in one holder is direct evidence that a rep's class identity
     * does not describe its body. The scans now answer correctly, so this is the only
     * place the evidence stays visible: count it, and log it once per holder.
     */
    private void noteMixedFieldCounts(String className, int first, int other) {
	MIXED_FIELD_COUNT_SCANS.incrementAndGet();
	if (mixedFieldCountsLogged.compareAndSet(false, true)) {
	    matchingLogger.log(Level.WARNING, new StringBuilder("EntryHolder for ")
		.append(className).append(" holds entries with different field counts (")
		.append(first).append(" and ").append(other)
		.append("): the class identity of at least one entry does not describe its body")
		.toString());
	}
    }

    /**
     * Debug method:  Dump out the state of this holder, printing out
     * the name of the dump first.
     */
    void dump(String name) {
	try {
	    System.out.println(name);
	    for (EntryHandle handle : content)
	    {
		EntryRep rep = handle.rep();
		System.out.println(new StringBuilder("    ").append(rep)
		    .append(", ").append(rep.entry()).toString());
	    }
	} catch (UnusableEntryException e) {
	    e.printStackTrace();
	}
    }

    /**
     * Atomically check to see if the passed entry can be read/taken by
     * the specified operation using the specified transaction and if
     * it can read/take it and return <code>CAPTURED</code>, otherwise
     * say why not. If the entry is removed. Note,
     * if the entry is removed, removal is logged.
     * @param handle The <code>EntryHandle</code> of the entry
     *              the caller wants to read/take.
     * @param txn   If non-null the transaction to perform
     *              this operation under. Note, if non-null and 
     *              <code>txn</code> is not active <code>UNAVAILABLE</code>
     *              will be returned.
     * @param takeIt <code>true</code> if the caller is trying
     *              take the passed entry, <code>false</code>
     *              otherwise.
     * @param conflictSet If non-null and the entry can not be
     *              read/taken because of transaction conflicts the
     *              conflicting transaction(s) will be added to this set.
     *              This method assumes that any concurrent access is
     *              being arbitrated by the set or by the caller.
     * @param lockedEntrySet If the entry can not be read/taken
     *              because of a transaction conflict, the ID of the
     *              entry will be added to this set. This method
     *              assumes that any concurrent access is being arbitrated
     *              by the set or by the caller.
     * @param provisionallyRemovedEntrySet If the entry can not be
     *              read/taken because it has been provisionally
     *              removed then its handle will be placed in the
     *              passed <code>WeakHashMap</code> as a key (with
     *              null as the value).  May be <code>null</code> in
     *              which case provisionally removed entries will not
     *              be recorded. This method assumes that any
     *              concurrent access is being arbitrated by the set
     *              or by the caller.
     * @param now an estimate of the current time in milliseconds
     *            since the beginning of the epoch.
     * @return <code>CAPTURED</code> if the entry was read/taken,
     *         <code>REJECTED</code> if a filter rejected it and
     *         <code>UNAVAILABLE</code> otherwise.
     * @throws NullPointerException if entry is <code>null</code>.
     */
    Capture attemptCapture(EntryHandle handle, TransactableMgr txn,
	boolean takeIt, Set conflictSet, Set lockedEntrySet,
        Set provisionallyRemovedEntrySet, long now)
    {
	return attemptCapture(handle, txn, takeIt, conflictSet, lockedEntrySet,
		provisionallyRemovedEntrySet, now, FilterSet.EMPTY, null);
    }

    /**
     * As {@link #attemptCapture(EntryHandle, TransactableMgr, boolean, Set, Set,
     * Set, long)}, but additionally gating capture on the query's server-side CEL
     * {@code filters} (SOW Part&nbsp;B, unit&nbsp;B3). This is the blocking-capture
     * entry (a {@code QueryWatcher} that woke on a later transition) into the very
     * same confirm window the immediate scan uses, so a blocked filtered
     * read/take is filtered by the identical INV-2 insertion point.
     * {@code FilterSet.EMPTY} is a no-op.
     */
    Capture attemptCapture(EntryHandle handle, TransactableMgr txn,
	boolean takeIt, Set conflictSet, Set lockedEntrySet,
        Set provisionallyRemovedEntrySet, long now,
	FilterSet filters, byte[] matchedTemplateDigest)
    {
	try {
	    return confirmAvailabilityWithTxn(handle.rep(), handle,
		txn, takeIt, now, conflictSet, lockedEntrySet,
		provisionallyRemovedEntrySet, filters, matchedTemplateDigest);
	} catch (CannotJoinException e) {
	    return Capture.UNAVAILABLE;
	}
    }

    /* Now that we know we have a match, make sure that the the
     * item in question is still in the space and hasn't been
     * subject to other transactional-interference...
     */
    private Capture confirmAvailabilityWithTxn(EntryRep rep,
	      EntryHandle handle, TransactableMgr txnMgr, boolean takeIt,
	      long time, Set conflictSet, Set<Uuid> lockedEntrySet,
	      Set<EntryHandle> provisionallyRemovedEntrySet)
	throws CannotJoinException
    {
	return confirmAvailabilityWithTxn(rep, handle, txnMgr, takeIt, time,
		conflictSet, lockedEntrySet, provisionallyRemovedEntrySet,
		FilterSet.EMPTY, null);
    }

    /**
     * As {@link #confirmAvailabilityWithTxn(EntryRep, EntryHandle,
     * TransactableMgr, boolean, long, Set, Set, Set)}, but additionally gating
     * capture on a server-side CEL {@code filters} predicate (SOW Part&nbsp;B,
     * unit&nbsp;B3). {@code FilterSet.EMPTY} is a no-op.
     * {@code matchedTemplateDigest} is the applicability digest of the template
     * the candidate byte-matched, or {@code null} if the caller does not know it
     * (single-template ops resolve correctly either way).
     * <p>
     * A client's filter is evaluated without the handle's lock, so a costly
     * filter does not delay other operations on the entry. An entry's content
     * does not change, so a verdict stays good; whether the operation may see or
     * capture the entry does change, so that is checked again, under the lock,
     * before capture. Two rules hold: the filter never runs on an entry the
     * operation cannot see (INV-1), and no entry is captured that has not passed
     * it (INV-2). A rejected entry is not recorded as a conflict even if a
     * transaction has locked it meanwhile: it can never satisfy this query.
     * <p>
     * The transaction <em>is</em> held active across the evaluation, so it
     * cannot complete while an operation under it is running.
     */
    private Capture confirmAvailabilityWithTxn(EntryRep rep,
	      EntryHandle handle, TransactableMgr txnMgr, boolean takeIt,
	      long time, Set conflictSet, Set<Uuid> lockedEntrySet,
	      Set<EntryHandle> provisionallyRemovedEntrySet,
	      FilterSet filters, byte[] matchedTemplateDigest)
	throws CannotJoinException
    {
	// Now that we know we have a match, make sure that the the
	// item in question is still in the space and hasn't been
	// subject to other transactional-interference...

	// Lock the txn first (since that what everybody else does that)
	// to ensure that the locking always happens in A cannonical
	// order. We lock the transaction (txn) object to ensure that the
	// transaction hasn't been altered behind our backs. Other, cheaper
	// actions with the space (write, etc.) are handled nicely in 
	// OutriggerServerImpl. But, this one (reading/taking) was expensive
	// enough that we wanted to do it here, where the window is
	// smallest.
	// Bug 4394263...
	
	final Txn txn = (Txn)txnMgr;
	try {
	    if (txn != null) 
		txn.ensureActive();

	    // passed: the operation is unfiltered, or this entry passed.
	    boolean passed = filters == null || filters.isEmpty();
	    if (!passed && maySee(rep, handle, txn, takeIt, time)) {
		if (!FilterEval.matches(filters, rep, matchedTemplateDigest))
		    return Capture.REJECTED;
		passed = true;
	    }

	    Capture capture = confirmAvailability(rep, handle, txn, takeIt,
		time, conflictSet, lockedEntrySet,
		provisionallyRemovedEntrySet, passed);
	    if (capture == Capture.NEEDS_VERDICT) {
		/* The entry became available after the first look, and the
		 * locked check has just found that this operation may see it
		 * (INV-1). Evaluating on that finding, rather than looking
		 * again, bounds this at one evaluation and two locked checks.
		 */
		if (!FilterEval.matches(filters, rep, matchedTemplateDigest))
		    return Capture.REJECTED;
		capture = confirmAvailability(rep, handle, txn, takeIt, time,
		    conflictSet, lockedEntrySet,
		    provisionallyRemovedEntrySet, true);
	    }
	    return capture;
	} finally {
	    if (txn != null)
		txn.allowStateChange();
	}
    }

    /**
     * The first look at a filtered candidate: may this operation see the entry
     * now? Takes the handle's lock only if the entry is not visible to everyone.
     * It changes nothing and records no conflict; the locked check does that.
     * It does not call {@code isExpired}, which removes the entry.
     */
    private static boolean maySee(EntryRep rep, EntryHandle handle,
	TransactableMgr txn, boolean takeIt, long time)
    {
	if (rep.getExpiration() <= time)
	    return false;
	if (handle.visibleToAll())
	    return true;
	synchronized (handle) {
	    return !handle.removed() && !handle.isProvisionallyRemoved()
		&& handle.canPerform(txn,
		       takeIt ? TransactableMgr.TAKE : TransactableMgr.READ);
	}
    }

    /** What became of a candidate. */
    enum Capture {
	/** Read or taken. */
	CAPTURED,
	/** Gone, expired, or held by a conflicting transaction. */
	UNAVAILABLE,
	/**
	 * Available, but the filter has not passed it, so left alone. Only
	 * <code>confirmAvailability</code> answers this.
	 */
	NEEDS_VERDICT,
	/** The filter rejected it, so it can never satisfy this query. */
	REJECTED
    }

    /**
     * With the EntryRep <code>rep</code> passed in, verify that the
     * entry hasn't been taken by someone else, hasn't expired, etc.
     * Also, verify that the entry is really (legally) visible to this
     * transaction at this time. If this is a <code>take</code>, it it
     * is removed or provisionally removed. If this operation is under
     * a transaction, the entry is locked appropriately. An available entry
     * is captured only if <code>mayCapture</code> is <code>true</code>: the
     * operation is unfiltered, or the entry passed its filter.
     */
    // @see grab -- a helper routine
    Capture
	confirmAvailability(EntryRep rep, EntryHandle handle,
	      TransactableMgr txn, boolean takeIt, long time,
	      Set conflictSet, Set<Uuid> lockedEntrySet,
	      Set<EntryHandle> provisionallyRemovedEntrySet,
	      boolean mayCapture)
    {
	synchronized (handle) {
            if (handle.removed()) return Capture.UNAVAILABLE;
	    // get rid of stale entries
	    if (isExpired(time, handle))
		return Capture.UNAVAILABLE;
		
	    if (handle.isProvisionallyRemoved()) {
		if (provisionallyRemovedEntrySet != null)
		    provisionallyRemovedEntrySet.add(handle);
		return Capture.UNAVAILABLE;
	    }

	    int op = (takeIt ? TransactableMgr.TAKE : TransactableMgr.READ);
	    if (!handle.canPerform(txn, op)) {
		// Before deciding this is a conflict, we have to
		// make sure we are not conflicting with ourselves.
		if (handle.onlyMgr(txn))
		    // We are just conflicting with ourselves, this entry
		    // must have been taken by this txn already ... oh well
		    return Capture.UNAVAILABLE;
	       
		// Must be a real conflict, log if we were told too
		if (matchingLogger.isLoggable(Level.FINER)) {
		    matchingLogger.log(Level.FINER, "match, but can''t perform {0}; handle.knownMgr(txn) == {1}",
			new Object[] {Integer.valueOf(op), 
				      Boolean.valueOf(handle.knownMgr(txn))});
		}

		if (conflictSet != null) {
		    handle.addTxns(conflictSet);
		} 

		if (lockedEntrySet != null) {
		    lockedEntrySet.add(rep.id());
		}

		return Capture.UNAVAILABLE;
	    }

	    // INV-2: nothing is captured, so there is nothing to undo, unless
	    // the filter has passed this entry.
	    if (!mayCapture)
		return Capture.NEEDS_VERDICT;

	    if (grab(handle, txn, op, takeIt, false))
		return Capture.CAPTURED;
	    else
		throw
		    new AssertionError("entry became non-available while locked");
	}
    }

    /**
     * Given an entry that we want to return as the result of a query
     * and we have confirmed we can return it, make the results of the
     * query visible to the rest of the service. We must either [a]
     * remove it from the holder (if the operation is a take under the
     * same transaction the entry was written under), [b] mark it as
     * provisionally removed pending commiting the operation to disk
     * (if the operation is a take without a transaction), [c]
     * lock it under the transaction passed into this method (if the
     * operation is a read or take under a transaction), or [d] do
     * nothing (read not under a transaction) as appropriate. 
     * <p>
     * Also used during log recovery to recover takes.
     *
     * @param handle The handle attached to the particular EntryRep
     * @param txn The Txn object
     * @param op TAKE or READ (as a TransactableMgr constant)
     * @param takeIt Is this a TAKE (or is it [false] a READ)
     * @param recovery <code>true</code> if being called as
     *        part of store recovery.
     * @return <code>true</code> if the entry could be grabbed.
     * @throws NullPointerException if <code>handle</code> is
     *         <code>null</code>.  
     */
    private boolean grab(EntryHandle handle, TransactableMgr txn, int op,
			 boolean takeIt, boolean recovery)
    {
	assert op==(takeIt?TransactableMgr.TAKE:TransactableMgr.READ);
	assert !recovery || takeIt;

	/*
	 * If this manager (txn) is known to the handle, then txn
	 * is a transaction which can operate directly on the
	 * existing handle.  If so, then we can operate on it
	 * directly.  Note that if txn is null and the handle is
	 * not managed, then txn is "known" in this sense.
	 *
	 * Else, this operation is new relative to the
	 * known transactions (possibly null) and txn.  
	 */

	if (handle.knownMgr(txn)) {    // added or read in this txn if taking
	    // take it if we have to (otherwise it must be a read
	    // there is no house keeping to be done since must already
	    // be read locked)

	    if (takeIt) {
		// is this an entry that was written under this
		// transaction or another?

		if (handle.managed()) {
		    // It is locked by a transaction and it must
		    // be the one this take is under.

		    if (!handle.promoteToTakeIfNeeded()) {
			// this transaction wrote the entry (note txn
			// must be non-null, otherwise either
			// handle.managed or handle.knownMgr(txn)
			// would have returned null), just need to try
			// and remove it
			assert txn != null;
			
			// It is ok to call remove before committing this
			// op to disk since a crash will cause the original
			// write to be undone and the entry will still 
			// end up being removed.
			if (!remove(handle, recovery))
			    // Someone got to it first
			    return false;
		    }

		    // Otherwise it was read locked (now take
		    // locked and needs to still be semi-visible
		    // to ifExists queries outside of the
		    // transaction, leave it in place with its new
		    // lock type (aka "state")

		} else {
		    // Nether the entry nor this take are under a
		    // transaction (txn must be null because the
		    // that is the only way knownMgr return true, and
		    // managed() false)
		    assert txn == null;
                    synchronized (handle){
                        if (handle.removed() || handle.isProvisionallyRemoved())
                            // Someone got to it first
                            return false;
                        handle.provisionallyRemove();
                    }
		}
	    }
	} else {
	    if (txn != null) {
		// We need to add this txn to this handle and
		// add this handle to this txn.
		handle.add(txn, op, this); // add manager to handle's list
		txn.add(handle);	    // add handle to mgr's list
	    }
	}
	return true;
    }

    /**
     * Recover a logged take.
     * @param handle The <code>EntryHandle</code> of the entry who's
     *               take is being logged.
     * @param txn    If non-null the transaction the take was performed
     *               under.
     * @throws NullPointerException if <code>handle</code> is 
     *         <code>null</code>.
     */
    void recoverTake(EntryHandle handle, Txn txn) {
	if (!grab(handle, txn, TransactableMgr.TAKE, true, true))
	    throw 
		new AssertionError("match not found while recovering take");
    }


    /**
     * Return <code>true</code> if the entry held by the given
     * <code>handle</code> has expired by the time in <code>now</code>.
     */
    private boolean isExpired(long now, EntryHandle handle) {
	/* Some callers already own the lock on handle when
	 * they call us, but the general feeling is that
	 * re-synchronizing is not costly and it is important
	 * to only call remove if we own the lock.
	 */
	synchronized (handle) {
	    final EntryRep rep = handle.rep();
	    synchronized (rep) {
		if (rep.getExpiration() > now) {
		    // Not expired
		    return false;
		}

		/* Expired, set expiration to before the beginning of
		 * time so renew() (which does not lock on the handle,
		 * but the rep...) can't renew the lease once we leave
		 * this block, even it already has a ref to the
		 * rep. Everyone else locks on the handle so
		 * and makes sure the handle has not been removed
		 * before doing anything important.
		 */
		rep.setExpiration(Long.MIN_VALUE);
	    }

	    // If we are here the lease must have expired
	    if (matchingLogger.isLoggable(Level.FINER)) {
		matchingLogger.log(Level.FINER, "expired {0} at {1} (now {2})",
		    new Object[] {rep.id(), 
				  Long.valueOf(rep.getExpiration()),
				  Long.valueOf(now)});
	    }

	    if (!handle.isProvisionallyRemoved() && remove(handle, false)) {
		/* If we got to do the remove, schedule
		 * logging of the removal, otherwise
		 * someone else already did it, or will do it
		 */
		space.scheduleCancelOp(rep.id());
	    }

	    return true;
	}
    }
    
    /**
     * Get the head of the contents list
     * @return The head of the contents list, if it exists.
     * null if the list is empty.
     */
    private EntryHandle getContentsHead(){
        return content.peek();
    }
    
    /**
     * Add new new entry to the holder. Assumes the lock
     * on the handle is held if there is a possibility
     * of concurrent access.
     * @param handle The <code>EntryHandle</code> for the
     *               entry being added.
     * @param txn If the add is being done under a 
     *            transaction the <code>TransactableMgr</code> for
     *            that transaction.
     * @throws NullPointerException if <code>handle</code> is 
     *         <code>null</code>.
     */
    void add(EntryHandle handle, TransactableMgr txn) {
	final EntryRep rep = handle.rep();

	/* Make sure info duplicated across all the handles in this
	 * holder is shared.
	 *
	 * We make the head call before calling txn.add because
	 * it seems like better hygiene to fix reps state before
	 * exposing it to others (even though shareWith will
	 * not change handle's state materially).  
	 */
	final EntryHandle head = getContentsHead();
	if (head != null && head != handle) rep.shareWith(head.rep());
        synchronized (handle){ //typically synchronized externally anyway.
            if (txn != null) txn.add(handle);
            content.add(handle);
            index.insert(handle);
            EntryHandle existed = idMap.putIfAbsent(rep.getCookie(), handle);
            if (existed != null) throw new IllegalStateException("An EntryHandle with that Cookie already exists in idMap");
        }
    }

    /**
     * Return an array of the class names of the super classes of the
     * entries in this holder, or <code>null</code> if the holder is
     * empty.
     */
    String[] supertypes() {
	final EntryHandle head = getContentsHead();
	if (head == null)
	    return null;
	return head.rep().superclasses();
    }

    /**
     * Return an enumerator over the contents of this space that are visible
     * from the given mgr.
     */
    RepEnum contents(TransactableMgr mgr) {
	return new SimpleRepEnum(mgr);
    }

    /**
     * The class that implements <code>RepEnum</code> for this class.
     */
    private class SimpleRepEnum implements RepEnum {
        private final Iterator<EntryHandle> contentsIterator;
	private final TransactableMgr mgr;
	private final long startTime;

        SimpleRepEnum(TransactableMgr mgr) {
            this.mgr = mgr;
            startTime = System.currentTimeMillis();
            contentsIterator = content.iterator();
        }

        // inherit doc comment from superclass
        public EntryRep nextRep() {
            iteratorLogger.entering("SimpleRepEnum", "nextRep");
            while (contentsIterator.hasNext()) {
                EntryHandle handle = contentsIterator.next();
                iteratorLogger.log(Level.FINEST,
                        "advanced current handle to {0}", handle);
                /*
                 * Skip over handles which are either removed or unable to
                 * perform a READ operation.
                 */
                synchronized (handle){
                    if (handle.canPerform(mgr, TransactableMgr.READ)
                            && !isExpired(startTime, handle) && !handle.removed()) {
                        return handle.rep();
                    }
                }

            }

            return null;
        }
    }

    
    /**
     * Return an object that can be used to perform a query that can
     * return multiple matches and be restarted in another thread.
     *
     * @param tmpls     An array of templates. Query will yield any 
     *                  entry that matches one or more of the templates.
     * @param txn       Transaction that should be used with the query.
     *                  May be <code>null</code>. If
     *                  non-<code>null</code> any entries yielded by the
     *                  query will be locked under the transaction.
     * @param takeThem  If <code>true</code> any entries yielded by
     *                  the query should be removed.
     * @param now       Estimate of current time used to weed out
     *                  expired entries, ok if old
     * @return a new ContinuingQuery object.
     */
    ContinuingQuery continuingQuery(EntryRep[] tmpls, TransactableMgr txn,
				    boolean takeThem, long now)
    {
	return new ContinuingQuery(tmpls, txn, takeThem, now, FilterSet.EMPTY);
    }

    /**
     * As {@link #continuingQuery(EntryRep[], TransactableMgr, boolean, long)},
     * but the resulting query gates every yielded entry on the server-side CEL
     * {@code filters} at the confirm window (SOW Part&nbsp;B, unit&nbsp;B3,
     * site&nbsp;B). Used by filtered {@code contents} and bulk {@code take}, whose
     * continuation batches re-enter this same query state so every batch is
     * filtered by construction. {@code FilterSet.EMPTY} is a no-op.
     */
    ContinuingQuery continuingQuery(EntryRep[] tmpls, TransactableMgr txn,
				    boolean takeThem, long now, FilterSet filters)
    {
	return new ContinuingQuery(tmpls, txn, takeThem, now, filters);
    }

    /**
     * Object that can be used to perform a query that can
     * return multiple matches and be restarted in another thread.
     * Assumes that is being invoked from only one thread
     * at a time, but does handle synchronization between concurrent
     * queries on the parent <code>EntryHolder</code>.
     */
    class ContinuingQuery {
	/** Templates being used for the query */
	final private EntryRep[] tmpls;

	/** Transaction (if any) being used for the query */
	final private TransactableMgr txn;

	/**
	 * <code>true</code> if entries yielded by the query should 
	 * removed.
	 */
	final private boolean takeThem;

	/**
	 * Quick-reject descriptors, one cache per template, built on the first
	 * candidate. The query is used by one thread at a time, but it is handed
	 * from thread to thread, so the field is volatile.
	 */
	private volatile DescCache[] descs;


	/** Time used to weed out expired entries, ok if old */
	volatile long now;

	/**
	 * Current position in parent <code>EntryHolder</code>'s
	 * <code>contents</code>
	 */
	private final Iterator<EntryHandle> contentsIterator;

	/**
	 * The server-side CEL filter set gating yielded entries (B3, site&nbsp;B).
	 * {@link FilterSet#EMPTY} for an unfiltered query.
	 */
	private final FilterSet filters;

	/**
	 * Create a new <code>ContinuingQuery</code> object.
	 *
	 * @param tmpls    An array of templates. Query will yield any 
	 *                 entry that matches one or more of the templates.
	 * @param txn      Transaction that should be used with the query.
	 *                 May be <code>null</code>. If
	 *                 non-<code>null</code> any entries yielded by the
	 *                 query will be locked under the transaction.
	 * @param takeThem If <code>true</code> any entries yielded by
	 *                 the query should be removed.
	 * @param now      Estimate of current time used to weed out
	 *                 expired entries, ok if old
	 */
        // 	 * @return a new ContinuingQuery object. (?)
	private ContinuingQuery(EntryRep[] tmpls, TransactableMgr txn,
				boolean takeThem, long now, FilterSet filters)
	{
	    this.tmpls = tmpls;
	    this.txn = txn;
	    this.takeThem = takeThem;
	    this.now = now;
	    this.filters = (filters == null) ? FilterSet.EMPTY : filters;
	    contentsIterator = content.iterator();
	}

	/**
	 * Refresh the time used to weed out expired entries. Call it before
	 * continuing the query in another thread.
	 * @param now      Estimate of current time used to weed out
	 *                 expired entries, ok if old
	 */
	void restart(long now) {
	    if (!contentsIterator.hasNext()) return;
	    this.now = now;
	}

	/**
	 * Return the next matching entry. Returns <code>null</code>
	 * if there are no matches remaining. Call {@link #restart
	 * restart} first if query is being used in a different thread
	 * from the last <code>next</code> call.
	 *
	 * @param conflictSet If non-null the <code>TransactableMgr</code>
	 *              objects of any transactions that prevent 
	 *              a entry from being retured will
	 *              be added to <code>conflictSet</code>. May
	 *              be <code>null</code> in which case
	 *              conflicting transaction will not be recorded.
	 *              This method assumes that any concurrent access
	 *              is being arbitrated by the set or by the caller.
	 * @param lockedEntrySet If non-null the ID of any entries that
	 *              can't be retured because of conflicting
	 *              transaction will be added to
	 *              <code>lockedEntrySet</code>. May be
	 *              <code>null</code> in which case unavailable
	 *              entries will not be recorded.  This method 
	 *              assumes that any concurrent access is being
	 *              arbitrated by the set or by the caller.
	 * @param provisionallyRemovedEntrySet If the entry can not be
	 *              read/taken because it has been provisionally
	 *              removed then its handle will be placed in the
	 *              passed <code>WeakHashMap</code> as a key (with
	 *              null as the value).  May be <code>null</code> in
	 *              which case provisionally removed entries will not
	 *              be recorded. This method assumes that any
	 *              concurrent access is being arbitrated by the set
	 *              or by the caller.
	 * @return a matching entry or <code>null</code>.
	 * @throws CannotJoinException if a match is found and
	 *         the operation is to be performed under a transaction,
	 *         but the transaction is no longer active.
	 */
	EntryHandle next(Set conflictSet, Set<Uuid> lockedEntrySet, Set<EntryHandle> provisionallyRemovedEntrySet) 
	    throws CannotJoinException
	{
	    matchingLogger.entering("ContinuingQuery", "next");
	    /*
	     * NOTE: the multi-template path still scans all of content. The
	     * EntryFieldIndex is currently applied only to the single-template
	     * hasMatch() hot path. Extending it here means unioning the
	     * per-template candidate sets (and falling back to a full scan if
	     * any template is a pure wildcard); left as a follow-up so this
	     * change stays small and reviewable. Correctness is unaffected.
	     */
	    while (contentsIterator.hasNext()) {
	        EntryHandle handle = contentsIterator.next();
	        if (descs == null) {
	            // first time
	            final EntryRep first = handle.rep();
	            final DescCache[] built = new DescCache[tmpls.length];
	            for (int i=0; i<tmpls.length; i++) {
	                built[i] = new DescCache(tmpls[i], first.classFor(),
	                                         first.numFields());
	            }
	            descs = built;
	        }
		if (handleMatch(handle, descs)) {
		    final Capture capture =
			confirmAvailabilityWithTxn(handle.rep(), handle, txn,
			    takeThem, now, conflictSet, lockedEntrySet,
			    provisionallyRemovedEntrySet, filters, null);

		    if (capture == Capture.CAPTURED) return handle;
		}
	    }

	    return null;
	}

	/**
	 * Returns <code>true</code> if handle has not been removed
	 * and matches one or more of the templates 
	 */
	private boolean handleMatch(EntryHandle handle, DescCache[] descs) {
	    if (handle.removed()) return false;
	    final EntryRep rep = handle.rep();
	    final int count = rep.numFields();
	    int length = tmpls.length;
	    for (int i=0; i<length; i++) {
		final EntryRep tmpl = tmpls[i];
		// The descriptor for THIS candidate's field count, see DescCache.
		final EntryHandleTmplDesc desc = descs[i].forCount(count);

		// Quick reject
		if ((handle.hash() & desc.mask) != desc.hash)
		    continue;
		if (!tmpl.matches(rep))
		    continue;
		return true;
	    }

	    return false;
	}
    }

    /**
     * Remove the given handle from this holder and the <code>idMap</code>.
     * If the handle isn't in this holder, this does nothing.
     * @param h the <code>EntryHandle</code> to remove.
     * @param recovery <code>true</code> if being called as part
     *        of log recovery.
     * @return <code>true</code> if this call removed <code>h</code> and
     *         <code>false</code> otherwise.  
     */
    boolean remove(EntryHandle h, boolean recovery) {
	boolean ok = false;
        synchronized (h){
            ok = h.remove();
            if (!ok) throw new AssertionError("EntryHandle not removed");
            h.removalComplete();
            index.remove(h);
            // Ensure removal of EntryHandle is atomic.
            boolean removed = idMap.remove(h.rep().getCookie(), h);
            if (!removed) throw new IllegalStateException ("EntryHandle was missing from idMap at time of removal");
            /* This may cause an ifExists query to be resolved,
             * even if this entry was not locked under a transaction 
             */
            if (!recovery) {
                space.recordTransition(
                    new EntryTransition(h, null, false, false, false));
            }
        }
	return ok;
    }

    /**
     * Reap the expired elements.
     */
    void reap() {

	// Examine each of the elements to determine if
	// any of them have expired. If they have, ensure that they are
	// removed ("reaped") from the collection. 

	long now = System.currentTimeMillis();
	for(EntryHandle handle : content){
	    // Don't try to remove things twice
	    if (handle.removed()) continue;
	    // Calling isExpired() will both make the check and remove it
	    // if necessary.
	    isExpired(now, handle);
	}
    }
}

