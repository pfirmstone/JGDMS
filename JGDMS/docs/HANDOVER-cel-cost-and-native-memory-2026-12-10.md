<!-- CLAIM-HEADER (edit in place; body is append-only)
GOVERNING STATE: E:\Claude\claim_register\rulings\DIRTYCHAI\INDEX.md  (RL-DIRTYCHAI-0024 to RL-DIRTYCHAI-0028); E:\Claude\claim_register\hypotheses\UPMERGE\INDEX.md  (CL-UPMERGE-0001 to CL-UPMERGE-0004)
LATEST ADDENDUM: none
SUPERSEDED BY: HANDOVER-array-search-and-entry-lock-2026-12-11.md (same folder)
FASTEST-AGEING SECTION: "CURRENT STATE" - a scheduled review runs 2026-12-11 15:05 and DirtyChai has unpushed commits
BOUNDED BY: C:\Users\peter\Documents\GitHub\DirtyChai\CLAUDE.md; C:\Users\peter\Documents\GitHub\JGDMS\JGDMS\docs\JGDMS-STD-011-CEL-Filter-Expression-Format-v0.1-DRAFT.md; C:\Users\peter\Documents\GitHub\JGDMS\JGDMS\docs\FIX-LIST-silent-fallbacks-2026-12-10.md
-->

# Handover: CEL cost feedback (next task), DirtyChai native memory fix awaiting review, 2026-12-10

Author: Claude (claude-sonnet-5-5), session "Authorization changes in upstream merge".
It supersedes `HANDOVER-ffm-lookup-and-fallbacks-2026-12-10.md` (same folder) for current state.

## CURRENT STATE

AS-OF: 2026-12-10 21:12

TRIGGERS:
BEFORE proposing a CEL cost estimator: one exists; read `JGDMS/jgdms-cel/src/main/java/au/net/zeus/jgdms/cel/cost/CostModel.java` and STD-011 section 10.
BEFORE advising a push of DirtyChai `e4234d37efe`: read `C:\Users\peter\Documents\DirtyChai-reviews\2026-12-11-target-layout\REVIEW.md` (written by the Friday run).
BEFORE trusting a Windows result for a changed JDK class: compare the class mtime under `build\windows-x86_64-server-release\jdk\modules` with the source mtime.
BEFORE writing or editing any file under DirtyChai `src/`: advise only (`C:\Users\peter\Documents\GitHub\DirtyChai\CLAUDE.md`).
BEFORE putting DirtyChai security detail in a JGDMS file: JGDMS is pushed to GitHub (it happened in `JGDMS/docs/HANDOVER-ffm-lookup-permissions-2026-12-09.md`); check that the fix is public first.

NEXT TASK: look at how JGDMS evaluates CEL and give developers earlier sight of the cost bound.
  Operator, 2026-12-10: "Yes, please do, we should do that in the next session."
  The complaint behind it, operator, 2026-12-10: "developers don't know whether their CEL code is within the bounds, until it isn't."
A static cost bound already exists: `CostModel.computeCost` computes C(E) from the expression alone, and `CelVerifier` calls it.
  Source: read of `CostModel.java`; grep for `CostModel.computeCost` over `src/main` on 2026-12-10 (other caller: the benchmarks).
The limit is `MAX_EXPR_COST` = 1,000,000, in `wire/CelCeilings.java`.
The bound uses fixed ceilings for string and collection sizes, not sizes from a schema.
  Source: `CostModel.java` javadoc, anchor "deliberately schema-decoupled"; fields `S` and `K`.
The authoring module does not compute it, so an author appears to learn of an excess only at verification.
  Source: grep of `jgdms-cel-authoring/src/main` for `CostModel`, `CelVerifier`, `CostExceeded`, `MAX_EXPR_COST`: two comment lines only.
Suggested, not designed: report C(E) at authoring time with the costliest subexpression; then ask whether schema size constraints could tighten the bound.
  The assistant told the operator the server should estimate cost before running, not knowing it already does. Tell them so.
Check whether the string ceiling the bound assumes is enforced on candidate data: CL-PROXYBOARD-0023.

