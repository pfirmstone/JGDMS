# Scope of Work — SubProcessLauncher: real OS-process spawning for smart-proxy isolation

- **Drafted:** 2026-08-29.
- **Status:** DRAFT — not started. Scopes the one prerequisite gap `SOW-Smart-Proxy-Isolation-
  Remaining-Work.md` explicitly named as belonging to "whoever picks up building the real launcher
  next": the production `fork`/`exec` + UDS bring-up implementation of `SubProcessLauncher`, which
  today is `UnsupportedSubProcessLauncher` — a stub. T1–T5 of the smart-proxy isolation work (routing,
  pooling, authentication, grant application, wire handoff) are landed and board-reviewed, but tested
  against a launcher *abstraction*, never a real spawned OS process. Nothing in this document reopens
  that landed work; it closes the one thing left unbuilt underneath it.

- ⛔ **RIVAL SOW FOR THIS SAME COMPONENT, on trunk since 2026-11-16, NOT RECONCILED:**
  `SOW-Smart-Proxy-Isolation-Real-Launcher.md` (drafted 2026-07-20, 618 lines) scopes **the same
  unbuilt `SubProcessLauncher`** in far more task detail, but with a **bare `ProcessBuilder`**
  spawn rather than `systemd-run`, and without the per-launch-uid or CDS/Leyden elements. Neither
  document is the sole authority. The mechanism choice is an **open decision for Peter**; see the
  correction in Task 1 below (this SOW's `systemd-run`-reuse premise was factually wrong) and §C4
  of the rival document (which states the same collision from the other side). Note also that the
  per-launch-uid element of Task 2 collides with the standing operator ruling *"two uids, no
  per-principal uid"* (2026-10-27). **Do not start implementation from either document until the
  mechanism is ruled on** — the two imply different process topologies.
- **Revision of 2026-11-29**, by the design session (Claude Fable 5.2), from operator rulings
  relayed by the DER/transport coordinator and read in the register. It changes Tasks 2 and 5;
  the text of those tasks is left as written and each carries a dated note saying what no
  longer holds.
  - The ruling *"two uids, no per-principal uid"* no longer stands. RL-JGDMS-0250: each remote
    SPIFFE ID gets its own proxy uid, and a proxy process runs under the uid of the SPIFFE ID
    it serves. It supersedes the shared proxy uid of RL-JGDMS-0111; that ruling's relay socket
    per subprocess, process-id namespace and ptrace restriction still apply. So Task 2's
    per-principal uid no longer collides with a ruling.
  - The mechanism was ruled on 2026-11-16: a `systemd-run` wrapper (RL-JGDMS-0112). The other
    rulings of that date (RL-JGDMS-0109 to -0116) are still not edited into this document.
  - RL-JGDMS-0251, -0252 and -0257 govern the archive in Task 5. Background: DirtyChai
    `PROTECTION_DOMAIN_PROCESS_PRINCIPAL.md`; `relay-isolation/DESIGN-security.md` R16e and
    open point 42.
  - **Still do not start.** The launcher waits on Part A step A3 (the admission gate before
    decode) of `SOW-ObjectCodec-Class-Admission-and-Code-Download-Reduction-2026-11-28.md`
    (coordinator's message of 2026-11-29, relayed by the operator). A3 itself waits on
    decisions D5 to D10 and the phase 1 investigation.
- **Companions — read in this order before starting:**
  1. `SOW-Smart-Proxy-Isolation-Architecture-Overview.md` — orientation and the four-document index.
  2. `SOW-Smart-Proxy-Isolation-Wiring.md` — T1/T2/T3 (landed): routing, subprocess spawn/pool/track
     scaffold, `ProxySerializer` wire hint.
  3. `SOW-SubProcessDynamicPolicy.md` — the post-SCAP-verdict permission-ceiling mechanism a freshly
     spawned process needs, which this launcher must supply the process for.
  4. `SOW-T4-Wire-Handoff-Protocol.md` — the byte-level handoff/authentication scaffold already built
     against the launcher abstraction; this document's launcher must satisfy that protocol, not
     redesign it.
  5. `SOW-Smart-Proxy-Isolation-Remaining-Work.md` — §"Open items carried forward" item 1 is this
     document's origin; item 3's unbounded generation-map residual is a candidate for this launcher's
     teardown hook (see Task 5).
  6. `DirtyChai/PROCESS_ISOLATION.md`, section "Activation Groups as OS Process Boundaries" and the
     newer "Proposed: Per-Remote-SPIFFE-ID One-Shot Activation Groups for Downloaded Proxy Execution."
     Phoenix already spawns activation-group JVMs via `systemd-run` (wrapping `ProcessBuilder`, not a
     direct fork), already applies cgroups and a seccomp profile that denies `setuid`/`setgid` outright,
     and already places groups in their own network namespace. This launcher is not a new mechanism —
     it is the same primitive, applied with the lifecycle policy the newer section describes.

## Background — why this is scoped separately from T1–T5

The existing landed machinery already answers more of the hard design questions than a fresh reader
might expect: subprocesses are pooled one-per-distinct remote SPIFFE principal (not per-object), the
local process never loads a proxy's bytecode at all (only a `java.lang.reflect.Proxy` stub forwarding
over UDS), and lifecycle already reuses JERI's DGC (dirty-set/lease) machinery — a subprocess lives as
long as something holds a live reference to what it hosts, then is torn down. That lease-based lifecycle
is confirmed to already be the right shape for "one subprocess serves one principal's active session,
never reused across a different principal or a new session" — this is not a new decision this SOW needs
to make; verify it against the landed T1–T5 code (Task 4) rather than redesigning it.

What is missing is the part underneath all of that: an actual OS process gets created, with a real UDS
endpoint the wire-handoff protocol can bring up, and — per the newer isolation-policy work — a distinct
uid so a compromise that bypasses SecurityManager entirely (a memory-safety bug, a JIT bug, an SM bypass
— not merely untrusted bytecode reaching a guarded API, which the guards already cover) is contained by
the kernel rather than depending on any in-process guard holding.

## Tasks

### Task 1 — Real fork/exec via the existing Phoenix launch pattern, not a new one

**Priority:** High
**Files:** the `SubProcessLauncher` implementation (currently `UnsupportedSubProcessLauncher`).

> ### ⛔ CORRECTION 2026-11-16 — this task's premise was FALSE
> The text below claimed Phoenix *already* launches activation-group JVMs via a
> `systemd-run`-wrapping-`ProcessBuilder` pattern "already in production use", and argued for
> `systemd-run` on the grounds of **reuse**. MEASURED on trunk at the time of correction:
> - `grep -rl systemd-run` over the entire repository returns **exactly one file: this SOW.**
>   There is no `systemd-run` code anywhere in JGDMS.
> - `org.apache.river.phoenix.Activation.buildGroupProcess` (`Activation.java:1754`), the actual
>   group-JVM launch path, ends in a **bare `new ProcessBuilder(argv)`** (`:1819`). No wrapper.
>
> The claim appears to have come from a DirtyChai *recommendation*, which was then written up as
> existing JGDMS behaviour. ⇒ **The reuse argument does not hold: there is nothing to reuse, and
> adopting `systemd-run` is new work.**
>
> **What is NOT settled by this correction:** whether the launcher *should* gain a `systemd-run`
> wrapper anyway. cgroup resource limits and a seccomp profile are real security properties a bare
> `ProcessBuilder` does not give you, and this correction argues only against the false premise,
> not against the design. That decision is **Peter's**, and it must be taken together with the
> rival SOW — see the companion note in the header.

~~Implement real process creation by wrapping the target `java` invocation in `systemd-run`, the same
way Phoenix already launches activation-group JVMs — not a bare `ProcessBuilder.start()`. This gets
cgroup resource limits and the existing seccomp profile applied for free, by reuse rather than
duplication.~~ *(premise withdrawn — see the correction above; the `systemd-run` option itself
remains on the table as new work, to be decided alongside the rival SOW.)*

### Task 2 — Distinct uid per launched subprocess, assigned externally

**Priority:** High
**Depends on:** Task 1.

Add a per-launch uid (e.g. `systemd-run --uid=<per-principal-uid>` / the transient unit's `User=`)
assigned by `systemd-run`'s own privilege at process-creation time. **The JVM launching the subprocess
must never itself call `setuid`/`setresuid` or request any elevated privilege to perform the switch —
that capability does not exist in stock OpenJDK, and this design deliberately does not require it.**
The existing Phoenix seccomp profile already denies `setuid`/`setgid` to group JVMs; confirm the same
profile is applied here rather than carved out.

Open question to resolve during implementation, not assumed here: where the uid pool/allocator lives
(a fixed range handed to `systemd-run` per launch vs. a small external allocator service) — pick
whichever integrates with existing deployment tooling rather than inventing a new one.

> **Note of 2026-11-29 (RL-JGDMS-0250).** The uid is per remote SPIFFE ID, not per launch: every
> subprocess serving one SPIFFE ID runs under that ID's uid, and no subprocess runs under another's.
> The uid source answers the open question above (coordinator's message of 2026-11-29, relayed by
> the operator; not a registered ruling):
> - **Linux: systemd `DynamicUser=`**, set on the transient unit `systemd-run` creates. No pool or
>   allocator is written. To settle and report, not assume:
>   - Two units with `DynamicUser=` get two uids unless they share a `User=` name. Subprocesses of
>     one SPIFFE ID must share a uid, so the unit needs a user name derived from the SPIFFE ID (a
>     digest; a SPIFFE ID is not a valid user name). Confirm on the target systemd that units
>     sharing the name share the uid while any of them runs.
>   - A dynamic uid number is released when the last unit stops and may be given to another name
>     later. Nothing may be keyed on the number. Files the uid owns must be gone, or in the unit's
>     state directory, before the name is released.
>   - `DynamicUser=` implies `ProtectSystem=strict`, `ProtectHome=read-only`, `PrivateTmp=` and
>     `NoNewPrivileges=`. Check these against what the subprocess must read (the JDK image, the
>     codebase jars the fetcher hands over) and against Task 3's socket.
> - **Windows: an AppContainer per SPIFFE ID**, its profile name derived from the SPIFFE ID the same
>   way. An AppContainer is a restricted token with its own SID, not a user account; files are
>   granted to that SID. Starting a process in an AppContainer needs process-creation attributes
>   that `ProcessBuilder` cannot pass, so a small native helper launches the JVM. That touches the
>   non-goal below on new privileged primitives: report the helper's design for the operator
>   before building it.
> - The rule that the launching JVM never calls `setuid` stands.
>
> **Ruled 2026-11-29 12:24.** A native helper on Windows is acceptable (RL-JGDMS-0261). The
> non-goal below on new privileged primitives does not bar it; it still bars new DirtyChai
> permissions, guards and FFI capabilities.

### Task 3 — UDS bring-up satisfying the existing wire-handoff protocol

**Priority:** High
**Depends on:** Task 1.
**Files:** integration point with `SOW-T4-Wire-Handoff-Protocol.md`'s existing scaffold.

Bring up the real UDS endpoint the already-built authentication/handoff scaffold expects. This task is
integration, not design — the wire protocol, the authentication scaffold, and the grant-application
path (`SubProcessDynamicPolicy`) are already built and board-reviewed against the launcher abstraction.
Do not redesign the handoff; make the real launcher satisfy the interface the existing tested code
already assumes. Flag explicitly (do not silently patch around) any point where the real launcher
cannot satisfy that existing interface as specified — that is a finding for review, not a launcher
implementation detail to route around quietly.

### Task 4 — Confirm the DGC lease-based lifecycle actually delivers one-subprocess-per-session

**Priority:** Medium
**Depends on:** Tasks 1–3 (needs a real process to observe against).

Verify, against the real launcher, that a subprocess is never reused across a different remote SPIFFE
principal, and never kept alive/reused for a *new* session from the same principal after the previous
session's leases have all expired — i.e. that "torn down once nothing holds a live reference" in
practice means what `PROCESS_ISOLATION.md`'s teardown-after-one-use analysis assumes. If the existing
DGC-based teardown allows any reuse pattern broader than that, document the actual behavior precisely
and flag the gap — do not assume alignment without checking.

### Task 5 — CDS/Leyden AOT cache for launch latency; explicit CRaC exclusion

**Priority:** Medium
**Depends on:** Task 1.

Session-scoped subprocess lifecycle (Task 4) means launch latency is on the critical path far more
often than a long-lived group JVM's would be. Build the `systemd-run` launch to use a CDS (or Leyden
AOT cache) archive, memory-mapped read-only and shared across launched subprocesses.

**Hard constraint, not a tuning choice:** the archive may contain only build-time-known JDK and
DirtyChai/JGDMS classes — never a downloaded proxy's classes. CDS's own mechanics support this (a
production run may only append to the training-run classpath, not substitute into it), but verify the
build/training-run configuration doesn't accidentally capture anything proxy-specific.

**Cross-uid sharing works, and the gate is file permission, not uid** (MEASURED 2026-10-27,
DirtyChai 27-internal). CDS/AOT sharing is file-backed through the OS page cache: the archive shows
up in `/proc/<pid>/maps` as mapped regions of `classes.jsa`, so N JVMs mapping the same file get one
physical copy whatever uid each runs as. This is what makes the ruled two-uid model (one local uid,
one shared by all proxy JVMs) workable without per-principal uids — every proxy JVM need only be able
to *read* the archive.

**Hard constraint — archive file ownership and mode.** The archive is mapped into every proxy JVM,
and into the local JVM if it shares one. That makes it a **shared TCB element spanning the uid
boundary whose entire purpose is to protect the local JVM**. If a proxy uid can write the archive, a
proxy can poison class metadata for every sibling proxy *and* for the local JVM, straight through
that boundary. Therefore:
  - archive owned by a trusted deployment uid, **never** the proxy uid;
  - mode `0444` — not writable by the proxy uid nor by any group the proxy uid belongs to;
  - ⚠ the archives shipped in a DirtyChai build are `-rw-rw-r-- user:user` (MEASURED). That is fine
    for a dev JDK and **wrong for this deployment** — the launcher must not simply point at
    `$JAVA_HOME/lib/server/classes.jsa` and inherit those permissions.
  - Note the mapped regions are `rw-p` (private / copy-on-write), not `r--s`, so a JVM can dirty
    pages locally without affecting siblings. Tampering therefore has to go through the *file*, which
    is precisely why the file mode carries the security weight here.

**Hard constraint — launch with `-Xshare:on`, so a broken archive fails loudly.** MEASURED on
DirtyChai 27-internal with a missing archive, exit codes taken without a pipe:
  - `-Xshare:auto` (the DEFAULT): logs a cds error to stderr, **starts anyway, exits 0**, no sharing;
  - `-Xshare:on`: **exits 1** and the program does not run (confirmed with a real main class, not
    just `-version`).
⇒ Under the default, "the subprocess started" is indistinguishable from "sharing is working", so a
misconfigured, unreadable or permission-corrected archive silently costs the launch-latency benefit
this whole task exists to deliver — with a success exit code. Pass `-Xshare:on` (or `AOTMode`'s
equivalent strict setting) and let a bad archive fail the spawn. Same family as the project's
standing rule on gates that read green over an empty population.

**Explicit non-goal:** do not use CRaC checkpoint/restore as a faster alternative. A CRaC checkpoint
captures live JVM memory — heap, open file descriptors, in-flight state — and restoring a checkpoint
taken from a subprocess that already served one principal would carry that principal's runtime state
into whatever restores from it, reintroducing exactly the cross-tenant leakage Task 4's teardown
guarantee exists to prevent. This is a correctness constraint on the implementation, not a performance
suggestion to weigh against others.

> **Note of 2026-11-29 (RL-JGDMS-0236, -0251, -0252, -0257).** Two paragraphs above no longer hold as
> written: "shared across launched subprocesses" in the first, and "Cross-uid sharing works" with the
> two-uid model. The measurement that the page cache shares a file across uids is still true, and is
> the reason the rules below forbid it.
> - **Plain CDS and the AOT cache are different.** A plain CDS archive holds no ProtectionDomain;
>   each process builds its own. An AOT cache with linked classes holds each class's
>   ProtectionDomain as the dumping process built it, process principal included (RL-JGDMS-0251
>   keeps that stamping).
> - **AOT cache (RL-JGDMS-0257).** Made by a process running under the uid and SPIFFE ID that will
>   use it. A file of its own, never a hard link or a shared mapping, readable only by that uid.
>   At startup the process checks the cache was made for its own uid and SPIFFE ID and refuses it
>   otherwise. Deleted when the uid is retired or reassigned.
> - **Proxy subprocesses (RL-JGDMS-0252, -0236).** One archive per remote SPIFFE ID, of either
>   kind, and no sharing across IDs. The group-readable plain CDS archive that RL-JGDMS-0252 allows
>   is for an organisation's own services within one trust domain, not for proxies of remote peers.
>   The JDK image and libjvm are never shared across uids.
> - **Respawn.** A respawned subprocess uses its uid's own AOT cache. If there is none, the launcher
>   makes one first, with a run under that uid that loads no proxy code. Launch strictly
>   (`-XX:AOTMode=on` with `-XX:AOTCache=`, as `-Xshare:on` above), so an unusable cache fails the
>   spawn. Proposal: on that failure the launcher deletes the cache, remakes it once, and fails the
>   launch if the second attempt also fails.
> - **Ownership conflicts with the hard constraint above** ("archive owned by a trusted deployment
>   uid, never the proxy uid"). RL-JGDMS-0257 has the cache made under the proxy uid, which then
>   runs proxy code and could rewrite a file it owns. Proposal, for the operator: the dump runs
>   before any proxy code is loaded under that uid, and the launcher then makes the file unwritable
>   by the uid (trusted owner with read granted to the uid alone, or a read-only mount). Report
>   which is possible under `DynamicUser=` and its state directory, which systemd chowns to the
>   dynamic user at each start.
> - **The startup check where the subprocess holds no SVID.** On a proxy board the subprocess has no
>   SPIFFE identity of its own (RL-JGDMS-0113). The launcher records the uid name and SPIFFE ID
>   beside the cache, where the proxy uid cannot write, and the comparison is against what the
>   launcher passes at launch. Where the subprocess does hold an SVID, it compares with that.
> - Unchanged: only build-time-known JDK and DirtyChai/JGDMS classes in any archive; the CRaC
>   exclusion; no HotSpot compilation of proxy code on a proxy board (RL-DIRTYCHAI-0016).
>
> **Ruled 2026-11-29 12:24.** The two proposals above are now rulings. Ownership: the cache is
> owned by the system administrator and read-only to the proxy uid (RL-JGDMS-0258), which agrees
> with the hard constraint above. The dump still runs under the proxy uid (RL-JGDMS-0257), so the
> launcher takes the file over after the dump and before any proxy code runs; how, under
> `DynamicUser=`, is for the implementing agent to work out and report. Startup check with no SVID:
> against the launcher's record (RL-JGDMS-0259).

### Task 6 — Teardown hook for the unbounded generation-map residual (opportunistic, not required)

**Priority:** Low
**Depends on:** Tasks 1, 4.

`SOW-Smart-Proxy-Isolation-Remaining-Work.md` §"Open items carried forward" item 3 notes
`SubProcessGrantOrchestrator`'s anti-replay generation map has no hook to reclaim an entry when a
subprocess is torn down and unregistered from `SubProcessAdminRegistry` — accepted as a residual for
long-lived deployments. Since this launcher now owns real teardown, wire a reclaim call into it if it
fits naturally; if it would require touching `SubProcessGrantOrchestrator` itself, leave it as a
separately-flagged finding rather than pulling that file into this SOW's scope.

## Non-goals

- Do not modify T1–T5's landed routing, pooling, authentication, grant-application, or wire-handoff
  machinery except where Task 3 finds a genuine interface mismatch the real launcher cannot satisfy —
  and even then, flag it rather than patching it as part of this work.
- Do not redesign the wire-handoff protocol, the grant/permission-ceiling model, or the DGC lease
  mechanism. This SOW builds the process boundary underneath them.
- Do not add any new DirtyChai SecurityManager permission, guard, or Panama FFI capability. Task 2 is
  specifically designed to need none — uid assignment is external, via `systemd-run`'s existing
  privilege, not a new in-JVM capability. If implementation reveals that assumption doesn't hold,
  stop and flag it rather than adding a new privileged primitive to close the gap.

## Constraint on how this SOW is completed

This repository's AI contribution policy (`CLAUDE.md`, `AI_POLICY.md`) applies to whichever agent picks
this up, human or AI, without exception. An AI agent completing this SOW analyzes, verifies against the
real source, and produces a concrete implementation plan and findings — it does **not** generate or
commit the `SubProcessLauncher` implementation, touch any file on this repository's "do not modify"
list, or open a PR. The deliverable is the same shape as this document and its companions: verified
analysis, an explicit task/finding breakdown, and open questions honestly labeled as open — for a human
to implement and review.

## Terminology: process isolation and system isolation (2026-11-29)

Added by the ATOMICDER coordinator (sole writer, RL-JGDMS-0263).

| | Process isolation (RL-JGDMS-0268) | System isolation (RL-JGDMS-0269) |
|---|---|---|
| Where the code runs | A separate JVM process on the client's own host | A separate proxy module (another machine or VM), reached through the relay |
| Guards against | Faults in trusted code: crash, hang, incompatible class changes; keeps trusted peers apart | Malicious code |
| Identity | Its own uid per SPIFFE ID (RL-JGDMS-0250); AOT archive per uid (RL-JGDMS-0257) | No SVID or key on the module (RL-JGDMS-0113); fixed launcher instructions only (RL-JGDMS-0262) |
| Chosen by | The client's ProxyIsolation constraint, isolated by default | Policy: untrusted or third-party code always |
| Owner | SubProcessLauncher | relay-isolation/DESIGN-security.md |

Process isolation is not a defence against malicious code. SCAP verdicts target developer error; malicious code is the job of system isolation (RL-JGDMS-0270).
