/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package au.net.zeus.jgdms.api.codebase;

/**
 * The outcome of a codebase compliance analysis performed by a
 * {@link BytecodeAnalysisEngine}.
 *
 * <p>A {@code VerdictType} is derived from a {@link JarAnalysisReport} that the
 * analysis engine transmits to a {@link VerdictRegistry}.  The registry
 * aggregates verdicts from one or more engines according to a configurable
 * quorum policy and publishes an authoritative {@link RegistryVerdict} to
 * clients.
 *
 * <p>Constants are signed by name (JGDMS-STD-006 &sect;7.4), so a constant must
 * never be renamed after 1.0.  The constants were renamed once, before 1.0 and
 * before any release: {@code SAFE} became {@code COMPLIANT} and
 * {@code DANGEROUS} became {@code NON_COMPLIANT} (RL-JGDMS-0271).  No alias or
 * compatibility shim exists, and no verdict signed under an old name verifies.
 *
 * <p>Upgrade consequence (read from the recovery path; no old log was run): a
 * {@code VerdictRegistryImpl} {@code ReliableLog} written before the rename
 * stores the old constant names through Java serialization and cannot be
 * recovered; the registry fails to start with a {@code LogException}.  The only
 * way forward is to discard the log, which also discards the persisted
 * condemnations (crash, pinning and URL), so after the upgrade re-register the
 * engines and re-file the condemnations.  A discarded condemnation lets a
 * crash-condemned digest regain {@code COMPLIANT} from a fresh quorum.
 *
 * @since 3.1.1
 * @author Peter Firmstone
 * @author GitHub Copilot
 */
public enum VerdictType {

    /**
     * The codebase passed every check that feeds the aggregate verdict
     * ({@link JarAnalysisReport#deriveVerdictType()}).
     * The registry requires verdicts from a quorum of independent engines
     * before issuing a {@code COMPLIANT} {@link RegistryVerdict}.
     *
     * <p>{@code COMPLIANT} means only that the code passed the analysis checks
     * that feed the aggregate.  Four {@code ConstrainableProxyVerdict} values
     * ({@code NON_CONSTRAINABLE}, {@code SETCONSTRAINTS_MISSING},
     * {@code CONSTRAINTS_NOT_APPLIED} and {@code UNREADABLE}) are recorded in the
     * report but are not yet aggregated (commit 199a11f69), so a codebase that
     * carries one of them can still derive {@code COMPLIANT}.
     * It is not a guarantee against malicious code: the checks are meant to
     * catch vulnerabilities that unintended developer error creates, and
     * defence against deliberately malicious code is the job of system
     * isolation (RL-JGDMS-0270).
     */
    COMPLIANT,

    /**
     * The codebase failed one or more checks.  A single {@code NON_COMPLIANT}
     * verdict from any engine is sufficient for the registry to immediately
     * publish a {@code NON_COMPLIANT} {@link RegistryVerdict} (fail-safe
     * semantics).  A {@link CrashReport} submitted by a Phoenix crash
     * reporter is also treated as an implicit {@code NON_COMPLIANT} verdict.
     *
     * <p>As built, a condemnation of a digest (crash report, pinning report or
     * URL condemnation) is published as {@code NON_COMPLIANT}.  RL-JGDMS-0271
     * rules that condemnation is to become a separate state and not a verdict
     * value; that change has not been made.
     */
    NON_COMPLIANT,

    /**
     * The analysis engine could not reach a definitive conclusion for this
     * codebase (e.g. network error while downloading the JARs, or a class of
     * bytecode patterns that the engine does not yet handle).  An
     * {@code INCONCLUSIVE} verdict does not count toward the {@code COMPLIANT}
     * quorum.
     */
    INCONCLUSIVE
}
