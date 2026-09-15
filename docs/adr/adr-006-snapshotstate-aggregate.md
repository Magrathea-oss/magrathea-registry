# ADR 006 — SnapshotState aggregate shape

## Status

Open

## Context

`SnapshotState` is the closest small aggregate in v0.1. It is the per-GAV state that
drives SNAPSHOT timestamped deployment:

- Identity is per-GAV (`group:artifact:version`), e.g. `org.example:demo-app:1.0-SNAPSHOT`.
- It maintains a monotonic **BuildNumber** invariant.
- Replacement is atomic and conditional: a stale BuildNumber deployment is rejected
  with `409 Conflict`, and identical redeployment at the current BuildNumber is
  idempotent.
- V-level metadata is served from the per-GAV SnapshotState (metadata-as-commit).

The decision between **final-class aggregate root** versus **immutable state
record/projection** is **not yet made**. This ADR is recorded OPEN with the options and
the required human decision; it does not fake a resolution.

Related evidence: link:../../features/maven-snapshot.feature[maven-snapshot.feature] (`REQ-MVN-002`, `@not-implemented`),
baseline receipt `MAGRT-REG-BASELINE-V0.1-20260819` (REQ-MVN-002, ubiquitous language:
SnapshotState, BuildNumber, metadata-as-commit), and `AGENTS.md` aggregate rules.
A `SnapshotVersion` value object slice exists as a javaspec data point but does not
resolve the aggregate shape.

## Options Considered

### Option A — Final-class aggregate root

Model `SnapshotState` as a final-class aggregate root with identity semantics, private
construction, invariant-preserving behavior, and deterministic evolution. This matches
the DDD aggregate rule: identity (per-GAV), monotonic BuildNumber invariant, atomic
conditional replacement, and deterministic evolution. The `409`-on-stale and
idempotent redeployment behaviors become aggregate-internal invariants.

- **Pros**: invariant enforcement is colocated with the state; deterministic
  evolution; clear consistency boundary.
- **Cons**: heavier than needed if v0.1 never needs multi-entity invariants; Java 21
  style favors records for pure state.

### Option B — Immutable state record/projection

Model `SnapshotState` as an immutable record/projection carrying the per-GAV identity,
BuildNumber, and V-level metadata, with the monotonic invariant enforced at the
application/service layer rather than inside an aggregate. Records are the default for
values, IDs, snapshots, and projections per `AGENTS.md`; a record aggregate requires an
explicit approved exception.

- **Pros**: idiomatic Java 21 record; simple immutable projection; no aggregate
  ceremony.
- **Cons**: the monotonic BuildNumber invariant and conditional replacement logic move
  out of the domain state into an application layer, weakening encapsulation of the
  invariant.

## Decision

**Open — requires human decision.** No resolution is recorded. The decision depends on
whether the BuildNumber monotonic invariant and conditional-replacement behavior should
be encapsulated as aggregate-internal invariants (Option A) or enforced at an
application layer over an immutable record/projection (Option B). The owning
`bdd-java-domain-expert` and `arc42`/planner must confirm the DDD classification and
Java shape before `spec-driven` implements the aggregate.

## Consequences

- Until resolved, `SnapshotState` aggregate implementation must not begin; the shape
  gate is pending.
- The choice changes where the monotonic BuildNumber invariant and `409`-on-stale
  behavior live (domain aggregate versus application service).
- Either option must preserve the `REQ-MVN-002` rules: stale BuildNumber rejected with
  409, identical redeployment idempotent, V-level metadata served from per-GAV state.

## Alternatives Considered

- **Event-sourced SnapshotState**: not considered appropriate — this is a current-state
  per-GAV snapshot, not an event-sourced aggregate; no event-sourcing decision is
  recorded.

## Evidence

- Baseline receipt `MAGRT-REG-BASELINE-V0.1-20260819` — REQ-MVN-002, ubiquitous
  language.
- link:../../features/maven-snapshot.feature[maven-snapshot.feature] — `REQ-MVN-002` scenarios (`@not-implemented`).
- `AGENTS.md` — DDD classification and aggregate rules.

## Related Requirements

`REQ-MVN-002` — Maven SNAPSHOT repository behavior.

## Implementation Status

Not-implemented / planned. The `SnapshotState` aggregate shape is unresolved and no
aggregate implementation exists. A `SnapshotVersion` value object javaspec slice exists
as related evidence but does not constitute aggregate completion.
