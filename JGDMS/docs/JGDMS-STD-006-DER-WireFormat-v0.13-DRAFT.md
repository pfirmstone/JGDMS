# JGDMS-STD-006 — ATOMIC DER Wire Format

> **Format name.** This standard defines the wire format named **ATOMIC DER** — it names
> the `@AtomicSerial` object model it encodes (not the transport, not the project). The
> **standard document identifier** remains `JGDMS-STD-006` (family consistency with
> STD-001/003/008/…). Throughout: "ATOMIC DER" is the format's proper name; generic
> "DER" (X.690 DER, "DER-encoded", "the DER value tree") continues to mean the ASN.1
> encoding rules and is unchanged.

**Status:** Draft (working scaffold for discussion). **§3.7 amended for STD-011 v0.2 let bindings, pending the STD-006 owner's acceptance** (a second permitted exception for the STD-011 binding list; the only change to the text of this standard; STD-006's own version number is not bumped). STD-011 Appendix B §B.7 also PROPOSES, and does not apply, §4.5 table rows for `maxBindings` and `maxEffectiveDepth` (decode-time metered, like `maxExprDepth`; `maxExpandedCost`, a T6 sum like `maxExprCost`, is not proposed), under the same acceptance. **Proposal for the STD-006 owner (not applied to the §3.7 argument):** the §3.7 second-exception paragraph and the sentence "DER cannot express one" could name the class that backward-only references admit besides cycles, namely acyclic sharing that expands exponentially, state that its bound is STD-011 §10.3.1 (`xCost`) and §10.5 and the `effDepth` ceiling and not the encoding, and qualify "DER cannot express one" (a forward or self index is expressible, and is rejected by a checked rule, not made impossible). *(v0.2: owner answer Q7; owner decision 6, review S-m7, Chisel 2026-11-14)*
**Version:** 0.13-DRAFT
**Applies to:** JGDMS, DirtyChai (JDK fork), and non-JVM JGDMS participants
**Depends on:** JGDMS-STD-001 (@AtomicSerial), JGDMS-STD-003 (Multi-Subject Identity)
**Supersedes (on completion):** the Java-serialization-based JERI wire encoding
**Integral parts:** **Appendix C — Stream Schema Dedup**
(`JGDMS-STD-006-Appendix-C-Stream-Schema-Dedup-v0.1-DRAFT.md`, internal version
0.3-DRAFT; **kept as a separate file, letter C — RL-JGDMS-0133, freeze decision 19**) is a **NORMATIVE, MANDATORY** part of this
standard — **RATIFIED by Peter, 2026-07-21**: dedup is the sole stream form of the
released DER object-stream format (one record sequence, one stream encoding; no
non-dedup variant exists). Every conformant implementation of this standard's object
streams MUST implement Appendix C; a stream lacking its `[15]` version octet or its
dedup grammar is malformed and MUST be rejected. Appendix C's ceilings compose with
§4.5's table; its record-level canonical full forms (non-stream contexts:
`MarshalledInstance` capture, persistence) are defined in Appendix C §C.5.3–§C.5.4.

**Other parts (status pending).** The **EntryRep-v2 amendment**
(`JGDMS-STD-006-Appendix-EntryRep-v2-DRAFT.md`, sections numbered A.n) is an amendment to
this standard. Whether it is an integral part of 1.0 is freeze decision 18, which is not yet
ruled by the operator; the decisions board and the review seats treat it as integral to 1.0.
There is no Appendix B. **Appendix D — Sidecar Registrar Records**
(`JGDMS-STD-006-Appendix-D-Sidecar-Registrar-Records-v0.1-PROVISIONAL.md`) is
**PROVISIONAL** and is not part of the frozen core (RL-JGDMS-0195).

> **Freeze edit pass (2026-11-29, spec text only).** Applied: RL-JGDMS-0133 (freeze
> decisions 2, 3, 4, 6, 14, 15, 16, 17, 19, 22; decision 6 as superseded by RL-JGDMS-0196),
> RL-JGDMS-0192 to RL-JGDMS-0196, the decisions-board and EntryRep-review items recorded
> as agreed, RL-JGDMS-0253 (§7.4 wording), RL-JGDMS-0254 (STD-008 §15.2.x and §17.3.x moved
> to §7.9 and §7.6.2), RL-JGDMS-0255 (§7.7.7) and RL-JGDMS-0256
> (`asn1/JGDMS-STD-006-v0.13-validation.md`). Not decided in this pass: where
> `maxScalarBytes` lives, `-0.0` handling, canonical field-value bytes (R6), and decisions
> D5 to D10. Items still open are listed in §10.

> **Design-gap fix pass (2026-11-29, spec text only; after the Opus review of the freeze
> edit pass).** It decides nothing. Text marked **[PROPOSED - operator]** is a proposed
> rule that waits for the operator: the §7.4 key rule (§10, item 22), the §7.7.7 fetch
> bounds (§10, item 23), the §8.3 loader paragraph (§10, item 29(a)), and §10 items 30 to
> 37. §10 item 29 asks the operator one question (whether the `[7]` and `[9]` byte
> encodings move here from STD-008). The wording-only changes (the fail-closed wording in
> §7.7.7 and the §4.5 `maxNesting` row) state refusals that the existing rules already
> imply. Every new obligation is marked **[PROPOSED - operator]**.

> **Null at an `Any` position (2026-12-23, approved by the operator).** §3.12: a null `Any`
> value has one form, the bare DER `NULL`; `[20]`, `[30]` and `[31]` never wrap `NULL`, and §3.12
> states where a decoder MUST reject them. Earlier text of this draft named DER `NULL` as the
> inner record of a stateless class. The grammar admits the null through one added type,
> `AnyValue ::= CHOICE { nullValue NULL, element AnyElement }`, held at every `any` position
> (§3.12 and the ASN.1 module); `AnyElement` is unchanged and no encoded octet changes.

> **Editorial note (v0.13-DRAFT):** This is a working scaffold. Sections marked
> **[OPEN]** require Peter's knowledge of the exact field layout of the current
> implementation. Sections marked **[PROPOSED]** are design suggestions for
> discussion, not settled decisions. The ASN.1 module compiles under asn1tools 0.167.0
> (see `asn1/JGDMS-STD-006-v0.13-validation.md`). That tool does not enforce `SIZE`. An
> independent compiler (asn1c) is required before 1.0 (RL-JGDMS-0256); downloading it
> needs the operator's yes.
>
> **Naming/structure pass (2026-07-06)** — **RATIFIED by Peter:** (1) the wire format
> is named **ATOMIC DER** (names the `@AtomicSerial` object model it encodes); the
> standard document id stays `JGDMS-STD-006` and generic "DER" (X.690) is unchanged —
> only the format's proper name changed (title, §1 note, §8 headings/prose).
> **Wire-identifier rename — RATIFIED by Peter (2026-07-10):** the earlier decision to
> keep the wire/code identifiers verbatim is **superseded**. The constraint constant is
> now `MarshallingFormat.ATOMIC_DER` and the on-wire/in-code identifier string is
> `"JGDMS-STD-006/ATOMIC-DER"`, aligning them with the format's proper name. This IS an
> on-wire format-identifier change; it is safe precisely because STD-006 is a pre-1.0
> DRAFT with no deployed peers, and is deliberately made before v1.0. (Applied to
> `jgdms-platform`, `jgdms-der`, `jgdms-jeri` main + tests.)
> (2) The §4.4 OID root is restructured under **Zeus Project Services Pty Ltd**
> (registrant): `zeusProjectServices → jgdms(1) → atomicDer(1) → wireTypes(1)`, with
> `TypedWireObject` typeIds under `…atomicDer.wireTypes`. `<PEN>` (written `999999`) is
> a clearly-marked PLACEHOLDER; Zeus Project Services Pty Ltd will register an IANA PEN
> and it MUST be replaced before v1.0. **[SUPERSEDED 2026-11-18: the PEN is 66213 (§4.4).]**
>
> **Ratified follow-ups (2026-07-06).** §7.4 **SCAP signature TBS = canonical DER of
> the signed fields** (RATIFIED): each signed record's to-be-signed content is
> `DER(SEQUENCE{signed fields})` with the signature field excluded (per-record coverage
> table in §7.4), replacing the as-built non-DER `writeUTF` `canonicalBytes()`.
> **Clean break** — SCAP unreleased → no legacy verdicts, no dual-format cutover, no
> signature-format versioning; DER-canonical TBS from first release. Impl follow-up
> (change SCAP classes to sign/verify over the DER TBS, not `canonicalBytes()`) flagged
> as a separate `jgdms-platform` code task (not this doc branch). §7.7.1
> **hash-algorithm migration = Option B**
> (RATIFIED): the mandatory `hashAlgorithm` version tag makes the scheme self-describing
> (`1` = ATOMIC DER `SHA-256(DER(EntrySchemaRecord))`, `2` = legacy RULE-7 64-bit;
> unknown = reject; match within one algorithm only; enumerant numbers still to pin).
> **[Value `2` WITHDRAWN 2026-11-21: `hashAlgorithm` admits only `1`, RL-JGDMS-0196; §7.7.1.]**
> §7.6 **`Throwable` = the SAFE SUBSET** (RATIFIED): only inert data travels —
> `className` (name string), `message`, `stackTrace`, `suppressed[]`, `cause` (nested
> `ThrowableRecord`s, `[0]`/`[1]` context-tagged for distinct-tag validity). The as-built
> serializer's **reflective-constructor reconstruction is EXCLUDED** and its `clazz`
> (`Class`), `perm` (`Permission`), and `classname`/`length`/`eof` fields are **dropped**
> (gadget-adjacent; a `Permission`, if ever needed, follows the §7.6 string-form rule).
> ASN.1 module updated (`ThrowableRecord` gains `suppressed`; both nesting fields
> context-tagged) and re-validated (asn1tools, 55 types; both/cause-only/suppressed-only
> round-trip).
>
> **Open-item resolution pass (2026-07-06)** — resolved the remaining `[OPEN]`
> markers. **RATIFIED by Peter (2026-07-06):** §4.4 top-level discriminator is
> **OID-rooted** (`TypedWireObject`, single discriminator per board H3; registrant Zeus
> Project Services Pty Ltd, PEN placeholder pending registration); §7.6 `Permission` and §7.5
> `PermissionGrant`/`DigestGrant` are **NOT structured DER** — carried as textual
> string form and **re-parsed** through the trusted policy parser (governing
> authority-vs-signature principle now stated in §7.5); §7.6 `Date` is **epoch-millis
> `INTEGER`**; §7.6 `MarshalledObject` nesting is **bound to `MAX_NESTING` + §4.5 size
> caps** (a `maxNesting` number still to set; the `MarshalledObject` form has since
> been withdrawn, §7.6); **§7.3.1 (new) verification policy** —
> the `DigestCodeSource.unverified` flag does not travel, decode forces the UNVERIFIED
> state and reconstructs by direct field-set (no re-compute/re-download), and the
> receiver verifies only against code present or being loaded anyway (never
> download-to-verify). **Resolved from source:** §7.3
> `DigestCodeSourceRecord` (`DigestCodeSource.java`), §7.4 SCAP field lists
> (`au.net.zeus.jgdms.api.codebase.*` — no `SignedVerdict` class; signatures inline),
> §7.6 `URL`/`URI`/`File`/`UID`/`Properties`/`StackTraceElement` (their serializers) +
> full substituted-type set (adds `Uuid`/`Marker`), §7.7.1 RULE-7 hash (as-built =
> 64-bit-truncated SHA-256 over `writeUTF`; DER = 32-byte `SHA-256(DER(...))`), §7.7.7
> `getTrustBundle()` (confirmed) and `SvidRotationListener` (confirmed — deliberately
> **not** a `@FunctionalInterface`; `addListener`), §7.7.8 `UnicastResponse`/
> `SslEndpoint.getInstance` stub path. The ASN.1 module was updated (structured
> `Permission` removed; `PermissionTextForm`/`PermissionGrantTextForm` added) and
> re-validated with asn1tools (compiles, 50 types). Items still needing Peter:
> OID-root PEN, `maxNesting` value, the §4.5 ceiling numbers, the §7.7.1 migration
> option, `Throwable` field-set scope, and the §7.7.5 `attributes`/`attributeTemplates`
> SET-OF flip.
>
> **Changes in v0.13 (from v0.12)** — external review fixes; all module changes are
> to unreleased formats, so no compatibility window applies:
> - **§4.5 (new) — distinct-tag rule + profile size ceilings.** Several §7 modules
>   were invalid ASN.1: X.680 requires an `OPTIONAL` component's tag to be distinct
>   from every component that can follow it. Violations fixed with context tags (or
>   field removal): `MulticastAnnouncementRecord`/`MulticastRequestRecord`
>   (`signerCert` vs `signature`, both OCTET STRING — inside the signed TBS),
>   `DigestCodeSourceRecord` (`certificates` SEQUENCE OF vs `digest` SEQUENCE, both
>   tag 0x30), `ServiceTemplateRecord` (two consecutive `SEQUENCE OF … OPTIONAL`),
>   the proposed `Permission` form (`name`/`actions` both UTF8String OPTIONAL), and
>   `MarshalledInstanceRecord` (`codebaseAnnotation` vs `payloadFormat`, both
>   UTF8String — resolved by **deleting** the field, see below). The as-built Java
>   decoder's count-the-remaining-UTF8Strings rule is withdrawn. §4.5 also assigns
>   named profile ceilings to every `SIZE(0..MAX)` (design principle 5 requires a
>   declared bound; `MAX` without a profile number was a violation).
> - **§7.8 — `codebaseAnnotation` REMOVED from `MarshalledInstanceRecord`.** It
>   contradicted §8.3 ("no codebase annotation field at any level") and reintroduced
>   the §8.1 stale-URL hazard. `CodebaseAccessor` over authenticated TLS is the one
>   and only codebase channel. This also removes the ASN.1 ambiguity above.
> - **§7.8 — hierarchy payload layout added (was unspecified).** The as-built
>   encoding — outer wrapper SEQUENCE, one private per-class SEQUENCE in
>   **superclass-first (root-first, leaf-last)** order, opposite to the leaf-first
>   schema chain — was implemented (`ObjectCodec.encodeHierarchy`) but absent from
>   the spec; a non-JVM party could not interoperate from the document alone. Now
>   normative, with the chain↔payload index correspondence stated.
> - **§7.8/§12.4 — fail-secure schema resolution.** `schemaDigest` is now verified
>   against the embedded `schemaBytes` leaf record before any use (it is a routing
>   hint, not an integrity claim); absent, corrupt, or digest-mismatched
>   `schemaBytes` is a hard **reject** — the previous "fall back to the local
>   schema and accept defaults" step violated design principle 6 (no permissive
>   fallback) and §7.8's own MUST. The registry is no longer a decode-time fallback.
> - **§7.7.7 — TBS binds the format identifier; replay note.** The signature input
>   is now `DER(SEQUENCE { formatName, protocolVersion, …record fields })` with the
>   format name and version signed-but-not-transmitted (known from the packet
>   header), preventing cross-format/cross-protocol signature reuse. A normative
>   note records that announcements carry no freshness and MUST be treated as
>   advisory (replayable) hints; trust is established only at the authenticated
>   unicast step.
> - **`DEFAULT` eliminated from all modules** (`hashAlgorithm INTEGER … DEFAULT 1`,
>   `tlsRequired`/`renewable`/`nullable BOOLEAN DEFAULT TRUE`): DER mandates
>   omitting a component equal to its DEFAULT, so an implementation that encodes it
>   explicitly silently breaks byte-equality entry matching (§7.7.2) and signed
>   records. All such fields are now mandatory.
> - **§7.7.6 — `Lease.ANY` vs `Lease.FOREVER` corrected.** `-1` is `Lease.ANY`
>   ("any duration acceptable"), not FOREVER (`Long.MAX_VALUE`); the two named
>   values are now distinct. (Closes open item 13.)
> - **§12 — registry fixes.** The unenforceable "registration requires the owning
>   service" rule is dropped (content addressing makes registration by any
>   authenticated party safe); `isCompatible` is redefined over the full Merkle
>   chain (the leaf-only prefix rule gave wrong answers across §11.4/§11.6
>   hierarchy evolutions).
> - **§7.2 — normativity clarified**: the ASN.1 module is the target DER form for
>   conformance to this standard; the as-built `writeInt`/`writeUTF` byte framing is
>   transitional documentation of the current transport, superseded at the Tier-0
>   envelope migration (§5.4).
> - **§7.6 — `Permission` row corrected**: `PermissionSerializer` was deleted from
>   the JOSS engine (2026-06, reflective-gadget removal); whether `Permission` travels
>   at all was left `[OPEN]` here and is **RESOLVED in the 2026-07-06 pass**
>   (RATIFIED: string-form + reparse, not a structured type).
> - **§7.8 — schema-identity comment corrected**: `className` is part of
>   `AtomicSerialSchemaRecord`, so identical field lists under different class names
>   hash differently (the previous wording claimed otherwise).
> - *(type-model-pinning addendum, 2026-07-05)* — **§3.12 (new subsection) "Wire
>   Type Model."** Pins, as normative STD-006 text, the closed-subset type algebra
>   from `docs/der-type-model-and-element-rule.md` (board-reviewed design memo):
>   `Scalar | AtomicSerialObject | Collection(WireType…) | Any`, the
>   declaration-based element-derivation rule (no annotation — the developer's
>   existing generic declaration is the sole signal, mirroring §3.8's
>   declared-class ordering discriminator), the exclusion boundary (no raw
>   `Object` graphs outside `Any`, no arbitrary `Serializable`, no cycles), the
>   `Any` `CHOICE` form and its context-tag registry (scalars `[0]`-`[9]`
>   `IMPLICIT`; `atomicSerialObject [20]`, `canonicalCollection [30]`,
>   `orderedCollection [31]` `EXPLICIT` so each arm's own load-bearing outer tag
>   survives, X.680 §31.2.7), and the four decoder fences as normative
>   obligations (`MAX_NESTING` through every `Any` recursion; the `Any` object
>   body gated through the identical `DeSerializationPermission("ATOMIC")` +
>   `ResolutionContext` + `check(GetArg)` path, hierarchy-wide; unknown/mismatched
>   tag hard reject; canonical minimal tag encoding). Cross-references §3.8
>   (ordering discriminator, octet-sort) and §7.6 (the six collection
>   productions). Corresponding `.asn1` `AnyElement CHOICE` production added
>   (`docs/asn1/JGDMS-STD-006-v0.13.asn1`), compiled and validated with
>   asn1tools.
> - *(review addendum, 2026-07-04)* — ASN.1 grammar validation (open item 20,
>   `docs/asn1/`): value references renamed to conformant case (`maxFields` …,
>   `leaseForever`/`leaseAny`); §7.2/§7.3 ceilings promoted from comments to value
>   assignments (`maxDomains`/`maxCerts`/`maxCertLen`/`maxDigestLen`; the duplicate
>   `MAX_CERT_COUNT`/`MAX_CERT_BYTES` names merged into `maxCerts`/`maxCertLen`);
>   §4.3 `AlgorithmIdentifier` parameters-absent rule (RFC 5280/8702); §4.6 (new)
>   tagging mode `EXPLICIT TAGS` with `ReducingDomainRecord` arms marked
>   `IMPLICIT`; §7.7.7 `MulticastTbs` concretised into
>   `MulticastAnnouncementTbs`/`MulticastRequestTbs`; two Markdown fence fixes.
> - *(collection-ordering addendum, 2026-07-04)* — **§3.8 (new subsection) "Encounter
>   order and serialized equality."** Element order of a collection field is now
>   governed by whether the declared type **guarantees a deterministic iteration
>   order**. **PRESERVE** (deterministic): the JDK 21 sequenced backbone (`List`,
>   `Deque`, `LinkedHashSet`, `LinkedHashMap`, `SortedSet`/`TreeSet`,
>   `SortedMap`/`TreeMap`), plus `EnumSet`/`EnumMap` (ordinal order), the concurrent
>   *sorted* `ConcurrentSkipListSet`/`ConcurrentSkipListMap`, `CopyOnWriteArrayList`
>   (a `List`), and all arrays (incl. `byte[]`). **CANONICALISE** (non-deterministic /
>   unspecified): `HashSet`, `HashMap`, `ConcurrentHashMap` (hash-bucket order);
>   `CopyOnWriteArraySet` and the concurrent insertion/FIFO queues/deques
>   (`ConcurrentLinkedQueue`/`Deque`, the blocking queues/deques, `LinkedTransferQueue`,
>   `DelayQueue`, `SynchronousQueue`) — insertion/FIFO order is race-dependent, hence not
>   deterministic; contrast the non-concurrent `LinkedHashSet`/`ArrayDeque`, which preserve;
>   and `PriorityQueue`/`PriorityBlockingQueue` (iterator disclaims order — priority order
>   rebuilt at the receiver) — octet-sorted per X.690 §11.6. (The codec now implements all
>   six collection tokens with the pinned `SET OF`/`SEQUENCE OF` tags and §11.6 order
>   enforcement — branch `der-collection-codec`.) The subsection
>   documents the deliberate consequence that serialized byte-equality is
>   **order-sensitive** for preserved types and **stricter than object `equals`** for
>   the insertion-ordered `LinkedHashSet`/`LinkedHashMap` (they inherit the
>   order-independent `Set`/`Map` `equals`); the element-derived-order types
>   (`SortedSet`/`SortedMap`, `EnumSet`/`EnumMap`, `ConcurrentSkipList*`) and the
>   positional types (`List`, arrays) have **no** such tension. Cross-referenced from
>   **§7.6** (collection-field note), scoped **§9 item 5**, and added as **§9 conformance
>   item 14**. The two unordered attribute-bag sequences —
>   `ServiceItemRecord.attributes` and `ServiceTemplateRecord.attributeTemplates` — are
>   annotated **"behavioural; unordered (§3.8)"** (comments only; no field-structure
>   change), consistent with the `Properties` row. Full rationale:
>   `docs/der-collection-ordering-research.md`.
>
> **Changes in v0.12 (from v0.11):**
> - §6.3/6.4, §7.2, §7.6, §8.2, §9, §10 — **§7.2 reconciled with the as-built
>   implementation `net.jini.jeri.RemoteContextCodec`** (jgdms-jeri), which is the
>   live transport (client `BasicInvocationHandler.marshal`, server
>   `BasicInvocationDispatcher.unmarshal`). The prior `AccessControlContextSerializer`
>   (`org.apache.river.api.io`, with `DomainIdentityRecord` + the
>   `[httpmdCount][…][anonCount]` format) was an **earlier implementation, since replaced**
>   by `RemoteContextCodec` — gone from live source (only a stale bundled-source build
>   artifact remains under `target/`). Three substantive corrections to the workload-identity
>   (Layer 2) path — two reflect a deliberate hardening, the third fixes a
>   privilege-escalation bug:
>     1. **No principals on the wire.** The transmitted ACC is the caller's *reducing*
>        domain set — **codebases only**. The additive workload principals are stamped
>        at the receiver from the authenticated mTLS `RemoteSubject`, never from the
>        wire. `DomainIdentityRecord` loses its `principals` field.
>     2. **No `anonCount`/verifiable-vs-anonymous split.** *Every* reducing domain is
>        transmitted inline as a codebase-identity record discriminated by a `kind`
>        (null-CS / DigestCodeSource / URL). There are no anonymous placeholder domains
>        and no separate count; a null-CodeSource domain is transmitted (dropping it
>        would *elevate* authority) and reconstructed codebase-less + principal-bearing.
>     3. **`jrt:/java.base` exclusion is REQUIRED — and was a bug when missing.** The
>        platform `java.base` domain is always fully privileged (`AllPermission`),
>        native, and unstamped, so it is *not* a reducer: reconstructing it with the
>        remote principals would inherit the receiver's unconditional platform grant (an
>        escalation). It MUST be excluded by the encoder *and* refused by the decoder.
>        `RemoteContextCodec` was found transmitting it (no `jrt:` filter at all) — a
>        privilege-escalation bug — now FIXED on both ends (`isJavaBaseModule`). Other
>        `jrt:` modules are retained. (The draft's `jrt:` exclusion was therefore
>        correct; only the `anonCount`/placeholder *machinery* around it is withdrawn.)
>   This decouples STD-006 §7.2 from the (separate, unchanged) **user-identity** path:
>   JWT/OIDC `UserSubject`s (§7.1 `UserSubjectBlock`, the `0x02` block) *are* still
>   transmitted and independently verified at the receiver — see §7.1 and STD-003.
> - §4.1 — replaced the illustrative `httpmdCount : 4B BE` example (a notation that was
>   never implemented) with `domainCount : 4B BE`, the real fixed-width counter in
>   `RemoteContextCodec`.
>
> **Changes in v0.11 (from v0.10):**
> - §3.9 — Three decoding cases clarified: "the schema" always refers to the
>   `MarshalledInstance` embedded schema (the at-marshal-time schema), not the
>   code's current `serialForm()`. These may differ when schema and code have
>   evolved independently. The `@AtomicSerial` `GetArg` layer bridges the
>   divergence in all cases.
> - §3.11 — New paragraph: `@AtomicSerial` as the compatibility layer between
>   schema and code. Schema and code are independently evolvable; `GetArg` absorbs
>   all divergence at runtime; the `MarshalledInstance` schema is always authoritative
>   for the data it accompanies.
> - §7.8 — `MarshalledInstanceRecord`: added normative statement that the embedded
>   schema is always authoritative for decoding and must be used in preference to
>   the code's current `serialForm()`. Cross-reference to STD-007 §3.6.

---

## 1. Purpose and Scope

This specification defines a **language-neutral, DER-encoded wire format** for the
data objects that JGDMS transmits over JERI endpoints. It is the canonical successor
to the Java-serialization-based encoding that JGDMS has used to date.

The goals are:

- **Cross-runtime participation.** A non-JVM process (Python, Rust, Go, C) can
  encode and decode JGDMS wire objects using standard ASN.1/DER tooling, without
  reimplementing the Java Object Serialization Stream Protocol.
- **Attack-surface reduction.** A single, schema-defined decode path eliminates the
  multiple object-instantiation channels (`TC_OBJECT`, `TC_PROXYCLASSDESC`, etc.)
  that have made Java serialization the JVM's richest vulnerability class.
- **Encoding consistency.** The JGDMS identity layer (SPIFFE X.509 SVIDs, trust
  bundles) is already DER. A DER object layer means the entire data plane uses one
  encoding family, and any participant that already parses SVIDs for TLS has the
  toolchain in hand.
- **Format-independent validation.** The `@AtomicSerial` validation contract
  (`check(GetArg)` invariant enforcement, `SerialForm[]` shape declaration) is
  preserved unchanged. Only the encoding beneath it changes.

This specification does **not** change the `@AtomicSerial` validation semantics
(STD-001), the identity model (STD-003), the SCAP pipeline (STD-002), or the JERI
transport/TLS layer. It defines only the on-the-wire octet encoding of object state
and the negotiation by which DER and legacy encodings coexist during migration.

---

## 2. Motivation

### 2.1 Why Replace Java Serialization

The `@AtomicSerial` protocol (STD-001) already separates *validation* from
*construction*: a class declares its serial shape via `SerialForm[] serialForm()`
and validates field values via a `check(GetArg)` method whose first action runs
before any field is assigned. Crucially, `@AtomicSerial` defines validation
*contracts*, not a wire encoding — the encoding is pluggable, exactly as JERI's
transport is pluggable.

Java Object Serialization was the first encoding implemented beneath `@AtomicSerial`, and
it carries inherent problems that no validation discipline fully removes:

- **Multiple object-creation pathways.** The stream grammar instantiates objects
  through several distinct paths. Each requires independent guarding; the
  `readProxyDesc()` / `SerialObjectPermission` gap (DirtyChai §13, since closed) is a
  direct consequence — a guard correct for `readOrdinaryObject()` left
  `TC_PROXYCLASSDESC` unguarded. A schema-defined format has one decode path and no
  hidden instantiation side channels.
- **Java-specific grammar.** The stream format is defined in terms of Java class
  descriptors, making a faithful non-JVM decoder impractical to build and audit.
- **Opaque structure.** The wire bytes are not self-describing against a published
  schema, so a receiver cannot statically bound what a stream may contain before
  decoding it.
- **In-stream codebase annotations (deprecated for removal).** Java serialization
  embeds URL codebase annotations in the stream to enable the receiver to load class
  definitions from remote sources. As documented in Warres (2006) [SMLI TR-2006-149],
  this mechanism produces type conflicts, codebase annotation loss, codebase
  annotation mixing, stale-content failures, and complex configuration requirements.
  JGDMS replaces this mechanism entirely (§8); codebase annotations **do not appear**
  in the ATOMIC DER wire format. `AtomicMarshalOutputStream` already defaults to
  `writeCodebaseAnnotations=false`, making the existing Java-serialization stream
  effectively annotation-free in JGDMS deployments today. The ATOMIC DER format
  formalises this as a permanent property of the encoding.

DER with a published ASN.1 schema inverts all four of the above: one decode path, a
language-neutral grammar with mature tooling in every serious language, a
self-describing tag-length-value structure that can be bounded before allocation, and
no in-stream annotation channel.

A further, subtler consequence follows for collection-valued fields. Because Java
serialization encodes an object's concrete implementation and internal layout, two
collections that are `.equals` in object form — a `HashSet` and a `TreeSet` of the same
elements, or two `HashSet`s built differently — serialize to *different* bytes; its
serial-equality reflects implementation identity, not value equality. The DER encoding
fixes a collection field's element order from the declared type's own `equals` contract
(a canonical order where `equals` is order-independent, the preserved order where it is
not — §3.8 "Encounter order and serialized equality"), so serialized byte-equality tracks
*value* equality. That is what lets DER bytes serve as a value-equality proxy for Jini
Entry byte-matching (EntryRep-v2 amendment §A.4; sidecar Appendix D §D.1), the content-address digests (§7.8), and signature stability
— none of which Java serialization can support on a `Set`/`Map` field.

### 2.2 Relationship to the Cross-Runtime Goal

STD-003 establishes that JGDMS's security properties (multi-principal authorization,
ACC propagation, content-addressed identity) are *protocol* concepts whose current
*implementation* happens to assume a Java deserializer on the receiving end. This
standard removes that assumption. Once a non-JVM participant can decode the wire
types defined here, the path to first-class JERI participation for non-JVM runtimes
(e.g. AI inference services) reduces to a conventional protocol-implementation task:
a DER codec against this schema, plus the TLS/SPIFFE handshake, plus the framing
defined in §6–§8.

### 2.3 Data Independence from Code

In Java serialisation, an object's class is inseparable from its serialised form. A
serialised byte stream without its originating class is completely opaque — no field
name, no field value, no structure is recoverable. The class is the key. If the class
is unavailable — because the JAR is no longer served, the codebase URL has gone
stale, or the service has been decommissioned — the data is permanently unrecoverable.

The DER encoding specified here, combined with the `@AtomicSerial` schema
(`serialForm()`) embedded in `MarshalledInstance`, severs this dependency. **The
schema is the key, not the class.** Given the DER bytes and the schema:

- Every field name is known
- Every field value is decodable by type
- The complete data content is accessible to any DER-capable decoder in any language
- No class loading is required; no JVM is required

The class — the codebase — is needed only for *behaviour*: typed construction,
invariant enforcement, method invocation, and business logic. For data access,
inspection, migration, archival, forensic analysis, and cross-language
interoperability, the schema alone is sufficient.

This property has significant consequences for distributed systems that evolve over
years:

- **Data outlives code.** Service implementations are replaced; old proxies become
  unavailable; JARs disappear. The data they produced — service items, event
  payloads, persisted state — remains fully legible as long as the schema is
  available.
- **Migration without code.** A migration utility can transform stored records to a
  new format using only the schema and a DER decoder, without loading the original
  class.
- **Forensic auditability.** Audit logs, event histories, and service item snapshots
  can be read years later without requiring the class that produced them.
- **Polyglot access.** A non-JVM tool can read, filter, and process JGDMS data
  objects without any Java infrastructure.

The schema embedded in `MarshalledInstance` (§7.8) is the mechanism that guarantees
this property. It must be present unconditionally — not optional, not a fallback
path. Without the embedded schema, the data independence guarantee is lost.

---

## 3. Design Principles

1. **Schema is the contract.** Every wire type has a published ASN.1 module. The
   schema, not an implementation, is authoritative. A participant conforms to the
   schema, not to the JVM implementation's behaviour.

2. **DER, not BER.** Distinguished Encoding Rules (canonical, one encoding per value)
   are mandatory. This matters for security: any field whose octets are
   signature-covered (e.g. `RegistryVerdict`, `JarAnalysisReport`, `SignedVerdict`)
   must have a single canonical byte form so signatures verify deterministically
   across implementations. BER's encoding flexibility would break signature
   determinism.

3. **Validation is unchanged and format-independent.** `check(GetArg)` runs on
   decoded field values regardless of source encoding. The `GetArg` abstraction
   (STD-001) is the decode target; this standard defines how DER octets populate a
   `GetArg`, not what `check()` does with it.

4. **Explicit over implicit.** Anything Java serialization carried implicitly —
   codebase annotation, class identity, type discriminators — becomes an explicit,
   schema-defined field. This is a security improvement (nothing is woven into the
   stream mechanics) but must be designed in deliberately (§7).

5. **Bounded before allocation.** Every variable-length field has a schema-declared
   or profile-declared maximum (`SIZE` constraint). A decoder rejects an
   over-length field before allocating for it, mirroring the DOS defences already
   present in `DigestCodeSource` (MAX_STREAM_BYTES, etc.) and the `0x02` Subject
   block caps (16 Subjects × 64 principals).

6. **Fail-secure decode.** A decode failure, schema violation, unknown enumerant in
   a closed enumeration, or constraint breach results in rejection (no object
   constructed), never in a permissive fallback.

### 3.7 Acyclic Object Graph Requirement

The object graph is **acyclic**. This is not merely an encoding consequence of DER
(which has no native back-reference mechanism) — it is a documented security
contract already enforced by `AtomicMarshalInputStream`, whose class documentation
lists "Object graphs with circular references" under *De-serialization Not
supported*, alongside `readObject` and zero-arg-superclass construction.

The acyclic constraint is the precondition for validation-before-construction.
Circular references force a serialization format to carry a handle/back-reference
table and to support *deferred* construction — an object must exist, at least
partially, before its fields are populated, so that a later field can reference back
to it. That deferred-construction requirement is fundamentally incompatible with
running `check(GetArg)` before field assignment: you cannot validate an object before
construction if the graph requires the object to already exist so something else can
point at it.

Three layers are therefore in agreement by construction: the `@AtomicSerial`
validation contract cannot tolerate a cycle, the existing `AtomicMarshal*`
wire subset does not produce one, and DER cannot express one. The format carries
**no handle table and no object-reference mechanism** anywhere.

This eliminates two of the three classic deserialization vulnerability classes at
the format level — reference theft from a partially-constructed object, and
cyclic-reference denial of service — because neither is representable. The acyclic
property is a **security requirement**, not an encoding convenience: no future schema
revision may introduce a reference type or any construct that permits a cycle.

The first of two permitted exceptions is the frame-level codebase-identity table (§8), which
is a flat dictionary decoded and validated *in its entirety* before any object body
may index into it. Its indices resolve only into already-completed, immutable entries
— never into the object graph under construction — so it does not reintroduce
deferred construction or cycles. If that strict ordering cannot be guaranteed, the
table is abandoned in favour of repeating the records (§8).

**[First exception WITHDRAWN — §8.3 stays absolute, RL-JGDMS-0192, 2026-11-21.]** No
codebase annotation, codebase table or URL dictionary exists at any level (§8.3), so there
is nothing for this exception to admit. The paragraph above is kept only because the second
exception below argues against its condition; the second exception is still pending the
STD-006 owner's acceptance (freeze decision 1, still open; §10, item 27).

**Second permitted exception (proposed for STD-011 v0.2; pending the STD-006 owner's
acceptance): the STD-011 binding list.** An STD-011 expression (DETERMINISTIC CEL) is a
sequence of finite trees, the bindings and a main body, and a `REF` leaf in one tree
carries the index of an earlier tree. It does not meet the condition above, and does not
claim to: the codebase table is validated in its entirety before use, whereas the binding
list is validated prefix by prefix, each `REF` index checked when it is decoded. It meets a
distinct condition, argued on its own: its indices resolve only into already-completed,
immutable expression trees, **backward only** (a `REF` in tree `k` names a tree `j < k`),
and each `REF` index is checked when it is decoded, before the next node. That is sufficient for what
this section protects. The reference graph cannot contain a cycle, because every index
points strictly backward; every index resolves to a completed, immutable value; and nothing
refers to an object under construction. It is not a reference type in the data model.
**This is NOT a precedent for a general reference type**: the requirement above, that no
future schema revision may introduce a reference type or any construct that permits a
cycle, stands unchanged for every other construct. STD-011 §3.2(i) cites this exception.
*(v0.2: STD-011 let delta B.2, R19)*

