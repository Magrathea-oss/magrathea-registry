# ADR 013: Server-managed Pacman release publication with default, optional signing

## Status

Accepted on 2026-09-27 by explicit user decision. The core server-managed publication path is
implemented: concrete Repositories compile the default `SERVER` or explicit `DISABLED` policy;
package-only requests are staged, digested and inspected from `.PKGINFO`; immutable candidates and
release sets are persisted; `repo-add` generates database and file-list archives; a configured
GnuPG authority signs packages and metadata; and the complete release becomes current through one
conditional pointer switch. Invalid package shapes return `422 PACKAGE_INVALID`; identity conflicts
return `409 PACKAGE_CONFLICT`; signing or metadata-generation failure preserves the current release
and fails closed. Acceptance tests cover signed and explicitly unsigned publication, architecture
`any`, metadata and package signatures, restart/range reads, idempotency, stale pointer revisions,
key-generation changes, and failure preservation. A Pacman 7.1 probe against the packaged Registry
verifies and installs a Registry-generated signed release after restart. The evidence includes one
pre-pointer crash point, same-process publication races, prior-release asset retention, cancellation
during `repo-add` generation, package and generated-metadata GPG signing and current-pointer staging,
and fail-closed detection of requests straddling generations. The current native probe was rerun on
2026-10-19 after the monotonic sequence and process-lifetime OS-lock changes; the pointer-switch,
package-identity and six-index legacy-migration races passed once. Earlier three-consecutive-run
race evidence predates those changes. Other
crash cut points, process-stop injection during legacy-index migration and repair of corrupt legacy indexes, reclamation of metadata Blobs completed before cancellation, explicit rollback and garbage collection,
one actual 7,820,346,553-byte unsigned package archive passed publication and exact readback on `.161` with an explicit 10 GiB capacity and generated metadata; the new 16 GiB default, large-release restart and native installation remain unqualified. Signed publication above 1536 MiB, a stable client error response for underreported Content-Length and an actual aarch64 host/binary also remain unqualified;
no broader go-live claim follows from this ADR.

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
path back to that canonical reference without changing package identity. The configured client-architecture list defaults to `x86_64`, and a Cucumber scenario verifies
`any`-package indexing for both `x86_64` and `aarch64`. A native Pacman 7.1 probe against a
Registry-generated signed release installs an `any` package through the client's `os/x86_64`
directory, while `.PKGINFO` preserves canonical identity `os/any`. The distribution route resolves
package and signature requests beneath each configured client-architecture path back to that
canonical asset. Pacman 7.1 also installed the `any` package with `Architecture = aarch64`; an actual aarch64 host or Pacman binary remains unqualified.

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
stable lower-case effective mode in the compiled Repository view. The publication service stages and inspects package-only submissions, persists immutable package
and metadata Blobs, creates package and generated-metadata signatures through
`PacmanSigningAuthority`, asks `repo-add` to produce native database and file-list archives, records
an immutable release set, and switches the current pointer conditionally. When no GPG settings are
supplied, the default `UnavailablePacmanSigningAuthority` returns only the typed unavailable failure
and never weakens a `SERVER` request to unsigned publication. When an external GnuPG home and key id
are configured, `GpgPacmanSigningAuthority` streams package or metadata content to GnuPG and returns
its detached signature, public key id and primary-key fingerprint. The composition root rejects a keyring path under
`registry.data-dir`; the keyring, private-key files and any agent credentials remain outside YAML,
Blob storage, logs and error responses. GnuPG diagnostics are discarded, and missing key, process
failure, a signature-output bound violation or the configured default 15-minute process timeout
maps to the typed unavailable outcome. The timeout is configurable with
`registry.pacman.signing.gpg.timeout`. An isolated Cucumber scenario verifies the returned signature
using the exported public key; the native Pacman 7.1 probe verifies Registry-generated package,
database and file-list signatures. Missing-key and metadata-generation failures preserve the
previous current release and do not expose unsigned output.

`SERVER` is fail-closed. A missing, expired, rejected or unavailable signing key aborts the
publication with a typed signing failure. The server never converts that failure into an unsigned
release. The previously current release stays current.

