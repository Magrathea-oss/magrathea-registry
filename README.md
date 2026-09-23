# magrathea-registry

A package-manager-agnostic registry driven by signed YAML profiles, built on Spring
Reactive + Java 21 with a database-free MVP. The code never names a package manager
(Maven, Docker, Git LFS); protocol behavior is carried by YAML profiles.

## Status (headline)

**MVP implementation started.** MVP scope: hosted Maven release and scheduled Maven
SNAPSHOT behavior; hosted OCI is partially validated (`@partial`); proxy and group
repositories are deferred. Gherkin status: ten requirements and 73 scenarios — 14
`@implemented-and-validated`, 44 `@partial`, 15 `@not-implemented` (see the requirements
appendix for the declared/observed reconciliation and the compatibility appendix for
repository-type qualification). The approved protocol roadmap after Docker is Pacman, Hugging
Face, Git LFS and Maven (compatibility appendix §B.4.2); the Pacman database and file-listing
refresh and the package download and install facets are validated so far, the Hugging Face
default-revision resolve download facet is validated so far, and the remaining Hugging Face,
Git LFS and Maven protocol work remains unvalidated.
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
- Feature files: `features/*.feature` (10 files, 73 scenarios).

## Build and run

```sh
./mvnw test-compile
./mvnw test
```

## Repository policy

See [AGENTS.md](AGENTS.md) for Story BDD / Spec BDD classification, javaspec pure-domain
specifications, thin adapters, anti-fake completion, and documentation gap reporting.