### 3.8 Values and Bounds, Never Behaviour

The wire format carries **values and bounds**. It does **not** carry behavioural
contracts. Uniqueness, mutability, and null-handling are imposed by the constructed
object *after* validation, never asserted by the encoding. **Ordering and sortedness
are the exception** — where the declared type guarantees a deterministic iteration
order, that order *is* asserted by the encoding (preserved on the wire); where the
type does not, ordering is canonicalised on the wire, never left to the receiver. This
is governed by the "Encounter order and serialized equality" subsection below.
Anything else that appears to require a behavioural contract on the wire is a signal
that the contract actually belongs in `check(GetArg)` or the constructor.

This is what allows the substituted collection carriers
(`MapSerializer`/`SetSerializer`/`ListSerializer`) to collapse into a native DER
`SEQUENCE OF` with a `SIZE` bound (§7.6): the carrier's two jobs — bounding (DOS
defence) and immutability — are subsumed by the schema `SIZE` constraint and DER's
inherently read-only decoded structure. A `SortedSet` field and a `HashSet` field
both encode as `SEQUENCE OF Element`; the receiving object imposes uniqueness during
construction, but their **element order** on the wire is fixed by the encoder, not the
receiver — preserved for the deterministic-order type, canonicalised for the other, per
the "Encounter order and serialized equality" subsection below.

**Intrinsic-order carve-out.** Where order is *intrinsic to a value* — arrays, linked
lists, principal chains, certificate paths, any sequence whose indices are
semantically distinct — that order **is** part of the value and is preserved on the
wire and significant. DER `SEQUENCE OF` preserves element order by specification, so
the encoding mechanism is the same as for a behavioural collection; the difference is
that the receiving `check()`/constructor *relies on* the order rather than
*overwriting* it. A SPIFFE principal chain (leaf-first) or an X.509 certificate path
must not be reordered by an encoder, deduplicated, or canonicalised away by a decoder.
An implementer who treats such a sequence as an unordered set and reorders it (for
example, by sorting for canonicalisation) corrupts the value and breaks chain
validation.

**Encounter order and serialized equality.** Whether an encoder preserves or
canonicalises a collection's element order is determined by whether the **declared
type guarantees a deterministic iteration order**. An encoder preserves the iterator's
order only where the type guarantees it is deterministic; where the type's iteration
order is unspecified, hash-derived, or (for insertion-history collections)
concurrency-dependent, the encoder canonicalises instead. (A developer deciding how a
given collection field's order will be treated should consult the developer guidance in
the collection-ordering memo, `docs/der-collection-ordering-research.md` §1c: the
underlying discriminator is whether element order is part of the collection's value —
`List`/array order is the value and is always preserved; `Set`/`Map` order is not, so
it is preserved only for the deterministic-order types and otherwise canonicalised.)

- **PRESERVE (deterministic iteration order).** The backbone is the JDK 21
  sequenced-collection interfaces (`java.util.SequencedCollection`/`SequencedSet`/
  `SequencedMap`): `List` (`ArrayList`, `LinkedList`, `Vector`, `CopyOnWriteArrayList`),
  `Deque` (`ArrayDeque`), `LinkedHashSet`, `LinkedHashMap`, and — because `SortedSet`
  extends `SequencedSet` and `SortedMap` extends `SequencedMap` — `SortedSet`/`TreeSet`
  and `SortedMap`/`TreeMap`. It also covers `EnumSet`/`EnumMap` (deterministic natural
  ordinal order), the concurrent **sorted** collections `ConcurrentSkipListSet`/
  `ConcurrentSkipListMap` (comparator-derived, so deterministic despite concurrency),
  and `CopyOnWriteArrayList` (a `List` — order **is** its value). Arrays — including
  `byte[]`, whose order **is** the value — are always preserved, as are the intrinsic
  sequences named in the carve-out above.
- **CANONICALISE (iteration order non-deterministic or unspecified).** `HashSet`,
  `HashMap`, and `ConcurrentHashMap` (hash-bucket order — the iterator disclaims any
  order); the concurrent insertion/FIFO-history collections — `CopyOnWriteArraySet` (an
  insertion-history **set** whose insertion order is race-dependent under concurrency,
  hence not deterministic — this differs from `LinkedHashSet`, which is non-concurrent and
  whose insertion order therefore *is* deterministic), `ConcurrentLinkedQueue`,
  `ConcurrentLinkedDeque`, `ArrayBlockingQueue`, `LinkedBlockingQueue`,
  `LinkedBlockingDeque`, `LinkedTransferQueue`, `DelayQueue` (whose iterator does not
  return delay order), and `SynchronousQueue` (which holds no elements — trivially an empty
  collection); and `PriorityQueue`/`PriorityBlockingQueue` (the iterator explicitly
  disclaims order — heap-array layout, not priority order — and the natural priority order
  is a function of elements plus comparator, rebuilt at the receiver). The `Deque` family
  splits exactly on the concurrency line: the non-concurrent `ArrayDeque` preserves, the
  concurrent `ConcurrentLinkedDeque` canonicalises.

The canonical (octet-sort) rule for the canonicalise side is the X.690 §11.6 SET OF
order (each element encoded to canonical DER, the element encodings sorted as octet
strings); its full mechanics are recorded in the collection-ordering memo
(`docs/der-collection-ordering-research.md`). An encoder MUST NOT derive collection
order from any `hashCode`/`identityHashCode` or hash-bucket iteration order (that order
is per-run, machine-dependent, and reproducible nowhere).

**Wire tag and decoder obligations (NORMATIVE).** The two disciplines are distinguished
on the wire by their ASN.1 container, not only by the schema token:

- A **canonicalise** collection (`set:`, `bag:`, `map:`) is a **`SET OF`** — universal
  tag **`0x31`** — whose elements (or, for `map:`, whose per-entry `SEQUENCE`s) are in
  X.690 §11.6 ascending octet order. A `map:` is `SET OF SEQUENCE { key, value }`: the
  outer container is `SET OF` (`0x31`) and each entry is a `SEQUENCE` (**`0x30`**); the
  entries are octet-ordered by the **encoded key** only (keys are unique values, so the
  key order is a total order; value octets never participate — see §7.6).
- A **preserve** collection (`orderedset:`, `list:`, `orderedmap:`) is a **`SEQUENCE OF`**
  — universal tag **`0x30`** — carrying the iterator's order verbatim. An `orderedmap:`
  is `SEQUENCE OF SEQUENCE { key, value }` (both containers `0x30`).

A conformant DER decoder **MUST reject** (fail-secure, principle 6): (a) a canonicalise
collection whose elements — or whose `map:` entries, by encoded key — are **not in
strictly ascending §11.6 order** (an unsorted `SET OF` is not valid DER, X.690 §10.1 /
§11.6); (b) a **wrong container tag** for the declared token (a `SEQUENCE OF` `0x30`
where the token requires a `SET OF` `0x31`, or vice versa); (c) a **duplicate** element
encoding in a `set:`/`orderedset:` field, or a duplicate key encoding in a
`map:`/`orderedmap:` field (a `bag:` multiset retains duplicates). This rejection is
mandatory for **every** conformant decoder, JVM and non-JVM alike.

A consequence is deliberate and must be understood, and it is scoped precisely: for a
preserved type, element order is part of the serialized identity, so serialized
byte-equality is order-sensitive. This produces a byte-vs-`equals` **tension only for
`LinkedHashSet` and `LinkedHashMap`.** These inherit the order-independent `Set`/`Map`
`equals` (which ignores iteration order) yet carry an insertion order that is
non-rederivable history, so their serialized byte-equality is **stricter** than their
in-memory `equals` — two instances that are `equals` but were built in different
insertion orders serialise to different octets and will not compare byte-equal (and
will not match under Entry byte-matching (EntryRep-v2 amendment §A.4; sidecar Appendix D §D.1)). This is the correct behaviour for a
type whose insertion order is significant; a field that instead wants order-independent
equality on the wire must be declared as a plain (non-sequenced, canonicalised)
`Set`/`Map`, whose canonical form makes serialized byte-equality coincide with
`equals`. Choose the collection type accordingly.

The other preserved types have **no such tension** — equal instances always serialise
identically:

- **Element-derived order** — `SortedSet`/`TreeSet`, `SortedMap`/`TreeMap`,
  `ConcurrentSkipListSet`/`ConcurrentSkipListMap`, `EnumSet`/`EnumMap`: the encounter
  order is a function of the elements (plus comparator / ordinal), so two `equals`
  instances have the same order and serialise to the same octets.
- **Positional / order-is-the-value** — `List` (whose own `equals` is already
  order-sensitive) and arrays: two `equals` instances are, by definition, in the same
  order and serialise identically.

The rule, stated for conformance: *order is preserved and significant where the
declared type guarantees a deterministic iteration order (the sequenced backbone plus
`EnumSet`/`EnumMap` and the concurrent sorted collections, arrays, and the intrinsic
sequences above); a type whose iteration order is non-deterministic or unspecified — a
plain `HashSet`/`HashMap`/`ConcurrentHashMap`, the concurrent `CopyOnWriteArraySet`, or
a `PriorityQueue`/`PriorityBlockingQueue` — is octet-sorted into a canonical order; all
other behaviour — uniqueness, mutability, null-policy — belongs
in the constructor.* Order-significant fields are annotated as such in their ASN.1
module (§7).

**Opaque-octet carve-out.** Where a field value is an externally-produced DER
structure — an X.509 `Certificate`, an X.501 `Name` (`X500Principal`), the output of
`java.security.Signature` — the value is carried as **opaque octets, preserved
byte-for-byte** (an `OCTET STRING` holding exactly the source's `getEncoded()` bytes),
and is **never parsed, re-encoded, sorted, or re-canonicalised** by this format. Such
structures are produced and validated by an external authority (a CA, the JDK
certificate factory, a signing key), and their bytes are frequently *not* strict DER —
BER-permissive length forms and legacy `TeletexString` attribute values are common in
the wild. Because these values typically sit under a signature or digest, any
re-encoding pass would change their bytes and break the very signature that
authenticates them. The acceptability of the *inner* bytes is the external authority's
contract (PKIX path validation, the signature check), never this codec's; this codec's
only obligations are the outer TLV framing and the schema `SIZE` bound. An implementer
who re-encodes an embedded certificate or `Name` — even to "normalise" it — corrupts a
signed value. This carve-out is referenced normatively by §7.3, §7.4.1, §7.6, and
§7.7.7.

---

### 3.9 Private Namespace Invariant

Each `@AtomicSerial` class owns a single, private, opaque SEQUENCE on the wire.
That SEQUENCE is exclusively accessible to the `(GetArg)` constructor of the class
that declared it. No other class in the hierarchy — neither a parent nor a child —
can read or write the fields of another class's SEQUENCE through `GetArg`.

Field names are scoped to the declaring class's namespace. A field named `"x"` in
class `Beta` and a field named `"x"` in class `Alpha` are entirely independent: they
occupy separate SEQUENCEs, carry no implied relationship, and require no coordination
between the developers of `Alpha` and `Beta`. One developer may be entirely unaware
of the other's existence.

Field placement within a namespace is permanent. Once a field appears in a class's
`serialForm()`, it occupies that position in that class's SEQUENCE indefinitely. No
refactoring of the Java class hierarchy can relocate a field to a different namespace.
Moving field ownership between classes requires a versioned, breaking wire change.

**Decoding model — `GetArg` as a complete field store.**

The decoder reads the SEQUENCE according to the schema and populates `GetArg`
completely before the `(GetArg)` constructor is called. `GetArg` holds all decoded
field values for the duration of the construction chain. The constructor then
selects the fields it needs via `arg.get(name, defaultValue)`. Fields decoded and
stored in `GetArg` but never requested by any constructor in the hierarchy remain
in memory until `GetArg` goes out of scope at the end of construction, at which
point they become eligible for garbage collection. The construction chain is the
lifetime boundary for all decoded field values.

`arg.get()` is therefore a selection operation over an already-populated store, not
a decoding trigger. The decoding is complete before construction begins.

**`OPTIONAL` in ASN.1 schema is not required for this model.** Optionality is
handled uniformly and completely by the `GetArg` layer. The ASN.1 schema for a
class's SEQUENCE describes only structure — field names, types, and order. It carries
no `OPTIONAL` or `DEFAULT` annotations. Those are constructor concerns, expressed in
the `arg.get(name, defaultValue)` calls and invariant checking, not wire concerns.

**Three decoding cases.**

In all three cases, *"the schema"* refers to the `MarshalledInstance` embedded
schema — the at-marshal-time `AtomicSerialSchemaRecord` chain. This is the schema
that was used to encode the data and is permanently correct for it. The code's
current `serialForm()` may differ from this schema if schema and code have evolved
independently. The `GetArg` layer absorbs this divergence in all cases.

**(a) Schema matches code exactly — primary case.**
The `MarshalledInstance` schema digest matches the digest computed from the local
`serialForm()`. The code's `serialForm()` and the at-marshal-time schema are
identical. Every byte in the SEQUENCE corresponds to a field in the schema. All
fields are decoded and stored in `GetArg`. The constructor requests the fields it
needs; unrequested fields are stored and released to GC after construction.
No bytes are discarded, no fields are absent.

**(b) Schema has more fields than code knows about.**
The `MarshalledInstance` schema was encoded with a newer version than the code's
current `serialForm()`. The schema has fields the code does not request. Those
fields are decoded and stored in `GetArg` but the code never calls `arg.get()` for
them. They are released to GC after construction. No data is lost; no error occurs.
This is the backward-compatibility path: new data, old code.

**(c) Code knows about more fields than the schema has.**
The code's current `serialForm()` has fields that were not present when the
`MarshalledInstance` was encoded — because the schema was added to after this
data was created, or because this class did not exist when the data was written.
Those fields are absent from the `MarshalledInstance` schema and therefore absent
from `GetArg`. `arg.get(name, defaultValue)` returns the declared default. The
constructor applies invariant checking. This is the forward-compatibility path:
old data, new code.

Cases (b) and (c) are the expected operational modes when schema and code evolve
independently. Case (a) is the fast path. In all cases, `@AtomicSerial`'s `GetArg`
layer is the compatibility mechanism that makes independent evolution safe.

*No coordination between developers of different classes in the hierarchy is required
for independent evolution of their respective namespaces.*

---

### 3.10 `@AtomicSerial` Hierarchy Wire Visibility

Only classes that implement `@AtomicSerial`, and the `@SerialEntry` entry classes
described at the end of this section, contribute SEQUENCE types to the wire.
Any other class is **invisible** to the wire format.
Two cases follow directly for `@AtomicSerial` hierarchies:

**Non-`@AtomicSerial` subclass (`Bar extends Foo`, only `Foo` is `@AtomicSerial`).**
`Bar`'s state is dropped on serialisation. The wire carries only `Foo`'s SEQUENCE.
Deserialisation produces a `Foo` instance — not a `Bar`. `Bar` does not exist in the
deserialised form. There is no partial reconstruction, no missing fields, and no
default initialisation of `Bar`-specific state. `Bar` opted out of the wire contract.

**Non-`@AtomicSerial` superclass (`Beta extends Alpha`, only `Beta` is `@AtomicSerial`).**
`Beta` is responsible for constructing `Alpha`. `Beta`'s `serialForm()` includes
whatever of `Alpha`'s state must survive serialisation, in `Beta`'s own namespace.
`Beta`'s `(GetArg)` constructor extracts those values and passes them as ordinary
constructor arguments to `super(...)`. `Alpha` has no `(GetArg)` constructor and
receives no `GetArg` directly. `Alpha`'s state lives in `Beta`'s SEQUENCE, under
`Beta`'s field names, which `Alpha` cannot see and need not know about.

The consequence of §3.9 and §3.10 together: the set of SEQUENCE types on the wire
corresponds exactly to the set of `@AtomicSerial` classes in the hierarchy, one
SEQUENCE per class, each private to its class, each evolved independently.

**`@SerialEntry` entry classes.** A `net.jini.core.entry.Entry` class annotated
`@SerialEntry`, and not itself `@AtomicSerial`, contributes one SEQUENCE built
from its `entryForm()`, in the same record and with the same schema chain as an
`@AtomicSerial` class. The rule that drops a subclass does **not** apply to a
hierarchy whose nearest annotated class is such a class, or is a class carrying
both annotations below which the runtime class is unannotated: the entry travels
whole or is refused (JGDMS-STD-005 RULE-2 lists the conditions). An
`@AtomicSerial` class that extends a `@SerialEntry` class keeps the
`@AtomicSerial` form, and only its `@AtomicSerial` classes contribute.

A decoder of an entry record MUST check the `DeSerializationPermission` before
running any code of the named classes, and MUST compare each sent field's wire
type with the one the local `entryForm()` gives before it decodes that field. It
refuses a wire name carried twice, a declared field carried in the SEQUENCE of a
class that does not declare it, a record naming a class outside the local
hierarchy or out of hierarchy order, a SEQUENCE with no record, and octets after
the outer SEQUENCE.

A space-entry field value never holds such a record, at any depth, and is never
an array of a `@SerialEntry` class; the encoder and the decoder both refuse these.
An `@AtomicSerial` class that implements `Entry` is an ordinary field value.

---

### 3.11 Data Independence from Code

*See §2.3 for motivation.*

A DER-encoded `@AtomicSerial` object together with its `AtomicSerialSchemaRecord`
constitutes a self-describing data record. All field names, field types, and field
values are recoverable from these two artefacts alone. The originating Java class is
not required.

**`@AtomicSerial` as the compatibility layer between schema and code.**
Schema and code are independently evolvable artefacts. A service may update its
JAR (fix bugs, add methods) without changing its schema. A schema may gain new
fields without requiring clients to update their code. At any point in time, the
schema embedded in a `MarshalledInstance` and the schema implied by a receiver's
current `serialForm()` may differ. `@AtomicSerial`'s `GetArg` layer is the
compatibility bridge that absorbs this divergence at runtime:

- Code requests fields it knows about via `arg.get(name, default)`
- Data supplies the fields that were present at encoding time
- Missing fields return defaults; extra fields are stored but not accessed
- Neither side needs to know the other's schema version

The `MarshalledInstance` embedded schema is always the authoritative schema for
decoding the data it accompanies. A receiver's current `serialForm()` describes
what its code can process. `GetArg` bridges the difference between the two,
silently and correctly, in both directions. Code that processes `@AtomicSerial`
objects — including LLVM-compiled artifacts (STD-007 §3.6) — does not need to be
recompiled or reconfigured when schemas evolve.

**Normative statement:** Any implementation conforming to this standard MUST be able
to decode a DER-encoded `@AtomicSerial` object into a named field map given only the
DER bytes and the corresponding `AtomicSerialSchemaRecord` chain, without loading
any class from the originating codebase. This capability is required for conformance;
it is not an optional feature.

The named field map produced by this decoding corresponds exactly to the state that
the `GetArg` layer would hold during construction: all field names present in the
schema, each bound to its decoded value or to the declared default if absent. This
map is the data. The class is needed only to transform that map into typed behaviour.

**Schema permanence and data longevity.** Because field placement within a namespace
is permanent (§3.9), the schema for any serialised object is stable for the lifetime
of that object. A schema registered at the time of creation (§12) will correctly
decode the object indefinitely, regardless of subsequent evolution of the class.
Data that was correct when written remains correct when read, provided the schema
is available.

**The schema is the universal key.** The `MarshalledInstance` (§7.8) MUST embed
the schema unconditionally. The schema registry (§12) MUST be append-only. Together
these two requirements ensure that the schema is always available and that data
independence is never compromised by the evolution or retirement of code.

---

### 3.12 Wire Type Model (NORMATIVE)

STD-006's wire type system is a **closed subset**, closed under recursive
composition — a type algebra over three base categories plus a self-describing
`Any` form. This section is the normative statement of that algebra; §7.6 (the six
collection productions) and §4.5 (the `Any` tag registry, tag-encoding discipline)
are its concrete ASN.1 realisation.

```
WireType  ::=  Scalar
            |  AtomicSerialObject          -- a schema-digest-identified @AtomicSerial record
            |  Collection(WireType…)       -- set/bag/orderedset/list/map/orderedmap over WireType(s)
            |  Any                          -- the self-describing CHOICE over the three above

Scalar             ::= boolean | byte | short | int | long | float | double | char
                     | java.lang.String | byte[]              -- the built scalar set
AtomicSerialObject ::= "@AtomicSerial"                        -- concrete class travels via the embedded schema chain (§3.9-§3.11)
Collection(E)      ::= "set:"E | "bag:"E | "orderedset:"E | "list:"E
Collection(K,V)    ::= "map:{"K"}{"V"}" | "orderedmap:{"K"}{"V"}"
Any                ::= [n] IMPLICIT/EXPLICIT CHOICE over Scalar | AtomicSerialObject | Collection
```

**Closure.** The set is closed under `Collection`: `Set<Map<String,List<Foo>>>` is a
legal `WireType` because each nesting level is again one of the categories.
Recursion bottoms out at a scalar, an `@AtomicSerial` object, or `Any`.

**Element-derivation rule (declaration-based, no annotation).** For a collection
field, the element wire-type is derived from the field's **declared generic type**
(the `ParameterizedType` the JDK retains in the class file's generic `Signature`
attribute, JVMS §4.7.9 — recovered via `Field.getGenericType()`), applied
recursively; for a map, the key and value types are recovered and resolved
independently. This is the same discriminator discipline as §3.8's ordering
rule (which keys on the declared collection *class*): the developer's existing
declaration is the sole signal, and **no annotation is read or required.** A
declared element type that is unresolvable at the declaration site — a raw
collection, an unbounded or lower-bounded wildcard, an `Object` element, or a type
variable in a generic `@AtomicSerial` class — resolves to `Any` (below); a bounded
wildcard `? extends B` resolves to `rule(B)`, the upper bound, and remains fully
typed (not `Any`). The rule is total: every field resolves either to a concrete
closed-subset wire-type or to `Any`; `Any` is a rule-selected fallback, never a
developer choice and never the default for a resolvable type.

**The exclusion boundary.** The model deliberately excludes, and a conformant
schema/encoder MUST NOT admit:

1. **Raw arbitrary `Object` graphs.** A field typed `Object` (or a collection whose
   element type is `Object`) has no closed-subset structural type and is not
   silently promoted to "carry anything." It is admissible *only* through the `Any`
   form, and even then only as one of {scalar, `@AtomicSerial` object, collection}
   — never an arbitrary graph. (An interface/abstract-typed field is not a raw
   `Object`: it is a polymorphic `@AtomicSerial` slot whose concrete class
   self-identifies via the schema digest, already covered by the
   `AtomicSerialObject` category. **Enum exception:** a Java `enum` that
   implements a marshalled interface — e.g. `AtomicInputValidation implements
   InvocationConstraint` — cannot be `@AtomicSerial` (and migrating it to a class
   is a binary break), yet is a legitimate closed, inert, canonical value. In a
   polymorphic slot such a value carries a per-VALUE `[7]` CTX_ENUM discriminator
   [`UTF8String(declaringClassName) ++ UTF8String(constantName)`, name-canonical,
   the same wire form as the object-stream bare-enum `[7]`], distinguishing an
   "enum leaf" from an `@AtomicSerial` hierarchy leaf. This is a per-value wire
   fact, **not** a schema-token/schemaDigest change; decode resolves via the
   endpoint loader and gates the enum class by declared-type assignability. See
   STD-008 §17.1.1.)
2. **Arbitrary `Serializable`.** "Any object with a class descriptor" is exactly
   what this standard refuses: it serialises the implementation, defeats
   cross-language consumption and value-equality, and is a gadget surface. Only
   the `@AtomicSerial` closed record form is admitted.
3. **Cycles.** The model is a finite tree (DAG-free by construction): no
   back-references, no object identity on the wire (§3.7). The type model is the
   structural counterpart of that acyclicity requirement.

These three exclusions are what make cross-language production/consumption,
byte-level value-equality, and DER canonicity simultaneously achievable;
admitting any one back would forfeit at least one of the other two.

**The `Any` CHOICE.** Every position whose wire type is `any` holds an `AnyValue`:
either the DER `NULL`, or an `AnyElement`. `AnyElement` is a context-tagged `CHOICE`
over the closed-subset categories — one context tag per category, no `ENUMERATED`
discriminator and no `tag`+`body` `SEQUENCE` wrapper. That `CHOICE`'s context tag **is**
the category discriminator, carried in place on the element's own encoding:

```asn1
AnyValue ::= CHOICE {
    nullValue  NULL,
    element    AnyElement
}

AnyElement ::= CHOICE {
    scalarBoolean        [0]  IMPLICIT BOOLEAN,
    scalarByte           [1]  IMPLICIT INTEGER,
    scalarShort          [2]  IMPLICIT INTEGER,
    scalarInt            [3]  IMPLICIT INTEGER,
    scalarLong           [4]  IMPLICIT INTEGER,
    scalarFloat          [5]  IMPLICIT OCTET STRING,   -- IEEE-754 32-bit, strict-canonical (§7.6, §7.6.2.1)
    scalarDouble         [6]  IMPLICIT OCTET STRING,   -- IEEE-754 64-bit, strict-canonical
    scalarChar           [7]  IMPLICIT INTEGER,         -- Unicode codepoint (BMP non-surrogate)
    scalarString         [8]  IMPLICIT UTF8String,
    scalarBytes          [9]  IMPLICIT OCTET STRING,    -- a byte[] element
    -- gap [10..19] RESERVED for future scalar categories
    atomicSerialObject   [20] EXPLICIT AtomicSerialRecord,  -- schema digest travels in the embedded chain; EXPLICIT preserves the record's own tag
    -- gap [21..29] RESERVED
    canonicalCollection  [30] EXPLICIT CanonicalCollection, -- SET OF 0x31 (set:/bag:/map:); outer tag preserved under EXPLICIT
    orderedCollection    [31] EXPLICIT OrderedCollection    -- SEQUENCE OF 0x30 (orderedset:/list:/orderedmap:); outer tag preserved
}
```

- **Scalars `[0]`-`[9]` are `IMPLICIT`**: a cross-language reader determines the
  primitive category from the context tag alone, and the value bytes past the tag
  are the scalar's ordinary canonical DER — no wrapper.
- **`atomicSerialObject [20]` is `EXPLICIT`, not `IMPLICIT`.** The inner
  `AtomicSerialRecord`'s own tag (a `SEQUENCE` for a record, with or without
  serial fields, the `[8]` tag of a proxy record, or the `[7]` tag of an enum
  leaf; never DER `NULL`) is itself load-bearing: a decoder recognises the record's
  shape from that tag before it ever reads the schema digest. `IMPLICIT` would overwrite that
  tag in place; X.680 §31.2.7 forbids `IMPLICIT`-tagging a `CHOICE`/`ANY`
  alternative whose own outer tag carries meaning (§4.6 states the same rule for
  this standard's tagging mode generally). `EXPLICIT` wraps the tag instead, so
  the inner record's tag survives underneath it.
- **A null `Any` value has one form, the bare DER `NULL` (`05 00`) (NORMATIVE).** This
  holds at every position whose wire type is `any`: a field, a collection element, a map key
  and a map value, including those of a collection held under `[30]` or `[31]`. The `NULL`
  is the `nullValue` alternative of `AnyValue`: it is not an alternative of `AnyElement` and
  carries no context tag. The outer type is legal and changes no octets. It is an untagged
  `CHOICE` with the untagged `CHOICE` `AnyElement` as one alternative, which X.680 allows
  when all the tags are distinct (its distinct-tag rule for `CHOICE`): `NULL` has a universal
  tag, every alternative of `AnyElement` a context tag, and an untagged `CHOICE` adds no
  octets of its own. As a `set:` or `bag:` element, or a `map:` key, the `NULL` is ordered by
  its octets like any other, so among `any` encodings it comes first (`05` is below every
  context tag). It need not come first in a typed collection: `BOOLEAN` (`01`), `INTEGER`
  (`02`) and `OCTET STRING` (`04`) encodings sort before it. An encoder MUST NOT write
  `NULL` directly inside a context tag: not inside `[20]` (`B4 02 05 00`), and not inside `[30]` or `[31]`
  (`BE 02 05 00`, `BF 1F 02 05 00`), whose inner value is always the `SET OF` or
  `SEQUENCE OF`. A decoder MUST reject those forms wherever it decodes the value. It need not
  inspect a value it never decodes, such as a field the receiving class does not read, but a
  decoder that validates a whole stream before it builds anything from it (whole-stream
  admission) MUST reject those forms in every field, read or not. Reason: the duplicate rule
  of §3.8 compares encodings, so a second form would let a set hold null twice and a map hold
  two null keys. The rule is about the value on the wire; what a record resolves to is the
  receiving class's business. A record with no serial fields is a `SEQUENCE`, not `NULL`. A
  position of any other wire type keeps its own meaning of `NULL`: in a position typed
  `@AtomicSerial` (field, array element, collection element, map key or value) it is a null value
  (STD-008 §16, §17.2), and in a collection-typed position it is a null collection.
- **`canonicalCollection [30]`/`orderedCollection [31]` are `EXPLICIT`** for the
  identical reason: the inner `SET OF` (`0x31`)/`SEQUENCE OF` (`0x30`) outer tag
  is the §3.8/§7.6 preserve-vs-canonicalise discriminator and MUST survive.
  `IMPLICIT` would destroy that discriminator the same way it would the
  `atomicSerialObject` record's tag.

**Value-equality is preserved (no wrapper leak).** Under an `[n] IMPLICIT` scalar
tag, the value's bytes past the leading tag octet are unchanged from how the value
would encode with a declared type; under the `atomicSerialObject`/collection
`EXPLICIT` arms, the inner record/collection encoding is byte-identical to the
declared-element form, wrapped rather than overwritten. A value that appears both
in a declared-element collection and in an `Any` collection therefore has the same
post-tag bytes. See §4.2 of `docs/der-type-model-and-element-rule.md` for the
exact scope of this claim (it holds between equal values of the *same*
collection-discipline class; it does not claim byte-equality between differently
disciplined collections that happen to be `.equals`).

**Octet-sort category-grouping is a theorem, not an accident.** Because the
context tag is the leading octet of every `AnyElement` encoding and tags are
distinct and ordered, X.690 §11.6 octet-sort (§3.8, §7.6) groups a canonicalise
collection of `Any` elements by category first, then by value within a category —
a provable property of the leading tag.

**The four decoder fences (NORMATIVE decoder obligations, each conformance-tested
per §9).** `Any` moves decode dispatch from the fixed, digest-covered schema
token to attacker-controlled per-element bytes. That shift is safe only behind
four fences, each a MUST for every conformant decoder (JVM and non-JVM):

1. **`MAX_NESTING` threaded through every `Any` recursion.** The decoder MUST
   carry a depth counter and decrement/bound it on every
   `Any`→`canonicalCollection`/`orderedCollection` step *and* every
   `Any`→`atomicSerialObject` step (whose record may itself contain `Any`-typed
   fields), rejecting before the bound is exceeded. Under a declared type the
   schema token bounds structural depth; under `Any`, nesting depth is
   attacker-controlled, so unbounded recursion is a StackOverflow DoS.
2. **The same `@AtomicSerial` reconstruction gate — `Any` is not a second door.**
   An `Any` `atomicSerialObject [20]` body MUST be reconstructed through the
   identical path as a typed `@AtomicSerial` element: the
   `DeSerializationPermission("ATOMIC")` gate, the endpoint `ResolutionContext`,
   and the class's `check(GetArg)`/deserialising constructor, applied
   hierarchy-wide. `Any` MUST NOT provide an ungated or differently-gated route
   to object reconstruction.
3. **Unknown or mismatched tag → hard reject (fail-secure).** A context tag not
   in the pinned registry (§4.5) — including a reserved-gap tag (`[10]`-`[19]`,
   `[21]`-`[29]`) and any tag `> [31]` — MUST be a decode error. The decoder MUST
   NOT skip the element, MUST NOT default it to any category, MUST NOT continue.
   In the `CHOICE` form this is largely automatic (an unlisted alternative is a
   `CHOICE` decode error), but it is stated normatively so no implementation
   "tolerantly" skips a reserved or out-of-range tag.
4. **Canonical minimal tag encoding + deterministic value-to-category mapping.**
   The context tag MUST be in minimal (definite short/long-form) DER tag
   encoding, and every non-null value MUST map to exactly one category tag (a `String`
   value is always `[8]`, never `[9]`; an `int` is always `[3]`; a canonicalise
   collection is always `[30]`, an ordered one always `[31]`). A non-minimal tag
   encoding or a value encodable under two tags would give two byte forms for one
   value, breaking both octet-sort and value-equality.

Because an `Any` field's schema no longer commits element *types* (only the
container is coerced; the elements are not), per-element type validation shifts
entirely onto the developer's `check(GetArg)` for any field that resolves to
`Any`. The fences above make `Any` safe to decode; they do not make its elements
the types the developer expects — that is the receiving class's responsibility.

**The `Any` tag registry (PINNED NORMATIVE).** There is no separate `ENUMERATED`
to maintain: the `CHOICE`'s context tags above **are** the registry. The full
pinned assignment, registry rules, and reserved-gap disposition are stated in
§4.5, alongside this standard's other distinct-tag and tag-encoding obligations;
the assignment is repeated here for convenience:

| Context tag | Category | Tagging |
|---|---|---|
| `[0]`-`[9]` | scalars (bool, byte, short, int, long, float, double, char, String, byte[]) | `IMPLICIT` |
| `[10]`-`[19]` | **RESERVED** (future scalar categories) | — |
| `[20]` | `@AtomicSerial` object | `EXPLICIT` |
| `[21]`-`[29]` | **RESERVED** | — |
| `[30]` | canonicalise collection (`set:`/`bag:`/`map:`) | `EXPLICIT` |
| `[31]` | ordered collection (`orderedset:`/`list:`/`orderedmap:`) | `EXPLICIT` |
| `> [31]`, or any reserved-gap tag | **UNREGISTERED** — hard reject | — |

The tag set is closed and versioned with the format: exactly three base
categories exist (scalar, `@AtomicSerial` object, collection), so the shape of
the registry is fixed; only within-category refinements (a new scalar, a future
collection discipline) could ever consume a reserved gap, and only by a spec
revision. A reserved tag is not decodable until a spec revision lists it — until
then it is UNREGISTERED and hard-rejected, per fence 3 above.

