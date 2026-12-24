# JGDMS-STD-006 Amendment — Outrigger EntryRep v2 Whole-Entry DER Record (DRAFT v0.1)

Status: DRAFT. Board-reviewed 2026-07-25 (commit 0f4368915, canonical-form seat + adversarial
seat) and re-reviewed 2026-11-20 (three seats, `J:/entryrep-v2-review-2026-11-20/SYNTHESIS.md`):
all three seats call it integral to 1.0, but not ready as written and needing no redesign.
The freeze edit pass of 2026-11-29 applies the fixes the board and the operator agreed
(§A.0, §A.1 to §A.6, §A.9, §A.11, §A.12); the code changes follow. Whether it is an integral
part of 1.0 is freeze decision 18, not yet ruled by the operator (STD-006 §10, item 28). Open
points are in §A.13.
Amends: `JGDMS-STD-006-DER-WireFormat-v0.13-DRAFT.md` (ATOMIC DER Wire Format).
Companion SOW: `SOW-Entry-ATOMIC-DER-Migration.md` Part B (first unit); see also
`jgdms-outrigger-cel-filter-pushdown-design` memory.

This amendment specifies the **Outrigger** whole-entry storage/wire record that
replaces the v1 `EntryRep.values : MarshalledInstance[]` array with one canonical
DER record. It is the first unit of the CEL filter-pushdown work: it puts field
**names+types** onto the wire (in the entry's own schema chain) so a later unit can
resolve name-referencing filter predicates server-side, and it collects the schema
dedup win. **The load-bearing contract is per-field byte-equality template matching**
(§A.4); everything else in this amendment exists to preserve it.

Migration is a **flag-day** (RATIFIED, Peter): a v2-born space reads and writes v2
only. There is no v1 read-back and no migration tool. This is admissible because the
ATOMIC DER wire format is unreleased (no v1-DER store can exist in the field) and a
v1→v2 conversion is impossible in principle (v1 carries no field names). Loud guards
enforce the flag-day (§A.8).

---

## A.0 Relationship to the sidecar `EntryRecord` (Appendix D)

STD-006 Appendix D §D.1 (formerly §7.7.2; PROVISIONAL, RL-JGDMS-0195) drafts an
`EntryRecord`/`EntryTemplate` for the
**Reggie / non-JVM sidecar Registrar** cross-runtime case: `@SerialEntry` attribute
sets whose fields are §7.6 **scalars**, matched by a non-JVM peer as a byte-string
comparison, with a single `schemaHash` and no dedup table. That record is
**scalar-only** and is kept for that subsystem.

The Outrigger `EntryRepV2Body` defined here is a **distinct, richer record** for a
different subsystem (the JavaSpace store):

- Outrigger entry fields may hold **arbitrary object values** (any `@AtomicSerial`
  graph, boxed primitives, `String`, `byte[]`, arrays, enums, collections), not only
  §7.6 scalars.
- It carries a **`schemaTable`** that de-duplicates schema chains across fields (the
  ~4.3% dedup win, §A.7), which the flat sidecar `fieldValues` list does not.
- Its per-field slice carries a **`valueSchemaDigest`** (the value's own runtime
  class-chain digest), so matching distinguishes value class identity (§A.4.4).

`EntryRepV2Body` and the sidecar `EntryRecord` do **not** interoperate and are never
byte-compared against each other; they are two records for two subsystems. **RATIFIED
(Peter, Q1): keep them distinct.** The sidecar record is the non-JVM / cross-runtime
Registrar record (Appendix D), and the Outrigger record keeps the brief's names
(`EntryRepV2Body`, `SchemaEntry`, `FieldSlice`).

**The two outer shapes are intentionally NOT tag-discriminated.** They never share a
decode surface — a decoder is invoked knowing which subsystem's bytes it holds (the
JavaSpace store path decodes `EntryRepV2Body`; the sidecar Registrar path decodes
`EntryRecord`), and neither is a CHOICE alternative of the other. The two version fields
are different numbers in any case: `EntryRepV2Body.version` is `2` and the sidecar
`EntryRecord.hashAlgorithm` is `1` (closed to `1`, RL-JGDMS-0196). No discriminating tag
is added (adding one would imply a shared decode surface that does not exist).

---

## A.1 Grammar

