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

package net.jini.jeri.ssl;

import org.apache.river.action.GetLongAction;
import org.apache.river.action.GetPropertyAction;
import org.apache.river.jeri.internal.ListenBacklog;
import org.apache.river.jeri.internal.connection.BasicServerConnManager;
import org.apache.river.jeri.internal.connection.ServerConnManager;
import org.apache.river.jeri.internal.runtime.Util;
import org.apache.river.logging.Levels;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.channels.SocketChannel;
import java.security.AccessControlContext;
import java.lang.reflect.Constructor;
import java.security.AccessController;
import java.security.GeneralSecurityException;
import java.security.Permission;
import java.security.Principal;
import java.security.PrivilegedAction;
import java.security.cert.CertPath;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.net.ServerSocketFactory;
import javax.net.SocketFactory;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.security.auth.Subject;
import javax.security.auth.x500.X500Principal;
import javax.security.auth.x500.X500PrivateCredential;
import net.jini.core.constraint.AtomicInputValidation;
import net.jini.core.constraint.ConstraintAlternatives;
import net.jini.core.constraint.Integrity;
import net.jini.core.constraint.InvocationConstraint;
import net.jini.core.constraint.InvocationConstraints;
import net.jini.core.constraint.MarshallingFormat;
import net.jini.core.constraint.QuantumSafeConfidentiality;
import net.jini.io.UnsupportedConstraintException;
import net.jini.jeri.Endpoint;
import net.jini.jeri.InboundRequest;
import net.jini.jeri.RequestDispatcher;
import net.jini.jeri.ServerEndpoint.ListenContext;
import net.jini.jeri.ServerEndpoint.ListenCookie;
import net.jini.jeri.ServerEndpoint.ListenEndpoint;
import net.jini.jeri.ServerEndpoint.ListenHandle;
import net.jini.jeri.ServerEndpoint;
import net.jini.jeri.connection.InboundRequestHandle;
import net.jini.jeri.connection.ServerConnection;
import net.jini.security.AuthenticationPermission;
import net.jini.security.Security;
import net.jini.security.SecurityContext;
import org.apache.river.jeri.internal.runtime.LocalHost;

/**
 * Provides the implementation of SslServerEndpoint so that the implementation
 * can be inherited by HttpsServerEndpoint without revealing the inheritance in
 * the public API.
 *
 * 
 */
class SslServerEndpointImpl extends Utilities {

    /* -- Fields -- */

    /** Server logger */
    static final Logger logger = SERVER_LOGGER;

    /** The default server connection manager. */
    private static final ServerConnManager defaultServerConnectionManager =
	new BasicServerConnManager();
    
    private static final LocalHost LOCAL_HOST = new LocalHost(logger, SslServerEndpointImpl.class);

    /**
     * Reflective constructor for {@code javax.security.auth.RemoteSubject(X509Certificate[])}
     * -- DirtyChai's read-only, authenticated-remote-peer {@code WorkerSubject} subclass.
     * It derives the X.500 DN and SPIFFE URI principals from the verified leaf certificate,
     * carries the peer {@code CertPath} as its sole (public) credential, and holds no
     * private credentials.
     *
     * <p>jgdms-jeri compiles on stock OpenJDK (where this class is absent) but runs only on
     * DirtyChai (where it is always present), so the type is bound reflectively once here.
     * A {@code null} value -- a non-DirtyChai JVM, which JGDMS does not support at runtime --
     * makes {@code getClientSubject} fall back to a plain read-only X.500 {@code Subject}
     * (defensive only; logged at HANDLED).
     */
    private static final Constructor<?> REMOTE_SUBJECT_CTOR =
        AccessController.doPrivileged((PrivilegedAction<Constructor<?>>) () -> {
            try {
                return Class.forName("javax.security.auth.RemoteSubject")
                            .getConstructor(X509Certificate[].class);
            } catch (ClassNotFoundException | NoSuchMethodException e) {
                return null;
            }
        });

    /**
     * Mints the authenticated-remote-peer {@code RemoteSubject} from the verified mTLS
     * peer certificate chain, or returns {@code null} when the DirtyChai type is absent
     * (non-DirtyChai JVM) or construction fails -- in which case the caller uses the
     * defensive X.500-only fallback.
     */
    private static Subject mintRemoteSubject(Certificate[] chain) {
        if (REMOTE_SUBJECT_CTOR == null) return null;
        try {
            X509Certificate[] x509Chain = new X509Certificate[chain.length];
            for (int i = 0; i < chain.length; i++) {
                x509Chain[i] = (X509Certificate) chain[i];
            }
            return (Subject) REMOTE_SUBJECT_CTOR.newInstance((Object) x509Chain);
        } catch (ReflectiveOperationException | RuntimeException e) {
            if (logger.isLoggable(Levels.HANDLED)) {
                logger.log(Levels.HANDLED, "RemoteSubject construction failed", e);
            }
            return null;
        }
    }

    /** The associated server endpoint. */
    private final ServerEndpoint serverEndpoint;

    /** The listen endpoint. */
    private final SslListenEndpoint listenEndpoint;

    /** Creates an instance of this class. */
    SslServerEndpointImpl(ServerEndpoint serverEndpoint,
                            SslListenEndpoint listenEndpoint)
    {
		this.serverEndpoint = serverEndpoint;
		this.listenEndpoint = listenEndpoint;
    }
    
    /* -- Methods -- */

    /** Computes the principals in the subject available for authentication */
    private static Set computePrincipals(Subject subject) {
		if (subject == null) return null;
		/* Get principals from the subject */
		X500PrivateCredential[] credentials =
			(X500PrivateCredential[]) AccessController.doPrivileged(
				new SubjectCredentials.GetAllPrivateCredentialsAction(subject));
		Set result = SubjectCredentials.getPrincipals(subject, ANY_KEY_ALGORITHM, credentials);
		/* Remove ones we don't have authentication listen permission for. */
		SecurityManager sm = System.getSecurityManager();
		if (sm != null) {
			for (Iterator iter = result.iterator(); iter.hasNext(); ) {
				Principal p = (Principal) iter.next();
				try {
					sm.checkPermission(
					new AuthenticationPermission(
						Collections.singleton(p), null, "listen"));
				} catch (SecurityException e) {
					logger.log(Levels.HANDLED,
						   "compute principals for server endpoint " +
						   "caught exception",
						   e);
					iter.remove();
				}
			}
		}
		return result.isEmpty() ? null : result;
    }

    /**
     * Checks that principals is not empty and contains no nulls, and returns
     * it as a set.  Returns null if no principals are specified.
     */
    private static Set<X500Principal> checkPrincipals(X500Principal[] principals) {
		if (principals.length == 0) {
			return null;
		}
		Set<X500Principal> result = new HashSet<X500Principal>(principals.length);
		for (int i = principals.length; --i >= 0; ) {
			X500Principal p = principals[i];
			if (p == null) throw new NullPointerException("Server principal cannot be null");
			result.add(p);
		}
		return result;
    }

    

	/** Returns the SSLSocketFactory, calling sslInit if needed. */
    final SSLSocketFactory getSSLSocketFactory() {
		return listenEndpoint.getSSLSocketFactory();
    }

    /** Returns the ServerAuthManager, calling sslInit if needed. */
    final ServerAuthManager getAuthManager() {
		return listenEndpoint.getAuthManager();
    }

    /** Returns a hash code value for this object. */
    public int hashCode() {
		return getClass().hashCode()
			^ System.identityHashCode(listenEndpoint.serverSubject)
			^ (getServerPrincipals() == null ? 0 : getServerPrincipals().hashCode())
			^ (getServerHost() == null ? 0 : getServerHost().hashCode())
			^ getPort()
			^ (getSocketFactory() != null ? getSocketFactory().hashCode() : 0)
			^ (getServerSocketFactory() != null
			   ? getServerSocketFactory().hashCode() : 0);
    }

    /**
     * Two instances of this class are equal if they have the same actual
     * class; have server subjects that compare equal using ==; have server
     * principals that are either both null or are equal when compared as the
     * elements of a Set; have the same server host and port; have socket
     * factories that are either both null, or have the same actual class and
     * are equal; and have server socket factories that are either both null,
     * or have the same actual class and are equal.
     */
    public boolean equals(Object object) {
		if (object == null || object.getClass() != getClass()) return false;
		
		SslServerEndpointImpl other = (SslServerEndpointImpl) object;
		return listenEndpoint.serverSubject == other.listenEndpoint.serverSubject
			&& safeEquals(getServerPrincipals(), other.getServerPrincipals())
			&& safeEquals(getServerHost(), other.getServerHost())
			&& getPort() == other.getPort()
			&& Util.sameClassAndEquals(getSocketFactory(), other.getSocketFactory())
			&& Util.sameClassAndEquals(getServerSocketFactory(), other.getServerSocketFactory());
    }

    /** Returns a string representation of this object. */
    @Override
    public String toString() {
		return getClassName(this) + fieldsToString();
    }

    /** Returns a string representation of the fields of this object. */
    final String fieldsToString() {
        StringBuilder sb = new StringBuilder();
        Set<X500Principal> principals = getServerPrincipals();
        String serverHost = getServerHost();
        ServerSocketFactory ssf = getServerSocketFactory();
        SocketFactory sf = getSocketFactory();
        sb.append("[");
        if (principals != null) sb.append(principals).append(", ");
        if (serverHost != null) sb.append(serverHost).append(":");
        sb.append(getPort());
        if (ssf != null) sb.append(", ").append(ssf);
        if (sf != null) sb.append(", ").append(sf);
        sb.append("]");
		return sb.toString();
    }

    /* -- Implement ServerCapabilities -- */

	final InvocationConstraints checkConstraints(InvocationConstraints constraints)
												throws UnsupportedConstraintException
	{
		// Resolve the server subject lazily if needed (may have been deferred
		// from construction time to ensure the login Subject is in the ACC).
		listenEndpoint.resolveSubjectIfNeeded();
		try {
			listenEndpoint.checkListenPermissions(false);
		} catch (SecurityException e) {
			if (logger.isLoggable(Levels.FAILED)) {
				logThrow(logger, Levels.FAILED,
					 SslServerEndpoint.class, "checkConstraints",
					 "check constraints for {0}\nwith {1}\nthrows",
					 new Object[] { this, constraints },
					 e);
			}
			throw e;
		}
		Set clientPrincipals = getClientPrincipals(constraints);
		if (clientPrincipals == null) {
			clientPrincipals = Collections.singleton(UNKNOWN_PRINCIPAL);
		}
		Map serverKeyTypes = new HashMap();
		List certPaths =
			SubjectCredentials.getCertificateChains(listenEndpoint.serverSubject);
		if (certPaths != null) {
			for (int i = certPaths.size(); --i >= 0; ) {
				CertPath chain = (CertPath) certPaths.get(i);
				X509Certificate cert = SubjectCredentials.firstX509Cert(chain);
				X500Principal principal = SubjectCredentials.getPrincipal(listenEndpoint.serverSubject, cert);
				if (principal != null) {
					Collection keyTypes =
					(Collection) serverKeyTypes.get(principal);
					if (keyTypes == null) {
						keyTypes = new ArrayList(1);
						serverKeyTypes.put(principal, keyTypes);
					}
					keyTypes.add(Utilities.normalizeKeyAlgorithm(cert.getPublicKey().getAlgorithm()));
				}
			}
		} else {
			throw new UnsupportedConstraintException("Server credentials unsuitable for TLS");
		}
		/*
		 * The claim a listen handle made now would make, from the same code,
		 * so that a server that cannot meet QuantumSafeConfidentiality is
		 * normally refused at export.  It is advice, not the check: the
		 * property is read again when a handle is made, and each request is
		 * checked against the handle it arrived on, so if the two differ the
		 * refusal comes at the first call.  Computed only for constraints
		 * that name it, so that the export of any other server initialises
		 * nothing it did not before.
		 */
		boolean quantumSafeKeyExchange =
			(mentionsQuantumSafe(constraints.requirements())
				|| mentionsQuantumSafe(constraints.preferences()))
			&& exportQuantumSafeKeyExchange();
		String[] suites = getSupportedCipherSuites();
		for (int suiteIndex = suites.length; --suiteIndex >= 0; ) {
			String suite = suites[suiteIndex];
			String suiteKeyType = getKeyAlgorithm(suite);
			Iterator sIter =
			(getServerPrincipals() == null
			 ? Collections.EMPTY_SET : getServerPrincipals()).iterator();
			X500Principal server;
			do {
				if (sIter.hasNext()) {
					server = (X500Principal) sIter.next();
					assert server != null;
					Collection keyTypes =
					(Collection) serverKeyTypes.get(server);
					/*
					 * A TLS 1.3 suite names no key type (""): the
					 * signature algorithm is negotiated apart from it,
					 * so the suite goes with any key the server has
					 * that TLS 1.3 can sign with.
					 */
					if (keyTypes == null) {
						continue;
					}
					if (suiteKeyType.isEmpty()) {
						boolean usable = false;
						for (Object keyType : keyTypes) {
							if (tls13SignatureKeyAlgorithm((String) keyType)) {
								usable = true;
								break;
							}
						}
						if (!usable) {
							continue;
						}
					} else if (!keyTypes.contains(suiteKeyType)) {
						continue;
					}
				} else {
					server = null;
				}
				Iterator cIter = clientPrincipals.iterator();
				Principal client;
				do {
					if (cIter.hasNext()) {
						client = (Principal) cIter.next();
						assert client != null;
					} else {
						client = null;
					}
					InvocationConstraints unfulfilledConstraints =
					getUnfulfilledIntegrityOrAtomicityConstraints(
						suite, client, server, quantumSafeKeyExchange,
						constraints);
					if (unfulfilledConstraints != null) {
						if (logger.isLoggable(Level.FINE)) {
							logger.log(Level.FINE,
								   "check constraints for {0}\n" +
								   "with {1}\nreturns {2}",
								   new Object[] {
								   serverEndpoint, constraints,
								   unfulfilledConstraints
								   });
						}
						return unfulfilledConstraints;
					}
				} while (client != null);
			} while (server != null);
		}
		UnsupportedConstraintException uce =
			new UnsupportedConstraintException(
			"Constraints are not supported: " + constraints);
		if (logger.isLoggable(Levels.FAILED)) {
			logThrow(
			logger, Levels.FAILED,
			SslServerEndpoint.class, "checkConstraints",
			"check constraints for {0}\nwith {1}\nthrows",
			new Object[] { serverEndpoint, constraints },
			uce);
		}
		throw uce;
    }

