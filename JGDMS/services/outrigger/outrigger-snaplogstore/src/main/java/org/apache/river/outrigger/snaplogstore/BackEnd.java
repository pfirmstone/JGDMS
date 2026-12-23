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
package org.apache.river.outrigger.snaplogstore;

import org.apache.river.logging.Levels;
import org.apache.river.outrigger.Recover;
import org.apache.river.outrigger.StoredObject;
import org.apache.river.outrigger.Teardown;
import org.apache.river.outrigger.OutriggerServerImpl;

import java.io.File;
import java.io.BufferedInputStream;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.IOException;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Date;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Observable;
import java.util.Observer;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

import net.jini.core.constraint.MarshallingFormat;
import net.jini.space.InternalSpaceException;

/**
 * Back end of snapshot log store. This class consumes logs written by
 * LogOutputFile and stores the state as serilalzied objects. The class
 * processes the logs to optimize what is stored in the snapshot. For
 * example, a take log record will cause the removal of a write log
 * record with the same id (if the transaction is null).  <p>
 *
 * Likewise, cancels will cause the removal of write and register
 * records.  Also renew records update the expiration of the entry or
 * registration and are not stored directly in the database. 
 */
class BackEnd implements Observer {

    // The following data represent the persistent
    // state.
    private final AtomicLong	  sessionId;
    private volatile StoredObject  joinState;
    private final Map<ByteArrayWrapper,Resource>     entries;
    private final Map<ByteArrayWrapper,Registration> 	  registrations;
    private final Map<Long,PendingTxn> 	  pendingTxns;
    private volatile byte          topUuid[];
    private volatile LastLog	  lastLog;

    /**
     * The marshalling format token this instance is configured with
     * (JGDMS-STD-006 sec.3 item 5's born-immutable format), passed in via
     * {@link #setupStore}; persisted alongside every future snapshot so a
     * later recovery can compare the store's born format against the
     * then-current configuration.
     */
    private volatile String entryFormat;

    /**
     * The marshalling format token recovered from the most recent
     * snapshot, or {@code null} if there was no snapshot (an empty store
     * -- any format is a legal birth, per JGDMS-STD-006 sec.3 item 5).
     */
    private volatile String recoveredEntryFormat;

    /** Snapshot object */
    private volatile SnapshotFile	snapshotFile;

    /**
     * Keep logs and snapshot tied, though not necessary. Bumped by one
     * relative to {@code LogFile.LOG_VERSION} because the snapshot's own
     * on-disk shape changed (the entryFormat marker below, added right
     * after this version int) -- the log record shape (LOG_VERSION) did
     * not, so log files are unaffected. This decoupling is deliberate:
     * an older-version snapshot fails loudly via the existing "Wrong file
     * version" check below, which doubles as the born-immutable-format
     * guard's version marker (JGDMS-STD-006 sec.3 item 5, guard i+ii).
     */
    private static final int SNAPSHOT_VERSION = LogFile.LOG_VERSION + 1;

    /**
     * Board-review fix (blocking): the on-disk shape written by every
     * pre-A1 release -- {@code LogFile.LOG_VERSION}, with no entryFormat
     * marker following the version int. A new-code instance MUST still be
     * able to recover this shape: it predates the born-immutable-format
     * concept entirely, so it is unconditionally legacy JOSS (STD-006
     * sec.11.8 graceful degradation -- an absent old-format marker means
     * implicit legacy JOSS, never a reject). {@link #recoverSnapshot}
     * recognizes this version, sets {@link #recoveredEntryFormat} to
     * {@link MarshallingFormat#JOSS}'s token without attempting to read a
     * marker that was never written, and lets the existing
     * {@code recoverEntryFormat} guard in {@link #setupStore} make the
     * real accept/refuse decision -- a JOSS-configured instance recovers
     * it fine; a DER-configured instance pointed at legacy JOSS data is
     * still correctly refused, via the guard, not a blunt version
     * mismatch. Any version other than this one and {@link
     * #SNAPSHOT_VERSION} remains a hard reject (genuine corruption).
     */
    private static final int PRE_A1_SNAPSHOT_VERSION = LogFile.LOG_VERSION;

