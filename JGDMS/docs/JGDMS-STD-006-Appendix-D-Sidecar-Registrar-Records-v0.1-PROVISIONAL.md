# JGDMS-STD-006 Appendix D — Sidecar Registrar Records (PROVISIONAL)

**Status:** PROVISIONAL. **Not part of the frozen 1.0 core.** Operator ruling RL-JGDMS-0195
(2026-11-21): the sidecar records of STD-006 §7.7.2, §7.7.4 and §7.7.5 leave the core
because no Java code reads or writes them. This appendix is frozen only once code that
implements these records exists. Until then, nothing here is a conformance requirement
of STD-006 1.0.
**Version:** 0.1-PROVISIONAL (moved from STD-006 v0.13-DRAFT §7.7, 2026-11-29)
**Amends:** `JGDMS-STD-006-DER-WireFormat-v0.13-DRAFT.md`
**Design intent that stands here (RL-JGDMS-0195):** freeze decisions 8, 10, 12 and 13 of
`J:/atomicder-freeze-2026-11-20/DECISIONS.md`, as applied below:

- Decision 8 (RL-JGDMS-0194): interface identity travels as the interface **name string**.
  The Registrar computes any interface hash locally and never trusts one received on the
  wire.
- Decision 10: `ServiceItemRecord.attributes` and `ServiceTemplateRecord.attributeTemplates`
  are octet-sorted `SET OF`.
- Decision 12: a `void` return is `typeName` `"void"` in `TypeDescriptor`.
- Decision 13: at most `maxAttributes` (64) attributes per record, a named §4.5 ceiling.
  This is a profile choice. Jini sets no such limit.

`ServiceID` (§7.7.3) stays in the core, because §7.7.6, §7.7.7 and §7.7.8 use it.

## D.0 Scope

These are the **sidecar** records for the non-JVM / cross-runtime Registrar path (RATIFIED,
Peter, Q1). In particular, `EntryRecord` and `EntryTemplate` are the **scalar-only
sidecar** Entry records. They are a **distinct** record from the Outrigger JavaSpace
whole-entry `EntryRepV2Body` defined in the EntryRep-v2 amendment
(`JGDMS-STD-006-Appendix-EntryRep-v2-DRAFT.md`). The two serve two subsystems, never share
a decode surface, and are **intentionally not tag-discriminated**. Do not conflate them.

These records depend on `EntrySchemaRecord` (§7.7.1) for type identity, on §7.6 scalar
types for field value encoding, and on `ServiceID` (§7.7.3). See STD-005 Appendix B for the
relationship to the `@SerialEntry` validation contract.

**`hashAlgorithm` admits only the value `1` (RL-JGDMS-0196).** `1` = ATOMIC DER:
`SHA-256(DER(EntrySchemaRecord))`, the full 32-byte hash over canonical DER, with a
recursive 32-byte `superclassHash` (§7.7.1). A decoder MUST reject any other value. The
field stays, mandatory and without `DEFAULT` (§4.5), as the version tag that a later
algorithm would use. An `EntryTemplate` and a stored `EntryRecord` match only when their
`hashAlgorithm` values are equal; with one admitted value this is always true for an
accepted record.

## D.1 Entry Instances (was §7.7.2; sidecar `EntryRecord`, scalar-only, non-JVM Registrar)

```asn1
EntryFieldValue ::= CHOICE {
    absent  NULL,          -- null field: wildcard in EntryTemplate, absent value in EntryRecord
    present OCTET STRING   -- DER-encoded field value per §7.6 scalar types
}

EntryRecord ::= SEQUENCE {
    -- MANDATORY, no DEFAULT (§4.5): under DER a DEFAULT-valued component must be
    -- omitted, and a divergent encoder would silently break the byte-equality
    -- matching rule below.
    hashAlgorithm   INTEGER (1),                    -- closed to 1 = ATOMIC DER SHA-256(DER(EntrySchemaRecord)) (RL-JGDMS-0196); any other value = reject
    schemaHash      OCTET STRING (SIZE(32)),        -- identifies the @SerialEntry class
    -- ORDER-SIGNIFICANT (§3.8): fieldValues[i] corresponds to fields[i]
    -- in the EntrySchemaRecord identified by schemaHash.
    fieldValues     SEQUENCE (SIZE(1..maxFields)) OF EntryFieldValue   -- §4.5
}
```

