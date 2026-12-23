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
package org.apache.river.reggie;

import au.net.zeus.jgdms.discovery.ServiceDiscoveryManagerImpl;
import java.io.IOException;
import java.io.Serializable;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import net.jini.config.AbstractConfiguration;
import net.jini.config.Configuration;
import net.jini.config.ConfigurationException;
import net.jini.config.NoSuchEntryException;
import net.jini.constraint.BasicMethodConstraints;
import net.jini.core.constraint.Confidentiality;
import net.jini.core.constraint.ConnectionAbsoluteTime;
import net.jini.core.constraint.InvocationConstraint;
import net.jini.core.constraint.InvocationConstraints;
import net.jini.core.constraint.MarshallingFormat;
import net.jini.core.constraint.MethodConstraints;
import net.jini.core.constraint.RemoteMethodControl;
import net.jini.core.event.EventRegistration;
import net.jini.core.event.RemoteEvent;
import net.jini.core.event.RemoteEventListener;
import net.jini.core.lookup.ServiceRegistrar;
import net.jini.core.lookup.ServiceTemplate;
import net.jini.discovery.DiscoveryEvent;
import net.jini.discovery.DiscoveryListener;
import net.jini.discovery.DiscoveryManagement;
import net.jini.io.MarshalledInstance;
import net.jini.io.UnsupportedConstraintException;
import net.jini.jeri.AtomicDerILFactory;
import net.jini.jeri.AtomicILFactory;
import net.jini.jeri.InvocationLayerFactory;
import net.jini.jeri.BasicJeriExporter;
import net.jini.jeri.Endpoint;
import net.jini.jeri.OutboundRequestIterator;
import net.jini.jeri.ServerEndpoint;
import net.jini.jeri.tcp.TcpServerEndpoint;
import net.jini.lookup.LookupCache;
import net.jini.lookup.SafeServiceRegistrar;
import net.jini.security.BasicProxyPreparer;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.PutArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;
import org.apache.river.reggie.proxy.Registrar;
import org.junit.After;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * A real transient Reggie over loopback JERI/TCP. The endpoint of the
 * registrar's stub records the constraints every outgoing request is made
 * under, which is what the transport is asked to satisfy.
 *
 * <p>Most tests export the registrar with the atomic JOSS invocation layer:
 * the DER layer cannot yet return the {@code Object[]} that {@code lookUp}
 * answers with. The reply to {@code notiFy} is not asserted: the event lease it
 * carries does not yet decode. Both are apart from what a call goes out under.
 */
public class RegistrarClientConstraintsLiveTest {

    /** The recorded requests of the registrar's stub, in order. */
    static final List<InvocationConstraints> SENT =
            new CopyOnWriteArrayList<InvocationConstraints>();

    /** The stub's endpoint; serialized, because stubs go back to the client. */
    @AtomicSerial
    public static final class RecordingEndpoint implements Endpoint, Serializable {
        private static final long serialVersionUID = 1L;
        private final Endpoint delegate;

        public static SerialForm[] serialForm() {
            return new SerialForm[] {new SerialForm("delegate", Endpoint.class)};
        }

        public static void serialize(PutArg arg, RecordingEndpoint e) throws IOException {
            arg.put("delegate", e.delegate);
            arg.writeArgs();
        }

        RecordingEndpoint(Endpoint delegate) {
            this.delegate = delegate;
        }

        public RecordingEndpoint(GetArg arg) throws IOException, ClassNotFoundException {
            this(arg.get("delegate", null, Endpoint.class));
        }

        @Override
        public OutboundRequestIterator newRequest(InvocationConstraints constraints) {
            SENT.add(constraints);
            return delegate.newRequest(constraints);
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof RecordingEndpoint
                    && delegate.equals(((RecordingEndpoint) o).delegate);
        }

        @Override
        public int hashCode() {
            return delegate.hashCode();
        }
    }

    private static ServerEndpoint recording(final ServerEndpoint delegate) {
        return new ServerEndpoint() {
            @Override
            public Endpoint enumerateListenEndpoints(ListenContext context) throws IOException {
                return new RecordingEndpoint(delegate.enumerateListenEndpoints(context));
            }

            @Override
            public InvocationConstraints checkConstraints(InvocationConstraints constraints)
                    throws UnsupportedConstraintException {
                return delegate.checkConstraints(constraints);
            }
        };
    }

