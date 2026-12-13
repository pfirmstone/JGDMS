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
import java.nio.file.Files;
import java.nio.file.Path;
import java.rmi.Remote;
import java.rmi.RemoteException;
import java.rmi.server.ExportException;
import java.util.concurrent.Callable;
import javax.net.ServerSocketFactory;
import javax.net.SocketFactory;
import javax.security.auth.Subject;
import javax.security.auth.x500.X500Principal;
import net.jini.constraint.BasicMethodConstraints;
import net.jini.core.constraint.ClientAuthentication;
import net.jini.core.constraint.Confidentiality;
import net.jini.core.constraint.Integrity;
import net.jini.core.constraint.InvocationConstraint;
import net.jini.core.constraint.InvocationConstraints;
import net.jini.core.constraint.MethodConstraints;
import net.jini.core.constraint.QuantumSafeConfidentiality;
import net.jini.core.constraint.RemoteMethodControl;
import net.jini.core.constraint.ServerAuthentication;
import net.jini.export.Exporter;
import net.jini.io.UnsupportedConstraintException;
import net.jini.jeri.AtomicILFactory;
import net.jini.jeri.BasicJeriExporter;
import net.jini.jeri.ServerEndpoint;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * QuantumSafeConfidentiality over real TLS 1.3 handshakes: a server and a
 * client of this provider, exported and called through the production
 * exporter and invocation handler, on the SSLEngine and the SSLSocket paths and
 * on HTTPS.
 *
 * <p>The client meets a requirement by offering only the quantum safe group, so
 * the handshake succeeds only with a server that enables it; the server meets
 * it only when the property
 * {@code org.apache.river.jeri.ssl.serverNamedGroups} names nothing else. The
 * property is read when the server endpoint listens, which happens at export,
 * so each scenario sets it around the export and restores it.
 *
 * <p>Runtime tier: each scenario makes a few loopback handshakes, so the class
 * takes seconds, not minutes.
 */
public class QuantumSafeHandshakeTest {

    private static final String GROUPS = SslServerEndpointImpl
        .SslListenHandle.SERVER_NAMED_GROUPS_PROPERTY;
    private static final String MLKEM = "X25519MLKEM768";

    public interface Echo extends Remote {
        String echo(String s) throws RemoteException;
    }

    public static final class EchoImpl implements Echo {
        public String echo(String s) { return "echo:" + s; }
    }

    /** Which client and server transport path a scenario drives. */
    private enum Transport { ENGINE, SOCKET, HTTPS }

    private static final InvocationConstraint[] MUTUAL_TLS = {
        ClientAuthentication.YES, ServerAuthentication.YES,
        Integrity.YES, Confidentiality.YES };

    private static final InvocationConstraint[] MUTUAL_TLS_QUANTUM_SAFE = {
        ClientAuthentication.YES, ServerAuthentication.YES,
        Integrity.YES, Confidentiality.YES, QuantumSafeConfidentiality.YES };

    private static MethodConstraints requiring(InvocationConstraint... requirements) {
        return new BasicMethodConstraints(
            new InvocationConstraints(requirements, null));
    }

    private static Path dir;
    private static SslEngineSvidFactory.Svid server;
    private static SslEngineSvidFactory.Svid client;
    private static String[] savedTrust;

    @BeforeClass
    public static void setUpClass() throws Exception {
        dir = Files.createTempDirectory("qs-handshake");
        server = SslEngineSvidFactory.generate(
            dir, "server", "CN=Reggie", "spiffe://example.org/reggie");
        client = SslEngineSvidFactory.generate(
            dir, "client", "CN=Tester", "spiffe://example.org/tester");
        savedTrust = SslEngineSvidFactory.installTrustStore(
            dir, server.leaf, client.leaf);
        resetSslTrustManagerCache();
    }

    @AfterClass
    public static void tearDownClass() throws Exception {
        SslEngineSvidFactory.restoreTrustStore(savedTrust);
        resetSslTrustManagerCache();
        if (dir != null) {
            Files.walk(dir)
                 .sorted(java.util.Comparator.reverseOrder())
                 .forEach(p -> { try { Files.deleteIfExists(p); }
                                 catch (IOException ignore) { } });
        }
    }

