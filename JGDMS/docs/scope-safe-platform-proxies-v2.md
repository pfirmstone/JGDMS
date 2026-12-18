# Investigation Scope (v2): Can JGDMS Platform Services Run Fully `DYNAMIC`?

**Supersedes:** `scope-safe-platform-proxies.md` (v1).
**Pinned to:** JGDMS trunk `9eafc69f3` ("Merge: B3 board fixes — slice reuse, fail-closed default, counter placement"), in sync with `origin/trunk`.
**Status of v1:** its core hypothesis was sound but *already settled in design* — see §1. v2 rescopes to the genuinely open question.

> **Why v2 exists.** v1 proposed re-expressing platform proxies as "CEL matching + a fixed capability set," framed as an open feasibility question. Verification against the pinned tree found that (a) the underlying direction is already converged design in `JGDMS-STD-009`, (b) a companion SOW set already carries it to task-level detail for the smart-proxy tenant, and (c) v1's premise about CEL — initially suspected of being overstated — is in fact **accurate**, because B3 landed. v1 as written would have re-derived converged work and risked contradicting it.

---

## 0. BLOCKING PRECONDITION — Peter owes an authority pass

`JGDMS-STD-009`'s editorial note (revision dated 2026-07-17) states that its overlap with the smart-proxy SOW set is **flagged but unreconciled**, and says verbatim that it *"does not itself resolve which document is authoritative where they diverge — that needs Peter's own pass."*

**Do not dispatch this investigation until that pass is done**, or the agent will produce findings that collide with one document or the other. If the pass is not yet done, the first deliverable should instead be a *divergence map* (§6, Q0) — cheaper, and it is exactly the input the authority pass needs.

---

## 1. Already settled — DO NOT re-derive

The following are established design at the pinned commit. Treat them as **premises**, not open questions. Investigate only whether they are *sufficient* for the platform services.

| Established | Where | Status |
|---|---|---|
| `@JiniService(proxy = ProxyType.DYNAMIC / SMART)` — DYNAMIC = generated constrainable dynamic proxy, invoked remotely, **no downloaded behaviour** | STD-009 §3–§7 | design-converged 2026-07-03, **NOT ratified, NOT built** |
| General principle: *"never run downloaded code in your own process"* | STD-009 §8.6 | converged; independently re-derived by a second thread 2026-07-17 |
| DYNAMIC listener model **validated against real implementations** — `LookupCacheImpl.LookupListener`, `PolicyUpdateListener`, Reggie/Mercury registration + delivery paths; confirmed constrainable `java.lang.reflect.Proxy`, no codebase, `@AtomicSerial` wire | STD-009 §5/§7/§9.3 | structural claims CONFIRMED; identity claim was CORRECTED — read the correction |
| Interface stripping; "boomerang" full-interface relay via DER `MarshalledInstance` | STD-009 §6.4 | converged; §6.4's "no live consumer" caveat flagged **likely stale** |
| CEL filter is a `FUNCTION`, explicitly **not** a smart proxy | STD-009 §8, glossary | converged |
| Sidecar isolation for downloaded code (per-SPIFFE-principal routing, client/subprocess unmarshalling split, DGC lifecycle, CPU-affinity requirement) | `SOW-Unix-Domain-Socket-JERI-Transport.md` §12; `SOW-SubProcessDynamicPolicy.md` | task-level design |
| Filter-sidecar cache-timing side channel: workers for mutually-untrusting clients MUST run on separate physical cores sharing no L1/L2 | STD-009 §8.4 note | **DECIDED** (was a real gap, not a scoping choice) |
| `ProxyTrust`, `ProxyTrustVerifier`, `ProxyTrustIterator`, `ProxyTrustILFactory` (`jgdms-platform`, `net.jini.security.proxytrust`) | verified: all 4 carry `@Deprecated` | retirement already under way — **do not design around as a live constraint** |