    /**
     * Returns true if a constraint of the set is QuantumSafeConfidentiality or
     * alternatives that include it.
     */
    private static boolean mentionsQuantumSafe(Set constraints) {
		for (Object c : constraints) {
			if (c instanceof QuantumSafeConfidentiality
				|| (c instanceof ConstraintAlternatives
					&& mentionsQuantumSafe(((ConstraintAlternatives) c).elements())))
			{
				return true;
			}
		}
		return false;
    }

    /**
     * Returns whether the listen handle of this endpoint will negotiate only
     * quantum safe named groups, on the SunJSSE provider.  False when it would refuse to listen, so that
     * a server that cannot offer the key exchange is never reported to meet the
     * constraint.
     */
    private boolean exportQuantumSafeKeyExchange() {
		try {
			return quantumSafeServer(
				SslListenHandle.configuredNamedGroups(listenEndpoint, null),
				listenEndpoint.getSSLContext());
		} catch (IOException e) {
			return false;
		} catch (RuntimeException e) {
			return false;
		}
    }

    /**
     * Returns null if the constraints are not supported, else any integrity
     * constraints required or preferred by the arguments.  The
     * quantumSafeKeyExchange argument says whether the named groups of the
     * server are all quantum safe.
     */
    static InvocationConstraints getUnfulfilledConstraints(
	String cipherSuite,
	Principal client,
	Principal server,
	boolean quantumSafeKeyExchange,
	InvocationConstraints constraints)
    {
		boolean supported = false;
		for (int i = 2; --i >= 0; ) {
			boolean integrity = i == 0;
			ConnectionContext context = ConnectionContext.getInstance(cipherSuite, client, server, integrity,
			false /* clientSide */, quantumSafeKeyExchange, constraints);
			if (context != null) {
				if (context.getIntegrityRequired()) {
					return INTEGRITY_REQUIRED;
				} else if (context.getIntegrityPreferred()) {
					return INTEGRITY_PREFERRED;
				} else {
					supported = true;
				}
			}
		}
		return supported ? InvocationConstraints.EMPTY : null;
    }
    
    /**
     * Returns null if the constraints are not supported, else any integrity
     * constraints required or preferred by the arguments.  The
     * quantumSafeKeyExchange argument says whether the named groups of the
     * server are all quantum safe.  It is not carried up: the server meets
     * QuantumSafeConfidentiality in full or not at all.
     */
    static InvocationConstraints getUnfulfilledIntegrityOrAtomicityConstraints(
	String cipherSuite,
	Principal client,
	Principal server,
	boolean quantumSafeKeyExchange,
	InvocationConstraints constraints)
    {
		List<InvocationConstraint> requiredConstraints = new ArrayList<InvocationConstraint>(2);
		List<InvocationConstraint> preferredConstraints = new ArrayList<InvocationConstraint>(2);
		// MarshallingFormat constraints deferred by the transport, collected
		// INDEPENDENTLY of the integrity/atomicity else-if chain so a required
		// format is NEVER dropped when integrity/atomicity is also present --
		// dropping it would skip the JOSS-prevention check (JGDMS-STD-008
		// sec.18.3). NOTE: on the dispatch path the dispatcher already strips
		// and verifies MarshallingFormat (BasicInvocationDispatcher.
		// verifyAndStripMarshallingFormat) before this transport check, so this
		// normally collects nothing; it is a correct defensive mirror of the
		// client-side deferral and NEVER returns "OK" for a MarshallingFormat.
		Set<MarshallingFormat> marshallingRequired = new java.util.LinkedHashSet<MarshallingFormat>();
		Set<MarshallingFormat> marshallingPreferred = new java.util.LinkedHashSet<MarshallingFormat>();
		boolean supported = false;
		for (int i = 2; --i >= 0; ) {
			boolean upperLayerConstraints = i == 1;
			ConnectionContext context =
				ConnectionContext.getInstance(cipherSuite,
					client,
					server,
					upperLayerConstraints,
					false /* clientSide */,
					quantumSafeKeyExchange,
					constraints);
			if (context != null) {
				marshallingRequired.addAll(context.getMarshallingRequired());
				marshallingPreferred.addAll(context.getMarshallingPreferred());
				if (context.getIntegrityRequired()) {
					requiredConstraints.add(Integrity.YES);
				} else if (context.getIntegrityPreferred()) {
					preferredConstraints.add(Integrity.YES);
				} else if (context.getAtomicityRequired()){
					requiredConstraints.add(AtomicInputValidation.YES);
				} else if (context.getAtomicityPreferred()){
					preferredConstraints.add(AtomicInputValidation.YES);
				} else {
					supported = true;
				}
			}
		}
		for (MarshallingFormat mf : marshallingRequired) {
			requiredConstraints.add(mf);
		}
		for (MarshallingFormat mf : marshallingPreferred) {
			if (!marshallingRequired.contains(mf)) {
				preferredConstraints.add(mf);
			}
		}
		if (!requiredConstraints.isEmpty() || !preferredConstraints.isEmpty()){
			return new InvocationConstraints(
				requiredConstraints,
				preferredConstraints
			);
		}
		return supported ? InvocationConstraints.EMPTY : null;
    }

    /* -- Implement ServerEndpoint -- */

    final Endpoint enumerateListenEndpoints(ListenContext listenContext)
	throws IOException
    {
        String resolvedHost = LOCAL_HOST.check(this.getServerHost(), this);

        Endpoint result = createEndpoint(
            resolvedHost,
            checkCookie(listenContext.addListenEndpoint(listenEndpoint)));
        if (logger.isLoggable(Level.FINE)) {
            logger.log(Level.FINE,
                       "enumerate listen endpoints for {0}\nreturns {1}",
                       new Object[] { this, result });
        }
        return result;
    }

    /**
     * Creates an endpoint for this server endpoint corresponding to the
     * specified server host and listen cookie.
     */
    Endpoint createEndpoint(String serverHost, SslListenCookie cookie) {
		return SslEndpoint.getInstance(serverHost, cookie.getPort(), getSocketFactory());
    }

    /**
     * Checks that the argument is a valid listen cookie for this server
     * endpoint.
     */
    private SslListenCookie checkCookie(ListenCookie cookie) {
		if (!(cookie instanceof SslListenCookie)) {
			throw new IllegalArgumentException(
			"Cookie must be of type SslListenCookie: " + cookie);
		}
		SslListenCookie sslListenCookie = ((SslListenCookie) cookie);
		ListenEndpoint cookieListenEndpoint
			= sslListenCookie.getListenEndpoint();

		if (!listenEndpoint.equals(cookieListenEndpoint)) {
			throw new IllegalArgumentException(
			"Cookie has wrong listen endpoint: found " +
			cookieListenEndpoint + ", expected " + listenEndpoint);
		}
		return sslListenCookie;
    }

    /**
     * @return the serverPrincipals
     */
    Set<X500Principal> getServerPrincipals() {
        return listenEndpoint.serverPrincipals;
    }

    /**
     * @return the serverHost
     */
    String getServerHost() {
        return listenEndpoint.serverHost;
    }

    /**
     * @return the port
     */
    int getPort() {
        return listenEndpoint.port;
    }

    /**
     * @return the socketFactory
     */
    SocketFactory getSocketFactory() {
        return listenEndpoint.socketFactory;
    }

    /**
     * @return the serverSocketFactory
     */
    ServerSocketFactory getServerSocketFactory() {
        return listenEndpoint.serverSocketFactory;
    }
    
    void setServerConnectionManager(ServerConnManager connectionManager){
        listenEndpoint.setServerConnectionManager(connectionManager);
    }

    /** Implements ListenEndpoint */
    static class SslListenEndpoint extends Utilities implements ListenEndpoint {
        
        /**
         * The maximum time a session should be used before expiring -- non-final
         * to facilitate testing.  Use 32 minutes to allow the client, which uses
         * at most 30 minutes, to renegotiate a new session before the server timeout.
         * The limit counts from the last full handshake, because a resumed
         * session keeps the original creation time; it is also the longest a
         * client whose certificate or trust anchor has since been revoked can
         * go on resuming, since resumption does not call the trust manager.
         */
        static final long DEFAULT_MAX_SERVER_SESSION_DURATION = 32L * 60L * 1000L;

        private final long maxServerSessionDuration =
            ((Long) Security.doPrivileged(
                new GetLongAction("org.apache.river.jeri.ssl.maxServerSessionDuration",
                                  DEFAULT_MAX_SERVER_SESSION_DURATION))).longValue();
        
		/**
		 * Whether to resolve the server subject lazily from the ambient
		 * security context (SPIFFE, Subject.current(), or ACC) at the time
		 * of first use, rather than at construction time.  Set when the
		 * caller passed {@code null} as the serverSubject.
		 */
		private final boolean useCurrentSubject;

		/** The server subject, or null if the server is anonymous. */
		private volatile Subject serverSubject;

		/**
		 * The principals to use for authentication, or null if the server is
		 * anonymous.  Lazily computed when useCurrentSubject is true.
		 */
		private volatile Set<X500Principal> serverPrincipals;

        /**
         * The host name that clients should use to connect to this server, or null
         * if enumerateListenEndpoints should compute the default.
         */
        final String serverHost;

        /** The server port */
        final int port;

        /** The socket factory for use in the associated Endpoint. */
        final SocketFactory socketFactory;

        /** The server socket factory. */
        final ServerSocketFactory serverSocketFactory;

        private ServerConnManager serverConnectionManager;
        
        /**
         * The permissions needed to authenticate when listening on this endpoint,
         * or null if the server is anonymous.  Effectively immutable array.
         */
        private final Permission[] listenPermissions;
        
        
		/** The factory for creating JSSE sockets -- set by sslInit */
		private volatile SSLSocketFactory sslSocketFactory;

		/**
		 * The SSLContext for this endpoint -- set by sslInit, rebuilt on SPIFFE
		 * rotation.  Used to create the server-side {@code SSLEngine} on the
		 * keystone path.
		 */
		private volatile javax.net.ssl.SSLContext sslContext;

		/**
		 * The authentication manager for the SSLContext for this endpoint -- set
		 * by sslInit.
		 */
		private volatile ServerAuthManager authManager;

		/**
		 * True while a background SSL-context rebuild is scheduled or running
		 * after a SPIFFE subject rotation.  Prevents duplicate background tasks
		 * from being submitted on every call during the rebuild window.
		 */
		private boolean refreshScheduled = false;
        
		SslListenEndpoint(Subject serverSubject,
							X500Principal[] serverPrincipals,
							String serverHost,
							int port,
							SocketFactory socketFactory,
							ServerSocketFactory serverSocketFactory)
		{
			this.serverConnectionManager = defaultServerConnectionManager;
			this.serverHost = serverHost;
			this.port = port;
			this.socketFactory = socketFactory;
			this.serverSocketFactory = serverSocketFactory;
			this.useCurrentSubject = (serverSubject == null && serverPrincipals == null);
			if (this.useCurrentSubject) {
				// Subject and principals resolved lazily at first use
				// (checkConstraints / sslInit / listen) so Subject.doAsPrivileged
				// has already established the login Subject in the ACC by then.
				this.serverSubject = null;
				this.serverPrincipals = null;
				this.listenPermissions = null;
			} else {
				this.serverSubject = serverSubject;
				this.serverPrincipals = (serverPrincipals == null)
					? computePrincipals(serverSubject)
					: checkPrincipals(serverPrincipals);
				Permission[] listenPerms;
				if (this.serverPrincipals == null) {
					listenPerms = null;
				} else {
					listenPerms =
						new AuthenticationPermission[this.serverPrincipals.size()];
					int i = 0;
					for (Iterator iter = this.serverPrincipals.iterator(); iter.hasNext(); i++)
					{
						Principal p = (Principal) iter.next();
						listenPerms[i] = new AuthenticationPermission(Collections.singleton(p), null, "listen");
					}
				}
				if (this.serverPrincipals == null ||
					!hasListenPermissions(listenPerms, port))
				{
					this.serverSubject = null;
					listenPerms = null;
				}
				this.listenPermissions = listenPerms;
			}
		}

		/* inherit javadoc */
			@Override
		public void checkPermissions() {
			// When the subject is resolved lazily (useCurrentSubject=true) we
			// must resolve it HERE — while the service Subject is still active
			// on the calling thread via Subject.callAs — so that hashCode() and
			// equals() already see the resolved Subject when BasicExportTable
			// does the listenPool lookup in getBinding().  Without this, every
			// port-0 endpoint with useCurrentSubject=true hashes and compares
			// identically, causing different services (e.g. SharedGroup and
			// Mahalo) in the same group JVM to share the same SslListenHandle.
			if (useCurrentSubject) resolveSubjectIfNeeded();
			checkListenPermissions(true, listenPermissions, port);
		}
        
        /**
         * Returns true if the caller has AuthenticationPermission for listen on
         * this endpoint.
         */
        private static boolean hasListenPermissions(Permission[] listenPerms, int port) {
            try {
                checkListenPermissions(false, listenPerms, port);
                return true;
            } catch (SecurityException e) {
                logger.log(Levels.HANDLED,
                           "check listen permissions for server endpoint " +
                           "caught exception",
                           e);
                return false;
            }
        }
        
        /**
         * Check for permission to listen on this endpoint, but only checking
         * socket permissions if checkSocket is true.
         */
        final void checkListenPermissions(boolean checkSocket) {
            checkListenPermissions(checkSocket, listenPermissions, port);
        }
        
        /**
         * Check for permission to listen on this endpoint, but only checking
         * socket permissions if checkSocket is true.
         */
        static void checkListenPermissions(boolean checkSocket, Permission[] listenPerms, int port) {
            SecurityManager sm = System.getSecurityManager();
            if (sm != null) {
                if (checkSocket) {
                    sm.checkListen(port);
                }
                if (listenPerms != null) {
                    for (int i = listenPerms.length; --i >= 0; ) {
                        sm.checkPermission(listenPerms[i]);
                    }
                }
            }
        }
        
