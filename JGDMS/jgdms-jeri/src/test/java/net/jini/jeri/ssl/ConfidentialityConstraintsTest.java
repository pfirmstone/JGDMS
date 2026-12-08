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

import java.security.Principal;
import javax.security.auth.x500.X500Principal;
import net.jini.core.constraint.Confidentiality;
import net.jini.core.constraint.ConstraintAlternatives;
import net.jini.core.constraint.InvocationConstraint;
import net.jini.core.constraint.InvocationConstraints;
import org.junit.Assert;
import org.junit.Test;

/**
 * Which cipher suites the Confidentiality and ConfidentialityStrength
 * constraints admit, through the production entry points
 * ConnectionContext.getInstance and Utilities.
 */
public class ConfidentialityConstraintsTest {

    private static final String GCM = "TLS_AES_128_GCM_SHA256";
    private static final String CCM_8 = "TLS_AES_128_CCM_8_SHA256";
    /* Not supported any more, but still classed, for defence in depth. */
    private static final String CBC = "TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA";
    private static final String STATIC_RSA_GCM =
	"TLS_RSA_WITH_AES_128_GCM_SHA256";

    private static final Principal CLIENT = new X500Principal("CN=client");
    private static final Principal SERVER = new X500Principal("CN=server");

    private static boolean admits(String suite,
				  InvocationConstraint[] reqs,
				  InvocationConstraint[] prefs)
    {
	return ConnectionContext.getInstance(
	    suite, CLIENT, SERVER, false, true, false,
	    new InvocationConstraints(reqs, prefs)) != null;
    }

    private static InvocationConstraint[] of(InvocationConstraint... c) {
	return c;
    }

    @Test
    public void strongSuiteNeedsNoStrengthConstraint() {
	Assert.assertTrue(admits(GCM, null, null));
	Assert.assertTrue(admits(GCM, of(Confidentiality.YES), null));
	Assert.assertTrue(admits(GCM,
	    of(Confidentiality.YES, ConfidentialityStrength.STRONG), null));
    }

    @Test
    public void weakSuiteRefusedUnlessWeakIsRequired() {
	for (String suite : new String[] { CCM_8, CBC, STATIC_RSA_GCM }) {
	    Assert.assertFalse(suite, admits(suite, null, null));
	    Assert.assertFalse(suite,
		admits(suite, of(Confidentiality.YES), null));
	    Assert.assertFalse(suite, admits(suite,
		of(Confidentiality.YES, ConfidentialityStrength.STRONG), null));
	    Assert.assertTrue(suite, admits(suite,
		of(Confidentiality.YES, ConfidentialityStrength.WEAK), null));
	}
    }

    @Test
    public void weakPreferenceDoesNotLowerTheFloor() {
	Assert.assertFalse(admits(CCM_8, of(Confidentiality.YES),
	    of(ConfidentialityStrength.WEAK)));
	Assert.assertTrue(admits(GCM, of(Confidentiality.YES),
	    of(ConfidentialityStrength.WEAK)));
    }

    @Test
    public void weakAsARequiredAlternativeAdmitsBoth() {
	InvocationConstraint either = new ConstraintAlternatives(
	    new InvocationConstraint[] {
		ConfidentialityStrength.STRONG, ConfidentialityStrength.WEAK });
	Assert.assertTrue(admits(CCM_8, of(either), null));
	Assert.assertTrue(admits(GCM, of(either), null));
    }

    /** Alternatives that do not name WEAK admit no weak suite. */
    @Test
    public void alternativesWithoutWeakDoNotAdmitWeak() {
	InvocationConstraint either = new ConstraintAlternatives(
	    new InvocationConstraint[] {
		Confidentiality.YES, Confidentiality.NO });
	Assert.assertFalse(admits(CCM_8, of(either), null));
	Assert.assertTrue(admits(GCM, of(either), null));
    }

    /** WEAK among preferred alternatives is still only a preference. */
    @Test
    public void weakAsAPreferredAlternativeDoesNotLowerTheFloor() {
	InvocationConstraint either = new ConstraintAlternatives(
	    new InvocationConstraint[] {
		ConfidentialityStrength.STRONG, ConfidentialityStrength.WEAK });
	Assert.assertFalse(admits(CCM_8, of(Confidentiality.YES), of(either)));
    }

    /**
     * The floor holds on the pass that carries the upper layer constraints
     * too, and on the server side.
     */
    @Test
    public void floorHoldsWithUpperLayerConstraintsAndServerSide() {
	InvocationConstraints integrity = new InvocationConstraints(
	    of(net.jini.core.constraint.Integrity.YES, Confidentiality.YES),
	    null);
	for (boolean clientSide : new boolean[] { true, false }) {
	    Assert.assertNull(ConnectionContext.getInstance(
		CCM_8, CLIENT, SERVER, true, clientSide, false, integrity));
	    Assert.assertNotNull(ConnectionContext.getInstance(
		GCM, CLIENT, SERVER, true, clientSide, false, integrity));
	    Assert.assertNull(ConnectionContext.getInstance(
		CCM_8, CLIENT, SERVER, false, clientSide, false,
		new InvocationConstraints(of(Confidentiality.YES), null)));
	}
    }

    @Test
    public void weakRequirementRefusesStrongSuite() {
	Assert.assertFalse(admits(GCM, of(ConfidentialityStrength.WEAK), null));
    }

    @Test
    public void confidentialityNoIsNeverMetByAnEncryptingSuite() {
	Assert.assertFalse(admits(GCM, of(Confidentiality.NO), null));
    }

