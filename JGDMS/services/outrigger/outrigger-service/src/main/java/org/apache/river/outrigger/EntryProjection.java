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
package org.apache.river.outrigger;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.apache.river.api.io.EntryV2Codec;
import org.apache.river.outrigger.proxy.EntryRep;

import au.net.zeus.jgdms.cel.CelType;
import au.net.zeus.jgdms.cel.CelValue;
import au.net.zeus.jgdms.cel.ast.ExprNode;
import au.net.zeus.jgdms.cel.eval.CandidateProjection;
import au.net.zeus.jgdms.cel.verifier.DerSchemaChainView;

import au.net.zeus.jgdms.der.DerException;
import au.net.zeus.jgdms.der.DerReader;
import au.net.zeus.jgdms.der.Tag;
import au.net.zeus.jgdms.der.entry.EntryRepV2Codec;
import au.net.zeus.jgdms.der.getarg.DerFieldStore;
import au.net.zeus.jgdms.der.object.ObjectCodec;
import au.net.zeus.jgdms.der.schema.AtomicSerialFieldDef;
import au.net.zeus.jgdms.der.schema.AtomicSerialSchemaRecord;
import au.net.zeus.jgdms.der.schema.SchemaChain;

/**
 * The class-free candidate projection (SOW Part&nbsp;B, unit&nbsp;B2). Given a
 * candidate entry's on-wire v2 body ({@code EntryRepV2Body}) and nothing else, it
 * exposes exactly the predicate-referenced field values a CEL evaluation observes
 * ({@link CandidateProjection}), resolving field <em>names</em> against the
 * candidate's <b>own</b> v2 schema chain. It is the candidate-side mirror of the
 * template-side {@link FilterAdmission} seam: where admission type-checks a filter
 * against a <em>template's</em> own schema, projection reads a <em>candidate's</em>
 * own fields — both class-free, both fail-closed, both driven by the one
 * {@code EntryRepV2Codec} / {@code jgdms-der} decode machinery, never a
 * second lenient scanner (design memo B1 &sect;6).
 *
 * <h3>The five contract points (B1 &sect;6)</h3>
 * <ol>
 *   <li><b>Class-free BY CONSTRUCTION.</b> No {@code Class.forName}/{@code loadClass},
 *       no constructor, no {@code check(GetArg)}, no reconstruction of any object
 *       graph, and no {@code ClassLoader} anywhere on the candidate-bytes path. The
 *       entry class (and any wire-named class) is never resolved to the JVM. There is
 *       no {@code readObject} / self-describing object-stream reconstruction route left
 *       in this class: a scalar field value is decoded from its already-canonical v2
 *       slice bytes by the declared-{@code wireType}-gated class-free scalar decoder
 *       ({@link EntryRepV2Codec#decodeScalarSliceValueClassFree}), which decodes ONLY the
 *       inert scalar kinds and cross-checks the item's actual wire tag against the
 *       declared type (a constructed {@code @AtomicSerial}/enum/proxy/array/collection
 *       item in a scalar slot is fail-closed, never handed to a reconstructor). A nested
 *       one-level {@code @AtomicSerial} object field is decoded via
 *       {@link ObjectCodec#decodeToScalarFieldMapClassFree} — the class-free, scalar-only
 *       field-map decode that fail-closes any non-scalar sub-field (including an
 *       attacker-declared {@code enum:} sub-field) <em>without</em> resolving its class.</li>
 *   <li><b>Fail-closed.</b> Any canonical-decode failure, undecodable/trailing
 *       bytes, non-v2 / non-{@code ATOMIC_DER} body, or unexpected error while
 *       building the projection yields a projection whose {@link #isUndecodable()}
 *       is {@code true} — the evaluator maps that to {@code CANDIDATE_UNDECODABLE}
 *       and fail-closed-excludes the candidate (design memo B1 &sect;6, counted by
 *       B3 in {@code filter.failClosedExclusions}). Never a partial or guessed
 *       value; never an exception escaping into the (total) evaluator.</li>
 *   <li><b>absent-vs-undeclared.</b> A field <em>declared</em> in the candidate's
 *       schema but <em>absent</em> on the wire (the {@code [0]} absent {@code
 *       FieldSlice} — an entry-null field) is distinguished from a field
 *       <em>not declared at all</em> in this candidate's schema:
 *       {@link #declaresField} answers <em>schema presence</em> (from the schema
 *       chain, independent of the value), while a declared-absent field's
 *       {@link #fieldValue} is {@link CelValue.NullV} ("present, null", STD-011
 *       &sect;4.6). Thus B3's OPTION&nbsp;(b) ruling holds: an undeclared
 *       referenced field ({@code declaresField == false}) is a fail-closed
 *       <em>exclusion</em>, whereas a declared-null field is the value
 *       {@code null}.</li>
 *   <li><b>entrySchemaDigest-keyed applicability.</b> {@link #entrySchemaDigest()}
 *       surfaces the candidate's own {@code entrySchemaDigest} so B3 can apply the
 *       &sect;6.1 rule (a non-null-key filter applies only to a candidate whose
 *       digest equals the key).</li>
 *   <li><b>Read only the referenced fields.</b> Only the fields the predicate
 *       references (by name) are decoded; an unrelated field is never touched, so
 *       a candidate is never excluded for a fault in a field the query does not
 *       read.</li>
 * </ol>
 *
 * <h3>Scope (B2 judgment call, documented)</h3>
 * <p>Scalar fields ({@code bool}/{@code int}/{@code double}/{@code string}/{@code
 * bytes}, plus wire-null&nbsp;&rarr;&nbsp;{@code null}) are projected fully. A
 * referenced field that is a nested {@code @AtomicSerial} object is projected one
 * level deep via {@link ObjectCodec#decodeToScalarFieldMapClassFree} (its own scalar
 * sub-fields, exposed as a nested {@link CandidateProjection} inside a {@link
 * CelValue.ObjectV}), which supports {@code has(obj)} and a single {@code obj.sub}
 * step. A top-level array of booleans, integers or strings, of at most {@link
 * #MAX_PROJECTED_ARRAY_ELEMENTS} elements, is projected as a list. A referenced
 * field of any other kind (enum / collection / other array / {@code
 * char} / {@code any}), or a deeper object step this bounded descent cannot
 * resolve class-free, is treated fail-closed — consistent with {@code
 * DerSchemaChainView.nestedSchema()} deferring deep nesting to dynamic evaluation.
 * The verifier only ever admits scalar-typed field comparisons against a concrete
 * schema (a wrong type is rejected loudly at admission); a schema-less filter
 * defers unknown types, and this projection fail-closed-excludes what it cannot
 * soundly and class-freely produce.
 *
 * <p>Immutable and side-effect-free once built (STD-011 &sect;9.6): the referenced
 * values are decoded eagerly at construction, so {@link #fieldValue} is a pure
 * selection that never decodes and never throws — the fail-closed gate is
 * {@link #isUndecodable()}, which the evaluator checks before every field access.
 *
 * @since JGDMS 4.0.0
 */
