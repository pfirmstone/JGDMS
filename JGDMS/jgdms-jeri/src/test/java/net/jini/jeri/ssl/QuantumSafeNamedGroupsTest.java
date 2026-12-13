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

import java.io.IOException;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import javax.security.auth.x500.X500Principal;
import net.jini.jeri.InboundRequest;
import net.jini.jeri.RequestDispatcher;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * How the server decides, from the property and from what the JVM supports,
 * whether it is quantum safe: the one helper that the listen handle and the
 * check at export share, the flag of a real listen handle, and the listen that
 * is refused, and does not leak its port, when the configuration cannot be met.
 *
 * <p>Runtime tier: fast; the listeners bind loopback ports, no handshake is
 * made except where a test says so.
 */
public class QuantumSafeNamedGroupsTest {

    /** An SSLContext that claims to come from the given provider. */
    private static javax.net.ssl.SSLContext contextOf(
	java.security.Provider provider)
    {
	return new javax.net.ssl.SSLContext(null, provider, "TLSv1.3") { };
    }

    /**
     * The constraint is claimed on SunJSSE only: on another provider the
     * restriction of the named groups is not known to bind the handshake.
     * A provider that merely takes the name does not pass either.
     */
    @Test
    public void onlyTheJdkProviderIsTakenToBindItsGroups() throws Exception {
	javax.net.ssl.SSLContext jdk =
	    javax.net.ssl.SSLContext.getInstance("TLSv1.3");
	Assert.assertEquals("the test assumes the JDK's own provider",
	    "SunJSSE", jdk.getProvider().getName());
	Assert.assertTrue(Utilities.quantumSafeJsseProvider(jdk));

	java.security.Provider other =
	    new java.security.Provider("OtherJSSE", "1.0", "stub") { };
	Assert.assertFalse(Utilities.quantumSafeJsseProvider(contextOf(other)));
	java.security.Provider impostor =
	    new java.security.Provider("SunJSSE", "1.0", "stub") { };
	Assert.assertFalse(
	    Utilities.quantumSafeJsseProvider(contextOf(impostor)));

	String[] pinned = { "X25519MLKEM768" };
	Assert.assertTrue(Utilities.quantumSafeServer(pinned, jdk));
	Assert.assertFalse(
	    Utilities.quantumSafeServer(pinned, contextOf(other)));
	Assert.assertFalse(Utilities.quantumSafeServer(
	    new String[] { "X25519MLKEM768", "x25519" }, jdk));
	Assert.assertFalse(Utilities.quantumSafeServer(null, jdk));
    }

    private static final String GROUPS = SslServerEndpointImpl
        .SslListenHandle.SERVER_NAMED_GROUPS_PROPERTY;
    private static final String MLKEM = "X25519MLKEM768";

    private static final String[] JVM_WITHOUT_MLKEM = { "x25519", "secp256r1" };
    private static final String[] JVM_WITH_MLKEM =
        { "x25519", "secp256r1", MLKEM };

    @BeforeClass
    public static void setUpClass() throws Exception {
        S0Fixture.setUp();
    }

    @AfterClass
    public static void tearDownClass() throws Exception {
        S0Fixture.tearDown();
    }

    private static String[] resolve(String[] requested, String[] supported)
        throws IOException
    {
        return SslServerEndpointImpl.SslListenHandle.resolveNamedGroups(
            requested, supported, "listener");
    }

    /** (i) Only the quantum safe group is asked for and the JVM lacks it: fail closed. */
    @Test
    public void onlyAQuantumSafeNameThatTheJvmLacksFailsTheListen() {
        for (String[] requested : new String[][] {
                 { MLKEM }, { "x25519mlkem768" }, { MLKEM, "X25519mlkem768" } })
        {
            try {
                resolve(requested, JVM_WITHOUT_MLKEM);
                Assert.fail("must not fall back to unrestricted: "
                            + java.util.Arrays.asList(requested));
            } catch (IOException expected) {
                String m = expected.getMessage();
                Assert.assertTrue(m, m.contains(GROUPS));
                Assert.assertTrue(m, m.contains(requested[0]));
            }
        }
    }

    /** The JVM's own list cannot be had: the claim cannot be checked, so fail closed too. */
    @Test
    public void onlyAQuantumSafeNameWhenTheSupportedGroupsAreUnknownFails() {
        try {
            resolve(new String[] { MLKEM }, null);
            Assert.fail("a name that cannot be checked must not be taken as given");
        } catch (IOException expected) {
            Assert.assertTrue(expected.getMessage(),
                              expected.getMessage().contains(GROUPS));
        }
    }