```asn1
-- Outrigger whole-entry storage/wire record (JavaSpace).
EntryRepV2Body ::= SEQUENCE {
    version            INTEGER (2),                  -- exactly 2; MANDATORY, no DEFAULT (§4.5).
                                                     -- A decoder MUST reject any other value LOUDLY
                                                     -- (flag-day skew guard, §A.8); 1 never appears
                                                     -- on the wire (v1 was never DER).
    entrySchemaDigest  OCTET STRING (SIZE(32)),      -- SHA-256(DER(leaf AtomicSerialSchemaRecord)) of
                                                     -- the entry's own declared class chain (§A.3).
                                                     -- Routing/identity only; OUTSIDE the matched
                                                     -- region (§A.4). The ONE statement of the
                                                     -- entry's identity (§A.11).
    schemaTable        SEQUENCE (SIZE(0..maxSchemaTable)) OF SchemaEntry,
                                                     -- ASCENDING by the digest the receiver computes
                                                     -- from each chainBytes, NO duplicates (§A.2).
                                                     -- MUST contain the entry chain's leaf digest
                                                     -- AND every non-empty valueSchemaDigest any
                                                     -- FieldSlice references (§A.2 completeness).
    fields             SEQUENCE (SIZE(0..maxFields)) OF FieldSlice }
                                                     -- FieldComparator order (super-first, then
                                                     -- alphabetical within a class); positionally
                                                     -- aligned to the entry chain's field list (§A.3).

SchemaEntry ::= SEQUENCE {
    chainBytes  OCTET STRING (SIZE(1..maxChainBytes)) }
                                                     -- Concatenated leaf-first DER of each
                                                     -- AtomicSerialSchemaRecord (§7.8) in the
                                                     -- chain (identical framing to
                                                     -- MarshalledInstanceRecord.schemaBytes, §7.8).
                                                     -- There is NO digest field: the digest of an
                                                     -- entry is SHA-256(DER(leaf record of
                                                     -- chainBytes)), computed by the receiver
                                                     -- (decisions board, 2026-11-20, E4).

FieldSlice ::= CHOICE {
    absent  [0] IMPLICIT NULL,                       -- entry-null field OR template wildcard (§A.4.5).
    value   [1] IMPLICIT SEQUENCE {
        valueSchemaDigest  OCTET STRING (SIZE(0 | 32)), -- exactly 0 or exactly 32 octets (§A.6):
                                                        -- the value's runtime class-chain leaf digest,
                                                        -- OR a 0-length OCTET STRING when the value has
                                                        -- no @AtomicSerial class in its hierarchy
                                                        -- (String/boxed/byte[]/enum/collection/bare
                                                        -- proxy — the self-describing payload case, §A.4.2).
        payload            OCTET STRING (SIZE(0..maxSlicePayload)) } }
                                                        -- Canonical ATOMIC DER of the value ALONE:
                                                        -- byte-identical to a per-value DER
                                                        -- MarshalledInstance's payloadBytes (§A.4.1).
```

Ceilings are named in §A.6 and registered in the §4.5 table. The three productions above are
in the ASN.1 module `asn1/JGDMS-STD-006-v0.13.asn1`.

---

## A.2 Canonicity of `schemaTable`

The `schemaTable` is a **content-addressed set**, encoded canonically so two
independent encoders of the same entry produce byte-identical bodies:

The wire carries no per-entry digest (decisions board, 2026-11-20, E4). The **digest of a
`SchemaEntry`** below means `SHA-256(DER(leaf record of its chainBytes))`, computed by the
receiver from the bytes it received.

1. **Sort:** entries appear in **ascending lexicographic order of their digest** (32-byte
   unsigned big-endian byte comparison). A decoder MUST verify strict ascending order.
2. **No duplicates:** two entries with equal digest are a decode error. Because the
   order is strictly ascending, "not strictly increasing" and "duplicate" are the same
   check.
3. **Completeness (decode-time):** every digest referenced by a `value` FieldSlice's
   **non-empty** `valueSchemaDigest`, **and** the `entrySchemaDigest`, MUST be the digest
   of some entry in the `schemaTable`. A referenced digest not present is a decode error. (An
   empty `valueSchemaDigest` references nothing — the payload is self-describing.)
4. **No orphans:** an encoder MUST NOT emit a `SchemaEntry` that is neither the entry
   chain nor referenced by any slice, and a decoder **MUST reject** an orphan table entry
   (fail-closed; it makes the body a pure function of the entry). A decoder that accepted
   an orphan would accept bodies that a conformant peer rejects.
5. **`chainBytes` is a valid chain:** `chainBytes` MUST decode as a valid schema chain
   under §7.8 (leaf-first, `parentSchemaHash` cross-checked, chain ceilings metered, no
   dangling terminal parent hash). A digest is never taken from the sender: it is
   computed from `chainBytes` (§7.8 "schemaDigest is a routing hint, verified before use"
   applies to every digest that a slice or the body states).

**Why sort+dedup by digest and NOT by table index in the slices (the crux, §A.4):**
the slice references the schema by its **content digest**, which is a pure function of
the value's class. It never references the `schemaTable` **position**. Position would
vary with what else is in the table (i.e. with the other fields and the entry class),
making a field's bytes context-dependent and breaking matching. See §A.4.3.

---

## A.3 The entry's own declared-class chain (names on the wire)

The entry's declared class chain travels as a chain of **§7.8 `AtomicSerialSchemaRecord`**
(decisions board, 2026-11-20, E2; it is what the code emits), generated by
**`EntrySchemaGenerator`** (the single deterministic reflective source, §A.5). The chain
runs from the entry class up to `Object` exclusive and contains a record for **every**
class on the way, including a class with no usable fields: that record has `fields` of
length zero (`SIZE(0..maxFields)`). `net.jini.entry.AbstractEntry` has no usable fields,
so every entry derived from it has such a record in its chain. A peer that omits a
zero-field record computes a different `entrySchemaDigest` and is non-conformant. Each
record carries, per class namespace, one `AtomicSerialFieldDef {wireName, wireType}` for
each **usable field** (§A.5) of that class, in `FieldComparator` order.
`entrySchemaDigest` = the leaf record's `SHA-256(DER(AtomicSerialSchemaRecord))`, with the
recursive 32-byte `parentSchemaHash` of §7.8. (The sidecar `EntrySchemaRecord` of §7.7.1
is `SIZE(0..maxFields)` for the same reason and is a different record, used only by
Appendix D.)

