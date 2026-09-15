# ADR 008 — SnapshotVersion training capture was unavailable

## Status

Closed and superseded. The stop recorded here was later resolved: the sealed raw
trajectory was re-captured in the isolated worktree `registry-slice-002`, episode `0004`
was recorded as `CURATED_SFT`, and the dataset was committed as `926d9d2`. Risk item R5 in
chapter 11 carries the resolution; this ADR retains the closed record.

## Context

The `bdd-java` Dataset Rule requires every training episode to originate from a
`spec-driven` JavaSpec slice that returns a **complete sealed raw trajectory**
(`traceId`, trajectory path, SHA-256, metadata, patch and seal) produced by the harness
after the child exits. `dataset-writer` is a strict gate and refuses an episode without
that provenance (`INVALID_TRAINING_TARGET`).

The slice in question was `spec-driven` on `dev.magrathea.registry.domain.SnapshotVersion`
(commit `5f693f4`, "SnapshotVersion: deterministic ordering and successor build number"),
touching `SnapshotVersion.java` and `SnapshotVersionSpec.java`. The slice was GREEN at
code level — one JavaSpec example, one passed, no failure, no broken, no skipped, no
pending — but its handoff carried only `gitProvenance` (`baseCommit`, `baseTree`,
`finalCommit`, `finalTree`, `filesChanged`) and no sealed-trajectory artifacts.

An exhaustive local search confirmed the sealed trajectory was not localizable:

| Store checked | Result |
|---|---|
| Registry worktree `registry-slice-001` `.ide/agent-runs/` | absent |
| Registry repository `.ide/agent-runs/` | absent |
| Git project `.ide/agent-runs/` (993 runs) | all with `cwd` in the Git project; none for the registry |
| Registry `.pi-telemetry/` (7 JSON documents) | delegation usage only (status, exit code, tokens, model); no trajectory path |
| `~/.pi/agent/trajectories/` | not scannable through the shell (multi-agent runtime discovery guard) |
| Registry `docs/dataset/` | absent; `dataset-writer` had never run |

## Decision

Per the `spec-driven` rule and the planner core responsibilities, a sealed raw trajectory
is required before delegating to `dataset-writer`. It was neither returned nor localizable,
so the planner stopped as `TRAINING_CAPTURE_UNAVAILABLE`:

* The `SnapshotVersion` slice stayed GREEN at code and commit level but was not capturable
  for training.
* `dataset-writer` delegation was blocked.
* The subsequent delegations (`dataset-writer`, `domain-expert`, `arc42 EARLY`, and later
  JavaSpec slices for `MavenMetadataModel`, `NativePath`, `RepositoryRef`, REQ-REF-001,
  REQ-MVN-001/002/003/004, REQ-OCI-001 and REQ-ARCH-001) were conditioned on resolving the
  capture gap.

The stop did not alter the requirements baseline, which stayed bounded and immutable.

## Consequences

* The unblock path was harness-side tooling: either write a sealed trajectory into a
  registry-local store (`.ide/agent-runs/` or `docs/dataset/raw/v2/**`), or make the
  delegation return `traceId`, path, SHA-256, patch and seal explicitly. Only then could
  `dataset-writer`, `domain-expert`, `arc42 EARLY` and the remaining slices resume.
* The resolution above shows the gap was a harness-side capture limitation, not a defect
  of the domain slice: the `SnapshotVersion` behavior itself was verified GREEN at the
  pinned commit.
