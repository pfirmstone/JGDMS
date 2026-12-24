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

package au.net.zeus.jgdms.der.stream;

import au.net.zeus.jgdms.der.DerEncoder;
import au.net.zeus.jgdms.der.DerException;
import au.net.zeus.jgdms.der.DerInputLimits;
import au.net.zeus.jgdms.der.DerReader;
import au.net.zeus.jgdms.der.DerUtf8;
import au.net.zeus.jgdms.der.DerWriter;
import au.net.zeus.jgdms.der.Tag;
import au.net.zeus.jgdms.der.getarg.ResolutionContext;
import au.net.zeus.jgdms.der.marshal.MarshalledInstanceCodec;
import au.net.zeus.jgdms.der.marshal.MarshalledInstanceRecord;
import au.net.zeus.jgdms.der.object.ObjectCodec;
import au.net.zeus.jgdms.der.object.ProxyWireSupport;
import au.net.zeus.jgdms.der.object.RawWireFormRetaining;
import au.net.zeus.jgdms.der.getarg.DerFieldStore;
import java.util.Arrays;
import au.net.zeus.jgdms.der.schema.SchemaGenerator;
import au.net.zeus.jgdms.der.schema.SchemaChain;
import net.jini.export.DynamicProxyCodebaseAccessor;
import net.jini.export.ProxyAccessor;
import net.jini.io.context.DeserializationCompletion;
import net.jini.security.Security;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.DeSerializationPermission;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.AccessControlContext;
import java.security.AccessController;
import java.security.Permission;
import java.security.PrivilegedAction;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Engine for DER object-stream encoding and decoding (JGDMS-STD-008 sec.15.5,
 * Increment 1; boxed-scalar top-level items sec.15.2.1).
 *
 * <h2>Context-tag scheme for self-describing object items</h2>
 * <p>
 * Each object written through {@link #writeObject} / read through
 * {@link #readObject} is a context-specific TLV whose tag number encodes the
 * item kind:
 * <pre>
 *   [0]  PRIMITIVE   -- NULL reference (length 0)
 *   [1]  CONSTRUCTED -- @AtomicSerial object; content = MarshalledInstanceRecord DER SEQUENCE
 *   [2]  PRIMITIVE   -- boxed java.lang.Boolean; content = canonical BOOLEAN octet (0x00/0xFF)
 *   [3]  PRIMITIVE   -- java.lang.String; content = UTF8String value bytes
 *   [4]  PRIMITIVE   -- boxed java.lang.Byte; content = canonical minimal INTEGER content
 *   [5]  PRIMITIVE   -- byte[]; content = OCTET STRING value bytes
 *   [6]  PRIMITIVE   -- boxed java.lang.Short; content = canonical minimal INTEGER content
 *   [7]  CONSTRUCTED -- enum constant; content = UTF8String(declaringClassName) ++ UTF8String(constantName)
 *   [8]  CONSTRUCTED -- bare java.lang.reflect.Proxy; content = INTEGER ifaceCount ++ ifaceName(UTF8String)* ++ [1] @AtomicSerial InvocationHandler
 *   [9]  CONSTRUCTED -- top-level value array; content = UTF8String(arrayWireType) ++ element SEQUENCE
 *   [10] PRIMITIVE   -- boxed java.lang.Integer; content = canonical minimal INTEGER content
 *   [11] PRIMITIVE   -- boxed java.lang.Long; content = canonical minimal INTEGER content
 *   [12] PRIMITIVE   -- boxed java.lang.Float; content = canonical 4-byte IEEE-754 OCTET STRING content
 *   [13] PRIMITIVE   -- boxed java.lang.Double; content = canonical 8-byte IEEE-754 OCTET STRING content
 *   [14] PRIMITIVE   -- boxed java.lang.Character; content = canonical Unicode codepoint INTEGER content
 *   [15] PRIMITIVE   -- stream-format version octet (8F 01 01) -- NOT an object item: the
 *                       mandatory FIRST TLV of every object stream (STD-006 Appendix C
 *                       sec.C.5.2); anywhere else it is rejected by the readObject catch-all
 *   [16] CONSTRUCTED -- top-level Collection/Map VALUE; content = UTF8String(collectionWireType)
 *                       ++ collectionTLV (SET OF 0x31 for set:/bag:/map:, SEQUENCE OF 0x30 for
 *                       orderedset:/list:/orderedmap:). Emitted ONLY by the typed writeCollection
 *                       entry point (the untyped writeObject still rejects a bare collection);
 *                       its interior is EXCLUDED from schema-chain dedup (like [8], sec.C.6.5)
 * </pre>
 *
 * <h2>Stream format: version octet + mandatory schema-chain dedup (STD-006 Appendix C)</h2>
 * <p>
 * Every DER object stream begins with the {@code [15]} stream-format version octet
 * ({@code 8F 01 01}); a stream that does not (including the superseded pre-dedup trunk
 * format) or that names an unknown version is hard-rejected at the first TLV. At every
 * chain site ([1] items, nested {@code @AtomicSerial} records, [9] {@code @AtomicSerial}
 * array elements) the stream carries the Appendix C dedup productions: the first
 * occurrence of a schema-chain identity travels as {@code fullChain [0]}, every
 * subsequent occurrence as a 32-byte {@code chainRef [1]} — unconditionally (dedup is
 * the format, not a mode, sec.C.9). {@link StreamSchemaDedup} holds the per-stream
 * tables and the transform; every {@code [8]} proxy interior is excluded byte-region-wide
 * (sec.C.6.5), and the record-level capture context ({@code streamFormat = false},
 * sec.C.1.2 item 3) uses neither the version octet nor the dedup productions.
 * Context class = 0x80 (primitive) / 0xA0 (constructed); constructed bit set only for
 * [1], [7], [8], [9], [16]. Single-byte tags: [0]-&gt;0x80, [1]-&gt;0xa1, [2]-&gt;0x82, [3]-&gt;0x83,
 * [4]-&gt;0x84, [5]-&gt;0x85, [6]-&gt;0x86, [7]-&gt;0xa7, [8]-&gt;0xa8, [9]-&gt;0xa9, [10]-&gt;0x8a,
 * [11]-&gt;0x8b, [12]-&gt;0x8c, [13]-&gt;0x8d, [14]-&gt;0x8e, [16]-&gt;0xb0.
 * (A {@code java.lang.reflect.Proxy} whose interfaces + {@code @AtomicSerial} handler are
 * locally resolvable is transmitted bare as [8]; one that needs a codebase download is
 * instead substituted by a {@code ProxySerializer} and rides the [1] path, per STD-008 sec.15.2.
 * Interface names in a [8] item are resolved TOLERANTLY: a name that fails to resolve locally is
 * dropped rather than failing the whole item, provided at least one interface still resolves --
 * see {@link au.net.zeus.jgdms.der.object.ProxyWireSupport} and
 * {@link au.net.zeus.jgdms.der.object.RawWireFormRetaining}, which also preserve the full
 * original wire bytes for a byte-for-byte-faithful later re-forward of a narrowed proxy.)
 *
 * <h3>Boxed-scalar tag allocation (STD-008 sec.15.2.1)</h3>
 * <p>
 * [2]/[4]/[6] fill the gaps the original [0]/[1]/[3]/[5]/[7]/[8]/[9] allocation left
 * unused; [10]-[14] is a contiguous run for the remaining five boxed types once the gaps
 * ran out. Eight DISTINCT tags are used -- one per boxed type -- rather than a single
 * shared "boxed primitive" tag, because {@code byte}/{@code short}/{@code int}/
 * {@code long} all encode on the wire as the identical DER INTEGER content and the
 * context tag is the ONLY type carrier at top level (there is no schema to consult): a
 * boxed {@code Integer} MUST decode back as an {@code Integer}, never silently as a
 * {@code Long} or {@code Short} of the same numeric value (board guidance sec.2.1 H2 --
 * distinct-tag discipline). All eight are PRIMITIVE (non-constructed) tags: a boxed
 * scalar carries a single inert value, never a nested TLV structure.
 * <p>
 * <b>This is a DIFFERENT namespace from STD-006 sec.3.12's {@code AnyElement} scalar
 * tags.</b> {@code AnyElement CHOICE} (the {@code ObjectCodec}/field-level polymorphic-slot
 * scheme) also numbers its scalar arms [0]-[9] -- a completely separate grammar, decoded
 * only for a polymorphic <em>field</em> value nested inside an already-identified
 * {@code @AtomicSerial} record's own payload bytes, never for a top-level stream item.
 * The two numeric spaces happen to overlap (e.g. this class's [2] boxed-{@code Boolean}
 * vs. {@code AnyElement}'s {@code scalarShort [2]}) but no decoder ever reads one
 * grammar's tag against the other's meaning: {@link #readObject} only ever dispatches on
 * the outermost item of a {@code writeObject}/{@code readObject} call; {@code AnyElement}
 * bytes only ever appear inside a payload already routed there by {@code ObjectCodec}'s
 * own decoder.
 *
 * <h2>No handle table -- pure value-tree, deterministic (STD-008 sec.15.3)</h2>
 * <p>
 * There is NO handle table and NO back-reference: every object occurrence is encoded in
 * full, by VALUE. This keeps the stream a deterministic (canonical-DER) function of the
 * argument values rather than of object identity or write order, and it carries no
 * aliasing. It loses nothing real -- {@code @AtomicSerial} deserialization defensively
 * copies and re-checks invariants per object, so shared identity is never preserved across
 * the boundary anyway (a deliberate security property). Reference cycles are consequently
 * impossible to express. A back-reference-style context tag is not part of the grammar:
 * any tag number this class does not explicitly recognise above (including a would-be
 * back-reference marker) is rejected fail-secure by {@link #readObject}'s final catch-all.
 */
final class DerObjectStreamCodec {

    // =========================================================================
    // Context tags (single byte, pre-computed)
    // =========================================================================

    /** [0] primitive context tag: NULL reference. */
    private static final Tag CTX_NULL        = new Tag(Tag.CLASS_CONTEXT, false, 0);
    /** [1] constructed context tag: @AtomicSerial object (MarshalledInstanceRecord). */
    private static final Tag CTX_ATOMIC      = new Tag(Tag.CLASS_CONTEXT, true,  1);
    /** [3] primitive context tag: java.lang.String (UTF8String content). */
    private static final Tag CTX_STRING      = new Tag(Tag.CLASS_CONTEXT, false, 3);
    /** [5] primitive context tag: byte[] (OCTET STRING content). */
    private static final Tag CTX_BYTES       = new Tag(Tag.CLASS_CONTEXT, false, 5);
    /** [7] constructed context tag: enum; content = UTF8String(declaringClass) ++ UTF8String(name). */
    private static final Tag CTX_ENUM        = new Tag(Tag.CLASS_CONTEXT, true,  7);
    /** [8] constructed context tag: bare java.lang.reflect.Proxy (interface names + @AtomicSerial handler). */
    private static final Tag CTX_PROXY       = new Tag(Tag.CLASS_CONTEXT, true,  8);
    /** [9] constructed context tag: top-level value array (UTF8 componentWireType + element SEQUENCE). */
    private static final Tag CTX_ARRAY       = new Tag(Tag.CLASS_CONTEXT, true,  9);
    /** [16] constructed context tag: top-level Collection/Map VALUE (UTF8 collectionWireType +
     *  collection TLV). Emitted ONLY by the typed {@link #writeCollection} entry point; the untyped
     *  {@link #writeObject} still rejects a bare collection ({@code @AtomicSerial}-restricted).
     *  ([15] is the stream-format version octet; [16] is the next free tag after it.) */
    private static final Tag CTX_COLLECTION  = new Tag(Tag.CLASS_CONTEXT, true,  16);

    // -- Boxed scalar top-level items (STD-008 sec.15.2.1; see class javadoc "Boxed-scalar
    // tag allocation" for why eight DISTINCT tags, not one shared tag). All PRIMITIVE
    // (non-constructed): a boxed scalar is a single inert value, never a nested TLV. Each
    // reuses the SAME canonical content the corresponding typed-primitive channel already
    // produces (writeBoolean/writeInteger/writeFloat/writeDouble/writeChar below), so a
    // value has exactly one wire encoding whether it travels boxed (top-level) or as a
    // declared-type field (one encoding per value -- board guidance sec.2.1 H1).
    /** [2] primitive context tag: boxed java.lang.Boolean; content = canonical BOOLEAN octet (0x00/0xFF). */
    private static final Tag CTX_BOOLEAN     = new Tag(Tag.CLASS_CONTEXT, false, 2);
    /** [4] primitive context tag: boxed java.lang.Byte; content = canonical minimal INTEGER content. */
    private static final Tag CTX_BYTE        = new Tag(Tag.CLASS_CONTEXT, false, 4);
    /** [6] primitive context tag: boxed java.lang.Short; content = canonical minimal INTEGER content. */
    private static final Tag CTX_SHORT       = new Tag(Tag.CLASS_CONTEXT, false, 6);
    /** [10] primitive context tag: boxed java.lang.Integer; content = canonical minimal INTEGER content. */
    private static final Tag CTX_INTEGER     = new Tag(Tag.CLASS_CONTEXT, false, 10);
    /** [11] primitive context tag: boxed java.lang.Long; content = canonical minimal INTEGER content. */
    private static final Tag CTX_LONG        = new Tag(Tag.CLASS_CONTEXT, false, 11);
    /** [12] primitive context tag: boxed java.lang.Float; content = canonical 4-byte IEEE-754 OCTET STRING content. */
    private static final Tag CTX_FLOAT       = new Tag(Tag.CLASS_CONTEXT, false, 12);
    /** [13] primitive context tag: boxed java.lang.Double; content = canonical 8-byte IEEE-754 OCTET STRING content. */
    private static final Tag CTX_DOUBLE      = new Tag(Tag.CLASS_CONTEXT, false, 13);
    /** [14] primitive context tag: boxed java.lang.Character; content = canonical Unicode codepoint INTEGER content. */
    private static final Tag CTX_CHARACTER   = new Tag(Tag.CLASS_CONTEXT, false, 14);

    /** {@link DeSerializationPermission}("PROXY") required to reconstruct a [8] proxy (mirrors JOSS). */
    private static final Permission PROXY_PERM = new DeSerializationPermission("PROXY");

    // =========================================================================
    // Write side state
    // =========================================================================

    /**
     * Output of the write side: ONE encoder holds every item written since the last drain. Items are appended in place
     * (no per-item array, no list of chunks); {@link #drainTo} compacts it once and resets it.
     */
    private static final byte[] EMPTY = new byte[0];

    private final DerEncoder writeOut = DerEncoder.create();

    /**
     * Scratch encoder for the one thing that still needs bytes in hand: the canonical record (or {@code [9]} array
     * content) the dedup walker reads by offset. Reset before each use; never holds more than the current item.
     */
    private final DerEncoder scratch = DerEncoder.create();

    /**
     * Set when an item threw AFTER it had changed the stream: the shared encoder holds a partial item, or the encode
     * dedup table has recorded a chain as emitted that was never sent (a later item would carry a {@code chainRef} the
     * receiver cannot resolve). Such a stream is dead: every later write and the drain refuse. An item that threw before
     * touching either (an unsupported type, an out-of-range proxy) leaves the stream usable, as it always did.
     */
    private boolean poisoned;

    /**
     * True while an item is being written. User code ({@code serialize(PutArg)}) runs inside an item, between the frames it
     * has opened in the shared output; if it reached this stream and wrote, its bytes would land INSIDE the open frame
     * and the outer item's scratch state would be clobbered. Re-entry is refused and poisons the stream.
     */
    private boolean writing;

    /**
     * Write-side proxy-substitution config. When {@code substituteProxies} is set (via
     * {@link #initWriter}), a downloadable proxy ({@link DynamicProxyCodebaseAccessor} /
     * {@link ProxyAccessor}) written through {@link #writeObject} is substituted with a
     * {@code DerProxySerializer} carrier (the object-stream counterpart of
     * {@code AtomicMarshalOutputStream.defaultReplaceObject}, used on the JERI invocation
     * arg/return path). Default OFF -- a plain object stream (e.g. the bare serviceProxy inside
     * a carrier) must NOT re-substitute. {@code writeStreamLoader} gates {@code create()}'s
     * {@code ProxyCodebaseSpi.substitute()} check; it is held only here on the trusted write side.
     */
    private boolean substituteProxies = false;
    private ClassLoader writeStreamLoader = null;
    private Collection<?> writeContext = Collections.emptyList();

    // =========================================================================
    // Read side state
    // =========================================================================

    /** DER reader over the input bytes (read side). */
    private DerReader reader;

    /** The complete input, kept so the admission pass can walk it with readers of its own (the delivery reader is untouched). */
    private byte[] inputBuf;

    /** The whole-stream policy full admission applies (B5); {@code null}: {@link DerStreamPolicy#defaults()}. */
    private final DerStreamPolicy policy;

    /** The tally of the last full admission (objects, elements, distinct classes); {@code null} before one. A test and diagnostic seam. */
    private StreamPolicyMeter lastTally;

    /**
     * Where this read side is in the admission state machine (see {@link #admit}):
     * {@code OPEN} (no admission; codec-level callers and record-level capture), {@code PENDING} (record-bearing reads
     * are refused until {@link #admit()}), {@code ADMITTED}, or {@code REJECTED} (permanent).
     */
    private enum Admission { OPEN, PENDING, ADMITTED, REJECTED }
    private Admission admission = Admission.OPEN;
    private IOException rejection;
    /** What every read after a permanent rejection says first (why the stream is dead differs: admission, or a failed read). */
    private String rejectionLead = "";

    /**
     * Completion sink for the current decode unit, threaded into the constructed
     * {@code DerGetArg}s so that a decoded DGC live reference can register its batched
     * {@code dirty} on the per-decode-unit token. May be {@code null} (e.g. a standalone
     * MarshalledInstance decode with no DGC context).
     */
    private DeserializationCompletion decodeUnit;

    /**
     * Endpoint-assigned resolution context for class names in the stream ([7] enum, [8] proxy,
     * [1] {@code @AtomicSerial}). Defaults to {@link ResolutionContext#NONE}; the
     * MarshalledInstance/JERI entry points set the real endpoint loaders via
     * {@link #initReader(byte[], DeserializationCompletion, ResolutionContext)}. Holds a
     * capability (the loader) and is therefore never exposed beyond this trusted codec.
     */
    private ResolutionContext resolution = ResolutionContext.NONE;

    // =========================================================================
    // Stream-format / dedup state (STD-006 Appendix C — mandatory in the released
    // DER object-stream format)
    // =========================================================================

    /**
     * Whether this codec speaks the DER <b>object-stream format</b> (STD-006
     * Appendix C): the stream begins with the mandatory {@code [15]} stream-format
     * version octet ({@code 8F 01 01}, sec.C.5.2) and every chain site uses the
     * mandatory per-stream schema-chain dedup productions (sec.C.5/C.6/C.9).
     * {@code false} ONLY for the record-level capture context (the standalone
     * {@code MarshalledInstance} capture path, sec.C.1.2 item 3) — which is not an
     * object stream and MUST NOT use stream productions: no version octet, no
     * {@code SchemaChainRef}, canonical record-level full forms only. This is not a
     * negotiated mode of the stream format (there is none, sec.C.9.1); it is the
     * wire-only scope boundary.
     */
    private final boolean streamFormat;

    /** Encode-direction per-stream dedup state; non-null iff {@link #streamFormat}. */
    private final StreamSchemaDedup encodeDedup;

    /**
     * Decode-direction per-stream dedup state; created by {@link #initReader} when
     * {@link #streamFormat} — one table per stream, discarded with this codec
     * (sec.C.7.1/C.7.2).
     */
    private StreamSchemaDedup decodeDedup;

    /**
     * The stream's DoS input cap ({@link DerInputLimits#maxInputBytes()}), threaded into
     * the decode-side {@link StreamSchemaDedup} to scale its absolute reconstitution
     * ceiling (sec.C.8.1 {@code maxReconstitutedBytes}). Defaults to the JVM-wide value
     * when the caller does not supply one.
     */
    private final int maxInputBytes;

    // =========================================================================
    // Construction
    // =========================================================================

    /**
     * Creates a fresh object-stream codec (stream format: version octet + mandatory
     * dedup); initialise read side later via {@link #initReader}.
     */
    DerObjectStreamCodec() {
        this(true);
    }

    /**
     * Creates a fresh codec, selecting between the object-stream format
     * ({@code streamFormat = true}) and the record-level capture context
     * ({@code streamFormat = false} — see {@link #streamFormat}), with the JVM-wide
     * default input cap.
     */
    DerObjectStreamCodec(boolean streamFormat) {
        this(streamFormat, DerInputLimits.DEFAULT.maxInputBytes());
    }

    /**
     * Creates a fresh codec with an explicit input cap (threaded to the decode-side
     * reconstitution ceiling, sec.C.8.1).
     *
     * @param streamFormat  object-stream format vs. record-level capture context
     * @param maxInputBytes the stream's DoS input cap ({@link DerInputLimits#maxInputBytes()})
     */
    DerObjectStreamCodec(boolean streamFormat, int maxInputBytes) {
        this(streamFormat, maxInputBytes, null);
    }

    /**
     * As {@link #DerObjectStreamCodec(boolean, int)}, with the whole-stream {@link DerStreamPolicy} full admission applies
     * (B5); {@code null} means {@link DerStreamPolicy#defaults()}, looked up only when a full admission runs, so a codec that
     * only writes never touches the policy.
     */
    DerObjectStreamCodec(boolean streamFormat, int maxInputBytes, DerStreamPolicy policy) {
        this.streamFormat = streamFormat;
        this.maxInputBytes = maxInputBytes;
        this.policy = policy;
        if (streamFormat) {
            // sec.C.5.2: the version TLV is the FIRST TLV of every stream — seeded
            // before any item or positional primitive can be buffered. (Harmless for
            // a read-only codec: its write buffer is never drained.)
            writeOut.raw(StreamSchemaDedup.versionTlv());
            this.encodeDedup = new StreamSchemaDedup(true);
        } else {
            this.encodeDedup = null;
        }
    }

    /**
     * Enables write-side substitution of a downloadable top-level proxy ({@link
     * DynamicProxyCodebaseAccessor} / {@link ProxyAccessor}) with a {@code DerProxySerializer}
     * carrier (the JERI invocation arg/return path). Without this, a proxy travels bare ([8]) and
     * must be locally resolvable.
     *
     * @param context     the stream context collection (must not be {@code null})
     * @param streamLoader the stream loader gating the {@code ProxyCodebaseSpi.substitute()} check
     *                     (the client proxy loader, or the dispatcher's stream loader); may be {@code null}
     */
    void initWriter(Collection<?> context, ClassLoader streamLoader) {
        this.writeContext = Objects.requireNonNull(context, "context");
        this.writeStreamLoader = streamLoader;
        this.substituteProxies = true;
    }

    /** Initialises the read side over a complete DER byte array (no decode-unit token). */
    void initReader(byte[] buf) throws IOException {
        initReader(buf, null);
    }

    /**
     * Initialises the read side over a complete DER byte array, threading the given
     * decode-unit completion token into every {@code DerGetArg} constructed during decode.
     *
     * @param buf        the complete DER byte array (must not be {@code null})
     * @param decodeUnit the per-decode-unit completion sink, or {@code null}
     */
    void initReader(byte[] buf, DeserializationCompletion decodeUnit) throws IOException {
        initReader(buf, decodeUnit, ResolutionContext.NONE);
    }

    /**
     * Initialises the read side, additionally carrying the endpoint-assigned
     * {@link ResolutionContext} used to resolve class names against the endpoint's loader (NOT
     * the thread-context loader -- the Warres ambient-resolution failure).
     *
     * @param buf        the complete DER byte array (must not be {@code null})
     * @param decodeUnit the per-decode-unit completion sink, or {@code null}
     * @param resolution the endpoint-assigned resolution context (must not be {@code null})
     */
    void initReader(byte[] buf, DeserializationCompletion decodeUnit, ResolutionContext resolution)
            throws IOException {
        Objects.requireNonNull(buf, "buf");
        this.reader = new DerReader(buf);
        this.inputBuf = buf;
        this.decodeUnit = decodeUnit;
        this.resolution = Objects.requireNonNull(resolution, "resolution");
        if (streamFormat) {
            // sec.C.5.2: every stream MUST begin with the stream-format version octet
            // (8F 01 01). Absence — including the superseded trunk format, whose first
            // TLV is an item tag — or an unknown version is a hard reject; there is no
            // unversioned form and no fallback. Consuming it here also creates this
            // stream's decode-side dedup table (sec.C.7.2: table created at stream open).
            consumeVersionOctet();
            this.decodeDedup = new StreamSchemaDedup(false, maxInputBytes);
        }
    }

    // =========================================================================
    // Whole-stream admission (SOW-DER-Streaming-Encoder, Part B)
    // =========================================================================

    /**
     * The top-level tags a stream item may carry: the typed positional primitives (universal BOOLEAN, INTEGER, OCTET
     * STRING, UTF8String) and the object items {@code [0]-[14]} and {@code [16]}. {@code [15]} is the version octet and
     * is valid only as the first TLV, which is consumed before the walk.
     */
    private static final List<Tag> ITEM_TAGS = List.of(
            Tag.BOOLEAN, Tag.INTEGER, Tag.OCTET_STRING, Tag.UTF8STRING,
            CTX_NULL, CTX_ATOMIC, CTX_BOOLEAN, CTX_STRING, CTX_BYTE, CTX_BYTES, CTX_SHORT, CTX_ENUM, CTX_PROXY, CTX_ARRAY,
            CTX_INTEGER, CTX_LONG, CTX_FLOAT, CTX_DOUBLE, CTX_CHARACTER, CTX_COLLECTION);

    /** {@link #ITEM_TAGS} as a table over the identifier octet (every allowed tag is a single-octet identifier). */
    private static final boolean[] ITEM_ID = new boolean[256];
    private static final Tag[] ITEM_TAG_BY_ID = new Tag[256];
    static {
        for (Tag t : ITEM_TAGS) {
            ITEM_ID[identifierOctet(t)] = true;
            ITEM_TAG_BY_ID[identifierOctet(t)] = t;
        }
    }

    private static int identifierOctet(Tag t) {
        return t.encode()[0] & 0xFF;
    }

    /**
     * Makes the read side DEFER full admission: until {@link #admit()} is called, a read that would reach a record-bearing
     * item ({@code [1]}, {@code [7]}, {@code [8]}, {@code [9]}, {@code [16]}) is refused. Used for streams a server
     * dispatcher creates, which are built before the caller is authorized; scalar and primitive reads (the method hash)
     * stay allowed. Only meaningful in the stream format.
     */
    void deferAdmission() {
        if (streamFormat && admission == Admission.OPEN) {
            admission = Admission.PENDING;
        }
    }

    /**
     * Cheap admission, with no hashing, no dedup table and no class names: every item's header is canonical and fits,
     * the items exactly cover the input, and every item carries an allowed tag. Safe to run before authorization: it is
     * linear in the (already bounded) input and allocates nothing proportional to it.
     */
    void admitCheap() throws IOException {
        if (!streamFormat) return;
        walkItems(false);
    }

    /**
     * Full admission: the cheap checks, then a verify-only pass that runs every dedup decision the delivery path would
     * run, in wire order, against a SCRATCH table of its own (nothing is shared with delivery, so there is no mode in
     * which the delivery walker skips a check): chain verification and hashing, references, duplicates, the chain and table
     * ceilings, the per-item and cumulative reconstitution ceilings, and the nesting bounds; a verify-only descent into
     * every {@code [8]} and {@code [16]} region (which the dedup layer passes through), including a proxy nested inside a
     * record's payload, on tables of their own; the shell of every record (one SEQUENCE per class, one TLV per field); and
     * the class-free wire checks delivery makes on the scalar items (canonical integers, floats and booleans, strict UTF-8,
     * the {@code [0]}, {@code [7]}, {@code [8]} and {@code [9]} item shapes). Constructs nothing, loads no class, runs no
     * constructor or {@code check}, registers nothing. Idempotent; a failure is permanent.
     *
     * <p>Guarantees the stream is structurally admissible. It does NOT promise every object will be accepted:
     * constructors, {@code check(GetArg)} and class resolution are decided when an object is read, bottom-up, and the
     * interior of a record's field values (set order, ranges, element counts) belongs to the record decoder.
     */
    void admit() throws IOException {
        if (admission == Admission.ADMITTED) return;
        if (admission == Admission.REJECTED) throw rejectedAgain();
        if (!streamFormat) {
            admission = Admission.ADMITTED;
            return;
        }
        try {
            walkItems(true);
        } catch (IOException | RuntimeException e) {
            throw reject("DER object stream was rejected by admission and delivers nothing: ",
                    e instanceof IOException io ? io : new IOException("DER object stream admission failed: " + e, e));
        } catch (Error e) {
            // StackOverflowError / OutOfMemoryError from an adversarial input: the stream is dead either way, and it must
            // not be left looking merely pending. The Error itself is not swallowed.
            reject("DER object stream was rejected by admission and delivers nothing: ",
                    new IOException("DER object stream admission failed: " + e, e));
            throw e;
        }
        admission = Admission.ADMITTED;
    }

    /**
     * Makes this stream permanently dead after a failed read: every later read throws. A read that fails can leave the reader
     * inside an item (a typed read of the wrong kind consumes only the header), and what follows would be read as a new item
     * that admission never covered. No effect on a record-level capture, which is not admitted.
     */
    void poison(Throwable cause) {
        if (streamFormat && admission != Admission.REJECTED) {
            reject("DER object stream delivers nothing after a failed read: ",
                    new IOException(String.valueOf(cause), cause));
        }
    }

    private IOException reject(String lead, IOException failure) {
        admission = Admission.REJECTED;
        rejectionLead = lead;
        rejection = failure;
        return failure;
    }

    /** The tally of the last full admission, or {@code null} (a test and diagnostic seam). */
    StreamPolicyMeter admissionTally() {
        return lastTally;
    }

    /** Throws the permanent rejection, if any; the stream layer calls this before every read. */
    void requireNotRejected() throws IOException {
        if (admission == Admission.REJECTED) throw rejectedAgain();
    }

    private IOException rejectedAgain() {
        return new IOException(rejectionLead + (rejection == null ? "?" : rejection.getMessage()), rejection);
    }

    private void walkItems(boolean full) throws IOException {
        if (inputBuf == null) {
            throw new IllegalStateException("admission before initReader");
        }
        final byte[] buf = inputBuf;
        DerReader r = new DerReader(buf);
        StreamPolicyMeter meter = full ? new StreamPolicyMeter(policy != null ? policy : DerStreamPolicy.defaults()) : null;
        StreamSchemaDedup scratch = full ? StreamSchemaDedup.forAdmission(maxInputBytes, meter) : null;
        DerEncoder sink = full ? DerEncoder.discarding() : null;   // the verifying walks' output is never read
        int index = 0;
        try {
            r.skipTlv();                                          // the version octet, already verified by initReader
            int pos = r.position();
            while (pos < buf.length) {
                int start = pos;
                int id = buf[start] & 0xFF;
                int contentStart;
                int len;
                // Allocation-free fast path: an allowed identifier octet, a short-form length, content that fits. Anything
                // else (long-form or non-canonical length, truncation, a disallowed tag) takes the reader below, whose
                // errors are the ones a delivery read reports.
                if (start + 1 < buf.length && ITEM_ID[id] && buf[start + 1] >= 0
                        && start + 2 + buf[start + 1] <= buf.length) {
                    len = buf[start + 1];
                    contentStart = start + 2;
                } else {
                    DerReader ir = new DerReader(buf, start, buf.length);
                    DerReader.TlvHeader hdr = ir.readTlvHeader();
                    contentStart = ir.position();
                    len = hdr.contentLength();
                    ir.skip(len);
                    id = identifierOctet(hdr.tag());
                    if (!ITEM_ID[id]) {
                        throw new IOException("unexpected top-level tag " + hdr.tag() + " at offset " + start
                                + " (a stream item is a typed primitive or one of [0]-[14], [16]; [15] is the version octet and"
                                + " is valid only first)");
                    }
                }
                if (full) {
                    verifyItem(scratch, meter, sink, id, start, contentStart, len);
                }
                pos = contentStart + len;
                index++;
            }
            if (full) {
                lastTally = meter;
                meter.logAdmitted();
            }
        } catch (DerException e) {
            throw new IOException("DER object stream admission: item " + index + ": " + e.getMessage(), e);
        } catch (IOException e) {
            throw new IOException("DER object stream admission: item " + index + ": " + e.getMessage(), e);
        }
    }

    private static final int ID_NULL = identifierOctet(CTX_NULL);
    private static final int ID_ATOMIC = identifierOctet(CTX_ATOMIC);
    private static final int ID_BOOLEAN = identifierOctet(CTX_BOOLEAN);
    private static final int ID_STRING = identifierOctet(CTX_STRING);
    private static final int ID_BYTE = identifierOctet(CTX_BYTE);
    private static final int ID_SHORT = identifierOctet(CTX_SHORT);
    private static final int ID_ENUM = identifierOctet(CTX_ENUM);
    private static final int ID_PROXY = identifierOctet(CTX_PROXY);
    private static final int ID_ARRAY = identifierOctet(CTX_ARRAY);
    private static final int ID_INTEGER = identifierOctet(CTX_INTEGER);
    private static final int ID_LONG = identifierOctet(CTX_LONG);
    private static final int ID_FLOAT = identifierOctet(CTX_FLOAT);
    private static final int ID_DOUBLE = identifierOctet(CTX_DOUBLE);
    private static final int ID_CHARACTER = identifierOctet(CTX_CHARACTER);
    private static final int ID_COLLECTION = identifierOctet(CTX_COLLECTION);
    private static final int ID_U_BOOLEAN = identifierOctet(Tag.BOOLEAN);
    private static final int ID_U_INTEGER = identifierOctet(Tag.INTEGER);
    private static final int ID_U_UTF8STRING = identifierOctet(Tag.UTF8STRING);

    /**
     * The class-free checks {@link #readObject} and the typed readers make for one item, minus every construction. Each
     * check is the very code delivery runs ({@link #parseBoxedScalar}, {@link #parseEnumParts}, {@link #parseProxy},
     * {@link #requireArrayWireType}, {@link DerUtf8}, the reader's own typed primitives), so the two cannot drift.
     *
     * @param sink a reusable encoder the dedup walks write their (discarded) output to
     */
    private void verifyItem(StreamSchemaDedup scratch, StreamPolicyMeter meter, DerEncoder sink, int id, int itemStart,
                            int contentStart, int len) throws IOException, DerException {
        if (id == ID_ATOMIC) {
            sink.reset();
            scratch.reconstituteTopLevelAtomicTo(inputBuf, contentStart, len, sink);
        } else if (id == ID_ARRAY) {
            byte[] content = Arrays.copyOfRange(inputBuf, contentStart, contentStart + len);
            meter.wireType(requireArrayWireType(content));          // the component class the array will load
            sink.reset();
            scratch.reconstituteTopLevelArrayTo(content, sink);
        } else if (id == ID_COLLECTION) {
            ObjectCodec.TopLevelCollectionContent c =
                    ObjectCodec.parseTopLevelCollection(Arrays.copyOfRange(inputBuf, contentStart, contentStart + len));
            meter.wireType(c.token());                              // the classes its element types name
            scratch.verifyCollectionRegion(c.token(), c.collectionTlv());
        } else if (id == ID_PROXY) {
            ProxyParts parts = parseProxy(Arrays.copyOfRange(inputBuf, contentStart, contentStart + len));
            meter.object();                                         // the proxy
            for (String iface : parts.names()) {
                meter.className(iface);
            }
            scratch.verifyRegionRecord(parts.handlerRec());
        } else if (id == ID_ENUM) {
            EnumParts enumParts = parseEnumParts(Arrays.copyOfRange(inputBuf, contentStart, contentStart + len));
            meter.object();
            meter.className(enumParts.className());
        } else if (id == ID_NULL) {
            requireNullItemEmpty(len);
        } else if (id == ID_STRING) {
            DerUtf8.decode(inputBuf, contentStart, len);
        } else if (id == ID_BOOLEAN || id == ID_BYTE || id == ID_SHORT || id == ID_INTEGER || id == ID_LONG
                || id == ID_FLOAT || id == ID_DOUBLE || id == ID_CHARACTER) {
            parseBoxedScalar(tagOf(id), Arrays.copyOfRange(inputBuf, contentStart, contentStart + len));
        } else if (id == ID_U_BOOLEAN) {
            positional(itemStart, contentStart + len).readBoolean();
        } else if (id == ID_U_INTEGER) {
            positional(itemStart, contentStart + len).readInteger();
        } else if (id == ID_U_UTF8STRING) {
            positional(itemStart, contentStart + len).readUtf8String();
        }
        // [5] byte[] and a positional OCTET STRING carry any bytes: what they mean (a float, a double, an array) is the
        // reader's to say.
    }

    private DerReader positional(int itemStart, int itemEnd) {
        return new DerReader(inputBuf, itemStart, itemEnd);
    }

    /** The boxed-scalar tag for an identifier octet (admission works on octets; the shared parser takes a {@link Tag}). */
    private static Tag tagOf(int id) {
        return ITEM_TAG_BY_ID[id];
    }

    /** Checks a {@code [9]} array item's wire-type token and returns it. */
    private static String requireArrayWireType(byte[] content) throws IOException {
        DerReader ar = new DerReader(content);
        String awt;
        try {
            awt = ar.readUtf8String();
        } catch (DerException e) {
            throw new IOException("readObject: malformed [9] array wireType", e);
        }
        if (!awt.startsWith("array:")) {
            throw new IOException("readObject: [9] array wireType must start with 'array:', got '"
                    + awt + "'");
        }
        return awt;
    }

    /** A {@code [8]} proxy item split into its interface names and its handler's {@code [1]} record bytes. */
    private record ProxyParts(String[] names, byte[] handlerRec) {}

    /** The wire-level front half of reading a {@code [8]} proxy item, shared with admission so the two cannot drift. */
    private static ProxyParts parseProxy(byte[] content) throws IOException {
        DerReader pr = new DerReader(content);
        int count;
        String[] names;
        byte[] handlerRec;
        try {
            count = pr.readInteger().intValueExact();
            if (count <= 0 || count > ProxyWireSupport.MAX_PROXY_INTERFACES) {
                throw new IOException("readObject: [8] proxy interface count " + count
                        + " out of range (1.." + ProxyWireSupport.MAX_PROXY_INTERFACES + ")");
            }
            names = new String[count];
            for (int i = 0; i < count; i++) {
                names[i] = pr.readUtf8String();
            }
            DerReader.TlvHeader hh = pr.readTlvHeader();
            if (!CTX_ATOMIC.equals(hh.tag())) {
                throw new IOException("readObject: [8] proxy handler must be a [1] @AtomicSerial item");
            }
            // Capture the handler's [1] @AtomicSerial record bytes but DEFER its decode until
            // after tolerant interface resolution -- we must know whether narrowing occurred
            // before decoding the handler, so we can inject the original [8] bytes into its
            // GetArg (see readObject).
            handlerRec = pr.readRawContent(hh.contentLength());
            if (pr.hasMore()) {
                throw new IOException("readObject: trailing bytes in [8] proxy item");
            }
        } catch (ArithmeticException e) {
            throw new IOException("readObject: [8] proxy interface count overflow", e);
        } catch (DerException e) {
            throw new IOException("readObject: malformed [8] proxy item", e);
        }
        return new ProxyParts(names, handlerRec);
    }

    /** Refuses a record-bearing read on a stream whose admission is still pending (fail-closed, see {@link #deferAdmission}). */
    private void requireAdmittedForNextItem() throws IOException {
        if (admission != Admission.PENDING) return;
        Tag next;
        try {
            next = reader.peekTag();
        } catch (DerException e) {
            return;                                               // an unreadable header fails in the normal path
        }
        if (CTX_ATOMIC.equals(next) || CTX_ENUM.equals(next) || CTX_PROXY.equals(next)
                || CTX_ARRAY.equals(next) || CTX_COLLECTION.equals(next)) {
            throw new IOException("readObject: a record-bearing item " + next + " was read before the stream was admitted;"
                    + " this stream defers admission until the caller has been authorized, so call admitStream() first"
                    + " (a dispatcher does this between checkAccess and unmarshalArguments)");
        }
    }

    /** Verifies and consumes the mandatory {@code [15]} stream-format version octet. */
    private void consumeVersionOctet() throws IOException {
        DerReader.TlvHeader hdr;
        try {
            hdr = reader.readTlvHeader();
        } catch (DerException e) {
            throw new IOException(
                    "DER object stream: cannot read the stream-format version octet"
                    + " (STD-006 Appendix C sec.C.5.2): " + e.getMessage(), e);
        }
        if (!StreamSchemaDedup.TAG_VERSION.equals(hdr.tag())) {
            throw new IOException(
                    "DER object stream: does not begin with the mandatory [15] stream-format"
                    + " version octet (8F 01 01) — first TLV is " + hdr.tag()
                    + "; unversioned (superseded-trunk-format) streams are rejected"
                    + " (STD-006 Appendix C sec.C.5.2)");
        }
        if (hdr.contentLength() != 1) {
            throw new IOException(
                    "DER object stream: stream-format version octet content length must be 1,"
                    + " got " + hdr.contentLength() + " (STD-006 Appendix C sec.C.5.2)");
        }
        byte[] content;
        try {
            content = reader.readRawContent(1);
        } catch (DerException e) {
            throw new IOException(
                    "DER object stream: truncated stream-format version octet", e);
        }
        int version = content[0] & 0xFF;
        if (version != StreamSchemaDedup.STREAM_FORMAT_VERSION) {
            throw new IOException(
                    "DER object stream: unknown stream-format version 0x"
                    + String.format("%02X", version) + " (this implementation speaks version 0x"
                    + String.format("%02X", StreamSchemaDedup.STREAM_FORMAT_VERSION)
                    + " only) — hard reject, no fallback (STD-006 Appendix C sec.C.5.2)");
        }
    }

    // =========================================================================
    // Write side: typed primitives
    // =========================================================================

    void writeBoolean(boolean v) {
        requireNotInItem();
        writeOut.bool(v);
    }

    void writeByte(int v) {
        requireNotInItem();
        writeOut.integer((byte) v);
    }

    void writeShort(int v) {
        requireNotInItem();
        writeOut.integer((short) v);
    }

    void writeInt(int v) {
        requireNotInItem();
        writeOut.integer(v);
    }

    void writeLong(long v) {
        requireNotInItem();
        writeOut.integer(v);
    }

    /**
     * STD-008 sec.17.3.1: IEEE-754 in 4-byte OCTET STRING with canonical NaN and
     * canonical {@code +0.0}. {@code -0.0} is mapped to {@code +0.0} on encode.
     */
    void writeFloat(float v) {
        requireNotInItem();
        writeOut.octets(encodeCanonicalFloatContent(v));
    }

    /**
     * STD-008 sec.17.3.1: IEEE-754 in 8-byte OCTET STRING with canonical NaN and
     * canonical {@code +0.0}. {@code -0.0} is mapped to {@code +0.0} on encode.
     */
    void writeDouble(double v) {
        requireNotInItem();
        writeOut.octets(encodeCanonicalDoubleContent(v));
    }

    /**
     * STD-008 sec.17.3.2: Unicode codepoint INTEGER. Surrogate code units rejected.
     * (Note: {@link java.io.ObjectOutput#writeChar(int)} takes an {@code int}; we treat
     * the low 16 bits as the char value, matching {@link DataOutput#writeChar}.)
     */
    void writeChar(int v) {
        requireNotInItem();
        writeOut.integer(validatedCodepoint(v));
    }

    /**
     * STD-008 sec.17.3.1 canonical 4-byte IEEE-754 content bytes for {@code v}: canonical
     * NaN ({@code 0x7FC00000}), {@code -0.0} mapped to {@code +0.0}. Shared by the typed
     * {@link #writeFloat} channel and the boxed {@code java.lang.Float} top-level item
     * (sec.15.2.1) so the two never diverge on the same value (H1 -- one encoding per value).
     */
    private static byte[] encodeCanonicalFloatContent(float v) {
        int bits;
        if (Float.isNaN(v))                                bits = 0x7FC00000;
        else if (Float.floatToRawIntBits(v) == 0x80000000) bits = 0x00000000;
        else                                                bits = Float.floatToRawIntBits(v);
        return new byte[] {
                (byte)(bits >>> 24), (byte)(bits >>> 16),
                (byte)(bits >>>  8), (byte) bits
        };
    }

    /**
     * STD-008 sec.17.3.1 canonical 8-byte IEEE-754 content bytes for {@code v}: canonical
     * NaN ({@code 0x7FF8000000000000}), {@code -0.0} mapped to {@code +0.0}. Shared by the
     * typed {@link #writeDouble} channel and the boxed {@code java.lang.Double} top-level
     * item (sec.15.2.1).
     */
    private static byte[] encodeCanonicalDoubleContent(double v) {
        long bits;
        if (Double.isNaN(v))                                           bits = 0x7FF8000000000000L;
        else if (Double.doubleToRawLongBits(v) == 0x8000000000000000L) bits = 0x0000000000000000L;
        else                                                             bits = Double.doubleToRawLongBits(v);
        byte[] content = new byte[8];
        for (int i = 7; i >= 0; i--) { content[i] = (byte)(bits & 0xFF); bits >>>= 8; }
        return content;
    }

    /**
     * STD-008 sec.17.3.2 codepoint validation (BMP, non-surrogate) shared by
     * {@link #writeChar} and the boxed {@code java.lang.Character} top-level item
     * (sec.15.2.1). Treats the low 16 bits of {@code v} as the char value, matching
     * {@link DataOutput#writeChar}.
     *
     * @throws IllegalArgumentException if the codepoint is an unpaired surrogate
     */
    private static int validatedCodepoint(int v) {
        int cp = v & 0xFFFF;
        if (cp >= 0xD800 && cp <= 0xDFFF) {
            throw new IllegalArgumentException(
                    "DER stream: unpaired surrogate code unit 0x"
                    + Integer.toHexString(cp).toUpperCase()
                    + " is not a valid Unicode codepoint (STD-008 sec.17.3.2)");
        }
        return cp;
    }

    void writeUTF(String s) {
        requireNotInItem();
        Objects.requireNonNull(s, "s");
        writeOut.utf8(s);
    }

    void writeBytes(byte[] b, int off, int len) {
        requireNotInItem();
        Objects.checkFromIndexSize(off, len, b.length);
        writeOut.leaf(Tag.OCTET_STRING, b, off, len);
    }

    void writeSingleByte(int b) {
        requireNotInItem();
        // write(int) from ObjectOutputStream -- writes a single byte as an INTEGER
        writeOut.integer((byte) (b & 0xFF));
    }

    // =========================================================================
    // Write side: objects
    // =========================================================================

    /**
     * Encodes an object item and appends it to the write buffer.
     *
     * <ul>
     *   <li>null -> [0] NULL</li>
     *   <li>@AtomicSerial instance -> [1] MarshalledInstanceRecord (full, every occurrence)</li>
     *   <li>String -> [3]</li>
     *   <li>byte[] -> [5]</li>
     *   <li>non-byte[] value array -> [9]</li>
     *   <li>enum constant -> [7]</li>
     *   <li>bare java.lang.reflect.Proxy -> [8]</li>
     *   <li>boxed Boolean/Byte/Short/Integer/Long/Float/Double/Character -- inert scalar
     *       VALUES, no object graph, no gadget surface (sec.15.2.1) -> [2]/[4]/[6]/[10]/
     *       [11]/[12]/[13]/[14] respectively, one distinct tag per type (H2)</li>
     *   <li>anything else -> UnsupportedOperationException (fail-secure; this restriction
     *       is deliberately NOT relaxed for arbitrary Serializable/Object graphs -- only
     *       the inert value-kinds above are admitted)</li>
     * </ul>
     */
    void writeObject(Object obj) throws IOException {
        requireWritable();
        enterItem();
        int mark = writeOut.isClean() ? writeOut.size() : -1;
        long dedupMark = encodeDedup == null ? 0 : encodeDedup.mutationCount();
        boolean done = false;
        try {
            writeObjectImpl(obj);
            done = true;
        } catch (DerUtf8.UnencodableStringException e) {
            throw new IOException("DER encode failed: " + e.getMessage(), e);
        } finally {
            writing = false;
            if (!done) afterFailedItem(mark, dedupMark);
        }
    }

    /** A positional write from inside an item's serialize(): refuse and poison, it would land in an open frame. */
    private void requireNotInItem() {
        if (writing) {
            poisoned = true;
            throw new IllegalStateException("DER stream: re-entrant write while an item is being encoded");
        }
    }

    /** Marks an item as in progress; a write that arrives while one is (re-entry from user code) kills the stream. */
    private void enterItem() throws IOException {
        if (writing) {
            poisoned = true;
            throw new IOException("DER stream: re-entrant write while an item is being encoded (user code reached the"
                    + " stream from inside serialize()); the stream is unusable");
        }
        writing = true;
    }

    /** Refuses to continue a stream an earlier item corrupted (see {@link #poisoned}). */
    private void requireWritable() throws IOException {
        if (poisoned) {
            throw new IOException("DER stream is unusable: an earlier item failed after it had changed the stream"
                    + " (a partial item is buffered, or a schema chain was recorded as sent that never was)");
        }
    }

    /** Called when an item threw: poisons the stream iff the item had already changed it. */
    // (The dedup-mutation clause is redundant today: every path that tables a chain has already opened its [1]/[9] frame
    // in writeOut, so the encoder test alone catches it. It stays so a future reordering cannot silently lose the guard.)
    private void afterFailedItem(int mark, long dedupMark) {
        boolean touched = mark < 0 || !writeOut.isClean() || writeOut.size() != mark
                || (encodeDedup != null && encodeDedup.mutationCount() != dedupMark);
        if (touched) {
            poisoned = true;
        }
    }

    private void writeObjectImpl(Object obj) throws IOException {
        // Write seam (JERI invocation arg/return path): substitute a downloadable proxy
        // (DynamicProxyCodebaseAccessor / ProxyAccessor) with a DerProxySerializer carrier so it
        // carries its bootstrap + codebase for download, riding the [1] @AtomicSerial path -- the
        // object-stream counterpart of AtomicMarshalOutputStream.defaultReplaceObject. With no
        // registered ProxyCodebaseSpi, create() returns the proxy unchanged and it travels bare
        // ([8]) below. OFF by default (a bare serviceProxy inside a carrier must NOT re-substitute).
        if (substituteProxies && obj != null) {
            if (obj instanceof DynamicProxyCodebaseAccessor dpca) {
                obj = ProxyWireSupport.substituteDownloadableProxy(dpca, writeStreamLoader, writeContext);
            } else if (obj instanceof ProxyAccessor pa) {
                obj = ProxyWireSupport.substituteDownloadableProxy(pa, writeStreamLoader, writeContext);
            }
        }
        if (obj == null) {
            writeOut.leaf(CTX_NULL, EMPTY);
            return;
        }

        // String: value semantics, no handle table
        if (obj instanceof String s) {
            byte[] strBytes;
            try {
                strBytes = DerUtf8.encode(s);
            } catch (DerException e) {
                throw new IOException("DER encode failed for java.lang.String: " + e.getMessage(), e);
            }
            writeOut.leaf(CTX_STRING, strBytes);
            return;
        }

        // byte[]: value semantics, no handle table
        if (obj instanceof byte[] bytes) {
            writeOut.leaf(CTX_BYTES, bytes);
            return;
        }

        // Non-byte[] value array (primitive/String/enum/@AtomicSerial component) -> [9] CTX_ARRAY.
        // Arrays are VALUES, not @AtomicSerial objects (byte[] handled above as OCTET STRING).
        if (obj.getClass().isArray()) {
            try {
                scratch.reset();
                ObjectCodec.encodeTopLevelArrayTo(obj, scratch);
                if (streamFormat) {
                    // Appendix C: @AtomicSerial elements of a [9] array are P2 chain
                    // sites and dedup like every other site (sec.C.4.2 P2c). The walker reads the
                    // canonical content by offset, so it is the one array this item still needs.
                    byte[] content = scratch.toByteArray();
                    writeOut.begin(CTX_ARRAY);
                    encodeDedup.dedupTopLevelArrayTo(content, writeOut);
                    writeOut.end();
                } else {
                    writeOut.leaf(CTX_ARRAY, scratch.toByteArray());
                }
            } catch (DerException e) {
                throw new IOException("DER stream [9] array encode failed for "
                        + obj.getClass().getName(), e);
            }
            return;
        }

        // enum: STD-008 sec.15.2 [7] / sec.17.1 -- declaring class + constant name, by value.
        // Use getDeclaringClass(), NOT getClass() (which is the constant-body subclass for
        // constants with bodies, e.g. Op.ADD -> Op$1).
        if (obj instanceof Enum<?> e) {
            writeOut.begin(CTX_ENUM).utf8(e.getDeclaringClass().getName()).utf8(e.name()).end();
            return;
        }

        // bare java.lang.reflect.Proxy -> [8]: interface names + the @AtomicSerial InvocationHandler,
        // reconstructed via Proxy.newProxyInstance. No ProxySerializer/bootstrap/codebase -- the
        // interfaces + handler must be locally resolvable on the receiver (sec.15.2).
        //
        // If obj's live handler RETAINS a raw [8] wire form (this node itself decoded obj from a
        // [8] item that dropped >=1 interface it couldn't resolve locally -- see readObject
        // below), re-emit those RETAINED ORIGINAL wire bytes verbatim, byte-for-byte, rather than
        // re-deriving fresh bytes from obj.getClass().getInterfaces() (which only shows the
        // narrowed runtime set this node built, and would also forfeit the sender's
        // @AtomicSerial-validated integrity guarantee -- see RawWireFormRetaining). This raw-bytes
        // branch runs FIRST and returns before the normal handler re-serialization below (which
        // would drop the handler's transient rawForm). Otherwise -- the common case, nothing was
        // ever dropped -- behaviour is unchanged: encode fresh.
        //
        // SCOPE OF THE RETENTION GUARANTEE (fence-scope boundary): this bare-[8] proxy encode path
        // is where retained-bytes verbatim re-emission holds. It does NOT cover a proxy diverted
        // EARLIER by the smart-proxy substitution branch above (the substituteProxies block, ~30
        // lines up), which is OFF by default: if that (default-off) path re-homes a proxy as a
        // downloadable DerProxySerializer/[1] carrier before reaching here, any rawForm it carried
        // is not relayed and that hop re-derives non-verbatim. That is intentional -- such a proxy
        // is being deliberately re-homed as a codebase proxy, where byte-for-byte relay of the
        // original bare-[8] form is not the intended behaviour -- and near-unreachable (a
        // bare-[8]-decoded proxy that is ALSO a substitutable ProxyAccessor is a contradictory
        // shape in normal operation). Impact is fidelity loss only, never a self-check bypass or
        // authz change. See RawWireFormRetaining's javadoc and STD-009 sec.6.4.
        if (Proxy.isProxyClass(obj.getClass())) {
            byte[] retained = ProxyWireSupport.wireContentForBoomerang(obj);
            if (retained != null) {
                writeOut.leaf(CTX_PROXY, retained);
                return;
            }
            Class<?>[] ifaces = obj.getClass().getInterfaces();
            if (ifaces.length == 0 || ifaces.length > ProxyWireSupport.MAX_PROXY_INTERFACES) {
                throw new IOException("DER stream [8] proxy: interface count " + ifaces.length
                        + " out of range (1.." + ProxyWireSupport.MAX_PROXY_INTERFACES + ")");
            }
            InvocationHandler h = Proxy.getInvocationHandler(obj);
            if (!h.getClass().isAnnotationPresent(AtomicSerial.class)) {
                throw new UnsupportedOperationException(
                        "DER stream [8] proxy: InvocationHandler "
                        + h.getClass().getName() + " is not @AtomicSerial");
            }
            try {
                writeOut.begin(CTX_PROXY).integer(ifaces.length);
                for (Class<?> iface : ifaces) {
                    writeOut.utf8(iface.getName());
                }
                // the handler's record is canonical (the [8] interior is outside dedup)
                writeOut.begin(CTX_ATOMIC);
                writeAtomicRecordTo(h, writeOut);
                writeOut.end().end();
            } catch (DerException e) {
                throw new IOException("DER stream [8] proxy: handler encode failed", e);
            }
            return;
        }

        // Boxed scalar VALUES (STD-008 sec.15.2.1 -- this increment unblocks
        // SOW-Entry-ATOMIC-DER-Migration.md A1: Outrigger wraps each Entry field in its own
        // top-level MarshalledInstance, so a boxed-primitive-typed field reaches writeObject
        // as a top-level item; Reggie has the identical shipped gap). A boxed
        // Boolean/Byte/Short/Integer/Long/Float/Double/Character carries no object graph, no
        // constructor to run on decode beyond e.g. Integer.valueOf (no attacker-influenced
        // work), and no readObject/gadget surface -- the SAME admission category already
        // granted to String ([3]) and byte[] ([5]) above, just extended to the remaining
        // scalar VALUE types. This is a DELIBERATE, NARROW relaxation of the
        // @AtomicSerial-restricted fallthrough below to admit inert scalar values ONLY -- it
        // does NOT admit arbitrary Serializable or Object graphs; anything that is not one
        // of the named value-kinds still falls through to, and fails, that restriction.
        //
        // Each type gets its OWN distinct context tag (never a shared "boxed primitive" tag)
        // so a boxed Integer can never decode as a Long of the same numeric value (H2 --
        // distinct-tag discipline; see class javadoc "Boxed-scalar tag allocation"). The
        // encoding reuses the IDENTICAL typed-primitive canonical content
        // (writeBoolean/writeInteger/writeFloat/writeDouble/writeChar above), so a value has
        // exactly one wire encoding whether it travels boxed (top-level) or as a
        // declared-type field (H1) -- required for Outrigger's byte-compare entry matching.
        if (obj instanceof Boolean b) {
            writeOut.leaf(CTX_BOOLEAN, new byte[] { b ? (byte) 0xFF : (byte) 0x00 });
            return;
        }
        if (obj instanceof Byte by) {
            writeOut.leaf(CTX_BYTE, DerEncoder.integerContent(by));
            return;
        }
        if (obj instanceof Short sh) {
            writeOut.leaf(CTX_SHORT, DerEncoder.integerContent(sh));
            return;
        }
        if (obj instanceof Integer iv) {
            writeOut.leaf(CTX_INTEGER, DerEncoder.integerContent(iv));
            return;
        }
        if (obj instanceof Long lg) {
            writeOut.leaf(CTX_LONG, DerEncoder.integerContent(lg));
            return;
        }
        if (obj instanceof Float f) {
            writeOut.leaf(CTX_FLOAT, encodeCanonicalFloatContent(f));
            return;
        }
        if (obj instanceof Double d) {
            writeOut.leaf(CTX_DOUBLE, encodeCanonicalDoubleContent(d));
            return;
        }
        if (obj instanceof Character c) {
            int cp = validatedCodepoint(c);
            writeOut.leaf(CTX_CHARACTER, DerEncoder.integerContent(cp));
            return;
        }

        // @AtomicSerial object -> a full record, EVERY occurrence (no handle table; sec.15.3).
        // Encoded by VALUE so the stream is a deterministic (canonical-DER) function of values,
        // not object identity/order; @AtomicSerial deserialization copies + re-checks invariants
        // per object, so shared identity is not preserved across the boundary anyway.
        Class<?> cls = obj.getClass();
        if (!cls.isAnnotationPresent(AtomicSerial.class)) {
            throw new UnsupportedOperationException(
                    "DER stream inc-1: unsupported object type "
                    + cls.getName()
                    + "; @AtomicSerial-restricted");
        }

        try {
            if (streamFormat) {
                // Appendix C: the canonical sec.7.8 record becomes the stream-form
                // DedupMarshalledInstanceRecord — this record's chain site and every
                // P2 site in its payload interior, deduplicated in pre-order under the
                // pinned first-full-then-reference rule (sec.C.5.3/C.6). Unconditional:
                // dedup is the stream format, not a mode (sec.C.9).
                // The walker reads the canonical record by offset, so it is the one array this
                // item still needs; the stream form is written straight into the shared output.
                scratch.reset();
                writeAtomicRecordTo(obj, scratch);
                byte[] rec = scratch.toByteArray();
                writeOut.begin(CTX_ATOMIC);
                encodeDedup.dedupTopLevelAtomicTo(rec, cls, writeOut);
                writeOut.end();
            } else {
                writeOut.begin(CTX_ATOMIC);
                writeAtomicRecordTo(obj, writeOut);
                writeOut.end();
            }
        } catch (DerException e) {
            throw new IOException("DER encode failed for " + cls.getName(), e);
        }
    }

    /**
     * Encodes a top-level {@link java.util.Collection}/{@link java.util.Map} VALUE as a
     * {@code [16] CTX_COLLECTION} item (STD-008 §15.2, the collection-value item). This is the
     * ONLY path that emits {@code [16]}: the untyped {@link #writeObject(Object)} deliberately
     * still rejects a bare collection with {@code UnsupportedOperationException} (COLL-1 narrows
     * the {@code @AtomicSerial}-only fallthrough only for a token-supplied collection, so a
     * caller must declare the collection's discipline via {@code declaredToken}).
     *
     * <p>The content is {@code UTF8String(declaredToken) ++ collectionTLV} exactly as built by
     * {@link ObjectCodec#encodeTopLevelCollection}. The {@code collectionTLV} is a pure canonical
     * function of {@code (declaredToken, coll)} — octet-sorted §11.6 form for a CANONICALISE token,
     * transmitted order for a PRESERVE token — byte-identical to the same value carried as a
     * collection field inside an {@code @AtomicSerial} record (one encoding per value, H1).
     *
     * <p><b>Dedup interaction (STD-006 Appendix C):</b> unlike the {@code [1]}/{@code [9]} chain
     * sites, the {@code [16]} interior is <b>excluded</b> from stream schema-chain dedup — the
     * {@code [8]}-proxy precedent (Appendix C sec.C.6.5), and here <em>required</em>, not merely
     * convenient: the crux property (the encoding is a pure function of {@code (token, value)},
     * identical across senders) would be destroyed if an interior {@code @AtomicSerial} element
     * were rewritten as a {@code chainRef} whose bytes depend on what appeared earlier in the
     * stream. So {@code writeCollection} appends the {@code [16]} TLV verbatim with no
     * {@code encodeDedup} pass, and the {@code [16]} read branch performs no reconstitution.
     *
     * @param coll          the non-null collection/map value
     * @param declaredToken the collection wire-type token declaring the discipline (e.g.
     *                      {@code "set:int"}, {@code "orderedmap:{int}{java.lang.String}"})
     * @throws IOException          if the token is not a collection token, is malformed, or the
     *                              value does not match the token / has an unsupported element
     * @throws NullPointerException if either argument is {@code null}
     */
    void writeCollection(Object coll, String declaredToken) throws IOException {
        requireWritable();
        enterItem();
        int mark = writeOut.isClean() ? writeOut.size() : -1;
        long dedupMark = encodeDedup == null ? 0 : encodeDedup.mutationCount();
        boolean done = false;
        try {
            writeCollectionImpl(coll, declaredToken);
            done = true;
        } catch (DerUtf8.UnencodableStringException e) {
            throw new IOException("DER encode failed: " + e.getMessage(), e);
        } finally {
            writing = false;
            if (!done) afterFailedItem(mark, dedupMark);
        }
    }

    private void writeCollectionImpl(Object coll, String declaredToken) throws IOException {
        Objects.requireNonNull(coll, "coll");
        Objects.requireNonNull(declaredToken, "declaredToken");
        try {
            // NO encodeDedup: the [16] interior is excluded from schema-chain dedup (see javadoc).
            writeOut.begin(CTX_COLLECTION);
            ObjectCodec.encodeTopLevelCollectionTo(coll, declaredToken, writeOut);
            writeOut.end();
        } catch (DerException e) {
            throw new IOException("DER stream [16] collection encode failed for token '"
                    + declaredToken + "'", e);
        }
    }

    // =========================================================================
    // Read side: typed primitives
    // =========================================================================

    boolean readBoolean() throws IOException {
        try {
            return reader.readBoolean();
        } catch (DerException e) {
            throw new IOException("readBoolean: " + e.getMessage(), e);
        }
    }

    byte readByte() throws IOException {
        try {
            BigInteger v = reader.readInteger();
            long lv = v.longValueExact();
            if (lv < Byte.MIN_VALUE || lv > Byte.MAX_VALUE) {
                throw new IOException("readByte: value " + lv + " out of byte range");
            }
            return (byte) lv;
        } catch (ArithmeticException e) {
            throw new IOException("readByte: INTEGER overflow", e);
        } catch (DerException e) {
            throw new IOException("readByte: " + e.getMessage(), e);
        }
    }

    short readShort() throws IOException {
        try {
            BigInteger v = reader.readInteger();
            long lv = v.longValueExact();
            if (lv < Short.MIN_VALUE || lv > Short.MAX_VALUE) {
                throw new IOException("readShort: value " + lv + " out of short range");
            }
            return (short) lv;
        } catch (ArithmeticException e) {
            throw new IOException("readShort: INTEGER overflow", e);
        } catch (DerException e) {
            throw new IOException("readShort: " + e.getMessage(), e);
        }
    }

    int readInt() throws IOException {
        try {
            BigInteger v = reader.readInteger();
            return v.intValueExact();
        } catch (ArithmeticException e) {
            throw new IOException("readInt: INTEGER overflow", e);
        } catch (DerException e) {
            throw new IOException("readInt: " + e.getMessage(), e);
        }
    }

    long readLong() throws IOException {
        try {
            BigInteger v = reader.readInteger();
            return v.longValueExact();
        } catch (ArithmeticException e) {
            throw new IOException("readLong: INTEGER overflow", e);
        } catch (DerException e) {
            throw new IOException("readLong: " + e.getMessage(), e);
        }
    }

    /**
     * STD-008 sec.17.3.1: strict canonical IEEE-754 decode. 4-byte OCTET STRING required;
     * non-canonical NaN bit patterns and {@code -0.0} bits rejected fail-secure.
     */
    float readFloat() throws IOException {
        byte[] content;
        try {
            content = reader.readOctetString();
        } catch (DerException e) {
            throw new IOException("readFloat: " + e.getMessage(), e);
        }
        return Float.intBitsToFloat(decodeCanonicalFloatBits(content, "readFloat"));
    }

    /** STD-008 sec.17.3.1: strict canonical IEEE-754 decode (8 bytes; rejects non-canonical NaN / {@code -0.0}). */
    double readDouble() throws IOException {
        byte[] content;
        try {
            content = reader.readOctetString();
        } catch (DerException e) {
            throw new IOException("readDouble: " + e.getMessage(), e);
        }
        return Double.longBitsToDouble(decodeCanonicalDoubleBits(content, "readDouble"));
    }

    /**
     * STD-008 sec.17.3.1 canonical decode shared by the typed {@link #readFloat} channel and
     * the boxed {@code java.lang.Float} top-level item (sec.15.2.1): requires exactly 4
     * content bytes, rejects non-canonical {@code -0.0} bits and non-canonical NaN bit
     * patterns.
     *
     * @param content the OCTET STRING content bytes (header already consumed by the caller)
     * @param what     a short label identifying the caller, for the error message
     */
    private static int decodeCanonicalFloatBits(byte[] content, String what) throws IOException {
        if (content.length != 4) {
            throw new IOException(what + ": OCTET STRING must be 4 bytes, got " + content.length);
        }
        int bits =  ((content[0] & 0xFF) << 24)
                  | ((content[1] & 0xFF) << 16)
                  | ((content[2] & 0xFF) <<  8)
                  |  (content[3] & 0xFF);
        if (bits == 0x80000000) {
            throw new IOException(what + ": -0.0 bits are not canonical (STD-008 sec.17.3.1)");
        }
        boolean isNaN = (bits & 0x7F800000) == 0x7F800000 && (bits & 0x007FFFFF) != 0;
        if (isNaN && bits != 0x7FC00000) {
            throw new IOException(what + ": non-canonical NaN 0x"
                    + String.format("%08X", bits) + " (canonical is 0x7FC00000)");
        }
        return bits;
    }

    /**
     * STD-008 sec.17.3.1 canonical decode shared by the typed {@link #readDouble} channel and
     * the boxed {@code java.lang.Double} top-level item (sec.15.2.1): requires exactly 8
     * content bytes, rejects non-canonical {@code -0.0} bits and non-canonical NaN bit
     * patterns.
     *
     * @param content the OCTET STRING content bytes (header already consumed by the caller)
     * @param what     a short label identifying the caller, for the error message
     */
    private static long decodeCanonicalDoubleBits(byte[] content, String what) throws IOException {
        if (content.length != 8) {
            throw new IOException(what + ": OCTET STRING must be 8 bytes, got " + content.length);
        }
        long bits = 0L;
        for (int i = 0; i < 8; i++) bits = (bits << 8) | (content[i] & 0xFF);
        if (bits == 0x8000000000000000L) {
            throw new IOException(what + ": -0.0 bits are not canonical (STD-008 sec.17.3.1)");
        }
        boolean isNaN = (bits & 0x7FF0000000000000L) == 0x7FF0000000000000L
                     && (bits & 0x000FFFFFFFFFFFFFL) != 0L;
        if (isNaN && bits != 0x7FF8000000000000L) {
            throw new IOException(what + ": non-canonical NaN 0x"
                    + String.format("%016X", bits) + " (canonical is 0x7FF8000000000000)");
        }
        return bits;
    }

    /**
     * Parses INTEGER content bytes (TLV header already consumed by the caller) with the SAME
     * canonical-form checks {@link DerReader#readInteger()} applies internally (X.690 minimal
     * two's-complement: no non-minimal leading {@code 0x00}/{@code 0xFF}). Used by the boxed
     * Byte/Short/Integer/Long/Character top-level items (sec.15.2.1), whose tag is
     * context-specific -- not the universal INTEGER tag {@code readInteger()} itself requires.
     *
     * @param what a short label identifying the caller, for the error message
     */
    private static BigInteger parseCanonicalIntegerContent(byte[] content, String what) throws IOException {
        if (content.length == 0) {
            throw new IOException(what + ": INTEGER content must be at least 1 byte");
        }
        if (content.length >= 2) {
            int b0 = content[0] & 0xFF;
            int b1 = content[1] & 0xFF;
            if (b0 == 0x00 && (b1 & 0x80) == 0) {
                throw new IOException(what
                        + ": non-canonical INTEGER, leading 0x00 with non-negative following byte (0x"
                        + Integer.toHexString(b1) + ")");
            }
            if (b0 == 0xFF && (b1 & 0x80) != 0) {
                throw new IOException(what
                        + ": non-canonical INTEGER, leading 0xFF with negative-marked following byte (0x"
                        + Integer.toHexString(b1) + ")");
            }
        }
        return new BigInteger(content);
    }

    /**
     * Parses a codepoint from already-consumed INTEGER content, applying the same
     * canonical-form (via {@link #parseCanonicalIntegerContent}) plus range and surrogate
     * checks as {@link #readChar} (STD-008 sec.17.3.2). Used by the boxed
     * {@code java.lang.Character} top-level item (sec.15.2.1).
     */
    private static char parseCanonicalCharContent(byte[] content, String what) throws IOException {
        BigInteger v = parseCanonicalIntegerContent(content, what);
        int cp = exactIntOrThrow(v, what);
        if (cp < 0 || cp > 0xFFFF) {
            throw new IOException(what + ": codepoint " + cp
                    + " out of BMP range [0, 0xFFFF] (STD-008 sec.17.3.2)");
        }
        if (cp >= 0xD800 && cp <= 0xDFFF) {
            throw new IOException(what + ": surrogate codepoint 0x"
                    + Integer.toHexString(cp).toUpperCase() + " is not a valid Unicode codepoint");
        }
        return (char) cp;
    }

    /** Wraps {@link BigInteger#longValueExact()}, translating overflow into a fail-secure {@link IOException}. */
    private static long exactLongOrThrow(BigInteger v, String what) throws IOException {
        try {
            return v.longValueExact();
        } catch (ArithmeticException e) {
            throw new IOException(what + ": INTEGER overflow", e);
        }
    }

    /** Wraps {@link BigInteger#intValueExact()}, translating overflow into a fail-secure {@link IOException}. */
    private static int exactIntOrThrow(BigInteger v, String what) throws IOException {
        try {
            return v.intValueExact();
        } catch (ArithmeticException e) {
            throw new IOException(what + ": INTEGER overflow", e);
        }
    }

    /** STD-008 sec.17.3.2: Unicode codepoint INTEGER, BMP non-surrogate. */
    char readChar() throws IOException {
        try {
            BigInteger v = reader.readInteger();
            int cp = v.intValueExact();
            if (cp < 0 || cp > 0xFFFF) {
                throw new IOException("readChar: codepoint " + cp
                        + " out of BMP range [0, 0xFFFF] (STD-008 sec.17.3.2)");
            }
            if (cp >= 0xD800 && cp <= 0xDFFF) {
                throw new IOException("readChar: surrogate codepoint 0x"
                        + Integer.toHexString(cp).toUpperCase()
                        + " is not a valid Unicode codepoint");
            }
            return (char) cp;
        } catch (ArithmeticException e) {
            throw new IOException("readChar: codepoint INTEGER overflow", e);
        } catch (DerException e) {
            throw new IOException("readChar: " + e.getMessage(), e);
        }
    }

    String readUTF() throws IOException {
        try {
            return reader.readUtf8String();
        } catch (DerException e) {
            throw new IOException("readUTF: " + e.getMessage(), e);
        }
    }

    byte[] readOctetString() throws IOException {
        try {
            return reader.readOctetString();
        } catch (DerException e) {
            throw new IOException("readOctetString: " + e.getMessage(), e);
        }
    }

    int readSingleByte() throws IOException {
        // inverse of writeSingleByte
        return readByte() & 0xFF;
    }

    int available() {
        // Simple: 1 if there are more bytes to read, 0 otherwise
        return reader != null && reader.hasMore() ? 1 : 0;
    }

    // =========================================================================
    // Read side: objects
    // =========================================================================

    /**
     * Decodes the next context-tagged item from the stream and returns the object.
     */
    Object readObject() throws IOException, ClassNotFoundException {
        return readObject(null);
    }

    /**
     * {@link #readObject()} for a reader that expects a type. {@code expected} bounds every
     * class the item names, before that class is initialised or anything is constructed: the
     * class of a {@code [1]} record, the component class of a {@code [9]} record array, the
     * proxy of an {@code [8]} item, an enum class ({@code [7]}, a {@code [9]} enum array), and
     * the kind of a {@code [16]} collection. With {@code null} the reader expects no type, so
     * nothing bounds a class the peer names, and each of those items is refused; a null, a
     * string, bytes, a boxed scalar and an array of primitives or strings are still read.
     *
     * <p>The elements of a {@code [16]} collection are not bounded by {@code expected}: a
     * {@code Class} carries no element type.
     */
    Object readObject(Class<?> expected) throws IOException, ClassNotFoundException {
        return readObject(expected, null);
    }

    /**
     * As {@link #readObject(Class)}, additionally admitting a {@code [1]} record of exactly
     * the class {@code alsoRecord}: a carrier that stands for a value of the expected type
     * without being one (the fault carrier for a {@code Throwable}). {@code null} admits none.
     */
    Object readObject(Class<?> expected, Class<?> alsoRecord)
            throws IOException, ClassNotFoundException {
        requireAdmittedForNextItem();
        Tag tag;
        DerReader.TlvHeader hdr;
        try {
            hdr = reader.readTlvHeader();
        } catch (DerException e) {
            throw new IOException("readObject: failed to read TLV header: " + e.getMessage(), e);
        }
        tag = hdr.tag();

        if (CTX_NULL.equals(tag)) {
            // [0] NULL -- no content
            requireNullItemEmpty(hdr.contentLength());
            return null;
        }

        if (CTX_STRING.equals(tag)) {
            // [3] String: content is UTF-8 bytes
            byte[] content;
            try {
                content = reader.readRawContent(hdr.contentLength());
            } catch (DerException e) {
                throw new IOException("readObject: failed to read string content", e);
            }
            return DerUtf8.decode(content);
        }

        if (CTX_BYTES.equals(tag)) {
            // [5] byte[]: content is raw bytes
            try {
                return reader.readRawContent(hdr.contentLength());
            } catch (DerException e) {
                throw new IOException("readObject: failed to read byte[] content", e);
            }
        }

        if (CTX_ARRAY.equals(tag)) {
            // [9] top-level value array: content = UTF8String(arrayWireType) ++ element SEQUENCE.
            byte[] content;
            try {
                content = reader.readRawContent(hdr.contentLength());
            } catch (DerException e) {
                throw new IOException("readObject: failed to read [9] array content", e);
            }
            requireArrayWireType(content);
            if (streamFormat) {
                // Appendix C: reconstitute the [9] array's P2 element sites (references
                // resolved fail-closed against this stream's table) BEFORE the existing
                // record-level decode sees the bytes. No-op for non-@AtomicSerial
                // components (whose elements carry no chain sites).
                try {
                    content = decodeDedup.reconstituteTopLevelArray(content);
                } catch (DerException e) {
                    throw new IOException(
                            "readObject: [9] array stream schema-dedup reconstitution"
                            + " failed: " + e.getMessage(), e);
                }
            }
            DerReader ar = new DerReader(content);
            String awt;
            try {
                awt = ar.readUtf8String();
            } catch (DerException e) {
                throw new IOException("readObject: malformed [9] array wireType", e);
            }
            byte[] seqBytes = Arrays.copyOfRange(content, ar.position(), content.length);
            String componentWT = awt.substring("array:".length());
            if ("enum".equals(componentWT)) {
                // The class-free token belongs to a parameter, whose declaration names the
                // enum; a top-level item has none, and decoding it would hand the reader the
                // decoder's own name holders.
                throw new IOException("readObject: [9] array wire type 'array:enum' names no "
                        + "enum class -- not a top-level form, refused");
            }
            try {
                if (componentWT.startsWith("@AtomicSerial:")) {
                    String cls = componentWT.substring("@AtomicSerial:".length());
                    Class<?> componentBound = recordArrayComponentBound(expected, cls);
                    return streamFormat
                            ? withVerifiedChains(() -> ObjectCodec.decodeNestedArray(
                                    seqBytes, cls, componentBound, 0, decodeUnit, resolution))
                            : ObjectCodec.decodeNestedArray(
                                    seqBytes, cls, componentBound, 0, decodeUnit, resolution);
                }
                requireClassArrayExpected(awt, expected);
                return DerFieldStore.decodePrimitiveArray(seqBytes, awt, resolution, expected);
            } catch (DerException | ClassNotFoundException e) {
                throw new IOException("readObject: [9] array decode failed (" + awt + ")", e);
            }
        }

        if (CTX_COLLECTION.equals(tag)) {
            // [16] top-level Collection/Map value: content = UTF8String(collectionWireType)
            // ++ collectionTLV. Structure copied from the [9] branch. NO stream schema-dedup
            // reconstitution: the [16] interior is EXCLUDED from dedup (the [8]-proxy precedent,
            // STD-006 Appendix C sec.C.6.5) -- required so the encoding stays a pure function of
            // (token, value); see writeCollection. ObjectCodec.decodeTopLevelCollection parses and
            // grammar-validates the token, cross-checks the Option-A outer tag against it (the
            // AnyCodec fence), then delegates to the fully-defended decodeCollection.
            byte[] content;
            try {
                content = reader.readRawContent(hdr.contentLength());
            } catch (DerException e) {
                throw new IOException("readObject: failed to read [16] collection content", e);
            }
            try {
                return ObjectCodec.decodeTopLevelCollection(content, expected, decodeUnit, resolution);
            } catch (DerException e) {
                throw new IOException("readObject: [16] collection decode failed", e);
            }
        }

        if (CTX_ATOMIC.equals(tag)) {
            // [1] @AtomicSerial object. Stream format: the content is a stream-form
            // DedupMarshalledInstanceRecord (STD-006 Appendix C sec.C.5.3), verified and
            // reconstituted to the byte-exact canonical sec.7.8 four-field record —
            // references resolved fail-closed against this stream's table, chain sites
            // processed in pre-order, ceilings metered during the walk — BEFORE the
            // unchanged record-level decode below sees the bytes. (Record-level capture
            // context: the content is already canonical and passes straight through.)
            if (streamFormat) {
                // The record is read in place, out of the input buffer: it is neither copied out nor re-assembled, only its pieces are
                // taken (the payload once, into the array the decoder reads).
                int recStart = reader.position();
                try {
                    reader.skip(hdr.contentLength());
                } catch (DerException e) {
                    throw new IOException("readObject: failed to read @AtomicSerial record bytes", e);
                }
                StreamSchemaDedup.ReconstitutedParts rc;
                try {
                    rc = decodeDedup.reconstituteTopLevelAtomicParts(inputBuf, recStart, hdr.contentLength());
                } catch (DerException e) {
                    throw new IOException(
                            "readObject: [1] stream schema-dedup reconstitution failed: "
                            + e.getMessage(), e);
                }
                // The record's own chain was verified at its chain site (and the parts were taken from that same
                // site), so it is handed on by reference rather than parsed again; nested records consult the same
                // per-stream table.
                MarshalledInstanceRecord rec = MarshalledInstanceRecord.adopt(
                        rc.payload(), rc.chainBytes(), rc.digest(), rc.payloadFormat());
                return withVerifiedChains(() -> decodeAtomicRecord(rec, rc.topChain(), expected, alsoRecord));
            }
            byte[] recBytes;
            try {
                recBytes = reader.readRawContent(hdr.contentLength());
            } catch (DerException e) {
                throw new IOException("readObject: failed to read @AtomicSerial record bytes", e);
            }
            return decodeAtomicRecord(recBytes, expected, alsoRecord);
        }

        if (CTX_ENUM.equals(tag)) {
            // [7] enum: content = UTF8String(declaringClassName) ++ UTF8String(constantName)
            byte[] content;
            try {
                content = reader.readRawContent(hdr.contentLength());
            } catch (DerException e) {
                throw new IOException("readObject: failed to read [7] enum content", e);
            }
            EnumParts enumParts = parseEnumParts(content);
            String className = enumParts.className();
            String constant = enumParts.constant();
            // The item names its class; what the reader expects bounds that name, and the
            // ATOMIC permission gates it, before a constant is resolved (EnumName.admitNamedClass).
            try {
                return au.net.zeus.jgdms.der.getarg.EnumName.resolveNamed(
                        className, constant, expected, resolution, "a [7] enum item");
            } catch (DerException e) {
                throw new IOException("readObject: [7] enum refused: " + e.getMessage(), e);
            }
        }

        if (CTX_PROXY.equals(tag)) {
            // [8] bare java.lang.reflect.Proxy: INTEGER count, count x UTF8String interface name,
            // then a [1] @AtomicSerial InvocationHandler. Reconstruct via Proxy.newProxyInstance.
            byte[] content;
            try {
                content = reader.readRawContent(hdr.contentLength());
            } catch (DerException e) {
                throw new IOException("readObject: failed to read [8] proxy content", e);
            }
            if (expected == null) {
                throw new IOException("readObject: [8] proxy item where the reader expects no "
                        + "particular type -- nothing bounds the classes a peer names; refused");
            }
            ProxyParts parts = parseProxy(content);
            String[] names = parts.names();
            byte[] handlerRec = parts.handlerRec();
            // Endpoint-assigned TOLERANT resolution of the proxy class (NEVER the thread-context
            // loader -- Warres): resolves each interface name independently rather than failing
            // the whole item when a single name doesn't resolve locally. Names that don't resolve
            // are dropped (and logged); the proxy still builds over the resolvable subset.
            // The proxy must be what the reader expects, and the DeSerializationPermission("PROXY")
            // gate (the DER counterpart of AtomicMarshalInputStream.instantiateProxy's; no-op w/o
            // SM; asked about the RESOLVED, narrowed interfaces actually being instantiated) must
            // pass, both BEFORE the proxy class is defined, so before its handler is constructed.
            ProxyWireSupport.Resolved resolved;
            try {
                resolved = ProxyWireSupport.resolveTolerant(names, resolution, expected,
                        DerObjectStreamCodec::checkProxyDeSerializationPermitted);
            } catch (DerException e) {
                throw new IOException("readObject: [8] proxy refused: " + e.getMessage(), e);
            }
            if (!expected.isAssignableFrom(resolved.proxyClass)) {
                throw new IOException("readObject: [8] proxy of " + Arrays.toString(names)
                        + " is not assignable to the expected type " + expected.getName()
                        + " -- refused before its handler is constructed");
            }
            // If (and only if) narrowing occurred, INJECT the FULL original [8] content bytes into
            // the handler's top-level GetArg (DC-1/DC-2: a LOCAL, trusted-decoder value keyed on
            // the receiver's own decode intent, disjoint from the wire field store). A retaining
            // handler ((GetArg) ctor reads getInjected(RAW_FORM_KEY)) then re-emits those bytes
            // verbatim on a later re-forward rather than re-deriving them from the narrowed live
            // proxy -- and the retention is carried by the real handler itself, so
            // Proxy.getInvocationHandler(narrowedProxy) is that handler and JERI's self-check
            // passes with no wrapper. Nothing dropped -> no injection (common case re-encodes fresh).
            // Pass the raw bytes (typed byte[]); RAW_FORM_KEY is applied internally by ObjectCodec.
            byte[] injectedRawForm = resolved.droppedNames.length == 0 ? null : content;
            Object handler = decodeProxyHandler(handlerRec, injectedRawForm);
            if (!(handler instanceof InvocationHandler)) {
                throw new IOException("readObject: [8] proxy handler is not an InvocationHandler ("
                        + (handler == null ? "null" : handler.getClass().getName()) + ")");
            }
            try {
                return Proxy.newProxyInstance(resolved.proxyClass.getClassLoader(),
                        resolved.interfaces, (InvocationHandler) handler);
            } catch (IllegalArgumentException e) {
                throw new IOException("readObject: [8] proxy reconstruction failed", e);
            }
        }

        // Boxed scalar top-level items (STD-008 sec.15.2.1). Each decodes back to the EXACT
        // box its tag names (never a widened/narrowed sibling -- H2) and applies the same
        // canonical-form + range checks the corresponding typed-primitive reader already
        // enforces (fail-secure reject, never tolerate -- H1/principle 6). The parse itself is
        // parseBoxedScalar, which whole-stream admission runs on the same bytes.
        if (CTX_BOOLEAN.equals(tag)) {
            return parseBoxedScalar(tag, readTagContent(hdr, "readObject: [2] boxed Boolean"));
        }
        if (CTX_BYTE.equals(tag)) {
            return parseBoxedScalar(tag, readTagContent(hdr, "readObject: [4] boxed Byte"));
        }
        if (CTX_SHORT.equals(tag)) {
            return parseBoxedScalar(tag, readTagContent(hdr, "readObject: [6] boxed Short"));
        }
        if (CTX_INTEGER.equals(tag)) {
            return parseBoxedScalar(tag, readTagContent(hdr, "readObject: [10] boxed Integer"));
        }
        if (CTX_LONG.equals(tag)) {
            return parseBoxedScalar(tag, readTagContent(hdr, "readObject: [11] boxed Long"));
        }
        if (CTX_FLOAT.equals(tag)) {
            return parseBoxedScalar(tag, readTagContent(hdr, "readObject: [12] boxed Float"));
        }
        if (CTX_DOUBLE.equals(tag)) {
            return parseBoxedScalar(tag, readTagContent(hdr, "readObject: [13] boxed Double"));
        }
        if (CTX_CHARACTER.equals(tag)) {
            return parseBoxedScalar(tag, readTagContent(hdr, "readObject: [14] boxed Character"));
        }

        throw new IOException("readObject: unexpected context tag " + tag
                + " (expected [0],[1],[2],[3],[4],[5],[6],[7],[8],[9],[10],[11],[12],[13],[14],[16]);"
                + " back-references are not supported (sec.15.3), and [15] is the stream-format"
                + " version octet, valid ONLY as the first TLV of the stream — a second or"
                + " mid-stream [15] is rejected here (STD-006 Appendix C sec.C.5.2)");
    }

    /** A {@code [0]} NULL item carries no content. */
    private static void requireNullItemEmpty(int len) throws IOException {
        if (len != 0) {
            throw new IOException("readObject: [0] NULL TLV must have length 0, got " + len);
        }
    }

    /** The two names a {@code [7]} enum item carries. */
    private record EnumParts(String className, String constant) {}

    /** The wire-level front half of reading a {@code [7]} enum item, shared with admission. */
    private static EnumParts parseEnumParts(byte[] content) throws IOException {
        DerReader er = new DerReader(content);
        String className;
        String constant;
        try {
            className = er.readUtf8String();
            constant  = er.readUtf8String();
        } catch (DerException e) {
            throw new IOException("readObject: malformed [7] enum item", e);
        }
        if (er.hasMore()) {
            throw new IOException("readObject: trailing bytes in [7] enum item");
        }
        return new EnumParts(className, constant);
    }

    /**
     * Decodes the content of a boxed scalar item ({@code [2]}, {@code [4]}, {@code [6]}, {@code [10]}-{@code [14]}) to
     * the exact box its tag names, applying the canonical-form and range checks. Shared by {@link #readObject} and
     * whole-stream admission, which discards the result.
     */
    private static Object parseBoxedScalar(Tag tag, byte[] content) throws IOException {
        if (CTX_BOOLEAN.equals(tag)) {
            if (content.length != 1) {
                throw new IOException("readObject: [2] boxed Boolean content length must be 1, got "
                        + content.length);
            }
            int b = content[0] & 0xFF;
            if (b == 0x00) return Boolean.FALSE;
            if (b == 0xFF) return Boolean.TRUE;
            throw new IOException("readObject: [2] boxed Boolean content must be 0x00 or 0xFF, got 0x"
                    + Integer.toHexString(b));
        }
        if (CTX_BYTE.equals(tag)) {
            long lv = exactLongOrThrow(parseCanonicalIntegerContent(content, "readObject: [4] boxed Byte"),
                    "readObject: [4] boxed Byte");
            if (lv < Byte.MIN_VALUE || lv > Byte.MAX_VALUE) {
                throw new IOException("readObject: [4] boxed Byte value " + lv + " out of byte range");
            }
            return Byte.valueOf((byte) lv);
        }
        if (CTX_SHORT.equals(tag)) {
            long lv = exactLongOrThrow(parseCanonicalIntegerContent(content, "readObject: [6] boxed Short"),
                    "readObject: [6] boxed Short");
            if (lv < Short.MIN_VALUE || lv > Short.MAX_VALUE) {
                throw new IOException("readObject: [6] boxed Short value " + lv + " out of short range");
            }
            return Short.valueOf((short) lv);
        }
        if (CTX_INTEGER.equals(tag)) {
            BigInteger v = parseCanonicalIntegerContent(content, "readObject: [10] boxed Integer");
            return Integer.valueOf(exactIntOrThrow(v, "readObject: [10] boxed Integer"));
        }
        if (CTX_LONG.equals(tag)) {
            BigInteger v = parseCanonicalIntegerContent(content, "readObject: [11] boxed Long");
            return Long.valueOf(exactLongOrThrow(v, "readObject: [11] boxed Long"));
        }
        if (CTX_FLOAT.equals(tag)) {
            int bits = decodeCanonicalFloatBits(content, "readObject: [12] boxed Float");
            return Float.valueOf(Float.intBitsToFloat(bits));
        }
        if (CTX_DOUBLE.equals(tag)) {
            long bits = decodeCanonicalDoubleBits(content, "readObject: [13] boxed Double");
            return Double.valueOf(Double.longBitsToDouble(bits));
        }
        if (CTX_CHARACTER.equals(tag)) {
            return Character.valueOf(parseCanonicalCharContent(content, "readObject: [14] boxed Character"));
        }
        throw new IllegalArgumentException("not a boxed scalar tag: " + tag);
    }

    /**
     * Reads the next self-describing object-stream item as a <b>class-free scalar</b> gated on the
     * caller-supplied DECLARED {@code wireType}, reconstructing NO object and loading NO class
     * (STD-011 §B2 class-free candidate projection). This is a strict, non-reconstructing subset of
     * {@link #readObject}:
     * <ul>
     *   <li>The declared type must be one of the inert scalar kinds
     *       ({@code boolean}/int-family/{@code float}/{@code double}/{@code java.lang.String}/{@code
     *       byte[]}); any other declared type ({@code enum:}/{@code array:}/collection/{@code
     *       @AtomicSerial}/{@code char}/{@code Class}/{@code any}) is fail-closed up front.</li>
     *   <li>The item's ACTUAL context tag is cross-checked against the tag the declared scalar type
     *       implies. A constructed/object item ({@code [1]} {@code @AtomicSerial}, {@code [7]} enum,
     *       {@code [8]} proxy, {@code [9]} array, {@code [16]} collection) -- or a mismatched scalar
     *       tag -- sitting in a scalar slot is rejected here <b>before</b> its bytes could reach any
     *       reconstructor. The {@code [1]/[7]/[8]/[9]/[16]} branches of {@link #readObject}
     *       (the only ones that call {@code loadClass} / {@code decodeAtomicRecord} /
     *       {@code enumValueOf} / {@code Proxy.newProxyInstance}) are never entered.</li>
     *   <li>A {@code [0]} NULL item decodes to {@code null} (wire-null) for any scalar slot.</li>
     * </ul>
     * The matched scalar content is decoded with the SAME canonical parsers {@link #readObject}
     * uses, so a value has one decoding whichever path reads it.
     *
     * @param declaredWireType the field's declared wire type (drives the expected scalar tag)
     * @return the decoded scalar (boxed) value, or {@code null} for a {@code [0]} NULL item
     * @throws IOException if the declared type is not a class-free scalar, the actual item tag does
     *                     not match the declared scalar type, or the content is malformed/out of
     *                     range (fail-closed; no class is ever loaded)
     */
    Object readScalarClassFree(String declaredWireType) throws IOException {
        Tag expected = expectedScalarTag(declaredWireType);
        if (expected == null) {
            throw new IOException("readScalarClassFree: declared wire type '" + declaredWireType
                    + "' is not a class-free scalar (enum/array/collection/@AtomicSerial/char/Class/"
                    + "any are fail-closed -- no reconstruction, no class load)");
        }
        DerReader.TlvHeader hdr;
        try {
            hdr = reader.readTlvHeader();
        } catch (DerException e) {
            throw new IOException("readScalarClassFree: failed to read item TLV header: "
                    + e.getMessage(), e);
        }
        Tag tag = hdr.tag();
        // Wire-null: a [0] NULL item is null for any scalar slot (no reconstruction).
        if (CTX_NULL.equals(tag)) {
            if (hdr.contentLength() != 0) {
                throw new IOException("readScalarClassFree: [0] NULL item must have length 0, got "
                        + hdr.contentLength());
            }
            return null;
        }
        // Declared/actual cross-check: the item's tag MUST be exactly the scalar tag the declared
        // type implies. This rejects a constructed/object item ([1]/[7]/[8]/[9]/[16]) or a
        // mismatched scalar tag in a scalar slot -- WITHOUT ever routing those bytes to a
        // reconstructor (no loadClass, no constructor, no Proxy).
        if (!expected.equals(tag)) {
            throw new IOException("readScalarClassFree: declared '" + declaredWireType
                    + "' expects context tag " + expected + " but the slice carries " + tag
                    + " -- fail-closed (no reconstruction, no class load)");
        }
        if (CTX_BOOLEAN.equals(tag)) {
            byte[] content = readTagContent(hdr, "readScalarClassFree: [2] Boolean");
            if (content.length != 1) {
                throw new IOException("readScalarClassFree: [2] Boolean content length must be 1, got "
                        + content.length);
            }
            int b = content[0] & 0xFF;
            if (b == 0x00) return Boolean.FALSE;
            if (b == 0xFF) return Boolean.TRUE;
            throw new IOException("readScalarClassFree: [2] Boolean content must be 0x00/0xFF, got 0x"
                    + Integer.toHexString(b));
        }
        if (CTX_STRING.equals(tag)) {
            byte[] content = readTagContent(hdr, "readScalarClassFree: [3] String");
            return DerUtf8.decode(content);
        }
        if (CTX_BYTES.equals(tag)) {
            return readTagContent(hdr, "readScalarClassFree: [5] byte[]");
        }
        if (CTX_BYTE.equals(tag)) {
            byte[] content = readTagContent(hdr, "readScalarClassFree: [4] Byte");
            long lv = exactLongOrThrow(parseCanonicalIntegerContent(content,
                    "readScalarClassFree: [4] Byte"), "readScalarClassFree: [4] Byte");
            if (lv < Byte.MIN_VALUE || lv > Byte.MAX_VALUE) {
                throw new IOException("readScalarClassFree: [4] Byte value " + lv + " out of range");
            }
            return Byte.valueOf((byte) lv);
        }
        if (CTX_SHORT.equals(tag)) {
            byte[] content = readTagContent(hdr, "readScalarClassFree: [6] Short");
            long lv = exactLongOrThrow(parseCanonicalIntegerContent(content,
                    "readScalarClassFree: [6] Short"), "readScalarClassFree: [6] Short");
            if (lv < Short.MIN_VALUE || lv > Short.MAX_VALUE) {
                throw new IOException("readScalarClassFree: [6] Short value " + lv + " out of range");
            }
            return Short.valueOf((short) lv);
        }
        if (CTX_INTEGER.equals(tag)) {
            byte[] content = readTagContent(hdr, "readScalarClassFree: [10] Integer");
            BigInteger v = parseCanonicalIntegerContent(content, "readScalarClassFree: [10] Integer");
            return Integer.valueOf(exactIntOrThrow(v, "readScalarClassFree: [10] Integer"));
        }
        if (CTX_LONG.equals(tag)) {
            byte[] content = readTagContent(hdr, "readScalarClassFree: [11] Long");
            BigInteger v = parseCanonicalIntegerContent(content, "readScalarClassFree: [11] Long");
            return Long.valueOf(exactLongOrThrow(v, "readScalarClassFree: [11] Long"));
        }
        if (CTX_FLOAT.equals(tag)) {
            byte[] content = readTagContent(hdr, "readScalarClassFree: [12] Float");
            return Float.valueOf(Float.intBitsToFloat(
                    decodeCanonicalFloatBits(content, "readScalarClassFree: [12] Float")));
        }
        if (CTX_DOUBLE.equals(tag)) {
            byte[] content = readTagContent(hdr, "readScalarClassFree: [13] Double");
            return Double.valueOf(Double.longBitsToDouble(
                    decodeCanonicalDoubleBits(content, "readScalarClassFree: [13] Double")));
        }
        // expectedScalarTag admits no other tag (char [14]/Class are non-scalar); defensive.
        throw new IOException("readScalarClassFree: unreachable scalar tag " + tag);
    }

    /**
     * Reads the next item as a scalar array of exactly the declared type, loading no class.
     * The counterpart of {@link #readScalarClassFree} for the {@code [9]} array item.
     *
     * @param declaredWireType a type satisfying {@link DerFieldStore#isScalarArrayWireType}
     * @param maxElements      the most elements the caller accepts
     * @return the primitive array or {@code String[]}, or {@code null} for a NULL item
     * @throws IOException if the item is not an array of the declared type, or is malformed
     *                     (fail-closed; no class is ever loaded)
     */
    Object readScalarArrayClassFree(String declaredWireType, int maxElements) throws IOException {
        requireAdmittedForNextItem();
        DerReader.TlvHeader hdr;
        try {
            hdr = reader.readTlvHeader();
        } catch (DerException e) {
            throw new IOException("readScalarArrayClassFree: failed to read item TLV header: "
                    + e.getMessage(), e);
        }
        Tag tag = hdr.tag();
        if (CTX_NULL.equals(tag)) {
            if (hdr.contentLength() != 0) {
                throw new IOException("readScalarArrayClassFree: [0] NULL item must have length 0,"
                        + " got " + hdr.contentLength());
            }
            return null;
        }
        if (!CTX_ARRAY.equals(tag)) {
            throw new IOException("readScalarArrayClassFree: declared '" + declaredWireType
                    + "' expects an array item but the slice carries " + tag);
        }
        byte[] content = readTagContent(hdr, "readScalarArrayClassFree");
        try {
            DerReader item = new DerReader(content);
            String actual = item.readUtf8String();
            if (!actual.equals(declaredWireType)) {
                throw new IOException("readScalarArrayClassFree: declared '" + declaredWireType
                        + "' but the item is '" + actual + "'");
            }
            return DerFieldStore.decodeScalarArrayClassFree(
                    Arrays.copyOfRange(content, item.position(), content.length),
                    declaredWireType, maxElements);
        } catch (DerException e) {
            throw new IOException("readScalarArrayClassFree: malformed array: " + e.getMessage(), e);
        }
    }

    /**
     * The self-describing object-stream context tag a declared scalar {@code wireType} implies, or
     * {@code null} if the declared type is NOT a class-free scalar ({@code enum:} / {@code array:} /
     * collection / {@code @AtomicSerial} / {@code char} / {@code java.lang.Character} /
     * {@code java.lang.Class} / {@code any}). {@code char} and {@code Class} are deliberately excluded.
     */
    private static Tag expectedScalarTag(String wireType) {
        return switch (wireType) {
            case "boolean", "java.lang.Boolean" -> CTX_BOOLEAN;
            case "byte", "java.lang.Byte"       -> CTX_BYTE;
            case "short", "java.lang.Short"     -> CTX_SHORT;
            case "int", "java.lang.Integer"     -> CTX_INTEGER;
            case "long", "java.lang.Long"       -> CTX_LONG;
            case "float", "java.lang.Float"     -> CTX_FLOAT;
            case "double", "java.lang.Double"   -> CTX_DOUBLE;
            case "java.lang.String"             -> CTX_STRING;
            case "byte[]", "[B"                 -> CTX_BYTES;
            default                              -> null;
        };
    }

    /**
     * Reads {@code hdr}'s content bytes (TLV header already consumed via {@link
     * DerReader#readTlvHeader()}), wrapping a {@link DerException} as a fail-secure
     * {@link IOException}. Shared by every context-tagged item's content read in
     * {@link #readObject}.
     */
    private byte[] readTagContent(DerReader.TlvHeader hdr, String what) throws IOException {
        try {
            return reader.readRawContent(hdr.contentLength());
        } catch (DerException e) {
            throw new IOException(what + ": failed to read content", e);
        }
    }

    /** Encodes an {@code @AtomicSerial} object to its MarshalledInstanceRecord DER bytes (the [1] content). */
    private static void writeAtomicRecordTo(Object obj, DerEncoder enc) throws DerException {
        Class<?> cls = obj.getClass();
        SchemaChain.Result chain = SchemaGenerator.generateChain(cls);
        MarshalledInstanceRecord.encodeCanonicalTo(enc, chain, SchemaGenerator.generateChainBytes(cls),
                payload -> ObjectCodec.encodeHierarchyTo(obj, chain, payload));
    }

    /**
     * A top-level {@code [9]} array of {@code java.lang.Class} (of any dimension) loads every
     * class the peer names. It is admitted only where the reader expects exactly that array
     * type: a type it is merely assignable to ({@code Object}, {@code Object[]},
     * {@code Serializable}) bounds nothing, and with no expected type it is refused.
     */
    private static void requireClassArrayExpected(String arrayWireType, Class<?> expected)
            throws DerException {
        String base = arrayWireType;
        Class<?> exact = Class.class;
        while (base.startsWith("array:")) {
            base = base.substring("array:".length());
            exact = exact.arrayType();
        }
        if ("java.lang.Class".equals(base) && expected != exact) {
            throw new DerException("a [9] array of java.lang.Class where the reader expects "
                    + (expected == null ? "no particular type" : expected.getName())
                    + " -- it is admitted only where exactly " + exact.getTypeName()
                    + " is expected; refused before any class is loaded");
        }
    }

    /**
     * The bound on the component class of a top-level {@code [9]} record array: the expected
     * array type's component type, or {@code Object} when the reader expects a supertype of
     * every array.
     */
    private static Class<?> recordArrayComponentBound(Class<?> expected, String componentClassName)
            throws DerException {
        if (expected == null) {
            throw new DerException("a [9] array of " + componentClassName + " records where the "
                    + "reader expects no particular type -- nothing bounds the class a peer "
                    + "names; refused");
        }
        if (expected.isArray()) {
            return expected.getComponentType();
        }
        if (expected.isAssignableFrom(Object[].class)) {
            return Object.class;
        }
        throw new DerException("a [9] array of " + componentClassName + " records is not "
                + "admissible where the reader expects " + expected.getName() + " -- refused "
                + "before any element is constructed");
    }

    /**
     * Runs {@code op} with this stream's dedup table consulted by nested-record decode (a
     * nested chain byte-identical to one the table verified is not re-parsed). Only called in
     * the stream format, where {@link #decodeDedup} exists.
     */
    private <R> R withVerifiedChains(ObjectCodec.DecodeOp<R> op)
            throws DerException, IOException, ClassNotFoundException {
        return ObjectCodec.callWithVerifiedChains(decodeDedup::verifiedChain, op);
    }

    /**
     * Decodes the bytes inside a [1] {@code CTX_ATOMIC} TLV (a MarshalledInstanceRecord) into
     * its object.
     *
     * @param expected the type the reader expects, or {@code null}: see
     *                 {@link #decodeAtomicRecord(MarshalledInstanceRecord, SchemaChain.Result, Class, Class)}
     */
    private Object decodeAtomicRecord(byte[] recBytes, Class<?> expected, Class<?> alsoRecord,
                                      boolean strict)
            throws IOException, ClassNotFoundException {
        MarshalledInstanceRecord rec;
        try {
            rec = MarshalledInstanceRecord.decode(recBytes);
        } catch (DerException e) {
            throw new IOException("readObject: malformed MarshalledInstanceRecord", e);
        }
        return decodeAtomicRecord(rec, null, expected, alsoRecord, strict);
    }

    /** {@link #decodeAtomicRecord(byte[], Class, Class, boolean)}, not strict. */
    private Object decodeAtomicRecord(byte[] recBytes, Class<?> expected, Class<?> alsoRecord)
            throws IOException, ClassNotFoundException {
        return decodeAtomicRecord(recBytes, expected, alsoRecord, false);
    }

    /** {@link #decodeAtomicRecord(MarshalledInstanceRecord, SchemaChain.Result, Class, Class, boolean)}, not strict. */
    private Object decodeAtomicRecord(MarshalledInstanceRecord rec, SchemaChain.Result verifiedTopChain,
                                      Class<?> expected, Class<?> alsoRecord)
            throws IOException, ClassNotFoundException {
        return decodeAtomicRecord(rec, verifiedTopChain, expected, alsoRecord, false);
    }

    /**
     * Decodes a record already in hand. The class the record names is bounded by
     * {@code expected} before its local schema is read, so before it is initialised or
     * constructed; with no expected type the record is refused before its class is loaded.
     *
     * @param verifiedTopChain the record's own schema chain if the caller (the dedup layer) has
     *                         already verified it, else {@code null} to parse it from the record
     * @param expected         the type the reader expects, or {@code null} when it expects none
     * @param alsoRecord       a record class admitted as well, exactly, or {@code null}; when
     *                         given, every other class is bounded by the strict gate
     * @param strict           bound the class by the strict gate (no {@code Resolve} class, no
     *                         proxy carrier): {@code ObjectCodec.requireStrictlyAdmissibleConstructClass}
     */
    private Object decodeAtomicRecord(MarshalledInstanceRecord rec, SchemaChain.Result verifiedTopChain,
                                      Class<?> expected, Class<?> alsoRecord, boolean strict)
            throws IOException, ClassNotFoundException {
        String leafClassName;
        try {
            leafClassName = verifiedTopChain != null
                    ? verifiedTopChain.chain().get(0).className()
                    : rec.decodeSchemaChain().get(0).className();
        } catch (DerException e) {
            throw new IOException("readObject: failed to decode embedded schema chain", e);
        }
        if (expected == null) {
            throw new IOException("readObject: record of " + leafClassName + " where the reader "
                    + "expects no particular type -- nothing bounds the class a peer names; "
                    + "refused before the class is loaded");
        }
        // Endpoint-assigned resolution (NEVER the thread-context loader -- Warres).
        Class<?> leafClass = resolution.loadClass(leafClassName);
        try {
            if (leafClass == alsoRecord) {
                // The one carrier this read names: admitted as itself.
            } else if (alsoRecord != null || strict) {
                // A fault, or a proxy's handler: used as decoded, so nothing stands in for it.
                ObjectCodec.requireStrictlyAdmissibleConstructClass(expected, leafClass,
                        "a record item");
            } else {
                ObjectCodec.requireAdmissibleConstructClass(expected, leafClass, "a record item");
            }
        } catch (DerException e) {
            throw new IOException("readObject: record refused: " + e.getMessage(), e);
        }
        try {
            Object decoded = MarshalledInstanceCodec.decodeMarshalledInstance(
                    rec, leafClass, verifiedTopChain, decodeUnit, resolution).object();
            if (leafClass == alsoRecord) {
                return decoded; // the carrier itself; the caller converts it
            }
            // JOSS parity, and what nested values and a MarshalledInstance root already get: a value that
            // implements Resolve (a singleton constraint, a serializer) is replaced by its readResolve().
            // The expected type bounds what a proxy carrier resolves to, and the result is checked.
            return ObjectCodec.resolveAs(decoded, expected, "a record item");
        } catch (DerException e) {
            throw new IOException("readObject: decode failed for " + leafClassName, e);
        }
    }

    /**
     * Decodes the handler record of an {@code [8]} proxy item, bounded as an
     * {@link InvocationHandler} before it is constructed, additionally injecting {@code injectedRawForm} into
     * the decoded object's top-level {@code GetArg} (read via
     * {@link org.apache.river.api.io.AtomicSerial.GetArg#getInjected(String)} under
     * {@link RawWireFormRetaining#RAW_FORM_KEY}, which the callee applies internally). Used ONLY for
     * the {@code [8]} proxy handler so a narrowed proxy's handler receives its original {@code [8]}
     * wire bytes. Decodes via the typed-parameter public {@link ObjectCodec#decodeHierarchy(Class,
     * au.net.zeus.jgdms.der.schema.SchemaChain.Result, byte[],
     * net.jini.io.context.DeserializationCompletion, au.net.zeus.jgdms.der.getarg.ResolutionContext,
     * byte[])} directly (the embedded schema always drives decode, S7.8), mirroring
     * {@link MarshalledInstanceCodec#decodeMarshalledInstance} minus the schema-digest classification
     * that this proxy path discards.
     *
     * @param injectedRawForm the enclosing {@code [8]} TLV content bytes to inject, or {@code null}
     *                        to inject nothing (no narrowing at this hop)
     */
    private Object decodeProxyHandler(byte[] recBytes, byte[] injectedRawForm)
            throws IOException, ClassNotFoundException {
        if (injectedRawForm == null) {
            // No narrowing -> no injection: the plain path, bounded strictly as a handler.
            return decodeAtomicRecord(recBytes, InvocationHandler.class, null, true);
        }
        MarshalledInstanceRecord rec;
        SchemaChain.Result chain;
        try {
            rec = MarshalledInstanceRecord.decode(recBytes);
            chain = rec.decodeSchemaChainAsResult();
        } catch (DerException e) {
            throw new IOException("readObject: malformed MarshalledInstanceRecord", e);
        }
        String leafClassName = chain.chain().get(0).className();
        // Endpoint-assigned resolution (NEVER the thread-context loader -- Warres).
        Class<?> leafClass = resolution.loadClass(leafClassName);
        try {
            ObjectCodec.requireStrictlyAdmissibleConstructClass(InvocationHandler.class, leafClass,
                    "an [8] proxy handler");
            // Resolved as the plain path resolves: a handler that implements Resolve is
            // replaced, and the result must still be a handler.
            return ObjectCodec.resolveAs(
                    ObjectCodec.decodeHierarchy(leafClass, chain, rec.payloadBytes(),
                            decodeUnit, resolution, injectedRawForm),
                    InvocationHandler.class, "an [8] proxy handler");
        } catch (DerException e) {
            throw new IOException("readObject: decode failed for " + leafClassName, e);
        }
    }

    /** {@code DeSerializationPermission("PROXY")} gate for [8] reconstruction; no-op without a {@link SecurityManager}. */
    private static void checkProxyDeSerializationPermitted(Class<?>[] interfaces) {
        checkProxyDeSerializationPermitted(interfaces, System.getSecurityManager());
    }

    /**
     * Testable seam for the [8] {@code DeSerializationPermission("PROXY")} gate (mirrors
     * {@code ObjectCodec.checkAtomicDeSerializationPermitted}). The permission is checked against an
     * {@link AccessControlContext} built from the proxy interfaces' protection domains -- the
     * DER-path counterpart of JOSS {@code deSerializationPermitted(PROXY)} -- so a deployment can
     * govern which interface codebases may be reconstructed as a proxy from an untrusted stream.
     *
     * @param interfaces the resolved proxy interfaces about to be reconstructed
     * @param sm         the active security manager, or {@code null}
     * @throws SecurityException if {@code sm} denies {@code DeSerializationPermission("PROXY")}
     */
    @SuppressWarnings("removal")
    static void checkProxyDeSerializationPermitted(Class<?>[] interfaces, SecurityManager sm) {
        if (sm == null) return;
        AccessControlContext ctx = AccessController.doPrivileged(
                (PrivilegedAction<AccessControlContext>) () -> {
                    Set<ProtectionDomain> domains = new LinkedHashSet<>();
                    for (Class<?> i : interfaces) {
                        if (i == null) continue;
                        ProtectionDomain pd = i.getProtectionDomain();
                        if (pd != null) domains.add(pd);
                    }
                    return Security.create(domains.toArray(new ProtectionDomain[0]));
                });
        sm.checkPermission(PROXY_PERM, ctx);
    }

    // =========================================================================
    // Write-side drain
    // =========================================================================

    /**
     * Compacts everything written since the last drain into one array, writes it to the
     * given output stream, and resets the buffer. A stream whose earlier item failed after
     * changing it refuses (see {@link #poisoned}); so does one whose sink threw, because the sink may
     * have taken a prefix and a retry would duplicate it.
     */
    void drainTo(OutputStream out) throws IOException {
        requireWritable();
        if (writing) {
            poisoned = true;
            throw new IOException("DER stream: drain while an item is being encoded");
        }
        byte[] bytes;
        try {
            bytes = writeOut.toByteArray();
        } catch (IllegalStateException e) {   // the encoder latched a failure (e.g. it outgrew an array)
            poisoned = true;
            throw new IOException("DER stream is unusable: the encoder failed (" + e.getMessage() + ")", e);
        }
        try {
            out.write(bytes);
        } catch (IOException | RuntimeException e) {
            // the sink may have taken a prefix: resending the whole buffer would duplicate it, so the stream is dead
            poisoned = true;
            throw e;
        }
        writeOut.reset();
    }
}