The entry chain exists to carry **field names and declared types** for later
server-side filter name-resolution and projection, and to give the whole entry a
content-addressed identity (`entrySchemaDigest`). It is carried for names/identity
**only**. It is **never woven into a field value's payload** (§A.4.3).

**Positional alignment.** `EntryRepV2Body.fields[i]` corresponds to the i-th usable
field in the flattened `FieldComparator` order of the entry's declared class chain
(super-first, then alphabetical within a class) — the same order v1 used for
`values[]`. A subclass adds its fields **after** all superclass fields; a same-named
field declared in two different namespaces occupies two distinct positions (no
shadowing collapse). The count `fields.size()` MUST equal the total usable-field count
implied by the entry chain, else decode fails (§A.8 skew guard).

---

## A.4 THE MATCH CONTRACT — per-field byte-equality (normative, load-bearing)

`EntryRep.matches(other)` (outrigger-dl) compares fields **positionally by slice
bytes**. Wildcard slices (`absent`) are skipped; every non-wildcard template slice
MUST be **byte-equal** to the corresponding stored slice. This preserves v1 semantics
(v1 compared `MarshalledInstance.equals`, i.e. payload bytes only). For v2 to be
correct, a `FieldSlice`'s encoding MUST satisfy:

### A.4.1 A `FieldSlice` is a pure function of the field value ALONE

A non-null field's slice is:

```
value [1] { valueSchemaDigest = D(v), payload = P(v) }
```

where `D(v)` and `P(v)` depend on **nothing** except the value `v` itself:

- `P(v)` = the canonical ATOMIC DER of `v` alone. It is **byte-identical** to the
  `payloadBytes` of a per-value DER `MarshalledInstance` built from `v`
  (`ObjectCodec.encodeHierarchy` for an `@AtomicSerial` graph; a self-describing,
  context-tagged object-stream item for a `String`/boxed/`byte[]`/enum). This is exactly
  the byte-string v1's `matches()` compared, so matching parity is preserved by
  construction. **Payload-content canonicity is INHERITED** from the
  `ObjectCodec`/object-stream layer (STD-006 §7.6.2, §7.8 and §7.9: same value ⇒ same bytes across
  senders). It is a **precondition** relied on here, not re-established by this amendment;
  the match contract rests on it.