public final class EntryProjection implements CandidateProjection {

    /** {@code FieldSlice} CHOICE tags (EntryRepV2Codec grammar): {@code [0]} absent NULL, {@code [1]} value SEQUENCE. */
    private static final Tag SLICE_ABSENT = new Tag(Tag.CLASS_CONTEXT, false, 0);
    private static final Tag SLICE_VALUE  = new Tag(Tag.CLASS_CONTEXT, true, 1);

    /**
     * The per-candidate projection-decode byte budget (design memo B3 &sect;4.3
     * Option&nbsp;B, {@code [RATIFIED Peter 2026-07-26]}). Bounds the total
     * candidate-<em>value</em> bytes this projection will decode/scan for one
     * candidate: every referenced field's decoded payload (including the whole
     * payload of a nested {@code @AtomicSerial} object, which
     * {@link ObjectCodec#decodeToScalarFieldMapClassFree} decodes in full — the
     * {@code has(obj)} amplifier the memo calls out) is charged against it.
     * Exceeding it renders the projection {@link #isUndecodable()} with
     * {@link #budgetExceeded()} {@code == true}, so B3 fail-closed-excludes the
     * candidate and counts it in {@code filter.rejected.projectionBudget}
     * (a sub-category of {@code filter.failClosedExclusions}).
     *
     * <p>{@value} = {@code 64 KiB} — deliberately equal to {@code
     * CostModel.MAX_SCALAR_BYTES}, the same ceiling the admission cost gate uses
     * for a <em>literal</em> operand, so both sides of every comparison the cost
     * gate reasons about live under one ceiling (memo &sect;4.4). Fixed
     * compile-time constant; no runtime/deployment knob.
     */
    public static final int MAX_PROJECTION_DECODE_BYTES = 64 * 1024;

    /**
     * The most elements an array field may have and still be read by a filter; a
     * longer one excludes the candidate. The byte budget alone is not enough: every
     * element becomes several objects, so a 64&nbsp;KiB array of small elements costs
     * far more to decode than a 64&nbsp;KiB string, while the filter's static cost
     * counts neither. It also keeps a list below {@code maxCollection}, which that
     * cost assumes. Fixed compile-time constant.
     */
    public static final int MAX_PROJECTED_ARRAY_ELEMENTS = 4096;

    /**
     * Test-observable count of how many times the candidate's own entry schema chain was
     * actually {@code SchemaChain.decodeChain}-ed — one per rep once the chain memo is in
     * play, rather than one per candidate per evaluation. Counts <em>attempts</em>, so a
     * failing chain is visibly re-attempted (never negatively cached).
     *
     * <p>Static and process-wide (the projection is a static factory, unlike the
     * per-candidate {@code Evaluator} that owns {@code sizeStringComputationCountForTesting}),
     * hence an {@code AtomicLong} and hence read as a DELTA by tests. Package-private; not
     * part of the public API. Nested-object chains are deliberately NOT counted here.
     */
    private static final java.util.concurrent.atomic.AtomicLong ENTRY_CHAIN_DECODES =
            new java.util.concurrent.atomic.AtomicLong();

    /** @see #ENTRY_CHAIN_DECODES */
    static long entryChainDecodeCountForTesting() {
        return ENTRY_CHAIN_DECODES.get();
    }

    /** The fail-closed sentinel: an undecodable candidate (non-budget). */
    private static final EntryProjection UNDECODABLE = new EntryProjection(false);
    /** The fail-closed sentinel: a candidate that blew the {@link #MAX_PROJECTION_DECODE_BYTES} budget. */
    private static final EntryProjection UNDECODABLE_BUDGET = new EntryProjection(true);

    private final boolean undecodable;
    private final boolean budgetExceeded;                       // true iff undecodable BECAUSE the byte budget was exceeded
    private final byte[] entrySchemaDigest;                     // 32 bytes; null iff undecodable
    private final List<String> namespaceChain;                  // leaf-first; empty iff undecodable
    private final Map<String, Set<String>> declaredByClass;     // className -> declared field names (SCHEMA presence)
    private final Map<String, Map<String, CelValue>> decoded;   // className -> fieldName -> decoded value (referenced only)

    /** The fail-closed sentinel constructor. */
    private EntryProjection(boolean budgetExceeded) {
        this.undecodable = true;
        this.budgetExceeded = budgetExceeded;
        this.entrySchemaDigest = null;
        this.namespaceChain = List.of();
        this.declaredByClass = Map.of();
        this.decoded = Map.of();
    }

    private EntryProjection(byte[] entrySchemaDigest,
                            List<String> namespaceChain,
                            Map<String, Set<String>> declaredByClass,
                            Map<String, Map<String, CelValue>> decoded) {
        this.undecodable = false;
        this.budgetExceeded = false;
        this.entrySchemaDigest = entrySchemaDigest;
        this.namespaceChain = namespaceChain;
        this.declaredByClass = declaredByClass;
        this.decoded = decoded;
    }

    /**
     * A signal, internal to this class, that the per-candidate
     * {@link #MAX_PROJECTION_DECODE_BYTES} budget was exhausted mid-decode.
     * Caught in {@link #projectFields} and mapped to {@link #UNDECODABLE_BUDGET}
     * (fail-closed exclusion, counted separately from ordinary undecodables).
     */
    private static final class ProjectionBudgetExceeded extends RuntimeException {
        private static final long serialVersionUID = 1L;
        ProjectionBudgetExceeded() { super(null, null, false, false); }
    }

