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

import java.io.IOException;
import java.security.AccessControlContext;
import java.security.AccessController;
import java.security.PrivilegedAction;
import java.util.Observable;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.jini.id.Uuid;
import org.apache.river.outrigger.LogOps;
import org.apache.river.outrigger.OutriggerServerImpl;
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
 * monitor, which {@code prepare} already holds.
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
    private final LogOps logFile;
    /* Fair: callers are served in arrival order, so a busy space cannot
     * starve one of them.
     */
    private final ReentrantLock lock = new ReentrantLock(true);
    /* Records are written with the permissions of the code that opened the
     * log, not with those of whichever thread calls: a remote call's, or the
     * transaction monitor's.
     */
    private final AccessControlContext context;
    /** Guarded by <code>lock</code>. */
    private boolean closed;

    LogOutputFile(String basePath, int maxOps) throws IOException {
	this.logFile = new LogOutputFileImpl(basePath, maxOps);
	this.context = AccessController.getContext();
    }

    /**
     * Writes one record on this thread, in turn.
     *
     * @throws RejectedExecutionException if the log has been closed
     */
    private void record(Runnable op) {
	Throwable failure = null;
	lock.lock();
	try {
	    if (closed)
		throw new RejectedExecutionException("The space's log is closed");
	    try {
		AccessController.doPrivileged((PrivilegedAction<Void>) () -> {
		    op.run();
		    return null;
		}, context);
	    } catch (RuntimeException | Error e) {
		failure = e;
	    }
	} finally {
	    lock.unlock();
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

    @Override
    public void joinStateOp(StorableObject state) {
	record(() -> {
	    logFile.joinStateOp(state);
	});
    }

    @Override
    public void writeOp(StorableResource entry, Long txnId) {
	record(() -> {
	    logFile.writeOp(entry, txnId);
	});
    }

    @Override
    public void writeOp(StorableResource[] entries, Long txnId) {
	record(() -> {
	    logFile.writeOp(entries, txnId);
	});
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
	record(() -> {
	    logFile.registerOp(registration, type, templates);
	});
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
	record(() -> {
	    logFile.prepareOp(txnId, transaction);
	});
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
    
    /** Closes and deletes the log, waiting up to 30 s for a record in progress. */
    void destroy() {
	boolean locked;
	try {
	    locked = lock.tryLock(30, TimeUnit.SECONDS);
	} catch (InterruptedException ex) {
	    logger.log(Level.INFO, "Interrupted during termination", ex);
	    locked = lock.tryLock();
	    Thread.currentThread().interrupt();
	}
	try {
	    closed = true;
	    ((LogOutputFileImpl) logFile).destroy();
	} finally {
	    if (locked) lock.unlock();
	}
	logger.log(Level.INFO, "Log destroyed");
    }
    
    /** Closes the log after the records that callers are already waiting to write. */
    void close() throws IOException {
	lock.lock();
	try {
	    closed = true;
	    ((LogOutputFileImpl)logFile).close();
	} catch (IOException ex) {
	    logger.log(Level.WARNING, "Unable to close LogFile", ex);
	} finally {
	    lock.unlock();
	}
    }
    
    Observable observable() {
	return ((LogOutputFileImpl) logFile).observable();
    }
    
}
