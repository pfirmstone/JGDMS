/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package au.net.zeus.jgdms.der.marshal;

import au.net.zeus.jgdms.der.DerException;
import au.net.zeus.jgdms.der.getarg.ResolutionContext;
import au.net.zeus.jgdms.der.object.ObjectCodec;
import au.net.zeus.jgdms.der.schema.SchemaChain;
import au.net.zeus.jgdms.der.schema.SchemaGenerator;

import java.io.IOException;
import java.io.InvalidObjectException;
import java.util.Arrays;
import java.util.Objects;
import net.jini.io.context.DeserializationCompletion;

/**
 * Entry point for Phase 5.2: decode a {@link MarshalledInstanceRecord} using
 * the embedded (at-marshal-time) schema, not the receiver's current
 * {@code serialForm()}.
 *
 * <h2>S7.8 normative rule -- embedded schema is authoritative</h2>
 * <p>
 * The {@code schemaBytes} embedded in a {@code MarshalledInstanceRecord} are the
 * authoritative, permanent schema for decoding {@code payloadBytes}. The receiver
 * <b>MUST</b> use this embedded schema to populate {@code GetArg}, not its own
 * current {@code serialForm()}. The receiver's {@code serialForm()} describes what
 * its code can <em>process</em>; the embedded schema describes what the data
 * <em>contains</em>. The {@code @AtomicSerial} {@code GetArg} layer bridges any
 * divergence at runtime.
 *
 * <h2>Three decoding cases (S3.9)</h2>
 * <p>
 * In all three cases the payload is laid out by the embedded chain. The receiver's own
 * {@code serialForm()} parameters decide which of the transmitted fields are decoded, and
 * admit each against the receiver's declaration ({@code ObjectCodec.buildStores}):
 * <dl>
 *   <dt><b>Case (a)</b> -- schema digest matches code.</dt>
 *   <dd>{@code schemaDigest} in the record equals the digest computed from the
 *       receiver's own current {@code serialForm()} chain. Schema and code are
 *       identical. This is the primary (fast) path.</dd>
 *
 *   <dt><b>Case (b)</b> -- embedded schema has MORE fields than the receiver knows.</dt>
 *   <dd>The sender was newer than the receiver. The embedded schema carries fields
 *       that the receiver's serial form does not declare. Those fields are kept as raw
 *       bytes and never decoded. No error occurs. Backward-compatibility: new data, old code.</dd>
 *
 *   <dt><b>Case (c)</b> -- embedded schema has FEWER fields than the receiver expects.</dt>
 *   <dd>The receiver was updated after the data was serialised. The receiver's
 *       constructor calls {@code arg.get(name, default)} for fields that are absent
 *       from the embedded schema; the default is returned. No error occurs.
 *       Forward-compatibility: old data, new code.</dd>
 * </dl>
 *
 * <h2>Divergence detection result</h2>
 * <p>
 * {@link #decodeMarshalledInstance(MarshalledInstanceRecord, Class)} returns a
 * {@link Result} that exposes the decoded object together with the detected
 * {@link SchemaCase} ({@code A}, {@code B}, or {@code C}), useful for testing and
 * diagnostics.
 *
 * <h2>GetArg bridge</h2>
 * <p>
 * The decoding always delegates to
 * {@link ObjectCodec#decodeHierarchy(Class, SchemaChain.Result, byte[])} with the
 * <em>embedded chain</em> as the second argument. This means the {@link
 * au.net.zeus.jgdms.der.getarg.DerFieldStore} per class is populated from the
 * embedded schema's field list, restricted to the parameters the receiver's own
 * {@code serialForm()} declares.
 * The receiver's constructor then issues {@code arg.get(name, default)} calls; each
 * either finds a value in the store (data was present in the payload) or returns the
 * declared default (data was absent from the embedded schema). The store silently
 * holds any extra fields the receiver's code did not request.
 */
public final class MarshalledInstanceCodec {

    private MarshalledInstanceCodec() {
        throw new AssertionError("no instances");
    }

    // =========================================================================
    // Schema-divergence case enumeration
    // =========================================================================