    // =====================================================================
    // Factories
    // =====================================================================

    /**
     * Projects a candidate v2 body for the fields a given predicate references.
     * The referenced-field set is derived from {@code predicate} via {@link
     * #referencedFieldNames(ExprNode)}, so only those fields are decoded (contract
     * point&nbsp;5). This is the factory B3 uses: {@code
     * EntryProjection.project(candidate.bodyBytes(), compiledFilter.expr())}.
     *
     * @param candidateBody the candidate entry's on-wire {@code EntryRepV2Body}
     *                      bytes (e.g. from {@code EntryRep.bodyBytes()})
     * @param predicate     the verified predicate AST whose field references drive
     *                      the projection
     * @return a fail-closed projection (never {@code null}); {@link
     *         #isUndecodable()} is {@code true} on any decode failure
     */
    public static EntryProjection project(byte[] candidateBody, ExprNode predicate) {
        return projectFields(candidateBody, referencedFieldNames(predicate));
    }

    /**
     * Projects a candidate v2 body for an explicit set of referenced field names.
     * Fail-closed: any structural decode failure, or a decode failure of any one
     * referenced field, yields {@link #isUndecodable()} {@code == true}.
     *
     * @param candidateBody        the candidate's on-wire {@code EntryRepV2Body} bytes
     * @param referencedFieldNames the field names the predicate references (only
     *                             these are decoded); may be empty
     * @return a fail-closed projection (never {@code null})
     */
    public static EntryProjection projectFields(byte[] candidateBody, Set<String> referencedFieldNames) {
        if (candidateBody == null || referencedFieldNames == null) {
            return UNDECODABLE;
        }
        try {
            // 1. Fail-closed structural decode + full amendment-§A.9 validation. This single
            //    decode also proves entrySchemaDigest is present in the schemaTable and its
            //    chain binds the digest, so the entry chain bytes below are guaranteed present
            //    and consistent (no need to decode the body a second time).
            //
            //    NOTE (B3 §4.2/§4.4): this O(body) STRUCTURAL decode is exactly the term the
            //    ratified slice-reuse package removes. It is bounded only by the EntryRep-v2
            //    8 MiB body ceiling — a *storage* ceiling the writer controls, NOT the 64 KiB
            //    MAX_PROJECTION_DECODE_BYTES budget (which charges per-field VALUE decode
            //    only). Callers holding a decode-constructed rep MUST prefer
            //    {@link #projectReusing}; this factory is the fallback for a rep that was
            //    never decode-constructed (e.g. the client write path).
            EntryRepV2Codec.DecodedBody db = EntryRepV2Codec.decode(candidateBody);
            // No rep and no Decoded here: this path has nothing to memoise a chain against,
            // so it always decodes the chain itself (unchanged behaviour, contract point 6).
            return buildProjection(db.entrySchemaDigest(), db.sliceBytes(), db.absent(),
                                   db.schemaTable(), referencedFieldNames, null, null);
        } catch (ProjectionBudgetExceeded budget) {
            // Exceeded MAX_PROJECTION_DECODE_BYTES => fail-closed, but counted
            // separately so lock-hold-DoS attempts are visible (§4.3 / §7).
            return UNDECODABLE_BUDGET;
        } catch (VirtualMachineError vme) {
            // A JVM error (OOME/StackOverflow) is NOT an undecodable candidate; never swallow it.
            throw vme;
        } catch (Throwable t) {
            // Any canonical-decode failure / undecodable-or-unmappable value /
            // unexpected error => fail-closed no-match (never partial, never thrown).
            return UNDECODABLE;
        }
    }

    /**
     * Projects a candidate for an explicit set of referenced field names <b>reusing the
     * candidate rep's already-decoded body</b> — the design memo B3 &sect;4.2 slice reuse,
     * ratified as part of the &sect;4.4 package.
     *
     * <p><b>What this removes.</b> {@link #projectFields} re-runs a full
     * {@code EntryRepV2Codec.decode(body)} — an {@code O(body)} <em>structural</em> decode —
     * for every candidate, inside {@code EntryHolder.confirmAvailability}'s
     * {@code synchronized(handle)} window and on the single {@code OperationJournal} fan-out
     * thread. That term is charged against <b>nothing</b>: the per-candidate
     * {@link #MAX_PROJECTION_DECODE_BYTES} budget charges only per-field <em>value</em>
     * decode, so the structural term was bounded solely by the EntryRep-v2 8&nbsp;MiB body
     * ceiling — a storage ceiling an attacker fixes at write time. Every server-side candidate
     * arrived via a decode construction that already paid (and fully validated, amendment
     * &sect;A.9) that structural decode exactly once; this factory consumes its result instead
     * of paying it again.
     *
     * <p><b>Security posture, precisely.</b> The {@code Decoded} handed in is the output of the
     * same fail-closed, fully-validating {@code EntryRepV2Codec.decode} that {@link
     * #projectFields} would re-run — same bytes, same validation, same canonical form. A
     * defective or foreign-shaped {@code Decoded} (wrong types, {@code null} arrays, an
     * incompatible {@code schemaTable}) is refused here rather than trusted — see the guard
     * below. Two specific checks split differently between the two paths:
     * <ul>
     *   <li><b>Re-derived here.</b> {@code buildProjection}'s &sect;A.8 field-count / positional
     *       guard ({@code idx != slices.length}) is recomputed on every call, including this
     *       reuse path, and is load-bearing here: it is the only check standing between a
     *       {@code schemaTable} chain whose field count disagrees with {@code slices} and an
     *       out-of-bounds / misaligned projection.</li>
     *   <li><b>Inherited, not re-checked.</b> The digest&harr;chain binding — that
     *       {@code schemaTable.get(hex(entryDigest))} actually returns the chain whose own leaf
     *       digest equals {@code entryDigest} — is proved by the caller's validating {@code
     *       decode()} and is a <em>precondition</em> of this method, not re-derived by it.
     *       {@code buildProjection} looks the chain up by digest and decodes it without
     *       recomputing the chain's leaf digest and comparing it to {@code entryDigest}. On
     *       every real path (both decode constructors) that binding was already proved once by
     *       the validating decode; re-proving it per candidate here would cost a SHA-256 under
     *       the confirm window's {@code synchronized(handle)} lock — exactly the per-candidate
     *       cost the ratified &sect;4.4 ceiling exists to avoid. A caller that hands in a
     *       {@code Decoded} which is well-shaped but was never actually produced by a validating
     *       decode (not reachable from any in-tree call site) would not be caught by this method.</li>
     * </ul>
     * Only the per-field value decode happens here, under the same 64&nbsp;KiB budget and the
     * same fail-closed semantics as {@link #projectFields}.
     *
     * <p><b>Flag-day single-provider coupling (documented).</b> {@link EntryV2Codec.Decoded}
     * declares {@code schemaTable} as an opaque {@code Object} because {@code outrigger-dl} is
     * compiled {@code --release 8} and may not name any {@code jgdms-der} type. This class runs
     * only on the DER-capable JVM the v2 flag-day already requires, where the single
     * {@code ServiceLoader}-discovered provider is
     * {@code au.net.zeus.jgdms.der.entry.DerEntryV2Codec}, whose {@code schemaTable} is the
     * {@code Map<String,byte[]>} of {@code EntryRepV2Codec.DecodedBody}. That coupling is
     * asserted defensively here, not assumed: a {@code null} {@code Decoded}, {@code null}
     * digest/slices/absent arrays, or a {@code schemaTable} that is not a {@code Map} yields
     * the fail-closed {@link #isUndecodable()} sentinel, and a {@code Map} carrying non-{@code
     * byte[]} values fails closed through the same {@code Throwable} guard below.
     *
     * @param decoded              the candidate rep's retained decode result (e.g. from
     *                             {@code EntryRep.decoded()}); {@code null} yields the
     *                             fail-closed sentinel
     * @param referencedFieldNames the field names the predicate references (only these are
     *                             decoded); may be empty
     * @return a fail-closed projection (never {@code null}), identical to what
     *         {@link #projectFields} would return for the same candidate's body
     */
    public static EntryProjection projectReusing(EntryV2Codec.Decoded decoded,
                                                 Set<String> referencedFieldNames) {
        return projectReusing(null, decoded, referencedFieldNames);
    }

