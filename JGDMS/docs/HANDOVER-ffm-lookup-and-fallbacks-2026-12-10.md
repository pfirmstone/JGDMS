<!-- CLAIM-HEADER (edit in place; body is append-only)
GOVERNING STATE: E:\Claude\claim_register\rulings\DIRTYCHAI\INDEX.md  (this session's rulings: RL-DIRTYCHAI-0024, RL-DIRTYCHAI-0025, RL-DIRTYCHAI-0026, RL-DIRTYCHAI-0027, RL-DIRTYCHAI-0028); E:\Claude\claim_register\hypotheses\UPMERGE\INDEX.md  (CL-UPMERGE-0001 to CL-UPMERGE-0004)
LATEST ADDENDUM: none
SUPERSEDED BY: HANDOVER-cel-cost-and-native-memory-2026-12-10.md (for current state)
FASTEST-AGEING SECTION: "CURRENT STATE" - the DirtyChai working tree is uncommitted and the operator is editing it; re-read git status and git diff before acting
BOUNDED BY: C:\Users\peter\Documents\GitHub\DirtyChai\CLAUDE.md; C:\Users\peter\Documents\GitHub\DirtyChai\AI_POLICY.md; C:\Users\peter\Documents\GitHub\JGDMS\JGDMS\docs\FIX-LIST-silent-fallbacks-2026-12-10.md
-->

# Handover: DirtyChai FFM lookup permissions, class initialisation, and three JGDMS fixes, 2026-12-10

Author: Claude (claude-sonnet-5-5), session 94aeb4c7-5d51-45df-883a-5e7960ab69c6, "Authorization changes in upstream merge".
It supersedes `HANDOVER-ffm-lookup-permissions-2026-12-09.md` (same folder) for current state. Read that file for the earlier test rows, the Opus review and the run recipes.

## CURRENT STATE

AS-OF: 2026-12-10 13:11

TRIGGERS:
BEFORE saying DirtyChai `System.java` works: the `try`/`catch` round `defaultLookup()` (anchor "default native Linker lookup not supported") is newer than the Windows image; rebuild and run tierAI.
BEFORE writing or editing any file under DirtyChai `src/` or a human-authored test: advise only (`C:\Users\peter\Documents\GitHub\DirtyChai\CLAUDE.md`).
BEFORE trusting a Windows result for a changed JDK class: compare the image and class mtimes with the source mtime; the build skipped a newer `SystemLookup.java` twice on 2026-12-09.
BEFORE editing JGDMS `EntryRep.java` for fix 3: run `show CL-LATTICE-0034` and `show CL-LATTICE-0039`; another session has open entries on the same method.
BEFORE running a script the safety classifier refused: don't; it refused `jgdms-catch\scan.py` twice, the second time after the operator's OK in chat. Use the Grep tool.

JGDMS has three items to fix, none started: `ClassLoading` falls back to the JDK loader, Reggie `Item` keeps old constraints, Outrigger `EntryRep` nulls an undecodable field.
  Details, suggested fixes and tests: `JGDMS/docs/FIX-LIST-silent-fallbacks-2026-12-10.md`; register CL-UPMERGE-0001, CL-UPMERGE-0002, CL-UPMERGE-0003.
The operator was asked on 2026-12-10 whether to fix `ClassLoading` and answered "Not now"; the next request was to document the three for the next session.

This handover and the fix list are committed on JGDMS `trunk` (`83834ad3e`), as is a board-review skill note this session found uncommitted and did not write (`e218f1b22`); not pushed when written.
  Check with `git status -sb`.

DirtyChai `trunk` HEAD `c4cce7f48fa`, nothing committed: 7 files modified, 10 untracked.
  Source: `git status --short` and `git diff --stat` at 2026-12-10 13:04 (151 insertions, 55 deletions).
  Operator's: `System.java`, `MemorySegment.java`, `SymbolLookup.java`, `SystemLookup.java`, `SecurityPolicyWriter.java`.
  Assistant's: `TODO.md` (14 lines, earlier window), a javadoc note in `NanoTimeGranularityTest.java`, and the six untracked tests.
  The other four untracked files are editor leftovers, `*~RF*.TMP`, next to `SymbolLookup.java` and `SystemLookup.java`.

The Windows fallback symbols (`printf` and the rest) now check `NativeInvocationPermission` in `SystemLookup.java`, and naming the library there runs in `doPrivileged`.
  `SymbolLookupGuardStaysOnCallerStackTest` gained a Windows `printf` probe (8 checks on Windows, 6 elsewhere); with the check removed or moved inside `doPrivileged` it scores 7 of 8.
  `SymbolLookupRawAddressNotViralTest` gained a `fileread` run: 8 of 9 on the build that demanded `FilePermission` from the caller, 9 of 9 fixed (Windows), 7 of 7 on Linux.

`MemorySegment` and the default linker lookup are now initialised in `System.initPhase3`: RL-DIRTYCHAI-0028.
  Checked on the 2026-12-10 11:13 Windows image with a stack-overflow probe: with the two lines both survive, without them (control class patched in) both are left unusable.
  The `try`/`catch (UnsupportedOperationException)` was added at 11:53. It compiles (`javac --patch-module`, exit 0, 13:05) and has not been built into an image or run.

The last tierAI run the operator pasted: 38 passed, 1 failed, 2 skipped; the failure was `NanoTimeGranularityTest`, a timing test, which then passed 10 of 10 reruns.
  The run before the startup change: 39 passed, 2 skipped. Both Windows.
  Operator, 2026-12-10: "Just note the test can fail when the machine is busy." The note is a comment only; the test was not rerun after it.

The blind Fable security review of the lookup change said it was safe to commit, with five low findings.
  Agent `aca12e4860aec7d68`, resolved model `claude-fable-5-2`. Report: `C:\Users\peter\AppData\Local\Temp\claude\1e1178e5113a78e2\94aeb4c7-5d51-45df-883a-5e7960ab69c6\scratchpad\fable-lookup-review\out\REVIEW.md` (session temp).
  F1 (stack overflow during class initialisation) is addressed by the startup change. F3 and F4 patches are in the operator's tree.
  Still open: F2 (a denied `find` reveals that the symbol exists, and the library path); F5 (a custom `Arena` returning the global scope gets a never-unloaded lookup without "global-arena"); note N5 (polpAudit may record the `syslookup.dll` grant as an absolute path; not verified).
  Its helper `a5ee5f2fb747738c8` had a tool call refused by the safety classifier and stopped; its script `work\gen_census.py` was not run and must not be.

The lookup tests ran on Linux with the three lookup sources patched into the 11-16 image: stock image 2 pass and 4 fail, working tree 6 of 6, with F3 and F4 6 of 6.
  This predates the startup change.

Other JDK classes can still be left unusable by a stack overflow during first use: CL-UPMERGE-0004.
  Names in the sample: `StringConcatFactory$InlineHiddenClassStrategy`, `SwitchBootstraps`, `ObjectMethods`, `JceSecurity`, `SSLContextImpl`, `InetAddress`, `SocketPermission$EphemeralRange`, `sun.nio.ch.Net`, `ObjectInputStream`, `ObjectStreamClass`, `ZoneId`, `ZoneRulesProvider`, `ProcessImpl`.
  Advice given: leave them; process isolation is the defence. The attacker needs no permission; whether unprivileged code can reach each class was not tested.
  Asked whether a broken class could be used to break something else: no route to extra access found in `java.base`, by reading and pattern search, not by an exploit test.

Open DirtyChai items:
  1. Rebuild with the current `System.java`, run tierAI, then decide on committing.
  2. Forgeable raw-address gates (Opus review F1): `MemorySegment.ofArray(new long[]{X}).get(ValueLayout.ADDRESS, 0)` and `ADDRESS.withTargetLayout(JAVA_LONG)` reach any address without `NativeMemoryPermission`. No fix, no test.
  3. Fable F2, F5 and N5 above.
  4. `TODO.md` has no entry for the lookup work, and its sentence "4 of 9 failed" has the counts reversed (4 passed, 5 failed). The operator said "Not now" to updating it.
  5. Human-owned, not rechecked today: M27+7-002 (`UnixSecureDirectoryStream.move`, null target), the rubric amendments, the CR byte in `UnixSystem.java`; also a stray CR in `SymbolLookup.java` and the four `.TMP` files.
  6. The question "We could remove the use of ProtectionDomainKey?" was answered with advice and has had no decision.

Register: RL-DIRTYCHAI-0028 and the four UPMERGE entries are written in the local clone `E:\Claude`; `sync` was not run after booking them, so they are not pushed.
  `git pull` there is blocked by another session's local edits to the LATTICE and JGDMS logs; `claim_register.py sync` reported the sources already matched `origin/master` before booking.

What I did NOT check:
  The three JGDMS items by executing anything; the JGDMS code listed as not read in the fix list.
  The current `System.java` in a built image; any tierAI run after the pasted one; Linux with the startup change; macOS at all.
  That the polpAudit-recorded grants cover the new privileged blocks (Opus review F7).

Agents this window: Fable reviewer `aca12e4860aec7d68` and its helper `a5ee5f2fb747738c8`. None left running.
  Earlier windows' agents are in the two older handovers.

<!-- HISTORY-BELOW: kept as written -->

## Operator's words this window (verbatim, 2026-12-10)

"makeWindowsLookup is called by makeSystemLookup which uses a doPrivileged call?"
"So what is the point of the permission check?"
"Is it a security risk?"
"should I add the guard to the find method?"
"Can you review my changes?"
"I added a doPrivileged inside libraryName, is it better to get the name early, as per your suggestion, or lazily, when needed?"
  Answered: early is tidier; the lazy version works. The operator kept it.
"Yes, run it" (the blind Fable review)
"Yes, run them" (the lookup tests on Linux)
"After reading the review agent's report, I decided to initialize MemorySegment and Linker.nativeLinker().defaultLookup() early during jvm startup prior to SM loading."
"Just note the test can fail when the machine is busy."
"What other classes also have issues with initialization?"
"Does the attacker need access to system properties to effect the stack overflow?"
"Can we make the methods idempotent?"
  Answered: idempotence alone does not help, because the JVM never reruns a static initialiser.
"Can any of these be used as a gadget to break something else?"
"Yes, check JGDMS"
"You have permission to use it" (the refused scan script; it was refused again)
"Not now" (fixing `ClassLoading`)
"Document the three items that need fixing, we need to prepare our handover for the next session."

## Where things are

Scratch, session temp (may be cleaned), under `C:\Users\peter\AppData\Local\Temp\claude\1e1178e5113a78e2\94aeb4c7-5d51-45df-883a-5e7960ab69c6\scratchpad\`:
  `startup\` (all-permission policy, control `System.class` without the eager-init lines), `clinit\` (probes `Poison.java`, `Denied.java`), `fable-lookup-review\`, `jgdms-catch\`.
Linux box `user@10.1.1.22`: scratch `~/claude-scratch-dirtychai-20261208` (operator: "Keep it"); never touch `~/GitHub/DirtyChai`.
Transcript: `C:\Users\peter\.claude\projects\C--Users-peter-Documents-GitHub-DirtyChai\94aeb4c7-5d51-45df-883a-5e7960ab69c6.jsonl`.
