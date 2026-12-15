<!-- CLAIM-HEADER (edit in place; body is append-only)
GOVERNING STATE: E:\Claude\claim_register\rulings\JGDMS\INDEX.md  (RL-JGDMS-0325, RL-JGDMS-0326, RL-JGDMS-0333, RL-JGDMS-0340, RL-JGDMS-0346, RL-JGDMS-0348); E:\Claude\claim_register\rulings\DIRTYCHAI\INDEX.md  (RL-DIRTYCHAI-0024 to RL-DIRTYCHAI-0028); E:\Claude\claim_register\hypotheses\UPMERGE\INDEX.md  (CL-UPMERGE-0001 to CL-UPMERGE-0014); rulings RL-JGDMS-0371; E:\Claude\claim_register\hypotheses\TURNSTILE\INDEX.md  (CL-TURNSTILE-0004)
LATEST ADDENDUM: none
SUPERSEDED BY: none
FASTEST-AGEING SECTION: "CURRENT STATE" - the operator's uncommitted DirtyChai linker change, Turnstile's review findings, another session's uncommitted snaplogstore files, and the DirtyChai linker-permission advice
BOUNDED BY: C:\Users\peter\Documents\GitHub\JGDMS\JGDMS\docs\DESIGN-Outrigger-CEL-Filter-B3.md; C:\Users\peter\Documents\GitHub\JGDMS\JGDMS\docs\JGDMS-STD-011-CEL-Filter-Expression-Format-v0.1-DRAFT.md; C:\Users\peter\Documents\JGDMS-reviews\2026-12-11-array-fields\REVIEW.md; C:\Users\peter\Documents\DirtyChai-reviews\2026-12-11-target-layout\REVIEW.md; C:\Users\peter\Documents\JGDMS-reviews\2026-12-13-filter-outside-lock\REVIEW.md; J:\turnstile-2026-12-13\lockrev\opus\REVIEW.md; J:\turnstile-2026-12-13\lockrev\fable\REVIEW.md; C:\Users\peter\Documents\GitHub\DirtyChai\CLAUDE.md
JOURNAL: E:\Claude\mail\upmerge\STATE.md
-->

# Handover: Outrigger fixes pushed; Turnstile findings open; DirtyChai linker change under review, 2026-12-15

Author: Claude (claude-sonnet-5-5), session "Authorization changes in upstream merge", mailbox nickname `upmerge`.
It supersedes `HANDOVER-cel-cost-and-native-memory-2026-12-10.md` (same folder) for current state.

## CURRENT STATE

AS-OF: 2026-12-15 14:49

TRIGGERS:
BEFORE advising a DirtyChai commit: run `git status`; editor `.TMP` files were staged on 2026-12-15 (`src/java.base/share/classes/org/apache/river/api/security`).
BEFORE trusting a DirtyChai Windows test run: compare class dates under `build/windows-x86_64-server-release/jdk/modules/java.base` with the source dates.
BEFORE changing the take path or `completeTake`: read CL-TURNSTILE-0004 (`show CL-TURNSTILE-0004`).
BEFORE committing in JGDMS: run `git status` and `git log -5`; other sessions commit in this checkout (`700e0274c`, CL-UPMERGE-0011).
BEFORE writing or editing any file under DirtyChai `src/`: advise only (`C:\Users\peter\Documents\GitHub\DirtyChai\CLAUDE.md`).

On any turn: run `python -I E:\Claude\tools\mailcheck.py upmerge`. The mail watcher is not armed, to save budget (since 2026-12-14).
  The operator set up the mailbox: "Yes setup a mailbox for upmerge." (2026-12-11). Journal: `E:\Claude\mail\upmerge\STATE.md`.

BUDGET: on 2026-12-14 20:13 seats were paused at 97% of the weekly budget. Since then the operator has asked for a review and this handover. Start nothing they have not asked for.
  Operator, as relayed by Panel (`2026-12-14-panel-1656`): "weekly budget is at 97%, ask running sub agent to pause and a sensible position and prepare their handover."

DIRTYCHAI: the operator wrote the linker change; nine files under `src/` were uncommitted on 2026-12-15 (six at my first review).
  Operator, 2026-12-15: "Please review my changes:" with a `tierAI` result of 41 passed, 2 skipped; then "Binding.java - how to obtain the arena's session?" (answered).
My review, about 14:30: not ready to commit. Two files did not compile, and the build held older classes for four of the six, so the run did not test them.
  Details were given in chat only: this file is in a public repository. The files may have changed since; I have not looked.

JGDMS: `trunk` matched `origin/trunk` at 14:48 on 2026-12-15. Check with `git log --oneline origin/trunk..HEAD`.
  The work: `a67d000c8`, `4e2565309` (RL-JGDMS-0325), `04fb8e073`, `750d271a6`, `700e0274c`, `9be8d9158`, `a2e78ee84`; claims CL-UPMERGE-0009 to 0014.
  All Outrigger tests passed on `9be8d9158` when I ran them (68, 237, 7 cases, 0 failures: outrigger-dl, outrigger-service, outrigger-cel-authoring).
  `a2e78ee84` (prepare and abort log order): not checked or tested by me. See CL-UPMERGE-0014.
  The manager-gone choice is RL-JGDMS-0371: a picked option, "Keep it, keep polling (Recommended)", in the asking seat's wording.