**Field-value matching.** Jini template matching uses `null` as wildcard and exact
equality for non-null fields. Since DER is canonical, equality is byte equality on
the `present OCTET STRING` value. A non-JVM Registrar performs matching with a
byte-string comparison and never needs to decode or understand the field type. This
holds because:
- DER canonical encoding guarantees: same value → same bytes.
- `EntryWireField` types are immutable value types (`String`, `Integer`, etc.)
  whose DER encoding is deterministic.

## D.2 Proxy Descriptor (was §7.7.4)

A service registered by a non-JVM node may either speak JERI DER natively, or
describe its interface for proxy factory code generation. `ProxyDescriptor`
accommodates both patterns.

```asn1
JeriEndpointRecord ::= SEQUENCE {
    spiffeId    UTF8String (SIZE(1..2048)),  -- SPIFFE ID URI; used to verify TLS identity
    host        UTF8String (SIZE(1..253)),   -- hostname or IP
    port        INTEGER (1..65535),
    tlsRequired BOOLEAN                      -- MANDATORY, no DEFAULT (§4.5)
}

TypeDescriptor ::= SEQUENCE {
    -- Java type name or primitive ("int", "java.lang.String"). A `void` return is
    -- the typeName "void" (freeze decision 12, design intent per RL-JGDMS-0195).
    typeName  UTF8String (SIZE(1..1024)),
    nullable  BOOLEAN                      -- MANDATORY, no DEFAULT (§4.5)
}

OperationDescriptor ::= SEQUENCE {
    name        UTF8String (SIZE(1..255)),
    -- ORDER-SIGNIFICANT (§3.8): parameter order is part of the method signature.
    parameters  SEQUENCE (SIZE(0..maxParameters)) OF TypeDescriptor,   -- §4.5
    returnType  TypeDescriptor
}

ServiceSpecRecord ::= SEQUENCE {
    -- Desired Java interface name; proxy factory generates this interface.
    interfaceName  UTF8String (SIZE(1..1024)),
    -- ORDER-SIGNIFICANT (§3.8): operation order determines generated interface layout.
    operations     SEQUENCE (SIZE(1..maxOperations)) OF OperationDescriptor,   -- §4.5
    -- Protocol identifier: "coap", "mqtt", "http", "jeri-der", etc.
    protocol       UTF8String (SIZE(1..255)),
    -- Protocol-specific endpoint URI (e.g. "coap://[::1]:5683/sensor").
    endpoint       UTF8String (SIZE(1..2048))
}

ProxyDescriptor ::= CHOICE {
    jeriEndpoint  [0] IMPLICIT JeriEndpointRecord,  -- device speaks JERI DER natively
    serviceSpec   [1] IMPLICIT ServiceSpecRecord    -- proxy factory bridge
}
```

