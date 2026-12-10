# ADR 009 — Streamed hosted publication with on-disk staging and a declared upload capacity

## Status

Accepted and applied (2026-09-21). Supersedes the in-memory staging clause of
link:adr-005-mvp-database-free.md[ADR 005] for the hosted artifact publication route.

## Context

The hosted artifact publication route decoded the request body into a byte array
(`@RequestBody Mono<byte[]>`) and handed that array to the Blob store, so an accepted
publication was bounded by `spring.codec.max-in-memory-size` (100 MB). The limit was measured:
a 120 MiB publication of a Pacman package was rejected with `413 Payload Too Large`
(compatibility appendix B.2.2). The local package cache holds ROCm-class packages between
1.1 GiB and 1.4 GiB, so the buffered write path made the Pacman distribution capability
unusable at real package sizes, and multi-gigabyte Hugging Face and Git LFS objects even more
so.

The byte-range slice had already made the *read* path of the distribution mirror layout a
chunked stream. The write path was the remaining resource limit, and ADR 005 recorded upload
staging as in-memory, which is what needed reconciling.

ADR 002 requires an immutable content-addressed Blob published atomically, and ADR 004 requires
publication that leaves a pending Reference invisible. Neither forbids staging on disk.

## Decision

* The hosted artifact publication route reads the request content as a stream
  (`Flux<DataBuffer>`) and converts each buffer into a heap `ByteBuffer` of the same bounded
  size, releasing the pooled buffer, so the application port layer receives the technology-neutral
  `Flux<ByteBuffer>` and never a Spring type.
* The `BlobStore` port gains `storeStreamed(Flux<ByteBuffer>)`. `FilesystemBlobStore` stages the
  streamed content to a temporary file in the Blob directory, updating the maintained JDK
  `SHA-256` provider per written byte with a fixed 64 KiB scratch buffer, then atomically moves
  the completed file to its Digest address. The create-if-absent and dedup rules are the same as
  the buffered write, and an existing Digest address is never overwritten.
* A failed or cancelled publication discards its staging entry; a partial stream never becomes
  observable at a content address. A staging entry that survives termination is removed by the
  existing startup recovery pass, which already deletes `blob-*` temporary files.
* Accepted content is bounded by an **explicitly configured upload capacity**
  (`registry.upload.max-size`, default 16 GiB) enforced by the `HostedArtifactService` use case:
  a declared `Content-Length` above the capacity is rejected before a single byte is staged, and
  a stream with no declared length is rejected at the emission that crosses the capacity. Either
  rejection publishes nothing — no Blob is committed and no Reference is created — and surfaces
  `413` with the typed `PAYLOAD_TOO_LARGE` error document.
* The in-memory codec limit no longer bounds this route. At this decision's acceptance the
  Registry V2 Upload Session still buffered request bodies; ADR 010 and ADR 011 later superseded
  that condition, and ADR 012 gave the deliberately materialized Manifest document its own
  declared bound.

## Consequences

* Publications are bounded by declared capacity and by disk, not by request memory. Measured: a
  120 MiB publication completes and is served back whole and in byte ranges by a Registry running
  with a `-Xmx64m` maximum heap. The later explicit Cucumber qualification raises that evidence to
  1258291200 bytes (1200 MiB): publication returns `201`, whole read and a deep range are
  byte-identical before and after restart, and no staged file remains under the same maximum heap
  (compatibility appendix B.2.2).
* ADR 005's classification of transient upload staging as *in-memory* is superseded for this
  route: staging is now on-disk, still transient and never referenced, and still lost by design on
  restart. The database-free decision itself is unchanged.
* At this decision's acceptance the Registry V2 upload session store still accumulated byte
  arrays and the remaining read routes still buffered content. ADR 010, ADR 011 and the later
  read slices supersede that historical limitation; it is retained here only as the boundary of
  the decision, not as a current-system claim.
* The streamed write inherits the existing durability gap rather than fixing it silently: neither
  the buffered nor the streamed write performs `fsync` or a parent-directory `fsync`, so the full
  atomic-publication wording of ADR 002 is not implemented today. This is recorded as a
  documentation gap in the compatibility appendix (B.7) instead of being claimed as satisfied.
* The declared capacity is a policy number in configuration, not an inferred filesystem limit:
  the shipped `application.properties` records a 16 GiB default, and the acceptance scenario
  lowers the codec limit and the capacity together so the streamed behavior and rejection are
  both observable. The original 4 GiB default was raised after a 7.82 GB Pacman archive was
  successfully published and served on `.161`; the bound remains finite and operator-configurable.
