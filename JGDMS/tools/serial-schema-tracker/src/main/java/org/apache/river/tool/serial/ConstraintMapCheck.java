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

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.rmi.Remote;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Fails when a constrainable proxy calls a server method that none of its
 * client-to-server method maps names. Such a call leaves the client with no
 * client constraints, while the proxy's {@code getConstraints} still reports
 * them.
 *
 * <p>Nothing here is a list kept by hand: the maps are the {@code static
 * Method[]} fields as the classes initialise them, and the calls are read from
 * the bytecode.
 *
 * <ul>
 *   <li>A <i>proxy</i> is a concrete class with a {@code Remote} interface field
 *       (its server stub) that either has a method map or implements
 *       {@code RemoteMethodControl}.</li>
 *   <li>A proxy <i>has a map</i> when its superclass chain declares one naming a
 *       method of a stub's type; every server call it makes must be named by
 *       its maps.</li>
 *   <li>A proxy with no map is a pass-through: it hands the client's constraints
 *       to the stub as given, so a constraint written for one of its methods
 *       reaches only the server method of the same name and parameters. Every
 *       server call it makes must therefore have the name and parameters of a
 *       public method of the proxy.</li>
 *   <li>Its <i>server calls</i> are the calls on those types made by the live
 *       methods of its superclass chain, of their nested classes, and of the
 *       classes those methods instantiate that hold a stub of the same type. A
 *       method overridden further down the chain is not live unless it is
 *       invoked with {@code super}. Also live: the default methods of the
 *       scanned interfaces the chain implements, and a method or constructor
 *       of another scanned class that a live method hands the stub to as an
 *       argument declared with a {@code Remote} interface type.</li>
 * </ul>
 *
 * <p>Limits (measured 2026-12-23; the first four are each pinned by a test in
 * {@code ConstraintMapCheckReachTest}). None of these is reported:
 * <ul>
 *   <li>Only the server side of a pair is compared. A client method whose
 *       server call is paired with a different client method, two crossed
 *       pairs, or a wrong client side all pass, although the call then goes out
 *       under another method's constraints or none. The same holds for a
 *       pass-through method that calls a server method named like a different
 *       method of the proxy. Only a test that drives the proxy can see this.</li>
 *   <li>A proxy with two stubs constrained from two maps is checked against
 *       the union of the two, so this cannot tell which stub a call goes
 *       through.</li>
 *   <li>A class that holds a stub, has no map and does not implement
 *       {@code RemoteMethodControl} is not a proxy here.</li>
 *   <li>A call through a cast of the stub to an interface that is neither a
 *       supertype nor a subtype of the stub field's type is not seen. The
 *       lib-dl {@code AdminProxy} holds its stub as {@code Remote} and calls it
 *       as {@code JoinAdmin} and {@code DestroyAdmin}, so none of its calls is
 *       read.</li>
 *   <li>A class that keeps its stub in a field whose type is not a
 *       {@code Remote} interface, such as {@code Object}, has no stub here.</li>
 *   <li>A stub handed to another class as a type that is not a {@code Remote}
 *       interface is lost, unless the proxy builds that class and it keeps the
 *       stub in a field of the stub's type.</li>
 *   <li>Nothing checks that {@code setConstraints} puts anything on the
 *       stub.</li>
 *   <li>Calls made by reflection are not seen.</li>
 *   <li>A map is read only from a {@code static Method[]} field; one held in a
 *       {@code List} or built on demand is not, and its proxy is then judged as
 *       a pass-through.</li>
 *   <li>A helper the proxy does not build is read only in the methods that are
 *       handed the stub.</li>
 *   <li>Only the classes given to the check are read; which directories those
 *       are is the script's choice.</li>
 * </ul>
 *
 * <p>One false alarm: a call on some other object of a stub's type, such as a
 * peer passed as a parameter, is counted as a server call, because which object
 * receives a call is not followed.
 *
 * <p>Also a failure, so that the check cannot pass by seeing nothing: no proxy
 * with a map found, such a proxy with no server call, or a map naming a
 * {@code Remote} method that belongs to no proxy.
 */
public final class ConstraintMapCheck {

    private ConstraintMapCheck() {
    }

    /** One call instruction. */
    private static final class Call {
        final String owner;
        final String name;
        final String desc;
        final boolean special;