    @Test
    public void classification() {
	Assert.assertTrue(Utilities.hasStrongKeyCipherAlgorithms(GCM));
	Assert.assertTrue(Utilities.hasStrongKeyCipherAlgorithms(
	    "TLS_AES_256_GCM_SHA384"));
	Assert.assertTrue(Utilities.hasStrongKeyCipherAlgorithms(
	    "TLS_CHACHA20_POLY1305_SHA256"));
	Assert.assertTrue(Utilities.hasStrongKeyCipherAlgorithms(
	    "TLS_AES_128_CCM_SHA256"));
	Assert.assertFalse(Utilities.hasStrongKeyCipherAlgorithms(CCM_8));
	Assert.assertFalse(Utilities.hasStrongKeyCipherAlgorithms(CBC));
	Assert.assertFalse(
	    Utilities.hasStrongKeyCipherAlgorithms(STATIC_RSA_GCM));
	for (String weak : new String[] {
		 "TLS_ECDHE_RSA_WITH_AES_256_CBC_SHA384",
		 "TLS_ECDHE_RSA_WITH_3DES_EDE_CBC_SHA",
		 "TLS_ECDHE_RSA_WITH_RC4_128_SHA",
		 "TLS_RSA_WITH_NULL_SHA256" })
	{
	    Assert.assertFalse(weak,
		Utilities.hasStrongKeyCipherAlgorithms(weak));
	    Assert.assertFalse(weak, Utilities.supportedCipherSuite(weak));
	}
	for (String strong : new String[] {
		 "TLS_AES_256_GCM_SHA384", "TLS_CHACHA20_POLY1305_SHA256",
		 "TLS_AES_128_CCM_SHA256" })
	{
	    Assert.assertTrue(strong, Utilities.supportedCipherSuite(strong));
	}
    }

    /** The TLS 1.2 CCM suites name no hash after the cipher. */
    @Test
    public void tls12CcmSuitesAreNotCutShort() {
	Assert.assertEquals("AES_128_CCM_8", Utilities.getCipherAlgorithm(
	    "TLS_ECDHE_ECDSA_WITH_AES_128_CCM_8"));
	Assert.assertEquals("AES_128_CCM", Utilities.getCipherAlgorithm(
	    "TLS_ECDHE_ECDSA_WITH_AES_128_CCM"));
	Assert.assertFalse(Utilities.hasStrongKeyCipherAlgorithms(
	    "TLS_ECDHE_ECDSA_WITH_AES_128_CCM_8"));
    }

    @Test
    public void onlyTls13SuitesAreSupported() {
	Assert.assertTrue(Utilities.supportedCipherSuite(GCM));
	Assert.assertTrue(Utilities.supportedCipherSuite(CCM_8));
	Assert.assertFalse(Utilities.supportedCipherSuite(CBC));
	Assert.assertFalse(Utilities.supportedCipherSuite(STATIC_RSA_GCM));
	Assert.assertFalse(Utilities.supportedCipherSuite(
	    "TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256"));
	Assert.assertFalse(Utilities.supportedCipherSuite(
	    "TLS_EMPTY_RENEGOTIATION_INFO_SCSV"));
    }

    /**
     * Of the suites the JSSE provider in use offers, at least one is
     * supported, and every supported one is a TLS 1.3 suite.
     */
    @Test
    public void providerSuitesFilterToTls13() throws Exception {
	javax.net.ssl.SSLContext context =
	    javax.net.ssl.SSLContext.getInstance("TLSv1.3");
	context.init(null, null, null);
	int supported = 0;
	for (String suite :
		 context.getSupportedSSLParameters().getCipherSuites())
	{
	    if (Utilities.supportedCipherSuite(suite)) {
		supported++;
		Assert.assertTrue(suite, Utilities.isTls13CipherSuite(suite));
	    }
	}
	Assert.assertTrue("no supported suite", supported > 0);
    }

    /**
     * An integrity-only suite (RFC 9150) names a hash where the cipher
     * would be; it must not be taken to encrypt, even where WEAK is required.
     */
    @Test
    public void integrityOnlySuiteDoesNotEncrypt() {
	String integrityOnly = "TLS_SHA256_SHA256";
	Assert.assertFalse(Utilities.doesEncryption(integrityOnly));
	Assert.assertFalse(Utilities.doesEncryption("TLS_RSA_WITH_NULL_SHA256"));
	Assert.assertTrue(Utilities.doesEncryption(GCM));
	Assert.assertFalse(Utilities.supportedCipherSuite(integrityOnly));
	Assert.assertFalse(admits(integrityOnly,
	    of(Confidentiality.YES, ConfidentialityStrength.WEAK), null));
	Assert.assertFalse(admits(integrityOnly,
	    of(ConfidentialityStrength.WEAK), null));
    }

    /** Which server keys can authenticate a TLS 1.3 handshake. */
    @Test
    public void tls13SignatureKeys() {
	for (String ok : new String[] {
		 "RSA", "RSASSA-PSS", "ECDSA", "EdDSA", "Ed25519" })
	{
	    Assert.assertTrue(ok, Utilities.tls13SignatureKeyAlgorithm(ok));
	}
	for (String no : new String[] { "DSA", "DH", "XDH", "X25519", "" }) {
	    Assert.assertFalse(no, Utilities.tls13SignatureKeyAlgorithm(no));
	}
	Assert.assertTrue(Utilities.tls13SignatureKeyAlgorithm(
	    Utilities.normalizeKeyAlgorithm("EC")));
    }

    @Test
    public void nullSuiteDoesNoIntegrity() {
	Assert.assertFalse(
	    Utilities.maintainsIntegrity("TLS_RSA_WITH_NULL_NULL"));
	Assert.assertTrue(Utilities.maintainsIntegrity(GCM));
    }
}
