# ADR 011 — Streamed Upload Session chunk append with range verification after arrival

## Status

Accepted (supersedes the buffered `PATCH` clause of ADR 010). Recorded by the `bdd-java`
workflow as the decision that completes the streamed Upload Session write path.

## Context

ADR 010 moved Upload Session content out of request memory but deliberately left one
request body buffered: the `PATCH` chunk append arrived as a `byte[]` decoded by the
in-memory codec, and only the final `PUT` body was streamed. That split was recorded as
remaining work, not as done. Two consequences stayed open.

First, the asymmetric limit. Accepted content was bounded by the declared capacity, but one
chunk was bounded by `spring.codec.max-in-memory-size` (shipped default 100 MB), so a
client that chose few, large chunks hit a memory wall while one that chose many small
chunks never did. The chunk route therefore still capped object size by request memory,
which is exactly the property ADR 010 removed for the commit route.

Second, the verification order. A buffered chunk knows its length before the session is
touched, so the declared `Content-Range` could be checked against `chunk.length` in one
step. A streamed body has no length beforehand: the declaration has to be split into what
can be checked before the bytes arrive (the start offset and a satisfiable span) and what
can only be checked after they arrive (the span end).

Sessions are also claimed by a concurrent commit. A streamed chunk write that ran while a
commit claimed the session would corrupt the staged content between them, so the chunk
append needs the same ownership discipline the commit already used.

## Decision

The `PATCH` chunk body is streamed into the staged resource behind a session claim, and
its declared range is verified against the bytes that arrived.

- `RegistryV2UploadSessionStore.beginChunk(...)` claims the session exactly the way
  `beginCommit(...)` does: the ownership check runs before the range check, so a request
  for another Repository and image path still gets the unknown-session error without
  disclosing the accepted offset, and a request that arrives while the session is claimed
  gets `UploadBusyException` (`409`), which now covers chunk appends as well as commits.
  The claim keeps the accepted prefix stable while the body streams.
- The application streams the body into the staged resource (`UploadStaging.appendStream`)
  and verifies the declared `Content-Range` only after the bytes have arrived: the start
  offset and satisfiability are checked at claim time, the span end against the staged
  byte count. A declaration that does not match rolls the staged resource back to the
  accepted prefix and releases the claim, so a rejected chunk neither accepts bytes nor
  consumes the session — the contract the buffered implementation already honored.
- Capacity is enforced while the body streams, counted from the accepted prefix. The
  cumulative form of `UploadCapacity.limit` starts its counter at the bytes already
  staged, so a chunk that would push the staged total past `registry.upload.max-size`
  cancels the upstream read at the crossing emission, discards the session and answers
  `413 PAYLOAD_TOO_LARGE` naming the staged total. The same form now backs the final
  commit body, so both routes report the staged total rather than the bytes of one
  request.
- A cancelled or failed stream runs the same rollback, so a client that drops the
  connection mid-chunk leaves the accepted prefix and nothing beyond it. The staging
  adapter now also closes its append handle when the stream errors, which the buffered
  path could not leak.
- The buffered `byte[]` append is removed from the session store and from the
  `UploadStaging` port, because nothing streams a chunk through it any more. Leaving it
  would have kept a second, memory-bound write path addressable.

## Consequences

- A chunk is no longer bounded by request memory: a 96 MiB chunk is accepted by a Registry
  running with a `-Xmx64m` maximum heap, committed with an empty final body and served
  whole. The chunk route and the commit route now share one bound, the declared capacity.
- `Content-Range` correctness is decided after the bytes arrive, which is the only
  ordering a streamed body allows. The rejection semantics are unchanged: `416` with the
  unchanged accepted offset, the session `Location` and the upload UUID, and the session
  stays resumable.
- A session is owned by one in-flight streamed write at a time. A concurrent `PATCH`
  against a claimed session gets the busy error rather than interleaving bytes into the
  staged file, so chunk appends serialize against the staged resource instead of racing
  it.
- Capacity accounting is cumulative across requests, which is what the declared number
  means: it bounds the content, not the request.
