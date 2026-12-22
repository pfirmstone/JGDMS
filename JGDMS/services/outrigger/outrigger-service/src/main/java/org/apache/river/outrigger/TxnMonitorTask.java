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

import org.apache.river.constants.TxnConstants;
import org.apache.river.constants.ThrowableConstants;
import org.apache.river.logging.Levels;
import org.apache.river.thread.wakeup.RetryTask;
import org.apache.river.thread.wakeup.WakeupManager;

import java.io.IOException;
import java.rmi.RemoteException;
import java.rmi.UnmarshalException;
import java.security.AccessControlContext;
import java.security.AccessController;
import java.security.PrivilegedActionException;
import java.security.PrivilegedExceptionAction;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.Iterator;
import java.util.Collection;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

import net.jini.core.transaction.TransactionException;
import net.jini.core.transaction.UnknownTransactionException;
import net.jini.core.transaction.server.ServerTransaction;
import net.jini.core.transaction.server.TransactionConstants;

/**
 * A task that will try to validate the state of a transaction.  This
 * uses weak references a good deal to let the other parts of the system
 * be GC'ed as necessary.
 * <p>
 * The retry mechanism is subtle, so bear with me.  The purpose is
 * to ensure that if any activity is being blocked by a given
 * transaction, that transaction will be tested at some point in
 * the future (if necessary, i.e., if it still is thought to be
 * active).  We assume it to be rare that a transactions that the
 * space thinks is active is, in fact, aborted, so the algorithm is
 * designed to guarantee the detection without a lot of overhead,
 * specifically without a lot of RMI calls.
 * <p>
 * Each task has three values: a <code>nextQuery</code> time, a
 * <code>mustQuery</code> boolean that force the next query to be
 * made, and <code>deltaT</code>, the time at which the following
 * query will be scheduled.  When the task is awakened at its
 * <code>nextQuery</code> time, it checks to see if it must make an
 * actual query to the transaction manager, which it will do if either
 * <code>mustQuery</code> is <code>true</code>, or if we know about
 * any in progress queries on the space that are blocked on the
 * transaction.  Whether or not an actual query is made,
 * <code>deltaT</code> is added to <code>nextQuery</code> to get the
 * <code>nextQuery</code> time, <code>deltaT</code> is doubled, and
 * <code>mustQuery</code> boolean is set to <code>false</code>.
 * <p>
 * There are two kinds of requests that a with which transaction
 * can cause a conflict -- those with long timeouts (such as
 * blocking reads and takes) and those that are under short timeouts
 * (such as reads and takes with zero-length timeouts).  We will
 * treat them separately at several points of the algorithm.  A
 * short timeout is any query whose expiration time is sooner than
 * the <code>nextQuery</code> time.  Any other timeout is long
 * If a short query arrives, <code>mustQuery</code> is set to 
 * <code>true</code>.
 * <p>
 * The result is that any time a transaction causes a conflict, if
 * the query on the space has not ended by the time of the
 * <code>nextQuery</code> we will attempt to poll the transaction manager.  
 * There will also poll the transaction manager if any conflict occurred
 * on a query on the space with a short timeout.
 * <p>
 * The first time a transaction causes a conflict, we schedule a
 * time in the future at which we will poll its status.  We do not
 * poll right away because often a transaction will complete on
 * its own before we get to that time, making the check
 * unnecessary.  An instant poll is, therefore, unnecessarily
 * aggressive, since giving an initial grace time will usually mean
 * no poll is made at all.  So if the first conflict occurs at
 * <i>T</i><sub>0</sub>, the <code>nextQuery</code> value will be
 * <i>T</i><sub>0</sub><code>+INITIAL_GRACE</code>, the boolean
 * will be <code>true</code> to force that poll to happen, and
 * <code>deltaT</code> will be set to <code>INITIAL_GRACE</code>.
 *
 * @author Sun Microsystems, Inc.
 *
 * @see TxnMonitor 
 */
