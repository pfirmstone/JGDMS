<!-- CLAIM-HEADER (edit in place; body is append-only)
GOVERNING STATE: E:\Claude\claim_register\hypotheses\PLATFORMBIND\INDEX.md  (this file's claims: CL-PLATFORMBIND-0001 to CL-PLATFORMBIND-0018); rulings: rulings\JGDMS\INDEX.md (RL-JGDMS-0236, RL-JGDMS-0250, RL-JGDMS-0251, RL-JGDMS-0252), rulings\DIRTYCHAI\INDEX.md (RL-DIRTYCHAI-0018 to RL-DIRTYCHAI-0022; also RL-DIRTYCHAI-0002, RL-DIRTYCHAI-0004, RL-DIRTYCHAI-0008, RL-DIRTYCHAI-0012, RL-DIRTYCHAI-0016); related hypotheses: hypotheses\PERMGRANT\INDEX.md (CL-PERMGRANT-0012 to CL-PERMGRANT-0016)
LATEST ADDENDUM: Addendum 1, 2026-11-29 at heading "Addendum 1, 2026-11-29 (governs the body where they differ)"
SUPERSEDED BY: none
FASTEST-AGEING SECTION: "State of the world" - DirtyChai HEAD, the working tree and the peer sessions moved several times in one afternoon; re-read the disk (git log, git status) before acting on it
-->

# Handover: PlatformBind (formerly "tierAI test failures"), 2026-11-28

Author: Claude (claude-sonnet-5-5), session local_e504d5db-53d5-45db-bead-f425409b44b4. Mailbox nickname `platformbind`, hypothesis scope
PLATFORMBIND, session title "PlatformBind" (renamed 2026-11-28 at the operator's request; noted in
`E:\Claude\mail\platformbind\STATE.md`). The DER session (roster ref 8ae2ef) was told the new name; nobody else was.
DirtyChai policy is advise-only: **no DirtyChai source or test was written**. Nothing here was built. Two things were run:
the AOT experiment (CL-PLATFORMBIND-0001) and read-only commands. Everything else is reading.
Reader: you after compact. Claims live in the register; this file keeps the why, the triggers and the pointers.

## 1. What the session did, in order

1. AOT/CDS test failures in `appcds` (aotCode, aotCache, dynamicArchive): cause and the operator's fixes are in the previous
   handover `HANDOVER-limited-privilege-review-2026-11-27.md` (JGDMS docs) and in DirtyChai history; not repeated here.
2. Design question: how the local SPIFFE process principal should be bound to code. Moved from "stamp at ProtectionDomain
   construction" to "mark at definition, apply at evaluation" (CL-PLATFORMBIND-0012), under the operator rulings
   RL-DIRTYCHAI-0018, RL-DIRTYCHAI-0019, RL-DIRTYCHAI-0020 and RL-DIRTYCHAI-0021.
3. A three-seat blind board review (below), then a relay of its R16j questions to the DER session.
4. Wrap-up: this scope, the five rulings, this file.

## 2. Board review (2026-11-28): who, and what each said (RELAYED from their reports; the reports are not on disk)

| seat | agent id | model (self-reported) | helpers it spawned |
|---|---|---|---|
| Security | a04020121a5b0fa91 | claude-opus-5-5 | a57cc54d1e348b949, aad2c1d4154ac1c39, a375c4b0e8f43f870 (Sonnet) |
| Design/mechanism | a597af169a176ea2a | claude-fable-5-2 | a7669fd45cd1280d0, af96ffefabefeb1ac, a09ae4a1e5fa2e5f7 (Explore, Sonnet requested) |
| Evidence | a0eaa3378be503be4 | claude-sonnet-5-5 | a190064bec1c6a707 (Sonnet) |

All three are single-shot: their reports are their advice, and a follow-up goes to a fresh seat briefed from this file.
Proposals reviewed: P1 evaluation-time union of the local principal; P2 refuse to archive domains carrying principals;
P3 bootstrap SecurityManager then replace; P4 absent principal means deny. Verdicts as the seats gave them:

- P1: Opus reject as stated, accept if recast as mark-at-definition (the wire-reconstructed and null-CodeSource domains would
  gain the local principal); Fable holds with a scope change. Recorded as CL-PLATFORMBIND-0015 (the blanket form) and
  CL-PLATFORMBIND-0012 (the recast form).
- P2: Opus accept with conditions; Fable says alone it only catches a dump made with a live agent. CL-PLATFORMBIND-0013.
- P3: Opus accept with conditions; Fable splits it: bounded trusted initialisation yes, the SM reorder only if still wanted.
  CL-PLATFORMBIND-0014.
- P4: both accept (it is how `PrincipalGrant.implies` already behaves).
- Findings carried as claims: CL-PLATFORMBIND-0002, CL-PLATFORMBIND-0003, CL-PLATFORMBIND-0004, CL-PLATFORMBIND-0005,
  CL-PLATFORMBIND-0006, CL-PLATFORMBIND-0007, CL-PLATFORMBIND-0011.

My own reading: Opus and Fable converge on a per-domain marker and a bounded trusted SPIRE initialisation; they differ only on
whether the SM reorder is needed. The Sonnet census is input, not a verdict.

## 3. The design as it stands (operator-approved in principle; nothing implemented)

- Marker: a DirtyChai-owned final, package-private subclass of ProtectionDomain made only by SecureClassLoader, checked by
  exact class (HC-3). Reason for a subclass, not an edit to `ProtectionDomain.java`: HotSpot types the mirror field as
  `java.security.ProtectionDomain` (`javaClasses.cpp`, macro for `_protection_domain_offset`), and `DomainIdentity` already
  extends it. Only 7 `new ProtectionDomain(` sites exist in java.base (ForkJoinPool 2, Class, Calendar, ClassLoader,
  SecureClassLoader 2; grep count, 2026-11-28).
- The local principal sits in a volatile holder outside ProtectionDomain, pushed by SpiffeCredentialManager; evaluation
  unions it only for marked domains. ProtectionDomain stays immutable (RL-DIRTYCHAI-0020, with RL-DIRTYCHAI-0008).
- Marker must propagate through SubjectDomainCombiner, PolicyOnlySecurityManager and the limited DomainIdentity
  (DigestDomainGrant must read callerDomain); DomainIdentity.equals and hashCode must include it (CL-PLATFORMBIND-0006).
- AOT/CDS: only AOT-linked archives carry domains (mirror copy in `heapShared.cpp`); plain CDS rebuilds them. The operator
  plans Project Leyden in JDK 28 (RL-DIRTYCHAI-0022). Share the code-identity part of a domain, never the platform identity
  (CL-PLATFORMBIND-0002, CL-PLATFORMBIND-0013). The archived digest is only as good as the archive's integrity (R16e needs the
  cache hashed and part of the measured image; JGDMS DESIGN-security.md).

