<!-- CLAIM-HEADER (edit in place; body is append-only)
GOVERNING STATE: E:\Claude\claim_register\rulings\DIRTYCHAI\INDEX.md  (this file's rulings: RL-DIRTYCHAI-0024, RL-DIRTYCHAI-0025, RL-DIRTYCHAI-0026, RL-DIRTYCHAI-0027); no hypotheses booked
LATEST ADDENDUM: Addendum 1, 2026-12-08 at heading "Addendum 1, 2026-12-08 (governs the body where they differ)"
SUPERSEDED BY: HANDOVER-ffm-lookup-permissions-2026-12-09.md (for current state; this file keeps the recovery record and dead ends)
FASTEST-AGEING SECTION: "CURRENT STATE" - the operator is editing SecurityPolicyWriter.java and TODO.md in the DirtyChai working tree; re-read the disk (git status, git diff) before acting on it
-->

# Handover: DirtyChai "Authorization changes in upstream merge" session (polpAudit ordering and queue review), 2026-12-08

**RECONSTRUCTED.** The session was auto-compacted before a handover was written. This file was rebuilt from the session
transcript on disk after that compaction, not from the live context. Transcript: 
`C:\Users\peter\.claude\projects\C--Users-peter-Documents-GitHub-DirtyChai\94aeb4c7-5d51-45df-883a-5e7960ab69c6.jsonl`
(6,793,131 bytes at 17:31 +1000 on 2026-12-08; 6,812,571 bytes when copied at 17:32; it keeps growing). Working copy:
`J:\claude-recovery-2026-12-08\transcript.jsonl` (6,812,571 bytes, 1,847 lines, byte-identical to the original at copy time).
Author: Claude (claude-sonnet-5-5), session id 94aeb4c7-5d51-45df-883a-5e7960ab69c6.

Recovery record, all under `J:\claude-recovery-2026-12-08\`:
- `EXTRACTION.md` (42 KB): all 28 operator messages verbatim, rulings, work products, numbers, dead ends. Producer: Sonnet 5.5, agent a7a1be4a5069272b5 (first line named claude-sonnet-5-5).
- `REVIEW.md`: independent review of that extraction. Reviewer: Opus 5.5, agent ab059509fb54dd9c3 (first line named claude-opus-5-5), with Sonnet helpers a23c0564c2b79ad92 (tabulated every SecurityPolicyWriterSocketTest run) and ad79ddd530280b6e7 (tabulated asks and operator-message context). Verdict: facts and numbers sound; 7 errors (4 trivial), 5 rulings read too strongly or weakly, 11 omissions. All corrections are folded into this file.
- My own checks: 11 operator quotes and about 20 figures re-checked against their transcript lines; the disk claims (git status, file sizes, the skip-list code) re-checked.

**NOT RECOVERED / NOT CHECKED:**
- The tool results of the first merge-assessment scans (the diff and delta scans early in the session) were read only through the assistant's own summaries.
- Everything on the Linux box `user@10.1.1.22` (no SSH was used in the recovery): the scratch directories, their contents and whether `~/claude-scratch-dirtychai-20261207` is really gone.
- The "M1 policy-side flip passes" result for `SymbolLookupPlumbingPermissionTest` appears only in a compaction summary, with no primary result line.
- Which indentation the operator chose for the added lines in `UnixSystem.java` (readable from commit `40652fa04dc`).
- How this session relates to the PlatformBind register scope (the `platformbind-session-and-register-scope` memory note); I booked nothing under PLATFORMBIND.
- How often two distinct protection domains collide on hash code in practice (see CURRENT STATE, item 3); that needs a build.

## TRIGGERS

BEFORE advising on or testing the `SecurityPolicyWriter` queue code: read `DomainPermissionTuple.compareTo` for a unique per-domain tie-break; with a skip-list set, `compareTo == 0` silently drops the tuple, and `perms.add(p)` has already marked it seen.
BEFORE writing or editing any file under `src/` or an existing human-authored test in DirtyChai: stop, since DirtyChai code is human-authored (advise only); only NEW Zone T tests under `test/jdk/ai/` with an `@author` tag naming the model are allowed.
BEFORE citing `default.policy` as a mitigation, or recommending the doPrivileged form that names exact permissions: don't; see RL-DIRTYCHAI-0024 and RL-DIRTYCHAI-0026.
BEFORE quoting how often `SecurityPolicyWriterSocketTest` failed on the old Linux image: the logged results are 4 passes and 5 failures in 9 runs, not the 5 and 4 written in TODO.md.
BEFORE deleting anything under `~/claude-scratch-dirtychai-20261208` on the Linux box: ask; the operator said "Keep it".

## CURRENT STATE

AS-OF: 2026-12-08 17:56

1. **Task thread.** Phase-2 security-impact assessment of upstream merge `jdk-27+7` for DirtyChai (merge `5f1e0c1bd42`, delta `6165daf03c8` to `62c7e9aefd4`). It produced findings M27+7-001 (UnixSystem FFM), M27+7-002 (`UnixSecureDirectoryStream.move` with a null target) and M27+7-003 (SymbolLookup lambdas), three Zone T tests, a review of the operator's `UnixSystem.java` holder-pattern fix, a Linux rebuild, a bisect that showed `SecurityPolicyWriterSocketTest` is flaky and not a merge regression, then an investigation of why polpAudit's output is non-deterministic, a Zone T test for it, and a review of the operator's queue fix.
2. **Cause found.** polpAudit (`SecurityPolicyWriter`) audits under an empty policy, so `SocketPermission.inRange` never runs during the workload. The writer's own pass initialises `SocketPermission$EphemeralRange`, which reads `jdk.net.ephemeralPortRange.low` and `.high`. That read lands in the map being iterated; `ConcurrentHashMap` iteration is weakly consistent, so the entry is sometimes never written (which entries survive depends on the code-source URI hash, so on the classes-directory path). The written policy then fails at deployment with `ExceptionInInitializerError` caused by `AccessControlException`. Recursion was ruled out by instrumentation. The extra grants for `sun.net.InetAddressCachePolicy` and `java.net.InetAddress` are lost in every run on the unmodified writer, and a queue version that works now writes them.
3. **The operator's queue fix, as it stands on disk.** `src/java.base/share/classes/au/zeus/jdk/authorization/tool/SecurityPolicyWriter.java` (uncommitted, 40,552 bytes) now uses `ConcurrentSkipListSet<DomainPermissionTuple> permissionQueue` drained with `pollFirst()` plus a one-tuple lookahead, and `compareTo` compares hash codes with `<` and `>` (the int-subtraction bug is gone). It has NO unique per-domain tie-break: if two distinct domains have equal hash codes and an equal permission, `compareTo` returns 0, `permissionQueue.add` returns false, nothing checks it, and the permission is never written. `import java.util.concurrent.PriorityBlockingQueue` is now unused. This file was NOT built or tested after the skip-list change.
4. **Test status.** `test/jdk/ai/au/zeus/jdk/authorization/tool/SecurityPolicyWriterIterationTest.java` (new, Zone T, 17,947 bytes, untracked). Checks 16 differently named class directories; each written policy must contain both `PropertyPermission` reads in the `jrt:/java.base/java.net.SocketPermission` grant. Results on Linux x86_64 (jtreg, `--patch-module`): unmodified writer 1 of 16 and 2 of 16 policies had both reads; scratch fixpoint control 16 of 16 twice; operator's PriorityBlockingQueue file as it stood 3 failing runs (6, 18, 24 failures); the same file with only `Integer.compare` in a scratch copy 16 of 16 twice. The skip-list version has NOT been run.
5. **Repo state.** DirtyChai `trunk` HEAD `c4cce7f48fa`; uncommitted: `TODO.md` (a 14-line "Test written (Zone T, 2026-12-08)" paragraph), `SecurityPolicyWriter.java` (operator's), and the untracked test. The assistant made no commit, branch or PR. `TODO.md` section 7 is already in HEAD (operator's commit `b46982106a2`). JGDMS docs repo HEAD `404032f65`; this handover is uncommitted.
6. **Known wrong text in the repo.** `TODO.md` line 422 (committed in `b46982106a2`) says the same test "failed 4 of 9 runs and passed 5". The logged results give 4 passes and 5 failures. The conclusion (about 50/50, not a merge regression) stands; the line is the operator's to correct.
7. **tierAI is red by design.** Of its 3 failures on the rebuilt Linux image, `SymbolLookupPlumbingPermissionTest` and `SecureDirectoryStreamMoveCwdTest` are expected-red until the human fixes for M27+7-003 and M27+7-002 land; `SecurityPolicyWriterSocketTest` fails intermittently because of the polpAudit loss. CLAUDE.md says the group is expected to be green.
8. **Linux box.** Mechanics: `ssh -o BatchMode=yes user@10.1.1.22` works with a key; image `~/GitHub/DirtyChai/build/linux-x86_64-server-release/images/jdk` (built 2026-11-16 from `76ecc4f367f`, before the merge; never modified); jtreg at `/usr/share/jtreg/bin/jtreg`. `~/claude-scratch-dirtychai-20261207` was deleted at the operator's "Yes, delete it". `~/claude-scratch-dirtychai-20261208` is KEPT; it holds the instrumented writer, the M1 mutation, the test tree and results, and (created after "Keep it") `src_q/out_q`, `src_qd/out_qd`, `src_qf/out_qf` (comparator fixed) and `src_u/out_u` (operator's PriorityBlockingQueue file as it stood), plus `/tmp/dbg-*` files outside it.

## Rulings and decisions (operator's own words)

Booked in the register: RL-DIRTYCHAI-0024 (default.policy obsolete; polpAudit determines deployment policy; no AllPermission), RL-DIRTYCHAI-0025 (permission checks stay in java.base; code that needs the permissions uses doPrivileged), RL-DIRTYCHAI-0026 (plain doPrivileged preferred over the exact-permission form), RL-DIRTYCHAI-0027 (non-blocking priority queue required; ConcurrentLinkedQueue declined). Verbatim words:

- "Note that default.policy is obsolete, polpAudit will be used to determine policy during deployment, additionally AllPermission won't be included in an deployed policy"
- "Those permission checks are supposed to be in java.base, the code that needs the permissions should use doPrivileged"
- "The rubric still prefers the form that names the exact permissions. - I prefer not to use this form, as these are static permission and can potentially cause blocking permission checks.  I prefer to allow polpAudit to determine the permissions at deployment."
- "I fixed the comparator bug.  ConcurrentLinkedQueue would require building a new map with domains and permissions, since it doesn't order the elements.  What I need is a non blocking priority queue."

Not booked, but stated by the operator and still in force as working practice:
- "I've tried to minimise changes so upstream changes are more likely to patch." (keep divergence from upstream small; advice should honour it)
- "I've decided to use the holder pattern, I'm trying to recall how to initialize the holder class from a static method wrapped in a doPrivileged call." (UnixSystem uses a holder class; the nested-class and single-doPrivileged details come from the reviewed code, not his words)
- "Yes, delete it" (the 20261207 scratch directory on the Linux box) and "Keep it" (the 20261208 one).
- Go-aheads, not design rulings: "Yes, draft the tests", "Update the punch-list in TODO.md" (the assistant read it as a new section 7; the operator did not object), "You can log into the linux box if you like." with "The IP address is 10.1.1.22" and "user@10.1.1.22", "Start the full rebuild on the Linux box", "Yes, bisect", "Yes, investigate", "You can log in again, instrument and rebuild if you like?", "Yes, write the Zone T test".
- A proposal, superseded by action: "So we should check the map size before iteration, then again after iteration, and if it's changed, iterate again." He then asked: "Another option might be to remove entry's from the map as they're iterated?  Or should we use a queue instead?" and built a queue; no words accept or reject the first proposal.

All 28 operator messages, verbatim and in order, are in `J:\claude-recovery-2026-12-08\EXTRACTION.md`, section a. The last operator message is the pasted recovery protocol that prompted this file.

## Open items, in order

1. The operator decides whether to add a unique per-domain tie-break to the skip-list set (advice given: a first-seen sequence number kept in a `ConcurrentHashMap<ProtectionDomain,Long>` with an `AtomicLong`, ordering by that number then permission; keep the `perms.add(p)` gate so a polled tuple is not re-queued). The assistant's last advice contradicted itself ("compareTo can stay as it is" and then "add a tie-break"); the second is the correct one.
2. Offered and unanswered: rerun `SecurityPolicyWriterIterationTest` on the Linux box against the skip-list version, the same way as before (copy the CR-stripped file to `src_*`, compile with `--patch-module java.base`, run jtreg with `-vmoption:--patch-module=`). Also `SecurityPolicyWriterSocketTest` and the other writer tests have never been run against any queue version.
3. Design constraints given for any writer fix (still apply): count permissions, not map size; settle to a fixpoint first, then write once; bound the passes and log at ERROR if they do not converge (HC-2). Option (b), hard-coding the two reads for a `java.net.SocketPermission` grant, would remove the dependence on the writer's incidental first use of `SocketPermission$EphemeralRange`. With a write-as-you-go design, late permissions produce a second grant block for a codebase already written.
4. The operator fixes the TODO.md line 422 split.
5. Human-owned and not done: the writer fix itself; M27+7-002 (destination `checkWrite` resolved against the cwd when the target is null; a naive null guard is a hole); M27+7-003 (`doPrivileged` around only `ofAddress`/`reinterpret` in the three lookup lambdas); a stray CR byte and a fully-qualified `PrivilegedAction` in `UnixSystem.java`; rubric amendments (`MERGE_SECURITY_ASSESSMENT_RUBRIC.md` sections 2, 4, 6 and 3a) which the assistant offered and the operator has not taken up. The rubric is a repository-root developer doc on the CLAUDE.md exemption list, not a governing document.
6. Unchecked: whether the `InetAddressCachePolicy`/`InetAddress` grants are required by a deployed policy; the port-subsumption behaviour (a recorded in-range exact listen port already implied by `localhost:0` is dropped from the written policy); the test has only run on Linux x86_64, never on Windows or macOS, never in the repo's own jtreg tree or via `make test TEST=tierAI`.

## Corrections to earlier statements in this session

- The assistant said the rubric was unamended because it is a governing document; wrong. The rubric is on the exemption list; it is unamended because the offer was not taken up.
- The assistant said "hash ties ... harmless, since it only splits a block"; true for the heap, false for a set (see CURRENT STATE, item 3).
- The assistant's replay was once described as "the oracle that the reads are required"; wrong, the replay passed in some directories lacking the reads. The content check is primary.
- The assistant wrote 5 passes and 4 failures for the old Linux image; the logged figures are 4 and 5.
- The extraction said the assistant "objected" to the map-size proposal; its reply actually opened "That would fix this instance, but I'd change three things before you write it", i.e. agreement with three modifications (item 3 of the open items).

## Dead ends, so they are not repeated

Recursion as the cause (ruled out by instrumentation); a bisect for the SocketTest failure (the "good" commit also fails; premise invalid); patching individual classes into the old image (compiled all of java.base, abandoned); a replay that listened on port 0 only (never reached `inRange`; passed even without the reads); a replay on ports above the host ephemeral range (denied, a test defect); jtreg in a sparse tree needs `TEST.ROOT` and an empty `TEST.groups`, with `external.lib.roots=../../` for `/test/lib`; a heredoc Bash for the M2 mutation was denied and was redone with `sed` and `javac --patch-module`.

## Related

Memory: `C:\Users\peter\.claude\projects\C--Users-peter-Documents-GitHub-DirtyChai\memory\` (notes `dirtychai-human-authored-code`, `default-policy-obsolete-polpaudit`, `model-budget-sonnet-first`, and the new `polpaudit-queue-review-session-2026-12-08`). Earlier handover for the same repo: `HANDOVER-platformbind-2026-11-28.md`.

## Addendum 1, 2026-12-08 (governs the body where they differ)

This handover was committed to the JGDMS `trunk` as `412831510` at the operator's request ("Please commit your handover"); it is no longer uncommitted, and the JGDMS docs repo HEAD named in CURRENT STATE has moved on. Not pushed. Nothing else in this handover changed.