    /**
     * The base name for the log files.
     */
    private final String	logFileBase;

    /**
     * The base name for the snapshot files
     */
    private final String	snapshotFileBase;

    /**
     * Log file consumer thread.
     */
    private final ConsumerThread	consumer;

    /** Logger for logging persistent store related information */
    private static final Logger logger = 
	Logger.getLogger(OutriggerServerImpl.storeLoggerName);

    /**
     * Create a new <code>BackEnd</code> with the given <code>path</code>.
     */
    BackEnd(String path) {
	logFileBase = new File(path, LogFile.LOG_TYPE).getAbsolutePath();
	snapshotFileBase = new File(path, "Snapshot.").getAbsolutePath();
        consumer = new ConsumerThread();
        entries		= new ConcurrentHashMap<ByteArrayWrapper,Resource>();
        registrations	= new ConcurrentHashMap<ByteArrayWrapper,Registration>();
        pendingTxns	= new ConcurrentHashMap<Long,PendingTxn>();
        sessionId = new AtomicLong();
    }

    /**
     * Setup the database store and recover any existing state.
     *
     * @param space object used for recovery of previous state
     * @param entryFormat the marshalling format token this instance is
     *        configured with; recorded so future snapshots (written by
     *        {@link #consumeLogs}) carry it, and dispatched for
     *        comparison against any format recovered from an existing
     *        snapshot (JGDMS-STD-006 sec.3 item 5's born-immutable-format
     *        guards).
     */
    void setupStore(Recover space, String entryFormat)
	throws org.apache.river.outrigger.IncompatibleStoreException
    {
	this.entryFormat = entryFormat;

	// Recover the snapshot (if any)
	//
	recoverSnapshot();

	/* Recovery format guard: fail closed, before anything else is
	 * recovered or a fresh snapshot is written (consumeLogs below), if
	 * the format recovered from an existing snapshot is refused by the
	 * Recover implementation (DER-only in JGDMS 4.0.0: anything but
	 * ATOMIC_DER is refused, unconditionally). The refusal is the
	 * CHECKED IncompatibleStoreException so the caller's startup
	 * cleanup path runs (fail-loud AND fail-clean), and it fires
	 * before consumeLogs so a refused JOSS-era store stays pristine
	 * on disk for offline conversion. An empty store (no snapshot)
	 * leaves recoveredEntryFormat null -- a legal (DER) birth.
	 */
	if (recoveredEntryFormat != null) {
	    space.recoverEntryFormat(recoveredEntryFormat);
	}

	// Consume any remaining log files.
	//
	consumeLogs(true);

	if (logger.isLoggable(Level.FINE)) {
	    logger.log(Level.FINE, "recoverSnapshot: number of entries:{0}, number of pendingTxns:{1}, number of registrations:{2}",
			new Object[]{Integer.valueOf(entries.size()),
			Integer.valueOf(pendingTxns.size()),
			Integer.valueOf(registrations.size())});
	}

	// Recover the session id
	//
	if (sessionId != null)
	    space.recoverSessionId(sessionId.longValue());

	// Recover the top level Uuid
	//
	if (topUuid != null)
	    space.recoverUuid(ByteArrayWrapper.toUuid(topUuid));

	// Recover the join state
	//
	if (joinState != null) {
	    try {
		space.recoverJoinState(joinState);
	    } catch (Exception e) {
		throw logAndThrowRecoveryException(
		    "Error recovering join state", e);
	    }
	}

	// Recover the entries
	//
	try {
	    Iterator i = entries.values().iterator();

	    while (i.hasNext()) {
		space.recoverWrite((Resource)i.next(), null);
	    }
	} catch (Exception e) {
	    throw logAndThrowRecoveryException("Error recovering entries", e);
	}

	// Recover the prepared transactions and remove any
	// non-prepared ones.
	try {
	    Iterator i = pendingTxns.values().iterator();

	    while (i.hasNext()) {
		PendingTxn pt = (PendingTxn)i.next();

		// If the pending transaction was not recovered
		// (i.e. it was not prepared) then we can remove it.
		//
		if(!pt.recover(space))
		    i.remove();
	    }
	} catch (Exception e) {
	    throw logAndThrowRecoveryException("Error recovering transactions",
					       e);
	}

	// Recover the registrations
	//
	try {
	    Iterator i = registrations.values().iterator();

	    while (i.hasNext()) {
		Registration reg = (Registration)i.next();

		final BaseObject[] templates = reg.getTemplates();

		space.recoverRegister(reg, reg.getType(), templates);
	    }
	} catch (Exception e) {
	    throw logAndThrowRecoveryException(
                "Error recovering registrations", e);
	}
	startConsumer();
    }