- `D(v)` = the leaf digest of `v`'s **runtime** class chain
  (`SHA-256(DER(leaf AtomicSerialSchemaRecord of v.getClass()))`), or a **0-length**
  OCTET STRING when `v` has no `@AtomicSerial` class in its hierarchy (the
  self-describing payload case — the value's type is already inside `P(v)`).

`D(v)` and `P(v)` depend on: **NOT** the enclosing entry, **NOT** its declared class
chain, **NOT** the `entrySchemaDigest`, **NOT** the `schemaTable`, **NOT** the other
fields, **NOT** the template-vs-stored role. Therefore the **same value produces
byte-identical slice bytes in every context** — template role or stored role, this
entry class or a subclass, encoder instance A or encoder instance B (DER canonicity +
deterministic schema generation ⇒ same-class-same-digest across senders).

### A.4.2 The two payload shapes

| value's runtime hierarchy | `valueSchemaDigest` | `payload` |
|---|---|---|
| contains an `@AtomicSerial` class | 32-byte leaf digest of the value's class chain | `ObjectCodec.encodeHierarchy(v, chain)` |
| no `@AtomicSerial` class (`String`, `Integer`, …, `byte[]`, enum) | 0-length | self-describing DER object-stream item (context-tagged, §7.9) |

Both shapes are produced by encoding `v` through the identical `net.jini.io.Marshalled­Instance` DER path v1 used, then lifting out `(schemaDigest, payloadBytes)`. The
value's schema chain bytes (when non-empty) become the `SchemaEntry.chainBytes` keyed
by `D(v)` in the `schemaTable`.

**Restrictions on the field-value shape (DISCLOSED, G8/G9).** Two value shapes are
**not encodable** as a field value in this unit — both fail **loudly at encode**, so no
peer produces a divergent slice:

- **A bare top-level `Collection`/`Map` VALUE** (e.g. a field holding an `ArrayList`
  instance directly): the inc-1 object-stream layer rejects a bare top-level collection
  value with a loud exception — **same as v1** (no parity break). A `Collection`/`Map`
  travels only as a field **inside** an `@AtomicSerial` value (where the STD-006 §7.6
  discipline types apply) or via a `@SerialEntry` wire field. Lifting this is a larger
  object-stream change, deferred (Peter may lift later). Note the DECLARED collection
  field *type* is still recorded with its correct discipline token (§A.5) — only a bare
  collection *value* at the top of a slice is restricted.
- **A live proxy / downloadable-service VALUE** (`ProxyAccessor`,
  `DynamicProxyCodebaseAccessor`, or a smart proxy that is both `RemoteMethodControl` and
  `CodebaseAccessor`): refused loudly (§A.4.3 / board ruling F1) — its encoding is not a
  pure function of the value (it depends on the marshalling stream loader/context), so it
  cannot satisfy §A.4.1. Store a data value, not a proxy.

**The proxy rule (RL-JGDMS-0193, 2026-11-21; operator ruling quoted by the code as "Proxies
that don't implement RemoteMethodControl should be rejected").** The one rule applies at
**every depth** of a field value, not only at the top: a field value, a nested
`@AtomicSerial` object, an array element and a collection element. A dynamic proxy is admitted
only if it implements `RemoteMethodControl` and is none of the refused kinds above; every
other proxy is refused at encode and at decode. The decode check is enforced by a **walk of
the schema** (class-free, in the same pass as the payload checks of §A.9, items 11 to 13)
that covers the proxy **carrier record** (`DerProxySerializer`) as well as the `[8]`
object-stream tags, because a nested proxy can reach the decoder through the carrier record
and not through a top-level `[8]` item. The walk follows bytes the sender chose, to every
depth. The bounds on its depth and element counts are not stated yet (§A.13, item 10).

### A.4.3 REJECTED TRAP — no chain-relative references in payloads

An encoder MUST NOT encode a field payload that references the shared entry chain or
the `schemaTable` (e.g. a class-index into the table, or a field payload whose bytes
depend on the entry's `superclassHash`). Doing so would make a `Double(1.0)`'s slice
bytes differ when the field is declared in class `T` versus a subclass `S` (different
entry chains ⇒ different indices/hashes), **breaking matching between a `T`-typed
template and an `S`-typed stored entry**. The entry chain is carried for names/identity
only; a value's payload is self-contained.

### A.4.4 Intended semantic delta vs v1 (DOCUMENT, not a bug)

The matched region is the whole `value [1]` SEQUENCE, i.e. `(valueSchemaDigest ‖
payload)`, **not payload alone**. v1 compared payload only (`MarshalledInstance.equals`
excludes schema/digest/annotation). Consequences:

- For values with **no** `@AtomicSerial` class (`String`, boxed primitives, `byte[]`,
  enum, collection): `valueSchemaDigest` is empty for both sides, and the value's type
  is already inside the self-describing `payload`. **No behavioural change** — an
  `Integer(5)` and a `Long(5)` had different self-describing payloads under v1 too and
  still do not match.
- For `@AtomicSerial` values: v2 additionally requires the **runtime value class chain
  digest** to match. Two values of **different** `@AtomicSerial` classes that happen to
  encode to identical `payload` bytes matched in v1 (payload-only) but do **not** match
  in v2. This is an intended **TIGHTENING** of v1 semantics — it adds value-class identity
  to the match, distinguishing two same-layout `@AtomicSerial` classes that v1's
  payload-only comparison conflated. It does **not** "restore" a v1 behaviour: v1 never
  matched across genuinely different values (e.g. `Integer(5)` and `Long(5)` had distinct
  self-describing payloads in v1 too); it purely closes the different-class /
  coincidentally-equal-payload conflation, which was arguably a v1 bug. It is stricter
  than v1 and cannot produce a v1 match that v2 rejects **for equal-class values** (the
  only affected case is different-class-coincidental-payload, vanishingly rare).
  **RATIFIED (Peter) — intended.**

### A.4.5 Wildcard / null parity (bit-for-bit v1)

There is **one** `absent [0] NULL` marker. Its meaning is role-dependent, exactly as
v1's `values[i] == null`:

- **Template side** (`this` is the template): `absent` = **wildcard** — skipped in
  `matches()` (matches any stored value, including a stored null).
- **Stored side** (`other`): `absent` = **null field value** — matches only a template
  wildcard (a non-wildcard template slice is a `value [1]`, never byte-equal to a
  stored `absent`, so a null stored field fails a non-wildcard template — v1 parity).

The `absent` marker is context-free (it is the same two bytes everywhere), so it also
satisfies §A.4.1.

### A.4.6 The compared region excludes table/identity

`matches()` and `equals()` compare **only** the `fields` slices (positionally).
`version`, `entrySchemaDigest`, and `schemaTable` live **outside** the compared region.
This mirrors v1 comparing `MarshalledInstance` payload bytes while excluding the schema,
digest, and codebase annotation. Implementations MUST cache the per-slice canonical
bytes (`byte[][] sliceBytes`) at build/decode time and compare those, so `matches()`
never re-parses the body and never touches the table (which would reintroduce context).

---

## A.5 `EntrySchemaGenerator` — the single deterministic reflective source

`EntrySchemaGenerator` produces the entry's `AtomicSerialSchemaRecord` chain (§A.3) and the per-field
declared-type list. It is **deterministic** (same class ⇒ byte-identical chain ⇒
identical `entrySchemaDigest` on every JVM) and **`ClassValue`-cached**. It MUST be the
**single** reflective view of an entry class used by both record-building and (later)
filter authoring — there is no second reflective enumeration of entry fields.

**Field rules (identical to v1 `EntryRep`, the single source):**

- **Usable field** = a `public`, non-`static`, non-`transient`, non-`final` field
  (`EntryRep.usableField`). A `public` non-ignored field of **primitive** type is
  illegal in an Entry (`IllegalArgumentException`) — Entry fields are reference types.
- **Order** = `FieldComparator`: superclass fields before subclass fields; within one
  declaring class, ascending by field name (`String.compareTo`).
- **Namespace** = declaring class. A field named `x` in class `A` and a field named `x`
  in subclass `B` are two distinct usable fields at two distinct positions.
- `@SerialEntry` classes use `entryForm()`'s `EntryWireField[]` (wireName/wireType) in
  declared order instead of reflected fields (STD-005); the generator uses that list
  verbatim so `@SerialEntry` and reflective entries share one code path downstream. **The
  `@SerialEntry` chain is linked** like the reflective chain (decisions board, 2026-11-20,
  E3): one record per class up to `Object` exclusive, each carrying the
  `parentSchemaHash` of its superclass record. It is not a single unlinked record. Linking
  changes the `entrySchemaDigest` of a `@SerialEntry` entry, and it lets a template of a
  superclass match a subclass candidate (§A.11). Its collection wire types are derived from
  the declared generic type, as for a reflective field (the §A.5 table), never by the
  `Class`-only mapping.

**Pinned declared-Java-type → `wireType` mapping (entry-schema field types).** The
`wireType` in each `EntryWireFieldDef` describes the **declared** field type (for later
name-resolution/type-checking), and reuses `SchemaGenerator.toWireType` verbatim (one
source of truth for the type table). Entry fields are reference types, so:

| Declared field Java type | `wireType` string |
|---|---|
| `Boolean` | `boolean` |
| `Byte` | `byte` |
| `Short` | `short` |
| `Integer` | `int` |
| `Long` | `long` |
| `Float` | `float` |
| `Double` | `double` |
| `Character` | `char` |
| `String` | `java.lang.String` |
| `Class` | `java.lang.Class` |
| `byte[]` | `byte[]` (OCTET STRING; NOT `array:byte`) |
| an `@AtomicSerial` class | `@AtomicSerial` |
| an `enum` type | `enum:<fqcn>` |
| single-dim `T[]` (T ≠ byte, T not a boxed type) | `array:<componentWireType>` (`array:@AtomicSerial:<fqcn>` for `@AtomicSerial` components) |
| single-dim array of a boxed type (`Integer[]`, `Byte[]`, …) | `array:nullable:<primitive name>`, e.g. `array:nullable:int` for `Integer[]` (STD-008 §17.2) |
| `Collection`/`Map` subtype | discipline token from `CollectionWireTypes` (`set:`/`orderedset:`/`list:`/`map:`/`orderedmap:` + element/key/value derived by the element-derivation rule over the declared generic signature; `any` when unresolvable) |
| an interface or abstract class (a polymorphic slot, e.g. `Number`, `Object`, a service interface) | `@AtomicSerial` (the runtime value's concrete class travels in its own slice's `valueSchemaDigest`/chain) |
| a concrete non-`@AtomicSerial`, non-listed type | **rejected** at encode: `MarshalException` (the value cannot be canonically DER-encoded — §3 design principle 6, fail-secure) |

Multi-dimensional arrays and `array:byte` are rejected (as in `SchemaGenerator`).
Note the declared type (e.g. `Number` → `@AtomicSerial` slot) is decoupled from the
**runtime** value class captured in the slice's `valueSchemaDigest`; the entry-schema
`wireType` is declared-type metadata, never part of a value payload (§A.4.3).

---

## A.6 Ceilings (fail-closed at decode, G7/G10)

All enforced at decode, metered during the relevant loop (the ceiling-breaching element is
the last one parsed). Registered in the §4.5 table. **"Before allocation" is not claimed for
every ceiling:** a decoder may copy a slice's octets before it checks `maxSlicePayload`, so
the bound on memory is `maxBodyBytes`, checked on the outer body (review findings F13 and
F9; INFERRED from the review, not re-checked against the code in this pass).

| Name | Value | Surface |
|---|---|---|
| `version` | exactly `2` | `EntryRepV2Body.version`; any other value rejected LOUDLY (§A.8) |
| `maxFields` | 65535 (existing §4.5) | `EntryRepV2Body.fields` count |
| `maxSchemaTable` | **256** (RATIFIED — Peter) | `EntryRepV2Body.schemaTable` entry count. Rationale: an entry has ≤ `maxFields` fields but distinct value **classes** are far fewer; 256 distinct schema chains per entry is generous and bounds the sort/dedup work and the completeness cross-check. |
| `maxChainBytes` | 65536 (existing §4.5) | each `SchemaEntry.chainBytes` (one chain), and the entry chain |
| `maxChainRecords` | 64 (existing §4.5) | records within any one `chainBytes` chain |
| `maxSlicePayload` | **1048576** (1 MiB) (RATIFIED — Peter) | `FieldSlice.value.payload` length. Rationale: a single entry field value; 1 MiB bounds a hostile payload while admitting realistic large fields (small blobs). |
| `maxBodyBytes` | **8388608** (8 MiB) (RATIFIED — Peter) | total `EntryRepV2Body` DER length, checked before/at the outer SEQUENCE. Backstops the product of the per-element ceilings so a body cannot be enormous even within per-element bounds. |

`valueSchemaDigest` is 0 or exactly 32 bytes; `entrySchemaDigest` is exactly 32 bytes; any
other length is a decode error.

**Unit-2 obligation — bound the read upstream (§2.1 H6).** `decode`'s `maxBodyBytes`
check runs **after** the caller has already materialized the body `byte[]`, so it caps
what the codec will process but does **not** cap what the stream/transport layer will
read into memory. The stream/transport layer (the JERI/DER decode-unit that supplies the
body bytes, and the snaplogstore read that supplies the persisted body) MUST impose its
own read bound so an adversary cannot force an unbounded allocation before `decode` ever
sees the bytes. This is a unit-2 wiring obligation on every site that produces the body
`byte[]` fed to `decode`.

---

## A.7 Dedup (the win; measured, not assumed — G13)

v1 stored each field as its own `MarshalledInstance`, each carrying a **full schema
chain**. Two fields of the same value class carried two copies of that class's chain.
v2 stores each distinct value-class chain **once** in the `schemaTable` (keyed by
digest); slices carry only the 32-byte digest. The measured saving is reported in the
implementation notes (target: at least the ~4.3% U1c baseline; **G13: measure the
actual number on a representative entry, do not assume**). **The measurement is DEFERRED
past 1.0 (RL-JGDMS-0133, freeze decision 22); it changes no wire byte.**

---

## A.8 Flag-day guards (loud, never silent)

- **`version` check.** A decoded `EntryRepV2Body.version ≠ 2` is rejected with a loud
  `DerException`/`InvalidObjectException` naming the version — never a silent skip.
- **Recovery guard.** Snapshot/log recovery (snaplogstore) refuses a non-v2 stored
  `EntryRep` **loudly** (an explicit version probe on the stored form), never a silent
  best-effort skip that would drop entries.
- **`@AtomicSerial` skew guard.** The `EntryRep` serial form changes (new fields;
  `values : MarshalledInstance[]` removed). An old-proxy/new-service (or vice-versa)
  skew therefore fails **loudly** at `GetArg` decode (a missing/renamed serial field),
  not silently. `matchAnyRep` (never marshalled) gets a schema-less v2 form and a
  comment so nobody wires it into the DER guard path.
- **Field-count guard.** `fields.size()` MUST equal the usable-field count implied by
  the entry chain (§A.3); a mismatch is a loud decode error.
- **Serial-schema compat gate.** The golden serial-schema record for `EntryRep`
  changes; the compat gate **fails by design** and is updated as an explicit,
  commented, reviewed diff (the deliberate reviewed act — not a silent regeneration).

---

## A.9 Adversarial decode — all fail-closed (G7/G10, adversarial seat)

A conformant `EntryRepV2Body` decoder MUST reject, before acting on any partial result:

1. `version ≠ 2`.
2. `entrySchemaDigest` not exactly 32 bytes; `valueSchemaDigest` neither 0 nor 32 bytes.
3. `schemaTable` not strictly ascending by the computed digest (§A.2; catches unsorted
   **and** duplicate).
4. Any `SchemaEntry` whose `chainBytes` is not a valid §7.8 chain (bad parent-hash
   cross-check, dangling terminal parent, chain-ceiling breach).
5. A `value` slice whose non-empty `valueSchemaDigest` is **absent** from the
   `schemaTable` (completeness), or the `entrySchemaDigest` absent from it.
6. An orphan `schemaTable` entry (referenced by nothing) — MUST reject (§A.2, item 4).
7. Any ceiling breach (§A.6), metered during the relevant loop.
8. **Trailing bytes** after the outer SEQUENCE, or after any inner SEQUENCE/CHOICE
   (fail-secure; the record is exactly its declared components).
9. A `FieldSlice` CHOICE tag other than `[0]`/`[1]`; a `value` slice with the wrong
   inner component count/tags.
10. **Field-count skew (§A.8).** The number of `FieldSlice`s MUST equal the total usable-field
    count implied by the entry's own on-wire schema chain (the sum of the field-def counts
    across the records of the `entrySchemaDigest`'s `chainBytes`). Because `entrySchemaDigest`
    is EXCLUDED from matching (§A.4.6), this is the ONLY structural defence in the decoded
    body against a positional / class-confusion shift, and a decoder MUST reject a mismatch
    LOUDLY. (Normative in §A.8; enumerated here so a decoder implemented from §A.9 alone does
    not omit it.) This guard compares the body with its own chain. That is now sufficient:
    with the outer identity fields dropped (§A.11) there is no outer copy of the identity
    that could disagree with the body, so the body's own chain is the only statement of the
    entry's class.
11. **Payload is exactly one item (payload canonicity).** A `value` slice's `payload` that is
    empty, or carries a trailing item or any trailing octets after its one item.
12. **Wrong shape for an empty `valueSchemaDigest`.** The payload's item must be a
    self-describing, non-`@AtomicSerial`, non-null kind (§7.9). It is never the `[0]`
    wire-null item (null is the one `absent [0]` marker, §A.4.5) and never the `[1]`
    `@AtomicSerial` object item (an `@AtomicSerial` value takes the 32-byte shape, §A.4.2).
13. **Wrong shape for a 32-byte `valueSchemaDigest`.** The payload must be one
    hierarchy-wrapper `SEQUENCE` (§7.8) whose per-class `SEQUENCE` count equals the length of
    the chain that digest names, checked class-free (no object is constructed to check it).
14. *(Withdrawn 2026-11-29: not a check on the body.)* The earlier text rejected "a
    `valueSchemaDigest` equal to the `entrySchemaDigest` unless the two chains are
    byte-identical". Inside the body that test can never fail. A digest names exactly one
    `schemaTable` entry (§A.2, items 1 to 3), and a digest fixes its whole chain through the
    `parentSchemaHash` links (§A.2, item 5). So an equal digest names the same `chainBytes`,
    and there is no second chain to compare. The two chains that can differ are:
    (a) the chain the slice names, and (b) the chain that belongs to the class of the value.
    Chain (b) is known only to a layer that has the class, so the comparison is not
    class-free and is not part of this list. Whether a slice's chain must equal its class's
    own serial chain is a canonicity question under R6 (STD-006 §10, item 24), and it is not
    decided (§A.13, item 13). The 2026-11-20 review ran this case as probe P6 (a slice that
    names the entry's own chain): the body decoded, and the value decode failed closed at
    class admission. The admission rule itself is in STD-008 §16 and §17.1.1 (§A.13,
    item 12).

Items 11 to 13 are normative text only: they change no valid encoding. They close the
decode-side holes the 2026-11-20 review ran against the code (a trailing item, a second
shape of an `@AtomicSerial` value, a second null, an empty or garbage payload): such inputs
decode to a value that no template can byte-match, and a frozen leniency is permanent. A
class-free canonical re-encode check is RECOMMENDED as the implementation of items 11 to 13.

Every check in this list is class-free. To make it, a decoder does not load, initialise or
construct any class that the body names.

A decoder MUST NOT attempt to reconstruct the entry, run `matches()`, or index the
entry from a body that fails any of the above.

---

## A.10 Determinism / cross-JVM canonicity (argument)

`EntryRepV2Body` is a pure function of the entry (its class + field values):

- `EntrySchemaGenerator` is deterministic per class (§A.5) — same class ⇒ byte-identical
  entry chain ⇒ identical `entrySchemaDigest` on every JVM (`SchemaGenerator`/
  `SchemaChain` determinism, already established in STD-006 §7.8).
- Each slice's `(D(v), P(v))` is DER-canonical for `v` (§A.4.1) and independent of
  context.
- `schemaTable` order is total (ascending digest) and dedup is exact; slice order is
  the total `FieldComparator` order.

Therefore two independent encoders, on any two DER-capable JVMs, produce byte-identical
bodies for the same entry — and, more narrowly but load-bearingly, byte-identical
**slices** for the same field value regardless of enclosing entry or role (§A.4).

---

## A.11 Identity is derived from the body (RL-JGDMS-0192; decisions board, 2026-11-20, E1)

The `EntryRep` serial form carries **no identity fields and no `codebase` field** outside
the DER body. The fields `className`, `superclasses`, `hash`, `hashes` and the serial
`entrySchemaDigest` are **dropped**. The `codebase` field is dropped too (RL-JGDMS-0192:
§8.3 stays absolute, and the amendment adds no codebase channel; downloadable entry classes
may return only as a separate authenticated record). What remains outside the body is the
entry's `id` and the `body` itself.

1. **One statement of identity.** The entry's class name, superclass chain, hashes and
   schema digest are **derived by the decoder from the verified body chain**: the chain the
   body's `entrySchemaDigest` names, after §A.2 and §A.9 have passed. This applies at the
   `GetArg` decode and at `restore`. A forged identity cannot be represented, because there is
   no second copy of the identity to disagree with the body. "Verified" here means that the
   chain is consistent with itself (§A.2, §A.9). It does not mean that the class exists or
   that its name is true: the store holds no class to compare with. A derived class name is
   a label the sender stated. Matching rests on digests (item 2), never on a name alone.
2. **Match precondition.** A template is compared with a candidate only if the template is
   match-any, or the template's `entrySchemaDigest` equals the digest of one record in the
   candidate's chain (so a superclass template can match a subclass candidate; this is why
   the `@SerialEntry` chain is linked, §A.5). Otherwise the candidate does not match.
3. **Short candidate.** `matches` returns false when the candidate has fewer slices than the
   template's non-wildcard positions require. It never indexes beyond the candidate's
   `fields`.

## A.12 Class resolution for field values (decisions board, 2026-11-20, E5)

Class resolution for field values uses the **loader and integrity setting assigned by the
endpoint**, passed into the decode through the marshalling SPI. It never uses the
thread-context loader. The SPI therefore changes: the decode call gains a parameter that
carries the loader and the integrity setting. The board noted that `ResolutionContext`
(jgdms-der) cannot be that parameter's type, because the module that holds the SPI
(jgdms-platform) does not depend on it, so a platform-level type is needed. Version 2 has no
per-entry and no per-field codebase (§A.11; STD-006 §8.3).

**Who wrote the value.** A space relays entries that other clients wrote. The reader
authenticates the space, not the writer of an entry. So every field value is input from an
unknown party, whatever trust the reader places in the space. The class named by a value's
chain is the writer's choice among the classes the assigned loader can see. The defences
are the ones every `@AtomicSerial` decode has: class admission into the declared field type
before construction (STD-008 §16.2; pending D5 to D10, §A.13, item 12), the
`DeSerializationPermission("ATOMIC")` gate, and the class's own `check(GetArg)` (STD-006
§3.12, fence 2). On the empty-digest arm the decode constructs before it checks the declared
type (the 2026-11-20 review's finding F4; not re-checked: §A.13, item 9).

**No default loader.** What the decode does when the endpoint supplies no loader or no
integrity setting is not stated. A proposed rule is in §A.13, item 11.

## A.13 Open points (not decided; none is applied above)

1. **SPI parameter type (E5).** The name and module of the platform-level type that carries
   the loader and integrity setting are not decided.
2. **`Object`-typed field (review X8: Sonnet M1, Fable F8).** The prose of §A.5 admits an
   `Object`-typed (polymorphic) field. The review found that the code rejects it. Whether the
   document or the code changes is not decided.
3. **`URI`, `URL` and `File` field values (Opus review F8).** They are schema-valid but have no
   top-level encode path, so no non-null value can be written. Either encode them or list them
   as refused: not decided. `byte[][]` is accepted by the code although the prose rejects it
   (review m5); also not decided.
4. **Claimed `MarshalledInstance` path (review F9).** §A.4.2 says both shapes come from the
   identical `MarshalledInstance` DER path. The review found a parallel implementation and no
   parity test. Route through one method or reword: not decided.
5. **`-0.0` (review F6).** `-0.0` and `+0.0` produce one slice. The operator has not decided
   `-0.0` handling in this pass.
6. **Citations and names (review X12, m6, m8, E11).** Differences between exception names in
   the prose and the code, the non-injective `wireType` (`Integer[]` and `int[]`), the
   unstated binary-name and UTF-16 field-order rules, and the absence of embedded test
   vectors and of a stated non-JVM peer role were not changed in this pass.
   (2026-12-11: `Integer[]` and `int[]` now have distinct `wireType`s, §A.5.)
7. **Upstream read bound (§A.6, unit-2 obligation).** It is still written as an open
   wiring obligation. Whether it is now done in the code was not checked.
8. **`schemaTable` size.** §A.1 admits `SIZE(0..maxSchemaTable)`, but the entry chain is
   always required, so the table is never empty (review F13). Not changed.
9. **Code-only follow-ups (Fable seat F4, F11 and F12 of the 2026-11-20 review,
   `J:/entryrep-v2-review-2026-11-20/SYNTHESIS.md`).** These need a code change and no change
   to this text. They are listed so that they are not lost. Their state in the code today
   was not re-checked in this pass.
   - **F4:** on the empty-digest arm the object is constructed before the declared-type
     check runs. A defence layer is lost; the review showed no harmful payload.
   - **F11:** `restore()` has no version probe, and it accepts a null body silently. §A.8
     requires a loud refusal.
   - **F12:** the encoder can emit a body that its own decoder refuses.
10. **[PROPOSED - operator] Bounds of the class-free payload walk (§A.4.2, §A.9 items 11 to
    13).** The walk follows sender-chosen bytes to every depth, on the store, before any
    class is involved. §A.6 lists no depth bound and no element-count bound for it. A
    payload of 1 MiB has room for many thousands of nested levels, and an earlier board
    review overflowed a decoder's stack with about 5000 (Board Reviewer Guidance, G13). This
    is inferred from the sizes; no walker exists yet to run it against. Proposed: the walk
    counts depth exactly as the
    class-bearing decode does and rejects at `maxNesting` (16); it rejects a collection or
    array of more than `maxCollection` elements (whether `maxCollection` applies to arrays
    is itself not stated: STD-006 §10, item 29(b)); it rejects before it descends or
    allocates. These are the existing STD-006 §4.5 ceilings, applied to the walk. Not
    decided, and not applied above.
11. **[PROPOSED - operator] No default loader (§A.12).** §A.12 says the decode uses the
    loader and integrity setting the endpoint assigned and never the thread-context loader.
    It does not say what happens when none was assigned. Proposed: if the loader or the
    integrity setting is missing, the decode fails. It does not fall back to the
    thread-context loader, to the codec's own loader, or to a null (bootstrap) loader, and a
    missing integrity setting is never read as "integrity not required". Not decided, and
    not applied above.
12. **The defence for the withdrawn §A.9 item 14 rests on a rule that is not frozen.** A
    slice that names a chain which is not the chain of its value's class (review probe P6)
    is stopped by class admission at field-value decode. That admission rule is in STD-008
    §16 and §17.1.1, which wait for decisions D5 to D10. If those decisions change the
    admission rule, this case must be looked at again. Nothing is decided here.
13. **Must a slice's chain equal its class's own serial chain? (R6; not decided.)** This is
    the comparison of chain (a) with chain (b) that the withdrawn §A.9 item 14 points to and
    that the body cannot make. It is a canonicity question under R6 (STD-006 §10, item 24),
    and the operator has not decided it. The test that would discriminate: a field declared `Object` that holds an
    `@AtomicSerial` value, whose slice names a different admissible chain. If the chains
    must be equal, the decode is expected to reject it. Item 2 above says the code rejects an
    `Object`-typed field today, so on the current code this test would be rejected for that
    reason and would not discriminate; it applies once item 2 is settled. Nothing is decided
    here, and no such test has been run in this pass.
