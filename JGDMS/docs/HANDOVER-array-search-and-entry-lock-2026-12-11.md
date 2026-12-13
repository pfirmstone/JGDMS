<!-- CLAIM-HEADER (edit in place; body is append-only)
GOVERNING STATE: E:\Claude\claim_register\rulings\JGDMS\INDEX.md  (RL-JGDMS-0325, RL-JGDMS-0326, RL-JGDMS-0333, RL-JGDMS-0340, RL-JGDMS-0346, RL-JGDMS-0348); E:\Claude\claim_register\rulings\DIRTYCHAI\INDEX.md  (RL-DIRTYCHAI-0024 to RL-DIRTYCHAI-0028); E:\Claude\claim_register\hypotheses\UPMERGE\INDEX.md  (CL-UPMERGE-0001 to CL-UPMERGE-0011)
LATEST ADDENDUM: none
SUPERSEDED BY: none
FASTEST-AGEING SECTION: "CURRENT STATE" - two follow-up sessions on this checkout, unpushed JGDMS commits, and the DirtyChai linker-permission advice
BOUNDED BY: C:\Users\peter\Documents\GitHub\JGDMS\JGDMS\docs\DESIGN-Outrigger-CEL-Filter-B3.md; C:\Users\peter\Documents\GitHub\JGDMS\JGDMS\docs\JGDMS-STD-011-CEL-Filter-Expression-Format-v0.1-DRAFT.md; C:\Users\peter\Documents\JGDMS-reviews\2026-12-11-array-fields\REVIEW.md; C:\Users\peter\Documents\DirtyChai-reviews\2026-12-11-target-layout\REVIEW.md; C:\Users\peter\Documents\JGDMS-reviews\2026-12-13-filter-outside-lock\REVIEW.md; C:\Users\peter\Documents\GitHub\DirtyChai\CLAUDE.md
JOURNAL: E:\Claude\mail\upmerge\STATE.md
-->

# Handover: filter outside the entry lock committed; two follow-ups running; DirtyChai advice open, 2026-12-13

Author: Claude (claude-sonnet-5-5), session "Authorization changes in upstream merge", mailbox nickname `upmerge`.
It supersedes `HANDOVER-cel-cost-and-native-memory-2026-12-10.md` (same folder) for current state.

## CURRENT STATE

AS-OF: 2026-12-13 14:10

TRIGGERS:
BEFORE releasing the transaction across a filter: read CL-UPMERGE-0010 and the comment on `confirmAvailabilityWithTxn`; it deadlocks.
BEFORE applying a patch from the 2026-12-13 review: do not apply `fix-1` or `all-fixes-and-tests.patch`; `fix-1` adds a deadlock (`C:\Users\peter\Documents\JGDMS-reviews\2026-12-13-filter-outside-lock\REVIEW.md`).
BEFORE letting both follow-up sessions work: run one at a time, they share this checkout and `outrigger-service` (CL-UPMERGE-0010, CL-UPMERGE-0011).
BEFORE running Maven for these modules: use the `-pl` list under "ARRAYS" below; leaving out `jgdms-platform` or `jgdms-cel-authoring` gives false failures from stale jars in `~/.m2`.
BEFORE writing or editing any file under DirtyChai `src/`: advise only (`C:\Users\peter\Documents\GitHub\DirtyChai\CLAUDE.md`).

On any turn: run `python -I E:\Claude\tools\mailcheck.py upmerge`, and re-arm `python -I /e/Claude/tools/mailcheck.py upmerge --wait` as a background command if it has exited.
  The operator set up the mailbox: "Yes setup a mailbox for upmerge." (2026-12-11). Journal: `E:\Claude\mail\upmerge\STATE.md`.

LOCK CHANGE: committed on JGDMS `trunk`, not pushed. Operator, 2026-12-13: "Ok, commit as two commits".
  Read the two hashes with `git log --oneline 085efbe2d..HEAD`: `a67d000c8` is the transaction fix, and the commit after it is the lock change and this text.
  Operator, 2026-12-11 (line breaks joined): "Why not: 1. Volatile copy to check the client can see the entry. 2. Run the filter 3. If it matches lock, check it's still available and take it?" Booked as RL-JGDMS-0325.
The filter runs without the entry's lock. `EntryHandle.visibleToAll` is the volatile copy; a locked check follows, and only a passed entry is taken or read.
  Source: `EntryHolder.confirmAvailabilityWithTxn`, `maySee`, `confirmAvailability`; tests `FilterOutsideEntryLockTest`; dated amendment in `docs/DESIGN-Outrigger-CEL-Filter-B3.md`.