- The `PATCH` route no longer needs a codec limit at all, so `spring.codec.max-in-memory-size`
  stops being a protocol constraint for Blob content. The later ADR 012 corrects this decision's
  historical Manifest note: the Manifest handler joins its own body and therefore never used the
  codec limit; it is deliberately materialized under `registry.manifest.max-size` instead.

## Alternatives Considered

- **Keep the buffered chunk append and raise the codec limit**: rejected — it keeps the
  asymmetric bound and the memory wall for few-large-chunk clients, which is the property
  this decision removes.
- **Trust `Content-Length` instead of streaming**: rejected — a chunk may arrive with
  `Transfer-Encoding: chunked`, and trusting a declared length without checking the
  arrived span would let a mismatched `Content-Range` corrupt the staged content.
- **Per-session async mutex instead of the existing claim**: rejected — the claim
  discipline already exists for commits and gives a typed busy error; a second lock
  mechanism would add a lifecycle with no new behavior.
- **Reject a chunk whose declared span exceeds the capacity before streaming**:
  considered and partially adopted — an unsatisfiable or malformed declaration is already
  rejected before the body is read, but a valid span larger than the remaining capacity
  is still a legitimate first chunk of a resumable session, so the cumulative guard
  decides it while the bytes arrive and discards the session, matching the commit route.

## Evidence

- Scenario `Append a chunk beyond the in-memory body limit within a declared capacity` in
  `features/docker-registry-v2.feature` lowers the codec limit to 1 MB, appends a 3 MiB
  chunk (`202`, `Range: 0-3145727`), commits the staged content with its Digest and serves
  it unchanged, then rejects a 9 MiB chunk against the 8 MiB declared capacity with the
  typed `413 PAYLOAD_TOO_LARGE`, asserts nothing was published, the session was discarded
  and the earlier Blob stays served.
- It failed first for the missing behavior (`expected HTTP 202, got 413` from the codec
  limit) and passes after it: 67 Registry V2 scenarios, 101 tests total (`10` JavaSpec +
  `91` Cucumber).
- Existing chunk contracts are unchanged and still pass: invalid ranges answer `416` with
  the accepted offset, session `Location` and upload UUID without consuming the session;
  malformed or empty encodings and numeric overflow are rejected without accepting bytes;
  a valid retry publishes the exact content; out-of-scope requests do not disclose those
  headers.
- Native probe `acceptance-tests/target/native-patch-staging.py` against executable JAR
  build `75e82fca4629812a` with `-Xmx64m`: a 96 MiB chunk accepted by one `PATCH` (`202`,
  `Range: 0-100663295`), committed with an empty final body and served whole as
  `100663296` bytes; a two-chunk upload (`6 MiB` at offset 0, `5 MiB` at the acknowledged
  offset) committed and served as the exact concatenation; a `Content-Range: 0-99`
  declaration over a 1 MiB body rejected with `416`, `Range: 0-0`, the upload UUID and the
  continuation `Location`, the session still answering `204` to `GET` and a valid retry
  then committed and served `1048576` bytes with the matching digest; and `413` with
  `PAYLOAD_TOO_LARGE` naming a staged total of `1053696` bytes against a `1048576` byte
  capacity, with nothing published, the session discarded and no staged file left behind
  (`24` checks).
- Explicit scenario `Qualify a 1200 MiB chunked Registry V2 Blob upload`, run only through
  `RegistryV2LargeQualificationCucumber`, fixes the test JVM at a 64 MiB maximum heap. Its RED
  accepted a 700 MiB first PATCH with `202` before the 500 MiB continuation exhausted the
  67108864-byte direct-memory limit through the adapter's deprecated pooled
  `asByteBuffer()` view. After the adapter copied through `toByteBuffer()` and released the
  pooled source, both chunks returned `202`, their exact 1258291200-byte concatenation committed
  with `201`, served whole and in a deep range after restart, and left zero staged files
  (compatibility appendix B.2.6).
- Supersedes the buffered `PATCH` clause of ADR 010, which stays the authority for disk
  staging, capacity and idle reclaim; ADR 009 records the same streaming discipline for
  the hosted publication route, and ADR 002 stays the authority for the immutable
  content-addressed store.