    /**
     * The three decoding cases from JGDMS-STD-006 S3.9.
     * "The schema" in all three cases is the MarshalledInstance embedded schema.
     */
    public enum SchemaCase {
        /**
         * (a) The embedded schema digest matches the digest computed from the
         * receiver's own current {@code serialForm()} chain. Schema and code are
         * identical. Primary (fast) path.
         */
        A_MATCH,

        /**
         * (b) The embedded schema digest does NOT match the receiver's own digest.
         * Schema and code have diverged. The {@code GetArg} layer absorbs the
         * divergence (extra fields in the embedded store are silently ignored;
         * missing fields from the receiver's perspective return defaults). This
         * covers both "sender newer" and "sender older" -- both produce a mismatch.
         *
         * <p>Per S3.9, "case (b)" labels the "sender was newer" sub-case and
         * "case (c)" labels "receiver was newer"; both are detected as a
         * non-matching digest here. {@link #B_OR_C_MISMATCH} covers both.
         */
        B_OR_C_MISMATCH
    }

    // =========================================================================
    // Result record
    // =========================================================================

    /**
     * Result of {@link #decodeMarshalledInstance}, containing the decoded object
     * and the detected {@link SchemaCase}.
     *
     * @param <T>         the decoded type
     * @param object      the constructed instance
     * @param schemaCase  whether the embedded and receiver schemas matched
     */
    public record Result<T>(T object, SchemaCase schemaCase) {}

    // =========================================================================
    // Public entry point
    // =========================================================================

    /**
     * Decodes a {@link MarshalledInstanceRecord} using the embedded (at-marshal-time)
     * schema chain, not the receiver's current {@code serialForm()}.
     *
     * <h2>Steps</h2>
     * <ol>
     *   <li>Parse {@code rec.schemaBytes()} -> embedded chain (leaf-first).</li>
     *   <li>Compute the receiver's own current digest via
     *       {@link SchemaGenerator#generateChain(Class)}.{@link SchemaChain.Result#leafDigest()}.
     *       Compare to {@code rec.schemaDigest()}.
     *       Equal -> case (a). Unequal -> case (b)/(c).</li>
     *   <li><b>Always</b> decode the payload using the <em>embedded chain</em> via
     *       {@link ObjectCodec#decodeHierarchy(Class, SchemaChain.Result, byte[])}.
     *       The embedded schema builds the per-class {@link
     *       au.net.zeus.jgdms.der.getarg.DerFieldStore}s. The receiver's
     *       {@code (GetArg)} constructor then calls {@code arg.get()} for the fields
     *       it knows; an embedded field the receiver does not declare is kept as raw bytes and never decoded; absent
     *       fields return their {@code get(name, default)} defaults.</li>
     *   <li>Return the constructed object together with the detected
     *       {@link SchemaCase}.</li>
     * </ol>
     *
     * <p>The receiver's {@code serialForm()} is queried to compute the digest for
     * schema-match detection (step 2), and its parameters decide which transmitted
     * fields are decoded and admit each before construction
     * ({@code ObjectCodec.buildStores}).
     *
     * @param <T>            the expected return type
     * @param rec            the {@code MarshalledInstanceRecord} to decode
     * @param receiverClass  the receiver's class; must be assignable-to by the
     *                       chain's leaf class; used for assignability check and
     *                       digest computation
     * @return a {@link Result} with the constructed object and detected schema case
     * @throws DerException           if the DER encoding is malformed
     * @throws InvalidObjectException if the class's {@code check(GetArg)} fails
     * @throws IOException            if construction fails with an {@link IOException}
     * @throws ClassNotFoundException if a class named in the schema cannot be loaded
     * @throws NullPointerException   if any argument is null
     */
    public static <T> Result<T> decodeMarshalledInstance(
            MarshalledInstanceRecord rec,
            Class<T> receiverClass)
            throws DerException, IOException, ClassNotFoundException {
        return decodeMarshalledInstance(rec, receiverClass, null, ResolutionContext.NONE);
    }