		/**
		 * Resolves the server Subject from the ambient security context,
		 * called at the start of every operation that reads
		 * {@link #serverSubject} or {@link #serverPrincipals}.
		 *
		 * <p>When {@link #useCurrentSubject} is {@code false} the Subject
		 * was supplied explicitly at construction time and is never changed.</p>
		 *
		 * <p>When {@link #useCurrentSubject} is {@code true} the resolution
		 * order is:</p>
		 * <ol>
		 *   <li><b>SPIFFE</b> — always re-fetched on every call because the
		 *       process-wide SPIFFE SVID rotates (typically hourly).  If the
		 *       Subject reference changes the cached {@code sslSocketFactory}
		 *       and {@code authManager} are invalidated so that
		 *       {@link #sslInit()} recreates them with the fresh credentials.</li>
		 *   <li><b>{@code Subject.current()}</b> — thread-scoped Subject set
		 *       by {@code Subject.callAs()} or {@code Subject.doAsPrivileged()}.
		 *       Only consulted when SPIFFE returns {@code null} and no subject
		 *       has been cached yet.</li>
		 * </ol>
		 */
		synchronized void resolveSubjectIfNeeded() {
            if (!useCurrentSubject) return; // Subject was supplied explicitly — never re-resolve
            if (logger.isLoggable(Level.FINE)) {
                logger.log(Level.FINE,
                    "resolveSubjectIfNeeded: serverSubject={0}, thread={1}",
                     new Object[]{ serverSubject, Thread.currentThread().getName() });
            }

            // Priority 1: Process-wide SPIFFE Subject.
            // Always re-fetch: the SPIFFE SVID rotates (typically hourly) and
            // Utilities.spiffeWorkerSubject() returns the current live Subject.
            Subject spiffe = Utilities.spiffeWorkerSubject();
            if (spiffe != null) {
                if (spiffe != serverSubject) {
                    // Subject has been refreshed — update subject state and
                    // schedule a background SSL context rebuild so the hot path
                    // (getSSLSocketFactory / getAuthManager) is never blocked.
                    // The old factories remain in service until the rebuild
                    // completes and the volatile write swaps them in.
                    serverSubject = spiffe;
                    serverPrincipals = computePrincipals(spiffe);
                    scheduleSSLContextRebuild();
                }
                return;
            }

            // Priority 2: Thread-scoped Subject.current() (set by Subject.callAs).
            // Re-resolved on every call — the ScopedValue changes per scope so
            // caching is incorrect (e.g. harness group Tester scope vs service
            // Mahalo scope).
            Subject current = Subject.current();
            if (logger.isLoggable(Level.FINE)) {
                logger.log(Level.FINE,
                   "resolveSubjectIfNeeded: Subject.current()={0}", current);
            }
            if (current != null && hasTlsIdentity(current)) {
                serverSubject = current;
                serverPrincipals = computePrincipals(current);
            } else if (logger.isLoggable(Level.FINE)) {
                logger.log(Level.FINE,
                    "resolveSubjectIfNeeded: no TLS-capable subject found on thread {0}",
                Thread.currentThread().getName());
            }
		}

		/**
		 * Schedules a background task to rebuild the SSL context after a SPIFFE
		 * subject rotation.  The old {@code sslSocketFactory} and
		 * {@code authManager} remain live until the rebuild completes and the
		 * volatile fields are swapped in.  At most one rebuild task is queued at
		 * a time; subsequent rotation detections during the window are no-ops.
		 *
		 * <p>Must be called while holding {@code this} monitor.</p>
		 */
		private void scheduleSSLContextRebuild() {
			assert Thread.holdsLock(this);
			if (refreshScheduled) return; // a rebuild is already in flight			
			refreshScheduled = true;
			final SslListenEndpoint self = this;
			/* The one way to make a thread: neutral, and the builder is shared. */
			SslListenHandle.newThread("SSL context rebuild after SPIFFE rotation",
					new Runnable() {
						@Override
						public void run() {
							synchronized (self) {
								try {
									// Re-read the latest subject inside the lock in case
									// it rotated again between scheduling and execution.
									Subject latest = Utilities.spiffeWorkerSubject();
									if (latest != null && latest != serverSubject) {
										serverSubject = latest;
										serverPrincipals = computePrincipals(latest);
									}
									SSLContextInfo info = getServerSSLContextInfo(
											serverSubject, serverPrincipals);
									// Volatile writes — immediately visible to all threads.
									sslContext = info.sslContext;
									sslSocketFactory = info.sslContext.getSocketFactory();
									authManager = (ServerAuthManager) info.authManager;
								} finally {
									refreshScheduled = false;
								}
							}
						}
					}
			).start();
		}

		/**
		 * Eagerly initialises the SSL context if not already done.
		 * Called from {@link SslServerEndpointImpl#listen} while the service
		 * subject is active on the calling thread, ensuring
		 * {@code resolveSubjectIfNeeded()} finds a TLS-capable subject.
		 * Must not be called from a subject-neutral infrastructure thread.
		 */
		synchronized void initIfNeeded() {
		    if (sslSocketFactory == null) sslInit();
		}

		/**
		 * Initializes the sslSocketFactory and authManager fields.  Wait to do
		 * this until needed, because creating the SSLContext requires initializing
		 * the secure random number generator, which can be time consuming.
		 * Only called for the initial setup; SPIFFE rotation rebuilds are handled
		 * by the background task in {@link #scheduleSSLContextRebuild()}.
		 */
		private void sslInit() {
			assert Thread.holdsLock(this);
			resolveSubjectIfNeeded();
			SSLContextInfo info = getServerSSLContextInfo(
				serverSubject, serverPrincipals);
			sslContext = info.sslContext;
			sslSocketFactory = info.sslContext.getSocketFactory();
			authManager = (ServerAuthManager) info.authManager;
		}

		/** Returns the SSLContext, calling sslInit if needed. */
		final javax.net.ssl.SSLContext getSSLContext() {
			if (sslContext == null) {
				synchronized (this) {
					if (sslContext == null) sslInit();
				}
			}
			return sslContext;
		}

		/** Returns the SSLSocketFactory, calling sslInit if needed. */
		final SSLSocketFactory getSSLSocketFactory() {
			if (sslSocketFactory == null) {
				synchronized (this) {
					if (sslSocketFactory == null) sslInit();
				}
			}
			return sslSocketFactory;
		}

		/** Returns the ServerAuthManager, calling sslInit if needed. */
		final ServerAuthManager getAuthManager() {
			if (authManager == null) {
				synchronized (this) {
					if (authManager == null) sslInit();
				}
			}
			return authManager;
		}

		/* inherit javadoc */
		public ListenHandle listen(RequestDispatcher requestDispatcher)
			throws IOException
		{
			if (requestDispatcher == null) {
				throw new NullPointerException("Request dispatcher cannot be null");
			}
			checkCredentials();
			// Eagerly initialise the SSL context while the service subject is
			// active on this thread (via Subject.callAs in the export sequence).
			// This prevents the lazy double-checked initialisation in
			// getSSLSocketFactory() / getAuthManager() from firing later on a
			// subject-neutral infrastructure thread (accept loop, mux reader)
			// where Subject.current() returns null and resolveSubjectIfNeeded()
			// would find no TLS-capable subject, leaving serverSubject null and
			// producing an anonymous SSL context.
			initIfNeeded();
			ServerSocket serverSocket = createServerSocket();
			SslListenHandle listenHandle;
			try {
				listenHandle = createListenHandle(requestDispatcher, serverSocket);
			} catch (IOException | RuntimeException e) {
				/*
				 * The handle refuses to be made when the server is configured
				 * for quantum safe named groups only and the JVM supports none,
				 * and by then the port is bound.  Nothing else holds the socket
				 * yet, so closing it here is the only way not to leak the port.
				 */
				try {
					serverSocket.close();
				} catch (IOException e2) {
					e.addSuppressed(e2);
				}
				throw e;
			}
			// Start accepting here, not in createListenHandle, so that an
			// override of createListenHandle cannot omit it.
			listenHandle.startAccepting();
			return listenHandle;
		}

		/**
		 * Creates the {@code ServerSocket} to accept on.  The default binds a
		 * {@code ServerSocketChannel}-backed socket so that accepted
		 * {@code Socket}s carry a {@code SocketChannel}, enabling the
		 * SSLEngine-over-channel keystone path in {@code SslServerConnection}.
		 * A custom {@code serverSocketFactory} instead yields channel-less
		 * sockets (SSLSocket fallback).  The HTTPS transport overrides this to
		 * use a plain {@code ServerSocket} (it drives TLS over an SSLSocket).
		 */
		ServerSocket createServerSocket() throws IOException {
			int backlog = ListenBacklog.get();
			if (serverSocketFactory != null) {
				return serverSocketFactory.createServerSocket(port, backlog);
			}
			java.nio.channels.ServerSocketChannel ssc =
				java.nio.channels.ServerSocketChannel.open();
			boolean ok = false;
			try {
				ssc.socket().bind(new java.net.InetSocketAddress(port), backlog);
				ServerSocket serverSocket = ssc.socket();
				ok = true;
				return serverSocket;
			} finally {
				if (!ok) {
					try { ssc.close(); } catch (IOException e) { }
				}
			}
		}

		/**
		 * Check that the subject has credentials for the principals specified
		 * when the server endpoint was created.
		 */
		private void checkCredentials() throws UnsupportedConstraintException {
			resolveSubjectIfNeeded();
			if (serverSubject == null) return;
		
			checkListenPermissions(false, listenPermissions, port);
			Set principals = serverSubject.getPrincipals();
			/* Keep track of progress; remove entry when check is done */
				boolean nullServerPrincipals = serverPrincipals == null;
			Map<X500Principal,Object> progress 
				= new HashMap<X500Principal,Object>(
					nullServerPrincipals ? 0 : serverPrincipals.size());
				if (!nullServerPrincipals){
					for (X500Principal p : serverPrincipals) {
						if (!principals.contains(p)) {
							throw new UnsupportedConstraintException(
								"Missing principal: " + p);
						}
						progress.put(p, X500Principal.class);
					}
				}
			X500PrivateCredential[] privateCredentials =
				(X500PrivateCredential[]) AccessController.doPrivileged(
					new SubjectCredentials.GetAllPrivateCredentialsAction(serverSubject));
			List certPaths =
			SubjectCredentials.getCertificateChains(serverSubject);
			if (certPaths != null) {
				for (int i = certPaths.size(); --i >= 0; ) {
					CertPath chain = (CertPath) certPaths.get(i);
					X509Certificate firstCert = firstX509Cert(chain);
					X500Principal p = firstCert.getSubjectX500Principal();
					if (progress.containsKey(p)) {
						try {
							checkValidity(chain, null);
						} catch (CertificateException e) {
							progress.put(p, e);
							continue;
						}
						progress.put(p, CertPath.class);
						for (int j = privateCredentials.length; --j >= 0; ) {
							X509Certificate cert =
							privateCredentials[j].getCertificate();
							if (firstCert.equals(cert)) {
								progress.remove(p);
								break;
							}
						}
					}
				}
			}
			if (!progress.isEmpty()) {
				Map.Entry<X500Principal,Object> entry 
					= progress.entrySet().iterator().next();
				X500Principal p = entry.getKey();
				Object result = entry.getValue();
				if (result == X500Principal.class) {
					throw new UnsupportedConstraintException("Missing public credentials: " + p);
				} else if (result == CertPath.class) {
					throw new UnsupportedConstraintException("Missing private credentials: " + p);
				} else {
					throw new UnsupportedConstraintException(
						"Problem with certificates: " + p + "\n" + result,
						(CertificateException) result);
				}
			}
		}

		/**
		 * Creates a listen handle for the specified dispatcher and server
		 * socket.
		 */
		SslListenHandle createListenHandle(RequestDispatcher requestDispatcher,
										ServerSocket serverSocket)
															throws IOException
		{
			SslListenHandle listenHandle = new SslListenHandle(requestDispatcher, serverSocket, this);
			logger.log(Level.FINE, "created {0}", listenHandle);
			return listenHandle;
		}

		/** Returns a hash code value for this object. */
		public int hashCode() {
			if (useCurrentSubject) {
				// If the subject has been resolved (by checkPermissions() or
				// listen()), fold its identity into the hash so that two
				// endpoints resolved to DIFFERENT subjects produce different
				// hash codes and therefore land in different listenPool buckets.
				// If the subject is still null (not yet resolved) fall back to
				// port-only hashing — identical to the pre-resolution bucket.
				Subject sub = serverSubject; // volatile read
				return getClass().hashCode()
					^ (sub != null ? System.identityHashCode(sub) : 0)
					^ port
					^ (serverSocketFactory != null
					   ? serverSocketFactory.hashCode() : 0);
			}
			return getClass().hashCode()
				^ System.identityHashCode(serverSubject)
				^ (serverPrincipals == null ? 0 : serverPrincipals.hashCode())
				^ port
				^ (serverSocketFactory != null
				   ? serverSocketFactory.hashCode() : 0);
		}

		/**
		 * Two instances of this class are equal if they have the same actual
		 * class; have server subjects that compare equal using
		 * <code>==</code>; have server principals that are either both
		 * <code>null</code> or compare equal using <code>equals</code>; have
		 * the same port; and have server socket factories that are both null,
		 * or have the same actual class and are equal. Note that the server
		 * host and socket factory are ignored.
		 * <p>
		 * When {@code useCurrentSubject} is {@code true} the subject is resolved
		 * lazily from the ambient security context, so {@code serverSubject} may be
		 * {@code null} on one instance and non-null on another that represents the
		 * same logical endpoint.  In that case only the port and server socket
		 * factory are compared so that {@code BasicExportTable} can correctly
		 * reuse an already-listening socket rather than attempting to bind the
		 * port a second time.
		 */
		public boolean equals(Object object) {
			if (this == object) {
				return true;
			} else if (object == null || getClass() != object.getClass()) {
				return false;
			}
			SslListenEndpoint other = (SslListenEndpoint) object;
			if (useCurrentSubject || other.useCurrentSubject) {
				// When either endpoint uses lazy subject resolution, compare
				// by resolved subjects (if available) rather than ignoring them.
				// checkPermissions() resolves the subject before BasicExportTable
				// calls getBinding(), so both subjects are typically non-null here.
				// If one is still unresolved (null) fall back to port-only comparison
				// to preserve the pre-existing same-service-reuse behaviour.
				Subject thisSub  = serverSubject;        // volatile reads
				Subject otherSub = other.serverSubject;
				if (thisSub != null && otherSub != null) {
					// Both resolved: require same subject identity, same port,
					// same socket factory.  This prevents two services running in
					// the same group JVM (e.g. SharedGroup CN=Phoenix and Mahalo
					// CN=Mahalo) from sharing the same SslListenHandle.
					return thisSub == otherSub
						&& port == other.port
						&& Util.sameClassAndEquals(serverSocketFactory,
									   other.serverSocketFactory);
				}
				// At least one unresolved — fall back to port + factory only
				// (legacy behaviour, avoids double-binding port 0 for the same
				// service exported twice before subjects are resolved).
				return port == other.port
					&& Util.sameClassAndEquals(serverSocketFactory,
								   other.serverSocketFactory);
			}
			return serverSubject == other.serverSubject
				&& safeEquals(serverPrincipals, other.serverPrincipals)
				&& port == other.port
				&& Util.sameClassAndEquals(serverSocketFactory,
							   other.serverSocketFactory);
		}

