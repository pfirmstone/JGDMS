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
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The base class for the logging file classes.  This class provides
 * the common functionality, but you should not instantiate it.
 * <p>
 * (Note -- I use <code>protected</code> here as an advisory notice.
 * Clearly, since this is package code, all classes in the package have
 * access, but fields marked <code>protected</code> are expected to be
 * used only by subclasses.  Use good taste.)
 *
 * @author Sun Microsystems, Inc.
 *
 * @see LogOutputFile
 * @see LogInputFile
 */
class LogFile {
    /**
     * The directory in which the log files live.
     */
    protected volatile File baseDir;

    /**
     * The base part of the file name (e.g., <code>"log."</code> for
     * <code>"log.0"</code>, <code>"log.1"</code>, ...)
     */
    protected volatile String baseFile;

    /**
     * The type of log stream
     */
    static final String LOG_TYPE = "LogStore";

    /**
     * The version of the log stream (the highest one known).
     */
    protected static final int LOG_VERSION = 3;

    /** A log entry that records a boot. */
    protected static final byte BOOT_OP		= 1;
    /** A log entry that records the join state. */
    protected static final byte JOINSTATE_OP	= 11;
    /** A log entry that records a <code>write</code>. */
    protected static final byte WRITE_OP	= 2;
    /** A log entry that records a <code>take</code>. */
    protected static final byte TAKE_OP		= 3;
    /** A log entry that records a <code>notify</code>. */
    protected static final byte REGISTER_OP	= 4;
    /** A log entry that records a <code>notify</code>. */
    protected static final byte RENEW_OP	= 5;
    /** A log entry that records a notification and new sequence number. */
    protected static final byte NOTIFIED_OP	= 6;
    /** A log entry that records a <code>cancel</code>. */
    protected static final byte CANCEL_OP	= 7;
    /** A log entry that records a transaction <code>prepare</code>. */
    protected static final byte PREPARE_OP	= 8;
    /** A log entry that records a transaction <code>commit</code>. */
    protected static final byte COMMIT_OP	= 9;
    /** A log entry that records a transaction <code>abort</code>. */
    protected static final byte ABORT_OP	= 10;
    /** A log entry that records the service's <code>Uuid</code>. */
    protected static final byte UUID_OP 	= 12;
    /** A log entry that records a batch <code>write</code>. */
    protected static final byte BATCH_WRITE_OP 	= 13;
    /** A log entry that records a batch <code>take</code>. */
    protected static final byte BATCH_TAKE_OP 	= 14;

    /** Logger for logging persistent store related information */
    private static final Logger logger =
	Logger.getLogger(OutriggerServerImpl.storeLoggerName);

    /** How long destroy() waits before it tries a failed delete again. */
    private static final long RETRY_DELETE_MILLIS = 100;

    /**
     * Create a log file with the given base directory, base file name
     * within the directory.  This is intended only for
     * when you are sure of the exact values -- no modifications are
     * made to the values.
     */
    protected LogFile(File baseDir, String baseFile) {
	this.baseDir = baseDir;
	this.baseFile = baseFile;
    }

    /**
     * Create a log file from the given template.  If
     * <code>basePath</code> has a directory component, it is used as
     * the base directory.  Otherwise the base directory is
     * <code>"."</code>.  If <code>basePath</code> names a directory,
     * the base name will be <code>""</code>.  Otherwise the file
     * component is used as the base, with a "." added at the end if it
     * is not already present.
     */
    protected LogFile(String basePath) throws IOException {
	baseDir = new File(basePath);
	if (baseDir.isDirectory()) {
	    baseFile = "";
	} else {
	    baseFile = baseDir.getName();
	    String pname = baseDir.getParent();
	    if (pname == null)
		pname = ".";
	    baseDir = new File(pname);
	    if (baseFile.charAt(baseFile.length() - 1) != '.')
		baseFile = new StringBuilder(baseFile).append('.').toString();
	}
    }

