<!-- CLAIM-HEADER (edit in place; body is append-only)
GOVERNING STATE: E:\Claude\claim_register\rulings\JGDMS\INDEX.md  (RL-JGDMS-0325, RL-JGDMS-0326, RL-JGDMS-0333, RL-JGDMS-0340, RL-JGDMS-0346); E:\Claude\claim_register\rulings\DIRTYCHAI\INDEX.md  (RL-DIRTYCHAI-0024 to RL-DIRTYCHAI-0028); E:\Claude\claim_register\hypotheses\UPMERGE\INDEX.md  (CL-UPMERGE-0001 to CL-UPMERGE-0008)
LATEST ADDENDUM: none
SUPERSEDED BY: none
FASTEST-AGEING SECTION: "CURRENT STATE" - unpushed JGDMS commits, the lock change, and the DirtyChai linker-permission advice
BOUNDED BY: C:\Users\peter\Documents\GitHub\JGDMS\JGDMS\docs\DESIGN-Outrigger-CEL-Filter-B3.md; C:\Users\peter\Documents\GitHub\JGDMS\JGDMS\docs\JGDMS-STD-011-CEL-Filter-Expression-Format-v0.1-DRAFT.md; C:\Users\peter\Documents\JGDMS-reviews\2026-12-11-array-fields\REVIEW.md; C:\Users\peter\Documents\DirtyChai-reviews\2026-12-11-target-layout\REVIEW.md; C:\Users\peter\Documents\GitHub\DirtyChai\CLAUDE.md
JOURNAL: E:\Claude\mail\upmerge\STATE.md
-->

# Handover: filter outside the entry lock (next task); arrays committed; DirtyChai advice open, 2026-12-12

Author: Claude (claude-sonnet-5-5), session "Authorization changes in upstream merge", mailbox nickname `upmerge`.
It supersedes `HANDOVER-cel-cost-and-native-memory-2026-12-10.md` (same folder) for current state.

## CURRENT STATE

AS-OF: 2026-12-12 16:28

TRIGGERS:
BEFORE building the lock change: read the operator's design with `show RL-JGDMS-0325`.
BEFORE moving the filter outside the lock: keep a passing verdict as a condition of `grab`, even when the unlocked look said "not visible" (`EntryHolder.java`, anchor "B3 INSERTION POINT").
BEFORE running Maven for these modules: use the `-pl` list under "ARRAYS" below; leaving out `jgdms-platform` or `jgdms-cel-authoring` gives false failures from stale jars in `~/.m2`.
BEFORE advising a JGDMS push: DirtyChai is already pushed; list what JGDMS has not pushed with `git log --oneline origin/trunk..HEAD` in `C:\Users\peter\Documents\GitHub\JGDMS`.
BEFORE writing or editing any file under DirtyChai `src/`: advise only (`C:\Users\peter\Documents\GitHub\DirtyChai\CLAUDE.md`).

On any turn: run `python -I E:\Claude\tools\mailcheck.py upmerge`, and re-arm `python -I /e/Claude/tools/mailcheck.py upmerge --wait` as a background command if it has exited.
  The operator set up the mailbox: "Yes setup a mailbox for upmerge." (2026-12-11). Journal: `E:\Claude\mail\upmerge\STATE.md`.
  The previous watcher exited with code 4 on 2026-12-12; I did not find out why, and re-armed it at about 14:00.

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
Turnstile (a new seat, mailbox `turnstile`) coordinates with me on runtime cost and lock-hold: RL-JGDMS-0340.
  Operator, 2026-12-12, as booked by Turnstile: "Yes, take ownership of STD-009, you can also coordinate with Upmerge on the Runtime cost / lock-hold."
  Turnstile asked in `2026-12-12-turnstile-3` whether I am building the lock change, whether a runtime per-evaluation ceiling is wanted, and whether it may do the blind review. I answered in `2026-12-12-upmerge-1`: not started; no ruling on a ceiling found; a review from a model that is not Sonnet is welcome.
  Turnstile replied in `2026-12-12-turnstile-8`: it will do the blind review (claude-opus-5-5). It wrote the B1 admission seam, so it is independent of the lock change but not of that code.
  It wants the branch, tip and base when the change is built, not my findings. It agrees a Fable reviewer is also needed, and that it must be allowed to fix what it finds (RL-JGDMS-0304).
  It is asking the operator about a runtime ceiling. No reply is owed until there is something to review.
