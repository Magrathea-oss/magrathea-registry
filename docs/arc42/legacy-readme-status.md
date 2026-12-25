# Legacy README Status Archive

# magrathea-registry

A package-manager-agnostic registry built on Spring Reactive and Java 21 with a database-free
MVP. The core is protocol-neutral; package-manager behavior is implemented in protocol adapters and
selected through Repository profiles.

## Status (headline)

**MVP implementation started.** Hosted Maven release behavior is implemented; Maven SNAPSHOT
deployment remains `@not-implemented` (all four scenarios in
[features/maven-snapshot.feature](features/maven-snapshot.feature) are not implemented). Hosted OCI remains partially validated (`@partial`), while proxy and group
repositories are deferred. Current Gherkin inventory: 10 requirement IDs across 10 feature files and 125 scenario declarations
— 22 `@implemented-and-validated`, 87 `@partial`, 15 `@not-implemented`, and 1 `@config-only`.
The current Story BDD analysis passes with 376 Java step definitions across eight runners and no
ambiguities. The documentation validator still reports 116 repeated parent `@REQ-*` IDs; the
requirements appendix records this traceability issue. See [the requirements appendix](docs/arc42/appendix-requirements.adoc)
for current counts and [the compatibility appendix](docs/arc42/appendix-compatibility.adoc) for
qualification scope. Offline Maven verification and focused Pacman and Registry V2 Cucumber runners
pass on the current working tree. The native Pacman 7.1 generated-release probe was also rerun
successfully after the filesystem-recovery changes; the large-content qualifications below are prior
evidence and have not been rerun after those changes.

ADR 013's core Pacman publication is implemented: package-only submission, `.PKGINFO`-derived
identity, default server signing (with explicit unsigned opt-out), `repo-add` database and file-list
generation, immutable release-set assets, and a conditional current-release pointer switch. The
focused Pacman Cucumber runner passes 47 tests (0 failures, 0 errors, 7 skipped); the complete
offline Maven verify passes 10 JavaSpec tests and 160 Cucumber test cases (0 failures, 0 errors,
11 skipped). The build targets Java 21 (`--release 21`) and ran on a Java 25.0.3 host. The focused
Registry V2 runner executes 91 cases (0 failures, 0 errors, 2 skipped). The explicit
`PacmanLargeQualificationCucumber` runner passes its seven selected
large-content scenarios (46 discovered, 0 failures, 39 tag-filtered skips) with a 64 MiB maximum heap and a 256 MiB direct-memory cap. The reproducible
[native Pacman 7.1 probe](acceptance-tests/scripts/native-pacman-generated-release.sh) publishes a
Registry-generated signed release, restarts the packaged JAR, refreshes and verifies database and
file-list signatures, lists and installs an `any` package through `os/x86_64`, and checks served
package/signature bytes and ranged metadata. It also installs the `any` package with Pacman
configured as `aarch64`, verifies fail-closed rejection when database and signature requests straddle
a pointer switch, injects a process stop after `repo-add` but before pointer publication, and races
two Registry processes against one shared data directory behind a metadata-generation barrier. One
process wins the conditional switch, the other gets a conflict, and both immutable candidates stay
retained. The reference store keeps private pending directories separate from committed sessions,
assigns monotonic commit sequence ids under the repository claim, and coordinates recovery through
shared process-lifetime OS locks so one instance cannot clean another instance's active store. The
probe also submits two different 2 MiB packages with the same `.PKGINFO`
identity through separate Registry processes: one candidate and Blob win, the other receives
`409 PACKAGE_CONFLICT`, and the losing Blob is absent. The probe also starts two Registry processes
against six legacy candidate indexes; all are migrated to scoped indexes with candidate documents and
Blobs preserved. Three consecutive probe invocations passed the publication, identity and migration
races. The native probe uses small fixtures. A separate resource-intensive qualification publishes
an unsigned package with a 1200 MiB payload (1,258,321,557-byte archive) through the generated-release
workflow under a 64 MiB Java heap; it verifies the Registry digest, generated database and file list,
byte-identical serving, deep ranges before and after restart, and staging cleanup. A signed generated
release with a 1200 MiB payload (1,258,321,557-byte archive) also passes under a 64 MiB heap, with
package, database and file-list signatures verified and deep ranges checked before and after restart.
A second scenario submits the unsigned archive against a 1024 MiB capacity and verifies typed `413`
before candidate, Blob, staging or distribution-path creation. A chunked 16 MiB request with no
Content-Length is rejected with typed `413` against an 8 MiB limit before retaining data. The signed
128 MiB qualification remains additional evidence. A signed 1536 MiB generated release also passes
with a 64 MiB heap and a bounded 256 MiB direct-memory limit; its 1,610,651,157-byte archive,
package/database/file-list signatures, exact serving and restart ranges were verified. Unsigned publication above 1200 MiB, signed publication above 1536 MiB, and a stable client error
contract for mismatched Content-Length remain open. The underreported over-capacity body is
connection-closed without an HTTP response and retains no package data; an over-capacity declared
length with a truncated body receives typed `413`. Cancellation during streamed metadata Blob storage is now tested: the partial Blob temp and generation workspace are removed while the candidate and previous release remain intact. Other crash cut points, direct process-stop injection during migration, repair of corrupt legacy indexes, rollback operations, and garbage collection remain open; reclamation of metadata Blobs completed before cancellation still needs a policy. Restart recovery from the state after a valid scoped index is written but before its legacy index is deleted is tested; a corrupt scoped replacement also fails closed while preserving both indexes and the candidate, and removing it allows migration to complete. A corrupted current release-set Blob is also rejected with typed `503 PUBLICATION_UNAVAILABLE` on package, database and file-list reads while the candidate remains retained. In-process Cucumber coverage
verifies cancellation during incomplete ingestion, package and generated-metadata GPG signing, `repo-add` generation, the staged current-pointer switch, restart recovery from an uncommitted pointer session with an orphaned claim, and startup cleanup of a constructed partial Blob-store file while preserving the package, candidate and current release; the Blob test models the persisted crash state but does not inject a process stop;
the signer and metadata subprocesses terminate as applicable, workspaces are cleaned, candidate
retention follows the publication stage, and the prior release stays current. A
session-wide snapshot is not provided; Pacman must retry after the observed signature mismatch.
Release-wide re-signing after key rotation remains unimplemented.