		/**
		 * @return the serverConnectionManager
		 */
		synchronized ServerConnManager getServerConnectionManager() {
			return serverConnectionManager;
		}

		/**
		 * @param serverConnectionManager the serverConnectionManager to set
		 */
		synchronized void setServerConnectionManager(ServerConnManager serverConnectionManager) {
			this.serverConnectionManager = serverConnectionManager;
		}

	}// end SslListenEndpoint

    /** Implements ListenHandle */
    static class SslListenHandle extends Utilities implements ListenHandle {

		/**
		 * The system property that sets how long a server handshake may take,
		 * in milliseconds, from the accept to the end of the handshake.
		 */
		static final String SERVER_HANDSHAKE_TIMEOUT_PROPERTY =
			"org.apache.river.jeri.ssl.serverHandshakeTimeout";

		/** The default total time for a server handshake: 10 seconds. */
		static final long DEFAULT_SERVER_HANDSHAKE_TIMEOUT = 10_000L;

		/**
		 * The system property that sets how much of the time for a handshake
		 * must be left for a connection to be given a turn to work on it, in
		 * milliseconds.
		 */
		static final String SERVER_MIN_BUDGET_PROPERTY =
			"org.apache.river.jeri.ssl.serverHandshakeMinBudget";

		/** The default time that a handshake must have left to work: 2 seconds. */
		static final long DEFAULT_SERVER_MIN_BUDGET = 2_000L;

		/**
		 * The system property that sets how long a server handshake waits for
		 * the peer to answer a flight of the server, in milliseconds.
		 */
		static final String SERVER_CLIENT_FLIGHT_TIMEOUT_PROPERTY =
			"org.apache.river.jeri.ssl.serverHandshakeClientFlightTimeout";

		/** The default time to wait for the answer to a flight: 3 seconds. */
		static final long DEFAULT_SERVER_CLIENT_FLIGHT_TIMEOUT = 3_000L;

		/**
		 * The system property that sets the number of server handshakes that
		 * may compute their first flight at once.
		 */
		static final String SERVER_CPU_PERMITS_PROPERTY =
			HandshakeLimits.CPU_PERMITS_PROPERTY;

		/**
		 * The system property that sets the named groups, in order of
		 * preference, that a server negotiates, separated by commas.  An empty
		 * value negotiates whatever the JVM enables.
		 */
		static final String SERVER_NAMED_GROUPS_PROPERTY =
			"org.apache.river.jeri.ssl.serverNamedGroups";

		/**
		 * The default named groups of a server.  The JVM enables others that
		 * cost the server much more per handshake, which a peer that chooses
		 * the group makes the server pay for: secp521r1 about four times and
		 * ffdhe8192 ten times what x25519 costs.
		 */
		static final String DEFAULT_SERVER_NAMED_GROUPS =
			"X25519MLKEM768,x25519,secp256r1";
        
        private final SslListenEndpoint listenEndpoint;

		/** The request handler */
		private final RequestDispatcher requestDispatcher;

		/** The server socket used to accept connections */
		final ServerSocket serverSocket;

		/** The security context at the time of the listen. */
		private final SecurityContext securityContext;

		/** Whether the listen handle has been closed. */
		private boolean closed = false;

		/** Set of connections created by this listen handle */
		private final Set connections = new HashSet();

		/**
		 * The accepted sockets whose handshake has not finished.  Guarded
		 * by this, like {@code closed} and {@code connections}, so that
		 * close sees every socket that is in one set or the other.
		 */
		private final Set<Handshake> inProgress = new HashSet<Handshake>();

		/** Counts the handshakes by outcome and summarises failures. */
		private final HandshakeCounters counters;

		/**
		 * The time in nanoseconds that a handshake has, counted from the
		 * accept, or 0 for no limit.
		 */
		private final long handshakeTimeoutNanos;

		/**
		 * The time in nanoseconds that a handshake must have left to be given
		 * a turn to work.  A connection that waits for its turn until less is
		 * left is dropped, for it would only be cut off after doing the work.
		 * At most half the time for a handshake, so that a short time is
		 * still enough to work in.
		 */
		private final long minBudgetNanos;

		/**
		 * The time in nanoseconds that a handshake waits, in all, for the peer
		 * to answer a flight of the server, whatever time is left, or 0 for no
		 * such limit.
		 */
		private final long clientFlightNanos;

		/**
		 * The permits that all the listeners that use this copy of the
		 * classes share (see {@code HandshakeLimits}): the sockets
		 * that may be admitted, the handshakes that may work, and those that
		 * may compute a first flight.  A listener gives back only the permits
		 * that its own connections hold.
		 */
		private final HandshakeLimits limits;
		private final Semaphore admission;
		private final Semaphore running;
		private final Semaphore cpu;
		private final Semaphore socketCpu;
		private final int maxHandshakes;
		private final int maxQueued;
		private final int cpuPermits;

		/** The number of times a handshake has been given a permit of {@code cpu}. */
		private final AtomicLong cpuEntries = new AtomicLong();

		/** The number of times a handshake has been given a permit of {@code socketCpu}. */
		private final AtomicLong socketCpuEntries = new AtomicLong();

		/** The named groups to negotiate, or null for those the JVM enables. */
		private final String[] namedGroups;

		/**
		 * Whether every handshake of this handle runs under quantum safe named
		 * groups only, which is what a server needs to meet
		 * QuantumSafeConfidentiality.  False when the groups are not pinned,
		 * since the JVM then enables classical groups too, and false on a
		 * JSSE provider other than SunJSSE, on which the restriction is not
		 * known to bind.  Each connection asks the provider again of the
		 * SSLContext it was made with.
		 */
		final boolean quantumSafeKeyExchange;

		/**
		 * The threads that do the cryptography of the handshakes, or null to
		 * do it inline on each handshake's virtual thread.
		 */
		final HandshakeCompute compute;

		/**
		 * The accepted connections that have not finished their handshake,
		 * which are the permits of {@code admission} that are taken.
		 */
		private final AtomicInteger admitted = new AtomicInteger();

		/** The string form of this handle, for threads and log lines. */
		private final String description;

		/** Used to throttle accept failures */
		private final Object failureLock = new Object();
		private long acceptFailureTime = 0;
		private int acceptFailureCount = 0;

		private volatile Thread acceptThread;

		/**
		 * For tests: run by {@code startHandshake} before it makes the record
		 * of the handshake.
		 */
		volatile Runnable beforeHandshake;

		/**
		 * For tests: run by a handshake task after its connection has been
		 * built and before it completes the handshake.
		 */
		volatile java.util.function.Consumer<Handshake> beforeComplete;

		/**
		 * For tests: run by a handshake task after it has completed and
		 * disarmed the watchdog, and before it registers the connection.
		 */
		volatile java.util.function.Consumer<Handshake> afterComplete;

		/** Creates a listen handle */
		SslListenHandle(RequestDispatcher requestDispatcher,
							ServerSocket serverSocket,
							SslListenEndpoint listenEndpoint)
			throws IOException
		{
			this.requestDispatcher = requestDispatcher;
			this.serverSocket = serverSocket;
				this.listenEndpoint = listenEndpoint;
			securityContext = Security.getContext();
			// acceptThread is initialised after construction via initAcceptThread()
			// to prevent 'this' escaping before the constructor completes.
			this.acceptThread = null;
			this.description = toString();
			this.counters = new HandshakeCounters(logger, description);
			long millis = ((Long) Security.doPrivileged(
				new GetLongAction(SERVER_HANDSHAKE_TIMEOUT_PROPERTY,
								  DEFAULT_SERVER_HANDSHAKE_TIMEOUT))).longValue();
			this.handshakeTimeoutNanos = millis > 0
				? Math.min(millis, Long.MAX_VALUE / 1_000_000L) * 1_000_000L
				: 0L;
			long minBudget = ((Long) Security.doPrivileged(
				new GetLongAction(SERVER_MIN_BUDGET_PROPERTY,
								  DEFAULT_SERVER_MIN_BUDGET))).longValue();
			this.minBudgetNanos = minBudget > 0 && handshakeTimeoutNanos > 0L
				? Math.min(Math.min(minBudget, Long.MAX_VALUE / 1_000_000L) * 1_000_000L,
						   handshakeTimeoutNanos / 2)
				: 0L;
			long flight = ((Long) Security.doPrivileged(
				new GetLongAction(SERVER_CLIENT_FLIGHT_TIMEOUT_PROPERTY,
								  DEFAULT_SERVER_CLIENT_FLIGHT_TIMEOUT))).longValue();
			this.clientFlightNanos = flight > 0
				? Math.min(flight, Long.MAX_VALUE / 1_000_000L) * 1_000_000L
				: 0L;
			this.limits = HandshakeLimits.shared();
			this.maxHandshakes = limits.maxHandshakes;
			this.maxQueued = limits.maxQueued;
			this.cpuPermits = limits.cpuPermits;
			this.admission = limits.admission;
			this.running = limits.running;
			this.cpu = limits.cpu;
			this.socketCpu = limits.socketCpu;
			this.compute = HandshakeCompute.get();
			this.namedGroups = configuredNamedGroups(listenEndpoint, description);
			this.quantumSafeKeyExchange = quantumSafeServer(
				namedGroups, listenEndpoint.getSSLContext());
		}

		/**
		 * Returns the named groups that a server negotiates, from the system
		 * property and what the SSLContext of the endpoint supports, or null
		 * for those the JVM enables.  The one implementation, for the listen
		 * handle and for the check at export, which must agree on whether the
		 * server is quantum safe.
		 *
		 * @param description what a warning calls the server, or null to warn
		 *        of nothing, as the check at export repeats a computation that
		 *        the listen warns of
		 * @throws IOException if the property names only quantum safe groups
		 *         and the server could not offer one of them
		 */
		static String[] configuredNamedGroups(SslListenEndpoint listenEndpoint,
											  String description)
			throws IOException
		{
			String[] supported = null;
			try {
				supported = jsseNamedGroups(listenEndpoint.getSSLContext());
			} catch (RuntimeException e) {
				/* Cannot tell: use the names as they are given. */
			}
			return resolveNamedGroups(parseNamedGroups(
				(String) Security.doPrivileged(
					new GetPropertyAction(SERVER_NAMED_GROUPS_PROPERTY,
										  DEFAULT_SERVER_NAMED_GROUPS))),
				supported, description);
		}

		/**
		 * Returns what {@code supportedNamedGroups} returns, except that a list
		 * of only quantum safe groups, none of which the JVM supports or can be
		 * told to support, fails instead of leaving the groups unpinned.  An
		 * operator who named only the quantum safe group asked for a server that
		 * offers nothing else, and to listen unrestricted would serve every
		 * client with the classical key exchange that the operator excluded,
		 * without saying so to a caller that relies on the constraint.  Any
		 * other list keeps the behaviour of {@code supportedNamedGroups}.
		 *
		 * @throws IOException if the list is not empty, every name in it is
		 *         quantum safe, and none is supported
		 */
		static String[] resolveNamedGroups(String[] requested,
										   String[] supported,
										   String description)
			throws IOException
		{
			boolean quantumSafeRequested = quantumSafeOnly(requested);
			String[] resolved = supportedNamedGroups(
				requested, supported, quantumSafeRequested ? null : description);
			if (quantumSafeRequested && (supported == null || resolved == null)) {
				throw new IOException(
					(description == null ? "" : description + ": ")
					+ "the named groups " + Arrays.asList(requested)
					+ " (property " + SERVER_NAMED_GROUPS_PROPERTY
					+ ") are all quantum safe, but "
					+ (supported == null
						? "the groups that the JVM supports cannot be told"
						: "none is supported by the JVM")
					+ ", so the server would not offer the key exchange it is "
					+ "configured for, and does not listen unrestricted");
			}
			return resolved;
		}

		/**
		 * Creates the accept thread.  Must be called after the constructor
		 * returns so that {@code this} is fully constructed before the method
		 * reference {@code this::acceptLoop} is captured.
		 */
		Thread createAcceptThread() {
			return newThread(toString(), this::acceptLoop);
		}

		/**
		 * Creates and starts the accept thread.  Called once by listen,
		 * after createListenHandle returns, so that {@code this} is fully
		 * constructed and no subclass can leave the handle without an accept
		 * thread.  If the thread cannot be started, closes this handle so the
		 * server socket is not left bound.
		 */
		final void startAccepting() {
			boolean ok = false;
			try {
				acceptThread = createAcceptThread();
				acceptThread.start();
				ok = true;
			} finally {
				if (!ok) {
					close();
				}
			}
		}

