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

import java.io.Closeable;
import org.apache.river.concurrent.RC;
import org.apache.river.concurrent.Ref;
import org.apache.river.concurrent.Referrer;
import org.apache.river.config.Config;
import org.apache.river.constants.TimeConstants;
import org.apache.river.landlord.Landlord;
import org.apache.river.landlord.LandlordUtil;
import org.apache.river.landlord.LeasedResource;
import org.apache.river.landlord.LeasePeriodPolicy;
import org.apache.river.landlord.FixedLeasePeriodPolicy;
import org.apache.river.landlord.LocalLandlord;
import org.apache.river.landlord.LeaseFactory;
import org.apache.river.logging.Levels;
import org.apache.river.start.lifecycle.LifeCycle;
import org.apache.river.api.util.Startable;

import net.jini.id.Uuid;
import net.jini.id.UuidFactory;
import net.jini.activation.ActivationGroup;

import net.jini.config.Configuration;
import net.jini.config.ConfigurationProvider;
import net.jini.config.ConfigurationException;

import net.jini.export.Exporter;
import net.jini.jeri.BasicJeriExporter;
import net.jini.jeri.tcp.TcpServerEndpoint;

import net.jini.constraint.BasicMethodConstraints;
import net.jini.core.constraint.InvocationConstraints;
import net.jini.core.constraint.MarshallingFormat;
import net.jini.core.constraint.MethodConstraints;
import net.jini.core.constraint.RemoteMethodControl;
import net.jini.security.TrustVerifier;
import net.jini.security.ProxyPreparer;
import net.jini.security.proxytrust.ServerProxyTrust;

import net.jini.activation.ActivationExporter;

import net.jini.core.discovery.LookupLocator;
import net.jini.core.lookup.ServiceID;
import net.jini.core.entry.Entry;
import net.jini.core.event.EventRegistration;
import net.jini.core.event.RemoteEventListener;
import net.jini.core.lease.Lease;
import net.jini.core.lease.LeaseDeniedException;
import net.jini.core.lease.UnknownLeaseException;
import net.jini.core.transaction.CannotJoinException;
import net.jini.core.transaction.CannotNestException;
import net.jini.core.transaction.Transaction;
import net.jini.core.transaction.TransactionException;
import net.jini.core.transaction.UnknownTransactionException;
import net.jini.core.transaction.server.ServerTransaction;
import net.jini.core.transaction.server.TransactionManager;
import net.jini.lookup.entry.ServiceInfo;
import net.jini.space.InternalSpaceException;
import net.jini.space.JavaSpace;

import java.io.IOException;
import java.rmi.NoSuchObjectException;
import java.rmi.RemoteException;
import java.rmi.UnmarshalException;
import net.jini.activation.arg.ActivationID;
import net.jini.activation.arg.ActivationSystem;
import net.jini.activation.arg.ActivationException;
import java.rmi.server.ExportException;
import java.security.AccessControlContext;
import java.security.AccessController;
import java.security.SecureRandom;
import java.security.PrivilegedExceptionAction;
import java.security.PrivilegedActionException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Stack;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.security.auth.Subject;
import javax.security.auth.login.LoginContext;
import javax.security.auth.login.LoginException;
import net.jini.core.transaction.server.TransactionConstants;
import net.jini.export.CodebaseAccessor;
import net.jini.export.CodebaseDigestUtil;
import net.jini.io.MarshalledInstance;
import net.jini.jeri.AtomicDerILFactory;
import net.jini.lookup.ServiceAttributesAccessor;
import net.jini.lookup.ServiceIDAccessor;
import net.jini.lookup.ServiceProxyAccessor;
import org.apache.river.outrigger.proxy.OutriggerServer;
import org.apache.river.outrigger.proxy.AdminProxy;
import org.apache.river.outrigger.proxy.ConstrainableAdminProxy;
import org.apache.river.outrigger.proxy.ParticipantProxy;
import org.apache.river.outrigger.proxy.SpaceProxy2;
import org.apache.river.outrigger.proxy.EntryRep;
import net.jini.space.FilterRejectedException;
import org.apache.river.outrigger.proxy.MatchSetData;
import org.apache.river.outrigger.proxy.ConstrainableParticipantProxy;
import org.apache.river.outrigger.proxy.ConstrainableSpaceProxy2;
import org.apache.river.outrigger.proxy.StorableObject;
import org.apache.river.outrigger.proxy.StorableResource;
import org.apache.river.outrigger.proxy.OutriggerQueryCookie;
import org.apache.river.outrigger.proxy.ProxyVerifier;
import org.apache.river.admin.JavaSpaceAdmin;
import org.apache.river.proxy.CodebaseProvider;

/**
 * A basic implementation of a JavaSpaces<sup>TM</sup> 
 * service. This class is designed for use by both transient and 
 * persistent instances. Persistence is delegated to <code>Store</code>
 * and <code>LogOps</code> objects which handles the details
 * of implementing a particular persistence strategy. If transient
 * a <code>null</code> value is used for the <code>LogOps</code> object.
 * <p>
 * <code>OutriggerServerImpl</code> maintains a list of types of
 * entries it has seen and their subtypes using a
 * <code>TypeTree</code> object.  Each type of entry has an
 * <code>EntryHolder</code> that is stored in the
 * <code>EntryHolderSet</code> object named <code>contents</code>.
 * <p>
 * On <code>write</code>, the written entry's class and superclass are
 * added to the known <code>types</code>, and its <code>EntryRep</code>
 * is added to the space's <code>contents</code>.
 * <p>
 * On <code>read</code>, the <code>find</code> method searches through
 * the entries of its type and subtypes, asking each entry holder if it
 * has an entry that matches the template.  If a match is found, the
 * matching <code>EntryRep</code> is returned.  If none of the
 * appropriate holders has a match, it will return <code>null</code>.
 * <p>
 * On <code>take</code> we also use <code>find</code> with a
 * <code>boolean</code> that says to remove the entry that matches.
 * <p>
 * Notification requires a separate <code>Notifier</code> queue and
 * thread.  When an entry is written, a reference to it is added to the
 * queue of "unexamined entries".  The notifier thread pulls entries
 * off the queue and checks them against registered notification
 * templates.  When it has found all matches for the template, the
 * <code>Notifier</code> thread adds the notifications for this write
 * to its list of undelivered notifications, which it periodically
 * attempts to deliver.
 * <p>
 * On <code>notify</code>, the template is added to the
 * <code>TemplateHolderSet</code> named <code>template</code>.  This
 * stores <code>TemplateHolder</code> objects for each known type.
 * <p>
 * In this implementation, <code>EntryRep</code> ID's are approximate
 * time stamps.
 *
 * @author Sun Microsystems, Inc.
 */
