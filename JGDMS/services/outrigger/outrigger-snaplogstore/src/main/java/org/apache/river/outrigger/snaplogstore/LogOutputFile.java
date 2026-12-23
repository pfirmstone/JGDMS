/*
 * Copyright 2018 peter.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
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

import java.io.File;
import java.io.IOException;
import java.security.AccessControlContext;
import java.security.AccessController;
import java.security.PrivilegedAction;
import java.util.List;
import java.util.Observable;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.jini.id.Uuid;
import org.apache.river.outrigger.LogOps;
import org.apache.river.outrigger.OutriggerServerImpl;
import org.apache.river.outrigger.Teardown;
import org.apache.river.outrigger.proxy.StorableObject;
import org.apache.river.outrigger.proxy.StorableResource;

/**
 * The {@link LogOps} of the snaplogstore. {@link LogOutputFileImpl} writes each
 * record on the calling thread, and the call returns only when that has
 * finished. The space acknowledges an operation when the call returns, so it
 * must not return sooner. The record is then in the log file, and synced where
 * LogOutputFileImpl forces it: writes and takes under a transaction, and
 * cancels by expiry, are synced with a later record.
 * <p>
 * Locking: one lock gives the records a single total order. A caller may hold a
 * monitor (a transaction's, a leased resource's, a watcher's) when it takes
 * the lock, so writing a record must not wait for a monitor that another thread
 * can hold while it calls in here. {@code Txn.store} takes the transaction's
 * monitor, which {@code prepare} already holds. An entry, a registration and
 * a transaction are serialised before the lock is taken, so the lock is not
 * held while their client code runs (see {@code record}). The join state is
 * the exception: it is serialised under the lock (see {@code joinStateOp}),
 * lookup attributes set by an administrator included.
 * <p>
 * Shutdown: {@code close} and {@code destroy} wait a limited time for the lock.
 * If they do not get it, the log takes no further record, its files are left as
 * they are, and the thread that is writing closes the file when it has
 * finished.
 * <p>
 * Failure: an unchecked failure while writing a record, such as an object that
 * cannot be stored, is logged at SEVERE and not thrown, because the server does
 * not expect one. The operation is then acknowledged although it is not in the
 * log. An I/O failure does not come back here: LogOutputFileImpl exits the JVM.
 *
 * @author peter
 */
public class LogOutputFile implements LogOps {
    /** Logger for logging persistent store related information */
    private static final Logger logger = 
	Logger.getLogger(OutriggerServerImpl.storeLoggerName);
    private final LogOutputFileImpl logFile;
    /* Fair: callers are served in arrival order, so a busy space cannot
     * starve one of them.
     */
    private final OwnedLock lock = new OwnedLock();

    /** A fair lock that can say which thread has it, to report one that keeps it. */
    private static final class OwnedLock extends ReentrantLock {
	private static final long serialVersionUID = 1L;

	OwnedLock() {
	    super(true);
	}

	Thread holder() {
	    return getOwner();
	}
    }
    /* Records are written with the permissions of the code that opened the
     * log, not with those of whichever thread calls: a remote call's, or the
     * transaction monitor's.
     */
    private final AccessControlContext context;
    /* Once set, no record is accepted. Set under lock, except when the lock
     * could not be had in time.
     */
    private volatile boolean closed;
    /* How long close() and destroy() wait for the lock. The fair lock serves
     * the records already waiting first, each an append and a sync. The wait
     * is limited because LogOutputFileImpl calls System.exit from inside a
     * record, so with the lock held, and the shutdown hook calls close():
     * without a limit close() never returns there.
     */
    private final long lockWaitMillis;

    LogOutputFile(String basePath, int maxOps, long lockWaitMillis) throws IOException {
	this.logFile = new LogOutputFileImpl(basePath, maxOps);
	this.context = AccessController.getContext();
	this.lockWaitMillis = lockWaitMillis;
    }

    /**
     * Writes one record on this thread, in turn.
     *
     * @throws RejectedExecutionException if the log has been closed
     */
    private void record(Runnable op) {
	record(() -> null, nothing -> op.run());
    }

    /**
     * Serialises a record's objects, then writes the record on this thread,
     * in turn.
     * <p>
     * The objects are serialised before the lock is taken. Serialising a
     * transaction manager or an event listener runs code of that object's
     * class, and the client chooses the object. Under the lock, an object
     * that is slow to serialise, or never returns, would hold up every
     * caller's record and <code>close()</code> (seen 2026-12-22 at 12cd1387c:
     * LogDurabilityCrashRecoveryTest stalled one manager and a write, a take,
     * a prepare and a commit by other callers each waited for it). It is safe
     * to serialise first only where the object cannot change before its record
     * is written: the caller holds its monitor, or no other thread can change
     * it yet. A registration is already in the space's table by then, under a
     * cookie that has not been returned to anyone.
     *
     * @throws RejectedExecutionException if the log has been closed
     */
    private <R> void record(Supplier<R> serialise, Consumer<R> write) {
	Throwable failure = null;
	R serialised = null;
	try {
	    serialised = AccessController.doPrivileged(
		(PrivilegedAction<R>) serialise::get, context);
	} catch (RuntimeException | Error e) {
	    failure = e;
	}
	final R record = serialised;
	lock.lock();
	try {
	    if (closed)
		throw new RejectedExecutionException("The space's log is closed");
	    if (failure == null) {
		try {
		    AccessController.doPrivileged((PrivilegedAction<Void>) () -> {
			write.accept(record);
			return null;
		    }, context);
		} catch (RuntimeException | Error e) {
		    failure = e;
		}
	    }
	} finally {
	    lock.unlock();
	    /* close() or destroy() gave up waiting while this thread had the
	     * lock: the file is left to it to close.
	     */
	    if (closed)
		closeFileIfFree();
	}
	if (failure != null)
	    logger.log(Level.SEVERE,
		"Unexpected failure while persisting Space data", failure);
    }