    /**
     * As {@link #decodeMarshalledInstance(MarshalledInstanceRecord, Class)}, threading a
     * decode-unit completion token into the constructed {@code DerGetArg}s so a decoded
     * DGC live reference can register its batched {@code dirty} on the per-decode-unit
     * token (used on the JERI/DER stream path; {@code null} for a standalone decode).
     *
     * <p>The {@code resolution} is the endpoint-assigned {@link ResolutionContext} (the
     * unmarshalling stream's loaders + integrity settings), threaded into the constructed
     * {@code DerGetArg}s so nested classes resolve against the endpoint loader -- NOT the
     * thread-context loader (the Warres failure) -- and so trusted resolution code such as
     * {@code DerProxySerializer} can reach the loaders through a narrow package-private channel
     * (NOT {@code getObjectStreamContext()}), without broadcasting these capabilities to every
     * object in the graph. Use {@link ResolutionContext#NONE} for a standalone decode.
     *
     * @param <T>            the expected return type
     * @param rec            the {@code MarshalledInstanceRecord} to decode
     * @param receiverClass  the receiver's class
     * @param decodeUnit     the per-decode-unit completion sink, or {@code null}
     * @param resolution     the endpoint-assigned resolution context (must not be {@code null})
     * @return a {@link Result} with the constructed object and detected schema case
     * @throws DerException           if the DER encoding is malformed
     * @throws IOException            if construction fails with an {@link IOException}
     * @throws ClassNotFoundException if a class named in the schema cannot be loaded
     * @throws NullPointerException   if {@code rec} or {@code receiverClass} is null
     */
    public static <T> Result<T> decodeMarshalledInstance(
            MarshalledInstanceRecord rec,
            Class<T> receiverClass,
            DeserializationCompletion decodeUnit,
            ResolutionContext resolution)
            throws DerException, IOException, ClassNotFoundException {
        return decodeMarshalledInstance(rec, receiverClass, null, decodeUnit, resolution);
    }

    /**
     * As {@link #decodeMarshalledInstance(MarshalledInstanceRecord, Class, DeserializationCompletion,
     * ResolutionContext)}, for a caller that has ALREADY verified {@code rec}'s embedded
     * schema chain through {@link SchemaChain#decodeChain} and holds the result (the stream
     * layer, whose dedup table verified the chain at the record's chain site and built
     * {@code rec} from that same chain). The chain is used by reference instead of being
     * parsed from {@code rec}'s bytes again. The record's {@code schemaDigest} field is still
     * checked against the chain's leaf digest, so a record whose digest field disagrees with
     * the chain it is handed is rejected exactly as the self-parsing path rejects it.
     *
     * @param verifiedChain the verified parse of {@code rec}'s {@code schemaBytes}, or
     *                      {@code null} to parse {@code rec}'s chain here
     */
    public static <T> Result<T> decodeMarshalledInstance(
            MarshalledInstanceRecord rec,
            Class<T> receiverClass,
            SchemaChain.Result verifiedChain,
            DeserializationCompletion decodeUnit,
            ResolutionContext resolution)
            throws DerException, IOException, ClassNotFoundException {
        return decodeMarshalledInstance(rec, receiverClass, verifiedChain, decodeUnit, resolution,
                ObjectCodec::checkPermittedBeforeLocalSchema);
    }

