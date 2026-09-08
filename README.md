# magrathea-registry

A package-manager-agnostic registry driven by signed YAML profiles, built on Spring
Reactive + Java 21 with a database-free MVP. The code never names a package manager
(Maven, Docker, Git LFS); protocol behavior is carried by YAML profiles.

## Status (headline)

**MVP implementation started.** MVP scope: hosted + Maven SNAPSHOT scheduled;
proxy/group/OCI deferred. Gherkin status: REQ-MVN-001 and REQ-PRO-001 scenarios are
`@implemented-and-validated`; the remaining scenarios are `@not-implemented` (see the
requirements appendix for declared/observed reconciliation).

## Architecture

The ARC42 architecture documentation is the central integrated narrative:

- [ARC42 index and chapters](docs/arc42/) — chapters 01–12 plus the executable
  requirements appendix.
- [C4 model](docs/architecture/c4/) — Structurizr DSL and generated diagrams (C1 System
  Context, C2 Containers, C3 Components, runtime views, deployment view).
- [Architecture Decision Records](docs/adr/) — ADR index in chapter 9; bodies in
  `docs/adr/`.

## Executable requirements

- [Requirements appendix](docs/arc42/appendix-requirements.adoc) — use-case catalogue,
  use-case-to-Gherkin mapping, and Gherkin scenario listing.
- Feature files: `features/*.feature` (7 files, 29 scenarios).

## Build and run

```sh
./mvnw test-compile
./mvnw test
```

## Repository policy

See [AGENTS.md](AGENTS.md) for Story BDD / Spec BDD classification, javaspec pure-domain
specifications, thin adapters, anti-fake completion, and documentation gap reporting.
