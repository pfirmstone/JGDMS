<!-- CLAIM-HEADER (edit in place; body is append-only)
GOVERNING STATE: E:\Claude\claim_register\rulings\JGDMS\INDEX.md  (RL-JGDMS-0325, RL-JGDMS-0326); E:\Claude\claim_register\rulings\DIRTYCHAI\INDEX.md  (RL-DIRTYCHAI-0024 to RL-DIRTYCHAI-0028); E:\Claude\claim_register\hypotheses\UPMERGE\INDEX.md  (CL-UPMERGE-0001 to CL-UPMERGE-0006)
LATEST ADDENDUM: none
SUPERSEDED BY: none
FASTEST-AGEING SECTION: "CURRENT STATE" - unpushed commits in JGDMS and DirtyChai, and a scheduled DirtyChai review on 2026-12-11 at 15:05
BOUNDED BY: C:\Users\peter\Documents\GitHub\JGDMS\JGDMS\docs\DESIGN-Outrigger-CEL-Filter-B3.md; C:\Users\peter\Documents\GitHub\JGDMS\JGDMS\docs\JGDMS-STD-011-CEL-Filter-Expression-Format-v0.1-DRAFT.md; C:\Users\peter\Documents\JGDMS-reviews\2026-12-11-array-fields\REVIEW.md; C:\Users\peter\Documents\GitHub\DirtyChai\CLAUDE.md
-->

# Handover: filter outside the entry lock (next task), array search committed, 2026-12-11

Author: Claude (claude-sonnet-5-5), session "Authorization changes in upstream merge".
It supersedes `HANDOVER-cel-cost-and-native-memory-2026-12-10.md` (same folder) for current state.

## CURRENT STATE

AS-OF: 2026-12-11 09:36

TRIGGERS:
BEFORE building the lock change: read the operator's design with `show RL-JGDMS-0325`.
BEFORE moving the filter outside the lock: keep a passing verdict as a condition of `grab`, even when the unlocked look said "not visible" (`EntryHolder.java`, anchor "B3 INSERTION POINT").
BEFORE running Maven for these modules: use the `-pl` list under "ARRAY SEARCH" below; leaving out `jgdms-platform` or `jgdms-cel-authoring` gives false failures from stale jars in `~/.m2`.
BEFORE advising a JGDMS push: DirtyChai must be pushed first (`C:\Users\peter\Documents\GitHub\DirtyChai`); JGDMS commit `b7c2ca1a9` describes its unpushed fix.
BEFORE writing or editing any file under DirtyChai `src/`: advise only (`C:\Users\peter\Documents\GitHub\DirtyChai\CLAUDE.md`).

NEXT TASK: run the CEL filter without holding the entry's lock. No file has been edited for it.
  Operator, 2026-12-11 (line breaks joined): "Why not: 1. Volatile copy to check the client can see the entry. 2. Run the filter 3. If it matches lock, check it's still available and take it?"
  Operator, 2026-12-11, to "Shall I move the filter outside the entry lock, the way you described?": "Yes, do it". Then: "Please continue in the next session".
  Booked as RL-JGDMS-0325.
Today `EntryHolder.confirmAvailability` holds `synchronized (handle)` across `FilterEval.matches`.
  Source: read of `EntryHolder.java`, anchor "B3 INSERTION POINT".
It is reached from `hasMatch`, `attemptCapture` (used by the watchers) and `ContinuingQuery.next`, all through `confirmAvailabilityWithTxn`.
  Source: grep of `outrigger-service/src/main` for those names.
`EntryHandle`'s state (`txnState`, `removePending`, `removed`) is not volatile.
  Source: read of `EntryHandle.java`.
Suggested design, not built: one volatile boolean on the handle meaning "any client may see this" (no transaction, not removed, not being removed), updated at the end of each method that changes those fields. When it is false, use a short locked `canPerform`.
  Why one flag and not three volatile reads: `TxnState.commit` removes a taken entry from inside `EntryHandle.commit`, before `txnState` is cleared, so separate reads can see a half-made change.
The unlocked look must not call `EntryHolder.isExpired`: it takes the handle lock and removes the entry. Read `rep.getExpiration()` instead; the field is volatile.
  Source: read of `isExpired`; `EntryRep.java`, anchor "volatile transient long	expires".
If the unlocked look says "not visible" but the locked check then says visible, the filter still has to run before `grab`, or a non-matching entry can be taken.
Conflict bookkeeping (`conflictSet`, `lockedEntrySet`, `provisionallyRemovedEntrySet`) stays under the lock.
Two rules from the design memo stay: never run a client's filter on an entry it cannot see (INV-1); never take an entry the filter did not pass (INV-2).
  Source: comment at "B3 INSERTION POINT".