    private void recoverSnapshot() {
	try {
	    File[] snapshot = new File[1];
	    snapshotFile = new SnapshotFile(snapshotFileBase, snapshot);

	    if (snapshot[0] == null) {

		// no snapshot, initialize fields and return
		
		topUuid		= null;
		lastLog		= null;
		return;
	    } 

	    // Closed on every path: an open snapshot cannot be deleted on
	    // Windows.
	    try (FileInputStream fis = new FileInputStream(snapshot[0]);
		ObjectInputStream in =
		new ObjectInputStream(new BufferedInputStream(fis))) {

	    final int version = in.readInt();
	    if (version == SNAPSHOT_VERSION) {
		// Born-immutable format marker (JGDMS-STD-006 sec.3 item 5),
		// written immediately after the version int by consumeLogs;
		// dispatched to Recover.recoverEntryFormat by the caller of
		// recoverSnapshot (setupStore), before any other state is
		// recovered.
		recoveredEntryFormat = (String) in.readObject();
	    } else if (version == PRE_A1_SNAPSHOT_VERSION) {
		// Legacy pre-A1 shape: no format marker was ever written --
		// this predates the born-immutable-format concept, so it is
		// unconditionally legacy JOSS (STD-006 sec.11.8 graceful
		// degradation: an absent old-format marker means implicit
		// legacy JOSS, not a reject). Dispatched through the same
		// recoverEntryFormat guard below, so a JOSS-configured
		// instance recovers it and a DER-configured instance is
		// still correctly refused.
		recoveredEntryFormat = MarshallingFormat.JOSS.getFormat();
	    } else {
		logAndThrowRecoveryException(
		    new StringBuilder().append("Wrong file version:")
			.append(version).toString(), null);
	    }

	    sessionId.set(((Long)in.readObject()).longValue());
	    joinState	= (StoredObject)in.readObject();
            entries.clear();
	    entries.putAll((Map<ByteArrayWrapper,Resource>)in.readObject());
            registrations.clear();
	    registrations.putAll((Map<ByteArrayWrapper,Registration>)in.readObject());
            pendingTxns.clear();
	    pendingTxns.putAll((Map)in.readObject());
	    topUuid	= (byte[])in.readObject();
	    lastLog	= (LastLog)in.readObject();
	    }
	} catch (RuntimeException t) {
	    throw t;
	} catch (Throwable t) {
	    throw logAndThrowRecoveryException("Problem recovering snapshot",t);
	}
    }

    private void startConsumer() {

	// Create and start the log consumer thread
	//
	
	consumer.start();
    }

    /**
     * Thread to consume log files. <code>LogOutputFile</code> calls
     * <code>update</code> (through the <code>Observer</code> interface
     * each time a log file is written.
     */
    private class ConsumerThread extends Thread {

	volatile private boolean interrupted = false;

	/* Named: a warning that it did not finish gives the name. */
	ConsumerThread() {
	    super("LogStore snapshot writer");
	}

