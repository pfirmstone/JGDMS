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

import au.net.zeus.jgdms.der.DerWriter;
import au.net.zeus.jgdms.der.Tag;
import au.net.zeus.jgdms.der.getarg.EnumName;
import au.net.zeus.jgdms.der.getarg.ResolutionContext;
import au.net.zeus.jgdms.der.getarg.WireTypesAccessForChild;
import au.net.zeus.jgdms.der.marshal.DerMarshalInstanceInput;
import au.net.zeus.jgdms.der.marshal.MarshalledInstanceRecord;
import au.net.zeus.jgdms.der.schema.AtomicSerialSchemaRecord;
import au.net.zeus.jgdms.der.schema.SchemaChain;
import au.net.zeus.jgdms.der.stream.StreamAccessForChild;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.security.CodeSource;
import java.security.Permission;
import java.security.Policy;
import java.security.ProtectionDomain;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.DeSerializationPermission;

/**
 * Run in its own JVM by {@link DecodeUnderSecurityManagerTest}, never by the test runner: it
 * installs a real {@link SecurityManager}, which DirtyChai does not let a JVM remove again.
 *
 * <p>Argument {@code deny}: the policy grants everything except
 * {@code DeSerializationPermission("ATOMIC")} to the test classes. Argument {@code denyproxy}:
 * everything except {@code DeSerializationPermission("PROXY")}. Argument {@code grant}: the
 * policy grants everything. For each decode path it prints one line,
 * {@code CASE <name> outcome=<ok|security|other...> init=<true|false>}, where {@code init}
 * says whether the probe class's static initialiser has run (the proxy cases add
 * {@code iface=}, for the probe interface). A case that no permission governs is followed by
 * {@code CONTROL <name> init=<true|false>}, printed after the probe has been initialised on
 * purpose, to show that its flag does flip under the manager.
 *
 * <p>The ATOMIC cases run in {@code deny} and {@code grant}, the PROXY cases in
 * {@code denyproxy} and {@code grant}, and the cases no permission governs in all three.
 *
 * <p>The probe classes fit the slot they are decoded into, so nothing but the permission
 * refuses them. Their bytes are made before the manager is installed, from a twin class
 * whose name has the same length, so the decoder is the first thing to touch a probe.
 */
public final class UnderSecurityManagerChild {

    private UnderSecurityManagerChild() {
    }

    /** Written by the probes' static initialisers. Kept outside them so reading it loads no probe. */
    static final class InitLog {
        static final AtomicBoolean NESTED = new AtomicBoolean(false);
        static final AtomicBoolean STREAM = new AtomicBoolean(false);
        static final AtomicBoolean ENUM = new AtomicBoolean(false);
        static final AtomicBoolean TOP = new AtomicBoolean(false);
        static final AtomicBoolean MARSHAL = new AtomicBoolean(false);
        static final AtomicBoolean ARRAY_ELEMENT = new AtomicBoolean(false);
        static final AtomicBoolean ARRAY_EMPTY = new AtomicBoolean(false);
        static final AtomicBoolean CLASS_VALUE = new AtomicBoolean(false);
        static final AtomicBoolean CLASS_ELEMENT = new AtomicBoolean(false);
        static final AtomicBoolean RESOLVE_IFACE = new AtomicBoolean(false);
        static final AtomicBoolean STREAM_PROXY_IFACE = new AtomicBoolean(false);
        static final AtomicBoolean STREAM_PROXY_HANDLER = new AtomicBoolean(false);
        static final AtomicBoolean NESTED_PROXY_IFACE = new AtomicBoolean(false);
        static final AtomicBoolean NESTED_PROXY_HANDLER = new AtomicBoolean(false);

        static final AtomicBoolean[] ALL = {NESTED, STREAM, ENUM, TOP, MARSHAL, ARRAY_ELEMENT,
            ARRAY_EMPTY, CLASS_VALUE, CLASS_ELEMENT, RESOLVE_IFACE, STREAM_PROXY_IFACE,
            STREAM_PROXY_HANDLER, NESTED_PROXY_IFACE, NESTED_PROXY_HANDLER};

        private InitLog() {
        }

        /** The initialiser of an interface field: interfaces cannot have a static block. */
        static boolean mark(AtomicBoolean flag) {
            flag.set(true);
            return true;
        }

        static boolean any() {
            for (AtomicBoolean f : ALL) {
                if (f.get()) {
                    return true;
                }
            }
            return false;
        }
    }

    public interface Marker {
    }