The configured Repository signing authority currently signs both package and generated metadata
content with the same GPG key. Application types carry public key identity and signing outcomes,
never private key material. Private keys are resolved only behind the signing port and remain
outside the Blob store, release-set documents, YAML profile body, logs and error responses.
Public-key distribution, rotation and deliberate release-wide re-signing remain operational
responsibilities that must be qualified before deployment.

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
Pacman performs database, detached-signature and package requests separately, however. The native
Pacman 7.1 probe deliberately changed the current pointer after returning the old database and
before serving its signature. Pacman rejected the mismatched signature and aborted database
synchronization; it did not accept a mixed generation. This is fail-closed integrity behavior, not a
session-wide snapshot: clients must retry after the mismatch, and the Registry does not pin later
requests to the database generation a client previously fetched.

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
- Transitional direct-publication scenarios remain useful evidence for read and streaming
  primitives, but production Pacman profiles now reject direct Native Path writes. The package-only
  publication path has passed focused Cucumber checks and a native Pacman 7.1 refresh, file-list,
  signature and install probe after Registry restart. Cucumber also verifies competing publications
  and retention of the previous immutable set and its assets. Native probes exercise an `Architecture
  = aarch64` client and a forced process stop after `repo-add` generation but before the pointer
  switch. A native barrier-controlled race between two Registry processes sharing one data directory
  produces one successful pointer switch and one typed conflict while retaining both candidates.
  A separate native race submits different package bytes with the same `.PKGINFO` identity through
  two Registry processes; one receives `201`, the other `409 PACKAGE_CONFLICT`, and the losing Blob
  is absent. Both cross-process publication/identity races passed three consecutive probe invocations. A concurrent-startup probe also migrated six legacy identity indexes in two Registry processes, preserving candidate documents and Blobs; it passed three consecutive invocations. The replacement
  gate still requires remaining crash cut points, direct process-stop injection during migration and repair of a corrupt legacy index; restart recovery from both valid indexes and corrupt scoped-replacement fail-closed/retry are covered. Cancellation
after current-pointer reference staging; streamed metadata-asset cancellation cleanup is covered, but reclamation of any completed metadata Blob, rollback operations, garbage collection and the larger content matrix remain open before lifecycle behavior can be described as fully qualified.
- The current inspector temporarily holds a second compressed package copy under `inspections/`
  so its blocking maintained archive readers can consume a file without violating the reactive
  port. The copy is removed before the response, but storage amplification and package sizes beyond
  the 15,077-byte `x86_64`, 15,037-byte `any` and 15,138-byte identity-conflict fixtures plus the
  four generated malformed shapes are not yet qualified beyond their canonical cases.
- Package candidates are retained and identity conflicts are repository-scoped. One injected
  process stop after `repo-add` has generated metadata but before the current-pointer switch is
  qualified: restart preserves the old release and removes the abandoned metadata workspace. A
  barrier-controlled race between two Registry processes sharing the data directory verifies one
  conditional-switch winner, one `409` conflict, retention of both candidates and visibility of only
  the winner. The native probe also qualifies cross-process identity reservation: of two distinct
  2 MiB packages with one `.PKGINFO` identity, only the winning candidate and Blob are retained and
  served after restart. These races passed three consecutive native-probe invocations. Other
  durable-write crash points, direct process-stop injection during migration and repair of a corrupt legacy index; restart recovery from both valid indexes and corrupt scoped-replacement preservation-and-retry are covered. Cancellation after current-pointer reference staging removes the uncommitted session and preserves the previous release; cancellation during streamed metadata Blob storage removes the in-flight temporary file, workspace and upload staging while retaining the candidate and prior release; reclamation of any completed metadata Blob, an explicit rollback operation and garbage-collection policy remain unqualified. Cucumber verifies cancellation during incomplete ingestion, package GPG signing, generated-metadata
  signing, and `repo-add` generation. Signer and metadata subprocesses terminate as applicable;
  workspaces are cleaned, candidate retention matches the publication stage, and the current release
  remains unchanged. Ordinary publication rejects
  signing-generation changes with `409 SIGNING_GENERATION_CHANGED`; a deliberate release-wide
  re-signing operation is not yet implemented. The native Pacman binary ran on x86_64 with both
  `Architecture = x86_64` and `Architecture = aarch64`; an actual aarch64 host/binary and larger
  release fixtures remain unqualified.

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

