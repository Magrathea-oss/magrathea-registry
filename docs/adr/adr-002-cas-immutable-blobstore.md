# ADR 002 — CAS immutable blobstore

## Status

Accepted

## Context

The MVP is database-free. Uploaded content must be stored once and never overwritten.
Content addressing must be trustworthy: the Registry, not the client, computes the
Digest. Identical content is deduplicated; a write to an existing Digest address is
rejected.

Evidence: baseline receipt `MAGRT-REG-BASELINE-V0.1-20260819` (constraint 4
"database-free MVP", persistence classification) and
link:../../features/cas-blobstore.feature[cas-blobstore.feature] (`REQ-CAS-001`).

## Decision

Content is stored in an immutable, content-addressed (CAS) blob store:

- A **Blob** is immutable and addressed by its Registry-computed **Digest**.
- The Registry computes the Digest from the content; a client-supplied digest is never
  trusted.
- Uploading content whose Digest already exists is deduplicated and returns the
  existing Blob.
- An existing Blob cannot be overwritten; a write to an existing Digest address is
  rejected with an immutability error.
- On-disk layout: `blobs/sha256/<hex-prefix>/<full-hex>`.
- Publication is atomic: write to a temp file, `fsync`, rename into place, then
  `fsync` the parent directory.

Persistence classification: **immutable document store** (content-addressed, immutable,
deduplicating). This is not an aggregate event store, WAL/idempotency store, or
transactional outbox; it is a write-once content store.

## Consequences

- Deduplication reduces storage for repeated uploads of identical content.
- Immutability guarantees that an existing Digest address can never be corrupted or
  overwritten.
- Digest trust is held by the Registry, preventing client-supplied digest forgery.
- The hex-prefix fan-out layout avoids an unbounded single-directory listing.
- Atomic temp + fsync + rename + parent-fsync publication makes a visible Blob either
  fully present or absent; a crash cannot leave a half-written Blob.

## Alternatives Considered

- **Client-supplied digest**: rejected — untrustworthy and would let a client address
  content it did not upload.
- **Overwritable store**: rejected — violates the immutability requirement and the
  `REQ-CAS-001` overwrite-rejection rule.

## Evidence

- Baseline receipt `MAGRT-REG-BASELINE-V0.1-20260819` — constraint 4.
- link:../../features/cas-blobstore.feature[cas-blobstore.feature] — `REQ-CAS-001` scenarios
  (`@not-implemented`).

## Related Requirements

`REQ-CAS-001` — Content-addressed blob store: immutable, digest-addressed, dedup.

## Implementation Status

The filesystem adapter forces staged Blob contents before atomic publication and forces the
containing directory after the rename. The same mechanism is used for streamed writes. Startup
cleanup is coordinated by a shared process-lifetime OS lock; a new Registry instance only recovers
stale temporary files when no other instance is using that store. The remaining `REQ-CAS-001`
behavioral scenarios are still tagged `@not-implemented`; power-loss durability has not been
qualified on the deployment filesystems, so this implementation is not yet production-readiness
evidence.