**Provenance.** This section pins, as normative STD-006 text, the type model and
`Any` form developed in `docs/der-type-model-and-element-rule.md` (design memo,
board-reviewed). That memo's §7 (the `SchemaGenerator` enabling mechanism) and its
edge-case table (§6) remain implementation guidance, not spec text; nothing in
this section requires a code change to be true of the wire format as designed —
it requires a code change only to be *produced* by the current `SchemaGenerator`
(the memo's deferred auto-wiring item).

---

## 4. Encoding Conventions

### 4.1 Base Encoding

All wire objects are encoded using ASN.1 **DER** (X.690). Integers are encoded as
ASN.1 `INTEGER`; the legacy big-endian fixed-width counters in the current format
(e.g. `subjectCount : u16`, `domainCount : 4B BE`) are replaced by `INTEGER` with a
schema `SIZE`/value constraint expressing the same ceiling. **[RATIFIED — RL-JGDMS-0133,
2026-11-20, freeze decision 15; already the practice throughout §7]**

### 4.2 String Encoding

Text fields (principal class names, principal names, URIs) are `UTF8String`.
This replaces the ad-hoc `UTF-8 : className / name` pairs in the `0x02` block.

**UTF8String content MUST be well-formed UTF-8 (RFC 3629) — NORMATIVE.** A conformant decoder
**MUST reject** (fail-secure, design principle 6) any `UTF8String` — and any context-tagged string
item or field whose content is UTF-8, such as `[3]` String and the schema's `className`, `wireName`
and `wireType` — whose content octets are ill-formed: overlong forms (e.g. `C0 80`), encoded
surrogate code points (`ED A0 80`..`ED BF BF`), code points above U+10FFFF (`F4 90 80 80`), truncated
sequences, stray continuation octets and invalid lead octets (`FF`, `FE`). It MUST NOT substitute
U+FFFD or otherwise repair the content: a decoder that did would map many different octet strings to
one value and break one-encoding-per-value (design principle 2; the same hazard as a non-minimal
length). A genuine U+FFFD (`EF BF BD`) is well-formed and is accepted. A conformant **encoder**
MUST NOT emit a string that is not well-formed UTF-16 (an unpaired or reversed surrogate has no UTF-8
encoding; silently substituting `?` makes two distinct strings encode identically) and MUST fail the
encode instead. There is no compatibility mode: an option admitting a second encoding of a value
is non-conformant. (STD-011 Appendix B §B.5 item 10 relies on this requirement.)

### 4.3 Digests and Algorithms

Content digests are encoded as `AlgorithmIdentifier` (the X.509 structure, reused
for encoding consistency with SVIDs) plus an `OCTET STRING` of the digest bytes.
The allowed algorithm OIDs correspond to the DirtyChai `DigestCodeSource` allow-list
(SHA-256, SHA-384, SHA-512, SHA-512/256, SHA3-256, SHA3-384, SHA3-512). An unknown
or disallowed OID is a decode failure (fail-secure). **[PROPOSED — confirm OID set]**

`AlgorithmIdentifier` is the RFC 5280 §4.1.1.2 structure: `SEQUENCE { algorithm
OBJECT IDENTIFIER, parameters ANY DEFINED BY algorithm OPTIONAL }`. For every OID in
the allow-list above, a conforming STD-006 encoder MUST omit `parameters` entirely,
and a conforming decoder MUST reject an `AlgorithmIdentifier` in which `parameters`
is present — including `NULL` (fail-secure; one logical value has exactly one
encoding). This follows the stricter of the CMS conventions (RFC 5754 prefers absent
for SHA-2; RFC 8702 requires absent for SHA-3) and removes any dependency on the 1988
`ANY` construct for the algorithm set this standard allows. This rule applies to
STD-006-native `AlgorithmIdentifier` values only; `AlgorithmIdentifier`s embedded
inside opaque-octet structures (X.509 certificates, `X500Principal`, §3.8 carve-out)
are carried verbatim and never inspected or re-encoded.

### 4.4 Object Identity / Type Discrimination

**RATIFIED (Peter, 2026-07-06): the top-level type discriminator is OID-rooted**
(chosen over `ENUMERATED` for forward-compatibility and self-description — a new
wire type is a new arc under the ATOMIC DER `wireTypes` root, allocatable without a
coordinated enumerant-registry edit, and a decoder that does not recognise an OID can
still name it). Each top-level wire object is wrapped in a `TypedWireObject` structure
carrying one explicit `OBJECT IDENTIFIER` type tag, so a decoder selects the correct
schema without inferring it from context:

```asn1
TypedWireObject ::= SEQUENCE {
    typeId  OBJECT IDENTIFIER,   -- the wire type's arc under …atomicDer.wireTypes
    body    OCTET STRING         -- canonical DER of the identified wire type (opaque
                                 -- to this envelope; decoded against the schema the
                                 -- typeId selects). Carried as an OCTET STRING so the
                                 -- envelope never re-encodes the body (same discipline
                                 -- as SignedObject.tbs, §7.4.1).
}
```

**Single discriminator (board H3 — "one discriminator, not two").** The `typeId`
OID is the *sole* type discriminator. The envelope MUST NOT additionally restate the
category the OID already fixes (no redundant `ENUMERATED tag` beside the OID, no
second "kind" field): a second statement of the type is a lying-encoding hazard (two
places that can disagree, forcing a decoder to reject the mismatch). The `body`'s own
inner universal tag is not a *second* discriminator here — it is opaque `OCTET STRING`
content the envelope does not interpret; the `typeId` alone routes it.

**OID root — registrant Zeus Project Services Pty Ltd; IANA PEN 66213.** The OID root belongs to **Zeus Project Services Pty Ltd** (the legal
company). One IANA Private Enterprise Number (PEN) roots *all* the company's projects;
JGDMS is a sub-arc, ATOMIC DER a sub-arc of JGDMS, and the `TypedWireObject` `typeId`
values live under `…atomicDer.wireTypes`. The arc shape is:

```
1.3.6.1.4.1.66213   Zeus Project Services Pty Ltd   -- IANA PEN 66213
        .1  jgdms
            .1  atomicDer
                .1  wireTypes    -- TypedWireObject type-ID subtree

-- individual wire types are children of …atomicDer.wireTypes, e.g.
--   marshalledInstance    …66213.1.1.1.1
--   unicastResponse       …66213.1.1.1.2
--   accessControlContext  …66213.1.1.1.3
```

Written as an ASN.1 value assignment (validation module):

```asn1
zeusProjectServices OBJECT IDENTIFIER ::=
  { iso(1) identified-organization(3) dod(6) internet(1) private(4)
    enterprise(1) 66213 }   -- IANA PEN of Zeus Project Services Pty Ltd
jgdms       OBJECT IDENTIFIER ::= { zeusProjectServices 1 }
atomicDer   OBJECT IDENTIFIER ::= { jgdms 1 }
wireTypes   OBJECT IDENTIFIER ::= { atomicDer 1 }
```

**NORMATIVE PEN note.** The root is IANA Private Enterprise Number **66213**, held by
Zeus Project Services Pty Ltd (IANA confirmed the existing registration on
2026-11-18). It replaces the placeholder `999999` used by earlier drafts. The arc
shape (`zeusProjectServices → jgdms → atomicDer → wireTypes`) and every `wireTypes`
child OID below it are normative.

### 4.5 Module Validity: Distinct-Tag Rule, No DEFAULT, Profile Size Ceilings

**Distinct-tag rule (NORMATIVE).** Every `OPTIONAL` component in a `SEQUENCE` MUST
carry a tag distinct from the tag of every component that can immediately follow it
(X.680; a module violating this is not valid ASN.1 and standard tooling rejects it).
Where a collision would otherwise arise, the `OPTIONAL` component carries an
`IMPLICIT` context tag (`[0]`, `[1]`, …). Ad-hoc positional disambiguation — e.g.
counting how many same-tagged TLVs remain in the enclosing `SEQUENCE` — is
**forbidden**: it is undecodable by schema-driven tooling and defeats the
language-neutrality goal. (v0.13 fixed violations in §7.3, §7.6 `Permission`,
§7.7.5, §7.7.7, and — by field deletion — §7.8.) The `Any` `CHOICE` (§3.12) is the
same discipline applied to a `CHOICE` rather than a `SEQUENCE`: its context tags
`[0]`-`[9]`, `[20]`, `[30]`, `[31]` are the pinned, closed **`Any` tag registry**
(§3.12), with `[10]`-`[19]`/`[21]`-`[29]` reserved and any unregistered or
out-of-range tag a hard decode reject.

**No `DEFAULT` (NORMATIVE).** No module in this standard uses `DEFAULT`. DER
(X.690 §11.5) requires a component equal to its `DEFAULT` value to be *omitted*
from the encoding; an implementation that encodes it explicitly produces
non-canonical bytes that silently break the two places byte equality is
load-bearing — the sidecar `EntryRecord` template matching (Appendix D §D.1) and every signed record.
Rather than rely on all implementations honouring the omission rule, fields that
previously carried `DEFAULT` are mandatory. (`OPTIONAL` in `@AtomicSerial` object
modules is likewise being removed — §11 note — for the independent reason that the
`GetArg` layer owns optionality.)

**Profile size ceilings [RATIFIED — RL-JGDMS-0133, operator, 2026-11-20: freeze decisions 2, 3
and 4].** Design principle 5 requires every variable-length field to have a schema- or
profile-declared maximum; a bare `SIZE(0..MAX)` satisfies neither. The following named
ceilings are the profile bounds for every `MAX` occurrence in §7; a conforming decoder
(JVM or not) enforces them identically, rejecting before allocation. **Exception: the
EntryRep-v2 rows.** "Before allocation" is not claimed for `maxSlicePayload` and
`maxBodyBytes`: a decoder may copy a slice's octets before it checks `maxSlicePayload`, and
`maxBodyBytes` is checked on a body the caller has already read into memory, so the reader
upstream must impose its own bound (amendment §A.6). Those rows, and the `EntryRepV2Body`
entry in the `maxFields` row, apply only if the amendment is part of 1.0. That is freeze
decision 18, which the operator has not ruled (§10, item 28). The numbers in the
rows `maxFields`, `maxCollection`, `maxDomains`, `maxCerts`, `maxCertLen` and `maxDigestLen`
equal the constants in the built codecs (`AtomicSerialSchemaRecord.MAX_FIELDS`,
`ObjectCodec.MAX_COLLECTION`, `RemoteContextCodec.MAX_DOMAINS`/`MAX_DIGEST_LEN`/`MAX_CERT_LEN`,
DirtyChai `DigestCodeSource`); the rows `maxGroups`, `maxKnownServiceIds`, `maxOperations`,
`maxParameters` and `maxInterfaces` have no code constant yet and are ratified as written.
`maxNesting` is 16 as `ObjectCodec.MAX_NESTING` and the `DerInputLimits` default already are. §7.2/§7.3's certificate- and
domain-count ceilings are merged into this same table (`maxDomains`/`maxCerts`/
`maxCertLen`/`maxDigestLen`) rather than kept as separate per-section names — the
`UrlCodeSourceRecord` and `DigestCodeSourceRecord` certificate paths share one bound.

`maxCollection` is written `SIZE(0..maxCollection)` on the six §7.6 collection types,
**inclusive** — exactly `maxCollection` (65536) elements/entries are accepted and
`maxCollection + 1` is rejected before allocation. **Every** conformant decoder MUST
enforce this cap, JVM and non-JVM alike: it is enforced by the built Java codec (branch
`der-collection-codec`) on all six collection loops, so it is not a non-JVM-only
obligation.

| Constant | Value | Applies to |
|---|---|---|
| `maxFields` | 65535 | `AtomicSerialSchemaRecord.fields`, `EntrySchemaRecord.fields`, `EntryRepV2Body.fields` (EntryRep-v2 amendment; conditional on freeze decision 18); and, provisionally, `EntryRecord.fieldValues` and `EntryTemplate.fieldValues` (Appendix D) |
| `maxNesting` | 16 | decode nesting depth, `MAX_NESTING`. Counted on entry to every nested `@AtomicSerial` record (typed field or `Any` arm). The other steps that count against it are defined in §3.12 (the four decoder fences); this row does not restate them. The built codec also counts a collection nested in a collection and a proxy's invocation handler (`ObjectCodec`, trunk `66ab63b67`); those two steps are not yet normative in one place (§10, item 36). A step that would exceed the ceiling is rejected before allocation. **RATIFIED (RL-JGDMS-0133, 2026-11-20, freeze decision 2).** |
| `maxCollection` | 65536 | §7.6 collection-field element/entry count — the six discipline types `CanonicalSet`/`CanonicalMultiset`/`CanonicalMap`/`OrderedSetField`/`ListField`/`OrderedMapField` (`SIZE(0..maxCollection)`, inclusive; per-type schemas MAY declare tighter bounds). Enforced by **every** decoder, JVM and non-JVM (built codec, branch der-collection-codec). |
| `maxStackFrames` | 2048 | `ThrowableRecord.stackTrace` — **RATIFIED (Peter, 2026-07-24, item 21)** |
| `maxCauseDepth` | **12** | `ThrowableRecord.cause` nesting — **RATIFIED (Peter, 2026-07-24, item 21; was proposed 64)**: under the nested-`@AtomicSerial` carrier realization (`DerThrowableForm`) each cause level consumes one codec nesting level and `MAX_NESTING`=16 makes 64 structurally unreachable; a consistency test pins `maxCauseDepth + 2 ≤ MAX_NESTING`. Capture truncates with an explicit marker (boundary class + message preserved); decode rejects over-ceiling wire fail-secure |
| `maxSuppressedPerNode` | 32 | `ThrowableRecord.suppressed` per node — **RATIFIED (Peter, 2026-07-24, item 21)** |
| `maxThrowableNodes` | 128 | total nodes per carried fault tree — **RATIFIED (Peter, 2026-07-24, item 21)**; carrier `className` additionally bounded 1..2048 octets |
| `maxGroups` | 128 | discovery `groups` sequences (§7.7.7, §7.7.8) |
| `maxKnownServiceIds` | 256 | `MulticastRequestRecord.knownServiceIds` (datagram-bounded anyway) |
| `maxOperations` | 1024 | `ServiceSpecRecord.operations` |
| `maxParameters` | 255 | `OperationDescriptor.parameters` |
| `maxInterfaces` | 64 | `ServiceTemplateRecord.requiredInterfaces` (Appendix D, provisional) |
| `maxAttributes` | 64 | `ServiceItemRecord.attributes` and `ServiceTemplateRecord.attributeTemplates` (Appendix D, provisional). A profile choice: Jini sets no limit. Agreed by the decisions board (2026-11-20, freeze decision 13). |
| `maxSchemaTable` | 256 | `EntryRepV2Body.schemaTable` entry count (EntryRep-v2 amendment §A.6; number RATIFIED, Peter; **conditional on freeze decision 18**) |
| `maxSlicePayload` | 1048576 | `FieldSlice.value.payload` length, 1 MiB (EntryRep-v2 amendment §A.6; number RATIFIED, Peter; **conditional on freeze decision 18**). Not claimed "before allocation" (§A.6). |
| `maxBodyBytes` | 8388608 | total `EntryRepV2Body` DER length, 8 MiB (EntryRep-v2 amendment §A.6; number RATIFIED, Peter; **conditional on freeze decision 18**). Not claimed "before allocation": the upstream reader must bound the read (§A.6). |
| `maxDomains` | 4096 | `AccessControlContextRecord.domains` (§7.2) |
| `maxCerts` | 100 | `UrlCodeSourceRecord.certificates` (§7.2) and `DigestCodeSourceRecord.certificates` (§7.3) — shared bound |
| `maxCertLen` | 65536 | per-certificate `OCTET STRING` length, both §7.2 and §7.3 certificate paths |
| `maxDigestLen` | 512 | `DigestValue.digest` (§7.2) |
| `maxChainRecords` | 64 **[RATIFIED — Peter, 2026-07-21 (dedup item 7) / T6 merge 2026-07-24]** | §7.8 schema chain — maximum `AtomicSerialSchemaRecord` SEQUENCEs per encoded chain, at **every** chain decode site: the top-level `MarshalledInstanceRecord.schemaBytes` and each nested `@AtomicSerial` field record's embedded chain. Inclusive: exactly 64 records accepted, 65 rejected. Metered **during** the chain-decode loop (the ceiling-breaching record is the last one parsed), not checked once at entry. |
| `maxChainBytes` | 65536 **[RATIFIED — Peter, 2026-07-21 (dedup item 7) / T6 merge 2026-07-24]** | §7.8 schema chain — cumulative encoded byte length of one chain, same two sites as `maxChainRecords`. Inclusive: a chain of exactly 65536 bytes accepted, 65537 rejected. Metered during the chain-decode loop. |

**Chain-ceiling admissibility note [RATIFIED with the values — Peter, 2026-07-21/24].** `maxChainBytes`
deliberately **tightens** the base-admissible set: a single `AtomicSerialSchemaRecord` at
the `maxFields` (65535) and `className`/`wireType` (1024-byte) ceilings could alone encode
to tens of megabytes, so such a record — while individually legal against the per-record
bounds — is not encodable inside a chain. This is intentional pre-release tightening, not
an oversight: the deepest real `@AtomicSerial` hierarchy in the JGDMS repository is **4
records** (`ConstrainableRegistrarEvent → RegistrarEvent → ServiceEvent → RemoteEvent`),
the largest real `serialForm()` is ~11 fields, and real encoded chains are under 2 KiB —
64 records / 64 KiB is 16×/32× headroom over the measured maxima, not a target. The
per-record ceilings (`maxFields`, the SIZE bounds on `className`/`wireName`/`wireType`)
continue to apply to each record individually; the chain ceilings additionally bound the
aggregate. **One profile with Appendix C (alignment per §C.8.1, ratified 2026-07-21):**
these chain ceilings are the released format's **admissibility bounds** — the same
constants, the same admissibility statement, everywhere chains are parsed (base
record-level decode and the Appendix C stream layer alike; the stream layer adds its own
table ceilings `maxDistinctChainsPerStream` = 256 and `maxDedupTableBytes` = 1 048 576,
§C.8.1). There is no marked/unmarked or stream/base profile split: a class whose chain
exceeds these bounds is not encodable in the released format anywhere — a loud
encode-time error on the sender, a decode-time reject on the receiver, never a silent
fallback.

```asn1
maxFields          INTEGER ::= 65535
maxCollection      INTEGER ::= 65536
maxNesting         INTEGER ::= 16      -- RATIFIED (RL-JGDMS-0133): decode nesting depth, MAX_NESTING
maxStackFrames     INTEGER ::= 2048
maxCauseDepth      INTEGER ::= 12   -- ratified 2026-07-24 (item 21); see §4.5 table note
maxSuppressedPerNode INTEGER ::= 32
maxThrowableNodes  INTEGER ::= 128
maxGroups          INTEGER ::= 128
maxKnownServiceIds INTEGER ::= 256
maxOperations      INTEGER ::= 1024
maxParameters      INTEGER ::= 255
maxInterfaces      INTEGER ::= 64
maxAttributes      INTEGER ::= 64      -- profile ceiling, not a Jini limit (Appendix D)
maxSchemaTable     INTEGER ::= 256     -- EntryRep-v2 amendment §A.6 (conditional on freeze decision 18)
maxSlicePayload    INTEGER ::= 1048576 -- EntryRep-v2 amendment §A.6 (conditional on freeze decision 18)
maxBodyBytes       INTEGER ::= 8388608 -- EntryRep-v2 amendment §A.6 (conditional on freeze decision 18)
maxDomains         INTEGER ::= 4096
maxCerts           INTEGER ::= 100     -- shared: UrlCodeSourceRecord and DigestCodeSourceRecord cert paths
maxCertLen         INTEGER ::= 65536
maxDigestLen       INTEGER ::= 512
maxChainRecords    INTEGER ::= 64      -- RATIFIED §7.8 schema chain record count, inclusive
maxChainBytes      INTEGER ::= 65536   -- RATIFIED §7.8 schema chain cumulative bytes, inclusive
```

### 4.6 Tagging Mode (NORMATIVE)

Every ASN.1 module in this standard is `DEFINITIONS EXPLICIT TAGS`. Every context tag
this standard uses is additionally written `IMPLICIT` explicitly at its use site
(e.g. `certificates [0] IMPLICIT SEQUENCE …`, `nullCs [0] IMPLICIT NULL` in §7.2). The
module default therefore governs only future untagged additions — it never silently
changes the meaning of a tag already written down, because every tag this standard
defines spells out its own disposition.

EXPLICIT is chosen as the defensive default, for two reasons:

1. It keeps the underlying universal tag visible under every context tag, which is
   one fewer thing a non-JVM decoder can get wrong when a field is added later and a
   spec editor forgets to write `IMPLICIT`.
2. X.680 §31.2.7 forbids `IMPLICIT` tagging of a `CHOICE` or `ANY` alternative unless
   that alternative itself carries an explicit tag. Every `CHOICE` in this standard
   (`ReducingDomainRecord` §7.2, `ProxyDescriptor` Appendix D §D.2, `EntryFieldValue` Appendix D §D.1)
   already tags each arm explicitly, so `EXPLICIT TAGS` forecloses this hazard for
   any future `CHOICE` arm without relying on every editor remembering the rule.

This is **not** a claim that `EXPLICIT TAGS` and `IMPLICIT TAGS` produce identical
bytes for this module — they do not in general, and did not for the three
`ReducingDomainRecord` arms before this revision marked them `IMPLICIT` (§7.2). The
correct and now-true statement is narrower: because every context tag in this
standard is written `IMPLICIT` explicitly, the module-level `EXPLICIT`/`IMPLICIT`
default is inert for this standard's own types — it matters only for a future
addition that introduces a bare `[n]` tag without stating its disposition, which
conformance to this section forbids.

This choice is orthogonal to §4.4's open item (OID-rooted vs `ENUMERATED` type
discrimination) — that item is about *which* discriminator mechanism to use; this
section is about how *any* context tag in this standard's modules is resolved to
bytes once written.

---

## 5. Wire-Format Selection and Coexistence

JGDMS 4.0 carries two marshalling formats — DER (this standard) and legacy Java Object
Serialization (JOSS) — which must coexist during migration from the 3.X series. The
selection mechanism is **built** (JGDMS-STD-008 §18.3); this section documents it and
supersedes the earlier `WireFormat`/protocol-version-byte sketch.

### 5.1 `MarshallingFormat` — selection as an `InvocationConstraint`

The marshalling format is named by a first-class `InvocationConstraint`,
`net.jini.core.constraint.MarshallingFormat`, resolved by the existing JERI constraint
machinery exactly as `Integrity`, `Confidentiality`, and `AtomicInputValidation` are:

- `MarshallingFormat.ATOMIC_DER` — identifier `"JGDMS-STD-006/ATOMIC-DER"`. (This is the
  ATOMIC DER format; the constraint symbol and the wire identifier string were **renamed**
  from the former `DER` / `"JGDMS-STD-006/DER"` to match the format's proper name. This
  was a deliberate **on-wire format-identifier change**, ratified 2026-07-10 and applied
  before v1.0 while STD-006 is a pre-1.0 DRAFT with no deployed peers.)
- `MarshallingFormat.JOSS` — identifier `"JOSS"`.

The constraint carries the format **identifier string** rather than being an
enumeration, so further formats (e.g. CBOR) can be added without a wire change; the
identifier is the same self-describing `payloadFormat` that `MarshalledInstance` carries
as first-class state (§7.8, STD-008 §13). There is deliberately **no `ANY` value** — the
*absence* of a `MarshallingFormat` requirement is the negotiable case.

A `MarshallingFormat` requirement is a **policy assertion checked fail-fast**, not a
per-call negotiation: the codec is fixed at export time by the proxy's
`InvocationLayerFactory`. A DER service exports with `AtomicDerILFactory` (yielding an
`AtomicDerInvocationHandler`/`Dispatcher` pair); a JOSS service exports with the basic
factory. On the client, `BasicInvocationHandler.requireMarshallingFormat` throws
`UnsupportedConstraintException` *before bytes leave the client* if a required format
does not match the proxy's configured codec; on the server,
`BasicInvocationDispatcher.verifyAndStripMarshallingFormat` rejects a mismatched
requirement and strips the constraint before the transport sees it. So requiring
`MarshallingFormat.ATOMIC_DER` carries the same fail-before-transmission guarantee already given
for authentication and confidentiality.

The constraint is decode *policy*; the proxy's configured codec is decode *mechanism*. A
receiver always needs the mechanism (it must know how to decode an inbound request) — but
it needs the `MarshallingFormat` *class* only to express or enforce a *requirement*. A
client that simply uses whatever codec its proxy was built with never references the class.

### 5.2 No protocol-version-byte successor

DER is **not** a new value of the `BasicInvocationDispatcher` request version byte. That
byte (`0x00` `PREVIOUS_VERSION`; `0x01` `VERSION` — shipped in 3.X; `0x02`
`VERSION_WITH_PRINCIPALS_AND_ACC` — unreleased) remains private to the JOSS invocation
layer. DER is a **separate invocation layer** — the `AtomicDer*` handler/dispatcher pair
selected per-proxy by the `InvocationLayerFactory` as in §5.1 — not a discriminator octet
in the JOSS dispatcher's stream. The earlier "version byte gains a `0x03` successor"
sketch is withdrawn.

> **[NOTE — envelope vs payload]** `AtomicDerInvocationDispatcher` inherits
> `BasicInvocationDispatcher.dispatch()` and overrides only the arg/return marshal
> streams. The call *envelope* (the request preamble — integrity/atomic flags, user
> `Subject`s, and the serialized `AccessControlContext`) is therefore still JOSS-marshalled
> even on DER calls. DER-ising the envelope is tracked as a migration item (STD-008 §18.3);
> see §5.4 Tier 0.

### 5.3 Coexistence: the proxy carries its codec; DER rides as downloaded code

Coexistence uses the standard Jini property that **a proxy carries its own invocation
layer**. A client "discovers" a service's format by the proxy it receives from the lookup
service — there is no separate format-negotiation protocol. Consequently:

- The **DER codec is mobile code.** `jgdms-der` and the `AtomicDer*` JERI classes ship in
  the downloadable `-dl` codebase, and the DER object stream carries no codebase annotation
  (§8). A 4.0 service proxy's codebase is provisioned over the **authenticated** bootstrap
  path (`CodebaseAccessor` / `ProxyCodebaseSpi`): the bootstrap proxy is reconstructed from
  local classes, authenticated (SPIFFE/TLS server principals), and only *then* are
  `DownloadPermission`/`DeSerializationPermission` granted and the JARs fetched —
  **authentication strictly precedes download** (no in-stream-annotation fallback; §8). A
  client need not have the DER codec pre-installed.
- A client therefore needs, **locally**, only: the Atomic-JOSS engine for the
  discovery/bootstrap layer, and a thin **DER-awareness shim** — the 4.0 `MarshalledInstance`
  (to recognise `payloadFormat` and route an inbound DER payload to the codec) plus the
  uncoupled `AtomicSerial` engine. `MarshallingFormat` is **not** required locally to *use* a
  DER proxy; it is needed only to *require* DER (§5.1).
- Deserialization is **CNFE-tolerant** across the version gap. A proxy whose constrained
  method signatures reference types the client lacks does not fault on deserialization:
  `net.jini.constraint.StringMethodConstraints` conveys method names and parameter **types by
  name** (string), expressly "to avoid `ClassNotFoundException`s … when classes don't exist."
  (Verified: a `StringMethodConstraints` naming a non-existent parameter type round-trips with
  no CNFE — `StringMethodConstraintsCnfeTest`.) Combined with format-as-string conveyance and
  `@AtomicSerial` schema tolerance (a newer `MarshalledInstance`'s extra fields are dropped,
  not faulted), an older client receives and uses a newer proxy without crashing.

The two directions of a 3.X ↔ 4.0 mixed deployment:

- **3.X client → 4.0 service:** works iff the 4.0 service offers a JOSS-capable endpoint for
  it (the 4.0 JOSS dispatcher still accepts `0x00`/`0x01`).
- **4.0 client → 3.X service:** the 3.X service offers only a JOSS proxy; the client uses
  JOSS unless it *requires* `MarshallingFormat.ATOMIC_DER`, in which case the call correctly fails
  fast.

> **[DEFERRED past 1.0 — RL-JGDMS-0133, freeze decision 22; changes no wire byte]**
> A no-full-shutdown 3.X→4.0 upgrade needs a single 4.0 service to
> offer a JOSS proxy *and* a DER proxy concurrently, so old and new clients both reach it
> during the window. Whether the export path supports concurrent dual-export is unconfirmed;
> the `InvocationLayerFactory` is one-per-export. The test is deferred past 1.0.
>
> **[TO CONFIRM]** That no `AtomicDer` export path bakes a `MarshallingFormat` object into a
> transmitted proxy's constraints. If none does, `MarshallingFormat` never travels and is
> purely a client-side opt-in (consistent with §5.1).

### 5.4 Migration order (threat-model driven)

`@AtomicSerial`-over-JOSS removes post-parse gadget execution but retains the JOSS
stream-grammar parser (handle/back-reference graph, allocate-before-validate, in-stream
class resolution) as residual attack surface. Severity is dominated by *who can deliver the
bytes*, so migrate the least-trusted edges first:

- **Tier 0 — the invocation envelope.** Even DER calls still JOSS-deserialise the request
  preamble (user `Subject`s + `AccessControlContext`, §5.2). One fix removes a JOSS
  deserialisation from *every* call path; do it first (STD-008 §18.3).
- **Tier 1 — discovery.** Multicast announcement/request and the unicast response
  deserialise a proxy from the least-authenticated position.
- **Tier 2 — broad-aperture servers** ingesting untrusted marshalled content from many
  authenticated clients: the lookup service, JavaSpaces (entries), the transaction manager
  (participants), the event mailbox.
- **Tier 3 — clients** deserialising proxies and return values from semi-trusted peers.
- **Tier 4 — local persistence** read (JOSS retained read-only; see §5.5) — last, off the
  network.

Requiring `MarshallingFormat.ATOMIC_DER` on an endpoint is the **firewall**: it fail-fast rejects
any call that would otherwise ride JOSS, so a security-sensitive endpoint is never silently
downgraded. On a transport without confidentiality+integrity, DER-requiring endpoints MUST
require `MarshallingFormat.ATOMIC_DER` (no negotiable fallback), since a plaintext format selection
is downgrade-attackable.

### 5.5 End state

After the migration window, JOSS is removed from the wire entirely:

- New and migrated deployments are DER-only; there is no `WireFormat.JAVA` negotiation to
  attack.
- The SCAP `AtomicSerialComplianceVisitor` flags non-`@AtomicSerial`
  classes as `NON_COMPLIANT` — precisely the classes that cannot ride the DER path — so the
  deprecation pressure and the safety pipeline point the same way. **As built (2026-12-14,
  fail-closed branch, CL-ATOMICDER-0020, RL-JGDMS-0358):** a class that declares
  `java.io.Serializable` or `java.io.Externalizable` itself, or inherits one of them, has no
  `@AtomicSerial` and no `GetArg` constructor receives `AtomicSerialVerdict.MISSING_CONSTRUCTOR`,
  so its jar derives `NON_COMPLIANT`. So does an interface that is annotated `@AtomicSerial`,
  and a class file with the module flag or with no super class (`java.lang.Object` apart) that
  is not a well-formed module descriptor; a module descriptor is `NA` (round 4). Inheritance is
  followed up the classes and interfaces of
  the same jar, and through `java.*`/`javax.*` types by asking the JDK (so the `Throwable`
  family and the `java.util` collections are seen). An unannotated interface is excluded
  (`NA`); an abstract class is not. An enum type does not make a class Serializable, because its
  serialization ignores `readObject` and resolves a constant by name: an enum that is
  Serializable only through `java.lang.Enum` is `NA`, one that declares `Serializable`, or
  implements an interface that extends it, is not. The JDK is asked through its platform loader, so the types of
  every JDK module the analysing JVM has are seen (`java.sql.SQLException` as well as
  `java.lang.Exception`). Under a SecurityManager the engine's own domain needs
  `RuntimePermission("getClassLoader")` to ask; without it the analysis fails and no verdict is
  issued (it does not answer `NA`). A super class the JDK does not have (any name but `java.*`;
  a `javax.*` extension on the class path included, Fable review 2026-12-14, round 3) is
  asked of the engine's own class loader, by name and without initialising it, so the JGDMS
  platform's Serializable types (`net.jini.core.entry.Entry` and its implementors) are decided
  and flagged; a type that loader has and cannot link, or reports as a failed lookup (a
  `ClassNotFoundException` with anything but further `ClassNotFoundException`s beneath it),
  fails the analysis (no verdict). The JDK's application loader reports a class it cannot read
  as absent with no cause, so that fault is not seen (round 4). The loader the service starter
  gives a deployed engine (`RFC3986URLClassLoader`) did the same, so there the rule decided
  nothing; it now reports a jar entry it has and cannot read with the `IOException` as the cause
  (Fable review 2026-12-23). A jar of the engine's class path that could not be opened when first
  needed, whether the class path names it or a jar's index does, is dropped for the life of the
  loader; a jar that an index names and that is fetched over the network is instead tried again at
  the next lookup, so that a passing server error does not hide it. `RFC3986URLClassLoader` reports
  such a failure: every later "no such class" from it carries the failure as its cause, after a
  network jar has opened too, so the analysis of a jar with a super
  type it does not find fails; a jar that does not exist is an ordinary absence, and a `file:` jar
  that exists and will not open is not one (Opus review 2026-12-23). It reports in the same way a
  jar it was refused when opening it (a `SecurityException`) and a jar whose `Class-Path` or index
  it could not read, whose jars it does not search (Fable review 2026-12-23, round 6). Still not
  seen: the same fault in the JDK's own loaders, where the types of such a jar read as absent.
  **Which loader answers in a deployed engine:** the service starter's loader asks its parent
  first, and its parent is the JDK's application loader, so a type in a jar of the JVM's class path
  is found, or read as absent, by the JDK's loader whatever the starter's loader reports. The
  `host2-bae` image puts every jar on the JVM's class path (`-cp /opt/jgdms/lib/*`), the engine's
  and the platform's included: there the engine is defined by the JDK's loader, and nothing that
  `RFC3986URLClassLoader` reports reaches the analysis (round 6; read in the start configuration
  and the loaders, the image was not run). What that loader reports holds for the jars that are on
  the service's class path and not on the JVM's. **Which entries are
  classes:** the analysis reads every entry of
  the jar's central directory and takes those whose name ends in `.class` for classes. An entry
  named as a directory (`p/C.class/`) that holds data makes the jar `NON_COMPLIANT`:
  `JarFile.getJarEntry("p/C.class")` answers with it when no entry has the exact name, so a
  loader could define a class the analysis had read past; the codebase class loader now takes
  only the entry of the exact name, for classes and for the preferred and permission lists (same
  review; measured). A class
  file of the jar does not settle a name by itself: the JDK and the engine's loader are asked
  about that name as well, and either one saying Serializable decides (a jar carrying its own
  class file named `java/util/ArrayList` or `net/jini/core/entry/Entry` otherwise hid that the
  type the client's loader resolves is Serializable; Fable review 2026-12-14, round 3). Each
  distinct super type name is asked once per jar, and a jar whose classes name more than 20,000
  of them gets no verdict (an engine policy bound against a jar of absent names, not ruled; same
  review). **Limit:**
  a super class that neither the jar, the JDK nor the engine's loader has (a `java.*`/`javax.*`
  type of a module the analysing JVM does not have, a class the jar expects from elsewhere)
  cannot be decided and still receives `NA`. Reporting it
  `INCONCLUSIVE` needs a per-class verdict the wire does not have (the existing constant that
  derives `INCONCLUSIVE`, `NOT_ANNOTATED`, means something else, and a new constant is a wire
  change, STD-006 s7.4), so it is an open design question, not built.
