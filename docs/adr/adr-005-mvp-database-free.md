# ADR 005 — MVP database-free

## Status

Accepted

## Context

The initial user intent asks: "For the first MVP, remove the database if possible."
Explicit user-approved constraint 4 requires a **database-free MVP**: no SQL database.
Persistence is replaced by explicit stores with distinct durability and atomicity
semantics rather than a single relational database with ACID transactions.

Evidence: baseline receipt `MAGRT-REG-BASELINE-V0.1-20260819` (constraint 4).

## Decision

The MVP uses no SQL database. Persistence is provided by three explicit stores with
distinct roles:

1. **Immutable SHA-256 CAS blob store** — content-addressed, immutable, deduplicating,
   atomic publication (ADR 002). Classification: immutable document store.
2. **Small durable reference store** — deterministic Native Path -> Digest bindings,
   single-writer, conditional updates (ADRs 003 and 004). Classification: current-state
   repository.
3. **Transient upload sessions** — in-memory staging for uploads that are not yet
   durably committed; not durable across restarts.

These names are not interchangeable: the blob store is an immutable content store, the
reference store is a current-state repository, and upload sessions are transient
staging state.

## Consequences

- No SQL database operational burden, licensing, or schema-migration surface in the
  MVP.
- Each store has its own durability and atomicity rules; there is no cross-store ACID
  transaction, so orchestration must sequence blob publication and reference
  publication carefully.
- The durable reference store must remain small; large or growing content lives only in
  the immutable blob store.
- Transient upload sessions are lost on restart by design; they are staging, not
  durable state.

## Alternatives Considered

- **SQL database for all persistence**: rejected — contradicts the explicit
  database-free MVP constraint and adds operational burden without MVP benefit.
- **Single general-purpose store**: rejected — would blur the distinct durability,
  atomicity, and immutability requirements of blobs versus references versus transient
  sessions.

## Evidence

- Baseline receipt `MAGRT-REG-BASELINE-V0.1-20260819` — constraint 4.

## Related Requirements

Cross-cutting: `REQ-CAS-001` (blob store), `REQ-REF-001` (reference store).

## Implementation Status

Planned / not-implemented. The stores are not yet implemented; their behavior is
carried by `@not-implemented` Gherkin scenarios.