        Call(String owner, String name, String desc, boolean special) {
            this.owner = owner;
            this.name = name;
            this.desc = desc;
            this.special = special;
        }
    }

    private static final class MethodInfo {
        final String sig;
        final int access;
        final List<Call> calls = new ArrayList<Call>();
        final List<String> news = new ArrayList<String>();

        MethodInfo(String sig, int access) {
            this.sig = sig;
            this.access = access;
        }
    }

    private static final class ClassInfo {
        String name;
        String superName;
        String[] interfaces = new String[0];
        int access;
        final Map<String, MethodInfo> methods = new LinkedHashMap<String, MethodInfo>();
    }

    /**
     * What one proxy calls, and what of that its maps do not name or, for a
     * pass-through, it does not expose.
     */
    static final class Proxy {
        final String name;
        final boolean passThrough;
        final Set<String> calls = new TreeSet<String>();
        final Set<String> unmapped = new TreeSet<String>();

        Proxy(String name, boolean passThrough) {
            this.name = name;
            this.passThrough = passThrough;
        }
    }

    static final class Result {
        final Map<String, Proxy> proxies = new TreeMap<String, Proxy>();
        final List<String> failures = new ArrayList<String>();
    }

    public static void main(String[] args) throws IOException {
        List<byte[]> classes = new ArrayList<byte[]>();
        for (int i = 0; i < args.length; i++) {
            if (!"--scan".equals(args[i]) || i + 1 == args.length) {
                throw new IllegalArgumentException("usage: --scan <classes dir> ...");
            }
            try (Stream<Path> files = Files.walk(Paths.get(args[++i]))) {
                for (Path p : (Iterable<Path>) files::iterator) {
                    String file = p.getFileName().toString();
                    if (file.endsWith(".class") && !"module-info.class".equals(file)) {
                        classes.add(Files.readAllBytes(p));
                    }
                }
            }
        }
        Result result = check(classes, ConstraintMapCheck.class.getClassLoader());
        int calls = 0;
        int passThrough = 0;
        for (Proxy proxy : result.proxies.values()) {
            calls += proxy.calls.size();
            passThrough += proxy.passThrough ? 1 : 0;
            StringBuilder sb = new StringBuilder("proxy ").append(proxy.name)
                    .append(proxy.passThrough ? " (no map)" : "")
                    .append(" calls=").append(proxy.calls.size());
            if (!proxy.unmapped.isEmpty()) {
                sb.append(" UNMAPPED=").append(proxy.unmapped);
            }
            System.out.println(sb.toString());
        }
        for (String failure : result.failures) {
            System.out.println(new StringBuilder("FAIL: ").append(failure).toString());
        }
        System.out.println(new StringBuilder("constraint maps: proxies=")
                .append(result.proxies.size()).append(" (no map ").append(passThrough)
                .append(") server calls=").append(calls)
                .append(" failures=").append(result.failures.size()).toString());
        System.exit(result.failures.isEmpty() ? 0 : 1);
    }