	public void run() {
	    try {
		while (!interrupted) {

		    // This block is first because when start is
		    // called in setup there will not be any log files
		    // to process. LogOutputFile is created after
		    // setup returns.
		    //
                    synchronized(this) {
                        // update may have been called while the last
                        // pass was running, when nothing was waiting:
                        // that must not be lost, as a pass can stop
                        // early and wait for the next completed log.
                        while (!pending) {
                            wait();
                        }
                        pending = false;
                    }

                    // update can be called between here and the end of
                    // the pass, and then a pass finds no log to
                    // process; that is ok, consumeLogs does the right
                    // thing.  We could sync around consumeLogs but we
                    // don't want LogOutputFile to wait.
                    //
                    consumeLogs(false);
		}
	    } catch (InterruptedException exit) {
		Thread.currentThread().interrupt();
	    }
	}

	// Cause the thread to consume a log file.
	//
	synchronized private void update() {
	    pending = true;	// For the case it is processing log files
	    notify();		// For the case is it waiting
	}

	/** A log was completed since the consumer last started a pass. */
	private boolean pending;

	/** Whether this thread has been told to stop. */
	boolean stopRequested() {
	    return interrupted;
	}

	// Set a local flag just in case someone clears the thread's own
	// interrupted status.
	//
	public void interrupt() {
	    interrupted = true;
	    super.interrupt();
	}
    }

    //---------------------
    // Required by Observer
    //---------------------

    public void update(Observable source, Object arg) {

	if (!consumer.isAlive()) {
            logger.log(Level.SEVERE, "Consumer thread no longer running");
            return;
	}
	consumer.update();
    }

    /**
     * Stops the consumer, which reads the log files and writes the snapshot,
     * and waits for it.
     * <p>
     * An interrupt does not shorten the wait. Returning at once from an
     * interrupted thread reported a consumer that was only on its way out as
     * still writing (seen 2026-12-23, 2 of 3 runs of
     * destroyGivesUpOnARecordThatDoesNotFinish).
     *
     * @param maxWaitMillis how long to wait, see
     *        {@link Teardown#joinWithinLimit}
     * @return false if the consumer was still running
     */
    boolean stopConsumer(long maxWaitMillis) {
	consumer.interrupt();
	return Teardown.joinWithinLimit(logger, maxWaitMillis,
					  consumer);
    }

    /**
     * Closes and deletes the snapshot files. Call after {@link #stopConsumer}.
     *
     * @return the snapshot files that could not be deleted
     */
    List<File> destroySnapshot() {
	if (snapshotFile == null)
	    return new ArrayList<File>();
	return snapshotFile.destroy();
    }

    /**
     * Stops the consumer and closes the database. The wait for the consumer is
     * limited because the shutdown hook comes here, and whatever holds up a
     * log record, a disk that has stopped for one, holds up a snapshot too.
     *
     * @param maxWaitMillis how long to wait for the consumer
     * @return false if the consumer was still running. The snapshot is then
     *         left open: closing it under the consumer would fail the
     *         snapshot it is writing, and it closes the file itself when it
     *         has finished.
     */
    boolean closeWithinLimit(long maxWaitMillis) {
	if (!stopConsumer(maxWaitMillis))
	    return false;
	// The last chance to remove what a pass left, before a restart
	// finds it.
	final LogInputFile left = unfinished;
	if (snapshotFile != null && snapshotFile.removeStale()
		&& left != null && left.finished()) {
	    unfinished = null;
	}
	closeSnapshot();
	return true;
    }

    /** Closes the snapshot file. Call only once the consumer has stopped. */
    void closeSnapshot() {
	if (snapshotFile != null) {
	    try {
		snapshotFile.close();
	    } catch (Throwable t) {
		logger.log(Level.INFO, 
		    "Exception encounter while closing store", t);
	    }
	}
    }

