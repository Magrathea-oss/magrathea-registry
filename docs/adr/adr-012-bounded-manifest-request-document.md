# ADR 012 — Bounded Registry V2 Manifest request document

## Status

Accepted (closes the request-path materialization that ADR 011, compatibility appendix
B.4.2.1 and B.7, and risk R10 recorded as the remaining work). Recorded by the `bdd-java`
workflow as the decision that bounds the last request body the Registry reads into memory.

## Context

Every write route that accepts whole objects had already been moved to disk staging under a
declared capacity — hosted publication in ADR 009, the Upload Session commit in ADR 010 and
the chunk append in ADR 011. One request body was still read into memory: the Registry V2
`PUT` Manifest document. That route has to hold the whole document, because the published
Digest is computed over the exact bytes of the document and the descriptor validation walks
the `config` and `layers` entries, or the index `manifests` entries, as a parsed tree.
Neither the digest nor the validation can run over a stream, so the materialization is
intentional. What was missing was a bound on it.

The documentation claimed `spring.codec.max-in-memory-size` (shipped default 100 MB) bounded
that document. It did not, and it could not: the route takes its body as a
`Flux<DataBuffer>` and joins the buffers itself in `RegistryV2Controller.boundedDocument(...)`, so
the request never passes through the codec that limit governs. The measurement: executable
JAR build `7a8a8194fe72f586…` started with a `-Xmx512m` maximum heap and the shipped 100 MB
codec limit received a 157286400 byte request body at a Manifest address and answered `400`
with the typed `MANIFEST_INVALID` error after reading the whole body, with a process peak
resident set of 781552 kB and nothing stored. Raw diagnostics are under
`acceptance-tests/target/manifest-unbound-pre-fix/`. The consequence is the shape of the
defect: a client could ask the Registry to hold as many bytes as it chose to send, on a route
whose only declared number was one the route never consulted.

## Decision

The Manifest request document is bounded by a declared number, the bound is enforced while the
body arrives, and the document stays materialized below that bound.

- `registry.manifest.max-size` is the declared bound, in bytes, with a default of `4194304`
  (4 MiB). It is a document bound, not a capacity for Blob content: the two Upload Session
  write routes stay under `registry.upload.max-size` from ADR 009 and ADR 010, and the
  Manifest bound does not apply to them.
- `RegistryV2Controller.boundedDocument(...)` counts `readableByteCount()` per arriving
  `DataBuffer` against the bound. Spring's bounded `DataBufferUtils.join` owns and releases the
  collected, crossing and cancellation-discarded pooled buffers; the controller does not release
  the crossing emission separately. When the join raises `DataBufferLimitException`, the adapter
  preserves the observed crossing count in its typed error and cancels the rest of the request
  body, so later bytes are not held. The rejection renders as the Registry's own
  `413 PAYLOAD_TOO_LARGE` error document with the code `PAYLOAD_TOO_LARGE`, not as a framework
  error document.
- Enforcing the bound during arrival rather than after aggregation is the property that was
  decided, not merely the rejection status code. Its observable consequence is the reported
  crossing byte count: the executable specification asserts that a 12 MiB Manifest document
  against a 1 MiB bound is stopped at `1056768` bytes, 8 KiB past the bound. A bound enforced
  after aggregation would have reported the whole body, and a client that sent a body far
  beyond the bound would have been read in full before the rejection was decided.
- Below the bound the document is still aggregated and validated as a whole, exactly as
  before, because the Digest must be computed over the published bytes and the declared
  descriptors must be resolved against the published references. The scenario
  `Reject a Manifest document beyond the declared document bound` keeps both halves: a 1 MiB
  document publishes and is served byte-identically under a 4 MiB bound, and an 8 MiB document
  is rejected with the typed error and publishes no reference.
- The bound is configuration, not a constant. It applies on read as well as write: Registry V2
  GET and HEAD first resolve the immutable Blob size and reject a representation above the current
  bound with typed `413 PAYLOAD_TOO_LARGE` before calling the byte-array read. This also closes the
  Native Path bypass, where a large document could otherwise be published through the generic
  hosted route and later materialized by the V2 Manifest read. A scenario publishes a 2 MiB
  document through that route under a 1 MiB V2 bound and verifies typed rejection for both GET and
  HEAD.

## Consequences

- A Manifest document beyond the declared bound cannot be published through Registry V2 even when
  it is well-formed, and a rejection publishes nothing: no Tag reference is created and no content
  is stored. If generic hosted Native Path publication creates an oversized document at a V2
  Manifest address, V2 GET and HEAD reject it before loading the content. Operators who need a
  larger representation raise `registry.manifest.max-size` deliberately, as they already raise the
  upload capacity.
- Peak request memory on the V2 write route is the declared bound plus one inbound buffer; peak
  stored-document read memory is bounded by the same configured maximum, instead of whatever a
  generic hosted route previously published. The recorded contrast is direct: the same route held
  781552 kB of peak resident set for a 150 MB body before this decision, and rejects that body
  at the bound afterwards.
- The correction to the documentation is part of this decision. `spring.codec.max-in-memory-size`
  now bounds only the request bodies the Web codecs decode into one object, which in this
  Registry is the profile compilation document; it bounded neither the streamed content routes
  nor the Manifest document, and the configuration comments say so.
- The JSON parser's own document constraints are not treated as a request bound. A document
  whose single annotation string exceeds the parser's string-length limit (Jackson 2.21.2 on
  this classpath) is rejected as `MANIFEST_INVALID` after the whole body has been read. That
  rejection is a parser limit, it arrives as `400` rather than `413`, and nothing relies on it
  as a size control.
- Request-path materialization stops being an open gap. The later 1200 MiB qualification closes
  R10's stated 1.1 GiB-or-larger bracket. ADR 013's server-managed Pacman publication is implemented
  for tested release fixtures; release-level crash, concurrency and lifecycle qualification remains
  open under R11. The Manifest document is
  bounded, and both its rejection and its enforcement point are asserted by `@partial` scenarios
  in the Registry V2 feature. A later ownership slice additionally asserts that cancellation
  drops no pooled-buffer release error; this closed R14 after an honest RED captured the former
  double release.