    /**
     * Checks the given classes; every class they refer to must be loadable
     * through {@code loader}.
     */
    static Result check(List<byte[]> classFiles, ClassLoader loader) throws IOException {
        Map<String, ClassInfo> classes = new TreeMap<String, ClassInfo>();
        for (byte[] bytes : classFiles) {
            ClassInfo info = read(bytes);
            classes.put(info.name, info);
        }
        Result result = new Result();

        Map<String, Set<Class<?>>> stubTypes = new LinkedHashMap<String, Set<Class<?>>>();
        Map<String, Set<String>> mapped = new LinkedHashMap<String, Set<String>>();
        Map<String, Set<String>> exposed = new LinkedHashMap<String, Set<String>>();
        Set<String> mapFields = new TreeSet<String>();
        Set<String> proxyMapFields = new HashSet<String>();
        for (ClassInfo info : classes.values()) {
            Class<?> c = load(info.name, loader, result);
            if (c == null) {
                continue;
            }
            for (Field f : mapFields(c)) {
                if (namesRemoteMethod(read(f, result))) {
                    mapFields.add(fieldName(f));
                }
            }
            if (c.isInterface() || Modifier.isAbstract(c.getModifiers())) {
                continue;
            }
            Set<Class<?>> stubs = stubTypes(c);
            Set<String> names = new HashSet<String>();
            Set<String> used = new HashSet<String>();
            for (Class<?> k = c; k != null; k = k.getSuperclass()) {
                if (!classes.containsKey(k.getName())) {
                    continue;
                }
                for (Field f : mapFields(k)) {
                    used.add(fieldName(f));
                    Method[] map = read(f, result);
                    if (translatesTo(map, stubs)) {
                        // Constraints are matched by name and parameter types.
                        for (int i = 1; i < map.length; i += 2) {
                            names.add(signature(map[i]));
                        }
                    }
                }
            }
            if (!names.isEmpty()) {
                stubTypes.put(info.name, stubs);
                mapped.put(info.name, names);
                proxyMapFields.addAll(used);
            } else if (!stubs.isEmpty() && isMethodControl(c)) {
                Set<String> own = new HashSet<String>();
                for (Method m : c.getMethods()) {
                    own.add(signature(m));
                }
                stubTypes.put(info.name, stubs);
                exposed.put(info.name, own);
            }
        }

        for (String name : stubTypes.keySet()) {
            boolean passThrough = exposed.containsKey(name);
            Proxy proxy = new Proxy(name, passThrough);
            serverCalls(proxy, classes, stubTypes, loader, result);
            Set<String> allowed = passThrough ? exposed.get(name) : mapped.get(name);
            for (String call : proxy.calls) {
                if (!allowed.contains(call)) {
                    proxy.unmapped.add(call);
                }
            }
            result.proxies.put(name, proxy);
            if (!passThrough && proxy.calls.isEmpty()) {
                result.failures.add(new StringBuilder(name)
                        .append(" has a method map and no server call was found").toString());
            }
            if (!proxy.unmapped.isEmpty()) {
                result.failures.add(new StringBuilder(name)
                        .append(passThrough
                                ? " has no method map and calls server methods whose name and"
                                        + " parameters it does not expose: "
                                : " calls server methods that no method map names: ")
                        .append(proxy.unmapped).toString());
            }
        }
        for (String field : mapFields) {
            if (!proxyMapFields.contains(field)) {
                result.failures.add(new StringBuilder("method map ").append(field)
                        .append(" belongs to no proxy this check can see").toString());
            }
        }
        if (mapped.isEmpty()) {
            result.failures.add("no constrainable proxy found: nothing was checked");
        }
        return result;
    }

    /** Collects the server calls of one proxy. */
    private static void serverCalls(Proxy proxy, Map<String, ClassInfo> classes,
            Map<String, Set<Class<?>>> stubTypes, ClassLoader loader, Result result) {
        Set<Class<?>> stubs = stubTypes.get(proxy.name);
        Set<String> family = new HashSet<String>();
        Set<String> own = new HashSet<String>();
        ClassInfo top = null;
        for (ClassInfo k = classes.get(proxy.name); k != null; k = classes.get(k.superName)) {
            Class<?> c = load(k.name, loader, result);
            if (c != null && declaresAny(c, stubs)) {
                family.add(k.name);
            }
            own.add(k.name);
            top = k;
        }
        outsideScan(proxy, top, loader, result);
        Set<String> seen = new LinkedHashSet<String>();
        Deque<String> todo = new ArrayDeque<String>();
        todo.add(proxy.name);
        while (!todo.isEmpty()) {
            String root = todo.remove();
            if (!seen.add(root)) {
                continue;
            }
            List<ClassInfo> chain = new ArrayList<ClassInfo>();
            Set<String> rootChain = new HashSet<String>();
            for (ClassInfo k = classes.get(root); k != null; k = classes.get(k.superName)) {
                chain.add(k);
                rootChain.add(k.name);
            }
            List<MethodInfo> live = liveMethods(chain);
            live.addAll(defaultMethods(chain, classes));
            for (ClassInfo k : chain) {
                String prefix = new StringBuilder(k.name).append('$').toString();
                for (ClassInfo nested : classes.values()) {
                    // A nested proxy is checked on its own.
                    if (nested.name.startsWith(prefix) && !stubTypes.containsKey(nested.name)) {
                        live.addAll(nested.methods.values());
                    }
                }
            }
            Set<MethodInfo> done =
                    Collections.newSetFromMap(new IdentityHashMap<MethodInfo, Boolean>());
            // live grows while it is read: a helper method is appended below.
            for (int i = 0; i < live.size(); i++) {
                MethodInfo m = live.get(i);
                if (!done.add(m)) {
                    continue;
                }
                for (Call call : m.calls) {
                    String server = serverCall(call, stubs, loader, result);
                    if (server != null) {
                        proxy.calls.add(server);
                        continue;
                    }
                    // The stub handed to another scanned class as an argument.
                    // The chain itself is already decided by liveMethods, and
                    // another proxy is checked against its own maps.
                    if (!classes.containsKey(call.owner) || own.contains(call.owner)
                            || rootChain.contains(call.owner)
                            || stubTypes.containsKey(call.owner)
                            || !takesStub(call.desc, stubs, loader)) {
                        continue;
                    }
                    if ("<init>".equals(call.name)) {
                        if (!extendsAny(classes, call.owner, family)) {
                            todo.add(call.owner);
                        }
                    } else {
                        MethodInfo helper = find(classes, call.owner,
                                new StringBuilder(call.name).append(call.desc).toString());
                        if (helper != null) {
                            live.add(helper);
                        }
                    }
                }
                for (String created : m.news) {
                    // A subclass of the proxy's own base, such as a validator
                    // built in a deserialization check, is not a helper of it.
                    if (classes.containsKey(created) && !stubTypes.containsKey(created)
                            && !extendsAny(classes, created, family)) {
                        Class<?> c = load(created, loader, result);
                        if (c != null && holdsAny(c, stubs)) {
                            todo.add(created);
                        }
                    }
                }
            }
        }
    }