    /**
     * Testable seam: the gate that runs before the local schema is read is passed in, so a
     * test can refuse a class without installing a process-wide {@link SecurityManager}.
     * Production code always passes {@link ObjectCodec#checkPermittedBeforeLocalSchema(Class)}.
     */
    static <T> Result<T> decodeMarshalledInstance(
            MarshalledInstanceRecord rec,
            Class<T> receiverClass,
            SchemaChain.Result verifiedChain,
            DeserializationCompletion decodeUnit,
            ResolutionContext resolution,
            java.util.function.Consumer<Class<?>> gateBeforeLocalSchema)
            throws DerException, IOException, ClassNotFoundException {

        Objects.requireNonNull(rec,           "rec");
        Objects.requireNonNull(receiverClass, "receiverClass");

        // The local schema is consulted below (generateChain / verifiedLocalChain), which
        // invokes serialForm() and so initialises receiverClass and its @AtomicSerial
        // ancestors. A class the ATOMIC gate refuses must not be initialised, so the gate
        // comes first. It runs again, on everything about to be constructed, in ObjectCodec.
        gateBeforeLocalSchema.accept(receiverClass);

        if (verifiedChain != null) {
            if (!Arrays.equals(verifiedChain.leafDigest(), rec.schemaDigest())) {
                throw new DerException(
                        "MarshalledInstanceRecord: schemaDigest field does not match the digest"
                        + " of the embedded leaf schema record for class '"
                        + verifiedChain.chain().get(0).className()
                        + "' -- rejected (STD-006 S7.8 schemaDigest verification)");
            }
            SchemaCase verifiedCase;
            try {
                verifiedCase = Arrays.equals(
                        SchemaGenerator.generateChain(receiverClass).leafDigest(), rec.schemaDigest())
                        ? SchemaCase.A_MATCH : SchemaCase.B_OR_C_MISMATCH;
            } catch (DerException e) {
                verifiedCase = SchemaCase.B_OR_C_MISMATCH;
            }
            T verifiedObject = ObjectCodec.decodeHierarchy(
                    receiverClass, verifiedChain, rec.payloadView(), decodeUnit, resolution);
            return new Result<>(verifiedObject, verifiedCase);
        }

        // Step 1+2: obtain the verified embedded chain and decide the schema case.
        //
        // Fast path (SOW-DER-Codec-Performance T4). The leaf class was already resolved by
        // name through the endpoint ResolutionContext before this call (this method receives
        // the Class, never a name). If the transmitted chain bytes are BYTE-IDENTICAL to the
        // canonical chain this node generates for that class, and the sender's schemaDigest
        // field equals that chain's leaf digest, then the chain is exactly the locally
        // generated one: it is already parsed, cross-checked and digest-bound, so re-parsing
        // it is redundant. This is a comparison AGAINST a locally generated, class-keyed
        // value; nothing from the wire is cached. Any inequality -- an evolved sender, a
        // tampered chain, a wrong schemaDigest field -- takes the full path below unchanged
        // (which still rejects whatever it rejected before). The fast path can only accept
        // what the full path accepts.
        SchemaChain.Result embeddedChain;
        SchemaCase schemaCase;
        // The "local chain" here is verified through SchemaChain.decodeChain (ceilings, Merkle
        // cross-check, completeness, canonical form) before it is trusted -- once per class --
        // so this path applies the same checks as the full path below.
        SchemaChain.Result fast = rec.verifiedLocalChain(receiverClass, "MarshalledInstanceRecord");
        if (fast != null && Arrays.equals(fast.leafDigest(), rec.schemaDigest())) {
            embeddedChain = fast;
            schemaCase = SchemaCase.A_MATCH;
        } else {
            // Step 1: parse the embedded schema chain (full verification)
            embeddedChain = rec.decodeSchemaChainAsResult();

            // Step 2: compare embedded digest to receiver's own current digest
            try {
                SchemaChain.Result receiverChain = SchemaGenerator.generateChain(receiverClass);
                schemaCase = Arrays.equals(receiverChain.leafDigest(), rec.schemaDigest())
                        ? SchemaCase.A_MATCH
                        : SchemaCase.B_OR_C_MISMATCH;
            } catch (DerException e) {
                // If the receiver class has no @AtomicSerial serialForm() we cannot compute
                // its current digest -- treat as a mismatch (case b/c) and proceed with the
                // embedded schema, which is always correct.
                schemaCase = SchemaCase.B_OR_C_MISMATCH;
            }
        }

        // Step 3: ALWAYS decode using the embedded chain (S7.8 normative).
        // The embedded schema drives the decode. The receiver's own serialForm() parameters
        // decide which transmitted fields are decoded at all and admit each against the
        // receiver's declaration, before construction (ObjectCodec.buildStores).
        T object = ObjectCodec.decodeHierarchy(
                receiverClass,
                embeddedChain,
                rec.payloadView(),
                decodeUnit,
                resolution);

        return new Result<>(object, schemaCase);
    }
}
