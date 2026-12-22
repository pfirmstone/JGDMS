<!-- CLAIM-HEADER (edit in place; body is append-only)
GOVERNING STATE: E:\Claude\claim_register\rulings\JGDMS\INDEX.md  (RL-JGDMS-0325, RL-JGDMS-0326, RL-JGDMS-0333, RL-JGDMS-0340, RL-JGDMS-0346, RL-JGDMS-0348, RL-JGDMS-0361 to RL-JGDMS-0363); E:\Claude\claim_register\rulings\DIRTYCHAI\INDEX.md  (RL-DIRTYCHAI-0024 to RL-DIRTYCHAI-0028); E:\Claude\claim_register\hypotheses\UPMERGE\INDEX.md  (CL-UPMERGE-0001 to CL-UPMERGE-0014); rulings RL-JGDMS-0371; E:\Claude\claim_register\hypotheses\TURNSTILE\INDEX.md  (CL-TURNSTILE-0004)
LATEST ADDENDUM: none
SUPERSEDED BY: none
FASTEST-AGEING SECTION: "CURRENT STATE" - the operator's uncommitted DirtyChai changes and my uncommitted tests, Turnstile's review findings, another session's uncommitted snaplogstore files, and the secure-protocol rulings
BOUNDED BY: C:\Users\peter\Documents\GitHub\JGDMS\JGDMS\docs\DESIGN-Outrigger-CEL-Filter-B3.md; C:\Users\peter\Documents\GitHub\JGDMS\JGDMS\docs\JGDMS-STD-011-CEL-Filter-Expression-Format-v0.1-DRAFT.md; C:\Users\peter\Documents\JGDMS-reviews\2026-12-11-array-fields\REVIEW.md; C:\Users\peter\Documents\DirtyChai-reviews\2026-12-11-target-layout\REVIEW.md; C:\Users\peter\Documents\JGDMS-reviews\2026-12-13-filter-outside-lock\REVIEW.md; J:\turnstile-2026-12-13\lockrev\opus\REVIEW.md; J:\turnstile-2026-12-13\lockrev\fable\REVIEW.md; C:\Users\peter\Documents\GitHub\DirtyChai\CLAUDE.md
JOURNAL: E:\Claude\mail\upmerge\STATE.md
-->

# Handover: DirtyChai linker change tested, upstream scans done and a red test written; Outrigger sessions idle, 2026-12-22

Author: Claude (claude-sonnet-5-5), session "Authorization changes in upstream merge", mailbox nickname `upmerge`.
It supersedes `HANDOVER-cel-cost-and-native-memory-2026-12-10.md` (same folder) for current state.

## CURRENT STATE

AS-OF: 2026-12-22 08:30