Hugging Face default-revision resolve download is validated so far; remaining Hugging Face, Git LFS
and broader Maven protocol work remains unvalidated. The 1200 MiB hosted, Registry V2 and package-only generated-release qualifications use a 64 MiB
maximum heap and remain excluded from the ordinary build.

## Architecture

The ARC42 architecture documentation is the central integrated narrative:

- [ARC42 index and chapters](docs/arc42/) — chapters 01–12 plus the executable
  requirements appendix and the repository compatibility appendix.
- [C4 model](docs/architecture/c4/) — Structurizr DSL and generated diagrams (C1 System
  Context, C2 Containers, C3 Components, runtime views, deployment view). Realignment to a
  single `docs/c4/workspace.dsl` with static image exports is tracked as debt in chapter 11
  (R8).
- [Architecture Decision Records](docs/adr/) — ADR index in chapter 9; bodies in
  `docs/adr/`.
- [Pacman server configuration guide](docs/arc42/07-deployment-view.adoc) — profile selection,
  persistent storage, signing, server startup, package publication, and client configuration.

## Executable requirements

- [Requirements appendix](docs/arc42/appendix-requirements.adoc) — use-case catalogue,
  use-case-to-Gherkin mapping, and Gherkin scenario listing.
- [Repository compatibility appendix](docs/arc42/appendix-compatibility.adoc) — repository-type
  compatibility survey, protocol macro-groups, real-client results, the approved protocol
  roadmap (§B.4.2) and qualification gaps.
- Feature files: [`features/`](features/) (10 files, 125 scenario declarations; outlines expand at execution).

## Build and run

```sh
./mvnw test-compile
./mvnw test
```

Large-content qualifications are explicit because they need several GiB of temporary disk and
are not part of the ordinary build. Reserve at least 8 GiB; Pacman's 1536 MiB scenario uses a
64 MiB Java heap and a 256 MiB maximum direct-memory bound:

```sh
mvn -B -o -pl acceptance-tests -am test \
  -Dtest=PacmanLargeQualificationCucumber \
  -Dsurefire.failIfNoSpecifiedTests=false '-DargLine=-Xmx64m -XX:MaxDirectMemorySize=256m'
mvn -B -o -pl acceptance-tests -am test \
  -Dtest=RegistryV2LargeQualificationCucumber \
  -Dsurefire.failIfNoSpecifiedTests=false -DargLine=-Xmx64m
```

## Repository policy

See [AGENTS.md](AGENTS.md) for Story BDD / Spec BDD classification, javaspec pure-domain
specifications, thin adapters, anti-fake completion, and documentation gap reporting.