    /** (ii) A mixed list keeps today's behaviour: the classical names stay, the server is not quantum safe. */
    @Test
    public void aMixedListKeepsTheClassicalNamesAndIsNotQuantumSafe() throws Exception {
        String[] resolved = resolve(new String[] { MLKEM, "x25519" }, JVM_WITHOUT_MLKEM);
        Assert.assertArrayEquals(new String[] { "x25519" }, resolved);
        Assert.assertFalse(Utilities.quantumSafeOnly(resolved));
    }

    /** (iii) The quantum safe group alone, and supported: pinned and quantum safe, in the JVM's spelling. */
    @Test
    public void theQuantumSafeGroupAloneThatTheJvmSupportsIsPinned() throws Exception {
        String[] resolved = resolve(new String[] { MLKEM }, JVM_WITH_MLKEM);
        Assert.assertArrayEquals(new String[] { MLKEM }, resolved);
        Assert.assertTrue(Utilities.quantumSafeOnly(resolved));

        String[] lowerCase = resolve(new String[] { "x25519mlkem768" }, JVM_WITH_MLKEM);
        Assert.assertArrayEquals("the spelling of the JVM", new String[] { MLKEM },
                                 lowerCase);
        Assert.assertTrue(Utilities.quantumSafeOnly(lowerCase));
    }

    /** What the fail-closed rule must not touch: lists with a classical name. */
    @Test
    public void listsThatAreNotQuantumSafeOnlyBehaveAsBefore() throws Exception {
        Assert.assertNull("none supported: unrestricted, as before",
            resolve(new String[] { "secp384r1" }, JVM_WITHOUT_MLKEM));
        Assert.assertNull("none supported, two classical names",
            resolve(new String[] { "secp384r1", "ffdhe9999" }, JVM_WITHOUT_MLKEM));
        Assert.assertArrayEquals("not known: as given",
            new String[] { "secp384r1" },
            resolve(new String[] { "secp384r1" }, null));
        Assert.assertNull("nothing asked for: unrestricted",
            resolve(null, JVM_WITH_MLKEM));

        String[] defaults = resolve(
            SslServerEndpointImpl.SslListenHandle.parseNamedGroups(
                SslServerEndpointImpl.SslListenHandle.DEFAULT_SERVER_NAMED_GROUPS),
            JVM_WITH_MLKEM);
        Assert.assertArrayEquals(new String[] { MLKEM, "x25519", "secp256r1" },
                                 defaults);
        Assert.assertFalse("the default does not make the server quantum safe",
                           Utilities.quantumSafeOnly(defaults));
    }

    /** Records what a logger is given. */
    private static final class Records extends Handler {
        final List<LogRecord> records = new ArrayList<>();

        @Override
        public synchronized void publish(LogRecord r) {
            records.add(r);
        }

        @Override
        public void flush() { }

        @Override
        public void close() { }

        /** The warnings that name the given text; others are not ours. */
        synchronized int warnings(String naming) {
            int n = 0;
            for (LogRecord r : records) {
                if (r.getLevel().intValue() >= Level.WARNING.intValue()
                    && new java.util.logging.SimpleFormatter()
                        .formatMessage(r).contains(naming))
                {
                    n++;
                }
            }
            return n;
        }
    }

    /**
     * The check at export repeats what the listen computes, so it must not
     * repeat the warnings: a description of null warns of nothing, while a
     * description still does.
     */
    @Test
    public void theCheckAtExportWarnsOfNothing() throws Exception {
        Records records = new Records();
        Utilities.SERVER_LOGGER.addHandler(records);
        try {
            String[] requested = { "x25519", "bogus" };
            Assert.assertArrayEquals(new String[] { "x25519" },
                SslServerEndpointImpl.SslListenHandle.resolveNamedGroups(
                    requested, JVM_WITHOUT_MLKEM, null));
            Assert.assertNull(SslServerEndpointImpl.SslListenHandle
                .resolveNamedGroups(new String[] { "bogus" },
                                    JVM_WITHOUT_MLKEM, null));
            Assert.assertEquals("no description, no warning",
                                0, records.warnings("bogus"));

            SslServerEndpointImpl.SslListenHandle.resolveNamedGroups(
                requested, JVM_WITHOUT_MLKEM, "listener");
            Assert.assertEquals("a description keeps the warning, as before",
                                1, records.warnings("bogus"));
        } finally {
            Utilities.SERVER_LOGGER.removeHandler(records);
        }
    }

