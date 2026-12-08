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

import org.apache.river.action.GetPropertyAction;
import org.apache.river.api.net.Uri;
import org.apache.river.collection.WeakSoftTable;
import java.lang.ref.ReferenceQueue;
import java.net.URISyntaxException;
import java.security.AccessController;
import java.security.KeyManagementException;
import java.security.NoSuchAlgorithmException;
import java.security.NoSuchProviderException;
import java.security.Principal;
import java.security.PrivilegedAction;
import java.security.SecureRandom;
import java.security.cert.CertPath;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.StringTokenizer;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.security.auth.AuthPermission;
import javax.security.auth.Subject;
import javax.security.auth.x500.X500Principal;
import javax.security.auth.x500.X500PrivateCredential;
import net.jini.core.constraint.ClientMaxPrincipal;
import net.jini.core.constraint.ClientMinPrincipal;
import net.jini.core.constraint.ConstraintAlternatives;
import net.jini.core.constraint.Integrity;
import net.jini.core.constraint.InvocationConstraint;
import net.jini.core.constraint.InvocationConstraints;
import net.jini.core.constraint.ServerMinPrincipal;
import net.jini.io.UnsupportedConstraintException;
import net.jini.jeri.Endpoint;

/**
 * Provides miscellaneous utilities for the classes in this package.
 *
 * 
 */
