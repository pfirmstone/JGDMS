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
package au.net.zeus.jgdms.api.codebase;

/**
 * Result of the {@link org.apache.river.api.io.AtomicSerial} compliance
 * analysis performed by a {@link BytecodeAnalysisEngine} on a single class.
 *
 * <p>{@code @AtomicSerial} is JGDMS's safe-serialization protocol.  The BAE
 * checks that every class in a JAR that implements {@code Serializable} (or is
 * annotated {@code @AtomicSerial}) conforms to the protocol.
 *
 * <p>Constants are signed by name (JGDMS-STD-006 &sect;7.4), so a constant must
 * never be renamed.
 *
 * @see ClassAnalysisResult
 * @since 3.1.1
 * @author Peter Firmstone
 * @author GitHub Copilot
 */
public enum AtomicSerialVerdict {

    /**
     * The class is fully compliant with the {@code @AtomicSerial} protocol:
     * the {@code @AtomicSerial} annotation is present, the
     * {@code (GetArg)} constructor exists, validation is performed before
     * the super-constructor call, {@code serialForm()} is present, and
     * {@code serialize(PutArg, T)} is present.
     *
     * <p><b>What this verdict does and does not establish.</b>
     * {@code COMPLIANT} means the class passed a bytecode-level shape and
     * data-dependency check — it does <em>not</em> mean the check/validation
     * logic was proven to actually validate anything.  The analysis is a
     * lightweight, single-pass, non-recursive scan (see
     * {@code au.net.zeus.jgdms.bae.AtomicSerialComplianceVisitor} in the
     * bytecode-analysis-engine module): it confirms that a value derived
     * from reading the deserialization argument reaches an observable
     * outcome (a return, a branch, a cast, or a call this codebase could
     * plausibly have authored) before construction completes, but it does
     * not recursively verify what a called method does with that value.  A
     * downloaded proxy that ships its own same-package, same-jar helper
     * method which never reads its own parameter (a no-op "validator" that
     * exists purely to satisfy this shape check) currently still earns
     * {@code COMPLIANT} — the same top-trust bucket as a class with genuine
     * validation logic — because distinguishing the two would require
     * recursively verifying the callee's own body, which this pass-level
     * analysis does not do.  Closing that gap (bounded recursive
     * callee-body verification) is tracked as a separate, not-yet-built
     * follow-on to this check; callers that need a stronger guarantee than
     * "shape and dependency checked" should not treat {@code COMPLIANT} as
     * a proof of correct validation.
     */
    COMPLIANT,

    /**
     * The class has a {@code (GetArg)} constructor but is <em>not</em>
     * annotated with {@code @AtomicSerial}.  This is unusual and may indicate
     * incomplete migration or a programming error.
     */
    NOT_ANNOTATED,

    /**
     * The class lacks the required {@code (GetArg)} deserialization
     * constructor, and either is annotated {@code @AtomicSerial} or is
     * {@code Serializable} or {@code Externalizable}, declared or inherited (see
     * {@link #NA}), without the annotation.  The second case is plain Java
     * serialization, which cannot ride the DER path (CL-ATOMICDER-0020,
     * RL-JGDMS-0358).  It is also the verdict for a class file that cannot be
     * verified: one whose bytes could not be parsed, or a malformed module
     * descriptor or class with no super class.  The analysis engine reports an
     * entry of the jar that is named as a directory and holds data the same
     * way, under the entry's name: a class loader can be handed that entry
     * for the class of the same path (Fable review 2026-12-23).
     */
    MISSING_CONSTRUCTOR,

    /**
     * The class has the {@code (GetArg)} constructor but the static
     * validation call does not precede the {@code super(...)} invocation.
     * This violates the protocol invariant that deserialized state is checked
     * before the superclass constructor can observe it.
     */
    VALIDATION_ORDER,

    /**
     * The class is annotated {@code @AtomicSerial} but lacks the required
     * {@code public static SerialForm[] serialForm()} method, and is not
     * annotated {@code @Stateless}.
     */
    MISSING_SERIAL_FORM,

    /**
     * The class is annotated {@code @AtomicSerial} but lacks the required
     * {@code public static void serialize(PutArg, T)} method (the encode-side
     * counterpart of the {@code (GetArg)} constructor), and is not annotated
     * {@code @Stateless}.  {@link #COMPLIANT} requires both {@code
     * serialForm()} <em>and</em> {@code serialize(PutArg, T)} to be present;
     * a class with a validated {@code (GetArg)} constructor but no {@code
     * serialize} method can still be constructed from an untrusted stream
     * without ever being safely re-encoded, which is not itself a
     * deserialization hazard but is a protocol-completeness gap this verdict
     * makes visible.
     */
    MISSING_SERIALIZE,

    /**
     * The class has the {@code (GetArg)} constructor and a static validation
     * method, but that validation method retrieves at least one object-type
     * field from {@code GetArg} using the 2-argument
     * {@code get(String, Object)} form and uses the result directly in a
     * null-check ({@code IFNULL}/{@code IFNONNULL}) <em>without</em> a
     * preceding {@code CHECKCAST}.
     *
     * <p>This means the type of the deserialized object is never verified
     * inside the static check method.  Any {@code ClassCastException} is
     * therefore deferred to the bridge constructor, which fires <em>during</em>
     * object construction rather than safely before it.  An adversary who can
     * supply a manipulated byte stream can trigger a CCE inside a partially
     * constructed object.
     *
     * <p>The correct pattern is to use the typed 3-argument form
     * {@code arg.get(name, null, MyType.class)} in the static check method,
     * or to immediately cast the result: {@code (MyType) arg.get(name, null)}.
     */
    UNTYPED_GET,

    /**
     * {@code @AtomicSerial} compliance analysis is not applicable.  A class file
     * gets this when it is not annotated {@code @AtomicSerial}, has no
     * {@code (GetArg)} constructor, and either
     * <ul>
     * <li>is not found to be {@code Serializable} or {@code Externalizable},
     *     by its own declaration or through a super class or interface; or</li>
     * <li>is an interface, a {@code Serializable} one included: it has no
     *     constructor to run.  (An interface that IS annotated is
     *     {@link #MISSING_CONSTRUCTOR}.)</li>
     * </ul>
     * A module descriptor ({@code module-info}) is also NA.
     *
     * <p><b>How inheritance is followed.</b>  Each super type name is looked up
     * among the classes of the same jar, and is asked of the running engine as
     * well: a {@code java.*} name of the JDK's loaders; a {@code javax.*} name
     * of the JDK's loaders and, when they do not have it, of the engine's class
     * loader; any other name of the engine's class loader, which answers for
     * whatever is on the engine's class path, not for the JGDMS platform alone.
     * Either copy being Serializable decides: a class file in the jar does not
     * hide the type the engine has.
     *
     * <p><b>Enums.</b>  An enum type does not make a class Serializable, because
     * an enum's serialization ignores {@code readObject} and resolves a constant
     * by name.  So an enum that is Serializable only through
     * {@code java.lang.Enum} is NA, and one that declares {@code Serializable},
     * or implements an interface that extends it, is not.
     *
     * <p><b>What NA does not prove.</b>  A super type that neither the jar nor
     * the engine has cannot be decided and counts as not Serializable, so NA is
     * not proof that the class is not Serializable (an open design question,
     * STD-006 s5.5).  The answer also depends on what the engine has on its
     * class path.
     */
    NA
}
