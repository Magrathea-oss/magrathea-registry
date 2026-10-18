# ADR 013: Server-managed Pacman release publication with default, optional signing

## Status

Accepted on 2026-09-27 by explicit user decision. Bounded precursors are implemented:
profile compilation carries effective `SERVER` when `signing` is omitted and explicit `DISABLED`
from `signing.mode: disabled`; a package-only request is bounded and staged on disk; the staged
bytes are streamed through `DigestCalculator` to compute the SHA-256 package Digest before any
signing attempt; and a Pacman
archive inspector reads `.PKGINFO` to derive name, version, architecture and canonical Native Path
without using the HTTP filename. Real `makepkg 7.1.0` fixtures qualify both `x86_64` and `any`
metadata as `os/{arch}/{pkgname}-{pkgver}-{arch}.pkg.tar.zst`, while a bounded Zstandard archive
without `.PKGINFO` proves malformed content gets `422 PACKAGE_INVALID` with its computed Digest.
A generated malformed matrix also proves corrupt Zstd, truncated archive, oversized `.PKGINFO` and
unsafe `.PKGINFO` identity handling. A malformed archive is not retained. An inspected valid package is stored as an immutable Blob and
recorded as an immutable package release candidate; the default unconfigured signing
adapter then reports the candidate identifier with typed `503 SIGNING_UNAVAILABLE` while both
transient staging resources are removed. Candidate retention survives Registry restart and an
identical retry reuses the same candidate. A second submission with the same canonical identity but
a different Digest in the same Repository is rejected with `409 PACKAGE_CONFLICT` before
persisting the new content, and the retained candidate is unchanged. A per-Repository identity
reservation spans lookup, Blob persistence and candidate recording so concurrent submissions cannot
replace its identity index or retain the losing Blob. Separate Repositories use independent identity
indexes while reusing globally content-addressed Blobs. A GnuPG-backed package signer is now
implemented behind the signing port and its detached signature is verified by an isolated Cucumber
scenario; missing-key failure is typed and fail-closed. Metadata signing, generated metadata,
complete release sets and the current-pointer switch remain unimplemented, and no Pacman go-live
claim follows from this ADR.

## Context

The current hosted route stores whatever bytes a publisher sends at a Native Path. The
existing Pacman acceptance evidence therefore prepares a database, file list, package and
detached signatures outside the Registry and publishes them separately. It proves that a
real client can refresh, verify and install those bytes, but it does not constitute a
repository publication workflow.

That mechanism cannot maintain a rolling repository safely. Native Path references are
immutable: different bytes published again at `os/{arch}/{repository}.db` receive
`409 REFERENCE_EXISTS`. Even if replacement were enabled, independently replacing a package,
its signature, the database and the file list would expose partially updated repository state.
This is risk R11.

The required workflow has now been clarified: the publisher submits package content, and the
server owns package inspection, metadata generation, signing and publication. The server is the
release authority by default, but an operator may explicitly configure an unsigned repository.

