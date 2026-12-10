# Draft: changes to the CEL cost model (STD-011 §10)

Status: **proposal, nothing applied.** 2026-12-11. Author: Claude (claude-sonnet-5-5). Not yet reviewed.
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
| 1 | Require a linear-time search for `contains`, and charge for that? | Yes |
| 2 | Charge comparisons using the field types in the schema? | No. Document `+ 0` instead |
| 3 | Charge less for searching a list field? | Not yet. Outrigger cannot read list fields |

## 1. Linear-time `contains`

### Why it costs so much now

§10.2 charges `1 + S × len(needle)`, where `S` is 65,536. That is an honest bound today: both
evaluators call Java's `String.contains` (`Evaluator.callContains`, `CompiledNodes.Contains`), and
§6.6 chose the charge so that the bound holds "even for a naive quadratic search".

So the charge cannot be lowered on its own. The search has to change first.

### Proposed text

§6.6, replacing the sentence about a naive quadratic search:

> An implementation MUST evaluate `s.contains(sub)` with at most `2 × (len(s) + len(sub))`
> element comparisons in the worst case. (Knuth–Morris–Pratt meets this.)

§10.2, replacing the `contains` row:

> | `contains` (literal needle, §6.6) | 1 + 2 × (S + len(needle literal)) |

### Effect

"Now" was run. "Proposed" is arithmetic from the formula above.

| Rule | Now | Proposed |
|---|---|---|
| one `contains`, 16-byte string | 1,048,579, rejected | 131,107, accepted |
| one, 1,000 bytes | 65,536,003, rejected | 133,075, accepted |
| one, 65,536 bytes | 4,294,967,299, rejected | 262,147, accepted |
| seven, 16 bytes each | 7,340,059, rejected | 917,755, accepted |
| eight, 16 bytes each | 8,388,639, rejected | 1,048,863, rejected |

A single `contains` could then never exceed the limit. Seven with short search strings fit in one rule.

### What has to change

- **STD-011:** §3.2 (the argument about `contains`), §6.6, the §10.2 row, the §10.4 bound formula,
  and the §10.6 rationale. `contains` would no longer reach 2^32, so an overflow test vector has to
  use `in` over a list field, which still does.
- **Code:** `CostModel.callCost`, `Evaluator.callContains`, `CompiledNodes.Contains`, and one shared
  linear search. The needle is a literal, so its table can be built once per compiled expression.
- **Tests:** `CostModelTest` and `CelVerifierCostGateTest` build over-cost expressions from one
  `contains`. `CelCostCheckTest` and `EntryFilterRoundTripTest` expect "at most 15 bytes".
- **`CelCostCheck`:** its message for a single over-long `contains` becomes unreachable.
- **New tests:** the search against `String.contains` (empty needle, repeated prefixes, surrogate
  pairs), and a count of comparisons showing the bound holds on the worst case.

Evaluation results do not change, only cost. Upgrade servers before clients: otherwise a new client
accepts rules that an old server rejects.

## 2. Field types from the schema: not recommended

The idea was to charge 1 for a comparison the schema shows to be between numbers.

It is not safe. A candidate's field types come from the candidate's own schema, written by whoever
wrote the entry (`EntryProjection` decodes each field by the candidate's declared type). A candidate
whose schema differs from the template's is still evaluated (`FilterSet.applicableTo`). So a field
the template declares as `int` can hold a string, and a comparison charged 1 would scan up to 64 KB.

### What works today

Adding zero tells the cost model that a value is a number, and the evaluator enforces it:

| Field type | Write |
|---|---|
| integer | `lo + 0 < hi + 0` |
| floating point | `lo + 0.0 < hi + 0.0` |

- Sixteen integer comparisons cost 1,048,639 as plain comparisons (rejected) and 127 with `+ 0`.
- If a writer stored strings instead, evaluation returns `TYPE_MISMATCH` and nothing is scanned.
- One difference: `a == b` is true when both are null, but `a + 0 == b + 0` excludes the entry.

Optional follow-up: have `CelCostCheck` suggest this in its message.

## 3. List fields

Outrigger reads only scalar fields and nested objects. A list or array field fails closed
(`EntryProjection.toScalarCelValue`, `EntryRepV2Codec.decodeScalarSliceValueClassFree`). So a filter
that reads a list field would exclude every entry, whatever its cost. I read this in the code and did
not run it. It deserves its own decision: reject such a rule up front, or support list fields.

If list fields are supported, the cost can come down at the same time. Outrigger already limits the
fields it decodes to 64 KB per entry, so one search of a list can never do more than about
`K + S` work, against the `K × (1 + S)` charged now. That is only sound if §10.3 makes the 64 KB
limit a requirement on every evaluator, not just Outrigger's.

## What was and was not checked

- Run against unmodified code: today's costs, and both `+ 0` forms including the string case.
- Arithmetic only: every proposed cost.
- Not done: the linear search is not written, nothing is benchmarked, and no one has reviewed this.