**Proxy factory integration.** When a `serviceSpec` descriptor is received, the
proxy factory service:
1. Generates a Java proxy JAR implementing the described interface (translating
   Java method calls to the device's native protocol).
2. Submits the JAR to the SCAP pipeline.
3. Serves it via `DynamicProxyCodebaseAccessor` after a `SAFE` verdict.
4. Issues a `DigestGrant` + `LoadClassPermission` so client JVMs can load it through
   the normal `PreferredProxyCodebaseProvider` path.

Client JVMs discover the service, receive the `ServiceItemRecord`, and load the
generated proxy exactly as they would any other JGDMS proxy — SCAP, `DigestGrant`,
and `LoadClassPermission` apply unchanged.

## D.3 ServiceItem and ServiceTemplate (was §7.7.5)

```asn1
ServiceItemRecord ::= SEQUENCE {
    serviceId   ServiceID,
    -- behavioural; unordered (§3.8): a Jini attribute set is order-independent, so
    -- no element position here is order-significant. It is a canonicalise case, so it
    -- is a SET OF (tag 0x31), octet-sorted under Option A (X.690 §11.6): two encoders
    -- of the same attribute set produce byte-identical ServiceItemRecords (matters for
    -- content-addressing and Entry byte-matching). A decoder MUST reject an
    -- out-of-order SET OF. maxAttributes (64) is a profile ceiling (§4.5), not a Jini
    -- limit.
    attributes  SET (SIZE(0..maxAttributes)) OF EntryRecord,
    proxy       ProxyDescriptor
}

EntryTemplate ::= SEQUENCE {
    hashAlgorithm INTEGER (1),                    -- closed to 1 (RL-JGDMS-0196); MANDATORY, no DEFAULT (§4.5); MUST equal the stored EntryRecord's hashAlgorithm to match
    schemaHash    OCTET STRING (SIZE(32)),        -- identifies the @SerialEntry class to match
    -- ORDER-SIGNIFICANT (§3.8): fieldValues[i] matches fields[i].
    -- absent = wildcard (matches any value including null).
    -- present = must byte-match the stored EntryRecord fieldValues[i].
    fieldValues   SEQUENCE (SIZE(1..maxFields)) OF EntryFieldValue   -- §4.5
}

-- Context tags per §4.5 distinct-tag rule: serviceId, requiredInterfaces and
-- attributeTemplates are all OPTIONAL; each carries its own context tag, so they are
-- distinguishable when only some are present.
ServiceTemplateRecord ::= SEQUENCE {
    serviceId           [0] IMPLICIT ServiceID OPTIONAL,
    -- Interface identity is the interface NAME string (RL-JGDMS-0194, freeze decision
    -- 8), the fully qualified Java interface name. A service interface has no
    -- serialForm()/entryForm(), so no schema hash identifies it. The Registrar
    -- computes any interface hash locally from the name and MUST NOT trust a hash
    -- received on the wire.
    requiredInterfaces  [1] IMPLICIT SEQUENCE (SIZE(0..maxInterfaces)) OF UTF8String (SIZE(1..1024)) OPTIONAL,   -- §4.5
    -- behavioural; unordered (§3.8): an attribute-template set is order-independent
    -- (mirrors ServiceItemRecord.attributes), so it is an octet-sorted SET OF
    -- (X.690 §11.6; a decoder MUST reject an out-of-order SET OF).
    attributeTemplates  [2] IMPLICIT SET (SIZE(0..maxAttributes)) OF EntryTemplate OPTIONAL    -- same maxAttributes ceiling as ServiceItemRecord.attributes
}
```


## D.4 Open items (this appendix is not frozen)

These items are recorded, not decided. This appendix is outside the frozen core
(RL-JGDMS-0195), so none of them blocks STD-006 1.0, with one exception. The core record
`UnicastResponseRecord` (STD-006 §7.7.8) has a field of type `ProxyDescriptor` (§D.2). It
cannot freeze ahead of its own field type, so the status of `ProxyDescriptor` does block
that one core record until the operator rules (STD-006 §10, item 25).

1. **Array-valued `EntryWireField` (freeze decision 11).** Undecided. The decisions board
   of 2026-11-20 found the premise "the built `SchemaGenerator` rejects arrays" false: it
   accepts single-dimension arrays, and only its javadoc is stale. Until decided, this
   appendix does not say whether a `String[]` field value is permitted.
2. **`void` return (freeze decision 12).** `typeName` `"void"` stands as design intent. The
   board named an alternative: an `OPTIONAL` `returnType`, where absent means `void`.
3. **Interface list order.** `requiredInterfaces` stays a `SEQUENCE OF` as written. Whether it
   is a `SET OF` (it is an unordered requirement) has not been ruled.
4. **Duplicates in the `SET OF` fields.** `attributes` and `attributeTemplates` are
   octet-sorted. Whether a duplicate element is accepted has not been ruled.
5. **Code.** No Java code reads or writes these records. They freeze when code exists.
6. **A zero-field entry cannot be encoded.** `EntrySchemaRecord.fields` is
   `SIZE(0..maxFields)` (STD-006 §7.7.1), so a schema with no fields is valid. But
   `EntryRecord.fieldValues` and `EntryTemplate.fieldValues` are `SIZE(1..maxFields)`, so no
   record or template of that schema can be written. Either the lower bound becomes 0, or
   the text says that a zero-field entry is refused. Not decided.
7. **`EntryFieldValue` is an untagged `CHOICE`, and `present` is never checked for canonical
   form.** A proposed fix is in STD-006 §10, item 32, marked [PROPOSED - operator]. Nothing
   in §D.1 was changed for it.