    @AtomicSerial
    public static final class TwinNN {
        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {new AtomicSerial.SerialForm("text", String.class)};
        }

        public static void serialize(AtomicSerial.PutArg arg, TwinNN o) throws IOException {
            arg.put("text", o.text);
            arg.writeArgs();
        }

        private final String text;

        public TwinNN(String text) {
            this.text = text;
        }

        public TwinNN(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            this.text = (String) arg.get("text", null);
        }
    }

    @AtomicSerial
    public static final class ProbNN {
        static {
            InitLog.NESTED.set(true);
        }

        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {new AtomicSerial.SerialForm("text", String.class)};
        }

        public static void serialize(AtomicSerial.PutArg arg, ProbNN o) throws IOException {
            arg.put("text", o.text);
            arg.writeArgs();
        }

        private final String text;

        public ProbNN(String text) {
            this.text = text;
        }

        public ProbNN(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            this.text = (String) arg.get("text", null);
        }
    }

    @AtomicSerial
    public static final class TwinSS {
        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {new AtomicSerial.SerialForm("text", String.class)};
        }

        public static void serialize(AtomicSerial.PutArg arg, TwinSS o) throws IOException {
            arg.put("text", o.text);
            arg.writeArgs();
        }

        private final String text;

        public TwinSS(String text) {
            this.text = text;
        }

        public TwinSS(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            this.text = (String) arg.get("text", null);
        }
    }

    @AtomicSerial
    public static final class ProbSS {
        static {
            InitLog.STREAM.set(true);
        }

        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {new AtomicSerial.SerialForm("text", String.class)};
        }

        public static void serialize(AtomicSerial.PutArg arg, ProbSS o) throws IOException {
            arg.put("text", o.text);
            arg.writeArgs();
        }

        private final String text;

        public ProbSS(String text) {
            this.text = text;
        }

        public ProbSS(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            this.text = (String) arg.get("text", null);
        }
    }

    /** An enum that fits the declared type {@link Marker}. */
    public enum ProbEnum implements Marker {
        ONE;

        static {
            InitLog.ENUM.set(true);
        }
    }

    /** A top-level decode target: an {@code @AtomicSerial} class with no fields. Named, never encoded. */
    @AtomicSerial
    public static final class ProbTop {
        static {
            InitLog.TOP.set(true);
        }

        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[0];
        }

        public static void serialize(AtomicSerial.PutArg arg, ProbTop o) throws IOException {
            arg.writeArgs();
        }

        public ProbTop(AtomicSerial.GetArg arg) throws IOException {
        }
    }

    /** A MarshalledInstance root: as {@link ProbTop}, with a flag of its own. */
    @AtomicSerial
    public static final class ProbMarshal {
        static {
            InitLog.MARSHAL.set(true);
        }

        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[0];
        }

        public static void serialize(AtomicSerial.PutArg arg, ProbMarshal o) throws IOException {
            arg.writeArgs();
        }

        public ProbMarshal(AtomicSerial.GetArg arg) throws IOException {
        }
    }

    @AtomicSerial
    public static final class TwinAE {
        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {new AtomicSerial.SerialForm("text", String.class)};
        }

        public static void serialize(AtomicSerial.PutArg arg, TwinAE o) throws IOException {
            arg.put("text", o.text);
            arg.writeArgs();
        }

        private final String text;

        public TwinAE(String text) {
            this.text = text;
        }

        public TwinAE(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            this.text = (String) arg.get("text", null);
        }
    }

    /** The component class of an array with one element. */
    @AtomicSerial
    public static final class ProbAE {
        static {
            InitLog.ARRAY_ELEMENT.set(true);
        }

        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {new AtomicSerial.SerialForm("text", String.class)};
        }

        public static void serialize(AtomicSerial.PutArg arg, ProbAE o) throws IOException {
            arg.put("text", o.text);
            arg.writeArgs();
        }

        private final String text;

        public ProbAE(String text) {
            this.text = text;
        }

        public ProbAE(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            this.text = (String) arg.get("text", null);
        }
    }

    /** The component class of an array with no element: no constructor can run. */
    public static final class ProbArrayEmpty {
        static {
            InitLog.ARRAY_EMPTY.set(true);
        }
    }

    public static final class ProbClassValue {
        static {
            InitLog.CLASS_VALUE.set(true);
        }
    }

    public static final class ProbClassElement {
        static {
            InitLog.CLASS_ELEMENT.set(true);
        }
    }

    /** Named as a proxy interface to ProxyWireSupport.resolveTolerant. */
    public interface ProbResolveIface {
        boolean INIT = InitLog.mark(InitLog.RESOLVE_IFACE);
    }

    /** The interface of the proxy read through the object-stream codec. */
    public interface ProbPI {
        boolean INIT = InitLog.mark(InitLog.STREAM_PROXY_IFACE);
    }

    /**
     * The invocation handler of the proxy read through the object-stream codec. Its record
     * carries a digest of its own schema, so a renamed twin is refused as a digest mismatch;
     * the item is built from the probe's name instead (see {@code main}).
     */
    @AtomicSerial
    public static final class ProbPH implements InvocationHandler {
        static {
            InitLog.STREAM_PROXY_HANDLER.set(true);
        }

        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {new AtomicSerial.SerialForm("text", String.class)};
        }

        public static void serialize(AtomicSerial.PutArg arg, ProbPH o) throws IOException {
            arg.put("text", o.text);
            arg.writeArgs();
        }

        private final String text;

        public ProbPH(String text) {
            this.text = text;
        }

        public ProbPH(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            this.text = (String) arg.get("text", null);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            return null;
        }
    }

    public interface TwinQI {
    }

    /** The interface of the proxy nested in a record, read through ObjectCodec. */
    public interface ProbQI {
        boolean INIT = InitLog.mark(InitLog.NESTED_PROXY_IFACE);
    }

    @AtomicSerial
    public static final class TwinQH implements InvocationHandler {
        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {new AtomicSerial.SerialForm("text", String.class)};
        }

        public static void serialize(AtomicSerial.PutArg arg, TwinQH o) throws IOException {
            arg.put("text", o.text);
            arg.writeArgs();
        }

        private final String text;

        public TwinQH(String text) {
            this.text = text;
        }

        public TwinQH(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            this.text = (String) arg.get("text", null);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            return null;
        }
    }

    /** The invocation handler of the proxy nested in a record, read through ObjectCodec. */
    @AtomicSerial
    public static final class ProbQH implements InvocationHandler {
        static {
            InitLog.NESTED_PROXY_HANDLER.set(true);
        }

        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {new AtomicSerial.SerialForm("text", String.class)};
        }

        public static void serialize(AtomicSerial.PutArg arg, ProbQH o) throws IOException {
            arg.put("text", o.text);
            arg.writeArgs();
        }

        private final String text;

        public ProbQH(String text) {
            this.text = text;
        }

        public ProbQH(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            this.text = (String) arg.get("text", null);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            return null;
        }
    }

    /**
     * Grants everything, except the one {@link DeSerializationPermission} named by
     * {@code denied} ("ATOMIC", "PROXY" or none) to the test classes.
     */
    private static final class TestPolicy extends Policy {
        private final String denied;

        TestPolicy(String denied) {
            this.denied = denied;
        }

        // The default returns a read-only collection, and a class loader adds to what it is given.
        @Override
        public java.security.PermissionCollection getPermissions(CodeSource codesource) {
            return new java.security.Permissions();
        }

        @Override
        public java.security.PermissionCollection getPermissions(ProtectionDomain domain) {
            return new java.security.Permissions();
        }

        @Override
        public boolean implies(ProtectionDomain domain, Permission permission) {
            if (denied != null && permission instanceof DeSerializationPermission
                    && denied.equals(permission.getName())) {
                CodeSource cs = domain == null ? null : domain.getCodeSource();
                return cs == null || cs.getLocation() == null
                        || !cs.getLocation().toString().contains("test-classes");
            }
            return true;
        }
    }

    private static final String OUTER = UnderSecurityManagerChild.class.getName();

    private static byte[] renamed(byte[] bytes, String twin, String probe) {
        byte[] from = (OUTER + "$" + twin).getBytes(StandardCharsets.UTF_8);
        byte[] to = (OUTER + "$" + probe).getBytes(StandardCharsets.UTF_8);
        if (from.length != to.length) {
            throw new IllegalStateException("the two names must be the same length");
        }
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
        if (replaced == 0) {
            throw new IllegalStateException("the encoding must carry the class name");
        }
        return out;
    }

    /**
     * Runs one decode and prints its {@code CASE} line. An outcome is {@code security} only
     * when a {@link SecurityException} names {@code permission}; with no permission under test
     * ({@code null}) every {@link SecurityException} is {@code othersecurity}.
     *
     * @param iface the flag of a second probe, printed as {@code iface=}, or {@code null}
     */
    private static void run(String name, String permission, AtomicBoolean flag, AtomicBoolean iface,
                            Callable<Object> decode) {
        String outcome;
        try {
            Object o = decode.call();
            outcome = "ok:" + (o == null ? "null" : o.getClass().getSimpleName());
        } catch (Throwable t) {
            Throwable root = t;
            while (root.getCause() != null) {
                root = root.getCause();
            }
            outcome = "other:" + t + (root == t ? "" : " cause=" + root);
            for (Throwable c = t; c != null; c = c.getCause()) {
                if (c instanceof SecurityException) {
                    // Only a refusal of the permission under test counts as "security": any
                    // other SecurityException would make the deny case pass for the wrong reason.
                    String m = String.valueOf(c.getMessage());
                    outcome = permission != null && m.contains("DeSerializationPermission")
                            && m.contains("\"" + permission + "\"")
                            ? "security" : "othersecurity:" + m;
                    break;
                }
            }
        }
        System.out.println("CASE " + name + " outcome=" + outcome.replace('\n', ' ')
                + " init=" + flag.get() + (iface == null ? "" : " iface=" + iface.get()));
    }

    /**
     * For a case no permission governs: initialises the probe on purpose and prints whether its
     * flag then flipped, so the {@code init=false} of the case is not a flag that cannot move.
     */
    private static void control(String name, Class<?> probe, AtomicBoolean flag) throws Exception {
        Class.forName(probe.getName(), true, probe.getClassLoader());
        System.out.println("CONTROL " + name + " init=" + flag.get());
    }

    private static byte[] concat(byte[]... parts) {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        for (byte[] p : parts) {
            o.writeBytes(p);
        }
        return o.toByteArray();
    }

    private static byte[] element(String name) {
        return DerWriter.writeUtf8String(name);
    }

    private static byte[] emptyPayload() {
        return DerWriter.writeSequence(List.of(DerWriter.writeSequence(List.of())));
    }

    @SuppressWarnings("removal")
    public static void main(String[] args) throws Exception {
        String mode = args[0];
        boolean atomic = "deny".equals(mode) || "grant".equals(mode);
        boolean proxy = "denyproxy".equals(mode) || "grant".equals(mode);
        // The permission whose refusal counts as "security" in this mode; none for grant.
        String permission = "deny".equals(mode) ? "ATOMIC" : "denyproxy".equals(mode) ? "PROXY" : null;

        // Bytes first, while nothing is restricted: encoding touches only the twins, and a
        // class that is only named is named by its class literal, which loads and does not
        // initialise.
        byte[] nested = renamed(ObjectCodec.encodeNested(new TwinNN("x"), "s", 0), "TwinNN", "ProbNN");
        byte[] stream = renamed(StreamAccessForChild.write(new TwinSS("x")), "TwinSS", "ProbSS");
        String enumName = OUTER + "$ProbEnum";

        // (a) top level: a chain naming ProbTop, whose class fits the Object slot
        SchemaChain.Result topChain = SchemaChain.linkAndGetLeafDigest(List.of(
                new AtomicSerialSchemaRecord(ProbTop.class.getName(), List.of())));
        byte[] topPayload = emptyPayload();

        // (b) MarshalledInstance root
        MarshalledInstanceRecord marshalRecord = MarshalledInstanceRecord.fromChain(
                SchemaChain.linkAndGetLeafDigest(List.of(
                        new AtomicSerialSchemaRecord(ProbMarshal.class.getName(), List.of()))),
                emptyPayload());

        // (c) arrays: one element of a class that fits; and none, naming a class that fits
        byte[] arrayOne = DerWriter.writeSequence(List.of(
                renamed(ObjectCodec.encodeNested(new TwinAE("x"), "s", 0), "TwinAE", "ProbAE")));
        byte[] arrayNone = DerWriter.writeSequence(List.of());
        String arrayOneComponent = ProbAE.class.getName();
        String arrayNoneComponent = ProbArrayEmpty.class.getName();

        // (d) a Class value and a Class[] element, named by text
        byte[] classValue = element(ProbClassValue.class.getName());
        byte[] classArray = DerWriter.writeSequence(List.of(element(ProbClassElement.class.getName())));

        // (e) a proxy read as a stream item, and one nested in a record
        // The stream item is built by hand: the stream header, the interface name, and a handler
        // record made from the probe's NAME with its own correct digest (no field, so no value).
        MarshalledInstanceRecord handlerRecord = MarshalledInstanceRecord.fromChain(
                SchemaChain.linkAndGetLeafDigest(List.of(
                        new AtomicSerialSchemaRecord(ProbPH.class.getName(), List.of()))),
                emptyPayload());
        byte[] streamHeader = Arrays.copyOfRange(StreamAccessForChild.write(new TwinSS("x")), 0, 3);
        byte[] proxyContent = concat(DerWriter.writeInteger(1),
                DerWriter.writeUtf8String(ProbPI.class.getName()),
                DerWriter.writeTlv(new Tag(Tag.CLASS_CONTEXT, true, 1), handlerRecord.encode()));
        byte[] proxyStream = concat(streamHeader,
                DerWriter.writeTlv(new Tag(Tag.CLASS_CONTEXT, true, 8), proxyContent));
        Object nestedProxy = Proxy.newProxyInstance(UnderSecurityManagerChild.class.getClassLoader(),
                new Class<?>[] {TwinQI.class}, new TwinQH("x"));
        byte[] proxyNested = renamed(renamed(ObjectCodec.encodeNested(nestedProxy, "s", 0),
                "TwinQI", "ProbQI"), "TwinQH", "ProbQH");

        // (f) interface names handed to ProxyWireSupport.resolveTolerant
        String[] resolveNames = {ProbResolveIface.class.getName()};

        Policy.setPolicy(new TestPolicy(permission));
        System.setSecurityManager(new SecurityManager());
        System.out.println("MANAGER installed=" + (System.getSecurityManager() != null)
                + " mode=" + mode
                + " probesInitialisedBeforeDecode=" + InitLog.any());

        if (atomic) {
            run("nested", permission, InitLog.NESTED, null,
                    () -> ObjectCodec.decodeNested(nested, Object.class, 0, null, ResolutionContext.NONE));
            run("stream", permission, InitLog.STREAM, null,
                    () -> StreamAccessForChild.read(stream, Object.class));
            run("enum", permission, InitLog.ENUM, null,
                    () -> EnumName.admitNamedClass(enumName, Marker.class, ResolutionContext.NONE,
                            "a test value"));
            run("top", permission, InitLog.TOP, null,
                    () -> ObjectCodec.decodeHierarchy(Object.class, topChain, topPayload, null,
                            ResolutionContext.NONE, (byte[]) null));
            run("marshal", permission, InitLog.MARSHAL, null,
                    () -> new DerMarshalInstanceInput(new ByteArrayInputStream(marshalRecord.payloadBytes()),
                            marshalRecord.schemaBytes(), Collections.emptyList(), null, false, null)
                            .readObject(Object.class));
            run("arrayelem", permission, InitLog.ARRAY_ELEMENT, null,
                    () -> ObjectCodec.decodeNestedArray(arrayOne, arrayOneComponent, Object.class, 0,
                            null, ResolutionContext.NONE));
        }
        if (proxy) {
            run("proxy", permission, InitLog.STREAM_PROXY_HANDLER, InitLog.STREAM_PROXY_IFACE,
                    () -> StreamAccessForChild.read(proxyStream, Object.class));
            run("proxynested", permission, InitLog.NESTED_PROXY_HANDLER, InitLog.NESTED_PROXY_IFACE,
                    () -> ObjectCodec.decodeNested(proxyNested, Object.class, 0, null,
                            ResolutionContext.NONE));
        }
        // No permission governs these; the mode's permission is denied all the same.
        run("arrayempty", permission, InitLog.ARRAY_EMPTY, null,
                () -> ObjectCodec.decodeNestedArray(arrayNone, arrayNoneComponent, Object.class, 0,
                        null, ResolutionContext.NONE));
        run("classvalue", permission, InitLog.CLASS_VALUE, null,
                () -> WireTypesAccessForChild.decode(classValue, "java.lang.Class"));
        run("classarray", permission, InitLog.CLASS_ELEMENT, null,
                () -> WireTypesAccessForChild.decode(classArray, "array:java.lang.Class"));
        run("resolve", permission, InitLog.RESOLVE_IFACE, null,
                () -> ProxyWireSupport.resolveTolerant(resolveNames, ResolutionContext.NONE,
                        Object.class, c -> { }).proxyClass);
        control("arrayempty", ProbArrayEmpty.class, InitLog.ARRAY_EMPTY);
        control("classvalue", ProbClassValue.class, InitLog.CLASS_VALUE);
        control("classarray", ProbClassElement.class, InitLog.CLASS_ELEMENT);
        control("resolve", ProbResolveIface.class, InitLog.RESOLVE_IFACE);
        System.out.println("DONE");
    }
}