**Consequence:** the sidecar model is *not* a "heavier hammer to avoid reaching for" (v1's non-goal) — it already exists in design as the fallback for the smart-proxy tenant. The question is whether platform services need it at all.

---

## 2. The actual open question

STD-009 offers two routes for a client-side smart proxy: make it **DYNAMIC** (no downloaded code), or **isolate it in a sidecar**. For arbitrary third-party services, the sidecar is the general answer.

> **Investigate:** can the client proxies of JGDMS's own platform services — at minimum Reggie and Outrigger, plus Mahalo and Norm per §3.2 — be expressed **fully as `ProxyType.DYNAMIC`**, such that the sidecar is unnecessary *for platform services*, and a deployment using only platform services needs no downloaded-code execution path at all?

Where a service cannot be fully DYNAMIC, the deliverable must say **which operation**, **why it resists**, and **how central it is** — and whether it forces the sidecar or admits a fixed platform capability instead.

---

## 3. Scope corrections from v1

1. **Discovery bootstrap is in scope, and is the highest-leverage target.** The first proxy a client ever deserializes is the `ServiceRegistrar` obtained via multicast/unicast discovery (`net.jini.discovery`) — before any lookup can occur. If that proxy is downloaded code, the client needs a downloaded-code path to bootstrap *at all*. v1 omitted this entirely.
2. **Mahalo and Norm are in scope.** v1's proposed "host-provided capabilities" include transaction join/prepare/commit/abort and lease renewal. In Jini those *are* other services' proxies: `TransactionManager` = Mahalo, lease renewal service = Norm. Verified: `mahalo-dl`, `norm-dl`, `mercury-dl`, `fiddler-dl` all exist at the pinned commit. A capability cannot be "host-provided" if it is backed by another downloaded proxy. Mercury (event mailbox) and Fiddler (discovery service) are secondary but should be classified.
3. **Trust verification is in scope but re-aimed.** The `ProxyTrust*` bootstrap is deprecated (§1). However, the per-service `ProxyVerifier` in `reggie-dl` and `outrigger-dl` is **not** deprecated (verified) — these are `TrustVerifier` implementations. Determine their fate under a DYNAMIC model. Apply the board guidance's **pre-deletion audit** reflex (`JGDMS-Board-Reviewer-Guidance.md` §2.3): establish what the retiring layer does *beyond* its headline job before assuming clean removal — no half-retirement.
4. **Template matching is not a CEL question.** Post-EntryRep-v2, Jini template matching is **canonical DER slice byte-equality**, not predicate evaluation — pure data comparison requiring no expression language. v1's Q3 also worried about matching that "depends on custom `equals()`"; Jini matching is serialized-field equality by specification and never called `equals()`. CEL earns its place only for *client-supplied predicates that vary per call* (the Outrigger filter, now built). **Do not propose CEL as the substrate for proxy behaviour.** A proxy for a known service is a fixed shape; pushing its behaviour into an expression language requires sequencing and state, which reinvents bytecode and forfeits the Turing-incompleteness guarantee that motivates the whole exercise.

---

## 4. Verified starting facts (seeded — do not re-establish)

All verified at pinned commit `9eafc69f3`. Each carries its source so a wrong entry dies on inspection.

- **CEL predicate pushdown is LIVE, end to end.** B1 (admission) and B3 (evaluation) are both merged. Source: `FilterEval.java` exists in `outrigger-service`; the `OutriggerServerImpl.java` chokepoint comment states filters thread into the same query machinery as the unfiltered sibling and are evaluated confused-deputy-safely at the confirm window (INV-1/INV-2) and per-watcher fan-out `process()` after the txn entitlement gate; `FilterAdmission.evaluationNotWired` survives *only* as a dead-safe helper with its metric pinned permanently at 0. **v1's premise holds — it is not aspirational.**
- **Admission DoS ceiling:** `FilterAdmission.MAX_TEMPLATES = 256`; breach raises `FilterRejectedException(TEMPLATE_COUNT_EXCEEDED)` and is counted. Source: `FilterAdmission.java:177`.
- **Per-eval budget exists:** `EntryProjection.MAX_PROJECTION_DECODE_BYTES` (64 KiB), fail-closed on breach. Source: `FilterEval.java` §4.3 references. *Whether this fully discharges the parked "per-eval cost ceiling + lock-hold DoS" decision is NOT established — treat as open.*
- **Constrainable twins are pervasive** — 6 in `outrigger-dl` (`ConstrainableAdminProxy`, `ConstrainableIteratorProxy`, `ConstrainableJavaSpaceAdmin`, `ConstrainableOutriggerAvailabilityEvent`, `ConstrainableParticipantProxy`, `ConstrainableSpaceProxy2`); 7 in `reggie-dl` (`ConstrainableAdminProxy`, `ConstrainableEventLease`, `ConstrainableRegistrarEvent`, `ConstrainableRegistrarLeaseMap`, `ConstrainableRegistrarProxy`, `ConstrainableRegistration`, `ConstrainableServiceLease`). Population = `*.java` under each module's `src/main`, counted from the file listing at the pinned commit. This is *evidence for feasibility*: constraint handling is already close to declarative (a method-to-constraints mapping). Confirm whether it is fully data-shaped or carries per-service logic.

### Two confirmed "other-bucket" hits — start here, do not rediscover

- **`MatchSetProxy` runs a client-side cursor.** `reps = space.nextBatch(uuid, lastRepReturned.id())` (source: `MatchSetProxy.java:86`), holding batch and last-returned state across calls. This is stateful iteration — not matching, not plain RPC, not lease/txn bookkeeping. **v1's proposed capability surface (`invoke`/`subscribe`/`lease`/`transaction`) has no cursor/stream primitive.** Either add one, or show the iteration reduces to repeated `invoke`.
- **`reggie-dl/ClassMapper` does client-side reflection behind a custom-eviction cache.** `cls.getFields()`, `Arrays.sort(fields, comparator)`, `cls.getSuperclass()` (source: `ClassMapper.java:215–223`, `:78`, `:165`), memoised in a *"WeakMap from Class to SoftReference(sorted Field[])"* (source: `ClassMapper.java:43`). This is **literally v1's own hypothesised leftover** ("local caching with custom eviction policy") — present today. Note it reflects over the *client's own local* Entry classes, not downloaded ones, and the DER migration may already have absorbed the canonical field-ordering role (`EntrySchemaGenerator`, `jgdms-der`). Determine whether it survives as platform code or is now redundant.

---

## 5. Capability surface — re-sketch, don't invent

v1's four capabilities (`invoke`, `subscribe`, `lease`, `transaction`) are a starting point but demonstrably incomplete. At minimum add and justify:

- **cursor / stream** — forced by `MatchSetProxy` (§4)
- **codec** — Entry-to-EntryRep marshalling, field ordering, schema resolution (currently `ClassMapper` + DER)
- **constraint negotiation** — `RemoteMethodControl.setConstraints` returns a *new proxy*; a method-to-constraints map is the likely data shape
- **discovery** — obtaining the first registrar proxy with no downloaded-code path

Cross-check every proposed capability against JERI's existing layered invocation/transport architecture, and against STD-009's DYNAMIC model — the capability set should be expressible *within* it, not as a parallel mechanism.

---

## 6. Questions

- **Q0 (do this first if §0's authority pass is outstanding).** Produce a divergence map between `JGDMS-STD-009` and the smart-proxy SOW set: where they agree, where they diverge, and what each would imply for platform proxies. Recommend; do not decide.
- **Q1.** Inventory the Reggie client proxy's operations (registration, template lookup, attribute matching, event registration/notification, lease renewal/cancellation, administration). Classify each as: DYNAMIC-expressible / fixed platform capability / lease-or-transaction protocol state / **other**. The "other" bucket is the finding.
- **Q2.** Same for Outrigger (write/read/take/notify, `contents`/`MatchSet` iteration, transaction participation, admin). The `MatchSetProxy` hit (§4) belongs here.
- **Q3.** Same, in less depth, for Mahalo and Norm — §3.2 makes them load-bearing for the capability set. Classify Mercury and Fiddler.
- **Q4.** Discovery bootstrap (§3.1): can the registrar proxy be obtained and used with no downloaded-code path?
- **Q5.** Trust verification under a DYNAMIC model (§3.3), including the pre-deletion audit of the deprecated `ProxyTrust*` layer and the fate of the non-deprecated per-service `ProxyVerifier`s.
- **Q6.** What is genuinely left over — anything algorithmic resisting all three buckets. Start from §4's two confirmed hits.
- **Q7. Recommendation.** State plainly whether platform services can be fully DYNAMIC; if not, exactly which operations resist and how central they are.

---

## 7. Deliverable and claim discipline

Written analysis and recommendation. **No implementation.**

- **State the precondition set inline with the headline claim.** "Platform proxies can be code-free" is meaningless without its conditions (no third-party smart proxies in the deployment; Entry classes locally resolvable; discovery path DYNAMIC; ...). A conclusion whose condition can be dropped in summary will be — and it will then read as "SecurityManager eliminated," which this investigation cannot establish.
- **Every figure carries population + source + scoring rule inline**, so a false claim dies at composition time rather than propagating.
- **Distinguish verified (traced to code at the pinned commit) from inferred.** Cite `file:line`. Line numbers drift — re-verify against the pinned commit rather than trusting any prior document's citations, including this one's.
- **Do not treat design documents as built.** STD-009 is `0.1-DRAFT`, normative *in intent*, **not ratified and not implemented**. Its §6.4 "no live consumer" caveat is already flagged as likely stale. Say which parts you checked against code.

---

## 8. Non-goals

- Do not solve this for arbitrary third-party Jini services — that is what the sidecar model is for, and it already exists in design.
- Do not implement.
- Do not resolve the STD-009 vs. SOW authority divergence (§0) — map it and hand it to Peter.
- Do not propose CEL as the substrate for proxy behaviour (§3.4).

---

## 9. Bounding corpus — read in this order

This is **the corpus**; do not graze beyond it without saying so. Paths are relative to the reactor root `JGDMS/` at pinned commit `9eafc69f3`.

1. `docs/JGDMS-STD-009-Service-RemoteFunction-Annotation-Model-v0.1-DRAFT.md` — **the primary premise document.** Read the editorial notes first; they carry the stale / corrected / decided flags.
2. `docs/SOW-Smart-Proxy-Isolation-Architecture-Overview.md` — index to the smart-proxy SOW set.
3. `docs/SOW-Unix-Domain-Socket-JERI-Transport.md` (§12 especially) and `docs/SOW-SubProcessDynamicPolicy.md`.
4. `docs/SOW-service-proxy-annotation-processor.md` — implementation companion to STD-009.
5. `docs/JGDMS-STD-006-Appendix-EntryRep-v2-DRAFT.md` — entry wire format and slice byte-matching (why §3.4 holds).
6. `docs/JGDMS-STD-006-DER-WireFormat-v0.13-DRAFT.md` — the current DER wire-format draft. Superseded drafts v0.2–v0.12 were retired 2026-07-25 (recoverable from git history); cite the version explicitly regardless, as the STD-006 family also includes appendices and an implementation-tasks companion.
7. `docs/JGDMS-STD-011-CEL-Filter-Expression-Format-v0.1-DRAFT.md` and `docs/JGDMS-STD-011-Appendix-B-DER-Wire-Encoding-v0.1-DRAFT.md` — CEL scope limits, to understand what CEL is *for* (§3.4).
8. `docs/DESIGN-Outrigger-CEL-Filter-B1.md` — the built filter design, incl. §4.2 admission ceiling and decode-once seam.
9. `docs/JGDMS-Board-Reviewer-Guidance.md` — Part I (G1–G13) and §2.3 (pre-deletion audit). Apply throughout.
10. Source: `services/reggie/reggie-dl/`, `services/outrigger/outrigger-dl/`, `services/{mahalo,norm,mercury,fiddler}/*-dl/`, `jgdms-platform/src/main/java/net/jini/security/proxytrust/`, and `net.jini.discovery`.

**External reference:** Michael Warres, *"Class Loading Issues in Java RMI and Jini Network Technology"* (SMLI TR-2006-149), §6.2–6.3 on separating the functions class loaders conflate.

**Prior art in-project:** AtomicSerial schema-transmitted-with-bytes fail-closed deserialization; the class-per-proxy dedicated-ClassLoader trust isolation model; DirtyChai's least-privilege / minimal-TCB philosophy.