`features/profile-compilation.feature` includes a `@config-only` Scenario Outline whose two
examples verify the effective `server` default and explicit `disabled` mode. The Pacman feature
contains 47 scenario declarations: 8 are `@implemented-and-validated` and 39 remain `@partial` while the wider
lifecycle and operational qualification is incomplete. A real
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
A two-Repository scenario proves the same package identity with different bytes is retained independently in the second Repository while a conflicting retry in the first remains `409`. Startup migration tests prove that an explicitly configured legacy Repository mapping scopes old indexes before deleting them and that missing mapping fails startup without deleting legacy data. A simulated interrupted state with a valid scoped replacement beside the legacy index is recovered on restart by deleting the legacy index. A corrupt scoped replacement instead makes startup fail closed while preserving both indexes and the candidate; removing it then permits migration. Direct process-stop injection during migration and repair of a corrupt legacy index remain unqualified. Candidate-retention scenarios verify restart recovery, same-identity conflict handling,
Repository-scoped identity indexes, per-identity concurrent reservation, and explicit legacy-index
migration. Signing scenarios verify detached package signatures with an isolated public key,
external keyring custody, fail-closed missing-key behavior, and rejection of a keyring inside
`registry.data-dir`. Publication scenarios exercise complete signed and explicitly unsigned flows,
generated native database and file-list documents, metadata-generation failure, architecture `any`
indexes for configured `x86_64` and `aarch64` clients, current-release range reads after restart,
idempotent retry, stale-revision rejection, direct-write denial, signing-generation conflict,
same-process competing publication outcomes, previous-release retention after publication,
cancellation cleanup for an incomplete staged request, cancellation during package and generated-metadata
GPG signing, cancellation while `repo-add` is active, and cancellation while generated metadata is streaming into Blob storage.
The downstream-cancellation scenarios verify subprocess termination, metadata-workspace cleanup,
candidate retention and unchanged current revision/database. A controlled large-metadata scenario cancels during the first in-flight metadata Blob write and confirms the partial Blob temp is removed; any completed immutable metadata Blob remains subject to the undecided reclamation policy. A separate pointer-switch cancellation
scenario holds the reference commit claim and cancels after a staging session appears; the uncommitted
session is removed, the candidate remains, and the previous revision/database stay current. Once the commit marker is created, marker and parent-directory forcing completes despite worker-thread cancellation; the interrupt is restored afterward so a visible publication cannot be left midway through its durability boundary. A separate restart test reconstructs an uncommitted current-pointer session plus an orphan claim and verifies startup recovery removes both without changing the current revision/database; this tests recovery from the persisted crash state, not process-kill injection at the write boundary. Another restart test reconstructs an incomplete `blob-*.tmp` store write and verifies startup removes it while preserving the current package release; it likewise tests recovery from the persisted state rather than injecting a process stop during the write. The focused offline
`PacmanHostedCucumberIT` run passes 47 tests (0 failures, 0 errors, 7 skipped). The latest full offline
Maven `verify` passes 10 JavaSpec tests and 149 Cucumber test cases (0 failures, 0 errors, 11 skipped);
it targets Java 21 (`--release 21`) and ran on a Java 25.0.3 host. The explicit large-qualification runner's
prior seven-scenario result remains historical and was not repeated after the filesystem changes.