    /**
     * Projects a candidate reusing its rep's already-decoded body <b>and</b> that rep's
     * memoised schema chain — the same projection as
     * {@link #projectReusing(EntryV2Codec.Decoded, Set)}, with the one remaining
     * per-candidate decode removed.
     *
     * <p><b>What this removes.</b> After the &sect;4.2 slice reuse, the surviving
     * per-candidate work in {@link #buildProjection} is
     * {@code SchemaChain.decodeChain(entryChainBytes)}. That decode is already bounded by
     * the STD-006 &sect;4.5 chain ceilings ({@code MAX_CHAIN_BYTES} 64&nbsp;KiB /
     * {@code MAX_CHAIN_RECORDS} 64), so the ratified &sect;4.4 ceiling holds with or
     * without this method — but it re-ran <em>per candidate, per evaluation, over
     * byte-identical input</em>, under {@code EntryHolder.confirmAvailability}'s
     * {@code synchronized(handle)} window and on the single {@code OperationJournal}
     * fan-out thread. Memoising it on the rep makes it once-per-rep.
     *
     * <p><b>The memo changes no verdict.</b> The chain is a pure function of the
     * {@code Decoded} it is derived from, and {@link EntryRep#cachedEntryChain} serves it
     * only for that same {@code Decoded}, on the rep that currently holds it — so a hit and
     * a miss produce the same chain and hence the same projection. Everything else, in
     * particular the &sect;A.8 field-count guard and every per-field value decode under the
     * {@link #MAX_PROJECTION_DECODE_BYTES} budget, still runs in full on every call.
     *
     * <p><b>Failures are never cached.</b> The memo is offered only after a chain decode
     * that <em>succeeded</em>; a failing chain therefore fails closed identically on every
     * attempt (contract point&nbsp;2), with no poisoned or negative entry.
     *
     * @param candidate            the rep the {@code decoded} came from, whose chain memo is
     *                             read and (on a miss) populated; {@code null} disables the
     *                             memo and behaves exactly like the two-argument overload
     * @param decoded              the candidate rep's retained decode result (normally
     *                             {@code candidate.decoded()}); {@code null} yields the
     *                             fail-closed sentinel
     * @param referencedFieldNames the field names the predicate references
     * @return a fail-closed projection (never {@code null})
     */
    public static EntryProjection projectReusing(EntryRep candidate,
                                                 EntryV2Codec.Decoded decoded,
                                                 Set<String> referencedFieldNames) {
        if (decoded == null || referencedFieldNames == null) {
            return UNDECODABLE;
        }
        try {
            final byte[] entryDigest = decoded.entrySchemaDigest;
            final byte[][] slices = decoded.sliceBytes;
            final boolean[] absent = decoded.absent;
            final Object table = decoded.schemaTable;
            if (entryDigest == null || slices == null || absent == null
                    || absent.length != slices.length || !(table instanceof Map)) {
                // A Decoded this projection cannot soundly consume (no reuse contract with a
                // foreign provider) => fail closed rather than guess. The caller's fallback to
                // projectFields is a CALLER decision, never a silent downgrade here.
                return UNDECODABLE;
            }
            @SuppressWarnings("unchecked")
            final Map<String, byte[]> schemaTable = (Map<String, byte[]>) table;
            return buildProjection(entryDigest, slices, absent, schemaTable, referencedFieldNames,
                                   candidate, decoded);
        } catch (ProjectionBudgetExceeded budget) {
            return UNDECODABLE_BUDGET;
        } catch (VirtualMachineError vme) {
            throw vme;
        } catch (Throwable t) {
            return UNDECODABLE;
        }
    }

