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
package au.net.zeus.jgdms.der.object;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import au.net.zeus.jgdms.der.DerException;
import au.net.zeus.jgdms.der.DerWriter;
import au.net.zeus.jgdms.der.getarg.ResolutionContext;
import au.net.zeus.jgdms.der.schema.AtomicSerialSchemaRecord;
import au.net.zeus.jgdms.der.schema.SchemaChain;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.river.api.io.AtomicSerial;
import org.junit.jupiter.api.Test;

/**
 * Companion to {@link RefusedClassIsNotInitialisedTest} for the other class-by-name sites in
 * {@code der.object}: a class the peer names and the decoder refuses must not have had its
 * static initialiser run.
 *
 * <ul>
 *   <li>{@code ObjectCodec.decodeNestedArray}: the array component class the wire names.</li>
 *   <li>{@code ProxyWireSupport.resolveTolerant}: each proxy interface name, refused when the
 *       name is not an interface, and refused when the proxy does not fit the declared type.</li>
 *   <li>{@code ObjectCodec.decodeHierarchy}, the TOP-LEVEL decode (the public entry, the first
 *       {@code loadClass(constructClassName, ...)}). The nested decode, the other one, is
 *       {@code RefusedClassIsNotInitialisedTest}.</li>
 * </ul>
 *
 * <p>No bytes of an encoded instance are involved: the names are passed as text and the
 * schema chain is built from the probe's NAME, as {@code MarshalledInstanceGateOrderTest}
 * does, so nothing here initialises a probe before the assertion. Each probe has its own flag
 * and is used by one test, since a class initialises once per JVM.
 */
class RefusedWireNamedClassIsNotInitialisedTest {

    /** Written by the probes' static initialisers. Kept outside them so reading it loads no probe. */
    static final class InitLog {
        static final AtomicBoolean ARRAY_COMPONENT = new AtomicBoolean(false);
        static final AtomicBoolean PROXY_NOT_INTERFACE = new AtomicBoolean(false);
        static final AtomicBoolean PROXY_INTERFACE = new AtomicBoolean(false);
        static final AtomicBoolean TOP_LEVEL = new AtomicBoolean(false);

        private InitLog() {
        }

        static boolean mark(AtomicBoolean flag) {
            flag.set(true);
            return true;
        }
    }

    public interface Unrelated {
    }

    public static final class ProbArrayComponent {
        static {
            InitLog.ARRAY_COMPONENT.set(true);
        }
    }

    /** Named as a proxy interface; it is a class. */
    public static final class ProbProxyNotInterface {
        static {
            InitLog.PROXY_NOT_INTERFACE.set(true);
        }
    }

    /** An interface with a non-constant field, so that initialising it runs {@link InitLog#mark}. */
    public interface ProbProxyInterface {
        boolean INIT = InitLog.mark(InitLog.PROXY_INTERFACE);
    }

    /** An {@code @AtomicSerial} class with no fields and a static initialiser. */
    @AtomicSerial
    public static final class ProbTopLevel {
        static {
            InitLog.TOP_LEVEL.set(true);
        }

        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[0];
        }

        public static void serialize(AtomicSerial.PutArg arg, ProbTopLevel o) throws IOException {
            arg.writeArgs();
        }