Test idea: hold the handle's monitor in the test thread and call `attemptCapture` with a non-matching filter from another thread. Today it blocks; after the change it should return.
Comments in `EntryHolder`, `FilterEval` and `EntryProjection`, and the B3 memo, say evaluation happens inside the lock.

ARRAY SEARCH: committed as `8f69d51e0`, not pushed (RL-JGDMS-0326).
  Unpushed commits: `git log --oneline origin/trunk..HEAD` in JGDMS.
  Operator, 2026-12-11: "Lists could be stored in DER format, can we allow them to be supported for searches?"
Filters now search `boolean[]`, `short[]`, `int[]`, `long[]` and `String[]` of up to 4,096 elements. Other arrays, all collections, and a search for the wrong element type are rejected at admission.
  Operator approved the limit, 2026-12-11: "Yes, fix it", to "Shall I fix the array search, limiting arrays to 4,096 elements?"
Tests after the last source edit: tests run 624 (6 skipped), 1559, 1362, 82, 97, 180, 7, with 0 failures, for platform, der, cel, cel-authoring, lib-dl, outrigger-service, outrigger-cel-authoring.
  Command, run in `JGDMS/`: `mvn -o -B -fae test -pl jgdms-platform,jgdms-der,jgdms-cel,jgdms-cel-authoring,jgdms-lib-dl,services/outrigger/outrigger-service,services/outrigger/outrigger-cel-authoring`
Opus review, agent `ae89dd5985557b91e` (helper `a16e8398ba0607cea`): "commit after fixes". The fixes are made and have not been reviewed.
  Report: `C:\Users\peter\Documents\JGDMS-reviews\2026-12-11-array-fields\REVIEW.md` (outside the repository).
No Fable review has run. The operator's rule asks for one on code that decodes untrusted input, and that reviewer must be told it may fix.
  Source: `C:\Users\peter\.claude\CLAUDE.md`, "Security code gets a Fable review as well". The weekly Fable budget resets Friday 3 pm.
STD-011 section 4.2 has a new `array:E` row marked **[PROPOSED]**; the operator has not approved it.
For release notes: after an upgrade, stored filtered registrations that the new checks reject are dropped at recovery.
  Source: array review, finding 5.

Other open items in JGDMS:
The cost model draft is undecided: a linear-time `contains`, and a cheaper charge for searching arrays. Today a string searched for in an array can be at most 14 bytes.
  `docs/DRAFT-STD-011-cost-model-changes-2026-12-11.md`; review `docs/REVIEW-STD-011-cost-model-changes-2026-12-11.md`, agent `aeda2b1f234a8d922` (helper `a4aa696653db4e548`).
`List` and `Set` fields cannot be stored in an entry at all.
  Source: `docs/JGDMS-STD-006-Appendix-EntryRep-v2-DRAFT.md`, section A.4.2.
The three silent-fallback fixes are not started: CL-UPMERGE-0001, CL-UPMERGE-0002, CL-UPMERGE-0003.
  `docs/FIX-LIST-silent-fallbacks-2026-12-10.md`.

DirtyChai: `trunk` 5 commits ahead of `origin/trunk`, not pushed.
  Source: `git status -sb` at 2026-12-11 09:24.
A scheduled blind Fable review (task `dirtychai-fable-security-review`) runs 2026-12-11 15:05 and needs the app open.
  Its report will be `C:\Users\peter\Documents\DirtyChai-reviews\2026-12-11-target-layout\REVIEW.md`; not there at 09:24.
Other DirtyChai items are in the superseded handover.

Do not run a modified copy of the cost model or other limit checks: the auto mode classifier refused it on 2026-12-11.

Register: booked and published RL-JGDMS-0325, RL-JGDMS-0326, CL-UPMERGE-0005 and CL-UPMERGE-0006.
  Source: `sync` commit `55bd1f12` in `E:\Claude`, after the operator committed the clone ("I've committed the claim register, try updating again", 2026-12-11).
  `START.md` named by the handover protocol was not found at the top of `E:\Claude` or of `claim_register`.

What I did NOT check:
  The lock design comes from reading the code; none of it is built or run.
  I did not read the B3 memo for what else relies on evaluation inside the lock, or check whether any watcher already holds the handle lock when it calls `attemptCapture`.
  The array search has not been run through a live Outrigger server, or on Linux.

<!-- HISTORY-BELOW: kept as written -->

## How today went

CEL cost feedback: `CelCostCheck` now rejects an over-cost rule in `EntryFilter.compile` (`6da2e39a5`).
Outrigger ran a filter once per null template, up to 256 times per entry; fixed in `9c4852df4`.
Cost model changes were drafted, reviewed and revised (`0d8956f92`, `3c6e344b0`).
Array search was built, reviewed, fixed and committed (`8f69d51e0`).
