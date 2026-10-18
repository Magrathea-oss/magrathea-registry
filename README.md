# magrathea-registry

A package-manager-agnostic registry driven by signed YAML profiles, built on Spring
Reactive + Java 21 with a database-free MVP. The code never names a package manager
(Maven, Docker, Git LFS); protocol behavior is carried by YAML profiles.

## Status (headline)

**MVP implementation started.** MVP scope: hosted Maven release and scheduled Maven
SNAPSHOT behavior; hosted OCI is partially validated (`@partial`); proxy and group
repositories are deferred. Gherkin status: ten requirements and 99 scenarios — 14
`@implemented-and-validated`, 66 `@partial`, 18 `@not-implemented`, and 1 `@config-only`
(see the requirements appendix for the declared/observed reconciliation and the compatibility appendix for
repository-type qualification). The approved protocol roadmap after Docker is Pacman, Hugging
Face, Git LFS and Maven (compatibility appendix §B.4.2). Pacman has prior native-client evidence
for manually published metadata and immutable paths; server-managed publication remains incomplete.
A fresh Pacman 7.1 probe against the packaged JAR verified signed database and file-list refresh,
file listing and package installation; its `any` package and detached signature were requested
under `os/x86_64` and served from canonical `os/any` references. The probe uploaded publisher-generated
`repo-add` artifacts directly, so it qualifies Registry distribution and the architecture alias,
not server-side metadata generation or release publication. An earlier offline probe against
`repo-add` artifacts established the upstream Pacman format independently. The Hugging Face default-revision resolve download facet is validated so far, and the
remaining Hugging Face, Git LFS and Maven protocol work remains unvalidated. Explicit resource-intensive Cucumber
qualifications publish, commit, read and resume 1200 MiB content under a 64 MiB maximum heap on
the hosted and Registry V2 paths; they are excluded from the ordinary build. ADR 013 accepts a
server-managed Pacman publication workflow: package-only submission, generated immutable release
sets, default server signing with an explicit per-Repository opt-out, and an atomic current-pointer
switch. Profile compilation carries the effective `server` default or explicit `disabled` mode.
The package-only route stages bounded content, computes the Registry SHA-256 package Digest from
the staged bytes, reads `.PKGINFO` from real `.pkg.tar.zst`
fixtures, and derives package identity and canonical Native Path for both `x86_64` and `any`
without using the HTTP filename. Native Pacman confirmed that an `any` package is downloaded from
the client's `os/x86_64` directory; the distribution route now resolves package and signature
requests under a client-architecture directory back to their canonical `os/any` references. Generated
repository indexes still need to include `any` packages for each supported client architecture; that
policy and complete publication remain unimplemented. A malformed archive is rejected with typed `422 PACKAGE_INVALID`
and its computed Digest without retaining candidate content. Corrupt Zstd frames, truncated
archives, oversized `.PKGINFO` entries and unsafe `.PKGINFO` identity fields are also rejected with
typed `422` and their submitted Digest. A valid inspected package is stored
under its content Digest and recorded as an immutable package release candidate under
`release-candidates/`. A subsequent failure then reports the candidate identifier while preserving
existing references and removing only transient staging and inspection files. An optional GnuPG
adapter streams package bytes from an external keyring and produces a detached signature verified
by Cucumber; an ephemeral key rotation changes the reported key-generation fingerprint, a keyring
inside `registry.data-dir` is rejected at startup, and missing-key failures return typed `503`
without disclosing the key id. A successful
package signature still yields `501 PUBLICATION_NOT_IMPLEMENTED` because generated metadata,
complete release sets and current-pointer switching are not implemented. An explicitly disabled
Repository also returns typed `501` before staging or retaining a candidate; compiled opt-out is not
successful unsigned publication. A second package
with the same canonical identity and different bytes is rejected with `409 PACKAGE_CONFLICT`
before any new content is persisted; the retained candidate is unchanged. The candidate is not
a release set, signature, database, file list, Reference or current pointer; the three
complete-publication scenarios remain `@not-implemented`.
The requirements appendix inventory itself predates the Docker V2 slices and is tracked as debt
in chapter 11 (R9); requirements created after the reconciliation are recorded in its A.8
additions.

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

## Executable requirements

- [Requirements appendix](docs/arc42/appendix-requirements.adoc) — use-case catalogue,
  use-case-to-Gherkin mapping, and Gherkin scenario listing.
- [Repository compatibility appendix](docs/arc42/appendix-compatibility.adoc) — repository-type
  compatibility survey, protocol macro-groups, real-client results, the approved protocol
  roadmap (§B.4.2) and qualification gaps.
- Feature files: `features/*.feature` (10 files, 99 scenarios).

## Build and run

```sh
./mvnw test-compile
./mvnw test
```

The 1200 MiB qualifications are explicit because they need several GiB of temporary disk and
are not part of the ordinary build. Reserve at least 8 GiB and run them with the declared heap:

```sh
mvn -B -o -pl acceptance-tests -am test \
  -Dtest=PacmanLargeQualificationCucumber \
  -Dsurefire.failIfNoSpecifiedTests=false -DargLine=-Xmx64m
mvn -B -o -pl acceptance-tests -am test \
  -Dtest=RegistryV2LargeQualificationCucumber \
  -Dsurefire.failIfNoSpecifiedTests=false -DargLine=-Xmx64m
```

## Repository policy

See [AGENTS.md](AGENTS.md) for Story BDD / Spec BDD classification, javaspec pure-domain
specifications, thin adapters, anti-fake completion, and documentation gap reporting.
