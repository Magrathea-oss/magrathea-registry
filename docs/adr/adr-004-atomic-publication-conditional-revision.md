# ADR 004 — Atomic publication with conditional revision updates

## Status

Accepted

## Context

A Reference must not become visible to readers in a partial or intermediate state.
Publication must be atomic: a pending Reference is invisible until the moment of
publication. Because the reference store is single-writer, concurrent writers must
coordinate through a conditional Revision check: a publication against a stale Revision
is rejected with `409 Conflict`, and re-publishing identical content at the current
Revision is idempotent.

Evidence: baseline receipt `MAGRT-REG-BASELINE-V0.1-20260819` (quality constraints
"409 Conflict on stale; idempotent on identical duplicate") and
link:../../features/atomic-reference.feature[atomic-reference.feature] (`REQ-REF-001`).

## Decision

Publication is atomic and conditional:

- A **pending Reference** is invisible until atomic **Publication**; readers receive no
  content at the Native Path before publication.
- Publication is conditional on the current **Revision** of the Reference.
- A publication against a stale Revision is rejected with **409 Conflict**; the
  Reference remains at its current Revision.
- Re-publishing identical content at the current Revision is **idempotent**: it is
  accepted and the Reference stays at the same Revision without conflict.

## Consequences

- Readers never observe a partially published Reference; visibility flips atomically.
- Concurrent publishers are serialized by the Revision check; stale writers fail
  cleanly with 409 rather than corrupting current state.
- Idempotent identical re-publication lets a publisher safely retry without a spurious
  conflict.
- This establishes the single-writer conditional-update pattern reused by other
  revisioned state (e.g. per-GAV SnapshotState).

## Alternatives Considered

- **Non-atomic visibility** (publish visible before durable): rejected — readers could
  see a Reference that is not yet fully committed.
- **Last-writer-wins without Revision check**: rejected — silent overwrites would mask
  concurrent divergence and violate the 409-on-stale requirement.

## Evidence

- Baseline receipt `MAGRT-REG-BASELINE-V0.1-20260819` — quality constraints.
- link:../../features/atomic-reference.feature[atomic-reference.feature] — `REQ-REF-001` scenarios
  (`@not-implemented`).

## Related Requirements

`REQ-REF-001` — Atomic reference publication with conditional revision updates.

## Implementation Status

Planned / not-implemented. All `REQ-REF-001` Gherkin scenarios are tagged
`@not-implemented`.
