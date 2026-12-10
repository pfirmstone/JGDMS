claude-opus-5-5

# Review: DRAFT-STD-011-cost-model-changes-2026-12-11

Reviewer: claude-opus-5-5. Producer per the draft's line 3: claude-sonnet-5-5, so the review is cross-model.
Skills loaded: handover-composition, production-code. Not loaded: rag-file (no scan data) and code-comments (no comments judged).
Base: JGDMS `6da2e39a5` plus the uncommitted draft. Nothing in the repository was edited apart from this file.

**How the measurements were made.** Every number marked MEASURED comes from unmodified repository code, compiled into
`C:\Users\peter\AppData\Local\Temp\claude\s\622618354868\scratchpad\cost-review\` (`jgdms-cel` and
`jgdms-cel-authoring` from HEAD sources; `EntryProjection`, `FilterSet`, `FilterEval`, `FilterAdmission` and
`CompiledFilter` from HEAD sources; the jgdms-der, platform and collections jars from `target/`, dated 2026-11-16; the
outrigger-dl and jgdms-lib-dl jars from `.m2`, dated 2026-11-29). The JDK was DirtyChai 27-internal, on this machine.

- Timings are the best wall-clock time over 3 to 9 runs after warm-up, with no JMH. Their order of magnitude can be
  relied on; their digits cannot.
- The probe is `src\org\apache\river\outrigger\CostReviewProbe.java` and `DecodeFloorProbe.java`. The outputs are
  `run-q5.txt`, `run-mult.txt`, `run-contains.txt`, `run-plus0.txt` and `run-floor.txt`.
- `Kmp` in the probe is my own standalone search. Its numbers are **DIAGNOSTIC**: no linear search exists in
  production yet.
- The probe builds a FilterSet with its own wiring, following the loop at `OutriggerServerImpl` 2498-2503. Its
  timings are therefore DIAGNOSTIC, but `applicableTo().size()` is a direct production response.

## Findings, most serious first

### F1. The proposed requirement bounds comparisons, not work. It can be met vacuously. (Q1) CONFIRMED by reading and arithmetic; whether an implementer would do this is PLAUSIBLE

The draft's §6.6 text reads: *"at most `2 × (len(s) + len(sub))` element comparisons … (Knuth–Morris–Pratt meets this.)"*

- **The text is met with zero comparisons by two known algorithms.**
  - The textbook DFA form of KMP (`dfa[R][m]`) makes no element comparisons when it searches. Over UTF-16, R is
    65,536, so for a needle of m = 30,000 its table is 65,536 × 30,000 × 4 B, about 7.9 GB (arithmetic). The draft
    says to build the table "once per compiled expression", which in Outrigger is at admission.
  - Shift-Or (bitap) makes no element comparisons either. It does n × ⌈m/64⌉ word operations: about 28 million for
    n = 60,000 and m = 30,000.
  - A test that counts comparisons reads 0 for both, so it passes whether the work is linear or not. **Under the null,
    the gate cannot tell right code from wrong code.**
- **The element is not defined.** It could be an octet, a UTF-16 unit or a code point. Each implementer would count a
  different thing, all of them pass because every count is ≤ octets, and a portable test cannot be written.
- **The text does not say whether building the table counts.** The 2·len(sub) term covers it: KMP's failure function
  takes ≤ 2m comparisons.
- **The test is not specified.** The draft's "a count of comparisons showing the bound holds on the worst case" names
  no input family and no instrument.

**Fix (advice).**
- State the bound as at most `2 × (n + m)` iterations of the inner loops, each O(1). Count the preprocessing, and
  allow O(m) extra memory that does not depend on the alphabet.
- Pin the element unit. UTF-16 units and UTF-8 octets are both ≤ S octets, so either is sound.
- Gate it the way §6.9 rule 1 is gated (§13.1): an implementation test with an instrumented counter and a pass rule,
  not a corpus vector. Run it on an adversarial family: `a^(m-1)b` in `a^n`, Fibonacci strings, and needles longer
  than the haystack.

**The arithmetic of the bound itself holds.** My KMP counted 120,013 comparisons against a bound of 120,030 (60,000-unit
haystack `a…a`, 15-unit needle `a^14 b`, preprocessing included). That is nearly tight, so the factor 2 is needed. With
a 30,000-unit needle it counted 149,998 against 180,000 (`run-contains.txt`).

### F2. Ship the search and the charge together, or the change becomes a 1,000-fold per-entry DoS. Nothing proposed would catch a split. (Q2, rollout) MEASURED

Today `Evaluator.callContains` (`s.value().contains(n.value())`) and `CompiledNodes.Contains`
(`str(rr).contains(str(f.ref))`) both call `String.contains`. Outrigger evaluates through `Evaluator`
(`FilterEval.matches`, `new Evaluator()` at line 267). Timings from the production `Evaluator` on a 60,000-character
field `a…a`:

| Needle `a^(m-1)b` | C(E) today | C(E) as proposed | String.contains, now | Diagnostic KMP |
|---|---|---|---|---|
| 15 B | 983,043, accepted | 131,105 | 1.58 ms | 0.32 ms |
| 1,000 B | 65,536,003, rejected | 133,075 | **95.7 ms** | 0.28 ms |
| 30,000 B | 1,966,080,003, rejected | 191,075 | **1.87 s** | 0.35 ms |

- MAX_CEL_WIRE_BYTES is 64 KiB (`FilterEnvelope.java:82`), so two 30,000-byte needles fit in one filter. That is about
  **3.7 s per entry** (arithmetic from the 1.87 s measured for one), against 1.58 ms worst today.
- The draft's "upgrade servers before clients" covers only the usability skew between a client and a server, and that
  failure is loud (COST_EXCEEDED).
- The draft's new tests compare the new search with `String.contains` and count its comparisons. None of them asserts
  that **both** evaluators call the new search. If the charge landed with one evaluator unconverted, every test listed
  would still pass.

**Fix (advice).** Put the search and the cost change in one commit. Add a test that drives `Evaluator` and
`CompiledNodes` through the adversarial input and reads an instrumented step count, on the pattern of
`sizeStringComputationCountForTesting`.

**Rollback.** `rebuildFilterSet` re-admits a persisted registration at recovery, and its javadoc says "the caller drops
the registration rather than recovering it" (`OutriggerServerImpl` around 2453-2476). Rolling a server back would
therefore silently drop every registration admitted under the new charge. The rollout notes should say so.

### F3. Up to 256 identical filters are evaluated per candidate, which the cost gate cannot see. This predates the draft and multiplies whatever it admits. (Q2, per operation) MEASURED

- `FilterSet.Builder.add` appends every schema-less filter with `schemaLess.add(filter)` and does not de-duplicate it
  (`byDigest` does de-duplicate).
- `applicableTo` returns all of them (`out.addAll(schemaLess)`), and `FilterEval.matches` evaluates every one
  (lines 268-292).
- The multi-template operations admit the filter once per template, null templates included (`OutriggerServerImpl`
  2441-2443, 2500-2502 and 2521-2523), up to `MAX_TEMPLATES = 256`.
- `assertOneEnvelope` guarantees that all these filters carry the same expression, so the repeats are pure waste.

Measured with `15 × (name <= name)`, C(E) = 983,099, and a 60,000-character name (`run-mult.txt`):

| Null templates | `applicableTo().size()` | Time per candidate |
|---|---|---|
| 1 | 1 | 0.77 ms |
| 16 | 16 | 5.0 ms |
| 256 | **256** | **72.5 ms** |

Where this runs makes it worse:
- It runs inside `synchronized (handle)` (`EntryHolder.confirmAvailability`, line 455, with the call at 507).
- For watchers it runs on the single journal thread, at every write (`EventRegistrationWatcher` 216,
  `AvailabilityRegistrationWatcher` 217).

The real bound per candidate is therefore 256 × C(E). Combined with F2's hazard that is about 16 minutes per candidate
(arithmetic). This is the G10 shape: the fence is at the boundary (per filter), and the interior (per FilterSet)
multiplies it.

**Fix (advice).** Keep one schema-less filter. All the filters are equal, so evaluating one is enough.

### F4. One conformance fencepost would stop testing anything without failing. (Q6) CONFIRMED by reading and arithmetic

`jgdms-cel/src/test/resources/conformance/vectors/verify-accept.json:4` is the exact-boundary accept vector for
`maxExprCost`: `contains(recv1, "x"*15)` plus `startsWith(…16953)`, with C(E) = 1,000,000 exactly.

| Vector | C(E) as proposed | Effect |
|---|---|---|
| verify-accept.json:4 | 1 + (1 + 2 × 65,551 + 2) + 16,956 = 148,062 | **Still accepted. It passes but no longer pins the boundary.** |
| verify-reject.json:26, the reject partner | 148,063 | Becomes an accept, a loud failure |
| verify-reject.json:15, the 2^32 probe | 262,147 | Becomes an accept, a loud failure |

§13 item 2 requires the exact pair, and `CORPUS-FORMAT.md:258` describes it. The draft names none of these files.
Rebuild the pair from another term, for example `in` over a list literal.

### F5. The draft's code plan does not match Outrigger's evaluation path. (Q1 and Q6) CONFIRMED by trace

The draft says the table "can be built once per compiled expression". Outrigger has no compiled expression: `FilterEval`
evaluates the AST with a fresh `Evaluator` per candidate (lines 267-269), and `CompiledNodes` is not used on that path
(a grep for `FilterEval.matches` lists only the watchers and `EntryHolder`).

So the table is either rebuilt for every candidate or cached on the AST or `CompiledFilter`, which is a design decision
the draft has not taken. Rebuilding it per candidate allocates `int[m]` per `contains` (up to about 240 KB for two
30,000-unit needles) per evaluation, times F3's 256.

§3.2(iv) lists the allocating constructs as a closed set, and a search table is not in it. It, and Claim 4, must be
amended. The table fits the existing O(|E|) term.

### F6. Q5, "Outrigger cannot evaluate a filter that reads a list field": TRUE, and broader than stated. MEASURED

Through `FilterAdmission.admit` and then `FilterEval.matches`, with entry `Tagged{String name; String[] roles}`
(`run-q5.txt`):

| Filter | Candidate | Result |
|---|---|---|
| `"admin" in roles` | roles = {admin, ops} | **admitted** (C(E) 393,219, concrete or null template), then matches = false, counted fail-closed |
| `true \|\| "admin" in roles` | roles = {admin, ops} | false |
| `has(roles)` | roles = {admin, ops} | false |
| `!has(roles)` | roles = {admin, ops} | false |
| `!has(roles)` | roles = null | **true** |
| `name == "x"` (control) | roles = {admin, ops} | true |

- **The exclusion is syntactic.** Any mention of the field, even in an untaken branch, excludes every candidate that
  holds a non-null array there. The cause is that `referencedFieldNames` collects names from the whole AST and a
  projection failure excludes the whole candidate.
- **An `ArrayList` field cannot be stored at all.** Building the entry threw "EntryRepV2 … unsupported object type
  java.util.ArrayList; @AtomicSerial-restricted".
- **The fail point is not the one the draft cites.** It is `DerObjectStreamCodec.expectedScalarTag`, which returns null
  for `array:*`. That makes `decodeScalarSliceValueClassFree` return `NON_SCALAR_SLICE`, and `decodeSliceValue`
  throws. `EntryProjection.toScalarCelValue` is never reached.
- **Admission is silent.** `DerSchemaChainView.celTypeOfWireType` maps `array:*` to empty, meaning "defer", so these
  filters are accepted and then exclude everything.

Recommendation 3 should add "reject at admission, or at least warn" as an interim step.

**The draft's K + S argument holds** in Outrigger: the 64 KiB budget is shared by the needle field and the list. It is
sound only if §10.3 makes the per-candidate total budget normative, as the draft itself says.

### F7. Q3, "charging by schema types is unsafe": the conclusion is right; the reason is incomplete. Schema-less case CONFIRMED; concrete-template case PLAUSIBLE

**The draft's reason holds in Outrigger, through two paths.**
- A schema-less filter has no schema to charge by.
- A candidate whose digest differs from the template's gets a concrete filter and is resolved against its own chain
  (`FilterSet.applicableTo` 141-163).
- `EntryRep.checkIntegrity` says "no comparison with the body's own chain". The writer therefore chooses the v2 chain
  independently of the hashes used for template matching.
- In the `+ 0` run, string-valued fields reached evaluation under a schema-less filter.
- I did not trace whether a concrete-template candidate can carry `lo: String` while still byte-matching.

**There is a stronger reason that applies to every consumer.** §3.1 Claim 3 computes C(E) "from E and the profile
ceilings alone", and §10.2 defines static kind "without a schema … so that a second implementation computes the same
integer". A schema-typed charge makes admission depend on the registration schema. That breaks both of those, and
§12.4's "never licenses an evaluator to skip a dynamic check".

**The only safe form puts the type assertion in the expression.** If the evaluator enforced a type chosen at
registration, the outcome would depend on the verification context, which breaks Claim 2. An assertion written in the
expression is exactly what `+ 0` is.

### F8. Q4, `lo + 0 < hi + 0`: sound against a hostile writer. Give it only as interim, informative advice. MEASURED

**It is sound.**
- 16 plain comparisons cost C(E) = 1,048,639 (rejected); with `+ 0` they cost 127.
- On Integer fields the filter matched. On String fields of 30,000 characters each it was excluded (fail-closed).
- `Evaluator.evalArith` returns `TYPE_MISMATCH` in O(1) for operands that are not numbers. The static-kind table in
  §10.2 makes ADD numeric, so every conformant verifier charges it 1.
- Against a String-typed template, admission rejects it loudly ("'+' requires int x int or double x double").

**The caveats must travel with the advice.**
- **"Nothing is scanned" is true of evaluation only.** The projection still decodes both strings, and that decode is
  not charged. The excluded string candidates took 0.69 ms each. A `has(name)` filter (C(E) = 2) took 0.47 ms on a
  60,000-character field against 0.16 ms on a 1-character field. That is the local-rep fallback path; the server path
  reuses `decoded()` and was not measured.
- **Mixing int and double fails silently.** `lo + 0 < hi + 0.0` on two Integer fields returned matches = false under a
  schema-less filter, so every entry is excluded. With a concrete template the mismatch is rejected loudly.
- **null == null** stops matching, as the draft already says.
- **Never suggest `double(lo)`** for integer fields: it loses precision above 2^53, for example for nanosecond
  timestamps.
- **Make the advice test-backed.** Its safety depends on no evaluator rewriting `x + 0` to `x`. Observable equivalence
  already forbids that, but the corpus should hold a `s + 0 ⇒ TYPE_MISMATCH` vector so the dependency is tested.

**Where to give it.** In `CelCostCheck`'s message and in informative text. It should not become a normative idiom: it
leaks a limitation of the cost model into users' filters.

### F9. Q1, units: sound as a count of comparisons; measured, it costs the most per unit of any row timed. MEASURED and DIAGNOSTIC

**In the units of the table, the formula is a valid count.**
- Search takes ≤ 2n comparisons and preprocessing ≤ 2m.
- S is in octets, which is ≥ UTF-16 units and ≥ code points, so the haystack term is conservative.
- In Outrigger the receiver is ≤ 64 KiB, because `MAX_PROJECTION_DECODE_BYTES` charges `payload.length`.

**In time per charged unit, it is the most expensive row measured.**

| Construct | Time per charged unit |
|---|---|
| Diagnostic KMP | ≈ 2.1 to 2.4 ns |
| `String.contains` at today's admitted maximum | ≈ 1.6 ns |
| `<=` (`compareCodePoints`) | ≈ 0.27 ns |
| `==` | ≈ 0.15 ns |

The last two are arithmetic: FilterEval totals minus the 0.47 ms `has(name)` floor, divided by 983,099. The 256-template
run independently gives 0.28 ms per evaluation of the `<=` chain.

**The worst work per entry therefore stays about the same, if the search is linear:** 7 × 16-byte `contains` took
1.93 ms with 840,098 comparisons (diagnostic), against 1.58 ms worst today.

### F10. Further items missing from the "what has to change" list (Q6). Census by helper a4aa696653db4e548, spot-checked

- **Tests:** `FilterByARuleTest.overExpensiveRuleRefusedAtRegistration`
  (`examples/wire-protocol-showcase/…:105`, a 24-character `contains`) and the demo5 self-check `Reader.java:181-185`
  expect a 24-character `contains` to be rejected. Under the proposal it costs 131,123 and is accepted.
  `CelVerifierCompositionTest.costGateFailure_neverReachesStaticTypeCheck` (line 52) relies on a 65,536-byte
  `contains` failing the cost gate.
- **Corpus:** the three vectors and `CORPUS-FORMAT.md` (F4).
- **Spec text:**
  - STD-011 §13 item 2 (line 1900) names "the worst-case `contains` term" as the 2^32 probe.
  - Appendix B §B.13 item 6 (line 1291) does the same.
  - §3.2(iv), the allocation list (F5).
- **`CelCostCheck`:** the message at lines 98-100, "contains() costs 65536 for each byte of its search string", is used
  in the multi-part case as well, not only the single-part case the draft mentions.
- **Versioning:** the change alters which expressions are admitted and changes corpus vectors. Under §13 item 5 the
  standard version and the corpus version must be bumped.
- **Rollout:** ship the search and the charge in one artifact (F2), and note the drop on rollback (F2).
- **Negative:** the helper found no evaluator outside `Evaluator` and `CompiledNodes` (Rust or other), using the
  patterns listed in `census.md`. The link where that could first fail is a vector whose hex was not decoded, so a
  `contains` that its description does not mention would be missed.

## Verdicts on the three recommendations

| # | Recommendation | Verdict |
|---|---|---|
| 1 | Require a linear-time search and charge for it | **Sound with changes.** Rewrite the requirement as steps plus memory, with a pinned unit and preprocessing counted, and an instrumented test on both evaluators (F1). Ship the search and the charge together (F2). Repair the fencepost vectors (F4). Amend §3.2(iv) (F5). Bump the version (F10). |
| 2 | Do not charge by schema types; document `+ 0` | **Not charging by schema: sound** (F7). **`+ 0`: sound with changes.** Give it as informative interim advice, with the int/double, null and decode-floor caveats, and never suggest `double()` (F8). |
| 3 | Do not cheapen list searches yet; Outrigger cannot read list fields | **Sound.** The claim is confirmed by a run. Add rejection or a warning at admission, and correct the cited fail point (F6). |

## What I did not check

- The full operations (`contents`, `take`, `notify`) were not run end to end through `OutriggerServerImpl`. F3's
  wiring is read from source; its timing comes from my own wiring.
- The server-path projection (with `decoded()` reused) was not timed. The decode floors above are from the fallback path.
- Whether a concrete-template candidate can carry a mis-typed chain and still byte-match (F7) was not traced.
- No cap on the number of filtered watcher registrations per client was looked for.
- `CompiledNodes` was not timed, because Outrigger does not use it.
- No mvn test runs. No JMH. Timings come from one machine.
- The board guidance was skimmed (Part I headings, G10, G13, §2.2 item 3), not read in full.

## Helpers

- `a4aa696653db4e548`: scribe, claude-sonnet-5-5. Read-only census of everything that depends on the `contains`
  charge, written to `C:\Users\peter\AppData\Local\Temp\claude\s\622618354868\scratchpad\cost-review\census.md`. I
  spot-checked the FilterByARuleTest, demo5, CelVerifierCompositionTest, the three vectors, `CORPUS-FORMAT.md`,
  Appendix B 1291 and `CelCostCheck` 98-100: all present as reported.