class TxnMonitorTask extends RetryTask
    implements TransactionConstants, org.apache.river.constants.TimeConstants
{
    /** transaction being monitored */
    private final Txn	txn;

    /** the monitor we were made by */
    private final TxnMonitor monitor; 

    /**
     * All the queries on the space (not queries to the transaction
     * manager) waiting for <code>txn</code> to be resolved.
     * <code>null</code> until we have at least one. Represented by
     * <code>QueryWatcher</code> objects.  
     */
    private Map<QueryWatcher,Collection<Txn>>		queries; //Sync on this.

    /** count of RemoteExceptions */
    private final AtomicInteger		failCnt;

    /** count of failures to unpack the manager of a prepared transaction */
    private final AtomicInteger		unpackFailures = new AtomicInteger();

    /** count of unexpected failures that did not end the task */
    private final AtomicInteger		unexpectedFailures = new AtomicInteger();

    /** 
     * The next time we need to poll the transaction manager 
     * to get <code>txn</code>'s actual state.
     */
    private final AtomicLong	nextQuery;

    /**
     * When we're given an opportunity to poll the transaction manager
     * for the <code>txn</code>'s state, do so.
     */
    private volatile boolean	mustQuery;

    /** next value added to <code>nextQuery</code> */
    private volatile long	deltaT;

    /**
     * The initial grace period before the first query.
     */
    private static final long	INITIAL_GRACE = 15 * SECONDS;

    /**
     * The retry time when we have an encountered an exception
     */
    private static final long	BETWEEN_EXCEPTIONS = 15 * SECONDS;

    /**
     * The largest value that <code>deltaT</code> will reach.
     */
    private static final long	MAX_DELTA_T = 1 * HOURS;

    /**
     * The maximum number of failures allowed in a row before we simply
     * give up on an active transaction and consider it aborted.
     * Failures never abort a prepared transaction.
     */
    private static final int	MAX_FAILURES = 3;

    /** Logger for logging transaction related information */
    private static final Logger logger = 
	Logger.getLogger(OutriggerServerImpl.txnLoggerName);
    
    private final AccessControlContext context;

    /**
     * Create a new TxnMonitorTask.
     */
    TxnMonitorTask(Txn txn, TxnMonitor monitor, ExecutorService manager,
	    WakeupManager wakeupMgr, AccessControlContext context) {
	super(manager, wakeupMgr);
	this.txn = txn;
	this.monitor = monitor;
	nextQuery = new AtomicLong(startTime());	// retryTime will add INITIAL_GRACE
	deltaT = INITIAL_GRACE;
	mustQuery = true;
        failCnt = new AtomicInteger();
	this.context = context;
    }

    /**
     * Return the time of the next query, bumping <code>deltaT</code> as
     * necessary for the next iteration.  If the transaction has voted
     * <code>PREPARED</code> or the manager has been giving us a
     * <code>RemoteException</code>, we should retry on short times;
     * otherwise we back off quickly.
     */
    public long retryTime() {
        boolean noFailures = false;
        synchronized (txn){
            noFailures = (failCnt.get() == 0 && txn.getState() != PREPARED);
        }
            if (noFailures) {      // no failures
                if (logger.isLoggable(Level.FINEST)) {
                    logger.log(Level.FINEST, "{0} retryTime adds {1}", 
                               new Object[]{this, Long.valueOf(deltaT)});
                }

                nextQuery.addAndGet(deltaT);
                synchronized (this){
                    if (deltaT < MAX_DELTA_T)
                        deltaT = Math.min(deltaT * 2, MAX_DELTA_T);
                }
            } else {
                if (logger.isLoggable(Level.FINEST)) {
                    logger.log(Level.FINEST, "{0} retryTime adds {1} (for {2})", 
                               new Object[]{this, Long.valueOf(BETWEEN_EXCEPTIONS), 
                                   (failCnt.get() != 0 ? "failure" : "PREPARED")});
                }
                nextQuery.addAndGet(BETWEEN_EXCEPTIONS);
            }
        
	return nextQuery.get();
    }

    /**
     * Add a ``sibling'' transaction, one that is now blocking progress
     * on one of the same entries.  For example, if a client is blocked
     * on a <code>read</code>, another transaction can read the same
     * entry, thereby also blocking that same client.  This means that
     * the transaction for the second <code>read</code> must be
     * watched, too.  The list of queries for the second transaction
     * might be less that the list of those in this transaction, but
     * the process of figuring out the subset is too expensive, since
     * we have tried to make the checking process itself cheap,
     * anyway.  So we add all queries this task is currently monitoring
     * to the task monitoring the second transaction.  If there are
     * no queries, then the blocking occurred because of a short query
     * or all the queries have expired, in which case the second transaction
     * isn't blocking the way of anything currently, so this method does
     * nothing.
     * <p>
     * Of course, in order to avoid blocking the thread that is calling
     * this (which is trying to perform a <code>read</code>, after
     * all), we simply add each lease in this task to the monitor's
     * queue.
     *
     */
    // @see TxnEntryHandle#monitor
    //!! Would it be worth the overhead to make TxnEntryHandle.monitor
    //!! search for the transaction with the smallest set of leases?  -arnold
    synchronized void addSibling(Txn txn) {
	if (queries == null || queries.size() == 0)
	    return;
	Collection<Txn> sibling = Collections.nCopies(1, txn);
	Iterator<QueryWatcher> it = queries.keySet().iterator();
	while (it.hasNext()) {
	    QueryWatcher query = it.next();
	    if (query != null)	// from a weak map, so might be null
		monitor.add(query, sibling);
	}
    }

    /**
     * Try to see if this transaction should be aborted.  This returns
     * <code>true</code> (don't repeat the task) if it knows that the
     * transaction is no longer interesting to anyone.
     */
    public boolean tryOnce() {
	try {
	    return poll();
	} catch (RuntimeException e) {
	    if (!keepMonitoring(e)) throw e;
	    return false;
	} catch (Error e) {
	    if (!keepMonitoring(e)) throw e;
	    return false;
	}
    }

    /**
     * An unexpected failure ends the task, and the transaction is then
     * never polled again: the executor discards the exception, and
     * <code>TxnMonitor</code> keeps handing out the ended task, also after
     * the space votes <code>PREPARED</code>. That is not acceptable for a
     * transaction the space still holds. Only the manager's commit or abort
     * settles a prepared one, and whatever failed (a manager that refuses
     * the caller, a codebase that is down, a moment of low memory) may be
     * repaired later; an active one becomes prepared when the manager says
     * so. The retry backs off as for any other failure.
     *
     * @return <code>true</code> if the transaction is active or prepared, so
     *         the task goes on
     */
    private boolean keepMonitoring(Throwable t) {
	final int state;
	synchronized (txn) {
	    state = txn.getState();
	}
	if (state != ACTIVE && state != PREPARED)
	    return false;
	mustQuery = true;
	// Retried every BETWEEN_EXCEPTIONS while prepared: log at the given
	// level one time in MAX_FAILURES, as for a manager that does not answer.
	final Level level = (unexpectedFailures.incrementAndGet() % MAX_FAILURES == 1)
	    ? Level.INFO : Levels.FAILED;
	if (logger.isLoggable(level)) {
	    logger.log(level, "Unexpected failure while checking the state of "
		+ TxnConstants.getName(state) + " transaction " + txn
		+ ", will keep it and retry", t);
	}
	return true;
    }

    private boolean poll() {
	if (logger.isLoggable(Level.FINEST)) {
	    logger.log(Level.FINEST, "{0} attempt {1} mustQuery:{2}", 
	        new Object[]{this, Integer.valueOf(attempt()), 
			     Boolean.valueOf(mustQuery) });
	}

	/*
	 * The first time we do nothing, since RetryTask invokes run first,
	 * but we want to wait a bit before testing the transaction.
	 */
	if (attempt() == 0)
	    return false;
        int txnState;
        synchronized (txn){
            txnState = txn.getState();
        }
	if (logger.isLoggable(Level.FINEST)) {
	    logger.log(Level.FINEST, "{0} txn.getState() = {1}", 
	        new Object[]{this, Integer.valueOf(txnState)});
	}

	// not active or prepared == no longer blocking
	
	if (txnState != ACTIVE && txnState != PREPARED)
	    return true;

	// if we're prepared, test every time -- this shouldn't take long
	mustQuery |= (txnState == PREPARED);

	/*
	 * Go through the resources to see if we can find one still active
	 * that cares.  Must be synchronized since we test, then clear --
	 * another thread that set the flag between the test and clear
	 * would have its requirements lost.
	 */
	synchronized (this) {
	    if (!mustQuery) {		// then try resources
		if (queries == null)	// no resources, so nobody wants it
		    return false;	// try again next time

		Iterator<QueryWatcher> it = queries.keySet().iterator();
		boolean foundNeed = false;

		if (logger.isLoggable(Level.FINEST)) {
		    logger.log(Level.FINEST, "{0} nextQuery {1}", 
			       new Object[]{this, nextQuery});
		}

		while (it.hasNext()) {
		    QueryWatcher query = it.next();
		    if (query == null)     // gone -- the map will reap it
			continue;
		    if (logger.isLoggable(Level.FINEST)) {
			logger.log(Level.FINEST, 
				   "{0} query.getExpiration() {1}", 
				   new Object[]{this, 
				       Long.valueOf(query.getExpiration())});
		    }

		    if (query.getExpiration() < nextQuery.get() || query.isResolved()) {
                        it.remove();
                    }	// expired, so we don't care about it
		    else {
			foundNeed = true;
			break;
		    }
		}

		if (logger.isLoggable(Level.FINEST)) {
		    logger.log(Level.FINEST, "{0} foundNeed = {1}", 
			       new Object[]{this, Boolean.valueOf(foundNeed)});
		}

		if (!foundNeed)		// nobody wants it
		    return false;	// try again next time
	    }
	    mustQuery = false;		// clear it for next time
	}

	/*
	 * Now we know (a) the transaction itself is alive, and (b) some
	 * lease still cares.  Make sure it's still active as far as the
	 * it knows, and if it is, then ask the manager about it.
	 */
	ServerTransaction tr;
	try {
	    /* This may fix a broken Txn, if it does it won't get moved
	     * from the broken to the unbroken list. It will get
	     * moved eventually, but it does seem unfortunate it does
	     * not happen immediately
	     */
	    tr = txn.getTransaction(
		monitor.space().getRecoveredTransactionManagerPreparer());
	} catch (RemoteException e) {
	    final int cat = ThrowableConstants.retryable(e);

	    if (cat == ThrowableConstants.BAD_INVOCATION ||
		cat == ThrowableConstants.BAD_OBJECT)
	    {
		// Not likely to get better, give up unless prepared
		return dropAfterUnpackFailure("definite exception",
					      Level.INFO, e);
	    } else if (cat == ThrowableConstants.INDEFINITE) {
		// try, try, again
		logUnpackingFailure("indefinite exception", Levels.FAILED,
				    false, e);				    
		mustQuery = true;
		return false;
	    } else if (cat == ThrowableConstants.UNCATEGORIZED) {
		// Same as above but log differently.
		mustQuery = true;
		logUnpackingFailure("uncategorized exception", Level.INFO,
				    false, e);				    
		return false;
	    } else {
		logger.log(Level.WARNING, "ThrowableConstants.retryable " +
			   "returned out of range value, " + cat,
			   new AssertionError(e));
		return false;
	    }
	} catch (IOException e) {
	    // Not likely to get better, give up unless prepared
	    return dropAfterUnpackFailure("IOException", Level.INFO, e);
	} catch (RuntimeException e) {
	    // Not likely to get better, give up unless prepared
	    return dropAfterUnpackFailure("RuntimeException", Level.INFO, e);
	} catch (ClassNotFoundException e) {
	    // codebase probably down, keep trying
	    logUnpackingFailure("ClassNotFoundException", Levels.FAILED, 
				false, e);
	    mustQuery = true;
	    return false;
	}

	if (logger.isLoggable(Level.FINEST))
	    logger.log(Level.FINEST, "{0} tr = {1}", new Object[]{this, tr});

	int trState;
	try {
	    try {
		trState = AccessController.doPrivileged(new PrivilegedExceptionAction<Integer>(){
		    
		    @Override
		    public Integer run() throws Exception {
			return tr.getState();
		    }
		    
		}, context);
	    } catch (PrivilegedActionException ex) {
		Exception e = ex.getException();
		if (e instanceof TransactionException) throw (TransactionException) e;
		if (e instanceof RemoteException) throw (RemoteException) e;
		if (e instanceof SecurityException) throw (SecurityException) e;
		if (e instanceof RuntimeException) throw (RuntimeException) e;
		throw new RemoteException("Unknown Exception thrown while attempting to get transaction state.", e);
	    }
	} catch (TransactionException e) {
	    if (logger.isLoggable(Level.INFO))
		logger.log(Level.INFO, "Got TransactionException when " +
		    "calling getState on " + tr + ", dropping transaction " +
		    tr.id, e);
	    trState = ABORTED;
	} catch (RemoteException e) {
	    /* NoSuchObjectException belongs here too: it says the
	     * manager's object is not there, not how the transaction
	     * ended. Ruled 2026-12-14: a prepared transaction is not
	     * aborted for it.
	     */
	    if (failCnt.incrementAndGet() >= MAX_FAILURES) {
		/* abort if we are not prepared and not already 
		 * aborted. If prepared retry, otherwise
		 * we're done. Check state and make any abort() call
		 * atomically so we can't accidently abort a prepared
		 * transaction.
		 */
		synchronized (txn) {
		    /* abort() waits for the operations under the
		     * transaction, and waiting releases this monitor, so
		     * a prepare from the manager could get in between
		     * the check and the abort. Wait first, then read the
		     * state: with no operation left, abort() keeps the
		     * monitor throughout.
		     */
		    if (txn.getState() == ACTIVE)
			txn.makeInactive();

		    switch (txn.getState()) {
		      case ACTIVE:
			// Safe to abort, give up
			if (logger.isLoggable(Level.INFO)) {
			    logger.log(Level.INFO, "Got RemoteException " +
			        "when calling getState on " + tr + ", this " +
                                "was " + failCnt + " RemoteException, " +
				"dropping active transaction " + tr.id, e);
			}

			try {
			    monitor.space().abort(tr.mgr, tr.id);
			    return true;
			} catch (UnknownTransactionException ute) {
			    throw new AssertionError(ute);
			} catch (UnmarshalException ume) {
			    throw new AssertionError(ume);
			}
		      case PREPARED:
		        final Level l = (failCnt.get()%MAX_FAILURES == 0)?
			    Level.INFO:Levels.FAILED;
			if (logger.isLoggable(l)) {
			    logger.log(l, "Got RemoteException when calling " +
				"getState on " + tr + ", this was " + 
				failCnt + " RemoteException, will keep " +
				"prepared transaction " + tr.id, e);
			}

			// Can't give up, keep on trying to find real state
			mustQuery = true;
			return false;
	 	      case ABORTED:
		      case COMMITTED:
		      case NOTCHANGED:
			// done
			return true;
		      default:
			throw new AssertionError("Txn in unreachable state");
		    }
		}
	    } else {
		// Don't know, but not ready to give up
		if (logger.isLoggable(Levels.FAILED)) {
		    logger.log(Levels.FAILED, "Got RemoteException when " +
			"calling getState on " + tr + ", failCount = " +
			failCnt + ", will retry", e);
		}

		mustQuery = true;      // keep on trying
		return false;	       // try again next time
	    }
	}
    
	if (logger.isLoggable(Level.FINER)) {
	    logger.log(Level.FINER, "{0} trState = {1}", 
		       new Object[]{this, Integer.valueOf(trState)});
	}

	failCnt.set(0);		       // reset failures -- we got a response

	/*
	 * If the two states aren't the same, the state changed and we
	 * need to account for that locally here by calling the method
	 * that would make the change (the one we should have gotten.
	 * (We use the external forms of abort, commit, etc., because
	 * they are what the manager would call, and therefore these
	 * calls will always do exactly what the incoming manager
	 * calls would have done.  I don't want this to be fragile by
	 * bypassing those calls and going straight to the Txn
	 * object's calls, which might skip something important in the
	 * OutriggerServerImpl calls).
	 */

	if (trState != txnState) {
	    if (logger.isLoggable(Level.FINER)) {
		logger.log(Level.FINER, 
		    "{0} mgr state[{1}] != local state [{2}]", 
		    new Object[]{this,
				 TxnConstants.getName(trState),
				 TxnConstants.getName(txnState)});
	    }

	    try {
		switch (trState) {
		  case ABORTED:
		    logger.log(Level.FINER, "{0} moving to abort", this);
			  
		    monitor.space().abort(tr.mgr, tr.id);
		    return true;

		  case COMMITTED:
		    logger.log(Level.FINER, "{0} moving to commit", this);

		    monitor.space().commit(tr.mgr, tr.id);
		    return true;
		}
	    } catch (UnknownTransactionException e) {
		// we must somehow have already gotten the abort() or
		// commit(), and have therefore forgotten about the
		// transaction, while this code was executing
		return true;
	    } catch (UnmarshalException ume) {
		throw new AssertionError(ume);
	    } catch (IllegalStateException e) {
		/* The manager reports a state this space cannot move to: a
		 * commit of a transaction that never voted PREPARED is
		 * refused. An uncaught runtime exception would end this
		 * task and leave the transaction unmonitored. Fall through
		 * to "can't fake anything else".
		 */
		logger.log(Level.INFO, "{0} manager state [{1}] cannot be "
		    + "applied to local state [{2}]: {3}",
		    new Object[]{this, TxnConstants.getName(trState),
				 TxnConstants.getName(txnState),
				 e.getMessage()});
	    }

	    // we can't fake anything else -- the manager will have to call
	    // us
	}

	logger.log(Level.FINEST, "{0} return false", this);

	return false;			// now we know so nothing more to do
    }

    /**
     * Add in a resource.  The lease may already be in, in which case it is
     * ignored, or it may be null, in which case it was a non-leased probe
     * that was blocked and we simply set <code>mustQuery</code> to
     * <code>true</code>.
     */
    synchronized void add(QueryWatcher query) {
	if (query == null || query.getExpiration() <= nextQuery.get()) {
	    if (logger.isLoggable(Level.FINEST))
		logger.log(Level.FINEST, "adding resource to task -- SHORT");
	    mustQuery = true;
	} else {
	    if (logger.isLoggable(Level.FINEST))
		logger.log(Level.FINEST, "adding resource to task -- LONG");
	    if (queries == null)
		queries = new WeakHashMap<QueryWatcher,Collection<Txn>>();// we use it like a WeakHashSet
	    queries.put(query, null);
	}
    }

    /**
     * The manager's proxy could not be unpacked or prepared, and retrying is
     * not expected to help. An active transaction is dropped from monitoring.
     * A prepared one is not: only the manager's commit or abort settles it,
     * and a recovered one that is no longer polled would hold its entries
     * until then. The state is read here, not taken from the start of the
     * attempt, because the manager may have committed or aborted it since.
     *
     * @return <code>true</code> if the task is done
     */
    private boolean dropAfterUnpackFailure(String exceptionDescription,
					   Level level, Throwable t)
    {
	final boolean drop;
	synchronized (txn) {
	    drop = txn.getState() != PREPARED;
	}
	/* A kept transaction is asked about again every
	 * BETWEEN_EXCEPTIONS, so log at the given level one time in
	 * MAX_FAILURES, as for a manager that does not answer.
	 */
	logUnpackingFailure(exceptionDescription,
	    (drop || unpackFailures.incrementAndGet() % MAX_FAILURES == 1)
		? level : Levels.FAILED,
	    drop, t);
	if (!drop)
	    mustQuery = true;
	return drop;
    }

    /** Log failed unpacking attempt attempt */
    private void logUnpackingFailure(String exceptionDescription, Level level,
				     boolean terminal, Throwable t) 
    {
	if (logger.isLoggable(level)) {
	    logger.log(level, "Encountered " + exceptionDescription +
		" while unpacking exception to check state, " +
		(terminal?"dropping":"keeping") +  " monitoring task", t);
	}
    }

}