abstract class Utilities
// The AuthManager hierarchy (FilterX509TrustManager) extends
// X509ExtendedKeyManager, so the SSLEngine keystone path dispatches
// chooseEngine{Client,Server}Alias to it directly.  It implements the plain
// X509TrustManager (it cannot also extend the X509ExtendedTrustManager class);
// JSSE's AbstractTrustManagerWrapper forwards engine trust checks to the 2-arg
// methods, which run the same SPIFFE/X.500 evaluation (see FilterX509TrustManager).
{
    
    /* -- Fields -- */

    /**
     * {@code Subject.processWorker()} on the DirtyChai JDK -- the ambient SPIFFE
     * {@code WorkerSubject} (stamped, not logged in).  Looked up reflectively so
     * this compiles against the vanilla build JDK where the method is absent.
     */
    private static final java.lang.reflect.Method PROCESS_WORKER = findProcessWorker();

    private static java.lang.reflect.Method findProcessWorker() {
        try {
            return Subject.class.getMethod("processWorker");
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    /**
     * Returns the ambient SPIFFE {@code WorkerSubject} fetched fresh from
     * {@code Subject.processWorker()} (it rotates -- no holder, no caching), or
     * null on the vanilla build JDK or when no SPIFFE workload identity exists.
     * For connection credentials only; authorization uses the principal stamped
     * into the ProtectionDomain, not this Subject.
     */
    static Subject spiffeWorkerSubject() {
        if (PROCESS_WORKER == null) return null;
        try {
            return (Subject) PROCESS_WORKER.invoke(new Subject());
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * The DirtyChai {@code javax.security.auth.WorkerSubject} class, or null on
     * the vanilla build JDK where it is absent.  Resolved reflectively so this
     * compiles against vanilla.
     */
    private static final Class<?> WORKER_SUBJECT = findWorkerSubject();

    private static Class<?> findWorkerSubject() {
        try {
            return Class.forName("javax.security.auth.WorkerSubject");
        } catch (ClassNotFoundException e) {
            return null;
        }
    }

    /**
     * Returns true if the subject is the ambient SPIFFE {@code WorkerSubject}.
     * A {@code WorkerSubject} must never be passed to {@code Subject.callAs}/
     * {@code doAs} (it throws) nor captured by {@code Subject.current()}; its
     * principals are instead carried in the {@code AccessControlContext}
     * transmitted via JERI (stamped into the ProtectionDomains) and used for
     * {@code AuthenticationPermission} checks directly.
     */
    static boolean isWorkerSubject(Subject s) {
        return WORKER_SUBJECT != null && WORKER_SUBJECT.isInstance(s);
    }

    /* -- SPIFFE identity helpers -- */

    /**
     * The SPIFFE ID URI scheme prefix.  A SPIFFE identity is any
     * {@link Principal} whose {@link Principal#getName() name} is a
     * {@code spiffe://} URI.
     */
    static final String SPIFFE_SCHEME = "spiffe://";

    /**
     * Returns {@code true} if the principal is a SPIFFE identity -- i.e. a
     * {@link Principal} whose {@code getName()} is a {@code spiffe://} URI.
     *
     * <p>This deliberately avoids referencing any particular
     * {@code SpiffePrincipal} class: the constraint principal is downloaded
     * from a {@code -dl} codebase (so referencing it would create a
     * compile/version-skew dependency), and the authenticated peer identity
     * may be a different {@code SpiffePrincipal} implementation altogether
     * (for example the platform's read-only {@code RemoteSubject} principal).
     * Matching is therefore by the canonical {@code spiffe://} URI carried in
     * {@code getName()}, not by class identity.
     */
    static boolean isSpiffePrincipal(Principal p) {
        if (p == null) return false;
        String name = p.getName();
        return name != null && name.startsWith(SPIFFE_SCHEME);
    }

    /**
     * Extracts the {@code spiffe://} URI Subject Alternative Names from the
     * given certificate and returns them as canonical (RFC 3986 normalized)
     * URI strings.
     *
     * <p>The strings are normalized through {@link Uri} -- the same RFC 3986
     * implementation the SPIFFE {@code SpiffePrincipal} normalizes through --
     * so a canonical SAN URI compares equal to a {@code SpiffePrincipal}'s
     * canonical {@link Principal#getName()}.  Malformed or unparseable SANs
     * are silently skipped (treated as no SPIFFE identity), matching the
     * fail-closed behaviour of the surrounding certificate checks.
     *
     * @param cert the certificate to inspect; must be non-null
     * @return the set of canonical {@code spiffe://} SAN URIs; empty if none
     */
    static Set<String> spiffeSanUris(X509Certificate cert) {
        Set<String> result = new HashSet<String>();
        Collection<List<?>> sans;
        try {
            sans = cert.getSubjectAlternativeNames();
        } catch (CertificateParsingException e) {
            return result;
        }
        if (sans == null) return result;
        for (List<?> san : sans) {
            // SAN type 6 == uniformResourceIdentifier
            if (san.size() >= 2 && Integer.valueOf(6).equals(san.get(0))) {
                Object value = san.get(1);
                if (value instanceof String
                        && ((String) value).startsWith(SPIFFE_SCHEME)) {
                    try {
                        result.add(new Uri((String) value).toString());
                    } catch (URISyntaxException e) {
                        // Skip malformed SPIFFE URI.
                    }
                }
            }
        }
        return result;
    }

    /**
     * Returns {@code true} if any of the permitted principals is a SPIFFE
     * identity whose canonical {@code getName()} matches one of the
     * certificate's canonical {@code spiffe://} SAN URIs.
     *
     * @param permitted the permitted principals (may be null/empty)
     * @param cert      the certificate whose URI SANs are matched
     */
    static boolean permittedViaSpiffeSan(Set permitted, X509Certificate cert) {
        if (permitted == null || permitted.isEmpty()) return false;
        Set<String> sanUris = spiffeSanUris(cert);
        if (sanUris.isEmpty()) return false;
        for (Object o : permitted) {
            if (o instanceof Principal
                    && sanUris.contains(((Principal) o).getName())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns {@code true} if the subject contains a SPIFFE identity -- any
     * {@link Principal} whose {@code getName()} is a {@code spiffe://} URI.
     * Replaces {@code subject.getPrincipals(SpiffePrincipal.class)} so no
     * particular {@code SpiffePrincipal} class is referenced.
     */
    static boolean hasSpiffePrincipal(Subject subject) {
        if (subject == null) return false;
        Set<Principal> principals = subject.getPrincipals();
        synchronized (principals) {
            for (Principal p : principals) {
                if (isSpiffePrincipal(p)) return true;
            }
        }
        return false;
    }

    /**
     * The downloadable SPIFFE constraint/identity principal class,
     * {@code au.net.zeus.jgdms.spiffe.SpiffePrincipal} (in a {@code -dl}
     * module).  Referenced by name only -- the SSL transport must not
     * compile-depend on a downloadable class (it would create a version-skew
     * {@link ClassNotFoundException} on earlier peers and a dependency
     * inversion).
     */
    private static final String SPIFFE_PRINCIPAL_CLASS =
        "au.net.zeus.jgdms.spiffe.SpiffePrincipal";

    /**
     * The {@code SpiffePrincipal(String)} constructor, resolved reflectively by
     * name via the system class loader (mirroring
     * {@code BasicInvocationDispatcher.PRINCIPAL_CTORS}, so the instance is the
     * same class the dispatcher reconstructs for constraints), or null if the
     * {@code -dl} class is not on the classpath.
     */
    private static final java.lang.reflect.Constructor<?> SPIFFE_PRINCIPAL_CTOR =
        findSpiffePrincipalCtor();

    private static java.lang.reflect.Constructor<?> findSpiffePrincipalCtor() {
        try {
            Class<?> c = Class.forName(SPIFFE_PRINCIPAL_CLASS, false,
                                       ClassLoader.getSystemClassLoader());
            return c.getConstructor(String.class);
        } catch (ClassNotFoundException | NoSuchMethodException e) {
            return null;
        }
    }

    /**
     * Returns SPIFFE {@link Principal}s for the certificate's {@code spiffe://}
     * URI SANs, as instances of the downloadable {@code SpiffePrincipal} class
     * (resolved by name).
     *
     * <p>Unlike matching -- which is by canonical {@link Principal#getName()}
     * (see {@link #permittedViaSpiffeSan}) -- populating a local {@code Subject}
     * whose principals are evaluated by the security policy requires the actual
     * {@code SpiffePrincipal} class, because policy {@code PrincipalGrant}
     * matching keys on the principal's runtime class name (and {@code equals}).
     * A surrogate class would not match a policy grant naming the SPIFFE class.
     *
     * <p>Returns an empty collection if the {@code -dl} class is unavailable
     * (graceful degradation to X500-only identity) or the certificate's SANs
     * are malformed.
     *
     * @param cert the certificate to inspect; must be non-null
     */
    static Collection<Principal> spiffePrincipalsFromCertificate(X509Certificate cert) {
        if (SPIFFE_PRINCIPAL_CTOR == null) return Collections.emptyList();
        List<Principal> result = new ArrayList<Principal>();
        for (String uri : spiffeSanUris(cert)) {
            try {
                result.add((Principal) SPIFFE_PRINCIPAL_CTOR.newInstance(uri));
            } catch (ReflectiveOperationException e) {
                // Skip a URI the SpiffePrincipal constructor rejects.
            }
        }
        return result;
    }

    /**
     * The names of JSSE key exchange algorithms used for anonymous
     * communication.
     * 
     * Since anonymous clients risk MITM attacks, we need to look at
     * supporting Secure Remote Passwords, when it isn't practical to use
     * client certificates.  Also devices used for IOT, that are provided
     * with a key by the manufacture, mays need pre shared key support.
     * 
     * It is not known at this stage whether this functionality will be
     * provided in a separate Endpoint implementation.
     */
    private static final String[] ANONYMOUS_KEY_EXCHANGE_ALGORITHMS = {
        //These are not safe from mitm attack, but are here for constraint 
        // functionality purposes, all are disabled in Java 8.
	"ECDH_anon", 
	"DH_anon",
        "DH_anon_EXPORT"
    };
    
    private static final String[] EPHEMERAL_KEY_EXCHANGE_ALGORITHMS = {
        "ECDHE_RSA", //Only ephemeral DH safe from mitm attack.
	"DHE_RSA", //Only ephemeral DH safe from mitm attack.
        "DHE_DSS", //Only ephemeral DH safe from mitm attack.
        "ECDHE_ECDSA", //Only ephemeral DH safe from mitm attack.
        "" // Separately negotiated by TLSv1.3
//	"ECDHE_PSK", // Pre Shared Key
//	"DHE_PSK" // Pre Shared Key
    };

    /** The names of JSSE key exchange algorithms that use RSA keys. */
    private static final String[] RSA_KEY_EXCHANGE_ALGORITHMS = {
	"ECDHE_RSA", //Only ephemeral DH safe from mitm attack.
	"DHE_RSA", //Only ephemeral DH safe from mitm attack.
	"RSA",
//	"SRP_SHA_RSA" //RFC 5054 Secure Remote Password
    };

    /** The names of JSSE key exchange algorithms that use DSA keys. */
    private static final String[] DSA_KEY_EXCHANGE_ALGORITHMS = {
	"DHE_DSS", //Only ephemeral DH safe from mitm attack.
//	"SRP_SHA_DSS" //RFC 5054 Secure Remote Password
    };

    /** The names of JSSE key exchange algorithms that use ECDSA keys. */
    private static final String[] ECDSA_KEY_EXCHANGE_ALGORITHMS = {
	"ECDHE_ECDSA" //Only ephemeral DH safe from mitm attack.
    };
    
    /** The names of JSSE key exchange algorithms that use EdDSA keys. */
    private static final String[] SEPARATELY_NEGOTIATED_KEY_EXCHANGE_ALGORITHMS = {
	"" //TLSv1.3.
    };
    
    /**
     * The names of all the JSSE key exchange algorithms supported by this
     * provider.
     */
    private static final String[] SUPPORTED_KEY_EXCHANGE_ALGORITHMS = {
        "", // TLSv1.3
	"ECDHE_ECDSA",
	"DHE_DSS",
	"ECDHE_RSA",
	"DHE_RSA",
	"RSA",
//	"ECDH_anon",
//	"DH_anon",
//	"ECDHE_PSK", // Pre Shared Key
//	"DHE_PSK", // Pre Shared Key
//	"SRP_SHA_RSA", //RFC 5054 Secure Remote Password
//	"SRP_SHA_DSS" //RFC 5054 Secure Remote Password
    };	

    /**
     * The name of the JSSE message integrity code algorithm that does not
     * insure integrity.
     */
    private static final String NO_INTEGRITY_MIC_ALGORITHM = "NULL";

    /** The name of the JSSE cipher algorithm that provides no encryption */
    private static final String NO_ENCRYPTION_CIPHER_ALGORITHM = "NULL";

    /**
     * The names of cipher algorithms that do strong encryption.
     *
     * AES_128_CCM_8 is not one of them: its authentication tag is cut to 64
     * bits, and the IANA TLS cipher suite registry marks the CCM_8 suites
     * "Recommended: N".  It stays a supported cipher, classed weak, so it
     * is acceptable only where a requirement names
     * ConfidentialityStrength.WEAK.
     */
    private static final String[] STRONG_ENCRYPTION_CIPHERS = {
	"AES_256_GCM",
	"AES_128_GCM",
        "CHACHA20_POLY1305",
        "AES_128_CCM",
    };

    /**
     * The cipher algorithms with a 256-bit key, which keep their margin against
     * a quantum search for the key.  An allow-list of names, not a test for
     * "256" in the name, so that a suite this provider has not classified is
     * not counted.  Used only for TLS 1.3 suites, which are
     * TLS_AES_256_GCM_SHA384 (0x1302) and TLS_CHACHA20_POLY1305_SHA256
     * (0x1303) in the IANA TLS cipher suite registry.
     */
    private static final String[] QUANTUM_SAFE_CIPHER_ALGORITHMS = {
	"AES_256_GCM",
	"CHACHA20_POLY1305",
    };

    /**
     * The named groups whose key exchange is quantum safe, in the JSSE
     * spelling: X25519MLKEM768 (0x11EC in the IANA TLS supported groups
     * registry), the hybrid of X25519 and ML-KEM-768.  Only this one: on the
     * DirtyChai JDK 27-internal (measured 2026-12-07)
     * SSLParameters.setNamedGroups accepts SecP256r1MLKEM768 and
     * SecP384r1MLKEM1024, but neither is among the groups the provider
     * reports as supported and no handshake was made with them, so they are
     * not listed.  It is also the one hybrid group enabled by default in
     * both rustls 0.23.48 (aws-lc-rs provider) and the Haskell tls package
     * 2.6.5, by their documentation as read on 2026-12-07.
     * To admit another group, add it here and in the documents that name
     * this one: the javadoc of QuantumSafeConfidentiality and of the four
     * endpoint classes, and package.html.
     */
    static final String[] QUANTUM_SAFE_NAMED_GROUPS = { "X25519MLKEM768" };

    /** The names of all cipher algorithms supported by this provider. */
    private static final String[] SUPPORTED_ENCRYPTION_CIPHERS = {
	"AES_256_CBC",
	"AES_128_CBC",
	"AES_256_GCM",
	"AES_128_GCM",
        "CHACHA20_POLY1305",
        "AES_128_CCM",
        "AES_128_CCM_8",
	"RC4_128",
	"3DES_EDE_CBC"
    };

    /** Client logger */
    static final Logger CLIENT_LOGGER =
	Logger.getLogger("net.jini.jeri.ssl.client");

    /** Server logger */
    static final Logger SERVER_LOGGER =
	Logger.getLogger("net.jini.jeri.ssl.server");

    /** Initialization logger */
    static final Logger INIT_LOGGER =
	Logger.getLogger("net.jini.jeri.ssl.init");

    /**
     * Returned by getPermittedKeyAlgorithms when any key algorithm is
     * permitted.
     */
    static final int ANY_KEY_ALGORITHM = 0xffffffff;

    /**
     * Or'ed into the value returned by getPermittedKeyAlgorithms when DSA keys
     * are permitted.
     */
    static final int DSA_KEY_ALGORITHM = 1;

    /**
     * Or'ed into the value returned by getPermittedKeyAlgorithms when RSA keys
     * are permitted.
     */
    static final int RSA_KEY_ALGORITHM = 1 << 1;
    
    /**
     * Or'ed into the value returned by getPermittedKeyAlgorithms when ECDSA keys
     * are permitted.
     */
    static final int ECDSA_KEY_ALGORITHM = 1 << 2;
    
    /**
     *
     * Or'ed into the value returned by getPermittedKeyAlgorithms when TLSv1.3 
     * is used.
     */
     static final int SEPARATELY_NEGOTIATED_KEY_ALGORITHM = 1 << 3;

    /** Stores SSL contexts and auth managers. */
    private static final WeakSoftTable SSL_CONTEXT_MAP = new WeakSoftTable();

    /**
     * The cipher suites supported by the JSSE implementation, or null if not
     * set yet.
     */
    private static String[] supportedCipherSuitesInternal = null;

    /**
     * The cipher suites specified by the user, or null if not specified.  The
     * field is not final to aid testing.
     */
    private static String[] requestedCipherSuites;
    static {
	String value = (String) AccessController.doPrivileged(
	    new GetPropertyAction("org.apache.river.jeri.ssl.cipherSuites"));
	if (value == null) {
	    requestedCipherSuites = null;
	} else {
	    StringTokenizer tokens = new StringTokenizer(value, ",");
	    final int count = tokens.countTokens();
	    requestedCipherSuites = new String[count];
	    for (int i = 0; i < count; i++) {
		requestedCipherSuites[i] = tokens.nextToken();
	    }
	}
    }

    /** An X.509 certificate factory for creating CertPaths. */
    private static CertificateFactory certFactory;

    /**
     * Represents a principal whose name is not known.  Used, for example, to
     * represent the server principal when the server subject is not available.
     */
    static final Principal UNKNOWN_PRINCIPAL = new Principal() {
        @Override
	public String toString() { return "UNKNOWN_PRINCIPAL"; }
        @Override
	public String getName() { return toString(); }
    };

    /** Constraints that require Integrity.YES. */
    static final InvocationConstraints INTEGRITY_REQUIRED =
	new InvocationConstraints(Integrity.YES, null);

    /** Constraints that prefer Integrity.YES. */
    static final InvocationConstraints INTEGRITY_PREFERRED =
	new InvocationConstraints(null, Integrity.YES);

    /** The secure socket protocol used with JSSE. */
    private static final String SSL_PROTOCOL = (String) AccessController.doPrivileged(
	new GetPropertyAction("org.apache.river.jeri.ssl.sslProtocol", "TLSv1.3"));
    
    /** The providers and algorithms to use */
    private static final String JCE_PROVIDER = (String) AccessController.doPrivileged(
	new GetPropertyAction("org.apache.river.jeri.ssl.jceProvider", null));
    
    protected static final String JSSE_PROVIDER = (String) AccessController.doPrivileged(
	new GetPropertyAction("org.apache.river.jeri.ssl.jsseProvider", null));
    
    protected static final String CERT_TYPE = (String) AccessController.doPrivileged(
	new GetPropertyAction("org.apache.river.jeri.ssl.certificateType", "X.509"));
    
    private static final String RAN_ALG = (String) AccessController.doPrivileged(
	new GetPropertyAction("org.apache.river.jeri.ssl.secureRandomAlgorithm", null));

    /** Permission needed to access the current subject. */
    static final AuthPermission GET_SUBJECT_PERMISSION =
	new AuthPermission("getSubject");

    /* -- Methods -- */

    /* -- getSupportedCipherSuites -- */

    /**
     * Returns all the cipher suites supported by
     * this provider.
     */
    static String[] getSupportedCipherSuites() {
	synchronized (SSL_CONTEXT_MAP) {
	    if (supportedCipherSuitesInternal == null) {
		SSLContextInfo info = getServerSSLContextInfo(null, null);
		SSLSocketFactory factory = info.sslContext.getSocketFactory();
		supportedCipherSuitesInternal =
		    getSupportedCipherSuites(factory);
	    }
	    return supportedCipherSuitesInternal;
	}
    }

    /**
     * Returns all the cipher suites supported by the socket factory and this
     * provider.  Uses the requested cipher suites, if any.
     */
    private static String[] getSupportedCipherSuites(
	SSLSocketFactory factory)
    {
	String[] suites;
	if (requestedCipherSuites == null) {
	    suites = factory.getSupportedCipherSuites();
	} else if (requestedCipherSuites.length == 0) {
	    INIT_LOGGER.log(Level.WARNING,
			   "Problem with requested cipher suites: " +
			   "No suites specified -- " +
			   "using default suites");
	    suites = factory.getSupportedCipherSuites();
	} else {
	    /*
	     * Set the enabled suites on a socket to make sure they are
	     * supported by JSSE.
	     */
	    try {
		SSLSocket socket = (SSLSocket) factory.createSocket();
		socket.setEnabledCipherSuites(requestedCipherSuites);
		suites = requestedCipherSuites;
	    } catch (Exception e) {
		INIT_LOGGER.log(Level.WARNING,
			       "Problem with requested cipher suites -- " +
			       "using default suites",
			       e);
		suites = factory.getSupportedCipherSuites();
	    }
	}
	boolean requested = suites == requestedCipherSuites;
	suites = getSupportedCipherSuites(suites);
	if (requested && suites.length == 0) {
	    /*
	     * JSSE took the names, so there was no fall back to the default
	     * suites, yet none is a suite this provider supports.  Nothing is
	     * enabled and no constraints can be met, which is the safe
	     * outcome, but it must not be a silent one.
	     */
	    INIT_LOGGER.log(Level.WARNING,
			   "Problem with requested cipher suites: " +
			   "none is a supported TLS 1.3 suite -- " +
			   "no suites are enabled");
	}
	return suites;
    }

    /**
     * Filters out unsupported suites, modifying the argument and maintaining
     * the original order.
     */
    private static String[] getSupportedCipherSuites(String[] suites) {
	int max = suites.length;
	for (int i = suites.length; --i >= 0; ) {
	    if (!supportedCipherSuite(suites[i])) {
		if (i < max - 1) {
		    System.arraycopy(suites, i + 1, suites, i, max - i - 1);
		}
		max--;
	    }
	}
	if (max == suites.length) {
	    return suites;
	} else {
	    String[] copy = new String[max];
	    System.arraycopy(suites, 0, copy, 0, max);
	    return copy;
	}
    }

    /* -- principal constraints methods -- */

    /**
     * Returns all client principals referred to by the constraints or null if
     * no client principal constraints are specified.  Returns a new set if the
     * result is non-null.
     */
    static Set getClientPrincipals(InvocationConstraints constraints) {
	return getPrincipals(constraints, true);
    }

    /**
     * Returns all client principals referred to by the constraints or null if
     * no client principal constraints are specified.  Returns a new set if the
     * result is non-null.
     */
    static Set getClientPrincipals(Set constraints) {
	return getPrincipals(constraints, true);
    }

    /**
     * Returns all server principals referred to by the constraints or null if
     * no server principal constraints are specified.  Returns a new set if the
     * result is non-null.
     */
    static Set getServerPrincipals(InvocationConstraints constraints) {
	return getPrincipals(constraints, false);
    }

    /** Implements getClientPrincipals or getServerPrincipals. */
    private static Set getPrincipals(InvocationConstraints constraints,
				     boolean client)
    {
	Set requirements = getPrincipals(constraints.requirements(), client);
	Set preferences = getPrincipals(constraints.preferences(), client);
	if (requirements == null) {
	    return preferences;
	} else if (preferences == null) {
	    return requirements;
	} else {
	    requirements.addAll(preferences);
	    return requirements;
	}
    }

    /**
     * Returns the client or server principals referred to by a set of
     * constraints.
     */
    private static Set getPrincipals(Set constraints, boolean client) {
	Set result = null;
	for (Iterator i = constraints.iterator(); i.hasNext(); ) {
	    Set eltResult =
		getPrincipals((InvocationConstraint) i.next(), client);
	    if (eltResult != null) {
		if (result == null) {
		    result = new HashSet();
		}
		result.addAll(eltResult);
	    }
	}
	return result;
    }

    /**
     * Returns the principals specified by a ClientMinPrincipal,
     * ClientMaxPrincipal, ServerMinPrincipal constraint, or an alternatives
     * of one of those types.
     */
    private static Set getPrincipals(InvocationConstraint constraint,
				     boolean client)
    {
	Set principals;
	if (constraint instanceof ConstraintAlternatives) {
	    Set alts = ((ConstraintAlternatives) constraint).elements();
	    return getPrincipals(alts, client);
	} else if (constraint instanceof ServerMinPrincipal) {
	    if (client) {
		return null;
	    }
	    principals = ((ServerMinPrincipal) constraint).elements();
	} else if (!client) {
	    return null;
	} else if (constraint instanceof ClientMinPrincipal) {
	    principals = ((ClientMinPrincipal) constraint).elements();
	} else if (constraint instanceof ClientMaxPrincipal) {
	    principals = ((ClientMaxPrincipal) constraint).elements();
	} else {
	    return null;
	}
	Set result = new HashSet(principals.size());
	for (Iterator i = principals.iterator(); i.hasNext(); ) {
	    Object elt = i.next();
	    if (elt instanceof X500Principal
		    || (elt instanceof Principal && isSpiffePrincipal((Principal) elt)))
	    {
		result.add(elt);
	    }
	}
	return result;
    }

    /* -- get*SSLContextInfo -- */

    /** Used to pass an SSLContext and AuthManager pair. */
    static class SSLContextInfo {
	final SSLContext sslContext;
	final AuthManager authManager;

	SSLContextInfo(SSLContext sslContext, AuthManager authManager) {
	    this.sslContext = sslContext;
	    this.authManager = authManager;
	}
    }

    /**
     * WeakKey for looking up a server SSLContext.  Stores a weak reference to
     * the subject, plus the permitted principals.
     */
    private static class ServerKey extends WeakSoftTable.WeakKey {
	final Set permittedLocalPrincipals;

	/** Creates a key for the specified subject and local principals */
	ServerKey(Subject subject, Set permittedLocalPrincipals) {
	    super(subject);
	    this.permittedLocalPrincipals = permittedLocalPrincipals;
	}

	/** Copies the key to the queue */
	ServerKey(ServerKey serverKey, ReferenceQueue queue) {
	    super(serverKey, queue);
	    permittedLocalPrincipals = serverKey.permittedLocalPrincipals;
	}

        @Override
	public WeakSoftTable.RemovableReference copy(ReferenceQueue queue) {
	    return new ServerKey(this, queue);
	}

        @Override
	public int hashCode() {
	    return super.hashCode()
		^ (permittedLocalPrincipals == null ? 1
		   : permittedLocalPrincipals.hashCode());
	}

        @Override
	public boolean equals(Object other) {
	    return super.equals(other)
		&& safeEquals(permittedLocalPrincipals,
			      ((ServerKey) other).permittedLocalPrincipals);
	}
    }

    /**
     * WeakKey for looking up a client SSLContext.  Stores a weak reference to
     * the subject, plus the permitted client and server principals, the
     * endpoint, and whether client authentication is required.
     * <p>
     * Whether QuantumSafeConfidentiality is required is deliberately not in
     * the key: the SSLContext holds no named groups, SslConnection restricts
     * them on each engine or socket before its handshake, so one context
     * serves both kinds of connection.  They then share its session cache, and
     * a connection restricted to quantum safe groups may resume a session that
     * was made without the restriction.  That is safe on SunJSSE, the one
     * provider the constraint is claimed on (quantumSafeJsseProvider),
     * because it resumes
     * TLS 1.3 sessions with psk_dhe_ke only (read in
     * java.base/sun/security/ssl/PskKeyExchangeModesExtension.java of the
     * DirtyChai JDK 27-internal, 2026-12-07, not shown by a handshake), which
     * runs a fresh key exchange under the restricted groups.
     */
    private final static class ClientKey extends ServerKey {
	final Set permittedRemotePrincipals;
	final Endpoint endpoint;
	final boolean clientAuthRequired;
	final String[] cipherSuites;

	/** Creates a key for the specified client call context. */
	ClientKey(CallContext callContext) {
	    super(callContext.clientSubject, callContext.clientPrincipals);
	    permittedRemotePrincipals = callContext.serverPrincipals;
	    endpoint = callContext.endpoint;
	    clientAuthRequired = callContext.clientAuthRequired;
	    cipherSuites = callContext.cipherSuites;
	    assert cipherSuites != null
		&& cipherSuites.length > 0
		&& cipherSuites[0] != null;
	}

	/** Copies the key to the queue. */
	private ClientKey(ClientKey clientKey, ReferenceQueue queue) {
	    super(clientKey, queue);
	    permittedRemotePrincipals = clientKey.permittedRemotePrincipals;
	    endpoint = clientKey.endpoint;
	    clientAuthRequired = clientKey.clientAuthRequired;
	    cipherSuites = clientKey.cipherSuites;
	}

        @Override
	public WeakSoftTable.RemovableReference copy(ReferenceQueue queue) {
	    return new ClientKey(this, queue);
	}

        @Override
	public int hashCode() {
	    return super.hashCode()
		^ (permittedRemotePrincipals == null ? 2
		   : permittedRemotePrincipals.hashCode())
		^ endpoint.hashCode()
		^ (clientAuthRequired ? 4 : 0)
		^ cipherSuites[0].hashCode();
	}

        @Override
	public boolean equals(Object other) {
	    if (!super.equals(other)) {
		return false;
	    }
	    ClientKey clientKey = (ClientKey) other;
	    return safeEquals(permittedRemotePrincipals,
			      clientKey.permittedRemotePrincipals)
		&& endpoint.equals(clientKey.endpoint)
		&& clientAuthRequired == clientKey.clientAuthRequired
		&& Arrays.equals(cipherSuites, clientKey.cipherSuites);
	}
    }

    /**
     * Used to store a soft reference to a SSLContext and the associated
     * AuthManager in the SSL context map.
     */
    private final static class Value extends WeakSoftTable.SoftValue {
	final AuthManager authManager;

	/**
	 * Creates a value for the associated key containing the specified SSL
	 * context and auth manager.
	 */
	Value(ServerKey key, SSLContext sslContext, AuthManager authManager) {
	    super(key, sslContext);
	    this.authManager = authManager;
	}

	/** Copies the value to the queue. */
	private Value(Value value, ReferenceQueue queue) {
	    super(value, queue);
	    this.authManager = value.authManager;
	}

        @Override
	public WeakSoftTable.RemovableReference copy(ReferenceQueue queue) {
	    return new Value(this, queue);
	}

	/** Returns the SSL context. */
	SSLContext getSSLContext() {
	    return (SSLContext) get();
	}
    }

    /**
     * Returns the SSLContext and ClientAuthManager to use for creating client
     * socket factories.  Each client connection has exclusive access to an
     * SSLContext while the opening an SSL connection and should return the
     * SSLContextInfo by calling releaseClientSSLContextInfo when the
     * connection handshake is done, unless the handshake fails.
     *
     * @param callContext the client call context
     * @return an SSLContextInfo containing an SSLContext and ClientAuthManager
     *	       to use for a connection described by the argument
     * @throws RuntimeException if an error occurs during initialization of
     *	       JSSE
     */
    static SSLContextInfo getClientSSLContextInfo(CallContext callContext) {
	ClientKey key = new ClientKey(callContext);
	synchronized (SSL_CONTEXT_MAP) {
	    for (int i = 0; true; i++) {
		Value value = (Value) SSL_CONTEXT_MAP.get(key, i);
		if (value == null) {
		    break;
		}
		SSLContext sslContext = value.getSSLContext();
		if (sslContext != null) {
		    ClientAuthManager authManager =
			(ClientAuthManager) value.authManager;
		    try {
			authManager.checkAuthentication();
		    } catch (SecurityException e) {
			continue;
		    } catch (UnsupportedConstraintException e) {
			continue;
		    }
		    SSL_CONTEXT_MAP.remove(key, i);
		    if (CLIENT_LOGGER.isLoggable(Level.FINEST)) {
			CLIENT_LOGGER.log(
			    Level.FINEST,
			    "get client SSL context for {0}\n" +
			    "returns existing {1}",
			    new Object[] { callContext, sslContext });
		    }
		    return new SSLContextInfo(sslContext, authManager);
		}
	    }
	}
	/* Create a new SSL context */
	SSLContext sslContext;
	try {
	    if (JSSE_PROVIDER != null){
		sslContext = SSLContext.getInstance(SSL_PROTOCOL,JSSE_PROVIDER);
	    } else {
		sslContext = SSLContext.getInstance(SSL_PROTOCOL);
	    }
	} catch (NoSuchAlgorithmException e) {
	    throw initializationError(e, "finding SSL context");
	} catch (NoSuchProviderException e) {
	    throw initializationError(e, "finding SSL context");
	}

	ClientAuthManager authManager;
	try {
	    authManager = new ClientAuthManager(
		callContext.clientSubject,
		callContext.clientPrincipals,
		callContext.serverPrincipals
	    );
	} 
	catch (NoSuchAlgorithmException e) {
	    throw initializationError(e, "creating key or trust manager");
	} 
	catch (NoSuchProviderException e) {
	    throw initializationError(e, "creating key manager");
	} 
	
	/* Initialize SSL context */
	try {
	    SecureRandom random = null;
	    if (RAN_ALG != null){
		if ( JCE_PROVIDER != null){
		    random = SecureRandom.getInstance(RAN_ALG, JCE_PROVIDER);
		} else {
		    random = SecureRandom.getInstance(RAN_ALG);
		}
	    }
	    sslContext.init(
		    new KeyManager[]  { authManager },
		    new TrustManager[] { authManager },
		    random
	    );
	} 
	catch (KeyManagementException e) {
	    throw initializationError(e, "initializing SSL context");
	} 
	catch (NoSuchAlgorithmException e) {
	    throw initializationError(e, "initializing SSL context");
	} 
	catch (NoSuchProviderException e) {
	    throw initializationError(e, "initializing SSL context");
	}

	if (CLIENT_LOGGER.isLoggable(Level.FINEST)) {
	    CLIENT_LOGGER.log(Level.FINEST,
			     "get client SSL context for {0}\nreturns new {1}",
			     new Object[] { callContext, sslContext });
	}
	return new SSLContextInfo(sslContext, authManager);
    }

    /**
     * Returns the SSLContext and ServerAuthManager to use for creating server
     * socket factories.  Server connections with the same subject and
     * principals share the same SSLContext.
     *
     * @param serverSubject the subject, or null
     * @param serverPrincipals the permitted principals, or null
     * @return an SSLContextInfo containing an SSLContext and ServerAuthManager
     *	       to use for a connection described by the arguments
     * @throws RuntimeException if an error occurs during initialization of
     *	       JSSE
     */
    static SSLContextInfo getServerSSLContextInfo(Subject serverSubject,
						  Set serverPrincipals)
    {
	ServerKey key = new ServerKey(serverSubject, serverPrincipals);
	synchronized (SSL_CONTEXT_MAP) {
	    Value value = (Value) SSL_CONTEXT_MAP.get(key, 0);
	    if (value != null) {
		SSLContext sslContext = value.getSSLContext();
		if (sslContext != null) {
		    if (SERVER_LOGGER.isLoggable(Level.FINEST)) {
			SERVER_LOGGER.log(
			    Level.FINEST,
			    "get server SSL context for {0}\n" +
			    "and principals {1}\nreturns existing {2}",
			    new Object[] { subjectString(serverSubject),
					   serverPrincipals, sslContext });
		    }
		    return new SSLContextInfo(sslContext, value.authManager);
		}
	    }

	    SSLContext sslContext;
	    try {
		if (JSSE_PROVIDER != null){
		    sslContext = SSLContext.getInstance(SSL_PROTOCOL,JSSE_PROVIDER);
		} else {
		    sslContext = SSLContext.getInstance(SSL_PROTOCOL);
		}
	    } 
	    catch (NoSuchAlgorithmException e) {
		throw initializationError(e, "finding SSL context");
	    } 
	    catch (NoSuchProviderException e) {
		throw initializationError(e, "finding SSL context");
	    }

	    ServerAuthManager authManager;
	    try {
		authManager = new ServerAuthManager(
		    serverSubject, serverPrincipals,
		    sslContext.getServerSessionContext());
	    } 
	    catch (NoSuchAlgorithmException e) {
		throw initializationError(e, "creating key or trust manager");
	    } 
	    catch (NoSuchProviderException e) {
		throw initializationError(e, "creating key manager");
	    } 
	    
	    /* Initialize SSL context */
	    try {
		SecureRandom random = null;
		if (RAN_ALG != null){
		    if ( JCE_PROVIDER != null){
			random = SecureRandom.getInstance(RAN_ALG, JCE_PROVIDER);
		    } else {
			random = SecureRandom.getInstance(RAN_ALG);
		    }
		}
		sslContext.init(
			new KeyManager[]  { authManager },
			new TrustManager[] { authManager },
			random
		);
	    } 
	    catch (KeyManagementException e) {
		throw initializationError(e, "initializing SSL context");
	    } 
	    catch (NoSuchAlgorithmException e) {
		throw initializationError(e, "initializing SSL context");
	    } 
	    catch (NoSuchProviderException e) {
		throw initializationError(e, "initializing SSL context");
	    }

	    SSL_CONTEXT_MAP.add(key, new Value(key, sslContext, authManager));

	    if (SERVER_LOGGER.isLoggable(Level.FINEST)) {
		SERVER_LOGGER.log(
		    Level.FINEST,
		    "get server SSL context for {0}\nand principals {1}\n" +
		    "returns new {2}",
		    new Object[] { subjectString(serverSubject),
				   serverPrincipals, sslContext });
	    }
	    return new SSLContextInfo(sslContext, authManager);
	}
    }

    /**
     * Returns the client's SSLContext and ClientAuthManager to the
     * SSLContextMap for use by another connection.
     */
    static void releaseClientSSLContextInfo(CallContext callContext,
					    SSLContext sslContext,
					    ClientAuthManager authManager)
    {
	ClientKey key = new ClientKey(callContext);
	synchronized (SSL_CONTEXT_MAP) {
	    SSL_CONTEXT_MAP.add(key, new Value(key, sslContext, authManager));
	}
    }

    /**
     * Returns a <code>RuntimeException</code> for a problem initializing JSSE.
     *
     * @param error an <code>Exception</code> that describes the problem
     * @param contextString describes where the problem occurred
     * @return a <code>RuntimeException</code> describing the problem
     */
    private static RuntimeException initializationError(Exception error,
							String contextString)
    {
	RuntimeException e = new RuntimeException(
	    "Error during initialization of SSL or HTTPS provider, " +
	    "while " + contextString + ": " + error.getMessage(),
	    error);
	INIT_LOGGER.log(Level.WARNING, "Initialization error", e);
	return e;
    }

    /**
     * Returns a CertificateFactory for generating a CertPath for X.509
     * certificates.
     */
    static CertificateFactory getCertFactory() {
	synchronized (SSL_CONTEXT_MAP) {
	    if (certFactory == null) {
		try {
		    certFactory = JCE_PROVIDER != null?
				  CertificateFactory.getInstance(CERT_TYPE, JCE_PROVIDER)
			    : CertificateFactory.getInstance("X.509");
		} catch (CertificateException e) {
		    throw initializationError(
			e, "getting certificate factory");
		}
		catch (NoSuchProviderException e) {
		     throw initializationError(
			e, "getting certificate factory");
		}
	    }
	    return certFactory;
	}
    }

    /* -- firstX509Cert -- */

    /**
     * Returns the first X509Certificate from a CertPath known to contain them.
     */
    static X509Certificate firstX509Cert(CertPath certPath) {
 	return (X509Certificate) certPath.getCertificates().get(0);
    }

    /* -- checkValidity -- */

    /**
     * Checks if the X.509 certificates in the CertPath are currently valid.
     * If issuers is non-null, insures the path contains one of the issuers.
     */
    static void checkValidity(CertPath x509CertPath, X500Principal[] issuers)
	throws CertificateException
    {
	boolean issuerOK = issuers == null;
	List certs = x509CertPath.getCertificates();
	for (int i = certs.size(); --i >= 0; ) {
	    X509Certificate cert = (X509Certificate) certs.get(i);
	    cert.checkValidity();
	    if (!issuerOK) {
		X500Principal certIssuer = cert.getIssuerX500Principal();
		for (int j = issuers.length; --j >= 0; ) {
		    if (certIssuer.equals(issuers[j])) {
			issuerOK = true;
			break;
		    }
		}
	    }
	}
	if (!issuerOK) {
	    throw new CertificateException(
		"No match for permitted issuers: " + toString(issuers) +
		"\nCertificate chain: " + x509CertPath);
	}
    }

    /* -- Cipher suite info -- */

    /** Determines if the cipher suite authenticates the server */
    static boolean doesServerAuthentication(String cipherSuite) {
	String alg = getKeyExchangeAlgorithm(cipherSuite);
	return position(alg, ANONYMOUS_KEY_EXCHANGE_ALGORITHMS) == -1;
    }

    /**
     * Determines if the cipher suite does encryption.  True only for a
     * cipher this provider knows to encrypt: answering "anything but NULL"
     * would take the hash of an integrity-only suite such as
     * TLS_SHA256_SHA256 (RFC 9150) for a cipher.
     */
    static boolean doesEncryption(String cipherSuite) {
	return position(getCipherAlgorithm(cipherSuite),
			SUPPORTED_ENCRYPTION_CIPHERS) != -1;
    }

    /** Determines if the cipher suite maintains integrity */
    static boolean maintainsIntegrity(String cipherSuite) {
	return !getMICAlgorithm(cipherSuite).equals(
	    NO_INTEGRITY_MIC_ALGORITHM);
    }

    /**
     * Returns the key exchange algorithm for the specified cipher suite. <p>
     *
     * The key exchange algorithm is found following the first underscore and
     * up to the first occurrence of "_WITH_".
     * 
     * If "_WITH_" is not found, returns an empty string, assuming TLSv1.3
     */
    static String getKeyExchangeAlgorithm(String cipherSuite) {
        int end = cipherSuite.indexOf("_WITH_");
        if (end > -1) {
            int start = cipherSuite.indexOf('_') + 1;
            if (end > start){
                return cipherSuite.substring(start, end);
            }
            return "NULL";
        } else {
            return ""; //TLSv1.3
        }   
    }

    /**
     * Returns the key algorithm for the specified cipher suite, one of "RSA",
     * "DSA", "ECDSA" or "NULL".  Throws an IllegalArgumentException if the algorithm
     * is not recognized. <p>
     *
     * The key algorithm is specified by the key exchange algorithm.
     */
    /**
     * Normalises a key algorithm name.  The JCA reports EC keys as {@code "EC"}
     * (e.g. {@code EC} SPIFFE SVIDs), but the SSL key-exchange machinery and
     * {@link #getKeyAlgorithm} name them {@code "ECDSA"}.  Mapping {@code "EC"}
     * to {@code "ECDSA"} lets EC certificates be recognised and selected.
     */
    static String normalizeKeyAlgorithm(String algorithm) {
        return "EC".equals(algorithm) ? "ECDSA" : algorithm;
    }

    static String getKeyAlgorithm(String cipherSuite) {
	String alg = getKeyExchangeAlgorithm(cipherSuite);
	if (position(alg, RSA_KEY_EXCHANGE_ALGORITHMS) != -1) {
	    return "RSA";
	} else if (position(alg, DSA_KEY_EXCHANGE_ALGORITHMS) != -1) {
	    return "DSA";
	} else if (position(alg, ECDSA_KEY_EXCHANGE_ALGORITHMS) != -1){
	    return "ECDSA";
	} else if (position(alg, SEPARATELY_NEGOTIATED_KEY_EXCHANGE_ALGORITHMS) != -1){
	    return ""; //EdDSA
	} else if (position(alg, ANONYMOUS_KEY_EXCHANGE_ALGORITHMS) != -1) {
	    return "NULL";
	} else {
	    throw new IllegalArgumentException(
		"Unrecognized key exchange algorithm: " + alg);
	}
    }    

    /**
     * Returns true if the algorithm is one of the permitted algorithms,
     * otherwise false.
     */
    static boolean permittedKeyAlgorithm(String keyAlgorithm,
					 int permittedKeyAlgorithms)
    {
	if (null != keyAlgorithm){ 
            // Don't permit any, as that subjects endpoints to mitm attacks on weaker
            // key excange protocols.
            //	if (permittedKeyAlgorithms == ANY_KEY_ALGORITHM) {
            //	    return true;
	    if ("DSA".equals(keyAlgorithm))
		return (permittedKeyAlgorithms & DSA_KEY_ALGORITHM) != 0;
	    if ("ECDSA".equals(keyAlgorithm))
		return (permittedKeyAlgorithms & ECDSA_KEY_ALGORITHM) != 0;
            if ("".equals(keyAlgorithm))
		return (permittedKeyAlgorithms & SEPARATELY_NEGOTIATED_KEY_ALGORITHM) != 0;
	    if ("RSA".equals(keyAlgorithm))
		return (permittedKeyAlgorithms & RSA_KEY_ALGORITHM) != 0;
        }
        return false;
    }

    /**
     * Returns the cipher algorithm for the specified cipher suite. <p>
     *
     * The cipher algorithm is found following the first occurrence of "_WITH_"
     * and up to the last underscore.
     * 
     * If "_WITH_" is not found returns entire string between first and last underscore, 
     * assuming TLSv1.3
     */
    static String getCipherAlgorithm(String cipherSuite) {
	int start = cipherSuite.indexOf("_WITH_") + 6;
	if (start >= 6) {
	    /*
	     * The TLS 1.2 CCM suites of RFC 6655 and RFC 7251 name no hash, so
	     * the cipher runs to the end of the name.  Cutting at the last
	     * underscore would read AES_128_CCM_8, with its 64 bit tag, as
	     * AES_128_CCM.
	     */
	    if (cipherSuite.endsWith("_CCM") || cipherSuite.endsWith("_CCM_8")) {
		return cipherSuite.substring(start);
	    }
	    int end = cipherSuite.lastIndexOf('_');
	    if (end > start) {
		return cipherSuite.substring(start, end);
	    } else {
                return NO_ENCRYPTION_CIPHER_ALGORITHM;
            }
	}
        // TLSv1.3:
        start = cipherSuite.indexOf("_") + 1;
        if (start >= 1) {
            int end = cipherSuite.lastIndexOf('_');
            if (end >= start) {
		return cipherSuite.substring(start, end);
	    }
        }
	return NO_ENCRYPTION_CIPHER_ALGORITHM;
    }

    /**
     * Returns true if the cipher algorithm for the specified cipher suite is
     * considered a strong cipher and the key exchange has perfect forward
     * secrecy (ephemeral), otherwise false.
     */
    static boolean hasStrongKeyCipherAlgorithms(String cipherSuite) {
	String cipher = getCipherAlgorithm(cipherSuite);
        String key = getKeyExchangeAlgorithm(cipherSuite);
        return ( position(key, EPHEMERAL_KEY_EXCHANGE_ALGORITHMS) != -1 &&
                 position(cipher, STRONG_ENCRYPTION_CIPHERS) != -1);
    }

    /**
     * Returns true if the suite is a TLS 1.3 suite whose cipher has a 256-bit
     * key, which is half of what QuantumSafeConfidentiality needs of a
     * connection (the other half is the key exchange group).
     */
    static boolean hasQuantumSafeCipher(String cipherSuite) {
	return cipherSuite != null
	    && isTls13CipherSuite(cipherSuite)
	    && position(getCipherAlgorithm(cipherSuite),
			QUANTUM_SAFE_CIPHER_ALGORITHMS) != -1;
    }

    /**
     * Returns true if the named group, in any case, is one whose key exchange
     * is quantum safe.  The case is ignored as {@code supportedNamedGroups}
     * of the server listener ignores it when it matches a configured name to
     * the spelling of JSSE.
     */
    static boolean quantumSafeNamedGroup(String name) {
	if (name != null) {
	    for (String group : QUANTUM_SAFE_NAMED_GROUPS) {
		if (group.equalsIgnoreCase(name)) {
		    return true;
		}
	    }
	}
	return false;
    }

    /**
     * Returns the quantum safe groups among the groups that JSSE supports, in
     * the spelling of JSSE and its order, possibly none, as the server
     * listener passes JSSE its own spelling to SSLParameters.setNamedGroups.
     * Null, meaning that the groups of JSSE are not known, gives none, so
     * that a quantum safe key exchange is never claimed for a restriction
     * that cannot be made.
     */
    static String[] quantumSafeNamedGroups(String[] supportedByJsse) {
	List<String> result = new ArrayList<String>();
	if (supportedByJsse != null) {
	    for (String group : supportedByJsse) {
		if (quantumSafeNamedGroup(group) && !result.contains(group)) {
		    result.add(group);
		}
	    }
	}
	return result.toArray(new String[result.size()]);
    }

    /**
     * Returns true if the list is not empty and every group in it is quantum
     * safe.  A server meets QuantumSafeConfidentiality only then: a client
     * chooses among the groups the server enables, so one classical group in
     * the list is enough for a client to choose it.
     */
    static boolean quantumSafeOnly(String[] namedGroups) {
	if (namedGroups == null || namedGroups.length == 0) {
	    return false;
	}
	for (String name : namedGroups) {
	    if (!quantumSafeNamedGroup(name)) {
		return false;
	    }
	}
	return true;
    }

    /**
     * The JSSE providers on which a restriction of the named groups is known
     * to bind the handshake.  QuantumSafeConfidentiality is claimed on no
     * other, because the claim rests on two things the code cannot observe
     * and the JSSE API does not promise: that the provider honours
     * SSLParameters.setNamedGroups (its contract lets a provider ignore the
     * groups that are set), and that a resumed TLS 1.3 session still runs a
     * key exchange under the groups enabled now (psk_dhe_ke), never the
     * pre-shared key alone (psk_ke), and sends no 0-RTT early data.  Both
     * were read in the source of SunJSSE (DirtyChai JDK 27-internal,
     * 2026-12-07) and the first was shown by handshakes.  The provider is
     * set by the org.apache.river.jeri.ssl.jsseProvider property, so it can
     * be another.
     */
    private static final String[] QUANTUM_SAFE_JSSE_PROVIDERS = { "SunJSSE" };

    /**
     * Returns true if the SSLContext comes from a provider on which the
     * restriction of the named groups is known to bind the handshake.
     */
    static boolean quantumSafeJsseProvider(SSLContext sslContext) {
	try {
	    java.security.Provider provider = sslContext.getProvider();
	    /*
	     * A name is not an identity: another provider can take the name
	     * once the real one is removed.  The JDK's own is in java.base.
	     */
	    return provider != null
		&& position(provider.getName(), QUANTUM_SAFE_JSSE_PROVIDERS) != -1
		&& "java.base".equals(provider.getClass().getModule().getName());
	} catch (RuntimeException e) {
	    return false;
	}
    }

    /**
     * Returns whether a server that negotiates the given named groups with the
     * given SSLContext meets QuantumSafeConfidentiality: the groups are all
     * quantum safe, and the provider is one on which that restriction binds.
     * The one definition, for the listen handle and for the check at export.
     */
    static boolean quantumSafeServer(String[] namedGroups,
				     SSLContext sslContext)
    {
	return quantumSafeOnly(namedGroups)
	    && quantumSafeJsseProvider(sslContext);
    }

    /**
     * Returns the named groups that the SSLContext supports, or null if they
     * cannot be told.
     */
    static String[] jsseNamedGroups(SSLContext sslContext) {
	try {
	    return sslContext.getSupportedSSLParameters().getNamedGroups();
	} catch (RuntimeException e) {
	    return null;
	}
    }

    /**
     * The quantum safe named groups that the JSSE provider supports, or null
     * if not set yet.
     */
    private static String[] supportedQuantumSafeNamedGroupsInternal = null;

    /**
     * Returns the quantum safe named groups that the JSSE provider supports,
     * possibly none, and none on a provider other than SunJSSE, on which a
     * restriction to them is not known to bind.  The provider decides this, not the key material of a
     * context, so the context that serves the cipher suites answers for every
     * client connection.
     */
    static String[] getSupportedQuantumSafeNamedGroups() {
	synchronized (SSL_CONTEXT_MAP) {
	    if (supportedQuantumSafeNamedGroupsInternal == null) {
		SSLContextInfo info = getServerSSLContextInfo(null, null);
		supportedQuantumSafeNamedGroupsInternal =
		    quantumSafeJsseProvider(info.sslContext)
		    ? quantumSafeNamedGroups(jsseNamedGroups(info.sslContext))
		    : new String[0];
	    }
	    return supportedQuantumSafeNamedGroupsInternal;
	}
    }

    /**
     * Returns the message integrity code algorithm for the specified cipher
     * suite. <p>
     *
     * The message integrity algorithm is found after the last underscore.
     */
    private static String getMICAlgorithm(String cipherSuite) {
	return cipherSuite.substring(cipherSuite.lastIndexOf('_') + 1);
    }

    /**
     * The key algorithms, as normalizeKeyAlgorithm names them, that a TLS 1.3
     * server can sign its handshake with.  DSA, and key agreement keys such
     * as X25519 or DH, are not among them.
     */
    private static final String[] TLS13_SIGNATURE_KEY_ALGORITHMS = {
	"RSA", "RSASSA-PSS", "ECDSA", "EdDSA", "Ed25519", "Ed448"
    };

    /**
     * Returns true if a server key of the given algorithm can authenticate
     * a TLS 1.3 handshake.
     */
    static boolean tls13SignatureKeyAlgorithm(String keyAlgorithm) {
	return position(keyAlgorithm, TLS13_SIGNATURE_KEY_ALGORITHMS) != -1;
    }

    /**
     * Returns true if the suite is one that TLS 1.3 negotiates.  Those name
     * no key exchange, so they have no "_WITH_".
     */
    static boolean isTls13CipherSuite(String cipherSuite) {
	return cipherSuite.startsWith("TLS_")
	    && cipherSuite.indexOf("_WITH_") < 0;
    }

    /**
     * Checks if the suite is supported by this provider.  The suite can only
     * be supported if its security characteristics can be determined, meaning
     * its key exchange and cipher algorithms must be known. <p>
     *
     * It must also be a TLS 1.3 suite.  Every connection this provider makes
     * or accepts is pinned to TLS 1.3, so an earlier suite can never be
     * negotiated, and counting one as supported made constraint checks answer
     * for connections that cannot exist: a server exported under
     * ConfidentialityStrength.WEAK passed checkConstraints on the strength
     * of CBC suites, and then no call to it could succeed.
     */
    static boolean supportedCipherSuite(String cipherSuite) {
	return isTls13CipherSuite(cipherSuite) &&
	    position(getKeyExchangeAlgorithm(cipherSuite),
			SUPPORTED_KEY_EXCHANGE_ALGORITHMS) != -1 &&
	    position(getCipherAlgorithm(cipherSuite),
		     SUPPORTED_ENCRYPTION_CIPHERS) != -1;
    }

    /* -- subjectString -- */

    /** Returns a String that includes relevant information about a Subject */
    static String subjectString(Subject subject) {
	if (subject == null) {
	    return "null subject";
	} else {
	    return "Subject@" +
		Integer.toHexString(System.identityHashCode(subject)) +
		"{\n" + SubjectCredentials.credentialsString(subject) + "}";
	}
    }

    /* -- safeEquals -- */

    /** Same as equals(), but allows either argument to be null */
    static boolean safeEquals(Object x, Object y) {
	return (x == null) ? y == null : x.equals(y);
    }

    /* -- contains -- */

    /**
     * Returns true if the array contains an equal element, which may be null.
     */
    static boolean contains(Object[] array, Object element) {
	for (int i = array.length; --i >= 0; ) {
	    if (safeEquals(array[i], element)) {
		return true;
	    }
	}
	return false;
    }

    /* -- toString -- */

    /** Converts the contents of an Object array to a String. */
    static String toString(Object[] array) {
	if (array == null) {
	    return "null";
	}
	StringBuilder buf = new StringBuilder("[");
	for (int i = 0; i < array.length; i++) {
	    if (i != 0) {
		buf.append(", ");
	    }
	    buf.append(array[i]);
	}
	buf.append("]");
	return buf.toString();
    }

    /* -- equals -- */

    /**
     * Checks if the elements of two arrays are equal.
     *
     * @param x the first array
     * @param y the second array
     * @return true if both arguments are null or both are non-null, are the
     *	       same length, and, for each array index, the elements of each
     *	       array either both null or both non-null and equal
     */
    static boolean equals(Object[] x, Object[] y) {
	if (x == null) {
	    return y == null;
	} else if (y == null) {
	    return false;
	} else if (x.length != y.length) {
	    return false;
	} else {
	    for (int i = x.length; --i >= 0; ) {
		if (!safeEquals(x[i], y[i])) {
		    return false;
		}
	    }
	    return true;
	}
    }

    /* -- getClassName -- */

    /**
     * Returns the class name of an object, without the package or enclosing
     * class prefix.
     */
    static String getClassName(Object object) {
	String className = object.getClass().getName();
	className = className.substring(className.lastIndexOf('.') + 1);
	className = className.substring(className.lastIndexOf('$') + 1);
	return className;
    }

    /* -- position -- */

    /**
     * Returns the offset of a string in an array of strings.  Returns -1 if
     * the string is not found.
     */
    static int position(String string, String[] list) {
	for (int i = list.length; --i >= 0; ) {
	    if (string != null && string.equals(list[i])) {
		return i;
	    }
	}
	return -1;
    }

    /* -- Logging -- */

    /**
     * Logs a throw. Use this method to log a throw when the log message needs
     * parameters.
     *
     * @param logger logger to log to
     * @param level the log level
     * @param sourceClass class where throw occurred
     * @param sourceMethod name of the method where throw occurred
     * @param msg log message
     * @param params log message parameters
     * @param e exception thrown
     */
    static void logThrow(Logger logger,
			 Level level,
			 Class sourceClass,
			 String sourceMethod,
			 String msg,
			 Object[] params,
			 Throwable e)
    {
	LogRecord r = new LogRecord(level, msg);
	r.setLoggerName(logger.getName());
	r.setSourceClassName(sourceClass.getName());
	r.setSourceMethodName(sourceMethod);
	r.setParameters(params);
	r.setThrown(e);
	logger.log(r);
    }
    
    /**
     * Returns true if the Subject has principals that can be used for TLS
     * identity selection in this endpoint (X500Principal or SpiffePrincipal).
     */
    protected static boolean hasTlsIdentity(Subject subject) {
        if (subject == null) return false;
        if ( !subject.getPrincipals(X500Principal.class).isEmpty()
                || hasSpiffePrincipal(subject)){
            Set<?> privateCreds = AccessController.doPrivileged( new PrivilegedAction<Set<?>>(){               
                public Set<?> run(){
                    return subject.getPrivateCredentials();
                }
            });
            synchronized (privateCreds) {
                for (Object cred : privateCreds) {
                    if (cred instanceof X500PrivateCredential) { // SPIFFE credential check also
                        return true;
                    }
                }
            }
        }
        return false;
    }
}
