# ADR 010 — Upload Session content staged on disk under a declared capacity, with idle reclaim

## Status

Accepted, partially superseded by ADR 011 (supersedes the in-memory staging clause of
ADR 005 for Registry V2 Upload Sessions). Recorded by the `bdd-java` workflow as the
decision behind the streamed Upload Session write path. Its clause that the `PATCH` chunk
append stays a buffered request body is superseded by ADR 011, which streams the chunk
into the staged resource; disk staging, the declared capacity and idle reclaim stay the
authority of this decision.

## Context

ADR 005 names three stores and describes the third as "Transient upload sessions —
in-memory staging for uploads that are not yet durably committed". The Registry V2
upload route implemented that clause literally: `RegistryV2UploadSessionStore` held the
accepted bytes as a `byte[]` per session, and the final PUT body arrived as a
`byte[]` through the in-memory codec.

Two limits followed from that shape. First, the accumulated content of a session grew
with the number of accepted chunks, so a long-lived session grew the JVM heap with it,
and the only bound on it was the request-body codec limit. Second, a monolithic upload —
the shape a client sends when it PUTs the whole Blob in one request, which is what the
`docker push` and `Skopeo` upload flows do — needed the entire layer resident in memory
twice over: once in the decoded request body and once in the accumulated session.

The hosted artifact publication route had already moved to streamed request bodies with
on-disk staging under a declared capacity (ADR 009). The upload route could not reuse
that mechanism unchanged: unlike a one-request publication, an Upload Session accumulates
content across several requests, so the staged bytes have to survive between them, and a
rejected commit has to leave the accepted prefix resumable.

## Decision

Upload Session content is staged outside request memory, bounded by the declared upload
capacity, and reclaimed when abandoned.

- A new application port, `UploadStaging` (`registry-repository-application`), declares
  the staging contract in technology-neutral terms: create, append, stream-append, size,
  truncate, discard, stream back, sweep. The `FilesystemUploadStaging` adapter stores one
  file per session under `uploads/` beside the stored Blobs, named `<session-id>.staged`.
- The final PUT body is streamed. `RegistryV2Controller` hands the use case a
  `Flux<ByteBuffer>`; the session stages it into its staged file; the Registry computes
  the Digest by streaming the staged content through the same maintained `SHA-256`
  provider the buffered path uses (`DigestCalculator.computeStreamed`), verifies it
  against the client-supplied Digest, and only then streams the staged resource into the
  content-addressed store (`BlobStore.storeStreamed`) and publishes the reference.
  A digest mismatch rolls the staged file back to the accepted prefix, so the session
  stays resumable — the same retry semantics as before this decision.
- Capacity is the same declared policy number as hosted publication,
  `registry.upload.max-size` (shipped default 16 GiB), and is enforced on the staged byte
  count, not on request memory. A PATCH that would push the accumulated size past the
  capacity discards the session and answers `413 PAYLOAD_TOO_LARGE`; a streamed final body
  that crosses the capacity cancels the upstream read at the crossing emission, discards
  the session and answers the same typed error. A rejected upload publishes nothing.
- Abandoned sessions are reclaimed. `registry.upload.session-idle-timeout` (shipped
  default 15 minutes) bounds how long staged bytes may live without being touched;
  `RegistryV2UploadSessionStore.start(...)` sweeps the staging directory against that
  window, so a new session reclaims the bytes of abandoned ones. The filesystem adapter
  takes an OS file lock while appending, reading, truncating or discarding a staged
  resource, and the sweep skips a resource whose lock is held by an in-flight operation
  in another Registry instance. Startup cleanup empties `uploads/` only while holding an
  exclusive per-store OS lock; a second instance joins the lifetime lock rather than
  deleting a live peer's staging. Recovery is therefore deferred while any instance
  remains active. A session whose staged bytes are gone is unknown to `GET`, `PATCH`,
  `PUT` and `DELETE`, which is how the protocol reports a session that can no longer be
  resumed.
- The PATCH chunk append still arrives as a buffered request body under the codec limit.
  Its accepted bytes are written to the staged file instead of to a per-session
  `byte[]`, so a session no longer accumulates content in the heap, but the per-request
  body limit stays. Streaming PATCH requires serializing overlapping request bodies per
  session; that is recorded as remaining work, not as done.

## Consequences

- A monolithic upload is no longer bounded by request memory: a 96 MiB Blob committed in
  one PUT by a Registry running with a `-Xmx64m` maximum heap is stored, published and
  served whole, and the staged content survives a restart as published Blob content.
