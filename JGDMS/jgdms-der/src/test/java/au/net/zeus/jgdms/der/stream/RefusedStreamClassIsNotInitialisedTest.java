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
package au.net.zeus.jgdms.der.stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import au.net.zeus.jgdms.der.DerWriter;
import au.net.zeus.jgdms.der.Tag;
import au.net.zeus.jgdms.der.getarg.ResolutionContext;
import au.net.zeus.jgdms.der.marshal.MarshalledInstanceRecord;
import au.net.zeus.jgdms.der.schema.AtomicSerialSchemaRecord;
import au.net.zeus.jgdms.der.schema.SchemaChain;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.river.api.io.AtomicSerial;
import org.junit.jupiter.api.Test;

/**
 * The two {@code resolution.loadClass(leafClassName)} sites of {@code DerObjectStreamCodec}: a
 * record item's class, and the handler of an {@code [8]} proxy item that was narrowed (an
 * interface the receiver cannot resolve was dropped, so the handler is decoded with the original
 * wire bytes injected). A class the peer names and the decoder refuses must not have had its
 * static initialiser run.
 *
 * <p>Encoding an instance initialises its class, which would hide the effect under test. Each
 * case therefore encodes a twin whose name has the same length and rewrites the name in the
 * bytes, so the probe class is first touched by the decoder. Each probe has its own flag and is
 * used by one test, since a class initialises once per JVM.
 */
class RefusedStreamClassIsNotInitialisedTest {

    /** Written by the probes' static initialisers. Kept outside them so reading it loads no probe. */
    static final class InitLog {
        static final AtomicBoolean RECORD = new AtomicBoolean(false);
        static final AtomicBoolean HANDLER = new AtomicBoolean(false);

        private InitLog() {
        }
    }

    public interface Unrelated {
    }

    public interface IfaceA {
        String a();
    }

    public interface IfaceB {
        String b();
    }

    // ---- site: a record item (decodeAtomicRecord) ------------------------------------------

    /** Encoded in place of {@link ProbRec}: same serial form, name of the same length. */
    @AtomicSerial
    public static final class TwinRec {
        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {new AtomicSerial.SerialForm("text", String.class)};
        }

        public static void serialize(AtomicSerial.PutArg arg, TwinRec o) throws IOException {
            arg.put("text", o.text);
            arg.writeArgs();
        }

        private final String text;

        public TwinRec(String text) {
            this.text = text;
        }

