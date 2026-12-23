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

import org.apache.river.outrigger.OutriggerServerImpl;

import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.ObjectOutputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import net.jini.space.InternalSpaceException;

/**
 *
 * @author Sun Microsystems, Inc.
 */
class SnapshotFile extends LogFile {
    private volatile RandomAccessFile	snapshotFile = null;// current snapshot file
    private volatile String		fileName = null; // current snapshot file name
    private volatile String		previousFilename = null; // previous snapshot
    private volatile ObjectOutputStream	out;	   // current snapshot stream
    private volatile int			suffix;	   // the current suffix number

    /** Logger for logging persistent store related information */
    private static final Logger logger = 
	Logger.getLogger(OutriggerServerImpl.storeLoggerName);

    /**
     */
    SnapshotFile(String basePath, File[] recover) throws IOException {
	super(basePath);
	ArrayList snapshots = new ArrayList();
	suffix = existingLogs(snapshots);

	// Make sure there are at most two snapshots
	//
	if (snapshots.size() > 2)
	    throw new InternalSpaceException(
		"More than two snapshot files are present");

	// A dummy .0 an earlier release left beside a complete snapshot
	// (it did not track the dummy after a restart in the middle of
	// the first snapshot): the newer is complete, as the older is only
	// deleted when the newer commits. Keep it, and not the dummy.
	//
	if (snapshots.size() == 2 && suffix > 1
		&& ((File)snapshots.get(0)).getName().equals(baseFile + "0")) {
	    if (!deleteLogged((File)snapshots.get(0))) {
		throw new InternalSpaceException("Cannot remove the dummy " +
		    "snapshot " + snapshots.get(0) + "; remove it and restart");
	    }
	    recover[0] = (File)(snapshots.get(1));
	    previousFilename = recover[0].getName();
	}
	// If there are two snapshots, delete the second (newest) one
	//
	else if (snapshots.size() == 2) {
	    File file = (File)snapshots.get(1);
	    // If the partial snapshot stays, the next start would take it
	    // for the older of two and delete the good one.
	    if (!deleteLogged(file)) {
		throw new InternalSpaceException("Cannot remove the partial " +
		    "snapshot " + file + "; remove it and restart");
	    }

	    // if there are two files and suffix==1 then we restarted while
	    // writing the first (real) snapshot file. So report back null
	    // (snapshot.0 is a dummy file) and restart the file numbers.
	    //
	    if (suffix == 1) {
		suffix = 0;
		recover[0] = null;
		// The dummy stays until the next snapshot commits.  Left
		// untracked it would stay for good, and a later restart
		// with two snapshots would delete the good newer one.
		previousFilename = ((File)snapshots.get(0)).getName();
	    } else {
		recover[0] = (File)(snapshots.get(0));
		previousFilename = recover[0].getName();
	    }
	} else if (snapshots.size() == 1) {
	    File file = (File)(snapshots.get(0));
	    previousFilename = file.getName();

	    // If there is one file, and the suffix==0 then we restarted
	    // sometime after the "file.delete()" line above and all that
	    // is left is the dummy .0 snapshot file.
	    //
	    if (suffix == 0)
		recover[0] = null;
	    else
	    	recover[0] = file;

	} else { // (snapshot.size() == 0) also (suffix == -1)

	    // first time, so create a dummy .0 file
	    next();
	    commit();
	    recover[0] = null;
	}
    }

    /**
     * Switch this over to the next path in the list
     */
    ObjectOutputStream next() throws IOException {

	suffix++;			// go to next suffix
	fileName = new StringBuilder(baseFile).append(suffix).toString();
	snapshotFile = new RandomAccessFile(new File(baseDir, fileName), "rw");
	out = new ObjectOutputStream(new LogOutputStream(snapshotFile));
	return out;
    }

    /**
     * Make the snapshot just written the current one and remove the one
     * before it.
     *
     * @return <code>true</code> if no older snapshot remains.  If
     *         <code>false</code> a restart finds two snapshots, takes the
     *         newest for a partial one and recovers the older, so the log
     *         files applied to the newest must be kept until
     *         {@link #removeStale} succeeds.
     */
    synchronized boolean commit() throws IOException {
	if (snapshotFile != null) {
	    try {
		close();   	        // close the stream and the file
	    } catch (IOException ignore) { } // assume this is okay
	}

	// delete previous snapshot file if there was one
	if (previousFilename != null) {
	    stale.add(previousFilename);	// removed just below
	}
	previousFilename = fileName;
	return removeStale();
    }

    /**
     * Retry removing the snapshots a commit could not remove.
     *
     * @return <code>true</code> if no older snapshot remains
     */
    synchronized boolean removeStale() {
	for (java.util.Iterator<String> i = stale.iterator(); i.hasNext(); ) {
	    if (deleteLogged(new File(baseDir, i.next()))) {
		i.remove();
	    }
	}
	return stale.isEmpty();
    }

    /** Older snapshots that could not be deleted, oldest first. */
    private final java.util.Set<String> stale = new java.util.LinkedHashSet<String>();

    /**
     * Close the log, but don't remove it.
     */
    synchronized void close() throws IOException {
	if (snapshotFile != null) {
	    try {
		out.close();
		snapshotFile.close();
	    } finally {
		snapshotFile = null;
	    }
	}
    }

    /**
     * Override destroy so we can try to close snapshotFile before calling
     * super tries to delete all the files.
     */
    @Override
    List<File> destroy() {
	try {
	    close();
	} catch (Throwable t) {
	    // Don't let failure keep us from deleting the files we can
	}
	return super.destroy();
    }
}