- Accepted bytes live on disk between requests, so the resource an Upload Session holds
  is disk space bounded by the declared capacity, plus reclaim for sessions nobody
  resumes. That replaces an unbounded heap growth with a bounded and reclaimable file.
- The commit reads the staged file twice: once to compute the Digest and once to store
  the content. Both are bounded-chunk passes, and no byte array equal to the content is
  allocated. Verifying before storing is deliberate: a Digest mismatch must not leave an
  unreferenced Blob in the content-addressed store, which the immutable store never
  reclaims.
- Staged content is transient and is never a published Blob. `uploads/` holds no
  addressable content, so removing it cannot remove a Blob.
- Capacity enforcement is cumulative across chunks, so a client that patches below the
  limit repeatedly is stopped at the same total, not at each request.
- The sweep is amortized on session start rather than scheduled, so a process that
  receives no new session never reclaims its abandoned staging during that idle period.
  A periodic background sweeper would need lifecycle subscription code that this
  decision does not introduce. Startup recovery is coordinated across processes and runs
  only when no Registry holds the lifetime lock; stale files left by a crash may therefore
  remain until the last live instance closes or a later isolated startup.

## Alternatives Considered

- **Keep in-memory session staging and raise the codec limit**: rejected — the limit is
  the mechanism, not the number; it caps a monolithic upload at request memory and keeps
  the per-session heap growth that this decision removes.
- **Store accepted chunks as Blobs per chunk and concatenate at commit**: rejected — the
  content-addressed store is immutable and never reclaims, so unreferenced per-chunk
  Blobs would accumulate as disk garbage, and the Digest of the whole content is only
  computable over the concatenation.
- **Persist sessions durably so they survive restart**: rejected — it would contradict
  ADR 005's transient-session clause and add a durable store with its own recovery rules
  for no MVP benefit; restart discards staged bytes today and that stays the rule.
- **Scheduled background sweep**: deferred — a scheduler subscription is lifecycle code
  the decision deliberately avoids; the amortized sweep plus startup recovery bounds the
  resource without it.

## Evidence

- Scenario `Commit a Blob upload beyond the in-memory body limit within a declared
  capacity` in `features/docker-registry-v2.feature` lowers the codec limit to 1 MB,
  commits a 2 MiB final body (`201`), serves it unchanged, rejects a 9 MiB final body
  against an 8 MiB declared capacity with the typed `413 PAYLOAD_TOO_LARGE`, and asserts
  nothing was published, the session was discarded, and the earlier Blob stays served.
- Scenario `Reclaim staging left by an abandoned Upload Session` stages a chunk with a
  1 ms idle timeout, starts a second session, and asserts the staged file is gone, the
  abandoned session answers `404` to `GET`, `PATCH`, `PUT` and `DELETE`, and its content
  was never published. The working tree also adds a two-instance in-flight write scenario
  that is intended to prove the sweep skips a locked staged file; it has not yet been run
  against the current build.
- Both scenarios failed first for the missing behavior (`expected HTTP 201, got 413` from
  the codec limit; `expected HTTP 404, got 204` for the abandoned session) and pass after
  it: 66 Registry V2 scenarios, 100 tests total (`10` JavaSpec + `90` Cucumber).
- Native probe `acceptance-tests/target/native-upload-staging.py` against executable JAR
  build `d65f154d6ef5fad0` with `-Xmx64m`: a 96 MiB Blob committed in one PUT, a chunked
  6 MiB plus 5 MiB upload committed and served as the exact concatenation, both Blobs
  read back after a restart, `413` with `PAYLOAD_TOO_LARGE` for a 2 MiB commit against a
  1 MiB capacity with nothing published and the session discarded, and staged bytes of an
  abandoned session reclaimed by a later session start (`23` checks).
- Explicit scenario `Qualify a 1200 MiB monolithic Registry V2 Blob commit`, run only through
  `RegistryV2LargeQualificationCucumber`, fixes the test JVM at a 64 MiB maximum heap and sends a
  file-backed 1258291200-byte final PUT. Its first run reset the connection because the HTTP
  adapter retained a deprecated pooled `asByteBuffer()` view until Reactor Netty exhausted the
  67108864-byte direct-memory limit; that was an adapter-boundary defect, not disk staging or
  capacity behavior. After the adapter copied through `toByteBuffer()` and released the pooled
  source, the PUT returned `201`, the Blob served whole with the exact client Digest, the deep
  range survived restart and no staged file remained (compatibility appendix B.2.6).
- Supersedes the in-memory staging clause of ADR 005 for this route; ADR 009 records the
  same staging discipline for the hosted publication route, and ADR 002 stays the
  authority for the immutable content-addressed store this decision publishes into.