    /**
     * Return the pending transaction description for the given
     * transaction, creating the object and adding it to the table if
     * necessary.
     */
    private PendingTxn pendingTxn(Long txnId) {
	PendingTxn pt = (PendingTxn)pendingTxns.get(txnId);
	if (pt == null) {
	    pt = new PendingTxn(txnId);
	    pendingTxns.put(txnId, pt);
	}
	return pt;
    }

    /**
     * Remove a pending transaction from the table.  If it isn't there,
     * this call is harmless.
     */
    private void removePendingTxn(Long txnId) {
	pendingTxns.remove(txnId); // if it fails, it wasn't there to remove
    }

    // ------------------------------------------------------------
    //                  Log stuff
    // ------------------------------------------------------------

    // The following methods are called when a recovered log element
    // is read from the log file. Some methods, writeOp and takeOp
    // can also be called when a pending transaction is committed.
    //

    /**
     * This method sets the session id in the database. It's value is
     * only used during recovery after a restart.
     */
    void bootOp(long time, long session) {
	sessionId.set(session);
	if (logger.isLoggable(Level.FINE))
	    logger.log(Level.FINE, "bootOp({0})", new Date(time));
    }

    /**
     * Record the join state.
     */
    void joinStateOp(StoredObject state) {
	joinState = state;
	if (logger.isLoggable(Level.FINE))
	    logger.log(Level.FINE, "joinStateOp()");
    }

    /**
     * This method records a logged write operation. If under a
     * transaction the resource is held in a list for the pending
     * transaction. When committed this method will be called again
     * with the resource and a null transaction id.
     */
    void writeOp(Resource entry, Long txnId ) {
	if (logger.isLoggable(Level.FINE)) { 
	    logger.log(Level.FINE, "writeOp({0},{1})", 
		       new Object[]{entry,txnId});
	}

	if (txnId != null)
	    pendingTxn(txnId).addWrite(entry);
	else
	    entries.put(entry.getCookieAsWrapper(), entry);
    }

    /**
     * This method records a logged take operation. If under a
     * transaction the resource is held in a list for the pending
     * transaction. When committed this method will be called again
     * with the resource and a null transaction id.  
     */
    void takeOp(byte cookie[], Long txnId) {
	if (logger.isLoggable(Level.FINE)) { 
	    logger.log(Level.FINE, "takeOp({0},{1})", 
		       new Object[]{ByteArrayWrapper.toUuid(cookie),txnId});
	}

	if (txnId != null)
	    pendingTxn(txnId).addTake(cookie);
	else
	    entries.remove(new ByteArrayWrapper(cookie));
    }

    /*
     * This method records a logged event registration.
     */
    void registerOp(Registration registration) {
	logger.log(Level.FINE, "registerOp({0})", registration);

	registrations.put(registration.getCookieAsWrapper(), registration);
    }

    /**
     * This method processes a logged renew operation. Renew operations
     * apply to resources passed into writeOp and registerOp.
     */ 
    void renewOp(byte cookie[], long expiration) {
	if (logger.isLoggable(Level.FINE)) { 
	    logger.log(Level.FINE, "renewOp({0},{1})", 
		       new Object[]{ByteArrayWrapper.toUuid(cookie),
				    Long.valueOf(expiration)});
	}
	final ByteArrayWrapper baw = new ByteArrayWrapper(cookie);

	Resource resource;

	if ((resource = (Resource)entries.get(baw)) == null) {
	    // not an entry, try event registrations
	    if ((resource = (Resource)registrations.get(baw)) == null) {

		// No registration either, try transactional writes
		Iterator i = pendingTxns.values().iterator();
		while (i.hasNext()) {
		    if ((resource = ((PendingTxn)i.next()).get(baw)) != null)
			break;
		}
	    }
	}
	if (resource != null)
	    resource.setExpiration(expiration);
    }