    private static Configuration configuration(final String component,
            final Map<String, Object> entries) {
        return new AbstractConfiguration() {
            @Override
            protected <T> Object getEntryInternal(String c, String name, Class<T> type,
                    Object data) throws ConfigurationException {
                if (component.equals(c) && entries.containsKey(name)) {
                    return entries.get(name);
                }
                throw new NoSuchEntryException(name);
            }
        };
    }

    private TransientRegistrarImpl reggie;

    /** Starts a registrar; a born-DER one takes the DER invocation layer. */
    private RemoteMethodControl startReggie(boolean der) throws Exception {
        ClassLoader loader = Registrar.class.getClassLoader();
        InvocationLayerFactory layer = der ? new AtomicDerILFactory(null, null, loader)
                : new AtomicILFactory(null, null, loader);
        Map<String, Object> entries = new HashMap<String, Object>();
        entries.put("serverExporter", new BasicJeriExporter(
                recording(TcpServerEndpoint.getInstance("127.0.0.1", 0)), layer));
        entries.put("multicastInterfaces", new NetworkInterface[0]);
        entries.put("useDerForEntries", Boolean.valueOf(der));
        reggie = new TransientRegistrarImpl(
                configuration("org.apache.river.reggie", entries), null);
        reggie.start();
        return (RemoteMethodControl) reggie.getServiceProxy();
    }

    @After
    public void stopReggie() throws Exception {
        if (reggie != null) {
            reggie.destroy();
        }
    }

    private static final ServiceTemplate ANY = new ServiceTemplate(null, null, null);

    public interface NoSuchService {
    }

    /** Nothing matches, so no bootstrap proxy comes back to be called in turn. */
    private static final ServiceTemplate NONE =
            new ServiceTemplate(null, new Class<?>[] {NoSuchService.class}, null);

    private static InvocationConstraints require(InvocationConstraint c) {
        return new InvocationConstraints(c, null);
    }

    /**
     * A distinct, satisfiable constraint for each of the two methods. Absolute
     * times reach the endpoint unchanged; relative ones are converted first.
     */
    private static final InvocationConstraints LOOKUP =
            require(new ConnectionAbsoluteTime(4102444800001L));
    private static final InvocationConstraints NOTIFY =
            require(new ConnectionAbsoluteTime(4102444800002L));

    private static MethodConstraints constraints(InvocationConstraints lookUp,
            InvocationConstraints notiFy) {
        return new BasicMethodConstraints(new BasicMethodConstraints.MethodDesc[] {
            new BasicMethodConstraints.MethodDesc("lookUp",
                    new Class<?>[] {ServiceTemplate.class, int.class}, lookUp),
            new BasicMethodConstraints.MethodDesc("notiFy",
                    new Class<?>[] {ServiceTemplate.class, int.class,
                        RemoteEventListener.class, MarshalledInstance.class, long.class},
                    notiFy)
        });
    }

    /**
     * Sends notiFy. The caller asserts what the request went out under, so a
     * reply that fails to decode is passed over; a refusal of the constraints
     * still fails the test.
     */
    private static void send(SafeServiceRegistrar registrar) throws Exception {
        try {
            notiFy(registrar);
        } catch (Exception e) {
            for (Throwable cause = e; cause != null; cause = cause.getCause()) {
                if (cause instanceof UnsupportedConstraintException) {
                    throw e;
                }
            }
        }
    }

    private static EventRegistration notiFy(SafeServiceRegistrar registrar) throws Exception {
        BasicJeriExporter exporter = new BasicJeriExporter(
                TcpServerEndpoint.getInstance("127.0.0.1", 0),
                new AtomicILFactory(null, null, RemoteEventListener.class.getClassLoader()));
        RemoteEventListener listener = new RemoteEventListener() {
            @Override
            public void notify(RemoteEvent event) {
            }
        };
        return registrar.notiFy(ANY, ServiceRegistrar.TRANSITION_NOMATCH_MATCH,
                (RemoteEventListener) exporter.export(listener), null, 60000L);
    }

    @Test
    public void lookUpAndNotiFyLeaveWithTheClientsConstraints() throws Exception {
        SafeServiceRegistrar registrar = (SafeServiceRegistrar)
                startReggie(false).setConstraints(constraints(LOOKUP, NOTIFY));
        SENT.clear();
        registrar.lookUp(ANY, 5);
        assertEquals(Collections.singletonList(LOOKUP), SENT);
        SENT.clear();
        send(registrar);
        assertEquals(Collections.singletonList(NOTIFY), SENT);
    }

