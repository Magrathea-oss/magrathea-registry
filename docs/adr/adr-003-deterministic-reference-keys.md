# ADR 003 — Deterministic reference keys

## Status

Accepted

## Context

The Registry must bind a **Native Path** to a **Blob Digest** so that a reader resolves
a path to exactly one immutable content address. Reference metadata must be
deterministic: derived canonically from stored state rather than from mutable
client-supplied fields. Updates are single-writer and conditional so that concurrent
writers cannot silently overwrite each other.

Evidence: baseline receipt `MAGRT-REG-BASELINE-V0.1-20260819` (constraint 4, quality
constraints "deterministic canonical metadata, single-writer with conditional update")
and link:../../features/atomic-reference.feature[atomic-reference.feature] (`REQ-REF-001`).

## Decision

References use deterministic keys:

- A **Reference** binds a **Native Path** to a **Blob Digest**.
- Canonical reference metadata is derived deterministically from stored state, not from
  client-supplied mutable fields.
- The durable reference store is **single-writer**: only one writer updates a given
  Native Path at a time.
- Updates are conditional on the current Revision of the Reference; a stale update is
  rejected.

Persistence classification: **current-state repository** (durable reference store
mapping Native Path -> Digest). It is not an aggregate event store or WAL store; it
holds the current resolved binding per Native Path.

## Consequences

- A Native Path resolves deterministically to one immutable Digest; readers get a
  stable, reproducible answer.
- Deterministic canonical metadata prevents divergence between what is stored and what
  is served.
- Single-writer plus conditional update makes concurrent publication safe without a
  multi-writer architecture (excluded from v0.1).
- The store is small and durable, complementing the immutable blob store and transient
  upload sessions.

## Alternatives Considered

- **Client-supplied reference metadata**: rejected — non-deterministic and would allow
  mutable fields to diverge from stored state.
- **Multi-writer reference store**: rejected — explicitly out of v0.1 scope
  (high-availability active-active excluded).

## Evidence

- Baseline receipt `MAGRT-REG-BASELINE-V0.1-20260819` — constraint 4 and quality
  constraints.
- link:../../features/atomic-reference.feature[atomic-reference.feature] — `REQ-REF-001` scenarios
  (`@not-implemented`).

## Related Requirements

`REQ-REF-001` — Atomic reference publication with conditional revision updates.

## Implementation Status

Planned / not-implemented. All `REQ-REF-001` Gherkin scenarios are tagged
`@not-implemented`.