    /**
     * This method processes a logged cancel operation. Cancel operations
     * apply to resources passed into writeOp and registerOp.
     */ 
    void cancelOp(byte cookie[]) {
	if (logger.isLoggable(Level.FINE)) { 
	    logger.log(Level.FINE, "cancelOp({0})", 
		       ByteArrayWrapper.toUuid(cookie));
	}
	final ByteArrayWrapper baw = new ByteArrayWrapper(cookie);

	if (entries.remove(baw) == null) {
	    if (registrations.remove(baw) == null) {

		Iterator i = pendingTxns.values().iterator();
		while (i.hasNext()) {
		    if (((PendingTxn)i.next()).remove(baw) != null)
			break;
		}
	    }
	}
    }

    /**
     * This method prepares a pending transaction.
     */
    void prepareOp(Long txnId, StoredObject transaction) {
	logger.log(Level.FINE, "prepareOp({0})", txnId);

	PendingTxn pt = pendingTxn(txnId);
	pt.prepare(transaction);
    }

    /**
     * This method commits a pending transaction.
     */
    void commitOp(Long txnId) {
	logger.log(Level.FINE, "commitOp({0})", txnId);

	PendingTxn pt = pendingTxn(txnId);
	pt.commit(this);
	removePendingTxn(txnId);
    }

    /**
     * This method aborts a pending transaction.
     */
    void abortOp(Long txnId) {
	logger.log(Level.FINE, "abortOp({0})", txnId);

	removePendingTxn(txnId);
    }

    /**
     * This method records the service's top level <code>Uuid</code>
     * @param uuid The service's <code>Uuid</code> represented as a
     *             <code>byte[16]</code>.
     */
    void uuidOp(byte[] uuid) {
	if (logger.isLoggable(Level.FINE)) {
	    logger.log(Level.FINE, "uuidOp({0})", 
		       ByteArrayWrapper.toUuid(uuid));
	}

	topUuid = uuid;
    }

    /**
     * Consume the log files that exist.  If <code>all</code> is
     * <code>true</code>, all found log files will be processed.
     * If <code>log</code> is <code>false</code>, then all but the
     * most recent will be processed; this will prevent the back
     * end from reading the log file that is currently being
     * produced by the front end.
     */
    private void consumeLogs(boolean all) {
	if (!snapshotFile.removeStale()) {
	    // Applying more logs needs a new snapshot, which would make a
	    // third; the logs wait on disk until the older ones can go.
	    logger.log(Level.WARNING,
		"An older snapshot cannot be removed: log files are not " +
		"consumed until it is");
	    return;
	}
	// A log applied to the latest snapshot that could not be removed:
	// retry that before applying more, which would only rewrite a
	// snapshot to find it still held.
	final LogInputFile held = unfinished;
	if (held != null) {
	    if (!held.finished())
		return;
	    unfinished = null;
	}
	Iterator it;
	try {
	    it = LogInputFile.logs(logFileBase, all);
	} catch (IOException e) {
	    final String msg = "couldn't open logs";
	    final InternalSpaceException ise = 
		new InternalSpaceException(msg, e);
	    logger.log(Level.SEVERE, msg , ise);
	    throw ise;
	}

	while (it.hasNext()) {
	    /* Told to stop: no further log. Each log taken up costs a whole
	     * snapshot, and a client decides how many are waiting, since one
	     * call with maxOps entries fills a log. A writer that went through
	     * its whole list first could not be stopped within
	     * maxLogCloseDelay, and destroy() then deleted nothing (review
	     * 2026-12-23 of 5a95ac682). Stopping here leaves a snapshot and
	     * the logs that follow it, as a crash at this point does. Not
	     * while a space starts: it must read every log.
	     */
	    if (!all && consumer.stopRequested())
		return;
	    LogInputFile log = (LogInputFile)it.next();
	    logger.log(Level.FINE, "processing {0})", log);

	    if (log == null)		// file already consumed
		continue;

	    final String logFile = log.toString();
	    boolean snapshotClean;
	    try {
		if (lastLog == null || !lastLog.sameAs(logFile))
		    log.consume(this);
		lastLog = new LastLog(logFile);

		ObjectOutputStream out = snapshotFile.next();

		out.writeInt(SNAPSHOT_VERSION);
		// Born-immutable format marker (JGDMS-STD-006 sec.3 item 5),
		// read back by recoverSnapshot immediately after the version
		// int above.
		out.writeObject(entryFormat);
		out.writeObject(sessionId.get());
		out.writeObject(joinState);
                // Serial form of maps is HashMap, cannot be changed.
		out.writeObject(new HashMap(entries));
		out.writeObject(new HashMap(registrations));
		out.writeObject(new HashMap(pendingTxns));
		out.writeObject(topUuid);
		out.writeObject(lastLog);
		snapshotClean = snapshotFile.commit();
	    } catch (IOException e) {
		final String msg = "error writing snapshot";
		final InternalSpaceException ise = 
		new InternalSpaceException(msg, e);
			logger.log(Level.SEVERE, msg , ise);
		throw ise;
	    }
	    // Logs are deleted strictly oldest first, and only once the
	    // snapshot a restart will choose holds them.  While an older
	    // snapshot remains, a restart recovers that one and not the one
	    // just written, so this log is still needed: keep it.  If the
	    // delete fails the log is kept too.  Either way stop here: any
	    // later log applied and deleted would leave this one to be
	    // replayed alone.  Everything after it stays on disk, in order,
	    // and a restart replays it over the older snapshot; this log is
	    // the one lastLog names, so it is skipped, and not applied twice.
	    if (!snapshotClean || !log.finished()) {
		unfinished = log;
		if (!it.hasNext())
		    return;
		if (!all)
		    return;
		// Recovery cannot go on without the logs that follow: give
		// whatever holds the file open some seconds to let go.
		if (!awaitRelease(log)) {
		    final String msg = "Cannot remove " + logFile + " or the " +
			"older snapshot, and later log files remain to be " +
			"applied; remove what holds them open and restart. " +
			"Do not delete log files: they are still needed";
		    final InternalSpaceException ise =
			new InternalSpaceException(msg);
		    logger.log(Level.SEVERE, msg, ise);
		    throw ise;
		}
	    }
	    unfinished = null;
	}
    }

