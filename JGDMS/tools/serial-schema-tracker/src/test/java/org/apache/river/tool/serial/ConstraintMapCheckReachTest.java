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
package org.apache.river.tool.serial;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.rmi.Remote;
import java.rmi.RemoteException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import net.jini.core.constraint.MethodConstraints;
import net.jini.core.constraint.RemoteMethodControl;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/**
 * The ways a proxy can reach its server that {@link ConstraintMapCheck} follows,
 * and the ones it does not. A test named {@code knownLimit...} pins a miss: it
 * passes while the check reports nothing for a proxy that does make a call no
 * map constrains, and must be turned round when that limit is closed.
 */
public class ConstraintMapCheckReachTest {

    public interface Server extends Remote {
        void a() throws RemoteException;

        void b() throws RemoteException;
    }

    /** The client-side interface of the wrong-key fixture. */
    public interface Client {
        void x() throws RemoteException;

        void y() throws RemoteException;
    }

    public interface Action {
        void run() throws RemoteException;
    }

    static Method[] map(String... names) {
        Method[] map = new Method[names.length * 2];
        try {
            for (int i = 0; i < names.length; i++) {
                map[2 * i] = map[2 * i + 1] = Server.class.getMethod(names[i]);
            }
        } catch (NoSuchMethodException e) {
            throw new AssertionError(e);
        }
        return map;
    }

    /* 1. a call from a lambda body */
    static class ViaLambda {
        static final Method[] MAP = map("a");
        Server server;

        void a() throws RemoteException {
            server.a();
        }

        Action b() {
            return () -> server.b();
        }
    }

    /* 2. a call from a static method of another class, stub passed as argument */
    static class StaticHelper {
        static void call(Server s) throws RemoteException {
            s.b();
        }
    }

    static class ViaStaticHelper {
        static final Method[] MAP = map("a");
        Server server;

        void a() throws RemoteException {
            server.a();
        }

        void b() throws RemoteException {
            StaticHelper.call(server);
        }
    }

    /* 3. a helper the proxy creates; the stub is an argument, not a field */
    static class ArgHelper {
        void call(Server s) throws RemoteException {
            s.b();
        }
    }

    static class ViaArgHelper {
        static final Method[] MAP = map("a");
        Server server;

        void a() throws RemoteException {
            server.a();
        }

        void b() throws RemoteException {
            new ArgHelper().call(server);
        }
    }

    /* 4. a helper the proxy creates that keeps the stub under a wider type */
    static class LooseHelper {
        final Remote stub;

        LooseHelper(Remote stub) {
            this.stub = stub;
        }

        void run() throws RemoteException {
            ((Server) stub).b();
        }
    }

    static class ViaLooseHelper {
        static final Method[] MAP = map("a");
        Server server;

        void a() throws RemoteException {
            server.a();
        }

        void b() throws RemoteException {
            new LooseHelper(server).run();
        }
    }

    /* 5. a call from a default method of an interface the proxy implements */
    public interface Ops {
        Server server();

        default void b() throws RemoteException {
            server().b();
        }
    }

    static class ViaDefault implements Ops {
        static final Method[] MAP = map("a");
        Server server;

        @Override
        public Server server() {
            return server;
        }

        void a() throws RemoteException {
            server.a();
        }
    }

    /* 6. a call from a superclass */
    static class Base {
        Server server;

        void b() throws RemoteException {
            server.b();
        }
    }

    static class Sub extends Base {
        static final Method[] MAP = map("a");

        void a() throws RemoteException {
            server.a();
        }
    }

    /* 7. two stubs, two maps; b() goes through the stub whose map lacks it */
    static class TwoStubs {
        static final Method[] MAP1 = map("a", "b");
        static final Method[] MAP2 = map("a");
        Server server;
        Server server2;

        void a() throws RemoteException {
            server.a();
            server2.a();
        }

        void b() throws RemoteException {
            server2.b();
        }
    }

    /* 8. a proxy with a stub and no map at all, beside a healthy one */
    static class Healthy {
        static final Method[] MAP = map("a");
        Server server;

        void a() throws RemoteException {
            server.a();
        }
    }

    /* A pass-through proxy has no map: constraints go to the stub as given,
       so a constraint written for a client method reaches only the server
       method of the same name and parameters. */
    abstract static class PassThroughBase implements RemoteMethodControl {
        @Override
        public RemoteMethodControl setConstraints(MethodConstraints constraints) {
            return this;
        }

        @Override
        public MethodConstraints getConstraints() {
            return null;
        }
    }

    static class NoMap extends PassThroughBase {
        Server server;

        public void renamed() throws RemoteException {
            server.b();
        }
    }

    public interface ClientB {
        void b() throws RemoteException;
    }

    static class SameName extends PassThroughBase implements ClientB {
        Server server;

        @Override
        public void b() throws RemoteException {
            server.b();
        }
    }

    static class NotConstrainable {
        Server server;

        public void renamed() throws RemoteException {
            server.b();
        }
    }

    /* A stub held as Remote and called through a cast to an interface that is
       not Remote, as the lib-dl AdminProxy does. */
    public interface Plain {
        void b() throws RemoteException;
    }

