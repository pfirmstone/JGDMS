# SOW — Rust and Haskell peer implementation plan: JERI + ATOMIC DER + DETERMINISTIC CEL

- **Drafted:** 2026-08-29.
- **Status:** DRAFT — planning only. **No code has been written or is proposed by this document.**
  This is a task breakdown and sequencing plan for a non-JVM peer implementation, folding in the
  Entry-representation question that was raised while scoping it. Where the underlying design docs
  say "research" or "skeleton, prose not written," this document repeats that status rather than
  presenting the work as further along than it is.

- **Companions — read in this order before starting:**
  1. `investigation-haskell-atomic-der-dedup-cel-feasibility.md` — the existing Haskell feasibility
     verdict ("feasible with caveats, no blocker") and its §8 effort ranking, which this plan adopts
     and extends to Rust. Read in full; this document does not re-derive §§1–7's per-layer findings
     (numeric semantics, transcendentals FFI, strings, laziness discipline, SHA-256/dedup) — take
     them as settled for Haskell and, where §8 says a finding is language-independent, for Rust too.
  2. `der-rust-collection-mapping.md`, `der-haskell-collection-mapping.md` — the only concrete
     per-language codec sketches that currently exist (collection-ordering discipline only). Both
     are marked "research / cross-language design note" — no other part of either codec is designed.
  3. `investigation-atomicserial-schema-readahead-filtering.md` and its portability follow-on
     `investigation-readahead-filter-rust-haskell-portability.md` — the latter's Question 6 answer
     (fold the Tier A admission hook into each base codec's design *now*, day one, rather than
     retrofit it the way Java did) is a direct input to Part 2.2 below.
  4. `JGDMS-STD-012-JERI-Transport-v0.1-DRAFT.md` — **skeleton only**, no section written to full
     prose. Read its status line before assuming it can be implemented from.
  5. `SOW-JERI-Standard-Modernization.md` — the task list that produces STD-012's prose; its own G9
     acceptance criterion ("a Rust peer implements from the doc alone") is why JERI gates this plan
     (Part 1).
  6. `SOW-DER-JERI-CEL-Remaining-Work-2026-07-25.md` §3.2–3.3 — the existing gating statement this
     plan generalizes: today it is written for Rust only ("Rust JERI DER → then CEL Rust evaluator
     ... gated on ... JERI standard being written to G9"). Part 1 below treats the same gate as
     applying to Haskell, since nothing in the gate's reasoning is Rust-specific.
  7. `JGDMS-STD-006-DER-WireFormat-v0.13-DRAFT.md` (+ Appendix C, Stream Schema Dedup) and
     `JGDMS-STD-011-CEL-Filter-Expression-Format-v0.1-DRAFT.md` (+ Appendix B) — the two standards
     that, unlike STD-012, are already written to a level a non-JVM implementer can work from
     (the "G9 already met" layers; see Part 1).

## Background

Peter's question that this document folds in: whether Rust or Haskell would need something
equivalent to Java's dynamic `Entry` class generation. The answer bears directly on scope, so it is
addressed first (Part 0) before the JERI/DER/CEL plan proper (Parts 1–3), rather than as an
afterthought — it changes what the peers need to build, not just how.

The plan proper exists because "implement JERI + ATOMIC DER + CEL in Haskell and Rust" is not one
task. It is four components (JERI transport/invocation, DER codec, dedup layer, CEL evaluator)
crossed with two languages, and — per the companions above — the four components are not equally
specified, equally hard, or even orderable the same way in both languages. This document's job is
to say, concretely, what to build first in each language and why, not to re-establish that any of
it is feasible (already done, for Haskell, by the feasibility investigation).

## Part 0 — Entry representation needs no dynamic class generation in either language

**Finding:** neither Rust nor Haskell should attempt to replicate Java's dynamic `Entry` class
generation. It is not a missing capability that needs to be built for these peers — the mechanism
it replaces is a Java-specific backward-compatibility obligation that does not exist for a
ground-up peer.

1. **Why Java does it at all.** `net.jini.core.entry.Entry` is a legacy Jini lookup-service
   contract: existing clients expect a *named class* with public fields and a no-arg constructor.
   When an `Entry`'s schema arrives over the wire without that class available locally, JGDMS
   synthesizes one at runtime (bytecode generation) so old lookup-service client code keeps working
   unmodified. This is compatibility machinery for a decades-old API shape, not a requirement of
   the ATOMIC DER model itself — DER already carries the schema with the bytes and does not need a
   loaded class to read a value (`decodeToFieldMap`: class-free, reflection-free, no constructor
   invoked).

2. **Neither peer language has (or needs) the equivalent mechanism.** Rust has no runtime bytecode
   generation facility in stable Rust at all — this is not a gap to fill, it is simply not how the
   language works. Haskell has a theoretical path (compiling and loading source at runtime via the
   GHC API, or the `hint` package) but it is heavyweight and impractical for this purpose, and nothing
   in either language's ecosystem expects a named-class Entry shape the way old Jini lookup clients
   do — there is no legacy client population on either peer to stay compatible with.

3. **What each peer should do instead: use the generic field-map/record shape natively.** Both
   languages should represent a decoded `Entry` the same way `decodeToFieldMap` already represents
   one on the Java side before any class is involved — `className → (fieldName → value)` — as a
   native structure: a Rust enum (`DerValue`, or similar, matching the wire-type token vocabulary in
   `der-rust-collection-mapping.md` §0) or a Haskell algebraic data type. This is not a lesser
   substitute for dynamic class generation; it is the same schema-with-bytes projection Java's own
   read-ahead path already uses, and it is a *smaller* amount of machinery than Java needs, because
   Java carries the legacy-compatibility burden and these peers do not.

4. **Compile-time codegen is an optional later ergonomic increment, not a requirement.** Where a
   service's `Entry` schemas are known in advance, Rust proc macros or Haskell Template Haskell can
   generate strongly-typed accessors over the generic field map, the way a schema-derived struct is
   nicer to use than a raw map. That is a convenience layer to consider once a base codec exists
   (see Part 2), never a prerequisite for correctness, and out of scope for this plan's first
   increment.

5. **This also means Entries never need the process-isolation/stub treatment proxies need on
   either peer.** That distinction (established in the process-isolation design work: a stub is
   only required for a proxy, because a proxy carries remote *behavior*; an Entry is pure data,
   materialized directly from the DER schema) applies identically off the JVM. A Rust or Haskell
   peer receiving an Entry has nothing to isolate — no code is loaded, named, or executed to
   represent it — and receiving a proxy from such a peer raises a separate, harder question (an
   arbitrary remote peer's proxy execution model) that this document does not attempt to scope.

## Part 1 — Sequencing: why JERI gates the whole plan, in both languages

This is the load-bearing fact for the rest of the document, and it is not this document's own
finding — it already exists, stated for Rust, in `SOW-DER-JERI-CEL-Remaining-Work-2026-07-25.md`
§3.2: *"The Rust DETERMINISTIC CEL evaluator (T4) is gated on a Rust JERI DER implementation, which
is gated on the JERI standard (§3.3) being written to G9 (implementable-from-doc-alone)."*

Three things are true simultaneously and jointly produce this gate:

- **STD-006 (ATOMIC DER) and STD-011 (DETERMINISTIC CEL) are already specified to the level a
  non-JVM implementer can work from** — both have ASN.1 modules (`docs/asn1/`), and per
  `SOW-JERI-Standard-Modernization.md`'s own framing, STD-006 (+ Appendix C) and STD-011 (+
  Appendix B) already let a peer implement "the object and expression layers from the docs alone."
  The DER codec and the CEL evaluator are *not* blocked on more Java-side documentation work.
- **STD-012 (JERI Transport & Invocation) is a skeleton, not a specification** — section headings
  and one normative-intent sentence per section, explicitly not implementable yet. Its own status
  line says so. A peer cannot implement JERI's mux/invocation/DGC layer from STD-012 today; it
  would have to read trunk Java as reference instead (`net/jini/jeri/connection/doc-files/mux.html`
  v1.1, the `OutboundRequest`/`InboundRequest`/`Connection`/`ServerConnection` javadoc that the
  board seat rules is "today's real spec," and SRC-RR-116 for DGC) — exactly the finding the
  Haskell feasibility investigation's §8 already reached independently: JERI is "hard by scope not
  language," and it is the one area not covered by a self-contained spec the way DER/CEL are.
- **CEL evaluation over remote data and JERI invocation are, in this codebase, coupled at the
  transport** — a peer CEL evaluator that can only run against locally-supplied test vectors is a
  real and useful deliverable on its own, but the deployment this whole line of work is for
  (Outrigger filter pushdown, a Rust/Haskell participant actually talking to a JGDMS/DirtyChai
  deployment) needs JERI underneath it. That is what "gated on" means in §3.2 — not that the CEL
  evaluator cannot be *built* without JERI, but that it cannot be *used as a JGDMS peer* without it.

**This plan treats the same gate as applying to Haskell, not just Rust.** Nothing in the three
bullets above is Rust-specific: STD-012's skeleton status is language-independent, and the Haskell
feasibility investigation's own §8 reached the identical "JERI hardest, identical difficulty in
Rust" conclusion from the Haskell side. The existing gating statement is written for Rust only
because that is the peer the CEL Filter Format SOW's T4 happens to name; it should be read as the
general rule, and this document makes that explicit rather than leaving it as an implied
Rust-specific case. `[OPEN]`: whether STD-012's own G9 acceptance bar should be *proven* by an
independent Haskell peer in addition to the named Rust one, or whether one non-JVM implementation
is treated as sufficient evidence the doc is implementable-from-alone — the existing SOW language
only names Rust for this; that asymmetry should be resolved when `SOW-JERI-Standard-Modernization.md`
is next revisited, not silently inherited here.

**Practical consequence for sequencing (both languages):** build the DER codec and the CEL
evaluator first — they are gated on nothing but implementation effort — and treat JERI as the
long-pole item that determines when either peer can act as a real JGDMS participant rather than a
standalone codec/evaluator. This is exactly the Haskell feasibility doc's own effort ranking
(transport hardest; CEL structurally easy but exactness-hard; DER codec medium; dedup smallest),
generalized to Rust, where §3.2 already independently arrives at the same order for the one
component it discusses.

## Part 2 — Per-component plan

Both languages are planned together per component, because the hard part of each component (per
the feasibility investigation's §8 and the STD-012 gap analysis above) is largely
language-independent scope, not language-specific difficulty — the differences that *do* exist are
called out explicitly within each component below.

### 2.1 JERI transport & invocation — the long pole, both languages

- **Blocked on:** `SOW-JERI-Standard-Modernization.md`'s prose-writing task (STD-012 §§ mux,
  invocation, fault marshalling, constraint model, endpoint families, DGC) reaching G9. This is
  Java-side documentation work this plan does not do — it is upstream of both peer implementations,
  named here as a dependency, not as a task this document assigns.
  - **Interim path, if the peer work starts before STD-012 reaches G9:** implement directly against
    trunk Java as reference (the mux.html v1.1 spec + the javadoc the board seat rules is the real
    spec + SRC-RR-116 for DGC) rather than waiting, understanding that whatever is built this way
    inherits reference-implementation risk (undocumented behavior copied faithfully vs.
    intentional deviation) until the standard's prose exists to check against. This is the same
    risk `SOW-JERI-Standard-Modernization.md` names as the reason G9 acceptance requires successful
    implementation *from the doc alone* — building from trunk first does not satisfy that bar
    retroactively; it produces a peer that will need to be re-validated against the prose once
    written.
- **Ratified invocation-layer facts usable now, regardless of prose status** (per
  `SOW-DER-JERI-CEL-Remaining-Work-2026-07-25.md` §3.3): the method-identifier map (`0x00` reject /
  `0x01` SHA-1, sunset JGDMS 5.0 / `0x02` DER SHA-256, length-delimited, SHA-512-capable, 128-bit
  default) is ratified, not skeleton — a peer can implement the invocation identifier scheme
  correctly today even though the surrounding prose is not yet written.
- **Language-specific transport ingredients** (per the feasibility investigation, Haskell side):
  `network` for sockets and `tls-2.4.3` for a native-Haskell TLS stack supply the raw ingredients;
  the mux/invocation logic on top is the unspecified part discussed above, not the transport
  substrate. `[OPEN]`: the equivalent Rust crate survey (a `tokio`/`rustls`-based sketch analogous
  to the Haskell doc's) does not exist yet in this repo — `der-rust-collection-mapping.md` is
  scoped to collection ordering only and says nothing about transport. This is a gap in the Rust
  material relative to the Haskell material (see Part 4), not a finding that Rust lacks suitable
  crates.
- **DGC:** STD-012 depends on STD-008 §6, which is "the DGC modernization design-of-record" —
  DER-native DGC per STD-006, with the residual legacy `readObject` path flagged separately for
  removal. A peer's DGC implementation should target the DER-native design, not the legacy path.

### 2.2 ATOMIC DER codec — medium difficulty, both languages, and where the read-ahead filter folds in

- **Status quo:** collection-ordering discipline is mapped for both languages
  (`der-rust-collection-mapping.md`, `der-haskell-collection-mapping.md`); nothing else about
  either codec is designed yet — no scalar encoding walkthrough, no schema-chain/dedup handling
  sketch, no admission-filter hook, for either language.
- **Difficulty assessment (adopted from the feasibility investigation, applies to both):** medium.
  ADTs — Rust enums and Haskell algebraic data types alike — map close to 1:1 onto STD-006's closed
  CHOICE/tag registries, giving a natural reject-by-construction pattern-matching style for
  unrecognized tags in both languages. Rust's ownership model is the one place this may differ
  from Haskell's story: `[OPEN]` per
  `investigation-readahead-filter-rust-haskell-portability.md` Question 3, it is not yet established
  whether Rust's ownership rules force an earlier commitment to a concrete typed allocation than the
  Java `decodeToFieldMap` behavior ("no class loaded, no constructor invoked") assumes, or whether an
  equivalent read-without-reconstruct borrow/projection can be expressed without it.
- **Fold-in from the read-ahead filter portability investigation (Question 6):** that investigation's
  own conclusion is that *now* — before either base codec exists — is the cheaper time to settle the
  schema-verified-before-construction admission seam, compared to Java, where the filter is being
  retrofitted onto an already-shipping codec. This plan adopts that conclusion directly: **the
  schema-digest-verified / not-yet-constructed hook point (Tier A: class-name/schema-digest
  allowlist) should be a day-one part of each base codec's decode pipeline design**, not a later
  addition. Concretely, whoever designs the Rust and Haskell codec decode paths should locate and
  document this seam as part of that design, answering
  `investigation-readahead-filter-rust-haskell-portability.md`'s Questions 1 and 4 (hook location;
  digest-verification-before-filter ordering) as part of the codec's own architecture, not as a
  separate later investigation.
- **Haskell-specific:** the feasibility investigation's §2 laziness-discipline finding applies to
  the base codec's own fail-closed obligations already, independent of the filter question — a
  strictness discipline is needed so a `REJECT`-equivalent verdict (malformed input, ceiling
  violation, unrecognized tag) cannot be bypassed by an unevaluated thunk. The portability
  investigation's Question 2 (does a filter hook need its *own* forcing point, or does it ride the
  codec's existing strictness discipline) should be answered once the base codec's strictness
  points are actually decided, not before — this plan defers it to that point rather than
  guessing at codec internals that do not exist yet.

### 2.3 Stream schema dedup — smallest component, both languages

- Per the feasibility investigation: a table/ceilings/traversal rule bolted onto an existing codec,
  the smallest of the four components. STD-006 Appendix C is the normative source (the `[15]`
  version octet `8F 01 01`, per-marshal-stream dedup table lifetime — "cited, never restated" per
  STD-012's own framing). No component-specific caveats beyond what Part 2.2 already covers for the
  base codec it sits on top of.
- **Sequencing:** build after the base codec exists (it modifies the codec's chain-decode path),
  before or alongside CEL — it has no dependency on CEL or JERI.

### 2.4 DETERMINISTIC CEL evaluator — structurally easy, exactness-hard, both languages

- **Structural shape:** per the feasibility investigation, a small closed expression language (27
  node kinds in the Java sealed `ExprNode` AST) — this maps naturally onto a Rust enum or Haskell
  ADT the same way the DER codec's tag registries do.
- **Where the real difficulty is:** not the shape, but exactness under the bit-identical-output
  conformance regime STD-011 requires — this is the "correctly-rounded transcendentals" problem,
  and the reason `SOW-DER-JERI-CEL-Remaining-Work-2026-07-25.md` §3.2 calls out **CORE-MATH as
  shared C** across a future Rust *and* Haskell peer specifically — both language plans should
  bind to the same CORE-MATH-based transcendentals implementation via FFI rather than each
  re-deriving correctly-rounded math independently, since divergent rounding between peers would
  break exactly the bit-identical-corpus guarantee STD-011 exists to provide.
- **Scope note carried over from the Java side, applies identically to both peers:** the Java
  `jgdms-cel` module currently ships only a wire *decoder* plus the evaluator and verifier — it has
  no text parser and no wire *encoder* yet (§3.1 of the remaining-work SOW: T-CEL-A/T-CEL-B, not yet
  built). A peer evaluator only needs to *consume* the wire form to evaluate rules, so this gap does
  not block a peer evaluator — but a peer that also wants to *author* rules as text, or generate its
  own conformance vectors, inherits the same missing-parser/encoder gap the Java side has, since
  STD-011's textual grammar is defined once and shared, not duplicated per peer.
- **Dependency on JERI:** per Part 1, the evaluator itself is buildable and testable against local
  vectors without JERI; acting as a live filter-pushdown participant in an Outrigger deployment
  needs the transport underneath it.

## Part 3 — Cross-language shared work (build once, not twice)

A few pieces of this plan are explicitly not "do it once per language" — building them twice risks
exactly the kind of cross-peer divergence STD-006/STD-011's bit-identical guarantees exist to
prevent:

- **CORE-MATH transcendentals (C, via FFI)** — one shared implementation, bound from both Rust and
  Haskell, per Part 2.4. Do not let either peer's FFI binding drift into reimplementing rounding
  behavior independently.
- **ASN.1 modules (`docs/asn1/`)** — already validated with `asn1tools`; both codecs should be
  checked against the same modules, not independently-interpreted prose.
- **Conformance corpora** — STD-006/STD-011's bit-identical-across-implementations guarantee is only
  actually verified by testing both peers against the same corpus. `SOW-DER-Stream-Schema-Dedup.md`
  T5 already names a Rust conformance corpus as scoped-but-not-built (§3.6 of the remaining-work
  SOW); this plan extends that to say a Haskell peer needs the same corpus run against it, not a
  separately-authored one, once both codecs exist.
- **JERI reference reading, if the interim (pre-G9) path is taken (Part 2.1):** if both language
  efforts proceed against trunk Java before STD-012 reaches G9, they should read the *same* trunk
  reference and flag the *same* deviations, rather than each independently reverse-engineering
  mux.html v1.1 and risking two different peers disagreeing about undocumented behavior neither one
  has a standard to check against yet.

## Part 4 — The Rust/Haskell material asymmetry, named plainly

The Haskell side of this plan rests on an existing, fairly thorough feasibility investigation
(`investigation-haskell-atomic-der-dedup-cel-feasibility.md`, 10 sections covering codec, laziness
discipline, collections, numeric semantics, transcendentals FFI, strings, dedup, and transport).
The Rust side rests on one narrower document (`der-rust-collection-mapping.md`, collection ordering
only) plus the single gating sentence in `SOW-DER-JERI-CEL-Remaining-Work-2026-07-25.md` §3.2. This
plan has generalized the Haskell findings to Rust wherever §8 of that investigation already says a
finding is language-independent (transport difficulty, CEL structural shape, dedup being the
smallest piece), but that is a generalization, not a Rust-specific investigation — the Rust-specific
questions Part 2 above marks `[OPEN]` (ownership/allocation timing for a read-without-reconstruct
codec path; the transport-crate survey) are exactly the gaps a Rust-side companion to the Haskell
feasibility investigation would close. **This document does not attempt to write that companion
itself** — scoping it, the way `investigation-readahead-filter-rust-haskell-portability.md` was
scoped as a companion to the Java-side read-ahead filter memo, is a reasonable next increment if
the Rust peer work is prioritized ahead of or alongside the Haskell peer work, and is named here as
a candidate follow-on rather than undertaken in this document.

## Non-goals

- Do not implement anything in any language. This document plans and sequences; it does not write
  Rust, Haskell, or Java code, and does not write STD-012's normative prose (that is
  `SOW-JERI-Standard-Modernization.md`'s task, not this one).
- Do not re-litigate the Haskell feasibility verdict or the read-ahead filter's Tier A/B design —
  both are taken as settled per their own companions above.
- Do not attempt to resolve the `[OPEN]` items this document marks (STD-012 G9's single- vs.
  dual-peer proof question; Rust ownership/allocation timing for the codec; the Rust transport-crate
  survey). Each is named as a gap for a future scoping pass, not answered speculatively here.
- Do not assume STD-012 reaches G9 on any particular timeline. This plan sequences around that gate;
  it does not estimate when the gate opens.

## Constraint on how this document's follow-on work is completed

This plan spans two repositories with a stated AI-contribution policy (`CLAUDE.md`, `AI_POLICY.md`,
and — for OpenJDK-adjacent work — `openjdk_ai_policy.md`, all in DirtyChai; the equivalent policy
governs whichever repository a given increment of this plan actually lands in). Any agent, human or
AI, picking up a task named in Parts 2–3 follows that policy without exception: analysis, design
documentation, and a concrete task/finding breakdown are in scope for AI assistance; committing
Rust, Haskell, or Java implementation code, touching a "do not modify" file, or opening a PR are
not, unless the governing policy for that specific repository says otherwise. Where a task above
would require writing normative standard prose (STD-012), that prose-writing itself is scoped
separately in `SOW-JERI-Standard-Modernization.md`, which carries its own completion constraints —
this document does not add to or relax them.

## Addendum 2026-11-29: first target, a native host for system isolation

Added by the ATOMICDER coordinator (session db3d4854), at the operator's request ("Yes you can update the Rusk/Haskell implementation plan."). Planning only; still no code.

**Why now.** The operator has distinguished process isolation from system isolation (RL-JGDMS-0268, RL-JGDMS-0269). Untrusted library code, including untrusted native libraries, can be confined under system isolation behind a trusted local wrapper: calls go through the relay to a proxy module, and results come back as data. Java permissions cannot confine native code once it is loaded, so for native libraries this is the only real confinement. The host on the module need not be a JVM. A small Rust host that speaks ATOMIC DER and JERI directly removes the JVM from the module's attack surface, and its memory-safe decoder is the only part of the host the platform controls.

**What the host needs, by layer:**

| Layer | Needed by the host | State on 2026-11-29 |
|---|---|---|
| ATOMIC DER codec | Yes: every argument and result | STD-006 1.0 freeze edit pass under review (branch std006-edit-pass-2026-11-29) |
| JERI server side | Yes: receive calls through the relay | STD-012 is a skeleton; G9 not met. This is the blocker. |
| DETERMINISTIC CEL | No (needed later for lookup filters) | STD-011 near freeze (Chisel) |

**Host constraints** (design input, not ruled):
- no SVID or key on the module (RL-JGDMS-0113);
- the relay sends fixed launcher instructions only (RL-JGDMS-0262);
- no network beyond the relay channel; a read-only file system; a syscall filter; memory and CPU limits;
- no pointers or shared memory cross the boundary: buffers, handles and callbacks become values or remote references;
- calls are batched, because a round trip per call can cancel a native library's speed.

**Revised order for the Rust track:**
1. Finish the STD-006 1.0 freeze.
2. Write STD-012 to G9.
3. Rust ATOMIC DER codec, with the Tier A admission hook built in from day one (`investigation-readahead-filter-rust-haskell-portability.md` Question 6), tested against byte vectors produced by the Java codec.
4. A minimal Rust JERI server and the native-library host for system isolation.
5. A wrapper generator from a Java interface for the client side, reusing JERI's proxy generation; AtomicSerial carries version compatibility.
6. Rust CEL evaluator, for lookup.

The Haskell track is unchanged by this addendum.

## Addendum 2026-11-29 (2): static analysis (SCAP) for native artefacts

Added by the ATOMICDER coordinator (session db3d4854) from a discussion with the operator. Design input, not ruled; planning only, no code. The operator agreed to model artefacts as a fourth class ("Yes, I think it would be useful.").

**Artefact classes.** Each class is identified by digest and gets a verdict before it is placed.

| Class | Example | What the verdict rests on |
|---|---|---|
| 1. Jar | Java proxy codebase | Bytecode analysis (BAE), as today |
| 2. Source tree | Rust crate, Haskell package | Analysis of the source, then compiled inside the isolation |
| 3. Binary | Prebuilt native library | Bitcode if supplied; otherwise attestation only |
| 4. Model | Weights returned by a training service | Structural validation of a data-only format; a format that can run code on load is treated as code |

**Three tiers for native code, strongest first:**
1. **Source compiled inside the isolated environment.** Every source-level fact is available: Rust `unsafe` and FFI use, and Haskell's Safe-Haskell status. The binary that runs is the one compiled from the analysed source, so no reproducible-build attestation is needed. Build-time code (`build.rs`, procedural macros, Template Haskell) runs inside the isolation. The compiler is attack surface, so untrusted source is compiled under system isolation.
2. **LLVM bitcode.** Analysable, but source-level facts are lost.
3. **An attested binary.** The weakest; it is placed under system isolation.

**Supported build environments.** We publish and sign a small set of build images. Each pins a toolchain (rustc or GHC), the analysis tools, and an offline dependency mirror. A submission names its environment, and the build has no network access.
- Only a few toolchain digests exist, so caches get hits and the compiler versions to watch are few. A compiler advisory condemns the environment and every verdict built in it.
- Third parties can run the same image to test their code before offering it, the native equivalent of the @AtomicSerial tooling.
- Each environment has a support window. After it is retired, verdicts from it expire under the normal verdict lifetime, because nothing re-tests in it.
- The owning party's administrators choose what goes into each mirror.

**Dependencies.** Each dependency is its own artefact with its own verdict, reused across submissions.
- A tree's verdict requires every dependency in its locked tree to be COMPLIANT. A dependency without a verdict leaves the whole tree unverified. CL-ATOMICDER-0013 is the Java form of this gap (manifest Class-Path jars).
- Pinning: Cargo.lock checksums. For Haskell, the cabal freeze file and the Hackage metadata revision, because a revision can change dependency bounds without changing the tarball digest.
- The verdict key is (source digest, toolchain digest, feature set or cabal flags, target).
- Placement follows the worst dependency. Most crates and packages are third party, so an unverdicted one decides the tree's placement.
- `-sys` crates and Haskell FFI bindings link C, which source analysis cannot see into. That part of the tree falls back to tier 2 or 3, or goes to system isolation.
- The RustSec advisory database and the Haskell security advisories feed condemnation: an advisory against a digest condemns every tree that contains it.

**Build cost.** rustc and GHC are both slow with optimisation on; neither has been measured on our code. Most of the time goes on dependencies, so compiled artefacts are cached under the full verdict key, per uid. A cache is shared only within a trust domain, as with CDS. A build that runs past its time limit is refused and reported as a DOS condemnation reason, which covers macro and Template Haskell bombs.

**Models.** Training and heavy inference run as services behind proxies, in any language; no code reaches the client. Long jobs map onto leases and remote events. Bulk data and weights move as streamed artefacts identified by digest; the DER message carries only the digest and metadata, which keeps the decoder limits (maxScalarBytes, still open) tight. A client that loads returned weights for local inference, for example a Rust edge peer, treats them as class 4. Data-only formats such as safetensors are accepted after structural validation. A format that runs code on load, such as pickle, is code, and gets a verdict and placement like a jar.

**GPU code: SPIR-V as a candidate tier (added 2026-12-02, operator: "Yes, please do.").** Not ruled.
- SPIR-V is not canonical. Result ids are arbitrary, the order of functions and decorations is free within the specification's rules, debug information is optional, and compilers differ. That does not matter for SCAP, because a verdict is keyed by the digest of the exact bytes. Canonical form is needed for data that is compared and signed (ATOMIC DER), not for code that is admitted.
- It is a validatable IR: `spirv-val` checks structure, and the logical addressing model of Vulkan shaders has no arbitrary pointers. It could be the GPU counterpart of tier 2 (LLVM bitcode), and it would let custom model layers arrive as validated kernels instead of native code.
- Accept only the logical-addressing Shader form. The OpenCL Kernel capability allows physical pointers and is refused.
- Objections, strongest first:
  1. The GPU driver compiles SPIR-V to machine code. Driver compilers are large, closed and have a history of exploitable bugs, and validating the SPIR-V does not validate the driver's output.
  2. GPU isolation is weak: memory and caches are shared, preemption is limited, and side channels are known. Under system isolation, each isolated tenant gets its own GPU.
  3. GPU floating point is not deterministic across vendors. A signed result binds the GPU model and driver digest as well as the code, or the scoring uses integer arithmetic.
- Use it in the private benchmark case (data holder runs the service): open-weight models arrive as class 4 data and run on the service's own inference code. Custom layers arrive as SPIR-V under this tier. Closed models still need a neutral attested host, because the holder would otherwise see the weights.
- **Preferred route: a CEL evaluator written in SPIR-V (added 2026-12-02, operator: "Yes please.").** Not ruled.
  - The operator asked: "Could we write a CEL engine in SPIR-V?". Answer: yes. Instead of admitting foreign SPIR-V, we write one SPIR-V module, a DETERMINISTIC CEL evaluator, give it a verdict once, and send all foreign logic to it as CEL data. The driver then compiles only our fixed module; an attacker controls only the inputs.
  - It fits the GPU: one expression is evaluated over many records, so threads interpret the same tree in lockstep and diverge only at data-dependent `&&`, `||` and `? :`.
  - Start with a narrow GPU profile: integer, boolean and fixed-width-vector expressions, plus the STD-011 1.1 candidate vector functions (int8 dot product, integer cosine, Hamming, Jaccard). No strings, maps or variable-length values at first. Scratch memory per thread is sized in advance from the CEL ceilings, because a GPU has no allocation.
  - Objections, strongest first:
    1. It is a fourth evaluator, after Java, Rust and Haskell, and it must agree with them bit for bit. The guard is the shared conformance suite plus differential tests, and any expression not proven equal is refused.
    2. Variable-length types (strings, lists, maps, big integers, fractions) are hard without allocation. That is why the first profile excludes them.
    3. It pays only for bulk work, because transfer cost dominates a single predicate: map-reduce filtering, vector search, benchmark scoring at the data holder.
    4. The GPU isolation objections above still hold: one GPU per isolated tenant, and results released on the relay's tick (RL-JGDMS-0240), because run time can depend on the data.
- **Recommendation, preliminary and pending board review: placement between GPU and CPU (added 2026-12-02).** The operator: "Yes, please as a recommendation. All is preliminary, pending board review."
  - The same DETERMINISTIC CEL expression gives bit-identical results on the CPU and GPU evaluators, so the host may place it on either.
  - The host decides placement, never the requester. Results are released on the relay's tick (RL-JGDMS-0240) whichever evaluator ran, because the GPU's speed would otherwise reveal load or data size.
  - The CPU evaluators (Java, Rust, Haskell) are the authority. A sample of GPU results is re-checked on the CPU. A mismatch condemns the GPU evaluator's digest, as with any other verdict.
  - The GPU profile is a strict subset. An expression that uses anything outside it runs wholly on the CPU, never split.
  - The same SPIR-V module can run on a CPU through a software Vulkan implementation (Mesa lavapipe, SwiftShader). Use that only to test the GPU evaluator against the CPU reference, not in production, because it is a large dependency.
  - Timing between GPU and CPU (operator asked whether an attacker could tell them apart; "yes" to these rules, 2026-12-02). An attacker can tell them apart. That leaks nothing only if placement depends on nothing secret:
    - Placement is a function of public inputs only: the expression and its declared limits. Never load or data, because load-based placement reveals other tenants and data-based placement reveals the size of data the caller may not see.
    - Release time is also a function of public inputs. The relay pads each result to the worst-case time for its expression class and declared limits, so the number of ticks reveals nothing (RL-JGDMS-0240).
    - When the GPU is busy, the job waits for its slot. It is never moved to the CPU.
    - The cost is latency and idle capacity, the same trade as the fixed reservations per organisation and the fan rule (RL-JGDMS-0230).
- Everything in this addendum from 2026-12-02 is preliminary and pending board review.