The transaction is still held active across the filter, as before. My first version released it, which opened a deadlock with a query watcher (review finding F1).
  Source: `aTransactionCannotCompleteWhileItsCaptureIsFiltering` fails on that version and passes now.
The review's deadlock fix (a separate lock in `Txn`) was not applied: `TxnMonitorTask` calls `abort` while holding the transaction's monitor, so `makeInactive` must release that monitor while it waits.
  Source: read of `TxnMonitorTask.java`, anchor "Safe to abort, give up"; `waitingForAnOperationReleasesTheTransactionsMonitor` pins it.

TRANSACTION FIX: an older hang, fixed in `Txn.java`, committed as `a67d000c8`. CL-UPMERGE-0009.

Tests on the committed source, 2026-12-13: all Outrigger tests, 68, 204 and 7 cases, 0 failures, for outrigger-dl, outrigger-service, outrigger-cel-authoring.
  The full eight-module run, all 0 failures, was on the first version; platform, der, cel, cel-authoring and lib-dl sources are unchanged since.
  Commit `a67d000c8` was not built on its own.

Reviews: Fable, blind, agent `ad7e1b179b1b4b39c` (helper `a5898c291d2054102`), "commit after fixes".
  Report: `C:\Users\peter\Documents\JGDMS-reviews\2026-12-13-filter-outside-lock\REVIEW.md`. Its git worktree `wt-fable` beside it is still registered in JGDMS.
The reworked lock method and the `Txn` fix in its final form have had no independent review.
Turnstile (claude-opus-5-5) does the blind review of the commits: branch, tip and base are sent by mail, not findings.
  Source: `E:\Claude\mail\upmerge\from-turnstile.md`, entry `2026-12-12-turnstile-8`.
No separate run-time cost ceiling per evaluation: RL-JGDMS-0348, booked by Turnstile.
  Operator, 2026-12-13, as booked: "Yes to 1 and 2."

FOLLOW-UPS: two sessions the operator started from this one, both of which stopped at once because nothing was committed.
  `local_99f789ec-8236-471b-8f03-0e62fe0bd774` (Claude session `28f41988-6cc1-43b8-981e-15cfdc49cc97`): the narrow deadlock, CL-UPMERGE-0010. To be resumed first.
  `local_25c40a7a-32ee-454f-a56a-975ed218fa9d` (Claude session `d337fa9a-44d9-4d0b-a04d-b38f91724844`): the filtered ifExists wait, CL-UPMERGE-0011. To be resumed when the first is done.
Both claims are UNTESTED: found by reading.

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

Register: CL-UPMERGE-0009 to CL-UPMERGE-0011 published 2026-12-13, `sync` commit `5caa06e383`. Earlier: RL-JGDMS-0325, RL-JGDMS-0326, RL-JGDMS-0346, CL-UPMERGE-0005, CL-UPMERGE-0007 and CL-UPMERGE-0008, and updated CL-UPMERGE-0006.
  Source: `sync` commit `7aa959a5dd` in `E:\Claude`, 2026-12-12. `git pull` in `E:\Claude` stops on other sessions' uncommitted edits: use `sync`, which refreshes the logs, and do not stash theirs.
  `START.md` named by the handover protocol was not found at the top of `E:\Claude` or of `claim_register`.

What I did NOT check:
  No Outrigger server was run live, on either commit: the lock change and the transaction fix are tested on `EntryHolder`, `EntryHandle` and `Txn` directly, not through the QA suite or a transaction manager.
  Performance was not measured.
  The array search has not been run through a live Outrigger server, or on Linux.
  Nothing was tested against a Rust or Haskell peer: none exists, only plans (`docs/SOW-Rust-Haskell-JERI-AtomicDER-CEL-Implementation-Plan.md`).
  The on-disk format of a persistent Outrigger store holding boxed array fields.
  The DirtyChai Fable report's findings, apart from re-reading the sites named above.

<!-- HISTORY-BELOW: kept as written -->

## How 2026-12-13 went

Lock change built on the handover's design; the blind Fable review found the released transaction could deadlock; reworked the same day.

## How 2026-12-11 went

CEL cost feedback: `CelCostCheck` now rejects an over-cost rule in `EntryFilter.compile` (`6da2e39a5`).
Outrigger ran a filter once per null template, up to 256 times per entry; fixed in `9c4852df4`.
Cost model changes were drafted, reviewed and revised (`0d8956f92`, `3c6e344b0`).
Array search was built, reviewed, fixed and committed (`8f69d51e0`).
Afternoon: `float[]`, `double[]`, `char[]` and boxed arrays were fixed and committed (`795832292`, `2c884bba1`); the mailbox `upmerge` was set up and Chisel was mailed three times.