    /**
     * The shared projection build, driven purely by an already-decoded body's parts. Reached
     * from {@link #projectFields} (which decodes the body first) and from
     * {@link #projectReusing} (which does not decode anything). Throws on any failure — both
     * callers wrap it in the identical {@code ProjectionBudgetExceeded} /
     * {@code VirtualMachineError}-rethrow / {@code Throwable}-to-{@link #UNDECODABLE} guard, so
     * the fail-closed semantics and the {@link #MAX_PROJECTION_DECODE_BYTES} value budget are
     * byte-for-byte the same on both paths.
     */
    private static EntryProjection buildProjection(byte[] entryDigest,
                                                   byte[][] slices,
                                                   boolean[] absent,
                                                   Map<String, byte[]> schemaTable,
                                                   Set<String> referencedFieldNames,
                                                   EntryRep chainMemoOwner,
                                                   EntryV2Codec.Decoded chainMemoKey)
            throws Exception {
        // 2. The candidate's OWN leaf-first schema chain + entrySchemaDigest, derived from
        //    the already-decoded body (never a second full decode of the body).
        //    NOTE (documentation only -- see the projectReusing javadoc "Security posture,
        //    precisely" section): this lookup trusts that schemaTable.get(hex(entryDigest))
        //    returns the chain whose OWN leaf digest equals entryDigest. That digest<->chain
        //    binding is proved by the caller's validating decode() and is a PRECONDITION of
        //    this method on the projectReusing path, not re-derived here -- unlike the
        //    idx != slices.length guard below, which IS recomputed on every call.
        //
        //    CHAIN MEMO: decodeChain is deterministic and its input is byte-identical for
        //    every evaluation of one rep, so it is memoised on the rep, keyed by (and served
        //    only for) the very `Decoded` it was derived from. A hit and a miss yield the
        //    same chain, hence the same projection. Nothing below is skipped on a hit: the
        //    §A.8 field-count guard and every per-field value decode still run in full.
        List<AtomicSerialSchemaRecord> chain = null;
        if (chainMemoOwner != null && chainMemoKey != null) {
            Object memo = chainMemoOwner.cachedEntryChain(chainMemoKey);
            if (memo instanceof List) {
                @SuppressWarnings("unchecked")
                List<AtomicSerialSchemaRecord> hit = (List<AtomicSerialSchemaRecord>) memo;
                chain = hit;
            }
        }
        if (chain == null) {
            byte[] entryChainBytes = schemaTable.get(hex(entryDigest));
            ENTRY_CHAIN_DECODES.incrementAndGet();
            // leaf-first. THROWS on any malformed/over-ceiling chain -- and because the memo
            // is offered only AFTER this returns normally, a failure is never cached: the
            // throw propagates to the caller's identical VirtualMachineError-rethrow /
            // Throwable -> UNDECODABLE guard, exactly as before, on every attempt.
            chain = Collections.unmodifiableList(
                    SchemaChain.decodeChain(entryChainBytes, "EntryProjection.entryChain"));
            if (chainMemoOwner != null && chainMemoKey != null) {
                // Refused by the rep unless chainMemoKey is still its own current Decoded.
                chainMemoOwner.cacheEntryChain(chainMemoKey, chain);
            }
        }

        List<String> nsChain = new ArrayList<>(chain.size());
        Map<String, Set<String>> declaredByClass = new LinkedHashMap<>();
        for (AtomicSerialSchemaRecord rec : chain) {
            nsChain.add(rec.className());
            Set<String> names = new LinkedHashSet<>();
            for (AtomicSerialFieldDef f : rec.fields()) {
                names.add(f.wireName());
            }
            declaredByClass.put(rec.className(), Collections.unmodifiableSet(names));
        }

        // 3. (className, fieldName) -> global slice index, in FieldComparator
        //    order: superclass-first (root-first = reverse of the leaf-first
        //    chain), then declared order within each class. This reproduces the
        //    positional slice order EntryRepV2Codec.encode laid down.
        Map<String, Map<String, Integer>> indexByClass = new LinkedHashMap<>();
        int idx = 0;
        for (int c = chain.size() - 1; c >= 0; c--) { // root-first
            AtomicSerialSchemaRecord rec = chain.get(c);
            Map<String, Integer> perClass = new LinkedHashMap<>();
            for (AtomicSerialFieldDef f : rec.fields()) {
                perClass.put(f.wireName(), idx++);
            }
            indexByClass.put(rec.className(), perClass);
        }
        if (idx != slices.length) {
            // Re-derived on every call (both projectFields and projectReusing): decode()'s A.8
            // field-count guard already proves this on the projectFields path, but on the
            // projectReusing path (no fresh decode of body) this IS the field-count check --
            // load-bearing here, not merely defensive.
            return UNDECODABLE;
        }

        // 4. Eagerly decode ONLY the referenced fields. A decode failure of any
        //    one referenced field fails the whole candidate closed (a candidate
        //    whose referenced bytes will not decode canonically is a no-match).
        //    The per-candidate byte budget (§4.3 Option B) is charged cumulatively
        //    across every referenced field's value bytes; exhausting it fails the
        //    whole candidate closed as a (separately-counted) budget exclusion.
        final long[] budgetRemaining = { MAX_PROJECTION_DECODE_BYTES };
        Map<String, Map<String, CelValue>> decoded = new LinkedHashMap<>();
        for (AtomicSerialSchemaRecord rec : chain) {
            Map<String, Integer> perClass = indexByClass.get(rec.className());
            Map<String, CelValue> vals = null;
            for (AtomicSerialFieldDef f : rec.fields()) {
                if (!referencedFieldNames.contains(f.wireName())) continue;
                int i = perClass.get(f.wireName());
                CelValue v = absent[i]
                        ? CelValue.NullV.INSTANCE
                        : decodeSliceValue(slices[i], schemaTable, f.wireType(), budgetRemaining);
                if (vals == null) {
                    vals = new LinkedHashMap<>();
                    decoded.put(rec.className(), vals);
                }
                vals.put(f.wireName(), v);
            }
        }

        return new EntryProjection(
                entryDigest,
                Collections.unmodifiableList(nsChain),
                Collections.unmodifiableMap(declaredByClass),
                decoded);
    }

    // =====================================================================
    // CandidateProjection
    // =====================================================================

    @Override
    public boolean isUndecodable() {
        return undecodable;
    }

    /**
     * Whether this projection is undecodable specifically because the candidate
     * exceeded the {@link #MAX_PROJECTION_DECODE_BYTES} per-candidate decode
     * budget (as opposed to an ordinary canonical-decode failure). B3 uses this
     * to split {@code filter.rejected.projectionBudget} out of the general
     * {@code filter.failClosedExclusions} count (design memo B3 &sect;7). Only
     * meaningful when {@link #isUndecodable()} is {@code true}.
     *
     * @return {@code true} iff this candidate was excluded for blowing the byte budget
     */
    public boolean budgetExceeded() {
        return budgetExceeded;
    }