		/**
		 * Accepts connections.  The loop only accepts, sets the socket
		 * options and starts a handshake task for the socket, so a peer that
		 * is slow or silent cannot hold up the accepts that follow.  Only a
		 * failure of {@code accept} counts towards the throttle.
		 */
		final void acceptLoop() {
			while (true) {
				Socket socket = null;
				Throwable exception;
				try {
					/*
					 * Wait here, not in accept, while the handshakes in
					 * progress and the connections waiting for one fill the
					 * limit; the operating system queues what arrives.  The
					 * wait takes no place: a listener that is idle in accept
					 * must not hold one, or the listeners of a process would
					 * fill the limit with their idle accept loops.
					 */
					if (!awaitFreePlace()) {
						break;
					}
					socket = serverSocket.accept();
					/*
					 * The place is taken now that there is a connection to
					 * give it to.  Another listener may have taken the last
					 * one meanwhile; then this connection waits here, with no
					 * more than one for each listener beyond the limit, until
					 * a place is free.
					 */
					if (!awaitAdmission()) {
						break;
					}
					/* The handshake now owns the socket and the place. */
					Socket accepted = socket;
					socket = null;
					startHandshake(accepted);
					continue;
				} catch (Exception e) {
					exception = e;
				} catch (Error e) {
					exception = e;
				} finally {
					if (socket != null) {
						/* Accepted, but not admitted: the listener is closing. */
						closeQuietly(socket);
					}
				}
				/* Problem occurred */
				boolean closedSync;
				synchronized (this) {
					closedSync = closed;
				}
				if (!closedSync && logger.isLoggable(Level.INFO)) {
					logThrow(logger, Level.INFO,
						 SslListenHandle.class, "acceptLoop",
						 "accepting connection on {0} throws",
						 new Object[] { this }, exception);
				}
				if (closedSync) {
					break;
				}
				boolean knownFailure =
					(exception instanceof Exception ||
					 exception instanceof OutOfMemoryError ||
					 exception instanceof NoClassDefFoundError);
				if (!(knownFailure && continueAfterAcceptFailure(exception))) {
					try {
						serverSocket.close();
					} catch (IOException e) {
						/* Ignore and continue; we're already handling an exception. */
						if (logger.isLoggable(Level.FINE)) {
							logger.log(Level.FINE,
								   "closing server socket after accept failure throws",
								   e);
						}
					}
					if (!knownFailure) {
						throw (Error) exception;
					} else {
						return;
					}
				}
			}
			/* Closed, or interrupted: the thread was told to stop. */
			close();
		}

		/**
		 * Waits until the limit leaves a place for one more connection,
		 * without taking it.  The semaphore is fair, so the loops that wait
		 * are served in turn: a loop passes when the place that it was next in
		 * line for is free, and gives it back at once.
		 *
		 * @return false if the listener was closed or the thread interrupted
		 */
		private boolean awaitFreePlace() {
			try {
				admission.acquire();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return false;
			}
			admission.release();
			synchronized (this) {
				return !closed;
			}
		}

		/** Closes a socket that will not be used; a failure is of no interest. */
		private void closeQuietly(Socket socket) {
			try {
				socket.close();
			} catch (IOException e) {
				/* Ignore and continue; we're already closing. */
			}
		}

		/**
		 * Takes the permit that admits the connection that has just been
		 * accepted, waiting for one if the limit is reached.
		 *
		 * @return false if the listener was closed or the thread interrupted
		 */
		private boolean awaitAdmission() {
			try {
				admission.acquire();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return false;
			}
			synchronized (this) {
				if (closed) {
					admission.release();
					return false;
				}
			}
			return true;
		}

		/**
		 * Starts the task that does the handshake for a newly accepted
		 * socket, which now owns the permit that the accept loop took.  The
		 * task is a virtual thread that the accept thread creates, so it is
		 * subject-neutral like the accept thread.  If the task cannot be
		 * started the socket is closed; the accept loop is not told, because
		 * the peer has done nothing wrong.
		 */
		void startHandshake(Socket socket) {
			long deadline = 0L;
			if (handshakeTimeoutNanos > 0L) {
				deadline = System.nanoTime() + handshakeTimeoutNanos;
				if (deadline == 0L) {
					deadline = 1L;
				}
			}
			Handshake handshake = null;
			admitted.incrementAndGet();
			boolean started = false;
			try {
				Runnable before = beforeHandshake;
				if (before != null) {
					before.run();
				}
				handshake = new Handshake(socket, deadline);
				/* Send data without delay */
				try {
					socket.setTcpNoDelay(true);
				} catch (SocketException e) {
					/* Ignore and continue; the connection will still work, just with worse latency. */
				}
				/*
				 * Send periodic pings so we can tell if the connection
				 * dies.
				 */
				try {
					socket.setKeepAlive(true);
				} catch (SocketException e) {
					/* Ignore and continue; the connection will still work, just without keep-alive. */
				}
				synchronized (this) {
					if (closed) {
						return;
					}
					inProgress.add(handshake);
				}
				counters.noteAccepted();
				handshake.arm();
				newThread(description + " handshake", handshake).start();
				started = true;
			} catch (Throwable t) {
				counters.noteFailed(HandshakeCounters.Kind.INTERNAL);
				if (logger.isLoggable(Level.FINE)) {
					logger.log(Level.FINE, "starting handshake with "
						   + socket + " throws", t);
				}
			} finally {
				if (!started) {
					/*
					 * Whatever went wrong, even the construction of the
					 * handshake, the socket is closed and the permit that the
					 * accept loop took is given back.
					 */
					if (handshake != null) {
						synchronized (this) {
							inProgress.remove(handshake);
						}
						handshake.closeSocket();
						handshake.release();
					} else {
						try {
							socket.close();
						} catch (IOException e) {
							/* Ignore and continue; we're already closing. */
						}
						admitted.decrementAndGet();
						admission.release();
					}
				}
			}
		}

		/**
		 * Runs the handshake for a socket, then registers the connection and
		 * hands it on.  Whatever happens, the socket leaves {@code
		 * inProgress} and is either part of a registered connection or
		 * closed.  A failure here is that connection's alone; it never stops
		 * the listener.
		 */
		private void handshakeTask(Handshake handshake) {
			SslServerConnection connection = null;
			Throwable failure = null;
			boolean complete = false;
			boolean registered = false;
			try {
				try {
					/*
					 * A connection that waits for its turn costs its socket,
					 * this thread and the bytes of its ClientHello, and
					 * nothing is allocated for the handshake until it has a
					 * permit.  It reads the whole ClientHello first, so that a
					 * peer that goes away is noticed at once, and one that
					 * sends no ClientHello, a part of one, or something that is
					 * not TLS, never takes a place to work in or a permit to
					 * compute.  A socket with no channel is read through its
					 * input stream, and the SSLSocket is given the bytes.
					 */
					handshake.readClientHello();
					handshake.awaitPermit();
					connection = serverConnection(handshake.socket, handshake);
					java.util.function.Consumer<Handshake> hook = beforeComplete;
					if (hook != null) {
						hook.accept(handshake);
					}
					/*
					 * The watchdog and this task race to move the handshake
					 * out of WORKING; whoever wins decides.  Once this task
					 * has won, the watchdog can no longer close the socket,
					 * so the connection can be handed on.
					 */
					complete = handshake.complete();
					java.util.function.Consumer<Handshake> after = afterComplete;
					if (after != null) {
						after.accept(handshake);
					}
				} catch (Throwable t) {
					failure = t;
				}
				try {
					synchronized (this) {
						inProgress.remove(handshake);
						if (failure == null && complete && connection != null && !closed) {
							connections.add(connection);
							registered = true;
						}
					}
				} finally {
					if (!registered) {
						fail(handshake, connection, failure);
					}
				}
			} finally {
				/* The socket is closed or registered: free the permits. */
				handshake.release();
			}
			if (!registered) {
				return;
			}
			counters.noteCompleted();
			final SslServerConnection finalConnection = connection;
			try {
				AccessController.doPrivileged(
				securityContext.wrap(
					new PrivilegedAction() {
						public Object run() {
							handleConnection(
							finalConnection, requestDispatcher);
							return null;
						}
					}), securityContext.getAccessControlContext());
			} catch (Throwable t) {
				boolean closedSync;
				synchronized (this) {
					closedSync = closed;
				}
				if (!closedSync && logger.isLoggable(Level.INFO)) {
					logThrow(logger, Level.INFO,
						 SslListenHandle.class, "handshakeTask",
						 "handling connection {0} throws",
						 new Object[] { connection }, t);
				}
				try {
					/* Removes the connection from the set as well. */
					connection.close();
				} catch (IOException e) {
					/* Ignore and continue; we're already handling an exception. */
					if (logger.isLoggable(Level.FINE)) {
						logger.log(Level.FINE,
							   "closing connection after failure throws", e);
					}
				}
			}
		}

		/**
		 * Disposes of a socket whose handshake did not lead to a registered
		 * connection: counts the failure, and closes the connection if it
		 * was built, or else the raw socket.
		 */
		private void fail(Handshake handshake,
				  SslServerConnection connection,
				  Throwable failure)
		{
			boolean closedSync;
			synchronized (this) {
				closedSync = closed;
			}
			handshake.disarm();
			HandshakeCounters.Kind kind = handshake.isQueueTimedOut()
				? HandshakeCounters.Kind.QUEUE_TIMEOUT
				: handshake.isFlightTimedOut()
				? HandshakeCounters.Kind.FLIGHT_TIMEOUT
				: handshake.isTimedOut()
				? HandshakeCounters.Kind.TIMEOUT
				: closedSync
					? HandshakeCounters.Kind.LISTENER_CLOSED
					: failure == null
						? HandshakeCounters.Kind.INTERNAL
						: HandshakeCounters.classify(failure);
			counters.noteFailed(kind);
			if (logger.isLoggable(Level.FINE)) {
				logger.log(Level.FINE, "handshake with " + handshake
					   + " " + kind.description, failure);
			}
			if (connection != null) {
				try {
					/* Already out of the set, or never in it. */
					connection.closeInternal(false /* removeFromListener */);
				} catch (IOException e) {
					/* Ignore and continue; we're already closed. */
				}
			}
			handshake.closeSocket();
		}

		/**
		 * Splits a list of named groups separated by commas; returns null for
		 * a list with no names.
		 */
		static String[] parseNamedGroups(String list) {
			List<String> names = new ArrayList<String>();
			if (list != null) {
				for (String name : list.split(",")) {
					name = name.trim();
					if (!name.isEmpty()) {
						names.add(name);
					}
				}
			}
			return names.isEmpty() ? null : names.toArray(new String[0]);
		}

		/**
		 * Returns the requested named groups that the engine supports, in the
		 * order requested, for the engine's own spelling of each name.  A name
		 * that is dropped is logged at WARNING.  If none is left, every
		 * handshake would fail, because no client could agree with the server
		 * on a group, so the groups are not pinned (null is returned) and that
		 * is logged at WARNING too.
		 *
		 * @param requested the groups asked for, or null for none
		 * @param supported the groups that the engine supports, or null if
		 *        that is not known, in which case the names are used as given
		 * @param description what the warnings call the server, or null to
		 *        log nothing
		 */
		static String[] supportedNamedGroups(String[] requested,
											 String[] supported,
											 String description)
		{
			if (requested == null || supported == null) {
				return requested;
			}
			List<String> usable = new ArrayList<String>();
			List<String> dropped = new ArrayList<String>();
			for (String name : requested) {
				String found = null;
				for (String s : supported) {
					if (s.equals(name)) {
						found = s;
						break;
					} else if (found == null && s.equalsIgnoreCase(name)) {
						found = s;
					}
				}
				if (found == null) {
					dropped.add(name);
				} else if (!usable.contains(found)) {
					usable.add(found);
				}
			}
			if (usable.isEmpty()) {
				if (description != null) {
					logger.log(Level.WARNING,
						"{0}: none of the named groups {1} (property "
						+ SERVER_NAMED_GROUPS_PROPERTY + ") is supported, so the "
						+ "server does not restrict its named groups",
						new Object[] { description, Arrays.asList(requested) });
				}
				return null;
			}
			if (!dropped.isEmpty() && description != null) {
				logger.log(Level.WARNING,
					"{0}: the named groups {1} (property "
					+ SERVER_NAMED_GROUPS_PROPERTY + ") are not supported and "
					+ "are not offered",
					new Object[] { description, dropped });
			}
			return usable.toArray(new String[0]);
		}

		/**
		 * Builder for subject-neutral virtual infrastructure threads.
		 *
		 * <p>In DirtyChai, {@code Thread} captures {@code Subject.current()} at
		 * construction time ({@code scopedSubject}) and {@code Thread.runWith}
		 * re-establishes it as a ScopedValue scope around the entire thread body.
		 * Infrastructure threads (accept loops, SSL context rebuild) must be
		 * subject-neutral: they are long-lived, block on I/O, and must not run
		 * under a caller's subject (confused-deputy risk).
		 *
		 * <p>Each call to {@code .start()} or {@code .unstarted()} on this builder
		 * is wrapped in {@code Subject.callAs(null, ...)} at the call site, which
		 * is {@link #newThread}, the only use of it and why it is private,
		 * ensuring each constructed thread captures {@code null} as its
		 * {@code scopedSubject}.  {@code Thread.runWith} then takes the no-scope
		 * branch and no ScopedValue subject scope wraps the thread body.
		 */
		private static final Thread.Builder.OfVirtual acceptThreadBuilder = Thread.ofVirtual();


		/**
		 * Creates an unstarted virtual thread, subject-neutral like the
		 * accept thread, for the given task.
		 */
		static Thread newThread(final String name, final Runnable task) {
			return AccessController.doPrivileged((PrivilegedAction<Thread>) () ->
				Subject.callAs(null, () -> {
					synchronized (acceptThreadBuilder) {
						return acceptThreadBuilder.name(name).unstarted(task);
					}
				})
			);
		}

		/**
		 * Throttles the accept loop after ServerSocket.accept throws
		 * an exception, and decides whether to continue at all.  The
		 * current code is borrowed from the JRMP implementation; it
		 * always continues, but it delays the loop after bursts of
		 * failed accepts.  Closing the listener ends the delay.
		 */
		private boolean continueAfterAcceptFailure(Throwable t) {
			/*
			 * If we get a burst of NFAIL failures in NMSEC milliseconds,
			 * then wait for ten seconds.  This is to ensure that individual
			 * failures don't cause hiccups, but sustained failures don't
			 * hog the CPU in futile accept-fail-retry looping.
			 */
			final int NFAIL = 10;
			final int NMSEC = 5000;
			long now = System.currentTimeMillis();
			boolean fail = false;
			synchronized (failureLock){
				if (acceptFailureTime == 0L ||
					(now - acceptFailureTime) > NMSEC)
				{
					// failure time is very old, or this is first failure
					acceptFailureTime = now;
					acceptFailureCount = 0;
				} else {
					// failure window was started recently
					acceptFailureCount++;
					if (acceptFailureCount >= NFAIL) {
						fail = true;
					}
				}
			}
			if (fail) {
				long end = System.nanoTime() + 10_000_000_000L;
				synchronized (this) {
					while (!closed) {
						long remaining = end - System.nanoTime();
						if (remaining <= 0L) {
							break;
						}
						try {
							TimeUnit.NANOSECONDS.timedWait(this, remaining);
						} catch (InterruptedException e) {
							/* Somebody wants this thread to stop. */
							Thread.currentThread().interrupt();
							return false;
						}
					}
				}
				// no need to reset counter/timer
			}
			return true;
		}