    @Override
    public void bootOp(long time, long sessionId) {
	record(() -> {
	    logFile.bootOp(time,sessionId);
	});
    }

    /* Serialised under the lock, unlike the other records. The join state is
     * read when it is serialised and its callers (start-up and JoinAdmin
     * calls) hold no monitor from the change to this call. Serialised outside
     * the lock, two changes could be written in the other order and the older
     * state recovered.
     */
    @Override
    public void joinStateOp(StorableObject state) {
	record(() -> {
	    logFile.joinStateOp(state);
	});
    }

    @Override
    public void writeOp(StorableResource entry, Long txnId) {
	record(() -> new Resource(entry),
	    entryRecord -> logFile.writeRecord(entryRecord, txnId));
    }

    @Override
    public void writeOp(StorableResource[] entries, Long txnId) {
	record(() -> LogOutputFileImpl.resources(entries),
	    entryRecords -> logFile.writeRecords(entryRecords, txnId));
    }

    @Override
    public void takeOp(Uuid cookie, Long txnId) {
	record(() -> {
	    logFile.takeOp(cookie, txnId);
	});
    }

    @Override
    public void takeOp(Uuid[] cookies, Long txnId) {
	record(() -> {
	    logFile.takeOp(cookies, txnId);
	});
    }

    @Override
    public void registerOp(StorableResource registration, String type, StorableObject[] templates) {
	record(() -> new Registration(registration, type, templates),
	    registrationRecord -> logFile.registerRecord(registrationRecord));
    }

    @Override
    public void renewOp(Uuid cookie, long expiration) {
	record(() -> {
	    logFile.renewOp(cookie, expiration);
	});
    }

    @Override
    public void cancelOp(Uuid cookie, boolean expired) {
	record(() -> {
	    logFile.cancelOp(cookie, expired);
	});
    }

    @Override
    public void prepareOp(Long txnId, StorableObject transaction) {
	record(() -> new BaseObject(transaction),
	    transactionRecord -> logFile.prepareRecord(txnId, transactionRecord));
    }

    @Override
    public void commitOp(Long txnId) {
	record(() -> {
	    logFile.commitOp(txnId);
	});
    }

    @Override
    public void abortOp(Long txnId) {
	record(() -> {
	    logFile.abortOp(txnId);
	});
    }

    @Override
    public void uuidOp(Uuid uuid) {
	record(() -> {
	    logFile.uuidOp(uuid);
	});
    }
    
    /**
     * Takes the lock in turn, waiting at most <code>lockWaitMillis</code>. An
     * interrupt does not shorten the wait; the thread stays interrupted.
     */
    private boolean lockWithinLimit() {
	final long deadline =
	    System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(lockWaitMillis);
	boolean interrupted = false;
	try {
	    while (true) {
		try {
		    return lock.tryLock(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
		} catch (InterruptedException e) {
		    interrupted = true;
		}
	    }
	} finally {
	    if (interrupted) Thread.currentThread().interrupt();
	}
    }

    /**
     * Closes the file, unless another thread has the lock: a thread that has it
     * for a record calls this again once it has let go, if the log is closed.
     */
    private void closeFileIfFree() {
	if (!lock.tryLock())
	    return;
	try {
	    logFile.close();
	} catch (IOException ex) {
	    logger.log(Level.WARNING, "Unable to close LogFile", ex);
	} finally {
	    lock.unlock();
	}
    }

    /**
     * Stops the log taking records, after those that callers are already
     * waiting to write. The files stay as they are.
     *
     * @return false if the record in progress did not finish in time. The log
     *         takes no further record all the same, and the thread writing it
     *         closes the file when it has finished. Closing or deleting it
     *         before then would give that thread an I/O error, and that exits
     *         the JVM.
     */
    boolean stopRecords() {
	if (!lockWithinLimit()) {
	    Teardown.logStillRunning(logger, lockWaitMillis,
						lock.holder());
	    closed = true;
	    closeFileIfFree();
	    return false;
	}
	try {
	    closed = true;
	} finally {
	    lock.unlock();
	}
	return true;
    }

    /**
     * Closes and deletes the log. Call only after {@link #stopRecords} has
     * returned true.
     *
     * @return the log files that could not be deleted
     */
    List<File> destroy() {
	final List<File> left;
	lock.lock();
	try {
	    left = logFile.destroy();
	} finally {
	    lock.unlock();
	}
	if (left.isEmpty())
	    logger.log(Level.INFO, "Log destroyed");
	return left;
    }
    
    /**
     * Closes the log after the records that callers are already waiting to
     * write. No record is accepted afterwards.
     * <p>
     * If the record in progress does not finish in time, this returns with the
     * file still open and that record unfinished. Records that are waiting, or
     * that come later, are refused with a
     * <code>RejectedExecutionException</code> once it finishes, and its thread
     * then closes the file. If it never finishes, they wait, and the operating
     * system closes the file when the process ends.
     */
    void close() throws IOException {
	if (!stopRecords()) {
	    logger.log(Level.WARNING,
		"A record is still being written; its thread will close the log");
	    return;
	}
	lock.lock();
	try {
	    logFile.close();
	} catch (IOException ex) {
	    logger.log(Level.WARNING, "Unable to close LogFile", ex);
	} finally {
	    lock.unlock();
	}
    }
    
    Observable observable() {
	return logFile.observable();
    }
    
}