    @Override
    public List<String> namespaceChain() {
        return namespaceChain;
    }

    @Override
    public boolean declaresField(String className, String fieldName) {
        Set<String> names = declaredByClass.get(className);
        return names != null && names.contains(fieldName);
    }

    @Override
    public CelValue fieldValue(String className, String fieldName) {
        Map<String, CelValue> vals = decoded.get(className);
        CelValue v = (vals == null) ? null : vals.get(fieldName);
        if (v == null) {
            // The evaluator only calls this for a resolved, declared, REFERENCED
            // field (all of which are eagerly decoded above). Reaching here means
            // the caller resolved a field it did not declare referenced -- a wiring
            // bug (an incomplete referenced-field set), never attacker input. Fail
            // loudly rather than fabricate a value.
            throw new IllegalStateException(
                    "EntryProjection: field '" + className + "#" + fieldName
                    + "' was not projected (not in the referenced-field set)");
        }
        return v;
    }

    // =====================================================================
    // Applicability key (contract point 4; not part of CandidateProjection)
    // =====================================================================

    /**
     * The candidate's own {@code entrySchemaDigest} — B3's fail-closed
     * applicability key (design memo B1 &sect;6.1). Returns {@code null} when
     * {@link #isUndecodable()} is {@code true} (an undecodable candidate is
     * excluded before applicability is ever consulted).
     *
     * @return a copy of the 32-byte digest, or {@code null} if undecodable
     */
    public byte[] entrySchemaDigest() {
        return (entrySchemaDigest == null) ? null : entrySchemaDigest.clone();
    }

    // =====================================================================
    // Referenced-field extraction (drives contract point 5)
    // =====================================================================

    /**
     * The set of <b>top-level</b> field names a predicate references — the FIRST
     * {@link ExprNode.SelectorStep} name of every {@link ExprNode.FieldRef} in the AST
     * (including {@code has(...)} targets and {@code in} field lists). Only the first step
     * names a top-level entry field; deeper steps ({@code obj.sub}) name sub-fields of a
     * nested object and are resolved by that nested projection (which decodes all its own
     * scalar sub-fields), NOT by the top-level decode. Flattening every step into this set
     * (the prior behaviour) over-excluded a candidate whenever a top-level field happened to
     * share a name with some FieldRef's nested step: that unrelated top-level field would be
     * decoded and could fail-close the whole candidate. An over-approximation by (first-step)
     * name is still safe — a name a candidate's schema does not declare is simply never decoded.
     *
     * @param predicate the predicate AST (must not be {@code null})
     * @return an immutable set of referenced top-level field names
     */
    public static Set<String> referencedFieldNames(ExprNode predicate) {
        Objects.requireNonNull(predicate, "predicate");
        Set<String> out = new HashSet<>();
        collect(predicate, out);
        return Collections.unmodifiableSet(out);
    }

    private static void collect(ExprNode node, Set<String> out) {
        switch (node) {
            case ExprNode.FieldRef f -> collectSteps(f, out);
            case ExprNode.Has h -> collectSteps(h.target(), out);
            case ExprNode.ListLit l -> { for (ExprNode e : l.elements()) collect(e, out); }
            case ExprNode.Not n -> collect(n.operand(), out);
            case ExprNode.Neg n -> collect(n.operand(), out);
            case ExprNode.And a -> { collect(a.left(), out); collect(a.right(), out); }
            case ExprNode.Or o -> { collect(o.left(), out); collect(o.right(), out); }
            case ExprNode.Eq e -> { collect(e.left(), out); collect(e.right(), out); }
            case ExprNode.Ne e -> { collect(e.left(), out); collect(e.right(), out); }
            case ExprNode.Lt e -> { collect(e.left(), out); collect(e.right(), out); }
            case ExprNode.Le e -> { collect(e.left(), out); collect(e.right(), out); }
            case ExprNode.Gt e -> { collect(e.left(), out); collect(e.right(), out); }
            case ExprNode.Ge e -> { collect(e.left(), out); collect(e.right(), out); }
            case ExprNode.Add e -> { collect(e.left(), out); collect(e.right(), out); }
            case ExprNode.Sub e -> { collect(e.left(), out); collect(e.right(), out); }
            case ExprNode.Mul e -> { collect(e.left(), out); collect(e.right(), out); }
            case ExprNode.Div e -> { collect(e.left(), out); collect(e.right(), out); }
            case ExprNode.Mod e -> { collect(e.left(), out); collect(e.right(), out); }
            case ExprNode.In in -> {
                collect(in.needle(), out);
                switch (in.listOperand()) {
                    case ExprNode.InListOperand.LiteralList ll -> collect(ll.list(), out);
                    case ExprNode.InListOperand.FieldList fl -> collectSteps(fl.field(), out);
                }
            }
            case ExprNode.Cond c -> {
                collect(c.condition(), out);
                collect(c.thenBranch(), out);
                collect(c.elseBranch(), out);
            }
            case ExprNode.Call c -> { for (ExprNode a : c.arguments()) collect(a, out); }
            // Literals reference no field.
            case ExprNode.LitBool ignored -> { }
            case ExprNode.LitInt ignored -> { }
            case ExprNode.LitDouble ignored -> { }
            case ExprNode.LitString ignored -> { }
            case ExprNode.LitBytes ignored -> { }
            case ExprNode.LitNull ignored -> { }
        }
    }

    private static void collectSteps(ExprNode.FieldRef ref, Set<String> out) {
        // Only the FIRST step names a top-level entry field; nested steps (obj.sub) belong to
        // the nested projection, so they must NOT enter the top-level referenced set (design
        // fix: a top-level field sharing a name with a nested step must not be decoded here).
        List<ExprNode.SelectorStep> steps = ref.steps();
        if (steps.isEmpty()) return;
        switch (steps.get(0)) {
            case ExprNode.SelectorStep.Unqual u -> out.add(u.name());
            case ExprNode.SelectorStep.Qual q -> out.add(q.fieldName());
        }
    }

    // =====================================================================
    // Class-free per-slice value decode
    // =====================================================================