		/**
		 * An accepted socket whose handshake is in progress.  It is QUEUED
		 * until it has been given a turn to work, WORKING after that.  The
		 * handshake task and the watchdog race to move it on: the task from
		 * QUEUED to WORKING when it is given its turn and from WORKING to DONE
		 * when the handshake has finished, the watchdog from QUEUED to
		 * QUEUE_TIMED_OUT when the connection has waited so long that the time
		 * that is left is less than a handshake needs, and from WORKING to
		 * TIMED_OUT when it has run out of time, or to FLIGHT_TIMED_OUT when
		 * the peer has taken too long to answer a flight of the server.
		 * Whoever wins decides: after DONE the watchdog never closes the
		 * socket, after a time out the task never hands the connection on or
		 * goes on to work.
		 */
		final class Handshake implements Runnable, SslEngineChannel.ServerGate,
				HandshakeSocket.Watch
		{

			private static final int QUEUED = 0;
			private static final int WORKING = 3;
			private static final int DONE = 1;
			private static final int TIMED_OUT = 2;
			private static final int QUEUE_TIMED_OUT = 4;
			private static final int FLIGHT_TIMED_OUT = 5;

			final Socket socket;

			/** The System.nanoTime() at which the time runs out, or 0. */
			final long deadline;

			private final AtomicInteger state = new AtomicInteger(QUEUED);

			/**
			 * The records of the connection's ClientHello, which have been
			 * read, or null: before they are read, and once their bytes were
			 * given to the engine's channel or to the SSLSocket.
			 */
			private volatile byte[] clientHello;

			/**
			 * The input stream of a socket that has no channel, which is
			 * taken once: a socket from a custom factory may return a new
			 * stream for each call, and a stream may have buffered bytes that
			 * another would not have.
			 */
			private volatile InputStream socketInput;

			private volatile ScheduledFuture<?> timer;

			/**
			 * The time in nanoseconds that the peer has left, in all, to
			 * answer the flight that the server wrote last, or 0 if the server
			 * does not wait for an answer or no such time is set.  Only the
			 * handshake's own thread reads or sets it.
			 */
			private long flightLeft;

			/** The System.nanoTime() at which the read under way began, or 0. */
			private long flightRead;

			/** The watchdog's entry for the read under way, or null. */
			private volatile ScheduledFuture<?> flightTimer;

			/** Whether this handshake holds a permit of {@code running}. */
			private volatile boolean working;

			/** Set once the permits have been given back. */
			private final AtomicBoolean released = new AtomicBoolean();

			/** The thread while it waits for a permit of {@code running}. */
			private volatile Thread waiter;

			Handshake(Socket socket, long deadline) {
				this.socket = socket;
				this.deadline = deadline;
			}

			/**
			 * Reads the whole ClientHello of the connection, while it waits for
			 * its turn: from the channel of the socket, or, if it has none (the
			 * SSLSocket path), from its input stream.  A peer that does not
			 * send a ClientHello is dropped here, whatever it sends, and so is
			 * one that has not sent all of it when the time runs out.  The read
			 * is ended by the watchdog, which closes the socket.
			 */
			void readClientHello() throws IOException {
				waiter = Thread.currentThread();
				try {
					java.nio.channels.SocketChannel channel = socket.getChannel();
					clientHello = channel != null
						? ClientHelloReader.read(channel)
						: ClientHelloReader.read(socketInput());
				} finally {
					waiter = null;
				}
			}

			/**
			 * Returns the one input stream of a socket that has no channel.
			 * Called by the handshake's own thread.
			 */
			InputStream socketInput() throws IOException {
				InputStream in = socketInput;
				if (in == null) {
					in = socket.getInputStream();
					socketInput = in;
				}
				return in;
			}

			/**
			 * Returns the bytes of the ClientHello that were read ahead, and
			 * forgets them, or null if none were.
			 */
			byte[] takeClientHello() {
				byte[] hello = clientHello;
				clientHello = null;
				return hello;
			}

			/**
			 * Waits for a turn to work, for as long as the handshake has time
			 * to spare: the time counts from the accept, so the wait comes out
			 * of it, and a turn is only given if at least the minimum budget
			 * is left, so that the connection is not cut off after the work.
			 * One that cannot have a turn in time is dropped at no cost.
			 */
			void awaitPermit() throws IOException {
				waiter = Thread.currentThread();
				try {
					if (deadline == 0L) {
						running.acquire();
					} else {
						long left = deadline - System.nanoTime() - minBudgetNanos;
						if (left <= 0L || !running.tryAcquire(left, TimeUnit.NANOSECONDS)) {
							dropForWantOfTime();
						}
					}
					working = true;
					if (deadline != 0L && deadline - System.nanoTime() < minBudgetNanos) {
						dropForWantOfTime();
					}
					if (!state.compareAndSet(QUEUED, WORKING)) {
						/* The watchdog got there first. */
						throw new java.net.SocketTimeoutException(
							"timed out waiting for a handshake to be free");
					}
					/* Now the whole of the time is the handshake's own. */
					disarm();
					arm(deadline);
				} catch (InterruptedException e) {
					throw new java.io.InterruptedIOException(
						"interrupted waiting for a handshake to be free");
				} finally {
					waiter = null;
				}
			}

			/**
			 * Ends the wait of a connection that has been given no turn in
			 * time: it did nothing that could have been cut short, and is not
			 * counted as a handshake that timed out.
			 */
			private void dropForWantOfTime() throws IOException {
				state.compareAndSet(QUEUED, QUEUE_TIMED_OUT);
				throw new java.net.SocketTimeoutException(
					"timed out waiting for a handshake to be free");
			}

			/** The permits that this handshake holds one of to compute, or null. */
			private final AtomicReference<Semaphore> computing =
				new AtomicReference<Semaphore>();

			/**
			 * Waits for a permit to compute the first flight, for as long as
			 * the handshake has time.
			 */
			public void begin() throws IOException {
				acquireToCompute(cpu, "the processor");
				cpuEntries.incrementAndGet();
			}

			/**
			 * Waits for a permit to do the handshake with an SSLSocket, for as
			 * long as the handshake has time.  The ClientHello has been read
			 * by then.  The permit is given back by {@link #end}, which the
			 * layered socket calls when the server has written its first
			 * flight and reads from the peer, and the task calls whatever
			 * happens.
			 */
			void beginSocket() throws IOException {
				acquireToCompute(socketCpu, "the processor");
				socketCpuEntries.incrementAndGet();
			}

			private void acquireToCompute(Semaphore permits, String what)
				throws IOException
			{
				waiter = Thread.currentThread();
				try {
					if (deadline == 0L) {
						permits.acquire();
					} else {
						long left = deadline - System.nanoTime();
						if (left <= 0L || !permits.tryAcquire(left, TimeUnit.NANOSECONDS)) {
							throw new java.net.SocketTimeoutException(
								"timed out waiting for " + what);
						}
					}
					computing.set(permits);
				} catch (InterruptedException e) {
					throw new java.io.InterruptedIOException(
						"interrupted waiting for " + what);
				} finally {
					waiter = null;
				}
			}

			/** Gives the permit to compute back, if this handshake has it. */
			public void end() {
				Semaphore permits = computing.getAndSet(null);
				if (permits != null) {
					permits.release();
				}
			}

			/**
			 * Called by the layered socket of the SSLSocket path when the peer
			 * has answered a HelloRetryRequest with its second ClientHello,
			 * before the JDK works on it: the permit to compute is taken again
			 * for that work, as the engine path's gate is entered again.
			 */
			public void helloRetryAnswered() throws IOException {
				beginSocket();
			}

			/**
			 * Called when the server has written a flight and waits for the
			 * peer to answer it.  The work for the processor that the flight
			 * took is done, so the permit goes back, and the peer has the time
			 * that is set for the whole of its answer, which each of its reads
			 * takes from, however slowly it sends.  A peer that replays a
			 * ClientHello, reads the flight and stops therefore holds its
			 * place for that time and not for the rest of the deadline.
			 */
			public void flightWritten() {
				end();
				flightLeft = clientFlightNanos;
			}

			/**
			 * Called before the handshake blocks to read from the peer.  While
			 * the peer owes an answer, the watchdog is given the time that it
			 * has left, unless the deadline of the handshake is nearer.
			 */
			public void beforePeerRead() {
				long left = flightLeft;
				if (left <= 0L) {
					return;
				}
				long now = System.nanoTime();
				flightRead = now;
				if (deadline != 0L && deadline - now <= left) {
					/* The watchdog of the handshake ends it first. */
					return;
				}
				flightTimer = HandshakeWatchdog.schedule(this::flightExpired, left);
			}

			/** Called when a read from the peer has returned, with bytes or without. */
			public void afterPeerRead() {
				ScheduledFuture<?> t = flightTimer;
				if (t != null) {
					flightTimer = null;
					t.cancel(false);
				}
				long began = flightRead;
				if (began != 0L) {
					flightRead = 0L;
					flightLeft = Math.max(1L, flightLeft - (System.nanoTime() - began));
				}
			}

			/**
			 * Called on the watchdog's thread when the peer has run out of
			 * time to answer.  It only decides, like {@link #expired}.
			 */
			private void flightExpired() {
				if (state.compareAndSet(WORKING, FLIGHT_TIMED_OUT)) {
					HandshakeWatchdog.handOff(this::cancel, this::cancel);
				}
			}

			/**
			 * Gives back the permits and stops the watchdog.  The task calls
			 * this when the socket is closed or registered; the permits are
			 * given back once however often it is called.
			 */
			void release() {
				if (released.compareAndSet(false, true)) {
					disarm();
					end();
					if (working) {
						running.release();
					}
					admitted.decrementAndGet();
					admission.release();
				}
			}

			/**
			 * Ends the handshake from another thread: closes the raw socket
			 * and wakes the task if it waits for a permit.  The peer owes
			 * nothing more, so the socket is closed with a reset, which does
			 * not wait for a linger time that a socket from a custom factory
			 * may have.
			 */
			void cancel() {
				try {
					socket.setSoLinger(true, 0);
				} catch (IOException | RuntimeException e) {
					/* Ignore and continue; closing is what matters. */
				}
				closeSocket();
				Thread t = waiter;
				if (t != null) {
					t.interrupt();
				}
			}

			public void run() {
				handshakeTask(this);
			}

			/**
			 * Starts the watchdog for this handshake: it ends the wait for a
			 * turn when so little time is left that a turn would be of no use,
			 * and the handshake itself when the time has run out.
			 */
			void arm() {
				if (deadline != 0L) {
					arm(deadline - minBudgetNanos);
				}
			}

			private void arm(long at) {
				if (deadline != 0L) {
					Runnable task = at == deadline
						? this::expired : this::expiredQueued;
					timer = HandshakeWatchdog.schedule(
						task, Math.max(0L, at - System.nanoTime()));
				}
			}

			/** Stops the watchdog if it has not yet started to run. */
			void disarm() {
				ScheduledFuture<?> t = timer;
				if (t != null) {
					t.cancel(false);
				}
				t = flightTimer;
				if (t != null) {
					t.cancel(false);
				}
			}

			/**
			 * Called on the watchdog's thread when the time for a connection to
			 * wait for its turn has run out.  It only decides, like {@link
			 * #expired}.
			 */
			private void expiredQueued() {
				if (state.compareAndSet(QUEUED, QUEUE_TIMED_OUT)) {
					HandshakeWatchdog.handOff(this::cancel, this::cancel);
				}
			}

			/**
			 * Called on the watchdog's thread when the time has run out.  It
			 * only decides, and leaves the closing, which can block, to
			 * another thread, so that one handshake cannot delay the deadline
			 * of any other.  Only if no thread can be started, even to try
			 * again, is the close done on the watchdog's thread: it is
			 * abortive, so it does not wait, and without it the socket and the
			 * permits would be held for ever.
			 */
			private void expired() {
				if (state.compareAndSet(WORKING, TIMED_OUT)
					|| state.compareAndSet(QUEUED, QUEUE_TIMED_OUT))
				{
					HandshakeWatchdog.handOff(this::cancel, this::cancel);
				}
			}

			/**
			 * Cuts the handshake off now: closes the raw socket, unless the
			 * task has already completed the handshake.  What the watchdog
			 * does, on another thread, when the time has run out.
			 *
			 * @return whether the handshake was cut off
			 */
			boolean timedOut() {
				if (!state.compareAndSet(WORKING, TIMED_OUT)
					&& !state.compareAndSet(QUEUED, QUEUE_TIMED_OUT))
				{
					return false;
				}
				cancel();
				return true;
			}

			/**
			 * Called by the task when the handshake has finished: disarms the
			 * watchdog.
			 *
			 * @return false if the watchdog got there first, in which case
			 *         the raw socket is closed and the connection is dead
			 */
			boolean complete() {
				boolean won = state.compareAndSet(WORKING, DONE);
				disarm();
				return won;
			}

			/** Whether the watchdog cut the handshake off, working or waiting. */
			boolean isTimedOut() {
				int s = state.get();
				return s == TIMED_OUT || s == QUEUE_TIMED_OUT || s == FLIGHT_TIMED_OUT;
			}

			/** Whether the watchdog cut the handshake off for want of an answer to a flight. */
			boolean isFlightTimedOut() {
				return state.get() == FLIGHT_TIMED_OUT;
			}

			/** Whether the connection was dropped before it was given a turn. */
			boolean isQueueTimedOut() {
				return state.get() == QUEUE_TIMED_OUT;
			}

			/**
			 * Closes the raw socket, which ends any read or write that the
			 * handshake is blocked in.  It is safe to call more than once and
			 * from any thread.
			 */
			void closeSocket() {
				try {
					socket.close();
				} catch (IOException e) {
					/* Ignore and continue; we're already closing. */
					if (logger.isLoggable(Level.FINE)) {
						logger.log(Level.FINE, "closing " + this + " throws", e);
					}
				}
			}

			/** Names the peer by address; a name would need a reverse lookup. */
			public String toString() {
				java.net.InetAddress address = socket.getInetAddress();
				return (address == null ? "?" : address.getHostAddress())
					+ ":" + socket.getPort();
			}
		}