On 2026-10-18, the repeatable
link:../../acceptance-tests/scripts/native-pacman-generated-release.sh[native Pacman generated-release probe]
ran Pacman 7.1.0 against the packaged JAR with SHA-256
`6bce66cc777f99e54a752d83a57867384c363b4252af969f1f3869db122ea6f4`. It submitted the tracked
`any` fixture through the package-only endpoint (HTTP `201`), fetched package, detached signature,
`.db`, `.db.sig`, `.files` and `.files.sig`, checked package bytes and a ranged database response,
then restarted the Registry with the same data directory. Pacman refreshed the database (`-Syy`),
refreshed and verified the file listing (`-Fy`), listed package files (`-Fl`) and installed the
signed package into a temporary root (`-S`) under `SigLevel = Required`. Pacman requested the
`any` package and signature through both `os/x86_64` and a client configured as `Architecture =
aarch64`; both aliases resolved to the canonical `os/any` asset. A serialized local proxy then
returned the old database, published a second package before forwarding the detached-signature
request, and observed Pacman reject the database/signature mismatch as invalid PGP data. The probe
also stopped the Registry process after `repo-add` had emitted metadata but before the generator
returned; restart preserved the byte-identical prior database, kept the interrupted package
unpublished and removed its abandoned workspace. Finally, two Registry processes shared the same data directory and paused after `repo-add` output
until both had captured the old revision. Releasing the barrier produced one `201` and one typed
`409`; both candidate documents and package Blobs remained stored, while Pacman's refreshed
repository listed only the winning package. A concurrent-startup probe also migrated six legacy
unscoped identity indexes across two Registry processes with candidate documents and Blobs preserved.
The pointer-switch, identity-reservation and migration races each passed three consecutive probe runs.
At the time of this qualification, the cross-process reference-session directory used
`CREATE_NEW` reservation and the native probe reproduced the one-winner/one-conflict outcome in
three consecutive runs. The current implementation stages under private UUID-named directories,
allocates monotonic committed sequence ids under the Repository claim, and uses process-lifetime OS
locks to prevent startup recovery from deleting another active instance's data. On 2026-10-19, the
script was rerun against the current packaged JAR (SHA-256
`baba39847ad2666bd1b84a3c1a512e50ab623b1cd19f33c34d661aac00ff98ba`); the cross-process publication,
identity and migration races passed once. Earlier three-run stress evidence predates this change. The
script used an ephemeral signing key, bound the
services to `127.0.0.1`, confined Pacman state to temporary directories and removed them on exit.
The native probe qualifies small fixtures and the described failure boundaries only; the separate
large qualifications are summarized below. They establish signed generated releases with 128 MiB,
1200 MiB and 1536 MiB payloads, the last under a 64 MiB heap and a 256 MiB direct-memory bound; they
do not establish a stable multi-request snapshot or an actual aarch64 host/binary.

A corrupted current release-set Blob now produces typed `503 PUBLICATION_UNAVAILABLE` for package, database and file-list reads while preserving the candidate; repairing or reclaiming that immutable corruption is not implemented. Other release-level process-crash cut points, direct process-stop injection during legacy-index migration and repair of corrupt legacy indexes,
reclamation of completed metadata Blobs after cancellation, explicit rollback operations,
garbage-collection policy and
release-wide re-signing remain unqualified or unimplemented. A client request sequence that straddles the pointer
is qualified to fail closed on a database/signature mismatch, but no session-wide snapshot is
provided and clients must retry. Native qualification covers Pacman 7.1 on x86_64 configured for
`x86_64` and `aarch64`, not an actual aarch64 host/binary. A separate Cucumber qualification
publishes a 1200 MiB uncompressed package payload (1,258,321,557-byte archive) through the generated
release route in explicit unsigned mode under a 64 MiB heap; it verifies the candidate and Blob,
generated metadata, byte-identical serving and deep ranges before and after restart. A separate
scenario sends that archive against a configured 1024 MiB capacity and verifies typed `413` before
staging, candidate, Blob or distribution-path creation. A signed generated-release scenario also
publishes a 128 MiB uncompressed payload (134,222,357-byte archive) under a 64 MiB heap, verifies the
package and both metadata signatures, checks complete bytes and deep ranges before and after restart,
and passes the seven-scenario large runner. A separate signed generated-release scenario publishes a
1200 MiB payload (1,258,321,557-byte archive) under a 64 MiB heap, verifies package/database/file-list
signatures, byte-identical serving and deep ranges before and after restart. A third signed generated-
release scenario publishes a 1536 MiB payload (1,610,651,157-byte archive) under a 64 MiB heap and
256 MiB direct-memory cap, verifying package/database/file-list signatures, byte-identical serving and
deep ranges before and after restart. The first attempt with the JVM's default 64 MiB direct-memory
limit failed when Netty could not reserve another 4 MiB buffer; the passing qualification explicitly
bounds direct memory at 256 MiB. A chunked HTTP/1.1
scenario omits `Content-Length` and submits a 16 MiB package against an 8 MiB capacity; the Registry
returns typed `413` without retaining or publishing it. A raw HTTP/1.1 scenario declares one byte for
an over-capacity generated package body; the connection closes without an HTTP response and no full
or partial candidate, Blob, staging file or release remains. A second request sends one byte but
declares the package's over-capacity length and receives typed `413`. The underreported case is
fail-closed, but a stable client error response remains unqualified. A separate isolated `.161` run
published and byte-identically served one 7,820,346,553-byte unsigned archive under an explicit
10 GiB capacity and generated database and file-list metadata; this does not qualify the new 16 GiB
default, large-release restart or native installation. Signed publication above 1536 MiB and larger
package sizes remain unqualified. The requirements appendix records the current inventory and the
remaining documentation-validator discrepancy.