    /**
     * Decodes one {@code FieldSlice}'s value <b>class-free</b>, gated on the field's DECLARED
     * {@code wireType} — never via a general object-stream reconstruction. An absent {@code [0]}
     * slice never reaches here (handled by the {@code absent[]} flag). A value {@code [1]} slice is:
     * <ul>
     *   <li>a self-describing scalar object-stream item (empty {@code valueSchemaDigest}) — decoded
     *       by {@link EntryRepV2Codec#decodeScalarSliceValueClassFree}, which decodes ONLY inert
     *       scalars and cross-checks the item's actual wire tag against {@code declaredWireType}
     *       (a constructed {@code @AtomicSerial}/enum/proxy/array/collection item in a scalar slot is
     *       fail-closed, loading no class); or</li>
     *   <li>for a field declared as a scalar array, an array item (also with an empty digest), decoded
     *       by {@link EntryRepV2Codec#decodeScalarArraySliceValueClassFree}; or</li>
     *   <li>a nested {@code @AtomicSerial} object (32-byte {@code valueSchemaDigest} keying a chain in
     *       the body's {@code schemaTable}), projected one level deep via
     *       {@link ObjectCodec#decodeToScalarFieldMapClassFree} — class-free, scalar sub-fields only,
     *       fail-closing any non-scalar (including an attacker-declared {@code enum:}) sub-field
     *       without resolving its class.</li>
     * </ul>
     * The declared {@code wireType} and the actual slice shape are cross-checked: a scalar-declared
     * field carrying a nested-object slice (non-empty digest), or an {@code @AtomicSerial}-declared
     * field carrying a self-describing scalar (empty digest), or any non-scalar/non-{@code
     * @AtomicSerial} declared type, is fail-closed. Throws on anything it cannot soundly and
     * class-freely map — the caller turns that into a fail-closed no-match.
     */
    private static CelValue decodeSliceValue(byte[] sliceBytes, Map<String, byte[]> schemaTable,
                                             String declaredWireType, long[] budgetRemaining) throws Exception {
        DerReader r = new DerReader(sliceBytes);
        Tag tag = r.peekTag();
        if (SLICE_ABSENT.equals(tag)) {
            // Defensive: absent is normally routed via absent[]; a bare absent here is null.
            return CelValue.NullV.INSTANCE;
        }
        if (!SLICE_VALUE.equals(tag)) {
            throw new DerException("EntryProjection: FieldSlice tag must be [0]/[1], got " + tag);
        }
        r.readTlvHeader(); // step into the [1] IMPLICIT SEQUENCE content
        byte[] valueSchemaDigest = r.readOctetString();
        byte[] payload = r.readOctetString();

        // Charge the candidate-value bytes against the per-candidate budget (§4.3
        // Option B). For a nested @AtomicSerial object `payload` is the entire
        // nested body, so charging its length here cumulatively bounds the full
        // decodeToScalarFieldMapClassFree descent below (the has(obj) amplifier).
        budgetRemaining[0] -= payload.length;
        if (budgetRemaining[0] < 0) {
            throw new ProjectionBudgetExceeded();
        }

        if (valueSchemaDigest.length == 0) {
            // Self-describing scalar slice. A field DECLARED @AtomicSerial must carry a nested
            // digest, not an empty one -- an empty digest here for such a field is a
            // declared/actual mismatch, fail-closed.
            if ("@AtomicSerial".equals(declaredWireType)) {
                throw new DerException("EntryProjection: field declared @AtomicSerial carries a"
                        + " self-describing (non-nested) slice -- declared/actual mismatch");
            }
            if (DerFieldStore.isScalarArrayWireType(declaredWireType)) {
                return toListCelValue(declaredWireType,
                        EntryRepV2Codec.decodeScalarArraySliceValueClassFree(
                                declaredWireType, payload, MAX_PROJECTED_ARRAY_ELEMENTS));
            }
            Object v = EntryRepV2Codec.decodeScalarSliceValueClassFree(declaredWireType, payload);
            if (v == EntryRepV2Codec.NON_SCALAR_SLICE) {
                // Non-scalar declared type, tag mismatch (object/enum/proxy/array/collection item
                // in a scalar slot), or malformed content -- class-free fail-closed.
                throw new DerException("EntryProjection: referenced field (declared '"
                        + declaredWireType + "') is not a class-free-decodable scalar -- fail-closed");
            }
            return toScalarCelValue(v);
        }

        // Non-empty valueSchemaDigest => nested @AtomicSerial value. ONLY a field DECLARED
        // @AtomicSerial may carry one; a scalar-declared field with a nested-object slice is a
        // type-confusion attempt -> fail-closed (never routed to a reconstructor).
        if (!"@AtomicSerial".equals(declaredWireType)) {
            throw new DerException("EntryProjection: field declared '" + declaredWireType
                    + "' carries a nested @AtomicSerial value (non-empty valueSchemaDigest)"
                    + " -- declared/actual mismatch, fail-closed");
        }
        byte[] chainBytes = schemaTable.get(hex(valueSchemaDigest));
        if (chainBytes == null) {
            throw new DerException("EntryProjection: valueSchemaDigest not in schemaTable");
        }
        List<AtomicSerialSchemaRecord> nestedChain =
                SchemaChain.decodeChain(chainBytes, "EntryProjection.nested");
        SchemaChain.Result nestedResult = SchemaChain.linkAndGetLeafDigest(nestedChain);
        // Class-free, scalar-only field-map decode: loads no class, runs no constructor, and
        // fail-closes any non-scalar (incl. attacker-declared enum:) sub-field.
        LinkedHashMap<String, Map<String, Object>> fieldMap =
                ObjectCodec.decodeToScalarFieldMapClassFree(nestedResult, payload);
        return new CelValue.ObjectV(FieldMapProjection.of(nestedChain, fieldMap));
    }

