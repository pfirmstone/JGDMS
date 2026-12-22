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

import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.apache.river.constants.TimeConstants;

/**
 * The bounded waits of closing and destroying a space, shared by the server
 * and the snaplogstore. Not for client use: it is public only because the
 * snaplogstore is in another package.
 */
public final class Teardown {

    /** How long destroying waits if <code>maxLogCloseDelay</code> is zero. */
    private static final long ZERO_DELAY_DESTROY_WAIT =
	1 * TimeConstants.MINUTES;

    private Teardown() {
    }

    /**
     * How long destroying a space waits for a thread that must have finished
     * before the store is destroyed. Zero means that closing does not wait.
     * Destroying cannot be the same: a thread only just told to stop may be
     * writing to the log, or the snapshot, and the store is then left.
     *
     * @param maxLogCloseDelay the configured delay, zero or more
     * @return the delay, or a minute if it is zero
     */
    public static long destroyWait(long maxLogCloseDelay) {
	return maxLogCloseDelay > 0 ? maxLogCloseDelay : ZERO_DELAY_DESTROY_WAIT;
    }

    /**
     * Waits for threads to finish, for at most <code>millis</code> for all of
     * them together, not at all if that is zero. This is for a thread that has
     * been told to stop but may be waiting for the log, or for a monitor held
     * by a thread that is, which lasts as long as a record does not finish.
     * Each thread still running when the time is up is logged at WARNING with
     * its stack. An interrupt does not shorten the wait; the calling thread
     * stays interrupted.
     *
     * @param logger where to report a thread that did not finish
     * @param millis the limit, zero or more
     * @param threads the threads; a null element is ignored
     * @return false if one of the threads is still running
     */
    public static boolean joinWithinLimit(Logger logger, long millis,
					  Thread... threads)
    {
	/* Only ever compared by subtraction, so a huge limit is safe. */
	final long deadline =
	    System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
	boolean interrupted = false;
	boolean finished = true;
	for (Thread t : threads) {
	    if (t == null)
		continue;
	    long left;
	    while (t.isAlive() && (left = deadline - System.nanoTime()) > 0) {
		try {
		    TimeUnit.NANOSECONDS.timedJoin(t, left);
		} catch (InterruptedException e) {
		    interrupted = true;
		}
	    }
	    if (t.isAlive()) {
		finished = false;
		logStillRunning(logger, millis, t);
	    }
	}
	if (interrupted)
	    Thread.currentThread().interrupt();
	return finished;
    }

    /**
     * Logs at WARNING, with its stack, a thread that was waited for for
     * <code>millis</code> and is still running. Logs nothing if that is zero,
     * when nothing was waited for, or if <code>t</code> is null.
     *
     * @param logger where to report it
     * @param millis how long it was waited for
     * @param t the thread
     */
    public static void logStillRunning(Logger logger, long millis, Thread t) {
	if (t == null || millis <= 0)
	    return;
	final Throwable stack = new Throwable(new StringBuilder()
	    .append("stack of ").append(t.getName()).toString());
	try {
	    stack.setStackTrace(t.getStackTrace());
	} catch (SecurityException e) {
	    stack.setStackTrace(new StackTraceElement[0]);
	}
	logger.log(Level.WARNING, new StringBuilder()
	    .append(t.getName())
	    .append(" is still running after ")
	    .append(millis)
	    .append(" ms; not waiting for it any longer")
	    .toString(), stack);
    }
}