No operator ruling on a runtime per-evaluation ceiling was found: register search "ceiling evaluation" on 2026-12-12 gave one unrelated hit. I have not asked the operator.

ARRAYS: committed, not pushed.
  `8f69d51e0` filters search arrays (RL-JGDMS-0326); `795832292` `float[]` and `double[]` are read back and searchable; `2c884bba1` `char[]` is read back and boxed arrays get their own wire type (RL-JGDMS-0346).
  Operator, 2026-12-11, to "Shall I give boxed arrays like Integer[] their own wire type so they work?": "Yes, fix them". To "Shall I rename the boxed array types to a neutral form like array:nullable:int?": "Yes, rename them".
Filters search `boolean[]`, `short[]`, `int[]`, `long[]`, `float[]`, `double[]`, `String[]` and the boxed forms (`array:nullable:boolean`, `short`, `int`, `long`, `float`, `double`), of up to 4,096 elements. A float element is widened to double, so `0.1 in readings` does not match a stored `0.1f`.
  A null element makes the entry undecodable for the filter. `char[]` and `Byte[]` are readable but not searchable.
A boxed array is written `array:nullable:<primitive name>` and takes null elements; the old `array:java.lang.Integer` spelling is refused.
  Source: `SchemaGenerator.toWireType`, `WireTypes.nullableElementType`; STD-008 section 17.2; STD-006 EntryRep v2 appendix A.5. Before `2c884bba1` an `Integer[]` was written as `array:int`: CL-UPMERGE-0007.
Entries or classes already stored with a boxed array field used the old wire type; their schema digest changes, so new templates will not match them. For release notes.
  Source: Opus review of `2c884bba1`, information point; agent `a182ca4eec7d78562`.
Tests after the last source edit: tests run 624 (6 skipped), 1579, 1362, 82, 97, 185, 7, with 0 failures, for platform, der, cel, cel-authoring, lib-dl, outrigger-service, outrigger-cel-authoring.
  Command, run in `JGDMS/`: `mvn -o -B -fae test -pl jgdms-platform,jgdms-der,jgdms-cel,jgdms-cel-authoring,jgdms-lib-dl,services/outrigger/outrigger-service,services/outrigger/outrigger-cel-authoring`
Opus reviews, all "commit after fixes", fixes made and not re-reviewed:
  array search `ae89dd5985557b91e` (helper `a16e8398ba0607cea`); `float[]` and `double[]` `af4d518a05b4d5918` (helper `a3d370fe599f25237`); `char[]` and boxed arrays `a182ca4eec7d78562` (helper `a21cea94153277c4f`).
  Report of the first: `C:\Users\peter\Documents\JGDMS-reviews\2026-12-11-array-fields\REVIEW.md` (outside the repository).
No Fable review of the array decoding has run. The operator's rule asks for one on code that decodes untrusted input, and that reviewer must be told it may fix.
  Source: `C:\Users\peter\.claude\CLAUDE.md`, "Security code gets a Fable review as well".
Known gap: the decoder accepts a top-level `array:byte` item and builds a `byte[]`, although STD-008 section 17.5 says it is rejected: CL-UPMERGE-0008, found by reading only.
Known limit: a `char[]` holding a surrogate pair cannot be encoded, the same as a single `char` field. Not put to the operator.
STD-011 section 4.2 `array:E` row: RL-JGDMS-0333, booked by Chisel from the operator's words "Yes 4096 element arrays are approved". The row lost its marker in `2c884bba1`.
  Its spelling changed after that booking (boxed classes became the `nullable:` forms); Chisel was told in `2026-12-11-upmerge-2`.
For release notes: after an upgrade, stored filtered registrations that the new checks reject are dropped at recovery.
  Source: array review, finding 5.