- The Atomic-JOSS engine is retained **read-only** solely to migrate 3.X-persisted state
  (JOSS-atomic streams, recognised by their `0xAC 0xED` magic vs DER's `0x30`). It belongs in
  a **one-shot offline migrator**, not the network-facing runtime, so the JOSS grammar parser
  leaves the long-running TCB at cutover (mirrors STD-003 §14 phased approach).

---

## 6. Core Wire Types — Inventory

The following types require ASN.1 modules. Grouped by subsystem. Status reflects how
well the current field layout is captured in available documentation.

| # | Wire type | Subsystem | Source of truth today | Schema status |
|---|---|---|---|---|
| 6.1 | `UserSubjectBlock` (the `0x02` multi-Subject block) | Identity / dispatch | blog appendix; `BasicInvocationDispatcher` | drafted §7.1 |
| 6.2 | `Principal` record | Identity | className + name pairs | drafted §7.1 |
| 6.3 | `AccessControlContextRecord` | Authorization transport (caller's *reducing* domain set, codebases only — no principals) | `RemoteContextCodec.java` (jgdms-jeri) | reconciled §7.2 |
| 6.4 | `ReducingDomainRecord` (codebase identity only; `kind` = null-CS / DigestCodeSource / URL) | Authorization transport | `RemoteContextCodec.java` (jgdms-jeri) | reconciled §7.2 |
| 6.5 | `DigestCodeSourceRecord` | Code identity | `DigestCodeSource.java` | **RESOLVED** §7.3 |
| 6.6 | `AnalysisRequest` | SCAP | `au.net.zeus.jgdms.api.codebase.AnalysisRequest` | **RESOLVED** §7.4 |
| 6.7 | `JarAnalysisReport` | SCAP | `…api.codebase.JarAnalysisReport` | **RESOLVED** §7.4 |
| 6.8 | ~~`SignedVerdict`~~ (no such class — signatures inline) | SCAP | — | **RESOLVED** §7.4 |
| 6.9 | `RegistryVerdict` | SCAP | `…api.codebase.RegistryVerdict` | **RESOLVED** §7.4 |
| 6.10 | `CrashReport` | SCAP | `…api.codebase.CrashReport` | **RESOLVED** §7.4 |
| 6.11 | `PermissionGrant` / `DigestGrant` | Policy | STD-004 (policy syntax) | **RATIFIED — string-form, not a wire record** §7.5 |
| 6.12 | Substituted standard types (boxed primitives, `URI`/`URL`, `Date`, `UID`, `StackTraceElement`, `X500Principal`, `Permission`, `Throwable`, `Properties`) | Cross-cutting | `AtomicMarshalOutputStream.replaceObject()` | drafted §7.6 |
| — | Collections (`Map`/`Set`/`List`) | Cross-cutting | `AtomicMarshal*` carriers | **collapsed to native `SEQUENCE OF` — no wire type (§3.8, §7.6)** |
| 6.13 | `EntrySchemaRecord` | Jini Entry identity | STD-005 `entryForm()` / `EntryClass.computeSerialEntryHash()` | drafted §7.7.1 |
| 6.14 | `EntryRecord` | Jini Entry instance | STD-005 `@SerialEntry` / `EntryRep` | provisional, Appendix D §D.1 |
| 6.15 | `ServiceID` | Jini service identity | `net.jini.core.lookup.ServiceID` | drafted §7.7.3 |
| 6.16 | `ProxyDescriptor` / `JeriEndpointRecord` / `ServiceSpecRecord` | Non-JVM service participation | `DynamicProxyCodebaseAccessor` / new | provisional, Appendix D §D.2 |
| 6.17 | `ServiceItemRecord` / `EntryTemplate` / `ServiceTemplateRecord` | Jini registration / lookup | `net.jini.core.lookup.ServiceItem` / `ServiceTemplate` | provisional, Appendix D §D.3 |
| 6.18 | `LeaseRecord` / `LeaseRenewalRecord` / `LeaseCancellationRecord` | Jini leasing | `net.jini.core.lease.Lease` | drafted §7.7.6 |
| 6.19 | `MulticastAnnouncementRecord` / `MulticastRequestRecord` | Jini multicast discovery | `X500Server` / `X500Client` / `EndpointBasedProvider` | drafted §7.7.7 |
| 6.20 | `UnicastResponseRecord` | Jini unicast discovery response | `EndpointBasedServer.writeUnicastResponse()` / `Plaintext.writeUnicastResponse()` | drafted §7.7.8 |

---

## 7. Core Wire Types — ASN.1 Modules

> All modules are illustrative scaffolds. Field names mirror current implementation
> terminology where known. **[OPEN]** markers indicate fields whose exact type,
> cardinality, or constraint must be confirmed against the implementation.

### 7.1 Identity: UserSubjectBlock and Principal

Replaces the `0x02` block (`subjectCount:u16` ≤ 16, per-Subject
`principalCount:u16` ≤ 64, per-Principal `className`/`name` UTF-8).

```asn1
Principal ::= SEQUENCE {
    className   UTF8String,
    name        UTF8String
}

UserSubject ::= SEQUENCE {
    -- ORDER-SIGNIFICANT (§3.8): the principal sequence order is intrinsic.
    -- A SPIFFE principal chain / X.509 path is leaf-first; encoders MUST NOT
    -- reorder, decoders MUST NOT deduplicate or canonicalise.
    principals  SEQUENCE SIZE(0..64) OF Principal
    -- credentials are NOT transmitted: UserSubject is principals-only on the wire
    -- (STD-003 §3.5: read-only, principals only, no credentials)
}

UserSubjectBlock ::= SEQUENCE {
    -- ORDER-SIGNIFICANT (§3.8): outermost-first; subjects[0] is the primary user.
    subjects    SEQUENCE SIZE(0..16) OF UserSubject
}
```

**Notes:**
- **Order is significant at two levels** (§3.8): the outer `subjects` sequence is
  outermost-first so `subjects[0]` remains the primary user (`Subject.current()`),
  and the inner `principals` sequence preserves SPIFFE/X.509 chain order. Both are
  intrinsic-order sequences, not behavioural collections — they must not be sorted,
  deduplicated, or canonicalised by any conforming implementation.
- Principal class name is currently a trust-sensitive field validated against the
  `PRINCIPAL_CTORS` allow-list on the receiving side (STD-003 / context_8). The
  schema does not enforce the allow-list — that remains a `check()`-layer/dispatcher
  concern. **[RATIFIED — RL-JGDMS-0133, 2026-11-20, freeze decision 16: `PRINCIPAL_CTORS`
  stays in the validation layer, not the schema.]**

### 7.2 Authorization: AccessControlContext and reducing domains

> **Reconciled with implementation (v0.12).** The schema below mirrors
> `net.jini.jeri.RemoteContextCodec` — the live transport (client
> `BasicInvocationHandler.marshal`, server `BasicInvocationDispatcher.unmarshal`). The
> earlier `[httpmdCount:4B BE][DomainIdentityRecord…][anonCount:4B BE]` /
> `AccessControlContextSerializer` model (principals on the wire, a verifiable-vs-`anonCount`
> split) was an **earlier implementation (`org.apache.river.api.io`), since replaced** by
> `RemoteContextCodec`; those parts are withdrawn. The
> draft's `jrt:/java.base` exclusion rule, by contrast, was **correct but missing** from
> the implementation — a privilege-escalation bug, now fixed and retained as a normative
> obligation below. See the design note at the end of this section.

The transmitted `AccessControlContext` is the remote caller's **reducing** domain set:
codebase identities **only, with no principals**. It is the *subtractive* half of the
two-gate workload-authorisation model — the permission ceiling that reduces the
dispatched call. The *additive* workload identity is supplied at the receiver by
stamping the principals of the authenticated mTLS `RemoteSubject` onto every
reconstructed domain; **principals are never carried on this wire.** (Contrast the
user-identity path, §7.1: `UserSubject` principals and their raw JWTs *are* carried and
independently verified at the receiver.)

```asn1
-- Codebase identity of one reducing domain. NO principals, NO permissions.
-- Arms are IMPLICIT (§4.6): NULL/SEQUENCE types, so IMPLICIT tagging of a CHOICE
-- alternative is legal (X.680 §31.2.7 forbids it only for CHOICE/ANY alternatives
-- without an explicit tag, which is not the case here — each arm has its own [n]).
ReducingDomainRecord ::= CHOICE {
    -- A genuinely null-CodeSource domain at the sender (dynamic proxy, lambda,
    -- bootstrap). It is a real reducer; dropping it would ELEVATE authority.
    -- Reconstructed codebase-less + principal-bearing -> matches principal-only grants.
    nullCs      [0] IMPLICIT NULL,

    -- A DirtyChai java.security.DigestCodeSource: self-describing codebase identity
    -- pinned by content hash. Reconstructed verbatim; the digest is re-verified later,
    -- at policy/class-load time via DigestGrant -- NOT in the codec.
    digest      [1] IMPLICIT DigestCodeSourceRecord,   -- see §7.3

    -- Any other CodeSource that carries a location URL.
    url         [2] IMPLICIT UrlCodeSourceRecord
}

UrlCodeSourceRecord ::= SEQUENCE {
    locationUri     UTF8String,                                              -- RFC 3986; locator
    certificates    SEQUENCE SIZE(0..maxCerts) OF OCTET STRING (SIZE(1..maxCertLen)) OPTIONAL -- each = X509Certificate.getEncoded(), opaque & verbatim (§3.8)
}

AccessControlContextRecord ::= SEQUENCE {
    -- ORDER-SIGNIFICANT (§3.8): captured domain order is preserved end to end.
    -- EVERY reducing domain is transmitted inline; there is no verifiable/anonymous
    -- split and no separate count of suppressed domains.  The ONE exclusion is the
    -- platform jrt:/java.base module domain (see the java.base security note below):
    -- the encoder MUST drop it and the decoder MUST refuse to reconstruct it.
    domains     SEQUENCE SIZE(0..maxDomains) OF ReducingDomainRecord     -- §4.5
}

DigestValue ::= SEQUENCE {
    algorithm   AlgorithmIdentifier,
    digest      OCTET STRING (SIZE(1..maxDigestLen))
}
```

**As-built byte framing (`RemoteContextCodec` — transitional; documents the current
transport only).** Exactly one of the two encodings in this section is normative for
any given conformance claim: an implementation of **this standard's DER format**
implements the `AccessControlContextRecord` ASN.1 module above; the byte framing
below documents the *as-built* encoding that rides the proxy's injected
`ObjectOutput`/`ObjectInput` today (DER under a DER-exported proxy, JOSS otherwise)
and is superseded when the invocation envelope migrates at Tier 0 (§5.4). It is
retained so the two can be diffed during migration; it is not a second conformance
target. The as-built stream is decoded in its own isolated codec stream (no shared
decode state, handle table, or DoS budget with the application arguments):

```
int   domainCount                       -- 4B BE, 0..4096 (MAX_DOMAINS)
repeat domainCount:
  byte kind                             -- 0 = NULL_CS, 1 = DIGEST, 2 = URL
    DIGEST : utf uri; utf algorithm; object digest(byte[] <=512); certs
    URL    : utf location;                                        certs
    NULL_CS: --
certs := int n(0..100); { object der(byte[] <=65536) } * n
```

**Notes:**
- **Identity is stamped, not asserted.** The receiver builds each domain as a value-equality
  `ProtectionDomain` (DirtyChai `DomainIdentity`) with the real `CodeSource` (or null),
  **no static permissions** (so the server's policy alone decides grants), and the
  authenticated worker principals — which come from the verified mTLS connection, never the
  wire. Value equality is load-bearing under virtual threads: N callers sharing a codebase +
  principal set produce one *equal* reducing `AccessControlContext`, so it deduplicates to a
  single entry in the ACC cache and the `CombinerSecurityManager` permission-result cache
  (one policy evaluation, not N). A plain identity-equality `ProtectionDomain` — reserved for
  ClassLoader domains — defeats that dedup; reconstructing with one was a virtual-thread
  scaling bug, fixed alongside `isJavaBaseModule`.
- **DoS bounds are part of the contract:** `maxDomains = 4096`, `maxCerts = 100`,
  `maxDigestLen = 512`, `maxCertLen = 65536` (§4.5). A non-JVM decoder MUST enforce the
  same ceilings.
- **Why every domain travels.** A null-CodeSource domain is a genuine reducer; omitting
  it — as an earlier "domain-stripping" serializer did, and as a verifiable-vs-`anonCount`
  split would for unverifiable domains — is an implicit privilege escalation. The
  as-built codec therefore transmits all reducing domains inline and never synthesises
  anonymous placeholders; the `anonCount`/placeholder machinery is unnecessary. (The
  `jrt:/java.base` exclusion in the next note is the one deliberate omission — and for
  the opposite reason: that domain is *not* a reducer.)
- **`jrt:/java.base` MUST be excluded (security).** The platform `java.base` module
  domain is always fully privileged (`AllPermission`), carries native code, and is
  unstamped (no content digest). It is therefore not a reducer, and reconstructing it
  with the remote worker principals would inherit the receiver's unconditional platform
  grant — a privilege escalation. The **encoder MUST drop** any `jrt:/java.base` domain,
  and the **decoder MUST refuse** to reconstruct one received from a malicious or
  pre-fix peer (defence in depth). Other `jrt:` module domains are retained — they are
  not necessarily fully privileged. Implemented in `RemoteContextCodec.isJavaBaseModule`
  (applied in both `marshal` and `unmarshal`); this rule was missing before v0.12 (a bug).

**Design note — withdrawn from the earlier (unimplemented) draft:**
- `DomainIdentityRecord.principals` — withdrawn. No principals travel on this wire; the
  receiver stamps authenticated mTLS principals instead.
- `verifiableDomains` + `anonCount` split and "anonymous placeholder domains" —
  withdrawn. Every reducing domain is transmitted inline, discriminated by `kind`.
- `jrt:/java.base` exclusion — **retained and now enforced** (not withdrawn). The draft
  had this right; the implementation was missing it. It is now an encoder *and* decoder
  obligation (see the security note above). Only the `anonCount`/anonymous-placeholder
  *machinery* that the draft wrapped around it is withdrawn.

### 7.3 Code Identity: DigestCodeSourceRecord  **[RESOLVED — confirmed against `DigestCodeSource.java`]**

> **Authority classification (governing principle, §7.5).** `DigestCodeSourceRecord`
> **MAY remain structured DER.** Its trust does **not** derive from its raw decoded
> fields: the record is only a *codebase identity*, and the digest it carries is a
> claim the receiver treats as **unverified** until it is checked locally against code
> that is present (or being loaded) anyway — see the **verification policy** below.
> Forging the fields does not forge trust: a decoded `DigestCodeSourceRecord` is only
> an assertion; it grants nothing until a `DigestGrant` matches it against a real,
> locally-known `DigestCodeSource.getDigest()` (at policy / class-load time — NOT in
> the codec, §7.2). This is the "trust-from-a-digest-compared-against-known-good" case
> the §7.5 principle admits as safe for structured DER, in contrast to
> `PermissionGrant` (whose decoded state *is* the authority) — **provided** the digest
> check never itself triggers a download (the trap the verification policy forecloses).

```asn1
DigestCodeSourceRecord ::= SEQUENCE {
    locationUri     UTF8String,          -- RFC 3986; locator, not trust anchor
    -- [0] IMPLICIT context tag (§4.5 distinct-tag rule): untagged, this SEQUENCE OF
    -- would collide with the DigestValue SEQUENCE that follows (both tag 0x30).
    certificates    [0] IMPLICIT SEQUENCE SIZE(0..maxCerts) OF OCTET STRING (SIZE(1..maxCertLen)) OPTIONAL,  -- each = X509Certificate.getEncoded(), opaque & verbatim (§3.8)
    digest          DigestValue
    -- equality/identity is (uri, certs, algorithm, digestBytes) per DigestCodeSource
    -- a plain CodeSource (no digest) is a DISTINCT identity and MUST NOT be
    -- representable as a DigestCodeSourceRecord with an absent digest.
}
```

**[RESOLVED]** Confirmed against `java.security.DigestCodeSource` (DirtyChai
`src/java.base/.../java/security/DigestCodeSource.java`). Its `writeExternal` field set
and identity are exactly what this record models:
- **Identity is `(uri, certificates, digestAlgorithm, digest)`** (`equals`, source): the
  record's four fields correspond one-for-one. A plain `CodeSource` (no digest) is a
  distinct identity and is not representable here.
- **`digestAlgorithm`** is one of the source's `ALLOWED` set — `SHA-256`, `SHA-384`,
  `SHA-512`, `SHA-512/256`, `SHA3-256`, `SHA3-384`, `SHA3-512` — matching the §4.3
  `AlgorithmIdentifier` allow-list (`DigestValue.algorithm`).
- **Bounds match §4.5 exactly** (source constants): `MAX_CERT_COUNT`=100 (`maxCerts`),
  `MAX_CERT_BYTES`=64 KiB (`maxCertLen`), `MAX_DIGEST_BYTES`=512 (`maxDigestLen`). The
  source stream also enforces `count ≥ 0` and per-cert `length ≥ 0`; the schema `SIZE`
  bounds subsume these.
- **Cert-type tag.** `writeExternal` writes, per certificate, `getEncoded()` **and**
  `cert.getType()`, and `readExternal` **rejects any type but `"X.509"`**. Since the record
  already fixes the certificate as an X.509 `OCTET STRING` (opaque octets, below), the
  per-cert type string is redundant on the DER wire and is dropped; a decoder treats every
  `certificates` element as X.509 DER. **[RATIFIED — RL-JGDMS-0133, 2026-11-20, freeze
  decision 16]** It carries no identity information the digest/URI don't already fix.

Remaining field-encoding confirmations (unchanged, now source-backed):
- Certificate encoding (**NORMATIVE**): each certificate is an opaque `OCTET STRING`
  holding the exact bytes of `X509Certificate.getEncoded()`, preserved verbatim and
  never parsed-and-re-encoded (§3.8 opaque-octet carve-out). The earlier
  `OF Certificate` (inline X.509 type) form is **withdrawn**: it would invite a
  conforming decoder to parse and re-encode the certificate, and a non-strict-DER
  certificate would then fail its own digest. Order within the `SEQUENCE` is the
  certificate-path order and is order-significant (§3.8) — never sorted or deduplicated.
- The DOS bounds (`maxCerts`=100, `maxCertLen`=64KiB, `maxDigestLen`=512 — §4.5;
  merged with the §7.2 `UrlCodeSourceRecord` certificate-path bounds, since both are
  the same logical ceiling) become schema `SIZE` constraints so a non-JVM decoder
  enforces them identically.
- Whether the `httpmd:` URL form is represented as `locationUri` with the digest in
  the fragment, or normalised into the explicit `digest` field. **Recommendation:**
  normalise into the explicit field; the `httpmd:` fragment was an in-band trick
  precisely because Java serialization had no explicit slot — DER does.

#### 7.3.1 Verification policy (NORMATIVE — RATIFIED Peter, 2026-07-06)

A `DigestCodeSourceRecord` transmits a digest *claim*. When and how that claim is
verified is security-critical: a naive "always re-verify the digest against the real
code" is a **trap**, because obtaining the code to hash it may itself trigger a
network download. The following rules are normative for every conforming
implementation.

**The `unverified` state and its wire treatment.** `java.security.DigestCodeSource`
carries a field **`private transient boolean unverified`** (accessor
**`public boolean unverified()`** — "returns true if the digest hasn't been
verified"; note the *inverted* sense: `unverified == true` means NOT yet verified).
The flag is **`transient`: it does NOT travel on the wire** (it is absent from
`writeExternal`/`readExternal`), and there is no corresponding field in
`DigestCodeSourceRecord` above. This is deliberate and REQUIRED:

- **The verified/unverified state is the receiver's LOCAL determination and MUST NOT
  be trusted from the wire.** A peer could forge "verified"; a wire-asserted verified
  flag MUST NOT be believed. The flag therefore **does not travel**. (Were any future
  revision to carry it, a conforming decoder MUST ignore it and reset it — but the
  ratified form is *not-carried*.)
- **Secure default: a decoded `DigestCodeSource` is UNVERIFIED.** On every
  reconstruction path the receiver MUST set `unverified = true` (digest hasn't been
  verified) regardless of any value that might arrive. This matches the source
  exactly: both the transmitted-digest constructor
  (`DigestCodeSource(uri, certs, algorithm, digest)`) and the `readExternal` path set
  `unverified = true`; only the constructors that *compute* the digest from real bytes
  leave it `false`. A "verified" claim is authority-adjacent and, per the §7.5
  governing principle, must not be reconstituted from wire fields.

**Reconstruct by direct field-set, never by re-computation or re-download.** The
decoder MUST reconstruct the `DigestCodeSource` by **directly setting the transmitted
digest field** (the `readExternal` / `(uri, certs, algorithm, digest)` path). It MUST
NOT route reconstruction through any URL-taking constructor or code path that calls
`computeDigest` (i.e. that fetches `locationUri` and hashes it). Decode-time
re-computation is a re-download / TOCTOU landmine: it fetches attacker-influenced
bytes at decode time and the fetched bytes may differ from those the digest was
computed over. Decode transmits and stores the digest; it never recomputes it.

**Lazy verification — never download solely to verify (REQUIRED).**

- A receiver **MUST NOT download code SOLELY to verify** a `DigestCodeSourceRecord`'s
  digest. Verify-by-download is a **new security threat** introduced by the record
  itself: a peer that can send records could otherwise trigger arbitrary code
  downloads, traffic amplification, or TOCTOU races just by sending crafted records,
  with no other authority.
- The receiver **MUST verify the digest ONLY when the code is EITHER (a) already
  present on the local machine, OR (b) about to be downloaded ANYWAY because it is
  being loaded** for execution. Verification **piggybacks** on a load that is
  happening regardless of the record; it is **never** a download-initiated-to-verify.
- Until such a load occurs, the decoded `DigestCodeSource` simply remains
  `unverified() == true`. It confers no authority in that state: a `DigestGrant`
  (§7.2/§7.5) matches only against a domain whose `DigestCodeSource` is present and
  whose digest has been established locally, so an unverified record grants nothing.
  There is no correctness pressure to verify eagerly, and eager verification would
  reintroduce the download-to-verify threat.

This policy is consistent with §8 (the authenticated `CodebaseAccessor` is the *only*
code-download channel and is driven by a *load*, never by a bare identity record) and
with the acyclic/fail-secure decode discipline (§3.7, principle 6): decoding a
`DigestCodeSourceRecord` performs **no** network I/O.

### 7.4 SCAP Data Objects  **[RESOLVED — field lists confirmed against the `@AtomicSerial` classes]**

Field lists confirmed against the live `@AtomicSerial` classes in
`au.net.zeus.jgdms.api.codebase` (jgdms-platform): `AnalysisRequest`,
`JarAnalysisReport`, `RegistryVerdict`, `CrashReport`. **There is no `SignedVerdict`
class** — "SignedVerdict" in prior drafts was the generic *signed-object* concept; the
concrete signed types (`JarAnalysisReport`, `RegistryVerdict`, `CrashReport`) each carry
their signature **inline** as a `byte[]` field rather than wrapping a separate
`SignedObject`. These are signature-bearing (except `AnalysisRequest`), which is exactly
why DER (canonical) rather than BER is mandatory — the signed octets must be reproducible
across implementations.

> **Authority classification (governing principle, §7.5).** All four SCAP types **MAY
> remain structured DER.** Their trust derives from a **verified signature or a
> re-computed content hash**, not from raw decoded fields:
> - `JarAnalysisReport` (`engineSignature`), `RegistryVerdict` (`signature`), and
>   `CrashReport` (`signature`) each carry a `byte[]` signature over their own content;
>   the verifier checks it against the engine / registry / Phoenix public key. Forging
>   any field — including `JarAnalysisReport.declaredPermissions` (a `String[]` of
>   *permission strings*, which look authority-bearing) — breaks the signature, so the
>   forgery is caught. The permission strings are **not** an authority the receiver
>   grants by deserializing them; they are a signed *claim* the verifier checks, then
>   feeds through the normal policy path. This is the signature-backed safe case.
> - `AnalysisRequest` is **unsigned**, but its `check(GetArg)` **re-hashes the
>   unpacked jar and rejects a `contentHash` that does not match** (source:
>   `AnalysisRequest.check` / `sha256Hex`), so its integrity is self-verifying — a
>   forged `contentHash` or tampered `packedJarBytes` is rejected at construction.
>
> None of these has the `PermissionGrant` property (decoded state == authority
> conferred without a further check), so none requires the §7.5 string-reparse
> treatment. `declaredPermissions` is the one to keep an eye on: it stays structured
> **only because it is under the engine signature**; were it ever carried unsigned it
> would fall under the §7.5 principle. **[RATIFIED — RL-JGDMS-0133, 2026-11-20, freeze
decision 14: `declaredPermissions` stays structured DER because the engine signature covers
it.]**

**Confirmed serial forms (source):**

```asn1
-- AnalysisRequest.serialForm(): packedJarBytes byte[], contentHash String,
-- originalUri String, maxBfsDepth int. Unsigned; contentHash self-verified.
AnalysisRequest ::= SEQUENCE {
    packedJarBytes  OCTET STRING,        -- Pack200-compressed; SIZE bound: see note
    contentHash     DigestValue,         -- SHA-256 of RAW (unpacked) bytes; re-verified in check()
    originalUri     UTF8String,          -- traceability only
    maxBfsDepth     INTEGER (0..MAX)
}

-- JarAnalysisReport.serialForm(): contentHash String, classNames String[],
-- classResults ClassAnalysisResult[], engineSignature byte[],
-- declaredPermissions String[], codebaseUrls String[]. Engine-signed.
JarAnalysisReport ::= SEQUENCE {
    contentHash          DigestValue,
    -- ORDER-SIGNIFICANT (§3.8): classNames[i] pairs with classResults[i].
    classNames           SEQUENCE (SIZE(0..maxCollection)) OF UTF8String,
    classResults         SEQUENCE (SIZE(0..maxCollection)) OF ClassAnalysisResult,
    engineSignature      OCTET STRING,   -- DER signature over the signed TBS (§7.4.1)
    -- declaredPermissions: textual policy-permission strings, SIGNED (safe structured);
    -- fed to the policy parser downstream, not granted by decoding (see classification).
    declaredPermissions  SEQUENCE (SIZE(0..maxCollection)) OF UTF8String,
    -- locations only; the trust key is contentHash, not a URL (RL-JGDMS-0253).
    -- A digest inside one of these URLs is not a key of the report
    -- ([PROPOSED - operator] key rule, below).
    codebaseUrls         SEQUENCE (SIZE(0..maxCollection)) OF UTF8String
}

-- ClassAnalysisResult.serialForm(): className String, clinitVerdict ClinitVerdict,
-- atomicVerdict AtomicSerialVerdict, constrainableProxyVerdict
-- ConstrainableProxyVerdict, blockingCallPath String[], cycleParticipants String[].
-- A declared enum field is written as the UTF8String of its Java constant name.
ClassAnalysisResult ::= SEQUENCE {
    className                  UTF8String,    -- internal binary name; equals the paired classNames[i]
    clinitVerdict              UTF8String,    -- ClinitVerdict constant name
    atomicVerdict              UTF8String,    -- AtomicSerialVerdict constant name
    constrainableProxyVerdict  UTF8String,    -- ConstrainableProxyVerdict constant name
    blockingCallPath           SEQUENCE (SIZE(0..maxCollection)) OF UTF8String,
    cycleParticipants          SEQUENCE (SIZE(0..maxCollection)) OF UTF8String
}

-- RegistryVerdict.serialForm(): codebaseUrls String[], verdict VerdictType,
-- timestamp long, signature byte[]. Registry-signed.
RegistryVerdict ::= SEQUENCE {
    -- A verdict is keyed by the code's digest, not by a URL (RL-JGDMS-0253).
    -- This record has no digest field, so the digest travels inside a URL:
    -- the content address urn:sha256:<hex>, or an httpmd URL (the digest is
    -- appended to the URL). Which URL forms carry a key, and what a record
    -- with no key means, is the [PROPOSED - operator] key rule, below.
    codebaseUrls  SEQUENCE (SIZE(0..maxCollection)) OF UTF8String,
    verdict       UTF8String,            -- VerdictType constant name
    timestamp     INTEGER,               -- epoch-millis (long), consistent with §7.6 Date
    signature     OCTET STRING           -- DER signature over the signed TBS (§7.4.1)
}

-- CrashReport.serialForm(): codebaseUrls String[], exitCode int, incarnation long,
-- stderrSummary String, signature byte[]. Phoenix-signed.
CrashReport ::= SEQUENCE {
    -- A condemnation is keyed by the code's digest, not by a URL (RL-JGDMS-0253).
    -- This record has no digest field; see the RegistryVerdict comment above and
    -- the [PROPOSED - operator] key rule, below.
    codebaseUrls   SEQUENCE (SIZE(0..maxCollection)) OF UTF8String,
    exitCode       INTEGER,
    incarnation    INTEGER,              -- long
    stderrSummary  UTF8String,
    signature      OCTET STRING          -- DER signature over the signed TBS (§7.4.1)
}

-- Generic signed-object form (available; the as-built classes do NOT use it — see note).
SignedObject ::= SEQUENCE {
    tbs         OCTET STRING,            -- the DER-encoded to-be-signed content
    signature   SEQUENCE {
        algorithm   AlgorithmIdentifier,
        value       OCTET STRING
    }
}
```

**Codebase trust is keyed by digest, not by URL (RL-JGDMS-0253, 2026-11-29).** In these
records a URL names a **location** only: where a codebase was fetched from. A URL is never
the key of a trust decision, a verdict or a condemnation. Those are keyed by the code's
**digest**, and the verdict registry stores and looks up verdicts and condemnations by
digest. For `JarAnalysisReport` the digest is the `contentHash`. For the `httpmd:` URL form
the digest is appended to the URL, so the URL carries the digest while still serving only
as the location. The reason is §8.1: the same URL can serve different bytes, so a verdict
keyed by URL would attach to a name and not to an artifact. The ruling changes no field and
no byte of any record.

The ruling does not say which digest is the key, which algorithms may be used, or what a
record with no digest means. Until those three points are fixed, the rule does not fail
closed: the `httpmd:` handler accepts any `MessageDigest` name, `md5` included; a
`JarAnalysisReport` can carry a `contentHash` and an `httpmd:` digest at once; and
`RegistryVerdict` and `CrashReport` have no digest field at all. The JFR `PinningReport`
(`reportPinning`, built by `JfrTelemetryServiceImpl`) is not a §7.4 record, but it also
carries only `codebaseUrls`. The rule below fixes all three points. It is normative and the
operator has not ruled it, so it is marked **[PROPOSED - operator]** and listed in §10,
item 22.

**`VerdictType` constants (RL-JGDMS-0271, 2026-11-29).** The constants are `COMPLIANT`,
`NON_COMPLIANT` and `INCONCLUSIVE`. They replace `SAFE`, `DANGEROUS` and `INCONCLUSIVE`.
The rename was made before the 1.0 freeze and carries no alias, because the constant name
is what `RegistryVerdict.verdict` carries and signs (§7.4.1). Source before the verdict-rename
merge into trunk, including `66ab63b67` (the pin of the "As built" paragraph below), uses the old
names. RL-JGDMS-0271 rules that a condemnation of a digest is a separate state and not a
`VerdictType` value. As built, a condemnation (crash report, pinning report or URL
condemnation) is still published as `NON_COMPLIANT`; naming and modelling the separate state
is a separate change that has not been made.

**Upgrade consequence of the rename (read from the recovery path; no pre-rename log was
run).** The verdict registry persists `VerdictType` by name through Java serialization in its
`ReliableLog`. A log written before the rename names `SAFE` or `DANGEROUS`, cannot be recovered,
and stops the registry from starting. The only way forward is to discard the log, which also
discards the persisted condemnations. After the upgrade, re-register the engines and re-file
the condemnations; until then a digest that a crash report had condemned can regain
`COMPLIANT` from a fresh quorum. SCAP had not been released at the rename, so no such log is
expected outside development and test deployments.

A `COMPLIANT` verdict is not a guarantee against malicious code: SCAP is meant to catch
vulnerabilities that unintended developer error creates, and defence against deliberately
malicious code is the job of system isolation (RL-JGDMS-0270).

> **Proposed key rule [PROPOSED - operator].**
>
> 1. **The key.** The key of a verdict or a condemnation is a digest over the raw
>    (unpacked) jar bytes, under an algorithm in the §4.3 allow-list. The verifier computes
>    that digest itself, from the bytes it is about to load. A digest stated by a URL or by
>    a record is a claim: the verifier compares it with the computed value and never uses it
>    in place of the computed value.
> 2. **Where the key is carried.**
>    - `JarAnalysisReport`: the key is `contentHash`. Its `codebaseUrls` are locations, and
>      a digest inside one of them is not a key of the report.
>    - `RegistryVerdict`, `CrashReport` and `PinningReport`: the key is the digest that
>      `codebaseUrls` carries. Two URL forms carry a digest: the content address
>      `urn:sha256:<hex>`, and an `httpmd:` URL whose digest algorithm is in the §4.3
>      allow-list.
>    - Every other URL carries no key. An `httpmd:` URL whose algorithm is outside the
>      allow-list (`md5`, `sha1`, and so on) carries no key.
> 3. **Binding, by valence.**
>    - A `COMPLIANT` verdict binds exactly one key, as built (`bindsContentHash` requires exactly
>      one URL): its `codebaseUrls` has exactly one entry and that entry carries a key. A
>      `COMPLIANT` verdict with no key, with a keyless entry, or with more than one entry
>      **binds no artifact**.
>    - A condemnation whose entries all carry keys condemns each of those keys.
>    - A condemnation with any keyless entry: the operator chooses. Either the registry
>      rejects it, or it keeps the URL association as a deny-only measure.
> 4. **The default is "not `COMPLIANT`".** A record that binds no artifact MUST NOT be applied as
>    `COMPLIANT` to any code. The absence of a verdict for a digest is not `COMPLIANT`, and neither
>    is a verdict name the verifier does not know. `COMPLIANT` is applied only when the signature
>    verifies, the verdict name is exactly `COMPLIANT`, and the record's key equals the digest
>    the verifier computed.
> 5. **Condemnations.** A condemnation needs a key too. The party that reports a crash
>    (`VerdictRegistryImpl.reportCrash`) or a pinning event
>    (`VerdictRegistryImpl.reportPinning`, with the `PinningReport` built by
>    `JfrTelemetryServiceImpl`) MUST state the key of the code it condemns. A
>    `CrashReport`, `PinningReport` or `NON_COMPLIANT` verdict with a keyless entry is the case
>    that point 3 leaves to the operator.
>
> **Scope.** The rule applies on the verdict path: where a verifier asks a verdict registry
> about the jar it is about to load. When no registry is configured, `resolve()` loads code
> with no verdict check, gated only by BootstrapPermission and per-jar digest grants when server principals are pinned (`PreferredProxyCodebaseProvider.java:2239-2376`), and the rule does
> not reach that case.

**Why this form.** The shortest rule that fails closed is: the key is an allow-listed
digest of the raw jar bytes; a digest outside the allow-list keys nothing; a record with no
key is never `COMPLIANT`. Points 1, 3 and 5 go further, for these reasons.

- Point 1 makes the verifier's own measurement the key. A digest read from a URL was
  written by whoever wrote the URL.
- Point 3 answers "which of two digests is the key" for `COMPLIANT`: a `COMPLIANT` verdict binds
  exactly one key, so the question never has to be answered. It also keeps a plain URL out
  of a keyed `COMPLIANT` record, where an implementation could read it as a second, URL-keyed
  statement. A condemnation may name several keys, and each is condemned.
- Point 5 stops a condemnation attaching to a name. Without it, a crash report or a
  pinning report with no digest is either stored under a URL, which the ruling excludes, or
  dropped without a trace.

**As built (trunk `66ab63b67`; read in this pass, nothing was run).** `COMPLIANT` verdicts
already bind exactly one `urn:sha256` key, while URL-keyed condemnations exist on the crash
and pinning paths. The registry issues a hash-keyed `COMPLIANT` verdict with the single entry
`urn:sha256:<hex>`. The client accepts it only if that entry is its whole URL set and the
hash is the one the client computed, and the client refuses the codebase when the registry
has no verdict for that hash. When no registry is configured, `resolve()` loads code with
no verdict check (Scope, above). Point 2 for `httpmd:`, the keyless-condemnation case of
point 3, and point 5 are **not** what the code does today: `reportCrash` and
`reportPinning` store `NON_COMPLIANT` under the URL set, and the stores and listeners listed in
§10, item 22 hold it by that key. No `src/main` code constructs a `CrashReport` today (a
search for `new CrashReport(` finds only tests).

**Signature TBS = canonical DER of the signed fields (RATIFIED Peter, 2026-07-06).**
Each signed SCAP record carries its signature **inline** as a `byte[]` field
(`engineSignature` / `signature`) *alongside* the signed fields, not in a separate
`SignedObject` envelope. Its **TBS (to-be-signed) content is the canonical DER of the
record's signed fields, with the signature field itself excluded** — i.e.
`DER(SEQUENCE { …the record's non-signature fields, in the order below… })`, computed
once by the signer and reconstructed identically by the verifier (the
record-level-signature rule of §7.4.1, same as §7.7.7 multicast — **not** the
explicit-`tbs`-`OCTET STRING` wrapper). The `SignedObject` type above is retained as an
**optional generic form** a future signer MAY use, but is not the shape the SCAP
classes emit.

**Per-record TBS field coverage (NORMATIVE — signature field excluded from its own TBS):**

| Record | Signed fields (the TBS `SEQUENCE`, in order) | Excluded (not in TBS) | Signer key |
|---|---|---|---|
| `JarAnalysisReport` | `contentHash`, per-class results (`className` + `clinitVerdict` + `atomicVerdict` + `constrainableProxyVerdict` + `blockingCallPath` + `cycleParticipants`), `declaredPermissions`, `codebaseUrls` | `engineSignature` | engine key |
| `RegistryVerdict` | `codebaseUrls`, `verdict`, `timestamp` | `signature` | registry key |
| `CrashReport` | `codebaseUrls`, `exitCode`, `incarnation`, `stderrSummary` | `signature` | Phoenix key |

**TBS definitions (NORMATIVE — a peer implements the signature input from these alone).**
Each TBS is the canonical DER of the `SEQUENCE` below; the signature field is not part
of it. Every `SEQUENCE OF` keeps its stored element order and is never re-sorted (§3.8).

```asn1
JarAnalysisReportTBS ::= SEQUENCE {
    contentHash          UTF8String,      -- the SHA-256 hex String carried by the record
    classResults         SEQUENCE OF SEQUENCE {   -- one per class; element i is classNames[i]
        className                  UTF8String,    -- classNames[i]
        clinitVerdict              UTF8String,    -- ClinitVerdict constant name
        atomicVerdict              UTF8String,    -- AtomicSerialVerdict constant name
        constrainableProxyVerdict  UTF8String,    -- ConstrainableProxyVerdict constant name
        blockingCallPath           SEQUENCE OF UTF8String,
        cycleParticipants          SEQUENCE OF UTF8String
    },
    declaredPermissions  SEQUENCE OF UTF8String,
    codebaseUrls         SEQUENCE OF UTF8String
}

RegistryVerdictTBS ::= SEQUENCE {
    codebaseUrls  SEQUENCE OF UTF8String,
    verdict       UTF8String,             -- VerdictType constant name
    timestamp     INTEGER                 -- epoch-millis (long)
}

CrashReportTBS ::= SEQUENCE {
    codebaseUrls   SEQUENCE OF UTF8String,
    exitCode       INTEGER,
    incarnation    INTEGER,               -- long
    stderrSummary  UTF8String
}
```

- An enumeration in a TBS is the `UTF8String` of its Java constant name, never its
  ordinal: the signed octets do not depend on the declaration order of the enum.
  Because the constant name is what is signed, a constant of `ClinitVerdict`,
  `AtomicSerialVerdict`, `ConstrainableProxyVerdict` or `VerdictType` MUST NOT be
  renamed, since a rename makes every stored signature over the old name fail to verify.
  The rule holds from the 1.0 freeze. `VerdictType` was renamed once before it, `SAFE` to
  `COMPLIANT` and `DANGEROUS` to `NON_COMPLIANT` (RL-JGDMS-0271); SCAP is unreleased
  (§10, item 6), so no signature over an old name needs to verify.
- The per-class `className` in `JarAnalysisReportTBS` is `classNames[i]`. A
  `ClassAnalysisResult` whose own `className` differs from the paired `classNames[i]`
  is rejected (at construction and on decoding), so no unsigned name is carried. A
  verifier MUST also reject a report whose `classNames` contain a duplicate. A report
  whose `classNames` and `classResults` differ in length is rejected too: an unpaired name
  would be an unsigned name. (The code already rejects it, `JarAnalysisReport.check`,
  trunk `66ab63b67`; this sentence records that rule, it does not add one.)
- RL-JGDMS-0197: every field a signed record carries is covered by its signature, so an
  altered `ClassAnalysisResult` field cannot pass signature verification. Enumerations are
  signed by name (decisions board, 2026-11-20, freeze decision 7), so a reordered enum
  declaration does not change the signed octets.

(`AnalysisRequest` is **unsigned**; its integrity is self-verifying — `check(GetArg)`
re-hashes the unpacked jar and rejects a mismatched `contentHash` — so it has no TBS
and is unchanged by this decision.)

**Clean break — no legacy TBS, no versioning (NORMATIVE rationale).** This TBS is the
**canonical DER** of the signed fields; it replaces the as-built, **non-DER**
`writeUTF`-based canonicalisation (e.g. `JarAnalysisReport.canonicalBytes()` — a
`ByteArrayOutputStream` with NUL-delimited `writeField` sections `"C"`/`"P"`/`"U"` and
sorted fields; `RegistryVerdict`/`CrashReport` have the analogous "canonical serialized
form"). Because **SCAP is UNRELEASED, this is a clean break, not a compatibility
problem:** there are **no** deployed Java-serialized (or `writeUTF`-canonical) verdicts
that must remain verifiable, so **no dual-format cutover and no signature-format
versioning are required** — the DER-canonical TBS is simply *the* signature input from
first release. (The verdict cache, keyed by the JAR content hash per STD-002, is
independent of verdict encoding and is unaffected regardless.)

> **Implementation follow-up — superseded.** An earlier draft said the SCAP classes sign
> the `writeUTF` `canonicalBytes()`; the normative TBS definitions above replace that, and
> all three classes sign and verify the canonical DER TBS.

#### 7.4.1 Signature input (NORMATIVE)

The signed octets are the bytes of the `tbs` `OCTET STRING` exactly as they appear in
the `SignedObject`. The signer encodes the to-be-signed content to canonical DER
**once**, places those bytes in `tbs`, and signs them. The verifier reads the `tbs`
`OCTET STRING` off the wire and verifies the signature against the received bytes
**without re-encoding them** — it MUST NOT decode `tbs` into its fields and
re-serialise before verifying. Any certificate, `Name`, or nested signature inside
`tbs` is itself opaque octets (§3.8) and is likewise never re-encoded. Carrying `tbs`
as an explicit `OCTET STRING` (rather than an inline `SEQUENCE` the verifier must
rebuild) is what guarantees byte agreement between signer and verifier: a single
non-strict-DER embedded value cannot change the signed bytes, so it cannot break an
otherwise-valid signature. The same rule governs record-level signatures that carry no
`tbs` wrapper (§7.7.7): the signature input is `DER(preceding-fields-as-a-SEQUENCE)`,
computed once by the signer and verified against the SEQUENCE reconstructed from the
received fields.

### 7.5 Policy: PermissionGrant / DigestGrant  **[RATIFIED (Peter, 2026-07-06)]**

Grants do travel the wire (via `RemotePolicyProvider` `replace()` / push updates, and
`DynamicPolicyProvider` `Security.grant()`). **They are NOT marshalled as a structured
DER record.** They are carried as their **textual policy-grant form** (STD-004 policy
syntax) and **re-parsed on deserialization through the trusted policy parser** — the
receiver reconstructs the grant's authority by parsing text, never by reconstituting a
grant object from wire-controlled serialized fields.

```asn1
-- A grant is carried as its STD-004 textual policy-grant form, re-parsed by the
-- vetted policy parser on the receiver. There is NO per-field DER grant record.
PermissionGrantTextForm ::= UTF8String
```

**Security rationale (NORMATIVE).** A `PermissionGrant`/`DigestGrant` is an
**authority-bearing** object: its deserialized state *is* the authority it confers.
Directly deserializing such an object from wire-controlled fields is a security
vulnerability — a peer could hand over a grant with forged fields (authority forgery /
gadget vector). The receiver **MUST** reconstruct the grant's authority by parsing a
textual representation through the vetted policy parser, and **MUST NOT** reconstitute
it from serialized object state.

This mirrors the implementation exactly: `PermissionGrant` (jgdms-platform,
`org.apache.river.api.security.PermissionGrant`) **deliberately does not implement
`Serializable` "for security reasons"** and forces subclasses through the
Serialization *Builder* Pattern; `DigestGrant.readObject` throws
`InvalidObjectException` and `writeReplace()` emits a builder template. The wire form
here is the language-neutral analogue of that builder: a text the trusted parser
vets, not an object graph the decoder trusts.

**Governing principle (NORMATIVE — applies across §7):** *a type whose deserialized
state is itself the authority (permissions, policy grants) MUST travel as a re-parsed
textual form, never as a directly-deserialized authority object.* A type whose trust
instead derives from a **verified signature or a digest compared against a known-good
value** — not from its raw decoded fields — MAY remain structured DER, because forging
the fields does not forge the trust (the signature/digest check catches it). Each §7
type is classified on this basis; see the §7.6 `Permission` row and the §7.3/§7.4
authority-classification notes.

### 7.6 Substituted Standard Types

`AtomicMarshalOutputStream.replaceObject()` substitutes a fixed set of standard JDK
types with dedicated `Serializer` classes, because their default Java serialization
is either unsafe (gadget surface) or not decodable by the `@AtomicSerial` subset. On
the read side these decode into immutable, validated carriers that an `@AtomicSerial`
constructor consumes via `GetArg` and then discards — they never become object fields
directly. Any of these types can appear as a field value inside a transmitted
`@AtomicSerial` object, so each needs a canonical DER form a non-JVM participant can
produce and consume identically.

**Collections are NOT in this catalogue.** The output stream substitutes `Map`,
`Set`, and `Collection` with `MapSerializer`/`SetSerializer`/`ListSerializer`, but
under §3.8 these collapse into a native, bounded `SEQUENCE OF` — the carrier's two
jobs (DOS bounding, immutability) are subsumed by the schema `SIZE` constraint and
DER's read-only decoded structure. There is therefore **no `MapSerializer`,
`SetSerializer`, or `ListSerializer` wire type.** A collection-valued field is:
(These six productions are also the `canonicalCollection`/`orderedCollection`
payload types wrapped by the `Any` `CHOICE`'s `EXPLICIT` collection arms — §3.12.)

```asn1
-- Collection field types, one per ordering discipline (§3.8). The discipline is
-- fixed by the declared type at schema-generation time and baked into the schema
-- wire-type token (set:/bag:/map:/orderedset:/list:/orderedmap:); the ASN.1
-- container below pins the wire TAG that goes with each token.

-- CANONICALISE (non-deterministic order) -> SET OF, universal tag 0x31,
-- octet-sorted per X.690 §11.6; a decoder MUST reject an out-of-order SET OF.
CanonicalSet      ::= SET      SIZE(0..maxCollection) OF Element                                  -- token set:  (distinct)
CanonicalMultiset ::= SET      SIZE(0..maxCollection) OF Element                                  -- token bag:  (dups permitted)
CanonicalMap      ::= SET      SIZE(0..maxCollection) OF SEQUENCE { key Element, value Element }  -- token map:  (entries octet-sorted by encoded KEY; per-entry SEQUENCE 0x30)

-- PRESERVE (deterministic order) -> SEQUENCE OF, universal tag 0x30, iterator
-- order emitted verbatim.
OrderedSetField   ::= SEQUENCE SIZE(0..maxCollection) OF Element                                  -- token orderedset: (distinct)
ListField         ::= SEQUENCE SIZE(0..maxCollection) OF Element                                  -- token list:       (dups permitted)
OrderedMapField   ::= SEQUENCE SIZE(0..maxCollection) OF SEQUENCE { key Element, value Element }  -- token orderedmap: (both containers 0x30)
-- the receiving object imposes uniqueness/null-policy at construction (§3.8)
```

Element order follows the §3.8 **deterministic-iteration-order** rule: a field whose
declared type guarantees a deterministic iteration order — the sequenced backbone
(`List`, `Deque`, `LinkedHashSet`, `LinkedHashMap`, `SortedSet`/`TreeSet`,
`SortedMap`/`TreeMap`), plus `EnumSet`/`EnumMap`, the concurrent sorted collections
`ConcurrentSkipListSet`/`ConcurrentSkipListMap`, `CopyOnWriteArrayList`, and arrays —
is emitted order-**preserved**; a type whose iteration order is non-deterministic or
unspecified (`HashSet`, `HashMap`, `ConcurrentHashMap`; the concurrent insertion/FIFO
collections `CopyOnWriteArraySet`, `ConcurrentLinkedQueue`/`ConcurrentLinkedDeque`, the
blocking queues/deques `ArrayBlockingQueue`/`LinkedBlockingQueue`/`LinkedBlockingDeque`,
`LinkedTransferQueue`, `DelayQueue`, `SynchronousQueue`; and
`PriorityQueue`/`PriorityBlockingQueue`) is octet-sorted into the §3.8 canonical order.
Preserve fields carry the `SEQUENCE OF` tag `0x30`; canonicalise fields carry the
`SET OF` tag `0x31` and MUST be in §11.6 ascending order (a decoder rejects an
out-of-order `SET OF` or the wrong container tag — §3.8). The `Properties` row below is a
**canonicalise** case (it is `Hashtable`-based, so its iteration order is
non-deterministic). The normative home for this rule is §3.8; this section only records
that collection-valued fields obey it. For preserved types, note that serialized
byte-equality is order-sensitive and (for the insertion-ordered
`LinkedHashSet`/`LinkedHashMap`) stricter than object `equals` — see §3.8.

The irreducible substituted types requiring their own DER form:

| Type | Current serializer | Proposed DER form | Status |
|---|---|---|---|
| `Byte`/`Short`/`Integer`/`Long` | boxed-primitive serializers | `INTEGER` (value-bounded) | [PROPOSED] |
| `Float`/`Double` | boxed-primitive serializers | `OCTET STRING` of IEEE-754 bits (4/8 bytes, big-endian), strict-canonical | **[RESOLVED — §7.6.2.1]** |
| `Character` | `CharSerializer` | `INTEGER` (Unicode codepoint; BMP non-surrogate) | **[RESOLVED — §7.6.2.2]** |
| `Boolean` | `BooleanSerializer` | `BOOLEAN` | [PROPOSED] |
| `Properties` | `PropertiesSerializer` | `SEQUENCE OF SEQUENCE { key UTF8String, value UTF8String }` (behavioural; unordered — canonicalise, §3.8) | **[RESOLVED — values are always `String`; see note]** |
| `URL` | `URLSerializer` | `UTF8String` = `URL.toString()` external form (locator, no DNS) | **[RESOLVED — external-form string, no URL/URI cross-normalisation; see note]** |
| `URI` | `URISerializer` | `UTF8String` = `URI.toString()` external form | **[RESOLVED — external-form string; see note]** |
| `UID` (`java.rmi.server.UID`) | `UIDSerializer` | `SEQUENCE { unique INTEGER, time INTEGER, count INTEGER }` — `unique`=int32, `time`=int64, `count`=int16 (the `UID.write` field set) | **[RESOLVED — see note]** |
| `File` | `FileSerializer` | `UTF8String` = `File.toURI().toString()` (a `file:` URI, RFC 3986 — **not** a raw platform path) | **[RESOLVED — File DOES travel, as a URI; see note]** |
| `StackTraceElement` | `StackTraceElementSerializer` | `SEQUENCE { declaringClass UTF8String, methodName UTF8String, fileName UTF8String OPTIONAL, lineNumber INTEGER }` | **[RESOLVED — matches `StackTraceElementSerializer.serialForm()`]** |
| `X500Principal` | `X500PrincipalSerializer` | `OCTET STRING` = `X500Principal.getEncoded()` — opaque & verbatim (§3.8), never re-encoded | **[RESOLVED — opaque octets; see note below]** |
| `Date` | `DateSerializer` | `INTEGER` epoch-millis (`Date.getTime()`) | **[RATIFIED (Peter, 2026-07-06) — epoch-millis `INTEGER`, not `GeneralizedTime`]** |
| `Permission` | *(none — `PermissionSerializer` DELETED 2026-06: reflective-gadget removal, JOSS engine audit)* | **NOT a structured DER type.** Either does not travel at all, or travels as its **textual string form** (`PermissionTextForm ::= UTF8String`) **re-parsed** through the trusted parser on decode | **[RATIFIED (Peter, 2026-07-06) — string-form + reparse; structured form withdrawn; see note]** |
| `Throwable` | `ThrowableSerializer` | bounded `ThrowableRecord` safe subset (name/message/stackTrace/suppressed/cause) — NO reflective reconstruction, NO `clazz`/`perm`; see below | **[RATIFIED (Peter, 2026-07-06) — safe subset; reflective path excluded]** |
| `AccessControlContext` | `RemoteContextCodec` (jgdms-jeri) | §7.2 `AccessControlContextRecord` (reducing domains, codebases only) | reconciled §7.2 |
| `Uuid` (`net.jini.id.Uuid`) | `UuidSerializer` | `OCTET STRING (SIZE(16))`, the same form as `ServiceID` (§7.7.3): the 128 bits in network byte order | **[RESOLVED — agreed by the decisions board, 2026-11-20 (freeze decision 9)]** |

**`Float` / `Double` / `Character` (strict-canonical, per §7.6.2).** The boxed
wrappers use the same canonical wire form as the primitive `float` / `double` / `char`
types: `Float`/`Double` as a fixed-width IEEE-754 `OCTET STRING` (4 / 8 bytes,
big-endian) and `Character` as a DER `INTEGER` Unicode codepoint. Canonicalisation is
symmetric — the encoder emits the canonical quiet-NaN (`0x7FC00000` /
`0x7FF8000000000000`) and `+0.0`, and the decoder *rejects* non-canonical NaN, `-0.0`
bits, wrong length, and surrogate / supplementary-plane codepoints fail-secure
(§7.6.2.1–.2). ASN.1 `REAL` is not used.

**`X500Principal` (verbatim, not re-encoded).** Although an X.501 `Name` is DER-native,
it MUST be carried as opaque octets — the exact bytes of `X500Principal.getEncoded()` —
not parsed into RDNs and re-encoded. X.500 attribute values carry a choice of string
type (`PrintableString` / `UTF8String` / the legacy `TeletexString`), and a re-encoding
pass can legitimately alter both the chosen tag and the bytes (e.g. normalising
`TeletexString` to `UTF8String`). When the `Name` sits inside a signed structure — a
SPIFFE/X.509 principal chain (§7.1), a multicast signer principal (§7.7.7), a SCAP
verdict (§7.4) — any such change breaks the signature. `getEncoded()` round-trips its
own bytes by construction; §9 requires a conformance test proving a `Name` with a
`TeletexString` AVA survives encode→decode byte-for-byte.

**`Permission` (RATIFIED 2026-07-06 — string-form, not a structured record).** The
`PermissionSerializer` was deleted (2026-06) as a reflective gadget. A
`java.security.Permission` likely need not travel the wire at all; **if** it does, it
travels as its **textual string form** — `PermissionTextForm ::= UTF8String` — and is
**re-parsed on decode** through the trusted policy parser, never reconstructed from
decoded per-field state. The earlier structured
`SEQUENCE { className, name, actions }` form is **withdrawn**. Rationale is the §7.5
governing principle: a `Permission`'s decoded state *is* an authority claim, so it
must be reconstructed only by the vetted parser (which decides what the calling
context is entitled to grant), not synthesised from wire-controlled fields. (This is
the §7.6-scalar analogue of the §7.5 `PermissionGrant` decision.)

**`Date` (RATIFIED 2026-07-06 — epoch-millis `INTEGER`).** `DateSerializer` writes
`out.writeLong(d.getTime())` and reconstructs `new Date(in.readLong())`. The DER form
is a DER `INTEGER` holding the signed epoch-millisecond value — exact round-trip, no
timezone ambiguity, no sub-millisecond loss. `GeneralizedTime` is **not** used (it
cannot represent the full `long` range unambiguously and admits multiple textual forms
of one instant, breaking canonicity). Alternative dropped.

**`MarshalledObject` (not a DER type).** `java.rmi.MarshalledObject` has no registered
serializer and encoding one is refused. The nested-frame form ratified on 2026-07-06
was not built and is withdrawn: RL-JGDMS-0373 removes `MarshalledObject` from the 4.0
public API, which carries `net.jini.io.MarshalledInstance` (`@AtomicSerial`) instead.

**`URL` / `URI` / `File` / `UID` / `Properties` / `StackTraceElement` (RESOLVED from
source).**
- **`URL`** — `URLSerializer` carries `urlExternalForm = url.toString()` and rebuilds
  `new URL(null, urlExternalForm)`. **`URI`** — `URISerializer` carries
  `uriExternalForm = uri.toString()` and rebuilds `new URI(...)`. Each carries its own
  **external string form**; there is **no URL↔URI cross-normalisation** (the two are
  distinct serializers). Resolves the "URL vs URI normalisation" open item: neither is
  normalised into the other; both are `UTF8String` external forms.
- **`File`** — `FileSerializer` carries `path = file.toURI()` (serialForm type `URI`)
  and rebuilds `new File(uri)`. So `File` **does** travel cross-runtime, and it travels
  as a **`file:` URI** (`File.toURI().toString()`, RFC 3986), **not** as a raw platform
  path string. This sidesteps the platform-path-semantics concern: the URI form is
  platform-neutral on the wire (a non-JVM party sees a `file:` URI; whether it can
  resolve it is its own concern). Resolves the open item.
- **`UID`** (`java.rmi.server.UID`) — `UIDSerializer` delegates to `UID.write`/
  `UID.read`, whose field set is `unique` (int32), `time` (int64), `count` (int16). The
  DER `SEQUENCE { unique INTEGER, time INTEGER, count INTEGER }` matches; the value
  ranges above are the confirmation the open item asked for.
- **`Properties`** — `PropertiesSerializer` casts every key and value to `String`
  (`(String) e.getKey()` / `(String) e.getValue()`), so values **are always `String`**
  (a non-`String` value throws `ClassCastException` before it reaches the wire).
  Resolves the open item; the `SEQUENCE OF SEQUENCE { key UTF8String, value UTF8String }`
  form is confirmed. It is a **canonicalise** collection (`Hashtable`-based, §3.8).
- **`StackTraceElement`** — `StackTraceElementSerializer.serialForm()` is exactly
  `declaringClass:String, methodName:String, fileName:String (nullable), lineNumber:int`;
  the spec's `SEQUENCE` matches. Resolved.

**`Throwable` (security-sensitive — RATIFIED 2026-07-06: the SAFE SUBSET).**
`Throwable` is a classic gadget vector under ordinary Java serialization; routing it
through `ThrowableSerializer` rather than default serialization is a deliberate
containment. **ATOMIC DER carries only the bounded, non-executable `ThrowableRecord`
safe subset below** — it does **NOT** reproduce the as-built serializer's
reflective-constructor reconstruction (see the exclusion note). The cause chain is
acyclic (§3.7) — a `Throwable` whose cause chain contained a cycle would be rejected:

```asn1
-- SAFE SUBSET (NORMATIVE). Only these fields travel; all are inert data (strings,
-- ints, and nested records of the same shape). No Class object, no Permission, no
-- reflective-reconstruction inputs.
ThrowableRecord ::= SEQUENCE {
    className     UTF8String,            -- the throwable's class NAME only (not a Class object)
    message       UTF8String OPTIONAL,
    -- ORDER-SIGNIFICANT (§3.8): stack frames are top-of-stack first
    stackTrace    SEQUENCE SIZE(0..maxStackFrames) OF StackTraceElement,  -- §4.5
    -- [0]/[1] IMPLICIT context tags (§4.5 distinct-tag rule): suppressed (SEQUENCE OF)
    -- and cause (a ThrowableRecord SEQUENCE) are both OPTIONAL and both tag 0x30 —
    -- untagged they are indistinguishable when only one is present.
    -- suppressed exceptions, each a full ThrowableRecord; depth counts toward
    -- maxCauseDepth / MAX_NESTING exactly as `cause` does (§4.5, §3.12).
    suppressed    [0] IMPLICIT SEQUENCE SIZE(0..maxSuppressedPerNode) OF ThrowableRecord OPTIONAL,  -- §4.5 (ratified 2026-07-24, item 21)
    cause         [1] IMPLICIT ThrowableRecord OPTIONAL   -- acyclic; nesting <= maxCauseDepth (§4.5)
}
```

**Reflective reconstruction is EXCLUDED (NORMATIVE security rationale).** The as-built
`ThrowableSerializer` (jgdms-platform, `org.apache.river.api.io.ThrowableSerializer`)
reconstructs a throwable by **reflectively selecting and invoking a constructor** keyed
on a decoded `Class` (`init(...)`, `clazz.getDeclaredConstructor(...).setAccessible(true).
newInstance(...)`), and to that end carries extra fields — a `clazz` (`Class`),
`classname` / `length` / `eof` (for `InvalidClassException` / `OptionalDataException` /
`URISyntaxException`), and a `perm` (`Permission`, for `AccessControlException`).
**ATOMIC DER does NOT admit any of this.** Driving constructor selection and reflective
instantiation from wire-controlled state (a decoded class name plus decoded constructor
arguments) is **gadget-adjacent**: it is exactly the "wire bytes choose which
constructor runs, with attacker-supplied arguments" shape the format exists to remove
(§2.1). Concretely:

- **Dropped: `clazz` (the `Class`) and reflective constructor invocation.** Only the
  class *name* string travels. A conforming decoder MUST NOT resolve that name to a
  `Class` and invoke a constructor from it; the receiver constructs, at most, a single
  fixed carrier type from the inert fields (a generic bounded throwable-shaped record),
  never an arbitrary `clazz`-selected type. The class name is *data* (for logging /
  diagnostics / a best-effort typed rebuild by trusted local code), not an instruction
  to instantiate.
- **Dropped: `perm` (`Permission`).** A `Permission` is authority-bearing (§7.5); it
  MUST NOT travel as a structured field. If a future need arises to convey the permission
  of an `AccessControlException`, it follows the §7.6 `Permission` rule — textual string
  form, re-parsed — not a decoded `Permission` object fed to a constructor.
- **Dropped: `classname` / `length` / `eof`.** These exist solely to feed the reflective
  reconstruction of specific JDK exception subclasses (`InvalidClassException`,
  `OptionalDataException`, `URISyntaxException`). With reflective reconstruction excluded
  they carry no safe-subset meaning and are not transmitted. (Should a specific subclass's
  extra state ever need to survive, it is added as a named, inert field with its own bound
  — never as a reflective-constructor argument.)
- **Kept: `className` (name), `message`, `stackTrace`, `suppressed[]`, `cause`.** All are
  inert data: strings, bounded `StackTraceElement` records, and nested `ThrowableRecord`s.
  Nothing here selects a constructor or conveys authority. `suppressed[]` and `cause`
  nest `ThrowableRecord`s and their depth is bounded by `maxCauseDepth` / `MAX_NESTING`
  (§3.12, §4.5); `stackTrace` by `maxStackFrames`; `suppressed[]` count by
  `maxSuppressedPerNode`.

The bound numbers are **RATIFIED (Peter, 2026-07-24 — open item 21 CLOSED)**:
`maxStackFrames`=2048, `maxCauseDepth`=12, `maxSuppressedPerNode`=32,
`maxThrowableNodes`=128 (§4.5 table).

**Realization note (2026-07-24, post-review):** the invocation-layer fault carrier
(`org.apache.river.api.io.DerThrowableForm`, applied at the
`AtomicDerInvocationDispatcher.marshalThrow`/`unmarshalThrow` seam) realizes this
section's RATIFIED `ThrowableRecord` **field set** (className/message/stackTrace/
suppressed/cause; the five gadget-adjacent fields excluded) in **`@AtomicSerial`
schema-record framing** rather than the hand-authored ASN.1 `SEQUENCE` above — the
closed DER registry continues to defer `Throwable` itself. The decoder never resolves
the carried class name; typed rebuild happens only at the trusted client seam.

**[OPEN → mostly RESOLVED] for §7.6 as a whole:**
- **Complete substituted-type set (RESOLVED from source, with two additions).** Against
  the live `@Serializer(replaceObType=…)` set in `org.apache.river.api.io`, the
  substituted types are: the boxed primitives (`Boolean`/`Byte`/`Character`/`Short`/
  `Integer`/`Long`/`Float`/`Double`), `Date`, `File`, `Properties`,
  `StackTraceElement`, `Throwable`, `UID`, `URI`, `URL` — **plus two the table above
  omitted**: `net.jini.id.Uuid` (`UuidSerializer`) and an internal `Marker`
  (`MarkerSerializer`, a stream-internal control marker, not application data).
  Collections (`Map`/`Set`/`List`/`Collection`) are also substituted but collapse to
  native `SEQUENCE OF`/`SET OF` per §3.8 (no wire type). **`Uuid` is a 16-byte `OCTET STRING`,
  the form `net.jini.core.lookup.ServiceID` (§7.7.3) already has** (table row above;
  agreed by the decisions board, 2026-11-20, freeze decision 9). `Marker` is stream-internal
  and does **not** need a §7.6 wire type. **[OPEN — whether it ever escapes as a field value is not
  confirmed: no production `Marker` serializer was found, only a test fixture.]**
- `Float`/`Double`/`Character`: **RESOLVED** — IEEE-754 bits / codepoint `INTEGER`
  (§7.6.2).
- `Date`: **RATIFIED 2026-07-06** — epoch-millis `INTEGER`.
- `Permission`: **RATIFIED 2026-07-06** — string-form + reparse; not structured.
- `MarshalledObject`: **withdrawn** — not a DER type (see the note above).
- `URL`/`URI`/`File`/`UID`/`Properties`/`StackTraceElement`: **RESOLVED from source**
  (see the note block above).
- `Throwable`: **RATIFIED 2026-07-06** — the bounded `ThrowableRecord` safe subset
  (name/message/stackTrace/suppressed/cause); reflective-constructor reconstruction and
  the `clazz`/`perm`/`classname`/`length`/`eof` fields are **excluded** (gadget-adjacent;
  see the `Throwable` note above). The §4.5 bound numbers are RATIFIED
  (Peter, 2026-07-24 — open item 21 CLOSED; see the realization note above).

### 7.6.1 Registered DER `@Serializer` set — wire-affecting, governed, NOT a decode gate (NORMATIVE)

The runtime DER codec implements §7.6 substitution through a **registry** of
`@AtomicSerial` + `@Serializer(replaceObType = X)` classes
(`au.net.zeus.jgdms.der.serial.DerReplacer`), loaded from the single
platform-controlled resource `META-INF/jgdms/der-serializers` that ships in
jgdms-der's own module/jar. This clause is the normative home for the governance rule
the code and SOW cite (previously cited but unwritten); cite it as **STD-006 §7.6.1**.

1. **The registered set is wire-affecting.** `DerReplacer.isRegistered(declaredType)`
   feeds `SchemaGenerator`: for a field whose declared type is a registered
   `replaceObType`, the generated schema admits the field as a nested `@AtomicSerial`
   and the substituted serializer's class participates in the transmitted schema chain
   and thus in the `schemaDigest` (§4.3, §7.8). **The set of registered serializers is
   therefore part of the wire contract**, on the same footing as a field-type change.

2. **Additions are a versioned, board-reviewed schema change with digest coordination.**
   Adding (or removing) a serializer changes which values encode as a substitution vs.
   fail schema-generation, and changes the `schemaDigest` of any value that transitively
   contains the affected type. An addition MUST be treated as a **versioned schema
   change**: reviewed by the board, released as a coordinated version bump, and rolled
   out so interoperating nodes share the same registered set (a value's `schemaDigest`,
   and hence Entry byte-matching (EntryRep-v2 amendment §A.4; Appendix D §D.1) and signatures over the value, must be identical
   across nodes of the same JGDMS version regardless of extra classpath jars).

3. **An interface-keyed serializer is explicitly a wire-compatibility change.** A
   serializer whose `replaceObType` is an **interface or abstract type** (rather than a
   concrete final leaf like `X500Principal`) can cause deployment A to *substitute* where
   deployment B *encodes the concrete class natively* — two wire forms for one value, the
   determinism defect §0/§3.8 exists to prevent (and the ambiguity source for the WI-1
   most-specific selection rule). Registering an interface-keyed serializer is a
   **breaking wire change** and requires explicit board sign-off beyond an ordinary
   concrete-leaf addition.

4. **Flat-classpath shadowing residual (deployment note).** The registry is read via
   `Class.getResourceAsStream` on the codec's own defining loader — deliberately **not**
   a `ClassLoader.getResources()` merge — so in a proper per-jar / modular deployment
   only jgdms-der's own copy is authoritative. In a **flat / fat classpath**, a
   `META-INF/jgdms/der-serializers` appearing earlier in classpath order can shadow it.
   This is strictly narrower than an open merge (which would admit *every* copy); fully
   closing it requires module encapsulation (do not export/open the resource) or a
   signed-jar check. Deployments that must guarantee the registered set SHOULD run
   jgdms-der as an encapsulated module.

5. **The registry is NOT a decode-admission boundary (security review R2).** Decode does
   **not** consult this registry: the nested-record path reconstructs whatever
   `@AtomicSerial` leaf the transmitted schema chain names, registered or not, and
   `DerReplacer.resolve` only honours the java.io `Resolve` interface. Decode admission
   for a nested field is enforced by the **declared-type assignability gate**
   (`ObjectCodec.admissibleConstructClass`, run before construction — see STD-008
   §16 decode-admission) **+** `DeSerializationPermission("ATOMIC")` (SM-dependent:
   **ENFORCED on DirtyChai** via `CombinerSecurityManager` under
   `-Djava.security.manager=default` — the deployment posture; inert **only** on
   runtimes with no `SecurityManager`, i.e. stock JDK 24+ and non-JVM peers)
   **+** each class's `check(GetArg)` **+** decode depth/size
   bounds (§4.5). Do **not** rely on registry membership to bound what a peer may
   reconstruct; a genuinely `Object`/broad-interface-typed slot is a documented residual
   still governed only by the ATOMIC gate + `check(GetArg)`.

### 7.6.2 `float`, `double`, `char` — strict canonicalisation (S7.6 deferral LIFTED)

> **Moved from STD-008 §17.3 (RL-JGDMS-0254, 2026-11-29).** No rule changed and no trunk
> text was dropped. Apart from section numbers, these are the rewordings (compared with
> STD-008 at trunk `66ab63b67`): (1) the section title, which was "Float / double / char —
> S7.6 deferral LIFTED (strict canonicalization)"; (2) the first sentence below, which read
> "STD-006 §7.6 deferred these types."; (3) this note, which is new. The `-0.0` rule in
> §7.6.2.1 and §7.6.2.3 is carried as written. The operator has not decided `-0.0`
> handling in this pass, so it is not ratified here (§10, item 24).

Earlier drafts of §7.6 deferred these types. **Lifted 2026-06-14** (Peter, after the
Entry-matching-determinism discussion: a `MarshalledInstance`'s wire bytes serve as the
Entry-matching key, so any non-canonical encoding lets a hostile sender or a benign
platform variation defeat template matching — *even within Java*).

The wire **must be byte-identical for the same value across all languages and senders**.
That demands **strict canonicalization on the encoder AND strict rejection of non-canonical
patterns on the decoder** (a lenient decoder doesn't help cross-sender matching since
Entry matching is on transmitted bytes, not on decode/re-encode).

#### 7.6.2.1 `float` / `double` — IEEE-754 in OCTET STRING

- **Wire:** OCTET STRING of exactly 4 bytes (`float`) or 8 bytes (`double`), big-endian,
  IEEE-754. A different length is rejected fail-secure (`DerException`).
- **Schema wireType:** `"float"` / `"double"` (matching the existing short-name convention).
- **Canonical NaN** (MUST be emitted; non-canonical NaN bit patterns MUST be rejected):
  - `float`: `0x7FC00000` (sign=0, exp=`0xFF`, mantissa MSB=1, rest=0).
  - `double`: `0x7FF8000000000000` (same shape, 64-bit).
  - This is the quiet-NaN bit pattern every mainstream language produces by default
    (Java `Float.NaN` / Rust `f32::NAN.to_bits()` / C `NAN` macro all match), so no peer
    pays a conversion cost in the common case.
- **Canonical zero:** `+0.0` (`0x00000000` / `0x0000000000000000`) is the wire form;
  `-0.0` bits (`0x80000000` / `0x8000000000000000`) MUST be rejected on decode. Encoders
  MAP `-0.0` to `+0.0` on encode (consistent with Java's `==` semantics for zero).
- **Infinity** (`0x7F800000` / `0xFF800000`; resp. 64-bit) is unique by construction — no
  canonicalization needed; both `±∞` are accepted.
- **Subnormals** are each unique values — no canonicalization needed.

#### 7.6.2.2 `char` — Unicode codepoint as INTEGER

- **Wire:** DER INTEGER carrying the Unicode codepoint.
- **Schema wireType:** `"char"`.
- **Range:** `[0, 0xFFFF]` with surrogate range `[0xD800, 0xDFFF]` excluded. A `char` is a
  BMP non-surrogate codepoint. Supplementary-plane characters (`> 0xFFFF`) don't fit in a
  Java `char` and MUST be carried in a `String` field. Surrogate code units (which Java
  *permits* in `char` but which are *not* valid Unicode codepoints) are rejected at the
  encoder (the wire is clean — the leaky abstraction stays on Java's side).
- DER INTEGER is already canonical (minimum-length two's complement, no leading zero
  bytes), so no extra canonicalization is needed beyond the range check.

#### 7.6.2.3 Security review items (MUST be tested as discriminating wire invariants)

For each lifted type, the wire invariant is enforced *symmetrically* — encoder produces
the canonical form, decoder rejects everything else. The test suite MUST cover, per type:

1. Canonical pattern accepted (positive control).
2. **Non-canonical NaN bit pattern rejected** on decode (the headline guarantee).
3. `-0.0` bits rejected on decode; `-0.0` Java value canonicalized to `+0.0` on encode
   (so a `-0.0` field and a `+0.0` field produce byte-identical wire forms).
4. Wrong OCTET STRING length rejected on decode (3 bytes for `float`, 7 bytes for
   `double`, etc.).
5. Surrogate codepoint rejected on encode and on decode.
6. Determinism: encoding the same value twice yields byte-identical bytes; encoding
   distinct-but-equal values (e.g. two `Float.NaN`s; `+0.0` and `-0.0`) also yields
   byte-identical bytes.

These are discriminating tests — they fail if a future implementer silently relaxes
canonicalization on either side.

### 7.7 Jini Discovery/Registration Wire Types (sidecar / non-JVM Registrar records)

These types enable a ServiceRegistrar to be implemented in any language — including
on embedded devices running a sidecar Registrar — and enable dynamic Java proxy
generation for non-JVM services. They depend on `EntrySchemaRecord` for type
identity and on §7.6 scalar types for field value encoding. See STD-005 Appendix B
for the relationship to the `@SerialEntry` validation contract.

> **Scope note (RL-JGDMS-0195, 2026-11-21).** The sidecar records of §7.7.2, §7.7.4 and
> §7.7.5 (`EntryRecord`, `EntryTemplate`, `ServiceItemRecord`, `ServiceTemplateRecord`,
> `ProxyDescriptor` and the records under it) no Java code reads or writes. They have left
> the 1.0 core for the provisional Appendix D
> (`JGDMS-STD-006-Appendix-D-Sidecar-Registrar-Records-v0.1-PROVISIONAL.md`). They freeze
> only once code implements them. They are a **distinct** record from the Outrigger
> JavaSpace whole-entry `EntryRepV2Body` of the EntryRep-v2 amendment
> (`JGDMS-STD-006-Appendix-EntryRep-v2-DRAFT.md`): two subsystems, never sharing a decode
> surface, and **intentionally not tag-discriminated** (see amendment §A.0). §7.7.1,
> §7.7.3 (`ServiceID`), §7.7.6, §7.7.7 and §7.7.8 stay in the core.

#### 7.7.1 Entry Schema Identity

`entryForm()` in `@SerialEntry` classes (STD-005) declares a stable, developer-
controlled wire schema. The DER encoding of that schema, `EntrySchemaRecord`, is
the canonical input to the type-identity hash. Any DER-capable node can compute the
same hash as the JVM by encoding `EntrySchemaRecord` and hashing the result.

```asn1
EntryWireFieldDef ::= SEQUENCE {
    wireName  UTF8String (SIZE(1..255)),
    wireType  UTF8String (SIZE(1..1024))  -- fully qualified type name
}

EntrySchemaRecord ::= SEQUENCE {
    className       UTF8String (SIZE(1..1024)),       -- fully qualified Java class name
    -- superclassHash absent when direct superclass is Object.
    -- When present: SHA-256(DER(superclass EntrySchemaRecord)), computed recursively.
    superclassHash  OCTET STRING (SIZE(32)) OPTIONAL,
    -- ORDER-SIGNIFICANT (§3.8): field[i] corresponds to fieldValues[i] in EntryRecord
    -- (Appendix D). Any reordering changes the hash and creates a distinct type identity.
    -- SIZE(0..): a class with no usable fields has a zero-field record; every
    -- AbstractEntry-derived entry has one (decisions board, 2026-11-20, E2).
    fields          SEQUENCE (SIZE(0..maxFields)) OF EntryWireFieldDef   -- §4.5
}
```

`fields` admits zero fields. The decisions board (2026-11-20, E2) relaxed `SIZE(1..)` to
`SIZE(0..)` so that this record and the §7.8 `AtomicSerialSchemaRecord` (which is
`SIZE(0..maxFields)`) agree: `net.jini.entry.AbstractEntry` has no usable fields, so every
entry chain that reaches it contains a zero-field record.

**Schema hash computation** (computable by any DER node):

```
schemaHash = SHA-256( DER( EntrySchemaRecord ) )
```

Where `superclassHash` is itself `SHA-256(DER(superclass EntrySchemaRecord))`,
computed recursively up the inheritance chain until `Object`. For the common case
of single-level inheritance (direct superclass is `Object`), `superclassHash` is
absent and the computation is simply `SHA-256(DER(EntrySchemaRecord))`.

**One hash algorithm: `hashAlgorithm` admits only `1` (RL-JGDMS-0196, 2026-11-21).** The
entry schema hash is `SHA-256(DER(EntrySchemaRecord))`: a full 32-byte hash over canonical
DER, with a recursive 32-byte `superclassHash`. This is the ATOMIC DER scheme and the only
one on the wire. The as-built Reggie/Outrigger hash
(`EntryClass.computeSerialEntryHash`: SHA-256 over `writeUTF` framing, truncated to a
64-bit `long`) is not a wire algorithm. It cannot fit `OCTET STRING (SIZE(32))`, and no
producer of it remains on the DER wire.

The hash-algorithm version tag that Option B (RATIFIED, Peter, 2026-07-06) introduced stays
as the field `hashAlgorithm INTEGER (1)` of the sidecar `EntryRecord` and `EntryTemplate`
(Appendix D). It is mandatory and has no `DEFAULT` (§4.5). Value `1` means ATOMIC DER. A
decoder MUST reject any other value, and never compares hashes across algorithms. Options
A and C of the earlier drafts are not adopted, and the value-`2` enumerant of Option B is
withdrawn. There is no deployed Registrar hash on the DER wire to migrate from.

#### 7.7.2 Entry Instances (moved to Appendix D, PROVISIONAL)

Moved to Appendix D §D.1 (`JGDMS-STD-006-Appendix-D-Sidecar-Registrar-Records-v0.1-PROVISIONAL.md`)
by RL-JGDMS-0195. The sidecar `EntryFieldValue` and `EntryRecord` records are provisional
and are not part of the frozen 1.0 core.

#### 7.7.3 Service Identity

`ServiceID` stays in the core. §7.7.6, §7.7.7 and §7.7.8 use it, and §7.6 `Uuid` reuses its
form. (RL-JGDMS-0195 lists §7.7.3 among the sidecar sections; this definition is kept here
so that no core record depends on a provisional type for `ServiceID`.)

```asn1
ServiceID ::= OCTET STRING (SIZE(16))
-- RFC 4122 UUID in network byte order (big-endian).
-- Generated once at service export; stable for the lifetime of the service instance.
```

#### 7.7.4 Proxy Descriptor (moved to Appendix D, PROVISIONAL)

Moved to Appendix D §D.2 (`JGDMS-STD-006-Appendix-D-Sidecar-Registrar-Records-v0.1-PROVISIONAL.md`)
by RL-JGDMS-0195. The `ProxyDescriptor`, `JeriEndpointRecord`, `ServiceSpecRecord`,
`OperationDescriptor` and `TypeDescriptor` records are provisional and are not part of the
frozen 1.0 core. §7.7.8 `UnicastResponseRecord` still names `ProxyDescriptor`; see the
open item at the end of §7.7.8.

#### 7.7.5 ServiceItem and ServiceTemplate (moved to Appendix D, PROVISIONAL)

Moved to Appendix D §D.3 (`JGDMS-STD-006-Appendix-D-Sidecar-Registrar-Records-v0.1-PROVISIONAL.md`)
by RL-JGDMS-0195. The `ServiceItemRecord`, `EntryTemplate` and `ServiceTemplateRecord`
records are provisional and are not part of the frozen 1.0 core.

#### 7.7.6 Lease Records

```asn1
-- Named values, matching net.jini.core.lease.Lease exactly:
--   Lease.FOREVER = Long.MAX_VALUE -- "never expires" / "request forever"
--   Lease.ANY     = -1             -- "any duration the grantor chooses is acceptable"
-- These are DISTINCT and both may appear in requestedDuration; conflating them
-- (encoding ANY as FOREVER) turns a modest request into an unbounded one.
leaseForever INTEGER ::= 9223372036854775807
leaseAny     INTEGER ::= -1

LeaseRecord ::= SEQUENCE {
    leaseId     OCTET STRING (SIZE(16)),   -- UUID
    grantorId   ServiceID,
    -- Absolute expiry in epoch-millis.  leaseForever = no expiry.
    -- leaseAny is NOT valid here: a granted lease always has a definite expiry
    -- or leaseForever.
    expiry      INTEGER,
    renewable   BOOLEAN                    -- MANDATORY, no DEFAULT (§4.5)
}

LeaseRenewalRecord ::= SEQUENCE {
    leaseId           OCTET STRING (SIZE(16)),
    -- Requested additional duration in milliseconds (positive), or one of the
    -- named values: leaseAny (grantor picks), leaseForever (request no expiry).
    requestedDuration INTEGER
}

LeaseCancellationRecord ::= SEQUENCE {
    leaseId OCTET STRING (SIZE(16))
}
```

### 7.7.7 Multicast Discovery Wire Types

These types cover the UDP multicast protocol by which Registrars announce their
presence and clients request discovery. Two format variants are defined, differing
in how trust is established for the signature.

#### Format variants

| Format name | Trust model | Signer certificate in the announcement | Use case |
|---|---|---|---|
| `net.jini.discovery.x500.SHA256withECDSA` | Static trust store (leaf cert lookup) | None | Non-SPIFFE ECDSA deployments; compatible with existing `X500Provider` infrastructure |
| `net.jini.discovery.spiffe.SHA256withECDSA` | PKIX CA-chain validation against SPIRE trust bundle | A certificate reference (its digest) only, never the certificate. The verifier fetches the certificate over an authenticated connection (RL-JGDMS-0255). | SPIFFE-attested Registrars and embedded sidecar Registrars |

The `net.jini.discovery.x500.SHA256withDSA` and `net.jini.discovery.x500.SHA256withRSA`
formats (existing) are unaffected and not defined here.

#### ECDSA signature size

P-256 DER-encoded ECDSA signatures are at most 72 bytes. P-384 signatures are at
most 104 bytes. `MAX_SIGNATURE_LEN` in the implementation must match the curve in
use. See `SigningBufferFactory` buffer reservation arithmetic.

#### SPIFFE Subject DN requirement

The multicast protocol identifies signers by their X500Principal Subject DN
(`cert.getSubjectX500Principal()`). SPIFFE SVIDs MAY have an empty Subject DN
(the SPIFFE ID travels in the URI SAN). An empty Subject DN is not usable as a
signer identity in this protocol.

**Deployment requirement:** SPIRE registration entries for any node using the
`net.jini.discovery.spiffe.*` format MUST be configured to issue SVIDs with a
non-empty Subject DN. Recommended form: `CN=<path-component>`, e.g.
`CN=lookup` for `spiffe://jgdms.example.org/host/lookup`. Implementations MUST
detect and log a clear error (not a cryptic exception) if the Subject DN is empty.

#### CA-based trust and SVID rotation

For `net.jini.discovery.spiffe.*` formats, the verifier does NOT require the
signer's leaf certificate in a static trust store. **The announcement carries a
certificate reference, not the certificate (RL-JGDMS-0255, 2026-11-29, freeze decision
20, option (b)).** The reference is the digest of the signer's DER-encoded leaf
certificate (`signerCertRef`, a `DigestValue`, §4.3; its algorithm is in the §4.3
allow-list, and any other algorithm is a decode failure). The verifier **fetches the
certificate over an authenticated connection** — never from the datagram or any
unauthenticated channel — and MUST check that the digest of the fetched certificate equals
the reference before it uses the certificate; otherwise the announcement is discarded. The
verifier computes that digest itself, over the DER bytes it fetched, under the algorithm the
reference names. If the certificate cannot be fetched over an authenticated connection, the
announcement is discarded: there is no fallback to an unauthenticated fetch, or to any
certificate not fetched over an authenticated connection for this reference (caching:
§10 item 23(d)). The fetched certificate is then
validated via PKIX chain validation against the SPIRE trust
bundle (`X509Certificate[]` from `SpiffeCredentialManager.getTrustBundle()` —
**CONFIRMED**: `public X509Certificate[] getTrustBundle()` at
`au.zeus.jdk.authorization.spire.SpiffeCredentialManager` line 293, DirtyChai
`java.base`; the method name in this spec is correct). This
makes hourly SVID rotation transparent: the CA certificate is stable, and any SVID
issued by the same SPIRE CA is accepted throughout its lifetime without any
trust-store update. If PKIX validation fails, the announcement is discarded. See §8.2 for
the relationship to `SpiffeCredentialManager`. This
section does not define the connection, endpoint or request by which the certificate is
fetched (§10, item 23).

A `net.jini.discovery.spiffe.*` announcement with no `signerCertRef` is discarded, and so is
a `net.jini.discovery.x500.*` announcement that carries one (the field is REQUIRED for the
first and ABSENT for the second, as the record below states).

Two gaps remain open and are put to the operator. First, a certificate that validates
against the trust bundle proves that the signer is *some* workload of the trust domain;
nothing here binds
the signer to the Registrar role (§10, item 30). Second, the fetch means that an
unauthenticated datagram can make a verifier open a connection before it has checked any
signature; the bounds on that are not defined (§10, item 23).

PKIX revocation checking MUST be disabled (`PKIXParameters.setRevocationEnabled(false)`)
since SPIFFE SVIDs are short-lived and have no CRL distribution points.

```asn1
-- ─── Multicast announcement ──────────────────────────────────────────────
-- Sent periodically by a Registrar on UDP port 4160 (Jini multicast group).
-- Corresponds to Plaintext.encodeMulticastAnnouncement / X500Server.encodeMulticastAnnouncement.

MulticastAnnouncementRecord ::= SEQUENCE {
    sequenceNumber  INTEGER,
    host            UTF8String (SIZE(1..253)),       -- Registrar unicast host
    port            INTEGER (1..65535),              -- Registrar unicast port
    -- ORDER-SIGNIFICANT (§3.8): group membership order is preserved
    groups          SEQUENCE (SIZE(0..maxGroups)) OF UTF8String,   -- §4.5
    serviceId       ServiceID,                       -- stable Registrar identity
    -- X500Principal Subject DN of the signer (MUST be non-empty; see above)
    signerPrincipal UTF8String,
    -- Certificate REFERENCE of the signer: the digest of its DER-encoded X.509 leaf
    -- certificate (RL-JGDMS-0255). The certificate itself is NOT in the announcement;
    -- the verifier fetches it over an authenticated connection and checks its digest
    -- against this reference.
    -- REQUIRED for net.jini.discovery.spiffe.* formats (PKIX chain validation).
    -- ABSENT for net.jini.discovery.x500.* formats (trust store model).
    -- [0] IMPLICIT context tag (§4.5): untagged, an absent signerCertRef makes the
    -- signature OCTET STRING indistinguishable from it.
    signerCertRef   [0] IMPLICIT DigestValue OPTIONAL,
    -- DER-encoded signature over the TBS content (see "TBS content" below --
    -- includes the format name and protocol version, which are NOT transmitted).
    -- Format: output of java.security.Signature.sign() with SHA256withECDSA
    -- (or SHA256withDSA / SHA256withRSA for x500.* variants — see format name).
    signature       OCTET STRING
}

-- ─── Multicast request ───────────────────────────────────────────────────
-- Sent by a client seeking Registrars.
-- Corresponds to Plaintext.encodeMulticastRequest / X500Client.encodeMulticastRequest.

MulticastRequestRecord ::= SEQUENCE {
    host            UTF8String (SIZE(1..253)),       -- client unicast host
    port            INTEGER (1..65535),              -- client unicast port
    -- ORDER-SIGNIFICANT (§3.8)
    groups          SEQUENCE (SIZE(0..maxGroups)) OF UTF8String,           -- §4.5
    -- ORDER-SIGNIFICANT (§3.8): ServiceIDs already known to the client.
    -- A Registrar whose ServiceID appears here need not respond.
    knownServiceIds SEQUENCE (SIZE(0..maxKnownServiceIds)) OF ServiceID, -- §4.5
    signerPrincipal UTF8String,
    signerCert      [0] IMPLICIT OCTET STRING OPTIONAL,   -- §4.5 distinct-tag rule
    signature       OCTET STRING
}
```

**TBS (to-be-signed) content (NORMATIVE).** The signature covers one canonical DER
`SEQUENCE` — **not** the concatenated raw DER octets of each field individually —
constructed as:

```asn1
-- Domain-separation prefix: SIGNED BUT NOT TRANSMITTED.  Both values are
-- already known to the verifier from the discovery packet header (the
-- protocol-2 format-ID negotiation), so transmitting them would be
-- redundant; binding them into the TBS prevents a signature produced under
-- one format/version from verifying under another (cross-format /
-- cross-protocol signature reuse).

MulticastAnnouncementTbs ::= SEQUENCE {
    formatName      UTF8String,     -- SIGNED, NOT TRANSMITTED (known from packet header)
    protocolVersion INTEGER,        -- SIGNED, NOT TRANSMITTED
    sequenceNumber  INTEGER,
    host            UTF8String (SIZE(1..253)),
    port            INTEGER (1..65535),
    groups          SEQUENCE (SIZE(0..maxGroups)) OF UTF8String,
    serviceId       ServiceID,
    signerPrincipal UTF8String,
    signerCertRef   [0] IMPLICIT DigestValue OPTIONAL   -- certificate reference (digest), RL-JGDMS-0255
}

MulticastRequestTbs ::= SEQUENCE {
    formatName      UTF8String,     -- SIGNED, NOT TRANSMITTED
    protocolVersion INTEGER,        -- SIGNED, NOT TRANSMITTED
    host            UTF8String (SIZE(1..253)),
    port            INTEGER (1..65535),
    groups          SEQUENCE (SIZE(0..maxGroups)) OF UTF8String,
    knownServiceIds SEQUENCE (SIZE(0..maxKnownServiceIds)) OF ServiceID,
    signerPrincipal UTF8String,
    signerCert      [0] IMPLICIT OCTET STRING OPTIONAL
}
```

The signer computes the applicable `SEQUENCE` once and signs its octets; the verifier
reconstructs the identical `SEQUENCE` from the packet-header format name/version and
the received fields, and verifies. In the announcement the `signerCertRef` is the digest
reference to the signer's certificate (RL-JGDMS-0255) and contributes its encoded bytes
(with its `[0]` context tag as encoded). A request's embedded `signerCert` is opaque octets
(§3.8) and contributes its verbatim bytes (with its `[0]` context tag as encoded), so a
non-strict-DER leaf certificate cannot break an otherwise-valid request signature. (Same
canonical-DER rule as the SCAP signature input, §7.4.1.)

**Replay (NORMATIVE note).** These records carry no freshness field, and
`sequenceNumber` monotonicity is advisory (it survives neither Registrar restart nor
packet reordering). A signed announcement therefore proves *origin*, not *liveness*:
an attacker can replay a stale announcement indefinitely. Receivers MUST treat
announcements and requests as advisory discovery hints only — the trust decision is
made at the subsequent unicast connection, which is independently authenticated
(TLS/SPIFFE). An implementation MUST NOT grant anything, cache trust, or evict
known-good Registrar state on the strength of a multicast packet alone; the worst a
replayed packet can achieve is directing a client to attempt a connection that then
fails authentication (an availability nuisance, in line with the existing Jini
multicast threat model).

**MTU constraint — DECIDED (RL-JGDMS-0255, 2026-11-29, freeze decision 20, option (b)).**
The existing Jini multicast datagram is tuned for ~512–1500 byte UDP payloads. A
DER-encoded P-256 SVID leaf certificate (typically 400–600 bytes, an estimate that was not
measured on the deployed SPIRE instance) would push an announcement close to or over that
budget. The announcement therefore carries a certificate reference (its digest,
`signerCertRef`) and the verifier fetches the certificate over an authenticated connection.
The two other options are not adopted: the certificate on the first announcement only, and
a minimum MTU requirement for the `net.jini.discovery.spiffe.*` format. The multicast
**request** record keeps its `signerCert` field; the ruling names announcements, and
whether a request also moves to a reference is not ruled (§10, item 23).

### 7.7.8 Unicast Discovery Response

The unicast response is returned over a TCP connection (SSL/TLS, authenticated by
SPIFFE SVID) after a client connects to the Registrar's unicast port following
a multicast announcement.

#### Deprecation of the cert-grant mechanism

The existing unicast response for `net.jini.discovery.ssl.*` formats includes an
inline certificate block written by `EndpointBasedServer.writeClassAnnotationCerts`
and consumed by `EndpointBasedClient.readAnnotationCertsGrantPerm`. This mechanism
issued a `PermissionGrant` (with `DownloadPermission` and
`DeSerializationPermission("ATOMIC")`) to the proxy codebase for cert-signed code.

**This mechanism is deprecated for removal and MUST NOT appear in any DER format
implementation.** Trust is established by:
- The SPIFFE TLS layer at the connection level (no cert data needed in the response).
- The `VerdictRegistry` + `DigestGrant` + `LoadClassPermission` pipeline for proxy
  JAR trust (§8.2 and the SCAP pipeline, STD-002).

`EndpointBasedServer.writeUnicastResponse()` and
`EndpointBasedClient.readUnicastResponse()` are `protected` and overrideable.
DER format implementations override these two methods. All other infrastructure
(`EndpointBasedProvider`, `EndpointBasedServer`, `EndpointBasedClient`) is
unchanged.

```asn1
-- Unicast response: returned over TLS/SPIFFE TCP after a client contacts the
-- Registrar's unicast port.
-- Replaces: Plaintext.writeUnicastResponse + writeClassAnnotationCerts.
-- Extension point: EndpointBasedServer.writeUnicastResponse() override.

UnicastResponseRecord ::= SEQUENCE {
    host        UTF8String (SIZE(1..253)),    -- Registrar host (may differ from
                                              -- multicast announcement host)
    port        INTEGER (1..65535),           -- Registrar JERI port
    -- ORDER-SIGNIFICANT (§3.8): group membership order preserved
    groups      SEQUENCE (SIZE(0..maxGroups)) OF UTF8String,   -- §4.5
    serviceId   ServiceID,
    -- ProxyDescriptor CHOICE (Appendix D §D.2, PROVISIONAL):
    --   [0] JeriEndpointRecord — Registrar speaks JERI DER natively
    --   [1] ServiceSpecRecord  — embedded device; proxy factory bridge
    proxy       ProxyDescriptor
    -- No cert data: SPIFFE TLS at the connection layer establishes trust.
    -- No codebase annotation: writeClassAnnotationCerts is REMOVED (see above).
    -- No Java-serialized ServiceRegistrar proxy: replaced by ProxyDescriptor.
}
```

**[RESOLVED]** `UnicastResponse` constructor for the DER client side. Confirmed
against `org.apache.river.discovery.UnicastResponse`: its public constructor is
`UnicastResponse(String host, int port, String[] groups, ServiceRegistrar registrar)`
and it takes an **already-built** `ServiceRegistrar` proxy. **No new subtype is
required**: for the `JeriEndpointRecord` path the client constructs the
`ServiceRegistrar` JERI stub first (below) and then builds a `UnicastResponse` from
`(host, port, groups, registrar)` directly. (The DER path overrides
`EndpointBasedClient.readUnicastResponse()` to build the stub from the
`UnicastResponseRecord` instead of reading a Java-serialized proxy, then calls this
same constructor.)

**[RESOLVED]** `JeriEndpointRecord` → JERI stub construction on the client. Confirmed
against `net.jini.jeri.ssl.SslEndpoint` and the discovery providers
(`org.apache.river.discovery.ssl.sha256.Client`): the factory path is
`SslEndpoint.getInstance(host, port, socketFactory)` (the 3-arg factory;
`socketFactory` may be `null` for default sockets), which is then wrapped by an
`AtomicILFactory`-produced invocation handler into the `ServiceRegistrar` proxy at the
JERI `BasicObjectEndpoint`/`BasicInvocationHandler` layer — exactly the pattern the
discovery `Client` uses (`SslEndpoint.getInstance("ignored", 1, factory)` there, with
real `host:port` substituted for the DER path). No prior unicast handshake is needed to
build the endpoint; the SPIFFE `spiffeId` from the record is used to constrain/verify
the TLS peer identity on first connect (the constraints carried by the
`AtomicILFactory`/`SslEndpoint`), not to construct the stub. **[PROPOSED — confirm the
exact `AtomicILFactory` construction arguments (server constraints, permission class,
loader) for the Registrar stub on the DER client path; `SslEndpoint.getInstance` itself
is confirmed.]**

**[OPEN] Dependency on a provisional type.** `UnicastResponseRecord.proxy` is a
`ProxyDescriptor`, which moved to the provisional Appendix D §D.2 (RL-JGDMS-0195). The
ruling names §7.7.2 to §7.7.5 only. Until the operator rules whether §7.7.8 also becomes
provisional or `ProxyDescriptor` is promoted into the core, `UnicastResponseRecord` cannot
freeze ahead of its own field type (§10, item 25).

### 7.8 MarshalledInstance

`MarshalledInstance` is the standard container for a serialised object that must
travel across a JERI connection or be stored independently of its class. It bundles
the DER-encoded payload with the schema needed to decode it, ensuring the data
independence property of §3.11. The schema bytes are unconditionally required — not
optional — because `MarshalledInstance` must be self-decodable without any external
service. During unicast discovery, for example, the `ServiceRegistrar` proxy arrives
in a `MarshalledInstance` before the schema registry or `SchemaAccessor` are
available.

```asn1
AtomicSerialFieldDef ::= SEQUENCE {
    wireName  UTF8String (SIZE(1..255)),
    wireType  UTF8String (SIZE(1..1024))
}

AtomicSerialSchemaRecord ::= SEQUENCE {
    className        UTF8String (SIZE(1..1024)),
    -- SHA-256(DER(parent AtomicSerialSchemaRecord)); absent when parent is Object
    parentSchemaHash OCTET STRING (SIZE(32)) OPTIONAL,
    -- ORDER-SIGNIFICANT (§3.8): field[i] corresponds to payload position i
    fields           SEQUENCE (SIZE(0..maxFields)) OF AtomicSerialFieldDef   -- §4.5
}

-- Schema version = SHA-256(DER(AtomicSerialSchemaRecord))
-- Computed from serialForm() at class-load time; no developer assignment needed.
-- Schema identity is the triple (className, parentSchemaHash, fields): the class
-- name is part of the record, so two classes with identical field lists but
-- different names produce DIFFERENT schema versions -- deliberately, since
-- namespaces are per-class (S3.9).  What requires no coordination is versioning
-- WITHIN a class: any two builds of the same class with the same serialForm()
-- produce the same digest, with no developer-assigned version number.
-- The parentSchemaHash forms a Merkle chain: the leaf class digest captures the
-- entire hierarchy schema identity.

MarshalledInstanceRecord ::= SEQUENCE {
    -- DER-encoded payload object: the hierarchy payload defined below
    -- ("Hierarchy payload layout"), encoded against the schema chain in
    -- schemaBytes.
    payloadBytes       OCTET STRING,
    -- Full AtomicSerialSchemaRecord chain for the payload, leaf class first.
    -- REQUIRED — unconditionally present (see §3.11 and §2.3).
    -- Enables data recovery without code; enables bootstrap unmarshalling during
    -- discovery before schema registry or SchemaAccessor are available.
    schemaBytes        OCTET STRING,
    -- SHA-256(DER(leaf AtomicSerialSchemaRecord)).
    -- A ROUTING HINT, not an integrity claim: the receiver MUST verify it against
    -- schemaBytes before acting on it (see "schemaDigest verification" below).
    schemaDigest       OCTET STRING (SIZE(32)),
    -- Payload encoding format identifier.
    payloadFormat      UTF8String     -- "JGDMS-STD-006/ATOMIC-DER"

    -- NOTE: there is no codebase-annotation field. The authenticated
    -- `CodebaseAccessor` channel (§8.2) is the ONLY codebase mechanism (§8.3).
    -- The record is exactly these four fields; a decoder MUST reject a record
    -- containing trailing content after payloadFormat (fail-secure, principle 6).
}
```

**Hierarchy payload layout (NORMATIVE — added v0.13; was implemented but
unspecified).** `payloadBytes` contains one outer wrapper `SEQUENCE` holding one
private per-class `SEQUENCE` for each `@AtomicSerial` class in the hierarchy, in
**superclass-first (root-first, leaf-last)** order:

```
SEQUENCE {          -- outer hierarchy wrapper
  SEQUENCE { ... }  -- root @AtomicSerial class's private SEQUENCE (first on wire)
  SEQUENCE { ... }  -- ...intermediate classes, in inheritance order...
  SEQUENCE { ... }  -- leaf class's private SEQUENCE (last on wire)
}
```

Note the order is the **opposite** of the schema chain: `schemaBytes` is leaf-first
(leaf → root), the payload wrapper is root-first (root → leaf). For a hierarchy of
`n` `@AtomicSerial` classes, schema record `i` (0-based, leaf-first) describes
payload `SEQUENCE` `n−1−i`. Within each per-class `SEQUENCE`, `fields[j]` of the
corresponding schema record describes the value at position `j` (§3.9). A
single-class object is the degenerate case: a wrapper containing one `SEQUENCE`.
The wrapper carries no class names and no discriminators — the schema chain is the
sole source of structure, which is exactly the §3.11 data-independence property.

**schemaDigest verification (NORMATIVE — added v0.13).** Before using
`schemaDigest` for anything — including the §12.4 fast-path comparison against the
local `serialForm()` digest — the receiver MUST verify that `schemaDigest` equals
`SHA-256` of the first (leaf) `AtomicSerialSchemaRecord` `SEQUENCE` in
`schemaBytes`. The cost is one hash over a few hundred bytes; skipping it lets a
sender route a payload encoded under one schema into a decode under another.
(Field-level type confusion from a lying digest gains an attacker nothing beyond
what control of `payloadBytes` already gives — `check(GetArg)` still runs — but a
format that *silently* decodes data against the wrong schema violates fail-secure
decode, principle 6.) If `schemaBytes` is absent, empty, undecodable, fails the
`parentSchemaHash` chain cross-check, is truncated (terminal record carrying a
`parentSchemaHash` — see "Chain integrity and ceilings" below), exceeds the §4.5
`maxChainRecords`/`maxChainBytes` ceilings, or does not match `schemaDigest`, the
record MUST be **rejected** — no fallback to a local or registry schema (§12.4).

**Schema is authoritative for decoding.** The `schemaBytes` embedded in
`MarshalledInstanceRecord` are the authoritative, permanent schema for decoding
`payloadBytes`. A receiver MUST use this embedded schema to populate `GetArg`,
not its own current `serialForm()`. The receiver's `serialForm()` may differ from
the embedded schema if schema and code have evolved independently — this is expected
and correct. The `@AtomicSerial` `GetArg` layer absorbs the divergence (§3.11).
Using the embedded schema rather than the current `serialForm()` ensures the data is
always decoded as it was encoded, with `GetArg` handling any difference between what
the data contains and what the code requests.

**Schema chain encoding.** `schemaBytes` contains the DER encoding of the leaf
class's `AtomicSerialSchemaRecord` followed by each parent class's
`AtomicSerialSchemaRecord` in hierarchy order (leaf → root), concatenated. Each
record in the chain is a complete, self-contained DER SEQUENCE. The decoder reads
each record in order; `parentSchemaHash` in each record provides a cross-check
against the next record in the chain.

**Chain integrity and ceilings (NORMATIVE — added under T6, chain-ceiling
adoption).** A well-formed chain is **complete**: its terminal (last, root) record
MUST NOT carry a `parentSchemaHash` — a terminal record with a dangling
`parentSchemaHash` is a **truncated chain** and MUST be rejected. (Without this
check, a truncated chain `{leaf}` and the full chain `{leaf, parent, root}` yield
the same leaf digest from different `schemaBytes`, breaking the injectivity of
`schemaDigest` over chain bytes.) The adjacent-pair cross-check (each record's
`parentSchemaHash` equals the next record's schema version digest, and every
non-terminal record MUST carry one), the completeness check, and the §4.5 chain
ceilings (`maxChainRecords`, `maxChainBytes` — metered **during** the chain-decode
loop, rejecting on breach before further records are parsed) apply identically at
**every** chain decode site: the top-level `MarshalledInstanceRecord` and each
nested `@AtomicSerial` field record's embedded chain. All of these are hard decode
rejects (fail-secure, principle 6) — never a skip, default, or fallback.

**Schema version comparison.** After the mandatory verification of `schemaDigest`
against `schemaBytes` (above), the receiver computes
`SHA-256(DER(leafAtomicSerialSchemaRecord))` from its own `serialForm()` and
compares it to `schemaDigest`. A match indicates case (a) from §3.9 — primary path,
all fields present, and (because the digest is verified) the local schema and the
embedded schema are byte-identical, so either may be used. A mismatch indicates
case (b) — schema version differs; the embedded schema is used and `GetArg`
defaults handle divergence.

**`GetArg` population.** Using the schema in `schemaBytes`, the decoder reads
`payloadBytes` sequentially, populates `GetArg` completely (all fields from the
schema), then invokes the `(GetArg)` constructor chain. Unrequested fields are
stored in `GetArg` memory until construction completes, then released for GC.

### 7.9 DER object stream: item tags and boxed scalars (ObjectOutput contract)

> **Moved from STD-008 §15.2 (RL-JGDMS-0254, 2026-11-29).** The byte encoding of the
> object-stream items is wire-format material and lives here. No rule changed and no trunk
> text was dropped. Apart from section numbers and cross-references, these are the
> rewordings (compared with STD-008 at trunk `66ab63b67`): (1) the section title, which was
> "What rides which channel (ObjectOutput contract)"; (2) "with STD-006 DER primitives"
> became "with the DER primitives of this standard"; (3) in §7.9.1, "STD-006's `AnyElement
> CHOICE`" became "The `AnyElement CHOICE` of §3.12"; (4) in §7.9.1, the sentence "No ASN.1
> module accompanies this document …, so there is no `.asn1` grammar to update for this
> increment" was replaced by a statement of what the STD-006 module carries (`[15]` and the
> field-level `AnyElement`) and does not carry (item tags `[0]`-`[14]` and `[16]`); (5) in
> §7.9.3, the sentence that records the COLL-1 ratification is new; (6) this note is new.
> The admission rules for enum, array, proxy and nested-object items stay in STD-008 §16
> and §17.1.1 until the operator decides D5-D10. The byte encodings of the `[7]` and `[9]`
> items are still in STD-008 §17.1 and §17.2 (§10, item 29). The `-0.0` rule inherited
> through §7.6.2.1 (the `[12]`/`[13]` boxed items below) is not ratified in this pass (§10,
> item 24).

- **Primitives** go through the TYPED methods (`writeInt`/`readInt`, `writeBoolean`, …) —
  the JERI dispatcher reads arguments using the method's declared parameter types, so
  primitives are not self-describing. Encoded directly with the DER primitives of this standard:
  boolean→BOOLEAN, byte/short/int/long→INTEGER (range-checked, `WireTypes`),
  `writeUTF`/String→UTF8String, `write(byte[])`→OCTET STRING. `float`/`double`/`char` were
  originally **deferred in §7.6 (S7.6)**, but that deferral was **LIFTED 2026-06-14** —
  see §7.6.2 for the strict-canonicalization design (IEEE-754 OCTET STRING /
  Unicode-codepoint INTEGER) that now ships on this same typed channel.
- **Objects** go through `writeObject`/`readObject` (self-describing). Each is one
  DER-tagged item (a CHOICE keyed by context tag):
  - `[0]` NULL — null reference.
  - `[1]` an `@AtomicSerial` object: the §7.8 `MarshalledInstanceRecord` (embedded schema
    + payload) — self-describing class + data-independent decode. Construction MUST validate
    `@AtomicSerial` (reuse `SchemaGenerator`/`ObjectCodec`); a non-`@AtomicSerial`,
    non-value object is **rejected** (`UnsupportedOperationException` / fail-secure — the
    restricted model).
  - `[3]` String (UTF8String), `[5]` `byte[]` (OCTET STRING), `[7]` enum constant
    (STD-008 §17.1), `[8]` a bare `java.lang.reflect.Proxy`, `[9]` a top-level value array
    (STD-008 §17.2).
  - `[16]` a top-level `Collection`/`Map` **VALUE** — see **§7.9.3** below (COLL-1).
    Emitted ONLY by the typed `writeCollection(coll, declaredToken)` entry point; the untyped
    `writeObject` still **rejects** a bare collection (`@AtomicSerial`-restricted) — a bare
    collection has no declared discipline, so the caller MUST supply the token.
  - `[2]`/`[4]`/`[6]`/`[10]`-`[14]` boxed scalars — see **§7.9.1** immediately below.
    (This numbering supersedes an earlier draft note that named `[2]` "reserved, NOT used"
    and `[4]` "a boxed primitive" singular/unallocated; `[2]` is now assigned per §7.9.1
    and there was never a decode-time special case pinned to that specific numeral — see
    §7.9.1's security-rationale paragraph.)
  - `[15]` the **stream-format version octet** (`8F 01 01`) — **NOT an object item**: the
    mandatory FIRST TLV of every DER object stream, registered in **§7.9.2** below
    (STD-006 Appendix C §C.5.2). A `[15]` anywhere other than first-TLV position — a
    second one, or one presented as an item — is rejected by the `readObject` catch-all.
  - Anything else (arbitrary `Serializable`, a plain `Object` graph, …) is **rejected**
    (`UnsupportedOperationException` / fail-secure). There is no back-reference tag in the
    grammar at all (STD-008 §15.3): any context tag number this codec does not explicitly
    recognise — including a would-be back-reference marker — is rejected fail-secure.

#### 7.9.1 Boxed scalar top-level items (increment; unblocks A1)

**Motivation.** Outrigger wraps each `Entry` field in its own top-level
`MarshalledInstance` (`EntryRep.java:338`/`:406`, `SOW-Entry-ATOMIC-DER-Migration.md` §2.2);
a field whose declared type is a boxed primitive (`Integer`, `Long`, `Boolean`, …) therefore
reaches `writeObject` as a **top-level** item, not as a declared-type field inside an
`@AtomicSerial` record. Before this increment every such value fell through to the final
`@AtomicSerial`-restricted branch and threw `UnsupportedOperationException` — the exact gap
that SOW's A1 names as blocking. Reggie has the identical shipped gap on any entry field of
a boxed-scalar type. This increment is the gating fix; wiring Outrigger's/Reggie's
per-field marshalling to use it is out of scope here (that SOW's A1/A3 own that wiring).

**Tag allocation.** Eight DISTINCT context tags, one per boxed type:

| Tag    | Type        | Wire content |
|--------|-------------|--------------|
| `[2]`  | `Boolean`   | canonical BOOLEAN octet (`0x00`/`0xFF`) |
| `[4]`  | `Byte`      | canonical minimal INTEGER content |
| `[6]`  | `Short`     | canonical minimal INTEGER content |
| `[10]` | `Integer`   | canonical minimal INTEGER content |
| `[11]` | `Long`      | canonical minimal INTEGER content |
| `[12]` | `Float`     | canonical 4-byte IEEE-754 OCTET STRING content (§7.6.2.1 rules) |
| `[13]` | `Double`    | canonical 8-byte IEEE-754 OCTET STRING content (§7.6.2.1 rules) |
| `[14]` | `Character` | canonical Unicode-codepoint INTEGER content (§7.6.2.2 rules) |

`[2]`/`[4]`/`[6]` fill the gaps the original `[0]`/`[1]`/`[3]`/`[5]`/`[7]`/`[8]`/`[9]`
allocation left unused; `[10]`-`[14]` is a contiguous run for the remaining five boxed
types once the gaps ran out. All eight are **PRIMITIVE** (non-constructed) tags — a boxed
scalar carries a single inert value, never a nested TLV.

**Why eight tags, not one shared "boxed primitive" tag.** `byte`/`short`/`int`/`long` all
encode on the wire as the identical DER INTEGER content (a minimal two's-complement byte
string); at top level there is no schema to consult, so the context tag is the ONLY type
carrier. A single shared tag could not tell a boxed `Integer` holding `5` apart from a
boxed `Long` holding `5` on decode — exactly the distinct-tag hazard board guidance §2.1 H2
calls out. Each boxed type therefore gets its own tag and MUST decode back to that exact
box (an `Integer` never decodes as a `Long`), satisfying byte-for-byte type preservation.

**Canonical encoding — reuses the existing typed-primitive writers, one encoding per
value (H1).** `byte`/`short`/`int`/`long` reuse the same minimal two's-complement content
`writeByte`/`writeShort`/`writeInt`/`writeLong` already produce; `float`/`double` reuse the
§7.6.2.1 canonical IEEE-754 content (canonical NaN, `-0.0`→`+0.0`); `char` reuses the
§7.6.2.2 codepoint-INTEGER content (BMP, non-surrogate). A boxed value and its
declared-type field-level counterpart are therefore never given two different encodings of
the same value — required for Outrigger's byte-compare entry matching
(`MarshalledInstance.equals`/`hashCode` compare/hash `payloadBytes` only, §2.3 of the
Entry-ATOMIC-DER SOW).

**Canonical decode — reject, not tolerate (fail-secure, H1/principle 6).** Decode applies
the identical canonical-form checks the corresponding typed-primitive reader already
enforces: non-minimal INTEGER (non-minimal leading `0x00`/`0xFF`) rejected; a BOOLEAN octet
other than `0x00`/`0xFF` rejected; a `float`/`double` OCTET STRING of the wrong length, a
non-canonical `-0.0` bit pattern, or a non-canonical NaN bit pattern rejected (§7.6.2.1);
an out-of-range or surrogate codepoint rejected (§7.6.2.2); a decoded value outside the
target box's numeric range (e.g. a `[4]` boxed-`Byte` item whose INTEGER content decodes to
`200`) rejected.

**Security rationale — a deliberate, narrow relaxation, not a general one.** The top-level
`@AtomicSerial`-restriction (§7.9 above) exists because an arbitrary `Serializable`/
`Object` graph is a gadget surface: unbounded class graph, attacker-controlled
constructors/`readObject`, no schema to bound decode. A boxed scalar is categorically
different — it is an **inert VALUE** with no object graph, no constructor to run beyond
e.g. `Integer.valueOf`/`Boolean.valueOf` (no attacker-influenced work), and no
`readObject`/gadget surface — the same admission category the format already grants
`String` (`[3]`) and `byte[]` (`[5]`) above. This increment extends that existing,
already-admitted category to the remaining scalar VALUE types; it does **NOT** admit
arbitrary `Serializable`, does **NOT** add a new constructed/object-graph tag, and does
**NOT** relax the `@AtomicSerial`-restricted fallthrough for anything that is not one of
the named value-kinds.

**Relationship to §3.12's `AnyElement` scalar tags (a DIFFERENT namespace).**
The `AnyElement CHOICE` of §3.12 (the `ObjectCodec`/field-level polymorphic-slot scheme) also
numbers its scalar arms `[0]`-`[9]` (`scalarBoolean [0]` … `scalarBytes [9]`). That is a
separate grammar, decoded only for a polymorphic **field** value nested inside an
already-identified `@AtomicSerial` record's own payload bytes — never for a top-level
stream item. The two numeric spaces happen to overlap (e.g. this increment's `[2]`
boxed-`Boolean` vs. `AnyElement`'s `scalarShort [2]`) but no decoder ever reads one
grammar's tag against the other's meaning: `DerObjectStreamCodec.readObject` only ever
dispatches on the outermost item of a `writeObject`/`readObject` call; `AnyElement` bytes
only ever appear inside a payload already routed there by `ObjectCodec`'s own decoder. This
section is prose-normative. The ASN.1 module (`asn1/JGDMS-STD-006-v0.13.asn1`) carries the
`[15]` `StreamFormatVersion` (Appendix C stream layer) and the field-level `AnyElement`; it
does not carry the object-stream item tags `[0]`-`[14]` and `[16]`.

**Tests (`DerObjectStreamBoxedScalarTest`, `jgdms-der`).** Round-trip type-preservation for
all eight boxed types; byte-identical determinism (same value ⇒ same bytes, both across
independent encode calls and across genuinely distinct object instances); canonical-form
REJECT probes (non-minimal INTEGER, non-canonical BOOLEAN, wrong OCTET STRING length,
non-canonical NaN/`-0.0`, out-of-range decoded value, surrogate codepoint, unassigned
context tag); a String/enum top-level regression confirming the pre-existing paths are
unchanged; and the A1-motivating end-to-end case — a boxed `Integer`/`Long`/`Boolean`
through a full `ATOMIC_DER` `MarshalledInstance` round-trip, with two independently
constructed equal values asserted to produce byte-identical payloads (the property
Outrigger's byte-compare matching needs).

#### 7.9.2 Tag `[15]` — the stream-format version octet (STD-006 Appendix C §C.5.2)

**Registration (closes Appendix C §C.13.3 item 2; T2, 2026-07-24).** Context tag `[15]`
(tag byte `0x8F`, PRIMITIVE) is allocated as the **stream-format version octet**: the
mandatory first TLV of every DER object stream, content exactly one octet naming the
stream-format version (Appendix C = version `0x01`; wire bytes `8F 01 01`). It was the
next free value after the object-stream item tags `[0]`–`[14]` above, confirmed
unallocated at registration time.

- It is **not an object item** and never rides `writeObject`/`readObject`: it is stream
  framing, emitted once at stream open and verified/consumed at stream open. A stream
  that does not begin with it (including the superseded pre-dedup trunk encoding, whose
  first TLV is an item tag), a version TLV with content length ≠ 1, an unknown version
  octet, a second `[15]`, or a `[15]` in item position is a **hard reject** — there is
  no unversioned form and no fallback (Appendix C §C.5.2, §C.9).
- Version `0x01` **means** the Appendix C grammar at every chain site (mandatory
  per-stream schema-chain dedup: `DedupMarshalledInstanceRecord` at the `[1]` item and
  `DedupNestedAtomicRecord` at nested sites, first-occurrence `fullChain [0]` /
  subsequent `chainRef [1]` under the pinned rule). A future grammar revision assigns
  `0x02`; it never reuses `0x01`.
- The **record-level capture context** (the standalone `MarshalledInstance` capture
  path, Appendix C §C.1.2 item 3) is not an object stream: it carries no `[15]` TLV and
  no dedup productions — §7.8's canonical record-level forms only.
- Future item-tag allocations in this registry continue from `[17]` (`[16]` is assigned to
  the top-level collection VALUE item, §7.9.3 below).

#### 7.9.3 Tag `[16]` — top-level `Collection`/`Map` VALUE (COLL-1)

**Motivation.** The enabling layer for collection-valued entry match-contract fields: a bare
`Collection`/`Map` reaching `writeObject` as a top-level item today dies at the
`@AtomicSerial`-only fallthrough. COLL-1 lifts that **narrowly**, via a *typed* entry point
`writeCollection(coll, declaredToken)` that emits a new self-describing item `[16]
CTX_COLLECTION` (constructed context tag, single-byte `0xB0`). The untyped `writeObject`
is **unchanged** — it still rejects a bare collection, because a bare collection carries no
declared ordering discipline and the discipline is not sniffable from the runtime instance
(STD-006 §3.8). Only the token-supplied path emits `[16]`.

**Content.** Modelled byte-for-byte on the `[9]` array item:
`content = UTF8String(collectionWireType) ++ collectionTLV`, where `collectionTLV` is
**exactly** `ObjectCodec.encodeCollection(value, token, …)` — an ASN.1 `SET OF` (outer
`0x31`) for the CANONICALISE disciplines (`set:`/`bag:`/`map:`) or a `SEQUENCE OF` (outer
`0x30`) for the PRESERVE disciplines (`orderedset:`/`list:`/`orderedmap:`), Option-A tagging
per STD-006 §3.8.

**Decode** parses the token, validates its grammar, cross-checks the Option-A outer tag
against the token (a `set:` token over a `0x30` body is a lying encoding → reject), then
delegates to `ObjectCodec.decodeCollection`, reusing its full defensive stack unchanged:
attacker-token depth guard (`MAX_NESTING`), element-count cap (`MAX_COLLECTION`),
strictly-ascending / non-decreasing §11.6 order enforcement + duplicate rejection for the
canonicalise disciplines, and gated element reconstruction into immutable wrappers with
**zero methods invoked on any decoded element** (an `@AtomicSerial` element passes the same
`DeSerializationPermission("ATOMIC")` / `check(GetArg)` door as any other nested record — no
second door).

**Canonical crux (G1).** The `[16]` encoding is a **pure function of `(declaredToken,
value)`**: under a canonicalise token the same multiset yields identical bytes across senders
and implementations (octet-sorted §11.6); under a preserve token the transmitted order *is*
the value. This is what lets a collection later serve as a match-contract field slice, and it
is byte-identical to the same value carried as a collection **field** inside an
`@AtomicSerial` record (one encoding per value, H1). Because the encoding must not depend on
stream position, the `[16]` interior is **excluded from schema-chain dedup** — see STD-006
Appendix C §C.6.5a. **[COLL-1 RATIFIED as written — RL-JGDMS-0133, 2026-11-20, freeze
decision 17.]** (Appendix C is not edited in this pass; §10, item 26.)

**Ordered-shape decode (Q3 / COLL-2 hand-off).** A declared `SequencedSet`/`SequencedMap`
(the JDK 21+ interface way to declare encounter order) maps to `orderedset:`/`orderedmap:`
(PRESERVE_ORDERED), and the PRESERVE_ORDERED decode returns an immutable wrapper that
**implements** `SequencedSet`/`SequencedMap` — so COLL-2 can assign a decoded value directly
to an interface-declared entry field with **no coercion**. `set:`/`map:` stay plain
`Set`/`Map`; `SortedSet`/`SortedMap`-declared fields keep the sorted wrapper (already a
`SequencedSet`/`SequencedMap`).

---

## 8. Codebase Annotations — Deprecated for Removal

Codebase annotations **do not appear** in the ATOMIC DER wire format. This section
records why, and where code identity does travel.

### 8.1 What Codebase Annotations Were

Java Object Serialization embeds URL annotations in the stream alongside each
class descriptor. The intent was to allow a receiver to locate and load class
definitions it did not already have. In the Java RMI / Jini context this produced a
family of well-documented failures (Warres, 2006, SMLI TR-2006-149):

- **Type conflicts** — classes loaded from different codebases are distinct types
  even when their class files are identical. Multi-service interactions
  (`ClassCastException` across service composition and orchestration) arise directly.
- **Codebase annotation loss** — a class resolved locally during unmarshalling
  inherits the local process's codebase annotation when later marshalled onward,
  losing the original source.
- **Codebase annotation mixing** — an object graph containing both local and
  downloaded classes carries mixed annotations; the receiver maps them to sibling
  codebase loaders, causing type incompatibilities.
- **Stale content** — JAR file caching by URL means an updated codebase is invisible
  to a client that already cached the previous bytes.
- **Codebase configuration errors** — deployers specify `java.rmi.server.codebase`
  manually; misconfigurations (wrong host, `file:` URLs, missing JARs) produce
  run-time failures that cannot be detected at compile time.
- **DNS trust.** URL-based codebase identity trusts DNS to resolve names
  consistently, exposing the permission grant model to DNS poisoning and URL replay
  attacks. The same URL can serve different bytes; a grant tied to a URL is therefore
  a grant tied to a DNS name rather than to a specific artifact.

### 8.2 The JGDMS Replacement Architecture

JGDMS replaces the in-stream annotation mechanism entirely with two orthogonal,
authenticated channels:

**Channel 1 — JAR discovery: `CodebaseAccessor.getClassAnnotation()`.**
The service proxy implements `CodebaseAccessor`, a JGDMS interface. After the client
establishes a JERI connection and verifies the server's SPIFFE workload identity over
TLS, it calls `getClassAnnotation()` as an authenticated remote method. The returned
URL list is the set of JARs the proxy requires. Because the call goes over an
authenticated TLS channel (the server's SVID has already been verified), the URL list
is server-asserted under a proven identity, not an in-band hint in the serialization
stream that any intermediary could have substituted.

`PreferredProxyCodebaseProvider` receives this URL list, downloads the JARs,
and submits them to the VerdictRegistry before constructing any class loader.
`LoadClassPermission` is granted (via `DynamicPolicyProvider`) only after a `COMPLIANT`
verdict is confirmed, and only for a JAR whose SHA-256 matches a policy `DigestGrant`
entry. The URL is a locator; the SHA-256 is the security-relevant identity.

**Channel 2 — Code identity in the ACC: `DigestCodeSourceRecord` (§7.2).**
Once a JAR is loaded, the class's `ProtectionDomain` carries a `DigestCodeSource`
whose `byte[] digest` is the SHA-256 of the actual JAR bytes (§7.3). When the
`AccessControlContextRecord` is transmitted over the JERI wire, the domain's
`DigestCodeSource` identity travels in the `digest` arm of a `ReducingDomainRecord`
(§7.2), including this digest. The receiver can therefore identify which code produced
the calling domain — by content hash, not by URL — and re-verify it at policy time before
deciding whether to accept the domain into its policy evaluation.

This architecture eliminates every failure class enumerated in §8.1:

| Warres (2006) failure class | JGDMS replacement |
|---|---|
| Type conflicts from sibling codebase loaders | `DigestCodeSource` identity is hash-based; the same bytes from different URLs produce the same domain identity |
| Codebase annotation loss | No in-stream annotation to lose; JAR identity is the SHA-256 pinned at load time |
| Codebase annotation mixing | Not applicable — no annotations in the stream |
| Stale content | `digestCache` pins the first-seen hash for a URI for the JVM session; a changed JAR produces a hash mismatch, not a silent stale read |
| Configuration errors | `CodebaseAccessor.getClassAnnotation()` is an authenticated API call; there is no `java.rmi.server.codebase` system property to misconfigure |
| DNS trust / URL replay | Grants are `DigestGrant`-conditioned on SHA-256; a URL change or DNS substitution produces a hash mismatch |

### 8.3 Implications for the ATOMIC DER Wire Format

The DER object stream carries **no codebase annotation field** at any level —
not per-object, not per-frame, not as a stream header. There is no frame-level
codebase table, no URL annotation alongside class descriptors, no concept equivalent
to `java.rmi.server.codebase`. (This holds without exception, including §7.8
`MarshalledInstanceRecord` and the EntryRep-v2 record, which has no `codebase` field —
RL-JGDMS-0192, 2026-11-21. Downloadable entry classes may return only as a separate
authenticated record. Such a record would name code by its digest; a URL in it would be a
location only — RL-JGDMS-0253.)

Code identity reaches the receiver via the `AccessControlContextRecord` (§7.2), which
is a first-class wire type in its own right. That is the complete code-identity
mechanism. Object bodies carry only field values.

**[PROPOSED - operator]** (tied to §10, item 29(a).) A field value is data. A decoder
never treats a decoded value (a `String`, a `URL`, a `URI` or any other field value) as a
place to load classes from. While it decodes a stream, it resolves classes only by name,
through the loader the endpoint assigned (§3.12, fence 2), and never through a location
carried in that stream. Today the one path from a location to code is §8.2, Channel 1: an
authenticated call made after decoding, followed by the verdict and digest checks. Two
points qualify "today". STD-008 §17.1 currently resolves enum classes through the
thread-context loader (STD-008:1097-1099), which §3.12 (fence 2) does not allow (§10,
item 29(a)). And a future separate authenticated record for downloadable entry classes
(RL-JGDMS-0192) would be a second path from a location to code; it would name the code by
its digest.

`AtomicMarshalOutputStream` already reflects this: the `writeCodebaseAnnotations`
constructor parameter defaults to `false`, making the existing Java-serialization
stream annotation-free in current JGDMS deployments. The DER format formalises the
permanent absence of annotations as a property of the encoding, not a runtime flag.

**Migration note.** Existing JGDMS deployments using `writeCodebaseAnnotations=false`
(the default) require no changes to their object-stream content. The only
stream-level change is the encoding format itself (DER replacing Java serialization
bytes). Code that reads the stream-level codebase annotation (`annotateClass` /
`annotateProxyClass` / `readAnnotation`) has no DER equivalent and must be removed
during the migration.

---

## 9. Conformance

A conforming implementation:

1. Encodes and decodes all §6 wire types per their §7 ASN.1 modules using DER.
2. Enforces every schema `SIZE`/value constraint as a hard, fail-secure bound
   *before* allocation.
3. Rejects (no object constructed) on any decode failure, constraint breach, unknown
   closed-enumeration value, or disallowed algorithm OID.
4. **Rejects any encoding that would require a back-reference or produce a cycle in
   the object graph (§3.7).** Since DER cannot express a back-reference and no schema
   module defines one, this is satisfied by schema conformance; it is stated
   explicitly so the acyclic property is treated as a security requirement, not an
   incidental encoding property. There is no frame-level codebase table and no object
   reference (§8.3, RL-JGDMS-0192). Two constructs look like references but name no
   object: the Appendix C `chainRef`, which names a schema chain already sent in the same
   stream, and the pending second exception of §3.7 (the STD-011 binding list), which is
   not accepted yet (§10, item 27).
5. **Preserves the order of order-significant sequences (§3.8)** — principal chains,
   certificate paths, arrays, linked lists, stack traces — and must not reorder,
   deduplicate, or canonicalise them. For a collection whose declared type does not
   guarantee a deterministic iteration order (`HashSet`, `HashMap`, `ConcurrentHashMap`;
   the concurrent insertion/FIFO and priority collections — see item 14), wire order is
   instead **canonicalised** by the encoder (§3.8 octet-sort), not left to the receiver;
   the constructed object still imposes uniqueness and null-policy after validation.
   Collection element order is thus always fixed on the wire — preserved for
   deterministic-order types, canonicalised for the rest (see item 14) — never
   receiver-imposed from arbitrary
   bytes.
6. Preserves `SEQUENCE OF` ordering where ordering is semantically required (§7.1
   Subject order and principal-chain order, ACC domain order, §7.6 stack-trace order).
7. **Carries externally-produced DER structures — X.509 `Certificate`, X.501 `Name`
   (`X500Principal`), nested signatures — as opaque `OCTET STRING` octets captured
   verbatim from `getEncoded()`, and never parses, re-encodes, sorts, or
   re-canonicalises them (§3.8 opaque-octet carve-out).** A conformance suite MUST
   demonstrate byte-for-byte survival of a non-strict-DER ("BER-ish") certificate and
   of a `Name` bearing a `TeletexString` attribute value.
8. Computes signatures over the canonical DER of the `tbs` (§7.4.1), and over the
   applicable `MulticastAnnouncementTbs`/`MulticastRequestTbs` `SEQUENCE` — which
   binds the signed-but-not-transmitted format name and protocol version ahead of
   the record fields — for record-level signatures (§7.7.7), verifying against the
   received octets without re-encoding them.
9. Runs the STD-001 `check()` validation contract on decoded values before treating
   any object as constructed.
10. Replicates the encoder obligations documented here — the order-significant
   domain/principal sequences of §3.8 / §7.1 / §7.2 (preserved, never sorted or
   deduplicated) and the `jrt:/java.base` exclusion of §7.2 (encoder drops it, decoder
   refuses it) — so that JVM and non-JVM encoders produce byte-identical output for
   identical logical content (required for any signature-bearing type) and no encoder
   transmits the always-privileged platform domain.
11. **Decodes strictly from the published modules (§4.5).** Every `OPTIONAL`
   component is tag-distinguishable; no positional/count-based disambiguation
   exists or is permitted. No module carries `DEFAULT`; a decoder does not need —
   and must not implement — DER default-omission handling for this format.
12. **Encodes the hierarchy payload in root-first wrapper order and maps it against
   the leaf-first schema chain** exactly as §7.8 "Hierarchy payload layout"
   specifies (schema record `i` ↔ payload `SEQUENCE` `n−1−i`).
13. **Verifies `schemaDigest` against `schemaBytes` before any use, and rejects**
   any `MarshalledInstanceRecord` whose embedded schema is absent, undecodable,
   chain-inconsistent, or digest-mismatched (§7.8, §12.4). No local-schema or
   registry fallback exists at decode time.
14. **Applies the §3.8 encounter-order discipline to collection-valued fields.**
   Preserves the encounter order of collections whose declared type guarantees a
   deterministic iteration order — the sequenced backbone (`List`, `Deque`,
   `LinkedHashSet`, `LinkedHashMap`, `SortedSet`/`TreeSet`, `SortedMap`/`TreeMap`),
   `EnumSet`/`EnumMap` (natural ordinal order), the concurrent sorted collections
   `ConcurrentSkipListSet`/`ConcurrentSkipListMap`, and `CopyOnWriteArrayList` — plus
   arrays (including `byte[]`) and the intrinsic sequences of §3.8, never reordering or
   deduplicating them; and octet-sorts the non-deterministically-ordered types
   (`HashSet`, `HashMap`, `ConcurrentHashMap`; the concurrent insertion/FIFO collections
   `CopyOnWriteArraySet`, `ConcurrentLinkedQueue`/`ConcurrentLinkedDeque`, the blocking
   queues/deques `ArrayBlockingQueue`/`LinkedBlockingQueue`/`LinkedBlockingDeque`,
   `LinkedTransferQueue`, `DelayQueue`, `SynchronousQueue` — whose insertion/FIFO order is
   concurrency-dependent; and `PriorityQueue`/`PriorityBlockingQueue`, whose iterator
   disclaims order) into the §3.8 canonical order, never deriving order from any
   `hashCode`/`identityHashCode` or hash-bucket iteration. It **MUST** treat
   serialized byte-equality as **order-sensitive** for preserved types, and stricter
   than object `equals` for the insertion-ordered `LinkedHashSet`/`LinkedHashMap` — i.e.
   it must not assume that object `equals` implies byte-equality for those two types
   (§3.8, Appendix D §D.1). A canonicalise collection is a **`SET OF`** (tag `0x31`) and a preserve
   collection a **`SEQUENCE OF`** (tag `0x30`); a conformant decoder **MUST reject** a
   canonicalise collection not in §11.6 ascending order, the wrong container tag, a
   duplicate in a `set:`/`orderedset:`/`map:`/`orderedmap:` field, and a count exceeding
   `maxCollection` (§3.8, §4.5, §7.6). This obligation is **live**: all six collection
   tokens, the §11.6 order check, and the `maxCollection` cap are built (branch
   `der-collection-codec`), enforced by every conformant decoder, JVM and non-JVM alike.
15. **Encodes and decodes the object stream per §7.9, §7.6.2 and Appendix C.** The item
   tags are those registered in §7.9; a boxed scalar uses its own tag and decodes back to
   that exact box (§7.9.1); the `[15]` stream-format version octet is the first TLV, once
   (§7.9.2); `float`, `double` and `char` use the canonical forms of §7.6.2 and every other
   form is rejected on decode. The `-0.0` rule inside §7.6.2 is not ratified, so this item
   is subject to §10, item 24 on that one point.

---

## 10. Open Questions Carried Forward

Consolidated list of every **[OPEN]** above, for the next working session:

1. §4.4 — **RATIFIED (Peter, 2026-07-06): OID-rooted** type discrimination
   (`TypedWireObject { typeId OID, body OCTET STRING }`, single discriminator per board
   H3). Root registrant = **Zeus Project Services Pty Ltd**; arc
   `zeusProjectServices → jgdms(1) → atomicDer(1) → wireTypes(1)`; `typeId`s under
   `…atomicDer.wireTypes`. **RESOLVED (2026-11-18): `<PEN>` = 66213**, the existing IANA PEN of
   Zeus Project Services Pty Ltd (replaces the placeholder `999999`).
2. §5.2 — **RESOLVED**: §5.2 withdraws the protocol-version-byte successor; there is no
   `0x03` marker to choose.
3. §7.1 — **RATIFIED (RL-JGDMS-0133, 2026-11-20, freeze decision 16):** the `PRINCIPAL_CTORS`
   allow-list stays in the validation layer, not the schema.
4. §7.2 — **RESOLVED (v0.12)** against `RemoteContextCodec`: ACC records are
   codebase-only (no principals and no permissions on the wire; the receiver stamps
   authenticated mTLS principals). The `verifiableDomains`/`anonCount` split is withdrawn
   — every reducing domain is transmitted inline, discriminated by `kind` — **except** the
   `jrt:/java.base` platform domain, whose exclusion is **required** (encoder drops,
   decoder refuses) and was a privilege-escalation bug until fixed in v0.12.
5. §7.3 — **RESOLVED** against `java.security.DigestCodeSource` (DirtyChai): identity
   `(uri, certificates, digestAlgorithm, digest)`, bounds match §4.5
   (`maxCerts`=100/`maxCertLen`=64 KiB/`maxDigestLen`=512), algorithm from the source
   `ALLOWED` set. **§7.3.1 verification policy RATIFIED (Peter, 2026-07-06):** the
   `transient boolean unverified` flag (accessor `unverified()`) does **NOT** travel;
   decode reconstructs by direct field-set of the transmitted digest (never
   re-compute/re-download — TOCTOU), forces the **UNVERIFIED** state, and the receiver
   verifies **only** against code already present or being loaded anyway — **never
   download-to-verify**. Authority-classified **safe as structured DER** given that
   policy (§7.5 principle). **Sub-item RATIFIED (RL-JGDMS-0133, 2026-11-20, freeze decision
   16):** the per-cert `getType()` string is dropped (source constrains it to `"X.509"`,
   redundant). The `httpmd:` fragment normalisation into an explicit `digest` field still
   applies.
6. §7.4 — **RESOLVED**: field lists confirmed against the `@AtomicSerial` classes in
   `au.net.zeus.jgdms.api.codebase` (`AnalysisRequest`, `JarAnalysisReport`,
   `RegistryVerdict`, `CrashReport`; **no `SignedVerdict` class** — signatures are
   inline `byte[]` fields, not a `SignedObject` wrapper). Authority-classified **safe as
   structured DER** (signature-verified / content-hash-self-verified, §7.5 principle).
   **Signature TBS RATIFIED (Peter, 2026-07-06): the canonical DER of each record's
   signed fields** (signature field excluded; per-record coverage table in §7.4),
   replacing the as-built `writeUTF`-based `canonicalBytes()`. **Clean break** — SCAP
   unreleased → no legacy verdicts, no dual-format, no signature-format versioning.
   The implementation follow-up is done (§7.4: all three classes sign and verify the DER
   TBS). `ClassAnalysisResult`'s serialForm is extracted (§7.4). No enumerant numbers exist:
   every enumeration, including `VerdictType`, is carried as the `UTF8String` of its constant
   name (agreed unanimously by the decisions board, 2026-11-20, freeze decision 7).
   RL-JGDMS-0197 is a different matter: the unsigned `constrainableProxyVerdict` field,
   now covered by the signature (§7.4).
   Codebase trust is keyed by digest, not URL (RL-JGDMS-0253; see item 22).
7. §7.5 — **RATIFIED (Peter, 2026-07-06): `PermissionGrant`/`DigestGrant` are NOT
   structured DER** — carried as their STD-004 textual policy-grant form and re-parsed
   through the trusted policy parser (never reconstituted from serialized object state;
   authority-forgery/gadget vector). Source-corroborated: `PermissionGrant` does not
   implement `Serializable`; `DigestGrant.readObject` throws. Establishes the §7
   governing authority-vs-signature principle.
8. §7.6 — **Substituted-type set RESOLVED from source** (adds `Uuid`, `Marker` the table
   omitted). `Date` **RATIFIED** epoch-millis `INTEGER`. `Permission` **RATIFIED**
   string-form + reparse (structured form withdrawn). `MarshalledObject` was ratified
   2026-07-06 as a nested `MarshalledInstanceRecord` and is since **withdrawn**: it is
   not a DER type (§7.6, RL-JGDMS-0373). `maxNesting` = 16 (**RATIFIED**,
   RL-JGDMS-0133). `URL`/`URI`/`File`/`UID`/`Properties`/`StackTraceElement`
   **RESOLVED from source** (external-form strings; `File`→`file:` URI; `Properties`
   values always `String`). `Uuid` is a 16-byte `OCTET STRING` (freeze decision 9, agreed by
   the decisions board). `Throwable`: **RATIFIED 2026-07-06** — the safe subset (the old
   "[PROPOSED] … Peter to choose field set" text is stale; §7.6 carries the ratification).
   **[OPEN — freeze decision 5]** `ThrowableRecord.className` and `message` are unbounded in
   the ASN.1 form. The board agreed to bound them but noted that there are two Throwable
   wire forms, that the code counts UTF-16 chars and not octets, and that the
   `StackTraceElement` strings are unbounded. No number is ruled (the carrier `className`
   is 1..2048 octets, §4.5). (`Float`/`Double`/`Character` RESOLVED — §7.6.2.)
9. §7.7.1 — **`hashAlgorithm` admits only `1` (RL-JGDMS-0196)**: ATOMIC DER
   `SHA-256(DER(EntrySchemaRecord))`, 32 bytes. The legacy 64-bit hash (enumerant `2`) is
   withdrawn, and the old link of this item to open item 21 was a mis-reference
   (RL-JGDMS-0133, freeze decision 6). The sidecar records that carry the tag are in the
   provisional Appendix D.
10. Appendix D — **[OPEN — freeze decision 11]** whether array-valued `EntryWireField`
    types (e.g. `String[]`) are permitted. The board found the premise "the built
    `SchemaGenerator` rejects arrays" false: it accepts single-dimension arrays. Undecided.
11. Appendix D — **`void`** in `TypeDescriptor` is `typeName` `"void"`, as design intent
    (freeze decision 12, RL-JGDMS-0195). The board named an alternative, an `OPTIONAL`
    `returnType`. Whether the `ServiceSpecRecord` operation set suffices for embedded device
    interface patterns is not settled.
12. Appendix D — the 64-attribute limit is the §4.5 ceiling `maxAttributes` (freeze decision
    13, agreed by the board; a profile choice, not a Jini limit). Interface identity is the
    interface **name string** (RL-JGDMS-0194, freeze decision 8); the Registrar computes any
    interface hash locally and never trusts one received on the wire.
13. §7.7.6 — **RESOLVED (v0.13).** The prior text conflated `Lease.ANY` (`-1`, "any
    duration acceptable") with `Lease.FOREVER` (`Long.MAX_VALUE`). Both are now
    distinct named values (`leaseAny`, `leaseForever`); `requestedDuration` admits
    both, `expiry` admits only `leaseForever`.
14. §7.7.7 — **RESOLVED (v0.13).** Signature input is the applicable
    `MulticastAnnouncementTbs`/`MulticastRequestTbs` canonical DER `SEQUENCE` (never
    raw field concatenation), and it now binds the signed-but-not-transmitted format
    name + protocol version as a domain-separation prefix (prevents cross-format
    signature reuse).
15. §7.7.7 — **MTU constraint DECIDED (RL-JGDMS-0255, freeze decision 20, option (b))**: the
    announcement carries a certificate reference (its digest) and the verifier fetches the
    certificate over an authenticated connection. Follow-ups are item 23.
16. §7.7.7 — **`SpiffeCredentialManager.getTrustBundle()` — RESOLVED/CONFIRMED**:
    `public X509Certificate[] getTrustBundle()` exists at DirtyChai
    `au.zeus.jdk.authorization.spire.SpiffeCredentialManager` line 293. Method name in
    the spec is correct; no addition needed.
17. §7.7.7 — **`SvidRotationListener` — RESOLVED, with correction**: it exists
    (`SpiffeCredentialManager` line 692) but is **deliberately NOT a
    `@FunctionalInterface`** ("Bootstrap-safe: no default methods, no
    `@FunctionalInterface`", source comment). Registration is
    **`addListener(SvidRotationListener)` / `removeListener(...)`**, not
    `registerRotation*`. The spec's open-item assumption (that it is a
    `@FunctionalInterface`) is corrected here.
18. §7.7.8 — **RESOLVED**: `UnicastResponse(host, port, groups, registrar)` takes a
    pre-built `ServiceRegistrar`; **no new subtype needed** for the `JeriEndpointRecord`
    client path.
19. §7.7.8 — **RESOLVED**: stub factory path is
    `SslEndpoint.getInstance(host, port, socketFactory)` wrapped by `AtomicILFactory`
    at the JERI proxy layer (confirmed against `SslEndpoint` + the discovery `Client`s).
    **[PROPOSED sub-item:** confirm the exact `AtomicILFactory` args for the Registrar
    stub on the DER client path.]
20. Whole-document — validate every ASN.1 module against a real compiler. The module
    compiles under asn1tools 0.167.0 (`asn1/JGDMS-STD-006-v0.13-validation.md`, §7). That
    tool does not enforce `SIZE` and is not one of the named compilers. **[OPEN —
    RL-JGDMS-0256]** One independent compiler (asn1c) is required before 1.0, because the
    standard claims to be language-neutral. Downloading asn1c needs the operator's yes at
    the time; nothing was downloaded in this pass.
21. §4.5 — the profile ceiling numbers are **RATIFIED** (`maxNesting` 16;
    `maxGroups`, `maxKnownServiceIds`, `maxOperations`, `maxParameters`, `maxInterfaces`;
    `maxFields`, `maxCollection`, `maxDomains`, `maxCerts`, `maxCertLen`, `maxDigestLen`;
    RL-JGDMS-0133, freeze decisions 2, 3, 4). The Throwable numbers were ratified earlier
    (2026-07-24).
22. §7.4 — **[OPEN — follow-up to RL-JGDMS-0253] [PROPOSED - operator]** The ruling keys
    verdicts and condemnations by digest. It does not say which digest is the key, which
    algorithms may be used, or what a record with no digest means, so the text did not fail
    closed (Opus review, 2026-11-29, finding 1). The **proposed key rule** is written in
    §7.4 and waits for the operator:
    1. the key is a §4.3 allow-listed digest over the raw jar bytes, computed by the
       verifier;
    2. `contentHash` is the key of a `JarAnalysisReport`; a `RegistryVerdict`, `CrashReport`
       or `PinningReport` takes its key from `codebaseUrls`, where only `urn:sha256:<hex>`
       and an allow-listed `httpmd:` digest carry one, and an `httpmd:` digest outside the
       allow-list keys nothing;
    3. by valence: a `COMPLIANT` verdict binds exactly one key, as built (`bindsContentHash`
       requires exactly one URL); a condemnation whose entries all carry keys condemns each
       key; for a condemnation with any keyless entry the operator chooses, either to reject
       it or to keep the URL association as deny-only;
    4. a record that binds no artifact MUST NOT be applied as `COMPLIANT`, and no verdict is not
       `COMPLIANT`;
    5. a condemnation needs a key too, whether it comes from a crash report or from a
       pinning report.

    The rule applies on the verdict path. When no registry is configured, `resolve()` loads
    code with no verdict check, gated only by BootstrapPermission and per-jar digest grants when server principals are pinned (`PreferredProxyCodebaseProvider.java:2239-2376`), so the
    rule does not reach that case.

    What the code does today (trunk `66ab63b67`; read in this pass, not run):
    - `COMPLIANT` verdicts already bind exactly one `urn:sha256` key
      (`VerdictRegistryImpl.issueHashVerdict`, `PreferredProxyCodebaseProvider.bindsContentHash`
      and `checkVerdictForJar`).
    - The `httpmd:` handler takes any name that `MessageDigest.getInstance` accepts, so
      `md5` passes (`net.jini.url.httpmd.Handler`).
    - URL-keyed condemnations exist on two paths. A `CrashReport` is URL-keyed: the registry
      stores `NON_COMPLIANT` under the URL set, then condemns every content hash that an engine
      report listed under one of those URLs, and forces `NON_COMPLIANT` on the next hash
      reported under a condemned URL (`VerdictRegistryImpl.reportCrash`,
      `condemnHashesForUri`, `submitReport`). The pinning path does the same:
      `VerdictRegistryImpl.reportPinning` takes a `PinningReport` (built by
      `JfrTelemetryServiceImpl`) and stores `NON_COMPLIANT` under its URL set. The URL in an
      engine report is the unsigned `AnalysisRequest.originalUri` (`JarAnalyzer`). So a URL
      that someone attached to a good artifact can condemn it, and the same bad bytes under
      a new URL are not condemned.
    - The stores that hold a URL-keyed `NON_COMPLIANT` verdict are: `publishedVerdicts` and its
      `PublishedVerdictRecord` persistence, which is replayed at recovery;
      `ReadReplicaVerdictRegistry.storeVerdict`, which keeps any verdict that is not a single
      `urn:sha256` entry under the URL key; `getVerdict(Set<Uri>)`, which looks a verdict up
      by the URL set; and the URL-scoped listeners (`registerVerdictListener`).
    - No `src/main` code constructs a `CrashReport` today (a search for `new CrashReport(`
      finds only tests).

    Point 5 would replace that association. The alternative is to keep it as a deny-only
    measure and accept the two effects above. Replacing it would need a migration of the
    existing logs, because the persisted `PublishedVerdictRecord` entries are keyed by the
    URL set. Whether the crash reporter can know the digest of the code it condemns was
    not checked. Adding a digest field to `RegistryVerdict` or `CrashReport` would change
    the wire and is not done in this pass. `UrlCodeSourceRecord` (§7.2) still identifies a
    reducing domain by a location URL; it was not changed.
23. §7.7.7 — **[OPEN — follow-up to RL-JGDMS-0255]** (a) The connection, endpoint and request
    by which the certificate is fetched are not defined. (b) The multicast request record
    keeps `signerCert`; whether it also moves to a digest reference is not ruled. (c) The
    reference is a `DigestValue` (§4.3), chosen in this pass as the existing digest type; the
    ruling names "its digest" only. (d) **[PROPOSED - operator] Bound the fetch.** With a
    reference in place of the certificate, a verifier cannot check an announcement's
    signature until it has fetched the certificate. So an unauthenticated datagram can make
    it open a connection, and many datagrams can make many verifiers open many connections
    to a host the sender chose. Proposed: a verifier fetches for a given reference at most
    once per cache lifetime; it keeps a bounded cache keyed by the digest, for certificates
    it fetched and for references that failed; it caps the fetches in progress and per
    interval; and it does not fetch for an announcement whose groups it does not seek. A
    cached certificate is not cached trust: it is validated again (PKIX and validity period)
    each time it is used. (e) **[PROPOSED - operator] A simple answer to (a).** No new
    request is needed if the verifier connects to the announced unicast host and port and
    takes the peer's leaf certificate from a TLS handshake that validated against the SPIRE
    trust bundle. That certificate's digest must equal the reference. Neither (d) nor (e)
    is decided.
24. **Not decided in this pass** (the operator has not decided them): where `maxScalarBytes`
    lives (STD-011 Appendix B §B.7), `-0.0` handling (§7.6.2.1, §7.6.2.3, §7.9.1), canonical
    field-value bytes (R6), and decisions D5 to D10 (these hold STD-008 §16 and §17.1.1 in
    place).
25. §7.7.8 — **[OPEN]** `UnicastResponseRecord` names the provisional `ProxyDescriptor`; see
    the note at the end of §7.7.8. `ServiceID` (§7.7.3) was kept in the core for the same
    reason.
26. Appendix C — **[NOT EDITED in this pass]** The COLL-1 ratification (freeze decision 17)
    and the citations in Appendix C to STD-008 §15.2.x and §17.3.x (now §7.9 and §7.6.2) live
    in Appendix C, which is outside this edit pass.
27. §3.7 — **[OPEN — freeze decision 1]** the second exception (the STD-011 binding list),
    the §4.5 rows `maxBindings` and `maxEffectiveDepth`, and the wording amendment are not
    accepted yet. The first exception was withdrawn by §8.3 (RL-JGDMS-0192).
28. EntryRep-v2 amendment — **[OPEN — freeze decision 18]** whether it is an integral part of
    1.0 (see the header). Its open points are listed at the end of the amendment (§A.13).
    Items 10 and 11 there are **[PROPOSED - operator]**: the depth and count bounds of the
    class-free payload walk, and the rule that a decode with no assigned loader fails.
29. §7.9 — **[OPEN — operator]** The byte encodings of two object-stream items are still in
    STD-008: `[7]` enum constant (STD-008 §17.1) and `[9]` top-level value array (STD-008
    §17.2). RL-JGDMS-0254 moved §15.2.x and §17.3.x only, and §16 and §17.1.1 wait for
    D5-D10. **Question for the operator: move the byte-encoding text of §17.1 and §17.2 into
    §7.9 now, or leave it until D5-D10?** Nothing was moved in this pass. Until it moves, a
    peer cannot implement items `[7]` and `[9]` from STD-006 alone. Two points to settle if
    it moves: (a) STD-008 §17.1 resolves the enum class through the thread-context loader,
    which §3.12 (fence 2) and amendment §A.12 do not allow, so that sentence must not move
    as written (whether the code still does this was not checked); (b) STD-008 §17.2 states
    no element-count ceiling for an array and relies on the DER reader, and STD-006 does not
    say whether `maxCollection` applies to arrays. Item `[8]` (a bare proxy) has no section
    reference in §7.9; where its bytes are defined was not checked.
30. §7.7.7 — **[PROPOSED - operator]** (noted by the Opus review, 2026-11-29; older than this
    pass.) **Any workload with an SVID can sign an announcement.** PKIX validation against
    the trust bundle proves the signer is a workload of the trust domain (or of a federated
    one). Nothing binds the signer to the Registrar role, or to the `serviceId` and host it
    announces. The only binding today is a principal constraint, if the client sets one. No
    Java source implements the `spiffe.*` formats yet (helper search of trunk `66ab63b67`).
    Proposed: (1) the verifier takes the signer's identity from the validated certificate
    (the SPIFFE ID in its URI SAN), never from `signerPrincipal`; `signerPrincipal` MUST
    equal the certificate's Subject DN, or the announcement is discarded; (2) a verifier
    accepts a `spiffe.*` announcement only from a SPIFFE ID in a configured Registrar
    allow-list, and with no allow-list it accepts none; (3) the unicast connection that
    follows MUST authenticate the same SPIFFE ID as the signer, or the Registrar is dropped.
    Item 23(e) gives (3) for free. No normative text was changed for this item.
31. §7.4 — **[PROPOSED - operator]** (noted by the Opus review; older than this pass.)
    **`contentHash` has two forms.** The record's ASN.1 says `DigestValue`. The TBS says
    `UTF8String` (the SHA-256 hex text), and the code's serial form is a hex `String`. So
    the three sources disagree. The hex text also has two spellings of one value, upper and
    lower case, and the code compares them without regard to case, which gives one digest
    two possible TBS encodings. Proposed, first choice: `DigestValue` in the record, the TBS
    and the code. It has one encoding and it carries the algorithm, which §4.3 checks on
    decode. Second choice, if the hex text stays: the record field becomes `UTF8String` to
    match the code, pinned to exactly 64 lower-case hex digits, and a decoder rejects any
    other spelling. Either choice changes signed bytes or the module. No normative text was
    changed for this item.
32. Appendix D — **[PROPOSED - operator]** (noted by the Opus review; older than this pass;
    the appendix is provisional.) **`EntryFieldValue` is an untagged `CHOICE`** of `NULL`
    and `OCTET STRING`. It is valid ASN.1. It and `AnyValue` (§3.12, added 2026-12-23) are
    the only untagged `CHOICE`s in the module: the other seven are context-tagged
    (`FieldSlice`, `ProxyDescriptor` and `AnyElement` among them). An untagged form may
    not be able to take a third arm later
    without changing the bytes that templates match on. Also, `present` is opaque: a Registrar that only
    byte-compares never checks that the octets are the canonical DER of a §7.6 scalar, so
    it stores a non-canonical value that no canonical template can match. Proposed:
    (1) `absent [0] IMPLICIT NULL`, `present [1] IMPLICIT OCTET STRING`, as `FieldSlice`
    has; (2) a Registrar that stores an `EntryRecord` checks that each `present` value is
    exactly one canonical §7.6 scalar of the field's declared type, with no trailing
    octets, and rejects the record otherwise (canonical field-value bytes are R6, which is
    not decided: item 24). Both change what is matched, so they must be
    decided before Appendix D freezes. The harm of leaving (2) out is small: a sender can
    only make its own entry unmatchable. No normative text was changed for this item.
33. §7.4 — **[PROPOSED - operator] Missing bounds, and drift from the code.** Design
    principle 5 requires a declared maximum for every variable-length field. In §7.4:
    (a) `packedJarBytes` has no bound, and its comment says "see note" where no note exists;
    (b) `engineSignature` and both `signature` fields have no bound; (c) no string has a
    bound (`originalUri`, `verdict`, `stderrSummary`, and each class name, permission string
    and URL); (d) `maxBfsDepth` is `INTEGER (0..MAX)`, an analysis depth the sender chooses.
    The code is tighter in places (trunk `66ab63b67`, helper lookup, not re-read here): it
    accepts `maxBfsDepth` from 1 to 50, caps the unpacked jar at 256 MiB, caps
    `stderrSummary` at 4096 printable ASCII characters, and requires `timestamp` > 0 and
    `incarnation` ≥ 0. The text says the jar is Pack200-compressed; the code uses DEFLATE.
    Proposed: adopt the code's limits where they exist, name a §4.5 ceiling for the
    signature length, the string length and the packed jar length, and correct the
    compression name. No number is chosen here.
34. §7.4 — **[PROPOSED - operator] Replay of an old verdict.** A `RegistryVerdict` carries a
    `timestamp`, but STD-006 states no freshness or precedence rule. A signed verdict is
    self-contained, so a relay, a replica or a cache can present an old `COMPLIANT` after the
    registry has issued `NON_COMPLIANT` for the same key. As built, the client's maximum
    verdict age is off unless a property sets it, and the registry keeps `NON_COMPLIANT`
    permanent per content hash (helper lookup, not re-read here). Proposed: for one key, a
    verifier never lets an older verdict replace a newer one and never lets `COMPLIANT` replace
    `NON_COMPLIANT`; and a maximum verdict age applies by default. Whether this rule belongs
    here or in STD-002 is also the operator's call.

    **Operator rulings, 2026-11-29** (they answer the age part of the proposal; the
    precedence part is still proposed):
    - RL-JGDMS-0264: verdicts have a lifetime, like SPIFFE certificates (a signed expiry).
      Who sets it, renewal, and what an expired verdict means were not decided.
    - RL-JGDMS-0265: the lifetime is one day (it refines RL-JGDMS-0264).
    - RL-JGDMS-0266: when a vulnerability is found, the response is, in order: tag the
      affected digest as untrusted (condemnation by digest, RL-JGDMS-0253), write a static
      analysis test for BAE that captures it, then fix the vulnerability.

    `RegistryVerdict` carries `timestamp` only; no field carries an expiry today (§7.4).
    How the lifetime is carried is not decided here. No normative text was changed for this
    item.
35. §7.4 — **[PROPOSED - operator] The SCAP TBS forms carry no type label.** Today the three
    TBS forms differ in shape, so a signature over one cannot be read as a signature over
    another. That is a property of the current field lists, not a rule, and nothing in the
    text stops one key signing two kinds of structure. The multicast TBS has such a label
    (`formatName` and `protocolVersion`, §7.7.7). Proposed, one of: (a) each SCAP TBS
    begins with a fixed label for its record type; (b) the text requires that the engine
    key, the registry key and the Phoenix key are three different keys, each used for that
    one record type only. Choice (a) changes the signed bytes.
36. §3.12, §4.5 — **[PROPOSED - operator] The steps that count against `maxNesting` are not
    listed in one normative place.** §3.12 names the `Any` steps,
    and the §4.5 row counts every nested `@AtomicSerial` record
    (typed field or `Any` arm). The built codec also counts a collection nested in a
    collection and a proxy's invocation handler; the handler
    costs two levels, one for the handler step and one for its record (`ObjectCodec`
    lines 1640, 2007, 2064, 2363, 2442 and 3099 at trunk `66ab63b67`; read, not run).
    Arrays and map entries do not count by themselves. Two decoders that count
    differently accept different streams at the limit. Proposed: §3.12 lists every counting
    step and its cost, taken from the built codec, and a test vector at depth 16 and 17 is
    added for each step.
37. §7.7.7 — **[PROPOSED - operator] Unbounded multicast fields.** `signerPrincipal`,
    `signature`, each group name and `sequenceNumber` have no declared maximum, and neither
    has the request's `signerCert`. Only the datagram size bounds them. Proposed:
    `signerCert` takes `SIZE(1..maxCertLen)`, and `signature`, `signerPrincipal` and the
    group names take named §4.5 ceilings. No number is chosen here.

---

## 11. Class Hierarchy Evolution

The rules in §3.9 and §3.10 determine the wire impact of every class hierarchy
change. This section enumerates each case and states its consequence precisely.

The governing principle throughout: **the wire contract is owned by `@AtomicSerial`
classes only, one SEQUENCE per class, each namespace private and independently
evolved.** Non-`@AtomicSerial` classes are invisible to the wire.

The cases below are for `@AtomicSerial` hierarchies. For a `@SerialEntry` entry
record (§3.10) they differ:

- §11.1 does not apply: an unannotated subclass is refused.
- A field the stored record lacks takes the constructor's default, and a stored
  field the local `entryForm()` does not declare is ignored.
- A field whose wire type has changed is refused.
- §11.7 and §11.8 do not apply to a class that is named in a stored record and is
  no longer a superclass of the local leaf: the record is refused. Removing or
  replacing an entry superclass therefore makes every stored record of its
  subclasses unreadable. A superclass added locally is accepted, and its fields
  take their defaults.
- Moving a field from one class of the hierarchy to another is a breaking change:
  a stored record carries it under the old class, and is refused.

### 11.1 Adding a Non-`@AtomicSerial` Subclass

A new class `Bar extends Foo` is introduced. `Bar` does not implement
`@AtomicSerial`. **Wire impact: none.** `Bar`'s state is dropped on serialisation.
Serialising a `Bar` instance produces a `Foo` on the wire. Deserialising produces a
`Foo`. `Bar` does not exist in the round-trip.

### 11.2 Removing a Non-`@AtomicSerial` Subclass

`Bar extends Foo` is removed. `Bar` did not implement `@AtomicSerial`.
**Wire impact: none.** `Bar` was invisible to the wire before removal and remains
so. No existing wire data is affected.

### 11.3 Adding a Non-`@AtomicSerial` Superclass

A new class `NewBase` is inserted above an `@AtomicSerial` class `Beta`. `NewBase`
does not implement `@AtomicSerial`. **Wire impact: none on the wire format itself.**
`Beta` remains the lowest `@AtomicSerial` class and remains responsible for
constructing `NewBase`. If `NewBase` introduces state that must survive
serialisation, `Beta`'s developer adds the corresponding fields to `Beta`'s own
`serialForm()` — in `Beta`'s namespace. This may require `Beta` to change its
`super(...)` call, but `Beta`'s SEQUENCE structure (from the wire's perspective)
simply gains new fields, subject to the OPTIONAL / DEFAULT rules for backward
compatibility.

### 11.4 Adding `@AtomicSerial` to a Previously Non-`@AtomicSerial` Superclass

`Alpha` gains `@AtomicSerial`. `Beta extends Alpha`, `Beta` already implemented
`@AtomicSerial` and was responsible for `Alpha`'s construction.

**Wire impact on existing `Beta` data: none.** `Beta`'s SEQUENCE is unchanged.
`Beta`'s `serialForm()` continues to carry whatever fields it used to reconstruct
`Alpha`. Those fields remain permanently in `Beta`'s private namespace — `Alpha`
cannot access them and need not know they exist.

**New wire behaviour during marshalling:** `Alpha` now serialises its own state to
its own private SEQUENCE. This SEQUENCE is present on the wire for new data but is
not consumed by `Beta` unless `Beta` is explicitly updated to call `super(arg)`.

**`Beta` unchanged:** If `Beta` is not updated, it continues calling
`super(alphaField)` — a regular constructor, not `Alpha(GetArg)`. `Alpha`'s
SEQUENCE on the wire is present but ignored during `Beta`'s deserialisation.
`GetArg` passed to `Alpha(GetArg)` would carry only `Alpha`'s own namespace, which
is empty for data serialised before `Alpha` gained `@AtomicSerial`; all fields
return defaults and `Alpha`'s constructor applies invariant checking.

**`Beta` updated to call `super(arg)`:** `Alpha(GetArg)` receives a `GetArg` scoped
to `Alpha`'s namespace only. It cannot see `Beta`'s namespace. Fields that `Beta`
previously carried for `Alpha` are NOT available to `Alpha`'s `(GetArg)` constructor
— they are in `Beta`'s private SEQUENCE, which `Alpha` cannot access. `Alpha`'s
constructor works from defaults for those fields and applies invariant checking.

**The Alpha and Beta namespaces are orthogonal in all cases.** A field named
`"x"` in `Beta`'s namespace and a field named `"x"` in `Alpha`'s namespace are
entirely independent entries in separate SEQUENCEs. The Alpha developer need not
know about Beta's namespace and vice versa.

### 11.5 Removing `@AtomicSerial` from a Class

`Alpha` loses `@AtomicSerial`. It no longer has a `(GetArg)` constructor or a
`serialForm()`.

**Wire impact:** `Alpha`'s SEQUENCE disappears from the wire for new data.
`Beta extends Alpha`, `Beta` is `@AtomicSerial` — `Beta` is now responsible for
`Alpha`'s construction, as described in §3.10. If `Beta` needs to preserve any of
`Alpha`'s state, `Beta`'s developer adds those fields to `Beta`'s `serialForm()`.
They are new fields in `Beta`'s namespace; OPTIONAL with defaults for backward
compat with data written when `Alpha` was `@AtomicSerial` and `Beta` did not carry
those fields.

Existing wire data that carries `Alpha`'s SEQUENCE: `Beta`'s `(GetArg)` constructor
does not consume `Alpha`'s SEQUENCE (it was never in `Beta`'s namespace). Those
bytes are present on the wire but ignored. No data loss occurs during reconstruction
— `Beta` uses its own namespace.

### 11.6 Inserting a New `@AtomicSerial` Class into the Hierarchy

A new `@AtomicSerial` class `Mid` is inserted between two existing `@AtomicSerial`
classes `Beta` (child) and `Alpha` (parent). `Mid extends Alpha`, `Beta extends Mid`.

**Wire impact:** `Mid` gains a new private SEQUENCE. Existing wire data has no
`Mid` SEQUENCE — `Mid`'s fields are absent and return defaults. `Mid`'s constructor
applies invariant checking on those defaults.

`Beta`'s SEQUENCE is unchanged. `Beta`'s responsibility for `Alpha` (if `Beta` was
constructing `Alpha` via `super(...)`) is now partially or wholly transferred to
`Mid`, depending on how `Beta` is updated. Fields `Beta` carried for `Alpha`'s
construction remain in `Beta`'s namespace permanently (§3.9); `Mid` cannot access
them. If `Mid` needs to carry fields for `Alpha`, it declares them in its own
namespace independently.

### 11.7 Removing an `@AtomicSerial` Class from the Hierarchy

`Mid` is removed. `Beta extends Mid extends Alpha` becomes `Beta extends Alpha`.

**Wire impact:** `Mid`'s SEQUENCE disappears from new data. Existing wire data
carries `Mid`'s SEQUENCE; it is not consumed by `Beta` or `Alpha` (it was never in
their namespaces). `Beta`'s constructor is updated to construct `Alpha` directly,
using fields from `Beta`'s own namespace or defaults. `Mid`'s former namespace is
simply absent going forward — no migration is possible or required.

### 11.8 Symmetric Graceful Degradation

The rules in §3.9 and §3.10 might appear restrictive. The constraint that namespaces
are private and field placement is permanent closes off several migration paths that
might seem convenient. The purpose of this section is to show that this apparent
strictness is precisely what produces safe, coordination-free evolution in both
directions.

**New class present locally, absent from the wire.**
A class appears in the local hierarchy that did not exist when the wire data was
written. Its SEQUENCE is absent from the wire. When its `(GetArg)` constructor is
called, every `arg.get(name, defaultValue)` call returns the declared default — the
class's SEQUENCE was not in the decoded data so `GetArg` has no values for its
fields. The constructor then determines whether those defaults satisfy its invariants
— replacing them with derivable valid values if possible, or throwing if not. No
external coordination is needed. The class handles its own absence through the same
invariant path it uses for any missing field.

**Class absent locally, fields present on the wire.**
A class existed when the wire data was written, but is absent from the local
hierarchy. With the correct schema (case (a) from §3.9), the decoder reads its
SEQUENCE completely and stores all field values in `GetArg`. No `(GetArg)` constructor
consumes them because the class is not present locally. Those values remain in
`GetArg` memory and become eligible for garbage collection when `GetArg` goes out
of scope after construction. No error occurs, no data belonging to other classes is
disturbed.

Both directions are handled without error, without special deserialization modes,
and without coordination between the sender and receiver.

**The wire decoder is always given the at-marshal-time schema — there is no
fallback case at the SEQUENCE level.**
The schema passed to the wire decoder — from the `MarshalledInstance` schema
embedding, from `ServiceSchemaEntry`, or from `SchemaAccessor` — is always the
schema the SEQUENCE was actually encoded with. Every byte in every SEQUENCE is
accounted for by that schema: the decoder reads exactly one TLV per schema field,
in order, and every schema field is decoded and stored in `GetArg`. Fields stored
but never requested by any constructor become eligible for GC after construction
completes. This is the only operational mode at the wire level; there is no
"older schema" degradation path here.

A payload SEQUENCE whose TLV count does not match its own schema's field count —
too few TLVs, or extra trailing TLVs — is therefore not a legitimate evolution
signal at the wire level. It means the bytes do not match the schema they claim
to be encoded with: corruption or tampering. The decoder fails closed with a
decode error rather than silently defaulting the missing fields or discarding the
extras. (An earlier revision of this draft described "remaining bytes discarded"
as an expected fallback when "the decoder's schema is older than the data"; that
scenario does not arise through the calling convention described above — the
decoder never receives any schema but the at-marshal-time one — and describing it
as expected leniency conflated wire-level integrity with the `GetArg`-level
evolution mechanism in §3.9 cases (b)/(c), which operates one layer up, on the
gap between the at-marshal-time schema and the local class's current
`serialForm()`, never on the gap between a schema and its own payload.)

**Why the strictness produces this property.**
Because each namespace is private and no class can reach into another's SEQUENCE,
the presence or absence of any given class's SEQUENCE is completely isolated from
all other classes' behaviour. A class that is absent locally cannot accidentally
consume another class's fields. A class whose wire data is present but unconsumed
cannot corrupt another class's state. The namespace walls are what make both
directions safe. If namespaces were shared or accessible across class boundaries,
neither direction could be guaranteed — a new class might accidentally consume fields
belonging to an existing class, or an absent class's unconsumed data might be
misinterpreted as belonging to a neighbour.

**The property is uniform across all granularities.**
The same symmetric behaviour that applies to whole classes applies equally to
individual fields within a single class's namespace. A field added to `serialForm()`
that is absent from old wire data — because the data predates the field — has no
entry in `GetArg`; `arg.get()` returns the declared default, and the constructor
applies invariant checking. A field present in the decoded data but not requested
by the current constructor is stored in `GetArg` and released with it when
construction completes. Adding or removing a field within a class is therefore
exactly analogous to a class appearing in or disappearing from the hierarchy: in
both cases, the party with less information receives defaults; the party with more
information stores but does not access what is not needed. The model makes no
distinction between these granularities. The rule is uniform: *absent fields return
defaults; unrequested fields are stored, not accessed, and collected after
construction.*

The strictness is the mechanism. The graceful degradation is the outcome.

### 11.9 Summary

| Change | Wire impact | Migration notes |
|---|---|---|
| Add non-`@AtomicSerial` subclass | None | No action required |
| Remove non-`@AtomicSerial` subclass | None | No action required |
| Add non-`@AtomicSerial` superclass | None to wire format; `@AtomicSerial` child may add fields at end of its SEQUENCE | New fields added at end of child's `serialForm()`; absent in old data → `GetArg` returns defaults; constructor applies invariant checking |
| Add `@AtomicSerial` to superclass | New SEQUENCE on wire; existing child SEQUENCE unchanged | Old data has no superclass SEQUENCE → all superclass fields return defaults from `GetArg`; constructor applies invariant checking |
| Remove `@AtomicSerial` from class | SEQUENCE disappears; child takes responsibility | Child adds needed fields at end of its own `serialForm()`; absent in new data → `GetArg` returns defaults |
| Insert new `@AtomicSerial` class | New SEQUENCE; existing SEQUENCEs unchanged | New class fields absent in old data → `GetArg` returns defaults; constructor applies invariant checking |
| Remove `@AtomicSerial` class | SEQUENCE disappears; neighbouring classes unaffected | No migration required; GC collects stored-but-unrequested values |
| Add field to `serialForm()` | New field at end of SEQUENCE | Absent in old data → `GetArg` returns default; constructor applies invariant checking |
| Stop requesting a field | Field still encoded; stored in `GetArg`, not accessed | Value decoded, stored in `GetArg`, released to GC after construction |

The sole migration mechanism throughout is the `GetArg` layer: absent fields return
declared defaults; unrequested fields are stored and released with `GetArg` after
construction. No `OPTIONAL` or `DEFAULT` annotations are required in the ASN.1
schema for `@AtomicSerial` objects — optionality is handled uniformly and completely
at the `GetArg` level.

**Note on `OPTIONAL` in the §7 ASN.1 modules:** `OPTIONAL` keywords appearing in
the schema definitions for `@AtomicSerial` objects throughout §7 are to be removed
in the next revision. They are not wrong — a DER decoder will handle them correctly
— but they are redundant given the `GetArg` layer. `OPTIONAL` remains appropriate
in the Jini protocol message type schemas (§7.7) where fields are genuinely absent
by protocol design rather than by version evolution (e.g., `serviceId` in
`ServiceTemplateRecord`, `superclassHash` in `EntrySchemaRecord`).

---

## 12. Schema Registry Service

The Schema Registry is a Jini service that stores and distributes
`AtomicSerialSchemaRecord` instances indexed by their SHA-256 digest. It is the
complement to the `MarshalledInstance` schema embedding: `MarshalledInstance` ensures
schema availability for any specific instance; the registry ensures schema
availability for parties who want to inspect, compare, or archive schemas
independently of any specific instance.

### 12.1 Design Constraints

- **Append-only.** Schemas are never deleted. A schema registered with a given digest
  is immutable and permanent. Old data may reference old schema digests indefinitely.
  Deletion would break the data independence guarantee of §3.11 for data that
  predates the deletion.
- **Bytes and primitives only.** All interface methods take and return only `byte[]`,
  `String`, and primitive types. No service-specific objects. This is required for
  the same reason as `CodebaseAccessor` — the registry must be callable before the
  caller has loaded any service-specific classes.
- **Authenticated, but not "owned".** Access is authenticated via SPIFFE; any
  authenticated party in the trust domain may register or look up schemas. There is
  deliberately **no** "only the owning service may register" rule (v0.12 had one):
  ownership of a class name is unverifiable from a schema record, and the store is
  content-addressed — a schema is keyed by the SHA-256 of its own bytes, so a
  registration can neither overwrite nor impersonate another schema. Registering a
  bogus record buys an attacker nothing: nothing resolves schemas by class name,
  only by digest, and the digest binds the content. (Rate/size limits against
  storage exhaustion are a deployment concern, not a trust rule.)

### 12.2 Registry Interface

```java
public interface SchemaRegistry {

    /**
     * Registers a schema. Returns the SHA-256 digest of the DER-encoded
     * AtomicSerialSchemaRecord (the schema version). Idempotent: registering
     * an already-known schema returns the existing digest.
     *
     * @param schemaRecordBytes DER-encoded AtomicSerialSchemaRecord
     * @return SHA-256(DER(AtomicSerialSchemaRecord)), 32 bytes
     */
    byte[] register(byte[] schemaRecordBytes);

    /**
     * Retrieves a schema by its digest. Returns null if not found.
     *
     * @param schemaDigest 32-byte SHA-256 digest
     * @return DER-encoded AtomicSerialSchemaRecord, or null
     */
    byte[] getSchema(byte[] schemaDigest);

    /**
     * Retrieves the full schema chain for a leaf class schema digest.
     * Returns DER-encoded AtomicSerialSchemaRecord bytes for each class
     * in the hierarchy from leaf to root, in order.
     *
     * @param leafSchemaDigest 32-byte SHA-256 digest of the leaf class schema
     * @return array of DER-encoded AtomicSerialSchemaRecord bytes, leaf first
     */
    byte[][] getSchemaChain(byte[] leafSchemaDigest);

    /**
     * Tests lossless forward compatibility over the FULL hierarchy chain:
     * can data encoded under leaf schema A be decoded under leaf schema B
     * without dropping any field A declared and without any A-declared
     * field falling back to a GetArg default?
     *
     * (Note: mere decodability is not the question — the GetArg layer makes
     * ANY two schemas "decodable" via defaults, section 11.8. This method
     * answers the stronger, useful question: is the migration lossless?)
     *
     * Chain-wise rule: for EVERY record in A's chain (leaf to root), B's
     * chain must contain a record with the same className whose ordered
     * field list starts with A's record's field list (same (wireName,
     * wireType) pairs, same order). Classes present in B but not in A are
     * permitted (their fields receive defaults). Classes present in A but
     * not in B mean A-data would be stored-but-unconsumed: not lossless,
     * returns false.
     *
     * Returns false if either digest is unknown or either chain cannot be
     * completely retrieved (fail-secure: an unjudgeable chain is not
     * reported compatible).
     *
     * @param schemaDigestA 32-byte digest of the earlier/narrower leaf schema
     * @param schemaDigestB 32-byte digest of the later/wider leaf schema
     * @return true if B is losslessly forward-compatible with A
     */
    boolean isCompatible(byte[] schemaDigestA, byte[] schemaDigestB);
}
```

### 12.3 ServiceSchemaEntry

A Jini `@SerialEntry` carried in the service's attribute set in the Lookup Service,
advertising the service's current schema. Allows any client to find the schema
through standard Jini discovery without contacting the schema registry directly.
All field types are primitive, `String`, or `byte[]` — no service-specific objects.

```java
@SerialEntry
public class ServiceSchemaEntry implements Entry {
    /** SHA-256 digest of the leaf AtomicSerialSchemaRecord. Primary key. */
    public byte[]  schemaDigest;
    /** Fully qualified name of the service API interface. */
    public String  serviceInterface;
    /** Human-readable version label (optional; informational only). */
    public String  schemaVersion;
    /** Format identifier: "JGDMS-STD-006/ATOMIC-DER". */
    public String  schemaFormat;
}
```

### 12.4 Schema Resolution Decision Tree

When a receiver needs to decode a `MarshalledInstance` payload (rewritten v0.13 —
fail-secure; the old step 4b "fall back to the local schema and accept defaults"
was a permissive fallback forbidden by design principle 6 and contradicted §7.8's
"the embedded schema is authoritative" MUST):

```
1. Decode schemaBytes from MarshalledInstanceRecord (unconditionally required)
   and cross-check the parentSchemaHash chain.
   Absent / empty / undecodable / chain-check failure → REJECT. No fallback.
2. Verify schemaDigest == SHA-256(leaf record of schemaBytes)  (§7.8, NORMATIVE).
   Mismatch → REJECT. No fallback.
3. Compute SHA-256(DER(localSerialForm())) for the local class and compare with
   the (now verified) schemaDigest.
   Match    → case (a): local and embedded schema are byte-identical; use either
              (using the local one is the allocation-free fast path).
   Mismatch → case (b)/(c): use the embedded schema; GetArg absorbs divergence.
```

The registry plays **no role at decode time**: the embedded schema is always
present in conforming data, and data whose embedded schema is missing or damaged is
non-conforming and rejected. The registry's purposes are the §12 ones — caching,
sharing, archival, and offline inspection/compatibility queries (`isCompatible`) —
not a recovery path for malformed instances. For non-JVM implementations the
embedded-schema path (step 3, mismatch arm) is the primary operational path.

### 12.5 Schema Registry as a Jini Service

The registry is discovered via the normal Jini discovery path. Its proxy follows
the SCAP pipeline and `LoadClassPermission` + `DigestGrant` exactly as any other
JGDMS service. For bootstrap scenarios (discovering the Lookup Service itself),
the `MarshalledInstance` embedded schema (§7.8) is the mechanism — the registry
is not needed and must not be assumed available.

---

| Standard | Relationship |
|---|---|
| JGDMS-STD-001 (@AtomicSerial) | STD-006 is the canonical *encoding* for `@AtomicSerial` objects; STD-001 remains the *validation* contract, unchanged. STD-001 should reference STD-006 as its default wire encoding once DRAFT is promoted. |
| JGDMS-STD-002 (SCAP) | SCAP data objects (§7.4) get ASN.1 modules here; signature input is the canonical DER of `tbs` (§7.4.1) — clean break, no cutover (SCAP unreleased). |
| JGDMS-STD-003 (Multi-Subject Identity) | The `UserSubjectBlock` (§7.1) and `AccessControlContextRecord` (§7.2) are the wire encodings of the STD-003 identity model. The `WorkerSubject` is never on the wire (ambient via ProtectionDomain); only `UserSubject` principals and the ACC domain records travel. |
| JGDMS-STD-004 (Policy File Syntax) | If grants travel the wire (§7.5), their DER form is defined here; the policy *file* syntax in STD-004 is unaffected. |
| JGDMS-STD-005 (SerialEntry Compliance) | `@SerialEntry` classes follow STD-005's validation contract. The DER encoding of `entryForm()` → `EntrySchemaRecord` (§7.7.1) is the canonical encoding for cross-runtime use. STD-005 Appendix B records this relationship and the hash migration note. `PutEntryArg`/`GetEntryArg` are encoding-neutral interfaces; the DER implementation plugs in without modifying any `@SerialEntry` class. |
| Warres (2006) SMLI TR-2006-149 | Documents the class-loading failures that motivated removal of in-stream codebase annotations (§8). Referenced as the authoritative description of the problem space. |
| `PreferredProxyCodebaseProvider` | Implements the `CodebaseAccessor.getClassAnnotation()` authenticated replacement for in-stream URL annotations. Its `VerdictRegistry` + `DigestGrant` pipeline is the mechanism that replaces codebase annotation security (§8.2). |
| `JGDMS-AGENT-CONTEXT-SpiffeDiscoveryProvider-v1.4.md` | Implementation guide for the `net.jini.discovery.spiffe.SHA256withECDSA` and `net.jini.discovery.spiffe.SHA512withECDSA` formats (§7.7.7) and the DER unicast response (§7.7.8). Contains phase-by-phase implementation plan, known traps, and acceptance criteria. Resolves the open questions in §10 items 14–19 during implementation. |