		/** Returns a string representation of this object. */
		public String toString() {
			return getClassName(this) + "[" +
			listenEndpoint.serverHost + ":" + getPort() + "]";
		}

		/**
		 * Returns a connection for the specified socket, doing the handshake
		 * that the argument describes: when it has run out of time, and the
		 * gate on its use of the processor.
		 */
		SslServerConnection serverConnection(Socket socket, Handshake handshake)
			throws IOException
		{
			return new SslServerConnection(this, socket, handshake);
		}

		/** Handles a newly accepted server connection.
		 *
		 * <p>Wraps the connection-manager call in
		 * {@code Subject.callAs(listenEndpoint.serverSubject, ...)} so that
		 * {@code Subject.current()} equals the service subject at MuxServer
		 * construction time.  This allows dispatch threads to restore the
		 * service subject via {@code Subject.callAs(serverSubject, ...)} and
		 * make authenticated outbound calls (e.g. codebase lookup) during
		 * argument unmarshal.
		 */
		void handleConnection(SslServerConnection connection,
							  RequestDispatcher requestDispatcher)
		{
			final Subject resolved = listenEndpoint.serverSubject;
			try {
				if (Utilities.isWorkerSubject(resolved)) {
					// The WorkerSubject (the process SPIFFE identity) must NOT be passed
					// to Subject.callAs/doAs (it throws) nor captured by
					// Subject.current().  Its principals are carried in the
					// AccessControlContext transmitted via JERI and used for the
					// AuthenticationPermission check directly; outbound calls made during
					// dispatch read the worker fresh via Subject.processWorker().  So
					// handle the connection without binding a thread-scoped subject.
					listenEndpoint.getServerConnectionManager().handleConnection(
						connection, requestDispatcher);
				} else {
					// An explicitly-supplied (non-WorkerSubject) service Subject: bind it
					// via callAs so its principals are Subject.current() at MuxServer
					// construction, letting dispatch restore it for outbound calls.
					Subject.callAs(resolved, (Callable<Void>) () -> {
						listenEndpoint.getServerConnectionManager().handleConnection(
							connection, requestDispatcher);
						return null;
					});
				}
			} catch (RuntimeException e) {
				throw e;
			} catch (Exception e) {
				throw new RuntimeException(e);
			}
		}

		/** Returns the port on which this handle is listening. */
		private int getPort() {
			return serverSocket.getLocalPort();
		}

		/* inherit javadoc */
		public void close() {
			List<SslServerConnection> toClose;
			List<Handshake> toCancel;
			synchronized (this) {
			if (closed) {
				return;
			}
			logger.log(Level.FINE, "closing {0}", this);
			closed = true;
			toClose = new ArrayList<SslServerConnection>(connections);
			connections.clear();
			toCancel = new ArrayList<Handshake>(inProgress);
			/* Ends the delay of a throttled accept loop. */
			notifyAll();
			}
			/* Wakes an accept loop that waits for a permit. */
			Thread acceptor = acceptThread;
			if (acceptor != null && acceptor != Thread.currentThread()) {
				acceptor.interrupt();
			}
			try {
				serverSocket.close();
			} catch (IOException e) {
				/* Ignore and continue; we're already closed. */
				if (logger.isLoggable(Level.FINE)) {
					logger.log(Level.FINE, "closing server socket throws", e);
				}
			}
			/*
			 * Close the raw sockets of the handshakes in progress, not the
			 * connections: a connection's close would write close_notify and
			 * could block.  Each task removes its own entry and, finding the
			 * handle closed, does not register a connection.
			 */
			for (Handshake handshake : toCancel) {
				handshake.cancel();
			}
			for (SslServerConnection connection : toClose) {
				try {
					/*
					 * Call closeInternal because close would call back to
					 * remove the connection; we've already cleared connections.
					 */
					connection.closeInternal(
					false /* removeFromListener */);
				} catch (IOException e) {
					/* Ignore and continue; we're already closed. */
					if (logger.isLoggable(Level.FINE)) {
						logger.log(Level.FINE,"closing connection "+ connection + " throws", e);
					}
				}
			}
			/* Reports the failures that have not been, and stops the timer. */
			counters.close();
		}

		/** Returns the number of registered connections. */
		synchronized int connectionCount() {
			return connections.size();
		}

		/** Returns the number of accepted sockets whose handshake is running. */
		synchronized int inProgressCount() {
			return inProgress.size();
		}

		/** Returns the accept thread, or null if it has not been started. */
		Thread acceptThread() {
			return acceptThread;
		}

		/** Returns the permits that the listeners of the JVM share. */
		HandshakeLimits limits() {
			return limits;
		}

		/** Returns the number of handshakes working, in the whole JVM. */
		int runningHandshakes() {
			return maxHandshakes - running.availablePermits();
		}

		/** Returns the number of accepted connections not yet through the handshake. */
		int admittedConnections() {
			return admitted.get();
		}

		/** Returns the number of permits to compute a first flight that are free. */
		int cpuPermitsAvailable() {
			return cpu.availablePermits();
		}

		/** Returns how often a handshake has been given a permit to compute. */
		long cpuEntries() {
			return cpuEntries.get();
		}

		/** Returns the number of permits to do a handshake with an SSLSocket that are free. */
		int socketCpuPermitsAvailable() {
			return socketCpu.availablePermits();
		}

		/** Returns how often a handshake has been given a permit to do one with an SSLSocket. */
		long socketCpuEntries() {
			return socketCpuEntries.get();
		}

		/** Returns the number of permits to compute a first flight. */
		int cpuPermits() {
			return cpuPermits;
		}

		/** Returns the milliseconds that a handshake waits for the answer to a flight, or 0. */
		long clientFlightMillis() {
			return TimeUnit.NANOSECONDS.toMillis(clientFlightNanos);
		}

		/** Returns the most handshakes that work at once. */
		int maxHandshakes() {
			return maxHandshakes;
		}

		/** Returns the most connections that wait for a handshake to be free. */
		int maxQueued() {
			return maxQueued;
		}

		/** Returns the counters of the handshakes of this listener. */
		HandshakeCounters counters() {
			return counters;
		}

		/**
		 * Called when a connection is closed without a call to close on this
		 * listener.
		 */
		synchronized void noteConnectionClosed(
			SslServerConnection connection)
		{
			connections.remove(connection);
		}

		/* inherit javadoc */
		public ListenCookie getCookie() {
			return new SslListenCookie(getPort(), listenEndpoint);
		}
	} // end SslListenHandle

	/** Implements ListenCookie */
	static final class SslListenCookie implements ListenCookie {
		private final int port;
		private final ListenEndpoint listenEndpoint;

		SslListenCookie(int port, ListenEndpoint listenEndpoint) {
			this.port = port;
				this.listenEndpoint = listenEndpoint;
		}

		/** Returns the port on which the associated handle is listening. */
		final int getPort() {
			return port;
		}

		/**
		 * Returns the listen endpoint associated with this listen cookie.
		 */
		final ListenEndpoint getListenEndpoint() {
			return listenEndpoint;
		}
	}// end SslListenCookie

	/** Implements ServerConnection */
	static class SslServerConnection extends Utilities implements ServerConnection {

		/** The listen handle that accepted this connection */
		private final SslListenHandle listenHandle;

		/**
		 * The JSSE socket used for communication, or {@code null} when the
		 * SSLEngine keystone path is driving TLS (the default for
		 * channel-backed accepted sockets).  Non-null only for the
		 * HTTPS/custom-serverSocketFactory fallback path.
		 */
		final SSLSocket sslSocket;

		/**
		 * The {@code SSLEngine}-over-{@code SocketChannel} driver for the
		 * direct SSL transport, or {@code null} when driving via
		 * {@code sslSocket}.  Uses the same {@code SSLContext} +
		 * {@code ServerAuthManager} + {@code SubjectCredentials} the socket
		 * path used, so mTLS/SPIFFE client authentication is unchanged.
		 */
		final SslEngineChannel engineChannel;

		/** The accepted peer address, for permission checks / context. */
		private final java.net.InetAddress peerAddress;
		private final int peerPort;

		/** The inbound request handle for this connection. */
		private final InboundRequestHandle requestHandle =
			new InboundRequestHandle() { };

		/**
		 * The session for this connection's socket, or null if not retrieved
		 * yet.  Check that the current session matches to prevent new
		 * handshakes.
		 */
		private final SSLSession session;

		/**
		 * The client subject -- depends on session being set.  This instance
		 * is read-only. 
		 */
		private final Subject clientSubject;

		/** The client principal -- depends on session being set. */
		private final X500Principal clientPrincipal;

		/** The server principal -- depends on session being set. */
		private final X500Principal serverPrincipal;

		/**
		 * The authentication permission required for this connection, or null
		 * if the server is anonymous -- depends on session being set.
		 */
		private final AuthenticationPermission authPermission;

		/** The cipher suite -- depends on session being set. */
		private final String cipherSuite;

		/**
		 * Whether this connection's handshake ran under quantum safe named
		 * groups only, on a JSSE provider on which that restriction binds.
		 * The listen handle says the first; the provider is asked of the
		 * SSLContext that made THIS connection's engine or socket, because
		 * the endpoint replaces its SSLContext when its credentials rotate,
		 * and the new one can come from another provider than the one the
		 * handle saw when it was made.
		 */
		private final boolean quantumSafeKeyExchange;
        
		/** True if the connection has been closed. */
		volatile boolean closed;

		/** Creates a server connection */
		SslServerConnection(SslListenHandle listenHandle, Socket socket,
							SslListenHandle.Handshake handshake)
			throws IOException
		{
			long deadline = handshake.deadline;
			this.listenHandle = listenHandle;
			this.peerAddress = socket.getInetAddress();
			this.peerPort = socket.getPort();
			java.nio.channels.SocketChannel ch = socket.getChannel();
			try {
				final SSLSession sess;
				/* Whether the SSLContext of this handshake binds its groups. */
				final boolean groupsBind;
				if (ch != null) {
					/*
					 * SSLEngine keystone path: drive the server-side TLS 1.3
					 * handshake (server mode, mandatory client auth) over the
					 * accepted channel.  Credential selection and client-cert
					 * trust/SPIFFE validation run through the same
					 * ServerAuthManager JSSE callbacks the socket path used.
					 */
					sslSocket = null;
					javax.net.ssl.SSLContext sslContext =
						listenHandle.listenEndpoint.getSSLContext();
					groupsBind = quantumSafeJsseProvider(sslContext);
					SSLEngine engine = sslContext.createSSLEngine();
					engine.setUseClientMode(false);
					engine.setNeedClientAuth(true);
					/*
					 * Pin the protocol to TLS 1.3 and the cipher suites, via
					 * SSLParameters.  Pinning TLS 1.3 ENFORCES the "no
					 * renegotiation" premise the engine path relies on to drop
					 * the SSLSocket identity-swap guard (see decacheSession),
					 * rather than assuming it from the SSLContext default.
					 */
					javax.net.ssl.SSLParameters params = engine.getSSLParameters();
					params.setCipherSuites(getSupportedCipherSuites());
					params.setProtocols(new String[]{ "TLSv1.3" });
					/*
					 * Pin the key exchange groups.  The peer picks from the
					 * groups the server enables, and the dearest cost the
					 * server several times as much as the cheapest.
					 */
					if (listenHandle.namedGroups != null) {
						params.setNamedGroups(listenHandle.namedGroups);
					}
					engine.setSSLParameters(params);
					engineChannel = new SslEngineChannel(
						engine, ch,
						socket.getInetAddress() + ":" + socket.getPort());
					/*
					 * Drive the handshake inline on this (virtual) handshake
					 * thread; delegated tasks run on the handshake compute
					 * threads, or inline if there are none (see
					 * HandshakeCompute).  The thread is subject-neutral, so
					 * client-auth credential selection reads the ServerAuthManager
					 * captured subject, not an ambient thread subject.  The
					 * reads and writes block; the watchdog ends the handshake
					 * by closing the socket if it takes too long.
					 */
					if (listenHandle.compute != null) {
						engineChannel.setTaskRunner(listenHandle.compute.runner(
							() -> handshake.isTimedOut() || socket.isClosed()));
					}
					/* What was read ahead while the connection waited. */
					byte[] first = handshake.takeClientHello();
					if (first != null) {
						engineChannel.prime(first);
					}
					engineChannel.handshakeServer(handshake);
					sess = engine.getSession();
					/*
					 * Fail-closed: the negotiated protocol MUST be TLS 1.3
					 * (belt-and-suspenders with setProtocols above), and no new
					 * session may be created on this engine afterward -- the
					 * SSLSocket path's setEnableSessionCreation(false), restored.
					 */
					if (!"TLSv1.3".equals(sess.getProtocol())) {
						throw new SecurityException(
							"Refusing non-TLS-1.3 connection: negotiated "
							+ sess.getProtocol()
							+ " (the SSLEngine transport requires TLS 1.3)");
					}
					engine.setEnableSessionCreation(false);
				} else {
					/*
					 * Fallback (custom serverSocketFactory / HTTPS): channel-less
					 * accepted socket, drive TLS via SSLSocket as before.  The
					 * ClientHello has been read from the socket, so that a
					 * peer that sends no ClientHello, or part of one, takes no
					 * permit; the
					 * JDK is given its bytes first and reads on from the
					 * socket.  A socket made so is in server mode.  The socket
					 * it is layered over notes when the first flight has been
					 * written, and gives the permit back then.
					 */
					engineChannel = null;
					byte[] first = handshake.takeClientHello();
					HandshakeSocket layered = new HandshakeSocket(socket,
						handshake.socketInput(), socket.getOutputStream(),
						handshake);
					/*
					 * The factory is held apart from the SSLContext it came
					 * from, and a rotation can replace both between two
					 * reads.  The provider is taken to bind the groups only
					 * if the same context, of such a provider, is seen
					 * before and after the factory is taken.
					 */
					javax.net.ssl.SSLContext contextBefore =
						listenHandle.listenEndpoint.getSSLContext();
					javax.net.ssl.SSLSocketFactory socketFactory =
						listenHandle.listenEndpoint.getSSLSocketFactory();
					groupsBind = contextBefore
							== listenHandle.listenEndpoint.getSSLContext()
						&& quantumSafeJsseProvider(contextBefore);
					sslSocket = (SSLSocket) socketFactory.createSocket(
						layered, new java.io.ByteArrayInputStream(
							first != null ? first : new byte[0]),
						true /* autoClose */);
					sslSocket.setEnabledCipherSuites(getSupportedCipherSuites());
					/* Need to put in server mode before requesting client auth. */
					sslSocket.setUseClientMode(false);
					sslSocket.setNeedClientAuth(true);
					/*
					 * TLS 1.3 only, as on the engine path, which its permits and
					 * its bounds are made for: a TLS 1.2 handshake has the
					 * client's certificate and key exchange in plain records
					 * that can be replayed from any capture, and its server
					 * does the work for them outside the permit.
					 */
					sslSocket.setEnabledProtocols(new String[]{ "TLSv1.3" });
					if (listenHandle.namedGroups != null) {
						javax.net.ssl.SSLParameters sp = sslSocket.getSSLParameters();
						sp.setNamedGroups(listenHandle.namedGroups);
						sslSocket.setSSLParameters(sp);
					}
					/*
					 * Handshake explicitly, rather than through getSession,
					 * which has no time limit and hides the cause of a
					 * failure.  The handshake cannot be split into its work
					 * and its waits, so the permit that bounds the work is
					 * held from here until the layered socket sees the JDK
					 * read after it wrote its first flight, or, if that does
					 * not come, until the handshake ends: the time that is
					 * left bounds both, for the read timeout cuts off a silent
					 * peer, and the watchdog the whole handshake, and a write
					 * to a peer that does not read.
					 */
					handshake.beginSocket();
					try {
						int soTimeout = sslSocket.getSoTimeout();
						if (deadline != 0L) {
							long left = TimeUnit.NANOSECONDS.toMillis(
								deadline - System.nanoTime());
							if (left <= 0L) {
								throw new java.net.SocketTimeoutException(
									"TLS handshake timed out");
							}
							sslSocket.setSoTimeout((int) Math.min(left, Integer.MAX_VALUE));
						}
						sslSocket.startHandshake();
						sslSocket.setSoTimeout(soTimeout);
					} finally {
						layered.finish();
						handshake.end();
					}
					sess = sslSocket.getSession();
					if (!"TLSv1.3".equals(sess.getProtocol())) {
						throw new SecurityException(
							"Refusing non-TLS-1.3 connection: negotiated "
							+ sess.getProtocol()
							+ " (the SSLSocket transport requires TLS 1.3)");
					}
					sslSocket.setEnableSessionCreation(false);
				}
				session = sess;
				quantumSafeKeyExchange =
					listenHandle.quantumSafeKeyExchange && groupsBind;
				cipherSuite = session.getCipherSuite();
				if ("NULL".equals(getKeyExchangeAlgorithm(cipherSuite))) {
					throw new SecurityException("Handshake failed: " + cipherSuite);
				}
				clientSubject = getClientSubject(session);
				clientPrincipal = clientSubject != null
					? ((X500Principal)
					   clientSubject.getPrincipals().iterator().next())
					: null;
				X509Certificate serverCert =
					listenHandle.listenEndpoint.getAuthManager().getServerCertificate(session);
				if (serverCert == null){
					IOException e = new IOException("Server Certificate cannot be null");
					e.fillInStackTrace();
					throw e;
				}
				serverPrincipal = serverCert.getSubjectX500Principal();
				if (serverPrincipal != null) {
					authPermission = new AuthenticationPermission(
						Collections.singleton(serverPrincipal),
						(clientPrincipal != null
						 ? Collections.singleton(clientPrincipal) : null),
						"accept");
				} else {
					authPermission = null;
				}
			} catch (SecurityException e){
				throw new IOException("Unable to create session", e);
			}
			logger.log(Level.FINE, "created {0}", this);
		}