    /**
     * A superclass that was not scanned could make server calls nobody reads,
     * so it fails the check rather than passing unseen.
     */
    private static void outsideScan(Proxy proxy, ClassInfo top, ClassLoader loader,
            Result result) {
        if (top == null || top.superName == null) {
            return;
        }
        for (Class<?> k = load(top.superName, loader, result);
                k != null && k != Object.class; k = k.getSuperclass()) {
            if (!k.getName().startsWith("java.")) {
                result.failures.add(new StringBuilder(proxy.name).append(" extends ")
                        .append(k.getName())
                        .append(", which was not scanned: its server calls cannot be checked")
                        .toString());
                return;
            }
        }
    }

    /**
     * The default (and helper) methods of the scanned interfaces a chain
     * implements, except a default the chain overrides and never invokes
     * with {@code super}.
     */
    private static List<MethodInfo> defaultMethods(List<ClassInfo> chain,
            Map<String, ClassInfo> classes) {
        Set<String> declared = new HashSet<String>();
        Set<String> viaSuper = new HashSet<String>();
        Deque<String> todo = new ArrayDeque<String>();
        for (ClassInfo k : chain) {
            for (MethodInfo m : k.methods.values()) {
                declared.add(m.sig);
                for (Call call : m.calls) {
                    if (call.special) {
                        viaSuper.add(new StringBuilder(call.owner).append(' ')
                                .append(call.name).append(call.desc).toString());
                    }
                }
            }
            todo.addAll(Arrays.asList(k.interfaces));
        }
        List<MethodInfo> found = new ArrayList<MethodInfo>();
        Set<String> seen = new HashSet<String>();
        while (!todo.isEmpty()) {
            ClassInfo itf = classes.get(todo.remove());
            if (itf == null || !seen.add(itf.name)) {
                continue;
            }
            todo.addAll(Arrays.asList(itf.interfaces));
            for (MethodInfo m : itf.methods.values()) {
                if (!declared.contains(m.sig) || viaSuper.contains(
                        new StringBuilder(itf.name).append(' ').append(m.sig).toString())) {
                    found.add(m);
                }
            }
        }
        return found;
    }