        public TwinRec(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            this.text = (String) arg.get("text", null);
        }
    }

    /** An {@code @AtomicSerial} class with a static initialiser. */
    @AtomicSerial
    public static final class ProbRec {
        static {
            InitLog.RECORD.set(true);
        }

        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {new AtomicSerial.SerialForm("text", String.class)};
        }

        public static void serialize(AtomicSerial.PutArg arg, ProbRec o) throws IOException {
            arg.put("text", o.text);
            arg.writeArgs();
        }

        private final String text;

        public ProbRec(String text) {
            this.text = text;
        }

        public ProbRec(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            this.text = (String) arg.get("text", null);
        }
    }

    // ---- site: the handler of a narrowed [8] proxy (decodeProxyHandler) --------------------

    /** The handler that is encoded, in place of {@link ProbHH}. */
    @AtomicSerial
    public static final class TwinHH implements InvocationHandler {
        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {new AtomicSerial.SerialForm("text", String.class)};
        }

        public static void serialize(AtomicSerial.PutArg arg, TwinHH o) throws IOException {
            arg.put("text", o.text);
            arg.writeArgs();
        }

        private final String text;

        public TwinHH(String text) {
            this.text = text;
        }

        public TwinHH(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            this.text = (String) arg.get("text", null);
        }

        @Override
        public Object invoke(Object proxy, Method m, Object[] args) {
            return "ok";
        }
    }

    /** Named where an {@code InvocationHandler} is required; it is not one. */
    public static final class ProbHH {
        static {
            InitLog.HANDLER.set(true);
        }

        private ProbHH() {
        }
    }

    /** Cannot resolve {@link IfaceB}, so a proxy of A and B is narrowed to A. */
    private static final class BlockingLoader extends ClassLoader {
        BlockingLoader() {
            super(RefusedStreamClassIsNotInitialisedTest.class.getClassLoader());
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.equals(IfaceB.class.getName())) {
                throw new ClassNotFoundException(name + " deliberately unresolvable");
            }
            return super.loadClass(name, resolve);
        }
    }

    private static final String OUTER = RefusedStreamClassIsNotInitialisedTest.class.getName();

    /** The twin's bytes with every occurrence of its class name replaced by the probe's. */
    private static byte[] renamed(byte[] bytes, String twin, String probe) {
        byte[] from = (OUTER + "$" + twin).getBytes(StandardCharsets.UTF_8);
        byte[] to = (OUTER + "$" + probe).getBytes(StandardCharsets.UTF_8);
        assertTrue(from.length == to.length, "the two names must be the same length");
        byte[] out = bytes.clone();
        int replaced = 0;
        for (int i = 0; i + from.length <= out.length; i++) {
            boolean match = true;
            for (int j = 0; j < from.length && match; j++) {
                match = out[i + j] == from[j];
            }
            if (match) {
                System.arraycopy(to, 0, out, i, to.length);
                replaced++;
            }
        }
        assertTrue(replaced > 0, "the encoding must carry the class name");
        return out;
    }

    private static final Tag CTX_ATOMIC = new Tag(Tag.CLASS_CONTEXT, true, 1);
    private static final Tag CTX_PROXY = new Tag(Tag.CLASS_CONTEXT, true, 8);

    /** The stream's version octet, which precedes the first item. */
    private static final int VERSION_OCTET_LENGTH = 3;

    private static byte[] cat(byte[]... parts) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] p : parts) {
            o.writeBytes(p);
        }
        return o.toByteArray();
    }

    private static byte[] write(Object o) throws IOException {
        DerObjectStreamCodec c = new DerObjectStreamCodec();
        c.writeObject(o);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        c.drainTo(bos);
        return bos.toByteArray();
    }

    private static Object read(byte[] bytes, ResolutionContext resolution, Class<?> expected) throws Exception {
        return read(bytes, resolution, expected, null);
    }

    /**
     * As above, with {@code contextLoader} as the thread's context loader for the read: the
     * proxy-interface resolution consults it as well as the endpoint loader (as
     * {@code ProxyRawFormInjectionChannelTest} does), so the blocked interface has to be
     * blocked there too for it to be dropped.
     */
    private static Object read(byte[] bytes, ResolutionContext resolution, Class<?> expected,
                               ClassLoader contextLoader) throws Exception {
        Thread t = Thread.currentThread();
        ClassLoader prev = t.getContextClassLoader();
        if (contextLoader != null) {
            t.setContextClassLoader(contextLoader);
        }
        try {
            DerObjectStreamCodec c = new DerObjectStreamCodec();
            c.initReader(bytes, null, resolution);
            return c.readObject(expected);
        } finally {
            t.setContextClassLoader(prev);
        }
    }

    private static String messages(Throwable t) {
        StringBuilder sb = new StringBuilder();
        for (Throwable c = t; c != null; c = c.getCause()) {
            sb.append(c.getMessage()).append(" | ");
        }
        return sb.toString();
    }

    @Test
    void aRecordItemRefusedForTheReadersTypeIsNotInitialised() throws Exception {
        byte[] bytes = renamed(write(new TwinRec("x")), "TwinRec", "ProbRec");
        assertFalse(InitLog.RECORD.get(), "building the bytes must not initialise the probe");

        Throwable t = assertThrows(Throwable.class, () -> read(bytes, ResolutionContext.NONE, Unrelated.class));
        assertTrue(messages(t).contains("record refused: ObjectCodec: a record item names class "
                + ProbRec.class.getName() + ", which is not admissible where the reader expects "
                + Unrelated.class.getName()), messages(t));
        assertFalse(InitLog.RECORD.get(),
                "a record item refused for the reader's type must not have its static initialiser run");

        // Control, same bytes: admitted where the reader bounds nothing, so the probe does
        // record an initialisation and the renamed bytes are a valid encoding.
        Object back = read(bytes, ResolutionContext.NONE, Object.class);
        assertTrue(back instanceof ProbRec, "control: the renamed bytes decode as the probe");
        assertTrue(InitLog.RECORD.get(), "control: an admitted class is initialised");
    }

    @Test
    void aNarrowedProxyHandlerRefusedAsNotAHandlerIsNotInitialised() throws Exception {
        BlockingLoader loader = new BlockingLoader();
        ResolutionContext resolution = ResolutionContext.of(loader);
        Object proxy = Proxy.newProxyInstance(RefusedStreamClassIsNotInitialisedTest.class.getClassLoader(),
                new Class<?>[] {IfaceA.class, IfaceB.class}, new TwinHH("x"));
        byte[] twinBytes = write(proxy);
        // The handler's record carries a digest of its own schema, so renaming the twin's name
        // in the bytes would be refused as a digest mismatch before the class is bounded. The
        // [8] item is built here instead: the twin's stream header, the twin's interface names,
        // and a handler record built from the probe's NAME with its own correct digest.
        SchemaChain.Result chain = SchemaChain.linkAndGetLeafDigest(List.of(
                new AtomicSerialSchemaRecord(ProbHH.class.getName(), List.of())));
        byte[] handlerRecord = MarshalledInstanceRecord.fromChain(chain,
                DerWriter.writeSequence(List.of(DerWriter.writeSequence(List.of())))).encode();
        byte[] content = cat(DerWriter.writeInteger(2),
                DerWriter.writeUtf8String(IfaceA.class.getName()),
                DerWriter.writeUtf8String(IfaceB.class.getName()),
                DerWriter.writeTlv(CTX_ATOMIC, handlerRecord));
        byte[] bytes = cat(java.util.Arrays.copyOfRange(twinBytes, 0, VERSION_OCTET_LENGTH),
                DerWriter.writeTlv(CTX_PROXY, content));
        assertFalse(InitLog.HANDLER.get(), "building the bytes must not initialise the probe");

        // Sanity: the twin's bytes take the narrowing path (IfaceB is dropped) and decode.
        Object narrowed = read(twinBytes, resolution, IfaceA.class, loader);
        assertTrue(narrowed instanceof IfaceA && !(narrowed instanceof IfaceB),
                "the proxy is narrowed to the interface the receiver can resolve");

        Throwable t = assertThrows(Throwable.class, () -> read(bytes, resolution, IfaceA.class, loader));
        assertTrue(messages(t).contains("an [8] proxy handler names class " + ProbHH.class.getName()
                + ", which is not admissible where the reader expects "
                + InvocationHandler.class.getName()), messages(t));
        assertFalse(InitLog.HANDLER.get(),
                "a proxy handler refused as not an InvocationHandler must not have its static initialiser run");

        // Control: the probe does record an initialisation when the class is initialised.
        Class.forName(ProbHH.class.getName(), true, RefusedStreamClassIsNotInitialisedTest.class.getClassLoader());
        assertTrue(InitLog.HANDLER.get(), "control: initialising the probe sets the flag");
    }
}