    /**
     * The trust manager caches its truststore for the whole JVM, and the other
     * ssl test classes each install their own, so it is reset as they do.
     */
    private static void resetSslTrustManagerCache() throws Exception {
        java.lang.reflect.Field tm =
            FilterX509TrustManager.class.getDeclaredField("tm");
        tm.setAccessible(true);
        tm.set(null, null);
    }

    private static ClassLoader cl() {
        return QuantumSafeHandshakeTest.class.getClassLoader();
    }

    private static ServerEndpoint endpoint(Transport path) {
        return endpoint(path, 0);
    }

    private static ServerEndpoint endpoint(Transport path, int port) {
        X500Principal[] principals = { server.x500 };
        switch (path) {
            case ENGINE:
                return SslServerEndpoint.getInstance(
                    server.subject, principals, "localhost", port);
            case SOCKET:
                /* A socket factory gives channel-less sockets on both ends. */
                return SslServerEndpoint.getInstance(
                    server.subject, principals, "localhost", port,
                    SocketFactory.getDefault(), ServerSocketFactory.getDefault());
            default:
                return HttpsServerEndpoint.getInstance(
                    server.subject, principals, "localhost", port);
        }
    }

    /** A port that was free a moment ago, for two exports that must share it. */
    private static int freePort() throws IOException {
        try (java.net.ServerSocket probe = new java.net.ServerSocket(0)) {
            return probe.getLocalPort();
        }
    }

    /** What a scenario does with the exported proxy, as the client. */
    private interface Calls<T> {
        T run(Echo proxy) throws Exception;
    }

    /** Runs the action with the property set, or cleared for null, then restores it. */
    private static <T> T withGroups(String groups, Callable<T> action) throws Exception {
        String old = System.getProperty(GROUPS);
        if (groups == null) {
            System.clearProperty(GROUPS);
        } else {
            System.setProperty(GROUPS, groups);
        }
        try {
            return action.call();
        } finally {
            if (old == null) {
                System.clearProperty(GROUPS);
            } else {
                System.setProperty(GROUPS, old);
            }
        }
    }

    /**
     * Exports an Echo object over a server endpoint of the given path whose
     * groups property is {@code groups} (null: the default) and whose
     * method constraints are {@code serverConstraints}, and runs the calls as
     * the client.
     */
    private <T> T scenario(String groups,
                           Transport path,
                           MethodConstraints serverConstraints,
                           Calls<T> calls)
        throws Exception
    {
        return withGroups(groups, () -> {
            final Exporter exporter = new BasicJeriExporter(
                endpoint(path),
                new AtomicILFactory(serverConstraints, null, cl()),
                false, true);
            final EchoImpl impl = new EchoImpl(); // strong ref (DGC reaper)
            try {
                final Echo proxy = (Echo) Subject.callAs(server.subject,
                    (Callable<Object>) () -> exporter.export(impl));
                T result = Subject.callAs(client.subject,
                    (Callable<T>) () -> calls.run(proxy));
                java.util.Objects.requireNonNull(impl);
                return result;
            } finally {
                try {
                    exporter.unexport(true);
                } catch (Exception ignore) {
                    // not exported, when the export was refused
                }
            }
        });
    }

    /** The same proxy, with the client's own requirement for the constraint. */
    private static Echo requiringQuantumSafe(Echo proxy) {
        return (Echo) ((RemoteMethodControl) proxy)
            .setConstraints(requiring(MUTUAL_TLS_QUANTUM_SAFE));
    }