    /**
     * A born-DER registrar's own constraint, a DER payload, applies to notiFy
     * too, and the DER layer meets it.
     */
    @Test
    public void aBornDerRegistrarsNotiFyRequiresDer() throws Exception {
        SafeServiceRegistrar registrar = (SafeServiceRegistrar) startReggie(true);
        SENT.clear();
        send(registrar);
        assertEquals(Collections.singletonList(require(MarshallingFormat.ATOMIC_DER)), SENT);
    }

    private static void assertRefused(Throwable t) {
        for (Throwable cause = t; cause != null; cause = cause.getCause()) {
            if (cause instanceof UnsupportedConstraintException) {
                return;
            }
        }
        throw new AssertionError("not refused for its constraints", t);
    }

    @Test
    public void aConstraintThatTcpCannotMeetIsRefused() throws Exception {
        InvocationConstraints secret = require(Confidentiality.YES);
        SafeServiceRegistrar registrar = (SafeServiceRegistrar)
                startReggie(false).setConstraints(constraints(secret, secret));
        try {
            registrar.lookUp(ANY, 5);
            fail("lookUp went out in the clear");
        } catch (IOException e) {
            assertRefused(e);
        }
        try {
            notiFy(registrar);
            fail("notiFy went out in the clear");
        } catch (IOException e) {
            assertRefused(e);
        }
        // A method the client left unconstrained is unaffected.
        registrar.lookup(ANY);
    }

    /** Hands one registrar to its listeners and notes what is discarded. */
    private static final class OneRegistrar implements DiscoveryManagement {
        final List<ServiceRegistrar> discarded = new CopyOnWriteArrayList<ServiceRegistrar>();
        private final ServiceRegistrar registrar;

        OneRegistrar(Object registrar) {
            this.registrar = (ServiceRegistrar) registrar;
        }

        @Override
        public void addDiscoveryListener(DiscoveryListener listener) {
            listener.discovered(new DiscoveryEvent(this, getRegistrars()));
        }

        @Override
        public void removeDiscoveryListener(DiscoveryListener listener) {
        }

        @Override
        public ServiceRegistrar[] getRegistrars() {
            return new ServiceRegistrar[] {registrar};
        }

        @Override
        public void discard(ServiceRegistrar proxy) {
            discarded.add(proxy);
        }

        @Override
        public void terminate() {
        }
    }

    private static ServiceDiscoveryManagerImpl discoveryManager(DiscoveryManagement discovery,
            MethodConstraints constraints) throws Exception {
        Map<String, Object> entries = new HashMap<String, Object>();
        entries.put("registrarPreparer", new BasicProxyPreparer(false, constraints, null));
        return new ServiceDiscoveryManagerImpl(discovery, null,
                configuration("net.jini.lookup.ServiceDiscoveryManager", entries));
    }

    @Test
    public void serviceDiscoveryManagerSendsTheClientsConstraints() throws Exception {
        ServiceDiscoveryManagerImpl sdm = discoveryManager(
                new OneRegistrar(startReggie(false)), constraints(LOOKUP, NOTIFY));
        try {
            SENT.clear();
            sdm.lookup(NONE, null);
            assertEquals(Collections.singletonList(LOOKUP), SENT);

            SENT.clear();
            LookupCache cache = sdm.createLookupCache(NONE, null, null);
            // The cache registers for events, then takes its snapshot, on its own
            // threads; a failed registration may stop it before the snapshot.
            long deadline = System.currentTimeMillis() + 30000L;
            while (!SENT.contains(NOTIFY)
                    && System.currentTimeMillis() < deadline) {
                Thread.sleep(50L);
            }
            List<InvocationConstraints> sent = new ArrayList<InvocationConstraints>(SENT);
            assertTrue(sent.toString(), sent.contains(NOTIFY));
            assertTrue(sent.toString(), Arrays.asList(LOOKUP, NOTIFY).containsAll(sent));
            cache.terminate();
        } finally {
            sdm.terminate();
        }
    }

    @Test
    public void serviceDiscoveryManagerDiscardsARegistrarItCannotCallSecurely()
            throws Exception {
        InvocationConstraints secret = require(Confidentiality.YES);
        OneRegistrar discovery = new OneRegistrar(startReggie(false));
        ServiceDiscoveryManagerImpl sdm =
                discoveryManager(discovery, constraints(secret, secret));
        try {
            assertNull(sdm.lookup(ANY, null));
            assertTrue(discovery.discarded.toString(), !discovery.discarded.isEmpty());
        } finally {
            sdm.terminate();
        }
    }
}