public class OutriggerServerImpl 
    implements OutriggerServer, TimeConstants, LocalLandlord, Recover,
	       ServerProxyTrust, Startable, ServiceProxyAccessor,
	       ServiceAttributesAccessor, ServiceIDAccessor, CodebaseAccessor
{	
    /**
     * Component name we use to find items in the configuration and loggers.
     */
    public final static String COMPONENT_NAME = "org.apache.river.outrigger";

    /** 
     * Logger name for information related to starting/restarting/destroying
     * the service
     */
    static final String lifecycleLoggerName = "org.apache.river.outrigger.lifecycle";
    
    /** Logger name for information related top level operations */
    static final String opsLoggerName = "org.apache.river.outrigger.operations";

    /** Logger name for information related to transactions */
    static final String txnLoggerName = "org.apache.river.outrigger.transactions";

    /** Logger name for information related to leases and leasing */
    static final String leaseLoggerName = "org.apache.river.outrigger.leases";

    /** Logger name for information related to iterators */
    static final String iteratorLoggerName = "org.apache.river.outrigger.iterator";

    /** Logger name for information related to join state */
    static final String joinLoggerName = "org.apache.river.outrigger.join";

    /** Logger name for information related to entry matching */
    static final String matchingLoggerName = "org.apache.river.outrigger.entryMatching";

    /** Logger name for information related to events */
    static final String eventLoggerName = "org.apache.river.outrigger.event";

    /** Logger name for information related to persistence */
    static public final String storeLoggerName = "org.apache.river.outrigger.store";

    /** 
     * Logger for information related to starting/restarting/destroying
     * the service
     */
    static private final Logger lifecycleLogger = 
	Logger.getLogger(lifecycleLoggerName);

    /** Logger for information related to top level operations */
    static private final Logger opsLogger = Logger.getLogger(opsLoggerName);

    /** Logger for information related to transactions */
    static private final Logger txnLogger = Logger.getLogger(txnLoggerName);

    /** Logger for information related to leases and leasing */
    static private final Logger leaseLogger = 
	Logger.getLogger(leaseLoggerName);

    /** Logger for logging information to iterators */
    private static final Logger iteratorLogger = 
	Logger.getLogger(iteratorLoggerName);

    /** Logger for logging information about join state */
    private static final Logger joinLogger = Logger.getLogger(joinLoggerName);

    /**
     * The name of the configuration entry we use to get the
     * the name of the log directory from.
     */
    public static final String PERSISTENCE_DIR_CONFIG_ENTRY =
	"persistenceDirectory";

    /**
     * Reads the <code>maxLogCloseDelay</code> configuration entry: the longest
     * time closing and destroying wait for the log, and for each thread, or
     * set of threads stopped together, that may be waiting for it. The server
     * and the snaplogstore both use it, so it is read here, with one default
     * and one range.
     *
     * @param config the server's configuration
     * @return the delay in milliseconds, zero or more
     * @throws ConfigurationException if the entry is not a non-negative long
     */
    public static long maxLogCloseDelay(Configuration config)
	throws ConfigurationException
    {
	/* 30 s lets a long queue of records, each an append and a sync,
	 * through on a slow disk.
	 */
	return Config.getLongEntry(config, COMPONENT_NAME, "maxLogCloseDelay",
				   30 * SECONDS, 0, Long.MAX_VALUE);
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

    /**
     * List of <code>org.apache.river.outrigger.EntryHolder</code>s for 
     * each specific type.
     */
    private final EntryHolderSet contents;

    /**
     * A list of known subclasses of each class of entry.
     */
    private final TypeTree types = new TypeTree();

    /**
     * A list of hashes to check against class types.
     */
    private final HashMap<String,Long> typeHashes = new HashMap<String,Long>();

    /**
     * Templates for which someone has registered interest
     */
    private final TransitionWatchers templates;

    /**
     * A map from event registration cookies to 
     * <code>EventRegistrationRecord</code> instances
     */
    final private Map<Uuid,LeasedResource> eventRegistrations =
	new ConcurrentHashMap<Uuid,LeasedResource>();

    /**
     * A map from contents result cookies to <code>ContentsQuery</code> objects.
     */
    final private Map<Uuid,LeasedResource> contentsQueries = 
	new ConcurrentHashMap<Uuid,LeasedResource>();

    /**
     * The transactions recovered after restart. This table
     * is cleared after recovery
     */
    private final Map<Long,Txn> recoveredTxns = new ConcurrentHashMap<Long,Txn>();

    /**
     * The transactions in which this space is a participant.
     * Includes broken <code>Txn</code>s.
     */
    private final TxnTable txnTable;

    /**
     * The crash count.  This must be different each boot that forgets
     * (implicitly aborts) pending transactions on shutdown.
     */
    private final long	crashCount = System.currentTimeMillis();

    /**
     * The reaper thread for expired notifications
     *
     * @serial
     */
    private final TemplateReaper templateReaperThread;

    /**
     * The reaper thread for removed entries. 
     * Otherwise the entries are not garbage collected after removal
     * since their "prev" links are never traversed which has the side
     * effect of removing the associated object references.
     *
     * @serial
     */
    private final EntryReaper entryReaperThread;

    /**
     * The reaper thread for expired contents queries
     *
     * @serial
     */
    private final ContentsQueryReaper contentsQueryReaperThread;

    /**
     * Object that recored operations on entries and makes sure they
     * get seen by the watchers in <code>templates</code>.
     */
    private final OperationJournal operationJournal;

    /**
     * The notification object
     *
     * @serial
     */
    private volatile Notifier notifier;

    /** 
     * Object that queues up lease expirations for future logging.
     * Only allocated if we have a store, otherwise left
     * <code>null</code>
     */
    private final ExpirationOpQueue expirationOpQueue;

    /**
     * The monitor for ongoing transactions.
     */
    private final TxnMonitor txnMonitor;

    /**
     * The wrapper that intercepts incoming remote calls for locking
     * purposes and then delegates to us. This is the object that gets
     * exported.
     */
    private final OutriggerServerWrapper serverGate;

    /** Object to notify if we destroy ourselves, may be <code>null</code> */
    private final LifeCycle lifeCycle;

    /**
     * Object we used to export ourselves.
     */
    private final Exporter exporter;

    /**
     * The remote ref (e.g. stub or dynamic proxy) for this
     * server.
     * @serial
     */
    private volatile OutriggerServer ourRemoteRef;

    /**
     * The <code>Uuid</code> for this service. Used in the 
     * <code>SpaceProxy2</code> and <code>AdminProxy</code> to 
     * implement reference equality. We also derive our
     * <code>ServiceID</code> from it.
     */
    private volatile Uuid topUuid = null;

    /**
     * The proxy for this space.
     *
     * @serial
     */
    private volatile SpaceProxy2 spaceProxy;

    /**
     * The admin proxy for this space.
     *
     * @serial
     */
    private volatile AdminProxy adminProxy;

    /**
     * The participant proxy for this space
     *
     * @serial
     */
    private volatile ParticipantProxy participantProxy;

    /**
     * Holds the basis/lower bound for all sequence numbers issued.
     * Sequence numbers are included in the various notifications given
     * by Outrigger. If Outrigger crashes and restarts, the sequence
     * numbers issued by the new invocation must not overlap with those
     * already issued. To ensure this, begin issuing sequence numbers
     * in the new Outrigger process with values far in excess of
     * anything previously issued.
     * <p>
     * For any given invocation of Outrigger, the numbers are "fully
     * ordered."  However, when Outrigger restarts after a crash, the
     * numbers (when compared to the previous invocation) will appear
     * to have a [large] gap.
     * <p>
     * [See the JavaSpaces Service Specification for detail on "fully
     *  ordered".]
     */
    private final AtomicLong sessionId = new AtomicLong();

    /**
     * @return the marshalling format every entry, template, and persisted
     * snapshot for this space instance uses: unconditionally
     * {@link MarshallingFormat#ATOMIC_DER}. Outrigger is DER-only in
     * JGDMS 4.0.0 ({@code SOW-Outrigger-DER-Only-JOSS-Rejection.md},
     * superseding the born-immutable format <em>choice</em> of
     * JGDMS-STD-006 sec.3 item 5 -- there is no born-JOSS Outrigger).
     * The {@code useDerForEntries} configuration entry is retained but
     * reject-if-JOSS: {@link #init} fails loudly at startup if it is set
     * to anything but {@code true} (see init()), and
     * {@link #recoverEntryFormat} refuses any persisted store whose
     * format is not {@code ATOMIC_DER}.
     */
    MarshallingFormat entryFormat() {
	return MarshallingFormat.ATOMIC_DER;
    }

    /**
     * Policy used to create and renew leases on entries
     */
    private final LeasePeriodPolicy entryLeasePolicy;

    /**
     * Policy used to create and renew leases on event registrations
     */
    private final LeasePeriodPolicy eventLeasePolicy;

    /**
     * Policy used to create and renew leases on event contents queries
     */
    private final LeasePeriodPolicy contentsLeasePolicy;

    /**
     * Factory we use to create leases
     */
    private volatile LeaseFactory leaseFactory;

    /**
     * @serial
     */
    private final JoinStateManager joinStateManager = new JoinStateManager();

    /** 
     * Our IDs 64 bits secure random numbers, this is 
     * <code>SecureRandom</code> instance we use to create them.
     */
    private static final SecureRandom idGen = new SecureRandom();

    /** Our activation ID, <code>null</code> if we are not activatable */
    private final ActivationID activationID;

    /** 
     * A prepared reference to the activation system, <code>null</code> if
     * we are not activatable.
     */
    private final ActivationSystem activationSystem;

      
    /**
     * Store - The reference to the persistent store, if any.
     */
    private volatile Store store; 

    /**
     * Log object to record state and operation information. The
     * store provides this object. Will be <code>null</code> if
     * this is a transient server instance.
     */
    private volatile LogOps log = null;

    /** The map of <code>Uuid</code> to active iterations */
    private final Map iterations = 
	Collections.synchronizedMap(new java.util.HashMap());

    /** The login context, for logging out */
    private final LoginContext loginContext;

    /** <code>ProxyPreparer</code> for transaction managers */
    private final ProxyPreparer transactionManagerPreparer;

    /** <code>ProxyPreparer</code> for event listeners */
    private final ProxyPreparer listenerPreparer;

    /** 
     * <code>ProxyPreparer</code> for transaction managers 
     * that get recovered from the store. <code>null</code> if
     * this is not a persistent space.
     */
    private final ProxyPreparer recoveredTransactionManagerPreparer;

    /** 
     * <code>ProxyPreparer</code> for event listeners
     * that get recovered from the store. <code>null</code> if
     * this is not a persistent space.
     */
    private final ProxyPreparer recoveredListenerPreparer;

    /** Max number of entries to return in a next call */
    private final int nextLimit;

    /** Max number of entries to return in a take multiple call */
    private final int takeLimit;

    /**
     * When destroying the space, how long to wait for a clean
     * unexport (which allows the destroy call to return) before
     * giving up calling <code>unexport(true)</code>
     */
    private final long maxUnexportDelay;

    /**
     * How long closing and destroying the space wait for the threads they
     * stop, see {@link #maxLogCloseDelay(Configuration)}. A space that is not
     * persistent has it too: its threads can be held without a log.
     */
    private final long maxLogCloseDelay;

    /**
     * Length of time to sleep between unexport attempts
     */
    private final long unexportRetryDelay;
    
    // Synchronized access with thisl
    private boolean started = false;
    /** Temporary start state Object variables set to null after start */
    private Configuration config;
    private Thread starter;
    private Throwable thrown;
    private Exception except;
    private boolean persistent;
    private final long maxServerQueryTimeout;
    private final AccessControlContext context;
    private String codebase;
    private String certFactoryType;
    private String certPathEncoding;
    private byte[] encodedCerts;
    private byte[] codebaseDigestFlat;
    private int[]  codebaseDigestOffsets;
    private String codebaseDigestAlgorithm;

    /**
     * Create a new <code>OutriggerServerImpl</code> server (possibly a
     * new incarnation of an activatable one).
     *
     * @param activationID of the server, may be null.
     * @param lifeCycle the object to notify when this
     *                  service is destroyed, may be null.
     * @param configArgs set of strings to be used to obtain a
     *                   <code>Configuration</code>.
     * @param persistent If <code>true</code> will throw an 
     *                   <code>ConfigurationException</code>
     *                   if there is no persistence directory or
     *                   store specified in the configuration.
     * @param wrapper    the wrapper that intercepts 
     *                   incoming remote calls before delegating
     *                   them to <code>this</code>.
     * @throws IOException if there is problem recovering data
     *         from disk, exporting the server, or unpacking 
     *         <code>data</code>.
     * @throws ConfigurationException if the <code>Configuration</code> is 
     *         malformed.
     * @throws ActivationException if activatable and there
     *         is a problem getting a reference to the activation system.
     * @throws LoginException if the <code>loginContext</code> specified
     *         in the configuration is non-null and throws 
     *         an exception when login is attempted.  
     */
    OutriggerServerImpl(final ActivationID activationID, LifeCycle lifeCycle,
			String[] configArgs, final boolean persistent,
			final OutriggerServerWrapper wrapper) 
	throws IOException, ConfigurationException, LoginException,
	       ActivationException
    {	
	this.lifeCycle = lifeCycle;
	this.serverGate = wrapper;
        this.persistent = persistent;
        InitHolder h = null;
        LoginContext loginContext = null;
	try {
	    final Configuration config = 
		ConfigurationProvider.getInstance(configArgs,
						  getClass().getClassLoader());
            this.config = config;
	    loginContext = (LoginContext) config.getEntry(
		COMPONENT_NAME, "loginContext", LoginContext.class, null);
	    if (loginContext == null) {
		h = init(config, persistent, activationID);
	    } else {
		loginContext.login();
		try {
		    h = Subject.callAs(
			loginContext.getSubject(),
			() -> init(config, persistent, activationID));
		} catch (CompletionException e) {
		    throw e.getCause();
		}
	    }
	} catch (IOException e) {
	    unwindConstructor(e);
	    except = e;
	} catch (ConfigurationException e) {
	    unwindConstructor(e);
	    except = e;
	} catch (LoginException e) {
	    unwindConstructor(e);
	    except = e;	    
	} catch (RuntimeException e) {
	    unwindConstructor(e);
	    except = e;
	} catch (Throwable e) {
	    unwindConstructor(e);
            thrown = e;
	}
        if (thrown == null && except == null) {
            lifecycleLogger.log(Level.INFO, "Outrigger server started: {0}", this);
            this.loginContext = loginContext;
            this.activationID = h.activationID;
            txnMonitor = h.txnMonitor;
            activationSystem = h.activationSystem;
            transactionManagerPreparer = h.transactionManagerPreparer;
            listenerPreparer = h.listenerPreparer;
	    this.codebase = h.codebase;
	    this.certFactoryType = h.certFactoryType;
	    this.certPathEncoding = h.certPathEncoding;
	    this.encodedCerts = h.encodedCerts.clone();
            {
                CodebaseDigestUtil.Result dr = null;
                try {
                    dr = CodebaseDigestUtil.compute(getClassAnnotation(), "SHA-256");
                } catch (java.io.IOException e) {
                    lifecycleLogger.log(java.util.logging.Level.WARNING,
                            "OutriggerServerImpl: could not pre-compute codebase digest", e);
                }
                codebaseDigestFlat      = dr != null ? dr.getFlatDigest()  : null;
                codebaseDigestOffsets   = dr != null ? dr.getOffsets()     : null;
                codebaseDigestAlgorithm = dr != null ? dr.getAlgorithm()   : null;
            }
            exporter = h.exporter;
            contents = h.contents;
            templates = h.templates;
            operationJournal = h.operationJournal;
            expirationOpQueue = h.expirationOpQueue;
            recoveredTransactionManagerPreparer = h.recoveredTransactionManagerPreparer;
            recoveredListenerPreparer = h.recoveredListenerPreparer;
            txnTable = h.txnTable;
            entryLeasePolicy = h.entryLeasePolicy;
            eventLeasePolicy = h.eventLeasePolicy;
            contentsLeasePolicy = h.contentsLeasePolicy;
            nextLimit = h.nextLimit;
            takeLimit = h.takeLimit;
            maxUnexportDelay = h.maxUnexportDelay;
            maxLogCloseDelay = h.maxLogCloseDelay;
            unexportRetryDelay = h.unexportRetryDelay;
            templateReaperThread = h.templateReaperThread;
            entryReaperThread = h.entryReaperThread;
            contentsQueryReaperThread = h.contentsQueryReaperThread;
            starter = h.starter;
            maxServerQueryTimeout = h.maxServerQueryTimeout;
            context = h.context;
        } else {
            lifecycleLogger.log(Level.SEVERE, "Failed to construct Outrigger server", except == null ? thrown : except);
            this.loginContext = null;
            this.activationID = null;
            txnMonitor = null;
            activationSystem = null;
            transactionManagerPreparer = null;
            listenerPreparer = null;
            exporter = null;
            ourRemoteRef = null;
            contents = null;
            templates = null;
            operationJournal = null;
            expirationOpQueue = null;
            recoveredTransactionManagerPreparer = null;
            recoveredListenerPreparer = null;
            txnTable = null;
            leaseFactory = null;
            entryLeasePolicy = null;
            eventLeasePolicy = null;
            contentsLeasePolicy = null;
            nextLimit = 0;
            takeLimit = 0;
            maxUnexportDelay = 0;
            maxLogCloseDelay = 0;
            unexportRetryDelay = 0;
            notifier = null; 
            templateReaperThread = null;
            entryReaperThread = null;
            contentsQueryReaperThread = null;
            starter = null;
            maxServerQueryTimeout = 0;
            context = null;
        }
    }
    
    public void start() throws IOException, ConfigurationException, LoginException {
        // Threads are created with login context if it exists, but started in
        // privileged context.
        synchronized (this){
            if (started) return;
            started = true;
        }
        if (thrown != null) throw (Error) thrown;
        if (except != null){
            if (except instanceof IOException) throw (IOException) except;
            else if (except instanceof ConfigurationException) throw (ConfigurationException) except;
            else if (except instanceof LoginException) throw (LoginException) except;
            else if (except instanceof RuntimeException) throw (RuntimeException) except;
        }
   
        try {
            AccessController.doPrivileged(new PrivilegedExceptionAction(){

                @Override
                public Object run() throws ExportException, ConfigurationException, IOException {
		    // Register shutdown hook for graceful shutdown of persistant state.
		    Runtime.getRuntime().addShutdownHook(new Thread(new Runnable(){

			@Override
			public void run() {
			    // Clean up and rethrow.
			    lifecycleLogger.log(Level.INFO, 
				"JVM Shutdown, Outrigger server attempting graceful shutdown");
			    
			    serverGate.rejectCalls(
				new NoSuchObjectException("Service is shutting down, try again later"));

			     // If we created a JoinStateManager,
			    try {
				joinStateManager.destroy();
			    } catch (Throwable t) {
				// Ignore and go on
			    }

			    if (expirationOpQueue != null)
				expirationOpQueue.terminate();

			    if (txnMonitor != null) {
				try {
				    txnMonitor.destroy(maxLogCloseDelay);
				} catch (Throwable t) {
				    // Ignore and go on
				}
			    }

			    // Interrupt and join independent threads
			    if (notifier != null) {
				try {
				    notifier.terminate();
				} catch (Throwable t) {
				    // Ignore and go on
				}
			    }

			    if (operationJournal != null) {
				try {
				    operationJournal.terminate();
				} catch (Throwable t) {
				    // Ignore and go on
				}	       
			    }

			    unwindReapers();

			    // Close (but do not destroy) the store
			    if (store != null) {
				try {
				    store.close();
				} catch (Throwable t) {
				    // Ignore and go on
				}
			    }
			}
			
		    }));
                            // This takes a while the first time, so let's get it going
                    txnMonitor.start();
                    starter.start();

                    // Get store from configuration
                    if (persistent) {
                        store = (Store)Config.getNonNullEntry(config,
                                                              COMPONENT_NAME,
                                                              "store", Store.class);
                        expirationOpQueue.start();
                    }
                    // If we have a store, recover the log
                    if (store != null) {
                        log = store.setupStore(OutriggerServerImpl.this,
                            entryFormat().getFormat());

                        // Record this boot
                        //
                        log.bootOp(System.currentTimeMillis(), getSessionId());
                        recoverTxns();
                    } else if (activationID != null || persistent) {
                        /* else we don't have a store, if we need one complain
                         * will be logged by constructor
                         */
                        throw new ConfigurationException(new StringBuilder()
                            .append("Must provide for a ")
                            .append("store for component ")
                            .append(COMPONENT_NAME)
                            .append(", by providing ")
                            .append("valid values for the store or ")
                            .append(PERSISTENCE_DIR_CONFIG_ENTRY)
                            .append(" entries if creating ")
                            .append(" a persistent space")
                            .toString());
                    }

                    /* Now that we have recovered any store we have, create a
                     * Uuid if there was not one in the store.
                     */
                    if (topUuid == null) {
                        topUuid = UuidFactory.generate();
                        if (log != null)
                            log.uuidOp(topUuid);
                    }

                    /* Export ONLY after successful store recovery (board
                     * fix, SOW-Outrigger-DER-Only-JOSS-Rejection sec.3
                     * item 2): a store refused by the recovery format
                     * guard (or any other recovery failure) must never
                     * have had a live JERI endpoint -- fail-loud is only
                     * realized when it is also fail-clean. Nothing in
                     * store recovery needs the exported reference (the
                     * proxies and lease factory are constructed below,
                     * after export), and this ordering matches the
                     * classic recover-then-export service startup shape
                     * for all three variants (transient: store == null,
                     * nothing changes; persistent; activatable: the
                     * ActivationExporter registers with the activation
                     * group here instead of before recovery).
                     */
                    ourRemoteRef = (OutriggerServer) exporter.export(serverGate);

                    // Always constrainable; fail closed when the server was not
                    // exported with a constrainable endpoint.  The constrainable
                    // proxies are the only concrete wire forms (their plain bases
                    // are abstract), so a client can never be handed a proxy that
                    // silently dropped its security constraints.
                    if (!(ourRemoteRef instanceof RemoteMethodControl)) {
                        throw new IllegalStateException(
                            new StringBuilder()
                                .append("service must be exported with a constrainable ")
                                .append("endpoint: server does not implement ")
                                .append("RemoteMethodControl")
                                .toString());
                    }
                    /* Belt-and-braces (DER-only, JGDMS 4.0.0): the born
                     * entryFormat() below is what actually drives
                     * entry/template marshalling (the non-droppable
                     * source of truth -- see ConstrainableSpaceProxy2
                     * /ConstrainableAdminProxy#setConstraints). This
                     * initial MethodConstraints is an *additional*,
                     * independently-enforced wire-layer requirement: it
                     * makes the exported OutriggerServer reference itself
                     * require MarshallingFormat.ATOMIC_DER, so the JERI
                     * invocation layer (AtomicDerILFactory, see init()
                     * above) fails loud with
                     * UnsupportedConstraintException for a genuinely
                     * DER-incapable legacy client, rather than only relying
                     * on the client-side proxy field.
                     */
                    final MethodConstraints initialConstraints =
                        new BasicMethodConstraints(
                            new InvocationConstraints(MarshallingFormat.ATOMIC_DER, null));
                    spaceProxy = new ConstrainableSpaceProxy2(ourRemoteRef, topUuid,
                        maxServerQueryTimeout, entryFormat(), initialConstraints);
                    adminProxy =
                        new ConstrainableAdminProxy(ourRemoteRef, topUuid,
                            entryFormat(), initialConstraints);
                    participantProxy =
                        new ConstrainableParticipantProxy(ourRemoteRef, topUuid, initialConstraints);

                    leaseFactory = new LeaseFactory(ourRemoteRef, topUuid);

                    /* Kick off independent threads. */

                    // start the JoinStateManager
                    joinStateManager.startManager(config, log, spaceProxy,
                        new ServiceID(topUuid.getMostSignificantBits(),
                                      topUuid.getLeastSignificantBits()),
                        attributesFor());
                    // Notifier uses TaskManager, which doesn't start threads until given tasks.
                    notifier = new Notifier(spaceProxy, recoveredListenerPreparer, config);
                    operationJournal.start();
                    templateReaperThread.start(); 
                    entryReaperThread.start(); 
                    contentsQueryReaperThread.start();
                    return null;
                }
                
            }, context);
            
        } catch (PrivilegedActionException ex) {
            Exception e = ex.getException();
            // Clean up and rethrow.
            lifecycleLogger.log(Level.SEVERE, "Failed to start Outrigger server", e);
            cleanupFailedStart();
            if (e instanceof IOException) throw (IOException) e;
            else if (e instanceof ConfigurationException) throw (ConfigurationException) e;
            else if (e instanceof LoginException) throw (LoginException) e;
            else if (e instanceof RuntimeException) throw (RuntimeException) e;
        } catch (RuntimeException e) {
            /* Fail-clean for unchecked failures too (board fix,
             * SOW-Outrigger-DER-Only-JOSS-Rejection sec.3 item 2):
             * doPrivileged only wraps CHECKED exceptions in
             * PrivilegedActionException -- an unchecked throw from inside
             * the startup action (e.g. a recovery failure surfaced as
             * InternalSpaceException) propagates directly and would
             * otherwise bypass the cleanup entirely, leaving a live
             * endpoint and running non-daemon threads.
             */
            lifecycleLogger.log(Level.SEVERE, "Failed to start Outrigger server", e);
            cleanupFailedStart();
            throw e;
        } catch (Error e) {
            /* F3 hardening (U1a review follow-up, routed to U1b): an Error
             * thrown from inside the startup action (e.g. a LinkageError
             * resolving a store or exporter class) propagates from
             * doPrivileged unwrapped and used to bypass cleanupFailedStart
             * entirely, exactly like the RuntimeException case above.
             * Post-reordering (export only after successful store recovery)
             * the endpoint cannot leak, but non-daemon threads (txnMonitor,
             * starter, reapers) still can. Clean up, then ALWAYS rethrow the
             * original Error unchanged -- never swallow an Error; a cleanup
             * failure is attached as a suppressed exception rather than
             * masking it.
             */
            lifecycleLogger.log(Level.SEVERE, "Failed to start Outrigger server", e);
            try {
                cleanupFailedStart();
            } catch (Throwable cleanupFailure) {
                e.addSuppressed(cleanupFailure);
            }
            throw e;
        } finally {
            config = null;
            starter = null;
            except = null;
            thrown = null;
        }
    }

    /**
     * Undo everything a failed {@link #start} may have done, whichever
     * point it failed at: unexport the endpoint (if it was ever
     * exported), destroy/terminate every helper with a non-daemon
     * thread, and close (but do not destroy) the store. Shared by the
     * checked ({@code PrivilegedActionException}) and unchecked
     * ({@code RuntimeException}) failure paths so no startup failure can
     * bypass it -- a refusal that leaves a live endpoint or running
     * threads behind is not fail-clean.
     */
    private void cleanupFailedStart() {
        unwindExporter(ourRemoteRef, exporter);

         // If we created a JoinStateManager,
        try {
            joinStateManager.destroy();
        } catch (Throwable t) {
            // Ignore and go on
        }

        if (expirationOpQueue != null)
            expirationOpQueue.terminate();

        if (txnMonitor != null) {
            try {
                txnMonitor.destroy(maxLogCloseDelay);
            } catch (Throwable t) {
                // Ignore and go on
            }
        }

        // Interrupt and join independent threads
        if (notifier != null) {
            try {
                notifier.terminate();
            } catch (Throwable t) {
                // Ignore and go on
            }
        }

        if (operationJournal != null) {
            try {
                operationJournal.terminate();
            } catch (Throwable t) {
                // Ignore and go on
            }
        }

        unwindReapers();

        // Close (but do not destroy) the store
        if (store != null) {
            try {
                store.close();
            } catch (Throwable t) {
                // Ignore and go on
            }
        }
    }

    @Override
    public Entry[] getServiceAttributes() throws IOException {
	return getLookupAttributes();
    }

    @Override
    public ServiceID serviceID() throws IOException {
	return new ServiceID(topUuid.getMostSignificantBits(),
			    topUuid.getLeastSignificantBits());
    }

    @Override
    public String getClassAnnotation() throws IOException {
	return "".equals(codebase) ? 
		CodebaseProvider.getClassAnnotation(OutriggerServer.class) 
		: codebase;
    }

    @Override
    public String getCertFactoryType() throws IOException {
	return certFactoryType;
    }

    @Override
    public String getCertPathEncoding() throws IOException {
	return certPathEncoding;
    }

    @Override
    public byte[] getEncodedCerts() throws IOException {
	return encodedCerts.clone();
    }

    @Override
    public String getCodebaseDigestAlgorithm() throws IOException {
        return codebaseDigestAlgorithm;
    }

    @Override
    public byte[] getCodebaseDigest() throws IOException {
        byte[] d = codebaseDigestFlat;
        return d != null ? d.clone() : null;
    }

    @Override
    public int[] getDigestOffsets() throws IOException {
        int[] o = codebaseDigestOffsets;
        return o != null ? o.clone() : null;
    }

    private static class InitHolder {
        ActivationID activationID;
        TxnMonitor txnMonitor;
        ActivationSystem activationSystem;
        ProxyPreparer transactionManagerPreparer;
        ProxyPreparer listenerPreparer;
        Exporter exporter;
        EntryHolderSet contents;
        TransitionWatchers templates;
        OperationJournal operationJournal;
        ExpirationOpQueue expirationOpQueue;
        ProxyPreparer recoveredTransactionManagerPreparer;
	ProxyPreparer recoveredListenerPreparer;
        TxnTable txnTable;
        LeasePeriodPolicy entryLeasePolicy;
        LeasePeriodPolicy eventLeasePolicy;
        LeasePeriodPolicy contentsLeasePolicy;
        int nextLimit;
        int takeLimit;
        long maxUnexportDelay;
        long maxLogCloseDelay;
        long unexportRetryDelay;
        TemplateReaper templateReaperThread;
        EntryReaper entryReaperThread;
        ContentsQueryReaper contentsQueryReaperThread;
        Thread starter;
        long maxServerQueryTimeout;
        AccessControlContext context;
	private String codebase;
	private String certFactoryType;
	private String certPathEncoding;
	private byte[] encodedCerts;
    }

    /**
     * The bulk of the work for creating an
     * <code>OutriggerServerImpl</code> server.  Anything that needs
     * to be done with a subject is done by this method.  Assumes the
     * <code>serverGate</code> and <code>activationID</code> fields have
     * been set.
     * 
     * @param config     The configuration being used to configure
     *                   this server.
     * @param persistent If <code>true</code> will throw an 
     *                   <code>ConfigurationException</code>
     *                   if there is no persistence directory or
     *                   store specified in the configuration.
     * 
     * @throws IOException if there is problem recovering data
     *         from disk, exporting the server, or unpacking 
     *         <code>data</code>.
     * @throws ConfigurationException if the <code>Configuration</code> is 
     * malformed.  */
    private InitHolder init(Configuration config, 
			    boolean persistent,
			    ActivationID activationID) 
    	throws IOException, ConfigurationException, ActivationException
    {
        InitHolder h = new InitHolder();
        h.context = AccessController.getContext();
        
            h.txnMonitor = new TxnMonitor(this, config, h.context);
            /* Get the activation related preparers we need */

            // Default do nothing preparer
            final ProxyPreparer defaultPreparer = 
                new net.jini.security.BasicProxyPreparer();

            if (activationID != null) {
                final ProxyPreparer aidPreparer = 
                    (ProxyPreparer)Config.getNonNullEntry(config,
                        COMPONENT_NAME, "activationIdPreparer",
                        ProxyPreparer.class, defaultPreparer);

                final ProxyPreparer aSysPreparer =
                    (ProxyPreparer)Config.getNonNullEntry(config,
                         COMPONENT_NAME, "activationSystemPreparer",
                         ProxyPreparer.class, defaultPreparer);

                h.activationID = 
                    (ActivationID)aidPreparer.prepareProxy(activationID);
                h.activationSystem =
                    (ActivationSystem)aSysPreparer.prepareProxy(
                        net.jini.activation.ActivationGroup.getSystem());
            }


            // The preparers that all outrigger's need
            h.transactionManagerPreparer = 
                (ProxyPreparer)Config.getNonNullEntry(config, 
                    COMPONENT_NAME, "transactionManagerPreparer",
                    ProxyPreparer.class, defaultPreparer);

            h.listenerPreparer = 
                (ProxyPreparer)Config.getNonNullEntry(config, 
                    COMPONENT_NAME, "listenerPreparer",
                    ProxyPreparer.class, defaultPreparer);
	    
	    /* CodebaseAccessor configuration */
	    
	    h.codebase = Config.getNonNullEntry(config, COMPONENT_NAME,
		    "Codebase_Annotation", String.class, "");
	    h.certFactoryType = Config.getNonNullEntry(config, COMPONENT_NAME,
		    "Codebase_CertFactoryType", String.class, "X.509");
	    h.certPathEncoding = Config.getNonNullEntry(config, COMPONENT_NAME,
		    "Codebase_CertPathEncoding", String.class, "PkiPath");
	    h.encodedCerts = Config.getNonNullEntry(config, COMPONENT_NAME,
		    "Codebase_Certs", byte[].class, new byte[0]);

	    /* Outrigger is DER-only in JGDMS 4.0.0
	     * (SOW-Outrigger-DER-Only-JOSS-Rejection.md sec.9.1): the
	     * useDerForEntries configuration entry is RETAINED so a stale
	     * JOSS deployment configuration surfaces as an explicit,
	     * actionable refusal at startup -- never a silently ignored
	     * setting -- but the only accepted value is true (the default).
	     */
	    final boolean useDerForEntries =
		((Boolean) Config.getNonNullEntry(config, COMPONENT_NAME,
		    "useDerForEntries", boolean.class, Boolean.TRUE))
		    .booleanValue();
	    if (!useDerForEntries) {
		throw new ConfigurationException(
		    new StringBuilder()
		        .append("Configuration entry ")
		        .append(COMPONENT_NAME)
		        .append(".useDerForEntries is set to false, but Outrigger is ")
		        .append("ATOMIC_DER-only in JGDMS 4.0.0: the legacy JOSS ")
		        .append("marshalling format has been withdrawn ")
		        .append("(SOW-Outrigger-DER-Only-JOSS-Rejection.md). Remove ")
		        .append("the entry or set it to true. A populated JOSS-era ")
		        .append("store cannot be started by this release; convert it ")
		        .append("offline first.")
		        .toString());
	    }

            /* Export the server. */

            // Get the exporter

            /* What we use for the default (or in the default activatable case
             * what we make the underlying exporter).
	     * Use the ClassLoader of the proxy bundle, the ActivationExporter
	     * will use this also, from the passed in basicExporter.
	     *
	     * DER-only (decision 2 of SOW-Outrigger-DER-Only-JOSS-Rejection):
	     * the default exporter's invocation layer factory is
	     * unconditionally AtomicDerILFactory -- belt-and-braces
	     * alongside the born-format field on the exported proxies: the
	     * JERI wire layer itself (BasicInvocationHandler/Dispatcher's
	     * existing MarshallingFormat enforcement) fails loud with
	     * UnsupportedConstraintException for a genuinely DER-incapable
	     * legacy client, rather than only relying on the client-side
	     * proxy field.
             */
            Exporter deployerExporter = null;
            try {
                deployerExporter = (activationID == null)
                    ? (Exporter) config.getEntry(
                        COMPONENT_NAME, "serverExporter", Exporter.class)
                    : (Exporter) config.getEntry(
                        COMPONENT_NAME, "serverExporter", Exporter.class,
                        Configuration.NO_DEFAULT, activationID);
                if (deployerExporter == null) {
                    throw new ConfigurationException(
                        new StringBuilder()
                            .append("entry for component ")
                            .append(COMPONENT_NAME)
                            .append(", name serverExporter cannot be null")
                            .toString());
                }
            } catch (net.jini.config.NoSuchEntryException e) {
                // No deployer override: fall through to the default below.
            }
            if (deployerExporter != null) {
                /* Deployer-override vector (SOW-Outrigger-DER-Only
                 * sec.2.2): a deployer-supplied "serverExporter" entry
                 * replaces the default exporter wholesale, which could
                 * silently reintroduce a JOSS invocation layer against
                 * decision 2. Best-effort startup check:
                 *
                 *   - CAN catch: a BasicJeriExporter whose
                 *     InvocationLayerFactory is not an AtomicDerILFactory
                 *     (the common misconfiguration -- e.g. a stale config
                 *     still naming BasicILFactory or AtomicILFactory).
                 *     This is a hard ConfigurationException, before
                 *     anything is exported.
                 *   - CANNOT catch: any other Exporter implementation
                 *     (including a deployer-supplied ActivationExporter,
                 *     which exposes no getter for its underlying exporter,
                 *     or a custom wrapper). An arbitrary Exporter is
                 *     opaque; for those we log a loud WARNING naming the
                 *     residual risk. The independent backstops still hold
                 *     either way: the exported proxies' born entryFormat
                 *     field drives all entry/template marshalling, the
                 *     proxies' initial MethodConstraints require
                 *     ATOMIC_DER, and the recovery guard refuses any
                 *     non-DER store.
                 */
                if (deployerExporter instanceof BasicJeriExporter) {
                    net.jini.jeri.InvocationLayerFactory ilf =
                        ((BasicJeriExporter) deployerExporter)
                            .getInvocationLayerFactory();
                    if (!(ilf instanceof AtomicDerILFactory)) {
                        throw new ConfigurationException(
                            new StringBuilder()
                                .append("Configuration entry ")
                                .append(COMPONENT_NAME)
                                .append(".serverExporter supplies a BasicJeriExporter ")
                                .append("whose invocation layer factory (")
                                .append((ilf == null ? "null" : ilf.getClass().getName()))
                                .append(") is not an AtomicDerILFactory. Outrigger is ")
                                .append("ATOMIC_DER-only in JGDMS 4.0.0 ")
                                .append("(SOW-Outrigger-DER-Only-JOSS-Rejection.md); ")
                                .append("export with AtomicDerILFactory.")
                                .toString());
                    }
                } else {
                    lifecycleLogger.log(Level.WARNING,
                        new StringBuilder()
                            .append("Configuration entry {0}.serverExporter supplies a ")
                            .append("custom Exporter ({1}) that cannot be introspected ")
                            .append("for its invocation layer. Outrigger is ")
                            .append("ATOMIC_DER-only in JGDMS 4.0.0: the deployer is ")
                            .append("responsible for ensuring this exporter uses ")
                            .append("AtomicDerILFactory (or an equivalent DER ")
                            .append("invocation layer); a JOSS invocation layer here ")
                            .append("would violate the DER-only contract ")
                            .append("(SOW-Outrigger-DER-Only-JOSS-Rejection.md).")
                            .toString(),
                        new Object[]{COMPONENT_NAME,
                                     deployerExporter.getClass().getName()});
                }
                h.exporter = deployerExporter;
            } else {
                /* Default exporter, constructed LAZILY -- only when no
                 * deployer override exists -- so supplying a
                 * serverExporter never touches TcpServerEndpoint's
                 * class initialization.
                 */
                final Exporter basicExporter =
                    new BasicJeriExporter(TcpServerEndpoint.getInstance(0),
                        new AtomicDerILFactory(null, null,
                            OutriggerServer.class.getClassLoader()),
                        false, true);
                h.exporter = (activationID == null)
                    ? basicExporter
                    : new ActivationExporter(activationID, basicExporter);
            }

            // Create our top level proxy
            h.maxServerQueryTimeout =
                Config.getLongEntry(config, COMPONENT_NAME, 
                    "maxServerQueryTimeout", Long.MAX_VALUE, 1, Long.MAX_VALUE);

            /* Initialize various fields that will be filled in during
             * log recovery.
             */
            h.contents = new EntryHolderSet(this);
            h.templates = new TransitionWatchers(this);

            // This takes a while the first time, so let's get it going
            h.starter = new Thread() {
                public void run() {
                    OutriggerServerImpl.nextID();
                }
            };


            // Use this (trivially) in log recovery
            h.operationJournal = new OperationJournal(h.templates);
            h.operationJournal.setDaemon(false);


            if (persistent){
                /* If we have a store we need a ExpirationOpQueue and the
                 * preparers for recovered proxies.
                 */
                h.expirationOpQueue = new ExpirationOpQueue(this);
                h.expirationOpQueue.setDaemon(false);
                h.recoveredTransactionManagerPreparer = 
                    (ProxyPreparer)Config.getNonNullEntry(config, 
                        COMPONENT_NAME, "recoveredTransactionManagerPreparer", 
                        ProxyPreparer.class, defaultPreparer);

                h.recoveredListenerPreparer = 
                    (ProxyPreparer)Config.getNonNullEntry(config, 
                        COMPONENT_NAME, "recoveredListenerPreparer", 
                        ProxyPreparer.class, defaultPreparer);
            }
            /* Now that we have a recoveredTransactionManagerPreparer
             * (if we need one) create the TxnTable
             */
            h.txnTable = new TxnTable(h.recoveredTransactionManagerPreparer);

            /* Initialize any non-persistent state we have */

            // Create lease policy objects
            h.entryLeasePolicy = (LeasePeriodPolicy)Config.getNonNullEntry(
                config, COMPONENT_NAME, "entryLeasePeriodPolicy",
                LeasePeriodPolicy.class, 
                new FixedLeasePeriodPolicy(Long.MAX_VALUE, 1 * DAYS));

            h.eventLeasePolicy = (LeasePeriodPolicy)Config.getNonNullEntry(
                config, COMPONENT_NAME, "eventLeasePeriodPolicy",
                LeasePeriodPolicy.class, 
                new FixedLeasePeriodPolicy(1 * HOURS, 1 * HOURS));

            h.contentsLeasePolicy = (LeasePeriodPolicy)Config.getNonNullEntry(
                config, COMPONENT_NAME, "contentsLeasePeriodPolicy",
                LeasePeriodPolicy.class, 
                new FixedLeasePeriodPolicy(1 * HOURS, 1 * HOURS));

            h.nextLimit = Config.getIntEntry(config, COMPONENT_NAME, 
                "iteratorBatchSize", 100, 1, Integer.MAX_VALUE);

            h.takeLimit = Config.getIntEntry(config, COMPONENT_NAME, 
                "takeMultipleLimit", 100, 1, Integer.MAX_VALUE);

            h.maxUnexportDelay = Config.getLongEntry(config, COMPONENT_NAME, 
                "maxUnexportDelay", 2 * MINUTES, 0, Long.MAX_VALUE);

            /* Read for a space that is not persistent too. The threads these
             * waits are for can be held without a log: by a lock that a remote
             * call keeps, or the journal in Notifier.enqueueDelivery behind
             * listeners that do not answer. Without a limit a client that held
             * one kept such a space from being destroyed and its JVM from
             * exiting (review 2026-12-23 of 5a95ac682).
             */
            h.maxLogCloseDelay = maxLogCloseDelay(config);

            h.unexportRetryDelay = Config.getLongEntry(config, COMPONENT_NAME,
                "unexportRetryDelay", SECONDS, 1, Long.MAX_VALUE);


            // Create threads but don't start.
            final long reapingInterval = 
                Config.getLongEntry(config, COMPONENT_NAME,	"reapingInterval", 
                                    10000, 1, Long.MAX_VALUE);

            final int reapingPriority = 
                Config.getIntEntry(config, COMPONENT_NAME,"reapingPriority", 
                    Thread.NORM_PRIORITY, Thread.MIN_PRIORITY, 
                    Thread.MAX_PRIORITY);

            h.templateReaperThread = new TemplateReaper(reapingInterval);
            h.templateReaperThread.setPriority(reapingPriority);
            h.templateReaperThread.setDaemon(false);
            h.entryReaperThread = new EntryReaper(reapingInterval);
            h.entryReaperThread.setPriority(reapingPriority);
            h.entryReaperThread.setDaemon(false);
            h.contentsQueryReaperThread = new ContentsQueryReaper(reapingInterval);
            h.contentsQueryReaperThread.setPriority(reapingPriority);
            h.contentsQueryReaperThread.setDaemon(false);
            return h;
        
    }

    /**
     * Undo any work a failed constructor might have done without
     * destroying the service. Has to work even if the 
     * constructor failed part way through.
     * @param cause The exception that caused the 
     *              constructor to fail.
     */
    private void unwindConstructor(Throwable cause) {
	serverGate.rejectCalls(
	    new RemoteException("Constructor failure", cause));

	lifecycleLogger.log(Level.SEVERE, 
	    "exception encountered while (re)starting server", cause);
    }
    
    private void unwindExporter(OutriggerServer os, Exporter e){
        // If we exported, unexport, use force=true since no calls we
            // care about should be in progress.
            if (os != null) {
                try {
                    e.unexport(true);
                } catch (Throwable t) {
                    // Ignore and go on
                }
            }
    }

    /**
     * Stops the reapers as quickly and quietly as may be, for a shutdown or a
     * failed start. They are waited for no longer than
     * <code>maxLogCloseDelay</code>: a reaper locks entries and watchers, and
     * a lease renewal holds that lock while it writes to the log. The
     * shutdown hook, which runs this, must end for the JVM to exit, and the
     * thread that exits the JVM after a log I/O error holds the log.
     */
    private void unwindReapers() {
	final Reaper[] reapers = { templateReaperThread, entryReaperThread,
				   contentsQueryReaperThread };
	try {
	    for (Reaper r : reapers) {
		if (r != null)
		    r.kill();
	    }
	    joinWithinLimit(lifecycleLogger, maxLogCloseDelay, reapers);
	} catch (Throwable t) {
	    // Ignore and go on
	}
    }

    /**
     * Process the recovered transactions. This includes forcing the
     * state to PREPARED, placing the txn on the tnxs list (or brokenTxns
     * list if the codebase is broken) and finally monitoring the txns.
     */
    private void recoverTxns() {

	if (recoveredTxns.isEmpty())
	    return;

	// Only PREPARED transactions are recovered. Since the txn
	// state is ACTIVE when stored, we must now force the state
	// to PREPARED
	//
	final Collection values = recoveredTxns.values();
	final Iterator t = values.iterator();
	while (t.hasNext()) {
	    // Note, Txns get recovered in the PREPARED state 
	    txnTable.recover((Txn)t.next());
	}

	// Monitor all of the pending transactions
	//
	// values is a live view of recoveredTxns, and the monitor reads what
	// it is given later, on its own thread: hand it a copy, or the clear
	// below empties it first and no recovered transaction is monitored.
	monitor(new ArrayList<Txn>(values));
	recoveredTxns.clear();		// done with this list
    }

    long getSessionId() {
	return sessionId.get();
    }

    /**
     * Log a "cancel" operation. Called from 
     * <code>EntryHolder</code> and watchers.
     */
    void cancelOp(Uuid cookie, boolean expired) {
	if (log != null) log.cancelOp(cookie, expired);
    }

    /**
     * Schedule a cancelOp.
     * @param cookie The cookie to pass to <code>cancelOp</code> when
     *        it is called.
     */
    void scheduleCancelOp(Uuid cookie) {
	if (expirationOpQueue != null)
	    expirationOpQueue.enqueue(cookie);
    }

    /**
     * Check entries or templates against the class hashes this space has
     * recorded. Throws if a class definition has changed. Records
     * nothing: use this for every call that stores nothing (templates for
     * read, take, notify, contents and the availability events) and for the
     * early refusal of a write. A template naming a class the space has
     * not seen is accepted and leaves no trace, so a client that only
     * reads cannot fix a class hash in the space (CL-TURNSTILE-0003).
     *
     * @see #recordTypes
     */
    private void typeCheck(EntryRep... reps) throws UnmarshalException {
	walkTypes(reps, false);
    }

    /**
     * Check entries about to be stored, then remember their new classes.
     * Call this where the write can no longer fail for another reason
     * (after the transaction is known to be active, before the log
     * record), and for each entry replayed from the log, so that only
     * stored entries put a class hash in the registry.
     *
     * <p>All the entries are checked before any class is recorded, and
     * the classes of earlier entries count against later ones, so a call
     * that throws leaves <code>typeHashes</code> as it found it and a
     * batch is recorded whole or not at all. (A refused batch used to
     * leave the classes of its earlier entries behind, and a space then
     * failed to restart with "Class mismatch"; CL-TURNSTILE-0003. The
     * claim of 9447068b3 that a refused write changes nothing was false
     * for <code>write(EntryRep[], ...)</code> until this.)
     */
    private void recordTypes(EntryRep... reps) throws UnmarshalException {
	walkTypes(reps, true);
    }

    /**
     * Check every class of every given rep, and if <code>record</code> is
     * set and all of them pass, record the new ones.
     *
     * <p>The whole chain of every rep is checked before anything is
     * recorded, so a call that throws leaves <code>typeHashes</code> as it
     * found it. (Recording the leaf first let a refused write be accepted
     * on retry, and a space then failed to restart with "Class mismatch";
     * CL-TURNSTILE-0002.)
     *
     * <p>Every class in the chain is checked, including the classes above
     * one whose hash matches. An honest client's class hash covers its
     * superclasses, but the superclass names and hashes are the client's
     * own and nothing ties them to the leaf hash. While a match ended the
     * walk, a rep with a known leaf (or a known first superclass) was
     * stored with whatever it carried above the match; the replay of the
     * log at restart met those classes in another order and failed with
     * "Class mismatch" (MEASURED 2026-12-13 at 9447068b3, the f2b tests
     * of PoisonSuperclassesRestartTest). With every pair checked, each
     * rep this server stores agrees with the one registry, so the stored
     * reps agree with each other and replay in any order.
     */
    private void walkTypes(EntryRep[] reps, boolean record)
	    throws UnmarshalException
    {
	// Both accessors copy their array: do it before taking the lock.
	final String[][] superclasses = new String[reps.length][];
	final long[][] hashes = new long[reps.length][];
	for (int i = 0; i < reps.length; i++) {
	    if (reps[i] == null)
		continue;
	    superclasses[i] = reps[i].superclasses();
	    hashes[i] = reps[i].getHashes();
	}

	synchronized (typeHashes) {
	    // New classes are collected, not yet recorded. One map for all
	    // the reps, so two reps that disagree about a new class are
	    // refused.
	    final Map<String,Long> unseen = new LinkedHashMap<String,Long>();
	    for (int i = 0; i < reps.length; i++) {
		if (reps[i] == null)
		    continue;
		checkClass(reps[i].classFor(), reps[i].getHash(), unseen);
		for (int j = 0; j < superclasses[i].length; j++)
		    checkClass(superclasses[i][j], hashes[i][j], unseen);
	    }

	    // Every check passed: remember the new classes, if asked to.
	    if (record)
		typeHashes.putAll(unseen);
	}
    }

    /**
     * Compare the given hash with the hash stored for the given
     * class name, if any, or collected in <code>unseen</code> by this
     * walk. If there is a hash for the class name and it does not match,
     * throw an exception. If there is none, add the new class name and
     * hash to <code>unseen</code> (not to <code>typeHashes</code>).
     */
    private void checkClass(String className, long value,
	    Map<String,Long> unseen) throws UnmarshalException
    {
	Long hash = typeHashes.get(className);
	if (hash == null)
	    hash = unseen.get(className);

	if (hash == null) {
	    unseen.put(className, Long.valueOf(value));
	} else if (hash.longValue() != value) {
	    final StringBuilder msg = new StringBuilder("Class mismatch: ");
	    msg.append(className);
	    final UnmarshalException ue =
		new UnmarshalException(msg.toString());
	    opsLogger.log(Levels.FAILED, msg.toString(), ue);
	    throw ue;
	}
    }

    /**
     * Utility method to calculate the lease duration/expiration for
     * a new resource and set the resource's expiration. Handles
     * various error conditions.
     */
    private LeasePeriodPolicy.Result grant(LeasedResource resource,
	long requestedDuration, LeasePeriodPolicy policy, String policyName) 
    {
	final LeasePeriodPolicy.Result r;
	try {
	    r = policy.grant(resource, requestedDuration);
	    resource.setExpiration(r.expiration);
	} catch (LeaseDeniedException e) {
	    // This should never happen, we should not be using a
	    // policy or a factory that could thrown LeaseDenied on lease
	    // creation, re-throw as InternalSpaceException
	    throw logAndThrow(new 
		InternalSpaceException(new StringBuilder()
		    .append("OutriggerServerImpl:")
		    .append(policyName)
		    .append(".grant threw LeaseDeniedException")
		    .toString(), e),
		opsLogger);
	}

	return r;
    }

    /** 
     * Utility method to check for zero length arrays of entries 
     * and throw an exception if necessary
     */
    private void checkForEmpty(EntryRep[] entries, String msg) {
	if (entries.length == 0)
	    throw logAndThrowIllegalArg(msg);
    }

    /** 
     * Utility method to check for null argument values and throw
     * an exception if necessary
     */
    private void checkForNull(Object value, String msg) {
	if (value == null) 
	    throw logAndThrow(new NullPointerException(msg), opsLogger);
    }

    /** Utility method to check for negative timeouts */
    private void checkTimeout(long timeout) {
	if (timeout < 0) {
	    throw logAndThrowIllegalArg(
		new StringBuilder()
		    .append("timeout = ")
		    .append(timeout)
		    .append("must be a non-negative value")
		    .toString());
	}
    }

    /** Utility method to check for non-postive limits */
    private void checkLimit(long limit) {
	if (limit < 1) {
	    throw logAndThrowIllegalArg(
		new StringBuilder().append("limit = ").append(limit).append("must be a positive value").toString());
	}
    }

    // purposefully inherit doc comment from supertype
    public long[] write(EntryRep rep, Transaction tr, long lease)
	throws TransactionException, RemoteException
    {
	opsLogger.entering("OutriggerServerImpl", "write");

	typeCheck(rep);
	rep.pickID();

	if (opsLogger.isLoggable(Level.FINER) && (tr != null)) {
	    ServerTransaction str = serverTransaction(tr);
	    opsLogger.log(Level.FINER,
		"OutriggerServerImpl: write under transaction [mgr:{0} id:{1}]",
		new Object[]{str.mgr, Long.valueOf(str.id)});
	}

	Txn txn = enterTxn(tr);
	
	// Set expiration before adding to tables
	final LeasePeriodPolicy.Result r =
	    grant(rep, lease, entryLeasePolicy, "entryLeasePolicy");

	final EntryHolder holder = contents.holderFor(rep);
	final EntryHandle handle = holder.newEntryHandle(rep, txn);

	// Verify that the transaction is still active. Lock it so
	// nobody can change it behind our backs while where making
	// this important determination. If there is no txn, just do it.
	try {
	    if (txn != null) 
		txn.ensureActive();

	    // The write will be stored: now its classes may be recorded.
	    recordTypes(rep);

	    // At this point nothing can go wrong, log this addition.
	    if (log != null)
		log.writeOp(rep, (txn == null) ? null : txn.getId());

	    synchronized (handle) {
		addWrittenRep(handle, holder, txn);
		recordTransition(new EntryTransition(handle, txn, true, true,
						     true));
	    }		    

	} finally {
	    if (txn != null) 
		txn.allowStateChange();
	}

	if (opsLogger.isLoggable(Level.FINEST)) {
	    opsLogger.log(Level.FINEST, "writing {0} (txn = {1})",
			  new Object[]{rep, txn});
	}

	return new long[] {r.duration, 
			   rep.id().getMostSignificantBits(),
			   rep.id().getLeastSignificantBits()};
    }

    public long[] write(EntryRep[] entries, Transaction tr, long[] leaseTimes)
        throws TransactionException, RemoteException
    {
	opsLogger.entering("OutriggerServerImpl", "write<multiple>");
	checkForEmpty(entries, "Must write at least one entry");

	if (entries.length != leaseTimes.length) {
	    throw logAndThrowIllegalArg(
		"Collection of entries and lease times must be same length");
	}

	for (int i=0;i<entries.length;i++) {
	    checkForNull(entries[i], "Can't write null entry");

	    if (leaseTimes[i] < 0 && leaseTimes[i] != Lease.ANY) {
		final StringBuilder msg =
		    new StringBuilder("Bad requested lease length:");
		msg.append(leaseTimes[i]);
		throw logAndThrowIllegalArg(msg.toString());
	    }
	}

	// Early refusal of the whole batch, before any entry is touched.
	typeCheck(entries);
	for (int i=0; i<entries.length; i++) {
	    entries[i].pickID();
	}

	if (opsLogger.isLoggable(Level.FINER) && (tr != null)) {
	    ServerTransaction str = serverTransaction(tr);
	    opsLogger.log(Level.FINER,
		"OutriggerServerImpl: write<multiple> under transaction [mgr:{0} id:{1}]",
		new Object[]{str.mgr, Long.valueOf(str.id)});
	}

	Txn txn = enterTxn(tr);

	final LeasePeriodPolicy.Result[] leaseData = 
	    new LeasePeriodPolicy.Result[entries.length];
	final EntryHolder[] holders = new EntryHolder[entries.length];
	final EntryHandle[] handles = new EntryHandle[entries.length];
    
	// Set expiration before adding to tables
	for (int i=0; i<entries.length; i++) {
	    final EntryRep entry = entries[i];
	    leaseData[i] = 
		grant(entry, leaseTimes[i], entryLeasePolicy, "entryLeasePolicy");
	    holders[i] = contents.holderFor(entry);
	    handles[i] = holders[i].newEntryHandle(entry, txn);
	}

	// Verify that the transaction is still active. Lock it so
	// nobody can change it behind our backs while where making
	// this important determination. If there is no txn, just do it.
	try {
	    if (txn != null) 
		txn.ensureActive();

	    // The batch will be stored: now its classes may be recorded,
	    // all of them or none.
	    recordTypes(entries);

	    // At this point nothing can go wrong, log this addition.
	    if (log != null)
		log.writeOp(entries, (txn == null) ? null : txn.getId());

	    for (int i=0; i<handles.length; i++) {
		synchronized (handles[i]) {
		    addWrittenRep(handles[i], holders[i], txn);
		    recordTransition(
			new EntryTransition(handles[i], txn, true, true, true));
		}
	    }		    
	} finally {
	    if (txn != null) 
		txn.allowStateChange();
	}

	if (opsLogger.isLoggable(Level.FINEST)) {
	    opsLogger.log(Level.FINEST, "writing multiples (txn = {0})",
			  new Object[]{txn});
	}

	final long[] rslt = new long[entries.length * 3];
	for (int i=0; i<entries.length; i++) {
	    // One (duration, id high, id low) triple per entry, as
	    // SpaceProxy2.write(List, ...) reads it (CL-TURNSTILE-0007).
	    rslt[3 * i] = leaseData[i].duration;
	    rslt[3 * i + 1] = entries[i].id().getMostSignificantBits();
	    rslt[3 * i + 2] = entries[i].id().getLeastSignificantBits();
	}
	return rslt;
    }

    /**
     * Add the written rep to the relevant data structures. This is
     * the common code between <code>write</code> and
     * <code>recoverWrite</code>.
     *
     * @see #write
     * @see #recoverWrite 
     */
    private void addWrittenRep(EntryHandle handle, EntryHolder holder, 
			       Txn txn) 
    {
	opsLogger.log(Level.FINEST, "OutriggerServerImpl: addWrittenRep");

	/*
	 * Since we're adding it, update the type information.  Extra
	 * type information isn't very critical, but having an object
	 * in the system which cannot be matched by all its
	 * superclasses is Just Plain Wrong.  We do this first in case
	 * of a crash between the two operations (We could do it all
	 * in one synchronized wad, but that seems unnecessary,
	 * considering the small overhead of extra type info that will
	 * likely reappear as the entry that failed to be successfully
	 * added due to the crash gets added again later).
	 */
	types.addTypes(handle.rep());

	/*
	 * Now we can add the entry, safe in the knowledge that it can be
	 * found by any of its superclasses
	 */
	holder.add(handle, txn);
    }

    /**
     * Records a transition in the visibility of
     * an entry. This method should be called <em>after</em>
     * the transition has been made visible in 
     * <code>contents</code> (including any subsidiary 
     * objects such as the appropriate <code>EntryHandle</code>).
     * <p>
     * Currently we only post transitions that increase the visibility
     * of an entry, or those that resolve a lock.  We don't post
     * transitions that reflect the locking of an entry or straight
     * takes. Some of the watchers exploit this fact, so if we ever
     * start to post transitions take and/or new lock transition
     * the watcher may need to be updated.
     *
     * @param transition an object describing the visibility
     *        transition of an entry.
     * @throws NullPointerException if <code>transition</code> 
     *         is <code>null</code> or if <code>transition.getEntry</code>
     *         is <code>null</code>.  */
    void recordTransition(EntryTransition transition) {
	operationJournal.recordTransition(transition);
    }

    /**
     * Queue up an event for delivery.
     * @param sender An object that on request will
     *               attempt to deliver its event
     *               to the associated listener.
     * @throws NullPointerException if <code>sender</code> is
     * <code>null</code>
     */
    void enqueueDelivery(EventSender sender) {
	notifier.enqueueDelivery(sender, context);
    }

    /**
     * Atomically check to see if the passed entry can be read/taken by
     * the specified operation using the specified transaction and if
     * it can read/take it and return <code>true</code>, otherwise
     * return <code>false</code>. If the entry can not be read/taken
     * because of transaction conflicts the conflicting transaction(s)
     * will be added to the list of transactions to monitor.
     *
     * @param handle The <code>EntryHandle</code> of the entry
     *               the caller wants to read/take.
     * @param txn    If non-null the transaction to perform
     *               this operation under. Note, if non-null and this
     *               is not active <code>false</code> will be returned.
     * @param takeIt <code>true</code> if the caller is trying
     *               take the passed entry, <code>false</code>
     *               otherwise.
     * @param lockedEntrySet If the entry can not be read/taken
     *               because of a transaction conflict and the value of
     *               this argument is non-null, the ID of the entry
     *               will be added to this set. This method assumes
     *               that any concurrent access to the set is being
     *               arbitrated by the set or by the caller of this method.
     * @param provisionallyRemovedEntrySet If the entry can not be
     *              read/taken because it has been provisionally
     *              removed then its handle will be placed in the
     *              passed <code>WeakHashMap</code> as a key (with
     *              null as the value).  May be <code>null</code> in
     *              which case provisionally removed entries will not
     *              be recorded. This method assumes that any
     *              concurrent access is being arbitrated by the set
     *              or by the caller.
     * @param now    an estimate of the current time in milliseconds
     *               since the beginning of the epoch.
     * @param watcher The <code>QueryWatcher</code> requesting
     *               capture of the entry.
     * @return as for <code>EntryHolder.attemptCapture</code>.
     * @throws NullPointerException if entry is <code>null</code>.
     */
     EntryHolder.Capture attemptCapture(EntryHandle handle, TransactableMgr txn,
          boolean takeIt, Set lockedEntrySet, 
	  Set<EntryHandle> provisionallyRemovedEntrySet, long now,
	  QueryWatcher watcher) 
     {
	 final EntryHolder holder = contents.holderFor(handle.rep());
	 final Set conflictSet = new java.util.HashSet();
	 // B3: a blocked filtered query carries its FilterSet on the watcher; the
	 // confirm window re-makes the authoritative predicate decision at capture
	 // (design memo §1.4). FilterSet.EMPTY (unfiltered) is a no-op.
	 final EntryHolder.Capture capture = holder.attemptCapture(handle, txn,
	     takeIt, conflictSet, lockedEntrySet,
	     provisionallyRemovedEntrySet, now, watcher.filters(), null);
	 if (capture != EntryHolder.Capture.CAPTURED)
	     monitor(watcher, conflictSet);
	 return capture;
     }

    /**
     * Registration-time handback format check (decision 5 of
     * {@code SOW-Outrigger-DER-Only-JOSS-Rejection.md}): a
     * {@link MarshalledInstance} handback whose payload format is not
     * {@link MarshallingFormat#ATOMIC_DER} is loudly rejected. The
     * handback is wire-inbound, server-persisted, and later delivered to
     * the listener -- possibly a third party (e.g. a mercury mailbox) --
     * whose {@code MarshalledInstance.get()} would be an unguarded
     * JOSS-downgrade vector; rejecting at registration closes that vector
     * at the source. MUST be called before any lease is granted, any
     * watcher is created or registered, and any durable log record is
     * written, so a rejected registration leaves no trace.
     *
     * <p>A {@code null} handback reference and a {@code MarshalledInstance}
     * containing {@code null} are both accepted: neither carries a JOSS
     * payload for a listener to decode (a null-content
     * {@code MarshalledInstance} has no payload bytes at all -- the
     * platform labels it with the JOSS token, but there is nothing to
     * decode, so it is not a downgrade vector).
     *
     * @param handback the registration's handback, may be {@code null}
     * @throws IllegalArgumentException if the handback carries a non-null
     *         payload whose format is not {@code ATOMIC_DER}
     */
    private void checkHandbackFormat(MarshalledInstance handback) {
	if (handback == null || handback.isNull())
	    return;
	final String format = handback.getPayloadFormat();
	if (!MarshallingFormat.ATOMIC_DER.getFormat().equals(format)) {
	    throw logAndThrowIllegalArg(
		new StringBuilder()
		    .append("Rejecting event registration: the handback ")
		    .append("MarshalledInstance's payload format is ")
		    .append(format)
		    .append(", but this space is ")
		    .append(MarshallingFormat.ATOMIC_DER.getFormat())
		    .append("-only (JGDMS 4.0.0 withdrew the legacy JOSS format; ")
		    .append("SOW-Outrigger-DER-Only-JOSS-Rejection.md decision 5). ")
		    .append("Construct the handback with new MarshalledInstance(obj, ")
		    .append("Collections.EMPTY_SET, new InvocationConstraints(")
		    .append("MarshallingFormat.ATOMIC_DER, null)) -- never the bare ")
		    .append("new MarshalledInstance(obj), which produces a JOSS ")
		    .append("payload. No lease, watcher, or log record was created.")
		    .toString());
	}
    }

    // purposefully inherit doc comment from supertype
    public EventRegistration
	notify(EntryRep tmpl, Transaction tr, RemoteEventListener listener, long leaseTime, MarshalledInstance handback)
	throws TransactionException, RemoteException
    {
	return doNotify(tmpl, tr, listener, leaseTime, handback,
			FilterSet.EMPTY, null);
    }

    /**
     * Shared implementation of unfiltered and B3-filtered {@code notify}. When
     * {@code filters} is non-empty the resulting watcher gates every delivery on
     * the CEL predicate (site&nbsp;E, in {@code process} after the txn gate). The
     * raw {@code filterEnvelope} (the seed {@code filters} was admitted from) is
     * recorded on the watcher and persisted with the durable {@code
     * log.registerOp} record, so recovery can rebuild the {@code FilterSet} by
     * re-admission (fail-closed) — {@code null} for the unfiltered path.
     *
     * @param filterEnvelope the raw opaque envelope the {@code filters} were
     *        admitted from (durable seed), or {@code null} if unfiltered
     */
    private EventRegistration
	doNotify(EntryRep tmpl, Transaction tr, RemoteEventListener listener,
		 long leaseTime, MarshalledInstance handback, FilterSet filters,
		 byte[] filterEnvelope)
	throws TransactionException, RemoteException
    {
	opsLogger.entering("OutriggerServerImpl", "notify");

	typeCheck(tmpl);

	checkForNull(listener, "Passed null listener for event registration");

	/* Decision 5 placement pin: before the lease grant, the
	 * eventRegistrations insert, the template registration, and the
	 * durable log.registerOp write below -- a rejected registration
	 * leaves no lease, no watcher, no log record.
	 */
	checkHandbackFormat(handback);

	listener = 
	    (RemoteEventListener)listenerPreparer.prepareProxy(listener);

	final long currentOrdinal = operationJournal.currentOrdinal();

	// Register a watcher for this client
	tmpl = setupTmpl(tmpl);

        ServerTransaction str = serverTransaction(tr);
	Txn txn = enterTxn(tr);

	final Uuid cookie = UuidFactory.generate();
	final long eventID = nextID();
	final long now = System.currentTimeMillis();

	final EventRegistrationWatcher reg;
	if (txn == null) {
	    reg = new StorableEventWatcher(now, currentOrdinal, cookie,
					   handback, eventID, listener);
	} else {
	    reg = new TransactableEventWatcher(now, currentOrdinal, cookie,
		handback, eventID, listener, txn);
	}

	// B3: install the CEL FilterSet (EMPTY for the unfiltered path) and record
	// the durable envelope seed (null when unfiltered) so recovery can rebuild
	// the FilterSet by re-admission.
	reg.setFilters(filters);
	reg.setFilterEnvelope(filterEnvelope);

	// Get the expiration times
	grant(reg, leaseTime, eventLeasePolicy, "eventLeasePolicy");
	
	/* Add to eventRegistrations here so reg will be in the map
	 * before it can ever try and remove itself.
	 */
	eventRegistrations.put(cookie, reg);

	/* Prevent transaction state change while we do this. 
	 * If there is no txn, just do it.
	 */
	if (txn != null) {
	    try {
		txn.ensureActive();
		templates.add(reg, tmpl);
		txn.add((Transactable)reg);
	    } finally {
		txn.allowStateChange();
	    }	      
	} else {
	    // Log before adding to templates. The filter envelope rides on the
	    // watcher's own store()/restore(), so a filtered registration is now
	    // durable too: recovery re-admits the envelope against the persisted
	    // template to rebuild the FilterSet, fail-closed (never unfiltered).
	    if (log != null)
		log.registerOp((StorableResource)reg,
			       "StorableEventWatcher",
			       new StorableObject[]{tmpl});

	    templates.add(reg, tmpl);
	}

	return new EventRegistration(eventID, spaceProxy,
	    leaseFactory.newLease(cookie, reg.getExpiration()),
	    0);
    }


    @Override
    public EventRegistration registerForAvailabilityEvent(
	    EntryRep[] tmpls,
	    Transaction tr,
	    boolean visibilityOnly,
	    RemoteEventListener listener,
	    long leaseTime,
	    MarshalledInstance handback)
        throws TransactionException, RemoteException
    {
	return doRegisterForAvailabilityEvent(tmpls, tr, visibilityOnly,
		listener, leaseTime, handback, FilterSet.EMPTY, null);
    }

    /**
     * Shared implementation of unfiltered and B3-filtered
     * {@code registerForAvailabilityEvent}. When {@code filters} is non-empty the
     * resulting watcher gates every delivery on the applicable CEL predicate
     * (site&nbsp;E, in {@code process} after the per-registration txn gate). The
     * raw {@code filterEnvelope} the {@code filters} were admitted from is recorded
     * on the watcher and persisted with the durable {@code log.registerOp} record,
     * so recovery rebuilds the {@code FilterSet} by re-admitting the envelope
     * against every recovered template (fail-closed) — {@code null} unfiltered.
     *
     * @param filterEnvelope the raw opaque envelope the {@code filters} were
     *        admitted from (durable seed), or {@code null} if unfiltered
     */
    private EventRegistration doRegisterForAvailabilityEvent(
	    EntryRep[] tmpls,
	    Transaction tr,
	    boolean visibilityOnly,
	    RemoteEventListener listener,
	    long leaseTime,
	    MarshalledInstance handback,
	    FilterSet filters,
	    byte[] filterEnvelope)
        throws TransactionException, RemoteException
    {
	opsLogger.entering("OutriggerServerImpl", "registeForAvailabilityEvent");

	checkForNull(listener, "Passed null listener for event registration");
	checkForEmpty(tmpls, "Must provide at least one template");

	/* Decision 5 placement pin: before the lease grant, the
	 * eventRegistrations insert, the template registrations, and the
	 * durable log.registerOp write below -- a rejected registration
	 * leaves no lease, no watcher, no log record.
	 */
	checkHandbackFormat(handback);

	// eventLeasePolicy.grant allo ws 0 length leases
 	if (leaseTime == 0) {
	    throw logAndThrowIllegalArg("leaseTime must be non-zero");
	}

	listener = 
	    (RemoteEventListener)listenerPreparer.prepareProxy(listener);
	final long currentOrdinal = operationJournal.currentOrdinal();

        ServerTransaction str = serverTransaction(tr);
	Txn txn = enterTxn(tr);

	for (int i=0; i<tmpls.length; i++) {
	    typeCheck(tmpls[i]);
	}

	for (int i=0; i<tmpls.length; i++) {
	    tmpls[i] = setupTmpl(tmpls[i]);
	}

	final Uuid cookie = UuidFactory.generate();
	final long eventID = nextID();
	final long now = System.currentTimeMillis();

	final AvailabilityRegistrationWatcher reg;
	if (txn == null) {
	    reg = new StorableAvailabilityWatcher(now, currentOrdinal, cookie,
                visibilityOnly, handback, eventID, listener);
	} else {
	    reg = new TransactableAvailabilityWatcher(now, currentOrdinal,
		cookie, visibilityOnly,	handback, eventID, listener, txn);
	}

	// B3: install the CEL FilterSet (EMPTY for the unfiltered path) and record
	// the durable envelope seed (null when unfiltered) so recovery can rebuild
	// the FilterSet by re-admission.
	reg.setFilters(filters);
	reg.setFilterEnvelope(filterEnvelope);

	// Get the expiration time
	grant(reg, leaseTime, eventLeasePolicy, "eventLeasePolicy");

	/* Add to eventRegistrations here so reg will be in the map
	 * before it can ever try and remove itself.
	 */
	eventRegistrations.put(cookie, reg);

	if (txn != null) {
	    try {
		txn.ensureActive();
		for (int i=0; i<tmpls.length; i++) {
		    templates.add(reg, tmpls[i]);
		}
		txn.add((Transactable)reg);
	    } finally {
		txn.allowStateChange();
	    }	      
	} else {
	    // Log before adding to templates. The filter envelope rides on the
	    // watcher's own store()/restore(), so a filtered registration is durable:
	    // recovery re-admits the envelope against each persisted template to
	    // rebuild the FilterSet, fail-closed (never unfiltered).
	    if (log != null)
		log.registerOp((StorableResource)reg,
			       "StorableAvailabilityWatcher",
			       tmpls);

	    for (int i=0; i<tmpls.length; i++) {
		templates.add(reg, tmpls[i]);
	    }
	}

	return new EventRegistration(eventID, spaceProxy, 
	    leaseFactory.newLease(cookie, reg.getExpiration()),
	    0);
    }


    /**
     * Remove the passed <code>EventRegistrationRecord</code> from
     * event registrations map.
     * @param reg The <code>EventRegistrationRecord</code> object to remove.
     * @throws NullPointerException if <code>reg</code> is <code>null</code>.
     */
    void removeEventRegistration(EventRegistrationRecord reg) {
	eventRegistrations.remove(reg.getCookie());
    }	    

    private EntryRep setupTmpl(EntryRep tmpl) {
	/*
	 * If the notification is for a null template, use the special
	 * matchAnyEntryRep.  When the notification system adds a
	 * record for this EntryRep, any time any incoming EntryRep
	 * enters the space, the notification system will
	 * successfully match it and send the notification.
	 */
	if (tmpl == null)
	    tmpl = EntryRep.matchAnyEntryRep();

	/*
	 * The template's class names are NOT added to the type tree. The tree
	 * is read only to find the holders of stored entries (find, contents,
	 * take of several, the setup of the admin iterator); a registration
	 * is found by class name in
	 * <code>templates</code>, and an entry adds its own names when it is
	 * written (addWrittenRep). Adding them here let a client that may only
	 * register for events grow the tree without bound, since nothing is
	 * ever removed from it: MEASURED 2026-12-22 at 797cf098a (review5-fable
	 * probe P2), 1000 registrations of 256 fresh names each, all cancelled,
	 * left 256000 keys and took the median read(null) from 25 us to 83 ms.
	 * The cap of RL-JGDMS-0377 bounds one chain, not the sum of them.
	 */

	return tmpl;
    }

    // purposefully inherit doc comment from supertype
    public void cancel(Uuid cookie) throws UnknownLeaseException {
	leaseLogger.entering("OutriggerServerImpl","cancel");

	// Look for entry leases first
	final EntryHandle handle = contents.handleFor(cookie);
	if (handle != null) {
	    synchronized (handle) {
		if (handle.removed())
		    throw throwNewUnknownLeaseException(cookie);

		if (handle.isProvisionallyRemoved()) {
		    try {
			handle.waitOnCompleteRemoval();
		    } catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new RuntimeException("interrupted waiting on entry removal", e);
		    }
		    throw throwNewUnknownLeaseException(cookie);
		}
		handle.provisionallyRemove();
	    }

	    cancelOp(cookie, false);

	    synchronized (handle) {
		contents.remove(handle);
	    }

	    return;
	}


	final EventRegistrationRecord reg = 
	    (EventRegistrationRecord)eventRegistrations.get(cookie);
	if (reg != null && reg.cancel()) {
            return; 
	    /* Think before adding anything here, if you do
	     * other places where registrations get killed will not 
	     * do everything they need.
	     */
	}

	final ContentsQuery contentsQuery = 
	    (ContentsQuery)contentsQueries.get(cookie);
	if (contentsQuery != null && contentsQuery.cancel()) {
	    return;
	}

	throw throwNewUnknownLeaseException(cookie);
    }

    // purposefully inherit doc comment from supertype
    public long renew(Uuid cookie, long extension) 
        throws UnknownLeaseException, LeaseDeniedException
    {
	leaseLogger.entering("OutriggerServerImpl","renew");

	LeasedResource    resource;
	LeasePeriodPolicy policy;
	
	if (null != (resource = contents.getLeasedResource(cookie))) 
	    policy = entryLeasePolicy;
	else if (null != 
		 (resource = (LeasedResource)eventRegistrations.get(cookie)))
	    policy = eventLeasePolicy;
	else if (null != 
		 (resource = (LeasedResource)contentsQueries.get(cookie)))
	    policy = contentsLeasePolicy;
	else 
	    throw throwNewUnknownLeaseException(cookie);

	synchronized (resource) {
	    if (resource.getExpiration() <= System.currentTimeMillis()) {
		// Lease has expired, don't renew
		throw throwNewUnknownLeaseException(cookie);
	    }

	    // No one can expire the lease, so it is safe to update.
	    final LeasePeriodPolicy.Result r =
		policy.renew(resource, extension);

	    if (log != null)
		log.renewOp((Uuid)cookie, r.expiration);

	    resource.setExpiration(r.expiration);

	    if (leaseLogger.isLoggable(Level.FINER)) {
		leaseLogger.log(Level.FINER, "renew({0},{1}) returns {2}",
		    new Object[]{cookie, Long.valueOf(extension), 
				 Long.valueOf(r.duration)});
	    }

	    return r.duration;
	}
    }

    // purposefully inherit doc comment
    public Landlord.RenewResults renewAll(Uuid[] cookies, 
					  long[] extensions) 
    {
	leaseLogger.entering("OutriggerServerImpl","renewAll");

	if (leaseLogger.isLoggable(Level.FINER)) {
	    leaseLogger.log(Level.FINER, "renewAll:{0} leases",
			    Long.valueOf(cookies.length));
	}

	return LandlordUtil.renewAll(this, cookies, extensions);
    }

    // purposefully inherit doc comment
    public Map cancelAll(Uuid[] cookies) {
	leaseLogger.entering("OutriggerServerImpl", "cancelAll");
	return LandlordUtil.cancelAll(this, cookies);	    
    }


    public Object read(EntryRep tmpl, Transaction txn, long timeout,
		       QueryCookie cookie)
	throws TransactionException, RemoteException, InterruptedException
    {
	if (opsLogger.isLoggable(Level.FINER)) {
	    opsLogger.log(Level.FINER, 
		"read:tmpl = {0}, timeout = {1}, cookie = {2}",
		new Object[]{tmpl, Long.valueOf(timeout), cookie});
	}
	return getMatch(tmpl, txn, timeout, false, false, cookie);
    }

    public Object take(EntryRep tmpl, Transaction txn, long timeout,
		       QueryCookie cookie)
	throws TransactionException, RemoteException, InterruptedException
    {
	if (opsLogger.isLoggable(Level.FINER)) {
	    opsLogger.log(Level.FINER, 
		"take:tmpl = {0}, timeout = {1}, cookie = {2}",
		new Object[]{tmpl, Long.valueOf(timeout), cookie});
	}
	return getMatch(tmpl, txn, timeout, true, false, cookie);
    }

    public Object readIfExists(EntryRep tmpl, Transaction txn, long timeout,
			       QueryCookie cookie)
	throws TransactionException, RemoteException, InterruptedException
    {
	if (opsLogger.isLoggable(Level.FINER)) {
	    opsLogger.log(Level.FINER, 
		"readIfExists:tmpl = {0}, timeout = {1}, cookie = {2}",
		new Object[]{tmpl, Long.valueOf(timeout), cookie});
	}
	return getMatch(tmpl, txn, timeout, false, true, cookie);
    }

    public Object takeIfExists(EntryRep tmpl, Transaction txn, long timeout,
			       QueryCookie cookie)
	throws TransactionException, RemoteException, InterruptedException
    {
	if (opsLogger.isLoggable(Level.FINER)) {
	    opsLogger.log(Level.FINER, 
		"takeIfExists:tmpl = {0}, timeout = {1}, cookie = {2}",
		new Object[]{tmpl, Long.valueOf(timeout), cookie});
	}
	return getMatch(tmpl, txn, timeout, true, true, cookie);
    }

    /* ======================================================================
     * Filtered (CEL predicate pushdown) operations — SOW Part B, units B1+B3.
     *
     * Each admits the filter at operation entry, BEFORE matching
     * (FilterAdmission.admit: envelope decode -> CEL verify against the
     * template's own v2 schema -> require a Predicate -> compile), throwing
     * FilterRejectedException loudly on any rejection. B3 then threads the
     * admitted filter(s) as a FilterSet into the SAME query machinery as the
     * unfiltered sibling, so the predicate is evaluated confused-deputy-safely
     * at every match chokepoint: the confirm window on the capture path (INV-1
     * then INV-2) and the per-watcher process() on the fan-out path (after the
     * txn entitlement gate). Multi-template ops retain one CompiledFilter per
     * template (FilterSet, §5). A candidate that fails the predicate or any
     * fail-closed rule is excluded and counted (FilterAdmission §7 metrics);
     * FilterAdmission.evaluationNotWired remains only as a dead-safe helper (its
     * metric pinned permanently at 0 — no wired op reaches it).
     * ==================================================================== */

    public Object read(EntryRep tmpl, Transaction txn, long timeout,
		       QueryCookie cookie, byte[] filterEnvelope)
	throws TransactionException, RemoteException, InterruptedException,
	       FilterRejectedException
    {
	typeCheck(tmpl);
	CompiledFilter filter = FilterAdmission.admit(filterEnvelope, tmpl);
	return getMatch(tmpl, txn, timeout, false, false, cookie,
			FilterSet.of(filter));
    }

    public Object readIfExists(EntryRep tmpl, Transaction txn, long timeout,
			       QueryCookie cookie, byte[] filterEnvelope)
	throws TransactionException, RemoteException, InterruptedException,
	       FilterRejectedException
    {
	typeCheck(tmpl);
	CompiledFilter filter = FilterAdmission.admit(filterEnvelope, tmpl);
	return getMatch(tmpl, txn, timeout, false, true, cookie,
			FilterSet.of(filter));
    }

    public Object take(EntryRep tmpl, Transaction txn, long timeout,
		       QueryCookie cookie, byte[] filterEnvelope)
	throws TransactionException, RemoteException, InterruptedException,
	       FilterRejectedException
    {
	typeCheck(tmpl);
	CompiledFilter filter = FilterAdmission.admit(filterEnvelope, tmpl);
	return getMatch(tmpl, txn, timeout, true, false, cookie,
			FilterSet.of(filter));
    }

    public Object takeIfExists(EntryRep tmpl, Transaction txn, long timeout,
			       QueryCookie cookie, byte[] filterEnvelope)
	throws TransactionException, RemoteException, InterruptedException,
	       FilterRejectedException
    {
	typeCheck(tmpl);
	CompiledFilter filter = FilterAdmission.admit(filterEnvelope, tmpl);
	return getMatch(tmpl, txn, timeout, true, true, cookie,
			FilterSet.of(filter));
    }

    public EventRegistration notify(EntryRep tmpl, Transaction tr,
	    RemoteEventListener listener, long leaseTime,
	    MarshalledInstance handback, byte[] filterEnvelope)
	throws TransactionException, RemoteException, FilterRejectedException
    {
	typeCheck(tmpl);
	checkForNull(listener, "Passed null listener for event registration");
	checkHandbackFormat(handback);
	CompiledFilter filter = FilterAdmission.admit(filterEnvelope, tmpl);
	// Site E: run the SAME registration machinery (full validation, N-1) with
	// the CEL FilterSet threaded onto the watcher; process() gates delivery. The
	// raw envelope is the durable seed persisted for fail-closed recovery.
	return doNotify(tmpl, tr, listener, leaseTime, handback,
			FilterSet.of(filter), filterEnvelope);
    }

    public EventRegistration registerForAvailabilityEvent(EntryRep[] tmpls,
	    Transaction tr, boolean visibilityOnly, RemoteEventListener listener,
	    long leaseTime, MarshalledInstance handback, byte[] filterEnvelope)
	throws TransactionException, RemoteException, FilterRejectedException
    {
	checkForNull(listener, "Passed null listener for event registration");
	checkForEmpty(tmpls, "Must provide at least one template");
	FilterAdmission.checkTemplateCount(tmpls.length);
	checkHandbackFormat(handback);
	// Decode the (template-invariant) envelope ONCE, then admit that one
	// filter against each template's own schema; any failure rejects the
	// whole registration loudly. Per-template plurality (§5): each admitted
	// filter is keyed by its own template's digest (or schema-less for a
	// match-any template) so a candidate is filtered by ITS template's predicate.
	FilterAdmission.PreparedFilter prepared = FilterAdmission.prepare(filterEnvelope);
	final FilterSet.Builder fb = new FilterSet.Builder();
	for (int i = 0; i < tmpls.length; i++) {
	    typeCheck(tmpls[i]);
	    fb.add(FilterAdmission.admit(prepared, tmpls[i]));
	}
	// Site E: run the SAME registration machinery (full validation, N-1) with
	// the CEL FilterSet threaded onto the watcher; process() gates delivery. The
	// raw envelope is the durable seed persisted for fail-closed recovery.
	return doRegisterForAvailabilityEvent(tmpls, tr, visibilityOnly,
		listener, leaseTime, handback, fb.build(), filterEnvelope);
    }

    /**
     * Rebuild an operation's CEL {@link FilterSet} from its persisted raw envelope
     * on recovery (B3 durability), by RE-ADMITTING the envelope against the
     * recovered template(s) — the exact forward-path admission
     * ({@link FilterAdmission#prepare} once, then {@link FilterAdmission#admit}
     * against each template, {@link FilterSet.Builder#build}). Re-admission
     * re-verifies the filter, so recovery is fail-closed by construction: a filter
     * that cannot be faithfully reconstructed throws {@link FilterRejectedException}
     * here and the caller drops the registration rather than recovering it
     * unfiltered.
     *
     * <p>Faithful by construction: {@code setupTmpl} only substitutes an
     * empty-body match-any rep for a null template, so re-admitting against the
     * persisted (post-{@code setupTmpl}) template reproduces the same applicability
     * digest — including the schema-less (null-template) case — as the original
     * admission.
     *
     * @param filterEnvelope the persisted opaque envelope (must not be null; the
     *        caller only calls this for a filtered registration)
     * @param tmpls          the recovered templates the registration was admitted
     *        against (post-{@code setupTmpl})
     * @return the rebuilt {@link FilterSet}
     * @throws FilterRejectedException if the envelope cannot be re-admitted against
     *         any template (fail-closed)
     */
    static FilterSet rebuildFilterSet(byte[] filterEnvelope, EntryRep[] tmpls)
	throws FilterRejectedException
    {
	final FilterAdmission.PreparedFilter prepared =
	    FilterAdmission.prepare(filterEnvelope);
	final FilterSet.Builder fb = new FilterSet.Builder();
	for (int i = 0; i < tmpls.length; i++) {
	    fb.add(FilterAdmission.admit(prepared, tmpls[i]));
	}
	return fb.build();
    }

    public MatchSetData contents(EntryRep[] tmpls, Transaction tr,
	    long leaseTime, long limit, byte[] filterEnvelope)
	throws TransactionException, RemoteException, FilterRejectedException
    {
	checkForEmpty(tmpls, "Must provide at least one template");
	FilterAdmission.checkTemplateCount(tmpls.length);
	// Decode the (template-invariant) envelope ONCE, then admit that one
	// filter against each template's own schema (per-template plurality §5);
	// any failure rejects the whole query loudly.
	FilterAdmission.PreparedFilter prepared = FilterAdmission.prepare(filterEnvelope);
	final FilterSet.Builder fb = new FilterSet.Builder();
	for (int i = 0; i < tmpls.length; i++) {
	    typeCheck(tmpls[i]);
	    fb.add(FilterAdmission.admit(prepared, tmpls[i]));
	}
	// Site B: run the SAME contents machinery (full validation, N-1) with the
	// CEL FilterSet threaded into the retained ContentsQuery, so the first
	// batch and every continuation batch are filtered by construction.
	return doContents(tmpls, tr, leaseTime, limit, fb.build());
    }

    public Object take(EntryRep[] tmpls, Transaction tr, long timeout,
	    int limit, QueryCookie cookie, byte[] filterEnvelope)
	throws TransactionException, RemoteException, FilterRejectedException
    {
	checkForEmpty(tmpls, "Must provide at least one template");
	FilterAdmission.checkTemplateCount(tmpls.length);
	// Decode the (template-invariant) envelope ONCE, then admit that one
	// filter against each template's own schema (per-template plurality §5);
	// any failure rejects the whole query loudly.
	FilterAdmission.PreparedFilter prepared = FilterAdmission.prepare(filterEnvelope);
	final FilterSet.Builder fb = new FilterSet.Builder();
	for (int i = 0; i < tmpls.length; i++) {
	    typeCheck(tmpls[i]);
	    fb.add(FilterAdmission.admit(prepared, tmpls[i]));
	}
	// Sites B/C: run the SAME bulk-take machinery (full validation, N-1) with
	// the CEL FilterSet threaded into the scan, journal catch-up, and blocking
	// capture -- no consuming delivery escapes the confirm-window evaluation.
	return doTakeMultiple(tmpls, tr, timeout, limit, cookie, fb.build());
    }

    public Object take(EntryRep[] tmpls, Transaction tr, long timeout,
		       int limit, QueryCookie queryCookieFromClient)
	throws TransactionException, RemoteException
    {
	return doTakeMultiple(tmpls, tr, timeout, limit, queryCookieFromClient,
			      FilterSet.EMPTY);
    }

    /**
     * Shared implementation of unfiltered and B3-filtered bulk
     * {@code take(EntryRep[])}. When {@code filters} is non-empty every candidate
     * is gated on the applicable CEL predicate at the confirm window — on the
     * immediate scan (via {@code createQuery}, site&nbsp;B), on the journal
     * catch-up and the blocking resolution (via the watcher's FilterSet flowing
     * into {@code attemptCapture}, site&nbsp;C). {@code FilterSet.EMPTY} is a
     * no-op (the unfiltered path unchanged).
     */
    private Object doTakeMultiple(EntryRep[] tmpls, Transaction tr, long timeout,
		       int limit, QueryCookie queryCookieFromClient,
		       FilterSet filters)
	throws TransactionException, RemoteException
    {
	if (opsLogger.isLoggable(Level.FINER)) {
	    opsLogger.log(Level.FINER,
		"take<multiple>:timeout = {1}, limit{2} = cookie = {3}",
		new Object[]{Long.valueOf(timeout), Integer.valueOf(limit),
			     queryCookieFromClient});
	}

	checkForEmpty(tmpls, "Must provide at least one template");

	for (int i=0; i<tmpls.length; i++) {
	    typeCheck(tmpls[i]);
	    if (tmpls[i] == null)
		tmpls[i] = EntryRep.matchAnyEntryRep();
	}

	checkLimit(limit);
	checkTimeout(timeout);

	ServerTransaction str = serverTransaction(tr);
	Txn txn = enterTxn(tr);

	/* Don't bother if transaction is not active,
	 * synchronize so we get the most recent answer,
	 * not because we need to make anything atomic.
	 */
	if (txn != null) {
	    synchronized(txn) {
		if (txn.getState() != ACTIVE)
		    throw throwNewCannotJoinException();
	    }
	}

	final long start = System.currentTimeMillis();
	final long endTime;
	if (Long.MAX_VALUE - timeout <= start)
	    endTime = Long.MAX_VALUE;  // If we would overflow, pin to MAX_VALUE
	else
	    endTime = start + timeout;

	final OutriggerQueryCookie queryCookie;
	if (queryCookieFromClient == null || 
	    !(queryCookieFromClient instanceof OutriggerQueryCookie))
	{
	    queryCookie = new OutriggerQueryCookie(start);
	} else {
	    queryCookie = (OutriggerQueryCookie)queryCookieFromClient;
	}

	/* This plugs a hole -- if an entry is written while we are
	 * scanning the lists, it may arrive after we have passed that
	 * point in the list.  By capturing the last current element
	 * operationJournal and searching forward from their after we
	 * do the first traversal we can make sure that we get any
	 * entries the initial search missed
	 */
	final OperationJournal.TransitionIterator transitionIterator =
	    operationJournal.newTransitionIterator();

	/* First we do a straight search of the entries currently in the space */
	   
	// Set of classes we need to search
	final Set<String> classes = new java.util.HashSet<String>();
	for (int i=0; i<tmpls.length; i++) {
	    final String whichClass = tmpls[i].classFor();
	    final Iterator<String> subtypes = types.subTypes(whichClass);
	    while (subtypes.hasNext()) {
		classes.add(subtypes.next());
	    }		
	}
	
	limit = Math.min(limit, takeLimit);
	EntryHandle[] handles = new EntryHandle[limit];
	int found = 0;
	final Set conflictSet = new java.util.HashSet();
	final Set<EntryHandle> provisionallyRemovedEntrySet = 
               Collections.newSetFromMap(
                RC.map(
                    new ConcurrentHashMap<Referrer<EntryHandle>,Referrer<Boolean>>(),
                    Ref.WEAK_IDENTITY,
                    Ref.STRONG,
                    10000L,
                    10000L
                ));

	for (Iterator<String> i=classes.iterator(); 
	     i.hasNext() && found < handles.length;) 
        {
	    final String clazz = i.next();
	    final EntryHolder.ContinuingQuery query =
		createQuery(tmpls, clazz, txn, true, start, filters);

	    if (query == null)
		continue;

	    while (found < handles.length) {
		final EntryHandle handle = 
		    query.next(conflictSet, null, provisionallyRemovedEntrySet);
		if (handle == null) 
		    break;
		handles[found++] = handle;
	    }
	}

	if (found > 0) {
	    // We have something to return
	    return completeTake(handles, found, txn);
	}

	final long time = System.currentTimeMillis();

	if (time >= endTime) {
	    /* Even if this query won't block, check up on any
	     * txns which prevented this query from returning reps
	     */
	    monitor(conflictSet);

	    // need to return `null', but make sure conflicting takes have
	    // completed
	    try {
		waitOnProvisionallyRemovedEntries(provisionallyRemovedEntrySet);
	    } catch (InterruptedException e) {
		Thread.currentThread().interrupt();
		throw new RemoteException("interrupted waiting on entry removal", e);
	    }

	    return queryCookie;
	}

	/* Now we look through the transitions that have occurred
	 * since we started.
	 *
	 * First register a watcher.
	 */
	final long startOrdinal = 
	    transitionIterator.currentOrdinalAtCreation();
	final TakeMultipleWatcher watcher = new TakeMultipleWatcher(limit, endTime,
            queryCookie.startTime, startOrdinal, provisionallyRemovedEntrySet,
	    txn);

	/* B3: install the CEL FilterSet so the journal catch-up (site C) and the
	 * blocking resolution filter the captured entries at the confirm window
	 * (via attemptCapture -> watcher.filters()). EMPTY is a no-op. */
	watcher.setFilters(filters);

	/* If this query is under a transaction, make sure it still
	 * active and add the watcher to the Txn. Do this before
	 * anything else in case the transaction is no longer active.
	 */
	if (txn != null) {
	    synchronized(txn) {
		if (txn.getState() != ACTIVE)
		    throw throwNewCannotJoinException();

		txn.add((Transactable)watcher);
	    }
	}

	monitor(watcher, conflictSet);
	for (int i=0; i<tmpls.length; i++) {
	    templates.add(watcher, tmpls[i]);
	}

	/* Now we need to search the operation journal for all
	 * the transitions that were added after we started
	 * our initial search and that were processed before
	 * we added our watcher to templates.
	 */
	transitionIterator.watcherRegistered();

    transitions:
	for (EntryTransition i = transitionIterator.next(); 
	     i != null; 
	     i = transitionIterator.next()) 
	{
	    final EntryRep rep = i.getHandle().rep();

	    for (int j=0; j<tmpls.length; j++) {
		final EntryRep tmpl = tmpls[j];
		if (rep.isAtLeastA(tmpl.classFor()) && tmpl.matches(rep)) {
		    // Match! - Need to process
		    if (watcher.catchUp(i, time)) {
			break transitions;
		    }
		}
	    }
	}


	try {
	    watcher.waitOnResolution();
	} catch (InterruptedException e) {
	    Thread.currentThread().interrupt();
	    throw new RemoteException("interrupted waiting for take resolution", e);
	}

	handles = watcher.resolvedWithEntries();
	if (handles != null) { // got some
	    return completeTake(handles, handles.length, txn);
	}

	final Throwable t = watcher.resolvedWithThrowable();
	if (t != null) {
	    if (opsLogger.isLoggable(Levels.FAILED))
		opsLogger.log(Levels.FAILED, t.getMessage(), t);

	    if (t instanceof RemoteException)
		throw (RemoteException)t;

	    if (t instanceof TransactionException)
		throw (TransactionException)t;

	    if (t instanceof RuntimeException)
		throw (RuntimeException)t;

	    if (t instanceof Error)
		throw (Error)t;

	    throw new InternalSpaceException(
	        "Query threw unexpected exception", t);	    
	}

	/* Before returning nothing, make sure all pending removals
	 * that we conflicted with have been logged.
	 */
	try {
	    waitOnProvisionallyRemovedEntries(provisionallyRemovedEntrySet);
	} catch (InterruptedException e) {
	    Thread.currentThread().interrupt();
	    throw new RemoteException("interrupted waiting on entry removal", e);
	}

	return queryCookie;
    }

    private EntryRep[] completeTake(EntryHandle[] handles, int found, Txn txn) 
        throws TransactionException
    {
	final EntryRep[] reps = new EntryRep[found];

	if (log == null) {
	    for (int i=0; i<found; i++) {
		reps[i] = handles[i].rep();
	    }
	} else {
	    final Uuid[] uuids = new Uuid[found];
	    for (int i=0; i<found; i++) {
		final EntryRep rep = handles[i].rep();
		reps[i] = rep;
		uuids[i] = rep.id();
	    }

	    if (txn == null) {
		log.takeOp(uuids, null);
	    } else {
		/* Make sure the txn is still active, we don't want
		 * to write a transactional take recored after 
		 * writing out the prepare record.
		 */
		try {
		    txn.ensureActive();
		    log.takeOp(uuids, txn.getId());
		} finally {
		    txn.allowStateChange();
		}
	    }
	}

	// Now that takes have been committed to disk, let other queries go
	if (txn == null) {
	    for (int i=0; i<found; i++) {
		synchronized (handles[i]) {
		    contents.remove(handles[i]);
		}
	    }
	}

	return reps;
    }

    private EntryRep completeTake(EntryHandle handle, Txn txn) 
        throws TransactionException
    {
	final EntryRep rep = handle.rep();

	if (log != null) {
	    if (txn == null) {
		log.takeOp(rep.id(), null);
	    } else {
		/* Make sure the txn is still active, we don't want
		 * to write a transactional take recored after 
		 * writing out the prepare record.
		 */
		try {
		    txn.ensureActive();
		    log.takeOp(rep.id(), txn.getId());
		} finally {
		    txn.allowStateChange();
		}
	    }
	}

	// Now that takes have been committed to disk, let other queries go
	if (txn == null) {
	    synchronized (handle) {
		contents.remove(handle);
	    }
	}

	return rep;
    }

    /**
     * Crerate a ContinuingQuery for the holder of the specified class.
     */
    private EntryHolder.ContinuingQuery createQuery(EntryRep[] tmpls,
	String clazz, Txn txn, boolean takeIt, long now)
    {
	return createQuery(tmpls, clazz, txn, takeIt, now, FilterSet.EMPTY);
    }

    /**
     * As {@link #createQuery(EntryRep[], String, Txn, boolean, long)}, but the
     * resulting {@code ContinuingQuery} gates every yielded entry on the
     * server-side CEL {@code filters} (B3, site&nbsp;B). {@code FilterSet.EMPTY}
     * is a no-op.
     */
    private EntryHolder.ContinuingQuery createQuery(EntryRep[] tmpls,
	String clazz, Txn txn, boolean takeIt, long now, FilterSet filters)
    {
	final EntryHolder holder = contents.holderFor(clazz);

	// An empty holder has no first entry, and nothing to query.
	if (holder.supertypes() == null)
	    return null;

	/* Every template is offered to the holder. EntryRep.matches refuses
	 * a template whose class is not in the candidate's own chain
	 * (RL-JGDMS-0376), so no template needs to be left out here for the
	 * result to be right. The templates used to be chosen by the chain
	 * of the holder's first entry; that chain is one writer's, and an
	 * entry of the same class name whose chain differs from it was never
	 * offered the templates of its own superclasses (MEASURED 2026-12-21
	 * at 1f8bfa4ac, review4-fable probe P3: contents and take of several
	 * templates found nothing).
	 */
	return holder.continuingQuery(tmpls.clone(), txn, takeIt, now, filters);
    }

		
    /**
     * Call <code>waitOnCompleteRemoval</code> on each of the EntryHandles
     * in the passed set.
     */
    private static void waitOnProvisionallyRemovedEntries(
	    Set<EntryHandle> provisionallyRemovedEntrySet) 
	throws InterruptedException
    {
	if (provisionallyRemovedEntrySet.isEmpty())
	    return;
	
	final Set<EntryHandle> keys = provisionallyRemovedEntrySet;

	for (Iterator i=keys.iterator(); i.hasNext();) {
	    final EntryHandle handle = (EntryHandle)i.next();
	    if (handle == null)
		continue;
	    synchronized (handle) {
		handle.waitOnCompleteRemoval();
	    }
	}
    }


    /**
     * Do the heavy lifting for queries.  Find a match, 
     * optionally taking it, blocking as appropriate
     * if a match can't be initially found.
     * @param tmpl The template for the query, may be <code>null</code>
     *             if all entries match.
     * @param tr   The transaction the query is being performed under,
     *             or <code>null</code> if there is no transaction.
     * @param timeout Maxium time to block in milliseconds.
     * @param takeIt <code>true</code> if the entry found is
     *             to be removed.
     * @param ifExists <code>true</code> if this query is to follow
     *             the rules for ifExists queries.
     * @param queryCookieFromClient If this call is a continuation of 
     *             an earlier query, the cookie from the 
     *             last sub-query.
     * @throws RemoteException if a network failure occurs.
     * @throws TransactionException if there is a problem
     *         with the specified transaction such as 
     *         it can not be joined, or leaves the active
     *         state before the call is complete.
     * @throws InterruptedException if the thread in the server
     *         is interrupted before the query can be completed.
     * @throws SecurityException if the server decides
     *         the caller has insufficient privilege to carry
     *         out the operation.
     * @throws IllegalArgumentException if a negative timeout value is used
     * @throws InternalSpaceException if there is an internal problem
     *         with the server.  
     */
    private Object
        getMatch(EntryRep tmpl, Transaction tr, long timeout, boolean takeIt,
		 boolean ifExists, QueryCookie queryCookieFromClient)
	throws RemoteException, InterruptedException, TransactionException
    {
	return getMatch(tmpl, tr, timeout, takeIt, ifExists,
			queryCookieFromClient, FilterSet.EMPTY);
    }

    /**
     * As {@link #getMatch(EntryRep, Transaction, long, boolean, boolean,
     * QueryCookie)}, but additionally gating every returned candidate on the
     * query's server-side CEL {@code filters} (SOW Part&nbsp;B, unit&nbsp;B3).
     * The {@code filters} are threaded into the immediate scan (site&nbsp;A, via
     * {@code find}/{@code hasMatch} &rarr; the confirm window) and installed on
     * the blocking watcher, so a blocked filtered read/take is filtered at
     * capture (consuming watchers, via {@code attemptCapture}) or before resolve
     * (the non-transactional blocking-read watchers, sites&nbsp;G/H).
     * {@code FilterSet.EMPTY} is a no-op (the unfiltered path is unchanged).
     */
    private Object
        getMatch(EntryRep tmpl, Transaction tr, long timeout, boolean takeIt,
		 boolean ifExists, QueryCookie queryCookieFromClient,
		 FilterSet filters)
	throws RemoteException, InterruptedException, TransactionException
    {
	typeCheck(tmpl);
	checkTimeout(timeout);

	// after this time, can stop looking
	final long startTime = System.currentTimeMillis();
	final long endTime;		       // when should we stop?
	if (Long.MAX_VALUE - timeout <= startTime) 
	    endTime = Long.MAX_VALUE;  // If we would overflow, pin to MAX_VALUE
	else
	    endTime = startTime + timeout;

	// We get the txn object here, but we'll not check the validity
	// of the transaction state until later...

        Txn txn = enterTxn(tr);

	// Take a quick peek to see if the transaction has already closed.
	// If it has, then bail. NB: We must do this check again when we've
	// found a candidate match (much deeper in the code).

	if (txn != null) {
	    synchronized(txn) {
		if (txn.getState() != ACTIVE)
		    throw throwNewCannotJoinException();
	    }
	}

	/* This plugs a hole -- if an entry is written while getMatch
	 * is scanning the list, it may arrive after getMatch has
	 * passed that point in the list.  By capturing the last
	 * current element operationJournal and searching forward from
	 * there after we do the first traversal, we can make sure that 
	 * we get any entries the initial search missed
	 */
	final OperationJournal.TransitionIterator transitionIterator =
	    operationJournal.newTransitionIterator();

	// We use a distinguished EntryRep for the null template
	if (tmpl == null)
	    tmpl = EntryRep.matchAnyEntryRep();

	EntryHandle handle = null;
	final Set conflictSet = new java.util.HashSet();
        // Shared by multiple new objects.
	final Set<Uuid> lockedEntrySet = 
	    (ifExists? Collections.newSetFromMap( new ConcurrentHashMap<Uuid,Boolean>()):null);
        
        // Changed to concurrent map, because unsynchronized iteration occurs.
	final Set<EntryHandle> provisionallyRemovedEntrySet = 
	    Collections.newSetFromMap(
                RC.map(
                    new ConcurrentHashMap<Referrer<EntryHandle>,Referrer<Boolean>>(),
                    Ref.WEAK_IDENTITY,
                    Ref.STRONG,
                    10000L,
                    10000L
                ));

	/*
	 * First we do the straight search
	 */
	handle = find(tmpl, txn, takeIt, conflictSet, lockedEntrySet,
		      provisionallyRemovedEntrySet, filters);
	opsLogger.log(Level.FINEST, "getMatch, initial search found {0}", handle);

	if (handle != null) {	// found it
	    if (takeIt)
		return completeTake(handle, txn);
	    else 
		return handle.rep();
	}

	if (opsLogger.isLoggable(Level.FINEST)) {
	    opsLogger.log(Level.FINEST, "{0} conflicts, endTime = {1}",
			  new Object[] {Integer.valueOf(conflictSet.size()),
					Long.valueOf(endTime)});
	}

	final OutriggerQueryCookie queryCookie;
	if (queryCookieFromClient == null || 
	    !(queryCookieFromClient instanceof OutriggerQueryCookie))
	{
	    queryCookie = new OutriggerQueryCookie(startTime);
	} else {
	    queryCookie = (OutriggerQueryCookie)queryCookieFromClient;
	}
	    

	final long time = System.currentTimeMillis();
	if (time >= endTime) {
	    /* Even if this query won't block, check up on any
	     * txns which prevented this query from returning a rep
	     */
	    monitor(conflictSet);
	    // Make sure the removal of any provisionally removed
	    // entries are committed to disk before failing the query
	    waitOnProvisionallyRemovedEntries(provisionallyRemovedEntrySet);
	    return queryCookie;
	}

	/* Even if there are no conflicts and this is an ifExists
	 * query we still need to go through the transitions that
	 * occurred after the initial search started.  This is because
	 * we allow transitions to occur during the initial search and
	 * because the initial search is does not process the current
	 * state in the order it was created. For example there could
	 * be a match in holder 2, but we search on holder 1 first
	 * where there is no match.  before we get to holder 2 a match
	 * is added to holder 1 and the matching entry is removed from
	 * holder 2. During this time there was always at least one
	 * match in the space, but this initial search will turn up 0.
	 * 
	 * By waiting until we go through the transition queue before
	 * deciding there are no matches we know that any match that
	 * was in the space when started the search, removed before we
	 * got to it and was replaced we will see the
	 * replacement. Once we get caught up we process the transitions
	 * in their natural order.
	 */

	/* Now we look through the transitions that have occurred
	 * since we started.
	 *
	 * First register a watcher.
	 */
	final SingletonQueryWatcher watcher;
	final long startOrdinal = 
	    transitionIterator.currentOrdinalAtCreation();
	if (!ifExists && !takeIt && txn == null) {
	    watcher = 
		new ReadWatcher(endTime, queryCookie.startTime, 
				startOrdinal); 
	} else if (ifExists && !takeIt) {
	    if (txn == null) {
		watcher = new ReadIfExistsWatcher(endTime, queryCookie.startTime,
						  startOrdinal, lockedEntrySet);
	    } else {
		watcher = new TransactableReadIfExistsWatcher(endTime, 
                    queryCookie.startTime, startOrdinal, lockedEntrySet,
                    provisionallyRemovedEntrySet, txn);
	    }		
	} else if (!ifExists && (takeIt || txn != null)) {
	    watcher = new ConsumingWatcher(endTime, queryCookie.startTime,
		startOrdinal, provisionallyRemovedEntrySet, txn, takeIt);
	} else if (ifExists && takeIt) {
	    watcher = new TakeIfExistsWatcher(endTime, 
		queryCookie.startTime, startOrdinal, lockedEntrySet, 
		provisionallyRemovedEntrySet, txn);
	} else {
	    throw new AssertionError("Can't create watcher for query");
	}

	/* B3: install the query's CEL FilterSet on the watcher BEFORE it is made
	 * visible to the journal, so the confirm window (consuming watchers, via
	 * attemptCapture) and the direct-resolve blocking-read watchers (sites
	 * G/H) filter the blocked capture. EMPTY is a no-op. */
	watcher.setFilters(filters);

	/* If this query is under a transaction, make sure it still
	 * active and add the watcher to the Txn. Do this before
	 * anything else in case the transaction is no longer active.
	 */
	if (txn != null) {
	    synchronized(txn) {
		if (txn.getState() != ACTIVE)
		    throw throwNewCannotJoinException();

		txn.add((Transactable)watcher);
	    }
	}

	monitor(watcher, conflictSet);

	templates.add(watcher, tmpl);

	/* Now we need to search the operation journal for all
	 * the transitions that were added after we started
	 * our initial search and that were processed before
	 * we added our watcher to templates.
	 */
	transitionIterator.watcherRegistered();
	final String tmplClass = tmpl.classFor();

	for (EntryTransition i = transitionIterator.next(); 
	     i != null; 
	     i = transitionIterator.next()) 
	{
	    final EntryRep rep = i.getHandle().rep();
	    if (rep.isAtLeastA(tmplClass) && tmpl.matches(rep)) {
		// Match! - Need to process
		if (watcher.catchUp(i, time)) {
		    break;
		}
	    }
	}
	
	/* If this is an ifExists query need to mark in the journal
	 * that once the current tail of journal is processed an empty
	 * locked entry set means we should return.  
	 */
	if (ifExists)
	    operationJournal.markCaughtUp((IfExistsWatcher)watcher);
	    
	watcher.waitOnResolution();
	handle = watcher.resolvedWithEntry();
	if (handle != null) { // got one
	    if (takeIt) 
		return completeTake(handle, txn);
	    else
		return handle.rep();
	}

	final Throwable t = watcher.resolvedWithThrowable();
	if (t != null) {
	    if (opsLogger.isLoggable(Levels.FAILED))
		opsLogger.log(Levels.FAILED, t.getMessage(), t);

	    if (t instanceof RemoteException)
		throw (RemoteException)t;

	    if (t instanceof InterruptedException)
		throw (InterruptedException)t;		

	    if (t instanceof TransactionException)
		throw (TransactionException)t;

	    if (t instanceof RuntimeException)
		throw (RuntimeException)t;

	    if (t instanceof Error)
		throw (Error)t;

	    throw new InternalSpaceException(
	        "Query threw unexpected exception", t);	    
	}

	// Before returning nothing, make sure all pending removal
	// have been logged.
	waitOnProvisionallyRemovedEntries(provisionallyRemovedEntrySet);
	if (ifExists && ((IfExistsWatcher)watcher).isLockedEntrySetEmpty())
	    return null;

	return queryCookie;
    }

    /**
     * Make sure the transactions listed here are monitored for as
     * long as the given query exists.
     */
    private void monitor(QueryWatcher watcher, Collection<Txn> toMonitor) {
	if (!toMonitor.isEmpty())	    
	    txnMonitor.add(watcher, toMonitor);
    }

    /**
     * Make sure the transactions listed here are monitored for
     * a reasonable amount of time since they recently caused a conflict,
     * although for a non-leased event.
     */
    void monitor(Collection<Txn> toMonitor) {
	if (!toMonitor.isEmpty())	    
	    txnMonitor.add(toMonitor);
    }

    /**
     * Debug method: Dump out the bucket for the holder for the given
     * rep.
     */
    void dump(String name, EntryRep rep) {
	dump(contents.holderFor(rep), name, rep);
    }

    /**
     * Debug method:  Dump out the bucket for the given holder, for an
     * operation using the given rep.
     */
    static void dump(EntryHolder holder, String name, EntryRep rep) {
	try {
	    holder.dump(new StringBuilder().append(name).append(" ").append(rep.entry()).toString());
	} catch (Exception e) {
	    e.printStackTrace();
	}
    }

    /**
     * Find an entry that is at least <code>whichClass</code> that
     * matches the template <code>tmplRep</code> (at least the
     * template's type, and matches in values provided).
     * <code>whichClass</code> is at least the type of the template.
     * If <code>takeIt</code> is <code>true</code> the matching entry
     * is removed (perhaps provisionally).
     */
    private EntryHandle
	find(EntryRep tmplRep, Txn txn, boolean takeIt, Set conflictSet,
	     Set lockedEntrySet, Set<EntryHandle> provisionallyRemovedEntrySet,
	     FilterSet filters)
	throws TransactionException
    {
	final String whichClass = tmplRep.classFor();

	/*
	 * The iterator returned by subTypes includes both this class
	 * and all subtypes.
	 */
	Iterator subtypes = types.subTypes(whichClass);
	String className = null;
	EntryHandle result = null;
	boolean foundConflicts = false;
	EntryHolder holder = null;

	while (subtypes.hasNext()) {
	    className = (String) subtypes.next();
	    opsLogger.log(Level.FINEST, 
	        "OutriggerServerImpl: find: className = {0}", className);

	    holder = contents.holderFor(className);
	    result = holder.hasMatch(tmplRep, txn, takeIt, conflictSet,
				     lockedEntrySet, provisionallyRemovedEntrySet,
				     filters);
	    if (result != null) {
		return result;
	    }
	}

	// no result found
	return null;
    }
    
    /**
     * Generate a new ID. IDs are generated from a
     * <code>SecureRandom</code> object so that it is next to
     * impossible to forge an ID and so we don't have
     * to remember/restore a counter cross restarts.
     */
    static long nextID() {
	return idGen.nextLong();
    }

    // ------------------------------------------------------------
    // Contents method and related classes 
    // ------------------------------------------------------------
    public MatchSetData contents(EntryRep[] tmpls, Transaction tr,
				 long leaseTime, long limit)
        throws TransactionException, RemoteException
    {
	return doContents(tmpls, tr, leaseTime, limit, FilterSet.EMPTY);
    }

    /**
     * Shared implementation of unfiltered and B3-filtered {@code contents}. When
     * {@code filters} is non-empty the retained {@code ContentsQuery} gates every
     * batch — including every continuation batch via {@code nextBatch} — on the
     * applicable CEL predicate at the confirm window (site&nbsp;B, design memo
     * §1.4). {@code FilterSet.EMPTY} is a no-op (the unfiltered path unchanged).
     */
    private MatchSetData doContents(EntryRep[] tmpls, Transaction tr,
				 long leaseTime, long limit, FilterSet filters)
        throws TransactionException, RemoteException
    {
	if (opsLogger.isLoggable(Level.FINER)) {
	     opsLogger.log(Level.FINER,
		"contents:tmpls = {0}, tr = {1}, leaseTime = {2}, limit = {3}",
	        new Object[]{tmpls, tr, Long.valueOf(leaseTime), Long.valueOf(limit)});
	}

	checkForEmpty(tmpls, "Must provide at least one template");
	checkLimit(limit);

	for (int i=0; i<tmpls.length; i++) {
	    typeCheck(tmpls[i]);
	    if (tmpls[i] == null)
		tmpls[i] = EntryRep.matchAnyEntryRep();
	}

	/* Explicit check of leastTime, contentsLeasePolicy.grant
	 * won't check for leaseTime == 0, and we don't call grant at
	 * all if we decide we don't need a lease.
	 */
	if (leaseTime < 1 && leaseTime != Lease.ANY) {
	    throw logAndThrowIllegalArg(
		 new StringBuilder()
		     .append("leaseTime = ")
		     .append(leaseTime)
		     .append(", must be postive or Lease.ANY")
		     .toString());
	}

	ServerTransaction str = serverTransaction(tr);
	Txn txn = enterTxn(tr);

	/* Don't bother if transaction is not active,
	 * synchronize so we get the most recent answer,
	 * not because we need to make anything atomic.
	 */
	if (txn != null) {
	    synchronized(txn) {
		if (txn.getState() != ACTIVE)
		    throw throwNewCannotJoinException();
	    }
	}

	final Uuid uuid = UuidFactory.generate();
	final ContentsQuery contentsQuery = new ContentsQuery(uuid, tmpls,
							      txn, limit, filters);
	final EntryRep[] reps = contentsQuery.nextBatch(null,
   	    System.currentTimeMillis());

	if (reps[reps.length-1] == null) {
	    // Entire iteration in first batch - no record, no lease
	    return new MatchSetData(null, reps, -1);
	}

	// Need a lease and need to remember query
	final LeasePeriodPolicy.Result r = 
	    grant(contentsQuery, leaseTime, contentsLeasePolicy, 
		  "contentsLeasePolicy");

	contentsQueries.put(uuid, contentsQuery); // Very low probability of duplicate.
	return new MatchSetData(uuid, reps, r.duration);
    }

    public EntryRep[] nextBatch(Uuid contentsQueryUuid, Uuid entryUuid)
        throws NoSuchObjectException
    {
	opsLogger.entering("OutriggerServerImpl", "nextBatch");
	final ContentsQuery contentsQuery = 
	    (ContentsQuery)contentsQueries.get(contentsQueryUuid);
	if (contentsQuery == null)
	    throw throwNewNoSuchObjectException("Unkown MatchSet", opsLogger);

	final long now = System.currentTimeMillis();
	synchronized (contentsQuery) {
	    if (contentsQuery.getExpiration() <= now) {
		contentsQuery.cancel();
		throwNewNoSuchObjectException("Contents query expired", opsLogger);
	    }
	}
	 
	try {
	    return contentsQuery.nextBatch(entryUuid, now);
	} catch (TransactionException e) {
	    synchronized (contentsQuery) {
		contentsQuery.cancel();
	    }
	    throw throwNewNoSuchObjectException("Transaction no longer active",
						e, opsLogger);
	}
    }

    /**
     * Object that keeps the current state of contents queries. Holds
     * the expiration time as well as the current state of the iteration.
     */
    private class ContentsQuery implements LeasedResource {
	/** <code>Uuid</code> associated with this query and its lease */
	final private Uuid uuid;

	/** The <code>Set</code> of classes we need to search */
//	final private Set classes = new java.util.HashSet();

	/** An iteration into <code>classes</code> */
	final private Iterator classesIterator;

	/** The complete set of templates */
	final private EntryRep[] tmpls;

	/** The transaction the query is being performed under */
	final private Txn txn;

	/**
	 * The server-side CEL filter set gating every batch (B3, site&nbsp;B).
	 * {@link FilterSet#EMPTY} for an unfiltered contents query. Held in the
	 * retained query state so every continuation batch (via {@code nextBatch})
	 * re-enters the SAME filtered query by construction (design memo §1.4) —
	 * there is no separate unfiltered re-fetch to drop the filter on.
	 */
	final private FilterSet filters;

	/** Lock to prevent concurrent calls to <code>nextBatch</code> */
	final private Object lock = new Object();

	/** The current expiration time */
	private volatile long expiration;
	
	/** The current <code>ContinuingQuery</code> */
	private EntryHolder.ContinuingQuery currentQuery;

	/** 
	 * Number of elements left to return before reaching the 
	 * the client specified limit
	 */
	private long remaining;

	/** Uuid of the last entry returned */
	private Uuid lastEntry;

	/** Last batch of entries returned */
	private EntryRep[] lastBatch;

	/**
	 * Set of entries that we have encountered that have been
	 * provisionally removed
	 */
	final private Set<EntryHandle> provisionallyRemovedEntrySet
	    = Collections.newSetFromMap(
                RC.map(
                    new ConcurrentHashMap<Referrer<EntryHandle>,Referrer<Boolean>>(),
                    Ref.WEAK_IDENTITY,
                    Ref.STRONG, 
                    10000L, 
                    10000L
                )) ;

	private ContentsQuery(Uuid uuid, EntryRep[] tmpls, Txn txn, long limit) {
	    this(uuid, tmpls, txn, limit, FilterSet.EMPTY);
	}

	private ContentsQuery(Uuid uuid, EntryRep[] tmpls, Txn txn, long limit,
			      FilterSet filters) {
	    this.uuid = uuid;
	    this.tmpls = tmpls;
	    this.txn = txn;
	    this.filters = (filters == null) ? FilterSet.EMPTY : filters;
	    remaining = limit;
            Set classes = new java.util.HashSet(128);
	    for (int i=0; i<tmpls.length; i++) {
		final String whichClass = tmpls[i].classFor();
		final Iterator subtypes = types.subTypes(whichClass);
		while (subtypes.hasNext()) {
		    classes.add(subtypes.next());
		}		
	    }

	    classesIterator = classes.iterator();
	}
	
	private boolean advanceCurrentQuery(long now) {
	    while (classesIterator.hasNext()) {
		currentQuery = createQuery(tmpls, (String)classesIterator.next(),
					   txn, false, now, filters);
		if (currentQuery == null)
		    continue;

		return true;
	    }

	    return false; // done - no entries left
	}
	
	private EntryRep[] nextBatch(Uuid lastReceived, long now)
	    throws TransactionException 
	{
	    synchronized (lock) {
		if (lastReceived != null && !lastReceived.equals(lastEntry)) {
		    // Last batch must have been lost, send it again
		    return lastBatch;
		}

		// Get a currentQuery if we don't have one and restart it if we do.
		if (currentQuery == null) {
		    if (!advanceCurrentQuery(now)) {
			// Make sure the removal of any provisionally removed
			// entries are committed to disk before signaling
			// we are done.
			try {
			    waitOnProvisionallyRemovedEntries(
				provisionallyRemovedEntrySet);
			} catch (InterruptedException e) {
			    Thread.currentThread().interrupt();
			    throw new TransactionException("interrupted waiting on entry removal");
			}
			return new EntryRep[1];
		    }
		} else {
		    currentQuery.restart(now);
		}

		final Set conflictSet = new java.util.HashSet();		

		lastBatch = new EntryRep[nextLimit];
		int i = 0;
		while (remaining > 0 && i < lastBatch.length) {
		    final EntryHandle handle = 
			currentQuery.next(conflictSet, null, 
					  provisionallyRemovedEntrySet);
		    
		    if (handle == null) {
			if (advanceCurrentQuery(now)) {
			    // Don't add null to lastBatch...
			    continue;
			} else {
			    // done, but need to return current set. 
			    // Clear currentQuery so next call will return null
			    currentQuery = null;
			    break;
			}
		    }

		    lastBatch[i] = handle.rep();
		    i++;
		    remaining--;		    
		}

		monitor(conflictSet);
		if (i == 0) {
		    // special case of nothing left clear lastEntry
		    // currentQuery==null test will catch end condition
		    lastEntry = null;
		} else {
		    lastEntry = lastBatch[i-1].id();
		}
		return lastBatch;		    
	    }
	}

	/** 
	 * Remove this query, assumes caller holds lock on this
	 * object. Returns <code>true</code> if query has not
	 * been already removed.
	 */
	private boolean cancel() {
	    if (contentsQueries.remove(uuid) == null)
		return false;

	    expiration = Long.MIN_VALUE;	   	    
	    return true;
	}

	public void setExpiration(long newExpiration) {
	    expiration = newExpiration;
	}

	public long getExpiration() {
	    return expiration;
	}

	public Uuid getCookie() {
	    return uuid;
	}
    }

    // ------------------------------------------------------------
    //  ServiceProxyAccessor implementation
    // ------------------------------------------------------------
    public Object getServiceProxy() {
	opsLogger.entering("OutriggerServerImpl", "getServiceProxy");
	return spaceProxy;
    }

    synchronized Object getProxy() {
	return ourRemoteRef;
    }

    // ------------------------------------------------------------
    //			Admin stuff
    // ------------------------------------------------------------

    /**
     * Return a proxy that implements that <code>JavaSpaceAdmin</code>
     * interface.
     *
     * @see JavaSpaceAdmin
     */
    @Override
    public Object getAdmin() {
	opsLogger.entering("OutriggerServerImpl", "getAdmin");
	return adminProxy;
    }

    // purposefully inherit doc comment
    // Implementation of the OutriggerAdmin interface
    @Override
    public JavaSpace space() {
	opsLogger.entering("OutriggerServerImpl", "space");
	return spaceProxy;
    }

    // purposefully inherit doc comment
    @Override
    public Uuid contents(EntryRep tmpl, Transaction tr)
	throws TransactionException, RemoteException
    {
	iteratorLogger.entering("OutriggerServerImpl", "contents");

	typeCheck(tmpl);
	ServerTransaction str = serverTransaction(tr);

	Txn txn = enterTxn(tr);

	/* Don't bother if transaction is not active,
	 * synchronize so we get the most recent answer,
	 * not because we need to make anything atomic.
	 */
	if (txn != null) {
	    synchronized(txn) {
		if (txn.getState() != ACTIVE)
		    throw throwNewCannotJoinException();
	    }
	}

	final Uuid uuid = UuidFactory.generate();
	iterations.put(uuid, new IteratorImpl(tmpl, txn));
	return uuid;
    }

    @Override
    public EntryRep[] nextReps(Uuid iterationUuid, int max, 
			       Uuid entryUuid) 
	throws NoSuchObjectException 
    {
	iteratorLogger.entering("OutriggerServerImpl", "nextReps");

	final IteratorImpl iterImpl = 
	    (IteratorImpl)iterations.get(iterationUuid);
	if (iterImpl == null)
	    throw throwNewNoSuchObjectException("Unknown iteration", 
						iteratorLogger);

	return iterImpl.nextReps(max, entryUuid);
    }

    @Override
    public void delete(Uuid iterationUuid, Uuid entryUuid) 
	throws NoSuchObjectException 
    {
	iteratorLogger.entering("OutriggerServerImpl", "delete");

	final IteratorImpl iterImpl = 
	    (IteratorImpl)iterations.get(iterationUuid);
	if (iterImpl == null)
 	    throw throwNewNoSuchObjectException("Unknown iteration", 
						iteratorLogger);

	iterImpl.delete(entryUuid);
    }

    @Override
    public void close(Uuid iterationUuid) throws NoSuchObjectException {
	iteratorLogger.entering("OutriggerServerImpl", "close");

	final IteratorImpl iterImpl = 
	    (IteratorImpl)iterations.remove(iterationUuid);
	if (iterImpl == null)
	    throw throwNewNoSuchObjectException("Unknown iteration", 
						iteratorLogger);

	iterImpl.close();
    }

    /**
     * Destroy this space, exiting when finished.  This unregisters
     * itself and related objects, and then destroys the persistent
     * state.
     */
    @Override
    public void destroy() {
	iteratorLogger.entering("OutriggerServerImpl", "destroy");

	serverGate.rejectCalls(
	    new NoSuchObjectException("Service is destroyed"));
	(new DestroyThread()).start();
	lifecycleLogger.log(Level.INFO, 
	    "Outrigger server destroy thread started: {0}", this);
    }

    /**
     * Termination thread code.  We do this in a separate thread
     * so the destroy call has a chance to return normally.
     */
    private class DestroyThread extends Thread {

        /** Create a non-daemon thread */
        public DestroyThread() {
            super("DestroyThread");
            /* override inheritance from RMI daemon thread */
            setDaemon(false);
        }

        public void run() {
	    lifecycleLogger.log(Level.FINE, 
		"Outrigger server destroy thread running: {0}", this);

	    // Do this early so people will stop finding us.

	    try {
		logDestroyPhase("destroying JoinManager");
		joinStateManager.destroy();
	    } catch (Exception t) {
		logDestroyProblem("destroying JoinManager", t);
	    }	

	    // Want to unregister before unexporting so a call can't
	    // sneak in and re-activate us
	    if (activationID != null) {  // In an activation group
		try {
		    //shared VM -- just unregister this object
		    logDestroyPhase("unregistering object");
		    activationSystem.unregisterObject(activationID);
		} catch (Exception t) {
		    logDestroyProblem("unregistering server", t);
		}
	    }
	
	    // Attempt to unexport this object -- nicely first
	    logDestroyPhase("unexporting force = false");
	    long now = System.currentTimeMillis();
	    long end_time = now + maxUnexportDelay;
	    if (end_time < 0) {
		// overflow
		end_time = Long.MAX_VALUE;
	    }
	    
	    boolean unexported = false;
	    try {
		while ((!unexported) && (now < end_time)) {
		    /* wait for any pending operations to complete */
		    unexported = exporter.unexport(false);
		
		    if (!unexported) {
			try {
			    /* Sleep for a finite time instead of yield.
			     * In most VMs yield is a no-op so if 
			     * unexport(false) is not working (say because
			     * there is a blocking query in progress) a
			     * yield here results in a very tight loop
			     * (plus there may be no other runnable threads)
			     */
			    final long sleepTime = 
				Math.min(unexportRetryDelay, end_time - now);

			    /* sleepTime must > 0, unexportRetryDelay is
			     * > 0 and if now >= end_time we would have
			     * fallen out of the loop
			     */
			    sleep(sleepTime);
			    now = System.currentTimeMillis();
			} catch (InterruptedException e) {
			    // should never happen, but if it does break
			    // and fall through to force = true case
			    logDestroyProblem("unexport retry delay sleep", e);
			    break;
			}
		    }
		}
	    } catch (Throwable t) {
		logDestroyProblem(
		    "trying \"nice\" unexport, will try forceful unexport", t);
	    }

	    // Attempt to forcefully unexport this object, if not
	    // already done. We retry even if the nice attempt
	    // failed with an exception on the assumption that
	    // a diffrent codepath in unexport might get further
	    if (!unexported) {
		/* Attempt to forcefully export the service */
		logDestroyPhase("unexporting force = true");
		try {
		    unexported = exporter.unexport(true);
		} catch (Throwable t) {
		    logDestroyProblem("trying forceful unexport", t);
		}
	    }
	

	    //
	    // Attempt to stop all running threads
	    //
	    try {
		logDestroyPhase("destroying txnMonitor");
	        txnMonitor.destroy(maxLogCloseDelay);
	    } catch (Exception t) {
		logDestroyProblem("destroying txnMonitor", t);
    	    }
	    
	    try {
		logDestroyPhase("terminating notifier");
		notifier.terminate();
	    } catch (Exception t) {
		logDestroyProblem("terminating notifier ", t);
	    }

	    logDestroyPhase("terminating operation journal");
	    operationJournal.terminate();

	    destroyReaper(templateReaperThread);
	    destroyReaper(entryReaperThread);
	    destroyReaper(contentsQueryReaperThread);

	    if (expirationOpQueue != null) {
		logDestroyPhase("terminating expiration op queue");
		expirationOpQueue.terminate();
	    }

	    /* Not without limit. Any of these may be waiting for the log: the
	     * journal and the expiration queue write to it, and a reaper locks
	     * entries and watchers that a lease renewal keeps locked while it
	     * writes. Behind a record that does not finish they never end, and
	     * this thread would not get to the store, whose own wait for the
	     * log is limited. All have been told to stop, so one limit covers
	     * them together. LogStore refuses the record of one still running
	     * once it has stopped its log; the Store contract does not ask
	     * that of other stores.
	     */
	    logDestroyPhase("joining operation journal, reapers and expiration op queue");
	    joinWithinLimit(lifecycleLogger, maxLogCloseDelay, operationJournal,
		templateReaperThread, entryReaperThread,
		contentsQueryReaperThread, expirationOpQueue);

	    if (store != null) {
		try {
		    logDestroyPhase("destroying store");
		    store.destroy();
		} catch (Exception t) {
		    logDestroyProblem("destroying store", t);
		}
	    }

            if (activationID != null) {         
		logDestroyPhase("calling ActivationGroup.inactive");
                try {
                    ActivationGroup.inactive(activationID, exporter);
                } catch (RemoteException e) {
		    logDestroyProblem("calling ActivationGroup.inactive", e);
                } catch (ActivationException e) {
		    logDestroyProblem("calling ActivationGroup.inactive", e);
                }	
	    }

	    if (lifeCycle != null) {
		// runtime has a ref to the serverGate, not this
		logDestroyPhase("calling lifeCycle.unregister");
		lifeCycle.unregister(serverGate);
	    }
	    
	    if (loginContext != null) {
		try {
		    logDestroyPhase("logging out");
		    loginContext.logout();
		} catch (Exception e) {
		    logDestroyProblem("logging out", e);
		}
	    }

	    lifecycleLogger.log(Level.INFO, 
	        "Outrigger server destroy thread finished: {0}", this);
        }
    }

    /** Shutdown a reaper as part of a controlled tear-down */
    private void destroyReaper(Reaper r) {
	logDestroyPhase(new StringBuilder().append("stopping ").append(r.getName()).toString());
	r.kill();
    }

    /** log exception encountered in destroy thread */
    private void logDestroyProblem(String part, Throwable t) {
	lifecycleLogger.log(Level.INFO, new StringBuilder()
	    .append("exception encountered ")
	    .append(part)
	    .append(", continuing")
	    .toString(), t);
    }

    /** log phase of destroy thread */
    private void logDestroyPhase(String part) {
	if (lifecycleLogger.isLoggable(Level.FINER))
	    lifecycleLogger.log(Level.FINER, 
				new StringBuilder()
				    .append("outrigger server:")
				    .append(part)
				    .append(":")
				    .append(this)
				    .toString());
    }

    // Methods required by JoinAdmin
    // Inherit java doc from super type
    public Entry[] getLookupAttributes() {
	joinLogger.entering("OutriggerServerImpl", "getLookupAttributes");
	return joinStateManager.getLookupAttributes();
    }

    // Inherit java doc from super type
    public void addLookupAttributes(Entry[] attrSets) {
	joinLogger.entering("OutriggerServerImpl", "addLookupAttributes");
	joinStateManager.addLookupAttributes(attrSets);
    }

    // Inherit java doc from super type
    public void modifyLookupAttributes(Entry[] attrSetTemplates, 
				       Entry[] attrSets) 
    {
	joinLogger.entering("OutriggerServerImpl", "modifyLookupAttributes");
	joinStateManager.modifyLookupAttributes(attrSetTemplates, attrSets);
    }
  
    // Inherit java doc from super type
    public String[] getLookupGroups() {
	joinLogger.entering("OutriggerServerImpl", "getLookupGroups");
	return joinStateManager.getLookupGroups();
    }

    // Inherit java doc from super type
    public void addLookupGroups(String[] groups) {
	joinLogger.entering("OutriggerServerImpl", "addLookupGroups");
	joinStateManager.addLookupGroups(groups);
    }

    // Inherit java doc from super type
    public void removeLookupGroups(String[] groups) {
	joinLogger.entering("OutriggerServerImpl", "removeLookupGroups");
	joinStateManager.removeLookupGroups(groups);
    }

    // Inherit java doc from super type
    public void setLookupGroups(String[] groups) {
	joinLogger.entering("OutriggerServerImpl", "setLookupGroups");
	joinStateManager.setLookupGroups(groups);
    }

    // Inherit java doc from super type
    public LookupLocator[] getLookupLocators() {
	joinLogger.entering("OutriggerServerImpl", "getLookupLocators");
	return joinStateManager.getLookupLocators();
    }

    // Inherit java doc from super type
    public void addLookupLocators(LookupLocator[] locators) 
        throws RemoteException
    {
	joinLogger.entering("OutriggerServerImpl", "addLookupLocators");
	joinStateManager.addLookupLocators(locators);
    }

    // Inherit java doc from super type
    public void removeLookupLocators(LookupLocator[] locators) 
        throws RemoteException
    {
	joinLogger.entering("OutriggerServerImpl", "removeLookupLocators");
	joinStateManager.removeLookupLocators(locators);
    }

    // Inherit java doc from super type
    public void setLookupLocators(LookupLocator[] locators) 
        throws RemoteException
    {
	joinLogger.entering("OutriggerServerImpl", "setLookupLocators");
	joinStateManager.setLookupLocators(locators);
    }

    /**
     * An iterator that returns all the reps in the space that are of
     * at least the given class.  It works through the contents of each
     * <code>EntryHolder</code> in turn, exhausting each holder's enumerated
     * contents.
     *
     * @see EntryHolder#contents
     */
    private class AllReps implements RepEnum {
	RepEnum		curEnum;	// current unexhausted enum (or null)
	final Stack		toDo;		// classes left to do
	final Txn		txn;		// txn under which this is done

	/** Create a new <code>AllReps</code> object for the given class. */
	AllReps(String classFor, Txn txn) {
	    toDo = new Stack();
	    this.txn = txn;
	    setup(classFor);		// start with this class
	}

	/**
	 * Set up the enumerator for the given class, adding any of its
	 * subclasses to the <code>toDo</code> stack.  Only direct subclasses
	 * are added -- the rest will be picked up when the subclasses are
	 * set up.
	 */
	private synchronized void setup(String classFor) {
	    if (classFor == null)
		return;

	    /* Get only entries that are the same type (or a subtype)
	     * of the template (types.subTypes() gives us classFor too)
	     * Note, types.subTypes() handles the case of 
	     * classFor being EntryRep.matchAnyClassName()
	     */
	    final Iterator matchingTypes = types.subTypes(classFor);
	    while (matchingTypes.hasNext()) {
		toDo.push((String)matchingTypes.next());
	    }

	    if (!toDo.isEmpty())	     //no holders means nothing to do
	        curEnum = enumFor((String)toDo.pop());
	}

	/** 
	 * Return the <code>RepEnum</code> for the given class.
	 */
	private RepEnum enumFor(String classFor) {
	    EntryHolder holder = contents.holderFor(classFor);
	    return holder.contents(txn);
	}

	// purposefully inherit doc comment
	public synchronized EntryRep nextRep() {
	    /*
	     * We loop to handle the case where the list of elements for
	     * a type is empty, which means we have to proceed immediately
	     * onward to the next type.
	     */
	    for (;;) {
		if (curEnum == null) {		     // already exhausted all
		    return null;
		}

		EntryRep rep = curEnum.nextRep();    // get next rep
		if (rep != null) {		     // if there is one
		    return rep;			     // ... just return it
		}

		// current enum is exhausted, try the next
		if (toDo.isEmpty()) {		     // if no more to try
		    curEnum = null;		     // exhausted all
		    return null;
		}

		curEnum = enumFor((String)toDo.pop());	// setup next class
	    }
	}
    }

    /**
     * Implementation of the remote iteration interface.
     */
    private class IteratorImpl {
	/** The template the match */
	private final EntryRep tmpl;

	/** RepEnum for all potential matches */
	private RepEnum repEnum;

	/** <code>true</code> if closed, <code>false</code> otherwise */
	boolean		closed;

	/** 
	 * Last batch of <code>EntryRep</code> objects sent to the
         * client. 
	 */
	private EntryRep lastBatch[] = null;

	/** <code>Uuid</code> of last entry in <code>lastBatch</code>. */
	private Uuid lastId = null;

	/**
	 * Create a <code>RemoteIterImpl</code> object to return all
	 * objects that match the given template.
	 */
	IteratorImpl(EntryRep tmpl, Txn txn) {
	    if (tmpl == null)
		tmpl = EntryRep.matchAnyEntryRep();	      // get all
	    this.tmpl = tmpl;
	    repEnum = new AllReps(tmpl.classFor(), txn);
	}

	/**
	 * Utility to set <code>lastBatch</code> and <code>lastId</code>.
	 */
	private void rememberLast(EntryRep[] newLast) {
	    lastBatch = newLast;
	    if (newLast == null) 
		lastId = null;
	    else
		lastId = lastBatch[lastBatch.length-1].id();
	}
	
	// inherit doc comment
	public synchronized EntryRep[] nextReps(int max, Uuid id) {
	    if (closed && id != null && lastId == null)
		// They never got the null
		return null;

	    assertOpen();
	    if (id != null && lastId == null) {
		throw logAndThrow(new InternalSpaceException("First call to RemoteIter.next() should have id == null"),
		     iteratorLogger);
	    }

	    // Did the client get the result of the last call?
	    if (id != null && lastId != null && !id.equals(lastId)) 
		// No, must have been a RemoteException on the 
		// return, re-send the last batch of entries
		return lastBatch;
		
	    /* Otherwise the last call must have gotten through, move
	     * forward.
	     */
	     
	    if (repEnum == null) {		     // already exhausted all
		close();			     // consider it closed
		return null;
	    }

	    if (max <= 0 && max != JavaSpaceAdmin.USE_DEFAULT)
		throw new AssertionError("Invalid iterator proxy");

	    if (max == JavaSpaceAdmin.USE_DEFAULT)
		max = 128;

	    final int limit = Math.min(max, 512);    // no more than 512
	    EntryRep[] reps = new EntryRep[limit];   // assume we'll fill it

	    // look for entries in reps that are at least the right type
	    int i = 0;

	    while (i < reps.length) {
		reps[i] = repEnum.nextRep();

		if (reps[i] == null) {	// reached the end
		    repEnum = null;	// let the GC work -- it may be some
					// time before this object is GCed
		    if (i == 0) {	// found nothing on this round
			close();
			return null;
		    }
		    EntryRep[] r = new EntryRep[i];
		    System.arraycopy(reps, 0, r, 0, r.length);
		    rememberLast(r);
		    return r;
		}

		// if this is a match, add it to the list
		if (tmpl.matches(reps[i])) {
		    i++;
		}
	    }

	    rememberLast(reps);
	    return reps;	// filled up the array -- return it
	}

	/**
	 * Delete the entry of the given class and id.  We use class
	 * to get us to the proper <code>EntryHolder</code> efficiently.
	 */
	public synchronized void delete(Uuid id) {
	    assertOpen();
	    try {
		boolean found = false;
		for (int i=0; i<lastBatch.length; i++) {
		    if (lastBatch[i].id().equals(id)) {
			found = true;
			break;
		    }
		}

		if (!found) {
		    throw logAndThrow(
			 new InternalSpaceException("Asked to delete entry not returned by last nextReps() call"),
			 iteratorLogger);
		}

		cancel(id);
	    } catch (UnknownLeaseException e) {
		// doesn't matter if cancel fails, since that means
		// the entry is already gone.
	    }
	}

	/**
	 * Close operations on this iterator.
	 */
	public synchronized void close() {
	    closed = true;
	    repEnum = null;
	    rememberLast(null);
	}

	/**
	 * Throw IllegalStateException if operations happen on closed
	 * iterator.
	 */
	private void assertOpen() throws IllegalStateException {
	    if (closed) {
		throw logAndThrow(new IllegalStateException(
		    "closed AdminIterator"), iteratorLogger);
	    }
	}
    }

    // ------------------------------------------------------------
    //			Recover stuff
    // ------------------------------------------------------------

    /**
     * Recover the id from the previous session and determine the new basis
     * value for the seq numbers issued by this session.
     *   
     * The typical usage for this routine is to read from permanent store
     * somehow the previous sessionId (basis) for sequence numbers used
     * by the last invocation of Outrigger. This value is then passed into
     * this routine where a new basis is computed. That newly computed value
     * should then be stored in persistent store so the next time we crash
     * we can bump the value again.
     *   
     * Once the store has recovered the new sessionId should be persisted
     * by calling bootOp(...,sessionId)
     *   
     * @param sessionId Value used by the previous invocation of Outrigger
     *   
     * @see LogOps#bootOp
     */  
    public void recoverSessionId(long sessionId) {
            long    bumpValue = Integer.MAX_VALUE;

            this.sessionId.addAndGet(bumpValue);
    }

    /**
     * Recovery format guard, unconditional (DER-only, JGDMS 4.0.0 --
     * {@code SOW-Outrigger-DER-Only-JOSS-Rejection.md} sec.3 item 2):
     * fail closed if the format recovered from a populated snapshot is
     * anything but {@link MarshallingFormat#ATOMIC_DER}. Called by the
     * store once, before any entry/registration recovery is dispatched
     * and before any log consumption mutates the store (see
     * {@code BackEnd.setupStore}), so a refused JOSS-era store is left
     * pristine on disk for offline conversion (empty store: never called
     * -- an empty store has no prior format and is a legal DER birth).
     *
     * <p>The refusal is a <em>checked</em>
     * {@link IncompatibleStoreException} so it travels the
     * {@code PrivilegedExceptionAction} path in {@link #start} and the
     * cleanup block runs: the endpoint is only exported <em>after</em>
     * successful store recovery, so a refused store never had a live
     * endpoint, and every started non-daemon thread is torn down --
     * fail-loud AND fail-clean.
     *
     * @param format the marshalling format token recovered from the store
     * @throws IncompatibleStoreException if <code>format</code> is not
     *         {@code ATOMIC_DER}
     */
    public void recoverEntryFormat(String format)
	throws IncompatibleStoreException
    {
	final String required = entryFormat().getFormat();
	if (!required.equals(format)) {
	    throw new IncompatibleStoreException(
		new StringBuilder()
		    .append("Refusing to start: this persistent store was born with ")
		    .append("marshalling format ")
		    .append(format)
		    .append(", but Outrigger is ")
		    .append(required)
		    .append("-only in JGDMS 4.0.0: the legacy JOSS ")
		    .append("marshalling format has been withdrawn ")
		    .append("(SOW-Outrigger-DER-Only-JOSS-Rejection.md). The store ")
		    .append("has not been modified. To keep its contents, convert ")
		    .append("the store offline with the JOSS-to-DER store converter ")
		    .append("(SOW-Entry-ATOMIC-DER-Migration.md sec.4, task A5) and ")
		    .append("restart; to discard them, point the service at a fresh ")
		    .append("persistence directory.")
		    .toString());
	}
    }

    public void recoverJoinState(StoredObject state) throws Exception {
	state.restore(joinStateManager);
    }

    public void recoverWrite(StoredResource entry, Long txnId)
	throws Exception 
    {
	EntryRep rep = new EntryRep();
	Txn txn = getRecoveredTxn(txnId);
	entry.restore(rep);

	/* Restore the type hash map, should never happen, but
	 * will throw exception if we get a hash mismatch
	 */
	recordTypes(rep);

	final EntryHolder holder = contents.holderFor(rep);
	final EntryHandle handle = holder.newEntryHandle(rep, txn);
	addWrittenRep(handle, holder, txn);
    }

    public void recoverTake(Uuid cookie, Long txnId) throws Exception {
	final EntryHandle handle = contents.handleFor(cookie);
	EntryHolder holder = contents.holderFor(handle.rep());
	Txn txn = getRecoveredTxn(txnId);
	holder.recoverTake(handle, txn);
    }

    public void recoverTransaction(Long txnId, StoredObject transaction) 
	throws Exception 
    {
	Txn txn = new Txn(txnId.longValue());
	transaction.restore(txn);
	recoveredTxns.put(txnId, txn);
    }

    private Txn getRecoveredTxn(Long txnId) {
	if (txnId == null)
	    return null;

	Txn txn = recoveredTxns.get(txnId);
	if (txn == null)
	    throw new InternalSpaceException("recover of write/take with unknown txnId" );
	return txn;
    }

    public void recoverRegister(StoredResource registration, String type,
				StoredObject[] storedTemplates)
	throws Exception 
    {
	final StorableResource reg;
	if (type.equals("StorableEventWatcher")) {
	    assert storedTemplates.length == 1;
	    reg = new StorableEventWatcher(0, operationJournal.currentOrdinal(),
					   getSessionId());
	} else if (type.equals("StorableAvailabilityWatcher")) {
	    reg = new StorableAvailabilityWatcher(0, 
		operationJournal.currentOrdinal(), getSessionId());
	} else {
	    throw new AssertionError(new StringBuilder()
	        .append("Unknown registration type (")
	        .append(type)
	        .append(") while recovering event registration")
	        .toString());
	}

	registration.restore(reg);

	/* Restore the templates into an array, but do NOT make the watcher visible
	 * to the journal yet: a filtered registration must have its CEL FilterSet
	 * rebuilt and installed BEFORE it can ever be handed a transition, or there
	 * would be an unfiltered-delivery window (fail-open). */
	final EntryRep[] tmpls = new EntryRep[storedTemplates.length];
	for (int i=0; i<storedTemplates.length; i++) {
	    final EntryRep templ = new EntryRep();
	    storedTemplates[i].restore(templ);
	    /* No typeCheck and no recordTypes here, on purpose. A registered
	     * template is not a stored entry, and since templates stopped
	     * recording (CL-TURNSTILE-0003) the log may hold a template that
	     * disagrees with an entry written after it. MEASURED 2026-12-14
	     * (snaplogstore: BackEnd.setupStore replays entries before registrations; one
	     * build each; PoisonSuperclassesRestartTest
	     * f3_registeredTemplateWithForgedHashesDoesNotStopTheRestart):
	     * with either call added here the restart failed with "Error
	     * recovering registrations" (Class mismatch), so a client that
	     * may only register for events could stop the restart.
	     */
	    tmpls[i] = setupTmpl(templ);
	}

	/* B3 durability: if this registration carried a CEL filter, rebuild its
	 * FilterSet by RE-ADMITTING the persisted envelope against the recovered
	 * templates (re-verify => fail-closed). If it cannot be faithfully
	 * reconstructed, DROP the registration (the client's lease lapses) rather
	 * than recover it UNFILTERED; the durable record is left in place (not
	 * cancelled). */
	final FilteredWatcher fw = (FilteredWatcher) reg;
	final byte[] env = fw.filterEnvelope();
	if (env != null) {
	    final FilterSet fs;
	    try {
		fs = rebuildFilterSet(env, tmpls);
	    } catch (FilterRejectedException | RuntimeException e) {
		opsLogger.log(Level.SEVERE,
		    new StringBuilder()
		        .append("Dropping filtered event registration {0} on recovery: its CEL ")
		        .append("filter could not be reconstructed ({1}). The registration is ")
		        .append("NOT recovered (fail-closed; never delivered unfiltered); the ")
		        .append("client''s lease will lapse. The durable record is retained.")
		        .toString(),
		    new Object[]{reg.getCookie(), e});
		return; // not added to templates, not put in eventRegistrations
	    }
	    fw.setFilters(fs);
	}

	// Only now make the watcher visible to the journal.
	for (int i=0; i<tmpls.length; i++) {
	    templates.add((TransitionWatcher)reg, tmpls[i]);
	}

	eventRegistrations.put(reg.getCookie(), reg);
    }

    public void recoverUuid(Uuid uuid) {
	topUuid = uuid;
    }

    // ------------------------------------------------------------
    //                  ServerProxyTrust stuff
    // ------------------------------------------------------------
    public TrustVerifier getProxyVerifier() {
	opsLogger.entering("OutriggerServerImpl", "getProxyVerifier");
	return new ProxyVerifier(ourRemoteRef, topUuid);
    }

    // ------------------------------------------------------------
    //			Transaction stuff
    // ------------------------------------------------------------

    /**
     * This method takes a transactional semantic object
     * <code>baseTr</code> (the transaction object passed to us by the
     * client) and retrieves the associated <code>Txn</code> object
     * (the internal representation for that transaction) from the
     * space's records.  If no <code>Txn</code> object is associated
     * with the given semantic object, a new <code>Txn</code> object is
     * created, associated and recorded.
     */
    private Txn enterTxn(Transaction baseTr) 
	throws TransactionException, RemoteException
    {
	txnLogger.entering("OutriggerServerImpl", "enterTxn");
	if (baseTr == null)
	    return null;

	ServerTransaction tr = serverTransaction(baseTr);
	if (tr.isNested()) {
	    final String msg = "subtransactions not supported";
	    final CannotNestException cne = new CannotNestException(msg); 
	    txnLogger.log(Levels.FAILED, msg, cne); 
	    throw cne;
	}
		

	Txn txn = null;
	try {
	    txn = txnTable.get(tr.mgr, tr.id);
	} catch (IOException e) {
	} catch (ClassNotFoundException e) {
	} catch (SecurityException e) {
	    /* ignore all of these exceptions. These all indicate
	     * that there is at least one broken Txn with the same
	     * id as baseTr. Either these Txns are not associated
	     * with baseTr, in which case joining baseTr is fine, or
	     * one of them is associated with baseTr, in which case
	     * baseTr must be not be active (because only inactive
	     * Txn objects can be broken) and the join bellow will fail
	     */
	}

	/*
	 * If we find the txn with the probe, we're all done. Just return.
	 * Otherwise, we need to join the transaction. Of course, there
	 * is a race condition here. While we are attempting to join,
	 * others might be attempting to join also. We are careful 
	 * to ensure that only one of the racing threads is able to 
	 * update our internal data structures with our internal 
	 * representation of this transaction.
	 * NB: There are better ways of doing this which could ensure
	 *     we never make an unnecessary remote call that we may
	 *     want to explore later.
	 */
	if (txn == null) {
	    final TransactionManager mgr = 
		(TransactionManager)
		    transactionManagerPreparer.prepareProxy(tr.mgr);
	    tr = new ServerTransaction(mgr, tr.id);
	    tr.join(participantProxy, crashCount);
	    txn = txnTable.put(tr);
            }

        return txn;
    }

    /**
     * Look in the table for the <code>Txn</code> object for the given
     * manager/id pair.  If there is one, return it.  If there isn't
     * one, throw <code>UnknownTransactionException</code>.
     */
    private Txn getTxn(TransactionManager mgr, long id)
	throws UnknownTransactionException, UnmarshalException
    {
	Txn txn;
	try {
	    txn = (Txn) txnTable.get(mgr, id);
	} catch (IOException e) {
	    throw brokenTxn(mgr, id, e);
	} catch (ClassNotFoundException e) {
	    throw brokenTxn(mgr, id, e);
	}

	if (txnLogger.isLoggable(Level.FINEST)) {
	    txnLogger.log(Level.FINEST, 
	        "OutriggerServerImpl: getTxn got Txn={0}", txn);
	}

        if (txn == null) {
	    final String msg = new StringBuilder()
	        .append("unknown transaction [mgr:")
	        .append(mgr)
	        .append(", id:")
	        .append(id)
	        .append("], passed to abort/prepare/commit")
	        .toString();
	    final UnknownTransactionException ute = 
		new UnknownTransactionException(msg);
	    if (txnLogger.isLoggable(Levels.FAILED))
		txnLogger.log(Levels.FAILED, msg, ute);
	    throw ute;
	}
        return txn;
    }

    /**
     * Create, log, and throw a new UnmarshalException to represent
     * a transaction recovery failure 
     */
    private UnmarshalException brokenTxn(TransactionManager mgr, long id,
					 Exception nested)
	throws UnmarshalException
    {
	final UnmarshalException ue = new UnmarshalException(
            new StringBuilder()
                .append("Outrigger has a transaction with this id(")
                .append(id)
                .append("), but can't")
                .append("unmarshal its copy of manager to confirm it is the same ")
                .append("transaction")
                .toString(),
	    nested);
	
	final String msg = new StringBuilder()
	    .append("the unmarshalling/preparation failure of one ")
	    .append("or more transaction managers has prevented outrigger from ")
	    .append("processing an abort/prepare/commit for transaction [mgr:")
	    .append(mgr)
	    .append(", id:")
	    .append(id)
	    .append("]")
	    .toString();
        
	txnLogger.log(Level.INFO, msg, ue);
	throw ue;
    }

    
    /**
     * We assume that each <code>Transaction</code> object sent to the
     * space is actually the <code>ServerTransaction</code> subtype.
     * This method does the downcast, and turns an error into the
     * appropriate <code>UnknownTransactionException</code> exception.
     */
    private ServerTransaction serverTransaction(Transaction baseTr)
        throws UnknownTransactionException
    {
        try {
            return (ServerTransaction) baseTr;
        } catch (ClassCastException e) {
	    final String msg = new StringBuilder()
	        .append("unexpected transaction type:")
	        .append(baseTr.getClass())
	        .toString();
	    final UnknownTransactionException ute = 
		new UnknownTransactionException(msg);
	    if (txnLogger.isLoggable(Levels.FAILED))
		txnLogger.log(Levels.FAILED, msg, ute);
	    throw ute;
        }
    }

    //---------------------------------------------------
    // TransactionParticipant methods
    //---------------------------------------------------

    /* There is a set of issues around persistence, locking, and
     * transaction state changes. In general we would like to persist
     * state changes before changing the in memory state - this way a
     * new state won't become visible to clients, and then revert back
     * to the old state if we get an IOException before/while
     * persisting that change. In particular this can be an issue when
     * aborting a prepared take. Say the space has one entry, `E', and
     * E has been taken under the transaction `T' and that T has been
     * prepared. A read with a non-zero timeout using E as the
     * template would block. If an abort came in and we made the abort
     * visible in memory but then crashed before (or while) persisting
     * the abort, the read could return E before the crash - if the
     * space came back up and the client called again read but with a
     * 0 timeout it would most likely get null.
     * 
     * The flip side is that we have to make sure that the record that
     * moves a transaction out of the active state is written after
     * all the operational records associated with that
     * transaction. This could be accomplished by wrapping all writeOp
     * and takeOp calls w/ non null transactions in
     * ensureActive/allowStateChange pairs and writing the
     * prepare/commit/abort record after moving the transaction to the
     * new state in memory. But this conflicts with the previous
     * paragraph.
     * 
     * The final option is to make change of in memory data structures
     * and the writing of prepare/commit/abort record atomic with
     * respect to operations under the transaction. This requires
     * holding some sort of lock while writing to disk, we normally
     * avoid this, but in this case it is ok since it will only effect
     * operations on/under a given transaction and they need to be
     * serialized anyway.
     *
     * The last wrinkle is operations that are blocking on a
     * transaction. A query that is blocked on transaction resolution
     * will get notified of transaction resolution via the
     * OperationJournal. We make sure these operations don't see
     * inconsistent states by posting to the OperationJournal after
     * the appropriate log records have been written to disk and after
     * the appropriate in memory state changes have been made.
     */
    public int prepare(TransactionManager mgr, long id)
	throws UnknownTransactionException, UnmarshalException
    {
	//The Space will make sure that for each action
	//under the given transaction, a record is
	//flushed to the log.

	txnLogger.entering("OutriggerServerImpl", "prepare");

	Txn txn = getTxn(mgr, id);

	/* The vote and its record are made under the txn's monitor, and
	 * abort() logs under it too. An abort then comes wholly before this,
	 * and no prepare record follows it, or wholly after. A prepare record
	 * after an abort record would be recovered as a prepared transaction
	 * without its writes and takes.
	 *
	 * The store writes the record on this thread and returns when it is
	 * synced, so the monitor is held for that long. Txn.store takes the
	 * monitor again while the record is serialised, which is safe only
	 * because this thread holds it. A store's own lock is taken after
	 * this monitor, never before it.
	 */
	final int result;
	synchronized (txn) {
	    /* Make all state changes (in memory and on disk) atomic wrt.
	     * to operations trying to use the txn. This releases the
	     * monitor while it waits, so the state is read after it.
	     */
	    txn.makeInactive();

	    // already prepared: recovered, or asked again
	    if (txn.getState() == PREPARED)
		return PREPARED;

	    result = txn.prepare(this);
	    if (result == PREPARED && log != null)
		log.prepareOp(txn.getId(), txn);
	}
	if (result == NOTCHANGED || result == ABORTED) {

	    // log that the txn's operations are to be discarded
	    if (log != null)
		log.abortOp(txn.getId());

	    txnTable.remove(mgr, id);
	}
	return result;
    }

    // inherit doc comment
    public void commit(TransactionManager mgr, long id)
	throws UnknownTransactionException, UnmarshalException
    {
	//The changes logged since the last sync point
	//will now be rolled forward.
	txnLogger.entering("OutriggerServerImpl", "commit");

	Txn txn = getTxn(mgr, id);

	/* Only a transaction that voted PREPARED is committed. The store
	 * applies a commit record whatever state it holds for the
	 * transaction, so a record for one that never prepared would commit
	 * its writes and takes at the next recovery. This is a consistency
	 * check, not an access control: a caller that can call this method
	 * can call prepare() first.
	 *
	 * The check, the record and the state change are made under the
	 * txn's monitor, as in prepare() and abort(), so an abort comes
	 * wholly before this, and no commit record follows an abort record,
	 * or wholly after. The refusal comes before makeInactive(), which
	 * would end the transaction's operations for good, and leaves the
	 * transaction in the table for its manager to prepare or abort.
	 *
	 * The commit record is written and synced on this thread under the
	 * monitor, as the prepare record is (see prepare()).
	 */
	synchronized (txn) {
	    requirePreparedToCommit(txn, mgr, id);

	    /* Make all state changes (in memory and on disk) atomic wrt.
	     * to operations trying to use the txn. This does not wait here:
	     * a transaction that is not ACTIVE holds no operations and can
	     * take none (Txn.ensureActive), so the monitor is held from the
	     * check above to the remove below.
	     */
	    txn.makeInactive();

	    /* Ahead of the try: if the log refuses the record, because it has
	     * been closed, nothing is committed and the transaction stays in
	     * the table for its manager to ask again. Removed, it would be
	     * answered with UnknownTransactionException, which a manager may
	     * take for a commit already done.
	     */
	    if (log != null)
		log.commitOp(txn.getId());

	    try {
		txn.commit(this);
	    } finally {
		txnTable.remove(mgr, id);
	    }
	}
    }

    /**
     * Refuse, with an <code>IllegalStateException</code>, a commit of a
     * transaction that has not voted PREPARED. A transaction that is
     * already COMMITTED passes, because <code>Txn.commit</code> treats a
     * repeated commit as done. Call under the txn's monitor.
     */
    private void requirePreparedToCommit(Txn txn, TransactionManager mgr,
					 long id)
    {
	final int state = txn.getState();
	if (state != PREPARED && state != COMMITTED) {
	    throw logAndThrow(new IllegalStateException(new StringBuilder()
	        .append("committing ")
	        .append(org.apache.river.constants.TxnConstants.getName(state))
	        .append(" txn [mgr:")
	        .append(mgr)
	        .append(", id:")
	        .append(id)
	        .append("]")
	        .toString()), txnLogger);
	}
    }

    // inherit doc comment
    public void abort(TransactionManager mgr, long id)
	throws UnknownTransactionException, UnmarshalException
    {
	txnLogger.entering("OutriggerServerImpl", "abort");

	Txn txn = getTxn(mgr, id);
	/* Under the txn's monitor, as in prepare: a prepare that already
	 * has the txn then finds it aborted and logs no prepare record.
	 */
	synchronized (txn) {
	    /* Make all state changes (in memory and on disk) atomic wrt.
	     * to operations trying to use the txn. This releases the
	     * monitor while it waits for an ACTIVE transaction's
	     * operations, so the state is read after it.
	     */
	    txn.makeInactive();
	    try {
		/* A committed transaction is not aborted. Txn.abort refuses
		 * it, but only after the abort record would be logged, and
		 * an abort record after a commit record is a record of a
		 * decision that was never made.
		 */
		if (txn.getState() == COMMITTED) {
		    throw logAndThrow(new IllegalStateException(
			new StringBuilder()
			    .append("aborting COMMITTED txn [mgr:")
			    .append(mgr)
			    .append(", id:")
			    .append(id)
			    .append("]")
			    .toString()), txnLogger);
		}

		if (log != null)
		    log.abortOp(txn.getId());

		txn.abort(this);
	    } finally {
		txnTable.remove(mgr, id);
	    }
	}
    }

    // inherit doc comment
    public int prepareAndCommit(TransactionManager mgr, long id)
	throws UnknownTransactionException, UnmarshalException
    {
	txnLogger.entering("OutriggerServerImpl", "prepareAndCommit");
        Txn txn = getTxn(mgr, id);

	/* The vote and the commit record are made under the txn's monitor,
	 * as in commit(), so an abort comes wholly before this, and no
	 * commit record follows an abort record, or wholly after. The record
	 * is written and synced under the monitor, as in prepare().
	 */
	synchronized (txn) {
	    /* Make all state changes (in memory and on disk) atomic wrt.
	     * to operations trying to use the txn. This releases the
	     * monitor while it waits, so the state is read after it.
	     */
	    txn.makeInactive();

	    int result = txn.prepare(this);
	    if (result == PREPARED) {

		if (log != null)
		    log.commitOp(txn.getId());

		txn.commit(this);
		result = COMMITTED;
	    }
	    txnTable.remove(mgr, id);
	    return result;
	}
    }

    /**
     * Return the proxy preparer for recovered transaction
     * managers, or <code>null</code> if there is none.
     * @return the proxy preparer for recovered transaction
     * managers, or <code>null</code> if there is none.  */
    ProxyPreparer getRecoveredTransactionManagerPreparer() {
	return recoveredTransactionManagerPreparer;
    }

    // ------------------------------------------------------------
    //			Debug stuff
    // ------------------------------------------------------------

    /**
     * Print out a debug description of <code>obj</code>, followed by
     * the given <code>str</code>.
     */
    private final void debug(Object obj, String str) {
	String name = obj.getClass().getName();
	int dollar = name.indexOf('$');
	if (dollar > 0)
	    name = name.substring(dollar + 1);
	System.out.print(name);
	System.out.print(':');
	System.out.println(str);
    }

    /**
     * Create the service-owned attributes for an Outrigger server.
     */
    private static Entry[] attributesFor() {
	final Entry info = new ServiceInfo("JavaSpace", 
	    "Sun Microsystems, Inc.", "Sun Microsystems, Inc.",
	    org.apache.river.constants.VersionConstants.SERVER_VERSION, "", "");
	
	final Entry type = 
	    new org.apache.river.lookup.entry.BasicServiceType("JavaSpace");

	return new Entry[]{info, type};
    }

    /** 
     * Base class for our house keeping threads. Provides 
     * a common interface for thread termination that
     * does not rely on the JDK propagating InteruptException
     * properly.
     */
    private static abstract class Reaper extends Thread {
	final private long interval;
	private volatile boolean dead = false;

	private Reaper(String name, long interval) {
	    super(name);
	    this.interval = interval;
	}

	public void run() {
	    boolean goOn;
	    synchronized(this) {
		goOn = !dead;
	    } 

	    while (goOn) {
		reap();
		synchronized(this) {
		    try {
			wait(interval);
		    } catch (InterruptedException e) {
			return;
		    }
		    goOn = !dead;
		}
	    }
	}

	abstract void reap();

	private synchronized void kill() {
	    dead = true;
	    notifyAll();
	}
    }

    /** Entry reaping thread class */
    private class EntryReaper extends Reaper {
	/** 
	 * Create a new EntryReaper thread.
	 * @param reapingInterval how long to sleep between reaps
	 */
	private EntryReaper(long reapingInterval) {
	    super("Entry Reaping Thread", reapingInterval);
	}

	protected void reap() {
	    contents.reap();
	}
    }

    /** Template reaping thread class */
    private class TemplateReaper extends Reaper {
	/** 
	 * Create a new TemplateReaper thread.
	 * @param reapingInterval how long to sleep between reaps
	 */
	private TemplateReaper(long reapingInterval) {
	    super("Template Reaping Thread", reapingInterval);
	}

	protected void reap() {
	    templates.reap();
	}
    }

    /** Entry reaping thread class */
    private class ContentsQueryReaper extends Reaper {
	/** 
	 * Create a new EntryReaper thread.
	 * @param reapingInterval how long to sleep between reaps
	 */
	private ContentsQueryReaper(long reapingInterval) {
	    super("Contents Query Reaping Thread", reapingInterval);
	}

	protected void reap() {
	    /* Create a copy of contentsQueries so we can
	     * traverse the data w/o blocking contents 
	     * call and operations on MatchSet objects
	     */
//	    ContentsQuery[] queries;
//	    synchronized (contentsQueries) {
//		Collection c = contentsQueries.values();
//		queries = new ContentsQuery[c.size()];
//		queries = (ContentsQuery[])c.toArray(queries);
//	    }
            
            
//	    for (int i=0; i< queries.length; i++) {
//		final ContentsQuery query = queries[i];
//		synchronized (query) {
//		    if (query.getExpiration() <= now) {
//			query.cancel();
//		    }
//		}
//	    }		    
            
            /* Do it the modern way */
	    final long now = System.currentTimeMillis();
            Iterator<LeasedResource> it = contentsQueries.values().iterator();
            while (it.hasNext()){
                final LeasedResource query = it.next();
                synchronized(query){
                    if (query.getExpiration() <= now) {
			if (query instanceof ContentsQuery ) {
                            ((ContentsQuery)query).cancel();
                        }
		    }
                }
            }
	}
    }

    /** Log and throw the passed runtime exception */
    private RuntimeException logAndThrow(RuntimeException e, Logger logger) {
	if (logger.isLoggable(Levels.FAILED))
	    logger.log(Levels.FAILED, e.getMessage(), e);
	throw e;
    }

    /** Log and throw a new IllegalArgumentException. Logs to the opsLogger. */
    private IllegalArgumentException logAndThrowIllegalArg(String msg) {
	final IllegalArgumentException e = new IllegalArgumentException(msg);
	throw (IllegalArgumentException)logAndThrow(e, opsLogger);
    }
	    
    /** Log and throw a new UnknownLeaseException */
    private UnknownLeaseException throwNewUnknownLeaseException(
            Object cookie) 
	throws UnknownLeaseException
    {
	final UnknownLeaseException ule = new UnknownLeaseException();
	if (leaseLogger.isLoggable(Levels.FAILED)) {
	    leaseLogger.log(Levels.FAILED, new StringBuilder()
	        .append("unable to find lease for ")
	        .append(cookie)
	        .toString(), ule);
	}

	throw ule;
    }

    /** Log and throw new CannotJoinException */
    private CannotJoinException throwNewCannotJoinException() 
        throws CannotJoinException
    {
	final String msg = "transaction is not active";
	final CannotJoinException cje = new CannotJoinException(msg);
	txnLogger.log(Levels.FAILED, msg, cje);
	throw cje;
    } 

    /** Log and throw new NonExistantObjectException */
    private NoSuchObjectException throwNewNoSuchObjectException(
	    String msg, Logger logger)
	throws NoSuchObjectException
    {
	throw throwNewNoSuchObjectException(msg, null, logger);
    }

    /** Log and throw new NonExistantObjectException with a nested exception */
    private NoSuchObjectException throwNewNoSuchObjectException(
	    String msg, Throwable t, Logger logger)
	throws NoSuchObjectException
    {
	final NoSuchObjectException nsoe = new net.jini.export.NonExistantObjectException(msg, t);
	logger.log(Levels.FAILED, msg, nsoe);
	throw nsoe;
    }
}