    static class ViaCast extends PassThroughBase {
        Remote server;

        public void renamed() throws RemoteException {
            ((Plain) server).b();
        }
    }

    static class OnAPeer {
        static final Method[] MAP = map("a");
        Server server;

        void a() throws RemoteException {
            server.a();
        }

        void b(Server peer) throws RemoteException {
            peer.b();
        }
    }

    /* 9. every server call is a map VALUE, but y()'s call is keyed by x() */
    static class WrongKey implements Client {
        static final Method[] MAP = wrongKey();
        Server server;

        private static Method[] wrongKey() {
            try {
                Method x = Client.class.getMethod("x");
                return new Method[] {
                    x, Server.class.getMethod("a"),
                    x, Server.class.getMethod("b")};
            } catch (NoSuchMethodException e) {
                throw new AssertionError(e);
            }
        }

        @Override
        public void x() throws RemoteException {
            server.a();
        }

        @Override
        public void y() throws RemoteException {
            server.b();
        }
    }

    private static List<String> failures(Class<?>... fixtures) throws IOException {
        return result(fixtures).failures;
    }

    private static ConstraintMapCheck.Result result(Class<?>... fixtures)
            throws IOException {
        List<byte[]> bytes = new ArrayList<byte[]>();
        for (Class<?> c : fixtures) {
            String name = c.getName();
            name = name.substring(name.lastIndexOf('.') + 1);
            try (InputStream in = c.getResourceAsStream(
                    new StringBuilder(name).append(".class").toString())) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                for (int n = in.read(buffer); n > 0; n = in.read(buffer)) {
                    out.write(buffer, 0, n);
                }
                bytes.add(out.toByteArray());
            }
        }
        return ConstraintMapCheck.check(bytes,
                ConstraintMapCheckReachTest.class.getClassLoader());
    }

    private static List<String> unmapped(Class<?> proxy) {
        return Arrays.asList(new StringBuilder(proxy.getName())
                .append(" calls server methods that no method map names: [b()]").toString());
    }

    private static final List<String> NOTHING = Collections.emptyList();

    @Test
    public void followsALambda() throws IOException {
        assertEquals(unmapped(ViaLambda.class), failures(ViaLambda.class));
    }

    @Test
    public void followsAStaticHelperGivenTheStub() throws IOException {
        assertEquals(unmapped(ViaStaticHelper.class),
                failures(ViaStaticHelper.class, StaticHelper.class));
    }

    @Test
    public void followsAHelperMethodGivenTheStub() throws IOException {
        assertEquals(unmapped(ViaArgHelper.class),
                failures(ViaArgHelper.class, ArgHelper.class));
    }

    @Test
    public void followsAHelperBuiltWithTheStubUnderAWiderRemoteType() throws IOException {
        assertEquals(unmapped(ViaLooseHelper.class),
                failures(ViaLooseHelper.class, LooseHelper.class));
    }

    @Test
    public void followsADefaultMethod() throws IOException {
        assertEquals(unmapped(ViaDefault.class), failures(ViaDefault.class, Ops.class));
    }

    @Test
    public void followsAScannedSuperclass() throws IOException {
        assertEquals(unmapped(Sub.class), failures(Sub.class, Base.class));
    }

    @Test
    public void failsOnASuperclassOutsideTheScan() throws IOException {
        assertEquals(Arrays.asList(new StringBuilder(Sub.class.getName()).append(" extends ")
                .append(Base.class.getName())
                .append(", which was not scanned: its server calls cannot be checked")
                .toString()), failures(Sub.class));
    }

    @Test
    public void knownLimitSecondStubWithTheWrongMap() throws IOException {
        assertEquals(NOTHING, failures(TwoStubs.class));
    }

    @Test
    public void failsOnAPassThroughProxyThatRenamesACall() throws IOException {
        assertEquals(Arrays.asList(new StringBuilder(NoMap.class.getName())
                .append(" has no method map and calls server methods whose name and")
                .append(" parameters it does not expose: [b()]").toString()),
                failures(Healthy.class, NoMap.class, PassThroughBase.class));
    }

    @Test
    public void passesAPassThroughProxyCallingWhatItExposes() throws IOException {
        ConstraintMapCheck.Result result = result(Healthy.class, SameName.class,
                PassThroughBase.class);
        assertEquals(NOTHING, result.failures);
        assertEquals(Collections.singleton("b()"),
                result.proxies.get(SameName.class.getName()).calls);
    }

    @Test
    public void knownLimitStubHolderWithoutRemoteMethodControl() throws IOException {
        assertEquals(NOTHING, failures(Healthy.class, NotConstrainable.class));
    }

    @Test
    public void knownLimitStubCastToAnInterfaceThatIsNotRemote() throws IOException {
        assertEquals(NOTHING, failures(Healthy.class, ViaCast.class, PassThroughBase.class));
    }

    @Test
    public void knownFalseAlarmCallOnAnotherObjectOfTheStubType() throws IOException {
        assertEquals(unmapped(OnAPeer.class), failures(OnAPeer.class));
    }

    @Test
    public void knownLimitCallKeyedByAnotherClientMethod() throws IOException {
        assertEquals(NOTHING, failures(WrongKey.class));
    }
}