    /**
     * Fill in a list of existing matching log files, oldest to newest,
     * returning the highest number used as a suffix, or -1 if
     * no files were found.  If two files have the same time, they are
     * sorted by the numeric value of the suffix.
     */
    int existingLogs(Collection files) {
	if (logger.isLoggable(Level.FINE)) {
	    logger.log(Level.FINE, "scanning {0} for {1} baseFile",
		       new Object[]{baseDir, baseFile});
	}

	String[] inDir = baseDir.list();	// directory contents
	TreeMap found = new TreeMap();		// the files we've found
	int highest = -1;			// largest # suffix seen

	// no directory or files (can happen on destroy)
	if (inDir == null)
	    return highest;

    fileLoop:
	for (int f = 0; f < inDir.length; f++) {

	    String name = inDir[f];

	    logger.log(Level.FINE, "checking {0}", name);

	    if (!name.startsWith(baseFile))		// is it one of ours?
		continue;

	    // ensure that there is a numerical suffix
	    int num;
	    try {
		num = Integer.parseInt(name.substring(baseFile.length()));
		if (num > highest)		       // keep track of highest
		    highest = num;
	    } catch (NumberFormatException e) {
		continue fileLoop;		       // can't be one of ours
	    }

	    found.put(Integer.valueOf(num), new File(baseDir, name));
	}

	files.addAll(found.values());
	if (logger.isLoggable(Level.FINE)) {
	    logger.log(Level.FINE, "returning {0} files",
		       Integer.valueOf(files.size()));
	    Iterator it = files.iterator();
	    while (it.hasNext())
		logger.log(Level.FINE, it.next().toString());
	}

	return highest;
    }

    /**
     * Delete <code>file</code>, logging at <code>WARNING</code> if that
     * fails (typically because another process, such as a virus scanner or
     * indexer, holds it open on Windows).  A log or snapshot that stays
     * behind can be applied or recovered again by a later start, so the
     * failure is never silent.
     *
     * @return <code>true</code> if the file no longer exists
     */
    static boolean deleteLogged(File file) {
	IOException failure = null;
	// A scanner or indexer usually lets go within moments.
	for (int attempt = 0; attempt < DELETE_ATTEMPTS; attempt++) {
	    try {
		Files.deleteIfExists(file.toPath());
		return true;
	    } catch (IOException e) {
		failure = e;
	    }
	    if (attempt + 1 < DELETE_ATTEMPTS) {
		try {
		    Thread.sleep(DELETE_PAUSE_MILLIS);
		} catch (InterruptedException ie) {
		    Thread.currentThread().interrupt();
		    break;
		}
	    }
	}
	logger.log(Level.WARNING, new StringBuilder("Could not delete ")
	    .append(file)
	    .append(" (")
	    .append(failure)
	    .append("); it is retried, but a restart while it remains may recover stale state, so it must not be left in place")
	    .toString());
	return false;
    }

    private static final int DELETE_ATTEMPTS = 3;
    private static final long DELETE_PAUSE_MILLIS = 50;

    /**
     * Destroy all log files associated with this stream. A delete that fails
     * is tried once more after a short wait, for a file that something else
     * has open for a moment.
     *
     * @return the files that are still there
     */
    List<File> destroy() {
	if (logger.isLoggable(Level.FINE))
	    logger.log(Level.FINE, "destroy");

	final List<File> files = new ArrayList<File>();
	existingLogs(files);
	return deleteRetrying(files);
    }

    /**
     * As {@link #destroy}, but newest first, stopping at the first file that
     * cannot be deleted, so that what is left is the oldest files with no gap
     * among them. A snapshot and such a run of logs recover to a state the
     * space was in. With a gap, a take or a commit can be recovered without the
     * write or the prepare that it follows.
     *
     * @return the files that are still there, oldest to newest
     */
    List<File> destroyNewestFirst() {
	final List<File> files = new ArrayList<File>();
	existingLogs(files);
	for (int i = files.size() - 1; i >= 0; i--) {
	    if (!deleteRetrying(files.subList(i, i + 1)).isEmpty())
		return new ArrayList<File>(files.subList(0, i + 1));
	}
	return new ArrayList<File>();
    }

    private static List<File> deleteRetrying(List<File> files) {
	List<File> left = delete(files);
	if (!left.isEmpty()) {
	    pause(RETRY_DELETE_MILLIS);
	    left = delete(left);
	}
	for (File file : left) {
	    logger.log(Level.INFO, "Could not delete {0}", file);
	}
	return left;
    }

    /** Deletes the files and returns those that are still there. */
    private static List<File> delete(List<File> files) {
	final List<File> left = new ArrayList<File>();
	for (File file : files) {
	    try {
		if (!file.delete() && file.exists())
		    left.add(file);
	    } catch (SecurityException e) {
		logger.log(Level.INFO, new StringBuilder()
		    .append("SecurityException : Could not delete ")
		    .append(file)
		    .toString(), e);
		left.add(file);
	    }
	}
	return left;
    }

    /** Waits. An interrupt does not shorten the wait; the thread stays interrupted. */
    private static void pause(long millis) {
	final long deadline =
	    System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
	boolean interrupted = false;
	long left;
	while ((left = deadline - System.nanoTime()) > 0) {
	    try {
		TimeUnit.NANOSECONDS.sleep(left);
	    } catch (InterruptedException e) {
		interrupted = true;
	    }
	}
	if (interrupted)
	    Thread.currentThread().interrupt();
    }
}
