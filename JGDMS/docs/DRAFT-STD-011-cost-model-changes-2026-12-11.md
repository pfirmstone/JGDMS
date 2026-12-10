# Draft: changes to the CEL cost model (STD-011 §10)

Status: **proposal, nothing applied.** 2026-12-11. Author: Claude (claude-sonnet-5-5).
Revised the same day to answer an adversarial review
(`REVIEW-STD-011-cost-model-changes-2026-12-11.md`, claude-opus-5-5). The revision has not been reviewed.
Code references are to JGDMS `6da2e39a5`.

## The problem

Reasonable-looking rules exceed `maxExprCost` (1,000,000). Against `CelVerifier` today:

| Rule | What is accepted |
|---|---|
| `name.contains("…")` | a search string of at most 15 bytes |
| `lo < hi && …`, field against field | at most 15 comparisons, whatever the field types |
| `"…" in roles`, `roles` a list field | a string of at most 14 bytes |
| `owner in members`, both fields | nothing |

## Decisions wanted

| # | Question | Recommendation |
|---|---|---|
| 1 | Require a linear-time search for `contains`, and charge for that? | Yes, with the search and the new charge in one change |
| 2 | Charge comparisons using the field types in the schema? | No. Offer `+ 0` as an interim tip |
| 3 | Charge less for searching a list field? | No. Outrigger cannot read list fields, so reject such filters for now |

## 1. Linear-time `contains`

### Why it costs so much now

§10.2 charges `1 + S × len(needle)`, where `S` is 65,536. That is an honest bound today: both
evaluators call Java's `String.contains` (`Evaluator.callContains`, `CompiledNodes.Contains`), and
§6.6 chose the charge so that the bound holds "even for a naive quadratic search".

So the charge cannot be lowered on its own. The search has to change too.

### Proposed text

§6.6, replacing the sentence about a naive quadratic search:

> An implementation MUST evaluate `s.contains(sub)` in at most `2 × (n + m)` steps, where `n` and
> `m` are the UTF-8 octet lengths of `s` and `sub`. A step does at most one comparison of two code
> units and a constant amount of other work. Preparing `sub` for the search counts towards the
> steps. Memory used beyond the two strings MUST be at most proportional to `m`, whatever the size
> of the alphabet. (Knuth–Morris–Pratt with a failure table meets this.)

The limit is on steps and memory because a limit on comparisons alone can be met by searches that
make none: a fully table-driven Knuth–Morris–Pratt would need about 7.9 GB of table for a
30,000-character search string.

§10.2, replacing the `contains` row:

> | `contains` (literal needle, §6.6) | 1 + 2 × (S + len(needle literal)) |

§3.2(iv), adding to the closed list of things evaluation allocates: one search table for each
`contains` evaluated, proportional to its literal.

### Effect

"Now" was run. "Proposed" is arithmetic from the formula above.

| Rule | Now | Proposed |
|---|---|---|
| one `contains`, 16-byte string | 1,048,579, rejected | 131,107, accepted |
| one, 1,000 bytes | 65,536,003, rejected | 133,075, accepted |
| one, 65,536 bytes | 4,294,967,299, rejected | 262,147, accepted |
| seven, 16 bytes each | 7,340,059, rejected | 917,755, accepted |
| eight, 16 bytes each | 8,388,639, rejected | 1,048,863, rejected |