DirtyChai `trunk` is 5 commits ahead of `origin/trunk` (`c4cce7f48fa`); nothing from this session is pushed.
  Source: `git status -sb` and `git log` at 2026-12-10 21:03. Untracked: four `*~RF*.TMP` editor files.
The native memory permission fix is `e4234d37efe` (four sources and `AddressTargetLayoutPermissionTest`).
  tierAI after a clean rebuild: 40 passed, 2 skipped (Windows, operator's paste, 2026-12-10).
  The new `upcall-stub` check has no test in the repository; a scratch probe showed it is demanded.
A blind Fable security review of that commit is scheduled for 2026-12-11 15:05 +10:00.
  Task `dirtychai-fable-security-review`, model `claude-fable-5-2`, base `597cbecbfc8`; it may fix, as patch files.
  It may pause on permission prompts: no permission mode was saved with the task.
The advisory is a private draft, GHSA-6rv6-mj7m-4487; its description predates the fix and its first bullet is wrong.
  Replacement text was given in chat. Publish or close it only after the fix is pushed.
  Operator, 2026-12-10: "Since DirtyChai hasn't been released, I'm not going to request a CVE."
Two handovers already on GitHub in JGDMS describe the problem, so the fix should be pushed soon after the review.
  Files: `HANDOVER-ffm-lookup-permissions-2026-12-09.md`, `HANDOVER-ffm-lookup-and-fallbacks-2026-12-10.md`. Repository visibility not checked.
Deployment policies need regenerating with polpAudit for the new grants.

Open in DirtyChai:
  1. `sun/font/HBShaper.java` calls `upcallStub` without `doPrivileged`, so its callers need `upcall-stub`; one call sits in an empty `catch (Throwable t)`. By reading only.
  2. M27+7-002, `UnixSecureDirectoryStream.move` with a null target directory: still present when read 2026-12-10.
The jextract files under `macosx/.../ffi/generated` were deliberately left unedited: nothing in the repository uses them.

JGDMS: the three silent-fallback fixes are still not started: CL-UPMERGE-0001, CL-UPMERGE-0002, CL-UPMERGE-0003.
  Details: `JGDMS/docs/FIX-LIST-silent-fallbacks-2026-12-10.md`.
This handover is committed on JGDMS `trunk`, with the "SUPERSEDED BY" line in the previous one; not pushed when written. Check with `git status -sb`.

Register: nothing booked this window.
  `git pull` in `E:\Claude` aborted on 2026-12-10 21:00 because of other sessions' local edits (do not stash them).
  `hypotheses/UPMERGE/` and RL-DIRTYCHAI-0028 are still only in the local clone.
  `START.md`, named by the handover protocol, was not found locally or on `origin/master`.

What I did NOT check:
  STD-011 section 10 beyond its headings; the CEL evaluator itself; whether any tool outside `jgdms-cel-authoring` reports cost.
  The DirtyChai fix on Linux or macOS; which of the drafted GitHub issues were filed besides #245 and #248.

Agents this window: none dispatched.

<!-- HISTORY-BELOW: kept as written -->

## Operator's words on design (verbatim, 2026-12-10)

"Yes, policy is well suited to code and principals, not so good at data identity, since it is lost after deserialization."
"Who it comes from is useful, but the data itself needs identity, hence DER."
"Yes.  Only a limited subset of object data can be serialized to DER form."
"And we have CEL to replace remote code, process isolation to isolate trusted code and system isolation to isolate untrusted code."
"Yes, and apparently that's one of the complaints with CEL, developers don't know whether their CEL code is within the bounds, until it isn't."
"Good idea." (to computing the cost from declared size bounds while the expression is being written)

## Where things are

Scratch, session temp (may be cleaned): `C:\Users\peter\AppData\Local\Temp\claude\s\622618354868\scratchpad\` (`upcall\` probe, `target-layout\` variants).
Earlier handovers in this folder hold the test rows, reviews and run recipes.
Transcript folder: `C:\Users\peter\.claude\projects\C--Users-peter-Documents-GitHub-DirtyChai\`.