    /** The flag of a real listen handle, made from the property by the real constructor. */
    @Test(timeout = 60000)
    public void theFlagOfARealListenHandleFollowsTheProperty() throws Exception {
        try (S0Fixture.Listener l = S0Fixture.withProperty(GROUPS, MLKEM,
                 () -> S0Fixture.listen()))
        {
            Assert.assertTrue("only the quantum safe group",
                              l.handle.quantumSafeKeyExchange);
        }
        try (S0Fixture.Listener l = S0Fixture.listen()) {
            Assert.assertFalse("the default names classical groups too",
                               l.handle.quantumSafeKeyExchange);
        }
        try (S0Fixture.Listener l = S0Fixture.withProperty(GROUPS, MLKEM + ",x25519",
                 () -> S0Fixture.listen()))
        {
            Assert.assertFalse("a client may choose the classical group",
                               l.handle.quantumSafeKeyExchange);
        }
        try (S0Fixture.Listener l = S0Fixture.withProperty(GROUPS, "",
                 () -> S0Fixture.listen()))
        {
            Assert.assertFalse("nothing pinned", l.handle.quantumSafeKeyExchange);
        }
        try (S0Fixture.Listener l = S0Fixture.withProperty(GROUPS, "x25519mlkem768",
                 () -> S0Fixture.listenWithSocketFactory()))
        {
            Assert.assertTrue("the spelling is the JVM's, on the socket path too",
                              l.handle.quantumSafeKeyExchange);
        }
    }

    /**
     * What the flag rests on: a server pinned to the quantum safe group refuses
     * a client that offers only a classical one, on both server paths.
     */
    @Test(timeout = 60000)
    public void aServerPinnedToTheQuantumSafeGroupRefusesAClassicalOnlyClient()
        throws Exception
    {
        for (boolean socketPath : new boolean[] { false, true }) {
            try (S0Fixture.Listener l = S0Fixture.withProperty(GROUPS, MLKEM,
                     () -> socketPath ? S0Fixture.listenWithSocketFactory()
                                      : S0Fixture.listen()))
            {
                String what = "socketPath=" + socketPath;
                Assert.assertTrue(what, l.handle.quantumSafeKeyExchange);
                Assert.assertTrue("offers the quantum safe group, " + what,
                                  S0Fixture.connectOffering(l, MLKEM));
                Assert.assertFalse("offers x25519 only, " + what,
                                   S0Fixture.connectOffering(l, "x25519"));
                Assert.assertFalse("offers secp256r1 only, " + what,
                                   S0Fixture.connectOffering(l, "secp256r1"));
            }
        }
    }

    /**
     * When the listen handle cannot be made, the port that was bound for it
     * must not stay bound: nothing else holds the socket.
     */
    @Test(timeout = 60000)
    public void aListenThatCannotMakeItsHandleClosesTheBoundSocket() throws Exception {
        final AtomicReference<ServerSocket> bound = new AtomicReference<>();
        SslServerEndpointImpl.SslListenEndpoint endpoint =
            new SslServerEndpointImpl.SslListenEndpoint(
                S0Fixture.server.subject,
                new X500Principal[] { S0Fixture.server.x500 },
                "localhost", 0, null, null)
            {
                @Override
                ServerSocket createServerSocket() throws IOException {
                    ServerSocket s = super.createServerSocket();
                    bound.set(s);
                    return s;
                }

                @Override
                SslServerEndpointImpl.SslListenHandle createListenHandle(
                    RequestDispatcher dispatcher, ServerSocket serverSocket)
                    throws IOException
                {
                    throw new IOException("the named groups cannot be offered");
                }
            };
        try {
            endpoint.listen(new RequestDispatcher() {
                public void dispatch(InboundRequest request) { }
            });
            Assert.fail("the listen must fail");
        } catch (IOException expected) {
            Assert.assertEquals("the named groups cannot be offered",
                                expected.getMessage());
        }
        Assert.assertNotNull("the socket was bound", bound.get());
        Assert.assertTrue("the port must not stay bound", bound.get().isClosed());
    }
}