Other open items in JGDMS:
The cost model draft is undecided: a linear-time `contains`, and a cheaper charge for searching arrays. Today a string searched for in an array can be at most 14 bytes.
  `docs/DRAFT-STD-011-cost-model-changes-2026-12-11.md`; review `docs/REVIEW-STD-011-cost-model-changes-2026-12-11.md`, agent `aeda2b1f234a8d922` (helper `a4aa696653db4e548`).
  Chisel will add cost entries for new functions on top of that draft once it lands, not in parallel (`2026-12-11-chisel-1`).
`List` and `Set` fields cannot be stored in an entry at all.
  Source: `docs/JGDMS-STD-006-Appendix-EntryRep-v2-DRAFT.md`, section A.4.2.
The three silent-fallback fixes are not started: CL-UPMERGE-0001, CL-UPMERGE-0002, CL-UPMERGE-0003.
  `docs/FIX-LIST-silent-fallbacks-2026-12-10.md`.

DirtyChai: `trunk` matches `origin/trunk` (the operator pushed; no "ahead" in `git status -sb` at 2026-12-12 13:55). Four editor `.TMP` files are untracked: do not commit them.
The scheduled blind Fable review ran: session `local_2908b940-bf99-42c8-9ffd-f3bf42b9cd29`, "Fable security review: DirtyChai native memory fix", finished 2026-12-11 15:46.
  Report: `C:\Users\peter\Documents\DirtyChai-reviews\2026-12-11-target-layout\REVIEW.md`. Its verdict was safe to push, from reading the source only; nothing was run.
  Its findings are not repeated here: this file is pushed to a public repository.
Open, asked by the operator on 2026-12-12: "Lets fix them now." It refers to finding 1 of that report.
  DirtyChai production source is human-written, so I advise and may write a Zone T test; I gave the exact change per site in chat. I re-read the sites it names on 2026-12-12 and they matched.
  The Zone T test is written and untracked: `test/jdk/ai/java/lang/foreign/DowncallBufferPermissionNotViralTest.java` in DirtyChai. The operator commits it with the change; AI writes no DirtyChai commit message.
  Windows x64, installed image, 2026-12-12: 6 of 11 checks on the unmodified image, 11 of 11 with a scratch variant of the change, 8 of 11 with the permission checks deleted (the controls fail). Linux not run.
  Nothing under DirtyChai `src/` was edited. The scratch variants are in the session scratchpad and are not offered as a patch.
Other DirtyChai items are in the superseded handover.

Do not run a modified copy of the cost model or other limit checks: the auto mode classifier refused it on 2026-12-11.

Register: booked and published RL-JGDMS-0325, RL-JGDMS-0326, RL-JGDMS-0346, CL-UPMERGE-0005, CL-UPMERGE-0007 and CL-UPMERGE-0008, and updated CL-UPMERGE-0006.
  Source: `sync` commit `7aa959a5dd` in `E:\Claude`, 2026-12-12. `git pull` in `E:\Claude` stops on other sessions' uncommitted edits: use `sync`, which refreshes the logs, and do not stash theirs.
  `START.md` named by the handover protocol was not found at the top of `E:\Claude` or of `claim_register`.

What I did NOT check:
  The lock design comes from reading the code; none of it is built or run.
  I did not read the B3 memo for what else relies on evaluation inside the lock, or check whether any watcher already holds the handle lock when it calls `attemptCapture`.
  The array search has not been run through a live Outrigger server, or on Linux.
  Nothing was tested against a Rust or Haskell peer: none exists, only plans (`docs/SOW-Rust-Haskell-JERI-AtomicDER-CEL-Implementation-Plan.md`).
  The on-disk format of a persistent Outrigger store holding boxed array fields.
  The Fable report's findings, apart from re-reading the sites named above.

<!-- HISTORY-BELOW: kept as written -->

## How 2026-12-11 went

CEL cost feedback: `CelCostCheck` now rejects an over-cost rule in `EntryFilter.compile` (`6da2e39a5`).
Outrigger ran a filter once per null template, up to 256 times per entry; fixed in `9c4852df4`.
Cost model changes were drafted, reviewed and revised (`0d8956f92`, `3c6e344b0`).
Array search was built, reviewed, fixed and committed (`8f69d51e0`).
Afternoon: `float[]`, `double[]`, `char[]` and boxed arrays were fixed and committed (`795832292`, `2c884bba1`); the mailbox `upmerge` was set up and Chisel was mailed three times.