    /**
     * Retry removing the older snapshot and <code>log</code> for a few
     * seconds.  Only for the pass in <code>setupStore</code>, which nothing
     * else waits on.
     *
     * @return <code>true</code> if both are gone
     */
    private boolean awaitRelease(LogInputFile log) {
	for (int attempt = 0; attempt < 10; attempt++) {
	    if (snapshotFile.removeStale() && log.finished())
		return true;
	    try {
		Thread.sleep(500);
	    } catch (InterruptedException e) {
		Thread.currentThread().interrupt();
		return false;
	    }
	}
	return false;
    }

    /**
     * The log applied to the latest snapshot that could not be removed, or
     * <code>null</code>; the last one applied, so {@link LastLog} names
     * it.  Retried by the next pass and by {@link #close}.
     */
    private volatile LogInputFile unfinished;

    /**
     * This class remembers which log file was the last to be
     * successfully consumed.  If the recovery mechanism reopens this
     * file, then it will skip its contents -- this indicates a crash
     * happened after the contents were committed to the snapshot but
     * before the file was unlinked.  
     */
    private static class LastLog implements Serializable {
	private final String	logFile;
	private final long	timeStamp;

	LastLog(String path) {
	    logFile = path;
	    timeStamp = new File(logFile).lastModified();
	}

	boolean sameAs(String otherPath) {
	    if (!logFile.equals(otherPath))
		return false;
	    return (new File(otherPath).lastModified() == timeStamp);
	}
    }

    /**
     * Log and throw an InternalSpaceException to flag a store
     * recovery problem.
     */
    private InternalSpaceException logAndThrowRecoveryException(
	    String msg, Throwable nested)
    {
	final InternalSpaceException e = 
	    new InternalSpaceException(msg, nested);
	logger.log(Level.SEVERE, msg, e);
	throw e;
    }
}
