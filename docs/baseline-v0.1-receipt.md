# Magrathea Registry — v0.1 Initial Requirements Baseline Receipt

Baseline ID: `MAGRT-REG-BASELINE-V0.1-20260819`
Status: bounded and immutable until an explicit user-approved change is recorded.
Repository: `/home/paperboy/workspace/projects/magrathea/registry`

## Initial User Intent

Build `magrathea-registry`: a package-manager-agnostic registry where the code never
names any package manager (Maven, Docker, Git LFS). Protocol behavior is carried by
YAML profiles, structurally similar to `ds4-launcher`. Bundled abstract profiles
define behavior (`maven-hosted`, `maven-proxy`, `maven-group`, `docker-hosted`,
`docker-proxy`, `docker-group`); user-defined concrete profiles are actual repository
instances. For the first MVP, remove the database if possible.

## Explicit User-Approved Constraints (verbatim intent)

1. **Spring Reactive + Java 21, honest non-blocking.** The flow must be non-blocking
   end-to-end, not "fake reactive". Production application chains must not call
   `block`, `blockLast`, `subscribe`, `Future.get`, or collect an unbounded stream.
   `subscribe()` only at the runtime boundary. Preserve natural cardinality:
   `Mono<T>` for 0..1, `Flux<T>` for 0..N.
2. **No authentication/authorization in the first implementation.** `AUTH-*`
   requirements are excluded from v0.1.
3. **No string/JSON generator/parsing in the domains.** Domains operate on typed
   value objects (`SnapshotVersion`, `MavenMetadataModel`, `NativePath`,
   `RepositoryRef`). Wire-format parsing/serialization lives in adapters behind
   application ports; no hand-written structured-string concatenation. Digest
   derivation delegates hashing to an application port.
4. **Database-free MVP.** No SQL database. Persistence is replaced by explicit
   stores: immutable SHA-256 blob store, small durable reference store, transient
   upload sessions.
5. **Profile model.** Abstract = behavior bundle; concrete = repository instance.
   Concrete profiles cannot add or replace protocol rules in the MVP.

## Requirement and Acceptance-Criterion IDs (v0.1 scope)

| ID | Requirement |
|---|---|
| `REQ-PRO-001` | Profile compilation: abstract profiles validated, never mounted |
| `REQ-PRO-002` | Repository mounting constraints: hosted/proxy/group, unique mounts |
| `REQ-CAS-001` | Content-addressed blob store: immutable, digest-addressed, dedup |
| `REQ-REF-001` | Atomic reference publication with conditional revision updates |
| `REQ-MVN-001` | Maven release repository behavior |
| `REQ-MVN-002` | Maven SNAPSHOT repository behavior |
| `REQ-MVN-003` | Maven proxy repository behavior |
| `REQ-MVN-004` | Maven group repository behavior |
| `REQ-OCI-001` | OCI Distribution hosted behavior |
| `REQ-ARCH-001` | Reactive architecture guard: no blocking in production chains |

## Ubiquitous Language

Defined in wiki observation `obs-2026-08-19-magrathea-registry-ubiquitous-language-glossary.md`.
Core terms: Registry, Profile, Abstract Profile, Concrete Profile, Repository, Kind,
Mount, Native Path, Blob, Digest, Reference, Revision, Publication.
Maven terms: Release Repository, Snapshot Repository, Timestamped Deployment,
SnapshotState, Metadata-as-commit, BuildNumber, A-level metadata, V-level metadata.
Proxy/Group terms: Upstream, Cache, Revalidation, Negative Cache, Member Order,
First Valid Member, Read-only.
OCI terms: Ping, Upload Session, Manifest, Tag, Blob Mount.

## Quality Constraints (Reactive Gate, Domain Purity, Serialization Gate)

- Production application chains: no `block`, `blockLast`, internal `subscribe`,
  `Future.get`, unbounded materialization.
- Domain source: no Reactor/Spring type, `byte[]`, `ByteBuffer`, `DataBuffer`,
  filesystem/path API, serializer/parser, wire-format logic, crypto provider API,
  ambient clock/random access, or infrastructure repository implementation.
- Wire formats use specialized application ports and maintained libraries.
- Blobs immutable, deterministic canonical metadata, single-writer with conditional
  update (409 Conflict on stale; idempotent on identical duplicate).

## Exclusions (explicitly out of v0.1)

- Authentication/authorization (`AUTH-*`) and TLS.
- Multi-writer / high-availability active-active.
- Docker proxy/group (deferred until OCI hosted conformance passes).
- Non-Maven/non-OCI formats.
- GC and retention policies (deferred).

## Change History

- `2026-08-19`: baseline created from user design conversation; no approved changes.
- `2026-09-02`: user-approved exception to the "no hand-written structured-string concatenation" constraint: the Maven checksum sidecar wire format `<digest-hex>  <basename>` may be constructed manually inside the infrastructure adapter `Sha256ChecksumSidecarGenerator` (application port `ChecksumSidecarGenerator`), because it is a standard Maven checksum sidecar layout with no maintained library producing it. This exception applies only to that sidecar generator and does not relax any other wire-format or domain rule. Recorded in response to requirements-quality-reviewer finding `UNAPPROVED_REQUIREMENT_DRIFT`.
