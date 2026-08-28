# Decision Note — TRAINING_CAPTURE_UNAVAILABLE (SnapshotVersion slice)

Baseline ID: `MAGRT-REG-BASELINE-V0.1-20260819`
Workflow: `bdd-java` (primary agent: `bdd-java-planner`)
Date: 2026-08-19
Status: **terminal stop** — the workflow contract forbids proceeding to `dataset-writer`
without a complete sealed raw trajectory.

## Slice in question

- Agent: `spec-driven` (pure-domain Spec BDD/javaspec)
- Subject: `dev.magrathea.registry.domain.SnapshotVersion`
- Commit: `5f693f4` "SnapshotVersion: deterministic ordering and successor build number (Spec BDD slice)"
- Files:
  - `registry-domain/src/main/java/dev/magrathea/registry/domain/SnapshotVersion.java`
  - `registry-domain/src/test/java/spec/dev/magrathea/registry/domain/SnapshotVersionSpec.java`
- Result: GREEN at code level — javaspec `1 example, 1 passed, 0 failed, 0 broken, 0 skipped, 0 pending (exit 0)`.

## Why the stop fires

The `bdd-java` Dataset Rule requires every training episode to originate from a
`spec-driven` javaspec slice with a **complete sealed raw trajectory**
(`traceId`, path, SHA-256, metadata, patch, and seal) returned by `delegate_agent`
after the child exits. `dataset-writer` is a strict gate: `INVALID_TRAINING_TARGET`
without real javaspec provenance.

The `spec-driven` handoff contained only `gitProvenance`
(`baseCommit`, `baseTree`, `finalCommit`, `finalTree`, `filesChanged`) and did **not**
return `traceId` / trajectory path / SHA-256 / patch / seal. Exhaustive local search confirms
the sealed trajectory is not localizable:

| Store checked | Result |
|---|---|
| Registry worktree `registry-slice-001` `.ide/agent-runs/` | absent (no `.ide` dir) |
| Registry repo `magrathea/registry` `.ide/agent-runs/` | absent (no `.ide` dir) |
| Git project `.ide/agent-runs/` (993 runs) | all `cwd=/home/paperboy/workspace/magrathea-git`; none for registry |
| Registry `.pi-telemetry/` (7 JSON) | `multi-agent-delegation-usage-v1` only (status/exitCode/token/model); no trajectory path |
| `~/.pi/agent/trajectories/` | not scannable via shell (multi-agent runtime discovery guard) |
| Registry `docs/dataset/` | absent — `dataset-writer` has never run |

## Contract decision

Per `bdd-java` spec-driven Rule and planner Core Responsibilities: a sealed raw
trajectory (`traceId`, path, SHA-256, metadata, patch, seal) is required before
`dataset-writer` delegation. It was not returned and not localizable, so the planner
**stops as `TRAINING_CAPTURE_UNAVAILABLE`**.

- The `SnapshotVersion` slice remains GREEN at code/commit level (`5f693f4`) but is
  **not capturable for training**.
- `dataset-writer` delegation is **blocked**.
- Subsequent delegations (`dataset-writer`, `domain-expert`, `arc42 EARLY`, later
  javaspec slices for `MavenMetadataModel`, `NativePath`, `RepositoryRef`, REQ-REF-001,
  REQ-MVN-001/002/003/004, REQ-OCI-001, REQ-ARCH-001) are **conditioned on resolving
  the capture gap**.

## Root cause and unblock path

The sealed-trajectory capture is produced by the harness / `delegate_agent` side
(sealed `traceId`, path, SHA-256, patch, seal after `spec-driven` exits). The registry
project does not maintain a `.ide/agent-runs/` store. Unblocking requires harness-side
tooling that writes a sealed trajectory into a registry-local store (`.ide/agent-runs/`
or `docs/dataset/raw/v2/**`) or makes `delegate_agent` return `traceId`/path/SHA-256/patch/seal
explicitly. Only after that is available may `dataset-writer` + `domain-expert` +
`arc42 EARLY` and the remaining slices resume.

## Evidence freshness

The GREEN javaspec verification for `SnapshotVersion` is pinned at commit `5f693f4`.
This stop does not alter the baseline receipt; the baseline remains bounded and immutable.