This file: the operator asked for its commit on 2026-12-15 ("You can commit it.").
  Also uncommitted, another session's: `LogOutputFile.java`, `LogOutputFileImpl.java`, `PoisonSuperclassesRestartTest.java`, `LogDurabilityCrashRecoveryTest.java`, in `outrigger-snaplogstore`.

NEXT TASK in JGDMS, not yet asked for: Turnstile's review of `a67d000c8` and `4e2565309`, both reviewers "MERGE-WITH-FIXES".
  Source: `E:\Claude\mail\upmerge\from-turnstile.md`, entry `2026-12-13-turnstile-13`.
1. MEDIUM, fix first: a take can be consumed by the commit while the client is told it failed, and returns after a restart. CL-TURNSTILE-0004.
2. Compare their Fable deadlock fix, `J:\turnstile-2026-12-13\lockrev\fable\fix-02.patch` (unreviewed), with `04fb8e073`. Do not apply `fix-1` of the 2026-12-13 review: it adds a deadlock.
3. Test gaps: an entry removed outright while the filter runs; `theFilterNeverRunsOnAnEntryTheClientCannotSee` failed 1 of 2 full runs.
Turnstile's branch `fix/outrigger-typecheck-order-2026-12-13` had 3 commits not on `trunk` and edits `OutriggerServerImpl.java`.

Sessions this one started, and their descendants: list them with `list_sessions` {"linked": true}. All were idle at the last note.
  `holdfast` `local_99f789ec-8236-471b-8f03-0e62fe0bd774`; `bodkin` `local_25c40a7a-32ee-454f-a56a-975ed218fa9d`.
  Log-order check `local_3bda011f-f530-423e-af2c-5e97be8c0238`: paused, waiting for the operator before recording CL-UPMERGE-0014.
  `SnapLogStore` check `local_a6de25c1-f47d-490c-917f-506aada7bea2`: reported waiting on the operator about storing lookup attributes.

No separate run-time cost ceiling per evaluation: RL-JGDMS-0348, booked by Turnstile. Operator, 2026-12-13, as booked: "Yes to 1 and 2."

ARRAYS: committed.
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

DirtyChai Zone T test: `d59d0bdceef` (operator): `test/jdk/ai/java/lang/foreign/DowncallBufferPermissionNotViralTest.java`.
  It reported 11 of 11 on Windows with the operator's `BufferStack` change on 2026-12-15. Before the change: 6 of 11. Linux not run.
  Report that led to the change: `C:\Users\peter\Documents\DirtyChai-reviews\2026-12-11-target-layout\REVIEW.md`. Its findings are not repeated here.
Other DirtyChai items are in the superseded handover.

Do not run a modified copy of the cost model or other limit checks: the auto mode classifier refused it on 2026-12-11.

Register: CL-UPMERGE-0009 to CL-UPMERGE-0014 published; `sync` found nothing to publish on 2026-12-15. Earlier: RL-JGDMS-0325, RL-JGDMS-0326, RL-JGDMS-0346, CL-UPMERGE-0005, CL-UPMERGE-0007 and CL-UPMERGE-0008, and updated CL-UPMERGE-0006.
  Source: `sync` commit `7aa959a5dd` in `E:\Claude`, 2026-12-12. `git pull` in `E:\Claude` stops on other sessions' uncommitted edits: use `sync`, which refreshes the logs, and do not stash theirs.
  `START.md` named by the handover protocol was not found at the top of `E:\Claude` or of `claim_register`.

What I did NOT check:
  Turnstile's two review files and patches: not read; only its mail and CL-TURNSTILE-0004.
  No Outrigger server was run live: the lock change and the transaction fix are tested on `EntryHolder`, `EntryHandle` and `Txn` directly, not through the QA suite or a transaction manager.
  Performance was not measured.
  The array search has not been run through a live Outrigger server, or on Linux.
  Nothing was tested against a Rust or Haskell peer: none exists, only plans (`docs/SOW-Rust-Haskell-JERI-AtomicDER-CEL-Implementation-Plan.md`).
  The on-disk format of a persistent Outrigger store holding boxed array fields.
  The DirtyChai Fable report's findings, apart from re-reading the sites named above.
  DirtyChai source since my 2026-12-15 review; the fallback linker, which no run here exercises.
  The two follow-up sessions' claims of passing tests after `9be8d9158`, and their uncommitted files.

<!-- HISTORY-BELOW: kept as written -->

## How 2026-12-13 went

Lock change built on the handover's design; the blind Fable review found the released transaction could deadlock; reworked the same day.

## How 2026-12-11 went

CEL cost feedback: `CelCostCheck` now rejects an over-cost rule in `EntryFilter.compile` (`6da2e39a5`).
Outrigger ran a filter once per null template, up to 256 times per entry; fixed in `9c4852df4`.
Cost model changes were drafted, reviewed and revised (`0d8956f92`, `3c6e344b0`).
Array search was built, reviewed, fixed and committed (`8f69d51e0`).
Afternoon: `float[]`, `double[]`, `char[]` and boxed arrays were fixed and committed (`795832292`, `2c884bba1`); the mailbox `upmerge` was set up and Chisel was mailed three times.