    /** Whether a method takes a parameter through which one of these stubs can pass. */
    private static boolean takesStub(String desc, Set<Class<?>> stubs, ClassLoader loader) {
        for (Type t : Type.getArgumentTypes(desc)) {
            if (t.getSort() != Type.OBJECT) {
                continue;
            }
            Class<?> c;
            try {
                c = Class.forName(t.getClassName(), false, loader);
            } catch (ClassNotFoundException | LinkageError e) {
                continue;
            }
            if (!c.isInterface() || !Remote.class.isAssignableFrom(c)) {
                continue;
            }
            for (Class<?> stub : stubs) {
                if (c.isAssignableFrom(stub)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static MethodInfo find(Map<String, ClassInfo> classes, String owner, String sig) {
        for (ClassInfo k = classes.get(owner); k != null; k = classes.get(k.superName)) {
            MethodInfo m = k.methods.get(sig);
            if (m != null) {
                return m;
            }
        }
        return null;
    }

    /** Whether constraints can be set on instances of a class. */
    private static boolean isMethodControl(Class<?> c) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            for (Class<?> itf : k.getInterfaces()) {
                if ("net.jini.core.constraint.RemoteMethodControl".equals(itf.getName())
                        || isMethodControl(itf)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean extendsAny(Map<String, ClassInfo> classes, String name,
            Set<String> bases) {
        for (ClassInfo k = classes.get(name); k != null; k = classes.get(k.superName)) {
            if (bases.contains(k.name)) {
                return true;
            }
        }
        return false;
    }

    private static boolean declaresAny(Class<?> c, Set<Class<?>> stubs) {
        for (Field f : c.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) && stubs.contains(f.getType())) {
                return true;
            }
        }
        return false;
    }

    /**
     * The methods of a superclass chain (most derived first) that can run on
     * an instance of its first class.
     */
    private static List<MethodInfo> liveMethods(List<ClassInfo> chain) {
        List<MethodInfo> live = new ArrayList<MethodInfo>();
        Map<String, MethodInfo> overridden = new LinkedHashMap<String, MethodInfo>();
        Set<String> declared = new HashSet<String>();
        for (ClassInfo k : chain) {
            for (MethodInfo m : k.methods.values()) {
                boolean virtual = (m.access & (Opcodes.ACC_STATIC | Opcodes.ACC_PRIVATE)) == 0
                        && m.sig.charAt(0) != '<';
                if (virtual && !declared.add(m.sig)) {
                    overridden.put(new StringBuilder(k.name).append(' ').append(m.sig).toString(), m);
                } else {
                    live.add(m);
                }
            }
        }
        for (int i = 0; i < live.size(); i++) {
            for (Call call : live.get(i).calls) {
                if (!call.special) {
                    continue;
                }
                // invokespecial may name a class above the one that declares it.
                boolean at = false;
                for (ClassInfo k : chain) {
                    at |= k.name.equals(call.owner);
                    if (at) {
                        MethodInfo m = overridden.remove(new StringBuilder(k.name).append(' ')
                                .append(call.name).append(call.desc).toString());
                        if (m != null) {
                            live.add(m);
                            break;
                        }
                    }
                }
            }
        }
        return live;
    }

    /** The signature of the server method a call reaches, or null if it reaches none. */
    private static String serverCall(Call call, Set<Class<?>> stubs, ClassLoader loader,
            Result result) {
        if (call.special) {
            return null;
        }
        Class<?> owner = load(call.owner, loader, result);
        if (owner == null || !owner.isInterface()) {
            return null;
        }
        String wanted = new StringBuilder(call.name).append(call.desc).toString();
        for (Class<?> stub : stubs) {
            if (!owner.isAssignableFrom(stub) && !stub.isAssignableFrom(owner)) {
                continue;
            }
            for (Method m : stub.getMethods()) {
                // Constraint and trust methods are answered by the stub itself.
                String declaring = m.getDeclaringClass().getName();
                if (!"net.jini.core.constraint.RemoteMethodControl".equals(declaring)
                        && !"net.jini.security.proxytrust.TrustEquivalence".equals(declaring)
                        && wanted.equals(new StringBuilder(m.getName())
                                .append(Type.getMethodDescriptor(m)).toString())) {
                    return signature(m);
                }
            }
        }
        return null;
    }

    private static String signature(Method m) {
        StringBuilder sb = new StringBuilder(m.getName()).append('(');
        Class<?>[] types = m.getParameterTypes();
        for (int i = 0; i < types.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(types[i].getTypeName());
        }
        return sb.append(')').toString();
    }

    private static List<Field> mapFields(Class<?> c) {
        List<Field> fields = new ArrayList<Field>();
        for (Field f : c.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) && f.getType() == Method[].class) {
                fields.add(f);
            }
        }
        return fields;
    }

    private static String fieldName(Field f) {
        return new StringBuilder(f.getDeclaringClass().getName()).append('.')
                .append(f.getName()).toString();
    }

    private static Method[] read(Field f, Result result) {
        try {
            f.setAccessible(true);
            Method[] map = (Method[]) f.get(null);
            return map == null ? new Method[0] : map;
        } catch (IllegalAccessException | LinkageError e) {
            result.failures.add(new StringBuilder("cannot read ").append(fieldName(f))
                    .append(": ").append(e).toString());
            return new Method[0];
        }
    }

    /**
     * Whether a map leads to one of these stubs. A map between two client
     * interfaces, as used to compare leases, does not.
     */
    private static boolean translatesTo(Method[] map, Set<Class<?>> stubs) {
        for (int i = 1; i < map.length; i += 2) {
            for (Class<?> stub : stubs) {
                if (map[i].getDeclaringClass().isAssignableFrom(stub)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean namesRemoteMethod(Method[] map) {
        for (int i = 1; i < map.length; i += 2) {
            if (Remote.class.isAssignableFrom(map[i].getDeclaringClass())) {
                return true;
            }
        }
        return false;
    }

    private static Set<Class<?>> stubTypes(Class<?> c) {
        Set<Class<?>> types = new LinkedHashSet<Class<?>>();
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            for (Field f : k.getDeclaredFields()) {
                Class<?> type = f.getType();
                if (!Modifier.isStatic(f.getModifiers()) && type.isInterface()
                        && Remote.class.isAssignableFrom(type)) {
                    types.add(type);
                }
            }
        }
        return types;
    }

    private static boolean holdsAny(Class<?> c, Set<Class<?>> stubs) {
        for (Class<?> type : stubTypes(c)) {
            if (stubs.contains(type)) {
                return true;
            }
        }
        return false;
    }

    private static Class<?> load(String name, ClassLoader loader, Result result) {
        try {
            Class<?> c = Class.forName(name, false, loader);
            c.getDeclaredFields();
            return c;
        } catch (ClassNotFoundException | LinkageError e) {
            String failure = new StringBuilder("cannot load ").append(name)
                    .append(": ").append(e).toString();
            if (!result.failures.contains(failure)) {
                result.failures.add(failure);
            }
            return null;
        }
    }

    private static ClassInfo read(byte[] bytes) {
        final ClassInfo info = new ClassInfo();
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public void visit(int version, int access, String name, String signature,
                    String superName, String[] interfaces) {
                info.name = name.replace('/', '.');
                info.superName = superName == null ? null : superName.replace('/', '.');
                if (interfaces != null) {
                    info.interfaces = new String[interfaces.length];
                    for (int i = 0; i < interfaces.length; i++) {
                        info.interfaces[i] = interfaces[i].replace('/', '.');
                    }
                }
                info.access = access;
            }

            @Override
            public MethodVisitor visitMethod(int access, String name, String desc,
                    String signature, String[] exceptions) {
                final MethodInfo m = new MethodInfo(
                        new StringBuilder(name).append(desc).toString(), access);
                info.methods.put(m.sig, m);
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String name,
                            String desc, boolean itf) {
                        if (owner.charAt(0) != '[') {
                            m.calls.add(new Call(owner.replace('/', '.'), name, desc,
                                    opcode == Opcodes.INVOKESPECIAL));
                        }
                    }

                    @Override
                    public void visitInvokeDynamicInsn(String name, String desc,
                            Handle bsm, Object... args) {
                        // Method references, such as server::getLocator.
                        for (Object arg : args) {
                            if (arg instanceof Handle) {
                                Handle h = (Handle) arg;
                                m.calls.add(new Call(h.getOwner().replace('/', '.'),
                                        h.getName(), h.getDesc(),
                                        h.getTag() == Opcodes.H_INVOKESPECIAL));
                            }
                        }
                    }

                    @Override
                    public void visitTypeInsn(int opcode, String type) {
                        if (opcode == Opcodes.NEW) {
                            m.news.add(type.replace('/', '.'));
                        }
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return info;
    }
}