A single `contains` could then never exceed the limit. Seven with short search strings fit in one
rule. With a linear search the worst time per entry stays about the same: 1.93 ms for those seven
(the reviewer's own search), against 1.58 ms for the worst rule accepted today.

### The search and the charge must ship together

If the cheaper charge arrives first, the rules it admits run on today's search. The reviewer
measured this against a 60,000-character field:

| Search string | Proposed cost | Time with today's search |
|---|---|---|
| 15 bytes | 131,105 | 1.58 ms |
| 1,000 bytes | 133,075 | 95.7 ms |
| 30,000 bytes | 191,075 | 1.87 s |

Two searches of the last size fit in one filter.

- Put the search and the cost change in one commit.
- Test **both** evaluators through a step counter, so that one left unconverted fails.
- Upgrade servers before clients, or a new client accepts rules an old server rejects.
- Rolling a server back drops registrations that only the new charge admits, because recovery
  verifies each stored filter again (`OutriggerServerImpl.rebuildFilterSet`).

### Where the search table lives

Outrigger has no compiled expression to keep it in: `FilterEval` evaluates the syntax tree with a
new `Evaluator` for every entry. Build the table on each evaluation. The charge already counts it.
Caching it can come later if measurement shows it matters.

### What has to change

- **STD-011:** §3.2 (the cost argument for `contains`, and the allocation list), §6.6, the §10.2 row,
  the §10.4 bound formula, the §10.6 rationale, and §13 item 2, which names `contains` as the probe
  for 2^32 overflow. Appendix B §B.13 item 6 does the same. Bump the standard and corpus versions
  (§13 item 5).
- **Code:** `CostModel.callCost`, `Evaluator.callContains`, `CompiledNodes.Contains`, one shared
  linear search, and both places `CelCostCheck` describes the `contains` charge.
- **Conformance vectors**, and their description in `CORPUS-FORMAT.md`:

  | Vector | What it tests | Under the proposal |
  |---|---|---|
  | `verify-accept.json:4` | a cost exactly at the limit is accepted | **still passes** at 148,062, testing nothing |
  | `verify-reject.json:26` | one over the limit is rejected | fails |
  | `verify-reject.json:15` | a cost near 2^32 is rejected | fails |

  Rebuild the first two from other terms, and the third from `in` over a list field, which still
  reaches 2^32.
- **Existing tests** that rely on today's charge: `CostModelTest`, `CelVerifierCostGateTest`,
  `CelVerifierCompositionTest.costGateFailure_neverReachesStaticTypeCheck`, `CelCostCheckTest`,
  `EntryFilterRoundTripTest`, `FilterByARuleTest.overExpensiveRuleRefusedAtRegistration`, and the
  self-check in the demo5 `Reader.java`.
- **New tests:** the search against `String.contains` (empty string, repeated prefixes, surrogate
  pairs, a search string longer than the field), and the step count on worst cases (`aa…ab` in
  `aaaa…`, Fibonacci strings), passing only at `2 × (n + m)` or less.

Results of evaluation do not change, only costs.

## 2. Field types from the schema: not recommended

The idea was to charge 1 for a comparison the schema shows to be between numbers. Two things are
wrong with it.

- **The standard computes cost from the expression alone** (§3.1 claim 3, §10.2), so that any two
  verifiers get the same number. A schema-based charge ends that.
- **It is not safe.** A candidate's field types come from the candidate's own schema, written by
  whoever wrote the entry. A candidate whose schema differs from the template's is still evaluated
  (`FilterSet.applicableTo`). So a field the template declares as `int` can hold a string, and a
  comparison charged 1 would scan up to 64 KB.

### Interim tip: add zero

Adding zero tells the cost model that a value is a number, and the evaluator enforces it:

| Field type | Write |
|---|---|
| integer | `lo + 0 < hi + 0` |
| floating point | `lo + 0.0 < hi + 0.0` |

Sixteen integer comparisons cost 1,048,639 as written (rejected) and 127 with `+ 0`. If a writer
stored strings instead, evaluation returns `TYPE_MISMATCH` without comparing them.

The tip needs these warnings:

- **Match the type.** `lo + 0 < hi + 0.0` on two integer fields excludes every entry. With an empty
  template nothing reports it; with a typed template the filter is rejected.
- **Nulls change.** `a == b` is true when both are null, but `a + 0 == b + 0` excludes the entry.
- **Do not use `double(x)` on integers** instead. It loses precision above 2^53, which nanosecond
  timestamps exceed.

Offer it in the `CelCostCheck` message and in informative text, not as a normative idiom: it works
around a limit of the cost model. Add a conformance vector showing that a string `+ 0` is a
`TYPE_MISMATCH`, so that no evaluator ever simplifies `x + 0` to `x`.

## 3. List fields

Outrigger cannot read them. The reviewer confirmed it by running filters:

- `"admin" in roles` is accepted at admission, and then matches no entry.
- Merely naming the field excludes every entry that has a value in it, even in
  `true || "admin" in roles` or `has(roles)`.
- The cause is that `DerObjectStreamCodec.expectedScalarTag` has no entry for array types.
- An `ArrayList` field cannot be stored in an entry at all.

Recommendation: at admission, reject a filter that reads an array field of a typed template, so the
client is told. (An empty template has no schema to check against.)

If list fields are supported later, their cost can come down then. Outrigger limits the fields it
decodes to 64 KB per entry, so one search of a list does at most about `K + S` work, against the
`K × (1 + S)` charged now. That is only sound if §10.3 makes the 64 KB limit a requirement on every
evaluator.

## Already fixed

The review also found that Outrigger evaluated a filter once for every empty template in a request,
up to 256 times per entry. Fixed in `9c4852df4`.

## What was and was not checked

- Run by the author against unmodified code: today's costs, and both `+ 0` forms including the
  string case.
- Run by the reviewer: all timings, the list-field behaviour, and the mixed-type `+ 0` case. Timings
  are from one machine with no benchmark harness, and the linear search timed was the reviewer's own.
- Arithmetic only: every proposed cost.
- Not done: the linear search is not written, and this revision has not been reviewed.
