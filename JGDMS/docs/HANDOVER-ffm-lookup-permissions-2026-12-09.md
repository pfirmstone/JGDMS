<!-- CLAIM-HEADER (edit in place; body is append-only)
GOVERNING STATE: E:\Claude\claim_register\rulings\DIRTYCHAI\INDEX.md  (this file's rulings: RL-DIRTYCHAI-0024, RL-DIRTYCHAI-0025, RL-DIRTYCHAI-0026, RL-DIRTYCHAI-0027); no hypotheses booked
LATEST ADDENDUM: none
SUPERSEDED BY: HANDOVER-ffm-lookup-and-fallbacks-2026-12-10.md (for current state)
FASTEST-AGEING SECTION: "CURRENT STATE" - the operator is editing SecurityPolicyWriter.java, SymbolLookup.java, SystemLookup.java and MemorySegment.java in the DirtyChai working tree; re-read the disk (git status, git diff) before acting on it
BOUNDED BY: C:\Users\peter\Documents\GitHub\DirtyChai\CLAUDE.md; C:\Users\peter\Documents\GitHub\DirtyChai\AI_POLICY.md
-->

# Handover: DirtyChai "Authorization changes in upstream merge" session, second part (FFM symbol lookups, polpAudit queue), 2026-12-09

Author: Claude (claude-sonnet-5-5), session 94aeb4c7-5d51-45df-883a-5e7960ab69c6. It continues
`HANDOVER-polpaudit-queue-review-2026-12-08.md` (same folder), which this file supersedes for current state; read its
"Recovery record" and "Dead ends" sections for the earlier window. The earlier handover was reconstructed after a compaction;
this one was written by the live session.

## CURRENT STATE

AS-OF: 2026-12-09 18:45

TRIGGERS:
BEFORE advising on or testing the polpAudit queue in `SecurityPolicyWriter.java`: read `DomainPermissionTuple.compareTo` (id must be the LAST key, compared with `Integer.compare`; a set drops a tuple whose `compareTo` is 0).
BEFORE trusting a Windows test result for `SystemLookup` or `MemorySegment`: compare `build/windows-x86_64-server-release/jdk/modules/java.base/**/<Class>.class` mtime with the source mtime; the build skipped a newer `SystemLookup.java` twice, so `touch` it and rebuild.
BEFORE saying an operator edit "compiles": run `javac --patch-module java.base=<dir>` on it; `MemorySegment.java` (saved 17:47) lacked imports and `SystemLookup.java` once lacked a `return` after the operator said both were fixed.
BEFORE writing or editing any file under `src/` or an existing human-authored test: stop (advise only, `CLAUDE.md`); only NEW tests under `test/jdk/ai/` with an `@author` tag naming the model, shown to fail when their invariant is broken.
BEFORE touching the Linux box `user@10.1.1.22`: it was unreachable for a while on 2026-12-09, so test `ssh -o BatchMode=yes -o ConnectTimeout=10 user@10.1.1.22 true` first; never touch `~/GitHub/DirtyChai`, and keep `~/claude-scratch-dirtychai-20261208` (operator: "Keep it").

Working tree, DirtyChai `trunk` HEAD `c4cce7f48fa`, nothing committed by the assistant; all edits below are the operator's except the test files and `TODO.md` lines.
  Source: `git status --short` and `git diff --stat` at 2026-12-09 18:20 local (5 files, 123 insertions, 41 deletions).
  Modified: `SecurityPolicyWriter.java`, `SymbolLookup.java`, `SystemLookup.java`, `MemorySegment.java`, `TODO.md` (the 14 TODO lines are the assistant's).
  Untracked: six Zone T tests (listed below) and three `*~RF*.TMP` editor files next to `SymbolLookup.java` and `SystemLookup.java`.

The operator's FFM lookup change for finding M27+7-003 is in place in `SymbolLookup.java` and `SystemLookup.java` and passes its tests on a patched image.
  Content: `doPrivileged` around only `MemorySegment.ofAddress` and `.reinterpret` after the `NativeInvocationPermission` check, in `loaderLookup`, `libraryLookup` and `SystemLookup.lookup`; the Windows `funcs` reinterpret result is kept; `makeSystemLookup()` runs its body in `doPrivileged` and rethrows `SecurityException`; `libraryLookup` reads the session once and reinterprets against `session.asArena()`; `loaderLookup` uses `MemorySessionImpl.GLOBAL_SESSION.asArena()` instead of `Arena.global()`.
  Population and scoring: the six foreign tests below, Windows x64, `jtreg` with `--patch-module=java.base=<classes compiled from the working-tree SymbolLookup.java and SystemLookup.java>` over the image of 2026-12-09 16:15, 2026-12-09 18:35 local; scoring is `Test results: passed: N`.
  Result: all six passed. `MemorySegment.java` was excluded because it does not compile (next item).

`MemorySegment.java` as saved at 2026-12-09 17:47 does not compile.
  Evidence: `javac --patch-module` error "cannot find symbol class PrivilegedAction" at the new `NULL = AccessController.doPrivileged(new PrivilegedAction<MemorySegment>(){...})`, at 2026-12-09 18:30 local; the file has no `java.security` import.
  The operator's message of 2026-12-09 08:21 UTC says "I've fixed MemorySegment.NULL initialisation on a denied stack." The edit exists; the fix has not been compiled or tested by the assistant. No test exists for it (review test 7).

The Windows image is stale for the two latest operator edits.
  Source: `build/windows-x86_64-server-release/images/jdk/lib/modules` mtime 2026-12-09 16:15 against `SymbolLookup.java` 17:45 and `MemorySegment.java` 17:47.
  Consequence: the last full tierAI run (14:41 local: passed 37, did not meet platform requirements 2, failed 0) predates `SymbolLookupFirstTouchTest` and `SymbolLookupLoaderLookupFactoryTest` and the `loaderLookup` change. A tierAI run on the stale image fails `SymbolLookupLoaderLookupFactoryTest` (2 of 4).

Test files written this window (all untracked, Zone T, `@author Claude Sonnet 5.5 (claude-sonnet-5-5)`), in `test/jdk/ai/java/lang/foreign/` unless stated:
  `SymbolLookupGuardStaysOnCallerStackTest`: 6 checks, `NativeInvocationPermission` withheld must be denied at `find()` for all three lookups. Mutants with the check moved inside the privileged action fail 1 of 6 each (3 mutants).
  `SymbolLookupRawAddressNotViralTest`: warm 10 of 10 on Windows (8 elsewhere) and cold 2 of 2; the unmodified image gave warm 5 of 8 and cold 0 of 2; each of the four sites reverted separately fails.
  `SymbolLookupHostileArenaLifetimeTest`: 3 checks; HEAD sources 1 of 3, wrap with `libArena` read twice 1 of 3 (twice), resolve-once 3 of 3 (twice).
  `SymbolLookupFirstTouchTest`: 2 checks per run, two runs; HEAD 0 of 2 (empty lookup), working tree 2 of 2, wrapper removed 0 of 2 (`ExceptionInInitializerError`). Linux passes 2 of 2 as a control (the defect is Windows only).
  `SymbolLookupLoaderLookupFactoryTest`: 4 checks; `Arena.global()` in the factory 2 of 4, working tree 4 of 4, `doPrivileged(Arena.global())` 4 of 4, "global-arena" check deleted from `Arena.global()` 3 of 4.
  `test/jdk/ai/au/zeus/jdk/authorization/tool/SecurityPolicyWriterIterationTest.java`: 16 differently named class directories; unmodified writer 1 of 16 and 2 of 16 policies have both `jdk.net.ephemeralPortRange` reads, scratch fixpoint 16 of 16, operator's current queue 16 of 16 (Linux, three runs) and passed in the Windows tierAI runs.
  Source for every row: the OBSERVED notes in each test header; scoring is the test's own "N of M checks passed" line, and "Test results: passed: N" from jtreg.

The polpAudit queue in `SecurityPolicyWriter.java` is a `ConcurrentSkipListSet<DomainPermissionTuple>` drained with `pollFirst()` and a one-tuple lookahead.
  Ordering: domain hash code (`<`, `>`), then `PermissionComparator`, then a per-tuple `AtomicInteger` id compared with `Integer.compare`; the per-domain `perms.add(p)` gate still decides what is queued.
  Residual: two distinct domains with equal hash codes and equal permissions interleave and split their grants into extra blocks (correct, not minimal); the unused import `PriorityBlockingQueue` may remain.
  Not tested: a test that forces two colliding `ProtectionDomainKey` hashes.

Open items, in the order they bite:
  1. The Windows fallback symbols (`printf`, `sscanf`, `gmtime` and the rest of `WindowsFallbackSymbols`) have no `NativeInvocationPermission` check: advised, not implemented, no test written. Advice given: check on the live stack in the fallback branch of `makeWindowsLookup`, with the name of the `ucrtbase` library (`NativeLibrary.name()`, the real path), only for names where `WindowsFallbackSymbols.valueOfOrNull(name) != null`. Offered, unanswered: add a Windows `printf` probe to `SymbolLookupGuardStaysOnCallerStackTest`.
  2. The forgeable raw-address gates (review finding F1): `MemorySegment.ofArray(new long[]{X}).get(ValueLayout.ADDRESS, 0)` and `ADDRESS.withTargetLayout(JAVA_LONG)` create native segments of any address and size with no `NativeMemoryPermission` check. Executed by the Opus reviewer, no fix, no test. Review tests 6 and 7 are unwritten.
  3. Rebuild Windows (`touch` `SystemLookup.java`, `SymbolLookup.java`, `MemorySegment.java`), fix the `MemorySegment.java` imports, then run the full tierAI group. Run the six foreign tests and `SecurityPolicyWriterIterationTest` on the Linux box with the new sources (last Linux run: `SymbolLookup` and `SystemLookup` only, with a scratch `return`).
  4. Standing ruling (global CLAUDE.md): code that is itself a security control gets a Fable review in addition to the usual one, blind to it. Not dispatched for the final lookup change.
  5. `TODO.md` has no entry for the M27+7-003 fix or the new tests; its line 422 (committed in `b46982106a2`) says 4 of 9 failed and 5 passed, and the logged results are 4 passes and 5 failures.
  6. Human-owned and not done: M27+7-002 (`UnixSecureDirectoryStream.move` with a null target), the rubric amendments, the `UnixSystem.java` CR byte and fully-qualified `PrivilegedAction`.
  7. Undecided: the operator asked "We could remove the use of ProtectionDomainKey?"; advice given (replace it with a small immutable key class, keep its equality; do not use the raw domain or `DomainIdentity`), no answer.

Rulings: RL-DIRTYCHAI-0024 to RL-DIRTYCHAI-0027 were booked from the operator's words in the earlier window (`python -I claim_register.py show RL-DIRTYCHAI-0024`, and 0025 to 0027). Nothing was booked in this window.
  Operator statements this window that were NOT booked, each because it is a proposal, a question or an intention and not a ruling: see the verbatim list below.

What I did NOT check:
  Linux with the newest sources (no `SystemLookup` or `MemorySegment` run since 14:46 local); macOS at all; the `MemorySegment.NULL` fix; any tierAI run after 14:41 local; how often two `ProtectionDomainKey` hashes collide; that the polpAudit-recorded grants for `jrt:/java.base/java.lang.foreign.SymbolLookup` and `jrt:/java.base/jdk.internal.foreign.SystemLookup` cover the new privileged blocks (review finding F7); the Opus census of other `ofAddress` and `reinterpret` callers (`UpcallStubs`, `Binding`, `FallbackLinker`), which was stopped by a classifier refusal.

Agents this window, all read-only, none left running:
  Opus 5.5 `a2c6da6656d31ea61` (type reviewer): security review of the proposed lookup change; its report is relayed in the section below. Helper Sonnet `ab15f4b3800dc6edf` (type mechanic): call-site census, stopped early by a classifier refusal on a Bash write to `/tmp`; partial output in the scratchpad `opus-lookup-review\callsites.md`.
  The earlier window's agents are in the older handover.

<!-- HISTORY-BELOW: kept as written -->

## Operator's words this window (verbatim, UTC timestamps from the transcript)

2026-12-08 08:33 "ProtectionDomain instances don't override Object.hashCode(), so use unique memory address hash's, however DomainIdentity overrides hashcode, so could have a hash collision, I could add the class hashcode, which would prevent any collision between the different classes."
  Answered: the class hash does not help because nearly every queued key is a `ProtectionDomainKey`; identity hashes are not addresses and not unique.
2026-12-08 08:45 "The queue doesn't need to prevent duplicates, so I can just add a unique id to DomainPermissionTuple."
  Implemented by the operator (an `AtomicInteger` id, last in `compareTo`). Not booked: wording is an intention.
2026-12-08 09:11 "We could remove the use of ProtectionDomainKey?"
2026-12-08 10:58 "Can you fix the test failure?" (declined: production source is human-authored; the test is correct to fail)
2026-12-08 11:05 "Ah, so the use of Lambda's is the problem?" (answered: no, the guarded call runs on the caller's stack)
2026-12-08 19:37 "And if I wrap these calls, can malicious code use those methods to bypass authorization checks?"
2026-12-08 19:40 "Please load the JGDMS board review skill, delegate to an Opus agent to review the suggested changes."
2026-12-08 20:25 "Yes, write the tests please"
2026-12-09 03:27 "Add the check" (the Windows `printf` check in `SymbolLookupRawAddressNotViralTest`)
2026-12-09 03:55 "What guard should I add for libArena?" (answer: no permission guard; resolve the session once and reinterpret against `session.asArena()`)
2026-12-09 04:01 "Yes write the test please" (`SymbolLookupHostileArenaLifetimeTest`)
2026-12-09 04:49 "First-touch test"
2026-12-09 06:57 "The loaderLookup() global-arena check. - Do I need to add a guard?" (answer: no; use `MemorySessionImpl.GLOBAL_SESSION.asArena()`; the operator did)
2026-12-09 07:45 "Yes, write the test please" (`SymbolLookupLoaderLookupFactoryTest`)
2026-12-09 08:21 "I've fixed MemorySegment.NULL initialisation on a denied stack." and "What do I need to do for No NativeInvocationPermission check on the Windows fallback symbols (printf and the rest)?"
2026-12-09 08:22 "Please prepare for the next session." with the handover protocol pasted.
  Status reports from the operator, treated as claims and rechecked where possible: "All tests are passing" (2026-12-09 03:26), "I've fixed funcs", "The compile error has been fixed and the tests are passing" (04:43), "It's been rebuilt" (06:20), "I've fixed the return statement".

## Opus security review of the proposed lookup change (relayed from its report; the report is not on disk)

Verdict as given: ship the four wrap sites with one change (site 2, the caller-supplied `Arena`); the change alone does not fix the viral problem.
  F1 (pre-existing, executed): forged raw-address segments, see open item 2.
  F2 (pre-existing, Windows, executed): fallback symbols have no `NativeInvocationPermission` check, see open item 1.
  F3 (introduced at site 2, executed): hostile `Arena` lifetime break; fixed by the operator; covered by `SymbolLookupHostileArenaLifetimeTest`.
  F4 (not fixed by the first wrap, executed): swallowed `SecurityException` in `makeSystemLookup`; fixed by the operator; covered by `SymbolLookupFirstTouchTest`.
  F5 (pre-existing, executed): `MemorySegment.NULL = ofAddress(0L)` runs a checked call during interface initialisation; the operator's edit is not compiled (see CURRENT STATE).
  F6 (executed): `loaderLookup()` required "global-arena" from its caller; fixed by the operator; covered by `SymbolLookupLoaderLookupFactoryTest`.
  F7 (code-traced): plain `doPrivileged` runs under a per-class `DomainIdentity`, so the deployed polpAudit policy must grant `jrt:/java.base/java.lang.foreign.SymbolLookup` and `jrt:/java.base/jdk.internal.foreign.SystemLookup` the memory permissions; the existing tests grant everything to non-application domains and cannot see a missing grant.
  The lookups' per-library check stays on the live stack; the privileged blocks hold only the `ofAddress` and `reinterpret` calls.

## Where things are

Scratch, session temp (may be cleaned): `C:\Users\peter\AppData\Local\Temp\claude\1e1178e5113a78e2\94aeb4c7-5d51-45df-883a-5e7960ab69c6\scratchpad\zt\` (generator `gen.py`, runner `run.sh`, variant source and class trees under `v\`, one `w_*` jtreg work directory per run) and `...\scratchpad\opus-lookup-review\` (the reviewer's probes and prototype).
  Linux scratch: `~/claude-scratch-dirtychai-20261208` on `user@10.1.1.22` (`src_l`, `src_l2`, `src_l3` and their `out_*` directories hold working-tree copies compiled with `--patch-module`; `tree/test/jdk/ai/...` holds the tests; `w_L*` and `w_ft*` hold results).
  Transcript: `C:\Users\peter\.claude\projects\C--Users-peter-Documents-GitHub-DirtyChai\94aeb4c7-5d51-45df-883a-5e7960ab69c6.jsonl`; recovery copy and extraction under `J:\claude-recovery-2026-12-08\`.
  Run recipe on Windows: `jtreg -jdk:<image> -vmoption:--patch-module=java.base=<out> -w:<work> -r:<report> <test>.java` with jtreg at `C:\Users\peter\Documents\GitHub\jtreg\bin\jtreg`.