    /**
     * Maps a class-free decoded scalar array to a CEL list. A null element fails
     * closed: a CEL list holds values of one scalar type.
     */
    private static CelValue toListCelValue(String wireType, Object array) throws DerException {
        if (array == null) {
            return CelValue.NullV.INSTANCE;
        }
        if (array == EntryRepV2Codec.NON_SCALAR_SLICE) {
            throw new DerException("EntryProjection: referenced field is not an array of its"
                    + " declared type '" + wireType + "', or has more than "
                    + MAX_PROJECTED_ARRAY_ELEMENTS + " elements -- fail-closed");
        }
        final int n = Array.getLength(array);
        final List<CelValue> elements = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            Object element = Array.get(array, i);
            if (element == null) {
                throw new DerException("EntryProjection: null element in '" + wireType
                        + "' -- fail-closed");
            }
            elements.add(toScalarCelValue(element));
        }
        final CelType elementType = DerSchemaChainView.arrayElementType(wireType)
                .orElseThrow(() -> new DerException(
                        "EntryProjection: unsupported array type " + wireType));
        return new CelValue.ListV(elementType, elements);
    }

    /** Maps a class-free decoded scalar Java value to its {@link CelValue}; throws for any non-scalar. */
    static CelValue toScalarCelValue(Object v) {
        if (v == null) return CelValue.NullV.INSTANCE;
        if (v instanceof Boolean b) return new CelValue.BoolV(b);
        if (v instanceof Byte x) return new CelValue.IntV(x.longValue());
        if (v instanceof Short x) return new CelValue.IntV(x.longValue());
        if (v instanceof Integer x) return new CelValue.IntV(x.longValue());
        if (v instanceof Long x) return new CelValue.IntV(x);
        if (v instanceof Float f) return new CelValue.DoubleV(f.doubleValue());
        if (v instanceof Double d) return new CelValue.DoubleV(d);
        if (v instanceof String s) return new CelValue.StringV(s);
        if (v instanceof byte[] by) return new CelValue.BytesV(by.clone());
        // char/Character is deliberately NOT a projectable scalar: the class-free scalar decoders
        // never produce one (char is fail-closed like enum/collection), matching the file's scope
        // doc and the verifier (which defers char). enum / collection / array / nested object /
        // anything else: not a scalar this projection can produce class-free => fail-closed here.
        throw new IllegalStateException(
                "EntryProjection: field value type " + v.getClass().getName()
                + " is not a projectable scalar");
    }

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    /** Lowercase hex, matching EntryRepV2Codec.decode's schemaTable keying. */
    private static String hex(byte[] b) {
        char[] c = new char[b.length * 2];
        for (int i = 0; i < b.length; i++) {
            c[i * 2] = HEX[(b[i] >> 4) & 0xF];
            c[i * 2 + 1] = HEX[b[i] & 0xF];
        }
        return new String(c);
    }

    // =====================================================================
    // Nested @AtomicSerial object projection (one level, class-free)
    // =====================================================================

    /**
     * A class-free projection over a nested {@code @AtomicSerial} object's own
     * {@code className -> (fieldName -> value)} field-map (from {@link
     * ObjectCodec#decodeToFieldMap}). Supports {@code has(obj)} and a single
     * {@code obj.scalar} selector step. Its own scalar sub-fields are mapped
     * eagerly; a sub-field of a non-scalar kind (a deeper {@code @AtomicSerial}
     * object, collection, enum, ...) that {@code decodeToFieldMap} produced but
     * this bounded descent cannot map to a scalar renders the nested projection
     * {@link #isUndecodable()} — the evaluator then fail-closes at that selector
     * step (sound; deep nesting is deferred, matching {@code
     * DerSchemaChainView.nestedSchema()}).
     */
    private static final class FieldMapProjection implements CandidateProjection {

        private final boolean undecodable;
        private final List<String> namespaceChain;              // leaf-first
        private final Map<String, Set<String>> declaredByClass; // schema presence (all decoded fields)
        private final Map<String, Map<String, CelValue>> values;

        private FieldMapProjection(boolean undecodable,
                                   List<String> namespaceChain,
                                   Map<String, Set<String>> declaredByClass,
                                   Map<String, Map<String, CelValue>> values) {
            this.undecodable = undecodable;
            this.namespaceChain = namespaceChain;
            this.declaredByClass = declaredByClass;
            this.values = values;
        }

        static FieldMapProjection of(List<AtomicSerialSchemaRecord> leafFirstChain,
                                     LinkedHashMap<String, Map<String, Object>> fieldMap) {
            try {
                // decodeToFieldMap returns superclass-first; the projection wants leaf-first.
                List<String> nsRootFirst = new ArrayList<>(fieldMap.keySet());
                List<String> nsChain = new ArrayList<>(nsRootFirst);
                Collections.reverse(nsChain);

                Map<String, Set<String>> declaredByClass = new LinkedHashMap<>();
                Map<String, Map<String, CelValue>> values = new LinkedHashMap<>();
                for (Map.Entry<String, Map<String, Object>> e : fieldMap.entrySet()) {
                    // decode is strict (STD-006 §3.9): every schema field of the class is
                    // present in the map, so its key set is the class's declared-field set.
                    Set<String> names = new LinkedHashSet<>(e.getValue().keySet());
                    declaredByClass.put(e.getKey(), Collections.unmodifiableSet(names));
                    Map<String, CelValue> perClass = new LinkedHashMap<>();
                    for (Map.Entry<String, Object> fe : e.getValue().entrySet()) {
                        perClass.put(fe.getKey(), toScalarCelValue(fe.getValue()));
                    }
                    values.put(e.getKey(), perClass);
                }
                return new FieldMapProjection(false,
                        Collections.unmodifiableList(nsChain),
                        Collections.unmodifiableMap(declaredByClass),
                        values);
            } catch (RuntimeException notScalar) {
                // A sub-field this bounded one-level descent cannot map class-free =>
                // the nested projection is undecodable (fail-closed at the next step).
                return new FieldMapProjection(true, List.of(), Map.of(), Map.of());
            }
        }

        @Override public boolean isUndecodable() { return undecodable; }
        @Override public List<String> namespaceChain() { return namespaceChain; }
        @Override public boolean declaresField(String className, String fieldName) {
            Set<String> names = declaredByClass.get(className);
            return names != null && names.contains(fieldName);
        }
        @Override public CelValue fieldValue(String className, String fieldName) {
            Map<String, CelValue> perClass = values.get(className);
            CelValue v = (perClass == null) ? null : perClass.get(fieldName);
            if (v == null) {
                throw new IllegalStateException(
                        "EntryProjection: nested field '" + className + "#" + fieldName
                        + "' is not present");
            }
            return v;
        }
    }
}