TRIGGERS:
BEFORE advising a DirtyChai commit: run `git status`; editor `.TMP` files were untracked under `src/` on 2026-12-20 (for example `src/java.base/share/classes/jdk/internal/foreign/BufferStack.java~RF1660f382.TMP`).
BEFORE trusting a DirtyChai Windows test run: compare class dates under `build/windows-x86_64-server-release/jdk/modules` with the source dates, and note which image ran; `jdk/` is exploded, and `make test` runs `images/jdk`.
BEFORE running anything on the Linux box 10.1.1.22: write only under `~/claude-scratch-dirtychai-20261208/`, never under `~/GitHub/DirtyChai`; the image there is from 2026-11-16 and 310 files behind (journal `E:\Claude\mail\upmerge\STATE.md`, entries of 2026-12-19).
BEFORE committing in JGDMS: run `git status` and `git log -5`; other sessions commit in this checkout (CL-UPMERGE-0011; and `a43801f84` carried my README edits and another session's snaplogstore work).
BEFORE writing or editing any file under DirtyChai `src/`: advise only (`C:\Users\peter\Documents\GitHub\DirtyChai\CLAUDE.md`).

On any turn: run `python -I E:\Claude\tools\mailcheck.py upmerge`. The mail watcher was re-armed on 2026-12-20: `python -I E:\Claude\tools\mailcheck.py upmerge --wait` as a background command; re-arm it after each wake. An app restart ends it: re-arm it first.
  Operator, 2026-12-20: "Re arm you mail loop". It had been off since 2026-12-14 to save budget.
  The operator set up the mailbox: "Yes setup a mailbox for upmerge." (2026-12-11). Journal: `E:\Claude\mail\upmerge\STATE.md`.

BUDGET: on 2026-12-14 20:13 seats were paused at 97% of the weekly budget. Since then the operator has asked for DirtyChai reviews, tests and a Linux build, a client email to be read, two blind reviews, an upstream scan and this handover (to 2026-12-20). Start nothing they have not asked for. I do not know the budget now.
  Operator, as relayed by Panel (`2026-12-14-panel-1656`): "weekly budget is at 97%, ask running sub agent to pause and a sensible position and prepare their handover."
  The two blind reviews of 2026-12-18 reported 409,051 (Opus) and 439,415 (Fable) subagent tokens. Source: the completion notices; their Sonnet helpers are not separated.

DIRTYCHAI: `HEAD` and `origin/trunk` are `d59d0bdceef` on 2026-12-20. Sixteen tracked files are modified and uncommitted: twelve under `src/` (the operator's linker change and `SecureClassLoader.java`), `SECURITY_MODEL.md`, `PROCESS_ISOLATION.md`, `.gitignore` (not mine) and `SecurityPolicyWriterSocketTest.java`. I changed no `src/` file.
  Source: `git status --short` in `C:\Users\peter\Documents\GitHub\DirtyChai`, 2026-12-20.
  Operator, 2026-12-15: "Please review my changes:". 2026-12-16: "I considered reinterpret, however it duplicates code and added complexity, I decided that we should wait to see whether it was warranted." Then: "I took your advice, did you want to check my changes?"
  Operator, 2026-12-18 to 2026-12-20: "You may kick off Opus and Fable reviewers.", "Update the SECURITY_MODEL.md digest section", "You can test it on the linux box.", "Yes, build it", "Yes, look into it", "Yes, scan them".
Blind security reviews of the uncommitted change, 2026-12-18, base `d59d0bdceef`: Opus agent `a1d1814d2a08d262f` (`claude-opus-5-5`) and Fable agent `a0eefac4c0a1c9370` (`claude-fable-5-2`), type reviewer, effort xhigh. Fable was allowed to fix, as patch files only.
  Reports: `C:\Users\peter\Documents\DirtyChai-reviews\2026-12-18-linker-permissions\opus\REVIEW.md` and `...\fable\REVIEW.md`. Findings are not repeated here: this file is in a public repository.
  Sonnet helpers: Opus's `a36eb0aa5ce056b23` and `aed3bad1878d65ede`; Fable's `a06c46a648dafcc28`, `aeb8e78547ef51d5d`, `aea32050c1dcbd8bb` and `ac917d82aff2c0fa8`. One Fable helper briefly wrote a stray file outside the tree, in a folder the brief closed to writes; it was removed and I checked it was gone.
  Source for the models: the subagent transcripts, 230 lines for Opus and 153 for Fable.
Windows: the operator's `tierAI` run, pasted 2026-12-19 and again 2026-12-20: 50 total, 48 passed, 0 failed, 2 skipped.
Linux box `10.1.1.22`: scratch build of `d59d0bdceef` plus the twelve uncommitted `src` files at `~/claude-scratch-dirtychai-20261208/build-20261219/DirtyChai` (about 15 GB). The `ai` group on its image passed 48 of 50 on 2026-12-19 and 49 of 50 on 2026-12-20, after the operator's `CLibrary` change.
  One failure remains: `SecureDirectoryStreamMoveCwdTest`, a null dereference in a permission check in a merged upstream change; cause given in chat. Source: `~/claude-scratch-dirtychai-20261208/linux-20261218/fresh.log` and `fresh2.log`.
  Operator, 2026-12-18: "You can test it on the linux box." The image under `~/GitHub/DirtyChai/build` there is from 2026-11-16, 310 files behind: its results mean little.
Upstream scan, 2026-12-20: upstream commits after the 83 SecurityManager-removal reverts that sit next to restored code. 36 hits in 33 commits, all read. Report and script: `C:\Users\peter\Documents\DirtyChai-reviews\2026-12-20-upstream-sm-scan\REPORT.md`. Findings are not repeated here.
Upstream scan 2, 2026-12-20, done: new upstream code that makes a guarded call with no `doPrivileged`. 376 candidates, all library ones read, about 26 probe runs on the Windows image and 3 on Linux. Report, scripts and probes: `C:\Users\peter\Documents\DirtyChai-reviews\2026-12-20-new-code-guarded-calls\REPORT.md`. Findings are not repeated here.
  Operator, 2026-12-20: "Context is 80%, first we need to compact, afterwards, you can scan new upstream code for guarded calls with no doPrivileged." The operator decides what to fix; he writes all DirtyChai source.
Test written for it, uncommitted: `test/jdk/ai/java/security/IncidentalPermissionNotViralTest.java`. Operator, 2026-12-21: "Write the test". First run on the Windows image: 10 of 20 runs passed (all 10 controls), the 10 withheld-permission runs failed, so `tierAI` is RED until the JDK classes are fixed. Not run on Linux, nor against a fixed JDK.
  Source: jtreg run in `J:\ipn-2026-12-20` (disposable), 2026-12-21.
NEXT TASK in DirtyChai, not yet asked for: rerun that test and the `ai` group after the operator fixes the JDK classes and `UnixSecureDirectoryStream.move`, on Windows and on the Linux scratch box.
My Zone T tests, uncommitted, under `test/jdk/ai`: `java/lang/foreign/UpcallPermissionNotViralTest.java`, `UpcallSegmentBoundsTest.java`, `ReinterpretFormsStayDeniedTest.java`, `java/awt/font/TextLayoutNativePermissionNotViralTest.java`, `sun/font/StrikeCacheNativePermissionNotViralTest.java`, `jdk/internal/org/jline/ConsoleBindingsPermissionNotViralTest.java`, `java/security/DigestFallbackIsLoggedTest.java`, `java/security/IncidentalPermissionNotViralTest.java` (red, see above).
  Each header records its controls. `ReinterpretFormsStayDeniedTest` and `UpcallSegmentBoundsTest` have not been run against a JDK that breaks their invariant; their headers say how.
  Operator, 2026-12-16 to 2026-12-18: "Yes, add it", "Yes, fix it" (the socket test), "Yes, add them".
I also edited `au/zeus/jdk/authorization/tool/SecurityPolicyWriterSocketTest.java`, an AI-authored test: explicit ports now come from 32768-49151. It failed 4 of 30 runs before and 0 of 30 after.
  Population: jtreg on `images/jdk`, Windows, 2026-12-16; counts from a scratch loop, not kept.
I edited `SECURITY_MODEL.md` (the digest section, statement 7 and invariant 9) and `PROCESS_ISOLATION.md` (a status note, two table rows and one sentence), uncommitted.
  Operator, 2026-12-18: "Update the SECURITY_MODEL.md digest section" and, for the other file, "Apply them".
Speed of the DirtyChai change, 2026-12-16: a struct downcall under the default security manager with an allow-all policy took 2.1 us committed and 32 ns now; with 40 extra frames, 4.5 us and 108 ns. Without a security manager, 33 ns and 33 ns.
  Population: median of 3 JVMs per case, Windows, my own benchmark of the committed and current sources patched over `jdk/`; not kept.

JGDMS: `trunk` is `90f100cc6`, one commit ahead of `origin/trunk` (`875dec0ca`) on 2026-12-22. The only uncommitted change is this file.
  Source: `git status -sb` and `git log --oneline -6`, 2026-12-22.
  Commits by other sessions since `a43801f84`: `3918127f5` (a filter rejection forgotten for a removed entry), `ae9318e82` (refuse to commit a never-prepared transaction), `875dec0ca` (refuse a writer-named class that is not an Entry), `90f100cc6` (order abort and prepareAndCommit log records with the commit). I did not review or run them.
  `a43801f84` carried my three README edits (the DirtyChai link, a "Planned" section on Rust and Haskell, the untrusted-code line). `dba514c9f`, the earlier version of this file, is pushed.
  `GETTING_STARTED.md` still links to `jdk-with-authorization` twice.
  The work: `a67d000c8`, `4e2565309` (RL-JGDMS-0325), `04fb8e073`, `750d271a6`, `700e0274c`, `9be8d9158`, `a2e78ee84`; claims CL-UPMERGE-0009 to 0014.
  The manager-gone choice is RL-JGDMS-0371: a picked option, "Keep it, keep polling (Recommended)", in the asking seat's wording.

NEXT TASK in JGDMS, not yet asked for: Turnstile's review of `a67d000c8` and `4e2565309`, both reviewers "MERGE-WITH-FIXES".
  Source: `E:\Claude\mail\upmerge\from-turnstile.md`, entry `2026-12-13-turnstile-13`.
1. MEDIUM, fix first: a take can be consumed by the commit while the client is told it failed, and returns after a restart. CL-TURNSTILE-0004.
2. Compare their Fable deadlock fix, `J:\turnstile-2026-12-13\lockrev\fable\fix-02.patch` (unreviewed), with `04fb8e073`. Do not apply `fix-1` of the 2026-12-13 review: it adds a deadlock.
3. Test gaps: an entry removed outright while the filter runs; `theFilterNeverRunsOnAnEntryTheClientCannotSee` failed 1 of 2 full runs.
Turnstile's branch `fix/outrigger-typecheck-order-2026-12-13` had 3 commits not on `trunk` and edits `OutriggerServerImpl.java`.

Sessions this one started, and their descendants: list them with `list_sessions` {"linked": true}. All four were idle at the last note, 2026-12-22.
  `holdfast` `local_99f789ec-8236-471b-8f03-0e62fe0bd774`: waiting on the operator's choice of option for the lookup-attribute design after three blind reviews.
  `bodkin` `local_25c40a7a-32ee-454f-a56a-975ed218fa9d`: its leak fix is committed as `3918127f5`; no second review.
  Log-order check `local_3bda011f-f530-423e-af2c-5e97be8c0238`: its `abort()` and `prepareAndCommit` fixes passed an Opus review (committed as `90f100cc6` by pfirmstone, as far as I can tell from the log); it has a client-library scoping note with questions for the operator, and offers two more `prepareAndCommit` fixes.
  `SnapLogStore` check `local_a6de25c1-f47d-490c-917f-506aada7bea2`: its work was committed in `a43801f84`; I did not check it.
  These are their own reports, not checked by me.

No separate run-time cost ceiling per evaluation: RL-JGDMS-0348, booked by Turnstile. Operator, 2026-12-13, as booked: "Yes to 1 and 2."

Secure protocols for smart proxies: RL-JGDMS-0361, RL-JGDMS-0362, RL-JGDMS-0363, booked by Turnstile (session `87076cba`) on 2026-12-13. I read all three with `show` on 2026-12-18.
  RL-JGDMS-0362, operator, as booked: "I think we will need to design Jini Endpoints for the secure protocols, so constraints can be enforced." and "I agree with your assessment to split it into two." The register says no design is started.
  The operator asked Lattice about it, not this session. I have not checked Turnstile's work on it since 2026-12-13.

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
  Outrigger performance was not measured; the DirtyChai figures are above.
  The array search has not been run through a live Outrigger server, or on Linux.
  Nothing was tested against a Rust or Haskell peer: none exists, only plans (`docs/SOW-Rust-Haskell-JERI-AtomicDER-CEL-Implementation-Plan.md`).
  The on-disk format of a persistent Outrigger store holding boxed array fields.
  Fable's three patches (`fix-01`, `fix-02`, `fix-03`) and the full text of both review reports: I read their summaries.
  DirtyChai source changed after 2026-12-22; the fallback linker, which no build here includes; macOS; the Windows terminal bindings at run time.
  The first upstream scan covered only code near restored lines; the second matched call patterns by blame (HybridProvider was found only by chasing a failure), did not triage the tool modules (jpackage 171 hits), and used a policy that gives `jrt:` code AllPermission.
  Turnstile's work on the secure-protocol library since 2026-12-13.
  The two follow-up sessions' claims of passing tests after `9be8d9158`, and `a43801f84`.

<!-- HISTORY-BELOW: kept as written -->

## Moved from CURRENT STATE on 2026-12-22: arrays and Outrigger array search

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


## How 2026-12-13 went

Lock change built on the handover's design; the blind Fable review found the released transaction could deadlock; reworked the same day.

## How 2026-12-11 went

CEL cost feedback: `CelCostCheck` now rejects an over-cost rule in `EntryFilter.compile` (`6da2e39a5`).
Outrigger ran a filter once per null template, up to 256 times per entry; fixed in `9c4852df4`.
Cost model changes were drafted, reviewed and revised (`0d8956f92`, `3c6e344b0`).
Array search was built, reviewed, fixed and committed (`8f69d51e0`).
Afternoon: `float[]`, `double[]`, `char[]` and boxed arrays were fixed and committed (`795832292`, `2c884bba1`); the mailbox `upmerge` was set up and Chisel was mailed three times.