		/* inherit javadoc */
		@Override
		public final String toString() {
			StringBuilder sb = new StringBuilder();
			sb.append(getClassName(this)).append("[");
			if (session != null) sb.append(session).append(", ");
			sb.append(listenHandle.listenEndpoint.serverHost).append(":");
			if (sslSocket != null) {
				sb.append(sslSocket.getLocalPort())
					.append("<=").append(sslSocket.getInetAddress().getHostAddress())
					.append(":").append(sslSocket.getPort());
			} else {
				sb.append("engine<=")
					.append(peerAddress == null ? "?" : peerAddress.getHostAddress())
					.append(":").append(peerPort);
			}
			sb.append("]");
			return sb.toString();
		}

		/* -- Implement ServerConnection -- */

		/* inherit javadoc */
		@Override
		public InputStream getInputStream() throws IOException {
			return engineChannel != null
				? engineChannel.getInputStream()
				: sslSocket.getInputStream();
		}

		/* inherit javadoc */
		@Override
		public OutputStream getOutputStream() throws IOException {
			return engineChannel != null
				? engineChannel.getOutputStream()
				: sslSocket.getOutputStream();
		}

		/* inherit javadoc */
		@Override
		public SocketChannel getChannel() {
			/*
			 * Always null: the raw SocketChannel carries ciphertext; the JERI
			 * mux must read plaintext via the wrap/unwrap streams instead of
			 * the raw channel (which would bypass TLS).  Matches the SSLSocket
			 * transport, which likewise returned null here.
			 */
			return null;
		}

		/* inherit javadoc */
		@Override
		public InboundRequestHandle processRequestData(InputStream in,
													   OutputStream out)
		{
			if (in == null || out == null) {
				throw new NullPointerException("Arguments cannot be null");
			}
			SecurityException exception;
			try {
				long now = System.currentTimeMillis();
				decacheSession();
				long create = session.getCreationTime();
				long expiration = create + listenHandle.listenEndpoint.maxServerSessionDuration;
				/* Check for rollover */
				if (expiration < create) {
					expiration = Long.MAX_VALUE;
				}
				if (expiration < now) {
					/*
					 * The session has expired.  Invalidate the session so that
					 * it is not reused, and throw an exception.
					 */
					session.invalidate();
					throw new SecurityException("Session has expired");
				}
				if (serverPrincipal != null) {
					listenHandle.listenEndpoint.getAuthManager().checkCredentials(session, clientSubject);
				}
				return requestHandle;
			} catch (SecurityException e) {
				exception = e;
			} catch (GeneralSecurityException e) {
				exception = new SecurityException(e.getMessage());
				exception.initCause(e);
			}
			try {
				out.close();
			} catch (IOException e2) {
			}
			if (logger.isLoggable(Levels.FAILED)) {
				logThrow(logger, Levels.FAILED,
					 SslServerConnection.class, "processRequestData",
					 "process request data for session {0}\nclient {1}\n" +
					 "throws",
					 new Object[] { session, subjectString(clientSubject) },
					 exception);
			}
			throw exception;
		}

		/**
		 * Make sure the cached session is up to date, and set session-related
		 * fields if needed.
		 */
		private void decacheSession() {
			if (engineChannel != null) {
				/*
				 * The engine path drops the SSLSocket path's "new handshake
				 * occurred" identity-swap guard because TLS 1.3 has no
				 * renegotiation.  That premise is ENFORCED, not assumed: the
				 * handshake pinned the protocol to TLS 1.3 and called
				 * setEnableSessionCreation(false).  Re-assert it fail-closed on
				 * every request so a session whose protocol is somehow not TLS
				 * 1.3 (which would be renegotiable, reopening the swap hazard)
				 * is rejected rather than trusted.
				 */
				if (!session.isValid()) {
					throw new SecurityException("Session invalid");
				}
				if (!"TLSv1.3".equals(session.getProtocol())) {
					throw new SecurityException(
						"Refusing request on a non-TLS-1.3 session ("
						+ session.getProtocol() + "): the SSLEngine transport's "
						+ "no-renegotiation guarantee holds only for TLS 1.3");
				}
				return;
			}
			SSLSession socketSession = sslSocket.getSession();
			if (session == socketSession) {
				return;
			} else if ( !session.isValid()){
				throw new SecurityException("Session invalid");
			} else {
				/*
				 * We disable session creation as soon as we notice the
				 * first session, but it is possible that a second
				 * handshake could have started by then, so check that we
				 * have the same session.  -tjb[31.Jan.2003]
				 */
				throw new SecurityException("New handshake occurred on socket");
			}
		}

		/**
		 * Returns the read-only <code>Subject</code> associated with the
		 * client host connected to the other end of the connection on the
		 * specified <code>SSLSocket</code>.  Returns null if the client is
		 * anonymous.
		 */
		private Subject getClientSubject(SSLSession session) {
			try {
				Certificate[] certificateChain = session.getPeerCertificates();
				if (certificateChain != null
					&& certificateChain.length > 0
					&& certificateChain[0] instanceof X509Certificate)
				{
					/*
					 * The client subject is the authenticated *remote peer* worker
					 * identity, minted from the verified mTLS peer certificate chain as a
					 * read-only RemoteSubject (a WorkerSubject subclass): X.500 DN + SPIFFE
					 * URI principals derived from the leaf, the CertPath credential, and no
					 * private credentials.  Both identity halves come from the cert (never
					 * the wire), and a WorkerSubject can never be callAs/doAs'd -- so the
					 * SPIFFE principal is an additive, authenticated identity used for
					 * Gate-1 ACC stamping (BasicInvocationDispatcher), not transmitted.
					 */
					Subject remote = mintRemoteSubject(certificateChain);
					if (remote != null) {
						return remote;
					}
					/*
					 * Defensive fallback only (JGDMS runs on DirtyChai, where RemoteSubject
					 * is always present): a plain read-only X.500 Subject, no SPIFFE principal.
					 */
					X509Certificate cert = (X509Certificate) certificateChain[0];
					return new Subject(
						true,
						Collections.singleton(cert.getSubjectX500Principal()),
						Collections.singleton(getCertFactory().generateCertPath(Arrays.asList(certificateChain))),
						Collections.EMPTY_SET
					);
				}
			} catch (SSLPeerUnverifiedException e) {
			} catch (CertificateException e) {
				logger.log(Levels.HANDLED,
	       				   "get client subject caught exception", e);
			}
			return null;
		}

		/* inherit javadoc */
		public void checkPermissions(InboundRequestHandle requestHandle) {
			check(requestHandle);
			SecurityManager sm = System.getSecurityManager();
			if (sm != null) {
				try {
					java.net.InetAddress addr = (sslSocket != null)
						? sslSocket.getInetAddress() : peerAddress;
					int p = (sslSocket != null) ? sslSocket.getPort() : peerPort;
					if (addr != null) sm.checkAccept(addr.getHostAddress(), p);
					if (authPermission != null) sm.checkPermission(authPermission);
				} catch (SecurityException e) {
					if (logger.isLoggable(Levels.FAILED)) {
						logThrow(logger, Levels.FAILED,
							 SslServerConnection.class, "checkPermissions",
							 "check permissions for {0} throws",
							 new Object[] { this },
							 e);
					}
					throw e;
				}
			}
		}

		/**
		 * Checks that the argument is the request handle for this connection.
		 */
		private void check(InboundRequestHandle requestHandle) {
			if (requestHandle == null) {
				throw new NullPointerException("Request handle cannot be null");
			} else if (requestHandle != this.requestHandle) {
				throw new IllegalArgumentException(
					"Wrong request handle: found " + requestHandle +
					", expected " + this.requestHandle);
			}
		}

		/* inherit javadoc */
		public InvocationConstraints checkConstraints(InboundRequestHandle requestHandle,
													  InvocationConstraints constraints)
			throws UnsupportedConstraintException
		{
			check(requestHandle);
			if (constraints == null) {
				throw new NullPointerException("Constraints cannot be null");
			}
			InvocationConstraints result = getUnfulfilledIntegrityOrAtomicityConstraints(
			cipherSuite, clientPrincipal, serverPrincipal,
			quantumSafeKeyExchange, constraints);
			if (result == null) {
				UnsupportedConstraintException uce = 
	 				new UnsupportedConstraintException(
					"Constraints are not supported: " + constraints);
				if (logger.isLoggable(Levels.FAILED)) {
					logThrow(logger, Levels.FAILED,
						 SslServerConnection.class, "checkConstraints",
						 "check constraints for {0}\nwith {1}\n" +
						 "throws",
						 new Object[] {SslServerConnection.this, constraints},
						 uce);
				}
				throw uce;
			}
			if (logger.isLoggable(Level.FINE)) {
				logger.log(Level.FINE,
				   "check constraints for {0}\nwith {1}\nreturns {2}",
				   new Object[] {
					   SslServerConnection.this, constraints,
					   result
				   });
			}
			return result;
		}

		/* inherit javadoc */
		public void populateContext(InboundRequestHandle requestHandle,
						Collection context)
		{
			check(requestHandle);
			java.net.InetAddress addr = (sslSocket != null)
				? sslSocket.getInetAddress() : peerAddress;
			if (addr != null) Util.populateContext(context, addr);
			Util.populateContext(context, clientSubject);
		}

		/* inherit javadoc */
		public void close() throws IOException {
			closeInternal(true);
		}

		/**
		 * Like close, but does not call noteConnectionClosed unless
		 * removeFromListener is true.
		 */
		void closeInternal(boolean removeFromListener)
			throws IOException
		{
			synchronized (this) {
				if (closed) return;
				logger.log(Level.FINE, "closing {0}", this);
				closed = true;
			}
			try {
				if (engineChannel != null) {
					engineChannel.close();
				} else {
					sslSocket.close();
				}
			} finally {
				/*
				 * Closing writes close_notify, which fails if the peer has
				 * gone; the connection must leave the listener's set all the
				 * same, or it stays there, with its buffers, for ever.
				 */
				if (removeFromListener) listenHandle.noteConnectionClosed(this);
			}
		}
	}
}// end SslServerEndpointImpl