Nexus Repository was considered as an external reference. Its hosted APT and Yum repositories
accept packages and generate repository metadata server-side. Nexus signs generated metadata
when configured, but explicitly does not sign the package itself; package signing remains a build
responsibility. Its metadata rebuild is asynchronous and eventually consistent rather than an
immutable release-set switch. Magrathea deliberately adopts the useful package-only publication
boundary while choosing stronger publication atomicity and, by user decision, default server-side
package signing. See the Sonatype documentation for
[APT repositories](https://help.sonatype.com/en/apt-repositories.html),
[Yum repositories](https://help.sonatype.com/en/yum-repositories.html), and
[GPG signatures for Yum](https://help.sonatype.com/en/gpg-signatures-for-yum-proxy-group.html).
The current public APT implementation was inspected at
[`sonatype/nexus-public` commit `0a8a425d`](https://github.com/sonatype/nexus-public/tree/0a8a425daa4b37e924ca11e4637a41afce7b115c/public/common/components/formats/nexus-repository-apt):
it parses the submitted package, derives its path, records package metadata and schedules a
coordinated asynchronous rebuild; the rebuild writes package indexes before the Release and its
signatures rather than switching an immutable generation pointer.

## Decision

### One server-managed publication command

A Pacman publisher submits one package body to a concrete hosted Pacman Repository. It does not
publish the repository database, file list, package signature, or metadata signatures. The
server:

1. streams the package into bounded on-disk staging and computes its Digest;
2. parses and validates the package metadata needed for its canonical identity and Native Path;
3. applies the Repository's signing policy;
4. derives the next database and file list from the currently published release plus the new
   package;
5. creates every package, metadata and signature reference in a new immutable release set;
6. validates that release set; and
7. changes the Repository's current-release pointer with one expected-revision compare-and-set.

The response reports success only after the pointer switch. Generated metadata and signature
paths are Registry-owned and reject direct client publication.

The implemented precursor first uses the technology-neutral `DigestCalculator` port to reduce the
staged cold stream to its SHA-256 package Digest, then uses the `PacmanPackageInspector` port.
`FilesystemPacmanPackageInspector` spools the bounded stream beneath `registry.data-dir`, reads the
Zstandard tar archive with Apache Commons Compress and zstd-jni, bounds the deliberately whole
`.PKGINFO` document at 1 MiB, and removes its copy before returning. A malformed archive is typed
`PacmanPackageInvalidException`, mapped to `422 PACKAGE_INVALID`, and the service retains the
already-computed Digest for the public outcome. `PacmanPackageIdentity`
derives `os/{arch}/{pkgname}-{pkgver}-{arch}.pkg.tar.zst`. The public `503` outcome carries the
computed Digest and immutable candidate identifier. An inspected package is replayed from disk
through `BlobStore.storeStreamed`, then recorded through `PacmanReleaseCandidateStore` under
`release-candidates/{digest}.json`. Candidate retention is not Publication: it creates no
Reference, signature, database, file list or current pointer. Real `makepkg 7.1.0` fixtures qualify
the `x86_64` and `any` canonical identity mappings; other architecture strings remain unqualified. An
isolated native Pacman 7.1 probe installs an `any` package when the repository exposes it under the
client's `os/x86_64` directory, while `.PKGINFO` still derives canonical identity `os/any`. The distribution route now resolves package and signature requests beneath a client-architecture
path back to that canonical reference without changing package identity. Generated repository indexes
must still include `any` packages for each supported client architecture; that index-generation and
supported-architecture policy remain unimplemented.

### Signing is enabled by default and explicitly optional

The Repository signing policy has two initial modes:

- `SERVER` is the default when the profile omits the policy. The server emits the detached
  package signature and the signatures required for the generated Pacman database and file list.
- `DISABLED` is an explicit per-Repository opt-out. The server still generates and atomically
  publishes the database and file list, but emits no signature assets. Client configuration must
  deliberately permit that unsigned Repository.

The policy is part of the concrete Repository configuration, not a per-request publisher option.
A publisher therefore cannot bypass signing. The implemented compiler represents it with the typed
`RepositorySigningPolicy`, resolves omission while instantiating a Repository and exposes the
stable lower-case effective mode in the compiled Repository view. The partial publication service
consumes `SERVER`, stages and inspects the bounded package request, then delegates the replayable
content to `PacmanPackageSigner`. When no GPG settings are supplied, the default
`UnavailablePacmanPackageSigner` returns only the typed unavailable failure: it creates no signature
and never weakens the request to unsigned publication. When an external GnuPG home and public key id
are configured, `GpgPacmanPackageSigner` streams the package to GnuPG and returns its detached
signature, key id and primary-key fingerprint. The composition root rejects a keyring path under
`registry.data-dir`; the keyring, private-key files and any agent credentials remain outside YAML,
Blob storage, logs and error responses. GnuPG diagnostics are discarded, and missing key, process
failure, a signature-output bound violation or the configured default 15-minute process timeout
maps to the typed unavailable outcome. The timeout is configurable with
`registry.pacman.signing.gpg.timeout`. An isolated Cucumber scenario verifies the returned signature
using the exported public key. Package signature
success still yields `501 PUBLICATION_NOT_IMPLEMENTED` until the rest of release generation and
atomic publication is implemented.

`SERVER` is fail-closed. A missing, expired, rejected or unavailable signing key aborts the
publication with a typed signing failure. The server never converts that failure into an unsigned
release. The previously current release stays current.

Package and metadata signing may use different configured key identifiers. Application and
domain types carry key identifiers and signing outcomes, never private key material. Private keys
are resolved only behind signing ports implemented by a signing agent, KMS or HSM adapter. They
are not stored in the Blob store, release-set documents, YAML profile body, logs or error
responses. Public-key distribution and rotation are operational responsibilities that must be
qualified before deployment.

### Immutable release sets and one mutable pointer

Packages, generated metadata and signatures are immutable content. A release set is an immutable
document identifying the complete content needed for one Pacman repository generation. The only
mutable repository state is the small current-release pointer.

The pointer update uses the revision observed when generation began. A competing successful
publication causes a typed conditional-update conflict; an incomplete losing candidate is never
made current. Automatic merge or unbounded retry is not part of this decision.

An identical package identity and Digest under the same signing policy and key generation is an
idempotent submission: the server reuses the recorded package, signatures and release result
instead of creating fresh time-dependent signature bytes. The same package identity with different
content is a typed conflict. Key rotation and deliberate re-signing create a new release through an
explicit operation; they are not accidental consequences of retry.

A failure before the pointer switch leaves the old release visible. A successful switch can only
reference a complete, validated release. Previous release sets and all package content they
reference remain available for rollback and for clients that obtained an older database;
retention and garbage collection are separate policies.

This is a current-state repository and conditional pointer update, not event sourcing.

### Consistency boundary

The atomic pointer prevents a server-visible state containing only part of a generated release.
Pacman performs database, detached-signature and package requests separately, however. A client
whose requests straddle a pointer change can still cross generations unless native-client
behavior or a protocol-compatible generation-pinning mechanism prevents it. No session-wide
snapshot guarantee is claimed until that case is exercised with a real Pacman client.

### Layer ownership

The HTTP adapter performs `extract -> delegate -> response`. An application service orchestrates
staging, inspection, signing, generation and the conditional pointer switch. Pacman archive
parsing, repository database encoding and signature-provider integration remain behind dedicated
ports and adapters. `PacmanPackageIdentity` is an immutable application protocol document, not a
domain aggregate. None of those concerns enters the pure domain model or the generic Blob store.

## Consequences

- A publisher no longer constructs or uploads Pacman metadata documents.
- Default server signing makes the Registry a release authority and expands its authentication,
  authorization, audit, key-custody and key-rotation obligations. Detached-signature timestamps
  must not make identical publication retries non-idempotent.
- An unsigned Repository remains possible, but only through visible configuration; signer failure
  cannot silently weaken it.
- The immutable Blob store and deterministic reference model remain intact. Rolling repository
  publication is represented by an immutable generation plus one conditional current pointer,
  rather than by overwriting every stable Native Path.
- The existing direct-publication Pacman scenarios remain valid evidence for the current read and
  streaming primitives. They are transitional setup behavior, not evidence that this decision is
  implemented. The replacement gate prohibits removing them until the server-managed workflow
  passes the same native refresh, install, signature, range, restart and large-content matrix.
- The current inspector temporarily holds a second compressed package copy under `inspections/`
  so its blocking maintained archive readers can consume a file without violating the reactive
  port. The copy is removed before the response, but storage amplification and package sizes beyond
  the 15,077-byte `x86_64`, 15,037-byte `any` and 15,138-byte identity-conflict fixtures plus the
  four generated malformed shapes are not yet qualified beyond their canonical cases.
- Orphan release-candidate retention, rollback, key rotation, crash recovery, architecture
  strings beyond the qualified fixtures and cross-request generation changes require explicit
  behavior slices before go-live. Package candidates are now retained and their identity-conflict
  policy is implemented, but candidate lifecycle, retention and garbage collection remain
  unimplemented.

## Alternatives Considered

### Publisher builds and uploads every metadata file

Rejected. It is the current transitional behavior, places repository invariants outside the
server and cannot atomically update the multi-file set.

### Mutable in-place replacement of database and signatures

Rejected. Conditional replacement of individual paths does not create a repository-wide
consistency boundary and has poor crash and rollback behavior.

### Nexus-compatible metadata-only signing

Not selected as the default. It keeps package provenance with the build system and is a useful
reference model, but the user chose the Registry as the default package and metadata signing
authority. A future pre-signed-package mode requires a separate decision; it must not be inferred
from `DISABLED`.

### Silent unsigned fallback when signing is unavailable

Rejected. It turns an operational signing failure into an undetected security downgrade.

## Executable Requirements and Current Evidence

`features/profile-compilation.feature` records one `@config-only` Scenario Outline:
its two examples prove that an omitted policy compiles to `server` and explicit
`signing.mode: disabled` compiles to `disabled`. `features/pacman-hosted.feature` records fourteen
`@partial` package-only precursors. A package-only request to the explicitly disabled Repository
returns typed `501` before staging or candidate retention, so compiled opt-out is not reported as
successful unsigned publication. A real
15,077-byte `makepkg 7.1.0` `x86_64` fixture with SHA-256
`fc51ae30174cf2c41fd63a53fe3360293d6263c5e55ed0b1f7e7b1589fc8b857` and a 15,037-byte `any`
fixture with SHA-256 `d12c75dc4a90f646926961e09d2d50f9fcc6cdc4cade60cb53202dd507fcaa64`
prove that an unrelated HTTP filename is ignored and `.PKGINFO` yields package
`magrathea-pacman-fixture`, version `1.0.0-1` and canonical Native Paths for `x86_64` and `any`.
The same scenarios assert the Registry-computed `packageDigest` returned with the fail-closed
outcome. A 196-byte valid Zstandard archive without `.PKGINFO`, SHA-256
`f0d585c2382ee2ce9cd76e2fa250c9d4d730877c298900b01eaf69a575de1f75`, proves that inspection
failure gets `422 PACKAGE_INVALID` and reports the malformed submission's Digest, leaving no
staged content. A generated malformed matrix covers a corrupt Zstd frame, a truncated archive, an
oversized `.PKGINFO` entry and an unsafe `.PKGINFO` identity field; each gets typed `422` with the
Digest of the exact submitted bytes and retains no candidate or staged content. With the default unconfigured
signer, a package-only request gets `503 SIGNING_UNAVAILABLE`, existing published bytes remain
unchanged, no unsigned output becomes visible, and upload plus inspection staging is empty after
the response. A separate scenario proves the package content and its release-candidate document
persist across restart and an identical retry reports the same candidate identifier. A separate
fixture with the same canonical `magrathea-pacman-fixture 1.0.0-1 x86_64` identity but SHA-256
`12685cccd103dc21f850e84f80fb8b4313c70062172afe8abad4b72ebac8a9e0` proves that a second submission
under that identity gets `409 PACKAGE_CONFLICT`, reports the rejected and existing Digests plus the
existing candidate identifier, and persists no candidate under the rejected Digest. A concurrent
2 MiB submission scenario proves the per-identity reservation retains exactly one candidate,
returns one signing-unavailable outcome and one conflict, and stores no Blob for the rejected Digest.
A two-Repository scenario proves the same package identity with different bytes is retained independently in the second Repository while a conflicting retry in the first remains `409`. Startup migration tests prove that an explicitly configured legacy Repository mapping scopes old indexes before deleting them and that missing mapping fails startup without deleting legacy data. A configured GnuPG signer consumes three package buffers, returns a detached signature that verifies in an isolated public-key keyring, and returns a typed unavailable outcome without disclosing an absent key id. A second ephemeral key changes the reported key-generation fingerprint, but release-level re-signing remains unimplemented; successful package signing alone still fails with `501`. Three complete-publication scenarios remain `@not-implemented`: default signed publication, explicit unsigned publication, and preservation of a real current-release pointer when a configured authority becomes unavailable. Existing native
probes establish serving, real-client verification of publisher-created signatures, streaming,
range and restart behavior. The GnuPG adapter qualifies package signing only; generated-metadata
signing and atomic release publication remain unimplemented.