        public ProbTopLevel(AtomicSerial.GetArg arg) throws IOException {
        }
    }

    private static final ClassLoader LOADER = RefusedWireNamedClassIsNotInitialisedTest.class.getClassLoader();

    private static void initialise(Class<?> probe) throws ClassNotFoundException {
        Class.forName(probe.getName(), true, LOADER);
    }

    @Test
    void aNamedArrayComponentRefusedForTheDeclaredTypeIsNotInitialised() throws Exception {
        assertFalse(InitLog.ARRAY_COMPONENT.get(), "precondition: the probe is not initialised");
        String name = ProbArrayComponent.class.getName();
        byte[] noElements = DerWriter.writeSequence(List.of());

        DerException e = assertThrows(DerException.class, () -> ObjectCodec.decodeNestedArray(
                noElements, name, Unrelated.class, 0, null, ResolutionContext.NONE));
        assertTrue(e.getMessage().contains("the wire names component class " + name
                + ", which is not assignable to the declared component type " + Unrelated.class.getName()),
                e.getMessage());
        assertFalse(InitLog.ARRAY_COMPONENT.get(),
                "a component class refused for the declared type must not have its static initialiser run");

        // Control: the probe does record an initialisation when the class is initialised.
        initialise(ProbArrayComponent.class);
        assertTrue(InitLog.ARRAY_COMPONENT.get(), "control: initialising the probe sets the flag");
    }

    @Test
    void aProxyInterfaceNameThatIsNotAnInterfaceIsRefusedWithoutBeingInitialised() throws Exception {
        assertFalse(InitLog.PROXY_NOT_INTERFACE.get(), "precondition: the probe is not initialised");
        String name = ProbProxyNotInterface.class.getName();

        DerException e = assertThrows(DerException.class, () -> ProxyWireSupport.resolveTolerant(
                new String[] {name}, ResolutionContext.NONE, Object.class, c -> {
                    throw new AssertionError("the permission gate must not be asked");
                }));
        assertTrue(e.getMessage().contains("\"" + name + "\" is not an interface"), e.getMessage());
        assertFalse(InitLog.PROXY_NOT_INTERFACE.get(),
                "a name refused as not an interface must not have its static initialiser run");

        initialise(ProbProxyNotInterface.class);
        assertTrue(InitLog.PROXY_NOT_INTERFACE.get(), "control: initialising the probe sets the flag");
    }

    @Test
    void aProxyInterfaceThatDoesNotFitTheDeclaredTypeIsRefusedWithoutBeingInitialised() throws Exception {
        assertFalse(InitLog.PROXY_INTERFACE.get(), "precondition: the probe is not initialised");
        String name = ProbProxyInterface.class.getName();

        DerException e = assertThrows(DerException.class, () -> ProxyWireSupport.resolveTolerant(
                new String[] {name}, ResolutionContext.NONE, Unrelated.class, c -> {
                    throw new AssertionError("the permission gate must not be asked");
                }));
        assertTrue(e.getMessage().contains("is not admissible where " + Unrelated.class.getName()
                + " is expected"), e.getMessage());
        assertFalse(InitLog.PROXY_INTERFACE.get(),
                "an interface refused for the declared type must not have its static initialiser run");

        initialise(ProbProxyInterface.class);
        assertTrue(InitLog.PROXY_INTERFACE.get(), "control: initialising the probe sets the flag");
    }

    @Test
    void aTopLevelConstructClassRefusedForItsSlotIsNotInitialised() throws Exception {
        assertFalse(InitLog.TOP_LEVEL.get(), "precondition: the probe is not initialised");
        SchemaChain.Result chain = SchemaChain.linkAndGetLeafDigest(List.of(
                new AtomicSerialSchemaRecord(ProbTopLevel.class.getName(), List.of())));
        byte[] payload = DerWriter.writeSequence(List.of(DerWriter.writeSequence(List.of())));

        DerException e = assertThrows(DerException.class, () -> ObjectCodec.decodeHierarchy(
                Unrelated.class, chain, payload, null, ResolutionContext.NONE, (byte[]) null));
        assertTrue(e.getMessage().contains("the chain's construct class '" + ProbTopLevel.class.getName()
                + "' is not admissible into a slot declared '" + Unrelated.class.getName() + "'"),
                e.getMessage());
        assertFalse(InitLog.TOP_LEVEL.get(),
                "a top-level class refused for its slot must not have its static initialiser run");

        // Control, same chain and payload: admitted in a slot that bounds nothing, so the probe
        // does record an initialisation and the hand-built chain is a valid one.
        Object back = ObjectCodec.decodeHierarchy(
                Object.class, chain, payload, null, ResolutionContext.NONE, (byte[]) null);
        assertTrue(back instanceof ProbTopLevel, "control: the chain decodes as the probe");
        assertTrue(InitLog.TOP_LEVEL.get(), "control: an admitted class is initialised");
    }
}