## 4. Open decisions that are the operator's

1. Scope: is the local principal ambient for every domain in the process, or only for locally defined classes? Both seats
   say only the second. Not yet ruled.
2. Which `PrincipalGrant` runs on DirtyChai (java.base's or the jgdms-platform copy), and which `Policy`. The default
   `Policy.setPolicy(new ConcurrentPolicyFile())` was reported removed by the Sonnet seat; check against RL-DIRTYCHAI-0004 and
   CL-PERMGRANT-0015 and CL-PERMGRANT-0016. I did not read that diff.
3. Production OS, SPIRE socket path and who owns it (CL-PLATFORMBIND-0004 and the Opus finding that the agent is unauthenticated:
   updateSubjectInternal validates nothing). SpiffePolicyFile: is it the production policy.
4. Whether the per-class limited DomainIdentity should carry no principals (design note section 13), which means a
   principal-requiring grant never matches a java.base doPrivileged ceiling. RL-DIRTYCHAI-0002 applies.
5. Keep the bootstrap-SM reorder, or only the bounded SPIRE initialisation (CL-PLATFORMBIND-0014).
6. Whether revocation should work: an empty SVID list keeps the old subject, and CombinerSecurityManager caches successes.
7. Which seat is "Atomicder": `E:\Claude\mail\atomicder` and `ATOMICDER_HANDOVER_2026-11-17.md` exist and the scope ATOMICDER
   exists. The operator asked to discuss R16j with Atomicder; I messaged the JERI DER session (8ae2ef) with his approval and
   did not confirm that it is the same seat. No mail was sent to `atomicder`.

## 5. R16j (never compile proxy code), relayed from the DER session

CL-PLATFORMBIND-0008 and CL-PLATFORMBIND-0007 carry the findings. Open requirement for the HotSpot side, operator-written:
the inlining decision must test the callee's holder loader; set the mark in the loader constructor; secure by default for
loaders made through unmarked paths, or mark per code source at defineClass. `Security.markInconclusiveProxyClassLoader` is
public static with no permission check (the DER session's reading, not verified by me). JDK-side paths (serialization
constructor, lambdas) were read by the DER session and found not to define classes in another loader; also not verified by me.

## 6. Triggers (read these before acting; they are the part you would not re-derive)

- BEFORE saying something fails closed, list every other holder of the object (other processes, archives, caches). I called
  the AOT case fail-closed until the operator pointed at processes with different SPIFFE IDs sharing one cache.
- BEFORE changing what a shared core method returns over time (getPrincipals, equals, hashCode), check the operator's
  immutability rulings (RL-DIRTYCHAI-0008, RL-DIRTYCHAI-0020). I proposed read-time prepending and had to withdraw it.
- BEFORE answering a question with the word "share" in it, ask which noun is shared (the type with upstream, domain instances,
  or the archive file). I guessed the wrong one.
- BEFORE re-running a command to see its error, check it is not the production writer. A diagnostic re-run of a register
  `new` appended a duplicate (CL-PLATFORMBIND-0009 duplicates CL-PLATFORMBIND-0008; the log carries the correction).
- BEFORE quoting a peer's citation, label it RELAYED and say whether you read the line.
- BEFORE repeating a brief's "uncommitted" or "HEAD", re-read git: the HotSpot signature change I called uncommitted was in HEAD.
- BEFORE sending to a name, check ListAgents and `E:\Claude\mail` for the exact seat; "Atomicder" was a mail seat, not a session.

My own errors this session, counted by me from re-reading the conversation and NOT cross-checked by another model: 8
(fail-closed AOT claim; stale "uncommitted"; lambda path described as app/platform only; read-time prepend; blanket union;
"share" read wrongly; privileged code described as "unlimited" against RL-DIRTYCHAI-0002; duplicate register entry).

## 7. State of the world (AS-OF 2026-11-28 22:49 +1000; the fastest-ageing section)

- DirtyChai HEAD `a10e9857329` (2026-11-28 18:05 +1000, "Update AI_POLICY_AMENDMENT_DRAFT.md"). `git status --short` showed two
  modified files: AI_POLICY_AMENDMENT_DRAFT.md and test/jdk/com/sun/crypto/provider/Cipher/AES/TestAESCiphers/testAES.policy.
  The AOT fixes (KeepAliveCache holder, AOTMapReader lambda skip, HotSpot getProtectionDomain signature) are committed.
- CDS/AOT test runs by the operator, all with 0 failures: appcds/aotCode 2 of 2; dynamicArchive 63 pass 1 skip;
  aotCache 22 pass 2 skip (24 total); AOTMapTest 2 of 2. The 3 skips were not examined.
- The pre-#234 worktree comparison was abandoned and the worktree removed; it never answered whether #234 introduced the
  startup lambda proxies.
- The mailbox watcher is NOT armed (no mail has been sent to `platformbind`). If you expect mail, arm it per the mailbox skill.

## 8. On-disk recordings

| what | where |
|---|---|
| register scope | `E:\Claude\claim_register\hypotheses\PLATFORMBIND\` (LOG.tsv is the source; INDEX.md generated) |
| rulings | `E:\Claude\claim_register\rulings\DIRTYCHAI\` |
| mailbox and rename note | `E:\Claude\mail\platformbind\STATE.md` |
| AOT experiment (hello.jar, hello.aot) | `C:\Users\peter\AppData\Local\Temp\claude\1e1178e5113a78e2\a5b3b202-8215-414b-98e7-070d5975705a\scratchpad\aotpd\` |
| register driver (all entries, verbatim text) | same scratchpad, `register_platformbind.py` (do not re-run: it appends) |
| board dispatch log | same scratchpad, `board-review-agents-2026-11-28.md` |
| startup class-load logs | `C:\Users\peter\AppData\Local\Temp\cl-default.log`, `cl-sm.log` (all java.base classes; no platform/app-module class loads at startup) |
| previous handover | `C:\Users\peter\Documents\GitHub\JGDMS\JGDMS\docs\HANDOVER-limited-privilege-review-2026-11-27.md` |
| R16j design | `C:\Users\peter\Documents\GitHub\JGDMS\JGDMS\docs\relay-isolation\DESIGN-security.md` (R16j) and `HANDOVER-relay-case-2026-11-22.md` |

## 9. Next step from this seat

Fable's step 0, the cheapest thing that settles CL-PLATFORMBIND-0002: build a stub SPIRE agent in scratch space (not in the
repo), dump an AOT cache while it serves identity X, run under identity Y, and print getPrincipals() of an AOT-linked class.
Then the Zone T tests the board listed, written only after the operator's implementation exists (each shown to fail when its
invariant is broken).

## Addendum 1, 2026-11-29 (governs the body where they differ)

Written 2026-11-29 about 11:50 +1000 by PlatformBind (claude-sonnet-5-5). Re-checked against the disk and the register; no
agent was dispatched. What changed since the 2026-11-28 22:50 stamp, enumerated for the currency check:

1. **New document** `PROTECTION_DOMAIN_PROCESS_PRINCIPAL.md` in the DirtyChai root (untracked, 108 lines, 2026-11-29 11:17).
   Its header says it was written 2026-11-28 by the DER/ATOMICDER coordinator session db3d4854 at the operator's request. A
   one-line uncommitted edit to `CLAUDE.md` adds it to the repository-root documentation exception. It covers the ground of
   section 3 above: it agrees with CL-PLATFORMBIND-0002 and CL-PLATFORMBIND-0005, and its option 2 is CL-PLATFORMBIND-0012.
   I read it whole; I did not verify its UPSTREAM-labelled statements.
2. **Operator rulings by that session:** RL-JGDMS-0251 (stamping at construction stays for now; no alternative adopted) and
   RL-JGDMS-0252 (what CDS may be shared between uids), read with RL-JGDMS-0236 and RL-JGDMS-0250. Effect: the design in
   section 3 (CL-PLATFORMBIND-0012) is not adopted now. CL-PLATFORMBIND-0013 and CL-PLATFORMBIND-0014 were not touched by them.
   **RL-DIRTYCHAI-0021 (evaluation-time application, said earlier on 2026-11-28) and RL-JGDMS-0251 point in different
   directions and the operator has not reconciled them.** I did not change RL-DIRTYCHAI-0021; that is the operator's call.
3. **Section 4 item 7 is answered:** the roster session "JERI DER language neutral wire format" is the ATOMICDER coordinator
   (CL-PLATFORMBIND-0018), so the earlier message reached the right seat and no mail to `atomicder` is needed to reach it.
4. **Register entries added or noted after reading source:** CL-PLATFORMBIND-0007 and CL-PLATFORMBIND-0008 (premises read
   by me; consequences not run), CL-PLATFORMBIND-0016 and CL-PLATFORMBIND-0017 (these answer open questions in the new
   document's sections 6 and 9.4), CL-PLATFORMBIND-0018.
5. **State as of 2026-11-29 11:23 +1000:** DirtyChai HEAD `a10e9857329` unchanged; modified files AI_POLICY_AMENDMENT_DRAFT.md,
   CLAUDE.md and testAES.policy; untracked PROTECTION_DOMAIN_PROCESS_PRINCIPAL.md. No new cross-session message arrived
   after the one recorded in section 5. The mailbox watcher is still not armed.
6. **Still unanswered by anyone** (the new document's open lists): whether any application-loader class is defined before boot
   or before the SVID arrives; whether the policy reads getPrincipals directly beyond what CL-PLATFORMBIND-0006 records.

Trigger added: BEFORE a wrap-up, re-read git status, the rulings indexes and the DirtyChai root for new documents by other
sessions. The picture changed overnight without any message to this seat.