    private static boolean hasCause(Throwable t, Class<? extends Throwable> type) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (type.isInstance(c)) {
                return true;
            }
        }
        return false;
    }

    private static String describe(Throwable t) {
        StringBuilder sb = new StringBuilder();
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (sb.length() > 0) sb.append(" <- ");
            sb.append(c.getClass().getName());
            if (c.getMessage() != null) sb.append(": ").append(c.getMessage());
        }
        return sb.toString();
    }

    private static Throwable callFailure(Echo proxy) {
        try {
            proxy.echo("must fail");
            return null;
        } catch (Throwable t) {
            return t;
        }
    }

    /* -- (a) the client requires it, the server is pinned to the group -- */

    @Test(timeout = 120000)
    public void aClientRequirementIsMetByAServerPinnedToTheGroup() throws Exception {
        for (Transport path : new Transport[] { Transport.ENGINE, Transport.SOCKET, Transport.HTTPS }) {
            String what = path.toString();
            String result = scenario(MLKEM, path, requiring(MUTUAL_TLS), proxy -> {
                /* An unrestricted call first: the one made for the requirement
                   is not served by its connection, and succeeds on its own. */
                Assert.assertEquals(what, "echo:plain", proxy.echo("plain"));
                return requiringQuantumSafe(proxy).echo("quantum");
            });
            Assert.assertEquals(what, "echo:quantum", result);
        }
    }

    /** The common case: a server left at its default groups, which still list the hybrid first. */
    @Test(timeout = 120000)
    public void aClientRequirementIsMetByAServerAtItsDefaultGroups() throws Exception {
        for (Transport path : new Transport[] { Transport.ENGINE, Transport.SOCKET }) {
            String result = scenario(null, path, requiring(MUTUAL_TLS),
                proxy -> requiringQuantumSafe(proxy).echo("quantum"));
            Assert.assertEquals(path.toString(), "echo:quantum", result);
        }
    }

    /* -- (b) the server's own requirement, at the default groups -- */

    /**
     * The server cannot meet it at its default groups, which name classical ones
     * too, so the export is refused: no call is ever made.  The refusal is an
     * ExportException from the exporter, caused by the transport's
     * UnsupportedConstraintException.
     */
    @Test(timeout = 120000)
    public void aServerRequirementIsRefusedAtExportWhenItsGroupsAreTheDefault()
        throws Exception
    {
        for (Transport path : new Transport[] { Transport.ENGINE, Transport.SOCKET }) {
            try {
                scenario(null, path, requiring(MUTUAL_TLS_QUANTUM_SAFE),
                         proxy -> proxy.echo("never"));
                Assert.fail(path + ": the export must be refused");
            } catch (Exception refused) {
                Assert.assertTrue(path + ": " + describe(refused),
                    hasCause(refused, ExportException.class));
                Assert.assertTrue(path + ": " + describe(refused),
                    hasCause(refused, UnsupportedConstraintException.class));
                Assert.assertTrue(describe(refused),
                    describe(refused).contains("QuantumSafeConfidentiality"));
            }
        }
    }

    /** A group list that names a classical group too does not make the server quantum safe. */
    @Test(timeout = 120000)
    public void aServerRequirementIsRefusedAtExportWhenItsGroupsAreMixed()
        throws Exception
    {
        try {
            scenario(MLKEM + ",x25519", Transport.ENGINE,
                     requiring(MUTUAL_TLS_QUANTUM_SAFE), proxy -> proxy.echo("never"));
            Assert.fail("the export must be refused");
        } catch (Exception refused) {
            Assert.assertTrue(describe(refused),
                hasCause(refused, UnsupportedConstraintException.class));
        }
    }

    /** A preference the server cannot meet is not a refusal, at export or in the call. */
    @Test(timeout = 120000)
    public void aServerPreferenceThatCannotBeMetDoesNotRefuse() throws Exception {
        MethodConstraints preferring = new BasicMethodConstraints(
            new InvocationConstraints(MUTUAL_TLS,
                new InvocationConstraint[] { QuantumSafeConfidentiality.YES }));
        Assert.assertEquals("echo:hi",
            scenario(null, Transport.ENGINE, preferring, proxy -> proxy.echo("hi")));
    }

    /* -- (c) the server is pinned to a classical group -- */

    @Test(timeout = 120000)
    public void aClientRequirementFailsAgainstAServerPinnedToAClassicalGroup()
        throws Exception
    {
        for (Transport path : new Transport[] { Transport.ENGINE, Transport.SOCKET }) {
            String what = path.toString();
            scenario("x25519", path, requiring(MUTUAL_TLS), proxy -> {
                Throwable failure = callFailure(requiringQuantumSafe(proxy));
                Assert.assertNotNull(what + ": the call must fail", failure);
                /* The server of the SSLEngine path closes the connection of a
                   client with no group in common, which the client reads as the
                   end of the stream during the handshake.  What the socket path
                   reports was not observed when this was written, so each form
                   of a failed handshake is accepted. */
                Assert.assertTrue(what + ": " + describe(failure),
                    hasCause(failure, javax.net.ssl.SSLException.class)
                    || hasCause(failure, UnsupportedConstraintException.class)
                    || describe(failure).contains("during TLS handshake"));
                /* The same server serves a client that does not require it. */
                Assert.assertEquals(what, "echo:plain", proxy.echo("plain"));
                return null;
            });
        }
    }

    /* -- (c2) the connection's own answer, where the export's is yes -- */

    /**
     * The check at export reads the property as it stands; the check on a
     * call reads the listen handle the connection came in on.  Two exports on
     * equal endpoints share one handle, made from the property as it stood at
     * the first.  Here the first is made with a classical group and the
     * second, which requires the constraint, is exported with the property
     * naming the quantum safe group: the export passes, and only the
     * connection's answer stands between the caller and a classical key
     * exchange served as quantum safe.  Every other refusal in this class
     * happens at export, so without this case that answer could be replaced
     * by <code>true</code> and nothing would fail.
     * <p>
     * The exported proxy carries the server's constraints, and a client that
     * uses it applies them itself: it offers only the quantum safe group and
     * never completes a handshake with this handle (seen when this case was
     * first written, 2026-12-07: "Connection closed during TLS handshake").
     * The server's check is there for the client that does not, so the call
     * is made through a handler for the same object that leaves the
     * server's requirement out.
     */
    @Test(timeout = 120000)
    public void aCallIsRefusedOnAClassicalHandleThoughTheExportPassed()
        throws Exception
    {
        for (Transport path : new Transport[] { Transport.ENGINE, Transport.SOCKET, Transport.HTTPS }) {
            String what = path.toString();
            int port = freePort();
            final Exporter plainExporter = new BasicJeriExporter(
                endpoint(path, port),
                new AtomicILFactory(requiring(MUTUAL_TLS), null, cl()),
                false, true);
            final Exporter strictExporter = new BasicJeriExporter(
                endpoint(path, port),
                new AtomicILFactory(requiring(MUTUAL_TLS_QUANTUM_SAFE), null, cl()),
                false, true);
            final EchoImpl plainImpl = new EchoImpl();   // strong refs (DGC reaper)
            final EchoImpl strictImpl = new EchoImpl();
            try {
                final Echo plain = withGroups("x25519", () ->
                    (Echo) Subject.callAs(server.subject,
                        (Callable<Object>) () -> plainExporter.export(plainImpl)));
                final Echo strict = withGroups(MLKEM, () ->
                    (Echo) Subject.callAs(server.subject,
                        (Callable<Object>) () -> strictExporter.export(strictImpl)));
                Subject.callAs(client.subject, (Callable<Object>) () -> {
                    Assert.assertEquals(what, "echo:plain", plain.echo("plain"));
                    net.jini.jeri.ObjectEndpoint target =
                        ((net.jini.jeri.BasicInvocationHandler)
                            java.lang.reflect.Proxy.getInvocationHandler(strict))
                        .getObjectEndpoint();
                    Echo careless = (Echo) java.lang.reflect.Proxy.newProxyInstance(
                        cl(), strict.getClass().getInterfaces(),
                        new net.jini.jeri.AtomicInvocationHandler(
                            target, requiring(MUTUAL_TLS), false));
                    Throwable failure = callFailure(careless);
                    Assert.assertNotNull(
                        what + ": the call must be refused by the connection", failure);
                    Assert.assertTrue(what + ": " + describe(failure),
                        hasCause(failure, UnsupportedConstraintException.class)
                        || describe(failure).contains("QuantumSafeConfidentiality"));
                    return null;
                });
                java.util.Objects.requireNonNull(plainImpl);
                java.util.Objects.requireNonNull(strictImpl);
            } finally {
                try { strictExporter.unexport(true); } catch (Exception ignore) { }
                try { plainExporter.unexport(true); } catch (Exception ignore) { }
            }
        }
    }

    /* -- (d) the server's requirement, met -- */

    @Test(timeout = 120000)
    public void aServerRequirementIsMetByAServerPinnedToTheGroup() throws Exception {
        for (Transport path : new Transport[] { Transport.ENGINE, Transport.SOCKET, Transport.HTTPS }) {
            String result = scenario(MLKEM, path, requiring(MUTUAL_TLS_QUANTUM_SAFE),
                proxy -> proxy.echo("quantum"));
            Assert.assertEquals(path.toString(), "echo:quantum", result);
        }
    }
}
